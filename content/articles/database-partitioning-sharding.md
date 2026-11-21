---
id: art-database-partitioning-sharding
slug: database-partitioning-sharding
title: "Partitioning và sharding: chia bảng tỉ dòng, chọn shard key và truy vấn chéo shard"
summary: "Khi một bảng hay một máy database không còn đủ: partitioning trong PostgreSQL (range, list, hash, partition pruning, xoá dữ liệu cũ), sharding ra nhiều máy, chọn shard key, truy vấn chéo shard và resharding."
topic: database
subtopic: "Scaling"
level: expert
readTimeMin: 29
tags: [partitioning, sharding, partition-pruning, shard-key, resharding, citus, postgresql]
updatedAt: 2026-11-13
relatedQuestions: [q-database-31, q-database-32]
relatedArticles: [database-index-advanced, database-replication, database-sql-vs-nosql, system-design-id-generation]
---

Bảng `orders` tăng 3 triệu dòng mỗi ngày; sau hai năm nó có hơn 2 tỉ dòng, index không còn vừa RAM, VACUUM chạy hàng giờ, xoá dữ liệu cũ làm database ì ạch cả đêm. Đến một lúc nào đó, cả một máy primary cũng không gánh nổi lượng ghi. **Partitioning** chia một bảng lớn thành nhiều bảng nhỏ trong cùng database; **sharding** chia dữ liệu ra nhiều máy database. Hai kỹ thuật nghe giống nhau nhưng giải quyết hai vấn đề khác nhau và có cái giá rất khác nhau. Senior+ phải biết khi nào cần cái nào, và quan trọng hơn: khi nào **chưa** cần.

## 1. Tổng quan: partitioning và sharding là gì và tại sao cần

Mục này trả lời: mỗi kỹ thuật giải quyết giới hạn nào, chúng khác nhau ở đâu, và cái giá của mỗi cái.

### 1.1 Vấn đề cần giải quyết

**ShopNow** sau ba năm tăng trưởng:

- `orders` có 2,1 tỉ dòng, `order_events` có 18 tỉ dòng (số liệu minh hoạ). Index của `orders` lớn hơn RAM của máy database; truy vấn "đơn của tôi" lúc nhanh lúc chậm tuỳ index có nằm trong cache không.
- Quy định chỉ giữ sự kiện 18 tháng. Job `DELETE FROM order_events WHERE created_at < ...` chạy mỗi đêm, xoá hàng trăm triệu dòng, sinh khối lượng WAL khổng lồ làm replica trễ hàng chục phút và để lại bảng đầy dead tuple.
- Đợt sale lớn, lượng ghi vào primary chạm giới hạn CPU và disk của máy lớn nhất mà nhà cung cấp cloud cho thuê. Replica giúp được việc đọc, không giúp được việc ghi.

### 1.2 Partitioning và sharding là gì

**Partitioning** (phân vùng) chia một bảng logic thành nhiều **partition** vật lý **trong cùng một database**, theo giá trị của một cột (**partition key**). Ứng dụng vẫn truy vấn bảng `orders` như bình thường; database tự định tuyến tới partition phù hợp và bỏ qua các partition không liên quan (**partition pruning**).

**Sharding** chia dữ liệu ra **nhiều database độc lập** (shard), mỗi shard chạy trên máy riêng, theo một **shard key**. Mỗi shard chỉ chứa một phần dữ liệu và nhận một phần lượng ghi. Cần một tầng **định tuyến** (trong ứng dụng, hoặc một hệ thống như Citus, Vitess) để biết dữ liệu nào nằm ở shard nào.

Hình dung kho lưu trữ hồ sơ của một công ty. Partitioning là chia một kho thành nhiều ngăn theo năm: tìm hồ sơ 2026 chỉ mở ngăn 2026; huỷ hồ sơ quá hạn là bỏ cả ngăn 2023 đi, không phải lục từng tờ. Sharding là mở thêm nhiều kho ở nhiều toà nhà, mỗi kho giữ hồ sơ của một nhóm khách hàng: nhiều người làm việc song song được, nhưng câu hỏi "tổng số hồ sơ của mọi khách hàng" phải hỏi tất cả các kho rồi cộng lại. Phép so sánh dừng ở chỗ: dời một nhóm khách hàng từ kho này sang kho khác (resharding) trong lúc mọi người vẫn đang làm việc là việc rất khó.

```text
 Partitioning (một database):
   orders  ->  orders_2026_10 | orders_2026_11 | orders_2026_12 ...   (theo created_at)

 Sharding (nhiều database):
   router: customer_id -> shard
   shard 0: khách 0..   (máy A)     shard 1: khách ...  (máy B)     shard 2 ... (máy C)
   mỗi shard có thể tự partition và tự có replica
```

### 1.3 Dùng để làm gì

**Partitioning:**

- **Xoá dữ liệu cũ rẻ**: `DROP`/`DETACH` cả partition thay vì `DELETE` hàng trăm triệu dòng.
- **Truy vấn theo thời gian nhanh hơn**: chỉ quét partition liên quan.
- **Bảo trì từng phần**: VACUUM, tạo index, dời sang disk rẻ hơn theo từng partition.

