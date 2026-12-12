---
id: art-bridge-pattern
slug: bridge-pattern
title: "Bridge pattern: tách hai chiều thay đổi để tránh bùng nổ lớp con"
summary: "Cách dùng Bridge chặn bùng nổ lớp con M×N thành M+N trong Java/Spring: tách loại thông báo và kênh gửi, failover đổi kênh lúc chạy, thiết kế khả năng kênh bằng default method, JDBC/SLF4J và so sánh với Strategy, Adapter."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 18
tags: [bridge, structural, composition, abstraction, implementation, jdbc]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-44, q-design-pattern-45]
relatedArticles: [adapter-pattern, strategy-pattern, abstract-factory-pattern]
---

Khi một module có hai chiều biến thiên độc lập — ví dụ **loại thông báo** (xác nhận đơn, giao hàng, khuyến mãi) và **kênh gửi** (Email, SMS, Zalo) — dùng kế thừa sẽ khiến số class phình theo phép nhân `M × N`. Mỗi lần thêm một kênh mới hay sửa mẫu nội dung, PR phải đụng hàng loạt file giống nhau đến 80%. **Bridge** tách hai chiều đó thành hai cây phân cấp riêng nối nhau bằng composition, đưa số class về `M + N` và mở luôn khả năng đổi kênh linh hoạt lúc chạy.

*(Đã nắm rõ mô hình Abstraction–Implementor? Bạn có thể nhảy thẳng xuống Mục 2–3 để xem cách thiết kế khả năng kênh tránh vỡ LSP, failover lúc chạy trong Spring Boot 3 và cách phân biệt Bridge với Strategy khi phỏng vấn.)*

## 1. Bài toán thực tế và bản chất của Bridge

### 1.1 Nỗi đau bùng nổ lớp con trong module thông báo

Module gửi thông báo của **ShopNow** ban đầu chỉ có hai class `OrderConfirmationEmail` và `OrderConfirmationSms`. Một quý sau, sản phẩm thêm thông báo giao hàng, rồi thêm khuyến mãi, rồi tích hợp thêm Zalo OA và Telegram. Với thiết kế kế thừa hai chiều, codebase nhanh chóng mọc ra một rừng class ghép tên:

```java
// TRƯỚC KHI DÙNG BRIDGE: mỗi tổ hợp (Loại × Kênh) là một class riêng
public abstract class Notification {
    public abstract void send(Customer customer);
}

public class OrderConfirmationEmail extends Notification {
    // dựng nội dung xác nhận đơn + gọi SMTP
}

public class OrderConfirmationSms extends Notification {
    // lặp lại logic dựng nội dung xác nhận đơn + gọi SMS gateway
}

public class OrderConfirmationZalo extends Notification {
    // lặp lại logic dựng nội dung xác nhận đơn + gọi Zalo OA
}

public class ShippingUpdateEmail extends Notification { /* ... */ }
public class ShippingUpdateSms extends Notification { /* ... */ }
public class ShippingUpdateZalo extends Notification { /* ... */ }
// 4 loại thông báo × 4 kênh = 16 class; thêm 1 kênh phải tạo thêm 4 class!
```

Hậu quả trong công việc hàng ngày rất rõ: sửa câu chữ xác nhận đơn phải mở 4 file của 4 kênh; đổi token hay retry của API Zalo phải đi sửa 4 file của 4 loại thông báo. Tệ hơn, khi khách hàng chưa kết nối Zalo OA và hệ thống muốn tự động fallback sang SMS, bạn không thể đổi kênh trên cùng một đối tượng thông báo lúc chạy.

### 1.2 Bản chất và mô hình tư duy

**Bridge** tách một khái niệm đang gánh hai trách nhiệm độc lập thành hai cây phân cấp nối nhau qua một tham chiếu (**cầu nối**):

- **Abstraction** (phần *"làm gì"* — phía nghiệp vụ): ví dụ `Notification` và các lớp con `OrderConfirmation`, `ShippingUpdate` lo việc dựng nội dung theo từng nghiệp vụ.
- **Implementor** (phần *"làm bằng cách nào"* — phía nền tảng): ví dụ interface `Channel` và các cài đặt `EmailChannel`, `SmsChannel`, `ZaloChannel` lo việc gọi API gửi tin.

