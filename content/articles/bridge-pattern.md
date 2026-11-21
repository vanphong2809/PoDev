---
id: art-bridge-pattern
slug: bridge-pattern
title: "Bridge pattern: tách hai chiều thay đổi để tránh bùng nổ lớp con"
summary: "Bridge tách abstraction khỏi implementation thành hai cây phân cấp nối bằng composition: loại thông báo × kênh gửi, JDBC và driver, đổi kênh lúc chạy, và khác Adapter, Strategy ra sao."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 16
tags: [bridge, structural, composition, abstraction, implementation, jdbc]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-44, q-design-pattern-45]
relatedArticles: [adapter-pattern, strategy-pattern, abstract-factory-pattern]
---

ShopNow gửi ba loại thông báo (xác nhận đơn, giao hàng, khuyến mãi) qua ba kênh (email, SMS, Zalo). Dùng kế thừa cho cả hai chiều thì cần 3 × 3 = 9 class; thêm một kênh là thêm ba class, thêm một loại là thêm ba class nữa. Bridge là pattern tách hai chiều thay đổi đó thành **hai cây phân cấp riêng** nối với nhau bằng một tham chiếu. Bridge ít được hỏi trực tiếp hơn Adapter hay Strategy, nhưng khi được hỏi, người phỏng vấn muốn nghe bạn nhận ra "bùng nổ lớp con" và chỉ ra hai trục.

## 1. Tổng quan: Bridge là gì và tại sao cần

Mục này trả lời: khi nào kế thừa dẫn tới bùng nổ lớp con, và Bridge chặn nó ra sao.

### 1.1 Vấn đề cần giải quyết

Module thông báo của **ShopNow** bắt đầu với `OrderConfirmationEmail`, `OrderConfirmationSms`. Rồi thêm thông báo giao hàng: `ShippingUpdateEmail`, `ShippingUpdateSms`. Rồi thêm kênh Zalo: ba class nữa. Rồi khuyến mãi: ba class nữa. Sau một năm có 12 class, mỗi class lặp lại phần dựng nội dung **hoặc** phần gửi qua kênh. Sửa cách dựng nội dung xác nhận đơn phải sửa bốn class; sửa cách gọi API Zalo phải sửa bốn class khác.

```text
 Kế thừa theo hai chiều:          Bridge:
 Notification                     Notification ---giữ---> Channel
  |-- ConfirmationEmail            |-- Confirmation        |-- EmailChannel
  |-- ConfirmationSms              |-- ShippingUpdate      |-- SmsChannel
  |-- ConfirmationZalo             |-- Promotion           |-- ZaloChannel
  |-- ShippingUpdateEmail ...
 3 x 3 = 9 class                   3 + 3 = 6 class
```

### 1.2 Bridge là gì

**Bridge** là pattern tách một khái niệm thành hai phân cấp độc lập: **abstraction** (phần "làm gì", phía client dùng) và **implementation** (phần "làm bằng cách nào", phía nền tảng). Abstraction giữ một tham chiếu tới implementation và uỷ thác phần việc cấp thấp cho nó. Hai phân cấp mở rộng độc lập; số class tăng theo **tổng**, không theo **tích**.

Hình dung điều khiển từ xa và tivi: điều khiển loại cơ bản hay loại có giọng nói là một trục; tivi hãng này hay hãng kia là trục khác. Bất kỳ điều khiển nào cũng dùng với bất kỳ tivi nào qua một giao thức chung, không cần "điều khiển giọng nói riêng cho tivi hãng X". Phép so sánh dừng ở chỗ: trong code, bạn còn có thể đổi tivi khi đang cầm điều khiển (đổi implementation lúc chạy).

### 1.3 Dùng để làm gì

- Loại thông báo × kênh gửi; loại báo cáo × định dạng xuất; loại tài liệu × nơi lưu trữ (S3, ổ đĩa).
- Tách API nghiệp vụ khỏi nền tảng cụ thể. Ví dụ kinh điển: **JDBC**: code của bạn dùng `Connection`, `PreparedStatement` (abstraction), driver của PostgreSQL hay MySQL cài đặt phía còn lại (implementation).
- **SLF4J** và các thư viện log: API ghi log một phía, Logback/Log4j2 phía kia.

### 1.4 Vì sao chọn Bridge (và khi nào không)

| Cách làm | Số class (3 loại × 3 kênh) | Thêm kênh mới | Đổi kênh lúc chạy |
|---|---|---|---|
| Kế thừa cho mỗi tổ hợp | 9 | +3 class | Không |
| **Bridge** | 6 | +1 class | Có |
| Một class với `switch` theo kênh | 3 | Sửa 3 class | Có, nhưng lộn xộn |

