---
id: art-java-modern-features
slug: java-modern-features
title: "Java hiện đại 17→21: record, sealed, pattern matching và Stream API"
summary: "Những tính năng Java 8–21 thay đổi cách viết code backend: Stream API, record, sealed class, switch expression và pattern matching, kèm khi nào dùng và các bẫy hiệu năng."
topic: java
subtopic: "Java 17/21"
level: intermediate
readTimeMin: 28
tags: [java17, java21, record, sealed, pattern-matching, stream, switch]
updatedAt: 2026-11-27
relatedQuestions: [q-java-15, q-java-16]
relatedArticles: [java-core-essentials, java-concurrency-toolkit]
---

Code Java hiện nay trông khá khác code thời Java 8: ít class viết dài chỉ để chứa dữ liệu, ít chuỗi "kiểm tra kiểu rồi ép kiểu", ít vòng `for` lồng nhau. Khi phỏng vấn, điều quan trọng không phải là nhớ cú pháp mà là hiểu mỗi tính năng **giải quyết vấn đề gì**. Dùng sai các tính năng này, chẳng hạn gọi `parallelStream()` bừa bãi, vẫn có thể gây sự cố.

## 1. Tổng quan: Java hiện đại là gì và tại sao cần

Mục này giải thích vì sao các tính năng mới ra đời, và chúng thay thế cách viết cũ nào.

### 1.1 Vấn đề cần giải quyết

Service thanh toán của **ShopNow** hỗ trợ ba hình thức: thẻ, ví điện tử, thanh toán khi nhận hàng (COD). Code tính phí giao dịch viết theo kiểu Java 8:

- Mỗi hình thức là một class phải tự viết constructor, getter, `equals`, `hashCode`, `toString`: khoảng 60 dòng chỉ cho 3 field.
- Hàm tính phí là một chuỗi `if (p instanceof Card) { Card c = (Card) p; ... } else if ...`. Khi đội thêm hình thức thứ tư (trả góp), **không có gì nhắc** rằng phải sửa cả hàm tính phí. Hậu quả: đơn trả góp bị tính phí 0 đồng trong hai tuần.
- Báo cáo doanh thu theo danh mục dùng ba vòng `for` lồng nhau cùng một `HashMap` tạm, vừa khó đọc vừa dễ sai.

Java 8 không "sai". Vấn đề là ngôn ngữ lúc đó chưa có cách ngắn gọn để nói hai ý: **"class này chỉ chứa dữ liệu"**, và **"chỉ có đúng những trường hợp này"**. Lập trình viên phải viết nhiều, còn compiler không giúp được gì.

### 1.2 Java hiện đại là gì

Trong bài này, **Java hiện đại** là nhóm tính năng từ Java 8 tới Java 21 (một bản LTS) giúp code **ngắn hơn, nói rõ ý định hơn, và để compiler kiểm tra được nhiều hơn**. Có hai nhóm:

| Nhóm | Gồm | Giúp việc gì |
|---|---|---|
| Xử lý tập dữ liệu theo kiểu **khai báo** (Java 8) | Lambda, Stream API, `Optional` | Lọc, biến đổi, tổng hợp dữ liệu |
| **Mô hình hoá dữ liệu** (Java 14–21) | `record`, `sealed`, switch expression, pattern matching | Mô tả dữ liệu và các trường hợp của nó |

**Khai báo** nghĩa là bạn viết **muốn có gì**, thay vì viết từng bước **làm thế nào**.

**Một hình ảnh để dễ nhớ:** vòng `for` giống việc chỉ đường từng chút ("đi thẳng 200 m, rẽ trái, đi tiếp..."), còn Stream giống việc nói "đưa tôi tới ga". Bạn nêu điều mình muốn, thư viện lo cách thực hiện. Phép so sánh này không nói gì về tốc độ: Stream **không** tự động nhanh hơn vòng `for`, nó chủ yếu giúp code dễ đọc hơn.

Các mốc phiên bản cần nhớ:

```text
Java 8  : lambda, Stream, Optional
Java 10 : var
Java 14 : switch expression
Java 15 : text block """..."""
Java 16 : record, pattern matching cho instanceof, Stream.toList()
Java 17 : sealed class  (LTS)
Java 21 : pattern matching cho switch, record pattern,
          sequenced collections, virtual thread  (LTS)
```

### 1.3 Dùng để làm gì

- **DTO, value object, event:** một dòng `record` thay cho một class dài hàng chục dòng.
- **Mô hình hoá một tập trường hợp cố định** (gọi là tập biến thể đóng): hình thức thanh toán, trạng thái đơn hàng, kết quả gọi API (thành công hoặc lỗi).
- **Xử lý nghiệp vụ trên một tập dữ liệu:** lọc, nhóm, tổng hợp đơn hàng và giỏ hàng.
- **Thay chuỗi `if-instanceof`** bằng `switch`, để compiler kiểm tra đã xử lý đủ trường hợp.

