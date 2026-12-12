---
id: art-iterator-pattern
slug: iterator-pattern
title: "Iterator pattern: duyệt dữ liệu mà không lộ cấu trúc bên trong"
summary: "Hiểu sâu Iterator trong Java 21 và Spring Data JPA: cơ chế dịch for-each, fail-fast và ConcurrentModificationException, viết Iterator phân trang keyset duyệt hàng triệu bản ghi và so sánh với JPA Stream."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 20
tags: [iterator, behavioral, iterable, for-each, fail-fast, keyset-pagination, stream]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-50, q-design-pattern-51]
relatedArticles: [composite-pattern, factory-method-pattern, visitor-pattern]
---

Mọi vòng `for (Order o : orders)` bạn viết hằng ngày đều là **Iterator pattern** được compiler Java che giấu gọn gàng phía sau. Pattern này thường bị xem là "quá cơ bản" cho tới ngày job đối soát 8 triệu đơn hàng cuối tháng nổ `OutOfMemoryError`, phân trang `OFFSET 7.900.000` bò mất cả tiếng đồng hồ, hoặc một vòng lặp xoá đơn huỷ bất ngờ ném `ConcurrentModificationException` ngay trên production. Hiểu bản chất Iterator — tách **cách duyệt** khỏi **cách lấy dữ liệu** — giúp bạn xử lý dứt điểm cả hai bài toán này.

*(Đã rành cơ chế dịch `for-each` và `ConcurrentModificationException`? Bạn có thể nhảy thẳng xuống Mục 3 để xem Iterator phân trang keyset cho 8 triệu dòng, cố định ranh giới `maxId`/`cutoff`, cầu nối sang Java Stream và so sánh với `Stream` của Spring Data JPA.)*

## 1. Bài toán thực tế và bản chất của Iterator

### 1.1 Nỗi đau trong codebase thực tế

Job đối soát cuối tháng của **ShopNow** cần duyệt toàn bộ khoảng 8 triệu đơn hàng đã giao trong tháng để so khớp với dữ liệu đối tác thanh toán. Phiên bản đầu gọi thẳng `findAllDeliveredIn(month)` — nạp cùng lúc 8 triệu entity làm JVM sập `OutOfMemoryError`. Phiên bản thứ hai đổi sang phân trang bằng `PageRequest` (`OFFSET`/`LIMIT`):

```java
// TRƯỚC KHI DÙNG ITERATOR KEYSET: logic phân trang trộn vào nghiệp vụ + OFFSET chậm dần
public void reconcileMonth(YearMonth month) {
    int page = 0;
    Page<Order> slice;
    do {
        // Trang cuối chạy OFFSET 7.900.000: DB phải đọc và bỏ qua 7,9 triệu dòng!
        slice = orderRepo.findDeliveredIn(month, PageRequest.of(page++, 1_000));
        for (Order order : slice.getContent()) {
            reconcile(order);
        }
    } while (slice.hasNext());
}
```

Đoạn code trên dính cùng lúc ba nỗi đau: logic nghiệp vụ đối soát bị nhồi lẫn chi tiết phân trang (`page`, `PageRequest`, `hasNext`); trang càng về cuối càng chậm đi theo cấp số cộng vì `OFFSET`; và nếu có dòng mới chèn vào trước vị trí đang đọc, các trang sau bị dịch chuyển gây **bỏ sót hoặc xử lý trùng đơn**.

Thứ bạn thực sự muốn là code nghiệp vụ vẫn chỉ viết gọn một vòng `for (Order o : orders)`, còn chiến lược tải dần từng trang được đóng gói kín ở một nơi khác.

### 1.2 Bản chất và mô hình tư duy

**Iterator** cung cấp cách **duyệt tuần tự** các phần tử của một tập hợp mà **không lộ cấu trúc lưu trữ bên trong** (mảng, danh sách liên kết, cây danh mục hay từng trang dữ liệu đọc dần từ PostgreSQL). Tập hợp cài `Iterable<T>` cung cấp factory method `iterator()` trả về một đối tượng **con trỏ có trạng thái** (`Iterator<T>`) với `hasNext()` và `next()`.

