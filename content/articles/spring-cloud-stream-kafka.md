---
id: art-spring-cloud-stream-kafka
slug: spring-cloud-stream-kafka
title: "Spring Cloud Stream với Kafka: binding theo hàm, StreamBridge, group, key và DLQ"
summary: "Viết consumer và producer Kafka bằng Spring Cloud Stream: Supplier, Function, Consumer và quy ước tên binding, destination và group, StreamBridge, key và serializer của binder, retry và DLQ, so sánh với Spring Kafka."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [kafka, spring-cloud-stream, spring, binder, dead-letter-queue, streambridge]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-53, q-kafka-54]
relatedArticles: [spring-kafka-basics, kafka-error-handling]
---

Spring Kafka cho bạn `KafkaTemplate` và `@KafkaListener`: bạn làm việc trực tiếp với khái niệm của Kafka. **Spring Cloud Stream** đi xa hơn một bước: bạn chỉ viết các hàm Java (`Function<OrderPlaced, PaymentRequested>`), còn việc hàm đọc từ đâu, ghi vào đâu, chuyển đổi JSON thế nào, thử lại ra sao do cấu hình và **binder** quyết định. Cách này gọn, nhưng giấu đi những chi tiết mà người quen Spring Kafka hay giả định là có sẵn: key của record đầu vào không tự đi sang record đầu ra, binding thiếu `group` không phải là consumer group bình thường, và serializer của key mặc định là byte. Bài này đi qua mô hình của Spring Cloud Stream với Kafka, kèm các hành vi đã chạy thử trên Spring Cloud Stream 4.3.0 (Spring Boot 3.5.7) với broker Kafka 4.1.1.

## 1. Tổng quan: Spring Cloud Stream là gì và khi nào dùng

Mục này trả lời: Spring Cloud Stream giải quyết vấn đề gì, nó khác Spring Kafka ở đâu, và khi nào nên chọn cái nào.

### 1.1 Vấn đề cần giải quyết

Một số service mới của **ShopNow** được viết bằng Spring Cloud Stream vì code ngắn hơn. Sau vài tuần, đội gặp những vấn đề mà code không cho thấy:

- **Sự kiện của một đơn bị đảo thứ tự ở service phía sau.** `payment-service` đọc `OrderPlaced` (key là `orderId`) và trả `PaymentRequested`; record đầu ra **không có key**, rơi vào partition bất kỳ.
- **Audit service đọc lại từ đầu sau mỗi lần deploy** (hoặc bỏ sót sự kiện): binding không khai báo `group`, mỗi lần khởi động là một group ẩn danh mới.
- **Gửi lỗi với key kiểu chuỗi.** Code đặt key `"5001"` qua header, gửi thất bại với `SerializationException`.
- **Không biết record lỗi đi đâu.** Bật `enableDlq` rồi đi tìm topic `orders.order-placed.v1.DLT` không thấy; topic thật có tên khác.
- **Hàm bị gọi nhiều lần cho cùng một record lỗi**, và gọi API thanh toán ba lần.
- **Không rõ cấu hình đặt ở đâu**: thuộc tính chung (`spring.cloud.stream.bindings.*`) và thuộc tính riêng của Kafka (`spring.cloud.stream.kafka.bindings.*`) lẫn lộn.

### 1.2 Spring Cloud Stream là gì

**Spring Cloud Stream** là framework của Spring để viết ứng dụng hướng sự kiện, tách code xử lý khỏi broker cụ thể. Các khái niệm:

| Khái niệm | Ý nghĩa |
|---|---|
| **Binder** | Cài đặt cho một broker (Kafka, RabbitMQ, ...): tạo producer/consumer thật |
| **Binding** | Cầu nối giữa một hàm và một đích trên broker; mỗi đầu vào/ra của hàm là một binding |
| **Destination** | Tên đích trên broker; với Kafka là **topic** |
| **Group** | Nhóm consumer; với Kafka là **consumer group** |
| **Mô hình hàm** | `Supplier` (nguồn), `Function` (xử lý: vào và ra), `Consumer` (đích) khai báo là bean |
| **StreamBridge** | Gửi message tới một binding từ code bất kỳ (ví dụ trong REST controller) |
| **Message converter** | Chuyển payload thành byte và ngược lại theo `contentType` (mặc định JSON) |

Binder Kafka (`spring-cloud-stream-binder-kafka`) được xây trên **Spring Kafka**: bên dưới vẫn là `KafkaTemplate`, listener container, `DefaultErrorHandler`.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một nhà máy có các trạm làm việc và hệ thống ống chuyển hàng. Công nhân ở mỗi trạm (hàm) chỉ biết "nhận một chi tiết từ khay vào, gắn thêm một bộ phận, đặt vào khay ra". Khay vào nối với ống nào, khay ra đổ vào ống nào (binding, destination) do kỹ sư nhà máy cấu hình trên bảng điều khiển (application properties). Đổi từ ống khí nén sang băng chuyền (đổi binder) không cần dạy lại công nhân. Nhưng nếu nhãn dán trên chi tiết (key) không được chép sang chi tiết mới ở khay ra, trạm sau sẽ không biết chi tiết này thuộc đơn hàng nào.

Phép so sánh đúng ở chỗ: code xử lý không biết về broker. Nó thiếu một điểm: với Kafka, những gì "nằm ngoài payload" (key, partition, header) lại quyết định thứ tự và định tuyến, nên vẫn phải hiểu Kafka.

**Vị trí trong hệ thống.**

