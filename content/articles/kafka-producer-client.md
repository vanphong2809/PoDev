---
id: art-kafka-producer-client
slug: kafka-producer-client
title: "Bên trong KafkaProducer: send(), bộ đệm, thread gửi, callback và close()"
summary: "KafkaProducer làm gì khi gọi send(): lấy metadata, serialize, chọn partition, xếp vào bộ đệm theo batch, thread gửi riêng, callback chạy ở đâu, khi nào send() bị chặn, flush và close đúng cách."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [kafka, producer, kafka-clients, batching, callback, max-block-ms]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-39, q-kafka-40]
relatedArticles: [kafka-producer-reliability, spring-kafka-basics]
---

`producer.send(record)` trông như một lời gọi mạng, nhưng thực ra nó gần như không gửi gì cả: nó chỉ đặt record vào một bộ đệm trong bộ nhớ rồi trả về ngay, còn một thread khác gửi lên broker sau đó. Hiểu điều này giải thích hàng loạt hành vi "lạ": vì sao lần gửi đầu chậm hơn trăm lần các lần sau, vì sao lỗi gửi không bao giờ hiện ra nếu không xem future, vì sao một callback chậm làm chậm cả producer, và vì sao khi Kafka có vấn đề thì API đặt hàng treo theo. Bài này mở `KafkaProducer` ra từng bước, với số liệu đo trên `kafka-clients` 4.1.1.

## 1. Tổng quan: KafkaProducer là gì và vì sao cần hiểu bên trong

Mục này trả lời: producer client gồm những phần nào, `send()` thực sự làm gì, và vì sao điều đó quan trọng với một service đang phục vụ người dùng.

### 1.1 Vấn đề cần giải quyết

`order-service` của **ShopNow** gửi sự kiện đơn hàng lên Kafka ngay trong API đặt hàng. Trong vài tháng, đội gặp những vấn đề sau:

- **Sự kiện mất im lặng.** Code gọi `producer.send(record)` và bỏ qua giá trị trả về. Khi topic bị cấu hình sai hoặc record quá lớn, lỗi nằm trong future không ai đọc.
- **Request đầu tiên sau deploy chậm.** Request đặt hàng đầu tiên của mỗi pod mất thêm vài trăm mili giây.
- **Gửi một sự kiện mất hai giây** dù broker khoẻ. Nguyên nhân: callback của các lần gửi trước ghi log đồng bộ vào một ổ chậm và gọi một API khác.
- **Kafka có vấn đề, API đặt hàng chết theo.** Khi một broker bị treo, mỗi lời gọi `send()` chặn thread của request tới 60 giây. 200 thread của Tomcat cạn trong vài giây.
- **Deploy làm mất vài sự kiện cuối.** Pod bị tắt, producer không được `close()`, các record còn trong bộ đệm biến mất.
- **Mỗi request tạo một producer mới.** Một service khác tạo `KafkaProducer` trong mỗi lần gửi rồi đóng lại; mỗi lần tốn hàng trăm mili giây và tạo kết nối mới tới broker.

### 1.2 KafkaProducer là gì

`KafkaProducer` là client Java chính thức để ghi record lên Kafka (thư viện `kafka-clients`). Spring Kafka (`KafkaTemplate`) và nhiều framework khác bọc nó bên trong, nên mọi điều trong bài này áp dụng cho chúng.

Bên trong một `KafkaProducer` có:

| Thành phần | Làm gì |
|---|---|
| **Metadata cache** | Biết topic có bao nhiêu partition, leader của mỗi partition ở broker nào |
| **Serializer** | Đổi key, value thành byte |
| **Partitioner** | Chọn partition cho record |
| **RecordAccumulator** (bộ đệm) | Giữ các batch đang chờ gửi, mỗi partition một hàng; tổng dung lượng giới hạn bởi `buffer.memory` |
| **Sender thread** | Một thread nền (`kafka-producer-network-thread`) lấy batch đã sẵn sàng, gom theo broker, gửi request, nhận phản hồi, chạy callback |

`send()` chạy trên **thread của bạn** và chỉ làm các bước đầu (metadata, serialize, partition, đưa vào bộ đệm). Việc gửi mạng diễn ra trên **sender thread**.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới quầy gửi hàng của một bưu cục. Bạn (thread gọi `send()`) đưa bưu kiện cho nhân viên quầy, nhân viên dán nhãn (serialize), xếp vào đúng thùng theo tuyến (partition, batch) và đưa bạn một **biên nhận** (future). Bạn ra về ngay. Xe tải (sender thread) chạy theo lịch, chở các thùng đi, và khi tới nơi thì gọi điện báo kết quả (callback). Nếu kho trong quầy đầy (bộ đệm đầy) vì xe tải bị kẹt, nhân viên bắt bạn đứng chờ, tối đa một khoảng thời gian (`max.block.ms`), rồi mới báo "không nhận được".

