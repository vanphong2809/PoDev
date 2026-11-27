---
id: art-postgres-explain-analyze
slug: postgres-explain-analyze
title: "Đọc EXPLAIN ANALYZE trong PostgreSQL: từ cost model đến sửa truy vấn chậm"
summary: "Query planner và EXPLAIN ANALYZE là gì, planner ước lượng ra sao, cách đọc từng con số trong plan, thiết kế index đúng thứ tự cột, các bẫy kinh điển và case study 38 s xuống 0,07 ms."
topic: database
subtopic: "Query plan"
level: expert
readTimeMin: 43
tags: [postgresql, explain, query-plan, index, statistics, performance]
updatedAt: 2026-11-27
relatedQuestions: [q-database-05, q-database-29]
relatedArticles: [database-query-execution-basics, database-index-advanced]
---

Khi một truy vấn chạy chậm, phản xạ thường gặp là "thêm index". Đôi khi đúng, nhiều khi không: index đã có nhưng database không dùng, hoặc dùng sai. `EXPLAIN ANALYZE` là công cụ cho bạn thấy PostgreSQL **thực sự** đã làm gì với câu truy vấn và mất thời gian ở đâu. Senior cần đọc được nó để sửa đúng gốc rễ thay vì đoán.

## 1. Tổng quan: EXPLAIN ANALYZE là gì và tại sao cần

Mục này giải thích bối cảnh: vì sao cùng một câu SQL lúc nhanh lúc chậm, query planner là gì, và EXPLAIN ANALYZE giúp gì.

### 1.1 Vấn đề cần giải quyết

**ShopNow** là sàn thương mại điện tử cho phép nhiều người bán (seller) mở gian hàng. Mỗi seller có trang quản trị, trong đó có mục "Đơn hàng thanh toán lỗi gần đây": hiện 20 đơn mới nhất có trạng thái lỗi của seller đó. Bảng đơn hàng có **40 triệu dòng**, chung cho mọi seller.

Một ngày, đội hỗ trợ báo: trang này **timeout** với vài seller mới, trong khi với các seller lớn thì mở tức thì. Câu SQL rất đơn giản, đã có index trên cột ngày tạo và cột seller. Đọc code không thấy gì sai. Đo ở phía ứng dụng chỉ biết "truy vấn mất 38 giây", không biết **vì sao**.

Vấn đề cốt lõi: SQL là ngôn ngữ **khai báo**. Bạn nói **muốn gì** ("20 đơn lỗi mới nhất của seller 42"), còn **cách lấy** (đọc bảng nào trước, dùng index nào, nối bảng thế nào) do PostgreSQL tự quyết. Khi nó quyết sai, bạn cần một cách để nhìn thấy quyết định đó.

### 1.2 Query planner và EXPLAIN ANALYZE là gì

**Query planner** (bộ lập kế hoạch truy vấn) là phần của PostgreSQL nhận câu SQL và chọn ra **cách thực hiện rẻ nhất** trong nhiều cách có thể. Kết quả là một **plan** (kế hoạch thực thi): một cây các bước như "quét index này", "lọc theo điều kiện kia", "sắp xếp", "lấy 20 dòng đầu".

- **EXPLAIN** in ra plan mà planner **định** dùng, kèm các con số **ước lượng**. Câu truy vấn không chạy.
- **EXPLAIN ANALYZE** **chạy thật** câu truy vấn theo plan đó và ghi lại số liệu **thực tế** ở từng bước: mất bao lâu, trả về bao nhiêu dòng, đọc bao nhiêu dữ liệu.

Hình dung **ứng dụng chỉ đường**:

- Planner giống ứng dụng chọn tuyến đường dựa trên **dữ liệu giao thông ước lượng**.
- EXPLAIN là xem tuyến đường được đề xuất trước khi đi.
- EXPLAIN ANALYZE là **đi thật** và ghi lại thời gian thực tế trên từng đoạn đường.

Nếu dữ liệu giao thông đã cũ (con đường vừa bị cấm), ứng dụng chọn tuyến tệ. Tương tự, planner dựa vào **thống kê** về dữ liệu; thống kê sai hoặc thiếu thì plan sai. Đây là nguyên nhân của phần lớn truy vấn chậm.

Vị trí của planner trong quá trình xử lý một câu truy vấn:

```text
  Câu SQL
     |
  Parser: kiểm tra cú pháp, hiểu câu lệnh
     |
  Planner: liệt kê các cách thực hiện, ước lượng chi phí  <-- dùng thống kê
     |        chọn cách rẻ nhất = plan                        (pg_stats)
     |
  Executor: chạy plan, đọc dữ liệu từ bảng và index
     |
  Kết quả
```

EXPLAIN cho bạn xem đầu ra của Planner; EXPLAIN ANALYZE cho bạn xem thêm Executor đã thực sự làm gì.

### 1.3 Dùng để làm gì

- **Tìm nguyên nhân truy vấn chậm**: bước nào tốn thời gian, đọc bao nhiêu dữ liệu.
- **Kiểm tra index có được dùng không**: sau khi tạo index, xác nhận planner thực sự chọn nó.
- **Phát hiện ước lượng sai**: so số dòng planner đoán với số dòng thực tế.
- **So sánh trước và sau khi tối ưu**: viết lại truy vấn, đổi index, đổi cấu hình, rồi đo lại.
- **Giải thích vì sao truy vấn chậm trên production nhưng nhanh trên môi trường dev**.

### 1.4 Vì sao dùng EXPLAIN ANALYZE (và khi nào cần thận trọng)

EXPLAIN ANALYZE không phải công cụ duy nhất; nó bổ sung cho các công cụ khác:

| Công cụ | Cho biết | Không cho biết | Dùng khi |
|---|---|---|---|
| Log thời gian ở ứng dụng / APM | Truy vấn nào chậm, chậm bao nhiêu | Vì sao chậm | Phát hiện vấn đề |
| `pg_stat_statements` | Truy vấn nào tốn nhiều thời gian nhất **tổng cộng** | Plan cụ thể | Chọn truy vấn đáng sửa |
| EXPLAIN (không ANALYZE) | Plan dự kiến | Thời gian thực, ước lượng có đúng không | Truy vấn quá lâu hoặc nguy hiểm để chạy thật |
| **EXPLAIN ANALYZE** | Plan thực tế, thời gian và số dòng từng bước | Truy vấn nào cần xem (phải chọn trước) | Chẩn đoán nguyên nhân |
| Đoán và thêm index | Không cho biết gì | Mọi thứ | Không nên |

**Khi nào cần thận trọng:**

- Với `UPDATE`, `DELETE`, `INSERT`: EXPLAIN ANALYZE **thay đổi dữ liệu thật** (mục 5.8).
- Truy vấn chạy hàng giờ: chạy EXPLAIN không ANALYZE trước, hoặc thử trên bản sao dữ liệu.
- Trên production đang quá tải: chính lần chạy để đo cũng tốn tài nguyên.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Một câu SQL được thực thi thế nào](database-query-execution-basics) và [Index nâng cao](database-index-advanced).

- **Mục 2**: thuật ngữ cần biết và cách hình dung một plan.
- **Mục 3**: planner tính chi phí và ước lượng số dòng thế nào, các loại bước trong plan, cách index B-tree hoạt động.
- **Mục 4**: chạy và đọc EXPLAIN ANALYZE, quy trình chẩn đoán, thiết kế index, và giải quyết ca của ShopNow từ 38 giây xuống 0,07 ms.
- **Mục 5**: các bẫy kinh điển làm index "có mà như không".
- **Mục 6–8**: đánh đổi khi thêm index, công cụ production, cách trả lời phỏng vấn.

Đọc xong, bạn đọc được một plan, chỉ ra bước gây chậm, giải thích vì sao planner chọn sai, và đưa ra cách sửa đúng gốc rễ.

