---
id: art-java-modern-features
slug: java-modern-features
title: "Java hiện đại 17→21: record, sealed, pattern matching và Stream API"
summary: "Những tính năng Java 8–21 thay đổi cách viết code backend: Stream API, record, sealed class, switch expression và pattern matching, kèm khi nào dùng và các bẫy hiệu năng."
topic: java
subtopic: "Java 17/21"
level: intermediate
readTimeMin: 23
tags: [java17, java21, record, sealed, pattern-matching, stream, switch]
updatedAt: 2026-11-12
relatedQuestions: [q-java-15, q-java-16]
relatedArticles: [java-core-essentials, java-concurrency-toolkit]
---

Code Java viết năm 2026 trông rất khác code Java 8: ít class rỗng chỉ để chứa dữ liệu, ít chuỗi `if-instanceof-cast`, ít vòng `for` lồng nhau. Phỏng vấn hiện nay thường hỏi bạn có biết các tính năng này **giải quyết vấn đề gì**, chứ không chỉ cú pháp, vì người dùng chúng sai (ví dụ `parallelStream()` bừa bãi) vẫn gây sự cố thật.

## 1. Tổng quan: Java hiện đại là gì và tại sao cần

Mục này giải thích vì sao các tính năng mới ra đời, và chúng thay thế cách viết cũ nào.

### 1.1 Vấn đề cần giải quyết

Service thanh toán của **ShopNow** hỗ trợ ba hình thức: thẻ, ví điện tử, thanh toán khi nhận hàng (COD). Code tính phí giao dịch viết theo kiểu Java 8:

- Mỗi hình thức là một class với constructor, getter, `equals`, `hashCode`, `toString`: khoảng 60 dòng cho 3 field.
- Hàm tính phí là chuỗi `if (p instanceof Card) { Card c = (Card) p; ... } else if ...`. Khi đội thêm hình thức thứ tư (trả góp), **không có gì nhắc** phải sửa hàm tính phí. Kết quả: đơn trả góp bị tính phí 0 đồng trong hai tuần.
- Báo cáo doanh thu theo danh mục dùng ba vòng `for` lồng nhau và một `HashMap` tạm, khó đọc và dễ sai.

Vấn đề không phải Java 8 "sai", mà là ngôn ngữ thiếu cách diễn đạt **"đây chỉ là dữ liệu"** và **"đây là danh sách đóng các trường hợp"**, khiến lập trình viên phải viết nhiều và compiler không giúp được gì.

### 1.2 Java hiện đại là gì

**Java hiện đại** ở đây là nhóm tính năng từ Java 8 tới Java 21 (bản LTS) giúp viết code **ngắn hơn, nói rõ ý định hơn và để compiler kiểm tra nhiều hơn**. Chúng chia thành hai nhóm:

- **Xử lý tập dữ liệu khai báo** (Java 8): lambda, Stream API, `Optional`.
- **Mô hình hoá dữ liệu** (Java 14–21): `record`, `sealed`, switch expression, pattern matching.

Hình dung như chuyển từ việc viết tay hướng dẫn "đi thẳng 200 m, rẽ trái, đi tiếp..." (vòng `for`) sang việc nói "đưa tôi tới ga" (Stream): bạn mô tả **cái muốn có**, thư viện lo **cách làm**. Phép so sánh dừng ở chỗ: Stream không tự động nhanh hơn vòng `for`, nó chỉ dễ đọc hơn.

Mốc phiên bản cần nhớ:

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

- **DTO, value object, event**: một dòng `record` thay cho class 60 dòng.
- **Mô hình hoá trạng thái/biến thể đóng**: hình thức thanh toán, trạng thái đơn hàng, kết quả gọi API (thành công / lỗi).
- **Xử lý nghiệp vụ trên tập dữ liệu**: lọc, nhóm, tổng hợp đơn hàng, giỏ hàng.
- **Thay chuỗi `if-instanceof`** bằng `switch` mà compiler kiểm tra đủ trường hợp.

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

