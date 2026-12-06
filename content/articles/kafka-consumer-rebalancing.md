---
id: art-kafka-consumer-rebalancing
slug: kafka-consumer-rebalancing
title: "Consumer group và rebalance: max.poll.interval, cooperative, static membership"
summary: "Consumer group bên trong: heartbeat, session.timeout.ms và max.poll.interval.ms, eager và cooperative rebalance, static membership, giao thức KIP-848 của Kafka 4.0 và cách tránh rebalance liên tục."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [kafka, consumer-group, rebalance, cooperative-sticky, static-membership, kip-848, max-poll-interval]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-03, q-kafka-19, q-kafka-20]
relatedArticles: [kafka-fundamentals, kafka-offset-commit, kafka-partitioning-ordering, kafka-error-handling, kafka-operations-tuning, kafka-production-incidents, kafka-consumer-poll-loop]
---

Rebalance là lúc consumer group dừng lại để chia lại partition. Một lần rebalance vài giây không ai để ý. Nhưng nếu nó lặp lại mỗi vài phút, consumer gần như không xử lý được gì, lag tăng không ngừng, và mỗi lần chia lại còn kéo theo một đợt xử lý trùng. "Rebalance liên tục" là một trong những sự cố Kafka hay gặp nhất ở production, và gần như luôn bắt nguồn từ việc hiểu sai hai tham số thời gian. Bài này giải thích group hoạt động thế nào bên trong, các kiểu rebalance, và cách làm cho việc deploy, scale, xử lý chậm không còn làm group đứng hình.

## 1. Tổng quan: rebalance là gì và tại sao cần quan tâm

Mục này trả lời: rebalance xảy ra khi nào, tốn gì, và có những công cụ nào để giảm nó.

### 1.1 Vấn đề cần giải quyết

`inventory-service` của **ShopNow** chạy 6 pod đọc `order-events` (12 partition). Trong một đợt flash sale:

- Mỗi lô 500 record cần trừ kho trong PostgreSQL; database chậm lại, một lô mất hơn 5 phút. Consumer bị loại khỏi group, rebalance, lô bị xử lý lại, lại chậm, lại bị loại. Lag tăng từ vài trăm lên 2 triệu trong 40 phút.
- Mỗi lần deploy cuốn chiếu 6 pod, cả group dừng xử lý khoảng 12 lần, mỗi lần 10–30 giây.
- Autoscaler thêm pod khi CPU cao, mỗi pod mới lại gây một lần dừng toàn group.

### 1.2 Rebalance là gì

Một consumer group cần trả lời liên tục câu hỏi: partition nào đang do thành viên nào đọc? **Rebalance** là quá trình group tính lại câu trả lời khi tập thành viên hoặc tập partition thay đổi. Trong rebalance, những partition bị chuyển chủ phải được thành viên cũ **nhả ra** (commit offset, dừng xử lý) trước khi thành viên mới **nhận** và đọc tiếp từ committed offset.

Hình dung một nhóm nhân viên chia nhau 12 quầy thu ngân. Khi có người mới vào ca hoặc có người về, quản lý chia lại quầy. Cách cũ (eager): yêu cầu mọi người rời quầy, chia lại từ đầu, rồi mọi người về quầy mới; trong lúc đó không quầy nào mở. Cách mới (cooperative): chỉ những quầy cần đổi người mới đóng tạm, các quầy khác vẫn phục vụ.

### 1.3 Rebalance xảy ra khi nào

1. Thành viên mới tham gia (pod mới, scale lên, pod khởi động lại).
2. Thành viên rời chủ động (tắt ứng dụng sạch sẽ).
3. Thành viên bị coi là chết: không gửi heartbeat trong `session.timeout.ms`.
4. Thành viên không gọi `poll()` trong `max.poll.interval.ms`: tự rời group.
5. Số partition của topic đang đọc thay đổi, hoặc subscription theo regex khớp thêm topic mới.

### 1.4 Khi nào cần đầu tư vào việc giảm rebalance

Group nhỏ, xử lý nhanh, deploy ít: cấu hình mặc định đủ dùng. Cần đầu tư khi: group có nhiều thành viên (chục trở lên), mỗi record xử lý lâu hoặc không đều, deploy thường xuyên trên Kubernetes, consumer giữ trạng thái cục bộ (cache, bộ đếm) phải dựng lại khi đổi partition, hoặc yêu cầu độ trễ đầu cuối thấp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Offset và commit](kafka-offset-commit).

