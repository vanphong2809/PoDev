---
id: art-kafka-operations-tuning
slug: kafka-operations-tuning
title: "Vận hành Kafka: consumer lag, tuning thông lượng và độ trễ, dung lượng, metric"
summary: "Vận hành Kafka ở production: đo và điều tra consumer lag, tuning thông lượng và độ trễ đầu cuối, chọn số partition và ước lượng dung lượng, metric và cảnh báo, cân bằng tải, quota, nâng cấp cuốn chiếu."
topic: kafka
subtopic: "Chuyên gia"
level: expert
readTimeMin: 32
tags: [kafka, operations, consumer-lag, performance-tuning, capacity-planning, monitoring, quotas]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-06, q-kafka-31, q-kafka-32]
relatedArticles: [kafka-producer-reliability, kafka-consumer-rebalancing, kafka-partitioning-ordering, kafka-storage-retention, kafka-replication-isr, kafka-production-incidents]
---

Một cluster Kafka được dựng đúng có thể chạy nhiều tháng mà không ai phải chạm vào. Rồi một ngày lag của một consumer tăng lên hàng triệu, độ trễ ghi tăng gấp mười, hay đĩa một broker đầy trong khi các broker khác còn trống một nửa, và đội trực phải trả lời trong vài phút: vấn đề ở producer, broker hay consumer? Bài này là bản đồ cho những lúc đó: đọc lag thế nào, độ trễ đầu cuối gồm những phần nào và tham số nào điều khiển từng phần, cần bao nhiêu partition và broker, những metric nào đáng một cảnh báo, và làm sao thay đổi cluster (thêm broker, nâng cấp) mà không ai nhận ra.

## 1. Tổng quan: vận hành Kafka là gì và tại sao cần

Mục này trả lời: đội vận hành chịu trách nhiệm về những gì, đo bằng gì, và những quyết định nào có hậu quả lâu dài.

### 1.1 Vấn đề cần giải quyết

Cluster Kafka của **ShopNow** (6 broker, 3 controller, khoảng 400 topic, 4.000 partition) phục vụ 40 service. Các câu hỏi đội nền tảng nhận mỗi tuần:

- "Lag của `inventory` đang 2 triệu, có sao không?" (Có thể không: nếu xử lý 50.000/giây thì đó là 40 giây.)
- "Sự kiện từ lúc đặt hàng tới lúc email đi mất 8 giây, sao chậm thế?"
- "Flash sale tháng sau gấp 5 lần tải, cluster có chịu được không?"
- "Topic mới nên bao nhiêu partition?"
- "Một job phân tích chạy lúc 10 giờ làm chậm cả hệ thống thanh toán."
- "Nâng lên Kafka 4 thế nào mà không dừng?"

### 1.2 Vận hành Kafka là gì

Vận hành Kafka là giữ cho ba thứ trong giới hạn cam kết: **độ trễ** (từ lúc producer gửi tới lúc consumer xử lý), **thông lượng** (bao nhiêu dữ liệu mỗi giây mà không tụt), và **độ bền, sẵn sàng** (bài [Replication và ISR](kafka-replication-isr)), đồng thời thay đổi cluster an toàn khi nhu cầu đổi. Công cụ là metric (để biết), tham số (để chỉnh), dung lượng (để chịu tải), và quy trình (để thay đổi).

Hình dung vận hành một hệ thống băng chuyền trong kho. Lag là số kiện đang chờ ở cuối băng; độ trễ là thời gian một kiện đi từ cửa nhập tới tay người đóng gói; thông lượng là số kiện mỗi giờ. Một kiện chờ lâu có thể do băng chạy chậm (broker), do người đóng gói chậm (consumer), hay do tất cả kiện dồn vào một băng (partition nóng). Không đo từng chặng thì chỉ có thể đoán.

### 1.3 Dùng để làm gì

- **Phát hiện sớm**: cảnh báo trước khi người dùng thấy (lag theo thời gian, ISR co, đĩa).
- **Chẩn đoán nhanh**: runbook từ triệu chứng tới nguyên nhân.
- **Tối ưu**: đạt độ trễ hoặc thông lượng mục tiêu với ít tài nguyên nhất.
- **Lập kế hoạch dung lượng**: đủ cho đột biến và cho lúc mất một broker hoặc một AZ.
- **Thay đổi an toàn**: thêm broker, cân bằng lại, nâng cấp, đổi cấu hình.

### 1.4 Khi nào cần đầu tư

Cluster dùng chung cho nhiều đội, có SLO về độ trễ, hoặc có đột biến tải theo mùa: cần đầu tư đầy đủ. Dùng dịch vụ quản lý (MSK, Confluent Cloud, Aiven) giảm phần vận hành broker, nhưng phần consumer lag, tuning client, số partition và quota vẫn là việc của bạn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Producer không mất message](kafka-producer-reliability), [Consumer group và rebalance](kafka-consumer-rebalancing), [Partition và thứ tự](kafka-partitioning-ordering), [Lưu trữ](kafka-storage-retention), [Replication và ISR](kafka-replication-isr).

- **Mục 2**: thuật ngữ.
- **Mục 3**: consumer lag; các thành phần độ trễ đầu cuối; đòn bẩy thông lượng; mô hình xử lý request của broker; số partition và dung lượng; metric; cân bằng tải và quota; nâng cấp.
- **Mục 4**: cảnh báo lag theo thời gian, runbook điều tra lag, tuning pipeline phân tích, đọc thời gian request, bảng tính dung lượng, thêm broker, quota cho job ồn ào, nâng cấp lên Kafka 4.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Offset lag** | Log-end offset − committed offset | 62.000 record |
| **Time lag** | Tuổi của record cũ nhất chưa xử lý | 3 phút |
| **Độ trễ đầu cuối** | Từ lúc producer gọi `send` tới lúc consumer xử lý xong | p99 = 1,2 giây |
| **Request handler** | Thread I/O của broker xử lý request | `num.io.threads` = 8 |
| **Network processor** | Thread đọc/ghi socket của broker | `num.network.threads` = 3 |
| **Purgatory** | Nơi broker giữ request chờ điều kiện (acks=all, fetch.min.bytes) | Produce chờ follower |
| **Under-replicated** | Partition có ISR nhỏ hơn số replica | Khi broker khởi động lại |
| **Quota** | Giới hạn băng thông hoặc thời gian request theo client | `consumer_byte_rate` |
| **Reassignment** | Chuyển replica giữa các broker | Thêm broker mới |
| **`metadata.version`** | Phiên bản định dạng metadata của cluster KRaft | `4.0-IV3` |

