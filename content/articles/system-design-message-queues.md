---
id: art-system-design-message-queues
slug: system-design-message-queues
title: "Message queue: queue và pub/sub, ack, giao lại, DLQ, thứ tự và các mức giao nhận"
summary: "Hàng đợi tin nhắn hoạt động thế nào: queue và pub/sub, ack và giao lại khi consumer chết, at-most/at-least/exactly-once, giữ thứ tự theo khoá, dead letter queue cho message lỗi, và theo dõi consumer lag."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 28
tags: [message-queue, pub-sub, kafka, rabbitmq, ack, dead-letter-queue, ordering, delivery-semantics]
updatedAt: 2026-12-05
relatedQuestions: [q-system-design-16, q-system-design-17, q-system-design-18]
relatedArticles: [system-design-communication, system-design-idempotency, system-design-saga-outbox, system-design-flash-sale, kafka-fundamentals, system-design-notification-system, system-design-news-feed, system-design-background-jobs, system-design-event-driven-microservices, system-design-dead-letter-queue]
---

Đưa việc ra hàng đợi giải quyết được độ trễ và đỉnh tải (bài [Giao tiếp giữa các service](system-design-communication)), nhưng mở ra một loạt câu hỏi mới: message có thể mất không, có thể tới hai lần không, có tới đúng thứ tự không, và một message lỗi có làm tắc cả hàng đợi không. Câu trả lời phụ thuộc vào cách broker giữ message và cách consumer báo đã xử lý. Bài này đi qua các cơ chế đó, dùng Kafka làm ví dụ chính và ghi chú khác biệt với RabbitMQ.

## 1. Tổng quan: message queue là gì và tại sao cần

Mục này trả lời: message queue giải quyết vấn đề gì, có những mô hình nào, và khi nào không nên dùng.

### 1.1 Vấn đề cần giải quyết

Sau khi chuyển email xác nhận và đặt vận chuyển ra hàng đợi, **ShopNow** gặp loạt sự cố mới:

- Một bản deploy của shipping service khởi động lại giữa lúc xử lý: 37 đơn không bao giờ được đặt vận chuyển, trong khi một số đơn khác được đặt **hai lần**.
- Một sự kiện `OrderPlaced` có địa chỉ chứa ký tự lạ làm shipping service ném exception. Message đó được thử lại vô hạn, và **mọi** đơn phía sau nó trong cùng partition bị kẹt suốt 3 giờ.
- Sự kiện `OrderCancelled` của đơn 5001 được xử lý **trước** `OrderPaid` của cùng đơn; kho nhận lệnh xuất hàng cho một đơn đã huỷ.
- Đội điểm thưởng muốn nhận cùng sự kiện `OrderPlaced` mà email service đang dùng, nhưng hàng đợi hiện tại chỉ giao mỗi message cho **một** bên.

### 1.2 Message queue là gì

**Message broker** là hệ thống trung gian nhận message từ **producer**, lưu lại, và giao cho **consumer**. Có hai mô hình giao nhận:

- **Queue** (điểm tới điểm): mỗi message được giao cho **một** trong các consumer đang nghe hàng đợi đó (*competing consumers*). Thêm consumer là chia việc nhanh hơn.
- **Pub/sub** (xuất bản và đăng ký): mỗi message được giao cho **mọi** nhóm đăng ký; trong mỗi nhóm, các consumer lại chia việc như queue.

Hai họ broker phổ biến làm việc khác nhau bên dưới:

- **RabbitMQ** (broker kiểu hàng đợi): producer gửi tới *exchange*, exchange định tuyến vào một hoặc nhiều *queue*; message bị **xoá** khỏi queue khi consumer ack.
- **Kafka** (broker kiểu nhật ký): message được **nối vào cuối** một nhật ký (topic, chia thành các *partition*) và **giữ lại** theo thời hạn (ví dụ 7 ngày), kể cả khi đã đọc. Mỗi nhóm consumer tự ghi nhớ đã đọc tới vị trí (*offset*) nào; đọc không xoá gì.

Hình dung hai kiểu hộp thư. RabbitMQ là hộp thư bưu điện: thư được bỏ vào ngăn của người nhận, người nhận lấy ra là thư rời khỏi hộp. Kafka là một cuốn sổ ghi chép chung: mọi sự kiện được ghi nối tiếp vào sổ, mỗi phòng ban có một cái kẹp đánh dấu đã đọc tới trang nào; phòng kế toán đọc tới trang 40, phòng kho đọc tới trang 52, và cuốn sổ không bị xé trang nào.

```text
 Kafka topic "order-placed", 3 partition, giữ 7 ngày
   partition 0: [m0][m3][m6][m9] ...      nhóm email:   offset 9 | nhóm loyalty: offset 6
   partition 1: [m1][m4][m7] ...          nhóm email:   offset 7 | nhóm loyalty: offset 7
   partition 2: [m2][m5][m8] ...          nhóm email:   offset 8 | nhóm loyalty: offset 2  (đang chậm)
```

### 1.3 Dùng để làm gì

