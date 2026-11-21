---
id: art-refactoring-to-patterns
slug: refactoring-to-patterns
title: "Refactor bằng pattern: từ if-else tới Strategy/State và khi nào là thừa"
summary: "Quy trình refactor an toàn có test bảo vệ, đổi switch thành Strategy và State từng bước, Null Object, tách God service, nhận diện over-engineering và anti-pattern trong code Spring, triển khai bằng parallel run."
topic: design-pattern
subtopic: "Thiết kế & refactoring"
level: advanced
readTimeMin: 29
tags: [refactoring, strategy, state, null-object, over-engineering, anti-pattern, god-object, characterization-test]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-22, q-design-pattern-23, q-design-pattern-24]
relatedArticles: [strategy-pattern, state-pattern, design-patterns-modern-java, extensible-design-patterns]
---

Hiếm ai được thiết kế hệ thống từ trang giấy trắng. Công việc thật của một Senior là nhận một method 400 dòng đang chạy production và làm nó dễ thay đổi hơn mà **không làm gãy hành vi**, đồng thời đủ tỉnh táo để không biến nó thành 40 class không ai cần. Bài này bàn cả hai chiều: refactor **tới** pattern khi code đau thật, và refactor **khỏi** pattern khi abstraction là thừa. Phỏng vấn Senior hay hỏi "bạn refactor khối `switch` này thế nào" và "khi nào pattern thành over-engineering"; người phỏng vấn muốn nghe quy trình và tiêu chí, không phải tên pattern.

## 1. Tổng quan: refactor bằng pattern là gì và tại sao cần

Mục này trả lời: khi nào code hiện có cần pattern, khi nào pattern là vấn đề, và vì sao phải làm từng bước.

### 1.1 Vấn đề cần giải quyết

Hai module của **ShopNow** đau theo hai kiểu ngược nhau:

- **Thiếu cấu trúc.** `OrderService` dài 2.800 dòng, constructor nhận 17 phụ thuộc. Method `calculateTotal()` có `switch` theo loại voucher lồng trong `switch` theo loại khách. Quý vừa rồi 9 trong 14 lỗi production của nhóm đặt hàng nằm ở file này; mỗi pull request chạm vào nó đều xung đột với pull request khác.
- **Thừa cấu trúc.** Module thông báo có `NotificationStrategyFactoryProvider`, `AbstractNotificationHandlerBase<T, C>`, 12 interface mỗi cái một cài đặt, tổng cộng 43 class để gửi email và SMS. Thêm một trường vào email mất hai ngày vì phải sửa 9 file; người mới mất một tuần mới lần ra luồng gửi.

Lần thử trước, đội viết lại `OrderService` "cho sạch" trong một nhánh riêng suốt sáu tuần. Nhánh đó không bao giờ merge được: hành vi cũ có hàng chục trường hợp đặc biệt không ai nhớ, và code chính đã đổi quá nhiều.

### 1.2 Refactor bằng pattern là gì

**Refactoring** là thay đổi **cấu trúc** bên trong của code mà **không đổi hành vi** quan sát được từ bên ngoài. **Refactor bằng pattern** là dùng pattern làm đích đến của chuỗi refactoring: đi từng bước nhỏ, mỗi bước giữ test xanh, cho tới khi cấu trúc mới hiện ra. Ý tưởng này được hệ thống hoá trong sách *Refactoring to Patterns* của Joshua Kerievsky (2004): pattern là nơi bạn **tiến tới** khi code đòi hỏi, không phải thứ đặt vào từ đầu; và khi pattern không còn cần, bạn refactor **ra khỏi** nó.

Giống sửa nhà khi cả gia đình vẫn đang ở: không đập hết xây lại, mà chống đỡ trước (test), sửa từng phòng, mỗi tối nhà vẫn ở được. Phép so sánh dừng ở chỗ: code có thể chạy song song bản cũ và bản mới để so kết quả, nhà thì không.

```text
 Code đau (smell)  --test bảo vệ-->  bước nhỏ 1 -> bước nhỏ 2 -> ... -> pattern
        ^                                                              |
        +------- pattern thừa: inline, xoá tầng, quay về đơn giản <----+
```

### 1.3 Dùng để làm gì

- Thay `switch`/`if-else` theo **loại** bằng Strategy, theo **trạng thái** bằng State.
- Thay chuỗi kiểm tra `null` rải rác bằng Null Object.
- Tách God service theo use case, đẩy luật về đúng chỗ.
- Gỡ abstraction thừa: interface một cài đặt, factory bọc một `new`, tầng chuyển tiếp.
- Chuẩn bị chỗ cho một thay đổi lớn sắp tới ("làm cho thay đổi dễ, rồi làm thay đổi dễ đó").

### 1.4 Vì sao chọn cách này (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Để nguyên, vá thêm | Không tốn công trước mắt | Chi phí mỗi thay đổi tăng dần, lỗi hồi quy | Code sắp bỏ, hiếm khi chạm vào |
| Viết lại toàn bộ | Thiết kế sạch từ đầu | Mất hành vi ẩn, nhánh sống lâu không merge được, rủi ro cao | Module nhỏ, có đặc tả và test đầy đủ |
| **Refactor từng bước tới pattern** | Luôn deploy được, rủi ro chia nhỏ, giữ hành vi | Cần kỷ luật và test; chậm hơn cảm giác | Code đang sống, thay đổi thường xuyên |

