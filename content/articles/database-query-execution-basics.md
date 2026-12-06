---
id: art-database-query-execution-basics
slug: database-query-execution-basics
title: "Một câu SQL được thực thi thế nào: parser, planner, executor và buffer pool"
summary: "Hành trình của một câu SQL từ ứng dụng tới disk và quay về: kết nối, parser, planner, executor, page, buffer pool; vì sao lần chạy thứ hai nhanh hơn và vì sao nhiều câu nhỏ (N+1) chậm hơn một câu lớn."
topic: database
subtopic: "Query execution"
level: basic
readTimeMin: 25
tags: [sql, query-execution, planner, buffer-pool, page, round-trip, n-plus-one]
updatedAt: 2026-11-13
relatedQuestions: [q-database-10, q-database-11, q-database-03]
relatedArticles: [database-relational-basics, database-index-basics, postgres-explain-analyze, database-transactions-acid, database-sql-aggregation-window]
---

Bạn gửi một câu `SELECT`, vài mili giây sau có kết quả. Ở giữa là cả một dây chuyền: kiểm tra cú pháp, chọn cách đọc dữ liệu, đọc từng trang dữ liệu từ bộ nhớ hoặc từ disk. Hiểu dây chuyền đó giải thích được những hiện tượng hằng ngày: vì sao câu truy vấn lần hai chạy nhanh hơn lần đầu, vì sao index có lúc không được dùng, và vì sao 200 câu SQL nhỏ chậm hơn hẳn một câu lớn.

## 1. Tổng quan: thực thi truy vấn là gì và tại sao cần hiểu

Mục này trả lời: database làm những gì giữa lúc nhận câu SQL và lúc trả kết quả, và vì sao lập trình viên backend cần biết.

### 1.1 Vấn đề cần giải quyết

Ba câu hỏi từ đội backend của **ShopNow** trong một tuần:

- API "chi tiết đơn hàng" mất 400 ms ngay sau khi deploy, những lần sau chỉ 15 ms. Có phải database "khởi động chậm"?
- Trang "lịch sử đơn hàng" hiển thị 50 đơn, mỗi câu SQL trong log chỉ mất 1–2 ms, vậy mà API mất gần 300 ms.
- Một đồng nghiệp nói "database tự chọn cách chạy câu SQL, có lúc chọn sai". Database chọn bằng cách nào?

### 1.2 Thực thi truy vấn là gì

Khi nhận một câu SQL, database không chạy nó theo đúng thứ tự chữ bạn viết. SQL chỉ nói **muốn gì** (lấy các đơn của khách 42 trong tuần này); database tự quyết định **làm thế nào** (đọc cả bảng hay dùng index, ghép bảng theo cách nào). Quá trình gồm bốn chặng chính:

1. **Parser**: kiểm tra cú pháp, chuyển chữ thành cấu trúc dữ liệu.
2. **Analyzer/rewriter**: kiểm tra bảng, cột có tồn tại, quyền truy cập, mở rộng view.
3. **Planner (optimizer)**: ước lượng chi phí của nhiều cách thực hiện và chọn cách rẻ nhất, gọi là **plan**.
4. **Executor**: chạy plan, đọc dữ liệu qua **buffer pool** (vùng RAM giữ các trang dữ liệu), trả từng dòng về client.

Hình dung thủ thư nhận phiếu yêu cầu "tất cả sách về Java xuất bản sau 2020". Thủ thư đọc phiếu xem có hợp lệ không (parser), kiểm tra kho có loại sách đó không (analyzer), cân nhắc nên đi dọc từng kệ hay tra mục lục theo chủ đề (planner), rồi đi lấy sách, ưu tiên sách đã nằm sẵn trên bàn (executor và buffer pool). Phép so sánh dừng ở chỗ: thủ thư database quyết định dựa trên **thống kê** về kho sách, và thống kê cũ có thể khiến nó chọn sai đường.

### 1.3 Dùng để làm gì

Hiểu dây chuyền này giúp bạn:

- **Đọc được `EXPLAIN`** và hiểu vì sao database chọn một plan (bài EXPLAIN ANALYZE ở nấc chuyên gia).
- **Giải thích khác biệt giữa lần chạy đầu và các lần sau** (cache).
- **Thiết kế truy vấn ít round trip**: tránh N+1, gom truy vấn.
- **Biết index giúp ở chặng nào**: chỉ giúp nếu planner chọn dùng nó.