- **Mục 2**: thuật ngữ.
- **Mục 3**: group coordinator và giao thức cổ điển; heartbeat, `session.timeout.ms`, `max.poll.interval.ms`; chiến lược gán; eager và cooperative; static membership; giao thức mới KIP-848.
- **Mục 4**: tính tham số poll, chuyển sang cooperative, static membership trên Kubernetes, bật KIP-848, rebalance listener, quan sát rebalance, tắt pod sạch.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Group coordinator** | Broker quản lý thành viên và offset của một group | Leader của partition `__consumer_offsets` tương ứng |
| **Generation** | Số thế hệ của group, tăng sau mỗi rebalance | — |
| **Heartbeat** | Tín hiệu "còn sống" gửi từ thread nền | `heartbeat.interval.ms` = 3.000 |
| **`session.timeout.ms`** | Không có heartbeat quá mức này thì bị coi là chết | 45.000 (từ 3.0) |
| **`max.poll.interval.ms`** | Khoảng tối đa giữa hai lần `poll()` | 300.000 |
| **`max.poll.records`** | Số record tối đa một lần `poll()` trả về | 500 |
| **Assignor** | Thuật toán chia partition | `[RangeAssignor, CooperativeStickyAssignor]` |
| **Eager rebalance** | Mọi thành viên nhả hết partition rồi nhận lại | Range, RoundRobin, Sticky |
| **Cooperative rebalance** | Chỉ nhả partition cần chuyển | CooperativeSticky |
| **Static membership** | Thành viên có id cố định, khởi động lại không gây rebalance | `group.instance.id` |
| **KIP-848** | Giao thức consumer group mới, broker tính phân công | `group.protocol=consumer` (Kafka 4.0) |

**Mô hình tư duy:** consumer có **hai nhịp tim**. Nhịp thứ nhất là heartbeat từ thread nền, chứng minh **tiến trình** còn sống (`session.timeout.ms`). Nhịp thứ hai là việc gọi `poll()`, chứng minh **vòng xử lý** còn tiến (`max.poll.interval.ms`). Tiến trình sống nhưng xử lý kẹt (đang chờ database 6 phút) vẫn bị loại vì nhịp thứ hai. Phần lớn sự cố rebalance là nhịp thứ hai bị vi phạm, không phải nhịp thứ nhất.

## 3. Cơ chế hoạt động

Mục này đi theo vòng đời của một group: tham gia, giữ nhịp, bị loại, chia lại; rồi so sánh các cách chia lại.

### 3.1 Giao thức cổ điển: JoinGroup và SyncGroup

Với giao thức cổ điển (mặc định tới Kafka 3.x, vẫn có ở 4.x), một lần rebalance gồm:

1. **Tìm coordinator**: consumer gửi `FindCoordinator` với `group.id`, nhận địa chỉ broker coordinator.
2. **JoinGroup**: mọi thành viên gửi `JoinGroup` kèm danh sách topic đăng ký và các assignor hỗ trợ. Coordinator chờ tất cả thành viên hiện có tham gia lại (tối đa tới `max.poll.interval.ms` của họ, vì thành viên chỉ biết có rebalance khi gọi `poll`).
3. **Chọn leader và assignor**: coordinator chọn một thành viên làm leader của group và một assignor mà mọi thành viên đều hỗ trợ (theo thứ tự ưu tiên trong `partition.assignment.strategy`). Generation tăng lên.
4. **Tính phân công**: leader (một consumer, không phải broker) chạy assignor, tính partition cho từng thành viên.
5. **SyncGroup**: leader gửi kết quả; các thành viên khác gửi `SyncGroup` rỗng và nhận phần của mình.
6. **Bắt đầu đọc**: mỗi thành viên lấy committed offset cho partition mới và tiếp tục.

Bước 2 là "rào chắn": cả group phải chờ thành viên chậm nhất gọi `poll()`. Một thành viên đang xử lý lô 4 phút làm cả group chờ 4 phút.

### 3.2 Heartbeat, `session.timeout.ms` và `max.poll.interval.ms`

Từ Kafka 0.10.1, heartbeat chạy trên **thread nền** riêng của consumer:

1. Thread nền gửi `Heartbeat` mỗi `heartbeat.interval.ms` (3 giây). Phản hồi có thể báo "group đang rebalance", khi đó consumer sẽ tham gia lại ở lần `poll()` tới.
2. Coordinator không nhận heartbeat trong `session.timeout.ms` (45 giây): loại thành viên, bắt đầu rebalance. Trường hợp: tiến trình bị kill, máy mất mạng, GC dừng quá lâu.
3. Thread nền theo dõi thời điểm `poll()` gần nhất. Nếu vượt `max.poll.interval.ms` (5 phút), nó **chủ động gửi `LeaveGroup`**: consumer tự rời group, kích hoạt rebalance.
4. Khi vòng xử lý cuối cùng xong và gọi commit, commit thất bại với `CommitFailedException` (generation đã cũ, partition đã thuộc về người khác). Lần `poll()` sau, consumer tham gia lại như thành viên mới.

