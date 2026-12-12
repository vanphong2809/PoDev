---
id: art-strategy-pattern
slug: strategy-pattern
title: "Strategy pattern: thay khối if-else chọn thuật toán"
summary: "Refactor chuỗi if-else chọn thuật toán bằng Strategy trong Java 21 và Spring Boot 3: tách cả bước chọn bằng enum và Map, kiểm tra đủ lúc startup, phân biệt khi nào dùng lambda, bean Spring hay giữ if."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 21
tags: [strategy, behavioral, if-else, open-closed, spring, lambda]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-11, q-design-pattern-33]
relatedArticles: [design-patterns-introduction, template-method-pattern, state-pattern, command-pattern, observer-pattern, decorator-pattern, bridge-pattern, refactoring-to-patterns]
---

Phần lớn service nghiệp vụ trong dự án Java phình to theo cùng một kịch bản: một hàm ban đầu gọn gàng, rồi mỗi quý đội sản phẩm thêm một hình thức tính phí, thêm một cổng thanh toán hay một loại voucher, và hàm đó biến thành khối `if-else` vài trăm dòng ai sửa cũng sợ gãy nhánh cũ. **Strategy** là pattern thực chiến nhất để chặn quá trình đó — nhưng điểm phân biệt dev hiểu sâu với người học thuộc là họ có tách được cả **khâu chọn strategy** hay không, và có biết khi nào chỉ cần một dòng lambda Java 21 thay vì tạo thêm năm file class.

*(Đã quen định nghĩa Strategy? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng sang Mục 2–3 để xem cách Spring DI nối bean bằng `Map`, ranh giới lambda vs `@Component`, chọn strategy theo cấu hình tenant và bẫy race condition.)*

## 1. Bài toán thực tế và bản chất của Strategy

### 1.1 Nỗi đau trong codebase thực tế

Tại **ShopNow**, hàm tính phí vận chuyển ban đầu chỉ có giao tiêu chuẩn và giao hoả tốc. Sau một năm, đội vận hành bổ sung thêm giao trong ngày tính theo cân nặng, nhận tại cửa hàng, rồi sắp tới là giao hẹn giờ. Mỗi ticket mới lại mở đúng `OrderService` ra chêm thêm một nhánh `else if`:

```java
// TRƯỚC KHI REFACTOR: hàm trung tâm ôm mọi cách tính phí vận chuyển
@Service
public class OrderService {
    public long calculateShippingFee(Cart cart, String shippingType) {
        if ("STANDARD".equals(shippingType)) {
            return cart.total() >= 300_000 ? 0 : 30_000;
        } else if ("EXPRESS".equals(shippingType)) {
            return 60_000;
        } else if ("SAME_DAY".equals(shippingType)) {
            return cart.weightKg() > 5 ? 120_000 : 80_000;
        } else if ("STORE_PICKUP".equals(shippingType)) {
            return 0;
        }
        // Quý sau thêm SCHEDULED, BULKY... lại mở OrderService ra sửa!
        throw new IllegalArgumentException("Không hỗ trợ: " + shippingType);
    }
}
```

Ba vấn đề lặp lại ở mỗi đợt release:

- **Bán kính ảnh hưởng rộng**: hai lần thêm hình thức giao mới đã vô tình làm sai ngưỡng miễn phí 300.000 đồng của nhánh `STANDARD`, buộc QA phải regression test toàn bộ luồng đặt hàng.
- **Khó viết unit test cô lập**: muốn test công thức tính phí `SAME_DAY` (về sau còn phải tra bảng giá vùng từ DB), bạn phải dựng cả `OrderService` với hàng loạt dependency không liên quan.
- **Chuỗi magic string rải rác**: `"SAME_DAY"` lặp lại ở controller, service và job đối soát; gõ sai một ký tự chỉ nổ lỗi khi có đơn thật gọi trúng nhánh đó.

### 1.2 Bản chất và mô hình tư duy

**Strategy** là pattern đóng gói một **họ thuật toán thay thế được cho nhau** sau cùng một interface. Đối tượng sử dụng thuật toán (gọi là **context**, ở đây là `ShippingFeeService`) chỉ giữ tham chiếu tới interface, không hề biết bản cài đặt cụ thể (**concrete strategy**) nào đang chạy.

