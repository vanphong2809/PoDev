---
id: art-database-sql-vs-nosql
slug: database-sql-vs-nosql
title: "SQL hay NoSQL: chọn database theo mô hình dữ liệu và kiểu truy vấn"
summary: "Database quan hệ, document, key-value và wide-column khác nhau ở mô hình dữ liệu, cách truy vấn, nhất quán và mở rộng ra sao; embed hay reference trong document database; và cách chọn database cho từng phần của hệ thống."
topic: database
subtopic: "Data modeling"
level: intermediate
readTimeMin: 24
tags: [sql, nosql, mongodb, document-database, key-value, data-modeling, embed-vs-reference]
updatedAt: 2026-11-13
relatedQuestions: [q-database-21, q-database-22]
relatedArticles: [database-relational-basics, database-partitioning-sharding]
---

"Dùng PostgreSQL hay MongoDB?" là câu hỏi xuất hiện ở hầu hết buổi thiết kế hệ thống mới, và cũng là câu phỏng vấn mà câu trả lời "NoSQL nhanh hơn, dễ scale hơn" bị trừ điểm ngay. Lựa chọn đúng không dựa vào xu hướng mà dựa vào **dữ liệu trông như thế nào** và **bạn sẽ hỏi nó những câu gì**. Bài này so sánh các họ database qua chính dữ liệu của ShopNow.

## 1. Tổng quan: SQL và NoSQL là gì và tại sao phải chọn có lý do

Mục này trả lời: các họ database khác nhau ở đâu, mỗi họ sinh ra để giải quyết vấn đề gì, và cái giá khi chọn sai.

### 1.1 Vấn đề cần giải quyết

**ShopNow** cần lưu nhiều loại dữ liệu rất khác nhau:

- Đơn hàng, thanh toán, tồn kho: phải chính xác tuyệt đối, cập nhật nhiều bảng cùng lúc.
- Danh mục sản phẩm: mỗi ngành hàng có thuộc tính riêng (điện thoại có RAM, quần áo có size, màu); thuộc tính thay đổi liên tục.
- Giỏ hàng và phiên đăng nhập: đọc ghi rất nhiều, theo một khoá, mất cũng không sao.
- Lịch sử xem sản phẩm: hàng tỉ sự kiện mỗi tháng, chỉ ghi thêm, đọc theo người dùng và thời gian.

Hai sai lầm đội từng mắc: đưa giỏ hàng vào PostgreSQL làm bảng `carts` bị ghi hàng nghìn lần mỗi giây và phình to vì MVCC; và thử đưa đơn hàng sang một document database "cho linh hoạt", rồi phải tự viết logic giữ nhất quán giữa đơn hàng và tồn kho.

### 1.2 SQL và NoSQL là gì

- **SQL / quan hệ**: dữ liệu trong bảng có schema cố định, liên kết bằng khoá, truy vấn linh hoạt bằng SQL với JOIN, ràng buộc và transaction mạnh (PostgreSQL, MySQL).
- **NoSQL** là tên chung cho các database không theo mô hình quan hệ, mỗi loại tối ưu cho một kiểu dữ liệu và truy vấn:
  - **Document**: lưu "tài liệu" JSON lồng nhau; một document chứa trọn một thực thể kèm dữ liệu con (MongoDB).
  - **Key-value**: lưu giá trị theo khoá, đọc ghi theo khoá cực nhanh (Redis, DynamoDB ở dạng đơn giản).
  - **Wide-column**: bảng phân tán khổng lồ, dữ liệu được tổ chức theo khoá phân vùng và khoá sắp xếp, ghi khối lượng rất lớn (Cassandra).
  - **Graph**: nút và cạnh, truy vấn quan hệ nhiều tầng (Neo4j).

Hình dung cách cất đồ trong một căn hộ. Tủ hồ sơ có ngăn đánh số và phiếu tham chiếu chéo (quan hệ): tìm gì cũng được nhưng phải tra qua vài ngăn. Hộp đựng trọn một bộ đồ (document): lấy ra là đủ, nhưng nếu cùng một chiếc áo nằm trong năm hộp thì sửa phải sửa năm chỗ. Móc chìa khoá có đánh số (key-value): lấy theo số cực nhanh, không tìm theo màu được. Phép so sánh dừng ở chỗ: các database hiện đại pha trộn nhau (PostgreSQL có `jsonb`, MongoDB có transaction), nên ranh giới không còn tuyệt đối.

