---
id: art-java-core-essentials
slug: java-core-essentials
title: "Lớp Object, equals/hashCode, String và immutability"
summary: "Hợp đồng equals/hashCode trong HashMap/HashSet (kèm bẫy JPA entity và mutable key), cơ chế String immutable/String pool/StringBuilder và cách thiết kế class bất biến thực sự với Java record."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 21
tags: [object, equals, hashcode, string, string-pool, immutability, record]
updatedAt: 2026-12-12
relatedQuestions: [q-java-01, q-java-07]
relatedArticles: [java-oop-fundamentals, java-exception-handling, java-collections-internals, java-modern-features, java-comparable-comparator, java-date-time, java-enums]
---

Một lỗi vi phạm hợp đồng của `Object` hay hiểu sai về tính bất biến không bao giờ làm đỏ trình biên dịch — nó âm thầm chui lên production dưới dạng giỏ hàng bị nhân đôi sản phẩm, dữ liệu "biến mất" khỏi `HashMap`, job xuất CSV chạy 40 phút hay khuyến mãi của đơn này sửa nhầm giá của đơn khác. Bài này đi thẳng vào cơ chế **`equals`/`hashCode`**, **`String` & String pool**, và cách viết **class bất biến thực sự** trên Java 21 (gồm cả bẫy `equals`/`hashCode` với JPA entity).

*(Đã thuộc hợp đồng `equals`/`hashCode`? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2.2–4 để xem sơ đồ `HashMap`, `EqualsVerifier`, cách viết `equals`/`hashCode` cho JPA entity, `List.copyOf` và Checklist review PR.)*

## 1. Bài toán thực tế và bản chất hợp đồng `Object`

### 1.1 Nỗi đau trong codebase ShopNow

Trong cùng một sprint, ba bug khó chịu xuất hiện trong codebase **ShopNow**:

```java
// TRƯỚC KHI SỬA: 3 lỗi đều biên dịch xanh nhưng nổ trên production
// 1) CartItem override equals() nhưng quên hashCode() -> HashSet chứa 2 dòng trùng!
Set<CartItem> cart = new HashSet<>();
cart.add(new CartItem("SKU-01", 1));
cart.add(new CartItem("SKU-01", 1)); // cart.size() == 2!

// 2) Ghép 200.000 dòng báo cáo CSV bằng += -> tốn O(n²), chạy 40 phút
String csv = "";
for (Order o : orders) {
    csv += o.id() + "," + o.total() + "\n";
}

// 3) Money có setter được dùng chung làm giá gốc -> áp promo đơn A làm đổi giá đơn B!
Money basePrice = product.basePrice();
basePrice.setAmount(basePrice.amount() - 50_000);
```

Điểm chung của cả ba lỗi là **hậu quả không xảy ra ngay tại dòng code sai** mà nổ ở một nơi khác, rất khó lần ngược nguyên nhân.

### 1.2 Bản chất: Identity vs Equality, hợp đồng `Object` và Immutability

Mọi class trong Java đều kế thừa `java.lang.Object` và thừa hưởng 3 method cốt lõi:
- **`equals(Object)`**: kiểm tra **equality** (hai object có cùng giá trị nghiệp vụ hay không), khác với `==` kiểm tra **identity** (hai biến có trỏ tới đúng cùng một object trên Heap hay không).
- **`hashCode()`**: trả số nguyên đại diện để `HashMap`/`HashSet` chọn ngăn (**bucket**) lưu trữ.
- **`toString()`**: mô tả object bằng chữ phục vụ log và debug.

**Immutability (tính bất biến)** là thiết kế để trạng thái object **không thể thay đổi sau khi tạo**; mọi thao tác "sửa" đều trả về một object mới (điển hình là `String` và `BigDecimal`).

**Mô hình tư duy cốt lõi — hãy hỏi *"ai đang tin vào điều gì?"*:**