```text
 order-service                        payment-service (Spring Cloud Stream)
 ┌──────────────┐                    ┌──────────────────────────────────────────────────────┐
 │ StreamBridge  │──orders-out-0──▶   │ binding requestPayment-in-0                           │
 │ .send(...)    │  topic             │   destination=orders.order-placed.v1, group=payment    │
 └──────────────┘  orders.order-      │        │ Kafka binder: consumer group "payment"         │
                   placed.v1          │        ▼                                               │
                                      │ Function<OrderPlaced, PaymentRequested> requestPayment │
                                      │        │                                               │
                                      │        ▼ binding requestPayment-out-0                  │
                                      │   destination=payments.payment-requested.v1            │
                                      │ Lỗi: thử 3 lần (maxAttempts) → DLQ error.<topic>.<group>│
                                      └──────────────────────────────────────────────────────┘
```

### 1.3 Dùng để làm gì

- **Viết xử lý sự kiện dạng hàm** ngắn gọn, dễ unit test (một `Function` là một hàm Java thuần).
- **Chuẩn hoá cấu hình** đọc/ghi, chuyển đổi JSON, retry, DLQ qua properties.
- **Dựng pipeline** nhiều bước bằng cách nối hàm (`requestPayment|enrich`).
- **Đổi broker** (Kafka sang RabbitMQ) mà ít sửa code nhất (trong thực tế hiếm khi cần).

### 1.4 Spring Cloud Stream hay Spring Kafka

| Tiêu chí | Spring Kafka | Spring Cloud Stream (binder Kafka) |
|---|---|---|
| Mức trừu tượng | Khái niệm Kafka trực tiếp | Hàm + binding |
| Lượng code | Nhiều hơn | Ít hơn |
| Kiểm soát key, partition, header, offset | Trực tiếp | Qua header của `Message` và thuộc tính binder |
| Retry và DLQ | `DefaultErrorHandler`, `DeadLetterPublishingRecoverer` | `maxAttempts`, `enableDlq` (mặc định khác) |
| Tài liệu và ví dụ cộng đồng | Nhiều | Ít hơn |
| Đổi broker | Không | Có (lý thuyết) |

**Khi nào không dùng Spring Cloud Stream:** cần kiểm soát chi tiết của Kafka (transaction, seek theo thời gian, xử lý theo lô với commit thủ công, nhiều cấu hình listener khác nhau); đội đã quen Spring Kafka và không có kế hoạch đổi broker. **Khi nào hợp:** nhiều service xử lý đơn giản dạng "đọc, biến đổi, ghi", đội muốn cấu hình đồng nhất bằng properties.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Kafka cơ bản](spring-kafka-basics), [Cấu trúc record](kafka-record-anatomy).

- **Mục 2**: thuật ngữ và mô hình tư duy "hàm không biết Kafka, cấu hình biết".
- **Mục 3**: mô hình hàm và quy ước tên binding, destination và group, chuyển đổi message, key và serializer của binder, StreamBridge, retry và DLQ, hai tầng cấu hình.
- **Mục 4**: cấu hình payment-service, gửi từ order-service bằng StreamBridge, giữ key ở đầu ra, DLQ và đọc header lỗi, unit test và test tích hợp, quan sát.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Tên binding** | `<tên hàm>-in-<chỉ số>` và `<tên hàm>-out-<chỉ số>` | `requestPayment-in-0` |
| **spring.cloud.function.definition** | Hàm nào được bind (khi có nhiều bean hàm) | `requestPayment;auditPayment` |
| **destination** | Topic Kafka của binding | `orders.order-placed.v1` |
| **group** | Consumer group; thiếu thì là group ẩn danh | `payment` |
| **Group ẩn danh** | Group `anonymous.<uuid>` sinh mỗi lần khởi động | `anonymous.3543b54f-...` |
| **contentType** | Kiểu nội dung, quyết định converter; header của record | `application/json` |
| **maxAttempts** | Số lần gọi hàm tối đa cho một message (gồm lần đầu) | Mặc định 3 |
| **enableDlq** | Binder Kafka gửi message lỗi vào DLQ sau hết lượt | `error.<destination>.<group>` |
| **KafkaHeaders.KEY** | Header đặt key cho record gửi đi | `kafka_messageKey` |
| **KafkaHeaders.RECEIVED_KEY** | Header chứa key của record nhận được | `kafka_receivedMessageKey` |
| **Binder properties** | Thuộc tính chung của binder Kafka | `spring.cloud.stream.kafka.binder.*` |

**Mô hình tư duy: hàm chỉ thấy payload; mọi thứ của Kafka nằm ở header và cấu hình.**

