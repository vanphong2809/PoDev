---
id: art-kafka-production-incidents
slug: kafka-production-incidents
title: "Sự cố Kafka production: 10 post-mortem và checklist trước khi lên production"
summary: "Mười sự cố Kafka production dạng post-mortem: rebalance liên tục, poison message, mất dữ liệu, hot partition, đầy đĩa, reset offset nhầm, đổi schema, buffer đầy, transaction treo, replication slot; kèm checklist."
topic: kafka
subtopic: "Chuyên gia"
level: expert
readTimeMin: 32
tags: [kafka, incidents, post-mortem, production, rebalance, poison-message, data-loss]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-33, q-kafka-34]
relatedArticles: [kafka-offset-commit, kafka-consumer-rebalancing, kafka-error-handling, kafka-storage-retention, kafka-replication-isr, kafka-exactly-once, kafka-event-design-schema, kafka-outbox-cdc, kafka-real-world-problems, kafka-operations-tuning]
---

Các bài trước trong chủ đề này giải thích từng cơ chế của Kafka và sự cố gắn với nó. Bài này đi theo chiều ngược lại: bắt đầu từ sự cố như đội trực nhìn thấy lúc 2 giờ sáng (một biểu đồ lag dựng đứng, một kênh hỗ trợ khách hàng bùng nổ), lần ngược về cơ chế, rồi rút ra thay đổi cụ thể để nó không lặp lại. Mười ca dưới đây là tổng hợp từ những loại sự cố phổ biến nhất ở các hệ thống dùng Kafka, đặt vào bối cảnh **ShopNow** cho cụ thể. Mỗi ca có dòng thời gian, nguyên nhân gốc, cách khắc phục và việc phòng ngừa. Cuối bài là checklist ShopNow dùng trước khi một topic, producer hay consumer mới lên production.

## 1. Tổng quan: sự cố Kafka production là gì và tại sao cần học từ chúng

Mục này trả lời: sự cố Kafka có những đặc điểm chung nào, và vì sao đọc post-mortem là cách học hiệu quả.

### 1.1 Vấn đề cần giải quyết

Kafka hiếm khi "sập". Phần lớn sự cố Kafka ở production là:

- **Im lặng**: không có lỗi nào, dữ liệu bị bỏ qua hoặc bị xử lý hai lần (reset offset, retention, key null, nuốt ngoại lệ).
- **Lan rộng**: một record hỏng chặn cả partition; một consumer chậm kéo theo cả group; một client ồn ào làm chậm cả cluster; Kafka chậm kéo sập API không liên quan.
- **Trễ**: nguyên nhân xảy ra từ hàng giờ, hàng ngày trước (ISR co dần, slot giữ WAL, cấu hình sai từ lúc tạo topic), sự cố chỉ lộ ra khi có thêm một biến cố nhỏ.

### 1.2 Post-mortem là gì

Post-mortem (báo cáo sau sự cố) là tài liệu ghi lại một sự cố theo cấu trúc: **tác động** (ai bị ảnh hưởng, bao nhiêu, bao lâu), **dòng thời gian** (từ nguyên nhân đầu tiên tới khi khôi phục), **nguyên nhân gốc** (hỏi "vì sao" tới khi gặp quyết định thiết kế hoặc quy trình), **khắc phục** (đã làm gì để dừng thiệt hại), và **việc phòng ngừa** (có người chịu trách nhiệm, có hạn). Văn hoá post-mortem tốt là **không đổ lỗi**: câu hỏi là "hệ thống nào cho phép điều này xảy ra", không phải "ai làm".

Hình dung báo cáo điều tra tai nạn hàng không: không dừng ở "phi công ấn nhầm nút", mà hỏi vì sao hai nút giống nhau đặt cạnh nhau, vì sao không có xác nhận, vì sao huấn luyện không bao quát tình huống đó.

### 1.3 Dùng để làm gì

- **Nhận diện nhanh** khi gặp lại triệu chứng tương tự.
- **Thiết kế phòng ngừa**: cấu hình mặc định, cảnh báo, kiểm tra trong CI.
- **Chuẩn bị phỏng vấn**: câu "kể một sự cố Kafka bạn từng xử lý" xuất hiện ở hầu hết vòng phỏng vấn Senior trở lên.

### 1.4 Khi nào cần đọc bài này

Khi bạn sắp đưa một luồng Kafka lên production, khi bạn vào lịch trực của một hệ thống dùng Kafka, hoặc khi chuẩn bị phỏng vấn Senior+. Bài giả định bạn đã nắm các cơ chế ở những bài trước; mỗi ca có liên kết tới bài giải thích sâu.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Vận hành Kafka](kafka-operations-tuning), [Exactly-once](kafka-exactly-once), [Outbox và CDC](kafka-outbox-cdc).

- **Mục 2**: thuật ngữ về sự cố.
- **Mục 3**: các cơ chế làm sự cố Kafka lan rộng hoặc im lặng.
- **Mục 4**: mười post-mortem.
- **Mục 5**: sai lầm khi xử lý sự cố.
- **Mục 6**: các đánh đổi khi phải quyết định giữa sự cố.
- **Mục 7**: checklist trước khi lên production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Tác động (impact)** | Hậu quả với người dùng và nghiệp vụ | 6.000 email không gửi |
| **Phát hiện (detection)** | Sự cố được biết qua đâu, sau bao lâu | Khách gọi tổng đài sau 40 phút |
| **Giảm thiểu (mitigation)** | Hành động dừng thiệt hại, chưa sửa gốc | Scale consumer về 0 |
| **Nguyên nhân gốc** | Quyết định hoặc điều kiện mà thiếu nó sự cố không xảy ra | `min.insync.replicas=1` |
| **Yếu tố góp phần** | Điều kiện làm sự cố tệ hơn hoặc lâu hơn | Cảnh báo ISR shrink bị tắt |
| **Bán kính ảnh hưởng (blast radius)** | Phạm vi lan của sự cố | Một partition, một group, cả cluster |
| **Vòng phản hồi dương** | Sự cố tạo ra điều kiện làm chính nó tệ hơn | Rebalance → xử lý lại → chậm hơn → rebalance |
| **Việc phòng ngừa** | Thay đổi có người chịu trách nhiệm và hạn | Thêm cảnh báo under-min-ISR trước 30/11 |