```text
  Code đối soát: for (Order o : orders)   <- chỉ biết Iterable<Order>
                        |
              iterator(): hasNext() / next()
                        |
  Nguồn thật:   Array | LinkedList | Tree | WHERE id > ? LIMIT 1000
```

Ba thuộc tính nền tảng cần nhớ:

- **Nhiều iterator độc lập**: cùng một `Iterable` tạo được nhiều `Iterator` chạy độc lập song song, mỗi cái tự giữ vị trí con trỏ của riêng mình.
- **Lười (lazy evaluation)**: iterator không bắt buộc dữ liệu phải nằm sẵn trong RAM; nó chỉ tải trang kế tiếp đúng khoảnh khắc caller hỏi `hasNext()`.
- **External vs Internal iteration**: vòng `for`/`while` gọi `hasNext()`/`next()` là **external iteration** (bạn chủ động kiểm soát tốc độ, `break` giữa chừng hoặc duyệt 2 nguồn song song); còn `forEach(lambda)` và Java `Stream` là **internal iteration** (thư viện tự điều khiển vòng lặp và gọi lambda của bạn, hỗ trợ chia nhỏ chạy song song qua `Spliterator`).

## 2. Cơ chế `for-each`, Fail-fast và xoá phần tử an toàn

Mục này giải thích chính xác compiler dịch `for-each` ra sao và vì sao thao tác tưởng chừng vô hại `list.remove(x)` trong vòng lặp lại nổ `ConcurrentModificationException` ngay cả khi chỉ có một thread duy nhất.

### 2.1 Cách compiler dịch `for-each` và cơ chế Fail-fast (`modCount`)

Với mọi kiểu cài `Iterable<T>`, compiler dịch `for (Order o : orders)` thành vòng `while` dùng `Iterator` (ngoại lệ duy nhất là mảng `Order[]`, được dịch thành vòng chỉ số `for (int i = 0; i < arr.length; i++)`):

```flow
title: Compiler dịch vòng for-each thành lời gọi Iterable và Iterator
actors: Vòng for-each, orders (Iterable), Iterator
Vòng for-each -> orders (Iterable): iterator() | Factory method tạo con trỏ mới.
orders (Iterable) --> Vòng for-each: Iterator (vị trí đầu)
Vòng for-each -> Iterator: hasNext()
Iterator --> Vòng for-each: true
Vòng for-each -> Iterator: next() | Dịch con trỏ và trả về phần tử hiện tại.
Iterator --> Vòng for-each: Order #1
Vòng for-each -> Vòng for-each: xử lý thân vòng lặp với Order #1
Vòng for-each -> Iterator: lặp lại hasNext() cho tới khi false
```

Các collection chuẩn như `ArrayList`, `HashMap` duy trì bộ đếm cấu trúc nội bộ `modCount`. Khi tạo `Iterator`, nó chụp lại giá trị này vào `expectedModCount`. Nếu bạn sửa cấu trúc collection trực tiếp (thêm/xoá) mà **không đi qua iterator**, lần gọi `next()` tiếp theo phát hiện `modCount != expectedModCount` và ném ngay `ConcurrentModificationException` — đây là cơ chế **fail-fast**:

```flow
title: Sửa collection trực tiếp trong for-each gây ConcurrentModificationException
actors: Vòng for-each, Iterator (expected=5), ArrayList (modCount)
Vòng for-each -> Iterator (expected=5): next()
Iterator (expected=5) --> Vòng for-each: Order #3 (đã huỷ)
Vòng for-each -> ArrayList (modCount): list.remove(Order #3) | Xoá trực tiếp trên list, bỏ qua iterator.
ArrayList (modCount) -> ArrayList (modCount): modCount tăng 5 -> 6
Vòng for-each -> Iterator (expected=5): next()
Iterator (expected=5) -> ArrayList (modCount): modCount còn bằng 5 không?
ArrayList (modCount) --> Iterator (expected=5): không, đang là 6
Iterator (expected=5) -x Vòng for-each: ConcurrentModificationException | Fail-fast xảy ra ngay cả trên 1 thread!
```

