---
id: art-kafka-event-design-schema
slug: kafka-event-design-schema
title: "Thiết kế sự kiện Kafka và tiến hoá schema: Avro, Protobuf, Schema Registry"
summary: "Nên đưa gì vào event, đặt tên topic và event thế nào; JSON, Avro, Protobuf; Schema Registry và các chế độ tương thích; thay đổi schema không làm hỏng consumer và thứ tự triển khai producer, consumer."
topic: kafka
subtopic: "Nâng cao"
level: advanced
readTimeMin: 31
tags: [kafka, event-design, schema-registry, avro, protobuf, schema-evolution, compatibility]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-27, q-kafka-35]
relatedArticles: [spring-kafka-basics, kafka-partitioning-ordering, kafka-outbox-cdc, kafka-real-world-problems, kafka-production-incidents, system-design-event-sourcing-cqrs]
---

Một topic Kafka là một **hợp đồng** giữa đội phát sự kiện và mọi đội đọc nó, kể cả những đội chưa tồn tại lúc topic được tạo. Khác với API REST, nơi phiên bản cũ và mới có thể chạy song song trên hai đường dẫn, dữ liệu trong topic **ở lại**: consumer sẽ đọc cả sự kiện ghi tuần trước bằng schema cũ lẫn sự kiện ghi hôm nay bằng schema mới. Một lần đổi tên field "cho đẹp" có thể làm năm service chết cùng lúc lúc 2 giờ sáng. Bài này đi qua hai nửa của hợp đồng đó: nội dung (event nên chứa gì) và hình thức (schema được kiểm tra và tiến hoá thế nào).

## 1. Tổng quan: thiết kế sự kiện và schema là gì, tại sao cần

Mục này trả lời: điều gì làm một sự kiện "tốt", và vì sao cần một cơ chế kiểm soát schema thay vì thoả thuận miệng giữa các đội.

### 1.1 Vấn đề cần giải quyết

Những sự cố "hợp đồng" ở **ShopNow**:

- `order-service` đổi field `totalAmount` thành `total` trong lần tái cấu trúc; `invoice-service` và `analytics` nhận giá trị null, xuất hoá đơn 0 đồng cho 1.200 đơn trước khi có người phát hiện.
- Thêm giá trị `PARTIALLY_REFUNDED` vào enum `OrderStatus`; `notification-service` (Jackson, enum Java) ném lỗi deserialize cho mọi sự kiện có giá trị mới, partition đứng.
- `OrderPlaced` chỉ chứa `orderId`; mỗi consumer gọi lại API `order-service` để lấy chi tiết; trong flash sale, `order-service` nhận gấp 6 lần tải chỉ để phục vụ consumer của chính sự kiện mình phát.
- Một đội đưa nguyên entity JPA `Order` vào sự kiện; event chứa 40 field nội bộ, số thẻ được che một phần, và dung lượng 30 KB mỗi bản ghi.

### 1.2 Thiết kế sự kiện và schema là gì

**Thiết kế sự kiện** là quyết định: sự kiện gọi là gì, mang thông tin gì, thuộc topic nào, key là gì, metadata nào đi kèm. **Schema** là mô tả hình thức của dữ liệu (field, kiểu, bắt buộc hay không, giá trị mặc định). **Schema Registry** là dịch vụ lưu các phiên bản schema theo **subject** (thường là `<topic>-value`), cấp **schema id**, và **kiểm tra tương thích** khi có phiên bản mới. Producer ghi kèm schema id vào mỗi record; consumer dùng id đó để lấy đúng schema đã dùng khi ghi.

Hình dung một biểu mẫu hành chính được nhiều cơ quan sử dụng. Thay đổi biểu mẫu phải qua phòng quản lý biểu mẫu (Registry), nơi kiểm tra: biểu mẫu mới có khiến các cơ quan đang dùng biểu mẫu cũ không đọc được hồ sơ mới không, và hồ sơ cũ đã nộp có còn đọc được bằng biểu mẫu mới không. Mỗi hồ sơ được đóng dấu số phiên bản biểu mẫu (schema id).

### 1.3 Dùng để làm gì

- **Ngăn thay đổi phá vỡ** trước khi lên production: Registry từ chối schema không tương thích.
- **Cho phép tiến hoá độc lập**: producer thêm field mà không phải chờ mọi consumer.
- **Giảm kích thước**: Avro, Protobuf nhị phân nhỏ hơn JSON nhiều, không lặp tên field.
- **Tài liệu sống**: schema là tài liệu chính xác nhất của sự kiện, có lịch sử phiên bản.

### 1.4 Khi nào cần và khi nào không

Cần Schema Registry khi topic có nhiều đội consumer, sống lâu, hoặc dữ liệu đi vào kho dữ liệu. Với một vài service trong cùng một đội, JSON với test hợp đồng có thể đủ. Dù dùng định dạng nào, các nguyên tắc thiết kế sự kiện (mục 3.1–3.3) đều áp dụng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Kafka cơ bản](spring-kafka-basics), [Partition và thứ tự](kafka-partitioning-ordering).

