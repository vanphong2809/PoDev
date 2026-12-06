---
id: art-kafka-testing
slug: kafka-testing
title: "Kiểm thử ứng dụng Kafka: MockProducer, EmbeddedKafka, Testcontainers, luồng lỗi"
summary: "Kiểm thử code dùng Kafka ở ba tầng: unit test với MockProducer và MockConsumer, test tích hợp với EmbeddedKafka hoặc Testcontainers, chờ kết quả bất đồng bộ bằng Awaitility, và test luồng lỗi tới dead letter topic."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 27
tags: [kafka, testing, testcontainers, embedded-kafka, mockproducer, spring-kafka]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-45, q-kafka-46]
relatedArticles: [spring-kafka-basics, kafka-error-handling]
---

Code dùng Kafka khó test hơn code gọi REST vì mọi thứ bất đồng bộ: gửi xong không có nghĩa là đã tới, listener chạy trên thread khác, và lỗi đi vào dead letter topic chứ không ném ra test. Nhiều đội chỉ test bằng tay trên môi trường staging, rồi phát hiện ở production rằng consumer không đọc được định dạng mới, tên dead letter topic khác với tưởng tượng, hay record không key làm sai thứ tự. Bài này chia việc test thành ba tầng, chọn công cụ cho từng tầng, và chỉ ra các lỗi mà mỗi tầng bắt được. Mọi ví dụ đã chạy trên Spring Boot 3.5.7, Spring Kafka 3.3.10 và Testcontainers 1.21.3.

## 1. Tổng quan: test ứng dụng Kafka gồm những gì

Mục này trả lời: cần test những gì trong một ứng dụng Kafka, mỗi công cụ test phù hợp với việc gì, và vì sao test tích hợp với broker thật là cần thiết.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có hàng chục service dùng Kafka, nhưng test của chúng không bắt được những lỗi sau, tất cả đều lọt lên production:

- **Gửi không key.** Code tạo `ProducerRecord` quên key; unit test chỉ kiểm tra "đã gọi `send()`".
- **Consumer không đọc được sự kiện.** Producer đổi package của class sự kiện; consumer dùng `JsonDeserializer` với header kiểu cũ và ném lỗi. Test mock deserializer nên không thấy.
- **Tên dead letter topic sai.** Đội tạo topic `inventory-events.DLT` bằng tay vì "mặc định là `.DLT`", nhưng sau khi nâng Spring Boot lên 3.4, Spring Kafka 3.3 gửi record lỗi vào `inventory-events-dlt`. Record lỗi rơi vào một topic không ai theo dõi (hoặc lỗi nếu tắt tự tạo topic).
- **Test chập chờn.** Test tích hợp gửi sự kiện rồi `Thread.sleep(2000)` trước khi kiểm tra; trên máy CI chậm, đôi khi 2 giây không đủ.
- **Test chậm.** Mỗi lớp test khởi động một broker mới; bộ test mất 15 phút.
- **Không ai test luồng lỗi.** Code cấu hình `DefaultErrorHandler` và DLT chưa bao giờ chạy trước khi có sự cố thật.

### 1.2 Test ứng dụng Kafka là gì

Một ứng dụng Kafka có ba lớp cần test, mỗi lớp một loại test:

| Tầng | Kiểm tra gì | Công cụ | Tốc độ |
|---|---|---|---|
| **Unit** | Code tạo record đúng (topic, key, header, value); code xử lý record đúng | `MockProducer`, `MockConsumer`, gọi thẳng hàm xử lý | Mili giây |
| **Tích hợp với broker** | Serializer, cấu hình producer/consumer, listener, error handler, DLT, topic | `@EmbeddedKafka` hoặc Testcontainers | Vài giây |
| **Hợp đồng giữa service** | Producer và consumer hiểu nhau (schema, ý nghĩa) | Schema registry trong CI, contract test (bài [Thiết kế sự kiện](kafka-event-design-schema)) | Vài giây |

Trong đó tầng tích hợp là tầng hay bị bỏ qua nhất, và cũng là tầng bắt được nhiều lỗi nhất: phần lớn sự cố Kafka nằm ở **cấu hình**, không phải ở logic.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc kiểm tra một hệ thống ống nước trước khi bàn giao nhà. Kiểm tra từng vòi (unit test) cho biết vòi đóng mở được. Nhưng chỉ khi **bơm nước thật** qua cả hệ thống (test tích hợp với broker thật), bạn mới biết các khớp nối có vặn đúng ren không, nước có chảy về đúng bồn không, và van xả tràn có thật sự dẫn nước ra ngoài không (luồng lỗi). Kiểm tra van xả tràn bằng cách nhìn bản vẽ không thay được việc đổ nước vào cho tràn.

Phép so sánh đúng ở chỗ: lỗi thường nằm ở khớp nối, không ở vòi. Nó thiếu một điểm: nước trong ống chảy tức thì, còn Kafka bất đồng bộ, nên test phải **chờ** kết quả một cách có kiểm soát.

**Vị trí trong hệ thống.**

