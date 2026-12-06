---
id: art-kafka-producer-reliability
slug: kafka-producer-reliability
title: "Producer Kafka không mất message: acks, min.insync.replicas, idempotence"
summary: "Producer gửi một record tới khi nào mới an toàn: acks và min.insync.replicas, retry và delivery.timeout.ms, idempotent producer với PID và sequence number, batching, nén, buffer.memory và max.block.ms."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 28
tags: [kafka, producer, acks, min-insync-replicas, idempotence, batching, compression]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-02, q-kafka-15, q-kafka-16]
relatedArticles: [spring-kafka-basics, kafka-offset-commit, kafka-replication-isr, kafka-exactly-once, kafka-partitioning-ordering, kafka-operations-tuning, kafka-storage-retention, kafka-producer-client]
---

"Kafka mất message" gần như luôn là "cấu hình của chúng ta cho phép Kafka mất message". Producer có hàng chục tham số, và mỗi tham số là một điểm cân bằng giữa an toàn, độ trễ và thông lượng. Từ Kafka 3.0, các giá trị mặc định đã an toàn hơn nhiều (`acks=all`, idempotence bật), nhưng chỉ an toàn khi broker và topic cấu hình khớp, và chỉ khi ứng dụng xử lý được những lỗi mà producer báo lên. Bài này đi qua từng chốt chặn trên đường đi của một record, những gì nó bảo vệ và những gì nó không bảo vệ.

## 1. Tổng quan: producer tin cậy là gì và tại sao cần

Mục này trả lời: record có thể mất ở đâu trên đường từ ứng dụng tới đĩa của broker, và nhóm cấu hình nào chặn từng chỗ.

### 1.1 Vấn đề cần giải quyết

`payment-service` của **ShopNow** phát `PaymentCompleted` để `order-service` chuyển đơn sang "đã thanh toán". Một năm vận hành ghi nhận:

- Một broker chết đột ngột lúc 2 giờ sáng; 37 đơn đã trừ tiền khách nhưng mãi ở trạng thái "chờ thanh toán". Producer dùng `acks=1`.
- Một đợt mạng chập chờn làm 12 đơn nhận **hai** sự kiện thanh toán; `order-service` ghi nhận doanh thu gấp đôi cho các đơn này.
- Kafka cluster chậm 90 giây khi một broker thay đĩa; toàn bộ API thanh toán treo theo, dù thanh toán không cần chờ Kafka.

Ba sự cố, ba nhóm cấu hình khác nhau: độ bền (`acks`, `min.insync.replicas`), trùng lặp (idempotence), và cách ly lỗi (`buffer.memory`, `max.block.ms`).

### 1.2 Producer tin cậy là gì

Một record được coi là **đã ghi an toàn** khi broker xác nhận (ack) rằng nó đã nằm trên đủ số replica để sống sót qua sự cố bạn muốn chịu đựng (thường là mất một broker). Producer tin cậy là producer:

1. Chỉ coi là thành công khi đã có ack ở mức an toàn đó.
2. Tự gửi lại khi gặp lỗi tạm thời mà không tạo bản trùng, không đảo thứ tự.
3. Báo lỗi rõ ràng cho ứng dụng khi không thể gửi trong thời hạn cho phép.
4. Không kéo ứng dụng chết theo khi Kafka gặp vấn đề.

Hình dung gửi thư bảo đảm. `acks=0` là bỏ thư vào hòm rồi đi; `acks=1` là bưu cục nhận thư và ký, nhưng bưu cục đó có thể cháy trước khi chuyển đi; `acks=all` là chờ tới khi thư đã được sao vào sổ của mọi bưu cục trong tuyến. Idempotence là mã vận đơn: gửi lại cùng một thư, bưu cục nhìn mã và biết đã nhận rồi.

### 1.3 Dùng để làm gì

- Sự kiện tài chính, đơn hàng, tồn kho: không được mất, không được trùng.
- Sự kiện quan trọng vừa phải (email, thông báo): không nên mất, trùng thì consumer tự xử lý.
- Dữ liệu dạng luồng lớn (clickstream, log): ưu tiên thông lượng, chấp nhận mất rất ít khi sự cố.

### 1.4 Khi nào cần chỉnh và khi nào để mặc định

Với Kafka 3.x/4.x và Spring Boot 3, mặc định của producer (`acks=all`, `enable.idempotence=true`, `retries` gần như vô hạn, `delivery.timeout.ms` 2 phút) đã đúng cho phần lớn sự kiện nghiệp vụ. Việc bạn **phải** làm là: cấu hình topic với RF 3 và `min.insync.replicas=2`, xử lý lỗi trả về từ `send`, và bảo vệ thread nghiệp vụ khỏi bị chặn. Chỉnh `linger.ms`, `batch.size`, nén khi cần thông lượng. Chỉ hạ `acks` khi chấp nhận mất dữ liệu một cách có ý thức.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Kafka cơ bản](spring-kafka-basics), [Offset và commit](kafka-offset-commit).

