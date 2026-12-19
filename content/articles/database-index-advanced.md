---
id: art-database-index-advanced
slug: database-index-advanced
title: "Index nâng cao: covering, partial, expression, GIN/BRIN và phân trang bảng lớn"
summary: "Giải phẫu cấu trúc lưu trữ và cách tìm kiếm của Covering Index (INCLUDE + Visibility Map), Partial, Expression, GIN (inverted index), BRIN (min/max block range), chi phí ghi HOT Update và Keyset Pagination."
topic: database
subtopic: "Index"
level: intermediate
readTimeMin: 37
tags: [index, covering-index, partial-index, gin, brin, index-only-scan, keyset-pagination]
updatedAt: 2026-12-19
relatedQuestions: [q-database-15, q-database-16, q-database-30]
relatedArticles: [database-index-basics, postgres-explain-analyze, database-partitioning-sharding]
---

Index B-Tree cơ bản giải quyết tốt 80% truy vấn thường ngày, nhưng khi bảng chạm mốc 50 triệu đến 800 triệu dòng, bạn sẽ gặp ngay những điểm nghẽn mà B-Tree đơn thuần bó tay: truy vấn có index vẫn phải nhảy đĩa đọc hàng chục nghìn page heap, index phình to hàng GB chỉ để tìm 0,2% dòng chưa xử lý, lọc thuộc tính trong `JSONB` quét sạch bảng, và màn hình phân trang bằng `OFFSET` mất 4 giây ở trang 5.000. Để chọn đúng vũ khí mà không tự tay bóp nghẹt tốc độ ghi, bạn cần nắm rõ **cấu trúc vật lý bên trong từng loại index nâng cao** và **cách PostgreSQL đọc, cập nhật chúng**.

*(Đã quen cấu trúc B-Tree và Visibility Map? Bạn có thể lướt nhanh Mục 1–2 và đi thẳng tới Mục 3–5 để xem cấu trúc GIN/BRIN, Keyset Pagination trong Spring Data JPA 3.1+ và các bẫy production.)*

## 1. Tổng quan: khi B-Tree thông thường không còn đủ

Mục này đặt ra 4 bài toán thực tế trên hệ thống lớn mà B-Tree mặc định không xử lý trọn vẹn, rồi phác hoạ bản đồ các cấu trúc index chuyên dụng của PostgreSQL.

### 1.1 Bốn điểm nghẽn thực tế của ShopNow ở quy mô trăm triệu dòng

Bảng `orders` của **ShopNow** đã cán mốc **50 triệu dòng**, còn bảng `order_events` (ghi log lịch sử đổi trạng thái) phình lên **800 triệu dòng**. Đội backend nhận bốn ticket liên tiếp:

1. **API bảng điều khiển kho hàng** chạy mỗi 10 giây để đếm và liệt kê đơn `PENDING` của từng kho: đã có index trên `(warehouse_id, status)` nhưng mỗi lần chạy vẫn nhảy vào bảng gốc đọc hàng chục nghìn page heap.
2. **Index trên `orders(status)` nặng tới 1,2 GB** trên đĩa và ngốn RAM cache, dù 99,8% đơn đã hoàn tất (`PAID`/`CANCELLED`) và không ai lọc theo chúng — mọi truy vấn vận hành chỉ cần đúng **0,2% đơn đang `PENDING`**.
3. **Trang lọc sản phẩm theo thuộc tính linh hoạt** lưu trong cột `attributes JSONB` (màu sắc, kích cỡ, chất liệu) chạy `WHERE attributes->>'color' = 'red'` luôn dính `Seq Scan` toàn bảng.
4. **Trang quản trị danh sách đơn** dùng `LIMIT 20 OFFSET ...`: trang 1 mở trong **20 ms**, nhưng nhân viên bấm tới trang 5.000 thì API quay gần **4 giây** — chưa kể khi có đơn mới đổ về, danh sách bị lặp hoặc sót dòng giữa hai trang.

### 1.2 Bản đồ công cụ: mở rộng B-Tree hay đổi hẳn cấu trúc dữ liệu?

Thay vì ép mọi bài toán vào một cây B-Tree duy nhất (xem nền tảng ở bài [Index B-Tree cơ bản](database-index-basics)), PostgreSQL cung cấp hai hướng tối ưu rõ rệt:

```text
           [ CÂU TRUY VẤN CẦN TỐI ƯU TRÊN BẢNG LỚN ]
                               |
         +---------------------+---------------------+
         v                                           v
 [ Tinh chỉnh trên B-Tree ]              [ Đổi cấu trúc Index khác ]
  - Covering (INCLUDE):                   - GIN (Inverted Index):
    nhét thêm cột vào Leaf                  ánh xạ từng phần tử trong
    để bỏ bước nhảy vào Heap                JSONB / mảng / full-text
  - Partial (WHERE ...):                  - BRIN (Block Range):
    chỉ lập cây cho tập con                 lưu min/max cho mỗi dải
    dữ liệu nóng (0,2% bảng)                128 page bảng append-only
  - Expression (lower(col)):              - Hash Index:
    lập cây trên kết quả hàm                chỉ so sánh bằng "="
```

Mỗi loại index trên thực chất là **một bản sao dữ liệu được tổ chức theo một cấu trúc riêng** để trả lời cực nhanh cho một kiểu câu hỏi cụ thể. Bạn sẽ thấy rõ cách lưu trữ từng cấu trúc ngay ở Mục 2 và Mục 3, trước khi đối chiếu toàn diện chi phí ghi và đánh đổi ở Mục 7.

## 2. Giải phẫu Covering, Partial và Expression Index trên B-Tree

Mục này giải phẫu ba kỹ thuật tinh chỉnh trực tiếp trên cây B-Tree: nhét thêm payload vào nút lá để bỏ qua bảng gốc (**Covering**), chặt bớt cây xuống tập con (**Partial**), và lưu giá trị sau biến đổi (**Expression**).

### 2.1 Covering Index (`INCLUDE`), Visibility Map và Index-Only Scan

Ở một `Index Scan` thông thường, nút lá B-Tree chỉ chứa `(khoá tìm kiếm, TID)`. Dù lấy được TID trong 3 bước leo cây, Executor vẫn phải **nhảy vào từng Heap Page rời rạc** để đọc các cột còn lại (như `id`, `total`) và kiểm tra tính hiển thị MVCC.

**Covering Index** (hỗ trợ từ **PostgreSQL 11+** với mệnh đề `INCLUDE`) giải quyết phần thiếu cột bằng cách nhét thêm các cột **chỉ dùng để đọc** (*payload*) trực tiếp vào **Leaf Page**, không đưa chúng vào tầng Root/Branch:

```text
Covering Index: ON orders (warehouse_id, created_at) INCLUDE (id)

  [ Root / Branch Page ] -> CHỈ giữ khoá (warehouse_id, created_at)
             |              (cột INCLUDE không ở nhánh, giữ fan-out)
             v
  [ Leaf Page ] -> Giữ khoá + payload INCLUDE + TID:
  +----------------------------------------------------------------+
  | ('HN', 09:01) | id=501 | TID(8120, 3)                          |
  | ('HN', 09:02) | id=509 | TID(9007, 1)                          |
  +----------------------------------------------------------------+
             |
             v   (Kiểm tra MVCC qua Visibility Map: 1 bit/Page)
  +----------------------------------------------------------------+
  | Visibility Map: Page 8120 [1 = all-visible] -> SKIP HEAP!      |
  |                 Page 9007 [0 = vừa sửa]     -> ĐỌC HEAP!       |
  +----------------------------------------------------------------+
```

