---
id: art-spring-kafka-basics
slug: spring-kafka-basics
title: "Spring Kafka cơ bản: KafkaTemplate, @KafkaListener, serializer và key"
summary: "Gửi và nhận sự kiện với Spring Kafka 3 trên Spring Boot 3: KafkaTemplate bất đồng bộ, @KafkaListener và listener container, JSON serializer, trusted packages, key, concurrency và test với Testcontainers."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 23
tags: [kafka, spring-kafka, kafkatemplate, kafkalistener, serializer, json, testcontainers]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-09, q-kafka-10, q-kafka-11]
relatedArticles: [kafka-fundamentals, kafka-offset-commit, kafka-producer-reliability, kafka-error-handling, kafka-event-design-schema, kafka-partitioning-ordering, kafka-producer-client, kafka-testing, spring-cloud-stream-kafka]
---

Với Spring Boot, gửi một sự kiện Kafka chỉ cần một dòng `kafkaTemplate.send(...)`, nhận chỉ cần một annotation `@KafkaListener`. Sự đơn giản đó che đi khá nhiều thứ: lời gọi `send` trả về ngay trước khi broker nhận được gì, listener chạy trên thread riêng của một "container" tự commit offset, JSON serializer ghi tên class Java vào header. Mỗi chi tiết bị che ấy đều đã gây ít nhất một sự cố ở các đội mới dùng Kafka. Bài này viết code chạy được cho ShopNow và mở từng lớp ra xem bên dưới.

## 1. Tổng quan: Spring Kafka là gì và tại sao cần

Mục này trả lời: Spring Kafka thêm gì vào client Kafka gốc, nó gồm những phần nào, và khi nào nên dùng client gốc.

### 1.1 Vấn đề cần giải quyết

`order-service` của **ShopNow** cần phát sự kiện `OrderPlaced` khi khách đặt hàng; `notification-service` cần nhận để gửi email. Viết bằng client Kafka gốc (`KafkaProducer`, `KafkaConsumer`), đội phải tự làm:

- Tạo, cấu hình và đóng producer, consumer đúng vòng đời ứng dụng.
- Viết vòng lặp `poll()` trên thread riêng, xử lý ngoại lệ, commit offset, dừng sạch khi tắt ứng dụng.
- Chuyển đổi object Java sang byte và ngược lại.
- Chạy nhiều consumer song song, mỗi cái một thread (`KafkaConsumer` không an toàn khi dùng chung giữa thread).

### 1.2 Spring Kafka là gì

**Spring for Apache Kafka** (Spring Kafka) là thư viện bọc client Kafka gốc theo phong cách Spring:

- **`KafkaTemplate`**: bọc `KafkaProducer` (an toàn khi dùng chung giữa thread) với API gửi tiện lợi, trả `CompletableFuture`.
- **Listener container**: tự chạy vòng lặp `poll()` trên thread riêng, gọi phương thức có `@KafkaListener`, commit offset, xử lý lỗi, dừng khi tắt ứng dụng.
- **Serializer/deserializer JSON**, chuyển đổi message, header.
- Tích hợp Spring Boot: cấu hình bằng `spring.kafka.*`, tự tạo topic từ bean `NewTopic`.

Hình dung client Kafka gốc là động cơ và hộp số rời; Spring Kafka là chiếc xe đã lắp sẵn với vô lăng và bàn đạp. Lái dễ hơn nhiều, nhưng muốn sửa xe khi hỏng thì vẫn phải biết động cơ nằm ở đâu.

### 1.3 Dùng để làm gì

- Phát sự kiện nghiệp vụ từ service Spring Boot (`OrderPlaced`, `PaymentCompleted`).
- Viết consumer xử lý sự kiện với vài dòng code, chạy song song theo số partition.
- Xử lý lỗi, retry, dead letter topic (bài [Xử lý lỗi consumer](kafka-error-handling)).
- Transaction Kafka và đồng bộ với transaction database (bài [Exactly-once](kafka-exactly-once)).

### 1.4 Khi nào dùng Spring Kafka và khi nào không

