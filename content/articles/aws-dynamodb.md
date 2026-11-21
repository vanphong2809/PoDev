---
id: art-aws-dynamodb
slug: aws-dynamodb
title: "DynamoDB cho lập trình viên Java: partition key, GSI, ghi có điều kiện và throttling"
summary: "DynamoDB lưu và tìm dữ liệu thế nào: partition key, sort key, GSI, mô hình hoá theo truy cập, capacity, ghi có điều kiện, transaction, TTL, Enhanced Client, và sự cố hot partition, Scan, GSI throttle."
topic: aws
subtopic: "Database"
level: intermediate
readTimeMin: 24
tags: [aws, dynamodb, nosql, partition-key, gsi, conditional-write, throttling]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-18, q-aws-19]
relatedArticles: [aws-rds-aurora, aws-messaging, aws-high-availability-dr, database-sql-vs-nosql]
---

DynamoDB phục vụ hàng triệu request mỗi giây với độ trễ mili giây ổn định, không có kết nối hay máy chủ nào phải quản lý. Đổi lại, nó yêu cầu một cách nghĩ khác hẳn database quan hệ: bạn thiết kế bảng theo **cách dữ liệu sẽ được đọc**, không theo thực thể, và một lựa chọn partition key sai có thể làm bảng bị throttle dù tổng năng lực còn thừa. Bài này giải thích DynamoDB lưu và tìm dữ liệu thế nào, cách mô hình hoá cho ShopNow, và các sự cố hay gặp.

## 1. Tổng quan: DynamoDB là gì và tại sao cần

Mục này trình bày bài toán phù hợp với DynamoDB ở ShopNow và ranh giới với Aurora.

### 1.1 Vấn đề cần giải quyết

ShopNow cần lưu ba loại dữ liệu có đặc điểm khác Aurora:

- **Giỏ hàng và phiên checkout:** đọc ghi theo người dùng, hàng chục nghìn lần mỗi giây giờ sale, không cần JOIN, cần sống sót qua sự cố (không như cache).
- **Khoá idempotency** của API thanh toán: ghi "nếu chưa có", tra theo khoá, tự xoá sau 24 giờ.
- **Lịch sử thông báo** của người dùng: hàng trăm triệu bản ghi, đọc theo người dùng mới nhất trước.

Đặt cả ba vào Aurora: giờ sale, bảng giỏ hàng chiếm phần lớn kết nối và I/O, làm chậm truy vấn đơn hàng; bảng thông báo phình tới hàng trăm GB, xoá dữ liệu cũ bằng `DELETE` gây vacuum nặng. Đội cần một kho dữ liệu mở rộng theo chiều ngang, truy cập theo khoá, không ảnh hưởng database đơn hàng.

### 1.2 DynamoDB là gì

**Amazon DynamoDB** là database key-value và document được quản lý hoàn toàn, không máy chủ: bạn tạo **bảng**, ghi **item** (tối đa 400 KB, giống một bản ghi JSON), và đọc theo **khoá chính**. Dữ liệu được chia ra nhiều **partition** theo băm của partition key, mỗi partition được nhân bản trên ba AZ. Truy cập qua HTTPS API, không có kết nối dài hạn.

Phép so sánh: DynamoDB giống **một tủ hồ sơ khổng lồ chia thành nhiều ngăn kéo**. Ngăn nào chứa hồ sơ nào được quyết định bằng cách băm mã khách hàng (partition key); trong mỗi ngăn, hồ sơ xếp theo ngày (sort key). Lấy "mọi hồ sơ của khách 42 trong tháng 11" là mở đúng một ngăn và lấy một đoạn liên tục: rất nhanh. Tìm "mọi hồ sơ có giá trị trên 1 triệu" thì phải lục từng ngăn: chậm và đắt. Một khách có quá nhiều hồ sơ làm một ngăn quá tải dù các ngăn khác trống.

### 1.3 Dùng để làm gì

- Giỏ hàng, session, hồ sơ người dùng: đọc ghi theo id với tải lớn.
- Khoá idempotency, chống trùng sự kiện: ghi có điều kiện, TTL tự xoá.
- Dữ liệu theo thời gian của một thực thể: lịch sử thông báo, sự kiện thiết bị.
- Bảng toàn cầu nhiều Region (global tables) cho ứng dụng đa vùng (bài 4.1).

