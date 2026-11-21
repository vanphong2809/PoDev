---
id: art-factory-method-pattern
slug: factory-method-pattern
title: "Factory Method: để lớp con quyết định tạo object nào"
summary: "Factory Method giải quyết vấn đề gì, khác static factory và simple factory ra sao, cách lớp cha giữ luồng chung còn lớp con chọn class cụ thể, ví dụ trong JDK, và bẫy gọi factory method trong constructor."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 18
tags: [factory-method, creational, static-factory, simple-factory, inheritance]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-09, q-design-pattern-31]
relatedArticles: [design-patterns-introduction, abstract-factory-pattern, template-method-pattern, singleton-pattern, builder-pattern, flyweight-pattern, iterator-pattern]
---

Khi code nghiệp vụ gọi thẳng `new ZaloChannel(appId, secret, templateId)`, nó vừa phải biết **class cụ thể** vừa phải biết **cách khởi tạo** class đó. Factory Method dời quyết định "tạo object nào" sang một method mà lớp con được quyền định nghĩa lại, để luồng xử lý chung ở lớp cha không phải thay đổi khi có loại object mới. Phỏng vấn thường hỏi Factory Method kèm câu bẫy "nó khác `List.of()` thế nào"; trả lời được điều đó là phân biệt được pattern GoF với một kỹ thuật đặt tên.

## 1. Tổng quan: Factory Method là gì và tại sao cần

Mục này trả lời: vì sao lệnh `new` nằm rải rác là vấn đề, và Factory Method giải quyết nó bằng cách nào.

### 1.1 Vấn đề cần giải quyết

**ShopNow** gửi thông báo "đơn đã được đặt" qua email, SMS và Zalo. Luồng gửi giống nhau: dựng nội dung, chọn kênh, gửi, ghi log. Code ban đầu có một method `notifyPlaced()` với `if (channel.equals("ZALO")) new ZaloChannel(...) else if ...`. Mười một file khác cũng tự tạo kênh bằng `new` với đủ loại tham số cấu hình.

Hệ quả: thêm kênh thông báo trong ứng dụng di động phải sửa method trung tâm và mười một file; đổi cách khởi tạo Zalo (thêm `templateId`) làm vỡ biên dịch ở khắp nơi; luồng gửi chung bị chép đi chép lại kèm các khác biệt nhỏ không ai nhớ.

### 1.2 Factory Method là gì

**Factory Method** là pattern trong đó lớp cha khai báo một method tạo object (thường là `abstract` hoặc có cài đặt mặc định), và **lớp con override method đó để quyết định class cụ thể** được tạo. Lớp cha viết luồng xử lý chung và gọi factory method ở bước cần object, mà không biết object đó thuộc class nào.

Hình dung một chuỗi cửa hàng bánh mì: quy trình phục vụ (nhận đơn, đóng gói, thu tiền) là của cả chuỗi, còn "làm ổ bánh" thì mỗi chi nhánh làm theo công thức vùng miền của mình. Phép so sánh dừng ở chỗ: trong code, chi nhánh mới (lớp con) chỉ cần viết đúng phần "làm ổ bánh", không phải chép lại quy trình phục vụ.

```text
 OrderNotifier (lớp cha)
   notifyPlaced(order):  luồng chung
       channel = createChannel()     <- factory method
       channel.send(...)
          ^
   EmailOrderNotifier | ZaloOrderNotifier   (lớp con chọn class kênh)
```

### 1.3 Dùng để làm gì

- Framework hoặc lớp cha có luồng cố định nhưng cần object khác nhau ở một bước: kênh gửi, bộ đọc file, kết nối.
- Giấu class cụ thể khỏi client: client chỉ làm việc với interface `NotificationChannel`.
- Ví dụ trong JDK: `Collection.iterator()` (mỗi loại collection tạo iterator riêng), `URLStreamHandler.openConnection()`.

### 1.4 Vì sao chọn Factory Method (và khi nào không)