```text
HashMap / HashSet  -> tin a.equals(b) thì a.hashCode() == b.hashCode()
String pool        -> tin chuỗi literal không bao giờ bị sửa ngầm
Code dùng chung    -> tin object bất biến chia sẻ an toàn đa luồng
```

## 2. Hợp đồng `equals`/`hashCode` và `HashMap`/`HashSet` bên trong

### 2.1 Cơ chế tra cứu bucket và hai bẫy chết người

Bên trong, `HashSet` dùng một `HashMap` (bảng bucket mặc định 16 ô, luôn là luỹ thừa của 2, **load factor** 0,75 — vượt 75% thì nhân đôi bảng và rehash). Khi chèn hoặc tìm phần tử, `HashMap` trộn bit `h ^ (h >>> 16)` rồi tính chỉ số bucket bằng `hash & (n - 1)`, sau đó **chỉ gọi `equals()` giữa các phần tử nằm cùng bucket** (chi tiết cây đỏ-đen xem [Collections bên trong](java-collections-internals)).

Sơ đồ sau tái hiện cả hai sự cố kinh điển: quên override `hashCode()` và dùng object mutable làm key:

```flow
title: HashSet / HashMap khi quên hashCode() hoặc sửa key mutable
actors: Caller, HashSet / HashMap, Bucket #1, Bucket #10
Caller -> HashSet / HashMap: add(CartItem A) (hash=17) | Tính chỉ số bucket -> vào Bucket #1.
HashSet / HashMap -> Bucket #1: lưu [A]
Caller -> HashSet / HashMap: add(CartItem B) (A.equals(B)==true, quên hashCode) | Object.hashCode() trả 42 -> chỉ số sang Bucket #10!
HashSet / HashMap -> Bucket #10: lưu [B] (không bao giờ gọi A.equals(B)!) | Giỏ hàng có 2 dòng trùng nhau.
note: Nhánh 2: sửa field dùng trong hashCode() sau khi đã put vào map
Caller -> Caller: keyA.setSku("SKU-99") | Hash đổi từ 17 thành 42, nhưng entry vẫn nằm ở Bucket #1.
Caller -> HashSet / HashMap: contains(keyA) | Tra vào Bucket #10 thay vì Bucket #1.
HashSet / HashMap -x Caller: trả về false (dữ liệu "biến mất" dù vẫn nằm trong set!)
```

**Hợp đồng đầy đủ mà compiler không kiểm tra giúp bạn:**
- `equals` phải **phản xạ** (`a.equals(a)` là `true`), **đối xứng** (`a.equals(b) == b.equals(a)`), **bắc cầu** (`a=b`, `b=c` → `a=c`), **nhất quán** (dữ liệu không đổi thì kết quả không đổi) và **`a.equals(null)` là `false`**.
- `a.equals(b) == true` **bắt buộc** `a.hashCode() == b.hashCode()`. Chiều ngược lại **không** bắt buộc: hai object khác nhau có thể trùng hash (gọi là **collision**, như `"Aa"` và `"BB"`).
- `hashCode()` của một object phải ổn định chừng nào các field tham gia `equals()` chưa thay đổi.

**Lưu ý thêm về `TreeSet`/`TreeMap`:** hai cấu trúc sắp xếp này không dùng `equals()` mà dùng `compareTo()`/`Comparator`. Ví dụ `new BigDecimal("2.0")` và `new BigDecimal("2.00")` khác nhau theo `equals()` (khác scale) nhưng bằng 0 theo `compareTo()` — nên cho cả hai vào `HashSet` được **2** phần tử, còn cho vào `TreeSet` chỉ còn **1**.

### 2.2 Refactor Value Object bằng `record` và kiểm chứng với `EqualsVerifier`

Nếu viết class tay cho `Money`, bạn cần khoá `final class`, field `private final`, dùng đúng tập field giống nhau ở cả `equals` và `hashCode`, và mọi phép toán trả object mới:

```java
public final class Money {
    private final long amount;
    private final String currency;

    public Money(long amount, String currency) {
        this.amount = amount;
        this.currency = Objects.requireNonNull(currency);
    }

    public Money plus(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Khác loại tiền");
        }
        return new Money(Math.addExact(amount, other.amount), currency);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Money m)) return false; // xử lý luôn trường hợp o == null
        return amount == m.amount && currency.equals(m.currency);
    }

    @Override
    public int hashCode() {
        return Objects.hash(amount, currency);
    }

    @Override
    public String toString() {
        return amount + " " + currency;
    }
}
```

Từ **Java 16+**, dùng **`record`** gọn hơn hẳn: compiler tự sinh field `private final`, canonical constructor, accessor `amount()`, và `equals`/`hashCode`/`toString` trên mọi thành phần — bạn không thể quên field nào khi thêm thuộc tính mới:

```java
public record Money(long amount, String currency) {
    public Money { // compact constructor: chạy trước khi gán field
        Objects.requireNonNull(currency);
    }

    public Money plus(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Khác loại tiền");
        }
        return new Money(Math.addExact(amount, other.amount), currency);
    }
}
```

Với các class vẫn phải viết tay `equals`/`hashCode`, dùng thư viện **EqualsVerifier** trong unit test để khoá chặt đủ 5 tính chất hợp đồng và phát hiện ngay nếu sau này có người thêm field mới mà quên cập nhật `equals`:

```java
class MoneyTest {
    @Test
    void equalsAndHashCodeFollowContract() {
        EqualsVerifier.forClass(Money.class)
            .withNonnullFields("currency")
            .verify();
    }

    @Test
    void sameValueInHashSetCountsOnce() {
        Set<Money> set = new HashSet<>();
        set.add(new Money(199_000, "VND"));
        set.add(new Money(199_000, "VND"));
        assertThat(set).hasSize(1);
    }
}
```

### 2.3 Bẫy `equals`/`hashCode` với JPA Entity và Hibernate Proxy

JPA `@Entity` không thể viết giống value object (và **không dùng được `record`** vì JPA cần constructor không tham số, field mutable và kế thừa proxy). Lý do cốt lõi: nếu `@Id` do database sinh (`IDENTITY`), thì trước khi `persist()` giá trị `id` là `null`, sau khi `persist()` đổi thành số — nếu `hashCode()` tính từ `id`, entity đã nằm trong `HashSet` (như `order.getLines()`) sẽ lập tức đổi bucket và không tìm thấy nữa.

Cách cài đặt an toàn cho JPA entity khi không có khoá tự nhiên bất biến (như SKU hay email chuẩn hoá):

```java
@Entity
public class OrderLineEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    public Long getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OrderLineEntity other)) return false; // dùng instanceof để khớp Hibernate proxy
        return id != null && id.equals(other.getId());           // gọi getter vì field trên proxy có thể null
    }

    @Override
    public int hashCode() {
        return OrderLineEntity.class.hashCode();                 // hằng số theo class -> ổn định trước và sau persist
    }
}
```

Đánh đổi của `hashCode()` trả hằng số là mọi entity cùng loại rơi vào chung một bucket, nhưng chấp nhận được vì tập con trong quan hệ ORM thường chỉ vài chục phần tử. Nếu entity có khoá tự nhiên không bao giờ đổi (mã định danh nghiệp vụ sinh trước khi lưu), dùng khoá đó cho cả `equals` và `hashCode` sẽ tối ưu hơn.

## 3. `String` immutable, String pool và ghép chuỗi hiệu quả

### 3.1 Vì sao `String` immutable và String pool hoạt động ra sao

