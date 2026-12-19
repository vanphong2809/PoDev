---
id: art-database-sql-vs-nosql
slug: database-sql-vs-nosql
title: "SQL hay NoSQL: chọn database theo mô hình dữ liệu và kiểu truy vấn"
summary: "So sánh bản chất lưu trữ 5 họ database (Relational, Document, Key-Value, Wide-Column, Graph) trên cùng bài toán đơn hàng; cơ chế Embed vs Reference, Schema-on-read, Quorum R + W > RF và cách chọn bằng access pattern."
topic: database
subtopic: "Data modeling"
level: intermediate
readTimeMin: 32
tags: [sql, nosql, mongodb, document-database, key-value, data-modeling, embed-vs-reference]
updatedAt: 2026-12-19
relatedQuestions: [q-database-21, q-database-22]
relatedArticles: [database-relational-basics, database-partitioning-sharding]
---

"Dự án mới dùng PostgreSQL hay MongoDB?" là câu hỏi mở màn của hầu hết các buổi thiết kế hệ thống, và cũng là nơi câu trả lời theo quán tính *"NoSQL nhanh hơn, dễ scale hơn"* lập tức mất điểm trong buổi phỏng vấn Senior. Không có họ database nào nhanh hơn ở mọi tình huống — lựa chọn đúng bắt đầu từ **dữ liệu được tổ chức vật lý ra sao trên đĩa/RAM** và **ứng dụng sẽ đặt những câu hỏi (access pattern) nào lên nó**.

*(Đã quen các khái niệm SQL và NoSQL? Bạn có thể xem nhanh sơ đồ so sánh 5 mô hình lưu trữ trên cùng một đơn hàng ở Mục 2, rồi đi thẳng vào Mục 3–5 để đào sâu Embed vs Reference, công thức Quorum của Cassandra, mô hình hybrid với PostgreSQL `jsonb` và các bẫy thực chiến.)*

## 1. Tổng quan: vì sao không có database "nhanh nhất cho mọi việc"

Mục này giải thích vì sao một hệ thống thương mại điện tử thật lại có những nhóm dữ liệu đối lập hoàn toàn về cách đọc ghi, và chốt mô hình tư duy phân biệt giữa SQL và các họ NoSQL.

### 1.1 Bốn bài toán dữ liệu rất khác nhau tại ShopNow

Khi **ShopNow** phát triển từ vài nghìn lên hàng triệu người dùng, đội backend đối mặt với bốn nhóm dữ liệu mang đặc tính hoàn toàn trái ngược:

- **Đơn hàng, thanh toán và tồn kho:** Chạm nhiều thực thể cùng lúc, bắt buộc chính xác tuyệt đối (tạo đơn + trừ kho + khoá voucher phải cùng thành công hoặc cùng huỷ), và bộ phận kinh doanh mỗi tuần lại nghĩ ra một chiều báo cáo doanh thu mới.
- **Danh mục sản phẩm:** Mỗi ngành hàng có tập thuộc tính khác nhau (điện thoại có RAM/chip, áo có size/chất liệu) và liên tục bổ sung ngành hàng mới.
- **Giỏ hàng và phiên đăng nhập:** Đọc ghi hàng nghìn lần mỗi giây chỉ theo đúng một mã định danh (`userId` hoặc `sessionId`), có hạn sử dụng, và nếu mất dữ liệu tạm thời cũng không gây lệch tiền.
- **Lịch sử xem sản phẩm:** Hàng tỉ sự kiện mỗi tháng, chỉ ghi thêm (*append-only*), luôn đọc theo đúng một mẫu cố định: *"50 sản phẩm khách X vừa xem gần nhất"*.

Hai bài học đắt giá đội từng trả giá trên production: nhồi giỏ hàng cập nhật liên tục vào bảng PostgreSQL làm bảng `carts` phình to nhanh chóng vì dead tuple của MVCC; và ngược lại, từng thử đẩy đơn hàng sang một document database "cho linh hoạt schema" rồi phải khổ sở tự viết code giữ nhất quán giữa đơn hàng với tồn kho.

### 1.2 Mô hình tư duy: câu hỏi chưa biết trước vs câu hỏi đã biết trước

Điểm chia rẽ sâu sắc nhất giữa database quan hệ và thế giới NoSQL không phải là "có hay không có SQL", mà là **thời điểm bạn phải biết trước câu truy vấn**:

- **Database quan hệ (PostgreSQL, MySQL):** Lưu dữ liệu chuẩn hoá theo cấu trúc thực thể độc lập, ràng buộc chặt lúc ghi (**schema-on-write**). Nó tối ưu cho **những câu hỏi chưa biết trước** — hôm nay bạn hỏi đơn của khách A, tháng sau sếp hỏi doanh thu theo tỉnh × ngành hàng × mã giảm giá, bạn chỉ việc viết một câu `JOIN` + `GROUP BY` mà không phải thiết kế lại bảng.
- **Các họ NoSQL (Document, Key-Value, Wide-Column, Graph):** Tối ưu cho **những câu hỏi đã biết trước và lặp lại ở quy mô lớn**. Dữ liệu được sắp đặt sẵn trên đĩa hoặc RAM khớp đúng với hình dạng đọc (**access pattern**). Nhờ không phải ghép bảng lúc đọc và phân mảnh dễ theo khoá phân vùng, chúng đạt độ trễ rất thấp hoặc thông lượng ghi cực lớn — đổi lại, nếu sau này phát sinh một câu hỏi đi ngược lại cách sắp đặt ban đầu, truy vấn đó sẽ rất đắt hoặc buộc phải nhân bản dữ liệu sang một cấu trúc mới.

Ranh giới giữa hai thế giới ngày nay đã mềm hơn nhiều: PostgreSQL có kiểu nhị phân `jsonb` kèm GIN index, còn MongoDB đã hỗ trợ transaction đa document từ bản 4.0. Nhưng kiến trúc lưu trữ lõi bên dưới vẫn quyết định rõ mỗi hệ thống mạnh ở đâu và hụt hơi ở đâu.

