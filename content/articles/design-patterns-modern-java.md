---
id: art-design-patterns-modern-java
slug: design-patterns-modern-java
title: "Design pattern trong Java hiện đại: lambda, record, sealed và pattern matching"
summary: "Java 8–21 làm gọn những pattern GoF nào: lambda thay Strategy/Command, ghép hàm thay Decorator, sealed + switch pattern matching thay Visitor và State mang dữ liệu, record vs Builder, kèm lưu ý production và Jackson/JPA."
topic: design-pattern
subtopic: "Patterns trong Java hiện đại"
level: advanced
readTimeMin: 22
tags: [modern-java, lambda, record, sealed, pattern-matching, visitor, strategy, java-21]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-25, q-design-pattern-26]
relatedArticles: [refactoring-to-patterns, visitor-pattern, state-pattern, extensible-design-patterns]
---

Sách GoF ra đời năm 1994, thời điểm Java chưa tồn tại và các ngôn ngữ OOP chính thống chưa có lambda, `record` hay `sealed interface`. Nhiều lập trình viên vì vậy rơi vào một trong hai cực đoan: hoặc vẫn bê nguyên bộ khung 15 class rườm rà kiểu Java 7 vào codebase Java 21, hoặc tuyên bố "design pattern đã lỗi thời". Thực tế ở vị trí Senior là **ý định thiết kế của pattern không đổi, nhưng nghi thức cài đặt đã thay đổi mạnh**. Bài này chỉ rõ Java 8–21 thay gọn được pattern nào, khi nào vẫn phải quay về class có tên, và những bẫy production thật với stack trace, Jackson, JPA và `MatchException`.

*(Đã quen lambda và `record`? Bạn có thể nhảy thẳng xuống Mục 3 để xem `sealed` + `switch` Java 21 thay Visitor/State và Mục 6 để xem các bẫy vận hành production.)*

## 1. Bài toán thực tế và bản chất của Design Pattern trong Java hiện đại

### 1.1 Nỗi đau trong codebase: tỉ lệ "dòng nghi thức" đè bẹp "dòng nghiệp vụ"

Mở một module danh mục và tính giá ở **ShopNow** viết theo phong cách Java 7, bạn dễ gặp hàng chục file mà 80% số dòng chỉ là khuôn mẫu GoF cứng nhắc:

```java
// TRƯỚC KHI HIỆN ĐẠI HOÁ: 14 class Comparator, 9 Visitor, DTO 80 dòng + Builder 60 dòng
public class PriceDescComparator implements Comparator<Product> {
    @Override
    public int compare(Product a, Product b) {
        return Long.compare(b.getPrice(), a.getPrice());
    }
}

// Mỗi phần tử danh mục phải gánh boilerplate accept(), mỗi thao tác là 1 class Visitor
public interface CatalogItem {
    <R> R accept(CatalogVisitor<R> visitor);
}

// State kiểu cũ: 1 class Payment có 10 field nullable kèm comment "chỉ có khi status == AUTHORIZED"
public class Payment {
    private String status;
    private String authCode;      // null khi PENDING hoặc FAILED!
    private String failureReason; // null khi PENDING hoặc AUTHORIZED!
}
```

Code vẫn chạy, nhưng chi phí đọc và sửa tăng vọt: 14 file chỉ để định nghĩa tiêu chí sắp xếp 1 dòng, thêm một loại sản phẩm "quà tặng kèm" buộc phải sửa 9 class Visitor (từng có lần một visitor bị vá bằng method rỗng làm quà tặng biến mất khỏi hoá đơn 2 tuần), còn class `Payment` nhiều field nullable liên tục gây `NullPointerException` khi đọc nhầm trường ở sai trạng thái.

### 1.2 Bản chất: ý định không đổi, nghi thức ngôn ngữ đã thay đổi

Từ Java 8 đến Java 21 (LTS), ngôn ngữ đã hấp thụ dần phần boilerplate của nhiều pattern GoF và bổ sung luôn lớp kiểm tra lúc biên dịch:

```text
  Java 8  (2014): lambda, method reference, functional interface
  Java 14       : switch expression
  Java 16       : record, pattern matching cho instanceof
  Java 17 (LTS) : sealed class / sealed interface
  Java 21 (LTS) : pattern matching cho switch, record pattern
```