**Khi nào không nên refactor:**

- Code xấu nhưng **ổn định và không ai sửa**: chi phí refactor không được hoàn lại.
- Không có cách nào kiểm chứng hành vi (không test, không thể viết test, không so được với production): dựng lưới an toàn trước.
- Ngay trước một đợt cao điểm (sale lớn): hoãn thay đổi cấu trúc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Strategy](strategy-pattern), [State](state-pattern), [Decorator](decorator-pattern). Bài dùng các nguyên lý SOLID (đặc biệt Single Responsibility và Open/Closed) ở mức nhắc tên.

- **Mục 2**: thuật ngữ (characterization test, code smell, YAGNI, Rule of Three...).
- **Mục 3**: quy trình refactor an toàn; bảng smell → pattern; dấu hiệu over-engineering và anti-pattern.
- **Mục 4**: refactor `calculateTotal()`, Null Object, tách God service, gỡ pattern thừa.
- **Mục 5–6**: bẫy và tiêu chí quyết định.
- **Mục 7**: triển khai lên production bằng parallel run và feature flag; giữ kiến trúc bằng test.
- **Mục 8**: trả lời phỏng vấn.

Đọc xong, bạn có một quy trình cụ thể để đổi cấu trúc code đang chạy, và tiêu chí để nói "chỗ này chưa cần pattern".

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom thuật ngữ của bài.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Refactoring** | Đổi cấu trúc, giữ nguyên hành vi | Tách `calculateTotal()` thành các strategy |
| **Code smell** | Dấu hiệu bề mặt gợi ý vấn đề thiết kế | Method dài, `switch` lặp lại ở nhiều nơi |
| **Characterization test** | Test ghi lại hành vi **hiện tại** của code (kể cả hành vi lạ), dùng làm lưới an toàn | Bảng 60 trường hợp tính tổng đơn |
| **God object / God service** | Class biết và làm quá nhiều việc | `OrderService` 2.800 dòng |
| **YAGNI** | "You Aren't Gonna Need It": không xây cho nhu cầu chưa có | Không tạo plugin system cho 2 kênh thông báo |
| **Rule of Three** | Lần thứ ba gặp cùng dạng lặp mới trích abstraction | Voucher loại thứ ba xuất hiện mới tách Strategy |
| **Over-engineering** | Cấu trúc phức tạp hơn mức bài toán cần | 43 class để gửi email và SMS |
| **Anti-pattern** | Cách làm phổ biến nhưng gây hại | Service Locator, singleton giữ state |
| **Null Object** | Object "không làm gì" thay cho `null`, cùng interface | `NoVoucher` giảm 0 đồng |
| **Parallel run** | Chạy bản cũ và bản mới cùng lúc, dùng kết quả cũ, so sánh và ghi nhận khác biệt | So tổng đơn cũ và mới trên production |
| **Feature flag** | Công tắc bật/tắt đường code mới lúc chạy | `pricing.new-engine.enabled` |

**Mô hình tư duy:** thước đo của thiết kế là **chi phí của thay đổi tiếp theo**: số file phải đọc để hiểu, số file phải sửa, xác suất làm hỏng thứ khác. Thiếu cấu trúc và thừa cấu trúc đều làm con số đó tăng.

## 3. Cơ chế hoạt động

Mục này mô tả quy trình refactor an toàn, cách ánh xạ smell sang pattern, và cách nhận ra chiều ngược lại.

### 3.1 Quy trình refactor an toàn

```text
 1. Khoanh vùng   : chọn MỘT smell, một method; không "dọn cả file"
 2. Dựng lưới     : characterization test cho hành vi hiện tại
 3. Bước nhỏ      : mỗi bước là một phép biến đổi cơ học (extract, move, rename)
 4. Chạy test     : xanh -> commit; đỏ -> hoàn tác bước vừa rồi, không vá
 5. Lặp lại       : cho tới khi cấu trúc đích hiện ra
 6. Triển khai    : pull request nhỏ; đường code rủi ro thì parallel run
 7. Sau đó mới    : đổi hành vi / thêm tính năng trong commit riêng
```

Hai quy tắc giữ quy trình này an toàn:

1. **Hai chiếc mũ**: tại một thời điểm hoặc đang refactor (không đổi hành vi), hoặc đang đổi hành vi (không đổi cấu trúc). Không bao giờ cả hai trong một commit; khi test đỏ bạn sẽ không biết lỗi do đâu.
2. **Luôn deploy được**: mọi commit trên nhánh chính đều chạy được. Không có nhánh refactor sống sáu tuần.

IDE làm phần lớn các bước cơ học (Extract Method, Move Method, Replace Conditional with Polymorphism) chính xác hơn tay người.

### 3.2 Từ smell tới pattern