### 1.4 Vì sao chọn DynamoDB (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Aurora PostgreSQL | Truy vấn linh hoạt, JOIN, giao dịch phức tạp | Giới hạn bởi writer, quản lý kết nối | Dữ liệu quan hệ, báo cáo |
| DynamoDB | Mở rộng gần như vô hạn, độ trễ ổn định, không kết nối, trả theo request | Phải biết trước cách truy cập, không JOIN, truy vấn tuỳ ý đắt | Truy cập theo khoá, tải lớn hoặc dao động |
| Redis/ElastiCache | Nhanh nhất | Bộ nhớ giới hạn, độ bền phụ thuộc cấu hình | Cache, dữ liệu tạm |

Khi nào **không** dùng DynamoDB: cách truy cập chưa rõ hoặc thay đổi liên tục (sản phẩm giai đoạn đầu); cần truy vấn ad-hoc, báo cáo, tìm kiếm theo nhiều tiêu chí; dữ liệu quan hệ chặt với nhiều giao dịch chéo thực thể. Khi đó Aurora (hoặc kết hợp: DynamoDB cho đường nóng, xuất sang S3 để phân tích).

### 1.5 Bài viết này đi qua những gì

- Cơ chế: partition key và sort key, partition và giới hạn của nó, GSI và LSI, chế độ capacity, ghi có điều kiện và transaction, TTL và Streams.
- Thực hành: mô hình hoá giỏ hàng và thông báo, Enhanced Client của SDK v2, khoá idempotency, xử lý throttling, kiểm thử bằng DynamoDB Local.
- Năm sự cố hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Item | Một bản ghi, tối đa 400 KB | Một dòng giỏ hàng |
| Partition key (PK) | Thuộc tính được băm để chọn partition | `userId` |
| Sort key (SK) | Thuộc tính sắp xếp item trong cùng partition key | `createdAt` |
| Partition | Đơn vị lưu trữ và thông lượng vật lý | Khoảng 10 GB, có giới hạn đọc ghi |
| Query | Lấy item theo PK (và khoảng SK) | Thông báo của user 42 trong tháng 11 |
| Scan | Đọc toàn bộ bảng | Tránh trên đường đi nóng |
| GSI | Global secondary index: khoá chính khác, nhất quán dần | Tra đơn theo `merchantId` |
| LSI | Local secondary index: cùng PK, sort key khác, tạo cùng lúc với bảng | Sắp theo `amount` trong user |
| RCU / WCU | Đơn vị đọc / ghi (chế độ provisioned) | 1 WCU = 1 lần ghi item ≤ 1 KB mỗi giây |
| Condition expression | Điều kiện phải đúng thì ghi mới thực hiện | `attribute_not_exists(pk)` |
| Throttling | Request bị từ chối vì vượt năng lực | `ProvisionedThroughputExceededException` |

Mô hình tư duy: **mọi truy vấn hiệu quả bắt đầu từ partition key**. Thiết kế DynamoDB là trả lời trước "tôi sẽ hỏi gì", rồi chọn khoá sao cho mỗi câu hỏi là một `GetItem` hoặc một `Query` trên một partition key, phân bố đều tải ra nhiều giá trị partition key.

## 3. Cơ chế hoạt động

Mục này đi qua cách DynamoDB đặt dữ liệu, cách truy vấn và cách giới hạn năng lực hoạt động.

### 3.1 Partition key, sort key và partition

Khi ghi item `{userId: "u42", createdAt: "2026-11-14T10:00", ...}` vào bảng có PK `userId`, SK `createdAt`:

1. DynamoDB băm `u42` để chọn partition.
2. Ghi item vào partition đó, theo thứ tự của sort key; ghi đồng bộ tới đa số bản sao trên ba AZ trước khi trả lời.
3. Đọc `GetItem` theo đủ PK và SK: tới đúng partition, lấy đúng item.
4. `Query` theo PK `u42` và điều kiện SK (`begins_with`, `between`, `>`): đọc một đoạn liên tục trong partition, theo thứ tự SK (tăng hoặc giảm), tối đa 1 MB mỗi trang.

Mỗi partition có giới hạn thông lượng (theo tài liệu AWS khoảng 3.000 đơn vị đọc và 1.000 đơn vị ghi mỗi giây) và dung lượng (khoảng 10 GB); khi lớn hoặc nóng hơn, DynamoDB tách partition. **Adaptive capacity** cho phép partition nóng mượn năng lực dư của bảng, và tự cô lập item nóng sang partition riêng, nhưng không vượt được giới hạn của một partition cho **một** giá trị partition key.