Cần phân biệt rõ vai trò hai nhóm cột trong `ON orders (warehouse_id, created_at) INCLUDE (id)`:
- Các cột trong ngoặc đầu `(warehouse_id, created_at)` là **khoá B-Tree**: dùng để tìm kiếm (`WHERE`), sắp xếp (`ORDER BY`) và kiểm tra duy nhất (nếu là `UNIQUE`).
- Các cột trong **`INCLUDE (id)`** chỉ nằm ở tầng lá để trả dữ liệu ra `SELECT`: **không** dùng để lọc hay sắp xếp được, và trong `UNIQUE INDEX` chúng **không** tham gia kiểm tra trùng lặp.

Tuy nhiên, đủ cột ở tầng lá vẫn chưa đủ để PostgreSQL bỏ qua bảng Heap! Vì mục index của PostgreSQL không chứa thông tin transaction (`xmin`/`xmax` của MVCC), nó không tự biết dòng `id=501` đã commit và mọi transaction đều nhìn thấy được hay chưa. PostgreSQL giải quyết bằng một tệp bitmap siêu nhẹ gọi là **Visibility Map (VM)** — mỗi Heap Page 8 KB chỉ tốn đúng 2 bit (trong đó 1 bit đánh dấu `all-visible`):

```flow
title: Luồng Index-Only Scan phối hợp với Visibility Map
actors: Executor, Covering Index, Visibility Map, Heap Table
Executor -> Covering Index: Tìm (warehouse_id='HN') | Đọc tuần tự các Leaf Page chứa sẵn created_at và id.
Covering Index --> Executor: (09:01, id=501, TID 8120) & (09:02, id=509, TID 9007)
Executor -> Visibility Map: Kiểm tra bit all-visible của Page 8120 | Tốn vài byte đọc bitmap nằm gọn trên RAM.
Visibility Map --> Executor: Bit = 1 (all-visible) | VACUUM đã xác nhận cả page sạch -> trả thẳng id=501, KHÔNG chạm Heap!
Executor -> Visibility Map: Kiểm tra bit all-visible của Page 9007 | Page này vừa có 1 dòng mới cập nhật.
Visibility Map --> Executor: Bit = 0 (chưa sạch) | Không đảm bảo hiển thị -> bắt buộc nhảy vào bảng gốc.
Executor -> Heap Table: Đọc Page 9007 xác minh MVCC | Mỗi lần rơi vào nhánh này cộng 1 vào mục Heap Fetches của EXPLAIN.
Heap Table --> Executor: Xác nhận dòng hợp lệ -> trả id=509
```

Vòng đời của bit `all-visible` quyết định trực tiếp sức mạnh của Index-Only Scan:
1. Tiến trình **`VACUUM`** bật bit lên `1` khi mọi dòng trong page đó đều đã commit và nhìn thấy được với mọi transaction đang chạy.
2. **Bất kỳ lệnh `INSERT`, `UPDATE`, `DELETE` nào** chạm vào page đều lập tức **xoá bit về `0`** cho tới lần `VACUUM` tiếp theo.
3. Với bảng chỉ chèn thêm (*append-only*), trước PostgreSQL 13 autovacuum không tự chạy vì không có dòng chết nên `Heap Fetches` luôn rất cao; từ **PostgreSQL 13+**, autovacuum theo dõi thêm ngưỡng dòng chèn mới (`autovacuum_vacuum_insert_threshold`, `autovacuum_vacuum_insert_scale_factor`) để tự đánh dấu `all-visible`.

*(Lưu ý MySQL InnoDB: InnoDB không có Visibility Map; index phụ ngầm chứa sẵn Primary Key và kiểm tra tính hiển thị dựa trên mã transaction lớn nhất từng sửa page index đó — nếu page mới bị sửa thì vẫn phải tra ngược cây Clustered PK).*

### 2.2 Partial Index: cây B-Tree nhỏ hơn hàng trăm lần trên tập con

Khi một truy vấn luôn nhắm vào một lát cắt nhỏ và cố định của bảng (như 0,2% đơn đang `PENDING`, hoặc bản ghi chưa xoá mềm `deleted_at IS NULL`), đánh B-Tree lên toàn bảng 50 triệu dòng là một sự lãng phí khổng lồ. **Partial Index** gắn thêm mệnh đề `WHERE` ngay lúc tạo index để chỉ đưa những dòng thoả điều kiện vào cây:

```text
  B-Tree thường ON orders(status)    Partial WHERE status='PENDING'
  +-------------------------------+  +-------------------------------+
  | 50.000.000 mục (~1,2 GB)      |  | 100.000 mục (~3 MB, gọn trên  |
  | - 45.000.000 'PAID'  (rác)    |  |   RAM; ghi đơn PAID không     |
  | -  4.900.000 'CANCELLED' (rác)|  |   đụng vào cây này!)          |
  | -    100.000 'PENDING'        |  | - Chỉ 100.000 dòng 'PENDING'  |
  +-------------------------------+  +-------------------------------+
```

Hai đặc tính thực chiến phải thuộc lòng khi dùng Partial Index:
- **Planner phải chứng minh được điều kiện lúc lập plan:** Nếu index tạo với `WHERE status = 'PENDING'`, câu query viết `WHERE status = 'PENDING' AND warehouse_id = $1` sẽ khớp hoàn hảo. Nhưng nếu bạn truyền tham số động `WHERE status = $1` và server chuyển sang **generic plan** (sau 5 lần chạy PreparedStatement), Planner không biết `$1` có phải `'PENDING'` không nên sẽ **bỏ qua** partial index! Hãy hard-code hằng số `'PENDING'` ngay trong câu SQL cho cột nằm trong điều kiện partial.
- **Partial Unique Index — vũ khí tuyệt vời cho ràng buộc nghiệp vụ có điều kiện:** Yêu cầu *"mỗi khách hàng chỉ được có tối đa 1 giỏ hàng đang mở (`status = 'OPEN'`), còn giỏ đã đóng (`CLOSED`) thì bao nhiêu cũng được"* không thể giải bằng `UNIQUE (customer_id)` thường (sẽ cấm luôn lịch sử giỏ cũ) và PostgreSQL không cho `CHECK` chứa subquery. Một dòng duy nhất xử lý trọn vẹn ở mức DB chống race condition:

```sql
CREATE UNIQUE INDEX CONCURRENTLY uq_carts_one_open_per_customer
    ON carts (customer_id)
    WHERE status = 'OPEN';
```

### 2.3 Expression Index: đánh chỉ mục trên giá trị đã biến đổi

Nếu bảng `customers` lưu email trộn hoa thường (`'An@ShopNow.vn'`) nhưng đăng nhập tìm theo `WHERE lower(email) = lower($1)`, B-Tree trên cột gốc `email` bị vô hiệu hoá vì cây sắp xếp theo `'A'` chứ không phải `'a'`. **Expression Index** tính sẵn giá trị biểu thức `lower(email)` tại thời điểm ghi và lưu kết quả đó vào cây B-Tree.

