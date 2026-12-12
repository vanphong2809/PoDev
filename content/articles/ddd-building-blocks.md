---
id: art-ddd-building-blocks
slug: ddd-building-blocks
title: "DDD tactical phần 1: entity, value object, domain service, repository"
summary: "Áp dụng các khối DDD tactical vào code Java 21 / Spring Boot 3 hằng ngày: sửa anemic model và primitive obsession bằng Value Object, Rich Entity, Domain Service, Repository cho aggregate root và ánh xạ JPA chuẩn."
topic: solid-clean
subtopic: "DDD"
level: advanced
readTimeMin: 26
tags: [ddd, entity, value-object, domain-service, repository, factory, rich-domain-model, jpa]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-21, q-solid-clean-25, q-solid-clean-26]
relatedArticles: [hexagonal-architecture-spring, ddd-aggregates-domain-events, design-principles-coupling-cohesion, ddd-strategic-design, composite-pattern]
---

Khi nhắc tới Domain-Driven Design (DDD), nhiều người nghĩ ngay tới các khái niệm vĩ mô như bounded context hay microservices. Nhưng phần mang lại giá trị **ngay trong từng PR hằng tuần** lại là các **khối xây dựng tactical**: Value Object, Entity, Domain Service, Factory và Repository. Chúng trả lời đúng một câu hỏi thực chiến: *đặt luật nghiệp vụ ở đâu trong code Java để nó chỉ viết một lần, không bị một batch job nào đó lách qua, và người làm nghiệp vụ đọc tên hàm cũng hiểu*?

*(Đã quen định nghĩa Entity và Value Object? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem ánh xạ Java `record` với Hibernate 6.2+, bẫy `@ElementCollection`, bẫy `equals/hashCode` và cách dùng Spring Data đúng chuẩn DDD.)*

## 1. Bài toán thực tế và bản chất của DDD Tactical

### 1.1 Nỗi đau của anemic domain model và primitive obsession

Trong nhiều dự án Spring Boot, class `Order` chỉ là một túi dữ liệu đầy getter và setter (**anemic domain model** — mô hình thiếu máu), còn mọi luật nghiệp vụ nằm rải rác khắp các `@Service`:

```java
// TRƯỚC KHI ÁP DỤNG DDD: entity chỉ có getter/setter, primitive obsession, repository cho bảng con
@Service
public class AdminOrderService {
    private final OrderRepository orders;
    private final OrderLineRepository orderLines; // cho phép sửa thẳng bảng con!

    public void updateLine(Long orderId, Long lineId, long unitPrice, long qty, String email) {
        orderLines.deleteById(lineId);            // xoá dòng nhưng quên tính lại tổng tiền đơn!
        OrderEntity order = orders.findById(orderId).orElseThrow();
        order.setTotal(order.getTotal() + unitPrice * qty); // đổi chỗ unitPrice & qty vẫn compile!
        order.setContactEmail(email);             // "abc" cũng lọt thẳng xuống DB
        order.setFlag3(2);                        // không ai hiểu flag3 = 2 nghĩa là gì
        orders.save(order);
    }
}
```

Sau ba năm ở **ShopNow**, kiểu code này để lại bốn hậu quả rõ rệt:

- **Luật nghiệp vụ bị chép và lệch nhau:** quy tắc *"không sửa đơn đã thanh toán"* được viết ở `OrderService`, `AdminOrderService`, `PartnerImportService`; một job batch cập nhật giá quên mất dòng `if` này và âm thầm sửa 400 đơn đã thanh toán (số liệu minh hoạ).
- **Primitive obsession gây bug âm thầm:** truyền nhầm thứ tự `(price, quantity)` khi cả hai đều là `long` vẫn biên dịch xanh; tiền tính bằng `double` ở một hàm khuyến mãi bị lệch vài đồng; email chuẩn hoá chữ thường ở API đăng ký nhưng quên ở API cập nhật, sinh tài khoản trùng.
- **Sửa bảng con phá bất biến:** `OrderLineRepository.deleteById(...)` xoá thẳng dòng hàng mà không cập nhật `total` của `Order`, khiến tổng hiển thị và tổng chi tiết lệch nhau.
- **Hai thứ tiếng trong cùng một team:** vận hành nói *"giữ hàng"*, *"chốt đơn"*, còn trong code là `setFlag3(2)` và `processStep2()`.

### 1.2 Bản chất, Ubiquitous Language và bản đồ các khối xây dựng

**Domain-Driven Design** (Eric Evans, 2003) đặt **mô hình nghiệp vụ (domain model)** làm trung tâm, được thiết kế cùng chuyên gia nghiệp vụ dựa trên **Ubiquitous Language (ngôn ngữ chung)** — một khái niệm dùng đúng một từ duy nhất xuyên suốt từ cuộc họp, tài liệu, tên class/method cho tới bảng DB. Khi vận hành nói *"giữ hàng 15 phút"*, code có `Reservation`, `reserve()`, `expiresAt` thay vì `TempLock` hay `setFlag(2)`.

Phần **tactical** của DDD gom luật nghiệp vụ về đúng chỗ qua bảy khối xây dựng:

| Khối | Bản chất trong một câu | Ví dụ ShopNow |
|---|---|---|
| **Value Object** | Không định danh, bất biến, so sánh bằng giá trị, tự kiểm tra khi tạo | `Money`, `Email`, `Address`, `Quantity` |
| **Entity** | Có định danh tồn tại xuyên vòng đời, đổi trạng thái qua hành vi | `Order`, `Customer` |
| **Aggregate** | Cụm Entity + Value Object chia sẻ một bất biến chung, đổi qua Root | `Order` (root) + `OrderLine` |
| **Factory** | Đóng gói logic khởi tạo aggregate ở trạng thái luôn hợp lệ | `Order.place(...)`, `OrderFactory` |
| **Domain Service** | Luật nghiệp vụ không trạng thái cần dữ liệu từ nhiều đối tượng | `PricingService` |
| **Repository** | Ảo giác collection nạp và lưu cả aggregate root | `OrderRepository` |
| **Domain Event** | Ghi nhận sự việc nghiệp vụ đã xảy ra (thì quá khứ) | `OrderPlaced` |

Bài này tập trung vào Value Object, Entity, Factory, Domain Service và Repository; ranh giới Aggregate và Domain Event đi sâu ở bài [Aggregate và domain event](ddd-aggregates-domain-events).

**Mô hình tư duy đặt đúng luật vào đúng chỗ:**

```text
Luật về 1 đại lượng / định dạng?   -> Value Object (Money, Email)
Luật cần dữ liệu của 1 aggregate?  -> Aggregate Root (Order)
Luật cần nhiều aggregate / giá?    -> Domain Service (PricingService)
Điều phối, @Transactional, port?   -> Application Service
```

## 2. Value Object và Entity: từ kiểu nguyên thuỷ tới Rich Domain Model

### 2.1 Phân biệt Value Object và Entity theo câu hỏi nghiệp vụ

Đừng phân loại bằng cách nhìn xem có bảng DB riêng hay không. Hãy hỏi một câu duy nhất: **"Nếu hai đối tượng có mọi thuộc tính giống hệt nhau, chúng có phải là một không?"**

- Hai tờ `Money(450_000, VND)` hay hai địa chỉ giao hàng giống nhau trên đơn hàng có thể hoán đổi cho nhau — đó là **Value Object**.
- Hai khách hàng cùng tên *"Nguyễn Văn An"* vẫn là hai con người khác nhau; một đơn hàng đổi trạng thái từ `PLACED` sang `PAID` vẫn là cùng một đơn hàng — đó là **Entity**.
- Ngữ cảnh quyết định loại: `Address` trên đơn hàng thương mại điện tử là Value Object, nhưng trong hệ thống quản lý địa chính quốc gia thì một thửa đất/địa chỉ có mã định danh và lịch sử biến động nên là Entity. **Mặc định hãy ưu tiên Value Object**; chỉ biến thành Entity khi nghiệp vụ thực sự cần theo dõi danh tính xuyên vòng đời.

### 2.2 Viết Value Object gọn bằng Java 21 `record` và Rich Entity

**Value Object** có bốn đặc tính bắt buộc: (1) không có định danh, (2) **bất biến** (mọi phép toán trả object mới), (3) **tự kiểm tra ngay khi khởi tạo** (không thể tồn tại `Email` sai định dạng hay `Quantity <= 0`), và (4) mang hành vi thuộc về khái niệm đó. Với Java 16/21, `record` kèm compact constructor cho bạn `equals`, `hashCode` theo giá trị và tính bất biến chỉ trong vài dòng:

```java
public record Money(BigDecimal amount, Currency currency) implements Comparable<Money> {
    public static final Money ZERO_VND = vnd(0);

    public Money {
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(amount, "amount");
        if (amount.signum() < 0) throw new IllegalArgumentException("Số tiền âm: " + amount);
        amount = amount.setScale(currency.getDefaultFractionDigits(), RoundingMode.HALF_UP);
    }

    public static Money vnd(long amount) {
        return new Money(BigDecimal.valueOf(amount), Currency.getInstance("VND"));
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(amount.add(other.amount), currency);
    }

    public Money times(Quantity q) {
        return new Money(amount.multiply(BigDecimal.valueOf(q.value())), currency);
    }

    public Money min(Money other) {
        return compareTo(other) <= 0 ? this : other;
    }

    @Override
    public int compareTo(Money o) {
        requireSameCurrency(o);
        return amount.compareTo(o.amount);
    }

    private void requireSameCurrency(Money o) {
        if (!currency.equals(o.currency)) throw new CurrencyMismatchException(currency, o.currency);
    }
}
```

Tương tự, `Quantity`, `Email` và định danh kiểu mạnh `OrderId` chặn toàn bộ lỗi đảo tham số hay dữ liệu rác ngay lúc biên dịch và lúc khởi tạo:

```java
public record Quantity(int value) {
    public Quantity {
        if (value <= 0 || value > 999) {
            throw new InvalidQuantityException(value);
        }
    }
}

public record Email(String value) {
    private static final Pattern FORMAT = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public Email {
        value = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        if (value == null || !FORMAT.matcher(value).matches()) {
            throw new InvalidEmailException(value);
        }
    }
}

public record OrderId(UUID value) { // tránh truyền nhầm CustomerId vào chỗ cần OrderId
    public static OrderId newId() { return new OrderId(UUID.randomUUID()); }
}
```