**Hệ quả thực tế:** partition key phải có nhiều giá trị và tải trải đều giữa chúng (`userId`, `orderId`); partition key ít giá trị (`status`, `date`) hoặc một giá trị cực nóng (một sản phẩm flash sale) là nguồn throttling.

### 3.2 Index: GSI và LSI

- **GSI** có partition key và sort key tuỳ chọn, khác bảng chính; DynamoDB tự sao chép item (hoặc thuộc tính được chọn) sang index **bất đồng bộ**, nên đọc GSI chỉ nhất quán dần. GSI có năng lực riêng; nếu GSI không ghi kịp (throttle), **ghi vào bảng chính cũng bị throttle**. Tạo thêm được sau khi có bảng (tối đa 20 GSI mặc định).
- **LSI** cùng partition key, sort key khác; đọc nhất quán mạnh được; phải tạo **cùng lúc với bảng**; giới hạn tổng kích thước item cùng partition key khoảng 10 GB khi có LSI.

**Hệ quả thực tế:** mỗi GSI là một bảng phụ tốn tiền ghi; chỉ chiếu (project) thuộc tính cần thiết, và theo dõi throttling của GSI như của bảng chính.

### 3.3 Chế độ capacity và throttling

- **On-demand:** trả theo số request đọc ghi, không cần dự đoán; bảng tự chịu tải tăng (trong giới hạn tốc độ tăng dựa trên đỉnh trước đó; tải tăng đột ngột gấp nhiều lần đỉnh cũ vẫn có thể bị throttle trong chốc lát). Hợp với tải khó đoán.
- **Provisioned:** đặt trước số RCU, WCU (có auto scaling theo mục tiêu sử dụng), rẻ hơn khi tải ổn định và dự đoán được; vượt năng lực thì throttle (có burst capacity tích luỹ ngắn hạn).

Throttling trả lỗi (`ProvisionedThroughputExceededException`, hoặc `ThrottlingException`); SDK tự retry với backoff có jitter. Sơ đồ dưới cho thấy hot partition bị throttle và cách chia khoá:

```flow
title: Hot partition: một sản phẩm flash sale bị throttle dù bảng còn thừa năng lực
actors: 20 task ứng dụng, DynamoDB (bảng view_counter), Partition chứa p777, Partition khác
20 task ứng dụng -> DynamoDB (bảng view_counter): 5.000 UpdateItem mỗi giây cho pk = p777 | Mọi request cùng một partition key.
DynamoDB (bảng view_counter) -> Partition chứa p777: ghi | Vượt giới hạn khoảng 1.000 đơn vị ghi mỗi giây của một partition.
Partition chứa p777 -x 20 task ứng dụng: ThrottlingException cho phần vượt | SDK retry với backoff, độ trễ tăng.
DynamoDB (bảng view_counter) -> Partition khác: gần như không có tải | Năng lực của bảng không dùng tới được.
note: Chia khoá: pk = p777#0..p777#9, mỗi lần ghi chọn ngẫu nhiên một hậu tố
20 task ứng dụng -> Partition khác: 5.000 ghi mỗi giây trải trên 10 giá trị partition key | Mỗi giá trị khoảng 500 ghi mỗi giây.
20 task ứng dụng -> DynamoDB (bảng view_counter): đọc tổng: Query 10 khoá rồi cộng | Đổi lại: đọc tốn hơn.
```

**Hệ quả thực tế:** throttling thường là vấn đề **phân bố khoá**, không phải tổng năng lực; tăng capacity không chữa được hot key.

### 3.4 Ghi có điều kiện và transaction

**Condition expression** cho phép ghi chỉ khi điều kiện đúng, nguyên tử trên một item:

- `attribute_not_exists(pk)`: chỉ tạo nếu chưa có (chống trùng).
- `version = :expected`: optimistic locking (Enhanced Client hỗ trợ sẵn bằng `@DynamoDbVersionAttribute`).
- `stock >= :qty`: chỉ trừ khi đủ.

Điều kiện sai trả `ConditionalCheckFailedException`, không ghi gì. Sơ đồ dưới cho thấy hai request trùng tạo cùng một đơn hàng:

```flow
title: Ghi có điều kiện: hai request trùng, chỉ một tạo được khoá idempotency
actors: Request A, Request B, DynamoDB (idempotency_keys)
Request A -> DynamoDB (idempotency_keys): PutItem pk=idem#k-91 status=PROCESSING, điều kiện attribute_not_exists(pk)
DynamoDB (idempotency_keys) --> Request A: OK | A được quyền xử lý thanh toán.
Request B -> DynamoDB (idempotency_keys): PutItem cùng pk, cùng điều kiện | App di động gửi lại sau 200 ms.
DynamoDB (idempotency_keys) -x Request B: ConditionalCheckFailedException | Không ghi gì.
Request B -> DynamoDB (idempotency_keys): GetItem pk=idem#k-91 (đọc nhất quán mạnh) | Biết đang xử lý hoặc lấy kết quả cũ.
Request A -> DynamoDB (idempotency_keys): UpdateItem status=DONE, result=..., ttl=+24h
```

**Transaction** (`TransactWriteItems`) ghi nhiều item (tới 100 item, tổng 4 MB) trên một hoặc nhiều bảng, tất cả hoặc không gì, có thể kèm điều kiện; tốn gấp đôi đơn vị so với ghi thường và có thể bị huỷ khi xung đột với ghi đồng thời.

**Hệ quả thực tế:** điều kiện trên một item giải quyết phần lớn nhu cầu đồng thời (chống trùng, trừ tồn, version); transaction cho khi bất biến trải nhiều item.

### 3.5 Nhất quán đọc, TTL và Streams

- **Đọc:** mặc định nhất quán dần (có thể chưa thấy ghi vừa xong trong khoảnh khắc ngắn); `ConsistentRead=true` trên bảng chính cho đọc nhất quán mạnh (tốn gấp đôi đơn vị đọc), không áp dụng cho GSI.
- **TTL:** thuộc tính chứa thời điểm hết hạn (epoch giây); DynamoDB xoá item hết hạn ở nền, không tính phí ghi, nhưng **không đúng giờ** (tài liệu nói thường trong vài ngày); item đã hết hạn chưa bị xoá vẫn đọc được, nên đọc phải tự lọc theo thời điểm.
- **Streams:** dòng thay đổi của bảng (giữ 24 giờ), theo thứ tự cho từng item; dùng để kích hoạt Lambda, đồng bộ sang hệ thống khác (tìm kiếm, phân tích).

**Hệ quả thực tế:** đọc ngay sau ghi quan trọng (idempotency) dùng đọc nhất quán mạnh; logic nghiệp vụ không được tin TTL xoá đúng giờ.

### 3.6 Đơn vị đọc ghi và chi phí của từng thao tác

Mọi thao tác được tính theo kích thước dữ liệu chạm tới, làm tròn lên:

1. **Ghi:** mỗi 1 KB của item là một đơn vị ghi (WCU ở provisioned, write request unit ở on-demand). Sửa một thuộc tính nhỏ của item 9 KB vẫn tính 9 đơn vị, vì DynamoDB ghi lại cả item. Mỗi GSI có thuộc tính bị đổi tính thêm đơn vị ghi riêng.
2. **Đọc:** mỗi 4 KB là một đơn vị đọc nhất quán mạnh, hoặc nửa đơn vị nếu nhất quán dần. `Query` tính theo **tổng** kích thước các item đọc được, không theo số item trả về sau filter.
3. **Transaction:** gấp đôi đơn vị so với thao tác thường.
4. **TTL xoá:** không tính phí ghi.

Ví dụ (số liệu minh hoạ): giỏ hàng lưu thành một item 12 KB, mỗi lần đổi số lượng một sản phẩm tốn 12 đơn vị ghi; lưu mỗi sản phẩm một item 300 byte thì chỉ tốn 1 đơn vị. Cùng dữ liệu, cách mô hình hoá thứ hai rẻ hơn hơn mười lần cho thao tác phổ biến nhất.

**Hệ quả thực tế:** giữ item nhỏ, tách thuộc tính lớn ít đổi (mô tả dài, ảnh) ra khỏi thuộc tính hay đổi (số lượng, trạng thái), và chỉ chiếu vào GSI những thuộc tính truy vấn thật sự cần.

## 4. Sử dụng trong thực tế