Dùng khi ứng dụng là Spring Boot, đây là gần như mọi service ở ShopNow. Cân nhắc client gốc khi viết thư viện không phụ thuộc Spring, công cụ dòng lệnh nhỏ, hoặc cần kiểm soát vòng lặp `poll()` rất đặc biệt. Kafka Streams và Spring Cloud Stream là hai lựa chọn khác ở mức trừu tượng cao hơn; bài này không bàn tới.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [REST API với Spring MVC](spring-mvc-rest-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: `KafkaTemplate.send` đi qua những bước nào; listener container hoạt động ra sao; serializer JSON và header kiểu; key; concurrency.
- **Mục 4**: cấu hình, tạo topic, producer, consumer, đọc metadata, test với Testcontainers.
- **Mục 5–6**: sự cố hay gặp; so sánh lựa chọn.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`KafkaTemplate`** | Bean gửi record, bọc `KafkaProducer` | `kafkaTemplate.send("order-events", key, event)` |
| **`SendResult`** | Kết quả gửi: record và metadata (partition, offset) | `result.getRecordMetadata().offset()` |
| **`@KafkaListener`** | Annotation đánh dấu phương thức nhận record | `@KafkaListener(topics = "order-events")` |
| **Listener container** | Thành phần chạy vòng lặp poll và gọi listener | `ConcurrentMessageListenerContainer` |
| **Concurrency** | Số consumer (thread) trong một container | `concurrency = 3` |
| **Serializer** | Chuyển object thành byte khi gửi | `JsonSerializer` |
| **Deserializer** | Chuyển byte thành object khi nhận | `JsonDeserializer` |
| **Trusted packages** | Danh sách package được phép tạo object khi deserialize | `com.shopnow.events` |
| **`AckMode`** | Khi nào container commit offset | `BATCH` (mặc định), `RECORD`, `MANUAL` |
| **`NewTopic`** | Bean khai báo topic để `KafkaAdmin` tạo lúc khởi động | `TopicBuilder.name(...)` |

**Mô hình tư duy:** ở phía gửi, `send()` chỉ **xếp record vào hàng đợi trong bộ nhớ**; việc gửi thật diễn ra trên một thread khác, kết quả về sau qua `CompletableFuture`. Ở phía nhận, phương thức `@KafkaListener` **không phải** do Kafka gọi; nó do một thread của Spring gọi trong vòng lặp `poll → gọi listener → commit`. Hai câu này giải thích phần lớn các lỗi ở mục 5.

## 3. Cơ chế hoạt động

Mục này đi theo một sự kiện `OrderPlaced` từ lúc `order-service` gọi `send` tới lúc `notification-service` gửi email xong và commit offset.

### 3.1 Đường đi của `KafkaTemplate.send`

`KafkaTemplate` giữ một `KafkaProducer` dùng chung (do `DefaultKafkaProducerFactory` tạo). Khi gọi `send(topic, key, value)`:

1. **Tạo `ProducerRecord`** với topic, key, value, header (nếu có).
2. **Chạy `ProducerInterceptor`** nếu có cấu hình (ví dụ gắn trace id). Spring Boot 3 với Micrometer có thể gắn header trace khi bật `observation-enabled`.
3. **Lấy metadata** của topic: số partition, leader. Nếu chưa có trong cache, thread gọi `send` **chờ** tối đa `max.block.ms` (mặc định 60 giây). Topic không tồn tại và broker không cho tạo tự động: chờ đủ 60 giây rồi ném `TimeoutException`.
4. **Serialize** key (`StringSerializer`) và value (`JsonSerializer`) thành byte. Lỗi serialize ném ngay tại đây, trên thread gọi `send`.
5. **Chọn partition**: có key thì `murmur2(key) % số partition`; không key thì chọn kiểu "dính" theo batch (bài [Kafka nhập môn](kafka-fundamentals), mục 3.4).
6. **Thêm record vào `RecordAccumulator`**: một vùng đệm theo partition, tổng dung lượng `buffer.memory` (mặc định 32 MB). Nếu đệm đầy, thread gọi `send` **bị chặn** tới `max.block.ms`.
7. **`send` trả về** một `CompletableFuture<SendResult>` chưa hoàn thành. Tới đây record mới chỉ nằm trong bộ nhớ của tiến trình.
8. **Thread `kafka-producer-network-thread`** (sender) gom các batch đầy hoặc đã chờ đủ `linger.ms`, gửi tới broker leader.
9. **Broker ghi và trả ack** theo `acks` (mặc định `all` từ Kafka 3.0). Lỗi tạm thời (leader đổi, mạng chập chờn) được sender tự retry trong khoảng `delivery.timeout.ms` (mặc định 2 phút).
10. **Future hoàn thành**: thành công với `RecordMetadata` (partition, offset, timestamp), hoặc thất bại với ngoại lệ, trên thread sender.

Sơ đồ dưới tóm tắt đường đi đó; chú ý chỗ phương thức nghiệp vụ đã trả về trong khi record còn chưa tới broker.

```flow
title: KafkaTemplate.send bất đồng bộ từ order-service
actors: OrderService, KafkaTemplate, Sender thread, Broker leader
OrderService -> KafkaTemplate: send("order-events", "ORD-1001", OrderPlaced) | Gọi từ thread xử lý request HTTP.
KafkaTemplate -> KafkaTemplate: serialize JSON, chọn partition 3, thêm vào RecordAccumulator | Nếu bộ đệm 32 MB đầy, thread request bị chặn tới max.block.ms.
KafkaTemplate --> OrderService: CompletableFuture chưa xong | Record mới nằm trong bộ nhớ tiến trình, chưa tới broker.
OrderService -> OrderService: trả 201 cho khách | Nếu tiến trình chết lúc này, record trong bộ đệm bị mất.
Sender thread -> KafkaTemplate: lấy batch của partition 3 sau linger.ms
Sender thread -> Broker leader: ProduceRequest batch partition 3
Broker leader -> Broker leader: ghi vào log, chờ ISR theo acks=all
Broker leader --> Sender thread: ack, offset 1024
Sender thread --> OrderService: future hoàn thành, callback whenComplete chạy | Callback chạy trên thread sender: không làm việc nặng ở đây.
```

Hệ quả thực tế: (a) muốn biết gửi thành công hay chưa phải xử lý future, nếu không lỗi gửi biến mất không dấu vết (mục 5.1); (b) callback chạy trên thread sender duy nhất, làm việc chậm trong callback làm chậm mọi lượt gửi của producer đó; (c) gọi `.get()` ngay sau `send` biến mỗi lần gửi thành một vòng mạng đầy đủ, mất hết lợi ích batching.

### 3.2 Listener container: ai gọi `@KafkaListener`

Spring Boot tạo một `ConcurrentKafkaListenerContainerFactory`. Với mỗi phương thức `@KafkaListener`, factory tạo một `ConcurrentMessageListenerContainer` gồm `concurrency` container con (`KafkaMessageListenerContainer`), mỗi container con giữ **một** `KafkaConsumer` và **một** thread. Vòng lặp của mỗi thread:

1. **`poll(pollTimeout)`** (mặc định chờ tối đa 5 giây): nhận tối đa `max.poll.records` (mặc định 500) record từ các partition được giao.
2. **Deserialize** key và value. Lỗi deserialize ở đây không đi tới listener (mục 3.4 và bài [Xử lý lỗi](kafka-error-handling)).
3. **Gọi listener** cho từng record (hoặc một lần cho cả lô nếu listener nhận `List`).
4. **Xử lý ngoại lệ** bằng `DefaultErrorHandler`: mặc định thử lại tối đa 9 lần nữa không chờ (tổng 10 lần), sau đó log lỗi và bỏ qua record.
5. **Commit offset** theo `AckMode`. Spring Kafka đặt `enable.auto.commit=false` nếu bạn không cấu hình, và dùng `AckMode.BATCH`: commit sau khi đã xử lý hết các record của một lần `poll`.
6. Quay lại bước 1. Thời gian từ lần `poll` này tới lần `poll` sau phải nhỏ hơn `max.poll.interval.ms` (mặc định 5 phút), nếu không consumer bị loại khỏi group (bài [Consumer group và rebalance](kafka-consumer-rebalancing)).

```flow
title: Listener container: poll, gọi listener, commit
actors: Container thread, Broker, NotificationListener
Container thread -> Broker: poll() cho partition 3 và 4 | Mỗi container con có một KafkaConsumer, một thread.
Broker --> Container thread: 3 record, offset 1024 đến 1026
Container thread -> Container thread: deserialize JSON thành OrderPlaced | Lỗi ở đây không tới listener, error handler xử lý.
Container thread -> NotificationListener: onOrderPlaced(record 1024) | Listener chạy trên chính thread container: chậm ở đây là chậm cả partition.
NotificationListener --> Container thread: xong, đã gửi email
Container thread -> NotificationListener: onOrderPlaced(record 1025, 1026)
NotificationListener --> Container thread: xong
Container thread -> Broker: commitSync offset 1027 cho partition 3 | AckMode.BATCH: commit một lần sau cả lô.
note Container thread: nếu tiến trình chết trước bước commit, ba record được giao lại: email có thể gửi hai lần
```

Hệ quả thực tế: listener phải **chịu được trùng lặp** (at-least-once là mặc định), và không được chạy lâu tới mức vượt `max.poll.interval.ms` cho cả lô. Chi tiết commit ở bài [Offset và commit](kafka-offset-commit).

### 3.3 Concurrency và partition

`concurrency = 3` tạo 3 consumer cùng group trong **một** tiến trình. Với topic 12 partition và 2 pod, mỗi pod 3 consumer: tổng 6 consumer, mỗi consumer 2 partition. Quy tắc:

- Tổng consumer của group (số pod × concurrency) lớn hơn số partition thì phần dư rỗi.
- Một partition chỉ được xử lý bởi một thread, nên thứ tự trong partition được giữ.
- Tăng concurrency trong cùng pod chia CPU và bộ nhớ của pod đó; tăng pod chia ra nhiều máy.

Hệ quả thực tế: chọn `concurrency` sao cho `số pod tối đa × concurrency ≤ số partition`. ShopNow dùng 12 partition, tối đa 4 pod, concurrency 3.

### 3.4 Serializer JSON và header kiểu

Spring Kafka 3 có `JsonSerializer` và `JsonDeserializer` dùng Jackson:

1. **Khi gửi**, `JsonSerializer` chuyển object thành JSON và (mặc định, `spring.json.add.type.headers=true`) ghi header `__TypeId__` chứa **tên class đầy đủ** của object: `com.shopnow.order.events.OrderPlaced`.
2. **Khi nhận**, `JsonDeserializer` xác định kiểu đích theo thứ tự:
   - Có header `__TypeId__` và `spring.json.use.type.headers=true` (mặc định): dùng kiểu trong header, sau khi **kiểm tra package có nằm trong trusted packages không**. Không nằm trong danh sách: ném lỗi "The class ... is not in the trusted packages".
   - Không có header: dùng `spring.json.value.default.type`.
   - Có `spring.json.type.mapping`: ánh xạ tên ngắn (token) sang class, ví dụ `orderPlaced:com.shopnow.notification.OrderPlaced`.
3. **Trusted packages** tồn tại vì lý do bảo mật: để header do người gửi kiểm soát chọn class tuỳ ý để khởi tạo là một bề mặt tấn công deserialization.

Vấn đề thực tế: `order-service` và `notification-service` là hai codebase; class `OrderPlaced` ở mỗi bên nằm ở package khác nhau. Header ghi tên class của bên gửi, bên nhận không có class đó. Cách sửa (mục 4.4): dùng type mapping với token chung, hoặc tắt header kiểu và chỉ định kiểu mặc định ở consumer. Về lâu dài, schema dùng chung qua Schema Registry (bài [Thiết kế sự kiện và schema](kafka-event-design-schema)).

### 3.5 Key quyết định partition và thứ tự

Key không phải "metadata trang trí". Nó quyết định:

- **Partition**, do đó **thứ tự**: mọi sự kiện cùng key nằm cùng partition, được một thread xử lý theo thứ tự ghi.
- **Log compaction**: topic compact giữ bản mới nhất theo key (bài [Lưu trữ](kafka-storage-retention)).
- **Phân bố tải**: key lệch (một khách doanh nghiệp chiếm 30% đơn) tạo partition nóng.

ShopNow dùng `orderId` làm key cho `order-events`: `OrderPlaced`, `OrderPaid`, `OrderCancelled` của một đơn luôn được xử lý theo đúng thứ tự. Gửi không key thì `OrderCancelled` có thể tới partition khác và được xử lý **trước** `OrderPlaced`.

## 4. Sử dụng trong thực tế

Ví dụ dùng Spring Boot 3.3+, Spring Kafka 3.x, Java 21.

### 4.1 Phụ thuộc và cấu hình tối thiểu

```xml
<dependency>
  <groupId>org.springframework.kafka</groupId>
  <artifactId>spring-kafka</artifactId>
</dependency>
```

`application.yml` của `order-service`:

```yaml
spring:
  kafka:
    bootstrap-servers: kafka-1:9092,kafka-2:9092,kafka-3:9092
    producer:
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.springframework.kafka.support.serializer.JsonSerializer
      acks: all
      properties:
        spring.json.add.type.headers: false
        linger.ms: 5
```

Điểm quyết định:

- Liệt kê 3 broker trong `bootstrap-servers` để khởi động được khi một broker chết.
- `acks: all` đã là mặc định từ Kafka 3.0, ghi rõ để người đọc cấu hình không phải nhớ.
- `spring.json.add.type.headers: false`: không ghi tên class nội bộ vào header; consumer ở service khác tự quyết định kiểu (mục 3.4).
- `linger.ms: 5`: chờ tối đa 5 ms để gom batch; Kafka 4.0 đổi mặc định từ 0 sang 5 vì lợi ích thông lượng lớn hơn nhiều so với độ trễ thêm.

### 4.2 Khai báo topic bằng code

```java
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class KafkaTopicsConfig {

    @Bean
    NewTopic orderEvents() {
        return TopicBuilder.name("order-events")
                .partitions(12)
                .replicas(3)
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, "2")
                .config(TopicConfig.RETENTION_MS_CONFIG, String.valueOf(14L * 24 * 3600 * 1000))
                .build();
    }
}
```

`KafkaAdmin` (Spring Boot tự tạo) tạo topic lúc khởi động nếu chưa có, và tăng số partition nếu bean khai báo nhiều hơn hiện tại; nó **không** giảm partition, không đổi RF. Ở môi trường có đội nền tảng quản lý topic (Terraform, Strimzi), tắt việc này bằng `spring.kafka.admin.auto-create=false` để tránh hai nguồn sự thật.

### 4.3 Producer: gửi và xử lý kết quả

```java
import java.math.BigDecimal;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

public record OrderPlaced(String orderId, String customerId, BigDecimal total, Instant placedAt) {}

@Component
class OrderEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(OrderEventPublisher.class);
    private final KafkaTemplate<String, Object> kafkaTemplate;

    OrderEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    void publish(OrderPlaced event) {
        kafkaTemplate.send("order-events", event.orderId(), event)
            .whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Gửi OrderPlaced thất bại orderId={}", event.orderId(), ex);
                    // đánh dấu cần gửi lại, tăng metric; không im lặng bỏ qua
                } else {
                    var md = result.getRecordMetadata();
                    log.debug("Đã gửi orderId={} partition={} offset={}",
                              event.orderId(), md.partition(), md.offset());
                }
            });
    }
}
```

Điểm quyết định:

- Key là `orderId`: giữ thứ tự sự kiện của mỗi đơn (mục 3.5).
- `whenComplete` thay vì `.get()`: không chặn thread request, vẫn biết khi gửi lỗi.
- Callback chỉ log và tăng metric; không gọi database hay HTTP trong callback (chạy trên thread sender).
- Nếu sự kiện **bắt buộc** không được mất (sự kiện thanh toán), đừng dựa vào callback: dùng outbox (bài [Outbox và CDC](kafka-outbox-cdc)). Callback chỉ báo lỗi, không cứu được record khi tiến trình chết trước lúc gửi.

Khi nào dùng `.get()`: công cụ batch nhập dữ liệu một lần, cần biết từng record thành công; khi đó gửi cả lô rồi chờ tất cả future (`CompletableFuture.allOf(...)`), không chờ từng cái.

### 4.4 Consumer: nhận sự kiện ở service khác

`application.yml` của `notification-service`:

```yaml
spring:
  kafka:
    bootstrap-servers: kafka-1:9092,kafka-2:9092,kafka-3:9092
    consumer:
      group-id: notification
      auto-offset-reset: earliest
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
      properties:
        spring.deserializer.value.delegate.class: org.springframework.kafka.support.serializer.JsonDeserializer
        spring.json.value.default.type: com.shopnow.notification.events.OrderPlaced
        spring.json.use.type.headers: false
    listener:
      concurrency: 3
```

```java
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class OrderPlacedListener {
    private final EmailService emailService;

    OrderPlacedListener(EmailService emailService) {
        this.emailService = emailService;
    }

    @KafkaListener(topics = "order-events")
    void onOrderPlaced(ConsumerRecord<String, OrderPlaced> record) {
        OrderPlaced event = record.value();
        emailService.sendConfirmationOnce(event.orderId(), event.customerId());
    }
}
```

Điểm quyết định:

- `group-id: notification`: mọi pod của service dùng chung group để chia partition. Tên group gắn với **mục đích**, không gắn với tên pod.
- `auto-offset-reset: earliest`: group mới đọc từ đầu dữ liệu còn giữ, không bỏ sót đơn đặt trước lúc service lần đầu chạy (bài [Offset và commit](kafka-offset-commit)).
- `ErrorHandlingDeserializer` bọc `JsonDeserializer`: JSON hỏng không làm container lặp vô hạn, mà thành lỗi chuyển cho error handler (bài [Xử lý lỗi](kafka-error-handling)).
- `use.type.headers: false` và `value.default.type`: consumer tự quyết định kiểu, không phụ thuộc tên class bên gửi.
- `sendConfirmationOnce`: email được gửi theo khoá `orderId` đã ghi nhận, vì record có thể được giao lại (bài [Bài toán thực tế](kafka-real-world-problems)).

Biến thể: topic chứa nhiều loại sự kiện (`OrderPlaced`, `OrderCancelled`). Khi đó dùng header `eventType` do producer ghi, và đặt `spring.json.type.mapping` cho từng token ở cả hai phía; hoặc dùng Avro/Protobuf với Schema Registry.

### 4.5 Đọc metadata của record

Khi điều tra sự cố, cần biết record ở partition nào, offset nào:

```java
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;

@KafkaListener(topics = "order-events", groupId = "notification-audit")
void audit(@Payload OrderPlaced event,
           @Header(KafkaHeaders.RECEIVED_KEY) String key,
           @Header(KafkaHeaders.RECEIVED_PARTITION) int partition,
           @Header(KafkaHeaders.OFFSET) long offset) {
    log.info("orderId={} key={} partition={} offset={}", event.orderId(), key, partition, offset);
}
```

Đặt partition và offset vào MDC của log là thói quen tốt: khi có record lỗi, bạn đọc lại đúng record bằng `kafka-console-consumer.sh --partition 3 --offset 1024 --max-messages 1`.

### 4.6 Kiểm thử với Testcontainers

```java
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest
@Testcontainers
class OrderPlacedListenerIT {

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.0");

    @Autowired KafkaTemplate<String, Object> template;
    @MockitoBean EmailService emailService;

    @Test
    void sendsConfirmationEmail() {
        template.send("order-events", "ORD-1",
            new OrderPlaced("ORD-1", "C-9", new BigDecimal("450000"), Instant.now()));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() ->
            verify(emailService).sendConfirmationOnce(eq("ORD-1"), eq("C-9")));
    }
}
```

Điểm quyết định: `@ServiceConnection` (Spring Boot 3.1+) tự đặt `spring.kafka.bootstrap-servers` theo container; `await()` vì listener chạy bất đồng bộ, không dùng `Thread.sleep`. `@MockitoBean` có từ Spring Framework 6.2; phiên bản cũ hơn dùng `@MockBean`. `@EmbeddedKafka` chạy broker trong JVM test, nhanh hơn nhưng khác production nhiều hơn; ShopNow dùng Testcontainers cho test tích hợp, `@EmbeddedKafka` cho test đơn vị nhỏ.

### 4.7 Gửi sự kiện sau khi transaction database commit

Khi chưa có outbox, cách giảm rủi ro ở mục 5.4 là chỉ gửi sau khi transaction database đã commit. Spring cho phép phát một sự kiện ứng dụng trong transaction và xử lý nó ở pha `AFTER_COMMIT`:

```java
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Service
class PlaceOrderService {
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;

    PlaceOrderService(OrderRepository orders, ApplicationEventPublisher events) {
        this.orders = orders;
        this.events = events;
    }

    @Transactional
    public Order place(PlaceOrderCommand cmd) {
        Order order = orders.save(Order.from(cmd));
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total(), order.placedAt()));
        return order;
    }
}

@Component
class OrderPlacedKafkaBridge {
    private final OrderEventPublisher publisher;

    OrderPlacedKafkaBridge(OrderEventPublisher publisher) { this.publisher = publisher; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced event) {
        publisher.publish(event); // chỉ chạy khi đơn đã thật sự nằm trong database
    }
}
```

Điểm quyết định: sự kiện ứng dụng được giữ lại tới khi transaction kết thúc; rollback thì listener không chạy, nên không còn email cho đơn không tồn tại. Đổi lại vẫn còn khe hở: database đã commit nhưng tiến trình chết trước khi record tới broker, hoặc gửi thất bại sau 2 phút retry. Với `notification` (mất một email xác nhận là chấp nhận được, có thể gửi bù) cách này đủ dùng; với `payment-events` thì không, phải dùng outbox.

Cách kiểm chứng: test tích hợp ném ngoại lệ sau `orders.save(...)` và khẳng định topic không nhận record nào trong 5 giây (đọc bằng một consumer test với `auto.offset.reset=earliest`).

## 5. Bẫy thường gặp và sự cố

### 5.1 Gửi không xử lý kết quả: sự kiện mất im lặng

- **Triệu chứng:** khách đặt hàng thành công nhưng không nhận email; log `order-service` không có lỗi nào. Một số đơn rơi đúng vào lúc cluster Kafka nâng cấp.
- **Nguyên nhân gốc:** `kafkaTemplate.send(...)` không xử lý future; khi gửi thất bại sau `delivery.timeout.ms`, ngoại lệ nằm trong future không ai đọc.
- **Khắc phục ngay:** thêm `whenComplete` log lỗi và metric; đối chiếu đơn trong database với sự kiện trên topic để gửi bù.
- **Phòng ngừa:** sự kiện quan trọng đi qua outbox; cảnh báo theo metric `record-error-rate` của producer.

### 5.2 Đổi package của class sự kiện, consumer chết hàng loạt

- **Triệu chứng:** sau khi `order-service` tái cấu trúc package, `notification-service` log liên tục `The class 'com.shopnow.order.domain.events.OrderPlaced' is not in the trusted packages`; lag tăng vọt.
- **Nguyên nhân gốc:** producer ghi tên class vào header `__TypeId__`; consumer dựa vào header để chọn kiểu. Đổi package bên gửi là phá hợp đồng mà không ai biết.
- **Khắc phục ngay:** cấu hình consumer bỏ qua header (`use.type.headers: false`) với kiểu mặc định; các record lỗi đã vào DLT được phát lại.
- **Phòng ngừa:** không để tên class nội bộ thành một phần hợp đồng; dùng type mapping hoặc schema; có test hợp đồng giữa producer và consumer.

### 5.3 Concurrency lớn hơn số partition

- **Triệu chứng:** đặt `concurrency: 10` cho 4 pod để "xử lý nhanh hơn", CPU thấp, lag vẫn tăng; log có nhiều consumer không được gán partition.
- **Nguyên nhân gốc:** 40 consumer cho 12 partition: 28 consumer rỗi, mỗi lần một pod khởi động lại kéo theo rebalance của cả 40 thành viên.
- **Khắc phục ngay:** hạ concurrency về mức `số partition / số pod`.
- **Phòng ngừa:** ghi công thức vào tài liệu service; nếu cần song song hơn số partition, xử lý song song trong consumer có giữ thứ tự theo key (bài [Bài toán thực tế](kafka-real-world-problems)).

### 5.4 Gửi sự kiện trong `@Transactional` trước khi commit

- **Triệu chứng:** email "Đặt hàng thành công" gửi cho đơn không tồn tại trong database; tỉ lệ nhỏ nhưng ổn định.
- **Nguyên nhân gốc:** `send` gọi giữa phương thức `@Transactional`; record được gửi ngay, sau đó transaction database rollback (vi phạm ràng buộc, timeout). Kafka không biết gì về transaction database.
- **Khắc phục ngay:** gửi sau khi commit (`@TransactionalEventListener(phase = AFTER_COMMIT)`), chấp nhận rủi ro ngược lại (commit rồi mà gửi lỗi).
- **Phòng ngừa:** transactional outbox (bài [Outbox và CDC](kafka-outbox-cdc)).

### 5.5 Gửi không key, sự kiện của một đơn bị đảo thứ tự

- **Triệu chứng:** một số đơn bị huỷ vẫn hiện "đang giao" trong `search-indexer`.
- **Nguyên nhân gốc:** `send(topic, event)` không key; `OrderCancelled` vào partition khác `OrderPlaced`, được consumer khác xử lý trước; khi `OrderPlaced` tới sau, trạng thái bị ghi đè.
- **Khắc phục ngay:** gửi lại trạng thái cuối của các đơn bị ảnh hưởng; thêm key.
- **Phòng ngừa:** wrapper publisher bắt buộc truyền key; consumer kiểm tra phiên bản sự kiện trước khi ghi đè trạng thái.

:::pitfall Gọi `.get()` sau mỗi lần gửi trong vòng lặp
`send(...).get()` trong vòng lặp 100.000 record biến mỗi record thành một vòng mạng riêng và một batch một phần tử: thông lượng giảm hàng trăm lần. Gửi hết rồi chờ tập future, hoặc dùng callback.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| Callback `whenComplete` | Không chặn, biết lỗi | Không cứu được record khi tiến trình chết | Phần lớn sự kiện |
| `.get()` từng record | Đơn giản, biết chắc | Thông lượng rất thấp, chặn thread | Gần như không bao giờ |
| Outbox | Không mất khi tiến trình chết, nhất quán với database | Thêm bảng và tiến trình đẩy | Sự kiện tài chính, đơn hàng |

| Định dạng | Ưu điểm | Nhược điểm |
|---|---|---|
| JSON không header kiểu | Đơn giản, đọc được bằng mắt | Không kiểm tra schema, dễ phá vỡ hợp đồng |
| JSON với header kiểu | Tự chọn kiểu | Gắn với tên class bên gửi |
| Avro / Protobuf + Schema Registry | Kiểm tra tương thích, nhỏ gọn | Thêm hạ tầng, công cụ sinh code |

| Công cụ test | Ưu điểm | Nhược điểm |
|---|---|---|
| `@EmbeddedKafka` | Nhanh, không cần Docker | Khác production |
| Testcontainers | Gần production | Chậm hơn, cần Docker |

## 7. Góc phỏng vấn

:::interview "Gửi và nhận message với Spring Kafka thế nào? KafkaTemplate, @KafkaListener, serializer cấu hình ra sao?"
Cấu hình `spring.kafka.bootstrap-servers`, serializer cho producer, `group-id` và deserializer cho consumer. Gửi bằng `KafkaTemplate.send(topic, key, value)`, trả `CompletableFuture<SendResult>`; phải xử lý kết quả bằng callback vì `send` chỉ đưa record vào bộ đệm. Nhận bằng `@KafkaListener(topics = ...)`: listener container chạy vòng `poll`, gọi phương thức trên thread của container, commit offset theo `AckMode` (mặc định BATCH, auto commit của client bị tắt). `concurrency` là số consumer trong một tiến trình, tổng không nên vượt số partition. Điểm cộng: `ErrorHandlingDeserializer`, trusted packages, test bằng Testcontainers.
:::

:::interview "Message key dùng để làm gì? Gửi không có key thì chuyện gì xảy ra?"
Key quyết định partition (`murmur2(key) % số partition`), do đó quyết định thứ tự: mọi sự kiện cùng key nằm cùng partition và được xử lý tuần tự. Key còn dùng cho log compaction và ảnh hưởng phân bố tải. Không có key, producer từ Kafka 3.3 rải record theo batch sang các partition (sticky), tải đều nhưng không có thứ tự theo thực thể, sự kiện của cùng một đơn có thể bị xử lý đảo. Điểm cộng: tăng partition làm đổi vị trí key; key lệch tạo partition nóng.
:::

:::interview "Consumer báo lỗi deserialization JSON: nguyên nhân và cách xử lý?"
Nguyên nhân hay gặp: header `__TypeId__` chứa class bên gửi không có trong trusted packages hoặc không tồn tại ở bên nhận; JSON sai định dạng; đổi kiểu field. Lỗi deserialize xảy ra trong container trước khi tới listener; không có `ErrorHandlingDeserializer` thì consumer lặp lại vô hạn trên cùng record. Cách xử lý: bọc deserializer bằng `ErrorHandlingDeserializer` để lỗi đi tới error handler và DLT; không dựa vào tên class bên gửi (tắt header kiểu, đặt kiểu mặc định hoặc type mapping); về lâu dài dùng schema có kiểm tra tương thích.
:::

## Key takeaways

- `send()` chỉ đưa record vào bộ đệm; luôn xử lý future, và dùng outbox cho sự kiện không được mất.
- `@KafkaListener` chạy trên thread của listener container: poll, gọi listener, commit theo `AckMode`; listener phải chịu được trùng lặp.
- Key quyết định partition và thứ tự; sự kiện của cùng thực thể phải cùng key.
- Không để tên class nội bộ thành hợp đồng: tắt header kiểu hoặc dùng type mapping, bọc bằng `ErrorHandlingDeserializer`.
- Số pod × concurrency không nên vượt số partition.
