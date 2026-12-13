---
id: art-java-enums
slug: java-enums
title: "Enum trong Java: hằng số có kiểu, enum có hành vi, EnumSet và EnumMap"
summary: "Cách dùng Enum thực chiến trong Java 21/Spring Boot 3: máy trạng thái, hành vi từng constant, EnumSet/EnumMap, singleton an toàn, tránh thảm hoạ lưu ordinal() vào DB/JSON và checklist review PR."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 21
tags: [enum, enumset, enummap, switch, state-machine, jpa-enumerated]
updatedAt: 2026-12-12
relatedQuestions: [q-java-34, q-java-35]
relatedArticles: [java-oop-fundamentals, java-core-essentials]
---

Trạng thái đơn hàng, phương thức thanh toán hay vai trò người dùng tưởng là phần dễ nhất trong backend — cho tới ngày một lần deploy chèn thêm trạng thái mới làm toàn bộ đơn hàng cũ trong database đổi nghĩa, hoặc client gửi `"shipped"` chữ thường làm API nổ 500. Bài này giải thích bản chất **Enum** trong Java, cách gom dữ liệu/hành vi và máy trạng thái vào enum, tối ưu bằng **`EnumSet`/`EnumMap`**, và cách đưa enum qua biên giới **JSON/Database** an toàn không vỡ dữ liệu cũ.

*(Đã quen khai báo enum cơ bản? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 2–4 để xem máy trạng thái với khối `static`, `EnumSet`/`EnumMap`, lưu JPA/Jackson không vỡ khi rolling deploy và Checklist review PR.)*

## 1. Bài toán thực tế và bản chất của Enum

### 1.1 Nỗi đau khi dùng hằng số `int`/`String` và mặc định của JPA

Module đơn hàng **ShopNow** lúc đầu lưu trạng thái bằng hằng số `int` (và sau đó chuyển sang enum nhưng quên annotation JPA), dẫn tới đúng ba sự cố liên tiếp:

```java
// TRƯỚC KHI SỬA: không an toàn kiểu, logic chuyển trạng thái rải rác và bẫy ORDINAL
public static final int PENDING = 0;
public static final int PAID = 1;
public static final int SHIPPED = 2;

orderService.updateStatus(orderId, discountPercent); // truyền nhầm int -> compiler vẫn xanh!

// Quên @Enumerated(EnumType.STRING) -> JPA lưu 0, 1, 2 (ordinal) xuống DB!
// Chèn PACKING vào giữa PAID và SHIPPED -> mọi đơn SHIPPED cũ biến thành PACKING!
@Entity
public class Order {
    @Id
    private Long id;
    private OrderStatus status; // SAI: mặc định EnumType.ORDINAL!
}
```

Song song đó, luật *"trạng thái nào được chuyển sang trạng thái nào"* nằm rải rác trong 6 service khác nhau bằng các chuỗi `if`, khiến mỗi lần thêm trạng thái mới là sót một chỗ và đơn đã huỷ vẫn bị giao đi.

### 1.2 Bản chất: Enum là class có tập object cố định

**Enum** (kiểu liệt kê) trong Java không chỉ là danh sách hằng số cho dễ đọc — nó là một **class có đúng một tập object cố định** được tạo sẵn lúc nạp class:

```text
enum OrderStatus                  Bộ nhớ Heap
+----------------------+
| PENDING -------------+------> [OrderStatus "PENDING", ordinal=0]
| PAID    -------------+------> [OrderStatus "PAID",    ordinal=1]
| SHIPPED -------------+------> [OrderStatus "SHIPPED", ordinal=2]
| field, constructor,  |        Mỗi constant: đúng 1 object duy nhất
| method như class     |        cho cả JVM (mỗi ClassLoader)
+----------------------+
```

Khi bạn viết `enum OrderStatus { PENDING, PAID }`, `javac` sinh một `public final class OrderStatus extends java.lang.Enum<OrderStatus>` với constructor `private`, các field `public static final` cho từng constant, mảng ẩn `$VALUES`, và hai method `values()` (luôn trả `$VALUES.clone()` — **một mảng mới mỗi lần gọi**) cùng `valueOf(String)`.

