---
id: art-postgres-explain-analyze
slug: postgres-explain-analyze
title: "Đọc EXPLAIN ANALYZE trong PostgreSQL: từ cost model đến sửa truy vấn chậm"
summary: "Giải phẫu cách đọc cây EXPLAIN (ANALYZE, BUFFERS) từ trong ra ngoài: cost, actual time, rows ước lượng vs thực tế, loops, Buffers, spill Disk; quy trình 5 bước, case study 38 s xuống 0,07 ms và vận hành production."
topic: database
subtopic: "Query plan"
level: expert
readTimeMin: 36
tags: [postgresql, explain, query-plan, index, statistics, performance]
updatedAt: 2026-12-19
relatedQuestions: [q-database-05, q-database-29]
relatedArticles: [database-query-execution-basics, database-index-advanced]
---

Khi một API trên production bất ngờ vọt lên 38 giây, phản xạ phổ biến nhất là "đánh thêm index". Nhưng thực tế, phần lớn truy vấn chậm xảy ra trên những bảng **đã có sẵn index** — chỉ vì Query Planner ước lượng sai số dòng nên bỏ qua index, chọn nhầm Nested Loop hàng trăm nghìn vòng, hoặc đi ngược index thời gian rồi quét sạch 40 triệu bản ghi. Đọc thông thạo `EXPLAIN (ANALYZE, BUFFERS)` giúp bạn nhìn thẳng vào quyết định nội bộ của PostgreSQL để chữa đúng gốc rễ thay vì đoán mò.

*(Đã quen cấu trúc Cost Model và `pg_stats`? Bạn có thể lướt nhanh Mục 1–2 và nhảy thẳng tới Mục 3–4 để thực hành đọc cây plan từ trong ra ngoài, xem case study 38 giây xuống 0,07 ms và bộ công cụ vận hành production ở Mục 7.)*

## 1. Tổng quan: bài toán thực tế và bản chất của `EXPLAIN ANALYZE`

Mục này khởi đầu bằng một sự cố chậm bất thường có thật về mặt cơ chế trên bảng 40 triệu dòng, rồi phân định rạch ròi `EXPLAIN` và `EXPLAIN ANALYZE` đứng ở đâu trong đường đi của câu SQL.

### 1.1 Ca sự cố 38 giây của ShopNow: nhanh với seller lớn, timeout với seller mới

Sàn thương mại điện tử **ShopNow** có bảng `orders` chứa **40 triệu dòng** dùng chung cho mọi người bán (seller). Trang quản trị có mục "20 đơn thanh toán lỗi mới nhất" chạy câu SQL rất đơn giản: lọc theo `seller_id`, `status = 'FAILED'`, sắp `ORDER BY created_at DESC LIMIT 20`. Bảng đã có sẵn hai index đơn là `orders_created_at_idx (created_at)` và `orders_seller_id_idx (seller_id)`.

Thế nhưng đội hỗ trợ báo về một triệu chứng cực kỳ trái khoáy: các seller lớn (hàng triệu đơn) mở trang **tức thì dưới 20 ms**, còn vài seller mới mở gian hàng thì trang quay đúng **38 giây rồi timeout**. Log ở phía Spring Boot chỉ ghi chung chung *"truy vấn mất 38.214 ms"* chứ hoàn toàn không cho biết PostgreSQL đã làm gì bên dưới.

Nguyên nhân nằm ở bản chất khai báo của SQL: bạn chỉ nói **muốn lấy gì**, còn **Query Planner** tự chọn **cách lấy** dựa trên thống kê phân bố dữ liệu. Muốn bắt bệnh, bạn phải mở bảng kế hoạch thực thi (**execution plan**) mà Planner dựng ra.

### 1.2 Phân biệt `EXPLAIN` và `EXPLAIN ANALYZE` (và tương đương ở MySQL 8)

Cả hai lệnh đều in ra cây kế hoạch mà Planner chọn, nhưng khác biệt sống còn ở chỗ **có chạy thật câu SQL hay không**:

```text
  Câu SQL --> [ Parser / Rewriter ]
                       |
                       v
              [ Query Planner ] <--- tra thống kê (pg_stats)
                 |          |
        EXPLAIN (chỉ xem    | (cây Plan với cost & rows ước lượng)
        dự kiến, KHÔNG      v
        chạy câu SQL) [ Executor ] <--- đọc Buffer Pool / Disk thật
                            |
                     EXPLAIN (ANALYZE, BUFFERS)
                     (CHẠY THẬT + actual time, rows, loops, Buffers)
```

- **`EXPLAIN` (không `ANALYZE`):** Chỉ chạy tới hết bước Planner rồi in kế hoạch dự kiến kèm `cost` và `rows` ước lượng. An toàn để soi các câu truy vấn chạy hàng giờ hoặc câu `DELETE`/`UPDATE` trước khi chạy thật.
- **`EXPLAIN (ANALYZE, BUFFERS)`:** **Thực thi thật** câu SQL trên Executor và gắn thêm số liệu thực tế vào từng nút: thời gian chạy thật (`actual time`), số dòng thật (`rows`), số vòng lặp (`loops`) và số page 8 KB chạm tới (`Buffers`). Từ **PostgreSQL 18**, tuỳ chọn `BUFFERS` tự động bật cùng `ANALYZE`; trên PostgreSQL 16–17 bạn luôn nên gõ tường minh.
- **Lưu ý với MySQL:** Từ **MySQL 8.0.18+**, bạn có lệnh tương đương là `EXPLAIN ANALYZE` và `EXPLAIN FORMAT=TREE` (in dạng cây đọc từ trong ra ngoài khá giống PostgreSQL).

## 2. Giải phẫu Cost Model, Statistics (`pg_stats`) và cơ chế Executor

Để nhìn vào một plan sai và chỉ ngay ra *"tại sao Planner lại nghĩ quẩn như thế?"*, mục này mổ xẻ công thức tính chi phí, cách `ANALYZE` dựng thống kê `pg_stats`, và cơ chế kéo dữ liệu + chạy song song của Executor.

### 2.1 Cost Model: Planner tính con số `cost` như thế nào?

Planner không đo bằng mili giây mà tính bằng một đơn vị chi phí tương đối gọi là **cost** (mặc định 1 đơn vị = chi phí đọc tuần tự 1 page 8 KB), dựa trên các trọng số trong `postgresql.conf`:

| Tham số cấu hình | Mặc định | Ý nghĩa trong công thức tính Cost |
|---|---|---|
| `seq_page_cost` | `1.0` | Đọc tuần tự 1 page 8 KB |
| `random_page_cost` | `4.0` | Nhảy ngẫu nhiên đọc 1 page (đặt theo ổ HDD cũ; **trên SSD/NVMe nên đặt `1.1–1.5`**) |
| `cpu_tuple_cost` | `0.01` | Xử lý 1 dòng dữ liệu đọc lên |
| `cpu_index_tuple_cost` | `0.005` | Xử lý 1 mục index khi đi qua B-Tree |
| `cpu_operator_cost` | `0.0025` | Đánh giá 1 phép so sánh hoặc hàm lọc (`WHERE`) |
| `effective_cache_size` | `4 GB` | Gợi ý tổng RAM cache (`shared_buffers + OS cache`); không cấp phát RAM |