Mục này mô hình hoá và hiện thực các bảng DynamoDB của ShopNow bằng AWS SDK for Java v2.

### 4.1 Mô hình hoá từ cách truy cập

Bước đầu tiên là liệt kê câu hỏi, không phải thực thể:

| Câu hỏi | Tần suất | Khoá đáp ứng |
|---|---|---|
| Lấy giỏ hàng của user | Rất cao | PK `CART#u42`, SK `ITEM#sku` (Query cả partition) |
| Sửa số lượng một sản phẩm trong giỏ | Cao | PK `CART#u42`, SK `ITEM#sku-7` (UpdateItem) |
| 20 thông báo mới nhất của user | Cao | Bảng thông báo: PK `u42`, SK `createdAt`, Query giảm dần, giới hạn 20 |
| Thông báo chưa đọc của user | Trung bình | Lọc trên kết quả Query (ít item mỗi user) hoặc GSI thưa |
| Kiểm tra khoá idempotency | Cao | PK `idem#<key>` (GetItem, PutItem có điều kiện) |

Giỏ hàng được lưu thành nhiều item (mỗi sản phẩm một item) trong cùng partition key, thay vì một item chứa cả giỏ: sửa một sản phẩm không phải đọc ghi lại cả giỏ, hai thao tác đồng thời trên hai sản phẩm không ghi đè nhau, và giỏ lớn không chạm giới hạn 400 KB. Tiền tố trong khoá (`CART#`, `ITEM#`) là quy ước giúp đặt nhiều loại item chung một bảng (single-table design) khi cần; ShopNow giữ mỗi loại một bảng cho dễ hiểu, vì không có truy vấn nào cần đọc nhiều loại cùng lúc.

### 4.2 Bảng giỏ hàng với Enhanced Client

```java
@DynamoDbBean
public class CartLine {
    private String pk;          // CART#<userId>
    private String sk;          // ITEM#<sku>
    private int quantity;
    private long priceVnd;
    private long expiresAt;     // TTL: epoch giây

    @DynamoDbPartitionKey public String getPk() { return pk; }
    @DynamoDbSortKey public String getSk() { return sk; }
    // getter, setter còn lại (rút gọn)
}

@Repository
public class CartRepository {
    private final DynamoDbTable<CartLine> table;

    public CartRepository(DynamoDbEnhancedClient enhanced) {
        this.table = enhanced.table("shopnow-cart", TableSchema.fromBean(CartLine.class));
    }

    public List<CartLine> lines(String userId) {
        return table.query(QueryConditional.keyEqualTo(k -> k.partitionValue("CART#" + userId)))
                    .items().stream().toList();
    }

    public void put(String userId, String sku, int qty, long price) {
        CartLine line = new CartLine();
        line.setPk("CART#" + userId); line.setSk("ITEM#" + sku);
        line.setQuantity(qty); line.setPriceVnd(price);
        line.setExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS).getEpochSecond());
        table.putItem(line);   // đặt số lượng tuyệt đối: chạy lại vẫn đúng (idempotent)
    }
}
```

`DynamoDbEnhancedClient` là bean dựng từ `DynamoDbClient`. `query` tự phân trang qua các trang 1 MB khi duyệt `items()`. Ghi số lượng tuyệt đối thay vì cộng thêm giúp thao tác chạy lại an toàn khi retry. Bảng dùng chế độ on-demand vì tải giỏ hàng dao động mạnh theo chiến dịch.

### 4.3 Khoá idempotency với điều kiện và TTL

```java
public boolean tryAcquire(String idemKey) {
    try {
        client.putItem(r -> r.tableName("shopnow-idempotency")
            .item(Map.of(
                "pk", AttributeValue.fromS("idem#" + idemKey),
                "status", AttributeValue.fromS("PROCESSING"),
                "expiresAt", AttributeValue.fromN(Long.toString(Instant.now().plus(Duration.ofDays(1)).getEpochSecond()))))
            .conditionExpression("attribute_not_exists(pk)"));
        return true;
    } catch (ConditionalCheckFailedException e) {
        return false;     // đã có request khác giữ khoá: đọc lại bằng ConsistentRead để lấy kết quả
    }
}
```

