---
id: art-database-index-advanced
slug: database-index-advanced
title: "Index nâng cao: covering, partial, expression, GIN/BRIN và phân trang bảng lớn"
summary: "Các loại index ngoài B-Tree cơ bản: covering index và index-only scan, partial index, expression index, GIN và BRIN; chi phí ghi của index; vì sao OFFSET sâu chậm và cách phân trang bằng keyset."
topic: database
subtopic: "Index"
level: intermediate
readTimeMin: 25
tags: [index, covering-index, partial-index, gin, brin, index-only-scan, keyset-pagination]
updatedAt: 2026-11-13
relatedQuestions: [q-database-15, q-database-16, q-database-30]
relatedArticles: [database-index-basics, postgres-explain-analyze, database-partitioning-sharding]
---

Index B-Tree một cột giải quyết được phần lớn truy vấn đơn giản. Khi bảng lên hàng chục triệu dòng, những truy vấn còn lại cần công cụ tinh hơn: index chứa sẵn mọi cột cần đọc để không phải chạm vào bảng, index chỉ cho một phần dữ liệu, index trên biểu thức, index cho JSON hay cho dữ liệu chuỗi thời gian. Cùng với đó là cái giá ít ai tính: mỗi index làm mọi lần ghi chậm hơn, và trang danh sách phân trang bằng `OFFSET` chậm dần theo số trang.

## 1. Tổng quan: index nâng cao là gì và tại sao cần

Mục này trả lời: khi nào index B-Tree cơ bản không đủ, có những công cụ nào, và cái giá của chúng.

### 1.1 Vấn đề cần giải quyết

Bảng `orders` của **ShopNow** có 50 triệu dòng, `order_events` (lịch sử thay đổi trạng thái) có 800 triệu dòng. Bốn vấn đề:

- API đếm và liệt kê đơn `PENDING` của một kho chạy mỗi 10 giây, đã có index nhưng vẫn đọc hàng chục nghìn page từ bảng.
- Index trên `orders(status)` to 1,2 GB, trong khi truy vấn chỉ quan tâm 0,2% đơn đang ở trạng thái `PENDING`.
- Tìm sản phẩm theo thuộc tính lưu trong cột `jsonb` (`attributes->>'color' = 'red'`) luôn đọc cả bảng.
- Trang quản trị đơn hàng: trang 1 mất 20 ms, trang 5.000 mất 4 giây.

### 1.2 Index nâng cao là gì

Đây là nhóm kỹ thuật index vượt ra ngoài "một B-Tree trên một cột":

- **Covering index**: index chứa thêm các cột cần **đọc** (không chỉ cột cần lọc), để database trả kết quả ngay từ index mà không vào bảng (**index-only scan**).
- **Partial index**: index chỉ chứa các dòng thoả một điều kiện (`WHERE status = 'PENDING'`).
- **Expression index**: index trên kết quả một biểu thức (`lower(email)`).
- **Loại index khác B-Tree**: **GIN** (cho giá trị chứa nhiều phần tử: `jsonb`, mảng, full-text), **BRIN** (cho bảng rất lớn mà giá trị tăng dần theo vị trí lưu, như thời gian), **Hash** (chỉ so sánh bằng).

Hình dung thư viện có nhiều loại mục lục: mục lục ghi cả tóm tắt nội dung để khỏi lấy sách ra (covering), mục lục riêng cho sách mới nhập (partial), mục lục theo từ khoá xuất hiện bên trong sách (GIN), và một bảng ghi "kệ 1–50 chứa sách xuất bản năm 2020" thay vì liệt kê từng cuốn (BRIN). Phép so sánh dừng ở chỗ: mỗi mục lục mới làm việc **nhập sách mới** chậm hơn, vì phải cập nhật thêm một chỗ.

### 1.3 Dùng để làm gì

- **Covering index**: API đọc nhiều lần một vài cột (danh sách đơn của khách, đếm đơn theo trạng thái).
- **Partial index**: truy vấn chỉ quan tâm một phần nhỏ dữ liệu (đơn đang xử lý, bản ghi chưa xoá mềm).
- **Expression index**: tìm không phân biệt hoa thường, tìm theo ngày của một `timestamptz`.
- **GIN**: tìm trong `jsonb`, mảng tag, full-text search.
- **BRIN**: bảng log, sự kiện, metric khổng lồ truy vấn theo khoảng thời gian.
- **Keyset pagination**: phân trang danh sách dài, feed, API cuộn vô hạn.

### 1.4 Vì sao chọn (và khi nào không)

