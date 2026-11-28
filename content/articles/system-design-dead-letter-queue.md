---
id: art-system-design-dead-letter-queue
slug: system-design-dead-letter-queue
title: "Dead letter queue chuyên sâu: phân loại lỗi, giữ thứ tự theo khoá, redrive an toàn"
summary: "Vận hành dead letter queue như một quy trình: phân loại lỗi, DLQ trên Kafka, RabbitMQ và SQS, nội dung một dead letter, đỗ theo khoá để giữ thứ tự, redrive an toàn có giới hạn, sở hữu và cảnh báo."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 33
tags: [dead-letter-queue, dlq, poison-message, redrive, kafka, rabbitmq, sqs]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-77, q-system-design-78]
relatedArticles: [system-design-message-queues, system-design-retry-pattern]
---

Bật dead letter queue chỉ mất một dòng cấu hình. Khó là những gì xảy ra sau đó: ai xem các message nằm trong đó, làm sao biết 40.000 message lỗi thực ra là cùng một lỗi, đưa chúng về xử lý lại thế nào mà không làm sập database hay gửi lại email, và làm sao chuyển một message sang DLQ mà không phá thứ tự của các message sau nó. Bài [Message queue](system-design-message-queues) giới thiệu DLQ như một phần của consumer. Bài này coi DLQ là một quy trình vận hành hoàn chỉnh: từ lúc quyết định message nào vào DLQ, tới lúc nó được sửa, phát lại hoặc huỷ có ghi nhận.

## 1. Tổng quan: DLQ là gì và tại sao khó làm đúng

Mục này trả lời: DLQ giải quyết vấn đề gì, tại sao "đã bật DLQ" chưa đủ, và khi nào không nên dùng DLQ.

### 1.1 Vấn đề cần giải quyết

Hệ thống đơn hàng của **ShopNow** dùng Kafka giữa các service, SQS cho hàng đợi gửi email, và RabbitMQ cho hàng đợi xuất hoá đơn. Mọi consumer đều "có DLQ". Năm sự cố trong một quý cho thấy chừng đó chưa đủ:

- **DLQ không ai xem.** Topic `order-events.shipping.DLT` tích luỹ 41.000 message trong ba tuần. Mỗi message là một đơn chưa được tạo vận đơn. Không có cảnh báo; khách hàng phát hiện trước đội kỹ thuật.
- **Redrive làm sập hệ thống.** Sau khi sửa lỗi, một kỹ sư chuyển toàn bộ 41.000 message về topic gốc cùng lúc. Shipping service nhận lượng việc bằng ba ngày bình thường trong vài phút, connection pool cạn, đơn mới cũng không xử lý được.
- **DLQ phá thứ tự.** Sự kiện `OrderPaid` của đơn 5001 lỗi và vào DLQ; `OrderShipped` của cùng đơn tới sau và được xử lý. Khi `OrderPaid` được redrive, nó ghi đè trạng thái đơn về "đã thanh toán", sau khi đơn đã giao.
- **Message hết hạn trong DLQ.** Hàng đợi email trên SQS giữ message 4 ngày, DLQ cũng 4 ngày. Message đã nằm ở hàng đợi gốc 3 ngày trước khi vào DLQ thì chỉ còn một ngày trong DLQ (với hàng đợi standard, thời điểm hết hạn tính từ lúc message vào hàng đợi gốc). Một đợt lỗi rơi vào cuối tuần làm mất email xác nhận của hàng nghìn đơn.
- **Poison message lặp vô hạn.** Hàng đợi hoá đơn trên RabbitMQ (classic queue) không đặt dead letter exchange; consumer `nack` với `requeue=true` khi gặp lỗi. Một message không parse được quay vòng hàng triệu lần, chiếm CPU của consumer và làm các message khác chậm.

### 1.2 Dead letter queue là gì

**Dead letter queue** (DLQ, với Kafka thường gọi là **dead letter topic**, DLT) là nơi chứa những message mà consumer **không xử lý được sau số lần thử cho phép**, hoặc biết chắc là thử lại vô ích. Chuyển message sang DLQ có hai mục đích:

1. **Gỡ chặn luồng chính**: message lỗi không còn giữ chỗ trong hàng đợi gốc, các message sau được xử lý tiếp.
2. **Giữ lại để xử lý sau**: message không bị mất; con người hoặc công cụ có thể điều tra, sửa, rồi đưa về xử lý lại (**redrive**) hoặc huỷ có ghi nhận.

Điều quan trọng nhất: **mỗi message trong DLQ là một việc nghiệp vụ chưa xong**. Một đơn chưa có vận đơn, một email chưa gửi, một hoá đơn chưa xuất. DLQ là danh sách việc tồn đọng, không phải thùng rác.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới bưu cục. Thư không giao được (sai địa chỉ, người nhận đi vắng sau ba lần) không bị vứt đi, cũng không được nhân viên giao lại mãi mãi. Nó được chuyển vào **phòng thư lưu**, có ghi lý do ("không có số nhà"), ngày, số lần giao. Nhân viên phòng thư lưu tra cứu, sửa địa chỉ nếu được, rồi đưa thư vào lại luồng phát; thư không thể xử lý thì trả lại người gửi có biên bản.

Phép so sánh đúng ở chỗ: thư lỗi được tách ra để luồng phát chạy tiếp, có ghi lý do, và có người phụ trách. Nó thiếu những gì làm DLQ khó: bưu cục không phải lo thứ tự giữa các thư của cùng người nhận, và không bao giờ nhận lại 41.000 thư lưu trong năm phút.

**Vị trí trong hệ thống.**

```text
                       ┌──── lỗi tạm thời: thử lại có backoff (giới hạn số lần, thời gian) ──┐
                       ▼                                                                     │
 Hàng đợi gốc ──▶ Consumer ──▶ phân loại lỗi ──┬── thành công ──▶ commit/ack                  │
                                               ├── lỗi tạm thời ─────────────────────────────┘
                                               ├── hết lượt thử / lỗi vĩnh viễn ──▶ DLQ
                                               └── message không còn ý nghĩa ──▶ bỏ qua, có ghi nhận
 DLQ ──▶ cảnh báo ──▶ phân nhóm, điều tra ──▶ sửa code/dữ liệu ──▶ redrive có giới hạn
                                                               └──▶ huỷ có ghi nhận
```