## 2. Giải phẫu lưu trữ 5 họ Database trên cùng một bài toán Đơn hàng

Để không nói suông về lý thuyết, mục này lấy **cùng một đơn hàng `#5001`** của khách hàng **An (`id=42`)** mua 1 chiếc `PHONE-X` và 1 chiếc `CASE-Y`, rồi đặt thẳng lên bàn mổ cách 5 họ database tổ chức lưu trữ dữ liệu đó trên đĩa/RAM.

### 2.1 Relational (PostgreSQL / MySQL) — Bảng phẳng chuẩn hoá + JOIN lúc đọc

Dữ liệu bị tách nhỏ theo từng thực thể và cất trong các Heap/B-Tree page riêng biệt; chỉ ghép lại bằng `JOIN` khi đọc:

```text
[customers]             [orders]
id=42 | An | 0901...    id=5001 | cust_id=42 | status='PAID'
                                |
[order_lines]                   v (nối bằng FK khi SELECT)
order_id=5001 | prod_id=101 | qty=1 | price=12990000
order_id=5001 | prod_id=205 | qty=1 | price=  250000
```

- **Bản chất lưu trữ:** Mỗi dòng là bản ghi cố định cấu trúc; dữ liệu khách và sản phẩm chỉ tồn tại ở **đúng 1 chỗ**, được bảo vệ bằng `FOREIGN KEY`, `CHECK`, `UNIQUE` và ACID transaction đa bảng.

### 2.2 Document (MongoDB BSON / PostgreSQL `JSONB`) — Gói trọn thực thể thành một khối

Thay vì xé nhỏ sang 4 bảng, toàn bộ đơn hàng được tuần tự hoá thành một khối nhị phân (**BSON** trong storage engine WiredTiger của MongoDB) nằm trọn ở một chỗ, được trỏ trực tiếp bởi index `_id`:

```text
Collection: orders  (1 document = 1 khối BSON, tối đa 16 MB)
+---------------------------------------------------------------+
| _id: 5001,  customer_id: 42,  status: "PAID",                 |
| shipping: { line: "12 Lý Thường Kiệt", city: "Hà Nội" },      |
| lines: [                                                      |
|   { sku: "PHONE-X", qty: 1, price: 12990000 },                |
|   { sku: "CASE-Y",  qty: 1, price:   250000 }                 |
| ]                                                             |
+---------------------------------------------------------------+
```

- **Bản chất lưu trữ:** Một lần tra index `_id` là đọc trọn toàn bộ cấu trúc lồng nhau mà không cần `JOIN`, đồng thời mọi sửa đổi bên trong **một** document luôn nguyên tử (*atomic*). Đánh đổi: kích thước mỗi document bị giới hạn (**16 MB** trên MongoDB), sửa một trường nhỏ vẫn phải ghi lại cả document, và dữ liệu nhúng trùng lặp không có FK bảo vệ.

### 2.3 Key-Value (Redis) — Từ điển RAM siêu tốc theo đúng một khoá

Database hoàn toàn "mù" hoặc tối giản về quan hệ; nó là một bảng băm (hash table) trong RAM ánh xạ một chuỗi khoá duy nhất tới payload nhị phân kèm thời gian sống (**TTL**):

```text
Key (chuỗi duy nhất)     Value (JSON / Hash)           TTL
--------------------     ---------------------------   --------
"cart:42"             -> {"PHONE-X":1, "CASE-Y":1}     86400s
"order:cache:5001"    -> "{id:5001,status:'PAID'..}"    3600s
```

- **Bản chất lưu trữ:** Truy cập `O(1)` theo đúng khoá với độ trễ dưới 1 mili giây. Không thể hỏi "tìm tất cả giỏ hàng có chứa `PHONE-X`" nếu bạn không tự dựng thêm tập chỉ mục thủ công.

### 2.4 Wide-Column (Cassandra / ScyllaDB) — Bảng phân tán xếp sẵn theo Partition & Clustering Key

Dữ liệu được băm theo **Partition Key** để phân phát ra nhiều node, và bên trong mỗi partition các dòng được **sắp xếp vật lý sẵn trên đĩa** theo **Clustering Key**:

```text
Bảng thiết kế riêng cho câu hỏi: "Đơn gần nhất của khách X"
Partition Key = customer_id  |  Clustering Key = created_at DESC
+---------------------------------------------------------------+
| Node #2 — Partition [customer_id = 42]:                       |
|   2026-12-19 09:30 | order_id=5001 | PAID | 13240000          |
|   2026-12-10 14:12 | order_id=4810 | PAID |   450000          |
+---------------------------------------------------------------+
```

- **Bản chất lưu trữ:** Không có `JOIN`. Muốn đọc theo `customer_id` thì cực nhanh vì toàn bộ đơn của khách `42` nằm liền mạch trên đúng 1 partition. Nhưng nếu đột nhiên muốn hỏi *"ai đã mua `PHONE-X`?"*, bảng trên bó tay — bạn bắt buộc tạo **bảng thứ hai** lấy `product_id` làm Partition Key và ứng dụng tự **ghi trùng** vào cả hai bảng!

### 2.5 Graph (Neo4j) — Đỉnh (Node) và Cạnh (Edge) nối trực tiếp bằng con trỏ

Thay vì tìm kiếm qua index mỗi lần nối tầng như SQL, mỗi đỉnh lưu trực tiếp con trỏ vật lý tới các cạnh kề của nó (**index-free adjacency**):

```text
 (An) --[PLACED]--> (Order #5001) --[CONTAINS]--> (PHONE-X)
   |                                                  ^
 [FRIEND]                                         [BOUGHT]
   v                                                  |
 (Bình) ------------[PLACED]------------> (Order #5099)
```

