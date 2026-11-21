---
id: art-system-design-webhooks
slug: system-design-webhooks
title: "Webhook: báo sự kiện cho hệ thống bên ngoài, gửi đáng tin và nhận an toàn"
summary: "Webhook là gì và khi nào dùng thay cho polling: thiết kế sự kiện, gửi qua outbox, thử lại có backoff, cô lập endpoint chậm, ký và chống phát lại, chặn SSRF; phía nhận xác thực, trả lời nhanh và chống trùng."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 18
tags: [webhook, event-notification, retry, hmac-signature, idempotency, ssrf, at-least-once]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-36]
relatedArticles: [system-design-api-design, system-design-idempotency, system-design-notification-system, system-design-payment-ledger]
---

Đối tác tích hợp với hệ thống của bạn sớm muộn sẽ hỏi: "Làm sao tôi biết ngay khi có đơn hàng mới?". Nếu câu trả lời là "cứ gọi API mỗi phút", bạn nhận về hàng triệu request vô ích và đối tác vẫn trễ tới một phút. Webhook đảo chiều: khi sự kiện xảy ra, **server của bạn gọi tới server của họ**. Ý tưởng đơn giản tới mức dễ làm sai: gửi trong transaction, không thử lại, một đối tác chậm làm tắc tất cả, hay để kẻ gian dùng tính năng "nhập URL" để dò mạng nội bộ. Bài này đi qua cả hai phía, gửi và nhận, ở mức đủ để thiết kế đúng ngay từ đầu.

## 1. Bài toán: báo cho hệ thống bên ngoài

Phần này đặt tình huống xuyên suốt và định nghĩa webhook bằng ngôn ngữ thường.

### 1.1 Tình huống

ShopNow mở cho **cửa hàng** và **đơn vị vận chuyển** kết nối phần mềm riêng của họ. Một cửa hàng lớn dùng phần mềm quản lý kho riêng và cần biết ngay khi có đơn mới để in phiếu soạn hàng; một đơn vị vận chuyển cần biết khi đơn chuyển sang "sẵn sàng giao".

Cách đầu tiên đội ShopNow làm là cho đối tác **polling**: gọi `GET /orders?updatedAfter=...` định kỳ. Sau ba tháng có 2.000 đối tác, mỗi đối tác gọi mỗi 30 giây: khoảng 67 request/giây, gần như cả ngày đều trả về "không có gì mới". Đối tác muốn nhanh hơn thì giảm chu kỳ xuống 5 giây, và lưu lượng tăng gấp 6 lần. Trong khi đó, số đơn thực sự thay đổi chỉ vài lần mỗi giây.

### 1.2 Webhook là gì

**Webhook** là một lời gọi HTTP (thường là `POST` với body JSON) mà hệ thống của bạn gửi tới một **URL do bên ngoài đăng ký trước**, mỗi khi một sự kiện họ quan tâm xảy ra. Đối tác không hỏi; bạn báo.

Hình dung bạn đặt hàng ở một cửa hàng. Polling là cứ mỗi ngày gọi điện hỏi "hàng về chưa?". Webhook là để lại số điện thoại và dặn "hàng về thì gọi tôi". Phép so sánh còn đúng ở hai chỗ quan trọng: nếu bạn không nghe máy, cửa hàng phải **gọi lại** sau; và cửa hàng nên xưng danh rõ ràng để bạn biết đúng là họ gọi, không phải kẻ mạo danh.

```text
 Polling:  Đối tác --GET /orders?updatedAfter=t--> ShopNow   (mỗi 30 s, phần lớn rỗng)

 Webhook:  ShopNow --POST https://wms.cuahang.vn/hooks/shopnow--> Đối tác
           {"type":"order.created","data":{"orderId":"ord_123"}}   (chỉ khi có sự kiện)
```

### 1.3 Dùng ở đâu

- **Cổng thanh toán báo kết quả**: thanh toán thành công, hoàn tiền, tranh chấp.
- **Nền tảng báo cho đối tác tích hợp**: đơn mới, đổi trạng thái giao hàng, sản phẩm hết hàng.
- **Công cụ phát triển**: kho mã nguồn báo có commit mới để CI chạy build.
- **Việc chạy lâu hoàn thành**: báo cáo xuất xong, video xử lý xong (thay cho việc đối tác hỏi trạng thái liên tục, xem bài [Thiết kế API](system-design-api-design)).

