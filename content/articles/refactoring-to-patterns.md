---
id: art-refactoring-to-patterns
slug: refactoring-to-patterns
title: "Refactor bằng pattern: từ if-else tới Strategy/State và khi nào là thừa"
summary: "Quy trình refactor an toàn từng bước có characterization test: đổi switch sang Strategy/State và Null Object, tách God Service, dọn anti-pattern Spring, gỡ over-engineering, và triển khai bằng Parallel Run + ArchUnit."
topic: design-pattern
subtopic: "Thiết kế & refactoring"
level: advanced
readTimeMin: 27
tags: [refactoring, strategy, state, null-object, over-engineering, anti-pattern, god-object, characterization-test]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-22, q-design-pattern-23, q-design-pattern-24]
relatedArticles: [strategy-pattern, state-pattern, design-patterns-modern-java, extensible-design-patterns]
---

Đi làm ở mức Senior, hiếm khi bạn được ngồi thiết kế một hệ thống sạch tinh từ trang giấy trắng. Việc diễn ra hằng tuần là mở một `OrderService` 2.800 dòng đang chạy production, làm nó dễ thay đổi hơn mà **không làm gãy bất kỳ hành vi ngầm nào**, đồng thời đủ tỉnh táo để xoá bớt 30 class thừa ở module bên cạnh do người đi trước over-engineer. Bài này trình bày cả hai chiều — refactor **tới** pattern khi code đau thật (Strategy, State, Null Object) và refactor **khỏi** pattern khi abstraction thành gánh nặng — kèm lưới an toàn bằng Characterization Test, Parallel Run và ArchUnit.

*(Đã quen quy trình hai chiếc mũ và Characterization Test? Bạn có thể nhảy thẳng xuống Mục 3 để xem dọn Anti-pattern Spring & gỡ Over-engineering, hoặc Mục 6 để xem triển khai Parallel Run trên production.)*

## 1. Bài toán thực tế và bản chất của Refactor bằng Pattern

### 1.1 Nỗi đau trong codebase: hai thái cực cùng làm chậm team

Ở **ShopNow**, hai module nằm cạnh nhau trong cùng một repo lại kéo tốc độ giao hàng xuống theo hai hướng hoàn toàn ngược nhau:

```java
// THÁI CỰC 1 (Thiếu cấu trúc): OrderService 2.800 dòng, 17 bean, switch và null check rải khắp nơi
long calculateTotal(Cart cart, Customer customer, Voucher voucher) {
    long total = cart.total();
    long discount = 0;
    if (voucher != null) { // lặp lại 23 lần trong cả file!
        switch (voucher.type()) {
            case PERCENT  -> discount = total * voucher.percent() / 100;
            case FIXED    -> discount = voucher.amount();
            case FREESHIP -> discount = 0;
        }
    }
    long shipping = (customer.isVip() || (voucher != null && voucher.type() == FREESHIP))
        ? 0 : 30_000;
    return total - discount + shipping;
}

// THÁI CỰC 2 (Thừa cấu trúc): 43 class, 12 interface 1 cài đặt chỉ để gửi Email & SMS
public interface EmailSenderStrategy { void send(Email e); }
class DefaultEmailSenderStrategy implements EmailSenderStrategy { /* cài đặt duy nhất */ }
class EmailSenderStrategyFactory {
    EmailSenderStrategy create() { return new DefaultEmailSenderStrategy(); }
}
```

Quý trước, 9 trong 14 lỗi production của đội đặt hàng rơi đúng vào `OrderService`, còn mỗi PR chạm file này đều dính merge conflict. Đội từng thử đập đi viết lại `OrderService` trên một nhánh riêng suốt 6 tuần — kết quả là nhánh đó không bao giờ merge được vì bỏ sót hàng chục edge case lịch sử trong khi nhánh `main` vẫn thay đổi mỗi ngày. Ở chiều ngược lại, module thông báo chỉ gửi Email và SMS nhưng thêm 1 trường dữ liệu phải sửa 9 file và dev mới mất 1 tuần mới lần ra luồng chạy.

### 1.2 Bản chất và mô hình tư duy: Hai chiếc mũ và tìm điểm nóng bằng Git

**Refactoring** là thay đổi **cấu trúc bên trong** mà **giữ nguyên 100% hành vi** quan sát được từ bên ngoài. Theo tư duy *Refactoring to Patterns* (Joshua Kerievsky, 2004), pattern là đích đến bạn **tiến tới** từng bước khi code có bằng chứng đau lặp lại — và khi abstraction không còn cần, bạn cũng refactor **rút khỏi** nó:

```text
  Code smell đau thật --[characterization test]--> bước nhỏ -> Pattern
         ^                                                       |
         +----- Pattern thừa (over-engineering): inline, xoá <---+
```

Thước đo duy nhất của thiết kế tốt là **chi phí của lần thay đổi tiếp theo** (số file phải đọc, số file phải sửa, nguy cơ regression). Hai nguyên tắc sống còn giữ refactor không vỡ production:

1. **Quy tắc hai chiếc mũ:** tại một thời điểm, bạn *hoặc* đội mũ Refactor (chỉ đổi cấu trúc, **cấm sửa assertion trong test**), *hoặc* đội mũ Sửa bug / Thêm tính năng (không trộn refactor lớn). Trộn cả hai trong một PR sẽ làm không ai biết lỗi đến từ đâu.
2. **Chọn điểm nóng (hotspot) bằng dữ liệu Git:** thời gian refactor có hạn — chỉ sửa những file **vừa phức tạp vừa thay đổi thường xuyên**. Một file 2.000 dòng xấu nhưng 2 năm không ai đụng tới thì cứ để yên. Chạy lệnh Git tìm điểm nóng trước khi xin thời gian từ team:

```bash
# Top file bị sửa nhiều nhất trong 12 tháng gần đây (tần suất thay đổi)
git log --since="12 months ago" --format=format: --name-only -- 'src/main/**/*.java' \
  | grep -v '^$' | sort | uniq -c | sort -rn | head -10
```

Nếu kết quả cho thấy `OrderService.java` bị sửa 142 lần (số liệu minh hoạ) và thường xuyên đổi chung commit (**co-change**) với `InvoiceService.java` mỗi khi thêm loại voucher hay phí ship, bạn đã có bằng chứng thuyết phục để bắt đầu.

## 2. Quy trình refactor `switch` sang Strategy/State và Null Object không gãy hành vi

### 2.1 Chuỗi bước nhỏ luôn deploy được và lưới an toàn Characterization Test

Thay vì ôm nhánh refactor nhiều tuần, mọi thay đổi đi qua chuỗi bước cơ học ngắn — mỗi bước xong test xanh là commit và merge được ngay:

```flow
title: Quy trình refactor an toàn từng bước nhỏ (quy tắc hai chiếc mũ)
actors: Dev, CharTest, OrderService, GitMain
Dev -> OrderService: Bước 0: rà mọi nơi ghi dữ liệu (code, batch, SQL)
Dev -> CharTest: Bước 1: viết Characterization Test khoá hành vi hiện tại | Ghi nhận cả edge case "lạ", CHƯA sửa bug.
CharTest --> Dev: xanh 100%
Dev -> OrderService: Bước 2–3: trích method -> chuyển từng nhánh -> thay switch bằng Map
Dev -> CharTest: chạy lại sau MỖI bước nhỏ | Test đỏ thì hoàn tác ngay, không vá chắp.
CharTest --> Dev: xanh nguyên vẹn (không đổi assertion)
Dev -> GitMain: merge PR refactor nhỏ | Bước 4: mở commit RIÊNG để sửa bug nghiệp vụ.
```

**Bước 0 — Hiểu hành vi thật:** trước khi động vào `switch` theo trạng thái hay loại, liệt kê toàn bộ nơi đọc/ghi cột dữ liệu đó (kể cả job batch hay câu SQL chạy tay). Tài liệu thường cũ hơn code thật.

**Bước 1 — Dựng Characterization Test:** khác với unit test thông thường (kiểm chứng đặc tả lý tưởng), **characterization test** ghi lại chính xác hành vi **đang tồn tại** của hệ thống — tốt nhất lấy mẫu vài trăm đơn production ẩn danh chạy qua code cũ làm bảng kỳ vọng. Hãy nhìn dòng cuối của bảng dưới đây: voucher giảm 150% đang cho ra tổng âm `-20000` — rõ ràng là bug, nhưng ở bước refactor bạn **khoá nguyên hành vi đó lại và chưa sửa**:

```java
class CalculateTotalCharacterizationTest {
    private final OrderService service = TestFixtures.orderServiceWithFakes();

    @ParameterizedTest(name = "{0} total={1} voucher={2} -> {3}")
    @CsvSource({
        "REGULAR, 400000, NONE,        430000", // + 30.000 phí ship
        "REGULAR, 400000, PERCENT_10,  390000",
        "VIP,     400000, PERCENT_10,  360000", // VIP miễn phí ship
        "REGULAR, 100000, FREESHIP,    100000",
        "REGULAR, 100000, PERCENT_150, -20000"  // hành vi cũ đang lỗi: KHOÁ LẠI, chưa sửa!
    })
    void preservesExistingBehaviourDuringRefactor(
            String tier, long cartTotal, String voucher, long expected) {
        long actual = service.calculateTotal(
            TestFixtures.cart(cartTotal), TestFixtures.customer(tier), TestFixtures.voucher(voucher));
        assertThat(actual).isEqualTo(expected);
    }
}
```

### 2.2 Chuyển từng nhánh sang Strategy + Null Object, rồi sửa bug ở commit riêng

**Bước 2 — Tách interface + chuyển từng nhánh + Null Object:** tạo `DiscountRule`, chuyển dần từng nhánh `case` thành `@Component`, đồng thời xử lý triệt để 23 chỗ kiểm tra `voucher != null` bằng **Null Object** (`Voucher.none()` + `NoDiscountRule`). Chỉ đổi `null` thành `Voucher.none()` một lần duy nhất ở ranh giới (controller/mapper):