Java thiết kế `String` bất biến vì đúng ba lý do cốt lõi:
1. **Chia sẻ an toàn qua String pool:** **String pool** (nằm trong Heap từ Java 7) giữ một bản duy nhất cho mọi chuỗi hằng (literal) và chuỗi hằng tính được lúc biên dịch (`"a" + "b"`). Nếu chuỗi sửa được, một chỗ đổi `"VND"` thành `"USD"` sẽ làm hỏng mọi nơi khác đang dùng chung.
2. **Thread-safe tự nhiên:** không ai sửa được nên nhiều thread đọc chung không cần khoá.
3. **Bảo mật và cache `hashCode()`:** đường dẫn file, tên class, JDBC URL hay key `HashMap` không thể bị đổi sau khi đã kiểm tra; `hashCode()` (theo công thức nhân 31) chỉ tính **đúng một lần** rồi lưu lại trong field của object.

```text
String a = "VND";             a --+
String b = "VND";             b --+--> ["VND"] (trong String pool)
String c = new String("VND"); c -----> ["VND"] (object ngoài pool)

a == b      -> true  (cùng tham chiếu)
a == c      -> false (khác object; a.equals(c) -> true)
```

Chuỗi tạo lúc chạy (đọc từ HTTP/DB, nối từ biến) luôn là object riêng ngoài pool trừ khi gọi `intern()`. Lưu ý: không lạm dụng `intern()` cho chuỗi có độ đa dạng cao (UUID, nội dung người dùng) vì sẽ phình String pool trên Heap.

Hai chi tiết nội bộ đáng nhớ từ **Java 9+**:
- **Compact Strings:** `String` lưu nội dung trong mảng `byte[]` thay vì `char[]` — nếu mọi ký tự nằm trong Latin-1 thì tốn **1 byte/ký tự**; chỉ cần 1 ký tự ngoài Latin-1 (như chữ tiếng Việt `đ`, `ơ`, `ạ`) cả chuỗi dùng **2 byte/ký tự**.
- **String Deduplication (`-XX:+UseStringDeduplication`):** cho phép GC (G1, từ Java 18 hỗ trợ thêm các GC khác) gom nhiều object `String` trùng nội dung dùng chung mảng `byte[]` bên trong để tiết kiệm RAM mà không đổi kết quả `==`.

### 3.2 Refactor ghép chuỗi: `StringBuilder`, `Collectors.joining`, Text Block

Trong vòng lặp 200.000 dòng ở Mục 1.1, `csv += ...` tạo chuỗi mới và chép lại toàn bộ dữ liệu cũ ở mỗi vòng → độ phức tạp **O(n²)**. Dùng `StringBuilder` (tự nới rộng mảng gấp đôi + 2 khi đầy) đưa chi phí về tuyến tính **O(n)**:

```java
// SAU KHI SỬA: O(n) với ước lượng dung lượng ban đầu
var sb = new StringBuilder(orders.size() * 32);
for (Order o : orders) {
    sb.append(o.id()).append(',').append(o.total()).append('\n');
}
String csv = sb.toString();

// Các tình huống gọn hơn StringBuilder trong Java 15+
String ids = orders.stream()
    .map(o -> String.valueOf(o.id()))
    .collect(Collectors.joining(", ", "[", "]"));

String subject = "Đơn %s đã giao lúc %s".formatted(order.code(), deliveredAt);

String sql = """
    SELECT id, status
    FROM orders
    WHERE customer_id = ?
    """;
```

Ba lưu ý thực chiến:
- **Nối đơn lẻ (`a + b + c`) ngoài vòng lặp không chậm:** từ Java 9, `javac` dùng `invokedynamic` gọi `StringConcatFactory` tính trước độ dài và cấp phát tối ưu; nhưng bên trong vòng lặp vẫn là O(n²).
- **`StringBuilder` vs `StringBuffer`:** `StringBuffer` có mọi method là `synchronized` (thread-safe nhưng chậm hơn), gần như không bao giờ cần vì bộ đệm ghép chuỗi thường là biến cục bộ trên Stack.
- **Log và SQL:** tránh gọi `formatted()` trong vòng lặp nóng hoặc khi ghi log (dùng placeholder `{}` của SLF4J để chỉ ghép chuỗi khi level log được bật); và trong text block SQL vẫn bắt buộc dùng tham số `?`, tuyệt đối không nối input người dùng gây SQL injection.

