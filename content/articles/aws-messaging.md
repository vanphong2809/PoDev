---
id: art-aws-messaging
slug: aws-messaging
title: "SQS, SNS, EventBridge và Kinesis: chọn dịch vụ messaging và dùng đúng từ Spring"
summary: "SQS standard và FIFO, visibility timeout, DLQ; SNS fanout và filter policy; EventBridge và Scheduler; Kinesis tổng quan; @SqsListener; sự cố xử lý trùng, poison message, FIFO bị nghẽn."
topic: aws
subtopic: "Messaging"
level: intermediate
readTimeMin: 25
tags: [aws, sqs, sns, eventbridge, kinesis, dlq, spring-cloud-aws]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-04, q-aws-20, q-aws-21]
relatedArticles: [aws-compute-choices, aws-shopnow-architecture, aws-load-balancing-autoscaling, system-design-message-queues, kafka-fundamentals, aws-dynamodb]
---

AWS có ít nhất năm dịch vụ chuyển message, và chọn sai là nguồn của những sự cố khó chịu nhất: email gửi hai lần, đơn hàng xử lý sai thứ tự, một message lỗi chặn cả hàng đợi, hoặc sự kiện biến mất không dấu vết. Bài này giải thích SQS, SNS, EventBridge và Kinesis từ góc nhìn đội Java, cơ chế giao message của từng dịch vụ, và cách dùng chúng đúng với Spring Cloud AWS cho luồng xử lý đơn hàng của ShopNow.

## 1. Tổng quan: messaging trên AWS là gì và tại sao cần

Mục này trình bày luồng đơn hàng của ShopNow và vai trò của từng loại dịch vụ.

### 1.1 Vấn đề cần giải quyết

Khi một đơn hàng được thanh toán, ShopNow cần: trừ tồn kho, gửi email xác nhận, cộng điểm thành viên, báo đối tác vận chuyển, cập nhật hệ thống phân tích. Phiên bản đầu, service order gọi đồng bộ năm service đó trong cùng request thanh toán. Khi dịch vụ email chậm 10 giây, khách chờ 10 giây ở trang thanh toán; khi đối tác vận chuyển sập, thanh toán báo lỗi dù tiền đã trừ.

Tách ra bằng một hàng đợi duy nhất cũng không đủ: năm bên cần **cùng** sự kiện, mỗi bên xử lý với tốc độ và cách xử lý lỗi riêng. Thêm vào đó, các sự kiện của cùng một đơn (thanh toán, huỷ, hoàn tiền) phải được kho xử lý đúng thứ tự.

### 1.2 Messaging trên AWS là gì

Bốn dịch vụ chính, mỗi cái một mô hình:

- **SQS** (Simple Queue Service): **hàng đợi** kéo (pull); mỗi message được một consumer xử lý rồi xoá. Có loại standard (thông lượng gần như không giới hạn, có thể trùng, thứ tự không bảo đảm) và FIFO (thứ tự theo nhóm, chống trùng trong cửa sổ).
- **SNS** (Simple Notification Service): **phát tới nhiều nơi** (pub/sub đẩy); một message được đẩy tới mọi subscriber (hàng đợi SQS, Lambda, HTTP, email).
- **EventBridge:** **bus sự kiện** định tuyến theo nội dung; rule khớp mẫu sự kiện rồi gửi tới đích; có lưu trữ và phát lại, và **Scheduler** cho lịch hẹn giờ.
- **Kinesis Data Streams** (và MSK là Kafka được quản lý): **log có thứ tự**, giữ dữ liệu một khoảng thời gian, nhiều consumer đọc lại được theo vị trí.

Phép so sánh: SQS là **hộp thư của một phòng ban**, ai rảnh thì lấy một thư ra làm. SNS là **loa phát thanh** đọc thông báo tới mọi phòng đã đăng ký, và mỗi phòng có hộp thư (SQS) riêng để không lỡ. EventBridge là **phòng điều phối thư** đọc nội dung từng thư rồi chuyển tới đúng nơi theo quy tắc. Kinesis là **cuốn sổ nhật ký** ai cũng đọc được từ trang mình muốn.

### 1.3 Dùng để làm gì

- Tách xử lý chậm khỏi request người dùng (gửi email, tạo thumbnail): SQS.
- Một sự kiện tới nhiều bên tiêu thụ: SNS tới nhiều SQS, hoặc EventBridge.
- Tích hợp với sự kiện của dịch vụ AWS và SaaS, định tuyến theo nội dung: EventBridge.
- Việc hẹn giờ (nhắc giỏ hàng sau 2 giờ, huỷ đơn sau 15 phút): EventBridge Scheduler hoặc SQS delay (tối đa 15 phút).
- Luồng sự kiện lớn có thứ tự, cần đọc lại: Kinesis hoặc MSK.