Phân biệt ba kiểu iterator trong JDK để tránh hiểu nhầm khi làm việc đa luồng:

- **Fail-fast** (`ArrayList`, `HashMap`): nỗ lực tốt nhất (best-effort) ném `ConcurrentModificationException` khi phát hiện sửa đổi ngoài iterator; không dùng cơ chế này để kiểm soát logic nghiệp vụ.
- **Weakly consistent** (`ConcurrentHashMap`, `ConcurrentLinkedQueue`): không bao giờ ném `ConcurrentModificationException`; có thể thấy hoặc không thấy các cập nhật xảy ra song song sau khi tạo iterator.
- **Snapshot** (`CopyOnWriteArrayList`): duyệt trên bản chụp mảng bất biến tại thời điểm gọi `iterator()`; tuyệt đối không thấy thay đổi mới và không hỗ trợ `it.remove()`.

### 2.2 Ba cách xoá phần tử an toàn khi duyệt

Thay vì `list.remove(o)` bên trong `for-each`, luôn chọn một trong ba cách chuẩn sau:

```java
// 1) Ngắn và rõ ý nhất từ Java 8+: removeIf
orders.removeIf(Order::isCancelled);

// 2) Qua chính iterator (khi vừa duyệt vừa cần làm thêm việc khác)
Iterator<Order> it = orders.iterator();
while (it.hasNext()) {
    Order order = it.next();
    if (order.isCancelled()) {
        auditCancelled(order);
        it.remove(); // tự động đồng bộ expectedModCount = modCount
    }
}

// 3) Không sửa collection gốc: lọc sang danh sách bất biến mới (Java 16+)
List<Order> activeOrders = orders.stream()
    .filter(o -> !o.isCancelled())
    .toList();
```

## 3. Iterator lười phân trang Keyset cho hàng triệu bản ghi và cầu nối JPA Stream

Quay lại bài toán 8 triệu đơn hàng của ShopNow: làm sao giữ bộ nhớ RAM ở mức 1.000 dòng, tốc độ ổn định từ trang đầu tới trang cuối, giữ code nghiệp vụ sạch dạng `for-each` và tránh lỗi lệch dữ liệu khi có đơn mới phát sinh?

### 3.1 Cài đặt `PagedOrders` dùng Keyset Pagination có ranh giới cố định

**Keyset pagination** (còn gọi là seek method) bỏ hoàn toàn `OFFSET`, thay bằng điều kiện so sánh trên khoá sắp xếp duy nhất có index (`WHERE id > :lastId ORDER BY id LIMIT :pageSize`). Nhờ đi thẳng qua B-Tree index, trang thứ 8.000 nhanh ngang trang đầu tiên.

Để kết quả đối soát cuối tháng không bị trôi khi đơn mới liên tục chuyển sang `DELIVERED` trong suốt 40 phút job chạy, ta chụp thêm ranh giới trên (`maxId` và `cutoff`) đúng một lần lúc khởi tạo iterator:

```flow
title: Iterator lười dùng Keyset: chỉ truy vấn trang mới khi hết trang hiện tại
actors: Job đối soát, PagedOrders Iterator, PostgreSQL
Job đối soát -> PagedOrders Iterator: iterator() -> chụp maxId = 9.500.000
Job đối soát -> PagedOrders Iterator: hasNext()
PagedOrders Iterator -> PostgreSQL: WHERE id > 0 AND id <= 9.500.000 LIMIT 1000
PostgreSQL --> PagedOrders Iterator: 1.000 dòng (id cuối = 18.204)
Job đối soát -> PagedOrders Iterator: next() x 1.000 | Đọc trực tiếp trong RAM, không chạm DB.
Job đối soát -> PagedOrders Iterator: hasNext()
PagedOrders Iterator -> PostgreSQL: WHERE id > 18.204 AND id <= 9.500.000 LIMIT 1000 | Nhảy thẳng index, không dùng OFFSET.
PostgreSQL --> PagedOrders Iterator: 1.000 dòng tiếp theo
note: RAM luôn chỉ giữ đúng 1 trang (1.000 dòng) dù tổng bảng là 8 triệu dòng
```

