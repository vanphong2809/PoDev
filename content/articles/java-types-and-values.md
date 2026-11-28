---
id: art-java-types-and-values
slug: java-types-and-values
title: "Kiểu dữ liệu trong Java: nguyên thuỷ, tham chiếu, wrapper và pass-by-value"
summary: "8 kiểu nguyên thuỷ và kiểu tham chiếu khác nhau thế nào, wrapper và autoboxing có bẫy gì, vì sao không dùng double cho tiền, và vì sao Java luôn truyền tham số theo giá trị."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 28
tags: [primitive, reference, wrapper, autoboxing, bigdecimal, pass-by-value]
updatedAt: 2026-11-27
relatedQuestions: [q-java-11, q-java-27]
relatedArticles: [java-platform-basics, java-oop-fundamentals, java-date-time, java-io-files]
---

Chọn sai kiểu dữ liệu gây ra những lỗi rất tốn kém trong code backend: tổng doanh thu biến thành số âm, tiền bị lệch vài đồng do làm tròn, hoặc `NullPointerException` ở một dòng trông như không gọi method nào. Bài này giải thích vì sao các lỗi đó xảy ra. Đây cũng là chủ đề quen thuộc ở phỏng vấn Junior, và là nền cho các bài sau về collection, generics và bộ nhớ JVM.

## 1. Tổng quan: kiểu dữ liệu trong Java là gì và tại sao cần nắm chắc

Mục này trả lời: Java có những loại kiểu nào, chúng khác nhau ở đâu, và vì sao lựa chọn sai gây lỗi thật.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong module thanh toán của **ShopNow** đều đến từ kiểu dữ liệu:

- Tổng doanh thu ngày được cộng vào biến `int`. Ngày flash sale doanh thu vượt 2,1 tỉ đồng, con số trên báo cáo **thành số âm**.
- Giá được lưu bằng `double`. Cộng 3 món 0,1 triệu đồng ra `0.30000000000000004`, hoá đơn và số tiền trừ thẻ **lệch nhau**.
- Field `Integer discountPercent` của một số khuyến mãi là `null`. Dòng `int d = promo.getDiscountPercent();` ném `NullPointerException`, dù dòng đó không gọi method nào trên `null`.

### 1.2 Kiểu dữ liệu trong Java là gì

**Kiểu dữ liệu** cho Java biết một biến được phép chứa loại giá trị nào và làm được gì với giá trị đó. Java chia các kiểu thành **hai nhóm**:

| Nhóm | Gồm những gì | Biến chứa gì | Có thể là `null`? |
|---|---|---|---|
| **Kiểu nguyên thuỷ** (primitive) | Đúng 8 kiểu số, ký tự và logic: `int`, `long`, `double`, `boolean`... | **Chính giá trị đó** | Không |
| **Kiểu tham chiếu** (reference) | Mọi thứ còn lại: class, interface, mảng, enum, record | **Tham chiếu** (có thể hiểu như địa chỉ) tới một object trên heap | Có |

**Heap** là vùng nhớ chung nơi Java đặt các object.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới tủ gửi đồ ở siêu thị:

- Biến nguyên thuỷ giống một ngăn tủ **đựng thẳng món đồ**.
- Biến tham chiếu giống một ngăn tủ đựng **tấm thẻ ghi số kệ**, còn món đồ thật nằm trên kệ đó.
- Hai ngăn tủ có thể giữ hai tấm thẻ cùng ghi một số kệ, tức là cùng chỉ tới một món đồ.
- Cũng có thể trong ngăn không có tấm thẻ nào. Đó là `null`.

Phép so sánh này sai ở một điểm: trong Java bạn không đọc hay sửa được "số kệ" như con trỏ trong C.

**Wrapper class.** Có những chỗ trong Java chỉ nhận object, ví dụ collection. Vì vậy mỗi kiểu nguyên thuỷ có một class tương ứng để "bọc" giá trị thành object, gọi là **wrapper class**. Ví dụ `int` có wrapper là `Integer`, `long` có `Long`.

### 1.3 Dùng để làm gì

