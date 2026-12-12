---
id: art-kafka-consumer-rebalancing
slug: kafka-consumer-rebalancing
title: "Consumer group và rebalance: max.poll.interval, cooperative, static membership"
summary: "Cách consumer group vận hành bên trong: hai nhịp tim heartbeat và poll, eager vs cooperative rebalance, static membership trên K8s, KIP-848 (Kafka 4.0), Testcontainers tái hiện bug và checklist review cấu hình."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 26
tags: [kafka, consumer-group, rebalance, cooperative-sticky, static-membership, kip-848, max-poll-interval]
updatedAt: 2026-12-12
relatedQuestions: [q-kafka-03, q-kafka-19, q-kafka-20]
relatedArticles: [kafka-fundamentals, kafka-offset-commit, kafka-partitioning-ordering, kafka-error-handling, kafka-operations-tuning, kafka-production-incidents, kafka-consumer-poll-loop]
---

Một lần rebalance kéo dài vài giây trên Kafka gần như không ai để ý. Nhưng khi rebalance lặp lại mỗi vài phút trên production, consumer group sẽ rơi vào trạng thái đứng hình: lag tăng dựng đứng, cùng một lô message bị xử lý đi xử lý lại, và database phía sau càng quá tải thêm. Phần lớn sự cố "rebalance loop" xuất phát từ việc hiểu nhầm hai ngưỡng timeout của consumer. Bài này mổ xẻ cơ chế bên trong của consumer group và cách cấu hình Spring Kafka để deploy, scale hay gặp tải đột biến không còn làm cả group đứng khựng.

*(Đã nắm cơ bản consumer group? Bạn có thể lướt nhanh Mục 1 và nhảy thẳng sang Mục 2.2 trở đi để xem cơ chế hai nhịp tim, cấu hình Spring Boot + K8s, Testcontainers và Checklist review PR.)*

## 1. Tổng quan: bài toán và bản chất của rebalance

### 1.1 Vấn đề thực tế trên production

`inventory-service` của **ShopNow** chạy 6 pod Spring Boot đọc topic `order-events` (12 partition). Trong một đợt flash sale, ba chuyện khó chịu xảy ra liên tiếp:

- **Rebalance loop đốt lag:** Mỗi lần `poll()` kéo về mặc định 500 record để trừ kho trong PostgreSQL. Khi database chậm lại, xử lý hết một lô mất hơn 5 phút → consumer bị đá khỏi group → partition giao sang pod khác → 500 record đó chạy lại từ đầu, càng dội tải vào database. Chỉ trong 40 phút, lag nhảy từ vài trăm lên **2 triệu message** (số liệu minh hoạ).
- **Deploy làm đứt quãng thông lượng:** Mỗi lần deploy cuốn chiếu 6 pod, cả group dừng xử lý khoảng 12 lần (mỗi pod tắt và bật lại), mỗi lần đứng hình 10–30 giây.
- **Scale lên lại gây chậm trước khi nhanh:** Khi HPA thêm pod mới vì CPU cao, pod mới tham gia group lại kích hoạt thêm một đợt dừng toàn group.

### 1.2 Rebalance là gì và 5 nguyên nhân kích hoạt

Trong một consumer group, mỗi partition tại một thời điểm chỉ do đúng một consumer đọc. **Rebalance** là quá trình group chia lại danh sách partition mỗi khi tập thành viên hoặc tập partition thay đổi: thành viên cũ phải **nhả** partition bị chuyển chủ (commit offset, dừng đọc) trước khi thành viên mới **nhận** và đọc tiếp từ committed offset.

Nên đọc trước [Offset và commit](kafka-offset-commit) nếu bạn chưa quen cơ chế commit offset. Có đúng 5 tình huống làm Kafka kích hoạt rebalance:

1. **Thành viên mới vào group** (khởi động pod, autoscaler scale lên, pod restart).
2. **Thành viên rời chủ động** (ứng dụng tắt sạch và gửi `LeaveGroup`).
3. **Thành viên mất dấu (coi như chết)**: không gửi **heartbeat** (tín hiệu báo sống từ thread nền) trong khoảng `session.timeout.ms`.
4. **Thành viên xử lý quá chậm**: không quay lại gọi `poll()` trong khoảng `max.poll.interval.ms` nên tự rời group.
5. **Thay đổi metadata topic**: tăng số partition của topic đang đọc, hoặc subscription theo regex khớp thêm topic mới vừa tạo.

## 2. Kiến trúc và cơ chế hoạt động

Để xử lý triệt để rebalance, bạn cần nhớ một **mô hình tư duy cốt lõi**: mỗi Kafka consumer có **hai nhịp tim độc lập**.

- **Nhịp tim 1 — Heartbeat thread nền (`session.timeout.ms`, mặc định 45 giây từ Kafka 3.0):** chứng minh *tiến trình JVM* còn sống và còn kết nối mạng.
- **Nhịp tim 2 — Vòng lặp `poll()` (`max.poll.interval.ms`, mặc định 5 phút):** chứng minh *vòng xử lý nghiệp vụ* vẫn đang tiến tới chứ không bị kẹt.

