---
id: art-java-oop-fundamentals
slug: java-oop-fundamentals
title: "OOP trong Java: 4 tính chất, overloading/overriding, interface và abstract class"
summary: "Áp dụng OOP đúng cách trong Java 21/Spring: đóng gói bảo vệ bất biến, cơ chế overloading vs overriding và dynamic dispatch, chọn interface/abstract class/sealed interface/composition và checklist review PR."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 21
tags: [oop, encapsulation, inheritance, polymorphism, interface, abstract-class, overriding]
updatedAt: 2026-12-12
relatedQuestions: [q-java-08, q-java-28]
relatedArticles: [java-types-and-values, java-core-essentials, java-generics, java-annotations-reflection, java-enums, java-nested-classes]
---

Trong codebase Java/Spring thực tế, rất nhiều class mang mác "hướng đối tượng" nhưng thực chất chỉ là túi dữ liệu mở toang getter/setter (`@Data`) đi kèm những `@Service` chứa chuỗi `if-else` dài hàng trăm dòng. Bài này đi thẳng vào cách dùng đúng **4 tính chất OOP**, cơ chế **overloading vs overriding (dynamic dispatch)** và ranh giới chọn giữa **interface**, **abstract class**, **sealed interface** và **composition** trong Java 21 / Spring Boot 3.

*(Đã thuộc 4 tính chất OOP? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 3–4 để xem sơ đồ dynamic dispatch, luật giải xung đột `default` method, `sealed interface` và Checklist review PR.)*

## 1. Bài toán thực tế và bản chất OOP trong Java

### 1.1 Nỗi đau trong codebase thanh toán

Phiên bản đầu của module thanh toán **ShopNow** viết gọn trong hai class dưới đây — nhưng sau vài tháng vận hành, số dư ví khách hàng bị trừ âm còn mỗi lần thêm cổng thanh toán mới lại làm hỏng cổng cũ:

```java
// TRƯỚC KHI REFACTOR: dữ liệu mở toang và chuỗi if-else trộn mọi cổng thanh toán
public class Wallet {
    public long balanceVnd; // 3 service khác nhau tự ý trừ thẳng vào đây -> số dư âm!
}

@Service
public class PaymentService {
    public PaymentResult pay(String method, Order order) {
        if ("CARD".equals(method)) {
            return chargeCard(order);
        } else if ("WALLET".equals(method)) {
            order.wallet().balanceVnd -= order.totalVnd(); // quên kiểm tra số dư!
            return PaymentResult.ok();
        }
        // Thêm MOMO, VNPAY, TRẢ GÓP... lại mở đúng hàm 400 dòng này ra sửa
        throw new IllegalArgumentException("Không hỗ trợ: " + method);
    }
}
```

Ba vấn đề hiện rõ ngay trong 15 dòng code:
1. Dữ liệu (`balanceVnd`) không được bảo vệ, ai cũng sửa trực tiếp được.
2. Cách xử lý của nhiều cổng thanh toán bị nhồi chung một method.
3. Muốn thêm phương thức mới phải sửa code cũ đang chạy ổn định, và cực khó giả lập (mock) khi viết unit test.

### 1.2 Bản chất 4 tính chất OOP và phạm vi truy cập

**OOP** gom dữ liệu (field) cùng hành vi thao tác trên dữ liệu đó (method) vào từng **object** tạo ra từ bản thiết kế **class**, nhằm giảm số chỗ phải sửa khi nghiệp vụ thay đổi:

```text
Đóng gói (Encapsulation) : giấu field, sửa qua method giữ bất biến
Kế thừa  (Inheritance)   : class con kế thừa trạng thái/hành vi cha
Đa hình  (Polymorphism)  : cùng lời gọi, mỗi object chạy cách riêng
Trừu tượng (Abstraction) : làm việc với interface, ẩn chi tiết cài
```

Hai từ khoá kiểm soát cấu trúc đi kèm xuyên suốt OOP trong Java:
- **`static`**: thuộc về class, không thuộc object nào (ví dụ factory `Money.zero()`).
- **`final`**: biến không gán lại được, method không thể override, class không thể bị kế thừa (`final class Money`).

**Access modifier** quy định ranh giới hiển thị để giữ đóng gói:

| Modifier | Cùng class | Cùng package | Class con (khác package) | Mọi nơi |
|---|---|---|---|---|
| `private` | Có | Không | Không | Không |
| *(package-private)* | Có | Có | Không | Không |
| `protected` | Có | Có | Có | Không |
| `public` | Có | Có | Có | Có |

## 2. Đóng gói đúng nghĩa: bảo vệ bất biến thay vì sinh getter/setter

Nhiều dev tưởng gắn `private` lên field rồi sinh đủ getter/setter (hoặc đặt Lombok `@Data`) là đã đóng gói. Thực tế, có `setBalanceVnd(...)` thì mọi nơi vẫn gán được số âm y như field `public`.

**Bản chất của đóng gói** là object tự bảo vệ **bất biến (invariant)** — những quy tắc nghiệp vụ phải luôn đúng trong suốt vòng đời object (như "số dư ví không bao giờ âm"):

```java
// SAU KHI REFACTOR: ví tự bảo vệ quy tắc "số dư >= 0" tại đúng một chỗ
public class Wallet {
    private final long id;
    private long balanceVnd;

    public Wallet(long id, long initialVnd) {
        if (initialVnd < 0) {
            throw new IllegalArgumentException("Số dư ban đầu không được âm");
        }
        this.id = id;
        this.balanceVnd = initialVnd;
    }

    public void debit(long amountVnd) {
        if (amountVnd <= 0) {
            throw new IllegalArgumentException("Số tiền trừ phải dương");
        }
        if (amountVnd > balanceVnd) {
            throw new InsufficientBalanceException(id, amountVnd);
        }
        balanceVnd -= amountVnd; // điểm duy nhất thay đổi số dư
    }

    public long balanceVnd() {
        return balanceVnd;       // chỉ đọc, tuyệt đối không có setBalanceVnd()
    }
}
```

Lưu ý trên production: class `Wallet` trên bảo vệ bất biến khi mỗi ví chạy trên một thread; nếu nhiều request cùng trừ một ví đồng thời, bạn cần thêm khoá bi quan/lạc quan ở database hoặc cơ chế đồng bộ thread.

Kiểm chứng bất biến ngay bằng JUnit:

```java
@Test
void walletRejectsOverdraftAndKeepsBalanceUnchanged() {
    Wallet wallet = new Wallet(1L, 50_000);
    assertThatThrownBy(() -> wallet.debit(80_000))
        .isInstanceOf(InsufficientBalanceException.class);
    assertThat(wallet.balanceVnd()).isEqualTo(50_000);
}
```

## 3. Overloading, Overriding và Dynamic Dispatch

Hiểu rõ **khi nào** Java chọn method nào sẽ giúp bạn giải thích gọn mọi câu hỏi phỏng vấn về đa hình và né các bug âm thầm.

### 3.1 Overloading (chọn lúc biên dịch) và bẫy kiểu khai báo

**Overloading** là nhiều method cùng tên nhưng **khác danh sách tham số** (khác số lượng hoặc kiểu; chỉ khác kiểu trả về là lỗi biên dịch). **Compiler** chọn bản gọi lúc biên dịch theo thứ tự ưu tiên: *(1) khớp trực tiếp / nới rộng kiểu nguyên thuỷ (`int` → `long`) → (2) autoboxing/unboxing → (3) varargs (`String...`)*. Trong cùng mức, bản cụ thể hơn thắng.

Vì chọn theo **kiểu khai báo** (chưa có object thật lúc biên dịch), đoạn code dưới đây rất dễ làm người đọc bất ngờ:

```java
// TRƯỚC KHI HIỂU RÕ: overloading KHÔNG phụ thuộc kiểu thật của object lúc chạy
void audit(Payment p) { log("payment chung"); }
void audit(CardPayment p) { log("thanh toán thẻ"); }

Payment p = new CardPayment();
audit(p); // In "payment chung" vì kiểu khai báo của p là Payment!
```

Hai tình huống thực tế khác cũng do luật overloading:
- **`List<Integer>.remove(1)`** chọn `remove(int index)` (khớp trực tiếp không cần autoboxing), nên xoá phần tử ở **vị trí 1** chứ không phải giá trị `1`. Muốn xoá theo giá trị, viết `list.remove(Integer.valueOf(1))`.
- **Truyền `null`** cho cặp `notify(String s)` và `notify(Order o)` gây lỗi biên dịch mơ hồ; phải ép kiểu rõ `notify((Order) null)`.

