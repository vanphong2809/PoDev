---
id: art-java-collections-internals
slug: java-collections-internals
title: "Collections bên trong: ArrayList, HashMap và ConcurrentHashMap"
summary: "Cách chọn đúng Java Collection theo mẫu truy cập, mổ xẻ cơ chế HashMap Java 8+ (spread hash, resize 1-bit, treeify >= 64) và ConcurrentHashMap (CAS, khoá node đầu bucket, tránh check-then-act), kèm kiểm thử và vận hành."
topic: java
subtopic: "Collections"
level: intermediate
readTimeMin: 21
tags: [collections, arraylist, hashmap, concurrenthashmap, treeify, fail-fast]
updatedAt: 2026-12-12
relatedQuestions: [q-java-02, q-java-10, q-java-12]
relatedArticles: [java-core-essentials, java-memory-model, java-generics, java-comparable-comparator]
---

Collection xuất hiện ở mọi dòng code Java backend, nhưng chọn sai cấu trúc hoặc dùng sai trong môi trường đa luồng thường tạo ra những lỗi im lặng khó chịu nhất: API chậm dần theo kích thước dữ liệu, hay số liệu đếm thiếu mà không hề ném một exception nào. "HashMap và ConcurrentHashMap hoạt động thế nào" cũng là câu hỏi kinh điển ở vòng phỏng vấn Middle–Senior. Bài này bóc tách cấu trúc bên trong của các collection cốt lõi để bạn chọn đúng ngay lúc thiết kế và xử lý dứt điểm lỗi đồng thời.

*(Đã rành `ArrayList` và các interface cơ bản? Bạn có thể đi thẳng tới Mục 2.2–2.3 để xem sơ đồ luồng `HashMap` treeify/resize, `ConcurrentHashMap` CAS/bucket lock và các mẫu dùng thực tế ở Mục 3.)*

## 1. Tổng quan: bài toán và bản chất của Java Collections Framework

### 1.1 Vấn đề thực tế

Service catalog của **ShopNow** giữ khoảng 500.000 sản phẩm trong bộ nhớ để phục vụ trang danh sách. Chỉ trong một quý, ba sự cố đều vượt qua được unit test thông thường và nổ trên production:

- Trang "sản phẩm vừa xem" duyệt `LinkedList` 10.000 phần tử bằng vòng `for` gọi `get(i)` khiến độ phức tạp thành O(n²), kéo API lên **hơn 1 giây**.
- Bộ đếm lượt xem dùng `HashMap<Sku, Integer>` chia sẻ giữa 200 thread Tomcat khiến số liệu cuối ngày **hụt khoảng 7%** (số liệu minh hoạ) mà log hoàn toàn sạch bóng lỗi.
- Sau khi đổi sang `ConcurrentHashMap`, số liệu vẫn hụt vì code vẫn giữ kiểu đọc-rồi-ghi tách rời: `map.put(sku, map.getOrDefault(sku, 0) + 1)`.

### 1.2 Collections Framework đứng ở đâu và mô hình tư duy

**Java Collections Framework** tách rõ hai lớp: **Interface** (`List`, `Set`, `Map`, `Queue`, `Deque`) mô tả *bạn làm được gì*, còn **Cài đặt** (`ArrayList`, `HashMap`, `TreeMap`, `ConcurrentHashMap`) quyết định *thao tác nào nhanh O(1), thao tác nào chậm O(n)* và tốn bao nhiêu heap.

```text
            Collection                       Map
         /      |       \              /      |       \
      List     Set     Queue      HashMap  TreeMap  ConcurrentHashMap
       |        |        |           |
  ArrayList  HashSet  ArrayDeque  LinkedHashMap
  LinkedList TreeSet  PriorityQueue
```

Mỗi cài đặt là một sự đánh đổi giữa tốc độ đọc, tốc độ ghi, bộ nhớ và độ an toàn đa luồng. Trước khi `new` một collection, hãy trả lời đúng hai câu hỏi: **thao tác nào chiếm đa số** (truy cập chỉ số, tra cứu theo khoá, truy vấn khoảng, hay lấy đầu/cuối), và **có nhiều thread cùng sửa không**?

Các tình huống dùng phổ biến nhất trong dự án Java backend:
- Danh sách theo thứ tự, duyệt nhiều, truy cập theo chỉ số: `ArrayList`.
- Tra cứu theo khoá O(1) trung bình: `HashMap` / `HashSet` (lưu ý `HashSet` thực chất bọc một `HashMap` bên trong).
- Giữ thứ tự chèn hoặc cache LRU đơn luồng nhỏ: `LinkedHashMap`.
- Dữ liệu có thứ tự và truy vấn khoảng (`floorEntry`, `subMap`): `TreeMap` / `TreeSet`.
- Hàng đợi / stack một thread: `ArrayDeque`; bài toán Top-K / lịch ưu tiên: `PriorityQueue`.
- Map chia sẻ giữa nhiều thread: `ConcurrentHashMap`.

*(Nên đọc trước [equals, hashCode và String](java-core-essentials) nếu bạn cần ôn lại hợp đồng `hashCode`/`equals`.)*

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 `ArrayList`, `LinkedList`, `ArrayDeque` và `PriorityQueue`