| Kỹ thuật | Lợi | Giá | Không nên dùng khi |
|---|---|---|---|
| Covering (`INCLUDE`) | Bỏ được lần đọc bảng | Index to hơn | Cột thêm vào lớn hoặc thay đổi liên tục |
| Partial | Index nhỏ, nhanh | Chỉ dùng được với truy vấn có cùng điều kiện | Điều kiện truy vấn thay đổi thất thường |
| Expression | Dùng được index cho biểu thức | Biểu thức tính lại mỗi lần ghi | Có thể chuẩn hoá dữ liệu lúc ghi |
| GIN | Tìm bên trong giá trị phức hợp | Ghi chậm hơn đáng kể, index to | Chỉ tìm theo vài thuộc tính cố định (tách thành cột) |
| BRIN | Cực nhỏ (vài MB cho bảng trăm GB) | Chỉ hiệu quả khi dữ liệu tương quan với vị trí lưu | Dữ liệu được cập nhật lung tung, không theo thứ tự |

**Khi nào không nên thêm index:** bảng ghi rất nhiều mà truy vấn đọc hiếm; mỗi index thêm vào làm mọi `INSERT` chậm hơn (mục 3.4).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Index B-Tree](database-index-basics).

- **Mục 2**: thuật ngữ (index-only scan, visibility map, GIN, BRIN, HOT update, keyset...).
- **Mục 3**: index-only scan hoạt động ra sao; partial và expression index; GIN, BRIN; chi phí ghi; vì sao `OFFSET` chậm.
- **Mục 4**: giải bốn vấn đề của ShopNow.
- **Mục 5–6**: các bẫy; bảng chọn loại index.
- **Mục 7**: theo dõi index trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được loại index phù hợp cho từng truy vấn, đánh giá được chi phí ghi, và phân trang bảng lớn không chậm dần.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Covering index** | Index chứa mọi cột truy vấn cần | `(warehouse_id, status) INCLUDE (created_at)` |
| **Index-only scan** | Trả kết quả từ index, không đọc heap | Đếm đơn theo trạng thái |
| **Visibility map** | Bản đồ đánh dấu page nào chỉ chứa dòng "ai cũng thấy được" | Cập nhật bởi VACUUM |
| **Partial index** | Index có `WHERE` | `WHERE status = 'PENDING'` |
| **Expression index** | Index trên biểu thức | `(lower(email))` |
| **GIN** | Generalized Inverted Index: mỗi phần tử trỏ tới các dòng chứa nó | `jsonb`, mảng, `tsvector` |
| **BRIN** | Block Range Index: lưu min/max cho mỗi nhóm page | `created_at` của bảng log |
| **HOT update** | Cập nhật không đụng cột được index, dòng mới nằm cùng page: không phải cập nhật index | Đổi `note` của đơn |
| **Offset pagination** | `LIMIT n OFFSET m` | Trang thứ m/n |
| **Keyset pagination** | Lấy trang sau bằng điều kiện "sau giá trị cuối" | `WHERE (created_at, id) < (...)` |

**Mô hình tư duy:** mỗi index là **một bản sao dữ liệu đã sắp xếp theo một cách khác**. Thêm index là đổi **dung lượng và tốc độ ghi** lấy **tốc độ đọc** cho một kiểu truy vấn cụ thể. Index tốt là index phục vụ đúng truy vấn chạy nhiều nhất với bản sao nhỏ nhất.

## 3. Cơ chế hoạt động

Mục này giải thích từng kỹ thuật, bắt đầu từ index-only scan.

### 3.1 Index-only scan và visibility map

Một Index Scan bình thường đọc index để lấy vị trí dòng, rồi **vào heap** đọc dòng đó. Nếu index đã chứa mọi cột truy vấn cần, database có thể bỏ qua heap. Nhưng PostgreSQL còn một điều phải kiểm tra: dòng đó có **nhìn thấy được** với transaction hiện tại không (thông tin này nằm ở heap, do MVCC; xem bài MVCC). Nó dùng **visibility map**: mỗi page heap có một bit cho biết "mọi dòng trong page này đều nhìn thấy được với mọi transaction".

