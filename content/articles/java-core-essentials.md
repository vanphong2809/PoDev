---
id: art-java-core-essentials
slug: java-core-essentials
title: "Lớp Object, equals/hashCode, String và immutability"
summary: "Hợp đồng equals/hashCode của lớp Object và vì sao HashMap phụ thuộc vào nó, vì sao String immutable và String pool hoạt động ra sao, cách viết một class bất biến đúng."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [object, equals, hashcode, string, string-pool, immutability, record]
updatedAt: 2026-11-12
relatedQuestions: [q-java-01, q-java-07]
relatedArticles: [java-oop-fundamentals, java-exception-handling, java-collections-internals, java-modern-features]
---

Mọi class trong Java đều kế thừa từ `Object`, và các method của nó (`equals`, `hashCode`, `toString`) đi kèm những **hợp đồng** mà collection và framework tin tưởng tuyệt đối. Phá hợp đồng không gây lỗi biên dịch, mà gây ra giỏ hàng trùng dòng hay dữ liệu "biến mất" khỏi `HashMap`. Cùng nhóm này là `String` và tính bất biến (immutability): hai chủ đề Junior hay bị hỏi nhất và Senior hay dùng để hỏi sâu.

## 1. Tổng quan: các hợp đồng của Object và immutability là gì, tại sao cần

Mục này trả lời: lớp `Object` hứa hẹn điều gì, ai dựa vào lời hứa đó, và vì sao object bất biến giúp tránh cả một nhóm lỗi.

### 1.1 Vấn đề cần giải quyết

Trong một sprint, đội **ShopNow** gặp ba lỗi:

- Giỏ hàng lưu sản phẩm trong `HashSet<CartItem>`. Người dùng thêm cùng một sản phẩm hai lần và giỏ hàng có **hai dòng trùng nhau**, dù `CartItem` đã có method `equals`.
- Báo cáo doanh thu cuối ngày ghép 200.000 dòng thành file CSV bằng `+=`. Job chạy **40 phút** thay vì vài giây.
- Một object `Money` dùng chung làm "giá gốc" cho nhiều đơn. Code áp khuyến mãi gọi `price.setAmount(...)` trên object đó, và **mọi đơn khác** cũng bị giảm giá theo.

Ba lỗi có chung một gốc: không nắm hợp đồng mà Java đặt ra cho object, chuỗi và dữ liệu dùng chung.

### 1.2 Các hợp đồng của Object và immutability là gì

**Hợp đồng** ở đây là bộ quy tắc mà class của bạn phải tuân theo để các phần khác của Java hoạt động đúng. `Object` khai báo:

- `equals(Object)`: hai object có **bằng nhau về giá trị** không.
- `hashCode()`: một số nguyên đại diện cho object, **phải nhất quán với `equals`**.
- `toString()`: chuỗi mô tả object, dùng cho log và debug.

**Immutability** (tính bất biến) là thiết kế object sao cho trạng thái **không thể thay đổi sau khi tạo**. `String` là ví dụ nổi tiếng nhất: mọi thao tác "sửa" chuỗi đều tạo chuỗi mới.

Hình dung luật giao thông: xe của bạn vẫn chạy được khi vượt đèn đỏ, nhưng mọi người khác đang hành xử dựa trên giả định bạn sẽ dừng. `HashSet` hành xử dựa trên giả định `equals` và `hashCode` nhất quán; code dùng chung một `String` hành xử dựa trên giả định không ai sửa nó. Phép so sánh đúng ở chỗ vi phạm thường **không nổ ngay** mà gây hậu quả ở chỗ khác, lúc khác.

```text
  Ai tin vào điều gì
  HashMap / HashSet   -> a.equals(b) thì a.hashCode() == b.hashCode()
  String pool         -> chuỗi không bao giờ bị sửa
  Code dùng chung obj -> object bất biến thì chia sẻ thoải mái, kể cả giữa các thread
```

### 1.3 Dùng để làm gì

- Đưa **value object** (`Money`, `Sku`, `OrderId`) vào `HashMap`/`HashSet` mà không bị trùng hay mất dữ liệu.
- Xử lý chuỗi lớn (log, CSV, JSON) mà không tạo hàng triệu object rác.
- Chia sẻ dữ liệu (giá gốc, cấu hình) giữa nhiều đơn hàng, nhiều thread mà không sợ bị sửa ngầm.
- Log dễ đọc nhờ `toString()` có ý nghĩa.