```text
 Unit test (ms)                     Test tích hợp (giây)                       Test hợp đồng
 ┌──────────────────────┐          ┌──────────────────────────────────────┐    ┌───────────────────┐
 │ OrderEventPublisher   │          │ Spring context thật                   │    │ Schema registry    │
 │   + MockProducer      │          │  KafkaTemplate ──▶ broker thật ──▶     │    │ kiểm tra tương     │
 │ Kiểm tra: topic, key,  │          │  @KafkaListener ──▶ DefaultErrorHandler│    │ thích; Pact cho     │
 │ header, xử lý lỗi gửi │          │  ──▶ DLT                               │    │ message            │
 │ InvoiceProcessor      │          │ Broker: @EmbeddedKafka (trong JVM)     │    └───────────────────┘
 │   + MockConsumer      │          │      hoặc Testcontainers apache/kafka  │
 └──────────────────────┘          │ Chờ kết quả: Awaitility, không sleep  │
                                   └──────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

- **Bắt lỗi tạo record**: thiếu key, sai topic, thiếu header.
- **Bắt lỗi cấu hình**: serializer, deserializer, trusted packages, tên topic, error handler.
- **Kiểm chứng luồng lỗi**: record lỗi có vào DLT không, header gì, có chặn partition không.
- **Kiểm chứng thứ tự và idempotency**: gửi trùng, gửi đảo thứ tự, consumer có xử lý đúng không.
- **Phát hiện thay đổi hành vi khi nâng phiên bản** (như hậu tố DLT đổi từ `.DLT` sang `-dlt`).

### 1.4 EmbeddedKafka hay Testcontainers

| Tiêu chí | `@EmbeddedKafka` (spring-kafka-test) | Testcontainers (`apache/kafka`) |
|---|---|---|
| Broker chạy ở đâu | Trong JVM của test | Container Docker |
| Cần Docker | Không | Có |
| Phiên bản broker | Theo thư viện Kafka mà spring-kafka-test kéo theo (3.9.1 với Spring Kafka 3.3.10) | Chọn đúng phiên bản production (ví dụ 4.1.1) |
| Khởi động (đo được) | Khoảng 2–3 giây cho cả lớp test | Container khoảng 2,5 giây, cả lớp test khoảng 6–7 giây |
| Xung đột phụ thuộc | Có thể (broker kéo Scala, Jackson, ZooKeeper cũ vào classpath test) | Không |
| Giống production | Gần | Giống nhất (cùng image, cùng phiên bản) |

**Khi nào dùng cái nào:** Testcontainers là mặc định tốt khi CI có Docker, vì broker giống production. `@EmbeddedKafka` hợp khi CI không có Docker hoặc cần test rất nhanh trên máy dev. **Khi nào không cần test tích hợp:** thư viện chỉ tạo record mà không cấu hình Kafka; khi đó unit test với `MockProducer` là đủ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Kafka cơ bản](spring-kafka-basics), [Bên trong KafkaProducer](kafka-producer-client).

- **Mục 2**: thuật ngữ và mô hình tư duy "test cấu hình, không chỉ test logic".
- **Mục 3**: `MockProducer` và kết quả gửi, `MockConsumer`, broker trong test, chờ kết quả bất đồng bộ, cô lập giữa các test, test luồng lỗi.
- **Mục 4**: unit test publisher, unit test consumer, test tích hợp với `@EmbeddedKafka`, với Testcontainers và `@ServiceConnection`, test DLT, test thứ tự và idempotency, tăng tốc bộ test.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ở đâu |
|---|---|---|
| **MockProducer** | `Producer` giả trong bộ nhớ, ghi lại mọi record, cho phép quyết định thành công/lỗi | `kafka-clients` |
| **MockConsumer** | `Consumer` giả: test tự thêm record, đặt offset | `kafka-clients` |
| **@EmbeddedKafka** | Annotation khởi động broker Kafka trong JVM cho test | `spring-kafka-test` |
| **KafkaContainer** | Container Testcontainers chạy image `apache/kafka` | `org.testcontainers:kafka` |
| **@ServiceConnection** | Spring Boot tự lấy địa chỉ broker từ container, không cần đặt property | `spring-boot-testcontainers` |
| **Awaitility** | Thư viện chờ điều kiện đúng trong một khoảng thời gian, thử lại định kỳ | `org.awaitility` |
| **DLT** | Dead letter topic, nơi error handler gửi record lỗi | Spring Kafka |
| **Context caching** | Spring dùng lại application context giữa các lớp test có cùng cấu hình | Spring TestContext |

**Mô hình tư duy: phần lớn lỗi Kafka nằm ở cấu hình và ở khoảng giữa hai service.**

```text
 Lỗi thường gặp                      Unit test với mock bắt được?   Test với broker thật bắt được?
 Thiếu key, sai topic, thiếu header   Có                              Có
 Logic xử lý sai                      Có                              Có
 Serializer / deserializer sai        Không (mock bỏ qua byte)        Có
 Trusted packages, header kiểu        Không                           Có
 Tên DLT, error handler, backoff      Không                           Có
 Topic chưa tạo, cấu hình topic sai   Không                           Có
 Hành vi đổi khi nâng phiên bản       Không                           Có (nếu dùng đúng phiên bản)
 Producer và consumer hiểu khác nhau  Không                           Chỉ khi test cả hai cùng nhau → cần contract test