- **Tách thời gian** giữa bên gửi và bên xử lý: email, vận chuyển, điểm thưởng chạy sau khi đơn đã đặt.
- **Hấp thụ đỉnh tải**: 11/11 có 500 đơn/giây, consumer xử lý 100/giây, hàng đợi giữ phần dư và xử lý dần.
- **Phát sự kiện cho nhiều bên** (pub/sub): một `OrderPlaced`, năm service quan tâm, không service nào phải biết các service kia.
- **Phát lại dữ liệu** (Kafka): service mới đọc lại sự kiện của 7 ngày qua để dựng dữ liệu của nó.

### 1.4 Vì sao dùng (và khi nào không)

| Tiêu chí | RabbitMQ | Kafka |
|---|---|---|
| Mô hình | Hàng đợi, định tuyến linh hoạt | Nhật ký có partition, giữ lại sau khi đọc |
| Thông lượng | Cao | Rất cao (hàng trăm nghìn tới hàng triệu message/giây mỗi cụm) |
| Thứ tự | Trong một queue với một consumer | Trong một partition |
| Đọc lại message cũ | Không (đã ack là mất) | Có, trong thời hạn giữ |
| Thử lại từng message, trì hoãn, ưu tiên | Có sẵn | Phải tự dựng (topic thử lại) |
| Hợp với | Hàng đợi công việc, định tuyến phức tạp | Luồng sự kiện, nhiều bên đọc, phát lại |

**Khi nào không nên dùng hàng đợi:** người gọi cần kết quả ngay (bài [Giao tiếp giữa các service](system-design-communication)); lưu lượng nhỏ và một bảng database làm hàng đợi (`FOR UPDATE SKIP LOCKED`, bài [Khoá trong database](database-locking)) đã đủ; đội chưa sẵn sàng vận hành thêm một hệ thống phân tán.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Giao tiếp giữa các service](system-design-communication) (đồng bộ và bất đồng bộ), [Idempotency](system-design-idempotency) (consumer chịu trùng lặp).

- **Mục 2**: thuật ngữ.
- **Mục 3**: queue và pub/sub bên trong broker; ack và giao lại; ba mức giao nhận; giữ thứ tự theo khoá; message lỗi và DLQ; backpressure và consumer lag.
- **Mục 4**: cấu hình producer và consumer Kafka trong Spring Boot cho ShopNow, xử lý lỗi kèm DLQ, phát lại message từ DLQ, đọc consumer lag.
- **Mục 5–6**: các bẫy; chọn broker và mức giao nhận.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao message có thể mất hoặc trùng ở từng bước, cấu hình được consumer không làm mất và không tắc, và giữ được thứ tự cho các sự kiện của cùng một đơn hàng.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Topic / queue** | Kênh chứa message cùng loại | `order-placed` |
| **Partition** (Kafka) | Một nhật ký con của topic; đơn vị song song và đơn vị giữ thứ tự | Topic có 12 partition |
| **Offset** (Kafka) | Vị trí của message trong partition; nhóm consumer ghi nhớ offset đã xử lý | Nhóm `email` ở offset 9.214 |
| **Consumer group** | Nhóm consumer cùng chia nhau một topic; mỗi partition thuộc một consumer trong nhóm | `email-service`, `loyalty-service` |
| **Ack / commit** | Consumer báo broker đã xử lý xong | RabbitMQ `basicAck`, Kafka commit offset |
| **Redelivery** | Broker giao lại message chưa được ack | Consumer chết giữa chừng |
| **Message key** | Khoá quyết định partition của message | `orderId` |
| **Dead letter queue (DLQ)** | Nơi chứa message xử lý lỗi quá số lần cho phép | `order-placed-dlt` |
| **Consumer lag** | Số message đã có nhưng nhóm consumer chưa xử lý | Lag 120.000 |
| **Rebalance** (Kafka) | Chia lại partition giữa các consumer khi nhóm thay đổi | Thêm một pod consumer |

**Mô hình tư duy:** mọi đảm bảo của hàng đợi được quyết định bởi **thứ tự của hai việc** ở consumer: xử lý message và báo đã xử lý. Báo trước rồi xử lý: có thể **mất**. Xử lý trước rồi báo: có thể **trùng**. Không có thứ tự nào cho "không mất và không trùng" nếu không có thêm cơ chế ở tầng nghiệp vụ.

## 3. Cơ chế hoạt động

Mục này đi qua cách broker giao message, điều gì xảy ra khi consumer chết, các mức giao nhận, thứ tự, message lỗi và tình trạng consumer không theo kịp.

### 3.1 Queue và pub/sub bên trong broker

**Kafka** cài cả hai mô hình bằng consumer group:

1. Producer gửi message vào topic; message được nối vào cuối **một** partition (mục 3.4 nói chọn partition thế nào).
2. Mỗi **consumer group** nhận **toàn bộ** message của topic: nhóm `email-service` và nhóm `loyalty-service` mỗi nhóm thấy mọi `OrderPlaced`. Đây là pub/sub.
3. **Trong một nhóm**, mỗi partition được giao cho **đúng một** consumer; một consumer có thể giữ nhiều partition. Các consumer trong nhóm chia việc như competing consumers.
4. Số consumer **có việc** trong một nhóm tối đa bằng số partition: topic 12 partition, nhóm chạy 20 pod thì 8 pod ngồi không.
5. Consumer đọc theo offset tăng dần và định kỳ **commit** offset đã xử lý vào một topic nội bộ (`__consumer_offsets`). Khởi động lại thì đọc tiếp từ offset đã commit.

**RabbitMQ** tách hai mô hình rõ hơn: một queue với nhiều consumer là competing consumers; muốn pub/sub thì producer gửi tới một exchange kiểu `fanout` hoặc `topic`, exchange sao chép message vào **mỗi** queue gắn với nó (một queue cho email, một queue cho điểm thưởng). Message bị xoá khỏi queue khi được ack.

Hệ quả thực tế cho ShopNow: đội điểm thưởng muốn nhận `OrderPlaced` chỉ cần tạo **consumer group mới** đọc cùng topic (Kafka), hoặc một **queue mới** gắn vào exchange (RabbitMQ). Producer không đổi gì. Số partition đặt lúc tạo topic là **trần song song** của mỗi nhóm consumer, nên chọn dư ra cho tải tương lai (mục 4.1).

### 3.2 Ack và giao lại khi consumer chết

Sự cố đầu tiên ở mục 1.1 nằm ở đây. Sơ đồ dưới đây cho thấy consumer chết giữa lúc xử lý:

```flow
title: Consumer chết sau khi xử lý nhưng trước khi commit: message được giao lại
actors: Kafka, Shipping consumer A, Hãng vận chuyển, Shipping consumer B
Kafka -> Shipping consumer A: poll: offset 200..209 (10 đơn) | Consumer lấy một lô message.
Shipping consumer A -> Hãng vận chuyển: đặt vận chuyển đơn 200..205 | Đã xử lý 6 đơn.
note Shipping consumer A: pod bị tắt (deploy), chưa commit offset | Offset đã commit vẫn là 200.
Kafka -> Kafka: rebalance: giao partition cho consumer B | Sau khi phát hiện A rời nhóm.
Kafka -> Shipping consumer B: poll từ offset đã commit: 200..209 | B không biết A đã làm gì.
Shipping consumer B -> Hãng vận chuyển: đặt vận chuyển đơn 200..209 | Đơn 200..205 bị đặt lần hai.
Shipping consumer B -> Kafka: commit offset 210
note: Nếu A commit 210 ngay khi poll rồi mới xử lý, thì chết giữa chừng làm 206..209 không bao giờ được xử lý
```

Các chi tiết quyết định hành vi:

1. **Khi nào commit.** Kafka client có chế độ tự commit (`enable.auto.commit=true`, mặc định của Kafka client, mỗi 5 giây): offset được commit theo thời gian, **không** theo việc xử lý xong. Spring Kafka mặc định **tắt** tự commit của client và để container commit sau khi listener xử lý xong (chế độ `BATCH`: sau khi xử lý hết lô của một lần poll; `RECORD`: sau từng message).
2. **Phát hiện consumer chết.** Consumer gửi heartbeat; mất heartbeat quá `session.timeout.ms` (mặc định 45 giây từ Kafka 3.0) thì bị loại khỏi nhóm. Ngoài ra, nếu giữa hai lần poll cách nhau quá `max.poll.interval.ms` (mặc định 5 phút), consumer cũng bị coi là chết và partition bị giao cho người khác, dù nó vẫn đang xử lý. Lô 500 message (`max.poll.records` mặc định) mà mỗi message gọi API chậm 1 giây là đủ vượt ngưỡng này, dẫn tới rebalance liên tục và xử lý trùng.
3. **RabbitMQ** tương tự: consumer dùng **ack thủ công** (ack sau khi xử lý); kết nối đứt khi còn message chưa ack thì broker đưa chúng trở lại queue. Tham số `prefetch` giới hạn số message chưa ack mà một consumer giữ cùng lúc, tránh một consumer ôm quá nhiều việc rồi chết.

Hệ quả thực tế: với consumer viết đúng (xử lý rồi mới commit), message **không mất** nhưng **có thể tới nhiều lần**, nhất là quanh lúc deploy và rebalance. Consumer phải idempotent (bài [Idempotency](system-design-idempotency)).

### 3.3 Ba mức giao nhận

| Mức | Cách đạt được | Mất message? | Trùng message? | Dùng khi |
|---|---|---|---|---|
| **At-most-once** | Commit/ack trước, xử lý sau; producer không thử lại | Có thể | Không | Số liệu chấp nhận mất (log truy cập, metric) |
| **At-least-once** | Xử lý trước, commit sau; producer thử lại khi lỗi | Không | Có thể | Mặc định cho dữ liệu nghiệp vụ, kèm consumer idempotent |
| **Exactly-once** | Không đạt được ở tầng truyền tải nói chung; đạt được trong phạm vi hẹp | | | Xem bên dưới |