Các điểm cốt lõi rút ra trực tiếp từ cơ chế này:
- **An toàn đa luồng mặc định lúc khởi tạo:** JVM đảm bảo khối khởi tạo static chỉ chạy đúng một lần; mọi chỗ gọi `OrderStatus.PAID` nhận cùng một tham chiếu nên so sánh bằng **`==`** vừa đúng vừa an toàn với `null`.
- **Không thể `new` hay `extends`:** Java cấm kế thừa class khác từ enum (vì đã kế thừa `java.lang.Enum`), nhưng enum **implement được interface**.
- **Thứ tự khởi tạo cực kỳ quan trọng:** constructor chạy lần lượt cho từng constant **trước khi** khối `static` chạy xong. Do đó constructor không được đọc field `static` không phải hằng số biên dịch (lỗi *"illegal reference to static field from initializer"*) và không được tham chiếu constant khai báo phía sau (sẽ nhận `null`).

| Method có sẵn từ `java.lang.Enum` | Hành vi | Lưu ý thực chiến |
|---|---|---|
| `name()` | Trả đúng tên khai báo (`"PAID"`) | `final`, không override được |
| `toString()` | Mặc định trả `name()` | Override được để hiển thị thân thiện |
| `ordinal()` | Vị trí khai báo từ `0` | `final`, đổi khi chèn/đổi chỗ — **cấm lưu ra ngoài JVM** |
| `equals()` / `hashCode()` | So sánh theo identity | `final` (`==` đủ dùng và nhanh hơn) |
| `compareTo()` | So sánh theo `ordinal()` | Đổi thứ tự khai báo sẽ đổi thứ tự sắp xếp |
| `getDeclaringClass()` | Trả class enum gốc | Dùng thay `getClass()` khi constant có thân riêng |

## 2. Gắn dữ liệu, hành vi và máy trạng thái vào Enum

### 2.1 Máy trạng thái đơn hàng gom về `OrderStatus`

Thay vì 6 chuỗi `if` rải rác, gom toàn bộ đồ thị chuyển trạng thái vào chính `OrderStatus`. Lưu ý dùng khối **`static { ... }`** đặt sau danh sách constant (lúc mọi constant đã khởi tạo xong) và dùng **`EnumMap`/`EnumSet`**:

```java
public enum OrderStatus {
    PENDING, PAID, PACKING, SHIPPED, DELIVERED, CANCELLED;

    private static final Map<OrderStatus, Set<OrderStatus>> NEXT = new EnumMap<>(OrderStatus.class);

    static { // chạy SAU khi mọi constant đã tồn tại -> không bị lỗi tham chiếu null
        NEXT.put(PENDING, EnumSet.of(PAID, CANCELLED));
        NEXT.put(PAID, EnumSet.of(PACKING, CANCELLED));
        NEXT.put(PACKING, EnumSet.of(SHIPPED));
        NEXT.put(SHIPPED, EnumSet.of(DELIVERED));
        NEXT.put(DELIVERED, EnumSet.noneOf(OrderStatus.class));
        NEXT.put(CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    public boolean canTransitionTo(OrderStatus target) {
        return NEXT.get(this).contains(target);
    }

    public boolean isFinal() {
        return NEXT.get(this).isEmpty();
    }
}
```

Khi quy tắc cần thêm điều kiện nghiệp vụ động (như *"chỉ huỷ được trong 30 phút sau khi đặt"*), giữ cấu trúc chuyển trạng thái trong enum và đặt điều kiện thời gian/quyền ở tầng service. Kiểm chứng máy trạng thái bằng JUnit duyệt `OrderStatus.values()` — nếu sau này ai thêm `RETURNED` mà quên khai báo trong `NEXT`, test nổ ngay lúc build:

```java
@Test
void finalStatesHaveNoExitAndNoStateReturnsToPending() {
    for (OrderStatus from : OrderStatus.values()) {
        assertThat(from.canTransitionTo(OrderStatus.PENDING)).isFalse();
        if (from.isFinal()) {
            for (OrderStatus to : OrderStatus.values()) {
                assertThat(from.canTransitionTo(to)).isFalse();
            }
        }
    }
}
```

### 2.2 Dữ liệu bất biến, hành vi riêng từng constant và exhaustive `switch`