Bản đồ ánh xạ nhanh giữa pattern GoF với cách viết Java 21 và **điểm dừng** phải quay về class đầy đủ:

| Pattern GoF | Cách viết gọn trong Java 21 | Vẫn dùng class có tên khi |
|---|---|---|
| **Strategy / Command** | Lambda, method reference, `enum` | Có dependency cần inject, là Spring bean, cần tên trong log/config |
| **Template Method** | Method nhận callback (execute-around) | Khung có nhiều bước hook liên quan chặt và trạng thái chung |
| **Decorator / Null Object** | Ghép `Function`/`UnaryOperator`, `UnaryOperator.identity()` | Có trạng thái, cấu hình (cache, retry, metric) |
| **Visitor** | `sealed interface` + `switch` pattern matching | Cây kiểu mở không thể `sealed`, hoặc cần đóng gói logic duyệt (`FileVisitor`) |
| **State** | `enum`; hoặc `sealed` + `record` khi state mang dữ liệu | Máy trạng thái rất lớn cần persistence phức tạp |
| **Builder / Prototype** | `record` + compact constructor + wither | Object có nhiều trường tuỳ chọn dễ truyền nhầm thứ tự |
| **Singleton** | `enum` hoặc Spring bean scope `singleton` | — |
| **Adapter, Facade, Proxy, Composite, Observer** | **Không thay đổi về bản chất** | Giải quyết ranh giới giữa các module, không phải cú pháp |

## 2. Lambda và ghép hàm: Strategy, Command, Template Method, Decorator, Null Object

### 2.1 Cơ chế `invokedynamic` và 4 thứ lambda không cho bạn

Lambda không biên dịch thành anonymous inner class như nhiều người tưởng: compiler phát ra lệnh bytecode `invokedynamic`, và lúc chạy JVM dùng `LambdaMetafactory` để tạo đối tượng cài đặt **functional interface** (interface có đúng 1 method trừu tượng). Không có hàng chục file `.class` rác, nhưng bạn đánh đổi 4 thứ:

1. **Không có tên nghiệp vụ:** stack trace chỉ hiện `lambda$adjust$3`, không dùng `getClass().getSimpleName()` làm tag metric được.
2. **Không có danh tính ổn định (`equals`):** đăng ký một lambda làm listener rồi gọi `unsubscribe(cùng biểu thức lambda đó)` sẽ không khớp.
3. **Không có dependency injection hay trạng thái mutable:** lambda chỉ bắt biến *effectively final*.
4. **Không hỗ trợ checked exception trực tiếp:** `Function`/`Supplier` chuẩn không khai báo `throws`; nếu viết template quanh I/O, hãy khai báo một `@FunctionalInterface` riêng có `throws IOException`.

### 2.2 Viết lại Strategy, Execute-around Template, Decorator, Observer và Null Object

**Strategy bằng `Map` + method reference:** 14 class `Comparator` thu gọn thành một bảng tra cứu rõ ràng, key là `enum` nghiệp vụ:

```java
public enum ProductSort { PRICE_ASC, PRICE_DESC, RATING, NEWEST }

private static final Map<ProductSort, Comparator<Product>> SORTS = Map.of(
    ProductSort.PRICE_ASC,  Comparator.comparing(Product::price),
    ProductSort.PRICE_DESC, Comparator.comparing(Product::price).reversed(),
    ProductSort.RATING,     Comparator.comparing(Product::rating).reversed()
                                      .thenComparing(Product::soldCount, Comparator.reverseOrder()),
    ProductSort.NEWEST,     Comparator.comparing(Product::createdAt).reversed()
);
```

Với những strategy có phụ thuộc (như gọi API hãng vận chuyển, đọc DB), hãy giữ nguyên class `@Component` (xem [Strategy pattern](strategy-pattern)).

**Template Method kiểu Execute-around:** thay vì lớp cha trừu tượng, viết một method nhận `Supplier<T>` bọc quanh khâu lấy và trả khoá phân tán:

```flow
title: Execute-around Template: khung lo lấy và nhả khoá, lambda chỉ viết nghiệp vụ
actors: CheckoutService, LockTemplate, LockRegistry, ActionLambda
CheckoutService -> LockTemplate: withLock("checkout:42", 2s, () -> checkout(cart))
LockTemplate -> LockRegistry: tryLock(2000 ms)
LockRegistry --> LockTemplate: acquired
LockTemplate -> ActionLambda: get() | Chạy logic đặt hàng của caller.
ActionLambda --> LockTemplate: Order
LockTemplate -> LockRegistry: unlock() trong finally | Luôn nhả khoá kể cả khi lambda ném lỗi.
LockTemplate --> CheckoutService: Order
```

```java
public <T> T withLock(String key, Duration wait, Supplier<T> action) {
    Lock lock = lockRegistry.obtain(key);
    try {
        if (!lock.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS)) {
            throw new LockBusyException(key);
        }
        try {
            return action.get();
        } finally {
            lock.unlock();
        }
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new LockBusyException(key);
    }
}
```

**Decorator bằng ghép hàm & Null Object một dòng:** các bước điều chỉnh giá không trạng thái có cùng chữ ký `Money -> Money` được nối bằng `UnaryOperator`, còn các thành phần tuỳ chọn không bao giờ `null` nhờ giá trị hàm rỗng an toàn:

```java
public class PricingPipeline {
    private final UnaryOperator<Money> adjust;
    private final Predicate<Cart> eligible;
    private final Consumer<PriceAudit> audit;

    public PricingPipeline(List<UnaryOperator<Money>> steps,
                           Predicate<Cart> eligible,
                           Consumer<PriceAudit> audit) {
        this.adjust = steps.stream()
            .reduce(UnaryOperator.identity(), (f, g) -> m -> g.apply(f.apply(m)));
        this.eligible = Objects.requireNonNullElse(eligible, cart -> true); // cẩn thận với quyền/gian lận!
        this.audit = Objects.requireNonNullElse(audit, a -> {});
    }

    public Money price(Cart cart) {
        Money base = cart.subtotal();
        Money result = eligible.test(cart) ? adjust.apply(base) : base;
        audit.accept(new PriceAudit(cart.id(), base, result));
        return result;
    }
}
```

**Observer với lambda an toàn huỷ đăng ký:** vì lambda không có danh tính ổn định, cho `subscribe()` trả về `AutoCloseable` để ghép với `try-with-resources`, triệt tiêu lỗi rò rỉ listener:

```java
public final class EventStream<E> {
    private final List<Consumer<? super E>> listeners = new CopyOnWriteArrayList<>();

    public AutoCloseable subscribe(Consumer<? super E> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener); // giữ đúng tham chiếu vừa đăng ký
    }

    public void publish(E event) {
        for (Consumer<? super E> listener : listeners) {
            try { listener.accept(event); }
            catch (RuntimeException ex) { log.warn("Listener lỗi", ex); }
        }
    }
}
```

Unit test ngắn kiểm chứng `PricingPipeline` với Null Object và `EventStream` tự huỷ đăng ký khi thoát scope:

```java
@Test
void eventStreamAutoUnsubscribesOnCloseAndPipelineHandlesNullDefaults() throws Exception {
    EventStream<String> stream = new EventStream<>();
    List<String> received = new ArrayList<>();
    try (AutoCloseable sub = stream.subscribe(received::add)) {
        stream.publish("SALE_START");
    }
    stream.publish("SALE_END");
    assertThat(received).containsExactly("SALE_START");

    PricingPipeline noop = new PricingPipeline(List.of(), null, null);
    assertThat(noop.price(cartWithSubtotal(100_000L))).isEqualTo(Money.vnd(100_000L));
}
```

## 3. `sealed interface` + Pattern Matching `switch` (Java 21): thay Visitor và State mang dữ liệu

### 3.1 Đối chiếu Double Dispatch của Visitor với `sealed` + `switch`

Như đã phân tích sâu ở bài [Visitor pattern](visitor-pattern), Java chỉ đa hình runtime theo **một** object (single dispatch), còn overload chọn lúc biên dịch theo kiểu khai báo. Visitor cổ điển phải đi đường vòng **double dispatch** qua `accept()` và `visit(this)`:

```flow
title: Visitor cổ điển cần hai lần gọi (double dispatch) mới chọn đúng nhánh
actors: Caller, Product, TaxVisitor
Caller -> Product: item.accept(taxVisitor) | Lần 1: đa hình theo kiểu thật của item.
Product -> TaxVisitor: taxVisitor.visit(this) | Bên trong Product, this có kiểu khai báo Product.
TaxVisitor -> TaxVisitor: visit(Product p) | Lần 2: đa hình theo kiểu thật của visitor.
TaxVisitor --> Caller: tiền thuế
```