Phép so sánh đúng ở chỗ: đưa bưu kiện không có nghĩa là bưu kiện đã tới, và bạn chỉ biết kết quả qua biên nhận hoặc cuộc gọi. Nó thiếu một điểm: chỉ có **một** người tài xế gọi điện báo kết quả cho mọi khách, nên nếu một cuộc gọi kéo dài, mọi khách khác phải chờ.

**Vị trí trong hệ thống.**

```text
 Thread request (Tomcat)                          Sender thread (1 thread nền mỗi producer)
 ───────────────────────                          ───────────────────────────────────────
 send(record, callback)                           lặp:
   1. chờ metadata nếu chưa có (≤ max.block.ms)     lấy batch đã đầy hoặc quá linger.ms
   2. serialize key, value                          gom theo broker leader
   3. chọn partition                                gửi ProduceRequest (≤ 5 request đang bay mỗi broker)
   4. thêm vào batch trong RecordAccumulator        nhận phản hồi → hoàn tất future, chạy callback
      (chờ chỗ trống nếu bộ đệm đầy, ≤ max.block.ms) retry lỗi tạm thời tới delivery.timeout.ms
   5. trả Future<RecordMetadata>
            │                                                ▲
            └──────────── RecordAccumulator ─────────────────┘
                 (buffer.memory = 32 MB, batch.size = 16 KB mỗi batch)
```

### 1.3 Dùng để làm gì

Hiểu bên trong producer giúp:

- **Không làm mất sự kiện**: biết lỗi nằm ở đâu (future, callback) và xử lý.
- **Không để Kafka kéo sập API**: biết khi nào `send()` chặn và giới hạn thời gian chặn.
- **Viết callback đúng**: nhẹ, không chặn sender thread.
- **Dùng một producer cho cả service**: producer an toàn khi dùng từ nhiều thread.
- **Tắt service không mất dữ liệu**: `flush()` và `close()` đúng lúc.
- **Đọc được metric** của producer khi điều tra.

### 1.4 Gửi đồng bộ hay bất đồng bộ

| Cách gửi | Code | Độ trễ cho caller | Thông lượng | Biết lỗi |
|---|---|---|---|---|
| Bắn và quên | `send(record)` | Rất thấp | Cao | **Không** |
| Bất đồng bộ có callback | `send(record, cb)` | Rất thấp | Cao | Có, trong callback |
| Đồng bộ | `send(record).get()` | Bằng một vòng gửi (vài ms tới hàng giây) | Thấp (mỗi lần chờ một batch) | Có, ném exception |

**Khi nào không dùng gửi đồng bộ:** đường nóng của API với lưu lượng lớn; `get()` từng record làm mất lợi ích của batch. **Khi nào gửi đồng bộ hợp lý:** script, job nhỏ, hoặc khi bắt buộc biết kết quả trước khi trả lời (và đã chấp nhận độ trễ). **Không bao giờ** dùng bắn và quên cho sự kiện nghiệp vụ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [Cấu trúc record](kafka-record-anatomy).

- **Mục 2**: thuật ngữ và mô hình tư duy "send() chỉ là xếp hàng".
- **Mục 3**: metadata và lần gửi đầu, serialize và partition, bộ đệm và batch, sender thread và request đang bay, callback và future, khi nào `send()` bị chặn, các mốc thời gian, flush và close.
- **Mục 4**: một producer dùng chung cho `order-service`, gửi có callback, giới hạn thời gian chặn trong API, làm nóng metadata khi khởi động, tắt sạch sẽ, metric cần theo dõi.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Bài này không đi sâu vào `acks`, `min.insync.replicas` và idempotence: phần đó nằm ở bài [Producer không mất message](kafka-producer-reliability).

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Mặc định (client 4.1.1) |
|---|---|---|
| **buffer.memory** | Tổng bộ nhớ cho các batch đang chờ | 33.554.432 byte (32 MB) |
| **batch.size** | Kích thước tối đa một batch của một partition | 16.384 byte |
| **linger.ms** | Thời gian chờ thêm để batch đầy hơn | 5 ms (từ Kafka 4.0; trước đó 0) |
| **max.block.ms** | Thời gian tối đa `send()` được chặn (chờ metadata, chờ bộ đệm) | 60.000 ms |
| **delivery.timeout.ms** | Thời gian tối đa từ khi `send()` trả về tới khi có kết quả cuối (gồm retry) | 120.000 ms |
| **request.timeout.ms** | Thời gian chờ phản hồi của một request | 30.000 ms |
| **max.in.flight.requests.per.connection** | Số request chưa có phản hồi mỗi kết nối | 5 |
| **acks** | Mức xác nhận | `all` |
| **enable.idempotence** | Loại bản trùng do retry | `true` |
| **Future&lt;RecordMetadata&gt;** | Biên nhận trả về từ `send()`; `get()` chờ kết quả | |
| **Callback** | Hàm chạy khi record có kết quả (thành công hoặc lỗi) | Chạy trên sender thread |

Các giá trị mặc định ở trên đọc trực tiếp từ `ProducerConfig.configDef().defaultValues()` của `kafka-clients` 4.1.1.

