---
id: art-system-design-data-storage
slug: system-design-data-storage
title: "Chọn kho dữ liệu trong system design: SQL, NoSQL, cache, search và object storage"
summary: "Mỗi loại kho dữ liệu giỏi ở kiểu truy cập nào, chọn theo câu hỏi truy vấn thay vì theo mốt, read replica và độ trễ sao chép, sharding ở mức khái niệm, và ghép nhiều kho mà không mất nguồn sự thật."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 32
tags: [database, sql, nosql, read-replica, sharding, polyglot-persistence]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-49, q-system-design-50]
relatedArticles: [system-design-fundamentals, system-design-caching, system-design-media-storage, system-design-caching-strategies]
---

Trong một bài system design, sau khi vẽ xong các service, câu hỏi tiếp theo luôn là "dữ liệu lưu ở đâu". Trả lời "MongoDB vì nó scale tốt" hay "PostgreSQL cho tất cả" mà không lý do đều bị trừ điểm. Mỗi loại kho dữ liệu được tối ưu cho một kiểu đọc ghi; chọn đúng giúp hệ thống đơn giản và nhanh, chọn sai thì phải viết bù rất nhiều code và vẫn chậm. Bài này giúp bạn chọn kho dữ liệu theo câu hỏi mà hệ thống cần trả lời, hiểu read replica và sharding ở mức đủ để thiết kế, và ghép nhiều kho mà không mất dữ liệu.

## 1. Tổng quan: chọn kho dữ liệu là gì và tại sao quan trọng

Mục này trả lời: các loại kho dữ liệu khác nhau ở đâu, vì sao không có kho nào tốt nhất cho mọi việc, và khi nào nên dùng một kho cho nhiều việc.

### 1.1 Vấn đề cần giải quyết

**ShopNow** lưu mọi thứ trong một PostgreSQL. Khi hệ thống lớn lên, ba tính năng gặp khó:

- **Tìm kiếm sản phẩm** bằng `WHERE name ILIKE '%áo khoác%'`: không dùng được index, quét 2 triệu dòng, mất 3 giây, không xếp hạng được kết quả "liên quan nhất", không hiểu "ao khoac" (không dấu) là "áo khoác".
- **Giỏ hàng của khách vãng lai** được ghi vào bảng `carts` mỗi lần thêm bớt sản phẩm: hàng trăm nghìn lượt ghi mỗi giờ cho dữ liệu sống vài ngày, làm bảng phình to và tốn chỗ backup.
- **Ảnh sản phẩm** lưu dạng `bytea` trong database: database 800 GB, trong đó 750 GB là ảnh; backup mất 5 tiếng, mỗi lần mở trang sản phẩm database phải đọc vài MB.

Đội từng đề xuất ngược lại: chuyển hết sang một kho NoSQL "để scale". Nhưng đơn hàng và thanh toán cần transaction, cần `JOIN` để đối soát, và cần ràng buộc dữ liệu chặt mà kho đó không cung cấp.

### 1.2 Các loại kho dữ liệu là gì

**Kho dữ liệu** là hệ thống lưu trữ dữ liệu bền vững và cho phép truy vấn lại. Các loại chính khác nhau ở **mô hình dữ liệu** và **kiểu truy vấn được tối ưu**:

| Loại | Mô hình | Giỏi ở | Ví dụ |
|---|---|---|---|
| **Relational (SQL)** | Bảng, dòng, khoá, quan hệ | Transaction ACID, ràng buộc, truy vấn linh hoạt, `JOIN` | PostgreSQL, MySQL |
| **Key-value** | Khoá → giá trị | Đọc ghi theo khoá cực nhanh | Redis, DynamoDB (một phần) |
| **Document** | Tài liệu JSON lồng nhau | Dữ liệu có cấu trúc thay đổi, đọc cả tài liệu một lần | MongoDB, PostgreSQL `jsonb` |
| **Wide-column** | Hàng có nhiều cột, phân theo khoá phân vùng | Ghi rất nhiều, truy vấn theo khoá biết trước | Cassandra, ScyllaDB |
| **Search engine** | Inverted index trên văn bản | Tìm kiếm toàn văn, xếp hạng, lọc nhiều tiêu chí | Elasticsearch, OpenSearch |
| **Time-series** | Điểm dữ liệu theo thời gian | Ghi liên tục, gộp theo khoảng thời gian | Prometheus, TimescaleDB |
| **Object storage** | File (object) theo khoá | Lưu file lớn, rẻ, bền | S3, MinIO |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới các nơi cất đồ trong một cửa hàng:

- Database quan hệ là **sổ kế toán**: chặt chẽ, mọi dòng phải cân, tra cứu theo nhiều cách, nhưng ghi chép cẩn thận nên không nhanh nhất.
- Key-value store là **ngăn kéo có dán nhãn** cạnh quầy: biết nhãn thì lấy ra ngay, không tìm theo nội dung được.
- Search engine là **mục lục cuối sách**: tra từ khoá ra ngay những trang liên quan, nhưng mục lục được làm từ sách, không phải bản gốc.
- Object storage là **nhà kho**: chứa đồ cồng kềnh rẻ và an toàn, lấy theo mã kệ.

Phép so sánh đúng ở chỗ mỗi nơi tối ưu cho một kiểu lấy đồ. Nó thiếu một điểm quan trọng: khi cùng một thông tin nằm ở nhiều nơi (giá trong sổ kế toán và giá trong mục lục), phải có quy định **nơi nào là bản gốc** (nguồn sự thật) và các nơi khác được cập nhật theo nó ra sao.

