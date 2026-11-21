---
id: art-builder-pattern
slug: builder-pattern
title: "Builder pattern: tạo object nhiều tham số an toàn và bất biến"
summary: "Builder thay constructor nhiều tham số và setter thế nào, vì sao build() là nơi kiểm tra dữ liệu, step builder cho trường bắt buộc, Builder trong JDK và Spring, và các bẫy của Lombok @Builder."
topic: design-pattern
subtopic: "Creational"
level: basic
readTimeMin: 19
tags: [builder, creational, immutable, telescoping-constructor, lombok, step-builder]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-10, q-design-pattern-32]
relatedArticles: [design-patterns-introduction, prototype-pattern, factory-method-pattern, abstract-factory-pattern]
---

Constructor có hai tham số thì không ai nhầm. Constructor có tám tham số, trong đó ba cái cùng kiểu `long` và bốn cái có thể `null`, thì sớm muộn sẽ có người truyền đảo thứ tự, và compiler không báo gì. Builder là pattern tạo object theo từng bước có tên, rồi kiểm tra toàn bộ một lần trước khi trả object về. Phỏng vấn Junior hay hỏi "Builder giải quyết vấn đề gì"; câu trả lời tốt nhắc được tính bất biến, chỗ đặt kiểm tra dữ liệu, và bẫy của Lombok.

## 1. Tổng quan: Builder là gì và tại sao cần

Mục này trả lời: tạo object nhiều tham số gặp vấn đề gì, và Builder giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

Class `Order` của **ShopNow** có một constructor nhận tám tham số theo thứ tự: khách hàng, danh sách sản phẩm, phí vận chuyển, giảm giá, tiền tệ, voucher, gói quà, ghi chú. Một lập trình viên truyền 50.000 vào vị trí phí vận chuyển và 30.000 vào vị trí giảm giá, tức là đảo ngược hai giá trị. Cả hai đều là `long`, compiler không phát hiện. Khách được giảm 50.000 thay vì 30.000; lỗi chỉ lộ ra khi đối soát cuối tháng.

Cách "sửa" tiếp theo là thêm constructor mới mỗi lần có tham số tuỳ chọn (`Order(a, b)`, `Order(a, b, c)`...), gọi là **telescoping constructor**: càng thêm càng khó đọc. Cách khác là constructor rỗng cộng setter: đọc rõ hơn, nhưng `Order` trở thành mutable và có thể bị dùng khi mới set được một nửa.

### 1.2 Builder là gì

**Builder** là pattern dùng một object trung gian (builder) để **gom tham số từng bước theo tên**, rồi tạo object đích trong method `build()`, nơi **toàn bộ ràng buộc được kiểm tra một lần**.

Hình dung đặt một chiếc bánh sinh nhật: bạn điền phiếu "cốt bánh: socola, kích thước: 20 cm, chữ: Chúc mừng...", có thể sửa từng dòng; tới lúc nộp phiếu, cửa hàng kiểm tra cả phiếu (kích thước này có làm được cốt này không) rồi mới làm bánh. Phép so sánh dừng ở chỗ: bánh làm xong không sửa được, giống object do builder tạo ra là bất biến.

```text
 [builder rỗng] --khách hàng = 7--> --sản phẩm = ...--> --phí ship = 30.000-->
   --giảm giá = 50.000--> [build: kiểm tra toàn bộ] --> [Order bất biến]
```

### 1.3 Dùng để làm gì

- Object có **từ khoảng 4 tham số**, nhiều tham số tuỳ chọn: đơn hàng, request gọi API hãng vận chuyển, cấu hình client.
- Object **bất biến** cần kiểm tra ràng buộc giữa các trường (giảm giá không vượt tổng tiền).
- API cấu hình dạng fluent. Trong JDK: `StringBuilder`, `HttpClient.newBuilder()`, `HttpRequest.newBuilder()`. Trong Spring: `RestClient.builder()`, `UriComponentsBuilder`, `ResponseEntity.ok().header(...).body(...)`.

### 1.4 Vì sao chọn Builder (và khi nào không)