```

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: `MockProducer`, `MockConsumer`, broker trong test, chờ kết quả bất đồng bộ, cô lập giữa các test, và test luồng lỗi.

### 3.1 MockProducer: ghi lại và tự quyết định kết quả

`MockProducer` cài đặt interface `Producer` nhưng không có mạng. Hai chế độ:

- **`autoComplete = true`**: mọi `send()` thành công ngay; `history()` trả danh sách record đã gửi.
- **`autoComplete = false`**: future của `send()` **chưa hoàn tất** cho tới khi test gọi `completeNext()` (thành công) hoặc `errorNext(exception)` (lỗi). Cách này cho test kiểm chứng code xử lý lỗi gửi.

Đã chạy thử: với `autoComplete=false`, ngay sau `publish()`, future trả về **chưa xong** (`isNotDone()`), đúng với hành vi thật của producer (bài [Bên trong KafkaProducer](kafka-producer-client)); sau `errorNext(new RecordTooLargeException(...))`, future lỗi với cause `RecordTooLargeException`.

`MockProducer` cần serializer thật nếu muốn kiểm tra byte (truyền vào constructor); với serializer `null`, nó không serialize.

Muốn unit test được với `MockProducer`, code phải nhận `Producer<K, V>` qua constructor (dependency injection) thay vì tự tạo `new KafkaProducer<>()` bên trong.

**Hệ quả thực tế:** unit test kiểm tra topic, key, header và cách code xử lý kết quả gửi, kể cả lỗi; không kiểm tra cấu hình.

### 3.2 MockConsumer: đặt record vào và poll ra

`MockConsumer` cho test điều khiển hoàn toàn: gán partition (`assign`), đặt offset đầu (`updateBeginningOffsets`), thêm record (`addRecord`), lên lịch việc chạy trong `poll` (`schedulePollTask`), giả lập lỗi (`setPollException`). Đã chạy thử: thêm hai record vào partition 0, `poll()` trả 2 record, `commitSync` offset 2 rồi `committed()` trả 2.

`MockConsumer` hợp để test **vòng poll tự viết** (bài [Vòng poll](kafka-consumer-poll-loop)): dừng bằng `wakeup()`, commit đúng offset + 1, xử lý rebalance. Với `@KafkaListener` của Spring, cách đơn giản hơn là gọi thẳng phương thức listener với một `ConsumerRecord` tự tạo trong unit test, và để test tích hợp lo phần container.

**Hệ quả thực tế:** dùng `MockConsumer` cho logic vòng poll tự viết; với listener Spring, tách logic xử lý ra để unit test trực tiếp.

### 3.3 Broker trong test: trong JVM hay trong container

**`@EmbeddedKafka`** khởi động broker Kafka (ở đây chạy chế độ KRaft với `kraft = true`) trong cùng JVM với test, ghi dữ liệu vào thư mục tạm, và đặt địa chỉ vào property `spring.embedded.kafka.brokers`. Đã chạy thử: lớp test một phương thức (khởi động broker, Spring context, gửi và nhận) mất **2,8 giây**; sự kiện tới listener sau **482 ms** kể từ lúc gửi (gồm thời gian listener gia nhập group). Khi tắt, broker có thể in vài lỗi ghi checkpoint vì thư mục tạm đã bị xoá: không ảnh hưởng kết quả.

**Testcontainers** chạy image thật. Đã chạy thử với `apache/kafka:4.1.1`: container khởi động trong **2,5 giây**, cả lớp test (container, Spring context, gửi, nhận, đọc DLT) **6,6 giây**.

Khác biệt quan trọng nhất là **phiên bản**: `spring-kafka-test` 3.3.10 kéo broker Kafka 3.9.1, trong khi production chạy 4.1.1. Hành vi mặc định của broker có thể khác giữa các phiên bản (ví dụ giao thức consumer mới KIP-848 chỉ có trên broker 4.x). Testcontainers cho test chạy đúng phiên bản production.

**Hệ quả thực tế:** chọn Testcontainers với đúng image production khi CI có Docker; dùng `@EmbeddedKafka` khi không có Docker, biết rằng phiên bản broker có thể khác.

### 3.4 Chờ kết quả bất đồng bộ

Sau `template.send()`, record đi qua bộ đệm producer, broker, rồi listener container poll và gọi listener trên thread khác. Test không thể kiểm tra ngay. Ba cách chờ:

| Cách | Vấn đề |
|---|---|
| `Thread.sleep(2000)` | Chậm khi kết quả tới sớm, chập chờn khi máy chậm |
| `CountDownLatch` trong listener test | Đúng, nhưng phải sửa code listener hoặc bọc nó |
| **Awaitility** `await().atMost(...).untilAsserted(...)` | Kiểm tra lặp lại (mặc định mỗi 100 ms) tới khi đúng hoặc hết giờ |

Awaitility trả về ngay khi điều kiện đúng (482 ms trong thử nghiệm ở mục 3.3 thay vì 2 giây cố định), và chỉ thất bại khi thật sự quá thời hạn, với thông điệp chỉ rõ điều kiện nào không đạt.

Kiểm tra "không có gì xảy ra" (ví dụ record lỗi **không** được xử lý) khó hơn: phải chờ một điều kiện khác đã xảy ra trước (record lỗi đã vào DLT), rồi mới khẳng định điều kiện phủ định. Nếu không, khẳng định phủ định đúng ngay lập tức chỉ vì listener chưa kịp chạy.

**Hệ quả thực tế:** không dùng `sleep`; dùng Awaitility với `atMost` rộng rãi (10–30 giây) vì nó chỉ tốn thời gian khi thất bại.

### 3.5 Cô lập giữa các test

Kafka lưu dữ liệu, nên test sau có thể đọc dữ liệu test trước để lại:

1. **Consumer group và offset**: test dùng `auto.offset.reset=earliest` sẽ đọc lại record của test trước trên cùng topic.
2. **Listener dùng chung**: một bean listener ghi vào danh sách chung giữa các test.
3. **Topic dùng chung**: hai test gửi vào cùng topic, kết quả lẫn nhau.

Các cách cô lập:

- Dùng **key duy nhất** cho mỗi test (ví dụ id đơn ngẫu nhiên) và khẳng định theo key, không theo "danh sách rỗng trước, có một phần tử sau".
- Dùng **topic riêng** cho mỗi lớp test khi cần cô lập hoàn toàn.
- Test consumer đọc kết quả (ví dụ đọc DLT) dùng **group id riêng** của test.

Đổi lại, **dùng chung một broker** cho cả bộ test (container `static` dùng chung, hoặc Spring context được cache) giúp bộ test nhanh: khởi động broker là phần tốn thời gian nhất.

**Hệ quả thực tế:** chia sẻ broker, cô lập bằng dữ liệu (key, topic, group riêng).

### 3.6 Test luồng lỗi

Luồng lỗi chỉ chạy khi có sự cố, nên nếu không test, nó chạy lần đầu trên production. Một test luồng lỗi đầy đủ:

1. Gửi một record chắc chắn làm listener ném lỗi vĩnh viễn.
2. Chờ record xuất hiện ở **DLT** (đọc bằng một consumer của test).
3. Kiểm tra **header**: lớp ngoại lệ, topic và offset gốc.
4. Kiểm tra listener **không** xử lý record đó (sau khi đã thấy nó ở DLT).
5. Kiểm tra record **sau** nó vẫn được xử lý (partition không bị chặn).

Sơ đồ dưới đây theo test luồng lỗi của `shipping` với Testcontainers, kèm phát hiện thực tế về tên DLT.

```flow
title: Test luồng lỗi: record hỏng phải tới DLT, record tốt vẫn được xử lý
actors: Test, KafkaTemplate, ShippingListener + DefaultErrorHandler, Broker Kafka 4.1.1
Test -> KafkaTemplate: gửi 5002 {status: PAID} và 5003 {address: BAD_ADDRESS}
KafkaTemplate -> Broker Kafka 4.1.1: hai record vào orders.order-events.v1
Broker Kafka 4.1.1 -> ShippingListener + DefaultErrorHandler: 5002: xử lý xong
Broker Kafka 4.1.1 -> ShippingListener + DefaultErrorHandler: 5003: IllegalArgumentException | Lỗi vĩnh viễn: addNotRetryableExceptions, không thử lại.
ShippingListener + DefaultErrorHandler -> Broker Kafka 4.1.1: DeadLetterPublishingRecoverer gửi vào orders.order-events.v1-dlt | Spring Kafka 3.3: hậu tố mặc định là -dlt, không còn .DLT.
Test -> Broker Kafka 4.1.1: consumer của test (group riêng) đọc orders.order-events.v1-dlt
Broker Kafka 4.1.1 --> Test: key 5003, header exception-fqcn = ListenerExecutionFailedException, cause = IllegalArgumentException
Test -> Test: khẳng định 5002 đã xử lý, 5003 không được xử lý
note: Lần chạy đầu test thất bại vì DLT được tạo với tên .DLT; log báo destination orders.order-events.v1-dlt không tồn tại
```

Đó chính là sự cố "tên DLT sai" của ShopNow: một test luồng lỗi chạy với đúng phiên bản Spring Kafka sẽ phát hiện ngay. Đã kiểm tra trong file class của từng phiên bản: Spring Kafka 2.8 tới 3.2 dùng hậu tố `.DLT`, từ 3.3 (đi kèm Spring Boot 3.4 trở lên) dùng `-dlt`.

Một phát hiện thứ hai từ cùng test: header `kafka_dlt-exception-fqcn` chứa **`ListenerExecutionFailedException`** (lớp bọc của Spring), còn ngoại lệ gốc (`IllegalArgumentException`) nằm ở header `kafka_dlt-exception-cause-fqcn`. Công cụ phân loại DLT đọc nhầm header sẽ gom mọi lỗi vào một nhóm.

**Hệ quả thực tế:** mỗi listener có ít nhất một test luồng lỗi chạy với broker thật và đúng phiên bản thư viện.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Toàn bộ code đã chạy với Spring Boot 3.5.7 (Spring Kafka 3.3.10, `kafka-clients` 3.9.1), Testcontainers 1.21.3 và Awaitility 4.2.2.

### 4.1 Phụ thuộc cho test

```xml
<dependency>
  <groupId>org.springframework.kafka</groupId>
  <artifactId>spring-kafka-test</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-testcontainers</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.testcontainers</groupId>
  <artifactId>kafka</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.testcontainers</groupId>
  <artifactId>junit-jupiter</artifactId>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.awaitility</groupId>
  <artifactId>awaitility</artifactId>
  <scope>test</scope>