### 1.4 Vì sao cần hiểu (và khi nào không cần đào sâu)

| Hiểu sai | Hệ quả | Hiểu đúng |
|---|---|---|
| "Câu SQL nhanh thì API nhanh" | Bỏ qua chi phí mạng của hàng trăm câu nhỏ | Mỗi câu là một round trip; số câu cũng quan trọng như tốc độ mỗi câu |
| "Database chạy SQL theo thứ tự tôi viết" | Cố sắp xếp lại `JOIN` để "tối ưu" | Planner tự chọn thứ tự dựa trên chi phí ước lượng |
| "Lần đầu chậm là do database khởi động" | Đổ lỗi sai chỗ | Lần đầu phải đọc từ disk, lần sau đọc từ buffer pool |

**Khi nào không cần đào sâu:** bảng nhỏ (vài nghìn dòng), truy vấn đơn giản theo khoá chính; mọi cách thực thi đều nhanh.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics).

- **Mục 2**: thuật ngữ (page, heap, buffer pool, plan, round trip...).
- **Mục 3**: hành trình của câu SQL qua từng chặng; dữ liệu được đọc theo trang; cache; round trip.
- **Mục 4**: xem plan và số trang đọc của một truy vấn; sửa N+1 của ShopNow.
- **Mục 5–6**: các bẫy; gom truy vấn hay tách truy vấn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn mô tả được hành trình của một câu SQL, giải thích được hiện tượng "lần hai nhanh hơn", và nhận ra N+1 từ log database.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây xuất hiện ở hầu hết bài sau trong lộ trình.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Page (block)** | Đơn vị đọc ghi nhỏ nhất của database; PostgreSQL dùng trang 8 KB | Một page chứa vài chục dòng `orders` |
| **Heap** | Vùng lưu các dòng của bảng, không theo thứ tự nào | File dữ liệu của bảng `orders` |
| **Buffer pool / shared buffers** | Vùng RAM giữ các page đã đọc để dùng lại | `shared_buffers` của PostgreSQL |
| **Cache hit / miss** | Page đã có / chưa có trong buffer pool | Hit: đọc RAM; miss: đọc từ hệ điều hành hoặc disk |
| **Plan** | Cách thực hiện cụ thể mà planner chọn | Index Scan trên `orders_customer_id_idx` |
| **Seq Scan** | Đọc toàn bộ các page của bảng | Lọc theo cột không có index |
| **Index Scan** | Dùng index để tìm vị trí dòng rồi đọc đúng page đó | Tìm đơn theo `id` |
| **Statistics** | Thống kê về dữ liệu (số dòng, phân bố giá trị) planner dùng để ước lượng | Cập nhật bằng `ANALYZE` |
| **Round trip** | Một lượt gửi câu lệnh và nhận kết quả qua mạng | Mỗi câu SQL ít nhất một round trip |
| **N+1** | 1 câu lấy danh sách + N câu lấy dữ liệu liên quan của từng phần tử | 1 câu lấy 50 đơn + 50 câu lấy dòng sản phẩm |

**Mô hình tư duy:** thời gian một truy vấn ≈ **số round trip × độ trễ mạng** + **số page phải đọc × chi phí đọc mỗi page** (RAM rẻ, disk đắt). Hầu hết tối ưu hoá truy vấn là giảm một trong hai thừa số này.

## 3. Cơ chế hoạt động

Mục này đi theo câu truy vấn "đơn hàng của khách 42 trong tuần này" từ ứng dụng tới disk và quay về.

### 3.1 Hành trình của một câu SQL

Ứng dụng gửi `SELECT * FROM orders WHERE customer_id = 42 AND created_at >= ...` qua một connection đã mở. PostgreSQL xử lý mỗi connection bằng một **tiến trình backend** riêng. Sơ đồ dưới đây đi qua từng chặng; bấm "Phát" để xem tuần tự.