Mỗi nhu cầu trong code nghiệp vụ có một lựa chọn kiểu phù hợp:

- **Đếm số lượng, làm chỉ số, làm cờ đúng/sai:** dùng `int`, `long`, `boolean`. Chúng nhanh và không bao giờ `null`.
- **Lưu tiền:** dùng `long` theo đơn vị nhỏ nhất (với tiền Việt là đồng), hoặc `BigDecimal`. Không bao giờ dùng `double`.
- **Giá trị có thể "không có"**, ví dụ cột database cho phép `NULL`: dùng wrapper như `Integer`. Với kiểu trả về của method, có thể dùng `Optional`.
- **Lưu trong collection:** `List<Long>`, `Map<String, Integer>` bắt buộc dùng wrapper.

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

Mục này cho bạn hai bảng để tra cứu khi đọc các mục sau: 8 kiểu nguyên thuỷ, rồi các thuật ngữ.

Tám kiểu nguyên thuỷ có kích thước **giống nhau trên mọi nền tảng**. Điểm này khác với C, nơi kích thước của `int` tuỳ máy.

| Kiểu | Kích thước | Khoảng giá trị | Mặc định (field) |
|---|---|---|---|
| `byte` | 8 bit | -128 … 127 | `0` |
| `short` | 16 bit | -32.768 … 32.767 | `0` |
| `int` | 32 bit | khoảng ±2,1 tỉ | `0` |
| `long` | 64 bit | khoảng ±9,2 × 10¹⁸ | `0L` |
| `float` | 32 bit | số thực, khoảng 7 chữ số có nghĩa | `0.0f` |
| `double` | 64 bit | số thực, khoảng 15–16 chữ số có nghĩa | `0.0` |
| `char` | 16 bit | 0 … 65.535 (một đơn vị UTF-16) | `'\u0000'` |
| `boolean` | không quy định | `true`, `false` | `false` |

Cột "Mặc định (field)" chỉ áp dụng cho **field** (biến khai báo trong class). Field chưa được gán sẽ nhận giá trị trong bảng; field kiểu tham chiếu nhận `null`.

**Biến cục bộ** (khai báo bên trong method) thì không có giá trị mặc định. Dùng nó trước khi gán là lỗi biên dịch, nhờ vậy lỗi "quên khởi tạo" bị phát hiện sớm.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Wrapper class** | Class bọc một giá trị nguyên thuỷ thành object | `Integer`, `Long`, `Boolean` |
| **Autoboxing** | Compiler tự đổi giá trị nguyên thuỷ sang wrapper (Java 5+) | `Integer x = 5;` |
| **Unboxing** | Compiler tự đổi wrapper về giá trị nguyên thuỷ | `int y = x;` |
| **Overflow** (tràn số) | Kết quả vượt khoảng của kiểu, biến thành một giá trị sai | `Integer.MAX_VALUE + 1` thành số âm |
| **Pass-by-value** | Khi gọi method, tham số nhận bản sao giá trị của biến | Truyền object thì sao chép tham chiếu |

**Mô hình tư duy.** Với mỗi biến, hãy hỏi trước tiên: "**biến này chứa giá trị hay chứa tham chiếu?**" Câu trả lời quyết định ba việc:

| Việc | Biến chứa giá trị | Biến chứa tham chiếu |
|---|---|---|
| Sao chép sang biến khác | Có một giá trị độc lập | Hai biến cùng chỉ tới một object |
| So sánh nội dung | Dùng `==` | Dùng `equals` |
| Nghĩ tới `null` | Không cần | Luôn phải nghĩ tới |

## 3. Cơ chế hoạt động

Mục này giải thích ba cơ chế đứng sau ba lỗi ở mục 1.1: giá trị nằm ở đâu, autoboxing làm gì, và tham số được truyền thế nào.

### 3.1 Giá trị nằm ở đâu

Trước hết cần phân biệt hai vùng nhớ:

- **Stack:** mỗi thread có một stack riêng. Mỗi lần gọi method, một **frame** được tạo trên stack để chứa biến cục bộ của lần gọi đó.
- **Heap:** vùng nhớ chung chứa các object.