**Mô hình tư duy: `send()` chỉ là xếp hàng; kết quả đến sau, trên thread khác.**

```text
 Thời điểm               Thread của bạn                     Sender thread
 t0  send() bắt đầu       metadata có sẵn? serialize, partition
 t0+80µs send() trả về    có Future, record nằm trong bộ đệm  ─
 t0+5ms                   (đang làm việc khác)               batch đủ linger.ms → gửi
 t0+12ms                                                     broker trả lời → future xong, callback chạy

 Ba hệ quả:
   1. send() trả về KHÔNG có nghĩa là record đã tới broker
   2. Lỗi gửi (sau t0+80µs) chỉ xuất hiện trong Future hoặc callback
   3. Callback chạy trên sender thread: callback chậm = mọi lần gửi chậm
```

## 3. Cơ chế hoạt động

Mục này đi qua tám bước trong vòng đời của một lần gửi, theo đúng thứ tự chúng xảy ra.

### 3.1 Metadata và lần gửi đầu tiên

Để chọn partition và biết gửi tới broker nào, producer cần **metadata** của topic: số partition, leader của mỗi partition. Khi tạo, producer chỉ biết danh sách `bootstrap.servers`; metadata của từng topic được lấy ở lần `send()` đầu tiên tới topic đó, và làm mới định kỳ (`metadata.max.age.ms`, mặc định 5 phút) hoặc khi gặp lỗi leader.

Trong lúc chờ metadata, `send()` **chặn** thread gọi, tối đa `max.block.ms`.

Đo trên Kafka 4.1.1 (broker cùng máy): lần `send()` đầu tiên tới `rec-demo` mất **192 ms** bên trong `send()`, lần thứ hai chỉ **79 µs**. Với broker ở xa hoặc cluster lớn, lần đầu có thể lâu hơn.

Nếu topic **không tồn tại** và broker tắt tự tạo topic (`auto.create.topics.enable=false`, nên tắt trên production), metadata không bao giờ có. Đã thử với `max.block.ms=3000`: `send()` chặn đúng **3.005 ms**, không ném exception, mà trả về future **đã hoàn tất với lỗi** `TimeoutException: Topic no-such-topic not present in metadata after 3000 ms.` Với mặc định 60 giây, mỗi lần gửi tới topic gõ sai tên chặn thread một phút.

**Hệ quả thực tế:** làm nóng metadata khi service khởi động (mục 4.4); giảm `max.block.ms` cho producer dùng trong đường request; tạo topic trước, không dựa vào tự tạo.

### 3.2 Serialize và chọn partition

Sau khi có metadata, `send()`:

1. Gọi `keySerializer.serialize()` và `valueSerializer.serialize()`. Lỗi serialize (object không chuyển được thành JSON) **ném ngay** `SerializationException` trên thread của bạn, không đi vào future.
2. Gọi partitioner: có key thì `murmur2(key) % số partition`, không key thì sticky theo batch (bài [Cấu trúc record](kafka-record-anatomy), mục 3.1). Nếu `ProducerRecord` chỉ định partition thì dùng partition đó.
3. Tính kích thước record; vượt `max.request.size` thì future lỗi `RecordTooLargeException`.

Serialize chạy trên thread của bạn, nên serializer chậm (JSON lớn, Avro không cache schema) làm `send()` chậm theo.

**Hệ quả thực tế:** giữ serializer nhẹ và thuần (không gọi mạng); bắt `SerializationException` khác với lỗi gửi.

### 3.3 Bộ đệm và batch

Record được thêm vào **RecordAccumulator**: mỗi partition có một hàng các batch. Record mới nối vào batch cuối của partition đó nếu còn chỗ (`batch.size`); nếu không, cấp batch mới từ vùng nhớ `buffer.memory`.

Một batch được coi là **sẵn sàng gửi** khi:

- đầy (`batch.size`), hoặc
- đã chờ quá `linger.ms` kể từ record đầu tiên, hoặc
- có ai gọi `flush()` hoặc `close()`, hoặc
- đang có thread chờ bộ nhớ (bộ đệm sắp đầy).

`linger.ms` là đánh đổi: chờ lâu hơn cho batch to hơn (ít request, nén tốt hơn) nhưng mỗi record trễ thêm. Từ Kafka 4.0, mặc định là 5 ms vì đo đạc cho thấy batch lớn hơn thường giảm cả độ trễ tổng thể khi tải cao.

Bộ đệm có giới hạn `buffer.memory` (32 MB). Khi sender không gửi kịp (broker chậm hoặc chết), bộ đệm đầy dần.

**Hệ quả thực tế:** bộ đệm là nơi record nằm "giữa đường"; nó có thể đầy, và record trong đó mất nếu tiến trình chết mà không `close()`.

### 3.4 Sender thread và request đang bay

Sender thread chạy vòng lặp:

1. Hỏi accumulator: partition nào có batch sẵn sàng, leader của chúng ở broker nào.
2. Gom các batch theo broker thành **ProduceRequest** (một request chứa batch của nhiều partition có cùng leader).
3. Gửi request, tối đa `max.in.flight.requests.per.connection` (5) request chưa có phản hồi mỗi kết nối.
4. Nhận phản hồi: thành công thì hoàn tất future và chạy callback của từng record trong batch; lỗi tạm thời (leader đổi, timeout) thì đưa batch về hàng để thử lại; lỗi vĩnh viễn thì hoàn tất future với lỗi.
5. Hết `delivery.timeout.ms` mà chưa thành công thì batch hết hạn, mọi record trong đó lỗi `TimeoutException`.

Chỉ có **một** sender thread cho mỗi producer, và nó làm cả I/O lẫn chạy callback.

**Hệ quả thực tế:** một producer dùng chung xử lý được lượng lớn record vì gom batch theo broker; thêm producer không làm nhanh hơn trừ khi sender thread thật sự là nút cổ chai (hiếm).

### 3.5 Future và callback

`send()` trả `Future<RecordMetadata>`. Có hai cách lấy kết quả:

- `future.get()`: chặn tới khi có kết quả; lỗi được bọc trong `ExecutionException`.
- **Callback** `(metadata, exception) -> {...}`: chạy khi có kết quả; đúng một trong hai tham số khác `null`.

Callback chạy trên **sender thread**. Đã thử: tên thread trong callback là `kafka-producer-network-thread | producer-1`. Hệ quả đo được: gửi 10 record với callback mỗi cái `Thread.sleep(200)`, rồi gửi một record khác ngay sau đó (một partition khác): future của record thứ 11 chỉ hoàn tất sau **1.645 ms**, dù broker trả lời trong vài mili giây, vì sender thread bận chạy các callback trước. Cả 10 callback xong sau **2.054 ms**.

Callback của các record **cùng partition** chạy theo thứ tự gửi.

**Hệ quả thực tế:** callback chỉ làm việc rất nhẹ (tăng metric, ghi log bất đồng bộ, đẩy vào một hàng đợi trong bộ nhớ); việc nặng chuyển sang executor riêng. Không gọi `send().get()` bên trong callback (deadlock tiềm ẩn vì chính sender thread phải hoàn tất future đó).

### 3.6 Khi nào send() bị chặn

`send()` không phải lúc nào cũng nhanh. Nó chặn thread gọi trong hai trường hợp, mỗi trường hợp tối đa `max.block.ms`:

1. **Chờ metadata** (mục 3.1).
2. **Chờ bộ đệm**: `buffer.memory` đầy vì sender không gửi kịp.

Đã thử bằng cách `docker pause` broker (broker còn kết nối TCP nhưng không trả lời), producer với `buffer.memory=64 KB`, `max.block.ms=2000`, mỗi record 500 byte. Sau khi bộ đệm đầy, **81 trên 160** lần `send()` mỗi lần chặn khoảng **2.000 ms**; 160 lần gửi mất tổng cộng 162 giây. Không lần nào ném exception: lỗi `BufferExhaustedException: Failed to allocate 16384 bytes within the configured max blocking time 2000 ms` được trả qua future và callback. Các record đã vào bộ đệm trước đó lỗi theo `delivery.timeout.ms`.

Với mặc định `max.block.ms=60000`, mỗi request đặt hàng gọi `send()` trong lúc Kafka treo sẽ chặn thread Tomcat **một phút**. Đó chính là sự cố "Kafka có vấn đề, API chết theo" của ShopNow.

**Hệ quả thực tế:** trong đường request, đặt `max.block.ms` nhỏ (vài trăm mili giây tới 1–2 giây) hoặc gửi qua outbox để API không phụ thuộc trực tiếp vào Kafka; theo dõi bộ đệm.

### 3.7 Các mốc thời gian

Ba cấu hình thời gian chia vòng đời một record thành hai phần:

```text
 send() gọi ─────── max.block.ms ───────▶ send() trả về ───────────── delivery.timeout.ms ──────────────▶ kết quả cuối
            (chờ metadata, chờ bộ đệm:              (linger.ms + chờ gửi + các lần gửi, mỗi lần
             CHẶN thread của bạn)                    ≤ request.timeout.ms, + backoff giữa các lần thử:
                                                     KHÔNG chặn thread của bạn)
 Ràng buộc: delivery.timeout.ms ≥ linger.ms + request.timeout.ms (client kiểm tra khi khởi tạo)
```

Mặc định: chặn tối đa 60 giây, rồi tối đa 120 giây để có kết quả cuối. Sau `delivery.timeout.ms`, record được coi là thất bại dù có thể đã tới broker (phản hồi mất): đó là lúc idempotent producer và consumer idempotent quan trọng.

**Hệ quả thực tế:** chọn `max.block.ms` theo độ trễ chấp nhận được của caller, `delivery.timeout.ms` theo việc bạn muốn Kafka tự thử lại bao lâu trước khi báo lỗi để bạn xử lý (lưu lại, cảnh báo).

### 3.8 flush() và close()

