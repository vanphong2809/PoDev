---
id: art-builder-pattern
slug: builder-pattern
title: "Builder pattern: tạo object nhiều tham số an toàn và bất biến"
summary: "Cách Builder loại bỏ lỗi truyền đảo tham số và trạng thái tạo dở của setter, Step Builder ép trường bắt buộc lúc biên dịch, phối hợp Java 21 record/Jackson/Test Data Builder và các bẫy Lombok @Builder."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 20
tags: [builder, creational, immutable, telescoping-constructor, lombok, step-builder]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-10, q-design-pattern-32]
relatedArticles: [design-patterns-introduction, prototype-pattern, factory-method-pattern, abstract-factory-pattern]
---

Constructor có 2 tham số thì hiếm khi ai truyền nhầm. Nhưng constructor có 8 tham số — trong đó hai ba tham số liền kề cùng kiểu `long` và bốn tham số tuỳ chọn hay truyền `null` — thì sớm muộn cũng có một PR đảo nhầm vị trí mà trình biên dịch hoàn toàn im lặng. **Builder** gom tham số từng bước theo tên rõ ràng, kiểm tra mọi ràng buộc đúng một lần trong `build()` rồi trả về một object **bất biến**.

*(Đã dùng `@Builder` của Lombok mỗi ngày? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–4 để xem Step Builder, bẫy `@Builder.Default` / JPA entity và mẫu Test Data Builder.)*

## 1. Bài toán thực tế và bản chất của Builder

### 1.1 Nỗi đau trong codebase thực tế

Class `Order` của **ShopNow** lúc đầu chỉ có vài trường, nhưng sau nhiều sprint đã phình lên 8 tham số constructor: `customerId`, `items`, `shippingFee`, `discount`, `currency`, `voucher`, `giftWrap`, `note`. Trong một ticket khuyến mãi, lập trình viên gọi constructor như sau:

```java
// TRƯỚC KHI DÙNG BUILDER: phí ship (30.000) và giảm giá (50.000) bị đảo chỗ!
Order order = new Order(
    7L,
    cartItems,
    50_000L,    // tham số 3 là shippingFee, nhưng truyền nhầm số tiền discount
    30_000L,    // tham số 4 là discount, nhưng truyền nhầm phí ship
    "VND",
    null,
    false,
    null
);
```

Cả hai giá trị đều là `long` nên compiler không hề cảnh báo; lỗi chỉ lộ ra lúc đối soát cuối tháng. Nếu cố "chữa" bằng cách thêm hàng loạt constructor nạp chồng ít tham số hơn (`Order(a, b)`, `Order(a, b, c)`...) — gọi là **telescoping constructor** — code càng thêm khó đọc và validation bị rải rác. Còn nếu chuyển sang **JavaBeans** (constructor rỗng + gọi từng `setX()`), tên trường rõ hơn nhưng `Order` trở thành mutable, có thể bị đem đi xử lý khi mới set dở nửa chừng và không có một cửa kiểm tra toàn vẹn duy nhất.

### 1.2 Bản chất và mô hình tư duy

**Builder** (nhóm Creational của GoF) tách quá trình lắp ráp một object phức tạp sang một object trung gian có **fluent API** (mỗi method nhận một tham số có tên và trả về chính builder để gọi nối tiếp). Tới bước cuối cùng `build()`, builder kiểm tra toàn bộ **invariant** (ràng buộc luôn phải đúng với mọi object hợp lệ, như giảm giá không vượt tổng tiền) rồi gọi constructor `private` để tạo ra **Product** bất biến:

```text
+---------------------------+      +------------------------------+
| Order (product, bất biến) |<-----| Order.Builder (static, lồng) |
|---------------------------| tạo  |------------------------------|
| - final fields            |      | - field tạm (mutable)        |
| - Order(Builder) [private]|      | + customerId(v): Builder     |
| + static builder()        |      | + items(v): Builder          |
+---------------------------+      | + build(): Order             |
                                   +------------------------------+
```

**Mô hình tư duy:** hãy coi Builder là một *"bản nháp mutable dùng một lần"* cho một object bất biến. Bạn sửa nháp bao nhiêu lần cũng được; nhưng qua cửa `build()`, object sinh ra phải hợp lệ 100% và không ai sửa được nữa.

