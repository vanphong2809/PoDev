---
id: art-java-types-and-values
slug: java-types-and-values
title: "Kiểu dữ liệu trong Java: nguyên thuỷ, tham chiếu, wrapper và pass-by-value"
summary: "Tránh lỗi tràn số int, sai số double với tiền, NPE do unboxing null và bẫy cache Integer -128..127; hiểu rõ Stack vs Heap, cơ chế pass-by-value, BigDecimal, ID 64-bit qua JSON và checklist review PR."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [primitive, reference, wrapper, autoboxing, bigdecimal, pass-by-value]
updatedAt: 2026-12-12
relatedQuestions: [q-java-11, q-java-27]
relatedArticles: [java-platform-basics, java-oop-fundamentals, java-date-time, java-io-files]
---

Những bug tốn tiền thật trên backend Java thường không đến từ thuật toán phức tạp, mà đến từ đúng 3 chỗ quen thuộc: doanh thu flash sale cộng vào `int` bỗng quay thành số âm, tính tiền bằng `double` làm hoá đơn lệch vài đồng, hay một dòng gán `int d = promo.getDiscountPercent()` nổ `NullPointerException` dù không hề thấy dấu chấm gọi method nào. Bài này mổ xẻ cơ chế **primitive vs wrapper**, **Stack vs Heap**, **autoboxing** và **pass-by-value** kèm code Java 21 sạch để bạn khoá chặn cả nhóm lỗi này ngay lúc review PR.

*(Đã thuộc 8 kiểu nguyên thuỷ? Bạn có thể lướt nhanh Mục 1.2 rồi đi thẳng xuống Mục 2–4 để xem bẫy unboxing ngầm, `BigDecimal`, Snowflake ID qua JSON, sơ đồ pass-by-value và Checklist review PR.)*

## 1. Bài toán thực tế và bản chất kiểu dữ liệu Java

### 1.1 Nỗi đau trong codebase thanh toán

Nhìn đoạn code dưới đây từ module thanh toán của **ShopNow** — hoàn toàn biên dịch xanh, chạy qua unit test nhỏ, nhưng nổ liên tiếp ba sự cố khi chạy flash sale:

```java
// TRƯỚC KHI SỬA: 3 bug kiểu dữ liệu đều vượt qua compiler
int dailyRevenue = 0;
for (Order order : orders) {
    dailyRevenue += order.totalVnd();           // 1) tràn âm thầm khi > 2,1 tỉ đồng!
}

double cartTotal = 0.1 + 0.2;                   // 2) ra 0.30000000000000004 -> lệch thẻ!

// Field Integer discountPercent có thể null với khuyến mãi không giảm theo %
int percent = promo.getDiscountPercent();       // 3) NPE lúc chạy dù không gọi method trên null!
```

Ba dòng code trên đại diện cho ba sai lầm phổ biến nhất về kiểu dữ liệu: chọn kiểu số có khoảng quá nhỏ (`int` và toán tử `+=` tự ép kiểu âm thầm), dùng số thực nhị phân (`double`) cho tiền, và để trình biên dịch tự **unbox** một **wrapper** đang mang giá trị `null`.

### 1.2 Bản chất: hai nhóm kiểu, Stack vs Heap và mô hình tư duy

Java chia mọi kiểu dữ liệu thành hai nhóm tách biệt:

- **Kiểu nguyên thuỷ (primitive):** đúng 8 kiểu chứa **trực tiếp giá trị**, không bao giờ `null`, kích thước cố định trên mọi nền tảng (khác C/C++).
- **Kiểu tham chiếu (reference):** mọi class, interface, mảng, `enum`, `record` — biến chứa **tham chiếu** (địa chỉ trừu tượng) trỏ tới object nằm trên **Heap** (vùng nhớ chung cho mọi thread, do GC quản lý), hoặc `null`.