## 2. Khái niệm nền và thuật ngữ

Plan dùng nhiều thuật ngữ viết tắt. Bảng dưới đây định nghĩa trước những gì sẽ gặp trong mục 3 và 4.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Plan** | Cây các bước thực thi do planner chọn | Limit → Index Scan |
| **Node** | Một bước trong plan | `Seq Scan on orders` |
| **Cost** | Chi phí ước lượng, đơn vị tuỳ ý, chỉ để so sánh các plan | `cost=0.56..48210.32` |
| **Cardinality / rows** | Số dòng một node trả về (ước lượng hoặc thực tế) | Ước lượng 800, thực tế 9 |
| **Selectivity** | Tỉ lệ dòng thoả một điều kiện | `status = 'FAILED'` khớp 1% |
| **Statistics** | Thống kê về phân bố dữ liệu, do lệnh `ANALYZE` thu thập | Lưu trong `pg_stats` |
| **Seq Scan** | Đọc toàn bộ bảng từ đầu tới cuối | Đọc cả 40 triệu dòng |
| **Index Scan** | Dùng index tìm dòng, rồi đọc dòng từ bảng | Tìm đơn theo id |
| **Page / block / buffer** | Đơn vị lưu trữ 8 KB; buffer là page đã nằm trong bộ nhớ | `Buffers: shared hit=13` |
| **B-tree** | Loại index mặc định, dữ liệu được sắp xếp theo khoá | Index trên `created_at` |
| **Composite index** | Index trên nhiều cột | `(seller_id, status, created_at)` |
| **work_mem** | Bộ nhớ tối đa cho mỗi bước sắp xếp hoặc băm | Mặc định 4 MB |

**Mô hình tư duy: plan là một cây, dữ liệu chảy từ dưới lên.** Các node lá đọc dữ liệu từ bảng hoặc index. Mỗi node cha nhận dòng từ node con, xử lý (lọc, nối, sắp xếp, giới hạn) rồi chuyển lên trên. Node gốc trả kết quả cho client.

```text
            Limit (lấy 20 dòng)            <- node gốc
               |
            Sort (sắp theo created_at)
               |
            Hash Join (nối orders với customers)
             /                 \
   Seq Scan customers     Index Scan orders     <- node lá: đọc dữ liệu
```

Vì dữ liệu chảy từ dưới lên, khi đọc plan bạn cũng nên **đọc từ dưới lên, từ trong ra ngoài**.

## 3. Cơ chế hoạt động

Để đọc plan có ý nghĩa, cần biết planner nghĩ gì khi chọn plan: nó tính chi phí bằng công thức nào và đoán số dòng dựa trên đâu.

### 3.1 Cost model: planner tính chi phí thế nào

Planner gán chi phí cho mỗi thao tác cơ bản bằng các tham số cấu hình:

| Tham số | Mặc định | Ý nghĩa |
|---|---|---|
| `seq_page_cost` | 1,0 | Đọc một page theo thứ tự |
| `random_page_cost` | 4,0 | Đọc một page ở vị trí ngẫu nhiên |
| `cpu_tuple_cost` | 0,01 | Xử lý một dòng |
| `cpu_index_tuple_cost` | 0,005 | Xử lý một mục trong index |
| `cpu_operator_cost` | 0,0025 | Đánh giá một phép so sánh hoặc hàm |
| `effective_cache_size` | 4 GB | Ước lượng bộ nhớ cache dành cho truy vấn; chỉ ảnh hưởng ước lượng |

Ví dụ: chi phí đọc toàn bộ một bảng 1.000.000 dòng nằm trên 10.000 page, có một điều kiện lọc:

```text
cost = 10.000 page × 1,0          (đọc page)
     + 1.000.000 dòng × 0,01      (xử lý dòng)
     + 1.000.000 dòng × 0,0025    (đánh giá điều kiện)
     = 10.000 + 10.000 + 2.500 = 22.500
```

Index Scan bị tính `random_page_cost = 4`: mỗi lần nhảy từ index sang bảng được coi đắt gấp 4 lần đọc tuần tự. Con số này được chọn cho ổ đĩa quay. Trên SSD/NVMe, hoặc khi dữ liệu nằm gần hết trong RAM, nên đặt khoảng **1,1**; nếu không, planner sẽ tránh dùng index một cách vô lý.

Planner tính chi phí cho nhiều plan ứng viên và chọn plan có **tổng chi phí thấp nhất**. Chi phí lại phụ thuộc trực tiếp vào **số dòng ước lượng**, nên ước lượng sai thì so sánh sai.

Không gian plan ứng viên cũng có giới hạn. Với câu JOIN nhiều bảng, planner thử các thứ tự nối bằng quy hoạch động, nhưng chỉ xét tự do trong nhóm tối đa `join_collapse_limit` bảng (mặc định 8); vượt ngưỡng thì thứ tự viết trong câu SQL được giữ một phần. Từ `geqo_threshold` bảng (mặc định 12) trở lên, planner chuyển sang thuật toán di truyền (GEQO): kết quả không còn chắc là tối ưu và có thể khác nhau giữa các lần lập plan. Truy vấn sinh tự động nối 15 bảng có plan "lúc nhanh lúc chậm" thường rơi vào trường hợp này.

Hai nhóm tham số chi phí nữa xuất hiện trong plan thực tế:

| Tham số | Mặc định | Ảnh hưởng |
|---|---|---|
| `parallel_setup_cost` | 1.000 | Chi phí khởi động worker song song |
| `parallel_tuple_cost` | 0,1 | Chi phí chuyển một dòng từ worker về tiến trình chính |
| `min_parallel_table_scan_size` | 8 MB | Bảng nhỏ hơn không được quét song song |
| `jit_above_cost` | 100.000 | Plan có tổng chi phí trên ngưỡng thì biên dịch biểu thức sang mã máy (JIT) |

JIT giúp truy vấn phân tích lớn nhưng thêm thời gian biên dịch (vài chục tới vài trăm mili giây) vào truy vấn **giao dịch** có chi phí ước lượng cao do ước lượng sai. Thấy mục `JIT:` cuối plan với `Timing: ... Total` chiếm phần lớn `Execution Time` là dấu hiệu nên nâng ngưỡng hoặc tắt JIT (`jit = off`) cho workload giao dịch.

### 3.2 Ước lượng số dòng từ thống kê

Lệnh `ANALYZE` (chạy tay hoặc tự động bởi autovacuum) lấy mẫu bảng (300 × `default_statistics_target`, tức 30.000 dòng với mặc định 100) và lưu thống kê cho từng cột, xem được qua view `pg_stats`:

| Thông tin | Dùng để ước lượng |
|---|---|
| `most_common_vals` / `most_common_freqs` (MCV) | Điều kiện bằng với các giá trị phổ biến: `status = 'PAID'` |
| `n_distinct` | Điều kiện bằng với giá trị **không** nằm trong MCV: phần còn lại chia đều |
| `histogram_bounds` | Điều kiện khoảng: `created_at > '2026-11-01'` |
| `correlation` | Thứ tự vật lý trên đĩa có khớp thứ tự giá trị không (ảnh hưởng chi phí Index Scan) |

Ba hệ quả quan trọng:

1. **Giá trị hiếm bị đoán theo trung bình.** Seller mới của ShopNow không có trong danh sách MCV, nên planner đoán số đơn của họ bằng "số đơn trung bình mỗi seller", có thể sai hàng trăm lần.
2. **Nhiều điều kiện được coi là độc lập.** Planner **nhân** tỉ lệ các điều kiện với nhau. Nếu các cột liên quan (thành phố quyết định quốc gia), ước lượng sẽ quá thấp.
3. **Thống kê cập nhật chậm với bảng lớn.** Autovacuum chạy ANALYZE khi số dòng thay đổi vượt 50 + 10% số dòng của bảng. Bảng 500 triệu dòng phải thay đổi 50 triệu dòng mới được cập nhật thống kê.

