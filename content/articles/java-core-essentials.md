---
id: art-java-core-essentials
slug: java-core-essentials
title: "Lớp Object, equals/hashCode, String và immutability"
summary: "Hợp đồng equals/hashCode của lớp Object và vì sao HashMap phụ thuộc vào nó, vì sao String immutable và String pool hoạt động ra sao, cách viết một class bất biến đúng."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 29
tags: [object, equals, hashcode, string, string-pool, immutability, record]
updatedAt: 2026-11-27
relatedQuestions: [q-java-01, q-java-07]
relatedArticles: [java-oop-fundamentals, java-exception-handling, java-collections-internals, java-modern-features, java-comparable-comparator, java-date-time, java-enums]
---

Mọi class trong Java đều kế thừa từ class `Object`. Ba method thừa hưởng từ đó là `equals`, `hashCode` và `toString`; riêng `equals` và `hashCode` đi kèm những quy tắc mà collection và framework mặc định là bạn đã tuân theo. Vi phạm các quy tắc này không gây lỗi biên dịch, mà gây ra lỗi lúc chạy như giỏ hàng bị trùng dòng, hay dữ liệu "biến mất" khỏi `HashMap`. Bài này cũng giải thích `String` và tính bất biến (immutability), là hai chủ đề rất hay được hỏi khi phỏng vấn.

## 1. Tổng quan: các hợp đồng của Object và immutability là gì, tại sao cần

Mục này trả lời: lớp `Object` hứa hẹn điều gì, ai dựa vào lời hứa đó, và vì sao object bất biến giúp tránh cả một nhóm lỗi.

### 1.1 Vấn đề cần giải quyết

Trong một sprint, đội **ShopNow** gặp ba lỗi:

- Giỏ hàng lưu sản phẩm trong `HashSet<CartItem>`. Người dùng thêm cùng một sản phẩm hai lần và giỏ hàng có **hai dòng trùng nhau**, dù `CartItem` đã có method `equals`.
- Báo cáo doanh thu cuối ngày ghép 200.000 dòng thành file CSV bằng `+=`. Job chạy **40 phút** thay vì vài giây.
- Một object `Money` dùng chung làm "giá gốc" cho nhiều đơn. Code áp khuyến mãi gọi `price.setAmount(...)` trên object đó, và **mọi đơn khác** cũng bị giảm giá theo.

Ba lỗi trông khác nhau nhưng cùng một gốc: người viết code không nắm những quy tắc Java đặt ra cho object, chuỗi và dữ liệu dùng chung.

### 1.2 Các hợp đồng của Object và immutability là gì

#### Hợp đồng của Object

**Hợp đồng** (contract) ở đây là bộ quy tắc mà class của bạn phải tuân theo để các phần khác của Java hoạt động đúng. Compiler không kiểm tra được những quy tắc này. Ba method liên quan:

| Method | Trả lời câu hỏi |
|---|---|
| `equals(Object)` | Hai object có **bằng nhau về giá trị** không? |
| `hashCode()` | Số nguyên đại diện cho object là gì? Số này **phải nhất quán với `equals`** |
| `toString()` | Mô tả object bằng chữ như thế nào, để dùng khi ghi log và debug? |

#### Immutability

**Immutability** (tính bất biến) là cách thiết kế sao cho trạng thái của object **không thể thay đổi sau khi tạo**. Ví dụ quen thuộc nhất là `String`: mọi thao tác trông như "sửa" chuỗi thật ra đều tạo ra một chuỗi mới.

#### Vì sao vi phạm hợp đồng lại nguy hiểm

Hãy nghĩ tới luật giao thông. Xe của bạn vẫn chạy được khi vượt đèn đỏ, nhưng những người khác đang đi đường với giả định rằng bạn sẽ dừng. Code Java cũng vậy: nhiều thành phần hành động dựa trên một giả định về object của bạn.

```text
  Ai tin vào điều gì
  HashMap / HashSet   -> a.equals(b) thì a.hashCode() == b.hashCode()
  String pool         -> chuỗi không bao giờ bị sửa
  Code dùng chung obj -> object bất biến thì chia sẻ thoải mái, kể cả giữa các thread
```

Điểm giống nhau quan trọng nhất là vi phạm thường **không gây lỗi ngay tại chỗ**. Hậu quả xuất hiện ở một chỗ khác, vào một lúc khác, nên rất khó lần ngược về nguyên nhân.