**Phân biệt GoF Builder (1994) và Effective Java Builder:**
- **GoF cổ điển** có thêm vai trò `Director` điều khiển các bước dựng chung (thêm tiêu đề, bảng, chân trang) cùng nhiều `ConcreteBuilder` tạo ra các *biểu diễn khác nhau* từ cùng quy trình (ví dụ xuất cùng một báo cáo sang PDF hoặc HTML).
- **Effective Java Builder** (phổ biến nhất trong Java hiện đại) là một static nested builder cho đúng một class, tập trung loại bỏ telescoping constructor và đảm bảo tính bất biến.

Trong JDK và Spring Boot 3, phong cách builder xuất hiện khắp nơi: `StringBuilder`, `HttpClient.newBuilder()`, `HttpRequest.newBuilder()`, `Locale.Builder`, `Stream.builder()`, `RestClient.builder()`, `UriComponentsBuilder`, và `ResponseEntity.ok().header(...).body(...)`.

## 2. Builder viết tay, bảo vệ bất biến và Step Builder

### 2.1 Luồng `build()` làm cửa kiểm tra duy nhất

Sơ đồ dưới đây minh hoạ hai lần gọi `build()`: lần đầu thiếu danh sách sản phẩm nên bị chặn ngay tại cửa, không bao giờ tồn tại một `Order` nửa vời trong bộ nhớ; lần sau đủ dữ liệu và vượt qua mọi kiểm tra mới tạo ra `Order` bất biến:

```flow
title: build() là cửa kiểm tra duy nhất cho object bất biến
actors: CheckoutService, Order.Builder, Order
CheckoutService -> Order.Builder: Order.builder() | Tạo bản nháp rỗng, chưa có Order nào.
CheckoutService -> Order.Builder: customerId(7).shippingFee(30_000).discount(50_000) | Tên rõ ràng, không nhầm thứ tự.
CheckoutService -> Order.Builder: build()
Order.Builder -x CheckoutService: IllegalStateException: đơn chưa có sản phẩm | Không tạo ra object sai trạng thái.
CheckoutService -> Order.Builder: items(cartItems).build() | Bổ sung trường thiếu rồi build lại.
Order.Builder -> Order.Builder: kiểm tra mọi invariant | Kiểm tra không rỗng, không âm, discount <= total.
Order.Builder -> Order: new Order(this) | Gọi constructor private.
Order --> CheckoutService: Order bất biến | An toàn chia sẻ giữa các thread.
```

Để object sau `build()` **thực sự bất biến**, hãy chú ý ba chi tiết quan trọng trong cài đặt dưới đây: mọi field của `Order` đều `private final` và không có setter, danh sách `items` được sao chép bảo vệ bằng `List.copyOf(...)`, và constructor của `Order` là `private`:

```java
public final class Order {
    private final long customerId;
    private final List<OrderItem> items;
    private final long shippingFee;
    private final long discount;
    private final String voucher;

    private Order(Builder b) {
        this.customerId = b.customerId;
        this.items = List.copyOf(b.items); // defensive copy: tách khỏi list bên ngoài và builder
        this.shippingFee = b.shippingFee;
        this.discount = b.discount;
        this.voucher = b.voucher;
    }

    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private Long customerId;           // dùng Long để phân biệt "chưa set" với 0
        private List<OrderItem> items = List.of();
        private long shippingFee;
        private long discount;
        private String voucher;

        public Builder customerId(long v) { this.customerId = v; return this; }
        public Builder items(List<OrderItem> v) { this.items = v; return this; }
        public Builder shippingFee(long v) { this.shippingFee = v; return this; }
        public Builder discount(long v) { this.discount = v; return this; }
        public Builder voucher(String v) { this.voucher = v; return this; }

        public Order build() {
            if (customerId == null) throw new IllegalStateException("Thiếu customerId");
            if (items.isEmpty()) throw new IllegalStateException("Đơn hàng không có sản phẩm");
            if (shippingFee < 0 || discount < 0) throw new IllegalStateException("Số tiền âm");
            long total = items.stream().mapToLong(OrderItem::lineTotal).sum();
            if (discount > total) throw new IllegalStateException("Giảm giá vượt tổng tiền");
            return new Order(this);
        }
    }
}
```