- **Mục 2**: thuật ngữ.
- **Mục 3**: `acks`; `min.insync.replicas`; retry và các mốc thời gian; idempotent producer; thứ tự khi retry; batching và nén; bộ đệm và chặn.
- **Mục 4**: cấu hình cho `payment-events`, cấu hình topic, xử lý lỗi gửi, tuning clickstream, bảo vệ API khỏi Kafka chậm, message lớn, kiểm chứng bằng cách tắt broker.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định (Kafka 3.x/4.x) |
|---|---|---|
| **`acks`** | Producer chờ bao nhiêu replica xác nhận | `all` (từ 3.0) |
| **ISR** | Tập replica đang theo kịp leader | — |
| **`min.insync.replicas`** | Số replica tối thiểu trong ISR để nhận ghi `acks=all` | 1 (broker), nên đặt 2 |
| **`retries`** | Số lần gửi lại tối đa | `Integer.MAX_VALUE` |
| **`delivery.timeout.ms`** | Tổng thời gian tối đa cho một record từ `send` tới thành công hoặc lỗi | 120.000 |
| **`request.timeout.ms`** | Chờ phản hồi của một request | 30.000 |
| **`enable.idempotence`** | Broker loại bản trùng do retry | `true` (từ 3.0) |
| **`max.in.flight.requests.per.connection`** | Số request chưa có phản hồi tới một broker | 5 |
| **`linger.ms`** | Chờ gom batch | 0 (3.x), 5 (4.0) |
| **`batch.size`** | Kích thước tối đa một batch mỗi partition | 16.384 byte |
| **`compression.type`** | Nén batch | `none` |
| **`buffer.memory`** | Bộ đệm phía producer | 33.554.432 byte (32 MB) |
| **`max.block.ms`** | `send()` bị chặn tối đa bao lâu | 60.000 |

**Mô hình tư duy:** producer có **ba đồng hồ** và **một hàng đợi**. Hàng đợi là bộ đệm 32 MB; đồng hồ thứ nhất (`max.block.ms`) giới hạn thời gian thread của bạn chờ để vào hàng đợi; đồng hồ thứ hai (`request.timeout.ms`) giới hạn mỗi lần hỏi broker; đồng hồ thứ ba (`delivery.timeout.ms`) giới hạn toàn bộ cuộc đời của record. Hết đồng hồ thứ ba mà chưa có ack đủ mức `acks`, record được trả về cho bạn dưới dạng lỗi, và từ đó là trách nhiệm của ứng dụng.

## 3. Cơ chế hoạt động

Mục này đi theo record `PaymentCompleted` qua từng chốt: lúc broker xác nhận, lúc gặp lỗi, lúc gửi lại, lúc gom batch, và lúc bộ đệm đầy.

### 3.1 `acks`: xác nhận ở mức nào

Leader của partition nhận batch, nối vào log, rồi phản hồi tuỳ `acks`:

1. **`acks=0`**: producer không chờ phản hồi; coi là thành công ngay khi gửi lên socket. Không biết lỗi, không retry có ý nghĩa, offset trả về là -1.
2. **`acks=1`**: leader ghi vào log cục bộ (page cache, chưa chắc đã xuống đĩa) rồi phản hồi ngay. Nếu leader chết trước khi follower kịp sao chép, follower lên làm leader **không có** record này; record mất dù producer đã nhận ack.
3. **`acks=all`** (tương đương `-1`): leader chờ tới khi **mọi replica trong ISR hiện tại** đã sao chép record (high watermark vượt qua record), rồi mới phản hồi.

Chú ý chữ "ISR hiện tại". Nếu ISR co lại chỉ còn leader (hai follower tụt lại), `acks=all` trở thành "chờ chính leader", tức không hơn `acks=1`. Đó là lý do cần `min.insync.replicas`.

Thêm một điểm hay bị hiểu sai: Kafka mặc định **không fsync** mỗi lượt ghi (`log.flush.interval.messages` rất lớn); độ bền dựa vào việc record nằm trong bộ nhớ của **nhiều máy**. Ba broker cùng mất điện cùng lúc vẫn có thể mất dữ liệu chưa xuống đĩa; đặt replica ở các zone khác nhau (rack awareness) giảm rủi ro này (bài [Replication và ISR](kafka-replication-isr)).

### 3.2 `min.insync.replicas`: sàn an toàn

`min.insync.replicas` (cấu hình ở broker hoặc từng topic) là số replica **tối thiểu** phải có trong ISR để leader chấp nhận ghi với `acks=all`:

1. Producer gửi batch `acks=all`.
2. Leader kiểm tra kích thước ISR. Nếu nhỏ hơn `min.insync.replicas`, từ chối ngay với `NotEnoughReplicasException`.
3. Nếu đủ, nối vào log và chờ các replica trong ISR.
4. Nếu trong lúc chờ ISR co lại dưới mức tối thiểu, có thể trả `NotEnoughReplicasAfterAppendException`: record đã nằm trong log của leader nhưng chưa đủ an toàn; producer sẽ retry (với idempotence, không tạo bản trùng).

Cả hai lỗi đều **retriable**: producer tự thử lại cho tới `delivery.timeout.ms`.

Với RF = 3, `min.insync.replicas = 2`:

| Broker còn sống (của partition) | Ghi `acks=all` | Đọc |
|---|---|---|
| 3 | Được | Được |
| 2 | Được | Được |
| 1 | Bị từ chối (`NotEnoughReplicas`) | Vẫn đọc được dữ liệu đã commit |