### 1.3 Dùng để làm gì

Nắm được các quy tắc này, bạn làm được bốn việc:

- **Dùng value object trong `HashMap`/`HashSet`** mà không bị trùng hay mất dữ liệu. **Value object** là object được xác định bằng giá trị của nó, như `Money`, `Sku`, `OrderId`.
- **Xử lý chuỗi lớn** (log, CSV, JSON) mà không tạo ra quá nhiều object thừa.
- **Chia sẻ dữ liệu** (giá gốc, cấu hình) giữa nhiều đơn hàng, nhiều thread mà không sợ ai đó sửa ngầm.
- **Đọc log dễ hơn**, nhờ `toString()` in ra thông tin có ý nghĩa.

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

Các mục sau dùng một số thuật ngữ với nghĩa rất cụ thể. Bảng này định nghĩa chúng trước. Hãy đặc biệt để ý hai dòng đầu, vì phân biệt được **identity** (cùng một object) và **equality** (cùng giá trị) là nền của cả bài.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Identity** | Hai biến trỏ tới **cùng một** object; kiểm tra bằng `==` | `order1 == order2` |
| **Equality** | Hai object có **cùng giá trị** theo nghĩa nghiệp vụ; kiểm tra bằng `equals()` | Hai `Money(100_000, "VND")` |
| **Hash code** | Số nguyên đại diện cho object, `HashMap` dùng để chọn "ngăn" cất nó | `sku.hashCode()` |
| **Bucket** | Một "ngăn" trong bảng của `HashMap`/`HashSet` | Ngăn số 1, ngăn số 10 |
| **Collision** | Hai object khác nhau có cùng hash code; điều này được phép | `"Aa"` và `"BB"` |
| **Immutable** | Object không thể thay đổi sau khi tạo | `String`, `Money` |
| **String pool** | Kho trong JVM, giữ một bản duy nhất cho mỗi chuỗi viết sẵn trong code (literal) | `"VND"` chỉ có một object |
| **Defensive copy** | Sao chép dữ liệu sửa được (mutable) khi nhận vào hoặc trả ra, để bên ngoài không sửa được dữ liệu bên trong | `List.copyOf(lines)` |

**Mô hình tư duy.** Với mỗi chủ đề trong bài, hãy hỏi: "**ai đang tin vào điều gì?**" `HashSet` tin rằng `equals` và `hashCode` khớp nhau. Code đang dùng chung một object tin rằng không ai sửa nó. Biết ai tin vào điều gì thì sẽ hiểu vì sao lỗi xảy ra.

## 3. Cơ chế hoạt động

Phần này mô tả những gì xảy ra bên trong, đủ để bạn tự suy ra các bẫy ở mục 5 thay vì học thuộc.

### 3.1 `HashSet` dùng `hashCode` và `equals` thế nào

Bên trong, `HashSet` dùng một `HashMap` để lưu phần tử. Khi bạn gọi `cart.add(item)`:

1. Java gọi `item.hashCode()`, và từ số đó tính ra item thuộc **bucket** nào.
2. Nếu bucket đó đang trống, item được đặt vào. Xong.
3. Nếu bucket đã có phần tử, Java so item với từng phần tử: so hash trước, hash bằng nhau mới gọi `equals()`. Nếu tìm thấy một phần tử bằng item thì **không thêm**.

Điều quan trọng là `equals` chỉ được gọi giữa các phần tử **cùng bucket**. Sơ đồ sau cho thấy chuyện gì xảy ra khi hai item "bằng nhau" lại có hash khác nhau:

```text
item A (hash=17) ---> bucket 1:  [A]
item B (hash=42) ---> bucket 10: [B]       A.equals(B) == true
                                           nhưng không bao giờ được so!
```

Đây chính là lỗi giỏ hàng trùng dòng ở mục 1.1. `CartItem` đã override `equals` nhưng **quên** override `hashCode`. Hash mặc định thừa hưởng từ `Object` gắn với từng object riêng, nên hai item bằng nhau vẫn thường có hash khác nhau, rơi vào hai bucket khác nhau, và bước 3 không bao giờ so chúng với nhau.

#### Hợp đồng đầy đủ

- Nếu `a.equals(b)` là `true` thì **bắt buộc** `a.hashCode() == b.hashCode()`.
- Chiều ngược lại không đúng: hash trùng nhau **không** có nghĩa là hai object bằng nhau (collision được phép).
- `equals` phải thoả các tính chất sau:

| Tính chất | Nghĩa là |
|---|---|
| Phản xạ | `a.equals(a)` là `true` |
| Đối xứng | `a.equals(b)` và `b.equals(a)` cho cùng kết quả |
| Bắc cầu | `a` bằng `b`, `b` bằng `c`, thì `a` bằng `c` |
| Nhất quán | Dữ liệu không đổi thì gọi bao nhiêu lần cũng cùng kết quả |
| Với `null` | `a.equals(null)` là `false` |

- `hashCode` của một object phải giữ nguyên chừng nào các field dùng trong `equals` chưa thay đổi.

#### `HashMap` tính bucket như thế nào

Phần này mô tả rút gọn cách làm của `HashMap` từ Java 8:

1. Bảng bucket luôn có kích thước là luỹ thừa của 2, mặc định là 16.
2. `HashMap` trộn các bit cao của hash xuống các bit thấp (`h ^ (h >>> 16)`).
3. Chỉ số bucket bằng `hash & (số bucket - 1)`.
4. Khi số phần tử vượt quá 75% số bucket (con số 0,75 này gọi là **load factor**), bảng tăng gấp đôi và các phần tử được chia lại.

Cơ chế đầy đủ, kể cả việc bucket quá dài được chuyển thành cây, nằm ở bài Collections bên trong.

#### Hai hệ quả hay làm code nghiệp vụ vấp ngã

**Hệ quả 1: sửa field của object đang nằm trong `HashSet`.** Giả sử field đó được dùng trong `hashCode`. Sau khi sửa, hash mới chỉ tới một bucket khác, nhưng object vẫn đang nằm ở bucket cũ. Khi đó `contains(item)` trả `false` và `remove(item)` không xoá được: phần tử nằm trong set nhưng không tra ra được nữa. Vì lý do này, key của `HashMap` và phần tử của `HashSet` nên là object bất biến.

**Hệ quả 2: `TreeSet` và `TreeMap` không dùng `equals`.** Chúng dùng `compareTo` hoặc `Comparator`: hai object cho kết quả so sánh bằng 0 được coi là trùng nhau, kể cả khi `equals` trả `false`.

Ví dụ rõ nhất là `BigDecimal` với `new BigDecimal("2.0")` và `new BigDecimal("2.00")`. Theo `equals` chúng khác nhau (khác số chữ số sau dấu phẩy), còn theo `compareTo` chúng bằng nhau. Vì vậy cho cả hai vào `HashSet` được 2 phần tử, cho vào `TreeSet` chỉ được 1. Tài liệu Java gọi đây là thứ tự "không nhất quán với equals".

### 3.2 String immutable và String pool

`String` là **immutable**. Mọi method trông như sửa chuỗi (`concat`, `replace`, `toUpperCase`) đều không đụng tới chuỗi cũ, mà trả về kết quả dưới dạng một chuỗi khác.

#### Vì sao Java thiết kế như vậy

1. **Chia sẻ an toàn.** JVM có thể cho nhiều nơi dùng chung một object `"VND"`, vì không nơi nào sửa được nó.
2. **An toàn khi nhiều thread cùng dùng.** Không ai sửa được nên không cần khoá.
3. **Không bị đổi sau khi đã kiểm tra.** Tên class, đường dẫn file, key của `HashMap` giữ nguyên giá trị. Nhờ vậy `hashCode` của chuỗi cũng chỉ cần tính một lần rồi lưu lại.

#### String pool

**String pool** là nơi JVM giữ một bản duy nhất cho mỗi **literal** (chuỗi viết sẵn trong code) và mỗi chuỗi hằng mà compiler tính được lúc biên dịch. Từ Java 7, pool nằm trong heap.

```text
String a = "VND";              a ---+
String b = "VND";              b ---+--> [ "VND" ]  (trong pool)
String c = new String("VND");  c ------> [ "VND" ]  (object mới, ngoài pool)

a == b       -> true   (cùng object)
a == c       -> false  (khác object)
a.equals(c)  -> true
```

Chuỗi được tạo **lúc chạy** (đọc từ request, ghép từ biến) là object riêng, không nằm trong pool, trừ khi bạn gọi `intern()` để lấy bản trong pool.

#### Hệ quả với việc ghép chuỗi