```text
 Quan hệ:   orders --< order_lines >-- products,  orders >-- customers   (JOIN khi đọc)
 Document:  { order_id, customer: {...}, lines: [{sku, qty, price}, ...] }   (đọc một lần)
 Key-value: "cart:42" -> {...}                                            (đọc theo khoá)
 Wide-col:  partition = user_id, sort = viewed_at -> product_id           (đọc theo phân vùng)
```

### 1.3 Dùng để làm gì

- **Quan hệ**: dữ liệu nghiệp vụ cần chính xác, nhiều quan hệ, truy vấn đa dạng (đơn hàng, thanh toán, kho).
- **Document**: thực thể tự chứa, cấu trúc lồng và thay đổi (danh mục sản phẩm, nội dung CMS).
- **Key-value**: cache, phiên, giỏ hàng, bộ đếm, rate limit.
- **Wide-column**: chuỗi sự kiện khối lượng lớn đọc theo khoá (lịch sử xem, IoT, log).
- **Search engine** (Elasticsearch): tìm kiếm toàn văn, lọc nhiều chiều (chủ đề riêng).

### 1.4 Vì sao không có lựa chọn "tốt nhất"

| | Quan hệ | Document | Key-value | Wide-column |
|---|---|---|---|---|
| Mô hình | Bảng, khoá, ràng buộc | Tài liệu JSON lồng | Khoá → giá trị | Phân vùng + khoá sắp xếp |
| Truy vấn | Linh hoạt, JOIN, tổng hợp | Theo document, index trên trường | Chỉ theo khoá | Theo khoá phân vùng, thiết kế trước |
| Transaction nhiều thực thể | Mạnh | Có (MongoDB 4.0+), dùng hạn chế | Hạn chế | Hạn chế |
| Schema | Cố định, thay đổi qua migration | Linh hoạt | Không có | Theo bảng |
| Mở rộng ghi theo chiều ngang | Khó hơn (sharding thủ công hoặc giải pháp riêng) | Sharding tích hợp | Dễ | Rất dễ |
| Sai lầm khi chọn sai | Ghi khối lượng cực lớn bị nghẽn | Tự giữ nhất quán dữ liệu trùng | Không truy vấn được | Truy vấn mới phải thiết kế lại bảng |

**Khi nào không nên thêm một loại database mới:** khi database hiện có đã đáp ứng được với chi phí chấp nhận được. Mỗi hệ thống mới là thêm vận hành, sao lưu, giám sát và một nguồn dữ liệu phải đồng bộ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình quan hệ và SQL cốt lõi](database-relational-basics) và [Transaction và ACID](database-transactions-acid).

- **Mục 2**: thuật ngữ (schema-on-read, embed, reference, partition key, polyglot persistence...).
- **Mục 3**: đọc một đơn hàng trong từng mô hình; cái giá của dữ liệu trùng trong document; mở rộng ghi.
- **Mục 4**: thiết kế dữ liệu cho bốn nhu cầu của ShopNow; `jsonb` trong PostgreSQL.
- **Mục 5–6**: các bẫy; cây quyết định chọn database.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được loại database cho từng phần hệ thống kèm lý do, và quyết định được embed hay reference trong document database.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Schema-on-write** | Dữ liệu phải khớp schema khi ghi | Bảng PostgreSQL |
| **Schema-on-read** | Ghi tự do, ứng dụng hiểu cấu trúc khi đọc | Document MongoDB |
| **Embed** | Lưu dữ liệu con bên trong document cha | Dòng sản phẩm nằm trong document đơn hàng |
| **Reference** | Lưu id trỏ tới document khác | Đơn hàng lưu `customer_id` |
| **Partition key** | Khoá quyết định dữ liệu nằm ở node nào | `user_id` của lịch sử xem |
| **Access pattern** | Danh sách câu hỏi ứng dụng sẽ hỏi dữ liệu | "Lấy 50 sản phẩm xem gần nhất của user" |
| **Denormalization** | Lưu trùng để đọc nhanh | Tên khách lưu trong mỗi đơn |
| **Polyglot persistence** | Dùng nhiều loại database cho các phần khác nhau | PostgreSQL + Redis + Elasticsearch |
| **`jsonb`** | Kiểu JSON nhị phân của PostgreSQL, có index GIN | `products.attributes` |

