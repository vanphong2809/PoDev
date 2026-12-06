---
id: art-kafka-topic-management
slug: kafka-topic-management
title: "Quản lý topic Kafka: đặt tên, tạo bằng code, cấu hình và thay đổi an toàn"
summary: "Quản lý topic như một phần của hệ thống: quy ước đặt tên, tắt tự tạo topic, tạo bằng CLI, AdminClient và Spring KafkaAdmin, cấu hình theo topic, sửa cấu hình, tăng partition, xoá topic và quản lý bằng code."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 30
tags: [kafka, topic, admin-client, kafka-configs, spring-kafka, naming]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-43, q-kafka-44]
relatedArticles: [kafka-fundamentals, kafka-partitioning-ordering, kafka-security-basics]
---

Topic thường được tạo như một việc phụ: ai đó chạy một lệnh `kafka-topics --create` trên môi trường dev, hoặc để Kafka tự tạo khi producer gửi lần đầu. Vài tháng sau, cluster có 400 topic không ai biết của ai, topic quan trọng có 1 partition và replication factor 1, cấu hình retention mỗi môi trường một kiểu, và một lần "dọn dẹp" xoá nhầm topic đang dùng. Topic là một phần của hệ thống như bảng database: có tên theo quy ước, có chủ sở hữu, có cấu hình được review, và được thay đổi bằng quy trình. Bài này đi qua cách làm điều đó, với các hành vi đã chạy thử trên Kafka 4.1.1 và Spring Kafka 3.3.

## 1. Tổng quan: quản lý topic là gì và vì sao cần làm có chủ đích

Mục này trả lời: quản lý topic gồm những việc gì, vì sao không nên để topic tự sinh, và các cách tạo topic phổ biến.

### 1.1 Vấn đề cần giải quyết

Sau hai năm, cluster Kafka của **ShopNow** gặp các vấn đề sau:

- **Topic tự tạo với cấu hình mặc định.** Một service gõ sai tên `order-event` (thiếu chữ s); broker bật tự tạo topic nên topic mới ra đời với 1 partition, replication factor 1. Sự kiện ghi vào đó, consumer đọc `order-events` không thấy gì.
- **Không biết topic là của ai.** 400 topic, tên kiểu `test2`, `orders_new`, `tmp-migration`. Không ai dám xoá.
- **Cấu hình lệch giữa các môi trường.** `payment-events` giữ 7 ngày ở staging, 1 ngày ở production (ai đó đổi tay để giải phóng đĩa), không có bản ghi nào về lần đổi đó.
- **Hai topic gần như trùng tên.** `inventory.updates` và `inventory_updates` được hai đội tạo; metric của chúng lẫn vào nhau.
- **Tăng partition làm sai thứ tự.** Một kỹ sư tăng `order-events` từ 6 lên 12 partition "để nhanh hơn" vào giờ cao điểm; sự kiện của một số đơn bị xử lý không theo thứ tự.
- **Xoá nhầm topic.** Script dọn topic theo tiền tố `tmp` xoá luôn `tmp-orders-replay` mà một job đang dùng.

### 1.2 Quản lý topic là gì

**Quản lý topic** là tập các việc quanh vòng đời một topic:

1. **Thiết kế**: tên, số partition, replication factor, cấu hình (retention, cleanup policy, min ISR), chủ sở hữu.
2. **Tạo**: bằng CLI, bằng code (AdminClient, Spring `KafkaAdmin`), hoặc bằng công cụ hạ tầng (Terraform, Strimzi, Confluent).
3. **Thay đổi**: sửa cấu hình, tăng partition, đổi replication factor (gán lại replica).
4. **Quan sát**: dung lượng, lưu lượng, consumer group nào đang đọc.
5. **Xoá**: khi không còn ai dùng, với quy trình xác nhận.

Broker Kafka lưu metadata của topic (trong KRaft, ở metadata log của controller). Mỗi topic có một **topic ID** (UUID) duy nhất từ Kafka 2.8; tên có thể được tạo lại sau khi xoá nhưng ID là mới.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới các đường ống trong một toà nhà. Mỗi ống có nhãn ghi rõ chở gì, của ai, đường kính bao nhiêu (tên, chủ sở hữu, số partition). Ống được lắp theo bản vẽ đã duyệt, không phải ai cần thì tự khoan tường lắp ống mới. Muốn nới rộng ống phải tính tới những gì đang chảy trong đó. Muốn tháo ống phải chắc chắn không còn ai dùng.

Phép so sánh đúng ở chỗ: ống tự lắp không theo bản vẽ là nguồn sự cố lâu dài. Nó thiếu một điểm: ống Kafka **không thu nhỏ được** (không giảm được partition), nên kích thước ban đầu quan trọng hơn ống thật.

**Vị trí trong hệ thống.**

```text
 Định nghĩa topic (code/hạ tầng, có review)
   ├─ Terraform / Strimzi KafkaTopic / script trong CI     ┐
   ├─ Spring KafkaAdmin + @Bean NewTopic (khi service chạy)  ├──▶ AdminClient API ──▶ Controller (KRaft)
   └─ kafka-topics.sh / kafka-configs.sh (thao tác tay)    ┘                           │ metadata log
                                                                                      ▼
                                                        Broker: tạo partition, replica theo cấu hình
 Broker: auto.create.topics.enable = false  (không topic nào ra đời vì gõ sai tên)
```

### 1.3 Dùng để làm gì