Bản cài đặt gọn gàng bằng Java 21 (lưu ý đọc **DTO `record`** thay vì JPA `@Entity` để tránh Hibernate giữ toàn bộ 8 triệu object trong persistence context):

```java
public record DeliveredOrderRow(long id, String paymentRef, long totalVnd) {}

public record PagedOrders(
    OrderReconcileRepository repo,
    YearMonth month,
    int pageSize
) implements Iterable<DeliveredOrderRow> {

    @Override
    public Iterator<DeliveredOrderRow> iterator() {
        long maxId = repo.maxDeliveredId(month);
        Instant cutoff = Instant.now(); // cố định ranh giới dữ liệu lúc bắt đầu job
        return new Iterator<>() {
            private long lastId = 0;
            private Iterator<DeliveredOrderRow> page = Collections.emptyIterator();
            private boolean exhausted = (maxId == 0);

            @Override
            public boolean hasNext() {
                if (page.hasNext()) return true;
                if (exhausted) return false;
                // WHERE id > :lastId AND id <= :maxId AND delivered_at < :cutoff ORDER BY id LIMIT :size
                List<DeliveredOrderRow> next = repo.findDeliveredSlice(month, lastId, maxId, cutoff, pageSize);
                if (next.size() < pageSize) exhausted = true;
                if (next.isEmpty()) return false;
                lastId = next.getLast().id(); // Java 21 SequencedCollection.getLast()
                page = next.iterator();
                return true;
            }

            @Override
            public DeliveredOrderRow next() {
                if (!hasNext()) throw new NoSuchElementException();
                return page.next();
            }
        };
    }
}
```

Bốn lưu ý thực chiến khi chạy `PagedOrders` trên hệ thống thật:

- **Tránh OOM từ Hibernate 1st-level cache**: ưu tiên query thẳng ra DTO `record` như trên; nếu bắt buộc đọc JPA `@Entity` trong cùng một transaction lớn, bạn phải gọi `entityManager.clear()` sau mỗi trang để Hibernate giải phóng entity cũ khỏi persistence context.
- **Sắp xếp theo cột không duy nhất (như `created_at`)**: dùng khoá tổ hợp `(created_at, id)` với điều kiện `WHERE (created_at, id) > (:lastCreatedAt, :lastId) ORDER BY created_at, id LIMIT :size` (có composite index `(created_at, id)`) để không bao giờ bỏ sót dòng trùng timestamp.
- **Khả năng tạm dừng và chạy tiếp (resumable)**: nếu job sập ở phút thứ 30, bạn chỉ cần lưu checkpoint `lastId` vào DB và khởi chạy lại từ đúng `lastId` đó.
- **Đưa `Iterable` sang thế giới Java `Stream` mà vẫn giữ tính lười**:

```java
Stream<DeliveredOrderRow> stream = StreamSupport.stream(
    new PagedOrders(repo, YearMonth.of(2026, 10), 1_000).spliterator(),
    false // tuần tự: iterator phân trang không chia đôi song song được
);

long highValueCount = stream
    .filter(o -> o.totalVnd() >= 10_000_000)
    .limit(100) // đủ 100 đơn là dừng ngay -> không query các trang DB còn lại
    .count();
```

Kiểm chứng ranh giới dữ liệu bằng JUnit khi có bản ghi mới được chèn vào đúng giữa lúc duyệt:

```java
@Test
void boundedKeysetIteratorIgnoresOrdersInsertedMidTraversal() {
    InMemoryOrderRepo repo = InMemoryOrderRepo.withDeliveredOrders(2_500);
    PagedOrders orders = new PagedOrders(repo, YearMonth.of(2026, 10), 1_000);

    List<Long> seenIds = new ArrayList<>();
    for (DeliveredOrderRow row : orders) {
        seenIds.add(row.id());
        if (seenIds.size() == 1_000) {
            repo.insertNewDeliveredOrders(10); // chèn thêm ngay sau khi hết trang đầu
        }
    }

    assertThat(seenIds).hasSize(2_500).doesNotHaveDuplicates();
}
```

### 3.2 So sánh với `Stream<Order>` (Cursor) của Spring Data JPA