```text
  Kế thừa 2 chiều (M x N)       Bridge (M + N)
  Notification                  Notification --giữ--> <<Channel>>
   |-- ConfirmationEmail         |-- OrderConfirm      |-- Email
   |-- ConfirmationSms           |-- ShippingUpdate    |-- Sms
   |-- ConfirmationZalo          |-- Promotion         |-- Zalo
   |-- ShippingUpdateEmail ...
  3 x 3 = 9 class               3 + 3 = 6 class (thêm kênh = +1)
```

Mô hình tư duy rất đơn giản: **tìm hai câu hỏi độc lập mà mỗi class đang phải trả lời cùng lúc** (*"gửi nội dung gì?"* và *"gửi qua kênh nào?"*). Mỗi câu hỏi trở thành một phân cấp riêng; phân cấp thứ nhất giữ tham chiếu tới interface của phân cấp thứ hai.

Trong hệ sinh thái Java, hai ví dụ Bridge kinh điển nhất mà backend dev nào cũng dùng hàng ngày:

- **JDBC:** Code ứng dụng làm việc với `Connection`, `PreparedStatement`, `ResultSet` (Abstraction), còn driver của PostgreSQL, MySQL hay Oracle cài đặt phía Implementor. Đổi database không phải viết lại code truy cập dữ liệu.
- **SLF4J và `java.util.logging`:** Code ứng dụng gọi API ghi log (`Logger` — Abstraction), còn việc ghi thực sự ra console, file hay JSON thuộc về backend Logback/Log4j2 (hoặc `Handler` trong JUL — Implementor).

## 2. Tách hai phân cấp và failover đổi kênh lúc chạy

Mục này đi trọn vòng từ cơ chế cầu nối sang cài đặt Spring Boot 3 cho phép đổi kênh dự phòng khi kênh chính thất bại.

### 2.1 Luồng đi qua cầu nối và thiết kế JDBC

Khi `OrderService` gửi xác nhận đơn, phía Abstraction chỉ tập trung dựng thông điệp nghiệp vụ, còn toàn bộ chi tiết giao thức Zalo nằm gọn sau cầu nối `Channel`:

```flow
title: Bridge tách phần dựng nội dung khỏi phần gửi qua kênh
actors: OrderService, OrderConfirmation, ZaloChannel, API Zalo
OrderService -> OrderConfirmation: send(customer) | Nghiệp vụ chọn loại thông báo.
OrderConfirmation -> OrderConfirmation: compose() từ Order | Phần "làm gì": độc lập với mọi kênh.
OrderConfirmation -> ZaloChannel: deliver(customer, Message) | Đi qua cầu nối interface Channel.
ZaloChannel -> API Zalo: POST /template-message | Phần "bằng cách nào": chỉ ZaloChannel biết.
API Zalo --> ZaloChannel: 200 OK
ZaloChannel --> OrderConfirmation: DeliveryResult.SENT
OrderConfirmation --> OrderService: DeliveryResult.SENT
```

Tương tự trong **JDBC**, driver đóng vai trò Implementor đứng sau interface chuẩn `java.sql.Connection` (nhìn cục bộ thì một driver giống Adapter chuyển giao thức PostgreSQL về JDBC, còn nhìn tổng thể kiến trúc cho phép nhiều API ứng dụng chạy trên nhiều database thì đó chính là Bridge):

```flow
title: JDBC: ứng dụng và driver database là hai phía của cầu nối
actors: OrderRepository, java.sql.Connection, PgConnection (driver), PostgreSQL
OrderRepository -> java.sql.Connection: prepareStatement(sql) | Code chỉ phụ thuộc interface chuẩn.
java.sql.Connection -> PgConnection (driver): prepareStatement(sql) | Cầu nối trỏ tới driver đang nạp.
PgConnection (driver) -> PostgreSQL: giao thức mạng PostgreSQL
PostgreSQL --> PgConnection (driver): rows
PgConnection (driver) --> OrderRepository: ResultSet
note: Thay driver MySQL ở cấu hình runtime, OrderRepository không sửa dòng nào
```