Với `s += x` trong vòng lặp, mỗi vòng phải **tạo một chuỗi mới** và chép toàn bộ nội dung cũ sang. Chuỗi càng dài thì mỗi lần chép càng lâu, nên tổng thời gian tăng theo bình phương số dòng, gọi là O(n²). Đây là lý do job CSV ở mục 1.1 chạy 40 phút.

`StringBuilder` tránh được việc này: nó ghi vào một mảng bên trong, mảng này nới rộng khi cần, và chỉ tạo `String` một lần ở cuối.

Phần còn lại của mục này là một số chi tiết cài đặt. Bạn có thể quay lại đọc khi cần hiểu về hiệu năng.

#### Một ký tự tốn bao nhiêu byte

Từ Java 9, `String` lưu nội dung trong một mảng `byte[]`, gọi là **compact strings**:

- Nếu **mọi** ký tự trong chuỗi thuộc bảng Latin-1, mỗi ký tự tốn 1 byte.
- Chỉ cần **một** ký tự nằm ngoài Latin-1, cả chuỗi dùng 2 byte cho mỗi đơn vị ký tự. Nhiều chữ tiếng Việt như `ạ`, `ơ`, `đ` nằm ngoài Latin-1, nên chuỗi tiếng Việt thường thuộc trường hợp này.

#### `hashCode` được tính một lần

`hashCode` của chuỗi tính theo công thức `s[0]·31^(n−1) + s[1]·31^(n−2) + … + s[n−1]`. Kết quả được **lưu lại** trong một field của object sau lần tính đầu tiên. Vì vậy dùng cùng một chuỗi làm key nhiều lần không phải tính lại, và vì chuỗi không đổi nên giá trị đã lưu luôn đúng.

#### Phép `+` được biên dịch thế nào

Từ Java 9, với mỗi biểu thức ghép chuỗi, compiler sinh một lời gọi `invokedynamic` tới `StringConcatFactory`, thay vì sinh code `StringBuilder` như trước. JVM chọn cách ghép phù hợp lúc chạy, thường tính được tổng độ dài trước để chỉ cấp bộ nhớ một lần.

Cải tiến này chỉ áp dụng **trong phạm vi một biểu thức**. Trong vòng lặp, mỗi vòng vẫn tạo một chuỗi mới, nên vấn đề O(n²) vẫn còn nguyên.

#### `StringBuilder` nới rộng thế nào

Khi mảng bên trong đầy, `StringBuilder` tạo mảng mới có dung lượng khoảng gấp đôi cộng 2, rồi chép nội dung cũ sang. Vì dung lượng tăng gấp đôi mỗi lần, số lần phải chép rất ít so với kích thước cuối cùng, và tổng chi phí vẫn tăng tuyến tính. Khai báo trước dung lượng (mục 4.2) chỉ giúp bớt vài lần chép.

#### Nhiều chuỗi trùng nội dung

Dữ liệu đọc vào có thể chứa hàng triệu chuỗi `"Hà Nội"`, mỗi chuỗi là một object riêng. Tuỳ chọn `-XX:+UseStringDeduplication` cho phép bộ gom rác để các chuỗi đó dùng chung một mảng byte bên trong, nhờ vậy giảm bộ nhớ. Tuỳ chọn này ban đầu chỉ có ở G1; từ Java 18 các bộ gom rác khác cũng hỗ trợ. Nó không làm thay đổi kết quả của `==`, vì các object `String` vẫn riêng biệt.

### 3.3 Điều kiện để một class bất biến

Khai báo field `final` thôi chưa đủ. Một class thật sự bất biến khi thoả **cả năm** điều kiện:

| # | Điều kiện | Ngăn chuyện gì |
|---|---|---|
| 1 | Không có method làm thay đổi trạng thái (setter, `add...`) | Sửa trực tiếp |
| 2 | Mọi field là `private final` | Sửa từ bên ngoài, gán lại field |
| 3 | Class là `final` (hoặc constructor là `private`) | Class con thêm trạng thái sửa được |
| 4 | Field kiểu sửa được (`List`, `Date`, mảng) được **sao chép** khi nhận vào và khi trả ra | Sửa gián tiếp qua tham chiếu giữ bên ngoài |
| 5 | Constructor không để lộ `this` ra ngoài | Nơi khác nhìn thấy object khi chưa tạo xong |