- **`ArrayList`** bọc một mảng `Object[]`. Từ Java 8, constructor không tham số khởi tạo mảng rỗng và chỉ cấp **10 ô** ở lần `add` đầu tiên. Khi hết chỗ, nó tạo mảng mới lớn gấp **~1,5 lần** và copy sang — chi phí lẻ là O(n) nhưng trung bình (**amortized**) `add` cuối vẫn là O(1), còn `get(i)` là O(1). Quan trọng hơn, các tham chiếu nằm **liền kề trên bộ nhớ** nên cực kỳ thân thiện với CPU cache (cache-friendly).
- **`LinkedList`** là danh sách liên kết đôi: mỗi phần tử bị bọc trong một object `Node` (gồm tham chiếu `item`, `prev`, `next`) nằm rải rác trên heap. `get(i)` phải nhảy từng node từ đầu hoặc cuối (O(n)), khiến vòng `for (int i = 0; i < list.size(); i++) list.get(i)` vọt lên O(n²).
- **`ArrayDeque`** dùng **mảng vòng** (circular array) với hai con trỏ `head`/`tail`: thêm/xoá ở cả hai đầu đều O(1), không tốn object `Node`, không nhận `null` (vì `poll()` dùng `null` báo rỗng). JDK khuyên dùng `ArrayDeque` thay cho cả `Stack` lẫn `LinkedList` khi làm queue/stack một thread.
- **`PriorityQueue`** cài đặt **binary min-heap** trên mảng (con của `i` nằm ở `2i + 1` và `2i + 2`): gốc luôn là phần tử nhỏ nhất theo `Comparable`/`Comparator`. `peek()` tốn O(1), `offer()` (sift up) và `poll()` (sift down) tốn O(log n), còn `contains`/`remove(Object)` tốn O(n). Lưu ý: duyệt bằng `for-each` hay stream trả về thứ tự trong mảng heap chứ **không** phải thứ tự sắp xếp — chỉ `poll()` liên tiếp mới lấy ra đúng thứ tự ưu tiên.

### 2.2 `HashMap` trong Java 8+: spread hash, bucket, resize và treeify

`HashMap` tổ chức dữ liệu thành mảng các **bucket** (`Node<K,V>[] table`), mỗi bucket chứa một danh sách liên kết ngắn hoặc một **cây đỏ-đen (`TreeNode`)** khi xảy ra va chạm (**collision** — nhiều key rơi cùng một ô).

| Tham số nội bộ | Giá trị mặc định (Java 8+) | Ý nghĩa |
|---|---|---|
| `DEFAULT_INITIAL_CAPACITY` | `16` (luôn là luỹ thừa của 2) | Số bucket ban đầu của mảng `table` |
| `DEFAULT_LOAD_FACTOR` | `0.75f` | Tỉ lệ đầy tối đa trước khi mở rộng |
| `threshold` | `capacity × loadFactor` (`12`) | Vượt số entry này thì kích hoạt `resize()` |
| `TREEIFY_THRESHOLD` | `8` | Nối node thứ 9 vào bucket sẽ xét chuyển sang cây đỏ-đen |
| `MIN_TREEIFY_CAPACITY` | `64` | Mảng nhỏ hơn 64 thì **resize** thay vì tạo cây |
| `UNTREEIFY_THRESHOLD` | `6` | Khi resize tách cây còn ≤ 6 node thì quay lại linked list |

Luồng chạy của `put(key, value)` qua 6 bước:

1. **Trộn bit hash (spread):** `int h = key.hashCode(); int hash = h ^ (h >>> 16);`. Phép XOR trộn 16 bit cao xuống 16 bit thấp để giảm collision khi bảng còn nhỏ (vì bước 2 chỉ lấy các bit thấp). Key `null` có hash bằng `0` (nằm ở bucket 0); `HashMap` cho phép 1 key `null` và nhiều value `null`.
2. **Tính chỉ số bucket:** `index = (n - 1) & hash`. Vì `n` luôn là **luỹ thừa của 2**, `n - 1` là chuỗi bit `1` liên tiếp nên phép `&` tương đương `hash % n` nhưng nhanh hơn nhiều.
3. **Bucket rỗng:** tạo `Node` mới đặt thẳng vào `table[index]`.
4. **Bucket đã có node:** duyệt các node (hoặc tìm trong cây), so `node.hash == hash` trước rồi mới gọi `equals()` (tránh gọi `equals` tốn kém khi hash khác nhau). Trùng key thì ghi đè value; không trùng thì nối node mới vào **cuối** danh sách.
5. **Kiểm tra treeify:** khi nối node thứ 9 (độ dài bucket vượt `8`), `HashMap` gọi `treeifyBin()`: nếu `table.length < 64` thì chỉ **resize gấp đôi** để phân tán lại node; nếu `table.length >= 64` thì mới chuyển bucket thành **cây đỏ-đen** (chi phí tìm kiếm từ O(n) xuống O(log n), so sánh theo `hash` → `Comparable.compareTo` → tie-breaker `identityHashCode`).
6. **Kiểm tra threshold:** tăng `size`; nếu `size > threshold` thì gọi `resize()`.

Sơ đồ dưới đây theo dõi chính xác một lời gọi `put()` gặp va chạm và chạm ngưỡng treeify:

