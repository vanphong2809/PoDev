---
id: art-database-partitioning-sharding
slug: database-partitioning-sharding
title: "Partitioning và sharding: chia bảng tỉ dòng, chọn shard key và truy vấn chéo shard"
summary: "Phân biệt Declarative Partitioning (Range/List/Hash, Partition Pruning, DETACH CONCURRENTLY) với Sharding đa node (Logical Shard, Consistent Hashing, Co-location, Scatter-Gather và Online Resharding)."
topic: database
subtopic: "Scaling"
level: expert
readTimeMin: 35
tags: [partitioning, sharding, partition-pruning, shard-key, resharding, citus, postgresql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-31, q-database-32]
relatedArticles: [database-index-advanced, database-replication, database-sql-vs-nosql, system-design-id-generation]
---

Khi bảng `orders` chạm mốc 2 tỉ dòng, những thứ từng chạy êm ở 10 triệu dòng bắt đầu gãy đồng loạt: cây B-Tree index phình to hơn RAM, job `DELETE` dọn dữ liệu cũ mỗi đêm sinh hàng chục GB WAL kéo replica tụt lại cả tiếng, và tới một ngày ngay cả máy chủ Primary cấu hình lớn nhất trên cloud cũng hết công suất ghi. **Partitioning** và **Sharding** thường bị đánh đồng là một, nhưng chúng giải quyết hai nút thắt hoàn toàn khác nhau với cái giá vận hành chênh nhau một trời một vực — và ở cấp Senior+, biết **khi nào chưa cần shard** quan trọng ngang với biết cách shard.

*(Đã rành cú pháp khai báo bảng Partition của PostgreSQL? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy sang Mục 3–7 để xem thiết kế Shard Key, Scatter-Gather, Online Resharding, bộ generator ID nhúng shard và case study chuyển bảng tỉ dòng không downtime.)*

## 1. Tổng quan: giới hạn của bảng tỉ dòng và ranh giới Partitioning vs Sharding

Mục này bóc tách các triệu chứng thật khi một bảng phình lên hàng tỉ dòng, rồi vẽ rõ sự khác biệt vật lý giữa việc chia bảng trong **cùng một máy** (Partitioning) và chia dữ liệu ra **nhiều cụm máy** (Sharding).

### 1.1 Vấn đề thực tế trên ShopNow

Sau ba năm tăng trưởng, hệ thống thương mại điện tử **ShopNow** rơi vào ba điểm nghẽn cùng lúc *(số liệu minh hoạ)*:

1. **Index vượt quá RAM:** Bảng `orders` đạt **2,1 tỉ dòng**, bảng `order_events` đạt **18 tỉ dòng**. B-Tree index cho `orders` nặng gần 180 GB trong khi RAM máy chủ là 128 GB; truy vấn đơn hàng nhảy thẳng từ 5 ms lên 400 ms vì liên tục phải đọc page index từ đĩa.
2. **Dọn dữ liệu cũ làm tê liệt cả cụm:** Chính sách chỉ giữ log sự kiện 18 tháng. Job `DELETE FROM order_events WHERE created_at < ...` chạy mỗi đêm để xoá hàng trăm triệu dòng, tạo ra biển *dead tuple* khiến `VACUUM` chạy hàng giờ và sinh lượng WAL khổng lồ làm Read Replica trễ 40 phút.
3. **Chạm trần ghi của một máy Primary:** Trong các đợt flash sale lớn, lượng `INSERT/UPDATE` đẩy CPU và IOPS của máy Primary lớn nhất lên sát 100%. Thêm Read Replica chỉ gánh được đọc, không gánh được ghi.

### 1.2 Bản chất vật lý: Partitioning vs Sharding

Đừng nhớ định nghĩa suông — hãy nhìn thẳng vào cách dữ liệu được tổ chức trên phần cứng của hai kỹ thuật này:

```text
[1] DECLARATIVE PARTITIONING (1 máy DB, chia nhỏ 1 bảng lớn):
    Bảng cha ảo: order_events (không chứa dòng nào)
       |-- order_events_2026_10  (Heap + Index riêng, nhỏ gọn vừa RAM)
       |-- order_events_2026_11  (Heap + Index riêng)
       +-- order_events_2026_12  (Heap + Index riêng)

[2] SHARDING (Nhiều cụm DB độc lập, mỗi cụm giữ 1 phần dữ liệu):
    App --> [ Router: hash(customer_id) -> Shard Logic -> Cụm máy ]
              |-- Cụm Shard A (CPU/RAM/Disk riêng) : khách nhóm 1
              |-- Cụm Shard B (CPU/RAM/Disk riêng) : khách nhóm 2
              +-- Cụm Shard C (CPU/RAM/Disk riêng) : khách nhóm 3
```

- **Declarative Partitioning** (có từ PostgreSQL 10) chia một bảng logic thành nhiều bảng con vật lý (**partition**) **ngay trong cùng một database**. Ứng dụng vẫn viết `SELECT/INSERT` vào bảng cha `order_events`; PostgreSQL tự điều hướng dòng vào đúng bảng con và loại bỏ các bảng con không liên quan khi đọc (**Partition Pruning**). Nó giải quyết bài toán **index phình to hơn RAM** và **xoá dữ liệu cũ tức thì**, nhưng mọi partition vẫn dùng chung CPU, RAM và ổ đĩa của **một máy Primary**.
- **Sharding** chia dữ liệu ra **nhiều cụm database độc lập** chạy trên nhiều máy khác nhau dựa trên một cột gọi là **Shard Key**. Mỗi cụm chỉ giữ một phần dữ liệu và chịu một phần lưu lượng ghi — đây mới là cách mở rộng tải **ghi** theo chiều ngang. Trong thực tế, mỗi shard hoàn toàn có thể vừa có Read Replica riêng vừa tự bật Partitioning bên trong nó.

## 2. Giải phẫu Declarative Partitioning và cơ chế Partition Pruning

Mục này giải phẫu cách PostgreSQL lưu trữ, định tuyến ghi, loại bỏ bảng con lúc lập plan/chạy truy vấn, và tháo bỏ dữ liệu hết hạn mà không sinh bất kỳ dead tuple nào.

### 2.1 Bảng phân vùng lưu trữ thế nào và 3 chiến lược Range / List / Hash

Khi bạn khai báo một bảng phân vùng, bảng cha chỉ là một vỏ *metadata* không có file Heap riêng. Mỗi bảng con là một bảng PostgreSQL đầy đủ có file Heap 8 KB và các cây B-Tree index riêng biệt.

