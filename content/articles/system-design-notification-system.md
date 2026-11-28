---
id: art-system-design-notification-system
slug: system-design-notification-system
title: "Case study hệ thống thông báo: đa kênh, ưu tiên, chống trùng và nhà cung cấp lỗi"
summary: "Thiết kế dịch vụ gửi push, email, SMS, in-app cho hàng triệu người: tách hàng đợi theo ưu tiên, tôn trọng tuỳ chọn người dùng, chống gửi trùng, giới hạn tần suất, thử lại và chuyển nhà cung cấp."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 17
tags: [notification, push-notification, email, sms, priority-queue, deduplication, rate-limiting, case-study]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-39]
relatedArticles: [system-design-webhooks, system-design-message-queues, system-design-idempotency, system-design-resilience, system-design-realtime]
---

Gửi một email trong Spring Boot chỉ mất ba dòng code. Gửi đúng thông báo, qua đúng kênh, cho đúng người, đúng lúc, không trùng, không làm phiền lúc nửa đêm, và không để mã OTP bị kẹt sau đợt quảng cáo năm triệu tin, là một hệ thống riêng. Bài này thiết kế dịch vụ thông báo cho ShopNow theo trình tự một buổi phỏng vấn system design, tập trung vào những quyết định phân biệt một thiết kế chạy được với một thiết kế chịu được ngày 11/11.

## 1. Yêu cầu

Phần này chốt phạm vi trước khi vẽ bất kỳ hộp nào, vì "hệ thống thông báo" có thể hiểu theo rất nhiều cách.

### 1.1 Vì sao cần một dịch vụ riêng

Ban đầu mỗi service của ShopNow tự gửi: order service gửi email xác nhận, auth service gửi SMS OTP, marketing gửi push khuyến mãi. Sau một năm, các vấn đề lộ ra:

- Khách tắt nhận khuyến mãi nhưng vẫn nhận, vì marketing không đọc bảng tuỳ chọn của auth service.
- Đợt khuyến mãi gửi 5 triệu push làm cạn hạn mức của nhà cung cấp; mã OTP đăng nhập tới chậm 15 phút, khách không đăng nhập được.
- Đổi nhà cung cấp SMS phải sửa code ở bốn service.
- Một lỗi retry gửi 7 email "Đơn hàng đã giao" cho cùng một khách.

Một **dịch vụ thông báo** (*notification service*) tập trung là nơi duy nhất biết khách muốn nhận gì, qua kênh nào, ở tần suất nào, và biết nói chuyện với từng nhà cung cấp.

### 1.2 Yêu cầu chức năng

- Kênh: **push** (iOS qua APNs, Android qua FCM), **email**, **SMS**, **in-app** (hộp thư trong app).
- Loại: **giao dịch** (OTP, xác nhận đơn, giao hàng) và **marketing** (khuyến mãi, gợi ý).
- Gửi ngay hoặc **hẹn giờ**; gửi cho một người hoặc một tập người.
- Tôn trọng **tuỳ chọn**: tắt từng loại trên từng kênh, giờ yên tĩnh (*quiet hours*) theo múi giờ của khách.
- Mẫu nội dung (*template*) đa ngôn ngữ, điền biến.
- Theo dõi trạng thái: đã gửi tới nhà cung cấp, đã tới máy, đã mở.

### 1.3 Yêu cầu phi chức năng

- **Ưu tiên**: OTP tới trong vài giây bất kể hệ thống đang gửi bao nhiêu tin marketing.
- **Không mất** thông báo giao dịch; **hạn chế trùng** (at-least-once là chấp nhận được, nhưng phải chống trùng ở mức nghiệp vụ).
- **Chịu lỗi nhà cung cấp**: một nhà cung cấp SMS chết không làm ngừng gửi OTP.
- Không phải mục tiêu: thứ tự tuyệt đối giữa các thông báo, độ trễ dưới 1 giây cho marketing.

### 1.4 Ước lượng