Spring Data JPA cho phép khai báo trực tiếp `Stream<Order> streamDeliveredIn(YearMonth month)` dùng database cursor. Cách này viết rất ít code, nhưng vì `Iterator` không cài `AutoCloseable`, còn `Stream` lại giữ **connection DB, cursor và transaction mở liên tục suốt thời gian duyệt**, bạn buộc phải chú ý ba điều:

```java
@Transactional(readOnly = true) // transaction PHẢI mở suốt thời gian tiêu thụ Stream
public void reconcileWithCursor(YearMonth month) {
    try (Stream<DeliveredOrderRow> stream = orderRepo.streamDeliveredIn(month)) {
        stream.forEach(this::reconcile);
    } // BẮT BUỘC try-with-resources để đóng cursor và trả connection về HikariCP
}
```

Đặc biệt với **PostgreSQL JDBC driver**, nếu bạn quên cấu hình `@QueryHints(@QueryHint(name = HINT_FETCH_SIZE, value = "1000"))` (và tắt auto-commit — `@Transactional` đã lo việc này), driver sẽ lặng lẽ nạp toàn bộ 8 triệu dòng vào RAM trước khi trả phần tử đầu tiên! Ngoài ra, giữ một transaction mở suốt 40 phút vừa dễ dính connection/statement timeout vừa chặn PostgreSQL `VACUUM` dọn dòng chết (MVCC). Vì vậy, job chạy lâu nhiều triệu dòng luôn nên ưu tiên **Keyset Iterator** chạy mỗi trang một transaction ngắn; chỉ dùng JPA `Stream` cho tác vụ xử lý nhanh (vài giây tới vài chục giây) trong một transaction.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Sửa collection trực tiếp khi đang duyệt bằng `for-each`

- **Triệu chứng:** Ứng dụng thỉnh thoảng nổ `ConcurrentModificationException` tại dòng vòng lặp `for`, chỉ xuất hiện khi dữ liệu thực tế có phần tử thoả điều kiện xoá.
- **Nguyên nhân:** Gọi `list.remove(x)` hoặc `map.remove(k)` bên trong vòng `for-each` làm thay đổi `modCount` ngoài tầm kiểm soát của `Iterator`.
- **Cách phát hiện:** Review PR thấy lời gọi `.remove(` hoặc `.add(` tác động lên đúng collection đang được duyệt trong `for (T x : col)`.
- **Cách sửa:** Dùng `col.removeIf(...)`, gọi `it.remove()` qua iterator tường minh, hoặc lọc sang collection mới bằng Stream.

### 4.2 Dùng `OFFSET` cho bảng hàng triệu bản ghi

- **Triệu chứng:** Batch job chạy rất nhanh ở 100 trang đầu nhưng chậm gấp 20–50 lần ở các trang cuối, CPU database tăng vọt; đối soát báo thiếu hoặc trùng bản ghi khi có đơn mới ghi vào bảng.
- **Nguyên nhân:** `OFFSET n` bắt database quét và bỏ qua `n` dòng mỗi lượt truy vấn; đồng thời bản ghi mới chèn vào làm dịch toàn bộ vị trí các trang sau.
- **Cách phát hiện:** Xem slow query log hoặc `EXPLAIN ANALYZE` thấy truy vấn có `OFFSET` hàng trăm nghìn/hàng triệu dòng.
- **Cách sửa:** Chuyển sang keyset pagination (`WHERE id > :lastId ORDER BY id LIMIT :size`) trên khoá duy nhất có index (hoặc khoá tổ hợp `(created_at, id)`).

### 4.3 Quên đóng `Stream` của JPA / `Files.lines()` hoặc quên `entityManager.clear()`