**Sharding:**

- **Mở rộng ghi** vượt khả năng một máy.
- **Giới hạn kích thước dữ liệu mỗi máy** để sao lưu, phục hồi, thay thế node nhanh hơn.
- **Cô lập tải**: một nhóm khách hàng lớn có thể ở shard riêng.

### 1.4 Vì sao chọn cái nào (và khi nào chưa cần)

| | Partitioning | Sharding |
|---|---|---|
| Giải quyết | Bảng quá lớn, xoá dữ liệu cũ, bảo trì | Một máy không đủ sức ghi hoặc chứa |
| Phạm vi | Một database | Nhiều database |
| Transaction, JOIN, ràng buộc | Gần như như bình thường | Trong một shard thì bình thường; chéo shard thì khó hoặc không có |
| Độ phức tạp vận hành | Vừa (tạo, xoá partition định kỳ) | Cao (định tuyến, resharding, sao lưu nhiều cụm, truy vấn chéo) |
| Mức độ đảo ngược | Dễ | Rất khó |

**Khi nào chưa cần sharding:** gần như luôn có những bước rẻ hơn: tối ưu truy vấn và index, partitioning, replica cho đọc, cache, đưa phân tích sang kho riêng, tách dữ liệu theo service, nâng cấp máy. Sharding là quyết định không quay lại được; chỉ làm khi có số liệu cho thấy những cách trên không đủ.

**Khi nào không nên partition:** bảng chỉ vài chục triệu dòng, truy vấn không có điều kiện trên partition key (mọi truy vấn phải quét mọi partition, chậm hơn bảng thường).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Index nâng cao](database-index-advanced) và [Replication](database-replication).

- **Mục 2**: thuật ngữ (partition key, pruning, shard key, co-location, scatter-gather...).
- **Mục 3**: partition pruning hoạt động ra sao; các kiểu partition; router định tuyến truy vấn tới shard; truy vấn chéo shard; resharding.
- **Mục 4**: partition `order_events` theo tháng, chọn shard key cho ShopNow.
- **Mục 5–6**: các bẫy; cây quyết định.
- **Mục 7**: vận hành và case study chuyển sang bảng partition.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được bảng partition cho dữ liệu chuỗi thời gian, chọn được shard key có lý do, và giải thích được cái giá của truy vấn chéo shard.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Partition key** | Cột quyết định dòng nằm ở partition nào | `created_at` |
| **Range / list / hash partitioning** | Chia theo khoảng / danh sách giá trị / giá trị băm | Theo tháng / theo quốc gia / băm `customer_id` |
| **Partition pruning** | Planner (hoặc executor) loại các partition không thể chứa dòng thoả điều kiện | Chỉ quét `orders_2026_11` |
| **Default partition** | Partition nhận dòng không khớp partition nào | Bắt dữ liệu "lạc" |
| **Shard key** | Cột quyết định dòng nằm ở shard nào | `customer_id` |
| **Router** | Thành phần biết shard key nào nằm ở shard nào | Thư viện trong ứng dụng, Citus coordinator |
| **Co-location** | Dữ liệu liên quan nằm cùng shard để JOIN, transaction trong một shard | `orders` và `order_lines` cùng theo `customer_id` |
| **Scatter-gather** | Gửi truy vấn tới mọi shard rồi gộp kết quả | "Doanh thu toàn hệ thống hôm nay" |
| **Hot shard** | Shard nhận tải lớn bất thường | Shard chứa một nhà bán hàng cực lớn |
| **Logical shard** | Nhiều shard logic được gán vào ít máy vật lý; dời shard logic khi thêm máy | 1.024 shard logic trên 4 máy |
| **Resharding** | Phân chia lại dữ liệu khi thêm/bớt shard | Từ 4 lên 8 máy |

**Mô hình tư duy:** cả partitioning và sharding đều đặt cược vào câu hỏi "**hầu hết truy vấn có chứa key không**". Truy vấn chứa key thì nhanh hơn bao giờ hết (chỉ chạm một partition, một shard); truy vấn không chứa key thì chậm hơn bao giờ hết (chạm tất cả). Chọn key là chọn truy vấn nào sẽ được ưu tiên.

## 3. Cơ chế hoạt động

Mục này đi từ partitioning trong một database tới sharding ra nhiều máy.

### 3.1 Partition pruning

`order_events` được partition theo tháng của `created_at`. Truy vấn sự kiện của một đơn trong tháng 11:

```flow
title: Partition pruning: chỉ quét partition tháng 11
actors: App, Planner, events_2026_11, events_2026_10 và cũ hơn
App -> Planner: SELECT ... FROM order_events WHERE order_id = 5001 AND created_at >= '2026-11-01' | Truy vấn có điều kiện trên partition key created_at.
Planner -> Planner: so điều kiện với khoảng của từng partition | Planner biết mỗi partition chứa khoảng thời gian nào.
note events_2026_10 và cũ hơn: bị loại khỏi plan, không đọc page nào | Partition tháng 10 trở về trước không thể có dòng thoả điều kiện.
Planner -> events_2026_11: Index Scan (order_id) | Chỉ partition tháng 11 (và tháng 12 nếu đã có) được đưa vào plan.
events_2026_11 --> App: 8 sự kiện | Index của một partition nhỏ hơn nhiều so với index của cả bảng, dễ nằm trọn trong RAM.
note: Bỏ điều kiện created_at thì không có gì để loại: plan phải quét index của cả 36 partition, chậm hơn một bảng thường
```

