---
id: art-design-patterns-modern-java
slug: design-patterns-modern-java
title: "Design pattern trong Java hiện đại: lambda, record, sealed và pattern matching"
summary: "Pattern nào được Java 8–21 làm gọn lại: lambda thay Strategy và Command, ghép hàm thay Decorator, sealed interface với switch pattern matching thay Visitor, record với Builder; khi nào vẫn cần class đầy đủ."
topic: design-pattern
subtopic: "Patterns trong Java hiện đại"
level: advanced
readTimeMin: 28
tags: [modern-java, lambda, record, sealed, pattern-matching, visitor, strategy, java-21]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-25, q-design-pattern-26]
relatedArticles: [refactoring-to-patterns, visitor-pattern, state-pattern, extensible-design-patterns]
---

Sách GoF ra đời năm 1994, khi Java chưa tồn tại và C++ chưa có lambda. Ba mươi năm sau, nhiều pattern trong sách vẫn đúng về **ý tưởng** nhưng cách cài đặt nguyên bản đã thành dài dòng: một class cho mỗi `Comparator`, một cây `accept()`/`visit()` cho mỗi thao tác. Java 8 tới Java 21 đưa vào ngôn ngữ những công cụ làm gọn hẳn một số pattern. Phỏng vấn Senior hay hỏi "Java hiện đại có làm pattern lỗi thời không"; câu trả lời tốt phân biệt được **vấn đề** (không đổi) với **cách viết** (đã đổi), và biết khi nào cách viết cũ vẫn tốt hơn.

## 1. Tổng quan: pattern trong Java hiện đại là gì và tại sao cần

Mục này trả lời: code viết theo mẫu GoF nguyên bản gây khó gì hôm nay, và các tính năng mới của Java thay đổi cách cài đặt pattern ra sao.

### 1.1 Vấn đề cần giải quyết

Module danh mục và giá của **ShopNow** được viết từ thời Java 7 và vẫn giữ phong cách đó:

- **Một class cho mỗi hành vi nhỏ.** 14 class `Comparator` để sắp xếp sản phẩm (`PriceAscComparator`, `RatingDescComparator`...), 9 class Command cho các tác vụ nền mà mỗi class chỉ có một dòng trong `execute()`.
- **Visitor nặng nề.** Cây danh mục có 6 loại phần tử, 9 visitor (tính thuế, tính cân nặng, xuất hoá đơn...). Thêm loại phần tử "quà tặng kèm" phải thêm `accept()` cho nó và một method `visit()` vào cả 9 visitor; lần gần nhất, một visitor bị quên, được vá bằng method rỗng, và quà tặng không xuất hiện trên hoá đơn suốt hai tuần.
- **Object dữ liệu dài dòng.** Mỗi DTO 80 dòng getter, `equals`, `hashCode`, kèm một Builder viết tay 60 dòng nữa.

Code chạy đúng, nhưng tỉ lệ "dòng nghi thức" trên "dòng nghiệp vụ" quá cao: người đọc phải lọc qua hàng trăm dòng để tìm một công thức.

### 1.2 Pattern trong Java hiện đại là gì

Là **cùng ý định** của các pattern GoF, cài đặt bằng tính năng ngôn ngữ từ Java 8 trở đi thay cho các cây class viết tay:

```text
 Java 8  (2014): lambda, method reference, functional interface, default method
 Java 14       : switch expression
 Java 16       : record, pattern matching cho instanceof
 Java 17 (LTS) : sealed class / sealed interface
 Java 21 (LTS) : pattern matching cho switch, record pattern
```

Giống chuyển từ viết thư tay sang nhắn tin: nội dung cần nói không đổi, nhưng không còn phải viết phong bì, dán tem cho một câu ngắn. Thư trang trọng, dài, có chữ ký thì vẫn nên viết đầy đủ; cũng vậy, strategy phức tạp có phụ thuộc và cần tên vẫn nên là class. Phép so sánh dừng ở chỗ: tính năng mới còn cho thêm **kiểm tra của compiler** (switch đủ trường hợp) mà cách cũ không có.

### 1.3 Dùng để làm gì

- **Strategy, Command, Template Method** nhỏ: lambda và method reference thay class một method.
- **Decorator, Chain of Responsibility** đơn giản: ghép hàm (`andThen`, `compose`, `Predicate.and`).
- **Visitor**: `sealed interface` + `switch` pattern matching, compiler kiểm tra đủ trường hợp.
- **Builder, Prototype** cho object dữ liệu: `record` với compact constructor và method "wither".
- **State mang dữ liệu**: mỗi trạng thái là một `record` trong một `sealed interface`.
- **Singleton, State đơn giản**: `enum`.

### 1.4 Vì sao chọn cách viết hiện đại (và khi nào không)