**Mô hình tư duy:** database quan hệ tối ưu cho **câu hỏi chưa biết trước** (truy vấn linh hoạt trên dữ liệu chuẩn hoá). NoSQL tối ưu cho **câu hỏi đã biết trước** (dữ liệu được sắp đặt sẵn theo cách sẽ đọc). Câu hỏi then chốt khi chọn: bạn đã biết rõ các access pattern chưa, và chúng có ổn định không?

## 3. Cơ chế hoạt động

Mục này so sánh hai mô hình phổ biến nhất (quan hệ và document) qua cùng một nhu cầu, rồi xem cái giá của mỗi bên.

### 3.1 Đọc một đơn hàng: JOIN so với một document

Trang chi tiết đơn hàng cần: thông tin đơn, tên khách, các dòng sản phẩm kèm tên sản phẩm.

```flow
title: Đọc chi tiết đơn hàng: mô hình quan hệ so với document
actors: OrderService, PostgreSQL, MongoDB
OrderService -> PostgreSQL: SELECT ... FROM orders JOIN customers JOIN order_lines JOIN products | Một câu SQL ghép bốn bảng chuẩn hoá.
PostgreSQL -> PostgreSQL: tra index của từng bảng và ghép dòng | Mỗi bảng đóng góp phần của mình; tên khách và tên sản phẩm chỉ lưu một nơi.
PostgreSQL --> OrderService: 1 đơn + 3 dòng | Dữ liệu luôn mới nhất vì không có bản sao nào.
OrderService -> MongoDB: findOne({ _id: 5001 }) | Mô hình document: đơn hàng là một document chứa sẵn khách và các dòng.
MongoDB --> OrderService: 1 document hoàn chỉnh | Một lần đọc theo khoá, không ghép gì; nhanh và đơn giản cho đúng câu hỏi này.
note: Đọc theo đúng hình dạng đã lưu thì document thắng; câu hỏi khác hình dạng (doanh thu theo ngành hàng) thì quan hệ thắng
```

Hai bên làm những việc khác nhau bên dưới:

1. **PostgreSQL** đi index khoá chính của `orders` để lấy một dòng, rồi với mỗi bảng còn lại đi index tương ứng (`customers.id`, `order_lines` theo `order_id`, `products.id`). Tổng cộng khoảng chục page index và vài page dữ liệu, hầu hết đã nằm trong cache. Với một đơn hàng, chênh lệch so với đọc một document thường chỉ là phần nhỏ của một mili giây; JOIN chỉ thành vấn đề khi ghép **rất nhiều** dòng hoặc thiếu index.
2. **MongoDB** (bộ lưu trữ WiredTiger) lưu mỗi document dưới dạng **BSON** (JSON nhị phân, có thêm kiểu ngày, số nguyên 64 bit, thập phân) trong một B-Tree; index `_id` trỏ tới document. Một lần đọc theo `_id` là một lần đi index và một lần đọc document, trả về nguyên khối.

Lợi thế thật của document không nằm ở tốc độ JOIN, mà ở chỗ **hình dạng lưu trùng hình dạng dùng**: code đọc một đối tượng lồng nhau và trả thẳng về API, không ánh xạ nhiều bảng. Giới hạn đi kèm: một document tối đa **16 MB**, và mỗi lần sửa một phần nhỏ, bộ lưu trữ vẫn ghi lại cả document; document càng lớn, ghi càng tốn. MongoDB có `$lookup` để ghép collection, nhưng nó không được tối ưu bằng JOIN của database quan hệ và bị hạn chế khi collection được shard.

### 3.2 Cái giá của dữ liệu trùng trong document