**Mô hình tư duy:** Stream là một **dây chuyền**: nguồn (collection) → các trạm biến đổi (intermediate) → trạm đóng gói (terminal). Dây chuyền chỉ chạy khi có trạm đóng gói. `sealed` + `record` + `switch` là bộ ba **mô hình hoá dữ liệu**: `record` nói "dữ liệu gồm gì", `sealed` nói "chỉ có những loại này", `switch` xử lý từng loại và compiler canh cho đủ.

## 3. Cơ chế hoạt động

Phần này giải thích hai cơ chế mà bạn cần hiểu để không dùng sai: Stream chạy từng phần tử theo chiều dọc, và compiler kiểm tra `switch` trên kiểu `sealed`.

### 3.1 Stream chạy theo chiều dọc, không theo từng bước

Xét pipeline: lấy 2 đơn đầu tiên có giá trị trên 1 triệu đồng, trả về mã đơn.

```text
orders.stream()
      .filter(o -> o.total() > 1_000_000)
      .map(Order::id)
      .limit(2)
      .toList();
```

Nhiều người nghĩ Stream lọc **toàn bộ** danh sách, rồi map **toàn bộ**, rồi cắt 2. Thực tế, các bước được **ghép** thành một chuỗi và từng phần tử đi hết chuỗi trước khi phần tử tiếp theo bắt đầu:

1. `toList()` (terminal) được gọi, pipeline bắt đầu kéo dữ liệu.
2. Đơn #1 (500.000 đ) vào `filter`: bị loại.
3. Đơn #2 (2 triệu) qua `filter`, qua `map` thành `"ORD-2"`, qua `limit` (đếm 1).
4. Đơn #3 (1,5 triệu) qua hết, `limit` đếm 2 và báo **dừng**.
5. Đơn #4 trở đi **không bao giờ được xử lý**.

```text
           filter      map        limit(2)
Đơn #1 --> loại
Đơn #2 --> giữ  -->  "ORD-2" -->  1
Đơn #3 --> giữ  -->  "ORD-3" -->  2  -> STOP
Đơn #4..n: không chạy
```

Hai hệ quả:

- Không có terminal operation thì **không có gì chạy**, kể cả `peek` để debug.
- Một số bước là **stateful** (`sorted`, `distinct`): chúng phải gom hết phần tử trước khi đi tiếp. Đặt `sorted` trước `limit` nghĩa là sắp xếp toàn bộ danh sách.

Stream chỉ dùng **một lần**: gọi terminal operation lần hai trên cùng Stream ném `IllegalStateException`.

**Bên dưới một Stream.** Nguồn dữ liệu được bọc trong một **`Spliterator`**: đối tượng biết duyệt từng phần tử và tự chia đôi khi chạy song song. Spliterator mang các **đặc tính** như `SIZED` (biết trước số phần tử), `ORDERED` (có thứ tự), `DISTINCT`, `SORTED`. Mỗi bước trung gian có thể giữ hoặc xoá các đặc tính này (`filter` xoá `SIZED` vì không biết còn bao nhiêu phần tử), và thư viện dùng chúng để bỏ bớt việc:

- `sorted()` trên nguồn đã `SORTED` theo cùng thứ tự thì không sắp lại.
- `distinct()` trên `Set` là không làm gì.
- Từ Java 9, `count()` trên pipeline mà kích thước tính được trực tiếp từ nguồn (`list.stream().map(...).count()`) có thể **không chạy** pipeline: các hàm trong `map` hay `peek` không được gọi. Đặt logic có tác dụng phụ trong `peek` hoặc `map` rồi gọi `count()` để "kích hoạt" là cách dùng sai.

Có ba loại stream cho kiểu nguyên thuỷ: `IntStream`, `LongStream`, `DoubleStream`. `mapToLong(Order::total).sum()` cộng trực tiếp trên `long`, không tạo object `Long` cho mỗi phần tử như `map(Order::total).reduce(0L, Long::sum)`.

### 3.2 Parallel stream chạy ở đâu