**Mô hình tư duy:** mọi sự kiện đi qua **ba hàng đợi nối tiếp**: bộ đệm producer, log của partition (phần chưa đọc chính là lag), và hàng đợi xử lý của consumer. Độ trễ đầu cuối là tổng thời gian chờ ở ba hàng đợi cộng thời gian xử lý. Khi có vấn đề, việc đầu tiên là xác định **hàng đợi nào đang dài ra**; tham số chỉ có ý nghĩa sau khi biết điều đó.

## 3. Cơ chế hoạt động

Mục này đi theo đường đi của dữ liệu và chỉ ra ở mỗi chặng: đo bằng gì, bị giới hạn bởi gì, chỉnh bằng gì.

### 3.1 Consumer lag: đo và đọc đúng

Có hai cách đo:

1. **Phía broker/ngoài**: định kỳ lấy log-end offset của mọi partition và committed offset của mọi group, tính hiệu. Đây là cách của `kafka-consumer-groups.sh --describe`, Burrow, Kafka Exporter, kafka-lag-exporter. Ưu điểm: thấy được cả group không còn consumer nào đang chạy (lag tăng mà không ai báo).
2. **Phía consumer**: metric `records-lag-max` (lag lớn nhất trên các partition consumer đang giữ, tính từ position, không phải committed). Chỉ có khi consumer đang chạy; consumer chết thì metric biến mất cùng nó.

Đọc lag đúng cần ba câu hỏi:

- **Lag theo thời gian là bao nhiêu?** 2 triệu record với tốc độ xử lý 50.000/giây là 40 giây; 2.000 record với tốc độ 1/giây là hơn nửa giờ. Cảnh báo theo **thời gian** (tuổi record chưa xử lý), không theo số record. kafka-lag-exporter ước lượng time lag bằng cách nội suy từ lịch sử (offset, thời điểm).
- **Lag đang tăng, giảm hay đứng yên?** Tăng đều: consumer chậm hơn producer. Đứng yên nhưng lớn: consumer không tiến (kẹt, chết, poison message, transaction treo). Tăng vọt rồi giảm: đột biến tải hoặc rebalance, bình thường nếu giảm kịp.
- **Lag phân bố ra sao giữa các partition?** Đều: vấn đề chung (consumer chậm, phụ thuộc chậm). Một partition: key nóng, poison message, một consumer kẹt.

Burrow đánh giá trạng thái group theo cửa sổ (committed offset có tiến không, lag có giảm không) thay vì ngưỡng cứng; ý tưởng đó đáng giữ dù dùng công cụ nào.

### 3.2 Độ trễ đầu cuối gồm những gì

Một sự kiện `OrderPlaced` tới tay `notification-service`:

1. **Chờ trong producer**: `linger.ms` (0 hoặc 5 ms) cộng thời gian chờ batch trước được gửi (`max.in.flight`); metric `record-queue-time-avg`.
2. **Mạng tới leader**.
3. **Broker xử lý produce**: hàng đợi request (`RequestQueueTimeMs`), ghi vào log (`LocalTimeMs`), chờ follower với `acks=all` (`RemoteTimeMs`, phụ thuộc follower chậm nhất trong ISR), hàng đợi phản hồi.
4. **Record hiện ra với consumer** khi high watermark vượt qua nó (cùng lúc với ack `acks=all`).
5. **Consumer fetch**: consumer đang long-poll; broker trả ngay khi đủ `fetch.min.bytes` (mặc định 1 byte) hoặc hết `fetch.max.wait.ms` (500 ms). Với mặc định, record mới trả về gần như ngay.
6. **Chờ trong consumer**: record nằm sau các record khác của cùng lô `poll` (tới `max.poll.records`) và sau lag sẵn có.
7. **Xử lý**: thời gian của listener.
8. (Với transaction) **Chờ commit transaction** của producer phía trước: consumer `read_committed` chỉ thấy khi transaction commit.

Trong hệ thống bình thường, bước 1–5 cộng lại vài chục mili giây; bước 6–8 thường là phần lớn. Độ trễ cao gần như luôn là **lag** (bước 6), tức consumer không theo kịp, hoặc **transaction lớn** (bước 8), hiếm khi là broker.

### 3.3 Đòn bẩy thông lượng

| Phía | Tham số | Tác dụng | Cái giá |
|---|---|---|---|
| Producer | `linger.ms`, `batch.size` | Batch to hơn, ít request | Vài ms độ trễ |
| Producer | `compression.type` (`lz4`, `zstd`) | Ít byte qua mạng và đĩa | CPU producer, consumer |
| Producer | `acks` | `1` nhanh hơn `all` | Độ bền |
| Producer | `buffer.memory` | Chịu đột biến khi broker chậm | Bộ nhớ |
| Broker | `num.io.threads`, `num.network.threads` | Thêm thread xử lý request | CPU |
| Broker | `num.replica.fetchers` | Follower bắt kịp nhanh hơn | Thêm kết nối |
| Broker | Đĩa (SSD, nhiều đĩa), mạng | Băng thông thật | Chi phí |
| Consumer | `fetch.min.bytes`, `fetch.max.wait.ms` | Lô fetch to hơn, ít request | Độ trễ tới `fetch.max.wait.ms` |
| Consumer | `max.poll.records`, `max.partition.fetch.bytes` | Lô xử lý to hơn | Thời gian mỗi vòng poll |
| Consumer | Số consumer (≤ số partition), song song theo key | Nhiều luồng xử lý | Tài nguyên, thứ tự |
| Consumer | Tối ưu xử lý (batch ghi database, cache) | Thường là đòn bẩy lớn nhất | Công sức |