- **Không có topic sinh ra ngoài ý muốn**: tắt tự tạo, tạo topic qua một con đường duy nhất.
- **Biết mỗi topic là gì, của ai**: quy ước tên và metadata sở hữu.
- **Cấu hình nhất quán giữa môi trường** và có lịch sử thay đổi.
- **Thay đổi an toàn**: biết thay đổi nào không đảo ngược được (tăng partition, xoá) và hệ quả của nó.
- **Phát hiện sớm**: service không khởi động nếu thiếu topic, thay vì ghi vào chỗ sai.

### 1.4 Các cách tạo topic

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Tự tạo khi gửi (`auto.create.topics.enable=true`) | Không phải làm gì | Cấu hình mặc định, sinh topic khi gõ sai tên | Dev cá nhân |
| `kafka-topics.sh` bằng tay | Nhanh | Không có lịch sử, lệch giữa môi trường | Thử nghiệm, sự cố |
| Spring `KafkaAdmin` + `NewTopic` | Topic đi cùng code service, tự tạo khi khởi động | Service cần quyền tạo topic; khó review tập trung | Đội nhỏ, service sở hữu topic của mình |
| Công cụ hạ tầng (Terraform, Strimzi, GitOps) | Review, lịch sử, nhất quán môi trường | Thêm công cụ và quy trình | Nhiều đội, production |

**Khi nào không cần quy trình chặt:** môi trường dev cá nhân hoặc cluster thử nghiệm ngắn hạn. Ngay cả khi đó, tắt tự tạo topic vẫn giúp phát hiện tên sai.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals) (topic, partition, replication factor).

- **Mục 2**: thuật ngữ và mô hình tư duy "topic là schema của luồng dữ liệu".
- **Mục 3**: quy ước tên và giới hạn ký tự, tự tạo topic, cấu hình theo topic và thứ tự ưu tiên, tạo bằng AdminClient, sửa cấu hình, tăng partition, xoá topic.
- **Mục 4**: quy ước tên của ShopNow, tạo topic bằng CLI và kiểm tra, AdminClient trong job hạ tầng, Spring `KafkaAdmin`, sửa cấu hình có lịch sử, quy trình tăng partition và xoá topic, topic bằng Terraform hoặc Strimzi.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Bài này không đi sâu vào cách chọn số partition (bài [Partition và thứ tự](kafka-partitioning-ordering)) và retention, compaction (bài [Lưu trữ và retention](kafka-storage-retention)).

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Topic config** | Cấu hình gắn với một topic, ghi đè mặc định của broker | `retention.ms=259200000` |
| **Broker default** | Mặc định cấp broker cho mọi topic (tên thường có tiền tố `log.`) | `log.retention.hours=168` |
| **Config source** | Nguồn của giá trị hiện tại | `DYNAMIC_TOPIC_CONFIG`, `DEFAULT_CONFIG` |
| **AdminClient** (`Admin`) | API Java để quản trị: topic, config, ACL, group | `Admin.create(props)` |
| **KafkaAdmin** | Lớp Spring Kafka tạo hoặc sửa topic từ các bean `NewTopic` khi khởi động | `TopicBuilder.name(...).build()` |
| **incrementalAlterConfigs** | Sửa từng khoá cấu hình (SET, DELETE, APPEND, SUBTRACT) | Đặt `retention.ms` |
| **createPartitions** | Tăng số partition (không giảm được) | 6 → 12 |
| **Topic ID** | UUID của topic, khác nhau giữa hai lần tạo cùng tên | `y4EwQbCJRPqu4pOz3H1JPQ` |
| **validateOnly** | Chạy thử thao tác, không áp dụng | Kiểm tra trước trong CI |
| **auto.create.topics.enable** | Broker tự tạo topic khi client hỏi metadata topic chưa có | Nên `false` trên production |

**Mô hình tư duy: topic giống bảng database, không giống file tạm.**

```text
 Bảng database                         Topic Kafka
   tên theo quy ước                      tên theo quy ước (domain.entity.event.version)
   schema, index được review             partition, RF, retention, cleanup.policy được review
   migration có lịch sử                  định nghĩa topic trong git, áp dụng qua CI/hạ tầng
   không ALTER tay trên production        không kafka-configs tay trừ khi có sự cố (và ghi lại)
   DROP cần xác nhận                      xoá cần kiểm tra không còn producer/consumer

 Khác biệt quan trọng: số partition chỉ TĂNG được, và tăng làm đổi vị trí của key
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế, theo vòng đời một topic.

### 3.1 Tên topic: quy tắc và giới hạn

Kafka giới hạn tên topic:

- Chỉ chữ và số ASCII, dấu chấm `.`, gạch dưới `_`, gạch ngang `-`. Đã thử tạo `bad name!`: lỗi `InvalidTopicException: ... contains one or more characters other than ASCII alphanumerics, '.', '_' and '-'`.
- Tối đa **249** ký tự. Đã thử 250 ký tự: lỗi "is longer than the max allowed length 249".
- **`.` và `_` bị coi là trùng nhau** khi so sánh tên, vì metric dùng tên topic và thay `.` bằng `_`. Đã thử: có `shopnow.orders` rồi tạo `shopnow_orders` thì lỗi `InvalidTopicException: Topic 'shopnow_orders' collides with existing topic: shopnow.orders`. Chọn **một** trong hai làm dấu phân cách, không dùng lẫn.
- Tên bắt đầu bằng `__` dành cho topic nội bộ (`__consumer_offsets`, `__transaction_state`). `listTopics()` mặc định ẩn chúng; đã thử: chỉ thấy `__consumer_offsets` khi bật `listInternal(true)`.

Một quy ước tên tốt trả lời được ba câu hỏi: dữ liệu thuộc miền nào, là gì, phiên bản nào. Ví dụ phổ biến:

```text
 <miền>.<thực thể hoặc luồng>.<loại>.<phiên bản>
 orders.order-events.v1          sự kiện đơn hàng, công khai cho mọi service
 payments.payment-commands.v1    lệnh gửi cho payment-service
 catalog.product-snapshots.v1    topic compact: trạng thái mới nhất của sản phẩm
 orders.order-events.v1.shipping.dlt   dead letter topic của consumer group shipping