**Nên đặt validation ở `build()` hay ở constructor của product?** Nếu class chỉ tạo được duy nhất qua `Builder` (constructor `private`), đặt ở `build()` hay constructor đều được; nhưng nếu class còn được khởi tạo qua constructor `public` (như Java `record` hoặc dùng kèm Lombok `@Builder`), hãy đặt kiểm tra ngay trong **constructor của product** để đảm bảo không có đường tạo nào lách qua được kiểm tra invariant.

Ngoài ra, tránh dùng kế thừa giữa các class có Builder: vì builder lớp cha trả về kiểu của lớp cha nên chuỗi gọi sẽ mất các method của lớp con (muốn khắc phục phải dùng generic tự tham chiếu `Builder<B extends Builder<B>>` rất rườm rà). Composition vẫn luôn gọn hơn.

### 2.2 Step Builder: bắt lỗi thiếu trường bắt buộc ngay lúc biên dịch

Builder thông thường chỉ phát hiện quên gọi `.items(...)` lúc **chạy** (khi gọi `build()`). **Step Builder** (còn gọi là *Staged Builder*) chuyển lỗi đó sang lúc **biên dịch**: mỗi bước trả về một interface khác nhau chỉ khai báo method của bước kế tiếp, nên `build()` thậm chí chưa xuất hiện trong gợi ý IDE cho đến khi bạn đi qua hết các trường bắt buộc:

```flow
title: Step builder: compiler dẫn đường qua các bước bắt buộc
actors: Code gọi, CustomerStep, ItemsStep, OptionalStep
Code gọi -> CustomerStep: OrderRequest.builder() | Chỉ thấy duy nhất method customerId().
CustomerStep --> Code gọi: customerId(7) trả về ItemsStep | Gọi build() ở đây là lỗi biên dịch.
Code gọi -> ItemsStep: items(cartItems) | Chỉ thấy method items().
ItemsStep --> Code gọi: OptionalStep | Đã đủ mọi trường bắt buộc.
Code gọi -> OptionalStep: voucher("SALE11").giftWrap(true) | Trường tuỳ chọn, gọi hay bỏ đều được.
Code gọi -> OptionalStep: build() | Chỉ OptionalStep mới khai báo build().
```

Cài đặt gọn với một class nội bộ cài cả ba interface bước:

```java
public final class OrderRequest {
    public interface CustomerStep { ItemsStep customerId(long id); }
    public interface ItemsStep { OptionalStep items(List<OrderItem> items); }
    public interface OptionalStep {
        OptionalStep voucher(String code);
        OptionalStep giftWrap(boolean wrap);
        OrderRequest build();
    }

    public static CustomerStep builder() { return new Steps(); }

    private static final class Steps implements CustomerStep, ItemsStep, OptionalStep {
        private long customerId;
        private List<OrderItem> items;
        private String voucher;
        private boolean giftWrap;

        @Override
        public ItemsStep customerId(long id) { this.customerId = id; return this; }

        @Override
        public OptionalStep items(List<OrderItem> v) {
            this.items = List.copyOf(v);
            return this;
        }

        @Override
        public OptionalStep voucher(String code) { this.voucher = code; return this; }

        @Override
        public OptionalStep giftWrap(boolean wrap) { this.giftWrap = wrap; return this; }

        @Override
        public OrderRequest build() {
            if (items.isEmpty()) throw new IllegalStateException("items không được rỗng");
            return new OrderRequest(customerId, items, voucher, giftWrap);
        }
    }
    // các field final và constructor private lược bớt
}
```

**Lưu ý quan trọng:** Step Builder chỉ bảo đảm người dùng **đã gọi** đủ các bước bắt buộc, chứ **không thay thế** việc kiểm tra giá trị hợp lệ (như `items` rỗng hay `customerId <= 0`) trong `build()`. Cái giá của Step Builder là mỗi trường bắt buộc thêm một interface và cố định thứ tự gọi — chỉ đáng dùng cho public SDK/API hoặc object có 2–3 trường bắt buộc rất hay bị quên.

## 3. Java 21 `record`, Lombok `@Builder`, Jackson và Test Data Builder