### 1.4 Vì sao phải nắm chắc (và lựa chọn hiện đại)

| Chủ đề | Cách "dễ" nhưng sai | Cách đúng | Lựa chọn hiện đại |
|---|---|---|---|
| So sánh object | `==` | `equals()` + `hashCode()` nhất quán | `record` tự sinh cả hai |
| Ghép chuỗi lớn | `+=` trong vòng lặp | `StringBuilder` | `String.join`, `Collectors.joining` |
| Value object | Class có setter | Class `final`, field `final`, "sửa" trả object mới | `record` |

**Khi nào không cần tự viết `equals`/`hashCode`:**

- Object so sánh theo **danh tính** (mỗi object là duy nhất, như một service hay một connection), không bao giờ làm key: giữ mặc định của `Object`.
- Value object trên Java 16+: dùng `record` thay vì viết tay.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (overriding, `final`).

- **Mục 2**: thuật ngữ (identity, equality, hash code, String pool...).
- **Mục 3**: `HashSet` dùng `hashCode`/`equals` thế nào; String pool và vì sao `String` bất biến.
- **Mục 4**: `Money` đúng hợp đồng, báo cáo CSV, class bất biến của ShopNow.
- **Mục 5–6**: các bẫy kinh điển và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được value object đúng hợp đồng, giải thích được vì sao `"a" == "a"` có lúc `true` có lúc `false`, và thiết kế được class bất biến.

## 2. Khái niệm nền và thuật ngữ

Các mục sau dùng nhiều thuật ngữ có nghĩa rất cụ thể. Bảng này định nghĩa chúng trước.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Identity** | Hai biến trỏ tới **cùng một** object; kiểm tra bằng `==` | `order1 == order2` |
| **Equality** | Hai object có **cùng giá trị** theo nghĩa nghiệp vụ; kiểm tra bằng `equals()` | Hai `Money(100_000, "VND")` |
| **Hash code** | Số nguyên đại diện object, dùng để chọn "ngăn" (bucket) trong `HashMap` | `sku.hashCode()` |
| **Collision** | Hai object khác nhau có cùng hash code; hợp lệ | `"Aa"` và `"BB"` |
| **Immutable** | Object không thể thay đổi sau khi tạo | `String`, `Money`, `record` |
| **String pool** | Vùng JVM lưu một bản duy nhất cho mỗi chuỗi literal | `"VND"` chỉ có một object |
| **Defensive copy** | Sao chép dữ liệu mutable khi nhận vào hoặc trả ra để bên ngoài không sửa được | `List.copyOf(lines)` |

**Mô hình tư duy:** mỗi chủ đề trong bài trả lời câu hỏi "**ai đang tin vào điều gì**". `HashSet` tin vào `equals`/`hashCode`. Code dùng chung một object tin rằng nó không bị sửa. Hiểu ai tin vào điều gì là hiểu vì sao lỗi xảy ra.

## 3. Cơ chế hoạt động

Phần này mô tả những gì xảy ra bên trong, đủ để bạn tự suy ra các bẫy ở mục 5 thay vì học thuộc.

### 3.1 `HashSet` dùng `hashCode` và `equals` thế nào

`HashSet` thực chất là một `HashMap` bên trong. Khi gọi `cart.add(item)`:

1. Gọi `item.hashCode()` để tính bucket chứa item.
2. Nếu bucket rỗng: đặt item vào, xong.
3. Nếu bucket có phần tử: so từng phần tử bằng hash trước, rồi `equals()`. Có phần tử bằng nhau thì **không thêm**.

```text
item A (hash=17) ---> bucket 1:  [A]
item B (hash=42) ---> bucket 10: [B]       A.equals(B) == true
                                           nhưng không bao giờ được so!
```

Nếu `CartItem` override `equals` nhưng **không** override `hashCode`, hai item "bằng nhau" có hash khác nhau (hash mặc định gắn với từng object), rơi vào hai bucket khác nhau, và bước 3 không bao giờ chạy. Đó là lỗi giỏ hàng trùng dòng ở mục 1.1.