## 4. Thiết kế class bất biến thực sự và bẫy bất biến nông

Đặt `final` trên field hay dùng `record` **chưa đủ** để object bất biến nếu nó chứa field mutable như `List`, `Map`, `Date` hay mảng (`final` chỉ cấm gán lại biến, không cấm gọi `list.add(...)`).

Một class bất biến thực sự phải đạt **đủ 5 điều kiện**:
1. Không có method làm thay đổi trạng thái (setter, mutator).
2. Mọi field đều là `private final`.
3. Class là `final` (hoặc constructor `private`) để class con không thêm trạng thái mutable.
4. **Defensive copy** (sao chép phòng vệ) cho mọi field mutable khi nhận vào và khi trả ra.
5. Constructor không để lộ tham chiếu `this` ra ngoài trước khi chạy xong — theo **Java Memory Model**, khi đảm bảo điều này, mọi thread đều nhìn thấy đúng giá trị của các field `final` mà không cần đồng bộ thêm (xem [Java Memory Model](java-memory-model)).

Cẩn thận phân biệt **`List.copyOf(list)`** (Java 10+, tạo bản sao bất biến độc lập, không cho phần tử `null`) với **`Collections.unmodifiableList(list)`** (chỉ là lớp bọc — ai giữ `list` gốc sửa thì bên trong object đổi theo!). Ngoài ra, `List.copyOf` chỉ là **bất biến nông**: bản thân từng `OrderLine` bên trong cũng phải bất biến.

```java
public record ConfirmedOrder(OrderId id, List<OrderLine> lines, Money total) {
    public ConfirmedOrder {
        lines = List.copyOf(lines); // sao chép bất biến; nguồn bên ngoài sửa không ảnh hưởng
    }
}
```

Kiểm chứng bằng JUnit để chắc chắn không ai phá vỡ bất biến từ bên ngoài:

```java
@Test
void mutatingOriginalListDoesNotChangeConfirmedOrder() {
    List<OrderLine> source = new ArrayList<>(List.of(new OrderLine("SKU-01", 1)));
    ConfirmedOrder order = new ConfirmedOrder(new OrderId(1L), source, new Money(100_000, "VND"));

    source.add(new OrderLine("SKU-02", 2));

    assertThat(order.lines()).hasSize(1);
    assertThatThrownBy(() -> order.lines().add(new OrderLine("SKU-03", 1)))
        .isInstanceOf(UnsupportedOperationException.class);
}
```

## 5. Bẫy thường gặp và over-engineering

### 5.1 Dùng `==` để so sánh `String`

- **Triệu chứng:** Unit test truyền chuỗi literal xanh hết, nhưng lên production điều kiện `status == "PAID"` trả `false`.
- **Nguyên nhân:** Literal dùng chung trong String pool nên `==` đúng trong test; chuỗi đọc từ JSON/DB lúc chạy là object mới trên Heap.
- **Cách phát hiện:** Bật cảnh báo SonarQube/SpotBugs *"String comparison using =="*; test với `new String("PAID")`.
- **Cách sửa:** Dùng `"PAID".equals(status)` hoặc `Objects.equals(a, b)`.

### 5.2 Dùng object mutable hoặc JPA entity có `@Id` tự sinh làm key `HashMap`

- **Triệu chứng:** `map.get(key)` trả `null` hoặc `set.contains(entity)` trả `false` sau khi `save()`, dù chắc chắn đã thêm trước đó.
- **Nguyên nhân:** Field tham gia `hashCode()` thay đổi sau khi chèn (ví dụ `id` đổi từ `null` sang `42` lúc `persist()`), khiến lần tra sau nhảy sang bucket khác.
- **Cách phát hiện:** Kiểm tra mọi class dùng làm key `Map`/`Set` xem có setter hoặc `@GeneratedValue` trong `hashCode()` không.
- **Cách sửa:** Key `HashMap` phải bất biến (`String`, `record` bất biến); với JPA entity dùng khoá tự nhiên bất biến hoặc `hashCode()` hằng số theo class như Mục 2.3.

