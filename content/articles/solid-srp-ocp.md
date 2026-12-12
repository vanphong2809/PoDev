---
id: art-solid-srp-ocp
slug: solid-srp-ocp
title: "SOLID phần 1: tổng quan, Single Responsibility và Open/Closed"
summary: "Nhìn lại SOLID theo ngôn ngữ Java/Spring hàng ngày: cách nhận diện vi phạm SRP theo nhóm yêu cầu (actor), áp dụng OCP bằng đa hình/event/config kèm unit test, checklist review PR và điểm dừng tránh over-engineer."
topic: solid-clean
subtopic: "SOLID"
level: basic
readTimeMin: 25
tags: [solid, srp, ocp, single-responsibility, open-closed, refactoring]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-01, q-solid-clean-12, q-solid-clean-13]
relatedArticles: [clean-code-basics, design-principles-coupling-cohesion, solid-lsp-isp, solid-dip-di-ioc, strategy-pattern]
---

Đi làm Java backend nhiều năm, gần như ai cũng thuộc năm chữ cái SOLID để đi phỏng vấn, nhưng mở codebase thực tế ra vẫn thấy đầy những `@Service` dài cả nghìn dòng, constructor inject hơn chục bean và những hàm tính giá chằng chịt `if-else`. Bài này bỏ qua kiểu giảng sách giáo khoa để đi thẳng vào cách dùng **Single Responsibility (SRP)** và **Open/Closed (OCP)** trong công việc viết code, refactor và review PR hàng tuần — biết cắt ở đâu, mở rộng thế nào và dừng ở đâu để không over-engineer.