Webhook dành cho giao tiếp **server với server**. Để cập nhật giao diện cho người dùng cuối trong trình duyệt hay app, cần các kỹ thuật khác (polling, SSE, WebSocket, push notification).

## 2. Thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Endpoint / subscription** | URL đối tác đăng ký, kèm danh sách loại sự kiện muốn nhận | `https://wms.cuahang.vn/hooks`, nhận `order.*` |
| **Event** | Một sự việc đã xảy ra, có id duy nhất và loại | `evt_7Kq2`, `order.created` |
| **Delivery** | Một lần cần gửi một event tới một endpoint | Event `evt_7Kq2` tới endpoint của cửa hàng 7 |
| **Attempt** | Một lần thử gửi một delivery | Lần thử thứ 3, nhận HTTP 503 |
| **Signing secret** | Khoá bí mật chung giữa bạn và đối tác, dùng để ký | `whsec_...` |
| **Signature** | Mã HMAC tính trên nội dung gửi, để bên nhận kiểm tra nguồn gốc và toàn vẹn | Header `ShopNow-Signature` |
| **At-least-once** | Mỗi event được giao **ít nhất** một lần, có thể nhiều hơn | Bên nhận phải chịu được trùng |
| **Replay** | Gửi lại event cũ theo yêu cầu, hoặc kẻ gian gửi lại một request cũ đã bắt được | Đối tác bấm "Gửi lại" trên trang quản trị |

## 3. Webhook chạy thế nào

Phần này mô tả vòng đời của một webhook từ lúc đăng ký tới lúc được xác nhận, và những quyết định thiết kế ở mỗi bước.

### 3.1 Vòng đời

1. **Đăng ký**: đối tác tạo endpoint (URL HTTPS, loại sự kiện). ShopNow sinh **signing secret** riêng cho endpoint đó và hiển thị một lần.
2. **Sự kiện xảy ra**: order service tạo đơn, ghi đơn và một bản ghi event vào database **trong cùng transaction** (outbox).
3. **Lập delivery**: một tiến trình đọc event, tìm các endpoint đăng ký loại sự kiện này, tạo delivery cho từng endpoint.
4. **Gửi**: worker gửi `POST` có chữ ký, timeout ngắn.
5. **Kết quả**: bên nhận trả **2xx** trong thời hạn là thành công. Mọi thứ khác (timeout, 4xx, 5xx, lỗi kết nối) là thất bại, delivery được hẹn thử lại.

```flow
title: Gửi webhook order.created qua outbox, lần đầu thất bại
actors: OrderService, Database, WebhookWorker, PartnerWMS
OrderService -> Database: INSERT order + INSERT outbox_event(order.created) | Một transaction: không có đơn mà thiếu sự kiện, hay ngược lại.
WebhookWorker -> Database: lấy event mới, tạo delivery cho endpoint của cửa hàng 7
WebhookWorker -> PartnerWMS: POST /hooks/shopnow (ký HMAC, timeout 10 s)
PartnerWMS -x WebhookWorker: 503 Service Unavailable | Phần mềm kho của đối tác đang deploy.
WebhookWorker -> Database: attempt 1 thất bại, hẹn lần thử sau 1 phút
WebhookWorker -> PartnerWMS: POST /hooks/shopnow (cùng event id, chữ ký mới theo thời điểm mới) | Lần thử 2.
PartnerWMS --> WebhookWorker: 200 OK
WebhookWorker -> Database: delivery thành công
```

Vì sao không gọi webhook ngay trong code tạo đơn? Vì đối tác chậm 10 giây thì khách đặt hàng phải chờ 10 giây, đối tác lỗi thì đơn hàng lỗi theo, và nếu transaction tạo đơn rollback sau khi đã gửi webhook thì đối tác nhận một đơn không tồn tại. Outbox tách hai việc ra: đơn hàng chỉ phụ thuộc database của chính mình (xem bài [Saga và transactional outbox](system-design-saga-outbox)).

### 3.2 Nội dung event: đầy đủ hay tối giản

Body của webhook có hai phong cách:

```json
{
  "id": "evt_7Kq2",
  "type": "order.status_changed",
  "createdAt": "2026-11-22T03:15:00Z",
  "data": { "orderId": "ord_123", "status": "READY_TO_SHIP" }
}
```

- **Event đầy đủ** (*fat event*): `data` chứa toàn bộ đơn hàng. Đối tác không cần gọi lại API. Nhưng dữ liệu có thể **đã cũ** khi tới nơi (event được gửi lại sau 2 giờ), và các event tới **sai thứ tự** sẽ ghi đè trạng thái mới bằng trạng thái cũ.
- **Event tối giản** (*thin event*): chỉ có id và loại thay đổi, như ví dụ trên. Đối tác gọi `GET /orders/ord_123` để lấy trạng thái **hiện tại**. Tốn thêm một request, đổi lại không bao giờ dùng dữ liệu cũ và thứ tự event không còn quan trọng.

Với dữ liệu thay đổi nhiều lần và có thứ tự quan trọng (trạng thái đơn), event tối giản an toàn hơn. Với sự kiện không đổi sau khi xảy ra (một giao dịch thanh toán đã hoàn tất), event đầy đủ tiện hơn. Dù chọn cách nào, luôn có **`id` duy nhất** (để chống trùng) và **`createdAt`** (để bên nhận bỏ qua event cũ hơn dữ liệu họ đang có).

## 4. Gửi đi đáng tin cậy

Phần này là trách nhiệm của bên gửi: đảm bảo event tới nơi dù bên nhận chập chờn, mà một đối tác tồi không kéo cả hệ thống xuống.

### 4.1 Thử lại có lịch

Endpoint của đối tác sẽ lỗi: deploy, quá tải, hết hạn chứng chỉ TLS, mất mạng vài giờ. Webhook cần thử lại với **khoảng cách tăng dần** và **ngẫu nhiên** (*exponential backoff with jitter*, xem bài [Resilience](system-design-resilience)), kéo dài đủ lâu để đối tác kịp sửa:

```text
 Lần thử:   1     2      3      4       5      6     7 ... 
 Sau:       0    1 ph   5 ph   30 ph   2 giờ  6 giờ  12 giờ ... tới 3 ngày
            (mỗi mốc cộng thêm ngẫu nhiên ±20% để các delivery không dồn cùng lúc)
```

Không thử lại ngay lập tức nhiều lần liên tiếp: endpoint đang quá tải sẽ càng quá tải. Hết lịch mà vẫn thất bại thì delivery chuyển sang trạng thái `FAILED`, hiển thị trên trang quản trị của đối tác với nút **gửi lại**.

Hệ quả bắt buộc của việc thử lại: webhook là **at-least-once**. Bên nhận có thể đã xử lý xong nhưng câu trả lời 200 bị mất trên đường về; bạn thử lại, họ nhận lần hai. Đây không phải lỗi cần sửa mà là hợp đồng cần ghi rõ trong tài liệu: "Event có thể tới nhiều lần; dùng trường `id` để chống trùng."

### 4.2 Timeout ngắn và cô lập từng endpoint

Mỗi lần gửi có **timeout ngắn** (5–10 giây). Đối tác cần xử lý lâu hơn thì phải tự đưa vào hàng đợi của họ và trả lời ngay.

Vấn đề lớn hơn là **một endpoint chậm làm tắc tất cả**. Nếu 50 worker dùng chung một hàng đợi, và một đối tác lớn có endpoint treo 10 giây mỗi lần, chỉ cần vài nghìn delivery tới đối tác đó là mọi worker đều đang chờ họ, webhook của 1.999 đối tác còn lại trễ theo. Các cách cô lập:

- **Giới hạn đồng thời theo endpoint**: mỗi endpoint tối đa N request đang gửi cùng lúc.
- **Hàng đợi hoặc phân vùng theo endpoint**: delivery của mỗi endpoint xếp riêng, worker lấy luân phiên.
- **Hạ ưu tiên endpoint đang lỗi**: endpoint thất bại liên tục được đưa sang nhóm worker riêng, ít tài nguyên hơn.

### 4.3 Tự tắt endpoint chết