So với Redis (bài `redis-atomicity-lua`), khoá idempotency trên DynamoDB bền hơn (ghi đồng bộ nhiều AZ, không mất khi failover) và có TTL không tốn phí ghi. Khi đọc lại khoá để trả kết quả cũ, dùng `consistentRead(true)` vì request trùng thường tới ngay sau request đầu. Logic kiểm tra phải tự bỏ qua item có `expiresAt` đã qua nhưng chưa bị TTL xoá.

### 4.4 Lịch sử thông báo theo thời gian

Bảng `shopnow-notifications`: PK `userId`, SK `createdAt#notificationId` (thêm id để hai thông báo cùng mili giây không đè nhau). Lấy 20 thông báo mới nhất:

```java
QueryEnhancedRequest req = QueryEnhancedRequest.builder()
    .queryConditional(QueryConditional.keyEqualTo(k -> k.partitionValue(userId)))
    .scanIndexForward(false)      // giảm dần theo sort key: mới nhất trước
    .limit(20)
    .build();
List<Notification> latest = notifications.query(req).items().stream().limit(20).toList();
```

TTL 90 ngày tự dọn dữ liệu cũ, không tốn phí ghi, không gây vacuum như `DELETE` trên PostgreSQL. Partition key `userId` phân bố đều tải; người dùng cực kỳ hoạt động (tài khoản bot gửi hàng triệu thông báo) là trường hợp cần giới hạn ở tầng ứng dụng để không thành hot partition.

### 4.5 Xử lý throttling và cấu hình retry

SDK v2 retry tự động lỗi throttling với backoff có jitter. Cấu hình cho đường đi nhạy độ trễ:

```java
DynamoDbClient client = DynamoDbClient.builder()
    .region(Region.AP_SOUTHEAST_1)
    .overrideConfiguration(c -> c
        .apiCallTimeout(Duration.ofSeconds(2))             // tổng thời gian kể cả retry
        .apiCallAttemptTimeout(Duration.ofMillis(500))     // mỗi lần thử
        .retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder().maxAttempts(4).build()))
    .build();
```

Timeout tổng giữ request của người dùng không treo lâu; khi vẫn thất bại, API trả lỗi tạm thời rõ ràng. Song song, cảnh báo metric `ThrottledRequests` và `ReadThrottleEvents`/`WriteThrottleEvents` (cả bảng lẫn từng GSI), và bật **CloudWatch Contributor Insights** cho bảng để thấy partition key nào bị truy cập và throttle nhiều nhất: đây là công cụ trực tiếp nhất để tìm hot key.

### 4.6 Kiểm thử với DynamoDB Local

```java
@Container
static GenericContainer<?> dynamo = new GenericContainer<>("amazon/dynamodb-local:2.5.2").withExposedPorts(8000);

DynamoDbClient client = DynamoDbClient.builder()
    .endpointOverride(URI.create("http://localhost:" + dynamo.getMappedPort(8000)))
    .region(Region.AP_SOUTHEAST_1)
    .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
    .build();
```

Test tạo bảng bằng cùng định nghĩa với Terraform, kiểm tra: ghi có điều kiện trả lỗi đúng cho request trùng, Query trả đúng thứ tự, giỏ hàng nhiều sản phẩm không vượt giới hạn. DynamoDB Local không mô phỏng throttling, partition hay TTL; các hành vi đó kiểm chứng bằng load test trên staging với bảng thật.

### 4.7 Đọc báo cáo mà không Scan bảng production

Đội phân tích muốn thống kê giỏ hàng bị bỏ quên. Thay vì `Scan` bảng production (đọc mọi item, tốn đơn vị đọc, cạnh tranh với tải thật), ShopNow dùng **export to S3** (dựa trên PITR, không tốn năng lực đọc của bảng) mỗi đêm, rồi truy vấn bằng Athena. Với nhu cầu gần thời gian thực, DynamoDB Streams đẩy thay đổi qua Lambda sang hệ thống phân tích. Nguyên tắc: đường truy cập của ứng dụng là `GetItem`/`Query`; mọi thứ cần quét toàn bộ đi đường khác.

Export cũng là cách sao lưu ngoài bảng: bật **PITR** cho mọi bảng production (khôi phục tới bất kỳ giây nào trong 35 ngày, vào một bảng mới) và giữ bản export hằng tuần ở S3 với lifecycle sang Glacier. Khôi phục PITR tạo bảng mới, không ghi đè bảng đang chạy, nên quy trình giống Aurora: trích phần dữ liệu cần và ghi bù, thay vì chuyển ứng dụng sang bảng khôi phục.

