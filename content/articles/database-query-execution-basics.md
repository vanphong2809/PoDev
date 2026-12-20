---
id: art-database-query-execution-basics
slug: database-query-execution-basics
title: "Một câu SQL được thực thi thế nào: parser, planner, executor và buffer pool"
summary: "Giải phẫu đường đi của câu SQL qua 4 tầng Parser, Rewriter, Planner (cost model, pg_stats) và Executor; kiến trúc Buffer Pool + Page 8 KB + OS Page Cache; 3 thuật toán JOIN và cách bắt N+1 query."
topic: database
subtopic: "Query execution"
level: basic
readTimeMin: 33
tags: [sql, query-execution, planner, buffer-pool, page, round-trip, n-plus-one]
updatedAt: 2026-12-19
relatedQuestions: [q-database-10, q-database-11, q-database-03]
relatedArticles: [database-relational-basics, database-index-basics, postgres-explain-analyze, database-transactions-acid, database-sql-aggregation-window]
---

Bạn gửi một câu `SELECT`, vài mili giây sau Spring Boot nhận về danh sách đơn hàng. Nhưng chỉ cần một buổi sáng sau đợt deploy, API quen thuộc bỗng vọt lên 400 ms rồi tự tụt xuống 15 ms ở lần gọi kế tiếp; hay màn hình lịch sử đơn hàng chạy 101 câu SQL mỗi câu chỉ 1 ms mà tổng thời gian chờ lên tới hơn 300 ms. Muốn chẩn đoán trúng gốc thay vì đoán mò, bạn cần nhìn xuyên qua "hộp đen" database: **một câu SQL đi qua những tầng nào**, **dữ liệu nằm trong Page 8 KB và RAM ra sao**, và **database chọn thuật toán đọc hay JOIN bằng cách nào**.

*(Đã nắm cơ bản luồng Parser → Planner → Executor? Bạn có thể lướt nhanh Mục 1–2 và nhảy thẳng tới Mục 3–5 để xem kiến trúc Buffer Pool 2 tầng, bắt N+1 bằng `pg_stat_statements` và các bẫy hay gặp trên production.)*

## 1. Tổng quan: bài toán thực tế và bức tranh một câu SQL

Mục này đặt vấn đề từ các sự cố hàng ngày trong hệ thống backend và dựng mô hình tổng thể cho đường đi của một câu SQL trước khi giải phẫu từng thành phần.

### 1.1 Ba câu hỏi thực tế trên hệ thống ShopNow

Trong một tuần vận hành bình thường, đội Java backend của sàn thương mại điện tử **ShopNow** đụng liền ba tình huống khó hiểu:

1. **Hiệu ứng "lần đầu chậm, lần sau nhanh":** API chi tiết đơn hàng mất **400 ms** ngay sau khi restart database, nhưng chỉ 2 giây sau, cùng câu truy vấn đó chạy hết đúng **15 ms**. Nhiều người kết luận "PostgreSQL khởi động chậm".
2. **Không câu SQL nào chậm nhưng API vẫn bò:** Màn hình "Lịch sử đơn hàng" lấy 50 đơn gần nhất. Soi slow query log (ngưỡng 100 ms) hoàn toàn trống trơn — câu nào cũng 1–2 ms — vậy mà gọi API mất gần **300 ms**.
3. **Database tự đổi cách chạy:** Sau đợt job nhập 2 triệu đơn hàng mới từ đối tác, một câu `JOIN` vốn chạy vài mili giây bỗng chậm gấp trăm lần, dù không ai đụng vào một dòng code SQL nào.

Điểm chung của cả ba tình huống đều xoay quanh một công thức cốt lõi để ước lượng thời gian thực thi phía database:

```text
Thời gian DB ≈ (Số round trip × Độ trễ mạng)
             + (Số Page 8 KB phải đọc × Chi phí đọc mỗi Page)
```

Mọi thao tác tối ưu truy vấn ở tầng backend đều nhằm cắt giảm một trong hai thừa số đó: hoặc giảm **số lượt gửi câu lệnh qua mạng** (tránh N+1), hoặc giảm **số page phải chạm tới trên đĩa/RAM** (nhờ index, thống kê đúng và chọn cột gọn).

### 1.2 SQL chỉ nói "muốn gì", còn Database tự chọn "làm thế nào"

SQL là ngôn ngữ **khai báo** (*declarative*). Khi bạn viết `SELECT id, status FROM orders WHERE customer_id = 42`, bạn chỉ mô tả **tập kết quả mong muốn**, tuyệt đối không ra lệnh cho database phải đọc bảng theo thứ tự nào hay dùng vòng lặp ra sao.

Nhận chuỗi văn bản SQL qua một kết nối TCP đã mở, PostgreSQL giao cho một **tiến trình backend** (*backend process*) riêng biệt đưa câu lệnh đi qua **4 tầng xử lý** trước khi chạm xuống tầng bộ nhớ và ổ đĩa:

```text
  [ App Spring Boot ] --(1 round trip TCP/SQL)--> [ Backend Process ]
                                                         |
        +------------------------------------------------+
        v
  1. PARSER            : Kiểm tra cú pháp -> sinh Parse Tree
        |
  2. ANALYZER/REWRITER : Tra Catalog (bảng/cột/quyền), mở rộng View
        |
  3. PLANNER/OPTIMIZER : Tra pg_stats tính cost -> chọn Plan rẻ nhất
        |
  4. EXECUTOR          : Chạy cây Plan theo cơ chế kéo (Pull)
        |
        v
  [ shared_buffers ] --miss--> [ OS Page Cache ] --miss--> [ Disk ]
```

Một hệ quả quan trọng ít người để ý: vì PostgreSQL tự quyết định chiến lược đọc (`Seq Scan`, `Index Scan`, quét song song...) dựa trên trạng thái dữ liệu hiện tại, nên **khi câu `SELECT` không có `ORDER BY`, database không bao giờ bảo đảm thứ tự các dòng trả về**. Thứ tự có thể đổi bất ngờ sau một đợt `UPDATE`, `VACUUM` hoặc khi Planner đổi sang plan khác — do đó mọi truy vấn có `LIMIT` hoặc phân trang bắt buộc phải đi kèm `ORDER BY` rõ ràng.