### 1.4 Vì sao chọn (và khi nào không)

| Nhu cầu | Cách cũ | Cách hiện đại | Lợi ích |
|---|---|---|---|
| Lớp chỉ chứa dữ liệu | Class + getter + equals/hashCode | `record` | Ngắn, immutable, đúng hợp đồng |
| Tập biến thể đóng | Interface mở + `instanceof` | `sealed interface` + `switch` | Compiler báo thiếu trường hợp |
| Lọc/nhóm/tổng hợp | Vòng `for` + biến tạm | Stream | Ý định rõ, ít biến trung gian |
| Rẽ nhánh trả giá trị | `switch` statement + `break` | Switch expression | Không quên `break`, trả giá trị trực tiếp |

**Khi nào không nên dùng:**

- **Stream cho logic nhiều nhánh, có `break` sớm phức tạp, hoặc cần sửa biến bên ngoài**: vòng `for` rõ ràng hơn.
- **`record` cho JPA entity**: entity cần constructor không tham số và field thay đổi được, `record` không đáp ứng.
- **`parallelStream()` cho tác vụ I/O hoặc tập dữ liệu nhỏ**: thường chậm hơn và có thể làm nghẽn cả ứng dụng (mục 5.1).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Collections bên trong](java-collections-internals) và [Generics](java-generics).

- **Mục 2**: thuật ngữ (lazy, terminal operation, exhaustive...).
- **Mục 3**: Stream chạy thế nào bên trong; compiler kiểm tra `sealed` + `switch` ra sao.
- **Mục 4**: viết lại service thanh toán và báo cáo doanh thu của ShopNow.
- **Mục 5–6**: bẫy `parallelStream`, stream dùng lại, `record` với JPA; so sánh lựa chọn.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn biết khi nào dùng Stream thay vòng `for`, mô hình hoá được một tập biến thể đóng mà compiler bảo vệ, và giải thích được vì sao `parallelStream()` thường không phải câu trả lời.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới đây định nghĩa các thuật ngữ dùng trong cơ chế và code ở các mục sau.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Lambda** | Hàm ẩn danh truyền như một giá trị | `o -> o.total()` |
| **Stream** | Chuỗi xử lý dữ liệu một chiều, dùng một lần, không lưu dữ liệu | `orders.stream()` |
| **Intermediate operation** | Bước biến đổi trả về Stream mới, chưa chạy ngay | `filter`, `map`, `sorted` |
| **Terminal operation** | Bước kích hoạt toàn bộ pipeline và trả kết quả | `toList`, `sum`, `collect` |
| **Lazy evaluation** | Chỉ tính khi thật sự cần kết quả | `filter` không chạy cho tới `toList()` |
| **Short-circuit** | Dừng sớm khi đã có kết quả | `findFirst`, `anyMatch`, `limit` |
| **Record** | Class bất biến chỉ để chứa dữ liệu, tự sinh accessor và `equals`/`hashCode` | `record OrderLine(Sku sku, int qty)` |
| **Sealed** | Kiểu chỉ cho phép một danh sách class con biết trước | `sealed interface PaymentMethod permits Card, Wallet, Cod` |
| **Pattern matching** | Kiểm tra kiểu và tách dữ liệu ra biến trong một bước | `case Card c ->` |
| **Exhaustive** | `switch` phủ hết mọi trường hợp có thể | `switch` trên 3 loại `PaymentMethod` |

**Mô hình tư duy** cho hai nhóm tính năng:

**Stream là một dây chuyền** gồm ba phần: nguồn dữ liệu (ví dụ một collection), các trạm biến đổi (intermediate operation), và trạm cuối đóng gói kết quả (terminal operation). Dây chuyền chỉ chạy khi có trạm cuối.

**`record`, `sealed` và `switch` là bộ ba mô hình hoá dữ liệu**, mỗi cái trả lời một câu hỏi:

| Công cụ | Trả lời câu hỏi |
|---|---|
| `record` | Một trường hợp **gồm những dữ liệu gì**? |
| `sealed` | **Có những trường hợp nào**? |
| `switch` | **Xử lý mỗi trường hợp** ra sao? Compiler kiểm tra đã đủ chưa |

## 3. Cơ chế hoạt động

Phần này giải thích hai cơ chế mà bạn cần hiểu để không dùng sai: Stream chạy từng phần tử theo chiều dọc, và compiler kiểm tra `switch` trên kiểu `sealed`.

### 3.1 Stream chạy theo chiều dọc, không theo từng bước

Xét một pipeline: tìm 2 đơn đầu tiên có giá trị trên 1 triệu đồng và lấy mã của chúng.

```text
orders.stream()
      .filter(o -> o.total() > 1_000_000)
      .map(Order::id)
      .limit(2)
      .toList();
```