```flow
title: Index-only scan đếm đơn PENDING của kho HN
actors: Executor, Covering index, Visibility map, Heap
Executor -> Covering index: tìm (warehouse_id = 'HN', status = 'PENDING') | Index chứa đủ các cột truy vấn cần nên không cần đọc dòng từ bảng.
Covering index --> Executor: 1.200 mục kèm created_at | Dữ liệu cần trả về đã nằm trong index (cột INCLUDE).
Executor -> Visibility map: page heap 8.120 có "all-visible"? | Phải chắc dòng nhìn thấy được với transaction hiện tại.
Visibility map --> Executor: có | Page đã được VACUUM đánh dấu; dùng thẳng dữ liệu từ index, không chạm heap.
Executor -> Visibility map: page heap 9.007 có "all-visible"? | Page này vừa bị cập nhật, bit đã bị xoá.
Visibility map --> Executor: không
Executor -> Heap: đọc page 9.007 để kiểm tra | Chỉ những page "chưa sạch" mới phải đọc heap; trong EXPLAIN đếm ở dòng Heap Fetches.
note: Bảng cập nhật nhiều mà VACUUM chạy không kịp thì Heap Fetches tăng và index-only scan mất lợi thế
```

Vòng đời của bit "all-visible" quyết định index-only scan có hiệu quả hay không:

1. **VACUUM bật bit** cho một page khi kiểm tra thấy mọi dòng trong page đều đã commit và nhìn thấy được với mọi transaction đang chạy.
2. **Bất kỳ thay đổi nào** trên page (`INSERT`, `UPDATE`, `DELETE`) **xoá bit** ngay lập tức.
3. Page bị xoá bit phải đợi lần VACUUM tiếp theo mới sạch lại.

Hệ quả: bảng chỉ chèn thêm (append-only) trước PostgreSQL 13 gần như không bao giờ được autovacuum quét (vì không có dòng chết), nên page mới không bao giờ được đánh dấu và index-only scan luôn phải đọc heap. Từ PostgreSQL 13, autovacuum cũng chạy theo số dòng **được chèn** (`autovacuum_vacuum_insert_threshold`, `autovacuum_vacuum_insert_scale_factor`), giải quyết trường hợp này.

**Cột `INCLUDE`** (PostgreSQL 11+) chỉ được lưu ở page lá, không nằm trong khoá: không làm cây cao thêm, không ảnh hưởng thứ tự sắp xếp, nhưng cũng **không dùng để tìm hay sắp xếp** được. Cột nào dùng trong `WHERE` hoặc `ORDER BY` phải nằm trong phần khoá; cột chỉ cần trả về thì đưa vào `INCLUDE`. Với index `UNIQUE`, cột `INCLUDE` không tham gia kiểm tra trùng.

MySQL InnoDB không có visibility map: index phụ đã ngầm chứa khoá chính, và InnoDB kiểm tra tính hiển thị bằng mã transaction lớn nhất từng sửa page index; page mới bị sửa thì phải tra clustered index. Ý tưởng "covering index" vì vậy dùng được ở cả hai database, với chi tiết khác nhau.

### 3.2 Partial và expression index

**Partial index** chỉ lưu các dòng thoả điều kiện:

1. Khi ghi một dòng, database kiểm tra điều kiện của index; không thoả thì không thêm vào index.
2. Khi truy vấn, planner chỉ dùng index nếu điều kiện của truy vấn **chứng minh được** là nằm trong điều kiện của index (`WHERE status = 'PENDING' AND warehouse_id = ...` dùng được index `WHERE status = 'PENDING'`).

Index chỉ chứa 0,2% đơn đang xử lý nhỏ hơn hàng trăm lần so với index trên cả cột `status`.

**Expression index** lưu kết quả biểu thức thay cho giá trị cột. Truy vấn phải dùng **đúng biểu thức đó** (`lower(email) = ...`) thì planner mới khớp được.

Ba chi tiết của hai loại index này dễ gây bất ngờ:

1. **Tham số làm hỏng việc chứng minh.** Planner phải chứng minh điều kiện truy vấn nằm trong điều kiện của partial index **lúc lập kế hoạch**. Câu `WHERE status = $1` với generic plan (bài Thực thi truy vấn, mục prepared statement) không biết `$1` là `'PENDING'`, nên không dùng được partial index `WHERE status = 'PENDING'`. Trong code, giá trị nằm trong điều kiện của index nên viết **cố định** trong câu SQL (`WHERE status = 'PENDING' AND warehouse_id = ?`), không truyền qua tham số.
2. **Biểu thức phải là `IMMUTABLE`:** cùng đầu vào luôn cho cùng kết quả. `lower(email)` hợp lệ; `created_at::date` trên cột `timestamptz` thì không, vì kết quả phụ thuộc múi giờ của phiên. Muốn index theo ngày phải ghi rõ múi giờ: `((created_at AT TIME ZONE 'Asia/Ho_Chi_Minh')::date)`, và truy vấn phải dùng đúng biểu thức đó.
3. **Expression index có statistics riêng.** `ANALYZE` thu thập phân bố của giá trị biểu thức, nên planner ước lượng đúng hơn cho điều kiện trên biểu thức, kể cả khi cuối cùng nó không dùng index. Đây đôi khi là lý do tạo expression index chỉ để sửa ước lượng.

