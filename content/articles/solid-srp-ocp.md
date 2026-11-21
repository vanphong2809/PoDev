---
id: art-solid-srp-ocp
slug: solid-srp-ocp
title: "SOLID phần 1: tổng quan, Single Responsibility và Open/Closed"
summary: "Năm nguyên lý SOLID giải quyết vấn đề gì; Single Responsibility theo nghĩa một actor, một lý do để thay đổi; Open/Closed mở rộng bằng code mới qua đa hình, cấu hình và sự kiện; cách tách một service làm quá nhiều việc."
topic: solid-clean
subtopic: "SOLID"
level: basic
readTimeMin: 22
tags: [solid, srp, ocp, single-responsibility, open-closed, refactoring]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-01, q-solid-clean-12, q-solid-clean-13]
relatedArticles: [clean-code-basics, design-principles-coupling-cohesion, solid-lsp-isp, solid-dip-di-ioc, strategy-pattern]
---

SOLID là năm nguyên lý thiết kế hướng đối tượng mà gần như buổi phỏng vấn Java backend nào cũng hỏi tới. Học thuộc năm định nghĩa thì dễ; khó là nhận ra **vi phạm** trong code thật và biết sửa tới đâu thì dừng. Bài này mở đầu bằng bức tranh chung của SOLID, rồi đi sâu vào hai nguyên lý đầu: Single Responsibility (mỗi module chỉ có một lý do để thay đổi) và Open/Closed (thêm tính năng bằng code mới thay vì sửa code cũ). Hai nguyên lý còn lại của nhóm "hợp đồng" (Liskov, Interface Segregation) và nguyên lý về hướng phụ thuộc (Dependency Inversion) có bài riêng.

## 1. Tổng quan: SOLID là gì và tại sao cần

Mục này trả lời: SOLID giải quyết vấn đề gì, và vì sao SRP, OCP là hai nguyên lý nên hiểu trước.

### 1.1 Vấn đề cần giải quyết

`OrderService` của **ShopNow** dài 1.100 dòng. Nó nhận đơn, tính giá, áp voucher, gọi cổng thanh toán, sinh hoá đơn PDF, gửi email xác nhận, xuất dữ liệu cho đội tài chính, và hỗ trợ đội chăm sóc khách hàng huỷ đơn. Ba đội cùng sửa class này mỗi tuần.

Một lần đội marketing đổi mẫu email xác nhận (thêm ảnh sản phẩm), lập trình viên sửa phần dựng email và vô tình đổi thứ tự hai dòng trong method dùng chung với phần sinh hoá đơn. Hoá đơn của hai ngày sau đó thiếu thuế. Không ai trong đội tài chính sửa gì, nhưng phần của họ hỏng.

Cùng lúc, mỗi loại khuyến mãi mới (giảm theo phần trăm, giảm cố định, mua 2 tặng 1, giảm theo hạng thành viên) lại thêm một nhánh `else if` vào method tính giá, và đã ba lần một nhánh mới làm hỏng nhánh cũ.

### 1.2 SOLID là gì

**SOLID** là tên viết tắt của năm nguyên lý thiết kế do Robert C. Martin tổng hợp (cái tên SOLID được Michael Feathers đặt ra vào khoảng năm 2004):

| Chữ | Nguyên lý | Một câu | Bài |
|---|---|---|---|
| S | Single Responsibility | Một module chỉ có một lý do để thay đổi | Bài này |
| O | Open/Closed | Mở để mở rộng, đóng để sửa đổi | Bài này |
| L | Liskov Substitution | Lớp con dùng được ở mọi nơi lớp cha được dùng | [LSP và ISP](solid-lsp-isp) |
| I | Interface Segregation | Client không bị buộc phụ thuộc vào method nó không dùng | [LSP và ISP](solid-lsp-isp) |
| D | Dependency Inversion | Module cấp cao và cấp thấp cùng phụ thuộc vào abstraction | [DIP, DI và IoC](solid-dip-di-ioc) |