Ví dụ minh hoạ công thức Planner chấm điểm một `Seq Scan` trên bảng 1.000.000 dòng nằm trên 10.000 page với 1 điều kiện lọc:

```text
total_cost = (10.000 page × 1.0)         -- I/O đọc tuần tự
           + (1.000.000 dòng × 0.01)     -- CPU xử lý dòng
           + (1.000.000 dòng × 0.0025)   -- CPU đánh giá WHERE
           = 10.000 + 10.000 + 2.500 = 22.500
```

Nếu giữ mặc định `random_page_cost = 4.0` trên máy chủ SSD hiện đại, Planner sẽ coi mỗi lần nhảy Index Scan đắt gấp 4 lần đọc tuần tự và **bỏ qua index một cách oan uổng**. Ngoài ra, có ba ngưỡng quan trọng ảnh hưởng trực tiếp tới hình dạng plan:
- **Giới hạn thứ tự JOIN:** Planner dùng quy hoạch động thử mọi thứ tự JOIN trong nhóm tối đa `join_collapse_limit` bảng (mặc định **8**). Từ `geqo_threshold` bảng (mặc định **12**) trở lên, nó chuyển sang thuật toán di truyền gần đúng (**GEQO**) — các câu query tự sinh nối 15 bảng có plan *"lúc nhanh lúc chậm"* thường rơi vào đây.
- **Song song hoá (Parallel Query):** Các tham số `parallel_setup_cost` (`1.000`), `parallel_tuple_cost` (`0.1`) và `min_parallel_table_scan_size` (`8 MB`) quyết định bảng phải đủ lớn để bù chi phí khởi động worker.
- **Biên dịch JIT (`jit_above_cost = 100.000`):** Khi tổng chi phí ước lượng vượt 100.000, PostgreSQL dùng LLVM biên dịch biểu thức sang mã máy. Nếu ước lượng sai làm một câu API giao dịch ngắn bị nhảy quá 100.000 cost, riêng thời gian biên dịch JIT đã ngốn 50–400 ms vô ích — nhiều hệ thống OLTP đặt `jit = off` hoặc nâng ngưỡng cao hơn.

### 2.2 Thống kê (`pg_stats`), MCV, Histogram và Extended Statistics

Mọi phép tính cost ở trên đều nhân trực tiếp với **số dòng ước lượng (`rows`)**. Planner lấy dữ liệu để ước lượng từ bảng thống kê hệ thống `pg_stats`, được cập nhật bởi lệnh **`ANALYZE`** (chạy tay hoặc qua autovacuum). `ANALYZE` không đọc cả bảng mà lấy mẫu `300 × default_statistics_target` dòng (mặc định `100` → **30.000 dòng**) rồi lưu 4 nhóm thông số cho mỗi cột:

| Cột trong `pg_stats` | Công dụng khi Planner ước lượng |
|---|---|
| `most_common_vals` / `most_common_freqs` (**MCV**) | Danh sách tối đa 100 giá trị phổ biến nhất kèm tần suất (ví dụ `status = 'PAID'` chiếm 92%) |
| `n_distinct` | Số giá trị phân biệt; mọi giá trị **không nằm trong MCV** bị chia đều phần tần suất còn lại |
| `histogram_bounds` | Chia phần giá trị ngoài MCV thành các khoảng đều nhau để ước lượng phép so sánh khoảng (`>`, `BETWEEN`) |
| `correlation` | Độ tương quan (`-1` tới `1`) giữa thứ tự giá trị cột và vị trí vật lý trên đĩa (càng gần ±1 thì Index Scan càng ít nhảy đĩa) |

Bốn "điểm mù" của `pg_stats` là nguồn gốc của trên 80% plan xấu trên production:

1. **Giá trị hiếm bị đoán theo mức trung bình:** Seller 42 mới mở không nằm trong top 100 MCV, nên Planner chia đều phần còn lại và đoán họ có **800 đơn** dù thực tế chỉ có **9 đơn**.
2. **Giả định các cột độc lập nhau:** Khi gặp `WHERE country = 'VN' AND city = 'Hanoi'`, Planner **nhân** xác suất hai điều kiện với nhau (`30% × 6% = 1,8%`), trong khi mọi khách ở Hà Nội đều ở Việt Nam (thực tế là **6%**, lệch 3,3 lần — ghép 3–4 cột tương quan có thể lệch hàng trăm lần!). Từ **PostgreSQL 10+** (và `mcv` từ **PG 12+**), bạn sửa triệt để bằng **Extended Statistics** (`CREATE STATISTICS ... (dependencies, ndistinct, mcv) ON country, city FROM customers;`).
3. **Biểu thức không có thống kê rơi về tỉ lệ giả định cứng:** Với `WHERE lower(email) = $1` (không có expression index hay extended statistics trên biểu thức của PG 14+), Planner đoán mù **0,5%** bảng (40 triệu dòng → tưởng 200.000 dòng!); với so sánh khoảng một phía trên biểu thức (`price * qty > $1`) nó đoán **33%**.
4. **Ngưỡng `autovacuum` quá rộng cho bảng khổng lồ:** Mặc định autovacuum chỉ tự chạy `ANALYZE` khi số dòng thay đổi vượt `50 + 10%` số dòng của bảng. Bảng 400 triệu dòng phải biến động **40 triệu dòng** mới tự cập nhật thống kê!

### 2.3 Executor chạy kiểu kéo, 3 thuật toán JOIN và Plan Song Song

Plan là một cây các toán tử (**node**). Executor vận hành theo cơ chế **kéo (pull-based)**: node gốc xin từng dòng từ node con kéo xuống tới node lá. Nhờ đó node `Limit` có thể **dừng sớm** ngay khi gom đủ 20 dòng — đây là lý do mỗi node luôn có hai con số **`startup cost`** (chi phí ra dòng đầu tiên) và **`total cost`** (chi phí ra hết mọi dòng):

```flow
title: Executor chạy theo mô hình kéo: Limit dừng sớm Index Scan
actors: Client, Limit (20), Index Scan, Heap Table
Client -> Limit (20): Yêu cầu kết quả | Node gốc bắt đầu kéo từng dòng từ node con.
Limit (20) -> Index Scan: Xin dòng tiếp theo | Index trên (seller_id, status, created_at DESC) đã xếp sẵn.
Index Scan -> Heap Table: Đọc dòng theo TID mới nhất | Startup cost cực thấp vì không có bước Sort chặn luồng.
Heap Table --> Index Scan: Đơn lỗi #1
Index Scan --> Limit (20): Trả đơn lỗi #1 | Lặp tiếp tới khi đủ 20 dòng (hoặc hết 9 dòng của seller).
Limit (20) --> Client: Đủ 20 dòng -> NGỪNG KÉO! | Index Scan dừng tức thì dù bảng có 40 triệu dòng.
```

Khi nối hai bảng, Planner chọn 1 trong 3 node JOIN (kèm node **`Memoize`** từ **PostgreSQL 14+** để cache lại kết quả tra cứu lặp của bảng trong cho Nested Loop):

