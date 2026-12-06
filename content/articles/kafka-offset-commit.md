---
id: art-kafka-offset-commit
slug: kafka-offset-commit
title: "Offset và commit trong Kafka: at-least-once, auto.offset.reset và đọc lại"
summary: "Consumer nhớ vị trí bằng committed offset trong __consumer_offsets: auto commit chạy lúc nào, commit thủ công với AckMode, at-most-once và at-least-once, auto.offset.reset, offset hết hạn và reset offset an toàn."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [kafka, offset, commit, auto-offset-reset, consumer-group, replay, spring-kafka]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-12, q-kafka-13, q-kafka-14]
relatedArticles: [kafka-fundamentals, spring-kafka-basics, kafka-consumer-rebalancing, kafka-error-handling, kafka-real-world-problems, kafka-production-incidents, kafka-exactly-once, kafka-producer-reliability, kafka-storage-retention, kafka-consumer-poll-loop]
---

Mọi sự cố "mất message" và "xử lý trùng" ở phía consumer Kafka đều quy về một câu hỏi: consumer ghi lại vị trí của mình **lúc nào**, so với lúc nó **xử lý xong**. Kafka không ack từng message như hàng đợi truyền thống; nó chỉ lưu một con số cho mỗi partition của mỗi group: "lần sau đọc từ đây". Bài này giải thích con số đó được lưu ở đâu, ghi vào lúc nào, chuyện gì xảy ra khi nó không còn, và cách dịch chuyển nó một cách an toàn khi cần đọc lại.

## 1. Tổng quan: offset commit là gì và tại sao cần

Mục này trả lời: consumer cần nhớ gì, nhớ ở đâu, và vì sao thời điểm ghi nhớ quyết định mất hay trùng dữ liệu.

### 1.1 Vấn đề cần giải quyết

Ba sự cố thật ở **ShopNow** trong một quý:

- `notification-service` deploy lại giữa giờ cao điểm; khoảng 300 khách nhận **hai** email xác nhận đơn.
- Một service `loyalty` mới chạy lần đầu, các đơn đặt trong 2 ngày trước đó không được tích điểm.
- Một kỹ sư reset offset của group `notification` để "xử lý lại vài record lỗi", gõ nhầm `--to-earliest` cho cả topic: 1,2 triệu email cũ được gửi lại trong 40 phút.

Cả ba đều là chuyện offset, không phải chuyện Kafka mất hay nhân bản dữ liệu.

### 1.2 Offset commit là gì

Mỗi record trong partition có một offset. Mỗi consumer group lưu, cho mỗi partition nó đọc, một **committed offset**: offset của record **tiếp theo** cần xử lý. Khi consumer khởi động lại hoặc partition chuyển sang consumer khác sau rebalance, việc đọc tiếp tục từ committed offset. Việc ghi con số đó gọi là **commit**.

Hình dung bạn đọc một cuốn sách dày và kẹp thẻ đánh dấu. Nếu bạn kẹp thẻ **trước** khi đọc trang (commit trước khi xử lý) rồi ngủ gật, hôm sau bạn bỏ qua trang đó. Nếu bạn đọc xong vài trang mới kẹp thẻ (xử lý xong mới commit) mà ngủ gật trước lúc kẹp, hôm sau bạn đọc lại vài trang. Không có cách kẹp thẻ nào vừa không bỏ sót vừa không đọc lại, trừ khi việc "đọc" và "kẹp thẻ" xảy ra nguyên tử cùng nhau.

### 1.3 Dùng để làm gì

- **Tiếp tục đúng chỗ** sau khi khởi động lại, deploy, rebalance.
- **Đo tiến độ**: lag = log-end offset − committed offset.
- **Đọc lại** dữ liệu cũ: dời committed offset về trước để xử lý lại (sửa lỗi, dựng lại dữ liệu).
- **Bỏ qua** dữ liệu: dời committed offset về sau (bỏ một đoạn record hỏng).

### 1.4 Khi nào cần quan tâm và khi nào không