| Cách viết | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Class đầy đủ theo GoF | Có tên, có chỗ cho phụ thuộc và tài liệu, test riêng | Nhiều file cho hành vi nhỏ | Hành vi phức tạp, có phụ thuộc, là bean |
| **Lambda / method reference** | Ngắn, đặt ngay nơi dùng | Không tên trong stack trace, dễ phình to | Hành vi 1–3 dòng, không trạng thái |
| Visitor cổ điển | Thêm thao tác không sửa kiểu; đóng gói logic duyệt | Nhiều nghi thức, thêm kiểu rất đau | Cây kiểu không sealed được, thư viện cho bên ngoài |
| **sealed + switch** | Gọn, compiler bắt thiếu trường hợp | Cần Java 21; cây kiểu phải do bạn kiểm soát | Cây kiểu đóng trong module của bạn |

**Khi nào không nên:**

- Lambda dài hơn vài dòng hoặc cần inject repository: viết class có tên.
- Cây kiểu **mở** cho bên thứ ba mở rộng (plugin): `sealed` không dùng được; dùng interface thường và đa hình.
- Codebase còn ở Java 11/17: pattern matching cho `switch` chưa có (bản 17 chỉ là preview); đừng bật preview trên production.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Visitor](visitor-pattern), [State](state-pattern), [Command](command-pattern), [Java hiện đại: lambda, Stream, record, sealed](java-modern-features).

- **Mục 2**: thuật ngữ (functional interface, exhaustiveness, double dispatch, record pattern...).
- **Mục 3**: vì sao từng tính năng thay được pattern; Visitor và double dispatch so với pattern matching.
- **Mục 4**: viết lại module danh mục và giá của ShopNow.
- **Mục 5–6**: bẫy và bảng chọn giữa cách cũ và cách mới.
- **Mục 7**: vận hành: stack trace, tuần tự hoá JSON, nâng cấp phiên bản.
- **Mục 8**: trả lời phỏng vấn.

Đọc xong, bạn chọn được cách viết gọn nhất mà vẫn rõ ý định cho từng pattern, và giải thích được Visitor so với pattern matching.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom thuật ngữ ngôn ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Functional interface** | Interface có đúng một method trừu tượng; nhận được lambda | `Comparator`, `Runnable`, `Function<T, R>` |
| **Lambda** | Hàm vô danh viết tại chỗ | `cart -> cart.total() * 2 / 100` |
| **Method reference** | Tham chiếu tới method có sẵn, dùng như lambda | `Product::price` |
| **Higher-order function** | Method nhận hoặc trả về hàm | `withRetry(3, () -> client.quote())` |
| **Record** | Class dữ liệu bất biến, compiler sinh constructor, accessor, `equals`, `hashCode` | `record Money(long amount, String currency)` |
| **Compact constructor** | Constructor của record không khai báo lại tham số, dùng để kiểm tra | `Money { if (amount < 0) throw ... }` |
| **Sealed interface** | Interface chỉ cho một danh sách kiểu cố định cài đặt | `sealed interface CatalogItem permits Product, Combo` |
| **Pattern matching** | Kiểm tra kiểu và gán biến trong một bước | `case Combo c -> ...` |
| **Record pattern** | Phân rã record ngay trong pattern | `case Product(var name, var price) -> ...` |
| **Exhaustiveness** | Compiler kiểm tra `switch` đã phủ mọi trường hợp | Thiếu `case Gift` là lỗi biên dịch |
| **Double dispatch** | Chọn method theo kiểu thật của hai object; nền của Visitor | `item.accept(v)` gọi `v.visit(this)` |

**Mô hình tư duy:** OOP cổ điển gắn **hành vi vào kiểu** (mỗi class tự biết tính thuế của mình): thêm kiểu dễ, thêm thao tác phải sửa mọi kiểu. Cách "dữ liệu + switch" tách **thao tác khỏi kiểu**: thêm thao tác dễ, thêm kiểu phải sửa mọi `switch`. Visitor và sealed + switch đều thuộc phía thứ hai; khác nhau ở lượng nghi thức và ở việc ai kiểm tra bạn đã sửa đủ.

## 3. Cơ chế hoạt động

Mục này giải thích vì sao từng tính năng thay được phần cài đặt của pattern, và giới hạn của nó.

### 3.1 Lambda: Strategy và Command không cần class

Strategy và Command về bản chất là "truyền hành vi như một giá trị". Trước Java 8, cách duy nhất là tạo object của một class cài đặt interface. Lambda cho phép viết thẳng hành vi ở nơi cần, miễn kiểu đích là functional interface.

Về cơ chế, lambda **không** được biên dịch thành anonymous inner class. Compiler sinh một lệnh `invokedynamic`; lần chạy đầu, JVM dùng `LambdaMetafactory` để tạo object cài đặt interface. Hệ quả thực tế: không có file `.class` riêng cho mỗi lambda, và trong stack trace lambda hiện dưới tên tổng hợp kiểu `lambda$calculate$0`.