Với **Rich Entity**, không có setter công khai cho trạng thái hay tổng tiền. Mọi thay đổi đi qua method mang tên nghiệp vụ để tự bảo vệ **invariant (bất biến)** — những điều kiện luôn phải đúng ở mọi thời điểm. Sơ đồ dưới đây cho thấy luồng thêm dòng hàng trong mô hình rich:

```flow
title: Rich Domain Model: Order tự bảo vệ bất biến khi thêm dòng hàng
actors: ChangeOrderService, Order (root), OrderLine, Money (value object)
ChangeOrderService -> Order (root): addLine(sku, qty, unitPrice) | Application service chỉ ra lệnh theo ngôn ngữ nghiệp vụ.
Order (root) -> Order (root): kiểm tra status == PLACED và lines.size() < 50 | Mọi bất biến gom về đúng một chỗ.
Order (root) -> OrderLine: new OrderLine(sku, qty, unitPrice) | Quantity đã bảo đảm > 0 từ lúc tạo.
OrderLine -> Money (value object): unitPrice.times(qty)
Money (value object) --> OrderLine: subtotal (Money bất biến mới)
Order (root) -> Order (root): cập nhật lines; total() luôn tính từ lines | Không có setTotal(), tổng không bao giờ lệch.
Order (root) --> ChangeOrderService: hoàn tất (hoặc ném IllegalOrderStateException)
note: Mọi kênh (Web, Admin, Batch Job) đều đi qua addLine(), không ai lách qua luật được
```

Cài đặt `Order` với **Factory method** tách biệt tạo mới (`place`) và khôi phục từ DB (`restore`), giúp constructor hoàn toàn `private`:

```java
public final class Order {
    private static final int MAX_LINES = 50;
    private final OrderId id;
    private final CustomerId customerId;
    private final List<OrderLine> lines = new ArrayList<>();
    private OrderStatus status;

    private Order(OrderId id, CustomerId customerId, OrderStatus status) {
        this.id = id;
        this.customerId = customerId;
        this.status = status;
    }

    public static Order place(CustomerId customerId, List<NewLine> newLines) {
        if (newLines == null || newLines.isEmpty()) throw new EmptyOrderException();
        Order order = new Order(OrderId.newId(), customerId, OrderStatus.PLACED);
        newLines.forEach(l -> order.addLine(l.sku(), l.quantity(), l.unitPrice()));
        return order;
    }

    public void addLine(Sku sku, Quantity quantity, Money unitPrice) {
        requireStatus(OrderStatus.PLACED, "addLine");
        if (lines.size() >= MAX_LINES) throw new TooManyLinesException(id, MAX_LINES);
        lines.add(new OrderLine(OrderLineId.newId(), sku, quantity, unitPrice));
    }

    public void removeLine(OrderLineId lineId) {
        requireStatus(OrderStatus.PLACED, "removeLine");
        if (lines.size() == 1) throw new EmptyOrderException();
        lines.removeIf(l -> l.id().equals(lineId));
    }

    public Money total() {
        return lines.stream().map(OrderLine::subtotal).reduce(Money.ZERO_VND, Money::plus);
    }

    private void requireStatus(OrderStatus expected, String action) {
        if (status != expected) throw new IllegalOrderStateException(id, status, action);
    }
}
```

*(Khi việc khởi tạo aggregate cần thêm thông tin ngoài như sinh mã đơn theo chuỗi số cửa hàng hay lấy giá hiện hành, tách thành một class `OrderFactory` riêng thay vì nhồi dependency vào static method trên `Order`.)*

### 2.3 Ánh xạ Value Object với JPA/Hibernate 6.2+ và kiểm thử domain

Nếu bạn áp dụng trường phái thực dụng (dùng `@Entity` ngay trên domain cho phần không cần tách mapper riêng, xem [Hexagonal Architecture](hexagonal-architecture-spring)), Hibernate 6.2+ (đi kèm Spring Boot 3.1+) đã hỗ trợ ánh xạ trực tiếp Java `record` làm **`@Embeddable`**:

```java
@Embeddable
public record Address(String street, String district, String city) {}

@Converter(autoApply = true)
public class EmailConverter implements AttributeConverter<Email, String> {
    @Override
    public String convertToDatabaseColumn(Email email) {
        return email == null ? null : email.value();
    }

    @Override
    public Email convertToEntityAttribute(String value) {
        return value == null ? null : new Email(value);
    }
}

@Entity
@Table(name = "orders")
public class OrderEntity {
    @EmbeddedId
    private OrderId id;

    @Embedded
    @AttributeOverrides({
        @AttributeOverride(name = "street", column = @Column(name = "ship_street")),
        @AttributeOverride(name = "city", column = @Column(name = "ship_city"))
    })
    private Address shippingAddress;

    @Convert(converter = EmailConverter.class)
    private Email contactEmail;
}
```

Ba lưu ý quan trọng khi ánh xạ Value Object với JPA và JSON:

- **Danh sách Value Object — cẩn thận `@ElementCollection`:** khi bạn thêm hoặc xoá 1 phần tử trong `@ElementCollection` không có `@OrderColumn`, Hibernate thường **chạy `DELETE` xoá sạch toàn bộ bảng phụ rồi `INSERT` lại tất cả phần tử**. Chỉ dùng `@ElementCollection` cho danh sách rất nhỏ, ít thay đổi; nếu không cần query từng field bên trong, lưu thành cột JSON bằng `@JdbcTypeCode(SqlTypes.JSON)` của Hibernate 6 gọn và nhanh hơn nhiều.
- **Giữ tương thích JSON cho API cũ:** gắn `@JsonValue` trên `Email.value()` và `@JsonCreator` để JSON trả về vẫn là `"email": "an@shopnow.vn"` thay vì object lồng `{"value": "..."}`, hoặc map rõ ở DTO tầng web.
- **Đưa Value Object vào hệ thống đang chạy:** đừng đập đi sửa 200 file trong một PR. Hãy tạo `Money`/`Email` kèm test trước → thêm method song song (`Money totalMoney()`) và đánh dấu `@Deprecated` hàm cũ → chuyển dần nơi gọi → với `Email`, chạy SQL tìm dữ liệu rác (`WHERE email !~ '...'`) làm sạch trước khi bật `EmailConverter`.

Vì domain model hoàn toàn thuần Java, unit test đọc như bản đặc tả nghiệp vụ và chạy trong vài mili-giây:

```java
class OrderTest {
    @Test
    void cannotAddLineAfterOrderIsPaid() {
        Order order = Order.place(CUSTOMER_ID, List.of(sampleLine("SKU-1", 1, 450_000)));
        order.markPaid();

        assertThatThrownBy(() -> order.addLine(new Sku("SKU-2"), new Quantity(1), Money.vnd(100_000)))
            .isInstanceOf(IllegalOrderStateException.class);
    }

    @Test
    void totalAlwaysEqualsSumOfLinesAfterRemoval() {
        Order order = Order.place(CUSTOMER_ID, List.of(
            sampleLine("SKU-1", 2, 450_000),
            sampleLine("SKU-2", 1, 100_000)));
        order.removeLine(order.lines().get(1).id());

        assertThat(order.total()).isEqualTo(Money.vnd(900_000));
    }
}
```

Với các bất biến tài chính quan trọng (như làm tròn, cộng trừ `Money`, chuyển trạng thái `Order`), bạn có thể bổ sung **property-based testing** (thư viện `jqwik`) để sinh hàng nghìn chuỗi thao tác ngẫu nhiên kiểm chứng bất biến luôn giữ vững.

## 3. Domain Service, Application Service và Specification

Không phải luật nghiệp vụ nào cũng thuộc về riêng một Entity. Ví dụ tính báo giá cuối cùng của đơn hàng cần cùng lúc: `Order` (các dòng hàng), `MemberTier` (hạng thành viên của khách) và danh sách `ActiveCampaign` (chiến dịch khuyến mãi). Ép vào `Order` sẽ làm `Order` phải biết quá nhiều khái niệm ngoài; bỏ vào `PlaceOrderService` sẽ trộn lẫn luật nghiệp vụ với điều phối transaction. Đó là chỗ của **Domain Service**:

| Tiêu chí | Domain Service (`PricingService`) | Application Service (`QuoteOrderService`) |
|---|---|---|
| Trách nhiệm | Luật nghiệp vụ cần nhiều đối tượng / aggregate | Điều phối use case: nạp DB, gọi domain, lưu, bắn event |
| Ngôn ngữ & tên | Theo khái niệm nghiệp vụ (`PricingService`, `TransferPolicy`) | Theo ca sử dụng (`PlaceOrderService`, `CancelOrderService`) |
| Phụ thuộc | Chỉ domain object và interface thuần của domain | Repository, outbound port, Domain Service |
| Transaction / Security | Không biết gì về `@Transactional` hay Spring Security | Quyết định ranh giới transaction và phân quyền |

```java
// Domain Service: thuần Java, không annotation Spring, cực dễ unit test
public class PricingService {
    private final List<DiscountRule> rules;

    public PricingService(List<DiscountRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public PriceBreakdown priceFor(Order order, MemberTier tier, List<ActiveCampaign> campaigns) {
        Money subtotal = order.total();
        Money discount = rules.stream()
            .map(rule -> rule.discountFor(order, tier, campaigns))
            .max(Comparator.naturalOrder())
            .orElse(Money.ZERO_VND)
            .min(subtotal); // bất biến: giảm giá không bao giờ vượt tổng tiền hàng
        return new PriceBreakdown(subtotal, discount, subtotal.minus(discount));
    }
}
```

Application Service lúc này trở nên cực mỏng, chỉ làm nhiệm vụ nạp dữ liệu rồi uỷ quyền cho domain:

```java
@Transactional(readOnly = true)
public PriceBreakdown quote(OrderId orderId) {
    Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    MemberTier tier = customers.tierOf(order.customerId());
    List<ActiveCampaign> campaigns = campaignCatalog.activeAt(clock.instant());
    return pricing.priceFor(order, tier, campaigns);
}
```

