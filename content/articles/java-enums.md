---
id: art-java-enums
slug: java-enums
title: "Enum trong Java: hằng số có kiểu, enum có hành vi, EnumSet và EnumMap"
summary: "Enum khác hằng số int/String ở đâu, bên trong enum là gì, cách gắn dữ liệu và hành vi vào từng giá trị, dùng EnumSet/EnumMap, và lưu enum vào database, JSON sao cho không vỡ khi thêm giá trị mới."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 35
tags: [enum, enumset, enummap, switch, state-machine, jpa-enumerated]
updatedAt: 2026-11-28
relatedQuestions: [q-java-34, q-java-35]
relatedArticles: [java-oop-fundamentals, java-core-essentials]
---

Trạng thái đơn hàng, phương thức thanh toán, vai trò người dùng: code backend nào cũng có những tập giá trị cố định như vậy. Nếu biểu diễn chúng bằng số `int` hay chuỗi `String`, bạn sẽ gặp đơn hàng ở trạng thái `7` không ai hiểu, hoặc `"PAID"` bị gõ thành `"PAYED"` mà compiler không kêu. Enum giải quyết đúng vấn đề này, và cũng là chỗ phỏng vấn hay hỏi về `ordinal()`, singleton và cách lưu xuống database.

## 1. Tổng quan: enum là gì và tại sao cần

Mục này trả lời: enum là gì, nó thay thế cách làm nào, và vì sao một Senior phải biết cả những bẫy khi lưu enum ra ngoài chương trình.

### 1.1 Vấn đề cần giải quyết

Module đơn hàng của **ShopNow** ban đầu lưu trạng thái bằng hằng số `int`: `0` là chờ thanh toán, `1` là đã thanh toán, `2` là đang giao, `3` là đã giao, `4` là đã huỷ. Sau vài tháng, ba lỗi xuất hiện:

- Một method nhận `int status` và được gọi với `discountPercent` do truyền nhầm tham số. Compiler không báo gì vì cả hai đều là `int`.
- Một bạn thêm trạng thái "đang đóng gói" vào **giữa** danh sách và đánh lại số. Mọi đơn hàng cũ trong database đổi nghĩa: đơn "đang giao" bỗng thành "đã giao".
- Logic "được phép chuyển từ trạng thái nào sang trạng thái nào" nằm rải rác trong 6 service, mỗi nơi một chuỗi `if`. Khi thêm trạng thái mới, sửa sót một chỗ là đơn đã huỷ lại được giao đi.

Ba lỗi đó có chung nguồn gốc: **tập giá trị cố định nhưng kiểu dữ liệu không cố định**. `int` chứa được 4 tỉ giá trị, còn nghiệp vụ chỉ có 5.

### 1.2 Enum là gì

**Enum** (enumeration, kiểu liệt kê) là một kiểu dữ liệu chỉ có **một tập object cố định, được đặt tên và biết trước lúc biên dịch**. Khai báo `enum OrderStatus { PENDING, PAID, SHIPPED, DELIVERED, CANCELLED }` tạo ra đúng 5 object; không ai tạo thêm được object thứ 6.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới các nút trên thang máy. Toà nhà 10 tầng có đúng 10 nút, mỗi nút có tên và vị trí cố định. Người dùng chỉ bấm được các nút có sẵn, không thể bấm "tầng 37". So với việc cho người dùng tự gõ số tầng (giống `int`), bảng nút loại bỏ mọi giá trị vô nghĩa ngay từ đầu.

Phép so sánh đúng ở chỗ tập giá trị bị khoá. Nó chưa nói hết: mỗi "nút" enum trong Java còn là một **object đầy đủ**, có thể mang dữ liệu (phí thanh toán, nhãn hiển thị) và hành vi (tính phí, kiểm tra chuyển trạng thái).

**Vị trí của enum trong hệ thống.** Enum thường nằm ở tầng domain và đi qua mọi tầng còn lại, mỗi lần qua biên giới lại phải đổi dạng:

```text
  JSON "PAID"      Controller       Service/Domain       Database
 ───────────────▶  OrderStatus  ──▶  OrderStatus   ──▶  cột VARCHAR 'PAID'
  (chuỗi)          (Jackson đổi)     (object enum)       (JPA đổi)
```

Bên trong chương trình, enum an toàn tuyệt đối. Rủi ro nằm ở **chỗ đổi dạng**: chuỗi lạ từ client, số thứ tự trong database, phiên bản service cũ chưa biết giá trị mới.

### 1.3 Dùng để làm gì

- **Trạng thái nghiệp vụ:** trạng thái đơn hàng, trạng thái thanh toán, trạng thái ticket hỗ trợ.
- **Loại có hành vi khác nhau:** phương thức thanh toán (COD, thẻ, ví) mỗi loại tính phí một kiểu.
- **Cấu hình cố định:** cấp độ log, vai trò người dùng (`ADMIN`, `SELLER`, `BUYER`), đơn vị tiền tệ hỗ trợ.
- **Tập quyền hoặc cờ:** `EnumSet<Permission>` thay cho bitmask `int` khó đọc.
- **Singleton an toàn:** enum một phần tử là cách tạo singleton chống được cả reflection và serialization.

Thư viện chuẩn của Java dùng enum rất nhiều: `java.time.DayOfWeek`, `java.util.concurrent.TimeUnit`, `java.nio.file.StandardOpenOption`, `Thread.State`.

### 1.4 Vì sao chọn enum (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Hằng số `int` (`static final int PAID = 1`) | Gọn, lưu DB dễ | Không có kiểu, truyền nhầm không báo lỗi, in ra chỉ thấy số | Code rất cũ, giao thức nhị phân |
| Hằng số `String` | Đọc được khi in ra | Gõ sai không báo lỗi, so sánh bằng `equals`, không gắn được hành vi | Giá trị do hệ thống ngoài quyết định |
| **Enum** | Có kiểu, compiler kiểm tra, gắn được dữ liệu và hành vi, `switch` kiểm tra đủ trường hợp | Thêm giá trị phải build lại; phải cẩn thận khi lưu ra ngoài | Tập giá trị do chính code quyết định |
| Bảng tham chiếu trong DB | Thêm giá trị không cần deploy | Không có kiểm tra lúc biên dịch, phải tra DB | Danh mục do người vận hành quản lý |