Thứ lambda không cho bạn: **tên**, **trạng thái**, **phụ thuộc được inject**, và chỗ để viết tài liệu. Đó chính là danh sách lý do để vẫn dùng class.

### 3.2 Ghép hàm: Decorator và Chain of Responsibility thu nhỏ

Các functional interface chuẩn có sẵn method ghép:

```text
 Function<A,B>.andThen(Function<B,C>)  -> chạy f rồi g       (pipeline biến đổi)
 Predicate<T>.and / or / negate         -> ghép điều kiện      (Specification)
 UnaryOperator<T> nối bằng reduce       -> chuỗi bước cùng kiểu (decorator chồng nhau)
 Comparator.comparing(..).thenComparing -> sắp xếp nhiều tiêu chí
```

Ghép hàm thay được Decorator khi mỗi lớp bọc chỉ là một phép biến đổi không trạng thái. Decorator có trạng thái hoặc phụ thuộc (cache, metric, retry có cấu hình) vẫn nên là class.

### 3.3 `enum`, `record` và các pattern tạo object

- **`enum`** cho Singleton (một hằng) và cho State/Strategy đơn giản (mỗi hằng override method). Giới hạn: tập giá trị cố định lúc biên dịch, và mỗi hằng không mang dữ liệu riêng theo từng instance.
- **`record`** thay phần lớn boilerplate của object dữ liệu. Compact constructor là nơi kiểm tra hợp lệ, tức là vai trò của `build()` trong Builder. Record bất biến nên nhu cầu Prototype biến mất: "bản sao có chỉnh sửa" là một method wither trả về record mới.
- Builder **vẫn cần** khi object có nhiều trường tuỳ chọn: record chỉ có một constructor chính với đầy đủ tham số theo vị trí, nên lỗi đảo nhầm hai `long` vẫn còn nguyên.

### 3.4 Visitor và double dispatch

Java chọn method override theo kiểu thật của **một** object (object được gọi), còn overload được chọn lúc biên dịch theo kiểu khai báo. Vì vậy đoạn `visitor.visit(item)` với `item` khai báo là `CatalogItem` không tự chọn `visit(Product)` hay `visit(Combo)`. Visitor vượt qua bằng hai lần gọi:

```flow
title: Double dispatch trong Visitor
actors: Code gọi, item (Product), TaxVisitor
Code gọi -> item (Product): item.accept(visitor) | Lần 1: đa hình theo kiểu thật của item, nên Product.accept() chạy.
item (Product) -> TaxVisitor: visitor.visit(this) | Trong Product, this có kiểu khai báo Product nên compiler chọn overload visit(Product).
TaxVisitor -> TaxVisitor: visit(Product p) | Lần 2: đa hình theo kiểu thật của visitor, nên TaxVisitor.visit(Product) chạy.
TaxVisitor --> Code gọi: tiền thuế của sản phẩm
```

Cái giá: mỗi kiểu phần tử phải có `accept()`, interface visitor có một method cho mỗi kiểu, và thêm kiểu mới phải sửa **mọi** visitor.

### 3.5 Sealed interface + switch pattern matching

Với `sealed`, compiler biết danh sách đầy đủ các kiểu con. `switch` pattern matching (Java 21) dùng thông tin đó:

1. Mỗi `case` kiểm tra kiểu và gán biến; record pattern còn phân rã luôn các thành phần.
2. `switch` trên kiểu sealed **không cần `default`** nếu đã phủ mọi kiểu con.
3. Thêm một kiểu con mới vào `permits`: mọi `switch` chưa xử lý nó **lỗi biên dịch**. Đây là điều Visitor cũng làm được (interface thiếu method), nhưng không cần nghi thức `accept()`.
4. Nếu các class được biên dịch lệch phiên bản và một kiểu lạ lọt vào lúc chạy, JVM ném `MatchException`.

So sánh theo hai trục mở rộng:

| | Đa hình OOP (method trong kiểu) | Visitor | sealed + switch |
|---|---|---|---|
| Thêm kiểu mới | Dễ: một class | Sửa mọi visitor | Sửa mọi switch (compiler chỉ chỗ) |
| Thêm thao tác mới | Sửa mọi kiểu | Dễ: một visitor | Dễ: một method |
| Nghi thức | Ít | Nhiều | Ít |
| Kiểu do bên ngoài mở rộng | Được | Được (với interface) | Không (sealed) |

Chọn theo trục nào thay đổi nhiều hơn: nếu hay thêm **kiểu** (cổng thanh toán mới), giữ đa hình; nếu tập kiểu ổn định và hay thêm **thao tác** (cây danh mục, kết quả thanh toán), dùng sealed + switch.

### 3.6 Bản đồ: pattern nào đổi cách viết

