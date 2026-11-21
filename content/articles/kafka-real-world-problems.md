---
id: art-kafka-real-world-problems
slug: kafka-real-world-problems
title: "Bài toán thực tế với Kafka: idempotent, hẹn giờ, message lớn, song song, 429"
summary: "Bài toán hay gặp với Kafka: consumer idempotent, hẹn giờ khi không có delay queue, message lớn với claim check, request-reply, song song giữ thứ tự theo key, backfill an toàn, API ngoài trả 429."
topic: kafka
subtopic: "Nâng cao"
level: advanced
readTimeMin: 29
tags: [kafka, idempotent-consumer, delayed-message, claim-check, request-reply, parallel-consumer, backpressure]
updatedAt: 2026-11-13
relatedQuestions: [q-kafka-29, q-kafka-30]
relatedArticles: [kafka-offset-commit, kafka-partitioning-ordering, kafka-error-handling, kafka-exactly-once, kafka-event-design-schema, kafka-outbox-cdc, kafka-production-incidents]
---

Tài liệu Kafka dạy topic, partition, offset. Công việc hằng ngày thì hỏi những câu khác: "gửi email nhắc thanh toán sau 30 phút nếu khách chưa trả", "đơn có 400 dòng hàng vượt giới hạn 1 MB", "nhà cung cấp SMS chỉ cho 50 request/giây", "đội dữ liệu muốn chạy lại 6 tháng sự kiện mà không làm chậm hệ thống đang chạy". Kafka không có sẵn câu trả lời cho phần lớn những câu này; mỗi câu có vài cách giải, mỗi cách một cái bẫy. Bài này gom các bài toán ShopNow gặp nhiều nhất, trình bày cơ chế của lời giải trước rồi code sau, và chỉ rõ cách nào không nên dùng.

## 1. Tổng quan: các bài toán thực tế và tại sao cần lời giải riêng

Mục này trả lời: vì sao những yêu cầu tưởng đơn giản lại khó trên Kafka, và bài viết chọn những bài toán nào.

### 1.1 Vấn đề cần giải quyết

Danh sách yêu cầu của **ShopNow** trong một quý:

- Trừ kho, cộng điểm, gửi email **đúng một lần** dù Kafka giao lại message.
- Nhắc thanh toán **30 phút** sau khi đặt nếu đơn chưa trả; huỷ đơn chưa trả sau **24 giờ**.
- Gửi sự kiện danh mục sản phẩm có ảnh và mô tả dài, có bản ghi **3 MB**.
- Màn hình "báo giá vận chuyển" cần câu trả lời từ `shipping-service` mà hai bên chỉ nói chuyện qua Kafka.
- `notification-service` chỉ có 12 partition nhưng cần gửi 2.000 thông báo/giây, mỗi thông báo gọi API 200 ms.
- Đội dữ liệu cần dựng lại kho từ 6 tháng sự kiện.
- Nhà cung cấp SMS trả **429** khi vượt 50 request/giây.

### 1.2 Vì sao Kafka cần lời giải riêng

Kafka là log có thứ tự, tiêu thụ theo vị trí. Những gì một hàng đợi truyền thống có sẵn (ack từng message, hẹn giờ từng message, ưu tiên, giới hạn kích thước lớn) thì Kafka không có, hoặc có theo cách khác. Ngược lại, Kafka cho những thứ hàng đợi không có: đọc lại, thứ tự theo key, nhiều group độc lập. Lời giải tốt tận dụng điểm mạnh đó thay vì cố bắt Kafka cư xử như hàng đợi.

Hình dung một băng chuyền sân bay dài, chạy một chiều, không dừng. Muốn "giữ lại một vali 30 phút", bạn không thể dừng băng chuyền; bạn nhấc vali sang một khu chờ có đồng hồ. Muốn gửi một kiện quá khổ, bạn gửi phiếu nhận hàng qua băng chuyền, còn kiện hàng đi đường khác.

### 1.3 Dùng để làm gì

Mỗi mục trong bài là một mẫu giải có thể dùng lại:

- Consumer idempotent: nền tảng của mọi mẫu khác.
- Hẹn giờ và xử lý trễ.
- Claim check cho message lớn.
- Request-reply qua Kafka (và khi nào đừng làm).
- Song song cao hơn số partition mà vẫn giữ thứ tự theo key.
- Backfill và phát lại cô lập.
- Giới hạn tốc độ tới phụ thuộc ngoài bằng pause/resume.

### 1.4 Khi nào không cần những mẫu này

Nếu yêu cầu là hàng đợi công việc với hẹn giờ, ưu tiên, ack từng việc, và không cần đọc lại hay thứ tự theo key, RabbitMQ hoặc một bảng việc trong database có thể hợp hơn (bài [Kafka nhập môn](kafka-fundamentals) mục 6). Đừng dựng một "delay queue" phức tạp trên Kafka chỉ vì Kafka đã có sẵn trong hạ tầng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Partition và thứ tự](kafka-partitioning-ordering), [Xử lý lỗi consumer](kafka-error-handling), [Exactly-once](kafka-exactly-once).