Xét ba dòng trong method `placeOrder()`:

```text
int quantity = 2;
long total = 450_000L;
Order order = new Order(...);
```

Điều gì xảy ra với từng biến:

1. `quantity` và `total` là biến cục bộ kiểu nguyên thuỷ. Hai giá trị `2` và `450000` nằm **ngay trong frame** của `placeOrder()`.
2. `new Order(...)` tạo một object trên **heap**. Biến `order` nằm trong frame, nhưng nó chỉ chứa **tham chiếu** tới object đó.
3. Giả sử class `Order` có field `long total`. Giá trị của field này nằm **bên trong object**, tức là trên heap, dù kiểu của nó là nguyên thuỷ.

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

Điểm rút ra: kiểu nguyên thuỷ không phải lúc nào cũng nằm trên stack. Nó nằm ở **nơi chứa biến đó**: biến cục bộ thì trong frame, field thì trong object. (Đây là mô hình để suy luận; khi chạy, JIT có thể tối ưu cách lưu thực tế.)

#### Một object tốn bao nhiêu bộ nhớ

Ngoài dữ liệu của bạn, mỗi object trên heap còn mang thêm một phần thông tin quản lý gọi là **object header**. Vì vậy một `Integer` tốn khoảng 16 byte, trong khi một `int` chỉ tốn 4 byte.

Trên HotSpot 64-bit, header (mô tả rút gọn) gồm hai phần, tổng 12 byte:

| Phần | Kích thước | Chứa gì |
|---|---|---|
| **Mark word** | 8 byte | Trạng thái khoá, mã băm, "tuổi" của object dùng cho GC |
| Con trỏ tới class | 4 byte | Cho biết object thuộc class nào |

Con số 4 byte của con trỏ tới class đúng khi bật nén con trỏ, là cấu hình mặc định với heap dưới 32 GB. Ngoài ra, kích thước object được làm tròn lên bội số của 8. Từ đó tính được:

- `Integer`: 12 byte header + 4 byte giá trị = **16 byte**.
- `Long`: 12 byte header + 8 byte giá trị = 20 byte, làm tròn thành **24 byte**.
- Mỗi tham chiếu trỏ tới các object này tốn thêm 4 byte.

Java đang thu gọn header bằng tính năng **compact object headers**, đưa header về 8 byte. Tính năng này ở mức thử nghiệm trong Java 24; trong Java 25 nó là tính năng chính thức nhưng chưa bật mặc định. Nó giảm đáng kể bộ nhớ cho ứng dụng có rất nhiều object nhỏ.

### 3.2 Autoboxing và unboxing

Autoboxing và unboxing là việc compiler **tự viết thêm lời gọi method** cho bạn:

| Bạn viết | Compiler sinh ra | Tên gọi |
|---|---|---|
| `Integer x = 5;` | `Integer x = Integer.valueOf(5);` | Autoboxing |
| `int y = x;` | `int y = x.intValue();` | Unboxing |

Từ bảng này suy ra hai hệ quả quan trọng.

#### Hệ quả 1: unboxing `null` ném `NullPointerException`

Dòng `int d = promo.getDiscountPercent();` thực chất là `int d = promo.getDiscountPercent().intValue();`. Nếu method trả về `null`, chương trình đang gọi `intValue()` trên `null` nên ném `NullPointerException`. Đây là lỗi thứ ba ở mục 1.1.

#### Hệ quả 2: một số wrapper được dùng lại từ cache

`Integer.valueOf` không phải lần nào cũng tạo object mới. Với các giá trị từ **-128 đến 127**, nó trả về object đã tạo sẵn trong một bảng cache. Ngoài khoảng này, mặc định nó tạo object mới.

Vì `==` giữa hai wrapper kiểm tra xem có phải **cùng một object**, kết quả phụ thuộc vào giá trị:

```text
Integer a = 100;  -> Integer.valueOf(100) -> object trong cache  ┐ a == b: true
Integer b = 100;  -> Integer.valueOf(100) -> cùng object         ┘
Integer c = 1000; -> object mới #1                               ┐ c == d: false
Integer d = 1000; -> object mới #2                               ┘ c.equals(d): true
```