Trong công việc hàng ngày, hãy giữ một **mô hình tư duy hai tầng**: Strategy tách rời hai câu hỏi độc lập là **"làm thế nào"** (mỗi concrete strategy lo công thức của riêng nó) và **"chọn cách nào"** (tra bảng hoặc cấu hình ở ngoài context). Rất nhiều PR chỉ làm được vế đầu: tạo interface đẹp đẽ rồi vẫn viết một cục `if-else` chọn `new ExpressFeePolicy()` trong factory — như vậy vẫn vi phạm nguyên lý **Open/Closed** (mở để mở rộng bằng class mới, đóng với sửa đổi code cũ).

```text
  [ Context: ShippingFeeService ]
         |  tra cứu O(1) theo ShippingMethod (không còn if-else)
         v
  Map<ShippingMethod, ShippingFeePolicy>
         |
         +--> <<interface>> ShippingFeePolicy
                 ^              ^               ^
          StandardFee     ExpressFee      SameDayFee
          (@Component)    (@Component)    (@Component)
```

Trong hệ sinh thái Java/Spring, bạn gặp Strategy mỗi ngày: `Comparator` truyền vào `List.sort()`, `PasswordEncoder` trong Spring Security, hay `PlatformTransactionManager` (JDBC, JPA, JTA) đứng sau `@Transactional`.

## 2. Refactor khối `if-else` bằng Strategy và Spring DI

Mục này đi trọn vòng từ cơ chế Spring tự gom bean lúc khởi động, cách tách cả khâu chọn strategy bằng `enum`, tới cách viết unit test độc lập không cần Spring context.

### 2.1 Cách Spring gom strategy lúc khởi động và gọi lúc chạy

Khi mỗi cách tính phí là một `@Component` cài đặt chung `ShippingFeePolicy`, Spring container tự quét toàn bộ bean triển khai interface đó và inject dưới dạng `List<ShippingFeePolicy>` vào constructor của context. Context chỉ làm một việc duy nhất lúc khởi động: chuyển `List` thành `Map` bất biến theo **key nghiệp vụ** (`ShippingMethod` enum) và xác nhận không có hình thức nào bị thiếu cài đặt.

Sơ đồ dưới đây minh hoạ quá trình Spring nối dây khi ứng dụng bật lên:

```flow
title: Lúc khởi động: Spring gom strategy, service dựng bảng tra
actors: Spring container, StandardFeePolicy, ExpressFeePolicy, ShippingFeeService
Spring container -> StandardFeePolicy: tạo bean | Mỗi @Component tự khai báo method() của nó.
Spring container -> ExpressFeePolicy: tạo bean
Spring container -> ShippingFeeService: inject List<ShippingFeePolicy> | Tự động gom mọi cài đặt kể cả class mới.
ShippingFeeService -> ShippingFeeService: dựng Map<ShippingMethod, policy> | Trùng key -> fail ngay lúc startup.
ShippingFeeService -> ShippingFeeService: đối chiếu với EnumSet.allOf(...) | Thiếu cài đặt -> chặn deploy sớm.
note: PR thêm hình thức giao mới chỉ tạo 1 file @Component, không sửa ShippingFeeService
```

Khi request đặt hàng đi vào ở runtime, context không còn bất kỳ nhánh `if-else` nào mà chỉ tra bảng `O(1)` rồi uỷ quyền:

```flow
title: Lúc chạy: tra cứu O(1) và gọi đa hình qua interface
actors: CheckoutController, ShippingFeeService, Map theo key, ExpressFeePolicy
CheckoutController -> ShippingFeeService: feeFor(cart, EXPRESS) | Khách chọn giao hoả tốc.
ShippingFeeService -> Map theo key: get(EXPRESS) | Chọn strategy chỉ là một phép tra Map.
Map theo key --> ShippingFeeService: ExpressFeePolicy
ShippingFeeService -> ExpressFeePolicy: calculate(cart) | Context chỉ thấy interface chung.
ExpressFeePolicy --> ShippingFeeService: 60.000
ShippingFeeService --> CheckoutController: 60.000
```