**Vị trí trong hệ thống.**

```text
            ┌──────────────────────── ShopNow service ─────────────────────────┐
            │                                                                   │
   ghi ────▶│ PostgreSQL (nguồn sự thật: đơn hàng, thanh toán, sản phẩm)        │
            │    │ sao chép          │ sự kiện/CDC                               │
            │    ▼                   ▼                                           │
   đọc ────▶│ Read replica      Elasticsearch (tìm kiếm, dẫn xuất)              │
            │ Redis (giỏ hàng, session, cache)   S3 (ảnh, hoá đơn PDF)           │
            └───────────────────────────────────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

Với ShopNow, mỗi loại dữ liệu có nơi phù hợp:

- **Đơn hàng, thanh toán, tồn kho:** PostgreSQL. Cần transaction, ràng buộc, đối soát bằng SQL.
- **Tìm kiếm sản phẩm:** Elasticsearch, dữ liệu dẫn xuất từ PostgreSQL.
- **Giỏ hàng khách vãng lai, session, rate limit:** Redis. Dữ liệu ngắn hạn, đọc ghi theo khoá, có TTL.
- **Ảnh, hoá đơn PDF, file xuất báo cáo:** object storage, database chỉ giữ đường dẫn.
- **Metric hệ thống:** Prometheus (time-series).

### 1.4 Vì sao chọn theo kiểu truy cập (và khi nào một kho là đủ)

| Cách tiếp cận | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Một database quan hệ cho mọi thứ | Đơn giản, một nguồn sự thật, transaction cho mọi thứ | Kém ở tìm kiếm toàn văn, file lớn, ghi cực nhiều dữ liệu ngắn hạn | Hầu hết hệ thống ở giai đoạn đầu |
| Một kho NoSQL cho mọi thứ | Scale ghi theo khoá dễ | Mất transaction đa bản ghi (tuỳ kho), khó truy vấn tuỳ ý, ràng buộc phải tự viết | Hiếm khi hợp với nghiệp vụ có tiền |
| **Mỗi loại dữ liệu một kho phù hợp** (polyglot persistence) | Mỗi việc nhanh và đơn giản | Nhiều hệ thống cần vận hành; dữ liệu dẫn xuất phải được đồng bộ | Khi một kho thật sự không đáp ứng được một kiểu truy cập |

**Khi nào không nên thêm kho mới:**

- **Kho hiện có làm được đủ tốt.** PostgreSQL có `jsonb` (document), full-text search cơ bản, partitioning; với vài trăm nghìn sản phẩm, full-text của PostgreSQL có thể đủ, không cần cụm Elasticsearch.
- **Đội chưa vận hành được nó.** Mỗi kho mới cần backup, giám sát, nâng cấp, người hiểu khi nó lỗi lúc 2 giờ sáng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [System design nhập môn](system-design-fundamentals) (độ trễ, ước lượng), [Caching trong system design](system-design-caching) (cache là một loại kho dẫn xuất).

- **Mục 2**: thuật ngữ (ACID, nguồn sự thật, replica, partition) và mô hình tư duy "bắt đầu từ câu hỏi truy vấn".
- **Mục 3**: mỗi loại kho lưu dữ liệu bên trong thế nào và vì sao giỏi việc đó, read replica và độ trễ sao chép, sharding ở mức khái niệm, đồng bộ dữ liệu dẫn xuất.
- **Mục 4**: lập bảng chọn kho cho ShopNow, ước lượng dung lượng, định tuyến đọc sang replica trong Spring, giỏ hàng trên Redis, `jsonb` cho thuộc tính sản phẩm, ảnh lên object storage.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được kho dữ liệu có lý do cho từng loại dữ liệu, biết khi nào read replica giúp và khi nào gây lỗi, và giữ được một nguồn sự thật khi dùng nhiều kho.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để chọn kho dữ liệu.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **ACID** | Bốn bảo đảm của transaction: nguyên tử, nhất quán, cô lập, bền vững | Trừ tồn kho và tạo đơn cùng thành công hoặc cùng huỷ |
| **Nguồn sự thật** (source of truth) | Kho giữ bản gốc của một loại dữ liệu; mọi bản khác dẫn xuất từ nó | PostgreSQL cho giá sản phẩm |
| **Dữ liệu dẫn xuất** | Dữ liệu tính hoặc chép từ nguồn sự thật; mất thì dựng lại được | Index Elasticsearch, cache Redis |
| **Access pattern** | Cách dữ liệu được đọc ghi: theo khoá nào, bao nhiêu lần, cần gì đi kèm | "Lấy 20 đơn mới nhất của khách X" |
| **Primary / replica** | Bản chính nhận ghi / bản sao chỉ đọc nhận thay đổi từ bản chính | PostgreSQL streaming replication |
| **Replication lag** | Độ trễ giữa lúc ghi ở primary và lúc replica thấy | Thường vài mili giây, có thể lên vài giây |
| **Partition / shard** | Chia dữ liệu thành phần nhỏ theo một khoá, mỗi phần trên một máy | Đơn hàng chia theo `customer_id` |
| **Eventual consistency** | Các bản sao sẽ giống nhau sau một khoảng thời gian nếu không có ghi mới | Index tìm kiếm cập nhật sau vài giây |
| **Inverted index** | Bảng tra từ khoá → danh sách tài liệu chứa từ đó | Cấu trúc lõi của Elasticsearch |

**Mô hình tư duy: bắt đầu từ câu hỏi, không bắt đầu từ công nghệ.**

```text
 1. Liệt kê câu hỏi hệ thống phải trả lời     "20 đơn mới nhất của khách 42?"
                                               "sản phẩm khớp 'áo khoác nam' xếp theo liên quan?"
 2. Với mỗi câu hỏi: tần suất, độ trễ cần,     2.000 lần/giây, < 50 ms
    lượng dữ liệu, cần nhất quán tới đâu       đọc ngay sau khi ghi?
 3. Chọn kho trả lời câu hỏi đó tự nhiên nhất  index (customer_id, created_at) trên PostgreSQL
 4. Xác định nguồn sự thật và cách đồng bộ     Elasticsearch dẫn xuất từ PostgreSQL qua sự kiện
    cho dữ liệu xuất hiện ở nhiều kho
