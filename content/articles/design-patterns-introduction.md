---
id: art-design-patterns-introduction
slug: design-patterns-introduction
title: "Design pattern là gì: 3 nhóm GoF và các nguyên lý đứng sau"
summary: "Hiểu đúng bản chất design pattern trong Java 21 và Spring Boot 3: 3 nhóm GoF, 3 nguyên lý thiết kế nền, refactor thực chiến kèm unit test, khi nào lambda/enum/Spring thay gọn pattern và checklist review PR."
topic: design-pattern
subtopic: "Nhập môn"
level: basic
readTimeMin: 23
tags: [design-pattern, gof, composition-over-inheritance, program-to-interface, uml]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-07, q-design-pattern-08]
relatedArticles: [singleton-pattern, strategy-pattern, adapter-pattern, design-patterns-in-spring, factory-method-pattern, builder-pattern, template-method-pattern, observer-pattern, facade-pattern]
---

Mỗi khi sản phẩm đòi thêm một cổng thanh toán, một kiểu tính phí vận chuyển hay một kênh thông báo mới, đội backend lại đứng trước cùng một câu hỏi: *"đặt đoạn code này ở đâu và nối với phần còn lại thế nào để tháng sau không vỡ?"*. Design pattern là tập giải pháp đã qua kiểm chứng cho những bài toán tổ chức code lặp đi lặp lại đó — đồng thời là bộ từ vựng chung để review PR trong vài câu thay vì tranh luận nửa tiếng. Trong phỏng vấn Java backend, người được đánh giá cao không phải người thuộc lòng 23 cái tên, mà là người chỉ ra được **vấn đề cụ thể** pattern giải quyết và **khi nào nên bỏ qua nó**.

