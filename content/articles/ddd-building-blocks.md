---
id: art-ddd-building-blocks
slug: ddd-building-blocks
title: "DDD tactical phần 1: entity, value object, domain service, repository"
summary: "Các khối xây dựng của DDD: ngôn ngữ chung, entity, value object bất biến tự kiểm tra, domain service, repository cho aggregate root, factory; anemic và rich model; ánh xạ JPA bằng embeddable, converter."
topic: solid-clean
subtopic: "DDD"
level: advanced
readTimeMin: 28
tags: [ddd, entity, value-object, domain-service, repository, factory, rich-domain-model, jpa]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-21, q-solid-clean-25, q-solid-clean-26]
relatedArticles: [hexagonal-architecture-spring, ddd-aggregates-domain-events, design-principles-coupling-cohesion, ddd-strategic-design, composite-pattern]
---

Domain-Driven Design (DDD) thường được nhắc tới với những từ lớn như bounded context, microservices; nhưng phần dùng được ngay trong code mỗi ngày là các **khối xây dựng tactical**: entity, value object, domain service, repository, factory. Chúng trả lời một câu hỏi rất cụ thể: **luật nghiệp vụ nên nằm ở đâu** trong code Java, để nó được viết một lần, được bảo vệ, và đọc được bằng ngôn ngữ của người làm nghiệp vụ. Phỏng vấn Senior hay hỏi "entity khác value object thế nào", "repository trong DDD khác Spring Data repository ra sao"; câu trả lời tốt luôn đi kèm ví dụ ánh xạ thực tế với JPA.

## 1. Tổng quan: DDD tactical là gì và tại sao cần

Mục này trả lời: luật nghiệp vụ rải rác gây ra vấn đề gì, và các khối xây dựng của DDD gom nó lại ra sao.

### 1.1 Vấn đề cần giải quyết

Mô hình đơn hàng của **ShopNow** là "anemic" (thiếu máu): class `Order` chỉ có field, getter, setter; mọi luật nằm ở các service. Hệ quả sau ba năm:

- **Luật bị chép và lệch**: "không thêm dòng hàng vào đơn đã thanh toán" được kiểm tra ở `OrderService`, `AdminOrderService`, `PartnerImportService`; job batch đổi giá thì không kiểm tra, và đã sửa 400 đơn đã thanh toán.
- **Tiền là `long`, email là `String`**: một hàm nhận `(long price, long quantity)` bị gọi đảo tham số; email `"abc"` lọt vào database vì kiểm tra chỉ có ở form web; tổng tiền tính bằng `double` ở một chỗ và lệch vài đồng.
- **Repository theo bảng**: `OrderLineRepository` được gọi trực tiếp để xoá một dòng hàng mà không cập nhật tổng tiền của đơn; tổng hiển thị và tổng thật lệch nhau.
- **Người nghiệp vụ và lập trình viên nói hai thứ tiếng**: đội vận hành nói "giữ hàng", "chốt đơn"; code có `updateFlag3()` và `processStep2()`.

### 1.2 DDD tactical là gì

**Domain-Driven Design** (Eric Evans, sách cùng tên năm 2003) là cách thiết kế phần mềm xoay quanh **mô hình nghiệp vụ** (domain model) được xây cùng chuyên gia nghiệp vụ. Phần **tactical** là các khối xây dựng để biểu diễn mô hình đó trong code:

| Khối | Một câu | Ví dụ |
|---|---|---|
| **Entity** | Có định danh, sống qua nhiều trạng thái | `Order`, `Customer` |
| **Value object** | Không định danh, bất biến, so sánh bằng giá trị | `Money`, `Address`, `Email` |
| **Aggregate** | Nhóm entity và value object được bảo vệ chung một bất biến, có một gốc | `Order` cùng các `OrderLine` |
| **Domain service** | Luật nghiệp vụ không thuộc về riêng một entity nào | `PricingService` |
| **Repository** | Nạp và lưu cả aggregate như một bộ sưu tập | `OrderRepository` |
| **Factory** | Tạo aggregate phức tạp ở trạng thái hợp lệ | `Order.place(...)` |
| **Domain event** | Điều đã xảy ra trong nghiệp vụ | `OrderPlaced` |

Bài này đi sâu vào entity, value object, domain service, repository, factory. Aggregate và domain event có bài riêng: [Aggregate và domain event](ddd-aggregates-domain-events).

Hình dung một bộ hồ sơ bệnh án: **bệnh nhân** là entity (một người, dù cân nặng hay địa chỉ thay đổi); **huyết áp 120/80** là value object (hai lần đo cùng con số là như nhau, không cần định danh); **phác đồ điều trị** cần biết cả bệnh nhân lẫn danh mục thuốc nên là việc của **bác sĩ** (domain service); **phòng lưu trữ hồ sơ** (repository) trả về và cất cả bộ hồ sơ, không ai rút riêng một trang ra sửa. Phép so sánh dừng ở chỗ: trong code, "rút riêng một trang" chỉ là một lời gọi repository của bảng con, nên phải được thiết kế để không thể.

