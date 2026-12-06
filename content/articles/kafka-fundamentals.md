---
id: art-kafka-fundamentals
slug: kafka-fundamentals
title: "Kafka nhập môn: topic, partition, offset, consumer group và so với RabbitMQ"
summary: "Kafka là log phân tán: broker, topic, partition, offset, replication factor, consumer group và retention; message không mất khi đọc; khác RabbitMQ ở đâu và khi nào chọn cái nào."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [kafka, topic, partition, offset, consumer-group, rabbitmq, broker]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-01, q-kafka-07, q-kafka-08]
relatedArticles: [spring-kafka-basics, kafka-offset-commit, kafka-partitioning-ordering, kafka-storage-retention, kafka-replication-isr, system-design-message-queues, kafka-consumer-rebalancing, kafka-record-anatomy, kafka-topic-management, kafka-connect-basics]
---

Phần lớn lập trình viên gặp Kafka lần đầu với một câu lệnh `@KafkaListener` và nghĩ nó là "một message queue nhanh hơn". Cách nghĩ đó đúng được một nửa, và nửa còn lại là nguồn gốc của rất nhiều sự cố: consumer mới không thấy dữ liệu cũ, thêm consumer mà không nhanh hơn, hai service "tranh nhau" message. Kafka thực chất là một **log phân tán, chỉ ghi thêm**, và mọi khái niệm của nó (topic, partition, offset, consumer group) đều suy ra từ ý tưởng đó. Bài này dựng mô hình tư duy ấy trước khi viết dòng code Spring đầu tiên.

## 1. Tổng quan: Kafka là gì và tại sao cần

Mục này trả lời: ShopNow gặp vấn đề gì khiến cần Kafka, Kafka gồm những phần nào, và khi nào nên dùng nó thay vì RabbitMQ hay gọi REST.

### 1.1 Vấn đề cần giải quyết

Khi khách đặt hàng trên **ShopNow**, `order-service` phải báo cho nhiều nơi: `payment-service` thu tiền, `inventory-service` giữ hàng, `notification-service` gửi email, `search-indexer` cập nhật số lượng còn lại, `analytics` tính doanh thu. Phiên bản đầu gọi REST lần lượt từng service:

- Một service chậm (notification gọi nhà cung cấp email mất 3 giây) làm API đặt hàng chậm theo.
- Một service chết (analytics đang deploy) làm cả đơn hàng thất bại, dù khách không quan tâm tới analytics.
- Thêm một service mới (chương trình tích điểm) phải sửa code `order-service` để gọi thêm.
- Đội dữ liệu muốn tính lại doanh thu sáu tháng trước, nhưng không còn nguồn sự kiện nào để đọc lại.

### 1.2 Kafka là gì

**Apache Kafka** là một nền tảng lưu trữ và truyền sự kiện phân tán. Ở cốt lõi, Kafka lưu các **log chỉ ghi thêm** (append-only log): mỗi sự kiện mới được nối vào cuối, có một số thứ tự (offset) cố định, và **không bị xoá khi có người đọc**. Ai muốn đọc thì tự nhớ mình đã đọc tới đâu.

Hình dung một cuốn sổ nhật ký đánh số trang. Người viết chỉ được viết thêm vào trang cuối. Nhiều người đọc khác nhau, mỗi người kẹp một tờ đánh dấu riêng ở trang mình đang đọc; người này đọc nhanh, người kia đọc chậm, không ai ảnh hưởng ai. Sổ quá dày thì xé bỏ những trang quá cũ (retention), bất kể đã có ai đọc hay chưa. Đó là Kafka.

### 1.3 Dùng để làm gì

- **Tách rời service bằng sự kiện**: `order-service` chỉ ghi sự kiện `OrderPlaced` vào Kafka; các service khác tự đọc. Thêm service mới không cần sửa người phát.
- **Hấp thụ đột biến tải**: flash sale tạo 50.000 đơn/phút, các consumer xử lý dần theo khả năng.
- **Đọc lại lịch sử**: dữ liệu giữ theo retention (7 ngày mặc định, có thể vài tháng), nên có thể tính lại, dựng lại index tìm kiếm, sửa lỗi bằng cách xử lý lại.
- **Đường ống dữ liệu**: đưa thay đổi từ database sang data warehouse, Elasticsearch (bài [Outbox và CDC](kafka-outbox-cdc)).
- **Thu thập log, metric, clickstream** với thông lượng hàng trăm MB/giây.

### 1.4 Khi nào nên dùng Kafka và khi nào không