Từ **Java 21**, khi cây kiểu nằm trong module bạn kiểm soát, khai báo `sealed interface` cho compiler biết danh sách đầy đủ các kiểu con, còn **pattern matching cho `switch` + record pattern** (phân rã luôn các field của record ngay trong `case`) xoá bỏ hoàn toàn `accept()` và interface visitor:

```java
// SAU KHI HIỆN ĐẠI HOÁ (Java 21): Không accept(), không interface visitor, vẫn an toàn lúc biên dịch
public sealed interface CatalogItem permits Product, Combo, Gift {}
public record Product(String name, long listPrice, TaxClass taxClass) implements CatalogItem {}
public record Combo(String name, List<CatalogItem> children, int discountPct) implements CatalogItem {}
public record Gift(String name) implements CatalogItem {}

public final class CatalogPricing {
    private CatalogPricing() {}

    public static long priceOf(CatalogItem item) {
        return switch (item) {
            case Product p -> p.listPrice();
            case Combo(var name, var children, var pct) ->
                children.stream().mapToLong(CatalogPricing::priceOf).sum() * (100 - pct) / 100;
            case Gift g -> 0L;
        }; // KHÔNG có default -> thêm kiểu Voucher vào permits là compiler báo lỗi ngay tại đây!
    }

    public static String invoiceLine(CatalogItem item) {
        return switch (item) {
            case Product(var name, var price, var tax) when tax == TaxClass.EXEMPT ->
                name + " (miễn thuế): " + price;
            case Product(var name, var price, var tax) -> name + ": " + price;
            case Combo c -> "Combo " + c.name() + " (" + c.children().size() + " món)";
            case Gift(var name) -> "Quà tặng: " + name;
        };
    }
}
```

Để ý guard `when tax == TaxClass.EXEMPT`: trường hợp cụ thể hơn phải đặt trước trường hợp tổng quát, nếu không compiler báo lỗi *dominated case*.

### 3.2 State mang dữ liệu riêng bằng `sealed` + `record`, và `record` vs Builder

`enum` rất tốt cho State đơn giản, nhưng bất lực khi **mỗi trạng thái mang dữ liệu riêng** (`Authorized` mới có `authCode` và `expiresAt`, `Failed` mới có `reason`). Với `sealed interface` + `record`, lớp lỗi "đọc field ở sai trạng thái" bị loại ngay lúc biên dịch:

```java
public sealed interface PaymentState {
    record Pending(Instant createdAt) implements PaymentState {}
    record Authorized(String authCode, Instant expiresAt) implements PaymentState {}
    record Captured(String transactionId) implements PaymentState {}
    record Failed(String reason, boolean retryable) implements PaymentState {}
}

public static PaymentState capture(PaymentState state, PaymentClient client, Instant now) {
    return switch (state) {
        case PaymentState.Authorized a when a.expiresAt().isAfter(now) ->
            new PaymentState.Captured(client.capture(a.authCode()));
        case PaymentState.Authorized a -> new PaymentState.Failed("Hết hạn uỷ quyền", false);
        case PaymentState.Pending p    -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Captured c   -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Failed f     -> throw new IllegalPaymentTransitionException(state, "capture");
    };
}
```

Với object dữ liệu bất biến ít trường, `record` kèm **compact constructor** (kiểm tra bất biến như `build()` của Builder) và method *wither* thay thế gọn cả DTO dài dòng lẫn Prototype:

```java
public record OrderLine(String sku, int quantity, List<String> notes) {
    public OrderLine {
        if (quantity <= 0) throw new IllegalArgumentException("quantity <= 0");
        notes = List.copyOf(notes); // bắt buộc copy để record thật sự bất biến
    }
    public OrderLine withQuantity(int newQty) { return new OrderLine(sku, newQty, notes); }
}
```

Tuy nhiên, **`record` KHÔNG thay được Builder trong mọi trường hợp**: nếu `ShippingRequest` có 12 trường trong đó 7 trường tuỳ chọn cùng kiểu `long`/`String`, constructor của `record` vẫn dễ bị truyền đảo thứ tự. Khi đó hãy kết hợp `record` (compact constructor kiểm tra ràng buộc) với một Builder (viết tay hoặc Lombok `@Builder`).

