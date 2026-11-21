---
id: art-kafka-replication-isr
slug: kafka-replication-isr
title: "Replication trong Kafka: ISR, high watermark, leader epoch và KRaft"
summary: "Kafka sao chép partition thế nào: leader và follower, LEO và high watermark, ISR co giãn, chọn leader, leader epoch và cắt log, unclean leader election, rack awareness, controller quorum KRaft thay ZooKeeper."
topic: kafka
subtopic: "Nâng cao"
level: advanced
readTimeMin: 32
tags: [kafka, replication, isr, high-watermark, leader-epoch, unclean-leader-election, kraft]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-24, q-kafka-25]
relatedArticles: [kafka-fundamentals, kafka-producer-reliability, kafka-storage-retention, kafka-operations-tuning, kafka-production-incidents, system-design-consensus-leader-election]
---

Mọi lời hứa về độ bền của Kafka (`acks=all` không mất dữ liệu, consumer không đọc được thứ sau này biến mất, chịu được mất một broker) đều dựa trên một giao thức sao chép khá đơn giản: follower kéo dữ liệu từ leader, leader theo dõi ai đang theo kịp. Sự đơn giản đó có những góc cạnh mà chỉ lộ ra trong sự cố: high watermark trễ một nhịp, ISR co lại âm thầm trước khi broker chết, follower phải cắt bỏ dữ liệu khi quay lại, controller phải quyết định giữa mất dữ liệu và ngừng phục vụ. Bài này đi qua giao thức đó từ đầu tới cuối, cùng tầng điều khiển KRaft đã thay hoàn toàn ZooKeeper từ Kafka 4.0.

## 1. Tổng quan: replication trong Kafka là gì và tại sao cần

Mục này trả lời: Kafka sao chép cái gì, ai quyết định ai là leader, và những cấu hình nào thực sự quyết định dữ liệu có sống sót qua sự cố hay không.

### 1.1 Vấn đề cần giải quyết

Cluster production của **ShopNow** có 6 broker trải trên 3 vùng sẵn sàng (AZ). Những câu hỏi đội nền tảng phải trả lời được:

- Một broker chết lúc cao điểm: bao lâu thì partition có leader mới, dữ liệu nào có thể mất?
- Cả một AZ mất mạng: topic nào còn ghi được, topic nào chỉ đọc được, topic nào không dùng được?
- Broker chết rồi sống lại sau 10 phút với dữ liệu cũ trên đĩa: nó hoà nhập lại thế nào mà không làm lệch dữ liệu?
- Có nên bật "unclean leader election" để topic không bao giờ offline?
- Chuyển từ ZooKeeper sang KRaft thay đổi gì cho vận hành?

### 1.2 Replication trong Kafka là gì

Mỗi partition có `replication.factor` bản sao (**replica**) trên các broker khác nhau. Một replica là **leader**: nhận mọi lượt ghi, mặc định phục vụ mọi lượt đọc. Các replica khác là **follower**: liên tục gửi yêu cầu `Fetch` tới leader, giống hệt một consumer, và nối dữ liệu nhận được vào log của mình. Leader theo dõi follower nào đang theo kịp; tập đó là **ISR** (in-sync replicas). Một record được coi là **committed** khi mọi replica trong ISR đã có nó; chỉ khi đó consumer mới được đọc. Khi leader chết, **controller** chọn leader mới trong ISR.

Hình dung một biên bản họp được chép tay song song bởi ba thư ký. Thư ký chính (leader) ghi trực tiếp; hai người phụ (follower) chép theo từ bản chính. Chủ toạ chỉ công bố một quyết định (cho consumer đọc) khi cả ba bản đã có. Thư ký nào chép quá chậm bị đánh dấu "không theo kịp" (rời ISR) để không làm cả phòng chờ. Thư ký chính ngất, chủ toạ (controller) chỉ định một người trong số những người theo kịp lên thay, và người tụt lại khi quay về phải xoá phần mình tự ghi khác bản chính.

### 1.3 Dùng để làm gì

- **Độ bền**: dữ liệu đã committed sống sót khi mất tới `RF − 1` broker (với điều kiện ISR đủ lớn lúc ghi).
- **Sẵn sàng**: partition tiếp tục phục vụ khi leader chết, sau một lần chọn leader thường dưới vài giây.
- **Bảo trì không gián đoạn**: khởi động lại cuốn chiếu từng broker để nâng cấp.
- **Đọc gần**: consumer đọc từ follower cùng AZ để giảm chi phí và độ trễ mạng liên vùng.

### 1.4 Khi nào cần đào sâu

Lập trình viên ứng dụng cần biết đủ để chọn `acks` và hiểu `min.insync.replicas` (bài [Producer không mất message](kafka-producer-reliability)). Cần đào sâu khi bạn sở hữu cluster, thiết kế triển khai đa AZ, điều tra mất dữ liệu, hoặc phỏng vấn Senior (câu về ISR, high watermark và unclean election rất hay gặp).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Producer không mất message](kafka-producer-reliability), [Lưu trữ, retention và compaction](kafka-storage-retention).