- **Bản chất lưu trữ:** Duyệt quan hệ sâu 3–5 tầng (*"bạn của bạn đã mua sản phẩm nào mà An chưa mua?"*, phát hiện vòng tròn rửa tiền/gian lận voucher) chỉ đi theo con trỏ cạnh ở độ phức tạp cục bộ thay vì nổ tổ hợp nhiều tầng `JOIN` đệ quy. Đổi lại, Graph rất yếu ở các phép tính tổng hợp quét toàn bảng như cộng doanh thu hàng tỉ dòng.

## 3. Cơ chế hoạt động chuyên sâu: Document và Wide-Column

Mục này đi sâu vào hai cơ chế hay bị hiểu sai và hay bị hỏi xoáy nhất ở cấp Middle/Senior: đọc/ghi trên Document DB (Embed vs Reference & Schema-on-read) và cách Wide-Column phân tán dữ liệu cùng công thức nhất quán Quorum.

### 3.1 Đọc một đơn hàng: `JOIN` 4 bảng vs đọc 1 Document

Sơ đồ luồng dưới đây so sánh điều diễn ra thực tế khi màn hình "Chi tiết đơn hàng `#5001`" gọi xuống PostgreSQL và MongoDB:

```flow
title: Đọc chi tiết đơn hàng #5001 — PostgreSQL (JOIN) vs MongoDB (Document)
actors: OrderService, PostgreSQL, MongoDB
OrderService -> PostgreSQL: SELECT ... FROM orders JOIN customers, order_lines, products
PostgreSQL -> PostgreSQL: Tra 4 B-Tree index và ghép dòng | Tốn ~chục page index + vài page heap (hầu hết nằm trên RAM).
PostgreSQL --> OrderService: Trả 1 đơn + 2 dòng hàng | Dữ liệu khách và sản phẩm luôn mới nhất từ nguồn gốc duy nhất.
OrderService -> MongoDB: db.orders.findOne({ _id: 5001 })
MongoDB -> MongoDB: Tra B-Tree index _id -> đọc 1 khối BSON | Không ghép bảng, trả nguyên đối tượng JSON lồng nhau.
MongoDB --> OrderService: Trả trọn 1 document đơn hàng | Nhanh và khớp thẳng cấu trúc JSON response của API.
note: Với 1 đơn lẻ, chênh lệch thời gian thường chưa tới 1 ms; khác biệt lớn nằm ở lúc cập nhật và truy vấn chéo
```

Điểm nhiều dev hiểu nhầm: lợi thế chính của Document DB với một đơn hàng không phải là "SQL JOIN quá chậm" (với đủ index, nối 4 bảng cho 1 đơn hàng trên PostgreSQL chỉ tốn phần nhỏ của 1 ms), mà là **hình dạng lưu trữ khớp trực tiếp với đối tượng JSON** của ứng dụng. Tuy nhiên, nếu bạn cần ghép nhiều collection trên MongoDB bằng `$lookup`, hiệu năng sẽ kém xa trình tối ưu JOIN của PostgreSQL và gặp giới hạn nghiêm trọng khi collection đã sharding.

### 3.2 Embed hay Reference, Schema-on-read và cái giá dữ liệu trùng

Document đọc nhanh vì dữ liệu con được **nhúng (embed)** sẵn bên trong document cha. Nhưng nếu bạn nhúng nhầm một thông tin có vòng đời riêng và thay đổi độc lập — ví dụ nhúng **số điện thoại hiện tại** của khách hàng vào mọi document đơn hàng — thì mỗi lần khách đổi số điện thoại sẽ biến thành một rủi ro toàn vẹn dữ liệu:

```flow
title: Khách 42 đổi SĐT khi dữ liệu bị embed trùng lặp trong 312 đơn hàng
actors: CustomerService, MongoDB
CustomerService -> MongoDB: updateOne(customers, { _id: 42 }, newPhone) | Cập nhật xong bảng gốc khách hàng.
CustomerService -> MongoDB: updateMany(orders, { customer_id: 42 }, newPhone) | Phải quét và ghi đè lại cả 312 document đơn hàng cũ.
MongoDB -x CustomerService: Mạng chập chờn sau khi ghi được 120/312 đơn! | Không có transaction đa document thì dữ liệu nửa cũ nửa mới.
note: Số điện thoại giao hàng lúc đặt -> EMBED (ảnh chụp); SĐT liên hệ hiện tại của khách -> REFERENCE
```

Quy tắc quyết định **Embed hay Reference** cực rõ ràng:
- **Embed** khi dữ liệu con thuộc sở hữu trọn vẹn của cha, luôn được đọc cùng cha, số lượng phần tử **có giới hạn nhỏ**, hoặc là **ảnh chụp bất biến tại thời điểm giao dịch** (dòng hàng kèm giá lúc mua, địa chỉ giao hàng lúc đặt).
- **Reference** (lưu `customer_id`, `product_id`) khi dữ liệu có vòng đời riêng, được nhiều nơi dùng chung, thay đổi độc lập, hoặc là quan hệ một-rất nhiều không giới hạn (**tuyệt đối không** embed mảng toàn bộ lịch sử đơn vào document khách hàng vì mảng phình mãi sẽ làm chậm ghi và chạm trần **16 MB**!).

**Transaction đa document trong MongoDB:** Hỗ trợ từ bản **4.0** (replica set) và **4.2** (sharded cluster), nhưng có giới hạn thực tế: thời gian sống tối đa mặc định chỉ **60 giây** (`transactionLifetimeLimitSeconds`), tốn tài nguyên hơn ghi đơn lẻ, và khi đụng nhiều shard phải điều phối commit hai pha (2PC). Nếu đa số luồng nghiệp vụ chính đều cần transaction đa document, đó là dấu hiệu rõ ràng bài toán thuộc về database quan hệ.

:::pitfall "Schema linh hoạt" không có nghĩa là "không có schema"
Document database áp dụng **schema-on-read**: database không tự động viết lại các document cũ khi bạn đổi cấu trúc trường ở bản deploy mới. Schema không hề biến mất mà chỉ bị **dời từ database sang code đọc** — mọi service phải xử lý đồng thời cả 4–5 phiên bản cấu trúc cũ mới trong cùng collection. Luôn gắn trường `schema_version` cho document, lên kế hoạch migrate dữ liệu cũ, và bật `$jsonSchema` validator trên MongoDB để chặn các document sai định dạng ngay lúc ghi.
:::