Unit test kiểm chứng ngay chuyển trạng thái hợp lệ và hết hạn uỷ quyền trên `PaymentState`:

```java
@Test
void expiredAuthorizationTransitionsToNonRetryableFailedState() {
    Instant now = Instant.parse("2026-12-12T10:00:00Z");
    PaymentState expired = new PaymentState.Authorized("AUTH-1", now.minusSeconds(10));

    PaymentState next = capture(expired, mock(PaymentClient.class), now);

    assertThat(next).isEqualTo(new PaymentState.Failed("Hết hạn uỷ quyền", false));
}
```

## 4. Bẫy thường gặp và over-engineering

### 4.1 Lambda phình thành hàm vô danh 30 dòng

- **Triệu chứng:** Một biểu thức lambda lồng trong `stream().map(x -> { ... })` dài hơn 25 dòng, có nhiều nhánh `if/try`, stack trace chỉ in `lambda$process$7`, không thể viết unit test riêng.
- **Nguyên nhân:** Bắt đầu từ một biểu thức 1 dòng rồi các PR sau liên tục nhồi thêm logic mà không tách ra.
- **Cách phát hiện:** Review thấy dấu `-> {` kéo dài quá 5–6 dòng hoặc có nested `if/try`.
- **Cách sửa:** Trích thành method có tên rõ ràng rồi dùng method reference (`this::calculateLineFee`); nếu cần inject dependency hoặc trạng thái, tách hẳn thành class `@Component`.

### 4.2 Viết `default` trong `switch` trên `sealed interface` phá mất exhaustiveness

- **Triệu chứng:** Thêm kiểu con mới `Voucher` vào `CatalogItem`, toàn bộ project biên dịch thành công, nhưng lên production voucher bị rơi vào nhánh `default` tính thuế sai.
- **Nguyên nhân:** Thói quen cũ viết `default -> 0L` trong `switch` khiến compiler không kiểm tra đủ trường hợp (**exhaustiveness**) nữa.
- **Cách phát hiện:** Rà tất cả các khối `switch` trên kiểu `sealed` hoặc `enum` nội bộ xem có nhánh `default` không.
- **Cách sửa:** Xoá `default`; liệt kê tường minh mọi kiểu con (có thể gom nhiều case cùng kết quả) để compiler bắt buộc bạn phải quyết định hành vi mỗi khi thêm kiểu mới.

### 4.3 Record chứa collection/mảng mutable không thật sự bất biến

- **Triệu chứng:** Đưa một `record` làm key của `HashMap` hoặc cache, lát sau tra lại không tìm thấy; hoặc hai bản ghi ban đầu `equals` nhau sau lại khác nhau.
- **Nguyên nhân:** `record` chỉ đặt field là `final` (không gán lại tham chiếu), không tự biến `List` hay `byte[]` bên trong thành bất biến; mảng còn so sánh `equals` theo tham chiếu.
- **Cách phát hiện:** Review các khai báo `record` có thành phần `List`, `Map`, `Set`, `Date` hoặc mảng `[]` mà không có compact constructor sao chép phòng thủ.
- **Cách sửa:** Gán `List.copyOf(...)` / `Map.copyOf(...)` trong compact constructor; dùng `Instant` thay `Date`; tránh dùng mảng trần làm thành phần record.

### 4.4 Lambda sửa trạng thái dùng chung bên ngoài (shared mutable state)

- **Triệu chứng:** Kết quả tính toán bị thiếu phần tử hoặc ném `ArrayIndexOutOfBoundsException` ngẫu nhiên khi đổi sang `parallelStream()` hoặc chạy trên thread pool.
- **Nguyên nhân:** Lambda gọi `sharedList.add(...)` bên trong `forEach` (biến cục bộ phải *effectively final*, nhưng nội dung bên trong object nó trỏ tới vẫn bị sửa đồng thời).
- **Cách phát hiện:** Tìm các khối `.forEach(...)` thao tác lên collection khai báo bên ngoài stream.
- **Cách sửa:** Giữ lambda thuần (không side-effect), gom kết quả bằng `.toList()` hoặc `.collect(...)`.