```flow
title: Hành trình của một câu SELECT trong PostgreSQL
actors: OrderService, Parser + Planner, Executor, Buffer pool
OrderService -> Parser + Planner: SELECT ... WHERE customer_id = 42 | Câu SQL tới tiến trình backend của connection qua mạng (một round trip bắt đầu).
Parser + Planner -> Parser + Planner: kiểm tra cú pháp, bảng, cột | Parser biến chữ thành cây cú pháp; analyzer kiểm tra bảng orders và các cột có tồn tại.
Parser + Planner -> Parser + Planner: ước lượng chi phí, chọn plan | Planner dùng statistics: khách 42 có khoảng 30 đơn, nên Index Scan rẻ hơn đọc cả bảng.
Parser + Planner -> Executor: Index Scan trên orders_customer_id_idx | Plan được giao cho executor chạy.
Executor -> Buffer pool: cần page index và page heap | Executor yêu cầu từng page 8 KB chứa dữ liệu cần thiết.
Buffer pool --> Executor: page có sẵn trong RAM (hit) | Page đã được đọc trước đó nên trả ngay, không chạm disk.
Executor --> OrderService: 30 dòng kết quả | Kết quả gửi về qua mạng; round trip kết thúc.
```

Ba điểm đáng nhớ từ sơ đồ:

- Planner quyết định **cách đọc** trước khi đọc bất kỳ dòng nào, và quyết định dựa trên **ước lượng**.
- Executor không đọc từng dòng từ disk; nó đọc **từng page** qua buffer pool.
- Cả hành trình nằm trong **một round trip**; thời gian mạng cộng thêm vào mỗi câu lệnh.

Chi tiết hơn, bên trong tiến trình backend câu lệnh đi qua sáu chặng (rút gọn):

1. **Parse:** tách câu SQL thành cây cú pháp. Chỉ kiểm tra ngữ pháp, chưa biết bảng `orders` có tồn tại hay không. Sai chính tả từ khoá báo lỗi ở chặng này (`42601 syntax_error`).
2. **Analyze:** tra **system catalog** (`pg_class`, `pg_attribute`...) để gắn tên bảng, tên cột với đối tượng thật, xác định kiểu dữ liệu, kiểm tra quyền. Bảng hoặc cột không tồn tại báo lỗi ở đây (`42P01`, `42703`). Bảng được khoá ở mức nhẹ nhất (`ACCESS SHARE`) để không ai xoá bảng trong lúc truy vấn chạy.
3. **Rewrite:** thay view bằng câu truy vấn định nghĩa nó, áp dụng rule và chính sách row-level security.
4. **Plan:** sinh các cách thực hiện có thể (đọc tuần tự, đọc qua từng index, các thứ tự và thuật toán JOIN), ước lượng chi phí từng cách từ statistics, chọn cách rẻ nhất. Với câu nhiều JOIN, số cách tăng rất nhanh; từ 12 bảng trở lên (`geqo_threshold`) PostgreSQL chuyển sang thuật toán tìm kiếm gần đúng.
5. **Execute:** plan là một cây các **node** (Index Scan, Sort, Hash Join, Limit...). Executor chạy theo mô hình **kéo**: node trên cùng xin node con một dòng, node con xin tiếp node con của nó, cứ thế tới node đọc dữ liệu. Nhờ vậy `LIMIT 20` có thể dừng sớm mà không đọc hết dữ liệu phía dưới.
6. **Gửi kết quả:** các dòng được gửi dần về client theo giao thức của PostgreSQL; client nhận xong mới biết câu lệnh kết thúc.

### 3.2 Dữ liệu được đọc theo page

Dòng dữ liệu không được đọc riêng lẻ. Bảng `orders` là một chuỗi page 8 KB; mỗi page chứa vài chục dòng. Muốn đọc một dòng, database phải đọc **cả page** chứa nó.

- **Seq Scan** đọc mọi page của bảng theo thứ tự: rẻ cho mỗi page (đọc tuần tự), nhưng bảng lớn thì nhiều page.
- **Index Scan** đọc vài page của index để biết dòng nằm ở page nào, rồi đọc đúng page đó: ít page, nhưng mỗi lần là một lần đọc "nhảy cóc".

Planner so sánh hai chi phí này. Khi điều kiện lọc trả về **phần lớn bảng**, đọc tuần tự cả bảng lại rẻ hơn nhảy cóc qua index hàng trăm nghìn lần. Đây là lý do index có lúc không được dùng (bài Index B-Tree).

**Bên trong một page dữ liệu** (rút gọn):