"Exactly-once" có hai nghĩa hay bị lẫn:

1. **Exactly-once trong Kafka**: producer idempotent (`enable.idempotence=true`, mặc định từ Kafka 3.0) chống ghi trùng do producer tự thử lại; **transaction** của Kafka cho phép một ứng dụng đọc từ topic A, ghi kết quả vào topic B và commit offset của A **nguyên tử**; consumer phía sau đọc với `isolation.level=read_committed` chỉ thấy kết quả đã commit. Đúng **chỉ khi** mọi đầu vào và đầu ra đều nằm trong Kafka.
2. **Exactly-once về mặt nghiệp vụ**: hiệu ứng (đặt vận chuyển, cộng điểm, gửi email) xảy ra đúng một lần. Kafka không kiểm soát được lời gọi tới hãng vận chuyển hay database của bạn. Cách duy nhất là **at-least-once cộng consumer idempotent**.

Hệ quả thực tế: khi ai đó nói "dùng Kafka exactly-once nên không lo trùng", hỏi lại "tác dụng của consumer có nằm hoàn toàn trong Kafka không"; với gần như mọi consumer gọi database hay API ngoài, câu trả lời là không.

### 3.4 Thứ tự: theo partition, theo khoá

Sự cố `OrderCancelled` tới trước `OrderPaid` (mục 1.1) đến từ việc hai sự kiện của **cùng một đơn** rơi vào hai partition khác nhau và được hai consumer xử lý song song.

Kafka chỉ đảm bảo thứ tự **trong một partition**. Partition của message được chọn như sau:

1. Message có **khoá**: partition = `hash(khoá) mod số_partition` (bộ chia mặc định dùng hàm băm murmur2). Mọi message cùng khoá luôn vào cùng partition, nên cùng thứ tự.
2. Message **không có khoá**: được rải giữa các partition (từ Kafka 2.4, theo lô "dính" vào một partition rồi chuyển sang partition khác), không có thứ tự giữa chúng.

Quy tắc cho ShopNow: mọi sự kiện của một đơn (`OrderPlaced`, `OrderPaid`, `OrderCancelled`) dùng **cùng khoá là mã đơn**, nên đi vào cùng partition, được cùng một consumer xử lý theo đúng thứ tự gửi.

Những thứ phá thứ tự dù đã dùng khoá:

- **Tăng số partition** của topic: `hash mod N` đổi khi N đổi, các message mới của một đơn có thể sang partition khác trong khi message cũ còn chưa xử lý ở partition cũ. Chọn đủ số partition từ đầu; nếu phải tăng, chấp nhận một khoảng thời gian thứ tự không được đảm bảo.
- **Thử lại bằng cách gửi lại vào cuối topic** (hoặc vào topic thử lại riêng): message lỗi của đơn 5001 đi vòng ra sau, message tiếp theo của cùng đơn được xử lý trước nó.
- **Xử lý song song bên trong consumer** (một consumer lấy lô rồi đẩy vào thread pool): cùng partition nhưng các message chạy song song, mất thứ tự.
- **RabbitMQ với nhiều consumer trên một queue**: message được chia cho các consumer và xử lý song song; message bị trả lại queue (requeue) có thể được giao sau những message mới hơn.

Giữ thứ tự **toàn cục** (mọi đơn theo một thứ tự) nghĩa là một partition, một consumer, không song song, nên gần như không bao giờ cần; thứ tự **theo thực thể** (theo đơn, theo khách) là đủ cho nghiệp vụ.

### 3.5 Message lỗi và dead letter queue

Sự cố thứ hai ở mục 1.1: một message luôn lỗi (*poison message*) làm tắc partition, vì Kafka consumer chỉ tiến lên khi xử lý xong message hiện tại. Cách xử lý chuẩn là thử lại có giới hạn rồi chuyển message sang một chỗ riêng:

```flow
title: Message lỗi được thử lại có giới hạn rồi chuyển sang DLQ
actors: Kafka order-placed, Shipping consumer, Kafka order-placed-dlt
Kafka order-placed -> Shipping consumer: message offset 812 (địa chỉ có ký tự lạ)
Shipping consumer -> Shipping consumer: xử lý: ném AddressParseException | Lỗi do dữ liệu, thử lại bao nhiêu lần cũng lỗi.
Shipping consumer -> Shipping consumer: thử lại sau 1 s, 2 s, 4 s | Lỗi tạm thời (mạng) thường hết sau vài lần thử.
Shipping consumer -> Kafka order-placed-dlt: gửi message kèm header lỗi | Hết số lần thử: chuyển sang DLQ, kèm tên exception, topic, offset gốc.
Shipping consumer -> Kafka order-placed: commit offset 813 | Partition tiếp tục chạy; các đơn phía sau không bị kẹt.
note: Đội vận hành xem DLQ, sửa dữ liệu hoặc code, rồi phát lại message
```

Các quyết định thiết kế:

1. **Phân biệt lỗi tạm thời và lỗi vĩnh viễn.** Lỗi mạng, timeout, database chập chờn: thử lại có ích. Lỗi dữ liệu (không parse được, vi phạm ràng buộc nghiệp vụ): thử lại vô ích, nên chuyển thẳng sang DLQ không cần chờ.
2. **Thử lại tại chỗ hay qua topic thử lại.** Thử lại **tại chỗ** (consumer chờ rồi thử lại cùng message) giữ thứ tự nhưng **chặn** partition trong lúc chờ; tổng thời gian thử lại phải nhỏ hơn `max.poll.interval.ms`. Thử lại qua **topic riêng** (`order-placed-retry-1m`, `-retry-10m`) không chặn partition nhưng **phá thứ tự** (mục 3.4).
3. **DLQ không phải thùng rác.** Mỗi message trong DLQ là một đơn chưa được đặt vận chuyển. Cần cảnh báo khi DLQ có message, và công cụ để xem và phát lại (mục 4.3).
4. **Với sự kiện cần thứ tự**, chuyển một message sang DLQ rồi xử lý tiếp các message sau của **cùng đơn** có thể sai (xử lý `OrderShipped` khi `OrderPaid` còn nằm trong DLQ). Consumer cần kiểm tra trạng thái hiện tại của thực thể và từ chối (cũng chuyển sang DLQ) các sự kiện không hợp lệ với trạng thái đó.

### 3.6 Backpressure và consumer lag

Hàng đợi hấp thụ đỉnh tải bằng cách **dài ra**. Độ dài đó là **consumer lag**: với Kafka, bằng offset mới nhất của partition trừ offset đã commit của nhóm, cộng trên mọi partition. Lag cho biết:

- **Lag tăng rồi giảm** theo đỉnh tải: bình thường, hàng đợi đang làm đúng việc.
- **Lag tăng mãi**: consumer chậm hơn producer một cách bền vững; sớm muộn message chờ hàng giờ, và với Kafka, message chưa đọc có thể **bị xoá vì hết thời hạn giữ** trước khi được xử lý, tức là **mất**.
- **Lag đứng yên ở một partition**: consumer của partition đó kẹt (message lỗi đang thử lại vô hạn, hoặc consumer treo).

Cách xử lý khi consumer không theo kịp, theo thứ tự nên thử: tối ưu xử lý mỗi message (gom lô ghi database), thêm consumer (tối đa bằng số partition), tăng số partition (với lưu ý thứ tự ở mục 3.4), và cuối cùng là giảm tốc producer hoặc bỏ bớt message không quan trọng. Với RabbitMQ, queue quá dài làm broker tốn bộ nhớ và chậm đi; đặt giới hạn độ dài queue (`x-max-length`) và chính sách khi đầy (từ chối producer, hoặc bỏ message cũ nhất).

## 4. Sử dụng trong thực tế

Phần này cấu hình luồng sự kiện đơn hàng của ShopNow với Kafka và Spring Boot: producer không làm mất, consumer xử lý lỗi kèm DLQ, phát lại từ DLQ và theo dõi lag.

### 4.1 Topic và producer

Tạo topic với số partition đủ cho tải tương lai và đủ bản sao để chịu mất broker:

```bash
kafka-topics.sh --bootstrap-server kafka:9092 --create --topic order-events \
  --partitions 24 --replication-factor 3 \
  --config min.insync.replicas=2 --config retention.ms=604800000      # giữ 7 ngày
```

```yaml
spring:
  kafka:
    bootstrap-servers: kafka-1:9092,kafka-2:9092,kafka-3:9092
    producer:
      acks: all                       # chờ mọi bản sao đồng bộ ghi xong
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.springframework.kafka.support.serializer.JsonSerializer
      properties:
        enable.idempotence: true      # mặc định từ Kafka 3.0; ghi rõ để không bị tắt vô tình
        delivery.timeout.ms: 120000
```

```java
@Component
class OrderEventPublisher {
    private final KafkaTemplate<String, OrderEvent> kafka;

    OrderEventPublisher(KafkaTemplate<String, OrderEvent> kafka) { this.kafka = kafka; }

    void publish(OrderEvent e) {
        kafka.send("order-events", e.orderId(), e)               // khoá = mã đơn: cùng đơn cùng partition
             .whenComplete((result, ex) -> {
                 if (ex != null) log.error("Gửi {} thất bại", e.type(), ex);   // xem mục 5.2 về outbox
             });
    }
}
```

Các điểm quyết định:

1. **24 partition**: đủ cho tối đa 24 consumer song song mỗi nhóm; đặt dư vì tăng số partition sau này phá thứ tự theo khoá (mục 3.4).
2. **`replication-factor 3`, `min.insync.replicas=2`, `acks=all`**: mỗi message có 3 bản; producer chỉ nhận "thành công" khi ít nhất 2 bản đã ghi. Mất một broker không mất message; còn dưới 2 bản đồng bộ thì producer bị từ chối ghi thay vì ghi vào chỗ không an toàn.
3. **Một topic cho mọi sự kiện của đơn** (`order-events` chứa `OrderPlaced`, `OrderPaid`, `OrderCancelled` với trường `type`), không tách mỗi loại một topic: thứ tự chỉ được đảm bảo trong cùng một partition của cùng một topic.
4. **`send` là bất đồng bộ**: lỗi gửi chỉ được biết trong callback. Với sự kiện không được mất, gửi qua outbox (bài [Saga và outbox](system-design-saga-outbox)).