```java
// SAU KHI REFACTOR: mỗi nhánh là 1 Strategy, "không có voucher" là Null Object
public record Voucher(VoucherType type, int percent, long amount) {
    private static final Voucher NONE = new Voucher(VoucherType.NONE, 0, 0);
    public static Voucher none() { return NONE; }
}

public interface DiscountRule {
    VoucherType type();
    long discount(long cartTotal, Voucher voucher);
    default boolean waivesShipping() { return false; }
}

@Component
class PercentDiscountRule implements DiscountRule {
    @Override public VoucherType type() { return VoucherType.PERCENT; }
    @Override public long discount(long cartTotal, Voucher v) {
        return cartTotal * v.percent() / 100; // vẫn giữ đúng hành vi cũ ở PR refactor!
    }
}

@Component
class FreeShipRule implements DiscountRule {
    @Override public VoucherType type() { return VoucherType.FREESHIP; }
    @Override public long discount(long cartTotal, Voucher v) { return 0; }
    @Override public boolean waivesShipping() { return true; }
}

@Component
class NoDiscountRule implements DiscountRule {
    @Override public VoucherType type() { return VoucherType.NONE; }
    @Override public long discount(long cartTotal, Voucher v) { return 0; }
}
```

**Bước 3 — Thay `switch` bằng `Map<VoucherType, DiscountRule>`** (inject `List<DiscountRule>`, kiểm tra đủ và không trùng key lúc khởi động):

```java
long calculateTotal(Cart cart, Customer customer, Voucher voucher) {
    long total = cart.total();
    DiscountRule rule = rules.get(voucher.type()); // không còn kiểm tra voucher != null
    long shipping = (customer.isVip() || rule.waivesShipping()) ? 0 : 30_000;
    return total - rule.discount(total, voucher) + shipping;
}
```

**Bước 4 — Mở commit riêng để sửa lỗi nghiệp vụ:** sau khi PR refactor đã xanh và merge sạch sẽ, bạn mới mở PR riêng thêm `Math.min(..., cartTotal)` trong `PercentDiscountRule` và đổi dòng test `-20000` thành `0`. Reviewer thấy ngay thay đổi hành vi có chủ đích.

**Lưu ý khi `switch` là theo trạng thái vòng đời (State):** quy trình 5 bước giống hệt, nhưng đích đến là `enum OrderState` có method chuyển trạng thái (xem [State pattern](state-pattern)):
- Giữ tác dụng phụ (hoàn tiền, trả tồn kho) nằm ở `@Service` dựa trên kết quả chuyển trạng thái, **tuyệt đối không nhét Spring bean vào `enum`**.
- Đóng mọi "cửa sau": bỏ `setStatus()`, lưu cột DB dạng `@Enumerated(EnumType.STRING)`, gắn `@Version` chống hai request chuyển trạng thái đồng thời, và với job batch SQL dùng `UPDATE orders SET status = :next WHERE id = :id AND status = :expected`.

## 3. Tách God Service, dọn Anti-pattern Spring và gỡ Over-engineering

### 3.1 Ánh xạ Smell → Pattern và 6 Anti-pattern hay gặp nhất trong Spring

Bảng ánh xạ nhanh giúp bạn chọn đúng đích refactor thay vì áp pattern theo cảm tính:

| Code smell | Câu hỏi kiểm chứng | Đích refactor |
|---|---|---|
| `switch`/`if-else` theo **loại**, lặp nhiều nơi | Thêm loại mới phải mở mấy file? | **Strategy** (enum key + Spring DI) |
| `switch` theo **trạng thái** rải rác | Có đọc được bảng chuyển trạng thái ở 1 chỗ? | **State** (`enum` có method) |
| Kiểm tra `null` lặp lại cho trường hợp hợp lệ | "Không có" có hành vi mặc định tự nhiên? | **Null Object** (hoặc `Optional` nếu là thiếu dữ liệu) |
| Code nghiệp vụ `import` trực tiếp SDK đối tác | Đổi nhà cung cấp phải sửa mấy file? | **Adapter** (nên có sớm ở ranh giới ngoài) |
| Class vài nghìn dòng, > 7–8 dependency | File có mấy actor mở ticket sửa chung? | Tách theo use case + Facade mỏng |

Sáu **anti-pattern kinh điển trong codebase Spring** cùng dấu hiệu phát hiện và cách xử lý dứt điểm:

| Anti-pattern | Tác hại & Cách phát hiện | Cách sửa chuẩn Spring Boot 3 |
|---|---|---|
| **God Service** | > 8 dependency ở constructor, merge conflict liên tục, test mock 15 bean | Tách dần theo use case (như `CancelOrderService`), đẩy luật vào entity |
| **Bean singleton giữ state** | Field không `final` thay đổi theo request; race condition chỉ nổ dưới tải | Mọi field service là dependency `final`; truyền dữ liệu qua tham số |
| **Service Locator** | Gọi `applicationContext.getBean()` trong logic; giấu phụ thuộc, lỗi lúc chạy | Constructor injection; cần lazy/nhiều bean thì inject `ObjectProvider<T>` hoặc `List<T>` |
| **Interface cho mọi class** | Hàng loạt `XxxService` + `XxxServiceImpl` chỉ có 1 cài đặt | Bỏ interface thừa; chỉ giữ ở port/ranh giới hoặc khi có >= 2 cài đặt |
| **Field injection** | `@Autowired` trên field, không thể tạo object với `final` trong unit test | Chuyển sang constructor injection |
| **Anemic domain model** | Entity chỉ có getter/setter, mọi luật bảo vệ bất biến nằm ngoài service | Đưa hành vi bảo vệ bất biến vào entity (`order.cancel(reason)`) |

### 3.2 Tách God Service không Big Bang và gỡ tầng Over-engineering

Đừng viết lại `OrderService` 2.800 dòng trong một lần. Chọn use case hay đổi nhất (từ `git log`), rút riêng ra `CancelOrderService`, giữ `OrderService` cũ làm lớp chuyển tiếp `@Deprecated` mỏng để các nơi gọi cũ vẫn biên dịch và chạy bình thường trong lúc di chuyển dần:

```java
@Service
public class CancelOrderService { // 1 use case gọn, chỉ 4 dependency thay vì 17
    private final OrderRepository orders;
    private final PaymentGateway payment;
    private final InventoryService inventory;
    private final ApplicationEventPublisher events;

    public CancelOrderService(OrderRepository orders, PaymentGateway payment,
                              InventoryService inventory, ApplicationEventPublisher events) {
        this.orders = orders;
        this.payment = payment;
        this.inventory = inventory;
        this.events = events;
    }

    @Transactional
    public void cancel(long orderId, String reason) {
        Order order = orders.getById(orderId);
        boolean wasPaid = order.isPaid();
        order.cancel(reason); // luật chuyển trạng thái nằm trong domain entity
        if (wasPaid) {
            payment.refund(order.paymentId());
        }
        inventory.release(order.items());
        events.publishEvent(new OrderCancelled(orderId, reason));
    }
}

@Service
public class OrderService {
    private final CancelOrderService cancelOrder;

    @Deprecated(forRemoval = true)
    public void cancelOrder(long orderId, String reason) {
        cancelOrder.cancel(orderId, reason); // giữ tương thích tạm thời
    }
}
```

Ở chiều ngược lại — **refactor khỏi over-engineering**: với module thông báo có `EmailSenderStrategy`, `DefaultEmailSenderStrategy` và `EmailSenderStrategyFactory`, hãy áp dụng phép thử: *"Nếu xoá interface và factory này rồi gọi thẳng, có gì khó hơn không?"* Câu trả lời là không gì cả — Spring AOP vẫn tạo CGLIB proxy bình thường cho class cụ thể, Mockito vẫn mock trực tiếp được class. Inline factory và gộp thành một bean duy nhất:

```java
// SAU KHI GỠ OVER-ENGINEERING: 3 class vô nghĩa -> 1 bean thẳng thắn
@Component
public class EmailSender {
    public void send(Email email) {
        // logic gửi mail trực tiếp
    }
}
```

Với những đợt thay thế quy mô lớn kéo dài nhiều tuần (ví dụ thay cả `LegacyPricingEngine`), kết hợp ba kỹ thuật giúp team vẫn deploy mỗi ngày mà không đóng băng tính năng:

- **Branch by Abstraction:** đặt interface trước thành phần cũ, viết bản mới sau cùng interface, chạy song song so kết quả (Mục 6), chuyển hẳn rồi xoá cái cũ.
- **Strangler Fig:** đặt lớp định tuyến trước hệ thống cũ, di chuyển dần từng chức năng sang hệ thống mới.
- **Parallel Change (Expand/Contract):** thêm API/cột mới song song API/cột cũ, chuyển toàn bộ nơi gọi, sau đó mới xoá bản cũ.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Vừa refactor cấu trúc vừa tiện tay sửa bug trong cùng một PR

- **Triệu chứng:** Sau PR "dọn code cho sạch", tổng tiền một nhóm đơn VIP bị lệch vài nghìn đồng; diff 1.200 dòng trộn lẫn move file và đổi công thức khiến không ai tìm ra nguyên nhân.
- **Nguyên nhân:** Đội hai chiếc mũ cùng lúc; đổi luôn giá trị kỳ vọng trong test khi thấy hành vi cũ trông kỳ cục.
- **Cách phát hiện:** PR gắn nhãn `refactor:` nhưng có sửa giá trị assertion của test cũ.
- **Cách sửa:** Tách tuyệt đối thành hai PR: PR refactor giữ nguyên 100% assertion xanh; PR sửa bug mở riêng sau đó với diff 5–10 dòng rõ ràng.