### 1.3 Dùng để làm gì

- **Không để một message chặn cả hàng đợi** (poison message) mà vẫn không làm mất nó.
- **Ngăn vòng thử lại vô hạn** tốn tài nguyên và che các message khác.
- **Gom lỗi để điều tra**: 41.000 message lỗi thường chỉ là vài nhóm lỗi.
- **Phục hồi sau sự cố**: sửa xong lỗi, đưa các message về xử lý lại thay vì yêu cầu bên gửi gửi lại.
- **Kiểm toán**: biết chính xác việc nào chưa xong và vì sao.

### 1.4 Vì sao dùng DLQ (và khi nào không)

| Cách xử lý message lỗi | Ưu | Nhược |
|---|---|---|
| Thử lại mãi (chặn) | Không mất, giữ thứ tự | Một message chặn cả partition/hàng đợi |
| Bỏ qua và ghi log | Đơn giản, luồng chạy tiếp | Mất việc nghiệp vụ, khó phục hồi |
| DLQ | Luồng chạy tiếp, không mất | Cần quy trình xem, redrive; có thể phá thứ tự |

**Khi nào không nên dùng DLQ (hoặc dùng khác đi):**

- **Luồng cần thứ tự tuyệt đối và mọi message phụ thuộc message trước** (sổ cái, nhật ký thay đổi để đồng bộ): chuyển một message đi rồi xử lý tiếp là sai. Dừng consumer (hoặc đỗ cả khoá, mục 3.4) và báo động.
- **Lỗi do phụ thuộc chung sự cố** (database chết, đối tác ngừng): mọi message sẽ lỗi; đổ tất cả vào DLQ chỉ chuyển vấn đề sang chỗ khác. Tạm dừng consumer và chờ phụ thuộc hồi phục.
- **Message có hạn dùng ngắn** (vị trí tài xế, giá realtime): message cũ vô nghĩa khi xử lý lại; bỏ qua có đếm metric là đủ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Message queue](system-design-message-queues) (ack, giao lại, DLQ cơ bản), [Retry pattern](system-design-retry-pattern) (backoff, lỗi nào nên thử lại).

- **Mục 2**: thuật ngữ và mô hình tư duy "DLQ là backlog có chủ".
- **Mục 3**: phân loại lỗi, DLQ trên Kafka, RabbitMQ và SQS, nội dung một dead letter, giữ thứ tự bằng đỗ theo khoá, redrive an toàn, sở hữu và vòng đời.
- **Mục 4**: phân loại lỗi trong code, DLT có metadata đầy đủ, bảng dead letter và đỗ theo khoá trên PostgreSQL, công cụ redrive, cấu hình SQS và RabbitMQ, cảnh báo.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được luồng lỗi cho một consumer từ đầu tới cuối: message nào thử lại, message nào vào DLQ, DLQ chứa gì, ai được báo, và redrive thế nào cho an toàn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Poison message** | Message luôn làm consumer lỗi, thử lại bao nhiêu cũng vậy | JSON hỏng, thiếu trường bắt buộc |
| **DLQ / DLT** | Hàng đợi/topic chứa message không xử lý được | `order-events.shipping.DLT` |
| **Dead letter exchange (DLX)** | Exchange RabbitMQ nhận message bị dead-letter | `x-dead-letter-exchange: dlx` |
| **Redrive** | Đưa message từ DLQ về xử lý lại | SQS `StartMessageMoveTask` |
| **maxReceiveCount** | Số lần SQS giao một message trước khi chuyển sang DLQ | `5` |
| **Delivery limit** | Số lần giao tối đa của quorum queue RabbitMQ | Mặc định `20` từ RabbitMQ 4.0 |
| **Fingerprint** | Dấu nhận dạng nhóm lỗi (loại ngoại lệ + vị trí lỗi) | `a1f3` = `AddressParseException` ở `AddressParser:88` |
| **Đỗ theo khoá** (park) | Khi một message của khoá K vào DLQ, các message sau của K cũng bị giữ lại | Đơn 5001 bị đỗ tới khi `OrderPaid` được sửa |
| **Triage** | Phân loại và quyết định xử lý các message trong DLQ | Nhóm theo fingerprint, gán người |

**Mô hình tư duy: DLQ là một backlog có chủ, có hạn, có quy trình.**

```text
 Mỗi DLQ cần trả lời được 5 câu hỏi trước khi bật:
   1. Ai sở hữu?          → một đội cụ thể (thường là đội của consumer), có người trực
   2. Ai được báo, khi nào? → cảnh báo theo số lượng VÀ tuổi message cũ nhất
   3. Message chứa gì?     → payload gốc + đủ metadata để điều tra và phát lại (mục 3.3)
   4. Giữ bao lâu?         → lâu hơn thời gian phát hiện + sửa lỗi xấu nhất (kể cả cuối tuần)
   5. Đưa về thế nào?      → công cụ redrive có giới hạn tốc độ, có lọc, có ghi nhận (mục 3.5)
 Thiếu câu nào, DLQ sẽ thành nơi message đi vào và không bao giờ ra.
```

Năm sự cố của ShopNow ở mục 1.1 tương ứng với việc thiếu câu trả lời cho câu 2, 5, 3 (thiếu khoá và thứ tự), 4 và việc không có DLQ.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: phân loại lỗi, DLQ trên ba broker, nội dung một dead letter, giữ thứ tự bằng đỗ theo khoá, redrive an toàn, và vòng đời của một dead letter.

### 3.1 Phân loại lỗi: message nào đi đâu

Quyết định quan trọng nhất xảy ra **trước** DLQ: consumer gặp lỗi thì làm gì. Ba loại lỗi, ba cách xử lý:

| Loại lỗi | Ví dụ | Thử lại có ích? | Xử lý |
|---|---|---|---|
| **Tạm thời** (transient) | Timeout, mất kết nối, HTTP 503, deadlock, `429` | Có | Thử lại có backoff, giới hạn; hết lượt thì DLQ |
| **Vĩnh viễn** (permanent) | JSON hỏng, thiếu trường, vi phạm quy tắc nghiệp vụ, HTTP 400/422 | Không | DLQ ngay, không chờ |
| **Không còn ý nghĩa** | Sự kiện của đơn đã huỷ, bản cập nhật cũ hơn dữ liệu hiện có | Không cần | Bỏ qua, đếm metric |
| **Phụ thuộc chung sự cố** | Database chính chết, mọi lời gọi đối tác lỗi | Có, sau khi hồi phục | Tạm dừng consumer, không đổ vào DLQ |

Hai điểm hay bị bỏ sót:

1. **Lỗi không xác định** (một `RuntimeException` chưa từng gặp) nên được coi là tạm thời với số lần thử nhỏ, rồi vào DLQ. Coi nó là vĩnh viễn thì một lỗi mạng hiếm gặp cũng đẩy message vào DLQ; coi là tạm thời vô hạn thì poison message chặn mãi.
2. **Phân biệt "một message lỗi" với "mọi message lỗi"**. Nếu tỉ lệ lỗi vượt ngưỡng (ví dụ 50% trong một phút), vấn đề không nằm ở message mà ở phụ thuộc. Đổ hàng nghìn message vào DLQ trong lúc database chết tạo ra một đợt redrive khổng lồ không cần thiết. Circuit breaker của phụ thuộc (bài [Circuit breaker](system-design-circuit-breaker)) nên **tạm dừng** consumer thay vì để từng message thất bại.

**Hệ quả thực tế:** viết bảng phân loại ngoại lệ dùng chung cho mọi consumer, và kết nối trạng thái của phụ thuộc với việc tạm dừng consumer.

### 3.2 DLQ trên Kafka, RabbitMQ và SQS

Ba broker phổ biến hỗ trợ DLQ theo ba cách rất khác nhau:

| | Kafka | RabbitMQ | Amazon SQS |
|---|---|---|---|
| DLQ có sẵn trong broker | Không: ứng dụng tự gửi sang topic DLT | Có: dead letter exchange (DLX) | Có: redrive policy |
| Khi nào message bị chuyển | Khi code consumer quyết định (ví dụ hết lượt thử của error handler) | `reject`/`nack` với `requeue=false`, hết TTL, hàng đợi đầy, vượt delivery limit (quorum queue) | Số lần nhận vượt `maxReceiveCount` |
| Đếm số lần thử | Ứng dụng tự đếm (error handler giữ trong bộ nhớ hoặc header) | Quorum queue đếm số lần giao; header `x-death` ghi lý do và số lần | Broker đếm `ApproximateReceiveCount` |
| Metadata lỗi | Ứng dụng tự thêm header (Spring Kafka thêm sẵn tên ngoại lệ, topic, partition, offset gốc) | `x-death`: lý do (`rejected`, `expired`, `maxlen`, `delivery_limit`), hàng đợi gốc, thời điểm | Không có lý do lỗi; chỉ có số lần nhận |
| Redrive | Ứng dụng tự đọc DLT và gửi lại | Ứng dụng tự đọc và publish lại (hoặc shovel) | Có sẵn: `StartMessageMoveTask` chuyển message về hàng đợi gốc |
| Giữ thứ tự | Trong partition; DLT nên cùng số partition | Không đảm bảo sau dead-letter | FIFO: DLQ cũng phải là FIFO |

Một số chi tiết đáng nhớ:

- **RabbitMQ classic queue không có giới hạn số lần giao.** Consumer `nack` với `requeue=true` khi lỗi sẽ nhận lại message mãi (sự cố hoá đơn của ShopNow). Quorum queue có delivery limit (mặc định 20 từ RabbitMQ 4.0); vượt giới hạn thì message bị dead-letter nếu có DLX, **bị xoá** nếu không có.
- **SQS standard: thời điểm hết hạn của message tính từ lúc vào hàng đợi gốc**, không reset khi chuyển sang DLQ. Retention của DLQ phải dài hơn của hàng đợi gốc (SQS cho tối đa 14 ngày). Với hàng đợi FIFO thì thời điểm vào hàng được reset khi chuyển sang DLQ.
- **Kafka không biết "message lỗi" là gì**: toàn bộ logic nằm ở consumer. Đổi lại, nó linh hoạt nhất: ứng dụng quyết định header, key, partition của message trong DLT.

**Hệ quả thực tế:** đừng giả định DLQ ở mọi broker giống nhau; kiểm tra từng broker về điều kiện chuyển, metadata, retention và cách redrive.

### 3.3 Nội dung của một dead letter

Một dead letter chỉ chứa payload là gần như vô dụng khi điều tra. Mỗi dead letter nên mang:

| Nhóm | Trường | Dùng để |
|---|---|---|
| Message gốc | Payload **dạng byte gốc**, header gốc, key | Phát lại nguyên vẹn, kể cả khi không deserialize được |
| Vị trí gốc | Topic/hàng đợi, partition, offset (hoặc message id) | Truy ngược, chống trùng khi lưu DLQ |
| Lỗi | Lớp ngoại lệ, thông điệp, stack trace rút gọn, **fingerprint** | Phân nhóm, điều tra |
| Ngữ cảnh | Consumer group, phiên bản consumer (git sha), số lần thử, thời điểm lỗi đầu tiên và cuối cùng | Biết lỗi có phải do bản deploy mới |
| Truy vết | Correlation id, trace id | Lần theo luồng nghiệp vụ |

**Fingerprint** là chìa khoá để xử lý số lượng lớn: hash của lớp ngoại lệ và vài frame đầu tiên của stack trace (không gồm thông điệp, vì thông điệp thường chứa id khác nhau). 41.000 message trong DLQ của ShopNow chỉ có ba fingerprint: 40.800 message cùng một lỗi parse địa chỉ (do bản deploy mới), 190 message thiếu mã tỉnh, 10 message lỗi khác. Đội sửa một lỗi là giải quyết 99,5%.

