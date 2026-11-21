---
id: art-creational-patterns-basics
slug: creational-patterns-basics
title: "Creational pattern cơ bản: Singleton, Factory Method và Builder"
summary: "Vì sao không nên rải lệnh new khắp nơi, cách viết Singleton thread-safe và khi nào để Spring lo, Factory Method khác static factory ra sao, Builder thay constructor nhiều tham số thế nào."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 17
tags: [creational, singleton, factory-method, static-factory, builder, lombok]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-01, q-design-pattern-09, q-design-pattern-10]
relatedArticles: [design-patterns-introduction, behavioral-patterns-basics, creational-patterns-in-depth]
---

Lệnh `new` trông vô hại, nhưng khi nó nằm rải rác ở hàng chục chỗ với những constructor 8 tham số, mỗi lần đổi cách tạo object là một lần sửa cả codebase. Ba creational pattern hay gặp nhất (Singleton, Factory Method, Builder) trả lời ba câu hỏi khác nhau về việc tạo object. Phỏng vấn Junior gần như luôn có "viết Singleton thread-safe" hoặc "Builder dùng để làm gì"; câu trả lời tốt phải nói được khi nào **không** cần tự viết chúng trong ứng dụng Spring.

## 1. Tổng quan: creational pattern là gì và tại sao cần

Mục này trả lời: việc tạo object gây ra vấn đề gì, và ba pattern trong bài giải quyết từng vấn đề ra sao.

### 1.1 Vấn đề cần giải quyết

Module đặt hàng của **ShopNow** gặp ba sự cố trong một tháng:

- **Tạo trùng object đắt tiền.** Class `ShippingRateTable` đọc bảng giá vận chuyển 20.000 dòng từ file khi khởi tạo. Năm chỗ trong code gọi `new ShippingRateTable()`, nên bảng bị đọc năm lần và chiếm bộ nhớ gấp năm.
- **Nơi dùng phải biết quá nhiều.** Để gửi thông báo, code gọi `new ZaloNotifier(appId, secret, templateId, 3000)`. Khi đổi cách khởi tạo Zalo, đội phải sửa 11 file.
- **Truyền nhầm tham số.** Constructor `new Order(customerId, items, 30_000, 50_000, "VND", null, false, ...)` có hai tham số `long` cạnh nhau là phí vận chuyển và giảm giá. Một lập trình viên đảo thứ tự, compiler không báo lỗi, khách được giảm 30.000 thay vì 50.000.

Cả ba đều xoay quanh một chuyện: **cách tạo object** bị trộn vào **nơi dùng object**.

### 1.2 Creational pattern là gì

**Creational pattern** là nhóm pattern tách việc *tạo object* khỏi việc *dùng object*, để nơi dùng không phải biết tạo bao nhiêu cái, tạo class nào, và tạo theo thứ tự ra sao.

Hình dung một quán cà phê. Khách gọi "một ly bạc xỉu ít đá" ở quầy; khách không vào bếp, không biết dùng máy pha nào, cũng không cần biết quán chỉ có **một** máy xay. Quầy chính là chỗ "tạo object": khách (code dùng) chỉ nói mình cần gì. Phép so sánh dừng ở chỗ: trong code, "quầy" có thể đổi cách pha mà không cần báo cho khách.

Ba pattern trong bài, mỗi cái trả lời một câu hỏi:

```text
 Singleton      : chỉ được có MỘT instance? (bảng giá vận chuyển)
 Factory Method : tạo class NÀO? ai quyết định? (loại thông báo)
 Builder        : tạo object nhiều tham số THẾ NÀO cho đúng? (Order)
```

### 1.3 Dùng để làm gì