### 3.3 Cách Wide-Column mở rộng ghi ngang và công thức Quorum `R + W > RF`

Database quan hệ truyền thống dồn toàn bộ lưu lượng ghi vào **một máy Primary** (mở rộng đọc bằng Read Replica rất dễ, nhưng mở rộng ghi phải sharding phức tạp — xem [Partitioning và Sharding](database-partitioning-sharding)). Ngược lại, Wide-Column như **Cassandra** thiết kế phân tán ngang (masterless) ngay từ tầng lõi:

```text
Vòng Consistent Hashing (RF = 3 bản sao cho Partition user=42):
                 [Node A] (token 0..33)
                /                      \
   Coordinator ---> Ghi W=2 bản sao     ---> [Node B] (token 34..66)
                \                      /
                 [Node C] (token 67..99)

Cấu trúc ghi siêu nhanh trên mỗi Node (LSM-Tree):
  Write -> Commit Log + Memtable (RAM) --(flush)--> SSTable bất biến
```

Năm cơ chế sống còn của Cassandra bạn cần nắm chắc:

1. **Consistent Hashing theo Partition Key:** Băm `partition_key` ra một giá trị token để định vị ngay node phụ trách; khi thêm node mới chỉ phải di chuyển một phần nhỏ dữ liệu thay vì xáo trộn cả cụm.
2. **Ghi cực nhanh nhờ LSM-Tree:** Không cập nhật tại chỗ trên B-Tree như PostgreSQL; mỗi lệnh ghi chỉ nối đuôi tuần tự vào Commit Log + ghi vào Memtable trên RAM rồi định kỳ xả xuống file **SSTable** bất biến trên đĩa.
3. **Nhân bản và công thức nhất quán mạnh `R + W > RF`:** Với hệ số nhân bản **`RF = 3`** (mỗi partition lưu trên 3 node), ứng dụng chọn số bản sao phải xác nhận khi ghi (`W`) và khi đọc (`R`). Để đảm bảo tập node đọc **chắc chắn giao nhau** với tập node đã xác nhận ghi gần nhất (nhận được bản ghi mới nhất theo timestamp), phải thoả **`R + W > RF`**:
   - Ghi `QUORUM` (`W = 2`) + Đọc `QUORUM` (`R = 2`): `2 + 2 = 4 > 3` → **Đảm bảo giao nhau**, vẫn sống khi chết 1 node.
   - Ghi `ALL` (`W = 3`) + Đọc `ONE` (`R = 1`): `3 + 1 = 4 > 3` → **Đảm bảo giao nhau**, nhưng sẽ lỗi ghi ngay nếu chỉ 1 node bị sự cố.
   - Ghi `ONE` (`W = 1`) + Đọc `QUORUM` (`R = 2`): `1 + 2 = 3` (**không lớn hơn 3!**) → **Không đảm bảo**, có thể đọc trúng đúng 2 node chưa kịp nhận bản ghi mới.
4. **Cấm truy vấn thiếu Partition Key:** Không đưa `partition_key` vào `WHERE`, Cassandra không biết hỏi node nào nên buộc phải quét toàn cụm; mặc định nó từ chối trừ khi ép cờ `ALLOW FILTERING` (rất nguy hiểm trên production).
5. **Bẫy Hot Partition và Tombstone:** Nếu một khách hàng doanh nghiệp tạo 30% lượng sự kiện, một mình partition đó bị nóng nghẽn cục bộ. Tương tự, lệnh `DELETE` hoặc hết hạn `TTL` trong LSM-Tree không xoá ngay khỏi đĩa mà ghi một dấu mộ (**tombstone**) chờ compaction dọn — đọc xuyên qua hàng chục nghìn tombstone sẽ làm chậm truy vấn trầm trọng.

## 4. Triển khai thực tế cho ShopNow (PostgreSQL JSONB, MongoDB, Cassandra)

Mục này thiết kế cụ thể kiến trúc dữ liệu cho từng bài toán ở Mục 1.1 của ShopNow, ưu tiên **dùng tối đa sức mạnh của PostgreSQL đang có trước khi đẻ thêm database mới**, kèm đoạn integration test kiểm chứng truy vấn `jsonb`.

### 4.1 Đơn hàng & Danh mục sản phẩm hybrid với PostgreSQL `JSONB` + GIN

Với đơn hàng, thanh toán và tồn kho, PostgreSQL là lựa chọn mặc định nhờ transaction ACID đa bảng và truy vấn báo cáo linh hoạt. Còn với **danh mục sản phẩm** có thuộc tính biến thiên theo ngành hàng, trước khi kéo thêm một cụm MongoDB, mô hình **hybrid trên PostgreSQL** đáp ứng cực tốt: cột cố định giữ kiểu chặt + ràng buộc + tham gia chung transaction trừ kho, chỉ phần thuộc tính đặc thù ngành hàng mới đặt vào `jsonb` kèm GIN index:

```sql
CREATE TABLE products (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sku        VARCHAR(32) NOT NULL UNIQUE,
    name       TEXT NOT NULL,
    category   TEXT NOT NULL,
    price_vnd  BIGINT NOT NULL CHECK (price_vnd >= 0),
    attributes JSONB NOT NULL DEFAULT '{}'     -- {"ram_gb": 8, "color": "black"}
);

-- jsonb_path_ops gọn hơn GIN mặc định và tối ưu riêng cho toán tử chứa @>
CREATE INDEX idx_products_attrs_gin
    ON products USING gin (attributes jsonb_path_ops);

-- Lọc điện thoại RAM 8 GB: dùng trực tiếp GIN index
SELECT id, sku, name
FROM products
WHERE category = 'phone'
  AND attributes @> '{"ram_gb": 8}'::jsonb;
```