Quy tắc kinh nghiệm: nút thắt thông lượng ở production **thường là consumer** (ghi database từng dòng, gọi API từng record). Ghi database theo lô (`batch insert` 500 dòng) thường tăng thông lượng consumer gấp nhiều lần hơn mọi tham số Kafka.

### 3.4 Mô hình xử lý request của broker

Hiểu mô hình này giúp đọc metric thời gian request:

1. **Acceptor** nhận kết nối, giao cho một trong `num.network.threads` **network processor**.
2. Network processor đọc request từ socket, đặt vào **request queue** chung (kích thước `queued.max.requests`, mặc định 500).
3. Một trong `num.io.threads` **request handler** lấy request, xử lý: ghi log (produce), đọc log (fetch), cập nhật offset...
4. Request cần chờ (produce `acks=all` chờ follower, fetch chờ đủ `fetch.min.bytes`) được đưa vào **purgatory**, không giữ thread handler.
5. Phản hồi được đặt vào **response queue** của network processor, gửi về client.

Mỗi request có metric `TotalTimeMs` chia thành: `RequestQueueTimeMs` (chờ handler: handler thiếu hoặc bận), `LocalTimeMs` (xử lý tại leader: đĩa chậm, nén lại), `RemoteTimeMs` (chờ follower hoặc chờ dữ liệu cho fetch: follower chậm, hoặc bình thường với fetch long-poll), `ResponseQueueTimeMs` (network thread bận), `ResponseSendTimeMs` (client nhận chậm, mạng).

Hai metric tổng hợp quan trọng: `RequestHandlerAvgIdlePercent` và `NetworkProcessorAvgIdlePercent`. Dưới 30% là broker gần bão hoà ở tầng đó.

### 3.5 Số partition và dung lượng

**Số partition** cho một topic:

1. Song song cần thiết: `≥ số consumer tối đa` của group đông nhất.
2. Thông lượng: `≥ thông lượng mục tiêu / thông lượng một partition` (đo bằng công cụ perf test với dữ liệu thật; thường vài chục MB/giây ghi mỗi partition, nhưng consumer xử lý thường thấp hơn nhiều).
3. Dư cho tăng trưởng 1–2 năm, vì tăng sau phá thứ tự theo key.
4. Không quá nhiều: mỗi partition tốn file handle, bộ nhớ chỉ mục, công việc replication, thời gian failover. Tổng số partition (gồm replica) mỗi broker nên được giữ ở mức đã kiểm chứng cho phần cứng của bạn.

**Dung lượng cluster**, tính cho giờ cao điểm:

- **Mạng vào** mỗi broker ≈ (thông lượng ghi × RF) / số broker (dữ liệu từ producer cộng dữ liệu follower kéo về).
- **Mạng ra** mỗi broker ≈ (thông lượng ghi × số consumer group đọc + thông lượng ghi × (RF − 1)) / số broker.
- **Đĩa** = thông lượng ghi sau nén × retention × RF, cộng dư (bài [Lưu trữ](kafka-storage-retention) mục 4.5).
- **Bộ nhớ**: heap broker 6–8 GB là đủ cho đa số; phần còn lại cho page cache, đủ chứa vài phút tới vài chục phút dữ liệu ghi gần nhất để consumer đuổi kịp đọc từ bộ nhớ.
- **CPU**: tăng mạnh khi bật TLS (mất zero-copy, mã hoá) và khi broker phải nén lại (topic `compression.type` khác producer, hoặc chuyển định dạng message cũ).
- **Dư cho sự cố**: khi một broker (hoặc một AZ) mất, phần tải của nó dồn lên các broker còn lại, cộng với lưu lượng sao chép để bắt kịp. Thiết kế để mỗi broker chạy dưới ~60% ở cao điểm.

### 3.6 Metric và cảnh báo

Ba tầng metric, mỗi tầng một câu hỏi:

| Tầng | Metric | Câu hỏi |
|---|---|---|
| Cluster | `ActiveControllerCount` (tổng = 1), `OfflinePartitionsCount`, `UnderMinIsrPartitionCount`, `UnderReplicatedPartitions` | Cluster có đang hỏng không? |
| Broker | `RequestHandlerAvgIdlePercent`, `NetworkProcessorAvgIdlePercent`, `TotalTimeMs` (Produce, FetchConsumer, FetchFollower) p99, `BytesInPerSec`, `BytesOutPerSec`, `IsrShrinksPerSec`, đĩa, GC | Broker nào đang quá tải, vì sao? |
| Producer | `record-error-rate`, `record-retry-rate`, `request-latency-avg`, `buffer-available-bytes`, `batch-size-avg`, `compression-rate-avg` | Ứng dụng ghi có gặp khó không? |
| Consumer | Time lag theo group và partition, `records-consumed-rate`, `commit-latency-avg`, `rebalance-rate-per-hour`, `last-poll-seconds-ago` | Ứng dụng đọc có theo kịp không? |

Cảnh báo nên gắn với **triệu chứng người dùng thấy** (lag theo thời gian vượt SLO, lỗi ghi) và **trạng thái nguy hiểm** (under-min-ISR, offline, đĩa > 85%), không gắn với mọi metric có thể đo. Metric còn lại dùng cho bảng điều khiển và điều tra.

### 3.7 Cân bằng tải và quota

**Mất cân bằng** xảy ra theo thời gian: topic mới đặt replica lệch, broker mới thêm vào không có gì, partition nóng dồn trên vài broker. `kafka-reassign-partitions.sh` chuyển replica thủ công; **Cruise Control** theo dõi tải từng broker và đề xuất (hoặc tự thực hiện) kế hoạch chuyển, có giới hạn băng thông. Mỗi lần chuyển replica là một lượt sao chép toàn bộ dữ liệu partition, nên luôn đặt throttle.