`Short`, `Byte`, `Long` có cache tương tự; `Character` cache các giá trị từ 0 đến 127.

Giới hạn trên của cache `Integer` còn có thể đổi bằng tham số JVM `-XX:AutoBoxCacheMax=<n>` (chỉ áp dụng cho `Integer`). Nghĩa là với giá trị trên 127, kết quả `a == b` có thể khác nhau giữa hai môi trường. Không có lý do chính đáng nào để so sánh wrapper bằng `==`.

#### Boxing trong vòng lặp tạo ra nhiều object thừa

Với đoạn `Long sum = 0L; for (...) sum += x;`, mỗi vòng lặp phải unbox `sum`, cộng, rồi box kết quả thành một `Long` mới (trừ khi giá trị rơi vào cache). Vòng lặp lớn vì vậy có thể tạo hàng triệu object mà GC phải dọn.

#### Ba chỗ unboxing khó nhận ra

1. **Toán tử `? :`** khi một nhánh là kiểu nguyên thuỷ, ví dụ `Integer d = useDefault ? 0 : promo.getDiscountPercent();`. Nhánh `0` có kiểu `int`, nhánh kia là `Integer`, nên Java lấy `int` làm kiểu chung của cả biểu thức. Khi `useDefault` là `false`, giá trị của nhánh kia bị unbox. Nếu nó là `null`, chương trình ném NPE **trước khi** kịp gán vào biến `Integer`.
2. **So sánh `==` giữa `Integer` và `int`**, ví dụ `if (promo.getDiscountPercent() == 10)`. Vế trái bị unbox, nên `null` sẽ ném NPE. Lưu ý trường hợp này khác với `==` giữa **hai** `Integer`: khi đó không có unboxing, Java so sánh hai tham chiếu.
3. **Phép tính số học và `switch`** trên wrapper, ví dụ `count + 1` hay `switch (status)` với biến kiểu `Integer`, đều unbox.

### 3.3 Tràn số và số thực nhị phân

Kiểu số trong máy tính có giới hạn. Mục này nói về hai giới hạn hay gây lỗi nhất, rồi tới các quy tắc tính toán dễ gây bất ngờ.

#### Tràn số

`int` chỉ có 32 bit, nên giá trị lớn nhất là 2.147.483.647. Nếu cộng thêm 1, kết quả **quay vòng** thành -2.147.483.648, vì bit dùng để đánh dấu số âm bị lật. Với các phép `+`, `-`, `*`, Java **không báo lỗi** gì khi tràn. Đây là nguyên nhân doanh thu thành số âm ở mục 1.1.

#### Số thực nhị phân

`double` lưu số theo cơ số 2. Trong hệ thập phân, bạn không thể viết hết số 1/3 (0,333333...). Tương tự, hệ nhị phân không viết hết được số 0,1. `double` chỉ lưu được giá trị gần đúng, khoảng 0,1000000000000000055.

Sai số rất nhỏ này lộ ra khi tính toán: `0.1 + 0.2` cho `0.30000000000000004`. Với tiền, sai số như vậy là không chấp nhận được. Đây là nguyên nhân hoá đơn lệch ở mục 1.1.

#### Năm quy tắc số học dễ gây bất ngờ

**1. Chia hai số nguyên sẽ bỏ phần lẻ** (làm tròn về phía 0): `7 / 2` bằng `3`, còn `-7 / 2` bằng `-3`. Vì vậy thứ tự phép tính rất quan trọng. Khi tính 15% giá, `price * 15 / 100` nhân trước rồi mới bỏ phần lẻ. Còn `price / 100 * 15` đã bỏ mất phần lẻ trước khi nhân, nên kết quả sai lệch nhiều hơn.

**2. Chia cho 0 cho kết quả khác nhau tuỳ kiểu:**

- Với số nguyên, Java ném `ArithmeticException`.
- Với `double`, kết quả là `Infinity` hoặc `NaN` (ví dụ `0.0 / 0.0`). Chương trình vẫn chạy tiếp với giá trị vô nghĩa đó.