Hệ quả thực tế: RF 3 + `min.insync.replicas` 2 + `acks=all` chịu được mất một broker mà vẫn ghi được và không mất dữ liệu đã ack. Đặt `min.insync.replicas = 3` với RF 3 nghĩa là mất một broker là ngừng ghi: an toàn hơn nhưng kém sẵn sàng. `min.insync.replicas` không ảnh hưởng producer `acks=1` hay `acks=0`.

Sơ đồ dưới cho thấy một lượt ghi `acks=all` trên partition có RF 3, khi ISR đủ ba replica.

```flow
title: Ghi acks=all với ISR ba replica và min.insync.replicas=2
actors: payment-service, Leader (broker 1), Follower (broker 2), Follower (broker 3)
payment-service -> Leader (broker 1): ProduceRequest PaymentCompleted, acks=all
Leader (broker 1) -> Leader (broker 1): ISR = {1,2,3}, 3 ≥ 2 nên nhận ghi | Nếu ISR chỉ còn {1}, leader từ chối ngay với NotEnoughReplicas.
Leader (broker 1) -> Leader (broker 1): nối batch vào log tại offset 5120, LEO = 5121 | Record mới ở leader, chưa an toàn.
Follower (broker 2) -> Leader (broker 1): Fetch từ offset 5120 | Follower chủ động kéo, leader không đẩy.
Leader (broker 1) --> Follower (broker 2): batch offset 5120
Follower (broker 3) -> Leader (broker 1): Fetch từ offset 5120
Leader (broker 1) --> Follower (broker 3): batch offset 5120
Follower (broker 2) -> Leader (broker 1): Fetch từ 5121 | Lượt fetch kế tiếp ngầm báo đã có tới 5120.
Follower (broker 3) -> Leader (broker 1): Fetch từ 5121
Leader (broker 1) -> Leader (broker 1): mọi replica ISR đã có 5120, high watermark = 5121 | Consumer giờ mới đọc được record này.
Leader (broker 1) --> payment-service: ack, offset 5120 | Mất một broker bất kỳ lúc này vẫn còn bản sao.
```

Điểm cần thấy: leader không đẩy dữ liệu, follower kéo; ack chờ cả ISR; và high watermark (vị trí consumer được phép đọc tới) chỉ tăng khi ISR đã có record. Chi tiết ở bài [Replication và ISR](kafka-replication-isr).

### 3.3 Retry và các mốc thời gian

Khi một request lỗi, producer phân loại:

- **Lỗi tạm thời (retriable)**: `NotLeaderOrFollowerException` (leader vừa đổi), `NetworkException`, `NotEnoughReplicasException`, timeout của request. Producer làm mới metadata nếu cần và gửi lại sau `retry.backoff.ms` (100 ms, tăng dần tới `retry.backoff.max.ms` 1 giây từ Kafka 3.7).
- **Lỗi vĩnh viễn**: `RecordTooLargeException`, `SerializationException`, `TopicAuthorizationException`, `InvalidTopicException`. Không retry; future thất bại ngay.

Các mốc thời gian lồng nhau:

```text
send() ──[ chờ metadata / chỗ trong bộ đệm: ≤ max.block.ms ]──► vào bộ đệm
       ──[ linger.ms ]──► gửi lần 1 ──[ request.timeout.ms ]──► lỗi ──[ backoff ]──► gửi lần 2 ...
       └──────────────────────── tổng ≤ delivery.timeout.ms (từ lúc vào bộ đệm) ────────────────────────┘
```

Ràng buộc: `delivery.timeout.ms ≥ linger.ms + request.timeout.ms`, nếu không producer báo lỗi cấu hình khi khởi tạo. Với mặc định, một record được thử trong tối đa 2 phút. Tham số `retries` gần như không còn ý nghĩa điều chỉnh; giới hạn thật là `delivery.timeout.ms`.

Hệ quả thực tế: chọn `delivery.timeout.ms` theo thời gian bạn chấp nhận chờ một sự cố Kafka thoáng qua (leader election thường dưới vài giây; thay broker có thể vài chục giây). Đặt quá ngắn (vài giây) biến mọi lần leader đổi thành lỗi gửi.

### 3.4 Idempotent producer: bỏ bản trùng do retry

Retry tạo bản trùng khi broker **đã ghi** nhưng phản hồi bị mất: producer không biết, gửi lại, broker ghi lần hai. Idempotent producer chặn việc này:

1. Khi khởi tạo, producer xin broker một **Producer ID (PID)** và **epoch**.
2. Mỗi batch gửi tới một partition mang `(PID, epoch, base sequence)`; sequence tăng liên tục theo partition.
3. Broker leader nhớ sequence của tối đa **5 batch gần nhất** cho mỗi cặp (PID, partition).
4. Batch tới có sequence **đã thấy**: broker không ghi lại, trả về thành công với offset cũ (bản trùng bị loại).
5. Batch tới có sequence **nhảy cóc** (thiếu một batch ở giữa): broker trả `OutOfOrderSequenceException`; producer xử lý để không ghi lủng lỗ.
6. Vì broker chỉ nhớ 5 batch, idempotence yêu cầu `max.in.flight.requests.per.connection ≤ 5`, cùng với `acks=all` và `retries > 0`.