Với Spring Kafka cấu hình mặc định, commit đã được làm hợp lý (sau khi xử lý xong mỗi lô). Bạn cần hiểu sâu khi: listener chuyển việc sang thread khác, xử lý theo lô lớn, cần commit thủ công, triển khai group mới, cần đọc lại dữ liệu, hoặc dùng client Kafka gốc với auto commit. Nếu ứng dụng cần exactly-once giữa Kafka với Kafka, xem bài [Exactly-once](kafka-exactly-once); giữa Kafka và database, xem consumer idempotent ở bài [Bài toán thực tế](kafka-real-world-problems).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [Spring Kafka cơ bản](spring-kafka-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: `__consumer_offsets`; position và committed offset; auto commit; commit thủ công và `AckMode`; ba mức giao nhận; `auto.offset.reset`; offset hết hạn.
- **Mục 4**: cấu hình `AckMode`, commit thủ công, xem offset, reset offset bằng CLI, đọc lại bằng code, quy trình triển khai group mới.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Position** | Offset consumer sẽ đọc ở lần `poll` tới (trong bộ nhớ) | 1.030 |
| **Committed offset** | Offset đã lưu cho group, dùng khi khởi động lại | 1.024 |
| **`__consumer_offsets`** | Topic nội bộ, compact, lưu committed offset | 50 partition mặc định |
| **Auto commit** | Client tự commit định kỳ trong `poll()` | `enable.auto.commit=true` |
| **`AckMode`** | Chế độ commit của Spring Kafka | `BATCH`, `RECORD`, `MANUAL` |
| **At-most-once** | Không xử lý trùng nhưng có thể mất | Commit trước, xử lý sau |
| **At-least-once** | Không mất nhưng có thể trùng | Xử lý trước, commit sau |
| **`auto.offset.reset`** | Đọc từ đâu khi không có hoặc không dùng được committed offset | `earliest`, `latest`, `none` |
| **Lag** | Số record group chưa xử lý trong partition | log-end − committed |

**Mô hình tư duy:** committed offset là **một con số duy nhất** cho mỗi cặp (group, partition), nghĩa là "mọi record trước số này coi như đã xong". Nó không nhớ từng record. Vì vậy Kafka không có khái niệm "record 1.025 xong, 1.024 chưa xong": nếu bạn commit 1.026, record 1.024 coi như xong dù thực tế nó đang lỗi.

## 3. Cơ chế hoạt động

Mục này đi từ chỗ lưu offset, qua các cách commit, tới những gì xảy ra khi không có offset để dùng.

### 3.1 `__consumer_offsets` và group coordinator

Committed offset không nằm ở consumer mà nằm trong topic nội bộ `__consumer_offsets` trên broker:

1. Topic này có `offsets.topic.num.partitions` partition (mặc định 50), RF theo `offsets.topic.replication.factor` (mặc định 3), `cleanup.policy=compact`.
2. Group được gán vào partition `hash(group.id) % 50`; broker leader của partition đó là **group coordinator** của group.
3. Mỗi lần commit, consumer gửi `OffsetCommitRequest` tới coordinator; coordinator ghi một record với key `(group, topic, partition)` và value là offset (kèm metadata, leader epoch).
4. Vì topic compact theo key, chỉ giá trị mới nhất cho mỗi (group, topic, partition) được giữ lâu dài.
5. Coordinator giữ bản sao trong bộ nhớ để trả lời nhanh khi consumer hỏi "offset đã commit của tôi là bao nhiêu" (`OffsetFetchRequest`).

Hệ quả thực tế: commit là một lượt ghi vào Kafka, có độ trễ mạng và có thể thất bại. Commit quá dày (mỗi record, đồng bộ) làm chậm consumer rõ rệt; commit quá thưa làm tăng số record bị xử lý lại khi có sự cố.

### 3.2 Position và committed offset

Consumer có hai con số khác nhau cho mỗi partition:

- **Position** (vị trí): nằm trong bộ nhớ consumer, tăng ngay khi `poll()` trả record. `poll()` trả record 1.024–1.029 thì position thành 1.030.
- **Committed offset**: nằm trong `__consumer_offsets`, chỉ thay đổi khi commit.

Nếu consumer chạy liên tục, position quyết định đọc gì tiếp; committed offset chỉ có ý nghĩa khi consumer **khởi động lại** hoặc khi partition **chuyển chủ** sau rebalance. Mọi chênh lệch giữa hai con số tại thời điểm sự cố là phần bị đọc lại (nếu committed nhỏ hơn phần đã xử lý xong) hoặc bị bỏ qua (nếu committed lớn hơn phần đã xử lý xong).

### 3.3 Auto commit của client gốc

Với client `KafkaConsumer` gốc, `enable.auto.commit` mặc định `true` và `auto.commit.interval.ms` mặc định 5.000 ms. Cách nó chạy thường bị hiểu sai:

1. Không có thread nền nào commit theo đồng hồ.
2. Bên trong mỗi lần gọi `poll()`, client kiểm tra: đã quá 5 giây kể từ lần auto commit trước chưa?
3. Nếu rồi, nó commit **position hiện tại**, tức offset của mọi record đã được **trả về bởi các lần `poll()` trước**, không quan tâm bạn đã xử lý chúng xong hay chưa.
4. `close()` cũng commit position hiện tại.

Từ đó có hai trường hợp:

- **Xử lý đồng bộ trong vòng lặp** (`poll` → xử lý hết → `poll`): khi `poll()` kế tiếp chạy, các record trước đã xử lý xong, nên auto commit cho kết quả at-least-once. Consumer chết giữa lô: tối đa ~5 giây record bị xử lý lại.
- **Chuyển record sang thread khác** (`poll` → đẩy vào executor → `poll` ngay): `poll()` kế tiếp commit cả những record executor chưa làm xong. Consumer chết: các record đó **mất**. Đây là at-most-once ngoài ý muốn.

Hệ quả thực tế: auto commit chỉ an toàn khi xử lý đồng bộ trong vòng `poll`. Spring Kafka tắt auto commit của client (đặt `enable.auto.commit=false` nếu bạn không đặt) và tự commit sau khi listener trả về.

### 3.4 Commit thủ công và `AckMode` của Spring Kafka

Client gốc cung cấp `commitSync()` (chờ kết quả, tự retry lỗi tạm thời) và `commitAsync()` (không chờ, không retry để tránh ghi đè offset mới bằng offset cũ). Spring Kafka đóng gói thành `AckMode`:

| `AckMode` | Commit khi nào | Dùng khi |
|---|---|---|
| `BATCH` (mặc định) | Sau khi listener xử lý hết các record của một lần `poll` | Phần lớn trường hợp |
| `RECORD` | Sau mỗi record | Xử lý mỗi record lâu, muốn giảm phần bị làm lại |
| `TIME` / `COUNT` / `COUNT_TIME` | Sau một khoảng thời gian hoặc số record | Thông lượng rất cao |
| `MANUAL` | Khi listener gọi `Acknowledgment.acknowledge()`; gom lại commit cùng lô | Listener tự quyết định lúc nào xong |
| `MANUAL_IMMEDIATE` | Ngay khi gọi `acknowledge()` | Như trên, commit ngay |

Mặc định container commit đồng bộ (`syncCommits=true`). Khi listener ném ngoại lệ, `DefaultErrorHandler` xử lý (thử lại, rồi bỏ qua hoặc gửi DLT) và chỉ commit những record được coi là xong (bài [Xử lý lỗi](kafka-error-handling)).

Hệ quả thực tế: với `MANUAL`, quên gọi `acknowledge()` ở một nhánh code nghĩa là offset không tiến; consumer vẫn chạy tiếp (position tiến) nhưng mỗi lần khởi động lại đọc lại từ chỗ cũ, và lag hiển thị không bao giờ giảm.

### 3.5 Ba mức giao nhận theo thứ tự commit

Sơ đồ đầu tiên: xử lý trước, commit sau, consumer chết giữa hai bước.

```flow
title: Xử lý xong nhưng chết trước khi commit: record bị xử lý lại
actors: Consumer A, Broker, Email provider, Consumer B
Consumer A -> Broker: poll() partition 3 từ committed offset 1024
Broker --> Consumer A: record 1024 đến 1026
Consumer A -> Email provider: gửi email cho ORD-1001, ORD-1002, ORD-1003 | Ba email đã ra khỏi hệ thống.
Consumer A -x Broker: pod bị kill khi deploy, chưa kịp commit 1027 | Committed offset vẫn là 1024.
note Broker: hết session.timeout.ms, coordinator loại A và rebalance
Consumer B -> Broker: nhận partition 3, đọc từ committed offset 1024 | B không biết A đã xử lý gì.
Broker --> Consumer B: record 1024 đến 1026 lần nữa
Consumer B -> Email provider: gửi lại ba email | Khách nhận hai email: at-least-once.
note Consumer B: chặn bằng khoá idempotent: ghi orderId đã gửi email, bỏ qua lần hai
```

Đây là at-least-once: không mất, nhưng trùng. Nó là mặc định đúng cho phần lớn hệ thống, kèm consumer idempotent.

Sơ đồ thứ hai: commit trước (hoặc auto commit với xử lý bất đồng bộ), consumer chết trước khi xử lý xong.

```flow
title: Commit trước khi xử lý xong rồi chết: record bị mất
actors: Consumer A, Worker pool, Broker, Consumer B
Consumer A -> Broker: poll() partition 3 từ offset 1024
Broker --> Consumer A: record 1024 đến 1026
Consumer A -> Worker pool: đẩy ba record vào executor | Vòng poll quay lại ngay, không chờ xử lý.
Consumer A -> Broker: poll() lần sau, auto commit position 1027 | Auto commit ghi vị trí đã nhận, không phải đã xử lý.
Worker pool -x Worker pool: pod bị kill khi ORD-1002, ORD-1003 còn trong hàng đợi
Consumer B -> Broker: nhận partition 3, đọc từ committed offset 1027
note Consumer B: ORD-1002 và ORD-1003 không bao giờ được xử lý: at-most-once ngoài ý muốn
```

Bảng tóm tắt:

| Mức | Thứ tự | Khi sự cố | Ví dụ hợp lý |
|---|---|---|---|
| At-most-once | Commit → xử lý | Mất | Metric, log không quan trọng |
| At-least-once | Xử lý → commit | Trùng | Hầu hết nghiệp vụ, kèm idempotent |
| Exactly-once (hiệu quả) | Xử lý và commit nguyên tử | Không mất, không trùng | Kafka → Kafka với transaction; hoặc ghi offset cùng transaction database |

### 3.6 `auto.offset.reset`: khi không có offset để dùng

`auto.offset.reset` được dùng trong **hai** trường hợp, trường hợp thứ hai hay bị quên:

1. Group **chưa có** committed offset cho partition (group mới, partition mới thêm vào topic, offset đã hết hạn).
2. Committed offset **nằm ngoài khoảng** log còn giữ (nhỏ hơn log-start offset vì retention đã xoá, hoặc lớn hơn log-end do sự cố).

Giá trị:

- `latest` (mặc định của client): bắt đầu ở cuối log, chỉ đọc record mới. Mọi record trước đó bị bỏ qua.
- `earliest`: bắt đầu ở log-start offset, đọc toàn bộ dữ liệu còn giữ.
- `none`: ném `NoOffsetForPartitionException` (hoặc `OffsetOutOfRangeException`), consumer dừng; con người quyết định.
- Kafka 4.0 thêm `by_duration:<thời lượng ISO-8601>` (KIP-1106), ví dụ `by_duration:PT6H`: bắt đầu từ record cách đây 6 giờ.

Hệ quả thực tế: `latest` cho group mới gây bỏ sót (sự cố `loyalty`); `earliest` cho group mới đọc lại toàn bộ 7 ngày dữ liệu (có thể là hàng triệu record, gửi hàng triệu email nếu consumer có tác dụng phụ). Không có giá trị nào đúng cho mọi group; đó là quyết định nghiệp vụ.

### 3.7 Offset hết hạn

Committed offset không sống mãi. Từ Kafka 2.1, khi một group **không còn thành viên nào** (empty), sau `offsets.retention.minutes` (mặc định 10.080 phút, tức 7 ngày) offset của group bị xoá. Lần sau group chạy lại, nó không có offset và rơi vào `auto.offset.reset`.

Trường hợp hay gặp: một job đối soát chạy mỗi tháng một lần bằng consumer group; mỗi lần chạy, offset tháng trước đã hết hạn, job đọc lại từ đầu hoặc từ cuối tuỳ cấu hình. Cách xử lý: lưu offset ở nơi khác (database) và `seek` khi khởi động, hoặc tăng `offsets.retention.minutes` có chủ đích, hoặc đọc theo thời gian thay vì theo group.

## 4. Sử dụng trong thực tế

### 4.1 Chọn `AckMode` cho `notification-service`

Email được gửi qua nhà cung cấp mất ~300 ms mỗi lần; một lô 500 record mất tới 150 giây. Với `BATCH`, consumer chết giữa lô thì tới 500 email bị gửi lại. ShopNow chọn `RECORD` cho listener này và giảm `max.poll.records`:

```yaml
spring:
  kafka:
    consumer:
      group-id: notification
      auto-offset-reset: earliest
      max-poll-records: 50
    listener:
      ack-mode: record
```

Điểm quyết định:

- `ack-mode: record`: mỗi email xong là commit; sự cố chỉ gây làm lại tối đa một record đang xử lý. Đổi lại mỗi record thêm một lượt commit (~vài ms), chấp nhận được vì xử lý mất 300 ms.
- `max-poll-records: 50`: 50 × 300 ms = 15 giây mỗi vòng, xa ngưỡng `max.poll.interval.ms` 5 phút ngay cả khi nhà cung cấp chậm gấp 10 lần.
- Với `search-indexer` (mỗi record vài ms, lô lớn), giữ `BATCH`: commit mỗi record ở đó tốn hơn chính việc xử lý.

Kiểm chứng: metric `kafka.consumer.coordinator.commit.rate` (Micrometer: `kafka_consumer_coordinator_commit_rate`) tăng tương ứng; test kill pod giữa chừng và đếm email trùng trên môi trường staging.

### 4.2 Commit thủ công khi xử lý xong ở chỗ khác

`invoice-service` nhận `OrderPaid`, gọi dịch vụ xuất hoá đơn điện tử; chỉ khi có số hoá đơn mới coi là xong:

```java
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

@Component
class OrderPaidListener {
    private final InvoiceService invoices;

    OrderPaidListener(InvoiceService invoices) { this.invoices = invoices; }

    @KafkaListener(topics = "payment-events", groupId = "invoice",
                   properties = "max.poll.records=20")
    void on(ConsumerRecord<String, OrderPaid> record, Acknowledgment ack) {
        InvoiceResult result = invoices.issueIfAbsent(record.value());
        if (result.isFinal()) {
            ack.acknowledge();            // xong thật: được phép commit
        } else {
            // chưa xong (hệ thống hoá đơn đang bảo trì): không ack, ném lỗi để error handler retry
            throw new InvoiceNotReadyException(record.key());
        }
    }
}
```

Cấu hình thêm `spring.kafka.listener.ack-mode: manual`. Điểm quyết định: **không** "bỏ qua ack rồi đi tiếp" ở nhánh lỗi. Nếu không ack mà vẫn trả về bình thường, record kế tiếp được xử lý và được ack, và vì commit là một con số, ack record sau đồng nghĩa coi record lỗi là xong. Ở nhánh lỗi phải ném ngoại lệ để error handler giữ vị trí và thử lại.

### 4.3 Xem offset và lag của group

```bash
kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 --describe --group notification
```

```text
GROUP         TOPIC         PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG    CONSUMER-ID
notification  order-events  0          881203          881210          7      consumer-notification-1-...
notification  order-events  3          640115          702311          62196  consumer-notification-2-...
```

Đọc: partition 3 tụt 62 nghìn record trong khi partition 0 gần như bắt kịp, gợi ý partition nóng hoặc một record làm consumer kẹt. Nếu cột `CONSUMER-ID` trống trong khi `LAG` tăng, group không có ai đang đọc partition đó. Lag theo **thời gian** (record cũ nhất chưa xử lý đã bao lâu) dễ đặt cảnh báo hơn lag theo số record; bài [Vận hành Kafka](kafka-operations-tuning) dùng công cụ như Burrow hoặc exporter để đo.

### 4.4 Reset offset an toàn bằng CLI

Tình huống: bản deploy lúc 14:00 có lỗi khiến `search-indexer` ghi sai dữ liệu tới 15:20. Sau khi sửa code, cần xử lý lại từ 13:55.

Quy trình:

```bash
# 1. Dừng mọi consumer của group (scale về 0); reset chỉ chạy khi group không có thành viên
kubectl scale deploy/search-indexer --replicas=0

# 2. Chạy thử: xem offset mới sẽ là bao nhiêu (mặc định là dry-run)
kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 --group search-indexer \
  --topic order-events --reset-offsets --to-datetime 2026-11-13T13:55:00.000+07:00 --dry-run

# 3. Đọc kỹ bảng NEW-OFFSET, so với CURRENT-OFFSET, ước lượng số record sẽ xử lý lại
# 4. Thực thi
kafka-consumer-groups.sh --bootstrap-server kafka-1:9092 --group search-indexer \
  --topic order-events --reset-offsets --to-datetime 2026-11-13T13:55:00.000+07:00 --execute

# 5. Chạy lại consumer và theo dõi lag giảm dần
kubectl scale deploy/search-indexer --replicas=4
```

Điểm quyết định:

- **Luôn chỉ định `--topic`** (có thể kèm partition: `--topic order-events:3,4`), không dùng `--all-topics` trừ khi chắc chắn.
- **Chạy `--dry-run` trước**, lưu kết quả `--describe` trước khi reset để có thể quay lại (`--from-file` nhận CSV offset).
- Chỉ reset group mà consumer **idempotent** hoặc chấp nhận làm lại (indexer ghi đè tài liệu: an toàn; notification gửi email: nguy hiểm).
- Các lựa chọn khác: `--to-earliest`, `--to-latest`, `--to-offset 1000`, `--shift-by -500`, `--by-duration PT2H`.

### 4.5 Đọc lại bằng code: seek theo thời gian

Khi cần đọc lại theo lịch (dựng lại index mỗi đêm cho một khoảng thời gian), làm trong code thay vì CLI:

```java
import java.time.Instant;
import java.util.Map;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.AbstractConsumerSeekAware;
import org.springframework.stereotype.Component;

@Component
class ReindexListener extends AbstractConsumerSeekAware {

    private final Instant replayFrom;

    ReindexListener(ReindexProperties props) { this.replayFrom = props.replayFrom(); }

    @Override
    public void onPartitionsAssigned(Map<TopicPartition, Long> assignments,
                                     ConsumerSeekCallback callback) {
        super.onPartitionsAssigned(assignments, callback);
        callback.seekToTimestamp(assignments.keySet(), replayFrom.toEpochMilli());
    }

    @KafkaListener(topics = "order-events", groupId = "reindex-2026-11-13")
    void on(OrderEvent event) { /* ghi đè tài liệu tìm kiếm */ }
}
```

Điểm quyết định: dùng **group riêng** có ngày trong tên cho đợt đọc lại, không động vào group chính; `seekToTimestamp` dùng chỉ mục thời gian của Kafka để tìm offset đầu tiên có timestamp ≥ mốc. Lưu ý: hàm này chạy ở **mọi** lần được gán partition, kể cả sau rebalance; đợt chạy dài cần cờ "đã seek" để không quay lại từ đầu mỗi lần rebalance.

### 4.6 Quy trình triển khai một consumer group mới

Checklist ShopNow dùng cho mỗi group mới:

1. **Cần đọc từ đâu?** Chỉ sự kiện mới (`latest`), toàn bộ dữ liệu còn giữ (`earliest`), hay từ một mốc (reset theo thời gian trước khi chạy lần đầu)?
2. **Consumer có tác dụng phụ ra ngoài không** (email, SMS, gọi đối tác)? Nếu có và chọn `earliest`, xác nhận số record sẽ xử lý và có khoá idempotent.
3. **Tên group** theo mục đích, ổn định (`loyalty-points`), không sinh ngẫu nhiên.
4. **Tạo offset trước** nếu cần mốc cụ thể: chạy `--reset-offsets --to-datetime ... --execute` cho group khi chưa có thành viên; lần chạy đầu sẽ dùng offset này thay vì `auto.offset.reset`.
5. **Cảnh báo lag** cho group mới trước khi bật ở production.

Với `loyalty`, đội chọn tích điểm cho đơn từ ngày ra mắt chương trình: reset group về `2026-11-01T00:00:00.000+07:00` trước khi deploy lần đầu, `auto-offset-reset: none` để nếu offset vì lý do nào đó không có, service dừng và báo động thay vì tự chọn.

## 5. Bẫy thường gặp và sự cố

### 5.1 Reset nhầm về đầu, gửi lại hàng triệu email

- **Triệu chứng:** tổng đài nhận hàng trăm cuộc gọi "sao tôi nhận email đơn hàng tháng trước"; nhà cung cấp email báo vượt hạn mức.
- **Nguyên nhân gốc:** lệnh `--reset-offsets --to-earliest --all-topics --execute` trên group `notification` để xử lý lại vài record lỗi; consumer không có khoá idempotent.
- **Khắc phục ngay:** scale consumer về 0; reset group về `--to-datetime` của thời điểm trước sự cố (lấy từ bảng `--describe` đã lưu hoặc từ log), chạy lại.
- **Phòng ngừa:** quy trình reset bắt buộc dry-run và người thứ hai duyệt; consumer có tác dụng phụ phải idempotent theo khoá nghiệp vụ; xử lý lại vài record bằng công cụ phát lại DLT thay vì reset cả group.

### 5.2 Chuyển việc sang thread pool, mất message khi deploy

- **Triệu chứng:** một phần nhỏ đơn không bao giờ được trừ kho; chỉ xảy ra quanh giờ deploy.
- **Nguyên nhân gốc:** listener đẩy record vào `ExecutorService` rồi trả về ngay để "tăng tốc"; container commit lô ngay sau đó. Pod tắt khi hàng đợi executor còn việc.
- **Khắc phục ngay:** đối chiếu đơn với bảng kho, xử lý bù.
- **Phòng ngừa:** không trả về trước khi xử lý xong; muốn song song thì tăng partition hoặc dùng thư viện xử lý song song có quản lý offset (bài [Bài toán thực tế](kafka-real-world-problems)).

### 5.3 Group mới với `latest` bỏ sót dữ liệu

- **Triệu chứng:** service mới chạy được 2 ngày, phát hiện thiếu dữ liệu giai đoạn trước lần chạy đầu.
- **Nguyên nhân gốc:** không cấu hình `auto-offset-reset`, mặc định `latest`.
- **Khắc phục ngay:** chạy một group bù riêng đọc khoảng thiếu bằng `seekToTimestamp`, dừng khi tới mốc lần chạy đầu.
- **Phòng ngừa:** checklist mục 4.6.

### 5.4 Offset hết hạn ở consumer chạy theo đợt

- **Triệu chứng:** job đối soát hằng tháng mỗi lần chạy lại xử lý toàn bộ 30 ngày dữ liệu (hoặc không xử lý gì).
- **Nguyên nhân gốc:** group rỗng hơn 7 ngày, offset bị xoá theo `offsets.retention.minutes`; lần chạy sau rơi vào `auto.offset.reset`.
- **Khắc phục ngay:** reset về mốc đúng trước khi chạy.
- **Phòng ngừa:** job theo đợt tự lưu mốc đã xử lý trong database và `seek`; hoặc tính khoảng thời gian cần đọc từ lịch chạy.

### 5.5 Quên `acknowledge()` ở một nhánh

- **Triệu chứng:** lag của group `invoice` không bao giờ về 0 dù consumer chạy bình thường; mỗi lần deploy, vài trăm hoá đơn được xử lý lại.
- **Nguyên nhân gốc:** `AckMode.MANUAL`, một nhánh `return` sớm (đơn đã có hoá đơn) không gọi `ack.acknowledge()`.
- **Khắc phục ngay:** thêm ack ở mọi nhánh kết thúc bình thường.
- **Phòng ngừa:** chỉ dùng `MANUAL` khi thật cần; test kiểm tra committed offset sau khi xử lý từng loại record.

:::pitfall Commit offset lớn hơn record đang lỗi
Vì committed offset là một con số, commit record 1.026 đồng nghĩa coi 1.024 và 1.025 là xong. Code "bỏ qua record lỗi, xử lý tiếp, commit" không giữ được record lỗi để làm lại sau. Record lỗi phải đi đâu đó có chủ đích (retry, dead letter topic) trước khi vị trí vượt qua nó.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách commit | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| Auto commit (client gốc) | Không cần code | Mất message nếu xử lý bất đồng bộ; trùng tới 5 giây dữ liệu | Script, log không quan trọng |
| `BATCH` (Spring mặc định) | Ít lượt commit, nhanh | Làm lại tối đa một lô khi sự cố | Xử lý nhanh, idempotent |
| `RECORD` | Làm lại ít nhất | Một lượt commit mỗi record | Xử lý chậm, tác dụng phụ đắt |
| `MANUAL` | Kiểm soát lúc nào xong | Dễ quên ack, dễ ack sai | Hoàn tất phụ thuộc điều kiện |
| Offset trong database | Exactly-once với database | Tự quản lý `seek`, phức tạp | Consumer ghi vào một database duy nhất |

| `auto.offset.reset` | Rủi ro | Hợp với |
|---|---|---|
| `latest` | Bỏ sót dữ liệu cũ | Consumer chỉ quan tâm hiện tại (giám sát, cache tạm) |
| `earliest` | Xử lý lại khối lượng lớn | Consumer idempotent, cần đầy đủ (indexer, analytics) |
| `none` | Dừng, cần người xử lý | Tài chính, nơi bỏ sót hay làm lại đều đắt |

## 7. Góc phỏng vấn

:::interview "Commit offset là gì? Auto commit hoạt động thế nào và có rủi ro gì?"
Committed offset là vị trí record tiếp theo cần xử lý của một group trên một partition, lưu trong topic compact `__consumer_offsets` qua group coordinator; consumer khởi động lại hoặc nhận partition sau rebalance sẽ đọc từ đó. Auto commit của client gốc chạy bên trong `poll()`: nếu đã quá `auto.commit.interval.ms` (5 giây), nó commit mọi offset đã được `poll` trả về trước đó, không biết đã xử lý xong chưa. Xử lý đồng bộ trong vòng poll thì thành at-least-once; chuyển record sang thread khác thì có thể mất (at-most-once). Spring Kafka tắt auto commit của client và commit sau khi listener trả về theo `AckMode`. Điểm cộng: commit là một con số nên commit record sau là coi record trước xong.
:::

:::interview "auto.offset.reset earliest và latest khác nhau thế nào? Sai lầm hay gặp khi tạo consumer group mới?"
Chỉ dùng khi group không có committed offset (group mới, offset hết hạn sau 7 ngày group rỗng, partition mới) hoặc offset nằm ngoài dữ liệu còn giữ. `latest` (mặc định) bắt đầu ở cuối log, bỏ qua dữ liệu cũ; `earliest` đọc từ record cũ nhất còn giữ; `none` báo lỗi. Sai lầm: để mặc định `latest` cho service mới cần dữ liệu từ trước, bị thiếu; hoặc `earliest` cho consumer gửi email, gửi lại toàn bộ dữ liệu 7 ngày. Cách làm đúng: quyết định có chủ đích, reset offset về mốc cụ thể trước lần chạy đầu, consumer có tác dụng phụ phải idempotent.
:::

:::interview "Làm sao đọc lại message cũ? Reset offset của một consumer group thế nào cho an toàn?"
Dời committed offset về trước bằng `kafka-consumer-groups.sh --reset-offsets` với `--to-datetime`, `--to-offset`, `--shift-by`, `--to-earliest`; group phải không có thành viên nên dừng consumer trước. Luôn chỉ định topic và partition, chạy `--dry-run`, lưu offset hiện tại để quay lại, rồi `--execute`. Trong code dùng `seek`, `seekToTimestamp` qua `ConsumerSeekAware`. An toàn hơn: đọc lại bằng một group riêng thay vì động vào group chính; chỉ đọc lại cho consumer idempotent. Dữ liệu chỉ đọc lại được nếu còn trong retention.
:::

## Key takeaways

- Committed offset là một con số cho mỗi (group, partition): "mọi thứ trước đây đã xong"; lưu trong `__consumer_offsets`.
- Xử lý rồi commit cho at-least-once (có trùng); commit rồi xử lý cho at-most-once (có mất); mặc định nên là at-least-once kèm consumer idempotent.
- Auto commit chỉ an toàn khi xử lý đồng bộ trong vòng `poll`; không trả về listener trước khi xử lý xong.
- `auto.offset.reset` là quyết định nghiệp vụ, áp dụng cả khi offset hết hạn hoặc nằm ngoài retention.
- Reset offset: dừng group, chỉ định topic, dry-run, lưu offset cũ, ưu tiên group riêng để đọc lại.