Đạt đủ năm điều kiện, object có thể được chia sẻ giữa nhiều đơn hàng và nhiều thread, hoặc làm key `HashMap`, mà không cần lo ai sửa nó.

Dưới đây là ba chi tiết khiến "bất biến" khó hơn vẻ ngoài.

#### Bản sao khác lớp bọc

Hai cách sau trông giống nhau nhưng hành vi khác hẳn:

| Cách viết | Nó tạo ra gì | Khi `list` gốc bị sửa |
|---|---|---|
| `List.copyOf(list)` (Java 10+) | Một danh sách không sửa được, chứa bản sao | Không bị ảnh hưởng |
| `Collections.unmodifiableList(list)` | Chỉ là **lớp bọc** quanh `list` gốc | Lớp bọc **thấy ngay** thay đổi |

Với lớp bọc, bạn không sửa được **qua nó**, nhưng ai còn giữ `list` gốc vẫn sửa được. Dùng lớp bọc cho field của class bất biến là lỗi phổ biến.

Có hai điểm nhỏ về `List.copyOf`: nó không chấp nhận phần tử `null`; và nếu `list` vốn đã là danh sách bất biến (tạo bởi `List.of` hoặc `List.copyOf`), nó có thể trả lại chính object đó mà không chép, điều này an toàn vì không ai sửa được.

#### Bất biến nông

`List.copyOf` chỉ chép **danh sách**, không chép các phần tử bên trong. Nếu `OrderLine` có setter thì đơn hàng vẫn bị sửa được thông qua phần tử. Muốn bất biến thật, các thành phần bên trong cũng phải bất biến.

#### `final` còn có ý nghĩa với đa luồng

Java Memory Model (bộ quy tắc về việc thread này khi nào thấy dữ liệu do thread khác ghi) có một bảo đảm riêng cho field `final`: nếu constructor chạy xong mà không để lộ `this` (điều kiện 5), mọi thread nhìn thấy object đều thấy đúng giá trị của các field `final`. Bảo đảm này đúng cả khi object được truyền sang thread khác qua một biến không đồng bộ. Field không phải `final` không có bảo đảm đó (xem bài Java Memory Model).

### 3.4 `record` làm gì cho bạn

**`record`** (Java 16+) là cách khai báo ngắn cho một class chỉ chứa dữ liệu. Từ danh sách thành phần bạn khai báo, compiler tự sinh:

- một field `private final` cho mỗi thành phần;
- một constructor nhận đủ mọi thành phần (gọi là **canonical constructor**);
- một method đọc cho mỗi thành phần, trùng tên thành phần: `amount()`, không phải `getAmount()`;
- `equals`, `hashCode`, `toString` dựa trên mọi thành phần.

Record cũng có một số giới hạn: nó ngầm là `final`; không kế thừa được class khác (nhưng implement được interface); không khai báo thêm được field của từng object.

**Compact constructor** là cú pháp `public Money { ... }`, không có danh sách tham số. Code trong đó chạy **trước** khi các field được gán, nên đây là chỗ kiểm tra và chuẩn hoá dữ liệu đầu vào. Nếu bạn gán lại tham số, ví dụ `lines = List.copyOf(lines)`, thì giá trị mới đó sẽ được lưu vào field.

Một lưu ý: record chỉ bảo đảm không gán lại được field. Nếu một thành phần là kiểu sửa được, bạn vẫn phải tự sao chép (mục 4.3).

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây sửa ba lỗi của ShopNow.

### 4.1 Value object `Money` đúng hợp đồng

Trước hết là cách cài `equals` và `hashCode` bằng tay, để thấy một class đúng hợp đồng cần những gì:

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

Bốn điểm cần để ý:

- Class và các field đều `final`, nên giá trị không đổi được sau khi tạo.
- `hashCode` dùng **đúng những field** mà `equals` so sánh: `amount` và `currency`.
- Dòng `instanceof` xử lý luôn trường hợp `o` là `null` (kết quả là `false`).
- `plus()` không sửa object hiện tại mà trả về một `Money` mới.

Từ Java 16, bạn có thể viết cùng class này bằng `record`, ngắn hơn nhiều. Phần kiểm tra đầu vào đặt trong compact constructor:

```java
public record Money(long amount, String currency) {
    public Money {
        Objects.requireNonNull(currency);   // chạy trước khi gán field
    }
    public Money plus(Money other) {
        if (!currency.equals(other.currency)) throw new IllegalArgumentException("Khác loại tiền");
        return new Money(amount + other.amount, currency);
    }
}
```

