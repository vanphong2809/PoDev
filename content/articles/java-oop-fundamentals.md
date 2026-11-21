---
id: art-java-oop-fundamentals
slug: java-oop-fundamentals
title: "OOP trong Java: 4 tính chất, overloading/overriding, interface và abstract class"
summary: "Class và object, đóng gói, kế thừa, đa hình, trừu tượng; overloading khác overriding thế nào; static, final, access modifier; khi nào dùng interface, khi nào abstract class."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [oop, encapsulation, inheritance, polymorphism, interface, abstract-class, overriding]
updatedAt: 2026-11-12
relatedQuestions: [q-java-08, q-java-28]
relatedArticles: [java-types-and-values, java-core-essentials, java-generics]
---

Java là ngôn ngữ hướng đối tượng: mọi dòng code bạn viết đều nằm trong một class, và mọi framework (Spring, Hibernate) đều dựa vào kế thừa, interface và đa hình để hoạt động. Phỏng vấn Junior gần như chắc chắn hỏi "4 tính chất của OOP" và "overloading khác overriding thế nào"; câu trả lời tốt phải nói được **vì sao** cần từng tính chất, không chỉ đọc định nghĩa.

## 1. Tổng quan: lập trình hướng đối tượng là gì và tại sao cần

Mục này trả lời: OOP giải quyết vấn đề gì của code, và Java hỗ trợ nó bằng những công cụ nào.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của module thanh toán **ShopNow** viết theo kiểu "một class làm tất cả":

- Class `PaymentService` có một method `pay(String method, ...)` dài 400 dòng với chuỗi `if (method.equals("CARD")) ... else if (method.equals("WALLET")) ...`.
- Số dư ví được lưu ở field `public long balance`; ở ba nơi khác nhau, code trừ thẳng vào field này, và có lúc số dư bị **âm**.
- Mỗi lần thêm một cổng thanh toán, đội phải sửa method 400 dòng đó, và lần nào cũng làm hỏng một cổng cũ.

Ba vấn đề: dữ liệu bị sửa tuỳ tiện, logic của nhiều loại đối tượng trộn lẫn, và thêm tính năng mới thì phải sửa code cũ.

### 1.2 OOP là gì

**Lập trình hướng đối tượng** (OOP) là cách tổ chức code thành các **object**: mỗi object gói **dữ liệu** (field) cùng **hành vi** (method) thao tác trên dữ liệu đó. **Class** là bản thiết kế, object là sản phẩm được tạo ra từ bản thiết kế.

Hình dung các thiết bị điện trong nhà. Mỗi thiết bị giấu mạch bên trong và chỉ lộ ra vài nút bấm (đóng gói). Quạt đứng và quạt trần đều là "quạt", dùng chung đặc điểm cơ bản (kế thừa). Mọi thiết bị đều cắm vào cùng một loại ổ điện, ổ điện không cần biết bên trong là gì (đa hình qua một **chuẩn chung**, tức interface). Phép so sánh dừng ở chỗ: trong code, "thiết bị" có thể được thay thế khi chạy mà nơi dùng không cần sửa.

Bốn tính chất của OOP:

```text
 Đóng gói (Encapsulation) : giấu dữ liệu, chỉ cho sửa qua method kiểm soát
 Kế thừa  (Inheritance)   : class con dùng lại và mở rộng class cha
 Đa hình  (Polymorphism)  : cùng một lời gọi, mỗi object xử lý theo cách của nó
 Trừu tượng (Abstraction) : làm việc với "cái gì" (interface), không cần biết "làm thế nào"
```

### 1.3 Dùng để làm gì

- **Bảo vệ bất biến của dữ liệu**: số dư ví không bao giờ âm vì chỉ thay đổi được qua `debit()`.
- **Thêm loại mới mà không sửa code cũ**: thêm cổng thanh toán bằng một class mới implement `PaymentGateway`.
- **Thay thế khi test**: inject một `PaymentGateway` giả thay cho cổng thật.
- **Làm việc với framework**: Spring tạo proxy dựa trên interface và kế thừa; JPA ánh xạ class thành bảng.

### 1.4 Vì sao chọn OOP (và khi nào không lạm dụng)