- **Mục 2**: thuật ngữ.
- **Mục 3**: loại sự kiện và nội dung; metadata và đặt tên; JSON, Avro, Protobuf; Schema Registry và định dạng trên dây; chế độ tương thích; quy tắc tiến hoá; thứ tự triển khai; nhiều loại sự kiện trong một topic.
- **Mục 4**: phong bì sự kiện, Avro với Spring Kafka, kiểm tra tương thích trong CI, thêm field, thay đổi phá vỡ qua topic mới, enum an toàn, Protobuf, JSON có kỷ luật.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Event notification** | Sự kiện mỏng: chỉ báo "có chuyện xảy ra" kèm id | `{orderId}` |
| **Event-carried state transfer** | Sự kiện mang đủ trạng thái để consumer không cần gọi lại | `{orderId, items, total, address}` |
| **Domain event** | Sự kiện nội bộ của một bounded context | `OrderLineAdjusted` |
| **Integration event** | Sự kiện công bố cho bên ngoài, ổn định | `OrderPlaced` v1 |
| **Subject** | Tên nhóm phiên bản schema trong Registry | `order-events-value` |
| **Schema id** | Số toàn cục định danh một schema | 1047 |
| **Writer schema** | Schema producer dùng khi ghi | v3 |
| **Reader schema** | Schema consumer dùng để đọc | v2 |
| **BACKWARD** | Schema mới đọc được dữ liệu ghi bằng schema trước | Mặc định của Confluent Schema Registry |
| **FORWARD** | Schema cũ đọc được dữ liệu ghi bằng schema mới | — |
| **FULL** | Cả hai | — |
| **TRANSITIVE** | Kiểm tra với **mọi** phiên bản trước, không chỉ bản gần nhất | `BACKWARD_TRANSITIVE` |
| **Tolerant reader** | Consumer bỏ qua field lạ, không giả định quá nhiều | Jackson bỏ qua field không biết |

**Mô hình tư duy:** tại một thời điểm bất kỳ, topic chứa dữ liệu ghi bởi **nhiều phiên bản** schema (trong suốt thời gian retention), và có **nhiều phiên bản** consumer đang đọc (đang deploy cuốn chiếu, đội chậm nâng cấp). Mọi thay đổi schema phải trả lời: mọi cặp (phiên bản ghi, phiên bản đọc) có thể cùng tồn tại có còn hoạt động không? Chế độ tương thích là cách để Registry trả lời câu đó thay bạn.

## 3. Cơ chế hoạt động

Mục này đi từ nội dung sự kiện, qua định dạng và Registry, tới quy tắc tiến hoá và thứ tự triển khai.

### 3.1 Sự kiện nên mang gì

Ba kiểu, mỗi kiểu một cái giá:

1. **Event notification** (mỏng): `OrderPlaced {orderId}`. Producer đơn giản, không lộ dữ liệu; nhưng mọi consumer phải gọi lại producer để lấy chi tiết. Hệ quả: tải dội ngược về producer đúng lúc nó bận nhất, consumer phụ thuộc vào producer còn sống, và dữ liệu consumer đọc được là trạng thái **hiện tại** chứ không phải trạng thái **lúc sự kiện xảy ra** (đơn có thể đã bị sửa).
2. **Event-carried state transfer** (dày): `OrderPlaced {orderId, customerId, items[], total, currency, shippingAddress, placedAt}`. Consumer tự đủ, không gọi lại; dữ liệu đúng tại thời điểm sự kiện. Cái giá: event lớn hơn, hợp đồng rộng hơn (khó thay đổi hơn), có nguy cơ mang dữ liệu nhạy cảm.
3. **Delta**: `OrderAddressChanged {orderId, newAddress}`. Nhỏ, rõ ý nghĩa nghiệp vụ; consumer cần đọc đủ chuỗi sự kiện theo thứ tự để có trạng thái.

ShopNow chọn: **integration event dày vừa đủ**: mang những gì consumer đã biết cần, cộng `version` của aggregate (bài [Partition và thứ tự](kafka-partitioning-ordering)); không mang field nội bộ (cờ kỹ thuật, khoá ngoại nội bộ), không mang dữ liệu nhạy cảm không cần thiết (số thẻ, mật khẩu, ngày sinh). Với dữ liệu nhạy cảm mà consumer thật sự cần, dùng token hoặc mã hoá theo khoá của từng khách.

Hệ quả thực tế: sự kiện là **API công khai** của service; thiết kế nó như thiết kế API, không phải như dump bảng database. Đặc biệt không serialize entity JPA trực tiếp.

### 3.2 Metadata, đặt tên và tổ chức topic

Mỗi sự kiện cần một **phong bì** (envelope) metadata thống nhất:

| Thông tin | Vị trí | Mục đích |
|---|---|---|
| `eventId` (UUID) | Value hoặc header | Chống trùng ở consumer, truy vết |
| `eventType` | Header (và/hoặc value) | Chọn cách xử lý, định tuyến |
| `occurredAt` | Value | Thời điểm nghiệp vụ (khác timestamp record) |
| `aggregateId`, `version` | Value (aggregateId cũng là key) | Thứ tự, guard phiên bản |
| `source` | Header | Service phát |
| `traceparent` | Header | Truy vết phân tán (W3C Trace Context) |
| `schemaVersion` | Ngầm trong schema id | Tiến hoá |

Đặc tả **CloudEvents** chuẩn hoá các thuộc tính này (`id`, `source`, `type`, `time`, `subject`) và có cách ánh xạ sang header Kafka (`ce_id`, `ce_type`...); dùng khi cần trao đổi sự kiện giữa nhiều tổ chức hoặc nền tảng.

Đặt tên: sự kiện ở **thì quá khứ** (`OrderPlaced`, `PaymentCaptured`), không phải mệnh lệnh (`PlaceOrder` là command). Tên topic theo quy ước thống nhất, ví dụ `<domain>.<aggregate>.events` hoặc ngắn gọn như ShopNow (`order-events`); hậu tố phiên bản (`.v2`) chỉ khi có thay đổi phá vỡ (mục 4.5).