Số liệu minh hoạ: 20 triệu khách, mỗi ngày trung bình 30 triệu thông báo giao dịch và tối đa 50 triệu tin marketing (một đợt lớn).

- Giao dịch: 30 triệu / 86.400 ≈ **350 tin/giây**, đỉnh gấp 5 lần ≈ 1.750 tin/giây.
- Marketing: 50 triệu tin muốn gửi xong trong 1 giờ ≈ **14.000 tin/giây** trong đợt chạy.
- Lưu trạng thái: 80 triệu bản ghi/ngày × khoảng 300 byte ≈ 24 GB/ngày; giữ 90 ngày ≈ 2,2 TB. Lớn, ghi nhiều, đọc ít: hợp với database kiểu wide-column hoặc bảng phân vùng theo ngày.

Con số quan trọng nhất là **tỉ lệ 40 lần** giữa đỉnh marketing và mức giao dịch bình thường. Nếu hai luồng dùng chung một hàng đợi, OTP chắc chắn bị kẹt.

## 2. Thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **APNs / FCM** | Dịch vụ của Apple / Google chuyển push tới thiết bị | Server gửi tới FCM, FCM gửi tới điện thoại |
| **Device token** | Chuỗi định danh một bản cài app trên một thiết bị, do APNs/FCM cấp | Một khách có 2 điện thoại = 2 token |
| **Template** | Nội dung mẫu có biến | "Đơn {orderId} đang được giao" |
| **Preference** | Tuỳ chọn nhận thông báo của khách theo loại và kênh | Tắt marketing qua SMS |
| **Quiet hours** | Khung giờ không gửi tin không khẩn | 22:00–07:00 giờ địa phương |
| **Dedup key** | Khoá xác định "cùng một thông báo" để chống gửi trùng | `order-shipped:ord_123` |
| **Fan-out** | Một yêu cầu gửi tách thành nhiều tin (nhiều người, nhiều kênh, nhiều thiết bị) | 1 chiến dịch → 5 triệu tin |
| **Provider** | Nhà cung cấp hạ tầng gửi (SMS gateway, dịch vụ email) | Hai nhà cung cấp SMS để dự phòng |

## 3. API

Phần này định nghĩa hợp đồng mà các service khác dùng, vì nó quyết định trách nhiệm nằm ở đâu.

Service gọi tới **không** chọn kênh hay soạn nội dung; nó chỉ nói "sự kiện gì, cho ai, dữ liệu gì". Dịch vụ thông báo quyết định phần còn lại dựa trên template và tuỳ chọn.

```json
POST /v1/notifications
Idempotency-Key: order-shipped:ord_123

{
  "type": "ORDER_SHIPPED",
  "recipient": { "customerId": "cus_42" },
  "data": { "orderId": "ord_123", "carrier": "GHN", "eta": "2026-11-24" },
  "priority": "TRANSACTIONAL",
  "sendAt": null
}
-> 202 Accepted  { "notificationId": "ntf_9a7..." }
```

Trả `202` vì việc gửi diễn ra bất đồng bộ. Phần lớn service nội bộ sẽ không gọi HTTP mà **phát sự kiện** (`OrderShipped`) lên message broker; dịch vụ thông báo nghe sự kiện và tự quyết định có gửi gì không. Cách này giữ order service không phụ thuộc dịch vụ thông báo (xem bài [Message queue](system-design-message-queues)). Chiến dịch marketing có API riêng nhận một **phân khúc** khách (segment) thay vì từng người.

## 4. Kiến trúc tổng thể

Phần này vẽ các thành phần và đường đi của một thông báo, rồi giải thích lý do của từng ranh giới.

```text
 Order/Auth/Marketing                 Notification service
 ---------------------   +----------------------------------------------+
 sự kiện / API --------> | 1. Ingest: kiểm tra, idempotency, lưu bản ghi |
                         | 2. Planner: template + preference + quiet hrs |
                         |    -> tách thành từng "delivery" theo kênh    |
                         +----------------------+-----------------------+
                                                |
             +----------------+-----------------+----------------+
             v                v                 v                v
      [push.critical]  [push.bulk]       [sms.critical]   [email.bulk] ...
             |                |                 |                |
       Push workers     Push workers       SMS workers     Email workers
       (riêng, ít)      (nhiều, có hạn mức) (có failover)  (theo hạn mức)
             |                |                 |                |
          APNs/FCM         APNs/FCM        SMS-A / SMS-B     Email provider
                                                |
                         trạng thái + callback  v
                         [delivery store]  <- webhook "delivered/bounced"
```