### 2.2 Triển khai thực tế trong Java 21 / Spring Boot 3 và Unit Test

Định nghĩa `enum` làm key nghiệp vụ và interface `ShippingFeePolicy` để mỗi bản cài đặt tự khai báo key của mình. Cách này loại bỏ hoàn toàn chuỗi string rải rác:

```java
public enum ShippingMethod { STANDARD, EXPRESS, SAME_DAY, STORE_PICKUP }

public interface ShippingFeePolicy {
    ShippingMethod method();
    long calculate(Cart cart);
}

@Component
class StandardFeePolicy implements ShippingFeePolicy {
    @Override
    public ShippingMethod method() {
        return ShippingMethod.STANDARD;
    }

    @Override
    public long calculate(Cart cart) {
        return cart.total() >= 300_000 ? 0 : 30_000;
    }
}

@Component
class SameDayFeePolicy implements ShippingFeePolicy {
    @Override
    public ShippingMethod method() {
        return ShippingMethod.SAME_DAY;
    }

    @Override
    public long calculate(Cart cart) {
        return cart.weightKg() > 5 ? 120_000 : 80_000;
    }
}
```

Ở phía context, `ShippingFeeService` dùng `Collectors.toUnmodifiableMap` (tự ném `IllegalStateException` nếu hai class khai báo trùng key) và đối chiếu với `EnumSet.allOf(...)` để phát hiện thiếu cài đặt ngay lúc khởi động thay vì nổ `NullPointerException` trên production:

```java
@Service
public class ShippingFeeService {
    private final Map<ShippingMethod, ShippingFeePolicy> policies;

    public ShippingFeeService(List<ShippingFeePolicy> all) {
        this.policies = all.stream()
            .collect(Collectors.toUnmodifiableMap(ShippingFeePolicy::method, p -> p));

        EnumSet<ShippingMethod> missing = EnumSet.allOf(ShippingMethod.class);
        missing.removeAll(policies.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Thiếu ShippingFeePolicy cho: " + missing);
        }
    }

    public long feeFor(Cart cart, ShippingMethod method) {
        ShippingFeePolicy policy = policies.get(method);
        if (policy == null) {
            throw new UnsupportedShippingException("Không hỗ trợ phương thức: " + method);
        }
        return policy.calculate(cart);
    }
}
```

Kiểm tra `policy == null` vẫn giữ vai trò phòng thủ (ví dụ khi `method` truyền vào là `null`). Lợi ích kiểm thử thấy ngay: từng policy test thuần bằng `new SameDayFeePolicy()`, còn `ShippingFeeService` test được cả lỗi thiếu policy lẫn chọn đúng nhánh mà không cần bật `@SpringBootTest`:

```java
@Test
void failsFastWhenAnyShippingMethodHasNoPolicy() {
    List<ShippingFeePolicy> incomplete = List.of(new StandardFeePolicy());

    assertThatThrownBy(() -> new ShippingFeeService(incomplete))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("EXPRESS");
}

@Test
void sameDayChargesHigherRateAboveFiveKg() {
    SameDayFeePolicy policy = new SameDayFeePolicy();

    assertThat(policy.calculate(Cart.of(200_000, 6.0))).isEqualTo(120_000);
    assertThat(policy.calculate(Cart.of(200_000, 3.0))).isEqualTo(80_000);
}
```

## 3. Strategy trong Java 21 và các tình huống thực chiến nâng cao

Không phải bài toán chọn thuật toán nào cũng cần tạo cả loạt `@Component` hay khớp đúng một enum duy nhất. Mục này giải quyết bốn tình huống rất hay gặp khi mang Strategy vào dự án thật.

### 3.1 Khi nào Java 21 Lambda thay gọn luôn class Strategy

Từ Java 8 trở đi, mọi **functional interface** (interface có đúng một method trừu tượng như `Comparator`, `Predicate`, `Function`, `ToLongFunction`) chính là một Strategy thu gọn. Khi thuật toán chỉ là biểu thức ngắn, không cần inject dependency và không cần tên riêng trong log/metric, tạo 5 file class là thừa thãi — chỉ cần một `Map` chứa lambda:

```java
public enum ProductSort { PRICE_ASC, PRICE_DESC, RATING }

private static final Map<ProductSort, Comparator<Product>> SORTS = Map.of(
    ProductSort.PRICE_ASC,  Comparator.comparing(Product::price),
    ProductSort.PRICE_DESC, Comparator.comparing(Product::price).reversed(),
    ProductSort.RATING,     Comparator.comparing(Product::rating).reversed()
);

public List<Product> sortProducts(List<Product> products, ProductSort sort) {
    Comparator<Product> comparator = SORTS.getOrDefault(sort, SORTS.get(ProductSort.RATING));
    return products.stream().sorted(comparator).toList();
}
```

Ranh giới chọn giữa **lambda** và **class (`@Component`)** rất rõ ràng:

- **Dùng lambda** khi logic dài 1–5 dòng, thuần tính toán trên tham số đầu vào, không gọi DB/HTTP và không cần đọc cấu hình.
- **Dùng class (`@Component`)** khi strategy cần inject repository/client/config, đủ phức tạp để viết unit test riêng, hoặc cần một tên định danh ổn định để gắn tag log/metric khi điều tra sự cố.

### 3.2 Chọn strategy theo cấu hình / tenant lúc chạy

Khi ShopNow mở rộng sang nhiều quốc gia, mỗi thị trường lại có quy tắc làm tròn tiền khác nhau (Việt Nam làm tròn tới 1.000 đồng, Singapore tới 0,05 đô) và đội vận hành muốn đổi quy tắc trong DB mà không cần deploy lại code. Lúc này bạn đặt tên tường minh cho từng strategy và tra từ bảng cấu hình:

```java
public interface RoundingPolicy {
    String code();
    BigDecimal round(BigDecimal amount);
}

@Component
class RoundToThousand implements RoundingPolicy {
    @Override
    public String code() { return "round-1000"; }

    @Override
    public BigDecimal round(BigDecimal amount) {
        return amount.divide(BigDecimal.valueOf(1000), 0, RoundingMode.HALF_UP)
            .multiply(BigDecimal.valueOf(1000));
    }
}

@Service
public class PricingService {
    private final Map<String, RoundingPolicy> policiesByCode;
    private final CountrySettingsRepository settings;

    public PricingService(List<RoundingPolicy> all, CountrySettingsRepository settings) {
        this.policiesByCode = all.stream()
            .collect(Collectors.toUnmodifiableMap(RoundingPolicy::code, p -> p));
        this.settings = settings;
    }

    public BigDecimal finalPrice(BigDecimal raw, String countryCode) {
        String code = settings.roundingPolicyOf(countryCode);
        RoundingPolicy policy = policiesByCode.get(code);
        if (policy == null) {
            throw new IllegalStateException("Cấu hình làm tròn không hợp lệ: " + code);
        }
        return policy.round(raw);
    }
}
```

Ba lưu ý để tránh sự cố cấu hình trên production:

1. **Tự khai báo `code()` thay vì dùng tên bean mặc định**: đổi tên class `RoundToThousand` thành `VndRoundingPolicy` không làm gãy cấu hình `"round-1000"` đã lưu trong DB.
2. **Validate ngay lúc admin lưu cấu hình**: màn hình quản trị chỉ cho chọn trong `policiesByCode.keySet()`, không đợi tới lúc khách checkout mới ném lỗi.
3. **Ghi `policy.code()` vào audit/metric đơn hàng**: khi khách khiếu nại chênh lệch tiền, bạn tra được ngay đơn đó đã áp quy tắc làm tròn nào.

### 3.3 Khi điều kiện chọn phụ thuộc nhiều chiều (`supports` + `@Order`)

Phí giao hàng thực tế nhiều khi không chọn theo một `ShippingMethod` đơn lẻ mà theo tổ hợp vùng (nội thành/tỉnh), cân nặng và hạng thành viên. Dựng `Map` theo tổ hợp mọi chiều sẽ bùng nổ key. Cách xử lý phổ biến là để mỗi strategy tự khai báo `supports(ShippingRequest)` kết hợp `@Order` của Spring:

```java
public interface DynamicFeeRule {
    boolean supports(ShippingRequest req);
    long calculate(ShippingRequest req);
}

@Service
public class DynamicShippingFeeService {
    private final List<DynamicFeeRule> rules; // Spring tự sắp xếp theo @Order

    public DynamicShippingFeeService(List<DynamicFeeRule> rules) {
        this.rules = List.copyOf(rules);
    }

    public long feeFor(ShippingRequest req) {
        return rules.stream()
            .filter(r -> r.supports(req))
            .findFirst()
            .orElseThrow(() -> new IllegalStateException("Thiếu rule mặc định"))
            .calculate(req);
    }
}
```

Cách này pha trộn giữa Strategy và [Chain of Responsibility](chain-of-responsibility-pattern). Luôn đặt một rule mặc định có `@Order(Ordered.LOWEST_PRECEDENCE)` với `supports(...)` trả về `true`, và viết test cho các tổ hợp đầu vào quan trọng — vì một rule mới gắn ưu tiên cao nhưng điều kiện `supports` quá rộng có thể âm thầm "nuốt" mất các rule phía sau.

### 3.4 Giữ bean Strategy stateless khi tính toán cần trạng thái trung gian

Bean `@Component` trong Spring mặc định là **singleton** — một instance phục vụ hàng trăm request song song. Nếu một thuật toán giảm giá theo bậc cần biến đếm trung gian trong lúc duyệt giỏ hàng mà bạn khai báo nó làm field của class, race condition sẽ xảy ra ngay dưới tải:

```java
// TRƯỚC (LỖI RACE CONDITION): field mutable dùng chung giữa mọi request
@Component
class BrokenTieredDiscount implements DiscountPolicy {
    private int sameCategoryCount; // hai request ghi đè lẫn nhau!

    @Override
    public long discount(Cart cart) {
        sameCategoryCount = 0;
        for (CartLine line : cart.lines()) {
            // ... đếm và tính toán bằng sameCategoryCount
        }
        return sameCategoryCount >= 3 ? 50_000 : 0;
    }
}

// SAU (AN TOÀN): trạng thái trung gian nằm trong biến cục bộ hoặc object riêng cho mỗi lần gọi
@Component
class TieredDiscount implements DiscountPolicy {
    @Override
    public long discount(Cart cart) {
        return new TierCalculation(cart).run(); // mỗi request 1 instance trên stack/heap riêng
    }
}
```

Quy tắc bất di bất dịch: field của một bean Strategy chỉ được phép là `private final` chứa dependency (repository, client, config bất biến); mọi dữ liệu phát sinh theo từng request phải nằm ở biến cục bộ hoặc object tính toán mới tạo riêng cho lần gọi đó.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Đã tạo interface Strategy nhưng vẫn dùng `if-else` để chọn

- **Triệu chứng:** Code đã có `ShippingFeePolicy` và bốn class cài đặt, nhưng thêm hình thức giao mới vẫn phải mở `ShippingPolicyFactory` thêm nhánh `if (type == DRONE) return new DroneFeePolicy()`.
- **Nguyên nhân:** Chỉ tách được vế "làm thế nào" mà quên tách vế "chọn cách nào"; factory vẫn giữ hard-code danh sách concrete class.
- **Cách phát hiện:** Đếm số file phải sửa trong PR khi thêm một biến thể mới. Nếu phải sửa hơn 1 file logic (ngoài enum/config nếu có), thiết kế chưa đạt Open/Closed.
- **Cách sửa:** Để mỗi strategy tự khai báo key (`method()`/`code()`), inject `List<T>` vào context để dựng `Map` bất biến lúc khởi động.

### 4.2 Dùng tên bean mặc định làm key trong `Map<String, Strategy>`