| Smell | Câu hỏi kiểm tra | Đích refactor |
|---|---|---|
| `switch`/`if-else` theo **loại**, lặp ở nhiều method | Thêm loại mới phải sửa mấy chỗ? | Strategy (key nghiệp vụ) |
| `switch` theo **trạng thái** trong nhiều method | Luật chuyển trạng thái đọc được ở một chỗ không? | State (`enum` có method) |
| Kiểm tra `null` cho cùng một thứ ở khắp nơi | "Không có" có phải một trường hợp hợp lệ? | Null Object hoặc `Optional` |
| Constructor nhiều tham số, tạo object rải rác | Có truyền nhầm tham số được không? | Builder, static factory |
| Code nghiệp vụ `import` SDK ngoài | Đổi nhà cung cấp sửa mấy file? | Adapter |
| Hai class chép nhau 80% | Phần khác nhau là vài bước hay cả thuật toán? | Template callback hoặc Strategy |
| Class vài nghìn dòng, hơn 8 phụ thuộc | Class này có mấy lý do để thay đổi? | Tách theo use case, Facade mỏng |
| Log, metric, retry viết tay ở từng client | Có thể bọc ngoài không? | Decorator hoặc AOP |

Smell là gợi ý, không phải lệnh. Một `switch` duy nhất, ở một chỗ, ba nhánh ổn định không cần Strategy.

### 3.3 Nhận diện over-engineering

Chiều ngược lại cũng có smell riêng:

- Interface có **đúng một** cài đặt, không ở ranh giới module, không có kế hoạch cho cài đặt thứ hai.
- Factory, Provider, Manager chỉ chuyển tiếp một lời gọi.
- Tham số generic mà mọi nơi dùng đều điền cùng một kiểu.
- Strategy được chọn bằng một hằng số cấu hình chưa từng đổi.
- Event cho việc luôn có đúng một listener và phải chạy đồng bộ.
- Để hiểu một luồng đơn giản phải mở hơn năm file.

Phép thử nhanh: **"nếu xoá tầng này và gọi thẳng, cái gì khó hơn?"** Nếu câu trả lời là "không gì cả", tầng đó là chi phí thuần.

**Ngoại lệ đáng đầu tư sớm:** ranh giới với hệ thống bên ngoài (SDK thanh toán, API đối tác). Chi phí thêm Adapter lúc đầu nhỏ, chi phí gỡ SDK khỏi 14 file về sau lớn; đây là chỗ YAGNI nhường cho quản trị rủi ro.

### 3.4 Anti-pattern hay gặp trong code Spring

| Anti-pattern | Triệu chứng | Hướng sửa |
|---|---|---|
| God service | Vài nghìn dòng, hơn 10 phụ thuộc, mọi thay đổi đều chạm vào | Tách theo use case; luật vào domain object |
| Bean singleton giữ trạng thái | Field không `final` thay đổi theo request; lỗi chỉ dưới tải | Truyền qua tham số; field chỉ là phụ thuộc bất biến |
| Service Locator | `applicationContext.getBean()` trong code nghiệp vụ | Constructor injection, `ObjectProvider`, `List<T>` |
| Interface cho mọi class | `XxxService` + `XxxServiceImpl` hàng loạt | Interface chỉ ở ranh giới hoặc khi có nhiều cài đặt |
| Field injection | `@Autowired` trên field, không tạo được object trong test | Constructor injection, field `final` |
| Anemic domain model | Entity chỉ có getter/setter, mọi luật nằm ở service | Đưa luật bảo vệ bất biến vào entity (`order.cancel()`) |

### 3.5 Chọn chỗ để refactor: điểm nóng

Codebase nào cũng có nhiều chỗ xấu; thời gian refactor có hạn. Chỗ đáng sửa trước là nơi **vừa phức tạp vừa thay đổi thường xuyên**: code xấu mà không ai đụng tới thì không gây chi phí. Ba tín hiệu đo được:

1. **Tần suất thay đổi**: file nào được sửa trong nhiều commit nhất trong 6–12 tháng gần đây (mục 4.7).
2. **Độ phức tạp**: số dòng, độ sâu lồng nhau, số nhánh (cyclomatic complexity). Một file 2.000 dòng sửa mỗi tuần là ứng viên số một; một file 2.000 dòng không ai sửa trong hai năm có thể để yên.
3. **Thay đổi kéo theo**: các file thường được sửa **cùng một commit** dù không có quan hệ rõ ràng trong code (thêm loại phí ship luôn phải sửa `OrderService`, `InvoiceService` và `ShippingLabelPrinter`). Đó là dấu hiệu một khái niệm bị rải ở nhiều nơi, đúng loại vấn đề mà Strategy hay Facade giải quyết.

Kết hợp với **độ phủ test** của vùng đó: điểm nóng chưa có test cần characterization test (mục 4.1) trước khi đụng vào.

### 3.6 Refactor lớn mà không dừng phát triển

Kỹ thuật ở mục 3.1 hợp với thay đổi nhỏ trong vài giờ. Thay thế cả một thành phần (động cơ tính giá cũ viết từ 2019) mất nhiều tuần, trong khi đội vẫn phải giao tính năng. Ba kỹ thuật giữ hệ thống luôn deploy được:

| Kỹ thuật | Cách làm | Hợp với |
|---|---|---|
| **Branch by abstraction** | Đặt một interface trước thành phần cũ, mọi nơi gọi qua interface; viết cài đặt mới sau cùng interface; chuyển dần; xoá cái cũ | Thay một thành phần bên trong một ứng dụng (mục 4.6) |
| **Strangler fig** | Đặt một lớp định tuyến trước hệ thống cũ, chuyển từng chức năng sang hệ thống mới, cho tới khi hệ thống cũ không còn nhận gì | Tách dần một hệ thống lớn thành dịch vụ mới |
| **Parallel change** (expand/contract) | Thêm API mới bên cạnh API cũ, chuyển các nơi gọi, rồi xoá API cũ | Đổi chữ ký method, đổi schema (bài Migration không downtime) |

Ba kỹ thuật có chung nguyên tắc: **mỗi bước nhỏ, deploy được, quay lui được**, và hai phiên bản cùng tồn tại một thời gian có chủ đích. Refactor trên một nhánh git sống ba tuần rồi gộp một lần là cách ngược lại, và thường kết thúc bằng xung đột gộp lớn hoặc bị bỏ dở.

## 4. Sử dụng trong thực tế

Mục này refactor `calculateTotal()` của ShopNow từng bước, rồi xử lý các trường hợp còn lại.

### 4.1 Bước 0: characterization test

Trước khi sửa, khoá hành vi hiện tại. Test dạng bảng dưới đây ghi lại kết quả mà code **đang** trả về, kể cả kết quả trông sai. Để ý dòng cuối: voucher giảm 150% cho ra tổng âm; đó là lỗi, nhưng chưa sửa ở bước này.

```java
class CalculateTotalCharacterizationTest {
    private final OrderService service = TestFixtures.orderServiceWithFakes();

    @ParameterizedTest(name = "{0} {1} voucher={2} -> {3}")
    @CsvSource({
        // loại khách, tổng giỏ, voucher, tổng mong đợi (ghi từ hành vi hiện tại)
        "REGULAR, 400000, NONE,        430000",   // + phí ship 30.000
        "REGULAR, 400000, PERCENT_10,  390000",
        "VIP,     400000, PERCENT_10,  360000",   // VIP miễn phí ship
        "VIP,     400000, FIXED_50K,   350000",
        "REGULAR, 100000, FREESHIP,    100000",
        "REGULAR, 100000, PERCENT_150, -20000"    // hành vi lạ: ghi nhận, CHƯA sửa
    })
    void keepsCurrentBehaviour(String tier, long cartTotal, String voucher, long expected) {
        long actual = service.calculateTotal(TestFixtures.cart(cartTotal),
                                             TestFixtures.customer(tier), TestFixtures.voucher(voucher));
        assertThat(actual).isEqualTo(expected);
    }
}
```

Nguồn trường hợp test tốt nhất là dữ liệu thật: lấy vài trăm đơn production (đã ẩn danh), chạy qua code hiện tại, lưu kết quả làm bảng mong đợi. Cách này bắt được những trường hợp đặc biệt không ai còn nhớ.

### 4.2 Thay `switch` theo loại bằng Strategy, từng bước

Điểm xuất phát (rút gọn): `switch` theo loại voucher nằm giữa method.

```java
long calculateTotal(Cart cart, Customer customer, Voucher voucher) {
    long total = cart.total();
    long discount = 0;
    if (voucher != null) {
        switch (voucher.type()) {
            case PERCENT -> discount = total * voucher.percent() / 100;
            case FIXED -> discount = voucher.amount();
            case FREESHIP -> discount = 0;       // xử lý ở phần phí ship bên dưới
        }
    }
    long shipping = (customer.isVip() || (voucher != null && voucher.type() == FREESHIP)) ? 0 : 30_000;
    return total - discount + shipping;
}
```

**Bước 1, Extract Method.** Tách thân từng `case` thành method private (`percentDiscount`, `fixedDiscount`). Chạy test, commit.

**Bước 2, tạo interface và chuyển từng nhánh.** Tạo `DiscountRule`; chuyển **một** nhánh thành class, cho `switch` gọi sang nó. Test xanh thì chuyển nhánh tiếp theo. Trong lúc chuyển, `switch` và các class cùng tồn tại; đó là trạng thái trung gian bình thường.

```java
public interface DiscountRule {
    VoucherType type();
    long discount(long cartTotal, Voucher voucher);
    default boolean waivesShipping() { return false; }
}

@Component
class PercentDiscountRule implements DiscountRule {
    public VoucherType type() { return VoucherType.PERCENT; }
    public long discount(long cartTotal, Voucher v) { return cartTotal * v.percent() / 100; }
}

@Component
class FreeShipRule implements DiscountRule {
    public VoucherType type() { return VoucherType.FREESHIP; }
    public long discount(long cartTotal, Voucher v) { return 0; }
    @Override public boolean waivesShipping() { return true; }
}
```