Ba nguyên tắc kỹ thuật với Expression Index:
1. **Hàm trong biểu thức bắt buộc phải là `IMMUTABLE`** (cùng đầu vào luôn trả ra đúng một kết quả bất biến). `lower(email)` hợp lệ; còn `created_at::date` trên cột `TIMESTAMPTZ` sẽ bị PostgreSQL **từ chối** vì kết quả phụ thuộc múi giờ của từng session! Muốn index theo ngày Việt Nam, phải cố định múi giờ tường minh: `((created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date)` và câu `WHERE` phải viết giống hệt từng chữ.
2. **Có thống kê `pg_stats` riêng:** Khi chạy `ANALYZE`, PostgreSQL thu thập phân bố riêng cho giá trị biểu thức, giúp Planner hết đoán mò tỉ lệ 0,5% mặc định.
3. **Nên cân nhắc chuẩn hoá lúc ghi:** Với email, nếu toàn bộ hệ thống thống nhất ép chữ thường ở tầng ứng dụng/trigger trước khi lưu (hoặc dùng kiểu `citext` / ICU collation không phân biệt hoa thường từ PG 12+, lưu ý collation `deterministic = false` có hạn chế với `LIKE` trước PG 18), bảng sẽ gọn hơn nhiều so với phải nhớ viết `lower(email)` ở mọi câu truy vấn.

## 3. Giải phẫu cấu trúc lưu trữ của GIN và BRIN

Khi dữ liệu không còn là một giá trị đơn lẻ (như `JSONB`, mảng, văn bản dài) hoặc bảng log phình lên hàng trăm GB chỉ chèn thêm theo thời gian, B-Tree không còn phù hợp. Mục này mổ xẻ cấu trúc vật lý của **GIN** và **BRIN**.

### 3.1 GIN (Generalized Inverted Index): ánh xạ phần tử sang Posting List / Tree

B-Tree trả lời câu hỏi *"dòng này có giá trị gì?"* (so sánh cả cục giá trị). Ngược lại, **GIN** là một **chỉ mục đảo (Inverted Index)** trả lời câu hỏi *"phần tử con này xuất hiện ở những dòng nào?"* — giống hệt mục lục từ khoá ở cuối sách giáo khoa.

Giả sử bảng `products` có cột `attributes JSONB` với 3 sản phẩm mẫu. Bên trong một GIN Index gồm hai tầng cấu trúc — **Entry Tree** (một cây B-Tree chứa từng phần tử con đã tách) trỏ sang **Posting List** (danh sách TID nén đã sắp xếp) hoặc **Posting Tree** (cây B-Tree riêng chứa TID khi danh sách vượt ngưỡng dài):

```text
Dữ liệu gốc trong bảng products:
  TID(1,2): {"color": "red",  "size": "M"}
  TID(3,5): {"color": "blue", "size": "M"}
  TID(4,1): {"color": "red",  "size": "L"}

Bên trong GIN Index (Inverted Index):
  [ Entry Tree (B-Tree phần tử) ]      [ Posting List / Tree ]
  +-----------------------------+      +-----------------------------+
  | key: "color":"blue"         | ---> | [ TID(3,5) ]                |
  | key: "color":"red"          | ---> | [ TID(1,2), TID(4,1) ]      |
  | key: "size":"L"             | ---> | [ TID(4,1) ]                |
  | key: "size":"M"             | ---> | [ TID(1,2), TID(3,5) ]      |
  +-----------------------------+      +-----------------------------+
  Truy vấn: attributes @> '{"color":"red", "size":"M"}'
  => Giao 2 list: [(1,2), (4,1)] ∩ [(1,2), (3,5)] = TID(1,2)!
```

Từ cấu trúc vật lý trên, mọi hành vi thực tế của GIN đều trở nên dễ hiểu:
- **Tại sao `attributes @> '{"color":"red"}'` dùng được GIN, còn `attributes->>'color' = 'red'` thì không?** Toán tử chứa **`@>`** tìm trực tiếp trong Entry Tree; còn toán tử trích xuất chuỗi `->>` là một biểu thức văn bản nằm ngoài lớp toán tử của GIN (nếu chỉ hay lọc 1–2 thuộc tính cố định như `color`, hãy tách thành cột thường hoặc đánh B-Tree expression index trên `(attributes->>'color')`).
- **Chọn `jsonb_path_ops` hay mặc định `jsonb_ops`?** Lớp mặc định `jsonb_ops` tách riêng từng khoá và từng giá trị (hỗ trợ cả `?` kiểm tra tồn tại khoá lẫn `@>`), nên index khá to. Lớp **`jsonb_path_ops`** băm nguyên đường dẫn+giá trị thành 1 hash gọn hơn hẳn (nhỏ hơn nhiều và nhanh hơn khi lọc `@>` và jsonpath `@?`, `@@`), nhưng **không** hỗ trợ toán tử `?`.
- **Chỉ chạy qua `Bitmap Index Scan`, không hỗ trợ `ORDER BY`:** Vì kết quả là tập giao các danh sách TID sắp theo số page chứ không theo thứ tự giá trị cột, GIN không bao giờ loại bỏ được nút `Sort`.
- **Chi phí ghi và bẫy `fastupdate` (Pending List):** Chèn 1 document JSON có 20 thuộc tính đồng nghĩa với cập nhật 20 nút trong Entry Tree — rất chậm. Mặc định PostgreSQL bật **`fastupdate = on`**: nhét tạm các mục mới vào một danh sách chưa sắp xếp gọi là **Pending List** (giới hạn mặc định `gin_pending_list_limit = 4 MB`). Khi danh sách đầy 4 MB hoặc `VACUUM` chạy, nó mới gộp một lượt vào cây chính. Cái giá là: thỉnh thoảng một lệnh `INSERT` xui xẻo đúng lúc đầy 4 MB sẽ bị treo khựng lại để dọn Pending List, và truy vấn `SELECT` cũng phải quét tuần tự thêm cả vùng Pending List này. Nếu dịch vụ cần độ trễ ghi đều đặn (p99 thấp), bạn có thể tắt `fastupdate = off` và chấp nhận mỗi lệnh ghi chậm thêm một chút ổn định.

### 3.2 BRIN (Block Range Index): bảng tóm tắt Min/Max cho từng dải 128 Page

Với bảng sự kiện `order_events` **800 triệu dòng** nặng ~150 GB, một B-Tree index trên `created_at` riêng nó đã ngốn **~17 GB** đĩa và RAM — mỗi dòng phải lưu 1 mục `(timestamp, TID)`. **BRIN** (*Block Range Index*) hoàn toàn **không lưu địa chỉ từng dòng**; nó chia bảng thành từng khối liên tiếp (mặc định **`pages_per_range = 128` page = 1 MB**) và chỉ ghi đúng **2 giá trị `min` và `max`** cho cả 128 page đó:

```text
Heap bảng order_events (800 triệu dòng — chèn thêm theo thời gian):
  [ Page 0..127 ]        [ Page 128..255 ]      [ Page 256..383 ]
  (01/12 00:00..02:15)   (01/12 02:15..04:40)   (01/12 04:40..07:05)
          |                      |                      |
          v                      v                      v
  +----------------------------------------------------------------+
  | BRIN Index (chỉ vài MB cho bảng hàng trăm GB!)                 |
  |  Range 0 (P0..127)   : min=01/12 00:00, max=01/12 02:15        |
  |  Range 1 (P128..255) : min=01/12 02:15, max=01/12 04:40        |
  |  Range 2 (P256..383) : min=01/12 04:40, max=01/12 07:05        |
  +----------------------------------------------------------------+
  Truy vấn: created_at BETWEEN '01/12 03:00' AND '01/12 03:30'
  => Loại sạch Range 0 & Range 2! Chỉ đọc đúng 128 page của Range 1.
```