Một tiến trình sống khoẻ, gửi heartbeat đều đặn mỗi 3 giây nhưng bị treo 6 phút khi gọi database vẫn bị loại khỏi group vì vi phạm nhịp tim thứ hai.

| Tham số / Khái niệm | Vai trò | Mặc định (Kafka 3.x) |
|---|---|---|
| **Group coordinator** | Broker quản lý thành viên & offset của group | Leader của partition `__consumer_offsets` tương ứng |
| **Generation** | Số phiên bản của phân công partition, tăng sau mỗi rebalance | — |
| `heartbeat.interval.ms` | Chu kỳ thread nền gửi heartbeat tới coordinator | `3000` (3 giây) |
| `session.timeout.ms` | Quá mức này không thấy heartbeat → coi như chết | `45000` (45 giây) |
| `max.poll.interval.ms` | Khoảng thời gian tối đa giữa hai lần gọi `poll()` | `300000` (5 phút) |
| `max.poll.records` | Số record tối đa trả về trong một lần `poll()` | `500` |
| `partition.assignment.strategy` | Danh sách **assignor** (thuật toán chia partition) hỗ trợ | `[RangeAssignor, CooperativeStickyAssignor]` |

### 2.1 Giao thức cổ điển: `JoinGroup` và `SyncGroup`

Ở giao thức cổ điển (mặc định trên Kafka 3.x và vẫn tồn tại ở 4.x), mỗi lần rebalance chạy qua 6 bước:

1. **Tìm coordinator:** consumer gửi `FindCoordinator` kèm `group.id` để biết broker nào quản lý group.
2. **`JoinGroup` (điểm nghẽn rào chắn):** mọi thành viên gửi yêu cầu tham gia kèm danh sách topic và các assignor mình hỗ trợ. Coordinator phải chờ *tất cả* thành viên đang sống quay lại gọi `poll()` để gửi `JoinGroup` (tối đa tới `max.poll.interval.ms` của thành viên chậm nhất).
3. **Chọn leader và assignor chung:** coordinator tăng **generation**, chọn một consumer làm **group leader** và chọn assignor đầu tiên mà mọi thành viên cùng hỗ trợ.
4. **Tính phân công ở phía client:** group leader (chính là một consumer, không phải broker) chạy thuật toán assignor để chia partition cho cả group.
5. **`SyncGroup`:** leader gửi bảng phân công lên coordinator; các thành viên khác gửi `SyncGroup` rỗng để nhận danh sách partition mới của mình.
6. **Tiếp tục đọc:** mỗi thành viên lấy committed offset cho partition vừa nhận và đọc tiếp.

Điểm yếu lớn nhất của giao thức cổ điển nằm ở bước 2: chỉ cần **một** consumer đang bận xử lý một lô mất 4 phút, cả group phải đứng chờ tới 4 phút mới hoàn tất rebalance.

### 2.2 Hai nhịp tim: vì sao xử lý chậm gây rebalance loop

Từ Kafka 0.10.1, heartbeat chạy trên thread nền riêng của consumer:

1. Thread nền gửi `Heartbeat` mỗi `heartbeat.interval.ms` (3 giây). Nếu coordinator trả về cờ "đang rebalance", consumer sẽ tham gia lại ở lần `poll()` tiếp theo.
2. Nếu coordinator không nhận được heartbeat trong `session.timeout.ms` (45 giây — do pod bị `SIGKILL`, đứt mạng hoặc GC pause quá dài), coordinator loại thành viên đó và kích hoạt rebalance.
3. Song song, thread nền kiểm tra thời điểm gọi `poll()` gần nhất. Nếu khoảng cách vượt `max.poll.interval.ms` (5 phút), chính thread nền sẽ **chủ động gửi `LeaveGroup`** để nhả partition cho pod khác xử lý.
4. Khi luồng chính xử lý xong lô chậm và gọi commit offset, broker từ chối bằng `CommitFailedException` vì generation đã thay đổi. Lần `poll()` kế tiếp, consumer lại xin vào group và kích hoạt thêm một đợt rebalance mới.

Sơ đồ dưới đây tái hiện đúng vòng lặp rebalance trong đợt flash sale ở Mục 1.1:

```flow
title: Xử lý lô vượt max.poll.interval.ms: bị đá, rebalance, chạy trùng
actors: Consumer A, Heartbeat thread A, Group coordinator, Consumer B
Consumer A -> Group coordinator: poll() nhận 500 record của partition 4 | DB chậm (0,7 giây/record) nên cả lô mất 350 giây.
Heartbeat thread A -> Group coordinator: heartbeat mỗi 3 giây | Tiến trình vẫn sống, session.timeout.ms không nổ.
Heartbeat thread A -> Heartbeat thread A: đã 300 giây chưa thấy poll() | Vượt ngưỡng max.poll.interval.ms.
Heartbeat thread A -> Group coordinator: LeaveGroup | Consumer chủ động rời group để partition không bị kẹt.
Group coordinator -> Consumer B: rebalance, generation 42 | Cả group dừng lại chia partition (eager).
Group coordinator --> Consumer B: giao thêm partition 4
Consumer B -> Consumer B: đọc partition 4 từ committed offset cũ | 500 record lại chạy lại từ đầu.
Consumer A -x Group coordinator: commit sau khi xong lô: CommitFailedException | Generation đã cũ, commit bị từ chối.
Consumer A -> Group coordinator: poll() lần sau: tham gia lại → rebalance tiếp | Nếu B cũng chậm, vòng lặp cứ thế tiếp diễn.
note Group coordinator: Sửa đúng chỗ: giảm max.poll.records và đặt DB timeout, không tăng session.timeout.ms
```