`NaN` không bằng bất kỳ giá trị nào, kể cả chính nó: `Double.NaN == Double.NaN` là `false`. Muốn kiểm tra, dùng `Double.isNaN(x)`.

**3. Ép sang kiểu nhỏ hơn sẽ cắt bớt bit mà không báo lỗi.** Ví dụ `(int) 3_000_000_000L` cho ra `-1294967296`. Nếu muốn nhận exception khi giá trị không vừa, dùng `Math.toIntExact(long)` (Java 8+).

**4. Phép tính được thực hiện theo kiểu của các số tham gia, không theo kiểu của biến nhận.** Với `int a = 50_000; long x = a * a;`, kết quả vẫn bị tràn: `a * a` được tính bằng `int` **trước**, sau đó mới gán vào `long`. Phải viết `(long) a * a` để phép nhân diễn ra trên `long`.

**5. Số `long` rất lớn mất chính xác khi đổi sang `double`.** `double` chỉ biểu diễn chính xác mọi số nguyên cho tới 2⁵³ (khoảng 9 × 10¹⁵). Một ID kiểu Snowflake dài 19 chữ số khi đổi sang `double` sẽ bị làm tròn, và hai ID khác nhau có thể thành một. Lỗi này hay gặp khi gửi ID qua JSON cho JavaScript (mục 4.4).

### 3.4 Java luôn pass-by-value

**Pass-by-value** nghĩa là: khi gọi method, Java **sao chép giá trị đang nằm trong biến** rồi đưa bản sao đó vào tham số. Method không nhận được chính biến của nơi gọi. Quy tắc này đúng cho mọi kiểu; khác nhau chỉ ở chỗ "giá trị trong biến" là gì:

- **Tham số kiểu nguyên thuỷ** nhận bản sao của con số. Gán lại tham số không ảnh hưởng gì tới biến bên ngoài.
- **Tham số kiểu tham chiếu** nhận bản sao của **tham chiếu**. Biến bên ngoài và tham số cùng trỏ tới một object.

Với tham số tham chiếu, cần phân biệt hai việc trông giống nhau:

| Trong method bạn làm gì | Ví dụ | Bên ngoài có thấy không |
|---|---|---|
| **Sửa object** mà tham số đang trỏ tới | `o.setDiscount(10)` | Có, vì cùng một object |
| **Gán tham số** sang object khác | `o = new Order()` | Không, vì chỉ bản sao tham chiếu bị đổi |

Sơ đồ dưới đây minh hoạ khi `placeOrder()` gọi `applyDiscount(order, 10)`:

```text
 trước khi gọi applyDiscount(order, 10)
   placeOrder.order  ----+
                         +--> [Order #1, discount=0]
   applyDiscount.o   ----+       (bản sao tham chiếu)

 trong method: o.setDiscount(10)  -> Order #1 thành discount=10  (bên ngoài thấy)
               o = new Order()    -> chỉ o trỏ sang Order #2      (bên ngoài không thấy)
```

Vì vậy Java không có "pass-by-reference" như C++. Một hệ quả dễ kiểm chứng: bạn không thể viết method `swap(a, b)` để đổi chỗ hai biến của nơi gọi, vì method chỉ đổi chỗ được hai bản sao.

### 3.5 So sánh bằng: `==` và `equals`

`==` luôn so sánh **giá trị đang nằm trong biến**. Với biến tham chiếu, giá trị đó là tham chiếu, nên `==` chỉ cho biết hai biến có trỏ cùng một object hay không. Muốn so nội dung, dùng `equals`.

| So sánh | `==` kiểm tra gì | Nên dùng |
|---|---|---|
| Hai giá trị nguyên thuỷ | Hai giá trị | `==` |
| Hai tham chiếu (mọi object, kể cả wrapper, `String`) | Có phải **cùng một object** | `equals`, hoặc `Objects.equals` khi có thể `null` |
| Wrapper với nguyên thuỷ | Hai giá trị, sau khi unbox (NPE nếu `null`) | Kiểm tra `null` trước, rồi unbox có chủ đích |
| `BigDecimal` | Có phải cùng một object | `compareTo(...) == 0` (mục 4.2) |
| `double` | Hai giá trị, nhưng sai số làm hai kết quả đáng lẽ bằng nhau lại lệch vài bit | So sánh với sai số cho phép, hoặc tránh `double` |