- **Triệu chứng:** Refactor đổi tên class `ExpressFee` thành `ExpressFeePolicy` cho gọn, compile xanh, test lẻ xanh, nhưng lên staging mọi request gọi theo key `"expressFee"` nổ `NullPointerException`.
- **Nguyên nhân:** Spring inject `Map<String, ShippingFeePolicy>` lấy tên bean mặc định sinh từ tên class làm key; tên class Java bị gắn chặt vào hợp đồng dữ liệu ngoài DB/API.
- **Cách phát hiện:** Rà các constructor nhận `Map<String, SomeStrategy>` mà không có `@Component("tên-cố-định")` hoặc không tự dựng `Map` từ `code()`/`enum`.
- **Cách sửa:** Dùng `enum` làm key cho tập đóng, hoặc bắt buộc mỗi strategy khai báo method `code()` cố định độc lập với tên class, kèm bước kiểm tra lúc startup.

### 4.3 Strategy giữ trạng thái theo request trong field singleton

- **Triệu chứng:** Dưới tải cao, số tiền phí/giảm giá thỉnh thoảng lệch ngẫu nhiên rồi tự hết; chạy unit test tuần tự không bao giờ tái hiện được.
- **Nguyên nhân:** Lưu dữ liệu request (`cart`, biến đếm, cờ tạm) vào instance field không `final` của bean singleton.
- **Cách phát hiện:** Review PR thấy field không `final` trong `@Component`/`@Service`; hoặc chạy stress test đa luồng với `ExecutorService` trên cùng một instance strategy.
- **Cách sửa:** Đẩy toàn bộ dữ liệu theo request vào tham số method, biến cục bộ, hoặc khởi tạo object trợ giúp riêng cho mỗi lần chạy.

### 4.4 Áp dụng Strategy cho 2 nhánh ổn định hoặc nhồi logic nặng vào lambda

- **Triệu chứng:** Hai kiểu ngược nhau cùng gây đau: hoặc tạo 1 interface + 2 class + 1 factory chỉ để thay một câu `if (vip) ... else ...` suốt ba năm không đổi; hoặc nhét lambda 35 dòng có gọi DB vào `Map`, khi lỗi stack trace chỉ hiện `lambda$static$2`.
- **Nguyên nhân:** Áp dụng pattern theo phản xạ thay vì đo tần suất thay đổi; hoặc lạm dụng lambda cho logic có phụ thuộc.
- **Cách phát hiện:** Interface chỉ có 2 implementation không hề có commit thêm biến thể mới trong 1 năm; hoặc lambda vượt quá 5–7 dòng và bắt đầu bắt exception / gọi service ngoài.
- **Cách sửa:** Giữ `if`/`switch` cho 2–3 nhánh ngắn ổn định (chỉ tách khi xuất hiện biến thể thứ 3 hoặc nhánh cần test riêng); tách lambda dài/có dependency ra thành `@Component` có tên rõ ràng.

:::pitfall Quên xử lý trường hợp key không tồn tại
Tra `policies.get(method)` rồi gọi thẳng `.calculate(cart)` mà không kiểm tra `null` sẽ trả về lỗi 500 `NullPointerException` mơ hồ thay vì exception nghiệp vụ rõ ràng (400/422) hoặc chiến lược mặc định có chủ đích.
:::

## 5. Trade-off và khi nào không dùng

Strategy đổi lấy khả năng mở rộng độc lập và test cô lập bằng cách tăng số lượng file và thêm một lớp gián tiếp khi đọc luồng. Đừng nhầm nó với hai pattern láng giềng có cấu trúc gần giống là [Template Method](template-method-pattern) và [State](state-pattern):

| Tiêu chí | `if-else` / `switch` | Strategy | Template Method | State |
|---|---|---|---|---|
| Cơ chế | Rẽ nhánh trực tiếp | Composition qua interface | Kế thừa lớp cha `final` | Composition, state tự chuyển |
| Ai chọn cài đặt | Chính hàm hiện tại | Bên ngoài (client, cấu hình, Spring) | Lúc khởi tạo lớp con | Chính các state bên trong |
| Phần thay đổi | Vài dòng trong hàm | Toàn bộ thuật toán | Vài bước trong khung cố định | Hành vi theo vòng đời |
| Đổi lúc chạy | Không | Có | Không | Có (do state quyết định) |
| Hợp khi | 2–3 nhánh ngắn, ổn định | Nhiều biến thể và còn tăng | Chung quy trình, khác vài bước | Máy trạng thái có luật chuyển |

