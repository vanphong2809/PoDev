---
id: art-kafka-error-handling
slug: kafka-error-handling
title: "Xử lý lỗi consumer với Spring Kafka: retry, dead letter topic, poison message"
summary: "Consumer gặp lỗi thì làm gì: DefaultErrorHandler và backoff, ngoại lệ không thử lại, dead letter topic, ErrorHandlingDeserializer cho poison message, @RetryableTopic, theo dõi và phát lại từ DLT."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 28
tags: [kafka, spring-kafka, error-handling, retry, dead-letter-topic, poison-message, retryable-topic]
updatedAt: 2026-12-05
relatedQuestions: [q-kafka-22, q-kafka-23]
relatedArticles: [spring-kafka-basics, kafka-offset-commit, kafka-consumer-rebalancing, kafka-partitioning-ordering, kafka-real-world-problems, kafka-production-incidents, kafka-exactly-once, kafka-testing, spring-cloud-stream-kafka]
---

Một hàng đợi truyền thống có thể "để message lỗi sang một bên" và giao message tiếp theo. Kafka thì không: consumer đọc theo vị trí, và vị trí chỉ có thể tiến qua một record khi bạn quyết định record đó đã xong. Vì vậy câu hỏi "record này lỗi, giờ làm gì?" ở Kafka khó hơn và hậu quả của câu trả lời sai lớn hơn: thử lại mãi thì cả partition đứng, bỏ qua thì mất dữ liệu, chuyển ra chỗ khác thì có thể đảo thứ tự. Bài này đi qua các công cụ của Spring Kafka cho từng lựa chọn và cách ghép chúng thành một chính sách lỗi rõ ràng.

## 1. Tổng quan: xử lý lỗi consumer là gì và tại sao cần

Mục này trả lời: lỗi có những loại nào, mỗi loại cần đối xử ra sao, và Spring Kafka cho ta những công cụ gì.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow**:

- Một record JSON hỏng (do một bản deploy lỗi của producer) làm `inventory-service` log cùng một lỗi deserialize hàng triệu lần trong 2 giờ; partition 5 không tiến thêm offset nào; đơn trên partition đó không được trừ kho.
- Nhà cung cấp email trả lỗi 503 trong 20 phút; `notification-service` bỏ qua các record lỗi sau 10 lần thử nhanh liên tiếp; 6.000 email xác nhận không bao giờ được gửi.
- Đội cấu hình dead letter topic từ một năm trước; khi kiểm tra thấy 48.000 record nằm trong đó, không ai biết, không ai xử lý.

### 1.2 Xử lý lỗi consumer là gì

Khi listener ném ngoại lệ (hoặc record không deserialize được), consumer phải chọn một trong bốn hướng:

1. **Thử lại tại chỗ** (retry chặn): xử lý lại cùng record, các record sau trong partition chờ.
2. **Chuyển sang chỗ khác để thử lại sau** (retry không chặn): ghi record vào topic retry, đi tiếp; record được xử lý lại sau một khoảng trễ.
3. **Cách ly** (dead letter): ghi record vào dead letter topic (DLT) cùng thông tin lỗi, đi tiếp; con người hoặc công cụ xử lý sau.
4. **Bỏ qua**: log và đi tiếp. Chỉ chấp nhận được cho dữ liệu không quan trọng.

Hình dung dây chuyền đóng gói. Một sản phẩm bị kẹt: thử gỡ vài lần (retry chặn) trong khi cả dây chuyền chờ; nếu gỡ mãi không được, nhấc nó sang thùng "cần kiểm tra" (DLT) để dây chuyền chạy tiếp. Hoặc nhấc ngay sang một băng chuyền phụ chạy chậm để thử lại sau (retry không chặn), chấp nhận sản phẩm này về đích sau các sản phẩm đến sau nó.

### 1.3 Dùng để làm gì

- **Lỗi tạm thời** (database chậm, API bên ngoài 503, lock): thử lại có độ trễ tăng dần.
- **Lỗi vĩnh viễn** (dữ liệu sai, vi phạm ràng buộc nghiệp vụ, không deserialize được): không thử lại, chuyển ngay sang DLT.
- **Poison message** (record làm consumer lỗi mỗi lần đọc): cách ly để không chặn partition.
- **Phục hồi sau sự cố**: phát lại record từ DLT khi lỗi gốc đã sửa.

### 1.4 Khi nào dùng cách nào

Retry chặn hợp khi lỗi tạm thời ngắn (vài giây) và thứ tự theo key quan trọng. Retry không chặn hợp khi lỗi tạm thời có thể kéo dài (phút, giờ) và thứ tự không quan trọng hoặc consumer có guard phiên bản. DLT là đích cuối cho mọi chính sách. Bỏ qua chỉ dùng cho metric, log, dữ liệu dự phòng. Không có chính sách nào phù hợp mọi listener; mỗi listener cần chính sách được chọn có chủ đích.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Offset và commit](kafka-offset-commit), [Consumer group và rebalance](kafka-consumer-rebalancing).