## 2. Giải phẫu 4 tầng thực thi một câu SQL và 3 thuật toán JOIN

Mục này mổ xẻ từng chặng xử lý bên trong tiến trình backend của PostgreSQL, cách Planner chọn một trong ba thuật toán JOIN, và cách `PreparedStatement` tái sử dụng kết quả phân tích.

### 2.1 Đường đi qua 4 tầng: Parser → Rewriter → Planner → Executor

Hãy theo dõi câu truy vấn lấy đơn hàng tuần gần nhất của khách `42` đi qua dây chuyền xử lý trong PostgreSQL:

```flow
title: Hành trình câu SELECT qua 4 tầng trong PostgreSQL
actors: OrderService, Parser/Rewriter, Planner, Executor/RAM
OrderService -> Parser/Rewriter: SELECT id, status FROM orders WHERE customer_id = 42 | Bắt đầu 1 round trip qua mạng tới tiến trình backend.
Parser/Rewriter -> Parser/Rewriter: Parse cú pháp & tra pg_class/pg_attribute | Kiểm tra bảng, cột, quyền; giữ khoá ACCESS SHARE; mở rộng View.
Parser/Rewriter -> Planner: Query Tree hợp lệ | Giao cây truy vấn đã chuẩn hoá cho bộ tối ưu.
Planner -> Planner: Tra pg_stats & tính cost các phương án | Ước lượng khách 42 có ~30 đơn -> Index Scan rẻ hơn Seq Scan.
Planner -> Executor/RAM: Cây Plan (Index Scan trên orders_customer_idx) | Chọn plan có tổng chi phí ước lượng thấp nhất.
Executor/RAM -> Executor/RAM: Kéo từng dòng qua Buffer Pool | Đọc page index rồi page heap (hit trên RAM nếu đã nóng).
Executor/RAM --> OrderService: Trả 30 dòng kết quả | Hoàn tất round trip.
```

Đi sâu vào trách nhiệm cụ thể của từng tầng:

1. **Parser (Phân tích cú pháp):** Tách chuỗi SQL thành các token và dựng thành **cây cú pháp** (*Parse Tree*). Ở bước này PostgreSQL chỉ kiểm tra đúng ngữ pháp SQL, hoàn toàn chưa biết bảng `orders` hay cột `customer_id` có tồn tại hay không. Gõ sai chính tả từ khoá (`SELEC ...`) sẽ chết ngay tại đây với mã lỗi `42601` (`syntax_error`).
2. **Analyzer & Rewriter (Kiểm tra ngữ nghĩa & Viết lại):**
   - **Analyzer** tra **System Catalog** (các bảng hệ thống như `pg_class`, `pg_attribute`) để ánh xạ tên bảng/cột thành đối tượng thật, kiểm tra kiểu dữ liệu và quyền truy cập, đồng thời lấy khoá nhẹ nhất (`ACCESS SHARE`) lên bảng để tránh ai đó `DROP TABLE` giữa lúc truy vấn đang chạy. Bảng hoặc cột không tồn tại sẽ báo lỗi ở đây (`42P01`, `42703`).
   - **Rewriter** mở rộng các `VIEW` thành câu SQL gốc định nghĩa chúng, áp dụng các rule và chính sách **Row-Level Security (RLS)** nếu có.
3. **Planner / Optimizer (Lập kế hoạch theo chi phí):** Đây là "bộ não" của database. Nó liệt kê nhiều chiến lược khả dĩ (quét tuần tự `Seq Scan`, dùng từng index, các thứ tự ghép bảng và thuật toán JOIN khác nhau), rồi dùng **cost model** (mô hình chi phí) kết hợp với **statistics** (thống kê phân bố dữ liệu trong view `pg_stats`, được thu thập bởi lệnh `ANALYZE`) để chấm điểm từng phương án và chọn **Plan** có chi phí ước lượng thấp nhất. Khi một câu SQL ghép quá nhiều bảng — từ **12 bảng** trở lên (`geqo_threshold = 12` theo mặc định) — số tổ hợp thứ tự JOIN bùng nổ theo giai thừa nên PostgreSQL chuyển sang thuật toán di truyền gần đúng (**GEQO**) thay vì vét cạn.
4. **Executor (Thực thi theo mô hình kéo):** Plan do Planner tạo ra là một **cây các toán tử (node)** (ví dụ `Limit` → `Index Scan`). Executor vận hành theo cơ chế **kéo (pull-based / Volcano model)**: node gốc gọi `next()` xin 1 dòng từ node con, node con lại xin tiếp từ node dưới nữa cho tới node lá đọc dữ liệu.
   - Cơ chế kéo giải thích vì sao `LIMIT 20` đôi khi dừng tức thì sau khi đọc đúng 20 dòng (nếu node dưới là `Index Scan` trả sẵn đúng thứ tự cần thiết).
   - Ngược lại, nếu bên dưới `LIMIT 20` có một node **chặn luồng** như `Sort` (khi không có index hỗ trợ sắp xếp) hoặc `HashAggregate`, node đó bắt buộc phải kéo **toàn bộ hàng triệu dòng** lên sắp xếp/gom nhóm xong mới trả được dòng đầu tiên cho `Limit`.

### 2.2 Bên trong 3 thuật toán JOIN: Nested Loop, Hash Join và Merge Join

Khi câu SQL có `orders JOIN customers ON orders.customer_id = customers.id`, Planner không "nối" theo một kiểu duy nhất mà cân nhắc giữa **3 thuật toán vật lý** dựa trên kích thước ước lượng và index sẵn có.

Hãy nhìn mô hình hoạt động trực quan của cả 3 thuật toán với dữ liệu mẫu `orders` (bảng đơn) và `customers` (bảng khách):