Nhiều người nghĩ Stream lọc **cả danh sách** trước, rồi `map` **cả danh sách**, cuối cùng mới cắt lấy 2. Thực tế khác: các bước được **nối** thành một chuỗi, và mỗi phần tử đi **hết chuỗi** rồi mới tới phần tử kế tiếp. Diễn biến như sau:

1. `toList()` (terminal operation) được gọi, pipeline bắt đầu lấy dữ liệu.
2. Đơn #1 (500.000 đ) vào `filter` và bị loại.
3. Đơn #2 (2 triệu) qua `filter`, được `map` thành `"ORD-2"`, rồi qua `limit` (đếm được 1).
4. Đơn #3 (1,5 triệu) cũng đi hết chuỗi. `limit` đếm được 2 và báo **dừng**.
5. Từ đơn #4 trở đi **không đơn nào được xử lý**.

```text
           filter      map        limit(2)
Đơn #1 --> loại
Đơn #2 --> giữ  -->  "ORD-2" -->  1
Đơn #3 --> giữ  -->  "ORD-3" -->  2  -> STOP
Đơn #4..n: không chạy
```

#### Ba hệ quả cần nhớ

**1. Không có terminal operation thì không có gì chạy**, kể cả lệnh `peek` bạn thêm vào để debug.

**2. Một số bước phải gom đủ dữ liệu mới làm tiếp được.** `sorted` và `distinct` là các bước **có trạng thái** (stateful). Riêng `sorted` phải nhận hết mọi phần tử rồi mới phát ra phần tử đầu tiên. Vì vậy đặt `sorted` trước `limit` nghĩa là phải sắp xếp toàn bộ dữ liệu.

**3. Mỗi Stream chỉ dùng được một lần.** Gọi terminal operation lần thứ hai trên cùng Stream sẽ ném `IllegalStateException`.

#### Bên dưới một Stream

Phần này giải thích vì sao thư viện đôi khi bỏ qua cả một số bước.

Nguồn dữ liệu được bọc trong một **`Spliterator`**, đối tượng biết duyệt từng phần tử và biết tự chia đôi khi cần chạy song song. Spliterator còn cho biết một số **đặc tính** của dữ liệu:

| Đặc tính | Nghĩa là |
|---|---|
| `SIZED` | Biết trước số phần tử |
| `ORDERED` | Dữ liệu có thứ tự |
| `DISTINCT` | Không có phần tử trùng |
| `SORTED` | Đã được sắp xếp |

Mỗi bước trung gian có thể giữ hoặc làm mất một đặc tính. Ví dụ `filter` làm mất `SIZED`, vì không biết trước còn lại bao nhiêu phần tử. Thư viện dựa vào các đặc tính này để bỏ bớt công việc thừa:

- `sorted()` trên nguồn đã sắp theo đúng thứ tự tự nhiên có thể không cần sắp lại.
- `distinct()` trên nguồn vốn không trùng (như một `Set`) có thể bỏ qua.
- Từ Java 9, nếu số phần tử tính được thẳng từ nguồn, như trong `list.stream().map(...).count()`, `count()` có thể **không chạy** pipeline. Khi đó hàm trong `map` hay `peek` không được gọi.

Vì điểm cuối cùng, đừng đặt việc có tác dụng phụ vào `peek` hoặc `map` rồi gọi `count()` để "kích hoạt" nó.

#### Stream cho kiểu nguyên thuỷ

Java có ba loại stream riêng là `IntStream`, `LongStream` và `DoubleStream`. Với `mapToLong(Order::total).sum()`, phép cộng diễn ra trực tiếp trên `long`. Còn `map(Order::total).reduce(0L, Long::sum)` phải đóng gói các giá trị thành object `Long`.

### 3.2 Parallel stream chạy ở đâu

`parallelStream()` chia dữ liệu thành nhiều phần và xử lý chúng trên **`ForkJoinPool.commonPool()`** (thread đang gọi cũng tham gia làm). Pool này **dùng chung cho cả JVM**, và số thread mặc định bằng số CPU trừ 1.

Nghĩa là mọi `parallelStream()` và mọi `CompletableFuture.supplyAsync()` không truyền executor trong ứng dụng đều giành nhau chung pool này. Đó là nguồn gốc của lỗi ở mục 5.1.

#### Ba giai đoạn của một lần chạy song song (rút gọn)

1. **Chia.** Spliterator của nguồn được gọi `trySplit()` nhiều lần để tách dữ liệu thành các mảnh. Mức độ chia tốt phụ thuộc vào loại nguồn:

| Nguồn | Chia tốt không |
|---|---|
| `ArrayList`, mảng | Tốt: chia đôi rẻ và đều, vì biết ngay chỉ số ở giữa |
| `LinkedList`, `Stream.iterate`, đọc file theo từng dòng | Kém: phải duyệt mới tìm được chỗ chia, hoặc các mảnh lệch nhau |

