---
id: art-factory-method-pattern
slug: factory-method-pattern
title: "Factory Method: để lớp con quyết định tạo object nào"
summary: "Cách Factory Method tách luồng xử lý chung khỏi lệnh new, phân biệt Factory Method vs Static Factory vs Simple Factory, cách thay bằng Spring Boot 3 DI/@Conditional và bẫy gọi method override trong constructor."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 18
tags: [factory-method, creational, static-factory, simple-factory, inheritance]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-09, q-design-pattern-31]
relatedArticles: [design-patterns-introduction, abstract-factory-pattern, template-method-pattern, singleton-pattern, builder-pattern, flyweight-pattern, iterator-pattern]
---

Khi code nghiệp vụ gọi thẳng `new ZaloChannel(appId, secret, templateId)` ở mười mấy chỗ khác nhau, mỗi lần đối tác đổi tham số khởi tạo là cả codebase đỏ lỗi biên dịch. **Factory Method** chuyển quyền quyết định *"tạo class cụ thể nào"* về một method để lớp con override, giữ cho luồng xử lý chung ở lớp cha đứng yên. Ở buổi phỏng vấn Java, câu này gần như luôn đi kèm bẫy *"Factory Method khác `List.of()` và `SimpleFactory` thế nào?"* và bẫy gọi factory method trong constructor lớp cha.

*(Đã rành Factory Method cổ điển? Bạn có thể lướt nhanh Mục 1–2 rồi xem Mục 3 để phân biệt ba kiểu "factory", cách thay bằng Spring DI/`@ConditionalOnProperty` và Mục 4 cho bẫy khởi tạo.)*

## 1. Bài toán thực tế và bản chất của Factory Method

### 1.1 Nỗi đau trong codebase thực tế

Ở **ShopNow**, mọi thông báo *"đơn hàng đã được đặt"* gửi qua Email, SMS hay Zalo đều đi qua chung một quy trình: dựng nội dung tin nhắn, khởi tạo kênh gửi, gửi đi rồi ghi audit log. Nhưng phiên bản đầu lại nhồi luôn việc khởi tạo kênh vào giữa luồng xử lý — và tồi tệ hơn, lệnh `new ZaloChannel(...)` bị copy rải rác ở 11 file khác nhau:

```java
// TRƯỚC KHI TÁCH: luồng nghiệp vụ dính chặt class cụ thể và chi tiết khởi tạo
@Service
public class OrderNotificationService {
    private final ZaloConfig zaloConfig;
    private final SmtpConfig smtpConfig;

    public void notifyPlaced(Order order, String channelType) {
        NotificationChannel channel;
        if ("ZALO".equals(channelType)) {
            channel = new ZaloChannel(zaloConfig.appId(), zaloConfig.secret());
        } else if ("EMAIL".equals(channelType)) {
            channel = new EmailChannel(smtpConfig.host(), smtpConfig.port());
        } else {
            throw new IllegalArgumentException("Kênh không hỗ trợ: " + channelType);
        }
        channel.send(order.customerId(), "Đơn " + order.id() + " đã được đặt");
        log.info("Đã gửi thông báo đơn {} qua {}", order.id(), channelType);
    }
}
```

Khi Zalo API nâng cấp và yêu cầu truyền thêm `templateId` vào constructor, 11 file cùng vỡ biên dịch. Khi sản phẩm yêu cầu thêm kênh Push Notification trên app di động, bạn phải mở lại hàm trung tâm ra chêm thêm nhánh `else if`, kéo thêm dependency cấu hình vào `OrderNotificationService` và phải dựng lại test cho cả luồng cũ.

### 1.2 Bản chất và mô hình tư duy

**Factory Method** (thuộc nhóm Creational của GoF) giải quyết bài toán bằng cách khai báo một method chuyên tạo object ở lớp cha (**Creator** — như `OrderNotifier`), còn **lớp con** (**Concrete Creator** — như `ZaloOrderNotifier`) sẽ override method đó để quyết định class cụ thể (**Concrete Product** — `ZaloChannel`) được khởi tạo. Lớp cha viết trọn vẹn luồng xử lý chung và chỉ làm việc qua interface **Product** (`NotificationChannel`).