**Khi nào không nên dùng enum:**

- **Tập giá trị do người dùng hoặc admin tự thêm**, ví dụ danh mục sản phẩm, tỉnh thành có thể sáp nhập. Mỗi lần thêm mà phải build và deploy lại là sai công cụ; dùng bảng trong database.
- **Giá trị đến từ hệ thống bên ngoài mà bạn không kiểm soát**, ví dụ mã lỗi của cổng thanh toán có thể thêm mã mới bất kỳ lúc nào. Ép nó vào enum làm request lỗi ngay khi đối tác thêm mã; giữ nó là `String` và chỉ đổi sang enum cho các mã bạn thật sự xử lý.
- **Danh sách rất lớn** (hàng nghìn mã sản phẩm): enum là code, không phải dữ liệu.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (class, constructor, interface, override).

- **Mục 2**: thuật ngữ và mô hình tư duy "enum là class có số object cố định".
- **Mục 3**: compiler biến một enum thành gì, `values()`/`valueOf()`/`ordinal()` hoạt động ra sao, `EnumSet` và `EnumMap` bên trong là gì, enum đi qua JSON như thế nào.
- **Mục 4**: xây máy trạng thái đơn hàng, phí thanh toán, lưu enum vào database và JSON cho ShopNow.
- **Mục 5–6**: các bẫy hay gặp và bảng chọn cách biểu diễn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một enum có dữ liệu và hành vi, tránh được lỗi lưu `ordinal` vào database, và giải thích được vì sao enum là singleton tốt nhất.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ sẽ dùng trong bài để bạn tra lại khi đọc tới phần cơ chế.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Enum constant** | Một giá trị của enum; thực chất là một object `public static final` | `OrderStatus.PAID` |
| **`name()`** | Tên đúng như khai báo trong code, không đổi được | `PAID.name()` là `"PAID"` |
| **`ordinal()`** | Vị trí của constant trong khai báo, đếm từ 0 | `PENDING` là 0, `PAID` là 1 |
| **`values()`** | Method do compiler sinh, trả mảng mọi constant theo thứ tự khai báo | `OrderStatus.values()` |
| **`valueOf(String)`** | Tìm constant theo đúng `name()`; không có thì ném exception | `valueOf("PAID")` |
| **Constant-specific body** | Thân riêng của một constant, dùng để override method cho constant đó | `CARD { long fee(...) {...} }` |
| **`EnumSet`** | `Set` chuyên cho enum, lưu bằng dãy bit | `EnumSet.of(PAID, SHIPPED)` |
| **`EnumMap`** | `Map` có key là enum, lưu bằng mảng theo `ordinal` | `new EnumMap<>(OrderStatus.class)` |
| **Exhaustive switch** | `switch` mà compiler kiểm tra đã xử lý đủ mọi giá trị | `switch` expression trên enum, không cần `default` |

**Mô hình tư duy: enum là một class có số object cố định.**

```text
 enum OrderStatus                     Bộ nhớ heap
 ┌────────────────────────┐
 │ PENDING ───────────────┼──────▶ [OrderStatus name="PENDING" ordinal=0]
 │ PAID    ───────────────┼──────▶ [OrderStatus name="PAID"    ordinal=1]
 │ SHIPPED ───────────────┼──────▶ [OrderStatus name="SHIPPED" ordinal=2]
 │ ...                    │
 │ field, constructor,    │        Mỗi constant: đúng MỘT object
 │ method như class thường│        cho cả JVM (mỗi class loader)
 └────────────────────────┘
```

Ba hệ quả rút ra từ mô hình này, sẽ gặp lại suốt bài:

1. Vì mỗi constant chỉ có một object, so sánh bằng `==` là đúng và an toàn với `null`.
2. Vì enum là class, nó có field, constructor, method, implement được interface.
3. Vì tập object cố định, compiler và thư viện tối ưu được: `switch` kiểm tra đủ trường hợp, `EnumSet` chỉ cần một số `long`.

## 3. Cơ chế hoạt động

Mục này đi từ một dòng khai báo enum tới những gì JVM thực sự chạy, rồi tới hai collection chuyên dụng và đường đi của enum qua JSON. Hiểu phần này, bạn tự suy ra được mọi bẫy ở mục 5.

### 3.1 Compiler biến một enum thành gì

Khi bạn viết `enum OrderStatus { PENDING, PAID }`, compiler sinh ra một class gần tương đương với đoạn sau (rút gọn, chỉ để minh hoạ, bạn không tự viết được code này vì Java cấm kế thừa `Enum` trực tiếp):

```java
// Gần tương đương với những gì compiler sinh ra (rút gọn)
public final class OrderStatus extends java.lang.Enum<OrderStatus> {
    public static final OrderStatus PENDING = new OrderStatus("PENDING", 0);
    public static final OrderStatus PAID    = new OrderStatus("PAID", 1);

    private static final OrderStatus[] $VALUES = { PENDING, PAID };

    private OrderStatus(String name, int ordinal) { super(name, ordinal); }

    public static OrderStatus[] values() { return $VALUES.clone(); }  // luôn là bản sao
    public static OrderStatus valueOf(String name) {
        return Enum.valueOf(OrderStatus.class, name);
    }
}
```

Để ý ba chỗ: class là `final`, constructor là `private`, và `values()` trả **bản sao** của mảng.

Các bước diễn ra khi chương trình chạy:

1. **Lần đầu code chạm tới `OrderStatus`** (đọc một constant, gọi `values()`), JVM nạp class và chạy khối khởi tạo static.
2. Khối static gọi constructor **lần lượt theo thứ tự khai báo**, truyền tên và số thứ tự. Mỗi constant thành một object trên heap.
3. Các object được gán vào field `static final`, rồi gom vào mảng ẩn `$VALUES`.
4. JVM bảo đảm khởi tạo static chỉ chạy một lần, kể cả khi nhiều thread cùng chạm vào class. Vì vậy các constant được tạo **đúng một lần, an toàn đa luồng**, không cần `synchronized`.
5. Từ đây, mọi chỗ dùng `OrderStatus.PAID` đều nhận cùng một tham chiếu.

**Lớp `java.lang.Enum` cho sẵn những gì.** Mọi enum kế thừa từ `Enum`, nên có sẵn:

| Method | Hành vi | Ghi chú |
|---|---|---|
| `name()` | Trả tên khai báo | `final`, không override được |
| `toString()` | Mặc định trả `name()` | Override được để hiển thị đẹp hơn |
| `ordinal()` | Vị trí khai báo | `final`; đổi thứ tự khai báo là đổi giá trị |
| `equals()`, `hashCode()` | So sánh định danh (identity) | `final`; `hashCode` có thể khác giữa hai lần chạy JVM |
| `compareTo()` | So sánh theo `ordinal` | Đổi thứ tự khai báo là đổi kết quả sắp xếp |
| `getDeclaringClass()` | Class enum chứa constant | Dùng thay `getClass()`, xem mục 3.2 |

**Những điều compiler cấm**, và lý do:

- Không gọi `new OrderStatus(...)` ở bất kỳ đâu: nếu được, tập giá trị không còn cố định.
- Không `extends` enum, cũng không cho enum `extends` class khác (nó đã kế thừa `Enum`). Enum vẫn **implement được interface**.
- Constructor không được đọc field `static` không phải hằng số của chính enum đó. Lý do: lúc constructor chạy cho `PENDING`, khối static chưa chạy xong, field static còn rỗng. Compiler báo lỗi "illegal reference to static field from initializer".

**Hệ quả thực tế:** enum là cách duy nhất trong Java có được "một tập object cố định, khởi tạo lười, an toàn đa luồng" mà không phải viết thêm dòng nào. Đó cũng là lý do enum một phần tử là singleton tốt nhất (mục 3.5).

### 3.2 Enum có dữ liệu và có hành vi

Enum không chỉ là cái tên. Bạn thêm field và constructor như class thường; giá trị truyền vào nằm trong ngoặc sau tên constant.

```java
public enum PaymentMethod {
    COD("Thanh toán khi nhận hàng", 15_000),
    CARD("Thẻ ngân hàng", 0),
    E_WALLET("Ví điện tử", 0);

    private final String label;     // nên để final: enum dùng chung toàn JVM
    private final long baseFeeVnd;

    PaymentMethod(String label, long baseFeeVnd) {   // ngầm định là private
        this.label = label;
        this.baseFeeVnd = baseFeeVnd;
    }

    public String label() { return label; }
    public long baseFeeVnd() { return baseFeeVnd; }
}
```

Field nên luôn là `final`. Một constant enum là object dùng chung cho mọi request; field có thể sửa giống một biến global, thread này sửa thì thread khác thấy.

**Hành vi khác nhau cho từng constant.** Khi mỗi constant tính toán khác nhau, có hai cách:

1. **Một method chung với `switch`** bên trong enum. Hợp khi logic ngắn.
2. **Method `abstract`** khai báo trong enum, mỗi constant có thân riêng (constant-specific body) để override. Compiler bắt mọi constant phải cài đặt, nên thêm constant mới mà quên cài là lỗi biên dịch.

Ở cách 2, mỗi constant có thân riêng thực chất là một **lớp con ẩn danh** của enum. Đây là chi tiết duy nhất phá vỡ quy tắc "enum là `final`": compiler sinh thêm các lớp `PaymentMethod$1`, `PaymentMethod$2`. Hệ quả: `CARD.getClass()` trả về `PaymentMethod$1`, không phải `PaymentMethod`. Code nào dùng `getClass()` để nhận diện kiểu enum (ví dụ khi serialize, khi tra map theo class) sẽ sai; hãy dùng `getDeclaringClass()`.

**Hệ quả thực tế:** đặt dữ liệu và hành vi vào enum gom logic về một chỗ. Khi thêm `BNPL` (mua trước trả sau), bạn chỉ sửa enum và compiler chỉ ra mọi chỗ còn thiếu, thay vì đi tìm 6 chuỗi `if` rải rác.

### 3.3 `values()`, `valueOf()` và `ordinal()`

Ba method này là cầu nối giữa enum và thế giới bên ngoài, và cũng là nơi phát sinh nhiều lỗi nhất.

**`values()`** trả **mảng mới** mỗi lần gọi (bản sao của `$VALUES`), vì mảng trong Java sửa được và Java không muốn ai ghi đè mảng gốc. Gọi `values()` trong vòng lặp nóng (mỗi request, mỗi dòng dữ liệu) là tạo rác liên tục. Nếu cần duyệt thường xuyên, lưu một lần vào `List.of(values())` hoặc dùng `EnumSet.allOf`.

**`valueOf(String)`** tra theo `name()` **chính xác từng ký tự**:

| Đầu vào | Kết quả |
|---|---|
| `"PAID"` | `OrderStatus.PAID` |
| `"paid"` | `IllegalArgumentException: No enum constant ...OrderStatus.paid` |
| `" PAID"` (có khoảng trắng) | `IllegalArgumentException` |
| `null` | `NullPointerException: Name is null` |

Bên dưới, lần gọi đầu tiên `Enum.valueOf` dựng một `Map<String, T>` từ các constant, các lần sau chỉ tra map. Chi phí nhỏ, nhưng chuỗi từ client không bao giờ đáng tin: luôn bọc `valueOf` hoặc dùng method tra cứu riêng trả `Optional`.

**`ordinal()`** là số thứ tự khai báo. Nó tồn tại để `EnumSet`, `EnumMap` dùng nội bộ. Tài liệu Javadoc của `Enum.ordinal()` ghi rõ: hầu hết lập trình viên không cần dùng method này. Lý do: `ordinal` đổi mỗi khi ai đó chèn, xoá hay sắp xếp lại constant. Lưu nó ra ngoài chương trình (database, file, cache, message Kafka) là chôn một quả mìn hẹn giờ, đúng như lỗi thứ hai ở mục 1.1.

**Hệ quả thực tế:** bên trong JVM, dùng enum thoải mái. Khi đưa ra ngoài, dùng `name()` hoặc một mã ổn định do bạn tự đặt; khi đọc vào, tra cứu có kiểm soát lỗi.

### 3.4 `EnumSet` và `EnumMap` bên trong

Vì tập constant cố định và mỗi constant có `ordinal` liên tục từ 0, Java có hai collection tận dụng điều đó.