Những điểm sống còn khi vận hành BRIN:
- **Cực nhỏ và gần như không tốn chi phí ghi:** Bảng 150 GB chỉ cần một BRIN index vài **MB**, nằm gọn 100% trong RAM.
- **Luôn là Bitmap Lossy + `Recheck Cond`:** BRIN chỉ biết Range 1 *có thể* chứa dữ liệu cần tìm, nên PostgreSQL nạp cả 128 page của Range 1 vào bitmap lossy rồi lọc từng dòng (`Rows Removed by Index Recheck`). Các dải mới chèn ở cuối bảng chưa được tóm tắt sẽ luôn bị đọc cho tới khi `VACUUM` chạy hoặc bạn bật `WITH (autosummarize = on)`.
- **Điểm tử huyệt — phụ thuộc tuyệt đối vào tương quan vật lý (*physical correlation*):** Nếu một đợt job **UPDATE mạnh hoặc backfill nạp lại dữ liệu cũ** làm các dòng năm 2024 và năm 2026 trộn lẫn vào cùng một dải page, khoảng `[min, max]` của mọi dải sẽ phình rộng thành `[2024..2026]` và chồng chéo nhau — lúc đó truy vấn theo ngày buộc phải đọc gần như cả bảng! Từ **PostgreSQL 14+**, lớp toán tử `minmax_multi_ops` cho phép lưu nhiều dải con trong mỗi block range để chịu được một lượng nhỏ dữ liệu lệch thứ tự, nhưng nếu bảng bị xáo trộn mạnh, giải pháp đúng phải là **Partitioning theo thời gian** hoặc quay về B-Tree.

## 4. Chi phí ghi (HOT Update) và bài toán phân trang bảng lớn (`OFFSET` vs Keyset)

Mục này giải phẫu hai vấn đề ảnh hưởng trực tiếp tới throughput thực tế: cơ chế **HOT Update** giúp tránh bão cập nhật index khi ghi, và mô hình vật lý giải thích vì sao **`OFFSET` sâu** giết chết hiệu năng trang danh sách.

### 4.1 Write Amplification, HOT Update và `fillfactor`

Vì PostgreSQL dùng MVCC, một lệnh `UPDATE` **không ghi đè tại chỗ** mà tạo ra một phiên bản dòng mới (TID mới). Ở trạng thái bình thường, vì TID thay đổi, PostgreSQL bắt buộc phải đi chèn thêm mục mới vào **TẤT CẢ** các index của bảng (bảng 10 index = 10 lần sửa cây + WAL) — hiện tượng này gọi là **khuếch đại ghi (*write amplification*)**.

Cơ chế cứu cánh của PostgreSQL gọi là **HOT Update** (*Heap-Only Tuple*):

```text
  UPDATE THƯỜNG (cột có index bị sửa, HOẶC Page hết chỗ trống):
    Heap Page 5: [v1 cũ]     Heap Page 99: [v2 mới, TID(99,1)]
                                                 ^
    Phải chèn TID(99,1) vào TẤT CẢ 10 cây Index! |

  HOT UPDATE (1. KHÔNG sửa cột có index  &&  2. Page 5 còn chỗ):
    Index vẫn trỏ cố định: TID(5,2)
                               |
                               v
    Heap Page 5: [v1 cũ (5,2)] ---> [v2 mới (5,8)] (nối trong Page 5)
    => KHÔNG CHẠM BẤT KỲ INDEX NÀO! Bản cũ dọn gọn trong cùng page.
```

Để tận dụng tối đa HOT Update trên các bảng cập nhật nhiều (như `orders` hay `wallets`):
- **Tránh đánh index tràn lan lên các cột thay đổi liên tục** như `updated_at` hay cột trạng thái đổi nhiều lần nếu không thực sự cần.
- **Chừa sẵn không gian trống trong mỗi Heap Page bằng `fillfactor`:** Mặc định `fillfactor = 100` (nhét kín 100% page khi `INSERT`, không còn khe trống cho HOT Update). Đặt `ALTER TABLE orders SET (fillfactor = 90);` chừa lại 10% trống cho các lần `UPDATE` sau này (chỉ áp dụng cho dữ liệu ghi mới sau khi chỉnh).
- Theo dõi tỉ lệ HOT Update qua `n_tup_hot_upd / NULLIF(n_tup_upd, 0)` trong `pg_stat_user_tables`.

### 4.2 Vì sao `OFFSET` sâu chậm tuyến tính và Keyset Pagination khắc phục ra sao

Nhiều dev tưởng rằng đánh index `(created_at DESC)` sẽ làm `LIMIT 20 OFFSET 99980` chạy nhanh. Nhìn xuống tầng lá B-Tree, bạn sẽ thấy ngay vì sao điều đó hoàn toàn sai: **B-Tree không đánh số thứ tự đếm vị trí (rank) cho từng phần tử!**

```text
Trang 5.000 với OFFSET 99980 (PHẢI ĐI BỘ VÀ VỨT 99.980 MỤC):
  Leaf 1      Leaf 2             Leaf 350        Leaf 351
  [1..300] -> [301..600] -> ... -> [99901..99980] -> [99981..100000]
  \________ Đọc rồi bỏ hết 99.980 dòng ________/     \_ Lấy 20 dòng!

  Bẫy dữ liệu đổi giữa trang 1 và trang 2 (5 đơn mới chèn lên đầu):
  Lúc xem trang 1:  [Đ1..Đ15] [Đ16..Đ20] | [Đ21..Đ40]
  Thêm 5 đơn mới:   [M1..M5] [Đ1..Đ15] | [Đ16..Đ20] [Đ21..Đ35]
  OFFSET 20 trả về [Đ16..Đ20] -> NGƯỜI DÙNG THẤY LẶP LẠI 5 ĐƠN!

Trang 5.000 KEYSET: (created_at, id) < ('10:05:00', 88420) LIMIT 20
  Root -> Branch -> Nhảy thẳng tới Leaf 351 -> Đọc đúng 20 dòng!
```

Sơ đồ luồng dưới đây đối chiếu trực tiếp cách PostgreSQL thực thi trang 5.000 giữa hai kỹ thuật:

```flow
title: So sánh trang thứ 5.000 giữa OFFSET và Keyset Pagination
actors: AdminAPI, PostgreSQL, Index created_at_id
note: Cách OFFSET — trang càng sâu càng chậm tuyến tính
AdminAPI -> PostgreSQL: ORDER BY created_at DESC, id DESC LIMIT 20 OFFSET 99980
PostgreSQL -> Index created_at_id: Quét tuần tự từ đầu cây tới mục 100.000 | Phải đọc và vứt 99.980 mục kèm bước nhảy Heap.
PostgreSQL --> AdminAPI: Trả 20 dòng sau ~4.000 ms | Có thể lặp hoặc sót dòng khi có đơn mới chèn vào đầu.
note: Cách Keyset (Seek) — gửi mốc dòng cuối trang trước làm cursor
AdminAPI -> PostgreSQL: WHERE (created_at, id) < ($1, $2) ORDER BY ... LIMIT 20
PostgreSQL -> Index created_at_id: Tìm nhị phân thẳng tới điểm ($1, $2) | Tốn đúng 3–4 bước leo cây rồi lấy 20 mục kế tiếp.
PostgreSQL --> AdminAPI: Trả 20 dòng sau ~2 ms | Trang 1 hay trang 5.000 nhanh y hệt nhau và không bị xê dịch!
```