### 1.4 Vì sao chọn cái nào (và khi nào không)

| Dịch vụ | Mô hình | Thứ tự | Đọc lại | Hợp khi |
|---|---|---|---|---|
| SQS standard | Hàng đợi, kéo | Không bảo đảm | Không | Việc nền độc lập, thông lượng lớn |
| SQS FIFO | Hàng đợi, kéo | Theo message group | Không | Cần thứ tự theo thực thể, thông lượng vừa |
| SNS | Pub/sub đẩy | Không (trừ SNS FIFO) | Không | Một sự kiện tới nhiều hàng đợi |
| EventBridge | Bus, định tuyến theo nội dung | Không | Có (archive, replay) | Tích hợp nhiều nguồn, quy tắc linh hoạt |
| Kinesis / MSK | Log phân vùng | Theo partition key | Có, theo thời gian giữ | Luồng lớn, nhiều consumer, xử lý theo luồng |

Khi nào **không** dùng: messaging bất đồng bộ không thay được lời gọi mà người dùng cần kết quả ngay (kiểm tra tồn kho trước khi thanh toán); và đừng đưa Kinesis vào chỉ vì "giống Kafka" khi một hàng đợi SQS là đủ.

### 1.5 Bài viết này đi qua những gì

- Cơ chế SQS: visibility timeout, long polling, DLQ, FIFO.
- SNS fanout và filter policy; EventBridge, Scheduler; Kinesis ở mức tổng quan.
- Thực hành: luồng đơn hàng với SNS và SQS, `@SqsListener`, FIFO cho kho, DLQ và redrive, Lambda đọc SQS với partial batch, EventBridge Scheduler.
- Năm sự cố messaging hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Visibility timeout | Thời gian message bị ẩn sau khi được nhận; quá hạn mà chưa xoá thì hiện lại | Mặc định 30 giây, tối đa 12 giờ |
| Long polling | Chờ tối đa vài giây nếu hàng đợi trống thay vì trả về ngay | `WaitTimeSeconds=20` |
| DLQ | Hàng đợi chứa message xử lý thất bại quá số lần | `orders-email-dlq` |
| `maxReceiveCount` | Số lần nhận tối đa trước khi chuyển sang DLQ | 5 |
| Message group ID | Khoá thứ tự trong FIFO | `orderId` |
| Deduplication ID | Khoá chống trùng trong FIFO, cửa sổ 5 phút | `event-uuid` |
| Fanout | Một message tới nhiều đích | SNS tới 4 hàng đợi |
| Filter policy | Điều kiện để subscription nhận message | Chỉ nhận `type=PAID` |
| Event pattern | Mẫu khớp sự kiện của EventBridge rule | `{"detail-type": ["OrderPaid"]}` |
| Shard | Đơn vị phân vùng và thông lượng của Kinesis | Thứ tự trong từng shard |

Mô hình tư duy: **mọi dịch vụ ở đây giao message ít nhất một lần** (trừ một số bảo đảm hẹp của FIFO). Consumer phải idempotent; câu hỏi thiết kế là "message trùng hay đến sai thứ tự thì sao?", không phải "làm sao để không bao giờ trùng".

## 3. Cơ chế hoạt động

Mục này đi qua vòng đời message trong SQS, rồi tới SNS, EventBridge và Kinesis.

### 3.1 Vòng đời một message trong SQS

1. Producer gọi `SendMessage`; SQS lưu message dư thừa trên nhiều AZ, trả về message id. Message được giữ tối đa thời gian retention (mặc định 4 ngày, tối đa 14 ngày).
2. Consumer gọi `ReceiveMessage` (tối đa 10 message mỗi lần, long polling tối đa 20 giây). SQS trả message kèm **receipt handle** và bắt đầu **visibility timeout**: message bị ẩn khỏi các consumer khác.
3. Consumer xử lý xong, gọi `DeleteMessage` với receipt handle: message bị xoá vĩnh viễn.
4. Nếu consumer không xoá trước khi hết visibility timeout (chết, chậm, lỗi), message **hiện lại** và được giao cho consumer khác; số lần nhận (`ApproximateReceiveCount`) tăng.
5. Vượt `maxReceiveCount` của redrive policy, SQS chuyển message sang DLQ.