Sơ đồ so sánh cùng một tình huống mất ack, có và không có idempotence:

```flow
title: Retry sau khi mất ack: có idempotence thì broker bỏ bản trùng
actors: payment-service, Broker leader
payment-service -> Broker leader: batch PaymentCompleted PAY-77, PID 4021, seq 0
Broker leader -> Broker leader: ghi tại offset 880, nhớ (PID 4021, partition 2, seq 0)
Broker leader -x payment-service: phản hồi mất do mạng chập chờn | Producer không biết đã ghi thành công.
payment-service -> payment-service: hết request.timeout.ms, chờ backoff, gửi lại
payment-service -> Broker leader: cùng batch lần 2, PID 4021, seq 0
Broker leader -> Broker leader: seq 0 đã thấy cho PID 4021: không ghi lại | Không có idempotence, broker ghi bản thứ hai ở offset 881.
Broker leader --> payment-service: thành công, offset 880 | Một bản duy nhất trong log.
note payment-service: phạm vi: một phiên producer, một partition; khởi động lại có PID mới
```

Phạm vi bảo vệ cần nói rõ khi phỏng vấn: idempotence loại bản trùng **do retry nội bộ của producer** trong **một phiên** (một PID). Nó không chặn được:

- Ứng dụng gọi `send` hai lần cho cùng sự kiện (ví dụ request HTTP bị client gửi lại).
- Producer khởi động lại và gửi lại sự kiện chưa chắc đã gửi (PID mới). Cần transaction với `transactional.id` cố định (bài [Exactly-once](kafka-exactly-once)) hoặc consumer idempotent.

Một bẫy tinh vi: từ Kafka 3.2, nếu bạn **không** đặt `enable.idempotence` mà đặt cấu hình xung đột (`acks=1`, hoặc `max.in.flight.requests.per.connection=10`), producer **âm thầm tắt** idempotence. Nếu bạn đặt `enable.idempotence=true` tường minh cùng cấu hình xung đột, producer báo lỗi khi khởi tạo. Vì thế nên đặt tường minh.

### 3.5 Thứ tự khi retry

Không có idempotence, `max.in.flight.requests.per.connection > 1` và có retry: batch 1 lỗi, batch 2 thành công, batch 1 gửi lại thành công sau, thứ tự trong partition thành 2, 1. Trước đây cách duy nhất giữ thứ tự là `max.in.flight=1` (mất nhiều thông lượng). Với idempotence, broker dùng sequence để từ chối batch 2 khi batch 1 chưa được ghi; producer gửi lại theo đúng thứ tự, nên **giữ được thứ tự với tối đa 5 request in-flight**.

Hệ quả thực tế: để mặc định idempotence bật; không tăng `max.in.flight` quá 5; không hạ về 1 "cho chắc" (không cần nữa). Thứ tự giữa các partition vẫn không có (bài [Partition và thứ tự](kafka-partitioning-ordering)).

### 3.6 Batching và nén

Producer gom record theo partition:

1. Mỗi partition có một batch đang mở trong `RecordAccumulator`.
2. Record mới được thêm vào batch đang mở; batch đầy `batch.size` (16 KB) thì đóng, mở batch mới.
3. Sender gửi batch khi: batch đầy, **hoặc** batch đã chờ đủ `linger.ms`, hoặc producer `flush()`/`close()`.
4. Các batch tới cùng một broker được gộp vào một `ProduceRequest` (tối đa `max.request.size`, 1 MB).
5. Nếu bật nén, **cả batch** được nén một lần (`gzip`, `snappy`, `lz4`, `zstd`); broker lưu nguyên dạng nén nếu `compression.type` của topic là `producer` (mặc định), consumer giải nén.

`linger.ms=0` không có nghĩa "mỗi record một request": khi sender đang bận gửi, record mới vẫn tự gom lại. Nhưng ở tải vừa phải, chờ thêm vài ms cho batch to hơn tăng thông lượng và tỉ lệ nén đáng kể, đó là lý do Kafka 4.0 đổi mặc định sang 5 ms.

Hệ quả thực tế: JSON nén bằng `zstd` hoặc `lz4` thường giảm 3–6 lần dung lượng truyền và lưu trữ; batch lớn hơn tiết kiệm CPU ở broker. Cái giá là vài ms độ trễ và CPU nén ở producer.

### 3.7 Bộ đệm đầy và `send()` bị chặn

`send()` là bất đồng bộ **cho tới khi** một trong hai điều xảy ra:

1. **Chưa có metadata** của topic: chờ tới `max.block.ms`.
2. **Bộ đệm đầy** (`buffer.memory` 32 MB đã dùng hết vì broker chậm hoặc không tới được): chờ tới khi có chỗ, tối đa `max.block.ms`; quá thì ném `TimeoutException` ngay trên thread gọi.

Với mặc định 60 giây, khi Kafka gặp sự cố, mỗi thread Tomcat gọi `send` có thể bị treo tới 60 giây. Hai trăm thread bị treo là API ngừng phục vụ hoàn toàn, kể cả những endpoint không liên quan tới Kafka. Đây là sự cố thứ ba ở mục 1.1.