Payload phải là **byte gốc**: nếu lỗi là deserialize, consumer không có object để serialize lại; nếu consumer serialize lại object đã parse, các trường nó không biết sẽ mất.

**Hệ quả thực tế:** chuẩn hoá metadata của dead letter cho mọi consumer, và luôn tính fingerprint để phân nhóm.

### 3.4 Giữ thứ tự: đỗ theo khoá

Chuyển một message sang DLQ rồi xử lý tiếp các message sau của **cùng thực thể** có thể làm sai dữ liệu. Sơ đồ dưới đây theo sự cố đơn 5001 của ShopNow, khi đã sửa bằng cách đỗ theo khoá.

```flow
title: Đỗ theo khoá: message sau của cùng đơn bị giữ lại cho tới khi message lỗi được xử lý
actors: Kafka order-events, Shipping consumer, Bảng dead_letters, Bảng parked_keys
Kafka order-events -> Shipping consumer: offset 10 OrderPaid (key 5001)
Shipping consumer -> Bảng dead_letters: lưu offset 10, reason FAILED | Lỗi vĩnh viễn: địa chỉ không parse được.
Shipping consumer -> Bảng parked_keys: đỗ khoá 5001
Kafka order-events -> Shipping consumer: offset 11 OrderPaid (key 5002)
Shipping consumer -> Shipping consumer: 5002 không bị đỗ, xử lý bình thường
Kafka order-events -> Shipping consumer: offset 12 OrderShipped (key 5001)
Shipping consumer -> Bảng dead_letters: lưu offset 12, reason PARKED_BEHIND | Không xử lý: khoá 5001 đang bị đỗ.
note: Sau khi sửa lỗi, redrive khoá 5001 theo thứ tự offset 10 rồi 12, rồi bỏ đỗ khoá
```

Các bước:

1. Khi message của khoá K vào DLQ vì lỗi, ghi K vào danh sách **khoá bị đỗ** của consumer group.
2. Với mỗi message mới, kiểm tra khoá có bị đỗ không. Nếu có, **không xử lý**: lưu message vào DLQ với lý do "đỗ phía sau" (`PARKED_BEHIND`), rồi đi tiếp.
3. Khi redrive khoá K, phát lại **mọi** dead letter của K theo thứ tự (partition, offset), rồi bỏ đỗ K.

Đã chạy thử trên PostgreSQL 16: đơn 5001 có hai dead letter (offset 10 `FAILED`, offset 12 `PARKED_BEHIND`), message trùng của offset 12 sau rebalance bị khoá duy nhất chặn, redrive lấy ra đúng thứ tự `10:OrderPaid, 12:OrderShipped`, sau đó bảng khoá bị đỗ rỗng.

Cái giá: danh sách khoá bị đỗ phải được kiểm tra với **mọi** message (một truy vấn theo khoá chính, hoặc cache trong bộ nhớ có cập nhật), và các khoá bị đỗ lâu cần được cảnh báo riêng: mỗi khoá là một khách hàng đang có đơn bị treo.

Với các luồng không cần thứ tự theo thực thể (gửi email, ghi log phân tích), không cần đỗ theo khoá.

**Hệ quả thực tế:** nếu consumer cần thứ tự theo khoá, DLQ phải hiểu khoá: đỗ cả khoá, redrive cả khoá theo thứ tự.

### 3.5 Redrive an toàn

Redrive là thao tác nguy hiểm nhất trong vòng đời DLQ, vì nó dồn một lượng việc lớn vào hệ thống vừa có sự cố. Sơ đồ dưới đây so sánh redrive ồ ạt của ShopNow với redrive có kiểm soát.

```flow
title: Redrive ồ ạt làm sập consumer, so với redrive theo nhóm có giới hạn tốc độ
actors: Kỹ sư, Công cụ redrive, Topic gốc, Shipping consumer
Kỹ sư -> Topic gốc: (cách sai) chuyển 41.000 message cùng lúc
Topic gốc -> Shipping consumer: 41.000 message cạnh tranh với đơn mới | Connection pool cạn, đơn mới cũng chậm.
Kỹ sư -> Công cụ redrive: (cách đúng) chọn fingerprint a1f3, chạy thử 20 message
Công cụ redrive -> Shipping consumer: 20 message tới topic retry riêng | Kiểm tra: 20/20 thành công với bản sửa.
Kỹ sư -> Công cụ redrive: redrive phần còn lại, 50 message/giây
Công cụ redrive -> Shipping consumer: đều đặn 50/giây, dừng tự động nếu tỉ lệ lỗi vượt 5%
note: Mỗi message redrive mang redrive_count; vượt 3 lần thì không cho redrive tự động nữa
```

Các nguyên tắc:

1. **Sửa trước, redrive sau.** Redrive khi lỗi chưa được sửa chỉ đưa message quay vòng về DLQ.
2. **Lọc theo nhóm**: redrive theo fingerprint, theo khoảng thời gian, theo khoá; không phải "tất cả".
3. **Chạy thử một mẫu nhỏ** trước, kiểm tra kết quả.
4. **Giới hạn tốc độ** và **dừng tự động** khi tỉ lệ lỗi tăng.
5. **Đi đường riêng nếu được**: gửi vào topic/hàng đợi redrive riêng do một consumer riêng xử lý, để không chen với luồng chính; hoặc gửi về topic gốc nếu lượng nhỏ.
6. **Consumer phải idempotent**: message redrive có thể đã được xử lý một phần ở lần trước (bài [Idempotency](system-design-idempotency)).
7. **Đếm số lần redrive** trong header; vượt ngưỡng thì chỉ người mới quyết định được.
8. **Xem lại message còn hợp lệ không**: email xác nhận đơn của ba tuần trước có thể không còn nên gửi; đơn đã bị khách huỷ thì không tạo vận đơn.