Sơ đồ dưới cho thấy chuyện gì xảy ra khi xử lý chậm hơn visibility timeout:

```flow
title: SQS: xử lý lâu hơn visibility timeout, message được giao cho consumer khác
actors: Worker A, SQS (orders-email), Worker B, Dịch vụ email
Worker A -> SQS (orders-email): ReceiveMessage | Nhận đơn 1001, visibility timeout 30 giây bắt đầu.
Worker A -> Dịch vụ email: gửi email xác nhận | Dịch vụ email chậm: 45 giây.
note SQS (orders-email): Hết 30 giây mà chưa DeleteMessage: message hiện lại
Worker B -> SQS (orders-email): ReceiveMessage | Nhận lại đơn 1001, ApproximateReceiveCount = 2.
Worker B -> Dịch vụ email: gửi email xác nhận | Khách nhận hai email.
Worker A -> SQS (orders-email): DeleteMessage với receipt handle cũ | Có thể thất bại vì receipt handle đã cũ.
Worker B -> SQS (orders-email): DeleteMessage | Message bị xoá.
note: Cách sửa: visibility timeout lớn hơn thời gian xử lý tối đa, gia hạn khi cần, và consumer idempotent
```

**Hệ quả thực tế:** visibility timeout phải lớn hơn thời gian xử lý tối đa (kể cả timeout của lời gọi ra ngoài); với việc dài, consumer gia hạn bằng `ChangeMessageVisibility`. Dù vậy trùng vẫn có thể xảy ra (SQS standard giao ít nhất một lần), nên consumer phải idempotent.

### 3.2 SQS FIFO: thứ tự theo nhóm và chống trùng

Hàng đợi FIFO (tên kết thúc bằng `.fifo`) thêm hai bảo đảm:

1. **Thứ tự theo message group:** message cùng `MessageGroupId` được giao đúng thứ tự gửi, và **một nhóm chỉ có một message đang được xử lý** tại một thời điểm (message sau chờ message trước được xoá). Các nhóm khác nhau xử lý song song.
2. **Chống trùng phía gửi:** message cùng `MessageDeduplicationId` (hoặc cùng nội dung nếu bật content-based deduplication) gửi lại trong 5 phút bị bỏ.

Đổi lại: thông lượng giới hạn hơn standard (theo tài liệu, 300 thao tác mỗi giây mỗi API khi không gom lô, cao hơn với batch và chế độ high throughput), và một message lỗi trong nhóm **chặn** mọi message sau nó trong nhóm đó tới khi được xử lý hoặc chuyển sang DLQ.

**Hệ quả thực tế:** chọn `MessageGroupId` theo thực thể cần thứ tự (`orderId`), không theo một giá trị cố định (cả hàng đợi thành một nhóm, mất song song); và đặt `maxReceiveCount` nhỏ để message lỗi không chặn nhóm quá lâu.

### 3.3 SNS fanout và filter policy

Một topic SNS có nhiều subscription. Khi publish:

1. SNS đẩy message tới mọi subscription mà filter policy khớp (filter theo message attribute hoặc theo nội dung JSON).
2. Với đích là SQS, message được ghi vào hàng đợi (cần queue policy cho phép topic gửi); hàng đợi giữ message nếu consumer đang offline.
3. SNS retry khi đích lỗi theo chính sách của từng loại đích; với SQS và Lambda, lỗi giao hiếm khi xảy ra.

Mẫu **SNS → nhiều SQS** là cách chuẩn để một sự kiện tới nhiều bên mà mỗi bên có hàng đợi, tốc độ, DLQ riêng. Sơ đồ dưới cho thấy fanout với filter:

```flow
title: SNS fanout: một sự kiện, mỗi hàng đợi nhận phần mình cần
actors: Service order, SNS (order-events), SQS email, SQS kho (FIFO qua SNS FIFO hoặc riêng)
Service order -> SNS (order-events): publish {type: PAID, orderId: 1001} | Attribute type=PAID.
SNS (order-events) -> SQS email: khớp filter type in [PAID, CANCELLED] | Ghi vào hàng đợi email.
SNS (order-events) -> SQS kho (FIFO qua SNS FIFO hoặc riêng): khớp filter type in [PAID, CANCELLED, REFUNDED]
SNS (order-events) -> SNS (order-events): hàng đợi analytics nhận mọi sự kiện, hàng đợi điểm thưởng chỉ nhận PAID
Service order -> SNS (order-events): publish {type: CREATED, orderId: 1002}
SNS (order-events) -> SNS (order-events): chỉ analytics khớp | Email và kho không nhận sự kiện không cần.
note: Mỗi hàng đợi có consumer, tốc độ, DLQ riêng: dịch vụ email chậm không ảnh hưởng kho
```