- **Mục 2**: thuật ngữ và mô hình tư duy.
- **Mục 3**: phân bổ replica; LEO, high watermark và giao thức fetch; ISR; chọn leader; leader epoch và cắt log; unclean leader election; rack awareness và đọc từ follower; KRaft.
- **Mục 4**: đọc trạng thái replica, cấu hình đa AZ, khởi động lại cuốn chiếu, đọc từ follower, cluster KRaft, tăng RF, diễn tập sự cố, chuyển từ ZooKeeper.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Replica** | Một bản sao của partition trên một broker | — |
| **Assigned replicas** | Danh sách broker giữ replica, thứ tự có ý nghĩa | `Replicas: 2,3,1` |
| **Preferred leader** | Replica đầu tiên trong danh sách | Broker 2 ở ví dụ trên |
| **LEO** (log end offset) | Offset kế tiếp sẽ ghi trên một replica | — |
| **High watermark (HW)** | Offset tới đó dữ liệu đã có trên mọi replica ISR; consumer chỉ đọc dưới HW | — |
| **ISR** | Replica theo kịp leader | — |
| **`replica.lag.time.max.ms`** | Follower không bắt kịp trong khoảng này bị loại khỏi ISR | 30.000 (từ 2.5) |
| **Leader epoch** | Số thế hệ leader của partition, tăng mỗi lần đổi leader | — |
| **Unclean leader election** | Cho replica ngoài ISR làm leader | `false` |
| **Controller** | Thành phần quản lý metadata, chọn leader | KRaft quorum |
| **`broker.rack`** | Nhãn vị trí (AZ) của broker | — |

**Mô hình tư duy:** có hai con trỏ trên mỗi partition. **LEO** là "đã ghi tới đâu" (riêng từng replica); **HW** là "đã an toàn tới đâu" (bằng LEO nhỏ nhất trong ISR). Mọi thứ giữa HW và LEO của leader là vùng **chưa chắc chắn**: có thể mất khi đổi leader, nên consumer không được thấy nó và producer `acks=all` chưa được ack. Gần như mọi câu hỏi về replication trả lời được bằng cách hỏi "lúc đó HW ở đâu, ISR gồm ai".

## 3. Cơ chế hoạt động

Mục này đi theo một partition qua các trạng thái: bình thường, follower tụt lại, leader chết, replica cũ quay lại; rồi tới tầng điều khiển KRaft.

### 3.1 Phân bổ replica

Khi tạo topic, controller chọn broker cho từng replica:

1. Rải leader đều giữa các broker (partition 0 leader ở broker 1, partition 1 ở broker 2…).
2. Các follower đặt ở broker kế tiếp theo vòng, có độ lệch để tránh mọi partition có cùng cặp follower.
3. Nếu broker có `broker.rack`, Kafka đặt các replica của một partition vào **các rack khác nhau** khi có thể.
4. Danh sách replica được lưu theo thứ tự; replica đầu là **preferred leader**.

Hệ quả thực tế: phân bổ được tính lúc tạo topic và không tự đổi khi thêm broker. Broker mới thêm vào không nhận replica nào cho tới khi bạn chạy cân bằng lại (`kafka-reassign-partitions.sh` hoặc công cụ như Cruise Control).

### 3.2 LEO, high watermark và giao thức fetch

Một vòng ghi và sao chép:

1. Leader nhận batch, nối vào log, tăng **LEO của leader**.
2. Mỗi follower gửi `Fetch(fetchOffset = LEO của follower)`. Con số này cho leader biết follower **đã có** mọi thứ trước `fetchOffset`.
3. Leader cập nhật LEO đã biết của follower đó, rồi tính **HW = min(LEO của mọi replica trong ISR)**. Nếu HW tăng, các producer `acks=all` đang chờ những offset dưới HW được ack.
4. Leader trả dữ liệu mới cho follower kèm **HW hiện tại**.
5. Follower nối dữ liệu, cập nhật LEO của mình, và cập nhật HW cục bộ bằng min(HW leader gửi, LEO của mình).
6. Consumer gửi `Fetch` tới leader chỉ nhận được record **dưới HW**.

Chú ý bước 4–5: HW của follower **trễ một vòng fetch** so với leader. Điều này vô hại trong lúc bình thường, nhưng từng là nguồn mất dữ liệu khi follower dùng HW để quyết định cắt log sau khi khởi động lại; leader epoch (mục 3.5) giải quyết điều đó.

Follower fetch dạng "long poll": nếu không có dữ liệu mới, leader giữ yêu cầu tới `replica.fetch.wait.max.ms` (500 ms), nên follower gần như theo kịp tức thì khi có ghi mới.

```flow
title: Ghi acks=all: follower fetch, high watermark tăng, consumer mới thấy record
actors: order-service, Leader broker 2, Follower broker 3, search-indexer
order-service -> Leader broker 2: batch offset 900 đến 909, acks=all | LEO leader = 910, HW vẫn 900.
search-indexer -> Leader broker 2: Fetch từ 900
Leader broker 2 --> search-indexer: không có gì: record 900–909 nằm trên HW | Consumer không được đọc dữ liệu chưa an toàn.
Follower broker 3 -> Leader broker 2: Fetch(fetchOffset = 900)
Leader broker 2 --> Follower broker 3: record 900–909, HW = 900
Follower broker 3 -> Follower broker 3: nối vào log, LEO follower = 910
Follower broker 3 -> Leader broker 2: Fetch(fetchOffset = 910) | Ngầm báo: đã có tới 909.
Leader broker 2 -> Leader broker 2: HW = min(910, 910) = 910 | Giả sử ISR chỉ gồm 2 và 3 để sơ đồ gọn.
Leader broker 2 --> order-service: ack offset 900–909
search-indexer -> Leader broker 2: Fetch từ 900
Leader broker 2 --> search-indexer: record 900–909 | Giờ consumer mới thấy.
note Follower broker 3: HW của follower chỉ thành 910 ở phản hồi fetch kế tiếp: trễ một vòng
```

Hệ quả thực tế: độ trễ đầu cuối của `acks=all` gồm ít nhất một vòng fetch của follower chậm nhất trong ISR; một follower có đĩa chậm làm chậm mọi producer và mọi consumer của partition đó, cho tới khi nó bị loại khỏi ISR.

### 3.3 ISR co và giãn

Leader quyết định thành viên ISR (và báo controller để lưu vào metadata):