Cách dùng overloading sạch nhất là các bản ngắn **uỷ quyền** sang một bản đầy đủ duy nhất để logic không bao giờ lệch nhau:

```java
public PaymentResult charge(Order order) {
    return charge(order, null);
}

public PaymentResult charge(Order order, String voucherCode) {
    Money amount = voucherCode == null ? order.total() : vouchers.apply(order, voucherCode);
    return gatewayFor(order).charge(order.withTotal(amount));
}
```

### 3.2 Overriding và Dynamic Dispatch (chọn lúc chạy)

**Overriding** là class con định nghĩa lại method của class cha với cùng tên, cùng tham số, kiểu trả về giống hoặc là kiểu con (**covariant**), không thu hẹp phạm vi truy cập và không ném thêm checked exception rộng hơn bản cha.

Khi chạy `gateway.charge(order)`, JVM thực hiện **dynamic dispatch** (chọn method theo kiểu thật của object lúc runtime). Sơ đồ sau so sánh trực tiếp đường đi của lời gọi đa hình với lời gọi overload:

```flow
title: Dynamic dispatch (overriding) lúc chạy vs Overloading lúc biên dịch
actors: OrderService, Compiler (javac), JVM (vtable/itable), WalletGateway
OrderService -> Compiler (javac): gọi gateway.charge(order) (biến kiểu PaymentGateway) | Lúc biên dịch chỉ kiểm tra interface có charge().
Compiler (javac) --> OrderService: sinh bytecode invokeinterface | Chưa khoá cứng class cài đặt nào.
OrderService -> JVM (vtable/itable): chạy lệnh invokeinterface với object thật | Runtime kiểm tra object trong biến gateway là WalletGateway.
JVM (vtable/itable) -> WalletGateway: tra itable -> gọi WalletGateway.charge(order) | Chọn đúng bản override của lớp con.
WalletGateway --> OrderService: trả PaymentResult.Approved
note OrderService: Ngược lại, với audit(p) overload, javac đã khoá cứng bản audit(Payment) ngay trong bytecode!
```

**Bốn thứ KHÔNG tham gia đa hình (rất hay bị hỏi xoáy):**
- **Method `static`:** gọi theo kiểu khai báo lúc biên dịch; class con viết method `static` cùng tên chỉ **che (hide)** bản cha chứ không override.
- **Method `private`:** class con không thấy nên không override được.
- **Method `final`:** cấm override.
- **Field:** luôn truy cập theo kiểu khai báo, không bao giờ override.

**Đa hình có chậm không?** Bytecode phân biệt 5 lệnh gọi: `invokestatic` (`static`), `invokespecial` (constructor, `super.method()`), `invokevirtual` (method instance qua class), `invokeinterface` (qua interface) và `invokedynamic` (lambda, ghép chuỗi). Lúc chạy, JIT tối ưu hầu hết chi phí tra bảng: nếu chỗ gọi chỉ gặp 1 class (**monomorphic**), JIT gọi thẳng và **inline**; gặp 2 class (**bimorphic**) thêm 1 lệnh kiểm tra kiểu; từ 3 class trở lên (**megamorphic**) mới tra bảng. Vì vậy trong code nghiệp vụ, dùng interface không tạo chi phí hiệu năng đáng kể.

### 3.3 Refactor `PaymentService` bằng đa hình và unit test kiểm độ phủ

Thay cho hàm `pay()` 400 dòng ở Mục 1.1, tách interface `PaymentGateway` và để Spring DI tự gom toàn bộ cài đặt:

```java
public interface PaymentGateway {
    boolean supports(PaymentMethod method);
    PaymentResult charge(Order order);

    default PaymentResult refund(Order order) { // thêm sau mà không vỡ class cũ
        throw new UnsupportedOperationException(getClass().getSimpleName() + " chưa hỗ trợ hoàn tiền");
    }
}

@Component
public class WalletGateway implements PaymentGateway {
    @Override
    public boolean supports(PaymentMethod m) {
        return m == PaymentMethod.WALLET;
    }

    @Override
    public PaymentResult charge(Order order) {
        order.wallet().debit(order.totalVnd());
        return new Approved("WAL-" + order.id());
    }
}
```

`OrderService` chỉ phụ thuộc interface `PaymentGateway`: thêm cổng trả góp mới chỉ cần thêm 1 class `@Component`, không phải chạm dòng nào trong `OrderService`:

```java
@Service
public class OrderService {
    private final List<PaymentGateway> gateways;

    public OrderService(List<PaymentGateway> gateways) {
        this.gateways = List.copyOf(gateways);
    }

    public PaymentResult pay(Order order) {
        return gateways.stream()
            .filter(g -> g.supports(order.paymentMethod()))
            .findFirst()
            .orElseThrow(() -> new UnsupportedPaymentException(order.paymentMethod()))
            .charge(order); // dynamic dispatch gọi đúng cổng
    }
}
```

Để tránh lỗi thêm giá trị mới vào enum `PaymentMethod` mà quên viết gateway tương ứng (hoặc lỡ viết 2 gateway trùng phương thức), viết một `@ParameterizedTest` khoá chặt trong CI:

```java
@SpringBootTest
class PaymentGatewayCoverageTest {
    @Autowired
    List<PaymentGateway> gateways;

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void everyMethodHasExactlyOneGateway(PaymentMethod method) {
        long count = gateways.stream().filter(g -> g.supports(method)).count();
        assertThat(count).as("số cổng hỗ trợ %s", method).isEqualTo(1);
    }
}
```

## 4. Interface, Abstract Class, Sealed Interface và Composition

### 4.1 Interface vs Abstract Class từ Java 8/9

Khác biệt gốc rễ không hề thay đổi dù Java 8 thêm `default`/`static` method và Java 9 thêm `private` method cho interface: **abstract class giữ được trạng thái instance (field) và có constructor, còn interface thì không.**

| Tiêu chí | Interface | Abstract Class |
|---|---|---|
| Trạng thái instance (field) | Không (chỉ hằng số `public static final`) | Có |
| Constructor | Không | Có |
| Đa kế thừa | Implement nhiều interface | Chỉ `extends` 1 class |
| Method có thân | `default`, `static` (Java 8), `private` (Java 9) | Mọi loại |
| Phạm vi truy cập | Mặc định `public` | Tuỳ chọn (`protected`, package-private...) |
| Ý nghĩa thiết kế | Mô tả **khả năng** / hợp đồng (`PaymentGateway`) | Mô tả **loại chung**, chia sẻ field và luồng lõi |

**Quy tắc giải xung đột khi nhiều nơi có cùng method `default`:** Java xét lần lượt 3 bước: *(1) Class luôn thắng interface* (method có thân từ class cha ưu tiên hơn `default`); *(2) Interface cụ thể hơn thắng* (`B extends A` thì `default` của `B` thắng); *(3) Nếu vẫn hoà*, compiler bắt buộc class phải override và chỉ rõ bản muốn gọi bằng `A.super.method()`.

Khi nhiều cổng thanh toán dùng chung `MeterRegistry` và cùng luồng đo thời gian (**Template Method**), bạn tạo một abstract class cài đặt interface — code gọi bên ngoài vẫn chỉ nhìn thấy interface `PaymentGateway`:

```java
public abstract class AbstractPaymentGateway implements PaymentGateway {
    private final MeterRegistry metrics;

    protected AbstractPaymentGateway(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @Override
    public final PaymentResult charge(Order order) { // final: class con không phá khung đo metric
        return metrics.timer("payment.charge", "gateway", name())
            .record(() -> doCharge(order));
    }

    protected abstract PaymentResult doCharge(Order order);
    protected abstract String name();
}
```

### 4.2 `sealed interface` (Java 17/21) cho tập biến thể cố định

Interface mở cho phép bất kỳ ai thêm class cài đặt mới. Khi tập trường hợp là cố định và mỗi trường hợp mang dữ liệu riêng (như kết quả thanh toán), dùng **`sealed interface`** (Java 17) kết hợp `record` và **pattern matching `switch`** (Java 21):

```java
public sealed interface PaymentResult permits Approved, Declined, Pending {}

public record Approved(String transactionId) implements PaymentResult {}
public record Declined(String reason, boolean retryable) implements PaymentResult {}
public record Pending(Instant checkAgainAt) implements PaymentResult {}

String customerMessage(PaymentResult result) {
    return switch (result) { // bỏ default để compiler báo lỗi nếu sau này thêm nhánh mới
        case Approved a                    -> "Thanh toán thành công, mã " + a.transactionId();
        case Declined d when d.retryable() -> "Giao dịch tạm lỗi, vui lòng thử lại";
        case Declined d                    -> "Giao dịch bị từ chối: " + d.reason();
        case Pending p                     -> "Đang xác nhận với ngân hàng";
    };
}
```