- **Triệu chứng:** HikariCP báo cạn sạch connection (`Connection is not available, request timed out`), hoặc batch job dùng JPA entity vẫn nổ `OutOfMemoryError` dù đã phân trang mỗi lần 1.000 dòng.
- **Nguyên nhân:** `Stream` dựa trên cursor giữ connection DB mở cho tới khi `.close()` được gọi (nếu bỏ dở bằng `break`/exception mà không dùng `try-with-resources`, connection rò rỉ); còn đọc JPA entity qua hàng nghìn trang trong cùng một transaction khiến Hibernate 1st-level cache giữ chặt mọi entity đã đọc.
- **Cách phát hiện:** Metric `hikaricp_connections_active` tăng dính trần; heap dump thấy `StatefulPersistenceContext` / `EntityEntry` chiếm gần hết heap.
- **Cách sửa:** Mọi `Stream` giữ tài nguyên (`JPA Stream`, `Files.lines`) bắt buộc bọc trong `try-with-resources`; với batch job lớn, đọc DTO `record` (không quản lý bởi persistence context) hoặc tách transaction ngắn + gọi `entityManager.clear()` sau mỗi trang.

### 4.4 Chia sẻ một `Iterator` giữa nhiều thread hoặc tự viết `Iterator` thừa

- **Triệu chứng:** Khi dùng chung một `Iterator` cho thread pool, phần tử bị xử lý trùng lặp, bỏ sót hoặc ném `NoSuchElementException`; hoặc tự viết class `Iterator` phức tạp cho một bảng chỉ có 500 dòng.
- **Nguyên nhân:** `Iterator` chứa trạng thái con trỏ mutable (`lastId`, vị trí mảng) nên hoàn toàn không thread-safe; và tự viết bộ duyệt máy trạng thái khi dữ liệu nhỏ là over-engineering.
- **Cách phát hiện:** Thấy field `Iterator` truyền vào nhiều task `ExecutorService`; hoặc thấy custom `Iterable` bọc quanh nguồn dữ liệu nhỏ có thể tải một lần.
- **Cách sửa:** Mỗi thread sở hữu một iterator riêng (hoặc chia khoảng `id` thành các phân đoạn độc lập cho từng worker); chỉ tự viết `PagedOrders` khi dữ liệu lớn cần đọc lười theo trang.

:::pitfall Nhầm lẫn giữa `StreamSupport.stream(iterable.spliterator(), true)` với xử lý song song thật sự
Đặt cờ `parallel = true` cho một `Iterator` tuần tự (không rõ kích thước) không giúp truy vấn DB song song hơn mà còn gây tốn chi phí chia lô giả và mất kiểm soát thread pool chung (`ForkJoinPool.commonPool()`). Muốn chạy song song job đối soát, hãy chia dải `[minId, maxId]` thành các chunk độc lập rồi giao cho từng worker.
:::

## 5. Trade-off và khi nào không dùng

So sánh bốn cách duyệt dữ liệu phổ biến trong backend Java/Spring:

| Cách duyệt dữ liệu | Bộ nhớ RAM | Thời gian giữ DB connection | Tốc độ trang cuối | Lưu ý sống còn |
|---|---|---|---|---|
| `findAll()` vào `List` | Toàn bộ bảng | Ngắn (1 query) | — | Nổ OOM khi bảng lớn |
| `OFFSET` / `LIMIT` | 1 trang | Ngắn (mỗi trang) | Rất chậm | Lệch trang khi có insert mới |
| **Iterator Keyset** | 1 trang | Ngắn (mỗi trang) | **Đều** | Cần khoá duy nhất có index; resumable |
| **JPA `Stream` (cursor)** | Theo fetch size | **Suốt cả quá trình** | Đều | Bắt buộc `try-with-resources` + fetch size |

**Khi nào KHÔNG cần tự viết `Iterator`:**

- Dữ liệu nằm sẵn trong bộ nhớ hoặc chỉ vài nghìn dòng từ DB: dùng `List` và `Stream`/`for-each` chuẩn của JDK.
- Tác vụ đọc nhanh (vài giây) trên bảng trung bình trong cùng một transaction đọc: `Stream` của Spring Data JPA (kèm `try-with-resources` và `HINT_FETCH_SIZE`) gọn hơn tự viết `Iterable`.

Cây quyết định nhanh khi cần duyệt dữ liệu lớn:

```text
Số bản ghi <= vài nghìn?                -> List + for-each / Stream
Hàng triệu bản ghi cần duyệt tuần tự?
  |-- Nhanh (< 30 giây), 1 snapshot     -> JPA Stream (close+fetch)
  |-- Job chạy lâu, cần chạy tiếp       -> Keyset Iterator (DTO +
  |                                        mỗi trang 1 tx + maxId)
  +-- Xoá phần tử khi đang duyệt?       -> removeIf/iterator.remove
```

## 6. Checklist khi Review PR

- **Có lời gọi `list.remove()` / `map.remove()` nằm bên trong vòng `for-each` không?** Nếu có, yêu cầu đổi sang `removeIf()`, `iterator.remove()` hoặc lọc sang list mới.
- **Batch job duyệt bảng lớn có đang dùng `PageRequest` (`OFFSET`) hoặc `findAll()` không?** Với bảng hàng trăm nghìn đến hàng triệu dòng, bắt buộc chuyển sang keyset pagination hoặc cursor.
- **Mọi lời gọi trả về `Stream` gắn tài nguyên (Spring Data JPA `Stream`, `Files.lines`) đã bọc trong `try-with-resources` chưa?** Với PostgreSQL, kiểm tra thêm đã đặt `HINT_FETCH_SIZE` và chạy trong `@Transactional(readOnly = true)` chưa.
- **Job duyệt nhiều trang có đang đọc JPA `@Entity` trong một transaction dài mà quên `entityManager.clear()` không?** Ưu tiên đổi sang đọc DTO `record` để không phình persistence context.
- **Keyset pagination sắp xếp theo cột không duy nhất (như `created_at`) đã ghép thêm tie-breaker `id` và có composite index tương ứng chưa?**

## 7. Góc phỏng vấn

:::interview "Iterator pattern là gì? `Iterable` và vòng `for-each` trong Java hoạt động thế nào?"
**Trả lời mẫu:** **Iterator** tách việc **duyệt tuần tự** các phần tử khỏi **cấu trúc lưu trữ bên trong** (mảng, linked list, cây hay dữ liệu đọc theo trang từ DB). `Iterable<T>` cung cấp factory method `iterator()` trả về một đối tượng `Iterator<T>` giữ vị trí hiện tại với `hasNext()` và `next()`. Khi biên dịch `for (T x : items)` (với `items` cài `Iterable`), compiler dịch thành vòng `while` gọi `items.iterator()`, rồi lặp `hasNext()` và `next()` (riêng mảng được dịch thành vòng chỉ số).

Nhờ thiết kế này: nhiều iterator có thể duyệt độc lập trên cùng một collection, iterator có thể **lười** (chỉ tải dữ liệu khi cần), và ta phân biệt rõ **external iteration** (`for`/`while` — caller điều khiển) với **internal iteration** (`forEach`/Stream — thư viện điều khiển, hỗ trợ chạy song song qua `Spliterator`).

**Follow-up hay gặp:**
- *"Fail-fast iterator là gì? Vì sao chạy 1 thread vẫn gặp `ConcurrentModificationException`?"* → Collection như `ArrayList` giữ bộ đếm sửa cấu trúc `modCount`; iterator chụp lại vào `expectedModCount` lúc khởi tạo. Nếu bạn xoá/thêm trực tiếp lên collection ngoài iterator, `modCount` lệch `expectedModCount` nên `next()` ném ngay `ConcurrentModificationException` dù chỉ có 1 thread. Khắc phục bằng `iterator.remove()` hoặc `removeIf()`. (Ngược lại, `ConcurrentHashMap` dùng iterator *weakly consistent*, không ném lỗi này.)
- *"Viết Iterator đọc dữ liệu theo trang từ database thế nào để giấu logic phân trang?"* → Cài `Iterable<Row>` mà `iterator()` trả về một `Iterator` lười giữ `lastId` và trang hiện tại trong bộ nhớ; mỗi khi trang hiện tại cạn (`!page.hasNext()`), `hasNext()` mới gọi truy vấn `WHERE id > :lastId ORDER BY id LIMIT :size` để nạp trang tiếp theo, giúp code nghiệp vụ vẫn viết `for-each` bình thường.

**Bị trừ điểm:** Không biết `for-each` dịch ra lời gọi `Iterator`; hoặc nhầm `ConcurrentModificationException` chỉ xảy ra khi có nhiều thread.
:::