### 4.8 Chuyển giỏ hàng từ Aurora sang DynamoDB không gián đoạn

Giỏ hàng đang nằm trong bảng `cart_items` của Aurora. ShopNow chuyển sang DynamoDB theo bốn bước, mỗi bước có cờ tính năng để quay lui:

1. **Ghi kép:** mọi thao tác giỏ hàng ghi vào Aurora (vẫn là nguồn chính) và ghi thêm vào DynamoDB; lỗi ghi DynamoDB chỉ ghi log và metric, không làm request thất bại.
2. **Nạp dữ liệu cũ:** job đọc Aurora theo lô (theo `user_id` tăng dần) và `putItem` sang DynamoDB, chỉ ghi nếu item chưa có hoặc cũ hơn (condition theo `updatedAt`) để không đè dữ liệu mới từ bước 1.
3. **Đọc so sánh:** một phần nhỏ request đọc cả hai nguồn và so sánh; khác nhau thì ghi metric kèm `userId` để điều tra. Chạy tới khi tỉ lệ khác nhau về 0 trong vài ngày.
4. **Chuyển đọc và ghi chính:** DynamoDB thành nguồn chính, Aurora chỉ ghi kép thêm một thời gian làm đường lui, rồi ngừng và xoá bảng cũ.

Hai chi tiết quyết định: thao tác ghi phải idempotent (đặt số lượng tuyệt đối) để ghi kép và nạp lại không làm sai số liệu; và cờ tính năng tách riêng "ghi kép", "đọc so sánh", "đọc từ DynamoDB" để mỗi bước quay lui được trong vài giây. Kết quả đo được sau khi chuyển (số liệu minh hoạ): số kết nối Aurora giờ sale giảm khoảng 40%, độ trễ p99 thao tác giỏ hàng ổn định dưới 15 ms bất kể tải.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hot partition bị throttle dù bảng còn năng lực

- **Triệu chứng:** đợt sale, ghi vào bảng đếm lượt xem báo throttling, độ trễ tăng; metric năng lực tiêu thụ của bảng chỉ 20%.
- **Nguyên nhân:** mọi lượt xem sản phẩm flash sale ghi cùng một partition key.
- **Phát hiện:** Contributor Insights chỉ ra partition key nóng; `WriteThrottleEvents`.
- **Khắc phục:** chia khoá (write sharding) với hậu tố ngẫu nhiên, hoặc gộp ghi trong ứng dụng.
- **Phòng ngừa:** khi thiết kế, hỏi "giá trị partition key nào có thể nhận tải tập trung?"; load test với phân bố lệch.

### 5.2 Scan trên đường đi của request

- **Triệu chứng:** API "tìm giỏ hàng có sản phẩm X" chậm vài giây, hoá đơn DynamoDB tăng mạnh theo số lần gọi.
- **Nguyên nhân:** dùng `Scan` với filter; filter áp dụng **sau** khi đọc, nên vẫn tính toàn bộ dữ liệu đã đọc.
- **Phát hiện:** metric `ConsumedReadCapacityUnits` tăng theo số request; code có `scan(`.
- **Khắc phục:** thêm GSI theo thuộc tính cần tìm, hoặc chuyển truy vấn sang hệ thống khác.
- **Phòng ngừa:** quy tắc review: không có `Scan` trong đường đi của request; báo cáo dùng export S3.

### 5.3 GSI throttle làm chặn ghi bảng chính

- **Triệu chứng:** ghi vào bảng đơn hàng bị throttle dù bảng chính đủ năng lực.
- **Nguyên nhân:** GSI theo `merchantId` (provisioned) có năng lực ghi thấp; một người bán lớn tạo hot partition trên GSI; DynamoDB chặn ghi bảng chính để GSI không tụt quá xa.
- **Phát hiện:** `WriteThrottleEvents` của GSI; Contributor Insights cho GSI.
- **Khắc phục:** tăng năng lực GSI hoặc chuyển on-demand; đổi khoá GSI để phân bố tốt hơn.
- **Phòng ngừa:** giám sát throttling của từng GSI; khoá GSI cũng phải phân bố đều.

### 5.4 Tin TTL xoá đúng giờ