Document nhanh khi đọc vì dữ liệu được **lưu sẵn theo hình dạng sẽ đọc**, nghĩa là thường **trùng lặp**. Khi dữ liệu trùng thay đổi, ứng dụng phải tự cập nhật mọi bản sao:

```flow
title: Khách đổi số điện thoại khi thông tin khách được embed trong đơn hàng
actors: CustomerService, MongoDB
CustomerService -> MongoDB: updateOne(customers, phone mới) | Cập nhật document khách hàng.
CustomerService -> MongoDB: updateMany(orders có customer_id = 42, customer.phone mới) | Phải cập nhật thêm 312 document đơn hàng đang chứa bản sao số điện thoại.
MongoDB -x CustomerService: lỗi mạng sau khi cập nhật 120 document | Không bọc trong transaction thì dữ liệu ở trạng thái nửa cũ nửa mới.
note: Câu hỏi thiết kế: số điện thoại trên đơn là "số tại thời điểm đặt" (nên embed, không cập nhật) hay "số hiện tại" (nên reference)?
```

Sơ đồ chỉ ra quy tắc chọn **embed hay reference**: embed những gì là **một phần của thực thể** và được đọc cùng nhau (dòng sản phẩm của đơn, địa chỉ giao hàng **tại thời điểm đặt**); reference những gì có **vòng đời riêng** và thay đổi độc lập (thông tin hiện tại của khách, sản phẩm).

**Tính nguyên tử trong MongoDB.** Một thao tác ghi trên **một document** luôn nguyên tử, kể cả khi nó sửa nhiều trường lồng nhau; đó là lý do thiết kế document hướng tới việc gom dữ liệu thay đổi cùng nhau vào một document. Transaction trải **nhiều document** có từ MongoDB 4.0 (replica set) và 4.2 (cụm shard), với các giới hạn: transaction mặc định bị huỷ sau 60 giây (`transactionLifetimeLimitSeconds`), tốn hơn ghi đơn lẻ, và khi chạm tới nhiều shard thì phải phối hợp bằng commit hai pha. Dùng được, nhưng nếu phần lớn thao tác nghiệp vụ cần transaction nhiều document, đó là tín hiệu dữ liệu hợp với mô hình quan hệ hơn.

**Schema vẫn tồn tại, chỉ đổi chỗ.** Database quan hệ kiểm tra schema **lúc ghi** (schema-on-write): dòng sai kiểu bị từ chối. Document database mặc định chấp nhận mọi document, và schema nằm **trong code đọc** (schema-on-read): mỗi đoạn code đọc phải xử lý cả document cũ thiếu trường lẫn document mới. Sau vài năm, một collection có thể chứa năm "phiên bản" document khác nhau. MongoDB cho phép khai báo kiểm tra bằng JSON Schema (`$jsonSchema` trong `validator` của collection) để lấy lại một phần đảm bảo lúc ghi.

### 3.3 Mở rộng ghi theo chiều ngang

Database quan hệ truyền thống chạy trên **một máy chính** cho việc ghi; mở rộng đọc bằng replica (bài Replication) dễ, mở rộng ghi phải sharding (bài Partitioning và sharding) với nhiều đánh đổi. Nhiều NoSQL được thiết kế phân tán từ đầu: dữ liệu được chia theo **partition key** ra nhiều node, ghi được phân tán tự nhiên. Đổi lại, truy vấn **không** theo partition key phải hỏi mọi node, và transaction trải nhiều partition bị hạn chế hoặc đắt. Đây là đánh đổi cốt lõi: **mở rộng dễ đi kèm truy vấn kém linh hoạt**.

Cách một hệ phân tán như Cassandra đặt và đọc dữ liệu (rút gọn):