```text
Ba chiến lược chia Partition (mỗi bảng con = 1 bảng vật lý riêng):

  RANGE (theo khoảng)    LIST (nhóm giá trị)    HASH (theo hàm băm)
  created_at             country_code           hash(customer_id)
  +-----------------+    +-----------------+    +-----------------+
  | [2026-10..11)   |    | IN ('VN', 'TH') |    | rem 0 (mod 4)   |
  | [2026-11..12)   |    | IN ('SG', 'MY') |    | rem 1 (mod 4)   |
  | [2026-12..01)   |    | DEFAULT         |    | rem 2, 3 (mod 4)|
  +-----------------+    +-----------------+    +-----------------+
  Chuỗi thời gian,       Khu vực địa lý,        Chia đều khi không
  DROP nhanh theo tháng  tenant lớn rời rạc     có trục thời gian
```

Các thao tác đi qua bảng cha diễn ra như sau:

1. **`INSERT` (Tuple Routing):** PostgreSQL lấy giá trị cột **partition key** của dòng mới, dò vào bảng ranh giới để chèn thẳng vào bảng con khớp. Nếu không bảng con nào khớp và không có partition `DEFAULT`, lệnh lập tức văng lỗi `ERROR: no partition of relation "order_events" found for row` — đồng nghĩa ngừng nhận ghi!
2. **`UPDATE` làm thay đổi Partition Key (PostgreSQL 11+):** PostgreSQL tự động **xoá** dòng khỏi partition cũ và **chèn** vào partition mới. Lưu ý biên: nếu một transaction khác chạy ở mức `READ COMMITTED` đang đồng thời sửa đúng dòng đó, nó có thể bị lỗi vì dòng đã "chuyển nhà" sang bảng con khác.
3. **Bốn ràng buộc sống còn của PostgreSQL Partitioning:**
   - **Không có Global Index:** Mỗi partition giữ các cây index riêng rẽ. Hệ quả trực tiếp là **`PRIMARY KEY` và `UNIQUE` khai báo trên bảng cha BẮT BUỘC phải chứa Partition Key** (ví dụ `PRIMARY KEY (id, created_at)`). Database chỉ đảm bảo tính duy nhất *bên trong từng partition*, không tự ngăn trùng `id` giữa tháng 11 và tháng 12 nếu bạn không dùng sequence chung hoặc UUID.
   - **Tạo index:** Từ PostgreSQL 11+, `CREATE INDEX ON order_events (order_id)` tự sinh index trên mọi bảng con. Muốn không khoá ghi trên bảng đang chạy thật, tạo `CREATE INDEX ... ON ONLY order_events (...)` (tạo khung rỗng tức thì), chạy `CREATE INDEX CONCURRENTLY` lần lượt từng bảng con rồi gắn lại bằng `ALTER INDEX ... ATTACH PARTITION`.
   - **Số lượng partition hợp lý:** Giữ ở mức **vài chục đến vài trăm** (ví dụ 24–36 tháng). Tạo hàng nghìn partition làm tăng mạnh thời gian lập kế hoạch (*planning time*) và ngốn RAM giữ lock table cho mọi bảng con.
   - **Partition-wise JOIN / Aggregate:** Nếu hai bảng cùng partition theo một key, có thể bật `enable_partitionwise_join` và `enable_partitionwise_aggregate` (mặc định tắt vì tốn CPU lập plan) để PostgreSQL join và `GROUP BY` theo từng cặp bảng con riêng lẻ.

### 2.2 Cơ chế Partition Pruning (lúc lập plan và lúc chạy)

Lợi ích truy vấn lớn nhất của Partitioning nằm ở **Partition Pruning** — khả năng loại bỏ thẳng các bảng con không thể chứa dữ liệu khớp điều kiện để không phải đọc dù chỉ một page từ đĩa:

```flow
title: Partition Pruning loại 34 bảng con cũ, chỉ chạm tháng 11
actors: App, Query Planner, events_2026_11, 34 bảng con cũ
App -> Query Planner: SELECT ... WHERE order_id=5001 AND created_at>='2026-11-01' | Câu truy vấn mang điều kiện trực tiếp trên partition key.
Query Planner -> Query Planner: So sánh khoảng ngày với ranh giới 36 partition | Phát hiện 34 partition trước 2026-11 không thể khớp.
note 34 bảng con cũ: Bị loại sạch khỏi plan, tốn 0 page đĩa! | Không mở file, không quét index của các tháng cũ.
Query Planner -> events_2026_11: Index Scan trên (order_id, created_at) | Index của riêng tháng 11 nhỏ gọn, nằm trọn trong RAM.
events_2026_11 --> App: Trả về 8 sự kiện trong < 1 ms | Tốc độ ổn định bất kể bảng đã tích luỹ 3 năm dữ liệu.
note: Bỏ điều kiện created_at -> Planner phải quét index của CẢ 36 partition, chậm hơn bảng thường
```

Pruning xảy ra ở **hai thời điểm**:
- **Plan-time pruning:** Khi điều kiện là hằng số cứng (`created_at >= '2026-11-01'`), các bảng con bị loại biến mất hoàn toàn khỏi output `EXPLAIN`.
- **Execution-time pruning (PostgreSQL 11+):** Khi giá trị chỉ biết lúc chạy (tham số prepared statement `$1` từ JDBC, hoặc biểu thức `now() - interval '7 days'`). Trong `EXPLAIN ANALYZE`, bạn sẽ thấy dòng `Subplans Removed: N` hoặc nhãn `(never executed)` ở các bảng con bị bỏ qua.

**Điều kiện bắt buộc để Pruning hoạt động:** Biểu thức `WHERE` phải so sánh **trực tiếp trên cột partition key** (`created_at >= '2026-11-01' AND created_at < '2026-12-01'`). Nếu bạn bọc hàm lên cột như `WHERE date_trunc('month', created_at) = '2026-11-01'`, Planner không thể đối chiếu với ranh giới partition và buộc phải quét **toàn bộ** mọi bảng con!

### 2.3 Xoá dữ liệu hết hạn không sinh Dead Tuple (`DETACH CONCURRENTLY`)

Với bảng thường, xoá 100 triệu dòng bằng `DELETE` là thảm hoạ MVCC. Với bảng Range Partition theo tháng, bạn chỉ cần tháo nguyên bảng con quá hạn ra rồi `DROP`:

```sql
-- Bước 1 (PostgreSQL 14+): Tách partition tháng cũ mà KHÔNG chặn truy vấn trên bảng cha
ALTER TABLE order_events DETACH PARTITION order_events_2025_04 CONCURRENTLY;

-- Bước 2: Export ra Parquet/S3 nếu cần lưu trữ dài hạn, rồi xoá tức thì
DROP TABLE order_events_2025_04;
```