Khi không có thống kê để dựa vào, planner dùng **tỉ lệ mặc định** cố định. Đây là nguồn gốc của nhiều con số ước lượng "kỳ lạ" trong plan:

| Điều kiện planner không ước lượng được | Tỉ lệ giả định |
|---|---|
| So sánh bằng trên biểu thức không có thống kê (`lower(email) = $1`, không có expression index) | 0,5% số dòng |
| So sánh khoảng một phía trên biểu thức (`price * qty > $1`) | 33% số dòng |
| `LIKE` / khớp mẫu không phân tích được | 0,5% số dòng |

Với bảng 40 triệu dòng, "0,5%" là 200.000 dòng: truy vấn thật trả 1 dòng nhưng planner tưởng 200.000 và chọn Hash Join hoặc Seq Scan. Cách sửa là cho planner thống kê trên đúng biểu thức (expression index, hoặc từ PostgreSQL 14 `CREATE STATISTICS ... ON (lower(email)) FROM customers`).

**Thống kê mở rộng** (`CREATE STATISTICS`, PostgreSQL 10+) sửa hệ quả thứ hai ở trên bằng cách thu thập thống kê **trên tổ hợp cột**:

- `dependencies`: mức độ một cột quyết định cột khác (`city` quyết định `country`). Planner bớt nhân tỉ lệ khi các điều kiện phụ thuộc nhau.
- `ndistinct`: số tổ hợp giá trị khác nhau, dùng cho `GROUP BY city, country`, giúp ước lượng số nhóm.
- `mcv` (PostgreSQL 12+): danh sách tổ hợp giá trị phổ biến kèm tần suất, chính xác nhất cho điều kiện bằng trên nhiều cột.

Ước lượng cho **JOIN** dựa trên `n_distinct` của cột nối ở hai bên: với `orders.customer_id = customers.id`, planner giả định mỗi giá trị `customer_id` khớp đều với các dòng bên kia. Phân bố lệch (một khách doanh nghiệp có 2 triệu đơn) làm ước lượng JOIN sai dù thống kê từng bảng đúng, và sai số **nhân lên** qua mỗi tầng JOIN. Đó là lý do plan nối nhiều bảng hay có ước lượng lệch ở các node trên cùng dù các node lá chính xác.

### 3.3 Executor chạy plan thế nào

Executor chạy plan theo kiểu **kéo**: node gốc xin một dòng từ node con, node con xin tiếp từ node con của nó, cứ thế tới node lá. Hệ quả quan trọng: node `Limit` có thể **dừng sớm**. Khi đã đủ 20 dòng, nó ngừng xin, các node bên dưới dừng theo.

Đó là lý do mỗi node có hai con số chi phí: **startup cost** (chi phí trước khi trả được dòng đầu tiên) và **total cost** (chi phí để trả hết mọi dòng). Với truy vấn có `LIMIT`, planner ưu tiên plan có startup cost thấp và trả dòng theo đúng thứ tự cần, vì nó tin sẽ dừng sớm. Niềm tin này là nguồn gốc của bẫy ở mục 5.1.

Sơ đồ dưới đây chạy plan `Limit → Index Scan` của truy vấn "20 đơn mới nhất của khách 42" để thấy mô hình kéo và việc dừng sớm.

```flow
title: Executor kéo từng dòng: Limit dừng sớm Index Scan
actors: Client, Limit (20), Index Scan, Heap
Client -> Limit (20): cho tôi kết quả | Node gốc của plan nhận yêu cầu và bắt đầu kéo dòng từ node con.
Limit (20) -> Index Scan: dòng tiếp theo? | Limit không biết dữ liệu ở đâu; nó chỉ hỏi node con từng dòng một.
Index Scan -> Heap: đọc dòng theo TID mới nhất | Index trên (customer_id, created_at DESC) trả dòng đúng thứ tự cần.
Heap --> Index Scan: đơn #1
Index Scan --> Limit (20): đơn #1 | Lặp lại cho tới đơn #20.
Limit (20) --> Client: 20 dòng, dừng | Đủ 20 dòng: Limit ngừng kéo, Index Scan dừng theo dù khách có 5.000 đơn.
note: Chi phí thật gần với startup cost, không phải total cost: đó là lý do planner thích plan trả dòng đúng thứ tự khi có LIMIT
```

### 3.4 Các loại node thường gặp

**Node đọc dữ liệu:**

| Node | Khi nào được chọn | Dấu hiệu cần chú ý |
|---|---|---|
| `Seq Scan` | Lấy phần lớn bảng, bảng nhỏ, hoặc không có index phù hợp | `Rows Removed by Filter` rất lớn trên bảng lớn |
| `Index Scan` | Lấy ít dòng, hoặc cần thứ tự của index cho `ORDER BY` | Mỗi dòng là một lần đọc ngẫu nhiên vào bảng |
| `Index Only Scan` | Mọi cột cần lấy đều có trong index | `Heap Fetches` cao: cần VACUUM |
| `Bitmap Heap Scan` | Số dòng vừa phải, hoặc kết hợp nhiều index | `lossy` trong `Heap Blocks`: thiếu `work_mem` |

**Node nối bảng:**

| Node | Phù hợp khi | Dấu hiệu cần chú ý |
|---|---|---|
| `Nested Loop` | Bảng ngoài ít dòng, bảng trong có index | `loops` rất lớn ở node bên trong |
| `Hash Join` | Hai bảng lớn, điều kiện bằng | `Batches` > 1: bảng băm tràn ra đĩa |
| `Merge Join` | Hai bên đã được sắp xếp | Node `Sort` nặng bên dưới |

Hash Join và Nested Loop khác nhau ở cách đọc bảng bên trong. Sơ đồ dưới đây cho thấy Hash Join làm việc theo hai pha: dựng bảng băm từ bảng nhỏ, rồi đọc bảng lớn một lượt và tra.

```flow
title: Hash Join nối orders với customers: pha build rồi pha probe
actors: Hash Join, Seq Scan customers, Hash table (work_mem), Seq Scan orders
Hash Join -> Seq Scan customers: đọc bảng nhỏ hơn | Pha build: planner chọn bảng ước lượng ít dòng hơn làm bên băm.
Seq Scan customers --> Hash table (work_mem): đưa từng khách vào bảng băm theo id | Bảng băm nằm trong work_mem; vượt quá thì chia batch và tràn ra disk.
Hash Join -> Seq Scan orders: đọc bảng lớn một lượt | Pha probe: mỗi đơn hàng chỉ đọc một lần.
Seq Scan orders -> Hash table (work_mem): tra customer_id của từng đơn | Tra bảng băm trong RAM, không cần index trên customers.
Hash table (work_mem) --> Hash Join: cặp (đơn, khách) khớp | Kết quả trả lên trên theo mô hình kéo.
note: Nested Loop thì ngược lại: với mỗi dòng bên ngoài, tra index bảng bên trong một lần; rẻ khi bên ngoài ít dòng, rất đắt khi bên ngoài hàng trăm nghìn dòng
```

**Node xử lý khác:** `Sort` (sắp xếp; tràn ra đĩa nếu vượt `work_mem`), `Hash`, `Aggregate` (GROUP BY, COUNT), `Limit`, `Memoize` (PostgreSQL 14+, cache kết quả tra cứu lặp lại trong Nested Loop).

### 3.5 Index B-tree và thứ tự cột

Index B-tree lưu các khoá **đã sắp xếp**, cho phép tìm một giá trị hoặc một khoảng mà không đọc toàn bộ. Với **composite index** `(a, b, c)`, dữ liệu được sắp theo `a`; trong cùng `a` sắp theo `b`; trong cùng `a, b` sắp theo `c`. Giống danh bạ sắp theo họ, rồi tên đệm, rồi tên.