`parallelStream()` chia dữ liệu thành nhiều phần và xử lý trên **`ForkJoinPool.commonPool()`**, pool dùng chung cho cả JVM, có số thread mặc định bằng số CPU trừ 1. Mọi `parallelStream()` và `CompletableFuture.supplyAsync()` không chỉ định executor trong ứng dụng đều chen nhau trên pool này. Đó là gốc của bẫy ở mục 5.1.

Các bước của một lần chạy song song (rút gọn):

1. **Chia:** Spliterator của nguồn được gọi `trySplit()` lặp lại, tách dữ liệu thành nhiều mảnh. `ArrayList` và mảng chia đôi rất rẻ và đều (biết chỉ số giữa). `LinkedList`, `Stream.iterate`, dữ liệu đọc từ file theo dòng chia kém: phải duyệt mới biết điểm chia, hoặc chia thành mảnh lệch nhau.
2. **Xử lý:** mỗi mảnh chạy pipeline trên một thread của pool, theo đúng mô hình "chiều dọc" ở mục 3.1.
3. **Gộp:** kết quả từng phần được gộp lại theo cây phân chia; với `collect`, mỗi mảnh có container riêng rồi được trộn bằng hàm combiner.

Hệ quả thực tế:

- **Giữ thứ tự có giá.** `findFirst`, `limit`, `forEachOrdered`, `toList` trên nguồn có thứ tự buộc các mảnh phối hợp để trả đúng thứ tự gốc. Không cần thứ tự thì dùng `findAny`, `unordered()`.
- **Việc nhỏ không đáng chia.** Với vài nghìn phần tử và thao tác rẻ, chi phí chia và gộp lớn hơn lợi ích; song song thường chỉ có lợi khi tổng khối lượng tính toán đủ lớn (quy tắc thô: số phần tử nhân chi phí mỗi phần tử ở mức hàng trăm nghìn thao tác trở lên) và **không có I/O**.
- **Kích thước pool chung** đổi được bằng thuộc tính hệ thống `java.util.concurrent.ForkJoinPool.common.parallelism`, nhưng nó ảnh hưởng toàn bộ JVM. Muốn cô lập, chạy stream song song bên trong một `ForkJoinPool` riêng (`customPool.submit(() -> list.parallelStream()...).get()`) hoặc tốt hơn là dùng executor riêng với `CompletableFuture`.

### 3.3 Compiler kiểm tra `sealed` + `switch` thế nào

Khi khai báo:

```text
sealed interface PaymentMethod permits Card, Wallet, Cod
```

compiler biết **chắc chắn** chỉ có ba loại `PaymentMethod`. Từ Java 21, `switch` theo kiểu (pattern matching) trên `PaymentMethod` phải phủ đủ cả ba:

1. Compiler liệt kê các class được `permits`.
2. Kiểm tra mỗi class có ít nhất một `case` khớp.
3. Thiếu thì **lỗi biên dịch**, không cần nhánh `default`.

Khi đội thêm `Installment` vào danh sách `permits`, mọi `switch` chưa xử lý `Installment` lập tức không biên dịch được. Lỗi tính phí 0 đồng ở mục 1.1 bị chặn từ lúc build. Lưu ý: nếu bạn thêm `default`, compiler **không** còn báo thiếu nữa, nên với kiểu `sealed` hãy tránh `default`.

Ba chi tiết khác của pattern matching trong `switch`:

1. **`null`**: `switch` trên giá trị `null` ném `NullPointerException`, kể cả khi có `default`. Từ Java 21 có thể viết `case null ->` (hoặc `case null, default ->`) để xử lý tường minh.
2. **Record pattern gọi accessor**: `case Cod(String address)` kiểm tra kiểu `Cod` rồi gọi `address()` để lấy giá trị; pattern lồng nhau được (`case Card(var brand, var last4) when ...`). Record pattern **không khớp** khi chính record là `null`.
3. **Kiểm tra đủ trường hợp lúc biên dịch không đủ cho lúc chạy**: nếu `PaymentMethod` được biên dịch lại với thêm một loại mới nhưng class chứa `switch` không được biên dịch lại (thư viện cũ trong classpath), compiler đã sinh sẵn một nhánh ẩn ném `MatchException` khi gặp loại lạ. Lỗi không bao giờ âm thầm thành "0 đồng".

