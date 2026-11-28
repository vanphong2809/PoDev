---
id: art-system-design-communication
slug: system-design-communication
title: "Giao tiếp giữa các service: gọi đồng bộ, hàng đợi bất đồng bộ và timeout"
summary: "Service nói chuyện với nhau thế nào: REST, gRPC và hàng đợi tin nhắn; chuỗi gọi đồng bộ cộng dồn độ trễ và lỗi ra sao; vì sao mọi lời gọi mạng cần timeout và chọn giá trị timeout thế nào."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [synchronous, asynchronous, rest, grpc, message-queue, timeout, deadline]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-13, q-system-design-14]
relatedArticles: [system-design-fundamentals, system-design-message-queues, system-design-resilience, system-design-idempotency, system-design-observability, system-design-api-design, system-design-monolith-microservices]
---

Khi hệ thống tách thành nhiều service, mỗi chức năng trở thành một chuỗi lời gọi qua mạng. Đặt hàng ở ShopNow gọi tồn kho, thanh toán, vận chuyển, khuyến mãi; một service chậm ba giây là cả trang đặt hàng chậm ba giây, và một lời gọi không có timeout có thể giữ một thread mãi mãi. Bài này giải thích hai cách service giao tiếp, cái giá của mỗi cách, và quy tắc đơn giản nhất mà nhiều hệ thống vẫn quên: mọi lời gọi qua mạng phải có thời hạn.

## 1. Tổng quan: giao tiếp giữa service là gì và tại sao cần chọn đúng

Mục này trả lời: service giao tiếp theo những cách nào, mỗi cách giải quyết vấn đề gì, và khi nào chọn cách nào.

### 1.1 Vấn đề cần giải quyết

API đặt hàng của **ShopNow** làm bốn việc **nối tiếp** bằng lời gọi HTTP: giữ chỗ tồn kho, thu tiền, đặt đơn vận chuyển, gửi email xác nhận. Ba sự cố trong một tháng:

- Dịch vụ email của nhà cung cấp chậm 20 giây; mọi lần đặt hàng chờ theo, khách bấm "Đặt hàng" lần nữa và bị trừ tiền hai lần.
- Dịch vụ vận chuyển treo hẳn (nhận kết nối nhưng không trả lời); sau vài phút, toàn bộ 200 thread của order service đều đang chờ nó, và order service không nhận được request nào khác, kể cả xem đơn hàng.
- Đợt 11/11, lượng đặt hàng gấp 15 lần; dịch vụ vận chuyển chỉ chịu được gấp 3, và từ chối, kéo theo đặt hàng thất bại.

Cả ba đều đến từ cùng một gốc: mọi việc đều chạy **đồng bộ** trên đường đi chính của request, và không lời gọi nào có **thời hạn**.

### 1.2 Hai cách giao tiếp

- **Đồng bộ** (*synchronous*): service A gửi request tới service B và **chờ** câu trả lời trước khi làm tiếp. HTTP/REST và gRPC là hai cách phổ biến.
- **Bất đồng bộ** (*asynchronous*): service A gửi một **thông điệp** (message) vào **hàng đợi** do một *message broker* (RabbitMQ, Kafka, SQS) giữ, rồi làm việc khác ngay; service B lấy thông điệp ra xử lý **khi nó sẵn sàng**.

Hình dung hai cách liên lạc trong văn phòng. Gọi điện là đồng bộ: bạn chờ người kia nhấc máy và trả lời, họ bận thì bạn đứng chờ, họ không nghe máy thì bạn không làm được gì khác cho tới khi quyết định gác máy. Gửi thư vào hộp thư là bất đồng bộ: bạn bỏ thư rồi đi làm việc khác, người nhận đọc khi rảnh; bạn không biết ngay họ đã xử lý chưa, nhưng họ bận cũng không làm bạn đứng chờ. Quy tắc "gác máy sau 10 giây nếu không ai nghe" chính là timeout.

```text
 Đồng bộ:      Order --request--> Payment --response--> Order   (Order chờ trong lúc Payment xử lý)

 Bất đồng bộ:  Order --message--> [ Hàng đợi ] --message--> Email
               (Order làm tiếp ngay)          (Email xử lý khi sẵn sàng)
```

### 1.3 Dùng để làm gì