### 1.3 Dùng để làm gì

- Đặt luật nghiệp vụ ở **một** chỗ, cạnh dữ liệu nó bảo vệ (rich domain model).
- Thay kiểu nguyên thuỷ bằng kiểu có ý nghĩa, tự kiểm tra (value object).
- Giữ ngôn ngữ trong code trùng với ngôn ngữ của nghiệp vụ.
- Làm phần lõi của Hexagonal Architecture: domain là vòng trong cùng.

### 1.4 Vì sao chọn rich domain model (và khi nào không)

| | Anemic model + service | **Rich domain model** | Transaction script |
|---|---|---|---|
| Luật nằm ở | Rải trong service | Trong entity, value object, domain service | Một method mỗi use case |
| Bảo vệ bất biến | Phụ thuộc mọi service nhớ kiểm tra | Object không thể ở trạng thái sai | Trong từng script |
| Hợp khi | Gần như không bao giờ là lựa chọn có chủ đích | Nghiệp vụ phức tạp, nhiều luật | Nghiệp vụ đơn giản, ít luật |

**Khi nào không nên dùng DDD tactical đầy đủ:**

- Phần hệ thống chủ yếu CRUD (danh mục, cấu hình): transaction script hay layered đơn giản là đủ (Martin Fowler gọi đây là lựa chọn hợp lý cho nghiệp vụ đơn giản).
- Đội chưa có quyền tiếp cận chuyên gia nghiệp vụ: mô hình sẽ là đoán của lập trình viên, giá trị giảm nhiều.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Hexagonal Architecture](hexagonal-architecture-spring), [Composite pattern](composite-pattern).

- **Mục 2**: thuật ngữ.
- **Mục 3**: ngôn ngữ chung; entity và định danh; value object; domain service so với application service; repository theo aggregate root; factory; anemic so với rich (có sơ đồ động).
- **Mục 4**: viết `Money`, `Email`, `Order` giàu hành vi; ánh xạ value object với JPA; domain service tính giá; repository nạp và lưu cả aggregate; test domain.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: vận hành production.
- **Mục 8**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Ubiquitous language** | Ngôn ngữ chung của đội nghiệp vụ và đội kỹ thuật, dùng nhất quán cả trong code | "giữ hàng" là `reserve`, "chốt đơn" là `confirm` |
| **Domain model** | Mô hình các khái niệm và luật nghiệp vụ, biểu diễn bằng code | `Order`, `Money`, `PricingService` |
| **Identity** | Định danh không đổi suốt vòng đời entity | `OrderId` |
| **Invariant** | Điều luôn đúng với object hợp lệ | Tổng tiền bằng tổng các dòng; đơn đã thanh toán không thêm dòng |
| **Anemic domain model** | Entity chỉ có dữ liệu, luật nằm ở service (Martin Fowler gọi là anti-pattern khi nghiệp vụ phức tạp) | `Order` với getter/setter |
| **Aggregate root** | Entity gốc, cửa duy nhất để thay đổi aggregate | `Order` (không thay `OrderLine` trực tiếp) |
| **Application service** | Điều phối use case: nạp, gọi domain, lưu; không chứa luật nghiệp vụ | `PlaceOrderService` |
| **Domain service** | Luật nghiệp vụ không thuộc riêng entity nào, đặt tên theo nghiệp vụ | `PricingService` |

**Mô hình tư duy:** với mỗi luật nghiệp vụ, hỏi "**object nào có đủ thông tin để bảo vệ luật này**?". Nếu một entity có đủ, luật thuộc về entity. Nếu cần nhiều aggregate hoặc thông tin bên ngoài, luật thuộc về domain service. Application service chỉ điều phối.

## 3. Cơ chế hoạt động

Mục này giải thích từng khối xây dựng: nó là gì, phân biệt với khối gần nó thế nào, và hệ quả khi viết code.

### 3.1 Ubiquitous language: tên trong code là tên của nghiệp vụ

Ngôn ngữ chung không phải từ điển viết một lần, mà là kỷ luật: khi chuyên gia nghiệp vụ nói "giữ hàng 15 phút cho đơn chờ thanh toán", code có `Reservation`, `reserve()`, `expiresAt`, không có `TempLock` hay `setFlag(2)`. Ba quy tắc thực hành:

1. **Một khái niệm một từ**, dùng giống nhau trong cuộc họp, tài liệu, code, tên bảng.
2. **Khi từ trong code khác từ nghiệp vụ, đổi code** (hoặc thống nhất lại với nghiệp vụ); không giữ hai từ cho một khái niệm.
3. **Từ có nghĩa trong một ngữ cảnh**: "sản phẩm" của đội catalog (mô tả, ảnh) khác "sản phẩm" của đội kho (vị trí, số lượng). Ranh giới ngữ cảnh đó là bounded context, chủ đề của bài [DDD strategic design](ddd-strategic-design).

**Hệ quả thực tế:** khi người nghiệp vụ đọc được tên method và hiểu (`order.confirm()`, `reservation.extend(Duration.ofMinutes(15))`), nhiều lỗi hiểu sai yêu cầu lộ ra ngay ở bước review.