### 3.4 Lambda được thực thi thế nào

Lambda **không** được biên dịch thành một lớp ẩn danh như trước Java 8. Compiler làm hai việc:

1. Chuyển thân lambda thành một **method private** trong chính class chứa nó (`lambda$fee$0`).
2. Tại chỗ tạo lambda, sinh lệnh `invokedynamic`. Lần đầu lệnh này chạy, JVM gọi `LambdaMetafactory` để **sinh một class** cài interface hàm (`Function`, `Predicate`...) gọi tới method private trên; các lần sau dùng lại kết quả đã liên kết.

Hệ quả:

- Lambda **không bắt biến** nào (`o -> o.total() > 1_000_000`) được dùng chung một object duy nhất; tạo lambda trong vòng lặp không tốn cấp phát.
- Lambda **bắt biến** cục bộ (`o -> o.total() > threshold`) tạo một object mới mỗi lần biểu thức lambda được đánh giá, mang theo bản sao giá trị của biến. Vì chỉ là bản sao, Java yêu cầu biến đó **effectively final** (không bị gán lại): nếu cho phép gán lại, lambda và code bên ngoài sẽ thấy hai giá trị khác nhau.
- Lần chạy đầu của mỗi lambda tốn thêm thời gian sinh class; đây là một phần nhỏ của thời gian khởi động ứng dụng dùng nhiều lambda.
- Stack trace của lỗi bên trong lambda chứa các dòng `lambda$...$0`, kèm số dòng mã nguồn thật để lần ngược.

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

Ba `record` này tự có constructor, accessor (`brand()`, `last4()`), `equals`, `hashCode`, `toString`. Khi các class cùng file với interface, có thể bỏ `permits` và compiler tự suy ra.

### 4.2 Tính phí bằng switch expression và pattern matching

Phiên bản cũ dùng chuỗi `if-instanceof` và không được compiler kiểm tra:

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

Dòng `case Cod(String address)` là **record pattern** (Java 21): tách luôn component `address` mà không cần gọi accessor. Thứ tự `case` quan trọng: `Card c when ...` phải đứng trước `Card c`, nếu ngược lại compiler báo nhánh không bao giờ tới được.

### 4.3 Báo cáo doanh thu theo danh mục bằng Stream

Yêu cầu: tổng doanh thu theo danh mục của các đơn đã thanh toán hôm nay, sắp giảm dần. Đoạn code dưới đây dùng `groupingBy` với collector con `summingLong`:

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

So với ba vòng `for` lồng nhau, mỗi dòng nói đúng một ý: lọc, trải phẳng, nhóm, cộng. `Stream.toList()` (Java 16) trả list **không sửa được**; nếu cần sửa tiếp, dùng `collect(Collectors.toCollection(ArrayList::new))`.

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

`var` chỉ dùng cho biến cục bộ có vế phải rõ kiểu; tránh `var result = service.process()` khi người đọc không đoán được kiểu.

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

Các quy tắc dùng:

1. **`orElse(x)` luôn đánh giá `x`**, kể cả khi đã có giá trị; `orElseGet(() -> x)` chỉ đánh giá khi cần. `orElse(loadDefaultFromDb())` gọi database ở mọi lần.
2. **Không dùng `Optional` làm field, tham số hay phần tử collection**: nó không `Serializable`, thêm một object cho mỗi giá trị, và tham số `Optional` buộc người gọi bọc giá trị vô ích. Field có thể vắng thì để `null` bên trong class và trả `Optional` ở getter.
3. **Không gọi `get()` mà không kiểm tra**: tương đương với dereference `null`. `orElseThrow()` không tham số (Java 10) nói rõ ý định hơn.
4. `Optional<List<Order>>` gần như luôn sai: dùng danh sách rỗng.