### 4.2 Consumer với thử lại có giới hạn và DLQ

Spring Kafka xử lý lỗi bằng `DefaultErrorHandler`. Mặc định của nó là thử lại 9 lần không chờ rồi ghi log và bỏ qua message; cấu hình lại cho có chờ, phân biệt lỗi, và chuyển sang DLQ:

```java
@Configuration
class KafkaConsumerConfig {

    @Bean
    DefaultErrorHandler errorHandler(KafkaTemplate<Object, Object> template) {
        var recoverer = new DeadLetterPublishingRecoverer(template);     // gửi sang <topic>-dlt, cùng partition
        var backOff = new ExponentialBackOffWithMaxRetries(3);
        backOff.setInitialInterval(1_000);                               // 1 s, 2 s, 4 s
        backOff.setMultiplier(2.0);
        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(AddressParseException.class,  // lỗi dữ liệu: DLQ ngay
                                          IllegalOrderStateException.class);
        return handler;
    }
}
```

```yaml
spring:
  kafka:
    consumer:
      group-id: shipping-service
      auto-offset-reset: earliest            # nhóm mới đọc từ đầu thời hạn giữ, không bỏ qua sự kiện cũ
      max-poll-records: 50                   # lô nhỏ: xử lý xong trước max.poll.interval.ms
      value-deserializer: org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
      properties:
        spring.deserializer.value.delegate.class: org.springframework.kafka.support.serializer.JsonDeserializer
        spring.json.trusted.packages: "vn.shopnow.events"
    listener:
      ack-mode: record                       # commit sau từng message: ít xử lý lại khi chết giữa lô
```

```java
@Component
class ShippingListener {
    @KafkaListener(topics = "order-events")
    void on(OrderEvent e) {
        switch (e) {
            case OrderPaid p      -> shipping.bookIfNotBooked(p.orderId(), p.address());   // idempotent theo mã đơn
            case OrderCancelled c -> shipping.cancelIfBooked(c.orderId());
            default -> { }                                                           // loại khác: không quan tâm
        }
    }
}
```

Các điểm quyết định:

1. **`ErrorHandlingDeserializer`**: JSON hỏng (không đọc được) là poison message nặng nhất, vì lỗi xảy ra **trước** khi tới listener; không có lớp bọc này, consumer kẹt mãi ở message đó. Với lớp bọc, lỗi được giao cho error handler và đi sang DLQ.
2. **Tổng thời gian thử lại tại chỗ** (1 + 2 + 4 = 7 giây) nhân với số message có thể lỗi trong một lô phải nhỏ hơn `max.poll.interval.ms` (5 phút); lô 50 message giữ biên an toàn.
3. **DLQ giữ cùng partition** với message gốc (mặc định của `DeadLetterPublishingRecoverer`) và kèm header chứa tên exception, topic, partition, offset gốc, đủ để điều tra và phát lại. Tên DLQ mặc định là `<topic>-dlt` từ Spring Kafka 3.3 (Spring Boot 3.4 trở lên); các bản 2.8 tới 3.2 dùng `<topic>.DLT`. Khi nâng phiên bản, kiểm tra topic DLQ đã tạo có đúng tên mới không, hoặc truyền destination resolver để tự đặt tên (bài [Xử lý lỗi consumer](kafka-error-handling), mục 4.1).
4. **Listener idempotent** (`bookIfNotBooked`): giao lại sau rebalance không đặt vận chuyển hai lần (mục 3.2).

### 4.3 Xem và phát lại message từ DLQ

Message trong DLQ cần được xử lý, không chỉ được lưu. Quy trình của ShopNow:

1. **Cảnh báo** khi offset mới nhất của `order-events-dlt` tăng (có message mới vào DLQ).
2. **Xem** nội dung và lý do: `kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic order-events-dlt --from-beginning --property print.headers=true --max-messages 20` in kèm header `kafka_dlt-exception-message`.
3. **Sửa nguyên nhân**: sửa dữ liệu nguồn (địa chỉ của đơn) hoặc deploy bản sửa code.
4. **Phát lại** có kiểm soát bằng một endpoint quản trị đọc DLQ và gửi lại vào topic gốc:

```java
@PostMapping("/admin/dlq/order-events/replay")
ReplayReport replay(@RequestParam int maxMessages) {
    List<ConsumerRecord<String, OrderEvent>> records = dlqReader.read("order-events-dlt", maxMessages);
    int sent = 0;
    for (var r : records) {
        kafka.send("order-events", r.key(), r.value());   // cùng khoá: về đúng partition của đơn
        sent++;
    }
    dlqReader.commit(records);                             // chỉ đánh dấu đã đọc sau khi gửi lại xong
    return new ReplayReport(sent);
}
```