1. Mỗi follower có thời điểm "bắt kịp gần nhất": lần cuối LEO của nó bằng LEO của leader.
2. Nếu đã quá `replica.lag.time.max.ms` (30 giây) kể từ lần bắt kịp gần nhất, leader **loại** follower khỏi ISR (ISR shrink). Nguyên nhân thường gặp: broker follower chết, đĩa chậm, mạng nghẽn, GC dừng lâu, follower đang sao chép lại khối lượng lớn sau khi khởi động.
3. Follower ngoài ISR vẫn tiếp tục fetch. Khi LEO của nó đạt tới HW của leader, leader **đưa nó trở lại** ISR (ISR expand).
4. ISR co làm HW có thể tăng nhanh hơn (ít replica phải chờ), nên producer `acks=all` không bị một follower chậm giữ lại mãi: đây là thiết kế cố ý đổi độ bền lấy sẵn sàng, và `min.insync.replicas` là cái sàn chặn việc đổi đó đi quá xa.

Trước Kafka 2.5, mặc định là 10 giây và còn có tiêu chí theo số message tụt lại (đã bỏ từ 0.9). Hai trạng thái cần theo dõi:

- **Under-replicated**: ISR nhỏ hơn số replica được giao. Bình thường trong lúc khởi động lại broker; kéo dài là có vấn đề.
- **Under-min-ISR**: ISR nhỏ hơn `min.insync.replicas`. Producer `acks=all` bị từ chối; topic thực chất chỉ đọc.

### 3.4 Chọn leader

Khi leader của partition không còn (broker chết, broker tắt, mất kết nối với controller):

1. Controller phát hiện: broker ngừng gửi heartbeat tới controller trong `broker.session.timeout.ms` (KRaft, mặc định 9 giây), hoặc broker chủ động báo tắt.
2. Với mỗi partition mà broker đó làm leader, controller chọn leader mới: replica **đầu tiên trong danh sách được giao** vừa còn sống vừa nằm trong ISR.
3. Controller tăng **leader epoch**, ghi thay đổi vào metadata; các broker nhận metadata mới, broker được chọn bắt đầu làm leader, các follower chuyển sang fetch từ nó.
4. Client nhận lỗi `NOT_LEADER_OR_FOLLOWER` hoặc mất kết nối, làm mới metadata, chuyển sang leader mới. Producer retry, consumer fetch lại.
5. Nếu không replica nào trong ISR còn sống: partition **offline** (không có leader) cho tới khi một replica ISR quay lại, trừ khi bật unclean election (mục 3.6).

**Tắt có kiểm soát** (controlled shutdown, mặc định bật): khi broker nhận lệnh tắt, nó yêu cầu controller chuyển leader của mọi partition nó đang giữ sang replica khác **trước** khi dừng. Client chỉ thấy một lần chuyển leader gọn gàng thay vì chờ phát hiện chết.

**Preferred leader**: sau khi broker quay lại, leader không tự trở về nó. Với `auto.leader.rebalance.enable=true` (mặc định), controller kiểm tra mỗi `leader.imbalance.check.interval.seconds` (300 giây) và chuyển leader về preferred replica khi tỉ lệ lệch của một broker vượt `leader.imbalance.per.broker.percentage` (10%). Có thể kích hoạt bằng tay qua `kafka-leader-election.sh --election-type preferred`.

### 3.5 Leader epoch và cắt log

Khi một replica từng là leader (hoặc follower) quay lại sau sự cố, log của nó có thể có những record **không có** ở leader hiện tại: record nằm trên HW lúc nó chết, chưa từng được commit. Nó phải cắt bỏ phần đó để khớp với leader mới.

Trước KIP-101, replica cắt log về HW cục bộ của nó. Vì HW của follower trễ một vòng (mục 3.2), cách này có thể cắt mất record **đã committed**, hoặc để hai replica có dữ liệu khác nhau ở cùng offset. Từ Kafka 0.11, Kafka dùng **leader epoch**:

1. Mỗi replica lưu file `leader-epoch-checkpoint`: danh sách cặp (epoch, offset bắt đầu của epoch đó).
2. Khi trở thành follower, replica gửi `OffsetsForLeaderEpoch(epoch cuối cùng mà nó biết)` tới leader hiện tại.
3. Leader trả về offset **kết thúc** của epoch đó theo log của leader (offset bắt đầu của epoch kế tiếp).
4. Follower cắt log về offset đó (không phải về HW), rồi fetch tiếp bình thường.
5. Từ Kafka 2.1 (KIP-320), consumer cũng gửi kèm leader epoch khi fetch; nếu leader thấy log của consumer đã đi theo một nhánh bị cắt, consumer được báo để tự xác định lại vị trí.

```flow
title: Leader chết, chọn leader mới từ ISR, replica cũ quay lại và cắt log theo leader epoch
actors: Broker 1 (leader epoch 5), Controller, Broker 2, Broker 3
Broker 1 (leader epoch 5) -> Broker 1 (leader epoch 5): nhận batch offset 500–504, LEO 505, HW 500 | 500–504 chưa sao chép sang ai: chưa committed.
Broker 1 (leader epoch 5) -x Controller: mất điện, ngừng heartbeat
Controller -> Controller: hết broker.session.timeout.ms; ISR còn {2, 3}
Controller -> Broker 2: làm leader, epoch 6, bắt đầu ở offset 500 | Broker 2 có log tới 499.
Broker 3 -> Broker 2: fetch từ leader mới
note Broker 2: producer retry 500–504 tới broker 2 (không ack nên producer chưa coi là xong); ghi ở offset 500–504 với nội dung mới
Broker 1 (leader epoch 5) -> Broker 2: quay lại, OffsetsForLeaderEpoch(epoch 5)
Broker 2 --> Broker 1 (leader epoch 5): epoch 5 kết thúc ở offset 500
Broker 1 (leader epoch 5) -> Broker 1 (leader epoch 5): cắt log về 500, bỏ 500–504 cũ | Phần chưa committed bị bỏ, không lệch dữ liệu.
Broker 1 (leader epoch 5) -> Broker 2: fetch từ 500, bắt kịp, vào lại ISR
```