**Bước 3, thay `switch` bằng tra cứu.** Khi mọi nhánh đã có class, dựng `Map<VoucherType, DiscountRule>` từ `List<DiscountRule>` (kiểm tra đủ key lúc khởi động) và xoá `switch`.

```java
long calculateTotal(Cart cart, Customer customer, Voucher voucher) {
    long total = cart.total();
    DiscountRule rule = rules.get(voucher.type());       // voucher không còn null: xem 4.3
    long shipping = (customer.isVip() || rule.waivesShipping()) ? 0 : 30_000;
    return total - rule.discount(total, voucher) + shipping;
}
```

Bảng characterization test vẫn xanh nguyên vẹn sau mỗi bước, kể cả dòng tổng âm. Điều kiện `voucher.type() == FREESHIP` rải ở phần phí ship đã biến thành `waivesShipping()`: kiến thức về voucher giờ nằm trọn trong rule của nó.

**Bước 4, commit riêng để sửa hành vi.** Giờ mới sửa lỗi giảm quá 100%: thêm `Math.min(..., cartTotal)` trong `PercentDiscountRule`, cập nhật dòng test tương ứng. Reviewer thấy rõ đây là thay đổi hành vi có chủ đích.

`switch` theo **trạng thái** đơn hàng đi theo cùng quy trình, với đích là `enum` có method; cách cài đã có ở bài [State pattern](state-pattern).

### 4.3 Null Object thay cho kiểm tra `null`

`voucher != null` xuất hiện 23 lần trong `OrderService`. "Không có voucher" là trường hợp hợp lệ, nên cho nó một object riêng. Để ý nơi tạo: chỉ một chỗ đổi `null` thành `Voucher.none()`.

```java
public record Voucher(VoucherType type, int percent, long amount) {
    private static final Voucher NONE = new Voucher(VoucherType.NONE, 0, 0);
    public static Voucher none() { return NONE; }
}

@Component
class NoDiscountRule implements DiscountRule {
    public VoucherType type() { return VoucherType.NONE; }
    public long discount(long cartTotal, Voucher v) { return 0; }
}

// Ở biên (controller / mapper), một lần duy nhất:
Voucher voucher = request.voucherCode() == null ? Voucher.none() : voucherRepo.getByCode(request.voucherCode());
```

Bên trong, không method nào còn phải hỏi `null`. Null Object hợp khi "không có" có hành vi mặc định tự nhiên (giảm 0 đồng). Khi "không có" là lỗi cần xử lý (không tìm thấy khách hàng), đừng dùng Null Object: nó sẽ che lỗi; dùng exception hoặc `Optional`.

### 4.4 Tách God service theo use case

Không tách 2.800 dòng trong một lần. Chọn use case có ranh giới rõ nhất, chuyển nó ra, giữ `OrderService` cũ làm lớp chuyển tiếp mỏng cho tới khi các nơi gọi được cập nhật.

```java
@Service
public class CancelOrderService {                      // một use case, 4 phụ thuộc thay vì 17
    private final OrderRepository orders; private final PaymentGateway payment;
    private final InventoryService inventory; private final ApplicationEventPublisher events;
    // constructor lược bớt

    @Transactional
    public void cancel(long orderId, String reason) {
        Order order = orders.getById(orderId);
        boolean wasPaid = order.isPaid();
        order.cancel(reason);                          // luật chuyển trạng thái nằm trong Order
        if (wasPaid) payment.refund(order.paymentId());
        inventory.release(order.items());
        events.publishEvent(new OrderCancelled(orderId, reason));
    }
}

@Service
public class OrderService {
    private final CancelOrderService cancelOrder;
    /** @deprecated gọi CancelOrderService trực tiếp */
    @Deprecated
    public void cancelOrder(long orderId, String reason) { cancelOrder.cancel(orderId, reason); }
}
```

Mỗi use case tách ra làm `OrderService` nhỏ đi và giảm xung đột merge ngay lập tức. Thứ tự ưu tiên: tách phần **hay thay đổi nhất** trước (xem lịch sử commit), vì đó là nơi lợi ích hoàn lại nhanh nhất.

### 4.5 Refactor khỏi pattern: gỡ tầng thừa

Module thông báo có interface một cài đặt và factory chỉ chuyển tiếp. Trước:

```java
public interface EmailSenderStrategy { void send(Email e); }
class DefaultEmailSenderStrategy implements EmailSenderStrategy { /* cài đặt duy nhất */ }
class EmailSenderStrategyFactory {
    EmailSenderStrategy create() { return new DefaultEmailSenderStrategy(); }
}
```

Sau: một bean, gọi trực tiếp.

```java
@Component
public class EmailSender {
    public void send(Email e) { /* nội dung của DefaultEmailSenderStrategy */ }
}
```

Các bước cũng nhỏ và cơ học: inline factory vào nơi gọi, đổi kiểu khai báo từ interface sang class, xoá interface. Spring vẫn tạo proxy được cho class (CGLIB), Mockito vẫn mock được class. Nếu một ngày có cách gửi thứ hai, trích lại interface mất mười phút với IDE; giữ nó "phòng khi cần" thì trả phí mỗi ngày.