```text
 +----------------------------------------------------------+
 | header 24 byte | con trỏ 1 | con trỏ 2 | con trỏ 3 | ...   |
 |                                                          |
 |                 (vùng trống)                             |
 |                                                          |
 |        ... | dòng 3 | dòng 2 | dòng 1  (xếp từ cuối page) |
 +----------------------------------------------------------+
```

- Đầu page là mảng **con trỏ dòng** (line pointer), mỗi con trỏ 4 byte chỉ tới vị trí thật của dòng trong page. Địa chỉ một dòng là `(số page, số con trỏ)`, chính là TID mà index lưu.
- Các dòng được xếp từ cuối page ngược lên; page đầy khi hai vùng gặp nhau.
- Mỗi dòng có phần đầu khoảng 23 byte chứa thông tin cho MVCC (transaction nào tạo, transaction nào xoá), rồi mới tới dữ liệu các cột.
- Giá trị lớn (một dòng vượt khoảng 2 KB, ví dụ cột `description` dài) được nén và/hoặc chuyển sang bảng phụ **TOAST**; dòng chính chỉ giữ con trỏ. Đọc cột đó buộc database đọc thêm bảng TOAST và giải nén.

Hệ quả: dòng càng **rộng** thì mỗi page chứa càng ít dòng, quét cùng số dòng phải đọc càng nhiều page. `SELECT *` không chỉ gửi thêm dữ liệu qua mạng mà còn có thể kéo theo việc đọc TOAST cho những cột không dùng tới.

### 3.3 Buffer pool: vì sao lần hai nhanh hơn

Khi executor cần một page, buffer manager làm như sau:

1. Page đã có trong `shared_buffers`: trả ngay (cache hit), chi phí khoảng micro giây.
2. Chưa có: yêu cầu hệ điều hành đọc. Hệ điều hành có thể trả từ **page cache** của nó (vẫn là RAM) hoặc phải đọc từ **disk** (chậm hơn nhiều lần).
3. Page vừa đọc được giữ lại trong `shared_buffers`; khi đầy thì page ít dùng bị thay ra.

Sơ đồ dưới đây so sánh lần chạy đầu (dữ liệu chưa có trong RAM) với lần chạy sau.

```flow
title: Lần chạy đầu và lần chạy sau của cùng một truy vấn
actors: Executor, Buffer pool, Disk
note: Lần 1: ngay sau khi deploy hoặc khởi động lại database
Executor -> Buffer pool: cần page 1.204 của orders | Buffer pool chưa có page này (cache miss).
Buffer pool -> Disk: đọc page 8 KB | Đọc từ disk tốn thời gian nhất trong cả hành trình.
Disk --> Buffer pool: page 1.204 | Page được đưa vào RAM và giữ lại.
Buffer pool --> Executor: page 1.204 | Executor tiếp tục xử lý; lần chạy đầu mất 400 ms vì nhiều lần đọc disk như vậy.
note: Lần 2: vài giây sau, cùng truy vấn
Executor -> Buffer pool: cần page 1.204 của orders | Page đã nằm sẵn trong RAM (cache hit).
Buffer pool --> Executor: page 1.204 | Không chạm disk; lần chạy sau chỉ còn 15 ms.
```

Đây là lời giải cho câu hỏi đầu tiên ở mục 1.1: database không "khởi động chậm", nó chỉ chưa có dữ liệu trong RAM. Kích thước `shared_buffers` (mặc định 128 MB, thường đặt khoảng 25% RAM của máy database) và lượng RAM còn lại cho page cache của hệ điều hành quyết định bao nhiêu dữ liệu "nóng" được giữ trong bộ nhớ.

Vài chi tiết của buffer pool PostgreSQL cần biết:

- **Chọn page để thay ra** bằng thuật toán *clock sweep*: mỗi page có bộ đếm số lần dùng (tối đa 5); một "kim đồng hồ" quay vòng qua các page, giảm bộ đếm, page nào về 0 thì bị thay. Page được dùng thường xuyên luôn được tăng lại nên ở lại lâu.
- **Quét tuần tự bảng lớn không đẩy hết cache:** khi Seq Scan một bảng lớn hơn 1/4 `shared_buffers`, PostgreSQL dùng một vòng đệm nhỏ (256 KB) riêng cho lần quét đó, để một báo cáo đọc cả bảng không xoá sạch các page nóng của truy vấn khác.
- **Ghi cũng đi qua buffer pool:** `UPDATE` sửa page trong RAM và đánh dấu page "bẩn"; page bẩn được ghi xuống disk sau, bởi tiến trình *background writer* và *checkpointer*. Độ bền của dữ liệu đã commit được đảm bảo bởi WAL, không phải bởi việc ghi page ngay (bài Transaction và ACID).
- **`effective_cache_size`** chỉ là con số gợi ý cho planner về tổng RAM có thể dùng làm cache (shared_buffers cộng page cache của hệ điều hành), không cấp phát bộ nhớ nào.