**Một topic một aggregate, nhiều loại sự kiện** (`order-events` chứa `OrderPlaced`, `OrderPaid`, `OrderCancelled`) giữ được thứ tự giữa các loại sự kiện của cùng đơn. **Một topic một loại sự kiện** đơn giản cho consumer chỉ quan tâm một loại, nhưng mất thứ tự giữa các loại. ShopNow chọn kiểu thứ nhất cho các luồng chuyển trạng thái.

### 3.3 JSON, Avro, Protobuf

| Tiêu chí | JSON | Avro | Protobuf |
|---|---|---|---|
| Đọc bằng mắt | Có | Không (nhị phân) | Không |
| Kích thước | Lớn (lặp tên field) | Nhỏ | Nhỏ |
| Schema | Tuỳ chọn (JSON Schema) | Bắt buộc, cần writer schema để đọc | Bắt buộc, field đánh số |
| Tiến hoá | Tự kỷ luật | Theo tên field, giá trị mặc định | Theo số field, không dùng lại số |
| Sinh code Java | Không cần | Có (SpecificRecord) hoặc GenericRecord | Có |
| Hệ sinh thái | Mọi nơi | Kafka, Hadoop, kho dữ liệu | gRPC, đa ngôn ngữ |

Điểm khác biệt quan trọng của Avro: dữ liệu nhị phân **không chứa tên field**; muốn đọc phải có **đúng schema đã dùng để ghi**. Đó là lý do Avro gần như luôn đi cùng Schema Registry: mỗi record mang schema id để consumer lấy writer schema, rồi **phân giải** sang reader schema của mình.

### 3.4 Schema Registry và định dạng trên dây

Với serializer của Confluent (Avro, Protobuf, JSON Schema), value của record có dạng:

```text
[byte 0: magic = 0][byte 1–4: schema id, big-endian][phần còn lại: dữ liệu đã mã hoá]
```

(Protobuf có thêm chỉ số message sau schema id.) Luồng ghi và đọc:

1. Producer serialize object: tìm schema tương ứng; nếu `auto.register.schemas=true` (mặc định của serializer), gửi schema lên Registry để đăng ký dưới subject `<topic>-value` (theo `TopicNameStrategy`).
2. Registry kiểm tra tương thích với các phiên bản trước theo chế độ của subject; tương thích thì trả về schema id (cũ nếu trùng hệt, mới nếu khác); không tương thích thì trả lỗi 409, producer ném `SerializationException`.
3. Producer ghi `0 + id + dữ liệu`. Schema id được cache, các lần sau không gọi Registry.
4. Consumer đọc 5 byte đầu, lấy id, gọi Registry `GET /schemas/ids/{id}` (cache sau lần đầu) để có writer schema.
5. Consumer phân giải writer schema sang reader schema (class sinh từ schema phiên bản consumer biết): field có trong writer mà reader không biết thì bỏ qua; field reader cần mà writer không có thì dùng giá trị mặc định trong reader schema; không có mặc định thì lỗi.

```flow
title: Producer đăng ký schema mới, Registry từ chối thay đổi phá vỡ
actors: order-service, Schema Registry, order-events
order-service -> Schema Registry: đăng ký OrderPlaced v4 dưới order-events-value | v4 xoá field total và thêm grandTotal không có mặc định.
Schema Registry -> Schema Registry: kiểm tra BACKWARD_TRANSITIVE với v1, v2, v3 | Reader v4 cần grandTotal, dữ liệu v1–v3 không có, không có mặc định.
Schema Registry --> order-service: 409 không tương thích: READER_FIELD_MISSING_DEFAULT_VALUE grandTotal
order-service -x order-events: SerializationException, không record nào được ghi | Lỗi nổ ra ở producer, không lan tới consumer.
note order-service: sửa: thêm grandTotal kèm default, giữ total thêm một thời gian
order-service -> Schema Registry: đăng ký v4 sửa lại
Schema Registry --> order-service: tương thích, schema id 1052
order-service -> order-events: ghi record: byte 0, id 1052, dữ liệu Avro
```

Ở production, ShopNow tắt `auto.register.schemas` và đăng ký schema bằng pipeline CI (mục 4.3), để lỗi tương thích hiện ra lúc review chứ không phải lúc deploy.

### 3.5 Chế độ tương thích

| Chế độ | Kiểm tra | Ai nâng cấp trước | Thay đổi cho phép (Avro) |
|---|---|---|---|
| `BACKWARD` (mặc định) | Schema mới đọc được dữ liệu của bản ngay trước | Consumer | Thêm field có mặc định; xoá field |
| `BACKWARD_TRANSITIVE` | Schema mới đọc được dữ liệu của mọi bản trước | Consumer | Như trên, với mọi bản |
| `FORWARD` | Bản ngay trước đọc được dữ liệu của schema mới | Producer | Thêm field; xoá field có mặc định |
| `FORWARD_TRANSITIVE` | Mọi bản trước đọc được dữ liệu mới | Producer | Như trên, với mọi bản |
| `FULL` | Cả hai, với bản ngay trước | Bất kỳ | Thêm/xoá field có mặc định |
| `FULL_TRANSITIVE` | Cả hai, với mọi bản | Bất kỳ | Như trên, với mọi bản |
| `NONE` | Không kiểm tra | — | Mọi thứ (nguy hiểm) |

Vì sao **TRANSITIVE** quan trọng với Kafka: topic giữ dữ liệu của nhiều phiên bản trong suốt retention. Một consumer mới đọc từ đầu topic sẽ gặp dữ liệu v1, v2, v3; kiểm tra chỉ với bản ngay trước (v3) có thể bỏ sót việc v4 không đọc được v1. ShopNow đặt `FULL_TRANSITIVE` cho topic công khai và `BACKWARD_TRANSITIVE` cho topic nội bộ một đội.