| Cách tạo | Đọc rõ | Bất biến | Kiểm tra một chỗ | Nhầm tham số |
|---|---|---|---|---|
| Constructor nhiều tham số | Kém | Có | Có | **Dễ** |
| Telescoping constructor | Kém | Có | Phân tán | Dễ |
| Constructor rỗng + setter | Tốt | **Không** | Không | Khó |
| **Builder** | Tốt | Có | Có (`build()`) | Khó |
| `record` + constructor | Trung bình | Có | Có (compact constructor) | Dễ khi nhiều trường |

**Khi nào không nên dùng:**

- Object 2–3 tham số, hoặc `record` chở dữ liệu đơn giản: constructor đủ rõ.
- Object mutable được framework điền (entity JPA đọc từ database): Builder không thay được constructor mặc định mà framework cần.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ (fluent API, immutable, step builder...).
- **Mục 3**: cấu trúc và luồng `build()` (có sơ đồ động).
- **Mục 4**: Builder viết tay cho `Order`, step builder cho trường bắt buộc, Lombok.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn viết được Builder có kiểm tra dữ liệu, biết khi nào cần step builder và tránh được bẫy của Lombok.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Builder** | Object trung gian gom tham số rồi tạo object đích | `Order.Builder` |
| **Product** | Object được builder tạo ra | `Order` |
| **Fluent API** | Mỗi method trả về chính object để gọi nối tiếp | `.customerId(7).items(items)` |
| **Telescoping constructor** | Chuỗi constructor thêm dần tham số | `Order(a, b)`, `Order(a, b, c)` |
| **Immutable object** | Object không đổi trạng thái sau khi tạo | `Order` không có setter |
| **Invariant** | Ràng buộc luôn đúng với mọi object hợp lệ | Giảm giá không âm, không vượt tổng tiền |
| **Step builder** | Builder ép thứ tự các bước bằng kiểu, bắt buộc trường quan trọng | Phải gọi `customerId()` trước khi gọi được `build()` |

**Mô hình tư duy:** builder là một "bản nháp mutable" của object bất biến. Nháp sai bao nhiêu cũng được; chỉ khi `build()` mọi thứ mới phải đúng.

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc và theo dõi luồng tạo một đơn hàng, kể cả khi dữ liệu sai.

### 3.1 Cấu trúc

```text
 +---------------------------+         +------------------------------+
 | Order (product, bất biến) |<--------| Order.Builder (static, lồng) |
 |---------------------------|  tạo   |------------------------------|
 | - final fields            |         | - field tạm (mutable)        |
 | - Order(Builder) [private]|         | + customerId(v): Builder     |
 | + static builder()        |         | + items(v): Builder          |
 +---------------------------+         | + build(): Order             |
                                       +------------------------------+
```

1. Builder là class lồng `static` trong product, nên được gọi constructor `private` của product.
2. Mỗi method set một trường và trả về `this`.
3. `build()` kiểm tra invariant, rồi gọi `new Order(this)`.

### 3.2 Luồng `build()` khi dữ liệu hợp lệ và không hợp lệ

Sơ đồ dưới đây theo hai lần tạo đơn: lần đầu thiếu sản phẩm, lần sau hợp lệ. Để ý object `Order` chỉ xuất hiện khi mọi kiểm tra đã qua.

```flow
title: build() là cửa kiểm tra duy nhất
actors: CheckoutService, Order.Builder, Order
CheckoutService -> Order.Builder: Order.builder() | Builder rỗng, chưa có Order nào.
CheckoutService -> Order.Builder: customerId(7).shippingFee(30_000).discount(50_000) | Mỗi bước có tên: không thể đảo phí và giảm giá mà không thấy.
CheckoutService -> Order.Builder: build()
Order.Builder -x CheckoutService: IllegalStateException: đơn không có sản phẩm | Kiểm tra trong build(): không có Order nửa vời nào được tạo ra.
CheckoutService -> Order.Builder: items(cartItems).build() | Bổ sung trường còn thiếu rồi build lại.
Order.Builder -> Order.Builder: kiểm tra mọi invariant | Sản phẩm không rỗng, số tiền không âm, giảm giá không vượt tổng.
Order.Builder -> Order: new Order(this) | Constructor private: chỉ builder tạo được.
Order --> CheckoutService: Order bất biến | Từ đây không ai sửa được đơn này.
```