- **Đồng bộ**: khi người gọi **cần kết quả ngay** để quyết định bước tiếp theo: kiểm tra còn hàng không, thanh toán có thành công không.
- **Bất đồng bộ**: khi việc **không cần xong ngay** hoặc không ảnh hưởng câu trả lời cho người dùng: gửi email, cập nhật điểm thưởng, đồng bộ sang kho dữ liệu phân tích.
- **Bất đồng bộ để hấp thụ đỉnh tải**: hàng đợi giữ việc lại khi bên xử lý chậm hơn bên gửi, bên xử lý làm dần theo tốc độ của nó.

### 1.4 Vì sao phải chọn (và khi nào không cần tách)

| Tiêu chí | Đồng bộ | Bất đồng bộ qua hàng đợi |
|---|---|---|
| Người gọi biết kết quả | Ngay | Sau, qua kênh khác (sự kiện, truy vấn trạng thái) |
| Bên nhận chậm hoặc chết | Người gọi chậm hoặc lỗi theo | Người gọi không bị ảnh hưởng; việc chờ trong hàng đợi |
| Đỉnh tải | Bên nhận phải chịu đúng đỉnh | Hàng đợi san đều theo thời gian |
| Độ phức tạp | Thấp, dễ đọc, dễ gỡ lỗi | Cao hơn: broker, thông điệp trùng, thứ tự, theo dõi |
| Nhất quán | Biết ngay thành công hay thất bại | Nhất quán sau (eventual) |

**Khi nào không cần tách việc ra bất đồng bộ:** việc nhanh, đáng tin, và kết quả cần cho câu trả lời (đọc thông tin sản phẩm từ database của chính service). Đưa mọi thứ qua hàng đợi làm hệ thống khó hiểu hơn mà không được gì.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [System design nhập môn](system-design-fundamentals) (độ trễ cộng dồn, availability nối tiếp).

- **Mục 2**: thuật ngữ (REST, gRPC, broker, connect timeout, read timeout, deadline...).
- **Mục 3**: chuỗi gọi đồng bộ cộng dồn độ trễ và lỗi thế nào; các loại timeout và cách chọn giá trị; luồng bất đồng bộ qua hàng đợi; cách chọn giữa hai kiểu.
- **Mục 4**: client HTTP có timeout trong Spring Boot, chia ngân sách thời gian, tách email ra hàng đợi, kiểm chứng timeout bằng server giả chậm.
- **Mục 5–6**: các bẫy; bảng chọn REST, gRPC, hàng đợi.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn quyết định được việc nào gọi đồng bộ và việc nào đưa ra hàng đợi, và cấu hình được timeout có lý do cho mọi lời gọi ra ngoài.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **REST** | Kiểu API dùng HTTP, tài nguyên theo URL, thường trao đổi JSON | `POST /api/payments` |
| **gRPC** | Khung gọi hàm từ xa trên HTTP/2, dữ liệu dạng Protocol Buffers nhị phân, có hợp đồng `.proto` | `PaymentService.Charge(...)` |
| **Message broker** | Hệ thống nhận, lưu và chuyển thông điệp giữa các service | RabbitMQ, Kafka, Amazon SQS |
| **Producer / consumer** | Bên gửi / bên nhận thông điệp | Order service gửi, Email service nhận |
| **Connect timeout** | Thời gian tối đa chờ thiết lập kết nối TCP | 1 giây |
| **Read timeout** (socket timeout) | Thời gian tối đa chờ giữa hai lần nhận dữ liệu | 3 giây |
| **Request timeout / deadline** | Thời gian tối đa cho cả lời gọi, hoặc mốc thời điểm phải xong | Phải xong trước 10:00:02,500 |
| **Fan-out** | Một request gọi nhiều service cùng lúc | Trang sản phẩm gọi giá, tồn kho, đánh giá |
| **Eventual consistency** | Dữ liệu ở các nơi sẽ khớp nhau **sau** một khoảng thời gian | Điểm thưởng cập nhật sau vài giây |
| **202 Accepted** | Mã HTTP báo "đã nhận, sẽ xử lý sau" | Xuất báo cáo lớn |

**Mô hình tư duy:** gọi đồng bộ là **mượn thời gian và độ sẵn sàng** của service khác: bạn chậm bằng tổng của họ và chỉ sống khi tất cả cùng sống. Hàng đợi **trả lại** thời gian đó, đổi bằng việc không biết kết quả ngay.