| Pattern | Cách viết hiện đại | Vẫn dùng class khi |
|---|---|---|
| Strategy | Lambda, method reference, `enum` | Có phụ thuộc, là bean, cần tên trong cấu hình và log |
| Command | `Runnable`, `Supplier`, record dữ liệu | Cần undo, lưu bền, kiểm toán |
| Template Method | Method nhận callback (execute-around) | Nhiều bước tuỳ biến liên quan nhau |
| Decorator | Ghép hàm | Có trạng thái, phụ thuộc |
| Visitor | sealed + switch | Kiểu không sealed được, cần đóng gói logic duyệt |
| State | `enum`; sealed + record khi state mang dữ liệu | Máy trạng thái lớn, lưu bền |
| Builder | record + compact constructor | Nhiều trường tuỳ chọn |
| Singleton | `enum`, bean của container | — |
| Adapter, Facade, Proxy, Composite, Observer | Không đổi về bản chất | — |

### 3.7 Cái giá khi lambda thay class

Lambda làm Strategy, Command, Observer ngắn đi nhiều, nhưng một class có tên mang theo vài thứ mà lambda không có:

1. **Tên trong log, metric và stack trace.** Lambda xuất hiện là `OrderService$$Lambda/0x...` hoặc `lambda$placeOrder$3`; khi strategy được ghi vào log ("áp chiến lược phí X") hay làm tag metric, cần một tên. Cách giải: bọc lambda trong một record có tên (`record NamedPolicy(String name, ToLongFunction<Cart> fee)`), hoặc quay lại class (mục 4.1).
2. **Danh tính và `equals`.** Hai lambda có cùng thân không bằng nhau, và cùng một biểu thức lambda đánh giá hai lần (khi bắt biến) cho hai object khác nhau. Đăng ký một lambda làm listener rồi muốn huỷ đăng ký bằng cách "truyền lại lambda đó" sẽ không tìm thấy; phải giữ tham chiếu, hoặc để hàm đăng ký trả về một đối tượng huỷ (mục 4.6).
3. **Exception checked.** `Function`, `Supplier`, `Consumer` không khai báo `throws`, nên lambda gọi API ném `IOException` phải bọc exception bên trong. Một interface hàm riêng có `throws` (`interface IoAction<T> { T run() throws IOException; }`) giữ được kiểu exception cho template kiểu execute-around.
4. **Trạng thái.** Lambda chỉ bắt biến effectively final; strategy cần trạng thái thay đổi (bộ đếm, cache nội bộ) là dấu hiệu nên dùng class.
5. **Kiểm thử và tái sử dụng.** Lambda nằm giữa một method khó test riêng; khi logic dài quá vài dòng, tách thành method có tên rồi dùng method reference (`this::standardFee`) giữ được cả hai ưu điểm.

### 3.8 Những pattern hạ tầng mà Java mới đổi cách làm

Không chỉ các pattern GoF, một số "pattern hạ tầng" quen thuộc cũng đổi theo phiên bản Java:

| Trước | Java 21+ | Ghi chú |
|---|---|---|
| Thread pool cho mọi việc chờ I/O | Virtual thread mỗi tác vụ | Pool vẫn dùng để **giới hạn** tài nguyên, không còn để tiết kiệm thread (bài Virtual threads) |
| `ThreadLocal` truyền ngữ cảnh | `ScopedValue` (chính thức ở Java 25) | Bất biến, phạm vi rõ ràng, kế thừa rẻ cho task con |
| Tự quản lý nhiều `Future`, huỷ thủ công khi lỗi | Structured concurrency (preview) | Vòng đời task con gắn với một khối lệnh |
| Collector tự viết cho chia lô, cửa sổ | Stream Gatherers (Java 24) | `windowFixed`, `windowSliding`, `mapConcurrent` |
| Builder cho object nhiều tham số bắt buộc | `record` + compact constructor | Builder vẫn hợp khi nhiều tham số **tuỳ chọn** (mục 4.5) |

Điểm chung của các thay đổi: ngôn ngữ và thư viện chuẩn hấp thụ dần những gì trước đây phải viết thành pattern. Kỹ năng quan trọng không phải là nhớ cách cài pattern, mà là nhận ra **vấn đề** mà pattern giải quyết, rồi chọn công cụ gọn nhất mà phiên bản Java đang dùng cung cấp.

## 4. Sử dụng trong thực tế

Mục này viết lại từng phần của module danh mục và giá.

### 4.1 Strategy bằng lambda, và khi nào quay lại class

14 class `Comparator` thu về một `Map`. Để ý mỗi dòng là một strategy có key nghiệp vụ.

```java
public enum ProductSort { PRICE_ASC, PRICE_DESC, RATING, NEWEST }

private static final Map<ProductSort, Comparator<Product>> SORTS = Map.of(
    ProductSort.PRICE_ASC,  Comparator.comparing(Product::price),
    ProductSort.PRICE_DESC, Comparator.comparing(Product::price).reversed(),
    ProductSort.RATING,     Comparator.comparing(Product::rating).reversed()
                                      .thenComparing(Product::soldCount, Comparator.reverseOrder()),
    ProductSort.NEWEST,     Comparator.comparing(Product::createdAt).reversed());

List<Product> sorted(List<Product> products, ProductSort sort) {
    return products.stream().sorted(SORTS.get(sort)).toList();
}
```