| Cách tạo | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `new` trực tiếp ở nơi dùng | Rõ ràng | Nơi dùng phụ thuộc class cụ thể và cấu hình | Object đơn giản, một loại |
| Simple factory (`switch` theo tham số) | Gom cách tạo vào một chỗ | Thêm loại mới phải sửa factory | Ít loại, ổn định |
| **Factory Method** | Lớp con mở rộng cách tạo, luồng chung không đổi | Phải tạo lớp con chỉ để đổi cách tạo | Có luồng chung ở lớp cha, nhiều biến thể |
| Static factory method | Có tên, cache được, kiểm tra đầu vào | Không phải để lớp con mở rộng | Value object, cách tạo có ý nghĩa nghiệp vụ |
| DI container (Spring) | Container chọn và tạo, inject vào | Cần container | Ứng dụng Spring |

**Khi nào không nên dùng:**

- Chỉ có một loại object: factory method chỉ thêm một tầng gián tiếp.
- Không có luồng chung đáng giữ ở lớp cha: Strategy (inject object vào) gọn hơn kế thừa.
- Trong Spring, khi chỉ cần "chọn cài đặt theo cấu hình": inject `List<T>` hoặc dùng `@Conditional`.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ, và ba khái niệm hay bị gộp: Factory Method, static factory, simple factory.
- **Mục 3**: cấu trúc và luồng gọi (có sơ đồ động).
- **Mục 4**: cài đặt cho thông báo của ShopNow; static factory cho value object.
- **Mục 5–6**: bẫy (gọi factory method trong constructor) và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn cài được Factory Method, phân biệt nó với static factory, và tránh được bẫy khởi tạo.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các vai trò của pattern và các khái niệm gần nó.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Product** | Interface của object được tạo | `NotificationChannel` |
| **Concrete product** | Class cụ thể cài đặt product | `ZaloChannel`, `EmailChannel` |
| **Creator** | Lớp cha khai báo factory method và chứa luồng chung | `OrderNotifier` |
| **Concrete creator** | Lớp con override factory method | `ZaloOrderNotifier` |
| **Factory method** | Method tạo product, lớp con định nghĩa lại | `createChannel()` |
| **Static factory method** | Method `static` thay cho constructor; **không phải** pattern GoF | `Money.of(30_000, "VND")` |
| **Simple factory** | Một method chọn class theo tham số, thường bằng `switch`; không thuộc GoF | `ChannelFactory.create("ZALO")` |

**Mô hình tư duy:** Factory Method là "Template Method dành cho việc tạo object": lớp cha giữ khung, lớp con điền đúng một bước là bước tạo.

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc của pattern và theo dõi một lời gọi từ đầu tới cuối.

### 3.1 Cấu trúc

```text
 +-------------------------------+        <<interface>>
 | OrderNotifier (creator)       |        NotificationChannel
 |-------------------------------|        send(to, message)
 | + notifyPlaced(order) [final] |------>         ^
 | # createChannel() [abstract]  |                |
 +-------------------------------+         +------+------+
        ^                 ^               ZaloChannel   EmailChannel
 ZaloOrderNotifier   EmailOrderNotifier
 createChannel():    createChannel():
   new ZaloChannel     new EmailChannel
```

1. `NotificationChannel` là product; client chỉ biết interface này.
2. `OrderNotifier` viết luồng `notifyPlaced()` và gọi `createChannel()` ở bước cần kênh.
3. Mỗi lớp con override `createChannel()` để tạo kênh của mình, với cấu hình của mình.

### 3.2 Một lời gọi đi qua Factory Method

Sơ đồ dưới đây theo lời gọi `notifyPlaced()` trên một `ZaloOrderNotifier`. Để ý bước 2: code của lớp cha gọi xuống method của lớp con.

```flow
title: Lớp cha giữ luồng, lớp con quyết định tạo kênh nào
actors: CheckoutService, OrderNotifier (lớp cha), ZaloOrderNotifier (lớp con), ZaloChannel
CheckoutService -> OrderNotifier (lớp cha): notifyPlaced(order) | CheckoutService chỉ biết kiểu OrderNotifier.
OrderNotifier (lớp cha) -> ZaloOrderNotifier (lớp con): createChannel() | Đa hình: JVM gọi bản override của lớp con thật.
ZaloOrderNotifier (lớp con) -> ZaloChannel: new ZaloChannel(appId, secret, template) | Chi tiết khởi tạo Zalo chỉ nằm ở đây.
ZaloOrderNotifier (lớp con) --> OrderNotifier (lớp cha): NotificationChannel
OrderNotifier (lớp cha) -> ZaloChannel: send(customerId, "Đơn đã được đặt") | Lớp cha dùng kênh qua interface, không biết đó là Zalo.
ZaloChannel --> OrderNotifier (lớp cha): đã gửi
OrderNotifier (lớp cha) -> OrderNotifier (lớp cha): ghi log gửi thông báo | Bước chung của mọi kênh, viết một lần.
```