`record` tự sinh `equals`, `hashCode` và `toString` dựa trên **mọi** thành phần, nên bạn không thể quên field nào. Lỗi "giảm giá lan sang đơn khác" ở mục 1.1 cũng biến mất: không còn `setAmount()`, nên áp khuyến mãi phải tạo một `Money` mới dành riêng cho đơn đó.

### 4.2 Ghép báo cáo CSV

Đoạn này sửa job chạy 40 phút. Phiên bản sai tạo một chuỗi mới ở mỗi dòng:

```java
String csv = "";
for (Order o : orders) {                       // 200.000 đơn
    csv += o.id() + "," + o.total() + "\n";    // chép lại toàn bộ csv mỗi vòng
}
```

Phiên bản đúng ghi mọi dòng vào cùng một `StringBuilder`:

```java
var sb = new StringBuilder(orders.size() * 32);   // ước lượng trước dung lượng
for (Order o : orders) {
    sb.append(o.id()).append(',').append(o.total()).append('\n');
}
String csv = sb.toString();
```

Nhờ không phải chép lại phần đã ghi ở mỗi vòng, thời gian giảm từ cỡ O(n²) xuống O(n): số dòng tăng 10 lần thì thời gian tăng khoảng 10 lần, thay vì khoảng 100 lần.

Hai lưu ý để không áp dụng quá tay:

- Một biểu thức ghép đơn lẻ như `a + b + c` hoàn toàn ổn, không cần đổi sang `StringBuilder`.
- `StringBuffer` có các method giống `StringBuilder` nhưng mọi method đều `synchronized`. Chỉ cần nó khi nhiều thread thật sự ghi chung một bộ đệm, trường hợp này hiếm.

### 4.3 Class bất biến có collection bên trong

Đơn hàng đã xác nhận thì không được thay đổi danh sách sản phẩm. Dùng record thôi chưa đủ, vì `List` là kiểu sửa được. Dòng cần để ý là dòng **sao chép** danh sách khi nhận vào:

```java
public record ConfirmedOrder(OrderId id, List<OrderLine> lines, Money total) {
    public ConfirmedOrder {
        lines = List.copyOf(lines);    // bản sao bất biến; bên ngoài sửa list gốc cũng không ảnh hưởng
    }
}
```

Nếu thiếu dòng `List.copyOf`, record chỉ "bất biến" ở bề ngoài: bạn không gán lại được field `lines`, nhưng ai còn giữ danh sách gốc vẫn thêm, xoá được dòng sản phẩm của đơn. Vì bản sao tạo bởi `List.copyOf` không sửa được, method `lines()` trả thẳng nó ra ngoài cũng an toàn.

### 4.4 Kiểm tra hợp đồng `equals`/`hashCode` bằng test

Khi viết `equals` và `hashCode` bằng tay, bạn dễ quên một field, hoặc làm hỏng tính đối xứng khi có class con. Thư viện **EqualsVerifier** kiểm tra giúp các tính chất của hợp đồng: phản xạ, đối xứng, bắc cầu, khớp với `hashCode`, xử lý `null`, và có field nào bị bỏ sót không.

Test dưới đây dành cho phiên bản class viết tay ở mục 4.1:

```java
class MoneyTest {

    @Test
    void equalsAndHashCodeFollowContract() {
        EqualsVerifier.forClass(Money.class)
                .withNonnullFields("currency")                // constructor đã cấm null
                .verify();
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

Dòng `withNonnullFields` là cần thiết. Mặc định, EqualsVerifier thử tạo object có field `null` mà không đi qua constructor. Nếu không khai báo gì, nó báo lỗi vì `currency.equals(...)` ném `NullPointerException`.

Test đầu tiên có ích về lâu dài: nếu ai đó thêm field `note` vào `Money` mà quên đưa vào `equals`, test sẽ báo lỗi và chỉ ra field bị thiếu. Với `record`, `equals` và `hashCode` do compiler sinh nên không cần test này. Test thứ hai thì vẫn hữu ích với cả hai, vì nó ghi lại hành vi bạn mong muốn.

### 4.5 `equals`/`hashCode` cho entity JPA

**Entity** JPA (object được lưu thành dòng trong database) khác hẳn value object ở một điểm: nếu id do database sinh, thì **trước khi lưu `id` là `null`**, sau khi lưu mới có giá trị.

Điều đó dẫn tới một lỗi. Nếu viết `hashCode` bằng `Objects.hash(id)`, hash sẽ **thay đổi** ngay sau `save()`. Entity đã được đặt vào một `HashSet` từ trước (ví dụ tập `lines` của một đơn) sẽ không tra ra được nữa (mục 3.1, hệ quả 1).

Một cách cài đặt an toàn thường được dùng:

```java
@Entity
public class OrderLineEntity {

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ... các field khác

