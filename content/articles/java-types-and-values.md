---
id: art-java-types-and-values
slug: java-types-and-values
title: "Kiểu dữ liệu trong Java: nguyên thuỷ, tham chiếu, wrapper và pass-by-value"
summary: "8 kiểu nguyên thuỷ và kiểu tham chiếu khác nhau thế nào, wrapper và autoboxing có bẫy gì, vì sao không dùng double cho tiền, và vì sao Java luôn truyền tham số theo giá trị."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [primitive, reference, wrapper, autoboxing, bigdecimal, pass-by-value]
updatedAt: 2026-11-12
relatedQuestions: [q-java-11, q-java-27]
relatedArticles: [java-platform-basics, java-oop-fundamentals]
---

Chọn sai kiểu dữ liệu là nguồn lỗi tốn tiền nhất trong code backend: tổng đơn hàng bị tràn số âm, tiền bị lệch vài đồng do làm tròn, `NullPointerException` ở một dòng không hề gọi method nào. Phỏng vấn Junior luôn có câu về kiểu nguyên thuỷ, wrapper và pass-by-value, vì chúng là nền cho mọi thứ phía sau: collection, generics, bộ nhớ JVM.

## 1. Tổng quan: kiểu dữ liệu trong Java là gì và tại sao cần nắm chắc

Mục này trả lời: Java có những loại kiểu nào, chúng khác nhau ở đâu, và vì sao lựa chọn sai gây lỗi thật.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong module thanh toán của **ShopNow** đều đến từ kiểu dữ liệu:

- Tổng doanh thu ngày được cộng vào biến `int`. Ngày flash sale doanh thu vượt 2,1 tỉ đồng, con số trên báo cáo **thành số âm**.
- Giá được lưu bằng `double`. Cộng 3 món 0,1 triệu đồng ra `0.30000000000000004`, hoá đơn và số tiền trừ thẻ **lệch nhau**.
- Field `Integer discountPercent` của một số khuyến mãi là `null`. Dòng `int d = promo.getDiscountPercent();` ném `NullPointerException`, dù dòng đó không gọi method nào trên `null`.

### 1.2 Kiểu dữ liệu trong Java là gì

Java chia mọi giá trị thành **hai nhóm**:

- **Kiểu nguyên thuỷ** (primitive): 8 kiểu số, ký tự và logic (`int`, `long`, `double`, `boolean`...). Biến chứa **trực tiếp giá trị**. Không bao giờ là `null`.
- **Kiểu tham chiếu** (reference): mọi thứ còn lại: class, interface, mảng, enum, record. Biến chứa **tham chiếu** (giống địa chỉ) tới một object nằm trên heap, hoặc `null`.

Hình dung tủ đồ ở siêu thị. Biến nguyên thuỷ là ngăn tủ đựng thẳng món đồ. Biến tham chiếu là ngăn tủ đựng một **tấm thẻ ghi số kệ** nơi món đồ thật đang nằm; hai ngăn có thể giữ hai tấm thẻ cùng chỉ tới một kệ, và tấm thẻ có thể trống (`null`). Phép so sánh dừng ở chỗ: bạn không thể tự đọc "số kệ" trong Java như con trỏ trong C.

Mỗi kiểu nguyên thuỷ có một **wrapper class** tương ứng (`int` ↔ `Integer`) để dùng được ở chỗ chỉ nhận object, như collection.

### 1.3 Dùng để làm gì

- **Đếm, chỉ số, cờ**: `int`, `long`, `boolean`: nhanh, không `null`.
- **Tiền**: `long` theo đơn vị nhỏ nhất (đồng) hoặc `BigDecimal`: không bao giờ `double`.
- **Giá trị có thể "không có"**: wrapper (`Integer`) hoặc `Optional`, ví dụ cột database cho phép `NULL`.
- **Lưu trong collection**: `List<Long>`, `Map<String, Integer>` bắt buộc dùng wrapper.

### 1.4 Vì sao phải chọn đúng (và các lựa chọn)

| Nhu cầu | Nên dùng | Không nên | Lý do |
|---|---|---|---|
| Số đếm nhỏ | `int` | `Integer` | Không `null`, không tốn object |
| Tổng tiền, id lớn | `long` | `int` | `int` tối đa khoảng 2,1 tỉ |
| Tiền có phần lẻ, thuế | `BigDecimal` | `double`, `float` | Số thực nhị phân không biểu diễn chính xác 0,1 |
| Giá trị có thể vắng | `Integer` / `Optional` | `int` với giá trị "ma thuật" (-1) | Ý nghĩa rõ ràng |
| Phần tử collection | Wrapper | (không có lựa chọn) | Generics chỉ nhận kiểu tham chiếu |