- **Mục 2**: thuật ngữ.
- **Mục 3**: `DefaultErrorHandler` hoạt động thế nào; backoff và giới hạn thời gian; ngoại lệ không thử lại; `DeadLetterPublishingRecoverer`; lỗi deserialize và `ErrorHandlingDeserializer`; retry không chặn với `@RetryableTopic`; thứ tự và retry.
- **Mục 4**: cấu hình error handler, poison message, `@RetryableTopic` cho email, xử lý DLT, phát lại, phân loại ngoại lệ, giám sát.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`DefaultErrorHandler`** | Error handler mặc định của Spring Kafka 2.8+ | Thử lại rồi gọi recoverer |
| **`BackOff`** | Chiến lược khoảng chờ giữa các lần thử | `FixedBackOff`, `ExponentialBackOffWithMaxRetries` |
| **Recoverer** | Hành động khi hết lượt thử | `DeadLetterPublishingRecoverer` |
| **DLT** | Dead letter topic: nơi cách ly record lỗi | `inventory-events-dlt` |
| **Poison message** | Record luôn làm consumer lỗi | JSON hỏng |
| **`ErrorHandlingDeserializer`** | Bọc deserializer, biến lỗi deserialize thành lỗi xử lý được | Bọc `JsonDeserializer` |
| **Retry chặn** | Thử lại trên chính partition, record sau phải chờ | `DefaultErrorHandler` |
| **Retry không chặn** | Chuyển record sang topic retry, partition chính đi tiếp | `@RetryableTopic` |
| **Ngoại lệ không thử lại** | Lỗi vĩnh viễn, đi thẳng tới recoverer | `DeserializationException` |
| **Phát lại (replay)** | Đưa record từ DLT về topic gốc để xử lý lại | Sau khi sửa bug |

**Mô hình tư duy:** mỗi record lỗi phải có **một đích rõ ràng**: xong, hoặc đang được thử lại có giới hạn, hoặc nằm trong DLT có người theo dõi. Mất dữ liệu xảy ra khi record "biến mất" khỏi cả ba (bị bỏ qua âm thầm, bị nuốt ngoại lệ). Đứng partition xảy ra khi record kẹt ở trạng thái "thử lại" không có giới hạn.

## 3. Cơ chế hoạt động

Mục này đi theo một record lỗi qua error handler của Spring Kafka, từ lần thử đầu tiên tới DLT, rồi so sánh với đường đi qua topic retry.

### 3.1 `DefaultErrorHandler`: thử lại bằng seek

Khi listener ném ngoại lệ ở record thứ N của một lô vừa `poll`:

1. Container gọi `DefaultErrorHandler.handleRemaining(...)` với record N và các record còn lại của lô.
2. Error handler kiểm tra số lần đã thử record N (theo topic, partition, offset).
3. **Còn lượt**: error handler `seek` consumer về offset N cho partition đó (và về offset đầu tiên chưa xử lý cho các partition khác trong lô), chờ theo backoff, rồi để container `poll` lại. Lần poll tiếp theo trả lại record N trước tiên. Các record trước N đã xử lý xong được commit (tuỳ `AckMode`).
4. **Hết lượt** (hoặc ngoại lệ thuộc nhóm không thử lại): gọi **recoverer** cho record N. Mặc định recoverer chỉ log lỗi (record coi như xong); với `DeadLetterPublishingRecoverer`, record được ghi vào DLT.
5. Nếu recoverer thành công, offset N+1 được commit; các record còn lại được xử lý tiếp.
6. Nếu recoverer thất bại (DLT không ghi được), error handler coi như chưa phục hồi, seek lại và thử lần nữa: record không bị mất.

Mặc định là `FixedBackOff(0, 9)`: thử lại 9 lần không chờ (tổng 10 lần xử lý), rồi log và bỏ qua. Mặc định này thường **không** phù hợp production: không chờ nên vô dụng với lỗi tạm thời, và bỏ qua nên mất dữ liệu.

Hệ quả thực tế: luôn cấu hình backoff và recoverer tường minh.

### 3.2 Backoff và giới hạn thời gian

Trong retry chặn, thread của container **ngủ** trong khoảng backoff. Thời gian ngủ cộng dồn tính vào khoảng giữa hai lần `poll`, nên:

```text
tổng backoff của một record + thời gian xử lý các lần thử  <  max.poll.interval.ms
```

Ví dụ `ExponentialBackOffWithMaxRetries(5)` với khoảng đầu 1 giây, hệ số 2, tối đa 10 giây: chờ 1 + 2 + 4 + 8 + 10 = 25 giây, an toàn với ngưỡng 5 phút. Nhưng backoff 1 phút × 10 lần thì consumer bị loại khỏi group giữa chừng (bài [Consumer group và rebalance](kafka-consumer-rebalancing)). Với lỗi tạm thời kéo dài phút trở lên, dùng retry không chặn (mục 3.6).

Spring Kafka có thể tạm dừng container thay vì ngủ (`ContainerPausingBackOffHandler`) để consumer vẫn `poll` (không nhận record) và không vi phạm ngưỡng; dùng khi bắt buộc chờ lâu mà vẫn cần thứ tự.

### 3.3 Ngoại lệ không thử lại

Một số lỗi thử lại bao nhiêu lần cũng không hết. `DefaultErrorHandler` mặc định coi các ngoại lệ sau là không thử lại (đi thẳng tới recoverer): `DeserializationException`, `MessageConversionException`, `ConversionException`, `MethodArgumentResolutionException`, `NoSuchMethodException`, `ClassCastException`. Bạn thêm lỗi nghiệp vụ của mình:

- `InvalidOrderException`: dữ liệu sai, sửa ở nguồn.
- `DataIntegrityViolationException` do vi phạm ràng buộc duy nhất: thường là bản trùng, có thể coi là xong.
- `IllegalArgumentException` từ kiểm tra đầu vào.

Ngược lại, nhóm nên thử lại: timeout, `TransientDataAccessException`, `CannotAcquireLockException`, HTTP 503/429 từ phụ thuộc.

Hệ quả thực tế: phân loại sai làm hỏng cả hai phía. Coi lỗi vĩnh viễn là tạm thời: partition đứng trong suốt thời gian backoff mỗi lần gặp record xấu. Coi lỗi tạm thời là vĩnh viễn: DLT đầy những record lẽ ra tự khỏi sau vài giây.

### 3.4 `DeadLetterPublishingRecoverer`

Recoverer này ghi record lỗi vào DLT bằng một `KafkaTemplate`:

1. Tên DLT mặc định **phụ thuộc phiên bản**: Spring Kafka 2.8 tới 3.2 dùng `<topic gốc>.DLT`; từ Spring Kafka 3.3 (đi kèm Spring Boot 3.4 trở lên) đổi thành `<topic gốc>-dlt`. Đã kiểm tra trong file class của các bản 2.8.11, 3.1.10, 3.2.9 (`.DLT`) và 3.3.3, 3.3.16 (`-dlt`), và chạy thử với Spring Kafka 3.3.10: record lỗi đi vào `orders.order-events.v1-dlt`. Nâng Spring Boot mà vẫn tạo topic `.DLT` thì record lỗi rơi vào một topic không ai theo dõi, hoặc lỗi nếu broker tắt tự tạo topic. Vì vậy nên khai báo tên bằng destination resolver (mục 4.1) để tên không đổi theo phiên bản thư viện.
   Partition đích mặc định **trùng số partition** gốc. Nếu DLT có ít partition hơn, việc ghi thất bại; dùng destination resolver để chọn partition khác (ví dụ `-1` để producer tự chọn).
2. Value và key gốc được giữ nguyên (dạng byte nếu deserialize lỗi).
3. Header thêm vào: `kafka_dlt-original-topic`, `kafka_dlt-original-partition`, `kafka_dlt-original-offset`, `kafka_dlt-original-timestamp`, `kafka_dlt-original-consumer-group`, `kafka_dlt-exception-fqcn`, `kafka_dlt-exception-cause-fqcn`, `kafka_dlt-exception-message`, `kafka_dlt-exception-stacktrace`. Khi lỗi do listener ném ra, `kafka_dlt-exception-fqcn` là lớp bọc `ListenerExecutionFailedException` của Spring; lớp ngoại lệ thật nằm ở `kafka_dlt-exception-cause-fqcn` (đã thấy khi chạy thử: `ListenerExecutionFailedException` và `IllegalArgumentException`).
4. Ghi xong (chờ kết quả, mặc định có timeout) mới coi là phục hồi thành công.

Sơ đồ dưới tổng hợp đường đi retry chặn tới DLT:

```flow
title: Retry chặn: thử lại tại chỗ 3 lần rồi gửi DLT và commit
actors: Listener container, InventoryListener, DefaultErrorHandler, inventory-events-dlt
Listener container -> InventoryListener: record offset 7710 (OrderPlaced ORD-901)
InventoryListener --> Listener container: ném CannotAcquireLockException | Lỗi tạm thời: lock trên dòng tồn kho.
Listener container -> DefaultErrorHandler: xử lý lỗi cho 7710 và phần còn lại của lô
DefaultErrorHandler -> Listener container: seek về 7710, chờ 1 giây | Các record sau 7710 trong partition phải chờ.
Listener container -> InventoryListener: thử lần 2, rồi lần 3 sau 2 giây, lần 4 sau 4 giây
InventoryListener --> Listener container: vẫn lỗi
DefaultErrorHandler -> inventory-events-dlt: ghi record 7710 kèm header lỗi và offset gốc | Chờ broker xác nhận; ghi lỗi thì quay lại thử tiếp, không mất record.
DefaultErrorHandler -> Listener container: phục hồi xong, commit 7711
Listener container -> InventoryListener: xử lý tiếp 7711 | Partition chỉ đứng khoảng 7 giây.
```

Hệ quả thực tế: DLT là một topic Kafka bình thường: cần được tạo với retention đủ dài (ShopNow dùng 30 ngày), cùng số partition, và **phải có người theo dõi** (mục 4.7).

### 3.5 Lỗi deserialize và poison message

Lỗi deserialize xảy ra **trong** `poll()`, trước khi Spring có record để đưa cho listener. Không có `ErrorHandlingDeserializer`:

1. `poll()` ném `RecordDeserializationException` cho record hỏng.
2. Offset không tiến qua record đó.
3. Lần `poll()` sau gặp lại đúng record đó, ném lại. Lặp vô hạn, partition đứng.

(Spring Kafka hiện đại có thể nhận diện tình huống này và gọi error handler, nhưng cách đáng tin cậy và tường minh vẫn là `ErrorHandlingDeserializer`.)

Với `ErrorHandlingDeserializer` bọc deserializer thật:

1. Deserializer thật ném lỗi; `ErrorHandlingDeserializer` bắt lại, trả value null và gắn header chứa `DeserializationException` (kèm byte gốc).
2. Container nhận record bình thường, thấy header lỗi, chuyển thẳng cho error handler.
3. `DeserializationException` là ngoại lệ không thử lại: recoverer chạy ngay, ghi **byte gốc** vào DLT.
4. Offset tiến, partition chạy tiếp.

Hệ quả thực tế: mọi consumer ở production nên bọc deserializer value (và key, nếu key không phải chuỗi đơn giản) bằng `ErrorHandlingDeserializer`. Template ghi DLT phải ghi được byte gốc (mục 4.2).

### 3.6 Retry không chặn với `@RetryableTopic`

`@RetryableTopic` tạo một chuỗi topic retry và DLT, mỗi topic có consumer riêng:

1. Record lỗi ở topic chính được ghi sang topic retry đầu tiên (ví dụ `order-events-retry-0`) kèm header thời điểm được phép xử lý lại (`retry_topic-backoff-timestamp`), rồi offset ở topic chính được commit: partition chính **đi tiếp ngay**.
2. Consumer của topic retry đọc record; nếu chưa tới thời điểm, nó **tạm dừng partition** đó (không ngủ thread) và tiếp tục khi tới giờ, nên không vi phạm `max.poll.interval.ms`.
3. Xử lý lại bằng chính phương thức listener. Lỗi tiếp thì chuyển sang topic retry kế tiếp với độ trễ lớn hơn.
4. Hết lượt: ghi vào DLT (mặc định hậu tố `-dlt`); phương thức `@DltHandler` (nếu có) được gọi.

Tên topic retry phụ thuộc chiến lược đặt hậu tố (Spring Kafka 3 mặc định đánh số `-retry-0`, `-retry-1`…; khi các lần chờ bằng nhau có thể dùng một topic `-retry` duy nhất). Topic retry được tự tạo mặc định, nên kiểm tra số partition và RF của chúng.

```flow
title: Retry không chặn: message đi qua topic retry có độ trễ rồi tới DLT
actors: notification (order-events), order-events-retry-0, order-events-retry-1, order-events-dlt
notification (order-events) -> notification (order-events): gửi email ORD-77 lỗi 503 | Nhà cung cấp email đang sự cố.
notification (order-events) -> order-events-retry-0: ghi lại ORD-77, hẹn xử lý sau 1 phút | Partition chính commit và đi tiếp ngay.
order-events-retry-0 -> order-events-retry-0: chưa tới giờ: tạm dừng partition, không ngủ thread
order-events-retry-0 -> order-events-retry-0: tới giờ: gửi email lần 2, vẫn 503
order-events-retry-0 -> order-events-retry-1: hẹn sau 10 phút
order-events-retry-1 -> order-events-retry-1: gửi lần 3: thành công | Nhà cung cấp đã hồi phục.
note order-events-dlt: nếu lần 3 vẫn lỗi: ghi vào order-events-dlt, @DltHandler cảnh báo và lưu lại
note notification (order-events): ORD-78, ORD-79 đến sau ORD-77 nhưng đã gửi email từ trước: thứ tự không còn
```

### 3.7 Retry và thứ tự

| Cách | Thứ tự theo key | Partition đứng khi lỗi | Chịu lỗi kéo dài |
|---|---|---|---|
| Retry chặn ngắn | Giữ | Vài giây | Không |
| Retry chặn + tạm dừng container | Giữ | Bằng thời gian lỗi | Có, nhưng partition đứng |
| Retry không chặn | Mất cho record lỗi | Không | Có |
| DLT ngay | Mất cho record lỗi | Không | Không cần |

Với topic cần thứ tự theo key (`order-events` cho `search-indexer`), retry không chặn chỉ an toàn khi consumer có guard phiên bản (bài [Partition và thứ tự](kafka-partitioning-ordering)): sự kiện cũ quay lại từ topic retry sẽ bị bỏ qua nếu đã có sự kiện mới hơn. Với topic không cần thứ tự (email, thông báo), retry không chặn là lựa chọn tự nhiên.

## 4. Sử dụng trong thực tế

### 4.1 Cấu hình error handler cho `inventory-service`

Trừ kho cần thứ tự theo SKU; lỗi tạm thời chủ yếu là lock và timeout database (vài giây).

```java
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

@Configuration
class KafkaErrorHandlingConfig {

    @Bean
    DefaultErrorHandler errorHandler(KafkaTemplate<Object, Object> dltTemplate) {
        var recoverer = new DeadLetterPublishingRecoverer(dltTemplate,             // tên DLT tường minh:
            (record, ex) -> new TopicPartition(record.topic() + "-dlt", record.partition()));   // không đổi khi nâng Spring Kafka

        var backOff = new ExponentialBackOffWithMaxRetries(5);   // tối đa 5 lần thử lại
        backOff.setInitialInterval(500);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(8_000);                           // tổng chờ ≈ 0,5+1+2+4+8 = 15,5 giây

        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(
            InvalidOrderException.class,
            UnknownSkuException.class);
        return handler;
    }
}
```

Spring Boot tự gắn bean `CommonErrorHandler` duy nhất vào container factory mặc định.

Điểm quyết định:

- Tổng backoff ~15 giây, xa ngưỡng `max.poll.interval.ms` 5 phút ngay cả khi mỗi lần thử mất vài giây.
- Giới hạn 5 lần: lỗi lock thường hết sau 1–2 lần; lỗi còn lại sau 15 giây nhiều khả năng là vấn đề khác, nên cách ly thay vì giữ partition.
- `InvalidOrderException`, `UnknownSkuException` vào DLT ngay: thử lại không làm dữ liệu đúng lên.
- Tên DLT khai báo trong resolver thay vì dựa vào mặc định, vì mặc định đã đổi từ `.DLT` sang `-dlt` ở Spring Kafka 3.3; chọn `-dlt` cho trùng với mặc định hiện tại.
- DLT cùng số partition: tạo `inventory-events-dlt` với 12 partition (bằng topic gốc) bằng một bean `NewTopic`.

Kiểm chứng: test tích hợp với listener ném lỗi có kiểm soát, khẳng định record xuất hiện trong DLT với header `kafka_dlt-exception-cause-fqcn` đúng và offset gốc đúng; đếm số lần listener được gọi bằng 6.

### 4.2 Poison message: `ErrorHandlingDeserializer` và template ghi byte

```yaml
spring:
  kafka:
    consumer:
      key-deserializer: org.apache.kafka.common.serialization.StringDeserializer
      value-deserializer: org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
      properties:
        spring.deserializer.value.delegate.class: org.springframework.kafka.support.serializer.JsonDeserializer
        spring.json.value.default.type: com.shopnow.inventory.events.OrderPlaced
        spring.json.use.type.headers: false
```

Record hỏng tới recoverer với value là byte gốc, còn record lỗi nghiệp vụ có value là object. Dùng recoverer với nhiều template theo kiểu value:

```java
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.kafka.core.KafkaOperations;

@Bean
DeadLetterPublishingRecoverer recoverer(KafkaTemplate<String, byte[]> bytesTemplate,
                                        KafkaTemplate<String, Object> jsonTemplate) {
    Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
    templates.put(byte[].class, bytesTemplate);    // poison message: ghi nguyên byte
    templates.put(Object.class, jsonTemplate);     // lỗi nghiệp vụ: ghi lại JSON
    return new DeadLetterPublishingRecoverer(templates);
}
```

Điểm quyết định: ghi **nguyên byte** để người điều tra thấy đúng thứ producer đã gửi, kể cả khi nó không phải JSON hợp lệ. Thứ tự trong map quan trọng: kiểu cụ thể (`byte[]`) trước kiểu chung.

Kiểm chứng: gửi chuỗi `{"orderId": ` (JSON cụt) vào topic trong test; khẳng định listener không được gọi, DLT nhận đúng chuỗi đó, và record hợp lệ phía sau vẫn được xử lý.

### 4.3 `@RetryableTopic` cho gửi email

Nhà cung cấp email có thể sự cố hàng chục phút; email không cần thứ tự.

```java
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.DltHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.TopicSuffixingStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.retry.annotation.Backoff;
import org.springframework.stereotype.Component;

@Component
class ConfirmationEmailListener {
    private final EmailService email;
    private final FailedNotificationStore failed;

    ConfirmationEmailListener(EmailService email, FailedNotificationStore failed) {
        this.email = email;
        this.failed = failed;
    }

    @RetryableTopic(
        attempts = "5",                                         // 1 lần chính + 4 lần retry
        backoff = @Backoff(delay = 60_000, multiplier = 3.0, maxDelay = 3_600_000),
        topicSuffixingStrategy = TopicSuffixingStrategy.SUFFIX_WITH_INDEX_VALUE,
        include = {EmailProviderUnavailableException.class, java.net.SocketTimeoutException.class},
        numPartitions = "12", replicationFactor = "3")
    @KafkaListener(topics = "order-events", groupId = "notification-email")
    void on(OrderPlaced event) {
        email.sendConfirmationOnce(event.orderId(), event.customerId());
    }

    @DltHandler
    void dlt(ConsumerRecord<String, OrderPlaced> record,
             @Header(KafkaHeaders.EXCEPTION_MESSAGE) String error) {
        failed.save(record.key(), record.value(), error);       // lưu để gửi thủ công hoặc bù
    }
}
```

Điểm quyết định:

- Độ trễ 1, 3, 9, 27 phút (giới hạn 60 phút): tổng hơn 40 phút, đủ để vượt qua đa số sự cố nhà cung cấp.
- `include`: chỉ thử lại lỗi tạm thời; lỗi khác (địa chỉ email không hợp lệ) đi thẳng DLT.
- `numPartitions`, `replicationFactor`: topic retry tự tạo phải an toàn như topic chính.
- `sendConfirmationOnce`: một email có thể đã được gửi trước khi lỗi xảy ra (timeout phía nhận nhưng thực ra đã gửi); khoá idempotent theo `orderId` chặn email thứ hai.

### 4.4 Xử lý DLT: cảnh báo, phân loại, lưu vết

Với DLT của `DefaultErrorHandler` (không có `@DltHandler`), ShopNow chạy một consumer riêng cho mọi DLT:

```java
@KafkaListener(topicPattern = ".*-dlt", groupId = "dlt-monitor")
void onDeadLetter(ConsumerRecord<String, byte[]> r,
                  @Header(KafkaHeaders.DLT_ORIGINAL_TOPIC) String originalTopic,
                  @Header(KafkaHeaders.DLT_ORIGINAL_OFFSET) byte[] originalOffset,
                  @Header(KafkaHeaders.DLT_EXCEPTION_FQCN) String exceptionFqcn,
                  @Header(name = KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN, required = false) String causeFqcn) {
    // Lỗi do listener ném ra bị bọc trong ListenerExecutionFailedException: lấy lớp gốc từ header cause
    String exception = exceptionFqcn.endsWith("ListenerExecutionFailedException") && causeFqcn != null
            ? causeFqcn : exceptionFqcn;
    meters.counter("kafka.dlt.records", "topic", originalTopic, "exception", exception).increment();
    deadLetters.save(DeadLetter.from(r, originalTopic, originalOffset, exception));   // bảng tra cứu
}
```

Điểm quyết định: lưu vào bảng `dead_letters` (topic gốc, partition, offset, key, ngoại lệ, thời điểm, trạng thái xử lý) để đội vận hành tìm kiếm, gán người xử lý, đánh dấu đã phát lại; DLT trên Kafka vẫn giữ bản gốc. Metric theo `exception` cho phép cảnh báo khác nhau: `DeserializationException` tăng là producer có vấn đề, `InvalidOrderException` tăng là dữ liệu nghiệp vụ có vấn đề.

### 4.5 Phát lại từ DLT

Sau khi sửa lỗi gốc, phát lại có chọn lọc thay vì reset offset cả group:

```java
import java.util.List;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;

class DeadLetterReplayer {
    private final KafkaTemplate<String, byte[]> template;
    private final DeadLetterRepository repo;

    DeadLetterReplayer(KafkaTemplate<String, byte[]> template, DeadLetterRepository repo) {
        this.template = template;
        this.repo = repo;
    }

    void replay(List<Long> deadLetterIds) {
        for (DeadLetter d : repo.findAllById(deadLetterIds)) {
            var record = new ProducerRecord<>(d.originalTopic(), d.key(), d.payload());
            record.headers().add(new RecordHeader("x-replayed-from-dlt", d.idBytes()));
            template.send(record).join();          // chờ từng record: công cụ thủ công, số lượng nhỏ
            repo.markReplayed(d.id());
        }
    }
}
```

Điểm quyết định:

- Ghi lại vào **topic gốc** với **key gốc**: record vào đúng partition, đi qua đúng consumer đã sửa.
- Header `x-replayed-from-dlt`: consumer có thể ghi log riêng; nếu record lỗi lần nữa, nó lại vào DLT với lịch sử rõ ràng.
- Chú ý thứ tự: record phát lại nằm **sau** các record mới hơn của cùng key; consumer cần guard phiên bản nếu thứ tự quan trọng.
- Chỉ phát lại những record đã hiểu nguyên nhân; phát lại hàng loạt mù quáng có thể đưa poison message quay lại.

### 4.6 Bảng phân loại ngoại lệ dùng chung

ShopNow giữ một bảng phân loại trong thư viện dùng chung, để các service không tự quyết theo cảm tính:

| Ngoại lệ | Loại | Chính sách |
|---|---|---|
| `DeserializationException`, `MessageConversionException` | Vĩnh viễn (producer sai) | DLT ngay, cảnh báo đội producer |
| `ConstraintViolationException`, lỗi validate | Vĩnh viễn (dữ liệu sai) | DLT ngay |
| `DuplicateKeyException` khi ghi bảng đã xử lý | Bản trùng | Coi là xong, không DLT |
| `CannotAcquireLockException`, `QueryTimeoutException` | Tạm thời ngắn | Retry chặn, backoff ngắn |
| HTTP 429, 503, timeout tới đối tác | Tạm thời dài | Retry không chặn hoặc pause partition |
| `OptimisticLockingFailureException` | Tạm thời | Retry chặn |
| Lỗi không xác định | Chưa rõ | Retry chặn có giới hạn rồi DLT |

Lỗi "bản trùng" coi là xong được cấu hình bằng cách bắt trong listener (trả về bình thường) thay vì để error handler xử lý.

### 4.7 Giám sát DLT

DLT không ai nhìn là nơi dữ liệu chết dần. Tối thiểu:

- Cảnh báo khi **bất kỳ** record nào vào DLT của topic tài chính (`payment-events-dlt`); cảnh báo theo tỉ lệ cho topic khác.
- Bảng điều khiển: số record vào DLT theo giờ, theo topic gốc, theo loại ngoại lệ; số record chưa xử lý trong bảng `dead_letters` và tuổi lâu nhất.
- Retention DLT đủ dài (30 ngày) và có người sở hữu trong lịch trực.
- Mỗi tuần xem lại DLT trong buổi họp vận hành; record nằm quá 7 ngày phải có quyết định (phát lại, bỏ, sửa dữ liệu nguồn).

Kiểm chứng: lag của group `dlt-monitor` luôn gần 0; nếu tăng, chính công cụ giám sát đang có vấn đề.

### 4.8 Tạm dừng consumer khi phụ thuộc chung sự cố

Khi PostgreSQL của `inventory-service` chuyển đổi dự phòng (failover mất 1–2 phút), **mọi** record đều lỗi. Retry chặn với tổng backoff 15 giây không đủ; mỗi record lần lượt hết lượt và vào DLT, chỉ trong 2 phút DLT nhận hàng nghìn record hoàn toàn hợp lệ. Cách đúng là dừng đọc cho tới khi database trở lại, rồi đọc tiếp từ đúng chỗ dừng.

