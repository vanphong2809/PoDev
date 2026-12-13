---
id: art-java-modern-features
slug: java-modern-features
title: "Java hiện đại 17→21: record, sealed, pattern matching và Stream API"
summary: "Áp dụng bộ ba record + sealed + pattern matching switch (Java 17→21) để compiler bắt thiếu trường hợp, viết Stream API lazy/không boxing, dùng Optional đúng chỗ và né bẫy parallelStream trên common pool."
topic: java
subtopic: "Java 17/21"
level: intermediate
readTimeMin: 25
tags: [java17, java21, record, sealed, pattern-matching, stream, switch]
updatedAt: 2026-12-12
relatedQuestions: [q-java-15, q-java-16]
relatedArticles: [java-core-essentials, java-concurrency-toolkit]
---

Code Java 21 trong các dự án Spring Boot 3 đã khác rất xa thời Java 8: không còn những class DTO dài 60 dòng chỉ để chứa 3 field, không còn chuỗi `if-instanceof` ép kiểu tay dễ bỏ sót nhánh mới. Nhưng viết code "trông hiện đại" mà không hiểu bản chất vẫn dễ tự bắn vào chân: đặt `default` làm vô hiệu hóa `sealed`, dùng `record` làm JPA entity, hay đổi `stream()` sang `parallelStream()` khi gọi HTTP khiến cả service đứng hình. Bài này đi thẳng vào cách dùng `record`, `sealed`, pattern matching và Stream API đúng chỗ trong codebase thực tế.