Lệnh `DROP TABLE` chỉ xoá file vật lý trên hệ điều hành trong vài mili giây — **0 dead tuple, 0 gánh nặng cho `VACUUM`, không tạo bão WAL sang Replica**.

Lưu ý hai điều kiện kỹ thuật của `DETACH ... CONCURRENTLY`: nó **không chạy được bên trong transaction block** và **không dùng được nếu bảng cha đang có partition `DEFAULT`** (vì PostgreSQL cần kiểm tra ràng buộc trên `DEFAULT`). Ngược lại, khi bạn muốn gắn một bảng có sẵn vào làm partition (`ATTACH PARTITION`, PG 12+), hãy tạo trước ràng buộc `CHECK` khớp đúng khoảng ngày và `VALIDATE` nó trước — nhờ đó bước `ATTACH` sẽ bỏ qua việc quét lại toàn bộ bảng dưới khoá mạnh.

## 3. Giải phẫu Sharding: Shard Key, Scatter-Gather và Online Resharding

Khi đã tối ưu hết mức trên một máy mà lưu lượng ghi vẫn chạm trần, bạn mới bước sang địa hạt **Sharding** — nơi dữ liệu bị xé lẻ ra nhiều máy chủ độc lập và nhiều đảm bảo ACID quen thuộc của SQL không còn miễn phí nữa.

### 3.1 Kiến trúc Router, Logical Shard vs Consistent Hashing và Co-location

Sai lầm nhập môn phổ biến nhất là định tuyến bằng công thức `hash(customer_id) % 4` (chia lấy dư theo số máy vật lý). Ngày mai tăng từ 4 máy lên 8 máy (`% 8`), gần **87% toàn bộ dữ liệu** đột ngột đổi chỗ và bạn phải di chuyển gần hết cả hệ thống!

Để thêm máy mà chỉ di chuyển một phần nhỏ dữ liệu, kiến trúc production dùng **hai tầng ánh xạ với Logical Shard** (hoặc **Consistent Hashing** với các *virtual nodes* trên vòng băm):

```text
  customer_id = 42
        |
        v  hash(42) mod 1024 (cố định lâu dài, KHÔNG đổi theo số máy)
  Logical Shard #377
        |
      v  Bảng ánh xạ sống (Mapping Table trên etcd / Coordinator)
  +----------------------------------------------------------+
  | Logical 0..255   -> Physical Cluster 1 (Primary+Replica) |
  | Logical 256..511 -> Physical Cluster 2  <-- #377 ở đây!  |
  | Logical 512..767 -> Physical Cluster 3                   |
  | Logical 768..1023-> Physical Cluster 4                   |
  +----------------------------------------------------------+
```

Khi thêm Physical Cluster 5, bạn chỉ việc dời nguyên vẹn khoảng 200 Logical Shard từ 4 cụm cũ sang cụm 5 rồi cập nhật bảng ánh xạ — công thức `hash(key) mod 1024` giữ nguyên vĩnh viễn. Với mô hình SaaS có vài khách hàng doanh nghiệp siêu lớn (*whale tenants*), bạn có thể dùng **Directory-based Sharding** (bảng tra cứu `tenant_id -> physical_cluster`) để tách riêng "đại gia" ra hẳn một cụm máy chuyên biệt.

**Ba vị trí đặt tầng Router:**
- **Thư viện trong ứng dụng** (Spring tự chọn `DataSource`, ShardingSphere-JDBC): độ trễ 0 bước mạng thêm, nhưng mọi service/ngôn ngữ khác nhau phải giữ chung logic định tuyến.
- **Proxy trung gian** (Vitess `vtgate`, ShardingSphere-Proxy): ứng dụng thấy như một database duy nhất, nhưng thêm một cụm proxy phải vận hành HA.
- **Ngay trong database** (Citus Coordinator cho PostgreSQL, CockroachDB, YugabyteDB): hỗ trợ SQL gần như trong suốt kể cả truy vấn chéo shard, đánh đổi bằng sự phụ thuộc vào sản phẩm đó.

**Co-location và sinh ID toàn cục:**
- **Co-location:** Nếu `orders`, `order_lines` và `payments` cùng shard theo `customer_id` (nhân bản cột `customer_id` xuống `order_lines`), toàn bộ dữ liệu đặt hàng của một khách nằm trên **cùng một máy**. Lệnh `JOIN` và transaction đặt hàng vẫn đạt 100% ACID cục bộ mà không cần transaction phân tán. Các bảng danh mục nhỏ ít sửa (`products`, `provinces`) được nhân bản sang mọi shard (**Reference Table**) để JOIN tại chỗ.
- **Sinh khoá duy nhất toàn cục:** Sequence tự tăng ở từng shard sẽ sinh trùng `id = 1001`. Bạn cần dùng **Snowflake ID** (64-bit theo thời gian + mã máy/shard + bộ đếm), **UUIDv7** (128-bit chuẩn RFC 9562 tăng dần theo thời gian — PostgreSQL 18+ có sẵn hàm `uuidv7()`, rất thân thiện với B-Tree), hoặc **nhúng trực tiếp mã Logical Shard vào trong `order_id`** để tra đơn hàng theo mã mà biết ngay nằm ở shard nào!

### 3.2 Chọn Shard Key tránh Hotspot và cái giá của Scatter-Gather

Chọn Shard Key là quyết định khó sửa nhất của cả hệ thống. Một Shard Key tốt phải đồng thời đạt 3 tiêu chí: (1) có mặt trong hầu hết truy vấn đọc/ghi nóng nhất, (2) phân bố tải đều (high cardinality), và (3) gom được các bảng hay JOIN/transaction cùng nhau (**co-location**).

- **Sai lầm kinh điển 1 — Shard theo `created_at`:** Nghe giống Partitioning, nhưng trong Sharding mọi đơn hàng mới tạo hôm nay đều có cùng `created_at`, dồn **100% lưu lượng ghi** vào duy nhất 1 shard mới nhất (**Hot Shard**) trong khi 7 shard còn lại ngồi chơi!
- **Sai lầm kinh điển 2 — Shard theo `merchant_id` khi tải lệch:** Một siêu shop chiếm 35% đơn hàng toàn sàn sẽ đè chết 1 shard. (Với trường hợp này, dùng Directory-based để cô lập siêu shop ra shard riêng hoặc shard theo `customer_id`).

Xem sự khác biệt một trời một vực giữa truy vấn **chứa Shard Key** và truy vấn **thiếu Shard Key (Scatter-Gather)** qua sơ đồ luồng sau:

```flow
title: 1-Shard Lookup (có key) vs Scatter-Gather (thiếu key)
actors: OrderService, Router, Shard 2, Các Shard khác
OrderService -> Router: GET đơn hàng của customer_id = 42 | Truy vấn mang Shard Key.
Router -> Shard 2: hash(42) mod 1024 = #377 -> Chỉ gọi Shard 2 | JOIN orders & order_lines cục bộ nhờ co-location.
Shard 2 --> OrderService: Trả 30 đơn trong 3 ms | Các shard khác hoàn toàn không bị làm phiền.
OrderService -> Router: GET tổng doanh thu toàn sàn hôm nay | Không có customer_id -> buộc chạy Scatter-Gather!
Router -> Shard 2: Gửi câu truy vấn tổng hợp | Pha Scatter: phát sóng đồng thời tới tất cả các shard.
Router -> Các Shard khác: Gửi câu truy vấn tới toàn bộ shard còn lại | 1 shard chậm làm cả truy vấn bị kéo trễ theo.
Shard 2 --> Router: Kết quả từng phần (Shard 2) | Pha Gather: Router gom kết quả, cộng tổng, sort lại.
Các Shard khác --> Router: Kết quả từng phần (Shard 1, 3, 4)
Router --> OrderService: Trả tổng doanh thu toàn hệ thống
note: Không chạy Scatter-Gather cho báo cáo trên cụm OLTP; hãy đẩy CDC sang Data Warehouse
```

**Bốn cái giá phải trả ngay khi bước vào Sharding:**
1. **Truy vấn không có Shard Key:** Hoặc chịu Scatter-Gather đắt đỏ, hoặc xây **bảng tra cứu** (`order_id -> customer_id` có cache), hoặc **nhúng mã shard vào ID**, hoặc đồng bộ qua CDC sang read-model riêng tổ chức theo `merchant_id` / Data Warehouse cho báo cáo.
2. **Mất `UNIQUE` toàn cục:** `UNIQUE(email)` chỉ kiểm tra cục bộ trong từng shard; muốn duy nhất toàn hệ thống phải có một bảng/service tra cứu riêng.
3. **Không có Foreign Key chéo shard:** Tính toàn vẹn tham chiếu giữa hai shard phải tự giữ ở tầng ứng dụng.
4. **Mất ACID đơn giản cho Transaction chéo shard:** Chuyển tiền giữa khách A (Shard 1) và khách B (Shard 3) không còn là 1 transaction cục bộ. Thay vì dùng Two-Phase Commit (2PC — chậm và dễ kẹt khoá khi node treo), các hệ thống hiện đại tách thành quy trình bất đồng bộ theo mẫu **Saga** + Outbox Pattern.

### 3.3 Quy trình Resharding trực tuyến (Online Resharding) và Fencing

Dời Logical Shard `#377` từ Physical Cluster 2 sang Cluster 5 khi ShopNow vẫn đang bán hàng diễn ra theo 7 bước chặt chẽ:

1. **Sao chép nền (Initial Snapshot):** Mở một Logical Replication Slot (hoặc công cụ của Citus/Vitess) trên Cluster 2, chụp snapshot dữ liệu của `#377` nạp sang Cluster 5. Tốn vài giờ nhưng không ảnh hưởng khách hàng.
2. **Bắt kịp thay đổi (Catch-up):** Phát liên tục các thay đổi phát sinh trong lúc copy cho tới khi độ trễ giữa Cluster 2 và Cluster 5 dưới 1 giây.
3. **Đối soát dữ liệu:** So khớp số dòng và checksum theo từng dải khoá giữa hai cụm. Nếu lệch, dừng lại điều tra (thường do bảng thiếu `PRIMARY KEY`).
4. **Chặn ghi & Fencing ở nguồn (Cutover window — vài giây):** Router tạm giữ hoặc trả lỗi tạm thời cho các ghi vào `#377`, đồng thời **đặt shard `#377` trên Cluster 2 sang chế độ chỉ đọc (fencing)** và chờ replication bắt kịp tới độ trễ bằng 0. Bước fencing này cực kỳ quan trọng: nếu có một Router bị cache bảng ánh xạ cũ gửi lệnh ghi lạc vào Cluster 2 sau cutover, Cluster 2 sẽ từ chối ngay thay vì ghi âm thầm gây mất dữ liệu!
5. **Cập nhật bảng ánh xạ đồng loạt:** Chuyển `#377 -> Cluster 5` trong kho cấu hình nhất quán (etcd) và xác nhận mọi Router đã nạp bản đồ mới.
6. **Mở lại ghi:** Lưu lượng ghi cho `#377` chảy sang Cluster 5. Ứng dụng Java cần có retry ngắn (với idempotency key) để tự vượt qua vài giây chặn ghi ở bước 4–5.
7. **Giữ dữ liệu cũ làm phương án lùi rồi dọn:** Giữ bản chỉ đọc ở Cluster 2 một thời gian ngắn rồi mới `DROP`.

## 4. Triển khai thực tế và kiểm thử

Mục này đưa vào thực chiến cả hai mảnh ghép cho ShopNow: tự động hoá vòng đời Partition trên PostgreSQL 16+ bằng `pg_partman` kèm kiểm chứng `EXPLAIN ANALYZE`, cấu hình Co-location trên Citus, và viết bộ sinh `OrderId` nhúng mã shard kèm JUnit 5 test.

### 4.1 Thiết lập Partition theo tháng, `pg_partman` và kiểm chứng Pruning

Tạo bảng `order_events` phân vùng theo `created_at` (chú ý `PRIMARY KEY` chứa `created_at`) và giao việc tạo trước partition tương lai cho `pg_partman` 5.x + `pg_cron`:

```sql
CREATE TABLE order_events (
    id          bigint GENERATED ALWAYS AS IDENTITY,
    order_id    bigint      NOT NULL,
    event_type  text        NOT NULL,
    payload     jsonb,
    created_at  timestamptz NOT NULL,
    PRIMARY KEY (id, created_at)                 -- bắt buộc chứa partition key
) PARTITION BY RANGE (created_at);

CREATE INDEX ON order_events (order_id, created_at);

-- Tự động tạo trước 3 tháng và giữ 18 tháng (chỉ DETACH, chưa DROP để kịp backup)
SELECT partman.create_parent(
    p_parent_table => 'public.order_events',
    p_control      => 'created_at',
    p_interval     => '1 month',
    p_premake      => 3
);
UPDATE partman.part_config
SET retention = '18 months', retention_keep_table = true
WHERE parent_table = 'public.order_events';

SELECT cron.schedule('partman-maint', '7 * * * *', $$CALL partman.run_maintenance_proc()$$);
```