- **Mục 2**: thuật ngữ.
- **Mục 3**: cơ chế của từng mẫu: idempotent, hẹn giờ, claim check, request-reply, song song theo key, backfill, pause/resume.
- **Mục 4**: code cho từng bài toán của ShopNow.
- **Mục 5–6**: sai lầm hay gặp; so sánh.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Consumer idempotent** | Xử lý cùng message nhiều lần cho cùng kết quả | Bảng `processed_events` |
| **Khoá idempotent** | Định danh dùng để nhận ra bản trùng | `eventId`, `(orderId, "confirmation-email")` |
| **Delay topic** | Topic chứa việc cần xử lý sau một khoảng cố định | `payment-reminders-30m` |
| **Scheduler bằng bảng** | Bảng lưu việc hẹn giờ, job đọc việc tới hạn | `scheduled_tasks(due_at)` |
| **Claim check** | Lưu nội dung lớn ở kho ngoài, message chỉ chứa tham chiếu | Đường dẫn object storage |
| **Correlation id** | Id ghép phản hồi với yêu cầu | Header `kafka_correlationId` |
| **Key-ordered parallelism** | Xử lý song song các key khác nhau trong một partition, tuần tự trong một key | Parallel Consumer |
| **Backfill** | Xử lý lại khối lượng lớn dữ liệu lịch sử | Dựng lại kho dữ liệu |
| **Pause/resume** | Tạm dừng nhận record của partition mà vẫn ở trong group | `pausePartition` |

**Mô hình tư duy:** coi Kafka là **dòng thời gian bất biến**, và mọi yêu cầu "đặc biệt" được giải bằng **trạng thái bên cạnh** dòng thời gian đó: bảng đã xử lý (idempotent), bảng hẹn giờ (trễ), kho object (message lớn), bảng tương quan (request-reply), bộ đếm offset (song song). Kafka giữ thứ tự và độ bền; trạng thái bên cạnh giữ những gì Kafka không biểu diễn được.

## 3. Cơ chế hoạt động

Mỗi mục con là một mẫu: cơ chế, điều kiện đúng, và hệ quả thực tế.

### 3.1 Consumer idempotent

Kafka giao **ít nhất một lần**: rebalance, khởi động lại, retry, connector CDC phát lặp, phát lại từ DLT đều tạo bản trùng. Consumer idempotent có ba cách, xếp theo độ mạnh:

1. **Ghi tự nhiên idempotent**: thao tác bản chất không đổi khi lặp: `UPSERT` trạng thái theo khoá kèm guard phiên bản (`WHERE version < :v`), `SET status = 'PAID'`, ghi đè tài liệu tìm kiếm. Không cần bảng phụ.
2. **Bảng đã xử lý trong cùng transaction**: 
   1. Mở transaction database.
   2. `INSERT INTO processed_events(consumer, event_id) ... ON CONFLICT DO NOTHING`.
   3. Nếu không chèn được (đã có): bản trùng, commit rỗng, trả về.
   4. Nếu chèn được: thực hiện nghiệp vụ.
   5. Commit: đánh dấu và nghiệp vụ cùng thành công hoặc cùng huỷ.
   6. Offset Kafka commit sau (at-least-once); chết giữa 5 và 6 thì lần giao lại bị bước 3 chặn.
3. **Khoá idempotent ở phía nhận ngoài**: với tác dụng phụ ra ngoài database (gửi email, gọi API thanh toán), gửi kèm idempotency key để phía nhận loại trùng; nếu phía nhận không hỗ trợ, ghi "đang gửi" trước, gửi, rồi ghi "đã gửi" và chấp nhận một cửa sổ nhỏ có thể trùng.

Cách 2 chỉ đúng khi kiểm tra và nghiệp vụ nằm **trong cùng một transaction** của **cùng một database**. Kiểm tra bằng `SELECT` rồi mới `INSERT` ở hai bước tách rời là có cửa sổ tranh chấp (hai consumer cùng thấy "chưa xử lý" trong lúc rebalance).

```flow
title: Consumer idempotent bỏ bản trùng bằng khoá duy nhất trong cùng transaction
actors: Broker, loyalty-service, PostgreSQL
Broker --> loyalty-service: OrderPaid ORD-901, eventId e-77 (lần 1)
loyalty-service -> PostgreSQL: BEGIN; INSERT processed_events(loyalty, e-77) | Chèn được: chưa từng xử lý.
loyalty-service -> PostgreSQL: UPDATE points SET balance = balance + 450 WHERE customer = C-9
loyalty-service -> PostgreSQL: COMMIT | Đánh dấu và cộng điểm cùng commit.
loyalty-service -x Broker: pod bị kill trước khi commit offset
Broker --> loyalty-service: rebalance, giao lại OrderPaid ORD-901, eventId e-77 (lần 2)
loyalty-service -> PostgreSQL: BEGIN; INSERT processed_events(loyalty, e-77) ON CONFLICT DO NOTHING
PostgreSQL --> loyalty-service: 0 dòng: đã xử lý | Không cộng điểm lần hai.
loyalty-service -> PostgreSQL: COMMIT rỗng, rồi commit offset
```

Hệ quả thực tế: chọn **khoá** đúng là phần khó nhất. `eventId` do producer sinh một lần là tốt nhất. `(topic, partition, offset)` sai khi cùng sự kiện được ghi lại ở offset khác (phát lại từ DLT, outbox phát lặp). Khoá nghiệp vụ (`orderId` + "confirmation-email") đúng khi nghiệp vụ chỉ được làm một lần cho mỗi thực thể, kể cả khi producer phát hai sự kiện khác id.

### 3.2 Xử lý trễ và hẹn giờ

Kafka không có "giao message này sau 30 phút". Ba cách:

1. **Delay topic theo mức cố định**: các topic `reminders-1m`, `reminders-30m`, `reminders-24h`; mỗi record mang thời điểm tới hạn. Consumer của topic đọc record đầu; chưa tới hạn thì **tạm dừng partition** tới thời điểm đó (không ngủ thread, không vượt `max.poll.interval.ms`), rồi xử lý. Vì mọi record trong topic có cùng độ trễ và được ghi theo thứ tự thời gian, record đầu luôn tới hạn sớm nhất: tạm dừng theo record đầu là đúng. Đây chính là cơ chế của `@RetryableTopic` (bài [Xử lý lỗi](kafka-error-handling)).
2. **Scheduler bằng bảng database**: ghi `scheduled_tasks(id, due_at, type, payload, status)`; job đọc `WHERE due_at <= now() AND status = 'PENDING' FOR UPDATE SKIP LOCKED`, thực hiện (hoặc phát một sự kiện Kafka), đánh dấu xong. Hỗ trợ **thời điểm tuỳ ý** và **huỷ** (đơn đã trả thì xoá lịch nhắc), điều delay topic không làm được.
3. **Kafka Streams với punctuator và state store**: lưu việc theo thời điểm trong state store, punctuator theo wall-clock quét việc tới hạn. Mạnh, nhưng chỉ đáng khi đã dùng Streams.

Cái **không** làm: `Thread.sleep(30 phút)` trong listener (consumer bị loại khỏi group, partition đứng), hoặc seek lại liên tục cùng record chưa tới hạn (tải vô ích).

Hệ quả thực tế: "nhắc sau 30 phút **nếu chưa trả**" là bài toán có điều kiện huỷ, phù hợp với scheduler bằng bảng hoặc delay topic kèm kiểm tra trạng thái lúc tới hạn ("đơn đã trả chưa?") thay vì cố huỷ message đã ghi.

### 3.3 Message lớn: claim check

Giới hạn mặc định ~1 MB tồn tại ở producer, broker, consumer và replication (bài [Producer không mất message](kafka-producer-reliability) mục 4.6). Nâng giới hạn làm tăng bộ nhớ, độ trễ, thời gian sao chép cho **mọi** người dùng cluster. Claim check:

1. Producer tải nội dung lớn lên object storage với khoá có phiên bản hoặc nội dung băm (`catalog/SKU-1/v42.json`).
2. Producer gửi message nhỏ: id, phiên bản, đường dẫn, kích thước, checksum, cộng các field nhỏ mà consumer hay dùng để lọc.
3. Consumer cần nội dung thì tải từ object storage; consumer chỉ cần metadata thì không tải.
4. Vòng đời object dài hơn retention của topic (consumer đọc lại sự kiện cũ vẫn tải được).

Hệ quả thực tế: tách "dòng sự kiện" khỏi "dữ liệu nặng"; cái giá là thêm một phụ thuộc lúc đọc và vấn đề nhất quán (object phải được ghi **trước** khi gửi message, không bao giờ ghi đè cùng khoá).

### 3.4 Request-reply qua Kafka

Spring Kafka có `ReplyingKafkaTemplate`:

1. Phía yêu cầu gửi record kèm header `REPLY_TOPIC` (topic trả lời) và `CORRELATION_ID`; nhận về một future.
2. Phía phục vụ (`@KafkaListener` + `@SendTo`) xử lý, gửi kết quả tới topic trong `REPLY_TOPIC`, sao chép `CORRELATION_ID`.
3. Một listener container phía yêu cầu đọc topic trả lời, ghép theo correlation id, hoàn thành future; quá thời gian chờ (mặc định 5 giây) thì future lỗi.

Điểm khó: có nhiều instance phía yêu cầu. Nếu chúng cùng group đọc chung một topic trả lời, phản hồi có thể tới **instance khác** với instance đang chờ. Phải để mỗi instance có topic trả lời riêng, hoặc partition trả lời riêng (header `REPLY_PARTITION` và gán partition cố định), hoặc mỗi instance một group đọc mọi partition và bỏ qua phản hồi không phải của mình.

Hệ quả thực tế: request-reply qua Kafka hợp với việc **bất đồng bộ dài** (báo giá tính trong vài giây, công việc chạy nền) giữa các hệ thống chỉ nói chuyện qua Kafka. Cho API đồng bộ của người dùng, HTTP hoặc gRPC đơn giản và nhanh hơn.

### 3.5 Song song nhiều hơn số partition mà giữ thứ tự theo key

Listener container xử lý mỗi partition trên một thread. 12 partition, mỗi record gọi API 200 ms: tối đa 60 record/giây. Tăng partition thì phá thứ tự hiện có và tốn tài nguyên. Cách khác: xử lý **song song theo key** bên trong một partition:

1. Một thread poll nhận lô record.
2. Mỗi record được đưa vào **hàng đợi của key** của nó (hash key → một trong N worker, hoặc hàng đợi theo từng key).
3. Record cùng key xử lý tuần tự; key khác nhau xử lý song song.
4. Offset chỉ được commit tới vị trí mà **mọi** record phía trước đã xong (low watermark); record xong rồi nhưng có record trước chưa xong thì chưa commit được.
5. Khi bị thu hồi partition, chờ (hoặc huỷ) công việc đang chạy của partition đó trước khi commit.

Thư viện **Confluent Parallel Consumer** làm đúng việc này, kèm lưu thông tin record đã xong lẻ tẻ vào metadata của offset để khởi động lại không phải làm lại quá nhiều. Tự viết được, nhưng bước 4 và 5 là chỗ hay sai (mục 5.4).