**Quota** (theo `user` và/hoặc `client.id`) chặn một client chiếm hết tài nguyên:

- `producer_byte_rate`, `consumer_byte_rate`: byte/giây **mỗi broker**.
- `request_percentage`: phần trăm thời gian thread request.
- `controller_mutation_rate`: giới hạn tạo/xoá topic, partition.

Vượt quota, broker không từ chối mà **trì hoãn** phản hồi (client bị throttle), metric `throttle-time-avg` phía client tăng.

### 3.8 Nâng cấp cuốn chiếu

Kafka hỗ trợ client và broker khác phiên bản trong một phạm vi rộng (giao thức có thương lượng phiên bản API), nên nâng cấp broker trước hay client trước đều được trong giới hạn phiên bản được hỗ trợ (Kafka 4.0 bỏ hỗ trợ một số phiên bản giao thức rất cũ: client và broker phải từ 2.1 trở lên). Với KRaft:

1. Nâng phần mềm từng controller, rồi từng broker, theo quy trình khởi động lại cuốn chiếu (điều kiện tiếp tục: không còn under-replicated).
2. Trong lúc đó cluster vẫn chạy ở **`metadata.version`** cũ; tính năng mới cần phiên bản metadata mới chưa bật.
3. Khi mọi nút đã lên phần mềm mới và chạy ổn định một thời gian, nâng `metadata.version` bằng `kafka-features.sh upgrade`. Một số bước nâng `metadata.version` không hạ xuống được mà không mất metadata: đây là điểm không quay lại.

```flow
title: Nâng cấp cuốn chiếu một broker mà không mất ghi
actors: Operator, Broker 3, Controller, payment-service
Operator -> Operator: kiểm tra: không under-replicated, không under-min-ISR | Điều kiện bắt đầu cho mỗi broker.
Operator -> Broker 3: SIGTERM (systemctl stop)
Broker 3 -> Controller: controlled shutdown: xin chuyển leader đi
Controller -> Controller: chọn leader mới trong ISR cho 210 partition của broker 3, tăng leader epoch
Controller --> payment-service: metadata mới (qua broker khác) | Producer nhận NOT_LEADER, làm mới metadata, retry tới leader mới.
payment-service -> payment-service: retry thành công trong vài trăm ms | acks=all + min ISR 2: ISR còn 2 nên vẫn ghi được.
Operator -> Broker 3: cài phiên bản mới, khởi động
Broker 3 -> Controller: đăng ký, fetch metadata log, follower bắt kịp
Broker 3 -> Broker 3: vào lại ISR của mọi partition
Operator -> Operator: chờ under-replicated về 0 rồi mới sang broker kế tiếp
note Controller: leader về lại broker 3 sau lần cân bằng preferred leader (tự động mỗi 5 phút)
```

Hệ quả thực tế: nâng cấp an toàn là quy trình **chậm có chủ đích**: mỗi broker vài phút tới hàng chục phút (bắt kịp dữ liệu), toàn cluster vài giờ. Tự động hoá bằng operator (Strimzi) hoặc script có điều kiện, không bằng `sleep`.

## 4. Sử dụng trong thực tế

### 4.1 Cảnh báo lag theo thời gian

ShopNow chạy kafka-lag-exporter (hoặc Kafka Exporter kèm tính toán) xuất metric `kafka_consumergroup_group_lag_seconds`. Quy tắc theo SLO của từng group, khai báo trong một file cấu hình dùng chung:

```yaml
groups:
  - name: kafka-consumer-lag
    rules:
      - alert: KafkaConsumerLagSLO
        expr: |
          max by (group) (kafka_consumergroup_group_lag_seconds)
            > on (group) group_left() kafka_consumer_lag_slo_seconds
        for: 5m
        labels: { severity: page }
        annotations:
          summary: "Group {{ $labels.group }} chậm hơn SLO"
      - alert: KafkaConsumerStuck
        expr: |
          max by (group, topic, partition) (kafka_consumergroup_group_lag) > 0
          and max by (group, topic, partition) (delta(kafka_consumergroup_group_offset[15m])) == 0
        for: 15m
        labels: { severity: page }
        annotations:
          summary: "Group {{ $labels.group }} không tiến trên {{ $labels.topic }}-{{ $labels.partition }}"
```

`kafka_consumer_lag_slo_seconds` là một metric tĩnh mỗi group (ví dụ `notification` 120 giây, `payment-to-order` 10 giây, `analytics` 1.800 giây) sinh từ file cấu hình.

Điểm quyết định:

- SLO **theo group**: lag 10 phút là bình thường với analytics, là sự cố với thanh toán.
- `KafkaConsumerStuck` bắt trường hợp lag không lớn nhưng **không tiến** (poison message, transaction treo, consumer chết): loại sự cố mà cảnh báo theo ngưỡng bỏ sót.
- `for: 5m`: bỏ qua đột biến ngắn do rebalance hay deploy.

### 4.2 Runbook điều tra lag tăng

```flow
title: Điều tra lag tăng: từ cảnh báo tới nguyên nhân
actors: Kỹ sư trực, Metrics, Kafka CLI, inventory-service
Metrics --> Kỹ sư trực: cảnh báo: inventory lag 8 phút, SLO 2 phút
Kỹ sư trực -> Metrics: lag theo partition: đều hay một partition? | Đều: vấn đề chung. Một partition: key nóng hoặc kẹt.
Metrics --> Kỹ sư trực: đều trên 24 partition, tăng từ 14:05
Kỹ sư trực -> Metrics: tốc độ ghi vào order-events có tăng không? | Tải tăng hay consumer chậm đi?
Metrics --> Kỹ sư trực: tốc độ ghi không đổi; records-consumed-rate giảm 70% từ 14:05
Kỹ sư trực -> Kafka CLI: kafka-consumer-groups --describe --members | Đủ consumer không? Có rebalance không?
Kafka CLI --> Kỹ sư trực: đủ 6 member, mỗi member 4 partition, không rebalance
Kỹ sư trực -> inventory-service: xem trace và thời gian xử lý mỗi record | Consumer chậm: chậm ở đâu?
inventory-service --> Kỹ sư trực: thời gian câu UPDATE stock tăng từ 5 ms lên 60 ms từ 14:05
Kỹ sư trực -> Kỹ sư trực: nguyên nhân: migration chạy lúc 14:05 xoá nhầm một chỉ mục | Sửa chỉ mục, lag giảm về 0 sau 12 phút.
```