| Kiểu nguyên thuỷ | Kích thước | Khoảng giá trị | Mặc định (field) | Wrapper tương ứng |
|---|---|---|---|---|
| `byte` | 8 bit | -128 … 127 | `0` | `Byte` |
| `short` | 16 bit | -32.768 … 32.767 | `0` | `Short` |
| `int` | 32 bit | khoảng ±2,14 tỉ | `0` | `Integer` |
| `long` | 64 bit | khoảng ±9,22 × 10¹⁸ | `0L` | `Long` |
| `float` | 32 bit | ~7 chữ số có nghĩa | `0.0f` | `Float` |
| `double` | 64 bit | ~15–16 chữ số có nghĩa | `0.0` | `Double` |
| `char` | 16 bit | 0 … 65.535 (đơn vị UTF-16) | `'\u0000'` | `Character` |
| `boolean` | không quy định | `true`, `false` | `false` | `Boolean` |

**Lưu ý quan trọng:** cột giá trị mặc định chỉ áp dụng cho **field** trong class (field tham chiếu mặc định là `null`). **Biến cục bộ** trong method không có giá trị mặc định — đọc trước khi gán là lỗi biên dịch.

**Giá trị nằm ở đâu: Stack hay Heap?** Mỗi thread có một **Stack** riêng (mặc định 1 MB trên Linux 64-bit, chỉnh bằng `-Xss`; đệ quy quá sâu gây `StackOverflowError`). Mỗi lần gọi method tạo một **frame** chứa tham số và biến cục bộ; hàm trả về thì frame bị huỷ. Còn object tạo bằng `new` nằm trên **Heap** (tràn gây `OutOfMemoryError: Java heap space`).

```text
Stack (frame placeOrder)         Heap (dùng chung mọi thread)
+----------------------+
| quantity = 2         |
| total    = 450000    |        +-------------------------+
| order    = ref -------------> | Order (header + fields) |
+----------------------+        |   total  = 450000       |
                                |   status = ref ----------> "NEW"
                                +-------------------------+
```

Rút ra hai điểm rất hay bị hỏi ngược:
- Kiểu nguyên thuỷ **không phải lúc nào cũng nằm trên Stack**: biến cục bộ `quantity` nằm trong frame trên Stack, còn field `Order.total` nằm **bên trong object trên Heap**.
- Về ngữ nghĩa, object luôn nằm trên Heap (tuy nhiên lúc chạy JIT có thể áp dụng **escape analysis** để cấp phát trên stack hoặc tách trường nếu object không thoát khỏi method). Ngoài Stack và Heap, JVM còn có Metaspace, Code Cache và Direct Memory.
- **Chi phí bộ nhớ của wrapper:** trên HotSpot 64-bit (bật nén con trỏ mặc định với heap < 32 GB), mỗi object mang **object header** 12 byte (8 byte mark word + 4 byte con trỏ class) và được căn bội số 8. Vì vậy một `int` tốn 4 byte, nhưng một `Integer` tốn **16 byte** (12 + 4), `Long` tốn **24 byte** (12 + 8, làm tròn 24), chưa tính 4 byte cho mỗi tham chiếu. *(Java 24 thử nghiệm và Java 25 chính thức có **compact object headers** rút header về 8 byte nhưng chưa bật mặc định.)*

**Mô hình tư duy cốt lõi:** Với bất kỳ biến nào, hỏi ngay *"biến này giữ giá trị hay giữ tham chiếu?"*. Chứa giá trị thì copy ra bản độc lập, so bằng `==`, không lo `null`. Chứa tham chiếu thì copy ra hai biến cùng trỏ một object, so nội dung bằng `equals()`, và luôn phải nghĩ tới `null`.

## 2. Wrapper, Autoboxing và các bẫy ngầm: từ NPE tới code sạch

Vì Generics và Collection (`List<Long>`, `Map<String, Integer>`) chỉ nhận kiểu tham chiếu, Java cung cấp **wrapper class** cùng hai cơ chế compiler tự chèn lời gọi method (từ Java 5):
- **Autoboxing:** `Integer x = 5;` → compiler đổi thành `Integer.valueOf(5)`.
- **Unboxing:** `int y = x;` → compiler đổi thành `x.intValue()`.

### 2.1 Bẫy unboxing `null` và cache `-128..127`

```java
// TRƯỚC KHI SỬA: nổ NPE ngầm và so sánh sai ngoài khoảng cache
Integer a = 100;
Integer b = 100;                // a == b -> true (cùng object cache)
Integer c = 1000;
Integer d = 1000;               // c == d -> false (2 object mới!)

// Toán tử ba ngôi trộn int và Integer -> Java chọn kiểu chung là int -> unbox promo!
Integer discount = useDefault ? 0 : promo.getDiscountPercent(); // NPE nếu null!
```