Tỉ lệ cache hit của cả database xem bằng `blks_hit` và `blks_read` trong `pg_stat_database`. Hệ thống giao dịch (OLTP) khoẻ mạnh thường có tỉ lệ hit trên 99%; tỉ lệ tụt đột ngột cho biết dữ liệu nóng không còn vừa bộ nhớ hoặc có truy vấn mới quét nhiều dữ liệu lạnh.

### 3.4 Round trip: vì sao nhiều câu nhỏ chậm

Mỗi câu SQL là ít nhất một round trip: ứng dụng gửi, chờ, nhận kết quả. Giả sử mạng giữa ứng dụng và database có độ trễ khoảng 1 ms mỗi chiều (số liệu minh hoạ, cùng vùng mạng của cloud). Trang lịch sử đơn hàng của ShopNow chạy:

- 1 câu lấy 50 đơn.
- 50 câu lấy dòng sản phẩm của từng đơn.
- 50 câu lấy thông tin thanh toán của từng đơn.

Tổng 101 câu. Dù mỗi câu chỉ chạy 1 ms trong database, chi phí mạng cộng thêm khoảng 2 ms mỗi câu, tổng khoảng 300 ms. Đó là **N+1** nhìn từ phía database: không câu nào chậm, nhưng số lượng câu làm API chậm.

Độ trễ mạng chưa phải là tất cả. Mỗi câu lệnh còn tốn: mượn và trả connection từ pool, chặng parse và plan phía database (vài chục tới vài trăm micro giây cho câu đơn giản), chuyển đổi kết quả thành đối tượng Java, và với JPA là kiểm tra persistence context. Gom 50 câu thành một câu loại bỏ 49 lần tất cả các chi phí này, không chỉ chi phí mạng.

```flow
title: N+1 so với một truy vấn gom
actors: OrderService, PostgreSQL
OrderService -> PostgreSQL: SELECT 50 đơn mới nhất | Câu 1: một round trip.
PostgreSQL --> OrderService: 50 dòng
OrderService -> PostgreSQL: SELECT lines WHERE order_id = 1 | Câu 2 tới câu 51: mỗi đơn một round trip.
PostgreSQL --> OrderService: dòng của đơn 1
note: ... lặp lại 49 lần nữa, mỗi lần thêm khoảng 2 ms độ trễ mạng
OrderService -> PostgreSQL: SELECT lines WHERE order_id IN (1, 2, ..., 50) | Cách sửa: một câu lấy dòng của cả 50 đơn.
PostgreSQL --> OrderService: dòng của 50 đơn | Tổng còn 2 round trip thay vì 51.
```

### 3.5 Prepared statement và plan cache

Khi ứng dụng dùng `PreparedStatement` (JPA, JdbcTemplate đều dùng), giao thức mở rộng của PostgreSQL chia một lần chạy thành các bước **Parse** (gửi câu có tham số `$1`), **Bind** (gửi giá trị tham số), **Execute**. Câu đã parse có thể được giữ lại để lần sau chỉ cần Bind và Execute:

1. Driver PgJDBC chỉ chuyển sang **prepared statement phía server** khi cùng một câu lệnh được chạy đủ `prepareThreshold` lần (mặc định 5); trước đó mỗi lần vẫn parse lại.
2. Phía server, năm lần chạy đầu của một prepared statement dùng **custom plan**: lập kế hoạch riêng với giá trị tham số thật.
3. Từ lần thứ sáu, PostgreSQL thử một **generic plan** không phụ thuộc giá trị tham số; nếu chi phí ước lượng của generic plan không tệ hơn trung bình các custom plan đáng kể, nó dùng generic plan từ đó về sau và bỏ qua bước lập kế hoạch.