Mọi field trong enum bắt buộc phải là **`private final`** vì constant dùng chung toàn JVM. Khi mỗi giá trị có cách tính phí riêng (số liệu minh hoạ: COD 15.000đ, thẻ 1,1% tối thiểu 2.000đ, ví miễn phí đơn từ 200.000đ), khai báo method `abstract` để compiler ép mọi constant mới thêm phải cài đặt:

```java
public enum PaymentMethod {
    COD("Thanh toán khi nhận hàng") {
        @Override
        public long feeVnd(long totalVnd) { return 15_000; }
    },
    CARD("Thẻ ngân hàng") {
        @Override
        public long feeVnd(long totalVnd) { return Math.max(Math.round(totalVnd * 0.011), 2_000); }
    },
    E_WALLET("Ví điện tử") {
        @Override
        public long feeVnd(long totalVnd) { return totalVnd >= 200_000 ? 0 : 3_000; }
    };

    private final String label;
    PaymentMethod(String label) { this.label = label; }
    public String label() { return label; }
    public abstract long feeVnd(long totalVnd);
}
```

**Chi tiết nội bộ dễ dính bug:** constant có thân riêng (**constant-specific body**) thực chất là một **lớp con ẩn danh** (`PaymentMethod$1`, `PaymentMethod$2`), nên `CARD.getClass()` trả về `PaymentMethod$1` chứ không phải `PaymentMethod`. Khi cần lấy kiểu enum thật (lúc serialize hoặc tra map theo `Class`), hãy gọi `CARD.getDeclaringClass()`.

**Khi nào dùng `switch` expression thay vì method `abstract`?** Nếu hành vi thuộc về một **tầng khác** (ví dụ ghi chú của đội giao vận, không nên nhét vào enum thanh toán), dùng **`switch` expression** (Java 14+) và **tuyệt đối bỏ `default`** để compiler kiểm tra đủ mọi constant (**exhaustive switch**):

```java
static String shippingNote(PaymentMethod method) {
    return switch (method) { // thêm BNPL mà quên nhánh này -> lỗi biên dịch ngay!
        case COD      -> "Chuẩn bị tiền mặt khi nhận hàng";
        case CARD     -> "Đã thanh toán qua thẻ";
        case E_WALLET -> "Đã thanh toán qua ví điện tử";
    };
}
```

## 3. `EnumSet`, `EnumMap` và Singleton bằng Enum

### 3.1 `EnumSet` và `EnumMap` bên trong hoạt động thế nào

Vì tập constant cố định với `ordinal()` liên tục từ `0`, Java cung cấp hai collection tận dụng `ordinal()` **hoàn toàn trong bộ nhớ** (đổi thứ tự khai báo không hỏng dữ liệu gì):

```text
OrderStatus: PENDING(0) PAID(1) PACKING(2) SHIPPED(3) DELIVERED(4)
EnumSet.of(PAID, SHIPPED) -> 1 long: ...0 1 0 1 0 (bit 1 và bit 3)
contains(SHIPPED)         -> phép AND bit 3 -> O(1), không tạo node
```

- **`EnumSet`:** nếu enum có ≤ 64 constant sẽ dùng `RegularEnumSet` lưu gọn trong **đúng 1 biến `long`**; trên 64 constant dùng `JumboEnumSet` (`long[]`). Nhanh, gọn hơn `HashSet` rất nhiều, thay thế hoàn toàn bitmask `int` (`perms & 0x04`).
- **`EnumMap`:** lưu value trong một **mảng** đánh chỉ số trực tiếp theo `k.ordinal()`, không băm, không va chạm.

| Đặc điểm | `HashSet` / `HashMap` | `EnumSet` / `EnumMap` |
|---|---|---|
| Cấu trúc nội bộ | Bảng băm + node | Dãy bit (`long`/`long[]`) / mảng theo `ordinal` |
| Thứ tự duyệt | Ngẫu nhiên | **Đúng thứ tự khai báo enum** |
| Chấp nhận `null` | Có | **Không** (ném `NullPointerException`) |
| Thread-safe | Không | Không (bọc đồng bộ nếu sửa đa luồng) |

Áp dụng thực tế cho phân quyền vai trò (dùng `Set.copyOf` hoặc `Collections.unmodifiableSet` để không ai gọi `.add()` làm đổi quyền toàn JVM) và thống kê dashboard giữ đúng thứ tự luồng đơn hàng:

```java
enum Permission { VIEW_ORDER, EDIT_ORDER, REFUND, MANAGE_PRODUCT, VIEW_REPORT }

enum Role {
    SUPPORT(EnumSet.of(Permission.VIEW_ORDER, Permission.REFUND)),
    ADMIN(EnumSet.allOf(Permission.class));

    private final Set<Permission> permissions;

    Role(EnumSet<Permission> permissions) {
        this.permissions = Collections.unmodifiableSet(permissions); // giữ tốc độ bit và cấm sửa
    }

    public boolean can(Permission p) { return permissions.contains(p); }
}

// Đếm đơn theo trạng thái, kết quả tự sắp đúng thứ tự PENDING -> CANCELLED
Map<OrderStatus, Long> countByStatus(List<Order> orders) {
    return orders.stream().collect(Collectors.groupingBy(
        Order::getStatus,
        () -> new EnumMap<>(OrderStatus.class),
        Collectors.counting()
    ));
}
```

### 3.2 Vì sao Enum một phần tử là Singleton an toàn nhất

Singleton viết bằng class thường (`private` constructor + field `static`) có hai lỗ hổng: **Reflection** phá được qua `setAccessible(true)` và **Java Serialization** tạo object mới khi deserialize nếu quên `readResolve()`. Enum một phần tử vá cả ba vấn đề ở tầng JVM:
1. **Đa luồng:** constant tạo trong khởi tạo static, JVM đảm bảo chạy đúng 1 lần.
2. **Reflection:** `Constructor.newInstance` chặn thẳng với `IllegalArgumentException: Cannot reflectively create enum objects`.
3. **Serialization:** JVM chỉ ghi `name()` và lúc đọc gọi `valueOf()` lấy lại đúng instance có sẵn.

**Giới hạn thực tế:** enum không `extends` được class khác; và trong **Spring Boot**, bean mặc định đã là singleton do container quản lý (dễ inject & mock), nên singleton enum chỉ phù hợp cho thư viện thuần Java hoặc CLI ngoài Spring.

## 4. Enum qua biên giới JSON và Database

Bên trong JVM, enum an toàn tuyệt đối; rủi ro luôn nằm ở **hai đầu chuyển đổi** ra JSON và database. Sơ đồ sau theo dõi một request đổi trạng thái đơn hàng kèm nhánh lỗi khi client gửi sai hoa thường:

```flow
title: Enum OrderStatus đi từ JSON tới database
actors: Client, Jackson, OrderService, Database
Client -> Jackson: PATCH /orders/42 {"status":"SHIPPED"} | Trên đường truyền, enum chỉ là chuỗi JSON.
Jackson -> Jackson: OrderStatus.valueOf("SHIPPED") | Mặc định Jackson tra theo name(), phân biệt hoa thường.
Jackson -> OrderService: changeStatus(42, SHIPPED) | Vào JVM là object enum an toàn kiểu.
OrderService -> OrderService: current.canTransitionTo(SHIPPED) | Kiểm tra máy trạng thái ngay trong enum.
OrderService -> Database: UPDATE orders SET status = 'SHIPPED' | Với @Enumerated(EnumType.STRING), JPA ghi name().
Database --> OrderService: 1 row updated
OrderService --> Client: 200 OK
note: Nhánh lỗi: client gửi "shipped" (chữ thường) hoặc mã chưa hỗ trợ
Client -> Jackson: PATCH /orders/42 {"status":"shipped"}
Jackson -x Client: 400 Bad Request (InvalidFormatException) | valueOf không khớp; Spring chuyển thành 400.
```

Mỗi thư viện có mặc định riêng — trong đó **JPA là cái bẫy nặng nhất**:

| Thư viện | Mặc định | Rủi ro khi thay đổi enum |
|---|---|---|
| **JPA `@Enumerated`** | **`EnumType.ORDINAL`** (số `0, 1, 2...`) | Chèn hoặc đổi thứ tự constant làm **hỏng toàn bộ dữ liệu cũ** |
| **Jackson (JSON)** | `name()` | Đổi tên constant làm vỡ hợp đồng API với client |
| **Java Serialization** | `name()` | Đổi tên constant không đọc lại được dữ liệu đã lưu |