### 3.6 Backfill và phát lại cô lập

Đọc lại 6 tháng dữ liệu có ba rủi ro: đọc dữ liệu cũ khỏi page cache đẩy dữ liệu nóng ra (làm chậm consumer và producer đang chạy, bài [Lưu trữ](kafka-storage-retention) mục 3.6); consumer backfill có tác dụng phụ (email) nếu dùng nhầm code; và tranh tài nguyên với consumer chính (database đích).

Cách cô lập:

1. **Group riêng** cho backfill, đặt tên có ngày; không động tới group chính.
2. **Triển khai riêng** với cấu hình riêng: tắt mọi tác dụng phụ ra ngoài (cờ `backfill.mode=true`), ghi vào bảng hoặc index tạm rồi chuyển đổi.
3. **Giới hạn tốc độ**: quota consumer của Kafka (`consumer_byte_rate` theo client id) để broker giới hạn băng thông; và giới hạn ở đích (số kết nối database).
4. **Dữ liệu quá retention**: lấy từ tiered storage nếu có, hoặc từ kho lưu trữ dài hạn (connector S3 sink đã lưu sự kiện), không từ Kafka.

### 3.7 Giới hạn tốc độ và tạm dừng khi phụ thuộc trả 429

Khi nhà cung cấp SMS trả 429 kèm `Retry-After: 10`:

1. Retry chặn với thread ngủ: an toàn tới ngưỡng `max.poll.interval.ms`, nhưng nếu nhiều record liên tiếp đều 429, tổng thời gian ngủ có thể vượt ngưỡng.
2. Retry không chặn: đẩy hàng loạt record sang topic retry, tất cả quay lại cùng lúc khi hết hạn, lại 429: tạo đợt sóng.
3. **Pause/resume**: dừng nhận record của partition (consumer vẫn `poll` để giữ chỗ trong group), chờ hết `Retry-After`, tiếp tục từ chính record bị 429. Kết hợp với **giới hạn tốc độ chủ động** (token bucket 45 request/giây) để ít khi chạm 429.

```flow
title: API bên ngoài trả 429: tạm dừng partition, chờ, tiếp tục mà không bị loại khỏi group
actors: Listener container, sms-sender, SMS provider, Group coordinator
Listener container -> sms-sender: record offset 5120 (OrderShipped ORD-33)
sms-sender -> SMS provider: POST /messages
SMS provider --> sms-sender: 429, Retry-After 10 giây
sms-sender --> Listener container: ném RateLimitedException(10 giây)
Listener container -> Listener container: error handler: seek về 5120, tạm dừng partition 10 giây | Không ngủ thread: vòng poll vẫn chạy nhưng không nhận record.
Listener container -> Group coordinator: poll() và heartbeat bình thường | max.poll.interval.ms không bị vượt, không rebalance.
Listener container -> Listener container: hết 10 giây: resume partition
Listener container -> sms-sender: record offset 5120 lần nữa
sms-sender -> SMS provider: POST /messages (qua token bucket 45/giây)
SMS provider --> sms-sender: 202
Listener container -> Listener container: commit 5121 | Thứ tự giữ nguyên, không record nào bị đẩy sang topic khác.
```

## 4. Sử dụng trong thực tế

### 4.1 Idempotent: cộng điểm và gửi email xác nhận

Cộng điểm dùng bảng đã xử lý (mục 3.1, sơ đồ trên). Gửi email dùng khoá nghiệp vụ, vì chính sách là "mỗi đơn một email xác nhận" bất kể có bao nhiêu sự kiện:

```java
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
class ConfirmationEmailSender {
    private final JdbcClient jdbc;
    private final EmailProvider provider;

    ConfirmationEmailSender(JdbcClient jdbc, EmailProvider provider) { this.jdbc = jdbc; this.provider = provider; }

    void sendConfirmationOnce(String orderId, String customerId) {
        int claimed = jdbc.sql("""
                INSERT INTO sent_notifications (kind, business_key, status, created_at)
                VALUES ('order-confirmation', :orderId, 'SENDING', now())
                ON CONFLICT (kind, business_key) DO NOTHING""")
            .param("orderId", orderId).update();
        if (claimed == 0) return;                                        // đã gửi hoặc đang gửi

        provider.send(customerId, "order-confirmation", orderId,
                      /* idempotency key */ "order-confirmation:" + orderId);
        jdbc.sql("UPDATE sent_notifications SET status = 'SENT' WHERE kind = 'order-confirmation' AND business_key = :orderId")
            .param("orderId", orderId).update();
    }
}
```

Điểm quyết định:

- Ghi "SENDING" **trước** khi gửi (tự động commit, ngoài transaction dài): nếu pod chết sau khi gửi mà trước khi đánh dấu SENT, lần giao lại thấy dòng đã có và **không** gửi lại; đổi lại, nếu chết **trước** khi gửi, email bị bỏ lỡ. Một job quét dòng `SENDING` quá 10 phút để gửi lại có kiểm tra (nhà cung cấp có idempotency key nên gửi lại an toàn).
- Idempotency key gửi kèm cho nhà cung cấp: lớp bảo vệ thứ hai ở phía nhận.
- Dọn bảng: giữ 90 ngày, lâu hơn mọi khả năng giao lại.

### 4.2 Nhắc thanh toán sau 30 phút, huỷ đơn sau 24 giờ

Bài toán có điều kiện huỷ, thời điểm khác nhau: dùng scheduler bằng bảng, kích hoạt bởi sự kiện Kafka.