Hệ quả thực tế: dữ liệu bị cắt là dữ liệu **chưa từng committed**, nên producer `acks=all` chưa được ack cho chúng và sẽ gửi lại. Với `acks=1`, producer đã được ack cho chúng: đó chính là kịch bản mất dữ liệu của `acks=1`.

### 3.6 Unclean leader election

Khi mọi replica trong ISR đều chết, controller có hai lựa chọn:

- **Chờ** (`unclean.leader.election.enable=false`, mặc định từ 0.11): partition offline tới khi một replica ISR quay lại. Không mất dữ liệu committed, mất sẵn sàng.
- **Chọn replica ngoài ISR** (`true`): partition có leader ngay, nhưng leader mới thiếu những record mà nó chưa sao chép; các record committed đó **mất vĩnh viễn**, và khi replica ISR cũ quay lại, nó bị cắt log theo leader mới (cắt bỏ cả dữ liệu đúng). Consumer có offset lớn hơn LEO mới gặp offset ngoài khoảng.

Kịch bản điển hình: ISR co dần còn mỗi leader (follower chậm), rồi leader chết. Không có `min.insync.replicas ≥ 2`, những record cuối chỉ nằm trên leader; với unclean election tắt, partition offline; với unclean election bật, dữ liệu mất.

Có thể bật unclean election cho từng topic khi sẵn sàng quan trọng hơn dữ liệu (log ứng dụng, metric), và kích hoạt thủ công một lần cho partition đang offline bằng `kafka-leader-election.sh --election-type unclean` khi chấp nhận mất dữ liệu để khôi phục dịch vụ.

### 3.7 Rack awareness và đọc từ follower

Với `broker.rack` đặt theo AZ:

1. **Đặt replica**: các replica của một partition nằm ở các AZ khác nhau. Mất một AZ, mỗi partition còn ít nhất `RF − 1` replica (nếu RF = 3 trên 3 AZ).
2. **Đọc từ follower** (KIP-392, Kafka 2.4): đặt `replica.selector.class=org.apache.kafka.common.replica.RackAwareReplicaSelector` ở broker và `client.rack=<AZ>` ở consumer. Leader trả lời fetch đầu tiên bằng cách chỉ cho consumer replica gần nhất; consumer đọc từ follower cùng AZ.

Đọc từ follower giảm lưu lượng liên AZ (thường bị tính phí trên cloud), nhưng follower chỉ phục vụ dữ liệu tới HW **của nó**, trễ hơn leader một chút: độ trễ đầu cuối tăng thêm vài trăm mili giây.

Hệ quả thực tế: trên cloud, chi phí truyền dữ liệu liên AZ giữa producer, leader, follower và consumer có thể vượt chi phí máy chủ; rack awareness và follower fetching là hai cấu hình đầu tiên để giảm.

### 3.8 KRaft: tầng điều khiển không cần ZooKeeper

Trước đây metadata (topic, partition, leader, ISR, cấu hình, ACL) nằm trong ZooKeeper, một broker được bầu làm controller và đọc/ghi ZooKeeper. KRaft (KIP-500) thay bằng:

1. Một nhóm **controller** (thường 3 hoặc 5 nút, `process.roles=controller`) tạo thành một quorum đồng thuận dựa trên Raft. Một controller là **active**; các controller khác là bản sao nóng.
2. Mọi thay đổi metadata là một record ghi vào **metadata log** (topic nội bộ `__cluster_metadata`), được quorum sao chép và commit theo đa số.
3. **Broker** fetch metadata log từ controller (giống follower fetch dữ liệu), áp dụng vào bộ nhớ, định kỳ chụp snapshot. Broker biết thay đổi theo luồng sự kiện thay vì được đẩy toàn bộ trạng thái.
4. Broker gửi heartbeat tới active controller; quá `broker.session.timeout.ms` (9 giây) thì bị **fence**: controller chuyển leader của nó đi.
5. Khi active controller chết, quorum bầu controller mới trong vài giây; controller mới đã có sẵn metadata trong bộ nhớ, không phải nạp lại từ ZooKeeper như trước.

Lợi ích: failover controller nhanh hơn nhiều, một hệ thống thay vì hai, giới hạn số partition mỗi cluster cao hơn, khởi động lại cluster lớn nhanh hơn. Kafka 3.3 đánh dấu KRaft sẵn sàng production; 3.9 hỗ trợ thay đổi thành viên quorum động (KIP-853); **Kafka 4.0 bỏ ZooKeeper**: cluster ZooKeeper phải chuyển sang KRaft trên một bản 3.x (3.9 là cầu nối được khuyến nghị) trước khi nâng lên 4.0.

Quorum cần đa số: 3 controller chịu được mất 1, 5 chịu được mất 2. Số chẵn không thêm khả năng chịu lỗi. Mất đa số controller: cluster vẫn phục vụ đọc ghi với leader hiện tại, nhưng không thể đổi leader, tạo topic, hay fence broker chết.

## 4. Sử dụng trong thực tế

### 4.1 Đọc trạng thái replica

```bash
# Partition có ISR nhỏ hơn số replica
kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --under-replicated-partitions

# Partition có ISR nhỏ hơn min.insync.replicas: producer acks=all đang bị từ chối
kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --under-min-isr-partitions

# Partition không có leader: không đọc, không ghi được
kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --unavailable-partitions
```

```text
Topic: payment-events  Partition: 4  Leader: 2  Replicas: 1,2,3  Isr: 2,3
```

Đọc: preferred leader là broker 1 nhưng leader hiện là 2 (broker 1 từng chết hoặc khởi động lại); broker 1 chưa vào lại ISR. Nếu dòng này tồn tại hơn vài phút sau khi broker 1 đã chạy, xem log broker 1 (đang sao chép lại? lỗi đĩa?) và metric `ReplicaFetcherManager MaxLag`.