Các kiểu con trong `permits` phải nằm cùng module (hoặc cùng package nếu không dùng module) và khai báo là `final`, `sealed` hoặc `non-sealed` (`record` mặc định là `final`). Nhánh có điều kiện `when` phải đứng trước nhánh cùng kiểu không điều kiện.

### 4.3 Composition thay vì kế thừa để cộng thêm hành vi

Nếu muốn thêm **retry** cho cả cổng thẻ lẫn cổng ví, dùng kế thừa sẽ sinh ra `RetryingCardGateway`, `RetryingWalletGateway`, rồi thêm log lại nhân đôi số class. Dùng **composition** (mẫu **Decorator**): viết một lớp bọc chứa bất kỳ `PaymentGateway` nào bên trong:

```java
public final class RetryingGateway implements PaymentGateway {
    private final PaymentGateway delegate;
    private final int maxAttempts;

    public RetryingGateway(PaymentGateway delegate, int maxAttempts) {
        this.delegate = delegate;
        this.maxAttempts = maxAttempts;
    }

    @Override
    public boolean supports(PaymentMethod m) {
        return delegate.supports(m);
    }

    @Override
    public PaymentResult charge(Order order) {
        PaymentResult result = delegate.charge(order);
        for (int attempt = 2; attempt <= maxAttempts
                && result instanceof Declined d && d.retryable(); attempt++) {
            result = delegate.charge(order);
        }
        return result;
    }
}
```

**Lưu ý production bắt buộc khi retry thanh toán:** cổng ngân hàng phải hỗ trợ **idempotency key** gắn theo đơn hàng; nếu không, retry sau lỗi timeout có thể trừ tiền khách hai lần.

## 5. Bẫy thường gặp và over-engineering

### 5.1 Tưởng là override nhưng thực ra là overload

- **Triệu chứng:** Method `equals` hoặc callback bạn viết trong class con không bao giờ được `HashSet` hay framework gọi tới.
- **Nguyên nhân:** Sai chữ ký tham số, ví dụ viết `equals(Money other)` thay vì `equals(Object o)`. Compiler coi đây là overload mới, còn `HashSet` vẫn gọi `Object.equals(Object)`.
- **Cách phát hiện:** Đặt annotation `@Override` — compiler lập tức báo lỗi nếu không khớp method nào của cha.
- **Cách sửa:** Sửa chữ ký đúng chuẩn và bật quy tắc bắt buộc `@Override` trong IDE/Checkstyle.

### 5.2 Gọi method có thể bị override bên trong constructor

- **Triệu chứng:** Khởi tạo class con bị `NullPointerException` dù field đã được gán ngay trên dòng khai báo hoặc trong constructor con.
- **Nguyên nhân:** Thứ tự tạo object trong Java là: *(1) cấp nhớ và gán mọi field giá trị mặc định `0`/`null` → (2) chạy constructor cha (`super(...)`) → (3) khởi tạo field của con → (4) chạy thân constructor con*. Khi constructor cha gọi method bị con override, method của con chạy ở bước (2) lúc field con vẫn đang `null`.
- **Cách phát hiện:** Stack trace có dòng constructor cha (`<init>`) gọi vào method của class con.
- **Cách sửa:** Trong constructor chỉ gọi method `private` hoặc `final`.

### 5.3 Kế thừa chỉ để tận dụng lại vài method tiện ích

- **Triệu chứng:** Sửa một chi tiết nội bộ ở class cha làm gãy hàng loạt class con ở module khác; hoặc class con lộ ra những method phá hỏng bất biến (như `class OrderList extends ArrayList<Order>` cho phép gọi `clear()` tuỳ tiện).
- **Nguyên nhân:** Dùng `extends` cho hai class không có quan hệ "là một" (is-a) thật sự.
- **Cách phát hiện:** Hỏi *"class con có thay được class cha ở mọi nơi mà không gây hành vi bất ngờ không?"* (nguyên lý Liskov).
- **Cách sửa:** Chuyển sang **composition** (chứa `List<Order>` bên trong) và đánh dấu `final` cho các class không thiết kế để cho kế thừa.