Hai hệ quả:

- **Leftmost prefix**: index `(a, b, c)` phục vụ tốt điều kiện trên `a`, trên `a, b`, hoặc trên `a, b, c`. Chỉ có điều kiện trên `b` thì giống tìm theo tên đệm trong danh bạ sắp theo họ: phải lật cả cuốn. PostgreSQL 18 bổ sung **skip scan** giúp trường hợp này khi cột `a` có ít giá trị, nhưng đừng thiết kế dựa vào nó.
- **Quy tắc thứ tự cột (ESR)**: đặt cột so sánh **bằng** (Equality) trước, cột **sắp xếp** (Sort) tiếp theo, cột so sánh **khoảng** (Range) sau cùng. Khi đó index vừa thu hẹp đúng phạm vi, vừa trả dòng đúng thứ tự `ORDER BY`, và `LIMIT` dừng được ngay.

### 3.6 Plan song song: Gather và worker

Với bảng lớn, PostgreSQL có thể chia việc quét cho nhiều tiến trình **worker**. Plan song song có cấu trúc riêng và cách đọc số liệu riêng:

1. Node **`Gather`** (hoặc `Gather Merge` khi cần giữ thứ tự) khởi động tối đa `Workers Planned` worker, giới hạn bởi `max_parallel_workers_per_gather` (mặc định 2) và tổng số worker còn rảnh trong `max_parallel_workers` (mặc định 8). Không đủ worker rảnh thì `Workers Launched` nhỏ hơn `Workers Planned`, và truy vấn chậm hơn dự kiến mà không báo lỗi.
2. Bên dưới, **`Parallel Seq Scan`** chia các page của bảng cho tiến trình chính và các worker: mỗi tiến trình lấy lần lượt các khối page chưa ai đọc, nên không đọc trùng.
3. Tổng hợp chạy hai tầng: **`Partial Aggregate`** trong từng tiến trình, rồi **`Finalize Aggregate`** phía trên `Gather` gộp các kết quả từng phần.
4. **Hash Join song song** (`Parallel Hash`) cho các tiến trình cùng dựng **một** bảng băm dùng chung, thay vì mỗi worker dựng một bản.

Cách đọc số liệu: node bên dưới `Gather` có `loops` bằng số tiến trình tham gia (worker cộng tiến trình chính), và `rows` là **trung bình mỗi tiến trình**. `rows=1250000 loops=3` nghĩa là tổng cộng khoảng 3,75 triệu dòng. Với `VERBOSE`, plan liệt kê số liệu riêng của từng worker; một worker xử lý nhiều hơn hẳn các worker khác cho biết việc chia không đều.

Song song không giúp truy vấn giao dịch ngắn (chi phí khởi động worker lớn hơn lợi ích) và không được dùng trong một số trường hợp: truy vấn ghi dữ liệu (trừ `CREATE TABLE AS` và một số trường hợp đặc biệt), hàm được đánh dấu `PARALLEL UNSAFE`, hoặc khi con trỏ (cursor) đọc dần kết quả. Truy vấn chạy qua JDBC với `fetchSize` (cursor) vì vậy có thể nhận plan khác truy vấn chạy trong `psql`.

## 4. Sử dụng trong thực tế

Phần này chuyển cơ chế thành thao tác cụ thể: chạy EXPLAIN ANALYZE, đọc từng con số, áp dụng quy trình chẩn đoán, và giải quyết ca của ShopNow.

### 4.1 Chạy EXPLAIN với các tuỳ chọn hữu ích

Câu lệnh dưới đây là dạng nên dùng mặc định khi chẩn đoán. Từ PostgreSQL 18, `BUFFERS` được bật tự động cùng `ANALYZE`:

```sql
EXPLAIN (ANALYZE, BUFFERS, SETTINGS)
SELECT id, total_amount, created_at
FROM   orders
WHERE  seller_id = 42 AND status = 'FAILED'
ORDER  BY created_at DESC
LIMIT  20;
```

| Tuỳ chọn | Cho bạn thấy |
|---|---|
| `ANALYZE` | Chạy thật, thêm thời gian, số dòng, số lần lặp thực tế |
| `BUFFERS` | Số page đọc từ bộ nhớ (`hit`) và từ đĩa (`read`) |
| `SETTINGS` | Các tham số planner đang khác mặc định |
| `VERBOSE` | Danh sách cột output, thông tin worker song song |
| `FORMAT JSON` | Đầu ra để dán vào công cụ trực quan (mục 7) |

Bật thêm `track_io_timing = on` để plan hiện dòng `I/O Timings`, cho biết bao nhiêu thời gian là chờ đĩa.

### 4.2 Đọc một node

Một node trong plan trông như sau. Bảng bên dưới giải thích từng phần:

```text
Index Scan using orders_customer_id_idx on orders o
  (cost=0.43..18.30 rows=1 width=32)
  (actual time=0.005..0.006 rows=1 loops=11870)
```

| Phần | Ý nghĩa |
|---|---|
| `cost=0.43..18.30` | Startup cost .. total cost (ước lượng) |
| `rows=1` (ngoặc đầu) | Planner **ước lượng** mỗi lần chạy trả 1 dòng |
| `width=32` | Kích thước trung bình mỗi dòng, tính bằng byte |
| `actual time=0.005..0.006` | Thời gian thực (ms) tới dòng đầu .. tới dòng cuối, **trung bình mỗi lần lặp** |
| `rows=1` (ngoặc sau) | Số dòng thực, **trung bình mỗi lần lặp** |
| `loops=11870` | Node được chạy 11.870 lần |

Ba quy tắc đọc:

- **Nhân với loops**: thời gian thực của node này là 0,006 × 11.870 ≈ 71 ms, không phải 0,006 ms.
- **Thời gian bao gồm node con**: thời gian của node cha đã tính cả các node con. Muốn biết node tự tốn bao nhiêu, lấy thời gian của nó trừ đi thời gian các con.
- **So rows ước lượng với rows thực**: lệch 10 lần trở lên là tín hiệu; lệch 100 lần gần như chắc chắn là nguyên nhân.

### 4.3 Đọc cả plan: ước lượng sai dẫn tới chọn sai cách nối

Báo cáo "đơn hàng của khách VIP tại Việt Nam" của ShopNow chạy chậm hơn dự kiến. Plan dưới đây cho thấy cách lần ra nguyên nhân. Đọc từ dưới lên:

```text
Nested Loop  (cost=0.85..2510.40 rows=120 width=48)
             (actual time=0.045..85.310 rows=11870 loops=1)
  Buffers: shared hit=47622
  ->  Index Scan using customers_country_idx on customers c
        (cost=0.42..310.22 rows=120 width=16)
        (actual time=0.020..2.110 rows=11870 loops=1)
        Index Cond: (country = 'VN'::text)
        Filter: (tier = 'GOLD'::text)
        Rows Removed by Filter: 31002
  ->  Index Scan using orders_customer_id_idx on orders o
        (cost=0.43..18.30 rows=1 width=32)
        (actual time=0.005..0.006 rows=1 loops=11870)
        Index Cond: (customer_id = c.id)
Planning Time: 0.302 ms
Execution Time: 86.004 ms
```

1. Node quét `customers` ước lượng **120** dòng, thực tế **11.870**, lệch khoảng 100 lần. Index trả 42.872 khách ở VN, bộ lọc loại 31.002 khách không phải GOLD.
2. Với 120 dòng bên ngoài, Nested Loop (tra index `orders` 120 lần) là hợp lý. Với 11.870 dòng, Hash Join đọc một lượt có thể rẻ hơn.
3. Nguyên nhân: ShopNow vừa import hàng chục nghìn khách VN nhưng chưa chạy ANALYZE; thống kê vẫn nghĩ VN chỉ có khoảng 4.000 khách. Cách sửa đầu tiên là `ANALYZE customers;`, không phải thêm index.