- **`flush()`**: đánh dấu mọi batch là sẵn sàng và chặn tới khi mọi record đã gửi trước đó có kết quả. Dùng khi cần chắc chắn trước một mốc (cuối một job, trước khi commit offset trong luồng tự quản lý).
- **`close()`** (hoặc `close(Duration)`): ngừng nhận record mới, gửi nốt các batch còn lại, chờ kết quả tối đa thời gian cho trước, rồi đóng kết nối và sender thread. `close()` không tham số chờ tới `Long.MAX_VALUE` mili giây.

Producer là `AutoCloseable` nên dùng được trong try-with-resources cho script; trong service, producer sống suốt vòng đời ứng dụng và được đóng khi ứng dụng tắt (Spring tự gọi `destroy()` của `DefaultKafkaProducerFactory`).

Producer **an toàn khi dùng từ nhiều thread**. Đã thử 8 thread cùng gửi 8.000 record qua một producer: không lỗi, cả 8.000 record được gửi. Tạo một producer mỗi request là lãng phí: mỗi producer mới phải kết nối và lấy metadata lại (lần đầu 192 ms như mục 3.1), và giữ kết nối riêng tới mọi broker.

**Hệ quả thực tế:** một producer cho mỗi cấu hình (không phải mỗi request), dùng chung từ mọi thread, đóng một lần khi tắt service với thời hạn hợp lý.

Sơ đồ dưới đây tóm tắt toàn bộ vòng đời một lần gửi, gồm cả nhánh broker không trả lời.

```flow
title: Một lần send() đi qua bộ đệm và sender thread
actors: Thread request, RecordAccumulator, Sender thread, Broker leader
Thread request -> Thread request: metadata của order-events đã có? có; serialize; partition 1 | Lần đầu tới topic: chờ metadata, tối đa max.block.ms.
Thread request -> RecordAccumulator: thêm record vào batch của partition 1 | Bộ đệm đầy thì chờ chỗ trống, tối đa max.block.ms.
RecordAccumulator --> Thread request: Future (send() trả về sau khoảng 80 µs) | Record chưa tới broker.
Sender thread -> RecordAccumulator: batch nào sẵn sàng? batch partition 1 quá linger.ms
Sender thread -> Broker leader: ProduceRequest (batch của mọi partition có leader ở broker này)
Broker leader --> Sender thread: thành công: offset 812
Sender thread -> Sender thread: hoàn tất Future, chạy callback | Callback chạy trên sender thread: callback chậm làm chậm mọi record sau.
Sender thread -> Broker leader: (nhánh lỗi) request quá request.timeout.ms
Sender thread -> RecordAccumulator: đưa batch về hàng để thử lại sau retry.backoff.ms | Thử lại tới khi quá delivery.timeout.ms thì future lỗi TimeoutException.
note: Thread request chỉ bị chặn ở hai chỗ: chờ metadata và chờ bộ đệm; mọi lỗi sau đó chỉ thấy qua Future hoặc callback
```

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Code dùng Java 21 và `kafka-clients` 4.1.1; với Spring Kafka, các cấu hình tương ứng đặt dưới `spring.kafka.producer.*`.

### 4.1 Một producer dùng chung cho cả service

Bối cảnh: sửa sự cố "mỗi request tạo một producer".

```java
import org.apache.kafka.clients.producer.*;
import org.apache.kafka.common.serialization.StringSerializer;
import java.time.Duration;
import java.util.Properties;

public final class KafkaProducers {

    public static Producer<String, String> orderEventsProducer(String bootstrap) {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ProducerConfig.CLIENT_ID_CONFIG, "order-service-events");      // tên trong metric và log broker
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");                             // mặc định, ghi rõ để không ai đổi nhầm
        p.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "lz4");
        p.put(ProducerConfig.LINGER_MS_CONFIG, 10);
        p.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 1_000);                     // không chặn thread request quá 1 giây
        p.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, 30_000);             // báo lỗi cho mình sau 30 giây thử lại
        p.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, 10_000);
        return new KafkaProducer<>(p);
    }
}
```

Producer này được tạo **một lần** khi service khởi động (một bean singleton), dùng chung bởi mọi thread request. Nếu cần cấu hình khác (ví dụ producer transaction cho một luồng riêng), tạo producer thứ hai, không phải producer mỗi request.

`client.id` có ý nghĩa: broker ghi nó vào log request và quota; metric của producer mang tag `client-id`, dễ biết producer nào đang gặp lỗi.

### 4.2 Gửi có callback, không chặn sender thread

Bối cảnh: sửa sự cố "sự kiện mất im lặng" và "callback chậm làm chậm gửi".