```

Hai câu hỏi đầu quyết định gần như mọi thứ. Một kho được chọn vì "nó scale" mà không trả lời tự nhiên các câu hỏi của hệ thống sẽ buộc bạn viết bù ở tầng ứng dụng.

## 3. Cơ chế hoạt động

Mục này đi qua bốn cơ chế: mỗi loại kho tổ chức dữ liệu bên trong thế nào, read replica hoạt động và gây ra độ trễ sao chép ra sao, sharding chia dữ liệu thế nào, và dữ liệu dẫn xuất được đồng bộ ra sao.

### 3.1 Vì sao mỗi kho giỏi một việc

Mỗi loại kho giỏi một kiểu truy cập vì **cách nó tổ chức dữ liệu trên đĩa và trong bộ nhớ**:

1. **Relational (PostgreSQL):** dữ liệu nằm trong các trang (page) của bảng, kèm **B-tree index** cho các cột hay tra cứu. B-tree tìm một khoá hoặc một khoảng khoá trong vài lần đọc trang (độ phức tạp logarit), nên `WHERE customer_id = 42 ORDER BY created_at DESC LIMIT 20` nhanh khi có index `(customer_id, created_at)`. Write-ahead log và MVCC cho transaction ACID. Đổi lại, `LIKE '%áo khoác%'` (ký tự đại diện ở đầu) không dùng được B-tree và phải quét toàn bảng.
2. **Key-value (Redis):** mọi dữ liệu nằm **trong RAM**, tra theo khoá bằng bảng băm, thời gian gần như hằng số (dưới mili giây). Không có truy vấn theo nội dung giá trị. Dung lượng bị giới hạn bởi RAM, độ bền tuỳ cấu hình persistence.
3. **Document (MongoDB, `jsonb`):** cả một tài liệu (sản phẩm cùng mọi thuộc tính) lưu liền nhau, đọc một lần là đủ, không cần `JOIN`. Hợp khi dữ liệu luôn được đọc cả khối và cấu trúc thay đổi theo từng loại (áo có size, điện thoại có dung lượng pin).
4. **Search engine (Elasticsearch):** văn bản được **phân tích** (tách từ, bỏ dấu, đưa về chữ thường) rồi ghi vào **inverted index**: từ "khoac" → danh sách sản phẩm chứa từ đó. Truy vấn tra index, giao các danh sách, tính điểm liên quan. Rất nhanh cho tìm kiếm, nhưng không có transaction đa tài liệu và dữ liệu mới chỉ tìm thấy sau một khoảng refresh (mặc định 1 giây).
5. **Wide-column (Cassandra):** ghi được nối vào bộ nhớ và log tuần tự rồi gộp xuống đĩa theo đợt (LSM-tree), nên ghi cực nhanh; dữ liệu phân theo khoá phân vùng trên nhiều máy. Truy vấn phải đi theo khoá phân vùng đã thiết kế trước; câu hỏi mới thường cần bảng mới.
6. **Object storage (S3):** mỗi object (file) lưu theo khoá, sao chép trên nhiều ổ đĩa và nhiều vùng; rẻ trên mỗi GB, bền rất cao, nhưng độ trễ mỗi lần lấy cỡ hàng chục mili giây và không truy vấn theo nội dung.

**Hệ quả thực tế:** câu hỏi "kho nào nhanh hơn" vô nghĩa nếu không kèm "cho truy vấn nào". Redis nhanh hơn PostgreSQL khi tra theo khoá, nhưng không trả lời được "tổng doanh thu theo danh mục tháng này".

### 3.2 Read replica và độ trễ sao chép

Khi lượng đọc vượt sức một máy database, cách đầu tiên thường là thêm **read replica**: bản sao chỉ đọc nhận mọi thay đổi từ primary. Sơ đồ dưới đây theo một khách ShopNow đổi địa chỉ giao hàng rồi mở lại trang hồ sơ, khi đọc đi qua replica.

```flow
title: Đọc từ replica ngay sau khi ghi
actors: App khách, ProfileService, Primary, Replica
App khách -> ProfileService: PUT /profile/address (địa chỉ mới) | Ghi luôn đi vào primary.
ProfileService -> Primary: UPDATE customers SET address = ... ; COMMIT
Primary --> ProfileService: OK
ProfileService --> App khách: 200 OK
Primary -> Replica: gửi WAL (bất đồng bộ) | Replica áp dụng thay đổi sau vài mili giây tới vài giây.
App khách -> ProfileService: GET /profile | Mở lại trang hồ sơ ngay lập tức.
ProfileService -> Replica: SELECT address FROM customers ... | Đọc được định tuyến sang replica.
Replica --> ProfileService: địa chỉ CŨ | Replica chưa kịp áp dụng thay đổi.
ProfileService --> App khách: hiển thị địa chỉ cũ | Khách tưởng lưu thất bại và sửa lại lần nữa.
note: Cách chữa: đọc dữ liệu của chính mình từ primary một thời gian ngắn sau khi ghi
```

Các bước của streaming replication (PostgreSQL, rút gọn):

1. Primary ghi thay đổi vào **WAL** (write-ahead log) trước khi commit.
2. Một tiến trình trên primary gửi các bản ghi WAL cho replica qua mạng.
3. Replica ghi WAL nhận được và **áp dụng** (replay) vào dữ liệu của nó.
4. Mặc định việc gửi là **bất đồng bộ**: primary commit và trả lời client mà không chờ replica. Chế độ đồng bộ (`synchronous_commit` với `synchronous_standby_names`) chờ replica xác nhận, đổi lại mỗi commit chậm hơn.

Hệ quả là **replication lag**: thường vài mili giây, nhưng có thể lên vài giây hoặc hơn khi primary ghi rất nhiều, mạng chậm, hoặc replica đang chạy truy vấn dài. Ba hệ quả cho thiết kế:

- **Đọc ngay sau khi ghi có thể thấy dữ liệu cũ** (như sơ đồ). Cần nhất quán kiểu **read-your-writes** cho dữ liệu của chính người dùng.
- **Không dùng replica cho quyết định ghi:** kiểm tra tồn kho trên replica rồi trừ trên primary là bán vượt.
- **Replica không giảm tải ghi:** mọi thay đổi vẫn phải ghi ở primary và áp dụng ở mỗi replica.

**Hệ quả thực tế:** đưa sang replica các truy vấn **chịu được dữ liệu cũ vài giây** (danh sách sản phẩm, báo cáo, tìm kiếm phụ); giữ trên primary mọi đọc phục vụ quyết định ghi và đọc dữ liệu người dùng vừa sửa.

### 3.3 Sharding ở mức khái niệm

Khi **lượng ghi** hoặc **dung lượng** vượt sức một máy primary, replica không giúp được. Lúc đó cần **sharding**: chia dữ liệu thành nhiều phần (shard), mỗi phần nằm trên một nhóm máy riêng, dựa vào một **khoá phân vùng** (shard key).

Các bước khi ứng dụng đọc ghi trên dữ liệu đã shard:

1. Từ shard key của bản ghi (ví dụ `customer_id = 42`), tính shard đích: theo dải (`id` 1–1 triệu ở shard 1), theo hash (`hash(id) mod N`), hoặc tra bảng định tuyến.
2. Gửi truy vấn tới đúng shard đó.
3. Truy vấn **có** shard key chỉ chạm một shard: nhanh như database nhỏ.
4. Truy vấn **không có** shard key ("mọi đơn hàng hôm nay") phải hỏi **mọi** shard rồi gộp kết quả: chậm và tốn.
5. Transaction trải trên hai shard không còn là transaction cục bộ; cần cơ chế phân tán (2PC, saga) hoặc thiết kế để tránh.

Chọn shard key quyết định tất cả:

| Shard key cho đơn hàng | Ưu | Nhược |
|---|---|---|
| `customer_id` | "Đơn của khách X" chạm một shard | Khách cực lớn (doanh nghiệp) làm một shard quá tải |
| `order_id` (hash) | Phân bố đều | "Đơn của khách X" phải hỏi mọi shard |
| Thời gian tạo | Truy vấn theo khoảng ngày gọn | Mọi lượt ghi mới dồn vào shard "hôm nay" |

Sharding làm hệ thống phức tạp hơn nhiều (chuyển dữ liệu khi thêm shard, truy vấn chéo shard, sao lưu từng shard). Trước khi shard, hãy làm hết các bước rẻ hơn: index đúng, tối ưu truy vấn, cache, read replica, partitioning **trong một máy** (bảng PostgreSQL chia theo tháng), tách dữ liệu ra kho phù hợp (ảnh sang object storage, giỏ hàng sang Redis), và nâng cấu hình máy. Bài consistent hashing trong chủ đề này và bài partitioning, sharding trong chủ đề Database đi sâu vào cơ chế.

**Hệ quả thực tế:** trong bài phỏng vấn, chỉ đề xuất sharding khi ước lượng cho thấy lượng ghi hoặc dung lượng vượt một máy, và luôn nói rõ shard key cùng các truy vấn nó làm khó.

### 3.4 Đồng bộ dữ liệu dẫn xuất

Khi giá sản phẩm nằm ở PostgreSQL (nguồn sự thật) và ở Elasticsearch (để tìm kiếm), hai nơi phải được đồng bộ. Có ba cách, từ dễ sai tới đáng tin:

1. **Ghi kép trong code** (dual write): sau khi `UPDATE` PostgreSQL, gọi tiếp Elasticsearch. Nếu lời gọi thứ hai lỗi hoặc tiến trình chết giữa chừng, hai nơi lệch nhau mãi mãi, không ai biết.
2. **Outbox**: trong cùng transaction với `UPDATE`, ghi một dòng sự kiện vào bảng `outbox`; một tiến trình riêng đọc bảng và cập nhật Elasticsearch, thử lại cho tới khi thành công. Không mất thay đổi nào.
3. **CDC** (change data capture): một công cụ (như Debezium) đọc WAL của PostgreSQL và phát mọi thay đổi thành sự kiện; consumer cập nhật Elasticsearch. Không cần sửa code ghi.

Với cả cách 2 và 3, dữ liệu dẫn xuất **trễ hơn** nguồn sự thật một chút (eventual consistency), và consumer phải chịu được sự kiện trùng lặp hoặc tới không đúng thứ tự (dùng phiên bản hoặc thời điểm cập nhật để bỏ sự kiện cũ). Vì dữ liệu dẫn xuất dựng lại được từ nguồn sự thật, luôn có một job "dựng lại toàn bộ index" làm phương án cuối khi phát hiện lệch.

**Hệ quả thực tế:** mỗi loại dữ liệu chỉ có **một** nguồn sự thật; mọi kho khác là dẫn xuất, được cập nhật bằng outbox hoặc CDC, và có thể dựng lại. Bài saga và outbox trong chủ đề này trình bày chi tiết.

## 4. Sử dụng trong thực tế

Mục này lập kế hoạch lưu trữ cho ShopNow và đi qua các tình huống cài đặt hay gặp. Code dùng Java 21, Spring Boot 3.x, PostgreSQL 16, Redis 7.

### 4.1 Bảng chọn kho dữ liệu cho ShopNow

Bối cảnh: giải ba vấn đề ở mục 1.1 bằng cách đi qua mô hình tư duy ở mục 2 cho từng loại dữ liệu.

| Dữ liệu | Câu hỏi chính | Tần suất, độ trễ | Nhất quán | Kho | Nguồn sự thật |
|---|---|---|---|---|---|
| Đơn hàng, thanh toán | Đơn của khách X; đối soát theo ngày | Vừa; < 100 ms | Mạnh, cần transaction | PostgreSQL | Chính nó |
| Tồn kho | Còn bao nhiêu; trừ khi đặt hàng | Cao lúc sale | Mạnh khi trừ | PostgreSQL (+ Redis khi flash sale) | PostgreSQL |
| Sản phẩm (thông tin chính) | Chi tiết theo id | Rất cao; < 50 ms | Chấp nhận cũ vài giây khi hiển thị | PostgreSQL + cache | PostgreSQL |
| Tìm kiếm sản phẩm | Khớp từ khoá, xếp hạng, lọc | Cao; < 200 ms | Chấp nhận trễ vài giây | Elasticsearch | PostgreSQL |
| Giỏ hàng khách vãng lai | Giỏ của session X | Rất cao; < 20 ms | Một người dùng | Redis (TTL 7 ngày) | Redis |
| Ảnh, hoá đơn PDF | Lấy file theo đường dẫn | Rất cao (qua CDN) | File bất biến | Object storage + CDN | Object storage |
| Metric hệ thống | Tỉ lệ lỗi 5 phút qua | Ghi liên tục | Không quan trọng | Prometheus | Prometheus |

Ba quyết định đáng chú ý:

- **Giỏ hàng khách vãng lai là nguồn sự thật trên Redis.** Mất giỏ hàng của khách chưa đăng nhập là chấp nhận được (khách thêm lại), đổi lại không còn hàng trăm nghìn lượt ghi vào PostgreSQL mỗi giờ. Khi khách đăng nhập và đặt hàng, đơn hàng được ghi vào PostgreSQL. Cấu hình Redis có AOF để không mất giỏ khi Redis khởi động lại thông thường.
- **Elasticsearch không bao giờ là nguồn sự thật**: mất index thì dựng lại từ PostgreSQL.
- **Không thêm MongoDB** dù thuộc tính sản phẩm đa dạng: PostgreSQL `jsonb` đáp ứng được (mục 4.5), tránh thêm một hệ thống phải vận hành.

### 4.2 Ước lượng dung lượng trước khi chọn

Bối cảnh: trước khi quyết định có cần sharding không, ước lượng dữ liệu đơn hàng trong 3 năm (số liệu minh hoạ):

```text
Đơn mỗi ngày:        200.000 (cao điểm 11/11: 2.000.000)
Một đơn + 4 dòng:    ~ 2 KB (dữ liệu) + ~ 1 KB (index)  = 3 KB
Mỗi năm:             200.000 × 365 × 3 KB ≈ 219 GB
3 năm:               ≈ 660 GB, cộng 11/11 hằng năm ≈ 700 GB
Ghi cao điểm:        2.000.000 đơn / 86.400 s ≈ 23 đơn/s trung bình ngày sale,
                     đỉnh giờ mở bán giả sử gấp 20 → ~ 460 đơn/s, mỗi đơn ~ 6 câu ghi ≈ 2.800 ghi/s