### 4.4 Quy trình chẩn đoán năm bước

Đọc plan là bước thứ ba, không phải bước đầu tiên:

1. **Chọn đúng truy vấn**: dùng `pg_stat_statements`, sắp theo **tổng thời gian**. Truy vấn 5 ms chạy 2 triệu lần mỗi giờ đắt hơn truy vấn 3 giây chạy 10 lần.
2. **Tái hiện với tham số thật**: lấy giá trị gây chậm (seller mới, khách đặc biệt) từ log hoặc `auto_explain`. Cùng câu SQL có thể có plan khác nhau tuỳ tham số.
3. **Chạy `EXPLAIN (ANALYZE, BUFFERS)`** trên dữ liệu và thống kê giống production.
4. **Tìm node đầu tiên (từ dưới lên) có rows ước lượng lệch xa thực tế**, và xác định vì sao lệch.
5. **Sửa gốc rễ** (thống kê, index, cách viết truy vấn), rồi đo lại.

Câu truy vấn dưới đây dùng cho bước 1. Để ý cột `max_ms`: nếu nó lệch rất xa `mean_ms`, plan chỉ tệ với **một số giá trị tham số**:

```sql
SELECT queryid, calls,
       round(total_exec_time)            AS total_ms,
       round(mean_exec_time::numeric, 1) AS mean_ms,
       round(max_exec_time)              AS max_ms,
       shared_blks_read,
       left(query, 70)                   AS query
FROM   pg_stat_statements
ORDER  BY total_exec_time DESC
LIMIT  10;
```

### 4.5 Thiết kế index cho truy vấn

Ngoài composite index theo quy tắc ESR (mục 3.5), PostgreSQL có các loại index chuyên dụng. Mỗi dòng dưới đây giải quyết một tình huống cụ thể của ShopNow:

```sql
-- Composite index theo ESR: bằng, bằng, rồi cột sắp xếp
CREATE INDEX ON orders (seller_id, status, created_at DESC);

-- Covering index (PG 11+): thêm cột vào index để không phải đọc bảng (Index Only Scan)
CREATE INDEX ON orders (seller_id, created_at DESC) INCLUDE (total_amount);

-- Partial index: chỉ index đơn lỗi (khoảng 1% bảng), nhỏ và nhanh
CREATE INDEX ON orders (seller_id, created_at DESC) WHERE status = 'FAILED';

-- Expression index: tìm khách theo email không phân biệt hoa thường
CREATE INDEX ON customers (lower(email));

-- Tìm sản phẩm theo tên chứa chuỗi (LIKE '%áo%'): B-tree không dùng được, cần trigram
CREATE EXTENSION IF NOT EXISTS pg_trgm;
CREATE INDEX ON products USING gin (name gin_trgm_ops);
```

Với expression index, truy vấn phải dùng **đúng biểu thức** đó (`WHERE lower(email) = lower($1)`). Với partial index, điều kiện của truy vấn phải khớp điều kiện index tại thời điểm lập plan (mục 5.4 giải thích trường hợp không khớp).

### 4.6 Case study: trang "Đơn hàng thanh toán lỗi" từ 38 giây xuống 0,07 ms

*Số liệu dưới đây là ví dụ minh hoạ, được dựng nhất quán để luyện đọc plan.*

Quay lại vấn đề ở mục 1.1. Bảng `orders` có 40 triệu dòng, các index sẵn có: `orders_created_at_idx (created_at)` và `orders_seller_id_idx (seller_id)`.

**Bước 1.** Trong `pg_stat_statements`, truy vấn của trang này có `mean_ms` vài mili giây nhưng `max_ms` hơn 38.000. Plan chỉ tệ với một số seller.

**Bước 2.** Chạy EXPLAIN ANALYZE với seller 42, một seller mới:

```text
Limit  (cost=0.56..48210.32 rows=20 width=32)
       (actual time=6.412..38214.551 rows=9 loops=1)
  Buffers: shared hit=38912450 read=2875402
  ->  Index Scan Backward using orders_created_at_idx on orders
        (cost=0.56..1928390.77 rows=800 width=32)
        (actual time=6.410..38214.540 rows=9 loops=1)
        Filter: ((seller_id = 42) AND (status = 'FAILED'::text))
        Rows Removed by Filter: 39999991
        Buffers: shared hit=38912450 read=2875402
Planning Time: 0.214 ms
Execution Time: 38214.602 ms
```

**Bước 3. Đọc plan:**

- Planner chọn đi **ngược** trên index `created_at` (để có sẵn thứ tự mới nhất trước), rồi lọc từng dòng theo seller và trạng thái.
- Planner ước lượng **800** dòng khớp, thực tế chỉ có **9**. Seller 42 mới, không có trong MCV, nên bị đoán theo trung bình; điều kiện `status` được nhân độc lập.
- Chi phí của `Limit` = 0,56 + (1.928.390,77 − 0,56) × 20 / 800 ≈ 48.210. Planner tin rằng chỉ cần đi **1/40** quãng index là gặp đủ 20 dòng, rẻ hơn phương án dùng index seller rồi sắp xếp.
- Thực tế chỉ có 9 dòng, `LIMIT 20` không bao giờ đủ, nên plan quét **toàn bộ 40 triệu mục** và loại 39.999.991 dòng. Gần 2,9 triệu page (khoảng 22 GB) phải đọc từ ngoài bộ nhớ đệm.
- Với seller lớn (hàng triệu đơn, đơn lỗi rải đều theo thời gian), giả định của planner đúng và truy vấn nhanh. Đó là lý do `mean_ms` thấp.

**Bước 4. Sửa gốc rễ** bằng index theo quy tắc ESR. `CONCURRENTLY` cho phép tạo index mà không khoá ghi vào bảng:

```sql
CREATE INDEX CONCURRENTLY orders_seller_status_created_idx
    ON orders (seller_id, status, created_at DESC);
ANALYZE orders;
```

**Bước 5. Plan sau khi sửa:**

```text
Limit  (cost=0.56..36.12 rows=20 width=32)
       (actual time=0.031..0.058 rows=9 loops=1)
  Buffers: shared hit=13
  ->  Index Scan using orders_seller_status_created_idx on orders
        (cost=0.56..1423.07 rows=800 width=32)
        (actual time=0.030..0.055 rows=9 loops=1)
        Index Cond: ((seller_id = 42) AND (status = 'FAILED'::text))
        Buffers: shared hit=13
Planning Time: 0.190 ms
Execution Time: 0.074 ms
```

Điều kiện chuyển từ `Filter` (lọc sau khi đọc) sang `Index Cond` (index tìm thẳng tới đúng dòng). 13 page thay vì hơn 41 triệu lần đọc page. Ước lượng **vẫn sai** (800 so với 9) nhưng không còn quan trọng: index trả đúng các dòng cần, đã sắp xếp sẵn, và dừng ngay khi hết. Bài học: plan tốt không cần ước lượng hoàn hảo; nó cần một đường truy cập **chịu được** sai số ước lượng.

**Bước 6. Cân nhắc thêm.** Nếu trang chỉ phục vụ đơn `FAILED`, partial index ở mục 4.5 nhỏ hơn khoảng 100 lần. Sau đó, index `orders_seller_id_idx` có thể đã thừa vì index mới bắt đầu bằng cùng cột; xác nhận nó không được dùng trên mọi replica trước khi xoá (mục 6).

### 4.7 Xem plan của truy vấn có tham số