Bốn dòng thay bốn file, và tiêu chí sắp xếp đọc được ngay. Ngược lại, cách tính phí vận chuyển cần gọi API hãng vận chuyển và đọc cấu hình: đó là strategy **có phụ thuộc**, nên giữ là class `@Component` như ở bài [Strategy pattern](strategy-pattern). Ranh giới thực dụng: hành vi vừa một biểu thức và không cần inject gì thì dùng lambda.

### 4.2 Execute-around thay Template Method, ghép hàm thay Decorator

Thay vì lớp cha trừu tượng, viết một method nhận phần thay đổi làm tham số. Ví dụ: chạy một việc trong khoá phân tán. Để ý khung (lấy khoá, nhả khoá) viết một lần.

```java
public <T> T withLock(String key, Duration wait, Supplier<T> action) {
    Lock lock = lockRegistry.obtain(key);
    try {
        if (!lock.tryLock(wait.toMillis(), TimeUnit.MILLISECONDS)) throw new LockBusyException(key);
        try {
            return action.get();                      // phần của người gọi
        } finally {
            lock.unlock();
        }
    } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new LockBusyException(key);
    }
}

// Nơi dùng:
Order order = locks.withLock("checkout:" + cartId, Duration.ofSeconds(2), () -> checkout(cart));
```

Các bước điều chỉnh giá (làm tròn, áp trần, cộng phụ phí) cùng kiểu `Money -> Money`, nên ghép thành một hàm thay cho chuỗi decorator:

```java
List<UnaryOperator<Money>> steps = List.of(
    price -> price.plus(surchargeFor(region)),        // phụ phí vùng xa
    price -> price.min(priceCap),                     // không vượt giá trần
    Money::roundToThousand);                          // làm tròn nghìn đồng

UnaryOperator<Money> adjust = steps.stream().reduce(UnaryOperator.identity(), (f, g) -> m -> g.apply(f.apply(m)));
Money finalPrice = adjust.apply(basePrice);
```

Thứ tự trong danh sách là thứ tự áp dụng, đọc từ trên xuống. Khi một bước cần metric riêng hoặc cấu hình phức tạp, tách nó thành class có tên rồi đưa method reference vào danh sách.

### 4.3 Visitor thành sealed interface và switch

Cây danh mục khai báo là sealed; mỗi thao tác là một method. Để ý không có `default`.

```java
public sealed interface CatalogItem permits Product, Combo, Gift {}
public record Product(String name, long listPrice, TaxClass taxClass) implements CatalogItem {}
public record Combo(String name, List<CatalogItem> children, int discountPercent) implements CatalogItem {}
public record Gift(String name) implements CatalogItem {}

static long priceOf(CatalogItem item) {
    return switch (item) {
        case Product p -> p.listPrice();
        case Combo c   -> c.children().stream().mapToLong(Pricing::priceOf).sum()
                              * (100 - c.discountPercent()) / 100;
        case Gift g    -> 0;
    };
}

static String invoiceLine(CatalogItem item) {
    return switch (item) {
        case Product(var name, var price, var tax) when tax == TaxClass.EXEMPT -> name + " (miễn thuế): " + price;
        case Product(var name, var price, var tax) -> name + ": " + price;
        case Combo c -> "Combo " + c.name() + " (" + c.children().size() + " món)";
        case Gift(var name) -> "Quà tặng: " + name;
    };
}
```

Chín visitor thành chín method ngắn; sáu method `accept()` biến mất. Quan trọng nhất: khi thêm kiểu `Voucher` vào `permits`, **cả chín** method lỗi biên dịch cho tới khi được xử lý. Lỗi "quên một visitor, vá bằng method rỗng" không còn cách xảy ra, miễn là không ai thêm `default`. Dòng có `when` là **guard**: pattern chỉ khớp khi điều kiện đúng; `case` cụ thể hơn phải đặt trước.

### 4.4 State mang dữ liệu bằng sealed + record

`enum` không hợp khi mỗi trạng thái cần dữ liệu riêng. Trạng thái thanh toán: `Authorized` có mã uỷ quyền, `Failed` có lý do. Với sealed + record, dữ liệu chỉ tồn tại ở trạng thái có nghĩa.

```java
public sealed interface PaymentState {
    record Pending(Instant createdAt) implements PaymentState {}
    record Authorized(String authCode, Instant expiresAt) implements PaymentState {}
    record Captured(String transactionId) implements PaymentState {}
    record Failed(String reason, boolean retryable) implements PaymentState {}
}

static PaymentState capture(PaymentState state, PaymentClient client, Instant now) {
    return switch (state) {
        case PaymentState.Authorized a when a.expiresAt().isAfter(now) ->
            new PaymentState.Captured(client.capture(a.authCode()));
        case PaymentState.Authorized a -> new PaymentState.Failed("Hết hạn uỷ quyền", false);
        case PaymentState.Pending p  -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Captured c -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Failed f   -> throw new IllegalPaymentTransitionException(state, "capture");
    };
}
```