Phát lại theo lô nhỏ và quan sát: nếu nguyên nhân chưa được sửa, message quay lại DLQ ngay. Vì consumer idempotent, phát lại một message đã được xử lý một phần là an toàn.

### 4.4 Đọc consumer lag

Công cụ đi kèm Kafka cho lag theo từng partition:

```bash
kafka-consumer-groups.sh --bootstrap-server kafka:9092 --describe --group shipping-service
```

```text
GROUP             TOPIC         PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG    CONSUMER-ID
shipping-service  order-events  0          91204           91210           6      consumer-1-...
shipping-service  order-events  1          88713           88720           7      consumer-1-...
shipping-service  order-events  7          40112           95330           55218  consumer-3-...
```

Cách đọc: hầu hết partition chỉ chậm vài message (bình thường); partition 7 chậm 55.218 message trong khi các partition khác theo kịp. Đó không phải thiếu consumer (thêm pod không giúp, partition 7 vẫn chỉ có một consumer), mà là consumer của partition 7 đang kẹt: có thể một message đang thử lại liên tục, hoặc một khoá rất nóng (một người bán lớn có hàng nghìn đơn cùng khoá) dồn vào partition đó. Xem log lỗi của `consumer-3` và phân bố khoá.

Ở production, xuất lag thành metric (Kafka exporter cho Prometheus, hoặc metric `kafka.consumer.fetch.manager.records.lag.max` của chính client qua Micrometer) và đặt hai cảnh báo: lag **tăng liên tục** trong 15 phút, và **thời gian ước tính để đọc hết** (lag chia tốc độ xử lý) gần thời hạn giữ của topic.

### 4.5 Cùng yêu cầu với RabbitMQ: hàng đợi công việc cho xuất hoá đơn

Xuất hoá đơn điện tử là một hàng đợi công việc thuần tuý: mỗi việc một lần, không cần nhiều bên đọc hay phát lại, cần trì hoãn khi đối tác hoá đơn lỗi. RabbitMQ hợp với kiểu này. Khai báo một *quorum queue* (loại queue nhân bản giữa các node, khuyến nghị cho dữ liệu cần bền) kèm dead letter exchange:

```java
@Configuration
class InvoiceQueueConfig {
    @Bean Queue invoiceQueue() {
        return QueueBuilder.durable("invoice.jobs")
                .quorum()                                          // nhân bản trên nhiều node
                .deliveryLimit(5)                                  // giao quá 5 lần thì chuyển sang DLX
                .deadLetterExchange("invoice.dlx")
                .build();
    }
    @Bean DirectExchange invoiceDlx() { return new DirectExchange("invoice.dlx"); }
    @Bean Queue invoiceDlq() { return QueueBuilder.durable("invoice.jobs.dlq").quorum().build(); }
    @Bean Binding dlqBinding() { return BindingBuilder.bind(invoiceDlq()).to(invoiceDlx()).with("invoice.jobs"); }
}
```

```yaml
spring:
  rabbitmq:
    listener:
      simple:
        acknowledge-mode: auto        # container ack khi listener trả về, nack khi ném exception
        prefetch: 10                  # mỗi consumer giữ tối đa 10 việc chưa ack
        default-requeue-rejected: true
```

Các điểm quyết định:

1. **`deliveryLimit`** của quorum queue đếm số lần một message bị trả lại; vượt giới hạn thì broker tự chuyển nó sang dead letter exchange, không cần code đếm. Classic queue không có cơ chế này.
2. **`prefetch` nhỏ** để việc được chia đều giữa các consumer và một consumer chết chỉ làm tối đa 10 việc phải giao lại.
3. **Không có thứ tự** giữa các hoá đơn, và không cần: mỗi việc độc lập. Đây chính là chỗ RabbitMQ đơn giản hơn Kafka.
4. Message bị trả lại queue được giao lại ngay; muốn chờ giữa các lần thử (đối tác đang bảo trì), dùng thử lại có chờ trong listener (`RetryInterceptorBuilder` của Spring AMQP) hoặc một queue trì hoãn có TTL rồi dead-letter quay lại queue chính.

Kiểm chứng: gửi một việc mà listener luôn ném exception; sau đúng 5 lần giao, message xuất hiện trong `invoice.jobs.dlq` và các việc khác vẫn được xử lý bình thường.

## 5. Bẫy thường gặp và sự cố

### 5.1 Commit trước khi xử lý

- **Triệu chứng:** sau mỗi lần deploy, một số đơn không bao giờ được đặt vận chuyển.
- **Nguyên nhân:** tự commit theo thời gian của Kafka client, hoặc consumer đẩy message vào thread pool rồi trả về ngay (container commit trong khi việc còn đang chạy).
- **Cách phát hiện:** đối soát số đơn đã thanh toán với số đơn đã đặt vận chuyển.
- **Cách sửa:** commit sau khi xử lý xong (chế độ mặc định của Spring Kafka với listener đồng bộ); không xử lý bất đồng bộ bên trong listener mà không tự quản lý commit.