## 3. Cơ chế hoạt động

Mục này đi theo chuỗi gọi đồng bộ của API đặt hàng, giải thích các loại timeout, rồi xem cùng luồng khi chuyển một phần sang hàng đợi.

### 3.1 Chuỗi gọi đồng bộ cộng dồn mọi thứ

API đặt hàng ban đầu gọi lần lượt bốn service. Sơ đồ dưới đây chạy đúng tình huống email chậm ở mục 1.1:

```flow
title: Đặt hàng gọi đồng bộ nối tiếp: một service chậm làm cả request chậm
actors: OrderService, Inventory, Payment, Email
OrderService -> Inventory: POST /reservations | Giữ chỗ tồn kho, 40 ms.
Inventory --> OrderService: reservationId
OrderService -> Payment: POST /charges | Thu tiền, 300 ms (gọi cổng thanh toán bên ngoài).
Payment --> OrderService: SUCCESS
OrderService -> Email: POST /emails (xác nhận đơn) | Nhà cung cấp email đang chậm.
note Email: phản hồi sau 20 giây | Không có timeout nên OrderService cứ thế chờ.
Email --> OrderService: 202
OrderService -> OrderService: trả kết quả cho khách sau hơn 20 giây | Khách tưởng lỗi, bấm đặt lại: lần thu tiền thứ hai.
```

Những gì diễn ra bên trong order service trong 20 giây đó (với mô hình một thread mỗi request, bài [Mô hình đồng thời trong Spring](spring-concurrency-models)):

1. Thread xử lý request **bị chặn** trong lời gọi HTTP, không làm được gì khác.
2. Connection pool của client HTTP giữ một kết nối tới email service.
3. Nếu request đang ở trong transaction database, **connection database cũng bị giữ** suốt 20 giây.
4. Request mới tiếp tục tới; mỗi request chiếm thêm một thread. Với 200 thread và 10 request đặt hàng mỗi giây, sau 20 giây mọi thread đều đang chờ email service; order service ngừng trả lời **mọi** endpoint.

Ba quy tắc cộng dồn của chuỗi gọi đồng bộ nối tiếp:

- **Độ trễ cộng**: `40 + 300 + 20.000 ms`. Độ trễ đuôi của từng service cộng lại thành độ trễ đuôi của API.
- **Availability nhân**: bốn service mỗi cái 99,9% cho `0,999⁴ ≈ 99,6%` (bài [System design nhập môn](system-design-fundamentals)).
- **Sự chậm lan ngược**: service chậm nhất quyết định lượng tài nguyên (thread, connection) bị giữ ở **mọi** service phía trước nó. Một service ở cuối chuỗi treo có thể làm sập cả chuỗi (*cascading failure*).

Hệ quả thực tế: chỉ những lời gọi mà **kết quả cần cho câu trả lời** mới nên nằm trong chuỗi đồng bộ (tồn kho, thanh toán); mỗi lời gọi đó cần timeout (mục 3.2); việc còn lại (email) ra khỏi chuỗi (mục 3.3).

### 3.2 Timeout: ba loại và cách chọn giá trị

Một lời gọi HTTP có nhiều giai đoạn, và mỗi giai đoạn có thể treo:

1. **Lấy kết nối từ pool**: pool của client đầy, chờ một kết nối được trả. Ví dụ Apache HttpClient gọi đây là *connection request timeout*.
2. **Thiết lập kết nối** (*connect timeout*): máy đích không tồn tại hoặc tường lửa chặn gói tin, TCP thử lại SYN nhiều lần; trên Linux mặc định có thể mất **hơn hai phút** trước khi hệ điều hành bỏ cuộc.
3. **Chờ dữ liệu** (*read timeout*, *socket timeout*): kết nối đã mở, request đã gửi, nhưng server không trả byte nào. Lưu ý: read timeout đo **khoảng lặng giữa hai lần nhận dữ liệu**, không phải tổng thời gian; server trả từng byte một mỗi 2 giây sẽ không bao giờ vượt read timeout 3 giây.
4. **Tổng thời gian** (*request timeout*, *deadline*): giới hạn cả lời gọi từ đầu tới cuối, bắt được trường hợp ở điểm 3.