**Hệ quả thực tế:** redrive là một công cụ có giao diện (lọc, chạy thử, giới hạn tốc độ, ghi nhận), không phải một câu lệnh chuyển toàn bộ.

### 3.6 Vòng đời và sở hữu

Mỗi dead letter đi qua một vòng đời rõ ràng:

```text
 NEW ──(triage: nhóm theo fingerprint, gán người)──▶ đang điều tra
   ├──▶ REDRIVEN   (đã sửa lỗi, đưa về xử lý lại thành công)
   ├──▶ DISCARDED  (không còn ý nghĩa; ghi người quyết định và lý do)
   └──▶ RESOLVED_MANUALLY (xử lý tay ngoài hệ thống, ví dụ gọi điện cho khách)
```

Quy trình đi kèm:

1. **Cảnh báo theo hai chỉ số**: số lượng message mới trong DLQ (lỗi đang xảy ra) và **tuổi của message cũ nhất** (lỗi bị bỏ quên). Một DLQ có 3 message nhưng message cũ nhất đã 10 ngày là vấn đề, dù số lượng nhỏ.
2. **Một đội sở hữu**, thường là đội của consumer, có trong lịch trực.
3. **Mục tiêu thời gian xử lý** (ví dụ: triage trong 4 giờ làm việc, xử lý xong trong 3 ngày) phù hợp với retention.
4. **Retention dài hơn tổng thời gian phát hiện và xử lý** trong trường hợp xấu (lỗi xảy ra tối thứ Sáu, nghỉ lễ).
5. **Dữ liệu cá nhân**: DLQ chứa payload đầy đủ, nên áp dụng cùng quy tắc quyền truy cập, mã hoá và thời gian lưu như dữ liệu gốc. Công cụ xem DLQ không được trở thành lối tắt để xem dữ liệu khách hàng.

**Hệ quả thực tế:** trạng thái của từng dead letter phải được lưu ở đâu đó (bảng, công cụ), vì topic Kafka không có khái niệm "đã xử lý xong" cho từng message.

## 4. Sử dụng trong thực tế

Mục này sửa năm sự cố của ShopNow ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, Spring for Apache Kafka và PostgreSQL; các câu SQL của bảng dead letter và đỗ theo khoá đã chạy thử trên PostgreSQL 16.

### 4.1 Bảng phân loại lỗi dùng chung

Bối cảnh: mỗi consumer tự quyết định thử lại hay không, nên cùng một lỗi được xử lý khác nhau ở các service. ShopNow viết một bộ phân loại chung trong thư viện nội bộ.

```java
public enum FailureClass { TRANSIENT, PERMANENT, OBSOLETE }

public final class FailureClassifier {

    public FailureClass classify(Throwable ex) {
        Throwable root = rootCause(ex);
        return switch (root) {
            case java.net.SocketTimeoutException e        -> FailureClass.TRANSIENT;
            case org.springframework.dao.TransientDataAccessException e -> FailureClass.TRANSIENT;
            case RemoteHttpException e when e.status() == 429 || e.status() >= 500 -> FailureClass.TRANSIENT;
            case RemoteHttpException e                    -> FailureClass.PERMANENT;   // 4xx khác
            case com.fasterxml.jackson.core.JsonProcessingException e -> FailureClass.PERMANENT;
            case jakarta.validation.ConstraintViolationException e    -> FailureClass.PERMANENT;
            case OrderAlreadyCancelledException e         -> FailureClass.OBSOLETE;
            default                                       -> FailureClass.TRANSIENT;   // chưa biết: thử ít lần
        };
    }

    private static Throwable rootCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t;
    }
}
```

Bộ phân loại được nối vào error handler của Spring Kafka: lỗi `PERMANENT` không thử lại (`addNotRetryableExceptions` hoặc `BackOff` theo phân loại), lỗi `OBSOLETE` được bỏ qua và đếm metric, lỗi `TRANSIENT` thử lại có backoff tối đa 5 lần trước khi vào DLT. Cấu hình chi tiết của `DefaultErrorHandler` nằm trong bài [Message queue](system-design-message-queues), mục 4.2.

### 4.2 Dead letter topic với metadata đầy đủ

Bối cảnh: DLT cũ của ShopNow chỉ có payload; điều tra 41.000 message phải đọc từng cái. `DeadLetterPublishingRecoverer` của Spring Kafka đã thêm sẵn các header `kafka_dlt-exception-fqcn`, `kafka_dlt-exception-message`, `kafka_dlt-exception-stacktrace`, `kafka_dlt-original-topic`, `kafka_dlt-original-partition`, `kafka_dlt-original-offset`. ShopNow bổ sung fingerprint, phiên bản consumer và đặt tên DLT theo consumer group (mỗi group một DLT, vì cùng một message có thể lỗi ở shipping mà không lỗi ở loyalty).

```java
@Bean
DeadLetterPublishingRecoverer recoverer(KafkaOperations<byte[], byte[]> bytesTemplate,
                                        @Value("${app.version}") String version) {
    var recoverer = new DeadLetterPublishingRecoverer(bytesTemplate,
            (rec, ex) -> new TopicPartition(rec.topic() + ".shipping.DLT", rec.partition()));
    recoverer.setHeadersFunction((rec, ex) -> {
        var h = new RecordHeaders();
        h.add("x-fingerprint", Fingerprints.of(ex).getBytes(UTF_8));
        h.add("x-consumer-version", version.getBytes(UTF_8));
        h.add("x-failure-class", classifier.classify(ex).name().getBytes(UTF_8));
        return h;
    });
    return recoverer;
}

final class Fingerprints {
    static String of(Throwable ex) {
        Throwable root = ex; while (root.getCause() != null) root = root.getCause();
        var sb = new StringBuilder(root.getClass().getName());
        var frames = root.getStackTrace();
        for (int i = 0; i < Math.min(3, frames.length); i++)          // 3 frame đầu, không gồm thông điệp
            sb.append('|').append(frames[i].getClassName()).append(':').append(frames[i].getLineNumber());
        return Integer.toHexString(sb.toString().hashCode());
    }
}
```