**Khi nào không nên dùng:** chỉ có **một** chiều thay đổi (khi đó Strategy là đủ); hoặc hai chiều không độc lập thật sự (loại thông báo nào cũng chỉ đi qua một kênh cố định).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Adapter pattern](adapter-pattern), [Strategy pattern](strategy-pattern).

- **Mục 2**: thuật ngữ (abstraction, implementor, refined abstraction).
- **Mục 3**: một thông báo đi qua cầu nối; JDBC là Bridge (có sơ đồ động).
- **Mục 4**: module thông báo của ShopNow; đổi kênh khi kênh chính lỗi.
- **Mục 5–6**: bẫy và so sánh với Adapter, Strategy, Abstract Factory.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Abstraction** | Lớp phía client, định nghĩa "làm gì" | `Notification` |
| **Refined abstraction** | Biến thể của abstraction | `OrderConfirmation`, `ShippingUpdate` |
| **Implementor** | Interface của phía nền tảng, "làm bằng cách nào" | `Channel` |
| **Concrete implementor** | Cài đặt cụ thể của nền tảng | `ZaloChannel`, `SmsChannel` |
| **Bridge** | Tham chiếu từ abstraction tới implementor | field `channel` trong `Notification` |
| **Bùng nổ lớp con** | Số lớp con tăng theo tích các chiều thay đổi | 3 loại × 3 kênh = 9 |

**Mô hình tư duy:** tìm hai câu hỏi độc lập mà mỗi class hiện tại đang trả lời cùng lúc ("thông báo gì?" và "gửi qua đâu?"). Mỗi câu hỏi thành một cây; cây thứ nhất giữ tham chiếu tới cây thứ hai.

## 3. Cơ chế hoạt động

### 3.1 Một thông báo đi qua cầu nối

```flow
title: Abstraction dựng nội dung, implementor lo việc gửi
actors: OrderService, OrderConfirmation (abstraction), ZaloChannel (implementor), API Zalo
OrderService -> OrderConfirmation (abstraction): send(order) | OrderService chọn loại thông báo, không chọn kênh.
OrderConfirmation (abstraction) -> OrderConfirmation (abstraction): dựng tiêu đề và nội dung từ đơn | Phần "làm gì": chỉ nằm ở loại thông báo.
OrderConfirmation (abstraction) -> ZaloChannel (implementor): deliver(customer, Message) | Đi qua cầu nối: interface Channel.
ZaloChannel (implementor) -> ZaloChannel (implementor): đổi Message sang template Zalo | Phần "bằng cách nào": chỉ nằm ở kênh.
ZaloChannel (implementor) -> API Zalo: POST /message
API Zalo --> ZaloChannel (implementor): 200
ZaloChannel (implementor) --> OrderConfirmation (abstraction): DeliveryResult.sent
```

Sửa nội dung xác nhận đơn chỉ chạm `OrderConfirmation`; sửa cách gọi Zalo chỉ chạm `ZaloChannel`.

### 3.2 JDBC là Bridge

Code của bạn và driver database là hai phân cấp độc lập, nối nhau bằng các interface của `java.sql`:

```flow
title: JDBC: code ứng dụng và driver là hai phía của cầu nối
actors: OrderRepository, java.sql.Connection (interface), PgConnection (driver PostgreSQL), PostgreSQL
OrderRepository -> java.sql.Connection (interface): prepareStatement(sql) | Code chỉ biết interface chuẩn của JDBC.
java.sql.Connection (interface) -> PgConnection (driver PostgreSQL): prepareStatement(sql) | Object thật là của driver.
PgConnection (driver PostgreSQL) -> PostgreSQL: giao thức riêng của PostgreSQL
PostgreSQL --> PgConnection (driver PostgreSQL): kết quả
PgConnection (driver PostgreSQL) --> OrderRepository: ResultSet (cũng là interface)
note: Đổi sang MySQL: thay driver, OrderRepository không đổi
```

Cũng có thể nhìn driver như một Adapter (chuyển giao thức của database về interface JDBC). Hai cách nhìn không mâu thuẫn: Adapter mô tả **một** driver, Bridge mô tả **thiết kế tổng thể** cho phép nhiều loại API trên nhiều loại driver.

### 3.3 Vì sao cần cầu nối: bùng nổ lớp con