Kafka hợp khi có **nhiều bên đọc cùng một luồng sự kiện**, cần **đọc lại**, cần **thông lượng cao**, hoặc cần **thứ tự theo thực thể** (mọi sự kiện của một đơn hàng theo đúng thứ tự). Kafka kém hợp khi bạn cần hàng đợi công việc với định tuyến phức tạp, ưu tiên từng message, hẹn giờ từng message, hay xác nhận từng message riêng lẻ: đó là sở trường của RabbitMQ (mục 6). Kafka cũng là một cluster cần vận hành; một ứng dụng nhỏ với vài trăm message mỗi ngày có thể chỉ cần bảng outbox trong database. Khái niệm queue và pub/sub nói chung được giải thích ở bài [Message queue](system-design-message-queues); bài này tập trung vào cách Kafka hiện thực chúng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Message queue: queue, pub/sub, ack và DLQ](system-design-message-queues).

- **Mục 2**: thuật ngữ và mô hình tư duy.
- **Mục 3**: cluster và broker; topic và partition; offset; producer chọn partition; consumer group chia partition; replication cơ bản; retention.
- **Mục 4**: chạy Kafka bằng Docker, tạo topic, ghi đọc bằng CLI, xem consumer group, mô phỏng hai group đọc độc lập, quan sát rebalance.
- **Mục 5**: các sự cố hay gặp ở người mới dùng Kafka.
- **Mục 6**: so sánh với RabbitMQ.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ ở ShopNow |
|---|---|---|
| **Broker** | Một server Kafka, lưu partition trên đĩa | `kafka-1`, `kafka-2`, `kafka-3` |
| **Cluster** | Nhóm broker phối hợp, có controller quản lý metadata | Cluster 3 broker ở môi trường production |
| **Topic** | Luồng sự kiện có tên, gồm nhiều partition | `order-events` |
| **Partition** | Một log chỉ ghi thêm, có thứ tự; đơn vị song song | `order-events-0` … `order-events-5` |
| **Offset** | Số thứ tự của record trong một partition, tăng dần, không đổi | Record thứ 1.024 ở partition 3 |
| **Record (message)** | Đơn vị dữ liệu: key, value, header, timestamp | Key `ORD-1001`, value JSON |
| **Producer** | Ứng dụng ghi record | `order-service` |
| **Consumer** | Ứng dụng đọc record | `notification-service` |
| **Consumer group** | Nhóm consumer cùng `group.id` chia nhau partition | Group `notification` có 3 instance |
| **Committed offset** | Vị trí group đã xử lý xong, lưu ở `__consumer_offsets` | Group `notification` đã xong tới offset 1.023 |
| **Replication factor** | Số bản sao của mỗi partition | RF = 3: một leader, hai follower |
| **Retention** | Thời gian hoặc dung lượng giữ dữ liệu | 7 ngày |

**Mô hình tư duy:** Kafka **không đẩy** message cho ai và **không xoá** message khi có người đọc. Kafka chỉ giữ các log. Consumer **tự kéo** (poll) dữ liệu và **tự nhớ vị trí** (offset). Hầu hết hành vi "lạ" của Kafka trở nên hiển nhiên khi bạn nhớ hai câu đó: consumer mới không thấy dữ liệu cũ vì nó chọn bắt đầu ở cuối log; message bị xử lý lặp vì consumer chưa kịp ghi lại vị trí; thêm consumer không nhanh hơn vì không còn log nào để chia.

## 3. Cơ chế hoạt động

Mục này đi từ cấu trúc cluster, qua đường đi của một record lúc ghi và lúc đọc, tới cách nhiều consumer chia việc và cách dữ liệu được giữ lại.

### 3.1 Cluster, broker và controller

Một cluster Kafka production thường có từ 3 broker trở lên. Mỗi broker là một tiến trình JVM lưu các partition dưới dạng file trên đĩa. Có hai vai trò đặc biệt:

1. **Controller**: quản lý metadata của cluster (có những topic nào, partition nào nằm ở broker nào, ai là leader). Từ Kafka 3.3, chế độ **KRaft** chạy được production: một nhóm controller (thường 3) dùng giao thức đồng thuận dựa trên Raft để giữ metadata, thay cho ZooKeeper. Kafka 4.0 (tháng 3/2025) đã **bỏ hẳn ZooKeeper**; cluster mới chỉ chạy KRaft.
2. **Leader của partition**: mỗi partition có một broker làm leader nhận mọi lượt ghi và (mặc định) mọi lượt đọc; các broker giữ bản sao còn lại là follower (mục 3.6).

Client (producer, consumer) chỉ cần biết vài địa chỉ broker trong `bootstrap.servers`. Bước đầu tiên của mọi client là gửi yêu cầu **metadata** để biết: topic có mấy partition, leader của từng partition là broker nào. Sau đó client nói chuyện **trực tiếp** với broker leader, không qua trung gian.

Hệ quả thực tế: `bootstrap.servers` nên liệt kê ít nhất 2–3 broker để client vẫn khởi động được khi một broker chết. Mọi broker phải quảng bá địa chỉ mà client **truy cập được** (`advertised.listeners`); cấu hình sai chỗ này là lỗi kinh điển "kết nối được bootstrap nhưng gửi không được" khi chạy Kafka trong Docker (mục 5.1).