:::pitfall Ép mọi thứ thành "functional" khó đọc hơn vòng lặp
Chuỗi stream lồng ba tầng `flatMap` + `reduce` + lambda trả về lambda không hề "cao cấp" hơn hai vòng `for` dễ hiểu. Mục tiêu của Java hiện đại là cắt giảm boilerplate mà **vẫn giữ tên gọi và cấu trúc rõ ràng**; nếu đồng nghiệp phải dừng 2 phút giải mã một biểu thức stream, hãy tách biến trung gian hoặc quay về vòng lặp.
:::

## 5. Trade-off và khi nào không dùng

Bảng đối chiếu trực diện trục quyết định lớn nhất ở Java 21 — Visitor cổ điển so với `sealed` + `switch`:

| Tiêu chí | Visitor cổ điển | `sealed` + `switch` (Java 21+) |
|---|---|---|
| **Code nghi thức** | Nhiều (`accept()` ở mọi phần tử, interface visitor) | Gần như bằng 0 |
| **Kiểm tra thiếu kiểu mới** | Có (nếu không dùng base rỗng) | Có (lỗi biên dịch nếu không viết `default`) |
| **Truyền tham số & trả kết quả** | Khó hơn (dùng field visitor hoặc generic `R`) | Tham số và kiểu trả về bình thường |
| **Mở rộng kiểu từ module ngoài** | Được (nếu interface mở có `accept()`) | Không (bắt buộc liệt kê trong `permits`) |
| **Đóng gói thuật toán duyệt** | Tốt (như `Files.walkFileTree` + `FileVisitor`) | Người viết `switch` tự gọi đệ quy |
| **Phiên bản Java** | Mọi phiên bản | Java 21+ |

Bên cạnh các pattern GoF, Java hiện đại cũng đổi cách làm của nhiều "pattern hạ tầng": **Virtual Threads (Java 21)** giảm nhu cầu tinh chỉnh thread pool phức tạp cho tác vụ chờ I/O (pool vẫn dùng để giới hạn tải xuống DB/đối tác), **Stream Gatherers (Java 24)** chuẩn hoá gom lô/cửa sổ trượt, và **`ScopedValue` (chính thức ở Java 25)** thay dần `ThreadLocal` bất biến có phạm vi rõ ràng.

Cây quyết định nhanh khi viết code Java 21:

```text
Hành vi 1–3 dòng, không dependency, không cần tên trong config?
  -> Lambda / method reference

Hành vi cần inject bean, cần tên log/metric, hoặc cần test riêng?
  -> Class có tên (@Component)

Tập kiểu ổn định trong module của bạn, hay thêm thao tác mới?
  -> sealed interface + switch pattern matching (KHÔNG default)

Hay thêm kiểu mới (plugin, cổng thanh toán), ít thao tác?
  -> Interface mở + đa hình OOP thông thường

Trạng thái không có dữ liệu riêng -> enum có method
Mỗi trạng thái có dữ liệu riêng   -> sealed interface + record
DTO ít trường -> record | Nhiều trường tuỳ chọn -> record + Builder
```

## 6. Vận hành production

Viết code gọn bằng tính năng Java mới kéo theo năm lưu ý vận hành mà Senior bắt buộc phải quản lý trên production:

- **Stack trace, profiler và metric:** tên lớp sinh cho lambda (`OrderService$$Lambda/0x...`) không ổn định qua các lần build. Với strategy quan trọng, lấy tag metric từ **key nghiệp vụ** (`ProductSort.RATING`), không lấy từ `getClass().getSimpleName()`; ưu tiên method reference tới method có tên rõ ràng để flame graph đọc được ngay.
- **Tuần tự hoá JSON (Jackson):** Jackson hỗ trợ `record` từ bản 2.12. Với `sealed interface` đa hình như `PaymentState`, bắt buộc gắn `@JsonTypeInfo` + `@JsonSubTypes` với tên phân biệt cố định (ví dụ `"AUTHORIZED"`, `"FAILED"`). Coi chuỗi phân biệt này là **hợp đồng API/DB** — đổi tên class không được làm đổi giá trị JSON đã lưu.
- **Lưu database với Spring Data JPA:** `record` **không thể làm `@Entity` JPA** (vì entity cần constructor không tham số và trạng thái mutable cho dirty checking). Dùng `record` cho DTO, Spring Data interface/class projection và value object (từ Hibernate 6.2+, `record` dùng được làm `@Embeddable`). Với `sealed` State, viết lớp mapper rõ ràng sang cột DB (`status` + các cột dữ liệu).
- **Cấm bật `--enable-preview` trên production:** pattern matching cho `switch` và record pattern chỉ chính thức từ **Java 21**. Tuyệt đối không bật cờ preview trên Java 17 production vì bytecode bị khoá cứng vào đúng minor version JDK và cú pháp có thể đổi.
- **Theo dõi `MatchException` khi nâng cấp thư viện dùng chung:** nếu `sealed interface` nằm trong một thư viện shared JAR và service chạy với bản JAR mới đã thêm một kiểu con mà bản thân service chưa biên dịch lại khối `switch`, JVM sẽ ném `MatchException` lúc runtime. Luôn theo dõi exception này như tín hiệu lệch phiên bản thư viện và phát hành đồng bộ.