Ba chi tiết bắt buộc phải chuẩn khi cài đặt Keyset Pagination:
1. **Phải có cột duy nhất (`id`) làm tie-breaker:** Nhiều đơn hàng có thể tạo cùng một mili giây (`created_at` giống nhau). Nếu chỉ lọc `created_at < $1`, bạn sẽ bỏ sót các đơn trùng mốc thời gian nằm vắt qua ranh giới hai trang.
2. **Dùng phép so sánh bộ giá trị (*row comparison*) cùng chiều:** Viết `(created_at, id) < ($1, $2)` (tương đương so `created_at` trước, bằng nhau mới so `id`) khớp thẳng với index `(created_at DESC, id DESC)` — PostgreSQL dùng ngay làm `Index Cond`. Nếu tách thành `created_at < $1 OR (created_at = $1 AND id < $2)` hoặc trộn chiều (`created_at DESC, id ASC`), Planner thường không tối ưu được điểm dừng đầu trên B-Tree.
3. **Đừng tự bắn vào chân bằng `SELECT COUNT(*)` ở mọi request:** Vì MVCC, PostgreSQL không lưu sẵn tổng số dòng chuẩn trong metadata mà phải duyệt đếm (dù có Index-Only Scan vẫn tốn hàng trăm ms trên 50 triệu dòng). Hãy bỏ nút "Trang 1..2500000", chỉ hiển thị nút **Trang sau (`hasNext`)**, hoặc ước lượng nhanh bằng `SELECT reltuples::bigint FROM pg_class WHERE relname = 'orders'`, hoặc giới hạn đếm `SELECT count(*) FROM (SELECT 1 FROM orders WHERE ... LIMIT 1001) t` để hiện nhãn `"1.000+ kết quả"`.

## 5. Triển khai thực tế và kiểm thử trong Spring Boot 3.x

Mục này áp dụng trọn bộ 4 loại index vào giải quyết dứt điểm 4 ticket của ShopNow, triển khai Keyset Pagination sạch bằng Spring Data JPA 3.1+ và viết bài test kiểm chứng plan với Testcontainers.

### 5.1 Bộ SQL giải 4 bài toán của ShopNow (Zero-downtime)

Mọi lệnh tạo index trên bảng đang chạy production đều đặt riêng từng file Flyway với từ khoá `CONCURRENTLY` để không khoá ghi:

```sql
-- 1 & 2. Gộp Covering + Partial: chỉ index 0,2% đơn PENDING, nhét sẵn id
CREATE INDEX CONCURRENTLY idx_orders_pending_wh_cover
    ON orders (warehouse_id, created_at)
    INCLUDE (id)
    WHERE status = 'PENDING';

-- 3. GIN với jsonb_path_ops cho lọc thuộc tính động bằng toán tử @>
CREATE INDEX CONCURRENTLY idx_products_attrs_gin
    ON products USING gin (attributes jsonb_path_ops);

-- 4a. BRIN siêu gọn cho bảng log 800 triệu dòng chỉ chèn thêm theo thời gian
CREATE INDEX CONCURRENTLY idx_order_events_created_brin
    ON order_events USING brin (created_at) WITH (autosummarize = on);

-- 4b. B-Tree khớp chuẩn Keyset Pagination (cùng chiều DESC)
CREATE INDEX CONCURRENTLY idx_orders_created_id_desc
    ON orders (created_at DESC, id DESC);
```

Kiểm chứng truy vấn kho hàng cho thấy `Index Only Scan` chỉ chạm 18 page và `Heap Fetches` cực thấp (số liệu minh hoạ):

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, created_at
FROM orders
WHERE status = 'PENDING' AND warehouse_id = 'HN'  -- hằng số 'PENDING' khớp partial
ORDER BY created_at;
```

```text
Index Only Scan using idx_orders_pending_wh_cover on orders
  (actual time=0.02..0.41 rows=1200 loops=1)
  Index Cond: (warehouse_id = 'HN')
  Heap Fetches: 12
  Buffers: shared hit=18
```

Với lọc sản phẩm `JSONB` và ràng buộc email không phân biệt hoa thường (nhớ kiểm tra dữ liệu trùng bằng `GROUP BY lower(email) HAVING count(*) > 1` trước khi tạo unique expression index):

```sql
-- Dùng đúng toán tử @> để khớp GIN jsonb_path_ops
SELECT id, name FROM products
WHERE attributes @> '{"color": "red", "size": "M"}';

-- Chặn trùng email hoa/thường và tăng tốc đăng nhập
CREATE UNIQUE INDEX CONCURRENTLY uq_customers_email_lower
    ON customers (lower(email));
SELECT id, password_hash FROM customers WHERE lower(email) = lower($1);
```

### 5.2 Keyset Pagination trong Spring Data JPA 3.1+ (`Window` và `ScrollPosition`)

Từ **Spring Data 3.1** (đi kèm Spring Boot 3.1+), bạn không còn phải tự ghép câu SQL keyset thủ công hay viết `Page<T>` (vốn âm thầm bắn thêm 1 câu `SELECT count(*)` nặng nề). Giao diện `Window<T>` cùng `KeysetScrollPosition` tự động sinh truy vấn lấy `limit + 1` dòng để biết `hasNext()` mà **không cần đếm tổng**:

```java
public interface OrderRepository extends JpaRepository<Order, Long> {
    // Thứ tự sắp xếp kết thúc bằng khoá duy nhất IdDesc, khớp idx_orders_created_id_desc
    Window<OrderSummary> findFirst20ByOrderByCreatedAtDescIdDesc(ScrollPosition position);
}

@Service
public class AdminOrderQueryService {
    private final OrderRepository orderRepository;

    public AdminOrderQueryService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    public OrderPageResponse listOrders(String cursor) {
        ScrollPosition pos = (cursor == null || cursor.isBlank())
            ? ScrollPosition.keyset()
            : CursorCodec.decode(cursor); // giải mã Base64 JSON -> Map("createdAt", "id")

        Window<OrderSummary> window =
            orderRepository.findFirst20ByOrderByCreatedAtDescIdDesc(pos);

        String nextCursor = window.hasNext()
            ? CursorCodec.encode(window.positionAt(window.size() - 1))
            : null;

        return new OrderPageResponse(window.getContent(), nextCursor, window.hasNext());
    }
}
```

Để ý 3 điểm then chốt trong đoạn code trên: dùng DTO Projection `OrderSummary` thay vì tải cả Entity nặng; mã hoá `(createdAt, id)` thành chuỗi `cursor` Base64 (và validate chặt khi nhận lại từ client) để API không lộ chi tiết schema; và `window.hasNext()` hoàn toàn không phát sinh `count(*)`.

### 5.3 Kiểm chứng Index-Only Scan và Keyset Plan bằng Testcontainers

Bạn có thể xác minh tự động trên CI rằng truy vấn kho hàng thực sự kích hoạt `Index Only Scan` và truy vấn phân trang dùng đúng index keyset mà không dính `OFFSET` hay `Sort`:

```java
@SpringBootTest
@Testcontainers
class AdvancedIndexPlanIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void pendingWarehouseQueryUsesCoveringPartialIndexOnlyScan() {
        // Cập nhật Visibility Map để xác nhận Index Only Scan sạch Heap Fetches
        jdbc.sql("VACUUM ANALYZE orders").update();