### 2.2 Cài đặt hai phân cấp và đổi kênh dự phòng trong Spring Boot 3

Phía **Implementor** định nghĩa dữ liệu trung lập `Message` (dùng Java `record`) và interface `Channel` không chứa bất kỳ khái niệm nào về đơn hàng hay khuyến mãi:

```java
public record Message(
    String templateCode,
    String title,
    String body,
    Map<String, String> params
) {
    public Message withPlainBody() {
        return new Message(templateCode, title, stripHtml(body), params);
    }

    public Message withBody(String newBody) {
        return new Message(templateCode, title, newBody, params);
    }
}

public interface Channel {
    String name();
    DeliveryResult deliver(Customer to, Message message);
    // Khai báo khả năng bằng default method để không vỡ các kênh cũ
    default int maxBodyLength() {
        return Integer.MAX_VALUE;
    }
    default boolean supportsFormatting() {
        return true;
    }
}
```

Mỗi kênh là một Spring `@Component` độc lập. Để ý `SmsChannel` khai báo giới hạn **70 ký tự** (do SMS tiếng Việt có dấu dùng mã hoá UCS-2 thay vì 160 ký tự ASCII):

```java
@Component
class ZaloChannel implements Channel {
    private final ZaloClient zaloClient;

    ZaloChannel(ZaloClient zaloClient) {
        this.zaloClient = zaloClient;
    }

    @Override
    public String name() { return "zalo"; }

    @Override
    public DeliveryResult deliver(Customer to, Message m) {
        return zaloClient.sendTemplate(to.zaloId(), m.templateCode(), m.params());
    }
}
```

Cài đặt `SmsChannel` khai báo rõ giới hạn độ dài để phía Abstraction tự rút gọn nội dung:

```java
@Component
class SmsChannel implements Channel {
    private final SmsClient smsClient;

    SmsChannel(SmsClient smsClient) {
        this.smsClient = smsClient;
    }

    @Override
    public String name() { return "sms"; }

    @Override
    public int maxBodyLength() { return 70; }

    @Override
    public boolean supportsFormatting() { return false; }

    @Override
    public DeliveryResult deliver(Customer to, Message m) {
        return smsClient.send(to.phone(), m.body());
    }
}
```

Phía **Abstraction** giữ cầu nối `Channel` và tận dụng thông tin khả năng của kênh để tự rút gọn nội dung đúng ngữ cảnh nghiệp vụ (không để `SmsChannel` tự cắt ngang ký tự thứ 70 làm mất mã đơn hàng):

```java
public abstract class Notification {
    protected final Channel channel;

    protected Notification(Channel channel) {
        this.channel = channel;
    }

    public final DeliveryResult send(Customer to) {
        Message msg = compose();
        if (!channel.supportsFormatting()) {
            msg = msg.withPlainBody();
        }
        if (msg.body().length() > channel.maxBodyLength()) {
            msg = shorten(msg);
        }
        return channel.deliver(to, msg);
    }

    protected abstract Message compose();

    protected Message shorten(Message m) {
        return m.withBody(m.title());
    }
}
```

Lớp con `OrderConfirmation` tập trung hoàn toàn vào nội dung xác nhận đơn và cách rút gọn giữ lại mã đơn:

```java
public class OrderConfirmation extends Notification {
    private final Order order;

    public OrderConfirmation(Channel channel, Order order) {
        super(channel);
        this.order = order;
    }

    @Override
    protected Message compose() {
        return new Message(
            "ORDER_CONFIRMED",
            "Đã nhận đơn " + order.code(),
            "Cảm ơn bạn đã đặt hàng tại ShopNow. Tổng: " + order.totalFormatted(),
            Map.of("orderCode", order.code(), "total", order.totalFormatted())
        );
    }

    @Override
    protected Message shorten(Message m) {
        return m.withBody("ShopNow: đơn " + order.code() + " - " + order.totalFormatted());
    }
}
```