```flow
title: HashMap.put() (Java 8+): va chạm bucket, resize vs treeify
actors: Caller, HashMap, Bucket table[i], Resize / Treeify
Caller -> HashMap: put(key, value) | Tính hash = h ^ (h >>> 16) và index = (n - 1) & hash.
HashMap -> Bucket table[i]: kiểm tra node đầu | Bucket đã có 8 node (va chạm hashCode).
Bucket table[i] -> Bucket table[i]: duyệt list so hash rồi equals | Không trùng key, nối node thứ 9 vào cuối list.
Bucket table[i] -> Resize / Treeify: độ dài > TREEIFY_THRESHOLD (8) | Kích hoạt treeifyBin().
note Resize / Treeify: Nhánh 1: capacity < 64 (ví dụ n = 16 hoặc 32)
Resize / Treeify -> HashMap: resize gấp đôi bảng (2n) | Không tạo cây; phân tán node bằng 1 bit (hash & oldCap).
note Resize / Treeify: Nhánh 2: capacity >= 64
Resize / Treeify -> Bucket table[i]: chuyển linked list sang cây đỏ-đen | Tra cứu bucket đó giảm từ O(n) xuống O(log n).
HashMap --> Caller: trả về null (thêm mới xong) | Tăng size; nếu size > capacity * 0.75 thì resize.
```

**Tối ưu resize bằng 1 bit của Java 8:** khi nhân đôi capacity từ `oldCap` lên `2 * oldCap`, mỗi entry chỉ có đúng hai đích đến: giữ nguyên `oldIndex` (nếu bit ở vị trí `oldCap` của hash bằng `0`) hoặc nhảy sang `oldIndex + oldCap` (nếu bit đó bằng `1`). Nhờ không đảo ngược danh sách như Java 7, Java 8 loại bỏ lỗi vòng lặp vô hạn CPU 100% khi resize đồng thời — nhưng `HashMap` vẫn **tuyệt đối không thread-safe** (hai thread cùng ghi vào bucket rỗng vẫn làm mất entry, tăng `size` bị mất đếm, hoặc đọc thấy bảng đang resize dở).

**Hai ngưỡng 8 và 6 (hysteresis):** khi resize làm cây đỏ-đen tách ra chỉ còn ≤ 6 node (`UNTREEIFY_THRESHOLD`), bucket quay về linked list để tiết kiệm bộ nhớ (`TreeNode` tốn ~64 byte so với `Node` ~32 byte). Khoảng đệm giữa 8 và 6 ngăn bucket chuyển qua lại liên tục khi liên tục thêm/xoá quanh ngưỡng.

### 2.3 `ConcurrentHashMap` (Java 8+): lock-free read, CAS và khoá từng bucket

Ở Java 7, `ConcurrentHashMap` chia map thành 16 **Segment**, mỗi segment giữ một `ReentrantLock`. Từ **Java 8**, kiến trúc Segment bị xoá bỏ hoàn toàn để đưa độ mịn của khoá xuống tận **từng bucket**:

1. **Đọc (`get`) không dùng khoá:** mảng `table` cùng các field `val`, `next` của `Node` mang ngữ nghĩa `volatile` — đảm bảo visibility theo Java Memory Model mà không cần `synchronized`.
2. **Ghi vào bucket rỗng bằng CAS (Compare-And-Swap):** lệnh nguyên tử của CPU chỉ đặt `Node` mới nếu ô đó vẫn đang `null`; nếu thread khác nhanh tay hơn, CAS thất bại và vòng lặp thử lại.
3. **Ghi vào bucket đã có node:** `synchronized` trực tiếp lên **node đầu tiên của bucket đó**. Hai thread ghi vào hai bucket khác nhau chạy song song hoàn toàn.
4. **Đếm kích thước phân tán (`size()`):** tương tự `LongAdder`, chia bộ đếm ra nhiều ô (`CounterCell`) để tránh tranh chấp trên một biến chung; vì vậy `size()` là giá trị xấp xỉ khi map đang bị sửa liên tục.
5. **Resize hợp tác (cooperative transfer):** khi đang mở rộng bảng, nhiều thread cùng nhận từng đoạn bucket để chuyển; bucket đã chuyển xong được gắn một `ForwardingNode` chỉ đường cho các thread đọc sang bảng mới.

Sơ đồ dưới đây cho thấy 3 thread thao tác đồng thời trên `ConcurrentHashMap` mà không chặn nhau:

```flow
title: ConcurrentHashMap (Java 8+): CAS bucket rỗng, khoá node đầu và đọc volatile
actors: Thread A (put B1), Thread B (put B9), Thread C (get B1), CHM Table
Thread A (put B1) -> CHM Table: put(SKU-1) vào bucket 1 (đang rỗng) | Dùng CAS đặt node đầu không cần khoá.
CHM Table --> Thread A (put B1): CAS thành công
Thread B (put B9) -> CHM Table: put(SKU-9) vào bucket 9 (đã có node) | Lấy synchronized(head của bucket 9).
Thread C (get B1) -> CHM Table: get(SKU-1) ở bucket 1 | Đọc volatile trực tiếp, không khoá, chạy song song với B.
CHM Table --> Thread C (get B1): trả về Product
Thread A (put B1) -> CHM Table: put(SKU-17) vào bucket 1 (trùng bucket) | Lấy synchronized(head của bucket 1), KHÔNG bị B chặn.
CHM Table --> Thread B (put B9): nhả khoá bucket 9, xong
CHM Table --> Thread A (put B1): nhả khoá bucket 1, xong
```