### 4.6 Branch by abstraction: thay động cơ tính giá với chế độ so sánh

Động cơ tính giá cũ (`LegacyPricingEngine`) có hàng trăm quy tắc ngầm; viết lại theo Strategy là đúng hướng, nhưng không thể biết bản mới cho cùng kết quả trên mọi giỏ hàng thật. Áp dụng mục 3.6 kèm một bước **chạy song song để so sánh** trước khi chuyển hẳn:

```java
public interface PricingEngine {                                   // bước 1: abstraction
    Money price(Cart cart);
}

@Component("legacyPricing")
class LegacyPricingAdapter implements PricingEngine {              // bước 2: bọc cái cũ
    private final LegacyPricingEngine legacy;
    LegacyPricingAdapter(LegacyPricingEngine legacy) { this.legacy = legacy; }
    public Money price(Cart cart) { return legacy.calculate(cart.toLegacyFormat()); }
}

@Component("newPricing")
class StrategyPricingEngine implements PricingEngine { ... }       // bước 3: cài đặt mới

@Primary
@Component
class ComparingPricingEngine implements PricingEngine {            // bước 4: chạy cả hai, dùng kết quả cũ
    private final PricingEngine legacy, candidate;
    private final MeterRegistry registry;
    private final boolean useCandidate;                             // feature flag: pricing.use-new=false

    public Money price(Cart cart) {
        Money old = legacy.price(cart);
        try {
            Money fresh = candidate.price(cart);
            if (!fresh.equals(old)) {
                registry.counter("pricing.mismatch").increment();
                log.warn("Lệch giá giỏ {}: cũ={} mới={}", cart.id(), old, fresh);
            }
            return useCandidate ? fresh : old;
        } catch (RuntimeException e) {
            registry.counter("pricing.candidate.error").increment();
            return old;                                             // bản mới lỗi không được làm hỏng đơn
        }
    }
}
```

Trình tự triển khai:

1. Deploy với `pricing.use-new=false`: khách vẫn nhận giá cũ, bản mới chạy "trong bóng tối" trên mọi giỏ hàng thật.
2. Theo dõi `pricing.mismatch`; mỗi lệch giá là một quy tắc ngầm của bản cũ chưa được viết lại (hoặc một lỗi của bản cũ, cần nghiệp vụ quyết định giữ hay sửa).
3. Khi tỉ lệ lệch bằng 0 trong đủ lâu (ví dụ hai tuần, qua một đợt khuyến mãi lớn), bật `pricing.use-new=true`.
4. Sau một thời gian ổn định, xoá `ComparingPricingEngine` và `LegacyPricingAdapter`.

Cái giá: mỗi giỏ hàng được tính giá hai lần trong giai đoạn so sánh; nếu bản mới gọi dịch vụ ngoài, cân nhắc chỉ so sánh trên một tỉ lệ mẫu request.

### 4.7 Tìm điểm nóng từ lịch sử git

Áp dụng mục 3.5 trên repo ShopNow bằng vài lệnh git:

```bash
# File được sửa nhiều nhất trong 12 tháng (tần suất thay đổi)
git log --since="12 months ago" --format=format: --name-only -- 'src/main/**/*.java' \
  | grep -v '^$' | sort | uniq -c | sort -rn | head -10
```

```text
    142 src/main/java/vn/shopnow/order/OrderService.java
     97 src/main/java/vn/shopnow/pricing/LegacyPricingEngine.java
     61 src/main/java/vn/shopnow/order/OrderController.java
     58 src/main/java/vn/shopnow/invoice/InvoiceService.java
```

```bash
# Cặp file hay thay đổi cùng nhau với OrderService (thay đổi kéo theo)
git log --since="12 months ago" --format='--%h' --name-only \
  | awk '/^--/{c=$0; next} NF{print c, $0}' \
  | awk '{files[$1]=files[$1]" "$2} END{for(c in files) print files[c]}' \
  | grep 'OrderService.java' | tr ' ' '\n' | grep -v '^$' | grep -v 'OrderService.java' \
  | sort | uniq -c | sort -rn | head -5
```

Cách đọc kết quả: `OrderService` sửa 142 lần trong năm và thường đi cùng `InvoiceService` (58 lần), `ShippingLabelPrinter`; mở các commit đó thấy hầu hết là "thêm loại phí ship" hoặc "thêm loại khuyến mãi". Đó là bằng chứng cho việc tách Strategy cho phí ship (mục 4.2) và tách `OrderService` theo use case (mục 4.4), mạnh hơn nhiều so với cảm giác "file này dài quá". Ghép thêm số dòng của từng file (`wc -l`) hoặc độ phức tạp từ công cụ phân tích tĩnh để xếp hạng cuối cùng.

## 5. Bẫy thường gặp và sự cố

Refactoring thất bại thường do quy trình, hiếm khi do chọn sai pattern.

### 5.1 Refactor và đổi hành vi cùng lúc