### 3.2 Topic và partition

Topic là tên logic; dữ liệu thật nằm trong **partition**. Topic `order-events` với 6 partition là 6 log độc lập, có thể nằm trên 6 broker khác nhau:

```text
order-events-0: [0][1][2][3][4][5][6] ...      (leader ở kafka-1)
order-events-1: [0][1][2][3] ...               (leader ở kafka-2)
order-events-2: [0][1][2][3][4] ...            (leader ở kafka-3)
...
```

Ba tính chất quan trọng:

1. **Thứ tự chỉ có trong một partition.** Record ở partition 0 có thứ tự với nhau; giữa partition 0 và partition 1 không có thứ tự nào.
2. **Partition là đơn vị song song.** Mỗi partition chỉ được một consumer trong một group đọc tại một thời điểm, nên số consumer làm việc thật sự trong một group không vượt quá số partition.
3. **Số partition chỉ tăng được, không giảm được.** Và tăng số partition làm thay đổi vị trí của key (bài [Partition và thứ tự](kafka-partitioning-ordering)).

Hệ quả thực tế: chọn số partition lúc tạo topic là quyết định quan trọng. ShopNow chọn 12 cho `order-events`: đủ cho 12 consumer song song mỗi group trong vài năm tới, không quá nhiều để gây tải metadata.

### 3.3 Offset và record

Mỗi record ghi vào partition được broker gán một **offset** tăng dần: 0, 1, 2… Offset là vị trí, không bao giờ đổi, không bao giờ dùng lại trong partition đó. Một record gồm:

- **key** (có thể null): quyết định partition và dùng cho log compaction.
- **value**: nội dung, Kafka chỉ thấy là mảng byte; định dạng (JSON, Avro, Protobuf) do producer và consumer thống nhất.
- **headers**: cặp tên–giá trị phụ, ví dụ `traceparent`, `eventType`.
- **timestamp**: thời điểm tạo (mặc định do producer đặt) hoặc thời điểm broker ghi, tuỳ `message.timestamp.type`.

Một partition có hai mốc offset đáng nhớ: **log-start offset** (record cũ nhất còn giữ, tăng dần khi retention xoá dữ liệu) và **log-end offset** (vị trí record kế tiếp sẽ được ghi). Consumer nào cũng chỉ đọc được trong khoảng đó.

### 3.4 Producer ghi: chọn partition

Khi `order-service` gửi record, client producer làm theo thứ tự:

1. **Serialize** key và value thành byte.
2. **Chọn partition**:
   - Nếu record chỉ định partition: dùng luôn.
   - Nếu có key: `murmur2(key) % số partition` (chính xác là lấy giá trị dương của hash). Cùng key luôn vào cùng partition, miễn số partition không đổi.
   - Nếu không có key: từ Kafka 3.3, producer dùng cách "dính" (sticky): gửi liên tiếp vào một partition cho tới khi đầy một batch rồi chuyển sang partition khác, có ưu tiên partition ở broker đang nhanh. Kết quả: dữ liệu rải đều theo thời gian nhưng **không** có thứ tự theo thực thể nào.
3. **Gom vào batch** theo partition, chờ tối đa `linger.ms` hoặc tới khi đầy `batch.size`.
4. **Gửi batch tới broker leader** của partition. Broker nối batch vào cuối log, gán offset.
5. **Broker trả ack** theo cấu hình `acks` (bài [Producer không mất message](kafka-producer-reliability)).

Sơ đồ dưới cho thấy đường đi của sự kiện từ producer qua partition tới hai consumer group đọc độc lập. Theo dõi cột offset: mỗi group có vị trí riêng.

```flow
title: Producer ghi theo key, hai consumer group đọc độc lập
actors: order-service, Partition 3, Group notification, Group analytics
order-service -> Partition 3: ghi OrderPlaced key ORD-1001 | murmur2("ORD-1001") % 12 = 3, nên mọi sự kiện của đơn này vào partition 3.
Partition 3 --> order-service: ack, offset 1024 | Broker nối record vào cuối log và gán offset.
order-service -> Partition 3: ghi OrderPaid key ORD-1001 | Cùng key nên cùng partition, nằm sau OrderPlaced: thứ tự của đơn được giữ.
Partition 3 --> order-service: ack, offset 1025
Group notification -> Partition 3: poll từ offset 1024 | Group notification đã xử lý xong tới 1023.
Partition 3 --> Group notification: record 1024 và 1025 | Đọc không xoá record khỏi log.
Group notification -> Partition 3: commit offset 1026 | Lần sau group này bắt đầu ở 1026.
Group analytics -> Partition 3: poll từ offset 900 | Analytics chậm hơn, đang ở vị trí riêng của nó.
Partition 3 --> Group analytics: record 900 đến 1023 | Hai group không ảnh hưởng nhau.
note Partition 3: record vẫn còn tới khi hết retention, dù cả hai group đã đọc
```