### 3.3 Factory Method trong JDK: `Collection.iterator()`

`Collection` khai báo `iterator()`; mỗi class cài đặt tạo một iterator phù hợp với cấu trúc dữ liệu của nó. Vòng `for-each` (client) không biết đang duyệt mảng hay danh sách liên kết:

```flow
title: for-each gọi factory method iterator()
actors: Vòng for-each, List (kiểu khai báo), ArrayList, Iterator của ArrayList
Vòng for-each -> List (kiểu khai báo): iterator() | Compiler dịch for-each thành lời gọi iterator().
List (kiểu khai báo) -> ArrayList: iterator() | Đa hình: object thật là ArrayList.
ArrayList -> Iterator của ArrayList: new Itr() | ArrayList tạo iterator biết duyệt theo chỉ số mảng.
ArrayList --> Vòng for-each: Iterator
Vòng for-each -> Iterator của ArrayList: hasNext() / next() | Client duyệt qua interface Iterator, không biết class cụ thể.
```

Nếu đổi `ArrayList` thành `LinkedList`, vòng `for-each` không đổi một chữ; chỉ factory method của `LinkedList` tạo iterator khác.

### 3.4 Factory Method, Simple Factory và Static Factory: phân biệt cơ chế

Ba khái niệm hay bị gọi chung là "factory" khác nhau ở **ai quyết định class cụ thể** và **quyết định lúc nào**:

| | Factory Method (GoF) | Simple Factory | Static Factory |
|---|---|---|---|
| Hình dạng | Method `abstract`/có thể override ở lớp cha | Một class có method `create(type)` chứa `switch` | Method `static` thay constructor (`Money.of`) |
| Ai quyết định | **Lớp con** (qua đa hình) | Logic bên trong factory | Chính class đó |
| Quyết định lúc | Lúc chọn lớp con (thường lúc cấu hình) | Mỗi lần gọi, theo tham số | Mỗi lần gọi |
| Thêm loại mới | Thêm lớp con, không sửa code cũ | Sửa `switch` trong factory | Thường không áp dụng |
| Dựa trên | Kế thừa | Điều kiện | Ẩn constructor |

Simple Factory không nằm trong 23 pattern của GoF nhưng rất phổ biến; nó vi phạm Open/Closed (thêm loại là sửa `switch`) nhưng tập trung mọi `new` vào một chỗ, thường đã đủ tốt. Trong ứng dụng Spring, container đóng vai factory mạnh hơn cả ba: nó tạo object, tiêm phụ thuộc, và chọn cài đặt theo cấu hình (mục 4.4).

### 3.5 Factory method trong JDK và hệ quả với kiểu trả về

Factory method xuất hiện ở nhiều API JDK, và đặc điểm chung là **kiểu trả về là interface**, còn class thật là chi tiết ẩn:

- `Collection.iterator()` (mục 3.3), `List.of(...)` trả về các class nội bộ khác nhau tuỳ số phần tử (bài Collections bên trong, mục collection bất biến).
- `Calendar.getInstance()` trả `GregorianCalendar` hoặc lịch khác tuỳ locale.
- `NumberFormat.getCurrencyInstance(locale)`, `Executors.newFixedThreadPool(n)` (trả `ThreadPoolExecutor` dưới kiểu `ExecutorService`).
- `HttpClient.newBuilder()...build()` (Java 11): client thật là class nội bộ của JDK.

Hệ quả: code gọi **không được** ép kiểu kết quả về class cụ thể (`(ArrayList) List.of(...)` ném `ClassCastException`) hay dựa vào hành vi chỉ có ở class đó, vì nhà cung cấp factory được phép đổi class thật giữa các phiên bản. Đây chính là lợi ích của pattern nhìn từ phía nhà cung cấp: tự do đổi cài đặt mà không phá client.

## 4. Sử dụng trong thực tế