Giá trị mặc định nguy hiểm ở mức nào? Nhiều client trong Java **không có timeout** nếu bạn không đặt: `HttpURLConnection` mặc định chờ vô hạn (giá trị 0), `java.net.http.HttpClient` không có timeout kết nối hay timeout request mặc định. Đó là nguồn gốc trực tiếp của sự cố "200 thread cùng chờ" ở mục 1.1.

**Chọn giá trị timeout** theo các bước:

1. **Đo** độ trễ của dịch vụ đích: p99 của lời gọi thanh toán là 800 ms, p99.9 là 1,5 giây.
2. **Read timeout** đặt trên p99.9 một chút (2 giây): đủ để gần như mọi lời gọi bình thường thành công, nhưng không chờ những lời gọi đã chắc chắn bất thường.
3. **Connect timeout** ngắn (khoảng 0,5–1 giây trong cùng trung tâm dữ liệu): thiết lập TCP bình thường chỉ mất vài ms, không kết nối được trong một giây nghĩa là có vấn đề.
4. **Kiểm tra ngân sách tổng**: API đặt hàng hứa p99 dưới 3 giây với khách; tổng timeout của các lời gọi nối tiếp (cộng cả thử lại nếu có) không được vượt con số đó.

Cách tiếp cận chặt chẽ hơn là **deadline lan truyền**: request vào API có hạn chót (ví dụ còn 2,5 giây); mỗi lời gọi xuống dưới nhận **thời gian còn lại** làm timeout của nó, trừ đi chút dư cho xử lý. gRPC hỗ trợ sẵn: deadline của client được gửi kèm request và service nhận biết nó còn bao lâu, có thể từ chối ngay việc chắc chắn không kịp (mục 4.2).

Hệ quả thực tế: timeout không làm lời gọi thành công, nó chỉ **giới hạn thiệt hại**: thread được giải phóng, khách nhận lỗi rõ ràng sau 2 giây thay vì trang trắng 20 giây. Timeout luôn đi cùng câu hỏi "khi hết thời gian thì làm gì": thử lại (chỉ với thao tác idempotent, bài [Idempotency](system-design-idempotency)), trả giá trị dự phòng, hay báo lỗi (bài [Resilience](system-design-resilience)).

### 3.3 Cùng luồng với hàng đợi

Email xác nhận không ảnh hưởng tới việc đơn đã đặt thành công hay chưa. Đưa nó ra khỏi chuỗi đồng bộ bằng một thông điệp:

```flow
title: Đặt hàng phát sự kiện vào hàng đợi, email được gửi sau
actors: OrderService, Hàng đợi, EmailService
OrderService -> OrderService: giữ kho, thu tiền, lưu đơn (đồng bộ) | Chỉ những bước cần cho câu trả lời.
OrderService -> Hàng đợi: publish OrderPlaced(orderId) | Broker lưu bền thông điệp, mất vài ms.
OrderService -> OrderService: trả 201 cho khách | Không chờ email: khách thấy kết quả sau khoảng 400 ms.
Hàng đợi -> EmailService: giao OrderPlaced | EmailService nhận khi nó sẵn sàng.
EmailService -> EmailService: gửi email (nhà cung cấp chậm 20 giây) | Chậm ở đây không ảnh hưởng khách đặt hàng.
EmailService -> Hàng đợi: ack | Báo đã xử lý xong; broker xoá thông điệp.
note: EmailService chết giữa chừng thì thông điệp chưa ack được giao lại cho lần sau
```

Các bước bên trong:

1. **Producer gửi thông điệp**: order service gửi `OrderPlaced` tới broker. Broker ghi thông điệp xuống đĩa (với cấu hình bền) rồi xác nhận cho producer.
2. **Producer trả lời ngay**: việc gửi email không còn nằm trên đường đi của khách.
3. **Consumer nhận**: email service lấy thông điệp theo tốc độ của nó (ví dụ 50 thông điệp/giây). Khi 11/11 có 500 đơn/giây, hàng đợi dài ra và email service xử lý dần; không ai bị từ chối.
4. **Consumer báo xong** (*ack*): chỉ sau khi xử lý thành công. Consumer chết trước khi ack, broker giao lại thông điệp cho lần sau (hoặc cho consumer khác).

Cái giá của bất đồng bộ (chi tiết trong bài [Message queue](system-design-message-queues)):