1. **Băm partition key** thành một số (token). Mỗi node phụ trách một số khoảng token trên một "vòng" (consistent hashing); thêm node chỉ phải chuyển một phần dữ liệu, không xáo trộn toàn bộ.
2. **Nhân bản:** mỗi partition được lưu trên `RF` node (replication factor, thường là 3) để chịu được node chết.
3. **Ghi:** node điều phối gửi bản ghi tới cả `RF` bản sao, chờ đủ số xác nhận theo **mức nhất quán** của thao tác (`ONE`, `QUORUM`, `ALL`). Mỗi node ghi vào commit log và bảng trong bộ nhớ, rồi định kỳ xả xuống file bất biến (SSTable); việc ghi vì vậy rất nhanh.
4. **Đọc:** hỏi đủ số bản sao theo mức nhất quán, lấy phiên bản mới nhất theo dấu thời gian. Với `RF = 3`, đọc và ghi cùng ở `QUORUM` (2 node) đảm bảo luôn có ít nhất một node chung giữa hai tập, nên đọc thấy bản ghi mới nhất (`R + W > RF`).
5. **Truy vấn không có partition key** không biết hỏi node nào, nên phải hỏi tất cả; Cassandra mặc định từ chối các truy vấn như vậy trừ khi thêm `ALLOW FILTERING`.

Hệ quả: dữ liệu phải được **sắp đặt trước theo câu truy vấn**. Cần đọc lịch sử xem theo người dùng và cũng cần đọc theo sản phẩm thì tạo **hai bảng** chứa cùng dữ liệu với hai partition key khác nhau, và ứng dụng ghi vào cả hai. Partition key chọn sai (một khách hàng doanh nghiệp chiếm 30% dữ liệu) tạo **partition nóng**: một nhóm node gánh phần lớn tải trong khi phần còn lại rảnh.

### 3.4 Các họ NoSQL và câu hỏi mỗi họ trả lời tốt

| Họ | Mô hình | Trả lời tốt | Trả lời kém | Ví dụ |
|---|---|---|---|---|
| Key-value | Khoá → giá trị không trong suốt | "Giá trị của khoá X?" với độ trễ dưới mili giây | Mọi thứ không theo khoá | Redis, DynamoDB (cơ bản) |
| Document | Khoá → document lồng nhau, có index trên trường | Đọc/ghi nguyên một thực thể; lọc theo vài trường có index | Ghép nhiều collection, transaction nhiều thực thể | MongoDB |
| Wide-column | Partition key → các dòng sắp theo clustering key | Ghi khối lượng cực lớn; đọc theo partition và khoảng clustering | Truy vấn ad hoc, tổng hợp toàn bảng | Cassandra, ScyllaDB |
| Graph | Đỉnh và cạnh | Truy vấn nhiều bước quan hệ ("bạn của bạn mua gì") | Tổng hợp số liệu lớn | Neo4j |
| Search engine | Index đảo trên văn bản | Tìm kiếm toàn văn, xếp hạng theo độ liên quan, lọc nhiều chiều | Là nguồn dữ liệu gốc, cập nhật liên tục từng trường | Elasticsearch, OpenSearch |

Đọc bảng theo cột "Trả lời kém" quan trọng không kém: chọn một họ là chấp nhận rằng những câu hỏi đó sẽ khó hoặc phải giải bằng hệ thống khác.

## 4. Sử dụng trong thực tế

Phần này thiết kế dữ liệu cho bốn nhu cầu của ShopNow ở mục 1.1.

### 4.1 Đơn hàng, thanh toán, tồn kho: PostgreSQL

Dữ liệu nhiều quan hệ, cần transaction trải nhiều bảng (tạo đơn và trừ kho cùng lúc), cần ràng buộc, cần báo cáo đa dạng: database quan hệ. Schema như bài Mô hình quan hệ; đặt hàng trong một transaction như bài Transaction.

Liệt kê access pattern thật của dữ liệu này cho thấy vì sao:

| Câu hỏi | Tần suất | Chạm tới |
|---|---|---|
| Đặt hàng: tạo đơn, trừ kho, giữ voucher | Rất cao | `orders`, `order_lines`, `inventory`, `vouchers` trong **một** transaction |
| Chi tiết đơn của khách | Cao | `orders` + `order_lines` + `products` |
| Đơn chờ xử lý theo kho | Cao | `orders` lọc theo `warehouse_id`, `status` |
| Doanh thu theo ngành hàng, theo tỉnh, theo tuần | Hằng ngày, đổi liên tục theo yêu cầu kinh doanh | Mọi bảng, nhóm theo nhiều chiều |
| Đối soát thanh toán với cổng thanh toán | Hằng ngày | `payments` ghép `orders` |