Khi gặp tình huống này, nút cần vặn đầu tiên là **giảm `max.poll.records`** (giảm khối lượng việc mỗi vòng) và đặt timeout cho phụ thuộc bên ngoài, rồi mới cân nhắc `max.poll.interval.ms`. Tăng `session.timeout.ms` hoàn toàn vô tác dụng vì tiến trình vẫn gửi heartbeat bình thường — thậm chí còn làm chậm thời gian phát hiện khi pod chết thật.

### 2.3 Eager vs Cooperative rebalance và các chiến lược Assignor

| Assignor | Cách chia partition | Kiểu rebalance | Khi nào cần chú ý |
|---|---|---|---|
| `RangeAssignor` | Chia đoạn liên tiếp theo từng topic | Eager | Dễ lệch tải khi group đọc nhiều topic ít partition |
| `RoundRobinAssignor` | Chia xoay vòng đều mọi partition | Eager | Đều hơn, nhưng không giữ partition cũ khi rebalance |
| `StickyAssignor` | Chia đều và cố giữ partition đang có | Eager | Ít đổi chủ hơn nhưng vẫn bắt cả group dừng lúc chia |
| `CooperativeStickyAssignor` | Chia đều và giữ partition đang có | **Cooperative** | Chỉ tạm dừng đúng các partition phải chuyển chủ |

- **Eager (stop-the-world):** Trước khi gửi `JoinGroup`, **mọi** thành viên phải nhả **toàn bộ** partition đang giữ (kể cả những partition lát nữa vẫn trả lại cho chính nó). Trong suốt quá trình rebalance, cả group dừng xử lý.
- **Cooperative (incremental, KIP-429):** Chia thành **hai lượt nhẹ**:
  1. Lượt 1: mọi thành viên giữ nguyên và **vẫn tiếp tục xử lý** các partition hiện có trong lúc gửi `JoinGroup`. Nhận kết quả xong, chỉ ai có partition cần chuyển đi mới commit và nhả đúng phần đó.
  2. Lượt 2: các partition vừa được nhả mới được giao cho chủ mới.

```flow
title: Cooperative rebalance khi autoscaler thêm Consumer C (topic 6 partition)
actors: Consumer A, Consumer B, Consumer C, Group coordinator
note Group coordinator: Ban đầu: A giữ P0 P1 P2, B giữ P3 P4 P5
Consumer C -> Group coordinator: JoinGroup | Pod mới khởi động.
Group coordinator -> Consumer A: rebalance lượt 1 | A gửi JoinGroup kèm P0 P1 P2 và vẫn xử lý bình thường.
Group coordinator -> Consumer B: rebalance lượt 1 | B vẫn xử lý P3 P4 P5.
Group coordinator --> Consumer A: đích mới P0 P1, nhả P2 | Chỉ thu hồi đúng partition cần chuyển.
Group coordinator --> Consumer B: đích mới P3 P4, nhả P5
Consumer A -> Consumer A: commit và nhả P2, giữ P0 P1 chạy tiếp | P0, P1 không gián đoạn giây nào.
Consumer B -> Consumer B: commit và nhả P5, giữ P3 P4 chạy tiếp
Group coordinator -> Consumer C: rebalance lượt 2: gán P2 P5 | Giao phần vừa nhả cho C.
Consumer C -> Consumer C: đọc P2 P5 từ committed offset | Chỉ P2 và P5 ngắt vài giây.
```

Từ Kafka 3.0, mặc định của client là `[RangeAssignor, CooperativeStickyAssignor]`: group vẫn dùng `Range` (do đứng đầu), nhưng nhờ có sẵn `CooperativeStickyAssignor` trong danh sách, bạn chỉ cần **một lượt deploy cuốn chiếu** để chuyển hẳn sang cooperative (xem Mục 3.2).

### 2.4 Static membership (KIP-345)

Bình thường mỗi lần pod khởi động lại sẽ sinh một `member.id` mới, gây ra hai lần rebalance (tắt pod + bật pod). **Static membership** (từ Kafka 2.3) gán cho mỗi consumer một định danh cố định qua `group.instance.id`:

1. Khi tắt pod, consumer static **không gửi `LeaveGroup`**.
2. Coordinator tạm giữ nguyên danh sách partition của nó trong suốt `session.timeout.ms`.
3. Nếu pod khởi động lại với đúng `group.instance.id` trước khi hết `session.timeout.ms`, coordinator trả lại đúng các partition cũ mà **không có rebalance nào xảy ra**.
4. Nếu quá `session.timeout.ms` vẫn chưa thấy quay lại, coordinator mới coi là chết thật và rebalance.
5. Nếu hai pod vô tình chạy cùng một `group.instance.id`, consumer cũ lập tức bị chặn với `FencedInstanceIdException`.