**Cách lưu DB an toàn:** chọn 1 trong 2 phương án thay vì mặc định `ORDINAL`:
1. **Lưu tên (`EnumType.STRING`)** cho đa số trường hợp — chèn thêm constant thoải mái, chỉ cần nhớ không đổi tên constant cũ nếu không chạy migration.
2. **Mã ổn định tự đặt + `AttributeConverter`** khi muốn cột ngắn gọn và tự do đổi tên constant trong Java mà không ảnh hưởng DB:

```java
// Cách 1: mặc định nên dùng cho đa số bảng
@Enumerated(EnumType.STRING)
@Column(name = "status", length = 20, nullable = false)
private OrderStatus status;

// Cách 2: mã ổn định tự đặt với JPA AttributeConverter
public enum RefundReason {
    DAMAGED("DMG"), WRONG_ITEM("WRG"), LATE_DELIVERY("LTE");

    private static final Map<String, RefundReason> BY_CODE = Arrays.stream(values())
        .collect(Collectors.toUnmodifiableMap(RefundReason::code, Function.identity()));

    private final String code;
    RefundReason(String code) { this.code = code; }
    public String code() { return code; }

    public static Optional<RefundReason> fromCode(String code) {
        return Optional.ofNullable(BY_CODE.get(code)); // tra O(1), không clone mảng values()
    }
}

@Converter(autoApply = true)
class RefundReasonConverter implements AttributeConverter<RefundReason, String> {
    @Override
    public String convertToDatabaseColumn(RefundReason r) { return r == null ? null : r.code(); }

    @Override
    public RefundReason convertToEntityAttribute(String c) {
        if (c == null) return null;
        return RefundReason.fromCode(c)
            .orElseThrow(() -> new IllegalArgumentException("Mã lý do không hợp lệ: " + c));
    }
}
```

**Migrate bảng cũ từ `ORDINAL` sang `STRING`:** bắt buộc ánh xạ theo **thứ tự khai báo cũ** rồi đối chiếu không có dòng `NULL` trước khi đổi cột:

```sql
ALTER TABLE orders ADD COLUMN status_text VARCHAR(20);
UPDATE orders SET status_text = CASE status
    WHEN 0 THEN 'PENDING'   WHEN 1 THEN 'PAID'      WHEN 2 THEN 'SHIPPED'
    WHEN 3 THEN 'DELIVERED' WHEN 4 THEN 'CANCELLED' END;
```

**An toàn khi nhận JSON từ hệ thống khác (webhook, Kafka consumer trong rolling deploy):** với đầu vào từ client UI, trả 400 là đúng; nhưng khi đọc event từ service khác có thể đã deploy constant mới trước, hãy khai báo fallback `@JsonEnumDefaultValue`:

```java
public enum PartnerOrderState {
    CREATED, CONFIRMED, CANCELLED,
    @JsonEnumDefaultValue UNKNOWN // nhận giá trị lạ mà không làm sập consumer
}
```

```yaml
spring:
  jackson:
    deserialization:
      read-unknown-enum-values-using-default-value: true
```

Nếu muốn tên JSON độc lập với tên constant trong code (ví dụ `"e-wallet"` thay vì `"E_WALLET"`), gắn `@JsonProperty("e-wallet")` hoặc `@JsonValue`.

## 5. Bẫy thường gặp và over-engineering

### 5.1 Lưu `ordinal()` xuống database do quên `@Enumerated(EnumType.STRING)`

- **Triệu chứng:** Sau một lần deploy thêm trạng thái mới vào giữa enum, toàn bộ đơn hàng cũ bỗng hiển thị sai trạng thái dù không có script nào đụng vào DB.
- **Nguyên nhân:** Quên gắn `@Enumerated(EnumType.STRING)` nên JPA dùng mặc định `EnumType.ORDINAL`, lưu số `0, 1, 2...` bị dịch vị trí khi chèn constant.
- **Cách phát hiện:** Kiểm tra kiểu cột DB là `INTEGER`/`SMALLINT` thay vì `VARCHAR`, hoặc viết test ArchUnit bắt mọi field enum trong `@Entity` thiếu `@Enumerated(EnumType.STRING)` / converter.
- **Cách sửa:** Chuyển sang `EnumType.STRING` hoặc `AttributeConverter` kèm migration SQL theo thứ tự cũ.