Cả năm cùng phục vụ một mục tiêu: **giảm chi phí của thay đổi**, bằng cách giữ coupling thấp và cohesion cao (xem bài [Coupling và cohesion](design-principles-coupling-cohesion)).

Hình dung một bệnh viện: mỗi khoa phụ trách một loại bệnh (SRP); mở thêm khoa mới không cần đập khoa cũ (OCP); bác sĩ nào của khoa tim cũng khám được bệnh nhân tim theo cùng chuẩn (LSP); phòng xét nghiệm chỉ nhận đúng phiếu xét nghiệm, không nhận cả bệnh án (ISP); bác sĩ kê đơn theo tên thuốc chuẩn, không theo tên một nhà thuốc cụ thể (DIP). Phép so sánh dừng ở chỗ: trong code, "đập khoa cũ" chỉ cần một dòng `else if`, nên vi phạm rất dễ xảy ra.

### 1.3 Dùng để làm gì

- **SRP**: quyết định tách class ở đâu; giảm xung đột khi nhiều đội cùng sửa một chỗ.
- **OCP**: thiết kế điểm mở rộng cho thứ hay thêm biến thể (loại khuyến mãi, cổng thanh toán, kênh thông báo).
- **Cả năm**: ngôn ngữ chung khi review ("chỗ này vi phạm SRP vì...").

### 1.4 Vì sao áp dụng SRP và OCP (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Một service lớn làm mọi việc | Dễ tìm (mọi thứ ở một chỗ) | Ai sửa cũng có thể làm hỏng phần của người khác | Ứng dụng rất nhỏ |
| **Tách theo lý do thay đổi (SRP)** | Thay đổi cục bộ, ít xung đột | Nhiều class hơn | Nhiều đội, nhiều loại yêu cầu |
| **Điểm mở rộng cho thứ hay thêm (OCP)** | Thêm biến thể không đụng code cũ | Thêm interface, cần đoán đúng trục | Biến thể đã và sẽ tiếp tục xuất hiện |
| Điểm mở rộng ở mọi chỗ | "Linh hoạt" | Over-engineering, khó đọc | Không nên |

**Khi nào không nên:**

- Tách SRP tới mức mỗi class một method: cohesion của từng class cao nhưng luồng bị băm vụn.
- OCP cho thứ chưa từng thay đổi: interface với một cài đặt duy nhất "phòng khi cần" là chi phí thuần (YAGNI).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Coupling, cohesion và các nguyên lý nền](design-principles-coupling-cohesion).

- **Mục 2**: thuật ngữ (actor, trục thay đổi, điểm mở rộng...).
- **Mục 3**: SRP theo nghĩa "một actor"; OCP và các cơ chế mở rộng (đa hình, cấu hình, sự kiện); quan hệ giữa hai nguyên lý (có sơ đồ động).
- **Mục 4**: tách `OrderService` theo actor; thêm loại khuyến mãi mới mà không sửa code cũ; dùng lịch sử Git để tìm trục thay đổi.
- **Mục 5–6**: bẫy và cách cân nhắc.
- **Mục 7**: trả lời phỏng vấn, kể cả câu "giải thích cả năm nguyên lý".

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Responsibility** | Trách nhiệm theo nghĩa SRP: một nguồn yêu cầu thay đổi | Mẫu email là trách nhiệm với marketing |
| **Actor** | Nhóm người (vai trò) có thể yêu cầu thay đổi một phần code | Marketing, tài chính, chăm sóc khách hàng |
| **Trục thay đổi** | Hướng mà yêu cầu mới thường xuất hiện | "Thêm loại khuyến mãi" |
| **Điểm mở rộng** | Chỗ trong thiết kế cho phép thêm hành vi mà không sửa code cũ | Interface `DiscountRule` |
| **Đa hình** | Gọi qua interface, cài đặt cụ thể được chọn lúc chạy | `rule.discountFor(cart)` |
| **Shotgun surgery** | Một thay đổi buộc sửa nhiều nơi | Thêm khuyến mãi sửa 5 file |
| **Divergent change** | Một class bị sửa vì nhiều lý do khác nhau | `OrderService` sửa vì email, thuế, huỷ đơn |