DLT có cùng số partition với topic gốc và message giữ nguyên key và partition, để redrive giữ được thứ tự trong khoá. Template dùng serializer byte nên payload hỏng (không deserialize được) vẫn được chép nguyên vẹn.

### 4.3 Bảng dead letter và đỗ theo khoá

Bối cảnh: topic DLT không lưu được trạng thái "đã xử lý" của từng message, và không hỗ trợ đỗ theo khoá. ShopNow chạy một consumer nhỏ đọc DLT, ghi vào bảng `dead_letters`; shipping consumer kiểm tra `parked_keys` trước khi xử lý.

```sql
CREATE TABLE dead_letters (
    id               bigserial PRIMARY KEY,
    consumer_group   text NOT NULL,
    source_topic     text NOT NULL,
    source_partition int  NOT NULL,
    source_offset    bigint NOT NULL,
    msg_key          text,
    payload          bytea NOT NULL,                  -- byte gốc
    headers          jsonb NOT NULL DEFAULT '{}',
    reason           text NOT NULL CHECK (reason IN ('FAILED', 'PARKED_BEHIND')),
    exception_class  text,
    fingerprint      text,
    status           text NOT NULL DEFAULT 'NEW'
                     CHECK (status IN ('NEW', 'REDRIVEN', 'DISCARDED', 'RESOLVED_MANUALLY')),
    redrive_count    int  NOT NULL DEFAULT 0,
    note             text,                             -- ai quyết định, vì sao (DISCARDED)
    dead_at          timestamptz NOT NULL DEFAULT now(),
    UNIQUE (consumer_group, source_topic, source_partition, source_offset)   -- giao lại không tạo bản trùng
);

CREATE TABLE parked_keys (
    consumer_group text NOT NULL,
    msg_key        text NOT NULL,
    parked_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_group, msg_key)
);
```

Trong shipping consumer, trước khi xử lý một message:

```java
@KafkaListener(topics = "order-events", groupId = "shipping")
void onEvent(ConsumerRecord<String, byte[]> rec) {
    if (parking.isParked("shipping", rec.key())) {                 // tra khoá chính, có cache ngắn
        parking.parkBehind("shipping", rec);                       // insert ... reason 'PARKED_BEHIND' on conflict do nothing
        metrics.counter("shipping_parked_behind").increment();
        return;                                                    // offset được commit, luồng đi tiếp
    }
    shipping.handle(deserialize(rec.value()));                    // lỗi: error handler -> DLT -> park khoá
}
```

Truy vấn triage nhóm theo fingerprint cho thấy ngay "41.000 message là mấy lỗi":

```sql
SELECT fingerprint, exception_class, count(*) AS n, min(dead_at) AS oldest
FROM dead_letters
WHERE status = 'NEW' AND reason = 'FAILED'
GROUP BY fingerprint, exception_class
ORDER BY n DESC;
```

Trên dữ liệu thử, truy vấn trả về hai nhóm: `a1f3 AddressParseException` với 6 message và `9c0e JsonParseException` với 1 message.

### 4.4 Công cụ redrive

Bối cảnh: thay câu lệnh "chuyển tất cả" bằng một công cụ nội bộ có lọc, chạy thử, giới hạn tốc độ.

```java
public RedriveReport redrive(RedriveRequest req) {                      // fingerprint, khoảng thời gian, limit, dryRun
    var limiter = RateLimiter.create(req.perSecond());                  // Guava, ví dụ 50/giây
    var batch = repo.findNew(req.consumerGroup(), req.fingerprint(), req.from(), req.to(), req.limit());
    int sent = 0, failedOrSkipped = 0;
    for (DeadLetter dl : batch) {                                       // đã sắp theo (partition, offset)
        if (dl.redriveCount() >= 3) { failedOrSkipped++; continue; }    // cần người quyết định
        if (req.dryRun()) { sent++; continue; }
        limiter.acquire();
        var out = new ProducerRecord<>(req.targetTopic(), dl.partition(), dl.key(), dl.payload());
        dl.headers().forEach((k, v) -> out.headers().add(k, v));
        out.headers().add("x-redrive-count", String.valueOf(dl.redriveCount() + 1).getBytes(UTF_8));
        bytesTemplate.send(out).join();                                 // chờ ack trước khi đánh dấu
        repo.markRedriven(dl.id(), req.operator());
        sent++;
        if (monitor.errorRateLastMinute(req.consumerGroup()) > 0.05) break;   // dừng tự động
    }
    return new RedriveReport(sent, failedOrSkipped, req.dryRun());
}
```

Với khoá bị đỗ, công cụ redrive mọi dead letter của khoá (cả `FAILED` và `PARKED_BEHIND`) theo thứ tự offset, rồi xoá khoá khỏi `parked_keys` trong cùng transaction với việc đánh dấu `REDRIVEN`. Message redrive đi vào topic `order-events.shipping.redrive`, do một consumer riêng của shipping xử lý với ít luồng hơn, nên không chen với đơn mới.

Huỷ (`DISCARDED`) cũng đi qua công cụ, bắt buộc nhập lý do, để luôn trả lời được "vì sao đơn này không có vận đơn".

### 4.5 Cấu hình SQS và RabbitMQ

Bối cảnh: sửa sự cố email hết hạn trong DLQ và hoá đơn lặp vô hạn.

**SQS** (Terraform): DLQ giữ 14 ngày (tối đa của SQS), hàng đợi gốc 4 ngày, `maxReceiveCount = 5`.

```hcl
resource "aws_sqs_queue" "email_dlq" {
  name                      = "shopnow-email-dlq"
  message_retention_seconds = 1209600            # 14 ngày: dài hơn hàng đợi gốc
}

resource "aws_sqs_queue" "email" {
  name                       = "shopnow-email"
  message_retention_seconds  = 345600            # 4 ngày
  visibility_timeout_seconds = 60
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.email_dlq.arn
    maxReceiveCount     = 5
  })
}
```