Kiểm chứng nhanh truy vấn `jsonb @>` và khả năng dùng GIN index ngay trong bài test Spring Boot + Testcontainers:

```java
@SpringBootTest
@Testcontainers
class ProductJsonbQueryIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void filterByJsonbContainmentMatchesExpectedPhone() {
        jdbc.sql("""
            INSERT INTO products (sku, name, category, price_vnd, attributes)
            VALUES ('PH-1', 'Phone X', 'phone', 12990000, '{"ram_gb":8,"color":"black"}'::jsonb),
                   ('PH-2', 'Phone Y', 'phone',  8990000, '{"ram_gb":4,"color":"white"}'::jsonb)
            """).update();

        List<String> skus = jdbc.sql("""
            SELECT sku FROM products
            WHERE category = :cat AND attributes @> CAST(:filter AS jsonb)
            """)
            .param("cat", "phone")
            .param("filter", "{\"ram_gb\": 8}")
            .query(String.class).list();

        assertThat(skus).containsExactly("PH-1");
    }
}
```

### 4.2 Khi nào dùng MongoDB: thiết kế Document chuẩn kèm `$jsonSchema`

Nếu danh mục sản phẩm phát triển thành một hệ thống CMS nội dung cực lớn với cấu trúc nhiều tầng và do một team riêng vận hành, hoặc cần lưu document đơn hàng độc lập theo mô hình đọc nguyên khối, cấu trúc document chuẩn sẽ **embed ảnh chụp** (`shipping_address`, `lines`) và **reference thực thể sống** (`customer_id`), đồng thời gắn validator chống dữ liệu rác lúc ghi:

```json
{
  "_id": 5001,
  "schema_version": 2,
  "customer_id": 42,
  "shipping_address": { "line": "12 Lý Thường Kiệt", "city": "Hà Nội" },
  "lines": [
    { "sku": "PHONE-X", "name": "Điện thoại X", "qty": 1, "price_vnd": 12990000 }
  ],
  "status": "PAID",
  "created_at": "2026-12-19T09:30:00Z"
}
```

Trên MongoDB, khai báo `validator` với `$jsonSchema` ngay lúc tạo collection (như yêu cầu `customer_id` kiểu `long`, `status` thuộc enum, `lines` là mảng tối thiểu 1 phần tử) giúp lấy lại một phần hàng rào bảo vệ dữ liệu của schema-on-write mà không đánh mất sự linh hoạt ở các trường mở rộng.

### 4.3 Lịch sử xem hàng tỉ sự kiện: Cassandra CQL thiết kế theo truy vấn

Nếu lưu lượng lịch sử xem vẫn dưới vài chục triệu dòng/tháng, bảng partition theo thời gian của PostgreSQL vẫn đơn giản về vận hành hơn. Khi đạt quy mô hàng tỉ sự kiện/tháng và ghi trải rộng nhiều máy, bảng Cassandra CQL được thiết kế khít đúng câu hỏi *"50 sản phẩm khách X vừa xem gần nhất"*:

```sql
CREATE TABLE product_views_by_user (
    user_id     bigint,
    month       text,        -- '2026-12': bucket theo tháng để giới hạn kích thước partition (<100 MB)
    viewed_at   timestamp,
    product_id  bigint,
    PRIMARY KEY ((user_id, month), viewed_at, product_id)
) WITH CLUSTERING ORDER BY (viewed_at DESC, product_id ASC)
  AND default_time_to_live = 7776000;   -- tự hết hạn sau 90 ngày

-- Đọc thẳng 1 partition đã xếp sẵn từ mới tới cũ, không cần Sort
SELECT product_id, viewed_at
FROM product_views_by_user
WHERE user_id = 42 AND month = '2026-12'
LIMIT 50;
```

Chú ý 3 kỹ thuật bắt buộc trong thiết kế trên: **(1)** ghép `(user_id, month)` làm Partition Key để người dùng hoạt động cực mạnh không làm một partition phình vượt ~100 MB (đổi lại đầu tháng code cần đọc dự phòng thêm tháng trước nếu tháng này chưa đủ 50 dòng); **(2)** đưa `product_id` vào Clustering Key vì khoá chính trùng trong Cassandra là **ghi đè im lặng** nếu 2 lượt xem trùng mili giây; **(3)** câu hỏi *"những ai đã xem sản phẩm 101?"* không hỏi được trên bảng này mà phải tạo bảng thứ hai `product_views_by_product` rồi ghi kép từ ứng dụng.

### 4.4 Thêm Search Engine (Elasticsearch) mà không làm mất nguồn sự thật

Với giỏ hàng và phiên đăng nhập, dùng **Redis** với khoá `cart:{userId}` kèm TTL; khi khách bấm thanh toán mới chuyển thành đơn hàng bền vững trong PostgreSQL. Còn với **tìm kiếm toàn văn tiếng Việt** có dấu/không dấu, lọc nhiều chiều (facet) và xếp hạng theo độ liên quan, quy trình triển khai sạch là:

1. **Thử PostgreSQL trước:** Nếu danh mục mới chỉ vài chục nghìn sản phẩm, `tsvector` + GIN + `pg_trgm` của PostgreSQL hoàn toàn đủ dùng mà không phải vận hành thêm cụm nào.
2. **Tách Elasticsearch khi vượt ngưỡng, giữ PostgreSQL làm Nguồn sự thật (Source of Truth):** Tuyệt đối không ghi giá và tồn kho trực tiếp vào Elasticsearch như kho gốc. Mọi thay đổi ở PostgreSQL ghi kèm một bản ghi sự kiện vào **bảng Outbox** trong cùng transaction (hoặc bắt **CDC qua Debezium**) đẩy sang Elasticsearch. Nhờ vậy, nếu index tìm kiếm bị lệch hoặc hỏng cụm, bạn luôn dựng lại (reindex) hoàn chỉnh từ PostgreSQL bất kỳ lúc nào.

## 5. Bẫy thường gặp và sự cố