Vì cầu nối là composition, `NotificationService` trong Spring Boot có thể inject toàn bộ `List<Channel>`, lập thành `Map<String, Channel>` và **đổi kênh ngay lúc chạy** khi kênh ưu tiên của khách thất bại:

```java
@Service
public class NotificationService {
    private final Map<String, Channel> channels;

    public NotificationService(List<Channel> allChannels) {
        this.channels = allChannels.stream()
            .collect(Collectors.toUnmodifiableMap(Channel::name, c -> c));
    }

    public void confirmOrder(Order order, Customer customer) {
        for (String channelName : customer.preferredChannels()) {
            Channel channel = channels.get(channelName);
            if (channel == null) {
                continue;
            }
            DeliveryResult res = new OrderConfirmation(channel, order).send(customer);
            if (res.isSent()) {
                return;
            }
            log.warn("Gửi qua {} thất bại cho đơn {}, thử kênh tiếp", channelName, order.code());
        }
        throw new NotificationFailedException(order.id());
    }
}
```

Sơ đồ dưới đây cho thấy lợi thế lớn nhất của Bridge khi chạy production: cùng một đối tượng nghiệp vụ `OrderConfirmation`, chỉ thay cầu nối từ `ZaloChannel` sang `SmsChannel` khi khách chưa bật Zalo OA:

```flow
title: Failover lúc chạy: đổi cầu nối từ Zalo sang SMS
actors: NotificationService, OrderConfirmation, ZaloChannel, SmsChannel
NotificationService -> OrderConfirmation: send() với ZaloChannel
OrderConfirmation -> ZaloChannel: deliver(customer, message)
ZaloChannel --> OrderConfirmation: FAILED (chưa kết nối Zalo OA)
OrderConfirmation --> NotificationService: FAILED
NotificationService -> OrderConfirmation: send() với SmsChannel | Giữ nguyên loại thông báo, đổi kênh.
OrderConfirmation -> OrderConfirmation: shorten() còn <= 70 ký tự | Tự co nội dung theo khả năng SMS.
OrderConfirmation -> SmsChannel: deliver(customer, shortMsg)
SmsChannel --> NotificationService: SENT
```

### 2.3 Kiểm thử độc lập hai phân cấp (`M + N` test thay vì `M × N`)

Phần thưởng lớn khi tách đúng Bridge là bộ unit test không bị bùng nổ theo tích: phía Abstraction test bằng một `RecordingChannel` giả có cấu hình khả năng, còn phía Implementor test với một `Message` cố định:

```java
class NotificationBridgeTest {
    @Test
    void orderConfirmationShortensForSmsAndKeepsOrderCode() {
        RecordingChannel smsStub = new RecordingChannel(70, false);

        new OrderConfirmation(smsStub, sampleOrder("SN-5001", 1_250_000))
            .send(sampleCustomer());

        assertThat(smsStub.lastMessage().body())
            .hasSizeLessThanOrEqualTo(70)
            .contains("SN-5001");
    }

    @Test
    void zaloChannelMapsTemplateAndParams() {
        ZaloClient client = mock(ZaloClient.class);
        Message msg = new Message("ORDER_CONFIRMED", "t", "b", Map.of("orderCode", "SN-5001"));

        new ZaloChannel(client).deliver(sampleCustomer("zalo-42"), msg);

        verify(client).sendTemplate("zalo-42", "ORDER_CONFIRMED", Map.of("orderCode", "SN-5001"));
    }
}
```

## 3. Thiết kế hợp đồng Implementor và khi nào Spring DI / Java 21 gọn hơn

Điểm khó nhất khi áp dụng Bridge không phải cú pháp, mà là chọn **mức độ giàu/nghèo của interface `Implementor`**:

- **Quá giàu** (nhét `sendRichCard()`, `attachPdf()` vào `Channel`): `SmsChannel` không cài được và buộc phải ném `UnsupportedOperationException`, phá vỡ nguyên lý Liskov (LSP) và làm mất khả năng thay thế tự do.
- **Quá nghèo** (chỉ có `send(String text)`): mọi kênh bị kéo tụt về mẫu số chung thấp nhất — Email mất HTML/tiêu đề, Zalo mất template có tham số.
- **Cân bằng thực dụng:** truyền một kiểu dữ liệu trung lập (`Message`) kèm các method `default` khai báo khả năng (`maxBodyLength()`, `supportsFormatting()`), để Abstraction chủ động thích nghi mà không cần `instanceof SmsChannel`.