```java
public final class OrderEventSender {
    private final Producer<String, String> producer;
    private final ExecutorService failureHandler = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("kafka-send-failures").factory());
    private final MeterRegistry metrics;

    public CompletableFuture<RecordMetadata> send(String orderId, String eventType, String json) {
        var record = new ProducerRecord<>("order-events", orderId, json);
        record.headers().add("eventType", eventType.getBytes(StandardCharsets.UTF_8));
        var result = new CompletableFuture<RecordMetadata>();
        try {
            producer.send(record, (meta, ex) -> {
                if (ex == null) {
                    result.complete(meta);                               // nhẹ: không I/O trên sender thread
                } else {
                    metrics.counter("order_event_send_failed", "error", ex.getClass().getSimpleName()).increment();
                    failureHandler.execute(() -> persistForRetry(record, ex));   // việc nặng: thread khác
                    result.completeExceptionally(ex);
                }
            });
        } catch (SerializationException e) {                               // lỗi đồng bộ: dữ liệu sai, không thử lại
            result.completeExceptionally(e);
        }
        return result;
    }
}
```

Các điểm then chốt:

- **Luôn có callback** cho sự kiện nghiệp vụ. Lỗi `RecordTooLargeException`, `TimeoutException`, `BufferExhaustedException` đều đi qua đây.
- **Việc nặng khi lỗi** (ghi database, gọi API cảnh báo) chạy trên executor riêng; callback chỉ tăng metric và chuyển việc.
- **`SerializationException`** được ném đồng bộ từ `send()`, xử lý riêng.
- Trả `CompletableFuture` cho caller nào muốn chờ, mà không bắt mọi caller phải chờ.

Với Spring Kafka, `KafkaTemplate.send()` trả về `CompletableFuture<SendResult>`; `whenComplete` của nó cũng chạy trên sender thread (trừ khi dùng `whenCompleteAsync`), nên quy tắc "callback nhẹ" giữ nguyên.

### 4.3 Không để Kafka kéo sập API

Bối cảnh: sửa sự cố "broker treo, Tomcat cạn thread".

Ba lớp bảo vệ:

1. **`max.block.ms` nhỏ** (1 giây ở mục 4.1): trong trường hợp xấu nhất, mỗi request chỉ chặn 1 giây thay vì 60 giây.
2. **Không gửi Kafka trực tiếp trong transaction của API** cho sự kiện quan trọng: ghi sự kiện vào bảng outbox cùng transaction với đơn hàng, một relay gửi lên Kafka (bài [Outbox và CDC](kafka-outbox-cdc)). API hoàn toàn không phụ thuộc vào tình trạng của Kafka.
3. **Theo dõi và cắt sớm**: nếu metric `buffer-available-bytes` gần 0 hoặc tỉ lệ lỗi gửi tăng, chuyển sang chế độ "ghi outbox, không gửi trực tiếp" hoặc trả lỗi nhanh cho tính năng không quan trọng.

Thử nghiệm ở mục 3.6 cho thấy vì sao lớp 1 cần thiết: với broker treo, tổng thời gian chặn tỉ lệ thuận với `max.block.ms` × số lần gửi. 200 thread × 60 giây là toàn bộ API đứng trong một phút; 200 thread × 1 giây vẫn đau nhưng hồi phục được.

### 4.4 Làm nóng metadata khi khởi động

Bối cảnh: sửa sự cố "request đầu tiên sau deploy chậm" và phát hiện sớm topic sai tên.

```java
@Component
class KafkaProducerWarmup implements ApplicationListener<ApplicationReadyEvent> {
    private final Producer<String, String> producer;

    @Override
    public void onApplicationEvent(ApplicationReadyEvent e) {
        for (String topic : List.of("order-events", "payment-commands")) {
            List<PartitionInfo> parts = producer.partitionsFor(topic);    // lấy metadata, chặn tối đa max.block.ms
            log.info("Kafka topic {} có {} partition", topic, parts.size());
        }
    }
}
```

`partitionsFor()` buộc producer lấy metadata ngay; nếu topic không tồn tại, nó ném `TimeoutException` sau `max.block.ms`, và service có thể từ chối báo "sẵn sàng" (readiness probe) thay vì nhận lưu lượng rồi thất bại ở request đầu tiên. Đặt bước này trước khi readiness chuyển sang `UP` để load balancer chỉ gửi request tới pod đã nóng.

### 4.5 Tắt service không mất record

Bối cảnh: sửa sự cố "deploy làm mất vài sự kiện cuối".

Trong một service thuần Java:

```java
Runtime.getRuntime().addShutdownHook(new Thread(() -> {
    log.info("Đóng producer, gửi nốt record trong bộ đệm");
    producer.close(Duration.ofSeconds(10));       // gửi nốt, chờ tối đa 10 giây
}));
```

Với Spring Boot, `DefaultKafkaProducerFactory` đóng producer khi context đóng; việc cần làm là cho context **có thời gian** để đóng:

```yaml
server:
  shutdown: graceful                     # ngừng nhận request mới, chờ request đang chạy
spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s
```

Và trên Kubernetes, `terminationGracePeriodSeconds` lớn hơn tổng thời gian này (ví dụ 30 giây). Nếu pod bị `SIGKILL` trước khi `close()` xong, record trong bộ đệm mất: với sự kiện quan trọng, đó thêm một lý do dùng outbox.

### 4.6 Metric cần theo dõi

Bối cảnh: phát hiện vấn đề của producer trước khi người dùng thấy.