```flow
title: Hash Join chạy 2 pha (Build bảng nhỏ trong work_mem -> Probe bảng lớn)
actors: Hash Join, Seq Scan (nhỏ), Hash Table (RAM), Seq Scan (lớn)
Hash Join -> Seq Scan (nhỏ): Đọc hết tập ước lượng nhỏ hơn | Pha Build: phải đọc xong toàn bộ bên này mới trả dòng đầu (startup cost cao).
Seq Scan (nhỏ) --> Hash Table (RAM): Băm khoá nối vào work_mem | Nếu vượt work_mem -> chia nhiều Batches ghi tạm ra đĩa!
Hash Join -> Seq Scan (lớn): Quét tập lớn đúng 1 lượt | Pha Probe: không cần index trên bảng lớn.
Seq Scan (lớn) -> Hash Table (RAM): Tra khoá nối O(1) trên RAM
Hash Table (RAM) --> Hash Join: Trả các cặp dòng khớp lên trên | Nếu Nested Loop, bảng nhỏ phải ở ngoài và bảng trong cần index.
```

Tóm tắt nhanh nhóm node đọc và nối bạn sẽ gặp liên tục trong plan:

| Nhóm Node | Loại Node | Dấu hiệu bình thường vs Cần báo động |
|---|---|---|
| **Quét (Scan)** | `Seq Scan` / `Index Scan` / `Index Only Scan` / `Bitmap Heap Scan` | Báo động khi `Seq Scan` có `Rows Removed by Filter` hàng triệu; `Index Only Scan` có `Heap Fetches` cao; `Bitmap Heap Scan` hiện `Heap Blocks: lossy` (thiếu `work_mem`). |
| **Nối (Join)** | `Nested Loop` / `Hash Join` / `Merge Join` | Báo động khi `Nested Loop` có `loops` hàng chục nghìn ở node con; `Hash Join` có `Batches > 1` (tràn đĩa); `Merge Join` phải kéo theo node `Sort` khổng lồ bên dưới. |
| **Song song** | `Gather` / `Gather Merge` + `Parallel Seq Scan` / `Partial Aggregate` | Chia block không trùng cho `Workers Launched` + 1 tiến trình chính (**`loops = workers + 1`**). Lưu ý: truy vấn đọc qua cursor (như PgJDBC đặt `fetchSize`) hoặc chứa hàm `PARALLEL UNSAFE` **không** được chạy song song! |

## 3. Giải phẫu cách đọc một cây `EXPLAIN (ANALYZE, BUFFERS)` từ trong ra ngoài

Mục này cầm tay chỉ việc cách đọc một bản in `EXPLAIN (ANALYZE, BUFFERS)` hoàn chỉnh: đi từ dưới lên trên, giải mã chính xác từng con số và nhận diện ngay nút thắt cổ chai chỉ trong 30 giây.

### 3.1 Quy tắc đọc cây từ trong ra ngoài và giải mã từng con số

Dữ liệu chảy từ **node lá sâu nhất** đi ngược lên **node gốc ở trên cùng**. Vì vậy, khi mở một plan, hãy đọc **từ trong ra ngoài (thụt lề sâu nhất trước), từ dưới lên trên**:

```text
  [Bước 4 - Node gốc]  Limit (actual time=85.3..85.3 rows=20 loops=1)
                          ^
  [Bước 3 - Giữa]      -> Nested Loop (actual time=0.05..85.3)
                           /                              \
  [Bước 1 - Nhánh ngoài]  /          [Bước 2 - Nhánh trong, 11870 lần]
   Index Scan customers              Index Scan orders
   (cost=0.42..310 rows=120)         (cost=0.43..18.30 rows=1)
   (actual time=0.02..2.1            (actual time=0.005..0.006
    rows=11870 loops=1)               rows=1 loops=11870)
```

Giải phẫu trọn bộ các thông số xuất hiện trong một node:

| Thông số trên Plan | Ý nghĩa chính xác & Công thức đọc bắt buộc |
|---|---|
| `cost=0.43..18.30` | `startup_cost..total_cost` **ước lượng** của Planner (đơn vị tương đối, không phải ms). |
| `rows=1` *(ngoặc đầu)* | Số dòng Planner **ước lượng** mỗi vòng lặp. |
| `width=32` | Kích thước trung bình mỗi dòng (byte). |
| `actual time=0.005..0.006` | Thời gian thực (ms) tới dòng đầu .. tới dòng cuối, **trung bình cho 1 lần lặp**. |
| `rows=1` *(ngoặc sau)* | Số dòng thực trả về, **trung bình cho 1 lần lặp**. |
| **`loops=11870`** | Số lần node này bị gọi lại (do `Nested Loop` hoặc số tiến trình trong `Parallel`). |
| `Buffers: shared hit=X read=Y dirtied=Z` | Số page 8 KB đọc từ `shared_buffers` (`hit`), phải xin từ OS/đĩa (`read`), hoặc bị làm bẩn (`dirtied`, thường do hint-bit/ghi). Bật `track_io_timing = on` để thấy thêm `I/O Timings` đo chính xác ms chờ đĩa. |
| `Sort Method: external merge Disk: 52MB` | Dữ liệu sắp xếp vượt `work_mem` và phải **tràn ra đĩa tạm** (cực chậm so với `quicksort Memory`). Tương tự với `Hash` hiện `Batches: 16`. |

**Ba quy tắc vàng không bao giờ được quên khi đọc số liệu:**
1. **LUÔN nhân `actual time` và `rows` với `loops`:** Trong ví dụ trên, node `Index Scan orders` ghi `actual time=0.005..0.006 rows=1 loops=11870`. Đừng nhìn `0.006 ms` mà tưởng nó nhanh — tổng thời gian thật của nó là **`0,006 × 11.870 ≈ 71,2 ms`** và trả tổng **`11.870` dòng**!
2. **Thời gian của node cha ĐÃ BAO GỒM mọi node con:** Để tính thời gian riêng của node `Nested Loop` (`85,3 ms`), phải trừ thời gian của hai node con (`2,1 ms` + `71,2 ms` = `73,3 ms`) → bản thân `Nested Loop` tốn `12 ms`.
3. **Đi tìm node đầu tiên (từ dưới lên) bị lệch ước lượng `rows`:** Nếu `rows` ước lượng và `actual rows` lệch **10 lần** là tín hiệu cảnh báo; lệch **100 lần** trở lên gần như chắc chắn là nguyên nhân gốc đẩy mọi node cha phía trên chọn sai thuật toán.

### 3.2 Đọc trọn vẹn một Plan bị ước lượng sai (Nested Loop thảm hoạ)

Báo cáo "đơn hàng của khách VIP Việt Nam" của ShopNow chạy chậm hơn kỳ vọng. Hãy chạy `EXPLAIN (ANALYZE, BUFFERS)` và đọc từ dưới lên:

```text
Nested Loop (cost=0.85..2510.40 rows=120 width=48)
            (actual time=0.045..85.310 rows=11870 loops=1)
  Buffers: shared hit=47622
  -> Index Scan using customers_country_idx on customers c
       (cost=0.42..310.22 rows=120 width=16)
       (actual time=0.020..2.110 rows=11870 loops=1)
       Index Cond: (country = 'VN')
       Filter: (tier = 'GOLD')
       Rows Removed by Filter: 31002
  -> Index Scan using orders_customer_id_idx on orders o
       (cost=0.43..18.30 rows=1 width=32)
       (actual time=0.005..0.006 rows=1 loops=11870)
       Index Cond: (customer_id = c.id)
Planning Time: 0.302 ms | Execution Time: 86.004 ms
```

Chẩn đoán trong 3 bước:
1. Nhánh lá đầu tiên (`customers`) có ước lượng `rows=120`, nhưng thực tế trả **`11.870`** dòng — **lệch gần 100 lần**! Đồng thời `Rows Removed by Filter: 31002` cho thấy index chỉ lọc `country = 'VN'` (42.872 dòng) rồi phải lọc tay cột `tier = 'GOLD'`.
2. Vì tin chỉ có 120 khách ở nhánh ngoài, Planner chọn **`Nested Loop`** (tra index bảng `orders` 120 lần thì siêu rẻ). Thực tế nó phải xoay **11.870 vòng** (`loops=11870`), chạm tới **47.622 page**!
3. **Nguyên nhân & Cách sửa:** ShopNow vừa import hàng chục nghìn khách Việt Nam nhưng chưa chạy `ANALYZE`. Cách sửa đầu tiên là chạy `ANALYZE customers;` (và cân nhắc composite index `(country, tier)` nếu báo cáo chạy thường xuyên) — không cần đụng vào cấu hình `enable_nestloop`.

### 3.3 Đọc Plan Song Song (`Gather`) và phần `JIT`

Với báo cáo doanh thu tháng quét 12 triệu dòng chạy mất 9 giây, plan xuất hiện thêm `Gather Merge`, `Sort Method: external merge Disk` và khối `JIT:`:

```text
Finalize GroupAggregate
  (actual time=8712.4..8890.1 rows=48210 loops=1)
  -> Gather Merge (actual time=8712.3..8851.7 rows=96402 loops=1)
       Workers Planned: 4 | Workers Launched: 1
       -> Sort (actual time=8698.0..8721.5 rows=48201 loops=2)
            Sort Key: seller_id
            Sort Method: external merge  Disk: 1824kB
            -> Partial HashAggregate (rows=48201 loops=2)
                 -> Parallel Seq Scan on orders (rows=6000000 loops=2)
                      Filter: (created_at >= '2026-11-01' AND ...)
                      Rows Removed by Filter: 14000000
JIT: Functions: 18 | Timing: ... Total 403.7 ms
Execution Time: 8902.6 ms
```

Bốn tín hiệu đắt giá lộ diện ngay trên 12 dòng plan:
1. **`Workers Planned: 4 | Workers Launched: 1`:** Planner dự trù 4 worker nhưng hệ thống đang hết slot `max_parallel_workers` (mặc định 8) nên chỉ cấp được 1 worker + 1 tiến trình chính (`loops=2`). Tổng dòng quét = `6.000.000 × 2 = 12 triệu` dòng.
2. **`Sort Method: external merge Disk: 1824kB`:** Sắp xếp chưa tới 2 MB mà đã tràn ra đĩa tạm vì `work_mem` quá thấp! Đặt `SET LOCAL work_mem = '64MB'` riêng cho transaction báo cáo là hết spill đĩa ngay.
3. **`Rows Removed by Filter: 14000000` (× 2 = 28 triệu dòng bị loại):** Quét 40 triệu dòng để lấy 30% dữ liệu tháng 11 — bài toán kinh điển để **Partitioning theo tháng**.
4. **`JIT ... Total 403.7 ms`:** Chiếm 4,5% với báo cáo 9 giây là ổn, nhưng nếu con số 403 ms này rơi vào một API 50 ms thì chính JIT là thủ phạm cần tắt (`jit = off`).

## 4. Quy trình chẩn đoán 5 bước và Case Study 38 giây xuống 0,07 ms

Mục này tổng hợp quy trình xử lý truy vấn chậm chuẩn Senior từ lúc nhận alert đến khi đo lại, giải quyết dứt điểm ca sự cố 38 giây của ShopNow ở Mục 1.1 và hướng dẫn tái hiện Generic Plan / viết test tự động.

### 4.1 Quy trình chẩn đoán 5 bước và tái hiện đúng tham số thật

Đọc `EXPLAIN` là **bước số 3**, tuyệt đối không phải bước đầu tiên:

1. **Chọn đúng câu SQL đắt nhất bằng `pg_stat_statements`:** Sắp theo **`total_exec_time DESC`** (một câu 5 ms chạy 2 triệu lần/giờ đốt CPU gấp nhiều lần câu 3 giây chạy 10 lần/ngày), và để ý tỉ lệ `max_exec_time` so với `mean_exec_time`:

```sql
SELECT queryid, calls,
       round(total_exec_time::numeric)    AS total_ms,
       round(mean_exec_time::numeric, 1)  AS mean_ms,
       round(max_exec_time::numeric)      AS max_ms,
       shared_blks_read,
       left(query, 65)                    AS query
FROM pg_stat_statements
ORDER BY total_exec_time DESC
LIMIT 10;
```

2. **Lấy đúng tham số thật gây chậm:** `pg_stat_statements` không lưu giá trị tham số. Hãy lấy từ log `auto_explain` / `log_min_duration_statement`, hoặc ở staging bật log Hibernate 6 (`org.hibernate.SQL: DEBUG` và `org.hibernate.orm.jdbc.bind: TRACE` — lưu ý không bật log bind ở production để tránh lộ PII).
3. **Chạy `EXPLAIN (ANALYZE, BUFFERS, SETTINGS)`** trên dữ liệu có kích thước và `pg_stats` sát production. Nếu câu SQL chạy trong Java qua `PreparedStatement`, nhớ kiểm tra cả **generic plan** (từ PostgreSQL 16+ dùng trực tiếp `EXPLAIN (GENERIC_PLAN)`, hoặc `PREPARE` rồi `EXECUTE` lặp 6 lần):

```sql
-- PostgreSQL 16+: soi thẳng generic plan với tham số $1, $2
EXPLAIN (GENERIC_PLAN)
SELECT id, total_amount FROM orders
WHERE seller_id = $1 AND status = $2
ORDER BY created_at DESC LIMIT 20;
```

4. **Lần từ dưới lên trên** tìm node đầu tiên có `rows` ước lượng lệch xa thực tế, `Rows Removed by Filter` lớn, `loops` cao hoặc `Disk` spill.
5. **Sửa đúng gốc rễ** (thống kê → index theo quy tắc ESR → viết lại SQL → `SET LOCAL work_mem`), rồi chạy lại `EXPLAIN (ANALYZE, BUFFERS)` đối chiếu số page đọc (`hit + read`).

### 4.2 Case Study ShopNow: giải cứu truy vấn 38 giây xuống 0,07 ms