Sơ đồ dưới đây cho thấy điều compiler thực sự sinh ra và vì sao test số nhỏ xanh còn production nổ:

```flow
title: Compiler tự sinh valueOf() / intValue(): cache vs NPE
actors: Code của bạn, Compiler (javac), Integer Cache (-128..127), Heap
Code của bạn -> Compiler (javac): Integer a = 100; Integer b = 100 | Autoboxing thành Integer.valueOf(100).
Compiler (javac) -> Integer Cache (-128..127): tra giá trị 100 | Nằm trong [-128..127], trả cùng 1 object.
Integer Cache (-128..127) --> Code của bạn: a == b là true | Test với số nhỏ "tình cờ" đúng!
Code của bạn -> Compiler (javac): Integer c = 1000; Integer d = 1000 | Ngoài ngưỡng cache mặc định.
Compiler (javac) -> Heap: tạo 2 object Integer riêng biệt | Có thể chỉnh trần bằng -XX:AutoBoxCacheMax.
Heap --> Code của bạn: c == d là false | Chỉ c.equals(d) mới là true.
Code của bạn -> Compiler (javac): int p = promo.getDiscountPercent() | Khi field đang là null.
Compiler (javac) -x Code của bạn: gọi null.intValue() -> NullPointerException | Nổ runtime dù code không có dấu chấm.
```

Ngoài phép gán trực tiếp, có **ba chỗ unboxing rất khó thấy**:
1. **Toán tử ba ngôi `? :`** trộn primitive và wrapper (như `useDefault ? 0 : promo.getDiscountPercent()`) ép cả biểu thức về `int` rồi unbox nhánh kia trước khi kịp gán lại vào `Integer`.
2. **So sánh `Integer == int`** (như `promo.getDiscountPercent() == 10`) tự unbox vế trái → NPE nếu `null` (khác với `Integer == Integer` chỉ so tham chiếu).
3. **Phép toán số học và `switch`** trên wrapper (`count + 1`, `switch (status)`).

`Short`, `Byte`, `Long` cũng cache `-128..127`, còn `Character` cache `0..127`. Riêng `Integer` cho phép đổi trần cache bằng cờ JVM `-XX:AutoBoxCacheMax=<n>`, nên so sánh wrapper bằng `==` thậm chí có thể cho kết quả khác nhau giữa staging và production.

### 2.2 Refactor gọn sạch và tránh boxing trong vòng lặp nóng

Chỉ dùng wrapper khi `null` thực sự có ý nghĩa nghiệp vụ (cột DB nullable, tham số lọc tuỳ chọn); khi cần unbox hãy xử lý `null` tường minh bằng `Objects.requireNonNullElse` (Java 9+), hoặc đẩy về primitive ngay từ `record`:

```java
// SAU KHI SỬA: tường minh giá trị mặc định hoặc khoá primitive ngay ở domain model
int percent = Objects.requireNonNullElse(promo.getDiscountPercent(), 0);

public record Promotion(String code, int discountPercent) {}

// Kiểm tra an toàn với null và mọi giá trị ngoài cache
boolean sameQty = Objects.equals(orderQty, stockQty);
```

Còn với báo cáo cộng dồn hàng chục triệu dòng, tránh `Long sum = 0L; sum += x;` hay `Map<Integer, Long>` trên vòng lặp nóng vì mỗi vòng lại unbox rồi tạo `Long` mới làm GC mệt. Khi khoá là dải số nguyên nhỏ cố định (0–23 giờ), mảng nguyên thuỷ hoặc primitive stream (`mapToLong`) không cấp phát bất kỳ object nào:

```java
long[] revenueByHour = new long[24];
for (OrderRow row : rows) {
    revenueByHour[row.hour()] = Math.addExact(revenueByHour[row.hour()], row.totalVnd());
}

long grandTotal = rows.stream().mapToLong(OrderRow::totalVnd).sum();
```

*(Chỉ tối ưu kiểu mảng này ở đoạn code đã đo profiler là nóng; ở logic nghiệp vụ bình thường, `Map<Integer, Long>` dễ đọc hơn và chi phí boxing không đáng kể.)*