```java
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

@Configuration
class InventoryConsumerBreaker {

    @Bean
    CircuitBreaker inventoryDbBreaker(CircuitBreakerRegistry registry,
                                      KafkaListenerEndpointRegistry listeners) {
        CircuitBreaker cb = registry.circuitBreaker("inventory-db");
        cb.getEventPublisher().onStateTransition(e -> {
            var container = listeners.getListenerContainer("inventory-listener");
            if (container == null) return;
            switch (e.getStateTransition().getToState()) {
                case OPEN -> container.pause();                      // ngừng nhận record mới
                case HALF_OPEN, CLOSED -> container.resume();        // thử lại khi breaker cho phép
                default -> { }
            }
        });
        return cb;
    }
}
```

Listener gắn `id = "inventory-listener"` và gọi database qua `inventoryDbBreaker.executeSupplier(...)`. Khi breaker mở (ví dụ 50% lời gọi lỗi trong 20 lời gọi gần nhất), container tạm dừng: consumer vẫn gọi `poll()` (nên không bị loại khỏi group) nhưng không nhận record; khi breaker chuyển sang nửa mở sau `waitDurationInOpenState` (30 giây), container tiếp tục, vài record đầu là phép thử.

Điểm quyết định:

- `pause()` có hiệu lực ở lần poll kế tiếp; các record đã nhận trong lô hiện tại vẫn đi qua error handler, nên vẫn giữ backoff ngắn và DLT làm lưới an toàn.
- Record lỗi trong lúc breaker mở ném `CallNotPermittedException`; xếp nó vào nhóm thử lại (không phải DLT) để nó được xử lý lại sau khi resume.
- Thứ tự theo key được giữ nguyên, vì không record nào bị chuyển đi đâu.

Kiểm chứng: trên staging, dừng PostgreSQL 2 phút trong lúc gửi tải đều; khẳng định DLT không nhận record nào, lag tăng rồi giảm về 0 sau khi database trở lại, metric trạng thái breaker có đúng một chu kỳ OPEN → HALF_OPEN → CLOSED.

## 5. Bẫy thường gặp và sự cố

### 5.1 Poison message chặn partition hàng giờ

- **Triệu chứng:** một partition có lag tăng đều trong khi các partition khác bình thường; log lặp lại cùng một lỗi deserialize với cùng offset hàng triệu lần; CPU consumer cao.
- **Nguyên nhân gốc:** không có `ErrorHandlingDeserializer`; record hỏng làm `poll` lỗi mãi ở cùng offset.
- **Khắc phục ngay:** bỏ qua record bằng reset offset của đúng partition: `--reset-offsets --to-offset <offset+1> --topic inventory-events:5` (sau khi dừng group); lưu lại nội dung record bằng console consumer trước khi bỏ.
- **Phòng ngừa:** `ErrorHandlingDeserializer` cho mọi consumer; DLT nhận byte gốc; cảnh báo khi một partition không tiến trong N phút.

### 5.2 Bỏ qua record sau 10 lần thử nhanh: mất dữ liệu

- **Triệu chứng:** sau sự cố nhà cung cấp email 20 phút, hàng nghìn khách không nhận email; log có `Backoff FixedBackOff{interval=0, ...} exhausted for ...`.
- **Nguyên nhân gốc:** dùng error handler mặc định: 10 lần thử không chờ trong vài mili giây, rồi chỉ log và đi tiếp.
- **Khắc phục ngay:** tìm các record bị bỏ qua từ log (topic, partition, offset), đọc lại và xử lý bù.
- **Phòng ngừa:** luôn cấu hình backoff và `DeadLetterPublishingRecoverer`; lỗi tạm thời kéo dài dùng retry không chặn.

### 5.3 DLT không ai theo dõi

- **Triệu chứng:** kiểm tra định kỳ phát hiện hàng chục nghìn record trong DLT, có record từ nhiều tháng trước; một phần đã quá retention và mất hẳn.
- **Nguyên nhân gốc:** DLT được cấu hình như "chốt an toàn" nhưng không có cảnh báo, không có người sở hữu.
- **Khắc phục ngay:** phân loại theo ngoại lệ, phát lại phần lỗi tạm thời, xử lý phần dữ liệu sai cùng đội nghiệp vụ.
- **Phòng ngừa:** consumer giám sát DLT, cảnh báo, buổi xem lại hằng tuần (mục 4.4, 4.7).

### 5.4 Nuốt ngoại lệ trong listener

- **Triệu chứng:** không có lỗi trong log, không có gì trong DLT, nhưng một số đơn không được trừ kho.
- **Nguyên nhân gốc:** `try { ... } catch (Exception e) { log.warn(...) }` trong listener; error handler không bao giờ được gọi, offset tiến như thể đã xong.
- **Khắc phục ngay:** đối soát và xử lý bù.
- **Phòng ngừa:** chỉ bắt ngoại lệ mà bạn **chủ động** coi là xong (bản trùng); còn lại để ném ra; review code chú ý `catch` rộng trong listener.

### 5.5 Backoff dài gây rebalance