- **Singleton**: đối tượng dùng chung, đắt để tạo (cấu hình, bảng tra cứu, connection pool).
- **Factory Method / static factory**: giấu class cụ thể, đặt tên cho cách tạo (`Money.of(...)`, `List.of(...)`), trả về object có sẵn thay vì tạo mới.
- **Builder**: object nhiều trường, nhiều trường tuỳ chọn, cần kiểm tra hợp lệ trước khi tạo (`Order`, request gọi API ngoài, `HttpClient`).
- Thực tế trong JDK: `Runtime.getRuntime()` (singleton), `Integer.valueOf()` và `List.of()` (static factory), `StringBuilder` và `HttpClient.newBuilder()` (builder).

### 1.4 Vì sao chọn các pattern này (và khi nào không)

| Cách tạo | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `new` trực tiếp | Đơn giản, rõ ràng | Nơi dùng phụ thuộc class cụ thể và thứ tự tham số | Object nhỏ, ít tham số (DTO, `record`) |
| Static factory method | Có tên, có thể cache, trả kiểu con | Không kế thừa được nếu constructor `private` | Value object, cách tạo có ý nghĩa nghiệp vụ |
| Builder | Đọc rõ, tham số tuỳ chọn, kiểm tra một chỗ | Thêm một class | Từ khoảng 4 tham số, nhiều tham số tuỳ chọn |
| Singleton tự viết | Một instance, truy cập toàn cục | Trạng thái toàn cục, khó test | Thư viện không dùng DI container |
| Spring bean (scope singleton) | Một instance, inject được, dễ test | Cần container | Hầu hết ứng dụng Spring |

**Khi nào không nên dùng:**

- Trong ứng dụng Spring, **không tự viết Singleton** cho service hay repository: để container quản lý bean.
- Không viết Builder cho object 2–3 tham số, hoặc cho `record` đơn giản: constructor đã đủ rõ.
- Không bọc một lệnh `new` duy nhất trong factory "cho đủ bộ" khi không có biến thể nào.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ (lazy init, thread-safe, static factory, telescoping constructor...).
- **Mục 3**: cách từng pattern hoạt động và vì sao Singleton dễ sai khi có nhiều thread.
- **Mục 4**: cài đặt cho bảng giá vận chuyển, thông báo và đơn hàng của ShopNow.
- **Mục 5–6**: các bẫy hay gặp (kể cả với Lombok `@Builder`) và cách chọn pattern.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn viết được Singleton thread-safe, phân biệt Factory Method với static factory, và biết khi nào cần Builder.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong cơ chế và code của bài.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Singleton** | Class bảo đảm chỉ có một instance và cung cấp một điểm truy cập chung | `ShippingRateTable.getInstance()` |
| **Eager init** | Tạo instance ngay khi class được nạp | `static final INSTANCE = new ...` |
| **Lazy init** | Chỉ tạo khi có người dùng lần đầu | Tạo bảng giá ở lần gọi `getInstance()` đầu tiên |
| **Thread-safe** | Chạy đúng khi nhiều thread gọi cùng lúc | Hai request đồng thời không tạo ra hai bảng giá |
| **Factory Method** (GoF) | Lớp cha khai báo method tạo object, lớp con quyết định tạo class nào | `createChannel()` trong `OrderNotifier` |
| **Static factory method** | Method `static` trả về instance, thay cho constructor | `Money.of(30_000, "VND")` |
| **Simple factory** | Một class có method chọn class cần tạo theo tham số (không thuộc GoF) | `NotifierFactory.create("ZALO")` |
| **Builder** | Object trung gian gom tham số từng bước rồi tạo object đích | `Order.builder().customerId(7)...build()` |
| **Telescoping constructor** | Chuỗi constructor thêm dần tham số, khó đọc và dễ truyền nhầm | `Order(a, b)`, `Order(a, b, c)`, `Order(a, b, c, d)`... |
| **Immutable object** | Object không đổi được trạng thái sau khi tạo | `Order` không có setter |