- **Triệu chứng:** sau khi "dọn code", tổng tiền của một số đơn VIP lệch vài nghìn đồng; không ai biết do bước nào.
- **Nguyên nhân:** vừa tách class vừa "tiện tay" sửa công thức; diff lớn, test đổi cùng code.
- **Cách phát hiện:** pull request refactor mà có sửa giá trị mong đợi trong test.
- **Cách sửa:** hai chiếc mũ, hai loại commit. Pull request refactor không được đổi assertion của test.

### 5.2 Viết lại lớn trên nhánh sống lâu

- **Triệu chứng:** nhánh refactor nhiều tuần, xung đột merge mỗi ngày, cuối cùng bị bỏ.
- **Nguyên nhân:** coi refactor là một dự án thay vì một chuỗi bước deploy được.
- **Cách sửa:** mỗi bước một pull request nhỏ merge trong ngày; cấu trúc cũ và mới cùng tồn tại trong thời gian chuyển tiếp; đường mới chưa sẵn sàng thì ẩn sau feature flag.

### 5.3 Test mock mọi thứ nên không bảo vệ gì

- **Triệu chứng:** test xanh suốt quá trình refactor, lên production vẫn lỗi; hoặc ngược lại, mỗi lần tách class là 50 test đỏ dù hành vi không đổi.
- **Nguyên nhân:** test khẳng định **cách gọi nội bộ** (`verify(helper).computeDiscount(...)`) thay vì **kết quả**; chúng gắn chặt vào cấu trúc mà bạn đang muốn đổi.
- **Cách phát hiện:** đổi tên một method private mà test đỏ.
- **Cách sửa:** characterization test ở mức đầu vào và đầu ra của use case; chỉ thay bằng bản giả những gì ở biên (database, API ngoài).

### 5.4 Trích abstraction quá sớm, sai trục

- **Triệu chứng:** interface `DiscountRule` được thiết kế khi mới có một loại voucher; loại thứ hai xuất hiện lại không vừa interface, phải thêm tham số và cờ boolean.
- **Nguyên nhân:** đoán trục thay đổi khi chưa có ví dụ thứ hai, thứ ba.
- **Cách sửa:** chấp nhận lặp một lần; trích abstraction từ **ba ví dụ thật** (Rule of Three). Abstraction sai tốn kém hơn code lặp.

:::pitfall Dọn code không ai yêu cầu, ngay trước ngày sale
Refactor có rủi ro dù nhỏ. Gắn nó với một thay đổi nghiệp vụ sắp tới ở đúng vùng code đó, để chi phí và lợi ích cùng nằm trong một câu chuyện; và tôn trọng thời gian đóng băng thay đổi của hệ thống.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Hai thái cực đều có giá; mục tiêu là điểm cân bằng theo tốc độ thay đổi của từng vùng code.

| | Thiếu cấu trúc | Thừa cấu trúc |
|---|---|---|
| Triệu chứng | Method dài, `switch` lặp, God service | Nhiều tầng chuyển tiếp, interface một cài đặt |
| Chi phí | Sửa một chỗ hỏng chỗ khác; xung đột merge | Thêm một trường sửa nhiều file; khó lần luồng |
| Rủi ro chính | Lỗi hồi quy | Chậm, khó onboard, abstraction sai trục |
| Hướng sửa | Refactor tới pattern | Inline, xoá tầng |

```text
Vùng code này có hay thay đổi không? (xem lịch sử commit)
  - Hiếm                         -> để nguyên, dù xấu
  - Thường xuyên:
      Đã có >= 3 biến thể thật?  -> refactor tới pattern (Strategy/State/...)
      Mới 1-2 biến thể?          -> giữ đơn giản, chấp nhận lặp, chờ ví dụ thứ ba
      Là ranh giới với bên ngoài?-> Adapter sớm, kể cả khi mới có một nhà cung cấp
Tầng này xoá đi thì cái gì khó hơn?
  - Không gì cả                  -> xoá (inline)
```

## 7. Vận hành production

Refactor đúng trên máy bạn chưa đủ; đường code tính tiền phải được chứng minh trên dữ liệu thật trước khi thay thế hẳn.

**Parallel run cho đường code rủi ro.** Chạy cả cài đặt cũ và mới cho mỗi request, **trả về kết quả cũ**, so sánh và ghi nhận khác biệt. Để ý lỗi của đường mới không được ảnh hưởng request.

```java
long calculateTotal(Cart cart, Customer customer, Voucher voucher) {
    long legacy = legacyCalculator.calculate(cart, customer, voucher);
    if (flags.isEnabled("pricing.compare-new-engine")) {
        try {
            long candidate = newCalculator.calculate(cart, customer, voucher);
            String result = candidate == legacy ? "match" : "mismatch";
            meterRegistry.counter("pricing.compare", "result", result).increment();
            if (candidate != legacy) {
                log.warn("Lệch tổng tiền cart={} legacy={} new={}", cart.id(), legacy, candidate);
            }
        } catch (RuntimeException e) {
            meterRegistry.counter("pricing.compare", "result", "error").increment();
        }
    }
    return legacy;                                   // vẫn dùng kết quả cũ
}
```

Luồng của một request khi đang so sánh:

```flow
title: Parallel run: chạy cả hai, trả kết quả cũ, ghi nhận khác biệt
actors: Checkout, Bộ tính cũ, Bộ tính mới, Metric
Checkout -> Bộ tính cũ: calculate(cart)
Bộ tính cũ --> Checkout: 390.000
Checkout -> Bộ tính mới: calculate(cart) | Chỉ chạy khi feature flag so sánh đang bật.
Bộ tính mới --> Checkout: 389.000
Checkout -> Metric: pricing.compare result=mismatch | Lệch 1.000 đồng: ghi metric và log để điều tra, không báo lỗi cho khách.
note Checkout: trả về 390.000 (kết quả cũ)
```

Chỉ so sánh song song với code **không có tác dụng phụ** (tính toán thuần). Khi `mismatch` và `error` bằng 0 qua đủ chu kỳ nghiệp vụ (có cuối tuần, có đợt khuyến mãi), chuyển sang trả kết quả mới sau một feature flag bật dần theo phần trăm, rồi xoá code cũ **và** flag.

**Checklist triển khai:**

- Metric theo dõi sau mỗi lần deploy refactor: tỉ lệ lỗi và độ trễ của endpoint liên quan, cộng một chỉ số nghiệp vụ (tổng tiền trung bình đơn, tỉ lệ đặt hàng thành công). Lỗi tính tiền thường không ném exception.
- Pull request nhỏ, mỗi cái hoàn tác được độc lập; không gộp refactor với nâng cấp thư viện.
- Dọn feature flag và code chết ngay khi xong; flag sống lâu là một dạng nợ mới.

**Chọn chỗ refactor bằng dữ liệu.** Kết hợp **tần suất thay đổi** (số commit chạm vào file trong 6–12 tháng, lấy từ `git log`) với **độ phức tạp** (số dòng, cognitive complexity từ SonarQube). File vừa phức tạp vừa hay bị sửa là nơi refactor hoàn vốn nhanh nhất; file phức tạp nhưng không ai chạm thì để yên.

**Giữ cấu trúc bằng test kiến trúc.** Sau khi tách, dùng ArchUnit để cấu trúc không trượt lại. Luật dưới đây chặn code nghiệp vụ phụ thuộc trực tiếp vào SDK thanh toán.

```java
@AnalyzeClasses(packages = "vn.shopnow")
class ArchitectureTest {
    @ArchTest
    static final ArchRule sdkOnlyInAdapters = noClasses()
        .that().resideOutsideOfPackage("..payment.adapter..")
        .should().dependOnClassesThat().resideInAPackage("com.momo.sdk..");
}
```

Luật tương tự hữu ích: cấm gọi `ApplicationContext.getBean` ngoài package cấu hình (chặn Service Locator), cấm field injection, giới hạn phụ thuộc giữa các module.

## 8. Góc phỏng vấn

Câu hỏi refactoring ở mức Senior chấm quy trình và tiêu chí ra quyết định.

:::interview "Bạn refactor một khối switch lớn theo loại/trạng thái thế nào để không gãy hành vi?"
Trình tự: (1) tìm mọi nơi liên quan và viết characterization test dạng bảng, tốt nhất từ dữ liệu production; (2) từng bước cơ học nhỏ: extract method, chuyển từng nhánh thành class, thay switch bằng Map theo key nghiệp vụ (Strategy) hoặc enum có method (State); (3) test xanh sau mỗi bước, không sửa assertion; (4) sửa hành vi sai trong commit riêng; (5) đường tính tiền thì parallel run so kết quả cũ và mới, rồi bật dần bằng feature flag. Bị trừ điểm: "viết lại cho sạch", hoặc không nhắc tới test và cách triển khai.
:::

:::interview "Khi nào design pattern thành over-engineering?"
Khi chi phí gián tiếp vượt lợi ích: interface một cài đặt, factory bọc một `new`, generic không ai cần, năm file cho một luồng đơn giản. Tiêu chí: YAGNI (không xây cho nhu cầu đoán), Rule of Three (trích abstraction từ ba ví dụ thật), phép thử "xoá tầng này thì gì khó hơn". Ngoại lệ: ranh giới với hệ thống ngoài đáng có Adapter sớm. Nêu được cả chiều ngược: thiếu cấu trúc cũng có giá, và bạn từng gỡ một abstraction thừa. Bị trừ điểm: "luôn dùng pattern cho dễ mở rộng".
:::

## Key takeaways

- Refactoring đổi cấu trúc, giữ hành vi; không bao giờ trộn với thay đổi hành vi trong cùng một commit.
- Dựng characterization test trước, đi từng bước cơ học nhỏ, mọi commit đều deploy được.
- Smell gợi ý đích đến: switch theo loại → Strategy, theo trạng thái → State, null rải rác → Null Object.
- Over-engineering cũng là nợ: phép thử là "xoá tầng này thì cái gì khó hơn"; trích abstraction từ ba ví dụ thật.
- Đường code tính tiền: parallel run so cũ và mới, bật dần bằng feature flag, rồi xoá code cũ và flag.
- Ưu tiên refactor nơi vừa phức tạp vừa hay bị sửa; giữ cấu trúc mới bằng test kiến trúc.