### 3.2 Entity: định danh và vòng đời

**Entity** là object được nhận biết bằng **định danh**, không bằng giá trị thuộc tính. Hai đơn hàng có cùng khách, cùng sản phẩm, cùng tổng tiền vẫn là hai đơn khác nhau; một đơn đổi địa chỉ giao hàng vẫn là đơn đó.

Đặc điểm và hệ quả trong Java:

1. **Định danh ổn định**: tạo khi entity ra đời (UUID sinh ở ứng dụng, hoặc id từ database), không đổi. Kiểu định danh riêng (`record OrderId(UUID value)`) tránh nhầm `OrderId` với `CustomerId`.
2. **`equals` và `hashCode` theo định danh**, không theo mọi field. Với entity JPA có id sinh bởi database, cần cẩn thận vì id là `null` trước khi lưu (mục 5).
3. **Vòng đời và trạng thái**: entity đi qua các trạng thái (đặt, thanh toán, giao) với luật chuyển trạng thái (xem [State pattern](state-pattern)).
4. **Hành vi thay cho setter**: `order.changeShippingAddress(address)` kiểm tra đơn chưa giao; không có `setShippingAddress()` mở cho mọi nơi.

**Hệ quả thực tế:** nếu hai object "giống nhau về mọi giá trị" mà vẫn phải phân biệt, đó là entity; nếu giống nhau về giá trị là đủ để coi là một, đó là value object.

### 3.3 Value object: bất biến, so sánh bằng giá trị, tự kiểm tra

**Value object** mô tả một đại lượng hoặc khái niệm bằng **giá trị** của nó: `Money(450000, VND)`, `Address(...)`, `Email("an@shopnow.vn")`, `DateRange(from, to)`. Bốn đặc điểm:

1. **Không có định danh**: hai `Money(450000, VND)` là một.
2. **Bất biến**: "đổi" một value object là tạo object mới (`price.plus(fee)` trả `Money` mới). Bất biến làm value object an toàn khi chia sẻ giữa entity và thread.
3. **Tự kiểm tra khi tạo**: `Email` không hợp lệ thì không tạo được; `Money` âm thì không tạo được (nếu nghiệp vụ không cho phép). Mọi nơi nhận một `Email` biết chắc nó hợp lệ, không phải kiểm tra lại.
4. **Mang hành vi của khái niệm**: `Money.plus`, `Money.percent`, `Money.roundToDong`, `DateRange.overlaps`. Logic tiền tệ nằm ở một chỗ thay vì rải trong service.

Value object là cách sửa trực tiếp smell **primitive obsession**: thay `long price` bằng `Money`, compiler không còn cho phép cộng tiền với số lượng; thay `String email` bằng `Email`, dữ liệu sai không lọt qua tầng nào. Trong Java 16+, `record` với compact constructor là cách viết value object gọn nhất.

**Hệ quả thực tế:** nhiều luật nghiệp vụ nhỏ (làm tròn, đơn vị, khoảng hợp lệ) nằm trong value object, khiến entity và service ngắn hơn nhiều.

### 3.4 Aggregate và aggregate root (tóm tắt)

**Aggregate** là một cụm entity và value object được coi là **một đơn vị** cho mục đích thay đổi dữ liệu: `Order` cùng các `OrderLine`. Một entity trong cụm là **aggregate root** (`Order`): bên ngoài chỉ được giữ tham chiếu tới root và chỉ được thay đổi cụm thông qua root. Nhờ vậy root bảo vệ được các bất biến liên quan tới cả cụm ("tổng tiền bằng tổng các dòng", "không quá 50 dòng mỗi đơn"). Cách chọn ranh giới aggregate, quy tắc một transaction một aggregate, và tham chiếu bằng id được trình bày đầy đủ ở bài [Aggregate và domain event](ddd-aggregates-domain-events).

**Hệ quả thực tế:** không có `OrderLineRepository` công khai; muốn sửa dòng hàng thì gọi `order.changeQuantity(lineId, qty)`.

### 3.5 Domain service và application service

Có luật không thuộc riêng một entity nào: giá cuối cùng của một đơn phụ thuộc vào bảng giá (catalog), hạng thành viên (khách hàng), và chiến dịch khuyến mãi. Nhét vào `Order` thì `Order` phải biết catalog và khách hàng; nhét vào application service thì luật nghiệp vụ lẫn với điều phối. Chỗ đúng là **domain service**:

| | Domain service | Application service |
|---|---|---|
| Chứa | Luật nghiệp vụ | Điều phối use case |
| Tên | Theo nghiệp vụ (`PricingService`, `ShippingFeePolicy`) | Theo ca sử dụng (`PlaceOrderService`) |
| Phụ thuộc | Domain object, interface của domain | Repository, port ra, domain service |
| Trạng thái | Không trạng thái | Không trạng thái |
| Transaction, bảo mật | Không biết | Quyết định |

Dấu hiệu lạm dụng domain service: mọi luật đều thành service, entity lại chỉ còn dữ liệu (anemic quay lại). Domain service chỉ dành cho luật **thật sự** cần nhiều object.