- **Triệu chứng:** sau khi đổi backoff thành "thử lại mỗi phút, 10 lần", group rebalance liên tục mỗi khi có lỗi; record lỗi bị xử lý lại bởi consumer khác từ đầu chu kỳ thử.
- **Nguyên nhân gốc:** thread container ngủ tổng 10 phút, vượt `max.poll.interval.ms`.
- **Khắc phục ngay:** rút backoff tổng xuống dưới vài chục giây.
- **Phòng ngừa:** lỗi cần chờ lâu dùng `@RetryableTopic` hoặc tạm dừng container; test kiểm tra tổng backoff < ngưỡng.

### 5.6 DLT có ít partition hơn topic gốc

- **Triệu chứng:** recoverer lỗi `Partition 11 of topic inventory-events-dlt ... not present in metadata`; error handler thử lại mãi, partition 11 đứng.
- **Nguyên nhân gốc:** DLT được tạo tự động với 1 partition; recoverer mặc định ghi vào cùng số partition gốc.
- **Khắc phục ngay:** tăng partition của DLT bằng số partition gốc.
- **Phòng ngừa:** tạo DLT bằng `NewTopic` cùng số partition; hoặc destination resolver dùng partition `-1`.

:::pitfall Retry một thao tác có tác dụng phụ mà không idempotent
Listener gửi email rồi mới ghi database; ghi database lỗi, error handler thử lại cả listener, email được gửi thêm lần nữa ở mỗi lần thử. Retry chỉ an toàn khi mọi bước trong listener idempotent, hoặc khi bước có tác dụng phụ ra ngoài được bảo vệ bằng khoá đã xử lý.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Chính sách | Thứ tự | Partition đứng | Độ trễ record lỗi | Hạ tầng thêm | Hợp với |
|---|---|---|---|---|---|
| Error handler mặc định | Giữ | Rất ngắn | Thấp | Không | Không nên dùng ở production |
| Retry chặn + DLT | Giữ | Bằng tổng backoff | Thấp | DLT | Lỗi tạm thời ngắn, cần thứ tự |
| Retry không chặn + DLT | Mất cho record lỗi | Không | Phút tới giờ | Topic retry, DLT | Lỗi phụ thuộc ngoài kéo dài |
| Pause partition chờ phụ thuộc | Giữ | Bằng thời gian sự cố | Theo sự cố | Code điều khiển | Thứ tự bắt buộc, phụ thuộc chung bị sự cố |
| DLT ngay, không retry | Mất cho record lỗi | Không | Chờ người xử lý | DLT | Lỗi vĩnh viễn |

Khi **mọi** record cùng lỗi vì một phụ thuộc chung đang sự cố (database chết), retry không chặn chỉ chuyển toàn bộ lưu lượng sang topic retry rồi DLT; khi đó tạm dừng consumer (pause container hoặc circuit breaker) đúng hơn. Retry không chặn hợp với lỗi rải rác, không phải sự cố toàn phần.

## 7. Góc phỏng vấn

:::interview "Xử lý lỗi consumer trong Spring Kafka: retry, dead letter topic, poison message."
`DefaultErrorHandler` thử lại bằng cách seek về record lỗi và chờ theo `BackOff`; hết lượt thì gọi recoverer; mặc định là 10 lần không chờ rồi log và bỏ qua, nên production phải cấu hình backoff và `DeadLetterPublishingRecoverer` ghi record vào DLT (mặc định `<topic>-dlt` từ Spring Kafka 3.3, `<topic>.DLT` ở bản cũ hơn; nên đặt tên tường minh) cùng header lỗi và offset gốc. Phân loại ngoại lệ: lỗi vĩnh viễn (deserialize, validate) đi thẳng DLT. Poison message bị lỗi ngay trong `poll`; bọc deserializer bằng `ErrorHandlingDeserializer` để lỗi tới error handler và byte gốc vào DLT, không chặn partition. DLT cần retention dài, cảnh báo, người sở hữu và công cụ phát lại về topic gốc.
:::

:::interview "Retry chặn và retry không chặn khác nhau thế nào? Ảnh hưởng tới thứ tự ra sao?"
Retry chặn thử lại tại chỗ, các record sau trong partition chờ: giữ thứ tự nhưng partition đứng trong suốt thời gian backoff, và tổng backoff phải nhỏ hơn `max.poll.interval.ms` vì thread container ngủ. Retry không chặn (`@RetryableTopic`) chuyển record lỗi sang topic retry có độ trễ, commit và đi tiếp; consumer topic retry tạm dừng partition tới giờ nên chịu được độ trễ dài; nhưng record lỗi được xử lý sau các record đến sau nó, mất thứ tự theo key. Dùng retry không chặn cho topic không cần thứ tự hoặc consumer có guard phiên bản; khi phụ thuộc chung sự cố toàn phần, tạm dừng consumer thay vì đẩy mọi thứ sang retry.
:::

## Key takeaways

- Mỗi record lỗi phải có đích rõ ràng: thử lại có giới hạn, hoặc DLT có người theo dõi; không bao giờ bỏ qua âm thầm.
- Error handler mặc định (10 lần không chờ rồi bỏ qua) không phù hợp production: cấu hình backoff, recoverer và ngoại lệ không thử lại.
- Bọc deserializer bằng `ErrorHandlingDeserializer` để poison message không chặn partition.
- Retry chặn giữ thứ tự nhưng bị giới hạn bởi `max.poll.interval.ms`; retry không chặn chịu lỗi dài nhưng mất thứ tự.
- DLT cần cùng số partition, retention dài, cảnh báo, và công cụ phát lại về topic gốc với key gốc.