```text
 +-------------------------------+        <<interface>>
 | OrderNotifier (Creator)       |        NotificationChannel
 |-------------------------------|        send(to, message)
 | + notifyPlaced(order) [final] |------>         ^
 | # createChannel() [abstract]  |                |
 +-------------------------------+         +------+------+
        ^                 ^               ZaloChannel   EmailChannel
 ZaloOrderNotifier   EmailOrderNotifier
 createChannel():    createChannel():
   new ZaloChannel     new EmailChannel
```

**Mô hình tư duy:** hãy xem Factory Method là *"Template Method dành riêng cho bước tạo object"*. Lớp cha giữ khung quy trình bất biến; lớp con chỉ điền đúng một ô trống là *"tạo object nào"*.

Trong JDK, ví dụ chuẩn mực nhất là `Collection.iterator()`: vòng lặp `for-each` không cần biết bạn đang duyệt `ArrayList` (mảng) hay `LinkedList` (danh sách liên kết); mỗi lớp collection tự cài đặt factory method `iterator()` trả về một `Iterator` phù hợp với cấu trúc bên trong của nó.

## 2. Factory Method cổ điển: luồng chạy, cài đặt và kiểm thử

### 2.1 Luồng gọi đa hình và cài đặt cho ShopNow

Sơ đồ dưới đây theo dấu lời gọi `notifyPlaced()` khi `CheckoutService` giữ một `ZaloOrderNotifier` dưới kiểu khai báo `OrderNotifier`. Điểm mấu chốt ở bước 2: code của lớp cha gọi ngược xuống bản override của lớp con:

```flow
title: Lớp cha giữ luồng chung, lớp con quyết định tạo kênh nào
actors: CheckoutService, OrderNotifier (cha), ZaloOrderNotifier (con), ZaloChannel
CheckoutService -> OrderNotifier (cha): notifyPlaced(order) | Chỉ biết kiểu trừu tượng OrderNotifier.
OrderNotifier (cha) -> ZaloOrderNotifier (con): createChannel() | Đa hình gọi bản override của lớp con.
ZaloOrderNotifier (con) -> ZaloChannel: new ZaloChannel(appId, secret, tpl) | Chi tiết cấu hình Zalo cô lập tại đây.
ZaloOrderNotifier (con) --> OrderNotifier (cha): NotificationChannel
OrderNotifier (cha) -> ZaloChannel: send(customerId, message) | Lớp cha gọi qua interface, không biết là Zalo.
ZaloChannel --> OrderNotifier (cha): ok
OrderNotifier (cha) -> OrderNotifier (cha): ghi audit log | Bước chung viết đúng một lần.
```

Cài đặt hoàn chỉnh cho lớp cha và lớp con trong Java 21. Để ý `notifyPlaced()` được đánh dấu `final` để lớp con không phá vỡ thứ tự luồng chung:

```java
public interface NotificationChannel {
    void send(long customerId, String message);
}

public abstract class OrderNotifier {
    public final void notifyPlaced(Order order) {
        NotificationChannel channel = createChannel(); // factory method
        channel.send(order.customerId(), "Đơn " + order.id() + " đã được đặt");
        log.info("Đã gửi thông báo đơn {} qua {}", order.id(), channelName());
    }

    protected abstract NotificationChannel createChannel();
    protected abstract String channelName();
}

public class ZaloOrderNotifier extends OrderNotifier {
    private final ZaloConfig config;

    public ZaloOrderNotifier(ZaloConfig config) {
        this.config = config;
    }

    @Override
    protected NotificationChannel createChannel() {
        return new ZaloChannel(config.appId(), config.secret(), config.templateId());
    }

    @Override
    protected String channelName() { return "zalo"; }
}
```

Factory method không bắt buộc phải `abstract`: lớp cha có thể cung cấp sẵn một cài đặt mặc định (ví dụ `protected Writer createWriter(OutputStream out)` trả về `OutputStreamWriter` mã hoá UTF-8), để lớp con chỉ override khi cần hành vi đặc biệt (như ghi thêm BOM cho Excel).