Muốn giữ thứ tự cho kho qua fanout, dùng **SNS FIFO** topic với các hàng đợi SQS FIFO.

**Hệ quả thực tế:** filter ở SNS giảm message thừa (và chi phí) cho từng consumer; producer chỉ publish một lần, không biết có bao nhiêu bên nghe.

### 3.4 EventBridge và Scheduler

EventBridge nhận sự kiện JSON vào **event bus** (bus mặc định nhận sự kiện của dịch vụ AWS; bus tuỳ chỉnh cho ứng dụng; bus của đối tác SaaS). **Rule** khớp sự kiện theo **event pattern** trên bất kỳ trường nào và gửi tới tối đa 5 đích (SQS, Lambda, Step Functions, API ngoài...), có retry (tối đa 24 giờ) và DLQ cho từng đích. **Archive** lưu sự kiện để **replay** sau (khi sửa lỗi consumer). So với SNS: định tuyến theo nội dung phong phú hơn, nhiều loại đích hơn, tích hợp sẵn với sự kiện AWS; đổi lại độ trễ thường cao hơn và hạn mức thông lượng thấp hơn SNS.

**EventBridge Scheduler** tạo lịch một lần hoặc định kỳ (cron, rate) với múi giờ, gọi gần như mọi API AWS làm đích; một account có thể có rất nhiều lịch. Dùng cho "nhắc giỏ hàng sau 2 giờ" (một lịch một lần cho mỗi giỏ) hay job hằng đêm.

**Hệ quả thực tế:** EventBridge hợp làm "xương sống sự kiện" giữa các domain và để phản ứng với sự kiện hạ tầng; SNS + SQS hợp cho fanout thông lượng cao, đơn giản.

### 3.5 Kinesis và MSK ở mức tổng quan

Kinesis Data Streams chia luồng thành **shard**; record cùng partition key vào cùng shard và giữ thứ tự; dữ liệu giữ mặc định 24 giờ (tới 365 ngày); mỗi consumer theo dõi vị trí đọc riêng và có thể đọc lại. MSK là Apache Kafka được quản lý, cùng mô hình log phân vùng (chủ đề Kafka đi sâu).

**Hệ quả thực tế:** chọn log (Kinesis, MSK) khi cần đọc lại, nhiều consumer độc lập theo vị trí, thứ tự theo khoá ở thông lượng lớn; với việc nền thông thường, SQS đơn giản và rẻ hơn.

### 3.6 Hạn mức và chi phí cần biết trước

Những con số ảnh hưởng tới thiết kế (theo tài liệu AWS tại thời điểm viết; kiểm tra lại vì có thể thay đổi):

- **Kích thước message** của SQS và SNS có giới hạn; payload lớn (ảnh, file) phải để ở S3 và message chỉ chứa đường dẫn (mẫu "claim check").
- **SQS tính phí theo request**, mỗi request tối đa 64 KB được tính một đơn vị; `ReceiveMessage` trả về rỗng cũng là một request. Short polling trên hàng đợi trống tạo hàng triệu request vô ích mỗi ngày; long polling 20 giây gần như loại bỏ chúng.
- **Gom lô** (`SendMessageBatch`, `DeleteMessageBatch`, tối đa 10 message) giảm số request và chi phí tới mười lần.
- **Delay queue** và message timer tối đa 15 phút; hẹn giờ dài hơn cần Scheduler.
- **EventBridge** có hạn mức số sự kiện publish mỗi giây theo Region (xin tăng được) và tính phí theo số sự kiện tuỳ chỉnh.

**Hệ quả thực tế:** đưa các giới hạn này vào thiết kế ngay từ đầu (claim check, long polling, gom lô), vì chúng quyết định cả độ tin cậy lẫn hoá đơn.

## 4. Sử dụng trong thực tế

Mục này dựng luồng sự kiện đơn hàng của ShopNow và consumer bằng Spring Cloud AWS 3.x.

### 4.1 Topic, hàng đợi và DLQ bằng Terraform