Sơ đồ dưới là đúng sự cố đầu tiên ở mục 1.1:

```flow
title: Xử lý một lô quá max.poll.interval.ms: bị loại, rebalance, xử lý lại
actors: Consumer A, Heartbeat thread A, Group coordinator, Consumer B
Consumer A -> Group coordinator: poll() nhận 500 record của partition 4 | Database chậm, mỗi record mất 0,7 giây: cả lô 350 giây.
Heartbeat thread A -> Group coordinator: heartbeat mỗi 3 giây | Tiến trình vẫn sống nên session.timeout.ms không hết.
Heartbeat thread A -> Heartbeat thread A: đã 300 giây chưa thấy poll() | max.poll.interval.ms bị vượt.
Heartbeat thread A -> Group coordinator: LeaveGroup | Consumer tự rời group để partition không bị kẹt.
Group coordinator -> Consumer B: rebalance, generation 42 | Toàn group dừng để chia lại (eager).
Group coordinator --> Consumer B: được gán thêm partition 4
Consumer B -> Consumer B: đọc partition 4 từ committed offset cũ | 500 record lại được xử lý từ đầu.
Consumer A -x Group coordinator: commit sau khi xong lô: CommitFailedException | Generation đã đổi, commit bị từ chối.
Consumer A -> Group coordinator: poll() lần sau: tham gia lại, lại rebalance | Vòng lặp: B cũng xử lý chậm, lại bị loại.
note Group coordinator: sửa: giảm max.poll.records hoặc tăng max.poll.interval.ms theo thời gian xử lý thật
```

Hệ quả thực tế: tham số cần điều chỉnh đầu tiên khi xử lý chậm là **`max.poll.records`** (bớt việc mỗi vòng), sau đó mới là `max.poll.interval.ms`. Tăng `session.timeout.ms` không giúp gì cho trường hợp này, chỉ làm phát hiện tiến trình chết thật chậm hơn.

### 3.3 Chiến lược gán partition

| Assignor | Cách chia | Kiểu | Ghi chú |
|---|---|---|---|
| `RangeAssignor` | Theo từng topic, chia đoạn liên tiếp | Eager | Partition cùng số của các topic về cùng consumer (hữu ích cho join); lệch khi nhiều topic |
| `RoundRobinAssignor` | Xoay vòng mọi partition | Eager | Đều hơn, không giữ partition cũ |
| `StickyAssignor` | Đều và cố giữ phân công cũ | Eager | Ít chuyển partition, nhưng vẫn nhả hết |
| `CooperativeStickyAssignor` | Như Sticky | Cooperative | Chỉ nhả partition cần chuyển |

Từ Kafka 3.0, mặc định là danh sách `[RangeAssignor, CooperativeStickyAssignor]`: group **dùng Range** (vì đứng đầu và mọi thành viên đều hỗ trợ), nhưng danh sách này cho phép chuyển sang cooperative chỉ bằng **một** lượt khởi động lại cuốn chiếu (mục 4.2).

### 3.4 Eager và cooperative rebalance

**Eager** (stop-the-world):

1. Khi bắt đầu rebalance, **mọi** thành viên nhả **mọi** partition (gọi `onPartitionsRevoked`, commit).
2. JoinGroup, SyncGroup.
3. Mọi thành viên nhận phân công mới, kể cả những partition không đổi chủ.

Trong suốt bước 1–3, cả group không xử lý gì.

**Cooperative** (incremental, KIP-429):

1. Rebalance thứ nhất: mọi thành viên gửi JoinGroup kèm partition đang giữ, **tiếp tục xử lý** chúng. Leader tính phân công mới; thành viên chỉ nhả những partition **không còn** thuộc về mình.
2. Những thành viên vừa nhả partition kích hoạt **rebalance thứ hai** ngay sau đó.
3. Rebalance thứ hai gán các partition vừa được nhả cho chủ mới.

Hai lượt thay vì một, nhưng chỉ các partition di chuyển bị dừng; phần còn lại xử lý liên tục.