Pruning diễn ra lúc lập plan khi giá trị là hằng số, và từ PostgreSQL 11 còn diễn ra **lúc chạy** khi giá trị là tham số (prepared statement) hoặc đến từ bảng khác.

Bảng partition trong PostgreSQL (partitioning khai báo, từ bản 10) là một **bảng cha không chứa dữ liệu** cùng các partition là bảng thật. Các thao tác đi qua bảng cha như sau:

1. **`INSERT`:** database tính khoá partition của dòng mới, tìm partition có khoảng chứa giá trị đó (*tuple routing*) và chèn vào. Không partition nào khớp và không có partition `DEFAULT`: lỗi `no partition of relation "order_events" found for row`.
2. **`SELECT`:** planner loại các partition không thể chứa dòng thoả điều kiện. Loại lúc lập plan thì partition không xuất hiện trong `EXPLAIN`; loại lúc chạy thì `EXPLAIN ANALYZE` ghi `Subplans Removed: N` hoặc node có nhãn `(never executed)`.
3. **`UPDATE` đổi khoá partition** (từ PostgreSQL 11): dòng được **xoá** khỏi partition cũ và **chèn** vào partition mới. Hệ quả là một transaction đồng thời đang cập nhật dòng đó ở Read Committed sẽ nhận lỗi thay vì đi theo phiên bản mới, vì dòng đã "chuyển nhà".
4. **JOIN và tổng hợp:** mặc định database xử lý kết quả của các partition như một tập lớn. Bật `enable_partitionwise_join` và `enable_partitionwise_aggregate` (mặc định tắt vì tăng chi phí lập plan) cho phép JOIN hai bảng partition theo cùng khoá **theo từng cặp partition**, hoặc tính `GROUP BY` riêng từng partition rồi gộp.

Điều kiện cho pruning: biểu thức trong `WHERE` phải so sánh trực tiếp khoá partition với giá trị (`created_at >= $1`). Bọc khoá trong hàm (`date_trunc('month', created_at) = ...`) hay so sánh với một hàm không ổn định trong lúc lập plan có thể khiến planner không loại được partition.

### 3.2 Các kiểu partitioning và ràng buộc

| Kiểu | Chia theo | Hợp với | Lưu ý |
|---|---|---|---|
| **Range** | Khoảng giá trị (thường là thời gian) | Dữ liệu chuỗi thời gian, xoá theo tuổi | Phải tạo partition tương lai trước |
| **List** | Danh sách giá trị | Quốc gia, khu vực, loại khách | Giá trị mới cần partition mới hoặc default |
| **Hash** | Băm giá trị | Chia đều khi không có trục thời gian | Không xoá được theo nhóm có ý nghĩa |

Một số ràng buộc của partitioning trong PostgreSQL:

- **Khoá chính và `UNIQUE` phải chứa partition key**: database chỉ đảm bảo duy nhất **trong từng partition**. `orders` partition theo `created_at` thì khoá chính phải là `(id, created_at)`.
- Index tạo trên bảng cha được tạo cho mọi partition (PostgreSQL 11+).
- Quá nhiều partition (hàng nghìn) làm lập plan chậm và tốn bộ nhớ; giữ ở mức hàng chục đến vài trăm.

- **Không có index toàn cục**: mỗi partition có index riêng. Tìm theo cột không thuộc khoá partition (`WHERE order_id = 5001` không kèm thời gian) phải tra index của **từng** partition.
- **Gắn và tách partition** có chi phí khoá khác nhau. `ATTACH PARTITION` (PostgreSQL 12+) chỉ cần khoá nhẹ trên bảng cha, nhưng phải **quét bảng được gắn** để chắc mọi dòng nằm trong khoảng khai báo, trừ khi bảng đó đã có ràng buộc `CHECK` tương đương đã được validate. `DETACH PARTITION ... CONCURRENTLY` (PostgreSQL 14+) tách mà không chặn truy vấn đang chạy trên bảng cha, nhưng không dùng được trong transaction và không dùng được khi có partition `DEFAULT`.
- **Partition nhiều cấp**: một partition có thể tự chia tiếp (tháng, rồi hash theo `order_id` trong mỗi tháng). Chỉ dùng khi một cấp không đủ; mỗi cấp làm vận hành phức tạp thêm.

### 3.3 Sharding: router định tuyến truy vấn

ShopNow shard dữ liệu đơn hàng theo `customer_id` ra bốn cụm database. Router băm `customer_id` để biết shard:

```flow
title: Truy vấn một shard và truy vấn chéo shard
actors: OrderService, Router, Shard 2, Các shard khác
OrderService -> Router: đơn của khách 42 | Truy vấn chứa shard key.
Router -> Router: hash(42) mod 1024 = shard logic 377 -> cụm 2 | Bảng ánh xạ shard logic sang cụm vật lý.
Router -> Shard 2: SELECT ... WHERE customer_id = 42 | Chỉ một shard làm việc; JOIN orders với order_lines diễn ra trong shard nhờ co-location.
Shard 2 --> OrderService: 30 đơn | Nhanh như một database nhỏ.
OrderService -> Router: doanh thu toàn hệ thống hôm nay | Truy vấn không chứa shard key.
Router -> Các shard khác: gửi truy vấn tới cả 4 cụm (scatter) | Mọi shard phải làm việc; shard chậm nhất quyết định tốc độ.
Các shard khác --> Router: 4 kết quả từng phần | Router gộp (gather): cộng tổng, sắp xếp, cắt LIMIT.
note: Truy vấn chéo shard tốn tài nguyên trên mọi máy; thường đưa sang kho phân tích riêng thay vì chạy trên các shard
```

**Router đặt ở đâu.** Có ba vị trí, mỗi vị trí một đánh đổi:

| Vị trí | Ví dụ | Ưu | Nhược |
|---|---|---|---|
| Thư viện trong ứng dụng | Code tự chọn `DataSource`, ShardingSphere-JDBC | Không thêm bước mạng | Mọi service, mọi ngôn ngữ phải có cùng logic định tuyến |
| Proxy riêng | Vitess (vtgate), ShardingSphere-Proxy | Ứng dụng thấy một database duy nhất | Thêm một tầng cần vận hành và mở rộng |
| Ngay trong database | Citus (coordinator), CockroachDB, YugabyteDB | Truy vấn SQL gần như bình thường, kể cả chéo shard | Gắn chặt với một sản phẩm cụ thể |

**Bảng ánh xạ shard logic → cụm vật lý** là dữ liệu sống: nó thay đổi khi resharding. Router phải đọc nó từ một nguồn nhất quán (etcd, bảng cấu hình có phiên bản) và mọi router phải chuyển sang ánh xạ mới **cùng lúc** với việc chặn ghi trên shard đang dời (mục 3.5); một router dùng ánh xạ cũ sẽ ghi vào cụm cũ sau khi dữ liệu đã chuyển đi.

**Sinh khoá duy nhất toàn cục.** Sequence của mỗi shard độc lập, nên hai shard có thể sinh cùng `id = 1001`. Các cách hay dùng:

1. **ID kiểu Snowflake** (64 bit): 41 bit thời gian tính bằng mili giây từ một mốc, 10 bit mã máy sinh, 12 bit số thứ tự trong cùng mili giây. Tăng dần theo thời gian (tốt cho B-Tree), sinh tại chỗ không cần phối hợp. Phụ thuộc đồng hồ: đồng hồ máy chạy lùi có thể sinh trùng nếu không xử lý.
2. **UUIDv7** (128 bit): 48 bit đầu là thời gian, phần còn lại ngẫu nhiên; chuẩn hoá trong RFC 9562, PostgreSQL 18 có hàm `uuidv7()`. Không cần cấu hình mã máy, đổi lại khoá dài gấp đôi.
3. **Nhúng mã shard vào ID**: vài bit của `order_id` mang số shard logic, nên từ mã đơn suy ra ngay shard, giải quyết vấn đề "tìm đơn theo mã" ở mục 3.4.

### 3.4 Những gì trở nên khó sau khi shard

1. **Truy vấn không có shard key**: scatter-gather tới mọi shard. Tìm đơn theo mã đơn (`order_id`) khi shard theo `customer_id` cần một bảng tra `order_id → customer_id` hoặc mã đơn có nhúng thông tin shard.
2. **Duy nhất toàn cục**: `UNIQUE(email)` chỉ đúng trong một shard. Cần một dịch vụ hoặc bảng riêng đảm bảo duy nhất, hoặc shard theo chính cột đó.
3. **Transaction chéo shard**: chuyển tiền giữa hai khách ở hai shard không còn là một transaction. Dùng two-phase commit (phức tạp, chậm, có rủi ro treo) hoặc thiết kế lại thành saga (chủ đề System Design).
4. **Khoá ngoại chéo shard**: không có; tính toàn vẹn phải giữ ở ứng dụng.
5. **Hot shard**: một khách hàng hoặc nhà bán hàng cực lớn dồn tải vào một shard.

### 3.5 Resharding

Khi bốn cụm không còn đủ, phải chia lại dữ liệu. Nếu router dùng `hash(key) mod 4` và đổi thành `mod 8`, gần như **mọi** khoá đổi shard. Hai cách tránh:

- **Shard logic**: chia sẵn thành nhiều shard logic (ví dụ 1.024), gán vào ít cụm vật lý. Thêm cụm thì **dời nguyên** một số shard logic sang cụm mới; ánh xạ khoá → shard logic không đổi.
- **Consistent hashing**: thêm node chỉ làm một phần nhỏ khoá đổi chỗ.