**Khi nào không cần quá lo:** biến cục bộ đếm vòng lặp, chỉ số mảng: `int` mặc định là đủ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [JDK, JRE và JVM](java-platform-basics).

- **Mục 2**: thuật ngữ (primitive, wrapper, autoboxing, overflow...).
- **Mục 3**: giá trị nằm ở đâu trong bộ nhớ, autoboxing hoạt động thế nào, vì sao Java luôn pass-by-value.
- **Mục 4**: sửa ba lỗi thanh toán của ShopNow.
- **Mục 5–6**: các bẫy kinh điển và bảng chọn kiểu.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn đúng kiểu cho tiền và số đếm, tránh được NPE do unboxing, và giải thích được pass-by-value bằng sơ đồ.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gồm 8 kiểu nguyên thuỷ và các thuật ngữ dùng trong bài.

| Kiểu | Kích thước | Khoảng giá trị | Mặc định (field) |
|---|---|---|---|
| `byte` | 8 bit | -128 → 127 | `0` |
| `short` | 16 bit | -32.768 → 32.767 | `0` |
| `int` | 32 bit | khoảng ±2,1 tỉ | `0` |
| `long` | 64 bit | khoảng ±9,2 × 10^18 | `0L` |
| `float` | 32 bit | số thực, ~7 chữ số chính xác | `0.0f` |
| `double` | 64 bit | số thực, ~15–16 chữ số chính xác | `0.0` |
| `char` | 16 bit | một đơn vị UTF-16 | `'\u0000'` |
| `boolean` | (JVM quyết định) | `true` / `false` | `false` |

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Wrapper class** | Class bọc một giá trị nguyên thuỷ thành object | `Integer`, `Long`, `Boolean` |
| **Autoboxing** | Compiler tự đổi nguyên thuỷ sang wrapper (Java 5+) | `Integer x = 5;` |
| **Unboxing** | Compiler tự đổi wrapper sang nguyên thuỷ | `int y = x;` |
| **Overflow** | Kết quả vượt khoảng của kiểu, quay vòng sang giá trị sai | `Integer.MAX_VALUE + 1` thành số âm |
| **Pass-by-value** | Truyền tham số bằng cách sao chép giá trị của biến | Bản sao tham chiếu khi truyền object |

Field chưa gán nhận giá trị mặc định ở bảng trên (field kiểu tham chiếu mặc định là `null`). **Biến cục bộ** thì không có mặc định: dùng trước khi gán là lỗi biên dịch.

**Mô hình tư duy:** câu hỏi đầu tiên với mỗi biến là "**nó chứa giá trị hay chứa tham chiếu?**". Chứa giá trị thì sao chép là có bản độc lập, so sánh bằng `==` là đúng. Chứa tham chiếu thì sao chép chỉ là thêm một tấm thẻ chỉ cùng object, so sánh nội dung phải dùng `equals`, và luôn phải nghĩ tới `null`.

## 3. Cơ chế hoạt động

Mục này giải thích ba cơ chế đứng sau ba lỗi ở mục 1.1: giá trị nằm ở đâu, autoboxing làm gì, và tham số được truyền thế nào.

### 3.1 Giá trị nằm ở đâu

Xét đoạn code trong `placeOrder()`:

```text
int quantity = 2;
long total = 450_000L;
Order order = new Order(...);
```

1. `quantity` và `total` là biến cục bộ nguyên thuỷ: giá trị `2` và `450000` nằm **ngay trong frame** của method trên stack của thread.
2. `new Order(...)` tạo object trên **heap**. Biến `order` trong frame chỉ chứa **tham chiếu** tới object đó.
3. Nếu `Order` có field `long total`, giá trị của field nằm **bên trong object** trên heap.

```text
 Stack (frame placeOrder)          Heap
 +-----------------------+
 | quantity = 2          |
 | total    = 450000     |        +-------------------+
 | order    = ref ------------->  | Order             |
 +-----------------------+        |  total = 450000   |
                                  |  status = ref --------> "NEW"
                                  +-------------------+
```