### 5.4 Sinh `@Data` cho mọi domain entity và tạo interface thừa cho 1 cài đặt

- **Triệu chứng:** Mọi domain class đều có setter công khai phá đóng gói; mọi `@Service` đều có cặp `XxxService` + `XxxServiceImpl` dù chỉ có duy nhất một cài đặt.
- **Nguyên nhân:** Áp dụng OOP máy móc theo khuôn mẫu cũ thay vì dựa vào bất biến và nhu cầu mở rộng thực tế.
- **Cách phát hiện:** Tìm implementation của interface trong IDE chỉ ra đúng 1 class không đóng vai trò port hạ tầng; rà `@Data` / `@Setter` trên class nghiệp vụ lõi.
- **Cách sửa:** Dùng `record` cho DTO chỉ chở dữ liệu, bỏ setter trên domain object, và chỉ mở interface khi có từ 2 biến thể trở lên hoặc là ranh giới hạ tầng cần mock.

:::pitfall Cẩn thận từ khoá `final` với proxy CGLIB trong Spring
Đánh dấu `final` cho value object/domain class không thiết kế để kế thừa là thói quen rất tốt. Tuy nhiên, các Spring bean cần tạo proxy bằng kế thừa **CGLIB** (như `@Transactional`, `@Cacheable` khi không proxy qua interface) hoặc JPA `@Entity` lazy-loading **không được là `final`**, và method có `@Transactional` cũng không được `final` hay `private`.
:::

## 6. Trade-off và khi nào không dùng

**So sánh Kế thừa (`extends`) và Composition:**

| Tiêu chí | Kế thừa (`extends`) | Composition ("có một") |
|---|---|---|
| Mức ràng buộc | Chặt — phụ thuộc chi tiết cài đặt của cha | Lỏng — chỉ phụ thuộc interface |
| Đổi hành vi lúc chạy | Không đổi được | Dễ đổi bằng cách truyền `delegate` khác |
| Dễ tổ hợp nhiều tính năng | Dễ bùng nổ số class con | Rất gọn (bọc nhiều lớp Decorator) |
| Phù hợp khi | Quan hệ "là một" thật + Template Method nội bộ | **Mặc định** khi muốn dùng lại hoặc mở rộng hành vi |

**Khi nào KHÔNG cần ép OOP nặng nề:**
- Dữ liệu thuần để truyền qua API/message (DTO, command, event): dùng **`record`**, đừng viết class kèm getter/setter và cây kế thừa.
- Logic biến đổi dữ liệu thuần tuý: dùng hàm tĩnh / Stream / lambda sẽ ngắn và dễ đọc hơn tạo nhiều class trạng thái.

```text
Chỉ chở dữ liệu (DTO, event)?            -> record
Nhiều class độc lập chung khả năng?      -> interface mở
Tập biến thể cố định, mỗi loại có data?  -> sealed interface + record
Chia sẻ field & luồng khung (Template)?  -> abstract class + interface
Thêm hành vi (retry, log, metric)?       -> composition (Decorator)
```

## 7. Checklist khi Review PR

- **Domain class có đang dùng `@Data` hoặc `setBalance()` / `setStatus()` phơi bày trạng thái không?** Hãy đổi sang method mang nghĩa nghiệp vụ (`debit()`, `cancel()`) kiểm tra đủ bất biến.
- **Mọi method override (đặc biệt `equals`, `hashCode`, `toString`) đã có `@Override` chưa?** Tránh rơi vào bẫy overload âm thầm.
- **Constructor của class không phải `final` có gọi method nào có thể bị override không?** Yêu cầu đổi method đó sang `private` hoặc `final`.
- **`switch` expression trên `sealed interface` có lỡ thêm nhánh `default` không?** Bỏ `default` để compiler tự báo lỗi khi thêm kiểu con mới.
- **Có class nào đang `extends` một class tiện ích (`ArrayList`, `HashMap`, `*BaseService`) chỉ để lấy vài hàm dùng chung không?** Đề xuất đổi sang composition.

## 8. Góc phỏng vấn