*(Đã quen định nghĩa 5 chữ SOLID? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2 và Mục 3 để xem refactor Spring Boot 3, bẫy `@TransactionalEventListener` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của SOLID

### 1.1 Nỗi đau trong codebase thực tế

Hãy nhìn một class rất quen trong các dự án thương mại điện tử như **ShopNow**. `OrderService` ban đầu chỉ khoảng 150 dòng, nhưng sau hai năm đã phình lên **1.100 dòng** với hơn chục dependency trong constructor:

```java
// TRƯỚC KHI TÁCH: 1 service gánh yêu cầu của 3 đội nghiệp vụ khác nhau
@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentGateway payments;
    private final InvoiceRepository invoices;
    private final TaxPolicy tax;
    private final MailClient mail;
    private final EmailTemplates templates;
    // ... còn thêm 4–5 dependency cho huỷ đơn, khuyến mãi, báo cáo kế toán

    @Transactional
    public OrderId placeOrder(PlaceOrderCommand cmd) {
        Order order = Order.from(cmd);
        order.applyDiscount(calculateDiscount(order)); // chuỗi if-else dài theo từng promo
        payments.authorize(order.id(), order.total());
        orders.save(order);

        List<String> lines = formatLines(order);       // điểm nổ: dùng chung cho 2 đội!
        invoices.save(Invoice.issueFor(order, lines, tax));
        mail.send(templates.orderConfirmation(order, lines));
        return order.id();
    }
}
```

Trong cùng một tuần, ba bên cùng đẩy Jira ticket đụng đúng file này: **Marketing** muốn thêm ảnh sản phẩm vào email, **Kế toán** đổi cách làm tròn VAT trên hoá đơn PDF, còn **CSKH** thêm điều kiện huỷ đơn. Merge conflict nổ liên tục trên các PR. Tệ hơn, một lập trình viên sửa mẫu email tiện tay đổi thứ tự hai cột trong hàm helper `formatLines()` dùng chung với phần xuất PDF — email chạy đẹp, nhưng hai ngày sau đó toàn bộ hoá đơn gửi khách bị thiếu dòng thuế dù đội Kế toán không hề đụng tới dòng code nào.

Cùng lúc, mỗi đợt sale mới (giảm %, giảm cố định, mua 2 tặng 1, giảm theo hạng thành viên), bạn lại phải mở hàm `calculateDiscount()` chêm thêm một nhánh `else if`. Viết một unit test cho `placeOrder()` buộc phải mock cả `InvoiceRepository`, `TaxPolicy`, `MailClient` và `EmailTemplates` chỉ để kiểm tra logic đặt hàng.

### 1.2 Bản chất của SOLID và mô hình tư duy

**SOLID** là năm nguyên lý thiết kế hướng đối tượng do Robert C. Martin tổng hợp (Michael Feathers đặt tên viết tắt khoảng năm 2004). Thay vì học thuộc như năm điều luật hàn lâm, hãy nhìn SOLID dưới góc độ thực dụng: **giữ bán kính ảnh hưởng (blast radius) của mỗi lần sửa code ở mức nhỏ nhất** và **giảm rủi ro khi thêm tính năng mới**, bằng cách giữ **coupling** thấp và **cohesion** cao (xem [Coupling và cohesion](design-principles-coupling-cohesion)).

| Chữ | Nguyên lý | Hiểu nhanh theo công việc hàng ngày | Bài chi tiết |
|---|---|---|---|
| **S** | Single Responsibility | Một class chỉ phục vụ một nhóm yêu cầu (**actor**); sửa việc đội này không làm gãy việc đội kia | Bài này |
| **O** | Open/Closed | Thêm biến thể mới bằng code mới thay vì mở code đang chạy ổn ra chêm `if-else` | Bài này |
| **L** | Liskov Substitution | Class con thay thế được class cha ở mọi nơi mà không gây hành vi bất ngờ hay ném lỗi lạ | [LSP và ISP](solid-lsp-isp) |
| **I** | Interface Segregation | Tách interface gọn theo nhu cầu bên gọi, không ép bên chỉ đọc phải phụ thuộc hàm ghi/xoá | [LSP và ISP](solid-lsp-isp) |
| **D** | Dependency Inversion | Nghiệp vụ lõi định nghĩa interface, lớp hạ tầng (DB, cổng thanh toán) cài đặt interface đó | [DIP, DI và IoC](solid-dip-di-ioc) |

**Mô hình tư duy kết nối SRP và OCP:** SRP trả lời câu hỏi **"Cắt ở đâu?"** (cắt theo ranh giới giữa các nhóm yêu cầu để thay đổi không va nhau). OCP trả lời câu hỏi **"Cắm thêm tính năng mới thế nào?"** (mở sẵn điểm mở rộng bên trong phần hay phát sinh biến thể). Khi dọn legacy code, luôn làm **SRP trước, OCP sau**:

```text
  [ God OrderService (1.100 dòng, 3 đội cùng mở ticket sửa) ]
                         |
            SRP: Cắt theo nhóm yêu cầu (actor)
       +-----------------+-----------------+------------------+
       v                 v                 v                  v
PlaceOrderService  DiscountCalculator  InvoiceService  OrderMailer
  (đội đặt hàng)    (đội khuyến mãi)    (đội kế toán)   (marketing)
                         |
            OCP: Mở điểm cắm ở trục hay thêm biến thể
                         v
              List<DiscountRule> (mỗi promo = 1 class mới)
```

## 2. Single Responsibility (SRP): cắt theo actor, không đếm số dòng

Mục này giải thích vì sao cách hiểu "một class chỉ làm một việc" dễ làm bạn tách sai, cách dùng lịch sử Git tìm ranh giới thật và refactor `OrderService` trong Spring Boot 3 kèm unit test.

### 2.1 Xác định ranh giới bằng actor và lịch sử Git

Câu nói quen miệng "một class chỉ làm một việc" rất dễ gây hiểu nhầm: hàm `placeOrder()` phải kiểm tra đơn, áp giảm giá, gọi thanh toán và lưu DB — chẳng lẽ phải tách thành 4 class? Trong *Clean Architecture* (2017), Robert C. Martin làm rõ: **một module chỉ nên chịu trách nhiệm trước một actor duy nhất**. **Actor** là nhóm người dùng hoặc bộ phận nghiệp vụ có quyền mở ticket yêu cầu thay đổi phần code đó.

Điều hay bị bỏ quên là **SRP có hai chiều**: vừa **tách** những thứ thay đổi vì các actor khác nhau (chống **divergent change** — một file bị sửa liên tục vì nhiều lý do không liên quan), vừa **gom chung** những thứ luôn thay đổi cùng nhau cho cùng một actor (tránh **shotgun surgery** — sửa một luật nhỏ phải mở 5 file).

Sơ đồ dưới đây tái hiện lại sự cố ở Mục 1.1 khi một class phục vụ chung ba actor và giữ một hàm helper dùng chung:

```flow
title: Một class, ba actor: sửa email làm hỏng hoá đơn
actors: Đội marketing, OrderService (1.100 dòng), Phần sinh hoá đơn, Đội tài chính
Đội marketing -> OrderService (1.100 dòng): mở ticket thêm ảnh sản phẩm vào email | Actor thứ nhất yêu cầu thay đổi.
OrderService (1.100 dòng) -> OrderService (1.100 dòng): sửa hàm formatLines() dùng chung | Hàm helper phục vụ cả email lẫn hoá đơn.
OrderService (1.100 dòng) -> Phần sinh hoá đơn: formatLines() đổi thứ tự cột dữ liệu | Thay đổi vô tình lan sang luồng khác.
Phần sinh hoá đơn -> Phần sinh hoá đơn: đọc cột thuế ở vị trí cũ | Đội tài chính không hề thay đổi gì.
Phần sinh hoá đơn --> Đội tài chính: hoá đơn gửi khách thiếu thuế | Bug production nổ ở nơi không liên quan PR.
note: Tách theo actor: email và hoá đơn mỗi bên tự định dạng riêng, bỏ formatLines() dùng chung
```

Đừng lấy số dòng code để bắt lỗi SRP: một class 400 dòng chỉ tính thuế cho đội Kế toán có thể vẫn rất sạch, trong khi class 80 dòng vừa format email vừa tính thuế lại đầy rủi ro. Nguyên tắc này cũng áp dụng ở **cấp module / shared library**: nếu thư viện `common-order` bị cả đội Thanh toán và đội Giao vận cùng sửa rồi phải chờ nhau release, hãy tách mô hình riêng theo ngữ cảnh từng đội và chỉ giữ hợp đồng dữ liệu chung thật nhỏ.

Trước khi xin thời gian refactor, hãy dùng `git log` thay cho cảm giác để có bằng chứng nói chuyện với team:

```bash
git log --since="1 year ago" --format="%h %s" -- src/main/java/vn/shopnow/order/OrderService.java
```

Phân loại 140 commit theo mã Jira ticket (số liệu minh hoạ):

| Bộ phận đặt yêu cầu (Actor) | Số commit | Phần code bị sửa |
|---|---|---|
| Marketing | 46 | Mẫu email xác nhận, chương trình khuyến mãi |
| Chăm sóc khách hàng / Vận hành | 38 | Điều kiện huỷ đơn, hoàn tiền, đổi địa chỉ |
| Kế toán / Tài chính | 31 | Hoá đơn PDF, công thức thuế VAT, xuất sổ kế toán |
| Đội đặt hàng (chủ sở hữu) | 25 | Luồng tạo đơn cốt lõi |

Kiểm tra bổ sung các file **hay đổi cùng một commit** (co-change): nếu `OrderService.java` luôn đổi cùng `InvoicePdfTemplate.java`, phần hoá đơn rõ ràng nên được tách về cùng package với template đó (`order.invoice` thay vì nhồi hết vào một package `service/` chung).

### 2.2 Refactor `OrderService` trong Spring Boot 3 và lợi ích kiểm thử

Sau khi tách theo ranh giới actor ở trên, `PlaceOrderService` chỉ còn giữ vai trò điều phối luồng đặt hàng cốt lõi và phát sự kiện `OrderPlaced`:

```java
// SAU KHI TÁCH: Đội đặt hàng chỉ lo luồng cốt lõi (4 dependency rõ ràng)
@Service
public class PlaceOrderService {
    private final OrderRepository orders;
    private final DiscountCalculator discounts;
    private final PaymentGateway payments;
    private final ApplicationEventPublisher events;

    public PlaceOrderService(OrderRepository orders, DiscountCalculator discounts,
                             PaymentGateway payments, ApplicationEventPublisher events) {
        this.orders = orders;
        this.discounts = discounts;
        this.payments = payments;
        this.events = events;
    }

    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.from(command);
        order.applyDiscount(discounts.bestDiscountFor(order));
        payments.authorize(order.id(), order.total());
        orders.save(order);
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order.id();
    }
}
```

Hai actor còn lại nghe `OrderPlaced` ở hai class độc lập (nằm ở `order.invoice` và `order.notification`). Hãy để ý kỹ phần quản lý transaction của `InvoiceService`:

```java
// Đội tài chính: tự quản lý thuế và định dạng hoá đơn
@Service
class InvoiceService {
    private final InvoiceRepository invoices;
    private final TaxPolicy tax;

    InvoiceService(InvoiceRepository invoices, TaxPolicy tax) {
        this.invoices = invoices;
        this.tax = tax;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW) // bắt buộc mở tx mới sau commit
    void on(OrderPlaced event) {
        invoices.save(Invoice.issueFor(event, tax));
    }
}

// Đội marketing: tự định dạng email, chạy bất đồng bộ không làm chậm API đặt hàng
@Component
class OrderConfirmationMailer {
    private final MailClient mail;
    private final EmailTemplates templates;

    OrderConfirmationMailer(MailClient mail, EmailTemplates templates) {
        this.mail = mail;
        this.templates = templates;
    }

    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced event) {
        mail.send(templates.orderConfirmation(event));
    }
}
```

Ba điểm kỹ thuật cần nhớ khi áp dụng vào dự án Spring Boot thật:

- **Bẫy `@TransactionalEventListener` khi ghi DB**: pha `AFTER_COMMIT` chạy *sau khi* transaction của `PlaceOrderService` đã kết thúc. Nếu `InvoiceService` không có `Propagation.REQUIRES_NEW`, lời gọi `invoices.save(...)` có thể không được commit. Và nếu nghiệp vụ **không chấp nhận mất hoá đơn** khi server crash đúng khoảnh khắc sau commit, hãy gọi trực tiếp trong cùng transaction hoặc dùng mẫu **Transactional Outbox**.
- **Đạt luôn OCP cho tác vụ phụ**: `PlaceOrderService` không còn biết gì về hoá đơn hay email. Mai mốt thêm tính năng cộng điểm thưởng sau đặt hàng, bạn chỉ cần viết thêm một listener mới.
- **Xoá `formatLines()` dùng chung**: mỗi bên tự định dạng riêng dù hôm nay trông hơi giống nhau. **DRY** nói về việc không lặp lại cùng một *tri thức nghiệp vụ*, không phải ép hai actor tiến hoá độc lập dùng chung một hàm tiện ích.

Phần thưởng thấy ngay khi viết unit test cho `PlaceOrderService`: bạn không cần khởi động Spring context, không cần mock email hay hoá đơn:

```java
@Test
void placeOrderAppliesBestDiscountAndPublishesEvent() {
    OrderRepository orders = mock(OrderRepository.class);
    DiscountCalculator discounts = new DiscountCalculator(List.of(o -> Money.vnd(50_000)));
    PaymentGateway payments = mock(PaymentGateway.class);
    ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    PlaceOrderService service = new PlaceOrderService(orders, discounts, payments, events);
    service.place(sampleCommandWithSubtotal(Money.vnd(300_000)));

    verify(payments).authorize(any(), eq(Money.vnd(250_000)));
    verify(events).publishEvent(any(OrderPlaced.class));
}
```

:::tip Kiểm chứng ranh giới sau 1 tháng
Chạy lại `git log` cho từng file mới (`PlaceOrderService`, `InvoiceService`, `OrderConfirmationMailer`). Nếu cắt đúng, mỗi file chỉ nhận commit từ một nhóm actor và merge conflict trên package `order` sẽ giảm rõ rệt.
:::

## 3. Open/Closed (OCP): thêm tính năng bằng PR chỉ tạo file mới

Sau khi SRP đã tách phần tính khuyến mãi ra thành `DiscountCalculator`, mục này xử lý bài toán tiếp theo: làm sao mỗi đợt khuyến mãi mới, PR của bạn chỉ tạo file mới mà không phải chọc vào code cũ đang chạy ổn định?

### 3.1 Đóng theo một trục thay đổi và 4 cơ chế trong Java/Spring

Bertrand Meyer phát biểu Open/Closed Principle năm 1988: module nên **mở để mở rộng** (thêm hành vi) và **đóng với sửa đổi** (code đã kiểm thử, đang chạy ổn không phải đổi). Meyer dùng kế thừa; còn trong Java/Spring hiện đại (theo Robert C. Martin), OCP chủ yếu đạt được qua **interface + đa hình** (gọi qua kiểu trừu tượng, bản cài đặt cụ thể chọn lúc runtime), **sự kiện** hoặc **cấu hình**.

Điểm then chốt: **không thiết kế nào đóng được với mọi loại thay đổi**. Bạn chỉ đóng theo **một trục thay đổi** cụ thể mà lịch sử backlog cho thấy cứ lặp đi lặp lại (như "thêm loại khuyến mãi mới" 9 lần trong một năm).

Bốn cách làm OCP trong Java backend, xếp từ nhẹ tới nặng — luôn ưu tiên cách nhẹ nhất đủ giải quyết bài toán:

| Cơ chế | Thêm hành vi mới bằng | Ví dụ thực tế trong Spring Boot |
|---|---|---|
| **Cấu hình / Dữ liệu** | Sửa YAML hoặc thêm dòng trong DB | Đổi ngưỡng freeship, % giảm theo hạng thành viên |
| **Đa hình (Strategy + DI)** | Thêm một `@Component` cài interface | Thêm loại khuyến mãi, thêm cổng thanh toán |
| **Sự kiện (Event / Observer)** | Thêm một `@EventListener` mới | Tích điểm thưởng, đẩy Kafka sau khi đặt đơn |
| **Plugin / SPI** | Nạp module JAR qua `ServiceLoader` | Nhiều đội/đối tác cắm cổng thanh toán độc lập (xem [thiết kế mở rộng được](extensible-design-patterns)) |

Sơ đồ dưới đây cho thấy cơ chế Spring DI gom bean tự động giúp `DiscountCalculator` đóng hoàn toàn với trục "thêm loại khuyến mãi mới":

```flow
title: OCP với Spring DI: thêm khuyến mãi mới chỉ là thêm một bean
actors: Spring container, MemberTierRule (mới), DiscountCalculator, PlaceOrderService
Spring container -> MemberTierRule (mới): khởi tạo bean | Dev chỉ tạo 1 file mới gắn @Component.
Spring container -> DiscountCalculator: inject List<DiscountRule> | Spring tự gom mọi implementation kể cả class mới.
PlaceOrderService -> DiscountCalculator: bestDiscountFor(order)
DiscountCalculator -> DiscountCalculator: duyệt toàn bộ rules, chọn mức giảm lớn nhất | File này không đổi trong PR.
DiscountCalculator -> MemberTierRule (mới): discountFor(order) | Gọi đa hình qua interface DiscountRule.
MemberTierRule (mới) --> DiscountCalculator: 50.000
DiscountCalculator --> PlaceOrderService: 50.000
note: Git diff của PR chỉ gồm file mới và test mới; code cũ đang chạy trên production không bị chạm tới
```

### 3.2 Refactor chuỗi `if-else` khuyến mãi (Before → After) và unit test

**Trước khi áp dụng OCP**, mỗi lần Marketing ra chương trình mới, bạn phải mở file này ra sửa và hồi hộp lo làm gãy nhánh cũ:

```java
// TRƯỚC KHI ÁP DỤNG OCP: mỗi loại khuyến mãi mới lại chêm nhánh vào code đang chạy ổn
@Service
public class DiscountCalculator {
    public Money bestDiscountFor(Order order) {
        Money best = Money.ZERO;
        if (order.hasPercentVoucher()) {
            best = best.max(calcPercentVoucher(order));
        }
        if (order.hasFixedVoucher()) {
            best = best.max(calcFixedVoucher(order));
        }
        // Tháng sau thêm MemberTier, Buy2Get1, FlashSale... lại mở file này ra sửa!
        return best;
    }
}
```

**Sau khi áp dụng OCP**, bạn định nghĩa **điểm mở rộng** là interface `DiscountRule` theo nhu cầu bên gọi, rồi tách mỗi loại khuyến mãi thành một `@Component` độc lập:

```java
public interface DiscountRule {
    String code();                  // dùng cho log, metric và audit
    Money discountFor(Order order); // trả Money.ZERO nếu đơn không đủ điều kiện
}

@Component
class PercentVoucherRule implements DiscountRule {
    @Override
    public String code() { return "PERCENT_VOUCHER"; }

    @Override
    public Money discountFor(Order order) {
        return order.voucher()
            .filter(v -> v.type() == VoucherType.PERCENT)
            .map(v -> order.itemsTotal().percent(v.value()).min(v.cap()))
            .orElse(Money.ZERO);
    }
}

// Khuyến mãi mới: PR chỉ cần tạo đúng file này và test đi kèm
@Component
class MemberTierRule implements DiscountRule {
    private final MemberTiers tiers;

    MemberTierRule(MemberTiers tiers) { this.tiers = tiers; }

    @Override
    public String code() { return "MEMBER_TIER"; }

    @Override
    public Money discountFor(Order order) {
        return order.itemsTotal().percent(tiers.discountPercentFor(order.customerId()));
    }
}
```

`DiscountCalculator` chỉ cần inject `List<DiscountRule>` qua constructor và không phải sửa nữa khi thêm loại khuyến mãi:

```java
@Service
public class DiscountCalculator {
    private final List<DiscountRule> rules;

    public DiscountCalculator(List<DiscountRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public Money bestDiscountFor(Order order) {
        return rules.stream()
            .map(rule -> rule.discountFor(order))
            .max(Comparator.naturalOrder())
            .orElse(Money.ZERO);
    }
}
```

Kiểm chứng OCP cực nhanh bằng JUnit mà không cần Spring context — thêm một rule giả ngay trong test và khẳng định mức giảm lớn nhất được chọn mà không sửa dòng nào trong `DiscountCalculator`:

```java
@Test
void picksHighestDiscountWhenNewRuleIsAdded() {
    DiscountRule existing = order -> Money.vnd(20_000);
    DiscountRule brandNewRule = order -> Money.vnd(80_000);

    DiscountCalculator calculator = new DiscountCalculator(List.of(existing, brandNewRule));

    assertThat(calculator.bestDiscountFor(sampleOrder())).isEqualTo(Money.vnd(80_000));
}
```

Hai lưu ý thực chiến quan trọng cho Java backend:

- **Tra cứu `O(1)` theo key thay vì duyệt list**: khuyến mãi cần chạy hết rule để lấy `max`, nên giữ `List<DiscountRule>`. Còn với bài toán chọn đúng 1 cài đặt theo key (như `PaymentGateway` theo `PaymentMethod`: `VNPAY`, `MOMO`), vẫn inject `List<PaymentGateway>` nhưng chuyển sang `Map<PaymentMethod, PaymentGateway>` trong constructor (`Collectors.toUnmodifiableMap`) để tra cứu `O(1)` và bắt ngay lỗi cấu hình trùng key lúc startup.
- **Hiểu rõ giới hạn của trục đóng**: `DiscountCalculator` đóng với trục *"thêm loại khuyến mãi mới"*, nhưng chưa đóng với trục *"đổi luật kết hợp"* (cộng dồn hay loại trừ). Chỉ khi luật kết hợp thực sự hay đổi mới tách tiếp abstraction cho nó (xem [thiết kế mở rộng được](extensible-design-patterns)).

### 3.3 Khi cấu hình hoặc `sealed interface` gọn hơn interface mở

Không phải thay đổi nào cũng nên tạo thêm class mới:

- **Chỉ đổi con số, ngưỡng, tỉ lệ → dùng `@ConfigurationProperties` với Java `record`** (hoặc lưu DB + màn hình admin nếu Marketing cần đổi nhiều lần trong ngày sale):

```java
@ConfigurationProperties(prefix = "shopnow.pricing")
public record PricingProperties(
    long freeShippingThreshold,
    Map<String, Integer> memberTierPercent
) {}
```

```yaml
shopnow:
  pricing:
    free-shipping-threshold: 300000
    member-tier-percent:
      SILVER: 2
      GOLD: 5
      DIAMOND: 8
```

- **Tập biến thể cố định và muốn compiler kiểm tra đủ nhánh → dùng `sealed interface` + pattern matching `switch` (Java 17/21)**: ví dụ trạng thái đơn hàng `Pending | Paid | Cancelled` hiếm khi thêm mới; dùng `sealed interface` giúp compiler báo lỗi ngay ở mọi chỗ xử lý nếu sau này thêm trạng thái mới. Ngược lại, khi biến thể tăng liên tục (khuyến mãi, cổng thanh toán), hãy dùng interface thường để mở rộng theo OCP.

## 4. Bẫy thường gặp và over-engineering

Đây là những lỗi ngay cả lập trình viên Java 4–6 năm kinh nghiệm vẫn rất hay gặp khi áp dụng SRP và OCP vào dự án Spring Boot.

### 4.1 Hội chứng `FooService` + `FooServiceImpl` và tách mỗi method một class

- **Triệu chứng:** Mọi `@Service` đều đi kèm một interface dù suốt nhiều năm chỉ có đúng 1 bản cài đặt; hoặc một luồng đơn giản bị băm thành `OrderValidator`, `OrderValidationHelper`, `OrderValidationExecutor`. Đọc một API phải `Ctrl+Click` nhảy qua 10 file chỉ chuyển tiếp lời gọi.
- **Nguyên nhân:** Hiểu máy móc SRP là "một class một thao tác kỹ thuật", cộng thói quen cũ thời Spring XML luôn tạo interface cho mọi bean.
- **Cách phát hiện:** Tìm implementation của interface trong IDE chỉ ra 1 class `*Impl` không mang vai trò port/adapter; hoặc một ticket nhỏ của duy nhất 1 team phải sửa 4–5 file (shotgun surgery).
- **Cách sửa:** Gom các mảnh luôn đổi cùng một actor về chung một class gắn kết; bỏ interface thừa nếu không phải điểm mở rộng OCP hay ranh giới hạ tầng cần giả lập khi test.

### 4.2 Đặt điểm mở rộng sai chỗ (đoán mò tương lai)

- **Triệu chứng:** Dựng tầng `PaymentGateway` đầy đủ factory, strategy nhưng 2 năm chỉ chạy đúng VNPay; trong khi luật tính phí hoàn tiền tháng nào cũng đổi lại nằm trong khối `switch` 150 dòng.
- **Nguyên nhân:** Đoán trước nhu cầu tương lai lúc thiết kế ban đầu thay vì dựa vào dữ liệu thực tế.
- **Cách phát hiện:** Đối chiếu danh sách interface chỉ có 1 implementation với top 10 file có số commit sửa đổi cao nhất trong 6 tháng trên Git.
- **Cách sửa:** Gỡ abstraction không dùng (YAGNI), chuyển công sức sang mở điểm cắm ở đúng file hay sửa nhất (xem [Refactor bằng pattern](refactoring-to-patterns)).

### 4.3 Tách class xong nhưng vẫn dính nhau qua lớp `*Utils` dùng chung

- **Triệu chứng:** Đã tách `InvoiceService` và `OrderConfirmationMailer`, nhưng cả hai vẫn gọi `OrderFormatUtils.formatLines()`. Marketing sửa format email khiến hoá đơn thuế hỏng lại y như cũ.
- **Nguyên nhân:** Sợ lặp vài dòng code giống nhau (hiểu sai DRY) nên giữ hàm tiện ích dùng chung cho hai actor có hướng tiến hoá khác nhau.
- **Cách phát hiện:** Rà các class `*Utils` / `*Helper` trong package `common` được nhiều nghiệp vụ gọi tới và liên tục có commit sửa logic.
- **Cách sửa:** Tách phần định dạng về từng actor tự sở hữu (chấp nhận lặp code cục bộ); chỉ dùng chung các khái niệm lõi ổn định (`Money`, `Address`, `OrderId`).

:::pitfall OCP không có nghĩa là "cấm sửa code cũ"
"Đóng với sửa đổi" không cấm sửa file cũ khi phát hiện bug, đổi công thức của một biến thể đang có hay refactor dọn nợ kỹ thuật. OCP chỉ nhắm tới việc **thêm biến thể mới** trên trục đã chọn mà không phải mở code cũ ra chêm `if-else`.
:::

## 5. Trade-off và khi nào không dùng

Giảm độ phức tạp bên trong từng file luôn đi kèm việc tăng số lượng file và độ gián tiếp khi đọc luồng. Mục tiêu của Senior là đứng ở cột giữa, kết hợp **Quy tắc số 3 (Rule of Three)**: chỉ mở interface OCP khi cùng một kiểu biến thể đã lặp lại **2–3 lần**.

| Nguyên lý | Không áp dụng | Áp dụng vừa đủ (mục tiêu) | Áp dụng quá đà (over-engineering) |
|---|---|---|---|
| **SRP** | God Service nghìn dòng, nhiều team sửa chung, test mock cả chục bean | Mỗi class một actor rõ ràng, tên sát nghiệp vụ, test gọn nhẹ | Mỗi method một class, nhảy 10 file mới hiểu một luồng |
| **OCP** | Chuỗi `if-else` phình mỗi tháng, thêm feature luôn sợ gãy code cũ | Mở interface/event/config ở trục đã lặp lại 2–3 lần | Tạo interface và `*Impl` cho mọi class để "phòng hờ" |

Cây quyết định nhanh trước khi tách class hoặc mở interface:

```text
Một file bị sửa bởi nhiều team / loại ticket? -> tách theo actor (SRP)
Cùng kiểu biến thể lặp 2–3 lần ở một chỗ?     -> mở điểm cắm (OCP)
Thứ hay đổi chỉ là ngưỡng, tỉ lệ, con số?     -> cấu hình / DB
Cần gắn tác vụ phụ sau nghiệp vụ chính?       -> event + listener
Mới viết lần đầu, chưa có bằng chứng đổi?     -> giữ đơn giản (YAGNI)
```

## 6. Checklist khi Review PR

Bạn có thể áp dụng ngay 5 câu hỏi kiểm tra sau mỗi khi review PR trong team:

- **Constructor có quá nhiều dependency không?** Nếu một `@Service` inject trên 6–7 bean từ các miền khác nhau (DB, mail, PDF, payment), nhiều khả năng nó đang ôm nhiều actor.
- **PR có sửa ké hàm `*Utils` dùng chung giữa hai nghiệp vụ không?** Nếu có, kiểm tra ngay xem bên còn lại có bị đổi hành vi ngoài ý muốn không.
- **PR có đang chêm thêm nhánh `else if` / `case` thứ 3–4 vào cùng một hàm không?** Đây là thời điểm tốt để đề xuất tách interface hoặc `Map` lookup theo OCP.
- **PR có tạo mới cặp `XxxService` + `XxxServiceImpl` mà chỉ có duy nhất 1 cài đặt không?** Nếu không phải port hạ tầng cần tách biệt hay điểm mở rộng thật, hãy đề nghị bỏ interface thừa.
- **Tách bằng `@TransactionalEventListener` có ghi DB không?** Nếu có, kiểm tra đã gắn `@Transactional(propagation = REQUIRES_NEW)` (hoặc dùng Outbox nếu yêu cầu không được mất dữ liệu) chưa.

## 7. Góc phỏng vấn

Phỏng vấn Senior Java Backend không chấm điểm thuộc lòng định nghĩa; interviewer muốn nghe **bạn xử lý codebase thật thế nào và tránh over-engineering ra sao**.

:::interview "Giải thích 5 nguyên lý SOLID, mỗi nguyên lý kèm một ví dụ Java ngắn."
Trả lời theo công thức **1 câu bản chất + 1 ví dụ Java/Spring thật**:

- **S (SRP):** Một module chịu trách nhiệm trước một actor (nguồn yêu cầu thay đổi). Ví dụ: tách `InvoiceService` và `OrderConfirmationMailer` khỏi `PlaceOrderService`.
- **O (OCP):** Thêm biến thể mới bằng code mới trên một trục thay đổi. Ví dụ: interface `DiscountRule`, mỗi khuyến mãi là một `@Component`, `DiscountCalculator` nhận `List<DiscountRule>`.
- **L (LSP):** Class con thay được class cha ở mọi nơi mà không phá hành vi kỳ vọng. Ví dụ: cổng thanh toán không hỗ trợ hoàn tiền mà cài `refund()` ném `UnsupportedOperationException` là vi phạm.
- **I (ISP):** Interface gọn theo nhu cầu bên gọi. Ví dụ: job báo cáo chỉ nhận `OrderReader`, không bị ép phụ thuộc repository có cả `delete` và `bulkUpdate`.
- **D (DIP):** Nghiệp vụ lõi và hạ tầng cùng phụ thuộc abstraction do tầng nghiệp vụ định nghĩa. Ví dụ: use case định nghĩa `PaymentGateway`, `VnPayAdapter` ở hạ tầng cài đặt nó.

**Follow-up hay gặp:**
- *"Khi nào áp dụng SOLID trở thành over-engineering?"* → Khi tạo interface với 1 bản cài đặt duy nhất không có biến thể thật (`*ServiceImpl` máy móc), hoặc tách 1 luồng đơn giản ra 10 class nhỏ làm tăng chi phí đọc và sửa.
- *"OCP thường đi với pattern nào trong Spring?"* → Strategy kết hợp inject `List<T>` / `Map<K, T>`, Observer qua `ApplicationEventPublisher`, hoặc `@ConfigurationProperties` khi chỉ đổi tham số.

**Bị trừ điểm:** đọc thuộc định nghĩa không kèm ví dụ; hiểu SRP là "mỗi class một method"; hoặc nhầm DIP (nguyên lý thiết kế) với DI (kỹ thuật inject).
:::

:::interview "Single Responsibility nghĩa là 'một lý do để thay đổi' thế nào? Bạn tách một God Service trong dự án ra sao?"
Trả lời theo quy trình thực chiến:

1. **Chốt bản chất:** "Một lý do để thay đổi" là một **actor** (nhóm nghiệp vụ mở ticket), không đo bằng số dòng. SRP có hai chiều: tách thứ đổi khác lý do và gom chung thứ luôn đổi cùng nhau.
2. **Dùng dữ liệu trước khi cắt:** chạy `git log` phân loại commit theo ticket/actor và tìm file co-change để xác định ranh giới.
3. **Gỡ điểm nguy hiểm nhất:** tách các hàm helper dùng chung giữa hai actor (như `formatLines()`), chấp nhận lặp code cục bộ.
4. **Nối lại đúng yêu cầu giao dịch:** dùng `ApplicationEventPublisher` + `@TransactionalEventListener` (nhớ `REQUIRES_NEW` hoặc Outbox nếu ghi DB), hoặc gọi trực tiếp trong cùng transaction nếu bắt buộc nhất quán tức thời.

**Follow-up hay gặp:**
- *"Nếu PM không cho thời gian refactor cả service 1.500 dòng cùng lúc, bạn làm thế nào?"* → Không đập đi viết lại một lần; dùng chiến lược tách dần theo từng ticket mới (Strangler / Boy Scout): có ticket chạm phần hoá đơn thì chỉ rút riêng phần hoá đơn ra `InvoiceService` kèm test, giữ nguyên chữ ký cũ ở lớp gọi.
- *"Tách bằng event mà server crash đúng lúc sau commit thì mất hoá đơn sao?"* → Với nghiệp vụ không được phép mất (hoá đơn, thanh toán), chuyển từ in-memory Spring event sang **Transactional Outbox** (lưu sự kiện vào DB trong cùng transaction đơn hàng rồi relay ra message broker).

**Bị trừ điểm:** nói sẽ tách class cứ khi nào vượt 200 dòng, hoặc tách thành từng class 1 method không rõ ranh giới nghiệp vụ.
:::

## Key takeaways

- SOLID giúp giảm bán kính ảnh hưởng khi sửa code; SRP giải bài toán "cắt ở đâu", còn OCP giải bài toán "cắm thêm tính năng mới thế nào".
- SRP đo bằng số actor (nhóm yêu cầu thay đổi), không đo bằng số dòng; tách thứ đổi khác lý do và giữ chung thứ luôn đổi cùng nhau.
- Hàm tiện ích dùng chung giữa hai actor là nguồn bug chéo nguy hiểm nhất; hãy tách riêng hoặc nhân đôi có chủ đích thay vì ép DRY máy móc.
- OCP áp dụng theo một trục thay đổi cụ thể qua cấu hình, đa hình (Spring DI), sự kiện hoặc plugin; luôn ưu tiên cơ chế nhẹ nhất đủ dùng.
- Dùng lịch sử Git và quy tắc 3 lần để chọn đúng chỗ tách/mở rộng; tránh tạo interface `*Impl` thừa cho những thứ chưa từng thay đổi.