Redrive từ DLQ về hàng đợi gốc dùng `StartMessageMoveTask` (CLI `aws sqs start-message-move-task`), có tham số `MaxNumberOfMessagesPerSecond` để giới hạn tốc độ.

**RabbitMQ**: chuyển hàng đợi hoá đơn sang quorum queue (có delivery limit), đặt DLX qua policy để không phải khai báo lại hàng đợi:

```bash
rabbitmqctl set_policy invoice-dlx "^invoice\." \
  '{"dead-letter-exchange":"invoice.dlx","delivery-limit":10}' --apply-to queues
```

Consumer `reject` với `requeue=false` cho lỗi vĩnh viễn (vào DLX ngay), `nack` với `requeue=true` cho lỗi tạm thời (tới khi vượt `delivery-limit`). Message trong hàng đợi dead letter có header `x-death` ghi lý do (`rejected` hoặc `delivery_limit`), hàng đợi gốc và số lần.

### 4.6 Cảnh báo

Bối cảnh: sửa sự cố "DLQ không ai xem". Hai cảnh báo cho mỗi DLQ, gửi tới đội sở hữu consumer:

```yaml
groups:
  - name: dead-letters
    rules:
      - alert: DeadLettersArriving
        expr: sum by (consumer_group) (increase(dead_letters_total{reason="FAILED"}[15m])) > 0
        labels: { severity: ticket }
        annotations: { summary: "{{ $labels.consumer_group }}: có dead letter mới trong 15 phút" }
      - alert: DeadLetterTooOld
        expr: max by (consumer_group) (dead_letter_oldest_new_age_seconds) > 86400
        labels: { severity: page }
        annotations: { summary: "{{ $labels.consumer_group }}: dead letter chưa xử lý quá 24 giờ" }
      - alert: KeysParkedTooLong
        expr: max by (consumer_group) (parked_key_oldest_age_seconds) > 14400
        labels: { severity: page }
```

Metric tuổi được tính từ bảng `dead_letters` (`now() - min(dead_at) where status = 'NEW'`). Với SQS, CloudWatch có sẵn `ApproximateAgeOfOldestMessage` cho DLQ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều bắt nguồn từ việc coi DLQ là một dòng cấu hình thay vì một quy trình.

### 5.1 DLQ không ai theo dõi

- **Triệu chứng:** khách hàng phát hiện việc bị treo trước đội kỹ thuật; DLQ có hàng chục nghìn message cũ.
- **Nguyên nhân:** không cảnh báo, không có đội sở hữu (mục 3.6).
- **Cách phát hiện:** kiểm kê mọi DLQ: số lượng, tuổi message cũ nhất, đội sở hữu.
- **Cách sửa:** cảnh báo theo số lượng và tuổi; gán đội sở hữu; mục tiêu thời gian xử lý.

### 5.2 Redrive ồ ạt

- **Triệu chứng:** sau redrive, consumer quá tải, luồng chính chậm hoặc lỗi; message lại rơi vào DLQ.
- **Nguyên nhân:** chuyển toàn bộ DLQ về một lúc, không giới hạn tốc độ, đôi khi trước khi lỗi được sửa (mục 3.5).
- **Cách phát hiện:** lag và tỉ lệ lỗi tăng vọt đúng lúc redrive.
- **Cách sửa:** công cụ redrive có lọc, chạy thử, giới hạn tốc độ, dừng tự động; topic redrive riêng.

### 5.3 DLQ phá thứ tự

- **Triệu chứng:** dữ liệu "lùi lại" sau redrive (đơn đã giao bị ghi về đã thanh toán).
- **Nguyên nhân:** message sau của cùng thực thể được xử lý trong khi message trước nằm trong DLQ (mục 3.4).
- **Cách phát hiện:** so thứ tự offset của các dead letter với message đã xử lý của cùng khoá.
- **Cách sửa:** đỗ theo khoá; hoặc consumer kiểm tra phiên bản/trạng thái trước khi áp dụng (bài [Microservice hướng sự kiện](system-design-event-driven-microservices), mục 3.4).

### 5.4 Retention của DLQ ngắn

- **Triệu chứng:** message biến mất khỏi DLQ trước khi được xử lý.
- **Nguyên nhân:** retention DLQ bằng hoặc ngắn hơn hàng đợi gốc; với SQS standard, thời điểm hết hạn tính từ lúc vào hàng đợi gốc (mục 3.2).
- **Cách phát hiện:** so retention của từng cặp hàng đợi gốc và DLQ; metric message hết hạn.
- **Cách sửa:** retention DLQ dài hơn tổng thời gian xấu nhất để phát hiện và xử lý; lưu dead letter vào database nếu cần lâu hơn.

### 5.5 Đổ vào DLQ khi phụ thuộc chung sự cố

- **Triệu chứng:** trong lúc database hoặc đối tác sự cố, hàng chục nghìn message vào DLQ trong vài phút.
- **Nguyên nhân:** mỗi message thất bại độc lập, không ai nhận ra mọi message đều lỗi (mục 3.1).
- **Cách phát hiện:** số dead letter mới tăng vọt cùng một fingerprint lỗi kết nối.
- **Cách sửa:** tạm dừng consumer khi tỉ lệ lỗi vượt ngưỡng hoặc circuit breaker của phụ thuộc mở; chỉ lỗi riêng của message mới vào DLQ.

:::pitfall Vòng redrive vô hạn
Một tác vụ tự động "redrive DLQ mỗi giờ" với message lỗi vĩnh viễn sẽ đưa message qua lại giữa DLQ và hàng đợi gốc mãi mãi, mỗi lần tốn tài nguyên và có thể gây tác dụng phụ. Đếm `x-redrive-count` trong header, chỉ cho redrive tự động với lỗi tạm thời, và chặn sau vài lần.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn chính.

**Xử lý message lỗi:**

