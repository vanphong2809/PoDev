---
id: art-design-patterns-introduction
slug: design-patterns-introduction
title: "Design pattern là gì: 3 nhóm GoF và các nguyên lý đứng sau"
summary: "Design pattern giải quyết vấn đề gì, 23 pattern GoF chia thành 3 nhóm ra sao, các nguyên lý program to an interface và composition over inheritance, đọc sơ đồ lớp, và khi nào không nên dùng pattern."
topic: design-pattern
subtopic: "Nhập môn"
level: basic
readTimeMin: 21
tags: [design-pattern, gof, composition-over-inheritance, program-to-interface, uml]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-07, q-design-pattern-08]
relatedArticles: [singleton-pattern, strategy-pattern, adapter-pattern, design-patterns-in-spring, factory-method-pattern, builder-pattern, template-method-pattern, observer-pattern, facade-pattern]
---

Mỗi lần thêm một cổng thanh toán, một loại phí vận chuyển hay một kênh thông báo, đội backend lại phải quyết định "đặt code này ở đâu, nối nó với phần còn lại thế nào". Design pattern là những câu trả lời đã được kiểm chứng cho các câu hỏi lặp đi lặp lại đó, kèm một bộ từ vựng chung để cả đội nói về thiết kế. Phỏng vấn từ Junior tới Senior đều hỏi pattern; người được đánh giá cao là người nói được **vấn đề** mà pattern giải quyết và **khi nào không cần nó**.

## 1. Tổng quan: design pattern là gì và tại sao cần

Mục này trả lời: design pattern giải quyết vấn đề gì, nó là gì, và nên dùng nó ở mức nào.

### 1.1 Vấn đề cần giải quyết

Đội backend của **ShopNow**, một sàn thương mại điện tử, có ba lập trình viên cùng làm module đặt hàng trong một quý:

- An thêm cổng thanh toán ví điện tử bằng một nhánh `else if` mới trong method `pay()` dài 300 dòng.
- Bình thêm phí vận chuyển hoả tốc bằng cách tạo class con `ExpressOrder extends Order`, rồi `OrderService` phải ép kiểu ở năm chỗ.
- Chi thêm thông báo Zalo bằng cách chép nguyên class `EmailNotifier` và sửa vài dòng.

Ba người giải ba bài toán **cùng một dạng** ("có nhiều biến thể của một việc, sẽ còn thêm biến thể nữa") bằng ba cách khác nhau. Code review kéo dài vì mỗi người phải giải thích lại ý tưởng của mình. Sáu tháng sau, mỗi lần thêm một biến thể là phải sửa code cũ ở nhiều nơi, và lần nào cũng có lỗi hồi quy (regression: tính năng cũ đang chạy bị hỏng).

### 1.2 Design pattern là gì

**Design pattern** (mẫu thiết kế) là một **giải pháp mẫu, đã được đặt tên**, cho một vấn đề thiết kế hay gặp trong một bối cảnh cụ thể. Nó không phải đoạn code để chép, mà là **cách sắp xếp các class và object** để giải bài toán, bạn tự cài đặt lại cho hệ thống của mình.

Hình dung các mẫu thiết kế trong xây nhà: "giếng trời" là cách quen thuộc để đưa ánh sáng vào nhà ống. Kiến trúc sư nói "làm giếng trời ở giữa" là cả đội hiểu vấn đề (thiếu sáng), giải pháp (khoảng trống xuyên tầng) và cái giá (mất diện tích, phải chống mưa). Mỗi ngôi nhà làm giếng trời một kiểu khác nhau. Pattern trong phần mềm cũng vậy: tên gọi mang theo cả vấn đề, giải pháp và hệ quả. Phép so sánh dừng ở chỗ: pattern phần mềm có thể kết hợp và thay đổi khi chạy, còn giếng trời thì không.

Bộ pattern nổi tiếng nhất đến từ cuốn sách *Design Patterns: Elements of Reusable Object-Oriented Software* (1994) của bốn tác giả, thường gọi là **Gang of Four (GoF)**. Sách mô tả **23 pattern** chia thành 3 nhóm:

```text
 Creational  (5)  : tạo object thế nào cho linh hoạt
 Structural  (7)  : ghép class/object thành cấu trúc lớn hơn
 Behavioral (11)  : chia trách nhiệm và cách các object trao đổi
```