- **Triệu chứng:** khoá idempotency hết hạn từ hôm qua vẫn chặn request mới; mã giảm giá hết hạn vẫn được áp dụng.
- **Nguyên nhân:** TTL xoá ở nền, có thể trễ nhiều giờ tới vài ngày; code coi "còn tồn tại" là "còn hiệu lực".
- **Phát hiện:** item có `expiresAt` trong quá khứ vẫn được đọc.
- **Khắc phục:** thêm điều kiện thời gian khi đọc, và trong condition expression (`attribute_not_exists(pk) OR expiresAt < :now`).
- **Phòng ngừa:** TTL chỉ là cơ chế dọn dữ liệu, không phải logic nghiệp vụ.

### 5.5 Item vượt 400 KB

- **Triệu chứng:** ghi giỏ hàng của vài khách lớn báo `ValidationException: Item size has exceeded the maximum allowed size`.
- **Nguyên nhân:** cả giỏ hàng cùng lịch sử thay đổi lưu trong một item dạng danh sách lồng nhau.
- **Phát hiện:** lỗi ghi; đo kích thước item lớn nhất.
- **Khắc phục:** tách thành nhiều item theo sort key (mục 4.1); dữ liệu lớn đưa sang S3, item giữ đường dẫn.
- **Phòng ngừa:** mô hình hoá item có kích thước bị chặn; kiểm tra kích thước trong test.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| On-demand hay provisioned | On-demand cho tải khó đoán; provisioned + auto scaling cho tải ổn định | On-demand đắt hơn mỗi request khi tải đều |
| Một bảng hay nhiều bảng | Nhiều bảng khi truy vấn không trộn loại item | Single-table giảm số request nhưng khó hiểu, khó thay đổi |
| GSI | Chỉ khi có câu hỏi thật cần nó | Tốn ghi, nhất quán dần, có thể throttle bảng chính |
| Đọc nhất quán mạnh | Chỉ khi cần đọc ngay sau ghi | Gấp đôi chi phí đọc, không có trên GSI |
| DynamoDB hay Aurora | DynamoDB cho truy cập theo khoá quy mô lớn | Mất truy vấn linh hoạt và JOIN |

## 7. Góc phỏng vấn

:::interview "Thiết kế bảng DynamoDB: chọn partition key, sort key, GSI theo cách truy cập thế nào?"
Bắt đầu từ danh sách câu hỏi và tần suất, không từ thực thể. Partition key phải có nhiều giá trị và tải trải đều (`userId`, `orderId`), không dùng giá trị ít như `status` hay `date`; sort key tổ chức item trong partition theo thứ tự cần đọc (thời gian, loại item với tiền tố) để mỗi câu hỏi là `GetItem` hoặc `Query` một partition. GSI cho câu hỏi theo khoá khác, chấp nhận nhất quán dần và chi phí ghi thêm; LSI phải tạo cùng bảng. Tách dữ liệu lớn thành nhiều item để không vượt 400 KB. Điểm trừ: dùng `Scan` với filter thay cho thiết kế khoá.
:::

:::interview "DynamoDB bị throttle vì hot partition: phát hiện và xử lý? Conditional write dùng để làm gì?"
Mỗi partition có giới hạn đọc ghi riêng; một giá trị partition key nhận tải tập trung thì bị throttle dù tổng năng lực bảng còn thừa, tăng capacity không giúp. Phát hiện bằng metric throttle (cả GSI) và Contributor Insights. Xử lý bằng chia khoá với hậu tố (write sharding), gộp ghi trong ứng dụng, cache đọc, đổi thiết kế khoá. Conditional write cho phép ghi chỉ khi điều kiện đúng, nguyên tử trên một item: chống trùng (`attribute_not_exists`), optimistic locking theo version, trừ tồn kho khi đủ; điều kiện sai trả `ConditionalCheckFailedException`.
:::

## Key takeaways

- Thiết kế DynamoDB từ câu hỏi: mỗi truy vấn nóng là `GetItem` hoặc `Query` trên một partition key.
- Partition key nhiều giá trị, tải đều; hot key bị throttle dù bảng còn năng lực.
- GSI nhất quán dần, tốn ghi, và throttle của GSI chặn ghi bảng chính.
- Ghi có điều kiện cho chống trùng, version, trừ tồn; transaction khi bất biến trải nhiều item.
- TTL không đúng giờ; không Scan trên đường đi của request, báo cáo dùng export S3.