**`EnumSet`** lưu tập hợp dưới dạng **dãy bit**: bit thứ `i` bật nghĩa là constant có `ordinal == i` nằm trong tập.

```text
 OrderStatus:   PENDING PAID SHIPPED DELIVERED CANCELLED
 ordinal:          0      1     2        3         4

 EnumSet.of(PAID, SHIPPED)  →  một số long, các bit:  ...0 0 1 1 0
                                                          4 3 2 1 0
 contains(SHIPPED)  →  kiểm tra bit 2   (một phép AND)
 addAll / retainAll →  phép OR / AND giữa hai số long
```

Các bước khi gọi `EnumSet.of(PAID, SHIPPED)`:

1. `EnumSet` xem enum có bao nhiêu constant. Từ 64 trở xuống, nó tạo `RegularEnumSet` dùng **một** số `long`; trên 64, tạo `JumboEnumSet` dùng mảng `long[]`.
2. Với mỗi phần tử, bật bit tại vị trí `ordinal()`.
3. `contains`, `add`, `remove` là phép toán bit, độ phức tạp O(1) và gần như không tốn bộ nhớ.
4. Duyệt tập theo thứ tự bit, tức **thứ tự khai báo**, không phải thứ tự thêm vào.

**`EnumMap`** lưu value trong một **mảng** có độ dài bằng số constant; value của key `k` nằm ở ô `k.ordinal()`. Không cần tính hash, không có va chạm, duyệt theo thứ tự khai báo.

| Đặc điểm | `HashSet<OrderStatus>` / `HashMap` | `EnumSet` / `EnumMap` |
|---|---|---|
| Cấu trúc | Bảng băm, mỗi phần tử một node | Dãy bit / mảng theo `ordinal` |
| Thứ tự duyệt | Không xác định | Thứ tự khai báo |
| Key `null` | Cho phép | Không cho phép (`NullPointerException`) |
| An toàn đa luồng | Không | Không (bọc `Collections.synchronized...` nếu cần) |
| Hợp khi | Key không phải enum | Key là enum: luôn dùng loại này |

Lưu ý: `EnumSet`, `EnumMap` dùng `ordinal` **chỉ bên trong bộ nhớ**, nên đổi thứ tự khai báo không làm hỏng dữ liệu. Điều đó khác hẳn với việc bạn tự lưu `ordinal` xuống database.

**Hệ quả thực tế:** quy tắc của Effective Java là "dùng `EnumSet` thay cho bit field" và "dùng `EnumMap` thay cho mảng đánh chỉ số bằng `ordinal`". Code vừa nhanh vừa đọc được: `EnumSet.of(READ_ORDER, REFUND)` rõ hơn `0b0101` rất nhiều.

### 3.5 Vì sao enum là singleton an toàn nhất

**Singleton** là class chỉ có đúng một object. Cách viết bằng class thường (constructor `private` + field `static`) có hai lỗ hổng:

- **Reflection** gọi được constructor `private` sau `setAccessible(true)`, tạo ra object thứ hai.
- **Serialization**: đọc lại một object đã serialize tạo ra object mới, trừ khi bạn tự viết `readResolve()`.

Enum vá cả hai lỗ ở tầng JVM:

1. `Constructor.newInstance` kiểm tra nếu class là enum thì ném `IllegalArgumentException: Cannot reflectively create enum objects`.
2. Cơ chế serialization của Java ghi enum **theo tên**, và khi đọc lại thì gọi `valueOf` để lấy đúng object có sẵn, không tạo mới.
3. Khởi tạo static do JVM bảo đảm chỉ chạy một lần (mục 3.1), nên không cần double-checked locking.

Hạn chế: singleton bằng enum không khởi tạo lười theo ý bạn (nó khởi tạo khi class được nạp, thường là đủ lười), và không kế thừa được class khác. Trong ứng dụng Spring, bạn hầu như không tự viết singleton: bean mặc định đã là singleton do container quản lý. Singleton enum hợp với code không chạy trong container, như thư viện hoặc công cụ dòng lệnh.

### 3.6 Enum đi qua JSON và database thế nào

Đây là "chỗ đổi dạng" đã nhắc ở mục 1.2. Sơ đồ dưới đây theo một request đổi trạng thái đơn hàng của ShopNow, từ chuỗi JSON tới cột trong database, kèm nhánh lỗi khi client gửi giá trị không hợp lệ.

```flow
title: Enum OrderStatus đi từ JSON tới database
actors: Client, Jackson, OrderService, Database
Client -> Jackson: PATCH /orders/42 {"status":"SHIPPED"} | Trên đường truyền, enum chỉ là một chuỗi.
Jackson -> Jackson: OrderStatus.valueOf("SHIPPED") | Mặc định Jackson tra theo name(), phân biệt hoa thường.
Jackson -> OrderService: changeStatus(42, SHIPPED) | Từ đây trở đi là object enum, compiler kiểm tra được kiểu.
OrderService -> OrderService: current.canTransitionTo(SHIPPED) | Quy tắc chuyển trạng thái nằm trong chính enum.
OrderService -> Database: UPDATE orders SET status = 'SHIPPED' | Với @Enumerated(EnumType.STRING), JPA ghi name().
Database --> OrderService: 1 row updated
OrderService --> Client: 200 OK
note: Nhánh lỗi: client gửi "shipped" (chữ thường)
Client -> Jackson: PATCH /orders/42 {"status":"shipped"}
Jackson -x Client: 400 Bad Request (InvalidFormatException) | valueOf không tìm thấy; Spring đổi lỗi đọc JSON thành 400.
```

Sơ đồ cho thấy enum chỉ "là enum" ở đoạn giữa. Hai đầu là chuỗi, và ở mỗi đầu có một thư viện đổi dạng với **quy ước mặc định riêng**:

| Thư viện | Mặc định | Hệ quả |
|---|---|---|
| Jackson (đọc/ghi JSON) | Dùng `name()` | Đổi tên constant là đổi API, client cũ vỡ |
| JPA `@Enumerated` | **`EnumType.ORDINAL`** nếu không ghi gì | Lưu số thứ tự, chèn constant là hỏng dữ liệu cũ |
| Serialization của Java | Dùng `name()` | Đổi tên constant thì không đọc lại được dữ liệu cũ |