### 3.3 Step builder: bắt buộc trường quan trọng bằng kiểu

Builder thường bắt lỗi thiếu trường **lúc chạy**. **Step builder** chuyển việc đó sang **lúc biên dịch**: mỗi bước trả về một interface chỉ có method của bước kế tiếp, nên không gọi được `build()` khi chưa qua các bước bắt buộc.

```flow
title: Step builder: compiler dẫn đường qua các bước bắt buộc
actors: Code gọi, CustomerStep, ItemsStep, OptionalStep
Code gọi -> CustomerStep: Order.builder() | Kiểu trả về là CustomerStep: chỉ có method customerId().
CustomerStep --> Code gọi: customerId(7) trả về ItemsStep | Gõ .build() ở đây là lỗi biên dịch.
Code gọi -> ItemsStep: items(cartItems) | ItemsStep chỉ có items().
ItemsStep --> Code gọi: OptionalStep
Code gọi -> OptionalStep: voucher("SALE11").giftWrap(true) | Các trường tuỳ chọn, gọi hay không đều được.
Code gọi -> OptionalStep: build() | Chỉ OptionalStep mới có build().
```

Cái giá là nhiều interface hơn; step builder đáng dùng cho API công khai hoặc object có vài trường bắt buộc rất dễ quên.

### 3.4 Builder so với các cách tạo object khác

Builder giải quyết vấn đề của hai cách tạo object phổ biến khác:

| Cách | Vấn đề |
|---|---|
| **Constructor nhiều tham số** (*telescoping*: `new Order(7, items, 30_000, 50_000, null, false)`) | Đọc không biết số nào là gì; hai tham số cùng kiểu đảo chỗ vẫn biên dịch được; mỗi tổ hợp tuỳ chọn cần thêm một constructor |
| **JavaBeans** (`new Order()` rồi gọi `setX` từng trường) | Object tồn tại ở trạng thái **dở dang** giữa các lần gọi setter; không thể bất biến; kiểm tra invariant không có chỗ đặt |
| **Builder** | Đổi lại: thêm một class, và kiểm tra trường bắt buộc chỉ ở lúc chạy (trừ step builder, mục 3.3) |
| **Record** (Java 16+) | Không có tên tham số ở chỗ gọi; phù hợp khi ít trường và đều bắt buộc |

Ba đặc tính của chính builder cần nhớ:

1. **Builder là object có thể thay đổi và không thread-safe.** Nó dành cho một luồng dựng một object, không nên chia sẻ giữa thread hay giữ làm field dùng chung.
2. **Gọi `build()` hai lần cho hai object khác nhau** với cùng dữ liệu. Builder có thể dùng làm "mẫu": dựng phần chung, rồi `build()` nhiều biến thể; khi đó `build()` phải **sao chép** collection (`List.copyOf(items)`) để các object không chia sẻ danh sách mà builder còn sửa tiếp.
3. **Kế thừa làm builder phức tạp.** Builder của lớp cha trả về kiểu của chính nó, nên `PhysicalOrder.builder().customerId(7)` trả về builder của lớp cha và mất các method của lớp con. Cách xử lý là tham số kiểu tự tham chiếu (`abstract static class Builder<B extends Builder<B>>` với `self()`); nhiều đội tránh hẳn kế thừa giữa các object dùng builder.

### 3.5 Builder của GoF khác builder ngày nay thế nào

Builder trong sách GoF (1994) có mục đích khác với builder phổ biến hiện nay (được *Effective Java* phổ biến):

- **GoF**: một **Director** điều khiển các bước dựng (thêm tiêu đề, thêm bảng, thêm chân trang), và nhiều **ConcreteBuilder** cho ra các **biểu diễn khác nhau** từ cùng các bước: cùng một báo cáo dựng thành PDF hoặc HTML. Trọng tâm là tách quá trình dựng khỏi biểu diễn.
- **Effective Java**: một builder cho một class, trọng tâm là tạo object bất biến nhiều tham số một cách dễ đọc và an toàn.