### 4.6 Nhiều kết quả trong một lần duyệt với `teeing`

Báo cáo cần cả **số đơn** và **tổng tiền** của các đơn đã thanh toán, để tính giá trị trung bình mỗi đơn. Hai stream riêng duyệt danh sách hai lần. `Collectors.teeing` (Java 12) đưa mỗi phần tử vào hai collector cùng lúc rồi gộp kết quả:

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

Với trường hợp chỉ cần số đếm, tổng, nhỏ nhất, lớn nhất và trung bình, `mapToLong(Order::total).summaryStatistics()` trả về đủ năm giá trị trong một lần duyệt; `teeing` dành cho tổ hợp tuỳ ý (ví dụ tổng tiền và danh sách mã đơn lỗi).

### 4.7 Gửi dữ liệu theo lô bằng Stream Gatherers

Job đồng bộ đơn hàng sang hệ thống kế toán phải gửi theo lô 100 đơn mỗi request. Trước Java 24, chia lô trong Stream cần tự viết collector hoặc quay về vòng `for` với chỉ số. Java 24 thêm **Stream Gatherers** (JEP 485), các bước trung gian tuỳ biến có trạng thái, kèm một số gatherer dựng sẵn:

```java
orders.stream()
      .filter(o -> o.status() == OrderStatus.PAID)
      .gather(Gatherers.windowFixed(100))            // Stream<List<Order>>, mỗi list tối đa 100 đơn
      .forEach(batch -> accountingClient.send(batch));
```

Các điểm cần biết:

1. **Lô cuối có thể ít hơn 100 phần tử**; phía nhận phải chấp nhận.
2. Các gatherer dựng sẵn khác: `windowSliding(n)` (cửa sổ trượt, ví dụ trung bình động doanh thu 7 ngày), `fold`, `scan` (tổng luỹ kế), `mapConcurrent(n, fn)` (gọi hàm đồng thời tối đa n việc một lúc, chạy trên virtual thread, giữ thứ tự kết quả).
3. Dự án còn ở Java 21 thì chia lô bằng chỉ số: `IntStream.range(0, (list.size() + 99) / 100).mapToObj(i -> list.subList(i * 100, Math.min(list.size(), (i + 1) * 100)))`. `subList` là một **view** của list gốc, không chép; đừng sửa list gốc trong lúc dùng các lô.

Kiểm chứng: test với 250 đơn phải gửi đúng 3 lô có kích thước 100, 100, 50, và tổng số đơn gửi đi bằng số đơn đầu vào.

## 5. Bẫy thường gặp và sự cố

Các bẫy này phổ biến vì code trông "hiện đại và gọn" nên dễ qua review.

### 5.1 `parallelStream()` gọi I/O

- **Triệu chứng:** sau khi đổi `stream()` thành `parallelStream()` để gọi API tồn kho cho từng sản phẩm, toàn bộ các tác vụ async khác trong service (gửi email, cập nhật cache) chậm hẳn.
- **Nguyên nhân:** mọi parallel stream dùng chung `ForkJoinPool.commonPool()`, chỉ có (số CPU − 1) thread. Các thread này bị giữ chờ HTTP, nên mọi thứ khác dùng common pool phải xếp hàng.
- **Cách phát hiện:** thread dump thấy các thread `ForkJoinPool.commonPool-worker-*` đều ở trạng thái chờ socket.
- **Cách sửa:** parallel stream chỉ dành cho tác vụ **CPU-bound** trên tập dữ liệu **lớn** (hàng chục nghìn phần tử trở lên) và **không có trạng thái chung**. Với I/O, dùng virtual thread hoặc executor riêng có giới hạn.

:::pitfall Sửa biến chung trong Stream
`list.parallelStream().forEach(x -> result.add(x))` với `result` là `ArrayList` gây mất phần tử hoặc `ArrayIndexOutOfBoundsException` ngẫu nhiên. Luôn để Stream tự gom kết quả bằng `collect` hoặc `toList()`, không sửa collection bên ngoài.
:::