### 4.2 Viết lại toàn bộ trên nhánh Git sống nhiều tuần

- **Triệu chứng:** Nhánh `refactor/order-v2` chạy 5 tuần, mỗi sáng phải giải quyết hàng chục conflict với `main`, cuối cùng phải bỏ luôn vì rủi ro merge quá lớn.
- **Nguyên nhân:** Coi refactor như một dự án biệt lập thay vì chuỗi bước nhỏ luôn deploy được.
- **Cách phát hiện:** Pull Request refactor mở quá 3–5 ngày hoặc vượt 1.000 dòng diff.
- **Cách sửa:** Chia thành từng PR nhỏ merge trong ngày (Extract Method, tách 1 use case, chuyển 1 nhánh Strategy); dùng Branch by Abstraction và feature flag nếu cần nhiều tuần.

### 4.3 Test mock quá sâu vào chi tiết nội bộ nên gãy hàng loạt khi refactor

- **Triệu chứng:** Đổi tên một method helper hoặc tách class nhỏ là 40 unit test đỏ rực dù đầu vào/đầu ra API không hề đổi; ngược lại, lên production vẫn bug vì mock hết mọi thứ.
- **Nguyên nhân:** Test dùng `verify(helper).computeInternal(...)` khoá chặt vào cấu trúc nội bộ thay vì kiểm chứng hành vi bên ngoài.
- **Cách phát hiện:** Chỉ đổi cấu trúc bên trong method mà test bị vỡ liên tục.
- **Cách sửa:** Viết characterization test ở ranh giới đầu vào/đầu ra của use case; chỉ mock/fake các biên hạ tầng (DB, HTTP đối tác, clock).

### 4.4 Trích abstraction quá sớm trước Rule of Three (sai trục thay đổi)

- **Triệu chứng:** Interface `DiscountRule` thiết kế khi mới có 1 loại voucher; sang loại thứ hai không vừa chữ ký nên phải nhồi thêm 3 tham số nullable và cờ boolean.
- **Nguyên nhân:** Đoán mò trục mở rộng lúc thiết kế ban đầu thay vì dựa trên bằng chứng từ các biến thể thật.
- **Cách phát hiện:** Interface mới tạo đã phải đổi chữ ký liên tục ở 2–3 PR kế tiếp hoặc có nhiều tham số chỉ một implementation dùng tới.
- **Cách sửa:** Áp dụng **YAGNI** và **Rule of Three**: chấp nhận lặp khi mới có 1–2 biến thể, chỉ trích pattern khi xuất hiện ví dụ thật thứ 3 để nhìn rõ phần chung và phần biến đổi. (Ngoại lệ duy nhất đáng đầu tư sớm: **Adapter** bọc SDK/API đối tác ngoài vì chi phí gỡ SDK khỏi 15 file về sau rất đắt).

:::pitfall Tự ý dọn code lớn ngay trước đợt cao điểm (Flash Sale / Tết)
Mọi refactor đều mang rủi ro hồi quy dù có test. Luôn gắn công việc refactor với một ticket nghiệp vụ sắp chạm vào đúng vùng code đó (nguyên tắc *"làm cho thay đổi dễ, rồi thực hiện thay đổi dễ đó"*), và tôn trọng tuyệt đối lịch đóng băng thay đổi (code freeze) trước cao điểm.
:::

## 5. Trade-off và khi nào không dùng

| Khía cạnh | Thiếu cấu trúc (Under-engineering) | Thừa cấu trúc (Over-engineering) |
|---|---|---|
| **Dấu hiệu** | Method 400 dòng, `switch` lặp, God Service > 10 bean | Interface 1 cài đặt, Factory bọc 1 `new`, generic thừa |
| **Chi phí thực tế** | Sửa 1 chỗ vỡ chỗ khác, merge conflict liên tục | Thêm 1 field phải sửa 8 file, onboard dev mới chậm |
| **Rủi ro chính** | Lỗi hồi quy trên production | Trì trệ giao hàng, abstraction sai trục phải đập bỏ |
| **Cách xử lý** | Refactor từng bước tới pattern | Inline, gộp class, xoá tầng thừa |

**Khi nào KHÔNG nên refactor:**

- **Code xấu nhưng ổn định và không ai sửa:** lợi ích hoàn vốn bằng 0, chỉ thêm rủi ro.
- **Chưa có cách kiểm chứng hành vi:** chưa có test và cũng chưa dựng được dữ liệu so sánh production — phải dựng lưới an toàn trước khi đụng vào.
- **Code sắp bị thay thế hoàn toàn trong vài tuần tới** hoặc đang ở giai đoạn code freeze trước sự kiện lớn.

Cây quyết định nhanh trước khi refactor tới hoặc khỏi một pattern:

```text
Vùng code này có hay bị sửa không? (kiểm tra git log 6–12 tháng)
  - Hiếm khi sửa -> ĐỂ YÊN, dù code nhìn xấu
  - Sửa thường xuyên:
      Ranh giới với SDK/API ngoài? -> Bọc Adapter sớm
      Đã có >= 3 biến thể thật?    -> Refactor từng bước tới pattern
      Mới 1–2 biến thể?            -> Giữ đơn giản (YAGNI, Rule of 3)

Nghi ngờ một tầng abstraction đang thừa?
  Hỏi: "Nếu xoá tầng này và gọi thẳng, việc gì trở nên khó hơn?"
  - "Không gì cả" -> Xoá / inline ngay
```

## 6. Vận hành production: Parallel Run, Feature Flag và ArchUnit

Với đường code nhạy cảm như tính tiền, unit test trên máy chưa đủ để bảo đảm không có quy tắc ngầm nào từ năm 2019 bị sót. Hãy kết hợp **Branch by Abstraction** với **Parallel Run (shadow comparison)** ngay trên traffic production thật:

```flow
title: Parallel Run: chạy cả bản cũ và mới, luôn trả kết quả cũ, đo sai lệch
actors: Checkout, LegacyPricing, NewPricing, Metrics
Checkout -> LegacyPricing: price(cart)
LegacyPricing --> Checkout: 390.000
Checkout -> NewPricing: price(cart) | Chạy khi feature flag compare đang bật.
NewPricing --> Checkout: 389.000
Checkout -> Metrics: pricing.mismatch +1 | Lệch 1.000: ghi log/metric điều tra, KHÔNG làm hỏng đơn.
note Checkout: vẫn trả 390.000 (kết quả cũ) cho khách
```

```java
@Primary
@Component
class ComparingPricingEngine implements PricingEngine {
    private final PricingEngine legacy;
    private final PricingEngine candidate;
    private final MeterRegistry registry;
    private final FeatureFlags flags;

    ComparingPricingEngine(@Qualifier("legacyPricing") PricingEngine legacy,
                           @Qualifier("newPricing") PricingEngine candidate,
                           MeterRegistry registry, FeatureFlags flags) {
        this.legacy = legacy;
        this.candidate = candidate;
        this.registry = registry;
        this.flags = flags;
    }

    @Override
    public Money price(Cart cart) {
        Money oldPrice = legacy.price(cart);
        if (!flags.isEnabled("pricing.compare-new")) {
            return oldPrice;
        }
        try {
            Money newPrice = candidate.price(cart);
            if (!newPrice.equals(oldPrice)) {
                registry.counter("pricing.compare", "result", "mismatch").increment();
                log.warn("Lệch giá cart={} legacy={} new={}", cart.id(), oldPrice, newPrice);
            }
            return flags.isEnabled("pricing.use-new") ? newPrice : oldPrice;
        } catch (RuntimeException e) {
            registry.counter("pricing.compare", "result", "error").increment();
            return oldPrice; // lỗi bản mới tuyệt đối không được ảnh hưởng đơn thật
        }
    }
}
```

Ba nguyên tắc vận hành bắt buộc sau khi deploy refactor:

1. **Chỉ Parallel Run cho code không có tác dụng phụ** (tính toán thuần). Chỉ bật `pricing.use-new` theo phần trăm (canary) sau khi `mismatch == 0` và `error == 0` liên tục qua ít nhất một chu kỳ sale/cuối tuần.
2. **Theo dõi chỉ số nghiệp vụ, không chỉ HTTP 500:** lỗi tính tiền hiếm khi ném exception; phải theo dõi **giá trị đơn trung bình (AOV)** và **tỉ lệ đặt hàng thành công**. Xoá ngay code cũ và feature flag sau khi ổn định để flag không thành nợ mới.
3. **Khoá kiến trúc chống trượt ngược bằng ArchUnit:** biến các quyết định dọn anti-pattern thành test chạy tự động trong CI:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class ArchitectureTest {
    @ArchTest
    static final ArchRule sdkOnlyInsideAdapters = noClasses()
        .that().resideOutsideOfPackage("..payment.adapter..")
        .should().dependOnClassesThat().resideInAPackage("com.momo.sdk..");

    @ArchTest
    static final ArchRule noFieldInjection = GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION;
}
```

## 7. Checklist khi Review PR

Khi review PR refactor hoặc thiết kế mới trong team Java/Spring, đối chiếu nhanh 6 điểm sau:

- **PR refactor có trộn chung với sửa bug hoặc đổi hành vi không?** Kiểm tra ngay xem assertion của các test cũ có bị thay đổi giá trị kỳ vọng không.
- **Trước khi đụng legacy code đã có characterization test bao đầu vào/đầu ra chưa?** Từ chối các PR sửa lớn trên code tính tiền/trạng thái mà không có lưới test bảo vệ.
- **Constructor của `@Service` có phình quá 7–8 dependency hoặc có field mutable không?** Cảnh báo sớm God Service và bẫy bean singleton giữ trạng thái.
- **Có lời gọi `applicationContext.getBean()` (Service Locator) hoặc `@Autowired` trên field không?** Yêu cầu chuyển sang constructor injection, `ObjectProvider<T>` hoặc `List<T>`.
- **PR có sinh thêm cặp `XxxService` + `XxxServiceImpl` với đúng 1 cài đặt mà không phải port biên không?** Áp phép thử *"xoá tầng này thì cái gì khó hơn?"* để chặn over-engineering ngay từ lúc review.
- **Sau khi rollout Parallel Run xong đã có ticket dọn code cũ và feature flag chưa?**

## 8. Góc phỏng vấn

Phỏng vấn Senior không chấm xem bạn kể được bao nhiêu tên pattern, mà chấm **quy trình giữ an toàn cho production khi refactor** và **tiêu chí nhận diện over-engineering / anti-pattern**.

:::interview "Bạn refactor một khối `switch` lớn theo trạng thái đơn hàng sang State/Strategy thế nào để không gãy hành vi đang chạy?"
**Trả lời mẫu:**
Áp dụng quy trình từng bước nhỏ luôn deploy được và tuân thủ quy tắc **hai chiếc mũ** (không trộn refactor với đổi hành vi):
1. **Bước 0 — Rà toàn bộ nguồn ghi trạng thái:** tìm mọi chỗ đọc/ghi cột `status` trong code chính, job batch và SQL tay.
2. **Bước 1 — Dựng Characterization Test dạng bảng:** khoá lại kết quả hiện tại của mọi cặp `(trạng thái nguồn, thao tác)` (ưu tiên lấy mẫu dữ liệu production), ghi nhận cả hành vi cũ đang sai mà chưa sửa.
3. **Bước 2 — Gom luật & chuyển sang State/Strategy:** nếu `switch` theo vòng đời, đưa luật chuyển hợp lệ vào `enum OrderState` có method (giữ side-effect như hoàn tiền/trả kho trong service, không nhét bean vào enum); nếu theo loại biến thể, chuyển từng nhánh sang Strategy + `Map` theo enum key. Chạy test xanh sau từng bước nhỏ.
4. **Bước 3 — Đóng cửa sau & chống race condition:** bỏ `setStatus()`, lưu `@Enumerated(EnumType.STRING)`, thêm `@Version` (optimistic locking) hoặc `UPDATE ... WHERE status = :expected` cho batch job.
5. **Bước 4 — Sửa lỗi nghiệp vụ trong commit riêng** và cập nhật test tương ứng. Với đường tính tiền rủi ro cao, dùng **Parallel Run** so sánh bản cũ/mới trên traffic thật trước khi chuyển hẳn.

**Follow-up hay gặp:**
- *"Characterization test khác unit test thông thường ở điểm nào?"* → Unit test kiểm chứng code có đúng **đặc tả mong muốn** hay không; characterization test ghi lại **hành vi thực tế đang chạy** của legacy code (kể cả bug ẩn) để làm lưới an toàn chắc chắn bạn không vô tình làm thay đổi thứ gì khi tái cấu trúc.
- *"Job batch cập nhật trạng thái trực tiếp bằng SQL thì đưa vào luật State chung ra sao?"* → Chuyển job gọi qua service/use case dùng chung; nếu khối lượng quá lớn buộc chạy bulk SQL thì bắt buộc kiểm tra trạng thái nguồn ngay trong mệnh đề `WHERE status = :expected` và đồng bộ bảng chuyển trạng thái trong tài liệu/integration test.

**Bị trừ điểm:** tuyên bố sẽ "viết lại sạch từ đầu"; trộn sửa bug vào PR refactor; quên kiểm tra job batch và chuyển trạng thái đồng thời (`@Version`).
:::

:::interview "Khi nào design pattern trở thành over-engineering? Bạn dùng tiêu chí nào để quyết định?"
**Trả lời mẫu:**
Pattern thành over-engineering khi **chi phí gián tiếp (số file phải đọc, số file phải sửa khi thêm 1 field) vượt quá lợi ích linh hoạt thật sự**. Dấu hiệu phổ biến trong Java/Spring: tạo cặp `XxxService` + `XxxServiceImpl` cho mọi class chỉ có 1 cài đặt; Factory chỉ bọc 1 lệnh `new`; `AbstractBaseProcessor<T, R, C>` generic cho hai bài toán chẳng giống nhau; hoặc đẩy sự kiện qua event bus cho tác vụ đồng bộ chỉ có 1 listener.

Ba tiêu chí ra quyết định thực dụng:
- **Bằng chứng thay đổi (Git log / backlog):** chỉ đầu tư abstraction ở nơi thực sự hay đổi (YAGNI).
- **Rule of Three:** lần 1 viết đơn giản, lần 2 chấp nhận lặp nhẹ, tới biến thể thật thứ 3 mới trích pattern để nhìn đúng trục thay đổi.
- **Phép thử xoá tầng:** hỏi *"nếu xoá tầng này và gọi thẳng, cái gì khó hơn?"* — không trả lời được thì xoá (Spring vẫn CGLIB proxy và Mockito vẫn mock class bình thường).
- **Ngoại lệ hợp lý:** ranh giới với hệ thống ngoài (SDK thanh toán, API đối tác) đáng bọc **Adapter** ngay từ đầu vì chi phí gỡ SDK khỏi hàng chục file về sau quá cao.

**Follow-up hay gặp:**
- *"Có nên tạo interface cho mọi `@Service` trong Spring Boot không?"* → Không. Chỉ tạo interface cho port ranh giới (repository, client ngoài) hoặc điểm mở rộng có >= 2 cài đặt. Service nghiệp vụ nội bộ dùng class trực tiếp giúp giảm một nửa số file và điều hướng IDE nhanh hơn.
- *"Under-engineering có dấu hiệu gì và bạn cân bằng hai thái cực thế nào?"* → Dấu hiệu là method hàng trăm dòng, `if-else` lặp ở nhiều file, God Service liên tục xung đột merge. Cân bằng bằng cách nhìn vào **tần suất thay đổi**: code ít sửa thì chấp nhận đơn giản, code hay sửa mới trích cấu trúc vừa đủ.

**Bị trừ điểm:** trả lời "càng áp dụng nhiều pattern code càng chuẩn"; không đưa ra tiêu chí đo đạc cụ thể.
:::

:::interview "Kể các anti-pattern hay gặp trong codebase Spring Boot (God Service, Singleton giữ state, Service Locator, Interface thừa): tác hại và cách xử lý?"
**Trả lời mẫu:**
- **God Service:** class vài nghìn dòng, > 8–10 dependency, gây merge conflict liên tục và test phải mock nặng. Sửa bằng cách **tách dần từng use case** theo điểm nóng `git log`, giữ service cũ làm lớp chuyển tiếp `@Deprecated` trong lúc di chuyển, đẩy luật bất biến về entity.
- **Bean singleton giữ state theo request:** field mutable trong `@Service` gây race condition lẫn dữ liệu giữa các khách dưới tải. Sửa bằng cách mọi field của bean phải là dependency `final`, trạng thái đi qua tham số method.
- **Service Locator (`applicationContext.getBean()`):** giấu phụ thuộc khỏi constructor, test khó, thiếu bean chỉ nổ lúc runtime khi chạy tới dòng đó. Sửa bằng constructor injection; nếu cần nạp lazy hoặc nhiều cài đặt thì inject `ObjectProvider<T>` hoặc `List<T>`.
- **Interface cho mọi class & Field injection:** tạo file thừa, giấu phụ thuộc và cản trở tính bất biến. Bỏ interface 1 cài đặt nội bộ, chuyển hết sang constructor injection và khoá lại bằng ArchUnit.

**Follow-up hay gặp:**
- *"`ObjectProvider<T>` khác gọi `applicationContext.getBean()` trực tiếp thế nào?"* → `ObjectProvider<T>` khai báo tường minh kiểu phụ thuộc `T` ngay trong constructor nên vẫn đọc rõ đồ thị phụ thuộc và dễ mock/fake trong unit test, trong khi vẫn hỗ trợ lấy bean lazy, tuỳ chọn (`getIfAvailable`) hoặc tạo mới bean scope `prototype`.
- *"Anemic domain model có phải lúc nào cũng xấu không?"* → Không hẳn: với dịch vụ CRUD mỏng gần như không có luật bất biến phức tạp, tách data và service đơn giản lại dễ hiểu. Nó chỉ trở thành vấn đề khi nghiệp vụ giàu quy tắc (đơn hàng, ví tiền, tồn kho) nhưng entity mở toang setter để mọi service tự ý sửa phá vỡ tính nhất quán.

**Bị trừ điểm:** chỉ kể tên anti-pattern mà không nêu cách phát hiện thực tế; đề xuất tách God Service bằng một đợt viết lại lớn đóng băng tính năng.
:::

## Key takeaways

- Refactoring chỉ đổi cấu trúc, giữ nguyên 100% hành vi; tuyệt đối không trộn refactor với sửa bug trong cùng một commit (quy tắc hai chiếc mũ).
- Luôn dựng characterization test ở ranh giới đầu vào/đầu ra trước khi sửa legacy code, đi từng bước nhỏ để mọi PR đều deploy được trong ngày.
- Dùng dữ liệu `git log` (tần suất sửa × độ phức tạp × co-change) để chỉ refactor ở điểm nóng thật sự; code xấu nhưng không ai đụng thì để yên.
- Chặn over-engineering bằng YAGNI, Rule of Three và phép thử "xoá tầng này thì gì khó hơn"; ngoại lệ duy nhất đáng đầu tư sớm là Adapter ở ranh giới ngoài.
- Dọn các anti-pattern Spring (God Service, singleton giữ state, Service Locator, `*ServiceImpl` thừa) và khoá kiến trúc bằng ArchUnit trong CI.
- Với đường code tính tiền rủi ro cao, dùng Branch by Abstraction + Parallel Run đo sai lệch trên traffic thật trước khi chuyển hẳn và dọn flag.