Luồng một thông báo giao hàng:

1. **Ingest** nhận sự kiện `OrderShipped`, kiểm tra dữ liệu, chống trùng theo dedup key, lưu bản ghi thông báo ở trạng thái `ACCEPTED`.
2. **Planner** nạp template `ORDER_SHIPPED`, đọc tuỳ chọn của khách (bật push và email, tắt SMS), đọc danh sách thiết bị (2 token), kiểm tra quiet hours (giao dịch được bỏ qua quiet hours), sinh ra **3 delivery**: 2 push, 1 email.
3. Mỗi delivery vào **hàng đợi theo kênh và mức ưu tiên**.
4. **Worker** của kênh lấy delivery, render nội dung, gọi nhà cung cấp, ghi trạng thái `SENT` hoặc lỗi.
5. Nhà cung cấp gọi lại **webhook** khi tin đã tới hoặc bị trả về (email bounce), dịch vụ cập nhật trạng thái.

Tách Planner khỏi worker vì hai việc có nhịp khác nhau: lập kế hoạch tốn truy vấn database (tuỳ chọn, thiết bị) nhưng nhanh; gửi phụ thuộc nhà cung cấp bên ngoài, chậm và có hạn mức. Tách theo kênh vì mỗi nhà cung cấp có hạn mức, kiểu lỗi và chi phí riêng; email chậm không được làm chậm push.

## 5. Đi sâu

Phần này đi vào bốn quyết định mà người phỏng vấn thường đào sâu nhất.

### 5.1 Ưu tiên: OTP không bao giờ xếp sau quảng cáo

Một hàng đợi chung với "trường ưu tiên" trong message không đủ: phần lớn broker xử lý theo thứ tự, và 5 triệu tin marketing đã nằm trong hàng đợi trước OTP. Giải pháp là **tách hàng đợi vật lý** và **tách worker**:

- `*.critical` (OTP, bảo mật, thanh toán): hàng đợi riêng, worker riêng, luôn có công suất dư, **không** bị giới hạn bởi chiến dịch.
- `*.transactional` (đơn hàng, giao hàng): hàng đợi riêng.
- `*.bulk` (marketing): worker riêng với **hạn mức tốc độ** chủ động, để chừa phần hạn mức nhà cung cấp cho hai mức trên.

Hạn mức nhà cung cấp là tài nguyên chung. Nếu FCM cho phép một tốc độ nhất định trên một project, worker bulk chỉ được dùng một phần, ví dụ 70%, phần còn lại dành cho critical và transactional. Đây là áp dụng của **bulkhead** (xem bài [Resilience](system-design-resilience)) ở mức hàng đợi.

### 5.2 Chống trùng

Message broker giao **ít nhất một lần**: worker gửi push thành công nhưng chết trước khi ack, message được giao lại, khách nhận hai lần. Không thể loại trừ hoàn toàn (không có transaction chung giữa broker và APNs), nhưng có thể giảm về mức hiếm:

1. **Ở ingest**: dedup key do bên gọi cung cấp (`order-shipped:ord_123`). Cùng sự kiện tới hai lần, lần thứ hai bị bỏ. Đây là [idempotency](system-design-idempotency) ở cửa vào.
2. **Ở worker**: trước khi gọi nhà cung cấp, "giành" delivery bằng một thao tác nguyên tử, ví dụ Redis `SET delivery:{id} sending NX EX 600`. Worker thứ hai nhận cùng delivery sẽ thấy khoá đã có và bỏ qua.
3. **Ở nội dung**: với push, APNs hỗ trợ header `apns-collapse-id` và FCM có `collapse_key` để thiết bị chỉ giữ tin mới nhất trong cùng nhóm, giảm hậu quả khi trùng.