```java
@Test
void handlesNullDiscountAndLargeWrapperComparison() {
    assertThat(Objects.requireNonNullElse((Integer) null, 0)).isEqualTo(0);
    Integer qtyA = 1_000;
    Integer qtyB = 1_000;
    assertThat(qtyA == qtyB).isFalse();
    assertThat(Objects.equals(qtyA, qtyB)).isTrue();
}
```

## 3. Tiền tệ, tràn số và ID 64-bit: tránh sai số từ gốc

### 3.1 Tràn số nguyên và 5 quy tắc số học hay gây bất ngờ

`int` 32 bit đạt cực đại ở `2.147.483.647`; cộng thêm 1 sẽ **quay vòng âm thầm** thành `-2.147.483.648` mà không ném lỗi nào. Ngoài ra, hãy nhớ 5 quy tắc số học dễ bẫy nhất trong Java:

1. **Chia hai số nguyên bỏ phần lẻ về phía 0:** `7 / 2 == 3`, `-7 / 2 == -3`. Nên tính `price * 15 / 100` thay vì `price / 100 * 15`.
2. **Chia cho 0 khác nhau theo kiểu:** số nguyên ném `ArithmeticException`; `double` trả `Infinity` hoặc `NaN` và chạy tiếp (`Double.NaN == Double.NaN` là `false`, phải kiểm tra bằng `Double.isNaN(x)`).
3. **Ép kiểu thu hẹp cắt bit âm thầm:** `(int) 3_000_000_000L` ra `-1294967296` → dùng `Math.toIntExact(val)` (Java 8+) để ném exception nếu không vừa.
4. **Phép toán tính theo kiểu toán hạng, không theo kiểu biến nhận:** `int a = 50_000; long x = a * a;` vẫn tràn `int` **trước** khi gán vào `long` → viết `(long) a * a`.
5. **Số `long` vượt 2⁵³ (~9 × 10¹⁵) mất độ chính xác khi chuyển sang `double`:** ID Snowflake 64-bit (19 chữ số) gửi dạng số JSON sang frontend JavaScript (`Number` là IEEE-754 `double`) sẽ bị làm tròn thành ID khác, khiến API xem chi tiết báo 404.

### 3.2 Refactor: `Math.addExact`, `BigDecimal`, chia tiền không lệch và JSON ID

Với tổng doanh thu VND (không có phần lẻ), dùng `long` (đơn vị đồng) kết hợp `Math.addExact` (Java 8+) để nếu một ngày vẫn vượt ngưỡng sẽ ném `ArithmeticException` thay vì trả số âm:

```java
long revenueVnd = 0L;
for (Order order : orders) {
    revenueVnd = Math.addExact(revenueVnd, order.totalVnd());
}
```

Khi tính tiền có phần lẻ (ngoại tệ, thuế VAT, chiết khấu theo tỉ lệ), không dùng `double` vì hệ nhị phân không biểu diễn chính xác `0.1` (`0.1 + 0.2 == 0.30000000000000004`). Dùng **`BigDecimal`** với đúng 3 nguyên tắc: tạo từ `String` hoặc `BigDecimal.valueOf(...)` (tuyệt đối không `new BigDecimal(0.1)`), ghi rõ `RoundingMode`, và so sánh giá trị bằng `compareTo(...) == 0` (vì `equals` so cả **scale** — số chữ số sau dấu phẩy):

```java
BigDecimal price = new BigDecimal("199000.50");            // chính xác; tránh new BigDecimal(0.1)
BigDecimal vat = price.multiply(BigDecimal.valueOf(0.08))
                      .setScale(0, RoundingMode.HALF_UP);  // immutable: phải gán kết quả trả về

boolean sameByEquals = new BigDecimal("2.0").equals(new BigDecimal("2.00"));        // false (khác scale)
boolean sameByValue  = new BigDecimal("2.0").compareTo(new BigDecimal("2.00")) == 0; // true
```

Khi chia đều 100.000 đồng cho 3 nhà tài trợ, chia `100_000 / 3` ra `33_333` làm mất 1 đồng đối soát. Cách chuẩn là chia lấy nguyên rồi phân bổ phần dư cho các phần đầu:

```java
static long[] allocate(long totalVnd, int parts) {
    if (parts <= 0) {
        throw new IllegalArgumentException("parts phải > 0");
    }
    long base = totalVnd / parts;
    long remainder = totalVnd % parts;
    long[] result = new long[parts];
    for (int i = 0; i < parts; i++) {
        result[i] = base + (i < remainder ? 1 : 0); // 100_000 / 3 -> [33_334, 33_333, 33_333]
    }
    return result;
}
```

Với ID 64-bit trả qua REST API cho frontend JavaScript, giữ `long` trong Java nhưng serialize thành chuỗi JSON đúng ở trường ID (tránh cấu hình toàn cục làm mọi số đếm/số tiền biến thành chuỗi):

```java
public record OrderResponse(
    @JsonFormat(shape = JsonFormat.Shape.STRING) long id, // JSON: "7392018475610234881"
    String status,
    long totalVnd
) {}
```

```java
@ParameterizedTest
@CsvSource({"100000, 3", "2, 3", "0, 4"})
void allocatedPartsAlwaysSumToOriginalTotal(long total, int parts) {
    long[] shares = allocate(total, parts);
    assertThat(Arrays.stream(shares).sum()).isEqualTo(total);
    assertThat(Arrays.stream(shares).max().orElse(0) - Arrays.stream(shares).min().orElse(0))
        .isLessThanOrEqualTo(1);
}
```

## 4. Pass-by-value và so sánh bằng (`==` vs `equals`)

**Java luôn pass-by-value — không có ngoại lệ.** Khi gọi method, JVM luôn **sao chép giá trị đang nằm trong biến** vào tham số:
- Với primitive: sao chép con số → gán lại tham số không đổi biến ngoài.
- Với reference: sao chép **tham chiếu** → cả biến ngoài lẫn tham số cùng trỏ một object trên Heap.

Sơ đồ sau giải thích vì sao sửa trạng thái object thì bên ngoài thấy, nhưng gán lại tham số sang object mới thì bên ngoài không hề đổi:

```flow
title: Pass-by-value với tham chiếu khi gọi applyDiscount(order, 10)
actors: Frame placeOrder, Frame applyDiscount, Order #1 (Heap), Order #2 (Heap)
Frame placeOrder -> Order #1 (Heap): biến order giữ ref -> Order #1 (discount=0)
Frame placeOrder -> Frame applyDiscount: gọi applyDiscount(order, 10) | JVM copy bản sao tham chiếu vào tham số o.
Frame applyDiscount -> Order #1 (Heap): o.setDiscount(10) | Sửa trực tiếp trên object dùng chung -> discount=10.
Frame applyDiscount -> Order #2 (Heap): o = new Order() | Chỉ bản sao tham số o đổi sang trỏ Order #2.
Frame applyDiscount --> Frame placeOrder: kết thúc method, huỷ frame applyDiscount
Frame placeOrder -> Order #1 (Heap): đọc order.getDiscount() -> 10 | Biến order ở ngoài vẫn trỏ Order #1!
note: Java không có pass-by-reference nên không thể viết hàm swap(a, b) đổi chỗ 2 biến ngoài
```

Một hệ quả đa luồng quan trọng từ Stack/Heap: **biến cục bộ nằm trên Stack riêng của từng thread nên tự động an toàn đa luồng**; chỉ những object nằm trên Heap được chia sẻ giữa nhiều thread mới cần đồng bộ.

**Tóm tắt quy tắc so sánh (`==` vs `equals` vs `compareTo`):**

| Cặp cần so sánh | `==` làm gì | Cách viết chuẩn |
|---|---|---|
| Hai primitive (`int`, `long`...) | So giá trị trực tiếp | `==` |
| Hai object (`String`, wrapper, DTO) | So có phải **cùng một object** | `Objects.equals(a, b)` hoặc `"NEW".equals(status)` |
| Wrapper với primitive | Unbox wrapper rồi so (NPE nếu `null`) | Kiểm tra `null` trước khi so |
| Hai `BigDecimal` | So tham chiếu (`equals` so cả scale) | `a.compareTo(b) == 0` |
| Hai `double` | Dễ lệch vì sai số nhị phân | So sai số `Math.abs(a - b) < eps`, hoặc bỏ `double` |