**Mô hình tư duy:** creational pattern dời quyết định "tạo cái gì, bao nhiêu, thế nào" về **một chỗ duy nhất**. Khi quyết định đó thay đổi, bạn chỉ sửa chỗ đó.

## 3. Cơ chế hoạt động

Mục này mô tả từng pattern ở mức cấu trúc, trước khi sang code ở mục 4.

### 3.1 Singleton và vấn đề nhiều thread

Singleton có ba thành phần: constructor `private` (bên ngoài không gọi `new` được), một field `static` giữ instance, và một method `static` trả về instance đó.

Cách lazy "ngây thơ" là kiểm tra `if (instance == null)` rồi tạo. Với nhiều thread, hai thread có thể cùng thấy `null`:

```flow
title: Hai thread cùng tạo Singleton khi lazy init không đồng bộ
actors: Thread A, ShippingRateTable, Thread B
Thread A -> ShippingRateTable: getInstance() | Request thứ nhất cần bảng giá.
ShippingRateTable --> Thread A: instance == null? đúng | A thấy chưa có instance và chuẩn bị tạo.
Thread B -> ShippingRateTable: getInstance() | Request thứ hai tới trước khi A tạo xong.
ShippingRateTable --> Thread B: instance == null? đúng | B cũng thấy null vì A chưa gán xong.
Thread A -> ShippingRateTable: instance = new ShippingRateTable() | A đọc file 20.000 dòng rồi gán instance.
Thread B -> ShippingRateTable: instance = new ShippingRateTable() | B đọc file lần nữa và ghi đè instance của A.
note: Hai instance tồn tại; A và B giữ hai bảng giá khác nhau
```

Có ba cách an toàn trong Java:

1. **Eager init**: tạo ngay trong field `static final`. JVM bảo đảm class chỉ được khởi tạo một lần, kể cả khi nhiều thread cùng chạm vào.
2. **Holder idiom** (initialization-on-demand holder): đặt instance trong một class lồng `static`. Class lồng chỉ được nạp khi `getInstance()` gọi tới nó lần đầu, nên vừa lazy vừa thread-safe nhờ chính cơ chế khởi tạo class của JVM, không cần khoá.
3. **`enum` có một phần tử**: JVM bảo đảm một instance; reflection và serialization cũng không tạo thêm được. Sách *Effective Java* khuyên dùng cách này khi cần Singleton thuần Java.

Còn một cách nữa là **double-checked locking**, nhưng nó chỉ đúng khi field được khai báo `volatile`; lý do nằm ở [Java Memory Model](java-memory-model).

### 3.2 Factory Method, static factory và simple factory

Ba khái niệm này hay bị gộp làm một, nhưng khác nhau:

```text
 Factory Method (GoF)              Static factory method
 +-------------------+             +---------------------+
 | OrderNotifier     |             | Money               |
 | notify(order)     |             | static of(amount)   |
 | createChannel()   |<- abstract  | private Money(...)  |
 +-------------------+             +---------------------+
     ^          ^                  Không cần kế thừa; một method
     |          |                  static thay cho constructor.
 +--------+ +----------+
 | Email  | | Zalo     |           Simple factory
 | Notif. | | Notifier |           NotifierFactory.create("ZALO")
 +--------+ +----------+           -> switch theo tham số, trả về
 lớp con quyết định tạo            class phù hợp.
 kênh gửi nào
```

1. **Factory Method (GoF)**: lớp cha viết luồng xử lý chung và gọi một method trừu tượng `createChannel()`; mỗi lớp con override để tạo object riêng. Quyết định nằm ở **lớp con**, nhờ kế thừa. Ví dụ quen thuộc trong JDK: `Collection.iterator()`, mỗi loại collection tạo iterator của riêng nó.
2. **Static factory method**: method `static` thay cho constructor, như `Integer.valueOf()`, `List.of()`. Không phải pattern GoF, nhưng được dùng nhiều hơn hẳn.
3. **Simple factory**: một method chọn class theo tham số (thường là `switch`). Không thuộc GoF, hay được dùng như bước đầu trước khi chuyển sang DI.