Ba lệnh này là phần đầu tiên của mọi runbook sự cố Kafka ở ShopNow; một cluster khoẻ trả về rỗng cho cả ba.

### 4.2 Cấu hình độ bền cho cluster đa AZ

`server.properties` cho mỗi broker (6 broker, 2 broker mỗi AZ):

```properties
broker.rack=ap-southeast-1a                       # đổi theo AZ của từng broker
default.replication.factor=3
min.insync.replicas=2
unclean.leader.election.enable=false
replica.lag.time.max.ms=30000
offsets.topic.replication.factor=3
transaction.state.log.replication.factor=3
transaction.state.log.min.isr=2
auto.leader.rebalance.enable=true
replica.selector.class=org.apache.kafka.common.replica.RackAwareReplicaSelector
```

Từng quyết định:

- RF 3 trên 3 AZ, `min.insync.replicas` 2: mất một AZ vẫn ghi được (2 replica ở 2 AZ còn lại). Mất hai AZ: chỉ đọc, không mất dữ liệu committed.
- Topic nội bộ `__consumer_offsets` và `__transaction_state` cũng phải RF 3; mặc định của chúng là 3, nhưng cluster từng chạy thử một broker có thể đã tạo chúng với RF 1, và giá trị đó không tự sửa.
- `replica.lag.time.max.ms` giữ mặc định 30 giây: thấp hơn làm ISR co giãn liên tục vì GC hay mạng chập chờn; cao hơn làm producer `acks=all` chờ follower chậm lâu hơn trước khi nó bị loại.

Kiểm chứng: `kafka-topics.sh --describe --topic payment-events` và đối chiếu ba broker trong `Replicas` thuộc ba AZ khác nhau (theo bảng broker → AZ).

### 4.3 Khởi động lại cuốn chiếu an toàn

Quy trình nâng cấp hoặc thay cấu hình broker:

```bash
for b in 1 2 3 4 5 6; do
  # 1. Chỉ bắt đầu khi cluster khoẻ hoàn toàn
  until [ -z "$(kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --under-replicated-partitions)" ]; do
    echo "chờ hết under-replicated trước broker $b"; sleep 30
  done
  # 2. Tắt có kiểm soát: leader được chuyển đi trước khi dừng
  ssh kafka-$b 'sudo systemctl restart kafka'
  # 3. Chờ broker đăng ký lại và bắt kịp (vòng lặp ở bước 1 của lượt sau)
done
```

Điểm quyết định:

- **Không** khởi động broker kế tiếp khi còn partition under-replicated: broker đang khởi động lại có thể là replica duy nhất ngoài leader của một số partition; tắt thêm broker có replica cùng partition đẩy ISR xuống dưới `min.insync.replicas`.
- Thời gian ân hạn khi tắt đủ dài để controlled shutdown chuyển hết leader (vài chục giây với vài nghìn partition); systemd hoặc Kubernetes `SIGKILL` sớm biến tắt có kiểm soát thành chết đột ngột.
- Sau khi xong, chạy `kafka-leader-election.sh --bootstrap-server kafka-1:9092 --election-type preferred --all-topic-partitions` nếu không muốn chờ cân bằng leader tự động.

Trên Kubernetes với Strimzi, operator làm đúng quy trình này (kiểm tra under-replicated trước mỗi pod).

### 4.4 Đọc từ follower để giảm chi phí liên AZ

Mỗi pod `analytics` biết AZ của nó qua nhãn node; đưa vào `client.rack`:

```yaml
env:
  - name: NODE_ZONE
    valueFrom:
      fieldRef:
        fieldPath: metadata.labels['topology.kubernetes.io/zone']   # cần downward API cho nhãn node qua initContainer hoặc webhook
```

```yaml
spring:
  kafka:
    consumer:
      properties:
        client.rack: ${NODE_ZONE}
```

(Downward API không đọc trực tiếp nhãn node; ShopNow dùng một initContainer đọc nhãn qua Kubernetes API và ghi vào file môi trường. Cách lấy AZ tuỳ nền tảng.)

Kiểm chứng: metric lưu lượng mạng liên AZ của nhóm node analytics giảm; metric `kafka.server:type=FetcherLagMetrics` không đổi; độ trễ đầu cuối của analytics tăng vài trăm mili giây, chấp nhận được. Không bật cho consumer cần độ trễ thấp nhất (`payment` → `order`).

### 4.5 Cluster KRaft: controller tách riêng

Production ShopNow chạy 3 controller riêng (không kiêm broker) và 6 broker:

```properties
# controller-1.properties
process.roles=controller
node.id=101
controller.quorum.bootstrap.servers=ctrl-1:9093,ctrl-2:9093,ctrl-3:9093
listeners=CONTROLLER://:9093
controller.listener.names=CONTROLLER
log.dirs=/var/lib/kafka/metadata
```

```properties
# broker-1.properties
process.roles=broker
node.id=1
controller.quorum.bootstrap.servers=ctrl-1:9093,ctrl-2:9093,ctrl-3:9093
controller.listener.names=CONTROLLER
listeners=PLAINTEXT://:9092
broker.rack=ap-southeast-1a
```

Định dạng thư mục lưu trữ trước khi chạy lần đầu (mỗi nút):

```bash
kafka-storage.sh format --config controller-1.properties --cluster-id "$CLUSTER_ID" \
  --initial-controllers "101@ctrl-1:9093:<directory-id-1>,102@ctrl-2:9093:<directory-id-2>,103@ctrl-3:9093:<directory-id-3>"
```

Kiểm tra quorum:

```bash
kafka-metadata-quorum.sh --bootstrap-server kafka-1:9092 describe --status
kafka-metadata-quorum.sh --bootstrap-server kafka-1:9092 describe --replication
```