Ngoài ra, partial index `UNIQUE` cho phép ràng buộc duy nhất có điều kiện: "mỗi khách chỉ có tối đa một giỏ hàng đang mở" là `CREATE UNIQUE INDEX ... ON carts (customer_id) WHERE status = 'OPEN'`.

### 3.3 GIN và BRIN

**GIN** là index đảo (inverted index): thay vì "mỗi dòng có giá trị gì", nó lưu "mỗi **phần tử** nằm ở những dòng nào". Với `jsonb`, mỗi cặp khoá/giá trị là một phần tử; với mảng tag, mỗi tag là một phần tử. Truy vấn `attributes @> '{"color": "red"}'` tra phần tử `color: red` rồi lấy danh sách dòng. Đổi lại, mỗi lần ghi một dòng phải cập nhật nhiều mục trong GIN (một cho mỗi phần tử), nên GIN ghi chậm; PostgreSQL giảm bớt bằng hàng đợi "pending list" (`fastupdate`).

**BRIN** chia bảng thành các nhóm page liên tiếp (mặc định 128 page) và chỉ lưu **min/max** của cột cho mỗi nhóm. Với bảng `order_events` mà dòng mới luôn được chèn vào cuối và `created_at` tăng dần, mỗi nhóm page tương ứng một khoảng thời gian hẹp. Truy vấn "sự kiện ngày 13/11" chỉ đọc các nhóm có khoảng min/max chứa ngày đó. Index BRIN cho bảng hàng trăm GB chỉ vài MB, nhưng vô dụng nếu dữ liệu không được lưu theo thứ tự tương quan với cột.

Bên trong GIN (rút gọn): mỗi phần tử là một khoá trong một B-Tree; khoá trỏ tới **posting list** (danh sách TID đã sắp xếp, được nén) hoặc, khi danh sách quá dài, một **posting tree** riêng. Truy vấn nhiều điều kiện (`color = red` **và** `size = M`) lấy hai danh sách rồi giao nhau. Vì kết quả là tập TID không theo thứ tự nào, GIN chỉ được dùng qua **Bitmap Index Scan**, không phục vụ `ORDER BY`.

Với `fastupdate = on` (mặc định), mục mới được ghi nhanh vào **pending list** chưa sắp xếp; danh sách này được gộp vào cây chính khi VACUUM chạy hoặc khi vượt `gin_pending_list_limit` (mặc định 4 MB). Hệ quả: phần lớn `INSERT` nhanh, nhưng thỉnh thoảng một `INSERT` xui xẻo phải gộp cả danh sách và chậm hẳn; truy vấn cũng phải quét pending list tuần tự. Hệ thống cần độ trễ ghi ổn định có thể tắt `fastupdate` và chấp nhận mỗi lần ghi chậm hơn một chút.

Bên trong BRIN: mỗi **khoảng** gồm `pages_per_range` page liên tiếp (mặc định 128 page, tức 1 MB) được tóm tắt thành một bản ghi min/max. Truy vấn tạo bitmap **lossy** gồm mọi page của các khoảng có thể chứa giá trị, rồi đọc và kiểm tra lại từng dòng (`Recheck Cond`, `Rows Removed by Index Recheck`). Khoảng mới ở cuối bảng chưa được tóm tắt cho tới khi VACUUM chạy hoặc khi tạo index với `autosummarize = on`; khoảng chưa tóm tắt luôn bị đọc. PostgreSQL 14 thêm lớp toán tử `minmax_multi_ops` lưu nhiều khoảng con thay vì một cặp min/max, chịu được một ít dòng lệch thứ tự.

### 3.4 Chi phí ghi của index

Mỗi `INSERT` vào `orders` phải chèn thêm một mục vào **mọi** index của bảng. Mỗi `UPDATE` (với MVCC của PostgreSQL, tạo một phiên bản dòng mới) cũng phải thêm mục vào mọi index, **trừ** khi đủ hai điều kiện của **HOT update**: không cột nào được index bị thay đổi, và page hiện tại còn chỗ cho phiên bản mới. Hệ quả thực tế:

- Bảng có 10 index ghi chậm hơn đáng kể bảng có 3 index.
- Index trên cột hay bị cập nhật (`updated_at`, `status`) làm mất HOT update cho mọi lần cập nhật cột đó.
- Index không ai dùng vẫn tốn chi phí ghi, dung lượng và RAM.