*Số liệu dưới đây là ví dụ minh hoạ tự nhất quán dựa trên ca sự cố ở Mục 1.1 (bảng `orders` 40 triệu dòng, có sẵn 2 index đơn `orders_created_at_idx` và `orders_seller_id_idx`).*

**Trước khi sửa — chạy với seller mới `seller_id = 42`:**

```text
Limit (cost=0.56..48210.32 rows=20 width=32)
      (actual time=6.412..38214.551 rows=9 loops=1)
  Buffers: shared hit=38912450 read=2875402
  -> Index Scan Backward using orders_created_at_idx on orders
       (cost=0.56..1928390.77 rows=800 width=32)
       (actual time=6.410..38214.540 rows=9 loops=1)
       Filter: ((seller_id = 42) AND (status = 'FAILED'))
       Rows Removed by Filter: 39999991
       Buffers: shared hit=38912450 read=2875402
Planning Time: 0.214 ms | Execution Time: 38214.602 ms
```

Đọc plan chỉ mất 10 giây để thấy toàn bộ bi kịch:
- Planner ước lượng seller 42 có **800** đơn lỗi (vì không có trong MCV nên bị đoán theo trung bình).
- Nó cược rằng nếu đi ngược theo index `orders_created_at_idx` (để có sẵn thứ tự mới nhất khỏi Sort), nó chỉ phải lội `20 / 800 = 1/40` chiều dài bảng là đủ 20 dòng (`cost Limit ≈ 1.928.390 × 20 / 800 ≈ 48.210`), rẻ hơn hẳn việc tra `orders_seller_id_idx` rồi Sort.
- Nhưng thực tế seller 42 chỉ có đúng **9 đơn lỗi** — không bao giờ chạm đủ `LIMIT 20`! Executor bị buộc phải đi ngược quét sạch **40 triệu mục**, vứt bỏ **39.999.991 dòng** và đọc gần **2,9 triệu page từ ngoài RAM (~22 GB)** mất 38,2 giây! Với seller lớn có đơn lỗi rải đều mỗi phút, cú cược này lại trúng phóc nên trang mở tức thì.

**Sửa gốc rễ — thiết kế Composite Index theo quy tắc ESR (Equality → Sort → Range):**

Đặt hai cột so sánh bằng `=` (`seller_id, status`) lên trước, cột sắp xếp (`created_at DESC`) đứng sau. Nếu trang chỉ bao giờ lọc đơn `'FAILED'` (1% bảng), bạn thậm chí có thể biến nó thành Partial Index `WHERE status = 'FAILED'` nhỏ hơn 100 lần:

```sql
CREATE INDEX CONCURRENTLY idx_orders_seller_status_created
    ON orders (seller_id, status, created_at DESC);
ANALYZE orders;
```

**Sau khi sửa — chạy lại với đúng `seller_id = 42`:**

```text
Limit (cost=0.56..36.12 rows=20 width=32)
      (actual time=0.031..0.058 rows=9 loops=1)
  Buffers: shared hit=13
  -> Index Scan using idx_orders_seller_status_created on orders
       (cost=0.56..1423.07 rows=800 width=32)
       (actual time=0.030..0.055 rows=9 loops=1)
       Index Cond: ((seller_id = 42) AND (status = 'FAILED'))
       Buffers: shared hit=13
Planning Time: 0.190 ms | Execution Time: 0.074 ms
```

Cả hai điều kiện lọc nhảy từ `Filter` (đọc lên rồi mới vứt) vào thẳng **`Index Cond`** (nhảy trúng ngay khoanh vùng của seller 42). Số lần chạm page tụt từ **41,7 triệu** xuống còn đúng **13 page**, thời gian từ **38.214 ms** xuống **0,074 ms**! Hãy để ý chi tiết cực sâu: ước lượng `rows=800` **vẫn sai** so với thực tế `9`, nhưng plan mới **chịu được sai số ước lượng** vì nó không còn đánh cược vào sự phân bố đều của dữ liệu nữa.

### 4.3 Kiểm chứng kế hoạch thực thi tự động bằng Testcontainers (Java 21)

Với các câu truy vấn trọng yếu trong Spring Boot, bạn có thể parse trực tiếp JSON đầu ra của `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)` trong integration test để chặn sớm các regression làm tràn đĩa (`External Merge`) hoặc mất index:

```java
@SpringBootTest
@Testcontainers
class OrderExplainPlanIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void failedOrdersBySellerUsesEsrIndexWithoutFilterWaste() {
        String planJson = jdbc.sql("""
            SET LOCAL enable_seqscan = off;
            EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)
            SELECT id, total_amount, created_at FROM orders
            WHERE seller_id = :sid AND status = 'FAILED'
            ORDER BY created_at DESC LIMIT 20
            """)
            .param("sid", 42L)
            .query(String.class).single();

        assertThat(planJson)
            .contains("\"Index Name\": \"idx_orders_seller_status_created\"")
            .doesNotContain("\"Sort Method\": \"external merge\"")
            .doesNotContain("\"Filter\"");
    }
}
```

## 5. Bẫy thường gặp và sự cố

### 5.1 Bẫy `ORDER BY ... LIMIT` với dữ liệu phân bố lệch

- **Triệu chứng:** Truy vấn `WHERE seller_id = ? ORDER BY created_at DESC LIMIT 20` chạy vài ms với đa số seller nhưng treo hàng chục giây với seller mới hoặc seller đã lâu không có đơn.
- **Nguyên nhân:** Planner dùng index trên cột `created_at` với kỳ vọng các dòng khớp rải đều sẽ sớm đủ `LIMIT 20`, dẫn tới lội ngược cả bảng khi seller không có đơn mới.
- **Cách phát hiện:** `Limit` đứng trên `Index Scan Backward` của cột thời gian kèm `Filter` loại hàng chục triệu dòng (`Rows Removed by Filter`).
- **Cách sửa:** Tạo composite index theo thứ tự ESR `(seller_id, created_at DESC)` — không phải `(created_at, seller_id)` — để điều kiện nhảy vào `Index Cond`.

### 5.2 Thống kê cũ sau đợt bulk load khiến truy vấn chậm rồi "tự khỏi"

- **Triệu chứng:** Ngay sau job nạp 20 triệu dòng của một khách hàng lớn mới, trang của khách đó đột ngột chậm từ 20 ms lên 30 giây, nhưng vài tiếng sau lại tự nhiên nhanh trở lại dù không ai sửa code.
- **Nguyên nhân:** Lúc vừa nạp xong, `pg_stats` chưa có khách mới nên Planner ước lượng `rows=1` và chọn `Nested Loop` thay vì `Hash Join`; vài tiếng sau autovacuum mới chạy `ANALYZE` cập nhật thống kê nên triệu chứng "tự khỏi".
- **Cách phát hiện:** `EXPLAIN` lúc chậm hiện ước lượng `rows=1` so với hàng triệu dòng thực tế; `last_autoanalyze` trong `pg_stat_user_tables` cũ hơn thời điểm nạp dữ liệu.
- **Cách sửa:** Luôn chạy `ANALYZE <bảng>;` ở bước cuối mọi batch job nạp dữ liệu lớn; với bảng vài trăm triệu dòng, hạ ngưỡng tự phân tích xuống 1% và tăng độ chi tiết mẫu cho cột lệch:

```sql
ALTER TABLE orders SET (autovacuum_analyze_scale_factor = 0.01);
ALTER TABLE orders ALTER COLUMN seller_id SET STATISTICS 1000;
ANALYZE orders;
```

### 5.3 Các cột tương quan (`country` và `city`) làm sai ước lượng JOIN

- **Triệu chứng:** Câu `WHERE country = 'VN' AND city = 'Hanoi'` kết hợp `JOIN` ước lượng ít hơn thực tế nhiều lần, khiến Planner chọn `Nested Loop` chạy hàng chục nghìn vòng.
- **Nguyên nhân:** Planner mặc định coi các cột độc lập nhau và nhân các tỉ lệ lọc lại, làm sụt giảm giả con số `rows` ước lượng.
- **Cách phát hiện:** Node lá có 2–3 điều kiện trên các cột phụ thuộc nhau có `rows` ước lượng nhỏ hơn thực tế hàng chục lần dù vừa chạy `ANALYZE`.
- **Cách sửa:** Tạo thống kê mở rộng (PG 10+; `mcv` từ PG 12+) rồi chạy `ANALYZE`:

```sql
CREATE STATISTICS customers_geo_stats (dependencies, ndistinct, mcv)
    ON country, city FROM customers;
ANALYZE customers;
```

### 5.4 PreparedStatement chuyển sang Generic Plan và bẫy tăng `work_mem` toàn server

- **Triệu chứng:** (1) Chạy tay trong `psql` thấy nhanh, nhưng trong ứng dụng Java sau vài lượt gọi lại chậm đột biến với một vài tham số hiếm; hoặc (2) Thấy `Sort Method: external merge Disk: 180MB`, DBA tăng `work_mem = 512MB` toàn server thì vài tiếng sau máy chủ PostgreSQL chết **OOM Killer**.
- **Nguyên nhân:** (1) PgJDBC chuyển sang server-side prepared statement sau 5 lần chạy (`prepareThreshold`), và server chuyển sang **generic plan** từ lần chạy thứ 6 — tệ cho dữ liệu lệch hoặc làm mất Partial Index nếu cột điều kiện viết `= $1`. (2) `work_mem` là hạn mức cho **từng node** sort/hash (chứ không phải cho cả server hay cả connection): 1 câu phức tạp có 4 node hash × 2 worker song song × 150 connection có thể ăn tới `1.200 × work_mem` RAM!
- **Cách phát hiện:** Dùng `EXPLAIN (GENERIC_PLAN)` (PG 16+) để thấy plan đổi thành `$1`; kiểm tra `Batches > 1` hoặc `Disk:` trong plan.
- **Cách sửa:** Ép `plan_cache_mode = force_custom_plan` đúng phạm vi (`ALTER ROLE reporting SET ...` hoặc session), và luôn tăng `work_mem` cục bộ theo từng transaction báo cáo bằng **`SET LOCAL work_mem = '256MB';`** thay vì sửa toàn cục.

:::pitfall Chạy `EXPLAIN ANALYZE` lên `UPDATE` / `DELETE` trên production
`EXPLAIN ANALYZE` **thực thi thật** câu lệnh kèm mọi trigger của nó! Đừng bao giờ chạy trần `EXPLAIN ANALYZE DELETE FROM orders ...` trên dữ liệu thật — luôn bọc trong transaction và huỷ ngay sau khi xem plan (`BEGIN; EXPLAIN (ANALYZE, BUFFERS) DELETE ...; ROLLBACK;`). Lưu ý nhỏ: với `INSERT`, giá trị của `SEQUENCE` vẫn tăng lên dù bạn `ROLLBACK`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Chẩn đoán truy vấn chậm luôn là sự phối hợp công cụ đúng chỗ và sửa đúng nguyên nhân gốc — tuyệt đối tránh "sửa triệu chứng" như tắt `enable_seqscan` hay `enable_nestloop` toàn cục.

**Chọn công cụ chẩn đoán theo câu hỏi cần trả lời:**

| Công cụ | Trả lời câu hỏi gì | Không trả lời được |
|---|---|---|
| **APM / Log ứng dụng** | API nào chậm, câu SQL nào chiếm thời gian | Tại sao DB chạy chậm ở bước nào |
| **`pg_stat_statements`** | Câu SQL nào tốn nhiều tổng tài nguyên nhất (`total_exec_time`, `calls`, `max` vs `mean`) | Plan cụ thể và giá trị tham số của từng lần chạy |
| **`EXPLAIN` (không `ANALYZE`)** | Kế hoạch dự kiến an toàn không chạy thật | Thời gian thật và mức độ sai số ước lượng |
| **`EXPLAIN (ANALYZE, BUFFERS)`** | Plan thật, thời gian thật, sai số `rows`, I/O page, spill Disk | Vấn đề ngoài SQL (chờ lock, N+1, băng thông mạng) |

**Chọn cách sửa theo đúng nguyên nhân gốc:**

| Nguyên nhân phát hiện trên Plan | Cách sửa trúng gốc | Cách làm sai (tránh tuyệt đối) |
|---|---|---|
| `rows` ước lượng lệch sau bulk load | `ANALYZE`, hạ `autovacuum_analyze_scale_factor` | Thêm thêm index |
| Lệch ước lượng do cột phụ thuộc nhau | `CREATE STATISTICS` (`dependencies`, `mcv`) | Viết mẹo SQL lắt léo để "lừa" Planner |
| `Filter` loại hàng triệu dòng / `ORDER BY LIMIT` sai | Composite Index theo ESR / Partial / Covering Index | Đặt `enable_seqscan = off` trên production |
| Nhanh ở `psql`, chậm ở app sau 5 lần | `plan_cache_mode = force_custom_plan` cho role/session | Tắt `PreparedStatement` toàn hệ thống |
| `Sort Disk` hoặc `Hash Batches > 1` | `SET LOCAL work_mem` cho riêng transaction báo cáo | Tăng `work_mem` lên hàng trăm MB toàn server |
| `random_page_cost = 4.0` trên SSD | Hạ `random_page_cost` xuống `1.1–1.5` | Tạo hàng loạt index rồi thắc mắc sao không dùng |

**Khi nào `EXPLAIN ANALYZE` KHÔNG giải quyết được vấn đề:**
- **Truy vấn đang bị nghẽn Lock (chờ transaction khác):** `EXPLAIN ANALYZE` chỉ đo thời gian chạy sau khi đã lấy được lock hoặc bị treo cứng cùng câu lệnh; phải soi **`pg_locks`** và cột `wait_event_type` / `wait_event` trong **`pg_stat_activity`**.
- **Lỗi N+1 Query hoặc truyền tải payload khổng lồ qua mạng:** Từng câu SQL chạy 0,5 ms có plan hoàn hảo, nhưng gọi 200 lần hoặc trả về 50 MB JSON làm nghẽn mạng và GC ở JVM — phải soi `calls` trong `pg_stat_statements` và APM tracing.