Hệ quả: câu lệnh lặp lại nhiều lần được tiết kiệm thời gian parse và plan. Nhưng với dữ liệu lệch (khách 42 có 30 đơn, một tài khoản doanh nghiệp có 2 triệu đơn), generic plan có thể hợp cho đa số giá trị và rất tệ cho một số ít. Triệu chứng là câu lệnh chạy nhanh vài lần đầu rồi bỗng chậm với cùng tham số. Có thể buộc dùng custom plan bằng `plan_cache_mode = force_custom_plan` cho phiên hoặc người dùng cụ thể (PostgreSQL 12+).

Khi đi qua PgBouncer ở chế độ transaction pooling, prepared statement phía server chỉ dùng được từ PgBouncer 1.21 với `max_prepared_statements` khác 0 (bài Connection và pooling).

## 4. Sử dụng trong thực tế

Phần này dùng công cụ của PostgreSQL để nhìn thấy plan, số page đọc và số câu lệnh.

### 4.1 Xem plan và số page đọc

`EXPLAIN (ANALYZE, BUFFERS)` chạy thật câu truy vấn và cho biết plan cùng số page đọc từ buffer pool (`hit`) và từ ngoài (`read`):

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, status, created_at
FROM orders
WHERE customer_id = 42 AND created_at >= now() - interval '7 days';
```

```text
Index Scan using orders_customer_id_idx on orders  (cost=0.43..96.12 rows=28 width=24)
                                                   (actual time=0.031..0.084 rows=30 loops=1)
  Index Cond: (customer_id = 42)
  Filter: (created_at >= (now() - '7 days'::interval))
  Buffers: shared hit=34
Planning Time: 0.120 ms
Execution Time: 0.110 ms
```

Đọc nhanh: planner ước lượng 28 dòng, thực tế 30 (thống kê khá chính xác); dùng index trên `customer_id`; 34 page đều đọc từ buffer pool (`shared hit`), không có `read` từ ngoài. Lần chạy đầu sau khi khởi động sẽ thấy `shared read=...`. Bài EXPLAIN ANALYZE ở nấc chuyên gia đọc plan chi tiết hơn.

### 4.2 Tìm N+1 từ phía database

Extension `pg_stat_statements` (bật qua `shared_preload_libraries`) gom các câu lệnh giống nhau (khác tham số) và đếm số lần gọi. Câu ngắn nhưng bị gọi rất nhiều lần là dấu hiệu N+1:

```sql
SELECT calls,
       round(mean_exec_time::numeric, 2) AS avg_ms,
       round(total_exec_time::numeric)   AS total_ms,
       left(query, 80)                   AS query
FROM pg_stat_statements
ORDER BY calls DESC
LIMIT 10;
```

Một dòng như `calls = 2.400.000, avg_ms = 0.05, query = SELECT ... FROM order_lines WHERE order_id = $1` trong khi API danh sách đơn chỉ được gọi 48.000 lần cho thấy mỗi lần gọi API chạy câu này khoảng 50 lần.

### 4.3 Gom truy vấn

Thay 50 câu lấy dòng sản phẩm bằng một câu với danh sách id, hoặc một JOIN:

```sql
-- Cách 1: một câu IN (ứng dụng ghép kết quả theo order_id)
SELECT order_id, product_id, quantity, price_vnd
FROM order_lines
WHERE order_id = ANY($1);            -- $1 là mảng 50 id đơn

-- Cách 2: JOIN trong một câu (phù hợp khi cần ít cột)
SELECT o.id, o.status, l.product_id, l.quantity
FROM (SELECT id, status FROM orders WHERE customer_id = $1
      ORDER BY created_at DESC LIMIT 50) o