**Specification — đặt tên cho điều kiện nghiệp vụ lặp lại:** khi cùng một biểu thức điều kiện (như *"đơn trên 300.000đ, thuộc khu vực nội thành và không phải hàng cồng kềnh"*) lặp đi lặp lại trong nhiều `if`, hãy đóng gói thành một **Specification** có tên trong ngôn ngữ chung (`FreeShippingEligibility`) với hàm `isSatisfiedBy(Order)` và kết hợp được qua `and`, `or`, `not` (cấu trúc [Composite pattern](composite-pattern)). Đừng nhầm với `org.springframework.data.jpa.domain.Specification<T>` của Spring Data JPA: interface của Spring Data là công cụ dựng Criteria query ở tầng persistence; nó có thể làm **bản cài đặt** khi cần lọc trực tiếp ở DB, còn quy tắc nghiệp vụ cốt lõi vẫn thuộc domain.

## 4. Repository cho Aggregate Root trong Spring Data JPA và JDBC

**Repository trong DDD** mang lại ảo giác như một **collection trong bộ nhớ** chứa các **Aggregate Root** — bạn chỉ có `OrderRepository`, tuyệt đối **không tạo `OrderLineRepository`**. Nếu tồn tại `OrderLineRepository`, một service hay batch job bất kỳ có thể sửa/xoá thẳng `OrderLine` và bỏ qua toàn bộ kiểm tra bất biến nằm trong `Order.addLine()` / `Order.removeLine()`.

Sơ đồ dưới đây cho thấy luồng chuẩn khi chỉnh sửa một entity con bên trong aggregate:

```flow
title: Repository nạp cả aggregate, mọi thay đổi đi qua root
actors: CancelLineService, OrderRepository, Order (root), Database
CancelLineService -> OrderRepository: findById(orderId)
OrderRepository -> Database: SELECT orders JOIN order_lines WHERE id = ? | @EntityGraph nạp đủ cụm trong 1 câu query.
OrderRepository --> CancelLineService: Order (kèm toàn bộ lines) | Root có đủ thông tin để kiểm tra bất biến.
CancelLineService -> Order (root): removeLine(lineId) | Không có repository cho OrderLine.
Order (root) --> CancelLineService: xong (kiểm tra trạng thái & không để đơn rỗng)
CancelLineService -> OrderRepository: save(order)
OrderRepository -> Database: DELETE order_lines; UPDATE orders SET total=?, version=version+1 | Lưu nguyên khối trong cùng tx.
```

### 4.1 Dùng Spring Data mà vẫn giữ đúng chuẩn DDD

`JpaRepository<T, ID>` là công cụ hạ tầng tiện lợi nhưng phơi bày hơn 20 method (`deleteAll`, `findAll` không phân trang, `flush`) và làm lộ kiểu JPA. Bạn có hai cách dùng Spring Data sạch sẽ:

1. **Tách interface thuần ở domain + adapter JPA** (khi dùng [Hexagonal Architecture](hexagonal-architecture-spring)): domain định nghĩa `OrderRepository` chỉ có 3 method nghiệp vụ (`findById`, `findAwaitingPaymentPlacedBefore`, `save`), còn `SpringDataOrders extends JpaRepository` là chi tiết package-private trong adapter.
2. **Thoả hiệp gọn nhẹ bằng `Repository<Order, OrderId>`:** kế thừa trực tiếp marker interface `org.springframework.data.repository.Repository` (không phải `JpaRepository` hay `CrudRepository`) và chỉ khai báo đúng các method nghiệp vụ cần dùng — vừa giảm boilerplate vừa giữ ISP và ranh giới aggregate root:

```java
public interface OrderRepository extends Repository<Order, OrderId> {
    @EntityGraph(attributePaths = "lines")
    Optional<Order> findById(OrderId id);

    List<Order> findAwaitingPaymentPlacedBefore(Instant cutoff);

    Order save(Order order);
}
```

Lưu ý hai chi tiết quan trọng khi kết hợp với hệ sinh thái Spring Data:

- **Truy vấn đọc/báo cáo đặt ở đâu?** Đừng nhét các hàm trả DTO danh sách, lọc phân trang 10 tiêu chí hay báo cáo doanh thu vào `OrderRepository` của aggregate — màn hình đọc không cần nạp cả cây aggregate. Hãy tách sang một `OrderQueryRepository` / read model dùng projection (`select new ...`) hoặc SQL thuần (CQRS nhẹ).
- **Spring Data JDBC xử lý aggregate khác JPA ra sao?** Nếu bạn thiết kế đúng theo DDD (aggregate nhỏ, tham chiếu aggregate khác bằng `AggregateReference<Customer, UUID>` / ID thay vì `@ManyToOne`, không lazy loading), **Spring Data JDBC** khớp với DDD tự nhiên hơn JPA rất nhiều: không có Persistence Context phức tạp hay proxy lazy, mỗi lần `findById()` luôn nạp trọn cả cây aggregate và `save()` luôn lưu trọn cả aggregate — đúng hệt định nghĩa Repository của Eric Evans. (Spring Data cũng cung cấp `AbstractAggregateRoot` hỗ trợ phát domain event khi `save()` và thư viện jMolecules giúp đánh dấu `@AggregateRoot`, `@ValueObject` để ArchUnit kiểm tra.)