Pattern nằm ở tầng giữa trong các mức thiết kế:

```text
 Idiom                 -> vài dòng, gắn với ngôn ngữ (try-with-resources)
 Design pattern        -> vài class phối hợp (Strategy, Observer)
 Architectural pattern -> toàn bộ hệ thống (layered, hexagonal, microservices)
```

### 1.3 Dùng để làm gì

- **Thêm biến thể mà không sửa code cũ**: thêm cổng thanh toán bằng một class mới thay vì một nhánh `else if` mới.
- **Từ vựng chung khi review**: nói "chỗ này dùng Strategy" thay cho năm phút giải thích.
- **Đọc hiểu framework**: `java.io` dùng Decorator, Spring AOP dùng Proxy, `JdbcTemplate` dùng Template Method; nhận ra pattern giúp bạn đoán đúng cách framework hoạt động.
- **Giảm phụ thuộc chặt**: code nghiệp vụ phụ thuộc vào interface, nên thay cài đặt (hoặc dùng bản giả khi test) không phải sửa nơi gọi.

### 1.4 Vì sao dùng pattern (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tự nghĩ giải pháp riêng | Nhanh lúc đầu, đúng ý mình | Người khác khó hiểu, dễ lặp lại sai lầm đã biết | Bài toán thật sự mới |
| **Áp dụng pattern đã biết** | Giải pháp đã kiểm chứng, có tên gọi chung | Thêm class, thêm tầng gián tiếp | Vấn đề lặp lại và sẽ còn thay đổi |
| Dùng tính năng có sẵn của ngôn ngữ/framework | Ít code nhất | Phải hiểu framework | Lambda thay Strategy nhỏ, Spring thay Singleton tự viết |

**Khi nào không nên dùng pattern:**

- Chỉ có **một** cách làm và chưa có dấu hiệu sẽ có thêm: một `if` đơn giản dễ đọc hơn ba class.
- Ngôn ngữ đã giải quyết sẵn: Java hiện đại có lambda, `enum`, `record`; Spring đã quản lý vòng đời object thay cho Singleton tự viết.
- Đang làm bản thử nghiệm (prototype) sẽ bỏ đi: chi phí trừu tượng không đáng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (interface, kế thừa, đa hình).

- **Mục 2**: thuật ngữ, bản đồ 23 pattern GoF và pattern nào hay bị hỏi.
- **Mục 3**: ba nguyên lý đứng sau hầu hết pattern và cách đọc sơ đồ lớp.
- **Mục 4**: áp dụng ba nguyên lý vào bài toán phí vận chuyển của ShopNow.
- **Mục 5–6**: các cách dùng pattern sai, khi nào dùng và khi nào không.
- **Mục 7**: cách trả lời câu hỏi phỏng vấn nhập môn.

Đọc xong, bạn giải thích được pattern là gì, kể được 3 nhóm GoF kèm ví dụ, và lập luận được khi nào một pattern đáng dùng.

## 2. Khái niệm nền và thuật ngữ

Các bài pattern sau đều dùng lại những thuật ngữ dưới đây, nên nắm chắc chúng trước.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Interface** | Hợp đồng hành vi: nói "làm được gì", không nói "làm thế nào" | `PaymentGateway.charge()` |
| **Implementation** | Class cài đặt cụ thể một interface | `MomoGateway`, `CardGateway` |
| **Composition** | Object **chứa** object khác và nhờ nó làm việc | `OrderService` chứa một `ShippingFeePolicy` |
| **Delegation** | Chuyển việc cho object được chứa thay vì tự làm | `orderService` gọi `feePolicy.calculate()` |
| **Coupling** | Mức độ một class phụ thuộc vào chi tiết của class khác; càng thấp càng dễ thay đổi | `OrderService` gọi thẳng `new MomoGateway()` là coupling cao |
| **Cohesion** | Mức độ các phần trong một class cùng phục vụ một mục đích; càng cao càng tốt | `ShippingFeePolicy` chỉ lo tính phí |
| **Client** | Code sử dụng pattern (bên gọi) | `OrderService` là client của `PaymentGateway` |
| **Anti-pattern** | Cách làm phổ biến nhưng gây hại lâu dài | Một service 3.000 dòng làm mọi việc (God object) |
| **UML class diagram** | Sơ đồ mô tả class và quan hệ giữa chúng | Sơ đồ ở mục 3.4 |