2. **Xử lý.** Mỗi mảnh được một thread chạy qua pipeline, vẫn theo "chiều dọc" như mục 3.1.
3. **Gộp.** Kết quả các mảnh được gộp dần lại theo cây đã chia. Với `collect`, mỗi mảnh gom vào một container riêng, sau đó các container được trộn lại bằng hàm **combiner**.

#### Hệ quả trong thực tế

**Giữ thứ tự cũng tốn chi phí.** Với nguồn có thứ tự, các thao tác như `findFirst`, `limit`, `forEachOrdered` buộc các mảnh phải phối hợp để kết quả đúng thứ tự gốc. Nếu không cần thứ tự, dùng `findAny` hoặc `unordered()`.

**Việc nhỏ không đáng để chia.** Với ít phần tử và thao tác rẻ, chi phí chia và gộp lớn hơn lợi ích thu được. Chạy song song thường chỉ có lợi khi tổng khối lượng tính toán đủ lớn và **không có I/O**. Một quy tắc ước lượng thô: số phần tử nhân với chi phí cho mỗi phần tử phải từ hàng trăm nghìn thao tác trở lên. Luôn đo trước khi quyết định.

**Muốn tách khỏi pool chung thì làm sao?**

- Bạn đổi được kích thước pool chung bằng thuộc tính hệ thống `java.util.concurrent.ForkJoinPool.common.parallelism`, nhưng thay đổi này ảnh hưởng **toàn bộ JVM**.
- Một cách hay gặp là gọi stream song song bên trong một `ForkJoinPool` riêng: `customPool.submit(() -> list.parallelStream()...).get()`. Cách này dựa vào hành vi của bản cài đặt, tài liệu API của Stream **không bảo đảm**.
- Khi cần cô lập một cách chắc chắn, nên dùng executor riêng với `CompletableFuture`.

### 3.3 Compiler kiểm tra `sealed` + `switch` thế nào

Với khai báo sau:

```text
sealed interface PaymentMethod permits Card, Wallet, Cod
```

compiler biết **chắc chắn** `PaymentMethod` chỉ có ba loại. Từ Java 21, `switch` theo kiểu (pattern matching) trên `PaymentMethod` phải xử lý **đủ** cả ba. Compiler kiểm tra như sau:

1. Liệt kê các kiểu được khai báo trong `permits`.
2. Xem mỗi kiểu đã có `case` bao được nó chưa.
3. Nếu thiếu thì báo **lỗi biên dịch**. Khi đã đủ thì không cần nhánh `default`.

Giờ giả sử đội thêm `Installment` vào `permits`. Mọi `switch` chưa xử lý `Installment` lập tức không biên dịch được. Lỗi "tính phí 0 đồng" ở mục 1.1 bị chặn ngay lúc build.

**Điều kiện:** `switch` không được có `default`. Nếu có `default`, mọi trường hợp mới đều lọt vào nhánh đó và compiler **không** còn báo thiếu nữa. Vì vậy với kiểu `sealed`, hãy tránh dùng `default`.

#### Ba chi tiết khác của pattern matching trong `switch`

**1. Giá trị `null`.** `switch` trên giá trị `null` ném `NullPointerException`, kể cả khi có `default`. Từ Java 21, muốn xử lý thì viết rõ `case null ->` (hoặc `case null, default ->`).

**2. Record pattern.** `case Cod(String address)` làm hai việc: kiểm tra giá trị có phải `Cod` không, rồi gọi method `address()` để lấy dữ liệu ra biến. Có thể lồng nhiều pattern vào nhau và thêm điều kiện bằng `when`. Record pattern **không khớp** khi bản thân giá trị là `null`.

**3. Trường hợp lúc chạy khác lúc biên dịch.** Giả sử `PaymentMethod` được thêm một loại mới và biên dịch lại, nhưng class chứa `switch` thì không được biên dịch lại (ví dụ còn một thư viện cũ trong classpath). Compiler đã sinh sẵn một nhánh ẩn: gặp loại lạ thì ném `MatchException`. Lỗi sẽ không âm thầm biến thành "phí 0 đồng".

### 3.4 Lambda được thực thi thế nào

Lambda **không** được biên dịch thành class ẩn danh như cách viết trước Java 8. Quá trình gồm hai phần:

1. **Lúc biên dịch**, compiler chuyển thân lambda thành một **method private** trong chính class chứa nó (tên kiểu `lambda$fee$0`). Tại chỗ viết lambda, nó đặt một lệnh `invokedynamic`.
2. **Lúc chạy**, ở lần đầu thực hiện lệnh đó, JVM dùng `LambdaMetafactory` để **sinh một class** implement interface tương ứng (`Function`, `Predicate`...). Class này gọi tới method private ở trên. Các lần sau dùng lại kết quả đã liên kết.

#### Lambda có tạo object mới không