Static membership cực hợp khi deploy cuốn chiếu với StatefulSet (tên pod cố định) hoặc consumer giữ local state/cache nặng. Đổi lại, nếu một pod chết thật, các partition của nó sẽ đứng im chờ hết `session.timeout.ms` (thường đặt 1–3 phút).

### 2.5 Giao thức mới KIP-848 trên Kafka 4.0+

Từ Kafka 4.0, giao thức consumer group thế hệ mới (**KIP-848**) đã sẵn sàng cho production (bật bằng `group.protocol=consumer` ở client) và loại bỏ gần như toàn bộ rào chắn của giao thức cổ điển:

- **Bỏ `JoinGroup`/`SyncGroup`:** consumer chỉ gửi `ConsumerGroupHeartbeat` định kỳ kèm partition đang giữ.
- **Broker tính phân công (server-side assignor):** không còn phải chọn một consumer làm leader; broker tự chia bằng assignor `uniform` hoặc `range`.
- **Không còn rào chắn toàn group:** partition được thu hồi và gán theo từng thành viên độc lập (luôn là incremental), một consumer chậm không còn kéo cả group đứng chờ.
- **Thay đổi cấu hình:** các tham số `session.timeout.ms`, `heartbeat.interval.ms` và `partition.assignment.strategy` không còn đặt ở client (chuyển sang cấu hình broker `group.consumer.session.timeout.ms`, `group.consumer.heartbeat.interval.ms` và phía client dùng `group.remote.assignor`). Riêng `max.poll.interval.ms` vẫn cấu hình ở client.

## 3. Triển khai thực tế và kiểm thử

Mục này đưa vào cấu hình Spring Boot 3.x, Kubernetes và bài test Testcontainers hoàn chỉnh để khoá chặn sự cố rebalance loop ngay từ CI.

### 3.1 Tính tham số poll và bật Cooperative Sticky

Đo thực tế ở `inventory-service` lúc flash sale: trừ kho 1 record trung bình 40 ms, p99 là 400 ms, lúc database căng nhất là 1 giây. Kiểm tra nhanh điều kiện an toàn:

```text
Thời gian xấu nhất 1 lô = max.poll.records × thời gian 1 record
500 × 1s = 500s > 300s (max.poll.interval.ms) -> bị đá khỏi group
100 × 1s = 100s < 300s                        -> an toàn (dư 3x)
```

Cấu hình tương ứng trong `application.yml`:

```yaml
spring:
  kafka:
    consumer:
      group-id: inventory
      max-poll-records: 100
      properties:
        max.poll.interval.ms: 300000
        session.timeout.ms: 45000
        heartbeat.interval.ms: 3000
        partition.assignment.strategy: org.apache.kafka.clients.consumer.CooperativeStickyAssignor
```

Ba điểm cần chốt cùng cấu hình trên:
- **Giảm `max-poll-records` thay vì tăng `max.poll.interval.ms` lên hàng chục phút:** nếu đặt 30 phút, một consumer bị deadlock thật sẽ ôm chết partition suốt 30 phút không ai hay biết.
- **Giữ `heartbeat.interval.ms` ≤ 1/3 `session.timeout.ms`** để một vài nhịp heartbeat bị trễ mạng không gây rebalance giả.
- **Đặt timeout cứng ở tầng DB/HTTP** (ví dụ PostgreSQL `statement_timeout = 5s`): bạn chỉ tính được thời gian xấu nhất của một lô khi mỗi lời gọi ra ngoài đều có trần thời gian rõ ràng. Trường hợp cần tạm dừng chờ phụ thuộc bên ngoài hồi phục thay vì `Thread.sleep()` trong listener, hãy gọi `consumer.pause(partitions)` (hoặc `MessageListenerContainer.pause()` trong Spring Kafka) — container vẫn tiếp tục gọi `poll()` rỗng nên không bao giờ vi phạm `max.poll.interval.ms`.

### 3.2 Chuyển sang Cooperative không downtime

- **Nếu dự án đang dùng mặc định của Kafka 3.0+** (`[RangeAssignor, CooperativeStickyAssignor]`): chỉ cần **1 lượt deploy cuốn chiếu** với cấu hình chỉ giữ `CooperativeStickyAssignor` như trên. Khi pod mới đầu tiên lên, giao của hai tập assignor là `CooperativeStickyAssignor`, cả group lập tức chuyển sang cooperative an toàn.
- **Nếu dự án cũ trước đó đã cấu hình cứng chỉ có `RangeAssignor`**: bắt buộc phải qua **2 lượt deploy** — lượt 1 đặt `[CooperativeStickyAssignor, RangeAssignor]`, lượt 2 mới xoá `RangeAssignor`. Nếu nhảy thẳng sang chỉ `CooperativeStickyAssignor`, pod mới sẽ không có assignor chung với pod cũ và lỗi ngay `InconsistentGroupProtocolException`.

### 3.3 Static membership trên Kubernetes và bật KIP-848