Điểm quyết định: controller tách khỏi broker để tải dữ liệu nặng không làm chậm metadata; 3 controller ở 3 AZ chịu được mất một AZ. `--replication` cho thấy độ trễ metadata của từng broker (`Lag`); broker tụt metadata lâu sẽ có thông tin leader cũ. Cú pháp `--initial-controllers` dành cho quorum động (Kafka 3.9+); cluster cũ dùng `controller.quorum.voters` cố định.

### 4.6 Tăng replication factor của topic đã có

Topic `coupon-events` được tạo sớm với RF 1. Tăng lên 3 bằng reassign:

```bash
cat > rf3.json <<'JSON'
{"version":1,"partitions":[
  {"topic":"coupon-events","partition":0,"replicas":[1,3,5]},
  {"topic":"coupon-events","partition":1,"replicas":[2,4,6]},
  {"topic":"coupon-events","partition":2,"replicas":[3,5,1]}
]}
JSON
kafka-reassign-partitions.sh --bootstrap-server kafka-1:9092 \
  --reassignment-json-file rf3.json --execute --throttle 50000000
kafka-reassign-partitions.sh --bootstrap-server kafka-1:9092 \
  --reassignment-json-file rf3.json --verify
```

Điểm quyết định: chọn ba broker ở ba AZ khác nhau cho mỗi partition; giữ broker hiện tại đứng đầu để leader không đổi; `--throttle 50000000` (50 MB/giây) giới hạn băng thông sao chép để không làm nghẽn lưu lượng production; chạy `--verify` tới khi hoàn tất (lệnh này cũng gỡ throttle). Sau đó đặt `min.insync.replicas=2` cho topic.

### 4.7 Diễn tập sự cố

Mỗi quý ShopNow diễn tập trên staging (cùng cấu hình với production), ghi lại thời gian và kết quả:

| Kịch bản | Thao tác | Kỳ vọng |
|---|---|---|
| Mất một broker | `kill -9` broker giữ nhiều leader | Leader mới trong < 15 giây, producer retry thành công, không mất record (đối soát số đếm) |
| Mất một AZ | Chặn mạng 2 broker cùng AZ | Mọi topic RF 3 vẫn ghi được, under-replicated tăng, không offline |
| Mất 2 AZ | Chặn 4 broker | Topic `min.insync.replicas=2` bị từ chối ghi (`NotEnoughReplicas`), đọc vẫn được, không mất dữ liệu |
| Mất active controller | Dừng controller active | Controller mới trong vài giây, không ảnh hưởng đọc ghi |
| Đĩa chậm | Giới hạn IO một broker | ISR shrink sau ~30 giây, độ trễ producer tăng rồi giảm |

Đối soát "không mất record": producer kiểm thử ghi số thứ tự tăng dần với `acks=all`, chỉ ghi nhận số đã được ack; consumer kiểm thử đọc lại và tìm khoảng trống.

### 4.8 Chuyển từ ZooKeeper sang KRaft

Cluster cũ của ShopNow chạy ZooKeeper trên Kafka 3.6. Lộ trình:

1. Nâng broker lên 3.9 (vẫn ZooKeeper).
2. Triển khai quorum controller KRaft ở chế độ chuyển đổi (`zookeeper.metadata.migration.enable=true` trên controller), controller sao chép metadata từ ZooKeeper.
3. Khởi động lại cuốn chiếu broker với cấu hình chuyển đổi để chúng nói chuyện với controller KRaft; metadata được ghi kép.
4. Khởi động lại cuốn chiếu broker ở chế độ KRaft thuần, rồi bỏ cấu hình chuyển đổi ở controller, tắt ZooKeeper.
5. Chỉ sau đó mới nâng lên Kafka 4.x.

Mỗi bước có điểm quay lại cho tới khi tắt ZooKeeper; sau bước 4 không quay lại được. Làm trọn quy trình trên staging với dữ liệu thật trước, theo tài liệu chuyển đổi của đúng phiên bản.

### 4.9 Cảnh báo và tìm broker làm ISR co

Metric JMX của broker được xuất qua JMX exporter sang Prometheus. Tên metric sau khi xuất phụ thuộc quy tắc của exporter; ví dụ dưới dùng quy tắc phổ biến của Strimzi (rút gọn):

```yaml
groups:
  - name: kafka-replication
    rules:
      - alert: KafkaUnderMinIsr
        expr: sum(kafka_cluster_partition_underminisr) > 0
        for: 1m
        labels: { severity: page }
        annotations:
          summary: "Có partition dưới min.insync.replicas: producer acks=all đang bị từ chối"
      - alert: KafkaOfflinePartitions
        expr: max(kafka_controller_kafkacontroller_offlinepartitionscount) > 0
        for: 0m
        labels: { severity: page }
      - alert: KafkaUnderReplicatedLong
        expr: sum by (instance) (kafka_server_replicamanager_underreplicatedpartitions) > 0
        for: 10m
        labels: { severity: ticket }
      - alert: KafkaIsrFlapping
        expr: sum by (instance) (rate(kafka_server_replicamanager_isrshrinks_total[15m])) > 0.05
        for: 15m
        labels: { severity: ticket }
```

Điểm quyết định:

- Under-min-ISR và offline là **trang trực ngay**: đó là lúc dịch vụ đang hỏng (không ghi được hoặc không đọc được).
- Under-replicated chỉ là phiếu xử lý sau 10 phút: khởi động lại cuốn chiếu tạo ra trạng thái này hằng ngày, cảnh báo sớm hơn chỉ gây nhiễu.
- `IsrShrinks` theo `instance` cho biết **leader nào** đang loại follower, chưa cho biết follower nào có vấn đề.

Để tìm follower gây chuyện, so sánh `Replicas` và `Isr` của mọi partition, đếm broker nào hay vắng mặt:

```bash
kafka-topics.sh --bootstrap-server kafka-1:9092 --describe --under-replicated-partitions \
  | awk '{
      for (i = 1; i <= NF; i++) { if ($i == "Replicas:") r = $(i+1); if ($i == "Isr:") s = $(i+1) }
      n = split(r, rep, ","); split(s, isr, ",")
      for (j = 1; j <= n; j++) { found = 0; for (k in isr) if (isr[k] == rep[j]) found = 1; if (!found) miss[rep[j]]++ }
    } END { for (b in miss) printf "broker %s vắng mặt ở %d partition\n", b, miss[b] }'
```

Kết quả kiểu "broker 5 vắng mặt ở 312 partition" chỉ thẳng vào broker 5: xem độ trễ đĩa (`iostat`, metric `node_disk_io_time_seconds_total`), lỗi mạng, GC pause của broker đó. Nếu vắng mặt rải đều mọi broker, nguyên nhân chung hơn: leader quá tải CPU, băng thông liên AZ bão hoà, hoặc `replica.lag.time.max.ms` bị đặt quá thấp.

Kiểm chứng quy tắc cảnh báo bằng chính bài diễn tập ở mục 4.7: kịch bản "đĩa chậm" phải làm `KafkaIsrFlapping` hoặc `KafkaUnderReplicatedLong` kêu, kịch bản "mất 2 AZ" phải làm `KafkaUnderMinIsr` kêu trong vòng 1–2 phút.

## 5. Bẫy thường gặp và sự cố

### 5.1 ISR co còn leader rồi leader chết

- **Triệu chứng:** sau khi broker 4 chết, partition 7 của `payment-events` offline 25 phút; trước đó 3 giờ, cảnh báo "ISR shrink" kêu liên tục nhưng không ai xử lý.
- **Nguyên nhân gốc:** hai follower trên broker có đĩa xuống cấp tụt khỏi ISR; ISR chỉ còn leader (broker 4); `min.insync.replicas` của topic là 1 nên producer vẫn ghi; leader chết, không replica ISR nào còn sống.
- **Khắc phục ngay:** khôi phục broker 4 (partition trở lại không mất dữ liệu); nếu không khôi phục được, quyết định có chủ đích giữa chờ và unclean election.
- **Phòng ngừa:** `min.insync.replicas=2`; cảnh báo `UnderMinIsrPartitionCount` ở mức trang trực; coi under-replicated kéo dài như sự cố.

### 5.2 Bật unclean election để "không bao giờ offline"

- **Triệu chứng:** sau một sự cố mất điện hai broker, một số consumer báo `OffsetOutOfRange`; đối soát thấy thiếu khoảng 2.000 sự kiện thanh toán trong 40 giây trước sự cố.
- **Nguyên nhân gốc:** `unclean.leader.election.enable=true` ở mức broker; replica tụt hậu được chọn làm leader, các record committed chỉ có trên leader cũ bị mất; khi leader cũ quay lại, log của nó bị cắt theo leader mới.
- **Khắc phục ngay:** đối soát với hệ thống nguồn, phát lại sự kiện thiếu.
- **Phòng ngừa:** tắt unclean election mặc định; chỉ bật theo topic cho dữ liệu chấp nhận mất; dùng lệnh unclean election thủ công khi cần, có ghi nhận quyết định.

### 5.3 Ba replica nằm cùng AZ

- **Triệu chứng:** một AZ mất mạng 15 phút; khoảng 30% partition offline dù RF 3.
- **Nguyên nhân gốc:** broker không đặt `broker.rack`; phân bổ replica không biết AZ, nhiều partition có cả ba replica trong cùng AZ (hoặc hai replica cùng AZ, rơi dưới min ISR).
- **Khắc phục ngay:** chờ AZ phục hồi.
- **Phòng ngừa:** đặt `broker.rack`; reassign các partition hiện có để rải đều AZ (rack awareness chỉ áp dụng cho phân bổ mới); kiểm tra định kỳ bằng script đối chiếu replica với AZ.

### 5.4 Khởi động lại cuốn chiếu quá nhanh

- **Triệu chứng:** trong lúc nâng cấp, producer `payment-service` báo `NOT_ENOUGH_REPLICAS` hàng loạt trong 3 phút; một số partition offline thoáng qua.
- **Nguyên nhân gốc:** script khởi động broker kế tiếp sau một khoảng `sleep 60` cố định, không kiểm tra under-replicated; broker trước chưa bắt kịp sau khi khởi động.
- **Khắc phục ngay:** dừng quy trình, chờ cluster khoẻ.
- **Phòng ngừa:** điều kiện tiếp tục là "không còn under-replicated" (mục 4.3), không phải thời gian.

### 5.5 Quorum controller hai nút hoặc cùng một AZ

- **Triệu chứng:** một controller khởi động lại để vá hệ điều hành, cluster không tạo được topic, broker chết không bị fence, leader không đổi.
- **Nguyên nhân gốc:** quorum 2 controller cần cả 2 để có đa số; hoặc 3 controller cùng AZ và AZ đó gặp sự cố.
- **Khắc phục ngay:** khôi phục controller.
- **Phòng ngừa:** 3 hoặc 5 controller ở các AZ khác nhau; theo dõi `kafka-metadata-quorum.sh describe --status` và metric số voter còn sống.

:::pitfall Coi RF 3 là đủ an toàn
Replication factor chỉ nói có bao nhiêu bản sao được giao, không nói bao nhiêu bản đang theo kịp. Độ bền thật nằm ở ISR lúc ghi, được chặn dưới bởi `min.insync.replicas`, và ở việc các bản sao không chung một điểm lỗi (rack). RF 3 với min ISR 1 và không có rack awareness có thể kém an toàn hơn người ta nghĩ rất nhiều.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cấu hình | Chịu lỗi (vẫn ghi) | Chịu lỗi (không mất committed) | Chi phí |
|---|---|---|---|
| RF 1 | 0 broker | 0 | Thấp nhất; chỉ cho môi trường dev |
| RF 2, min ISR 1 | 1 | 0 khi ISR co còn 1 | Rủi ro, không nên |
| RF 2, min ISR 2 | 0 | 1 | Mất 1 broker là ngừng ghi |
| RF 3, min ISR 2 | 1 | 1 (2 nếu chấp nhận ngừng ghi) | Mặc định production |
| RF 5, min ISR 3 | 2 | 2 | Đĩa và mạng gấp 5; dữ liệu cực quan trọng |