Không có Bridge, cách tự nhiên là kế thừa theo cả hai chiều cùng lúc: `ZaloOrderConfirmation`, `SmsOrderConfirmation`, `EmailOrderConfirmation`, `ZaloShippingUpdate`... Với M loại thông báo và N kênh, số lớp con là **M × N**: 3 loại và 3 kênh là 9 lớp, 5 loại và 4 kênh là 20 lớp, mỗi lớp lặp lại phần dựng nội dung hoặc phần gọi kênh. Bridge tách hai chiều thành hai phân cấp nối nhau bằng **composition**, nên chỉ cần **M + N** class, và hai chiều thay đổi độc lập:

```text
 Abstraction (làm gì)                         Implementor (bằng cách nào)
 Notification  <>----------------------------> <<interface>> Channel
   ^        ^         ^                           ^        ^        ^
 OrderConf. Shipping  Promotion               ZaloCh.   SmsCh.   EmailCh.
```

Phần khó nhất của Bridge là thiết kế **interface của implementor**. Nó phải đủ chung để mọi kênh cài được, nhưng đủ giàu để abstraction diễn đạt điều nó cần:

1. **Quá giàu** (có `sendRichCard`, `attachFile`): kênh SMS không cài được, phải ném `UnsupportedOperationException`, và cầu nối không còn thay thế được tự do.
2. **Quá nghèo** (chỉ `send(String)`): mọi kênh bị kéo về mức thấp nhất, email mất định dạng, Zalo mất template.
3. **Cách cân bằng phổ biến**: một kiểu dữ liệu trung lập (`Message` có tiêu đề, nội dung, tham số) kèm **khả năng** mà kênh khai báo (độ dài tối đa, có hỗ trợ định dạng không); abstraction hoặc một bước trung gian điều chỉnh nội dung theo khả năng đó (mục 4.3).

### 3.4 Bridge, Strategy và Adapter

Ba pattern có cùng hình dáng "một object giữ tham chiếu tới interface", khác nhau ở ý định:

| | Bridge | Strategy | Adapter |
|---|---|---|---|
| Thiết kế khi nào | **Từ đầu**, khi biết cả hai chiều sẽ mở rộng | Khi có nhiều cách làm một việc | **Sau đó**, khi phải ghép thứ có sẵn không khớp |
| Phía "giữ tham chiếu" | Là cả một phân cấp, cũng có lớp con | Một context đơn lẻ | Một adapter cho một adaptee |
| Mục tiêu | Hai chiều thay đổi độc lập | Thay thuật toán | Đổi interface |

Trong JDK và hệ sinh thái Java, ngoài JDBC (mục 3.2), `java.util.logging` có `Logger` (abstraction) và `Handler` (implementor: ghi ra console, file, socket); SLF4J tách API log của ứng dụng khỏi phần cài đặt (Logback, Log4j2) theo cùng ý tưởng.

## 4. Sử dụng trong thực tế

### 4.1 Hai phân cấp

Phía implementation: kênh gửi, không biết gì về nghiệp vụ.

```java
public record Message(String title, String body, Map<String, String> params) {}

public interface Channel {
    String name();
    DeliveryResult deliver(Customer to, Message message);
}

@Component
class ZaloChannel implements Channel {
    public String name() { return "zalo"; }
    public DeliveryResult deliver(Customer to, Message m) {
        return zaloClient.sendTemplate(to.zaloId(), templateFor(m), m.params());
    }
}
```

Phía abstraction: loại thông báo, giữ cầu nối tới kênh. Để ý lớp cha nhận `Channel` qua constructor.

```java
public abstract class Notification {
    protected final Channel channel;                          // cầu nối
    protected Notification(Channel channel) { this.channel = channel; }

    public final DeliveryResult send(Customer to) {
        return channel.deliver(to, compose());
    }
    protected abstract Message compose();                     // mỗi loại tự dựng nội dung
}

public class OrderConfirmation extends Notification {
    private final Order order;
    public OrderConfirmation(Channel channel, Order order) { super(channel); this.order = order; }

    @Override protected Message compose() {
        return new Message("Đã nhận đơn " + order.code(),
            "Cảm ơn bạn đã đặt hàng. Tổng tiền: " + order.totalFormatted(),
            Map.of("orderCode", order.code()));
    }
}
```

Ba loại thông báo, ba kênh: sáu class thay vì chín. Thêm kênh Telegram: một class `TelegramChannel`, mọi loại thông báo dùng được ngay.

### 4.2 Đổi kênh lúc chạy khi kênh chính lỗi

Vì kênh là một tham chiếu, có thể chọn lại lúc chạy, ví dụ theo cài đặt của khách và dự phòng khi kênh chính lỗi:

```java
@Service
public class NotificationService {
    private final Map<String, Channel> channels;              // dựng từ List<Channel>

    public void confirmOrder(Order order, Customer customer) {
        for (String channelName : customer.preferredChannels()) {      // ví dụ [zalo, sms]
            DeliveryResult r = new OrderConfirmation(channels.get(channelName), order).send(customer);
            if (r.isSent()) return;
            log.warn("Gửi qua {} thất bại, thử kênh tiếp theo", channelName);
        }
        throw new NotificationFailedException(order.id());
    }
}
```

```flow
title: Kênh chính lỗi, cùng loại thông báo đi qua kênh dự phòng
actors: NotificationService, OrderConfirmation, ZaloChannel, SmsChannel
NotificationService -> OrderConfirmation: new OrderConfirmation(zalo, order).send()
OrderConfirmation -> ZaloChannel: deliver(customer, message)
ZaloChannel --> OrderConfirmation: FAILED: khách chưa kết nối Zalo OA
NotificationService -> OrderConfirmation: new OrderConfirmation(sms, order).send() | Cùng nội dung, đổi cầu nối sang kênh khác.
OrderConfirmation -> SmsChannel: deliver(customer, message)
SmsChannel --> OrderConfirmation: SENT
```

### 4.3 Kênh khai báo khả năng, nội dung tự điều chỉnh

SMS giới hạn 160 ký tự không dấu (70 ký tự nếu có dấu tiếng Việt, theo mã hoá UCS-2), email thì không. Thay vì để mỗi loại thông báo biết giới hạn của mọi kênh, kênh khai báo khả năng của nó, và lớp cha của abstraction điều chỉnh nội dung một lần cho mọi loại:

```java
public interface Channel {
    String name();
    DeliveryResult deliver(Customer to, Message message);
    default int maxBodyLength() { return Integer.MAX_VALUE; }      // mặc định: không giới hạn
    default boolean supportsFormatting() { return true; }
}

@Component
class SmsChannel implements Channel {
    public String name() { return "sms"; }
    public int maxBodyLength() { return 70; }                       // tiếng Việt có dấu: UCS-2
    public boolean supportsFormatting() { return false; }
    public DeliveryResult deliver(Customer to, Message m) { return smsClient.send(to.phone(), m.body()); }
}

public abstract class Notification {
    // ... như mục 4.1
    public final DeliveryResult send(Customer to) {
        Message m = compose();
        if (!channel.supportsFormatting()) m = m.withPlainBody();       // bỏ định dạng
        if (m.body().length() > channel.maxBodyLength()) m = shorten(m); // mỗi loại có thể override shorten
        return channel.deliver(to, m);
    }
    protected Message shorten(Message m) {
        return m.withBody(m.title());                                    // mặc định: chỉ gửi tiêu đề
    }
}
```

Các điểm quyết định:

1. **Khả năng là method `default`** trong interface implementor: kênh mới không khai báo gì thì được coi là không giới hạn, không phải sửa kênh cũ khi thêm khả năng mới.
2. **Việc điều chỉnh nằm ở abstraction**, vì chỉ loại thông báo biết phần nào quan trọng: xác nhận đơn rút gọn còn "Đã nhận đơn SN-5001, tổng 1.250.000đ", khuyến mãi rút gọn còn mã giảm giá.
3. **Kênh không tự cắt nội dung**: cắt ở ký tự thứ 70 có thể làm mất đúng mã đơn hàng.

### 4.4 Test hai phân cấp riêng rẽ

Lợi ích của việc tách hai chiều thể hiện rõ trong test: không cần test M × N tổ hợp.

```java
// Phía abstraction: dùng kênh giả ghi lại message
class OrderConfirmationTest {
    @Test
    void shortensForSms() {
        RecordingChannel sms = new RecordingChannel(70, false);
        new OrderConfirmation(sms, order("SN-5001", 1_250_000)).send(customer());
        assertThat(sms.lastMessage().body()).hasSizeLessThanOrEqualTo(70).contains("SN-5001");
    }
}

// Phía implementor: dùng message cố định, kiểm tra cách gọi API của kênh
class ZaloChannelTest {
    @Test
    void mapsMessageToTemplateParams() {
        ZaloClient client = mock(ZaloClient.class);
        new ZaloChannel(client).deliver(customer(), new Message("t", "b", Map.of("orderCode", "SN-5001")));
        verify(client).sendTemplate(eq("zalo-42"), any(), eq(Map.of("orderCode", "SN-5001")));
    }
}
```

Thêm một test "hợp đồng" nhỏ cho mọi kênh (kênh nào cũng phải chấp nhận một `Message` có độ dài đúng bằng `maxBodyLength()` của chính nó) là đủ để đảm bảo mọi tổ hợp hoạt động, thay vì viết test cho từng cặp loại thông báo và kênh.