Để dùng static membership đúng cách, chuyển service sang **StatefulSet** (tên pod cố định `inventory-0`, `inventory-1`...) và truyền tên pod vào biến môi trường `POD_NAME`:

```yaml
# application.yml cho StatefulSet (KHÔNG dùng với Deployment có tên pod ngẫu nhiên)
spring:
  kafka:
    consumer:
      properties:
        group.instance.id: ${POD_NAME}
        session.timeout.ms: 120000     # lớn hơn thời gian restart pod (~50s), nhỏ hơn group.max.session.timeout.ms
```

Khi dùng `concurrency: 3` trong Spring Kafka, framework tự động nối hậu tố cho từng consumer thread (`inventory-0-1`, `inventory-0-2`, `inventory-0-3`) nên không bị trùng ID trong cùng một pod.

Nếu cluster và client của bạn đã lên **Kafka 4.0+**, chuyển sang KIP-848 gọn hơn nhiều (nhớ **xoá bỏ** `session.timeout.ms`, `heartbeat.interval.ms`, `partition.assignment.strategy` khỏi client vì client sẽ báo lỗi nếu đặt chung với `group.protocol=consumer`):

```yaml
spring:
  kafka:
    consumer:
      properties:
        group.protocol: consumer
        group.remote.assignor: uniform
```

Kiểm tra lại trạng thái group bằng lệnh CLI: `kafka-consumer-groups.sh --describe --group inventory --state`.

### 3.4 Dọn local state khi mất partition bằng `RebalanceListener`

Nếu consumer gom batch ghi DB theo thời gian hoặc giữ cache cục bộ theo partition (ví dụ `pricing-service`), bạn bắt buộc phải flush dữ liệu **trước khi** Spring commit offset cho các partition sắp bị thu hồi:

```java
@Component
class PricingRebalanceListener implements ConsumerAwareRebalanceListener {
    private final PriceBuffer buffer;

    PricingRebalanceListener(PriceBuffer buffer) {
        this.buffer = buffer;
    }

    @Override
    public void onPartitionsRevokedBeforeCommit(Consumer<?, ?> consumer,
                                                Collection<TopicPartition> partitions) {
        buffer.flush(partitions);  // ghi xong xuống DB trước khi offset được commit
    }

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer,
                                     Collection<TopicPartition> partitions) {
        buffer.warmUp(partitions); // nạp lại state cho các partition vừa nhận
    }
}
```

Đăng ký listener trên container factory qua `factory.getContainerProperties().setConsumerRebalanceListener(listener)`. Dùng `onPartitionsRevokedBeforeCommit` (không dùng sau commit) đảm bảo nếu pod chết giữa chừng thì offset chưa commit nên dữ liệu không bị mất. Với cooperative rebalance, `partitions` chỉ chứa đúng những partition bị thu hồi, không làm trống cache của các partition còn giữ lại.

### 3.5 Testcontainers: tái hiện và khoá chặn rebalance loop trong CI

Rebalance loop thường chỉ lộ dưới tải production, nhưng bạn có thể viết một integration test nhỏ ép ngưỡng thời gian xuống vài giây để tái hiện bug và kiểm chứng cấu hình mới:

```java
@SpringBootTest(properties = {
    "spring.kafka.consumer.auto-offset-reset=earliest",
    "spring.kafka.consumer.max-poll-records=10", // thử 50 sẽ nổ rebalance loop
    "spring.kafka.consumer.properties.max.poll.interval.ms=5000"
})
@Testcontainers
class SlowConsumerRebalanceIT {
    @Container @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.0");

    @Autowired KafkaTemplate<String, String> template;
    @Autowired SlowListener listener;

    @Test
    void processesAllRecordsWithoutRebalanceLoop() {
        for (int i = 0; i < 100; i++) template.send("rebalance-test", "k" + i, "v" + i);

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(listener.distinct).hasSize(100));
        // Số lần gọi không vượt xa 100 → không bị đá khỏi group và chạy lại lô cũ
        assertThat(listener.calls.get()).isLessThan(130);
    }

    @TestConfiguration
    static class Config {
        @Bean SlowListener slowListener() { return new SlowListener(); }
    }

    static class SlowListener {
        final Set<String> distinct = ConcurrentHashMap.newKeySet();
        final AtomicInteger calls = new AtomicInteger();

        @KafkaListener(topics = "rebalance-test", groupId = "rebalance-test")
        void on(String value) throws InterruptedException {
            calls.incrementAndGet();
            Thread.sleep(200); // 10×200ms = 2s < 5s (ổn); batch=50 -> 10s > 5s (vỡ)
            distinct.add(value);
        }
    }
}
```

Thử đổi `max-poll-records=50` và chạy test: mỗi lô tốn 10 giây vượt trần 5 giây, `calls` sẽ nhảy vọt do consumer liên tục bị đá khỏi group và chạy lại cùng một batch. Giữ test này trong CI giúp không ai vô tình sửa cấu hình làm vỡ tỷ lệ an toàn.

## 4. Bẫy thường gặp và sự cố

### 4.1 Rebalance liên tục vì xử lý chậm