```text
 Record Kafka vào:  key=5001, value={"orderId":5001,...}, header contentType=application/json
        │ binder: deserialize theo contentType, key → header kafka_receivedMessageKey
        ▼
 Function<OrderPlaced, PaymentRequested>  ← chỉ thấy OrderPlaced (payload)
        │ trả PaymentRequested (payload)
        ▼ binder: serialize JSON; key = ? (không có header KafkaHeaders.KEY → null)
 Record Kafka ra:   key=null, value={"orderId":5001,...}

 Muốn giữ key / đặt partition / đọc header → làm việc với Message<T> thay vì T,
 hoặc cấu hình biểu thức key ở binder
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: mô hình hàm, destination và group, chuyển đổi message, key và serializer, StreamBridge, retry và DLQ, và hai tầng cấu hình.

### 3.1 Mô hình hàm và quy ước tên binding

Spring Cloud Stream tìm các bean kiểu `java.util.function.Supplier`, `Function`, `Consumer` và tạo binding cho chúng:

| Bean | Binding được tạo | Vai trò |
|---|---|---|
| `Supplier<T> tên()` | `tên-out-0` | Nguồn: framework gọi định kỳ (mặc định mỗi giây) hoặc bạn dùng `Supplier<Flux<T>>` |
| `Function<A, B> tên()` | `tên-in-0`, `tên-out-0` | Xử lý: đọc A, trả B |
| `Consumer<T> tên()` | `tên-in-0` | Đích: đọc T, không ghi gì |

Khi có nhiều bean hàm, liệt kê hàm cần bind trong `spring.cloud.function.definition`, cách nhau bằng `;`. Nối hàm bằng `|` (ví dụ `validate|requestPayment`) tạo một hàm ghép với binding `validate|requestPayment-in-0`... (tên binding chứa cả chuỗi; thường đặt bí danh bằng `spring.cloud.stream.function.bindings`).

Đã chạy thử với ba hàm: `requestPayment` (`Function<OrderPlaced, PaymentRequested>`), `requestPaymentKeyed` (`Function<Message<OrderPlaced>, Message<PaymentRequested>>`) và `auditPayment` (`Consumer<PaymentRequested>`), cùng `spring.cloud.function.definition=requestPayment;requestPaymentKeyed;auditPayment`.

Hàm là hàm Java thuần nên unit test bằng cách gọi `apply()` trực tiếp, không cần broker.

**Hệ quả thực tế:** đặt tên hàm có nghĩa vì nó thành tên binding trong cấu hình; liệt kê rõ hàm cần bind.

### 3.2 Destination và group

Mỗi binding có `destination` (topic) và với binding vào, `group` (consumer group):

```properties
spring.cloud.stream.bindings.requestPayment-in-0.destination=orders.order-placed.v1
spring.cloud.stream.bindings.requestPayment-in-0.group=payment
spring.cloud.stream.bindings.requestPayment-out-0.destination=payments.payment-requested.v1
```

Thiếu `destination`, binder dùng tên binding làm tên topic (`requestPayment-in-0`): gần như không bao giờ là điều bạn muốn.

Thiếu `group`, binder tạo **group ẩn danh** `anonymous.<uuid>` mỗi lần khởi động. Đã thấy: `auditPayment-in-0` không khai báo group, danh sách consumer group có `anonymous.3543b54f-1c4f-4c04-a84e-8fee279dbcbe` bên cạnh `payment` và `payment-keyed`. Hệ quả:

- Mỗi instance có group riêng, nên **mọi instance đều nhận mọi record** (giống pub/sub), không chia việc.
- Mỗi lần khởi động là group mới, offset không được giữ: theo mặc định của binder, group ẩn danh bắt đầu đọc từ **cuối** (`latest`), nên sự kiện ghi trong lúc service tắt bị bỏ qua. (Trong thử nghiệm, binder được cấu hình `auto.offset.reset=earliest` chung cho mọi consumer, nên audit vẫn đọc được record đã gửi trước.)
- Group cũ tồn tại trên broker tới khi offset hết hạn.

Group ẩn danh chỉ hợp với trường hợp mỗi instance cần nghe mọi sự kiện và không cần nhớ tiến độ (ví dụ làm mới cache cục bộ).

**Hệ quả thực tế:** luôn khai báo `destination` và `group` cho mọi binding vào của service xử lý nghiệp vụ.

### 3.3 Chuyển đổi message và contentType

Binder chuyển payload theo `contentType` (mặc định `application/json`): object Java thành JSON khi gửi, JSON thành kiểu tham số của hàm khi nhận (dùng Jackson của ứng dụng). Header `contentType` được ghi vào record. Đã thấy trên topic `orders.order-placed.v1`: value `{"orderId":5001,"customerId":901,"totalVnd":450000}`, header `contentType=application/json`, cùng header `target-protocol=kafka` và `spring_json_header_types`.

Khác với `JsonDeserializer` của Spring Kafka, cách này **không** dựa vào header kiểu Java (`__TypeId__`): kiểu đích lấy từ chữ ký của hàm. Nhờ đó, đổi package của class sự kiện ở producer không làm hỏng consumer (sự cố "consumer chết hàng loạt" ở bài [Spring Kafka cơ bản](spring-kafka-basics), mục 5.2, không xảy ra ở đây).

Mặc định, binder Kafka dùng `ByteArraySerializer`/`ByteArrayDeserializer` cho value ở tầng Kafka và để message converter lo phần chuyển đổi; có thể chuyển sang serializer gốc của Kafka (`useNativeEncoding`/`useNativeDecoding`) khi dùng Avro với schema registry.

**Hệ quả thực tế:** kiểu tham số của hàm quyết định cách đọc JSON; record không phải JSON gửi tới hàm nhận object sẽ lỗi chuyển đổi (và đi theo luồng lỗi ở mục 3.6).

### 3.4 Key và serializer của binder

Đây là chỗ khác biệt lớn nhất với Spring Kafka.

**Key của record đầu ra.** Với hàm trả object thường (`Function<A, B>`), binder **không** chép key của record đầu vào sang record đầu ra. Đã thử: `requestPayment` nhận record key `5001`, record đầu ra có `key=null`, nên rơi vào partition theo partitioner sticky, mất thứ tự theo đơn. Hàm `requestPaymentKeyed` trả `Message<PaymentRequested>` với header `KafkaHeaders.KEY` thì record đầu ra có key `5001` và `5002` như mong muốn.

Hai cách giữ key:

1. Làm việc với `Message<T>`: đọc key nhận được từ header `KafkaHeaders.RECEIVED_KEY`, đặt `KafkaHeaders.KEY` cho message trả về (mục 4.3).
2. Cấu hình biểu thức key cho binding ra: `spring.cloud.stream.kafka.bindings.<binding>.producer.message-key-expression` (SpEL trên message gửi đi). Đã thử: `headers['kafka_receivedMessageKey']` cho record đầu ra key `5001` với chính hàm `requestPayment` trả object thường, vì header của message vào được chuyển sang message ra. Biểu thức trên payload (`payload.orderId`) thì lỗi `EL1008E: Property or field 'orderId' cannot be found on object of type 'byte[]'`: lúc binder tính biểu thức, payload đã được chuyển thành JSON dạng byte.

**Serializer của key.** Binder Kafka mặc định dùng `ByteArraySerializer` cho key. Đã thử đặt `KafkaHeaders.KEY` là chuỗi `"5001"`: gửi thất bại với `SerializationException: Can't convert key of class java.lang.String to class org.apache.kafka.common.serialization.ByteArraySerializer specified in key.serializer`. Sửa bằng cách đặt key dạng `byte[]`, hoặc cấu hình binder dùng `StringSerializer` cho key.