### 5.2 Gọi `Enum.valueOf(input)` trực tiếp trên dữ liệu không tin cậy

- **Triệu chứng:** API văng HTTP 500 khi client gửi `?status=paid`, `" PAID"` hoặc chuỗi rỗng/`null`.
- **Nguyên nhân:** `valueOf()` khớp từng ký tự phân biệt hoa thường, sai ném `IllegalArgumentException`, truyền `null` ném `NullPointerException`.
- **Cách phát hiện:** Log production xuất hiện `No enum constant` hoặc `Name is null`.
- **Cách sửa:** Dùng method tra cứu riêng qua `Map` tĩnh trả `Optional` (trả 400 rõ ràng), hoặc khai báo `@RequestParam OrderStatus status` để Spring MVC tự bind và trả 400.

### 5.3 Khai báo field mutable (có setter) trong Enum

- **Triệu chứng:** Đột nhiên mọi request đều bị áp mức phí 0 đồng sau khi một luồng khuyến mãi chạy qua; restart pod thì hết.
- **Nguyên nhân:** Constant enum là singleton toàn JVM; gọi `CARD.setFeeRate(0)` biến enum thành biến toàn cục có thể sửa, vừa làm lệch dữ liệu mọi user vừa gây race condition.
- **Cách phát hiện:** Bật quy tắc SonarQube cảnh báo field không `final` trong enum; rà các `EnumSet`/`List` trả trực tiếp ra ngoài mà chưa bọc bất biến.
- **Cách sửa:** Khoá mọi field là `private final` kiểu bất biến; thông số thay đổi theo chiến dịch đưa ra cấu hình hoặc database.

### 5.4 Rolling deploy thêm constant và gọi `values()` trong vòng lặp nóng

- **Triệu chứng:** Service A thêm trạng thái `RETURNED` và gửi Kafka khiến service B chưa kịp deploy nổ lỗi deserialize hàng loạt đẩy message vào DLQ; hoặc một hàm tra cứu gọi `values()` mỗi request tạo hàng triệu mảng rác.
- **Nguyên nhân:** Service đọc chưa biết constant mới; còn `values()` luôn gọi `$VALUES.clone()` tạo mảng mới ở mỗi lần gọi.
- **Cách phát hiện:** Tỉ lệ lỗi deserialize tăng vọt ngay sau deploy của bên gửi; allocation profile báo nhiều mảng `Enum[]`.
- **Cách sửa:** Deploy **bên đọc trước (có `@JsonEnumDefaultValue UNKNOWN`), bên gửi sau**; và dựng sẵn `Map`/`List.of(values())` trong khối `static` thay vì gọi `values()` trong đường nóng.

:::pitfall Cấm thêm nhánh `default` vào `switch` expression trên Enum do bạn sở hữu
Viết `default -> 0` cho "chắc ăn" sẽ tắt hoàn toàn khả năng kiểm tra đủ nhánh (exhaustive check) của compiler. Lần sau thêm `BNPL`, code vẫn biên dịch xanh rồi âm thầm tính sai vào nhánh `default`. Hãy bỏ `default` để compiler buộc bạn xử lý đủ mọi constant.
:::

## 6. Trade-off và khi nào không dùng

**Chọn cấu trúc biểu diễn tập giá trị trong Java:**

| Tiêu chí | Hằng số `int`/`String` | **Enum** | `sealed interface` + `record` |
|---|---|---|---|
| Kiểm tra kiểu lúc biên dịch | Không | Có | Có |
| Mỗi instance mang data khác nhau lúc chạy | Không | Không (cố định mỗi constant) | **Có** (vd `Declined(reason, retryable)`) |
| Exhaustive `switch` (Java 21) | Không | Có | Có |
| Phù hợp khi | Mã ngoài không kiểm soát | **Tập giá trị cố định, không cần data riêng từng instance** | Tập loại cố định nhưng mỗi kết quả mang payload riêng |

**Chọn cách lưu Enum ra ngoài JVM:**