```sql
CREATE TABLE scheduled_tasks (
  id        uuid PRIMARY KEY,
  kind      varchar(64) NOT NULL,
  ref_id    varchar(64) NOT NULL,
  due_at    timestamptz NOT NULL,
  status    varchar(16) NOT NULL DEFAULT 'PENDING',
  UNIQUE (kind, ref_id)
);
CREATE INDEX scheduled_tasks_due ON scheduled_tasks (due_at) WHERE status = 'PENDING';
```

```java
@KafkaListener(topics = "order-events", groupId = "payment-reminder")
@Transactional
void onOrderEvent(OrderEvent e) {
    switch (e.type()) {
        case "OrderPlaced" -> {
            schedule("payment-reminder", e.orderId(), e.occurredAt().plus(Duration.ofMinutes(30)));
            schedule("unpaid-cancel", e.orderId(), e.occurredAt().plus(Duration.ofHours(24)));
        }
        case "OrderPaid", "OrderCancelled" -> cancelAll(e.orderId());   // huỷ lịch khi không còn cần
        default -> { }
    }
}

@Scheduled(fixedDelay = 5_000)
@Transactional
public void fireDueTasks() {
    var due = jdbc.sql("""
            SELECT id, kind, ref_id FROM scheduled_tasks
             WHERE status = 'PENDING' AND due_at <= now()
             ORDER BY due_at LIMIT 100 FOR UPDATE SKIP LOCKED""")
        .query(DueTask.class).list();
    for (DueTask t : due) {
        if (orders.isStillUnpaid(t.refId())) {                           // kiểm tra lại lúc tới hạn
            outbox.add("reminder", t.refId(), t.kind(), new ReminderDue(t.refId(), t.kind()));
        }
        jdbc.sql("UPDATE scheduled_tasks SET status = 'DONE' WHERE id = :id").param("id", t.id()).update();
    }
}
```

Điểm quyết định:

- `schedule(...)` dùng `INSERT ... ON CONFLICT (kind, ref_id) DO NOTHING`: sự kiện `OrderPlaced` giao lại không tạo lịch trùng.
- Tính `due_at` từ `occurredAt` của sự kiện, không từ `now()`: consumer tụt lag 10 phút thì lịch vẫn đúng giờ.
- Kiểm tra lại trạng thái lúc tới hạn: sự kiện `OrderPaid` có thể tới muộn hơn mốc nhắc, hoặc bị bỏ lỡ.
- Phát kết quả qua outbox (cùng transaction với việc đánh dấu DONE): không mất, không thừa.
- Độ chính xác ±5 giây (chu kỳ job): đủ cho nhắc thanh toán.

Biến thể với delay topic: nếu chỉ có một mức trễ cố định và không cần huỷ, `@RetryableTopic` với một ngoại lệ "chưa tới hạn" hoặc một topic `payment-reminders-30m` có consumer tạm dừng theo thời điểm tới hạn là đủ, không cần bảng.

### 4.3 Claim check cho sự kiện danh mục

```java
import java.security.MessageDigest;
import java.util.HexFormat;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

record ProductDetailsChanged(String sku, long version, String detailsUri, long sizeBytes,
                             String sha256, String category, boolean active) {}

class CatalogPublisher {
    private final S3Client s3;
    private final KafkaTemplate<String, Object> kafka;

    CatalogPublisher(S3Client s3, KafkaTemplate<String, Object> kafka) { this.s3 = s3; this.kafka = kafka; }

    void publish(String sku, long version, byte[] detailsJson, String category, boolean active) throws Exception {
        String key = "catalog/" + sku + "/v" + version + ".json";        // không bao giờ ghi đè
        s3.putObject(PutObjectRequest.builder().bucket("shopnow-events").key(key)
                       .contentType("application/json").build(), RequestBody.fromBytes(detailsJson));
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(detailsJson));
        kafka.send("catalog-events", sku, new ProductDetailsChanged(sku, version,
                   "s3://shopnow-events/" + key, detailsJson.length, sha, category, active));
    }
}
```

Điểm quyết định: ghi object **trước**, gửi sự kiện **sau** (consumer không bao giờ thấy tham chiếu tới object chưa tồn tại); khoá có phiên bản để không ghi đè; mang theo `category`, `active` để consumer lọc mà không tải object; checksum để phát hiện object hỏng. Vòng đời bucket: giữ 400 ngày, dài hơn retention 1 năm của topic. Nếu dùng outbox, việc tải object nằm trước transaction database; object mồ côi (transaction rollback) được dọn bằng quy tắc vòng đời.

### 4.4 Request-reply: báo giá vận chuyển

`checkout-service` cần báo giá từ `shipping-service` (tính theo nhiều hãng, 1–3 giây), hai bên chỉ nói chuyện qua Kafka:

```java
import java.time.Duration;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.requestreply.ReplyingKafkaTemplate;

@Bean
ConcurrentMessageListenerContainer<String, ShippingQuote> repliesContainer(
        ConcurrentKafkaListenerContainerFactory<String, ShippingQuote> factory,
        @Value("${POD_NAME}") String podName) {
    var container = factory.createContainer("shipping-quote-replies." + podName);   // topic riêng mỗi instance
    container.getContainerProperties().setGroupId("checkout-replies-" + podName);
    return container;
}

@Bean
ReplyingKafkaTemplate<String, QuoteRequest, ShippingQuote> quoteTemplate(
        ProducerFactory<String, QuoteRequest> pf,
        ConcurrentMessageListenerContainer<String, ShippingQuote> repliesContainer) {
    var t = new ReplyingKafkaTemplate<>(pf, repliesContainer);
    t.setDefaultReplyTimeout(Duration.ofSeconds(5));
    return t;
}

// sử dụng
ShippingQuote quote(QuoteRequest req) throws Exception {
    var record = new ProducerRecord<String, QuoteRequest>("shipping-quote-requests", req.cartId(), req);
    return quoteTemplate.sendAndReceive(record).get(5, java.util.concurrent.TimeUnit.SECONDS).value();
}
```

