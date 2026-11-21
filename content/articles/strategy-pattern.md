---
id: art-strategy-pattern
slug: strategy-pattern
title: "Strategy pattern: thay khối if-else chọn thuật toán"
summary: "Strategy đóng gói các cách làm thay thế được sau một interface: cấu trúc, cách tách cả việc chọn strategy, cài trong Spring bằng List và Map theo key nghiệp vụ, khi nào lambda là đủ và khi nào giữ if."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 16
tags: [strategy, behavioral, if-else, open-closed, spring, lambda]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-11, q-design-pattern-33]
relatedArticles: [design-patterns-introduction, template-method-pattern, state-pattern, command-pattern, observer-pattern, decorator-pattern, bridge-pattern, refactoring-to-patterns]
---

Phần lớn code nghiệp vụ hỏng theo cùng một cách: một method ban đầu gọn gàng, rồi mỗi yêu cầu mới thêm một nhánh `else if`. Strategy là pattern dùng nhiều nhất để chặn quá trình đó: mỗi cách làm thành một object riêng, nơi dùng chỉ biết interface chung. Câu "thay `if-else` bằng Strategy thế nào" có mặt ở hầu hết buổi phỏng vấn Java backend; điểm phân biệt người hiểu với người học thuộc là họ có tách được cả **việc chọn** strategy hay không.

## 1. Tổng quan: Strategy là gì và tại sao cần

Mục này trả lời: khối `if-else` theo loại gây ra vấn đề gì, và Strategy giải quyết nó ra sao.

### 1.1 Vấn đề cần giải quyết

Method tính phí vận chuyển của **ShopNow** có bốn nhánh: tiêu chuẩn (miễn phí cho đơn từ 300.000), hoả tốc, giao trong ngày (phụ thuộc cân nặng), và nhận tại cửa hàng. Mỗi quý đội vận hành thêm một hình thức mới; mỗi lần là một lần sửa method trung tâm của luồng đặt hàng, test lại mọi nhánh cũ, và đã hai lần làm hỏng nhánh tiêu chuẩn khi thêm nhánh mới. Muốn test riêng cách tính "giao trong ngày" phải dựng cả luồng đặt hàng.

### 1.2 Strategy là gì

**Strategy** là pattern đóng gói một **họ thuật toán thay thế được cho nhau** sau cùng một interface. Object dùng thuật toán (gọi là **context**) chỉ giữ tham chiếu tới interface; ai đó **bên ngoài** context quyết định dùng cài đặt nào.

Hình dung việc đi làm: điểm đến không đổi, nhưng mỗi ngày bạn chọn xe máy, xe buýt hay gọi xe tuỳ thời tiết và giờ giấc. Người chờ bạn ở văn phòng không cần biết bạn đi bằng gì. Phép so sánh dừng ở chỗ: trong code, thêm một "phương tiện" mới là thêm một class, không phải sửa người đi.

```text
 OrderService (context) ---giữ---> <<interface>> ShippingFeePolicy
                                        ^        ^         ^
                                  Standard   Express   SameDay
 Ai chọn cài đặt? Bên ngoài: cấu hình, loại đơn, hoặc Spring.
```

### 1.3 Dùng để làm gì

- Tính phí vận chuyển, giảm giá theo loại voucher, thuế theo vùng.
- Chọn cổng thanh toán, thuật toán xếp hạng sản phẩm, cách nén hoặc mã hoá.
- Trong JDK: `Comparator` truyền vào `List.sort()`. Trong Spring: `PlatformTransactionManager` có nhiều cài đặt, `@Transactional` không biết cái nào đang chạy.