`KafkaProducer.metrics()` cung cấp hàng trăm metric; Micrometer (`KafkaClientMetrics`) hoặc Spring Boot Actuator xuất chúng ra Prometheus. Các metric quan trọng nhất:

| Metric (`producer-metrics`) | Ý nghĩa | Đáng lo khi |
|---|---|---|
| `record-error-rate` | Record lỗi mỗi giây (sau mọi lần thử) | > 0 |
| `record-retry-rate` | Lần thử lại mỗi giây | Tăng đột ngột |
| `buffer-available-bytes` | Bộ đệm còn trống | Gần 0 |
| `bufferpool-wait-time-ns-total` | Tổng thời gian thread chờ bộ đệm | Tăng: `send()` đang bị chặn |
| `metadata-wait-time-ns-total` | Tổng thời gian chờ metadata | Tăng sau khởi động |
| `request-latency-avg` / `-max` | Thời gian một request tới broker | Tăng: broker chậm |
| `batch-size-avg`, `records-per-request-avg` | Hiệu quả gom batch | Rất nhỏ: `linger.ms` quá thấp |
| `compression-rate-avg` | Tỉ lệ nén | Gần 1 với dữ liệu JSON: kiểm tra cấu hình nén |

Ví dụ đăng ký với Micrometer:

```java
new KafkaClientMetrics(producer).bindTo(meterRegistry);   // io.micrometer.core.instrument.binder.kafka
```

Cảnh báo tối thiểu: `record-error-rate > 0` trong 5 phút, và thời gian chờ bộ đệm tăng.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi `send()` là "đã gửi".

### 5.1 Bắn và quên cho sự kiện nghiệp vụ

- **Triệu chứng:** một số sự kiện không bao giờ tới consumer; log của service không có lỗi.
- **Nguyên nhân:** `send()` không callback, future bị bỏ; lỗi gửi chỉ nằm trong future (mục 3.5).
- **Cách phát hiện:** metric `record-error-rate > 0` trong khi log sạch.
- **Cách sửa:** luôn có callback hoặc xử lý future; lưu lại record lỗi để thử lại; outbox cho sự kiện quan trọng.

### 5.2 Callback làm việc nặng

- **Triệu chứng:** độ trễ gửi tăng vọt dù broker khoẻ; `request-latency` thấp nhưng future hoàn tất chậm.
- **Nguyên nhân:** callback ghi log đồng bộ, gọi database hoặc API trên sender thread (mục 3.5; đo được: 10 callback 200 ms làm record khác chờ 1,6 giây).
- **Cách phát hiện:** thread dump thấy `kafka-producer-network-thread` đang ở trong code nghiệp vụ.
- **Cách sửa:** callback chỉ tăng metric và chuyển việc sang executor riêng.

### 5.3 send() chặn thread request 60 giây

- **Triệu chứng:** khi Kafka có vấn đề, API không liên quan cũng timeout; thread pool của web server cạn.
- **Nguyên nhân:** `max.block.ms` mặc định 60 giây; bộ đệm đầy hoặc metadata không lấy được (mục 3.6).
- **Cách phát hiện:** thread dump thấy nhiều thread request chờ trong `BufferPool.allocate` hoặc `waitOnMetadata`.
- **Cách sửa:** `max.block.ms` nhỏ cho producer dùng trong request; outbox; theo dõi `buffer-available-bytes`.

### 5.4 Tạo producer cho mỗi lần gửi

- **Triệu chứng:** mỗi lần gửi mất hàng trăm mili giây; broker có hàng nghìn kết nối mở và đóng liên tục; rò rỉ thread nếu quên `close()`.
- **Nguyên nhân:** producer mới phải kết nối, lấy metadata, khởi tạo sender thread (mục 3.8).
- **Cách phát hiện:** metric số kết nối của broker; log "Instantiated an idempotent producer" lặp lại liên tục.
- **Cách sửa:** một producer singleton cho mỗi cấu hình, dùng chung từ mọi thread.

### 5.5 Gửi tới topic không tồn tại

- **Triệu chứng:** mỗi lần gửi chặn đúng `max.block.ms` rồi lỗi `Topic ... not present in metadata`.
- **Nguyên nhân:** tên topic gõ sai hoặc topic chưa được tạo ở môi trường mới; tự tạo topic đã tắt (mục 3.1).
- **Cách phát hiện:** lỗi trong callback; metric `metadata-wait-time` tăng.
- **Cách sửa:** tạo topic bằng code hoặc hạ tầng trước khi deploy; làm nóng metadata khi khởi động và chặn readiness nếu thiếu topic.

:::pitfall Gọi get() trong callback
`producer.send(r2).get()` bên trong callback của `r1` chạy trên sender thread, mà chỉ sender thread mới hoàn tất được future của `r2`: thread tự chờ chính nó cho tới khi `delivery.timeout.ms` hết. Không chặn trong callback; nếu cần gửi tiếp, gửi bất đồng bộ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng producer.

**Cách gửi:**