Trong dự án Spring Boot 3 / Java 21, rất ít khi bạn phải gõ tay 40 dòng Builder cho mọi DTO. Hãy chọn đúng công cụ theo bài toán:

### 3.1 Java 21 `record` kết hợp Lombok `@Builder`

Với object có 2–3 trường bắt buộc và khác kiểu nhau (ví dụ `record Money(long amount, Currency currency)`), dùng thẳng **Java `record`** + compact constructor là sạch nhất — không cần Builder. Khi `record` tăng lên 5–6 trường có tham số tuỳ chọn, kết hợp Lombok `@Builder(toBuilder = true)` cùng compact constructor vừa ít boilerplate vừa giữ trọn kiểm tra invariant:

```java
@Builder(toBuilder = true)
public record ShippingRequest(
    String fromDistrict,
    String toDistrict,
    int weightGram,
    String service,
    Long codAmount,
    String note
) {
    public ShippingRequest {
        // Lombok KHÔNG sinh kiểm tra: compact constructor là cửa bảo vệ duy nhất
        Objects.requireNonNull(fromDistrict, "Thiếu fromDistrict");
        Objects.requireNonNull(toDistrict, "Thiếu toDistrict");
        if (weightGram <= 0) {
            throw new IllegalArgumentException("weightGram phải > 0");
        }
        if (service == null) {
            service = "STANDARD";
        }
    }
}
```

`toBuilder = true` sinh ra method `toBuilder()` giúp bạn tạo bản sao bất biến có chỉnh sửa 1–2 trường (`req.toBuilder().service("EXPRESS").build()`). Lombok không tự sinh Step Builder; nếu cần sinh tự động Step Builder cho SDK lớn, bạn có thể cân nhắc các annotation processor như Immutables hoặc FreeBuilder.

### 3.2 Đọc JSON bằng Jackson vào object bất biến

Khi nhận JSON qua Spring MVC / Jackson:
- Với Java `record`, Jackson (từ 2.12+, mặc định trong Spring Boot 3) đọc thẳng qua canonical constructor và tự chạy compact constructor mà **không cần** Builder.
- Với class bất biến có Builder viết tay như `Order` ở Mục 2.1, gắn `@JsonDeserialize(builder = Order.Builder.class)` lên class và `@JsonPOJOBuilder(withPrefix = "")` lên `Order.Builder`. Khi gọi `objectMapper.readValue(json, Order.class)`, Jackson sẽ chạy qua `build()` nên toàn bộ invariant được kiểm tra tự động (lỗi vi phạm sẽ được Jackson bọc trong `ValueInstantiationException`, bạn bắt ở `@RestControllerAdvice` để trả HTTP 400).

### 3.3 Test Data Builder: giữ Unit Test ngắn gọn và luôn hợp lệ

Trong bộ test của ShopNow, bạn cần dựng hàng trăm đơn hàng chỉ khác nhau 1–2 chi tiết (đơn đã thanh toán, đơn giảm giá quá mức). Một **Test Data Builder** điền sẵn giá trị mặc định hợp lệ và uỷ quyền qua `Order.builder()` thật giúp test đọc như tiếng Việt:

```java
public final class OrderTestBuilder {
    private long customerId = 7L;
    private List<OrderItem> items = List.of(new OrderItem("PHONE-X", 1, 12_990_000L));
    private long shippingFee = 30_000L;
    private long discount = 0L;

    public static OrderTestBuilder anOrder() { return new OrderTestBuilder(); }

    public OrderTestBuilder withDiscount(long value) { this.discount = value; return this; }

    public Order build() {
        return Order.builder()
            .customerId(customerId)
            .items(items)
            .shippingFee(shippingFee)
            .discount(discount)
            .build(); // luôn đi qua cửa kiểm tra của production
    }
}

class OrderBuilderTest {
    @Test
    void rejectsDiscountExceedingItemsTotal() {
        assertThatThrownBy(() -> anOrder().withDiscount(99_000_000L).build())
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Giảm giá vượt tổng tiền");
    }
}
```

## 4. Bẫy thường gặp và over-engineering

### 4.1 Builder chỉ làm cảnh: không kiểm tra dữ liệu và vẫn để setter trên object