Một endpoint lỗi liên tục nhiều ngày (đối tác đã ngừng dùng, tên miền hết hạn) chỉ tốn tài nguyên. Sau một ngưỡng (ví dụ 3 ngày toàn thất bại), **tự tắt** endpoint, gửi email cho đối tác, và cho họ bật lại kèm khả năng gửi lại các event đã lỡ.

### 4.4 Lưới an toàn: API để lấy lại event

Dù thử lại tốt tới đâu, đối tác vẫn có thể lỡ event (họ tắt endpoint một tuần, lỗi lưu trữ bên họ). Cung cấp thêm một API **liệt kê event** theo cursor (`GET /events?after=evt_7Kq2`) để đối tác tự đồng bộ lại. Webhook để **nhanh**, API liệt kê để **đầy đủ**: kết hợp hai cách là mẫu mà nhiều nền tảng thanh toán và thương mại điện tử dùng.

## 5. Bảo mật

Phần này xử lý hai hướng tấn công: kẻ gian giả mạo webhook gửi tới đối tác, và kẻ gian dùng tính năng webhook của bạn để tấn công mạng nội bộ của chính bạn.

### 5.1 Ký và chống phát lại

URL webhook không phải bí mật: nó nằm trong log, cấu hình, có thể bị đoán. Nếu đối tác chấp nhận mọi request đúng định dạng, ai cũng giả được "đơn hàng đã thanh toán". Bên gửi **ký** mỗi request bằng HMAC-SHA256 với signing secret của endpoint:

```text
 signedPayload = timestamp + "." + rawBody
 signature     = HMAC_SHA256(secret, signedPayload)   (hex hoặc base64)
 Header:  ShopNow-Signature: t=1795403700,v1=5257a869e7ec...
```

Đưa **timestamp** vào phần được ký cho phép bên nhận từ chối request quá cũ (ví dụ lệch quá 5 phút), chặn kẻ gian bắt được một request hợp lệ rồi **phát lại** nó sau này. Bài [Mật mã cho lập trình viên ứng dụng](cryptography-secrets) giải thích vì sao phải dùng HMAC chứ không phải hash thường.

**Xoay vòng secret** phải không làm gián đoạn: cho phép một endpoint có hai secret cùng hiệu lực trong một khoảng thời gian; bên gửi ký bằng cả hai (`v1=...,v1=...`), bên nhận chấp nhận nếu khớp một trong hai.

### 5.2 Chặn SSRF

Tính năng "nhập URL webhook" nghĩa là **server của bạn gửi request tới một địa chỉ do người ngoài chọn**. Kẻ gian đăng ký URL `http://169.254.169.254/latest/meta-data/` (dịch vụ metadata của máy ảo trên cloud, có thể chứa credential) hoặc `http://10.0.3.17:8080/admin`; trang quản trị hiển thị nội dung response "để hỗ trợ debug", và họ đọc được dữ liệu nội bộ. Đây là **SSRF** (*Server-Side Request Forgery*, xem bài [Injection và SSRF](owasp-injection-ssrf)).

Phòng chống:

- Chỉ chấp nhận `https`, cổng tiêu chuẩn.
- **Phân giải tên miền rồi kiểm tra IP** trước mỗi lần gửi: chặn dải nội bộ (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`), loopback, link-local (`169.254.0.0/16`), và tương đương IPv6. Kiểm tra lúc gửi chứ không chỉ lúc đăng ký, vì DNS có thể đổi sau đó.
- Không đi theo redirect, hoặc kiểm tra lại đích sau mỗi redirect.
- Gửi webhook từ một mạng tách biệt hoặc qua **egress proxy** không có quyền vào mạng nội bộ.
- Không trả nội dung response của đối tác về cho người dùng, chỉ trả mã trạng thái và thời gian.

## 6. Phía nhận

Phần này đổi vai: ShopNow nhận webhook từ cổng thanh toán. Những quy tắc ở đây cũng chính là những gì bạn nên viết trong tài liệu cho đối tác của mình.

Bốn quy tắc:

1. **Xác thực chữ ký trên body thô**, trước khi làm bất cứ điều gì. Parse JSON rồi serialize lại để kiểm tra sẽ làm khác thứ tự trường hoặc khoảng trắng, và chữ ký không bao giờ khớp.
2. **Trả lời 2xx nhanh**, xử lý sau: lưu event rồi trả 200; việc nặng (cập nhật đơn, gửi email) chạy bất đồng bộ. Xử lý lâu quá timeout của bên gửi sẽ khiến họ thử lại, sinh trùng.
3. **Chống trùng theo event id**: ràng buộc unique trên `event_id`; event đã có thì trả 200 và không xử lý lại (xem bài [Idempotency](system-design-idempotency)).
4. **Không tin mù quáng nội dung**: với thông tin quan trọng như "đã thanh toán", có thể gọi lại API của bên gửi để xác nhận trạng thái hiện tại; và chỉ áp dụng chuyển trạng thái hợp lệ, bỏ qua event cũ tới muộn.

Controller dưới đây áp dụng quy tắc 1–3. Để ý nó nhận body dạng `byte[]` (không để Spring parse trước), so sánh chữ ký bằng `MessageDigest.isEqual` (thời gian so sánh không phụ thuộc vị trí khác nhau, tránh lộ thông tin qua thời gian), và chỉ lưu event rồi trả lời.

```java
@RestController
class PaymentWebhookController {
    private static final long TOLERANCE_SECONDS = 300;
    private final byte[] secret;                       // nạp từ secret manager
    private final WebhookInbox inbox;                  // bảng webhook_inbox, unique(event_id)

    // ... constructor

    @PostMapping("/webhooks/payment")
    ResponseEntity<Void> receive(@RequestBody byte[] rawBody,
                                 @RequestHeader("PSP-Signature") String header) throws Exception {
        SignatureHeader sig = SignatureHeader.parse(header);           // t=..., v1=...
        long age = Math.abs(Instant.now().getEpochSecond() - sig.timestamp());
        if (age > TOLERANCE_SECONDS) return ResponseEntity.status(400).build();   // chống phát lại

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret, "HmacSHA256"));
        mac.update((sig.timestamp() + ".").getBytes(StandardCharsets.UTF_8));
        byte[] expected = mac.doFinal(rawBody);                        // ký trên body thô
        if (!MessageDigest.isEqual(expected, HexFormat.of().parseHex(sig.v1())))
            return ResponseEntity.status(401).build();

        inbox.saveIfAbsent(rawBody);           // INSERT ... ON CONFLICT (event_id) DO NOTHING
        return ResponseEntity.ok().build();    // xử lý thật do worker đọc webhook_inbox
    }
}
```

Một worker riêng đọc bảng `webhook_inbox`, xử lý từng event, đánh dấu đã xong. Nếu xử lý lỗi, event vẫn nằm trong inbox để thử lại, không phụ thuộc vào việc bên gửi có gửi lại hay không.

Phía gửi của ShopNow tính chữ ký theo đúng công thức ngược lại. Đoạn dưới cho thấy phần cốt lõi của một lần thử: dựng header ký, gửi với timeout, và phân loại kết quả.

```java
AttemptResult send(Delivery d, Endpoint ep) {
    long ts = Instant.now().getEpochSecond();
    String body = d.payloadJson();
    String sig = hmacHex(ep.secret(), ts + "." + body);               // ký lại ở mỗi lần thử
    HttpRequest req = HttpRequest.newBuilder(URI.create(ep.url()))
            .timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json")
            .header("ShopNow-Signature", "t=" + ts + ",v1=" + sig)
            .header("ShopNow-Event-Id", d.eventId())
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    try {
        guard.assertPublicAddress(ep.url());                           // chặn SSRF ngay trước khi gửi
        int status = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        return status / 100 == 2 ? AttemptResult.success() : AttemptResult.retryLater(status);
    } catch (HttpTimeoutException | ConnectException e) {
        return AttemptResult.retryLater(-1);
    }
}
```

`http` là một `HttpClient` được cấu hình **không tự đi theo redirect** (`HttpClient.Redirect.NEVER`). Response body bị bỏ qua (`discarding()`): bên gửi chỉ cần mã trạng thái, và không lưu nội dung của đối tác giúp tránh lộ dữ liệu qua SSRF.

## 7. Bẫy thường gặp

- **Xử lý nặng trong handler nhận.** Handler gọi ba service rồi mới trả 200, mất 15 giây; bên gửi timeout ở 10 giây và thử lại; event được xử lý hai, ba lần. Lưu trước, xử lý sau.
- **Kiểm tra chữ ký trên JSON đã parse.** Chữ ký không bao giờ khớp, đội tạm tắt kiểm tra "cho chạy được", và quên bật lại. Luôn ký và kiểm tra trên byte thô.
- **Một hàng đợi chung cho mọi endpoint.** Một đối tác lớn treo làm webhook của mọi đối tác trễ hàng giờ. Giới hạn đồng thời và cô lập theo endpoint.
- **Bão webhook sau sự cố.** Hệ thống gửi ngừng 2 giờ rồi khởi động lại và xả toàn bộ tồn đọng cùng lúc, đối tác nhỏ sập vì nhận 20.000 request trong một phút. Giới hạn tốc độ gửi theo endpoint, kể cả khi xả tồn đọng.
- **Dựa vào thứ tự tới.** Bên nhận ghi trạng thái theo thứ tự webhook tới; `order.delivered` thử lại thành công trước `order.shipped`, đơn quay về "đang giao". Dùng event tối giản, hoặc so `createdAt` với dữ liệu đang có.
- **Không có cách gửi lại.** Đối tác lỡ event vì lỗi bên họ và không có cách nào lấy lại ngoài việc gọi hỗ trợ. Cung cấp nút gửi lại và API liệt kê event.

## 8. Webhook, polling hay luồng sự kiện

| | Polling | Webhook | Luồng sự kiện (Kafka, EventBridge) |
|---|---|---|---|
| Ai chủ động | Bên nhận | Bên gửi | Bên nhận đọc từ luồng |
| Độ trễ | Theo chu kỳ hỏi | Gần tức thì | Gần tức thì |
| Bên nhận cần gì | Gọi được API | Một URL công khai nhận HTTPS | Kết nối tới broker, quyền truy cập |
| Không lỡ dữ liệu | Có (tự đọc lại) | Cần thử lại + API liệt kê | Có (đọc lại từ offset) |
| Hợp với | Đối tác nhỏ, không có server công khai | Đa số tích hợp đối tác | Đối tác lớn, khối lượng rất cao, cùng nền tảng cloud |

Với ShopNow: webhook là mặc định cho đối tác; API liệt kê event cho đồng bộ lại; polling vẫn được hỗ trợ cho đối tác không thể mở endpoint công khai.

## 9. Góc phỏng vấn

:::interview "Thiết kế tính năng webhook để đối tác nhận thông báo khi đơn hàng thay đổi"
**Trả lời tốt:** Đăng ký endpoint kèm loại sự kiện và signing secret riêng. Event được ghi qua outbox cùng transaction nghiệp vụ, worker tạo delivery cho từng endpoint và gửi với timeout ngắn. Thử lại theo backoff có jitter kéo dài vài ngày; vì thế giao nhận là at-least-once, mỗi event có id để bên nhận chống trùng. Cô lập từng endpoint (giới hạn đồng thời) để một đối tác chậm không làm tắc tất cả; tự tắt endpoint chết. Ký HMAC trên timestamp và body, bên nhận từ chối request quá cũ. Chặn SSRF bằng kiểm tra IP đích lúc gửi. Bổ sung API liệt kê event làm lưới an toàn.

**Bị trừ điểm:** gọi webhook đồng bộ trong request tạo đơn; không thử lại hoặc thử lại liên tục không backoff; hứa "exactly-once"; không ký request; không nghĩ tới URL trỏ vào mạng nội bộ.
:::

## Key takeaways

- Webhook đảo chiều polling: bên gửi gọi URL đối tác đăng ký khi có sự kiện, nhanh hơn và ít lãng phí hơn hỏi định kỳ.
- Gửi qua outbox, timeout ngắn, thử lại theo backoff có jitter trong vài ngày; vì thế webhook là at-least-once, event phải có id.
- Cô lập từng endpoint bằng giới hạn đồng thời, tự tắt endpoint chết, và có API liệt kê event để đối tác đồng bộ lại.
- Ký HMAC trên timestamp và body thô để chống giả mạo và phát lại; kiểm tra IP đích lúc gửi để chặn SSRF.
- Bên nhận: kiểm tra chữ ký trên byte thô, lưu rồi trả 2xx ngay, chống trùng theo event id, không phụ thuộc thứ tự tới.