Bốn sự cố kinh điển khi team chọn database theo trào lưu hoặc mang tư duy SQL áp máy móc sang NoSQL:

### 5.1 Đưa dữ liệu nhiều quan hệ sang Document Database

- **Triệu chứng:** Service Java phải gọi 4–5 lệnh `find()` nối tiếp nhau rồi tự ghép bằng `Map` trên RAM (tự viết "JOIN" bằng code); báo cáo kinh doanh mới phải quét sạch toàn bộ collection; dữ liệu tên khách/giá sản phẩm bị lệch giữa các collection.
- **Nguyên nhân:** Dữ liệu vốn có quan hệ chằng chịt, cập nhật đa thực thể và câu hỏi phân tích thay đổi liên tục — đúng miền sở trường của SQL chứ không phải Document.
- **Cách phát hiện:** Số lượng truy vấn `$lookup` tăng vọt, code ứng dụng chứa nhiều vòng lặp ghép dữ liệu giữa các collection hoặc nhiều tác vụ vá dữ liệu lệch tay.
- **Cách sửa:** Đưa phần lõi nghiệp vụ (đơn hàng, thanh toán, kho) về database quan hệ; chỉ giữ Document cho các thực thể tự chứa và ít tham chiếu chéo.

### 5.2 Embed mảng lớn dần không giới hạn (Unbounded Array)

- **Triệu chứng:** Document `customers` ban đầu chạy rất mượt, nhưng sau một năm các tài khoản VIP bắt đầu ghi chậm rõ rệt rồi đột ngột ném lỗi vượt giới hạn kích thước document (**16 MB** trên MongoDB).
- **Nguyên nhân:** Nhúng toàn bộ mảng lịch sử đơn hàng, bình luận hoặc log giao dịch vào bên trong document khách hàng (quan hệ 1-rất nhiều không có cận trên).
- **Cách phát hiện:** Chạy thống kê `Object.bsonsize(doc)` hoặc `$bsonSize` tìm các document lớn bất thường và tăng tuyến tính theo thời gian.
- **Cách sửa:** Tách đơn hàng ra collection riêng và dùng `customer_id` (reference); nếu thật sự cần xem nhanh trên màn hình hồ sơ, chỉ nhúng một mảng cố định có cận trên (ví dụ đúng **5 đơn gần nhất**).

### 5.3 Chọn NoSQL "để dễ scale" khi tải còn rất nhỏ

- **Triệu chứng:** Dự án tốn nhiều tháng tự cài lại ràng buộc toàn vẹn, idempotency, đối soát và báo cáo trong khi lưu lượng production thật chỉ vài trăm request/giây — chưa tới 10% ngưỡng chịu tải của một máy PostgreSQL đơn lẻ.
- **Nguyên nhân:** Tối ưu sớm cho một quy mô giả định chưa hề tồn tại và đánh giá thấp chi phí vận hành **polyglot persistence** (thêm cụm, backup, alert, upgrade, đồng bộ dữ liệu, đào tạo trực on-call).
- **Cách phát hiện:** So sánh số QPS/IOPS thực tế với khả năng của PostgreSQL và đo tỷ lệ thời gian dev dành cho việc giữ đồng bộ dữ liệu thay vì làm tính năng.
- **Cách sửa:** Luôn khởi đầu với PostgreSQL (tận dụng `jsonb`, partition, Read Replica); chỉ tách riêng một họ NoSQL chuyên dụng khi có số đo rõ ràng cho thấy nút thắt vượt ngoài thế mạnh của mô hình quan hệ.

### 5.4 Ghi song song không kiểm soát vào PostgreSQL và Elasticsearch / Cache

- **Triệu chứng:** Tìm kiếm trên web hiện giá cũ hoặc hiện sản phẩm đã hết hàng suốt nhiều giờ; không biết hệ thống nào đang giữ dữ liệu đúng.
- **Nguyên nhân:** Code service gọi `postgresRepo.save()` rồi gọi trực tiếp `esClient.index()` ở hai lời gọi mạng độc lập; khi bước sau lỗi mạng hoặc pod restart giữa chừng, hai kho phân kỳ vĩnh viễn.
- **Cách phát hiện:** So sánh ngẫu nhiên giá/tồn kho trả về từ API tìm kiếm với bảng gốc `products` trong PostgreSQL.
- **Cách sửa:** Xác định duy nhất PostgreSQL là **source of truth**, đẩy đồng bộ bất đồng bộ bền vững bằng **Transactional Outbox** hoặc **CDC (Debezium)**, và luôn có sẵn job reindex toàn bộ từ PostgreSQL.

## 6. Trade-off, so sánh và khi nào không dùng

Bảng tổng hợp đặt 5 họ database cùng Search Engine lên cùng một thước đo để chọn đúng công cụ ngay từ đầu:

| Họ Database | Cấu trúc lưu trữ | Trả lời cực tốt | Trả lời kém / Điểm yếu | Ví dụ điển hình |
|---|---|---|---|---|
| **Relational (SQL)** | Bảng chuẩn hoá + B-Tree, schema-on-write | Quan hệ phức tạp, JOIN, ACID đa bảng, câu hỏi chưa biết trước | Mở rộng **ghi** ngang qua nhiều máy khó (cần sharding) | PostgreSQL, MySQL |
| **Document** | Khối BSON/JSON lồng nhau, schema-on-read | Đọc/ghi nguyên thực thể tự chứa, cấu trúc biến thiên | JOIN đa collection, dữ liệu trùng lặp, mảng > 16 MB | MongoDB |
| **Key-Value** | Bảng băm khoá → giá trị (RAM/SSD), có TTL | Tra 1 khoá độ trễ < 1 ms, session, giỏ hàng, rate limit | Mọi truy vấn lọc theo thuộc tính không phải khoá | Redis, DynamoDB |
| **Wide-Column** | Partition key + Clustering key sắp sẵn (LSM-Tree) | Ghi khối lượng cực lớn, mở rộng ngang tuyến tính, đọc theo partition | Truy vấn ad-hoc thiếu partition key, JOIN, tổng hợp toàn bảng | Cassandra, ScyllaDB |
| **Graph** | Đỉnh & cạnh trỏ trực tiếp (index-free adjacency) | Duyệt quan hệ sâu nhiều tầng (gợi ý, chống gian lận) | Quét tổng hợp số liệu lớn toàn hệ thống | Neo4j |
| **Search Engine** | Inverted index (chỉ mục đảo ngược) | Tìm toàn văn, facet nhiều chiều, xếp hạng liên quan | Không làm nguồn sự thật, không ACID giao dịch | Elasticsearch, OpenSearch |

