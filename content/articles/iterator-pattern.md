---
id: art-iterator-pattern
slug: iterator-pattern
title: "Iterator pattern: duyệt dữ liệu mà không lộ cấu trúc bên trong"
summary: "Iterator tách việc duyệt khỏi cấu trúc dữ liệu: Iterable và for-each, fail-fast và ConcurrentModificationException, Iterator đọc theo trang (keyset) cho hàng triệu bản ghi, so với Stream của JPA."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 16
tags: [iterator, behavioral, iterable, for-each, fail-fast, keyset-pagination, stream]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-50, q-design-pattern-51]
relatedArticles: [composite-pattern, factory-method-pattern, visitor-pattern]
---

Mọi vòng `for-each` bạn viết trong Java đều là Iterator pattern: compiler gọi `iterator()`, rồi `hasNext()` và `next()` cho tới hết. Pattern này nghe quá cơ bản để đáng một bài riêng, cho tới khi bạn cần duyệt 8 triệu đơn hàng mà không nạp hết vào bộ nhớ, hoặc gặp `ConcurrentModificationException` khi xoá phần tử trong vòng lặp. Iterator tách **cách duyệt** khỏi **cách lưu trữ**; hiểu nó là hiểu cả hai tình huống trên.

## 1. Tổng quan: Iterator là gì và tại sao cần

Mục này trả lời: vì sao code duyệt dữ liệu không nên biết dữ liệu được lưu thế nào, và Iterator làm điều đó ra sao.

### 1.1 Vấn đề cần giải quyết

Job đối soát cuối tháng của **ShopNow** cần đọc mọi đơn hàng đã giao trong tháng (khoảng 8 triệu đơn) và so với dữ liệu của cổng thanh toán. Phiên bản đầu gọi `orderRepository.findAllDeliveredIn(month)`, trả về `List<Order>`: 8 triệu entity nạp cùng lúc, job bị `OutOfMemoryError`. Phiên bản thứ hai đọc theo trang bằng `OFFSET`, nhưng code đối soát giờ lẫn với logic phân trang (số trang, kích thước, điều kiện dừng), và các trang cuối chậm dần vì `OFFSET 7.900.000` buộc database bỏ qua 7,9 triệu dòng.

Thứ cần là: code đối soát viết `for (Order o : orders)` như bình thường, còn **cách lấy dữ liệu** được giấu ở chỗ khác.

### 1.2 Iterator là gì

**Iterator** là pattern cung cấp cách **duyệt lần lượt** các phần tử của một tập hợp mà **không lộ cấu trúc bên trong** của nó (mảng, danh sách liên kết, cây, hay dữ liệu đọc dần từ database). Tập hợp cung cấp một object **iterator** giữ vị trí hiện tại; client chỉ hỏi "còn không?" và "lấy phần tử kế tiếp".

Hình dung đọc một bộ truyện dài tập: bạn chỉ cần "đọc tập kế tiếp", không cần biết thư viện xếp sách trên kệ nào hay phải gửi từ kho khác tới. Phép so sánh dừng ở chỗ: iterator phần mềm có thể **lấy dữ liệu dần dần** chỉ khi bạn tới phần đó, giống thư viện chỉ mang tới tập kế tiếp khi bạn đọc xong tập trước.

```text
 Code đối soát: for (Order o : orders)      <- chỉ biết Iterable<Order>
                       |
             iterator(): hasNext() / next()
                       |
 Cách lấy thật: mảng | LinkedList | cây | SELECT ... WHERE id > ? LIMIT 1000
```

### 1.3 Dùng để làm gì

- Duyệt mọi collection: Java đưa pattern vào ngôn ngữ qua `Iterable` và vòng `for-each`.
- Duyệt dữ liệu lớn theo trang hoặc theo luồng mà không nạp hết vào bộ nhớ.
- Duyệt cấu trúc phức tạp (cây danh mục) theo thứ tự mong muốn: theo chiều sâu, theo chiều rộng.
- Trong thư viện: `Iterator`, `Spliterator` (nền của Stream), `ResultSet` của JDBC (một dạng iterator), `Page`/`Slice` của Spring Data.