Dời một shard logic giữa hai cụm khi hệ thống đang chạy thường theo các bước: sao chép dữ liệu (logical replication hoặc công cụ chuyên dụng), bắt kịp thay đổi, chặn ghi ngắn cho shard đó, đổi ánh xạ trong router, mở lại ghi, dọn dữ liệu cũ. Các hệ thống như Citus (PostgreSQL) và Vitess (MySQL) tự động hoá phần lớn quy trình này.

Chi tiết từng bước và điều có thể sai:

1. **Sao chép ban đầu:** chép snapshot dữ liệu của shard logic 377 từ cụm 2 sang cụm 5, đồng thời ghi lại vị trí bắt đầu (LSN của replication slot) để không bỏ sót thay đổi xảy ra trong lúc chép. Bước này dài (giờ) nhưng không ảnh hưởng người dùng, chỉ tốn tài nguyên của cụm nguồn.
2. **Bắt kịp:** áp các thay đổi từ vị trí đã ghi nhận cho tới khi độ trễ chỉ còn vài giây.
3. **Kiểm tra khớp:** so số dòng và checksum theo từng khoảng khoá giữa hai bên. Lệch thì dừng và tìm nguyên nhân (thường do bảng thiếu khoá chính làm logical replication cập nhật sai dòng).
4. **Chặn ghi** cho shard 377 (router trả lỗi tạm thời hoặc giữ request vài giây), chờ độ trễ về 0.
5. **Đổi ánh xạ** 377 → cụm 5 trên mọi router; xác nhận mọi router đã nhận ánh xạ mới.
6. **Mở lại ghi.** Thời gian chặn ghi ở bước 4–6 thường tính bằng giây.
7. **Giữ dữ liệu cũ một thời gian** ở cụm 2 (chỉ đọc) để có đường lui, rồi mới xoá.

Bước 4 là lý do resharding không thể hoàn toàn "không ảnh hưởng": luôn có một khoảng ngắn shard đó không nhận ghi, và ứng dụng phải chịu được lỗi tạm thời bằng retry.

## 4. Sử dụng trong thực tế

Phần này áp dụng cho ShopNow: partition bảng sự kiện, rồi thiết kế sharding cho dữ liệu đơn hàng.

### 4.1 Partition `order_events` theo tháng

Đoạn SQL dưới đây tạo bảng partition theo khoảng thời gian. Để ý khoá chính chứa `created_at`, và partition default để bắt dữ liệu lạc.

```sql
CREATE TABLE order_events (
    id          bigint GENERATED ALWAYS AS IDENTITY,
    order_id    bigint      NOT NULL,
    event_type  text        NOT NULL,
    payload     jsonb,
    created_at  timestamptz NOT NULL,
    PRIMARY KEY (id, created_at)                  -- phải chứa partition key
) PARTITION BY RANGE (created_at);

CREATE TABLE order_events_2026_11 PARTITION OF order_events
    FOR VALUES FROM ('2026-11-01') TO ('2026-12-01');
CREATE TABLE order_events_2026_12 PARTITION OF order_events
    FOR VALUES FROM ('2026-12-01') TO ('2027-01-01');
CREATE TABLE order_events_default PARTITION OF order_events DEFAULT;

CREATE INDEX ON order_events (order_id, created_at);   -- tự tạo trên mọi partition
```

Partition tương lai phải được tạo **trước** khi tới tháng đó (job định kỳ hoặc extension `pg_partman`). Nếu không, dữ liệu rơi vào partition default; partition default lớn dần sẽ làm việc tạo partition mới sau này chậm (database phải kiểm tra default không chứa dòng thuộc khoảng mới).

### 4.2 Xoá dữ liệu cũ bằng cách bỏ partition

Thay vì `DELETE` hàng trăm triệu dòng mỗi đêm:

```sql
ALTER TABLE order_events DETACH PARTITION order_events_2025_04 CONCURRENTLY;   -- PostgreSQL 14+
-- sao lưu ra kho lưu trữ rẻ nếu cần, rồi:
DROP TABLE order_events_2025_04;
```

`DROP TABLE` gần như tức thì, không sinh dead tuple, không sinh khối lượng WAL lớn cho replica, không cần VACUUM sau đó. Đây là lợi ích lớn nhất của partition theo thời gian.

### 4.3 Chọn shard key cho dữ liệu đơn hàng

Danh sách truy vấn chính của ShopNow (access pattern) quyết định shard key:

| Truy vấn | Tần suất | Chứa `customer_id`? | Chứa `merchant_id`? |
|---|---|---|---|
| Khách đặt hàng, xem đơn của mình | Rất cao | Có | Không |
| Thanh toán, cập nhật trạng thái đơn | Rất cao | Có (qua đơn) | Không |
| Nhà bán hàng xem đơn của shop | Cao | Không | Có |
| Báo cáo toàn hệ thống | Thấp | Không | Không |

Chọn **`customer_id`**: phần lớn lượt ghi và đọc chứa nó, phân bố đều (hàng triệu khách, mỗi khách ít đơn), và `orders`, `order_lines`, `payments` của một khách nằm cùng shard (co-location), nên đặt hàng vẫn là một transaction trong một shard. Truy vấn của nhà bán hàng và báo cáo được phục vụ từ **bản sao dữ liệu được tổ chức theo `merchant_id`** (đồng bộ qua sự kiện hoặc CDC) và kho phân tích, thay vì scatter-gather trên các shard giao dịch.