**Hệ quả thực tế:** đọc application service chỉ thấy các bước "nạp, gọi domain, lưu, phát sự kiện"; mọi `if` về nghiệp vụ nằm ở domain object hoặc domain service.

### 3.6 Repository: bộ sưu tập của aggregate root

**Repository** trong DDD là một abstraction trông như một **bộ sưu tập trong bộ nhớ** các aggregate: thêm, lấy theo định danh, tìm theo tiêu chí nghiệp vụ. Ba điểm làm nó khác "repository theo bảng":

1. **Một repository cho mỗi aggregate root**, không cho mỗi bảng. Có `OrderRepository`, không có `OrderLineRepository`.
2. **Nạp và lưu cả aggregate**: `findById` trả `Order` cùng mọi `OrderLine` (để root bảo vệ được bất biến); `save` lưu cả cụm.
3. **Interface thuộc về domain**, nói ngôn ngữ nghiệp vụ (`findAwaitingPaymentOlderThan(Duration)`); cài đặt ở hạ tầng (JPA, JDBC).

So với Spring Data repository: Spring Data là **công cụ cài đặt**. Interface `JpaRepository<OrderJpaEntity, UUID>` có hàng chục method (gồm `deleteAll`, `findAll` không phân trang) và phụ thuộc JPA. Repository DDD là interface nhỏ trong domain; cài đặt của nó có thể dùng Spring Data bên trong (xem [Hexagonal](hexagonal-architecture-spring), mục adapter JPA). Với aggregate đơn giản, nhiều đội để interface domain kế thừa `Repository<T, ID>` của Spring Data và chỉ khai báo method cần; đó là thoả hiệp hợp lý, miễn là vẫn **một repository cho mỗi root**.

**Hệ quả thực tế:** sự cố "xoá dòng hàng mà tổng không đổi" ở mục 1.1 không còn viết được, vì không còn đường nào tới dòng hàng ngoài `Order`.

### 3.7 Factory: tạo aggregate ở trạng thái hợp lệ

Tạo một đơn hàng không chỉ là gọi constructor: cần định danh mới, trạng thái ban đầu, các dòng hàng hợp lệ, có thể cả mã đơn theo quy tắc. **Factory** đóng gói việc tạo đó, ở dạng:

- **Static factory method trên root**: `Order.place(customerId, lines, address)` khi việc tạo chỉ cần dữ liệu đầu vào.
- **Factory class (domain)**: `OrderFactory` khi việc tạo cần dịch vụ khác (sinh mã đơn theo dãy số của cửa hàng, lấy giá hiện tại).
- **Khôi phục từ lưu trữ** (`Order.restore(...)`) tách khỏi tạo mới, vì dữ liệu từ database đã hợp lệ khi được lưu và không đi qua luật tạo mới.

**Hệ quả thực tế:** constructor của root để `private`; không còn đường tạo `Order` ở trạng thái thiếu dòng hàng hay thiếu khách.

### 3.8 Anemic và rich: cùng một thao tác, hai cách

Sơ đồ dưới đây so sánh việc thêm một dòng hàng vào đơn theo mô hình rich: service chỉ ra lệnh, đơn hàng tự kiểm tra.

```flow
title: Rich domain model: đơn hàng tự bảo vệ bất biến khi thêm dòng
actors: ChangeOrderService (application), Order (aggregate root), OrderLine, Money (value object)
ChangeOrderService (application) -> Order (aggregate root): addLine(sku, quantity, unitPrice) | Service chỉ ra lệnh bằng ngôn ngữ nghiệp vụ.
Order (aggregate root) -> Order (aggregate root): trạng thái còn PLACED? số dòng dưới 50? | Bất biến của cả cụm, kiểm tra ở một chỗ.
Order (aggregate root) -> OrderLine: new OrderLine(sku, Quantity.of(quantity), unitPrice) | Quantity từ chối số lượng không dương ngay khi tạo.
OrderLine -> Money (value object): unitPrice.times(quantity)
Money (value object) --> OrderLine: thành tiền (Money mới, bất biến)
Order (aggregate root) -> Order (aggregate root): cộng lại tổng tiền từ các dòng | Tổng luôn khớp các dòng: không có setter tổng tiền.
Order (aggregate root) --> ChangeOrderService (application): xong, hoặc IllegalOrderStateException
note: Anemic: service tự kiểm tra trạng thái, tự tạo dòng, tự cộng tổng, gọi setTotal(); mỗi service một bản
```

**Hệ quả thực tế:** trong mô hình rich, mọi đường thay đổi đơn hàng (web, quản trị, job batch) đi qua cùng `addLine()`, nên job đổi giá ở mục 1.1 không thể bỏ qua luật nữa.

### 3.9 Specification: luật lựa chọn có tên

Một loại luật hay gặp là **luật lựa chọn**: "đơn đủ điều kiện miễn phí vận chuyển", "khách đủ điều kiện nâng hạng". Evans và Fowler mô tả **Specification**: một value object biểu diễn một điều kiện nghiệp vụ, có method `isSatisfiedBy(candidate)`, kết hợp được bằng `and`, `or`, `not` (chính là cấu trúc [Composite](composite-pattern)).