</dependency>
```

Spring Boot quản lý phiên bản của cả năm thư viện. Nếu chỉ dùng Testcontainers, có thể bỏ `spring-kafka-test` để tránh kéo broker Kafka và Scala vào classpath test (trừ khi cần các tiện ích khác của nó).

### 4.2 Unit test cho publisher với MockProducer

Bối cảnh: sửa sự cố "gửi không key". Publisher nhận `Producer` qua constructor:

```java
public class OrderEventPublisher {
    private final Producer<String, String> producer;
    public OrderEventPublisher(Producer<String, String> producer) { this.producer = producer; }

    public CompletableFuture<RecordMetadata> publish(long orderId, String eventType, String json) {
        var rec = new ProducerRecord<>("orders.order-events.v1", String.valueOf(orderId), json);
        rec.headers().add("eventType", eventType.getBytes(StandardCharsets.UTF_8));
        var f = new CompletableFuture<RecordMetadata>();
        producer.send(rec, (m, e) -> { if (e == null) f.complete(m); else f.completeExceptionally(e); });
        return f;
    }
}
```

Hai test, một cho trường hợp thành công, một cho lỗi gửi:

```java
class OrderEventPublisherTest {

    @Test
    void sendsWithOrderIdAsKeyAndEventTypeHeader() throws Exception {
        var mock = new MockProducer<>(true, null, new StringSerializer(), new StringSerializer());
        new OrderEventPublisher(mock).publish(5001, "OrderPaid", "{\"status\":\"PAID\"}").get();

        assertThat(mock.history()).singleElement().satisfies(r -> {
            assertThat(r.topic()).isEqualTo("orders.order-events.v1");
            assertThat(r.key()).isEqualTo("5001");                         // bắt lỗi quên key
            assertThat(new String(r.headers().lastHeader("eventType").value())).isEqualTo("OrderPaid");
        });
    }