Với Citus (extension phân tán cho PostgreSQL), khai báo bảng phân tán và co-location trông như sau:

```sql
SELECT create_distributed_table('orders',      'customer_id');
SELECT create_distributed_table('order_lines', 'customer_id', colocate_with => 'orders');
SELECT create_reference_table('products');      -- bảng nhỏ, sao chép tới mọi node để JOIN cục bộ
```

`order_lines` phải có cột `customer_id` (lưu trùng có chủ đích) để được phân tán theo cùng key.

### 4.4 Kiểm chứng pruning bằng EXPLAIN

Sau khi chuyển sang bảng partition, kiểm tra từng truy vấn quan trọng thật sự chỉ chạm các partition cần thiết:

```sql
EXPLAIN (ANALYZE, COSTS OFF)
SELECT event_type, created_at
FROM order_events
WHERE order_id = 5001
  AND created_at >= now() - interval '7 days';
```

```text
Append (actual rows=8 loops=1)
  Subplans Removed: 34
  ->  Index Scan using order_events_2026_11_order_id_created_at_idx on order_events_2026_11
        Index Cond: ((order_id = 5001) AND (created_at >= (now() - '7 days'::interval)))
  ->  Index Scan using order_events_2026_12_order_id_created_at_idx on order_events_2026_12 (never executed)
```

Cách đọc: `now()` không phải hằng số lúc lập plan nên pruning diễn ra **lúc chạy**, thấy qua dòng `Subplans Removed: 34`; partition tháng 12 còn trong plan nhưng `(never executed)` vì không có dòng nào cần tới. Nếu plan liệt kê Index Scan trên cả 36 partition, điều kiện đang không cho phép pruning (thiếu điều kiện thời gian, hoặc khoá partition bị bọc trong hàm).

Trong code Java, đảm bảo mọi truy vấn trên bảng partition **luôn mang điều kiện khoá partition**. Với tra cứu theo `order_id` mà ứng dụng không biết thời gian, lưu kèm `created_at` của đơn trong các bảng tham chiếu, hoặc giới hạn tìm kiếm trong khoảng thời gian hợp lý (đơn hàng không có sự kiện nào trước ngày tạo đơn).

### 4.5 Tự động tạo và xoá partition với `pg_partman`

Tạo partition bằng tay rất dễ quên. Extension `pg_partman` (bản 5.x) quản lý cả việc tạo trước partition tương lai lẫn xoá partition cũ:

```sql
CREATE SCHEMA partman;
CREATE EXTENSION pg_partman SCHEMA partman;

SELECT partman.create_parent(
    p_parent_table => 'public.order_events',
    p_control      => 'created_at',
    p_interval     => '1 month',
    p_premake      => 3                       -- luôn có sẵn partition cho 3 tháng tới
);

UPDATE partman.part_config
SET retention = '18 months',                 -- partition cũ hơn 18 tháng bị xử lý
    retention_keep_table = true              -- chỉ tách ra (detach), không DROP: còn sao lưu trước khi xoá
WHERE parent_table = 'public.order_events';
```

Việc tạo và dọn partition chỉ xảy ra khi hàm bảo trì chạy, nên lên lịch nó (ví dụ bằng extension `pg_cron` mỗi giờ):

```sql
SELECT cron.schedule('partman-maintenance', '7 * * * *', $$CALL partman.run_maintenance_proc()$$);
```

Các điểm cần kiểm soát:

1. **Cảnh báo khi partition default có dữ liệu** (`SELECT count(*) FROM order_events_default`): nghĩa là có dòng rơi ngoài các khoảng đã tạo, thường do job bảo trì ngừng chạy hoặc dữ liệu có thời gian sai (năm 1970, năm 2099).
2. **Cảnh báo khi số partition tương lai còn dưới 2**: dấu hiệu job bảo trì không chạy.
3. **Partition tách ra theo `retention`** cần một quy trình tiếp theo: xuất ra kho lưu trữ rẻ (định dạng Parquet trên S3) rồi `DROP`.

### 4.6 Sinh mã đơn hàng có nhúng shard

Để tra đơn theo mã mà không cần bảng tra (mục 3.4, điểm 1), mã đơn mang luôn số shard logic. Ví dụ bố cục 64 bit: 41 bit thời gian, 10 bit shard logic (đủ 1.024 shard), 12 bit số thứ tự:

```java
public final class OrderIdGenerator {

    private static final long EPOCH_MS = 1_767_225_600_000L;   // 2026-01-01T00:00:00Z
    private long lastMs = -1;
    private long sequence = 0;

    public synchronized long next(int logicalShard) {          // 0..1023, tính từ hash(customer_id)
        long now = System.currentTimeMillis();
        if (now < lastMs) {
            now = lastMs;                                       // đồng hồ lùi: dùng tiếp mốc cũ, không sinh trùng
        }
        if (now == lastMs) {
            sequence = (sequence + 1) & 0xFFF;
            if (sequence == 0) {                                // hết 4.096 số trong mili giây này
                while ((now = System.currentTimeMillis()) <= lastMs) { Thread.onSpinWait(); }
            }
        } else {
            sequence = 0;
        }
        lastMs = now;
        return ((now - EPOCH_MS) << 22) | ((long) logicalShard << 12) | sequence;
    }

    public static int shardOf(long orderId) {
        return (int) ((orderId >>> 12) & 0x3FF);               // đọc lại 10 bit shard
    }
}
```