*(Đã quen tên 3 nhóm GoF? Bạn có thể lướt nhanh Mục 1–2 rồi xuống thẳng Mục 3–4 để xem refactor Spring Boot 3, khi nào dùng `enum`/lambda thay pattern và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của design pattern

### 1.1 Nỗi đau trong codebase thực tế

Hãy nhìn một đoạn code rất quen trong dự án thương mại điện tử **ShopNow**. Chỉ trong một quý, ba lập trình viên cùng nhận ticket trên module đặt hàng: thêm ví điện tử bằng nhánh `else if`, thêm giao hoả tốc bằng class con `ExpressOrder extends Order`, rồi thêm gửi Zalo bằng cách copy-paste `EmailNotifier`. Kết quả sau vài sprint, `OrderService` biến thành một hàm dài hàng trăm dòng:

```java
// TRƯỚC KHI ÁP DỤNG PATTERN: luồng đặt hàng dính chặt chi tiết từng loại phí
@Service
public class OrderService {

    public Order placeOrder(Cart cart, String shippingType) {
        long fee;
        if ("STANDARD".equals(shippingType)) {
            fee = cart.total() >= 300_000 ? 0 : 30_000;
        } else if ("EXPRESS".equals(shippingType)) {
            fee = 60_000;
        } else if ("SAME_DAY".equals(shippingType)) { // mới thêm tháng trước
            fee = cart.weightKg() > 5 ? 120_000 : 80_000;
        } else {
            throw new IllegalArgumentException("Không hỗ trợ: " + shippingType);
        }
        // ... bên dưới còn 2 chuỗi if-else tương tự cho cổng thanh toán và kênh thông báo
        return Order.create(cart, fee);
    }
}
```

Ba bài toán trên thực chất cùng một dạng: **có nhiều biến thể của một hành vi và sẽ còn thêm biến thể mới**. Nhưng vì mỗi người tự sáng chế một kiểu xử lý, PR nào cũng kéo theo tranh cãi cấu trúc. Sáu tháng sau, mỗi lần thêm một loại giao hàng lại phải mở `OrderService` ra sửa, merge conflict liên tục và rất dễ làm hỏng nhánh cũ (**regression** — tính năng đang chạy ổn bị gãy sau thay đổi mới). Muốn viết unit test kiểm tra đúng công thức phí giao trong ngày cũng phải dựng luôn ngữ cảnh của `OrderService`.

### 1.2 Bản chất của design pattern và bản đồ 23 pattern GoF

**Design pattern** (mẫu thiết kế) là một **giải pháp mẫu đã được đặt tên** cho một bài toán thiết kế hướng đối tượng lặp lại trong một bối cảnh cụ thể. Nó không phải đoạn code để copy-paste nguyên xi, mà là cách sắp xếp các class/object để bạn tự hiện thực cho phù hợp với hệ thống của mình.

Cuốn sách nền tảng *Design Patterns: Elements of Reusable Object-Oriented Software* (1994) của nhóm bốn tác giả — thường gọi là **Gang of Four (GoF)** — mô tả mỗi pattern qua đúng **4 yếu tố**: **Tên** (từ vựng chung), **Vấn đề** (bối cảnh cần giải quyết), **Giải pháp** (cách tổ chức class/object) và **Hệ quả** (trade-off được gì, mất gì).

Pattern không đứng một mình mà nằm ở tầng giữa trong ba mức thiết kế phần mềm, và khác hẳn với thuật toán:

```text
Idiom         -> vài dòng, gắn ngôn ngữ (try-with-resources)
Design        -> vài class phối hợp (Strategy, Adapter, Observer)
Architectural -> cấu trúc toàn hệ thống (Layered, Hexagonal, MVC)
```

- **Thuật toán** (như QuickSort, Dijkstra) giải bài toán tính toán có đầu vào/đầu ra xác định, đúng hoặc sai rõ ràng.
- **Design pattern** giải bài toán tổ chức code; luôn có đánh đổi và phải điều chỉnh theo ngôn ngữ, framework và bối cảnh dự án.

Sách GoF gom **23 pattern** vào **3 nhóm** theo mục đích. Dấu ⭐ là những pattern hay gặp nhất trong công việc và phỏng vấn Java/Spring backend:

| Nhóm | Câu hỏi giải quyết | Bản đồ 23 pattern GoF (bấm để đọc bài chi tiết) |
|---|---|---|
| **Creational** (5) | Tạo object nào, bao nhiêu, theo cách nào? | [Singleton](singleton-pattern) ⭐, [Factory Method](factory-method-pattern) ⭐, [Builder](builder-pattern) ⭐, [Abstract Factory](abstract-factory-pattern), [Prototype](prototype-pattern) |
| **Structural** (7) | Ghép class/object thành cấu trúc lớn hơn ra sao? | [Adapter](adapter-pattern) ⭐, [Facade](facade-pattern) ⭐, [Decorator](decorator-pattern) ⭐, [Proxy](proxy-pattern) ⭐, [Composite](composite-pattern), [Bridge](bridge-pattern), [Flyweight](flyweight-pattern) |
| **Behavioral** (11) | Ai làm việc gì, giao tiếp với nhau thế nào? | [Strategy](strategy-pattern) ⭐, [Template Method](template-method-pattern) ⭐, [Observer](observer-pattern) ⭐, [State](state-pattern) ⭐, [Chain of Responsibility](chain-of-responsibility-pattern) ⭐, [Command](command-pattern), [Iterator](iterator-pattern), [Mediator](mediator-pattern), [Memento](memento-pattern), [Visitor](visitor-pattern), [Interpreter](interpreter-pattern) |

Ngoài mục đích, GoF còn phân theo **phạm vi (scope)**:
- **Class-scope** (dựa trên kế thừa, cố định lúc biên dịch): chỉ gồm vài pattern như Factory Method, Template Method, class Adapter, Interpreter.
- **Object-scope** (dựa trên ghép object, đổi được lúc chạy): chiếm phần lớn trong 23 pattern (Strategy, Decorator, Proxy, Observer, State...).

**Mô hình tư duy quan trọng nhất:** mọi pattern đều xoay quanh việc nhận diện **"cái gì hay thay đổi"** và cô lập nó để giảm **coupling** (mức độ phụ thuộc chặt giữa các class) và tăng **cohesion** (mức độ các thành phần trong một class tập trung phục vụ cùng một mục đích).

## 2. Ba nguyên lý đứng sau hầu hết design pattern

Bạn không cần học thuộc lòng 23 sơ đồ UML. Hiểu chắc ba nguyên lý thiết kế dưới đây, bạn sẽ tự suy ra được lý do tồn tại của phần lớn pattern GoF và đọc hiểu ngay kiến trúc của JDK hay Spring.

### 2.1 Cô lập phần hay thay đổi, lập trình theo interface và ưu tiên composition

1. **Cô lập phần hay thay đổi (Encapsulate what varies):** tách phần logic hay đổi theo yêu cầu nghiệp vụ (cách tính phí vận chuyển, cổng thanh toán, kênh gửi tin) ra khỏi phần luồng ổn định (quy trình đặt hàng). Khi nghiệp vụ thêm biến thể, code phần ổn định không bị đụng tới.
2. **Lập trình theo interface, không theo cài đặt (Program to an interface, not an implementation):** **client** (bên gọi, như `OrderService`) khai báo field và tham số theo **interface** (hợp đồng hành vi như `ShippingFeePolicy`), không phụ thuộc trực tiếp vào class cài đặt cụ thể (**implementation**, như `ExpressFeePolicy`). Chỉ đúng một nơi — thường là Spring container hoặc factory — biết cần khởi tạo class cụ thể nào. Nhờ đa hình, thay implementation hoặc truyền bản giả khi viết unit test không cần sửa bên gọi.
3. **Ưu tiên composition hơn kế thừa (Favor object composition over class inheritance):** kế thừa khoá chặt hành vi từ lúc biên dịch, kéo theo cây phân cấp sâu dễ vỡ khi lớp cha đổi chi tiết. Ngược lại, **composition** là việc một object *chứa* một object khác và **delegation** (uỷ quyền) công việc cho nó. Bạn có thể thay đổi hành vi ngay lúc runtime bằng cách gắn một object khác vào, và dễ phối hợp nhiều hành vi độc lập với nhau.

Ba nguyên lý này liên hệ trực tiếp với **SOLID** và là công cụ chẩn đoán nhanh khi review code:

| Nguyên lý SOLID | Dấu hiệu vi phạm trong PR | Pattern thường dùng để xử lý |
|---|---|---|
| **S**ingle Responsibility | Một **God object** (class ôm đồm nghìn dòng làm đủ mọi việc) | Strategy, Command, Facade |
| **O**pen/Closed | Thêm biến thể mới phải chêm `else if` vào hàm đang chạy ổn | Strategy, Decorator, Observer, Template Method |
| **L**iskov Substitution | Class con ném `UnsupportedOperationException` phá vỡ hành vi lớp cha | Mọi pattern dùng đa hình đều đòi hỏi tuân thủ LSP |
| **I**nterface Segregation | Interface phình to ép bên gọi phụ thuộc method không dùng | Adapter, Facade |
| **D**ependency Inversion | Service nghiệp vụ gọi thẳng SDK của nhà cung cấp bên thứ ba | Factory, Abstract Factory, Adapter + Spring DI |

### 2.2 Đọc sơ đồ lớp tối thiểu và chi phí thật trong JVM

Xuyên suốt các bài pattern, sơ đồ cấu trúc dùng ký hiệu ASCII gọn để xem nhanh cả trên điện thoại:

```text
 A ----|> B      A kế thừa (extends) hoặc cài đặt (implements) B
 A <>--- B       A chứa B (composition): A giữ field kiểu B
 A ----> B       A dùng B (dependency): gọi B trong method
 <<interface>>   đánh dấu interface
```

Ví dụ minh hoạ ba nguyên lý trên khi áp dụng cho bài toán tính phí của ShopNow (cũng chính là hình dáng của **Strategy pattern**):

```text
 +--------------+        +---------------------+
 | OrderService |<>----->| <<interface>>       |
 +--------------+        | ShippingFeePolicy   |
 | placeOrder() |        | calculate(cart)     |
 +--------------+        +---------------------+
                              ^            ^
                              |            |
                    +-----------+    +------------+
                    | Standard  |    | Express    |
                    | FeePolicy |    | FeePolicy  |
                    +-----------+    +------------+
```

**Lưu ý về hiệu năng trên JVM:** nhiều người ngại tách interface vì sợ "gọi ảo (virtual/interface dispatch) làm chậm hệ thống". Thực tế, trình biên dịch JIT của HotSpot liên tục theo dõi điểm gọi; khi thấy một vị trí gọi chỉ gặp một hoặc hai implementation (monomorphic / bimorphic), JIT sẽ khử chi phí tra bảng và thậm chí inline thân method trực tiếp vào nơi gọi. Do đó, lý do để **không** dùng pattern hầu như không bao giờ là hiệu năng CPU, mà là **độ phức tạp nhận thức**: thêm file, thêm tầng gián tiếp khiến đồng nghiệp phải `Ctrl+Click` qua nhiều lớp mới đọc hiểu được một luồng đơn giản.

## 3. Áp dụng thực chiến trong Java 21 / Spring Boot 3

Hãy quay lại đoạn `OrderService` đầy `if-else` ở Mục 1.1 để thấy ba nguyên lý ở trên biến thành code sạch trong Spring Boot 3 như thế nào — và khi nào một tính năng có sẵn của Java lại gọn hơn cả pattern.

### 3.1 Từ chuỗi `if-else` sang interface + Spring DI (Before → After)

Sơ đồ dưới đây mô tả luồng phối hợp giữa Spring container và `OrderService` sau khi tách `ShippingFeePolicy`. Để ý rằng `OrderService` không hề biết sự tồn tại của từng class cài đặt cụ thể:

```flow
title: Program to an interface kết hợp Spring DI cho phí vận chuyển
actors: Spring container, ExpressFeePolicy, OrderService, CheckoutController
Spring container -> ExpressFeePolicy: khởi tạo bean @Component | Mỗi loại phí là một class độc lập.
Spring container -> OrderService: inject List<ShippingFeePolicy> | Dựng Map tra cứu O(1) một lần lúc startup.
CheckoutController -> OrderService: placeOrder(cart, "EXPRESS")
OrderService -> OrderService: policies.get("EXPRESS") | Không còn chuỗi if-else.
OrderService -> ExpressFeePolicy: calculate(cart) | Gọi đa hình qua interface ShippingFeePolicy.
ExpressFeePolicy --> OrderService: 60.000
OrderService --> CheckoutController: Order
note: Thêm loại phí mới chỉ cần thêm 1 bean @Component; OrderService giữ nguyên
```

Cài đặt sạch trong Java 21 / Spring Boot 3:

```java
// Hợp đồng chung: cô lập phần hay thay đổi
public interface ShippingFeePolicy {
    String type();
    long calculate(Cart cart);
}

@Component
class StandardFeePolicy implements ShippingFeePolicy {
    @Override
    public String type() { return "STANDARD"; }

    @Override
    public long calculate(Cart cart) {
        return cart.total() >= 300_000 ? 0 : 30_000;
    }
}

@Component
class ExpressFeePolicy implements ShippingFeePolicy {
    @Override
    public String type() { return "EXPRESS"; }

    @Override
    public long calculate(Cart cart) { return 60_000; }
}
```

`OrderService` gom tất cả bean `ShippingFeePolicy` thành `Map` bất biến ngay trong constructor:

```java
@Service
public class OrderService {
    private final Map<String, ShippingFeePolicy> policies;

    public OrderService(List<ShippingFeePolicy> all) {
        // Bắt ngay lỗi trùng key lúc khởi động app thay vì âm thầm ghi đè
        this.policies = all.stream()
            .collect(Collectors.toUnmodifiableMap(ShippingFeePolicy::type, Function.identity()));
    }

    public Order placeOrder(Cart cart, String shippingType) {
        ShippingFeePolicy policy = policies.get(shippingType);
        if (policy == null) {
            throw new UnsupportedShippingException(shippingType);
        }
        return Order.create(cart, policy.calculate(cart));
    }
}
```

Hai điểm ăn tiền trong sản phẩm thật:
- **Fail-fast khi startup:** `Collectors.toUnmodifiableMap` không truyền merge function sẽ ném `IllegalStateException` ngay lúc Spring khởi động nếu hai lập trình viên vô tình cùng khai báo `type() = "EXPRESS"`. Lỗi bị chặn ở CI thay vì lọt lên production.
- **Đọc hiểu framework nhờ nhận diện pattern:** khi đã quen mô hình này, bạn sẽ thấy ngay `java.io` áp dụng Decorator (`BufferedInputStream` bọc `FileInputStream`), Spring AOP dùng Proxy cho `@Transactional`/`@Cacheable`, còn `JdbcTemplate` dùng Template Method kết hợp callback.

Lợi ích thấy ngay ở tầng kiểm thử: test từng công thức tính phí chạy trong vài mili-giây không cần Spring context, kèm một bài kiểm tra cấu hình đảm bảo không thiếu loại giao hàng nào:

```java
class StandardFeePolicyTest {
    private final StandardFeePolicy policy = new StandardFeePolicy();

    @Test
    void freeShippingFrom300k() {
        assertThat(policy.calculate(cartWithTotal(300_000))).isZero();
        assertThat(policy.calculate(cartWithTotal(299_999))).isEqualTo(30_000);
    }
}

@SpringBootTest
class ShippingPolicyRegistryTest {
    @Autowired
    List<ShippingFeePolicy> policies;

    @ParameterizedTest
    @ValueSource(strings = {"STANDARD", "EXPRESS", "SAME_DAY"})
    void everyShippingTypeHasExactlyOnePolicy(String type) {
        assertThat(policies)
            .filteredOn(p -> p.type().equals(type))
            .hasSize(1);
    }
}
```

### 3.2 Khi Java 21 và Spring Boot 3 thay gọn pattern cổ điển

Một lỗi rất phổ biến khi mới học pattern là bê nguyên cấu trúc năm 1994 vào Java 21 / Spring Boot 3. Nhiều pattern cổ điển giờ có thể viết gọn chỉ trong vài dòng nhờ tính năng của ngôn ngữ và framework:

| Pattern GoF cổ điển | Cách làm gọn hơn trong Java 21 / Spring Boot 3 | Khi nào vẫn cần bản đầy đủ |
|---|---|---|
| **Singleton** viết tay (`getInstance()`) | Bean scope mặc định (`@Service`, `@Component`) của Spring | Thư viện thuần Java không có DI container |
| **Strategy** / **Command** 1 method không dependency | Lambda, `Function<T, R>`, `Comparator.comparing(...)` | Strategy cần inject repository, HTTP client hoặc nhiều method |
| **Strategy / State** tập đóng, logic ngắn | `enum` có method abstract, hoặc `sealed interface` + `switch` | Tập biến thể mở liên tục hoặc cần đọc cấu hình/DB |
| **Prototype** (`Cloneable`) | Java `record` bất biến + method wither (`withPrice(...)`) | Đồ thị object mutable phức tạp cần nhân bản |

Ví dụ, nếu ShopNow chỉ có đúng 3 mức phí giao hàng **ổn định**, không gọi API hãng vận chuyển và không đọc DB, một `enum` có hành vi gọn hơn hẳn việc đẻ ra 4 file class:

```java
// Gọn hơn tách nhiều bean khi tập loại phí đóng và không có dependency ngoài
public enum ShippingType {
    STANDARD {
        @Override
        long fee(Cart c) { return c.total() >= 300_000 ? 0 : 30_000; }
    },
    EXPRESS {
        @Override
        long fee(Cart c) { return 60_000; }
    },
    SAME_DAY {
        @Override
        long fee(Cart c) { return c.weightKg() > 5 ? 120_000 : 80_000; }
    };

    abstract long fee(Cart cart);
}
```

Chỉ khi một loại phí bắt đầu cần gọi API bên thứ ba (như GHN, GHTK) hoặc đọc bảng giá động từ database, bạn mới nâng cấp từ `enum` lên interface + Spring bean như Mục 3.1.

## 4. Bẫy thường gặp và over-engineering

Áp dụng pattern sai lúc hoặc sai chỗ làm codebase khó bảo trì không kém gì việc nhồi hết vào một hàm 500 dòng.

### 4.1 Hội chứng "cầm búa thấy gì cũng là đinh" (Golden Hammer)

- **Triệu chứng:** Interface chỉ có đúng 1 implementation suốt nhiều năm; class `*Factory` chỉ bọc một lệnh `new`; đọc một API CRUD bình thường phải nhảy qua 5–6 tầng interface và wrapper.
- **Nguyên nhân:** Chọn pattern trước khi bài toán thực sự xuất hiện, áp dụng theo kiểu "biết đâu sau này cần mở rộng".
- **Cách phát hiện:** Đặt hai câu hỏi khi review PR: *"Biến thể thứ hai đang ở đâu?"* và *"Nếu xoá tầng trung gian này đi, tính năng nào bị khó hơn?"*. Không trả lời được nghĩa là tầng đó đang thừa.
- **Cách sửa:** Viết thẳng, đơn giản trước (**YAGNI** — You Aren't Gonna Need It). Chỉ tách sang pattern khi biến thể thứ 2–3 thực sự xuất hiện và việc sửa code cũ bắt đầu gây đau (**Rule of Three**).

### 4.2 Nhận diện pattern bằng hình dáng sơ đồ thay vì ý định

- **Triệu chứng:** Gộp chung Strategy và State thành một, hoặc không phân biệt nổi Decorator với Proxy dù cả hai đều bọc cùng một interface.
- **Nguyên nhân:** Nhiều pattern GoF có sơ đồ class gần như trùng khớp nhau; điểm phân biệt nằm ở **ý định (intent)** — giải quyết bài toán nào và ai nắm quyền kiểm soát.
- **Cách phát hiện:** Chỉ vẽ được mũi tên kế thừa/chứa nhau nhưng không giải thích được khi nào chọn cái này thay vì cái kia.
- **Cách sửa:** Luôn học và trình bày pattern theo 4 yếu tố GoF, bắt đầu từ **Vấn đề** (ví dụ: Decorator *thêm hành vi* do client tự lắp chồng; Proxy *kiểm soát truy cập* và thường tự quản lý object thật).

### 4.3 Chép nguyên mẫu code năm 1994 bất chấp Java 21 và Spring

- **Triệu chứng:** Tự viết Singleton `getInstance()` trong ứng dụng Spring Boot; tạo cả hệ thống class `Command` cho một callback 2 dòng có thể dùng lambda; cài `Cloneable` cho DTO.
- **Nguyên nhân:** Học thuộc ví dụ C++/Java thời cũ mà tách rời khỏi công cụ hiện đại của nền tảng đang làm việc.
- **Cách phát hiện:** Thấy nhiều class rỗng ruột chỉ bọc một dòng lệnh, hoặc lời gọi `X.getInstance()` nằm lẫn trong `@Service` của Spring.
- **Cách sửa:** Giữ **ý tưởng cốt lõi** của pattern, nhưng chọn **cách hiện thực nhẹ nhất** mà Java 21 và Spring Boot 3 đã hỗ trợ sẵn.

:::pitfall Pattern không cứu được việc chọn sai trục thay đổi
Một thiết kế áp dụng đúng 5 pattern vẫn có thể thất bại nếu bạn tách abstraction ở chỗ cả năm không đổi, còn phần tuần nào cũng đổi lại để trần trong `if-else`. Hãy nhìn vào lịch sử commit và roadmap sản phẩm 6 tháng tới trước khi quyết định trừu tượng hoá.
:::

## 5. Trade-off và khi nào không dùng

Mọi design pattern đều đánh đổi **độ gián tiếp** (nhiều file hơn, khó truy vết bằng mắt hơn) để lấy **sự linh hoạt** (thêm biến thể ít rủi ro, tách biệt khi test).

| Mức độ | Không dùng pattern (`if/switch` trực tiếp) | Áp dụng vừa đủ (mục tiêu) | Áp dụng quá đà (over-engineering) |
|---|---|---|---|
| **Số file & độ đọc** | Ít file, đọc thẳng từ trên xuống | Tách vừa đúng phần hay biến đổi | Nhảy qua 6–7 file cho 1 logic đơn giản |
| **Thêm biến thể mới** | Sửa code cũ, dễ gây regression | Thêm class/bean mới, code cũ đứng yên | Phải nối qua nhiều tầng factory/wrapper thừa |
| **Kiểm thử (Testing)** | Khó test rời từng nhánh | Unit test cô lập nhanh, rõ ràng | Tốn công dựng mock cho tầng trung gian vô nghĩa |
| **Phù hợp khi** | 1–2 nhánh ổn định, code thử nghiệm | Đã có 2–3 biến thể lặp lại theo một trục | Không bao giờ là mục tiêu |

**Những trường hợp KHÔNG nên dùng design pattern:**
- Chỉ có **một** biến thể duy nhất và chưa có bằng chứng rõ ràng sẽ phát sinh thêm trong tương lai gần.
- Chỉ có 2–3 nhánh logic ngắn (1–2 dòng mỗi nhánh) đã ổn định nhiều năm, không có dependency bên ngoài.
- Code chạy một lần (script migrate dữ liệu, PoC sẽ bỏ đi).
- Ngôn ngữ hoặc framework đã cung cấp giải pháp tự nhiên hơn (lambda, `enum`, `record`, `sealed interface`, Spring DI).

Cây quyết định nhanh trước khi đưa một pattern vào PR:

```text
Ngôn ngữ / Spring đã có sẵn?         -> dùng công cụ có sẵn
Chỉ 1 biến thể, phòng hờ tương lai?  -> KHÔNG dùng (YAGNI)
2-3 nhánh ngắn, đóng, không DI?      -> if/switch hoặc enum
>= 2-3 biến thể, sẽ thêm / cần DI?   -> tách interface + pattern
```

## 6. Checklist khi Review PR

Dùng nhanh 5 dấu hiệu sau mỗi khi mở một PR có thêm hoặc thiếu design pattern:

- **PR có đang chêm nhánh `else if` / `case` thứ 3–4 vào cùng một hàm không?** Nếu logic mỗi nhánh bắt đầu dài hoặc cần dependency riêng, đây là lúc đề xuất tách interface theo nguyên lý cô lập phần hay thay đổi.
- **Interface mới tạo có từ 2 implementation thật (hoặc là port hạ tầng cần mock) không?** Nếu chỉ có duy nhất một `*Impl` không có lý do tách biệt, cân nhắc bỏ interface thừa.
- **Có lớp kế thừa nào sâu từ 3 tầng trở lên hoặc override làm thay đổi hành vi lớp cha không?** Kiểm tra xem chuyển sang composition có gọn và an toàn hơn không.
- **PR có tự viết boilerplate mà Java 21 / Spring đã có sẵn không?** Ví dụ tự viết Singleton `getInstance()` thay vì bean Spring, hoặc tạo class Strategy 1 dòng thay vì lambda / `enum`.
- **Tên pattern đặt cho class có phản ánh đúng ý định không?** Tránh đặt tên `*Factory` cho hàm helper bình thường hay gọi nhầm Simple Factory là Factory Method.

## 7. Góc phỏng vấn

Với câu hỏi nhập môn design pattern, interviewer muốn đánh giá tư duy thiết kế và khả năng cân nhắc trade-off chứ không phải trí nhớ danh sách 23 cái tên.

:::interview "Design pattern là gì? Ba nhóm GoF khác nhau thế nào? Giải thích 'program to an interface' và 'composition over inheritance'."
Trả lời gọn theo 3 phần kèm ví dụ thật:

1. **Bản chất:** Design pattern là giải pháp mẫu có tên cho một bài toán thiết kế lặp lại, mô tả qua 4 yếu tố: Tên, Vấn đề, Giải pháp và Hệ quả — không phải đoạn code để copy-paste.
2. **Ba nhóm GoF (1994, 23 pattern):**
   - *Creational* (tạo object): Singleton, Factory Method, Builder, Abstract Factory, Prototype.
   - *Structural* (ghép object): Adapter, Facade, Decorator, Proxy, Composite, Bridge, Flyweight.
   - *Behavioral* (chia trách nhiệm và giao tiếp): Strategy, Observer, Template Method, State, Chain of Responsibility...
3. **Hai nguyên lý nền (chương 1 GoF):**
   - *Program to an interface:* bên gọi khai báo theo interface (`ShippingFeePolicy`), chỉ Spring container hoặc factory biết class cụ thể, nhờ đó thay cài đặt hoặc mock khi test không phải sửa bên gọi.
   - *Composition over inheritance:* kế thừa cố định hành vi lúc biên dịch và dính chặt chi tiết lớp cha; composition gắn object vào để đổi hành vi lúc chạy và dễ phối hợp nhiều hành vi hơn.

**Follow-up hay gặp:**
- *"Vì sao kế thừa sâu nhiều tầng khó bảo trì, và pattern nào trong GoF vẫn dựa trên kế thừa?"* → Thay đổi nhỏ ở lớp cha dễ làm vỡ lớp con (fragile base class) và Java chỉ hỗ trợ đơn kế thừa nên dễ bùng nổ tổ hợp class. Đa số pattern GoF dùng composition; số ít dùng kế thừa là Template Method, Factory Method, class Adapter và Interpreter.
- *"Kể một pattern bạn đã dùng thật trong dự án gần đây?"* → Nêu ngắn gọn bài toán trước khi refactor (ví dụ chuỗi `if-else` chọn cổng thanh toán hoặc phí ship), cách cài với Spring DI (`List<T>` gom thành `Map`), và kết quả đo được (thêm cổng mới không sửa service cũ, unit test độc lập).

**Bị trừ điểm:** chỉ đọc thuộc tên các pattern mà không nói vấn đề chúng giải quyết; hoặc coi pattern như đoạn code mẫu cố định.
:::

:::interview "Khi nào KHÔNG nên dùng design pattern? Design pattern khác thuật toán và architectural pattern thế nào?"
Đi thẳng vào chi phí và ranh giới khái niệm:

1. **Khi không dùng:** Khi chưa xuất hiện vấn đề pattern giải quyết — chỉ có 1 biến thể, 2–3 nhánh `if` ổn định nhiều năm, code thử nghiệm dùng một lần, hoặc ngôn ngữ/framework đã xử lý gọn (lambda, `enum`, `record`, Spring DI). Mọi pattern đều đổi **độ gián tiếp** (thêm class, nhảy nhiều file khi đọc) lấy **sự linh hoạt**; nên áp dụng Rule of Three — viết đơn giản trước, refactor sang pattern khi biến thể thứ 2–3 xuất hiện.
2. **Phân biệt phạm vi:**
   - *Thuật toán* (QuickSort, Dijkstra): giải bài toán tính toán có đầu vào/đầu ra và tính đúng/sai rõ ràng.
   - *Idiom*: mẹo vài dòng gắn chặt ngôn ngữ (`try-with-resources`, holder idiom).
   - *Design pattern*: tổ chức vài class phối hợp (Strategy, Adapter, Observer).
   - *Architectural pattern*: định hình cấu trúc toàn hệ thống (Layered, Hexagonal, Microservices).

**Follow-up hay gặp:**
- *"MVC là design pattern hay architectural pattern?"* → MVC thường được xếp ở mức **architectural pattern** (hoặc compound pattern) vì nó phân chia cấu trúc ở tầng ứng dụng/web; bên trong nó lại kết hợp nhiều design pattern nhỏ như Observer, Strategy và Composite.
- *"Java hiện đại thay thế pattern nào bằng tính năng ngôn ngữ?"* → Lambda thay Strategy/Command đơn giản; `enum` thay Singleton thuần Java và State nhỏ; `record` bất biến làm giảm hẳn nhu cầu Prototype và một phần Builder; `sealed interface` + pattern matching `switch` thay Visitor cho tập kiểu đóng.

**Bị trừ điểm:** nói "càng áp dụng nhiều pattern thì code càng chuẩn", hoặc không chỉ ra được cái giá của việc thêm tầng trừu tượng.
:::

## Key takeaways

- Design pattern là giải pháp mẫu có tên gồm 4 phần (Tên, Vấn đề, Giải pháp, Hệ quả) cho bài toán thiết kế lặp lại, không phải code để chép.
- 23 pattern GoF chia thành 3 nhóm: Creational (tạo object), Structural (ghép object) và Behavioral (chia trách nhiệm và giao tiếp).
- Ba nguyên lý nền của hầu hết pattern: cô lập phần hay thay đổi, lập trình theo interface và ưu tiên composition hơn kế thừa.
- Phân biệt pattern bằng ý định (vấn đề giải quyết), không bằng hình dáng sơ đồ lớp; ưu tiên tính năng sẵn có của Java 21 và Spring trước khi viết boilerplate.
- Mọi pattern đều đổi độ gián tiếp lấy sự linh hoạt; viết đơn giản trước và chỉ tách sang pattern khi biến thể thật sự lặp lại.