*(Đã quen cú pháp Java 17/21? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–3 để xem cơ chế exhaustive `switch`, Stream chạy dọc/lazy, bẫy `ForkJoinPool.commonPool()` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Java hiện đại

### 1.1 Nỗi đau trong codebase thực tế

Service thanh toán của **ShopNow** ban đầu hỗ trợ ba phương thức (`Card`, `Wallet`, `Cod`) viết theo kiểu Java 8. Mỗi loại là một class 60 dòng lặp đi lặp lại constructor, getter, `equals`, `hashCode`, `toString`, còn hàm tính phí trông như sau:

```java
// TRƯỚC KHI SỬA: thêm hình thức thanh toán thứ 4 (trả góp) -> lặng lẽ tính phí 0đ!
public long calculateFee(PaymentMethod method, long amount) {
    if (method instanceof Card) {
        Card c = (Card) method;
        return c.getBrand().equals("AMEX") ? amount * 3 / 100 : amount * 2 / 100;
    } else if (method instanceof Wallet) {
        return 1_000;
    }
    return 0; // COD và MỌI loại mới thêm sau này đều rơi vào đây mà compiler không báo gì!
}
```

Khi đội thêm phương thức trả góp (`Installment`), build qua xanh mượt, unit test cũ vẫn pass — nhưng toàn bộ đơn trả góp trên production bị tính phí 0 đồng suốt hai tuần vì không ai nhớ sửa hàm `calculateFee()`. Ở cùng module, hàm tổng hợp doanh thu theo danh mục dùng ba vòng `for` lồng nhau cộng dồn vào `HashMap` tạm, rất khó đọc và dễ nhầm biến cục bộ.

### 1.2 Bản chất và mô hình tư duy

Loạt tính năng từ Java 8 tới Java 21 LTS tập trung vào hai mục tiêu thực dụng: **mô hình hóa dữ liệu để compiler kiểm tra thay con người** (*Data-Oriented Programming*) và **xử lý tập dữ liệu theo kiểu khai báo** (viết rõ *muốn gì* thay vì từng bước *làm thế nào*):

```text
  Java 8  : lambda, Stream API, Optional
  Java 10 : var  |  Java 12 : Collectors.teeing
  Java 14 : switch expression  |  Java 15 : text block """..."""
  Java 16 : record, pattern matching instanceof, Stream.toList()
  Java 17 : sealed class/interface (LTS)
  Java 21 : pattern matching switch, record pattern, SequencedCollection,
            virtual threads (LTS)
  Java 24 : Stream Gatherers (JEP 485)
```

- **Bộ ba `record` + `sealed` + `switch`:** `record` mô tả *một biến thể mang dữ liệu gì*; `sealed` chốt cứng *có đúng những biến thể nào*; `switch` (Java 21) xử lý từng biến thể và để **compiler bắt lỗi ngay lúc build** nếu thiếu trường hợp.
- **Stream API là dây chuyền kéo (lazy pull pipeline):** Nguồn dữ liệu → các trạm biến đổi (*intermediate operation*) → trạm chốt kết quả (*terminal operation*). Không có trạm chốt thì dây chuyền không hề chạy.

## 2. `record`, `sealed` và Pattern Matching `switch` (Java 17 → 21)

Mục này giải quyết triệt để lỗi "tính phí 0 đồng" ở Mục 1.1 và làm rõ ranh giới sử dụng `record` / `sealed` trong Spring Boot 3.

### 2.1 Cơ chế `sealed` + `switch` kiểm tra đủ trường hợp (Exhaustiveness)

Khi khai báo `sealed interface PaymentMethod permits Card, Wallet, Cod`, mọi kiểu con trực tiếp bắt buộc phải là `final`, `sealed` hoặc `non-sealed` (`record` vốn ngầm định `final`, và nếu khai báo cùng file với `sealed interface` thì có thể bỏ mệnh đề `permits`).

Khác biệt cốt lõi với `enum`: **`enum` là tập giá trị cố định**, còn **`sealed` là tập kiểu cố định mà mỗi kiểu mang cấu trúc dữ liệu riêng** (`Card` có `brand`/`last4`, `Cod` có `address`).

Khi bạn dùng **pattern matching `switch` (Java 21)** trên `PaymentMethod` **mà không có nhánh `default`**, `javac` đối chiếu toàn bộ danh sách `permits`. Sơ đồ dưới đây cho thấy lợi ích ngay khoảnh khắc đội thêm `Installment`:

```flow
title: Compiler chặn thiếu nhánh khi thêm biến thể mới vào sealed interface
actors: Dev (thêm Installment), PaymentMethod (sealed), javac (Java 21), JVM (runtime)
Dev (thêm Installment) -> PaymentMethod (sealed): thêm record Installment vào permits
Dev (thêm Installment) -> javac (Java 21): chạy mvn compile | Hàm calculateFee() chưa có case Installment.
javac (Java 21) -> PaymentMethod (sealed): đọc danh sách permits (4 kiểu)
javac (Java 21) -> javac (Java 21): kiểm tra switch không có default | Chỉ thấy 3 case: Card, Wallet, Cod.
javac (Java 21) -x Dev (thêm Installment): LỖI BIÊN DỊCH: switch expression does not cover all possible input values
note: Nếu JAR chứa switch không được biên dịch lại cùng PaymentMethod, nhánh ẩn của javac sẽ ném MatchException lúc chạy.
```

Ba quy tắc quan trọng của `switch` Java 21 cần nhớ:

1. **Không viết `default` khi `switch` trên `sealed`:** Có `default` thì mọi kiểu mới đều chui lọt vào đó và mất hoàn toàn bảo vệ từ compiler.
2. **Thứ tự nhánh có điều kiện `when`:** Nhánh có bảo vệ (`case Card c when c.brand().equals("AMEX")`) bắt buộc đứng **trước** nhánh tổng quát (`case Card c`), nếu ngược lại compiler báo lỗi *dominated case*.
3. **Xử lý `null` tường minh:** `switch` trên `null` mặc định ném `NullPointerException` kể cả khi có `default`; từ Java 21 có thể viết `case null -> ...` (hoặc `case null, default -> ...`). Ngoài ra, **record pattern** (`case Cod(String address)`) không bao giờ khớp `null`.

### 2.2 Refactor `PaymentMethod` với `record` + `sealed` + `switch` và Unit Test

Một `record` (Java 16) tự sinh constructor, các method đọc dữ liệu (`brand()`, `last4()` — không có tiền tố `get`), `equals`, `hashCode`, `toString` với mọi field là `final` (không giống Lombok `@Data` vốn sinh setter mutable — xem [Lớp Object, equals/hashCode](java-core-essentials)). Bạn vẫn viết được method nghiệp vụ, field `static` và kiểm tra đầu vào ngay trong **compact constructor**:

```java
public sealed interface PaymentMethod permits Card, Wallet, Cod {}

public record Card(String brand, String last4) implements PaymentMethod {
    public Card { // compact constructor: validate ngay lúc tạo
        Objects.requireNonNull(brand, "brand");
        if (last4 == null || last4.length() != 4) {
            throw new IllegalArgumentException("last4 phải gồm đúng 4 chữ số");
        }
    }
}

public record Wallet(String provider, String phone) implements PaymentMethod {}
public record Cod(String address) implements PaymentMethod {}
```

Hàm tính phí sau khi refactor sang Java 21 — vừa tách dữ liệu bằng **record pattern** (`case Cod(String address)`), vừa đảm bảo đủ 100% trường hợp lúc biên dịch:

```java
public long calculateFee(PaymentMethod method, long amount) {
    return switch (method) {
        case Card c when c.brand().equals("AMEX") -> amount * 3 / 100;
        case Card c                               -> amount * 2 / 100;
        case Wallet w                             -> 1_000;
        case Cod(String address)                  -> address.startsWith("Hà Nội") ? 15_000 : 25_000;
    }; // không có default: thêm kiểu con mới mà quên xử lý sẽ hỏng build ngay
}
```

Unit test JUnit 5 kiểm chứng gọn nhẹ các nhánh và validate trong compact constructor:

```java
@Test
void calculatesFeeForEveryPaymentVariantAndValidatesCard() {
    assertThat(calculateFee(new Card("AMEX", "4242"), 1_000_000)).isEqualTo(30_000);
    assertThat(calculateFee(new Card("VISA", "4242"), 1_000_000)).isEqualTo(20_000);
    assertThat(calculateFee(new Wallet("MOMO", "0901"), 500_000)).isEqualTo(1_000);
    assertThat(calculateFee(new Cod("Hà Nội, Cầu Giấy"), 300_000)).isEqualTo(15_000);
    assertThatThrownBy(() -> new Card("VISA", "12")).isInstanceOf(IllegalArgumentException.class);
}
```

## 3. Stream API thực chiến: Lazy, `Spliterator` và bẫy `parallelStream()`

Mục này giải thích vì sao Stream chạy theo chiều dọc, cách viết truy vấn tổng hợp tránh boxing và vì sao `parallelStream()` thường làm chậm hoặc nghẽn cả hệ thống Spring Boot.

### 3.1 Stream chạy theo chiều dọc (Lazy) và dừng sớm (Short-circuit)

Xét pipeline tìm 2 đơn hàng đầu tiên trên 1 triệu đồng:

```java
List<String> firstTwo = orders.stream()
        .filter(o -> o.totalVnd() > 1_000_000) // intermediate: chỉ ghi nhận bước
        .map(Order::id)                        // intermediate: chưa chạy
        .limit(2)                              // short-circuiting intermediate
        .toList();                             // terminal (Java 16+): kích hoạt pipeline
```

Stream **không** lọc toàn bộ 10.000 đơn trước rồi mới `map` toàn bộ. Mọi phần tử đi **dọc hết chuỗi** từng cái một nhờ cơ chế kéo từ terminal operation:

```flow
title: Stream chạy dọc từng phần tử và dừng sớm tại limit(2)
actors: orders (Source), filter (> 1M), map (Order::id), limit(2) / toList()
limit(2) / toList() -> orders (Source): kéo phần tử kế tiếp | Terminal toList() kích hoạt cả chuỗi.
orders (Source) -> filter (> 1M): Đơn #1 (500k)
filter (> 1M) -> filter (> 1M): loại Đơn #1 | Không bao giờ chạm tới map().
orders (Source) -> filter (> 1M): Đơn #2 (2 triệu)
filter (> 1M) -> map (Order::id): Đơn #2 đạt -> map thành "ORD-2"
map (Order::id) -> limit(2) / toList(): "ORD-2" (đã gom 1/2)
orders (Source) -> filter (> 1M): Đơn #3 (1,5 triệu)
filter (> 1M) -> map (Order::id): Đơn #3 đạt -> map thành "ORD-3"
map (Order::id) -> limit(2) / toList(): "ORD-3" (đủ 2/2 -> STOP!) | Short-circuit ngắt ngay pipeline.
note: Đơn #4 đến Đơn #10.000 hoàn toàn không bị đụng tới.
```

Bốn chi tiết cơ chế bên dưới quyết định hiệu năng và tính đúng đắn:

1. **Không có terminal operation thì không gì chạy** — kể cả `peek(...)` gắn vào để debug. Mỗi Stream chỉ dùng **một lần**; gọi terminal lần thứ hai ném `IllegalStateException`.
2. **Stateless vs Stateful:** `filter`, `map` xử lý độc lập từng phần tử; `sorted` và `distinct` là **stateful** (phải gom đủ phần tử trước khi phát tiếp). Đặt `sorted()` trước `limit(10)` vẫn phải sắp xếp toàn bộ danh sách.
3. **`Spliterator` và tối ưu `count()` từ Java 9:** Nguồn dữ liệu mang các đặc tính `SIZED`, `ORDERED`, `DISTINCT`, `SORTED`. Nếu pipeline giữ nguyên `SIZED` (ví dụ `list.stream().map(...).count()`), từ Java 9 `count()` trả thẳng kích thước mà **không chạy `map` hay `peek`**. Tuyệt đối không đặt side-effect trong `map`/`peek`.
4. **Tránh boxing & hiểu lambda dưới bytecode:** Dùng `mapToLong(Order::totalVnd).sum()` (`IntStream`, `LongStream`, `DoubleStream`) thay cho `map(...).reduce(0L, Long::sum)` để tránh boxing hàng trăm nghìn object `Long`. Dưới bytecode, lambda không tạo file `.class` ẩn danh mà biên dịch thành method `private` (`lambda$...$0`) + lệnh `invokedynamic` (`LambdaMetafactory`): lambda không bắt biến được HotSpot tái sử dụng một instance duy nhất; lambda có bắt biến cục bộ (`effectively final`) cấp phát object mang bản sao giá trị.

### 3.2 Các mẫu Stream thực chiến: `groupingBy`, `teeing` và chia lô (Java 21 → 24)

**1. Báo cáo doanh thu theo danh mục (`flatMap` + `groupingBy` + `summingLong`):**

```java
Map<String, Long> revenueByCategory = orders.stream()
        .filter(o -> o.status() == OrderStatus.PAID)
        .filter(o -> o.paidAt().atZone(VN).toLocalDate().equals(today))
        .flatMap(o -> o.lines().stream())                 // trải phẳng đơn -> các dòng hàng
        .collect(Collectors.groupingBy(
                OrderLine::category,
                Collectors.summingLong(OrderLine::amountVnd)));

List<Map.Entry<String, Long>> topCategories = revenueByCategory.entrySet().stream()
        .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
        .toList();                                        // Java 16+: trả list BẤT BIẾN
```

Lưu ý: `Stream.toList()` trả list không sửa được (khác `Collectors.toList()`). Nếu cần thêm/xóa phần tử sau đó, viết rõ `.collect(Collectors.toCollection(ArrayList::new))`.

**2. Tính nhiều chỉ số trong đúng 1 lần duyệt với `Collectors.teeing` (Java 12+):** Thay vì duyệt `orders` hai lần để lấy số đơn và tổng tiền, `teeing` đẩy mỗi phần tử vào hai collector song song rồi gộp bằng constructor record (hoặc dùng `mapToLong(...).summaryStatistics()` nếu chỉ cần count/sum/min/max/avg):

```java
record PaidSummary(long count, long totalVnd) {
    long averageVnd() { return count == 0 ? 0 : totalVnd / count; }
}

PaidSummary summary = orders.stream()
        .filter(o -> o.status() == OrderStatus.PAID)
        .collect(Collectors.teeing(
                Collectors.counting(),
                Collectors.summingLong(Order::totalVnd),
                PaidSummary::new));
```

**3. Chia lô gửi sang hệ thống kế toán:** Từ **Java 24 (Stream Gatherers — JEP 485)**, bạn có thể dùng `Gatherers.windowFixed(100)` (cùng `windowSliding`, `fold`, `scan`, `mapConcurrent`):

```java
// Java 24+: Gatherers.windowFixed chia Stream<Order> thành Stream<List<Order>>
orders.stream()
        .filter(o -> o.status() == OrderStatus.PAID)
        .gather(Gatherers.windowFixed(100))
        .forEach(accountingClient::sendBatch);
```

Trên **Java 21**, chia lô từ `List<Order>` gọn nhẹ bằng `IntStream.range` + `subList` (nhớ `subList` chỉ là view nên không sửa list gốc khi đang duyệt):

```java
int batchSize = 100;
IntStream.range(0, (paidOrders.size() + batchSize - 1) / batchSize)
        .mapToObj(i -> paidOrders.subList(
                i * batchSize, Math.min(paidOrders.size(), (i + 1) * batchSize)))
        .forEach(accountingClient::sendBatch);
```

### 3.3 `parallelStream()` chạy ở đâu và vì sao dễ làm nghẽn cả JVM?

`parallelStream()` tách dữ liệu qua `Spliterator.trySplit()` (`ArrayList`/mảng chia đều và rẻ; `LinkedList`, `Stream.iterate`, `Files.lines` chia rất kém), chạy song song trên **`ForkJoinPool.commonPool()`** (mặc định số thread = `số CPU - 1`, dùng chung toàn JVM với mọi `CompletableFuture.supplyAsync()` không truyền executor) rồi gộp kết quả qua hàm *combiner*.

Sơ đồ dưới đây minh họa sự cố kinh điển khi một dev bật `parallelStream()` để gọi HTTP tồn kho:

```flow
title: parallelStream() gọi I/O làm cạn kiệt ForkJoinPool.commonPool()
actors: InventorySync, commonPool (CPU-1 thread), Stock API (HTTP), EmailAsync (CompletableFuture)
InventorySync -> commonPool (CPU-1 thread): products.parallelStream().map(callStockApi)
commonPool (CPU-1 thread) -> Stock API (HTTP): chiếm toàn bộ worker thread chờ socket | Mỗi request HTTP mất 300 ms.
EmailAsync -> commonPool (CPU-1 thread): CompletableFuture.supplyAsync(sendEmail) | Dùng chung commonPool vì không truyền executor.
commonPool (CPU-1 thread) -> commonPool (CPU-1 thread): không còn worker rảnh -> xếp hàng chờ!
Stock API (HTTP) --> commonPool (CPU-1 thread): phản hồi sau 300 ms
commonPool (CPU-1 thread) -x EmailAsync: độ trễ tăng vọt ở tính năng không liên quan
note: Với I/O song song, dùng Virtual Thread (Java 21) hoặc ExecutorService riêng thay vì parallelStream().
```

Quy tắc thực chiến với `parallelStream()`: chỉ cân nhắc khi (1) tác vụ thuần **CPU-bound**, (2) tập dữ liệu đủ lớn (`N × chi phí mỗi phần tử` cỡ hàng trăm nghìn thao tác trở lên), (3) nguồn dễ chia (`ArrayList`/mảng), (4) không phụ thuộc thứ tự (ưu tiên `findAny`/`unordered()` thay vì `findFirst`/`limit`) và (5) **đã đo benchmark thật**. Mẹo bọc `customForkJoinPool.submit(() -> list.parallelStream()...)` không được API Stream cam kết chính thức; khi cần cô lập thread pool cho tác vụ bất đồng bộ, hãy dùng `ExecutorService` riêng với `CompletableFuture` hoặc Virtual Thread (xem [Concurrency toolkit](java-concurrency-toolkit)).

## 4. `Optional` đúng chỗ và tiện ích Java 10–21 dùng hằng ngày

### 4.1 Bốn quy tắc dùng `Optional` không gây tác dụng phụ

`Optional<T>` (Java 8) sinh ra làm **kiểu trả về** của method có thể không có giá trị, buộc nơi gọi phải xử lý trường hợp vắng mặt:

```java
long discount = voucherRepo.findActive(code)
        .filter(v -> v.minOrderVnd() <= order.totalVnd())
        .map(v -> v.discountFor(order))
        .orElse(0L);

// Khi mặc định tốn chi phí gọi DB/HTTP: BẮT BUỘC dùng orElseGet (lazy), KHÔNG dùng orElse!
PricingPolicy policy = policyCache.find(customerId)
        .orElseGet(() -> policyRepo.loadDefaultFromDb());
```

Bốn luật cần giữ khi dùng `Optional`:

1. **`orElse(x)` luôn tính `x`, `orElseGet(() -> x)` chỉ tính khi rỗng:** Viết `.orElse(loadDefaultFromDb())` sẽ query DB ở **mọi lần gọi** dù cache đã hit!
2. **Không dùng `Optional` làm field của entity/DTO, tham số method hay phần tử collection:** Nó không `Serializable`, tốn thêm một lớp bọc object và ép bên gọi bọc `Optional.of(...)` vô ích.
3. **Không gọi `.get()` trần:** Nếu vắng mặt là lỗi, gọi `.orElseThrow()` (Java 10+) hoặc `.orElseThrow(() -> new VoucherNotFoundException(code))`.
4. **Không trả `Optional<List<Order>>`:** Trả thẳng `List.of()` (danh sách rỗng).

### 4.2 `var`, Text Block và `SequencedCollection` (Java 10 → 21)

```java
var paidOrders = new ArrayList<Order>();   // Java 10: chỉ dùng var khi vế phải lộ rõ kiểu

String sql = """
        SELECT id, total_vnd
        FROM orders
        WHERE status = 'PAID' AND paid_at >= ?
        """;                               // Java 15: text block cho SQL/JSON dễ đọc

if (!paidOrders.isEmpty()) {
    Order newest = paidOrders.getLast();   // Java 21: SequencedCollection (ném NoSuchElementException nếu rỗng!)
    List<Order> reverseView = paidOrders.reversed(); // view đảo ngược O(1), không copy list
}
```

Tránh viết `var data = orderService.process(req);` vì người review PR không biết `data` thuộc kiểu gì nếu không mở IDE.

## 5. Bẫy thường gặp và over-engineering

Các lỗi này thường dễ qua review vì code trông ngắn và "hiện đại".

### 5.1 Dùng `parallelStream()` để gọi HTTP/DB hoặc xử lý danh sách nhỏ

- **Triệu chứng:** Tính năng gửi email, cập nhật cache hay `CompletableFuture` ở chỗ khác đột ngột chậm theo khi job dùng `parallelStream()` chạy; hoặc chạy song song 50 phần tử còn chậm hơn tuần tự.
- **Nguyên nhân:** `parallelStream()` khóa cứng các worker ít ỏi của `ForkJoinPool.commonPool()` để chờ I/O, hoặc tốn chi phí chia/gộp lớn hơn bản thân phép tính.
- **Cách phát hiện:** Chụp thread dump thấy các thread `ForkJoinPool.commonPool-worker-*` đang ở trạng thái `RUNNABLE`/`WAITING` trong socket read hoặc JDBC.
- **Cách sửa:** Chuyển I/O sang Virtual Thread hoặc `ExecutorService` riêng có giới hạn; chỉ dùng `parallelStream()` cho CPU-bound lớn sau khi đo.

:::pitfall Sửa `ArrayList` bên ngoài trong `parallelStream().forEach(...)`
`list.parallelStream().forEach(x -> result.add(x))` trên `ArrayList` thường gây mất phần tử ngẫu nhiên hoặc ném `ArrayIndexOutOfBoundsException` vì `ArrayList` không thread-safe. Luôn gom kết quả bằng `.toList()` hoặc `.collect(...)`.
:::

### 5.2 Tái sử dụng một biến `Stream` hai lần

- **Triệu chứng:** `IllegalStateException: stream has already been operated upon or closed`.
- **Nguyên nhân:** Lưu `Stream<Order> s = orders.stream().filter(...)` vào biến rồi gọi `s.count()` xong lại gọi `s.toList()`.
- **Cách phát hiện:** Tìm các biến hoặc tham số method có kiểu `Stream<T>` được tham chiếu hơn một lần.
- **Cách sửa:** Lưu nguồn `List<Order>`, dùng `Collectors.teeing` cho hai phép tổng hợp trong một lượt, hoặc dùng `Supplier<Stream<Order>>`.

### 5.3 Dùng `record` làm JPA `@Entity`

- **Triệu chứng:** Hibernate báo lỗi không khởi tạo được proxy/entity hoặc không phát hiện thay đổi field (*dirty checking*).
- **Nguyên nhân:** Đặc tả JPA yêu cầu entity có constructor không tham số, không `final` (để sinh proxy) và field mutable; `record` là `final` với mọi component `final`.
- **Cách phát hiện:** Tìm `@Entity` gắn trực tiếp lên khai báo `record`.
- **Cách sửa:** Giữ `@Entity` là class thường; dùng `record` cho DTO request/response, domain event và Spring Data JPA constructor projection (`select new ...`).

### 5.4 Đặt nhánh `default` trong `switch` trên kiểu `sealed` (hoặc ép mọi vòng `for` thành Stream)

- **Triệu chứng:** Thêm biến thể mới vào `sealed interface` nhưng build vẫn xanh và chạy sai nghiệp vụ; hoặc một chuỗi Stream dài 15 dòng lồng `flatMap`/`Optional` khó debug hơn hẳn vòng `for` 6 dòng.
- **Nguyên nhân:** Nhánh `default` nuốt mọi kiểu mới nên compiler tắt kiểm tra exhaustive; hoặc over-engineering biến mọi vòng lặp có `break`/nhiều trạng thái sang Stream.
- **Cách phát hiện:** Review các khối `switch` trên `sealed`/`enum` có nhánh `default`, và các chuỗi Stream dài phải đọc đi đọc lại nhiều lần mới hiểu.
- **Cách sửa:** Bỏ `default` trên `sealed` để compiler bảo vệ; quay lại vòng `for` khi logic có nhiều nhánh rẽ, `break` sớm phức tạp hoặc hot-path cực nhạy hiệu năng.

## 6. Trade-off, vận hành production và khi nào không dùng

| Tình huống | Nên chọn | Lý do chính |
|---|---|---|
| Lọc, biến đổi, gom nhóm rõ ràng | **Stream API** | Khai báo ngắn gọn, ít biến tạm |
| Nhiều `break`/`continue`, cần checked exception hoặc hot-path mảng nguyên thủy | **Vòng `for`** (hoặc `IntStream`) | Dễ debug, không tốn boxing/lambda overhead |
| CPU-bound lớn (≥ vài chục nghìn phần tử), không trạng thái chung | **`parallelStream()`** (sau khi đo) | Tận dụng đa nhân khi nguồn dễ chia (`ArrayList`) |
| Gọi HTTP / DB song song | **Virtual Thread / Executor riêng** | Không làm nghẽn `ForkJoinPool.commonPool()` |
| DTO, value object, event, JPA projection | **`record`** | Bất biến, tự sinh đúng hợp đồng `equals`/`hashCode` |
| JPA `@Entity` | **Class thường** | Hibernate cần constructor rỗng và field mutable |
| Tập biến thể đóng, biết trước (`PaymentMethod`) | **`sealed` + `switch`** | Compiler bắt lỗi thiếu case ngay lúc build |
| Hệ thống plugin / biến thể mở rộng liên tục | **Interface thường + đa hình** | `sealed` khóa kín, không cho module ngoài cài đặt |

**Ba dấu hiệu cần để ý khi vận hành Java 17→21 trên production:**

- **Thread dump có nhiều `ForkJoinPool.commonPool-worker-*` chờ I/O:** Truy tìm ngay `parallelStream()` hoặc `CompletableFuture.supplyAsync()` quên truyền executor.
- **CPU profiler (async-profiler / JFR) báo nóng ở `Long.valueOf` / `Integer.valueOf`:** Stream trên tập lớn đang boxing số nguyên thủy — chuyển sang `mapToLong` / `IntStream`.
- **Lỗi khởi động sau khi nâng JDK 17 lên 21:** Kiểm tra và nâng phiên bản các thư viện thao tác bytecode (Lombok, Mockito, ByteBuddy, JaCoCo) rồi chạy lại toàn bộ bộ test.

Cây quyết định nhanh chọn tính năng Java hiện đại:

```text
Cần mô hình hóa dữ liệu hay xử lý tập hợp?
├─ Dữ liệu bất biến (DTO, event, value object) -> record (KHÔNG cho JPA @Entity)
├─ Tập biến thể đóng, mỗi loại dữ liệu khác    -> sealed interface + switch (bỏ default)
├─ Tập biến thể mở, thêm plugin về sau         -> interface thường + đa hình (OCP)
└─ Duyệt / biến đổi tập hợp
   ├─ Lọc, map, group tuyến tính               -> Stream (+ mapToLong nếu số)
   ├─ Nhiều nhánh break, trạng thái phức tạp   -> vòng for truyền thống
   └─ Gọi I/O song song                        -> Virtual Thread / Executor riêng
```

## 7. Checklist khi Review PR

Sáu điểm kiểm tra nhanh khi review code Java 17/21 trong team:

- **Có `parallelStream()` gọi HTTP, DB, Redis hoặc chạy trên list nhỏ / `LinkedList` không?** Yêu cầu chuyển sang `stream()` tuần tự hoặc Virtual Thread / `ExecutorService` riêng.
- **Có `switch` trên `sealed interface` (hoặc `enum`) nhưng lại gắn nhánh `default` không?** Đề nghị bỏ `default` để compiler bắt thiếu case khi thêm biến thể mới.
- **Có gọi `Optional.orElse(heavyMethod())` thay vì `orElseGet(() -> heavyMethod())`, hoặc dùng `Optional` làm field/tham số/return `Optional<List<T>>` không?**
- **Có đặt side-effect trong `Stream.peek()` / `map()`, sửa collection bên ngoài trong `forEach`, hay dùng `Stream.toList()` rồi truyền vào chỗ gọi `.add()`/`.sort()` không?**
- **Có gắn `@Entity` lên `record`, hoặc dùng `var` ở chỗ vế phải không lộ rõ kiểu không?**
- **Có tính tổng/min/max số nguyên lớn bằng `map(...).reduce(...)` gây boxing thay vì `mapToLong(...)` không?**

## 8. Góc phỏng vấn

Phỏng vấn Java 17/21 không kiểm tra học thuộc cú pháp mà đánh giá bạn có hiểu **cơ chế lazy / commonPool của Stream** và **giá trị kiểm tra lúc biên dịch của `sealed` + `switch`** hay không.

:::interview "Stream API: lazy evaluation, intermediate và terminal operation hoạt động thế nào? Khi nào dùng `parallelStream()`?"
**Trả lời thực chiến:**
- **Intermediate operation** (`filter`, `map`, `sorted`) chỉ xây dựng pipeline và trả về Stream mới; **terminal operation** (`toList`, `collect`, `sum`) mới kích hoạt thực thi. Dữ liệu chảy **theo chiều dọc từng phần tử**, nên các bước short-circuit như `limit`, `findFirst`, `anyMatch` dừng sớm ngay khi đủ kết quả.
- **Stateless vs Stateful:** `filter`/`map` xử lý độc lập; `sorted`/`distinct` phải gom hết dữ liệu trước khi phát tiếp. Stream chỉ dùng được một lần (dùng lại ném `IllegalStateException`), và với số nguyên thủy nên dùng `mapToLong`/`IntStream` để tránh boxing.
- **`parallelStream()`** chia dữ liệu qua `Spliterator` và chạy trên **`ForkJoinPool.commonPool()`** (số thread = CPU − 1) dùng chung toàn JVM. Chỉ nên dùng khi tác vụ thuần **CPU-bound**, tập dữ liệu đủ lớn, nguồn dễ chia (`ArrayList`/mảng), không sửa trạng thái bên ngoài và đã benchmark thực tế.

**Follow-up hay gặp:**
- *"`peek()` có chạy nếu không có terminal operation — hoặc khi kết thúc bằng `count()` không?"* → Không có terminal thì `peek()` không chạy; thậm chí từ Java 9, nếu pipeline giữ đặc tính `SIZED` (ví dụ `list.stream().peek(...).count()`), `count()` tính thẳng từ kích thước nguồn nên cũng bỏ qua luôn `peek()`.
- *"Có cách nào ép `parallelStream()` chạy trên `ForkJoinPool` riêng không, và có nên dùng không?"* → Có thể bọc trong `customPool.submit(() -> list.parallelStream()...).get()`, nhưng tài liệu API của Stream không cam kết hành vi này; cách chuẩn và kiểm soát chắc chắn là dùng `ExecutorService` riêng với `CompletableFuture` hoặc Virtual Thread cho I/O.
- *"Dùng `Collectors.groupingBy` kèm downstream collector trong thực tế thế nào?"* → Ví dụ `Collectors.groupingBy(OrderLine::category, Collectors.summingLong(OrderLine::amountVnd))` để vừa nhóm theo danh mục vừa cộng dồn tổng tiền trong một lượt duyệt thay vì gom ra `List` rồi duyệt lại.

**Bị trừ điểm:** Nói "Stream luôn nhanh hơn vòng `for`", dùng `parallelStream()` để gọi API/DB, hoặc `.forEach(x -> externalArrayList.add(x))`.
:::

:::interview "`record`, `sealed` class và pattern matching (Java 17/21) giải quyết vấn đề gì?"
**Trả lời thực chiến:**
- **`record` (Java 16):** Class bất biến chuyên chứa dữ liệu, tự sinh constructor, accessor, `equals`, `hashCode`, `toString`, hỗ trợ validate ở compact constructor. Phù hợp cho DTO, value object, event, Spring Data projection; **không** dùng cho JPA `@Entity`.
- **`sealed` (Java 17):** Khóa cứng danh sách kiểu con được phép (`permits`); mỗi kiểu con phải là `final`, `sealed` hoặc `non-sealed` (`record` tự là `final`).
- **Pattern matching `switch` (Java 21):** Vừa kiểm tra kiểu, tách field bằng record pattern (`case Cod(String address)`), lọc bằng `when`, và đặc biệt compiler kiểm tra **exhaustive** trên kiểu `sealed`. Thêm một biến thể mới mà quên xử lý sẽ báo lỗi biên dịch ngay thay vì âm thầm chạy sai như chuỗi `if-instanceof`.

**Follow-up hay gặp:**
- *"`sealed interface` khác `enum` ở đâu và khi nào chọn cái nào?"* → `enum` là tập **giá trị** cố định (mọi hằng số dùng chung cấu trúc); `sealed` là tập **kiểu** cố định mà mỗi kiểu mang dữ liệu riêng biệt (như `Card` mang `brand`/`last4`, còn `Cod` mang `address`).
- *"Vì sao không dùng `record` làm JPA `@Entity`? Và `record` có thể có method hay field `static` không?"* → Hibernate/JPA yêu cầu entity có constructor rỗng, class không `final` (cho proxy) và field mutable để dirty checking — đều trái ngược với `record`. Ngược lại, `record` hoàn toàn có thể khai báo method instance, method `static`, field `static` và implement interface bình thường.

**Bị trừ điểm:** Đặt nhánh `default` trong `switch` trên kiểu `sealed` rồi tưởng compiler vẫn kiểm tra đủ, hoặc ví `record` giống hệt Lombok `@Data` (bỏ qua tính bất biến không có setter).
:::

## Key takeaways

- Bộ ba `record` + `sealed` + pattern matching `switch` (Java 17→21) giúp compiler bắt lỗi thiếu trường hợp ngay lúc build — nhớ bỏ nhánh `default` trên `sealed`.
- `record` bất biến lý tưởng cho DTO, value object và Spring Data projection, nhưng không dùng làm JPA `@Entity`.
- Stream chạy lazy theo chiều dọc từng phần tử nên `limit`/`findFirst` dừng sớm; dùng `mapToLong`/`IntStream` tránh boxing và không đặt side-effect trong `peek`/`map`.
- `parallelStream()` dùng chung `ForkJoinPool.commonPool()`; cấm dùng cho I/O, chỉ dùng cho CPU-bound lớn sau khi đo và không sửa collection ngoài trong `forEach`.
- Với `Optional`, dùng làm kiểu trả về, phân biệt `orElse` (eager) với `orElseGet` (lazy), và sẵn sàng quay về vòng `for` khi Stream làm code rối hơn.