**Mô hình tư duy:** mỗi sự cố Kafka có thể đọc theo ba câu hỏi: **dữ liệu ở đâu** (còn trong log? đã bị xoá? bị ghi hai lần?), **vị trí ở đâu** (committed offset của các group so với dữ liệu), và **ai đang chờ ai** (consumer chờ phụ thuộc? producer chờ follower? API chờ producer?). Trả lời được ba câu đó là biết hướng khắc phục và biết dữ liệu có mất hay không.

## 3. Cơ chế hoạt động

Mục này không giải thích lại từng cơ chế Kafka mà gom chúng thành sáu kiểu hỏng; mỗi post-mortem ở mục 4 là một hoặc vài kiểu kết hợp.

### 3.1 Vòng phản hồi dương

Một số sự cố tự nuôi chính nó:

1. **Rebalance liên tục**: xử lý chậm → vượt `max.poll.interval.ms` → bị loại → rebalance (cả group dừng) → lô bị xử lý lại → phụ thuộc (database) nhận thêm tải → xử lý càng chậm → lại vượt ngưỡng.
2. **Retry dồn dập**: phụ thuộc trả lỗi → mọi consumer retry ngay → phụ thuộc quá tải hơn → lỗi nhiều hơn.
3. **Đuổi kịp làm chậm cluster**: consumer tụt xa → đọc dữ liệu cũ từ đĩa → đẩy dữ liệu nóng khỏi page cache → mọi consumer khác đọc đĩa → broker chậm → producer chậm.

Điểm chung: hành động "tự nhiên" của hệ thống (retry, rebalance, đuổi kịp) làm tình hình tệ hơn. Cách cắt vòng: **giảm tải đầu vào trước** (giảm `max.poll.records`, tạm dừng consumer, giới hạn tốc độ), rồi mới khôi phục.

```flow
title: Rebalance liên tục: vòng phản hồi giữa xử lý chậm và xử lý lại
actors: inventory consumers, Group coordinator, PostgreSQL
inventory consumers -> PostgreSQL: lô 500 record, mỗi record 0,4 giây khi flash sale | Lô mất 200 giây, vẫn dưới 300 giây.
PostgreSQL -> PostgreSQL: tải tăng, mỗi câu lệnh 0,7 giây | Lô giờ mất 350 giây.
inventory consumers -> Group coordinator: consumer A vượt max.poll.interval, rời group
Group coordinator -> inventory consumers: rebalance: cả group dừng 20 giây | Eager assignor: mọi partition bị thu hồi.
inventory consumers -> PostgreSQL: consumer B nhận partition của A, xử lý lại lô từ committed offset | Tải lặp lên database.
PostgreSQL -> PostgreSQL: tải tăng thêm, mỗi câu lệnh 1,1 giây
inventory consumers -> Group coordinator: consumer B, C vượt ngưỡng, rời group | Vòng lặp tự khuếch đại.
note Group coordinator: cắt vòng: giảm max.poll.records xuống 50 và tạm giảm số consumer để database hồi phục
```

### 3.2 Sự cố im lặng

Kafka không có khái niệm "message bị bỏ lỡ": nó chỉ có vị trí. Những gì dời vị trí mà không xử lý đều im lặng:

- `auto.offset.reset` khi group mới, offset hết hạn, offset nằm ngoài retention.
- Retention xoá dữ liệu consumer chưa đọc.
- Commit trước khi xử lý xong (xử lý bất đồng bộ, auto commit).
- Error handler mặc định bỏ qua record sau khi hết lượt thử.
- Listener nuốt ngoại lệ.
- Producer không xử lý kết quả `send`.

Cách duy nhất phát hiện sự cố im lặng là **đối soát** với nguồn sự thật (bài [Outbox và CDC](kafka-outbox-cdc) mục 4.9) và **cảnh báo theo trạng thái** (offset nhảy bất thường, record vào DLT, lỗi producer), không phải đợi lỗi.

### 3.3 Điểm nghẽn dùng chung

Kafka chia sẻ tài nguyên theo nhiều tầng, mỗi tầng một bán kính ảnh hưởng:

| Tài nguyên dùng chung | Ai chia sẻ | Một phần tử hỏng ảnh hưởng |
|---|---|---|
| Partition | Mọi record trên partition, cho một group | Poison message, key nóng chặn cả partition |
| Consumer group | Mọi partition của group | Rebalance dừng cả group |
| Bộ đệm producer | Mọi thread gửi trong một tiến trình | Broker chậm làm treo thread HTTP |
| Broker (đĩa, page cache, thread) | Mọi client | Một client ồn, một đĩa chậm |
| Transaction coordinator, LSO | Mọi consumer `read_committed` của partition | Transaction treo chặn đọc |
| Database nguồn của CDC | Ứng dụng chính và connector | Replication slot đầy đĩa primary |

Phòng thủ theo đúng tầng: DLT cho partition, cooperative rebalance cho group, `max.block.ms` và outbox cho bộ đệm producer, quota cho broker, timeout transaction cho LSO, `max_slot_wal_keep_size` cho database.

### 3.4 At-least-once khuếch đại tác dụng phụ