JDK có cả hai kiểu: `HttpRequest.newBuilder()`, `Locale.Builder`, `Stream.builder()` theo kiểu thứ hai; `StringBuilder` dựng dần một chuỗi; các API sinh tài liệu (ví dụ `XMLStreamWriter`, hay builder của thư viện PDF) gần với kiểu GoF hơn. Khi phỏng vấn hỏi "Builder là gì", nêu được sự khác biệt này cho thấy hiểu nguồn gốc của pattern.

## 4. Sử dụng trong thực tế

Mục này viết Builder cho `Order` của ShopNow theo ba cách: viết tay, step builder, và Lombok.

### 4.1 Builder viết tay có kiểm tra

Để ý ba điểm: constructor của `Order` là `private`, `items` được sao chép bất biến, và mọi kiểm tra nằm trong `build()`.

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
        private Long customerId; private List<OrderItem> items = List.of();
        private long shippingFee; private long discount; private String voucher;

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

`customerId` dùng kiểu `Long` trong builder để phân biệt "chưa set" (`null`) với giá trị 0. Nơi dùng giờ đọc như một câu, và lỗi đảo hai số tiền không còn viết ra được mà không thấy tên tham số.

### 4.2 Step builder cho trường bắt buộc

Phiên bản dưới ép `customerId` và `items` bằng kiểu. Để ý mỗi interface chỉ có method của bước kế tiếp.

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
        private long customerId; private List<OrderItem> items; private String voucher; private boolean giftWrap;
        public ItemsStep customerId(long id) { this.customerId = id; return this; }
        public OptionalStep items(List<OrderItem> v) { this.items = List.copyOf(v); return this; }
        public OptionalStep voucher(String code) { this.voucher = code; return this; }
        public OptionalStep giftWrap(boolean wrap) { this.giftWrap = wrap; return this; }
        public OrderRequest build() { return new OrderRequest(customerId, items, voucher, giftWrap); }
    }
    // field, constructor private lược bớt
}
```

`OrderRequest.builder().items(...)` không biên dịch được: kiểu `CustomerStep` không có `items()`. IDE gợi ý đúng bước kế tiếp, nên người dùng API không cần đọc tài liệu.

### 4.3 Lombok `@Builder`

Trong dự án dùng Lombok, phần lớn code ở mục 4.1 được sinh tự động:

```java
@Builder(toBuilder = true)
public record ShippingRequest(String fromDistrict, String toDistrict, int weightGram,
                              @Builder.Default String service, Long codAmount, String note) {
    public ShippingRequest {                                  // kiểm tra vẫn phải tự viết
        if (weightGram <= 0) throw new IllegalArgumentException("weightGram <= 0");
        Objects.requireNonNull(fromDistrict); Objects.requireNonNull(toDistrict);
        if (service == null) service = "STANDARD";
    }
}
```

`toBuilder = true` sinh method `toBuilder()` trả về builder chứa sẵn giá trị của object hiện tại, tiện để tạo bản sao có chỉnh sửa. Lombok không sinh kiểm tra nào: compact constructor ở trên mới là nơi bảo vệ dữ liệu. Các bẫy cụ thể ở mục 5.

### 4.4 Test Data Builder: dữ liệu test dễ đọc

Test của ShopNow cần hàng trăm đơn hàng với khác biệt nhỏ (đơn đã thanh toán, đơn có voucher, đơn giao hoả tốc). Gọi builder của production với đủ mọi trường ở mỗi test làm test dài và che mất điều đang được kiểm tra. Một builder riêng cho test, với **giá trị mặc định hợp lệ**, chỉ để test ghi phần khác biệt:

```java
public final class OrderTestBuilder {
    private long customerId = 7;
    private List<OrderItem> items = List.of(new OrderItem("PHONE-X", 1, 12_990_000));
    private long shippingFee = 30_000;
    private long discount = 0;
    private OrderStatus status = OrderStatus.NEW;

    public static OrderTestBuilder anOrder() { return new OrderTestBuilder(); }