Lợi ích: luật có tên trong ngôn ngữ chung (`FreeShippingEligibility`), dùng lại ở nhiều nơi (kiểm tra một đơn, lọc danh sách, giải thích cho khách vì sao không được miễn phí), và test riêng được. Spring Data JPA có interface `Specification<T>` cùng tên nhưng là công cụ dựng truy vấn động từ Criteria API; nó có thể là **cài đặt** cho một specification nghiệp vụ khi cần lọc ở database, còn specification nghiệp vụ vẫn thuộc về domain.

**Hệ quả thực tế:** khi cùng một điều kiện xuất hiện trong `if` ở nhiều service, đó là ứng viên cho một specification có tên.

## 4. Sử dụng trong thực tế

Mục này viết các khối xây dựng cho mô hình đơn hàng của ShopNow và ánh xạ chúng với JPA.

### 4.1 Value object: `Money`, `Quantity`, `Email`

```java
public record Money(long amount, Currency currency) implements Comparable<Money> {
    public static final Money ZERO = new Money(0, Currency.VND);

    public Money {
        Objects.requireNonNull(currency);
        if (amount < 0) throw new IllegalArgumentException("Số tiền âm: " + amount);
    }
    public static Money vnd(long amount) { return new Money(amount, Currency.VND); }

    public Money plus(Money other)  { requireSameCurrency(other); return new Money(amount + other.amount, currency); }
    public Money minus(Money other) { requireSameCurrency(other); return new Money(amount - other.amount, currency); }
    public Money times(Quantity q)  { return new Money(Math.multiplyExact(amount, q.value()), currency); }
    public Money percent(int p)     { return new Money(amount * p / 100, currency); }
    public Money min(Money other)   { return compareTo(other) <= 0 ? this : other; }

    @Override public int compareTo(Money o) { requireSameCurrency(o); return Long.compare(amount, o.amount); }
    private void requireSameCurrency(Money o) {
        if (currency != o.currency) throw new CurrencyMismatchException(currency, o.currency);
    }
}

public record Quantity(int value) {
    public Quantity { if (value <= 0 || value > 999) throw new InvalidQuantityException(value); }
    public static Quantity of(int value) { return new Quantity(value); }
}

public record Email(String value) {
    private static final Pattern FORMAT = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    public Email {
        value = value == null ? null : value.trim().toLowerCase(Locale.ROOT);
        if (value == null || !FORMAT.matcher(value).matches()) throw new InvalidEmailException(value);
    }
}
```

Bốn điểm quyết định:

- **`long` theo đơn vị nhỏ nhất** (đồng) thay cho `double`: không có sai số dấu phẩy động. Với tiền tệ có phần lẻ (USD), dùng `BigDecimal` với `scale` cố định, hoặc lưu theo xu.
- **`Math.multiplyExact`** ném lỗi khi tràn số thay vì cho ra số âm âm thầm.
- **`minus` có thể ném lỗi** vì `Money` không cho phép âm; nếu nghiệp vụ cần số dư âm (hoàn tiền vượt), đó là một khái niệm khác (`Balance`), không nới luật của `Money`.
- **`Email` chuẩn hoá** (cắt khoảng trắng, chữ thường) trong constructor, nên so sánh hai email là so sánh giá trị đã chuẩn hoá.

### 4.2 Entity và aggregate root giàu hành vi

```java
public final class Order {
    private static final int MAX_LINES = 50;
    private final OrderId id;
    private final CustomerId customerId;
    private final List<OrderLine> lines = new ArrayList<>();
    private OrderStatus status;

    private Order(OrderId id, CustomerId customerId, OrderStatus status) {
        this.id = id; this.customerId = customerId; this.status = status;
    }

    public static Order place(CustomerId customerId, List<NewLine> newLines) {       // factory: tạo mới theo luật
        if (newLines.isEmpty()) throw new EmptyOrderException();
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
        if (lines.size() == 1) throw new EmptyOrderException();          // đơn không được rỗng
        lines.removeIf(l -> l.id().equals(lineId));
    }

    public Money total() { return lines.stream().map(OrderLine::subtotal).reduce(Money.ZERO, Money::plus); }
    public List<OrderLine> lines() { return List.copyOf(lines); }

    private void requireStatus(OrderStatus expected, String action) {
        if (status != expected) throw new IllegalOrderStateException(id, status, action);
    }

    @Override public boolean equals(Object o) { return o instanceof Order other && id.equals(other.id); }
    @Override public int hashCode() { return id.hashCode(); }
}
```

Tổng tiền **được tính**, không được lưu và set từ ngoài, nên không bao giờ lệch các dòng. Nếu cần lưu tổng để truy vấn nhanh (báo cáo), cột đó được adapter persistence ghi từ `total()` mỗi lần lưu, không có setter.

### 4.3 Ánh xạ value object với JPA