### 1.4 Vì sao chọn Strategy (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `if-else` / `switch` | Ngắn, đọc một chỗ | Mỗi biến thể mới là sửa code cũ; khó test riêng | 2–3 nhánh, ổn định |
| **Strategy** | Thêm biến thể bằng class mới; test từng cách; đổi được lúc chạy | Nhiều class nhỏ | Biến thể nhiều và còn tăng |
| Kế thừa (Template Method) | Dùng lại khung chung | Ràng buộc chặt với lớp cha; chọn lúc tạo | Chung quy trình, khác vài bước |

**Khi nào không nên dùng:**

- Hai nhánh ổn định nhiều năm: một `if` rõ hơn interface với hai class.
- Thuật toán là một biểu thức không phụ thuộc gì: lambda đủ, không cần class.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ (context, strategy, Open/Closed...).
- **Mục 3**: cấu trúc, luồng chạy, và cách Spring nối các strategy lúc khởi động (có sơ đồ động).
- **Mục 4**: refactor phí vận chuyển của ShopNow; lambda cho strategy nhỏ.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn thay được một khối `if-else` bằng Strategy, biết tách cả việc chọn strategy, và biết khi nào không cần.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Strategy** | Interface cho một họ thuật toán thay thế được | `ShippingFeePolicy` |
| **Concrete strategy** | Một cách làm cụ thể | `ExpressFeePolicy` |
| **Context** | Object dùng strategy qua interface | `OrderService` |
| **Key nghiệp vụ** | Giá trị dùng để chọn strategy, nên là enum | `ShippingMethod.EXPRESS` |
| **Open/Closed principle** | Mở để mở rộng, đóng để sửa đổi | Thêm cách tính bằng class mới |
| **Functional interface** | Interface một method trừu tượng, nhận được lambda | `Comparator`, `ToLongFunction<Cart>` |

**Mô hình tư duy:** Strategy tách hai câu hỏi: "**làm thế nào**" (mỗi strategy) và "**dùng cách nào**" (người chọn). Chỉ tách câu thứ nhất mà giữ `if-else` cho câu thứ hai là mới làm được một nửa.

## 3. Cơ chế hoạt động

Mục này theo dõi Strategy lúc chạy, rồi xem Spring chuẩn bị các strategy lúc khởi động.

### 3.1 Một lần tính phí

```flow
title: Context gọi strategy qua interface, không biết cài đặt cụ thể
actors: CheckoutController, OrderService, Map theo key, ExpressFeePolicy
CheckoutController -> OrderService: placeOrder(cart, EXPRESS) | Khách chọn giao hoả tốc.
OrderService -> Map theo key: get(EXPRESS) | Việc chọn strategy là một lần tra cứu, không còn if-else.
Map theo key --> OrderService: ExpressFeePolicy
OrderService -> ExpressFeePolicy: calculate(cart) | OrderService chỉ biết interface ShippingFeePolicy.
ExpressFeePolicy --> OrderService: 60.000
OrderService -> OrderService: tạo đơn với phí 60.000
OrderService --> CheckoutController: Order
```

Context không có dòng nào nhắc tới "hoả tốc". Thêm "giao bằng drone" là thêm một class; `OrderService` không đổi.

### 3.2 Spring nối các strategy lúc khởi động

Trong ứng dụng Spring, việc "ai đó bên ngoài chọn" được giao cho container: nó tìm mọi bean cài đặt interface và inject cả danh sách. Context dựng bảng tra cứu một lần.

```flow
title: Lúc khởi động: container gom strategy, context dựng bảng tra
actors: Spring container, StandardFeePolicy, ExpressFeePolicy, ShippingFeeService
Spring container -> StandardFeePolicy: tạo bean | Mỗi @Component cài đặt ShippingFeePolicy.
Spring container -> ExpressFeePolicy: tạo bean
Spring container -> ShippingFeeService: new ShippingFeeService(List.of(standard, express)) | Inject mọi cài đặt dưới dạng List.
ShippingFeeService -> ShippingFeeService: dựng Map: method() -> policy | Trùng key thì báo lỗi ngay lúc khởi động.
ShippingFeeService -> ShippingFeeService: kiểm tra đủ mọi ShippingMethod | Thiếu policy cho một hình thức: ứng dụng không khởi động, thay vì lỗi trên production.
note: Thêm cách tính mới = thêm một @Component, không sửa ShippingFeeService
```