    public OrderTestBuilder withItems(OrderItem... items) { this.items = List.of(items); return this; }
    public OrderTestBuilder withDiscount(long d) { this.discount = d; return this; }
    public OrderTestBuilder paid() { this.status = OrderStatus.PAID; return this; }

    public Order build() {
        return Order.builder().customerId(customerId).items(items)
                .shippingFee(shippingFee).discount(discount).status(status).build();   // vẫn qua kiểm tra của production
    }
}

@Test
void discountCannotExceedTotal() {
    assertThatThrownBy(() -> anOrder().withDiscount(99_000_000).build())
            .isInstanceOf(IllegalStateException.class);
}

@Test
void paidOrderCanBeRefunded() {
    Order order = anOrder().paid().build();               // chỉ ghi điều quan trọng với test này
    assertThat(refunds.canRefund(order)).isTrue();
}
```

Các điểm quyết định:

1. **Mặc định hợp lệ**: `anOrder().build()` luôn cho một đơn hợp lệ, nên test chỉ cần nêu điều làm nó khác biệt.
2. **Đi qua builder của production** để dữ liệu test không bao giờ vi phạm invariant mà code thật đã đảm bảo; test cố tình tạo dữ liệu sai thì khẳng định chính lỗi đó (test thứ nhất).
3. **Method có tên nghiệp vụ** (`paid()`, `withDiscount`) thay vì setter thô, nên test đọc như mô tả tình huống.

### 4.5 Đọc JSON vào object bất biến qua builder

API nhận đơn hàng từ đối tác dưới dạng JSON. Jackson mặc định cần constructor không tham số và setter, điều mà `Order` bất biến không có. Chỉ cho Jackson dùng builder:

```java
@JsonDeserialize(builder = Order.Builder.class)
public final class Order {
    // ... các field final, constructor private như mục 4.1