Ứng dụng Java gửi truy vấn có tham số (`WHERE seller_id = $1`). Plan chạy thật có thể là **generic plan** (không phụ thuộc giá trị tham số) chứ không phải plan bạn thấy khi dán giá trị cụ thể vào `psql`. Hai cách tái hiện đúng:

```sql
-- Cách 1 (PostgreSQL 16+): xem generic plan mà không cần giá trị
EXPLAIN (GENERIC_PLAN)
SELECT id, total_amount FROM orders
WHERE seller_id = $1 AND status = $2
ORDER BY created_at DESC LIMIT 20;

-- Cách 2: mô phỏng đúng như driver, chạy đủ số lần để server chuyển sang generic plan
PREPARE failed_orders(bigint, text) AS
  SELECT id, total_amount FROM orders
  WHERE seller_id = $1 AND status = $2
  ORDER BY created_at DESC LIMIT 20;

EXPLAIN (ANALYZE, BUFFERS) EXECUTE failed_orders(42, 'FAILED');   -- chạy lặp 6 lần
```

Từ lần thứ sáu, nếu plan đổi và trong plan xuất hiện `$1`, `$2` thay vì giá trị cụ thể, server đã chọn generic plan. So sánh thời gian với năm lần đầu: generic plan chậm hơn hẳn với seller 42 là nguyên nhân của hiện tượng "lúc nhanh lúc chậm". Cách xử lý, theo thứ tự ưu tiên:

1. Sửa index để **mọi** giá trị tham số đều có plan tốt (thường là index đúng thứ tự ESR, mục 3.5).
2. Với giá trị nằm trong điều kiện của partial index (`status = 'FAILED'`), viết cố định trong câu SQL thay vì truyền tham số.
3. Buộc custom plan cho đúng role hoặc phiên cần: `ALTER ROLE reporting SET plan_cache_mode = force_custom_plan;`.

### 4.8 Lấy câu SQL và tham số thật từ ứng dụng Spring

Để tái hiện ở bước 2 của quy trình (mục 4.4), cần câu SQL **kèm giá trị tham số** của lần chạy chậm. Ba nguồn, từ ít tốn kém tới nhiều:

1. **`auto_explain`** trong log PostgreSQL (bài Thực thi truy vấn, mục 4.4) ghi plan thật kèm câu lệnh; bật `auto_explain.log_parameter_max_length` (PostgreSQL 16+) hoặc dựa vào `log_min_duration_statement` để có giá trị tham số.
2. **Log của Hibernate 6** ở môi trường test hoặc staging:

```yaml
logging:
  level:
    org.hibernate.SQL: DEBUG                 # câu SQL được sinh
    org.hibernate.orm.jdbc.bind: TRACE       # giá trị từng tham số (Hibernate 6)
```

3. **`pg_stat_statements`** cho biết câu nào chậm nhưng **không** lưu giá trị tham số; dùng nó để chọn câu, không dùng để tái hiện.

Không bật log tham số ở production cho mọi câu lệnh: vừa tốn I/O, vừa ghi dữ liệu cá nhân (email, số điện thoại) vào log.

### 4.9 Đọc plan song song và phần JIT

Báo cáo "doanh thu theo seller trong tháng" chạy 9 giây. Plan (rút gọn):

```text
Finalize GroupAggregate  (actual time=8712.4..8890.1 rows=48210 loops=1)
  Group Key: seller_id
  ->  Gather Merge  (actual time=8712.3..8851.7 rows=96402 loops=1)
        Workers Planned: 4
        Workers Launched: 1
        ->  Sort  (actual time=8698.0..8721.5 rows=48201 loops=2)
              Sort Key: seller_id
              Sort Method: external merge  Disk: 1824kB
              ->  Partial HashAggregate  (actual time=8580.2..8640.9 rows=48201 loops=2)
                    ->  Parallel Seq Scan on orders  (actual time=0.03..6120.4 rows=6000000 loops=2)
                          Filter: (created_at >= '2026-11-01' AND created_at < '2026-12-01')
                          Rows Removed by Filter: 14000000
Planning Time: 0.9 ms
JIT:
  Functions: 18
  Timing: Generation 2.1 ms, Inlining 41.0 ms, Optimization 210.4 ms, Emission 150.2 ms, Total 403.7 ms
Execution Time: 8902.6 ms
```

Đọc theo thứ tự:

1. **`Workers Planned: 4`, `Workers Launched: 1`**: chỉ có một worker, cộng tiến trình chính là 2 tiến trình (`loops=2`). Các worker khác đang bị truy vấn khác chiếm hết `max_parallel_workers`. Truy vấn chậm gần gấp đôi dự kiến vì lý do không nằm trong câu SQL.
2. **`Parallel Seq Scan`** trả `rows=6000000 loops=2`: tổng 12 triệu dòng của tháng 11, loại 28 triệu dòng (14 triệu mỗi tiến trình) ngoài khoảng. Quét cả bảng 40 triệu dòng để lấy 30%: nếu báo cáo chạy thường xuyên, partition theo tháng (bài Partitioning) phù hợp hơn index.
3. **`Sort Method: external merge Disk: 1824kB`**: phần sắp xếp tràn ra disk dù chỉ 1,8 MB; `work_mem` của phiên đang rất thấp. Đặt `SET LOCAL work_mem = '64MB'` cho riêng báo cáo này.
4. **`JIT ... Total 403.7 ms`**: chiếm khoảng 4,5% thời gian; chấp nhận được với báo cáo 9 giây. Cùng con số này trên truy vấn API 50 ms thì JIT chính là vấn đề.

Sau ba thay đổi (chạy báo cáo ngoài giờ cao điểm để có đủ worker, tăng `work_mem` cho phiên, partition theo tháng), báo cáo chỉ đọc partition tháng 11 và chạy khoảng 2 giây (số liệu minh hoạ).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây giải thích phần lớn trường hợp "đã có index mà vẫn chậm". Mỗi bẫy trình bày theo: triệu chứng, nguyên nhân, cách phát hiện, cách sửa.

### 5.1 ORDER BY ... LIMIT với dữ liệu phân bố lệch

- **Triệu chứng**: truy vấn có `ORDER BY ... LIMIT` nhanh với đa số tham số, cực chậm với một số ít.
- **Nguyên nhân**: planner giả định dòng khớp **rải đều** trong thứ tự sắp xếp, nên đi theo index của cột sắp xếp và lọc dần, tin rằng sẽ dừng sớm. Khi dòng khớp dồn vào một đầu hoặc ít hơn `LIMIT`, plan phải đọc gần hết bảng.
- **Cách phát hiện**: `Limit` nằm trên `Index Scan` (thường là `Backward`) của cột sắp xếp, các điều kiện chính nằm ở `Filter`, `Rows Removed by Filter` khổng lồ.
- **Cách sửa**: composite index theo ESR để điều kiện vào `Index Cond` (mục 4.6), hoặc partial index.

### 5.2 Thống kê cũ sau khi nạp dữ liệu lớn

- **Triệu chứng**: truy vấn chậm đột ngột sau đợt import, migrate hoặc xoá dữ liệu lớn.
- **Nguyên nhân**: thống kê chưa được cập nhật; autovacuum chỉ chạy ANALYZE khi thay đổi vượt 10% bảng.
- **Cách phát hiện**: ước lượng rows lệch lớn; cột `last_autoanalyze` và `last_analyze` trong `pg_stat_user_tables` cho thấy lần cập nhật đã lâu.
- **Cách sửa**: chạy `ANALYZE <bảng>` ngay sau mỗi đợt nạp dữ liệu lớn; với bảng rất lớn, giảm ngưỡng cho riêng bảng đó:

```sql
ALTER TABLE orders SET (autovacuum_analyze_scale_factor = 0.01);   -- 1% thay vì 10%
ALTER TABLE orders ALTER COLUMN seller_id SET STATISTICS 1000;      -- thống kê chi tiết hơn
ANALYZE orders;
```