Các quyết định trong code:

1. **Shard nằm trong ID thay cho mã máy.** Hai instance cùng sinh mã cho cùng một shard trong cùng mili giây có thể trùng nhau, nên mỗi instance chỉ được sinh cho các shard mà nó "sở hữu", hoặc đưa thêm vài bit mã instance vào (bớt bit số thứ tự). Đây là chỗ cần quyết định theo kiến trúc cụ thể; bản trên giả định mỗi shard logic có đúng một nơi sinh mã tại một thời điểm.
2. **41 bit thời gian** đủ khoảng 69 năm kể từ `EPOCH_MS`.
3. **Đồng hồ chạy lùi** (đồng bộ NTP) được xử lý bằng cách tiếp tục dùng mốc cũ; nếu lùi lâu, số thứ tự sẽ cạn và luồng phải chờ.
4. **Khi resharding**, ánh xạ shard logic → cụm thay đổi nhưng shard logic trong mã đơn thì không, nên mã đơn cũ vẫn tra đúng.

Kiểm chứng: test sinh vài triệu mã từ nhiều luồng cho cùng một shard, khẳng định không trùng, tăng dần theo thời gian, và `shardOf` trả lại đúng shard đầu vào.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều tốn kém để sửa sau khi đã triển khai.

### 5.1 Partition theo key mà truy vấn không dùng

- **Triệu chứng:** sau khi partition, truy vấn chậm hơn trước.
- **Nguyên nhân:** truy vấn chính không có điều kiện trên partition key; mọi partition bị quét.
- **Cách phát hiện:** `EXPLAIN` liệt kê tất cả partition.
- **Cách sửa:** chọn partition key theo truy vấn thật; thêm điều kiện thời gian vào truy vấn khi có thể.

### 5.2 Quên tạo partition tương lai

- **Triệu chứng:** lỗi `no partition of relation found for row` (không có default) hoặc partition default phình to.
- **Nguyên nhân:** job tạo partition không chạy.
- **Cách sửa:** tạo trước vài tháng; cảnh báo khi partition tương lai còn ít hơn ngưỡng; dùng `pg_partman`.

### 5.3 Shard key gây hot shard

- **Triệu chứng:** một shard quá tải trong khi các shard khác rảnh.
- **Nguyên nhân:** shard theo `merchant_id` khi vài nhà bán hàng chiếm phần lớn đơn; hoặc theo thời gian khiến mọi lượt ghi mới dồn vào shard "hiện tại".
- **Cách sửa:** chọn key có nhiều giá trị và phân bố đều; tách khách hàng cực lớn ra shard riêng; không shard theo thời gian cho dữ liệu ghi nhiều.

### 5.4 Shard quá sớm

- **Triệu chứng:** đội mất nhiều tháng xây định tuyến, xử lý truy vấn chéo, resharding cho một hệ thống mà một máy PostgreSQL tốt vẫn gánh được.
- **Nguyên nhân:** tối ưu cho quy mô giả định.
- **Cách sửa:** đo giới hạn thật; áp dụng các bước rẻ hơn trước (mục 1.4).

:::pitfall Khoá chính không chứa partition key
Muốn `orders.id` là duy nhất toàn bảng nhưng bảng partition theo `created_at`: PostgreSQL chỉ cho `UNIQUE (id, created_at)`. Hai dòng cùng `id` ở hai tháng khác nhau là hợp lệ với database. Sinh `id` từ một sequence chung (hoặc UUID) để thực tế không trùng, và nếu bảng khác tham chiếu tới, khoá ngoại phải tham chiếu cả `(id, created_at)`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Cây quyết định:**

```text
Vấn đề là gì?
  Bảng rất lớn, xoá dữ liệu cũ tốn kém, truy vấn có trục thời gian
      -> partitioning theo range thời gian
  Đọc quá tải
      -> replica, cache, tối ưu truy vấn (chưa cần shard)
  Phân tích, báo cáo làm chậm database giao dịch
      -> kho phân tích riêng (CDC sang data warehouse)
  Ghi vượt khả năng máy primary lớn nhất, đã tối ưu hết các bước trên
      -> sharding theo key có trong hầu hết truy vấn, phân bố đều, co-locate dữ liệu liên quan
```

**Cách sharding:**