**Lưu ý vận hành thực tế:** Trong ví dụ trên, `createChannel()` được gọi ở *mỗi lần* `notifyPlaced()`. Nếu kênh gửi tốn tài nguyên khi khởi tạo (ví dụ mở HTTP connection pool), lớp con nên tạo một lần và tái sử dụng (hoặc nhận sẵn client qua constructor) thay vì `new` mới liên tục theo từng request.

**Nguyên tắc về kiểu trả về từ JDK:** Các factory API của JDK như `Collection.iterator()`, `List.of(...)`, `Calendar.getInstance()`, `NumberFormat.getCurrencyInstance(locale)` hay `Executors.newFixedThreadPool(n)` luôn trả về **interface** (hoặc kiểu trừu tượng) thay vì class cài đặt thật. Code bên gọi tuyệt đối không ép kiểu về class cụ thể — ví dụ `(ArrayList<String>) List.of("a", "b")` ném `ClassCastException` ngay lập tức — vì nhà cung cấp factory có toàn quyền đổi class ẩn bên dưới giữa các phiên bản Java.

### 2.2 Tận dụng Factory Method làm điểm thay thế trong Unit Test

Một lợi ích thiết thực của Factory Method là test phần luồng chung ở lớp cha cực kỳ gọn bằng cách tạo một lớp con giả chỉ dùng trong test, không chạm mạng hay gửi tin thật:

```java
class OrderNotifierTest {

    static class RecordingChannel implements NotificationChannel {
        final List<String> sent = new ArrayList<>();

        @Override
        public void send(long customerId, String message) {
            sent.add(customerId + ":" + message);
        }
    }

    static class TestNotifier extends OrderNotifier {
        final RecordingChannel channel = new RecordingChannel();

        @Override
        protected NotificationChannel createChannel() { return channel; }

        @Override
        protected String channelName() { return "test"; }
    }

    @Test
    void formatsMessageAndSendsThroughChannel() {
        TestNotifier notifier = new TestNotifier();
        notifier.notifyPlaced(order(5001L, 42L));

        assertThat(notifier.channel.sent)
            .containsExactly("42:Đơn 5001 đã được đặt");
    }
}
```

## 3. Phân biệt 3 kiểu "Factory" và cách làm hiện đại trong Spring Boot 3

Trong dự án thực tế lẫn buổi phỏng vấn, rất nhiều lập trình viên gộp chung ba khái niệm hoàn toàn khác nhau dưới cái tên "Factory".

### 3.1 Static Factory Method và Simple Factory: không phải GoF nhưng dùng mỗi ngày

1. **Static Factory Method** (khuyên dùng ngay ở Item 1 của *Effective Java*): là một method `static` thay cho constructor để tạo object, ví dụ `Integer.valueOf(10)`, `List.of("A", "B")`, `Duration.ofSeconds(30)`. Nó **không thuộc** 23 pattern GoF vì không có lớp con override quyết định class. Bốn ưu điểm lớn của static factory là: **có tên rõ nghĩa**, **không bắt buộc tạo object mới** (như `Integer.valueOf` cache sẵn từ -128 đến 127), **trả về được kiểu con hoặc class ẩn**, và **kiểm tra đầu vào** trước khi tạo. Nhược điểm là class chỉ có constructor `private` thì không kế thừa được.

```java
public final class Money {
    private static final Money ZERO_VND = new Money(0, "VND");
    private final long amount;
    private final String currency;

    private Money(long amount, String currency) {
        this.amount = amount;
        this.currency = currency;
    }

    public static Money of(long amount, String currency) {
        if (amount < 0) {
            throw new IllegalArgumentException("Số tiền không được âm");
        }
        return amount == 0 && "VND".equals(currency)
            ? ZERO_VND
            : new Money(amount, currency);
    }
}
```