    public Long getId() { return id; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof OrderLineEntity other)) return false;
        return id != null && id.equals(other.getId());      // dùng getter: other có thể là proxy
    }

    @Override
    public int hashCode() {
        return OrderLineEntity.class.hashCode();            // hằng số: không đổi khi id được gán
    }
}
```

Bốn quyết định trong đoạn code này:

**1. `equals` so theo `id`, nhưng chỉ khi đã có `id`.** Hai entity vừa tạo, chưa lưu, được coi là khác nhau dù mọi field giống nhau. Điều này đúng ý nghĩa nghiệp vụ, vì chúng sẽ trở thành hai dòng riêng trong database.

**2. `hashCode` trả một hằng số.** Giá trị này không đổi trong suốt vòng đời entity. Đổi lại, mọi entity cùng loại rơi vào cùng một bucket, nên `HashSet` rất lớn sẽ chậm. Điều này thường chấp nhận được vì tập entity trong một quan hệ khá nhỏ, ví dụ vài chục dòng hàng của một đơn. Nếu entity có **khoá tự nhiên** không đổi (mã SKU, email đã chuẩn hoá), dùng khoá đó cho cả `equals` và `hashCode` thì tốt hơn.

**3. Không dùng `record` cho entity.** JPA cần constructor không tham số, field sửa được, và khả năng tạo proxy bằng cách kế thừa class. Record không đáp ứng các yêu cầu này. Record hợp với DTO và kết quả truy vấn (projection).

**4. Cẩn thận với proxy.** Khi tải lazy, Hibernate có thể đưa cho bạn một **proxy**: object của một class con sinh ra lúc chạy, chưa nạp dữ liệu. Từ đó có ba yêu cầu:

- Dùng `instanceof` chứ không so `getClass()`, để proxy vẫn bằng được entity thật.
- Đọc id của đối tượng còn lại bằng `other.getId()`. Đọc thẳng field `other.id` trên proxy sẽ nhận `null`.
- Trong `hashCode`, dùng `OrderLineEntity.class` chứ không dùng `getClass()`, vì với proxy `getClass()` trả về class của proxy, cho ra hash khác.

### 4.6 Ghép chuỗi đúng công cụ cho từng việc

`StringBuilder` không phải là công cụ duy nhất. Đoạn code dưới đây cho thấy ba tình huống trong ShopNow, mỗi tình huống có một công cụ hợp hơn:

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

| Công cụ | Dùng khi | Tham số trong ví dụ |
|---|---|---|
| `Collectors.joining` | Nối một dãy phần tử | Dấu ngăn cách, phần mở đầu, phần kết thúc |
| `formatted` | Điền giá trị vào một mẫu cố định | `%s` được thay bằng từng giá trị theo thứ tự |
| Text block `"""` | Viết văn bản nhiều dòng như SQL, JSON | Không có |

Ba lưu ý khi dùng:

1. **`formatted`/`String.format` tốn thêm chi phí** vì phải phân tích chuỗi mẫu ở mỗi lần gọi. Tránh dùng trong vòng lặp nóng. Riêng với log, ví dụ log từng dòng của job 200.000 đơn, hãy dùng tham số `{}` của SLF4J: chuỗi chỉ được ghép khi dòng log thật sự được ghi.
2. **Text block xử lý thụt lề tự động.** Nó bỏ phần thụt lề chung, tính theo dòng thụt ít nhất, kể cả dòng chứa `"""` đóng. Ký tự xuống dòng trong kết quả luôn là `\n`, không phụ thuộc hệ điều hành.
3. **SQL trong text block vẫn phải dùng tham số `?`.** Ghép dữ liệu do người dùng nhập vào câu SQL là lỗ hổng SQL injection, dù ghép bằng công cụ nào.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều biên dịch được bình thường, nên chỉ lộ ra khi chạy.

### 5.1 Dùng `==` để so sánh `String`

- **Triệu chứng:** test với dữ liệu nhỏ đều qua, production thỉnh thoảng so sánh sai.
- **Nguyên nhân:** literal nằm trong String pool nên `==` đúng trong test; chuỗi đọc từ request hay DB là object mới.
- **Cách phát hiện:** bật rule SpotBugs/Sonar "String comparison using ==".
- **Cách sửa:** luôn dùng `equals()` hoặc `Objects.equals(a, b)` (an toàn với `null`).

### 5.2 Object mutable làm key

- **Triệu chứng:** `map.get(key)` trả `null` dù vừa `put` đúng key đó.
- **Nguyên nhân:** sau khi `put`, một field dùng trong `hashCode` của key bị sửa. Entry vẫn nằm ở bucket cũ, còn lần tra mới tính ra một bucket khác.
- **Cách phát hiện:** kiểm tra xem class làm key có setter hay không, hoặc có phải là JPA entity không.
- **Cách sửa:** chỉ dùng object bất biến làm key, như `String`, `record` có thành phần bất biến, hoặc value object `final`.

:::pitfall JPA entity và hashCode
Nếu `hashCode` của entity dùng `id` tự sinh, hash sẽ đổi sau khi `persist` (`id` từ `null` thành một số). Entity đã nằm trong `HashSet` từ trước khi lưu sẽ không tra ra được nữa.

Có hai cách tránh: dùng một khoá nghiệp vụ không đổi; hoặc cho `hashCode` trả giá trị cố định theo class và để `equals` so theo `id` khác `null` (mục 4.5).
:::

### 5.3 "Bất biến" nửa vời

- **Triệu chứng:** object là `record` hoặc class `final` nhưng nội dung vẫn bị thay đổi.
- **Nguyên nhân:** một field kiểu `List`, `Date` hoặc mảng vẫn giữ đúng tham chiếu được truyền từ bên ngoài, hoặc getter trả thẳng danh sách sửa được ở bên trong. `final` chỉ ngăn gán lại field, không ngăn sửa object mà field trỏ tới.
- **Cách phát hiện:** viết test sửa danh sách gốc sau khi tạo object, rồi kiểm tra object có thay đổi không.
- **Cách sửa:** gọi `List.copyOf`, `Map.copyOf` trong constructor; ưu tiên kiểu vốn bất biến, ví dụ `LocalDate` thay cho `Date`.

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
**Trả lời theo ba bước:**

1. **Hợp đồng:** hai object `equals` với nhau thì phải có cùng `hashCode`.
2. **Cơ chế:** `HashMap` và `HashSet` dùng hash để chọn bucket trước, và chỉ gọi `equals` giữa các phần tử cùng bucket. Hash khác nhau thì `equals` có thể không bao giờ được gọi.
3. **Hậu quả:** `Set` chứa phần tử trùng, `map.get` trả `null`.

**Điểm cộng:** nhắc tới `record` và vấn đề `hashCode` của JPA entity.

**Câu trả lời bị trừ điểm:** chỉ nói "vì quy định là như vậy".
:::

:::interview "Vì sao String immutable?"
**Nêu ba lý do:**

1. String pool chỉ chia sẻ được an toàn khi không ai sửa chuỗi.
2. Nhiều thread dùng chung mà không cần khoá.
3. Giá trị không đổi sau khi đã kiểm tra, nên làm key an toàn và `hashCode` lưu lại được.

**Nêu thêm hệ quả:** `+=` trong vòng lặp tốn O(n²), nên dùng `StringBuilder`.

**Câu trả lời bị trừ điểm:** nói `StringBuilder` là thread-safe (class thread-safe là `StringBuffer`).
:::

Các câu nối tiếp hay gặp: "`new String("a")` tạo mấy object?", "Làm sao viết một class bất biến có field là `List`?".

## Key takeaways

- Hai object `equals` thì bắt buộc cùng `hashCode`; collection chọn bucket bằng hash trước khi gọi `equals`.
- Dùng `record` cho value object và key của `HashMap`; không dùng object mutable làm key.
- `String` bất biến nên chia sẻ được qua String pool; `+=` trong vòng lặp là O(n²), dùng `StringBuilder`.
- Class bất biến: field `private final`, class `final`, không setter, sao chép collection khi nhận vào.
- So sánh nội dung bằng `equals`, không bằng `==`.