Mục này cài Factory Method cho thông báo của ShopNow, rồi so với static factory.

### 4.1 Lớp cha và lớp con

Lớp cha giữ luồng chung. Để ý `notifyPlaced()` là `final`: lớp con không được phá luồng, chỉ được đổi cách tạo kênh.

```java
public interface NotificationChannel {
    void send(long customerId, String message);
}

public abstract class OrderNotifier {
    public final void notifyPlaced(Order order) {
        NotificationChannel channel = createChannel();          // factory method
        channel.send(order.customerId(), "Đơn " + order.id() + " đã được đặt");
        log.info("Đã gửi thông báo đơn {} qua {}", order.id(), channelName());
    }

    protected abstract NotificationChannel createChannel();
    protected abstract String channelName();
}
```

Lớp con chỉ viết phần riêng:

```java
public class ZaloOrderNotifier extends OrderNotifier {
    private final ZaloConfig config;
    public ZaloOrderNotifier(ZaloConfig config) { this.config = config; }

    @Override protected NotificationChannel createChannel() {
        return new ZaloChannel(config.appId(), config.secret(), config.templateId());
    }
    @Override protected String channelName() { return "zalo"; }
}
```

Mười một file từng gọi `new ZaloChannel(...)` giờ nhận một `OrderNotifier`. Đổi cách khởi tạo Zalo chỉ sửa `ZaloOrderNotifier`; thêm kênh mới là thêm một lớp con.

### 4.2 Factory method có cài đặt mặc định

Factory method không bắt buộc phải `abstract`. Lớp cha có thể tạo một kênh mặc định, lớp con chỉ override khi cần:

```java
public abstract class ReportExporter {
    public final void export(List<Order> orders, OutputStream out) throws IOException {
        try (Writer writer = createWriter(out)) {               // factory method có mặc định
            writeRows(orders, writer);
        }
    }
    protected Writer createWriter(OutputStream out) {
        return new OutputStreamWriter(out, StandardCharsets.UTF_8);
    }
    protected abstract void writeRows(List<Order> orders, Writer writer) throws IOException;
}
```

Một exporter cần ghi kèm BOM cho Excel chỉ override `createWriter()`. Đây cũng là ví dụ cho thấy Factory Method hay được gọi **bên trong** một Template Method.

### 4.3 Static factory: không phải Factory Method, nhưng dùng nhiều hơn

Static factory thay constructor bằng một method `static` có tên. Để ý constructor `private` và việc dùng lại instance có sẵn.

```java
public final class Money {
    private static final Money ZERO_VND = new Money(0, "VND");
    private final long amount; private final String currency;

    private Money(long amount, String currency) { this.amount = amount; this.currency = currency; }

    public static Money of(long amount, String currency) {
        if (amount < 0) throw new IllegalArgumentException("amount < 0");
        return amount == 0 && "VND".equals(currency) ? ZERO_VND : new Money(amount, currency);
    }
}
```

Không có lớp con nào quyết định gì ở đây; lợi ích là **tên** (`of`, `valueOf`, `copyOf`), **kiểm tra đầu vào**, và **không bắt buộc tạo mới**. JDK dùng rất nhiều: `List.of()`, `Integer.valueOf()`, `Duration.ofSeconds()`.

### 4.4 Trong Spring: chọn lớp con bằng cấu hình

Ở mục 4.1, ai đó vẫn phải quyết định dùng `ZaloOrderNotifier` hay `EmailOrderNotifier`. Trong ứng dụng Spring, quyết định đó chuyển sang cấu hình, và mỗi lớp con là một bean có điều kiện:

```java
@Configuration
public class NotifierConfig {

    @Bean
    @ConditionalOnProperty(name = "shopnow.notify.channel", havingValue = "zalo")
    OrderNotifier zaloOrderNotifier(ZaloConfig config) {
        return new ZaloOrderNotifier(config);
    }

    @Bean
    @ConditionalOnProperty(name = "shopnow.notify.channel", havingValue = "email", matchIfMissing = true)
    OrderNotifier emailOrderNotifier(MailSender mail) {
        return new EmailOrderNotifier(mail);                  // mặc định khi không cấu hình
    }
}

@Service
public class CheckoutService {
    private final OrderNotifier notifier;                     // chỉ biết lớp cha
    public CheckoutService(OrderNotifier notifier) { this.notifier = notifier; }
}
```