Danh sách câu hỏi đầy đủ ShopNow dùng (theo thứ tự rẻ tới đắt):

1. Lag đều hay tập trung ở vài partition? (`kafka-consumer-groups.sh --describe`)
2. Tốc độ ghi vào topic có tăng đột biến? (`BytesInPerSec` theo topic, `MessagesInPerSec`)
3. Group có đủ thành viên, có rebalance liên tục? (`--members`, `rebalance-rate-per-hour`, log `poll timeout`)
4. Consumer có lỗi, retry, ghi DLT? (log, metric DLT)
5. Thời gian xử lý mỗi record tăng? Ở phụ thuộc nào? (trace, metric của database và API ngoài)
6. Broker có chậm? (`TotalTimeMs` FetchConsumer p99, `RequestHandlerAvgIdlePercent`)
7. Có transaction treo? (`kafka-transactions.sh find-hanging`; lag đứng yên trên một partition với consumer `read_committed`)

Hành động theo nguyên nhân: tải tăng → thêm consumer (nếu còn partition) hoặc song song theo key; phụ thuộc chậm → sửa phụ thuộc, tạm giảm tốc độ để không làm nó tệ hơn; một partition kẹt → xem record tại committed offset; rebalance liên tục → bài [Consumer group và rebalance](kafka-consumer-rebalancing).

### 4.3 Tuning pipeline phân tích

`clickstream` (48 partition) → `analytics-ingest` ghi vào ClickHouse. Mục tiêu: 40.000 sự kiện/giây cao điểm, độ trễ tới 60 giây chấp nhận được.

Đo trước khi chỉnh, bằng công cụ có sẵn:

```bash
kafka-consumer-perf-test.sh --bootstrap-server kafka-1:9092 --topic clickstream \
  --group perf-check --messages 5000000 --fetch-size 1048576 --timeout 60000
```

Kết quả cho thấy riêng phần đọc Kafka đạt ~250.000 record/giây trên một consumer: Kafka không phải nút thắt. Đo phía ứng dụng: chèn từng dòng vào ClickHouse đạt 3.000 dòng/giây mỗi consumer. Cấu hình sau khi chỉnh:

```yaml
spring:
  kafka:
    consumer:
      group-id: analytics-ingest
      max-poll-records: 5000
      fetch-min-size: 1048576        # chờ đủ 1 MB ...
      fetch-max-wait: 1000           # ... hoặc tối đa 1 giây
      properties:
        max.partition.fetch.bytes: 4194304
    listener:
      type: batch                    # listener nhận List<ConsumerRecord>
      concurrency: 4
```

```java
@KafkaListener(topics = "clickstream", groupId = "analytics-ingest")
void ingest(List<ConsumerRecord<String, byte[]>> batch) {
    clickhouse.insertBatch(batch.stream().map(ClickEvent::parse).toList());   // một câu INSERT cho cả lô
}
```

Điểm quyết định:

- `type: batch` và một lệnh chèn cho cả lô: từ 3.000 lên ~60.000 dòng/giây mỗi consumer. Đây là thay đổi lớn nhất; các tham số Kafka chỉ phục vụ nó.
- `fetch.min.bytes` 1 MB, `fetch.max.wait` 1 giây: ít request, lô to; độ trễ thêm tối đa 1 giây, trong ngân sách 60 giây.
- 12 pod × 4 consumer = 48: khớp 48 partition.
- `max.poll.records` 5.000: một lô chèn trong ~0,1 giây, xa `max.poll.interval.ms`.

Kiểm chứng: time lag cao điểm dưới 10 giây; `fetch-size-avg` phía consumer gần 1 MB; số request fetch mỗi giây ở broker giảm mạnh.

Ngược lại, cho đường `payment-events` → `order-service` (mục tiêu độ trễ thấp), giữ `fetch.min.bytes=1`, `linger.ms` nhỏ, listener xử lý từng record.

### 4.4 Đọc thời gian request khi broker bị nghi chậm

Producer `order-service` báo `request-latency-avg` tăng từ 8 ms lên 120 ms. Xem phân rã ở broker (Prometheus, quy tắc JMX exporter phổ biến):

```text
histogram_quantile(0.99, kafka_network_requestmetrics_totaltimems{request="Produce"})      → 140 ms
kafka_network_requestmetrics_requestqueuetimems{request="Produce", quantile="0.99"}       → 2 ms
kafka_network_requestmetrics_localtimems{request="Produce", quantile="0.99"}              → 3 ms
kafka_network_requestmetrics_remotetimems{request="Produce", quantile="0.99"}             → 130 ms
```

`RemoteTimeMs` chiếm gần hết: leader chờ follower (`acks=all`). Bước tiếp theo: follower nào chậm? Xem `FetchFollower` `TotalTimeMs` theo broker và `ReplicaFetcherManager MaxLag`: broker 5 có độ trễ đĩa cao (`iostat` cho thấy `await` 80 ms). Thay đĩa broker 5; trong lúc chờ, nếu nó tự rời ISR sau 30 giây thì độ trễ produce trở lại bình thường (đổi lại tạm thời giảm độ bền).

Bảng tra nhanh:

| Phần lớn ở | Nghĩa là | Xem tiếp |
|---|---|---|
| `RequestQueueTimeMs` | Thread handler không đủ hoặc bận | `RequestHandlerAvgIdlePercent`, CPU, tăng `num.io.threads` |
| `LocalTimeMs` | Ghi hoặc đọc log chậm | Đĩa, nén lại ở broker, GC |
| `RemoteTimeMs` (Produce) | Chờ follower | Follower chậm nhất trong ISR, mạng liên AZ |
| `RemoteTimeMs` (Fetch) | Long-poll chờ dữ liệu | Bình thường; không phải vấn đề |
| `ResponseQueueTimeMs` | Network thread bận | `NetworkProcessorAvgIdlePercent`, TLS |
| `ResponseSendTimeMs` | Client nhận chậm | Client quá tải, mạng phía client |

### 4.5 Bảng tính dung lượng cho flash sale

Dự báo flash sale: gấp 5 lần cao điểm thường trong 2 giờ. Số liệu cao điểm thường đo được: ghi 40 MB/giây (sau nén) vào cluster, trung bình 3 consumer group mỗi topic, RF 3, 6 broker.

```text
Ghi cao điểm flash sale:   40 × 5 = 200 MB/giây
Mạng vào mỗi broker:       200 × 3 (RF) / 6 = 100 MB/giây
Mạng ra mỗi broker:        (200 × 3 group + 200 × 2 follower) / 6 ≈ 167 MB/giây
NIC 10 Gbit ≈ 1.250 MB/giây → dùng ~21% (vào + ra ≈ 267 MB/giây)

Mất 1 broker (5 còn lại):  vào 120, ra 200 MB/giây mỗi broker, cộng lưu lượng bắt kịp khi broker quay lại
Đĩa thêm cho 2 giờ:        200 MB/giây × 7.200 giây × 3 = 4,3 TB toàn cluster ≈ 720 GB mỗi broker
Page cache cần để consumer đọc từ bộ nhớ khi tụt tới 5 phút:
                           200 × 300 × 3 / 6 ≈ 30 GB mỗi broker
```

Kết luận đội nền tảng: mạng và CPU đủ; **đĩa** là điểm cần chú ý (cảnh báo 70% sẽ kêu giữa flash sale với dung lượng trống hiện tại), nên tạm giảm retention của `clickstream` từ 3 ngày xuống 1 ngày trong tuần flash sale; **page cache** 30 GB mỗi broker cần máy có ≥ 64 GB RAM (heap 6 GB). Ngoài cluster, đội kiểm tra consumer: `inventory` cần xử lý 5 lần tải, mà chỉ có 12 partition và đã chạy 12 consumer, nên phải tối ưu ghi theo lô trước sự kiện.

### 4.6 Thêm broker và cân bằng lại

Thêm broker 7, 8 (một ở AZ-a, một ở AZ-b). Broker mới không tự nhận replica. Với Cruise Control (chạy cạnh cluster):

```bash
# Xem đề xuất trước (dryrun mặc định), giới hạn băng thông sao chép
curl -X POST "http://cruise-control:9090/kafkacruisecontrol/add_broker?brokerid=7,8&dryrun=true&replication_throttle=50000000"

# Thực hiện
curl -X POST "http://cruise-control:9090/kafkacruisecontrol/add_broker?brokerid=7,8&dryrun=false&replication_throttle=50000000"
```

Không có Cruise Control: sinh kế hoạch bằng `kafka-reassign-partitions.sh --generate --topics-to-move-json-file ... --broker-list 1,2,3,4,5,6,7,8`, xem lại (kế hoạch tự sinh không biết AZ đầy đủ và có thể chuyển nhiều hơn cần), rồi `--execute --throttle`.

Điểm quyết định: throttle 50 MB/giây để sao chép không chiếm băng thông của lưu lượng thật; chuyển theo đợt nhỏ (vài chục partition), theo dõi `UnderReplicatedPartitions` và độ trễ produce giữa các đợt; chạy ngoài giờ cao điểm; `--verify` khi xong để gỡ throttle (throttle bị quên là nguyên nhân phổ biến của follower chậm về sau).

### 4.7 Quota cho job ồn ào

Job báo cáo của đội tài chính đọc 30 ngày `payment-events` mỗi sáng lúc 10 giờ, làm `FetchConsumer` p99 của mọi consumer tăng gấp 4 trong 20 phút. Đặt quota theo `client.id`:

```bash
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter \
  --entity-type clients --entity-name finance-daily-report \
  --add-config 'consumer_byte_rate=10485760,request_percentage=20'

kafka-configs.sh --bootstrap-server kafka-1:9092 --describe --entity-type clients --entity-name finance-daily-report
```

Điểm quyết định: quota tính **mỗi broker**, nên 10 MB/giây × 6 broker là trần 60 MB/giây cho job; job chạy lâu hơn (40 phút thay vì 20) nhưng không ai khác bị ảnh hưởng. Đặt quota mặc định cho mọi client (`--entity-default`) ở mức rộng và quota riêng chặt hơn cho client đã biết là ồn, thay vì để không giới hạn. Phía client, metric `fetch-throttle-time-avg` cho biết job đang bị giới hạn.

### 4.8 Nâng cấp từ Kafka 3.9 lên 4.x (KRaft)

Điều kiện: cluster đã ở KRaft (chuyển từ ZooKeeper phải xong trên 3.x, bài [Replication và ISR](kafka-replication-isr) mục 4.8); client cũ nhất từ 2.1 trở lên (Kafka 4.0 bỏ các phiên bản giao thức cũ hơn); Java 17 cho broker (Kafka 4.0 yêu cầu), client Java 11+.

```bash
# 0. Ghi lại trạng thái hiện tại
kafka-features.sh --bootstrap-server kafka-1:9092 describe
kafka-metadata-quorum.sh --bootstrap-server kafka-1:9092 describe --status

# 1. Nâng phần mềm từng controller, rồi từng broker (quy trình cuốn chiếu, điều kiện under-replicated = 0)
# 2. Chạy ổn định vài ngày ở metadata.version cũ; xác nhận không cần quay lại
# 3. Nâng metadata.version
kafka-features.sh --bootstrap-server kafka-1:9092 upgrade --release-version 4.0
```