| Cách tổ chức | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Thủ tục (một class nhiều `if`) | Nhanh lúc đầu | Khó mở rộng, dễ hỏng code cũ | Script nhỏ |
| **OOP với interface + đa hình** | Mở rộng bằng class mới, test dễ | Nhiều class hơn | Logic có nhiều biến thể |
| Kế thừa sâu nhiều tầng | Dùng lại code | Class con phụ thuộc chặt chi tiết của cha | Hiếm khi; ưu tiên composition |
| Hàm + dữ liệu bất biến (`record`, lambda) | Ngắn, dễ suy luận | Không hợp với trạng thái phức tạp | DTO, biến đổi dữ liệu |

**Khi nào không nên ép OOP:**

- Dữ liệu chỉ để chuyên chở (DTO): dùng `record`, không cần getter/setter và kế thừa.
- Chỉ có một cài đặt và không có kế hoạch thay thế: tạo interface "cho đủ bộ" chỉ làm code dài hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kiểu dữ liệu trong Java](java-types-and-values).

- **Mục 2**: thuật ngữ (class, constructor, override, overload, `static`, `final`...).
- **Mục 3**: JVM chọn method nào khi gọi (overloading lúc biên dịch, overriding lúc chạy); interface và abstract class khác nhau ở đâu.
- **Mục 4**: viết lại module thanh toán và ví của ShopNow.
- **Mục 5–6**: các bẫy hay gặp; chọn interface, abstract class hay composition.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được 4 tính chất bằng ví dụ thật, phân biệt overloading và overriding, và chọn đúng giữa interface và abstract class.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong cơ chế và code.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Class / object** | Bản thiết kế / thực thể được tạo bằng `new` | `Wallet` / `new Wallet(id)` |
| **Constructor** | Khối code chạy khi tạo object, khởi tạo trạng thái hợp lệ | `Wallet(long id)` |
| **Overloading** | Nhiều method **cùng tên, khác danh sách tham số** trong một class | `charge(Money)` và `charge(Money, String voucher)` |
| **Overriding** | Class con **định nghĩa lại** method của cha với cùng chữ ký | `CardGateway.charge()` |
| **Dynamic dispatch** | JVM chọn method override theo **kiểu thật** của object lúc chạy | `gateway.charge()` gọi bản của `WalletGateway` |
| **`static`** | Thuộc về class, không thuộc object nào | `Money.zero()` |
| **`final`** | Không đổi được: biến không gán lại, method không override, class không kế thừa | `final class Money` |
| **Interface** | Hợp đồng hành vi, không có trạng thái instance | `PaymentGateway` |
| **Abstract class** | Class không tạo trực tiếp được, chứa trạng thái và code dùng chung | `AbstractPaymentGateway` |
| **Composition** | Dùng lại bằng cách **chứa** object khác thay vì kế thừa | `OrderService` chứa `PaymentGateway` |

**Access modifier** quyết định ai được thấy một thành phần:

| Modifier | Cùng class | Cùng package | Class con (package khác) | Mọi nơi |
|---|---|---|---|---|
| `private` | Có | Không | Không | Không |
| (mặc định, package-private) | Có | Có | Không | Không |
| `protected` | Có | Có | Có | Không |
| `public` | Có | Có | Có | Có |

**Mô hình tư duy:** OOP tốt là **giảm số chỗ phải sửa** khi yêu cầu thay đổi. Đóng gói giảm số chỗ được chạm vào dữ liệu; đa hình qua interface giảm số chỗ phải biết có những loại nào.

## 3. Cơ chế hoạt động

Mục này giải thích điều quan trọng nhất về mặt kỹ thuật của OOP trong Java: khi bạn gọi một method, method **nào** thực sự chạy.

### 3.1 Overloading: chọn lúc biên dịch

Khi có nhiều method cùng tên, **compiler** chọn bản phù hợp dựa trên **kiểu khai báo** của tham số tại chỗ gọi:

1. Tìm method cùng tên có số tham số khớp.
2. Ưu tiên khớp chính xác kiểu, rồi tới nới rộng kiểu nguyên thuỷ (`int` → `long`), rồi tới autoboxing, cuối cùng là varargs.
3. Lựa chọn này được **ghi cứng vào bytecode**. Lúc chạy không thay đổi.

Chỉ khác kiểu trả về thì **không** phải overloading hợp lệ: compiler báo lỗi vì không biết chọn bản nào.