Dòng thứ hai là bẫy nặng nhất: JPA mặc định lưu `ordinal`. Chỉ cần quên ghi `@Enumerated(EnumType.STRING)`, bạn đã có đúng lỗi thứ hai ở mục 1.1.

**Hệ quả thực tế:** quyết định "enum ra ngoài dưới dạng gì" một lần cho cả dự án, ghi rõ trong code (annotation, converter), và không bao giờ để mặc định của thư viện quyết định thay.

## 4. Sử dụng trong thực tế

Mục này giải lại ba lỗi của ShopNow ở mục 1.1 bằng code chạy được trên Java 21 và Spring Boot 3.x, rồi thêm các tình huống hay gặp khác khi làm việc với enum.

### 4.1 Máy trạng thái đơn hàng nằm trong enum

Bối cảnh: quy tắc "trạng thái nào chuyển được sang trạng thái nào" đang rải rác ở 6 service. Ta gom về chính enum `OrderStatus`.

Đoạn code dưới đây khai báo các trạng thái và tập trạng thái kế tiếp hợp lệ. Để ý hai điểm: tập kế tiếp được dựng trong khối `static` (sau khi mọi constant đã tồn tại), và dùng `EnumSet` thay cho `Set` thường.

```java
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

public enum OrderStatus {
    PENDING, PAID, PACKING, SHIPPED, DELIVERED, CANCELLED;

    private static final Map<OrderStatus, Set<OrderStatus>> NEXT = new EnumMap<>(OrderStatus.class);

    static {   // chạy SAU khi mọi constant đã được tạo
        NEXT.put(PENDING,   EnumSet.of(PAID, CANCELLED));
        NEXT.put(PAID,      EnumSet.of(PACKING, CANCELLED));
        NEXT.put(PACKING,   EnumSet.of(SHIPPED));
        NEXT.put(SHIPPED,   EnumSet.of(DELIVERED));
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

Vì sao không truyền tập kế tiếp qua constructor, kiểu `PENDING(EnumSet.of(PAID, CANCELLED))`? Vì lúc constructor của `PENDING` chạy, `PAID` chưa được tạo (nó khai báo sau), nên giá trị là `null`. Đó là hệ quả trực tiếp của thứ tự khởi tạo ở mục 3.1. Khối `static` đặt sau danh sách constant giải quyết gọn chuyện này.

Service giờ chỉ còn một dòng kiểm tra:

```java
public void changeStatus(Order order, OrderStatus target) {
    OrderStatus current = order.getStatus();
    if (!current.canTransitionTo(target)) {
        throw new InvalidStatusTransitionException(current, target);
    }
    order.setStatus(target);
}
```

**Cách kiểm chứng.** Một test duyệt mọi cặp trạng thái và khẳng định không ai thoát khỏi trạng thái cuối, không ai quay về `PENDING`:

```java
@Test
void final_states_have_no_exit_and_nobody_returns_to_pending() {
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

Test này duyệt `values()` nên tự bao phủ trạng thái mới thêm sau này. Nếu ai đó thêm `RETURNED` mà quên khai báo trong `NEXT`, `NEXT.get(RETURNED)` trả `null` và test ném `NullPointerException` ngay, trước khi lên production.

**Biến thể:** khi quy tắc chuyển trạng thái phức tạp hơn (cần điều kiện: "chỉ huỷ được khi chưa quá 30 phút"), giữ phần "được phép về mặt cấu trúc" trong enum và đặt điều kiện nghiệp vụ ở service, hoặc dùng thư viện máy trạng thái riêng như Spring Statemachine nếu luồng thực sự lớn.

### 4.2 Phí thanh toán: mỗi constant một hành vi

Bối cảnh: mỗi phương thức thanh toán tính phí khác nhau. COD cố định 15.000 đồng, thẻ 1,1% giá trị đơn (tối thiểu 2.000 đồng), ví điện tử miễn phí cho đơn từ 200.000 đồng (số liệu minh hoạ). Ta dùng method `abstract` để compiler bắt mọi phương thức phải tự khai báo cách tính.

```java
public enum PaymentMethod {
    COD("Thanh toán khi nhận hàng") {
        @Override public long feeVnd(long orderTotalVnd) { return 15_000; }
    },
    CARD("Thẻ ngân hàng") {
        @Override public long feeVnd(long orderTotalVnd) {
            long fee = Math.round(orderTotalVnd * 0.011);   // 1,1%
            return Math.max(fee, 2_000);
        }
    },
    E_WALLET("Ví điện tử") {
        @Override public long feeVnd(long orderTotalVnd) {
            return orderTotalVnd >= 200_000 ? 0 : 3_000;
        }
    };

    private final String label;

    PaymentMethod(String label) { this.label = label; }

    public String label() { return label; }

    public abstract long feeVnd(long orderTotalVnd);   // mỗi constant bắt buộc cài đặt
}
```

Gọi: `PaymentMethod.CARD.feeVnd(1_000_000)` trả `11000`. Nếu ngày mai thêm `BNPL` mà quên viết `feeVnd`, code không biên dịch được. Đó là lợi ích chính so với một chuỗi `if` ở service.

Dùng `double` (`0.011`) ở đây chấp nhận được vì kết quả được làm tròn ngay về `long` và sai số nhỏ hơn 1 đồng. Nếu cần tỉ lệ lẻ chính xác (thuế, chia hoa hồng), dùng `BigDecimal` như trong bài [Kiểu dữ liệu trong Java](java-types-and-values).

**Khi nào chọn `switch` thay vì method abstract.** Từ Java 14, `switch` expression trên enum được compiler kiểm tra đủ trường hợp nếu không có `default`:

```java
static String shippingNote(PaymentMethod m) {
    return switch (m) {          // không có default: thiếu constant là lỗi biên dịch
        case COD      -> "Chuẩn bị tiền mặt khi nhận hàng";
        case CARD     -> "Đã trừ tiền thẻ";
        case E_WALLET -> "Đã trừ tiền ví";
    };
}
```

Cách này hợp khi logic thuộc về **tầng khác** (ghi chú giao hàng là chuyện của module giao vận, không nên nhét vào enum thanh toán). Quy tắc chọn: logic thuộc bản chất của giá trị thì đặt trong enum; logic của một tầng cụ thể thì dùng `switch` ở tầng đó. Đừng thêm `default` vào `switch` expression trên enum, vì `default` tắt mất kiểm tra đủ trường hợp.

### 4.3 Lưu enum vào database đúng cách

Bối cảnh: sửa lỗi thứ hai ở mục 1.1, khi đơn hàng cũ đổi nghĩa vì `ordinal` thay đổi.

**Phiên bản sai** (đang chạy ở ShopNow): field không ghi `@Enumerated`, nên JPA dùng mặc định `ORDINAL` và cột `status` lưu số.

```java
@Entity
public class Order {
    @Id private Long id;

    private OrderStatus status;   // SAI: mặc định EnumType.ORDINAL, lưu 0, 1, 2...
}
```

**Phiên bản đúng, cách 1: lưu tên.** Một annotation là đủ:

```java
@Enumerated(EnumType.STRING)
@Column(name = "status", length = 20, nullable = false)
private OrderStatus status;       // lưu 'PAID', 'SHIPPED'...
```

Giờ chèn `PACKING` vào giữa danh sách không ảnh hưởng dữ liệu cũ. Đổi lại, bạn **không được đổi tên** constant nữa, vì tên đã thành dữ liệu. Muốn đổi tên thì phải kèm script migration.

**Phiên bản đúng, cách 2: mã ổn định tự đặt.** Khi cột cần ngắn, hoặc tên trong code muốn được tự do đổi, gắn một mã riêng và dùng `AttributeConverter`:

```java
import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;
import java.util.Arrays;

public enum RefundReason {
    DAMAGED("DMG"), WRONG_ITEM("WRG"), LATE_DELIVERY("LTE");

    private final String code;
    RefundReason(String code) { this.code = code; }
    public String code() { return code; }

    public static RefundReason fromCode(String code) {
        return Arrays.stream(values())
                .filter(r -> r.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Mã lý do không hợp lệ: " + code));
    }
}

@Converter(autoApply = true)   // tự áp cho mọi field kiểu RefundReason
class RefundReasonConverter implements AttributeConverter<RefundReason, String> {
    @Override public String convertToDatabaseColumn(RefundReason r) { return r == null ? null : r.code(); }
    @Override public RefundReason convertToEntityAttribute(String c) { return c == null ? null : RefundReason.fromCode(c); }
}
```

`fromCode` duyệt `values()` mỗi lần gọi, tức tạo một mảng mới. Với enum 3 phần tử và tần suất đọc vừa phải, như vậy là đủ. Nếu method này nằm trên đường nóng (gọi hàng triệu lần mỗi phút), dựng sẵn một `Map<String, RefundReason>` trong khối `static`.

**Chuyển dữ liệu cũ từ số sang chuỗi.** Đổi `ORDINAL` sang `STRING` trên bảng đang có dữ liệu cần migration theo **thứ tự khai báo cũ**, không phải thứ tự hiện tại:

```sql
-- Thứ tự cũ: 0 PENDING, 1 PAID, 2 SHIPPED, 3 DELIVERED, 4 CANCELLED
ALTER TABLE orders ADD COLUMN status_text VARCHAR(20);
UPDATE orders SET status_text = CASE status
    WHEN 0 THEN 'PENDING'  WHEN 1 THEN 'PAID'      WHEN 2 THEN 'SHIPPED'
    WHEN 3 THEN 'DELIVERED' WHEN 4 THEN 'CANCELLED' END;
```

Sau đó kiểm tra `SELECT status_text, count(*) FROM orders GROUP BY status_text` không có dòng `NULL`, rồi mới xoá cột cũ và đổi tên cột mới. Với bảng lớn đang chạy, làm theo các bước trong bài migration không downtime của chủ đề Database.

### 4.4 Enum trong JSON: nhận chuỗi lạ mà không sập

Bối cảnh: app mobile phiên bản mới gửi `"paymentMethod": "BNPL"` trong khi backend chưa deploy bản có `BNPL`. Mặc định Jackson ném `InvalidFormatException`, Spring trả 400 cho toàn bộ request.

Với **dữ liệu đầu vào từ client**, trả 400 thường là đúng: client gửi giá trị server không hiểu. Nhưng với **dữ liệu đọc từ hệ thống khác** (webhook của đối tác, message từ service khác đã deploy trước), một giá trị mới không nên làm hỏng cả luồng. Jackson có sẵn cấu hình cho trường hợp đó:

```java
import com.fasterxml.jackson.annotation.JsonEnumDefaultValue;

public enum PartnerOrderState {
    CREATED, CONFIRMED, CANCELLED,
    @JsonEnumDefaultValue UNKNOWN      // dùng khi gặp giá trị chưa biết
}
```

```yaml
spring:
  jackson:
    deserialization:
      read-unknown-enum-values-using-default-value: true
```

Giờ chuỗi `"REFUNDED"` mà đối tác mới thêm được đọc thành `UNKNOWN`. Code xử lý cần có nhánh rõ ràng cho `UNKNOWN` (log cảnh báo, đưa vào hàng đợi xem xét), không được coi nó như một trạng thái thành công.

**Kiểm chứng:** viết test đọc JSON có giá trị lạ bằng `ObjectMapper` lấy từ Spring context (để dùng đúng cấu hình), khẳng định kết quả là `UNKNOWN`. Theo dõi log cảnh báo để biết khi nào đối tác thêm giá trị mới.

**Biến thể:** khi tên hiển thị trong JSON khác tên constant (`"e-wallet"` thay vì `E_WALLET`), đặt `@JsonProperty("e-wallet")` trên constant, hoặc `@JsonValue` trên method trả mã. Cả hai cách đều khiến chuỗi trong API độc lập với tên trong code.

### 4.5 Phân quyền bằng `EnumSet`

Bối cảnh: mỗi vai trò ở trang quản trị ShopNow có một tập quyền. Code cũ dùng bitmask `int` (`perms & 0x04`), không ai nhớ bit nào là quyền gì.

```java
import java.util.EnumSet;
import java.util.Set;

enum Permission { VIEW_ORDER, EDIT_ORDER, REFUND, MANAGE_PRODUCT, VIEW_REPORT }

enum Role {
    SUPPORT(EnumSet.of(Permission.VIEW_ORDER, Permission.REFUND)),
    SELLER(EnumSet.of(Permission.VIEW_ORDER, Permission.EDIT_ORDER, Permission.MANAGE_PRODUCT)),
    ADMIN(EnumSet.allOf(Permission.class));

    private final Set<Permission> permissions;

    Role(EnumSet<Permission> permissions) {
        this.permissions = Set.copyOf(permissions);  // bản bất biến: không ai thêm quyền lúc chạy
    }

    public boolean can(Permission p) { return permissions.contains(p); }
}
```

Ở đây `Role` truyền được `EnumSet` qua constructor vì `Permission` là **một enum khác**, đã được khởi tạo xong trước khi `Role` cần đến. Khác với mục 4.1, nơi một enum tham chiếu tới chính constant của nó.

`Set.copyOf` tạo bản không sửa được. Nếu giữ nguyên `EnumSet` (sửa được) trong field, một đoạn code bất cẩn gọi `role.permissions().add(REFUND)` sẽ cấp quyền hoàn tiền cho **mọi** người dùng có vai trò đó trên toàn JVM, vì constant enum dùng chung. Đổi lại, `Set.copyOf` mất cấu trúc dãy bit; nếu cần cả tốc độ lẫn bất biến, giữ `EnumSet` trong field và chỉ trả ra `Collections.unmodifiableSet(permissions)`.

**Kiểm chứng:** test khẳng định `Role.SUPPORT.can(Permission.MANAGE_PRODUCT)` là `false`; và test rằng sửa tập quyền trả ra ném `UnsupportedOperationException`.

### 4.6 Đếm đơn theo trạng thái bằng `EnumMap`

Bối cảnh: dashboard cần đếm số đơn theo trạng thái, hiển thị đúng thứ tự luồng nghiệp vụ.

```java
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

Map<OrderStatus, Long> countByStatus(List<Order> orders) {
    return orders.stream().collect(Collectors.groupingBy(
            Order::getStatus,
            () -> new EnumMap<>(OrderStatus.class),   // thay cho HashMap mặc định
            Collectors.counting()));
}
```

Tham số thứ hai của `groupingBy` là nhà máy tạo map. Mặc định nó dùng `HashMap`, kết quả in ra theo thứ tự bất kỳ. Với `EnumMap`, kết quả luôn theo thứ tự khai báo `PENDING → PAID → ... → CANCELLED`, đúng thứ tự dashboard cần mà không phải sắp xếp. Trạng thái không có đơn nào sẽ vắng mặt trong map; nếu dashboard cần hiện số 0, duyệt `OrderStatus.values()` và dùng `getOrDefault(status, 0L)`.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler. Phần lớn chỉ lộ ra khi dữ liệu đã nằm ngoài chương trình.

### 5.1 Lưu `ordinal` xuống database

- **Triệu chứng:** sau một lần deploy, đơn hàng cũ hiển thị sai trạng thái, dù không ai chạy script sửa dữ liệu.
- **Nguyên nhân:** field enum trong entity không có `@Enumerated(EnumType.STRING)`, JPA lưu `ordinal`. Lần deploy đó chèn một constant vào giữa danh sách, mọi số phía sau dịch đi một.
- **Cách phát hiện:** cột enum trong database có kiểu số (`INTEGER`, `SMALLINT`); tìm entity có field enum mà không có `@Enumerated` hoặc converter. Có thể viết test ArchUnit hoặc test duyệt metamodel để bắt lỗi này.
- **Cách sửa:** chuyển sang `EnumType.STRING` hoặc converter với mã ổn định, kèm migration dữ liệu theo thứ tự cũ (mục 4.3). Quy ước dự án: chỉ thêm constant ở **cuối** nếu buộc phải giữ `ORDINAL`.

### 5.2 `valueOf` với dữ liệu không tin cậy

- **Triệu chứng:** API trả 500 khi client gửi `?status=paid` (chữ thường) hoặc để trống.
- **Nguyên nhân:** code gọi thẳng `OrderStatus.valueOf(param)`. Chuỗi sai hoa thường ném `IllegalArgumentException`, `null` ném `NullPointerException`, cả hai không được xử lý nên thành lỗi 500.
- **Cách phát hiện:** log lỗi có "No enum constant" hoặc "Name is null"; tìm các chỗ gọi `valueOf` trên giá trị lấy từ request, file, message.
- **Cách sửa:** viết method tra cứu riêng trả `Optional` hoặc ném exception nghiệp vụ có mã lỗi 400; chuẩn hoá đầu vào nếu nghiệp vụ cho phép (`trim().toUpperCase(Locale.ROOT)`). Trong Spring MVC, khai báo tham số kiểu enum (`@RequestParam OrderStatus status`) để Spring tự đổi và trả 400 khi sai.

### 5.3 Field có thể sửa trong enum

- **Triệu chứng:** phí thanh toán đột nhiên sai cho **mọi** người dùng sau khi một request đặc biệt chạy qua; khởi động lại thì hết.
- **Nguyên nhân:** enum có field không `final` kèm setter, ví dụ `CARD.setFeeRate(0)` được gọi trong một luồng khuyến mãi. Constant enum dùng chung toàn JVM, nên thay đổi lan sang mọi thread. Đây thực chất là biến global có thể sửa, thêm cả nguy cơ race condition.
- **Cách phát hiện:** tìm field không `final` hoặc setter trong enum; công cụ phân tích tĩnh (SonarQube) có quy tắc cảnh báo enum có field sửa được.
- **Cách sửa:** mọi field trong enum là `final` và kiểu bất biến; dữ liệu thay đổi theo thời gian (phí theo chiến dịch) chuyển sang cấu hình hoặc database.

### 5.4 Thêm constant mà service khác chưa biết

- **Triệu chứng:** service A thêm trạng thái `RETURNED` và bắt đầu gửi message chứa nó. Service B (deploy riêng, chưa cập nhật) ném lỗi đọc JSON cho mọi message có `RETURNED`, message bị đẩy vào hàng lỗi.
- **Nguyên nhân:** hai service dùng chung "hợp đồng" enum qua message nhưng deploy độc lập. Service đọc chưa biết giá trị mới.
- **Cách phát hiện:** lỗi deserialize tăng đột biến ngay sau lần deploy của bên gửi.
- **Cách sửa:** bên đọc dùng giá trị mặc định cho giá trị lạ (mục 4.4); thứ tự deploy là **bên đọc trước, bên gửi sau**; coi việc thêm constant vào enum đi qua biên giới service là thay đổi hợp đồng API.

:::pitfall `default` trong switch trên enum
Viết `default -> 0` trong `switch` expression trên enum "cho chắc" sẽ tắt kiểm tra đủ trường hợp của compiler. Khi thêm constant mới, code vẫn biên dịch và lặng lẽ đi vào nhánh `default`, thường là tính sai chứ không báo lỗi. Với enum do chính bạn kiểm soát, bỏ `default` để compiler làm việc thay bạn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi biểu diễn và lưu trữ một tập giá trị cố định.

**Biểu diễn tập giá trị trong code:**

| Tiêu chí | Hằng số `int`/`String` | Enum | Sealed interface + record |
|---|---|---|---|
| Kiểm tra kiểu lúc biên dịch | Không | Có | Có |
| Mỗi giá trị mang dữ liệu khác nhau lúc chạy | Không | Không (dữ liệu cố định mỗi constant) | Có (mỗi object một bộ dữ liệu) |
| Số object | Không giới hạn | Cố định | Không giới hạn, nhưng tập **kiểu** cố định |
| `switch` kiểm tra đủ trường hợp | Không | Có | Có (Java 21) |
| Hợp khi | Code cũ, giá trị từ bên ngoài | Tập giá trị cố định, không kèm dữ liệu riêng | Mỗi trường hợp mang dữ liệu riêng, ví dụ `PaymentResult.Failed(reason)` |

Enum và sealed interface bổ sung cho nhau: `OrderStatus.PAID` không cần dữ liệu riêng nên là enum; "kết quả thanh toán thất bại kèm lý do và mã lỗi" cần dữ liệu riêng mỗi lần nên là record trong sealed interface (xem bài [OOP trong Java](java-oop-fundamentals)).

**Lưu enum ra ngoài chương trình:**

| Cách | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| `ordinal` | Cột nhỏ | Đổi thứ tự là hỏng dữ liệu | Không dùng, trừ dữ liệu sống ngắn trong bộ nhớ |
| `name()` | Đơn giản, đọc được khi query | Đổi tên constant cần migration | Mặc định cho hầu hết dự án |
| Mã ổn định tự đặt | Tên code tự do đổi, cột ngắn | Thêm converter và method tra cứu | Hợp đồng lâu dài, dữ liệu chia sẻ nhiều hệ thống |
| Kiểu enum gốc của DB (PostgreSQL `CREATE TYPE`) | DB tự kiểm tra giá trị | Thêm giá trị cần `ALTER TYPE`, ORM cấu hình thêm | Đội quản lý chặt schema |

**Cây quyết định nhanh:**

```text
Tập giá trị do ai quyết định?
├─ Người vận hành/khách hàng thêm lúc chạy  → bảng trong database
├─ Hệ thống bên ngoài                        → String, đổi sang enum có UNKNOWN
└─ Chính code của bạn
   ├─ Mỗi trường hợp mang dữ liệu riêng      → sealed interface + record
   └─ Không                                  → enum
        └─ Ra khỏi JVM? → name() hoặc mã ổn định, KHÔNG ordinal
```

## 7. Góc phỏng vấn

Người phỏng vấn hỏi enum để xem bạn có hiểu enum là class, và có từng chịu hậu quả khi lưu enum ra ngoài hay không.

:::interview "Enum trong Java khác hằng số int ở đâu? Vì sao không nên lưu ordinal vào database?"
**Ý chính cần nói:**

1. Enum là một **kiểu riêng** có tập object cố định, compiler kiểm tra kiểu: không truyền nhầm được một `int` bất kỳ vào chỗ cần `OrderStatus`.
2. Enum là class: có field, constructor `private`, method, implement interface; từng constant override được method.
3. Mỗi constant là một object duy nhất, tạo trong khởi tạo static (an toàn đa luồng), nên so sánh bằng `==` được.
4. `ordinal()` là vị trí khai báo, đổi khi chèn hoặc sắp xếp lại constant. Lưu nó ra database thì dữ liệu cũ đổi nghĩa. JPA mặc định là `EnumType.ORDINAL`, nên phải ghi rõ `EnumType.STRING` hoặc dùng converter với mã ổn định.

**Điểm cộng:** nhắc `EnumSet` (dãy bit) và `EnumMap` (mảng theo `ordinal`) là nơi `ordinal` được dùng đúng, vì chỉ nằm trong bộ nhớ.

**Câu trả lời bị trừ điểm:** "enum chỉ là danh sách hằng số cho dễ đọc", hoặc không biết JPA lưu enum mặc định dưới dạng gì.
:::

:::interview "Vì sao enum là cách viết singleton tốt nhất?"
**Trả lời theo ba lỗ hổng của singleton thường:**

- Đa luồng: constant được tạo trong khởi tạo static, JVM bảo đảm chạy một lần.
- Reflection: `Constructor.newInstance` từ chối tạo object enum.
- Serialization: enum được ghi theo tên và đọc lại bằng `valueOf`, không tạo object mới.

**Nêu giới hạn:** không kế thừa được class khác; trong Spring thì dùng bean singleton của container thay vì tự viết.

**Câu trả lời bị trừ điểm:** chỉ nói "vì Effective Java khuyên vậy" mà không giải thích được cơ chế nào chặn reflection và serialization.
:::

## Key takeaways

- Enum là class có tập object cố định; mỗi constant là một object duy nhất, so sánh bằng `==` an toàn.
- Gắn dữ liệu (field `final`) và hành vi (method `abstract` hoặc `switch` không `default`) vào enum để compiler bắt chỗ thiếu.
- Không lưu `ordinal` ra ngoài JVM; JPA mặc định là `ORDINAL`, luôn ghi `EnumType.STRING` hoặc dùng mã ổn định.
- `valueOf` phân biệt hoa thường và ném exception; dữ liệu từ ngoài phải tra cứu có kiểm soát hoặc có giá trị `UNKNOWN`.
- Key hoặc tập phần tử là enum thì dùng `EnumMap`, `EnumSet`: nhanh, gọn, duyệt theo thứ tự khai báo.