```text
1. NESTED LOOP JOIN (Tốt khi tập ngoài NHỎ, tập trong CÓ INDEX)
   Outer (orders lọc còn 20 dòng)      Inner (Index customers.id)
   +-----------------------+           +-------------------------+
   | ord#1 (cust=42)  -----+--lookup-->| B-Tree tìm id=42 -> "An"|
   | ord#2 (cust=18)  -----+--lookup-->| B-Tree tìm id=18 -> "Bi"|
   +-----------------------+           +-------------------------+
   => Lặp 20 lần tra index: rất nhanh!
      Nhưng nếu Outer = 500k dòng -> thảm hoạ!

2. HASH JOIN (Tốt cho 2 tập LỚN với điều kiện "=", KHÔNG cần index)
   Pha 1 - Build (bảng nhỏ hơn vào RAM work_mem):
     customers -> hash(id) -> [ Bucket 42: "An" | Bucket 18: "Bi" ]
   Pha 2 - Probe (quét bảng lớn 1 lượt duy nhất):
     ord#1 (cust=42) -> hash(42) -> khớp "An" (O(1) trên RAM)
     ord#2 (cust=18) -> hash(18) -> khớp "Bi" (O(1) trên RAM)
   => Vượt work_mem (mặc định 4 MB) thì chia nhiều batch tràn ra đĩa.

3. MERGE JOIN (Tốt khi 2 tập ĐÃ SẮP XẾP sẵn theo khoá nối)
   orders (đã xếp cust_id)       customers (đã xếp id)
     [18] <==== khớp ====> [18: "Bi"]    (cả 2 con trỏ trượt xuống)
     [42] <==== khớp ====> [42: "An"]    (mỗi bên đi đúng 1 lượt)
     [42] <==== khớp ====/
     [91]                  [70: "Chi"]   (70 < 91 -> trượt phải)
```

Nhìn vào cấu trúc trên, bạn thấy ngay lý do **statistics cũ lại gây tai hoạ**: nếu `customers` sau khi lọc thực tế có 100.000 dòng nhưng `pg_stats` lỗi thời khiến Planner ước lượng chỉ còn 5 dòng, Planner sẽ tự tin chọn **Nested Loop** và thực hiện 100.000 vòng tra cứu thay vì dựng **Hash Join** một lượt!

### 2.3 PreparedStatement, Plan Cache và Custom vs Generic Plan

Trong Java, `JdbcTemplate`, `JdbcClient` hay Spring Data JPA đều dùng **`PreparedStatement`** với tham số (`?` phía JDBC, `$1` phía PostgreSQL) thay vì cộng chuỗi SQL. Ngoài tác dụng sống còn là **chống SQL Injection** (giá trị được gửi tách biệt như dữ liệu thuần, không thể bị biên dịch thành cú pháp SQL) và khỏi tự escape dấu nháy, cơ chế này giúp tiết kiệm đáng kể chi phí Parse và Plan thông qua giao thức mở rộng 3 pha **Parse → Bind → Execute**:

1. **Phía driver PgJDBC:** Mặc định `prepareThreshold = 5`. Bốn lần đầu chạy cùng một câu lệnh trên cùng connection, driver gửi câu vô danh nên server vẫn parse lại. Từ **lần thứ 5**, driver đăng ký thành **server-side prepared statement** có tên (như `S_1`) để các lần sau chỉ cần gửi `Bind` (giá trị tham số) + `Execute`.
2. **Phía server PostgreSQL (chế độ mặc định `plan_cache_mode = auto`):** Trong **5 lần chạy đầu** của server-side prepared statement, PostgreSQL lập **custom plan** riêng dựa theo giá trị tham số thật (ví dụ biết khách `42` có 30 đơn). Từ **lần thứ 6**, PostgreSQL thử dựng một **generic plan** dùng chung không phụ thuộc giá trị tham số; nếu chi phí ước lượng của generic plan không đắt hơn trung bình các custom plan, nó lưu cứng generic plan đó và bỏ qua hoàn toàn bước Planner cho mọi lần chạy tiếp theo.

Lưu ý một điểm rất dễ nhầm: `PreparedStatement` chỉ cache **câu lệnh đã parse và kế hoạch thực thi**, tuyệt đối **không cache kết quả dữ liệu** — mỗi lần chạy vẫn đọc dữ liệu mới nhất trong bảng. Ngoài ra, nếu dữ liệu bị lệch nặng (khách lẻ có 20 đơn, đại lý lớn có 2 triệu đơn), generic plan có thể chạy rất tệ cho đại lý lớn; từ PostgreSQL 12+, bạn có thể ép lập plan theo từng giá trị bằng `plan_cache_mode = force_custom_plan` cho session hoặc role cụ thể. Và nếu đi qua PgBouncer ở chế độ transaction pooling, server-side prepared statement chỉ hoạt động ổn định từ PgBouncer 1.21+ khi bật `max_prepared_statements` (xem bài [Connection và connection pool](database-connections-and-pooling)).

## 3. Giải phẫu lưu trữ: Page 8 KB, Buffer Pool (`shared_buffers`) và OS Page Cache

Mục này giải thích điều xảy ra ở tầng thấp nhất khi Executor cần đọc một dòng dữ liệu — câu trả lời trực diện cho hiện tượng "lần đầu 400 ms, lần sau 15 ms" ở Mục 1.1.

### 3.1 Cấu trúc một Page 8 KB trên đĩa và cơ chế TOAST

PostgreSQL **không** đọc ghi từng dòng riêng lẻ xuống ổ đĩa. Mọi file dữ liệu của bảng (gọi là **heap**) và của index đều được cắt thành các khối cố định gọi là **Page** (hay **Block**), mặc định đúng **8 KB** (8.192 byte) trong PostgreSQL (MySQL InnoDB mặc định 16 KB). Muốn lấy duy nhất 1 dòng 80 byte, database bắt buộc phải kéo nguyên cả Page 8 KB chứa dòng đó lên RAM.

Bố cục bên trong một Page 8 KB của PostgreSQL được thiết kế theo kiểu hai đầu mọc vào giữa:

```text
+--------------------------------------------------------------------+
| Page Header (24B) | Line Ptr 1 (4B) | Line Ptr 2 (4B) | Ptr 3 ...  |
|                   +--- trỏ tới vị trí thật của từng dòng           |
|                                                                    |
|                      <<< Vùng trống (Free Space) >>>               |
|                                                                    |
| ... | [Hdr 23B | Dòng 3] | [Hdr 23B | Dòng 2] | [Hdr 23B | Dòng 1] |
+--------------------------------------------------------------------+
                       (Các dòng xếp từ cuối Page ngược lên)
```

Ba chi tiết kỹ thuật bên trong Page ảnh hưởng trực tiếp tới hiệu năng code backend của bạn:

- **Địa chỉ dòng TID `(page, slot)`:** Mảng con trỏ ở đầu page (*line pointer*, 4 byte/phần tử) giúp index lưu địa chỉ ổn định `(số page, vị trí slot)` mà không bị gãy khi PostgreSQL dồn chống phân mảnh bên trong page.
- **Overhead 23 byte MVCC mỗi dòng:** Trước các cột dữ liệu thật, mỗi dòng mang sẵn khoảng 23 byte header lưu dấu vết transaction nào tạo/xoá dòng đó (cơ chế MVCC). Dòng càng **rộng** (nhiều cột nặng), mỗi page 8 KB chứa càng ít dòng, khiến cùng một thao tác quét 10.000 dòng phải đọc nhiều page hơn.
- **Cơ chế TOAST (*The Oversized-Attribute Storage Technique*):** Một dòng PostgreSQL không được phép vắt ngang hai page. Khi một cột văn bản/JSON quá dài làm dòng vượt ngưỡng khoảng **2 KB**, PostgreSQL tự động nén và/hoặc đẩy giá trị cột đó ra một bảng phụ gọi là **TOAST table**, chỉ giữ lại một con trỏ 18 byte ở bảng chính. Nếu API danh sách sản phẩm chỉ cần `id, name, price` nhưng bạn tiện tay viết `SELECT *`, PostgreSQL phải nhảy thêm sang bảng TOAST để đọc và giải nén cột `description` dài hàng chục KB không ai dùng tới, vừa tốn I/O đĩa vừa tốn băng thông mạng và phá luôn cơ hội chạy Index-Only Scan!

### 3.2 Kiến trúc 2 tầng RAM: Buffer Pool (`shared_buffers`) + OS Page Cache

Khác với nhiều hệ quản trị CSDL quản lý đĩa trực tiếp (*Direct I/O*), PostgreSQL sử dụng **kiến trúc bộ nhớ đệm 2 tầng** phối hợp cùng hệ điều hành Linux:

```text
                         [ Executor cần Page #1204 ]
                                     |
                                     v
             +-----------------------------------------------+
             | Tầng 1: PostgreSQL Buffer Pool                |
             |         (shared_buffers, thường ~25% RAM)     |
             +-----------------------------------------------+
                    |                                |
                Cache HIT                        Cache MISS
              (vài µs, trả ngay)              (gọi syscall read)
                                                     |
                                                     v
             +-----------------------------------------------+
             | Tầng 2: OS Page Cache (RAM còn lại của Linux) |
             +-----------------------------------------------+
                    |                                |
               OS Cache HIT                     OS Cache MISS
            (vẫn là RAM, ~10 µs)              (đọc SSD/NVMe thật)
                                                     |
                                                     v
                                           [ Ổ đĩa SSD / NVMe ]
```

Hãy theo dõi sự khác biệt giữa lần chạy đầu (cache lạnh) và lần chạy thứ hai (cache nóng) qua sơ đồ luồng sau:

```flow
title: Lần chạy đầu (Cold Cache) so với lần chạy sau (Warm Cache)
actors: Executor, shared_buffers, OS Page Cache, Disk (SSD)
note: Lần 1 — ngay sau khi restart DB, cả 2 tầng RAM đều trống
Executor -> shared_buffers: Xin Page #1204 của bảng orders | Cache miss ở tầng 1.
shared_buffers -> OS Page Cache: Syscall read() lấy Page #1204 | Cache miss luôn ở tầng 2.
OS Page Cache -> Disk (SSD): Đọc khối 8 KB từ ổ đĩa | Bước chậm nhất trong cả hành trình.
Disk (SSD) --> OS Page Cache: Trả Page #1204 | OS giữ bản sao trong Page Cache.
OS Page Cache --> shared_buffers: Nạp vào slot trống trong shared_buffers | Lặp lại nhiều page -> lần 1 mất 400 ms.
shared_buffers --> Executor: Trả Page #1204
note: Lần 2 — 2 giây sau, cùng truy vấn
Executor -> shared_buffers: Xin Page #1204 của bảng orders | Page đã nằm sẵn trong RAM (shared hit)!
shared_buffers --> Executor: Trả ngay không chạm OS/Disk | Không còn I/O đĩa -> lần 2 chỉ mất 15 ms.
```

Những cơ chế vận hành cốt lõi của Buffer Pool bạn cần nắm chắc:

- **Tại sao `shared_buffers` mặc định 128 MB và thường chỉ đặt ~25% RAM (không đặt 80%)?** Nếu cấp quá nhiều RAM cho `shared_buffers`, bạn đang thu hẹp **OS Page Cache** (vốn cần cho file dữ liệu, WAL và tiến trình OS), tăng hiện tượng lưu trùng trang ở cả hai tầng (*double buffering*) và làm nặng bước quét ghi dirty page lúc checkpoint. Tham số **`effective_cache_size`** (thường đặt ~50–75% tổng RAM) **không cấp phát RAM** mà chỉ báo cho Planner biết tổng ước lượng của `shared_buffers + OS Page Cache` để Planner tự tin hơn khi chọn Index Scan.
- **Thuật toán đẩy trang (*Clock Sweep*):** Mỗi page trong `shared_buffers` có bộ đếm tần suất dùng (`usage_count`, tối đa **5**). Khi cần chỗ trống, "kim đồng hồ" quay vòng giảm dần bộ đếm; page nào tụt về 0 sẽ bị thay ra, nhờ vậy các page nóng (như Root/Branch của B-Tree) luôn trụ vững trên RAM.
- **Chống "báo cáo phá sạch cache" (*Buffer Ring*):** Khi một câu `Seq Scan` quét bảng lớn hơn **1/4 `shared_buffers`**, PostgreSQL cấp riêng cho nó một vòng đệm nhỏ đúng **256 KB** để xoay vòng, đảm bảo một câu báo cáo quét 50 GB lịch sử không hất văng toàn bộ dữ liệu nóng của các API đặt hàng ra khỏi RAM.
- **Ghi dữ liệu cũng đi qua Buffer Pool:** Lệnh `UPDATE` chỉ sửa page ngay trong RAM và đánh dấu **dirty page** (trang bẩn), rồi ghi bản ghi **WAL** xuống đĩa lúc `COMMIT` để đảm bảo bền vững. Các tiến trình nền (*background writer* và *checkpointer*) sẽ gom các trang bẩn ghi tuần tự xuống file dữ liệu sau.
- **Chỉ số sức khoẻ:** Kiểm tra tỉ lệ cache hit qua `blks_hit` và `blks_read` trong `pg_stat_database`. Hệ thống OLTP khoẻ mạnh thường đạt **trên 99%**.