Vì lựa chọn dựa trên **kiểu khai báo** chứ không phải kiểu thật của object, overloading cho ra những kết quả trái trực giác:

```java
void audit(Payment p)     { log("payment chung"); }
void audit(CardPayment p) { log("thanh toán thẻ"); }

Payment p = new CardPayment();
audit(p);                       // in "payment chung": biến p có kiểu khai báo Payment
```

Object thật là `CardPayment`, nhưng compiler chỉ thấy `Payment` và đã chọn xong bản `audit(Payment)`. Muốn hành vi phụ thuộc kiểu thật thì dùng overriding (mục 3.2) hoặc pattern matching (`switch` theo kiểu), không dùng overloading.

Hai trường hợp khác hay gặp:

1. **`List<Integer>.remove`**: `list.remove(1)` gọi `remove(int index)` (khớp chính xác `int`, ưu tiên hơn autoboxing), tức xoá phần tử **ở vị trí 1**, không phải phần tử có giá trị 1. Muốn xoá theo giá trị phải viết `list.remove(Integer.valueOf(1))`.
2. **Truyền `null`**: với `notify(String s)` và `notify(Order o)`, lời gọi `notify(null)` không biên dịch được vì cả hai đều khớp và không bản nào cụ thể hơn; phải ép kiểu `notify((Order) null)`.

### 3.2 Overriding: chọn lúc chạy

Xét `PaymentGateway gateway = new WalletGateway(); gateway.charge(order);`:

1. Compiler chỉ biết `gateway` có kiểu khai báo `PaymentGateway`, kiểm tra `charge` tồn tại trong kiểu đó và sinh lệnh gọi "ảo" (`invokeinterface`/`invokevirtual`).
2. Lúc chạy, JVM nhìn **kiểu thật** của object (`WalletGateway`).
3. JVM tra **bảng method** của class đó (gọi là vtable/itable) để tìm bản `charge` gần nhất trong cây kế thừa.
4. Bản của `WalletGateway` được gọi.

```text
 Biến:  PaymentGateway gateway  (kiểu khai báo)
               |
               v
 Object thật:  WalletGateway  ---> bảng method:
                                     charge()  -> WalletGateway.charge
                                     refund()  -> PaymentGateway.refund (default)
```

Đây là **đa hình**: một dòng `gateway.charge(order)` chạy ba cách khác nhau tuỳ object. Những thứ **không** tham gia đa hình:

- Method `static`: chọn theo kiểu khai báo lúc biên dịch. Class con khai báo method `static` cùng tên chỉ **che** (hide), không override.
- Method `private` và `final`: không override được.
- **Field**: truy cập field luôn theo kiểu khai báo, không có đa hình cho field.

Quy tắc khi override: cùng tên và tham số; kiểu trả về giống hoặc là kiểu con (covariant); không được thu hẹp phạm vi truy cập (`public` không thành `protected`); không ném thêm checked exception rộng hơn. Luôn đặt `@Override` để compiler bắt lỗi gõ sai chữ ký.

**Các lệnh gọi method trong bytecode** cho thấy lúc nào JVM phải tra bảng:

| Lệnh | Dùng cho | Chọn method lúc |
|---|---|---|
| `invokestatic` | Method `static` | Biên dịch |
| `invokespecial` | Constructor, method `private`, `super.method()` | Biên dịch |
| `invokevirtual` | Method instance của class | Chạy, theo kiểu thật |
| `invokeinterface` | Method qua kiểu interface | Chạy, theo kiểu thật |
| `invokedynamic` | Lambda, ghép chuỗi | Lần chạy đầu, rồi cố định |

Tra bảng mỗi lần gọi nghe có vẻ tốn, nhưng JIT (bài Nền tảng Java) xử lý gần như hết: nếu một chỗ gọi `gateway.charge()` trên thực tế chỉ gặp **một** class (*monomorphic*), JIT gọi thẳng và thậm chí chép thân method vào chỗ gọi (inline); gặp hai class (*bimorphic*) thì thêm một phép so sánh kiểu. Chỉ khi một chỗ gọi gặp ba class trở lên (*megamorphic*), JVM mới thật sự tra bảng mỗi lần. Vì vậy dùng interface trong code nghiệp vụ không có chi phí hiệu năng đáng kể.