## 5. Bẫy thường gặp và over-engineering

### 5.1 Viết `equals`/`hashCode` của JPA Entity theo ID tự tăng từ DB

- **Triệu chứng:** Thêm hai `OrderLine` mới (chưa lưu DB) vào một `HashSet` nhưng kích thước chỉ còn 1; hoặc thêm entity vào `Set`, gọi `save()` xong thì `set.contains(entity)` trả về `false`.
- **Nguyên nhân:** Với `@GeneratedValue(IDENTITY)`, `id` là `null` trước khi lưu nên hai entity mới bị coi là bằng nhau; sau khi lưu `id` đổi sang số mới làm thay đổi `hashCode()`, khiến object "lạc mất" trong `HashSet`.
- **Cách phát hiện:** Rà các `@Entity` có gắn `@Data` của Lombok (sinh `equals`/`hashCode` trên mọi field, cực kỳ nguy hiểm với JPA proxy và lazy collection) hoặc dùng `Objects.hash(id)` với `@GeneratedValue`.
- **Cách sửa:** Tốt nhất sinh **UUID định danh ngay ở tầng ứng dụng** trong constructor/factory (`OrderId.newId()`) để `id` luôn khác `null` và bất biến từ lúc tạo. Nếu bắt buộc dùng ID sinh bởi DB, `hashCode()` trả về hằng số theo class (`getClass().hashCode()`), còn `equals()` chỉ trả `true` khi `id != null && Objects.equals(id, other.id)`.

### 5.2 Value Object có setter hoặc dùng `double` cho tiền

- **Triệu chứng:** Đổi địa chỉ giao hàng của đơn A làm đổi lây sang địa chỉ mặc định của khách hàng; hoặc hoá đơn có VAT bị lệch 1–2 đồng khi tính tổng hàng nghìn đơn.
- **Nguyên nhân:** Tạo class `Address` mutable có setter rồi gán tham chiếu chung giữa hai entity; dùng `double`/`float` gây sai số nhị phân dấu phẩy động.
- **Cách phát hiện:** Tìm `double` / `float` cho field chứa `price`, `amount`, `tax`, `total` và rà setter trên các class `@Embeddable`.
- **Cách sửa:** Viết mọi Value Object bằng Java `record` bất biến; dùng `BigDecimal` với `scale` + `RoundingMode` cố định hoặc `long` theo đơn vị tiền tệ nhỏ nhất (đồng/xu).

### 5.3 Domain Service hút hết luật nghiệp vụ (Anemic quay lại)

- **Triệu chứng:** `OrderDomainService` dài 900 dòng chứa `validateOrder()`, `calculateOrderTotal()`, `cancelOrder()`, còn class `Order` lại trống rỗng chỉ có getter/setter.
- **Nguyên nhân:** Thói quen lập trình thủ tục khiến dev thấy đặt mọi thứ vào class `*Service` dễ hơn là suy nghĩ xem hành vi thuộc về object nào.
- **Cách phát hiện:** Mở class `Order` thấy không có method hành vi nào, chỉ thấy getter/setter, trong khi `OrderDomainService` nhận duy nhất tham số `Order` và liên tục gọi `order.get...()` (smell Feature Envy).
- **Cách sửa:** Đẩy mọi luật chỉ dùng dữ liệu nội bộ của `Order` về làm method của `Order`; chỉ giữ lại ở Domain Service những quy tắc thực sự cần phối hợp nhiều aggregate hoặc dữ liệu tham chiếu bên ngoài.

:::pitfall Bật `AttributeConverter` kiểm tra chặt trên dữ liệu cũ bẩn
Khi bạn đưa `Email` (có regex validate trong compact constructor) vào hệ thống đã chạy 3 năm, các bản ghi rác trong DB như `"khach-hang-cu"` hay `""` sẽ lập tức làm `findById()` ném `InvalidEmailException` và gây lỗi 500 trên production. Luôn chạy query kiểm tra và migration dọn sạch (hoặc chuẩn hoá) dữ liệu bẩn **trước** khi deploy converter kiểm tra chặt.
:::

## 6. Trade-off và khi nào không dùng

Rich domain model và các khối DDD tactical tốn công thiết kế ban đầu hơn so với CRUD đơn giản. Chúng chỉ sinh lời cao ở vùng **core subdomain** có luật nghiệp vụ dày đặc và thay đổi liên tục.

| Khía cạnh | Anemic Model (Tránh) | Transaction Script (Cho CRUD) | **Rich Domain Model (Cho lõi phức tạp)** |
|---|---|---|---|
| **Vị trí luật nghiệp vụ** | Rải rác trong nhiều service, dễ lệch | Gọn trong từng hàm use case | Đóng gói trong Value Object, Entity, Domain Service |
| **Bảo vệ bất biến** | Phụ thuộc từng dev nhớ viết `if` | Tốt khi mỗi bảng chỉ có 1–2 luồng ghi | Mạnh nhất: không thể tạo/sửa object sai trạng thái |
| **Độ dễ unit test** | Khó, phải dựng nhiều mock service | Trung bình | Cực cao: test thuần Java không cần Spring hay DB |
| **Phù hợp khi** | Không bao giờ là mục tiêu thiết kế | Màn hình CRUD, bảng danh mục, cấu hình | Đơn hàng, thanh toán, tồn kho, tính giá, ví tiền |