2. **Simple Factory**: là một class/method tập trung khối `switch` theo tham số (`ChannelFactory.create("ZALO")`) để gom mọi lệnh `new` về một chỗ. Nó cũng **không thuộc GoF** và vi phạm Open/Closed (thêm loại mới phải sửa `switch`), nhưng lại cực kỳ thực dụng khi số lượng biến thể ít và ổn định. Nếu bạn thay `switch` bằng một **registry** (`Map<String, Supplier<T>>`) để các module tự đăng ký bộ tạo, nhớ kiểm tra trùng key (tránh âm thầm ghi đè) và bảo đảm an toàn đồng thời khi đăng ký/đọc (`ConcurrentHashMap` hoặc đóng băng thành `Map.copyOf` sau startup).

### 3.2 Trong Spring Boot 3: khi DI và `@Conditional` thay gọn Factory Method

Với ứng dụng Spring Boot 3, bạn hiếm khi phải tự dựng hệ phân cấp kế thừa Factory Method cổ điển chỉ để đổi implementation:

- **Trường hợp 1 — Mỗi môi trường chạy đúng 1 kênh theo cấu hình:** dùng `@Configuration` + `@ConditionalOnProperty` (hoặc `FactoryBean<T>` khi quy trình dựng bean phức tạp nhiều bước). `CheckoutService` chỉ inject đúng kiểu trừu tượng:

```java
@Configuration
public class NotifierConfig {

    @Bean
    @ConditionalOnProperty(name = "shopnow.notify.channel", havingValue = "zalo")
    OrderNotifier zaloOrderNotifier(ZaloConfig config) {
        return new ZaloOrderNotifier(config);
    }

    @Bean
    @ConditionalOnProperty(
        name = "shopnow.notify.channel",
        havingValue = "email",
        matchIfMissing = true // mặc định an toàn nếu chưa khai báo key
    )
    OrderNotifier emailOrderNotifier(MailSender mail) {
        return new EmailOrderNotifier(mail);
    }
}
```

Bạn có thể kiểm chứng nhanh cấu hình chọn bean bằng `ApplicationContextRunner` của Spring Boot Test mà không cần khởi động toàn bộ ứng dụng:

```java
class NotifierConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(NotifierConfig.class)
        .withBean(ZaloConfig.class, () -> new ZaloConfig("app", "sec", "tpl"))
        .withBean(MailSender.class, () -> mock(MailSender.class));

    @Test
    void createsZaloNotifierWhenConfigured() {
        runner.withPropertyValues("shopnow.notify.channel=zalo")
            .run(ctx -> assertThat(ctx).hasSingleBean(ZaloOrderNotifier.class));
    }
}
```

- **Trường hợp 2 — Chọn kênh động lúc runtime theo tham số (hoặc gửi nhiều kênh cùng lúc):** thay vì tạo lớp cha/lớp con kế thừa, hãy cho mỗi kênh là một `@Component` cài `NotificationChannel`, rồi inject `List<NotificationChannel>` vào service (dựng `Map<String, NotificationChannel>` bằng `toUnmodifiableMap` nếu chọn theo key, hoặc duyệt cả list nếu gửi đồng thời qua nhiều kênh). Cách dựa trên composition này linh hoạt và ít boilerplate hơn Factory Method cổ điển rất nhiều.

## 4. Bẫy thường gặp và over-engineering

Vì Factory Method cổ điển dựa trên kế thừa, nó kéo theo những cái bẫy tinh vi của vòng đời khởi tạo object trong Java.

### 4.1 Gọi factory method (method có thể override) trong constructor lớp cha

- **Triệu chứng:** Ném `NullPointerException` ngay khi chạy `new ZaloOrderNotifier(config)` dù `config` truyền vào hoàn toàn khác `null`.
- **Nguyên nhân:** Trong Java, constructor lớp cha luôn chạy **trước** thân constructor lớp con. Nếu constructor của `OrderNotifier` gọi `this.channel = createChannel()`, cơ chế đa hình sẽ chạy `createChannel()` của `ZaloOrderNotifier` khi field `this.config` của lớp con **chưa kịp được gán** (vẫn mang giá trị mặc định `null` — kể cả khi khai báo `private final ZaloConfig config;`).