**Bản đồ 23 pattern GoF.** Mỗi pattern có một bài riêng; dấu ⭐ là pattern hay gặp trong phỏng vấn Java backend, cột cuối là nấc trong lộ trình (nên đọc nấc nền tảng trước).

| Nhóm | Pattern (mỗi pattern một bài) | Nấc |
|---|---|---|
| Creational | [Singleton](singleton-pattern) ⭐, [Factory Method](factory-method-pattern) ⭐, [Builder](builder-pattern) ⭐ | Nền tảng |
| Creational | [Abstract Factory](abstract-factory-pattern), [Prototype](prototype-pattern) | Core |
| Structural | [Adapter](adapter-pattern) ⭐, [Facade](facade-pattern) ⭐ | Nền tảng |
| Structural | [Decorator](decorator-pattern) ⭐, [Proxy](proxy-pattern) ⭐, [Composite](composite-pattern), [Bridge](bridge-pattern), [Flyweight](flyweight-pattern) | Core |
| Behavioral | [Strategy](strategy-pattern) ⭐, [Template Method](template-method-pattern) ⭐, [Observer](observer-pattern) ⭐ | Nền tảng |
| Behavioral | [State](state-pattern) ⭐, [Command](command-pattern), [Chain of Responsibility](chain-of-responsibility-pattern) ⭐, [Iterator](iterator-pattern), [Mediator](mediator-pattern), [Memento](memento-pattern), [Visitor](visitor-pattern), [Interpreter](interpreter-pattern) | Core |

**Mô hình tư duy:** mỗi pattern trả lời một câu hỏi "**cái gì hay thay đổi**, và làm sao cô lập nó". Creational cô lập *việc tạo object nào*, Structural cô lập *cách ghép object*, Behavioral cô lập *thuật toán hoặc luồng giao tiếp*.

## 3. Cơ chế hoạt động

Pattern không có "cơ chế chạy" như một thư viện. Thứ làm chúng hoạt động là vài nguyên lý thiết kế lặp lại trong gần như mọi pattern. Hiểu ba nguyên lý này, bạn tự suy ra được phần lớn pattern thay vì học thuộc.

### 3.1 Cô lập phần hay thay đổi (encapsulate what varies)

Tìm phần code **thay đổi theo yêu cầu** (cách tính phí, loại cổng thanh toán, kênh thông báo) và tách nó ra khỏi phần **ổn định** (luồng đặt hàng). Khi yêu cầu đổi, bạn chỉ sửa hoặc thêm ở phần đã tách, phần ổn định không bị chạm vào. Nguyên lý này được phổ biến rộng qua sách *Head First Design Patterns*; GoF diễn đạt ý tương tự là "đóng gói khái niệm hay biến đổi".

### 3.2 Lập trình theo interface, không theo cài đặt

"Program to an interface, not an implementation" là một trong hai nguyên lý GoF nêu ngay ở chương 1. Client khai báo biến, tham số, field theo **interface**; chỉ một nơi duy nhất biết class cụ thể (thường là Spring container hoặc một factory). Nhờ đa hình, client gọi `gateway.charge()` mà không cần biết đó là ví hay thẻ.

### 3.3 Ưu tiên composition hơn kế thừa

Nguyên lý thứ hai ở chương 1 của GoF: "favor object composition over class inheritance". Kế thừa cố định hành vi **lúc biên dịch** và buộc class con phụ thuộc chi tiết của class cha. Composition cho phép **thay hành vi lúc chạy** bằng cách gắn object khác vào. Đa số pattern GoF (Strategy, Decorator, State, Observer...) dựa trên composition; chỉ một số ít như Template Method và Factory Method dựa trên kế thừa.

### 3.4 Đọc sơ đồ lớp tối thiểu

Các bài pattern dùng sơ đồ ASCII với quy ước sau:

```text
 A ----|> B      A kế thừa (extends) hoặc cài đặt (implements) B
 A <>--- B       A chứa B (composition): A giữ một field kiểu B
 A ----> B       A dùng B (dependency): gọi B trong method
 <<interface>>   đánh dấu interface
```

Ví dụ: `OrderService` chứa một `ShippingFeePolicy`; hai class cụ thể cài đặt interface đó.