### 5.3 "Bất biến" nửa vời với `record` hoặc `Collections.unmodifiableList`

- **Triệu chứng:** Dù khai báo `record` hoặc `final` field, danh sách sản phẩm trong đơn đã xác nhận vẫn đột ngột tăng thêm phần tử.
- **Nguyên nhân:** Không gọi `List.copyOf(...)` trong compact constructor, hoặc dùng `Collections.unmodifiableList(...)` chỉ bọc lại list gốc còn bị code gọi giữ tham chiếu.
- **Cách phát hiện:** Viết test sửa collection nguồn sau khi khởi tạo object và khẳng định object không đổi.
- **Cách sửa:** Dùng `List.copyOf` / `Map.copyOf` / `Set.copyOf` trong constructor và đảm bảo phần tử bên trong cũng bất biến (ví dụ dùng `LocalDate` thay `java.util.Date`).

### 5.4 Over-engineering: ép mọi class phải bất biến hoặc dùng `StringBuilder` cho phép `+` đơn

- **Triệu chứng:** Entity nghiệp vụ có vòng đời dài bị sao chép hàng chục field ở mỗi thao tác nhỏ, hoặc code ngập `new StringBuilder().append(a).append(b).toString()` cho một dòng log đơn giản.
- **Nguyên nhân:** Áp dụng quy tắc immutability và `StringBuilder` máy móc không phân biệt ngữ cảnh.
- **Cách phát hiện:** Code dài dòng khó đọc khi ghép 2–3 biến ngoài vòng lặp, hoặc áp lực GC tăng vô ích khi clone bộ đệm lớn liên tục.
- **Cách sửa:** Dùng bất biến cho Value Object, DTO, cấu hình, event, key `Map`; giữ mutable cho JPA entity hay buffer lớn; ghép chuỗi 1 biểu thức dùng `+` bình thường.

:::pitfall Cẩn thận `instanceof` vs `getClass()` khi kế thừa trong `equals()`
So sánh bằng `getClass() == o.getClass()` chặn hẳn trường hợp class con bằng class cha, làm **vỡ proxy Hibernate** (vì proxy là class con của entity). Ngược lại, dùng `instanceof` cho phép subclass so khớp nhưng nếu subclass thêm field mới vào `equals()` sẽ phá tính **đối xứng** (`parent.equals(child)` đúng nhưng `child.equals(parent)` sai). Giải pháp chuẩn: với Value Object dùng `final class` / `record` (không kế thừa nên `instanceof` an toàn tuyệt đối); với JPA entity dùng `instanceof` kết hợp getter và không override `equals` ở subclass.
:::

## 6. Trade-off và khi nào không dùng

**Chọn cách viết Value Object:**

| Phương án | Ưu điểm | Đánh đổi | Phù hợp khi |
|---|---|---|---|
| **`record` (Java 16+)** | Rất ngắn, tự sinh đúng `equals`/`hashCode`, bất biến | Không `extends` class, mọi field đều public accessor | **Mặc định** cho DTO, Value Object, key `HashMap`, projection |
| **Class `final` viết tay** | Toàn quyền ẩn field, tuỳ biến `equals` | Dài, dễ quên cập nhật khi thêm field (cần `EqualsVerifier`) | Cần giấu biểu diễn nội bộ hoặc logic `equals` đặc thù |
| **Lombok `@Value`** | Gọn trên Java 8/11 | Phụ thuộc annotation processor | Dự án legacy chưa lên Java 17+ |

**Bất biến vs Có thể thay đổi (Mutable):**