### 3.3 Ba vai trò và ai quyết định chọn strategy

Strategy có ba vai trò: **Strategy** (interface chung, `ShippingFeePolicy`), **ConcreteStrategy** (từng cách tính), và **Context** (nơi dùng strategy, `ShippingFeeService`). Điểm khác nhau giữa các cách cài đặt nằm ở câu hỏi **ai chọn** strategy nào:

| Ai chọn | Cách làm | Ví dụ |
|---|---|---|
| Client truyền vào | Strategy là tham số của method | `list.sort(comparator)`, `executor.submit(task)` |
| Context tra theo khoá | Bảng `Map<key, strategy>` dựng sẵn (mục 3.2) | Phí theo `ShippingMethod` khách chọn |
| Cấu hình quyết định | Tên strategy đọc từ cấu hình hoặc database lúc chạy | Cách làm tròn tiền theo quốc gia (mục 4.4) |
| Strategy tự nhận | Mỗi strategy có `supports(...)`, context lấy cái đầu tiên khớp | Phí theo tổ hợp vùng và cân nặng (mục 3.4) |

Ba hệ quả kỹ thuật cần nắm:

1. **Strategy nên không có trạng thái.** Một bean strategy được dùng chung bởi mọi request cùng lúc; field có thể thay đổi bên trong nó là race condition (bài Bean scope, mục singleton stateless). Dữ liệu của lần tính đi qua tham số `calculate(cart)`, không lưu vào field.
2. **Strategy khác State ở chỗ ai đổi.** Với Strategy, bên ngoài chọn và strategy không biết các strategy khác. Với State, chính các trạng thái quyết định chuyển sang trạng thái kế tiếp (bài State). Code giống nhau về hình dáng, khác nhau về trách nhiệm.
3. **Interface hàm của Java là strategy có sẵn.** `Comparator`, `Predicate`, `Function`, `Supplier` đều là "một cách làm một việc, truyền vào lúc chạy". Mục 4.3 dùng chính điều này.

### 3.4 Khi khoá chọn không còn là một giá trị đơn

Phí giao hàng thực tế phụ thuộc nhiều chiều: hình thức giao, vùng (nội thành, ngoại thành, tỉnh), cân nặng, khách hội viên. Bảng tra theo một khoá không đủ, và bảng tra theo tổ hợp mọi chiều thì bùng nổ. Cách làm phổ biến là để mỗi strategy **tự khai báo điều kiện áp dụng** và context chọn cái đầu tiên khớp theo thứ tự ưu tiên:

1. Mỗi strategy có `boolean supports(ShippingRequest req)` và một độ ưu tiên (`@Order` hoặc `Ordered`).
2. Context nhận danh sách strategy đã sắp theo ưu tiên (Spring sắp sẵn khi inject `List` có `@Order`).
3. Khi tính phí, context duyệt danh sách, gọi `supports`, dùng strategy **đầu tiên** trả `true`.
4. Luôn có một strategy "mặc định" ưu tiên thấp nhất, `supports` luôn đúng, để không request nào rơi vào trường hợp không có strategy.

Cách này trộn Strategy với Chain of Responsibility. Đổi lại sự linh hoạt, việc chọn trở thành logic có thứ tự: thêm một strategy ưu tiên cao với `supports` quá rộng có thể "nuốt" các trường hợp của strategy khác mà không có lỗi nào báo. Cần test cho các tổ hợp đầu vào quan trọng, khẳng định strategy nào được chọn.

## 4. Sử dụng trong thực tế

Mục này refactor phí vận chuyển của ShopNow, rồi xem khi nào lambda thay được class.

### 4.1 Trước: một method biết mọi loại phí