Không thể đọc `authCode` của một thanh toán đang `Pending`: field đó không tồn tại ở kiểu ấy. So với một class `Payment` có mười field nullable và ghi chú "chỉ có giá trị khi status = ...", lớp lỗi "đọc field sai trạng thái" bị loại ngay từ compiler. Khi lưu database, ánh xạ về một cột trạng thái dạng chuỗi và các cột dữ liệu tương ứng ở tầng persistence.

### 4.5 Record, kiểm tra hợp lệ và Builder

Record thay DTO 80 dòng. Compact constructor bảo đảm không tồn tại object sai.

```java
public record Money(long amount, String currency) {
    public Money {
        if (amount < 0) throw new IllegalArgumentException("amount < 0");
        Objects.requireNonNull(currency);
    }
    public Money plus(Money other) { return new Money(amount + other.amount, currency); }
    public Money withAmount(long newAmount) { return new Money(newAmount, currency); }   // wither
}

public record OrderLine(String sku, int quantity, List<String> notes) {
    public OrderLine {
        notes = List.copyOf(notes);          // record chỉ bất biến nếu thành phần của nó bất biến
    }
}
```

Với object nhiều trường tuỳ chọn như `ShippingRequest` (12 trường, 7 tuỳ chọn), record vẫn buộc gọi constructor 12 tham số theo vị trí. Khi đó giữ Builder (viết tay hoặc Lombok `@Builder` trên record) và để compact constructor kiểm tra.

### 4.6 Observer bằng lambda, huỷ đăng ký bằng đối tượng trả về

Theo mục 3.7, lambda không có danh tính ổn định để huỷ đăng ký. API đăng ký trả về một `AutoCloseable` giải quyết việc đó và ghép được với try-with-resources:

```java
public final class EventStream<E> {
    private final List<Consumer<? super E>> listeners = new CopyOnWriteArrayList<>();

    public AutoCloseable subscribe(Consumer<? super E> listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener);             // giữ đúng tham chiếu đã đăng ký
    }

    public void publish(E event) {
        for (Consumer<? super E> l : listeners) {
            try { l.accept(event); }
            catch (RuntimeException ex) { log.warn("Listener lỗi", ex); }   // cô lập lỗi (bài Observer)
        }
    }
}

// Lắng nghe trong một phạm vi rõ ràng: tự huỷ khi ra khỏi khối
try (AutoCloseable sub = priceChanges.subscribe(e -> dashboard.refresh(e.sku()))) {
    runFlashSale();
}
```

Các điểm quyết định:

1. **`subscribe` trả về đối tượng huỷ** thay vì có `unsubscribe(listener)`: người gọi không cần giữ lambda, và không thể huỷ nhầm listener của người khác.
2. **`CopyOnWriteArrayList`** cho phép huỷ đăng ký ngay trong lúc đang phát sự kiện mà không gặp `ConcurrentModificationException`.
3. **Phạm vi bằng try-with-resources** loại bỏ lỗi "listener bị bỏ quên" (bài Observer, vấn đề kinh điển 1) cho các listener tạm thời.

### 4.7 Đối tượng "không làm gì" bằng giá trị có sẵn

Pattern **Null Object** (một cài đặt rỗng thay cho `null`, để code gọi không phải kiểm tra) trong Java hiện đại thường chỉ là một giá trị hàm có sẵn:

```java
public class PricingPipeline {
    private final UnaryOperator<Money> promotion;
    private final Predicate<Cart> eligibility;
    private final Consumer<PriceAudit> audit;

    public PricingPipeline(UnaryOperator<Money> promotion, Predicate<Cart> eligibility, Consumer<PriceAudit> audit) {
        this.promotion = Objects.requireNonNullElse(promotion, UnaryOperator.identity());   // không khuyến mãi
        this.eligibility = Objects.requireNonNullElse(eligibility, cart -> true);         // ai cũng đủ điều kiện
        this.audit = Objects.requireNonNullElse(audit, a -> { });                          // không ghi kiểm toán
    }

    public Money price(Cart cart) {
        Money base = cart.subtotal();
        Money result = eligibility.test(cart) ? promotion.apply(base) : base;
        audit.accept(new PriceAudit(cart.id(), base, result));
        return result;
    }
}
```

`UnaryOperator.identity()`, `cart -> true`, `a -> { }` là các Null Object một dòng; `price()` không có nhánh `if (promotion != null)` nào. Cẩn thận với mặc định "ai cũng đủ điều kiện": giá trị rỗng phải là lựa chọn **an toàn** cho nghiệp vụ. Với kiểm tra quyền hay kiểm tra gian lận, mặc định an toàn là **từ chối**, và thiếu cấu hình nên làm ứng dụng không khởi động thay vì âm thầm cho qua.