| Tiêu chí | Bất biến (Immutable) | Có thể thay đổi (Mutable) |
|---|---|---|
| Chia sẻ đa luồng | An toàn, không cần khoá | Cần đồng bộ |
| Làm key `HashMap`/`HashSet` | An toàn tuyệt đối | Rất nguy hiểm |
| Chi phí bộ nhớ khi sửa | Tạo object mới | Sửa tại chỗ |
| Phù hợp khi | Value Object, DTO, config, event | JPA `@Entity`, buffer lớn cập nhật liên tục (`StringBuilder`) |

```text
Value Object / DTO / Map key (Java 17+)? -> record (+ List.copyOf)
JPA @Entity có @Id tự sinh?              -> equals id!=null, hash hằng
Ghép chuỗi trong vòng lặp lớn?           -> StringBuilder / joining()
Ghép 2-4 biến trong 1 biểu thức đơn?     -> toán tử + (ConcatFactory)
Log nhiều tham số trong service?         -> SLF4J {} (tránh +/format)
```

## 7. Checklist khi Review PR

- **Class nào override `equals()` mà thiếu `hashCode()` (hoặc dùng 2 tập field khác nhau) không?** Bắt buộc bổ sung cả hai hoặc đổi sang `record`.
- **JPA `@Entity` có dùng `@Data`, `@EqualsAndHashCode` mặc định của Lombok, hay đưa `@GeneratedValue` id vào `hashCode()` không?** Yêu cầu tách rõ: dùng khoá tự nhiên bất biến hoặc `hashCode()` hằng số theo class và `instanceof` + getter trong `equals()`.
- **Có vòng lặp nào ghép `String` bằng `+=` hoặc so sánh `String` bằng `==` không?** Đổi sang `StringBuilder`/`Collectors.joining` và `Objects.equals`.
- **`record` chứa `List`/`Map`/`Set` đã có compact constructor gọi `List.copyOf(...)` chưa?** Đừng nhầm với `Collections.unmodifiableList(...)`.
- **Biến làm key cho `HashMap`/`HashSet` có chắc chắn là bất biến không?** Nếu class có setter trên field thuộc `hashCode()`, từ chối PR.

## 8. Góc phỏng vấn

:::interview "`==`, `equals()` và `hashCode()` khác nhau thế nào? Vì sao override `equals()` thì bắt buộc override `hashCode()`?"
- **`==`** so sánh giá trị với kiểu nguyên thuỷ và so sánh **tham chiếu** (identity) với object.
- **`equals()`** so sánh **nội dung logic** (phải thoả 5 tính chất: phản xạ, đối xứng, bắc cầu, nhất quán và `x.equals(null) == false`).
- **Hợp đồng `hashCode()`:** hai object `a.equals(b) == true` bắt buộc có cùng `hashCode()`.
- **Cơ chế bên trong:** `HashMap`/`HashSet` dùng `hashCode()` để định vị **bucket** trước, rồi chỉ gọi `equals()` trong cùng bucket đó. Nếu chỉ override `equals()` mà quên `hashCode()`, hai object bằng nhau về giá trị vẫn rơi vào hai bucket khác nhau → `Set` chứa phần tử trùng, `map.get()` trả `null`.

**Follow-up hay gặp:**
- *"Điều gì xảy ra nếu hai object khác nhau nhưng trùng `hashCode()` (collision)?"* → Hoàn toàn hợp lệ theo hợp đồng; cả hai rơi vào cùng một bucket và `HashMap` dùng `equals()` để phân biệt (trên Java 8+, nếu bucket có từ 8 phần tử và bảng ≥ 64 ô sẽ chuyển từ linked list sang cây đỏ-đen O(log n)). Tuy nhiên hash kém làm giảm hiệu năng tra cứu từ O(1) xuống O(log n)/O(n).
- *"Vì sao không nên dùng object mutable làm key `HashMap`, và với JPA entity thì xử lý sao?"* → Sửa field tham gia `hashCode()` sau khi `put` làm hash mới chỉ sang bucket khác nên không tìm/xoá lại được. Với JPA entity có id tự sinh (`null` → số sau `persist`), dùng khoá tự nhiên bất biến hoặc để `hashCode()` trả hằng số theo class và `equals()` so `id != null && id.equals(other.getId())` kèm `instanceof`.
- *"`equals()` khi có kế thừa: `instanceof` hay `getClass()`?"* → `getClass()` giữ được tính đối xứng nhưng phá proxy Hibernate; `instanceof` khớp được proxy nhưng nếu class con thêm field vào `equals()` sẽ phá tính đối xứng. Thực tế: value object dùng `record`/`final class`, còn entity dùng `instanceof` và không mở rộng `equals` ở subclass.