```java
public long shippingFee(Cart cart, String type) {
    if ("STANDARD".equals(type)) {
        return cart.total() >= 300_000 ? 0 : 30_000;
    } else if ("EXPRESS".equals(type)) {
        return 60_000;
    } else if ("SAME_DAY".equals(type)) {
        return cart.weightKg() > 5 ? 120_000 : 80_000;
    }
    throw new IllegalArgumentException(type);
}
```

### 4.2 Sau: mỗi cách tính một class, key là enum

Mỗi strategy tự khai báo key của nó. Để ý không còn chuỗi `"EXPRESS"` rải rác.

```java
public enum ShippingMethod { STANDARD, EXPRESS, SAME_DAY }

public interface ShippingFeePolicy {
    ShippingMethod method();
    long calculate(Cart cart);
}

@Component
class StandardFeePolicy implements ShippingFeePolicy {
    public ShippingMethod method() { return ShippingMethod.STANDARD; }
    public long calculate(Cart cart) { return cart.total() >= 300_000 ? 0 : 30_000; }
}

@Component
class SameDayFeePolicy implements ShippingFeePolicy {
    public ShippingMethod method() { return ShippingMethod.SAME_DAY; }
    public long calculate(Cart cart) { return cart.weightKg() > 5 ? 120_000 : 80_000; }
}
```

Context dựng bảng tra một lần và kiểm tra đủ, đúng như sơ đồ ở mục 3.2:

```java
@Service
public class ShippingFeeService {
    private final Map<ShippingMethod, ShippingFeePolicy> policies;

    public ShippingFeeService(List<ShippingFeePolicy> all) {
        this.policies = all.stream()                    // trùng key -> IllegalStateException
            .collect(Collectors.toUnmodifiableMap(ShippingFeePolicy::method, p -> p));
        EnumSet<ShippingMethod> missing = EnumSet.allOf(ShippingMethod.class);
        missing.removeAll(policies.keySet());
        if (!missing.isEmpty()) throw new IllegalStateException("Thiếu policy cho " + missing);
    }

    public long feeFor(Cart cart, ShippingMethod method) {
        return policies.get(method).calculate(cart);
    }
}
```

Unit test cho từng policy chỉ cần `new SameDayFeePolicy().calculate(cart)`; test cho service truyền thẳng một `List` gồm vài policy giả, không cần Spring.

### 4.3 Khi lambda là đủ

Với strategy chỉ là một biểu thức, không phụ thuộc gì, lambda gọn hơn class. Sắp xếp sản phẩm là ví dụ điển hình:

```java
private static final Map<ProductSort, Comparator<Product>> SORTS = Map.of(
    ProductSort.PRICE_ASC,  Comparator.comparing(Product::price),
    ProductSort.PRICE_DESC, Comparator.comparing(Product::price).reversed(),
    ProductSort.RATING,     Comparator.comparing(Product::rating).reversed());

List<Product> sorted(List<Product> products, ProductSort sort) {
    return products.stream().sorted(SORTS.get(sort)).toList();
}
```

Ranh giới thực dụng: strategy cần inject repository, đọc cấu hình, hoặc có tên riêng trong log và metric thì là class (thường là bean); strategy vừa một biểu thức thì là lambda.

### 4.4 Chọn strategy theo cấu hình lúc chạy

ShopNow mở thêm thị trường. Cách làm tròn tiền khác nhau theo quốc gia: Việt Nam làm tròn tới 1.000 đồng, Singapore tới 0,05 đô. Cấu hình quốc gia nằm trong database và đổi được mà không cần deploy:

```java
public interface RoundingPolicy {
    BigDecimal round(BigDecimal amount);
}

@Component("round-1000")
class RoundToThousand implements RoundingPolicy {
    public BigDecimal round(BigDecimal a) {
        return a.divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(1000));
    }
}

@Component("round-0.05")
class RoundToFiveCents implements RoundingPolicy {
    public BigDecimal round(BigDecimal a) {
        return a.multiply(BigDecimal.valueOf(20)).setScale(0, RoundingMode.HALF_UP)
                .divide(BigDecimal.valueOf(20), 2, RoundingMode.UNNECESSARY);
    }
}

@Service
public class PricingService {
    private final Map<String, RoundingPolicy> policiesByName;     // Spring inject: key là tên bean
    private final CountrySettingsRepository settings;

    public PricingService(Map<String, RoundingPolicy> policiesByName, CountrySettingsRepository settings) {
        this.policiesByName = policiesByName;
        this.settings = settings;
    }

    public BigDecimal finalPrice(BigDecimal raw, String country) {
        String name = settings.roundingPolicyOf(country);          // ví dụ "round-1000"
        RoundingPolicy policy = policiesByName.get(name);
        if (policy == null) {
            throw new IllegalStateException("Cấu hình làm tròn không hợp lệ cho " + country + ": " + name);
        }
        return policy.round(raw);
    }
}
```

Các điểm quyết định:

1. **Tên bean làm khoá** (`Map<String, RoundingPolicy>`): dữ liệu cấu hình chỉ cần lưu tên, không lưu tên class Java.
2. **Kiểm tra cấu hình khi lưu**, không chỉ khi dùng: màn hình quản trị chỉ cho chọn trong `policiesByName.keySet()`, để một lỗi gõ tên không làm hỏng mọi đơn của một quốc gia.
3. **Log và metric ghi tên strategy đã dùng**, để khi khách khiếu nại về số tiền, tra được đơn đó đã áp quy tắc nào.

### 4.5 Strategy cần trạng thái riêng cho mỗi lần dùng

Một strategy tính giảm giá theo bậc cần đếm số sản phẩm cùng loại khi duyệt giỏ hàng. Phiên bản lỗi giữ bộ đếm trong field của bean dùng chung:

```java
@Component
class TieredDiscount implements DiscountPolicy {
    private int countSameCategory;                       // dùng chung giữa mọi request: race condition
    public long discount(Cart cart) {
        countSameCategory = 0;
        for (CartLine l : cart.lines()) { /* ... đếm và tính ... */ }
        return computed;
    }
}
```

Hai request cùng lúc ghi đè bộ đếm của nhau, cho ra số giảm giá sai một cách ngẫu nhiên, và test tuần tự không bao giờ thấy. Sửa bằng cách giữ trạng thái trong **biến cục bộ** (cách đơn giản nhất), hoặc khi trạng thái phức tạp, để strategy tạo một object tính toán riêng cho mỗi lần dùng:

```java
@Component
class TieredDiscount implements DiscountPolicy {
    public long discount(Cart cart) {
        return new TierCalculation(cart).run();          // object mới cho mỗi lần: không chia sẻ trạng thái
    }
}
```

Quy tắc: bean strategy chỉ giữ **phụ thuộc** (repository, cấu hình) trong field `final`; mọi thứ thuộc về một lần tính nằm trên stack hoặc trong object tạo riêng cho lần đó.

## 5. Bẫy thường gặp và sự cố

### 5.1 Có interface nhưng vẫn chọn bằng `if-else`

- **Triệu chứng:** đã có `ShippingFeePolicy`, nhưng thêm hình thức mới vẫn phải sửa `if (type == EXPRESS) return new ExpressFeePolicy() ...`.
- **Nguyên nhân:** mới tách "làm thế nào", chưa tách "dùng cách nào".
- **Cách phát hiện:** đếm số file phải sửa khi thêm một biến thể; lớn hơn một là chưa đạt.
- **Cách sửa:** mỗi strategy khai báo key; dựng `Map` một lần; để Spring inject danh sách.

### 5.2 Key là tên bean