| Loại lambda | Ví dụ | Trên HotSpot hiện nay |
|---|---|---|
| **Không bắt biến** | `o -> o.total() > 1_000_000` | Dùng lại một object, tạo trong vòng lặp không tốn thêm cấp phát |
| **Bắt biến** cục bộ | `o -> o.total() > threshold` | Mỗi lần biểu thức được tính thì tạo một object mới, mang theo bản sao giá trị của biến (JIT có thể tối ưu bỏ việc cấp phát) |

Vì lambda chỉ giữ **bản sao** giá trị, Java yêu cầu biến bị bắt phải là **effectively final**, tức không bị gán lại. Nếu cho gán lại, lambda và code bên ngoài sẽ thấy hai giá trị khác nhau.

#### Hai hệ quả khác

- Lần chạy đầu của mỗi lambda tốn thêm thời gian sinh class. Với ứng dụng dùng rất nhiều lambda, đây là một phần nhỏ của thời gian khởi động.
- Stack trace của lỗi bên trong lambda có dòng dạng `lambda$...$0`, kèm số dòng trong mã nguồn để bạn lần ra đúng chỗ.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây viết lại service thanh toán và báo cáo doanh thu của ShopNow trên Java 21.

### 4.1 Mô hình hoá hình thức thanh toán

Đoạn code này khai báo tập đóng các hình thức thanh toán. Để ý mỗi biến thể là một `record` và `permits` liệt kê đủ ba loại.

```java
public sealed interface PaymentMethod permits Card, Wallet, Cod {}

public record Card(String brand, String last4) implements PaymentMethod {}
public record Wallet(String provider, String phone) implements PaymentMethod {}
public record Cod(String address) implements PaymentMethod {}
```

Mỗi dòng `record` tự có constructor, method đọc dữ liệu (`brand()`, `last4()`), `equals`, `hashCode` và `toString`. Nếu các kiểu con được khai báo trong **cùng file** với interface, bạn có thể bỏ phần `permits`, compiler sẽ tự suy ra danh sách.

### 4.2 Tính phí bằng switch expression và pattern matching

Đây là lời giải cho lỗi "phí 0 đồng". Phiên bản cũ dùng một chuỗi `if-instanceof`, và compiler không thể biết bạn đã xử lý đủ trường hợp hay chưa. Hãy nhìn dòng cuối cùng:

```java
long fee(PaymentMethod p, long amount) {
    if (p instanceof Card) {
        Card c = (Card) p;
        return c.brand().equals("AMEX") ? amount * 3 / 100 : amount * 2 / 100;
    } else if (p instanceof Wallet) {
        return 1_000;
    }
    return 0;   // COD và mọi loại mới đều rơi vào đây
}
```

Phiên bản Java 21: mỗi `case` vừa kiểm tra kiểu vừa tách dữ liệu, và có thể thêm điều kiện bằng `when`.

```java
long fee(PaymentMethod p, long amount) {
    return switch (p) {
        case Card c when c.brand().equals("AMEX") -> amount * 3 / 100;
        case Card c                               -> amount * 2 / 100;
        case Wallet w                             -> 1_000;
        case Cod(String address)                  -> address.startsWith("Hà Nội") ? 15_000 : 25_000;
    };   // không có default: thiếu case là lỗi biên dịch
}
```

So với phiên bản cũ, có ba điểm khác:

- **Không cần ép kiểu.** `case Card c` vừa kiểm tra kiểu vừa tạo sẵn biến `c` đúng kiểu.
- **Record pattern** (Java 21): dòng `case Cod(String address)` lấy luôn thành phần `address` ra biến, bạn không phải tự gọi method đọc.
- **Không có `default`**, nên khi thêm hình thức thanh toán mới, hàm này không biên dịch được cho tới khi bạn xử lý nó.

Thứ tự các `case` rất quan trọng: nhánh có điều kiện `Card c when ...` phải đứng **trước** nhánh `Card c`. Nếu đảo lại, compiler báo nhánh phía sau không bao giờ chạy tới.

### 4.3 Báo cáo doanh thu theo danh mục bằng Stream

Yêu cầu: tính tổng doanh thu theo từng danh mục, chỉ tính các đơn đã thanh toán hôm nay, rồi sắp từ cao xuống thấp. Đoạn code dùng `groupingBy` (gom theo khoá) kèm `summingLong` (cộng dồn trong mỗi nhóm):

```java
record OrderLine(String category, long amount) {}

Map<String, Long> revenueByCategory = orders.stream()
        .filter(o -> o.status() == OrderStatus.PAID)
        .filter(o -> o.paidAt().toLocalDate().equals(today))
        .flatMap(o -> o.lines().stream())                 // mỗi đơn -> nhiều dòng
        .collect(Collectors.groupingBy(
                OrderLine::category,
                Collectors.summingLong(OrderLine::amount)));

List<Map.Entry<String, Long>> top = revenueByCategory.entrySet().stream()
        .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
        .toList();                                         // Java 16+, list không sửa được
```

So với ba vòng `for` lồng nhau, ở đây mỗi dòng làm đúng một việc:

| Dòng | Việc làm |
|---|---|
| Hai lệnh `filter` | Chỉ giữ đơn đã thanh toán, trong hôm nay |
| `flatMap` | Trải phẳng: từ một stream các đơn thành một stream các dòng hàng |
| `groupingBy` | Gom các dòng hàng theo danh mục |
| `summingLong` | Cộng số tiền trong mỗi nhóm |

Phần thứ hai sắp các cặp (danh mục, tổng tiền) theo tổng tiền giảm dần. `Stream.toList()` (Java 16) trả về một list **không sửa được**. Nếu còn cần sửa, dùng `collect(Collectors.toCollection(ArrayList::new))`.

### 4.4 Vài tính năng nhỏ dùng hằng ngày

Đoạn code dưới đây gom các tính năng nhỏ nhưng hay gặp: `var`, text block và sequenced collection.

```java
var pending = new ArrayList<Order>();            // Java 10: suy kiểu từ vế phải

String sql = """
        SELECT id, total
        FROM orders
        WHERE status = 'PAID' AND paid_at >= ?
        """;                                     // Java 15: text block

Order newest = pending.getLast();                // Java 21: SequencedCollection
List<Order> reversed = pending.reversed();       // view đảo ngược, không chép
```

Ba điểm khi dùng:

- **`var`** chỉ dùng được cho biến cục bộ. Nên dùng khi vế phải cho thấy rõ kiểu. Tránh viết `var result = service.process()` vì người đọc không đoán được kiểu.
- **Text block** giữ nguyên các dòng, nên câu SQL dễ đọc hơn nhiều so với ghép chuỗi.
- **`getLast()` và `reversed()`** thuộc nhóm sequenced collection. Đoạn code trên chỉ để minh hoạ: trên một list rỗng như `pending` vừa tạo, `getLast()` ném `NoSuchElementException`. Và phần tử cuối chỉ là "đơn mới nhất" khi bạn thêm đơn theo đúng thứ tự thời gian.

### 4.5 `Optional` đúng chỗ

`Optional` (Java 8) dành cho **kiểu trả về** của method có thể không có kết quả, để nơi gọi buộc phải nghĩ tới trường hợp vắng mặt:

```java
public Optional<Voucher> findActive(String code) { ... }

long discount = vouchers.findActive(code)
        .filter(v -> v.minOrderVnd() <= order.totalVnd())   // không đủ điều kiện thì coi như không có
        .map(v -> v.discountFor(order))
        .orElse(0L);

Voucher v = vouchers.findActive(code)
        .orElseThrow(() -> new VoucherNotFoundException(code));   // vắng mặt là lỗi nghiệp vụ
```

Bốn quy tắc khi dùng:

**1. Phân biệt `orElse` và `orElseGet`.** Biểu thức trong `orElse(x)` **luôn được tính**, kể cả khi `Optional` đã có giá trị. `orElseGet(() -> x)` chỉ tính khi cần. Vì vậy `orElse(loadDefaultFromDb())` gọi database ở **mọi lần** chạy.

**2. Không dùng `Optional` làm field, tham số hay phần tử của collection.** Nó không implement `Serializable`, tốn thêm một object cho mỗi giá trị, và tham số kiểu `Optional` buộc nơi gọi phải bọc giá trị một cách vô ích. Với field có thể vắng giá trị, cứ lưu `null` bên trong class và trả `Optional` từ getter.

**3. Không gọi `get()` khi chưa kiểm tra.** Khi không có giá trị, `get()` ném exception, nên dùng kiểu này chẳng an toàn hơn dùng `null`. Nếu "không có" là lỗi, viết `orElseThrow()` (bản không tham số có từ Java 10) để ý định rõ ràng.

**4. `Optional<List<Order>>` hầu như luôn là thiết kế sai.** Hãy trả về danh sách rỗng.

### 4.6 Nhiều kết quả trong một lần duyệt với `teeing`

Báo cáo cần cả **số đơn** lẫn **tổng tiền** của các đơn đã thanh toán, để tính giá trị trung bình mỗi đơn. Nếu viết hai stream riêng, danh sách bị duyệt hai lần. `Collectors.teeing` (Java 12) đưa mỗi phần tử vào **hai collector cùng lúc**, rồi dùng một hàm gộp hai kết quả lại. Trong code dưới đây, hàm gộp là constructor của `PaidSummary`:

```java
record PaidSummary(long count, long totalVnd) {
    long averageVnd() { return count == 0 ? 0 : totalVnd / count; }
}

PaidSummary summary = orders.stream()
        .filter(o -> o.status() == OrderStatus.PAID)
        .collect(Collectors.teeing(
                Collectors.counting(),
                Collectors.summingLong(Order::total),
                PaidSummary::new));
```

Nếu chỉ cần số đếm, tổng, giá trị nhỏ nhất, lớn nhất và trung bình, có cách đơn giản hơn: `mapToLong(Order::total).summaryStatistics()` trả về cả năm giá trị sau một lần duyệt. `teeing` dành cho những cặp kết quả bất kỳ, ví dụ tổng tiền đi cùng danh sách mã đơn bị lỗi.