Và một chi tiết tiếp theo, cũng đã gặp khi chạy thử: nếu chỉ đổi **serializer** của producer sang `StringSerializer` mà để **deserializer** của consumer là mặc định (`ByteArrayDeserializer`), việc gửi record lỗi vào DLQ thất bại với `ClassCastException: class [B cannot be cast to class java.lang.String`, vì DLQ gửi lại key nhận được (dạng `byte[]`) bằng serializer `String`. Phải đổi cả hai cho đồng bộ:

```properties
spring.cloud.stream.kafka.binder.producer-properties.key.serializer=org.apache.kafka.common.serialization.StringSerializer
spring.cloud.stream.kafka.binder.consumer-properties.key.deserializer=org.apache.kafka.common.serialization.StringDeserializer
```

**Hệ quả thực tế:** với topic cần thứ tự theo key, kiểm tra key của record đầu ra; cấu hình serializer và deserializer của key đồng bộ ở cấp binder.

### 3.5 StreamBridge: gửi từ code bất kỳ

`Supplier` hợp với nguồn chạy định kỳ; còn khi cần gửi sự kiện trong một REST controller hay service, dùng `StreamBridge`:

```java
streamBridge.send("orders-out-0", MessageBuilder.withPayload(event)
        .setHeader(KafkaHeaders.KEY, String.valueOf(event.orderId()))
        .build());
```

`orders-out-0` là tên binding (có thể là tên bất kỳ); cấu hình `spring.cloud.stream.bindings.orders-out-0.destination=orders.order-placed.v1` chỉ topic. Nếu tên không có binding nào cấu hình, `StreamBridge` dùng chính tên đó làm topic: gõ sai tên binding là gửi vào một topic mới (hoặc lỗi nếu broker tắt tự tạo topic).

`send()` mặc định không chờ broker xác nhận (giống `KafkaTemplate.send()` không gọi `get()`); lỗi gửi được log bởi `LoggingHandler` của Spring Integration. Đã thấy điều này ở lần chạy lỗi serializer key: lỗi được log với `KafkaSendFailureException`, và trong cấu hình đó `send()` ném `MessageHandlingException` về cho test. Với sự kiện quan trọng, cấu hình gửi đồng bộ (`spring.cloud.stream.kafka.bindings.orders-out-0.producer.sync=true`) hoặc dùng outbox.

**Hệ quả thực tế:** dùng `StreamBridge` với tên binding có cấu hình destination tường minh; quyết định rõ gửi đồng bộ hay không.

### 3.6 Retry và DLQ của binder

Khi hàm ném exception, binder:

1. **Thử lại trong bộ nhớ** tới `maxAttempts` lần (mặc định **3**, gồm lần đầu), với backoff (`backOffInitialInterval` 1 giây, `backOffMultiplier` 2, `backOffMaxInterval` 10 giây mặc định).
2. Hết lượt: nếu `enableDlq=true` (thuộc tính riêng của binder Kafka), gửi record vào DLQ và commit; nếu không, ghi log lỗi và **bỏ qua** record (đi tiếp).

Tên DLQ mặc định là **`error.<destination>.<group>`**, khác với `<topic>-dlt` của `DeadLetterPublishingRecoverer` trong Spring Kafka 3.3 (bài [Kiểm thử ứng dụng Kafka](kafka-testing)). Đổi tên bằng `dlqName`.

Đã chạy thử với `requestPayment` ném `IllegalArgumentException` khi tổng tiền âm:

- Hàm được gọi tổng cộng **4** lần cho hai record: 1 lần cho record tốt, **3** lần cho record lỗi.
- Record lỗi có trong `error.orders.order-placed.v1.payment` với key `5002`, value nguyên bản, và header `x-original-topic=orders.order-placed.v1`, `x-original-partition`, `x-original-offset`, `x-original-timestamp`, `x-original-timestamp-type=CreateTime`, `x-exception-fqcn=org.springframework.messaging.MessageHandlingException`, `x-exception-message` chứa thông điệp gốc "Tổng tiền âm: 5002", và stack trace.

Hai điểm cần chú ý. Thứ nhất, `x-exception-fqcn` là lớp bọc (`MessageHandlingException`), không phải `IllegalArgumentException`; công cụ phân loại DLQ cần đọc thông điệp hoặc stack trace. Thứ hai, ba lần gọi cho một record lỗi nghĩa là **mọi tác động ra ngoài** trong hàm (gọi API thanh toán) bị lặp tới ba lần: với lỗi vĩnh viễn (dữ liệu sai), thử lại vô ích và có hại.

**Hệ quả thực tế:** bật `enableDlq`; khai báo lỗi không thử lại (`retryableExceptions` với giá trị `false` cho lỗi dữ liệu); hàm có tác động ra ngoài phải idempotent.

### 3.7 Hai tầng cấu hình

Thuộc tính của Spring Cloud Stream chia hai tầng, và nhầm tầng là nguồn lỗi phổ biến:

| Tầng | Tiền tố | Ví dụ |
|---|---|---|
| Chung (mọi binder) | `spring.cloud.stream.bindings.<binding>.*` | `destination`, `group`, `contentType`, `consumer.max-attempts`, `consumer.concurrency`, `producer.partition-count` |
| Riêng của Kafka cho binding | `spring.cloud.stream.kafka.bindings.<binding>.consumer.*` / `.producer.*` | `enable-dlq`, `dlq-name`, `start-offset`, `ack-mode`, `message-key-expression`, `sync` |
| Riêng của Kafka cho binder | `spring.cloud.stream.kafka.binder.*` | `brokers`, `configuration.*` (thuộc tính client Kafka), `producer-properties.*`, `consumer-properties.*`, `auto-create-topics` |