    @JsonPOJOBuilder(withPrefix = "")              // method của builder là customerId(...), không phải withCustomerId(...)
    public static final class Builder {
        // ... như mục 4.1
    }
}
```

```java
Order order = objectMapper.readValue(json, Order.class);   // Jackson gọi builder rồi build()
```

Các điểm quyết định:

1. **Kiểm tra invariant vẫn chạy** vì Jackson kết thúc bằng `build()`: JSON thiếu sản phẩm ném `IllegalStateException`, được Jackson bọc trong `ValueInstantiationException`. Ở tầng web, chuyển lỗi này thành HTTP 400 với thông báo rõ ràng.
2. **Trường lạ trong JSON**: với cấu hình Jackson mặc định của Spring Boot, trường không có method tương ứng trong builder bị bỏ qua (bài Spring MVC, mục chuyển đổi nội dung).
3. **Với record**, Jackson (2.12+) đọc thẳng qua constructor của record mà không cần builder; builder chỉ cần khi object có nhiều trường tuỳ chọn hoặc cần kiểm tra phức tạp.

Kiểm chứng bằng test: đọc một JSON đầy đủ, một JSON thiếu `items`, và một JSON có `discount` lớn hơn tổng; khẳng định trường hợp đầu cho đúng object, hai trường hợp sau ném lỗi chứa tên invariant bị vi phạm.

## 5. Bẫy thường gặp và sự cố

### 5.1 Builder không kiểm tra gì

- **Triệu chứng:** đơn hàng rỗng, số tiền âm vẫn được tạo và lưu.
- **Nguyên nhân:** builder (viết tay hoặc Lombok) chỉ chuyển giá trị sang constructor.
- **Cách phát hiện:** test tạo object thiếu trường bắt buộc mà không thấy exception.
- **Cách sửa:** đặt mọi invariant trong `build()` hoặc constructor của product.

### 5.2 Lombok bỏ qua giá trị mặc định

- **Triệu chứng:** field `private String currency = "VND";` thành `null` khi tạo bằng builder.
- **Nguyên nhân:** `@Builder` không dùng giá trị khởi tạo của field nếu thiếu `@Builder.Default`.
- **Cách sửa:** thêm `@Builder.Default`, hoặc gán mặc định trong constructor như mục 4.3.

### 5.3 Lombok `@Builder` trên entity JPA

- **Triệu chứng:** Hibernate báo không tìm thấy constructor mặc định; hoặc thêm `@NoArgsConstructor` thì `@Builder` lỗi biên dịch.
- **Nguyên nhân:** `@Builder` sinh constructor đủ tham số và làm mất constructor mặc định mà JPA cần.
- **Cách sửa:** thêm cả `@NoArgsConstructor(access = PROTECTED)` và `@AllArgsConstructor`; hoặc không dùng builder cho entity, chỉ dùng cho DTO.

### 5.4 Builder dùng chung giữa các thread

- **Triệu chứng:** object được build có trường của request khác.
- **Nguyên nhân:** giữ một builder trong field của bean singleton và tái sử dụng.
- **Cách sửa:** builder là đồ dùng một lần, tạo mới trong mỗi lời gọi. Object **do builder tạo ra** (bất biến) mới là thứ chia sẻ an toàn.

:::pitfall Builder cho object có setter
Nếu `Order` vẫn có setter, Builder chỉ còn là đường vòng: object vẫn có thể bị sửa thành trạng thái sai sau `build()`. Giá trị của Builder đến từ việc product bất biến và chỉ tạo được qua `build()`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

```text
Object 2-3 tham số, dễ phân biệt                    -> constructor / record
Từ ~4 tham số, nhiều tham số tuỳ chọn               -> Builder
Vài trường bắt buộc rất dễ quên, API công khai      -> step builder
Cần bản sao có chỉnh sửa của object bất biến        -> toBuilder() hoặc method wither
Cách tạo có ý nghĩa nghiệp vụ, ít tham số            -> static factory (Money.of)
Object do framework điền (entity JPA)               -> constructor mặc định + method nghiệp vụ
```

| | Builder viết tay | Step builder | Lombok `@Builder` |
|---|---|---|---|
| Code phải viết | Nhiều | Nhiều nhất | Ít |
| Bắt thiếu trường | Lúc chạy (`build()`) | Lúc biên dịch | Lúc chạy, nếu bạn tự viết kiểm tra |
| Rủi ro | Quên kiểm tra | Phức tạp | Bẫy mặc định, entity JPA |

## 7. Góc phỏng vấn

:::interview "Builder giải quyết vấn đề gì? Vì sao tốt hơn constructor nhiều tham số hay setter?"
Constructor nhiều tham số dễ truyền đảo các tham số cùng kiểu và buộc truyền `null` cho tham số tuỳ chọn; setter đọc rõ nhưng làm object mutable, có thể bị dùng khi mới set một nửa. Builder gom tham số theo tên, `build()` kiểm tra mọi invariant một lần rồi tạo object bất biến. Điểm cộng: nêu bẫy Lombok (`@Builder.Default`, entity JPA mất constructor mặc định) và việc Lombok không kiểm tra gì. Bị trừ điểm: chỉ nói "cho code đẹp hơn".
:::

:::interview "Step builder là gì, khi nào đáng dùng?"
Mỗi bước trả về một interface chỉ có method của bước kế tiếp, nên compiler ép gọi đủ các trường bắt buộc trước khi gọi được `build()`; lỗi thiếu trường chuyển từ lúc chạy sang lúc biên dịch. Đáng dùng cho API công khai hoặc object có vài trường bắt buộc dễ quên. Cái giá là nhiều interface hơn và khó đổi thứ tự bước về sau.
:::

## Key takeaways

- Builder gom tham số theo tên và tạo object trong build(), loại bỏ lỗi truyền đảo các tham số cùng kiểu.
- Giá trị thật của Builder là object bất biến và build() kiểm tra mọi invariant một lần.
- Step builder ép trường bắt buộc bằng kiểu, bắt lỗi thiếu trường lúc biên dịch.
- Lombok @Builder không kiểm tra gì, bỏ qua giá trị mặc định nếu thiếu @Builder.Default, và cần thêm constructor cho entity JPA.
- Object ít tham số dùng constructor hoặc record; builder là đồ dùng một lần, không chia sẻ giữa các thread.