Hợp đồng đầy đủ:

- `a.equals(b)` là `true` thì `a.hashCode() == b.hashCode()` **bắt buộc**.
- Hash trùng **không** có nghĩa là bằng nhau (collision là hợp lệ).
- `equals` phải phản xạ, đối xứng, bắc cầu, nhất quán, và `x.equals(null)` trả `false`.
- `hashCode` của một object không đổi trong suốt thời gian nó nằm trong collection, nếu các field tham gia `equals` không đổi.

Chi tiết hơn về bước 1 (rút gọn từ `HashMap` của Java 8+): bảng bucket có kích thước là lũy thừa của 2 (mặc định 16). `HashMap` trộn bit cao của hash xuống bit thấp (`h ^ (h >>> 16)`) rồi lấy `hash & (số bucket - 1)` làm chỉ số bucket. Khi số phần tử vượt 75% số bucket (*load factor* 0,75), bảng tăng gấp đôi và mọi phần tử được chia lại. Cơ chế đầy đủ, kể cả việc bucket quá dài được chuyển thành cây, nằm ở bài Collections bên trong.

Hai hệ quả của cơ chế này mà code nghiệp vụ hay vấp:

1. **Sửa field của object đang nằm trong `HashSet`**: hash mới trỏ tới bucket khác, nhưng object vẫn nằm ở bucket cũ. `contains(item)` trả `false`, `remove(item)` không xoá được, và set "rò rỉ" phần tử không lấy ra được. Đây là lý do key của `HashMap` và phần tử của `HashSet` nên bất biến.
2. **`TreeSet`, `TreeMap` không dùng `equals` mà dùng `compareTo`** (hoặc `Comparator`). Hai object `compareTo` bằng 0 được coi là trùng dù `equals` là `false`. Ví dụ rõ nhất là `BigDecimal`: `new BigDecimal("2.0")` và `new BigDecimal("2.00")` khác nhau theo `equals` (khác scale) nhưng bằng nhau theo `compareTo`. Cho cả hai vào `HashSet` được 2 phần tử, vào `TreeSet` được 1. Tài liệu Java gọi đây là thứ tự "không nhất quán với equals".

### 3.2 String immutable và String pool

`String` là **immutable**: mọi method "sửa" (`concat`, `replace`, `toUpperCase`) đều trả **object mới**. Java thiết kế vậy vì ba lý do:

1. **Chia sẻ an toàn**: JVM cho mọi chỗ dùng chung một object `"VND"` mà không sợ ai sửa.
2. **An toàn đa luồng**: không ai sửa được thì không cần khoá.
3. **Bảo mật và hash ổn định**: chuỗi làm key `HashMap`, tên class, đường dẫn file không thể bị đổi sau khi kiểm tra; `hashCode` được tính một lần rồi cache.

**String pool** là nơi JVM giữ một bản duy nhất cho mỗi chuỗi literal và hằng số tính được lúc biên dịch. Từ Java 7, pool nằm trong heap.

```text
String a = "VND";              a ---+
String b = "VND";              b ---+--> [ "VND" ]  (trong pool)
String c = new String("VND");  c ------> [ "VND" ]  (object mới, ngoài pool)

a == b       -> true   (cùng object)
a == c       -> false  (khác object)
a.equals(c)  -> true
```

Chuỗi tạo lúc chạy (đọc từ request, ghép từ biến) là object mới, không nằm trong pool trừ khi gọi `intern()`.

Hệ quả của immutable: `s += x` trong vòng lặp tạo **một String mới mỗi vòng** và chép lại toàn bộ nội dung cũ, tổng chi phí cỡ O(n²). Đó là job CSV 40 phút. `StringBuilder` giữ một mảng ký tự mở rộng được và chỉ tạo `String` một lần ở cuối.

Từ Java 9, `String` lưu dạng `byte[]` (**compact strings**): chuỗi chỉ có ký tự Latin-1 dùng 1 byte/ký tự, còn lại (như tiếng Việt có dấu) dùng 2 byte.

Một số chi tiết cài đặt của `String` giải thích hành vi hiệu năng của nó:

- **`hashCode` được tính theo công thức** `s[0]·31^(n−1) + s[1]·31^(n−2) + … + s[n−1]` và **lưu lại** trong một field của object sau lần tính đầu. Chuỗi dùng làm key `HashMap` nhiều lần chỉ tính hash một lần. Vì `String` bất biến, giá trị đã lưu không bao giờ sai.
- **Ghép chuỗi bằng `+`**: từ Java 9, compiler không còn sinh `StringBuilder` cho mỗi biểu thức mà sinh một lời gọi `invokedynamic` tới `StringConcatFactory`; JVM chọn cách ghép tối ưu lúc chạy (biết trước tổng độ dài, cấp phát đúng một lần). Trong vòng lặp thì mỗi vòng vẫn là một lần ghép tạo chuỗi mới, nên vấn đề O(n²) vẫn còn nguyên.
- **`StringBuilder` mở rộng thế nào**: khi đầy, dung lượng mới khoảng gấp đôi cộng 2, rồi chép nội dung cũ sang mảng mới. Số lần chép là logarit theo kích thước cuối cùng, nên tổng chi phí vẫn tuyến tính. Ước lượng trước dung lượng (mục 4.2) chỉ bớt vài lần chép, không đổi bậc độ phức tạp.
- **Chuỗi trùng nội dung** đọc từ dữ liệu (hàng triệu lần chuỗi `"Hà Nội"`) là các object khác nhau. Bộ gom rác G1 có tuỳ chọn `-XX:+UseStringDeduplication` để các object đó dùng chung một mảng byte bên trong, giảm bộ nhớ mà không đổi hành vi `==`.

### 3.3 Điều kiện để một class bất biến

Một class thật sự bất biến khi thoả cả năm điều kiện:

1. Không có method thay đổi trạng thái (setter, `add...`).
2. Mọi field là `private final`.
3. Class là `final` (hoặc constructor private), để class con không thêm trạng thái thay đổi được.
4. Field kiểu mutable (`List`, `Date`, mảng) được **sao chép** khi nhận vào và khi trả ra.
5. `this` không bị lộ ra ngoài trong constructor.

Object bất biến có thể chia sẻ giữa nhiều đơn hàng, nhiều thread, làm key `HashMap` mà không cần suy nghĩ thêm.

Ba chi tiết khiến "bất biến" khó hơn vẻ ngoài:

1. **Bản sao nào là đủ.** `List.copyOf(list)` (Java 10+) tạo một danh sách **mới** không sửa được, và từ chối phần tử `null`; nếu `list` đã là danh sách bất biến tạo bởi `List.of`/`copyOf`, nó trả lại chính object đó, không chép. Ngược lại, `Collections.unmodifiableList(list)` chỉ là một **lớp bọc**: không sửa được qua lớp bọc, nhưng ai giữ `list` gốc sửa thì lớp bọc thấy ngay. Dùng lớp bọc cho field bất biến là một lỗi phổ biến.
2. **Bất biến nông.** `List.copyOf` chép danh sách, không chép các phần tử. Nếu `OrderLine` có setter, đơn hàng vẫn bị sửa được qua phần tử. Bất biến phải đi tới tận các thành phần.
3. **`final` còn có ý nghĩa với đa luồng.** Mô hình bộ nhớ Java đảm bảo: khi constructor chạy xong mà `this` không bị lộ ra ngoài (điều kiện 5), mọi thread thấy object đều thấy đúng giá trị các field `final`, kể cả khi object được chia sẻ qua một biến không đồng bộ. Field không `final` không có đảm bảo này (bài Java Memory Model).

**`record` làm gì cho bạn** (Java 16+): sinh field `private final` cho mỗi thành phần, constructor đầy đủ (*canonical constructor*), method truy cập cùng tên thành phần (`amount()`, không phải `getAmount()`), cùng `equals`, `hashCode`, `toString` dựa trên mọi thành phần. Record ngầm là `final`, không kế thừa class khác (được cài interface), không khai báo thêm field thường. Compact constructor (`public Money { ... }`) chạy **trước** khi gán field, nên đó là nơi kiểm tra và chuẩn hoá tham số; gán lại tham số (`lines = List.copyOf(lines)`) là gán giá trị sẽ được lưu vào field.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây sửa ba lỗi của ShopNow.

### 4.1 Value object `Money` đúng hợp đồng