**Thứ tự tạo object và bẫy gọi method ảo trong constructor.** `new CardGateway(...)` diễn ra theo thứ tự:

1. Cấp bộ nhớ cho object; **mọi** field (của cả class cha lẫn class con) có giá trị mặc định (`0`, `null`).
2. Constructor của class cha chạy trước (lời gọi `super(...)`, ngầm hoặc tường minh).
3. Sau khi constructor cha xong, các phép gán khởi tạo field và khối khởi tạo của class con chạy.
4. Phần thân còn lại của constructor class con chạy.

Nếu constructor của class cha gọi một method bị class con override, bản của class con chạy ở bước 2, **trước** khi field của class con được gán ở bước 3: nó thấy `null`. Vì vậy constructor không nên gọi method có thể bị override; khai báo method đó `private` hoặc `final`.

### 3.3 Interface và abstract class

| | Interface | Abstract class |
|---|---|---|
| Trạng thái (field instance) | Không (chỉ hằng số) | Có |
| Constructor | Không | Có |
| Một class có thể kế thừa | Nhiều interface | Một class |
| Method có thân | `default`, `static` (Java 8), `private` (Java 9) | Mọi loại |
| Phạm vi method | Mặc định `public` | Tuỳ chọn, có `protected` |
| Ý nghĩa | "Có khả năng làm gì" | "Là một loại gì, dùng chung phần lõi" |

Method `default` (Java 8) cho phép thêm method vào interface kèm thân mặc định, các class cũ không phải sửa. Nếu một class implement hai interface có cùng method `default`, compiler bắt buộc class đó override và có thể chọn bản bằng `A.super.method()`.

Quy tắc đầy đủ khi một method có nhiều bản để chọn từ class cha và các interface:

1. **Class thắng interface**: method có thân trong class (kể cả kế thừa từ class cha) luôn được ưu tiên hơn method `default` của interface.
2. **Interface cụ thể hơn thắng**: nếu interface `B` kế thừa `A` và cả hai có `default` cùng chữ ký, bản của `B` được dùng.
3. Không phân định được bằng hai quy tắc trên: lỗi biên dịch, class phải tự override.

**Sealed type** (Java 17) bổ sung một công cụ mới cho trừu tượng hoá: interface hoặc class khai báo `sealed ... permits A, B, C` chỉ cho phép đúng các kiểu con được liệt kê (cùng module, hoặc cùng package nếu không dùng module). Mỗi kiểu con phải khai báo là `final`, `sealed` hoặc `non-sealed`. Khác với interface thường "ai cũng cài được", sealed type nói rằng tập các trường hợp là **đóng và đã biết**. Compiler dùng thông tin này để kiểm tra `switch` trên kiểu đó đã xử lý **đủ** mọi trường hợp (Java 21 pattern matching cho `switch`), không cần nhánh `default` (mục 4.5).

Hai cách mở rộng hệ thống bổ sung cho nhau: interface mở cho phép thêm **kiểu mới** dễ dàng (thêm cổng thanh toán là thêm một class), còn sealed type cho phép thêm **thao tác mới** dễ dàng (thêm một `switch` mới, compiler đảm bảo nó đủ trường hợp).

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây viết lại module thanh toán của ShopNow theo từng tính chất.

### 4.1 Đóng gói: ví không bao giờ âm

Phiên bản cũ để `public long balance`, ai cũng trừ được. Phiên bản đóng gói giấu field và chỉ cho đổi qua method có kiểm tra:

```java
public class Wallet {
    private final long id;
    private long balanceVnd;                     // không ai bên ngoài sửa trực tiếp được

    public Wallet(long id, long initialVnd) {
        if (initialVnd < 0) throw new IllegalArgumentException("Số dư ban đầu âm");
        this.id = id;
        this.balanceVnd = initialVnd;
    }

    public void debit(long amountVnd) {
        if (amountVnd <= 0) throw new IllegalArgumentException("Số tiền phải dương");
        if (amountVnd > balanceVnd) throw new InsufficientBalanceException(id, amountVnd);
        balanceVnd -= amountVnd;                  // chỉ một chỗ trừ tiền, luôn đã kiểm tra
    }

    public long balanceVnd() { return balanceVnd; }   // chỉ đọc, không có setter
}
```