Khi domain và entity JPA dùng chung (domain đơn giản, xem mục 3.4 của bài [Hexagonal](hexagonal-architecture-spring)), value object nhiều thuộc tính dùng `@Embeddable`; từ Hibernate 6.2, `record` dùng được làm embeddable:

```java
@Embeddable
public record Address(String street, String ward, String district, String city) {}

@Entity @Table(name = "orders")
public class OrderEntity {
    @Embedded
    @AttributeOverrides({
        @AttributeOverride(name = "street",   column = @Column(name = "ship_street")),
        @AttributeOverride(name = "district", column = @Column(name = "ship_district"))
    })
    private Address shippingAddress;
    // ...
}
```

Value object một giá trị (`Email`, `OrderId`) dùng `AttributeConverter`:

```java
@Converter(autoApply = true)
public class EmailConverter implements AttributeConverter<Email, String> {
    @Override public String convertToDatabaseColumn(Email email) { return email == null ? null : email.value(); }
    @Override public Email convertToEntityAttribute(String value) { return value == null ? null : new Email(value); }
}
```

Điểm quyết định: `convertToEntityAttribute` gọi constructor có kiểm tra; nếu database chứa dữ liệu cũ không hợp lệ (email `"abc"` từ trước khi có value object), việc nạp sẽ ném lỗi. Trước khi bật converter, chạy một truy vấn tìm dữ liệu không hợp lệ và làm sạch bằng migration; đây là cách kiểm chứng bắt buộc khi đưa value object vào hệ thống đang chạy. `Money` có thể ánh xạ hai cột (`total_amount`, `total_currency`) bằng embeddable, hoặc một cột `BIGINT` bằng converter nếu chỉ có một loại tiền tệ.

### 4.4 Domain service: tính giá đơn hàng

Giá cuối cùng cần ba nguồn: dòng hàng (đơn), hạng thành viên (khách), chương trình khuyến mãi đang chạy. Domain service nhận đúng những gì nó cần, dưới dạng domain object:

```java
public class PricingService {                                   // domain: không annotation framework
    private final List<DiscountRule> rules;
    public PricingService(List<DiscountRule> rules) { this.rules = List.copyOf(rules); }

    public PriceBreakdown priceFor(Order order, MemberTier tier, List<ActiveCampaign> campaigns) {
        Money subtotal = order.total();
        Money discount = rules.stream()
            .map(rule -> rule.discountFor(order, tier, campaigns))
            .max(Comparator.naturalOrder())
            .orElse(Money.ZERO)
            .min(subtotal);                                       // giảm giá không vượt tổng tiền
        return new PriceBreakdown(subtotal, discount, subtotal.minus(discount));
    }
}
```

Application service nạp dữ liệu và gọi domain service, không tự tính:

```java
@Transactional
public PriceBreakdown quote(OrderId orderId) {
    Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    MemberTier tier = customers.tierOf(order.customerId());
    List<ActiveCampaign> campaigns = campaignsCatalog.activeAt(clock.instant());
    return pricing.priceFor(order, tier, campaigns);
}
```

Domain service không trạng thái, không biết transaction, test được bằng `new PricingService(List.of(...))` với dữ liệu dựng tay.

### 4.5 Repository nạp và lưu cả aggregate

Interface trong domain, theo ngôn ngữ nghiệp vụ:

```java
public interface OrderRepository {
    Optional<Order> findById(OrderId id);
    List<Order> findAwaitingPaymentPlacedBefore(Instant cutoff);   // truy vấn có tên nghiệp vụ
    void save(Order order);
}
```

Cài đặt dùng Spring Data bên trong, nạp cả dòng hàng trong một truy vấn:

```java
interface SpringDataOrders extends JpaRepository<OrderEntity, UUID> {
    @EntityGraph(attributePaths = "lines")
    Optional<OrderEntity> findWithLinesById(UUID id);
}

@Component
class JpaOrderRepository implements OrderRepository {
    private final SpringDataOrders jpa; private final OrderMapper mapper;
    // constructor lược bớt
    public Optional<Order> findById(OrderId id) { return jpa.findWithLinesById(id.value()).map(mapper::toDomain); }
    public void save(Order order) { jpa.save(mapper.toEntity(order, jpa.findById(order.id().value()))); }
}
```

```flow
title: Repository nạp cả aggregate, thay đổi đi qua root, lưu cả cụm
actors: CancelLineService (application), OrderRepository, Order (root), Database
CancelLineService (application) -> OrderRepository: findById(orderId)
OrderRepository -> Database: SELECT orders JOIN order_lines WHERE id = ? | @EntityGraph: một truy vấn cho cả cụm.
OrderRepository --> CancelLineService (application): Order với đủ các dòng | Root có đủ dữ liệu để kiểm tra bất biến.
CancelLineService (application) -> Order (root): removeLine(lineId) | Không có repository nào cho dòng hàng.
Order (root) --> CancelLineService (application): xong (tổng tự tính lại từ các dòng)
CancelLineService (application) -> OrderRepository: save(order)
OrderRepository -> Database: DELETE order_lines WHERE id = ?; UPDATE orders SET total = ?, version = version + 1 | Cả cụm trong một transaction, có optimistic lock.
```