```

Kết luận: 700 GB và vài nghìn lượt ghi mỗi giây nằm trong khả năng của **một** primary PostgreSQL cấu hình tốt (SSD nhanh, đủ RAM cho phần dữ liệu nóng). Không cần sharding; cần index đúng, partition bảng `orders` theo tháng để xoá và lưu trữ dữ liệu cũ dễ dàng, và read replica cho báo cáo. Con số thật phụ thuộc phần cứng và truy vấn; hãy đo bằng load test trên cấu hình dự kiến trước khi kết luận.

### 4.3 Định tuyến đọc sang replica trong Spring

Bối cảnh: báo cáo và danh sách sản phẩm chiếm 70% lượng truy vấn; đưa chúng sang replica để primary dành cho đặt hàng.

Cách phổ biến là một `DataSource` định tuyến theo cờ "transaction chỉ đọc":

```java
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class ReadWriteRoutingDataSource extends AbstractRoutingDataSource {
    @Override
    protected Object determineCurrentLookupKey() {
        return TransactionSynchronizationManager.isCurrentTransactionReadOnly() ? "replica" : "primary";
    }
}

@Configuration
class DataSourceConfig {
    @Bean
    @Primary
    DataSource dataSource(DbProperties props) {
        DataSource primary = DataSourceBuilder.create().url(props.primaryUrl())
                .username(props.user()).password(props.password()).build();
        DataSource replica = DataSourceBuilder.create().url(props.replicaUrl())
                .username(props.user()).password(props.password()).build();

        var routing = new ReadWriteRoutingDataSource();
        routing.setTargetDataSources(Map.of("primary", primary, "replica", replica));
        routing.setDefaultTargetDataSource(primary);
        routing.afterPropertiesSet();
        return new LazyConnectionDataSourceProxy(routing);       // bắt buộc: xem giải thích bên dưới
    }
}
```

```java
@Transactional(readOnly = true)                 // đi replica
public Page<ProductSummary> listByCategory(long categoryId, Pageable page) { ... }