- **Triệu chứng:** sau khi đổi tên class `ExpressFee` thành `ExpressFeePolicy`, mọi đơn hoả tốc lỗi `NullPointerException`.
- **Nguyên nhân:** inject `Map<String, ShippingFeePolicy>`; key là bean name, sinh từ tên class.
- **Cách sửa:** key nghiệp vụ do strategy tự khai báo (enum), kiểm tra đủ lúc khởi động.

### 5.3 Strategy giữ trạng thái

- **Triệu chứng:** phí tính ra lệch ngẫu nhiên dưới tải.
- **Nguyên nhân:** strategy là bean singleton nhưng có field thay đổi theo request (ví dụ lưu `cart` hiện tại vào field).
- **Cách sửa:** strategy không trạng thái; mọi dữ liệu theo request đi qua tham số.

:::pitfall Strategy cho hai nhánh ổn định
Interface, hai class, một bảng tra cứu để thay một `if` không bao giờ đổi là chi phí thuần. Tách Strategy khi biến thể thứ ba xuất hiện hoặc khi các nhánh cần test và sở hữu riêng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Strategy | Template Method | State |
|---|---|---|---|
| Cơ chế | Composition: context giữ interface | Kế thừa: lớp con override bước | Composition, state tự chuyển |
| Ai chọn | Bên ngoài context | Chọn lớp con lúc tạo | Chính các state |
| Phần thay đổi | Cả thuật toán | Vài bước trong khung | Hành vi theo vòng đời |
| Đổi lúc chạy | Có | Không | Có, do state quyết định |

```text
Nhiều cách làm cùng một việc, sẽ còn thêm?
  - Mỗi cách là một biểu thức, không phụ thuộc   -> lambda trong Map
  - Có phụ thuộc, cấu hình, cần tên              -> class (bean) + Map theo enum
Chung một quy trình, khác vài bước?             -> Template Method hoặc callback
Hành vi đổi theo trạng thái của object?        -> State
Chỉ 2 nhánh, ổn định                            -> if / switch
```

## 7. Góc phỏng vấn

:::interview "Thay khối if-else chọn cách tính phí bằng Strategy thế nào?"
Tạo interface (`ShippingFeePolicy`), mỗi nhánh thành một class, context giữ tham chiếu interface. Quan trọng là tách cả việc chọn: mỗi strategy khai báo key nghiệp vụ (enum), dựng `Map` một lần (Spring inject `List<T>`), kiểm tra trùng và thiếu lúc khởi động, xử lý key lạ. Kết quả: thêm cách mới không sửa code cũ (Open/Closed), test từng cách độc lập. Điểm cộng: biết giữ `if` cho 2–3 nhánh ổn định. Bị trừ điểm: vẫn chọn strategy bằng `if-else`.
:::

:::interview "Strategy nên viết bằng lambda hay class? Khi nào nên là bean Spring?"
Lambda khi strategy là một biểu thức, không phụ thuộc, không cần tên riêng (`Comparator`). Class khi strategy có phụ thuộc (repository, client API), cấu hình, cần tên trong log/metric hoặc test riêng; trong ứng dụng Spring, class đó thường là bean để được inject và tự động gom vào `List<T>`. Bean strategy phải không trạng thái vì là singleton. Bị trừ điểm: lambda 30 dòng có gọi database.
:::

## Key takeaways

- Strategy đóng gói các cách làm thay thế được sau một interface; context không biết cài đặt cụ thể.
- Tách cả việc chọn strategy: key nghiệp vụ (enum), Map dựng một lần, kiểm tra trùng và thiếu lúc khởi động.
- Không dùng bean name làm key; đổi tên class không được làm đổi hành vi.
- Strategy là một biểu thức thì dùng lambda; có phụ thuộc hoặc cần tên thì dùng class (bean), và không giữ trạng thái.
- Hai nhánh ổn định thì giữ if; Strategy đáng dùng khi biến thể nhiều và còn tăng.