Riêng `String` đặc biệt dễ lừa: chuỗi hằng viết thẳng trong code dùng chung trong **String pool** (`"NEW" == "NEW"` là `true`), nhưng chuỗi đọc từ HTTP request hay DB là object mới trên Heap (`status == "NEW"` trả `false`). Viết `"NEW".equals(status)` vừa so đúng nội dung vừa không lo NPE khi `status` là `null`.

## 5. Bẫy thường gặp và over-engineering

### 5.1 So sánh hai wrapper bằng `==`

- **Triệu chứng:** Logic đối chiếu số lượng hoặc mã trạng thái chạy xanh ở unit test nhưng báo lệch trên production.
- **Nguyên nhân:** Test dùng giá trị nhỏ nằm trong cache `-128..127` nên hai wrapper trỏ cùng object; production có giá trị lớn hơn 127 tạo hai object riêng khiến `==` trả `false`.
- **Cách phát hiện:** Bật cảnh báo IDE / SonarQube cho phép so sánh `==` giữa wrapper; luôn thêm test case với số lớn hơn `127` (ví dụ `1_000`).
- **Cách sửa:** Dùng `Objects.equals(a, b)` hoặc unbox an toàn sau khi đã xử lý `null`.

### 5.2 `Long` và `Integer` không bao giờ `equals` nhau

- **Triệu chứng:** `Map<Long, Order>` trả `null` khi gọi `ordersById.get(id)` dù bản ghi chắc chắn đã được `put` vào map.
- **Nguyên nhân:** `Map.get(Object key)` nhận `Object` nên compiler không chặn khi bạn truyền `int` (`map.get(5)`). `5` bị autobox thành `Integer`, và `Long.valueOf(5).equals(Integer.valueOf(5))` luôn là `false`.
- **Cách phát hiện:** Kiểm tra cảnh báo *"suspicious call to Map.get"* của IntelliJ/SpotBugs hoặc log `key.getClass()`.
- **Cách sửa:** Truyền đúng kiểu khoá (`map.get(5L)` hoặc khai báo biến tìm kiếm là `long`).

### 5.3 Chia hai số nguyên và nhân tràn trước khi gán sang `long`

- **Triệu chứng:** Tỉ lệ chuyển đổi trên dashboard luôn là `0.0`, hoặc thời gian timeout tính theo mili giây bị âm (`long ms = 30 * 24 * 60 * 60 * 1000`).
- **Nguyên nhân:** `paid / visits` chia hai `int` nên cắt bỏ phần lẻ trước khi gán sang `double`; biểu thức `30 * 24 * ... * 1000` nhân trên `int` bị tràn rồi mới mở rộng sang `long`.
- **Cách phát hiện:** Test với tử nhỏ hơn mẫu (`30 / 100`) và rà các biểu thức hằng số nhân nhiều thừa số không có hậu tố `L`.
- **Cách sửa:** Ép kiểu trước khi chia `(double) paid / visits`, và gắn hậu tố `L` ở thừa số đầu (`30L * 24 * 60 * 60 * 1000`, hoặc dùng `Duration.ofDays(30).toMillis()`).

### 5.4 Ép kiểu thu hẹp âm thầm và boxing trong vòng lặp nóng

- **Triệu chứng:** ID bị biến thành số âm sau khi ép `(int) orderId`; hoặc job báo cáo tốn nhiều CPU cho GC vì cấp phát hàng triệu `Long`.
- **Nguyên nhân:** Ép `(int)` cắt bỏ 32 bit cao không báo lỗi; dùng biến tích luỹ wrapper (`Long sum = 0L`) tạo object mới mỗi vòng lặp.
- **Cách phát hiện:** Tìm `(int)` trên giá trị `long` khi review, và xem allocation flamegraph bằng JFR/async-profiler.
- **Cách sửa:** Dùng `Math.toIntExact(...)` khi cần thu hẹp an toàn, dùng primitive (`long`, `mapToLong`) cho tính toán trong vòng lặp nóng.

:::pitfall Đừng tối ưu quá đà khi code không nóng
Đổi toàn bộ `Map<Integer, Long>` sang mảng nguyên thuỷ ở các endpoint xử lý vài chục phần tử chỉ làm code khó bảo trì hơn mà không cải thiện hiệu năng đo được. Quy tắc đúng: mặc định dùng primitive cho biến số học đơn lẻ, dùng Collection bình thường cho nghiệp vụ, và chỉ chuyển sang mảng nguyên thuỷ sau khi profiler chỉ ra điểm nóng thật sự.
:::