Cách kiểm chứng: test tích hợp của repository (Testcontainers) khẳng định nạp một đơn 10 dòng sinh **một** câu `SELECT`, và lưu sau khi xoá một dòng cập nhật đúng cột tổng tiền.

### 4.6 Test domain model

Domain model thuần Java nên test không cần Spring hay database, và đọc như đặc tả nghiệp vụ:

```java
class OrderTest {
    @Test
    void cannotAddLineToPaidOrder() {
        Order order = Order.place(CUSTOMER, List.of(line("SKU-1", 1, 450_000)));
        order.markPaid();
        assertThatThrownBy(() -> order.addLine(new Sku("SKU-2"), Quantity.of(1), Money.vnd(100_000)))
            .isInstanceOf(IllegalOrderStateException.class);
    }

    @Test
    void totalAlwaysMatchesLines() {
        Order order = Order.place(CUSTOMER, List.of(line("SKU-1", 2, 450_000), line("SKU-2", 1, 100_000)));
        order.removeLine(order.lines().get(1).id());
        assertThat(order.total()).isEqualTo(Money.vnd(900_000));
    }
}
```

Value object có test riêng cho luật tạo (`Email` sai định dạng, `Quantity` bằng 0) và cho phép toán (`Money` tràn số, khác tiền tệ). Với bất biến quan trọng, property-based testing (thư viện jqwik) sinh hàng nghìn chuỗi thao tác ngẫu nhiên trên `Order` và khẳng định bất biến luôn đúng sau mỗi thao tác.

### 4.7 Đưa value object vào codebase đang chạy

ShopNow không viết lại mô hình trong một lần. Thay `long` bằng `Money` trên toàn hệ thống được làm theo từng bước, mỗi bước deploy được:

1. **Tạo `Money` và test của nó**, chưa dùng ở đâu.
2. **Thêm method song song** ở entity: `Money totalMoney()` bên cạnh `long getTotal()` cũ; đánh dấu method cũ `@Deprecated`.
3. **Chuyển từng nơi gọi** sang method mới, bắt đầu từ domain service tính giá (nơi sai số gây thiệt hại nhất); IDE liệt kê các nơi dùng method `@Deprecated`.
4. **Đổi kiểu field** khi không còn nơi dùng method cũ; thêm `AttributeConverter` để cột database (`BIGINT`) không đổi.
5. **Xoá method cũ** khi build không còn cảnh báo nào về nó, và ghi chú thay đổi trong mô tả pull request để cả đội biết kiểu mới đã là chuẩn.

Với `Email`, bước 0 là dữ liệu: chạy truy vấn đếm bản ghi không hợp lệ (`WHERE email !~ '^[^@\s]+@[^@\s]+\.[^@\s]+$'` trên PostgreSQL), làm sạch hoặc đánh dấu cần khách cập nhật, rồi mới bật kiểm tra ở converter.

Cách kiểm chứng tiến độ: số cảnh báo dùng API `@Deprecated` khi biên dịch giảm dần về 0; số bản ghi không hợp lệ trên database bằng 0 trước khi bật kiểm tra khi nạp.

**Biến thể khi điều kiện khác đi:** nếu một value object đi qua API công khai (JSON gửi cho ứng dụng di động), thêm `@JsonValue` và `@JsonCreator` (hoặc serializer riêng) để định dạng JSON giữ nguyên như cũ (`"total": 450000`), tránh làm vỡ client đang chạy.

## 5. Bẫy thường gặp và sự cố

### 5.1 `equals` của entity dựa trên id sinh bởi database

- **Triệu chứng:** thêm hai entity mới (chưa lưu) vào `HashSet` thì chỉ còn một; hoặc entity "biến mất" khỏi `HashSet` sau khi lưu.
- **Nguyên nhân:** id là `null` trước khi lưu (mọi entity mới bằng nhau) và đổi sau khi lưu (hash đổi).
- **Cách sửa:** sinh định danh ở ứng dụng (UUID) khi tạo entity; nếu buộc dùng id của database, `hashCode` trả hằng số theo class và `equals` chỉ so khi id khác `null`.

### 5.2 Value object có setter

- **Triệu chứng:** đổi địa chỉ của một đơn làm đổi luôn địa chỉ của đơn khác.
- **Nguyên nhân:** hai entity dùng chung một object `Address` mutable.
- **Cách sửa:** value object bất biến (`record`); "đổi" là gán object mới.

### 5.3 Domain service hút hết luật

- **Triệu chứng:** `OrderDomainService` có 40 method, `Order` lại chỉ còn getter.
- **Nguyên nhân:** coi domain service là chỗ đặt mọi luật cho dễ.
- **Cách sửa:** luật chỉ cần dữ liệu của một aggregate thì về aggregate đó; domain service chỉ cho luật cần nhiều aggregate hoặc thông tin ngoài.