Muốn tăng tỉ lệ HOT update cho bảng cập nhật nhiều, có thể để chừa chỗ trống trong mỗi page bằng `fillfactor` (ví dụ `ALTER TABLE orders SET (fillfactor = 90)`: chỉ lấp đầy 90% page khi chèn, phần còn lại dành cho phiên bản mới). Thiết lập chỉ áp cho dữ liệu ghi sau đó; dữ liệu cũ cần viết lại bảng mới hưởng lợi. Tỉ lệ HOT hiện tại xem bằng `n_tup_hot_upd / n_tup_upd` trong `pg_stat_user_tables`.

### 3.5 Vì sao `OFFSET` sâu chậm

`ORDER BY created_at DESC LIMIT 20 OFFSET 100000` không thể "nhảy" tới vị trí 100.000. Database phải đọc và **bỏ qua** 100.000 dòng đầu theo thứ tự, rồi mới trả 20 dòng. Trang càng sâu càng chậm, tăng tuyến tính.

**Keyset pagination** dùng giá trị của dòng cuối trang trước làm điểm bắt đầu. Với index trên `(created_at, id)`, database tìm thẳng tới điểm đó trong B-Tree rồi đọc 20 dòng tiếp theo, bất kể là trang thứ mấy.

```flow
title: Trang thứ 5.000: OFFSET so với keyset
actors: AdminAPI, PostgreSQL, Index created_at_id
AdminAPI -> PostgreSQL: ORDER BY created_at DESC LIMIT 20 OFFSET 99980 | Cách offset: yêu cầu trang thứ 5.000.
PostgreSQL -> Index created_at_id: đọc 100.000 mục đầu theo thứ tự | Phải đi qua và bỏ đi 99.980 mục chỉ để tới đúng vị trí.
PostgreSQL --> AdminAPI: 20 dòng sau 4 giây | Càng về sau càng chậm; dữ liệu mới chèn còn làm lặp hoặc sót dòng giữa các trang.
AdminAPI -> PostgreSQL: WHERE (created_at, id) < (cuối trang trước) LIMIT 20 | Cách keyset: gửi giá trị của dòng cuối trang trước làm con trỏ.
PostgreSQL -> Index created_at_id: tìm thẳng tới điểm (created_at, id) | B-Tree đi từ root tới đúng vị trí qua vài page.
PostgreSQL --> AdminAPI: 20 dòng sau 2 ms | Trang nào cũng nhanh như nhau.
```

Điều kiện `(created_at, id) < ($1, $2)` là **so sánh bộ giá trị** (row comparison) theo thứ tự từ điển: so `created_at` trước, chỉ khi bằng nhau mới so `id`. Nó tương đương `created_at < $1 OR (created_at = $1 AND id < $2)`, nhưng chỉ dạng viết gộp mới được PostgreSQL dùng thẳng làm điểm bắt đầu trên index `(created_at, id)`; dạng `OR` thường cho plan kém hơn. Cách này yêu cầu mọi cột sắp xếp **cùng chiều** (cùng `DESC` hoặc cùng `ASC`). Sắp xếp trộn chiều (`created_at DESC, id ASC`) không viết được bằng một phép so sánh bộ, phải dùng dạng `OR` hoặc đổi thiết kế.

Keyset cũng ổn định hơn khi dữ liệu thay đổi giữa hai lần tải trang: đơn mới chèn vào đầu danh sách không đẩy các dòng cũ sang trang sau (với `OFFSET` thì có, gây lặp dòng), vì điểm bắt đầu là một giá trị chứ không phải một vị trí.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây giải bốn vấn đề của ShopNow. Mọi index trên bảng production lớn nên tạo bằng `CREATE INDEX CONCURRENTLY`.

### 4.1 Covering + partial index cho đơn đang xử lý

API của kho chỉ hỏi về đơn `PENDING`, lọc theo kho, cần `id` và `created_at`:

```sql
CREATE INDEX CONCURRENTLY orders_pending_wh_idx
    ON orders (warehouse_id, created_at)
    INCLUDE (id)                                   -- cột chỉ cần đọc, không cần sắp xếp
    WHERE status = 'PENDING';                      -- chỉ 0,2% bảng

EXPLAIN (ANALYZE, BUFFERS)
SELECT id, created_at FROM orders
WHERE status = 'PENDING' AND warehouse_id = 'HN'
ORDER BY created_at;
```