Bất biến "số dư không âm" giờ chỉ cần kiểm tra ở một chỗ. Không có `setBalance()`: getter/setter cho mọi field không phải là đóng gói.

### 4.2 Trừu tượng và đa hình: cổng thanh toán

Thay method 400 dòng bằng một interface và mỗi cổng một class:

```java
public interface PaymentGateway {
    boolean supports(PaymentMethod method);
    PaymentResult charge(Order order);

    default PaymentResult refund(Order order) {                 // thêm sau, không vỡ class cũ
        throw new UnsupportedOperationException(getClass().getSimpleName() + " chưa hỗ trợ hoàn tiền");
    }
}

public class CardGateway implements PaymentGateway {
    @Override public boolean supports(PaymentMethod m) { return m == PaymentMethod.CARD; }
    @Override public PaymentResult charge(Order order) { /* gọi ngân hàng */ return PaymentResult.ok(); }
}

public class WalletGateway implements PaymentGateway {
    @Override public boolean supports(PaymentMethod m) { return m == PaymentMethod.WALLET; }
    @Override public PaymentResult charge(Order order) { /* trừ ví */ return PaymentResult.ok(); }
}
```

`OrderService` chỉ biết interface, và chọn cổng phù hợp lúc chạy:

```java
public class OrderService {
    private final List<PaymentGateway> gateways;               // Spring inject mọi bean PaymentGateway

    public OrderService(List<PaymentGateway> gateways) { this.gateways = gateways; }

    public PaymentResult pay(Order order) {
        return gateways.stream()
                .filter(g -> g.supports(order.paymentMethod()))
                .findFirst()
                .orElseThrow(() -> new UnsupportedPaymentException(order.paymentMethod()))
                .charge(order);                                  // đa hình: bản của cổng tương ứng
    }
}
```

Thêm cổng mới (trả góp) chỉ cần một class `InstallmentGateway`; `OrderService` không sửa dòng nào.

### 4.3 Abstract class: dùng chung luồng xử lý

Mọi cổng đều phải đo thời gian và ghi log giống nhau. Phần chung đó đặt vào abstract class theo mẫu Template Method; class con chỉ viết phần riêng:

```java
public abstract class AbstractPaymentGateway implements PaymentGateway {
    private final MeterRegistry metrics;                         // trạng thái dùng chung

    protected AbstractPaymentGateway(MeterRegistry metrics) { this.metrics = metrics; }

    @Override
    public final PaymentResult charge(Order order) {             // final: class con không phá luồng
        return metrics.timer("payment.charge", "gateway", name()).record(() -> doCharge(order));
    }

    protected abstract PaymentResult doCharge(Order order);      // phần riêng của từng cổng
    protected abstract String name();
}
```

Code gọi vẫn chỉ phụ thuộc interface `PaymentGateway`; abstract class là chi tiết cài đặt để tránh lặp code.

### 4.4 Overloading đúng cách

Overloading hợp cho các biến thể **cùng ý nghĩa** khác nhau ở tham số:

```java
public PaymentResult charge(Order order) { return charge(order, null); }

public PaymentResult charge(Order order, String voucherCode) {   // bản đầy đủ
    Money amount = voucherCode == null ? order.total() : vouchers.apply(order, voucherCode);
    return gatewayFor(order).charge(order.withTotal(amount));
}
```

Bản ngắn gọi bản đầy đủ, logic chỉ nằm ở một chỗ.

### 4.5 Sealed interface cho kết quả thanh toán

Kết quả thanh toán chỉ có ba trường hợp: được duyệt (kèm mã giao dịch), bị từ chối (kèm lý do), đang chờ (kèm thời điểm kiểm tra lại). Mô hình hoá bằng sealed interface và record:

```java
public sealed interface PaymentResult permits Approved, Declined, Pending {}

public record Approved(String transactionId) implements PaymentResult {}
public record Declined(String reason, boolean retryable) implements PaymentResult {}
public record Pending(Instant checkAgainAt) implements PaymentResult {}
```

Xử lý kết quả bằng `switch` theo kiểu (Java 21), không có nhánh `default`:

```java
String customerMessage(PaymentResult result) {
    return switch (result) {
        case Approved a                      -> "Thanh toán thành công, mã " + a.transactionId();
        case Declined d when d.retryable()   -> "Giao dịch chưa thành công, vui lòng thử lại";
        case Declined d                      -> "Giao dịch bị từ chối: " + d.reason();
        case Pending p                       -> "Đang xác nhận với ngân hàng";
    };
}
```