```flow
title: Cooperative rebalance khi thêm consumer C vào group 6 partition
actors: Consumer A, Consumer B, Consumer C, Group coordinator
note Group coordinator: trước: A giữ P0 P1 P2, B giữ P3 P4 P5
Consumer C -> Group coordinator: JoinGroup | Pod mới do autoscaler tạo.
Group coordinator -> Consumer A: rebalance lượt 1 | A gửi JoinGroup kèm P0 P1 P2 và vẫn xử lý chúng.
Group coordinator -> Consumer B: rebalance lượt 1 | B vẫn xử lý P3 P4 P5.
Group coordinator --> Consumer A: phân công đích: P0 P1, hãy nhả P2 | Chỉ partition phải chuyển bị thu hồi.
Group coordinator --> Consumer B: phân công đích: P3 P4, hãy nhả P5
Consumer A -> Consumer A: commit và nhả P2, tiếp tục P0 P1 | P0, P1 không dừng giây nào.
Consumer B -> Consumer B: commit và nhả P5, tiếp tục P3 P4
Group coordinator -> Consumer C: rebalance lượt 2: nhận P2 P5 | Partition vừa nhả được giao cho C.
Consumer C -> Consumer C: đọc P2 P5 từ committed offset | Chỉ P2 và P5 gián đoạn trong vài giây.
```

Hệ quả thực tế: với cooperative, scale lên/xuống và deploy cuốn chiếu chỉ làm gián đoạn phần nhỏ partition. Lưu ý: không trộn thành viên eager và cooperative trong cùng group ngoài quy trình nâng cấp (mục 4.2).

### 3.5 Static membership

Bình thường mỗi lần consumer khởi động có một `member.id` mới; tắt rồi bật lại là hai rebalance (rời và tham gia). **Static membership** (KIP-345, Kafka 2.3) gán cho mỗi consumer một id cố định `group.instance.id`:

1. Consumer static **không gửi LeaveGroup** khi tắt.
2. Coordinator giữ phân công của nó, chờ tới `session.timeout.ms`.
3. Consumer khởi động lại với **cùng** `group.instance.id` trong thời gian đó: coordinator trả lại đúng partition cũ, **không rebalance**.
4. Quá `session.timeout.ms` mà không quay lại: coi là chết, rebalance như thường.
5. Hai consumer cùng `group.instance.id` chạy cùng lúc: cái cũ bị fence với `FencedInstanceIdException`.

Hệ quả thực tế: deploy cuốn chiếu với static membership gần như không rebalance, nếu mỗi pod khởi động lại nhanh hơn `session.timeout.ms`. Cái giá: khi một pod chết thật, partition của nó đứng yên tới hết `session.timeout.ms` (thường đặt 1–5 phút cho static). Id phải ổn định qua lần khởi động lại, nên hợp với StatefulSet (tên pod cố định) hơn Deployment (tên pod ngẫu nhiên).

### 3.6 Giao thức consumer mới: KIP-848

Kafka 4.0 đưa giao thức consumer group thế hệ mới (KIP-848) lên mức sẵn sàng production, bật bằng `group.protocol=consumer` ở client:

1. Không còn JoinGroup/SyncGroup; consumer chỉ gửi `ConsumerGroupHeartbeat` định kỳ, kèm partition đang giữ.
2. **Broker** (coordinator) tính phân công bằng assignor phía server (`uniform` hoặc `range`), không cần một consumer làm leader.
3. Phân công thay đổi theo từng thành viên, không có rào chắn toàn group: một thành viên chậm không bắt cả group chờ.
4. Luôn là incremental: thành viên chỉ nhả partition cần chuyển.
5. Các tham số `session.timeout.ms`, `heartbeat.interval.ms`, `partition.assignment.strategy` phía client không còn dùng; thay bằng cấu hình broker `group.consumer.session.timeout.ms`, `group.consumer.heartbeat.interval.ms` và client `group.remote.assignor`. `max.poll.interval.ms` vẫn là của client.

Hệ quả thực tế: với cluster và client Kafka 4.0 trở lên, KIP-848 giải quyết phần lớn vấn đề "dừng cả group" mà không cần tinh chỉnh assignor. Kiểm tra phiên bản client mà Spring Boot của bạn kéo vào và trạng thái hỗ trợ trước khi bật.

## 4. Sử dụng trong thực tế

### 4.1 Tính tham số poll cho `inventory-service`

Đo thực tế trong flash sale: trừ kho một record mất trung bình 40 ms, p99 400 ms, lúc database quá tải có thể 1 giây. Tính:

```text
thời gian xấu nhất một lô = max.poll.records × thời gian xấu nhất một record
500 × 1 giây = 500 giây  > 300 giây (max.poll.interval.ms)   → bị loại
100 × 1 giây = 100 giây  < 300 giây                           → an toàn, dư gấp 3
```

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

Điểm quyết định:

- Giảm `max-poll-records` thay vì tăng `max.poll.interval.ms` lên 30 phút: tăng quá cao làm consumer kẹt thật (deadlock, chờ lock database vô hạn) không bị phát hiện trong 30 phút.
- Giữ `heartbeat.interval.ms` ≤ 1/3 `session.timeout.ms` (khuyến nghị của Kafka) để vài heartbeat lỡ không bị coi là chết.
- Đồng thời đặt timeout cho chính lời gọi database (statement timeout 5 giây): giới hạn thời gian xấu nhất của một record thay vì chỉ đoán.