**Mô hình tư duy:** SRP trả lời "**cắt ở đâu**" (theo ranh giới giữa các actor), OCP trả lời "**nối thế nào**" (qua điểm mở rộng ở trục hay thay đổi). Cắt đúng chỗ thì mới biết đặt điểm mở rộng ở đâu.

## 3. Cơ chế hoạt động

Mục này giải thích SRP và OCP hoạt động thế nào: làm sao xác định "một trách nhiệm", và những cơ chế nào cho phép mở rộng mà không sửa.

### 3.1 SRP: "một lý do để thay đổi" nghĩa là "một actor"

Phát biểu quen thuộc "một class chỉ làm một việc" dễ gây hiểu sai: method `placeOrder()` làm hàng chục việc nhỏ, vậy có vi phạm SRP không? Robert C. Martin làm rõ trong *Clean Architecture* (2017): **một module chỉ nên chịu trách nhiệm trước một, và chỉ một, actor**. "Lý do để thay đổi" chính là "người có thể yêu cầu thay đổi".

Cách xác định trách nhiệm của một class, từng bước:

1. **Liệt kê các method công khai** và các khối logic lớn bên trong.
2. **Với mỗi phần, hỏi: ai sẽ yêu cầu sửa nó?** Mẫu email: marketing. Cách tính thuế trên hoá đơn: tài chính. Điều kiện cho phép huỷ đơn: chăm sóc khách hàng và vận hành.
3. **Nhóm các phần theo actor.** Nếu có từ hai nhóm trở lên, class đang phục vụ nhiều actor.
4. **Tìm phần dùng chung giữa các nhóm.** Đây là chỗ nguy hiểm nhất: một method tiện ích dùng chung cho cả email và hoá đơn sẽ bị một actor sửa và làm hỏng phần của actor kia.
5. **Tách theo nhóm**, mỗi nhóm một class; phần dùng chung thật sự (như `Money`) trở thành một khái niệm riêng, ổn định.

Sơ đồ dưới đây là sự cố ở mục 1.1, khi một class phục vụ ba actor:

```flow
title: Một class, ba actor: sửa email làm hỏng hoá đơn
actors: Đội marketing, OrderService (1.100 dòng), Phần sinh hoá đơn, Đội tài chính
Đội marketing -> OrderService (1.100 dòng): yêu cầu thêm ảnh sản phẩm vào email | Actor thứ nhất có lý do để thay đổi class.
OrderService (1.100 dòng) -> OrderService (1.100 dòng): sửa method formatLines() dùng chung | Method này phục vụ cả email lẫn hoá đơn.
OrderService (1.100 dòng) -> Phần sinh hoá đơn: formatLines() trả về thứ tự cột mới | Thay đổi lan sang phần của actor khác.
Phần sinh hoá đơn -> Phần sinh hoá đơn: đọc cột thuế ở vị trí cũ | Không ai trong đội tài chính sửa gì.
Phần sinh hoá đơn --> Đội tài chính: hoá đơn thiếu thuế | Lỗi lộ ra ở nơi không liên quan tới thay đổi.
note: Tách theo actor: email và hoá đơn mỗi bên một class, không dùng chung formatLines()
```

Hai dấu hiệu nhận ra vi phạm SRP trong lịch sử code: **divergent change** (một file bị sửa vì nhiều loại yêu cầu khác nhau) và **xung đột merge thường xuyên** giữa các đội trên cùng một file.