#### Vì sao so sánh `String` bằng `==` đặc biệt dễ nhầm

1. Các chuỗi **hằng** (viết thẳng trong code) có nội dung giống nhau được JVM cho dùng chung một object, nhờ một kho gọi là **string pool**. Vì thế `"NEW" == "NEW"` là `true`.
2. Chuỗi **tạo lúc chạy** (đọc từ request, từ database, ghép chuỗi) thường là object riêng. Khi đó `status == "NEW"` có thể là `false` dù nội dung giống hệt.

Hậu quả là code qua được test (test dùng chuỗi hằng) nhưng sai trên production (dữ liệu được đọc lúc chạy). Hãy viết `"NEW".equals(status)`.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi thanh toán của ShopNow.

### 4.1 Tổng doanh thu: dùng `long` và phát hiện tràn số

Đoạn code dưới đây sửa lỗi thứ nhất. Bản sai cộng doanh thu vào một biến `int`; bản đúng dùng `long` và cộng bằng `Math.addExact`:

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

Hai thay đổi giải quyết hai việc khác nhau. Đổi sang `long` nâng giới hạn lên rất cao. `Math.addExact` (Java 8+, cùng nhóm với `multiplyExact`) bảo đảm nếu một ngày giới hạn đó vẫn bị vượt thì bạn nhận exception rõ ràng, thay vì một con số sai mà không ai biết.

Dòng `revenue += o.totalVnd()` ở bản sai vẫn biên dịch được kể cả khi `totalVnd()` trả về `long`, vì toán tử `+=` tự ép kết quả về `int`. Đây là lý do compiler không cảnh báo giúp bạn.

### 4.2 Tiền: `long` theo đồng hoặc `BigDecimal`

Đoạn này sửa lỗi thứ hai. Chọn cách biểu diễn theo loại tiền:

- Đồng Việt Nam không dùng phần lẻ, nên cách đơn giản và nhanh nhất là lưu **`long` theo đồng**.
- Khi phép tính có phần lẻ (ngoại tệ, thuế suất, chia theo tỉ lệ), dùng **`BigDecimal`**.

Khi dùng `BigDecimal`, hãy để ý ba điểm trong đoạn code: cách tạo giá trị, cách làm tròn và cách so sánh.

```java
BigDecimal price = new BigDecimal("199000.50");          // từ String: chính xác
BigDecimal wrong = new BigDecimal(0.1);                   // 0.1000000000000000055511... !
BigDecimal ok    = BigDecimal.valueOf(0.1);               // "0.1"

BigDecimal vat = price.multiply(new BigDecimal("0.08"))
                      .setScale(0, RoundingMode.HALF_UP); // làm tròn tới đồng, ghi rõ quy tắc

new BigDecimal("2.0").equals(new BigDecimal("2.00"));     // false: khác scale
new BigDecimal("2.0").compareTo(new BigDecimal("2.00"));  // 0: bằng nhau về giá trị
```

- **Cách tạo:** tạo từ `String` hoặc `BigDecimal.valueOf`. Constructor `new BigDecimal(0.1)` chép nguyên sai số đang có trong `double`.
- **Cách làm tròn:** `setScale` kèm `RoundingMode` ghi rõ làm tròn tới đâu và theo quy tắc nào. `HALF_UP` là cách làm tròn quen thuộc: từ một nửa trở lên thì làm tròn lên.
- **Cách so sánh:** **scale** là số chữ số sau dấu phẩy. `equals` coi `2.0` và `2.00` là khác nhau vì khác scale, còn `compareTo` chỉ so giá trị số.

Ngoài ra, `BigDecimal` là immutable (không đổi được sau khi tạo). `multiply` trả về một object mới, nên bạn phải gán kết quả vào biến; viết `price.multiply(rate);` rồi bỏ đó thì `price` không đổi.