:::interview "Duyệt hàng triệu bản ghi không nạp hết vào bộ nhớ: viết Iterator phân trang (keyset) thế nào, so với `Stream` của JPA?"
**Trả lời mẫu:** Không dùng `findAll()` (gây `OutOfMemoryError`) và không dùng `OFFSET` (trang cuối rất chậm vì DB phải quét bỏ qua hàng triệu dòng, đồng thời insert mới làm lệch/trùng/sót bản ghi). Có hai cách chuẩn:

1. **Keyset Iterator (`Iterable` lười):** Giữ `lastId`, chỉ truy vấn trang mới (`WHERE id > :lastId ORDER BY id LIMIT :size`) khi trang hiện tại hết, có thể chụp trước `maxId`/`cutoff` để cố định ranh giới báo cáo. Bộ nhớ luôn chỉ giữ 1 trang, mỗi trang chạy 1 transaction ngắn, dễ lưu checkpoint `lastId` để chạy tiếp nếu job dừng giữa chừng.
2. **`Stream` của Spring Data JPA (DB cursor):** Code gọn và giữ 1 snapshot nhất quán, nhưng giữ **connection và transaction mở suốt quá trình duyệt**, bắt buộc bọc trong `try-with-resources` để tránh rò rỉ connection, và trên PostgreSQL phải đặt rõ `fetchSize` kèm tắt auto-commit (trong `@Transactional(readOnly = true)`) thì driver mới thật sự đọc dần.

**Chọn thế nào:** Job chạy lâu nhiều triệu dòng, cần tạm dừng/chạy tiếp → **Keyset Iterator**; xử lý nhanh trong một transaction ngắn → **JPA `Stream`**.

**Follow-up hay gặp:**
- *"Nếu nghiệp vụ bắt buộc sắp xếp theo cột không duy nhất như `created_at` thì làm keyset pagination thế nào?"* → Ghép thêm khoá chính `id` làm tiêu chí phụ (**composite keyset**): `WHERE (created_at, id) > (:lastCreatedAt, :lastId) ORDER BY created_at, id LIMIT :size` kèm composite index `(created_at, id)` để đảm bảo thứ tự toàn phần và không bỏ sót bản ghi trùng timestamp.
- *"Vì sao vẫn có thể bị OOM dù đã phân trang nếu dùng JPA Entity, và khắc phục thế nào?"* → Nếu nhiều trang chạy chung trong một transaction/EntityManager, Hibernate 1st-level cache sẽ giữ tham chiếu mạnh tới mọi entity đã tải lên. Khắc phục bằng cách truy vấn thẳng ra **DTO `record` projection** (không vào persistence context), hoặc chạy mỗi trang một transaction ngắn và gọi `entityManager.clear()` sau mỗi trang.

**Bị trừ điểm:** Đề xuất dùng `OFFSET` / `PageRequest` cho bảng hàng triệu dòng; quên đóng JPA `Stream` bằng `try-with-resources`; hoặc không biết PostgreSQL cần `fetchSize` rõ ràng mới stream thật sự.
:::

## Key takeaways

- Iterator tách cách duyệt khỏi cách lưu trữ; compiler dịch `for-each` trên `Iterable` thành `iterator()`, `hasNext()` và `next()`.
- Sửa collection ngoài iterator khi đang duyệt gây `ConcurrentModificationException` ngay trên 1 thread; dùng `removeIf()` hoặc `iterator.remove()`.
- Duyệt bảng hàng triệu dòng bằng Keyset Iterator (`id > :lastId ORDER BY id LIMIT :size`) giữ RAM ổn định 1 trang và tốc độ đều, tránh `findAll()` và `OFFSET`.
- JPA `Stream` (cursor) gọn nhưng giữ connection và transaction mở suốt quá trình; luôn dùng `try-with-resources`, đặt `fetchSize` và tránh job dài.
- Đọc DTO `record` hoặc gọi `entityManager.clear()` mỗi trang để Hibernate không gây OOM, và tuyệt đối không chia sẻ một `Iterator` giữa nhiều thread.