## 4. Round trip, N+1 Query và Triển khai thực tế trong Spring Boot

Mục này giải quyết vấn đề thứ hai của ShopNow (101 câu SQL mỗi câu 1 ms thành 300 ms), hướng dẫn đọc số page qua `EXPLAIN (ANALYZE, BUFFERS)`, bắt N+1 từ phía database và khoá chặt nó bằng test tự động trong Spring Boot.

### 4.1 N+1 Query nhìn từ phía Database: độ trễ mạng ăn sạch hiệu năng

Mỗi câu SQL gửi đi đều tốn ít nhất **1 round trip** mạng (gửi câu lệnh → chờ DB xử lý → nhận kết quả). Ngay cả khi ứng dụng Spring Boot và PostgreSQL nằm cùng Availability Zone trên cloud, mỗi round trip mạng vẫn tốn khoảng **0,5–2 ms** (số liệu minh hoạ).

Khi màn hình lịch sử lấy 50 đơn hàng nhưng lại dính lazy-loading trong vòng lặp:
- **1 câu** lấy 50 đơn.
- **50 câu** lấy `order_lines` cho từng đơn.
- **50 câu** lấy `payments` cho từng đơn.

Tổng cộng **101 round trip**. Nếu mỗi câu DB chỉ chạy 1 ms và độ trễ mạng đi-về là 2 ms, tổng thời gian chờ tuần tự là `101 × (1 + 2) ≈ 303 ms` — trong đó **hai phần ba thời gian nằm ở dây mạng**, cộng thêm 101 lượt mượn/trả connection, Parse/Plan phía DB và chuyển đổi object phía Java!

```flow
title: N+1 (51 round trip) so với truy vấn gom ANY($1) (2 round trip)
actors: OrderService, PostgreSQL
OrderService -> PostgreSQL: SELECT id, status FROM orders WHERE customer_id = 42 LIMIT 50 | Lượt 1: lấy danh sách 50 đơn.
PostgreSQL --> OrderService: Trả về 50 dòng đơn hàng
note: Cách lỗi N+1: lặp qua 50 đơn, mỗi đơn bắn 1 câu riêng
OrderService -> PostgreSQL: SELECT ... FROM order_lines WHERE order_id = 1001 | Lượt 2 (thêm ~2 ms mạng).
PostgreSQL --> OrderService: Dòng sản phẩm đơn 1001
OrderService -> PostgreSQL: SELECT ... FROM order_lines WHERE order_id = 1002 | Lặp lại tới lượt 51 -> tổng ~153 ms!
PostgreSQL --> OrderService: Dòng sản phẩm đơn 1002
note: Cách sửa: gom 50 order_id vào đúng 1 truy vấn
OrderService -> PostgreSQL: SELECT ... FROM order_lines WHERE order_id = ANY($1) | Lượt 2 duy nhất cho cả 50 đơn.
PostgreSQL --> OrderService: Toàn bộ dòng sản phẩm của 50 đơn | Cắt giảm từ 51 xuống còn 2 round trip!
```

Nhìn sơ đồ trên, bạn hiểu ngay vì sao **đánh thêm index không bao giờ chữa được N+1**: index có thể kéo thời gian thực thi mỗi câu từ 1 ms xuống 0,1 ms, nhưng nó không giảm được một round trip mạng nào trong 101 lượt đi về cả!

### 4.2 Soi số Page đọc bằng `EXPLAIN (ANALYZE, BUFFERS)` và bắt N+1 bằng `pg_stat_statements`

Trước khi sửa bất cứ truy vấn nào, hãy đo đúng **số page chạm tới** (`shared hit` từ RAM vs `shared read` từ OS/đĩa) thay vì chỉ nhìn tổng thời gian:

```sql
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, status, created_at
FROM orders
WHERE customer_id = 42
  AND created_at >= now() - interval '7 days';
```

Kết quả trả về cho thấy rõ bức tranh thực thi (số liệu minh hoạ):

```text
Index Scan using idx_orders_customer on orders
  (cost=0.43..96.12 rows=28 width=24)
  (actual time=0.031..0.084 rows=30 loops=1)
  Index Cond: (customer_id = 42)
  Filter: (created_at >= (now() - '7 days'::interval))
  Buffers: shared hit=34
Planning Time: 0.120 ms
Execution Time: 0.110 ms
```

Nhìn vào hai dòng quan trọng nhất: Planner ước lượng `rows=28` sát với thực tế `rows=30` (thống kê tốt), và `Buffers: shared hit=34` chứng tỏ cả 34 page 8 KB đều nằm sẵn trong `shared_buffers`, không tốn một lần đọc ngoài nào. Nếu là lần chạy lạnh ngay sau khi restart, bạn sẽ thấy `shared read=34`.

Để bắt N+1 trên production — nơi không câu nào đủ chậm để lọt vào slow query log — hãy dùng extension **`pg_stat_statements`** (nạp qua `shared_preload_libraries`) và sắp xếp theo số lần gọi **`calls DESC`**:

```sql
SELECT calls,
       round(mean_exec_time::numeric, 2) AS avg_ms,
       round(total_exec_time::numeric)   AS total_ms,
       left(query, 65)                   AS query
FROM pg_stat_statements
ORDER BY calls DESC
LIMIT 10;
```

Nếu API danh sách đơn chỉ được gọi 48.000 lần trong ngày, mà bảng thống kê hiện `calls = 2.400.000, avg_ms = 0.08` cho câu `SELECT ... FROM order_lines WHERE order_id = $1`, bạn vừa bắt quả tang lỗi N+1 nhân đúng 50 lần!

Để ghi lại cả plan thật kèm tham số của các câu chạy chậm đột xuất trên production, bật thêm `log_min_duration_statement` và `auto_explain` trong `postgresql.conf`:

```properties
log_min_duration_statement = 200ms
shared_preload_libraries = 'pg_stat_statements,auto_explain'
auto_explain.log_min_duration = 500ms
auto_explain.log_analyze = on
auto_explain.log_buffers = on
auto_explain.sample_rate = 0.1      # chỉ lấy mẫu 10% để giảm overhead
```