Ví dụ: `enable-dlq` đặt ở `spring.cloud.stream.bindings.requestPayment-in-0.consumer.enable-dlq` sẽ không có tác dụng (sai tầng); đúng là `spring.cloud.stream.kafka.bindings.requestPayment-in-0.consumer.enable-dlq`. Spring Boot không báo lỗi cho thuộc tính không dùng tới.

Sơ đồ dưới đây theo hai record đi qua `requestPayment`, một tốt, một lỗi, với cấu hình đã chạy thử.

```flow
title: Hai OrderPlaced qua requestPayment: record tốt ra topic không có key, record lỗi thử 3 lần rồi vào DLQ
actors: orders.order-placed.v1, Binder Kafka (group payment), Hàm requestPayment, payments.payment-requested.v1 / DLQ
orders.order-placed.v1 -> Binder Kafka (group payment): key 5001, totalVnd 450000
Binder Kafka (group payment) -> Hàm requestPayment: OrderPlaced(5001, ...) | Chuyển JSON theo kiểu tham số của hàm.
Hàm requestPayment --> Binder Kafka (group payment): PaymentRequested(5001, 450000)
Binder Kafka (group payment) -> payments.payment-requested.v1 / DLQ: ghi payments.payment-requested.v1, key=null | Hàm trả object thường: key đầu vào không được chép.
orders.order-placed.v1 -> Binder Kafka (group payment): key 5002, totalVnd -1
Binder Kafka (group payment) -> Hàm requestPayment: lần 1, 2, 3 (backoff 1 s, 2 s) | maxAttempts mặc định 3; tác động ra ngoài trong hàm lặp 3 lần.
Hàm requestPayment -x Binder Kafka (group payment): IllegalArgumentException mỗi lần
Binder Kafka (group payment) -> payments.payment-requested.v1 / DLQ: ghi error.orders.order-placed.v1.payment, key 5002 | Header x-original-*, x-exception-fqcn = MessageHandlingException.
note: Không bật enable-dlq thì record lỗi chỉ được ghi log rồi bỏ qua
```

**Hệ quả thực tế:** ghi rõ tầng của mỗi thuộc tính; viết test tích hợp để chắc cấu hình có tác dụng.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Code và cấu hình đã chạy trong một test tích hợp với Spring Boot 3.5.7, Spring Cloud 2025.0.0 (Spring Cloud Stream 4.3.0, Spring Kafka 3.3.10) và Testcontainers `apache/kafka:4.1.1`.

### 4.1 Phụ thuộc và hàm của payment-service

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-dependencies</artifactId>
      <version>2025.0.0</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependencies>
  <dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-stream-binder-kafka</artifactId>
  </dependency>
</dependencies>
```

Phiên bản Spring Cloud phải khớp Spring Boot (2025.0.x đi với Boot 3.5.x); bảng tương thích có trên trang Spring Cloud.

```java
@SpringBootApplication
public class PaymentApp {
    public record OrderPlaced(long orderId, long customerId, long totalVnd) {}
    public record PaymentRequested(long orderId, long amountVnd) {}

    @Bean
    public Function<Message<OrderPlaced>, Message<PaymentRequested>> requestPayment() {
        return in -> {
            OrderPlaced o = in.getPayload();
            if (o.totalVnd() < 0) throw new InvalidOrderException("Tổng tiền âm: " + o.orderId());
            return MessageBuilder.withPayload(new PaymentRequested(o.orderId(), o.totalVnd()))
                    .setHeader(KafkaHeaders.KEY, String.valueOf(o.orderId()))      // giữ key theo đơn
                    .build();
        };
    }

    @Bean
    public Consumer<PaymentRequested> auditPayment() {
        return p -> audit.record(p.orderId(), p.amountVnd());
    }
}
```

Hàm làm việc với `Message<T>` để kiểm soát key; logic nghiệp vụ vẫn là code Java thuần.

### 4.2 Cấu hình binding

Bối cảnh: sửa sự cố "group ẩn danh", "sai tầng cấu hình", "lỗi serializer key".

```properties
spring.cloud.function.definition=requestPayment;auditPayment

# requestPayment: đọc đơn, ghi yêu cầu thanh toán
spring.cloud.stream.bindings.requestPayment-in-0.destination=orders.order-placed.v1
spring.cloud.stream.bindings.requestPayment-in-0.group=payment
spring.cloud.stream.bindings.requestPayment-in-0.consumer.max-attempts=3
spring.cloud.stream.bindings.requestPayment-in-0.consumer.concurrency=3
spring.cloud.stream.bindings.requestPayment-out-0.destination=payments.payment-requested.v1

# Riêng Kafka: DLQ, lỗi không thử lại
spring.cloud.stream.kafka.bindings.requestPayment-in-0.consumer.enable-dlq=true
spring.cloud.stream.kafka.bindings.requestPayment-in-0.consumer.dlq-name=payments.order-placed.payment.dlq

# auditPayment: có group riêng, không ẩn danh
spring.cloud.stream.bindings.auditPayment-in-0.destination=payments.payment-requested.v1
spring.cloud.stream.bindings.auditPayment-in-0.group=payment-audit

# Binder: key dạng chuỗi, đồng bộ hai chiều
spring.cloud.stream.kafka.binder.producer-properties.key.serializer=org.apache.kafka.common.serialization.StringSerializer
spring.cloud.stream.kafka.binder.consumer-properties.key.deserializer=org.apache.kafka.common.serialization.StringDeserializer
spring.cloud.stream.kafka.binder.auto-create-topics=false      # topic do quy trình quản lý topic tạo
```

Lỗi không nên thử lại khai báo bằng `spring.cloud.stream.bindings.requestPayment-in-0.consumer.retryable-exceptions.vn.shopnow.InvalidOrderException=false`: record dữ liệu sai đi thẳng vào DLQ ở lần đầu, không gọi lại hàm.

Địa chỉ broker lấy từ `spring.kafka.bootstrap-servers` (binder dùng chung cấu hình Spring Boot Kafka) hoặc `spring.cloud.stream.kafka.binder.brokers`.

### 4.3 Gửi từ order-service bằng StreamBridge

Bối cảnh: REST controller tạo đơn và phát `OrderPlaced`.

```java
@RestController
class OrderController {
    private final StreamBridge streamBridge;
    private final OrderService orders;