Bước 2 có một khoảng hở cố hữu: worker giành khoá, gửi thành công, rồi chết trước khi ghi `SENT`. Khi khoá hết hạn, delivery được gửi lại. Chọn TTL khoá đủ dài so với thời gian xử lý và chấp nhận rằng trùng **hiếm** chứ không phải **không bao giờ**.

### 5.3 Tuỳ chọn, quiet hours và giới hạn tần suất

Ba lớp lọc này chạy ở Planner, trước khi tốn tiền gửi:

- **Preference**: bảng `(customer_id, type_category, channel) → enabled`. Đọc rất nhiều, ghi ít: cache trong Redis hoặc bộ nhớ, làm mất hiệu lực khi khách đổi. Thông báo bắt buộc (OTP, bảo mật tài khoản) không cho tắt; điều này phải nằm trong định nghĩa loại thông báo, không để service gọi tự quyết.
- **Quiet hours**: tin marketing rơi vào khung giờ yên tĩnh của khách được **hoãn** tới cuối khung giờ (đưa vào bộ hẹn giờ), không bị huỷ. Cần múi giờ của khách; mặc định theo quốc gia nếu chưa có.
- **Giới hạn tần suất** (*frequency cap*): tối đa 3 push marketing mỗi ngày mỗi khách. Đếm bằng bộ đếm có TTL theo ngày trong Redis; vượt thì bỏ hoặc gộp. Xem thêm bài [Distributed rate limiter](distributed-rate-limiter) cho các thuật toán đếm.

Một kỹ thuật hữu ích cho thông báo nhiều và nhỏ là **gộp** (*digest*): 15 lượt "có người thích đánh giá của bạn" trong một giờ trở thành một tin "15 người đã thích đánh giá của bạn".

### 5.4 Nhà cung cấp lỗi: thử lại và chuyển hướng

Mỗi lỗi từ nhà cung cấp cần được **phân loại**, vì cách xử lý khác hẳn nhau:

| Loại lỗi | Ví dụ | Xử lý |
|---|---|---|
| Tạm thời | Timeout, HTTP 5xx, 429 | Thử lại với backoff và jitter, tôn trọng `Retry-After` |
| Vĩnh viễn với người nhận | Token không còn hiệu lực, email không tồn tại (hard bounce) | **Không** thử lại; vô hiệu hoá token/địa chỉ |
| Lỗi nội dung | Payload quá lớn, template thiếu biến | Không thử lại; chuyển dead letter, báo động đội sở hữu template |
| Nhà cung cấp sập | Tỉ lệ lỗi cao kéo dài | Circuit breaker mở; chuyển sang nhà cung cấp dự phòng |

Token push chết là chuyện thường ngày: khách gỡ app, đổi máy. APNs trả HTTP **410** với lý do `Unregistered`; FCM HTTP v1 trả mã lỗi `UNREGISTERED`. Worker phải xoá hoặc đánh dấu token đó, nếu không mỗi đợt marketing lại tốn hàng triệu lượt gọi vô ích và hạn mức bị lãng phí.

Với SMS OTP, giữ **hai nhà cung cấp** và chuyển hướng khi một bên lỗi hoặc chậm. Điều kiện để chuyển hướng an toàn: tin đã gửi qua bên A mà bên A trả timeout có thể **vẫn tới**; gửi lại qua bên B nghĩa là khách có thể nhận hai mã. Với OTP, đó là chấp nhận được nếu cả hai mã đều hợp lệ trong thời gian sống của chúng (hoặc mã thứ hai giống mã thứ nhất).

## 6. Code: worker push có chống trùng và phân loại lỗi

Phần này cho đoạn code trung tâm của worker push, gom các quyết định ở mục 5.2 và 5.4. Để ý thứ tự: giành delivery trước khi gọi nhà cung cấp, và mỗi loại lỗi dẫn tới một nhánh khác nhau.