Mỗi object trên heap còn kèm phần header (khoảng 12–16 byte trên JVM 64-bit). Vì vậy một `Integer` tốn khoảng 16 byte, trong khi `int` chỉ 4 byte.

Tám kiểu nguyên thuỷ của Java có kích thước **cố định trên mọi nền tảng** (khác C, nơi `int` tuỳ máy):

| Kiểu | Kích thước | Khoảng giá trị | Mặc định của field |
|---|---|---|---|
| `byte` | 8 bit | -128 … 127 | `0` |
| `short` | 16 bit | -32.768 … 32.767 | `0` |
| `int` | 32 bit | khoảng ±2,1 tỉ | `0` |
| `long` | 64 bit | khoảng ±9,2 × 10¹⁸ | `0L` |
| `float` | 32 bit | khoảng 7 chữ số có nghĩa | `0.0f` |
| `double` | 64 bit | khoảng 15–17 chữ số có nghĩa | `0.0` |
| `char` | 16 bit | 0 … 65.535 (một đơn vị UTF-16) | `'\u0000'` |
| `boolean` | không quy định | `true`, `false` | `false` |

Giá trị mặc định chỉ áp cho **field**: field chưa gán có giá trị `0`, `false` hoặc `null`. **Biến cục bộ** không có mặc định; dùng trước khi gán là lỗi biên dịch, nên lỗi "quên khởi tạo" bị bắt sớm.

Header của object (rút gọn, HotSpot 64-bit): 8 byte *mark word* (trạng thái khoá, mã băm, tuổi cho GC) cộng 4 byte con trỏ tới class (khi bật nén con trỏ, mặc định với heap dưới 32 GB), tổng 12 byte; kích thước object được làm tròn lên bội của 8. Một `Integer` là 12 + 4 = 16 byte; một `Long` là 12 + 8 = 20, làm tròn thành 24 byte; tham chiếu tới nó thêm 4 byte nữa. Java 24 thử nghiệm và Java 25 đưa vào chính thức (chưa bật mặc định) **compact object headers** thu header còn 8 byte, giảm đáng kể bộ nhớ cho ứng dụng có rất nhiều object nhỏ.

### 3.2 Autoboxing và unboxing

Khi bạn viết `Integer x = 5;`, compiler sinh lời gọi `Integer.valueOf(5)`. Khi viết `int y = x;`, compiler sinh `x.intValue()`. Từ đó suy ra hai hệ quả:

1. **Unboxing một `null` là gọi method trên `null`**: `int d = promo.getDiscountPercent();` thực chất là `promo.getDiscountPercent().intValue()`. Giá trị `null` thì ném `NullPointerException`. Đây là lỗi thứ ba ở mục 1.1.
2. **`Integer.valueOf` có cache**: các giá trị từ **-128 đến 127** được dùng lại từ một bảng tạo sẵn; ngoài khoảng đó mỗi lần là object mới. Vì vậy `Integer a = 127, b = 127; a == b` là `true` (cùng object), còn với 128 là `false`. `Short`, `Byte`, `Long` có cache tương tự; `Character` cache 0–127.

```text
Integer a = 100;  -> Integer.valueOf(100) -> object trong cache  ┐ a == b: true
Integer b = 100;  -> Integer.valueOf(100) -> cùng object         ┘
Integer c = 1000; -> object mới #1                               ┐ c == d: false
Integer d = 1000; -> object mới #2                               ┘ c.equals(d): true
```

Trong vòng lặp lớn, boxing còn tạo hàng triệu object rác: `Long sum = 0L; for (...) sum += x;` mỗi vòng tạo một `Long` mới.

Ba chỗ compiler tự chèn unboxing mà người đọc code dễ không nhận ra:

1. **Toán tử điều kiện `? :`** khi một nhánh là kiểu nguyên thuỷ: `Integer d = useDefault ? 0 : promo.getDiscountPercent();`. Vì nhánh `0` là `int`, kiểu của cả biểu thức là `int`, nên nhánh kia bị unbox; giá trị `null` ném `NullPointerException` **trước khi** kịp gán vào biến `Integer`.
2. **So sánh `==` giữa `Integer` và `int`**: `if (promo.getDiscountPercent() == 10)` unbox vế trái; `null` ném NPE. Còn `==` giữa **hai** `Integer` thì không unbox, mà so sánh tham chiếu (mục 3.2 phía trên).
3. **Phép toán số học và `switch`** trên wrapper: `count + 1`, `switch (status)` với `Integer` đều unbox.