**Khi nào Java 21 và Spring DI làm Bridge trở nên thừa:**
- Nếu phía Abstraction **không thật sự cần phân cấp kế thừa** (mọi thông báo chỉ khác dữ liệu template chứ không khác hành vi `compose`/`shorten`), đừng tạo abstract class `Notification` và 5 subclass. Hãy dùng một `NotificationTemplate` (Java `record` hoặc cấu hình) kết hợp với **Strategy** inject `Map<String, Channel>` trong Spring là gọn hơn hẳn.
- Nếu phía Implementor chỉ có 1 hành vi đơn giản không trạng thái, một functional interface hoặc lambda là đủ, không cần dựng cả hệ thống phân cấp hai bên.

:::tip Nhận diện nhu cầu Bridge ngay từ tên class
Trong codebase, cứ thấy các class ghép hai danh từ kiểu `LoạiX + CáchY` (`InvoicePdfS3`, `InvoiceExcelLocal`, `OrderConfirmationZalo`) và số class tăng theo phép nhân là tín hiệu mạnh nhất cho thấy cần rút một chiều ra thành Bridge.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Kiến thức nghiệp vụ rò sang phía Implementor

- **Triệu chứng:** Bên trong `ZaloChannel` xuất hiện đoạn `if ("ORDER_CONFIRMED".equals(msg.templateCode())) { ... }` hoặc tự format lại giá tiền theo từng loại thông báo.
- **Nguyên nhân:** Hai phân cấp không thực sự tách biệt; dev tiện tay đặt logic nghiệp vụ vào kênh gửi.
- **Cách phát hiện:** Mỗi lần thêm một loại thông báo mới (như `RefundProcessed`), PR vẫn phải mở sửa `ZaloChannel` hoặc `EmailChannel`.
- **Cách sửa:** Abstraction chuẩn bị đủ dữ liệu chuẩn hoá (`templateCode`, `params`, `body`) trong `Message`; Implementor chỉ biết nhận `Message` và gọi API kênh.

### 4.2 Thiết kế interface Implementor theo kênh đầu tiên

- **Triệu chứng:** `Channel` có chữ ký `deliver(String phoneNumber, String smsText)` lấy từ kênh SMS đầu tiên; lúc thêm Email hay Zalo thì không có chỗ truyền tiêu đề, `zaloId` hay tham số template.
- **Nguyên nhân:** Nhìn vào một cài đặt cụ thể để vẽ interface chung thay vì nhìn từ tập nhu cầu chung.
- **Cách phát hiện:** Kênh thứ hai phải nhồi JSON vào tham số `String` hoặc đọc thêm DB ngay bên trong channel chỉ để lấy địa chỉ email.
- **Cách sửa:** Thiết kế `Channel` nhận khái niệm tổng quát (`Customer`, `Message`), thử nháp nhanh hai kênh khác bản chất nhất (ví dụ SMS và Email) trước khi chốt interface.

### 4.3 Dùng Bridge khi thực tế chỉ có một chiều thay đổi

- **Triệu chứng:** Code có `AbstractPaymentProcessor` với đúng 1 lớp con `DefaultPaymentProcessor` suốt hai năm, giữ một `PaymentGateway` bên trong.
- **Nguyên nhân:** Áp dụng Bridge để "phòng tương lai" dù phía Abstraction không hề có biến thể nào.
- **Cách phát hiện:** Phía Abstraction chỉ có 1 class cụ thể, mọi phương thức chỉ chuyển tiếp thẳng xuống Implementor.
- **Cách sửa:** Xoá tầng abstract thừa ở phía Abstraction; giữ lại một `@Service` duy nhất inject interface `PaymentGateway` — lúc đó thiết kế gọn lại thành **Strategy**.

## 5. Trade-off và khi nào không dùng