Hệ quả thực tế: với producer gọi từ thread xử lý request, giảm `max.block.ms` (vài trăm ms tới vài giây), và có phương án khi gửi thất bại (outbox, trả lỗi có kiểm soát), thay vì để một hệ thống phụ trợ kéo sập đường chính.

## 4. Sử dụng trong thực tế

### 4.1 Cấu hình producer cho `payment-events`

```yaml
spring:
  kafka:
    producer:
      acks: all
      key-serializer: org.apache.kafka.common.serialization.StringSerializer
      value-serializer: org.springframework.kafka.support.serializer.JsonSerializer
      compression-type: zstd
      properties:
        enable.idempotence: true
        max.in.flight.requests.per.connection: 5
        delivery.timeout.ms: 120000
        request.timeout.ms: 30000
        linger.ms: 5
        max.block.ms: 2000
        spring.json.add.type.headers: false
```

Từng quyết định:

- `acks: all` và `enable.idempotence: true` **tường minh**: tránh trường hợp ai đó thêm cấu hình xung đột làm idempotence tắt âm thầm (mục 3.4).
- `delivery.timeout.ms: 120000`: một lần thay broker hoặc chọn leader mới không biến thành lỗi nghiệp vụ.
- `max.block.ms: 2000`: thread HTTP không bao giờ chờ Kafka quá 2 giây; quá thì lỗi rõ ràng (mục 4.5).
- `compression-type: zstd`: sự kiện JSON nhỏ nhưng nhiều, nén tốt; zstd cho tỉ lệ nén cao với CPU vừa phải.
- `linger.ms: 5`: cùng mặc định của Kafka 4.0, ghi rõ để nhất quán giữa các phiên bản client.

Kiểm chứng: lúc khởi động, Kafka client log toàn bộ `ProducerConfig values`; tìm dòng `enable.idempotence = true` và `acks = -1` trong log (giá trị `all` được in là `-1`).

### 4.2 Cấu hình topic và broker đi kèm

Producer `acks=all` chỉ có ý nghĩa khi topic đủ replica:

```bash
kafka-topics.sh --bootstrap-server kafka-1:9092 --create --topic payment-events \
  --partitions 12 --replication-factor 3 \
  --config min.insync.replicas=2 \
  --config unclean.leader.election.enable=false
```

Và ở broker (`server.properties`) đặt mặc định an toàn cho topic tạo sau này:

```properties
default.replication.factor=3
min.insync.replicas=2
unclean.leader.election.enable=false
auto.create.topics.enable=false
```

Kiểm chứng cấu hình thực tế của topic (giá trị riêng của topic ghi đè mặc định broker):

```bash
kafka-configs.sh --bootstrap-server kafka-1:9092 --describe --entity-type topics \
  --entity-name payment-events --all | grep -E "min.insync|unclean"
```

### 4.3 Xử lý lỗi gửi theo loại

```java
import java.util.concurrent.CompletableFuture;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.errors.SerializationException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

@Component
class PaymentEventPublisher {
    private final KafkaTemplate<String, Object> template;
    private final MeterRegistry meters;
    private final FailedEventStore failedEvents;

    PaymentEventPublisher(KafkaTemplate<String, Object> template, MeterRegistry meters,
                          FailedEventStore failedEvents) {
        this.template = template;
        this.meters = meters;
        this.failedEvents = failedEvents;
    }

    CompletableFuture<SendResult<String, Object>> publish(PaymentCompleted event) {
        return template.send("payment-events", event.orderId(), event)
            .whenComplete((result, ex) -> {
                if (ex == null) return;
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                String kind = switch (cause) {
                    case RecordTooLargeException e -> "too_large";       // lỗi vĩnh viễn: sửa dữ liệu
                    case SerializationException e -> "serialization";    // lỗi vĩnh viễn: bug code
                    case RetriableException e -> "retries_exhausted";    // đã thử 2 phút vẫn lỗi
                    default -> "other";
                };
                meters.counter("payment.publish.failed", "kind", kind).increment();
                failedEvents.save(event, kind);                          // để gửi lại hoặc điều tra
            });
    }
}
```

Điểm quyết định:

- Ngoại lệ trong future của Spring Kafka thường là `KafkaProducerException` bọc nguyên nhân thật; lấy `getCause()` để phân loại.
- Một `RetriableException` tới được tay ứng dụng nghĩa là producer **đã** retry hết `delivery.timeout.ms`; retry thêm ngay lập tức ít khi giúp.
- Lưu sự kiện lỗi vào bảng để một job gửi lại; cách làm triệt để hơn là outbox ngay từ đầu (bài [Outbox và CDC](kafka-outbox-cdc)).

Metric cần nhìn: `kafka.producer.record.error.rate`, `record.retry.rate`, `request.latency.avg`, `buffer.available.bytes` (Micrometer tự đăng ký các metric này khi dùng `DefaultKafkaProducerFactory` với `MicrometerProducerListener`, Spring Boot cấu hình sẵn).

### 4.4 Tuning thông lượng cho clickstream

`analytics-collector` ghi sự kiện xem sản phẩm, ~20.000 sự kiện/giây lúc cao điểm, mỗi sự kiện ~600 byte. Mất vài sự kiện khi broker chết là chấp nhận được; độ trễ vài chục ms không ai thấy.