- **Không biết kết quả ngay**: order service không biết email đã gửi chưa; cần kênh khác nếu cần biết (sự kiện `EmailSent`, trạng thái trong database).
- **Thông điệp có thể tới nhiều lần**: ở bước 4, consumer gửi email xong rồi chết trước khi ack, thông điệp được giao lại, khách nhận **hai** email. Consumer phải chịu được trùng lặp.
- **Gửi thông điệp cũng có thể thất bại**: đơn đã lưu vào database nhưng gửi tới broker lỗi thì email không bao giờ được gửi. Giải pháp chuẩn là transactional outbox (bài [Saga và outbox](system-design-saga-outbox)).

### 3.4 Chọn đồng bộ hay bất đồng bộ cho từng bước

Câu hỏi quyết định là: **người gọi có cần kết quả để trả lời người dùng không?**

| Bước trong đặt hàng | Cần kết quả ngay? | Cách giao tiếp |
|---|---|---|
| Giữ chỗ tồn kho | Có: hết hàng thì không được tạo đơn | Đồng bộ, có timeout |
| Thu tiền | Có: khách cần biết thanh toán được chưa | Đồng bộ, có timeout và idempotency |
| Đặt đơn vận chuyển | Không ngay: có thể đặt trong vài phút | Bất đồng bộ |
| Email xác nhận | Không | Bất đồng bộ |
| Cộng điểm thưởng | Không | Bất đồng bộ |
| Đồng bộ sang kho dữ liệu phân tích | Không | Bất đồng bộ |

Một kiểu lai hay dùng cho việc **lâu** mà người dùng vẫn muốn theo dõi (xuất báo cáo, xử lý video): API trả **202 Accepted** kèm địa chỉ để hỏi trạng thái (`Location: /api/exports/7731`); việc chạy bất đồng bộ; client hỏi lại định kỳ hoặc nhận thông báo (webhook, WebSocket) khi xong.

Giữa REST và gRPC cho lời gọi đồng bộ: REST với JSON dễ đọc, dễ gỡ lỗi bằng `curl`, hợp với API công khai và trình duyệt; gRPC nhanh hơn (dữ liệu nhị phân, HTTP/2 dùng chung kết nối), có hợp đồng kiểu chặt chẽ sinh code cho nhiều ngôn ngữ, hỗ trợ streaming và deadline, hợp với lời gọi nội bộ nhiều và nhạy độ trễ. Lưu ý phân tải gRPC qua load balancer L4 (bài [Scale và load balancer](system-design-scaling-basics)).

## 4. Sử dụng trong thực tế

Phần này sửa API đặt hàng của ShopNow: client HTTP có timeout, chia ngân sách thời gian, đưa email ra hàng đợi, và kiểm chứng timeout bằng một server giả chậm.

### 4.1 Client HTTP có timeout trong Spring Boot

`RestClient` (Spring Framework 6.1+) dùng một request factory bên dưới; timeout đặt ở đó. Đoạn cấu hình dưới đây tạo client cho payment service với timeout có lý do:

```java
@Configuration
class PaymentClientConfig {

    @Bean
    RestClient paymentRestClient(RestClient.Builder builder,
                                 @Value("${shopnow.payment.base-url}") String baseUrl) {
        HttpClient jdk = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(500))          // trong cùng trung tâm dữ liệu: 0,5 s là quá đủ
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(Duration.ofSeconds(2));            // p99.9 của payment là 1,5 s

        return builder                                            // builder của Boot: có sẵn metric, tracing
                .baseUrl(baseUrl)                                 // khác nhau theo môi trường, test trỏ tới server giả
                .requestFactory(factory)
                .build();
    }
}

@Component
class PaymentClient {
    private final RestClient http;
    PaymentClient(@Qualifier("paymentRestClient") RestClient http) { this.http = http; }

    PaymentResult charge(ChargeRequest req, String idempotencyKey) {
        try {
            return http.post().uri("/charges")
                    .header("Idempotency-Key", idempotencyKey)    // để thử lại an toàn (bài Idempotency)
                    .body(req)
                    .retrieve()
                    .body(PaymentResult.class);
        } catch (ResourceAccessException e) {                     // timeout hoặc không kết nối được
            throw new PaymentUnavailableException("payment timeout", e);
        }
    }
}
```