Kiểm chứng: metric `kafka_consumer_fetch_manager_records_lag_max`, `kafka_consumer_coordinator_rebalance_rate_per_hour`; log không còn dòng `consumer poll timeout has expired`.

### 4.2 Chuyển group sang cooperative bằng một lượt deploy

Vì mặc định là `[RangeAssignor, CooperativeStickyAssignor]`, mọi thành viên đã "hỗ trợ" cooperative. Quy trình:

1. Deploy cuốn chiếu với `partition.assignment.strategy` chỉ còn `CooperativeStickyAssignor` (như mục 4.1).
2. Trong quá trình deploy, group có cả thành viên cũ (Range ưu tiên, hỗ trợ cooperative) và thành viên mới (chỉ cooperative). Coordinator chọn assignor mà mọi thành viên cùng hỗ trợ: cooperative. Group chuyển sang cooperative ngay khi thành viên mới đầu tiên tham gia.
3. Sau khi xong, mọi rebalance đều incremental.

Nếu group đang dùng cấu hình cũ chỉ có `RangeAssignor` (ứng dụng đặt tường minh từ trước), cần **hai** lượt: lượt 1 đặt `[CooperativeStickyAssignor, RangeAssignor]`, lượt 2 bỏ `RangeAssignor`. Bỏ qua lượt 1 thì giữa chừng có thành viên không chung assignor nào, tham gia group thất bại với `InconsistentGroupProtocolException`.

### 4.3 Static membership trên Kubernetes

Chuyển `inventory-service` sang StatefulSet để tên pod cố định (`inventory-0`, `inventory-1`…), rồi dùng tên pod làm `group.instance.id`:

```yaml
# Kubernetes: biến môi trường lấy tên pod
env:
  - name: POD_NAME
    valueFrom:
      fieldRef:
        fieldPath: metadata.name
```

```yaml
# application.yml
spring:
  kafka:
    consumer:
      properties:
        group.instance.id: ${POD_NAME}
        session.timeout.ms: 120000
```

Với Spring Kafka và `concurrency: 3`, container tự thêm hậu tố cho từng consumer con (`inventory-0-1`, `inventory-0-2`, `inventory-0-3`), nên các id không trùng nhau.

Điểm quyết định:

- `session.timeout.ms: 120000`: lớn hơn thời gian một pod khởi động lại (đo được ~50 giây gồm kéo image, khởi động Spring); phải nằm trong `group.max.session.timeout.ms` của broker (mặc định 30 phút).
- Không dùng tên pod của Deployment (`inventory-7f9c-abcde`): mỗi lần deploy là id mới, coordinator giữ id cũ tới hết session timeout rồi mới rebalance, tệ hơn không dùng static.
- Cái giá: pod chết thật thì partition của nó ngừng 2 phút; với `inventory` chấp nhận được, với luồng cần độ trễ thấp thì cân nhắc lại.

### 4.4 Bật giao thức KIP-848 trên Kafka 4

Khi broker và client đều ở Kafka 4.0+:

```yaml
spring:
  kafka:
    consumer:
      properties:
        group.protocol: consumer
        group.remote.assignor: uniform
```

Bỏ các thuộc tính không còn hiệu lực (`session.timeout.ms`, `heartbeat.interval.ms`, `partition.assignment.strategy`) khỏi cấu hình client; client báo lỗi nếu bạn đặt chúng cùng `group.protocol=consumer`. Thời gian session chỉnh ở broker:

```properties
group.consumer.session.timeout.ms=45000
group.consumer.heartbeat.interval.ms=5000
```

Chuyển một group đang chạy giao thức cổ điển sang giao thức mới được thực hiện bằng deploy cuốn chiếu (Kafka hỗ trợ group hỗn hợp trong quá trình chuyển, với điều kiện group không rỗng); thử trên staging với đúng phiên bản trước. Kiểm chứng: `kafka-consumer-groups.sh --describe --group inventory --state` hiển thị loại group.

### 4.5 Rebalance listener: dọn trạng thái khi mất partition

`pricing-service` giữ bộ đệm cục bộ của giá theo sản phẩm cho các partition mình đọc, và gom ghi vào database 1 lần mỗi giây. Khi mất partition, phải ghi phần đang gom trước khi người khác nhận:

```java
import java.util.Collection;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.listener.ConsumerAwareRebalanceListener;
import org.springframework.stereotype.Component;

@Component
class PricingRebalanceListener implements ConsumerAwareRebalanceListener {
    private final PriceBuffer buffer;

    PricingRebalanceListener(PriceBuffer buffer) { this.buffer = buffer; }

    @Override
    public void onPartitionsRevokedBeforeCommit(Consumer<?, ?> consumer,
                                                Collection<TopicPartition> partitions) {
        buffer.flush(partitions);          // ghi phần đang gom trước khi offset được commit
    }

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer,
                                     Collection<TopicPartition> partitions) {
        buffer.warmUp(partitions);         // nạp lại trạng thái cho partition mới nhận
    }
}
```

Đăng ký trên container factory: `factory.getContainerProperties().setConsumerRebalanceListener(listener)`. Điểm quyết định: dùng `onPartitionsRevokedBeforeCommit` để ghi dữ liệu **trước** khi container commit offset của các partition bị thu hồi; ghi sau commit mà chết giữa chừng là mất dữ liệu. Với cooperative, phương thức chỉ nhận đúng những partition bị thu hồi, không phải tất cả.

### 4.6 Quan sát rebalance

Metric (Micrometer, tiền tố `kafka_consumer_coordinator_`):

| Metric | Ý nghĩa | Cảnh báo khi |
|---|---|---|
| `rebalance_rate_per_hour` | Số rebalance mỗi giờ | > vài lần/giờ ngoài giờ deploy |
| `rebalance_latency_avg` | Thời gian trung bình một rebalance | > 30 giây |
| `last_rebalance_seconds_ago` | Lần rebalance gần nhất | Luôn nhỏ: đang rebalance liên tục |
| `failed_rebalance_rate_per_hour` | Rebalance thất bại | > 0 |

Dòng log cần tìm ở consumer:

```text
consumer poll timeout has expired. This means the time between subsequent calls to poll()
was longer than the configured max.poll.interval.ms ...
```

Dòng này nghĩa là vi phạm nhịp thứ hai (xử lý chậm). Nếu thay vào đó coordinator log thành viên bị loại vì hết session timeout, nhìn vào GC, CPU throttling của container, hoặc mạng.

### 4.7 Tắt pod sạch sẽ

Khi Kubernetes gửi `SIGTERM`, Spring đóng các listener container: dừng poll, chờ xử lý xong record hiện tại, commit, gửi LeaveGroup (với consumer không static). Cần:

```yaml
spring:
  lifecycle:
    timeout-per-shutdown-phase: 60s
  kafka:
    listener:
      shutdown-timeout: 30s
```

và `terminationGracePeriodSeconds: 90` ở pod. Nếu thời gian ân hạn ngắn hơn thời gian xử lý một lô, Kubernetes `SIGKILL` giữa chừng: không commit, không LeaveGroup, group chờ hết `session.timeout.ms` rồi mới rebalance, và lô bị xử lý lại.

### 4.8 Tái hiện rebalance liên tục trong test

Sự cố 5.1 chỉ lộ ra dưới tải thật, nên ShopNow viết một test tích hợp tái hiện nó ở quy mô nhỏ, rồi dùng chính test đó để chứng minh cấu hình sửa lỗi có hiệu quả. Ý tưởng: thu nhỏ mọi ngưỡng thời gian xuống vài giây và làm listener chậm có chủ đích.

```java
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

@SpringBootTest(properties = {
    "spring.kafka.consumer.auto-offset-reset=earliest",
    "spring.kafka.consumer.max-poll-records=10",                    // thử 50 để thấy sự cố
    "spring.kafka.consumer.properties.max.poll.interval.ms=5000"
})
@Testcontainers
class SlowConsumerRebalanceIT {

    @Container @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer("apache/kafka:3.9.0");

    @Autowired KafkaTemplate<String, String> template;
    @Autowired SlowListener listener;

    @Test
    void processesEveryRecordWithoutEndlessReprocessing() {
        for (int i = 0; i < 100; i++) template.send("rebalance-test", "k" + i, "v" + i);

        await().atMost(Duration.ofSeconds(60))
               .untilAsserted(() -> assertThat(listener.distinct).hasSize(100));
        // số lần gọi không vượt quá nhiều so với số record: không có vòng xử lý lại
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
            Thread.sleep(200);              // 10 × 200 ms = 2 giây < 5 giây: an toàn
            distinct.add(value);
        }
    }
}
```

Điểm quyết định: với `max-poll-records=50`, một lô mất 10 giây, vượt ngưỡng 5 giây; test thất bại vì `calls` tăng vượt xa 100 (lô bị xử lý lại) hoặc hết 60 giây chưa xong. Với 10, test qua. Test không chứng minh con số production đúng, nhưng giữ cho mối quan hệ "lô × thời gian một record < ngưỡng" không bị ai phá vỡ khi sửa cấu hình. Biến thể: chạy hai instance listener (`concurrency: 2`) để thấy partition chuyển chủ trong log `partitions revoked/assigned`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Rebalance liên tục vì xử lý chậm