| Cách | Giữ thứ tự | Luồng chạy tiếp | Mất dữ liệu | Hợp khi |
|---|---|---|---|---|
| Chặn và thử lại (dừng partition) | Có | Không | Không | Thứ tự tuyệt đối, lỗi hiếm |
| DLQ từng message | Không (theo khoá) | Có | Không | Message độc lập |
| DLQ + đỗ theo khoá | Có (trong khoá) | Có (khoá khác) | Không | Cần thứ tự theo thực thể |
| Bỏ qua, đếm metric | Không quan trọng | Có | Có (chấp nhận) | Message hết hạn nhanh |
| Tạm dừng consumer | Có | Không | Không | Phụ thuộc chung sự cố |

**Đích redrive:**

| Đích | Ưu | Nhược |
|---|---|---|
| Hàng đợi/topic gốc | Đơn giản, có sẵn ở SQS | Chen với luồng chính; với Kafka, mọi consumer group khác cũng nhận lại |
| Topic redrive riêng của consumer | Không ảnh hưởng group khác, giới hạn tài nguyên riêng | Thêm consumer, thêm topic |
| Gọi thẳng hàm xử lý | Nhanh cho lượng nhỏ | Bỏ qua cơ chế commit, retry của consumer |

Điểm cuối cùng ở bảng trên rất dễ bỏ qua với Kafka: gửi lại message vào **topic gốc** nghĩa là **mọi** consumer group đọc topic đó (loyalty, analytics) nhận lại message, dù chỉ shipping bị lỗi. Đó là lý do ShopNow dùng DLT và topic redrive theo từng consumer group.

**Cây quyết định nhanh:**

```text
Consumer gặp lỗi với một message?
├─ Nhiều message cùng lỗi kết nối (phụ thuộc chung sự cố)  → tạm dừng consumer, không đổ vào DLQ
├─ Message không còn ý nghĩa (đơn đã huỷ, bản cũ)          → bỏ qua, đếm metric
├─ Lỗi tạm thời                                            → thử lại có backoff, giới hạn → hết lượt: DLQ
└─ Lỗi vĩnh viễn                                           → DLQ ngay
DLQ:
  ├─ Payload byte gốc + metadata + fingerprint; mỗi consumer group một DLQ
  ├─ Cần thứ tự theo thực thể → đỗ theo khoá
  ├─ Cảnh báo theo số lượng và tuổi; một đội sở hữu; retention > thời gian xử lý xấu nhất
  └─ Redrive: sửa trước, lọc theo nhóm, chạy thử, giới hạn tốc độ, đếm số lần redrive
```

## 7. Góc phỏng vấn

Câu hỏi về DLQ thường xuất hiện sau câu "consumer xử lý lỗi thế nào". Người phỏng vấn muốn thấy bạn nghĩ tới phần sau khi message đã vào DLQ.

:::interview "Message vào DLQ rồi thì sao? Bạn thiết kế quy trình xử lý DLQ thế nào?"
**Cấu trúc câu trả lời:**

1. Trước DLQ: phân loại lỗi (tạm thời thử lại có giới hạn, vĩnh viễn vào DLQ ngay, không còn ý nghĩa thì bỏ qua), và tạm dừng consumer khi phụ thuộc chung sự cố.
2. Nội dung dead letter: payload byte gốc, vị trí gốc, lỗi và fingerprint, phiên bản consumer, correlation id.
3. Sở hữu và cảnh báo: một đội, cảnh báo theo số lượng và tuổi message cũ nhất, retention đủ dài.
4. Triage theo fingerprint; trạng thái từng dead letter (redriven, discarded có lý do).
5. Redrive an toàn: sửa trước, lọc, chạy thử, giới hạn tốc độ, consumer idempotent, đếm số lần redrive.

**Điểm cộng:** đỗ theo khoá để giữ thứ tự; mỗi consumer group một DLQ để redrive không ảnh hưởng group khác; biết khác biệt Kafka (ứng dụng tự làm), RabbitMQ (DLX, delivery limit), SQS (redrive policy, retention tính từ hàng đợi gốc).

**Câu trả lời bị trừ điểm:** "bật DLQ rồi khi nào cần thì đẩy lại về topic gốc".
:::

:::interview "Message của đơn 5001 vào DLQ, nhưng các sự kiện sau của đơn đó vẫn tới. Bạn làm gì?"
**Trả lời:** nếu consumer cần thứ tự theo đơn, không được xử lý tiếp các sự kiện sau của đơn 5001. Ghi khoá 5001 vào danh sách bị đỗ; các message sau của khoá này được lưu vào DLQ với lý do "đỗ phía sau" thay vì xử lý; các đơn khác chạy bình thường. Khi lỗi được sửa, redrive mọi dead letter của khoá 5001 theo thứ tự offset rồi bỏ đỗ. Cảnh báo khi một khoá bị đỗ quá lâu. Cách bổ sung: consumer kiểm tra phiên bản của thực thể trước khi áp dụng, để sự kiện cũ tới muộn không ghi đè trạng thái mới.

**Câu trả lời bị trừ điểm:** "xử lý tiếp các sự kiện sau, sau này redrive sự kiện lỗi là xong".
:::

## Key takeaways

- Mỗi message trong DLQ là một việc nghiệp vụ chưa xong; DLQ cần đội sở hữu, cảnh báo theo số lượng và tuổi, retention đủ dài.
- Phân loại lỗi trước DLQ: tạm thời thử lại có giới hạn, vĩnh viễn vào DLQ ngay; phụ thuộc chung sự cố thì tạm dừng consumer.
- Dead letter mang payload byte gốc, vị trí gốc, lỗi và fingerprint để phân nhóm hàng nghìn message thành vài lỗi.
- Cần thứ tự theo thực thể thì đỗ cả khoá và redrive cả khoá theo thứ tự offset.
- Redrive là công cụ có lọc, chạy thử, giới hạn tốc độ và đếm số lần, không phải lệnh chuyển toàn bộ về topic gốc.
- Kafka tự làm DLQ ở ứng dụng, RabbitMQ dùng DLX và delivery limit, SQS dùng redrive policy; kiểm tra từng broker.