```text
Index Only Scan using orders_pending_wh_idx on orders (actual time=0.02..0.41 rows=1200)
  Index Cond: (warehouse_id = 'HN')
  Heap Fetches: 12
  Buffers: shared hit=18
```

Index nhỏ (chỉ chứa đơn đang xử lý), trả kết quả gần như hoàn toàn từ index (`Heap Fetches: 12`). Index 1,2 GB trên `status` có thể xoá nếu không truy vấn nào khác dùng nó.

### 4.2 GIN cho thuộc tính `jsonb`

Tìm sản phẩm theo thuộc tính linh hoạt (màu, kích cỡ) lưu trong `products.attributes`:

```sql
CREATE INDEX CONCURRENTLY products_attributes_gin
    ON products USING gin (attributes jsonb_path_ops);

SELECT id, name FROM products
WHERE attributes @> '{"color": "red", "size": "M"}';      -- toán tử chứa: dùng được GIN
```

`jsonb_path_ops` nhỏ và nhanh hơn lớp mặc định nhưng chỉ hỗ trợ toán tử chứa `@>` (và các toán tử jsonpath `@?`, `@@`), không hỗ trợ kiểm tra khoá tồn tại như `?`. Viết điều kiện kiểu `attributes->>'color' = 'red'` sẽ **không** dùng GIN này; khi chỉ có vài thuộc tính hay tìm, tách chúng thành cột thường với B-Tree thường đơn giản hơn.

### 4.3 BRIN cho bảng sự kiện khổng lồ

```sql
CREATE INDEX CONCURRENTLY order_events_created_brin
    ON order_events USING brin (created_at);

SELECT count(*) FROM order_events
WHERE created_at >= '2026-11-13' AND created_at < '2026-11-14';
```

Index chỉ vài MB cho 800 triệu dòng vì bảng này chỉ chèn thêm theo thời gian. Nếu bảng thường xuyên bị cập nhật hoặc xoá lung tung, tương quan giữa vị trí lưu và `created_at` mất dần và BRIN hết tác dụng; khi đó partition theo thời gian là lựa chọn tốt hơn (bài Partitioning).

### 4.4 Keyset pagination

Trang đầu và các trang sau của danh sách đơn quản trị:

```sql
CREATE INDEX CONCURRENTLY orders_created_id_idx ON orders (created_at DESC, id DESC);

-- Trang đầu
SELECT id, status, created_at FROM orders
ORDER BY created_at DESC, id DESC
LIMIT 20;

-- Trang sau: client gửi lại (created_at, id) của dòng cuối trang trước
SELECT id, status, created_at FROM orders
WHERE (created_at, id) < ($1, $2)
ORDER BY created_at DESC, id DESC
LIMIT 20;
```

Thêm `id` vào khoá sắp xếp để thứ tự là **duy nhất** (nhiều đơn có thể cùng `created_at`). API trả về "con trỏ" (cursor) mã hoá `(created_at, id)` thay vì số trang.

**Đếm tổng:** `SELECT count(*)` trên bảng 50 triệu dòng phải duyệt toàn bộ (MVCC buộc kiểm tra từng dòng có nhìn thấy được không). Giao diện thường không cần con số chính xác: dùng ước lượng từ thống kê (`SELECT reltuples FROM pg_class WHERE relname = 'orders'`), hiển thị "hơn 10.000 kết quả", hoặc duy trì bảng đếm riêng.

### 4.5 Keyset pagination với Spring Data JPA

Từ Spring Data 3.1, repository hỗ trợ cuộn theo keyset bằng `ScrollPosition` và kết quả kiểu `Window`, không cần tự viết điều kiện so sánh:

```java
public interface OrderRepository extends JpaRepository<Order, Long> {

    // Spring Data tự sinh điều kiện keyset từ ORDER BY và vị trí đã cuộn tới
    Window<Order> findFirst20ByOrderByCreatedAtDescIdDesc(ScrollPosition position);
}

@Service
public class AdminOrderQuery {

    private final OrderRepository orders;

    public AdminOrderQuery(OrderRepository orders) {
        this.orders = orders;
    }

    public Window<Order> firstPage() {
        return orders.findFirst20ByOrderByCreatedAtDescIdDesc(ScrollPosition.keyset());
    }

    public Window<Order> nextPage(Window<Order> previous) {
        ScrollPosition last = previous.positionAt(previous.size() - 1);   // giữ (createdAt, id) của dòng cuối
        return orders.findFirst20ByOrderByCreatedAtDescIdDesc(last);
    }
}
```

Các điểm cần đúng:

1. **Sắp xếp phải kết thúc bằng khoá duy nhất** (`IdDesc`), giống bản SQL ở mục 4.4.
2. **Index phải khớp thứ tự sắp xếp** (`orders_created_id_idx` ở mục 4.4); Spring Data chỉ sinh câu truy vấn, không đảm bảo có index.
3. **Vị trí trả cho client** là các giá trị `createdAt` và `id` trong `KeysetScrollPosition.getKeys()`; mã hoá chúng (ví dụ Base64 của JSON) thành chuỗi `cursor` trong API, và kiểm tra lại khi nhận về.
4. `window.hasNext()` cho biết còn trang sau mà không cần `count(*)`.

Kiểm chứng: bật log SQL ở môi trường test (`logging.level.org.hibernate.SQL=DEBUG`) để xem câu sinh ra có điều kiện so sánh trên `created_at` và `id`, rồi chạy câu đó với `EXPLAIN` để chắc plan là Index Scan trên `orders_created_id_idx` và không có node `Sort`.

### 4.6 Email không phân biệt hoa thường: expression index kèm ràng buộc

Khách đăng ký `An@ShopNow.vn` rồi lại đăng ký `an@shopnow.vn`: với `UNIQUE (email)` thường, hai giá trị khác nhau nên đều được chấp nhận. Một **unique expression index** vừa chặn trùng vừa phục vụ tìm kiếm khi đăng nhập:

```sql
CREATE UNIQUE INDEX CONCURRENTLY customers_email_lower_uq
    ON customers (lower(email));

-- Đăng nhập: phải dùng đúng biểu thức lower(email) để planner khớp index
SELECT id, password_hash FROM customers WHERE lower(email) = lower($1);
```

Quy trình áp dụng trên bảng đã có dữ liệu:

1. Tìm các nhóm đang trùng sau khi chuẩn hoá: `SELECT lower(email), count(*) FROM customers GROUP BY 1 HAVING count(*) > 1;`. Có trùng thì `CREATE UNIQUE INDEX` sẽ thất bại (và để lại index INVALID khi dùng `CONCURRENTLY`), nên phải gộp tài khoản trước.
2. Tạo index như trên, rồi kiểm tra `indisvalid`.
3. Sửa code truy vấn dùng `lower(email)`, hoặc chuẩn hoá email thành chữ thường ngay khi ghi để mọi truy vấn đơn giản hơn.

Một lựa chọn khác là kiểu dữ liệu `citext` (extension) so sánh không phân biệt hoa thường mà không cần viết `lower()`; hoặc collation không phân biệt hoa thường (PostgreSQL 12+ với ICU, `deterministic = false`). Cả hai đều có giới hạn riêng (ví dụ collation không xác định không dùng được với `LIKE` trước PostgreSQL 18), nên với email, chuẩn hoá chữ thường lúc ghi thường là cách đơn giản nhất.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm index "có mà như không" hoặc làm hệ thống ghi chậm dần.

### 5.1 Truy vấn không khớp điều kiện của partial index

- **Triệu chứng:** đã tạo partial index nhưng `EXPLAIN` vẫn Seq Scan.
- **Nguyên nhân:** truy vấn dùng tham số cho cột trong điều kiện (`status = $1`), planner không chứng minh được giá trị là `'PENDING'` lúc lập plan dùng chung.
- **Cách sửa:** viết hằng số trong truy vấn cho điều kiện của partial index, hoặc tạo index thường.

### 5.2 Index-only scan nhưng Heap Fetches rất lớn

- **Triệu chứng:** plan là Index Only Scan mà vẫn chậm, `Heap Fetches` gần bằng số dòng.
- **Nguyên nhân:** visibility map chưa được cập nhật do autovacuum chạy không kịp với tốc độ ghi.
- **Cách sửa:** điều chỉnh autovacuum cho bảng đó (ngưỡng thấp hơn), xem bài MVCC.

### 5.3 Index thừa và trùng

- **Triệu chứng:** ghi chậm, bảng ít HOT update, dung lượng index lớn hơn bảng.
- **Nguyên nhân:** index trùng (`(a)` khi đã có `(a, b)`), index không bao giờ được dùng, index trên cột cập nhật liên tục.
- **Cách phát hiện:** `pg_stat_user_indexes.idx_scan = 0` sau nhiều tuần (kiểm tra cả replica); tỉ lệ `n_tup_hot_upd / n_tup_upd` thấp trong `pg_stat_user_tables`.
- **Cách sửa:** xoá index thừa bằng `DROP INDEX CONCURRENTLY`.