```java
@Component
class PushDeliveryWorker {
    private final StringRedisTemplate redis;
    private final PushGateway gateway;              // bọc APNs/FCM
    private final DeliveryStore store;
    private final DeviceTokenRepository tokens;

    // ... constructor

    @KafkaListener(topics = {"push.critical", "push.transactional"}, concurrency = "8")
    void handle(PushDelivery d) {
        Boolean claimed = redis.opsForValue()
                .setIfAbsent("delivery:" + d.id(), "sending", Duration.ofMinutes(10));
        if (!Boolean.TRUE.equals(claimed) || store.isFinal(d.id())) return;   // đã/đang được gửi

        PushResult r = gateway.send(d.token(), d.title(), d.body(), d.collapseKey());
        switch (r.outcome()) {
            case SENT -> store.markSent(d.id(), r.providerMessageId());
            case TOKEN_INVALID -> {                                  // 410 Unregistered / UNREGISTERED
                tokens.deactivate(d.token());
                store.markFailed(d.id(), "TOKEN_INVALID");
            }
            case TRANSIENT -> {                                      // timeout, 5xx, 429
                redis.delete("delivery:" + d.id());                  // nhả khoá để lần thử sau giành được
                throw new RetryableDeliveryException(r.retryAfter()); // error handler lo backoff, DLT
            }
            case PERMANENT -> store.markFailed(d.id(), r.errorCode()); // payload sai: không thử lại
        }
    }
}
```

Lỗi tạm thời được ném ra để bộ xử lý lỗi của Spring Kafka thử lại có backoff rồi đưa vào dead letter topic khi hết lượt (xem bài [Xử lý lỗi consumer với Spring Kafka](kafka-error-handling)). Lỗi vĩnh viễn được "nuốt" có chủ đích: thử lại một token đã chết chỉ tốn hạn mức.

Worker bulk dùng cùng code nhưng nghe topic `push.bulk` với một bộ giới hạn tốc độ phía trước lời gọi `gateway.send`, để không vượt phần hạn mức được chia ở mục 5.1.

## 7. Bẫy thường gặp

### 7.1 Chiến dịch marketing chặn OTP

- **Triệu chứng:** đúng giờ chạy khuyến mãi, tỉ lệ đăng nhập thất bại tăng vọt; khách phàn nàn không nhận được mã.
- **Nguyên nhân:** chung hàng đợi, chung worker hoặc chung hạn mức nhà cung cấp giữa marketing và OTP.
- **Cách phát hiện:** metric độ trễ từ lúc nhận tới lúc gửi (*time-to-send*) tách theo mức ưu tiên; cảnh báo khi p99 của critical vượt vài giây.
- **Cách sửa:** tách hàng đợi và worker theo ưu tiên, giới hạn tốc độ bulk dưới hạn mức nhà cung cấp.

### 7.2 Bão gửi trùng sau sự cố

- **Triệu chứng:** sau khi broker hoặc worker phục hồi, khách nhận cùng thông báo 3–5 lần.
- **Nguyên nhân:** consumer rebalance hoặc khởi động lại làm hàng loạt message chưa ack được giao lại, không có lớp chống trùng ở worker.
- **Cách sửa:** dedup key ở ingest, giành delivery nguyên tử ở worker, collapse key cho push.

### 7.3 Gửi SMS cho số không ai dùng, tốn tiền

- **Triệu chứng:** hoá đơn SMS tăng gấp mười trong một đêm, phần lớn tới các đầu số quốc tế lạ.
- **Nguyên nhân:** kẻ gian lạm dụng form "gửi OTP" để kích hoạt SMS tới các số do chúng hưởng lợi (*SMS pumping*).
- **Cách sửa:** giới hạn tốc độ gửi OTP theo số điện thoại, IP, thiết bị; chặn hoặc hạn chế quốc gia không phục vụ; CAPTCHA khi bất thường; cảnh báo theo chi phí SMS mỗi giờ.

### 7.4 Gửi lúc 3 giờ sáng