### 3.6 Quy tắc tiến hoá theo từng loại thay đổi

| Thay đổi | Avro | Protobuf | JSON (tolerant reader) |
|---|---|---|---|
| Thêm field tuỳ chọn | An toàn nếu có `default` | An toàn (số field mới) | An toàn nếu consumer bỏ qua field lạ |
| Thêm field bắt buộc | Phá BACKWARD | Proto3 không có "bắt buộc" | Phá consumer cũ nếu họ kiểm tra |
| Xoá field | An toàn nếu field có `default` (cho reader cũ) | An toàn nếu đánh `reserved` số và tên | Phá consumer đang dùng |
| Đổi tên field | Xoá + thêm; dùng `aliases` để reader mới đọc tên cũ | Tên không lên dây: đổi tên an toàn về dây, nhưng phá code | Phá |
| Đổi kiểu | Hầu hết phá; vài phép nới rộng được (int → long) | Hầu hết phá | Phá |
| Thêm giá trị enum | Phá reader cũ nếu enum không có `default` (Avro 1.9+) | Reader cũ thấy giá trị không biết (số) | Phá nếu reader map sang enum Java cứng |
| Đổi kiểu key | Phá phân bổ partition và compaction | Như trên | Như trên |

Hệ quả thực tế: hầu như mọi thay đổi an toàn đều có dạng "**thêm, kèm mặc định**"; mọi thay đổi khác cần một chiến lược nhiều bước (mục 4.4, 4.5).

### 3.7 Thứ tự triển khai producer và consumer

Chế độ tương thích quyết định thứ tự:

- **BACKWARD**: schema mới đọc được dữ liệu cũ. Nâng **consumer trước** (chúng đọc được cả dữ liệu cũ và, nếu thay đổi là thêm field có mặc định, cả dữ liệu mới), rồi mới nâng producer.
- **FORWARD**: schema cũ đọc được dữ liệu mới. Nâng **producer trước**; consumer cũ vẫn đọc được dữ liệu mới, nâng sau khi tiện.
- **FULL**: thứ tự nào cũng được; đây là lý do FULL hợp với topic có nhiều đội consumer mà producer không điều phối được.

Sơ đồ dưới cho thấy consumer phiên bản cũ đọc dữ liệu do producer phiên bản mới ghi, dưới chế độ FULL:

```flow
title: Consumer đọc record theo schema id, phân giải sang schema của mình
actors: notification (reader v3), order-events, Schema Registry
notification (reader v3) -> order-events: poll
order-events --> notification (reader v3): record: byte 0, schema id 1052 (v4), dữ liệu
notification (reader v3) -> Schema Registry: GET /schemas/ids/1052 | Chỉ gọi lần đầu, sau đó dùng cache.
Schema Registry --> notification (reader v3): writer schema v4
notification (reader v3) -> notification (reader v3): giải mã theo v4, phân giải sang v3 | Field grandTotal (mới ở v4) bị bỏ qua vì v3 không biết.
notification (reader v3) -> notification (reader v3): field total có trong v4: đọc bình thường
notification (reader v3) -> notification (reader v3): field couponCode có trong v3 nhưng v4 đã xoá: dùng default null | Có default nên không lỗi.
note notification (reader v3): consumer cũ vẫn chạy đúng; nâng lên v4 lúc nào tiện
```

### 3.8 Nhiều loại sự kiện trong một topic

Với `TopicNameStrategy` (mặc định), mỗi topic có **một** subject cho value, nên chỉ một schema "gốc". Để đặt nhiều loại sự kiện vào một topic:

1. **`TopicRecordNameStrategy`** (hoặc `RecordNameStrategy`): subject theo tên record (`order-events-com.shopnow.OrderPlaced`), mỗi loại tiến hoá riêng. Cách đơn giản nhất cho Avro.
2. **Union ở mức gốc** (Avro) hoặc **`oneof`** (Protobuf): một schema gốc chứa mọi loại; thêm loại mới là thay đổi schema gốc. Registry hỗ trợ schema reference để chia schema thành nhiều file.

Consumer chỉ quan tâm một vài loại cần bỏ qua loại khác một cách có chủ đích (lọc theo header `eventType` trước khi deserialize, hoặc dùng `RecordFilterStrategy` của Spring Kafka), thay vì lỗi khi gặp loại không biết.

## 4. Sử dụng trong thực tế

### 4.1 Phong bì sự kiện của ShopNow

Thư viện dùng chung `shopnow-events` định nghĩa header và quy tắc:

```java
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Headers;

public final class EventHeaders {
    public static final String EVENT_ID = "shopnow-event-id";
    public static final String EVENT_TYPE = "shopnow-event-type";
    public static final String SOURCE = "shopnow-source";

    public static <V> ProducerRecord<String, V> envelope(String topic, String aggregateId,
                                                         String eventType, String source, V payload) {
        var record = new ProducerRecord<String, V>(topic, aggregateId, payload);
        Headers h = record.headers();
        h.add(EVENT_ID, UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        h.add(EVENT_TYPE, eventType.getBytes(StandardCharsets.UTF_8));
        h.add(SOURCE, source.getBytes(StandardCharsets.UTF_8));
        return record;   // traceparent do Micrometer Tracing tự thêm khi bật observation
    }
}
```

Điểm quyết định: `eventId` sinh **một lần** khi tạo sự kiện (lưu trong outbox nếu dùng outbox) để mọi lần gửi lại mang cùng id; `eventType` ở header để consumer lọc mà không cần deserialize; key luôn là `aggregateId`. Với Avro, `eventId`, `occurredAt`, `version` còn nằm trong schema value để kho dữ liệu có đủ thông tin khi header bị bỏ qua.