**Hệ quả thực tế:** SRP không đo bằng số dòng hay số method. Một class 400 dòng phục vụ một actor có thể ổn; một class 80 dòng phục vụ ba actor thì không.

### 3.2 OCP: mở để mở rộng, đóng để sửa đổi

Bertrand Meyer phát biểu nguyên lý này năm 1988: module nên **mở** để mở rộng (thêm hành vi) và **đóng** với sửa đổi (code đã kiểm thử, đã chạy không phải đổi). Cách làm của Meyer khi đó là kế thừa; cách hiểu phổ biến hiện nay (Robert C. Martin) dựa trên **abstraction và đa hình**: code phụ thuộc vào interface, hành vi mới là một cài đặt mới.

"Đóng" luôn là **đóng theo một trục**. Không thiết kế nào đóng với mọi loại thay đổi; bạn chọn trục hay thay đổi nhất và đặt điểm mở rộng ở đó. Các bước:

1. **Xác định trục thay đổi** từ lịch sử: những yêu cầu nào lặp lại? ("thêm loại khuyến mãi" xuất hiện 9 lần trong năm).
2. **Định nghĩa abstraction** cho trục đó, từ góc nhìn nơi dùng: `DiscountRule.discountFor(cart)`.
3. **Chuyển từng biến thể hiện có** thành một cài đặt.
4. **Thay chỗ chọn biến thể** (khối `if-else`) bằng cơ chế không cần sửa khi thêm: danh sách cài đặt do container gom, bảng tra theo key.
5. **Kiểm tra bằng thí nghiệm**: thêm một biến thể giả; nếu chỉ phải thêm file mới, không sửa file cũ, điểm mở rộng đã đúng.

Có bốn cơ chế mở rộng hay dùng trong Java backend:

| Cơ chế | Thêm hành vi bằng | Ví dụ |
|---|---|---|
| Đa hình (Strategy) | Một class mới cài đặt interface | Loại khuyến mãi mới |
| Sự kiện (Observer) | Một listener mới | Việc mới sau khi đặt hàng |
| Cấu hình / dữ liệu | Một dòng cấu hình hoặc bản ghi | Ngưỡng miễn phí vận chuyển, bảng giá |
| Plugin / SPI | Một module mới | Cổng thanh toán mới (xem [thiết kế mở rộng được](extensible-design-patterns)) |

Sơ đồ dưới đây là cơ chế đa hình trong Spring: thêm một loại khuyến mãi chỉ là thêm một bean, container tự gom vào danh sách.

```flow
title: OCP với Spring: thêm khuyến mãi mới là thêm một bean
actors: Spring container, MemberTierDiscount (mới), DiscountCalculator, CheckoutService
Spring container -> MemberTierDiscount (mới): tạo bean | Lập trình viên chỉ thêm một file mới có @Component.
Spring container -> DiscountCalculator: new DiscountCalculator(List<DiscountRule>) | Container gom mọi cài đặt, kể cả cái mới.
CheckoutService -> DiscountCalculator: bestDiscountFor(cart)
DiscountCalculator -> DiscountCalculator: duyệt mọi rule, chọn mức giảm lớn nhất | Code này không đổi khi thêm rule.
DiscountCalculator -> MemberTierDiscount (mới): discountFor(cart) | Rule mới tham gia qua interface chung.
MemberTierDiscount (mới) --> DiscountCalculator: 50.000
DiscountCalculator --> CheckoutService: 50.000
note: Không file cũ nào bị sửa: DiscountCalculator đã "đóng" với trục "thêm loại khuyến mãi"
```

**Hệ quả thực tế:** OCP không phải "không bao giờ sửa code". Sửa lỗi, đổi quy tắc của một biến thể có sẵn vẫn là sửa; OCP chỉ nói rằng **thêm biến thể mới** trên trục đã chọn không nên buộc sửa code cũ.

### 3.3 SRP và OCP bổ trợ nhau