Mọi cơ chế khôi phục của Kafka (rebalance, retry, khởi động lại connector, reset offset, phát lại DLT) đều **giao lại** message. Với consumer chỉ ghi trạng thái theo khoá, giao lại vô hại. Với consumer có **tác dụng phụ không đảo ngược** (email, SMS, trừ tiền, gọi đối tác), mỗi cơ chế khôi phục nhân bản tác dụng phụ đó, và quy mô bằng khoảng dữ liệu được giao lại: vài record khi rebalance, hàng triệu khi reset offset về đầu.

```flow
title: Reset offset nhầm: notification gửi lại email, khoá idempotent chặn lại
actors: Kỹ sư, Group notification, notification-service, Email provider
Kỹ sư -> Group notification: reset-offsets --to-earliest --all-topics --execute | Định xử lý lại 12 record lỗi của một partition.
Group notification -> Group notification: offset mọi partition về đầu: 1,2 triệu record của 7 ngày
notification-service -> Group notification: đọc lại từ đầu
notification-service -> notification-service: OrderPlaced ORD-1 (5 ngày trước): kiểm tra sent_notifications | Không có khoá idempotent: gửi lại ngay.
notification-service -> Email provider: gửi lại email xác nhận ORD-1 | Lặp lại 1,2 triệu lần trong 40 phút ở hệ thống không có khoá.
note notification-service: có khoá (kind, orderId) đã ghi khi gửi lần đầu: INSERT xung đột, bỏ qua, không gửi
notification-service -> notification-service: chỉ 12 record chưa từng gửi thành công được gửi | Kết quả đúng như ý định ban đầu của kỹ sư.
```

Hệ quả thực tế: **mọi** consumer có tác dụng phụ ra ngoài phải có khoá idempotent theo nghiệp vụ, không phải vì nó hay bị trùng, mà vì các công cụ khôi phục sự cố đều giả định nó chịu được trùng.

### 3.5 Vỡ hợp đồng

Dữ liệu trong topic sống lâu hơn phiên bản code đã ghi nó. Một thay đổi phía producer (đổi tên field, thêm giá trị enum, đổi kiểu key, đổi tên class trong header kiểu) phá mọi consumer chưa sẵn sàng, cùng lúc, và tất cả record mới đều là poison message. Bán kính ảnh hưởng là **mọi consumer của topic**, và khắc phục cần cả hai phía. Phòng thủ nằm ở thời điểm thay đổi được viết (Schema Registry, test hợp đồng), không ở thời điểm chạy (bài [Thiết kế sự kiện](kafka-event-design-schema)).

### 3.6 Nguyên nhân chậm, sự cố nhanh

Nhiều sự cố Kafka là "hai sự kiện cách nhau hàng giờ":

- ISR co dần trong 3 giờ (đĩa xuống cấp), rồi leader chết: mất dữ liệu hoặc partition offline.
- Replication slot giữ WAL từ chiều hôm trước, đĩa primary đầy lúc 3 giờ sáng.
- Retention xoá dữ liệu trong khi consumer nghỉ lễ 9 ngày.
- `metadata.version`, `throttle`, quota bị quên từ lần thay đổi trước.

Cảnh báo phải nhắm vào **nguyên nhân chậm** (under-replicated kéo dài, WAL bị giữ, time lag gần retention, cấu hình lệch chuẩn), vì lúc sự cố nhanh xảy ra thường đã muộn.

### 3.7 Ba câu hỏi áp vào từng tầng khi điều tra

Mô hình tư duy ở mục 2 (dữ liệu ở đâu, vị trí ở đâu, ai chờ ai) trở thành một quy trình điều tra cụ thể khi áp vào từng tầng, theo thứ tự từ rẻ tới đắt:

1. **Dữ liệu còn trong log không?**
   - Log-start offset của partition so với committed offset của group (`kafka-get-offsets.sh --time -2` và `kafka-consumer-groups.sh --describe`). Committed nhỏ hơn log-start: retention đã xoá phần chưa đọc.
   - Có record của transaction bị huỷ không (đọc bằng consumer `read_uncommitted` so với `read_committed`).
   - Có partition nào offline, under-min-ISR không (dữ liệu mới có ghi được không).
2. **Vị trí của từng group ở đâu và có tiến không?**
   - Lag theo partition, và **committed offset có thay đổi trong 5–15 phút qua không**. Không tiến là kẹt (poison message, transaction treo, consumer chết); tiến chậm là chậm.
   - Committed offset có **lùi** không (ai đó reset, group bị xoá rồi tạo lại). Offset lùi là dấu hiệu chắc chắn sắp có xử lý lặp.
   - Committed offset có **nhảy vọt** không (`auto.offset.reset=latest` sau khi offset hết hạn hoặc ngoài retention). Nhảy vọt là dấu hiệu dữ liệu bị bỏ qua.
3. **Ai đang chờ ai?**
   - Producer chờ broker: `request-latency-avg`, `buffer-available-bytes`, `record-queue-time-avg`.
   - Broker chờ follower hoặc đĩa: phân rã `TotalTimeMs` (bài [Vận hành Kafka](kafka-operations-tuning) mục 4.4).
   - Consumer chờ phụ thuộc: trace của listener, thời gian câu lệnh database, độ trễ API ngoài.
   - Consumer chờ coordinator: rebalance, `CommitFailedException`.
   - Ứng dụng chờ Kafka: thread dump thấy thread HTTP nằm trong `KafkaProducer.send` (bộ đệm đầy, chờ metadata).

Hệ quả thực tế: các lệnh và truy vấn cho từng câu nên được chuẩn bị sẵn trong runbook, chạy được trong vài phút; nhiều sự cố kéo dài không phải vì khó sửa mà vì mất nửa giờ để biết nhìn vào đâu.