Dòng đầu cần transaction nhiều thực thể với ràng buộc; dòng thứ tư là câu hỏi **chưa biết trước**. Hai đặc điểm này là thế mạnh của database quan hệ và là điểm yếu của mọi họ NoSQL trong bảng ở mục 3.4.

### 4.2 Danh mục sản phẩm: PostgreSQL với `jsonb`, hoặc document database

Thuộc tính khác nhau theo ngành hàng. Trước khi thêm một database mới, `jsonb` của PostgreSQL thường đủ: cột cố định cho những gì mọi sản phẩm đều có, `jsonb` cho phần linh hoạt.

```sql
CREATE TABLE products (
    id          bigserial PRIMARY KEY,
    sku         text NOT NULL UNIQUE,
    name        text NOT NULL,
    category    text NOT NULL,
    price_vnd   bigint NOT NULL CHECK (price_vnd >= 0),
    attributes  jsonb NOT NULL DEFAULT '{}'           -- {"ram_gb": 8, "color": "black"}
);
CREATE INDEX products_attributes_gin ON products USING gin (attributes jsonb_path_ops);

SELECT id, name FROM products
WHERE category = 'phone' AND attributes @> '{"ram_gb": 8}';
```

Giá, tồn kho vẫn là cột có ràng buộc; chỉ phần thật sự linh hoạt mới vào `jsonb`. Nếu danh mục phát triển thành hệ thống nội dung phức tạp (mô tả nhiều tầng, nhiều phiên bản, đội riêng quản lý), một document database là lựa chọn hợp lý.

Nếu dùng MongoDB, một document sản phẩm và một document đơn hàng có thể trông như sau, với quyết định embed/reference rõ ràng:

```json
{
  "_id": 5001,
  "customer_id": 42,
  "shipping_address": { "line": "12 Lý Thường Kiệt", "city": "Hà Nội" },
  "lines": [
    { "sku": "PHONE-X", "name": "Điện thoại X", "qty": 1, "price_vnd": 12990000 }
  ],
  "status": "PAID",
  "created_at": "2026-11-13T09:30:00Z"
}
```

`customer_id` là reference (thông tin khách hiện tại sống ở chỗ khác); `shipping_address` và `lines` được embed vì đó là **ảnh chụp tại thời điểm đặt hàng**, không bao giờ cần cập nhật theo dữ liệu gốc.

### 4.3 Giỏ hàng và phiên: key-value (Redis)

Đọc ghi theo một khoá (`cart:{userId}`), rất nhiều lần, có thời hạn sống, mất cũng không nghiêm trọng: Redis với TTL. Khi khách đặt hàng, nội dung giỏ được chuyển thành đơn hàng trong PostgreSQL. Chủ đề Redis đi sâu cách thiết kế.

### 4.4 Lịch sử xem sản phẩm: wide-column hoặc bảng partition

Hàng tỉ sự kiện, chỉ ghi thêm, luôn đọc theo `user_id` và thời gian giảm dần. Với Cassandra, bảng được thiết kế **theo đúng câu truy vấn**: partition key `user_id`, clustering key `viewed_at DESC`. Nếu khối lượng còn nằm trong khả năng của PostgreSQL, bảng partition theo thời gian kèm index `(user_id, viewed_at)` là lựa chọn đơn giản hơn về vận hành (bài Partitioning).

Định nghĩa bảng Cassandra (CQL) cho câu hỏi "50 sản phẩm khách vừa xem gần nhất":

```sql
CREATE TABLE product_views_by_user (
    user_id     bigint,
    month       text,          -- '2026-11': chia partition theo tháng để partition không lớn vô hạn
    viewed_at   timestamp,
    product_id  bigint,
    PRIMARY KEY ((user_id, month), viewed_at, product_id)
) WITH CLUSTERING ORDER BY (viewed_at DESC, product_id ASC)
  AND default_time_to_live = 7776000;   -- tự xoá sau 90 ngày

SELECT product_id, viewed_at
FROM product_views_by_user
WHERE user_id = 42 AND month = '2026-11'
LIMIT 50;
```

Các quyết định trong thiết kế:

1. **Partition key `(user_id, month)`** thay vì chỉ `user_id`: một người dùng hoạt động nhiều có thể tạo hàng triệu lượt xem; partition nên giữ dưới khoảng 100 MB để đọc và sửa chữa hiệu quả. Đổi lại, đầu tháng ứng dụng có thể phải đọc thêm partition của tháng trước khi tháng này chưa đủ 50 dòng.
2. **`product_id` trong clustering key** để hai lượt xem cùng mili giây không ghi đè nhau (khoá chính trùng trong Cassandra là ghi đè, không báo lỗi).
3. **TTL ở mức bảng** xoá dữ liệu cũ tự động, thay vì job xoá. Dữ liệu xoá tạo "tombstone" phải được dọn khi compaction; đọc qua nhiều tombstone làm chậm truy vấn, nên mẫu đọc nên tránh quét qua vùng dữ liệu đã hết hạn.
4. Câu hỏi "ai đã xem sản phẩm 101" **không** trả lời được bằng bảng này; cần bảng thứ hai `product_views_by_product`, ghi kép từ ứng dụng.

### 4.5 Quy trình chọn database cho một nhu cầu mới

Khi ShopNow cần tính năng **tìm kiếm sản phẩm** (gõ "tai nghe chống ồn", lọc theo giá, thương hiệu, sắp theo độ liên quan), đi qua các bước:

1. **Viết ra câu hỏi và tần suất:** tìm toàn văn tiếng Việt có dấu và không dấu, lọc nhiều chiều, đếm số kết quả theo từng bộ lọc (facet); hàng trăm truy vấn mỗi giây.
2. **Thử với công cụ đang có:** PostgreSQL có full-text search (`tsvector`, GIN) và extension `pg_trgm` cho tìm gần đúng. Đủ cho danh mục vài chục nghìn sản phẩm và yêu cầu xếp hạng đơn giản.
3. **Xác định điểm vượt khả năng:** xếp hạng theo nhiều tín hiệu, phân tích từ tiếng Việt, facet nhanh trên hàng triệu sản phẩm, gợi ý khi gõ: search engine như Elasticsearch làm tốt hơn hẳn.
4. **Quyết định nguồn sự thật:** PostgreSQL vẫn là nơi lưu sản phẩm; Elasticsearch chỉ là **bản sao để tìm kiếm**, có thể dựng lại từ đầu bất kỳ lúc nào.
5. **Thiết kế đồng bộ:** thay đổi sản phẩm được ghi vào bảng outbox trong cùng transaction, một tiến trình đọc outbox (hoặc CDC qua Debezium) cập nhật Elasticsearch. Chấp nhận kết quả tìm kiếm chậm hơn dữ liệu gốc vài giây.
6. **Tính chi phí vận hành:** thêm một cụm cần giám sát, sao lưu (hoặc dựng lại), nâng cấp, và người biết vận hành nó.

Bước 2 và bước 6 là hai bước hay bị bỏ qua: nhiều hệ thống thêm database mới cho một nhu cầu mà database hiện có đã đáp ứng được, rồi trả chi phí vận hành nó suốt nhiều năm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc chọn database theo xu hướng thay vì theo access pattern.

### 5.1 Dùng document database cho dữ liệu nhiều quan hệ

- **Triệu chứng:** ứng dụng tự viết "JOIN" bằng nhiều lần đọc; dữ liệu trùng lệch nhau; báo cáo phải đọc toàn bộ collection.
- **Nguyên nhân:** dữ liệu vốn có nhiều quan hệ và truy vấn đa dạng.
- **Cách sửa:** đưa phần dữ liệu đó về database quan hệ; chỉ giữ document cho thực thể tự chứa.

### 5.2 Embed mảng lớn dần không giới hạn

- **Triệu chứng:** document của khách hàng chứa mảng toàn bộ đơn hàng; ghi chậm dần, chạm giới hạn kích thước document (16 MB với MongoDB).
- **Nguyên nhân:** embed quan hệ một–nhiều không giới hạn.
- **Cách sửa:** chỉ embed tập con có giới hạn; quan hệ một–rất nhiều dùng reference.

### 5.3 Chọn NoSQL "để dễ scale" khi chưa cần