Điểm quyết định:

- Bước 2 là cửa sổ quay lại: còn ở `metadata.version` cũ thì có thể hạ phần mềm về 3.9.
- Đọc ghi chú phiên bản về thay đổi mặc định ảnh hưởng client: ví dụ `linger.ms` mặc định thành 5 ms ở client 4.0, giao thức consumer KIP-848 sẵn sàng (không tự bật).
- Nâng thư viện client trong các service theo lịch riêng, sau broker; kiểm tra bản Spring Kafka tương ứng với client 4.x.

## 5. Bẫy thường gặp và sự cố

### 5.1 Cảnh báo lag theo số record

- **Triệu chứng:** cảnh báo lag của `analytics` kêu mỗi đêm (lô lớn nhưng xử lý nhanh), đội tắt cảnh báo; tuần sau `payment-to-order` tụt 15 phút với lag chỉ 3.000 record mà không ai biết.
- **Nguyên nhân gốc:** ngưỡng một con số cho mọi group, theo record.
- **Khắc phục ngay:** cảnh báo theo time lag và SLO theo group (mục 4.1).
- **Phòng ngừa:** mỗi group mới khai báo SLO lag khi đăng ký.

### 5.2 Tăng partition như phản xạ khi lag cao

- **Triệu chứng:** lag tăng, đội tăng partition 12 → 48; lag không giảm, thứ tự sự kiện đơn hàng bị đảo trong 20 phút.
- **Nguyên nhân gốc:** nút thắt là database của consumer, không phải số partition; tăng partition chỉ thêm consumer cùng tranh database, và đổi vị trí key.
- **Khắc phục ngay:** giảm tải database; phát lại trạng thái cho đơn bị đảo.
- **Phòng ngừa:** runbook mục 4.2 trước mọi thay đổi; tăng partition là quyết định có review.

### 5.3 Heap broker quá lớn, page cache quá nhỏ

- **Triệu chứng:** consumer đuổi kịp sau một sự cố làm đĩa broker đọc 100%, độ trễ produce tăng cho mọi người.
- **Nguyên nhân gốc:** máy 64 GB, heap đặt 48 GB "cho chắc"; page cache còn ít, consumer tụt vài phút đã phải đọc đĩa.
- **Khắc phục ngay:** giới hạn tốc độ consumer đuổi kịp (quota).
- **Phòng ngừa:** heap 6–8 GB, phần còn lại cho page cache; theo dõi tỉ lệ đọc đĩa trên broker.

### 5.4 Throttle sao chép bị quên

- **Triệu chứng:** vài tuần sau một đợt cân bằng lại, một số partition thường xuyên under-replicated sau mỗi lần broker khởi động lại, bắt kịp rất chậm.
- **Nguyên nhân gốc:** không chạy `--verify` sau reassign; cấu hình throttle (`leader.replication.throttled.replicas`, giới hạn tốc độ) vẫn còn trên topic và broker.
- **Khắc phục ngay:** gỡ cấu hình throttle bằng `kafka-configs.sh --delete-config`.
- **Phòng ngừa:** luôn `--verify`; script kiểm tra hằng ngày cấu hình throttle còn sót.

### 5.5 Nâng `metadata.version` quá sớm

- **Triệu chứng:** sau khi nâng cấp và nâng `metadata.version` cùng ngày, phát hiện một lỗi ở phiên bản mới ảnh hưởng một connector; không thể hạ phần mềm về bản cũ.
- **Nguyên nhân gốc:** gộp hai bước có tính chất khác nhau (một bước quay lại được, một bước không).
- **Khắc phục ngay:** tìm cách khắc phục trên phiên bản mới.
- **Phòng ngừa:** giữ cửa sổ ổn định trước khi nâng `metadata.version`; thử toàn bộ quy trình trên staging.

### 5.6 Một client ồn làm chậm cả cluster

- **Triệu chứng:** mỗi sáng 10 giờ, p99 produce và fetch tăng gấp 4 trong 20 phút.
- **Nguyên nhân gốc:** job báo cáo đọc 30 ngày dữ liệu không giới hạn, đẩy dữ liệu nóng khỏi page cache.
- **Khắc phục ngay:** quota theo client id (mục 4.7).
- **Phòng ngừa:** quota mặc định cho mọi client; mỗi client có `client.id` có nghĩa (không để mặc định `consumer-1`).

:::pitfall Tuning tham số Kafka trước khi đo nút thắt
Phần lớn lần "Kafka chậm" là consumer chậm (ghi database từng dòng, gọi API từng record). Đổi `fetch.min.bytes` hay `num.io.threads` trước khi biết hàng đợi nào đang dài chỉ thêm biến số. Đo theo thứ tự: lag phân bố thế nào, tải vào có đổi không, consumer chậm ở đâu, rồi mới tới broker.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mục tiêu | Producer | Consumer | Cái giá |
|---|---|---|---|
| Độ trễ thấp | `linger.ms` 0–5, batch nhỏ, `acks=all` vẫn được | `fetch.min.bytes=1`, xử lý từng record | Nhiều request, CPU broker cao hơn |
| Thông lượng cao | `linger.ms` 10–50, `batch.size` 64–256 KB, nén | `fetch.min.bytes` lớn, listener theo lô, ghi theo lô | Độ trễ tăng tới vài trăm ms – 1 giây |
| Độ bền tối đa | `acks=all`, idempotence | `read_committed` nếu có transaction | Độ trễ ghi theo follower chậm nhất |

| Công cụ | Ưu điểm | Nhược điểm |
|---|---|---|
| `kafka-consumer-groups.sh` | Có sẵn, chính xác | Thủ công, không lịch sử |
| Burrow | Đánh giá trạng thái theo cửa sổ | Thêm dịch vụ, ít cập nhật |
| kafka-lag-exporter / Kafka Exporter | Prometheus, time lag | Cần cấu hình, ước lượng time lag |
| Cruise Control | Cân bằng tự động có throttle | Thêm dịch vụ, cần hiểu mục tiêu |
| Dịch vụ quản lý (MSK, Confluent Cloud) | Không vận hành broker | Ít quyền chỉnh, chi phí; lag và client vẫn là việc của bạn |