Các điểm quyết định:

1. **Mỗi dịch vụ đích một client riêng** với timeout riêng: email service cho phép 5 giây vẫn ổn (đã ở ngoài đường đi chính), payment thì không.
2. **`ResourceAccessException`** là cách `RestClient` báo lỗi I/O (gồm timeout); dịch nó thành exception của ShopNow để tầng trên quyết định (trả 503, hay đánh dấu đơn "chờ xác nhận thanh toán").
3. **Timeout xảy ra không có nghĩa là lời gọi thất bại**: payment có thể đã thu tiền nhưng chưa kịp trả lời. Vì vậy request mang khoá idempotency, và đơn chuyển sang trạng thái "chờ xác nhận" thay vì kết luận "thanh toán thất bại".

### 4.2 Chia ngân sách thời gian cho các bước

API đặt hàng hứa trả lời trong 3 giây. Thay vì mỗi lời gọi có timeout cố định cộng lại có thể vượt 3 giây, tính **thời gian còn lại** ở mỗi bước:

```java
public final class Deadline {
    private final long expiresAtNanos;

    private Deadline(long expiresAtNanos) { this.expiresAtNanos = expiresAtNanos; }

    public static Deadline in(Duration d) { return new Deadline(System.nanoTime() + d.toNanos()); }

    public Duration remaining() {
        return Duration.ofNanos(Math.max(0, expiresAtNanos - System.nanoTime()));
    }

    public Duration budgetFor(Duration max) {                       // không vượt mức tối đa của bước đó
        Duration left = remaining().minusMillis(100);               // chừa 100 ms để trả lời khách
        if (left.isNegative() || left.isZero()) throw new DeadlineExceededException();
        return left.compareTo(max) < 0 ? left : max;
    }
}

// Trong service đặt hàng
Deadline deadline = Deadline.in(Duration.ofSeconds(3));
Reservation r = inventory.reserve(cart, deadline.budgetFor(Duration.ofMillis(500)));
PaymentResult p = payment.charge(chargeOf(r), key, deadline.budgetFor(Duration.ofSeconds(2)));
```

Client nhận timeout làm tham số và đặt nó cho riêng lời gọi đó (với `java.net.http.HttpClient`, dùng `HttpRequest.newBuilder().timeout(...)` cho từng request). Nếu inventory mất 1,2 giây thay vì 40 ms, payment chỉ còn khoảng 1,7 giây; nếu đã hết thời gian, không gọi payment nữa mà trả lỗi ngay, thay vì gọi một lời gọi chắc chắn không kịp. Gửi kèm thời gian còn lại xuống service phía dưới (header tự định nghĩa, hoặc deadline của gRPC) để chúng cũng bỏ việc vô ích.

### 4.3 Đưa email và vận chuyển ra hàng đợi

Đặt hàng giờ chỉ giữ hai bước đồng bộ; phần còn lại thành sự kiện. Ví dụ với Spring Kafka (cùng ý tưởng áp dụng cho RabbitMQ):

```java
public record OrderPlaced(String orderId, long customerId, long totalVnd, Instant placedAt) {}

@Service
public class PlaceOrderService {
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;

    @Transactional
    public Order place(PlaceOrderCommand cmd, Reservation reservation, PaymentResult payment) {
        Order order = orders.save(Order.paid(cmd, reservation, payment));
        events.publishEvent(new OrderPlaced(order.code(), order.customerId(), order.totalVnd(), Instant.now()));
        return order;
    }
}

@Component
class OrderPlacedPublisher {
    private final KafkaTemplate<String, OrderPlaced> kafka;
    OrderPlacedPublisher(KafkaTemplate<String, OrderPlaced> kafka) { this.kafka = kafka; }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)   // chỉ gửi khi đơn đã thật sự lưu
    void publish(OrderPlaced e) {
        kafka.send("order-placed", e.orderId(), e);                       // khoá = mã đơn: cùng đơn cùng thứ tự
    }
}

@Component
class ConfirmationEmailListener {
    @KafkaListener(topics = "order-placed", groupId = "email-service")
    void on(OrderPlaced e) {
        emailSender.sendConfirmation(e.orderId());                        // phải chịu được nhận trùng
    }
}
```

Các điểm quyết định:

1. **Gửi sau commit**: gửi trong transaction rồi transaction rollback thì khách nhận email cho một đơn không tồn tại.
2. **Khe hở còn lại**: commit xong mà ứng dụng chết trước khi gửi, sự kiện mất. Chấp nhận được với email (khách vẫn xem đơn trong ứng dụng); không chấp nhận được với đặt vận chuyển, nên luồng đó dùng outbox (bài [Saga và outbox](system-design-saga-outbox)).
3. **Khoá thông điệp là mã đơn** để các sự kiện của cùng một đơn đi theo đúng thứ tự (bài [Message queue](system-design-message-queues)).
4. **Mỗi loại việc là một nhóm consumer** (`email-service`, `shipping-service`): cùng một sự kiện, mỗi service nhận một bản và tiến độ độc lập.

### 4.4 Kiểm chứng timeout bằng server giả chậm

Timeout cấu hình sai (đặt nhầm đơn vị, đặt trên client không được dùng) chỉ lộ ra khi sự cố thật xảy ra. Viết test dùng WireMock làm payment service chậm 5 giây:

```java
@SpringBootTest
@WireMockTest(httpPort = 8099)
@TestPropertySource(properties = "shopnow.payment.base-url=http://localhost:8099")
class PaymentClientTimeoutTest {

    @Autowired PaymentClient payment;

    @Test
    void slowPaymentFailsFastWithOurException() {
        stubFor(post("/charges").willReturn(ok().withFixedDelay(5_000)));    // chậm hơn read timeout 2 s

        long start = System.nanoTime();
        assertThatThrownBy(() -> payment.charge(sampleCharge(), "idem-1"))
                .isInstanceOf(PaymentUnavailableException.class);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(elapsedMs).isBetween(1_900L, 3_000L);                     // bỏ cuộc sau khoảng 2 s, không phải 5 s
    }
}
```

Test khẳng định ba điều: lời gọi **có** timeout, timeout có giá trị **đúng**, và lỗi được dịch sang exception mà tầng trên biết xử lý. Thêm một test cho connect timeout bằng cách trỏ `base-url` tới một địa chỉ không định tuyến được (ví dụ `http://10.255.255.1`): lời gọi phải thất bại sau khoảng 0,5 giây chứ không phải sau hai phút chờ hệ điều hành bỏ cuộc. Ở production, theo dõi metric `http.client.requests` của Micrometer (do `RestClient.Builder` của Boot gắn sẵn) theo tag `outcome` và `exception`: số lời gọi kết thúc bằng timeout tăng là tín hiệu sớm trước khi khách phàn nàn. Trên staging, thử nghiệm ở mức hệ thống bằng công cụ chèn độ trễ (Toxiproxy, hoặc chaos tool của nền tảng): làm payment chậm 10 giây trong 5 phút và xác nhận order service vẫn trả lời các endpoint khác bình thường, số thread bận không tăng mãi.

## 5. Bẫy thường gặp và sự cố

### 5.1 Lời gọi không có timeout

- **Triệu chứng:** một service phía dưới treo, service phía trên ngừng trả lời mọi endpoint; thread dump cho thấy hàng trăm thread chờ đọc socket.
- **Nguyên nhân:** client HTTP để mặc định chờ vô hạn (mục 3.2).
- **Cách phát hiện:** rà mọi chỗ tạo client HTTP, client database, client Redis; thread dump khi có sự cố (bài [Chẩn đoán JVM production](jvm-production-diagnostics)).
- **Cách sửa:** connect timeout và read timeout cho mọi client, có test như mục 4.4.

### 5.2 Timeout dài hơn timeout của người gọi

- **Triệu chứng:** load balancer trả 504 cho khách sau 30 giây, nhưng service vẫn tiếp tục xử lý và thu tiền thành công sau đó.
- **Nguyên nhân:** timeout phía trong (60 giây) dài hơn timeout phía ngoài (30 giây); người gọi đã bỏ cuộc nhưng việc vẫn chạy.
- **Cách sửa:** timeout giảm dần từ ngoài vào trong, hoặc deadline lan truyền (mục 4.2); thao tác có tác dụng phụ phải idempotent để khách thử lại không tạo việc trùng.

### 5.3 Đưa mọi thứ ra hàng đợi