- **Triệu chứng:** khách ở múi giờ khác nhận khuyến mãi lúc nửa đêm, tỉ lệ gỡ app tăng.
- **Nguyên nhân:** tính quiet hours theo giờ của server.
- **Cách sửa:** lưu múi giờ khách, hoãn tin bulk qua bộ hẹn giờ thay vì huỷ.

## 8. Vận hành

Những chỉ số nên có trên dashboard của dịch vụ thông báo:

| Chỉ số | Vì sao |
|---|---|
| Time-to-send p50/p99 theo mức ưu tiên và kênh | Phát hiện kẹt hàng đợi trước khi khách phàn nàn |
| Độ dài hàng đợi và consumer lag theo topic | Biết worker có theo kịp không |
| Tỉ lệ lỗi theo nhà cung cấp và loại lỗi | Quyết định chuyển hướng, mở circuit breaker |
| Tỉ lệ token không hợp lệ, tỉ lệ email bounce | Dữ liệu thiết bị và địa chỉ có đang "mục" không |
| Chi phí SMS theo giờ và theo quốc gia | Phát hiện SMS pumping |
| Tỉ lệ tới máy và tỉ lệ mở theo loại thông báo | Đo hiệu quả, phát hiện bị đánh dấu spam |

Email còn một khía cạnh vận hành riêng: **uy tín người gửi**. Cấu hình SPF, DKIM, DMARC cho tên miền gửi, tách tên miền hoặc IP gửi email giao dịch khỏi email marketing, để một chiến dịch bị đánh dấu spam không kéo email xác nhận đơn vào thư rác.

## 9. Góc phỏng vấn

:::interview "Thiết kế hệ thống gửi thông báo cho một ứng dụng thương mại điện tử 20 triệu người dùng"
**Trả lời tốt:** Làm rõ kênh, loại (giao dịch và marketing), yêu cầu ưu tiên và mức chấp nhận trùng. Ước lượng để chỉ ra chênh lệch lớn giữa đỉnh marketing và tải giao dịch. Vẽ luồng ingest → planner (template, preference, quiet hours, frequency cap) → hàng đợi theo kênh và ưu tiên → worker → nhà cung cấp → webhook trạng thái. Đi sâu: tách hàng đợi và hạn mức để OTP không bị chặn; chống trùng ở ingest và worker, thừa nhận at-least-once nên chỉ giảm trùng về mức hiếm; phân loại lỗi nhà cung cấp, xoá token chết, dự phòng nhà cung cấp SMS. Nhắc vận hành: time-to-send theo ưu tiên, chi phí SMS.

**Bị trừ điểm:** một hàng đợi chung với trường priority; hứa "exactly-once" khi gửi qua APNs hay SMS; thử lại mọi lỗi giống nhau; quên tuỳ chọn người dùng và quiet hours.
:::

Câu hỏi nối tiếp hay gặp: "Gửi 50 triệu tin trong một giờ thì Planner có thành điểm nghẽn không?" Trả lời tốt: chia phân khúc thành các lô (ví dụ 10.000 khách một lô) đưa vào hàng đợi, nhiều instance Planner xử lý song song; đọc tuỳ chọn theo lô thay vì từng người; theo dõi tiến độ chiến dịch bằng số lô đã xong.

## Key takeaways

- Tập trung thông báo vào một dịch vụ để tuỳ chọn, template, hạn mức và nhà cung cấp chỉ được quản lý ở một nơi.
- Tách hàng đợi, worker và hạn mức nhà cung cấp theo ưu tiên: OTP không bao giờ được xếp sau một chiến dịch marketing.
- Giao nhận là at-least-once: chống trùng bằng dedup key ở ingest, giành delivery nguyên tử ở worker, collapse key cho push.
- Phân loại lỗi nhà cung cấp: tạm thời thì thử lại có backoff, token chết thì vô hiệu hoá, nhà cung cấp sập thì chuyển dự phòng.
- Lọc trước khi gửi: preference, quiet hours theo múi giờ khách, frequency cap và digest để không làm phiền.