### 3.3 Builder

Builder tách việc **gom tham số** khỏi việc **tạo object**:

1. Client gọi `Order.builder()` để lấy một builder rỗng.
2. Client gọi từng method có tên (`customerId(7)`, `shippingFee(30_000)`), mỗi method trả về chính builder để gọi nối tiếp (**fluent API**).
3. Client gọi `build()`. Builder kiểm tra tính hợp lệ của toàn bộ tham số **một lần**, rồi gọi constructor `private` của `Order`.
4. `Order` trả về là immutable: không có setter, không thể ở trạng thái "tạo dở".

Vì mỗi tham số đi kèm tên, lỗi đảo thứ tự phí vận chuyển và giảm giá ở mục 1.1 không còn xảy ra được.

## 4. Sử dụng trong thực tế

Mục này cài đặt ba pattern cho ba sự cố của ShopNow, kèm phiên bản sai khi có lỗi phổ biến.

### 4.1 Singleton cho bảng giá vận chuyển

Đoạn code dưới đây là phiên bản sai hay gặp. Để ý dòng `if`: không có đồng bộ, nên hai thread có thể cùng tạo.

```java
public final class ShippingRateTable {
    private static ShippingRateTable instance;

    private ShippingRateTable() { /* đọc file 20.000 dòng */ }

    public static ShippingRateTable getInstance() {
        if (instance == null) {                 // SAI: race condition
            instance = new ShippingRateTable();
        }
        return instance;
    }
}
```

Hai cách đúng: holder idiom khi cần lazy, `enum` khi muốn ngắn gọn và chống cả reflection lẫn serialization.

```java
public final class ShippingRateTable {
    private ShippingRateTable() { /* đọc file */ }

    private static final class Holder {          // chỉ nạp khi getInstance() chạy
        static final ShippingRateTable INSTANCE = new ShippingRateTable();
    }
    public static ShippingRateTable getInstance() { return Holder.INSTANCE; }
}

public enum Currencies {                         // Singleton bằng enum
    INSTANCE;
    public boolean isSupported(String code) { return Set.of("VND", "USD").contains(code); }
}
```

Trong ứng dụng Spring, bạn **không cần cả hai**: đánh dấu `@Component` là có một instance cho mỗi `ApplicationContext`, và inject được vào nơi dùng.

```java
@Component
public class ShippingRateTable {               // scope mặc định: singleton
    public ShippingRateTable(RateFileLoader loader) { /* đọc file một lần */ }
}
```

Khác biệt quan trọng: Singleton tự viết là **một instance mỗi class loader**, truy cập qua `getInstance()` từ bất cứ đâu; bean singleton là **một instance mỗi container**, được inject nên test có thể thay bằng bản giả.

### 4.2 Factory: giấu cách tạo kênh thông báo

Đầu tiên là static factory cho value object. Để ý constructor `private` và tên method nói rõ ý nghĩa.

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

`Money.of()` kiểm tra đầu vào và tái sử dụng instance `ZERO_VND`, điều constructor không làm được (constructor luôn tạo object mới).

Tiếp theo là Factory Method theo đúng nghĩa GoF. Lớp cha giữ luồng gửi chung, lớp con chỉ quyết định tạo kênh nào.

```java
public abstract class OrderNotifier {
    public final void notifyPlaced(Order order) {
        NotificationChannel channel = createChannel();        // factory method
        channel.send(order.customerId(), "Đơn " + order.id() + " đã được đặt");
    }
    protected abstract NotificationChannel createChannel();
}

public class ZaloOrderNotifier extends OrderNotifier {
    private final ZaloConfig config;
    public ZaloOrderNotifier(ZaloConfig config) { this.config = config; }
    @Override protected NotificationChannel createChannel() {
        return new ZaloChannel(config.appId(), config.secret(), config.templateId());
    }
}
```