```

Phiên bản trong tên cho phép tạo `v2` khi có thay đổi không tương thích (xem bài [Thiết kế sự kiện và schema](kafka-event-design-schema)) mà không phá consumer của `v1`.

**Hệ quả thực tế:** thống nhất một quy ước tên cho cả công ty, dùng `.` hoặc `-` làm phân cách (tránh `_` để không đụng `.`), kiểm tra tên bằng code trước khi tạo.

### 3.2 Tự tạo topic

Khi `auto.create.topics.enable=true`, broker tạo topic ngay khi một client yêu cầu metadata của topic chưa tồn tại (producer gửi, consumer subscribe), với cấu hình mặc định của broker (`num.partitions`, mặc định 1; `default.replication.factor`, mặc định 1).

Vấn đề: topic ra đời vì **gõ sai tên**, với cấu hình không ai chọn. Sự kiện đi vào topic sai, không lỗi nào xuất hiện.

Khi tắt (`false`), producer gửi tới topic không tồn tại sẽ chặn tới `max.block.ms` rồi lỗi `Topic ... not present in metadata` (bài [Bên trong KafkaProducer](kafka-producer-client), mục 3.1): lỗi rõ ràng, phát hiện được.

Container `apache/kafka` dùng trong bài được chạy với `KAFKA_AUTO_CREATE_TOPICS_ENABLE=false`; mọi topic thử nghiệm đều được tạo tường minh.

**Hệ quả thực tế:** tắt tự tạo topic ở mọi môi trường dùng chung (staging, production); tạo topic tường minh.

### 3.3 Cấu hình theo topic và thứ tự ưu tiên

Mỗi cấu hình topic có một giá trị hiện tại và một **nguồn**. Thứ tự ưu tiên từ cao xuống:

1. **Cấu hình của topic** (`DYNAMIC_TOPIC_CONFIG`): đặt khi tạo hoặc sửa sau đó.
2. **Mặc định động của broker** (`DYNAMIC_DEFAULT_BROKER_CONFIG`): đặt bằng `kafka-configs --entity-type brokers --entity-default`.
3. **Cấu hình tĩnh của broker** (`STATIC_BROKER_CONFIG`): trong `server.properties`.
4. **Mặc định của Kafka** (`DEFAULT_CONFIG`).

Đã thử: topic tạo với `retention.ms=604800000`, `min.insync.replicas=1`, `cleanup.policy=delete` có ba giá trị đó với nguồn `DYNAMIC_TOPIC_CONFIG`; `segment.bytes=1073741824` và `max.message.bytes=1048588` với nguồn `DEFAULT_CONFIG`.

Các cấu hình topic hay đặt:

| Cấu hình | Mặc định | Ý nghĩa |
|---|---|---|
| `retention.ms` | 604.800.000 (7 ngày) | Giữ dữ liệu bao lâu |
| `retention.bytes` | -1 (không giới hạn) | Giữ tối đa bao nhiêu byte mỗi partition |
| `cleanup.policy` | `delete` | `delete`, `compact` hoặc cả hai |
| `min.insync.replicas` | 1 | Số replica tối thiểu phải ghi xong với `acks=all` |
| `max.message.bytes` | 1.048.588 | Kích thước batch tối đa |
| `segment.bytes` / `segment.ms` | 1 GB / 7 ngày | Khi nào cuộn segment mới |
| `message.timestamp.type` | `CreateTime` | Nguồn timestamp |

Đặt cấu hình ở **topic** thay vì dựa vào mặc định broker cho những topic quan trọng: mặc định broker có thể đổi khi nâng cấp hoặc khi ai đó chỉnh cluster, còn cấu hình topic đi theo topic.

**Hệ quả thực tế:** mọi topic production có ít nhất `retention.ms`, `min.insync.replicas`, `cleanup.policy` ghi tường minh trong định nghĩa.

### 3.4 Tạo topic bằng AdminClient

`Admin.createTopics()` nhận danh sách `NewTopic(tên, số partition, replication factor)` kèm cấu hình. Các lỗi trả về qua future, mỗi topic một kết quả:

| Tình huống | Lỗi (đã thử trên Kafka 4.1.1) |
|---|---|
| Topic đã tồn tại | `TopicExistsException: Topic '...' already exists.` |
| RF lớn hơn số broker | `InvalidReplicationFactorException: ... The target replication factor of 3 cannot be reached because only 1 broker(s) are registered.` |
| Tên không hợp lệ hoặc trùng `.`/`_` | `InvalidTopicException` |
| Cấu hình không tồn tại | `InvalidConfigurationException: Unknown topic config name: ...` |

Tuỳ chọn `validateOnly(true)` chạy toàn bộ kiểm tra mà không tạo. Đã thử: sau khi tạo `dry-run-topic` với `validateOnly`, `listTopics()` không có topic đó. Đây là cách tốt để kiểm tra định nghĩa topic trong CI trước khi áp dụng.

`TopicExistsException` thường được coi là thành công khi chạy lại (idempotent): công cụ tạo topic nên bỏ qua nó, rồi **so sánh** cấu hình hiện tại với định nghĩa để phát hiện lệch.

**Hệ quả thực tế:** tạo topic bằng code có xử lý lỗi theo loại; chạy `validateOnly` trong pipeline.

### 3.5 Sửa cấu hình: incremental và xoá về mặc định

`incrementalAlterConfigs` sửa **từng khoá**:

- `SET`: đặt giá trị.
- `DELETE`: xoá cấu hình của topic, quay về giá trị kế thừa.
- `APPEND` / `SUBTRACT`: thêm hoặc bớt phần tử của cấu hình kiểu danh sách (ví dụ `cleanup.policy`).

Đã thử: `SET retention.ms=259200000` đổi retention mà `cleanup.policy=delete` vẫn giữ nguyên; `DELETE retention.ms` đưa retention về `604800000` với nguồn `DEFAULT_CONFIG`. Gõ sai tên khoá (`retention.mss`) bị từ chối với `InvalidConfigurationException: Unknown topic config name`.

API cũ `alterConfigs` (đã bỏ khỏi client Kafka 4) **thay toàn bộ** tập cấu hình của topic bằng tập mới: cấu hình nào không có trong lệnh bị xoá về mặc định. Nhiều sự cố "retention bỗng về mặc định" đến từ API này hoặc từ công cụ dùng nó.

Sửa cấu hình có hiệu lực ngay, không cần khởi động lại broker. Hệ quả của một số thay đổi:

- Giảm `retention.ms`: các segment đã quá hạn mới bị xoá ở lần kiểm tra retention tiếp theo (mặc định mỗi 5 phút); dữ liệu bị xoá không lấy lại được.
- Đổi `cleanup.policy` từ `delete` sang `compact`: topic bắt đầu bị nén theo khoá; record không key gây lỗi khi ghi.
- Tăng `min.insync.replicas` lớn hơn số replica đang đồng bộ: producer `acks=all` bắt đầu nhận `NotEnoughReplicasException`.

**Hệ quả thực tế:** dùng thao tác incremental; mọi thay đổi trên production đi qua định nghĩa trong git hoặc ít nhất được ghi lại.

### 3.6 Tăng partition

`createPartitions` chỉ **tăng** số partition. Đã thử giảm từ 6 xuống 4: `InvalidPartitionsException: The topic ... currently has 6 partition(s); 4 would not be an increase.` Tăng từ 6 lên 12 thành công ngay.

Tăng partition không di chuyển dữ liệu cũ, nhưng có ba hệ quả:

1. **Đổi vị trí của key**: `murmur2(key) % 12` khác `% 6`; sự kiện mới của đơn 5001 có thể vào partition khác sự kiện cũ. Trong lúc consumer còn đang xử lý tồn đọng ở partition cũ, sự kiện mới ở partition mới có thể được xử lý trước: mất thứ tự theo key.
2. **Rebalance** ở mọi consumer group đọc topic (để gán partition mới).
3. **Consumer group mới đọc partition mới từ đâu** phụ thuộc `auto.offset.reset`: với `latest`, record ghi vào partition mới **trước khi** group nhận partition đó có thể bị bỏ qua.

Muốn giảm partition hoặc tăng mà giữ thứ tự: tạo topic mới với số partition mong muốn, chuyển producer sang, cho consumer đọc hết topic cũ rồi chuyển sang topic mới.

**Hệ quả thực tế:** chọn số partition dư từ đầu cho topic cần thứ tự theo key; tăng partition là thay đổi có kế hoạch, làm lúc lưu lượng thấp và khi consumer đã bắt kịp.

### 3.7 Xoá topic

`deleteTopics` xoá topic khỏi metadata; dữ liệu trên đĩa được xoá bất đồng bộ. Đã thử: ngay sau khi xoá, `listTopics()` không còn topic đó.

Những điều cần biết:

- Xoá **không đảo ngược được**: không có thùng rác.
- Producer đang gửi tới topic đã xoá: với tự tạo topic **bật**, topic được tạo lại ngay với cấu hình mặc định (topic ID mới), và một số consumer có thể tiếp tục đọc topic "mới" từ offset không khớp. Thêm một lý do để tắt tự tạo.
- Consumer group có offset trên topic đã xoá: offset của các partition đó bị dọn; group còn lại giữ offset của topic khác.
- Tạo lại cùng tên ngay sau khi xoá tạo topic có **topic ID khác**; client đời mới dùng topic ID để không nhầm dữ liệu cũ và mới.

Trước khi xoá, kiểm tra: còn consumer group nào có offset trên topic (`kafka-consumer-groups --describe`), còn producer nào gửi (metric `BytesInPerSec` theo topic bằng 0 trong một thời gian), đã thông báo cho đội sở hữu chưa.

Sơ đồ dưới đây theo quy trình xoá topic `tmp-orders-replay` của ShopNow sau sự cố xoá nhầm.

```flow
title: Xoá topic có kiểm tra thay vì xoá theo tiền tố
actors: Kỹ sư, Công cụ quản lý topic, Kafka (AdminClient), Đội sở hữu
Kỹ sư -> Công cụ quản lý topic: đề nghị xoá tmp-orders-replay | Không xoá theo tiền tố tên.
Công cụ quản lý topic -> Kafka (AdminClient): listConsumerGroupOffsets: group nào có offset trên topic?
Kafka (AdminClient) --> Công cụ quản lý topic: replay-job-2026-11 (lag 0, đọc lần cuối 2 giờ trước) | Có người đang dùng.
Công cụ quản lý topic -> Kafka (AdminClient): bytes vào topic trong 7 ngày qua?
Kafka (AdminClient) --> Công cụ quản lý topic: 3,2 GB, lần ghi cuối 2 giờ trước
Công cụ quản lý topic -> Đội sở hữu: (theo nhãn owner) topic còn dùng: xác nhận xoá?
Đội sở hữu --> Công cụ quản lý topic: chưa xoá: job replay còn chạy tới 05/12
Công cụ quản lý topic -> Kafka (AdminClient): đặt retention.ms ngắn và nhãn expires=2026-12-06 thay vì xoá | Dữ liệu tự hết hạn, topic xoá sau ngày đó.
note: Chỉ xoá khi không còn group đọc, không còn bytes vào, và đội sở hữu xác nhận
```

**Hệ quả thực tế:** xoá topic là thao tác có quy trình: kiểm tra người dùng, xác nhận với đội sở hữu, ưu tiên cho dữ liệu hết hạn trước rồi mới xoá.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Lệnh và code đã chạy trên Kafka 4.1.1 một node (`kafka-clients` 4.1.1; Spring Kafka 3.3.16 cho `KafkaAdmin`).

### 4.1 Quy ước tên và định nghĩa topic của ShopNow

Bối cảnh: sửa sự cố "không biết topic của ai" và "hai topic gần trùng tên".

Quy ước ShopNow chọn:

```text
 <miền>.<luồng>.v<n>[.<consumer-group>.<dlt|retry>]
 - chỉ chữ thường, số, '.', '-'; không dùng '_'
 - miền: orders, payments, inventory, catalog, notifications, analytics
 - mỗi topic có chủ sở hữu (đội) và mô tả trong file định nghĩa