### 4.2 Avro với Spring Kafka và Schema Registry

Schema `OrderPlaced` (file `src/main/avro/OrderPlaced.avsc`, sinh class bằng `avro-maven-plugin`):

```json
{
  "type": "record",
  "name": "OrderPlaced",
  "namespace": "com.shopnow.events.order",
  "fields": [
    {"name": "eventId", "type": "string"},
    {"name": "orderId", "type": "string"},
    {"name": "customerId", "type": "string"},
    {"name": "version", "type": "long"},
    {"name": "occurredAt", "type": {"type": "long", "logicalType": "timestamp-millis"}},
    {"name": "currency", "type": "string", "default": "VND"},
    {"name": "total", "type": {"type": "bytes", "logicalType": "decimal", "precision": 15, "scale": 2}},
    {"name": "items", "type": {"type": "array", "items": {
      "type": "record", "name": "OrderItem", "fields": [
        {"name": "sku", "type": "string"},
        {"name": "quantity", "type": "int"},
        {"name": "unitPrice", "type": {"type": "bytes", "logicalType": "decimal", "precision": 15, "scale": 2}}
      ]}}},
    {"name": "channel", "type": ["null", "string"], "default": null}
  ]
}
```

```yaml
spring:
  kafka:
    producer:
      value-serializer: io.confluent.kafka.serializers.KafkaAvroSerializer
      properties:
        schema.registry.url: https://schema-registry.shopnow.internal
        auto.register.schemas: false
        use.latest.version: true
    consumer:
      value-deserializer: org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
      properties:
        spring.deserializer.value.delegate.class: io.confluent.kafka.serializers.KafkaAvroDeserializer
        schema.registry.url: https://schema-registry.shopnow.internal
        specific.avro.reader: true
```

Điểm quyết định:

- Tiền dùng `decimal` logical type, không dùng `double`: sai số dấu phẩy động trong tiền là lỗi kinh điển.
- `channel` là union `["null","string"]` với `default: null`: field tuỳ chọn đúng cách trong Avro (thứ tự union: kiểu của default đứng đầu).
- `auto.register.schemas: false` + `use.latest.version: true`: producer dùng phiên bản mới nhất đã được đăng ký qua CI, không tự đăng ký lúc chạy.
- `specific.avro.reader: true`: consumer nhận class sinh sẵn (`OrderPlaced`) thay vì `GenericRecord`.
- Consumer vẫn bọc bằng `ErrorHandlingDeserializer`: record không có magic byte (ai đó ghi JSON vào topic Avro) thành lỗi có kiểm soát đi vào DLT (bài [Xử lý lỗi](kafka-error-handling)).

### 4.3 Kiểm tra tương thích trong CI

Mỗi pull request đổi file `.avsc` chạy bước kiểm tra với Registry:

```bash
SUBJECT=order-events-value
SCHEMA=$(jq -Rs '{schema: .}' < src/main/avro/OrderPlaced.avsc)

curl -sf -X POST -H "Content-Type: application/vnd.schemaregistry.v1+json" \
  --data "$SCHEMA" \
  "https://schema-registry.shopnow.internal/compatibility/subjects/$SUBJECT/versions?verbose=true" \
  | tee result.json | jq -e '.is_compatible == true'
```

Endpoint `/compatibility/subjects/{subject}/versions` (không chỉ định phiên bản) kiểm tra theo chế độ của subject, kể cả chế độ transitive; `verbose=true` trả lý do khi không tương thích. Sau khi merge, pipeline đăng ký schema (`POST /subjects/{subject}/versions`) **trước** khi deploy producer. Plugin Maven của Schema Registry (`kafka-schema-registry-maven-plugin`, goal `test-compatibility` và `register`) làm việc tương tự trong build.

Đặt chế độ cho subject một lần khi tạo topic:

```bash
curl -X PUT -H "Content-Type: application/vnd.schemaregistry.v1+json" \
  --data '{"compatibility": "FULL_TRANSITIVE"}' \
  https://schema-registry.shopnow.internal/config/order-events-value
```

### 4.4 Thêm field và thay thế field theo nhiều bước

Yêu cầu: đổi `total` (chỉ tiền hàng) thành `grandTotal` (gồm phí vận chuyển), và ngừng dùng `total`.

1. **v4**: thêm `grandTotal` (union null/decimal, default null). Producer điền cả `total` và `grandTotal`. FULL tương thích.
2. Các đội consumer chuyển sang đọc `grandTotal` khi có giá trị, dự phòng `total` khi null (dữ liệu cũ). Theo dõi bằng danh sách consumer của topic.
3. Khi mọi consumer đã chuyển và dữ liệu cũ đã hết retention (hoặc consumer chấp nhận dự phòng): **v5** đổi `total` thành tuỳ chọn có default (nếu chưa), producer ngừng điền.
4. Có thể giữ `total` trong schema mãi mãi với default; chi phí rất nhỏ so với rủi ro xoá.

Điểm quyết định: không có bước nào làm consumer cũ hỏng; mỗi bước có thể dừng lại hoặc quay lui. Đổi tên trực tiếp (dù có `aliases`) chỉ giúp reader **mới** đọc dữ liệu cũ; reader **cũ** vẫn không thấy field tên mới.

### 4.5 Thay đổi phá vỡ: topic mới

Khi cần đổi cấu trúc lớn (đổi key từ `orderNumber` dạng số sang `orderId` dạng chuỗi, tách một sự kiện làm ba):