- **Triệu chứng:** Đơn hàng không có sản phẩm hoặc giảm giá âm vẫn vượt qua `build()`; hoặc sau khi build xong, một service khác lại gọi `order.setDiscount(...)` làm phá vỡ invariant.
- **Nguyên nhân:** Chỉ dùng Builder để gọi chuỗi method cho "đẹp mắt" mà quên khoá constructor, quên bỏ setter và quên đặt kiểm tra invariant.
- **Cách phát hiện:** Test tạo object bằng `Order.builder().build()` rỗng không ném lỗi; hoặc tìm thấy `@Data` / `@Setter` nằm chung với `@Builder` trên cùng một class.
- **Cách sửa:** Giữ product bất biến (`final` fields, không setter, `List.copyOf` cho collection) và kiểm tra mọi invariant trong `build()` hoặc constructor của product.

:::pitfall Dùng chung `@Data` và `@Builder` đánh mất lợi ích lớn nhất của Builder
`@Data` của Lombok sinh sẵn toàn bộ setter, biến product thành mutable. Nếu cần đối tượng bất biến với Lombok, dùng Java `record` + `@Builder` hoặc `@Value` + `@Builder`.
:::

### 4.2 Bẫy Lombok `@Builder`: mất giá trị mặc định và gãy JPA `@Entity`

- **Triệu chứng:** Class khai báo `private int timeout = 30;` hoặc `private String currency = "VND";`, nhưng khi tạo bằng `Config.builder().build()` thì `timeout` ra `0` còn `currency` ra `null`. Trên JPA `@Entity`, Hibernate báo lỗi không tìm thấy constructor không tham số; thêm `@NoArgsConstructor` lại làm `@Builder` lỗi biên dịch.
- **Nguyên nhân:** Lombok `@Builder` bỏ qua giá trị gán trực tiếp ở field nếu không gắn `@Builder.Default`; đồng thời `@Builder` sinh constructor đủ tham số (package-private) làm mất constructor mặc định mà JPA/Hibernate yêu cầu.
- **Cách phát hiện:** Kiểm tra các field có `= ...` trong class gắn `@Builder` xem đã có `@Builder.Default` chưa; chạy integration test với Spring Data JPA.
- **Cách sửa:** Gắn `@Builder.Default` cho mọi field có giá trị khởi tạo (hoặc gán mặc định trong compact constructor của `record`). Với JPA `@Entity`, tránh gắn `@Builder` lên cả class (chỉ gắn trên constructor cụ thể nếu cần, kèm `@NoArgsConstructor(access = PROTECTED)` và `@AllArgsConstructor`, hoặc dùng static factory method nghiệp vụ).

### 4.3 Chia sẻ Builder giữa các thread hoặc gọi `build()` nhiều lần bị dính collection

- **Triệu chứng:** Hai request thanh toán đồng thời bị trộn trường dữ liệu của nhau; hoặc dùng một builder làm mẫu để `build()` ra hai đơn, sửa list ở builder làm đổi luôn đơn thứ nhất.
- **Nguyên nhân:** Giữ `Order.Builder` làm field của một Spring `@Service` (bean singleton), hoặc quên `List.copyOf(...)` khi chuyển collection từ builder sang product.
- **Cách phát hiện:** Tìm khai báo field kiểu `*Builder` bên trong `@Service`/`@Component`, và kiểm tra các field `List`/`Set`/`Map` trong constructor của product.
- **Cách sửa:** Builder luôn là object cục bộ **không thread-safe, dùng một lần rồi bỏ** (tạo mới trong mỗi method); còn object bất biến sinh ra từ `build()` mới là thứ an toàn chia sẻ giữa các thread. Luôn sao chép bất biến (`List.copyOf`, `Map.copyOf`) trong constructor product.

## 5. Trade-off và khi nào không dùng

Bảng so sánh một lần duy nhất các cách khởi tạo object nhiều tham số trong Java 21 / Spring Boot 3:

| Cách tạo object | Dễ đọc chỗ gọi | Bất biến | Bắt thiếu trường | Phù hợp khi |
|---|---|---|---|---|
| **Constructor / `record`** | Kém nếu ≥ 4 trường cùng kiểu | Có (`record`) | Lúc biên dịch | 1–3 tham số rõ ràng, hầu hết đều bắt buộc |
| **JavaBeans (setter)** | Tốt | **Không** | Không có cửa chặn | Framework cũ bắt buộc mutable |
| **Builder viết tay** | Tốt | Có | Lúc chạy (`build()`) | ≥ 4 tham số, nhiều tuỳ chọn, cần kiểm soát chặt |
| **Step Builder** | Rất tốt (IDE dẫn bước) | Có | **Lúc biên dịch** | Public API/SDK có 2–3 trường bắt buộc dễ quên |
| **Lombok `@Builder`** | Tốt | Có (nếu không thêm setter) | Lúc chạy (phải tự viết check) | DTO / `record` nội bộ nhiều trường tuỳ chọn |

**Khi nào KHÔNG nên dùng Builder:**
- Object chỉ có **2–3 tham số** dễ phân biệt kiểu (ví dụ `Money.of(amount, currency)` hay `record OrderId(long value)`): dùng constructor, static factory hoặc `record` là đủ.
- Entity JPA mutable do Hibernate quản lý vòng đời: constructor mặc định + method tạo có tên nghiệp vụ rõ ràng và ít bẫy hơn `@Builder`.

Cây quyết định nhanh:

```text
1-3 tham số, dễ phân biệt kiểu?         -> record / static factory
>= 4 tham số, nhiều tuỳ chọn, bất biến? -> Builder / record + @Builder
Public API có trường bắt buộc dễ quên?  -> Step Builder
Cần bản sao bất biến sửa 1-2 trường?    -> toBuilder() hoặc wither
Entity JPA cần constructor mặc định?    -> tránh @Builder, dùng static
```

## 6. Checklist khi Review PR

Dùng 5 điểm sau khi review PR có đụng tới Builder hoặc Lombok `@Builder`:

- **Product tạo ra có thật sự bất biến không?** Kiểm tra xem có gắn nhầm `@Data` / `@Setter` cùng `@Builder` không, và các field `List`/`Map`/`Set` đã được bọc `List.copyOf(...)` / `Map.copyOf(...)` chưa.
- **Mọi invariant đã được kiểm tra ở `build()` hoặc constructor chưa?** Đừng tin rằng Lombok `@Builder` sẽ tự check null hay số âm giúp bạn.
- **Class dùng Lombok `@Builder` có field gán giá trị mặc định (`= ...`) bị thiếu `@Builder.Default` không?** Đây là lỗi cực hay lọt qua code review bằng mắt.
- **Có ai khai báo `*Builder` làm field trong `@Service` / `@Component` không?** Builder không thread-safe, phải tạo cục bộ trong method.
- **Object chỉ có 2–3 field đơn giản có đang gắn `@Builder` thừa không?** Nếu constructor của `record` đã đủ rõ, bỏ `@Builder` cho gọn.

## 7. Góc phỏng vấn

Phỏng vấn Builder ở mức Middle/Senior không dừng ở câu "cho code dễ đọc hơn", mà xoáy vào tính bất biến, concurrency, vị trí validation và bẫy Lombok.

:::interview "Builder giải quyết vấn đề gì? Vì sao tốt hơn constructor nhiều tham số hay setter? Lombok `@Builder` có bẫy gì?"
Trả lời rõ 3 ý cốt lõi:

1. **Vấn đề giải quyết:** Constructor nhiều tham số (*telescoping constructor*) khó đọc, buộc truyền `null` cho tham số tuỳ chọn và rất dễ **truyền đảo hai tham số cùng kiểu** (như `shippingFee` và `discount` đều là `long`) mà compiler không báo lỗi. Constructor rỗng + setter đọc rõ hơn nhưng làm object **mutable**, tồn tại trạng thái tạo dở và không có một điểm kiểm tra toàn vẹn duy nhất.
2. **Giá trị thật của Builder:** Gom tham số theo tên (fluent API), giữ giá trị mặc định cho trường tuỳ chọn, kiểm tra mọi **invariant** đúng một lần trong `build()` (hoặc constructor), và trả về object **bất biến** an toàn chia sẻ giữa các thread (nhớ defensive copy `List.copyOf` cho collection).
3. **Bẫy Lombok `@Builder`:** Bỏ qua giá trị khởi tạo ở field nếu thiếu `@Builder.Default` (`timeout = 30` biến thành `0`, `currency = "VND"` thành `null`); **không tự sinh kiểm tra hợp lệ**; và sinh constructor đủ tham số làm mất constructor mặc định khiến JPA `@Entity` bị lỗi.