Bridge đổi một chút độ gián tiếp (tách hai tầng và thiết kế dữ liệu trung lập `Message`) để ngăn bùng nổ lớp con `M × N` và cho phép đổi nền tảng lúc chạy. So sánh nhanh với các pattern dễ nhầm:

| Tiêu chí | Bridge | Strategy | Adapter | Abstract Factory |
|---|---|---|---|---|
| **Mục tiêu** | Tách 2 chiều biến thiên độc lập | Đổi 1 thuật toán / chính sách | Làm khớp 2 interface lệch nhau | Tạo cả họ object phải đi cùng nhau |
| **Thời điểm áp dụng** | Thiết kế **từ đầu** khi thấy 2 trục | Khi có nhiều cách làm 1 việc | Thêm vào **sau** khi ghép code sẵn | Khi nhiều sản phẩm phải khớp bộ |
| **Phía giữ tham chiếu** | Cả một **phân cấp** (nhiều subclass) | Một context đơn lẻ | Một adapter cho 1 adaptee | Client nhận factory |

**Khi nào không nên dùng Bridge:**
- Chỉ có **một** chiều thay đổi thực sự → dùng **Strategy** (inject `List`/`Map` trong Spring).
- Hai chiều không độc lập (ví dụ thông báo OTP chỉ bao giờ đi qua SMS, báo cáo kế toán chỉ đi qua Email) → tách thành từng service rõ ràng, không cần ghép chéo `M × N`.

Cây quyết định nhanh:

```text
2 trục độc lập, số class tăng theo M x N?  -> Bridge
Chỉ 1 trục thay đổi (nhiều kênh, 1 luồng)? -> Strategy
Hai interface có sẵn không khớp nhau?      -> Adapter
Chỉ khác template text, không khác logic?  -> Template + Strategy
```

## 6. Checklist khi Review PR

Kiểm tra nhanh 5 điểm sau khi review PR có dấu hiệu phân cấp nhiều chiều:

- **Có class mới nào đặt tên ghép hai trục như `XxxEmail`, `XxxZalo`, `YyyPdfS3` không?** Nếu đã xuất hiện từ 2×2 tổ hợp trở lên, cân nhắc tách bằng Bridge.
- **Class Implementor (`*Channel`, `*Storage`) có chứa `if/switch` theo nghiệp vụ không?** Nếu có, ranh giới Bridge đã bị rò — phải đẩy logic nghiệp vụ về Abstraction.
- **Có Implementor nào phải ném `UnsupportedOperationException` không?** Nếu có, interface Implementor đang quá cụ thể; chuyển sang mô hình khai báo khả năng (`default` method) hoặc tách interface nhỏ hơn.
- **Phía Abstraction có thực sự có hơn 1 cài đặt khác hành vi không?** Nếu chỉ có 1 class, đề nghị đơn giản hoá về Strategy để bỏ lớp kế thừa thừa.
- **Unit test có đang lặp lại cho từng cặp `M × N` không?** Kiểm tra xem có thể tách thành `M` test cho Abstraction (dùng stub) và `N` test cho Implementor không.

## 7. Góc phỏng vấn

:::interview "Bridge pattern là gì? Bridge khác Adapter và Strategy thế nào?"
Chốt rõ bằng bài toán **hai trục thay đổi độc lập** thay vì đọc nguyên văn định nghĩa:

- **Bản chất:** Bridge tách **Abstraction** (làm gì) khỏi **Implementor** (làm bằng cách nào) thành hai phân cấp nối nhau qua composition, giúp hai phía mở rộng độc lập và số class tăng theo tổng `M + N` thay vì tích `M × N`.
- **Khác Adapter:** Adapter thêm vào **sau** để làm khớp hai interface đã tồn tại (bọc SDK bên thứ ba); Bridge được thiết kế **từ đầu** để tách hai chiều phát triển độc lập.
- **Khác Strategy:** Về hình dáng, phần Implementor của Bridge giống hệt Strategy; điểm khác là Bridge có **thêm cả một phân cấp ở phía Abstraction**. Nếu phía gọi chỉ có một class đơn lẻ, đó là Strategy.