## 6. Trade-off và khi nào không dùng

**Chọn Primitive hay Wrapper:**

| Tiêu chí | Primitive (`int`, `long`, `boolean`) | Wrapper (`Integer`, `Long`, `Boolean`) |
|---|---|---|
| Chấp nhận `null` | Không | Có (dễ nổ NPE khi unbox) |
| Bộ nhớ | 1–8 byte | ~16–24 byte + 4 byte tham chiếu |
| Dùng trong Collection/Generics | Không | Bắt buộc |
| So sánh bằng `==` | Đúng | Sai (so tham chiếu) |
| Phù hợp khi | **Mặc định** cho đếm, cờ, tính toán | Cột DB nullable, tham số tuỳ chọn, Collection |

**Chọn kiểu biểu diễn tiền:**

| Cách biểu diễn | Ưu điểm | Đánh đổi | Khi nào dùng |
|---|---|---|---|
| **`long` theo đơn vị nhỏ nhất** | Nhanh, gọn, không sai số | Tự quy đổi khi hiển thị | VND, hệ thống đơn tiền tệ |
| **`BigDecimal`** | Chính xác tuyệt đối, kiểm soát làm tròn | Chậm hơn, cú pháp dài, cần chú ý `compareTo` | Ngoại tệ, thuế VAT, lãi suất, chia tỉ lệ |
| **`double` / `float`** | Nhanh | Sai số biểu diễn nhị phân | **Không dùng cho tiền** (chỉ dùng toạ độ, thống kê xấp xỉ) |

```text
Lưu tiền có phần lẻ / thuế / ngoại tệ? -> BigDecimal (tạo từ String)
Lưu tiền VND đơn vị đồng?              -> long + Math.addExact
Biến có thể vắng giá trị (nullable)?   -> Wrapper/Optional (chặn null)
ID 64-bit gửi JSON cho JS frontend?    -> @JsonFormat(Shape.STRING)
Số đếm, cờ, tính toán thường ngày?     -> Primitive (int/long/boolean)
```

## 7. Checklist khi Review PR

- **Có chỗ nào lưu tiền hay tính thuế bằng `double`/`float`, hoặc gọi `new BigDecimal(double)` không?** Bắt buộc đổi sang `long` (đồng) hoặc `BigDecimal` từ `String`/`valueOf` kèm `RoundingMode`.
- **Các field không cần `null` có đang khai báo bằng `Integer`/`Long`/`Boolean` không?** Nếu không cần trạng thái "chưa biết", chuyển về primitive để loại bỏ hoàn toàn NPE unboxing.
- **Có phép `==` trên wrapper hoặc `String`, hoặc toán tử `? :` trộn `Integer` với `int` không?** Yêu cầu đổi sang `Objects.equals` và giữ cùng kiểu ở hai nhánh.
- **Biến tích luỹ doanh thu, số lượng lớn hoặc phép nhân hằng số có dùng `int` dễ tràn không?** Chuyển sang `long` (và `Math.addExact` cho phép cộng tài chính).
- **DTO trả ID kiểu `long` (Snowflake/64-bit) cho web client đã có `@JsonFormat(shape = Shape.STRING)` chưa?** Kiểm tra bằng `MockMvc` rằng JSON trả chuỗi đúng 19 chữ số.

## 8. Góc phỏng vấn

:::interview "Stack và Heap chứa những gì? Java là pass-by-value hay pass-by-reference?"
**Stack** là vùng nhớ riêng của mỗi thread, chứa các frame gọi method gồm tham số, biến cục bộ kiểu nguyên thuỷ và **tham chiếu** tới object. **Heap** là vùng chung chứa mọi object tạo bằng `new` (và field bên trong object đó), do GC quản lý.

**Java luôn pass-by-value** (truyền bản sao giá trị):
- Với kiểu nguyên thuỷ, method nhận bản sao con số.
- Với object, method nhận bản sao **tham chiếu**. Do đó `o.setDiscount(10)` sửa object thật trên Heap nên bên ngoài thấy, còn `o = new Order()` chỉ đổi bản sao tham chiếu cục bộ nên biến bên ngoài không bị ảnh hưởng (và Java không viết được hàm `swap(a, b)`).