### 4.3 Gom truy vấn, Streaming với `fetchSize` và Test chặn N+1 trên CI

Để sửa N+1 trên màn hình lịch sử đơn hàng của ShopNow, bạn gom 50 câu nhỏ thành một câu dùng toán tử mảng `ANY($1)` của PostgreSQL (ưu điểm so với `IN (?,?,...)` là chỉ tạo **1 mẫu câu lệnh** duy nhất cho PreparedStatement và `pg_stat_statements` bất kể mảng có 5 hay 50 phần tử):

```sql
-- Cách 1: 1 câu lấy dòng của cả 50 đơn, ghép Map<orderId, List<Line>> ở Java
SELECT order_id, product_id, quantity, price_vnd
FROM order_lines
WHERE order_id = ANY($1);

-- Cách 2: JOIN một lượt (chỉ đẹp khi quan hệ N-1 hoặc 1-1, ít cột lặp)
SELECT o.id, o.status, l.product_id, l.quantity
FROM (SELECT id, status FROM orders WHERE customer_id = $1
      ORDER BY created_at DESC LIMIT 50) o
LEFT JOIN order_lines l ON l.order_id = o.id;
```

**Chặn N+1 tái xuất hiện bằng Test tự động:** Lỗi N+1 rất dễ quay lại sau vài tháng khi một đồng nghiệp thêm một trường lazy mới vào DTO. Hãy khoá cứng số lượng câu SQL trong bài integration test bằng Hibernate `Statistics` (`spring.jpa.properties.hibernate.generate_statistics=true` trong profile test):

```java
@SpringBootTest
class OrderHistoryQueryCountIT {

    @Autowired OrderHistoryService service;
    @Autowired EntityManagerFactory emf;

    @Test
    void orderHistoryExecutesConstantQueryCountRegardlessOfOrderSize() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        // Khách 42 có sẵn 50 đơn trong dữ liệu test
        var result = service.getHistory(42L, 50);

        assertThat(result).hasSize(50);
        // Phải là hằng số (<= 3 câu), tuyệt đối không tăng tuyến tính theo 50 đơn
        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3);
    }
}
```

**Lưu ý bài toán ngược lại — đọc hàng triệu dòng trong 1 câu SQL (Export CSV):** Mặc định driver **PgJDBC** đọc **toàn bộ** kết quả câu `SELECT` nạp vào RAM Heap của JVM trước khi trả dòng đầu tiên — xuất bảng 2 triệu đơn sẽ ném ngay `OutOfMemoryError`. Để chuyển sang đọc cuốn chiếu từng đợt bằng server-side cursor, bạn bắt buộc phải **tắt autocommit** (chạy trong `@Transactional(readOnly = true)`) và đặt `fetchSize` trên một `JdbcTemplate` cục bộ:

```java
@Transactional(readOnly = true)
public void exportOrdersCsv(Writer out) {
    // Khởi tạo bản riêng để không ảnh hưởng bean JdbcTemplate dùng chung
    JdbcTemplate streamingJdbc = new JdbcTemplate(dataSource);
    streamingJdbc.setFetchSize(1_000); // PgJDBC kéo mỗi đợt 1.000 dòng

    streamingJdbc.query(
        "SELECT id, status, total_vnd FROM orders ORDER BY id",
        rs -> writeCsvLine(out, rs)
    );
}
```

Đừng bao giờ gọi `setFetchSize` trực tiếp lên bean `JdbcTemplate` singleton dùng chung toàn ứng dụng vì mọi truy vấn ngắn khác sẽ bị ép mở cursor (và mất luôn khả năng chạy Parallel Query của PostgreSQL).

## 5. Bẫy thường gặp và sự cố

### 5.1 N+1 ẩn trong ORM không bao giờ xuất hiện trong Slow Query Log

- **Triệu chứng:** API danh sách chậm tỉ lệ thuận với tham số `pageSize` (lấy 10 đơn mất 40 ms, lấy 50 đơn mất 200 ms), nhưng slow query log trên database hoàn toàn sạch bóng.
- **Nguyên nhân:** Hibernate/JPA kích hoạt lazy-loading cho từng phần tử trong vòng lặp (hoặc đổi bừa sang `FetchType.EAGER` khiến mọi nơi tải Entity đều kéo theo dây chuyền truy vấn phụ).
- **Cách phát hiện:** Soi `pg_stat_statements` sắp xếp `ORDER BY calls DESC`, hoặc xem distributed tracing thấy hàng chục span SQL giống hệt nhau nối đuôi dưới cùng một HTTP request.
- **Cách sửa:** Gom bằng `ANY($1)`, `JOIN FETCH`, `@EntityGraph` hoặc `@BatchSize` / `hibernate.default_batch_fetch_size`; viết test khẳng định số câu SQL là hằng số như Mục 4.3.

### 5.2 Đánh giá tối ưu truy vấn bị Buffer Pool đánh lừa

- **Triệu chứng:** Bạn sửa một câu SQL trên máy dev hoặc staging, thấy thời gian giảm từ 320 ms xuống 12 ms rồi tự tin đẩy lên production — nhưng production vẫn chạy chậm y như cũ.
- **Nguyên nhân:** Bạn đang so **lần chạy 1 (cold cache, phải đọc đĩa)** của câu cũ với **lần chạy 2 (warm cache, đọc từ RAM)** của câu mới; hơn nữa dữ liệu máy dev quá nhỏ nên nằm gọn 100% trong RAM.
- **Cách phát hiện:** Luôn bật `BUFFERS` khi đo (`EXPLAIN (ANALYZE, BUFFERS)`); nếu câu cũ hiện `shared read=15000` còn câu mới hiện `shared hit=15000` thì **tổng số page chạm tới không hề giảm**!
- **Cách sửa:** Đánh giá dựa trên **tổng số page chạm tới (`hit + read`)** — đây là chỉ số ổn định không bị cache làm nhiễu — và chạy lặp nhiều lần trên dữ liệu có kích thước gần sát production.

### 5.3 Thống kê cũ (`pg_stats`) khiến Planner chọn sai thuật toán