```

File định nghĩa (một repo `kafka-topics`, mỗi miền một file):

```yaml
# topics/orders.yaml
- name: orders.order-events.v1
  owner: team-orders
  description: Sự kiện vòng đời đơn hàng (OrderPlaced, OrderPaid, ...), key = orderId
  partitions: 12
  replicationFactor: 3
  config:
    retention.ms: 604800000          # 7 ngày
    min.insync.replicas: 2
    cleanup.policy: delete
- name: orders.order-snapshots.v1
  owner: team-orders
  description: Trạng thái mới nhất của đơn, compact, key = orderId
  partitions: 12
  replicationFactor: 3
  config:
    cleanup.policy: compact
    min.insync.replicas: 2
```

Một kiểm tra trong CI từ chối tên không đúng quy ước:

```java
static final Pattern TOPIC = Pattern.compile(
        "^(orders|payments|inventory|catalog|notifications|analytics)\\.[a-z0-9-]+\\.v\\d+(\\.[a-z0-9-]+\\.(dlt|retry))?$");

static void validate(TopicDef t) {
    if (!TOPIC.matcher(t.name()).matches()) throw new IllegalArgumentException("Tên sai quy ước: " + t.name());
    if (t.owner() == null) throw new IllegalArgumentException("Thiếu owner: " + t.name());
    if (t.replicationFactor() < 3) throw new IllegalArgumentException("RF < 3 trên production: " + t.name());
}
```

### 4.2 Tạo và kiểm tra topic bằng CLI

Bối cảnh: thao tác tay khi cần (môi trường dev, xử lý sự cố), và cách đọc kết quả.

```bash
# Tạo topic với cấu hình tường minh
kafka-topics.sh --bootstrap-server kafka:9092 --create \
  --topic orders.order-events.v1 --partitions 12 --replication-factor 3 \
  --config retention.ms=604800000 --config min.insync.replicas=2