Điểm đáng chú ý là bước "commit offset 1026": giá trị commit là offset của record **tiếp theo** cần đọc, không phải record vừa xử lý. Và việc group analytics đọc chậm không làm group notification chậm theo, điều mà một hàng đợi kiểu xoá-khi-đọc không làm được.

### 3.5 Consumer group chia partition

Consumer cùng `group.id` tạo thành một **consumer group**. Kafka bảo đảm: mỗi partition được gán cho **đúng một** consumer trong group tại một thời điểm. Cơ chế:

1. Mỗi group có một broker làm **group coordinator** (chọn theo hash của `group.id`).
2. Consumer khởi động gửi yêu cầu tham gia group tới coordinator.
3. Coordinator chọn một thành viên làm leader của group; leader chạy **chiến lược gán** (assignor) để chia partition, rồi coordinator gửi kết quả cho từng thành viên. (Từ Kafka 4.0, giao thức mới KIP-848 cho phép broker tự tính phân công; bài [Consumer group và rebalance](kafka-consumer-rebalancing).)
4. Consumer gửi **heartbeat** định kỳ; nếu một consumer im lặng quá lâu hoặc không gọi `poll()` quá lâu, coordinator coi nó đã chết và **rebalance**: chia lại partition.
5. Mỗi consumer đọc từ **committed offset** của group cho partition được giao; nếu group chưa từng commit, dùng `auto.offset.reset` (mặc định `latest`, bài [Offset và commit](kafka-offset-commit)).

Ví dụ topic 6 partition:

| Số consumer trong group | Phân bổ | Ghi chú |
|---|---|---|
| 1 | 1 consumer đọc cả 6 | Chậm nhất |
| 3 | mỗi consumer 2 partition | Song song gấp 3 |
| 6 | mỗi consumer 1 partition | Song song tối đa |
| 8 | 6 consumer có việc, **2 consumer rỗi** | Thêm consumer không nhanh hơn |

Còn **giữa các group** thì không có chia sẻ gì: group `notification` và group `analytics` mỗi bên nhận **toàn bộ** dữ liệu. Một group hoạt động như **queue** (chia việc); nhiều group hoạt động như **pub/sub** (mỗi bên một bản). Kafka gộp hai mô hình vào một cơ chế.

Sơ đồ dưới mô phỏng thêm consumer thứ ba vào group `notification` đang có hai consumer, topic 6 partition.

```flow
title: Thêm consumer vào group, partition được chia lại
actors: Consumer A, Consumer B, Consumer C, Group coordinator
note Group coordinator: trước: A giữ P0 P1 P2, B giữ P3 P4 P5
Consumer C -> Group coordinator: tham gia group notification | Instance mới khởi động sau khi scale lên 3 pod.
Group coordinator -> Consumer A: rebalance: tham gia lại | A và B được báo qua phản hồi heartbeat.
Group coordinator -> Consumer B: rebalance: tham gia lại
Consumer A -> Consumer A: commit offset đang xử lý, nhả partition | Với giao thức eager mặc định, mọi consumer nhả hết partition rồi mới nhận lại.
Group coordinator --> Consumer A: được gán P0 P1
Group coordinator --> Consumer B: được gán P2 P3
Group coordinator --> Consumer C: được gán P4 P5 | Mỗi consumer giờ giữ 2 partition.
Consumer C -> Consumer C: đọc P4 P5 từ committed offset của group | C tiếp tục chỗ B đã dừng, không đọc lại từ đầu.
```

Trong khoảng giữa "nhả partition" và "được gán", không consumer nào xử lý dữ liệu: đó là khoảng dừng của rebalance. Với vài consumer thì chỉ vài giây; với hàng chục consumer xử lý chậm, rebalance liên tục là một trong những sự cố Kafka phổ biến nhất (bài [Consumer group và rebalance](kafka-consumer-rebalancing)).

### 3.6 Replication cơ bản

Mỗi partition có `replication.factor` bản sao trên các broker khác nhau. Một bản là **leader**, các bản còn lại là **follower** liên tục kéo dữ liệu từ leader. Tập các replica đang theo kịp leader gọi là **ISR** (in-sync replicas). Khi broker giữ leader chết, controller chọn một follower trong ISR làm leader mới; client nhận metadata mới và chuyển sang broker đó.

Với RF = 3 và cấu hình đúng (`acks=all`, `min.insync.replicas=2`), cluster chịu được mất một broker mà không mất dữ liệu đã được xác nhận. Chi tiết high watermark, leader epoch ở bài [Replication và ISR](kafka-replication-isr).