**Vì sao `ConcurrentHashMap` cấm key và value `null`?** Trong map đa luồng, nếu `get(k)` trả `null` mà bạn lại gọi `containsKey(k)` để kiểm tra xem key không tồn tại hay value là `null`, một thread khác có thể sửa dữ liệu ngay giữa hai lời gọi đó. Cấm `null` đảm bảo `get(k) == null` luôn có đúng một nghĩa duy nhất: **key không tồn tại**.

### 2.4 Iterator fail-fast vs weakly consistent, immutable collections và chi phí bộ nhớ

- **Fail-fast (`ArrayList`, `HashMap`):** giữ bộ đếm `modCount` tăng mỗi khi thêm/xoá phần tử. Iterator so `expectedModCount` mỗi bước `next()`, lệch là ném `ConcurrentModificationException`. Đây chỉ là cơ chế **best-effort** để phát hiện bug sửa cấu trúc khi đang duyệt, **không phải** đồng bộ đa luồng.
- **Weakly consistent (`ConcurrentHashMap`):** không bao giờ ném `ConcurrentModificationException`; có thể thấy hoặc không thấy các sửa đổi phát sinh trong lúc đang duyệt.
- **Snapshot (`CopyOnWriteArrayList`):** mọi thao tác ghi tạo bản sao mảng mới, còn iterator duyệt trên bản chụp cố định tại thời điểm tạo — lý tưởng cho danh sách listener (đọc cực nhiều, ghi cực hiếm), rất tệ nếu ghi thường xuyên.
- **Collection bất biến (`List.of`, `Set.of`, `Map.of` — Java 9+):** tối ưu bộ nhớ (không tạo node cho từng entry, dùng mảng phẳng với open addressing), **cấm `null`** (ngay cả `contains(null)` cũng ném `NullPointerException`), ném `IllegalArgumentException` nếu truyền key/phần tử trùng, và cố tình **xáo ngẫu nhiên thứ tự duyệt** mỗi lần khởi động JVM để chặn test phụ thuộc ngầm vào thứ tự. Phân biệt với `Stream.toList()` (Java 16+, bất biến nhưng **cho phép `null`**) và `Arrays.asList(...)` (kích thước cố định nhưng cho phép `set()` ghi xuyên về mảng gốc).

**Chi phí bộ nhớ thật trên HotSpot 64-bit (Compressed OOPs):** một `HashMap.Node` tốn **32 byte**, một `Long` đóng hộp tốn **24 byte**, mảng bucket ~1,33 × 4 byte/entry. Một `HashMap<Long, Long>` chứa 1 triệu entry tiêu tốn **hơn 80 MB heap** trong khi dữ liệu gốc chỉ 16 MB (số liệu minh hoạ). Nếu giữ hàng triệu số nguyên thuỷ ở đường nóng, hãy cân nhắc mảng nguyên thuỷ hoặc thư viện như **Eclipse Collections** / **fastutil**.

## 3. Triển khai thực tế và kiểm thử

Mục này sửa trọn ba sự cố ở Mục 1.1 của ShopNow cùng các mẫu dùng collection chuẩn trên Java 21.

### 3.1 Pre-sizing `HashMap` và thay `LinkedList` bằng `LinkedHashMap` / Caffeine

Với catalog 500.000 sản phẩm, constructor `new HashMap<>(500_000)` vẫn bị resize giữa chừng vì tham số constructor là **capacity** (làm tròn lên 524.288 → threshold ≈ 393.000). Từ Java 19+, dùng factory `newHashMap` để cấp đủ chỗ ngay từ đầu:

```java
// Java 19+: tự tính capacity theo load factor 0.75 để không resize
Map<Sku, Product> catalog = HashMap.newHashMap(500_000);

// Java <= 18: tự cộng bù load factor
Map<Sku, Product> legacyCatalog = new HashMap<>((int) (500_000 / 0.75f) + 1);

List<CartLine> lines = new ArrayList<>(cart.size());
lines.removeIf(line -> line.quantity() == 0); // xoá an toàn thay cho remove() trong for-each
```

Với bài toán "50 sản phẩm vừa xem gần nhất" (đơn luồng theo từng phiên), thay `LinkedList` bằng `LinkedHashMap` bật `accessOrder = true` kết hợp `removeEldestEntry`:

```java
final class RecentlyViewed extends LinkedHashMap<Sku, Product> {
    private static final int MAX = 50;

    RecentlyViewed() {
        super(64, 0.75f, true); // true = accessOrder: get/put đẩy entry xuống cuối
    }

    @Override
    protected boolean removeEldestEntry(Map.Entry<Sku, Product> eldest) {
        return size() > MAX;    // tự đuổi phần tử lâu không xem nhất
    }
}
```

Lưu ý `RecentlyViewed` **không thread-safe** (ngay cả `get()` cũng thay đổi thứ tự liên kết bên trong). Khi cần **cache dùng chung giữa nhiều thread** có giới hạn kích thước, TTL và thống kê hit/miss, đừng tự bọc `Collections.synchronizedMap(new LinkedHashMap<>(...))` (vì khoá toàn cục ngay cả khi đọc) — hãy dùng **Caffeine** (thuật toán Window TinyLFU):