LEFT JOIN order_lines l ON l.order_id = o.id;
```

Với JPA/Hibernate, cách tương đương là fetch join, `@EntityGraph` hoặc batch fetch (xem bài Hiệu năng Spring Data JPA).

### 4.4 Ghi lại truy vấn chậm ngay trong log database

`pg_stat_statements` cho con số tổng hợp; để thấy **từng lần** chạy chậm kèm tham số và plan, bật hai thiết lập trong `postgresql.conf` (hoặc bằng `ALTER SYSTEM`, rồi `SELECT pg_reload_conf()`):

```text
log_min_duration_statement = 200ms        # ghi mọi câu chạy lâu hơn 200 ms, kèm giá trị tham số
shared_preload_libraries = 'pg_stat_statements,auto_explain'   # thay đổi cần khởi động lại
auto_explain.log_min_duration = 500ms     # câu chạy lâu hơn 500 ms thì ghi luôn plan
auto_explain.log_analyze = on             # plan kèm số liệu thực tế
auto_explain.log_buffers = on
```

Các điểm quyết định:

1. **Ngưỡng 200 ms** chọn theo mục tiêu độ trễ của API (ví dụ p99 dưới 500 ms); đặt quá thấp thì log phình to và chính việc ghi log làm chậm database.
2. **`auto_explain.log_analyze = on`** đo thời gian từng node cho **mọi** câu lệnh, kể cả câu không bị ghi log, nên có chi phí. Trên hệ thống tải cao, bật kèm `auto_explain.sample_rate = 0.1` để chỉ đo 10% câu lệnh, hoặc `auto_explain.log_timing = off`.
3. Plan trong log là plan **thật** của lần chạy chậm, với đúng tham số đã gây chậm; chạy lại bằng tay có thể ra plan khác vì cache đã nóng hoặc tham số khác.

### 4.5 Đếm số câu lệnh trong test của ứng dụng Spring

N+1 dễ quay lại sau mỗi lần sửa code. Cách bền nhất là viết test khẳng định số câu lệnh của một API. Với Hibernate, bật thống kê trong cấu hình test (`spring.jpa.properties.hibernate.generate_statistics=true`) rồi đếm:

```java
@SpringBootTest
class OrderHistoryQueryCountTest {

    @Autowired OrderHistoryService service;
    @Autowired EntityManagerFactory emf;