**Follow-up hay gặp:**
- *"Cho ví dụ Bridge trong JDK hoặc hệ sinh thái Java bạn dùng hàng ngày."* → **JDBC** (`Connection`/`PreparedStatement` ở phía ứng dụng và driver PostgreSQL/MySQL ở phía cài đặt) và **SLF4J** (API log phía ứng dụng tách khỏi Logback/Log4j2 ở runtime).
- *"Đổi implementation lúc chạy với Bridge trong Spring làm thế nào?"* → Inject `List<Channel>` rồi dựng `Map<String, Channel>` trong service; khi kênh chính (`ZaloChannel`) trả thất bại, truyền `SmsChannel` vào cùng `OrderConfirmation` để failover ngay trong luồng.

**Bị trừ điểm:** chỉ đọc thuộc lòng *"decouple abstraction from implementation"* mà không chỉ ra được hai trục thay đổi cụ thể, hoặc không phân biệt được Bridge với Strategy.
:::

:::interview "Bùng nổ lớp con: loại thông báo × kênh gửi. Bridge giải quyết thế nào? JDBC là Bridge theo nghĩa nào?"
Trả lời bằng con số và cơ chế cụ thể:

- **Giải bài toán bùng nổ:** Với 3 loại thông báo × 3 kênh gửi, kế thừa hai chiều tạo `3 × 3 = 9` class và phải lặp code ở cả hai phía. Với Bridge, tách `Notification` (có 3 lớp con theo loại) giữ tham chiếu tới `Channel` (có 3 cài đặt theo kênh): còn `3 + 3 = 6` class. Thêm kênh Telegram chỉ thêm 1 class, mọi loại thông báo dùng được ngay.
- **Xử lý khác biệt giữa các kênh:** `Channel` khai báo khả năng qua `default` method (`maxBodyLength()` = 70 cho SMS tiếng Việt), để `Notification` tự rút gọn nội dung đúng ngữ cảnh thay vì để kênh cắt ngang chuỗi.
- **JDBC là Bridge:** Phía Abstraction là các interface `java.sql` (`Connection`, `Statement`, `ResultSet`) mà nhiều loại ứng dụng/ORM gọi tới; phía Implementor là các driver của từng hãng DB cài đặt giao thức mạng riêng. Hai phía tiến hoá độc lập qua cầu nối `DriverManager`/`DataSource`.

**Follow-up hay gặp:**
- *"Nếu hệ thống chỉ có 1 loại thông báo nhưng 4 kênh gửi, có cần Bridge không?"* → Không. Lúc đó chỉ có 1 trục thay đổi, dùng **Strategy** (một service inject `Map<String, Channel>`) là đủ, không cần tạo abstract class thừa.
- *"SLF4J là Bridge theo nghĩa nào?"* → SLF4J cung cấp API ghi log cố định cho ứng dụng (Abstraction) và gắn cầu nối tới backend cài đặt thực tế (Logback, Log4j2) lúc runtime qua binding JAR; bạn đổi engine log mà không sửa dòng code gọi `log.info(...)` nào.

**Bị trừ điểm:** để `ZaloChannel`/`SmsChannel` chứa `if` theo từng loại thông báo, làm hai phân cấp dính chặt lại với nhau.
:::

## Key takeaways

- Bridge tách hai trục thay đổi độc lập thành Abstraction (làm gì) và Implementor (bằng cách nào), giảm số class từ `M × N` xuống `M + N`.
- Nhờ nối bằng composition, bạn có thể đổi Implementor lúc chạy (như failover từ Zalo sang SMS) và test hai phía độc lập.
- Không để kiến thức nghiệp vụ rò sang Implementor; dùng kiểu trung lập và `default` method khai báo khả năng để xử lý khác biệt giữa các nền tảng.
- JDBC (ứng dụng vs driver DB) và SLF4J (API log vs Logback/Log4j2) là hai ví dụ Bridge kinh điển trong Java.
- Nếu chỉ có một chiều biến thiên, Strategy kết hợp Spring DI luôn gọn và dễ bảo trì hơn Bridge.