**Follow-up hay gặp:**
- *"Builder có thread-safe không? Còn object nó tạo ra thì sao?"* → **Builder không thread-safe** vì bản chất là bản nháp mutable (dùng cục bộ một lần, không chia sẻ giữa thread). Ngược lại, **object do Builder tạo ra** nếu thiết kế đúng (field `final`, không setter, copy bất biến mọi collection) thì hoàn toàn bất biến và thread-safe.
- *"Kiểm tra dữ liệu nên đặt trong `build()` hay trong constructor của product?"* → Nếu constructor là `private` và chỉ gọi từ `build()`, đặt ở đâu cũng chạy như nhau; nhưng nếu class là `record` hoặc dùng Lombok `@Builder` (vốn gọi qua constructor), đặt validation trong **constructor** bảo đảm không có cách khởi tạo nào đi vòng qua kiểm tra invariant.

**Bị trừ điểm:** chỉ nói Builder "để code đẹp/chaining cho gọn", quên tính bất biến, hoặc tin rằng Lombok `@Builder` tự kiểm tra các trường bắt buộc.
:::

:::interview "Step Builder (Staged Builder) là gì? Khi nào đáng dùng thay cho Builder thông thường?"
Trình bày rõ cơ chế dịch lỗi từ runtime sang compile-time và đánh đổi của nó:

1. **Cơ chế:** Thay vì mọi method trả về cùng một kiểu `Builder`, Step Builder tách các trường bắt buộc thành các **interface bước nối tiếp nhau** (`CustomerStep` → `ItemsStep` → `OptionalStep`). Chỉ interface cuối cùng mới có method `build()`, nên nếu gọi thiếu trường bắt buộc thì **lỗi ngay lúc biên dịch** và IDE tự dẫn đường từng bước.
2. **Đánh đổi:** Tốn thêm nhiều interface, cố định cứng thứ tự gọi (đổi thứ tự về sau là breaking change). Chỉ đáng dùng cho thư viện/API công khai hoặc object có 2–3 trường bắt buộc cực kỳ dễ quên; với class nội bộ trong team thì Builder thường + validation trong `build()` gọn hơn nhiều.

**Follow-up hay gặp:**
- *"Step Builder có thay được kiểm tra giá trị trong `build()` không?"* → **Không.** Step Builder chỉ ép người gọi *phải gọi* method đó (compile-time), không ngăn được họ truyền giá trị sai như `items(List.of())` rỗng hay `customerId(-1)`. Vẫn phải kiểm tra invariant lúc tạo object.
- *"Lombok có tự sinh Step Builder không?"* → Không hỗ trợ sẵn trong `@Builder` chuẩn của Lombok; nếu cần tự động sinh Step Builder cho nhiều class, phải viết tay hoặc dùng thư viện code-gen chuyên dụng như Immutables hay FreeBuilder.

**Bị trừ điểm:** nghĩ rằng dùng Step Builder rồi thì không cần validate giá trị trong `build()` nữa.
:::

## Key takeaways

- Builder gom tham số theo tên, loại bỏ lỗi truyền đảo các tham số cùng kiểu và thay thế telescoping constructor lẫn setter mutable.
- Giá trị thật của Builder nằm ở việc tạo object bất biến (private constructor, final fields, defensive copy collection) và kiểm tra mọi invariant một lần.
- Step Builder chuyển lỗi quên trường bắt buộc từ lúc chạy sang lúc biên dịch, nhưng vẫn cần kiểm tra giá trị hợp lệ trong build()/constructor.
- Lombok @Builder không tự validate, bỏ qua giá trị mặc định nếu thiếu @Builder.Default và gây xung đột constructor mặc định với JPA entity.
- Object 2–3 tham số chỉ cần record hoặc static factory; Builder là bản nháp mutable không thread-safe, tuyệt đối không chia sẻ làm field trong bean singleton.