## 5. Bẫy thường gặp và sự cố

### 5.1 Implementor biết về nghiệp vụ

- **Triệu chứng:** `ZaloChannel` có `if (message.type == ORDER_CONFIRMATION)` để chọn template.
- **Nguyên nhân:** hai phân cấp không thật sự tách; kiến thức nghiệp vụ rò sang phía nền tảng.
- **Cách sửa:** abstraction truyền đủ dữ liệu (hoặc mã template chung) qua `Message`; implementor chỉ biết cách gửi.

### 5.2 Interface implementor theo kênh đầu tiên

- **Triệu chứng:** `Channel` có method `deliver(String phoneNumber, String smsText)`; thêm Zalo không vừa.
- **Nguyên nhân:** thiết kế cầu nối từ một cài đặt cụ thể.
- **Cách sửa:** thiết kế implementor theo những gì **mọi** kênh cần (`Customer`, `Message`), thử trên giấy với kênh thứ hai.

### 5.3 Bridge khi chỉ có một chiều thay đổi

- **Triệu chứng:** hai phân cấp, nhưng phía abstraction chỉ có một class mãi mãi.
- **Nguyên nhân:** áp Bridge "phòng khi cần".
- **Cách sửa:** một chiều thay đổi thì dùng Strategy (inject `Channel` vào nơi dùng).

:::tip Nhận ra Bridge từ tên class
Tên class ghép hai danh từ theo kiểu "LoạiX + CáchY" (`ConfirmationEmail`, `InvoicePdfS3`) và số class bằng tích các lựa chọn là dấu hiệu rõ nhất của nhu cầu Bridge.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Bridge | Adapter | Strategy | Abstract Factory |
|---|---|---|---|---|
| Ý định | Tách hai chiều thay đổi | Làm khớp interface đã có | Chọn một thuật toán | Tạo họ object khớp nhau |
| Thời điểm | Thiết kế từ đầu | Sau khi đã có hai interface | Bất kỳ | Bất kỳ |
| Số phân cấp | Hai, cùng mở rộng | Một adapter mỗi adaptee | Một | Hai trục: họ và loại |

Về cấu trúc, phía implementor của Bridge trông giống hệt Strategy. Khác biệt là Bridge có **thêm một phân cấp ở phía abstraction**; nếu phía đó chỉ có một class, bạn đang dùng Strategy.

```text
Tên class ghép hai chiều, số class = tích các lựa chọn?   -> Bridge
Chỉ một chiều thay đổi?                                    -> Strategy
Hai interface có sẵn không khớp nhau?                      -> Adapter
```

## 7. Góc phỏng vấn

:::interview "Bridge pattern là gì? Khác Adapter và Strategy thế nào?"
Bridge tách abstraction (làm gì) khỏi implementation (bằng cách nào) thành hai phân cấp, nối bằng một tham chiếu; hai phía mở rộng độc lập, số class tăng theo tổng thay vì tích. Adapter làm khớp hai interface đã có, thường thêm vào sau; Bridge được thiết kế từ đầu. So với Strategy: phía implementor giống Strategy, nhưng Bridge có thêm phân cấp ở phía abstraction. Ví dụ: loại thông báo × kênh gửi; JDBC và driver. Bị trừ điểm: chỉ đọc định nghĩa "decouple abstraction from implementation" mà không có ví dụ hai trục.
:::

:::interview "Bùng nổ lớp con: loại thông báo × kênh gửi. Bridge giải quyết thế nào? JDBC là Bridge theo nghĩa nào?"
Kế thừa hai chiều cần 3 × 3 = 9 class, mỗi chiều mới nhân thêm. Bridge: `Notification` (abstraction, có lớp con cho từng loại) giữ một `Channel` (implementor, có cài đặt cho từng kênh), còn 3 + 3 class, và đổi kênh được lúc chạy. JDBC: code ứng dụng dùng `Connection`, `PreparedStatement`; mỗi driver cài đặt phía còn lại, đổi database không đổi code truy cập dữ liệu.
:::

## Key takeaways

- Bridge tách hai chiều thay đổi thành hai phân cấp nối bằng một tham chiếu; số class tăng theo tổng thay vì tích.
- Abstraction biết "làm gì", implementor biết "bằng cách nào"; không để kiến thức nghiệp vụ rò sang implementor.
- Vì nối bằng composition, có thể đổi implementation lúc chạy, ví dụ chuyển sang kênh dự phòng.
- JDBC, SLF4J là ví dụ quen thuộc: API một phía, driver hay backend phía kia.
- Chỉ một chiều thay đổi thì Strategy là đủ.