### 5.2 Gửi sự kiện ngoài transaction

- **Triệu chứng:** đơn đã lưu nhưng không có sự kiện `OrderPlaced` (gửi lỗi), hoặc có sự kiện cho đơn đã rollback.
- **Nguyên nhân:** ghi database và gửi Kafka là hai hệ thống, không có transaction chung.
- **Cách sửa:** transactional outbox (bài [Saga và outbox](system-design-saga-outbox)).

### 5.3 Poison message chặn partition

- **Triệu chứng:** lag một partition tăng mãi, log lặp lại cùng một exception.
- **Nguyên nhân:** thử lại vô hạn, hoặc lỗi giải mã xảy ra trước listener.
- **Cách sửa:** thử lại có giới hạn, `ErrorHandlingDeserializer`, DLQ kèm cảnh báo (mục 4.2).

### 5.4 Rebalance liên tục

- **Triệu chứng:** log đầy thông báo rebalance; message bị xử lý trùng nhiều.
- **Nguyên nhân:** xử lý một lô lâu hơn `max.poll.interval.ms`; consumer bị loại rồi tham gia lại.
- **Cách sửa:** giảm `max.poll.records`, tăng tốc xử lý, hoặc tăng `max.poll.interval.ms` có cân nhắc.

:::pitfall Thử lại vào cuối topic với sự kiện cần thứ tự
Gửi lại message lỗi vào cuối topic để "không chặn partition" làm `OrderPaid` của đơn 5001 được xử lý sau `OrderShipped` của chính đơn đó. Với sự kiện có thứ tự, thử lại tại chỗ có giới hạn rồi DLQ, và consumer kiểm tra trạng thái trước khi áp dụng sự kiện.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Bảng database làm hàng đợi (`SKIP LOCKED`) | Không thêm hệ thống, transaction chung với dữ liệu | Thông lượng giới hạn, một database | Tải nhỏ, ít bên nhận |
| RabbitMQ | Định tuyến linh hoạt, thử lại và trì hoãn có sẵn, ack từng message | Không đọc lại được, thứ tự yếu khi nhiều consumer | Hàng đợi công việc |
| Kafka | Thông lượng rất cao, nhiều nhóm đọc độc lập, phát lại, thứ tự theo khoá | Vận hành phức tạp, thử lại từng message phải tự dựng | Luồng sự kiện nghiệp vụ, nhiều service cùng đọc |
| At-most-once | Đơn giản, không trùng | Có thể mất | Số liệu không quan trọng |
| At-least-once + idempotent | Không mất, hiệu ứng đúng một lần | Phải viết consumer idempotent | Mặc định cho dữ liệu nghiệp vụ |

## 7. Góc phỏng vấn

:::interview "At-most-once, at-least-once, exactly-once khác nhau thế nào? Exactly-once thực tế đạt được ra sao?"
Quyết định bởi thứ tự xử lý và commit: commit trước là có thể mất, commit sau là có thể trùng. Exactly-once của Kafka (producer idempotent, transaction, `read_committed`) chỉ đúng khi đầu vào và đầu ra đều trong Kafka. Hiệu ứng nghiệp vụ đúng một lần đạt được bằng at-least-once cộng consumer idempotent (khoá nghiệp vụ, ghi nhận trong cùng transaction). Điểm cộng: nêu ví dụ consumer chết sau xử lý trước commit, và rebalance do `max.poll.interval.ms`.
:::

:::interview "Làm sao giữ thứ tự xử lý message của cùng một đơn hàng khi có nhiều consumer?"
Kafka giữ thứ tự trong một partition; dùng mã đơn làm khoá để mọi sự kiện của đơn vào cùng partition, mỗi partition một consumer trong nhóm. Những thứ phá thứ tự: tăng số partition, thử lại vào cuối topic, xử lý song song trong consumer. Chỉ cần thứ tự theo thực thể, không cần toàn cục. Điểm cộng: consumer kiểm tra trạng thái để từ chối sự kiện tới sai thứ tự, và khoá nóng làm lệch tải một partition.
:::

## Key takeaways

- Queue chia mỗi message cho một consumer; pub/sub giao cho mọi nhóm; Kafka làm cả hai bằng consumer group, số partition là trần song song của mỗi nhóm.
- Xử lý rồi mới commit cho at-least-once: không mất nhưng có thể trùng quanh lúc deploy và rebalance, nên consumer phải idempotent.
- Exactly-once của Kafka chỉ bao các thao tác trong Kafka; hiệu ứng nghiệp vụ đúng một lần cần consumer idempotent.
- Thứ tự chỉ có trong một partition: dùng mã thực thể làm khoá; tăng partition, thử lại vào cuối topic và xử lý song song đều phá thứ tự.
- Thử lại có giới hạn, chuyển message lỗi sang DLQ kèm cảnh báo và công cụ phát lại; theo dõi consumer lag theo từng partition.