```yaml
spring:
  kafka:
    producer:
      acks: 1
      compression-type: lz4
      batch-size: 131072        # 128 KB
      buffer-memory: 134217728  # 128 MB
      properties:
        enable.idempotence: false
        linger.ms: 20
```

Điểm quyết định:

- `acks: 1` và tắt idempotence **tường minh**: chấp nhận mất khi leader chết, đổi lấy độ trễ thấp hơn và ít phụ thuộc follower; ghi rõ lý do trong comment cấu hình.
- `batch-size` 128 KB và `linger.ms` 20: mỗi batch ~200 sự kiện, ít request hơn hàng chục lần.
- `lz4`: nén nhanh, CPU thấp, hợp luồng lớn.
- `buffer-memory` 128 MB: đủ đệm ~10 giây tải cao điểm khi broker chậm thoáng qua.

Kiểm chứng bằng công cụ đo trước khi đổi production:

```bash
kafka-producer-perf-test.sh --topic perf-clicks --num-records 2000000 --record-size 600 \
  --throughput -1 --producer-props bootstrap.servers=kafka-1:9092 acks=1 \
  linger.ms=20 batch.size=131072 compression.type=lz4
```

So sánh `records/sec` và `avg latency` giữa các bộ tham số; nhìn thêm metric `batch-size-avg` và `compression-rate-avg` của producer thật sau khi triển khai.

### 4.5 Không để Kafka chậm kéo sập API

Với `max.block.ms: 2000`, khi Kafka gặp sự cố, `send` ném `TimeoutException` sau 2 giây thay vì 60 giây. Thêm một lớp nữa: nếu sự kiện không phải là phần bắt buộc của phản hồi, đưa việc gửi ra khỏi thread request:

```java
import org.springframework.kafka.KafkaException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class CompletePaymentService {
    private final PaymentRepository payments;
    private final OutboxRepository outbox;

    CompletePaymentService(PaymentRepository payments, OutboxRepository outbox) {
        this.payments = payments;
        this.outbox = outbox;
    }

    @Transactional
    public void complete(PaymentConfirmation c) {
        payments.markCompleted(c.paymentId());
        outbox.save(OutboxEvent.of("payment-events", c.orderId(), new PaymentCompleted(c)));
        // không gọi Kafka trên thread request: relay của outbox gửi sau
    }
}
```

Điểm quyết định: với outbox, Kafka chậm chỉ làm sự kiện tới muộn, không làm API lỗi. Ở những nơi vẫn gửi trực tiếp, bọc lời gọi trong bulkhead (giới hạn số thread đồng thời được gọi Kafka) để sự cố không lan ra toàn bộ thread pool.

### 4.6 Gửi message lớn

`catalog-service` cần gửi mô tả sản phẩm kèm danh sách biến thể, có bản ghi lên tới 3 MB. Mặc định giới hạn 1 MB ở cả ba nơi; muốn nâng phải nâng đồng bộ:

| Nơi | Tham số | Mặc định |
|---|---|---|
| Producer | `max.request.size` | 1.048.576 |
| Topic / broker | `max.message.bytes` / `message.max.bytes` | ~1 MB |
| Consumer | `max.partition.fetch.bytes`, `fetch.max.bytes` | 1 MB / 50 MB |
| Replication | `replica.fetch.max.bytes` | 1 MB |

Nâng giới hạn được (Kafka vẫn trả về batch lớn hơn giới hạn fetch nếu đó là batch đầu tiên, để không kẹt), nhưng message lớn làm tăng bộ nhớ, độ trễ và thời gian sao chép. ShopNow chọn **claim check**: lưu nội dung lên object storage, gửi qua Kafka chỉ đường dẫn và phiên bản (bài [Bài toán thực tế](kafka-real-world-problems)). Bật nén cũng giúp, vì giới hạn áp dụng cho kích thước **sau nén** của batch.

### 4.7 Kiểm chứng: tắt broker và quan sát

Trên môi trường staging có 3 broker, chạy một producer gửi liên tục và một script đếm:

1. Tắt broker 3: ISR của các partition co còn 2; producer `acks=all` vẫn ghi được (2 ≥ `min.insync.replicas`). Metric `UnderReplicatedPartitions` của broker tăng.
2. Tắt thêm broker 2: các partition chỉ còn 1 replica trong ISR; producer nhận `NotEnoughReplicasException`, retry; log client có `NOT_ENOUGH_REPLICAS`. Sau `delivery.timeout.ms`, future thất bại.
3. Bật lại broker 2: follower bắt kịp, vào lại ISR, các record đang retry được ghi; không có bản trùng nhờ idempotence.
4. Đếm số record trong topic bằng `kafka-get-offsets.sh` (Kafka 3.x có `kafka-get-offsets.sh --topic payment-events`) so với số lần `send` thành công phía producer: phải khớp.

Làm bài tập này một lần với `acks=1` và `min.insync.replicas=1` để thấy record mất khi tắt đúng broker leader; đó là bằng chứng thuyết phục nhất khi bàn cấu hình với đội.

### 4.8 Khoá cấu hình bằng test

Sự cố 5.4 xảy ra vì một thay đổi cấu hình nhìn vô hại. ShopNow thêm một test đọc cấu hình **hiệu lực** của producer (sau khi Spring Boot gộp `application.yml`, profile và biến môi trường) để chặn những thay đổi đó ở CI:

```java
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("prod")
class PaymentProducerConfigTest {

    @Autowired ProducerFactory<?, ?> producerFactory;

    @Test
    void paymentProducerIsDurableAndIdempotent() {
        Map<String, Object> cfg = producerFactory.getConfigurationProperties();
        assertThat(String.valueOf(cfg.get(ProducerConfig.ACKS_CONFIG))).isIn("all", "-1");
        assertThat(String.valueOf(cfg.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG))).isEqualTo("true");
        assertThat(Integer.parseInt(String.valueOf(
            cfg.get(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION)))).isLessThanOrEqualTo(5);
        assertThat(Long.parseLong(String.valueOf(cfg.get(ProducerConfig.MAX_BLOCK_MS_CONFIG))))
            .isLessThanOrEqualTo(2000L);
    }
}
```

Điểm quyết định: test chạy với profile `prod` (không cần broker thật, factory chỉ đọc cấu hình), kiểm tra đúng bốn giá trị mà sự cố đã chứng minh là quan trọng. Biến thể: nếu cấu hình nằm ở kho cấu hình tập trung (Spring Cloud Config, ConfigMap), chạy cùng kiểm tra như một bước trong pipeline triển khai thay vì test đơn vị. Phía topic, một job hằng ngày chạy `kafka-configs.sh --describe` cho mọi topic nghiệp vụ và báo động nếu `min.insync.replicas` nhỏ hơn 2.

## 5. Bẫy thường gặp và sự cố

### 5.1 `acks=1` và leader chết: mất sự kiện đã được xác nhận

- **Triệu chứng:** sau khi một broker chết, một số đơn "đã thanh toán" ở cổng thanh toán nhưng không có sự kiện trong `payment-events`; log producer báo gửi thành công cho các sự kiện đó.
- **Nguyên nhân gốc:** `acks=1`: leader xác nhận khi mới ghi cục bộ; follower lên leader chưa có các record cuối.
- **Khắc phục ngay:** đối soát với cổng thanh toán, phát lại sự kiện thiếu.
- **Phòng ngừa:** `acks=all` + `min.insync.replicas=2` + RF 3 cho mọi topic nghiệp vụ; test tắt leader trên staging.

### 5.2 RF 3 nhưng `min.insync.replicas=1`: an toàn giả

- **Triệu chứng:** giống 5.1 dù producer đã `acks=all`; sự cố xảy ra khi trước đó cảnh báo "ISR shrink" đã kêu nhiều giờ mà không ai xử lý.
- **Nguyên nhân gốc:** hai follower tụt khỏi ISR (đĩa chậm); ISR chỉ còn leader; `acks=all` chờ mỗi leader; leader chết, record mất (hoặc partition không có leader nếu unclean election tắt).
- **Khắc phục ngay:** đưa follower về ISR; kiểm tra `min.insync.replicas` của mọi topic.
- **Phòng ngừa:** đặt `min.insync.replicas=2` ở broker; cảnh báo `UnderMinIsrPartitionCount` và `UnderReplicatedPartitions` ở mức trang trực.

### 5.3 Kafka chậm làm sập toàn bộ API

- **Triệu chứng:** một broker thay đĩa, p99 của mọi endpoint thanh toán tăng lên 60 giây; thread pool Tomcat cạn; health check thất bại, Kubernetes khởi động lại pod.
- **Nguyên nhân gốc:** `send` bị chặn tới `max.block.ms` (60 giây) do bộ đệm đầy và metadata không cập nhật được; gọi trên thread request.
- **Khắc phục ngay:** giảm `max.block.ms`, tắt tạm tính năng phát sự kiện không quan trọng.
- **Phòng ngừa:** outbox hoặc gửi ngoài thread request; `max.block.ms` ngắn; bulkhead; health check không phụ thuộc Kafka.

### 5.4 Idempotence tắt âm thầm, sự kiện thanh toán bị trùng

- **Triệu chứng:** trong đợt mạng chập chờn, một số `PaymentCompleted` xuất hiện hai lần với offset liền nhau.
- **Nguyên nhân gốc:** ai đó thêm `acks: 1` (hoặc `max.in.flight.requests.per.connection: 10` để "tăng tốc") mà không đặt `enable.idempotence`; producer tắt idempotence theo quy tắc từ Kafka 3.2.
- **Khắc phục ngay:** khôi phục cấu hình; consumer loại trùng theo `paymentId`.
- **Phòng ngừa:** đặt `enable.idempotence: true` tường minh để cấu hình xung đột gây lỗi khởi động; test cấu hình đọc `ProducerConfig` thực tế.

### 5.5 `RecordTooLargeException` bị nuốt

- **Triệu chứng:** một số sản phẩm có mô tả dài không bao giờ xuất hiện trên trang tìm kiếm.
- **Nguyên nhân gốc:** record vượt 1 MB, producer trả lỗi vĩnh viễn ngay; code không xử lý future.
- **Khắc phục ngay:** tìm sản phẩm thiếu bằng đối soát; gửi lại theo claim check.
- **Phòng ngừa:** xử lý future và đếm lỗi theo loại (mục 4.3); giới hạn kích thước ở tầng nghiệp vụ trước khi gửi.