1. **SRP đặt ranh giới**: tách tính giá ra khỏi `OrderService` thành `DiscountCalculator`.
2. **OCP đặt điểm mở rộng bên trong ranh giới đó**: `DiscountCalculator` nhận danh sách `DiscountRule`.
3. **Kết quả cộng dồn**: thêm khuyến mãi chỉ chạm một file mới; đội marketing (actor của khuyến mãi) và đội tài chính (actor của hoá đơn) không còn sửa chung file nào.

Nếu bỏ qua SRP mà chỉ áp OCP, điểm mở rộng nằm trong một class phục vụ nhiều actor, và các thay đổi khác vẫn va chạm. Nếu chỉ áp SRP mà bỏ qua OCP, mỗi lần thêm khuyến mãi vẫn sửa `DiscountCalculator`, nhưng ít ra chỉ một actor sửa nó.

**Hệ quả thực tế:** khi refactor một class lớn, làm SRP trước (tách theo actor), rồi mới thêm điểm mở rộng ở phần nào có trục thay đổi rõ ràng.

### 3.4 Hai nguyên lý trong code Java hiện đại

Một số công cụ của Java và Spring làm SRP và OCP rẻ hơn:

- **`sealed interface`** (Java 17) khi tập biến thể cố định và bạn muốn compiler kiểm tra đủ trường hợp; ngược lại, interface thường khi muốn biến thể **mở** cho module khác thêm vào. Đây là lựa chọn có chủ đích giữa "đóng với biến thể mới" và "mở cho biến thể mới".
- **`ApplicationEventPublisher`**: thêm việc sau một sự kiện mà không sửa nơi phát (OCP qua sự kiện).
- **`@ConfigurationProperties`**: chuyển ngưỡng, tỉ lệ ra cấu hình; đổi giá trị không cần đổi code.
- **Package theo tính năng** (`order.pricing`, `order.invoice`, `order.notification`) thay vì theo tầng: thấy ngay ranh giới SRP trong cấu trúc thư mục.

**Hệ quả thực tế:** chọn cơ chế mở rộng nhẹ nhất đủ dùng. Cấu hình rẻ hơn interface; interface rẻ hơn plugin system.

## 4. Sử dụng trong thực tế

Mục này tách `OrderService` theo actor, thêm khuyến mãi theo OCP, và dùng dữ liệu thật để tìm ranh giới.

### 4.1 Tìm ranh giới bằng lịch sử Git

Trước khi tách, dùng dữ liệu thay vì cảm giác. Lệnh dưới đây liệt kê các commit chạm vào `OrderService` trong một năm, kèm tiêu đề, để phân loại theo actor:

```bash
git log --since="1 year ago" --format="%h %s" -- src/main/java/vn/shopnow/order/OrderService.java
```

Phân loại 140 commit theo ticket (số liệu minh hoạ):

| Actor | Số commit | Phần code bị sửa |
|---|---|---|
| Marketing | 46 | Dựng email, mẫu thông báo, khuyến mãi |
| Tài chính | 31 | Hoá đơn, thuế, xuất dữ liệu kế toán |
| Chăm sóc khách hàng / vận hành | 38 | Huỷ đơn, hoàn tiền, đổi địa chỉ |
| Đội đặt hàng (chủ sở hữu) | 25 | Luồng đặt hàng cốt lõi |

Bảng này vừa chỉ ra ranh giới cần tách, vừa là bằng chứng để thuyết phục cả đội. Một bước kiểm tra bổ sung: tìm các file **thường được sửa cùng nhau** (co-change); nếu `OrderService` và `InvoicePdfTemplate` luôn đổi cùng commit, phần hoá đơn của `OrderService` thuộc về cùng chỗ với template.

### 4.2 Tách `OrderService` theo actor

Sau khi tách, mỗi class phục vụ một actor. `OrderService` cũ còn lại phần cốt lõi: điều phối luồng đặt hàng. Để ý các phụ thuộc trong constructor: mỗi class chỉ cần đúng thứ nó dùng.