Hệ quả thực tế: mặc định của broker là `default.replication.factor=1` và `min.insync.replicas=1`, phù hợp máy phát triển, **không** phù hợp production. Topic tạo tự động (khi `auto.create.topics.enable=true`) cũng nhận các giá trị mặc định này (mục 5.3).

### 3.7 Retention: dữ liệu được giữ bao lâu

Kafka xoá dữ liệu theo **chính sách**, không theo việc đã đọc hay chưa:

- `retention.ms` (mặc định 7 ngày): segment có record mới nhất cũ hơn mức này thì bị xoá.
- `retention.bytes` (mặc định không giới hạn): giới hạn dung lượng mỗi partition.
- `cleanup.policy=compact`: thay vì xoá theo thời gian, chỉ giữ record mới nhất cho mỗi key (dùng cho dữ liệu dạng "trạng thái hiện tại").

Đơn vị xoá là **segment** (file log, mặc định 1 GB hoặc 7 ngày một file), nên dữ liệu thực tế có thể sống lâu hơn `retention.ms` một chút. Chi tiết ở bài [Lưu trữ, retention và compaction](kafka-storage-retention).

Hệ quả thực tế: nếu một consumer dừng lâu hơn retention, phần dữ liệu nó chưa đọc đã bị xoá; khi chạy lại, offset của nó nằm ngoài khoảng còn giữ, và nó nhảy theo `auto.offset.reset`: im lặng bỏ qua dữ liệu (mục 5.4).

## 4. Sử dụng trong thực tế

Các ví dụ dưới chạy trên máy phát triển với Kafka 3.9 hoặc 4.x ở chế độ KRaft. Mục tiêu là **quan sát** những cơ chế ở mục 3 bằng mắt trước khi viết code Spring ở bài [Spring Kafka cơ bản](spring-kafka-basics).

### 4.1 Chạy Kafka một node bằng Docker

Image chính thức `apache/kafka` chạy sẵn KRaft với một node vừa là broker vừa là controller:

```yaml
# docker-compose.yml
services:
  kafka:
    image: apache/kafka:3.9.0
    ports:
      - "9092:9092"
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://localhost:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@localhost:9093
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"
```

Các điểm quyết định:

- `KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://localhost:9092`: địa chỉ broker **gửi lại cho client** trong metadata. Ứng dụng chạy trên máy host truy cập `localhost:9092` nên quảng bá đúng địa chỉ đó. Nếu ứng dụng chạy trong một container khác cùng network, phải thêm một listener thứ hai quảng bá `kafka:29092`.
- `KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1`: topic nội bộ `__consumer_offsets` mặc định cần RF 3; với một node phải hạ xuống 1, nếu không consumer group không hoạt động.
- `KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"`: tắt tạo topic tự động để lỗi gõ sai tên topic hiện ra ngay, không âm thầm tạo topic 1 partition (mục 5.3).

Kiểm chứng: `docker compose up -d`, rồi `docker compose logs kafka | grep "Kafka Server started"`.

### 4.2 Tạo topic và xem cấu trúc

Các công cụ dòng lệnh nằm trong `/opt/kafka/bin` của image:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --create \
  --topic order-events --partitions 6 --replication-factor 1 \
  --config retention.ms=604800000

docker compose exec kafka /opt/kafka/bin/kafka-topics.sh \
  --bootstrap-server localhost:9092 --describe --topic order-events
```

Kết quả `--describe` (rút gọn):

```text
Topic: order-events  PartitionCount: 6  ReplicationFactor: 1  Configs: retention.ms=604800000
  Topic: order-events  Partition: 0  Leader: 1  Replicas: 1  Isr: 1
  Topic: order-events  Partition: 1  Leader: 1  Replicas: 1  Isr: 1
  ...
```

Mỗi dòng là một partition với leader, danh sách replica và ISR. Trên cluster production 3 broker với RF 3, bạn sẽ thấy `Replicas: 2,3,1  Isr: 2,3,1`; ISR ngắn hơn Replicas là dấu hiệu có replica đang tụt lại (bài [Vận hành Kafka](kafka-operations-tuning)).

Vì sao 6 partition: đủ để thử nghiệm consumer group với 2, 3, 6 và 8 consumer ở mục 4.4. Production chọn theo thông lượng cần đạt và số consumer song song tối đa.

### 4.3 Ghi và đọc bằng console

Ghi record có key với console producer (`parse.key` tách key và value bằng dấu `:`):

```bash
docker compose exec -it kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic order-events \
  --property parse.key=true --property key.separator=:
> ORD-1001:{"type":"OrderPlaced","total":450000}
> ORD-1002:{"type":"OrderPlaced","total":120000}
> ORD-1001:{"type":"OrderPaid"}
```

Đọc từ đầu, in kèm partition, offset và key:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic order-events --from-beginning \
  --property print.partition=true --property print.offset=true --property print.key=true
```