@Transactional                                  // đi primary
public long placeOrder(PlaceOrderCommand cmd) { ... }
```

**Vì sao `LazyConnectionDataSourceProxy` là bắt buộc.** Transaction manager lấy connection **ngay khi bắt đầu** transaction, trước khi đặt cờ `readOnly` cho thread. Không có proxy, `determineCurrentLookupKey()` chạy lúc cờ chưa được đặt và luôn chọn primary. Proxy hoãn việc lấy connection thật tới câu SQL đầu tiên, lúc cờ đã có. Đã chạy thử với hai database H2 đánh dấu "primary" và "replica": có proxy, transaction chỉ đọc đọc ra "replica"; bỏ proxy, cùng transaction chỉ đọc đọc ra "primary".

**Read-your-writes cho dữ liệu của người dùng.** Sự cố ở mục 3.2 (khách thấy địa chỉ cũ) xảy ra nếu `getProfile` có `readOnly = true`. Hai cách chữa:

- Đọc dữ liệu của chính người dùng (hồ sơ, đơn vừa đặt) luôn từ primary: bỏ `readOnly` cho các method đó. Đơn giản, đủ cho hầu hết trường hợp vì lượng đọc này nhỏ.
- Ghi nhớ thời điểm ghi cuối của người dùng (trong session hoặc Redis) và định tuyến đọc của họ sang primary trong vài giây sau đó.

**Cách kiểm chứng:** bật log truy vấn trên replica (hoặc xem `pg_stat_activity` của từng máy) khi gọi API danh sách sản phẩm; khẳng định truy vấn xuất hiện ở replica, còn đặt hàng chỉ ở primary. Theo dõi replication lag bằng `select now() - pg_last_xact_replay_timestamp()` trên replica, cảnh báo khi vượt vài giây.

### 4.4 Giỏ hàng khách vãng lai trên Redis

Bối cảnh: vấn đề thứ hai. Giỏ hàng cần đọc ghi theo session, sống 7 ngày, mỗi lần thêm bớt là một lượt ghi.

Thiết kế khoá và cấu trúc: mỗi giỏ là một **hash** Redis, field là SKU, value là số lượng; TTL làm mới mỗi lần khách thao tác.

```text
Khoá:    cart:{sessionId}           ví dụ cart:7f3a9c...
Hash:    AOK-00001 -> 2
         MUL-00002 -> 1