```java
@Service
public class PlaceOrderService {                          // đội đặt hàng
    private final OrderRepository orders;
    private final DiscountCalculator discounts;
    private final PaymentGateway payments;
    private final ApplicationEventPublisher events;

    // constructor injection lược bớt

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

@Service
class InvoiceService {                                    // đội tài chính
    private final InvoiceRepository invoices; private final TaxPolicy tax;
    @TransactionalEventListener
    void on(OrderPlaced e) { invoices.save(Invoice.issueFor(e, tax)); }
}

@Component
class OrderConfirmationMailer {                           // đội marketing
    private final MailClient mail; private final EmailTemplates templates;
    @Async @TransactionalEventListener
    void on(OrderPlaced e) { mail.send(templates.orderConfirmation(e)); }
}
```

Ba điểm quyết định:

- **Sự kiện `OrderPlaced` thay cho lời gọi trực tiếp**: `PlaceOrderService` không còn phụ thuộc vào hoá đơn và email. Thêm việc sau đặt hàng (cộng điểm thưởng) là thêm listener: OCP theo trục "việc phụ sau đặt hàng".
- **Hoá đơn chạy trong transaction riêng sau commit** (`@TransactionalEventListener`, mặc định pha `AFTER_COMMIT`): lỗi sinh hoá đơn không làm hỏng đơn. Nếu hoá đơn **bắt buộc** phải có cùng lúc với đơn, gọi trực tiếp trong transaction thay vì dùng event; đây là quyết định nghiệp vụ, không phải kỹ thuật.
- **Không còn `formatLines()` dùng chung**: email và hoá đơn mỗi bên có cách định dạng riêng, dù hôm nay chúng trông giống nhau. Đây là DRY đúng: hai actor, hai nguồn kiến thức.

Cách kiểm chứng: sau vài tuần, chạy lại lệnh ở mục 4.1 cho từng file mới; mỗi file chỉ nên có commit từ một nhóm actor. Số xung đột merge trên package `order` cũng nên giảm rõ.

### 4.3 Thêm loại khuyến mãi theo OCP

Interface từ góc nhìn nơi dùng, và mỗi loại khuyến mãi một class:

```java
public interface DiscountRule {
    String code();                                // để log và metric
    Money discountFor(Order order);               // Money.ZERO nếu không áp dụng
}

@Component
class PercentVoucherRule implements DiscountRule {
    public String code() { return "PERCENT_VOUCHER"; }
    public Money discountFor(Order order) {
        return order.voucher()
            .filter(v -> v.type() == VoucherType.PERCENT)
            .map(v -> order.itemsTotal().percent(v.value()).min(v.cap()))
            .orElse(Money.ZERO);
    }
}

@Component
class MemberTierRule implements DiscountRule {           // loại mới: chỉ thêm file này
    private final MemberTiers tiers;
    MemberTierRule(MemberTiers tiers) { this.tiers = tiers; }
    public String code() { return "MEMBER_TIER"; }
    public Money discountFor(Order order) {
        return order.itemsTotal().percent(tiers.discountPercentFor(order.customerId()));
    }
}
```

Bộ tính chọn mức giảm lớn nhất (quy tắc hiện tại của ShopNow: không cộng dồn):

```java
@Service
public class DiscountCalculator {
    private final List<DiscountRule> rules;
    public DiscountCalculator(List<DiscountRule> rules) { this.rules = List.copyOf(rules); }

    public Money bestDiscountFor(Order order) {
        return rules.stream()
            .map(rule -> rule.discountFor(order))
            .max(Comparator.naturalOrder())
            .orElse(Money.ZERO);
    }
}
```