Cây quyết định nhanh khi nhìn vào một bản `EXPLAIN (ANALYZE, BUFFERS)`:

```text
Đọc plan từ dưới lên trên -> So rows ước lượng với actual rows:
  |-- Lệch >= 10-100 lần?
  |     |-- Mới import / bảng lớn? --> ANALYZE & hạ autoanalyze
  |     |-- Cột liên quan nhau?    --> CREATE STATISTICS (mcv/dep)
  |     +-- Biểu thức / giá trị?   --> Expression stats / STATISTICS
  +-- Ước lượng ổn -> Tìm node tốn (actual time × loops) lớn nhất:
        |-- Filter loại triệu dòng --> Index ESR / bỏ hàm trên cột
        |-- Sort Disk / Batches>1  --> SET LOCAL work_mem / Index sort
        |-- shared read cao        --> Giảm số page / kiểm tra RAM
        +-- JIT / thiếu Worker     --> Tắt JIT OLTP / tách giờ báo cáo
```

## 7. Vận hành production

Trên production, hiếm khi bạn ngồi rình chạy tay `EXPLAIN ANALYZE` đúng khoảnh khắc sự cố xảy ra. Hệ thống cần cơ chế tự động ghi lại plan thật và bộ dashboard giám sát định kỳ.

### 7.1 Cấu hình `pg_stat_statements` và `auto_explain` an toàn ở tải cao

`auto_explain` tự động ghi trọn cây plan thật của mọi câu truy vấn vượt ngưỡng thời gian vào log PostgreSQL. Lưu ý cực quan trọng: bật `log_analyze = on` có chi phí đo thời gian đồng hồ cho mọi node trên mọi câu lệnh được lấy mẫu, nên trên hệ thống OLTP tải cao **bắt buộc kết hợp `sample_rate` và tắt `log_timing`**:

```properties
# postgresql.conf (thay đổi shared_preload_libraries cần restart)
shared_preload_libraries = 'pg_stat_statements,auto_explain'
track_io_timing = on

auto_explain.log_min_duration = '500ms'
auto_explain.log_analyze = on
auto_explain.log_buffers = on
auto_explain.log_timing = off           # giảm mạnh overhead CPU trên tải cao
auto_explain.log_nested_statements = on
auto_explain.sample_rate = 0.1          # chỉ lấy mẫu 10% câu lệnh
```

### 7.2 Bộ câu SQL chẩn đoán và ngưỡng Alert Production

| Nguồn theo dõi (`pg_stat_*`) | Ngưỡng Alert gợi ý | Hành động xử lý |
|---|---|---|
| `pg_stat_statements`: `max_exec_time / mean_exec_time` | Chênh lệch > **50×** (và `max > 2 s`) | Nghi ngờ lệch dữ liệu (bẫy `ORDER BY LIMIT` hoặc Generic Plan) → tái hiện bằng `auto_explain` / `GENERIC_PLAN` |
| `pg_stat_database`: `temp_bytes` / `temp_files` | Tăng đột biến liên tục | Có câu SQL bị `Sort Disk` / `Hash Batches > 1` → tìm bằng `pg_stat_statements.temp_blks_written` và chỉnh index / `SET LOCAL work_mem` |
| `pg_stat_database`: cache hit ratio (`blks_hit / (blks_hit + blks_read)`) | Tụt dưới **99%** ở OLTP | Truy vấn mới dính `Seq Scan` bảng lớn hoặc working set đã vượt RAM |
| `pg_stat_user_tables`: `last_autoanalyze`, `seq_scan` | Bảng lớn > 1 GB có `seq_scan` tăng mạnh hoặc lâu chưa `ANALYZE` | Kiểm tra missing index, chạy `ANALYZE` và hạ `autovacuum_analyze_scale_factor` |
| `pg_stat_user_indexes` & `pg_index` | `idx_scan = 0` dài ngày hoặc `NOT indisvalid` | Xoá index `INVALID` ngay; đối chiếu **cả Primary lẫn mọi Read Replica** (loại trừ `UNIQUE`/`PK`) trước khi `DROP INDEX CONCURRENTLY` |

Câu lệnh nhanh kiểm tra index chưa từng được dùng và index bị hỏng `INVALID` trên từng node:

```sql
-- 1. Tìm index hỏng sau lần chạy CREATE INDEX CONCURRENTLY bị ngắt
SELECT indexrelid::regclass AS invalid_idx FROM pg_index WHERE NOT indisvalid;

-- 2. Liệt kê index không dùng (NHỚ kiểm tra cả trên mọi Read Replica trước khi xoá!)
SELECT s.relname, s.indexrelname,
       pg_size_pretty(pg_relation_size(s.indexrelid)) AS size
FROM pg_stat_user_indexes s
JOIN pg_index i ON i.indexrelid = s.indexrelid
WHERE s.idx_scan = 0 AND NOT i.indisunique AND NOT i.indisprimary
ORDER BY pg_relation_size(s.indexrelid) DESC;
```

Khi đọc một plan phức tạp hàng chục node lấy từ `auto_explain` hoặc `EXPLAIN (ANALYZE, BUFFERS, FORMAT JSON)`, bạn có thể dán vào các công cụ trực quan hoá như **explain.dalibo.com** hoặc **explain.depesz.com** để hệ thống tự tính phép trừ thời gian node con, tự nhân với `loops` và tô đỏ ngay node nóng nhất.

## 8. Checklist khi Review PR & Tối ưu truy vấn

- **Đã kiểm tra plan với dữ liệu sát production chưa?** Tuyệt đối không kết luận hiệu năng từ `EXPLAIN` trên bảng dev chỉ có vài trăm dòng.
- **Đọc plan đã nhân với `loops` và bật `BUFFERS` chưa?** Đánh giá cải thiện dựa trên tổng số page chạm tới (`shared hit + read`) thay vì thời gian chạy lần 2 trên cache nóng.
- **Có bọc `BEGIN; ... ROLLBACK;` khi đo `UPDATE`/`DELETE` chưa?** Bảo vệ dữ liệu tuyệt đối khỏi chạy thật không mong muốn.
- **Không có thay đổi toàn cục nguy hiểm?** Không đặt `work_mem` quá lớn toàn server, không tắt `enable_seqscan` / `enable_nestloop` để "ép" Planner, và mọi `CREATE/DROP INDEX` trên bảng sẵn có đều kèm `CONCURRENTLY`.
- **Đã kiểm tra khả năng mất index ở điều kiện `WHERE` và generic plan chưa?** Không bọc hàm lên cột, khớp kiểu dữ liệu Java/JDBC với cột DB, và viết hằng số cố định cho điều kiện của Partial Index.

## 9. Góc phỏng vấn

:::interview "Khi một truy vấn trên production chạy chậm, quy trình điều tra và đọc `EXPLAIN ANALYZE` của bạn bắt đầu từ đâu?"
Trình bày có hệ thống theo 5 bước thay vì nhảy ngay vào "thêm index":