Phía `shipping-service`:

```java
@KafkaListener(topics = "shipping-quote-requests", groupId = "shipping-quotes")
@SendTo        // trả lời tới topic trong header REPLY_TOPIC của yêu cầu
ShippingQuote quote(QuoteRequest req) { return calculator.quote(req); }
```

Điểm quyết định:

- Topic trả lời **riêng mỗi instance** (tạo khi pod khởi động, xoá khi scale xuống bằng job dọn), để phản hồi không lạc sang pod khác. Với số pod lớn, dùng một topic trả lời với `REPLY_PARTITION` và gán partition cố định cho từng pod.
- Timeout 5 giây và phương án dự phòng (giá vận chuyển mặc định theo vùng) khi quá hạn: người dùng không chờ vô hạn.
- Đây là ngoại lệ, không phải mặc định: nếu `shipping-service` có API HTTP, gọi trực tiếp đơn giản hơn nhiều.

### 4.5 Gửi 2.000 thông báo/giây với 12 partition

Với Confluent Parallel Consumer (thư viện `io.confluent.parallelconsumer:parallel-consumer-core`):

```java
import io.confluent.parallelconsumer.ParallelConsumerOptions;
import io.confluent.parallelconsumer.ParallelConsumerOptions.ProcessingOrder;
import io.confluent.parallelconsumer.ParallelStreamProcessor;
import java.util.List;
import org.apache.kafka.clients.consumer.KafkaConsumer;

KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props);    // enable.auto.commit=false
var options = ParallelConsumerOptions.<String, String>builder()
        .ordering(ProcessingOrder.KEY)          // tuần tự trong một key, song song giữa các key
        .maxConcurrency(500)                    // tối đa 500 record đang xử lý cùng lúc
        .consumer(consumer)
        .build();
ParallelStreamProcessor<String, String> processor = ParallelStreamProcessor.createEosStreamProcessor(options);
processor.subscribe(List.of("notification-requests"));
processor.poll(ctx -> pushProvider.send(parse(ctx.getSingleConsumerRecord().value())));
```

Tính toán: 2.000 thông báo/giây × 0,2 giây = 400 lời gọi đồng thời; `maxConcurrency(500)` có dư. Key là `customerId`: các thông báo của một khách đi theo thứ tự, các khách khác nhau song song.

Điểm quyết định:

- `ProcessingOrder.KEY` thay vì `UNORDERED`: thông báo "đã giao" không tới trước "đang giao" của cùng khách.
- Thư viện tự commit offset theo low watermark và lưu record đã xong lẻ tẻ vào metadata offset: khởi động lại không gửi lại mọi thứ sau low watermark.
- Vẫn cần idempotent: song song cao làm cửa sổ "đã gửi nhưng chưa commit" lớn hơn.
- Kiểm tra giới hạn phía nhà cung cấp (mục 4.7): song song 500 có thể vượt hạn mức của họ.

Thư viện tự viết theo mục 3.5 làm được, nhưng hãy viết test cho rebalance giữa chừng trước khi tin nó.

### 4.6 Backfill 6 tháng cho kho dữ liệu

```yaml
# deployment riêng: warehouse-backfill
spring:
  kafka:
    consumer:
      group-id: warehouse-backfill-2026-11
      client-id: warehouse-backfill
      max-poll-records: 2000
      properties:
        fetch.min.bytes: 1048576
        fetch.max.wait.ms: 500
shopnow:
  backfill:
    mode: true                 # tắt mọi tác dụng phụ ra ngoài
    target-schema: staging     # ghi vào schema tạm, chuyển đổi sau
```

Quota phía broker giới hạn băng thông của client backfill:

```bash
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter \
  --entity-type clients --entity-name warehouse-backfill \
  --add-config consumer_byte_rate=20971520      # 20 MB/giây mỗi broker
```

Điểm quyết định:

- Group riêng, client id riêng: quota áp đúng client này, lag của group chính không bị ảnh hưởng.
- Ghi vào schema tạm, đối soát rồi mới hoán đổi: lỗi giữa chừng không làm hỏng bảng đang phục vụ báo cáo.
- `fetch.min.bytes` 1 MB: lấy lô lớn, ít request, phù hợp đọc tuần tự dữ liệu cũ.
- Theo dõi độ trễ produce và fetch của consumer chính trong lúc backfill; tăng hoặc giảm quota theo đó. Dữ liệu cũ hơn retention lấy từ bản lưu S3 (connector S3 sink đã lưu `order-events` theo giờ).

### 4.7 Giới hạn tốc độ SMS: token bucket và tạm dừng khi 429