- **Triệu chứng:** mất nhiều công tự cài ràng buộc, transaction, báo cáo; tải thật vẫn nhỏ hơn nhiều so với khả năng một máy PostgreSQL.
- **Nguyên nhân:** tối ưu cho một quy mô chưa tồn tại.
- **Cách sửa:** bắt đầu với database quan hệ; tách phần có access pattern đặc thù sang hệ thống chuyên dụng khi có số liệu chứng minh.

:::pitfall Schema linh hoạt không có nghĩa là không có schema
"Schema-on-read" chỉ dời schema từ database sang code: mọi phiên bản code phải hiểu mọi hình dạng document từng được ghi. Không có kế hoạch quản lý phiên bản dữ liệu, sau vài năm collection chứa hàng chục biến thể và không ai chắc trường nào luôn tồn tại.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Cây quyết định:**

```text
Dữ liệu có nhiều quan hệ, cần transaction nhiều thực thể, truy vấn đa dạng?
  có    -> database quan hệ (PostgreSQL); phần linh hoạt dùng jsonb
  không -> Truy vấn chỉ theo một khoá, cần cực nhanh, chấp nhận mất?
             có    -> key-value (Redis)
             không -> Thực thể tự chứa, đọc nguyên khối, cấu trúc thay đổi?
                        có    -> document database
                        không -> Khối lượng ghi cực lớn, access pattern cố định theo khoá?
                                   có    -> wide-column (hoặc PostgreSQL partition nếu vừa sức)
                                   không -> database quan hệ
```

**Embed hay reference:**

| Embed khi | Reference khi |
|---|---|
| Dữ liệu con thuộc về cha, đọc cùng nhau | Dữ liệu có vòng đời riêng, được cập nhật độc lập |
| Số phần tử có giới hạn nhỏ | Một–rất nhiều, không giới hạn |
| Là ảnh chụp tại một thời điểm (địa chỉ giao hàng lúc đặt) | Cần luôn là giá trị hiện tại (thông tin khách) |

## 7. Góc phỏng vấn

Câu hỏi SQL vs NoSQL là câu mở về thiết kế; câu trả lời tốt luôn bắt đầu từ access pattern.

:::interview "SQL hay NoSQL: bạn chọn thế nào?"
Bắt đầu từ dữ liệu và câu hỏi: dữ liệu có nhiều quan hệ, cần transaction nhiều thực thể và truy vấn chưa biết trước thì quan hệ; access pattern cố định theo khoá và cần mở rộng ghi lớn thì NoSQL phù hợp loại tương ứng (key-value, document, wide-column). Nêu đánh đổi: mở rộng ngang dễ đi kèm truy vấn kém linh hoạt và nhất quán yếu hơn giữa các partition. Nói về polyglot persistence nhưng cân nhắc chi phí vận hành; PostgreSQL với `jsonb` thường đủ cho phần linh hoạt. Bị trừ điểm: "NoSQL nhanh hơn" hoặc "NoSQL không có schema".
:::

:::interview "Lưu đơn hàng trong document database: embed hay reference?"
Embed các dòng sản phẩm và địa chỉ giao hàng vì là ảnh chụp tại thời điểm đặt, đọc cùng đơn, có giới hạn; reference khách hàng và sản phẩm hiện tại vì có vòng đời riêng. Tránh embed mảng không giới hạn (mọi đơn trong document khách). Điểm cộng: chỉ ra chi phí cập nhật dữ liệu trùng và giới hạn kích thước document.
:::

## Key takeaways

- Chọn database theo mô hình dữ liệu và access pattern, không theo xu hướng.
- Database quan hệ mạnh ở ràng buộc, transaction và truy vấn chưa biết trước; NoSQL mạnh ở access pattern cố định và mở rộng ngang.
- Document nhanh khi đọc đúng hình dạng đã lưu, đổi lại phải tự giữ nhất quán dữ liệu trùng.
- Embed dữ liệu thuộc về cha và có giới hạn; reference dữ liệu có vòng đời riêng.
- `jsonb` của PostgreSQL thường đủ cho phần dữ liệu linh hoạt; mỗi database mới là thêm chi phí vận hành.