**Khi nào KHÔNG dùng Strategy:**

- Chỉ có 2–3 nhánh đơn giản, ít thay đổi và không cần đội khác tự cắm thêm biến thể: một câu `if` hoặc `switch` Java 21 dễ đọc hơn nhiều so với 4 file rời rạc.
- Các biến thể thực chất là **cùng một công thức chỉ khác tham số số học** (ví dụ ngưỡng freeship hay tỉ lệ % theo hạng thành viên): hãy đọc từ `@ConfigurationProperties` hoặc bảng cấu hình DB thay vì đẻ thêm class.

Cây quyết định nhanh trước khi refactor:

```text
Nhiều cách làm cùng một việc, sẽ còn thêm biến thể?
  |-- Chỉ khác con số / ngưỡng / tỉ lệ -> Config / DB
  |-- Biểu thức ngắn, không dependency -> Lambda trong Map
  |-- Có dependency, config, log/test  -> @Component + Map<Enum, T>
  +-- Chọn theo nhiều chiều            -> List<Rule> + supports()
Chung quy trình, chỉ khác vài bước?    -> Template Method / Callback
Hành vi đổi theo vòng đời, tự chuyển?  -> State pattern
Chỉ 2 nhánh ngắn, ổn định nhiều năm?   -> Giữ if / switch
```

## 6. Checklist khi Review PR

Khi review PR có đụng tới phân nhánh thuật toán hoặc Strategy trong Spring Boot, hãy kiểm nhanh 5 điểm sau:

- **PR có đang chêm nhánh `else if` / `case` thứ 3–4 vào cùng một service không?** Nếu nhánh mới bắt đầu dài hoặc cần dependency riêng, đây là thời điểm đẹp để tách Strategy.
- **Có còn `if-else` chọn concrete strategy ở factory/service không?** Kiểm tra xem thêm biến thể sau này có thực sự chỉ cần tạo 1 file `@Component` mới hay vẫn phải sửa bộ điều phối.
- **Key tra cứu có độc lập với tên class Java không?** Tránh `Map<String, T>` dùng bean name mặc định; ưu tiên `enum` kèm kiểm tra đủ (fail-fast) trong constructor lúc khởi động.
- **Bean strategy có hoàn toàn stateless không?** Mọi field trong `@Component` cài đặt Strategy phải là `final` và bất biến/thread-safe; không lưu biến tạm theo request ở cấp field.
- **Đã xử lý rõ trường hợp không tìm thấy key chưa?** Kiểm tra xem `policies.get(key)` trả `null` thì ném exception nghiệp vụ có ý nghĩa hay rơi về chiến lược mặc định an toàn.

## 7. Góc phỏng vấn

:::interview "Strategy pattern là gì? Thay khối if-else chọn cách tính phí vận chuyển bằng Strategy thế nào?"
**Trả lời mẫu:** Strategy đóng gói một họ thuật toán thay thế được cho nhau sau cùng một interface (`ShippingFeePolicy`), còn context (`ShippingFeeService`) chỉ giữ tham chiếu interface và không biết cài đặt cụ thể nào đang chạy. Để refactor triệt để khối `if-else` trong Spring Boot:

1. Định nghĩa `enum ShippingMethod` làm key nghiệp vụ và interface `ShippingFeePolicy` có `method()` + `calculate(Cart)`.
2. Tách từng nhánh `if` thành một `@Component` stateless cài đặt interface đó.
3. Context nhận `List<ShippingFeePolicy>` từ Spring DI, dựng `Map<ShippingMethod, ShippingFeePolicy>` bằng `Collectors.toUnmodifiableMap` (bắt trùng key lúc startup) và so với `EnumSet.allOf(...)` (bắt thiếu cài đặt lúc startup).
4. Trong `feeFor()`, tra `Map` thay cho `if-else`, xử lý rõ trường hợp key lạ, và viết unit test cô lập từng policy không cần khởi động Spring.