        String plan = String.join("\n", jdbc.sql("""
            SET LOCAL enable_seqscan = off;
            EXPLAIN SELECT id, created_at FROM orders
            WHERE status = 'PENDING' AND warehouse_id = :wh
            ORDER BY created_at
            """)
            .param("wh", "HN")
            .query(String.class).list());

        assertThat(plan).contains("Index Only Scan using idx_orders_pending_wh_cover");
        assertThat(plan).doesNotContain("Sort");
    }
}
```

## 6. Bẫy thường gặp và sự cố

### 6.1 Partial Index bị bỏ qua vì truyền tham số động (`$1`)

- **Triệu chứng:** Đã tạo partial index `WHERE status = 'PENDING'`, chạy thử trong `psql` thấy dùng đẹp, nhưng khi chạy trong ứng dụng Spring Boot vài phút sau lại tụt về `Seq Scan`.
- **Nguyên nhân:** Câu `@Query` viết `WHERE status = :status`; sau 5 lần chạy, server chuyển sang **generic plan** nên Planner không chứng minh được `$1` luôn bằng `'PENDING'` tại thời điểm lập kế hoạch.
- **Cách phát hiện:** Chạy `EXPLAIN (GENERIC_PLAN)` (PostgreSQL 16+) hoặc `PREPARE`/`EXECUTE` lặp 6 lần sẽ thấy plan chuyển sang `Seq Scan`.
- **Cách sửa:** Viết cứng hằng số điều kiện vào câu truy vấn (`WHERE status = 'PENDING' AND warehouse_id = :wh`) cho đúng nhánh nghiệp vụ dùng partial index.

### 6.2 `Index Only Scan` nhưng `Heap Fetches` cao ngang số dòng trả về

- **Triệu chứng:** `EXPLAIN ANALYZE` hiện rõ `Index Only Scan`, nhưng tốc độ chẳng nhanh hơn `Index Scan` bao nhiêu và dòng `Heap Fetches` gần bằng `actual rows`.
- **Nguyên nhân:** Bảng cập nhật hoặc chèn dữ liệu quá dồn dập khiến autovacuum chạy không kịp; các bit `all-visible` trong Visibility Map bị xoá về `0` nên PostgreSQL vẫn phải nhảy vào bảng Heap xác minh MVCC cho từng dòng.
- **Cách phát hiện:** Soi `Heap Fetches` trong `EXPLAIN (ANALYZE, BUFFERS)` và kiểm tra `last_autovacuum`, `n_mod_since_analyze` trong `pg_stat_user_tables`.
- **Cách sửa:** Hạ ngưỡng autovacuum cho riêng bảng nóng (ví dụ `autovacuum_vacuum_scale_factor = 0.02`, `autovacuum_vacuum_insert_scale_factor = 0.05`).

### 6.3 BRIN mất tác dụng sau khi `UPDATE` hoặc backfill xáo trộn dữ liệu

- **Triệu chứng:** BRIN trên `order_events(created_at)` từng chạy dưới 20 ms, nhưng sau một đợt job chạy lại dữ liệu cũ (*backfill*) hoặc cập nhật hàng loạt, truy vấn lọc 1 ngày bỗng đọc gần như toàn bộ bảng.
- **Nguyên nhân:** Dữ liệu cũ và dữ liệu mới bị ghi trộn vào cùng các dải 128 page khiến cặp `[min, max]` của các block range phình rộng và chồng chéo nhau; BRIN không thể loại trừ dải nào.
- **Cách phát hiện:** Kiểm tra cột `correlation` trong `pg_stats` cho cột `created_at` (gần `1.0` hoặc `-1.0` mới tốt; tụt về gần `0` nghĩa là đã xáo trộn), hoặc thấy `Rows Removed by Index Recheck` khổng lồ trong `EXPLAIN ANALYZE`.
- **Cách sửa:** Chỉ dùng BRIN cho bảng gần như thuần append-only; nếu đã bị xáo trộn phải viết lại bảng sắp thứ tự hoặc chuyển sang **Partitioning theo thời gian** / B-Tree.

### 6.4 Xoá nhầm index thấy `idx_scan = 0` trên Primary mà quên kiểm tra Replica và `UNIQUE`

- **Triệu chứng:** Đội vận hành dọn index "thừa" trên Primary để tăng tốc ghi, lập tức các báo cáo trên Read Replica treo cứng hoặc dữ liệu trùng lặp lọt vào bảng.
- **Nguyên nhân:** Thống kê `pg_stat_user_indexes` được đếm **độc lập trên từng node** — một index có `idx_scan = 0` trên Primary hoàn toàn có thể đang gánh hàng nghìn truy vấn báo cáo trên Read Replica, mới bị reset bộ đếm, hoặc chỉ chạy vào kỳ đối soát cuối tháng. Ngoài ra, index bảo vệ ràng buộc `UNIQUE` vẫn đang làm nhiệm vụ chống trùng khi `INSERT` dù không ai quét nó lúc `SELECT`.
- **Cách phát hiện:** Đối chiếu `pg_stat_user_indexes` trên **cả Primary lẫn toàn bộ Read Replica** trong đủ một chu kỳ nghiệp vụ, và luôn lọc loại trừ `indisunique` / `indisprimary` từ `pg_index`.
- **Cách sửa:** Khi chắc chắn thừa mới xoá bằng `DROP INDEX CONCURRENTLY` và lưu sẵn câu `CREATE INDEX CONCURRENTLY` dự phòng trong runbook rollback.

:::pitfall Bẫy `OFFSET` lặp/sót dòng và `COUNT(*)` làm nghẽn DB
Ngoài việc chậm dần tuyến tính khi lật trang sâu, `LIMIT 20 OFFSET n` còn sinh lỗi nghiệp vụ khi dữ liệu thay đổi giữa hai lần bấm chuyển trang: 5 bản ghi mới chèn lên đầu sẽ đẩy 5 bản ghi cũ sang trang sau gây **lặp dòng**, còn xoá bớt bản ghi sẽ gây **sót dòng**. Đồng thời, gắn `Page<T>` của Spring Data lên bảng 50 triệu dòng khiến mỗi request phải chạy kèm `SELECT COUNT(*)` quét sạch dữ liệu. Hãy đổi sang `Window<T>` + `ScrollPosition.keyset()`.
:::

## 7. Trade-off, so sánh và khi nào không dùng

Mọi quyết định chọn loại index hay kỹ thuật phân trang đều phải cân đo rõ giữa **tốc độ đọc**, **chi phí ghi (write amplification, HOT Update)** và **dung lượng RAM/đĩa**.

**So sánh các loại Index nâng cao trên PostgreSQL:**

| Loại Index | Lưu trữ bên trong | Điểm mạnh nhất | Cái giá / Giới hạn |
|---|---|---|---|
| **B-Tree thường** | Cây cân bằng lưu `(khoá, TID)` toàn bảng | Đa năng: `=`, khoảng, `ORDER BY`, tiền tố | Phải nhảy vào Heap; to khi bảng hàng trăm triệu dòng |
| **Covering (`INCLUDE`)** | B-Tree + cột payload ở Leaf Page | Bỏ bước đọc Heap (**Index-Only Scan**) | Index to hơn; mất lợi thế nếu `VACUUM` chậm (`Heap Fetches` cao) |
| **Partial (`WHERE`)** | B-Tree chỉ chứa tập con dòng khớp | Nhỏ gấp trăm lần, ghi dòng ngoài tập không chạm cây | Chỉ khớp khi điều kiện query chứng minh được lúc plan (tránh `$1`) |
| **Expression** | B-Tree trên kết quả hàm `IMMUTABLE` | Hỗ trợ lọc biểu thức (`lower(email)`), có `pg_stats` riêng | Tính lại hàm mỗi lần ghi; query phải viết y hệt biểu thức |
| **GIN** | Inverted Index (`phần tử -> Posting List/Tree`) | Tìm cực nhanh bên trong `JSONB @>`, mảng, full-text | Ghi chậm, phình đĩa, không hỗ trợ `ORDER BY`, đột biến độ trễ khi flush `fastupdate` |
| **BRIN** | Bảng tóm tắt `(min, max)` mỗi dải 128 page | Siêu nhỏ (vài MB cho trăm GB), ghi gần như miễn phí | Vô dụng ngay khi dữ liệu không còn tương quan với thứ tự vật lý |
| **Hash** | Bảng băm ánh xạ hash 32-bit -> TID | Chỉ so sánh bằng `=` trên giá trị rất dài | Không hỗ trợ khoảng, `ORDER BY`, hay `UNIQUE` (thường B-Tree đã đủ) |

**So sánh hai chiến lược phân trang:**

| Tiêu chí | Offset (`LIMIT ... OFFSET`) | Keyset (`WHERE (c, id) < ...`) |
|---|---|---|
| **Tốc độ ở trang 5.000** | Chậm tuyến tính (đọc & bỏ 100.000 dòng) | Ổn định như trang 1 (~vài ms) |
| **Độ chính xác khi dữ liệu đổi** | Dễ lặp hoặc sót dòng | Ổn định tuyệt đối theo giá trị mốc |
| **Nhảy thẳng tới trang N bất kỳ** | Có | Không (chỉ Trang sau / Trang trước) |
| **Phù hợp cho** | Bảng nhỏ (< vài chục nghìn dòng), cần đánh số trang | Bảng lớn, feed, infinite scroll, API đối soát/export |

**Khi nào KHÔNG nên áp dụng các kỹ thuật trên:**
- **Không dùng Covering Index (`INCLUDE`)** khi cột thêm vào là văn bản/JSON dài (làm phình Leaf Page, tụt fan-out, mất cache RAM) hoặc cột bị `UPDATE` liên tục (giết chết HOT Update).
- **Không dùng GIN cho `JSONB`** khi ứng dụng chỉ lọc cố định theo 2–3 trường ổn định (ví dụ `color`, `brand`) — hãy tách chúng thành cột quan hệ chuẩn hoặc generated column đánh B-Tree, ghi nhanh và gọn hơn rất nhiều.
- **Không dùng BRIN** cho bảng có nhiều `UPDATE`/`DELETE` hoặc nạp dữ liệu lịch sử lộn xộn làm mất `correlation`.

Cây quyết định nhanh chọn loại index phù hợp:

```text
Kiểu dữ liệu & mẫu truy vấn chính là gì?
  |-- JSONB (@>), mảng, full-text --> GIN (jsonb_path_ops nếu chỉ @>)
  |-- Bảng log trăm GB thuần append-only, lọc theo ngày --> BRIN
  +-- Truy vấn quan hệ chuẩn (=, khoảng, ORDER BY) --> B-Tree:
        |-- Lọc tập con cố định (<5% bảng)? --> thêm WHERE (Partial)
        |-- Trả ít cột nhỏ, gọi dày đặc?   --> thêm INCLUDE (Covering)
        +-- Lọc theo hàm (lower...)?        --> Chuẩn hoá lúc ghi hoặc
                                                Expression Index