Kiểm chứng chắc chắn câu SQL từ Java kích hoạt được **Partition Pruning** bằng `EXPLAIN (ANALYZE, COSTS OFF)`:

```sql
EXPLAIN (ANALYZE, COSTS OFF)
SELECT event_type, created_at
FROM order_events
WHERE order_id = 5001
  AND created_at >= now() - interval '7 days';
```

Kết quả đạt chuẩn phải thể hiện rõ số bảng con bị loại lúc chạy (`Subplans Removed`):

```text
Append (actual rows=8 loops=1)
  Subplans Removed: 34
  -> Index Scan using order_events_2026_11_idx on order_events_2026_11
       Index Cond: ((order_id = 5001) AND (created_at >= ...))
  -> Index Scan using order_events_2026_12_idx on order_events_2026_12
       (never executed)
```

Nếu bạn thấy `EXPLAIN` liệt kê cả 36 `Index Scan` mà không có `Subplans Removed`, hãy soi lại câu query xem có thiếu điều kiện `created_at` hay đang bọc hàm như `date_trunc(...)` lên cột `created_at` không.

### 4.2 Citus Co-location và sinh `OrderId` nhúng Shard bằng Java 21 + JUnit Test

Với ShopNow chọn `customer_id` làm Shard Key trên **Citus** (extension phân tán của PostgreSQL), ta gom `orders` và `order_lines` về cùng shard để đặt hàng luôn là transaction cục bộ:

```sql
SELECT create_distributed_table('orders',      'customer_id');
SELECT create_distributed_table('order_lines', 'customer_id', colocate_with => 'orders');
SELECT create_reference_table('products'); -- nhân bản bảng danh mục nhỏ tới mọi node
```

Để khách hàng hoặc CSKH tra đơn chỉ bằng `order_id` mà **không phải Scatter-Gather ra mọi shard**, ta nhúng 10-bit `logicalShard` (0..1023) vào chính mã đơn 64-bit kiểu Snowflake (41 bit thời gian + 10 bit shard + 12 bit sequence):

```java
public final class OrderIdGenerator {

    private static final long EPOCH_MS = 1_767_225_600_000L; // 2026-01-01T00:00:00Z
    private long lastMs = -1;
    private long sequence = 0;

    public synchronized long next(int logicalShard) { // 0..1023 = hash(customer_id) & 0x3FF
        if (logicalShard < 0 || logicalShard > 1023) {
            throw new IllegalArgumentException("logicalShard phải nằm trong 0..1023");
        }
        long now = Math.max(System.currentTimeMillis(), lastMs); // chống đồng hồ NTP chạy lùi
        if (now == lastMs) {
            sequence = (sequence + 1) & 0xFFF;
            if (sequence == 0) { // hết 4.096 mã trong 1 ms -> chờ sang ms kế tiếp
                while ((now = System.currentTimeMillis()) <= lastMs) { Thread.onSpinWait(); }
            }
        } else {
            sequence = 0;
        }
        lastMs = now;
        return ((now - EPOCH_MS) << 22) | ((long) logicalShard << 12) | sequence;
    }

    public static int shardOf(long orderId) {
        return (int) ((orderId >>> 12) & 0x3FF);
    }
}
```

Lưu ý thiết kế: bản rút gọn trên dùng 10 bit cho `logicalShard` thay vì `machineId`, nên giả định mỗi logical shard chỉ có đúng một instance sở hữu quyền sinh mã tại một thời điểm (nếu nhiều pod cùng sinh mã cho một shard, cần tách thêm vài bit cho `instanceId` và giảm bớt bit `sequence`). Và dù sau này bạn reshard dời logical shard `#377` sang máy chủ vật lý khác, số `377` nằm trong `order_id` cũ vẫn không đổi và vẫn tra đúng shard!

Đoạn JUnit 5 test kiểm chứng tính duy nhất, thứ tự tăng dần thân thiện với B-Tree và giải mã ngược đúng shard:

```java
class OrderIdGeneratorTest {

    @Test
    void generatesMonotonicUniqueIdsAndPreservesShardBits() {
        var gen = new OrderIdGenerator();
        int targetShard = 377;
        long prev = -1;
        var seen = new HashSet<Long>();

        for (int i = 0; i < 10_000; i++) {
            long id = gen.next(targetShard);
            assertThat(seen.add(id)).isTrue();
            assertThat(id).isGreaterThan(prev);
            assertThat(OrderIdGenerator.shardOf(id)).isEqualTo(targetShard);
            prev = id;
        }
    }
}
```

## 5. Bẫy thường gặp và sự cố

Cả Partitioning lẫn Sharding đều rất tốn kém nếu thiết kế sai từ đầu; bốn lỗi dưới đây chiếm phần lớn các sự cố thực tế.

### 5.1 Partition theo key mà truy vấn chính không lọc (hoặc bọc hàm phá Pruning)

- **Triệu chứng:** Sau khi mất cả tháng chuyển `orders` sang bảng phân vùng 36 tháng, độ trễ truy vấn tra đơn theo `order_id` lại **chậm hơn** trước khi partition.
- **Nguyên nhân:** Truy vấn `WHERE order_id = 5001` không chứa `created_at` (hoặc viết `WHERE date_trunc('month', created_at) = ...`), khiến PostgreSQL không thể prune và phải đi mở B-Tree index của toàn bộ 36 bảng con.
- **Cách phát hiện:** `EXPLAIN ANALYZE` hiện danh sách dài `Index Scan` trên mọi bảng con mà không có `Subplans Removed`.
- **Cách sửa:** Chỉ partition theo cột xuất hiện trong đa số truy vấn; với tra cứu theo `order_id`, dùng ID có nhúng timestamp (`UUIDv7` / Snowflake) để ứng dụng tự suy ra dải `created_at` gắn thêm vào `WHERE`, hoặc giữ bảng tra cứu gọn `order_id -> created_at`.

### 5.2 Quên tạo Partition tương lai hoặc để Partition `DEFAULT` phình to