- **Triệu chứng:** Lag tăng không ngừng, `rebalance_rate_per_hour` lên hàng chục, log đầy `consumer poll timeout has expired` và `CommitFailedException`, DB bị dội lại cùng một lô record.
- **Nguyên nhân:** `max.poll.records × thời gian xử lý thực tế` vượt `max.poll.interval.ms` khi DB hoặc downstream chậm; mỗi lần chạy lại lô cũ càng làm downstream chậm hơn.
- **Cách phát hiện:** Tìm chuỗi `consumer poll timeout has expired` trong log và đối chiếu biểu đồ `rebalance_rate_per_hour` với độ trễ DB.
- **Cách sửa:** Giảm gấp `max.poll.records` (ví dụ 500 → 50–100), đặt timeout cứng cho DB/HTTP, và đảm bảo consumer xử lý idempotent (xem [Idempotency](system-design-idempotency)).

### 4.2 Deploy cuốn chiếu làm cả group đứng hình thành hình răng cưa

- **Triệu chứng:** Mỗi lần deploy 10 pod, lag dựng cột trong 5–10 phút, throughput tụt về 0 theo nhịp hình răng cưa.
- **Nguyên nhân:** Dùng eager rebalance (`RangeAssignor` mặc định); mỗi pod tắt và bật gây 2 lần stop-the-world.
- **Cách phát hiện:** Xem log `Selected protocol` / assignor đang dùng lúc startup hoặc `kafka-consumer-groups.sh --describe --state`.
- **Cách sửa:** Chuyển sang `CooperativeStickyAssignor` (hoặc KIP-848 trên Kafka 4.0); nếu consumer có state nặng và chạy StatefulSet thì bật thêm static membership.

### 4.3 `session.timeout.ms` copy từ cấu hình cũ quá thấp gặp GC pause

- **Triệu chứng:** Rebalance lác đác ngẫu nhiên ngoài giờ deploy, đi kèm cảnh báo GC pause hoặc CPU throttling của container Kubernetes.
- **Nguyên nhân:** Copy cấu hình cũ thời Kafka 2.x (`session.timeout.ms=10000`); khi pod bị CPU limit bóp hoặc GC dừng 12 giây, thread heartbeat không kịp gửi tin nên bị coi là chết.
- **Cách phát hiện:** Log broker báo loại member do hết session timeout (không phải `poll timeout`), trùng thời điểm GC pause / `container_cpu_cfs_throttled_seconds_total` tăng.
- **Cách sửa:** Trả `session.timeout.ms` về mặc định 45 giây và rà lại CPU limit cho consumer pod.

### 4.4 Bật static membership nhưng `group.instance.id` không ổn định hoặc bị trùng

- **Triệu chứng:** Sau mỗi lần deploy, một nửa partition đứng im suốt 2 phút mới chạy lại (nếu ID đổi theo mỗi lần tạo pod); hoặc pod liên tục văng `FencedInstanceIdException` (nếu ID trùng).
- **Nguyên nhân:** Gán `group.instance.id` bằng tên pod của Kubernetes Deployment (`inventory-7f9c-abcde` đổi sau mỗi lần deploy) hoặc hardcode một chuỗi cố định cho mọi replica.
- **Cách phát hiện:** Log xuất hiện `FencedInstanceIdException`, hoặc lag đứng im đúng bằng `session.timeout.ms` sau mỗi lần rollout.
- **Cách sửa:** Chỉ dùng static membership với StatefulSet (danh tính ổn định, duy nhất); nếu dùng Deployment thì bỏ `group.instance.id` và dùng `CooperativeStickyAssignor`.

### 4.5 Subscription bằng regex gây rebalance bất ngờ

- **Triệu chứng:** Consumer group của `audit-service` tự dưng rebalance giữa ngày không ai deploy, trùng lúc một đội khác tạo topic mới.
- **Nguyên nhân:** Dùng `@KafkaListener(topicPattern = "shopnow\\..*-events")`; khi consumer refresh metadata (mặc định `metadata.max.age.ms = 5 phút`), phát hiện topic mới khớp mẫu nên kích hoạt rebalance. Tăng partition topic đang đọc cũng tương tự.
- **Cách phát hiện:** So sánh thời điểm rebalance với audit log tạo topic / tăng partition trên cluster.
- **Cách sửa:** Liệt kê tường minh danh sách topic cho các service quan trọng; thông báo trước khi tăng partition.

:::pitfall Đừng tăng `max.poll.interval.ms` lên hàng giờ để "dập" rebalance
Đặt `max.poll.interval.ms` lên 2 tiếng có thể làm log hết báo lỗi tạm thời, nhưng nếu một consumer bị deadlock thật, nó sẽ ôm chết partition suốt 2 tiếng mà không ai phát hiện, và mọi lần rebalance khác cũng bị kẹt chờ nó tới 2 tiếng. Giải pháp đúng luôn là giảm `max.poll.records`, đặt timeout downstream, hoặc tách việc nặng ra async/pause partition.
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Cơ chế | Gián đoạn khi deploy/scale | Tốc độ phát hiện pod chết | Độ phức tạp | Phù hợp khi |
|---|---|---|---|---|
| **Eager (`Range`)** | Dừng toàn bộ group | Nhanh (45s) | Thấp nhất | Group rất nhỏ (2–3 pod), ít deploy, xử lý nhanh |
| **Cooperative sticky** | Chỉ partition chuyển chủ | Nhanh (45s) | Thấp (1 lượt deploy từ 3.0+) | **Mặc định nên dùng** cho hầu hết service trên Kafka 3.x |
| **Static membership** | Gần như bằng 0 khi restart nhanh | Chậm (chờ hết `session.timeout.ms`) | Cần StatefulSet + ID ổn định | Consumer giữ local cache/state nặng, deploy thường xuyên |
| **KIP-848 (Kafka 4.0+)** | Chỉ partition chuyển chủ, không rào chắn | Theo cấu hình broker | Cần cả broker và client 4.0+ | Hệ thống đã nâng cấp lên Kafka 4 |