Các điểm quyết định:

1. **Không có `default`** là có chủ đích. Khi thêm trường hợp thứ tư (`RequiresOtp`), mọi `switch` chưa xử lý nó **báo lỗi biên dịch**, thay vì âm thầm rơi vào nhánh mặc định.
2. **Thứ tự nhánh quan trọng**: nhánh có điều kiện `when` phải đứng trước nhánh cùng kiểu không điều kiện; đặt ngược lại, compiler báo nhánh sau không bao giờ chạy tới.
3. **Record cho từng trường hợp** mang đúng dữ liệu của trường hợp đó: không còn `PaymentResult` với năm field mà mỗi trường hợp chỉ dùng hai.
4. So với một `enum Status` kèm các field có thể `null`, cách này loại bỏ hẳn loại lỗi "đọc `transactionId` của một kết quả bị từ chối".

### 4.6 Kết hợp (composition) thay vì kế thừa để thêm hành vi

Cổng thẻ cần thêm **retry** khi ngân hàng trả lỗi tạm thời. Viết `RetryingCardGateway extends CardGateway` thì cổng ví cũng cần `RetryingWalletGateway`, rồi thêm ghi log là bùng nổ số class. Thay vào đó, bọc một cổng bất kỳ:

```java
public final class RetryingGateway implements PaymentGateway {
    private final PaymentGateway delegate;                       // bất kỳ cổng nào
    private final int maxAttempts;

    public RetryingGateway(PaymentGateway delegate, int maxAttempts) {
        this.delegate = delegate;
        this.maxAttempts = maxAttempts;
    }

    @Override public boolean supports(PaymentMethod m) { return delegate.supports(m); }

    @Override
    public PaymentResult charge(Order order) {
        PaymentResult result = delegate.charge(order);
        for (int attempt = 2; attempt <= maxAttempts
                && result instanceof Declined d && d.retryable(); attempt++) {
            result = delegate.charge(order);                     // chỉ thử lại lỗi tạm thời
        }
        return result;
    }
}
```

Ghép lúc cấu hình: `new RetryingGateway(new CardGateway(...), 3)`. Mỗi hành vi (retry, đo thời gian, ghi log) là một lớp bọc độc lập, ghép theo bất kỳ thứ tự nào; đây là mẫu Decorator (chủ đề Design Pattern). Điều kiện để retry an toàn: ngân hàng phải nhận diện được lần gửi lại là cùng một giao dịch (mã idempotency theo đơn hàng), nếu không khách bị trừ tiền hai lần.

### 4.7 Test khẳng định mỗi phương thức có đúng một cổng

Đa hình chuyển lỗi "quên xử lý một trường hợp" từ lúc biên dịch sang lúc chạy: thêm `PaymentMethod.INSTALLMENT` mà quên viết cổng thì chỉ khi khách chọn trả góp mới nhận `UnsupportedPaymentException`. Một test nhỏ bắt lỗi này từ sớm:

```java
@SpringBootTest
class PaymentGatewayCoverageTest {

    @Autowired List<PaymentGateway> gateways;

    @ParameterizedTest
    @EnumSource(PaymentMethod.class)
    void everyMethodHasExactlyOneGateway(PaymentMethod method) {
        long count = gateways.stream().filter(g -> g.supports(method)).count();
        assertThat(count).as("số cổng hỗ trợ %s", method).isEqualTo(1);
    }
}
```

Test chạy một lần cho mỗi giá trị của enum, nên enum mới tự động được kiểm tra. Đồng thời nó bắt cả lỗi ngược lại: hai cổng cùng nhận một phương thức, khiến `findFirst()` ở mục 4.2 chọn cổng tuỳ thứ tự bean, một loại lỗi rất khó tìm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều biên dịch được và gây lỗi lúc chạy.

### 5.1 Tưởng là override nhưng thực ra là overload

- **Triệu chứng:** method của class con không bao giờ được gọi.
- **Nguyên nhân:** gõ sai kiểu tham số, ví dụ `equals(Money other)` thay vì `equals(Object o)`: đây là overload, `HashSet` vẫn gọi `equals(Object)` của `Object`.
- **Cách phát hiện:** thiếu `@Override`; thêm vào thì compiler báo lỗi ngay.
- **Cách sửa:** luôn đặt `@Override` cho mọi method định override.