Đoạn code dưới đây cài `equals`/`hashCode` thủ công. Để ý: class `final`, field `final`, `hashCode` dùng đúng các field tham gia `equals`, và "cộng tiền" trả object mới.

```java
public final class Money {
    private final long amount;      // đơn vị nhỏ nhất (đồng)
    private final String currency;

    public Money(long amount, String currency) {
        this.amount = amount;
        this.currency = Objects.requireNonNull(currency);
    }

    public Money plus(Money other) {          // "sửa" = tạo object mới
        if (!currency.equals(other.currency)) throw new IllegalArgumentException("Khác loại tiền");
        return new Money(amount + other.amount, currency);
    }

    @Override public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Money m)) return false;   // pattern matching, Java 16+
        return amount == m.amount && currency.equals(m.currency);
    }

    @Override public int hashCode() { return Objects.hash(amount, currency); }

    @Override public String toString() { return amount + " " + currency; }
}
```

Từ Java 16, toàn bộ class trên viết gọn thành `record`, kèm kiểm tra trong compact constructor:

```java
public record Money(long amount, String currency) {
    public Money {
        Objects.requireNonNull(currency);   // chạy trước khi gán field
    }
    public Money plus(Money other) { return new Money(amount + other.amount, currency); }
}
```

`record` tự sinh `equals`, `hashCode`, `toString` dựa trên **tất cả** component, và các field đều `final`. Lỗi "giảm giá lan sang đơn khác" ở mục 1.1 biến mất: không còn `setAmount()`, áp khuyến mãi tạo ra `Money` mới cho riêng đơn đó.

### 4.2 Ghép báo cáo CSV

Phiên bản sai, tạo một String mới cho mỗi dòng:

```java
String csv = "";
for (Order o : orders) {                       // 200.000 đơn
    csv += o.id() + "," + o.total() + "\n";    // chép lại toàn bộ csv mỗi vòng
}
```

Phiên bản đúng, chỉ một bộ đệm được mở rộng dần:

```java
var sb = new StringBuilder(orders.size() * 32);   // ước lượng trước dung lượng
for (Order o : orders) {
    sb.append(o.id()).append(',').append(o.total()).append('\n');
}
String csv = sb.toString();
```

Thời gian từ cỡ O(n²) xuống O(n). Một biểu thức ghép đơn lẻ như `a + b + c` thì không sao: từ Java 9 compiler sinh code ghép hiệu quả. `StringBuffer` có cùng API nhưng mọi method `synchronized`; chỉ dùng khi thật sự chia sẻ giữa nhiều thread, điều hiếm khi đúng.

### 4.3 Class bất biến có collection bên trong

Đơn hàng đã xác nhận không được thay đổi dòng sản phẩm. Điểm cần để ý là **sao chép** danh sách khi nhận vào:

```java
public record ConfirmedOrder(OrderId id, List<OrderLine> lines, Money total) {
    public ConfirmedOrder {
        lines = List.copyOf(lines);    // bản sao bất biến; bên ngoài sửa list gốc cũng không ảnh hưởng
    }
}
```

Thiếu dòng `List.copyOf`, `record` vẫn "bất biến" ở bề ngoài nhưng ai giữ list gốc vẫn sửa được dòng sản phẩm của đơn.

### 4.4 Kiểm tra hợp đồng `equals`/`hashCode` bằng test

Viết tay `equals`/`hashCode` dễ sót một field hoặc vi phạm tính đối xứng khi có class con. Thư viện **EqualsVerifier** kiểm tra toàn bộ hợp đồng (phản xạ, đối xứng, bắc cầu, nhất quán với `hashCode`, xử lý `null`, field nào bị bỏ sót) chỉ với một dòng:

```java
class MoneyTest {

    @Test
    void equalsAndHashCodeFollowContract() {
        EqualsVerifier.forClass(Money.class).verify();
    }

    @Test
    void sameValueInHashSetCountsOnce() {
        Set<Money> set = new HashSet<>();
        set.add(new Money(199_000, "VND"));
        set.add(new Money(199_000, "VND"));
        assertThat(set).hasSize(1);                           // đúng lỗi giỏ hàng ở mục 1.1
    }
}
```