- **Triệu chứng:** lag tăng không ngừng, `rebalance_rate_per_hour` vài chục, log đầy `consumer poll timeout has expired` và `CommitFailedException`; database bị dội cùng một lô nhiều lần.
- **Nguyên nhân gốc:** `max.poll.records × thời gian xử lý` vượt `max.poll.interval.ms` khi phụ thuộc chậm lại; mỗi lần bị loại, lô bị xử lý lại, càng làm phụ thuộc chậm hơn.
- **Khắc phục ngay:** giảm `max.poll.records` (ví dụ 500 → 50), deploy lại; tạm giảm số consumer nếu database là nút thắt.
- **Phòng ngừa:** timeout cho mọi lời gọi ra ngoài; tính tham số theo p99 xấu nhất; cảnh báo theo `rebalance_rate_per_hour`.

### 5.2 Deploy cuốn chiếu làm group dừng hàng chục lần

- **Triệu chứng:** mỗi lần deploy 10 pod, lag tăng vọt trong 10 phút; biểu đồ thông lượng có hình răng cưa.
- **Nguyên nhân gốc:** eager rebalance: mỗi pod tắt và bật gây 2 rebalance, mỗi lần toàn group dừng.
- **Khắc phục ngay:** giảm tốc độ deploy (`maxUnavailable: 1`, chờ sẵn sàng) để rebalance không chồng nhau.
- **Phòng ngừa:** chuyển sang `CooperativeStickyAssignor` hoặc KIP-848; static membership với StatefulSet nếu cần gần như không gián đoạn.

### 5.3 `session.timeout.ms` quá thấp với GC dừng lâu

- **Triệu chứng:** rebalance ngẫu nhiên không liên quan deploy; thường đi kèm cảnh báo GC hoặc CPU throttling.
- **Nguyên nhân gốc:** cấu hình cũ copy từ thời Kafka 2.x (`session.timeout.ms=10000`); container bị giới hạn CPU, GC dừng 12 giây, heartbeat lỡ, bị coi là chết.
- **Khắc phục ngay:** nâng về mặc định 45 giây.
- **Phòng ngừa:** không đặt thấp hơn mặc định trừ khi có lý do; theo dõi GC pause; tránh CPU limit quá chặt cho consumer.

### 5.4 Static membership với id không ổn định hoặc trùng

- **Triệu chứng (id ngẫu nhiên):** sau mỗi deploy, một nửa partition đứng yên 2 phút rồi mới chạy lại.
- **Triệu chứng (id trùng):** consumer liên tục bị `FencedInstanceIdException`, khởi động lại vòng tròn.
- **Nguyên nhân gốc:** dùng tên pod của Deployment (đổi mỗi lần), hoặc dùng một hằng số cho mọi pod.
- **Khắc phục ngay:** bỏ `group.instance.id` hoặc chuyển sang StatefulSet.
- **Phòng ngừa:** id lấy từ danh tính ổn định và duy nhất; test deploy trên staging và đo thời gian partition không có chủ.

### 5.5 Tăng partition hoặc subscription regex gây rebalance bất ngờ

- **Triệu chứng:** group của `audit-service` rebalance vào lúc không ai deploy; trùng với lúc đội khác tạo topic mới.
- **Nguyên nhân gốc:** `@KafkaListener(topicPattern = "shopnow\\..*-events")`; topic mới khớp mẫu, consumer phát hiện khi làm mới metadata (`metadata.max.age.ms`, 5 phút) và kích hoạt rebalance. Tăng partition của topic đang đọc cũng vậy.
- **Khắc phục ngay:** không cần; rebalance tự kết thúc.
- **Phòng ngừa:** dùng danh sách topic tường minh cho group quan trọng; thông báo khi thay đổi partition.