```text
 +--------------+        +---------------------+
 | OrderService |<>----->| <<interface>>       |
 +--------------+        | ShippingFeePolicy   |
 | placeOrder() |        | calculate(order)    |
 +--------------+        +---------------------+
                              ^            ^
                              |            |
                    +-----------+    +------------+
                    | Standard  |    | Express    |
                    | FeePolicy |    | FeePolicy  |
                    +-----------+    +------------+
```

Sơ đồ này thể hiện cả ba nguyên lý: phần hay thay đổi (cách tính phí) được tách ra, `OrderService` chỉ biết interface, và hành vi được gắn vào bằng composition. Đây cũng chính là hình dáng của pattern **Strategy**.

### 3.5 Nguyên lý SOLID đứng sau các pattern

Ba nguyên lý ở trên thường được nói lại dưới dạng năm nguyên lý SOLID (Robert C. Martin). Mỗi pattern là một cách cụ thể để giữ một hoặc vài nguyên lý trong số đó:

| Nguyên lý | Ý chính | Pattern hay dùng để giữ nó |
|---|---|---|
| **S**ingle Responsibility | Mỗi class chỉ có một lý do để thay đổi | Strategy, Command, Facade (tách trách nhiệm ra class riêng) |
| **O**pen/Closed | Mở để mở rộng, đóng với việc sửa | Strategy, Decorator, Observer, Template Method (thêm hành vi bằng class mới) |
| **L**iskov Substitution | Class con thay được class cha mà không làm hỏng client | Mọi pattern dựa trên đa hình đều giả định điều này |
| **I**nterface Segregation | Client không phụ thuộc method nó không dùng | Adapter, Facade (đưa ra interface nhỏ đúng nhu cầu) |
| **D**ependency Inversion | Module cấp cao phụ thuộc abstraction, không phụ thuộc chi tiết | Factory, Abstract Factory, và Spring DI nói chung |

Đọc theo chiều ngược lại, bảng này là công cụ chẩn đoán: thấy một class phải sửa mỗi khi thêm loại phí mới (vi phạm Open/Closed) thì nghĩ tới Strategy; thấy service phụ thuộc trực tiếp vào SDK của cổng thanh toán (vi phạm Dependency Inversion) thì nghĩ tới interface kèm Adapter.

### 3.6 Ba nhóm pattern của GoF

Sách *Design Patterns* (Gamma, Helm, Johnson, Vlissides, 1994) mô tả 23 pattern, chia theo **mục đích**:

| Nhóm | Giải quyết | Các pattern |
|---|---|---|
| **Creational** (khởi tạo) | Tạo object thế nào, ai quyết định class cụ thể | Factory Method, Abstract Factory, Builder, Prototype, Singleton |
| **Structural** (cấu trúc) | Ghép class và object thành cấu trúc lớn hơn | Adapter, Bridge, Composite, Decorator, Facade, Flyweight, Proxy |
| **Behavioral** (hành vi) | Phân chia trách nhiệm và cách object giao tiếp | Chain of Responsibility, Command, Interpreter, Iterator, Mediator, Memento, Observer, State, Strategy, Template Method, Visitor |

GoF còn chia theo **phạm vi**: pattern ở mức **class** dựa trên kế thừa, quan hệ cố định lúc biên dịch (Factory Method, Template Method, Adapter dạng class, Interpreter); pattern ở mức **object** dựa trên composition, quan hệ thay đổi được lúc chạy (phần lớn còn lại). Phân loại này khớp với nguyên lý 3.3: đa số pattern nằm ở mức object.

### 3.7 Pattern chạy thế nào trong JVM

Lúc chạy, một pattern không có gì đặc biệt: chỉ là các object giữ tham chiếu tới nhau và các lời gọi method qua interface. Chi phí của "thêm một tầng interface" là một lần gọi ảo, và JIT gần như xoá chi phí đó: chỗ gọi `policy.calculate(cart)` thực tế chỉ gặp một hoặc hai class cài đặt sẽ được gọi thẳng, thậm chí chép thân method vào chỗ gọi (bài OOP, mục overriding). Vì vậy lý do để **không** dùng một pattern hầu như không bao giờ là hiệu năng, mà là **độ phức tạp**: thêm class, thêm tầng gián tiếp, người đọc phải nhảy qua nhiều file để hiểu một luồng. Cân nhắc ở mục 4.5.