| Cách | Ưu | Nhược |
|---|---|---|
| Sharding trong ứng dụng (tự định tuyến) | Kiểm soát hoàn toàn | Tự làm resharding, truy vấn chéo, công cụ vận hành |
| Citus (PostgreSQL), Vitess (MySQL) | Định tuyến, phân tán truy vấn, dời shard có sẵn | Phụ thuộc hệ thống, hạn chế một số tính năng SQL |
| Database phân tán sẵn (CockroachDB, YugabyteDB, Spanner) | Transaction phân tán, tự chia dữ liệu | Độ trễ ghi cao hơn, khác biệt với PostgreSQL gốc, chi phí |
| NoSQL phân tán (Cassandra, DynamoDB) | Mở rộng ghi dễ | Mô hình truy vấn hạn chế (bài SQL vs NoSQL) |

## 7. Vận hành production

**Checklist cho bảng partition:**

- Job tạo partition tương lai, cảnh báo khi còn ít.
- Job detach/drop partition hết hạn, có sao lưu nếu cần.
- Theo dõi kích thước partition default (nên gần 0).
- Số partition ở mức hàng chục đến vài trăm.

**Checklist cho hệ thống shard:**

- Bảng ánh xạ shard logic → cụm vật lý có phiên bản, thay đổi có quy trình.
- Metric tải theo shard để phát hiện hot shard.
- Mỗi shard có replica và failover riêng; sao lưu và phục hồi được kiểm thử theo từng shard.
- Truy vấn chéo shard được liệt kê và giới hạn; báo cáo chạy trên kho phân tích.

**Case study: chuyển `order_events` sang bảng partition không downtime (minh hoạ).** Bảng 18 tỉ dòng không thể "ALTER" thành partition tại chỗ. Quy trình đã dùng:

```text
 Ngày 1   Tạo order_events_v2 (partition theo tháng), tạo partition cho mọi tháng còn giữ
 Ngày 1   Ứng dụng ghi song song vào bảng cũ và v2 (dual write) cho dữ liệu mới
 Ngày 2-6 Sao chép dữ liệu cũ theo lô nhỏ (theo khoảng id), đo WAL và replica lag để điều tốc
 Ngày 7   Đối soát số dòng và tổng kiểm theo tháng giữa hai bảng
 Ngày 8   Chuyển đọc sang v2 theo cờ cấu hình, theo dõi latency và lỗi
 Ngày 10  Dừng ghi bảng cũ; đổi tên v2 thành order_events; giữ bảng cũ 2 tuần rồi xoá
 Kết quả  Job xoá dữ liệu cũ từ 4 giờ/đêm thành một lệnh DROP; replica lag ban đêm biến mất
```

Mẫu "tạo bảng mới, ghi song song, sao chép theo lô, đối soát, chuyển đọc, bỏ bảng cũ" là mẫu expand/contract, áp dụng chung cho mọi thay đổi lớn về cấu trúc dữ liệu (bài Migration không downtime).

## 8. Góc phỏng vấn

Câu hỏi sharding ở cấp Senior+ luôn đi kèm "khi nào **không** nên làm".

:::interview "Bảng orders 2 tỉ dòng: partition thế nào và quản lý partition cũ ra sao?"
Partition theo range `created_at` (tháng), vì truy vấn chính có trục thời gian và dữ liệu cũ bị xoá theo tuổi; khoá chính chứa partition key; index tạo trên bảng cha; tạo partition tương lai trước (pg_partman) và có default; xoá dữ liệu cũ bằng `DETACH ... CONCURRENTLY` rồi `DROP` thay vì `DELETE`. Pruning chỉ có tác dụng khi truy vấn chứa điều kiện trên `created_at`. Điểm cộng: chuyển bảng hiện có sang partition bằng expand/contract, không thể đổi tại chỗ.
:::

:::interview "Sharding: chọn shard key, xử lý truy vấn chéo shard và resharding thế nào?"
Shard key có trong hầu hết truy vấn ghi/đọc chính, nhiều giá trị và phân bố đều, cho phép co-locate dữ liệu liên quan để transaction nằm trong một shard (ví dụ `customer_id`). Truy vấn không có key: scatter-gather (đắt) hoặc bản sao dữ liệu tổ chức theo key khác, kho phân tích; duy nhất toàn cục và transaction chéo shard cần thiết kế riêng (bảng tra, saga). Resharding: dùng nhiều shard logic trên ít máy vật lý hoặc consistent hashing, dời shard bằng sao chép, bắt kịp, chuyển ánh xạ. Nhấn mạnh: sharding là bước cuối sau khi đã tối ưu, partition, replica, cache. Bị trừ điểm: chọn shard key theo thời gian cho dữ liệu ghi nhiều.
:::

## Key takeaways

- Partitioning chia một bảng trong một database; sharding chia dữ liệu ra nhiều database và giải quyết giới hạn ghi.
- Partition pruning chỉ hiệu quả khi truy vấn có điều kiện trên partition key; khoá chính phải chứa partition key.
- Partition theo thời gian biến việc xoá dữ liệu cũ thành `DROP` một partition, không sinh dead tuple.
- Shard key tốt nằm trong hầu hết truy vấn, phân bố đều, và giữ dữ liệu liên quan cùng shard.
- Truy vấn chéo shard, duy nhất toàn cục và transaction chéo shard đều trở nên đắt; dùng shard logic để resharding.
- Sharding là bước cuối: tối ưu truy vấn, partition, replica, cache và kho phân tích trước.