**Đánh đổi giữa 3 tham số chính:**

| Tham số | Tăng lên | Giảm xuống |
|---|---|---|
| `max.poll.records` | Throughput batch cao hơn, nhưng thời gian xử lý lô dài → dễ vượt poll interval | An toàn trước rebalance loop hơn, nhiều lượt `poll()` hơn |
| `max.poll.interval.ms` | Chịu được lô chậm tốt hơn, nhưng phát hiện consumer treo chậm | Phát hiện treo nhanh, nhưng dễ bị đá khi downstream chậm nhẹ |
| `session.timeout.ms` | Chịu được GC pause / chập chờn mạng, nhưng phát hiện pod chết chậm | Phát hiện pod chết nhanh, dễ dính rebalance giả |

**Khi nào KHÔNG cần tối ưu cầu kỳ:**
- Consumer group chỉ có 2–3 pod, xử lý mỗi record < 10 ms và hiếm khi deploy trong giờ cao điểm: chỉ cần chuyển sang `CooperativeStickyAssignor` là quá đủ, đừng chuyển sang StatefulSet làm tăng gánh nặng vận hành Kubernetes.
- Dịch vụ đòi hỏi độ trễ thấp và failover pod chết dưới 1 phút: **không nên** bật static membership với `session.timeout.ms` dài 3–5 phút.

```text
Kafka 4.0+ (broker & client)?     -> bật KIP-848
Kafka 3.x?                        -> CooperativeStickyAssignor
Deploy nhiều + local state nặng?  -> thêm Static (StatefulSet)
Rebalance loop khi DB/API chậm?   -> giảm max.poll.records + timeout
Chờ downstream hồi phục lâu?      -> consumer.pause() thay sleep
```

## 6. Vận hành production

### 6.1 Metric cần cảnh báo và phân biệt log

Theo dõi các metric Micrometer (tiền tố `kafka_consumer_coordinator_`):

| Metric | Ý nghĩa | Ngưỡng cảnh báo gợi ý |
|---|---|---|
| `rebalance_rate_per_hour` | Số lần rebalance mỗi giờ | > 3–5 lần/giờ ngoài khung giờ deploy |
| `rebalance_latency_avg` | Thời gian trung bình một lần rebalance | > 30 giây |
| `last_rebalance_seconds_ago` | Thời gian từ lần rebalance gần nhất | Liên tục nhỏ → đang rebalance loop |
| `failed_rebalance_rate_per_hour` | Số lần rebalance thất bại | > 0 |

Khi debug từ log: thấy `consumer poll timeout has expired` → kiểm tra tốc độ xử lý & DB/HTTP timeout (nhịp `poll`). Thấy coordinator báo loại member vì hết session timeout → kiểm tra GC pause, CPU throttling và mạng (nhịp `heartbeat`).

### 6.2 Tắt pod sạch trên Kubernetes (Graceful Shutdown)

Khi nhận `SIGTERM`, Spring Kafka dừng poll mới, xử lý nốt lô đang chạy, commit offset rồi gửi `LeaveGroup` (với consumer dynamic). Bắt buộc đồng bộ 3 mốc thời gian:

```yaml
spring:
  lifecycle:
    timeout-per-shutdown-phase: 60s
  kafka:
    listener:
      shutdown-timeout: 30s
```

Đồng thời đặt `terminationGracePeriodSeconds: 90` (lớn hơn `timeout-per-shutdown-phase`) ở pod spec. Nếu pod bị `SIGKILL` trước khi kịp commit và gửi `LeaveGroup`, cả group phải chờ hết `session.timeout.ms` rồi chạy lại toàn bộ lô dở dang.

## 7. Checklist khi Review PR và Cấu hình

- **`max.poll.records` có được tính theo p99 xấu nhất không?** Đừng để mặc định `500` cho consumer có gọi DB, payment gateway hay HTTP bên ngoài.
- **Mọi lời gọi I/O trong `@KafkaListener` đã có timeout cứng chưa?** Thiếu timeout = không thể kiểm soát `max.poll.interval.ms`.
- **Đã bật `CooperativeStickyAssignor` (hoặc KIP-848) chưa?** Nếu nâng cấp từ cấu hình cứng `RangeAssignor`, kiểm tra xem có tách đúng 2 lượt deploy không.
- **Nếu có `group.instance.id`, workload có phải StatefulSet không?** Cấm dùng tên pod của Deployment làm static ID.
- **Consumer có xử lý idempotent không?** Vì rebalance giữa chừng luôn có thể giao lại các record chưa kịp commit offset cho pod khác.