## 7. Vận hành production

- **SLO**: độ trễ đầu cuối p99 cho từng luồng quan trọng (đặt hàng → trừ kho dưới 5 giây; đặt hàng → email dưới 2 phút); lỗi ghi dưới 0,01%; mỗi SLO có bảng điều khiển và cảnh báo.
- **Bảng điều khiển ba tầng**: cluster (trạng thái), broker (tài nguyên và thời gian request), ứng dụng (lag theo group, lỗi producer); liên kết từ cảnh báo tới đúng bảng.
- **Runbook** cho mỗi cảnh báo trang trực: lag vượt SLO, consumer kẹt, under-min-ISR, offline, đĩa 85%, controller mất đa số; mỗi runbook bắt đầu bằng các lệnh chẩn đoán đã chuẩn bị sẵn.
- **Xem lại dung lượng hằng quý** và trước mọi sự kiện lớn: tính theo mục 4.5, có tính kịch bản mất một AZ.
- **Quy tắc tên `client.id`** theo service và mục đích; quota mặc định; danh sách client được phép vượt.
- **Kiểm tra cấu hình hằng ngày**: RF, `min.insync.replicas`, unclean election, throttle còn sót, partition lệch AZ, topic không có chủ sở hữu.
- **Diễn tập**: mất broker, mất AZ, đĩa chậm, controller mất, mỗi quý một lần trên staging; nâng cấp thử trên staging trước production ít nhất một tuần.
- **Quản lý thay đổi**: tăng partition, đổi retention, reassign, nâng cấp đều có phiếu thay đổi, khung giờ, người duyệt và kế hoạch quay lại.

## 8. Góc phỏng vấn

:::interview "Consumer lag tăng đột biến trong production: điều tra và xử lý thế nào?"
Trước hết đọc lag theo thời gian và so với SLO của group, rồi trả lời theo thứ tự: lag đều hay tập trung vài partition (đều là vấn đề chung, tập trung là key nóng, poison message hay consumer kẹt); tải ghi vào có tăng không; group có đủ thành viên và có rebalance liên tục không (`--describe --members`, `rebalance-rate`, log poll timeout); consumer có lỗi, retry, DLT không; thời gian xử lý mỗi record tăng ở phụ thuộc nào (trace, metric database); broker có chậm không (`TotalTimeMs` FetchConsumer); có transaction treo không (lag đứng yên với `read_committed`). Xử lý theo nguyên nhân: sửa phụ thuộc, ghi theo lô, thêm consumer nếu còn partition, song song theo key, bỏ qua poison message vào DLT; không tăng partition như phản xạ.
:::

:::interview "Tuning thông lượng và độ trễ đầu cuối; chọn số partition và ước lượng dung lượng cluster thế nào?"
Độ trễ đầu cuối gồm chờ ở producer (`linger.ms`, batch), broker (ghi, chờ follower với `acks=all`), fetch (`fetch.min.bytes`, `fetch.max.wait.ms`), chờ trong lô và xử lý ở consumer; phần lớn thường là lag và xử lý. Thông lượng: batch và nén ở producer, lô fetch lớn và listener theo lô ở consumer, và quan trọng nhất là ghi đích theo lô. Đo bằng perf test và metric trước khi chỉnh. Số partition: không ít hơn số consumer cần cho group đông nhất và thông lượng mục tiêu chia cho thông lượng mỗi partition đo được, dư cho 1–2 năm, không quá nhiều. Dung lượng: mạng vào ≈ ghi × RF / số broker, mạng ra ≈ (ghi × số group + ghi × (RF−1)) / số broker, đĩa = ghi sau nén × retention × RF cộng dư, RAM cho page cache, CPU thêm cho TLS; thiết kế dưới 60% để chịu mất một broker hoặc một AZ.
:::

:::interview "Cần giám sát metric nào cho Kafka cluster và consumer? Đặt cảnh báo ra sao?"
Cluster: `ActiveControllerCount` tổng bằng 1, `OfflinePartitionsCount`, `UnderMinIsrPartitionCount` (trang trực ngay), `UnderReplicatedPartitions` kéo dài. Broker: `RequestHandlerAvgIdlePercent` và `NetworkProcessorAvgIdlePercent`, `TotalTimeMs` p99 theo loại request kèm phân rã queue, local, remote; `IsrShrinksPerSec`; đĩa, GC, mạng. Producer: tỉ lệ lỗi, retry, độ trễ request, bộ đệm còn trống. Consumer: time lag theo group và partition, offset có tiến không, tỉ lệ rebalance. Cảnh báo theo triệu chứng và SLO (time lag theo group, lỗi ghi, consumer không tiến) và trạng thái nguy hiểm (under-min-ISR, offline, đĩa 85%); phần còn lại để trên bảng điều khiển.
:::

## Key takeaways

- Đọc lag theo thời gian, theo xu hướng và theo phân bố partition; cảnh báo theo SLO từng group và khi offset không tiến.
- Độ trễ đầu cuối gồm ba hàng đợi: producer, log (lag), consumer; phần lớn thường là lag và xử lý.
- Đòn bẩy thông lượng lớn nhất thường là ghi đích theo lô; tham số Kafka phục vụ việc đó.
- Đọc `TotalTimeMs` theo phần queue, local, remote để biết broker chậm vì thread, đĩa hay follower.
- Dung lượng tính theo mạng vào/ra, đĩa, page cache, có dư cho mất một broker hoặc AZ.
- Thay đổi cluster chậm có chủ đích: throttle khi reassign, cuốn chiếu theo điều kiện, nâng `metadata.version` sau cửa sổ ổn định.