Bạn sẽ thấy hai record của `ORD-1001` nằm cùng một partition, offset liền nhau theo thứ tự ghi; `ORD-1002` có thể ở partition khác. Chạy lại lệnh đọc lần nữa: dữ liệu vẫn còn nguyên. Đọc không xoá.

Biến thể: bỏ `--from-beginning` thì consumer chỉ thấy record ghi **sau** lúc nó khởi động, vì consumer không có group cố định này dùng `auto.offset.reset=latest`. Đây chính là hiện tượng "consumer mới không thấy dữ liệu" mà nhiều người gặp lần đầu.

### 4.4 Consumer group: chia việc và đọc độc lập

Mở hai terminal, mỗi terminal chạy một consumer cùng group `notification`:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic order-events \
  --group notification --property print.partition=true
```

Ghi thêm 20 record với key khác nhau: mỗi record chỉ xuất hiện ở **một** trong hai terminal, và mỗi terminal chỉ nhận record của những partition nó được giao. Xem phân công:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group notification
```

```text
GROUP         TOPIC         PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG  CONSUMER-ID
notification  order-events  0          7               7               0    console-consumer-1a2b...
notification  order-events  1          5               5               0    console-consumer-1a2b...
notification  order-events  2          4               4               0    console-consumer-1a2b...
notification  order-events  3          6               6               0    console-consumer-9f8e...
...
```

Các cột cần đọc:

- `CURRENT-OFFSET`: committed offset của group (vị trí sẽ đọc tiếp).
- `LOG-END-OFFSET`: cuối log.
- `LAG` = LOG-END − CURRENT: số record group còn chưa xử lý. Đây là chỉ số quan trọng nhất khi vận hành consumer.
- `CONSUMER-ID`: consumer nào đang giữ partition.

Bây giờ mở terminal thứ ba với group **khác**, `analytics`, kèm `--from-beginning`: nó nhận **toàn bộ** record từ đầu, không ảnh hưởng gì tới group `notification`. Đây là pub/sub.

### 4.5 Quan sát rebalance và giới hạn số partition

Tiếp tục thí nghiệm ở mục 4.4:

1. Tắt một consumer của group `notification` (Ctrl+C). Chạy lại `--describe`: sau vài giây, consumer còn lại giữ cả 6 partition. Tắt bằng Ctrl+C là rời group chủ động nên rebalance diễn ra ngay; nếu tiến trình bị kill đột ngột (`kill -9`), coordinator phải chờ hết `session.timeout.ms` (mặc định 45 giây từ Kafka 3.0) mới biết.
2. Mở 8 consumer cùng group. `--describe` cho thấy chỉ 6 `CONSUMER-ID` khác nhau có partition; 2 consumer còn lại không có dòng nào. Với `--members`:

```bash
docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group notification --members
```

```text
GROUP         CONSUMER-ID           HOST         CLIENT-ID         #PARTITIONS
notification  console-consumer-...  /172.18.0.1  console-consumer  1
...
notification  console-consumer-...  /172.18.0.1  console-consumer  0
notification  console-consumer-...  /172.18.0.1  console-consumer  0
```

Hai consumer `#PARTITIONS 0` là tài nguyên bỏ phí. Ở Kubernetes, đây là chuyện xảy ra khi autoscaler tăng số pod vượt số partition.

### 4.6 Ước lượng số partition cho topic mới

Khi ShopNow tạo topic `inventory-events`, đội dùng một công thức thô (rút gọn, chi tiết ở bài [Vận hành Kafka](kafka-operations-tuning)):

```text
số partition ≥ max( thông lượng mục tiêu / thông lượng một consumer xử lý được,
                    thông lượng mục tiêu / thông lượng một partition ghi được )

Ví dụ: cao điểm 3.000 sự kiện/giây; một consumer trừ kho xử lý ~400 sự kiện/giây
       → cần ≥ 8 consumer song song → chọn 12 partition để còn dư khi tăng trưởng.
```

Vì sao làm tròn lên 12 chứ không phải 8: số partition không giảm được và tăng thì làm xáo trộn vị trí key; chọn dư một chút lúc đầu rẻ hơn nhiều so với tăng sau. Vì sao không chọn 200: mỗi partition tốn file handle, bộ nhớ, thời gian chọn leader khi broker chết; một topic có vài nghìn partition trên cluster nhỏ làm failover chậm.

Cách kiểm chứng: chạy công cụ đo hiệu năng có sẵn với số record và kích thước gần thực tế:

```bash
/opt/kafka/bin/kafka-producer-perf-test.sh --topic perf-test --num-records 500000 \
  --record-size 1024 --throughput -1 --producer-props bootstrap.servers=localhost:9092 acks=all
```

## 5. Bẫy thường gặp và sự cố

### 5.1 Kết nối được nhưng không gửi được (advertised listeners sai)