| Cách | Mất lỗi | Thông lượng | Độ trễ caller | Hợp khi |
|---|---|---|---|---|
| Bắn và quên | Có | Cao | Thấp | Metric, log không quan trọng |
| Callback | Không | Cao | Thấp | Mặc định cho sự kiện nghiệp vụ |
| `get()` từng record | Không | Thấp | Cao | Script, job nhỏ, cần kết quả ngay |
| Outbox + relay | Không | Cao | Thấp, không phụ thuộc Kafka | Sự kiện phải đi cùng transaction database |

**Cấu hình thời gian cho producer trong đường request:**

| Cấu hình | Mặc định | Gợi ý trong API | Lý do |
|---|---|---|---|
| `max.block.ms` | 60.000 | 500–2.000 | Không chặn thread request lâu |
| `delivery.timeout.ms` | 120.000 | 30.000–120.000 | Muốn biết lỗi để xử lý sau bao lâu |
| `linger.ms` | 5 | 5–20 | Batch lớn hơn, độ trễ thêm vài ms |

**Một hay nhiều producer:**

| | Một producer dùng chung | Nhiều producer |
|---|---|---|
| Kết nối, metadata | Một bộ | Nhân lên |
| Gom batch | Tốt nhất | Kém hơn |
| Cô lập | Một topic chậm ảnh hưởng chung bộ đệm | Cô lập được |
| Khi nào nhiều | Cấu hình khác nhau (transaction, acks khác), cần cô lập topic ồn | |

**Cây quyết định nhanh:**

```text
Gửi sự kiện từ một service?
├─ Sự kiện phải nhất quán với ghi database      → outbox + relay
├─ Gửi trực tiếp trong request
│    ├─ một producer singleton, dùng chung mọi thread
│    ├─ callback nhẹ, việc nặng sang executor
│    ├─ max.block.ms nhỏ (≤ 1–2 s)
│    └─ làm nóng metadata trước khi readiness UP
├─ Script/job một lần                            → try-with-resources, get() hoặc flush() cuối job
└─ Tắt service                                   → close(Duration) trong shutdown, grace period đủ dài
```

## 7. Góc phỏng vấn

Câu hỏi về producer thường bắt đầu bằng "send() đồng bộ hay bất đồng bộ" và đi tới "Kafka chết thì service của bạn ra sao". Người phỏng vấn muốn thấy bạn biết record nằm ở đâu giữa `send()` và broker.

:::interview "KafkaProducer.send() hoạt động thế nào? Đồng bộ hay bất đồng bộ?"
**Cấu trúc câu trả lời:**

1. `send()` chạy trên thread gọi: lấy metadata (nếu chưa có), serialize, chọn partition, thêm vào batch trong bộ đệm, trả `Future` ngay.
2. Một sender thread nền gom batch theo broker và gửi; batch được gửi khi đầy hoặc quá `linger.ms`.
3. Kết quả đến qua future hoặc callback; callback chạy trên sender thread nên phải nhẹ.
4. `send()` chỉ chặn khi chờ metadata hoặc chờ bộ đệm, tối đa `max.block.ms` (mặc định 60 giây).
5. Thử lại tự động tới `delivery.timeout.ms`; producer an toàn đa luồng, dùng một instance cho cả service.

**Điểm cộng:** lỗi bộ đệm và thiếu metadata trả qua future, không ném; `flush()`/`close()` khi tắt; `linger.ms` mặc định 5 ms từ Kafka 4.0; metric `record-error-rate`, `buffer-available-bytes`.

**Câu trả lời bị trừ điểm:** "send() là bất đồng bộ nên không bao giờ chặn".
:::

:::interview "Kafka cluster gặp sự cố. API đặt hàng của bạn có bị ảnh hưởng không?"
**Trả lời:** nếu API gọi `send()` trực tiếp với cấu hình mặc định, có: khi bộ đệm 32 MB đầy hoặc metadata không lấy được, mỗi `send()` chặn thread request tới 60 giây, thread pool cạn và mọi endpoint đều chậm. Giảm `max.block.ms` xuống khoảng 1 giây để giới hạn thiệt hại, theo dõi `buffer-available-bytes`, và với sự kiện quan trọng thì ghi outbox trong transaction database để API không phụ thuộc vào Kafka; relay gửi khi Kafka hồi phục.

**Câu trả lời bị trừ điểm:** "send() bất đồng bộ nên API không sao".
:::

## Key takeaways

- `send()` chỉ đưa record vào bộ đệm và trả Future; sender thread gửi sau, lỗi chỉ thấy qua Future hoặc callback.
- `send()` chặn khi chờ metadata hoặc bộ đệm đầy, tối đa `max.block.ms` (mặc định 60 giây): giảm nó cho producer trong API.
- Callback chạy trên sender thread duy nhất; callback chậm làm chậm mọi lần gửi, việc nặng chuyển sang executor.
- Một producer singleton an toàn đa luồng cho cả service; làm nóng metadata trước khi nhận lưu lượng.
- Đóng producer bằng `close(Duration)` khi tắt và cho đủ thời gian; sự kiện quan trọng dùng outbox.