### 3.8 Vì sao sự cố Kafka được phát hiện muộn

Trong mười ca ở mục 4, sáu ca được phát hiện bởi con người (tổng đài, đội nghiệp vụ, đối soát) chứ không phải cảnh báo. Lý do lặp lại:

1. **Cảnh báo theo tổng, sự cố theo phần**: lag tổng của group thấp trong khi một partition đứng yên (4.2, 4.9). Tổng che giấu phần.
2. **Cảnh báo theo số lượng, tác động theo thời gian**: 900.000 record dưới ngưỡng 1 triệu nhưng là 20 phút trễ cho đơn hàng (4.1).
3. **Cảnh báo nguyên nhân chậm bị coi là nhiễu**: ISR shrink, đĩa 70%, WAL bị giữ kêu thường xuyên ở mức không ai xử lý, nên bị tắt hoặc chuyển vào kênh không ai đọc (4.3, 4.5, 4.10).
4. **Thành phần không có chủ**: task Kafka Connect `FAILED`, DLT không ai đọc, topic không có người sở hữu; cảnh báo không biết gửi cho ai (4.10).
5. **Sự cố im lặng không có tín hiệu**: dữ liệu bị bỏ qua không sinh lỗi, chỉ đối soát mới thấy (4.3, 4.6).
6. **Giám sát nằm cùng điểm lỗi**: exporter lag chạy trên chính cluster đang gặp sự cố, hoặc cảnh báo đi qua một hệ thống gửi thông báo cũng dùng Kafka; khi Kafka gặp vấn đề, kênh báo động cũng câm. Hệ thống cảnh báo cho Kafka phải có đường đi không phụ thuộc Kafka, và có cảnh báo "không nhận được metric" (dead man's switch).

Phòng ngừa tương ứng: cảnh báo theo **từng partition** cho trạng thái "không tiến"; theo **thời gian** cho lag; mỗi cảnh báo nguyên nhân chậm có **mức độ và người xử lý** rõ ràng (phiếu trong giờ làm việc, không phải bị bỏ qua); mỗi thành phần có **chủ sở hữu** trong danh mục; và **đối soát** cho mọi luồng mà mất dữ liệu có hậu quả tài chính.

Hệ quả thực tế: thời gian phát hiện thường dài hơn thời gian khắc phục. Đầu tư vào cảnh báo đúng chỗ giảm tác động của mọi loại sự cố, kể cả những loại chưa ai nghĩ tới.

## 4. Sử dụng trong thực tế: mười post-mortem

Mỗi ca theo cùng cấu trúc. Thời gian theo giờ Việt Nam; số liệu là của ShopNow.

### 4.1 Rebalance liên tục trong flash sale

**Tác động:** đơn đặt từ 20:05 tới 21:10 không được trừ kho đúng hạn; 3.400 đơn bị bán vượt tồn kho, phải huỷ và xin lỗi khách.

**Dòng thời gian:**
- 20:00 flash sale bắt đầu, tải gấp 6.
- 20:05 thời gian câu UPDATE tồn kho tăng từ 40 ms lên 700 ms.
- 20:12 log `inventory` bắt đầu có `consumer poll timeout has expired`; `rebalance_rate_per_hour` vượt 60.
- 20:20 lag 900.000 record; cảnh báo lag (theo số record, ngưỡng 1 triệu) chưa kêu.
- 20:41 tổng đài báo khách nhận email huỷ đơn; kỹ sư trực vào cuộc.
- 20:55 giảm `max.poll.records` 500 → 50, giảm consumer từ 12 xuống 6 để database hồi phục.
- 21:10 lag giảm đều; 21:35 về 0.

**Nguyên nhân gốc:** `max.poll.records × thời gian xấu nhất mỗi record` vượt `max.poll.interval.ms` dưới tải cao; vòng phản hồi ở mục 3.1. Yếu tố góp phần: assignor eager (mỗi rebalance dừng cả group), cảnh báo lag theo số record, không có timeout cho câu lệnh database.

**Phòng ngừa:** `max.poll.records` tính theo p99 xấu nhất; statement timeout 2 giây; `CooperativeStickyAssignor`; cảnh báo theo time lag và `rebalance_rate_per_hour`; diễn tập tải trước flash sale. Chi tiết: [Consumer group và rebalance](kafka-consumer-rebalancing).

### 4.2 Poison message chặn partition hai giờ

**Tác động:** đơn trên partition 5 của `order-events` (khoảng 1/24 tổng đơn) không được trừ kho, không có email trong 2 giờ 10 phút.

**Dòng thời gian:**
- 09:02 một bản deploy lỗi của `order-service` ghi 3 record JSON cụt (thiếu dấu đóng) trước khi bị rollback lúc 09:06.
- 09:02 `inventory` và `notification` log lỗi deserialize lặp lại liên tục trên partition 5, cùng offset.
- 09:10 log tăng 2 GB/giờ; không cảnh báo vì lag tổng của group thấp.
- 11:05 bộ phận kho phản hồi đơn không được xếp; kỹ sư tìm thấy partition 5 đứng yên.
- 11:12 lưu nội dung 3 record bằng console consumer, reset offset partition 5 qua 3 record đó cho hai group.
- 11:30 hai group bắt kịp; đơn bị trễ được xử lý.

**Nguyên nhân gốc:** consumer không có `ErrorHandlingDeserializer`; record không deserialize được làm `poll` lỗi mãi ở cùng offset. Yếu tố góp phần: cảnh báo lag theo tổng group, không có cảnh báo "partition không tiến".

**Phòng ngừa:** `ErrorHandlingDeserializer` và DLT cho mọi consumer (thư viện dùng chung bật mặc định); cảnh báo offset không tiến theo partition; test producer kiểm tra JSON hợp lệ. Chi tiết: [Xử lý lỗi consumer](kafka-error-handling).

### 4.3 Mất sự kiện thanh toán khi broker chết

**Tác động:** 37 giao dịch đã trừ tiền khách nhưng đơn ở trạng thái "chờ thanh toán"; 14 khách đặt lại và bị trừ tiền hai lần.

**Dòng thời gian:**
- Ngày trước, 23:00: đĩa broker 2 bắt đầu chậm; follower trên broker 2 và 4 tụt khỏi ISR một số partition; cảnh báo ISR shrink kêu ở kênh không ai theo dõi ban đêm.
- 02:13 broker 4 (leader của partition 7 `payment-events`, ISR chỉ còn chính nó) mất điện.
- 02:13 `unclean.leader.election.enable` của topic là `true` (đặt từ thời thử nghiệm); controller chọn broker 2 (ngoài ISR, thiếu các record cuối) làm leader.
- 02:14 producer `payment-service` (`acks=1`) tiếp tục ghi; các record trước đó chỉ có trên broker 4 bị mất khi broker 4 quay lại và cắt log theo leader mới.
- 09:30 đối soát hằng ngày với cổng thanh toán phát hiện 37 giao dịch thiếu sự kiện.

**Nguyên nhân gốc:** cấu hình độ bền sai ở ba chỗ: `acks=1`, `min.insync.replicas=1`, unclean election bật. Mỗi chỗ đủ để mất dữ liệu trong một kịch bản.

**Khắc phục:** phát lại 37 sự kiện từ dữ liệu cổng thanh toán; hoàn tiền 14 giao dịch trùng.

**Phòng ngừa:** chuẩn độ bền cho topic nghiệp vụ (RF 3, min ISR 2, unclean tắt, `acks=all`); job kiểm tra cấu hình hằng ngày; cảnh báo under-min-ISR trang trực; phía `payment-service` dùng outbox. Chi tiết: [Replication và ISR](kafka-replication-isr), [Producer không mất message](kafka-producer-reliability).

### 4.4 Hot partition do người bán lớn

**Tác động:** đơn của một người bán lớn và của khoảng 40 người bán nhỏ cùng partition bị xử lý chậm tới 3 giờ trong đợt khuyến mãi.

**Dòng thời gian:**
- 10:00 khuyến mãi của người bán S-42 bắt đầu; 35% đơn toàn sàn thuộc S-42.
- 10:20 lag partition 4 của `seller-order-events` tăng; các partition khác bình thường.
- 10:45 đội tăng consumer từ 6 lên 12: không cải thiện (partition 4 vẫn một consumer).
- 11:30 đội đề xuất tăng partition; bị bác vì phá thứ tự đơn đang xử lý.
- 12:10 triển khai bản vá: consumer của topic này xử lý song song theo `orderId` bên trong partition (thứ tự giữa các đơn của cùng người bán không cần).
- 13:05 lag về 0.

**Nguyên nhân gốc:** key `sellerId` cho topic mà thứ tự thật sự cần chỉ là theo đơn; phân bố key lệch.

**Phòng ngừa:** đổi key sang `orderId` qua topic mới; theo dõi tốc độ ghi và lag theo partition; review key khi tạo topic. Chi tiết: [Partition và thứ tự](kafka-partitioning-ordering).

### 4.5 Đầy đĩa broker

**Tác động:** broker 3 tự tắt; 180 partition mất một replica; 12 partition rơi dưới min ISR trong 25 phút, producer `acks=all` của các topic đó lỗi.

**Dòng thời gian:**
- Tuần trước: đội analytics tạo topic `page-views-raw` (RF 3, retention mặc định 7 ngày) ghi 30 MB/giây; không ai tính dung lượng.
- 03:40 cảnh báo đĩa 85% broker 3 kêu (broker 3 nhận nhiều leader của topic mới hơn do phân bổ lệch).
- 03:58 broker 3 log `No space left on device`, đánh dấu thư mục log offline và tắt.
- 04:05 kỹ sư trực giảm `retention.ms` của `page-views-raw` xuống 12 giờ; segment cũ bị xoá trên các broker còn lại trong 5 phút.
- 04:20 mở rộng đĩa broker 3, khởi động lại; 04:23 broker 3 bắt đầu bắt kịp.
- 05:10 under-replicated về 0.

**Nguyên nhân gốc:** topic mới không qua xem xét dung lượng; không có `retention.bytes`; phân bổ replica không đều.

**Phòng ngừa:** tạo topic qua quy trình có ước lượng dung lượng (bài [Lưu trữ](kafka-storage-retention) mục 4.5); `retention.bytes` cho topic tải khó đoán; cảnh báo 70% có người xử lý trong giờ làm việc; Cruise Control cân bằng đĩa.

### 4.6 Reset offset nhầm, gửi lại 1,2 triệu email

**Tác động:** 1,2 triệu email "Đặt hàng thành công" cũ được gửi lại trong 40 phút; nhà cung cấp email tạm khoá tài khoản vì tỉ lệ khiếu nại; email giao dịch thật bị gián đoạn 6 giờ.

**Dòng thời gian:**
- 15:02 kỹ sư muốn xử lý lại 12 record lỗi trên partition 9 của group `notification`; chạy `--reset-offsets --to-earliest --all-topics --execute` (sao chép từ một ghi chú cũ).
- 15:03 group bắt đầu đọc lại 7 ngày dữ liệu; `notification-service` không có khoá idempotent.
- 15:20 tổng đài nhận cuộc gọi đầu tiên.
- 15:43 scale `notification` về 0; tìm offset đúng từ bảng `--describe` trong log lúc 14:00 của job giám sát.
- 16:10 reset về offset đúng; xử lý 12 record lỗi bằng công cụ phát lại DLT.
- 21:30 nhà cung cấp email mở lại tài khoản.

**Nguyên nhân gốc:** consumer có tác dụng phụ không đảo ngược mà không có khoá idempotent; công cụ reset cho phép thao tác phạm vi rộng không cần xác nhận. Yếu tố góp phần: không có quy trình dry-run và người duyệt.

**Phòng ngừa:** khoá idempotent `(kind, orderId)` cho mọi thông báo (mục 3.4); reset offset chỉ qua script nội bộ bắt buộc chỉ định topic và partition, chạy dry-run, lưu offset cũ, có người thứ hai duyệt; xử lý vài record lỗi bằng phát lại DLT, không reset group. Chi tiết: [Offset và commit](kafka-offset-commit).

### 4.7 Thêm giá trị enum làm consumer chết

**Tác động:** `notification`, `loyalty` và `analytics` ngừng xử lý `order-events` trong 55 phút; 18.000 record vào DLT phải phát lại.

**Dòng thời gian:**
- 14:00 `order-service` deploy tính năng hoàn tiền một phần, phát `status = PARTIALLY_REFUNDED`.
- 14:01 ba consumer (Jackson, enum Java không có giá trị mặc định) lỗi deserialize với mọi sự kiện có giá trị mới; `ErrorHandlingDeserializer` đưa chúng vào DLT (nên partition không đứng), nhưng các sự kiện này không được xử lý.
- 14:15 cảnh báo DLT tăng đột biến kêu.
- 14:40 ba đội deploy consumer với `READ_UNKNOWN_ENUM_VALUES_USING_DEFAULT_VALUE` và giá trị `UNKNOWN`.
- 14:55 phát lại 18.000 record từ DLT.

**Nguyên nhân gốc:** thay đổi hợp đồng không được kiểm tra (JSON không có schema, không có test hợp đồng); enum không có giá trị dự phòng.

**Phòng ngừa:** Schema Registry với `FULL_TRANSITIVE` cho `order-events`; enum luôn có `UNKNOWN`; thêm giá trị enum theo thứ tự consumer trước. Điểm tốt của ca này: DLT và cảnh báo DLT đã giới hạn bán kính ảnh hưởng (không partition nào đứng). Chi tiết: [Thiết kế sự kiện và schema](kafka-event-design-schema).

### 4.8 Bộ đệm producer đầy làm sập API thanh toán

**Tác động:** API thanh toán trả lỗi 503 cho 100% request trong 11 phút; khoảng 2.600 khách không thanh toán được.

**Dòng thời gian:**
- 19:30 đội nền tảng thay đĩa broker 1 theo kế hoạch; khởi động lại cuốn chiếu bị chạy nhanh hơn quy trình, hai broker cùng đang bắt kịp.
- 19:31 độ trễ produce tăng; bộ đệm 32 MB của producer trong `payment-service` đầy.
- 19:31 `send()` chặn thread HTTP tới `max.block.ms` = 60 giây; 200 thread Tomcat lần lượt bị treo.
- 19:33 health check (dùng chung thread pool) lỗi; Kubernetes khởi động lại pod; pod mới lại treo.
- 19:42 cluster ổn định; API hồi phục.

**Nguyên nhân gốc:** gửi Kafka đồng bộ trên thread xử lý request với `max.block.ms` mặc định; health check phụ thuộc thread pool chung. Yếu tố góp phần: khởi động lại cuốn chiếu theo thời gian thay vì theo điều kiện.

**Phòng ngừa:** outbox cho `payment-events` (API không còn phụ thuộc Kafka); `max.block.ms` 2 giây ở những chỗ còn gửi trực tiếp; health check tách khỏi thread pool nghiệp vụ; quy trình khởi động lại theo điều kiện under-replicated. Chi tiết: [Producer không mất message](kafka-producer-reliability).

### 4.9 Transaction treo chặn consumer `read_committed`

**Tác động:** doanh thu theo giờ trên bảng điều khiển ban giám đốc đứng yên 4 giờ; một partition của `order-enriched` không được đọc.

**Dòng thời gian:**
- 01:10 một instance `order-enricher` bị kill giữa transaction trong lúc node Kubernetes bị thu hồi; trong cùng khoảng, một bản ghi tới broker muộn sau khi transaction đã bị huỷ (lỗi đã biết ở phiên bản client và broker đang dùng), để lại một transaction mở trên partition 11.
- 01:10 LSO của partition 11 đứng yên; `revenue-aggregator` (`read_committed`) không đọc thêm được gì từ partition này.
- 05:15 đội dữ liệu báo số liệu không cập nhật; cảnh báo "offset không tiến" chưa được bật cho group này.
- 05:30 `kafka-transactions.sh find-hanging` chỉ ra transaction mở từ 01:10; xác nhận producer không còn sống; `abort`.
- 05:31 LSO tiến lên; consumer bắt kịp trong 3 phút.

**Nguyên nhân gốc:** lỗi ở tầng transaction của phiên bản đang dùng, gặp khi instance chết không sạch; không có cảnh báo cho partition không tiến.

**Phòng ngừa:** nâng broker và client lên bản có các sửa lỗi transaction (KIP-890); cảnh báo `PartitionsWithLateTransactionsCount` và offset không tiến; runbook mục 4.6 bài [Exactly-once](kafka-exactly-once).

### 4.10 Replication slot của Debezium đầy đĩa PostgreSQL

**Tác động:** database `orders` ngừng nhận ghi trong 18 phút lúc 03:20; không ai đặt hàng được.

**Dòng thời gian:**
- 16:00 hôm trước: cập nhật cấu hình Kafka Connect làm connector `order-outbox` lỗi xác thực; task ở trạng thái `FAILED`; không có cảnh báo cho trạng thái task.
- 16:00–03:00 slot `debezium_order_outbox` không được đọc; PostgreSQL giữ 11 giờ WAL (~240 GB).
- 03:02 cảnh báo đĩa 85% trên primary; kỹ sư trực tìm nguyên nhân là WAL, chưa biết vì sao.
- 03:20 đĩa đầy; PostgreSQL ngừng ghi.
- 03:31 tìm thấy slot không hoạt động qua `pg_replication_slots`; quyết định xoá slot để giải phóng WAL.
- 03:38 database ghi lại được.
- 06:00 sửa xác thực, dựng lại connector với slot mới; phát bù các sự kiện outbox từ 16:00 hôm trước bằng job polling một lần (dòng outbox còn giữ 24 giờ).

**Nguyên nhân gốc:** replication slot giữ WAL không giới hạn khi connector dừng; không giám sát trạng thái connector và WAL bị giữ.

**Phòng ngừa:** `max_slot_wal_keep_size`; cảnh báo WAL bị giữ và `active = false`; cảnh báo task Connect `FAILED`; giữ dòng outbox 24 giờ để có nguồn phát bù. Chi tiết: [Outbox và CDC](kafka-outbox-cdc).

## 5. Bẫy thường gặp và sự cố khi xử lý sự cố

Những hành động "hợp lý" giữa sự cố mà làm tình hình tệ hơn:

### 5.1 Khởi động lại consumer liên tục

- **Triệu chứng:** lag tăng, đội restart pod; mỗi lần restart lag tăng nhanh hơn.
- **Nguyên nhân gốc:** mỗi lần restart là hai rebalance và một lô bị xử lý lại; nếu nguyên nhân là xử lý chậm, restart chỉ thêm tải.
- **Cách đúng:** chẩn đoán trước (runbook ở bài [Vận hành Kafka](kafka-operations-tuning) mục 4.2); giảm tải đầu vào nếu đang có vòng phản hồi.

### 5.2 Tăng partition giữa sự cố

- **Triệu chứng:** lag cao, đội tăng partition; lag không đổi, thêm sự cố thứ tự.
- **Nguyên nhân gốc:** nút thắt không phải số partition; tăng partition đổi vị trí key trong khi partition cũ còn lag.
- **Cách đúng:** tăng partition là thay đổi có kế hoạch, sau sự cố.

### 5.3 Xoá consumer group hoặc topic để "làm lại từ đầu"

- **Triệu chứng:** xoá group để hết lỗi; group tạo lại theo `auto.offset.reset` và bỏ qua (latest) hoặc xử lý lại toàn bộ (earliest).
- **Cách đúng:** reset offset có chủ đích về vị trí đã biết; ghi lại offset trước mọi thao tác.

### 5.4 Xoá file segment bằng tay khi đĩa đầy

- **Triệu chứng:** xoá file `.log` cũ trên broker để giải phóng đĩa; broker khởi động lại báo lỗi chỉ mục, partition không lên.
- **Cách đúng:** giảm `retention.ms` hoặc `retention.bytes` của topic để Kafka tự xoá; dùng `kafka-delete-records.sh`; mở rộng đĩa.

### 5.5 Bật unclean election để "cho xong"

- **Triệu chứng:** partition offline, bật unclean election toàn broker; partition lên lại, mất dữ liệu ở nhiều partition khác về sau mà không ai nhớ đã bật.
- **Cách đúng:** nếu chấp nhận mất dữ liệu, chạy `kafka-leader-election.sh --election-type unclean` cho **đúng partition** đó, ghi nhận quyết định; không đổi cấu hình mặc định.

### 5.6 Sửa triệu chứng mà không có post-mortem

- **Triệu chứng:** cùng loại sự cố lặp lại mỗi quý với đội khác.
- **Cách đúng:** mỗi sự cố có tác động người dùng có post-mortem, việc phòng ngừa có người chịu trách nhiệm, và bài học đưa vào thư viện dùng chung hoặc checklist (mục 7).

:::pitfall Coi "không có lỗi trong log" là "không có sự cố"
Phần lớn sự cố Kafka nghiêm trọng (bỏ qua dữ liệu do reset offset, retention, key null, nuốt ngoại lệ) không sinh dòng lỗi nào. Cảnh báo theo trạng thái và đối soát với nguồn sự thật là cách duy nhất phát hiện chúng; thiếu hai thứ đó, người phát hiện đầu tiên sẽ là khách hàng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Các quyết định khó giữa sự cố, và cách ShopNow chọn:

| Tình huống | Lựa chọn A | Lựa chọn B | Chọn khi |
|---|---|---|---|
| Partition offline, ISR chết hết | Chờ replica ISR quay lại (không mất dữ liệu) | Unclean election (có leader ngay, mất dữ liệu) | A cho dữ liệu nghiệp vụ; B cho log, metric, sau khi ghi nhận |
| Poison message chặn partition | Bỏ qua record (lưu lại trước) | Sửa code consumer rồi chạy lại | A khi tác động lớn; B khi sửa nhanh và record quan trọng |
| Đĩa database sắp đầy vì slot | Xoá slot (database sống, phải phát bù) | Chờ sửa connector (rủi ro database dừng) | A khi không chắc sửa kịp; có nguồn phát bù |
| Lag lớn sau sự cố phụ thuộc | Cho consumer đuổi kịp hết tốc độ | Giới hạn tốc độ đuổi kịp | B khi đuổi kịp làm chậm cluster hoặc phụ thuộc |
| Dữ liệu sai đã phát | Phát sự kiện sửa (bù trừ) | Cắt bỏ phần log sai | A mặc định; B khi dữ liệu sai gây hại khi đọc lại |
| Trùng lặp đã xảy ra | Đối soát và bù trừ | Phát lại toàn bộ | A; phát lại chỉ khi consumer idempotent |

Không có lựa chọn nào luôn đúng; điều quan trọng là quyết định được **ghi nhận** (ai, lúc nào, vì sao) để post-mortem đánh giá được và để phần dữ liệu bị ảnh hưởng được xử lý về sau.

## 7. Vận hành production: checklist trước khi lên production

ShopNow dùng checklist này trong review cho mọi topic, producer, consumer mới. Mỗi dòng gắn với ít nhất một post-mortem ở mục 4.

**Topic**

- RF 3, `min.insync.replicas=2`, unclean election tắt (4.3).
- Số partition có lý do (song song, thông lượng, dư 1–2 năm); key ghi rõ và là đơn vị thứ tự thật (4.4).
- Retention theo nghiệp vụ, dài hơn thời gian dừng tối đa của consumer; `retention.bytes` nếu tải khó đoán; ước lượng dung lượng đã duyệt (4.5).
- Schema đăng ký, chế độ tương thích `FULL_TRANSITIVE` hoặc `BACKWARD_TRANSITIVE`; enum có giá trị dự phòng (4.7).
- Có chủ sở hữu, có danh sách consumer đã biết.

**Producer**

- `acks=all`, `enable.idempotence=true` tường minh; test khoá cấu hình (4.3).
- Sự kiện phải khớp database đi qua outbox; không gửi Kafka trên thread request với `max.block.ms` mặc định (4.8).
- Kết quả `send` được xử lý; metric lỗi có cảnh báo.
- Key luôn có (trừ topic được phép); payload là integration event, không phải entity.

**Consumer**

- `ErrorHandlingDeserializer`, backoff có giới hạn, DLT cùng số partition, cảnh báo DLT (4.2, 4.7).
- `max.poll.records × thời gian xấu nhất` nhỏ hơn hẳn `max.poll.interval.ms`; timeout cho mọi lời gọi ra ngoài; `CooperativeStickyAssignor` hoặc KIP-848 (4.1).
- Idempotent theo khoá nghiệp vụ, bắt buộc nếu có tác dụng phụ ra ngoài (4.6).
- `auto.offset.reset` quyết định có chủ đích; `read_committed` nếu topic có transaction (4.9).
- SLO time lag khai báo; cảnh báo offset không tiến theo partition (4.2, 4.9).
- Số pod × concurrency không vượt số partition; tắt pod sạch sẽ.

**Vận hành**

- Runbook cho từng cảnh báo trang trực; script reset offset có dry-run và người duyệt (4.6).
- Đối soát định kỳ với nguồn sự thật cho luồng quan trọng.
- Với CDC: giới hạn WAL của slot, cảnh báo slot và trạng thái task (4.10).
- Đã diễn tập: mất broker, consumer chết giữa lô, poison message, phụ thuộc chậm.

## 8. Góc phỏng vấn

:::interview "Kể một sự cố Kafka trên production bạn từng gặp hoặc biết: phân tích nguyên nhân và cách phòng tránh."
Chọn một ca và kể theo cấu trúc post-mortem: tác động có số liệu, dòng thời gian (khi nào bắt đầu, khi nào phát hiện, qua đâu), nguyên nhân gốc tới mức quyết định thiết kế, khắc phục, và việc phòng ngừa. Ví dụ rebalance liên tục trong flash sale: database chậm làm một lô 500 record vượt `max.poll.interval.ms`, consumer bị loại, rebalance eager dừng cả group, lô bị xử lý lại làm database chậm hơn, thành vòng phản hồi; cảnh báo lag theo số record nên phát hiện muộn. Cắt vòng bằng giảm `max.poll.records` và số consumer; phòng ngừa bằng tính tham số theo p99, statement timeout, cooperative assignor, cảnh báo theo time lag và tỉ lệ rebalance. Điểm cộng: nêu yếu tố góp phần, cách phát hiện sớm hơn, và bài học đưa vào checklist chung.
:::

:::interview "Consumer group bị reset offset về đầu và gửi lại hàng triệu thông báo: điều gì sai và thiết kế lại thế nào?"
Hai lỗi chồng nhau: thao tác vận hành phạm vi quá rộng (reset `--to-earliest --all-topics` để xử lý vài record) không có dry-run, người duyệt hay lưu offset cũ; và consumer có tác dụng phụ không đảo ngược mà không idempotent, trong khi mọi cơ chế khôi phục của Kafka (rebalance, retry, reset, phát lại DLT) đều giao lại message. Khắc phục: scale consumer về 0, reset về offset đúng từ bản ghi trước đó, xử lý vài record lỗi qua phát lại DLT. Thiết kế lại: khoá idempotent theo nghiệp vụ (ví dụ `(loại thông báo, orderId)`) ghi trước khi gửi, kèm idempotency key cho nhà cung cấp; script reset nội bộ bắt buộc chỉ định topic và partition, dry-run, lưu offset; đọc lại bằng group riêng thay vì động vào group chính; cảnh báo khi committed offset lùi.
:::

## Key takeaways

- Sự cố Kafka thường im lặng, lan rộng qua tài nguyên dùng chung, và có nguyên nhân chậm xảy ra từ trước hàng giờ.
- Cắt vòng phản hồi bằng giảm tải đầu vào trước, rồi mới khôi phục.
- Mọi cơ chế khôi phục của Kafka đều giao lại message: consumer có tác dụng phụ phải idempotent.
- Cảnh báo theo trạng thái (offset không tiến, under-min-ISR, WAL bị giữ, DLT) và đối soát với nguồn sự thật, không chờ lỗi trong log.
- Viết post-mortem không đổ lỗi, có việc phòng ngừa cụ thể, và đưa bài học vào checklist trước khi lên production.