```flow
title: Constructor lớp cha gọi factory method quá sớm
actors: new ZaloOrderNotifier(cfg), OrderNotifier (cha), createChannel() (con)
new ZaloOrderNotifier(cfg) -> OrderNotifier (cha): super() chạy TRƯỚC | Thân constructor lớp con chưa chạy.
OrderNotifier (cha) -> createChannel() (con): this.channel = createChannel() | Đa hình gọi bản override của lớp con.
createChannel() (con) -x OrderNotifier (cha): NullPointerException: config == null | Field config (dù final) vẫn đang là null!
note new ZaloOrderNotifier(cfg): Dòng this.config = cfg chưa bao giờ kịp thực thi
```

- **Cách phát hiện:** Quét mọi constructor có gọi tới method không phải `private`, `final` hay `static` (rule kinh điển trong *Effective Java* và cảnh báo sẵn trên IntelliJ/SonarQube).
- **Cách sửa:** Chỉ gọi `createChannel()` lười tại thời điểm thật sự cần dùng (trong `notifyPlaced()`), hoặc nếu lớp cha bắt buộc phải có `NotificationChannel` ngay lúc khởi tạo thì truyền nó vào qua constructor (chuyển sang composition/DI thay vì Factory Method).

### 4.2 Tạo lớp con chỉ để thay đổi tham số cấu hình

- **Triệu chứng:** Codebase mọc ra `ZaloOrderNotifierProd`, `ZaloOrderNotifierStaging`, `ZaloOrderNotifierUat` — tất cả đều tạo cùng class `ZaloChannel`, chỉ khác mỗi URL và secret key.
- **Nguyên nhân:** Lạm dụng kế thừa cho những thứ vốn là dữ liệu cấu hình.
- **Cách phát hiện:** Nhiều lớp con cùng `new` đúng một Concrete Product, chỉ khác tham số truyền vào constructor.
- **Cách sửa:** Giữ duy nhất một `ZaloOrderNotifier` nhận `ZaloConfig` (`@ConfigurationProperties` record) qua constructor; chỉ tách lớp con khi **class của product** thực sự khác nhau.

### 4.3 Gọi Simple Factory là Factory Method và lạm dụng kế thừa không có luồng chung

- **Triệu chứng:** Một `OrderNotifier` lớp cha chỉ có đúng 1 dòng gọi `createChannel().send(...)`, không có quy trình chung nào, nhưng vẫn ép tạo cây kế thừa cho 5 kênh thông báo; hoặc class `ChannelFactory.create(type)` chứa `switch` dài nhưng tài liệu lại gọi là Factory Method.
- **Nguyên nhân:** Nhầm tên gọi giữa các loại factory và áp dụng Factory Method máy móc mà quên nguyên tắc *composition over inheritance*.
- **Cách phát hiện:** Lớp cha hầu như không có logic chung nào đáng giữ ngoài lời gọi tới product.
- **Cách sửa:** Nếu không có luồng chung đáng kể, bỏ hẳn lớp cha kế thừa — inject trực tiếp `NotificationChannel` (Strategy / Spring DI) sẽ ngắn hơn và dễ test hơn nhiều.

:::pitfall Đừng đẻ thêm lớp con chỉ vì "pattern bảo thế"
Kế thừa là mối liên kết chặt nhất trong OOP. Nếu lớp cha không nắm giữ một quy trình chung thực sự có giá trị (như dựng template, retry, audit log), việc dùng Factory Method chỉ làm nhân đôi số lượng class một cách vô ích — hãy inject thẳng dependency qua constructor.
:::

## 5. Trade-off và khi nào không dùng

Bảng so sánh một lần duy nhất giữa các kỹ thuật tạo object thuộc nhóm "Factory":