# Xem partition, leader, replica, ISR
kafka-topics.sh --bootstrap-server kafka:9092 --describe --topic orders.order-events.v1

# Xem cấu hình đang có hiệu lực và nguồn của nó
kafka-configs.sh --bootstrap-server kafka:9092 --entity-type topics \
  --entity-name orders.order-events.v1 --describe --all | grep -E "retention.ms|min.insync|cleanup"

# Liệt kê topic có partition thiếu replica đồng bộ (kiểm tra sức khoẻ)
kafka-topics.sh --bootstrap-server kafka:9092 --describe --under-replicated-partitions
```

Đọc `--describe --all`: mỗi dòng có dạng `retention.ms=604800000 sensitive=false synonyms={DYNAMIC_TOPIC_CONFIG:retention.ms=604800000, DEFAULT_CONFIG:log.retention.hours=168}`. Phần `synonyms` cho thấy giá trị ở từng cấp và cấp nào đang thắng; đó là cách nhanh nhất để trả lời "retention của topic này lấy từ đâu".

### 4.3 AdminClient trong job áp dụng định nghĩa topic

Bối cảnh: sửa sự cố "cấu hình lệch giữa các môi trường". Một job chạy trong CI đọc file định nghĩa và áp dụng lên từng môi trường: tạo topic thiếu, báo cáo lệch.

```java
public final class TopicReconciler {
    private final Admin admin;