```java
LoadingCache<Sku, Product> productCache = Caffeine.newBuilder()
        .maximumSize(100_000)                    // bắt buộc đặt trần chống leak heap
        .expireAfterWrite(Duration.ofMinutes(5))
        .recordStats()
        .build(sku -> productRepository.findBySku(sku)); // chỉ load 1 lần/key khi miss
```

Trong Spring Boot, khai báo `spring.cache.caffeine.spec=maximumSize=100000,expireAfterWrite=5m` cùng `@Cacheable("products")`.

### 3.2 Bộ đếm đa luồng đúng trên `ConcurrentHashMap` (Before → After) và unit test

Sửa lỗi mất 7% lượt xem ở Mục 1.1: `get` rồi `put` là hai bước tách rời (check-then-act) nên hai thread cùng đọc `41` rồi cùng ghi `42`. Phải gộp thành một thao tác nguyên tử bằng `merge`, hoặc dùng `LongAdder` làm value khi có vài SKU cực nóng để tránh tranh chấp khoá bucket:

```java
// TRƯỚC (SAI dù đã dùng ConcurrentHashMap): check-then-act mất cập nhật
void recordViewBroken(Map<Sku, Long> views, Sku sku) {
    views.put(sku, views.getOrDefault(sku, 0L) + 1);
}

// SAU 1 (ĐÚNG, gọn cho tải thông thường): nguyên tử theo từng key
void recordViewAtomic(Map<Sku, Long> views, Sku sku) {
    views.merge(sku, 1L, Long::sum);
}

// SAU 2 (TỐI ƯU cho SKU siêu nóng): giảm tranh chấp khoá bucket bằng LongAdder
final class ProductViewCounter {
    private final ConcurrentHashMap<Sku, LongAdder> views = new ConcurrentHashMap<>();

    void onView(Sku sku) {
        views.computeIfAbsent(sku, k -> new LongAdder()).increment();
    }

    long count(Sku sku) {
        LongAdder adder = views.get(sku);
        return adder == null ? 0L : adder.sum();
    }
}
```

Viết unit test JUnit chạy song song 8 thread để tái hiện ngay bug mất đếm ở bản `Broken` và chứng minh bản `LongAdder` chính xác tuyệt đối:

```java
@Test
void concurrentViewCounterDoesNotLoseUpdates() throws Exception {
    var counter = new ProductViewCounter();
    var sku = new Sku("PHONE-X");
    int threads = 8;
    int perThread = 50_000;
    var start = new CountDownLatch(1);
    var done = new CountDownLatch(threads);

    try (var pool = Executors.newFixedThreadPool(threads)) {
        for (int i = 0; i < threads; i++) {
            pool.execute(() -> {
                try {
                    start.await();
                    for (int j = 0; j < perThread; j++) counter.onView(sku);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await();
    }
    assertThat(counter.count(sku)).isEqualTo((long) threads * perThread);
}
```

### 3.3 Truy vấn khoảng với `TreeMap` và Top-K với `PriorityQueue`

Khi cần tìm mức giá hiệu lực tại thời điểm `t` (mốc gần nhất `<= t`), `TreeMap.floorEntry(t)` giải quyết trong O(log n) thay vì quét toàn bộ map:

```java
NavigableMap<Instant, Money> priceTimeline = new TreeMap<>();
priceTimeline.put(Instant.parse("2026-11-11T00:00:00Z"), Money.vnd(199_000));
priceTimeline.put(Instant.parse("2026-11-12T00:00:00Z"), Money.vnd(249_000));

Money priceAt(Instant t, Money basePrice) {
    var entry = priceTimeline.floorEntry(t); // mốc lớn nhất <= t
    return entry == null ? basePrice : entry.getValue();
}
```

Còn khi tìm Top-10 sản phẩm bán chạy nhất trong 5 triệu dòng doanh thu mà không nạp cả 5 triệu object vào RAM, giữ một **min-heap** (`PriorityQueue`) kích thước `k` — độ phức tạp chỉ O(n log k) và bộ nhớ O(k):