| Tiêu chí | Factory Method (GoF) | Simple Factory | Static Factory | Abstract Factory (GoF) | Spring DI (`@Bean` / `List<T>`) |
|---|---|---|---|---|---|
| **Cơ chế** | Kế thừa, lớp con override | `switch` trong 1 method | Method `static` thay `new` | Interface nhiều method, composition | Container khởi tạo & inject |
| **Phạm vi tạo** | 1 loại product | 1 loại theo tham số | 1 class hoặc kiểu con | **Cả 1 họ** product khớp nhau | Mọi bean trong context |
| **Thêm biến thể mới** | Thêm lớp con (tuân thủ OCP) | Sửa `switch` (vi phạm OCP) | Không nhằm mục tiêu này | Thêm concrete factory | Thêm `@Component` / `@Bean` |
| **Cái giá lớn nhất** | Thêm phân cấp kế thừa | Phình `switch` khi nhiều loại | Không kế thừa được nếu `private` | Thêm loại product mới rất đắt | Phụ thuộc Spring container |

**Khi nào KHÔNG nên dùng Factory Method:**
- Chỉ có đúng một loại object cụ thể và chưa có nhu cầu mở rộng.
- Không có quy trình xử lý chung nào ở lớp cha cần bảo vệ; inject trực tiếp object qua constructor (Strategy) sạch hơn nhiều.
- Đang ở ứng dụng Spring Boot và chỉ cần chọn implementation theo cấu hình hoặc theo key runtime (dùng `@ConditionalOnProperty` hoặc inject `List<T>` thành `Map`).

Cây quyết định nhanh:

```text
Value object cần tên rõ, cache, validate?  -> Static factory
Chọn 1 trong vài loại ổn định theo key?    -> Simple factory
Có luồng chung ở cha, khác bước tạo?       -> Factory Method
Cần tạo cả bộ nhiều object phải khớp?      -> Abstract Factory
Spring Boot, chọn cài đặt theo config/key? -> Spring DI / @Conditional
```

## 6. Checklist khi Review PR

Kiểm tra nhanh 5 mục sau mỗi khi gặp code tạo object hoặc factory trong PR:

- **Constructor của lớp cha có gọi method có thể override không?** Nếu có lời gọi `createX()` trong constructor lớp cha, yêu cầu sửa ngay để tránh bug `NullPointerException` với field lớp con.
- **Lớp cha có đánh dấu `final` cho luồng xử lý chung không?** Tránh để lớp con vô tình override luôn quy trình chuẩn.
- **Factory method có tạo lại object đắt tiền (HTTP client, connection pool) ở mỗi request không?** Nếu product stateless và đắt khi khởi tạo, cần cache/tái sử dụng thay vì `new` mỗi lần gọi.
- **Có đang tạo lớp con kế thừa chỉ để đổi config hay khi lớp cha chẳng có logic chung nào không?** Đề xuất chuyển sang `@ConfigurationProperties` hoặc inject `NotificationChannel` qua Spring DI.
- **Code bên gọi có ép kiểu kết quả trả về từ factory sang concrete class không?** Ép kiểu làm mất hoàn toàn lợi ích ẩn cài đặt của factory và dễ nổ `ClassCastException` sau này.

## 7. Góc phỏng vấn

Phỏng vấn Factory Method hiếm khi chỉ dừng ở định nghĩa; interviewer thường xoáy vào việc phân biệt ba kiểu factory và bẫy thứ tự khởi tạo trong Java.

:::interview "Factory Method là gì? Khác static factory method (`List.of`, `Integer.valueOf`) và simple factory thế nào?"
Phân biệt trực diện bằng câu hỏi *"ai quyết định class cụ thể?"*:

1. **Factory Method (GoF):** Dựa trên **kế thừa**. Lớp cha giữ luồng xử lý chung và khai báo method tạo object (ví dụ `createChannel()`), **lớp con override** để quyết định tạo concrete product nào; lớp cha chỉ thao tác qua interface. Ví dụ chuẩn trong JDK là `Collection.iterator()`.
2. **Static Factory Method:** Method `static` thay cho constructor (`Money.of()`, `List.of()`, `Integer.valueOf()`), **không phải** pattern GoF. Lợi ích là có tên rõ nghĩa, có thể tái sử dụng/cache instance, trả về kiểu con ẩn, và validate đầu vào trước khi tạo.
3. **Simple Factory:** Một method nhận tham số và dùng `switch` để chọn `new` class nào (`ChannelFactory.create("ZALO")`). Cũng không thuộc GoF và vi phạm Open/Closed khi thêm loại mới, nhưng gọn khi tập biến thể nhỏ và ổn định.