1. Tạo `order-events.v2` với schema mới, chế độ tương thích mới.
2. Producer ghi **cả hai** topic trong giai đoạn chuyển (qua outbox: một bản ghi outbox, relay phát hai sự kiện; hoặc một dịch vụ chuyển đổi đọc v1 và ghi v2).
3. Từng consumer chuyển sang v2, bắt đầu từ một mốc thời gian đã thống nhất (reset offset theo thời gian để không hở, không trùng; bài [Offset và commit](kafka-offset-commit)).
4. Khi không còn consumer nào trên v1 (kiểm tra bằng `kafka-consumer-groups.sh --list` và lag), ngừng ghi v1, giữ topic tới hết retention rồi xoá.

Cái giá: hai topic, gấp đôi dữ liệu trong giai đoạn chuyển, phối hợp nhiều đội. Đổi lại không ai phải deploy cùng lúc.

### 4.6 Enum an toàn khi thêm giá trị

Avro (1.9+) cho phép khai báo giá trị mặc định cho enum, dùng khi reader gặp ký hiệu không biết:

```json
{"name": "status", "type": {
  "type": "enum", "name": "OrderStatus",
  "symbols": ["PLACED", "PAID", "SHIPPED", "CANCELLED", "UNKNOWN"],
  "default": "UNKNOWN"}}
```

Phía Java với JSON (không Avro), cấu hình Jackson cho consumer:

```java
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

ObjectMapper mapper = new ObjectMapper()
    .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE, true);

enum OrderStatus { PLACED, PAID, SHIPPED, CANCELLED, @JsonEnumDefaultValue UNKNOWN }
```

Điểm quyết định: consumer gặp `UNKNOWN` phải có hành vi rõ ràng (bỏ qua và tăng metric, hoặc xử lý như trạng thái trung tính), không ném lỗi. Producer chỉ phát giá trị enum mới **sau** khi mọi consumer quan trọng đã có bản xử lý `UNKNOWN` (thứ tự kiểu BACKWARD).

### 4.7 Protobuf thay cho Avro

Đội mobile và đội Go thích Protobuf vì đã dùng cho gRPC. Định nghĩa tương đương:

```protobuf
syntax = "proto3";
package shopnow.events.order.v1;
option java_multiple_files = true;
option java_package = "com.shopnow.events.order.v1";

message OrderPlaced {
  string event_id = 1;
  string order_id = 2;
  string customer_id = 3;
  int64 version = 4;
  int64 occurred_at_ms = 5;
  string currency = 6;
  string total = 7;               // decimal dạng chuỗi để không mất chính xác
  repeated OrderItem items = 8;
  optional string channel = 9;
  reserved 10;                    // đã xoá coupon_code: không bao giờ dùng lại số 10
  reserved "coupon_code";
}
```

Quy tắc khác Avro: tương thích dựa trên **số field**, nên đổi tên an toàn về mặt dữ liệu (không an toàn về code); **không bao giờ** dùng lại số đã xoá (đánh `reserved`); proto3 không có field bắt buộc, giá trị thiếu là giá trị mặc định của kiểu (chuỗi rỗng, 0), nên dùng `optional` khi cần phân biệt "không có" và "bằng 0". Serializer Protobuf của Schema Registry dùng subject và chế độ tương thích như Avro.

### 4.8 JSON có kỷ luật khi chưa có Registry

Các service nội bộ một đội ở ShopNow vẫn dùng JSON. Kỷ luật tối thiểu:

- Consumer là **tolerant reader**: bỏ qua field lạ, enum có giá trị mặc định (mục 4.6), không đòi field không cần.
- Producer chỉ **thêm** field; muốn xoá hay đổi kiểu thì theo nhiều bước như mục 4.4.
- **Test hợp đồng**: producer công bố mẫu JSON của từng phiên bản sự kiện vào thư mục dùng chung; test của từng consumer đọc mọi mẫu (kể cả phiên bản cũ) và phải pass. Thay đổi phá mẫu cũ làm đỏ CI của consumer trước khi lên production.
- Không dùng header `__TypeId__` chứa tên class (bài [Spring Kafka cơ bản](spring-kafka-basics)).

### 4.9 Consumer chỉ quan tâm vài loại sự kiện

`order-events` chứa sáu loại sự kiện; `loyalty-service` chỉ cần `OrderPaid` và `OrderRefunded`. Deserialize mọi record rồi bỏ đi là lãng phí, và nguy hiểm hơn: một loại sự kiện mới mà `loyalty` không biết có thể làm deserializer lỗi. Lọc theo header **trước** khi deserialize value:

```java
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.apache.kafka.common.header.Header;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;

@Bean
ConcurrentKafkaListenerContainerFactory<String, byte[]> loyaltyFactory(ConsumerFactory<String, byte[]> cf) {
    var factory = new ConcurrentKafkaListenerContainerFactory<String, byte[]>();
    factory.setConsumerFactory(cf);                          // value giữ dạng byte[]
    Set<String> wanted = Set.of("OrderPaid", "OrderRefunded");
    factory.setRecordFilterStrategy(record -> {              // true = bỏ record
        Header h = record.headers().lastHeader(EventHeaders.EVENT_TYPE);
        return h == null || !wanted.contains(new String(h.value(), StandardCharsets.UTF_8));
    });
    factory.setAckDiscarded(true);                           // record bị lọc vẫn được tính là xong
    return factory;
}
```

Listener dùng `containerFactory = "loyaltyFactory"`, nhận `byte[]` và tự deserialize theo `eventType` (với Avro: `KafkaAvroDeserializer` gọi trực tiếp; với JSON: `ObjectMapper.readValue` vào class tương ứng).