:::pitfall Tăng `max.poll.interval.ms` lên vài giờ để "hết rebalance"
Đặt 2 giờ thì không còn bị loại vì xử lý chậm, nhưng một consumer kẹt thật (chờ lock, deadlock) giữ partition 2 giờ mà không ai biết, và mọi rebalance phải chờ nó tới 2 giờ. Giảm lượng việc mỗi vòng và đặt timeout cho phụ thuộc, không nới ngưỡng phát hiện.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách | Gián đoạn khi deploy/scale | Phát hiện pod chết | Độ phức tạp | Dùng khi |
|---|---|---|---|---|
| Eager (Range, mặc định cổ điển) | Cả group dừng mỗi lần | Theo session timeout | Thấp | Group nhỏ, ít deploy |
| Cooperative sticky | Chỉ partition di chuyển | Theo session timeout | Thấp, một lượt deploy để chuyển | Mặc định nên dùng với giao thức cổ điển |
| Static membership | Gần như không khi khởi động lại nhanh | Chậm (session timeout dài) | Cần id ổn định | Consumer có trạng thái, StatefulSet |
| KIP-848 (Kafka 4.0+) | Chỉ partition di chuyển, không rào chắn | Theo cấu hình broker | Cần client và broker mới | Cluster đã lên Kafka 4 |

| Tham số | Tăng lên | Giảm xuống |
|---|---|---|
| `max.poll.records` | Thông lượng cao hơn, lô lâu hơn, dễ vượt poll interval | An toàn hơn, nhiều vòng poll hơn |
| `max.poll.interval.ms` | Chịu xử lý chậm hơn, phát hiện kẹt chậm hơn | Phát hiện kẹt nhanh, dễ bị loại |
| `session.timeout.ms` | Chịu GC/mạng tốt hơn, phát hiện pod chết chậm | Phát hiện nhanh, dễ rebalance giả |

## 7. Góc phỏng vấn

:::interview "Consumer group rebalance là gì? Nguyên nhân và cách giảm tác động."
Rebalance là lúc group chia lại partition giữa các thành viên, xảy ra khi thành viên tham gia hoặc rời, hết `session.timeout.ms` không heartbeat, vượt `max.poll.interval.ms` giữa hai lần poll, hoặc số partition hay tập topic thay đổi. Với eager rebalance, cả group dừng xử lý; partition đổi chủ được đọc lại từ committed offset nên có xử lý trùng. Giảm tác động: cooperative sticky assignor (chỉ nhả partition cần chuyển), static membership với `group.instance.id` ổn định, KIP-848 ở Kafka 4.0, tính `max.poll.records` theo thời gian xử lý xấu nhất, tắt pod sạch sẽ, theo dõi `rebalance_rate_per_hour`.
:::

:::interview "max.poll.interval.ms, session.timeout.ms, heartbeat khác nhau thế nào? Xử lý chậm bị loại khỏi group thì sửa ra sao?"
Heartbeat chạy trên thread nền mỗi `heartbeat.interval.ms`, chứng minh tiến trình còn sống; không có heartbeat trong `session.timeout.ms` (45 giây) thì bị coi là chết. `max.poll.interval.ms` (5 phút) giới hạn khoảng giữa hai lần `poll()`, chứng minh vòng xử lý còn tiến; vượt thì thread nền tự gửi LeaveGroup, commit sau đó thất bại với `CommitFailedException`. Xử lý chậm bị loại là do vi phạm cái thứ hai: giảm `max.poll.records`, đặt timeout cho lời gọi ngoài, chỉ tăng `max.poll.interval.ms` vừa đủ; tăng `session.timeout.ms` không giúp gì.
:::

:::interview "Cooperative rebalance và static membership giảm gián đoạn thế nào?"
Eager bắt mọi thành viên nhả mọi partition rồi nhận lại. Cooperative (CooperativeStickyAssignor) cho thành viên giữ và tiếp tục xử lý partition không đổi, chỉ nhả partition cần chuyển, rồi một rebalance thứ hai giao chúng cho chủ mới. Static membership gán `group.instance.id` cố định; consumer tắt không gửi LeaveGroup, khởi động lại trong `session.timeout.ms` thì nhận lại đúng partition mà không rebalance; đổi lại pod chết thật thì partition đứng tới hết session timeout, và id phải ổn định, duy nhất (StatefulSet). Điểm cộng: chuyển sang cooperative từ mặc định chỉ cần một lượt deploy; KIP-848 ở Kafka 4.0 chuyển việc tính phân công về broker.
:::

## Key takeaways

- Consumer có hai nhịp: heartbeat (`session.timeout.ms`) và poll (`max.poll.interval.ms`); rebalance liên tục thường do nhịp poll.
- Tính `max.poll.records × thời gian xấu nhất một record` nhỏ hơn hẳn `max.poll.interval.ms`; đặt timeout cho mọi lời gọi ra ngoài.
- Dùng `CooperativeStickyAssignor` (hoặc KIP-848 trên Kafka 4) để deploy và scale không dừng cả group.
- Static membership cần id ổn định và duy nhất, `session.timeout.ms` lớn hơn thời gian khởi động lại.
- Ghi trạng thái cục bộ trong `onPartitionsRevokedBeforeCommit`; tắt pod với thời gian ân hạn đủ dài.