### 1.4 Vì sao chọn Iterator (và khi nào không)

| Cách làm | Bộ nhớ | Code dùng | Hợp khi |
|---|---|---|---|
| Nạp hết vào `List` | Tỉ lệ với số bản ghi | Đơn giản | Vài nghìn bản ghi |
| Phân trang thủ công trong code nghiệp vụ | Một trang | Lẫn logic phân trang | Không nên |
| **Iterator đọc theo trang (keyset)** | Một trang | `for-each` bình thường | Hàng triệu bản ghi, xử lý tuần tự |
| `Stream` của JPA (cursor) | Một phần | Gọn | Trong một transaction, driver hỗ trợ cursor |

**Khi nào không nên tự viết Iterator:** collection có sẵn đã đủ; hoặc Spring Data đã cho `Slice`/`Stream` phù hợp với bạn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Composite pattern](composite-pattern), [Factory Method](factory-method-pattern) (`iterator()` là một factory method).

- **Mục 2**: thuật ngữ.
- **Mục 3**: `for-each` làm gì bên dưới; fail-fast và `ConcurrentModificationException` (có sơ đồ động).
- **Mục 4**: Iterator đọc theo trang bằng keyset; xoá phần tử an toàn khi duyệt.
- **Mục 5–6**: bẫy và so sánh các cách duyệt dữ liệu lớn.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Iterable** | Thứ có thể duyệt; cung cấp `iterator()` | `List<Order>`, `PagedOrders` |
| **Iterator** | Object giữ vị trí duyệt: `hasNext()`, `next()`, `remove()` | `list.iterator()` |
| **Internal / external iteration** | Collection tự duyệt và gọi hàm của bạn (`forEach`, Stream) / bạn tự điều khiển vòng lặp (`for`) | `orders.forEach(...)` / `while (it.hasNext())` |
| **Fail-fast** | Iterator phát hiện collection bị sửa ngoài nó và ném lỗi ngay | `ArrayList`, `HashMap` |
| **Weakly consistent** | Iterator của collection đồng thời: không ném lỗi, có thể thấy hoặc không thấy thay đổi | `ConcurrentHashMap` |
| **Keyset pagination** | Đọc trang kế tiếp bằng điều kiện `id > lastId` thay vì `OFFSET` | `WHERE id > ? ORDER BY id LIMIT 1000` |

**Mô hình tư duy:** iterator là một **con trỏ có trạng thái** tách khỏi dữ liệu. Nhiều iterator có thể duyệt cùng một collection độc lập với nhau; và iterator có thể **lười**, chỉ lấy dữ liệu khi được hỏi.

## 3. Cơ chế hoạt động

### 3.1 `for-each` làm gì bên dưới

Compiler dịch `for (Order o : orders) { ... }` thành một vòng `while` trên iterator:

```flow
title: Vòng for-each được dịch thành lời gọi Iterator
actors: Vòng for-each, orders (Iterable), Iterator
Vòng for-each -> orders (Iterable): iterator() | Factory method: mỗi collection tạo iterator của riêng nó.
orders (Iterable) --> Vòng for-each: Iterator ở vị trí đầu
Vòng for-each -> Iterator: hasNext()
Iterator --> Vòng for-each: true
Vòng for-each -> Iterator: next() | Iterator dịch con trỏ và trả phần tử.
Iterator --> Vòng for-each: Order #1
Vòng for-each -> Vòng for-each: chạy thân vòng lặp với #1
Vòng for-each -> Iterator: hasNext() ... cho tới khi false
```

### 3.2 Fail-fast: sửa collection khi đang duyệt

`ArrayList` đếm số lần bị sửa cấu trúc trong một field `modCount`. Iterator ghi nhớ giá trị đó lúc tạo và kiểm tra lại ở mỗi `next()`:

```flow
title: Xoá phần tử trong for-each: ConcurrentModificationException
actors: Vòng for-each, Iterator (expectedModCount=5), ArrayList (modCount)
Vòng for-each -> Iterator (expectedModCount=5): next()
Iterator (expectedModCount=5) --> Vòng for-each: đơn đã huỷ #3
Vòng for-each -> ArrayList (modCount): list.remove(#3) | Xoá trực tiếp trên list, không qua iterator.
ArrayList (modCount) -> ArrayList (modCount): modCount: 5 -> 6
Vòng for-each -> Iterator (expectedModCount=5): next()
Iterator (expectedModCount=5) -> ArrayList (modCount): modCount còn bằng 5?
ArrayList (modCount) --> Iterator (expectedModCount=5): 6 | Collection đã bị sửa ngoài iterator.
Iterator (expectedModCount=5) -x Vòng for-each: ConcurrentModificationException | Fail-fast: dừng ngay thay vì duyệt sai.
```

Dù tên có chữ "concurrent", lỗi này xảy ra ngay cả với **một thread**. Fail-fast là "nỗ lực tốt nhất", không phải bảo đảm: không nên viết code dựa vào việc nó luôn ném lỗi.

### 3.3 Duyệt ngoài và duyệt trong

Có hai cách để "đi qua mọi phần tử", khác nhau ở **ai điều khiển vòng lặp**:

| | Duyệt ngoài (external) | Duyệt trong (internal) |
|---|---|---|
| Cách viết | `Iterator`: client gọi `hasNext()`, `next()` | `forEach(lambda)`, Stream: collection gọi code của bạn cho từng phần tử |
| Ai điều khiển | Client: dừng khi nào, duyệt hai collection song song | Collection: tự quyết thứ tự, có thể chạy song song |
| Dừng giữa chừng | `break` tự nhiên | Cần thao tác ngắn mạch (`anyMatch`, `limit`), không có `break` |
| Song song | Không tự có | Stream dùng `Spliterator` để chia việc (bài Tính năng Java hiện đại) |

Các tính chất của iterator trong JDK cần nắm:

1. **Một chiều, dùng một lần**: iterator đã đi hết không quay lại được. Muốn duyệt lại, xin iterator mới từ `Iterable`; một `Iterable` tạo được nhiều iterator **độc lập** cùng lúc (mỗi cái giữ vị trí riêng).
2. **Fail-fast hay weakly consistent**: iterator của `ArrayList`, `HashMap` ném `ConcurrentModificationException` khi collection bị sửa ngoài iterator (mục 3.2); iterator của `ConcurrentHashMap` không bao giờ ném, nó duyệt trên trạng thái tại thời điểm đó và có thể thấy hoặc không thấy thay đổi đồng thời; iterator của `CopyOnWriteArrayList` duyệt trên **bản chụp** lúc tạo (bài Collections bên trong).
3. **Java không có `yield`**: iterator lười như `PagedOrders` (mục 4.1) phải tự giữ trạng thái giữa các lần gọi (`lastId`, trang hiện tại, cờ đã hết) thành một máy trạng thái nhỏ, thay vì viết một vòng lặp tự nhiên như generator ở các ngôn ngữ khác.

### 3.4 Iterator giữ tài nguyên

Iterator đọc từ file hay từ cursor database giữ tài nguyên (file handle, connection) suốt thời gian duyệt. Interface `Iterator` **không có `close()`**: nếu code duyệt dừng giữa chừng (`break`, exception), không ai đóng tài nguyên. JDK giải quyết bằng cách trả về `Stream` thay vì `Iterator` cho các nguồn như vậy: `Files.lines(path)` trả một Stream giữ file mở, và Stream cài `AutoCloseable`, nên phải dùng trong try-with-resources. `PagedOrders` ở mục 4.1 tránh được vấn đề này vì mỗi trang là một truy vấn ngắn, không giữ connection giữa các trang; đổi lại, nó không có một góc nhìn nhất quán trên toàn bộ dữ liệu (mục 4.4).