Chi tiết khởi tạo Zalo giờ nằm ở một chỗ. Mười một file từng gọi `new ZaloNotifier(...)` chỉ cần nhận một `OrderNotifier`.

### 4.3 Builder cho đơn hàng

Đoạn code dưới đây thay constructor nhiều tham số bằng builder. Để ý method `build()`: mọi kiểm tra nằm ở đó.

```java
public final class Order {
    private final long customerId; private final List<OrderItem> items;
    private final long shippingFee; private final long discount; private final String voucher;

    private Order(Builder b) {
        this.customerId = b.customerId; this.items = List.copyOf(b.items);
        this.shippingFee = b.shippingFee; this.discount = b.discount; this.voucher = b.voucher;
    }
    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private long customerId; private List<OrderItem> items = List.of();
        private long shippingFee; private long discount; private String voucher;

        public Builder customerId(long v) { this.customerId = v; return this; }
        public Builder items(List<OrderItem> v) { this.items = v; return this; }
        public Builder shippingFee(long v) { this.shippingFee = v; return this; }
        public Builder discount(long v) { this.discount = v; return this; }
        public Builder voucher(String v) { this.voucher = v; return this; }

        public Order build() {
            if (items.isEmpty()) throw new IllegalStateException("Đơn hàng không có sản phẩm");
            if (discount < 0 || shippingFee < 0) throw new IllegalStateException("Số tiền âm");
            return new Order(this);
        }
    }
}
```

Nơi dùng giờ đọc như một câu: `Order.builder().customerId(7).items(items).shippingFee(30_000).discount(50_000).build()`. Không còn cách nào đảo nhầm hai số tiền mà không thấy tên tham số. Trong dự án dùng Lombok, `@Builder` sinh phần lớn đoạn code này, nhưng có bẫy ở mục 5.3.

## 5. Bẫy thường gặp và sự cố

Ba pattern trong bài đều dễ viết sai theo cách biên dịch được nhưng gây lỗi khi chạy.

### 5.1 Singleton giữ trạng thái thay đổi được

- **Triệu chứng:** dữ liệu của khách này lẫn sang khách khác; lỗi chỉ xuất hiện khi tải cao.
- **Nguyên nhân:** Singleton (hoặc bean singleton) có field thay đổi theo request, ví dụ `private Order currentOrder`. Mọi thread dùng chung một instance nên ghi đè lên nhau.
- **Cách phát hiện:** tìm field không `final` trong class singleton; test tải với nhiều request đồng thời.
- **Cách sửa:** singleton chỉ giữ dữ liệu bất biến hoặc thread-safe (`ConcurrentHashMap`); trạng thái theo request truyền qua tham số method.

### 5.2 Singleton che giấu phụ thuộc và làm khó test

- **Triệu chứng:** unit test của `OrderService` phải đọc file bảng giá thật; không thay được bằng bảng giá giả.
- **Nguyên nhân:** `OrderService` gọi thẳng `ShippingRateTable.getInstance()` bên trong method; phụ thuộc không lộ ra ở constructor.
- **Cách sửa:** nhận phụ thuộc qua constructor (dependency injection). Trong Spring, dùng bean thay cho Singleton tự viết.

### 5.3 Lombok `@Builder` bỏ qua giá trị mặc định

- **Triệu chứng:** field `private String currency = "VND";` thành `null` khi tạo bằng builder.
- **Nguyên nhân:** `@Builder` không dùng giá trị khởi tạo của field nếu không có `@Builder.Default`.
- **Cách phát hiện:** test tạo object bằng builder mà không set trường đó.
- **Cách sửa:** thêm `@Builder.Default`; kiểm tra bắt buộc trong `build()` hoặc constructor. Với entity JPA, nhớ `@Builder` sinh constructor đủ tham số và làm mất constructor mặc định, nên cần thêm cả `@NoArgsConstructor` và `@AllArgsConstructor`.