| Cách lưu | Ưu điểm | Đánh đổi | Khi nào chọn |
|---|---|---|---|
| `ordinal()` | Cột nhỏ | Đổi thứ tự là hỏng dữ liệu | **Không dùng** (chỉ dùng nội bộ trong RAM như `EnumSet`/`EnumMap`) |
| `name()` (`EnumType.STRING`) | Dễ đọc khi query SQL | Đổi tên constant cần migration | **Mặc định** cho đa số dự án |
| Mã ổn định (`AttributeConverter`) | Tự do đổi tên constant Java, cột ngắn | Thêm converter + map tra cứu | Hợp đồng dài hạn chia sẻ nhiều hệ thống |
| Enum gốc của DB (`CREATE TYPE`) | DB tự chặn giá trị sai | Thêm giá trị cần `ALTER TYPE` | Đội kiểm soát schema cực chặt |

**Khi nào KHÔNG nên dùng Enum:**
- Danh mục do admin/vận hành tự thêm lúc chạy (danh mục sản phẩm, tỉnh thành): phải dùng **bảng trong database**, đừng ép deploy lại code chỉ để thêm một mục.
- Mã lỗi từ đối tác thứ ba thay đổi bất kỳ lúc nào: giữ `String` (hoặc ánh xạ sang enum có `UNKNOWN`).
- Danh sách rất lớn hàng nghìn mã: enum là code, không phải dữ liệu.

```text
Tập giá trị do ai quản lý?
├─ Vận hành / người dùng thêm lúc chạy  -> Bảng trong database
├─ Đối tác ngoài (có thể thêm mã bất ngờ)-> String hoặc Enum + UNKNOWN
└─ Chính codebase của bạn
   ├─ Mỗi trường hợp cần payload riêng   -> sealed interface + record
   └─ Tập hằng cố định                   -> Enum
        └─ Lưu ra DB / JSON? -> name() hoặc mã ổn định, CẤM ordinal()
```

## 7. Checklist khi Review PR

- **Mọi field enum trong JPA `@Entity` đã có `@Enumerated(EnumType.STRING)` hoặc `AttributeConverter` chưa?** Từ chối ngay mọi field enum để mặc định `ORDINAL`.
- **Mọi field bên trong class `enum` có phải là `private final` và kiểu bất biến không?** Nếu trả ra collection, đã bọc `Collections.unmodifiableSet` / `Set.copyOf` chưa?
- **Có chỗ nào gọi thẳng `MyEnum.valueOf(userInput)` từ request/message không?** Yêu cầu đổi sang method tra cứu `Map` tĩnh trả `Optional` hoặc xử lý 400 rõ ràng.
- **`switch` expression trên enum nội bộ có đang có nhánh `default` thừa làm tắt kiểm tra compiler không?** Yêu cầu xoá `default`.
- **Với `Map`/`Set` có key là enum, PR có đang dùng `HashMap`/`HashSet` thay cho `EnumMap`/`EnumSet` không?** Và nếu thêm constant vào enum đi qua Kafka/API, đã có kế hoạch deploy consumer trước hoặc `@JsonEnumDefaultValue` chưa?

## 8. Góc phỏng vấn

:::interview "Enum trong Java khác hằng số `int`/`String` ở đâu? Vì sao không nên lưu `ordinal()` vào database?"
1. **An toàn kiểu lúc biên dịch:** Enum là một class riêng có tập object cố định (`final class extends java.lang.Enum`, constructor `private`, các constant `public static final` tạo trong khối static an toàn đa luồng). Bạn không thể truyền nhầm một `int` hay gõ sai chuỗi `"PAYED"` mà compiler không bắt.
2. **Đầy đủ sức mạnh của class:** Enum chứa được field `final`, method, implement interface, hỗ trợ `switch` expression kiểm tra đủ nhánh khi bỏ `default`, và so sánh bằng `==` an toàn với `null`.
3. **Bẫy `ordinal()`:** `ordinal()` là số thứ tự khai báo (`0, 1, 2...`), sẽ dịch chuyển ngay khi ai đó chèn hay đổi vị trí constant, làm dữ liệu cũ trong DB đổi nghĩa. **JPA mặc định là `EnumType.ORDINAL`**, nên bắt buộc khai báo `@Enumerated(EnumType.STRING)` hoặc dùng `AttributeConverter` với mã ổn định tự đặt.