    @Test
    void orderHistoryUsesConstantNumberOfQueries() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        service.history(42L, 50);                                  // khách có 50 đơn trong dữ liệu test

        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3);  // không phụ thuộc số đơn
    }
}
```

Test này hỏng ngay khi ai đó thêm một quan hệ lazy được đọc trong vòng lặp. Con số cần khẳng định là **hằng số**, không tăng theo số đơn: chạy với 5 đơn và 50 đơn phải cho cùng số câu lệnh.

Bài toán ngược lại cũng cần lưu ý: đọc **rất nhiều** dòng trong một câu. PgJDBC mặc định đọc **toàn bộ** kết quả vào bộ nhớ trước khi trả dòng đầu tiên. Muốn đọc dần (ví dụ xuất file 2 triệu dòng), phải tắt autocommit (chạy trong transaction) và đặt `fetchSize`, khi đó driver dùng cursor và lấy từng đợt:

```java
@Transactional(readOnly = true)
public void exportOrders(Writer out) {
    JdbcTemplate exportJdbc = new JdbcTemplate(dataSource); // bản riêng, không đổi bean dùng chung
    exportJdbc.setFetchSize(1_000);                         // mỗi đợt 1.000 dòng
    exportJdbc.query("SELECT id, status, total_vnd FROM orders", rs -> {
        writeCsvLine(out, rs);                             // xử lý từng dòng, bộ nhớ không phình
    });
}
```

`JdbcTemplate` mới vẫn lấy connection qua `DataSourceUtils`, nên chạy trong đúng transaction của `@Transactional`; không đặt `fetchSize` lên bean `JdbcTemplate` dùng chung vì sẽ ảnh hưởng mọi nơi khác.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không có câu SQL nào "chậm" trong log, nên dễ bị bỏ qua.

### 5.1 N+1 ẩn trong ORM

- **Triệu chứng:** API chậm tỉ lệ thuận với số phần tử trong danh sách; log có hàng chục câu giống nhau.
- **Nguyên nhân:** ORM nạp quan hệ lười cho từng phần tử.
- **Cách phát hiện:** `pg_stat_statements` sắp theo `calls`; đếm câu SQL theo request trong test.
- **Cách sửa:** gom bằng `IN`/JOIN; trong JPA dùng fetch join, entity graph, batch fetch.

### 5.2 Đánh giá truy vấn chỉ bằng lần chạy đầu hoặc lần chạy sau

- **Triệu chứng:** tối ưu "thành công" trên máy dev nhưng production vẫn chậm, hoặc ngược lại.
- **Nguyên nhân:** lần đầu đọc disk, lần sau đọc RAM; dữ liệu dev nhỏ nằm trọn trong RAM.
- **Cách sửa:** đo cả hai, xem `shared hit` và `read` trong `EXPLAIN (ANALYZE, BUFFERS)`; thử trên dữ liệu kích thước gần thật.

### 5.3 Statistics cũ khiến planner chọn sai

- **Triệu chứng:** sau khi nhập một lượng lớn dữ liệu, truy vấn đột nhiên chậm; `EXPLAIN` ước lượng `rows=1` nhưng thực tế hàng trăm nghìn dòng.
- **Nguyên nhân:** statistics chưa được cập nhật nên ước lượng sai, planner chọn plan không phù hợp.
- **Cách sửa:** chạy `ANALYZE orders;` sau khi nạp dữ liệu lớn; autovacuum thường làm việc này định kỳ.

:::pitfall SELECT * trong code ứng dụng
`SELECT *` đọc và gửi mọi cột, kể cả cột văn bản lớn không dùng tới, làm tăng dữ liệu đi qua mạng và có thể ngăn database dùng index-only scan. Chỉ chọn cột cần thiết, đặc biệt ở API danh sách.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Gom thành một truy vấn lớn hay tách nhiều truy vấn nhỏ:**

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Nhiều câu nhỏ (N+1) | Code đơn giản | Nhiều round trip, chậm theo N | Không nên cho danh sách |
| Một câu `IN (...)` cho dữ liệu liên quan | Ít round trip, kết quả không nhân bản | Ứng dụng phải ghép kết quả | Danh sách kèm quan hệ một–nhiều |
| Một câu JOIN | Một round trip | Kết quả nhân bản dòng khi join quan hệ một–nhiều | Cần ít cột, quan hệ một–một hoặc nhiều–một |
| Một câu cực lớn gom mọi thứ | Một round trip | Khó đọc, plan khó dự đoán | Báo cáo, cần đo kỹ |

**Prepared statement:** câu lệnh được chuẩn bị một lần, chạy nhiều lần với tham số khác nhau, bỏ được bước parse (và có thể cả bước lập plan) ở các lần sau. Driver JDBC của PostgreSQL tự chuyển sang prepared statement phía server sau vài lần chạy cùng một câu. Luôn dùng tham số (`?`, `$1`) thay vì ghép chuỗi, vừa nhanh hơn vừa chống SQL injection.

## 7. Góc phỏng vấn

Câu hỏi này kiểm tra bạn có hình dung được database "bên trong" không, thay vì coi nó là hộp đen.

:::interview "Một câu SELECT được database thực thi qua những bước nào?"
Kể theo chặng: connection và tiến trình backend; parser kiểm tra cú pháp; analyzer kiểm tra bảng, cột, quyền; planner dùng statistics ước lượng chi phí và chọn plan (seq scan hay index scan, thứ tự và cách join); executor chạy plan, đọc dữ liệu theo page qua buffer pool, cache miss thì đọc từ hệ điều hành hoặc disk; kết quả gửi về. Điểm cộng: giải thích vì sao lần hai nhanh hơn, vì sao statistics cũ làm plan sai.
:::

:::interview "N+1 là gì nhìn từ phía database?"
Mỗi câu SQL là một round trip; 1 + N câu nhỏ cộng dồn độ trễ mạng dù từng câu đều nhanh. Nhận diện bằng `pg_stat_statements` (câu ngắn có `calls` rất lớn) hoặc đếm câu SQL theo request. Sửa bằng `IN (...)`/JOIN, hoặc fetch join/batch fetch ở ORM. Bị trừ điểm: chỉ nói "thêm index", vì index không giảm số round trip.
:::

## Key takeaways

- Database chạy SQL qua parser, analyzer, planner (chọn plan theo chi phí ước lượng) và executor.
- Dữ liệu được đọc theo page 8 KB qua buffer pool; cache miss mới phải đọc từ hệ điều hành hoặc disk.
- Lần chạy thứ hai nhanh hơn vì page đã nằm trong RAM; đo hiệu năng phải tính cả hai trường hợp.
- Mỗi câu SQL là một round trip; N+1 chậm vì số câu, không phải vì từng câu chậm.
- Dùng `EXPLAIN (ANALYZE, BUFFERS)` để xem plan và số page đọc, `pg_stat_statements` để tìm câu bị gọi quá nhiều.