**Follow-up hay gặp:**
- *"Static factory method có nhược điểm gì so với constructor?"* → Nếu class chỉ để constructor `private`, nó không thể bị kế thừa (`extends`); ngoài ra static factory không nổi bật trong tài liệu API như constructor, nên cộng đồng Java dùng quy ước đặt tên chuẩn (`of`, `valueOf`, `from`, `copyOf`, `getInstance`).
- *"Trong Spring, thành phần nào đóng vai trò factory thay cho bạn?"* → Chính `BeanFactory` / `ApplicationContext` (kèm `@Bean`, `@ConditionalOnProperty`, `FactoryBean<T>`), kết hợp với việc inject `List<T>` để dựng `Map` tra cứu theo key mà không cần kế thừa.

**Bị trừ điểm:** gọi mọi method có tên `create...` là Factory Method, hoặc không phân biệt được cơ chế kế thừa của GoF Factory Method với static factory.
:::

:::interview "Vì sao không nên gọi factory method (hoặc bất kỳ method nào có thể override) trong constructor của lớp cha?"
Trả lời chính xác theo thứ tự khởi tạo object của JVM:

1. **Thứ tự chạy:** Khi gọi `new ZaloOrderNotifier(config)`, JVM cấp phát bộ nhớ và gán mọi field về giá trị mặc định (`null`, `0`, `false`), rồi chạy **constructor lớp cha trước** khi chạy thân constructor lớp con.
2. **Sự cố:** Nếu constructor lớp cha gọi `createChannel()` (method có thể override), đa hình gọi ngay vào bản cài đặt của `ZaloOrderNotifier`. Lúc đó dòng `this.config = config` ở lớp con **chưa chạy**, dẫn tới `NullPointerException` hoặc hành vi sai với giá trị mặc định.
3. **Cách sửa:** Chỉ gọi factory method khi cần dùng (lazy), hoặc chuyển sang truyền dependency qua constructor (composition). Trong constructor chỉ nên gọi method `private`, `final` hoặc `static`.

**Follow-up hay gặp:**
- *"Nếu field `config` ở lớp con được khai báo `final` thì khi constructor lớp cha đang chạy, nó có giá trị gì?"* → Vẫn là **`null`** (với kiểu tham chiếu) hoặc `0`/`false` (với kiểu nguyên thuỷ), trừ hằng số compile-time (`static final` / `final String` gán trực tiếp literal). `final` không làm thân constructor lớp con chạy sớm hơn lớp cha!
- *"Nếu lớp cha bắt buộc cần `NotificationChannel` ngay khi khởi tạo thì thiết kế lại thế nào?"* → Bỏ Factory Method, chuyển sang **composition**: lớp cha nhận thẳng `NotificationChannel` qua constructor `protected OrderNotifier(NotificationChannel channel)` để lớp con hoặc Spring DI truyền vào.

**Bị trừ điểm:** nói Java chạy constructor lớp con trước lớp cha, hoặc tin rằng khai báo field `final` sẽ tránh được `NullPointerException`.
:::

## Key takeaways

- Factory Method (GoF) để lớp cha giữ luồng xử lý chung và gọi method tạo object, còn lớp con override để chọn class cụ thể qua interface product.
- Static factory (List.of, Integer.valueOf) và Simple factory (switch theo tham số) đều không phải Factory Method của GoF dù rất hữu ích hằng ngày.
- Tuyệt đối không gọi factory method (hay bất kỳ method nào có thể override) trong constructor lớp cha vì field của lớp con lúc đó chưa được gán.
- Đừng ép kiểu kết quả trả về từ factory sang concrete class; và nhớ cache/tái sử dụng nếu object tạo ra tốn tài nguyên như HTTP client.
- Trong Spring Boot 3, khi không có luồng chung phức tạp ở lớp cha, ưu tiên dùng DI (@ConditionalOnProperty hoặc inject List<T>) thay cho kế thừa.