    @Test
    void reportsSendFailure() {
        var mock = new MockProducer<>(false, null, new StringSerializer(), new StringSerializer());
        var f = new OrderEventPublisher(mock).publish(5001, "OrderPaid", "{}");
        assertThat(f).isNotDone();                                         // send() trả về trước khi có kết quả
        mock.errorNext(new RecordTooLargeException("quá lớn"));
        assertThatThrownBy(f::get).isInstanceOf(ExecutionException.class)
                                  .hasCauseInstanceOf(RecordTooLargeException.class);
    }
}
```

Hai test chạy tổng cộng **6 ms**. Tham số thứ hai của constructor (`partitioner`) để `null` dùng partitioner mặc định khi cần.

### 4.3 Unit test cho logic consumer

Bối cảnh: tách logic xử lý ra khỏi listener để test không cần broker.

Với listener Spring, cách đơn giản nhất là gọi thẳng:

```java
@Test
void invalidAddressIsRejectedAsPermanentError() {
    var listener = new ShippingListener();
    var rec = new ConsumerRecord<>("orders.order-events.v1", 0, 42L, "5003", "{\"address\":\"BAD_ADDRESS\"}");
    assertThatThrownBy(() -> listener.on(rec)).isInstanceOf(IllegalArgumentException.class);
    assertThat(listener.handled).isEmpty();
}
```

Với vòng poll tự viết, `MockConsumer`:

```java
@Test
void pollReturnsAddedRecordsAndCommitsNextOffset() {
    var c = new MockConsumer<String, String>(OffsetResetStrategy.EARLIEST);
    var tp = new TopicPartition("invoice-requests", 0);
    c.assign(List.of(tp));
    c.updateBeginningOffsets(Map.of(tp, 0L));
    c.addRecord(new ConsumerRecord<>("invoice-requests", 0, 0L, "5001", "export"));
    c.addRecord(new ConsumerRecord<>("invoice-requests", 0, 1L, "5002", "export"));

    var records = c.poll(Duration.ofMillis(10));
    assertThat(records.count()).isEqualTo(2);

    c.commitSync(Map.of(tp, new OffsetAndMetadata(2)));                // offset kế tiếp cần đọc
    assertThat(c.committed(Set.of(tp)).get(tp).offset()).isEqualTo(2);
}
```

Thay đoạn `poll` và `commitSync` trong test bằng một lần chạy vòng poll thật của bạn (với `schedulePollTask` để gọi `wakeup()` sau khi xử lý xong) là cách kiểm tra code dừng sạch và commit đúng.

### 4.4 Test tích hợp với @EmbeddedKafka

Bối cảnh: test serializer, listener và cấu hình mà không cần Docker.

```java
@SpringBootTest(properties = "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}")
@EmbeddedKafka(partitions = 3, kraft = true)
class EmbeddedKafkaIT {
    @Autowired KafkaTemplate<String, String> template;
    @Autowired ShippingListener listener;

    @Test
    void listenerReceivesEvent() {
        template.send("orders.order-events.v1", "5001", "{\"status\":\"PAID\"}");
        await().atMost(Duration.ofSeconds(15))
               .untilAsserted(() -> assertThat(listener.handled).contains("5001:{\"status\":\"PAID\"}"));
    }
}
```

Các điểm then chốt:

- Property `spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}` trỏ Spring Boot tới broker nhúng.
- Topic được tạo bởi các bean `NewTopic` của ứng dụng (qua `KafkaAdmin`), giống production; cũng có thể khai báo bằng thuộc tính `topics` của `@EmbeddedKafka`.
- `spring.kafka.consumer.auto-offset-reset=earliest` trong cấu hình test để listener không bỏ sót record gửi trước khi nó gia nhập group xong.

Kết quả đo: sự kiện tới listener sau 482 ms; cả lớp test 2,8 giây.

### 4.5 Test tích hợp với Testcontainers

Bối cảnh: chạy với đúng broker production.

```java
@SpringBootTest
@Testcontainers
class TestcontainersKafkaIT {