:::pitfall Value object chặt khi dữ liệu cũ bẩn
Đưa `Email` có kiểm tra vào một hệ thống có sẵn mà không làm sạch dữ liệu trước làm việc nạp các bản ghi cũ ném lỗi giữa giờ cao điểm. Luôn chạy truy vấn tìm dữ liệu không hợp lệ và migration làm sạch trước khi bật kiểm tra ở tầng nạp.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Entity | Value object |
|---|---|---|
| Nhận biết bằng | Định danh | Giá trị |
| Thay đổi | Đổi trạng thái qua method có kiểm tra | Bất biến; tạo object mới |
| `equals` | Theo định danh | Theo mọi thành phần |
| Ánh xạ JPA | `@Entity` | `@Embeddable`, `AttributeConverter` |
| Ví dụ | `Order`, `Customer` | `Money`, `Address`, `Email` |

```text
Hai object giống mọi giá trị vẫn phải phân biệt?      -> entity
Giống giá trị là một?                                 -> value object (record bất biến)
Luật cần dữ liệu của một aggregate?                   -> method của aggregate root
Luật cần nhiều aggregate hoặc dữ liệu ngoài?          -> domain service (tên theo nghiệp vụ)
Điều phối, transaction, gọi hạ tầng?                  -> application service
Truy cập dữ liệu?                                     -> repository cho mỗi aggregate root
Phần CRUD đơn giản?                                   -> không cần các khối này
```

## 7. Vận hành production

- **Chi phí nạp aggregate**: repository nạp cả cụm; aggregate có hàng trăm dòng hoặc bảng con lớn làm mỗi thao tác nhỏ tốn kém. Theo dõi số câu SQL và thời gian của `findById` theo aggregate; aggregate quá lớn là tín hiệu cần xem lại ranh giới (bài [Aggregate và domain event](ddd-aggregates-domain-events)).
- **Đếm vi phạm bất biến**: exception nghiệp vụ (`IllegalOrderStateException`, `TooManyLinesException`) là dữ liệu vận hành có giá trị; metric theo loại exception cho biết client nào đang gửi thao tác sai, hoặc luồng nào có lỗi logic phía trên.
- **Dữ liệu cũ không hợp lệ**: khi thêm kiểm tra vào value object, ghi metric và log cho các bản ghi nạp thất bại thay vì để request lỗi hàng loạt; có kế hoạch làm sạch trước khi bật.
- **Migration cho embeddable**: đổi cấu trúc value object (tách `Address.district` thành mã) là thay đổi schema; làm theo kiểu mở rộng rồi thu hẹp (thêm cột mới, ghi cả hai, chuyển đọc, bỏ cột cũ) để các phiên bản ứng dụng chạy song song khi deploy không hỏng.
- **Tracing theo ngôn ngữ nghiệp vụ**: tên span theo use case và method domain (`order.addLine`) giúp đọc trace bằng ngôn ngữ chung, thay vì chỉ thấy SQL.

## 8. Góc phỏng vấn

:::interview "Entity khác value object thế nào trong DDD? Ánh xạ value object với JPA ra sao?"
Entity nhận biết bằng định danh, có vòng đời, thay đổi qua method có kiểm tra, `equals` theo định danh (`Order`). Value object nhận biết bằng giá trị, bất biến, tự kiểm tra khi tạo, mang hành vi của khái niệm (`Money`, `Email`, `Address`), `equals` theo thành phần; viết bằng `record`. JPA: value object nhiều thuộc tính dùng `@Embeddable` (record được hỗ trợ từ Hibernate 6.2), một giá trị dùng `AttributeConverter`; cẩn thận dữ liệu cũ không hợp lệ khi bật kiểm tra. Bị trừ điểm: nói value object là "DTO".
:::

:::interview "Repository trong DDD khác Spring Data repository thế nào? 'Repository cho aggregate root' nghĩa là gì?"
Repository DDD là abstraction kiểu bộ sưu tập cho **một aggregate root**: nạp và lưu cả cụm, interface trong domain với method theo ngôn ngữ nghiệp vụ; không có repository cho entity con, nên mọi thay đổi đi qua root và bất biến được giữ. Spring Data là công cụ cài đặt, interface lớn và phụ thuộc JPA; có thể dùng bên trong adapter, hoặc thoả hiệp bằng `Repository<T, ID>` với đúng method cần, miễn vẫn một repository mỗi root. Bị trừ điểm: tạo repository cho mọi bảng.
:::

## Key takeaways

- Rich domain model đặt luật cạnh dữ liệu nó bảo vệ; anemic model buộc mọi service nhớ kiểm tra và luật sớm lệch nhau.
- Entity nhận biết bằng định danh và thay đổi qua method có kiểm tra; value object bất biến, so sánh bằng giá trị, tự kiểm tra khi tạo.
- Value object (Money, Email, Quantity) sửa primitive obsession; ánh xạ bằng @Embeddable hoặc AttributeConverter.
- Domain service cho luật cần nhiều aggregate, đặt tên theo nghiệp vụ; application service chỉ điều phối.
- Repository cho mỗi aggregate root, nạp và lưu cả cụm; không có đường sửa entity con ngoài root.