### 4.3 Wrapper có thể `null`: xử lý trước khi unboxing

Đoạn này sửa lỗi thứ ba. Bản sai mặc định rằng khuyến mãi nào cũng có phần trăm giảm giá:

```java
int d = promo.getDiscountPercent();          // NPE nếu null
```

Có hai cách sửa, tuỳ vào việc `null` có mang ý nghĩa gì không:

```java
int d = Objects.requireNonNullElse(promo.getDiscountPercent(), 0);   // Java 9+

// Hoặc ở tầng model: field nguyên thuỷ với mặc định rõ ràng
record Promotion(String code, int discountPercent) {}
```

- **Cách 1** giữ field kiểu `Integer`, và nói rõ ở nơi dùng rằng `null` được hiểu là 0.
- **Cách 2** đổi model sang `int`, để giá trị không thể là `null` ngay từ đầu. Khi đó nơi tạo `Promotion` phải quyết định giá trị cụ thể.

Quy tắc chung: chỉ dùng wrapper khi `null` **có nghĩa** (cột database cho phép `NULL`, tham số tuỳ chọn). Các trường hợp còn lại dùng kiểu nguyên thuỷ.

### 4.4 ID kiểu `long` gửi qua JSON cho frontend

ShopNow dùng mã đơn kiểu Snowflake 64 bit, ví dụ `7392018475610234881`. Lỗi diễn ra như sau:

1. API trả về JSON `{"id": 7392018475610234881}`.
2. Frontend JavaScript đọc con số này. Vì `Number` của JavaScript chính là `double` (mục 3.3, quy tắc 5), giá trị bị làm tròn, hiển thị thành `7392018475610235000`.
3. Người dùng bấm "xem chi tiết". Frontend gửi lên một mã đơn đã bị làm tròn, và server không tìm thấy đơn nào.

Cách sửa là gửi ID dưới dạng **chuỗi** trong JSON, còn trong Java vẫn giữ kiểu `long`:

```java
public record OrderResponse(
        @JsonFormat(shape = JsonFormat.Shape.STRING) long id,   // Jackson ghi "7392018475610234881"
        String status,
        long totalVnd) {}
```

Có hai cách cấu hình, mỗi cách có đánh đổi riêng:

| Cách | Ưu | Nhược |
|---|---|---|
| Đặt annotation trên từng field (như trên) | Rõ ràng, chỉ áp dụng cho ID thật sự lớn | Phải nhớ thêm cho mỗi field ID mới |
| Cấu hình Jackson toàn cục để ghi mọi `Long` thành chuỗi | Chỉ cấu hình một lần | Số đếm, số tiền kiểu `Long` cũng thành chuỗi, gây phiền cho client |

Còn số tiền theo đồng như `totalVnd` thì sao? Giá trị của một đơn hàng nhỏ hơn 2⁵³ rất nhiều, nên gửi dạng số vẫn an toàn. Quy tắc là: trường nào **có khả năng** vượt 2⁵³ thì gửi dạng chuỗi.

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

- **Triệu chứng:** đoạn so sánh số lượng tồn kho chạy đúng khi test, nhưng sai trên production.
- **Nguyên nhân:** `==` giữa hai wrapper so sánh tham chiếu. Test dùng số nhỏ, nằm trong cache -128..127, nên hai biến "tình cờ" trỏ cùng một object. Production có số lớn hơn, nằm ngoài cache.
- **Cách phát hiện:** để ý cảnh báo của IDE hoặc công cụ phân tích code khi `==` được dùng giữa hai wrapper; viết test với giá trị lớn hơn 127.
- **Cách sửa:** dùng `a.equals(b)` hoặc `Objects.equals(a, b)`. Cũng có thể unbox có chủ đích sau khi đã kiểm tra `null`.

### 5.2 `Long` và `Integer` không bao giờ `equals`