## 5. Bẫy thường gặp và sự cố

Tính năng mới bỏ được nghi thức, nhưng mang theo cách sai mới.

### 5.1 Lambda phình thành method vô danh

- **Triệu chứng:** lambda 30 dòng lồng trong `stream().map(...)`; stack trace chỉ có `lambda$process$7`; không viết unit test riêng được.
- **Nguyên nhân:** bắt đầu từ một dòng, lớn dần theo yêu cầu, không ai tách ra.
- **Cách phát hiện:** lambda có dấu ngoặc nhọn và hơn vài câu lệnh; review thấy `-> {` kéo dài quá một màn hình nhỏ.
- **Cách sửa:** trích thành method có tên và dùng method reference; nếu cần phụ thuộc hoặc trạng thái, thành class.

### 5.2 `default` phá kiểm tra đủ trường hợp

- **Triệu chứng:** thêm kiểu `Voucher` vào cây danh mục, mọi thứ biên dịch được, nhưng voucher bị tính thuế như sản phẩm thường.
- **Nguyên nhân:** `switch` có `default -> ...` nên compiler không báo thiếu trường hợp.
- **Cách phát hiện:** tìm `default` trong `switch` trên kiểu sealed hoặc `enum` của chính bạn.
- **Cách sửa:** không viết `default` cho kiểu sealed do bạn kiểm soát; liệt kê tường minh từng kiểu, kể cả khi nhiều kiểu xử lý giống nhau.

### 5.3 Record không thật sự bất biến

- **Triệu chứng:** hai record `equals` lúc đầu, sau đó khác nhau; dùng làm key của `HashMap` thì không tìm lại được.
- **Nguyên nhân:** record có thành phần mutable (`List`, mảng, `Date`); record chỉ cấm gán lại field, không cấm sửa object mà field trỏ tới.
- **Cách sửa:** sao chép phòng thủ trong compact constructor (`List.copyOf`), dùng kiểu bất biến (`Instant` thay `Date`); tránh mảng trong record (so sánh `equals` theo tham chiếu).

### 5.4 Lambda bắt biến dùng chung

- **Triệu chứng:** kết quả sai ngẫu nhiên khi chuyển sang `parallelStream()` hoặc chạy lambda trên executor.
- **Nguyên nhân:** lambda sửa một collection hoặc bộ đếm bên ngoài (`list.add(...)` trong `forEach`); biến cục bộ phải effectively final nhưng **object** nó trỏ tới thì vẫn sửa được.
- **Cách sửa:** lambda không có tác dụng phụ; gom kết quả bằng `collect`/`toList()`; trạng thái dùng chung thì dùng cấu trúc thread-safe.

:::pitfall Ép mọi thứ thành "functional"
Chuỗi stream lồng ba tầng với `flatMap`, `reduce` và lambda trả về lambda không dễ đọc hơn hai vòng `for`. Mục tiêu của các tính năng mới là bớt nghi thức, không phải bỏ tên gọi và cấu trúc. Nếu đồng nghiệp phải dừng lại giải mã, hãy quay về vòng lặp hoặc đặt tên cho các bước.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Chọn cách viết theo độ lớn của hành vi và theo trục thay đổi.

```text
Hành vi truyền vào là một biểu thức, không phụ thuộc?    -> lambda / method reference
Cần inject, cần tên trong log/cấu hình, cần test riêng?   -> class (thường là bean)
Tập kiểu ổn định, hay thêm thao tác?                       -> sealed + switch
Hay thêm kiểu mới, ít thao tác?                            -> đa hình (method trong interface)
Kiểu do bên ngoài mở rộng (plugin, thư viện)?              -> interface thường; Visitor nếu cần thêm thao tác
Trạng thái không mang dữ liệu riêng?                       -> enum có method
Mỗi trạng thái có dữ liệu riêng?                           -> sealed interface + record
Object dữ liệu ít trường                                   -> record
Nhiều trường tuỳ chọn                                      -> record/class + Builder
```

| | Visitor cổ điển | sealed + switch (Java 21) |
|---|---|---|
| Nghi thức | `accept()` mỗi kiểu, interface visitor | Không |
| Phát hiện thiếu trường hợp | Có (interface thiếu method) | Có (lỗi biên dịch, nếu không có `default`) |
| Trạng thái trong lúc duyệt | Field của visitor | Tham số hoặc biến cục bộ |
| Kiểu ngoài tầm kiểm soát | Dùng được nếu có `accept()` | Không dùng được |
| Phiên bản Java | Mọi phiên bản | 21 trở lên |