## 4. Sử dụng trong thực tế

### 4.1 Iterator đọc theo trang bằng keyset

`PagedOrders` là một `Iterable`: code đối soát dùng `for-each`, không biết dữ liệu được đọc theo trang.

```java
public class PagedOrders implements Iterable<Order> {
    private final OrderRepository repo; private final YearMonth month; private final int pageSize;

    public PagedOrders(OrderRepository repo, YearMonth month, int pageSize) {
        this.repo = repo; this.month = month; this.pageSize = pageSize;
    }

    @Override
    public Iterator<Order> iterator() {
        return new Iterator<>() {
            private long lastId = 0;
            private Iterator<Order> page = Collections.emptyIterator();
            private boolean exhausted = false;

            public boolean hasNext() {
                if (page.hasNext()) return true;
                if (exhausted) return false;
                List<Order> next = repo.findDeliveredAfterId(month, lastId, pageSize);  // WHERE id > ? ORDER BY id LIMIT ?
                if (next.size() < pageSize) exhausted = true;
                if (next.isEmpty()) return false;
                lastId = next.get(next.size() - 1).id();
                page = next.iterator();
                return true;
            }

            public Order next() {
                if (!hasNext()) throw new NoSuchElementException();
                return page.next();
            }
        };
    }
}

// Code đối soát:
for (Order order : new PagedOrders(repo, YearMonth.of(2026, 10), 1_000)) {
    reconcile(order);
}
```

```flow
title: Iterator lười: chỉ truy vấn trang kế tiếp khi trang hiện tại đã duyệt xong
actors: Job đối soát, PagedOrders iterator, Database
Job đối soát -> PagedOrders iterator: hasNext()
PagedOrders iterator -> Database: WHERE id > 0 ORDER BY id LIMIT 1000 | Trang đầu.
Database --> PagedOrders iterator: 1.000 đơn, id cuối = 18.204
Job đối soát -> PagedOrders iterator: next() x 1.000 | Trả từ trang trong bộ nhớ, không truy vấn.
Job đối soát -> PagedOrders iterator: hasNext()
PagedOrders iterator -> Database: WHERE id > 18.204 ORDER BY id LIMIT 1000 | Keyset: dùng index trên id, không quét lại các trang trước.
Database --> PagedOrders iterator: 1.000 đơn
note: Bộ nhớ luôn chỉ giữ một trang, dù tổng là 8 triệu đơn
```

Keyset giữ tốc độ đều ở mọi trang vì database nhảy thẳng tới `id > lastId` qua index, trong khi `OFFSET n` phải đếm bỏ qua `n` dòng. Nếu xử lý mỗi trang trong một transaction riêng, nhớ xoá persistence context (hoặc đọc DTO thay vì entity) để Hibernate không giữ lại các entity đã đọc.

### 4.2 Xoá phần tử an toàn khi duyệt

Ba cách đúng, thay cho `list.remove()` trong `for-each`:

```java
// 1) Qua chính iterator: cập nhật expectedModCount
Iterator<Order> it = orders.iterator();
while (it.hasNext()) {
    if (it.next().isCancelled()) it.remove();
}

// 2) removeIf (Java 8+): ngắn và rõ ý
orders.removeIf(Order::isCancelled);

// 3) Tạo danh sách mới thay vì sửa danh sách cũ
List<Order> active = orders.stream().filter(o -> !o.isCancelled()).toList();
```

### 4.3 Đưa iterator vào thế giới Stream

Code mới của ShopNow quen dùng Stream. `PagedOrders` chỉ là `Iterable`, nhưng chuyển sang Stream mà vẫn giữ tính lười rất đơn giản:

```java
Stream<Order> orders = StreamSupport.stream(
        new PagedOrders(repo, YearMonth.of(2026, 10), 1_000).spliterator(), false);   // false: tuần tự

long highValueCount = orders
        .filter(o -> o.totalVnd() >= 10_000_000)
        .limit(100)                         // đủ 100 đơn thì dừng: không đọc các trang còn lại
        .count();
```

`Iterable.spliterator()` mặc định bọc iterator, không biết kích thước trước và không chia được để chạy song song hiệu quả; giữ tham số `false`. Vì pipeline Stream chạy theo chiều dọc (bài Tính năng Java hiện đại), `limit(100)` làm iterator ngừng được hỏi `hasNext()`, nên truy vấn trang tiếp theo không bao giờ chạy.

### 4.4 Dữ liệu đổi trong lúc đang duyệt

Job đối soát chạy 40 phút trên 8 triệu đơn. Trong lúc đó, đơn mới được giao (chuyển sang `DELIVERED`) và có thể được thêm vào bảng. Keyset theo `id` đảm bảo **mỗi dòng xuất hiện tối đa một lần**, nhưng không đảm bảo một tập dữ liệu cố định: đơn có `id` lớn hơn vị trí hiện tại mà chuyển sang `DELIVERED` trong lúc chạy sẽ được đếm, đơn có `id` nhỏ hơn thì bị bỏ lỡ. Báo cáo cuối tháng vì vậy phụ thuộc vào thời điểm chạy.

Cách cố định ranh giới: chụp `id` lớn nhất lúc bắt đầu, và chỉ đối soát đơn đã giao **trước** thời điểm đó:

```java
@Override
public Iterator<Order> iterator() {
    long maxId = repo.maxDeliveredId(month);              // chụp ranh giới một lần lúc tạo iterator
    Instant cutoff = Instant.now();
    return new Iterator<>() {
        private long lastId = 0;
        // ... như mục 4.1, nhưng truy vấn:
        // WHERE id > :lastId AND id <= :maxId AND delivered_at < :cutoff ORDER BY id LIMIT :size
    };
}
```

Các lựa chọn và đánh đổi:

| Cách | Nhất quán | Chi phí |
|---|---|---|
| Keyset không ranh giới (mục 4.1) | Không: kết quả phụ thuộc thời điểm | Thấp nhất |
| Keyset có ranh giới `maxId` và `cutoff` | Đủ cho báo cáo theo kỳ đã đóng | Thấp, thêm điều kiện vào truy vấn |
| Một transaction Repeatable Read cho cả job | Tuyệt đối: một snapshot | Giữ snapshot 40 phút, chặn VACUUM (bài MVCC); nên chạy trên replica |

Kiểm chứng bằng test với repository trong bộ nhớ: tạo 2.500 đơn, duyệt với trang 1.000, và **trong lúc duyệt** (sau trang đầu) thêm 10 đơn mới; khẳng định iterator có ranh giới trả đúng 2.500 đơn ban đầu, không trùng lặp, không thiếu.

## 5. Bẫy thường gặp và sự cố

### 5.1 `ConcurrentModificationException` khi xoá trong vòng lặp

- **Triệu chứng:** lỗi ở `next()`, chỉ khi có phần tử cần xoá.
- **Nguyên nhân:** sửa collection không qua iterator (mục 3.2).
- **Cách sửa:** `iterator.remove()`, `removeIf`, hoặc tạo collection mới.

### 5.2 Iterator dùng chung giữa các thread

- **Triệu chứng:** phần tử bị bỏ sót hoặc xử lý hai lần khi nhiều thread cùng gọi `next()`.
- **Nguyên nhân:** iterator có trạng thái và không thread-safe.
- **Cách sửa:** mỗi thread một iterator; muốn chia việc song song thì chia theo khoảng id hoặc dùng `Spliterator`/Stream song song có kiểm soát.

### 5.3 `OFFSET` trên bảng lớn