Nếu ai đó thêm field `note` vào `Money` mà quên đưa vào `equals`, test đầu báo lỗi ngay và chỉ ra field bị thiếu. Với `record`, hợp đồng do compiler sinh nên không cần test này, nhưng test thứ hai vẫn hữu ích như tài liệu về hành vi mong muốn.

### 4.5 `equals`/`hashCode` cho entity JPA

Entity `Order` có id do database sinh khác hẳn value object: trước khi lưu, `id` là `null`; sau khi lưu mới có giá trị. Dùng `Objects.hash(id)` làm `hashCode` thì hash **đổi** ngay sau `save()`, và entity đang nằm trong một `HashSet` (ví dụ tập `lines` của đơn) trở nên không tìm thấy được (mục 3.1, hệ quả 1). Cách cài đặt an toàn phổ biến:

```java
@Entity
public class OrderLineEntity {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ... các field khác

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OrderLineEntity other)) return false;
        return id != null && id.equals(other.id);          // hai entity chưa lưu không bao giờ bằng nhau
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();                       // hằng số: không đổi khi id được gán
    }
}
```

Các quyết định trong code:

1. **`equals` theo `id`, nhưng chỉ khi đã có `id`**: hai entity mới tạo khác nhau dù mọi field giống nhau, đúng ngữ nghĩa "hai dòng sẽ được chèn".
2. **`hashCode` là hằng số theo class**: mọi entity cùng loại rơi vào một bucket, nên `HashSet` lớn sẽ chậm. Chấp nhận được vì tập entity trong một quan hệ thường nhỏ (vài chục dòng hàng của một đơn). Nếu entity có **khoá tự nhiên** bất biến (mã SKU, email đã chuẩn hoá), dùng khoá đó cho cả `equals` và `hashCode` thì tốt hơn.
3. **Không dùng `record` cho entity**: JPA cần constructor không tham số, field sửa được và proxy kế thừa class; record không đáp ứng những điều này. Record hợp với DTO và kết quả truy vấn (projection).
4. **`instanceof` thay cho so sánh `getClass()`** để proxy lazy của Hibernate (một class con sinh lúc chạy) vẫn bằng entity thật.

### 4.6 Ghép chuỗi đúng công cụ cho từng việc

Mỗi tình huống ghép chuỗi trong ShopNow có công cụ hợp nhất:

```java
// Danh sách mã đơn cho email thông báo: Collectors.joining
String ids = orders.stream().map(o -> String.valueOf(o.id())).collect(Collectors.joining(", ", "[", "]"));

// Mẫu văn bản cố định có tham số: formatted (Java 15+)
String subject = "Đơn %s đã được giao lúc %s".formatted(order.code(), deliveredAt);

// Đoạn văn bản nhiều dòng: text block (Java 15+)
String sql = """
        SELECT id, status
        FROM orders
        WHERE customer_id = ?
        """;
```

Các lưu ý:

1. `String.format`/`formatted` phân tích chuỗi mẫu mỗi lần gọi, chậm hơn ghép trực tiếp nhiều lần; tránh trong vòng lặp nóng, ví dụ ghi log từng dòng của job 200.000 đơn (dùng tham số `{}` của SLF4J để chỉ ghép khi log thật sự được ghi).
2. Text block bỏ phần thụt lề chung của các dòng (theo dòng ít thụt nhất, kể cả dòng chứa `"""` đóng), và luôn dùng ký tự xuống dòng `\n` bất kể hệ điều hành.
3. Câu SQL trong text block vẫn phải dùng tham số `?`; ghép giá trị người dùng nhập vào chuỗi SQL là lỗ hổng SQL injection, dù ghép bằng công cụ nào.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đã gây sự cố thật trong các codebase Java.

### 5.1 Dùng `==` để so sánh `String`

- **Triệu chứng:** test với dữ liệu nhỏ đều qua, production thỉnh thoảng so sánh sai.
- **Nguyên nhân:** literal nằm trong String pool nên `==` đúng trong test; chuỗi đọc từ request hay DB là object mới.
- **Cách phát hiện:** bật rule SpotBugs/Sonar "String comparison using ==".
- **Cách sửa:** luôn dùng `equals()` hoặc `Objects.equals(a, b)` (an toàn với `null`).

### 5.2 Object mutable làm key