## 8. Góc phỏng vấn

:::interview "Consumer group rebalance là gì? Phân biệt `session.timeout.ms`, `heartbeat.interval.ms` và `max.poll.interval.ms`?"
**Rebalance** là quá trình chia lại partition giữa các consumer trong group khi thành viên vào/ra, mất heartbeat, xử lý quá lâu hoặc đổi số partition/topic.

Phân biệt theo mô hình **hai nhịp tim**:
- **Heartbeat thread nền** gửi tín hiệu mỗi `heartbeat.interval.ms` (mặc định 3s) để chứng minh *tiến trình còn sống*; quá `session.timeout.ms` (mặc định 45s từ Kafka 3.0) không có heartbeat thì bị coi là chết.
- **Vòng lặp `poll()`** chứng minh *vòng xử lý vẫn tiến*; quá `max.poll.interval.ms` (mặc định 5 phút) không gọi lại `poll()`, thread nền chủ động gửi `LeaveGroup`, và lệnh commit sau đó sẽ văng `CommitFailedException`.

**Follow-up hay gặp:**
- *"Vì sao consumer xử lý chậm bị đá khỏi group mà tăng `session.timeout.ms` lại không tác dụng?"* → Vì thread heartbeat chạy riêng vẫn gửi đều nên không vi phạm `session.timeout.ms`; nguyên nhân là vi phạm `max.poll.interval.ms`. Cần giảm `max.poll.records`, đặt timeout downstream, rồi mới điều chỉnh `max.poll.interval.ms`.
- *"Nếu downstream đang chết 2 phút, làm sao tạm chờ mà không bị đá khỏi group?"* → Dùng `consumer.pause(partitions)` (hoặc `MessageListenerContainer.pause()` trong Spring Kafka) thay vì `Thread.sleep()`; container vẫn gọi `poll()` rỗng đều đặn để giữ nhịp `max.poll.interval.ms`, khi downstream hồi phục thì `resume()`.
- *"Làm sao tránh xử lý trùng khi rebalance xảy ra giữa chừng?"* → Rebalance luôn có thể giao lại các record chưa commit offset (at-least-once), nên phải kết hợp commit sạch trong `onPartitionsRevokedBeforeCommit` và thiết kế consumer **idempotent** (deduplication key / unique constraint ở DB).

**Bị trừ điểm:** nhầm `session.timeout.ms` với `max.poll.interval.ms`, hoặc đề xuất tăng `max.poll.interval.ms` lên vài tiếng.
:::

:::interview "Cooperative rebalance, static membership và KIP-848 giảm gián đoạn khi deploy thế nào?"
- **Eager** bắt mọi thành viên nhả toàn bộ partition rồi chia lại (stop-the-world). **Cooperative (`CooperativeStickyAssignor`)** chạy 2 lượt nhẹ: thành viên giữ nguyên và tiếp tục xử lý các partition không đổi, chỉ nhả đúng partition phải chuyển chủ.
- **Static membership** gán `group.instance.id` cố định (phù hợp StatefulSet): khi tắt không gửi `LeaveGroup`, restart trong `session.timeout.ms` nhận lại đúng partition cũ mà không rebalance; đánh đổi là pod chết thật phải chờ hết `session.timeout.ms`.
- **KIP-848 (Kafka 4.0+)** bỏ `JoinGroup`/`SyncGroup`, đưa việc chia partition lên broker (`group.protocol=consumer`), luôn incremental và bỏ rào chắn chờ thành viên chậm nhất.

**Follow-up hay gặp:**
- *"Chuyển group đang chạy `RangeAssignor` sang cooperative cần mấy lượt deploy?"* → Nếu dùng mặc định Kafka 3.0+ (`[RangeAssignor, CooperativeStickyAssignor]`) thì chỉ cần **1 lượt**; nếu trước đó cấu hình cứng chỉ có `RangeAssignor` thì phải **2 lượt** (thêm cooperative trước rồi mới xoá Range), nếu không sẽ văng `InconsistentGroupProtocolException`.

**Bị trừ điểm:** nói bật static membership bằng tên pod của Deployment, hoặc quên đánh đổi khi pod chết thật.
:::

## Key takeaways

- Consumer có hai nhịp tim: heartbeat (`session.timeout.ms`) và poll (`max.poll.interval.ms`); rebalance loop gần như luôn do nhịp poll.
- Tính `max.poll.records × thời gian xấu nhất 1 record` nhỏ hơn hẳn `max.poll.interval.ms`, và luôn đặt timeout cứng cho DB/HTTP.
- Dùng `CooperativeStickyAssignor` (hoặc KIP-848 trên Kafka 4.0+) để deploy và scale không làm dừng toàn bộ group.
- Chỉ bật static membership với danh tính ổn định (StatefulSet); cân nhắc đánh đổi thời gian chờ khi pod chết thật.
- Flush local state trong `onPartitionsRevokedBeforeCommit`, cấu hình graceful shutdown đồng bộ với K8s và giữ consumer idempotent.