Phạm vi cache của `Integer` có thể nới bằng tham số JVM `-XX:AutoBoxCacheMax=<n>` (chỉ áp cho `Integer`), nên kết quả `a == b` với giá trị trên 127 thậm chí có thể khác nhau giữa hai môi trường. Không có lý do hợp lệ nào để so sánh wrapper bằng `==`.

### 3.3 Tràn số và số thực nhị phân

**Tràn số:** `int` dùng 32 bit, giá trị lớn nhất là 2.147.483.647. Cộng thêm 1 thì bit dấu bị lật và giá trị **quay vòng** thành -2.147.483.648. Java **không báo lỗi** khi tràn với `+`, `-`, `*`. Đây là lỗi doanh thu âm ở mục 1.1.

**Số thực nhị phân:** `double` lưu số theo cơ số 2. Giống như 1/3 không viết hết được bằng số thập phân, 0,1 không biểu diễn chính xác được bằng cơ số 2; giá trị lưu thực ra là 0,1000000000000000055... Cộng nhiều lần thì sai số lộ ra: `0.1 + 0.2 = 0.30000000000000004`. Với tiền, sai số này là không chấp nhận được.

Các quy tắc số học khác cũng hay gây bất ngờ:

1. **Chia số nguyên cắt phần lẻ về phía 0**: `7 / 2 == 3`, `-7 / 2 == -3`. Tính phần trăm giảm giá `price * 15 / 100` thì thứ tự quan trọng: `price / 100 * 15` làm mất phần lẻ trước khi nhân.
2. **Chia cho 0**: với số nguyên ném `ArithmeticException`; với `double` cho `Infinity` hoặc `NaN` (`0.0 / 0.0`) và chương trình chạy tiếp với giá trị vô nghĩa. `NaN` khác mọi giá trị, kể cả chính nó: `Double.NaN == Double.NaN` là `false`.
3. **Ép kiểu thu hẹp cắt bit, không báo lỗi**: `(int) 3_000_000_000L` cho -1.294.967.296. `Math.toIntExact(long)` (Java 8+) ném exception thay vì cắt.
4. **Kết quả trung gian theo kiểu của toán hạng**: `int a = 50_000; long x = a * a;` vẫn tràn, vì `a * a` được tính bằng `int` **trước** khi gán vào `long`. Phải viết `(long) a * a`.
5. **`long` lớn mất chính xác khi qua `double`**: `double` chỉ biểu diễn chính xác mọi số nguyên tới 2⁵³ (khoảng 9 × 10¹⁵). ID kiểu Snowflake 19 chữ số đổi sang `double` (hoặc sang `Number` của JavaScript khi gửi qua JSON) bị làm tròn, hai ID khác nhau có thể thành một (mục 4.4).

### 3.4 Java luôn pass-by-value

Khi gọi method, Java **sao chép giá trị của biến** vào tham số:

1. Tham số nguyên thuỷ nhận **bản sao số**. Gán lại tham số không ảnh hưởng biến bên ngoài.
2. Tham số kiểu tham chiếu nhận **bản sao tham chiếu**. Cả hai cùng trỏ một object, nên **sửa object** qua tham số thì bên ngoài thấy; nhưng **gán tham số sang object khác** thì bên ngoài không thấy.

```text
 trước khi gọi applyDiscount(order, 10)
   placeOrder.order  ----+
                         +--> [Order #1, discount=0]
   applyDiscount.o   ----+       (bản sao tham chiếu)

 trong method: o.setDiscount(10)  -> Order #1 thành discount=10  (bên ngoài thấy)
               o = new Order()    -> chỉ o trỏ sang Order #2      (bên ngoài không thấy)
```

Vì vậy Java không có "pass-by-reference" như C++: bạn không thể viết method `swap(a, b)` hoán đổi hai biến của nơi gọi.

### 3.5 So sánh bằng: `==` và `equals`

Từ các mục trên rút ra quy tắc so sánh:

| So sánh | `==` kiểm tra | Nên dùng |
|---|---|---|
| Hai giá trị nguyên thuỷ | Giá trị | `==` |
| Hai tham chiếu (mọi object, kể cả wrapper, `String`) | Có phải **cùng một object** | `equals` (hoặc `Objects.equals` khi có thể `null`) |
| Wrapper với nguyên thuỷ | Giá trị, sau khi unbox (NPE nếu `null`) | Unbox có chủ đích, kiểm tra `null` trước |
| `BigDecimal` | Cùng object | `compareTo(...) == 0` (mục 4.2) |
| `double` | Giá trị, nhưng sai số làm hai kết quả "bằng nhau" khác vài bit | So sánh với sai số cho phép, hoặc tránh `double` |

`String` là trường hợp gây nhầm nhiều nhất: các chuỗi **hằng** giống nhau trong mã nguồn được JVM dùng chung một object (string pool), nên `"NEW" == "NEW"` là `true`. Nhưng chuỗi tạo lúc chạy (đọc từ request, từ database, ghép chuỗi) là object mới, nên `status == "NEW"` có thể `false` dù nội dung giống hệt. Test chạy với hằng số thì qua, production chạy với dữ liệu thật thì hỏng.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi thanh toán của ShopNow.

### 4.1 Tổng doanh thu: dùng `long` và phát hiện tràn số

Phiên bản lỗi cộng vào `int`. Phiên bản đúng dùng `long`; với phép tính có nguy cơ vượt cả `long` hoặc cần báo lỗi thay vì quay vòng, dùng `Math.addExact`:

```java
// Sai: tràn khi vượt ~2,1 tỉ đồng
int revenue = 0;
for (Order o : orders) revenue += o.totalVnd();

// Đúng: long chứa được tới ~9,2 tỉ tỉ đồng
long revenueVnd = 0;
for (Order o : orders) {
    revenueVnd = Math.addExact(revenueVnd, o.totalVnd());   // tràn thì ném ArithmeticException
}
```

`Math.addExact`, `multiplyExact` (Java 8+) biến lỗi âm thầm thành exception rõ ràng.

### 4.2 Tiền: `long` theo đồng hoặc `BigDecimal`

Với đồng Việt Nam (không có phần lẻ), cách đơn giản và nhanh nhất là lưu `long` theo đồng. Khi có phần lẻ (ngoại tệ, thuế suất, chia tỉ lệ), dùng `BigDecimal`. Để ý ba điểm trong đoạn code: tạo từ `String` hoặc `valueOf`, chỉ rõ cách làm tròn, và so sánh bằng `compareTo`.

```java
BigDecimal price = new BigDecimal("199000.50");          // từ String: chính xác
BigDecimal wrong = new BigDecimal(0.1);                   // 0.1000000000000000055511... !
BigDecimal ok    = BigDecimal.valueOf(0.1);               // "0.1"

BigDecimal vat = price.multiply(new BigDecimal("0.08"))
                      .setScale(0, RoundingMode.HALF_UP); // làm tròn tới đồng, ghi rõ quy tắc

new BigDecimal("2.0").equals(new BigDecimal("2.00"));     // false: khác scale
new BigDecimal("2.0").compareTo(new BigDecimal("2.00"));  // 0: bằng nhau về giá trị
```

`BigDecimal` là immutable: `multiply` trả object mới, phải gán lại kết quả.

### 4.3 Wrapper có thể `null`: xử lý trước khi unboxing

Phiên bản lỗi tin rằng giá trị luôn có:

```java
int d = promo.getDiscountPercent();          // NPE nếu null
```

Phiên bản đúng nói rõ giá trị mặc định, hoặc thiết kế lại để không `null`:

```java
int d = Objects.requireNonNullElse(promo.getDiscountPercent(), 0);   // Java 9+

// Hoặc ở tầng model: field nguyên thuỷ với mặc định rõ ràng
record Promotion(String code, int discountPercent) {}
```

Quy tắc: dùng wrapper khi `null` **có nghĩa** (cột DB cho phép NULL, tham số tuỳ chọn); còn lại dùng kiểu nguyên thuỷ.

### 4.4 ID kiểu `long` gửi qua JSON cho frontend

ShopNow dùng mã đơn kiểu Snowflake 64 bit, ví dụ `7392018475610234881`. API trả JSON `{"id": 7392018475610234881}`; frontend JavaScript đọc thành `7392018475610234000` vì `Number` của JavaScript là `double` (mục 3.3, điểm 5). Bấm "xem chi tiết" gửi lên một mã đơn không tồn tại.

Cách sửa: gửi ID dưới dạng **chuỗi** trong JSON, giữ kiểu `long` trong Java:

```java
public record OrderResponse(
        @JsonFormat(shape = JsonFormat.Shape.STRING) long id,   // Jackson ghi "7392018475610234881"
        String status,
        long totalVnd) {}
```

Các lựa chọn và đánh đổi:

1. **Chú thích trên từng field** như trên: rõ ràng, chỉ áp cho ID thật sự lớn.
2. **Cấu hình toàn cục** (module Jackson ghi mọi `Long` thành chuỗi): đơn giản nhưng đổi cả các số đếm, số tiền thành chuỗi, làm khó cho client khác.
3. Số tiền theo đồng (`totalVnd`) nhỏ hơn 2⁵³ rất nhiều nên giữ dạng số được; nhưng nếu có thể vượt (tổng doanh thu toàn hệ thống tính bằng đồng nhân hệ số), cũng gửi dạng chuỗi.

Kiểm chứng bằng test của tầng web: gọi API qua `MockMvc` và khẳng định trường `id` trong JSON là chuỗi đúng 19 chữ số, không phải số.

### 4.5 Chia tiền thành nhiều phần mà tổng không lệch

Đơn 100.000 đồng thanh toán bằng 3 voucher của 3 nhà tài trợ, mỗi bên chịu một phần ba. Chia `100_000 / 3` được `33_333` cho mỗi phần, tổng còn `99_999`: lệch 1 đồng, và đối soát cuối tháng không khớp. Cách đúng là chia phần nguyên rồi **phân bổ phần dư** cho vài phần đầu:

```java
static long[] allocate(long totalVnd, int parts) {
    if (parts <= 0) throw new IllegalArgumentException("parts must be > 0");
    long base = totalVnd / parts;
    long remainder = totalVnd % parts;                 // 100_000 % 3 = 1
    long[] result = new long[parts];
    for (int i = 0; i < parts; i++) {
        result[i] = base + (i < remainder ? 1 : 0);    // 33_334, 33_333, 33_333
    }
    return result;                                     // tổng luôn bằng totalVnd
}
```

Chia theo **tỉ lệ** (nhà tài trợ A chịu 50%, B 30%, C 20%) áp dụng cùng ý tưởng: tính từng phần bằng phép nhân rồi chia số nguyên, phần còn lại sau cùng dồn cho một bên đã thoả thuận, thay vì làm tròn từng phần độc lập.

Kiểm chứng: test tham số hoá với nhiều cặp (tổng, số phần), kể cả tổng nhỏ hơn số phần (`allocate(2, 3)` cho `[1, 1, 0]`), luôn khẳng định tổng các phần bằng tổng ban đầu và hai phần bất kỳ chênh nhau không quá 1 đồng.

### 4.6 Tránh boxing trong vòng lặp nóng

Báo cáo doanh thu theo giờ của ShopNow cộng dồn hàng chục triệu dòng. Phiên bản dưới đây tạo một object `Long` mới cho mỗi dòng:

```java
Map<Integer, Long> byHour = new HashMap<>();
for (OrderRow r : rows) {
    byHour.merge(r.hour(), r.totalVnd(), Long::sum);   // boxing hour và total ở mỗi vòng
}
```

Khi khoá là một khoảng số nguyên nhỏ và biết trước (0–23 giờ), mảng nguyên thuỷ đơn giản và nhanh hơn hẳn:

```java
long[] byHour = new long[24];
for (OrderRow r : rows) {
    byHour[r.hour()] = Math.addExact(byHour[r.hour()], r.totalVnd());   // không tạo object nào
}
```

Với stream, dùng các stream chuyên cho kiểu nguyên thuỷ: `rows.stream().mapToLong(OrderRow::totalVnd).sum()` thay vì `map(OrderRow::totalVnd).reduce(0L, Long::sum)`.

Chỉ tối ưu kiểu này ở đoạn code được đo là nóng (bằng profiler, bài Chẩn đoán JVM production); ở phần lớn code nghiệp vụ, `Map<Integer, Long>` rõ ràng hơn và chi phí boxing không đáng kể.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không bị compiler bắt.

### 5.1 So sánh wrapper bằng `==`

- **Triệu chứng:** so sánh số lượng tồn kho đúng khi test (giá trị nhỏ), sai trên production (giá trị lớn).
- **Nguyên nhân:** `==` so sánh tham chiếu; cache -128..127 làm test nhỏ "tình cờ" đúng.
- **Cách sửa:** `a.equals(b)`, `Objects.equals(a, b)`, hoặc unboxing có chủ đích sau khi kiểm tra `null`.