:::pitfall Builder không thay được việc kiểm tra dữ liệu
Builder sinh tự động (Lombok) không kiểm tra gì: `build()` vẫn tạo được `Order` không có sản phẩm. Builder chỉ có giá trị khi `build()` (hoặc constructor) bảo đảm object tạo ra luôn hợp lệ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Chọn cách tạo object theo câu hỏi bạn đang gặp, không theo thói quen.

```text
Cần đúng một instance dùng chung?
  - Ứng dụng Spring                          -> bean (@Component), không tự viết
  - Thư viện thuần Java                      -> enum hoặc holder idiom
Cách tạo có ý nghĩa nghiệp vụ, cần cache?    -> static factory (Money.of)
Lớp con quyết định tạo loại object nào?      -> Factory Method
Chọn class theo tham số lúc chạy?            -> simple factory, hoặc inject Map<String, T>
Object >= 4 tham số, nhiều tham số tuỳ chọn? -> Builder
Object ít tham số, chỉ chở dữ liệu?          -> record + constructor
```

| Pattern | Được gì | Mất gì |
|---|---|---|
| Singleton | Một instance, tiết kiệm tài nguyên | Trạng thái toàn cục, khó test, phụ thuộc bị giấu |
| Factory Method | Lớp con mở rộng cách tạo, client không biết class cụ thể | Phải tạo lớp con chỉ để đổi cách tạo |
| Static factory | Có tên, cache, kiểm tra đầu vào | Khó nhận ra đâu là cách tạo object trong tài liệu API |
| Builder | Rõ ràng, an toàn khi nhiều tham số, object bất biến | Thêm code; vô nghĩa nếu `build()` không kiểm tra |

## 7. Góc phỏng vấn

Câu creational ở mức Junior kiểm tra bạn viết đúng và biết khi nào không cần tự viết.

:::interview "Viết Singleton thread-safe. Cách nào tốt nhất?"
Nêu ba cách: enum (ngắn nhất, chống reflection và serialization), holder idiom (lazy, không khoá, dựa vào việc JVM khởi tạo class một lần), double-checked locking với `volatile` (dài, dễ sai). Chỉ ra lỗi của bản lazy không đồng bộ. Điểm cộng: trong Spring không tự viết, dùng bean singleton (một instance mỗi container, inject được, dễ test), và singleton không được giữ trạng thái theo request. Bị trừ điểm: chỉ đặt `synchronized` lên cả `getInstance()` mà không biết cái giá, hoặc quên `volatile` trong DCL.
:::

:::interview "Factory Method khác static factory và Builder thế nào?"
Factory Method (GoF): lớp cha khai báo method tạo, lớp con quyết định class cụ thể, dựa trên kế thừa (ví dụ `Collection.iterator()`). Static factory: method `static` thay constructor, có tên, cache được (`Integer.valueOf`, `List.of`), không phải GoF. Builder: gom nhiều tham số theo tên rồi kiểm tra một lần trong `build()`, dùng khi constructor quá nhiều tham số. Bị trừ điểm: gọi mọi method có chữ "create" là Factory Method.
:::

## Key takeaways

- Creational pattern dời quyết định "tạo cái gì, bao nhiêu, thế nào" về một chỗ, để nơi dùng không phụ thuộc chi tiết khởi tạo.
- Singleton thread-safe: enum hoặc holder idiom; DCL cần `volatile`. Trong Spring, dùng bean singleton thay vì tự viết.
- Singleton không được giữ trạng thái theo request; phụ thuộc nên nhận qua constructor để test được.
- Factory Method dựa trên lớp con quyết định; static factory chỉ là method static có tên thay constructor.
- Builder đáng dùng khi nhiều tham số, nhiều trường tuỳ chọn và `build()` thật sự kiểm tra dữ liệu.