:::interview "Overloading khác overriding thế nào? `static` và `final` ảnh hưởng gì tới đa hình?"
- **Overloading:** nhiều method cùng tên nhưng khác danh sách tham số trong một class. **Compiler chọn lúc biên dịch** dựa trên kiểu khai báo (ưu tiên: khớp trực tiếp/nới rộng → autoboxing → varargs) và ghi cứng vào bytecode.
- **Overriding:** class con định nghĩa lại method của cha với cùng chữ ký (kiểu trả về giống hoặc covariant, không thu hẹp phạm vi truy cập, không ném thêm checked exception rộng hơn). **JVM chọn lúc chạy** dựa trên kiểu thật của object qua bảng method (`vtable`/`itable`) — đây chính là **dynamic dispatch**.
- **Ngoại lệ không có đa hình:** method `static` chỉ bị che (hide) và chọn lúc biên dịch; method `private` và `final` không thể override; **field** luôn truy cập theo kiểu khai báo; class `final` không thể kế thừa.

**Follow-up hay gặp:**
- *"Vì sao luôn nên đặt `@Override`? Cho một ví dụ thực tế."* → Để compiler báo lỗi ngay khi gõ sai chữ ký. Kinh điển nhất là viết `equals(Money other)` thay vì `equals(Object o)`: thiếu `@Override`, code biên dịch bình thường như một overload mới và `HashSet` không bao giờ gọi tới.
- *"Gọi một method non-final trong constructor của class cha có nguy hiểm gì?"* → Khi tạo class con, constructor cha chạy **trước** khi các field của class con được khởi tạo; nếu nó gọi method bị con override, method đó chạy lúc field con vẫn đang là `null` hoặc `0`, dễ gây NPE.

**Bị trừ điểm:** gọi overloading là "đa hình lúc chạy", nói method `static` override được, hoặc không phân biệt được kiểu khai báo với kiểu thật.
:::

:::interview "Interface khác abstract class thế nào từ Java 8? Khi nào chọn cái nào?"
- **Interface** mô tả **khả năng** (hợp đồng), **không có field instance và không có constructor** (chỉ có hằng số `public static final`), một class implement được nhiều interface. Từ Java 8 có `default`/`static` method để mở rộng interface cũ (như `Collection.stream()`) mà không làm vỡ implementation; Java 9 thêm `private` method dùng chung nội bộ.
- **Abstract class** mô tả **một loại chung**, có field instance, constructor và phạm vi `protected`, nhưng một class chỉ `extends` được một class.
- **Cách chọn thực chiến:** mặc định thiết kế hợp đồng bằng **interface** (trong Spring giúp inject và mock dễ); chỉ thêm **abstract class** bên dưới như chi tiết cài đặt khi các class con cùng loại chia sẻ trạng thái hoặc khung xử lý Template Method. Với tập kiểu con cố định, dùng **`sealed interface`** (Java 17).

**Follow-up hay gặp:**
- *"Nếu một class implement hai interface có cùng method `default` thì sao?"* → Compiler báo lỗi xung đột và bắt class đó tự override; bên trong có thể chỉ định gọi bản nào bằng `InterfaceA.super.method()`. Nếu có thêm class cha định nghĩa method đó thì class luôn thắng interface.
- *"Vì sao Java không cho đa kế thừa class nhưng cho đa kế thừa interface?"* → Để tránh bài toán kim cương về **trạng thái** (hai class cha cùng có một field, không rõ kế thừa bản nào và khởi tạo constructor nào trước). Interface không có field instance nên không gặp xung đột trạng thái, còn xung đột hành vi `default` được giải quyết tường minh lúc biên dịch.

**Bị trừ điểm:** nói từ Java 8 interface "giống hệt" abstract class, hoặc dùng abstract class chỉ để gom vài hàm helper không cần trạng thái.
:::

## Key takeaways

- Đóng gói là object tự bảo vệ bất biến qua method kiểm soát (`debit()`), không phải sinh getter/setter (`@Data`) cho mọi field.
- Overloading chọn lúc biên dịch theo kiểu khai báo; overriding chọn lúc chạy theo kiểu thật của object (dynamic dispatch).
- `static`, `private`, `final` và field không tham gia đa hình; luôn gắn `@Override` và không gọi method overridable trong constructor.
- Interface định nghĩa hợp đồng (không có trạng thái instance); abstract class chia sẻ field/luồng khung; `sealed interface` khoá tập kiểu cố định.
- Ưu tiên composition (Decorator) hơn kế thừa để thêm hành vi; cẩn thận không đặt `final` cho bean cần Spring CGLIB proxy hay JPA entity.