Cây quyết định nhanh khi thiết kế một khái niệm mới trong codebase:

```text
Hai object cùng giá trị, không ID?     -> Value Object (record)
Cần theo dõi danh tính xuyên đời?      -> Entity (ID kiểu mạnh)
Luật chỉ dùng dữ liệu của 1 cụm?       -> Method trên Aggregate Root
Luật cần nhiều aggregate / bảng giá?   -> Domain Service thuần Java
Điều phối nạp/lưu, @Transactional?     -> Application Service
Màn hình danh sách, lọc, báo cáo?      -> Read model / projection
CRUD bảng cấu hình đơn giản?           -> Transaction script (bỏ DDD)
```

## 7. Vận hành production

Thiết kế domain model ảnh hưởng trực tiếp tới hiệu năng DB và khả năng chẩn đoán sự cố trên production:

- **Giám sát chi phí nạp aggregate:** vì Repository nạp trọn cụm aggregate, một `Order` có vài trăm dòng hoặc nhầm kéo thêm quan hệ ngoài sẽ làm p99 của `findById()` tăng vọt. Theo dõi số câu SQL và thời gian thực thi từng method repository qua datasource-proxy trong test và `pg_stat_statements` trên DB.
- **Đo metric cho exception nghiệp vụ:** các lỗi như `IllegalOrderStateException`, `TooManyLinesException`, `InvalidQuantityException` không phải lỗi hệ thống 500 mà là tín hiệu nghiệp vụ — đếm metric theo loại exception giúp phát hiện sớm bug từ app mobile/đối tác gửi sai trạng thái.
- **Migration an toàn cho `@Embeddable`:** khi thay đổi cấu trúc một Value Object nhúng (ví dụ tách `Address.district` thành `districtCode` và `districtName`), luôn dùng chiến lược **expand-and-contract** (thêm cột mới → deploy bản ghi cả cũ và mới → backfill → chuyển đọc cột mới → xoá cột cũ) để không gãy rolling deployment.
- **Lọc dữ liệu bẩn có kiểm soát:** nếu chưa thể dọn 100% dữ liệu cũ trước khi áp Value Object chặt, ghi metric/log cảnh báo cho các bản ghi không chuẩn ở adapter thay vì để cả batch job chết giữa chừng.
- **Tracing theo tên nghiệp vụ:** gắn span tên theo use case và hành vi domain (`order.addLine`, `pricing.quote`) để đọc trace production khớp với ngôn ngữ vận hành.

## 8. Checklist khi Review PR

Rà nhanh 6 điểm sau khi review PR liên quan tới tầng domain và persistence:

- **Có field `double`/`float` cho tiền hoặc nhiều tham số `String`/`long` đứng cạnh nhau không?** Đề xuất gom thành Value Object (`Money`, `Quantity`, `Email`, `OrderId`).
- **Class `@Entity` có gắn Lombok `@Data` hoặc mở setter cho `status`, `total` không?** Yêu cầu bỏ `@Data` trên JPA entity (dễ gãy `equals`/`hashCode` và lazy loading) và thay setter bằng method mang hành vi nghiệp vụ.
- **PR có tạo mới `*LineRepository` hay `*ItemRepository` cho một entity con không?** Chặn ngay; mọi thao tác ghi trên entity con phải đi qua Aggregate Root.
- **Có dùng `@ElementCollection` cho danh sách có thể lớn hoặc hay thêm/xoá không?** Cảnh báo hành vi xoá-toàn-bộ-rồi-chèn-lại của Hibernate; đề xuất entity con hoặc cột JSON.
- **Method mới trong `OrderRepository` có đang trả về DTO màn hình báo cáo không?** Tách sang `OrderQueryRepository` dùng projection thay vì làm phình repository của aggregate.
- **Domain Service có đang ôm `@Transactional` hoặc gọi `OrderRepository` không?** Chuyển điều phối transaction và IO về Application Service để Domain Service giữ thuần Java dễ test.

## 9. Góc phỏng vấn

:::interview "Value object là gì? Phân biệt Entity và Value Object trong DDD và cách ánh xạ với JPA."
**Trả lời mẫu:**
- **Entity** được nhận diện bằng **danh tính (identity)** tồn tại xuyên suốt vòng đời dù thuộc tính đổi (`Order`, `Customer`); `equals`/`hashCode` so theo ID; thay đổi trạng thái qua method nghiệp vụ bảo vệ bất biến.
- **Value Object** không có danh tính, được nhận diện bằng **giá trị**, **bất biến**, **tự kiểm tra ngay khi tạo** và chứa hành vi của khái niệm đó (`Money`, `Email`, `Address`, `Quantity`). Dùng Java `record` với compact constructor là cách gọn nhất để trị *primitive obsession* (tránh nhầm thứ tự tham số `long`, tránh sai số `double`, gom luật chuẩn hoá email về một chỗ).
- **Ánh xạ JPA:** Value Object nhiều cột dùng `@Embeddable` + `@Embedded` (Hibernate 6.2+ hỗ trợ trực tiếp Java `record`, đổi tên cột qua `@AttributeOverride`); Value Object một cột (`Email`, `OrderId`) dùng `AttributeConverter`; danh sách giá trị không cần query từng field ưu tiên cột JSON (`@JdbcTypeCode(SqlTypes.JSON)`).