```java
import java.time.Duration;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ContainerPausingBackOffHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerContainerPauseService;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.util.backoff.FixedBackOff;

@Bean
DefaultErrorHandler smsErrorHandler(DeadLetterPublishingRecoverer recoverer,
                                    KafkaListenerEndpointRegistry registry, TaskScheduler scheduler) {
    var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(2_000, 3),
            new ContainerPausingBackOffHandler(new ListenerContainerPauseService(registry, scheduler)));
    handler.setBackOffFunction((record, ex) ->
        ex.getCause() instanceof RateLimitedException r
            ? new FixedBackOff(r.retryAfter().toMillis(), 30)   // chờ đúng Retry-After, tối đa 30 lần
            : null);                                            // lỗi khác: backoff mặc định
    return handler;
}
```

Listener gọi nhà cung cấp qua một token bucket (ví dụ Bucket4j, 45 token/giây chia cho số pod) và ném `RateLimitedException(retryAfter)` khi nhận 429.

Điểm quyết định (rút gọn): `ContainerPausingBackOffHandler` tạm dừng (thay vì ngủ thread) trong thời gian backoff, nên chờ dài không vượt `max.poll.interval.ms`; `setBackOffFunction` chọn backoff theo ngoại lệ: 429 chờ đúng `Retry-After`, lỗi khác theo mặc định. Token bucket chủ động giữ tốc độ dưới hạn mức nên 429 là ngoại lệ chứ không phải chế độ hoạt động. Hạn mức chia theo pod phải được tính lại khi autoscaler đổi số pod; một bộ giới hạn tốc độ dùng chung (Redis) chính xác hơn khi số pod thay đổi nhiều.

## 5. Bẫy thường gặp và sự cố

### 5.1 Kiểm tra trùng ở ngoài transaction

- **Triệu chứng:** thỉnh thoảng khách được cộng điểm hai lần, chỉ xảy ra quanh lúc deploy.
- **Nguyên nhân gốc:** `if (!repo.existsByEventId(id)) { addPoints(); repo.save(id); }` ở hai bước; trong lúc rebalance, hai consumer cùng xử lý một record, cùng thấy "chưa có".
- **Khắc phục ngay:** điều chỉnh điểm theo nhật ký.
- **Phòng ngừa:** khoá duy nhất và `INSERT ... ON CONFLICT` trong **cùng** transaction với nghiệp vụ.

### 5.2 Ngủ trong listener để chờ tới hạn

- **Triệu chứng:** sau khi thêm tính năng nhắc thanh toán, group `payment-reminder` rebalance liên tục, lag tăng.
- **Nguyên nhân gốc:** listener `Thread.sleep` tới thời điểm nhắc; vượt `max.poll.interval.ms`.
- **Khắc phục ngay:** bỏ sleep, chuyển sang scheduler bằng bảng.
- **Phòng ngừa:** review code: không có `sleep` dài trong listener.

### 5.3 Nâng giới hạn kích thước message cho cả cluster

- **Triệu chứng:** sau khi nâng `message.max.bytes` lên 20 MB để chứa sự kiện danh mục, độ trễ p99 của mọi topic tăng; follower thỉnh thoảng rời ISR khi có batch lớn.
- **Nguyên nhân gốc:** message lớn làm request fetch và replication nặng, bộ nhớ broker và consumer tăng đột biến.
- **Khắc phục ngay:** giới hạn lại theo topic (`max.message.bytes`), chỉ topic danh mục được nâng tạm.
- **Phòng ngừa:** claim check; giới hạn kích thước ở tầng nghiệp vụ.

### 5.4 Song song tự viết làm mất message

- **Triệu chứng:** một phần nhỏ thông báo không bao giờ được gửi; chỉ xảy ra khi scale pod.
- **Nguyên nhân gốc:** listener đẩy record vào thread pool rồi trả về; container commit offset của cả lô trong khi worker còn làm; partition bị thu hồi, pod tắt, việc dở mất.
- **Khắc phục ngay:** đối soát và gửi bù.
- **Phòng ngừa:** dùng thư viện commit theo low watermark và xử lý thu hồi partition; hoặc giữ xử lý đồng bộ và tăng partition.

### 5.5 Request-reply với topic trả lời dùng chung

- **Triệu chứng:** khoảng 2/3 yêu cầu báo giá hết thời gian chờ khi có 3 pod `checkout-service`, dù `shipping-service` trả lời trong 1 giây.
- **Nguyên nhân gốc:** ba pod cùng group đọc chung topic trả lời; phản hồi tới pod khác pod đang chờ, bị bỏ qua.
- **Khắc phục ngay:** topic hoặc partition trả lời riêng mỗi pod.
- **Phòng ngừa:** test với nhiều instance; cân nhắc HTTP cho tương tác đồng bộ.

### 5.6 Backfill làm chậm cả cluster

- **Triệu chứng:** trong lúc dựng lại kho dữ liệu, độ trễ produce của `payment-service` tăng gấp 5, consumer chính tụt lag.
- **Nguyên nhân gốc:** backfill đọc dữ liệu 6 tháng tuổi với tốc độ tối đa, đẩy dữ liệu nóng khỏi page cache, đĩa broker bão hoà.
- **Khắc phục ngay:** dừng backfill, đặt quota rồi chạy lại.
- **Phòng ngừa:** quota cho client backfill, chạy giờ thấp điểm, dùng tiered storage hoặc bản lưu S3 cho dữ liệu cũ.