- **Triệu chứng:** giữ chỗ tồn kho chạy bất đồng bộ; khách nhận "đặt hàng thành công" rồi 10 phút sau nhận email "đơn bị huỷ vì hết hàng".
- **Nguyên nhân:** bước mà câu trả lời cho khách phụ thuộc vào đã bị đưa ra khỏi luồng đồng bộ.
- **Cách sửa:** áp câu hỏi ở mục 3.4 cho từng bước; nếu thật sự cần bất đồng bộ, đổi giao diện người dùng thành "đơn đang xử lý" một cách trung thực.

:::pitfall Read timeout không phải tổng thời gian
Read timeout 3 giây không đảm bảo lời gọi xong trong 3 giây: server gửi dữ liệu nhỏ giọt, mỗi lần cách nhau dưới 3 giây, có thể giữ lời gọi rất lâu. Với lời gọi cần giới hạn chặt, đặt thêm timeout tổng cho request (deadline).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| REST/JSON đồng bộ | Đơn giản, dễ gỡ lỗi, hợp trình duyệt | JSON chậm hơn, hợp đồng lỏng | API công khai, lời gọi nội bộ vừa phải |
| gRPC đồng bộ | Nhanh, hợp đồng chặt, streaming, deadline | Khó gỡ lỗi bằng công cụ thường, cần L7 hiểu HTTP/2 | Lời gọi nội bộ nhiều, nhạy độ trễ |
| Hàng đợi (queue) | Tách thời gian, hấp thụ đỉnh, cô lập lỗi | Không có kết quả ngay, trùng lặp, thêm broker | Việc phụ, việc chậm, tải không đều |
| 202 + hỏi trạng thái | Người dùng theo dõi được việc dài | Client phải hỏi lại hoặc nhận thông báo | Xuất báo cáo, xử lý file |

**Cây quyết định thu gọn:**

```text
Người gọi cần kết quả để trả lời người dùng ngay?
  có    -> đồng bộ: timeout từ p99.9, ngân sách tổng, idempotency nếu có tác dụng phụ
  không -> Việc có phải xong trong vài giây và người dùng muốn theo dõi?
             có    -> 202 Accepted + trạng thái
             không -> hàng đợi; consumer chịu được trùng; gửi bằng outbox nếu không được mất
```

## 7. Góc phỏng vấn

:::interview "Gọi đồng bộ và bất đồng bộ qua hàng đợi khác nhau thế nào? Khi nào dùng cách nào?"
Đồng bộ: chờ kết quả, đơn giản, nhưng độ trễ cộng dồn, availability nhân lại, và service chậm giữ tài nguyên của người gọi (cascading failure). Bất đồng bộ: gửi rồi làm tiếp, tách thời gian, hấp thụ đỉnh, cô lập lỗi, nhưng không biết kết quả ngay, thông điệp có thể trùng. Quy tắc: cần kết quả để trả lời thì đồng bộ, còn lại thì hàng đợi. Điểm cộng: ví dụ phân loại từng bước của luồng đặt hàng, và nhắc outbox cho thông điệp không được mất.
:::

:::interview "Vì sao mọi lời gọi qua mạng cần timeout? Chọn giá trị thế nào?"
Không timeout thì một service treo giữ thread, connection của người gọi mãi mãi và lan ngược lên cả chuỗi; nhiều client Java mặc định chờ vô hạn. Phân biệt connect, read và timeout tổng. Chọn từ số đo: read timeout trên p99.9 một chút, connect timeout ngắn, tổng các bước nằm trong ngân sách của API; tốt hơn là deadline lan truyền. Điểm cộng: timeout không có nghĩa thất bại (payment có thể đã thu tiền), nên cần idempotency.
:::

## Key takeaways

- Gọi đồng bộ cộng dồn độ trễ, nhân availability và để service chậm nhất giữ tài nguyên của mọi service phía trước.
- Chỉ những bước mà kết quả cần cho câu trả lời mới gọi đồng bộ; việc còn lại đưa ra hàng đợi.
- Mọi lời gọi mạng cần connect timeout và read timeout; nhiều client Java mặc định chờ vô hạn.
- Chọn timeout từ số đo (trên p99.9), giữ tổng trong ngân sách của API, tốt nhất là deadline lan truyền.
- Hàng đợi tách thời gian và hấp thụ đỉnh, đổi lại không có kết quả ngay và thông điệp có thể tới nhiều lần.