### 5.2 Gọi method có thể override trong constructor

- **Triệu chứng:** `NullPointerException` khi tạo object class con.
- **Nguyên nhân:** constructor của cha gọi một method bị class con override; lúc đó field của class con **chưa được khởi tạo**.
- **Cách sửa:** constructor chỉ gọi method `private` hoặc `final`.

### 5.3 Kế thừa để dùng lại code

- **Triệu chứng:** sửa class cha làm hỏng class con ở module khác; class con có những method "vô nghĩa" với nó.
- **Nguyên nhân:** kế thừa chỉ để lấy vài method tiện ích, không có quan hệ "là một" thật sự (ví dụ `class OrderList extends ArrayList<Order>`).
- **Cách sửa:** **composition**: chứa một `List<Order>` bên trong và chỉ lộ ra các method cần thiết.

:::pitfall Getter/setter cho mọi field không phải là đóng gói
Sinh getter và setter cho mọi field (kể cả bằng Lombok `@Data`) khiến object chỉ là cái túi dữ liệu, ai cũng sửa được trạng thái. Đóng gói nghĩa là object tự bảo vệ bất biến của nó: thay `setBalance()` bằng `debit()`/`credit()` có kiểm tra.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn công cụ để dùng lại và mở rộng:**

```text
Nhiều class không liên quan cùng "có khả năng" X?           -> interface
Các class cùng loại chia sẻ field / luồng xử lý cố định?     -> abstract class (implement interface)
Chỉ cần dùng lại hành vi của một object khác?               -> composition
Tập biến thể đóng, biết trước?                              -> sealed interface (Java 17)
Chỉ chở dữ liệu?                                             -> record
```

| | Kế thừa (`extends`) | Composition |
|---|---|---|
| Quan hệ | "là một" | "có một" |
| Ràng buộc | Chặt: phụ thuộc chi tiết của cha | Lỏng: chỉ phụ thuộc interface của thành phần |
| Thay đổi lúc chạy | Không | Có (inject cài đặt khác) |
| Dùng khi | Quan hệ "là một" thật, cha thiết kế để được kế thừa | Mặc định khi muốn dùng lại hành vi |

Đánh dấu class `final` nếu nó không được thiết kế để kế thừa; đây là cách tránh bẫy 5.3 từ gốc.

## 7. Góc phỏng vấn

Câu OOP ở mức Junior kiểm tra định nghĩa; câu trả lời được đánh giá cao luôn đi kèm ví dụ và hệ quả.

:::interview "Overloading khác overriding thế nào?"
Overloading: cùng tên, khác tham số, trong cùng class, compiler chọn lúc biên dịch theo kiểu khai báo. Overriding: class con định nghĩa lại method của cha với cùng chữ ký, JVM chọn lúc chạy theo kiểu thật của object (dynamic dispatch). Nêu thêm: `static` chỉ bị che chứ không override, `private`/`final` không override được, field không có đa hình. Điểm cộng: nhắc bẫy `equals(Money)` và vai trò của `@Override`.
:::

:::interview "Interface khác abstract class thế nào? Khi nào dùng cái nào?"
Interface: không trạng thái, đa kế thừa, mô tả khả năng; từ Java 8 có `default`/`static`. Abstract class: có field và constructor, chỉ kế thừa một, dùng khi cần chia sẻ trạng thái hoặc luồng xử lý (Template Method). Thực tế: thiết kế bằng interface, abstract class là chi tiết cài đặt. Bị trừ điểm: nói từ Java 8 hai thứ "như nhau".
:::

## Key takeaways

- Đóng gói là object tự bảo vệ bất biến qua method có kiểm tra, không phải getter/setter cho mọi field.
- Overloading chọn lúc biên dịch theo kiểu khai báo; overriding chọn lúc chạy theo kiểu thật của object.
- `static`, `private`, `final` và field không tham gia đa hình; luôn đặt `@Override`.
- Interface mô tả khả năng, không trạng thái; abstract class chia sẻ field và luồng xử lý.
- Ưu tiên composition hơn kế thừa; đánh dấu `final` class không thiết kế để kế thừa.