**Quy tắc chọn nhanh giữa Embed và Reference trong Document Database:**

| Tiêu chí | Chọn **Embed** | Chọn **Reference** |
|---|---|---|
| Quan hệ sở hữu | Thuộc trọn về cha, ít khi đứng một mình | Có vòng đời riêng, nhiều thực thể cùng trỏ tới |
| Kích thước mảng con | Nhỏ và **có giới hạn rõ** (1 đơn vài chục món) | Quan hệ 1-rất nhiều, **tăng vô hạn** theo thời gian |
| Tần suất thay đổi | Ít đổi, hoặc là **ảnh chụp tại thời điểm giao dịch** | Cập nhật độc lập và mọi nơi phải thấy giá trị mới nhất |

**Khi nào KHÔNG nên thêm một loại database mới (chống Polyglot Persistence quá đà):**
- Khi PostgreSQL hiện có kết hợp `jsonb` + GIN, full-text search hoặc bảng partition đã giải quyết gọn yêu cầu trong ngưỡng độ trễ mục tiêu.
- Khi đội ngũ chưa đủ nguồn lực vận hành thêm một cụm mới (backup/restore, giám sát, bảo mật, trực sự cố và bảo trì pipeline đồng bộ dữ liệu).

Cây quyết định nhanh khi chọn nơi lưu cho một tính năng mới:

```text
Thiết kế lưu trữ cho một nhóm dữ liệu mới?
  |-- Nhiều quan hệ, cần ACID đa bảng, câu hỏi đổi liên tục?
  |     +-- Relational (PostgreSQL); phần biến thiên dùng cột JSONB
  |-- Chỉ đọc/ghi theo 1 khoá, cần < 1 ms, chấp nhận TTL/mất tạm?
  |     +-- Key-Value (Redis)
  |-- Cần tìm toàn văn, facet, xếp hạng liên quan?
  |     +-- Search Engine (Elasticsearch) đồng bộ từ PG qua Outbox/CDC
  |-- Duyệt quan hệ sâu 3-5+ tầng (bạn của bạn, vòng gian lận)?
  |     +-- Graph (Neo4j)
  |-- Ghi hàng tỉ dòng/tháng, access pattern cố định theo 1 khoá?
  |     +-- Wide-Column (Cassandra) hoặc PG Partition nếu còn vừa sức
  +-- Thực thể tự chứa đọc nguyên khối, cấu trúc CMS rất linh hoạt?
        +-- Document (MongoDB) — hoặc PG JSONB để đỡ gánh vận hành
```

## 7. Checklist khi Review Thiết kế Kiến trúc Dữ liệu (RFC / PR)

Sáu câu hỏi kiểm tra thực chiến mỗi khi review tài liệu thiết kế hệ thống hoặc PR bổ sung datastore mới:

- **Tác giả đã liệt kê đủ danh sách Access Pattern (đọc gì, lọc theo cột nào, ghi bao nhiêu QPS, câu hỏi báo cáo nào) trước khi chốt tên database chưa?**
- **Nếu đề xuất thêm một NoSQL/Search Engine mới, đã chứng minh vì sao PostgreSQL hiện có (`jsonb`, partition, Read Replica) không đủ chưa?**
- **Đã chỉ rõ hệ thống nào là Nguồn sự thật (Source of Truth) và cơ chế đồng bộ (Outbox/CDC + cách rebuild khi lệch) chưa?**
- **Với Document DB: có mảng nào tăng vô hạn theo thời gian bị embed không, và đã khai báo `$jsonSchema` validator + `schema_version` chưa?**
- **Với Wide-Column (Cassandra): mọi câu truy vấn đã chứa Partition Key chưa, partition có chiến lược bucketing để giữ dưới ~100 MB không, và mức `R`/`W` đã thoả `R + W > RF` (nếu cần đọc nhất quán mạnh) chưa?**
- **Chi phí vận hành (backup, restore drill, monitoring, on-call) cho datastore mới đã có người chịu trách nhiệm rõ chưa?**

## 8. Góc phỏng vấn

:::interview "SQL hay NoSQL: bạn chọn database cho một hệ thống mới như thế nào?"
Không bao giờ bắt đầu bằng "loại nào nhanh hơn" mà bắt đầu từ **mô hình dữ liệu và tập Access Pattern**:

1. **Dữ liệu có nhiều quan hệ, cần transaction ACID đa thực thể, ràng buộc chặt và các câu hỏi phân tích chưa biết trước** (đơn hàng, thanh toán, sổ cái, tồn kho) → **Database quan hệ (PostgreSQL/MySQL)** làm mặc định.
2. **Access pattern cố định, đã biết trước rõ ràng và có yêu cầu đặc thù vượt điểm mạnh của SQL** → tách riêng đúng họ NoSQL tương ứng (**Polyglot Persistence**):
   - Tra theo 1 khoá tốc độ dưới mili giây, TTL (giỏ hàng, session, rate limit) → **Key-Value (Redis)**.
   - Thực thể tự chứa, cấu trúc biến thiên mạnh đọc nguyên khối → **Document (MongoDB)** (nhưng cân nhắc **PostgreSQL `jsonb` + GIN** trước để đỡ gánh vận hành).
   - Ghi hàng tỉ sự kiện/tháng, mở rộng ngang tuyến tính theo khoá phân vùng → **Wide-Column (Cassandra)**, chấp nhận thiết kế bảng theo truy vấn và ghi trùng sang nhiều bảng.
   - Tìm toàn văn/facet → **Search Engine (Elasticsearch)** làm bản sao đọc đồng bộ từ nguồn sự thật.