## 4. Sử dụng trong thực tế

Mục này áp dụng ba nguyên lý vào bài toán phí vận chuyển của ShopNow, và chỉ ra cách đọc một pattern bất kỳ.

### 4.1 Trước: một method biết mọi loại phí

Đoạn code dưới đây là phiên bản ban đầu. Để ý chuỗi `if` theo `shippingType`: mỗi loại phí mới là một nhánh mới trong method này.

```java
@Service
public class OrderService {

    public Order placeOrder(Cart cart, String shippingType) {
        long fee;
        if ("STANDARD".equals(shippingType)) {
            fee = cart.total() >= 300_000 ? 0 : 30_000;
        } else if ("EXPRESS".equals(shippingType)) {
            fee = 60_000;
        } else if ("SAME_DAY".equals(shippingType)) {   // thêm tháng trước
            fee = cart.weightKg() > 5 ? 120_000 : 80_000;
        } else {
            throw new IllegalArgumentException(shippingType);
        }
        return Order.create(cart, fee);
    }
}
```

Code chạy đúng, nhưng `OrderService` vừa lo luồng đặt hàng vừa biết chi tiết mọi loại phí. Muốn test riêng phí giao trong ngày phải dựng cả luồng đặt hàng.

### 4.2 Sau: tách phần hay thay đổi ra sau interface

Phiên bản dưới tách mỗi cách tính phí thành một class. Để ý `OrderService` chỉ phụ thuộc vào `ShippingFeePolicy` và nhận các cài đặt từ Spring.

```java
public interface ShippingFeePolicy {
    String type();                      // "STANDARD", "EXPRESS", ...
    long calculate(Cart cart);
}

@Component
class ExpressFeePolicy implements ShippingFeePolicy {
    public String type() { return "EXPRESS"; }
    public long calculate(Cart cart) { return 60_000; }
}

@Service
public class OrderService {
    private final Map<String, ShippingFeePolicy> policies;

    public OrderService(List<ShippingFeePolicy> all) {   // Spring inject mọi cài đặt
        this.policies = all.stream()
            .collect(Collectors.toUnmodifiableMap(ShippingFeePolicy::type, p -> p));
    }

    public Order placeOrder(Cart cart, String shippingType) {
        ShippingFeePolicy policy = policies.get(shippingType);
        if (policy == null) throw new UnsupportedShippingException(shippingType);
        return Order.create(cart, policy.calculate(cart));
    }
}
```

Thêm phí giao trong ngày giờ là thêm một class `@Component` mới; `OrderService` không đổi. Mỗi cách tính phí test được bằng một unit test nhỏ không cần Spring.

### 4.3 Đọc một pattern bất kỳ theo 4 phần

GoF mô tả mỗi pattern bằng 4 yếu tố chính. Khi học hoặc trả lời phỏng vấn về một pattern, hãy đi đủ 4 ý này:

| Yếu tố | Câu hỏi | Áp dụng cho ví dụ trên (Strategy) |
|---|---|---|
| Tên | Gọi là gì? | Strategy |
| Vấn đề | Khi nào cần? | Nhiều cách làm cùng một việc, chọn lúc chạy |
| Giải pháp | Các class sắp xếp ra sao? | Interface chung, mỗi cách một class, client giữ tham chiếu interface |
| Hệ quả | Được gì, mất gì? | Thêm cách mới không sửa client; đổi lại có nhiều class nhỏ hơn |

### 4.4 Test cho phiên bản đã tách

Phiên bản ở mục 4.2 dễ test ở hai mức. Mỗi cách tính phí là một unit test nhỏ, không cần Spring:

```java
class StandardFeePolicyTest {
    private final StandardFeePolicy policy = new StandardFeePolicy();

    @Test
    void freeShippingFrom300k() {
        assertThat(policy.calculate(cartWithTotal(300_000))).isZero();
        assertThat(policy.calculate(cartWithTotal(299_999))).isEqualTo(30_000);   // biên ngay dưới ngưỡng
    }
}
```

Và một test cấu hình đảm bảo mọi loại giao hàng đều có đúng một cách tính phí:

```java
@SpringBootTest
class ShippingPolicyRegistryTest {
    @Autowired List<ShippingFeePolicy> policies;

    @ParameterizedTest
    @ValueSource(strings = {"STANDARD", "EXPRESS", "SAME_DAY"})
    void everyShippingTypeHasExactlyOnePolicy(String type) {
        assertThat(policies).filteredOn(p -> p.type().equals(type)).hasSize(1);
    }
}
```

Một chi tiết của mục 4.2 giúp bắt lỗi sớm: `Collectors.toUnmodifiableMap` ném `IllegalStateException` khi gặp **khoá trùng**. Hai class cùng khai báo `type() = "EXPRESS"` làm constructor của `OrderService` thất bại, và ứng dụng **không khởi động** được, thay vì âm thầm dùng một trong hai.

### 4.5 Khi nào **không** tách ra pattern

Pattern có giá: thêm interface, thêm class, thêm một bước gián tiếp khi đọc code. Phiên bản `if` ở mục 4.1 là lựa chọn đúng khi:

1. **Chỉ có hai, ba nhánh và hiếm khi đổi.** Quy tắc thực tế "ba lần mới trừu tượng hoá" (*rule of three*): lần đầu viết thẳng, lần hai chấp nhận lặp, lần ba mới tách.
2. **Logic mỗi nhánh rất ngắn** (một dòng tính toán), tách ra class riêng làm người đọc phải mở bốn file để hiểu điều trước đây nằm gọn trong mười dòng.
3. **Không có nhu cầu thay đổi lúc chạy hay test riêng từng nhánh.**

Có một mức trung gian rất hợp với Java: **enum có hành vi**. Mỗi giá trị enum mang cách tính riêng, và compiler đảm bảo không giá trị nào bị bỏ sót:

```java
public enum ShippingType {
    STANDARD { long fee(Cart c) { return c.total() >= 300_000 ? 0 : 30_000; } },
    EXPRESS  { long fee(Cart c) { return 60_000; } },
    SAME_DAY { long fee(Cart c) { return c.weightKg() > 5 ? 120_000 : 80_000; } };

    abstract long fee(Cart cart);
}

long fee = ShippingType.valueOf(shippingType).fee(cart);
```

Cách này hợp khi tập loại phí là **đóng** và mỗi cách tính không cần phụ thuộc nào từ Spring (không gọi dịch vụ, không đọc cấu hình). Khi một cách tính cần gọi API của hãng vận chuyển hoặc đọc bảng giá từ database, chuyển sang interface và bean như mục 4.2.

Câu hỏi để quyết định, theo thứ tự: phần này **có thật sự thay đổi** không (có bằng chứng từ lịch sử commit hay yêu cầu sắp tới)? Thay đổi **theo trục nào** (thêm loại mới, hay đổi luồng chung)? Pattern nào tách đúng trục đó? Không trả lời được câu đầu thì chưa cần pattern.

## 5. Bẫy thường gặp và sự cố

Pattern sai chỗ gây hại không kém việc không dùng pattern. Ba bẫy dưới đây hay gặp nhất ở người mới học.

### 5.1 Dùng pattern vì muốn dùng pattern

- **Triệu chứng:** interface chỉ có một cài đặt, factory chỉ bọc một lệnh `new`, đọc một luồng đơn giản phải nhảy qua năm file.
- **Nguyên nhân:** chọn pattern trước khi có vấn đề; tâm lý "cầm búa thấy gì cũng là đinh" (golden hammer).
- **Cách phát hiện:** hỏi "biến thể thứ hai ở đâu?" và "nếu xoá tầng này, cái gì khó hơn?". Không trả lời được nghĩa là tầng đó thừa.
- **Cách sửa:** viết code đơn giản trước, chỉ tách ra pattern khi biến thể thứ hai hoặc thứ ba thật sự xuất hiện.

### 5.2 Nhận diện pattern theo hình dáng sơ đồ

- **Triệu chứng:** trả lời "Strategy và State giống nhau" hoặc "Decorator và Proxy là một".
- **Nguyên nhân:** nhiều pattern có sơ đồ lớp gần như trùng nhau; khác nhau ở **ý định** (intent).
- **Cách phát hiện:** không nói được pattern giải quyết vấn đề gì, chỉ vẽ được sơ đồ.
- **Cách sửa:** học mỗi pattern bắt đầu từ phần "Vấn đề" trong bảng 4 yếu tố; so sánh hai pattern bằng câu hỏi "ai quyết định, vì mục đích gì".