:::pitfall OFFSET và dữ liệu thay đổi
Ngoài chậm, phân trang bằng `OFFSET` còn sai khi dữ liệu thay đổi giữa hai lần gọi: một đơn mới chèn lên đầu làm mọi dòng dịch xuống, người dùng thấy lại một đơn ở trang sau hoặc bỏ sót một đơn. Keyset pagination không gặp vấn đề này vì nó bám theo giá trị chứ không theo vị trí.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn loại index:**

| Truy vấn | Index |
|---|---|
| `=`, khoảng, `ORDER BY` trên cột thường | B-Tree |
| Đọc lặp lại vài cột cố định | B-Tree + `INCLUDE` (covering) |
| Chỉ quan tâm phần nhỏ dữ liệu cố định | Partial index |
| Điều kiện trên biểu thức | Expression index (hoặc chuẩn hoá dữ liệu lúc ghi) |
| `jsonb @>`, mảng `&&`, full-text | GIN |
| Khoảng thời gian trên bảng chỉ chèn thêm, rất lớn | BRIN |
| Chỉ so sánh bằng, giá trị dài | Hash (thường B-Tree vẫn đủ) |

**Offset hay keyset:**

| | Offset | Keyset |
|---|---|---|
| Nhảy tới trang bất kỳ | Có | Không |
| Tốc độ trang sâu | Chậm dần tuyến tính | Ổn định |
| Đúng khi dữ liệu thay đổi | Có thể lặp/sót | Ổn định |
| Hợp khi | Bảng nhỏ, cần số trang | Bảng lớn, feed, API cuộn |

## 7. Vận hành production

Index cần được theo dõi như một tài nguyên:

- **Index không dùng**: `pg_stat_user_indexes` (`idx_scan`), kiểm tra trên mọi node trước khi xoá.
- **Kích thước**: `pg_relation_size(indexrelid)`; index to bất thường có thể bị **bloat** (nhiều mục chết), xử lý bằng `REINDEX CONCURRENTLY` (PostgreSQL 12+).
- **Tỉ lệ HOT update**: `pg_stat_user_tables` (`n_tup_hot_upd`, `n_tup_upd`); tỉ lệ thấp trên bảng cập nhật nhiều là dấu hiệu index trên cột hay đổi hoặc page quá đầy (cân nhắc `fillfactor` thấp hơn).
- **Tạo/xoá index trên production**: luôn `CONCURRENTLY`; theo dõi tiến độ bằng `pg_stat_progress_create_index`; nếu thất bại, index ở trạng thái `INVALID` phải xoá và tạo lại.

## 8. Góc phỏng vấn

Câu hỏi index nâng cao kiểm tra bạn có tối ưu theo truy vấn thật và hiểu chi phí của index không.

:::interview "Covering index, partial index, index-only scan là gì? Khi nào dùng?"
Covering index chứa thêm cột cần đọc (`INCLUDE`) để trả kết quả từ index; index-only scan là plan không đọc heap, nhưng PostgreSQL vẫn kiểm tra visibility map, page chưa "all-visible" phải đọc heap (`Heap Fetches`). Partial index chỉ lưu dòng thoả điều kiện, nhỏ và nhanh cho truy vấn cố định trên phần nhỏ dữ liệu. Điểm cộng: nhắc chi phí ghi, HOT update, và autovacuum ảnh hưởng tới index-only scan.
:::

:::interview "Vì sao OFFSET sâu chậm và phân trang bảng lớn thế nào?"
`OFFSET n` buộc database đọc và bỏ n dòng; tăng tuyến tính theo trang và lặp/sót dòng khi dữ liệu thay đổi. Keyset dùng giá trị dòng cuối làm điều kiện `(created_at, id) < (...)` với index phù hợp, mỗi trang chỉ đọc đúng số dòng cần. `count(*)` chính xác tốn kém trên bảng lớn; dùng ước lượng hoặc bỏ tổng số trang. Bị trừ điểm: "thêm index là OFFSET hết chậm".
:::

## Key takeaways

- Covering index (`INCLUDE`) cho phép index-only scan; page chưa được VACUUM đánh dấu vẫn phải đọc heap.
- Partial index nhỏ và nhanh cho truy vấn cố định trên phần nhỏ dữ liệu; truy vấn phải khớp điều kiện.
- GIN cho `jsonb`, mảng, full-text; BRIN cho bảng rất lớn chỉ chèn thêm theo thời gian.
- Mỗi index làm mọi lần ghi chậm hơn và có thể làm mất HOT update; xoá index không dùng.
- `OFFSET` sâu chậm tuyến tính; phân trang bảng lớn bằng keyset trên index `(cột sắp xếp, id)`.