    @PostMapping("/orders")
    ResponseEntity<OrderView> place(@RequestBody @Valid PlaceOrder cmd) {
        Order o = orders.place(cmd);
        boolean sent = streamBridge.send("orders-out-0", MessageBuilder
                .withPayload(new OrderPlaced(o.id(), o.customerId(), o.totalVnd()))
                .setHeader(KafkaHeaders.KEY, String.valueOf(o.id()))
                .build());
        if (!sent) log.warn("Không gửi được OrderPlaced cho đơn {}", o.id());
        return ResponseEntity.status(201).body(OrderView.of(o));
    }
}
```

```properties
spring.cloud.stream.bindings.orders-out-0.destination=orders.order-placed.v1
spring.cloud.stream.kafka.bindings.orders-out-0.producer.sync=true     # chờ broker xác nhận
```

Kết quả thử nghiệm: hai record trên `orders.order-placed.v1` có key `5001`, `5002`, value JSON và header `contentType=application/json`.

Đoạn code trên gửi sau khi transaction tạo đơn đã commit (trong `orders.place`), nhưng vẫn có khoảng hở: service chết giữa commit và gửi thì sự kiện mất. Với sự kiện quan trọng, dùng outbox (bài [Outbox và CDC](kafka-outbox-cdc)).

### 4.4 Kiểm tra key ở topic đầu ra

Bối cảnh: sửa sự cố "sự kiện bị đảo thứ tự ở service phía sau".

So sánh hai hàm trong thử nghiệm:

| Hàm | Kiểu | Key của record đầu ra |
|---|---|---|
| `requestPayment` | `Function<OrderPlaced, PaymentRequested>` | `null` |
| `requestPaymentKeyed` | `Function<Message<OrderPlaced>, Message<PaymentRequested>>` với `KafkaHeaders.KEY` | `5001`, `5002` |

Cách thay thế không cần đổi kiểu hàm: cấu hình biểu thức key cho binding ra, lấy từ key của record đầu vào:

```properties
spring.cloud.stream.kafka.bindings.requestPayment-out-0.producer.message-key-expression=headers['kafka_receivedMessageKey']
```

Đã chạy thử: với cấu hình này, `requestPayment` (trả object thường) cho record đầu ra key `5001`. Biểu thức được tính trên message **gửi đi**, khi payload đã là `byte[]` JSON; vì vậy biểu thức dựa trên trường của payload (`payload.orderId`) thất bại với `SpelEvaluationException` và record không được gửi. Kiểu của key (chuỗi hay `byte[]`) phải khớp với key serializer của binder (mục 4.2).

Dù chọn cách nào, viết test khẳng định key của record đầu ra (mục 4.6).

### 4.5 DLQ và đọc header lỗi

Bối cảnh: sửa sự cố "không biết record lỗi đi đâu".

Với `enable-dlq=true` và không đặt `dlq-name`, DLQ là `error.<destination>.<group>`: trong thử nghiệm là `error.orders.order-placed.v1.payment`. Đặt `dlq-name` theo quy ước tên topic của công ty (bài [Quản lý topic](kafka-topic-management)) và tạo topic đó trước.

Một consumer theo dõi DLQ:

```java
@Bean
public Consumer<Message<byte[]>> paymentDlqMonitor() {
    return m -> {
        String original = header(m, "x-original-topic");
        String offset   = header(m, "x-original-offset");          // dạng byte của số long
        String message  = header(m, "x-exception-message");
        metrics.counter("payment_dlq_records", "topic", original).increment();
        log.warn("DLQ: topic={} message={}", original, message);
    };
}
```

Lưu ý từ thử nghiệm: `x-original-partition`, `x-original-offset`, `x-original-timestamp` là **byte của số nguyên** (không phải chuỗi), cần đọc bằng `ByteBuffer.wrap(bytes).getInt()` / `getLong()`; `x-exception-fqcn` là `MessageHandlingException` (lớp bọc), lỗi gốc nằm trong `x-exception-message` và stack trace.

Phát lại từ DLQ: một hàm đọc DLQ và gửi lại vào `orders.order-placed.v1` qua `StreamBridge`, có giới hạn tốc độ và đếm số lần phát lại (bài [Dead letter queue](system-design-dead-letter-queue)).

### 4.6 Unit test và test tích hợp

Bối cảnh: bắt các lỗi cấu hình ở trên trong CI.

Unit test hàm, không cần Spring hay broker:

```java
@Test
void requestPaymentKeepsOrderIdAsKey() {
    var fn = new PaymentApp().requestPayment();
    var out = fn.apply(MessageBuilder.withPayload(new OrderPlaced(5001, 901, 450000)).build());
    assertThat(out.getPayload().amountVnd()).isEqualTo(450000);
    assertThat(out.getHeaders().get(KafkaHeaders.KEY)).isEqualTo("5001");
}
```

Test tích hợp với Testcontainers kiểm tra những gì unit test không thấy: key ở topic thật, tên DLQ, số lần thử lại, group.

```java
@SpringBootTest
@Testcontainers
class PaymentFlowIT {
    @Container @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:4.1.1");
    @Autowired StreamBridge bridge;