### 5.2 `Long` và `Integer` không bao giờ `equals`

- **Triệu chứng:** `map.get(orderId)` trả `null` dù đã `put`.
- **Nguyên nhân:** map có key `Long`, nhưng tra bằng một `int` bị autobox thành `Integer`. `Long.valueOf(5).equals(5)` là `false` vì khác class.
- **Cách sửa:** dùng đúng kiểu key (`5L`); để ý cảnh báo của IDE.

### 5.3 Phép chia số nguyên

- **Triệu chứng:** tỉ lệ chuyển đổi luôn là 0.
- **Nguyên nhân:** `paid / visits` với hai `int` là phép chia nguyên, `30 / 100 = 0`.
- **Cách sửa:** ép một vế sang `double` trước khi chia (`(double) paid / visits`) với số liệu thống kê; dùng `BigDecimal` với tiền.

### 5.4 Ép kiểu thu hẹp

- **Triệu chứng:** số lượng hoặc id bị sai sau khi đổi kiểu.
- **Nguyên nhân:** `(int) someLong` cắt bỏ các bit cao mà không báo lỗi.
- **Cách sửa:** `Math.toIntExact(someLong)` để nhận exception khi vượt khoảng.

:::pitfall Boxing trong vòng lặp lớn
`Long sum = 0L; for (Order o : orders) sum += o.totalVnd();` tạo một object `Long` mới mỗi vòng. Với hàng triệu đơn, GC phải dọn hàng triệu object không cần thiết. Dùng biến `long` cho phép tính, chỉ boxing khi cần đưa vào collection.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Nguyên thuỷ hay wrapper:**

| Tiêu chí | Nguyên thuỷ | Wrapper |
|---|---|---|
| Có thể `null` | Không | Có |
| Bộ nhớ | 1–8 byte | Khoảng 16 byte + tham chiếu |
| Dùng trong collection/generics | Không | Có |
| So sánh bằng `==` | Đúng | Sai (so tham chiếu) |
| Dùng khi | Mặc định cho số và cờ | Giá trị tuỳ chọn, collection |

**Biểu diễn tiền:**

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `long` theo đơn vị nhỏ nhất | Nhanh, đơn giản, chính xác | Phải tự quy đổi khi hiển thị | VND, hệ thống một loại tiền |
| `BigDecimal` | Chính xác, kiểm soát làm tròn | Chậm hơn, API dài | Ngoại tệ, thuế, chia tỉ lệ |
| `double` | Nhanh | Sai số làm tròn | Không dùng cho tiền |

## 7. Góc phỏng vấn

Hai câu hỏi hay gặp nhất là pass-by-value và bẫy autoboxing. Người phỏng vấn muốn nghe cơ chế, không chỉ kết luận.

:::interview "Java là pass-by-value hay pass-by-reference?"
Trả lời: luôn pass-by-value. Với kiểu nguyên thuỷ, giá trị số được sao chép. Với object, giá trị được sao chép là **tham chiếu**: method sửa được object (bên ngoài thấy), nhưng gán tham số sang object khác thì bên ngoài không thấy. Minh hoạ bằng `o.setDiscount(10)` so với `o = new Order()`. Bị trừ điểm: "primitive pass-by-value, object pass-by-reference".
:::

:::interview "Autoboxing có những bẫy gì?"
Nêu đủ: unboxing `null` ném NPE; so sánh wrapper bằng `==` sai ngoài khoảng cache -128..127; `Long` và `Integer` không `equals` nhau; boxing trong vòng lặp tạo nhiều object rác. Điểm cộng: giải thích autoboxing là `Integer.valueOf` và unboxing là `intValue()` do compiler sinh ra.
:::

## Key takeaways

- Biến nguyên thuỷ chứa giá trị; biến tham chiếu chứa tham chiếu tới object trên heap hoặc `null`.
- Java luôn pass-by-value; với object, thứ được sao chép là tham chiếu.
- Unboxing `null` ném NPE; so sánh wrapper bằng `equals`, không dùng `==`.
- `int` tràn âm thầm sau ~2,1 tỉ; dùng `long` và `Math.addExact` cho tổng tiền.
- Không dùng `double` cho tiền; dùng `long` theo đồng hoặc `BigDecimal` tạo từ `String`.