- **Triệu chứng:** ứng dụng log `Connection to node 1 (kafka/172.18.0.2:9092) could not be established` hoặc treo ở bước gửi, dù `bootstrap.servers` đúng.
- **Nguyên nhân gốc:** client kết nối bootstrap thành công, nhận metadata chứa địa chỉ `advertised.listeners` mà nó không truy cập được (tên container, IP nội bộ).
- **Khắc phục ngay:** sửa `advertised.listeners` cho khớp mạng của client; tách listener nội bộ và bên ngoài nếu có cả hai loại client.
- **Phòng ngừa:** mô tả rõ listener trong tài liệu môi trường; health check của ứng dụng gửi thử một record thay vì chỉ mở kết nối.

### 5.2 Consumer mới không thấy dữ liệu cũ

- **Triệu chứng:** triển khai service `loyalty` mới đọc `order-events`, nhưng các đơn trong 3 ngày qua không được tích điểm.
- **Nguyên nhân gốc:** group mới chưa có committed offset; `auto.offset.reset` mặc định `latest` nên bắt đầu ở cuối log.
- **Khắc phục ngay:** dừng group, reset offset về thời điểm mong muốn (`--reset-offsets --to-datetime`), chạy lại; bài [Offset và commit](kafka-offset-commit).
- **Phòng ngừa:** quyết định `auto.offset.reset` một cách có chủ ý cho mỗi group mới và ghi vào cấu hình; checklist triển khai consumer mới có câu hỏi "cần đọc từ đâu".

### 5.3 Topic tạo tự động với 1 partition và RF 1

- **Triệu chứng:** một broker khởi động lại, `payment-service` báo lỗi gửi; xem `--describe` thì topic `payment-events` chỉ có 1 partition, `ReplicationFactor: 1`.
- **Nguyên nhân gốc:** `auto.create.topics.enable=true` (mặc định của broker); producer gửi tới topic chưa tạo nên broker tạo với `num.partitions=1` và `default.replication.factor=1`.
- **Khắc phục ngay:** tạo topic mới đúng cấu hình và chuyển dữ liệu, hoặc tăng RF bằng `kafka-reassign-partitions.sh`; tăng partition cũng được nhưng đổi vị trí key.
- **Phòng ngừa:** tắt tạo tự động trên broker; quản lý topic bằng code hoặc hạ tầng dạng khai báo (Terraform, Strimzi `KafkaTopic`); đặt `default.replication.factor=3`, `min.insync.replicas=2` ở broker production.

### 5.4 Consumer dừng lâu hơn retention, dữ liệu biến mất không báo lỗi

- **Triệu chứng:** `analytics` bị tắt 9 ngày để nâng cấp; chạy lại thì báo cáo thiếu 2 ngày doanh thu, log consumer có dòng `Fetch position ... is out of range ... resetting offset`.
- **Nguyên nhân gốc:** retention 7 ngày đã xoá các segment chứa offset cũ của group; consumer nhảy theo `auto.offset.reset`.
- **Khắc phục ngay:** nếu dữ liệu còn ở nguồn khác (database, kho dữ liệu) thì nạp bù; Kafka không còn.
- **Phòng ngừa:** retention của topic quan trọng dài hơn thời gian dừng tối đa có thể của consumer; cảnh báo khi lag theo thời gian gần retention; cân nhắc `auto.offset.reset=none` cho consumer tài chính để lỗi nổ ra thay vì im lặng.

### 5.5 Thêm pod mà lag không giảm

- **Triệu chứng:** lag của `notification` tăng, đội tăng từ 6 lên 12 pod, lag vẫn tăng.
- **Nguyên nhân gốc:** topic có 6 partition; 6 pod mới không được giao partition nào. Có thể thêm cả nguyên nhân thứ hai: một partition nóng (bài [Partition và thứ tự](kafka-partitioning-ordering)).
- **Khắc phục ngay:** tìm consumer chậm ở đâu (gọi API email chậm?), tăng song song **trong** mỗi consumer, hoặc tăng partition nếu chấp nhận ảnh hưởng tới thứ tự.
- **Phòng ngừa:** giới hạn số pod tối đa của autoscaler bằng số partition; cảnh báo số consumer không có partition.