```java
List<ProductSales> topK(Iterable<ProductSales> all, int k) {
    var cmp = Comparator.comparingLong(ProductSales::revenueVnd)
                        .thenComparing(ProductSales::sku); // tie-breaker ổn định
    PriorityQueue<ProductSales> minHeap = new PriorityQueue<>(k, cmp);
    for (ProductSales s : all) {
        if (minHeap.size() < k) {
            minHeap.offer(s);
        } else if (cmp.compare(s, minHeap.peek()) > 0) {
            minHeap.poll();  // loại phần tử nhỏ nhất trong top hiện tại
            minHeap.offer(s);
        }
    }
    List<ProductSales> result = new ArrayList<>(minHeap);
    result.sort(cmp.reversed()); // bắt buộc sort lại vì duyệt heap không theo thứ tự
    return result;
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Dùng chung `HashMap` trong Spring singleton bean

- **Triệu chứng:** Số liệu hụt ngẫu nhiên, entry biến mất không rõ nguyên nhân, không có exception trên log (ở Java 7 còn có thể treo CPU 100% vì vòng lặp vô hạn lúc resize).
- **Nguyên nhân:** Bean `@Service`/`@Component` mặc định là singleton nên hàng trăm thread Tomcat cùng gọi `put()` trên cùng một `HashMap` không đồng bộ.
- **Cách phát hiện:** Review các field kiểu `Map`/`List`/`Set` mutable trong bean Spring; kiểm tra bằng stress test đa luồng.
- **Cách sửa:** Chuyển sang `ConcurrentHashMap`; nếu map chỉ dựng một lần lúc startup rồi chỉ đọc, khoá bất biến bằng `Map.copyOf(...)`.

### 4.2 Check-then-act và gọi chậm / đệ quy trong `ConcurrentHashMap`

- **Triệu chứng:** Đã dùng `ConcurrentHashMap` nhưng bộ đếm vẫn mất cập nhật, tài nguyên bị khởi tạo hai lần, hoặc nhiều thread bị `BLOCKED` hàng loạt; tệ hơn là ném `IllegalStateException: Recursive update` (Java 9+) hay treo cứng (Java 8).
- **Nguyên nhân:** Tách riêng `containsKey`/`get` và `put` tạo khe hở race condition; ngược lại, đặt lời gọi DB/HTTP chậm hoặc gọi đệ quy sửa lại chính map đó vào trong `computeIfAbsent` sẽ giữ chặt khoá của bucket đó (mục 2.3).
- **Cách phát hiện:** Tìm các đoạn `if (!map.containsKey(k)) map.put(...)`; chụp thread dump thấy nhiều thread `BLOCKED` trong `ConcurrentHashMap.computeIfAbsent` hoặc `putVal`.
- **Cách sửa:** Dùng `merge`, `compute`, `computeIfAbsent` cho thao tác ghép ngắn trong bộ nhớ; không thực hiện I/O blocking hoặc sửa đệ quy chính map bên trong lambda của `compute*`.

### 4.3 `ConcurrentModificationException` và nhầm hành vi collection không sửa được

- **Triệu chứng:** Ném `ConcurrentModificationException` khi xoá phần tử trong `for-each`, hoặc `UnsupportedOperationException` / `NullPointerException` ở dịch vụ gọi xuống hàm trả về list.
- **Nguyên nhân:** Sửa trực tiếp `List`/`Map` thường trong khi duyệt qua fail-fast iterator; hoặc nhầm hành vi giữa `List.of()` (không sửa, cấm `null`), `Stream.toList()` (không sửa, cho `null`) và `Arrays.asList()` (không `add`/`remove`, cho `set()`).
- **Cách phát hiện:** Stack trace có `ImmutableCollections` hoặc `ArrayList$Itr.checkForComodification`.
- **Cách sửa:** Xoá khi duyệt bằng `removeIf()` hoặc `iterator.remove()`. Khi nhận collection từ API bên ngoài cần sửa đổi, chủ động sao chép `new ArrayList<>(input)`.

### 4.4 Key `HashMap` mutable hoặc `hashCode()` kém

- **Triệu chứng:** Đã `put(key, val)` nhưng `get(key)` trả `null` (memory leak vì không xoá được); hoặc CPU profiling cho thấy phần lớn thời gian nằm trong `HashMap$TreeNode.find` / `equals`.
- **Nguyên nhân:** Đổi field tham gia `hashCode()` sau khi đã đưa key vào map (key nằm ở bucket cũ nhưng `get()` tìm ở bucket mới), hoặc `hashCode()` trả hằng số / độ phân tán kém khiến mọi key dồn vào vài bucket.
- **Cách phát hiện:** Profile CPU bằng async-profiler / JFR; kiểm tra độ phân tán `hashCode` trên tập key thực tế; rà các entity JPA có field mutable làm key map.
- **Cách sửa:** Luôn dùng object bất biến (Java `record` hoặc `String`/`UUID`/`Long`) làm key `HashMap`; cài đặt `hashCode` bằng `Objects.hash` trên đủ các field định danh.

:::pitfall Tự viết cache bằng `ConcurrentHashMap` không giới hạn kích thước
Một `static final Map<String, Object> CACHE = new ConcurrentHashMap<>()` chỉ thêm mà không có cơ chế đuổi (eviction) hay TTL chính là một vụ memory leak chậm chắc chắn dẫn tới `OutOfMemoryError: Java heap space`. Luôn dùng **Caffeine** với `maximumSize` và `expireAfterWrite`.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh ba lựa chọn Map đa luồng:**

| Tiêu chí | `Hashtable` | `Collections.synchronizedMap` | `ConcurrentHashMap` (Java 8+) |
|---|---|---|---|
| **Cơ chế khoá** | `synchronized` toàn map | Một mutex chung toàn map | Đọc không khoá (`volatile`); ghi CAS + khoá node đầu bucket |
| **Duyệt (Iterator)** | Fail-fast | Phải tự bọc `synchronized (map)` | Weakly consistent, không cần khoá |
| **`null` key / value** | Cấm | Tuỳ map gốc | Cấm (tránh mơ hồ với `containsKey`) |
| **Thao tác ghép nguyên tử** | Không | Không | `merge`, `compute`, `computeIfAbsent`, `putIfAbsent` |
| **Khuyến nghị** | Bỏ hẳn (legacy) | Chỉ khi bọc nhanh map đặc thù | **Mặc định** cho mọi map đa luồng |

**Khi nào KHÔNG nên dùng collection chuẩn của JDK:**

- **Cần cache có giới hạn, TTL, hit-rate metrics:** dùng **Caffeine** thay vì tự ghép `LinkedHashMap` + lock hay `ConcurrentHashMap`.
- **Giữ hàng triệu số nguyên thuỷ (`long`, `int`) trên hot path:** chi phí boxing + `HashMap.Node` gấp 5× dữ liệu thật; dùng mảng `long[]` sắp xếp + binary search hoặc thư viện primitive collection (`fastutil`, Eclipse Collections).

Cây quyết định nhanh khi chọn collection trong dự án Java:

```text
Cần lưu gì?
├─ Danh sách theo thứ tự
│  ├─ 1 thread / đọc nhiều       -> ArrayList (tránh LinkedList)
│  └─ Nhiều thread, ghi cực hiếm -> CopyOnWriteArrayList
├─ Queue / Stack 1 thread        -> ArrayDeque (Top-K -> PriorityQueue)
└─ Tra cứu theo khoá (Map / Set)
   ├─ Key là enum                -> EnumMap / EnumSet
   ├─ Cần sort / truy vấn khoảng -> TreeMap / TreeSet
   ├─ Giữ thứ tự chèn / LRU nhỏ  -> LinkedHashMap
   ├─ Đa luồng (không cần TTL)   -> ConcurrentHashMap
   ├─ Đa luồng + giới hạn + TTL  -> Caffeine
   └─ Mặc định 1 thread          -> HashMap (HashMap.newHashMap(n))