1. **Xác định đúng câu SQL cần tối ưu:** Dùng `pg_stat_statements` xếp theo `total_exec_time` (cả câu chậm lẻ lẫn câu chạy dày đặc) và soi `max_exec_time` so với `mean_exec_time` để phát hiện lỗi phụ thuộc tham số.
2. **Tái hiện với tham số thật** (lấy từ `auto_explain` hoặc slow log) và chạy `EXPLAIN (ANALYZE, BUFFERS, SETTINGS)` trên dữ liệu có phân bố giống production (nếu là `UPDATE`/`DELETE` bắt buộc bọc `BEGIN; ... ROLLBACK;`).
3. **Đọc cây plan từ dưới lên trên (trong ra ngoài):**
   - Tìm node đầu tiên có **`rows` ước lượng lệch xa `actual rows`** (10×–100×) — đây thường là gốc rễ khiến Planner chọn sai thuật toán JOIN hay Scan.
   - Tìm node tốn thời gian thật cao nhất: **nhân `actual time` với `loops`** và trừ thời gian node con.
   - Soi dấu hiệu bất thường: `Rows Removed by Filter` lớn, `Buffers: shared read` cao, `Sort Method: external merge Disk` hay `Hash Batches > 1` (thiếu `work_mem`), `Heap Fetches` cao.
4. **Sửa trúng nguyên nhân gốc** (`ANALYZE` / `CREATE STATISTICS` / Index ESR / sửa SQL / `SET LOCAL work_mem`) rồi đo lại bằng tổng số page đọc.

**Follow-up hay gặp:**
- *"Trong `EXPLAIN ANALYZE`, node bên trong của Nested Loop hiện `actual time=0.01..0.05 rows=2 loops=40000`. Bạn đọc con số này ra sao?"* → `actual time` và `rows` là trung bình **mỗi vòng lặp**, nên phải nhân với `loops`: tổng thời gian thực của node là `0,05 × 40.000 = 2.000 ms` (2 giây) với tổng `80.000` dòng trả về. Số vòng khổng lồ này thường do node ngoài bị ước lượng thấp hơn thực tế rất nhiều.
- *"Tại sao một câu `ORDER BY created_at DESC LIMIT 20` nhanh với hầu hết khách hàng nhưng chậm 30 giây với một vài khách?"* → Planner cược rằng dòng khớp rải đều nên đi ngược index `created_at` để dừng sớm; với khách mới hoặc lâu không có đơn, nó không bao giờ đủ 20 dòng nên phải lội ngược gần hết bảng. Sửa bằng composite index ESR đặt cột `=` trước cột sắp xếp: `(seller_id, created_at DESC)`.

**Bị trừ điểm:** Chỉ nhìn `cost` mà quên nhân `actual time` với `loops`; kết luận mọi `Seq Scan` đều xấu; chạy `EXPLAIN ANALYZE DELETE` không bọc transaction; hoặc đề xuất đặt `enable_seqscan = off` trên production.
:::

:::interview "PostgreSQL chọn Nested Loop, Hash Join hay Merge Join dựa vào đâu? Vì sao thống kê sai hoặc `work_mem` sai lại phá hỏng kế hoạch JOIN?"
- **Nguyên tắc chọn của Planner:** Dựa trên bài toán chi phí từ thống kê `pg_stats` (`MCV`, `n_distinct`, `histogram_bounds`):
  - **Nested Loop:** Tốt khi tập ngoài **nhỏ** và tập trong có **index** (lặp tra index ít lần).
  - **Hash Join:** Tốt khi **hai tập đều lớn** với điều kiện nối `=`; pha Build dựng bảng băm từ bên nhỏ hơn trong `work_mem`, pha Probe quét bên lớn đúng 1 lượt.
  - **Merge Join:** Tốt khi hai bên **đã được sắp xếp sẵn** theo khoá nối (từ index hoặc bước trước), chỉ cần 2 con trỏ trượt song song một lượt.
- **Tác hại khi thống kê sai:** Nếu `pg_stats` lỗi thời sau bulk load hoặc hai cột lọc tương quan nhau (`country` & `city`) khiến Planner ước lượng tập ngoài chỉ còn `10` dòng thay vì `500.000` dòng, nó sẽ chọn **Nested Loop** chạy 500.000 vòng tra index thay vì Hash Join. Hoặc nếu ước lượng bên Build của Hash Join quá thấp, bảng băm vượt `work_mem` bị chia nhiều **`Batches > 1`** tràn ra đĩa tạm gây tăng mạnh I/O.

**Follow-up hay gặp:**
- *"Thấy `Sort Method: external merge Disk: 180MB` hoặc `Batches: 16`, tăng `work_mem` lên 512 MB toàn server được không?"* → Tuyệt đối không! `work_mem` áp dụng cho **mỗi node sort/hash riêng lẻ**, không phải cho cả server hay mỗi connection. Một câu nhiều node cộng worker song song nhân hàng trăm connection sẽ gây OOM cả máy chủ. Hãy tăng cục bộ trong transaction báo cáo bằng `SET LOCAL work_mem = '256MB'`.
- *"Vì sao cùng một truy vấn chạy tay trong `psql` thì nhanh nhưng chạy trong ứng dụng Java sau vài lần lại chậm?"* → Do server-side `PreparedStatement` sau 5 lần chạy custom plan sẽ cân nhắc chuyển sang **generic plan** không biết giá trị tham số cụ thể; với dữ liệu phân bố lệch hoặc Partial Index, generic plan có thể rất tệ. Xử lý bằng index chịu được sai số (ESR), viết hằng số cho điều kiện partial, hoặc đặt `plan_cache_mode = force_custom_plan` đúng phạm vi.

**Bị trừ điểm:** Khẳng định "Hash Join lúc nào cũng nhanh hơn Nested Loop", đề xuất tắt `enable_nestloop` toàn cục, hoặc nhầm `work_mem` là tổng RAM cho cả kết nối/server.
:::

## Key takeaways

- Đọc `EXPLAIN (ANALYZE, BUFFERS)` từ dưới lên trên; luôn nhân `actual time` và `rows` với `loops`, trừ thời gian node con và đối chiếu tổng số page.
- Hầu hết plan xấu bắt nguồn từ ước lượng `rows` sai: sửa thống kê (`ANALYZE`, `SET STATISTICS`, `CREATE STATISTICS`) trước khi vội đánh thêm index.
- Thiết kế Composite Index theo quy tắc ESR (cột `=` trước, cột `ORDER BY` sau) để dứt điểm bẫy `ORDER BY ... LIMIT` và chịu được sai số ước lượng.
- Không tăng `work_mem` quá lớn toàn server (áp dụng cho từng node); dùng `SET LOCAL work_mem` cho báo cáo bị `external merge Disk` hay `Batches > 1`.
- Luôn bọc `BEGIN; ... ROLLBACK;` khi chạy `EXPLAIN ANALYZE` trên `UPDATE`/`DELETE`, và dùng `EXPLAIN (GENERIC_PLAN)` khi nghi bẫy `PreparedStatement`.
- Đặt `random_page_cost` ~1,1–1,5 trên SSD; bật `pg_stat_statements` và `auto_explain` (`sample_rate`, `log_timing = off`) để bắt plan thật trên production.