- **Triệu chứng:** `map.get(key)` trả `null` dù vừa `put` cùng key.
- **Nguyên nhân:** sửa field tham gia `hashCode` sau khi đã `put`. Object vẫn nằm ở bucket cũ, nhưng lần tìm mới tính ra bucket khác.
- **Cách phát hiện:** key là class có setter, hoặc JPA entity dùng làm key.
- **Cách sửa:** chỉ dùng object bất biến (`String`, `record`, value object `final`) làm key.

:::pitfall JPA entity và hashCode
Đưa `id` tự sinh vào `hashCode` của entity khiến hash đổi sau khi `persist` (từ `null` thành số). Entity đã nằm trong `HashSet` trước khi lưu sẽ "biến mất". Hoặc dùng business key bất biến, hoặc trả `hashCode` cố định theo class và so `equals` theo id khác `null`.
:::

### 5.3 "Bất biến" nửa vời

- **Triệu chứng:** `record` hoặc class `final` vẫn bị thay đổi nội dung.
- **Nguyên nhân:** field là `List`, `Date` hoặc mảng được giữ nguyên tham chiếu từ bên ngoài, hoặc getter trả thẳng list nội bộ.
- **Cách sửa:** `List.copyOf`, `Map.copyOf` trong constructor; dùng kiểu bất biến (`LocalDate` thay cho `Date`).

## 6. Trade-off, so sánh và khi nào không dùng

**Viết value object bằng gì:**

| Cách | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| `record` (Java 16+) | Ngắn, đúng hợp đồng, bất biến | Không kế thừa được, mọi component đều có accessor public | Mặc định cho DTO, value object |
| Class viết tay | Toàn quyền kiểm soát | Dễ sai, dài | Cần ẩn field, `equals` đặc biệt |
| Lombok `@Value` | Ngắn trên Java cũ | Phụ thuộc annotation processor | Codebase Java 8/11 |

**Bất biến hay có thể thay đổi:**

| | Bất biến | Có thể thay đổi |
|---|---|---|
| Chia sẻ giữa thread | An toàn, không cần khoá | Cần đồng bộ |
| Làm key `HashMap` | An toàn | Nguy hiểm |
| Chi phí | Tạo object mới mỗi lần "sửa" | Sửa tại chỗ |
| Hợp khi | Value object, cấu hình, DTO, event | Entity có vòng đời (JPA), bộ đệm lớn sửa liên tục |

## 7. Góc phỏng vấn

Hai chủ đề này thường là câu mở đầu. Người phỏng vấn nghe xem bạn chỉ thuộc định nghĩa hay hiểu **hệ quả**.

:::interview "Vì sao override equals thì phải override hashCode?"
Trả lời theo ba bước: (1) hợp đồng: hai object `equals` thì phải cùng `hashCode`; (2) cơ chế: `HashMap`/`HashSet` chọn bucket bằng hash trước, chỉ gọi `equals` trong cùng bucket, nên hash khác thì `equals` không bao giờ được gọi; (3) hệ quả: phần tử trùng trong `Set`, `get` trả `null`. Điểm cộng: nhắc `record` và bẫy hash của JPA entity. Bị trừ điểm: chỉ nói "vì quy định như vậy".
:::

:::interview "Vì sao String immutable?"
Nêu đủ ba lý do: String pool chia sẻ an toàn, thread-safe không cần khoá, hash được cache và key không bị đổi sau khi kiểm tra. Rồi nêu hệ quả: `+=` trong vòng lặp là O(n²), dùng `StringBuilder`. Bị trừ điểm: nhầm `StringBuilder` là thread-safe (đó là `StringBuffer`).
:::

Các câu nối tiếp hay gặp: "`new String("a")` tạo mấy object?", "Làm sao viết một class bất biến có field là `List`?".

## Key takeaways

- Hai object `equals` thì bắt buộc cùng `hashCode`; collection chọn bucket bằng hash trước khi gọi `equals`.
- Dùng `record` cho value object và key của `HashMap`; không dùng object mutable làm key.
- `String` bất biến nên chia sẻ được qua String pool; `+=` trong vòng lặp là O(n²), dùng `StringBuilder`.
- Class bất biến: field `private final`, class `final`, không setter, sao chép collection khi nhận vào.
- So sánh nội dung bằng `equals`, không bằng `==`.