:::pitfall Coi Kafka là "queue xoá khi đọc"
Nhiều thiết kế sai bắt nguồn từ giả định đọc xong là message biến mất: dùng Kafka làm hàng đợi công việc mà không commit đúng, hoặc lo "đọc hai lần sẽ mất của group kia". Message ở lại tới khi hết retention; mỗi group có vị trí riêng; xử lý lặp và bỏ sót đều là chuyện **offset**, không phải chuyện message còn hay mất.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Kafka | RabbitMQ (queue cổ điển) |
|---|---|---|
| Mô hình lưu trữ | Log chỉ ghi thêm, giữ theo retention | Hàng đợi, xoá message khi được ack |
| Đọc lại lịch sử | Có: reset offset | Không (trừ RabbitMQ Streams) |
| Nhiều bên đọc cùng dữ liệu | Tự nhiên: mỗi group một vị trí | Cần exchange fan-out, mỗi bên một queue |
| Thứ tự | Theo partition (theo key) | Theo queue, mất khi nhiều consumer hoặc requeue |
| Song song | Giới hạn bởi số partition | Thêm consumer tự do |
| Ack | Theo vị trí (offset), không ack từng message | Ack/nack từng message |
| Định tuyến | Theo topic và key | Exchange: direct, topic, headers, fan-out |
| Trễ hẹn giờ, ưu tiên | Không có sẵn | Có plugin delay, priority queue, TTL |
| Thông lượng | Rất cao (hàng trăm MB/giây mỗi cluster nhỏ) | Cao vừa phải |
| Vận hành | Cluster, partition, retention, đĩa | Đơn giản hơn ở quy mô nhỏ |

Chọn Kafka cho luồng sự kiện nghiệp vụ, nhiều bên đọc, cần đọc lại, thông lượng lớn, CDC. Chọn RabbitMQ cho hàng đợi công việc (xuất hoá đơn PDF, resize ảnh) cần ack từng việc, định tuyến linh hoạt, retry có độ trễ đơn giản. Kafka 4.0 có bản thử nghiệm **share group** (KIP-932, "queue cho Kafka") cho phép nhiều consumer cùng đọc một partition và ack từng record; tính năng này còn mới, kiểm tra trạng thái trước khi dùng production.

Không dùng Kafka khi: hệ thống nhỏ, ít bên đọc, đội chưa có người vận hành; cần request-reply đồng bộ (dùng REST, gRPC); cần truy vấn dữ liệu theo điều kiện (Kafka không phải database, chỉ đọc theo offset hoặc thời gian).

## 7. Góc phỏng vấn

:::interview "Giải thích topic, partition, offset và consumer group trong Kafka."
Topic là luồng sự kiện có tên, chia thành nhiều partition; mỗi partition là một log chỉ ghi thêm, có thứ tự, nằm trên một broker leader và được sao chép sang follower. Mỗi record có offset tăng dần trong partition. Consumer cùng `group.id` chia nhau partition, mỗi partition chỉ một consumer trong group đọc, nên song song tối đa bằng số partition; group lưu committed offset ở `__consumer_offsets`. Các group khác nhau đọc độc lập toàn bộ dữ liệu. Điểm cộng: thứ tự chỉ trong partition, cùng key cùng partition, message không bị xoá khi đọc mà theo retention, consumer thừa thì rỗi.
:::

:::interview "Kafka khác RabbitMQ thế nào? Khi nào chọn cái nào?"
Kafka là log phân tán: giữ dữ liệu theo retention, consumer tự quản lý offset, đọc lại được, nhiều group đọc độc lập, thứ tự theo partition, thông lượng rất cao; nhưng song song bị giới hạn bởi số partition và không có định tuyến, ưu tiên, delay sẵn. RabbitMQ là broker hàng đợi: xoá message khi ack, ack từng message, định tuyến bằng exchange, có TTL và delay, thêm consumer tự do. Chọn Kafka cho luồng sự kiện nghiệp vụ, CDC, analytics, cần replay; chọn RabbitMQ cho hàng đợi công việc và định tuyến phức tạp. Điểm cộng: nhắc share group của Kafka 4.x và RabbitMQ Streams làm ranh giới mờ dần.
:::

:::interview "Số consumer nhiều hơn số partition thì sao? Hai group cùng đọc một topic thì sao?"
Trong một group mỗi partition chỉ gán cho một consumer, nên consumer thừa không có partition và rỗi, chỉ đóng vai dự phòng khi consumer khác chết. Muốn tăng song song phải tăng partition hoặc xử lý song song bên trong consumer. Hai group khác nhau thì mỗi group nhận toàn bộ dữ liệu với offset riêng, không ảnh hưởng nhau: đó là pub/sub. Điểm cộng: autoscaler phải giới hạn theo số partition; group mới bắt đầu theo `auto.offset.reset`.
:::

## Key takeaways

- Kafka là log chỉ ghi thêm: không đẩy, không xoá khi đọc; consumer tự kéo và tự nhớ offset.
- Partition là đơn vị thứ tự và song song: cùng key cùng partition, song song trong group không vượt số partition.
- Một group là queue, nhiều group là pub/sub; mỗi group có committed offset riêng.
- Dữ liệu bị xoá theo retention bất kể đã đọc hay chưa; consumer dừng lâu hơn retention sẽ mất dữ liệu.
- Production: RF 3, `min.insync.replicas=2`, tắt tạo topic tự động, chọn số partition có chủ đích.