- **Triệu chứng:** Truy vấn đột nhiên chậm hàng trăm lần sau đợt import dữ liệu lớn, hoặc vừa tạo bảng mới nạp 5 triệu dòng; `EXPLAIN ANALYZE` hiện Planner ước lượng `rows=1` nhưng thực tế trả về `500.000` dòng và chọn `Nested Loop` thay vì `Hash Join`.
- **Nguyên nhân:** `ANALYZE` chưa kịp chạy (autovacuum chỉ tự chạy `ANALYZE` sau khi bảng thay đổi quá ngưỡng mặc định `50 + 10%` số dòng). Lưu ý tránh nhầm 3 lệnh khác nhau: **`ANALYZE`** lấy mẫu cập nhật thống kê cho Planner, **`VACUUM`** dọn dòng chết, còn **`EXPLAIN ANALYZE`** chạy thật câu SQL để đo kế hoạch thực thi.
- **Cách phát hiện:** Kiểm tra cột `last_analyze`, `last_autoanalyze` trong `pg_stat_user_tables` và đối chiếu `rows` ước lượng với `actual rows` trong plan.
- **Cách sửa:** Chủ động chạy `ANALYZE <ten_bang>;` ngay cuối mỗi job bulk load / migration dữ liệu lớn.

:::pitfall Lạm dụng `SELECT *` và quên `ORDER BY` khi dùng `LIMIT`
Viết `SELECT *` trên bảng có cột `TEXT`/`JSONB` lớn khiến PostgreSQL phải đọc thêm bảng phụ **TOAST** để giải nén dữ liệu không dùng tới, đồng thời khoá chết cơ hội chạy Index-Only Scan. Bên cạnh đó, dùng `LIMIT 20` mà thiếu `ORDER BY` (hoặc `ORDER BY` trên cột có giá trị trùng mà không thêm `id` làm tie-breaker) sẽ trả về danh sách nhảy lung tung ngay khi bảng có `UPDATE`, `VACUUM` hoặc Planner đổi plan.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Khi tối ưu số round trip, câu hỏi thực tế nhất là: nên gom hết vào một câu `JOIN` khổng lồ hay tách thành 2–3 câu truy vấn gọn dùng `ANY($1)`?

| Chiến lược truy vấn | Ưu điểm | Nhược điểm / Cái giá | Khi nào phù hợp |
|---|---|---|---|
| **Nhiều câu nhỏ (N+1)** | Code ORM mặc định cực ngắn | Hàng chục–trăm round trip mạng; cạn connection pool khi tải cao | Tuyệt đối tránh cho API danh sách |
| **2–3 câu gọn dùng `ANY($1)`** | Giữ ít round trip (hằng số 2–3), **không nhân bản dòng**, dễ đọc và cache | Code Java tự nhóm kết quả vào `Map<orderId, List<...>>` | Danh sách có nhiều quan hệ **1–nhiều** (`orders` + `lines` + `payments`) |
| **1 câu `JOIN`** | Đúng **1 round trip** duy nhất | Nhân bản dữ liệu (Cartesian explosion) nếu `JOIN` nhiều bảng 1–nhiều cùng lúc | Quan hệ **1–1** hoặc **nhiều–1** (đơn kèm tên khách), hoặc ít cột |
| **1 siêu query gom mọi thứ** | 1 round trip | Câu SQL khó bảo trì, Planner dễ ước lượng sai khi nối > 8–12 bảng | Báo cáo phức tạp, cần đo `EXPLAIN` kỹ và tách CTE rõ ràng |

**Khi nào KHÔNG cần cố gom thành 1 câu SQL duy nhất:**
- **Hai bảng 1–nhiều song song (Cartesian product):** Nếu 1 đơn có 10 sản phẩm và 5 lịch sử thanh toán, `JOIN` thẳng 3 bảng sẽ phình thành `10 × 5 = 50` dòng trùng lặp cho mỗi đơn! Tách thành **3 câu truy vấn gọn** (1 câu lấy đơn, 1 câu lấy lines theo `ANY($1)`, 1 câu lấy payments theo `ANY($1)`) tốn đúng 3 round trip nhưng sạch, nhanh và nhẹ RAM hơn nhiều.
- **Lấy dữ liệu lớn theo lô / Export:** Cố nhồi hàng triệu dòng qua một lượt kéo không `fetchSize` sẽ làm JVM tràn Heap; hãy tách trang theo Keyset hoặc stream bằng cursor.

Cây quyết định nhanh khi thiết kế truy vấn lấy danh sách kèm dữ liệu liên quan:

```text
API lấy danh sách N bản ghi kèm quan hệ liên quan?
  |-- Quan hệ 1-1 hoặc N-1 (VD: đơn -> tên khách)
  |     +--> Gom bằng 1 câu JOIN (chỉ SELECT cột cần dùng)
  +-- Quan hệ 1-N (VD: đơn -> danh sách sản phẩm)
        |-- Chỉ 1 quan hệ 1-N, ít cột --> JOIN hoặc 2 câu ANY($1)
        +-- Từ 2 quan hệ 1-N trở lên -> Tách mỗi quan hệ 1 câu ANY($1)
                                        (3 round trip, không phình)
```

## 7. Checklist khi Review PR có truy vấn SQL / JPA

- **Không có `SELECT *` ở API danh sách?** Luôn liệt kê rõ cột (DTO Projection) để tránh kéo cột `TEXT`/`JSONB` trong TOAST và giữ đường cho Index-Only Scan.
- **Có vòng lặp gọi DB hoặc lazy-loading ẩn không?** Kiểm tra kỹ chỗ map Entity sang DTO; các endpoint danh sách quan trọng phải có test khẳng định số lượng SQL là hằng số.
- **Mọi câu có `LIMIT` đều có `ORDER BY` ổn định?** Đảm bảo có cột duy nhất (như `id`) làm tie-breaker để thứ tự không nhảy loạn khi dữ liệu thay đổi.
- **Tham số truyền qua `PreparedStatement`?** Không bao giờ nối chuỗi giá trị người dùng vào SQL; với danh sách ID động trên PostgreSQL, ưu tiên `= ANY($1)` thay vì sinh chuỗi `IN (?,?,...)` dài biến thiên.
- **Job đọc dữ liệu lớn đã stream đúng cách chưa?** Đảm bảo chạy trong `@Transactional(readOnly = true)` kèm `fetchSize` trên `JdbcTemplate` cục bộ thay vì nạp toàn bộ bảng vào `List<>`.