```hcl
resource "aws_sns_topic" "order_events" { name = "order-events" }

resource "aws_sqs_queue" "email_dlq" {
  name                      = "orders-email-dlq"
  message_retention_seconds = 1209600            # 14 ngày để kịp điều tra
}

resource "aws_sqs_queue" "email" {
  name                       = "orders-email"
  visibility_timeout_seconds = 120               # lớn hơn thời gian gửi email tối đa (timeout 30 giây × retry)
  receive_wait_time_seconds  = 20                # long polling
  redrive_policy = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.email_dlq.arn
    maxReceiveCount     = 5
  })
}

resource "aws_sns_topic_subscription" "email" {
  topic_arn            = aws_sns_topic.order_events.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.email.arn
  raw_message_delivery = true                    # nhận đúng nội dung, không bọc trong JSON của SNS
  filter_policy        = jsonencode({ type = ["PAID", "CANCELLED"] })
}
```

Cần thêm `aws_sqs_queue_policy` cho phép topic `order-events` gửi vào hàng đợi (điều kiện `aws:SourceArn` bằng ARN topic); thiếu nó, subscription tồn tại nhưng message không bao giờ tới, một lỗi rất hay gặp. Mỗi consumer có cặp hàng đợi và DLQ riêng. Retention của DLQ dài hơn hàng đợi chính để có thời gian điều tra.

### 4.2 Publish sự kiện sau commit

Service order publish sau khi transaction commit để không phát sự kiện cho đơn bị rollback:

```java
@Component
class OrderEventPublisher {
    private final SnsTemplate sns;
    OrderEventPublisher(SnsTemplate sns) { this.sns = sns; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPaid event) {
        sns.sendNotification("order-events",
            SnsNotification.builder(new OrderEventDto("PAID", event.orderId(), event.paidAt()))
                .header("type", "PAID")              // message attribute dùng cho filter policy
                .build());
    }
}
```

Publish sau commit vẫn có khe hở: service chết giữa commit và publish thì sự kiện mất. Với sự kiện không được mất (thanh toán), dùng **outbox**: ghi sự kiện vào bảng `outbox` trong cùng transaction, một tiến trình riêng đọc và publish, đánh dấu đã gửi (bài `system-design-saga-outbox`; với Aurora có thể dùng CDC). Bài 3.5 dựng luồng này đầy đủ.

### 4.3 Consumer với `@SqsListener`

```java
@Component
class OrderEmailListener {
    private final EmailService email;
    private final ProcessedMessageRepository processed;

    OrderEmailListener(EmailService email, ProcessedMessageRepository processed) {
        this.email = email; this.processed = processed;
    }

    @SqsListener(value = "orders-email", maxConcurrentMessages = "10", maxMessagesPerPoll = "10")
    void handle(OrderEventDto event, @Header("id") UUID messageId) {
        if (!processed.markIfFirst("email:" + event.orderId() + ":" + event.type())) return;   // idempotent
        email.sendOrderConfirmation(event.orderId());
        // trả về bình thường: Spring Cloud AWS xoá message (ON_SUCCESS)
        // ném exception: message không bị xoá, hiện lại sau visibility timeout, rồi vào DLQ sau 5 lần
    }
}
```

Các quyết định: khoá idempotency theo **nghiệp vụ** (`orderId` + loại sự kiện), không theo message id, vì cùng sự kiện có thể được publish lại với message id khác (outbox gửi lại); ghi khoá trong bảng có ràng buộc duy nhất (hoặc DynamoDB với điều kiện, bài 2.4). Chế độ xác nhận mặc định `ON_SUCCESS` xoá message khi phương thức trả về bình thường. `maxConcurrentMessages` giới hạn số message xử lý song song mỗi instance, bảo vệ dịch vụ email phía sau. Với lỗi tạm thời biết trước (dịch vụ email trả 429), có thể tăng visibility để thử lại sau thay vì chờ hết timeout.

### 4.4 Hàng đợi FIFO cho kho

Kho cần xử lý `PAID`, `CANCELLED`, `REFUNDED` của cùng một đơn đúng thứ tự:

```java
sqsTemplate.send(to -> to
    .queue("inventory-events.fifo")
    .payload(new InventoryEvent("CANCELLED", orderId, items))
    .messageGroupId(Long.toString(orderId))                    // thứ tự theo đơn hàng
    .messageDeduplicationId(eventId.toString()));              // gửi lại trong 5 phút bị bỏ
```

Mỗi đơn là một nhóm: hàng nghìn đơn được xử lý song song, sự kiện của cùng đơn tuần tự. DLQ của hàng đợi FIFO cũng phải là FIFO. Đặt `maxReceiveCount = 3`: message lỗi chặn nhóm của nó tối đa 3 lần visibility timeout rồi sang DLQ, các sự kiện sau của đơn đó tiếp tục được xử lý; khi đó cần cảnh báo, vì xử lý sự kiện sau khi bỏ qua sự kiện trước có thể sai nghiệp vụ, và người vận hành phải quyết định.