**Follow-up hay gặp:**
- *"`equals` và `hashCode` của JPA Entity nên viết thế nào để không lỗi với `HashSet`?"* → Tốt nhất sinh UUID ngay ở ứng dụng lúc tạo object (`OrderId.newId()`) để ID luôn khác `null` và bất biến. Nếu bắt buộc dùng `@GeneratedValue` từ DB, `hashCode()` trả hằng số theo class và `equals()` chỉ so khi `id != null` (tuyệt đối không dùng Lombok `@Data` trên `@Entity`).
- *"Vì sao `@ElementCollection` không hợp với danh sách lớn?"* → Khi thêm/xoá phần tử trên `@ElementCollection` thông thường, Hibernate sinh câu `DELETE` xoá toàn bộ các dòng của collection rồi `INSERT` lại từ đầu, rất tốn IO và lock; danh sách lớn nên là entity con có ID riêng hoặc lưu cột JSON.

**Bị trừ điểm:** gọi Value Object là "DTO"; để Value Object có setter; dùng `double` cho tiền; hoặc đặt `@Id` tự tăng cho mọi đối tượng kể cả địa chỉ hay số tiền.
:::

:::interview "Repository trong DDD khác Spring Data repository thế nào? 'Repository cho aggregate root' nghĩa là gì?"
**Trả lời mẫu:**
- **Repository trong DDD** tạo ảo giác một collection chứa các **Aggregate Root**: giao diện đặt ở domain, nói ngôn ngữ nghiệp vụ (`findAwaitingPaymentPlacedBefore`), luôn nạp và lưu nguyên cụm aggregate.
- **"Repository cho aggregate root"** nghĩa là chỉ có `OrderRepository`, tuyệt đối không có `OrderLineRepository`. Nếu cho phép truy cập thẳng `OrderLine`, code bên ngoài có thể xoá hoặc thêm dòng hàng vào đơn đã thanh toán, phá vỡ toàn bộ bất biến mà `Order` bảo vệ.
- **Spring Data** là công cụ cài đặt. Thay vì để tầng nghiệp vụ phụ thuộc `JpaRepository` (lộ hàng chục hàm thừa như `deleteAll`, `findAll`), ta tách interface domain và bọc Spring Data bên trong adapter, hoặc kế thừa `Repository<Order, OrderId>` và chỉ khai báo đúng method cần dùng.

**Follow-up hay gặp:**
- *"Các câu query cho màn hình danh sách, tìm kiếm phức tạp hay báo cáo nên đặt ở đâu?"* → Không nhét vào `OrderRepository` của aggregate vì sẽ ép nạp thừa cả cây entity và phình interface. Tách sang `OrderQueryRepository` / read model riêng, chạy projection (`select new ...`) hoặc SQL trực tiếp trong `@Transactional(readOnly = true)`.
- *"Spring Data JDBC xử lý aggregate khác Spring Data JPA thế nào?"* → Spring Data JPA có Persistence Context, lazy loading, dirty checking và cho phép quan hệ `@ManyToOne` giữa các aggregate nên dễ vô tình phá ranh giới. Spring Data JDBC thiết kế trực tiếp theo DDD: không có lazy loading hay cache cấp 1, mỗi lần load/save luôn xử lý trọn một cây aggregate và ép tham chiếu aggregate khác qua ID (`AggregateReference`).

**Bị trừ điểm:** tạo một `JpaRepository` cho mỗi bảng trong database; trả thẳng DTO màn hình từ repository của aggregate; hoặc cho phép service sửa trực tiếp entity con rồi gọi `save` của con.
:::

## Key takeaways

- Rich domain model đặt luật nghiệp vụ cạnh dữ liệu nó bảo vệ trong Entity, Value Object và Domain Service, tránh để luật rải rác và lệch nhau giữa các service.
- Value Object (viết gọn bằng Java `record`) bất biến, tự kiểm tra khi tạo và trị tận gốc primitive obsession (`Money`, `Email`, `Quantity`, `OrderId`).
- Ánh xạ Value Object với Hibernate 6.2+ bằng `@Embeddable` record hoặc `AttributeConverter`, tránh `@ElementCollection` cho list lớn và dọn dữ liệu bẩn trước.
- Domain Service giữ luật cần nhiều đối tượng và hoàn toàn thuần Java; Application Service chỉ điều phối nạp/lưu và quản lý `@Transactional`.
- Chỉ tạo Repository cho Aggregate Root (cấm repository cho bảng con), còn truy vấn báo cáo/danh sách hãy tách sang read model projection riêng.