Các điểm quyết định:

1. **Đúng một bean `OrderNotifier`** tồn tại ở mỗi môi trường, nên `CheckoutService` không cần `@Qualifier`.
2. **`matchIfMissing = true`** cho email làm mặc định an toàn: thiếu cấu hình không làm ứng dụng khởi động thất bại. Ngược lại, nếu kênh **bắt buộc** phải được chọn rõ ràng ở production, bỏ `matchIfMissing` để thiếu cấu hình là lỗi khởi động.
3. **Kiểm chứng** bằng `ApplicationContextRunner` (bài IoC và DI, mục test cấu hình): với `shopnow.notify.channel=zalo`, context có đúng một bean và bean đó là `ZaloOrderNotifier`.

Khi cần **nhiều** kênh cùng lúc (gửi cả Zalo lẫn email), Factory Method không còn hợp: chuyển sang danh sách `List<NotificationChannel>` và gửi qua tất cả, gần với Observer hoặc Composite hơn.

### 4.5 Tách việc tạo khỏi việc dùng để test

Lớp cha ở mục 4.1 tạo kênh thật bên trong `createChannel()`, nên test `notifyPlaced()` dễ gửi tin nhắn thật. Factory method cũng chính là **điểm thay thế** cho test: một lớp con chỉ dùng trong test trả về kênh giả.

```java
class OrderNotifierTest {

    static class RecordingChannel implements NotificationChannel {
        final List<String> sent = new ArrayList<>();
        public void send(long customerId, String message) { sent.add(customerId + ":" + message); }
    }

    static class TestNotifier extends OrderNotifier {
        final RecordingChannel channel = new RecordingChannel();
        @Override protected NotificationChannel createChannel() { return channel; }   // kênh giả
        @Override protected String channelName() { return "test"; }
    }

    @Test
    void sendsOneMessageWithOrderId() {
        TestNotifier notifier = new TestNotifier();
        notifier.notifyPlaced(order(5001, 42));
        assertThat(notifier.channel.sent).containsExactly("42:Đơn 5001 đã được đặt");
    }
}
```

Test kiểm tra phần **chung** của lớp cha (nội dung tin, số lần gửi) mà không chạm tới Zalo hay email. Phần riêng của từng lớp con (`ZaloOrderNotifier` tạo `ZaloChannel` với đúng `appId`, `templateId`) được test riêng, cũng không gửi gì thật: chỉ khẳng định object kênh được tạo với đúng cấu hình.

Một lưu ý thiết kế từ chính test này: `createChannel()` được gọi ở **mỗi** lần `notifyPlaced()`, nên mỗi thông báo tạo một kênh mới. Nếu kênh tốn kém khi tạo (mở kết nối HTTP), lớp con nên tạo một lần và giữ lại (trong constructor hoặc tạo lười có đồng bộ), hoặc lớp cha nên gọi factory method một lần rồi lưu kết quả.

## 5. Bẫy thường gặp và sự cố

Factory Method dựa trên kế thừa, nên mang theo các bẫy của kế thừa.

### 5.1 Gọi factory method trong constructor của lớp cha

- **Triệu chứng:** `NullPointerException` khi tạo `ZaloOrderNotifier`, dù `config` được truyền đúng.
- **Nguyên nhân:** constructor lớp cha gọi `createChannel()` để tạo kênh sẵn. Lúc đó constructor lớp con **chưa chạy**, nên field `config` của lớp con vẫn là `null`.

```flow
title: Constructor lớp cha gọi factory method quá sớm
actors: new ZaloOrderNotifier(config), Constructor lớp cha, createChannel() của lớp con
new ZaloOrderNotifier(config) -> Constructor lớp cha: super() chạy TRƯỚC | Java luôn chạy constructor lớp cha trước thân constructor lớp con.
Constructor lớp cha -> createChannel() của lớp con: this.channel = createChannel() | Đa hình vẫn hoạt động: gọi bản override của lớp con.
createChannel() của lớp con -x Constructor lớp cha: NullPointerException: config == null | Field config của lớp con chưa được gán.
note new ZaloOrderNotifier(config): this.config = config chưa kịp chạy
```