3. **Đánh đổi cốt lõi:** Mở rộng ghi theo chiều ngang dễ dàng ở NoSQL luôn đi kèm truy vấn kém linh hoạt hơn và mô hình nhất quán yếu hơn giữa các partition.

**Follow-up hay gặp:**
- *"Khi nào thì PostgreSQL với `jsonb` không còn đủ và bạn thực sự cần chuyển sang MongoDB?"* → Khi tài liệu trở thành một hệ thống nội dung (CMS) cực kỳ lồng ghép và thay đổi liên tục do đội riêng quản lý, hoặc lưu lượng ghi vượt ngưỡng một máy Primary PostgreSQL khiến cần cơ chế auto-sharding tích hợp sẵn của MongoDB mà không muốn tự vận hành sharding trên PostgreSQL.
- *"Bạn đồng bộ dữ liệu từ PostgreSQL sang Elasticsearch thế nào để không bị lệch khi lỗi mạng?"* → Giữ PostgreSQL làm nguồn sự thật duy nhất; không ghi kép trực tiếp từ code Service. Dùng **Transactional Outbox** (ghi bản ghi thay đổi và bảng `outbox` trong cùng 1 transaction PostgreSQL rồi worker đẩy sang Elasticsearch) hoặc **CDC qua Debezium** đọc thẳng từ WAL của PostgreSQL, kèm job reindex toàn bộ khi cần dựng lại index.

**Bị trừ điểm:** Nói chung chung "NoSQL nhanh hơn SQL", "NoSQL không có schema", hoặc đòi dùng NoSQL ngay từ đầu "để sau này dễ scale" khi tải thực tế còn rất nhỏ.
:::

:::interview "Lưu đơn hàng trong Document Database (MongoDB): bạn chọn Embed hay Reference? Trade-off là gì?"
Đi thẳng vào từng phần của đơn hàng thay vì nói chung chung:

- **Embed (nhúng vào document `orders`):** Nhúng **mảng dòng sản phẩm (`lines`)** và **địa chỉ giao hàng (`shipping_address`)**. Lý do: chúng thuộc trọn về đơn hàng, luôn được đọc cùng đơn, có giới hạn số lượng nhỏ, và quan trọng nhất là **ảnh chụp tại thời điểm đặt** (giá lúc mua và địa chỉ giao không được đổi theo sản phẩm hay hồ sơ khách sau này). Nhờ embed, đọc 1 đơn chỉ tốn 1 lần truy cập theo `_id` và cập nhật trên đơn là nguyên tử.
- **Reference (lưu ID tham chiếu):** Lưu **`customer_id`** (và `product_id` nếu cần tra thêm thông tin hiện tại). Lý do: khách hàng và sản phẩm là thực thể có vòng đời riêng, thay đổi độc lập; tuyệt đối **không** embed toàn bộ danh sách đơn hàng vào document khách hàng vì mảng tăng vô hạn sẽ làm chậm ghi và chạm giới hạn **16 MB**/document của MongoDB.

**Follow-up hay gặp:**
- *"Nếu lỡ embed một trường thay đổi được (ví dụ tên hiển thị tác giả) vào hàng nghìn document, bạn cập nhật sao cho an toàn?"* → Nếu không cần nhất quán tức thời tuyệt đối, cập nhật bảng gốc trước rồi phát sự kiện (Kafka/Outbox) để worker chạy cập nhật bất đồng bộ theo từng lô nhỏ có cơ chế idempotent + retry (chấp nhận *eventual consistency* vài giây). Tránh bọc hàng nghìn document vào một multi-document transaction vì dễ chạm giới hạn timeout 60 giây và gây tranh chấp lock diện rộng.
- *"Dấu hiệu nào cho thấy đơn hàng nên đưa ngược về Database quan hệ?"* → Khi phần lớn thao tác đặt hàng phải chạy transaction trải nhiều collection (trừ tồn kho, giữ voucher, tạo thanh toán, ghi sổ cái) kèm yêu cầu báo cáo chéo liên tục giữa các collection khiến ứng dụng phải lạm dụng `$lookup` hoặc tự viết logic JOIN bằng code.

**Bị trừ điểm:** Embed toàn bộ lịch sử đơn vào document khách hàng, hoặc reference mọi thứ rồi tự viết "JOIN" bằng hàng loạt truy vấn rời rạc ở tầng ứng dụng.
:::

## Key takeaways

- Chọn database dựa trên mô hình dữ liệu và **access pattern**, không theo xu hướng: SQL mạnh cho câu hỏi chưa biết trước, NoSQL mạnh cho câu hỏi đã biết trước.
- Relational mạnh toàn vẹn/ACID; Document mạnh đọc nguyên khối; Key-Value mạnh tra 1 khoá < 1 ms; Wide-Column mạnh ghi ngang; Graph mạnh duyệt nhiều tầng.
- Trong Document DB: **embed** dữ liệu thuộc cha, có giới hạn hoặc ảnh chụp lịch sử; **reference** thực thể có vòng đời riêng và tránh mảng vô hạn (> 16 MB).
- Schema-on-read không làm schema biến mất mà đẩy sang code đọc: cần đánh phiên bản document và bật `$jsonSchema` validator để chặn dữ liệu sai lúc ghi.
- Wide-Column (Cassandra) thiết kế bảng theo từng câu truy vấn (ghi trùng nhiều bảng), cần partition key trong `WHERE` và thoả `R + W > RF` để đọc nhất quán mạnh.
- Bắt đầu với PostgreSQL (`jsonb` + GIN cho phần linh hoạt); khi thêm Search Engine hay Cache, giữ PostgreSQL làm nguồn sự thật và đồng bộ qua Outbox/CDC.