TTL:     604800 giây (7 ngày), đặt lại sau mỗi thao tác
```

```java
import java.time.Duration;
import java.util.Map;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

@Repository
class GuestCartRepository {
    private static final Duration TTL = Duration.ofDays(7);
    private final StringRedisTemplate redis;

    GuestCartRepository(StringRedisTemplate redis) { this.redis = redis; }

    void addItem(String sessionId, String sku, int quantity) {
        String key = "cart:" + sessionId;
        redis.opsForHash().increment(key, sku, quantity);     // HINCRBY: nguyên tử, không đọc-rồi-ghi
        redis.expire(key, TTL);                               // giỏ còn được dùng thì còn sống
    }

    Map<Object, Object> items(String sessionId) {
        return redis.opsForHash().entries("cart:" + sessionId);   // HGETALL: một lần đi về
    }
}
```

`HINCRBY` cộng số lượng ngay trên Redis, nên hai tab cùng thêm một sản phẩm không ghi đè nhau. Ước lượng bộ nhớ: 500.000 giỏ đang hoạt động × khoảng 300 byte mỗi giỏ (vài field) ≈ 150 MB (số liệu minh hoạ), vừa với một instance Redis nhỏ. Giá và tồn kho **không** lưu trong giỏ: lúc hiển thị và lúc đặt hàng luôn lấy giá hiện tại từ nguồn sự thật.

### 4.5 Thuộc tính sản phẩm đa dạng với `jsonb`

Bối cảnh: áo có size, màu, chất liệu; điện thoại có RAM, bộ nhớ, dung lượng pin. Một bảng với hàng trăm cột rỗng, hay một bảng EAV (`product_attributes(product_id, name, value)`) đều khó dùng.

PostgreSQL cho phép lưu phần thay đổi theo từng loại dưới dạng tài liệu JSON nhị phân (`jsonb`), phần chung vẫn là cột thường:

```sql
CREATE TABLE products (
    id          bigint PRIMARY KEY,
    sku         varchar(20) NOT NULL UNIQUE,
    name        varchar(200) NOT NULL,
    category_id bigint NOT NULL,
    price_vnd   bigint NOT NULL CHECK (price_vnd >= 0),
    attributes  jsonb NOT NULL DEFAULT '{}'           -- {"size":"L","color":"đen","ram_gb":8}
);