## 7. Checklist khi Review PR

Khi review PR Java 21 trong team, rà nhanh 5 mục sau:

- **Có `switch` nào trên `sealed interface` / `enum` nội bộ đang chứa nhánh `default` không?** Đề nghị gỡ bỏ để giữ compiler check exhaustiveness.
- **Có lambda nào vượt quá 5–6 dòng hoặc lồng `try/catch` phức tạp không?** Yêu cầu tách thành method có tên (method reference) hoặc class riêng để test được và sạch stack trace.
- **Các `record` mới có chứa `List`, `Map`, `Set` hay mảng không?** Kiểm tra compact constructor đã có `List.copyOf` / `Map.copyOf` chưa.
- **Có đang dùng `record` làm `@Entity` hoặc quên `@JsonTypeInfo` trên `sealed interface` trả ra API/Kafka không?** Bắt lỗi ngay ở vòng review thay vì chờ nổ lúc integration.
- **Có chỗ nào tạo 10 dòng boilerplate Strategy/Visitor cổ điển trong khi 3 dòng lambda hoặc `sealed` + `switch` rõ hơn không?** Ngược lại, cũng cảnh báo nếu ai đó nhồi chuỗi stream 3 tầng `flatMap` khó đọc hơn vòng `for`.

## 8. Góc phỏng vấn

Phỏng vấn Senior dùng chủ đề này để xem bạn hiểu **bản chất vấn đề đằng sau pattern** hay chỉ nhớ cú pháp máy móc từ giáo trình cũ.

:::interview "Java hiện đại (lambda, record, sealed, pattern matching) có làm design pattern lỗi thời không? Pattern nào còn cần?"
**Trả lời mẫu:**
Java hiện đại **không làm ý tưởng của design pattern lỗi thời**, vì các bài toán thiết kế (tách phụ thuộc, mở rộng theo trục thay đổi, bọc tài nguyên, cô lập ranh giới) không hề thay đổi. Thứ thay đổi là **cách cài đặt** — nhiều pattern nặng boilerplate thời Java 7 giờ gọn hơn hẳn:
- **Strategy, Command một method:** dùng lambda / method reference (vẫn dùng class `@Component` khi có dependency, cần tên trong cấu hình/log hoặc cần unit test độc lập).
- **Template Method:** chuyển sang execute-around callback (như `TransactionTemplate`, `withLock`).
- **Decorator / Null Object không trạng thái:** ghép `Function`/`UnaryOperator` và `UnaryOperator.identity()`.
- **Visitor & State mang dữ liệu:** `sealed interface` + `record` + `switch` pattern matching (Java 21), có compiler kiểm tra đủ trường hợp.
- **Builder / Prototype cho object nhỏ:** `record` + compact constructor + wither (vẫn cần Builder khi có nhiều trường tuỳ chọn).
- **Singleton:** `enum` hoặc Spring bean scope `singleton`.

Ngược lại, các pattern về **cấu trúc và ranh giới hệ thống** như **Adapter, Facade, Proxy, Composite, Observer, Chain of Responsibility** vẫn giữ nguyên giá trị.