Điểm quyết định:

- Lọc dựa trên header nên không phụ thuộc vào việc hiểu được value; loại sự kiện mới xuất hiện không làm `loyalty` lỗi.
- `setAckDiscarded(true)`: không có nó, với một số `AckMode`, offset của record bị lọc không được commit kịp và bị đọc lại sau khi khởi động.
- Record không có header `eventType` bị bỏ qua và nên được đếm bằng metric: đó là dấu hiệu một producer không tuân thủ phong bì.
- Lọc vẫn tốn băng thông: consumer vẫn tải mọi record của topic. Nếu một consumer chỉ cần 1% dữ liệu và topic rất lớn, cân nhắc một topic dẫn xuất (một ứng dụng nhỏ đọc `order-events` và ghi `order-payments` chỉ chứa loại cần).

Kiểm chứng: test gửi đủ sáu loại sự kiện cộng một loại "tương lai" không có class tương ứng; khẳng định listener chỉ được gọi cho hai loại mong muốn, không có lỗi, và committed offset của group bằng log-end offset.

## 5. Bẫy thường gặp và sự cố

### 5.1 Đổi tên field, consumer đọc null

- **Triệu chứng:** hoá đơn 0 đồng; `invoice-service` không có lỗi nào, chỉ có giá trị null được thay bằng 0.
- **Nguyên nhân gốc:** JSON không có schema; đổi `totalAmount` → `total`; consumer bỏ qua field lạ (tolerant reader) và field cũ không còn, nên đọc null.
- **Khắc phục ngay:** producer gửi lại cả hai field; xuất lại hoá đơn bị ảnh hưởng.
- **Phòng ngừa:** schema có kiểm tra tương thích, hoặc test hợp đồng; consumer coi field bắt buộc thiếu là lỗi (đi DLT) thay vì im lặng dùng mặc định.

### 5.2 Thêm giá trị enum, partition đứng

- **Triệu chứng:** `notification-service` lỗi deserialize hàng loạt ngay sau khi `order-service` deploy; lag tăng trên mọi partition.
- **Nguyên nhân gốc:** enum Java không có giá trị mặc định cho giá trị lạ; Jackson ném `InvalidFormatException`.
- **Khắc phục ngay:** deploy consumer với `READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE`; phát lại DLT.
- **Phòng ngừa:** enum luôn có `UNKNOWN`; thêm giá trị enum theo thứ tự consumer trước.

### 5.3 `auto.register.schemas` ở production với chế độ NONE

- **Triệu chứng:** sau một deploy, mọi consumer Avro của topic lỗi `AvroTypeException`; Registry có phiên bản schema mới đăng ký lúc deploy.
- **Nguyên nhân gốc:** subject để `NONE` từ thời thử nghiệm; producer tự đăng ký schema phá vỡ.
- **Khắc phục ngay:** quay lại bản producer cũ; xoá mềm phiên bản schema lỗi; phát lại phần dữ liệu ghi bằng schema lỗi sau khi chuyển đổi.
- **Phòng ngừa:** tắt auto register ở production; chế độ mặc định toàn cục `BACKWARD_TRANSITIVE` trở lên; đăng ký qua CI.

### 5.4 Event mỏng gây bão gọi ngược

- **Triệu chứng:** trong flash sale, API `GET /orders/{id}` của `order-service` nhận gấp 6 lần tải bình thường; độ trễ đặt hàng tăng.
- **Nguyên nhân gốc:** `OrderPlaced` chỉ có `orderId`; 6 consumer đều gọi lại lấy chi tiết.
- **Khắc phục ngay:** cache phía `order-service`; giới hạn tốc độ consumer.
- **Phòng ngừa:** event mang đủ trạng thái consumer cần; thêm field theo yêu cầu đã biết, không mang tất cả.

### 5.5 Đưa entity JPA vào event

- **Triệu chứng:** event 30 KB, chứa field nội bộ và một phần dữ liệu thẻ; thỉnh thoảng lỗi `LazyInitializationException` khi serialize; mọi thay đổi bảng `orders` là một thay đổi hợp đồng.
- **Nguyên nhân gốc:** `kafkaTemplate.send(topic, order)` với `order` là entity.
- **Khắc phục ngay:** tạo record sự kiện riêng; kiểm tra dữ liệu nhạy cảm đã lọt vào topic (và kho dữ liệu phía sau) để xử lý theo quy trình sự cố dữ liệu.
- **Phòng ngừa:** sự kiện là kiểu riêng trong module `events`, có review; quét tự động field nhạy cảm trong schema.

### 5.6 Đổi định dạng key

- **Triệu chứng:** sau khi đổi key từ `orderNumber` (số, serialize bằng `LongSerializer`) sang `orderId` (chuỗi), thứ tự sự kiện của đơn cũ bị đảo và topic compact giữ hai bản cho mỗi đơn.
- **Nguyên nhân gốc:** byte của key khác nên partition khác, và compaction coi là hai key.
- **Khắc phục ngay:** guard phiên bản ở consumer; gửi tombstone cho key cũ trong topic compact.
- **Phòng ngừa:** coi key là một phần hợp đồng; đổi key là thay đổi phá vỡ, đi qua topic mới (mục 4.5).