### 5.3 Các cột tương quan bị coi là độc lập

- **Triệu chứng**: truy vấn có nhiều điều kiện trên các cột liên quan được ước lượng ra rất ít dòng, planner chọn Nested Loop, thực tế trả về rất nhiều dòng.
- **Nguyên nhân**: planner nhân tỉ lệ các điều kiện. Ví dụ khách của ShopNow: 30% ở VN, 6% ở Hà Nội. Planner ước lượng 0,30 × 0,06 = 1,8%, nhưng mọi khách ở Hà Nội đều ở VN, nên thực tế là 6%, cao gấp 3,3 lần. Ba bốn điều kiện tương quan nhân với nhau làm sai số lên hàng trăm lần.
- **Cách phát hiện**: ước lượng thấp hơn thực tế nhiều lần ở node có nhiều điều kiện trên các cột liên quan.
- **Cách sửa**: tạo **extended statistics** (PostgreSQL 10+; `mcv` từ PostgreSQL 12) để planner biết các cột liên quan:

```sql
CREATE STATISTICS customers_geo_stats (dependencies, ndistinct, mcv)
  ON country, city FROM customers;
ANALYZE customers;
```

### 5.4 Prepared statement chuyển sang generic plan

- **Triệu chứng**: "chạy trong psql thì nhanh, trong ứng dụng thì chậm", và thường chỉ chậm sau khi ứng dụng chạy được một lúc.
- **Nguyên nhân**: driver JDBC của PostgreSQL chuyển sang prepared statement phía server sau `prepareThreshold` lần thực thi (mặc định 5). Phía server, với `plan_cache_mode = auto`, 5 lần đầu lập plan theo giá trị tham số thật (custom plan); sau đó, nếu plan chung không biết giá trị tham số (generic plan) có chi phí ước lượng không cao hơn đáng kể, server chuyển hẳn sang plan chung. Plan chung tối ưu cho giá trị "trung bình", nên chạy rất tệ với seller lớn bất thường hoặc trạng thái hiếm. Partial index có điều kiện `status = 'FAILED'` cũng không dùng được khi truy vấn viết `status = $1` trong plan chung.
- **Cách phát hiện**: tái hiện trong psql bằng `PREPARE` rồi chạy `EXPLAIN EXECUTE` nhiều hơn 5 lần, hoặc `SET plan_cache_mode = force_generic_plan` rồi xem plan.
- **Cách sửa**: với role hoặc database gặp vấn đề, ép lập plan theo tham số thật:

```sql
ALTER ROLE shopnow_reporting SET plan_cache_mode = force_custom_plan;
```

### 5.5 Điều kiện làm index không dùng được

- **Triệu chứng**: có index trên cột nhưng plan vẫn là `Seq Scan`.
- **Nguyên nhân**: điều kiện bọc cột trong hàm hoặc biểu thức, nên index (lưu giá trị gốc) không khớp.
- **Cách phát hiện**: so điều kiện trong `Filter` với định nghĩa index.
- **Cách sửa**: viết lại điều kiện để cột đứng một mình:

| Viết thế này | Viết lại |
|---|---|
| `WHERE date(created_at) = '2026-11-12'` | `WHERE created_at >= '2026-11-12' AND created_at < '2026-11-13'` |
| `WHERE total_amount + 0 > 100` | `WHERE total_amount > 100` |
| `WHERE id = 42.0` (cột `bigint`; từ Java là `setBigDecimal`) | `WHERE id = 42` (`setLong`) |
| `WHERE name LIKE 'Ngu%'` với collation không phải `C` | Index với `text_pattern_ops` |
| `WHERE seller_id = 1 OR customer_id = 2` | Index riêng từng cột (BitmapOr) hoặc `UNION ALL` |

Không phải cứ lệch kiểu là plan chậm đi. Trên PostgreSQL, so cột `text` với một số (`phone = 84901234567`) **báo lỗi** `42883 operator does not exist`, nên cần viết `phone = '84901234567'`. Chuyện câu lệnh vẫn chạy nhưng âm thầm bỏ index trong trường hợp này là hành vi của MySQL.

### 5.6 Sắp xếp và băm tràn ra đĩa

- **Triệu chứng**: báo cáo có `ORDER BY`, `GROUP BY` hoặc join lớn chạy chậm, I/O đĩa tăng.
- **Nguyên nhân**: dữ liệu cần sắp xếp hoặc băm vượt `work_mem` (mặc định 4 MB), phải ghi tạm ra đĩa.
- **Cách phát hiện**: plan có `Sort Method: external merge  Disk: 184320kB` hoặc `Batches: 16` ở node Hash.
- **Cách sửa**: tăng `work_mem` **cho riêng transaction** chạy báo cáo, không tăng toàn cục. `work_mem` áp dụng cho **mỗi node**, nên một truy vấn có 5 node băm trên 200 kết nối có thể dùng 1.000 lần `work_mem`:

```sql
BEGIN;
SET LOCAL work_mem = '256MB';   -- chỉ có hiệu lực trong transaction này
SELECT ... ;                    -- báo cáo nặng
COMMIT;
```

### 5.7 Phân trang bằng OFFSET sâu

- **Triệu chứng**: trang 1 của danh sách đơn hàng nhanh, trang 10.000 rất chậm.
- **Nguyên nhân**: `OFFSET 200000` vẫn phải đọc rồi bỏ 200.000 dòng.
- **Cách phát hiện**: `Limit` với `rows` thực tế nhỏ nhưng node con trả về hàng trăm nghìn dòng.
- **Cách sửa**: **keyset pagination**: nhớ giá trị của dòng cuối trang trước và lấy tiếp từ đó:

```sql
SELECT id, created_at, total_amount
FROM   orders
WHERE  seller_id = $1
  AND  (created_at, id) < ($2, $3)      -- created_at và id của dòng cuối trang trước
ORDER  BY created_at DESC, id DESC
LIMIT  20;
-- Index: (seller_id, created_at DESC, id DESC)
```

### 5.8 EXPLAIN ANALYZE làm thay đổi dữ liệu

- **Triệu chứng**: dữ liệu bị xoá hoặc sửa sau khi "chỉ xem plan".
- **Nguyên nhân**: EXPLAIN ANALYZE chạy thật câu lệnh, kể cả `UPDATE`, `DELETE`, `INSERT`; trigger cũng chạy.
- **Cách phát hiện**: kiểm tra lịch sử lệnh đã chạy.
- **Cách sửa**: luôn bọc câu lệnh ghi trong transaction và rollback. Lưu ý sequence vẫn tăng, vì sequence không rollback:

```sql
BEGIN;
EXPLAIN (ANALYZE, BUFFERS) DELETE FROM orders WHERE created_at < '2020-01-01';
ROLLBACK;
```

## 6. Trade-off, so sánh và khi nào không dùng

Mỗi cách sửa có cái giá riêng. Mục này giúp chọn cách sửa phù hợp và tránh "sửa quá tay".

**Index không miễn phí.** Mỗi index làm chậm `INSERT` và mọi `UPDATE` chạm cột được index, tốn dung lượng đĩa và bộ nhớ cache. Đặc biệt, `UPDATE` một cột **có index** ngăn PostgreSQL dùng **HOT update** (cập nhật chỉ trong bảng mà không phải sửa index), buộc mọi index của bảng phải thêm mục mới. Bảng đơn hàng có 12 index thì mỗi lần cập nhật trạng thái có thể phải ghi 12 chỗ.

**Chọn cách sửa theo nguyên nhân:**