    public Report apply(List<TopicDef> defs, boolean dryRun) throws Exception {
        Set<String> existing = admin.listTopics().names().get();
        var report = new Report();

        List<NewTopic> toCreate = defs.stream().filter(d -> !existing.contains(d.name()))
                .map(d -> new NewTopic(d.name(), d.partitions(), (short) d.replicationFactor()).configs(d.config()))
                .toList();
        if (!toCreate.isEmpty()) {
            admin.createTopics(toCreate, new CreateTopicsOptions().validateOnly(dryRun)).all().get();
            toCreate.forEach(t -> report.created(t.name()));
        }

        for (TopicDef d : defs) {
            if (!existing.contains(d.name())) continue;
            var res = new ConfigResource(ConfigResource.Type.TOPIC, d.name());
            Config actual = admin.describeConfigs(List.of(res)).all().get().get(res);
            List<AlterConfigOp> ops = new ArrayList<>();
            d.config().forEach((k, v) -> {
                ConfigEntry e = actual.get(k);
                if (e == null || !v.equals(e.value()))
                    ops.add(new AlterConfigOp(new ConfigEntry(k, v), AlterConfigOp.OpType.SET));
            });
            if (!ops.isEmpty()) {
                report.drift(d.name(), ops);                                   // ghi lại lệch để review
                if (!dryRun) admin.incrementalAlterConfigs(Map.of(res, ops)).all().get();
            }
            int partitions = admin.describeTopics(List.of(d.name())).allTopicNames().get()
                    .get(d.name()).partitions().size();
            if (partitions != d.partitions()) report.partitionMismatch(d.name(), partitions, d.partitions());
        }
        return report;
    }
}
```

Các quyết định:

- **Chế độ chạy thử** cho pull request: in ra những gì sẽ thay đổi, không áp dụng.
- **Chỉ `SET` các khoá trong định nghĩa**, bằng thao tác incremental: khoá không quản lý không bị đụng tới.
- **Không tự tăng partition**: lệch số partition chỉ được báo cáo, vì tăng partition có hệ quả về thứ tự (mục 3.6) và cần quyết định của người.
- **Không bao giờ tự xoá** topic có trên cluster mà không có trong định nghĩa: chỉ báo cáo.

### 4.4 Spring KafkaAdmin trong service

Bối cảnh: đội nhỏ muốn service tự tạo topic mà nó sở hữu khi khởi động. Spring Boot tự tạo bean `KafkaAdmin`; mọi bean `NewTopic` được tạo nếu chưa có.

```java
@Configuration
class OrderTopics {
    @Bean
    NewTopic orderEvents() {
        return TopicBuilder.name("orders.order-events.v1")
                .partitions(12)
                .replicas(3)
                .config(TopicConfig.RETENTION_MS_CONFIG, "604800000")
                .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, "2")
                .build();
    }
}
```

Hành vi đã chạy thử với `KafkaAdmin` của Spring Kafka 3.3.16 (gọi `createOrModifyTopics` như lúc khởi động):

| Tình huống | Kết quả |
|---|---|
| Topic chưa có | Tạo với 3 partition và `retention.ms=86400000` như định nghĩa |
| Định nghĩa đổi lên 6 partition | Spring **tăng** lên 6 partition |
| Định nghĩa đổi `retention.ms` | **Không** đổi (mặc định `modifyTopicConfigs=false`); retention vẫn là giá trị cũ |
| Bật `setModifyTopicConfigs(true)` | `retention.ms` được cập nhật theo định nghĩa |
| Định nghĩa ít partition hơn (2) | Không lỗi, topic vẫn 6 partition |

Hai điều cần cân nhắc:

1. Hành vi tự tăng partition khi đổi số trong code nghĩa là một pull request đổi `partitions(12)` thành `partitions(24)` sẽ tăng partition trên production ngay khi deploy, với mọi hệ quả ở mục 3.6. Review phải bắt được thay đổi này.
2. Service cần quyền `CREATE` và `ALTER` trên topic; trong cluster có ACL (bài [Bảo mật Kafka cơ bản](kafka-security-basics)), nhiều công ty không cấp quyền này cho service mà chỉ cho công cụ hạ tầng. Khi đó tắt tạo topic tự động của Spring (`spring.kafka.admin.auto-create=false`) và dùng `KafkaAdmin` chỉ để kiểm tra topic tồn tại.

### 4.5 Sửa cấu hình trên production có lịch sử

Bối cảnh: sửa sự cố "retention bị đổi tay không ai biết". Khi buộc phải sửa gấp (đĩa sắp đầy), làm qua lệnh incremental và ghi lại, rồi cập nhật định nghĩa ngay sau đó.

```bash
# Xem giá trị trước khi đổi
kafka-configs.sh --bootstrap-server kafka:9092 --entity-type topics \
  --entity-name analytics.clickstream.v1 --describe

# Đổi một khoá (incremental: khoá khác giữ nguyên)
kafka-configs.sh --bootstrap-server kafka:9092 --entity-type topics \
  --entity-name analytics.clickstream.v1 --alter --add-config retention.ms=86400000

# Xoá cấu hình của topic, quay về mặc định broker
kafka-configs.sh --bootstrap-server kafka:9092 --entity-type topics \
  --entity-name analytics.clickstream.v1 --alter --delete-config retention.ms