Pattern về **cấu trúc và ranh giới** (Adapter, Facade, Proxy, Composite, Observer) không được tính năng nào thay thế: chúng giải quyết quan hệ giữa các module, không phải nghi thức của ngôn ngữ.

## 7. Vận hành production

Cách viết gọn thay đổi những gì bạn thấy khi chẩn đoán và khi dữ liệu đi qua ranh giới hệ thống.

- **Stack trace và profiler.** Lambda hiện là `Pricing.lambda$adjust$3`, không có tên nghiệp vụ. Với strategy quan trọng, dùng class hoặc method reference tới method có tên (`Money::roundToThousand` hiện đúng tên method). Khi ghi metric theo strategy, lấy tag từ **key nghiệp vụ** (`ProductSort.RATING`), đừng lấy từ `getClass().getSimpleName()` của lambda vì tên đó không ổn định.
- **Tuần tự hoá JSON.** Jackson hỗ trợ record từ bản 2.12. Kiểu sealed đa hình (`PaymentState`) cần thông tin kiểu khi tuần tự hoá, ví dụ `@JsonTypeInfo` với một trường phân biệt; nếu không, phía đọc không biết tạo record nào. Coi tên trong trường phân biệt là **hợp đồng**: đổi tên class không được làm đổi giá trị đã lưu.
- **Lưu database.** Record không làm entity JPA được (entity cần constructor không tham số và trạng thái thay đổi được). Dùng record cho DTO, projection và value object; từ Hibernate 6.2 record dùng được làm `@Embeddable`. State dạng sealed + record cần một lớp ánh xạ tường minh sang cột.
- **Nâng cấp phiên bản.** Pattern matching cho `switch` và record pattern chính thức từ Java 21; ở Java 17 chúng là preview. Không bật `--enable-preview` trên production: tính năng preview có thể đổi cú pháp giữa các bản và bytecode bị gắn với đúng phiên bản JDK đó.
- **Phát hành lệch phiên bản.** Nếu kiểu sealed nằm trong thư viện dùng chung và một service chạy với bản thư viện mới hơn code đã biên dịch `switch`, kiểu con mới gây `MatchException` lúc chạy. Theo dõi exception này như một tín hiệu "lệch phiên bản thư viện", và phát hành thư viện kiểu dữ liệu trước, bên dùng sau.
- **Review.** Thêm vào checklist: không `default` trên `switch` của kiểu sealed nội bộ; lambda dài quá vài dòng phải có tên; record có collection phải `copyOf`.

## 8. Góc phỏng vấn

Câu hỏi về chủ đề này phân loại ứng viên theo việc họ hiểu pattern là ý định hay là mẫu code.

:::interview "Java hiện đại có làm design pattern lỗi thời không?"
Không làm ý tưởng lỗi thời, nhưng làm nhiều cách cài đặt thành thừa. Lambda thay class cho Strategy/Command một method; execute-around thay Template Method; `enum` cho Singleton và State đơn giản; record giảm nhu cầu Builder và Prototype; sealed + switch pattern matching (Java 21) thay Visitor với kiểm tra đủ trường hợp. Vẫn cần class khi hành vi có phụ thuộc, trạng thái, cần tên. Pattern về cấu trúc (Adapter, Facade, Proxy, Composite) không đổi. Bị trừ điểm: "pattern hết thời rồi", hoặc không nêu được khi nào lambda là lựa chọn tồi.
:::

:::interview "Visitor và double dispatch là gì? So với switch pattern matching?"
Java chỉ đa hình theo một object, overload chọn lúc biên dịch; Visitor dùng `accept(visitor)` gọi lại `visitor.visit(this)` để chọn method theo kiểu thật của cả phần tử lẫn visitor. Lợi: thêm thao tác không sửa kiểu; hại: nhiều nghi thức, thêm kiểu phải sửa mọi visitor. Sealed + switch giải cùng bài toán: compiler biết đủ kiểu con, thiếu case là lỗi biên dịch, không cần `accept()`. Visitor vẫn hợp khi kiểu không sealed được hoặc cần đóng gói logic duyệt (`FileVisitor`). Bị trừ điểm: nghĩ overload tự chọn theo kiểu lúc chạy; thêm `default` vào switch sealed.
:::

## Key takeaways

- Ý định của pattern không đổi; Java 8–21 chỉ thay cách cài đặt của những pattern nặng nghi thức.
- Lambda hợp cho hành vi một biểu thức không phụ thuộc; cần inject, tên hay trạng thái thì dùng class.
- sealed + switch thay Visitor khi tập kiểu ổn định; không viết default để compiler bắt thiếu trường hợp.
- Hay thêm kiểu thì giữ đa hình; hay thêm thao tác thì dùng sealed + switch.
- State mang dữ liệu: sealed interface + record, dữ liệu chỉ tồn tại ở trạng thái có nghĩa.
- Record chỉ bất biến khi thành phần bất biến; nhiều trường tuỳ chọn thì vẫn cần Builder.