    @Test
    void goodOrderProducesKeyedPaymentAndBadOrderGoesToDlq() {
        bridge.send("orders-out-0", MessageBuilder.withPayload(new OrderPlaced(5001, 901, 450000))
                .setHeader(KafkaHeaders.KEY, "5001").build());
        bridge.send("orders-out-0", MessageBuilder.withPayload(new OrderPlaced(5002, 902, -1))
                .setHeader(KafkaHeaders.KEY, "5002").build());

        var out = readAll("payments.payment-requested.v1", 1);                 // consumer của test, group riêng
        assertThat(out.get(0).key()).isEqualTo("5001");                         // key được giữ

        var dlq = readAll("payments.order-placed.payment.dlq", 1);
        assertThat(dlq.get(0).key()).isEqualTo("5002");
        assertThat(header(dlq.get(0), "x-original-topic")).isEqualTo("orders.order-placed.v1");
    }
}
```

Bản test tương tự đã chạy (với hàm không giữ key và DLQ mặc định) và cho các kết quả ghi ở mục 3: key `null` ở đầu ra, DLQ `error.orders.order-placed.v1.payment`, hàm được gọi 3 lần cho record lỗi, group ẩn danh khi thiếu `group`. Cả lớp test chạy khoảng 9,5 giây gồm khởi động container. Spring Cloud Stream cũng có **test binder** (`spring-cloud-stream-test-binder`, `InputDestination`/`OutputDestination`) chạy không cần broker, hợp cho kiểm tra luồng hàm và chuyển đổi; nó không kiểm tra được hành vi riêng của Kafka như key serializer hay DLQ.

### 4.7 Quan sát

Bối cảnh: biết binding nào đang chạy và chạy ra sao.

- **Actuator endpoint `bindings`** (`management.endpoints.web.exposure.include=bindings`): `GET /actuator/bindings` liệt kê binding, destination, group, trạng thái; `POST` với `{"state":"STOPPED"}` hoặc `PAUSED` để dừng/tạm dừng một binding mà không tắt service (hữu ích khi phụ thuộc phía sau sự cố).
- **Consumer lag** theo group (`payment`, `payment-audit`) như mọi consumer Kafka; binder cũng xuất metric `spring.cloud.stream.binder.kafka.offset` qua Micrometer.
- **DLQ**: cảnh báo khi topic DLQ có record mới.
- **Tracing**: bật observation của Spring Kafka cho binder (`spring.cloud.stream.kafka.binder.enable-observation=true`) để trace đi qua producer và consumer.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc giả định Spring Cloud Stream hành xử như Spring Kafka.

### 5.1 Mất key ở record đầu ra

- **Triệu chứng:** service phía sau xử lý sự kiện của cùng một đơn không theo thứ tự; topic đầu ra có key `null`.
- **Nguyên nhân:** `Function<A, B>` trả object thường; binder không chép key đầu vào (mục 3.4).
- **Cách phát hiện:** console consumer với `print.key=true` trên topic đầu ra; test tích hợp khẳng định key.
- **Cách sửa:** trả `Message<B>` với `KafkaHeaders.KEY`, hoặc `message-key-expression`.

### 5.2 Quên group, thành group ẩn danh

- **Triệu chứng:** mọi instance cùng xử lý mọi record (xử lý trùng N lần); sau deploy bỏ sót hoặc đọc lại sự kiện; nhiều group `anonymous.*` trên broker.
- **Nguyên nhân:** binding vào không có `group` (mục 3.2).
- **Cách phát hiện:** `kafka-consumer-groups --list` có `anonymous.`; `/actuator/bindings` không có group.
- **Cách sửa:** khai báo `group` cho mọi binding vào xử lý nghiệp vụ; kiểm tra trong test.

### 5.3 Key dạng chuỗi với serializer mặc định

- **Triệu chứng:** `SerializationException: Can't convert key of class java.lang.String ... ByteArraySerializer`; hoặc sau khi sửa producer, DLQ lỗi `ClassCastException: class [B cannot be cast to class java.lang.String`.
- **Nguyên nhân:** binder mặc định dùng byte cho key; producer và consumer cấu hình không đồng bộ (mục 3.4).
- **Cách phát hiện:** lỗi khi gửi hoặc khi gửi DLQ.
- **Cách sửa:** đặt cả `producer-properties.key.serializer` và `consumer-properties.key.deserializer`, hoặc dùng key `byte[]`.

### 5.4 Thuộc tính đặt sai tầng

- **Triệu chứng:** bật DLQ, đổi offset bắt đầu hay chế độ ack mà không có tác dụng; không có lỗi nào.
- **Nguyên nhân:** thuộc tính riêng của Kafka đặt dưới `spring.cloud.stream.bindings.*` thay vì `spring.cloud.stream.kafka.bindings.*` (mục 3.7).
- **Cách phát hiện:** `/actuator/configprops` hoặc `/actuator/bindings`; test tích hợp cho từng hành vi.
- **Cách sửa:** đối chiếu với tài liệu binder Kafka; một test cho mỗi cấu hình quan trọng.

### 5.5 Thử lại lỗi vĩnh viễn, lặp tác động ra ngoài

- **Triệu chứng:** API thanh toán nhận ba yêu cầu cho cùng một đơn lỗi; log lỗi lặp ba lần mỗi record.
- **Nguyên nhân:** `maxAttempts` mặc định 3 áp cho mọi exception (mục 3.6).
- **Cách phát hiện:** đếm số lần gọi hàm theo record (đã đo: 3 lần cho một record lỗi).
- **Cách sửa:** `retryable-exceptions` đặt `false` cho lỗi dữ liệu; tác động ra ngoài idempotent theo id sự kiện.

:::pitfall Tìm DLQ theo tên của Spring Kafka
Binder Kafka của Spring Cloud Stream đặt DLQ là `error.<destination>.<group>`, không phải `<topic>-dlt` hay `<topic>.DLT` như `DeadLetterPublishingRecoverer` của Spring Kafka. Đội dùng cả hai thư viện dễ tạo nhầm topic và theo dõi nhầm chỗ; đặt `dlq-name` tường minh theo quy ước chung.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng Spring Cloud Stream với Kafka.

**Kiểu hàm:**