- **Triệu chứng:** job đọc theo trang chạy nhanh lúc đầu, rất chậm ở cuối; hoặc bỏ sót và trùng bản ghi khi dữ liệu thay đổi trong lúc đọc.
- **Nguyên nhân:** `OFFSET n` phải bỏ qua `n` dòng; dòng mới chèn vào trước vị trí đang đọc làm lệch các trang sau.
- **Cách sửa:** keyset (`WHERE id > lastId ORDER BY id`); khoá sắp xếp phải duy nhất và có index.

:::pitfall Iterator mở tài nguyên mà không đóng
Iterator dựa trên cursor hoặc `Stream` của JPA giữ connection và cursor mở cho tới khi duyệt xong. Bỏ dở vòng lặp (exception, `break`) mà không đóng là rò rỉ connection. Dùng `try-with-resources` với `Stream`, hoặc thiết kế iterator theo trang như mục 4.1 để không giữ tài nguyên giữa các trang.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách duyệt hàng triệu bản ghi | Bộ nhớ | Giữ connection | Tốc độ trang cuối | Ghi chú |
|---|---|---|---|---|
| `findAll()` vào `List` | Toàn bộ | Ngắn | — | OOM |
| `OFFSET`/`LIMIT` | Một trang | Mỗi trang | Chậm dần | Lệch trang khi dữ liệu đổi |
| **Iterator keyset** | Một trang | Mỗi trang | Đều | Cần khoá sắp xếp duy nhất có index |
| `Stream` của JPA (cursor) | Một phần | **Suốt quá trình** | Đều | Cần transaction mở suốt, cấu hình fetch size |

```text
Vài nghìn bản ghi                               -> List bình thường
Hàng triệu bản ghi, xử lý tuần tự, chạy lâu      -> Iterator keyset (mỗi trang một transaction ngắn)
Xử lý nhanh trong một transaction                -> Stream của JPA với fetch size
Cần xoá khi duyệt                                -> iterator.remove() / removeIf
```

## 7. Góc phỏng vấn

:::interview "Iterator pattern là gì? Iterable và for-each hoạt động thế nào?"
Iterator cho phép duyệt lần lượt phần tử mà không lộ cấu trúc bên trong; iterator giữ vị trí và có `hasNext()`/`next()`. `Iterable` cung cấp `iterator()` (một factory method); compiler dịch `for-each` thành vòng `while` gọi `hasNext()` và `next()`. Điểm cộng: iterator có thể lười (đọc dữ liệu dần), nhiều iterator duyệt độc lập; internal iteration (`forEach`, Stream) khác external iteration. Bị trừ điểm: không biết `for-each` dựa trên `Iterator`.
:::

:::interview "Duyệt hàng triệu bản ghi mà không nạp hết vào bộ nhớ: viết Iterator phân trang thế nào, so với Stream của JPA?"
Viết `Iterable` mà iterator chỉ truy vấn trang kế tiếp khi trang hiện tại đã duyệt xong, dùng keyset (`WHERE id > lastId ORDER BY id LIMIT n`) để tốc độ đều và không lệch trang; code nghiệp vụ vẫn dùng `for-each`. Mỗi trang có thể là một transaction ngắn, nhớ xoá persistence context. `Stream` của JPA dùng cursor: gọn, nhưng giữ connection và transaction suốt quá trình, phải đóng bằng `try-with-resources` và chỉnh fetch size. Bị trừ điểm: dùng `OFFSET` cho bảng hàng triệu dòng.
:::

## Key takeaways

- Iterator tách cách duyệt khỏi cách lưu trữ; for-each được dịch thành iterator(), hasNext(), next().
- Iterator có thể lười: chỉ lấy dữ liệu khi được hỏi, giữ bộ nhớ ở mức một trang.
- Duyệt dữ liệu lớn bằng keyset (id > lastId), không dùng OFFSET trên bảng lớn.
- Sửa collection ngoài iterator khi đang duyệt gây ConcurrentModificationException; dùng iterator.remove() hoặc removeIf.
- Iterator không thread-safe; iterator giữ cursor phải được đóng.