### 4.7 Gửi dữ liệu theo lô bằng Stream Gatherers

Một job đồng bộ đơn hàng sang hệ thống kế toán phải gửi theo **lô** 100 đơn mỗi request. Trước Java 24, muốn chia lô trong Stream phải tự viết collector, hoặc quay lại vòng `for` với chỉ số. Java 24 có thêm **Stream Gatherers** (JEP 485): cho phép tự định nghĩa bước trung gian có trạng thái, đồng thời có sẵn vài gatherer thông dụng:

```java
orders.stream()
      .filter(o -> o.status() == OrderStatus.PAID)
      .gather(Gatherers.windowFixed(100))            // Stream<List<Order>>, mỗi list tối đa 100 đơn
      .forEach(batch -> accountingClient.send(batch));
```

Ba điều cần biết:

**1. Lô cuối có thể ít hơn 100 phần tử.** Hệ thống nhận phải chấp nhận được điều đó.

**2. Các gatherer có sẵn khác:**

| Gatherer | Làm gì |
|---|---|
| `windowSliding(n)` | Cửa sổ trượt, ví dụ trung bình doanh thu của 7 ngày liên tiếp |
| `fold` | Gộp cả stream thành một giá trị |
| `scan` | Cho ra từng kết quả luỹ kế, ví dụ tổng cộng dồn |
| `mapConcurrent(n, fn)` | Chạy hàm đồng thời, tối đa `n` việc cùng lúc, trên virtual thread, giữ nguyên thứ tự kết quả |

**3. Nếu dự án còn dùng Java 21**, có thể chia lô theo chỉ số: `IntStream.range(0, (list.size() + 99) / 100).mapToObj(i -> list.subList(i * 100, Math.min(list.size(), (i + 1) * 100)))`. `subList` chỉ là một **view** (khung nhìn) vào list gốc, không chép dữ liệu, nên đừng sửa list gốc khi đang dùng các lô.

Kiểm chứng: test với 250 đơn phải gửi đúng 3 lô có kích thước 100, 100, 50, và tổng số đơn gửi đi bằng số đơn đầu vào.

## 5. Bẫy thường gặp và sự cố

Các bẫy này phổ biến vì code trông "hiện đại và gọn" nên dễ qua review.

### 5.1 `parallelStream()` gọi I/O

- **Triệu chứng:** đội đổi `stream()` thành `parallelStream()` để gọi API tồn kho cho từng sản phẩm. Sau đó, các việc bất đồng bộ khác trong service (gửi email, cập nhật cache) chậm hẳn đi.
- **Nguyên nhân:** mọi parallel stream dùng chung `ForkJoinPool.commonPool()`, vốn chỉ có (số CPU − 1) thread. Khi các thread này bị giữ để chờ HTTP, mọi việc khác cần common pool phải xếp hàng.
- **Cách phát hiện:** trong thread dump, các thread `ForkJoinPool.commonPool-worker-*` đều đang chờ đọc socket.
- **Cách sửa:** chỉ dùng parallel stream cho việc **tốn CPU**, trên tập dữ liệu **lớn**, và **không sửa trạng thái dùng chung**. Với I/O, dùng virtual thread hoặc một executor riêng có giới hạn.

:::pitfall Sửa biến chung trong Stream
Với `result` là một `ArrayList`, câu lệnh `list.parallelStream().forEach(x -> result.add(x))` có thể làm mất phần tử, hoặc thỉnh thoảng ném `ArrayIndexOutOfBoundsException`, vì nhiều thread cùng ghi vào một list không thread-safe.

Hãy để Stream tự gom kết quả bằng `collect` hoặc `toList()`, đừng sửa collection nằm bên ngoài.
:::

### 5.2 Gọi terminal operation hai lần

- **Triệu chứng:** `IllegalStateException: stream has already been operated upon or closed`.
- **Nguyên nhân:** cất một `Stream` vào biến rồi dùng nó hai lần.
- **Cách phát hiện:** tìm các biến hoặc field kiểu `Stream` được dùng ở nhiều hơn một chỗ.
- **Cách sửa:** lưu **nguồn dữ liệu** (collection), hoặc một `Supplier<Stream<T>>` để mỗi lần cần thì tạo Stream mới.

### 5.3 `record` làm JPA entity

- **Triệu chứng:** Hibernate báo không tạo được instance, hoặc không theo dõi được thay đổi của entity (dirty checking).
- **Nguyên nhân:** entity cần constructor không tham số và field gán lại được. `record` có field `final` và không có sẵn constructor rỗng.
- **Cách phát hiện:** tìm các `record` có annotation `@Entity`.
- **Cách sửa:** dùng `record` cho DTO và projection (Spring Data cho phép query trả về `record`); entity vẫn là class thường.