| Kiểu | Thấy header/key | Kiểm soát key đầu ra | Code |
|---|---|---|---|
| `Function<A, B>` | Không | Không (key null, trừ khi dùng biểu thức) | Gọn nhất |
| `Function<Message<A>, Message<B>>` | Có | Có | Dài hơn một chút |
| Reactive `Function<Flux<A>, Flux<B>>` | Tuỳ | Tuỳ | Xử lý lỗi và commit khác hẳn, chỉ dùng khi thật cần |

**Mặc định đáng nhớ so với Spring Kafka:**

| Hành vi | Spring Kafka (3.3) | Spring Cloud Stream binder Kafka (4.3) |
|---|---|---|
| Thử lại khi lỗi | `DefaultErrorHandler`: 10 lần không chờ | `maxAttempts` 3, backoff 1–10 s |
| Hết lượt | Log và bỏ qua (nếu không có recoverer) | Log và bỏ qua (nếu không bật DLQ) |
| Tên DLT/DLQ | `<topic>-dlt` | `error.<destination>.<group>` |
| Key đầu ra của xử lý | Bạn tự đặt khi gửi | Không chép tự động |
| Group | Bắt buộc khai báo | Thiếu thì ẩn danh |
| Chọn kiểu khi đọc JSON | Header kiểu hoặc cấu hình | Chữ ký hàm |

**Cây quyết định nhanh:**

```text
Viết service Kafka bằng Spring?
├─ Cần transaction, seek, batch với commit thủ công, nhiều tuỳ biến listener → Spring Kafka
└─ Xử lý "đọc → biến đổi → ghi" đơn giản, muốn cấu hình đồng nhất          → Spring Cloud Stream
     ├─ mọi binding vào: destination + group tường minh
     ├─ topic cần thứ tự: Function<Message<A>, Message<B>> đặt KafkaHeaders.KEY (test key đầu ra)
     ├─ key chuỗi: producer key.serializer và consumer key.deserializer đồng bộ ở binder
     ├─ lỗi: enable-dlq + dlq-name theo quy ước; lỗi dữ liệu không thử lại; hàm idempotent
     └─ thuộc tính riêng Kafka dưới spring.cloud.stream.kafka.*; test tích hợp với broker thật
```

## 7. Góc phỏng vấn

Câu hỏi về Spring Cloud Stream thường là "khác Spring Kafka thế nào" và "xử lý lỗi ra sao". Người phỏng vấn muốn thấy bạn biết những gì framework giấu đi.

:::interview "Spring Cloud Stream khác Spring Kafka thế nào? Khi nào bạn chọn nó?"
**Cấu trúc câu trả lời:**

1. Spring Kafka làm việc trực tiếp với Kafka (`KafkaTemplate`, `@KafkaListener`); Spring Cloud Stream trừu tượng thành hàm (`Supplier`/`Function`/`Consumer`) và binding, binder Kafka xây trên Spring Kafka.
2. Binding cấu hình bằng properties: `destination` là topic, `group` là consumer group; thiếu group là group ẩn danh mỗi lần khởi động.
3. Chuyển đổi theo `contentType` và chữ ký hàm, không dựa vào header kiểu Java.
4. Lỗi: `maxAttempts` mặc định 3 với backoff, `enable-dlq` gửi vào `error.<destination>.<group>`.
5. Chọn khi xử lý đơn giản và muốn cấu hình đồng nhất; chọn Spring Kafka khi cần transaction, seek, batch, tuỳ biến sâu.

**Điểm cộng:** hàm trả object thường làm mất key ở đầu ra; key serializer mặc định là byte và phải đồng bộ với deserializer để DLQ hoạt động; thuộc tính riêng Kafka nằm dưới `spring.cloud.stream.kafka.*`.

**Câu trả lời bị trừ điểm:** "Spring Cloud Stream cho phép đổi Kafka sang RabbitMQ không cần sửa gì" (khác biệt về key, partition, DLQ và đảm bảo giao nhận vẫn phải xử lý).
:::

:::interview "Service Spring Cloud Stream của bạn làm đảo thứ tự sự kiện ở service phía sau. Nguyên nhân có thể là gì?"
**Trả lời:** hay gặp nhất là record đầu ra không có key: `Function<A, B>` trả object thường thì binder không chép key của record đầu vào, nên record đầu ra không key rơi vào partition bất kỳ và mất thứ tự theo đơn. Kiểm tra bằng console consumer với `print.key=true`. Sửa bằng cách dùng `Function<Message<A>, Message<B>>` và đặt `KafkaHeaders.KEY` lấy từ id đơn (hoặc từ `KafkaHeaders.RECEIVED_KEY`), hoặc cấu hình `message-key-expression` cho binding ra, và thêm test tích hợp khẳng định key. Nguyên nhân khác cần loại trừ: `concurrency` lớn với topic đầu vào không key, hoặc thử lại kiểu không chặn làm record lỗi đi sau record khác.

**Câu trả lời bị trừ điểm:** "Kafka không đảm bảo thứ tự".
:::

## Key takeaways

- Spring Cloud Stream bind các bean `Supplier`, `Function`, `Consumer` vào topic qua binding `<hàm>-in-0`/`-out-0`; binder Kafka xây trên Spring Kafka.
- Luôn khai báo `destination` và `group`; thiếu group là group ẩn danh mới mỗi lần khởi động, mọi instance nhận mọi record.
- Hàm trả object thường làm record đầu ra mất key; dùng `Message<T>` với `KafkaHeaders.KEY` khi cần thứ tự.
- Key serializer mặc định là byte; đổi sang chuỗi thì đổi cả deserializer, nếu không DLQ lỗi.
- Lỗi được thử 3 lần mặc định rồi bỏ qua; bật `enable-dlq` (tên `error.<destination>.<group>`), không thử lại lỗi dữ liệu.
- Thuộc tính riêng Kafka nằm dưới `spring.cloud.stream.kafka.*`; viết test tích hợp để chắc chúng có tác dụng.