    @Container
    @ServiceConnection                                          // Spring Boot tự đặt bootstrap-servers
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");

    @Autowired KafkaTemplate<String, String> template;
    @Autowired ShippingListener listener;

    @Test
    void listenerReceivesEvent() {
        template.send("orders.order-events.v1", "5002", "{\"status\":\"PAID\"}");
        await().atMost(Duration.ofSeconds(20))
               .untilAsserted(() -> assertThat(listener.handled).contains("5002:{\"status\":\"PAID\"}"));
    }
}
```

`org.testcontainers.kafka.KafkaContainer` (gói mới, khác `org.testcontainers.containers.KafkaContainer` cũ dùng image Confluent) chạy image `apache/kafka` ở chế độ KRaft. `@ServiceConnection` thay cho `@DynamicPropertySource` thủ công.

Container `static` được khởi động một lần cho cả lớp test. Để dùng chung giữa nhiều lớp, đặt nó trong một lớp cấu hình test chung (`@TestConfiguration` với bean `@ServiceConnection KafkaContainer`, rồi `@Import` ở mỗi lớp test): Spring cache context và container sống suốt bộ test.

### 4.6 Test dead letter topic

Bối cảnh: sửa sự cố "tên DLT sai" và "không ai test luồng lỗi". Cấu hình lỗi của ứng dụng:

```java
@Bean
NewTopic orderEventsDlt() {
    return TopicBuilder.name("orders.order-events.v1-dlt").partitions(3).replicas(1).build();   // cùng số partition
}

@Bean
DefaultErrorHandler errorHandler(KafkaTemplate<Object, Object> template) {
    var handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template), new FixedBackOff(100L, 2));
    handler.addNotRetryableExceptions(IllegalArgumentException.class);      // dữ liệu sai: DLT ngay
    return handler;
}
```

Test đọc DLT bằng consumer riêng của test:

```java
@Test
void badEventGoesToDltAndDoesNotBlockGoodEvents() {
    template.send("orders.order-events.v1", "5003", "{\"address\":\"BAD_ADDRESS\"}");
    template.send("orders.order-events.v1", "5002", "{\"status\":\"PAID\"}");

    var props = new Properties();
    props.put("bootstrap.servers", kafka.getBootstrapServers());
    props.put("group.id", "test-dlt-reader");                               // group riêng của test
    props.put("auto.offset.reset", "earliest");
    props.put("key.deserializer", StringDeserializer.class.getName());
    props.put("value.deserializer", StringDeserializer.class.getName());

    try (var c = new KafkaConsumer<String, String>(props)) {
        c.subscribe(List.of("orders.order-events.v1-dlt"));
        List<ConsumerRecord<String, String>> got = new ArrayList<>();
        await().atMost(Duration.ofSeconds(20))
               .until(() -> { c.poll(Duration.ofMillis(500)).forEach(got::add); return !got.isEmpty(); });

        var r = got.get(0);
        assertThat(r.key()).isEqualTo("5003");
        assertThat(header(r, "kafka_dlt-exception-cause-fqcn")).isEqualTo(IllegalArgumentException.class.getName());
        assertThat(header(r, "kafka_dlt-original-topic")).isEqualTo("orders.order-events.v1");
    }
    await().atMost(Duration.ofSeconds(20))
           .untilAsserted(() -> assertThat(listener.handled).contains("5002:{\"status\":\"PAID\"}"));
    assertThat(listener.handled).noneMatch(s -> s.startsWith("5003"));      // sau khi đã thấy ở DLT
}