:::pitfall Retry dồn dập khi phụ thuộc đang giới hạn tốc độ
Gặp 429 rồi retry ngay, hoặc đẩy hàng nghìn record sang topic retry cùng hẹn giờ, tạo đợt sóng làm phụ thuộc tiếp tục trả 429 hoặc khoá tài khoản. Giới hạn tốc độ chủ động, tạm dừng theo `Retry-After`, và thêm độ ngẫu nhiên (jitter) vào thời điểm thử lại.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Bài toán | Cách | Ưu điểm | Nhược điểm |
|---|---|---|---|
| Hẹn giờ | Delay topic cố định | Thuần Kafka, thông lượng cao | Không huỷ được, chỉ vài mức trễ |
| Hẹn giờ | Bảng scheduler | Thời điểm tuỳ ý, huỷ được | Tải database, độ chính xác theo chu kỳ |
| Hẹn giờ | RabbitMQ / hàng đợi có delay | Có sẵn | Thêm hệ thống |
| Message lớn | Nâng giới hạn | Đơn giản | Ảnh hưởng cả cluster |
| Message lớn | Claim check | Kafka nhẹ | Thêm phụ thuộc lúc đọc |
| Song song | Tăng partition | Đơn giản, có sẵn | Phá thứ tự hiện có, không giảm được |
| Song song | Song song theo key trong partition | Song song cao, giữ thứ tự theo key | Thư viện thêm, commit phức tạp |
| Request-reply | `ReplyingKafkaTemplate` | Giữ mọi giao tiếp trên Kafka | Định tuyến phản hồi, timeout |
| Request-reply | HTTP/gRPC | Đơn giản, độ trễ thấp | Phụ thuộc thời gian chạy |
| Phụ thuộc giới hạn tốc độ | Pause/resume + token bucket | Giữ thứ tự, không đợt sóng | Cần cấu hình error handler |

## 7. Vận hành production

- **Bảng phụ cần dọn**: `processed_events`, `sent_notifications`, `scheduled_tasks` có job xoá theo tuổi, chỉ mục phù hợp, theo dõi kích thước.
- **Scheduler**: metric số việc quá hạn chưa chạy và tuổi của việc quá hạn lâu nhất; việc tới hạn mà không chạy là sự cố im lặng.
- **Claim check**: tỉ lệ lỗi tải object ở consumer; quy tắc vòng đời bucket dài hơn retention topic; quyền đọc bucket theo service.
- **Request-reply**: tỉ lệ timeout, phân bố độ trễ; dọn topic trả lời của pod đã mất.
- **Song song theo key**: số record đang xử lý, khoảng cách giữa low watermark và record xong mới nhất (khoảng lớn là một key đang kẹt).
- **Backfill**: chạy có lịch, có quota, có người theo dõi; ghi nhận trong lịch thay đổi để đội khác biết khi thấy lưu lượng lạ.
- **Phụ thuộc ngoài**: tỉ lệ 429 theo nhà cung cấp, số lần tạm dừng partition, hạn mức còn lại; cảnh báo khi 429 kéo dài.

## 8. Góc phỏng vấn

:::interview "Kafka không có delay queue: làm retry sau 30 phút, gửi nhắc hẹn giờ, xử lý message lớn thế nào?"
Retry hoặc xử lý trễ theo vài mức cố định: delay topic, mỗi record mang thời điểm tới hạn, consumer tạm dừng partition tới hạn của record đầu (không ngủ thread), đó là cách `@RetryableTopic` làm. Hẹn giờ thời điểm tuỳ ý và có huỷ (nhắc thanh toán nếu chưa trả): bảng `scheduled_tasks` ghi khi nhận sự kiện, job `FOR UPDATE SKIP LOCKED` lấy việc tới hạn, kiểm tra lại trạng thái rồi phát kết quả qua outbox; tính hạn từ thời điểm sự kiện, không từ lúc consumer đọc. Không `sleep` trong listener. Message lớn: claim check, lưu nội dung ở object storage với khoá có phiên bản trước, gửi tham chiếu và vài field để lọc; tránh nâng giới hạn kích thước cho cả cluster.
:::

:::interview "Kafka chỉ đảm bảo at-least-once: làm consumer idempotent thế nào?"
Ba mức: thao tác tự nhiên idempotent (upsert theo khoá với guard phiên bản); bảng đã xử lý với khoá duy nhất, `INSERT ... ON CONFLICT DO NOTHING` trong cùng transaction database với nghiệp vụ, rồi mới commit offset; tác dụng phụ ra ngoài dùng idempotency key gửi cho phía nhận hoặc ghi trạng thái "đang gửi" trước. Khoá nên là `eventId` do producer sinh một lần (không phải topic-partition-offset vì phát lại ở offset khác), hoặc khoá nghiệp vụ khi chính sách là "một lần mỗi thực thể". Sai lầm hay gặp: kiểm tra bằng `SELECT` rồi `INSERT` ở hai bước, tranh chấp lúc rebalance. Bảng phụ cần dọn theo tuổi.
:::

## Key takeaways

- Kafka là dòng thời gian bất biến; yêu cầu đặc biệt được giải bằng trạng thái bên cạnh: bảng đã xử lý, bảng hẹn giờ, kho object.
- Consumer idempotent là nền móng: khoá duy nhất trong cùng transaction với nghiệp vụ, khoá là `eventId` hoặc khoá nghiệp vụ.
- Hẹn giờ có huỷ dùng bảng scheduler; trễ cố định dùng delay topic với tạm dừng partition; không ngủ trong listener.
- Message lớn dùng claim check; song song vượt số partition dùng xử lý theo key với commit theo low watermark.
- Backfill cô lập bằng group riêng và quota; phụ thuộc giới hạn tốc độ dùng token bucket và tạm dừng theo `Retry-After`.