### 4.5 DLQ và redrive

Khi DLQ có message: cảnh báo, điều tra, sửa lỗi, rồi đưa message về hàng đợi gốc:

```bash
# Xem vài message trong DLQ (không xoá)
aws sqs receive-message --queue-url "$DLQ_URL" --max-number-of-messages 5 --visibility-timeout 0 \
  --attribute-names All --message-attribute-names All

# Sau khi sửa lỗi consumer: chuyển toàn bộ về hàng đợi gốc
aws sqs start-message-move-task --source-arn arn:aws:sqs:ap-southeast-1:111122223333:orders-email-dlq
```

`start-message-move-task` (redrive) đưa message về hàng đợi nguồn ban đầu; có thể giới hạn tốc độ để không dồn tải. Message trong DLQ cũng có retention: để quá hạn thì mất. Cảnh báo bắt buộc: `ApproximateNumberOfMessagesVisible` của mọi DLQ lớn hơn 0.

### 4.6 Lambda đọc SQS với phản hồi từng phần

Lambda tạo thumbnail đọc hàng đợi `media-uploaded` theo lô 10 message. Nếu một message lỗi mà hàm ném exception, cả lô 10 message quay lại hàng đợi và 9 message đã thành công bị xử lý lại. Bật `ReportBatchItemFailures` và chỉ trả lại message lỗi:

```java
public SQSBatchResponse handleRequest(SQSEvent event, Context ctx) {
    List<SQSBatchResponse.BatchItemFailure> failures = new ArrayList<>();
    for (SQSEvent.SQSMessage msg : event.getRecords()) {
        try {
            thumbnails.process(msg.getBody());
        } catch (Exception e) {
            failures.add(new SQSBatchResponse.BatchItemFailure(msg.getMessageId()));
        }
    }
    return new SQSBatchResponse(failures);        // chỉ message lỗi quay lại hàng đợi
}
```

Event source mapping cần `function_response_types = ["ReportBatchItemFailures"]`. Visibility timeout của hàng đợi nên lớn hơn timeout của hàm nhiều lần (AWS khuyến nghị ít nhất gấp 6 lần) để message không hiện lại trong lúc Lambda còn đang retry. Giới hạn số Lambda chạy đồng thời bằng `maximum_concurrency` của event source mapping để không làm quá tải S3 hay database phía sau.

### 4.7 Nhắc giỏ hàng bằng EventBridge Scheduler

Khi khách thêm sản phẩm vào giỏ và rời đi, ShopNow tạo một lịch chạy một lần sau 2 giờ:

```java
scheduler.createSchedule(r -> r
    .name("cart-reminder-" + userId)
    .scheduleExpression("at(" + DateTimeFormatter.ISO_LOCAL_DATE_TIME
        .format(LocalDateTime.now(ZoneOffset.UTC).plusHours(2).withNano(0)) + ")")   // luôn có giây
    .flexibleTimeWindow(f -> f.mode(FlexibleTimeWindowMode.OFF))
    .actionAfterCompletion(ActionAfterCompletion.DELETE)       // tự xoá lịch sau khi chạy
    .target(t -> t
        .arn(reminderQueueArn)                                    // đích: hàng đợi SQS nhắc giỏ hàng
        .roleArn(schedulerRoleArn)
        .input("{\"userId\":\"" + userId + "\"}")));
```

Tên lịch theo `userId` để khách thêm sản phẩm lần nữa thì cập nhật lịch cũ thay vì tạo thêm (bắt `ConflictException` rồi `updateSchedule`). Khi đơn được đặt, xoá lịch. Consumer của hàng đợi nhắc vẫn kiểm tra lại giỏ còn sản phẩm và chưa đặt hàng trước khi gửi, vì lịch có thể chạy sau khi trạng thái đã đổi. So với sorted set trên Redis (bài `redis-real-world-problems`), Scheduler không cần worker riêng và bền hơn; đổi lại có hạn mức gọi API và độ chính xác tới phút.

### 4.8 Giám sát hàng đợi

Bốn metric CloudWatch của SQS trả lời gần hết câu hỏi vận hành:

| Metric | Cảnh báo khi | Ý nghĩa |
|---|---|---|
| `ApproximateNumberOfMessagesVisible` | Tăng liên tục | Consumer không theo kịp producer |
| `ApproximateAgeOfOldestMessage` | Vượt SLA (ví dụ 5 phút với email) | Có việc đang bị trễ, kể cả khi số lượng nhỏ |
| `ApproximateNumberOfMessagesNotVisible` | Cao bất thường | Nhiều message đang xử lý dở, có thể consumer treo |
| `ApproximateNumberOfMessagesVisible` của DLQ | Lớn hơn 0 | Có message xử lý thất bại cần người xem |

Tuổi message cũ nhất là chỉ số quan trọng nhất, vì nó gắn trực tiếp với trải nghiệm người dùng ("email xác nhận trễ bao lâu"). Số lượng message còn là đầu vào để auto scaling worker: số message chờ chia cho số task ra "backlog mỗi task", và ECS scale để giữ chỉ số này dưới mức mục tiêu (bài 3.3). Với SNS, theo dõi `NumberOfNotificationsFailed`; với EventBridge, `FailedInvocations` của từng rule và độ dài DLQ của đích. ShopNow đặt các cảnh báo này trong module Terraform tạo hàng đợi, để mọi hàng đợi mới có giám sát ngay từ ngày đầu, không phụ thuộc vào việc ai đó nhớ thêm vào. Mỗi cảnh báo kèm đường dẫn tới runbook xử lý tương ứng.

## 5. Bẫy thường gặp và sự cố

### 5.1 Email gửi hai lần

- **Triệu chứng:** khách nhận hai email xác nhận cách nhau khoảng 30 giây, tập trung khi dịch vụ email chậm.
- **Nguyên nhân:** visibility timeout mặc định 30 giây ngắn hơn thời gian gửi email; message hiện lại và worker khác xử lý.
- **Phát hiện:** `ApproximateReceiveCount` lớn hơn 1 trong log; metric độ trễ dịch vụ email.
- **Khắc phục:** tăng visibility timeout, consumer idempotent theo khoá nghiệp vụ.
- **Phòng ngừa:** visibility timeout lớn hơn thời gian xử lý tối đa có tính timeout ra ngoài; idempotency là bắt buộc với mọi consumer.

### 5.2 Poison message lặp vô hạn

- **Triệu chứng:** log lặp cùng một lỗi parse JSON mỗi 30 giây trong nhiều ngày; CPU worker tăng.
- **Nguyên nhân:** hàng đợi không có redrive policy; message hỏng (sai định dạng sau một lần đổi schema) được giao lại mãi tới khi hết retention.
- **Phát hiện:** `ApproximateAgeOfOldestMessage` tăng liên tục; lỗi lặp trong log.
- **Khắc phục:** thêm DLQ với `maxReceiveCount`, sửa consumer chịu được định dạng cũ.
- **Phòng ngừa:** mọi hàng đợi có DLQ và cảnh báo DLQ; schema sự kiện có phiên bản.

### 5.3 Subscription có nhưng message không bao giờ tới

- **Triệu chứng:** sau khi thêm consumer mới, hàng đợi của nó luôn trống dù topic có sự kiện.
- **Nguyên nhân:** thiếu queue policy cho phép SNS gửi; hoặc hàng đợi mã hoá bằng KMS key mà SNS không có quyền dùng; hoặc filter policy sai tên attribute.
- **Phát hiện:** metric `NumberOfNotificationsFailed` của topic; bật delivery status logging của SNS.
- **Khắc phục:** thêm queue policy, cấp quyền KMS cho SNS, sửa filter.
- **Phòng ngừa:** module Terraform tạo subscription kèm queue policy; test tích hợp publish và kiểm tra hàng đợi nhận được.

### 5.4 FIFO bị nghẽn bởi một nhóm

- **Triệu chứng:** sự kiện tồn kho của một đơn bị kẹt nhiều phút; hoặc cả hàng đợi xử lý chậm như chỉ có một worker.
- **Nguyên nhân:** message đầu nhóm lỗi liên tục chặn các message sau của nhóm đó; hoặc `MessageGroupId` là một giá trị cố định nên cả hàng đợi là một nhóm, mất song song.
- **Phát hiện:** `ApproximateAgeOfOldestMessage` cao trong khi worker rảnh; kiểm tra giá trị group id trong code.
- **Khắc phục:** `maxReceiveCount` nhỏ để chuyển message lỗi sang DLQ; group id theo thực thể.
- **Phòng ngừa:** review cách chọn group id; cảnh báo tuổi message cũ nhất.

### 5.5 Lambda xử lý lại cả lô vì một message lỗi