- **Triệu chứng:** Đúng 00:00 ngày mùng 1 đầu tháng, toàn bộ API đặt hàng văng `500 Internal Server Error` với thông báo `no partition of relation "order_events" found for row`. Hoặc nếu có bảng `DEFAULT`, tới lúc thêm partition mới lệnh `CREATE TABLE ... PARTITION OF` treo cứng hàng chục phút.
- **Nguyên nhân:** Job `pg_partman` chết âm thầm mà không có alert. Khi có bảng `DEFAULT` chứa hàng chục triệu dòng lạc, PostgreSQL phải quét toàn bộ bảng `DEFAULT` dưới khoá mạnh mỗi khi tạo bảng con mới (để chắc chắn không có dòng nào thuộc khoảng mới) và còn cấm luôn dùng `DETACH PARTITION ... CONCURRENTLY`.
- **Cách phát hiện:** Truy vấn đếm số bảng con tương lai còn lại và đếm số dòng trong bảng `DEFAULT` hàng ngày.
- **Cách sửa:** Tạo sẵn trước tối thiểu 3 tháng bằng `pg_partman`, đặt alert ngay khi số bảng tương lai `< 2` hoặc `DEFAULT` có hơn 0 dòng; nếu không cần bắt dữ liệu lỗi thời gian, cân nhắc bỏ hẳn `DEFAULT` (và validate ngày ở tầng ứng dụng) để dùng được `DETACH CONCURRENTLY`.

### 5.3 Chọn Shard Key gây Hot Shard (dồn tải vào 1 máy)

- **Triệu chứng:** Cụm có 8 shard nhưng Shard 7 lúc nào cũng 95% CPU và nghẽn connection pool, trong khi 7 shard còn lại chỉ dùng 10% tài nguyên.
- **Nguyên nhân:** Chọn Shard Key tăng đơn điệu theo thời gian (`created_at`) làm mọi `INSERT` đổ dồn vào shard hiện tại, hoặc chọn `merchant_id` khi sàn có vài thương hiệu siêu lớn chiếm phần lớn đơn hàng.
- **Cách phát hiện:** Biểu đồ CPU, IOPS và QPS tách riêng theo từng shard bị lệch trên 3×.
- **Cách sửa:** Chọn Shard Key có phân bố đều (`customer_id`), hoặc dùng chiến lược kết hợp Directory-based để cô lập riêng các tenant siêu lớn ra cụm shard riêng.

### 5.4 Thiếu Fencing ở cụm nguồn khi Cutover Resharding

- **Triệu chứng:** Sau khi hoàn tất dời Logical Shard `#377` sang cụm mới, một số khách hàng báo cáo đơn hàng đặt đúng vào phút chuyển đổi bỗng dưng biến mất không dấu vết.
- **Nguyên nhân:** Một pod ứng dụng (hoặc một Router) bị trễ cập nhật bảng ánh xạ, vẫn tiếp tục gửi `INSERT` cho `#377` vào cụm cũ trong khi cụm cũ vẫn đang mở ghi.
- **Cách phát hiện:** Kiểm tra số dòng phát sinh thêm trên bảng cũ ở cụm nguồn sau mốc thời gian cutover.
- **Cách sửa:** Luôn thực hiện **hai lớp bảo vệ** khi cutover: (1) fence cứng cụm nguồn bằng cách chuyển shard `#377` sang chỉ đọc / thu quyền ghi trước khi đổi ánh xạ, và (2) đọc bảng ánh xạ có số phiên bản (*epoch/version*) từ kho đồng thuận (etcd).

:::pitfall Khoá chính trên bảng Partition KHÔNG đảm bảo `id` duy nhất toàn bảng
Trên bảng `orders` phân vùng theo `created_at`, PostgreSQL buộc bạn khai báo `PRIMARY KEY (id, created_at)`. Điều này có nghĩa hai dòng cùng `id = 5001` nhưng nằm ở tháng 11 và tháng 12 là **hoàn toàn hợp lệ** về mặt database, và mọi bảng con muốn đặt khoá ngoại trỏ tới `orders` cũng phải tham chiếu đủ cả cặp `(id, created_at)`. Luôn sinh `id` từ một sequence/UUID/Snowflake dùng chung duy nhất để đảm bảo không trùng ở tầng sinh mã.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Sharding là quyết định kiến trúc **một chiều** rất khó quay đầu. Trước khi quyết định xé database ra nhiều máy, hãy so sánh rõ từng tầng giải pháp:

| Giải pháp | Mở rộng Ghi? | ACID & JOIN | Độ phức tạp vận hành | Khi nào phù hợp |
|---|---|---|---|---|
| **Declarative Partitioning** (1 cụm) | Không (vẫn 1 Primary) | Gần như đầy đủ (trừ Global Unique) | Trung bình (job tạo/xoá partition) | Bảng > vài trăm triệu dòng, có trục thời gian, cần xoá dữ liệu cũ rẻ |
| **App-level Sharding** (code tự route) | Có (tuyến tính theo số node) | Chỉ trong 1 shard (nhờ co-location) | Rất cao (tự làm resharding, router, backup đa cụm) | Quy mô rất lớn, team hạ tầng mạnh, cần kiểm soát tối đa chi phí |
| **Citus (PG) / Vitess (MySQL)** | Có | Cục bộ theo co-location; hỗ trợ hạn chế chéo shard | Cao (quản trị thêm tầng coordinator/proxy) | Cần mở rộng PostgreSQL/MySQL ngang mà có sẵn công cụ resharding |
| **Distributed SQL** (CockroachDB, YugabyteDB) | Có | ACID phân tán toàn cục (dùng Raft/consensus) | Trung bình–Cao | Cần giao dịch ACID xuyên vùng, chấp nhận độ trễ ghi cao hơn PG gốc |
| **NoSQL phân tán** (DynamoDB, Cassandra) | Có (rất dễ mở rộng) | Không có JOIN / ACID phức tạp | Thấp (managed) | Truy vấn đơn giản theo khoá, ghi khối lượng cực lớn (xem [SQL vs NoSQL](database-sql-vs-nosql)) |

**Khi nào CHƯA nên dùng Sharding (6 bước rẻ hơn phải làm trước):**
Một máy chủ PostgreSQL hiện đại (64–128 vCPU, NVMe SSD, vài trăm GB RAM) xử lý thoải mái hàng chục nghìn TPS nếu được tối ưu đúng. Đừng bao giờ shard trước khi bạn đã đi qua hết: (1) tối ưu câu SQL & B-Tree/Partial Index, (2) đẩy truy vấn đọc sang Read Replica, (3) đặt Redis Cache cho dữ liệu nóng, (4) dùng Partitioning cho bảng chuỗi thời gian, (5) đẩy báo cáo nặng qua CDC sang kho phân tích riêng, và (6) tách dữ liệu theo ranh giới dịch vụ (*functional partitioning* — tách DB `users` riêng khỏi DB `orders`) cùng scale-up phần cứng.

**Khi nào KHÔNG nên dùng Partitioning:**
Bảng mới có vài triệu tới vài chục triệu dòng (nằm gọn trên 1 cây B-Tree 3–4 tầng), hoặc mọi truy vấn cốt lõi đều không có điều kiện lọc theo bất kỳ cột phân vùng tự nhiên nào.