```

Quy trình ShopNow: mọi lệnh `--alter` trên production đi kèm một ticket; trong vòng một ngày, file định nghĩa được cập nhật để job đối soát (mục 4.3) không báo lệch, hoặc giá trị bị đưa về như cũ. Job đối soát chạy hằng đêm ở chế độ chạy thử, gửi báo cáo lệch cho kênh của đội nền tảng.

### 4.6 Quy trình tăng partition

Bối cảnh: sửa sự cố "tăng partition làm sai thứ tự".

Với topic cần thứ tự theo key (`orders.order-events.v1`):

1. Xác nhận lý do: lag cao vì thiếu consumer song song (đã dùng hết số partition) chứ không phải vì consumer chậm do phụ thuộc.
2. Chọn thời điểm lưu lượng thấp; đợi mọi consumer group có lag gần 0 (không còn tồn đọng ở partition cũ).
3. Kiểm tra consumer chịu được sự kiện đảo thứ tự trong khoảng chuyển (kiểm tra phiên bản thực thể).
4. Tăng partition:

```bash
kafka-topics.sh --bootstrap-server kafka:9092 --alter --topic orders.order-events.v1 --partitions 24
```

5. Cập nhật định nghĩa topic; theo dõi rebalance và lag của các group.

Với topic không cần thứ tự (clickstream), có thể bỏ bước 2 và 3. Với topic mà thứ tự là bắt buộc tuyệt đối, tạo `orders.order-events.v2` với số partition mới và chuyển đổi có kế hoạch thay vì tăng tại chỗ.

### 4.7 Topic bằng Terraform hoặc Strimzi

Bối cảnh: nhiều đội, cần review và lịch sử. Hai lựa chọn phổ biến:

Với Kafka chạy trên Kubernetes bằng Strimzi, mỗi topic là một tài nguyên `KafkaTopic`, Topic Operator đồng bộ nó lên cluster:

```yaml
apiVersion: kafka.strimzi.io/v1beta2
kind: KafkaTopic
metadata:
  name: orders.order-events.v1
  labels:
    strimzi.io/cluster: shopnow-kafka
    owner: team-orders
spec:
  partitions: 12
  replicas: 3
  config:
    retention.ms: 604800000
    min.insync.replicas: 2