- **Triệu chứng:** số lần xử lý gấp nhiều lần số message; thumbnail bị tạo lại liên tục; message lỗi kéo theo cả lô vào DLQ.
- **Nguyên nhân:** hàm ném exception cho cả lô khi một message lỗi; không bật phản hồi từng phần.
- **Phát hiện:** metric `Invocations` và lỗi tăng theo cụm; DLQ chứa message hợp lệ.
- **Khắc phục:** `ReportBatchItemFailures` như mục 4.6.
- **Phòng ngừa:** template chuẩn cho Lambda đọc SQS luôn có phản hồi từng phần và xử lý idempotent.

## 6. Trade-off, so sánh và khi nào không dùng

| Nhu cầu | Lựa chọn | Đánh đổi |
|---|---|---|
| Việc nền độc lập, thông lượng lớn | SQS standard | Có thể trùng, không thứ tự |
| Thứ tự theo thực thể | SQS FIFO (SNS FIFO cho fanout) | Thông lượng thấp hơn, message lỗi chặn nhóm |
| Một sự kiện nhiều bên | SNS → SQS mỗi bên | Thêm hàng đợi và DLQ cho mỗi bên |
| Định tuyến theo nội dung, sự kiện AWS, replay | EventBridge | Độ trễ và hạn mức so với SNS |
| Hẹn giờ | EventBridge Scheduler, SQS delay (≤ 15 phút) | Scheduler có hạn mức API; delay ngắn |
| Đọc lại, luồng lớn có thứ tự | Kinesis hoặc MSK | Phức tạp và đắt hơn SQS |

## 7. Góc phỏng vấn

:::interview "SQS standard và FIFO khác nhau thế nào? Visibility timeout, DLQ và xử lý message trùng ra sao?"
Standard: thông lượng gần như không giới hạn, giao ít nhất một lần, thứ tự không bảo đảm. FIFO: thứ tự theo `MessageGroupId`, mỗi nhóm một message đang xử lý, chống trùng phía gửi trong 5 phút, thông lượng giới hạn hơn. Visibility timeout ẩn message sau khi nhận; không xoá kịp thì message hiện lại cho consumer khác, nên đặt lớn hơn thời gian xử lý và gia hạn khi cần. DLQ nhận message vượt `maxReceiveCount`, có cảnh báo và redrive sau khi sửa. Dù vậy vẫn có thể trùng: consumer idempotent theo khoá nghiệp vụ.
:::

:::interview "SNS + SQS fanout và EventBridge: khi nào dùng cái nào?"
SNS + SQS cho fanout thông lượng cao, đơn giản: producer publish một lần, mỗi consumer có hàng đợi, tốc độ, DLQ riêng, filter policy theo attribute hoặc nội dung. EventBridge khi cần định tuyến theo nội dung phong phú, nhiều loại đích, sự kiện từ dịch vụ AWS hoặc SaaS, lưu trữ và phát lại, lịch hẹn giờ qua Scheduler; đổi lại độ trễ và hạn mức. Có thể kết hợp: EventBridge làm bus giữa các domain, đích là SQS của từng consumer.
:::

:::interview "SQS, SNS, EventBridge và Kinesis: khác nhau thế nào và chọn cái nào?"
SQS là hàng đợi kéo, mỗi message một consumer xử lý rồi xoá; SNS là pub/sub đẩy tới nhiều đích; EventBridge là bus định tuyến theo nội dung với replay và Scheduler; Kinesis là log phân vùng giữ dữ liệu theo thời gian, thứ tự theo partition key, nhiều consumer đọc lại theo vị trí. Chọn theo câu hỏi: một hay nhiều bên tiêu thụ, cần thứ tự không, cần đọc lại không, thông lượng bao nhiêu. Việc nền thông thường chọn SQS; luồng sự kiện lớn cần đọc lại chọn Kinesis hoặc MSK.
:::

## Key takeaways

- Mọi dịch vụ messaging ở đây giao ít nhất một lần: consumer idempotent theo khoá nghiệp vụ.
- Visibility timeout lớn hơn thời gian xử lý tối đa; mọi hàng đợi có DLQ, cảnh báo và quy trình redrive.
- FIFO giữ thứ tự theo message group; group id theo thực thể, message lỗi chặn cả nhóm.
- SNS → nhiều SQS cho fanout; EventBridge cho định tuyến theo nội dung, replay, Scheduler.
- Lambda đọc SQS dùng phản hồi từng phần và giới hạn concurrency; publish sự kiện quan trọng qua outbox.