### 5.2 Gọi terminal operation hai lần

- **Triệu chứng:** `IllegalStateException: stream has already been operated upon or closed`.
- **Nguyên nhân:** lưu `Stream` vào biến rồi dùng lại.
- **Cách sửa:** lưu **nguồn** (collection) hoặc một `Supplier<Stream<T>>`, không lưu Stream.

### 5.3 `record` làm JPA entity

- **Triệu chứng:** Hibernate báo không tạo được instance, hoặc dirty checking không hoạt động.
- **Nguyên nhân:** entity cần constructor không tham số và field có thể gán lại; `record` có field `final` và không có constructor rỗng.
- **Cách sửa:** dùng `record` cho DTO/projection (Spring Data hỗ trợ trả `record` từ query), giữ class thường cho entity.

### 5.4 `default` che mất lợi ích của `sealed`

- **Triệu chứng:** thêm biến thể mới, build vẫn xanh, nhưng logic rơi vào nhánh mặc định sai.
- **Nguyên nhân:** `switch` có `default`, compiler không còn kiểm tra đủ trường hợp.
- **Cách sửa:** bỏ `default` khi `switch` trên kiểu `sealed`; để compiler làm việc.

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

Các tính năng này ít khi tự gây sự cố vận hành, trừ parallel stream. Khi chẩn đoán:

- **Thread dump** đầy `ForkJoinPool.commonPool-worker` đang chờ I/O là dấu hiệu parallel stream hoặc `CompletableFuture` không chỉ executor (xem bài về concurrency).
- **Profile CPU** thấy nhiều thời gian trong `Integer.valueOf` hay `Long.valueOf`: boxing trong Stream trên dữ liệu lớn; chuyển sang `mapToLong`/`LongStream`.
- **Nâng cấp lên Java 21**: chạy test đầy đủ, vì một số thư viện cũ (Lombok, Mockito, ByteBuddy) cần bản mới để hỗ trợ bytecode Java 21.

## 8. Góc phỏng vấn

Người phỏng vấn thường hỏi cơ chế lazy của Stream và giá trị thực của `sealed`, để phân biệt người chỉ biết cú pháp với người hiểu mục đích.

:::interview "Stream lazy nghĩa là gì? Khi nào dùng parallelStream?"
Trả lời có cấu trúc: (1) intermediate operation chỉ xây pipeline, terminal operation mới kích hoạt; (2) dữ liệu chạy theo chiều dọc từng phần tử nên `limit`, `findFirst` dừng sớm; (3) `parallelStream` dùng `ForkJoinPool.commonPool()` chung, chỉ hợp tác vụ CPU-bound, dữ liệu lớn, không trạng thái chung, và phải đo trước. Bị trừ điểm: nói "parallel luôn nhanh hơn" hoặc dùng nó để gọi API.
:::

:::interview "Sealed class giải quyết vấn đề gì?"
Nêu: mô hình hoá tập biến thể đóng; kết hợp pattern matching cho `switch` để compiler báo thiếu trường hợp khi thêm biến thể. So sánh với enum: enum là tập **giá trị** cố định, sealed là tập **kiểu** cố định mà mỗi kiểu mang dữ liệu khác nhau. Điểm cộng: nói rõ nên tránh `default` trong `switch` trên kiểu sealed.
:::

## Key takeaways

- Stream lazy: không có terminal operation thì không chạy; phần tử đi dọc pipeline nên `limit`, `findFirst` dừng sớm.
- `parallelStream()` dùng common pool chung; chỉ cho CPU-bound, dữ liệu lớn, không trạng thái chung, sau khi đo.
- `record` thay class chỉ chứa dữ liệu, nhưng không dùng làm JPA entity.
- `sealed` + pattern matching cho `switch` (Java 21) để compiler báo thiếu trường hợp; tránh `default`.
- Dùng Stream khi làm rõ ý định; logic nhiều nhánh và trạng thái thì vòng `for` vẫn tốt hơn.