## 8. Góc phỏng vấn

:::interview "Một câu SELECT được PostgreSQL thực thi qua những bước nào? Vì sao lần chạy thứ hai lại nhanh hơn lần đầu?"
Trình bày rõ 4 tầng thực thi và 2 tầng RAM cache:

1. **Tiến trình backend & 4 tầng xử lý:** Câu SQL đi qua mạng tới backend process của connection → **Parser** kiểm tra cú pháp tạo Parse Tree → **Analyzer/Rewriter** tra catalog (`pg_class`, `pg_attribute`) kiểm tra bảng/cột/quyền và mở rộng View → **Planner (Optimizer)** dùng thống kê `pg_stats` (cập nhật bởi `ANALYZE`) tính chi phí các phương án quét (`Seq Scan`/`Index Scan`) và JOIN (`Nested Loop`/`Hash Join`/`Merge Join`) để chọn **Plan** rẻ nhất → **Executor** chạy cây Plan theo mô hình kéo (*pull-based*).
2. **Page 8 KB & 2 tầng RAM:** Database đọc dữ liệu theo từng **Page 8 KB** qua **Buffer Pool (`shared_buffers`)**. Lần chạy đầu (cold), page chưa có trong `shared_buffers` lẫn **OS Page Cache** nên phải đọc từ đĩa (chậm nhất). Lần chạy sau (warm), page đã nằm sẵn trong RAM (`shared hit`) nên trả về chỉ trong vài micro giây.

**Follow-up hay gặp:**
- *"Đặt `shared_buffers` thật lớn (ví dụ 80% RAM máy chủ) có làm database nhanh hơn không?"* → Không, thường phản tác dụng trên PostgreSQL. Vì PostgreSQL dùng chung với **OS Page Cache**, cấp 80% cho `shared_buffers` sẽ bỏ đói OS cache, gây trùng lặp page ở 2 tầng (*double buffering*) và tăng mạnh chi phí quét dirty page lúc checkpoint. Mức khởi điểm thực tế thường là **~25% RAM**.
- *"`PreparedStatement` giúp bỏ qua bước nào và có bẫy gì không?"* → Bỏ được bước **Parse** và (từ lần chạy thứ 6 trên server khi chuyển sang **generic plan**) bỏ luôn bước **Plan**. Bẫy là khi dữ liệu bị lệch nặng, generic plan có thể tệ với giá trị hiếm; khi đó cần ép `plan_cache_mode = force_custom_plan` ở phạm vi phù hợp.

**Bị trừ điểm:** Cho rằng database thực thi SQL theo đúng thứ tự viết chữ, nhầm `PreparedStatement` là "cache kết quả câu SELECT", hoặc đổ lỗi "database khởi động chậm" thay vì giải thích cơ chế Buffer Pool cold/warm.
:::

:::interview "N+1 query nhìn từ phía database là gì? Làm sao phát hiện trên production và sửa thế nào?"
N+1 là 1 câu lấy danh sách N bản ghi cộng N câu truy vấn lẻ lấy dữ liệu liên quan cho từng phần tử. Dù mỗi câu trong DB chỉ tốn dưới 1 ms, mỗi câu vẫn là **1 round trip mạng** (cộng thêm chi phí parse/plan và giữ connection), nên 101 câu dễ kéo API lên vài trăm mili giây mà **không câu nào xuất hiện trong slow query log**.

- **Phát hiện:** Soi **`pg_stat_statements`** sắp theo `ORDER BY calls DESC` — thấy một câu ngắn có `calls` cao gấp N lần lưu lượng gọi API; ở môi trường test thì bật Hibernate `Statistics` khẳng định số câu lệnh là hằng số.
- **Cách sửa:** Gom thành 1 câu dùng `WHERE order_id = ANY($1)` (ghép trong app, tránh phình dòng với quan hệ 1–nhiều) hoặc `JOIN` (với quan hệ N–1); ở JPA dùng `JOIN FETCH`, `@EntityGraph` hoặc `@BatchSize`.

**Follow-up hay gặp:**
- *"Tại sao thêm index vào khoá ngoại không sửa được lỗi N+1?"* → Index chỉ giúp mỗi câu con chạy nhanh hơn bên trong DB (từ 1 ms xuống 0,1 ms), nhưng **không giảm được số lượng round trip mạng**; với 100 round trip × 2 ms mạng thì API vẫn chậm trên 200 ms.
- *"Khi nào nên gom bằng `ANY($1)` thay vì `JOIN`?"* → Khi có từ 2 quan hệ 1–nhiều song song (như đơn hàng kèm cả `order_lines` và `payments`), `JOIN` một cục sẽ gây tích Đề-các nhân bản hàng loạt dòng dữ liệu truyền qua mạng; tách thành 2–3 câu `ANY($1)` giữ round trip ở mức hằng số mà dữ liệu truyền về cực gọn.

**Bị trừ điểm:** Chỉ trả lời "bật slow query log để tìm" hoặc "đổi `@OneToMany` sang `FetchType.EAGER` để sửa N+1".
:::

## Key takeaways

- PostgreSQL thực thi SQL qua 4 tầng: Parser, Analyzer/Rewriter, Planner (cost-based dựa trên `pg_stats`) và Executor vận hành theo mô hình kéo.
- Dữ liệu đọc ghi theo Page 8 KB qua 2 tầng RAM (`shared_buffers` và OS Page Cache); lần hai nhanh hơn lần đầu nhờ cache hit, không phải do DB "khởi động".
- Planner chọn Nested Loop, Hash Join hay Merge Join hoàn toàn theo ước lượng dòng; thống kê cũ (`ANALYZE`) là nguyên nhân hàng đầu gây chọn sai plan.
- Mỗi câu SQL là một round trip mạng; N+1 chậm do số lượng câu quá lớn, cần bắt bằng `pg_stat_statements` (xếp theo `calls`) và gom bằng `ANY($1)`/JOIN.
- Luôn đo hiệu năng bằng tổng số page (`EXPLAIN (ANALYZE, BUFFERS)`), tránh `SELECT *` kéo dữ liệu TOAST và dùng `fetchSize` khi đọc tập kết quả lớn.