**Follow-up hay gặp:**
- *"Đổi cột enum từ `ORDINAL` sang `STRING` trên bảng đang có dữ liệu production làm thế nào?"* → Thêm cột mới `VARCHAR`, chạy `UPDATE ... CASE status WHEN 0 THEN ...` theo **đúng thứ tự khai báo cũ**, kiểm tra không còn dòng `NULL`, deploy code đọc/ghi sang cột mới rồi mới dọn cột số cũ (với bảng lớn cần migration không downtime theo đợt).
- *"`valueOf()` nhận input từ client có bẫy gì? Vì sao không thêm `default` vào `switch` trên enum?"* → `valueOf()` phân biệt hoa thường (sai ném `IllegalArgumentException`, `null` ném `NullPointerException`), nên phải tra qua `Map` tĩnh trả `Optional`. Còn thêm `default` sẽ tắt tính năng exhaustive check của compiler, khiến khi thêm constant mới code vẫn build xanh nhưng chạy sai âm thầm.

**Bị trừ điểm:** nói "enum chỉ là tập hằng số cho dễ đọc", hoặc không biết JPA mặc định lưu `ORDINAL`.
:::

:::interview "`EnumSet`/`EnumMap` bên trong hoạt động ra sao? Vì sao Enum là cách viết Singleton tốt nhất?"
- **`EnumSet`** lưu tập hợp dưới dạng **bit vector** theo `ordinal()` (`RegularEnumSet` dùng 1 biến `long` cho ≤ 64 constant; `JumboEnumSet` dùng `long[]`), các phép `contains`/`add` là phép toán bit O(1). **`EnumMap`** lưu value trong một mảng đánh chỉ số trực tiếp theo `ordinal()`. Cả hai duyệt đúng thứ tự khai báo, không cho `null`, không thread-safe; việc dùng `ordinal()` ở đây an toàn vì chỉ tồn tại trong RAM.
- **Singleton bằng Enum** chặn được cả 3 vấn đề của singleton viết bằng class thường: *(1) đa luồng* (JVM đảm bảo khởi tạo static chạy 1 lần), *(2) Reflection* (`Constructor.newInstance` từ chối tạo enum bằng `IllegalArgumentException`), và *(3) Serialization* (ghi theo tên, đọc lại qua `valueOf()` trả đúng instance cũ).
- **Giới hạn:** không `extends` được class khác; trong ứng dụng Spring nên dùng bean singleton của container để dễ DI và mock test.

**Follow-up hay gặp:**
- *"Vì sao không truyền constant khai báo sau vào constructor của constant khai báo trước, và giải quyết thế nào?"* → Vì constructor từng constant chạy theo thứ tự khai báo **trước khi** khối static chạy xong nên constant phía sau chưa được tạo (bị `null` hoặc lỗi biên dịch *"illegal reference to static field"*). Giải pháp là dựng bảng tra cứu (như máy trạng thái `EnumMap`) trong khối `static { ... }` đặt sau danh sách constant.
- *"Constant có thân riêng (override method `abstract`) có bẫy gì với `getClass()`?"* → Compiler sinh lớp con ẩn danh (`PaymentMethod$1`), nên `CARD.getClass()` không bằng `PaymentMethod.class`; hãy dùng `getDeclaringClass()`.

**Bị trừ điểm:** chỉ trích dẫn "Effective Java khuyên dùng enum làm singleton" mà không giải thích cơ chế chặn reflection/serialization, hoặc không biết cấu trúc bit vector của `EnumSet`.
:::

## Key takeaways

- Enum là class có tập object cố định, khởi tạo static an toàn đa luồng; so sánh constant bằng `==` vừa đúng vừa an toàn với `null`.
- Gắn dữ liệu (`private final`) và hành vi (`abstract` method hoặc `switch` bỏ `default`) vào enum để compiler tự bắt chỗ thiếu khi thêm giá trị mới.
- Cấm lưu `ordinal()` ra ngoài JVM; JPA mặc định `ORDINAL` nên luôn ghi `@Enumerated(EnumType.STRING)` hoặc dùng `AttributeConverter` với mã ổn định.
- Đọc enum từ nguồn ngoài phải tránh `valueOf()` trần; dùng `Map` tĩnh trả `Optional` và `@JsonEnumDefaultValue UNKNOWN` cho rolling deploy.
- Dùng `EnumSet` (dãy bit) và `EnumMap` (mảng theo `ordinal`) khi làm việc với enum; enum 1 phần tử là singleton chống reflection và serialization.