CREATE INDEX idx_products_attributes ON products USING gin (attributes jsonb_path_ops);

-- Lọc điện thoại RAM 8 GB trong danh mục 12: dùng được index GIN
SELECT id, name, price_vnd FROM products
WHERE category_id = 12 AND attributes @> '{"ram_gb": 8}';
```

Các quyết định:

- **Cột thường cho thứ cần ràng buộc và truy vấn nhiều** (giá, danh mục): có `CHECK`, có index B-tree, có khoá ngoại.
- **`jsonb` cho thuộc tính khác nhau theo loại**, với index GIN `jsonb_path_ops` cho toán tử chứa `@>`.
- **Vẫn một transaction**, vẫn `JOIN` được với đơn hàng: không phải đồng bộ với một kho document riêng.

Giới hạn: thuộc tính trong `jsonb` không có kiểm tra kiểu ở database (giá trị `"8"` và `8` khác nhau); kiểm tra ở ứng dụng hoặc bằng ràng buộc `CHECK` theo từng loại. Tìm kiếm toàn văn có xếp hạng vẫn để Elasticsearch.

### 4.6 Đưa ảnh ra khỏi database

Bối cảnh: vấn đề thứ ba. 750 GB ảnh trong cột `bytea`.

Thiết kế mới: database chỉ lưu **khoá object** và metadata; file nằm trên object storage, được phục vụ qua CDN.

```sql
CREATE TABLE product_images (
    id          bigint PRIMARY KEY,
    product_id  bigint NOT NULL REFERENCES products(id),
    object_key  varchar(300) NOT NULL,                -- products/42/7f3a9c.webp
    width_px    int NOT NULL,
    height_px   int NOT NULL,
    size_bytes  bigint NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);
```

Chuyển dữ liệu cũ theo từng lô: đọc ảnh, tải lên object storage, ghi `object_key`, xác nhận tải thành công, rồi mới xoá dữ liệu `bytea`. Sau khi chuyển, database giảm từ 800 GB xuống khoảng 50 GB, backup nhanh gấp nhiều lần, và trang sản phẩm không còn kéo vài MB qua database. Bài lưu trữ và phục vụ media trong chủ đề này đi chi tiết về tải lên, CDN và xử lý ảnh.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc chọn kho theo mốt hoặc dùng một kho sai mục đích.

### 5.1 Chọn NoSQL "vì scale" cho dữ liệu cần transaction

- **Triệu chứng:** tiền và tồn kho lệch sau sự cố; phải viết code bù trừ phức tạp; báo cáo cần xuất dữ liệu ra nơi khác mới truy vấn được.
- **Nguyên nhân:** kho được chọn không có transaction đa bản ghi hoặc ràng buộc như nghiệp vụ cần.
- **Cách phát hiện:** liệt kê các thao tác cần "tất cả hoặc không gì" và các truy vấn tuỳ ý; đối chiếu với khả năng của kho.
- **Cách sửa:** dữ liệu có tiền và quan hệ chặt ở database quan hệ; chỉ đưa ra kho khác phần thật sự có kiểu truy cập khác.

### 5.2 Đọc replica cho dữ liệu vừa ghi hoặc cho quyết định ghi

- **Triệu chứng:** khách thấy dữ liệu cũ ngay sau khi lưu; tồn kho kiểm tra "còn hàng" nhưng trừ thì thiếu.
- **Nguyên nhân:** replication lag (mục 3.2); method đọc có `readOnly = true` dù cần dữ liệu mới nhất.
- **Cách phát hiện:** test tích hợp ghi rồi đọc ngay; theo dõi replication lag; tìm các đọc phục vụ quyết định ghi đang đi replica.
- **Cách sửa:** đọc dữ liệu của chính người dùng và mọi đọc phục vụ ghi từ primary; chỉ đưa sang replica truy vấn chịu được dữ liệu cũ.

### 5.3 Ghi kép vào hai kho

- **Triệu chứng:** tìm kiếm trả sản phẩm đã ngừng bán, hoặc giá trên trang tìm kiếm khác giá trang chi tiết; lệch không tự hết.
- **Nguyên nhân:** code cập nhật PostgreSQL rồi gọi Elasticsearch; lời gọi thứ hai lỗi hoặc tiến trình dừng giữa chừng (mục 3.4).
- **Cách phát hiện:** job so sánh định kỳ số lượng và mẫu dữ liệu giữa hai kho.
- **Cách sửa:** outbox hoặc CDC; consumer idempotent theo phiên bản; job dựng lại index khi lệch.

### 5.4 Shard quá sớm hoặc shard key sai

- **Triệu chứng:** mọi tính năng mới đều khó vì truy vấn phải chạm nhiều shard; một shard nóng trong khi các shard khác rảnh.
- **Nguyên nhân:** sharding khi một máy vẫn đủ; shard key không khớp truy vấn chính hoặc phân bố lệch (mục 3.3).
- **Cách phát hiện:** tỉ lệ truy vấn chéo shard; tải không đều giữa các shard.
- **Cách sửa:** làm hết các bước rẻ hơn trước (index, cache, replica, partition trong một máy); chọn shard key theo truy vấn chính và kiểm tra phân bố bằng dữ liệu thật.

:::tip Ghi rõ nguồn sự thật cho từng loại dữ liệu
Trong tài liệu thiết kế, mỗi loại dữ liệu có một dòng "nguồn sự thật: X; dẫn xuất: Y, Z; đồng bộ bằng: outbox". Dòng này trả lời ngay câu hỏi "khi hai nơi lệch nhau, tin nơi nào", và chặn được ý định ghi thẳng vào kho dẫn xuất.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn kho theo kiểu truy cập và các cách mở rộng database.

**Chọn kho theo câu hỏi:**

| Câu hỏi của hệ thống | Kho tự nhiên |
|---|---|
| Thao tác nhiều bản ghi phải cùng thành công; truy vấn tuỳ ý, `JOIN`, báo cáo | Relational |
| Lấy/ghi theo một khoá, cực nhanh, dữ liệu ngắn hạn | Key-value (Redis) |
| Đọc cả một tài liệu có cấu trúc thay đổi | Document, hoặc `jsonb` trong relational |
| Tìm theo từ khoá, xếp hạng liên quan, lọc nhiều tiêu chí | Search engine |
| Ghi rất nhiều theo khoá biết trước, quy mô nhiều máy | Wide-column |
| Lưu file lớn | Object storage |
| Đo theo thời gian | Time-series |

**Các cách mở rộng database quan hệ, từ rẻ tới đắt:**

| Bước | Giải quyết | Giới hạn |
|---|---|---|
| Index, tối ưu truy vấn | Truy vấn chậm | Không tăng sức chứa |
| Cache | Đọc lặp lại nhiều | Dữ liệu cũ, invalidation |
| Read replica | Lượng đọc lớn | Replication lag; không giúp ghi |
| Partition trong một máy | Bảng rất lớn, xoá dữ liệu cũ | Vẫn một máy |
| Đưa dữ liệu ra kho phù hợp | File lớn, dữ liệu ngắn hạn, tìm kiếm | Thêm hệ thống, đồng bộ |
| Nâng cấu hình máy | Mọi thứ, tới một giới hạn | Chi phí, có trần |
| Sharding | Lượng ghi và dung lượng vượt một máy | Phức tạp nhất, truy vấn chéo shard |

**Cây quyết định nhanh:**

```text
Loại dữ liệu này:
├─ Có tiền, cần transaction, ràng buộc?        → relational là nguồn sự thật
├─ File lớn?                                    → object storage, DB giữ khoá
├─ Ngắn hạn, theo khoá, mất được?               → Redis có TTL
├─ Cần tìm kiếm toàn văn có xếp hạng?           → search engine, dẫn xuất qua outbox/CDC
└─ Lượng đọc vượt một máy?                      → cache, rồi replica (trừ đọc cần mới nhất)
   Lượng ghi/dung lượng vượt một máy?           → partition, tách kho, nâng máy, rồi mới shard