Điểm quyết định: `DiscountCalculator` đóng với trục "thêm loại khuyến mãi", nhưng **không** đóng với trục "đổi cách kết hợp khuyến mãi" (cộng dồn, ưu tiên, loại trừ). Nếu trục thứ hai bắt đầu thay đổi thường xuyên, cách kết hợp cũng cần thành điểm mở rộng; khi đó bài toán tiến tới một engine khuyến mãi (xem [thiết kế mở rộng được](extensible-design-patterns)).

Cách kiểm chứng OCP bằng test: một test khởi tạo `DiscountCalculator` với danh sách gồm một rule giả mới, không sửa class nào khác, và khẳng định mức giảm của rule giả được chọn khi nó lớn nhất. Test này chính là "thí nghiệm" ở bước 5 của mục 3.2.

### 4.4 OCP bằng cấu hình

Không phải mọi thay đổi cần class mới. Ngưỡng miễn phí vận chuyển và tỉ lệ giảm theo hạng thành viên thay đổi hằng quý nhưng không đổi **cách tính**: đưa chúng ra cấu hình.

```java
@ConfigurationProperties(prefix = "shopnow.pricing")
public record PricingProperties(long freeShippingThreshold, Map<String, Integer> memberTierPercent) {}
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

Đổi tỉ lệ hạng GOLD là sửa cấu hình và khởi động lại (hoặc nạp lại nếu dùng cấu hình động), không phát hành code. Biến thể: nếu marketing cần đổi trong ngày mà không qua đội kỹ thuật, chuyển dữ liệu này vào database với giao diện quản trị và kiểm tra hợp lệ khi lưu.

### 4.5 Biết khi nào dừng

Sau khi tách, đội ShopNow giữ quy tắc thực dụng:

1. Chỉ tách khi có **bằng chứng** từ lịch sử (nhiều actor, xung đột merge), không tách theo số dòng.
2. Chỉ thêm điểm mở rộng khi trục thay đổi đã xuất hiện **ít nhất hai, ba lần**.
3. Mỗi class mới phải có tên nói rõ actor hoặc khái niệm của nó (`InvoiceService`, không phải `OrderService2`).

Cách kiểm chứng sau mỗi đợt tách: theo dõi hai con số trong ba tháng tiếp theo, số file phải sửa trung bình cho một yêu cầu của mỗi actor, và số xung đột merge trên package `order`. Nếu cả hai giảm, ranh giới đúng; nếu một yêu cầu vẫn phải sửa ba class mới tách, có thể bạn đã cắt sai chỗ và nên gộp lại.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hiểu SRP là "một method mỗi class"

- **Triệu chứng:** hàng trăm class nhỏ như `OrderValidator`, `OrderValidatorHelper`, `OrderValidationExecutor`; đọc một luồng phải mở 12 file.
- **Nguyên nhân:** hiểu "một trách nhiệm" là "một việc kỹ thuật".
- **Cách sửa:** quay lại định nghĩa "một actor"; gộp các class luôn thay đổi cùng nhau vì cùng một lý do.

### 5.2 Điểm mở rộng sai trục

- **Triệu chứng:** interface `PaymentGateway` công phu với một cài đặt duy nhất suốt hai năm, trong khi thứ thay đổi liên tục (luật hoàn tiền) nằm trong một `switch` lớn.
- **Nguyên nhân:** đoán trục thay đổi thay vì nhìn lịch sử.
- **Cách sửa:** đặt điểm mở rộng ở nơi yêu cầu thực sự lặp lại; gỡ abstraction không dùng (xem [Refactor bằng pattern](refactoring-to-patterns)).

### 5.3 Tách class nhưng vẫn dùng chung tiện ích

- **Triệu chứng:** đã tách email và hoá đơn thành hai class, nhưng cả hai cùng gọi `OrderFormatUtils.formatLines()`; sự cố mục 1.1 lặp lại.
- **Nguyên nhân:** phần dùng chung giữa hai actor không được tách.
- **Cách sửa:** mỗi actor có phần định dạng riêng; chỉ dùng chung các khái niệm ổn định (`Money`, `Address`).

:::pitfall OCP không cấm sửa lỗi
"Đóng với sửa đổi" không có nghĩa là không được sửa code cũ khi nó sai. Sửa lỗi, đổi quy tắc của một biến thể có sẵn, refactor đều là sửa đổi hợp lệ; OCP chỉ nói về việc **thêm biến thể mới** trên trục đã chọn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Không áp dụng | Áp dụng vừa đủ | Áp dụng quá mức |
|---|---|---|---|
| SRP | Class nghìn dòng, nhiều actor | Mỗi class một actor, tên rõ | Class một method, luồng bị băm vụn |
| OCP | `if-else` thêm nhánh mỗi tháng | Điểm mở rộng ở trục đã thay đổi nhiều lần | Interface cho mọi thứ, đoán trước nhu cầu |

```text
Một file bị sửa vì nhiều loại yêu cầu khác nhau?       -> tách theo actor (SRP)
Cùng một loại yêu cầu lặp lại và luôn sửa cùng chỗ?     -> điểm mở rộng ở đó (OCP)
Thứ thay đổi chỉ là con số, ngưỡng, tỉ lệ?               -> cấu hình
Thêm việc phụ sau một sự kiện nghiệp vụ?                 -> sự kiện và listener
Chưa có bằng chứng thay đổi?                             -> giữ đơn giản
```

## 7. Góc phỏng vấn

:::interview "Giải thích 5 nguyên lý SOLID, mỗi nguyên lý kèm một ví dụ."
S: một module chịu trách nhiệm trước một actor; ví dụ tách email, hoá đơn khỏi `OrderService`. O: thêm hành vi bằng code mới; ví dụ thêm loại khuyến mãi bằng một `DiscountRule` mới. L: lớp con dùng được thay lớp cha mà không làm sai chương trình; ví dụ cổng thanh toán không hỗ trợ hoàn tiền mà vẫn cài `refund()` ném lỗi là vi phạm. I: interface theo nhu cầu client; job báo cáo chỉ cần `OrderReader`, không cần cả repository. D: cấp cao và cấp thấp cùng phụ thuộc abstraction; use case định nghĩa `PaymentGateway`, adapter Momo cài đặt. Bị trừ điểm: định nghĩa đúng nhưng không có ví dụ, hoặc nhầm DIP với DI.
:::

:::interview "Single Responsibility nghĩa là 'một lý do để thay đổi' thế nào? Tách một service làm quá nhiều việc ra sao?"
"Lý do để thay đổi" là một actor: nhóm người có thể yêu cầu sửa code. Cách làm: liệt kê phần trong class, hỏi ai sẽ yêu cầu sửa từng phần, nhóm theo actor, chú ý phần dùng chung giữa các actor (nơi nguy hiểm nhất), rồi tách. Dùng lịch sử Git để có bằng chứng. Sau khi tách, nối các phần bằng sự kiện hoặc lời gọi tuỳ yêu cầu nghiệp vụ. Bị trừ điểm: tách theo số dòng hoặc "mỗi class một method".
:::

## Key takeaways

- SOLID gồm năm nguyên lý cùng mục tiêu giảm chi phí thay đổi; SRP và OCP trả lời cắt ở đâu và nối thế nào.
- SRP: một module chịu trách nhiệm trước một actor; đo bằng ai yêu cầu thay đổi, không bằng số dòng.
- Phần code dùng chung giữa hai actor là chỗ nguy hiểm nhất; tách nó ra hoặc nhân đôi có chủ đích.
- OCP: thêm biến thể bằng code mới trên trục đã chọn, qua đa hình, sự kiện, cấu hình hoặc plugin.
- Chọn ranh giới và trục mở rộng bằng bằng chứng từ lịch sử thay đổi, không bằng phỏng đoán.