| Lựa chọn | Ưu tiên | Đánh đổi |
|---|---|---|
| Unclean election tắt | Nhất quán, không mất committed | Partition có thể offline |
| Unclean election bật | Sẵn sàng | Mất dữ liệu, log lệch |
| Đọc từ leader | Độ trễ thấp nhất | Lưu lượng liên AZ |
| Đọc từ follower cùng AZ | Chi phí mạng | Độ trễ cao hơn một chút |
| ZooKeeper (≤ 3.x) | Quen thuộc | Hai hệ thống, failover controller chậm; không còn ở 4.0 |
| KRaft | Một hệ thống, failover nhanh, nhiều partition hơn | Cần chuyển đổi có kế hoạch |

## 7. Vận hành production

- **Ba cảnh báo bắt buộc**: `UnderReplicatedPartitions` > 0 kéo dài quá 5 phút (ngoài giờ bảo trì), `UnderMinIsrPartitionCount` > 0 (trang trực ngay), `OfflinePartitionsCount` > 0 (trang trực ngay, metric trên active controller).
- **ISR shrink/expand rate** (`IsrShrinksPerSec`, `IsrExpandsPerSec`): dao động liên tục là dấu hiệu đĩa, mạng hoặc GC có vấn đề trên một broker cụ thể; tìm broker xuất hiện nhiều nhất trong các follower bị loại.
- **Độ trễ follower** (`ReplicaFetcherManager MaxLag`): con số tăng dần trên một broker cho biết nó sắp rời ISR.
- **Controller**: số voter còn sống, độ trễ metadata của từng broker (`describe --replication`), thời gian kể từ lần đổi active controller gần nhất.
- **Kiểm tra cấu hình định kỳ**: script hằng ngày liệt kê topic có RF < 3, `min.insync.replicas` < 2, unclean election bật, partition có hai replica cùng AZ.
- **Dung lượng dự phòng**: khi một broker chết lâu, các broker còn lại gánh thêm leader và có thể phải sao chép lại toàn bộ dữ liệu khi thay broker; giữ dư CPU, mạng và đĩa khoảng 30–40%.
- **Thay broker hỏng**: broker mới cùng `node.id` sao chép lại toàn bộ replica từ leader; giới hạn băng thông sao chép (`leader.replication.throttled.rate`, `follower.replication.throttled.rate`) để không ảnh hưởng lưu lượng thật; với tiered storage, lượng dữ liệu phải sao chép nhỏ hơn nhiều.

## 8. Góc phỏng vấn

:::interview "Replication, ISR và high watermark hoạt động thế nào? Unclean leader election có rủi ro gì?"
Mỗi partition có leader nhận ghi và follower tự fetch từ leader. Mỗi replica có LEO; leader biết LEO của follower qua offset trong yêu cầu fetch và đặt high watermark bằng LEO nhỏ nhất trong ISR. Consumer chỉ đọc dưới HW; producer `acks=all` được ack khi HW vượt record. ISR gồm replica bắt kịp leader trong `replica.lag.time.max.ms` (30 giây); follower chậm bị loại để không giữ chân producer, và `min.insync.replicas` đặt sàn cho việc đó. Leader chết thì controller chọn replica đầu tiên còn sống trong ISR, tăng leader epoch; replica cũ quay lại cắt log theo leader epoch. Unclean election cho replica ngoài ISR làm leader khi mọi replica ISR đều chết: có leader ngay nhưng mất record committed và log bị cắt lệch; mặc định tắt.
:::

:::interview "KRaft thay ZooKeeper thế nào? Controller quorum làm gì?"
KRaft chuyển metadata (topic, partition, leader, ISR, cấu hình) vào một metadata log nội bộ `__cluster_metadata`, được một quorum controller (3 hoặc 5 nút) sao chép theo giao thức đồng thuận dựa trên Raft; một controller active xử lý thay đổi, các controller khác là bản sao nóng nên failover trong vài giây. Broker fetch metadata log như follower fetch dữ liệu, gửi heartbeat tới controller và bị fence khi im lặng quá `broker.session.timeout.ms`. Lợi ích: một hệ thống thay vì hai, failover controller nhanh, nhiều partition hơn. Kafka 3.3 sẵn sàng production, Kafka 4.0 bỏ ZooKeeper nên phải chuyển đổi trên 3.x trước. Quorum cần đa số: 3 chịu mất 1; mất đa số thì không đổi leader hay tạo topic được.
:::

## Key takeaways

- Hai con trỏ: LEO (đã ghi tới đâu) và HW (an toàn tới đâu = LEO nhỏ nhất trong ISR); consumer chỉ thấy dưới HW.
- ISR co để không giữ chân producer; `min.insync.replicas=2` là sàn ngăn ISR co còn mỗi leader mà vẫn nhận ghi.
- Leader mới luôn chọn từ ISR; replica cũ cắt log theo leader epoch, chỉ bỏ dữ liệu chưa committed.
- Unclean leader election đổi dữ liệu committed lấy sẵn sàng; tắt mặc định, chỉ bật có chủ đích.
- Đặt `broker.rack` để replica trải AZ; khởi động lại cuốn chiếu theo điều kiện "không còn under-replicated".
- KRaft thay ZooKeeper bằng quorum controller dựa trên Raft; Kafka 4.0 chỉ còn KRaft.