**Follow-up hay gặp:**
- *"Làm sao chọn strategy theo tenant hoặc cấu hình thay đổi được lúc chạy mà không quay lại `if-else`?"* → Cho mỗi strategy khai báo một mã `code()` ổn định (tách khỏi tên class), dựng `Map<String, T>` theo `code()`, đọc mã cấu hình của tenant từ DB/cache để tra `Map`, đồng thời validate mã hợp lệ ngay lúc lưu cấu hình ở màn hình admin.
- *"Strategy khác State thế nào khi cấu trúc class nhìn gần như giống hệt?"* → Khác ở **ý định và ai quyết định đổi**: Strategy do bên ngoài (client, cấu hình) chọn một thuật toán và các strategy không biết nhau; còn State để chính trạng thái nội tại tự quyết định chuyển sang trạng thái kế tiếp theo vòng đời (`NEW -> PAID -> SHIPPED`).

**Bị trừ điểm:** Tạo xong interface nhưng vẫn giữ khối `if-else` chọn `new XxxPolicy()` trong factory; quên xử lý trường hợp không tìm thấy strategy; hoặc nói lúc nào cũng nên thay mọi `if` bằng Strategy.
:::

:::interview "Strategy nên viết bằng lambda hay class? Khi nào strategy nên là bean Spring?"
**Trả lời mẫu:** Trong Java hiện đại, functional interface một method trừu tượng cho phép thay Strategy gọn bằng lambda. Chọn **lambda** khi thuật toán chỉ là biểu thức ngắn 1–5 dòng, không có dependency, không cần tên riêng trong log/metric (ví dụ `Map<ProductSort, Comparator<Product>>`). Chọn **class** khi thuật toán có phụ thuộc (repository, API client, config), đủ phức tạp để unit test độc lập, hoặc cần tên định danh rõ khi ghi log và đo metric. Trong ứng dụng Spring, class đó thường được đánh dấu `@Component` để container inject dependency và tự gom vào `List<T>` theo Open/Closed — và vì bean mặc định là singleton, strategy bắt buộc phải stateless.

**Follow-up hay gặp:**
- *"Lambda có được Spring inject dependency tự động không?"* → Bản thân biểu thức lambda không tự nhận `@Autowired`; nếu muốn dùng lambda có dependency, bạn phải khai báo `@Bean` trong `@Configuration` nhận dependency qua tham số method rồi capture vào lambda — nhưng khi đã cần dependency, viết một `@Component` có tên rõ ràng vẫn dễ đọc stack trace và dễ bảo trì hơn.
- *"Nếu thuật toán bắt buộc cần biến đếm tạm trong lúc tính thì làm sao để bean strategy không bị race condition?"* → Không bao giờ lưu biến tạm vào field của bean singleton; giữ chúng ở biến cục bộ trong method, hoặc để method strategy khởi tạo một object tính toán riêng (`new TierCalculation(cart).run()`) cho từng request.

**Bị trừ điểm:** Nhét lambda 30 dòng có gọi database vào `Map` làm mất tên trong stack trace và khó test; hoặc tạo 5 file class riêng chỉ để bọc vài dòng `Comparator`.
:::

## Key takeaways

- Strategy tách rời hai câu hỏi "làm thế nào" (mỗi implementation) và "chọn cách nào" (tra Map theo key nghiệp vụ), giúp thêm biến thể mới mà không sửa context.
- Trong Spring Boot, inject `List<T>` rồi dựng `Map<Enum, T>` bất biến lúc khởi động để bắt trùng key và thiếu cài đặt sớm thay vì lỗi trên production.
- Không dùng tên bean mặc định làm key vì đổi tên class sẽ làm gãy cấu hình; luôn dùng `enum` hoặc `code()` cố định do strategy tự khai báo.
- Biểu thức ngắn, không dependency thì dùng lambda Java 21; có dependency, cấu hình hoặc cần log/test riêng thì dùng `@Component` và giữ nó hoàn toàn stateless.
- Chỉ 2–3 nhánh ngắn ổn định hoặc chỉ khác tham số số học thì giữ `if`/`switch` hoặc cấu hình ngoài; đừng áp dụng Strategy máy móc.