:::pitfall Dùng `double` cho tiền trong schema
`{"type": "double"}` cho giá tiền làm `0.1 + 0.2` thành `0.30000000000000004` ở phía consumer, và tổng doanh thu lệch vài đồng sau hàng triệu đơn. Dùng `decimal` logical type (Avro), chuỗi thập phân hoặc số nguyên đơn vị nhỏ nhất (Protobuf, JSON), và ghi rõ `currency`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Kiểu event | Phụ thuộc giữa service | Kích thước | Hợp đồng | Dùng khi |
|---|---|---|---|---|
| Notification (mỏng) | Cao (gọi lại) | Nhỏ | Hẹp, dễ đổi | Dữ liệu nhạy cảm, consumer cần trạng thái mới nhất |
| State transfer (dày) | Thấp | Lớn | Rộng | Mặc định cho integration event |
| Delta | Thấp | Nhỏ | Theo nghiệp vụ | Event sourcing, consumer giữ trạng thái |

| Chế độ | Ưu tiên | Ràng buộc |
|---|---|---|
| BACKWARD(_TRANSITIVE) | Consumer đọc lại toàn bộ lịch sử | Consumer nâng trước |
| FORWARD(_TRANSITIVE) | Producer thay đổi nhanh | Producer nâng trước |
| FULL(_TRANSITIVE) | Nhiều đội, không điều phối | Chỉ thêm/xoá field có mặc định |
| NONE | Thử nghiệm | Không dùng ở production |

Không cần Schema Registry khi: một đội sở hữu cả producer và consumer, topic sống ngắn, có test hợp đồng. Không dùng Avro khi: cần đọc dữ liệu bằng mắt thường xuyên và không có công cụ hỗ trợ; đa số client không phải JVM và đã chuẩn hoá Protobuf.

## 7. Vận hành production

- **Registry là phụ thuộc của mọi producer và consumer** lúc khởi động (và lúc gặp schema id mới): chạy nhiều instance, topic lưu trữ `_schemas` RF 3; client cache schema nên Registry chết tạm thời không làm dừng luồng đang chạy, nhưng service mới khởi động sẽ lỗi.
- **Quyền**: chỉ pipeline CI được đăng ký schema và đổi chế độ tương thích; ứng dụng chỉ có quyền đọc.
- **Chế độ mặc định toàn cục** ít nhất `BACKWARD_TRANSITIVE`; topic công khai `FULL_TRANSITIVE`.
- **Danh mục sự kiện**: trang tài liệu sinh từ Registry liệt kê topic, schema, đội sở hữu, consumer đã biết; mọi thay đổi phá vỡ thông báo qua danh mục.
- **Giám sát**: số lỗi `SerializationException` ở producer (schema bị từ chối), lỗi deserialize ở consumer theo topic, số record vào DLT với ngoại lệ liên quan schema.
- **Xoá schema**: xoá mềm phiên bản lỗi được; không xoá cứng schema đang có dữ liệu trong topic (consumer sẽ không đọc được dữ liệu đó).
- **Dữ liệu cá nhân**: schema đánh dấu field nhạy cảm (thuộc tính tuỳ chỉnh hoặc quy ước tên); quét định kỳ và chặn field nhạy cảm mới trong CI.

## 8. Góc phỏng vấn

:::interview "Thay đổi schema của event mà không làm hỏng consumer thế nào? Schema Registry và các chế độ tương thích."
Topic chứa dữ liệu của nhiều phiên bản schema và có nhiều phiên bản consumer cùng lúc, nên mọi thay đổi phải tương thích. Schema Registry lưu phiên bản theo subject, cấp schema id ghi vào mỗi record, và kiểm tra tương thích khi đăng ký: BACKWARD (schema mới đọc dữ liệu cũ, nâng consumer trước), FORWARD (schema cũ đọc dữ liệu mới, nâng producer trước), FULL (cả hai), bản TRANSITIVE kiểm tra với mọi phiên bản, cần thiết với Kafka vì dữ liệu cũ còn trong retention. Thay đổi an toàn gần như luôn là thêm field có mặc định; đổi tên, đổi kiểu làm theo nhiều bước (thêm field mới, chuyển consumer, ngừng field cũ) hoặc qua topic mới. Ở production tắt auto register, đăng ký và kiểm tra trong CI; enum có giá trị mặc định; consumer bọc `ErrorHandlingDeserializer`.
:::

:::interview "Nên đưa gì vào event: event notification hay event-carried state transfer? Thiết kế topic và event ra sao?"
Event mỏng chỉ có id giữ hợp đồng hẹp nhưng buộc consumer gọi lại producer, tạo tải dội ngược và phụ thuộc thời gian chạy, và consumer thấy trạng thái hiện tại thay vì lúc sự kiện xảy ra. Event dày mang đủ trạng thái consumer cần, độc lập hơn, nhưng hợp đồng rộng và dễ lộ dữ liệu. Thường chọn integration event dày vừa đủ, không phải entity JPA, không có dữ liệu nhạy cảm không cần thiết. Mỗi event có phong bì: `eventId` để chống trùng, `eventType`, `occurredAt`, `aggregateId` làm key, `version` để guard thứ tự, `traceparent` ở header. Tên ở thì quá khứ; một topic một aggregate chứa nhiều loại sự kiện để giữ thứ tự theo key; tiền dùng decimal.
:::

## Key takeaways

- Sự kiện là API công khai: thiết kế có chủ đích, không dump entity, không mang dữ liệu nhạy cảm thừa.
- Integration event nên mang đủ trạng thái consumer cần, kèm `eventId`, `version`, key là id aggregate.
- Schema Registry ghi schema id vào mỗi record và chặn thay đổi không tương thích; dùng chế độ TRANSITIVE cho Kafka.
- Thay đổi an toàn là thêm field có mặc định; đổi tên, đổi kiểu, đổi key đi theo nhiều bước hoặc qua topic mới.
- Tắt auto register ở production, kiểm tra tương thích trong CI; enum luôn có giá trị mặc định.