```

## 8. Checklist khi Review PR về Index nâng cao & Phân trang

- **Đánh đổi HOT Update đã được cân nhắc chưa?** Tránh đánh index (hoặc nhét vào `INCLUDE`) những cột bị cập nhật liên tục như `updated_at`; theo dõi tỉ lệ `n_tup_hot_upd / n_tup_upd` trong `pg_stat_user_tables`.
- **Truy vấn dùng Partial Index có truyền tham số động vào cột điều kiện không?** Phải viết hằng số tường minh (`status = 'PENDING'`) thay vì `:status` để không gãy khi gặp generic plan.
- **Phân trang bảng lớn đã bỏ `OFFSET` và `Page<T>` (`COUNT(*)`) chưa?** Ưu tiên `Window<T>` + `ScrollPosition.keyset()` với cột tie-breaker duy nhất `id` và index cùng chiều.
- **Toán tử truy vấn có khớp loại index không?** `JSONB` với GIN dùng `@>` (không dùng `->>`); Expression Index viết khớp từng ký tự biểu thức `IMMUTABLE`.
- **Tạo/xoá/tái tạo index trên bảng production đã an toàn chưa?** Luôn dùng `CREATE/DROP/REINDEX CONCURRENTLY` (PG 12+), theo dõi tiến độ qua `pg_stat_progress_create_index`, kiểm tra `pg_index.indisvalid`, và check `pg_stat_user_indexes` trên **cả Primary lẫn Read Replica** trước khi xoá.

## 9. Góc phỏng vấn

:::interview "Covering Index (`INCLUDE`), Partial Index và Index-Only Scan hoạt động thế nào? Khi nào dùng từng loại?"
Đi từ cấu trúc lưu trữ đến điều kiện vận hành:

- **Covering Index (`INCLUDE`, PG 11+)** lưu thêm các cột chỉ cần đọc ở **Leaf Page** (không đưa vào Root/Branch nên giữ nguyên độ cao cây và không tham gia sắp xếp hay `UNIQUE`). Nhờ có đủ cột ngay tại lá, PostgreSQL chọn **Index-Only Scan** để bỏ qua bước đọc Heap.
- **Visibility Map & `Heap Fetches`:** Vì mục index trong PostgreSQL không lưu thông tin MVCC, Index-Only Scan vẫn phải kiểm tra **Visibility Map** (1 bit `all-visible` mỗi Heap Page). Nếu page vừa bị `INSERT`/`UPDATE`/`DELETE` mà `VACUUM` chưa quét kịp, bit bị xoá về `0` và PostgreSQL vẫn phải nhảy vào Heap đọc kiểm tra — thể hiện ở con số `Heap Fetches` trong `EXPLAIN`.
- **Partial Index (`WHERE ...`)** chỉ đưa các dòng thoả điều kiện (ví dụ 0,2% đơn `PENDING` hoặc `deleted_at IS NULL`) vào cây B-Tree, giúp index nhỏ hơn hàng trăm lần, nằm gọn trên RAM và không tốn chi phí ghi cho 99,8% dòng còn lại.

**Follow-up hay gặp:**
- *"Vì sao đã bật `Index Only Scan` nhưng `Heap Fetches` vẫn gần bằng số dòng trả về?"* → Do bảng ghi/cập nhật dồn dập làm xoá bit `all-visible` nhanh hơn tốc độ `autovacuum` đánh dấu lại; cần tinh chỉnh hạ ngưỡng `autovacuum_vacuum_scale_factor` (và `autovacuum_vacuum_insert_scale_factor` trên PG 13+) cho riêng bảng đó.
- *"Partial Unique Index giải quyết bài toán thực tế nào?"* → Ràng buộc duy nhất có điều kiện mà `UNIQUE` thường không làm được, ví dụ *"mỗi khách chỉ có tối đa 1 giỏ hàng đang `OPEN`"* (`CREATE UNIQUE INDEX ON carts(customer_id) WHERE status = 'OPEN'`) hoặc *"email duy nhất giữa các tài khoản chưa xoá mềm"* (`WHERE deleted_at IS NULL`).

**Bị trừ điểm:** Khẳng định "Index-Only Scan không bao giờ đọc bảng gốc", hoặc tạo partial index nhưng câu SQL truyền `WHERE status = $1` mà không biết bẫy generic plan.
:::

:::interview "Index làm chậm thao tác ghi thế nào? Khi nào bạn chọn GIN và khi nào chọn BRIN thay cho B-Tree?"
- **Chi phí ghi & HOT Update:** Mỗi `INSERT`/`DELETE` và mỗi `UPDATE` trong PostgreSQL (do MVCC tạo TID mới) đều phải cập nhật **mọi** index của bảng — trừ khi thoả **HOT Update** (không sửa cột nào có index *và* Heap Page hiện tại còn chỗ trống, có thể tăng tỉ lệ bằng `fillfactor < 100`). Do đó bảng nhiều index hoặc đánh index lên cột hay đổi (`updated_at`) sẽ tụt tốc độ ghi mạnh.
- **GIN (Inverted Index):** Tách giá trị đa phần tử (`JSONB`, mảng, full-text) thành từng phần tử trong **Entry Tree** trỏ sang **Posting List / Posting Tree** chứa danh sách TID. Dùng cho `attributes @> '{"color":"red"}'` (ưu tiên `jsonb_path_ops` cho gọn). Đánh đổi là ghi chậm (phải dùng hàng đợi `fastupdate` pending list 4 MB) và chỉ chạy qua `Bitmap Index Scan`, không hỗ trợ `ORDER BY`.
- **BRIN (Block Range Index):** Chỉ lưu cặp `(min, max)` cho mỗi dải liên tiếp (mặc định 128 page = 1 MB). Index vài MB quản lý bảng hàng trăm GB, ghi gần như miễn phí — cực hợp cho bảng log/event chỉ chèn thêm theo thời gian.

**Follow-up hay gặp:**
- *"Nếu một bảng dùng BRIN trên `created_at` bị chạy job backfill/update xáo trộn dữ liệu thì chuyện gì xảy ra?"* → Các dòng cũ và mới trộn chung vào từng block range khiến khoảng `[min, max]` phình rộng và chồng chéo nhau; BRIN mất khả năng loại trừ dải và truy vấn buộc phải đọc gần như cả bảng (nhìn thấy `correlation` tụt về gần 0 trong `pg_stats`). Khi đó cần Partitioning theo thời gian hoặc B-Tree.
- *"Khi nào nên tách trường trong `JSONB` ra cột thường thay vì đánh GIN?"* → Khi có một vài thuộc tính cố định xuất hiện trong hầu hết truy vấn lọc/sắp xếp (như `status`, `price`, `brand`); tách ra cột thường đánh B-Tree cho phép vừa lọc vừa `ORDER BY`, ghi nhanh hơn và index gọn hơn GIN rất nhiều.

**Bị trừ điểm:** Đánh GIN cho truy vấn `attributes->>'color' = 'red'` (sai toán tử), hoặc đề xuất dùng BRIN cho bảng có nhiều `UPDATE` ngẫu nhiên.
:::

:::interview "Vì sao `OFFSET` sâu chậm? Bạn thiết kế phân trang và xử lý `COUNT(*)` cho bảng 50 triệu dòng thế nào?"
- **Vấn đề của `OFFSET`:** B-Tree không lưu vị trí đếm thứ tự, nên `LIMIT 20 OFFSET 100000` bắt buộc database phải đọc và vứt bỏ 100.000 dòng đầu rồi mới lấy 20 dòng — thời gian tăng tuyến tính theo độ sâu. Ngoài ra, nếu có dòng mới chèn lên đầu giữa hai lần chuyển trang, `OFFSET` làm dịch chuyển vị trí gây **lặp dòng** (hoặc **sót dòng** nếu có xoá).
- **Giải pháp Keyset (Seek) Pagination:** Ghi nhớ mốc giá trị dòng cuối trang trước và nhảy thẳng xuống B-Tree bằng row comparison `WHERE (created_at, id) < ($1, $2) ORDER BY created_at DESC, id DESC LIMIT 20` trên index `(created_at DESC, id DESC)`. Thời gian đọc trang 5.000 nhanh ngang trang 1 và không bị xê dịch dữ liệu; đánh đổi là không nhảy trực tiếp tới số trang N bất kỳ.
- **Xử lý `COUNT(*)`:** Trên PostgreSQL, `COUNT(*)` chính xác phải quét dữ liệu để kiểm tra MVCC nên rất chậm trên 50 triệu dòng. Thay thế bằng chỉ báo "có trang sau" (lấy `LIMIT 21`, giống `Window.hasNext()` của Spring Data 3.1+), ước lượng từ `pg_class.reltuples`, giới hạn đếm `LIMIT 1001` hiện `"1.000+"`, hoặc bảng đếm riêng cập nhật định kỳ.

**Follow-up hay gặp:**
- *"Vì sao Keyset bắt buộc phải thêm cột `id` vào sau `created_at`?"* → Vì nhiều bản ghi có thể trùng `created_at`; cột duy nhất `id` đóng vai trò **tie-breaker** đảm bảo thứ tự toàn phần duy nhất, tránh bỏ sót dòng trùng timestamp nằm ngay ranh giới hai trang.
- *"Nếu sản phẩm bắt buộc cho người dùng nhảy tới trang bất kỳ thì sao?"* → Giới hạn độ sâu tối đa (ví dụ chỉ cho nhảy trong 50–100 trang đầu như cách nhiều sàn TMĐT làm), hoặc chuyển bài toán tìm kiếm/phân trang sâu sang search engine chuyên dụng như Elasticsearch.

**Bị trừ điểm:** Trả lời "thêm index là `OFFSET` sẽ hết chậm", quên tie-breaker `id` trong keyset, hoặc vẫn trả `totalPages` chính xác từ `SELECT COUNT(*)` cho mọi request trên bảng hàng chục triệu dòng.
:::

## Key takeaways

- Covering Index (`INCLUDE`) cho phép Index-Only Scan bỏ đọc Heap, nhưng phụ thuộc Visibility Map nên cần autovacuum chạy đều để giữ `Heap Fetches` thấp.
- Partial Index chỉ lập cây trên tập con cố định giúp nhỏ hơn hàng trăm lần; phải viết hằng số khớp điều kiện trong SQL để không gãy ở generic plan.
- GIN lập chỉ mục đảo ánh xạ phần tử sang Posting List cho `JSONB @>`/mảng/full-text; BRIN lưu min/max từng dải 128 page cho bảng append-only.
- Mỗi index tăng chi phí ghi và dễ phá HOT Update; tránh index cột cập nhật liên tục và kiểm tra cả Primary lẫn Read Replica trước khi `DROP CONCURRENTLY`.
- `OFFSET` sâu chậm tuyến tính và lặp/sót dòng khi dữ liệu đổi; hãy dùng Keyset Pagination với `(cột_sắp_xếp, id)` và `Window`/`ScrollPosition` thay `COUNT(*)`.