```

Với Kafka quản lý bởi nhà cung cấp hoặc chạy ngoài Kubernetes, Terraform provider cho Kafka (provider cộng đồng hoặc của nhà cung cấp như Confluent) khai báo topic tương tự, `terraform plan` hiện thay đổi để review.

Dù chọn công cụ nào, nguyên tắc giống nhau: định nghĩa trong git, thay đổi qua pull request có review, áp dụng tự động, và cluster không có topic nào ngoài định nghĩa (job đối soát báo cáo topic lạ).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi topic là thứ tạm thời, tạo và sửa tuỳ ý.

### 5.1 Tự tạo topic khi gõ sai tên

- **Triệu chứng:** producer gửi không lỗi, consumer không nhận được gì; cluster xuất hiện topic lạ 1 partition, RF 1.
- **Nguyên nhân:** `auto.create.topics.enable=true` tạo topic ngay khi client hỏi metadata (mục 3.2).
- **Cách phát hiện:** `kafka-topics --list` có topic gần trùng tên; topic có RF 1 trên production.
- **Cách sửa:** tắt tự tạo; tạo topic tường minh; service kiểm tra topic khi khởi động.

### 5.2 Dùng lẫn `.` và `_`

- **Triệu chứng:** không tạo được topic với lỗi "collides with existing topic"; hoặc metric của hai topic lẫn nhau.
- **Nguyên nhân:** Kafka coi `.` và `_` như nhau trong tên metric (mục 3.1).
- **Cách phát hiện:** lỗi `InvalidTopicException` khi tạo.
- **Cách sửa:** quy ước chỉ dùng một loại phân cách; kiểm tra tên trong CI.

### 5.3 Cấu hình bị đổi tay hoặc bị ghi đè về mặc định

- **Triệu chứng:** retention, min ISR khác nhau giữa môi trường hoặc khác với tài liệu; dữ liệu biến mất sớm.
- **Nguyên nhân:** `kafka-configs --alter` tay không ghi lại; công cụ dùng API thay toàn bộ cấu hình (mục 3.5).
- **Cách phát hiện:** job đối soát so định nghĩa với cluster; `--describe --all` xem nguồn cấu hình.
- **Cách sửa:** định nghĩa trong git, áp dụng bằng thao tác incremental, đối soát định kỳ.

### 5.4 Tăng partition làm mất thứ tự

- **Triệu chứng:** sau khi tăng partition, một số thực thể bị xử lý sự kiện mới trước sự kiện cũ; một số group mới bỏ sót record ở partition mới.
- **Nguyên nhân:** key được ánh xạ sang partition khác; tồn đọng ở partition cũ chưa xử lý xong; `auto.offset.reset=latest` (mục 3.6).
- **Cách phát hiện:** so thời điểm tăng partition với lỗi trạng thái; kiểm tra lag trước khi tăng.
- **Cách sửa:** chọn số partition dư từ đầu; tăng theo quy trình (mục 4.6) hoặc tạo topic phiên bản mới.

### 5.5 Xoá nhầm topic đang dùng

- **Triệu chứng:** job hoặc consumer báo lỗi topic không tồn tại; dữ liệu không lấy lại được.
- **Nguyên nhân:** xoá theo mẫu tên, không kiểm tra người dùng (mục 3.7).
- **Cách phát hiện:** sau khi đã xảy ra: lỗi `UnknownTopicOrPartitionException` ở client.
- **Cách sửa:** quy trình xoá có kiểm tra group, lưu lượng và xác nhận của đội sở hữu; ACL không cho service xoá topic.

:::pitfall Spring tự tăng partition khi deploy
Với `KafkaAdmin` mặc định, đổi `partitions(12)` thành `partitions(24)` trong code sẽ tăng partition trên production ngay khi service khởi động, không qua bước kiểm tra lag hay thứ tự nào. Coi thay đổi số partition trong `NewTopic` như một migration cần review riêng, hoặc tắt tự tạo topic ở service và quản lý topic bằng công cụ hạ tầng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi quản lý topic.

**Ai tạo topic:**

| Cách | Review | Nhất quán môi trường | Quyền cần cấp | Hợp khi |
|---|---|---|---|---|
| Tự tạo khi gửi | Không | Không | Không | Chỉ dev cá nhân |
| Service với `KafkaAdmin` | Theo code service | Có, nếu cùng code | Service có `CREATE`/`ALTER` | Đội nhỏ, ít topic |
| Công cụ hạ tầng (GitOps) | Tập trung | Có | Chỉ công cụ có quyền | Nhiều đội, production |

**Thay đổi và mức rủi ro:**

| Thay đổi | Đảo ngược được | Ảnh hưởng | Cách làm |
|---|---|---|---|
| Tăng `retention.ms` | Có | Thêm đĩa | Bình thường, theo dõi đĩa |
| Giảm `retention.ms` | Không (dữ liệu đã xoá) | Mất dữ liệu cũ | Xác nhận không ai cần dữ liệu đó |
| Đổi `cleanup.policy` | Có, nhưng dữ liệu đã compact không quay lại | Thay đổi ngữ nghĩa topic | Hiếm khi; thường tạo topic mới |
| Tăng partition | **Không** | Đổi vị trí key, rebalance | Quy trình riêng |
| Xoá topic | **Không** | Mất toàn bộ dữ liệu | Quy trình xác nhận |

**Cây quyết định nhanh:**

```text
Cần một topic mới?
├─ Tên theo quy ước <miền>.<luồng>.v<n>, một loại phân cách
├─ Chủ sở hữu, mô tả, key là gì
├─ partitions dư cho tăng trưởng (nhất là khi cần thứ tự theo key), RF 3, min.insync.replicas 2
├─ retention.ms, cleanup.policy ghi tường minh
└─ Tạo qua định nghĩa trong git (GitOps) hoặc KafkaAdmin; broker tắt tự tạo
Cần thay đổi topic?
├─ Cấu hình → incremental SET/DELETE, qua định nghĩa, có lịch sử
├─ Partition → quy trình: lag ≈ 0, lưu lượng thấp, consumer chịu đảo thứ tự; hoặc topic v2
└─ Xoá → kiểm tra group, bytes vào, xác nhận đội sở hữu; ưu tiên hết hạn trước
```

## 7. Góc phỏng vấn

Câu hỏi về quản lý topic ít khi đứng riêng; nó thường xuất hiện trong "làm sao vận hành Kafka cho nhiều đội" hoặc "tăng partition được không". Người phỏng vấn muốn thấy bạn biết thay đổi nào không đảo ngược được.

:::interview "Có nên bật auto.create.topics.enable không? Bạn quản lý topic thế nào?"
**Cấu trúc câu trả lời:**

1. Không bật trên môi trường dùng chung: topic ra đời vì gõ sai tên với 1 partition, RF 1, sự kiện đi vào chỗ sai mà không lỗi.
2. Quy ước tên (miền, luồng, phiên bản; một loại phân cách vì `.` và `_` bị coi là trùng), chủ sở hữu và mô tả.
3. Định nghĩa topic trong git (partition, RF, retention, min ISR, cleanup policy), áp dụng bằng công cụ (Terraform, Strimzi, job AdminClient) có chạy thử và review.
4. Đối soát định kỳ giữa định nghĩa và cluster; cấu hình sửa bằng thao tác incremental.
5. Tăng partition và xoá topic là thao tác không đảo ngược được, có quy trình riêng.

**Điểm cộng:** `validateOnly` trong CI; Spring `KafkaAdmin` tự tăng partition nhưng không sửa config trừ khi bật `modifyTopicConfigs`; service không có quyền tạo topic trong cluster có ACL.

**Câu trả lời bị trừ điểm:** "để Kafka tự tạo, tiện hơn".
:::

:::interview "Topic đang có 6 partition, muốn giảm xuống 3 hoặc tăng lên 12. Làm thế nào?"
**Trả lời:** Kafka không giảm được partition (`InvalidPartitionsException`). Tăng thì được và nhanh, nhưng `hash(key) % số partition` thay đổi nên sự kiện mới của một key có thể vào partition khác sự kiện cũ, mất thứ tự trong khoảng chuyển; mọi group bị rebalance; group dùng `latest` có thể bỏ sót record ở partition mới. Nếu cần thứ tự, tăng khi lag gần 0 và lưu lượng thấp, consumer chịu được đảo thứ tự; nếu cần giảm hoặc giữ thứ tự tuyệt đối, tạo topic mới với số partition mong muốn, chuyển producer sang, cho consumer đọc hết topic cũ rồi chuyển.

**Câu trả lời bị trừ điểm:** "dùng `kafka-topics --alter --partitions 3`".
:::

## Key takeaways

- Tắt tự tạo topic; tạo topic tường minh với tên theo quy ước, chủ sở hữu và cấu hình ghi rõ.
- Tên topic chỉ gồm chữ số ASCII, `.`, `_`, `-`, tối đa 249 ký tự; `.` và `_` bị coi là trùng, chỉ dùng một loại.
- Cấu hình topic ghi đè mặc định broker; sửa bằng thao tác incremental, giữ định nghĩa trong git và đối soát định kỳ.
- Partition chỉ tăng, không giảm; tăng làm đổi vị trí của key, cần quy trình hoặc tạo topic phiên bản mới.
- Spring KafkaAdmin tự tạo topic và tăng partition nhưng không sửa config trừ khi bật `modifyTopicConfigs`.
- Xoá topic không đảo ngược được: kiểm tra group, lưu lượng và xác nhận đội sở hữu trước khi xoá.