- **Cách phát hiện:** constructor gọi method không `private`, không `final`, không `static`.
- **Cách sửa:** gọi factory method **lười**, ở nơi cần dùng (như mục 4.1), không gọi trong constructor.

### 5.2 Lớp con chỉ để đổi một tham số

- **Triệu chứng:** `ZaloOrderNotifierProd`, `ZaloOrderNotifierStaging`... chỉ khác nhau một giá trị cấu hình.
- **Nguyên nhân:** dùng kế thừa cho thứ nên là cấu hình.
- **Cách sửa:** truyền cấu hình qua constructor; chỉ tạo lớp con khi **class** của product khác nhau.

### 5.3 Simple factory gọi là Factory Method

- **Triệu chứng:** `ChannelFactory.create(type)` với `switch` lớn, thêm kênh mới phải sửa nó, nhưng tài liệu ghi "dùng Factory Method".
- **Nguyên nhân:** gọi mọi thứ có chữ "factory" là Factory Method.
- **Cách sửa:** gọi đúng tên; nếu cần mở rộng không sửa code cũ, chuyển sang Factory Method thật hoặc Strategy qua DI (`List<NotificationChannel>` tra theo key).

:::pitfall Tạo lớp con chỉ vì "pattern bảo thế"
Nếu luồng chung chỉ có một dòng, Factory Method là thừa: inject thẳng `NotificationChannel` vào nơi dùng (Strategy) ngắn hơn và test dễ hơn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Factory Method | Simple factory | Static factory | Abstract Factory |
|---|---|---|---|---|
| Thuộc GoF | Có | Không | Không | Có |
| Cơ chế | Kế thừa, lớp con override | `switch` trong một method | Method `static` thay constructor | Interface nhiều method, client giữ factory |
| Tạo | Một loại product | Một loại, chọn theo tham số | Một class (hoặc kiểu con) | Một họ product |
| Thêm biến thể | Thêm lớp con | Sửa factory | — | Thêm concrete factory |

```text
Có luồng chung ở lớp cha, chỉ khác bước tạo object?  -> Factory Method
Chọn class theo tham số, ít loại, ổn định?          -> simple factory
Cần tên rõ ràng, cache, kiểm tra cho value object?   -> static factory
Cần tạo cả một bộ object phải khớp nhau?             -> Abstract Factory
Ứng dụng Spring, chọn cài đặt theo cấu hình?         -> DI (List<T>, @Conditional)
```

## 7. Góc phỏng vấn

Hai câu hỏi hay gặp nhất là định nghĩa và phân biệt.

:::interview "Factory Method là gì? Khác static factory method và simple factory thế nào?"
Factory Method (GoF): lớp cha khai báo method tạo object, lớp con override để quyết định class cụ thể; lớp cha giữ luồng chung và chỉ làm việc qua interface. Ví dụ `Collection.iterator()`. Static factory: method `static` thay constructor (`List.of`, `Integer.valueOf`), lợi ích là tên, cache, kiểm tra; không có lớp con nào quyết định. Simple factory: một method `switch` theo tham số, thêm loại phải sửa nó. Bị trừ điểm: gọi mọi method "create" là Factory Method.
:::

:::interview "Vì sao không nên gọi factory method trong constructor của lớp cha?"
Java chạy constructor lớp cha trước thân constructor lớp con. Nếu lớp cha gọi một method có thể override, bản override của lớp con chạy khi field của lớp con chưa được gán, gây `NullPointerException` hoặc dùng giá trị mặc định sai. Sửa: gọi factory method khi cần dùng, hoặc chỉ gọi method `private`/`final` trong constructor. Điểm cộng: nói đây là quy tắc chung của kế thừa, không riêng Factory Method.
:::

## Key takeaways

- Factory Method: lớp cha giữ luồng chung và gọi method tạo object, lớp con override để chọn class cụ thể.
- Client chỉ làm việc qua interface product; thêm biến thể là thêm lớp con, luồng chung không đổi.
- Static factory (List.of, valueOf) và simple factory không phải Factory Method của GoF.
- Không gọi factory method trong constructor lớp cha: field của lớp con chưa được gán.
- Không có luồng chung đáng giữ thì inject object vào (Strategy) gọn hơn kế thừa.