- **Triệu chứng:** `map.get(...)` trả `null` dù chắc chắn đã `put` khoá đó.
- **Nguyên nhân:** map có khoá kiểu `Long`, nhưng khi tra lại truyền một `int`. Giá trị `int` được autobox thành `Integer`. `equals` giữa hai kiểu wrapper khác nhau luôn trả `false`, ví dụ `Long.valueOf(5).equals(5)` là `false`, nên map không tìm thấy khoá. Compiler không báo lỗi vì `get` nhận tham số kiểu `Object`.
- **Cách phát hiện:** in ra kiểu thật của khoá đang tra (`key.getClass()`); để ý cảnh báo của IDE về "suspicious call".
- **Cách sửa:** truyền đúng kiểu khoá, ví dụ `map.get(5L)` hoặc khai báo biến tra cứu là `long`.

### 5.3 Phép chia số nguyên

- **Triệu chứng:** tỉ lệ chuyển đổi trên báo cáo luôn bằng 0.
- **Nguyên nhân:** `paid` và `visits` đều là `int`, nên `paid / visits` là phép chia số nguyên. Ví dụ `30 / 100` cho kết quả `0`, vì phần lẻ bị bỏ. Gán kết quả vào biến `double` cũng không cứu được, vì phép chia đã làm xong trước.
- **Cách phát hiện:** viết test với trường hợp tử số nhỏ hơn mẫu số.
- **Cách sửa:** với số liệu thống kê, ép một vế sang `double` **trước** khi chia: `(double) paid / visits`. Với tiền, dùng `BigDecimal`.

### 5.4 Ép kiểu thu hẹp

- **Triệu chứng:** số lượng hoặc ID bị sai sau khi đổi kiểu.
- **Nguyên nhân:** `(int) someLong` chỉ giữ lại 32 bit thấp và không báo lỗi gì.
- **Cách phát hiện:** tìm trong code các chỗ ép `(int)` từ một giá trị `long`.
- **Cách sửa:** dùng `Math.toIntExact(someLong)` để nhận exception khi giá trị vượt khoảng của `int`.

:::pitfall Boxing trong vòng lặp lớn
`Long sum = 0L; for (Order o : orders) sum += o.totalVnd();` có thể tạo một object `Long` mới ở mỗi vòng lặp. Với hàng triệu đơn, GC phải dọn rất nhiều object không cần thiết.

Hãy dùng biến `long` khi tính toán, và chỉ box khi thật sự cần đưa kết quả vào collection.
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
**Câu trả lời ngắn:** Java luôn pass-by-value.

**Giải thích theo hai trường hợp:**

- Với kiểu nguyên thuỷ, giá trị số được sao chép vào tham số.
- Với object, thứ được sao chép là **tham chiếu**. Vì vậy method sửa được object và bên ngoài thấy thay đổi, nhưng nếu gán tham số sang object khác thì bên ngoài không bị ảnh hưởng.

**Minh hoạ:** so sánh `o.setDiscount(10)` với `o = new Order()`.

**Câu trả lời bị trừ điểm:** "kiểu nguyên thuỷ thì pass-by-value, còn object thì pass-by-reference".
:::

:::interview "Autoboxing có những bẫy gì?"
**Nêu bốn bẫy:**

1. Unboxing một giá trị `null` ném `NullPointerException`.
2. So sánh hai wrapper bằng `==` cho kết quả sai khi giá trị nằm ngoài cache -128..127.
3. `Long` và `Integer` không bao giờ `equals` nhau, dù cùng một số.
4. Boxing trong vòng lặp lớn tạo ra nhiều object thừa.

**Điểm cộng:** giải thích rằng đây là các lời gọi `Integer.valueOf` và `intValue()` do compiler sinh ra, và từ đó suy ra được cả bốn bẫy.
:::

## Key takeaways

- Biến nguyên thuỷ chứa giá trị; biến tham chiếu chứa tham chiếu tới object trên heap hoặc `null`.
- Java luôn pass-by-value; với object, thứ được sao chép là tham chiếu.
- Unboxing `null` ném NPE; so sánh wrapper bằng `equals`, không dùng `==`.
- `int` tràn âm thầm sau ~2,1 tỉ; dùng `long` và `Math.addExact` cho tổng tiền.
- Không dùng `double` cho tiền; dùng `long` theo đồng hoặc `BigDecimal` tạo từ `String`.