### 5.4 `default` che mất lợi ích của `sealed`

- **Triệu chứng:** thêm một trường hợp mới, build vẫn thành công, nhưng trường hợp đó bị xử lý theo nhánh mặc định và cho kết quả sai.
- **Nguyên nhân:** `switch` có nhánh `default`, nên compiler không còn kiểm tra đã xử lý đủ chưa.
- **Cách phát hiện:** khi review, tìm nhánh `default` trong các `switch` trên kiểu `sealed` hoặc enum.
- **Cách sửa:** bỏ `default` khi `switch` trên kiểu `sealed`, để compiler làm việc kiểm tra.

## 6. Trade-off, so sánh và khi nào không dùng

Không phải đoạn code nào cũng nên viết lại bằng Stream hay `record`. Bảng dưới giúp bạn chọn.

| Tình huống | Nên dùng | Lý do |
|---|---|---|
| Lọc/map/nhóm đơn giản | Stream | Ý định rõ |
| Vòng lặp có nhiều `break`/`continue`, cập nhật nhiều biến | Vòng `for` | Stream sẽ rối hơn |
| Hot path cực nhạy hiệu năng, mảng nguyên thuỷ | Vòng `for` hoặc `IntStream` | Tránh boxing và overhead lambda |
| CPU-bound trên ≥ hàng chục nghìn phần tử, không trạng thái chung | `parallelStream()` (sau khi đo) | Tận dụng nhiều core |
| I/O song song | Virtual thread / executor riêng | Không chặn common pool |
| DTO, event, value object | `record` | Ngắn, đúng hợp đồng |
| JPA entity | Class thường | Hibernate cần field mutable |
| Tập biến thể đóng, biết trước | `sealed` + `switch` | Compiler kiểm tra đủ |
| Plugin, biến thể do bên ngoài thêm vào | Interface thường + đa hình | `sealed` không cho mở rộng |

## 7. Vận hành production

Trừ parallel stream, các tính năng trong bài hiếm khi tự gây sự cố vận hành. Có ba dấu hiệu đáng để ý:

| Bạn thấy | Có thể do | Hướng xử lý |
|---|---|---|
| Thread dump có nhiều `ForkJoinPool.commonPool-worker` đang chờ I/O | Parallel stream, hoặc `CompletableFuture` không truyền executor | Chuyển I/O sang executor riêng (xem bài Concurrency toolkit) |
| Profile CPU thấy nhiều thời gian trong `Integer.valueOf`, `Long.valueOf` | Boxing trong Stream xử lý dữ liệu lớn | Dùng `mapToLong`, `LongStream` |
| Lỗi sau khi nâng lên Java 21 | Một số thư viện thao tác bytecode (Lombok, Mockito, ByteBuddy) còn ở bản cũ | Nâng phiên bản thư viện, chạy lại toàn bộ test |

## 8. Góc phỏng vấn

Người phỏng vấn thường hỏi cơ chế lazy của Stream và giá trị thực của `sealed`, để phân biệt người chỉ biết cú pháp với người hiểu mục đích.

:::interview "Stream lazy nghĩa là gì? Khi nào dùng parallelStream?"
**Trả lời theo ba ý:**

1. Intermediate operation chỉ dựng pipeline; terminal operation mới làm nó chạy.
2. Dữ liệu đi theo chiều dọc từng phần tử, nên `limit`, `findFirst` có thể dừng sớm.
3. `parallelStream` dùng chung `ForkJoinPool.commonPool()`; chỉ hợp việc tốn CPU, dữ liệu lớn, không sửa trạng thái chung, và phải đo trước.

**Câu trả lời bị trừ điểm:** nói "chạy song song luôn nhanh hơn", hoặc dùng parallel stream để gọi API.
:::

:::interview "Sealed class giải quyết vấn đề gì?"
**Ý chính:** nó mô tả một tập trường hợp cố định. Kết hợp với pattern matching cho `switch`, compiler báo lỗi khi bạn thêm trường hợp mới mà quên xử lý.

**So với enum:** enum là một tập **giá trị** cố định; sealed là một tập **kiểu** cố định, mỗi kiểu có thể mang dữ liệu khác nhau.

**Điểm cộng:** giải thích vì sao nên tránh `default` trong `switch` trên kiểu sealed.
:::

## Key takeaways

- Stream lazy: không có terminal operation thì không chạy; phần tử đi dọc pipeline nên `limit`, `findFirst` dừng sớm.
- `parallelStream()` dùng common pool chung; chỉ cho CPU-bound, dữ liệu lớn, không trạng thái chung, sau khi đo.
- `record` thay class chỉ chứa dữ liệu, nhưng không dùng làm JPA entity.
- `sealed` + pattern matching cho `switch` (Java 21) để compiler báo thiếu trường hợp; tránh `default`.
- Dùng Stream khi làm rõ ý định; logic nhiều nhánh và trạng thái thì vòng `for` vẫn tốt hơn.