**Follow-up hay gặp:**
- *"Vì sao biến cục bộ an toàn đa luồng còn field của object thì không?"* → Biến cục bộ nằm trong Stack frame riêng của từng thread nên thread khác không truy cập được; còn field nằm bên trong object trên Heap có thể bị nhiều thread đọc/ghi cùng lúc nếu không đồng bộ.
- *"`StackOverflowError` khác `OutOfMemoryError: Java heap space` thế nào?"* → `StackOverflowError` xảy ra khi đệ quy quá sâu vượt dung lượng Stack mỗi thread (mặc định `-Xss` 1 MB trên Linux 64-bit); `OutOfMemoryError: Java heap space` xảy ra khi tạo quá nhiều object sống vượt giới hạn Heap (`-Xmx`) mà GC không thu hồi kịp.
- *"Escape analysis là gì?"* → Tối ưu ngầm của JIT: nếu phân tích thấy một object tạo trong method không bao giờ "thoát" ra ngoài method/thread, JIT có thể tách field ra thanh ghi/stack (scalar replacement) thay vì cấp phát thật trên Heap.

**Bị trừ điểm:** nói "primitive pass-by-value, còn object pass-by-reference", hoặc khẳng định mọi object nhỏ đều nằm trên Stack.
:::

:::interview "Kiểu nguyên thuỷ khác wrapper thế nào? Autoboxing có những bẫy nào?"
Kiểu nguyên thuỷ (`int`, `long`...) chứa trực tiếp giá trị, tốn 1–8 byte, không thể `null`; wrapper (`Integer`, `Long`...) là object trên Heap (~16–24 byte gồm object header), có thể `null` và bắt buộc dùng trong Generics/Collection. **Autoboxing** là compiler tự sinh `Integer.valueOf(...)`, **unboxing** tự sinh `.intValue()`.

**Bốn bẫy kinh điển suy ra từ cơ chế đó:**
1. **Unboxing `null` ném `NullPointerException`** (kể cả ở chỗ ngầm như toán tử `? :` trộn `Integer` và `int`).
2. **So sánh wrapper bằng `==`** đúng trong khoảng cache `-128..127` nhưng sai ngoài khoảng đó.
3. **`Long` và `Integer` không bao giờ `equals`**, làm `Map<Long, T>.get(5)` trả `null` mà compiler không báo.
4. **Boxing trong vòng lặp lớn** (`Long sum = 0L; sum += x`) sinh hàng triệu object rác cho GC.

**Follow-up hay gặp:**
- *"Vì sao không dùng `double` để lưu tiền? `new BigDecimal(0.1)` khác `BigDecimal.valueOf(0.1)` thế nào?"* → `double` dùng số thực nhị phân nên không biểu diễn chính xác `0.1`, gây sai số làm tròn. `new BigDecimal(0.1)` sao chép nguyên sai số nhị phân (`0.10000000000000000555...`), còn `BigDecimal.valueOf(0.1)` đổi qua `Double.toString(0.1)` thành `"0.1"` nên chính xác (tốt nhất truyền thẳng `String`).

**Bị trừ điểm:** không giải thích được vì sao dòng `int d = promo.getDiscountPercent()` lại nổ NPE, hoặc dùng `==` cho `Integer` vì thấy test số nhỏ chạy đúng.
:::

## Key takeaways

- Biến nguyên thuỷ chứa trực tiếp giá trị (không `null`); biến tham chiếu chứa địa chỉ trỏ tới object trên Heap hoặc `null`.
- Java luôn pass-by-value: với object, thứ được sao chép là tham chiếu, nên sửa object bên ngoài thấy còn gán lại tham số thì không.
- Autoboxing gọi `valueOf()` (cache `-128..127`), unboxing gọi `intValue()` (ném NPE nếu `null`); luôn so sánh wrapper bằng `Objects.equals`.
- `int` tràn âm thầm sau ~2,1 tỉ và `double` sai số nhị phân: dùng `long` + `Math.addExact` cho VND, `BigDecimal` từ `String` cho ngoại tệ/thuế.
- Gửi ID 64-bit qua JSON cho JavaScript bằng chuỗi (`@JsonFormat(Shape.STRING)`) để tránh mất độ chính xác sau 2⁵³.