```

## 7. Góc phỏng vấn

Khi vẽ xong sơ đồ, người phỏng vấn sẽ hỏi "dữ liệu này lưu ở đâu và vì sao". Câu trả lời tốt đi từ câu hỏi truy vấn, không đi từ tên công nghệ.

:::interview "Bạn chọn SQL hay NoSQL cho hệ thống này?"
**Cấu trúc câu trả lời:**

1. Tách theo loại dữ liệu, không chọn một kho cho tất cả.
2. Với mỗi loại: câu hỏi truy vấn chính, tần suất, độ trễ cần, mức nhất quán.
3. Dữ liệu có tiền, cần transaction và ràng buộc (đơn hàng, thanh toán): relational. Dữ liệu ngắn hạn theo khoá (session, giỏ khách vãng lai): Redis. Tìm kiếm: search engine dẫn xuất. File: object storage.
4. Nêu nguồn sự thật cho từng loại và cách đồng bộ dữ liệu dẫn xuất (outbox, CDC).

**Điểm cộng:** ước lượng dung lượng và lượng ghi để chứng minh một máy có đủ hay không trước khi nói tới sharding; nhắc PostgreSQL `jsonb` có thể thay kho document.

**Câu trả lời bị trừ điểm:** "NoSQL vì scale tốt hơn" mà không nói truy vấn nào và mất gì.
:::

:::interview "Lượng đọc tăng gấp 10, bạn mở rộng database thế nào?"
**Trả lời theo thứ tự:** tối ưu index và truy vấn; cache cho đọc lặp lại; read replica cho truy vấn chịu được dữ liệu cũ vài giây.

**Nêu rủi ro của replica:** replication lag làm người dùng thấy dữ liệu cũ ngay sau khi ghi; đọc phục vụ quyết định ghi và đọc dữ liệu của chính người dùng phải từ primary. Trong Spring, định tuyến theo `@Transactional(readOnly = true)` cần `LazyConnectionDataSourceProxy`.

**Câu trả lời bị trừ điểm:** "shard database" ngay từ đầu, hoặc không biết replica không giúp được lượng ghi.
:::

## Key takeaways

- Chọn kho theo câu hỏi truy vấn, tần suất, độ trễ và mức nhất quán, không theo công nghệ đang thịnh.
- Mỗi loại dữ liệu có một nguồn sự thật; kho khác là dẫn xuất, đồng bộ bằng outbox hoặc CDC, dựng lại được.
- Read replica giảm tải đọc nhưng có replication lag; đọc dữ liệu vừa ghi và đọc cho quyết định ghi đi primary.
- Định tuyến replica theo `readOnly` trong Spring cần `LazyConnectionDataSourceProxy`, nếu không luôn đi primary.
- Sharding là bước cuối; ước lượng trước, làm index, cache, replica, partition, tách kho trước khi shard.