**Bị trừ điểm:** chỉ trả lời "vì quy định Java yêu cầu thế" mà không giải thích cơ chế bucket của `HashMap`, hoặc quên đề cập bẫy `id` tự sinh của JPA entity.
:::

:::interview "Vì sao `String` immutable? String pool là gì? `StringBuilder` khác `StringBuffer` ra sao?"
`String` bất biến vì ba lý do: *(1) chia sẻ an toàn trong **String pool** (nằm trong Heap từ Java 7), (2) an toàn đa luồng không cần khoá, và (3) giữ nguyên giá trị bảo mật làm key `HashMap` đồng thời cache sẵn `hashCode()` tính đúng một lần.*

**`StringBuilder`** là bộ đệm sửa được, không đồng bộ nên nhanh (mặc định dùng trong 99% trường hợp); **`StringBuffer`** có mọi method `synchronized` để thread-safe nhưng chậm hơn và hiếm khi cần.

**Follow-up hay gặp:**
- *"`new String(\"a\")` tạo ra bao nhiêu object?"* → Tạo **1 object mới trên Heap** (ngoài pool), và thêm **1 object trong String pool** nếu literal `"a"` chưa từng tồn tại trong pool trước đó (tối đa 2, tối thiểu 1). Vì thế `new String("a") == "a"` luôn là `false`.
- *"`intern()` làm gì và khi nào KHÔNG nên dùng?"* → `intern()` trả tham chiếu tới bản trong String pool (thêm vào pool nếu chưa có). Không nên lạm dụng cho dữ liệu có độ đa dạng cao (ID, input người dùng) vì sẽ giữ rác lâu trong pool gây áp lực Heap/GC; nếu muốn gom chuỗi trùng nên cân nhắc `-XX:+UseStringDeduplication`.
- *"Nối chuỗi bằng `+` trong một biểu thức có chậm không? Còn trong vòng lặp?"* → Một biểu thức đơn `a + b + c` không chậm (từ Java 9 dùng `StringConcatFactory` qua `invokedynamic`). Nhưng `s += x` trong vòng lặp vẫn tạo chuỗi mới và chép lại toàn bộ ở mỗi vòng → O(n²), bắt buộc dùng `StringBuilder` hoặc `Collectors.joining`.

**Bị trừ điểm:** nhầm `StringBuilder` là thread-safe (đó là `StringBuffer`), hoặc so sánh `String` bằng `==`.
:::

## Key takeaways

- Hai object `equals()` bằng nhau bắt buộc cùng `hashCode()`; `HashMap`/`HashSet` tìm bucket theo hash trước rồi mới gọi `equals()`.
- Dùng `record` cho Value Object và key `HashMap`; tuyệt đối không dùng object mutable hoặc `@Id` tự sinh vào `hashCode()` của JPA entity.
- `String` bất biến để chia sẻ qua String pool, an toàn đa luồng và cache `hashCode()`; luôn so sánh bằng `equals()`, ghép trong vòng lặp bằng `StringBuilder`.
- Class bất biến cần `final`, field `private final`, không setter, không lộ `this` trong constructor và dùng `List.copyOf` thay vì `unmodifiableList`.
- Với JPA entity dùng `instanceof` + getter trong `equals()` và `Entity.class.hashCode()` (hoặc khoá tự nhiên bất biến) để an toàn trước Hibernate proxy.