| Nguyên nhân | Cách sửa ưu tiên | Không nên |
|---|---|---|
| Thống kê cũ | `ANALYZE`, giảm ngưỡng autovacuum cho bảng | Thêm index |
| Cột tương quan | `CREATE STATISTICS` | Viết lại truy vấn để "lừa" planner |
| Thiếu đường truy cập phù hợp | Composite / partial / covering index | Ép planner bằng cách tắt tham số `enable_*` trong production |
| Generic plan với dữ liệu lệch | `plan_cache_mode = force_custom_plan` cho role cụ thể | Tắt prepared statement toàn bộ ứng dụng |
| Điều kiện bọc hàm | Viết lại điều kiện, hoặc expression index | Thêm index thường trên cột |
| `random_page_cost` mặc định trên SSD | Đặt khoảng 1,1 | Thêm index rồi thắc mắc vì sao không dùng |

**Tìm index không dùng** để giảm chi phí ghi. Truy vấn dưới đây liệt kê index chưa từng được quét, sắp theo dung lượng:

```sql
SELECT relname, indexrelname, idx_scan,
       pg_size_pretty(pg_relation_size(indexrelid)) AS size
FROM   pg_stat_user_indexes
WHERE  idx_scan = 0
ORDER  BY pg_relation_size(indexrelid) DESC;
```

Thống kê này tính **riêng từng node**: index không dùng trên primary có thể đang phục vụ truy vấn đọc trên replica. Index phục vụ ràng buộc `UNIQUE` cũng không được xoá dù `idx_scan = 0`.

**Khi nào EXPLAIN ANALYZE không đủ:** vấn đề nằm ở khoá (truy vấn chờ khoá của transaction khác, xem `pg_locks`), ở ứng dụng (N+1 query: mỗi truy vấn đều nhanh nhưng có hàng nghìn truy vấn; nhận ra qua `calls` cực lớn trong `pg_stat_statements`), hoặc ở mạng (trả về quá nhiều dữ liệu).

## 7. Vận hành production

Trên production, bạn hiếm khi có cơ hội chạy EXPLAIN ANALYZE đúng lúc sự cố xảy ra. Các công cụ dưới đây ghi lại plan và số liệu tự động.

**`pg_stat_statements`**: thống kê tổng hợp theo từng mẫu truy vấn (số lần gọi, tổng/trung bình/tối đa thời gian, số page đọc). Dùng để chọn truy vấn đáng sửa (mục 4.4).

**`auto_explain`**: tự ghi plan của truy vấn chậm vào log, kèm đúng tham số và đúng plan tại thời điểm chậm. Cấu hình dưới đây ghi plan của truy vấn trên 500 ms, chỉ lấy mẫu 10% để giảm overhead:

```properties
# postgresql.conf
shared_preload_libraries = 'pg_stat_statements,auto_explain'
auto_explain.log_min_duration = '500ms'
auto_explain.log_analyze = on
auto_explain.log_buffers = on
auto_explain.log_timing = off          # bỏ đo thời gian từng node để giảm overhead
auto_explain.log_nested_statements = on
auto_explain.sample_rate = 0.1
```

`log_analyze = on` thêm overhead cho mọi truy vấn được lấy mẫu, vì phải đo trong lúc chạy; đó là lý do dùng `log_timing = off` và `sample_rate` trên hệ thống tải cao.

**Bảng theo dõi định kỳ:**

| Nguồn | Câu hỏi trả lời |
|---|---|
| `pg_stat_statements` | Truy vấn nào tốn thời gian nhất? `max` có lệch xa `mean` không? |
| `pg_stat_user_tables` | Bảng lớn nào bị `seq_scan` nhiều? `n_dead_tup` cao? Lần ANALYZE gần nhất? |
| `pg_stat_user_indexes` | Index nào không bao giờ được dùng? |
| `pg_stats` | Phân bố giá trị của cột bị ước lượng sai |
| Log của `auto_explain` | Plan thực tế của các lần chậm bất thường |

**Tạo index trên bảng đang chạy**: luôn dùng `CREATE INDEX CONCURRENTLY` để không khoá ghi. Nó chậm hơn và không chạy được trong transaction. Nếu thất bại giữa chừng, index bị để lại ở trạng thái `INVALID` (kiểm tra cột `indisvalid` trong `pg_index`); cần `DROP INDEX CONCURRENTLY` rồi tạo lại.

**Trực quan hoá plan**: dán output (text hoặc `FORMAT JSON`) vào explain.dalibo.com hoặc explain.depesz.com để thấy ngay node tốn thời gian nhất, đã trừ thời gian node con và nhân với loops.

## 8. Góc phỏng vấn

Câu hỏi về truy vấn chậm xuất hiện ở hầu hết phỏng vấn Senior backend. Interviewer muốn thấy bạn có **quy trình**, không phải phản xạ "thêm index".

**Các câu hỏi hay gặp:**

- Một truy vấn chậm, bạn bắt đầu từ đâu?
- Trong EXPLAIN ANALYZE, bạn nhìn vào những con số nào?
- Đã có index mà PostgreSQL không dùng, có thể vì sao?
- Composite index nên xếp thứ tự cột thế nào?
- Vì sao truy vấn nhanh khi chạy tay nhưng chậm trong ứng dụng?
- Thêm index có nhược điểm gì?

:::interview "Một truy vấn chậm, bạn bắt đầu từ đâu?"
Trả lời theo quy trình: tìm bằng `pg_stat_statements` theo tổng thời gian; tái hiện với tham số thật; chạy `EXPLAIN (ANALYZE, BUFFERS)`; tìm node đầu tiên có rows ước lượng lệch xa thực tế; xác định vì sao lệch (thống kê cũ, cột tương quan, generic plan, giá trị hiếm); sửa gốc rễ rồi đo lại. Điểm cộng: nhắc tới bẫy `ORDER BY ... LIMIT`, việc phải nhân với `loops`, và EXPLAIN ANALYZE thực sự chạy câu lệnh ghi.
:::

:::interview "Đã có index mà không được dùng?"
Liệt kê theo nhóm: điều kiện bọc hàm hoặc ép kiểu; thứ tự cột không khớp leftmost prefix; planner ước lượng lấy quá nhiều dòng nên Seq Scan rẻ hơn (có thể đúng!); thống kê cũ; `random_page_cost` mặc định trên SSD; generic plan không khớp partial index. Sau đó nói cách kiểm chứng bằng EXPLAIN ANALYZE thay vì đoán.
:::

**Câu trả lời bị trừ điểm:**

- "Thêm index cho mọi cột trong WHERE." Bỏ qua thứ tự cột, chi phí ghi và nguyên nhân thực sự.
- Đọc `actual time` mà không nhân với `loops`.
- Cho rằng Seq Scan luôn xấu. Với truy vấn lấy phần lớn bảng, Seq Scan là lựa chọn đúng.
- Chạy EXPLAIN ANALYZE cho `DELETE` trên production mà không bọc transaction.
- Đề xuất tắt `enable_seqscan` trên production để "ép" dùng index.

## Key takeaways

- Plan tệ gần như luôn bắt nguồn từ ước lượng số dòng sai; tìm node đầu tiên có rows ước lượng lệch xa thực tế.
- Đọc plan từ dưới lên, nhân với loops, nhớ thời gian đã gồm node con; dùng BUFFERS để thấy chi phí I/O thật.
- Sửa thống kê trước khi thêm index: ANALYZE sau khi nạp dữ liệu, tăng statistics target, CREATE STATISTICS cho cột tương quan.
- Composite index xếp cột bằng → sắp xếp → khoảng để LIMIT dừng sớm; partial và covering index cho truy vấn nóng.
- Cảnh giác bẫy ORDER BY ... LIMIT, generic plan của prepared statement, điều kiện bọc hàm và OFFSET sâu.
- Đặt random_page_cost khoảng 1,1 trên SSD; bật pg_stat_statements và auto_explain để bắt plan thật trên production.