:::pitfall Tin rằng `acks=all` là "đã xuống đĩa ở ba nơi"
`acks=all` nghĩa là mọi replica **trong ISR** đã có record **trong bộ nhớ**; ISR có thể chỉ còn một replica, và Kafka không fsync từng lượt ghi. An toàn thật đến từ tổ hợp RF 3, `min.insync.replicas=2`, replica ở các zone khác nhau, và unclean election tắt.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cấu hình | Mất dữ liệu khi leader chết | Độ trễ | Thông lượng | Dùng khi |
|---|---|---|---|---|
| `acks=0` | Có, và không biết | Thấp nhất | Cao nhất | Metric có thể mất |
| `acks=1` | Có thể (record chưa sao chép) | Thấp | Cao | Clickstream, log |
| `acks=all`, min ISR 1 | Có thể khi ISR chỉ còn leader | Trung bình | Trung bình | Không nên dùng |
| `acks=all`, min ISR 2, RF 3 | Không (mất 1 broker) | Trung bình | Trung bình | Mặc định cho nghiệp vụ |
| `acks=all`, min ISR 3, RF 3 | Không | Trung bình | Trung bình | Hiếm; mất 1 broker là ngừng ghi |

| Cơ chế | Chặn được | Không chặn được |
|---|---|---|
| Idempotent producer | Trùng do retry nội bộ, đảo thứ tự do retry | Ứng dụng gửi hai lần; trùng qua lần khởi động lại |
| Transaction (`transactional.id`) | Thêm: trùng qua khởi động lại, ghi nguyên tử nhiều partition | Tác dụng phụ ngoài Kafka |
| Consumer idempotent | Mọi loại trùng tới consumer | Không chặn mất dữ liệu |

`linger.ms` cao tăng thông lượng, giảm request, tăng độ trễ vài ms; với API cần phản hồi thời gian thực qua Kafka (hiếm), giữ thấp. Nén tốn CPU phía producer và consumer, tiết kiệm mạng và đĩa; gần như luôn đáng giá với JSON.

## 7. Góc phỏng vấn

:::interview "Làm sao để không mất message trong Kafka (producer, broker, consumer)?"
Producer: `acks=all`, `enable.idempotence=true`, retry trong `delivery.timeout.ms` đủ dài, và xử lý lỗi trả về từ `send` (callback, outbox cho sự kiện quan trọng). Broker và topic: RF 3, `min.insync.replicas=2`, `unclean.leader.election.enable=false`, replica ở các zone khác nhau, tắt tạo topic tự động. Consumer: chỉ commit offset sau khi xử lý xong, không chuyển việc sang thread khác rồi commit, retention dài hơn thời gian consumer có thể dừng. Điểm cộng: `acks=all` chỉ chờ ISR hiện tại nên cần `min.insync.replicas`; dual write giữa database và Kafka cần outbox.
:::

:::interview "acks=0/1/all và min.insync.replicas phối hợp thế nào?"
`acks=0` không chờ; `acks=1` chờ leader ghi cục bộ, mất nếu leader chết trước khi follower sao chép; `acks=all` chờ mọi replica trong ISR hiện tại. Vì ISR có thể co còn mỗi leader, `min.insync.replicas` đặt sàn: ISR nhỏ hơn mức này thì leader từ chối ghi `acks=all` với `NotEnoughReplicasException`. RF 3 với min ISR 2 chịu được mất một broker mà vẫn ghi và không mất dữ liệu đã ack; min ISR 3 thì mất một broker là ngừng ghi. `min.insync.replicas` không tác dụng với `acks=0/1`.
:::

:::interview "Idempotent producer hoạt động thế nào? Vì sao retry có thể gây trùng hoặc đảo thứ tự?"
Retry gây trùng khi broker đã ghi nhưng ack bị mất, producer gửi lại. Retry gây đảo thứ tự khi nhiều request in-flight: batch 1 lỗi, batch 2 thành công, batch 1 gửi lại sau. Idempotent producer có PID và sequence number theo partition; broker nhớ sequence của 5 batch gần nhất cho mỗi (PID, partition), bỏ batch trùng, từ chối batch nhảy cóc, nên vừa loại trùng vừa giữ thứ tự với `max.in.flight ≤ 5`. Yêu cầu `acks=all`. Giới hạn: chỉ trong một phiên producer và một partition; khởi động lại có PID mới, cần transaction hoặc consumer idempotent. Mặc định bật từ Kafka 3.0 nhưng tắt âm thầm nếu có cấu hình xung đột mà không đặt tường minh.
:::

## Key takeaways

- An toàn là tổ hợp: `acks=all` + RF 3 + `min.insync.replicas=2` + unclean election tắt; thiếu một mảnh là an toàn giả.
- `delivery.timeout.ms` là giới hạn thật của retry; lỗi tới tay ứng dụng nghĩa là producer đã thử hết, phải xử lý future.
- Idempotence loại trùng và giữ thứ tự khi retry, nhưng chỉ trong một phiên producer; đặt `enable.idempotence=true` tường minh.
- `send()` có thể bị chặn tới `max.block.ms`; đừng để Kafka chậm kéo sập thread xử lý request.
- Batching, `linger.ms` và nén là đòn bẩy thông lượng lớn nhất, gần như miễn phí với JSON.