### 5.3 Chép nguyên mẫu code năm 1994

- **Triệu chứng:** tự viết Singleton với `getInstance()` trong ứng dụng Spring; viết cả họ class Command cho việc một lambda làm được.
- **Nguyên nhân:** học pattern từ ví dụ C++/Java cũ mà quên rằng Java hiện đại và Spring đã có sẵn công cụ.
- **Cách sửa:** giữ **ý tưởng**, chọn **cách cài đặt** hợp với nền tảng: bean singleton thay Singleton tự viết, lambda thay Strategy một method, `enum` cho State đơn giản.

:::pitfall Pattern không thay được việc hiểu bài toán
Một thiết kế dùng đúng 5 pattern vẫn có thể sai nếu tách sai chỗ hay thay đổi. Luôn bắt đầu từ câu hỏi "yêu cầu nào sẽ đổi trong 6 tháng tới", rồi mới chọn pattern.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mọi pattern đều đổi **sự linh hoạt** lấy **độ gián tiếp**: thêm interface, thêm class, thêm một bước nhảy khi đọc code. Quyết định dùng hay không là bài toán chi phí.

```text
Phần này có >= 2 biến thể, và sẽ còn thêm?        -> dùng pattern
Có 2 biến thể nhưng ổn định nhiều năm?             -> cân nhắc; if/switch có thể đủ
Chỉ 1 biến thể, "biết đâu sau này cần"?            -> không dùng; tách khi cần
Ngôn ngữ/framework có sẵn (lambda, enum, Spring)?  -> dùng công cụ có sẵn
```

Pattern khác architectural pattern ở phạm vi: design pattern sắp xếp vài class và do lập trình viên quyết định trong lúc code; architectural pattern (layered, hexagonal, event-driven) định hình toàn hệ thống và thường do tech lead chọn từ đầu. Pattern cũng không phải thuật toán: thuật toán (như quick sort) giải một bài toán tính toán cụ thể với đầu vào và đầu ra rõ ràng; pattern giải bài toán **tổ chức code** và luôn phải điều chỉnh theo bối cảnh.

## 7. Góc phỏng vấn

Câu hỏi nhập môn kiểm tra bạn hiểu pattern ở mức ý định, không phải học thuộc 23 cái tên.

:::interview "Design pattern là gì? Kể ba nhóm và ví dụ."
Pattern là giải pháp mẫu đã đặt tên cho một vấn đề thiết kế lặp lại, gồm vấn đề, giải pháp và hệ quả. Ba nhóm GoF: Creational (tạo object: Singleton, Factory Method, Builder), Structural (ghép object: Adapter, Decorator, Proxy), Behavioral (chia trách nhiệm: Strategy, Observer, Template Method). Điểm cộng: nêu hai nguyên lý nền "program to an interface" và "composition over inheritance", kèm một ví dụ thật bạn đã dùng. Bị trừ điểm: chỉ kể tên mà không nói pattern giải quyết vấn đề gì.
:::

:::interview "Khi nào không nên dùng design pattern?"
Khi chưa có vấn đề mà pattern giải quyết: chỉ một biến thể, yêu cầu ổn định, code dùng một lần, hoặc ngôn ngữ đã có sẵn công cụ (lambda, enum, Spring container). Nêu cái giá: thêm class, thêm tầng gián tiếp, khó đọc hơn. Câu trả lời tốt kết thúc bằng cách bạn quyết định: viết đơn giản trước, refactor sang pattern khi biến thể thứ hai hoặc thứ ba xuất hiện.
:::

## Key takeaways

- Design pattern là giải pháp mẫu có tên cho vấn đề thiết kế lặp lại, gồm vấn đề, giải pháp và hệ quả; không phải code để chép.
- 23 pattern GoF chia 3 nhóm: Creational (tạo object), Structural (ghép object), Behavioral (chia trách nhiệm).
- Ba nguyên lý nền: cô lập phần hay thay đổi, lập trình theo interface, ưu tiên composition hơn kế thừa.
- Phân biệt pattern bằng ý định, không bằng hình dáng sơ đồ lớp.
- Mọi pattern đổi độ gián tiếp lấy sự linh hoạt; chỉ dùng khi biến thể thật sự xuất hiện.