Cây quyết định nhanh khi database có dấu hiệu quá tải:

```text
Nút thắt thật (đo bằng metric) của hệ thống là gì?
  |-- Đọc chậm / CPU cao vì SELECT -> Index -> Read Replica -> Cache
  |-- Báo cáo làm nghẽn OLTP       -> Đẩy CDC sang Data Warehouse
  |-- Bảng tỉ dòng, DELETE cũ chậm -> Declarative Partitioning
  +-- Ghi chạm trần máy Primary lớn nhất (đã làm hết 3 bước trên)?
        |-- Cần JOIN/co-location   -> Sharding (Citus / Vitess)
        +-- Truy vấn đơn giản key  -> Cân nhắc NoSQL phân tán
```

## 7. Vận hành production

Vận hành bảng Partition hay cụm Shard đòi hỏi giám sát chủ động để chặn sự cố xảy ra đúng nửa đêm giao tháng hoặc trong đợt flash sale.

### 7.1 Câu SQL chẩn đoán và bộ ngưỡng Alert

Chạy job giám sát định kỳ để chắc chắn `pg_partman` đang khoẻ và không có dữ liệu lạc rơi vào bảng `DEFAULT`:

```sql
-- 1. Kiểm tra danh sách partition con và dung lượng từng tháng
SELECT child.relname AS partition_name,
       pg_size_pretty(pg_total_relation_size(child.oid)) AS total_size
FROM pg_inherits i
JOIN pg_class parent ON parent.oid = i.inhparent
JOIN pg_class child  ON child.oid  = i.inhrelid
WHERE parent.relname = 'order_events'
ORDER BY child.relname DESC
LIMIT 12;

-- 2. Kiểm tra dữ liệu lạc trong partition DEFAULT (nếu có dùng DEFAULT)
SELECT count(*) AS orphan_rows FROM order_events_default;
```

| Metric cần giám sát | Ngưỡng Warning / Critical (gợi ý) | Hành động ngay |
|---|---|---|
| Số partition tương lai đã tạo sẵn | Warn `< 2` · Crit `< 1` | Kiểm tra ngay job `pg_cron` / `pg_partman` trước khi sang tháng mới |
| Số dòng trong partition `DEFAULT` | Warn `> 0` · Crit `> 1.000` | Kiểm tra bug timestamp sai (năm 1970/2099) và di chuyển dòng về đúng bảng con |
| Độ lệch CPU / IOPS giữa các Shard | Max/Avg `> 2.5x` kéo dài 15 phút | Xác định tenant/key gây Hot Shard để cân nhắc tách shard |
| Tỉ lệ truy vấn Scatter-Gather | `> 5%` tổng QPS OLTP | Rà soát query thiếu Shard Key, chuyển báo cáo sang kho phân tích |

### 7.2 Case study: Chuyển bảng 18 tỉ dòng sang Partition không downtime

PostgreSQL **không** hỗ trợ lệnh `ALTER TABLE` biến một bảng thường đang chạy thành bảng phân vùng tại chỗ. Dưới đây là lộ trình **Expand → Migrate → Contract** thực chiến *(số liệu minh hoạ)* mà đội ShopNow dùng để chuyển bảng `order_events` 18 tỉ dòng mà không mất một giây phục vụ nào (xem thêm bài [Migration schema không downtime](database-zero-downtime-migration)):

```text
 Ngày 1   Tạo order_events_v2 (PARTITION BY RANGE created_at)
 Ngày 1   Deploy App ghi song song bảng cũ & v2 (dual-write)
 Ngày 2-6 Worker backfill theo lô 10.000 id, giảm tốc nếu lag > 2s
 Ngày 7   Đối soát số dòng & checksum từng tháng giữa bảng cũ và v2
 Ngày 8   Bật feature flag chuyển đọc sang v2, soi p99 latency & lỗi
 Ngày 10  Ngừng ghi cũ; đổi tên v2 -> order_events (1 tx ngắn);
          giữ bảng cũ 2 tuần làm đường lùi rồi DROP
 Kết quả  Job dọn dữ liệu giảm từ 4 giờ DELETE/đêm xuống 50 ms DROP!
```

## 8. Checklist khi Review PR thiết kế Partition hoặc Sharding

Dùng 6 câu hỏi này mỗi khi team đề xuất phân vùng bảng lớn hoặc thiết kế dịch vụ đa shard:

- **Đã đo chứng minh thật sự cần Partition/Shard chưa?** Với Sharding, xác nhận đã loại trừ hết các bước rẻ hơn (index, replica, cache, tách dịch vụ, scale-up dọc).
- **Mọi câu `@Query` / SQL chính trên bảng Partition đều mang điều kiện trực tiếp trên Partition Key chưa?** Đảm bảo không bọc hàm (`date_trunc`, `::date`) lên cột partition key và đã đính kèm `EXPLAIN ANALYZE` thấy `Subplans Removed`.
- **Khoá chính, ràng buộc `UNIQUE` và khoá ngoại đã chứa Partition Key chưa?** Xác nhận cách sinh `id` không bị trùng giữa các tháng.
- **Job tạo trước partition tương lai và chính sách dọn partition cũ đã có alert chưa?** Không merge bảng Range Partition mà chưa có `pg_partman` (hoặc job tự động) kèm cảnh báo.
- **Shard Key có khả năng tạo Hot Shard hay làm đa số query bị Scatter-Gather không?** Kiểm tra danh sách 5 truy vấn nóng nhất và chiến lược co-location của các bảng con.
- **Kế hoạch Resharding có dùng Logical Shard (không chia dư trực tiếp theo số máy) và có Fencing cụm nguồn chưa?**

## 9. Góc phỏng vấn

:::interview "Bảng `orders` 2 tỉ dòng đang chậm và job xoá dữ liệu cũ gây lag nặng: bạn partition thế nào và quản lý partition cũ ra sao?"
Trả lời đi từ chọn chiến lược, cơ chế Pruning tới vòng đời dữ liệu:

- **Chọn kiểu Partition:** Dùng **Declarative Range Partitioning theo `created_at` (mỗi tháng 1 bảng con)** vì truy vấn chính lọc theo khoảng thời gian gần đây và chính sách lưu trữ xoá dữ liệu theo tuổi (Hash partition trộn lẫn dữ liệu cũ/mới nên không giúp xoá dữ liệu cũ).
- **Cấu trúc và ràng buộc:** PostgreSQL không có Global Index nên mọi bảng con có index riêng, giúp B-Tree của tháng hiện tại nhỏ gọn vừa RAM; đổi lại **`PRIMARY KEY` phải là `(id, created_at)`** (sinh `id` bằng sequence chung hoặc `UUIDv7`/Snowflake để tránh trùng giữa các tháng).
- **Partition Pruning:** Planner tự loại bỏ các bảng con ngoài khoảng thời gian (lúc lập plan với hằng số, hoặc lúc chạy với tham số từ PG 11+ — kiểm chứng bằng `Subplans Removed` trong `EXPLAIN ANALYZE`). Tuyệt đối không bọc hàm lên `created_at` trong `WHERE`.
- **Quản lý vòng đời:** Dùng `pg_partman` tự tạo trước 3 tháng và cảnh báo nếu bảng tương lai `< 2`. Khi hết hạn, chạy `ALTER TABLE ... DETACH PARTITION ... CONCURRENTLY` (PG 14+, ngoài transaction, không có `DEFAULT`) rồi backup ra S3 và `DROP TABLE` tức thì — không sinh dead tuple hay bão WAL như `DELETE`.

**Follow-up hay gặp:**
- *"Khi bảng đã partition theo `created_at`, làm sao tra nhanh một đơn hàng chỉ biết `order_id` mà không phải quét cả 36 partition?"* → Dùng ID có nhúng timestamp (`UUIDv7` hoặc Snowflake) để tầng ứng dụng trích ngay khoảng thời gian gắn vào `WHERE created_at >= ...`, hoặc truyền kèm `created_at` trong bảng tham chiếu / bảng tra cứu nhỏ `order_id -> created_at`.
- *"Làm sao chuyển một bảng 2 tỉ dòng đang chạy production sang bảng partition mà không downtime?"* → PostgreSQL không hỗ trợ `ALTER TABLE` tại chỗ; phải dùng mô hình Expand/Contract: tạo bảng mới đã partition, dual-write (hoặc CDC), backfill theo lô điều tốc theo replica lag, đối soát, chuyển đọc rồi đổi tên trong transaction ngắn.

**Bị trừ điểm:** Chọn Hash Partition theo `customer_id` nhưng vẫn kỳ vọng xoá dữ liệu cũ nhanh, quên rằng `PRIMARY KEY` phải chứa Partition Key, hoặc truy vấn thiếu Partition Key mà vẫn nghĩ bảng partition tự nhanh hơn.
:::

:::interview "Khi nào cần Sharding? Chọn Shard Key, xử lý truy vấn chéo shard và Resharding không downtime thế nào?"
- **Khi nào mới shard:** Sharding là **bước cuối cùng** khi tải **ghi** đã vượt trần máy Primary lớn nhất sau khi bạn đã tối ưu index/query, dùng Read Replica, Redis cache, Partitioning và tách kho phân tích riêng.
- **Chọn Shard Key:** Phải xuất hiện trong đa số truy vấn đọc/ghi cốt lõi, có phân bố đều (high cardinality, tránh Hot Shard — tuyệt đối không shard theo `created_at` cho dữ liệu ghi nhiều), và cho phép **co-location** các bảng liên quan (như `orders` + `order_lines` cùng theo `customer_id`) để giữ JOIN và transaction ACID cục bộ trong 1 shard.
- **Truy vấn chéo shard & mất tính năng toàn cục:** Tra theo `order_id` khi shard theo `customer_id` thì nhúng mã Logical Shard vào ID hoặc giữ bảng tra cứu có cache; báo cáo toàn hệ thống đẩy qua CDC sang Data Warehouse thay vì chạy Scatter-Gather trên cụm OLTP; transaction chéo shard thiết kế lại bằng Saga thay vì 2PC; `id` toàn cục dùng Snowflake hoặc `UUIDv7`.
- **Resharding trực tuyến:** Không bao giờ dùng `hash(key) % số_máy`. Dùng **Logical Shard** (vd 1.024 shard logic ánh xạ sang 4 cụm máy) hoặc Consistent Hashing. Dời shard bằng 7 bước: snapshot + logical replication → bắt kịp lag → đối soát checksum → **chặn ghi + fence chỉ đọc ở cụm nguồn** → đổi bảng ánh xạ đồng loạt trên mọi Router → mở ghi ở cụm mới → dọn bản cũ.

**Follow-up hay gặp:**
- *"Vì sao không dùng `hash(customer_id) % 4` trực tiếp trên 4 máy?"* → Khi nâng lên 8 máy thành `% 8`, khoảng 7/8 (~87,5%) tổng dữ liệu bị thay đổi kết quả chia dư và phải di chuyển lại gần như toàn bộ hệ thống. Dùng 1.024 Logical Shard giúp giữ nguyên hàm băm và chỉ di chuyển nguyên khối một số shard logic sang máy mới.
- *"Nếu sau khi đổi ánh xạ cutover, một Router dùng cache cũ vẫn gửi lệnh ghi vào cụm cũ thì sao?"* → Dữ liệu ghi lạc đó sẽ bị mất âm thầm vì không còn ai đọc ở cụm cũ nữa. Phải luôn **fence cứng ở cụm nguồn** (chuyển shard đang dời sang chế độ read-only / thu quyền ghi trước cutover) và gắn số phiên bản cho bảng ánh xạ.

**Bị trừ điểm:** Đề xuất shard theo thời gian tạo cho bảng ghi nhiều, đề xuất shard ngay khi bảng mới vài chục triệu dòng, hoặc không nêu được cách xử lý truy vấn thiếu Shard Key và resharding.
:::

## Key takeaways

- Declarative Partitioning chia 1 bảng lớn thành nhiều bảng con trong cùng database; Sharding chia dữ liệu ra nhiều cụm máy độc lập để mở rộng tải ghi.
- Range Partition theo thời gian giữ index tháng hiện tại vừa RAM và biến việc xoá dữ liệu cũ thành `DETACH CONCURRENTLY` + `DROP TABLE` tức thì, không bloat.
- Partition Pruning chỉ chạy khi `WHERE` lọc trực tiếp trên Partition Key (không bọc hàm); `PRIMARY KEY` và `UNIQUE` bắt buộc phải chứa Partition Key.
- Shard Key tốt có mặt ở đa số truy vấn chính, phân bố đều tránh Hot Shard (không dùng `created_at`), và co-locate dữ liệu liên quan vào cùng 1 shard.
- Tránh `hash(key) % số_máy`; dùng Logical Shard (hoặc Consistent Hashing) và bắt buộc fence chỉ đọc ở cụm nguồn khi cutover Resharding trực tuyến.
- Sharding là bước cuối cùng sau khi đã tối ưu SQL/Index, Read Replica, Cache, Partitioning và đưa báo cáo phân tích sang kho dữ liệu riêng.