**Follow-up hay gặp:**
- *"Khi nào vẫn nên viết Strategy thành một class có tên thay vì truyền lambda?"* → Khi strategy cần inject dependency (repository, HTTP client), cần quản lý làm Spring bean, cần tên ổn định trong log/metric/config, có trạng thái nội bộ, hoặc dài hơn vài dòng cần viết unit test riêng.
- *"`record` có thay thế được Builder trong mọi tình huống không?"* → Không. `record` chỉ có constructor theo vị trí; với object nhiều trường tuỳ chọn cùng kiểu dữ liệu (như 5 tham số `long`), gọi constructor vẫn dễ đảo nhầm thứ tự. Lúc đó vẫn nên kết hợp `record` (kiểm tra bất biến ở compact constructor) với Builder.

**Bị trừ điểm:** trả lời "pattern đã lỗi thời" mà không phân biệt ý định với cách viết; hoặc nhét mọi logic phức tạp vào lambda vô danh.
:::

:::interview "Visitor pattern và double dispatch là gì? So sánh với `switch` pattern matching trên `sealed interface` của Java 21."
**Trả lời mẫu:**
Trong Java, lời gọi đa hình runtime chỉ dựa vào kiểu thật của **một** object đứng trước dấu chấm (single dispatch), còn overload tham số được chọn lúc biên dịch theo kiểu khai báo. Vì vậy `visitor.visit(item)` với biến `item` kiểu cha `CatalogItem` không tự gọi `visit(Product)`. Visitor giải bằng **double dispatch**: gọi `item.accept(visitor)` (lần 1: đa hình vào `Product`), rồi bên trong `Product.accept()` gọi `visitor.visitProduct(this)` (lần 2: `this` có kiểu `Product` và đa hình vào đúng `TaxVisitor`).

Trade-off của Visitor: thêm thao tác rất dễ (thêm 1 visitor), thêm kiểu mới rất đau (sửa interface + mọi visitor), và tốn nhiều boilerplate `accept()`.

Từ Java 21, khai báo cây kiểu là `sealed interface` giúp compiler biết đủ mọi kiểu con. Mỗi thao tác là một hàm `switch` với pattern matching và record pattern (`case Combo(var name, var children, var pct) -> ...`), **không cần `accept()`** mà vẫn giữ nguyên an toàn lúc biên dịch nếu **không viết nhánh `default`**.

**Follow-up hay gặp:**
- *"Khi nào Visitor cổ điển vẫn có lợi thế hơn `sealed` + `switch`?"* → Ba trường hợp: (1) cây kiểu mở cho bên thứ ba mở rộng nên không `sealed` được; (2) cần đóng gói thuật toán duyệt cây phức tạp tái sử dụng nhiều lần như `FileVisitor` của JDK NIO hay `ASM ClassVisitor`; (3) dự án chưa lên Java 21.
- *"Nếu một thư viện shared thêm kiểu con mới vào `sealed interface` nhưng service gọi `switch` chưa biên dịch lại thì chuyện gì xảy ra lúc runtime?"* → JVM sẽ ném `MatchException` khi gặp kiểu con không có nhánh khớp trong `switch` đã biên dịch cũ.

**Bị trừ điểm:** nhầm overload tự chọn theo kiểu thật lúc chạy; viết nhánh `default` trong `switch` trên `sealed interface` làm mất luôn kiểm tra đủ trường hợp của compiler.
:::

## Key takeaways

- Ý định của design pattern không lỗi thời; Java 8–21 chỉ bỏ bớt boilerplate cho Strategy, Command, Template Method và Visitor.
- Dùng lambda cho hành vi 1–3 dòng không phụ thuộc; quay về class có tên ngay khi cần Spring DI, tên metric ổn định, trạng thái hoặc test độc lập.
- Trên Java 21+, `sealed interface` + `switch` pattern matching (không `default`) thay gọn Visitor cho cây kiểu đóng và mô hình hoá State mang dữ liệu cực sạch.
- `record` kèm compact constructor thay gọn DTO và Prototype, nhưng vẫn cần `List.copyOf` để thật sự bất biến và vẫn cần Builder khi nhiều trường tuỳ chọn.
- Trên production, chú ý `record` không làm `@Entity` JPA, gắn `@JsonTypeInfo` cố định cho `sealed` JSON, cấm `--enable-preview` và theo dõi `MatchException`.
- Các pattern ranh giới và kiến trúc (Adapter, Facade, Proxy, Composite, Observer, Chain of Responsibility) vẫn giữ nguyên giá trị cốt lõi.