static String header(ConsumerRecord<String, String> r, String name) {
    var h = r.headers().lastHeader(name);
    return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
}
```

Kết quả chạy thực tế: record trên DLT có `key=5003`, cùng partition với record gốc (partition 2), `kafka_dlt-exception-fqcn=org.springframework.kafka.listener.ListenerExecutionFailedException`, `kafka_dlt-exception-cause-fqcn=java.lang.IllegalArgumentException`, offset gốc 0.

Lần chạy đầu tiên của test này (khi topic còn tên `.DLT`) thất bại sau 20 giây, với log của Spring: "Destination resolver returned non-existent partition orders.order-events.v1-dlt-2". Đó chính là giá trị của test luồng lỗi: lỗi cấu hình hiện ra trong CI thay vì trong sự cố.

### 4.7 Test thứ tự và idempotency

Bối cảnh: consumer phải chịu được sự kiện trùng (Kafka là at-least-once) và xử lý theo thứ tự trong một đơn.

```java
@Test
void duplicateEventIsAppliedOnce() {
    String orderId = "t-" + UUID.randomUUID();                              // key duy nhất cho test này
    String event = "{\"eventId\":\"e-1\",\"points\":100}";
    template.send("orders.order-events.v1", orderId, event);
    template.send("orders.order-events.v1", orderId, event);               // gửi trùng có chủ đích

    await().atMost(Duration.ofSeconds(20))
           .untilAsserted(() -> assertThat(loyaltyRepo.processedCount(orderId)).isEqualTo(2));   // cả hai đã tới
    assertThat(loyaltyRepo.pointsOf(orderId)).isEqualTo(100);              // nhưng chỉ cộng một lần
}
```

Hai điểm: key duy nhất cho mỗi test để không lẫn với dữ liệu của test khác (mục 3.5), và chờ điều kiện "cả hai record đã được xử lý" (đếm số lần listener chạy) trước khi khẳng định "chỉ cộng một lần". Nếu khẳng định ngay, test có thể đúng chỉ vì record thứ hai chưa tới.

Test thứ tự gửi `OrderPlaced`, `OrderPaid`, `OrderShipped` cùng key và khẳng định trạng thái cuối là `SHIPPED`; nó bắt được lỗi quên key (sự kiện rải nhiều partition) với xác suất cao khi topic có nhiều partition.

### 4.8 Giữ bộ test nhanh

Bối cảnh: sửa sự cố "bộ test 15 phút".

1. **Một broker cho cả bộ test**: container dùng chung qua lớp cấu hình chung; với `@EmbeddedKafka`, giữ cấu hình test giống nhau để Spring cache context (mỗi tổ hợp annotation khác nhau tạo context và broker mới).
2. **Phần lớn test là unit test** với mock (mili giây); test tích hợp tập trung vào cấu hình và luồng lỗi.
3. **Awaitility thay cho sleep**: test thành công kết thúc ngay khi điều kiện đúng.
4. **Giảm độ trễ của consumer trong test**: `spring.kafka.consumer.properties.fetch.max.wait.ms=100` và `group.initial.rebalance.delay.ms=0` ở broker test, để listener gia nhập group nhanh.
5. **Testcontainers reuse** (`testcontainers.reuse.enable=true` trong `~/.testcontainers.properties` và `.withReuse(true)`) cho máy dev: container sống qua các lần chạy test. Không bật trên CI.

Với bộ test của ví dụ này, toàn bộ (unit + EmbeddedKafka + Testcontainers) chạy trong khoảng 8 giây.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm cho test "xanh" mà không bảo vệ được gì, hoặc làm test chập chờn.

### 5.1 Chỉ test với mock

- **Triệu chứng:** test luôn xanh; lỗi deserialize, trusted packages, tên topic chỉ thấy trên staging hoặc production.
- **Nguyên nhân:** mock bỏ qua serializer, cấu hình và broker (mục 2).
- **Cách phát hiện:** không có test nào khởi động broker; rà danh sách sự cố gần đây xem lỗi nằm ở cấu hình hay logic.
- **Cách sửa:** ít nhất một test tích hợp cho mỗi producer và consumer, chạy với broker thật.

### 5.2 Thread.sleep trong test

- **Triệu chứng:** test chập chờn trên CI; bộ test chậm vì sleep cộng dồn.
- **Nguyên nhân:** thời gian từ gửi tới xử lý thay đổi theo máy và tải (mục 3.4).
- **Cách phát hiện:** tìm `Thread.sleep` trong thư mục test.
- **Cách sửa:** Awaitility với `atMost` rộng.

### 5.3 Khẳng định phủ định quá sớm

- **Triệu chứng:** test "record lỗi không được xử lý" hoặc "chỉ cộng điểm một lần" luôn xanh, kể cả khi code sai.
- **Nguyên nhân:** khẳng định chạy trước khi listener kịp xử lý record (mục 3.4).
- **Cách phát hiện:** cố ý làm hỏng code; nếu test vẫn xanh, test vô dụng.
- **Cách sửa:** chờ một điều kiện dương tính đã xảy ra (record tới DLT, cả hai record đã được đếm) trước khi khẳng định điều kiện phủ định.

### 5.4 Test lẫn dữ liệu của nhau

- **Triệu chứng:** test chạy riêng thì xanh, chạy cả bộ thì đỏ (hoặc ngược lại); kết quả phụ thuộc thứ tự chạy.
- **Nguyên nhân:** chung topic, chung group, chung danh sách trong bean listener; `earliest` đọc lại dữ liệu cũ (mục 3.5).
- **Cách phát hiện:** chạy test theo thứ tự ngẫu nhiên.
- **Cách sửa:** key duy nhất mỗi test, khẳng định theo key; group riêng cho consumer của test.

### 5.5 Phiên bản broker hoặc thư viện trong test khác production

- **Triệu chứng:** test xanh nhưng production hành xử khác: tên DLT khác, giao thức consumer khác, cấu hình mặc định khác.
- **Nguyên nhân:** broker nhúng theo phiên bản thư viện test; test dùng phiên bản Spring Kafka khác production (mục 3.3, 3.6).
- **Cách phát hiện:** so phiên bản trong test với production; đọc release note khi nâng cấp.
- **Cách sửa:** Testcontainers với image production; test luồng lỗi chạy lại sau mỗi lần nâng Spring Boot.

:::pitfall Đọc nhầm header ngoại lệ trong DLT
Header `kafka_dlt-exception-fqcn` thường chứa `ListenerExecutionFailedException`, lớp bọc của Spring, chứ không phải lỗi thật của bạn; lỗi gốc nằm ở `kafka_dlt-exception-cause-fqcn`. Công cụ phân loại hoặc cảnh báo dựa trên header đầu sẽ gom mọi lỗi làm một. Viết test khẳng định đúng header bạn định dùng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi test ứng dụng Kafka.

**Công cụ theo việc cần kiểm tra:**

| Cần kiểm tra | Công cụ |
|---|---|
| Topic, key, header của record | `MockProducer` |
| Xử lý lỗi gửi | `MockProducer` với `autoComplete=false` + `errorNext` |
| Logic xử lý một record | Gọi thẳng hàm xử lý |
| Vòng poll tự viết, commit, dừng | `MockConsumer` |
| Serializer, listener, cấu hình Spring | `@EmbeddedKafka` hoặc Testcontainers |
| DLT, error handler, thứ tự, idempotency | Testcontainers (đúng phiên bản) |
| Producer và consumer hiểu nhau | Schema registry trong CI, contract test |

**EmbeddedKafka và Testcontainers:**

| | `@EmbeddedKafka` | Testcontainers |
|---|---|---|
| Cần Docker | Không | Có |
| Đúng phiên bản production | Không chắc | Có |
| Tốc độ (đo được) | Khoảng 2,8 giây mỗi lớp | Khoảng 6,6 giây mỗi lớp, nhanh hơn khi dùng chung container |
| Rủi ro classpath | Có (kéo broker vào test) | Không |

**Cây quyết định nhanh:**

```text
Viết test cho code dùng Kafka?
├─ Code tạo record / xử lý một record        → unit test (MockProducer / gọi thẳng hàm)
├─ Vòng poll tự viết                          → MockConsumer, kiểm tra commit và dừng
├─ Cấu hình Spring, serializer, listener      → test tích hợp với broker thật
│    ├─ CI có Docker                          → Testcontainers apache/kafka:<phiên bản production>
│    └─ Không có Docker                       → @EmbeddedKafka (biết phiên bản broker có thể khác)
├─ Luồng lỗi                                  → gửi record hỏng, chờ ở DLT, kiểm tra header, record sau vẫn chạy
└─ Mọi chờ đợi                                → Awaitility; khẳng định phủ định sau một điều kiện dương tính
```

## 7. Góc phỏng vấn

Câu hỏi về test ứng dụng Kafka thường xuất hiện ở vòng "bạn đảm bảo chất lượng thế nào". Người phỏng vấn muốn thấy bạn biết test cấu hình và luồng lỗi, không chỉ test logic.

:::interview "Bạn test một service dùng Kafka thế nào?"
**Cấu trúc câu trả lời:**

1. Unit test: `MockProducer` kiểm tra topic, key, header và xử lý lỗi gửi (`autoComplete=false`, `errorNext`); logic consumer test bằng cách gọi thẳng hàm xử lý hoặc `MockConsumer` cho vòng poll tự viết.
2. Test tích hợp với broker thật: Testcontainers `apache/kafka` đúng phiên bản production (hoặc `@EmbeddedKafka` khi không có Docker) để bắt lỗi serializer, cấu hình, listener.
3. Chờ kết quả bằng Awaitility, không `sleep`; cô lập bằng key và group riêng.
4. Test luồng lỗi: record hỏng tới DLT với header đúng, record sau vẫn được xử lý.
5. Test idempotency và thứ tự: gửi trùng, gửi chuỗi sự kiện cùng key.

**Điểm cộng:** khẳng định phủ định chỉ sau khi một điều kiện dương tính đã xảy ra; dùng chung container cho cả bộ test; contract test hoặc schema registry cho hợp đồng giữa service.

**Câu trả lời bị trừ điểm:** "mock KafkaTemplate và verify đã gọi send".
:::

:::interview "@EmbeddedKafka và Testcontainers khác nhau thế nào? Bạn chọn cái nào?"
**Trả lời:** `@EmbeddedKafka` chạy broker trong JVM của test, không cần Docker, khởi động nhanh, nhưng phiên bản broker theo thư viện test (Spring Kafka 3.3 kéo Kafka 3.9) và kéo thêm phụ thuộc vào classpath. Testcontainers chạy image `apache/kafka` thật, chọn đúng phiên bản production, cô lập hoàn toàn, đổi lại cần Docker và chậm hơn vài giây (dùng chung container giữa các lớp test để bù). Mặc định chọn Testcontainers khi CI có Docker, vì những lỗi khó nhất là lỗi chỉ xuất hiện với đúng phiên bản.

**Câu trả lời bị trừ điểm:** "dùng Kafka trên staging cho test tích hợp".
:::

## Key takeaways

- Chia test thành ba tầng: unit với mock, tích hợp với broker thật, hợp đồng giữa service; phần lớn lỗi Kafka nằm ở cấu hình.
- `MockProducer` với `autoComplete=false` và `errorNext` kiểm chứng được code xử lý lỗi gửi.
- Testcontainers với đúng image production bắt được hành vi đổi khi nâng phiên bản, như hậu tố DLT `.DLT` thành `-dlt` ở Spring Kafka 3.3.
- Chờ bằng Awaitility, không sleep; khẳng định phủ định chỉ sau khi một điều kiện dương tính đã xảy ra.
- Mỗi listener có một test luồng lỗi: record hỏng tới DLT với header đúng (cause nằm ở `exception-cause-fqcn`), record sau vẫn chạy.