```

## 6. Vận hành production

Collection hiếm khi tự ném lỗi, nhưng lại là đối tượng chiếm heap nhiều nhất khi sự cố xảy ra. Đo trực tiếp bộ nhớ trên JVM đang chạy bằng `jcmd`:

```bash
jcmd <pid> GC.class_histogram | head -8
```

```text
 num     #instances         #bytes  class name (module)
-------------------------------------------------------
   1:      14203117      454499744  java.util.HashMap$Node (java.base)
   2:      14105233      338525592  java.lang.Long (java.base)
   3:            47      134219456  [Ljava.util.HashMap$Node; (java.base)
   4:        512044       40963520  com.shopnow.catalog.Product
```

*(Lưu ý: `GC.class_histogram` kích hoạt một đợt Full GC trước khi đếm nên tránh chạy lặp lại lúc cao điểm; ở môi trường test dùng thư viện OpenJDK **JOL** `GraphLayout.parseInstance(map).toFootprint()` để đo chính xác.)*

| Công cụ chẩn đoán | Dấu hiệu cần chú ý | Nguyên nhân thường gặp |
|---|---|---|
| Heap dump (Eclipse MAT → Dominator Tree) | Một `HashMap`/`ConcurrentHashMap` ôm hàng trăm MB | Cache tự viết không có `maximumSize` / TTL |
| CPU Profiler (async-profiler / JFR) | Nóng ở `HashMap.resize` | Map lớn không pre-size bằng `HashMap.newHashMap(n)` |
| CPU Profiler | Nóng ở `TreeNode.find`, `equals`, `hashCode` | `hashCode()` kém gây collision nặng hoặc `equals()` quá nặng |
| Thread dump (`jcmd Thread.print`) | Nhiều thread `BLOCKED` trong `ConcurrentHashMap.computeIfAbsent` | Hot key bị dồn hoặc lambda bên trong đang gọi DB/HTTP |

## 7. Checklist khi Review PR

- **Có `HashMap`/`ArrayList` nào là field của Spring singleton bean bị ghi từ nhiều request không?** Nếu có, đổi sang `ConcurrentHashMap` hoặc cấu trúc bất biến.
- **Có đoạn `if (!map.containsKey(k)) map.put(...)` hay `map.put(k, map.get(k) + 1)` trên `ConcurrentHashMap` không?** Yêu cầu thay bằng `computeIfAbsent` / `merge` / `LongAdder`.
- **Lambda truyền vào `ConcurrentHashMap.computeIfAbsent` có gọi I/O hoặc sửa chính map đó không?** Cả hai đều gây nghẽn bucket lock hoặc `Recursive update`.
- **Map/List biết trước kích thước lớn (hàng chục nghìn phần tử) đã được pre-size bằng `HashMap.newHashMap(n)` chưa?**
- **Có dùng `LinkedList` với `get(i)`, hay tự viết `Map` làm cache không giới hạn kích thước không?** Đề nghị đổi sang `ArrayList`/`ArrayDeque` hoặc **Caffeine**.

## 8. Góc phỏng vấn

:::interview "`HashMap` hoạt động thế nào trong Java 8+? Khi nào bucket chuyển sang cây đỏ-đen?"
Trả lời bám đúng luồng `put(k, v)`:
1. Tính `hash = h ^ (h >>> 16)` để trộn bit cao xuống bit thấp, giảm va chạm khi bảng nhỏ.
2. Chọn bucket bằng `(n - 1) & hash` (`n` là capacity, luôn là luỹ thừa của 2, mặc định `16`).
3. Bucket rỗng thì chèn luôn; có node thì so `hash` trước rồi `equals()`, trùng thì ghi đè value, không thì nối vào cuối danh sách.
4. **Treeify:** khi một bucket vượt `TREEIFY_THRESHOLD = 8` (nối node thứ 9), nếu `capacity < MIN_TREEIFY_CAPACITY (64)` thì `HashMap` **resize gấp đôi** thay vì tạo cây; chỉ khi `capacity >= 64` mới chuyển bucket đó thành **cây đỏ-đen** (O(log n)). Khi resize tách cây còn ≤ `6` node (`UNTREEIFY_THRESHOLD`) thì đổi lại thành linked list.
5. **Resize:** khi `size > capacity × 0.75`, capacity tăng gấp đôi; mỗi node hoặc giữ nguyên vị trí cũ hoặc nhảy sang `oldIndex + oldCap` dựa trên đúng 1 bit của hash.

**Follow-up hay gặp:**
- *"Vì sao capacity của `HashMap` luôn là luỹ thừa của 2?"* → Hai lý do: giúp phép tính bucket `(n - 1) & hash` thay cho phép chia `%` cực nhanh, và khi resize gấp đôi chỉ cần kiểm tra đúng 1 bit (`hash & oldCap`) để chia lại node mà không phải tính lại hash.
- *"Nếu key có `hashCode()` trả hằng số và không implement `Comparable`, cây đỏ-đen cứu được đến đâu?"* → Cây đỏ-đen vẫn giữ được O(log n) nhờ tie-breaker nội bộ (`tieBreakOrder` dùng tên class và `System.identityHashCode`), nhưng vẫn chậm hơn nhiều so với O(1) do phải duyệt cây và gọi `equals`.

**Bị trừ điểm:** chỉ nhắc ngưỡng 8 node mà quên điều kiện `capacity >= 64`; hoặc khẳng định `HashMap` luôn là O(1) trong mọi trường hợp.
:::

:::interview "`ConcurrentHashMap` (Java 8+) đạt thread-safe thế nào? Phân biệt fail-fast và weakly consistent iterator?"
Khác với `Hashtable` và `Collections.synchronizedMap` khoá toàn bộ map trên một mutex duy nhất, **`ConcurrentHashMap` Java 8+** (bỏ cơ chế 16 `Segment` của Java 7) dùng:
- **Đọc (`get`) không khoá** nhờ ngữ nghĩa `volatile` trên bảng và các field của node.
- **Ghi vào bucket rỗng bằng CAS** (không khoá); **ghi vào bucket có node thì `synchronized` trên đúng node đầu của bucket đó** nên các thread ghi khác bucket chạy song song.
- **Đếm `size()` phân tán** qua nhiều `CounterCell` (như `LongAdder`), và **nhiều thread cùng giúp resize**.
- **Cấm `null`** cho cả key và value để `get(k) == null` luôn có nghĩa duy nhất "không có key", tránh race với `containsKey`.

**Iterator:** `ArrayList`/`HashMap` là **fail-fast** (kiểm tra `modCount` để sớm báo lỗi `ConcurrentModificationException` khi bị sửa lúc duyệt, chỉ là best-effort chứ không phải thread-safe); `ConcurrentHashMap` là **weakly consistent** (không ném lỗi, có thể thấy một phần cập nhật đồng thời); `CopyOnWriteArrayList` duyệt trên **snapshot**.

**Follow-up hay gặp:**
- *"Dùng `ConcurrentHashMap` rồi viết `if (!map.containsKey(k)) map.put(k, v)` có an toàn không?"* → Không, vì đó là thao tác ghép check-then-act; phải dùng `putIfAbsent`, `computeIfAbsent` hoặc `merge`. Lưu ý không gọi I/O nặng trong `computeIfAbsent` vì hàm chạy khi đang giữ khoá bucket.
- *"`size()` của `ConcurrentHashMap` có chính xác tuyệt đối không?"* → Chỉ chính xác tại trạng thái tĩnh; khi nhiều thread đang cập nhật đồng thời, nó cộng dồn các ô đếm phân tán nên là giá trị ước lượng (tương tự `mappingCount()` cho kiểu `long`).

**Bị trừ điểm:** nói `ConcurrentHashMap` Java 8 vẫn dùng `Segment` + `ReentrantLock`; hoặc gọi fail-fast là cơ chế đảm bảo an toàn đa luồng.
:::

## Key takeaways

- `ArrayList` là mặc định cho `List` (cache-friendly, `get(i)` O(1)); `LinkedList` hiếm khi phù hợp, còn queue/stack một thread nên dùng `ArrayDeque`.
- `HashMap` Java 8+: bucket = `(n - 1) & (h ^ (h >>> 16))`, resize khi vượt `0.75 × capacity`, chỉ treeify khi bucket > 8 node **và** `capacity >= 64`.
- Pre-size map lớn bằng `HashMap.newHashMap(expectedSize)` (Java 19+) vì constructor `new HashMap<>(n)` nhận capacity chứ không phải số phần tử.
- `ConcurrentHashMap` Java 8+ đọc không khoá (`volatile`), ghi bằng CAS hoặc `synchronized` node đầu bucket, cấm `null`, và có iterator weakly consistent.
- Thao tác ghép trên `ConcurrentHashMap` phải dùng `merge`/`computeIfAbsent` (hoặc `LongAdder` cho hot key); tuyệt đối không làm I/O trong `compute*`.
- Dùng Caffeine cho cache có giới hạn/TTL; xoá phần tử khi duyệt bằng `removeIf()` và dùng object bất biến (`record`) làm key `HashMap`.
