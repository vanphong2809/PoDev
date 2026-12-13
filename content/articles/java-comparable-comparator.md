---
id: art-java-comparable-comparator
slug: java-comparable-comparator
title: "So sánh và sắp xếp trong Java: Comparable, Comparator và các bẫy"
summary: "Phân biệt Comparable và Comparator, ghép nhiều tiêu chí bằng comparing/thenComparing/nullsLast không boxing, tránh lỗi tràn số, mất phần tử trong TreeSet, lặp phân trang và sắp tiếng Việt bằng Collator."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [comparable, comparator, sorting, treeset, collator, timsort]
updatedAt: 2026-12-12
relatedQuestions: [q-java-36, q-java-37]
relatedArticles: [java-core-essentials, java-collections-internals]
---

Trang danh sách sản phẩm sắp theo giá, hàng đợi đơn VIP hay phân trang kết quả tìm kiếm đều xoay quanh một câu hỏi tưởng rất nhỏ: "object nào đứng trước?" Nhưng chỉ một dòng comparator viết ẩu là đủ tạo ra các lỗi im lặng trên production: `TreeSet` nuốt mất hàng trăm sản phẩm cùng giá, trang 2 lặp lại sản phẩm của trang 1, hay "Áo khoác" bị đẩy xuống sau "Zippo". Bài này đi thẳng vào cách viết `Comparable` và `Comparator` chuẩn hợp đồng trong Java 21 / Spring Boot 3 để né sạch các bẫy đó.

*(Đã rành cú pháp `Comparable`/`Comparator`? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–4 để xem cơ chế `TreeSet`, bẫy TimSort, sắp tiếng Việt bằng `CollationKey` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của phép so sánh

### 1.1 Nỗi đau trong codebase thực tế

Trong một tuần ở **ShopNow**, trang tìm kiếm sản phẩm nhận liền ba báo lỗi — không lỗi nào làm sập service, nhưng khách hàng và vận hành đều phát hiện:

```java
// TRƯỚC KHI SỬA: 3 lỗi so sánh kinh điển ẩn trong cùng một service
public List<Product> buggyCatalogQueries(List<Product> products) {
    // Lỗi 1: TreeSet chỉ so giá -> 1.000 sản phẩm vào, còn đúng 640 ra!
    TreeSet<Product> cheapest = new TreeSet<>(
            (a, b) -> (int) (a.priceVnd() - b.priceVnd())   // thêm bẫy tràn số khi ép int!
    );
    cheapest.addAll(products);

    // Lỗi 2: NPE khi sản phẩm mới có ratingAvg == null
    products.sort(Comparator.comparing(Product::ratingAvg).reversed());

    // Lỗi 3: String.compareTo đẩy "Áo khoác", "Đèn bàn" xuống sau "Zippo"
    return products.stream()
            .sorted(Comparator.comparing(Product::name))
            .toList();
}
```

Ngoài ra, API phân trang phía Spring Data chỉ viết `ORDER BY price_vnd` mà không có cột phụ duy nhất. Khi có 50 sản phẩm cùng giá 199.000 đồng, database trả thứ tự khác nhau giữa truy vấn trang 1 và trang 2 — khách thấy sản phẩm lặp đi lặp lại còn vài sản phẩm khác không bao giờ xuất hiện.

### 1.2 Bản chất và mô hình tư duy

Với số nguyên thì `3 < 5` là hiển nhiên, nhưng với `Product`, Java không tự biết "nhỏ hơn" là rẻ hơn, điểm cao hơn hay tên đứng trước. Java tách bài toán này thành hai interface:

- **`Comparable<T>`** (`java.lang`): chính class **tự định nghĩa một thứ tự tự nhiên** (*natural ordering*) duy nhất qua `compareTo(T other)`. Hợp cho value object có thứ tự hiển nhiên như `String`, `Integer`, `LocalDate`, `BigDecimal` hay `Money`.
- **`Comparator<T>`** (`java.util`): một object **bên ngoài** định nghĩa cách sắp xếp qua `compare(T a, T b)`. Một class như `Product` có thể có bao nhiêu comparator tùy ý (giá, điểm, tên) mà không phải sửa class gốc.

Cả hai trả về số `int` theo đúng một quy ước: **âm** nếu `a` trước `b`, **0** nếu ngang nhau, **dương** nếu `a` sau `b`. Chỉ có **dấu** mang ý nghĩa, độ lớn tuyệt đối không quan trọng.

Hãy coi comparator như **cái cân hai đĩa**: thuật toán sắp xếp (`TimSort`) hay cây đỏ-đen (`TreeSet`, `TreeMap`) không bao giờ mở object ra xem field bên trong — chúng chỉ tin tuyệt đối vào kết quả cái cân.

```text
  List.sort / Stream.sorted  (sắp 1 lần, TimSort)    ──┐
  TreeSet / TreeMap          (giữ luôn thứ tự)       ──┼──▶ compare(a, b)
  PriorityQueue              (lấy phần tử nhỏ nhất)  ──┘    (<0 | 0 | >0)
```

Để cái cân không làm vỡ cấu trúc dữ liệu, mọi phép so sánh bắt buộc tuân thủ **ba luật hợp đồng** (và khuyến nghị mạnh luật thứ tư):

1. **Đối xứng về dấu:** `compare(a, b)` và `compare(b, a)` luôn trái dấu (hoặc cùng bằng 0).
2. **Bắc cầu:** `a < b` và `b < c` thì bắt buộc `a < c`.
3. **Ngang nhau nhất quán:** nếu `compare(a, b) == 0` thì kết quả so với bất kỳ `c` nào cũng phải giống nhau.
4. **Nhất quán với `equals` (*consistent with equals*):** `compare(a, b) == 0` đúng khi và chỉ khi `a.equals(b)` (xem thêm [Lớp Object, equals/hashCode](java-core-essentials)). Không bắt buộc cho `List.sort`, nhưng cực kỳ quan trọng cho `TreeSet` và `TreeMap`.

## 2. Dựng Comparator chuẩn bằng factory method và tránh bẫy TimSort

Mục này giải quyết cách ghép nhiều tiêu chí, xử lý `null`, tránh boxing và hiểu vì sao `List.sort` thỉnh thoảng ném exception trên production.

### 2.1 Vì sao `a - b` sai và TimSort gọi comparator thế nào

Cách viết tắt `(a, b) -> a.priority() - b.priority()` với `int` là bẫy kinh điển: phép trừ có thể **tràn số** vượt khoảng ±2,1 tỉ và đổi dấu. Ví dụ `Integer.MIN_VALUE - 1` cho ra `2147483647` (dương), tức comparator khẳng định số âm nhỏ nhất lại *lớn hơn* `1`, phá vỡ lập tức tính đối xứng và bắc cầu. Với số thực, tự viết `<` / `>` cũng hỏng khi gặp `NaN` (mọi so sánh với `NaN` đều trả `false`). Luôn dùng `Integer.compare`, `Long.compare`, `Double.compare` (xem `NaN` lớn hơn mọi số và `-0.0 < 0.0`) hoặc factory method của `Comparator`.

Bên dưới `List.sort(c)` (và `Collections.sort(list, c)` gọi lại nó từ Java 8):

- `ArrayList.sort` sắp trực tiếp mảng nội bộ bằng `Arrays.sort(..., c)` dùng thuật toán **TimSort** (lai giữa insertion sort cho đoạn < 32 phần tử và merge sort trộn các đoạn đã có thứ tự sẵn gọi là **run**).
- TimSort là **stable sort**: hai phần tử có `compare == 0` luôn giữ nguyên thứ tự tương đối ban đầu. Độ phức tạp xấu nhất O(n log n), nhưng gần O(n) khi dữ liệu đã gần có thứ tự, tốn thêm bộ nhớ tạm tối đa khoảng n/2 tham chiếu. (Ngược lại, `Arrays.sort(int[])` cho mảng nguyên thủy dùng **Dual-Pivot Quicksort**, không stable.)
- Với 10.000 sản phẩm, số lần gọi `compare` rơi vào cỡ `10.000 × log₂(10.000) ≈ 130.000` lần (số liệu minh họa). Do đó comparator phải **nhẹ**, tuyệt đối không gọi DB, không parse chuỗi lặp lại và không boxing số nguyên thủy.
- Nếu truyền `c == null`, Java dùng thứ tự tự nhiên (`Comparable`) và ném `ClassCastException` nếu phần tử không implement `Comparable`.

Sơ đồ dưới đây minh họa `TimSort` chạy chuỗi comparator `comparingLong(priceVnd).reversed().thenComparingLong(id)` và phát hiện sai phạm hợp đồng:

```flow
title: TimSort gọi chuỗi Comparator đa tiêu chí với tie-breaker
actors: ProductService, TimSort (List.sort), PriceComparator, IdTieBreaker
ProductService -> TimSort (List.sort): sort(products, byPriceDesc)
TimSort (List.sort) -> PriceComparator: compare(Áo #1: 199k, Mũ #2: 199k) | So giá giảm dần bằng Long.compare, không boxing.
PriceComparator --> TimSort (List.sort): 0 | Hai sản phẩm ngang giá.
TimSort (List.sort) -> IdTieBreaker: compare(Áo #1, Mũ #2) | thenComparingLong tự chạy khi tiêu chí trước trả 0.
IdTieBreaker --> TimSort (List.sort): -1 (1 < 2) | Thứ tự xác định tuyệt đối, không phụ thuộc dữ liệu gốc.
TimSort (List.sort) -> TimSort (List.sort): kiểm tra bất biến merge run | Nếu comparator tự viết tràn số/ngẫu nhiên -> vỡ hợp đồng.
TimSort (List.sort) --> ProductService: danh sách đã sắp ổn định (stable)
```

### 2.2 Các factory method Java 8+ và 3 điểm dễ nhầm

Từ Java 8, `Comparator` cung cấp bộ factory method giúp dựng comparator đọc như câu tiếng Anh và luôn dùng phép so chuẩn bên trong:

| Method | Mục đích & lưu ý quan trọng |
|---|---|
| `Comparator.comparing(fn)` | So theo khóa `Comparable` (dễ gây boxing nếu trả `Long`/`Integer`) |
| `comparingInt` / `comparingLong` / `comparingDouble` | So trực tiếp số nguyên thủy, **không tạo object rác** |
| `comparing(fn, keyComparator)` | Tách khóa rồi so bằng comparator riêng (như `nullsLast`, `Collator`) |
| `thenComparing(...)` / `thenComparingLong(...)` | Tiêu chí phụ khi tiêu chí trước trả `0` (**tie-breaker**) |
| `reversed()` | Đảo chiều **toàn bộ** comparator đứng trước nó |
| `nullsFirst(c)` / `nullsLast(c)` | Xử lý giá trị `null` thay vì ném `NullPointerException` |

Ba chi tiết dev Java đi làm rất hay nhầm:

1. **Vị trí `reversed()`:** `comparingLong(price).thenComparingLong(id).reversed()` đảo cả `price` lẫn `id`. Muốn chỉ đảo giá còn `id` vẫn tăng dần, đặt `reversed()` ngay sau `price`: `comparingLong(price).reversed().thenComparingLong(id)`.
2. **Suy luận kiểu khi ghép `.reversed()`:** `Comparator.comparing(p -> p.priceVnd()).reversed()` **không biên dịch** vì `.reversed()` cắt mất ngữ cảnh suy luận nên compiler coi `p` là `Object`. Luôn dùng method reference (`Product::priceVnd`) hoặc ghi rõ kiểu `(Product p) -> ...`.
3. **Tầng đặt `nullsLast`:**
   - `nullsLast(comparing(Product::ratingAvg))`: bảo vệ khi **bản thân `Product`** là `null`.
   - `comparing(Product::ratingAvg, nullsLast(reverseOrder()))`: bảo vệ khi **trường `ratingAvg`** là `null` (trường hợp thực tế hay gặp nhất).

### 2.3 Refactor `ProductSort` enum và phân trang Spring Data

Ta gom mọi kiểu sắp xếp của `Product` vào một enum duy nhất và ép mọi constant đều gắn `thenComparingLong(Product::id)` trong constructor để không ai có thể quên tie-breaker:

```java
public record Product(long id, String name, long priceVnd, Double ratingAvg) {}

public enum ProductSort {
    PRICE_ASC(Comparator.comparingLong(Product::priceVnd)),
    PRICE_DESC(Comparator.comparingLong(Product::priceVnd).reversed()),
    RATING(Comparator.comparing(
            Product::ratingAvg,
            Comparator.nullsLast(Comparator.reverseOrder()))), // điểm cao trước, null xếp cuối
    NAME(Comparator.comparing(
            Product::name,
            Collator.getInstance(Locale.forLanguageTag("vi-VN"))));

    private final Comparator<Product> comparator;

    ProductSort(Comparator<Product> primary) {
        this.comparator = primary.thenComparingLong(Product::id); // tie-breaker bắt buộc
    }

    public Comparator<Product> comparator() {
        return comparator;
    }
}
```

Khi sắp ở tầng controller/service, luôn sao chép sang `new ArrayList<>(products)` trước khi gọi `.sort(...)` vì danh sách trả về từ `List.of(...)` hoặc `Stream.toList()` là bất biến (gọi `sort` trực tiếp sẽ ném `UnsupportedOperationException`).

Còn với **lỗi phân trang lặp sản phẩm ở database**, cùng nguyên tắc tie-breaker được áp dụng trực tiếp vào `Pageable` của Spring Data JPA:

```java
Pageable page = PageRequest.of(
        pageIndex,
        20,
        Sort.by(Sort.Order.asc("priceVnd"), Sort.Order.asc("id")) // id làm tie-breaker
);
Page<ProductEntity> result = productRepository.findByCategoryId(categoryId, page);
```

Spring Data sinh câu lệnh `ORDER BY p.price_vnd ASC, p.id ASC`. Đừng quên tạo index khớp thứ tự `CREATE INDEX ON products (category_id, price_vnd, id)` để PostgreSQL không phải sort lại toàn bộ bảng.

## 3. `TreeSet`/`TreeMap`, `Comparable` cho Value Object và `PriorityQueue`

Mục này giải thích vì sao `TreeSet` làm mất sản phẩm cùng giá, cách viết `Comparable` đúng hợp đồng cho value object và cách dùng hàng đợi ưu tiên.

### 3.1 Vì sao `TreeSet` nuốt mất sản phẩm cùng giá?

Khác với `HashSet` dùng `hashCode()` và `equals()`, **`TreeSet` bọc quanh `TreeMap` (cây đỏ-đen) và không bao giờ gọi `equals()`**. Khi thêm phần tử:

1. Cây rỗng: phần tử trở thành nút gốc; Java gọi `compare(key, key)` một lần để kiểm tra kiểu (nếu không có comparator và không `Comparable` thì ném `ClassCastException` ngay bước này).
2. Các phần tử sau: đi trái/phải theo dấu của `compare`.
3. Gặp nút có `compare == 0`: cây kết luận **đã tồn tại**. `TreeSet.add` trả `false` và bỏ phần tử mới; `TreeMap.put` **ghi đè value** nhưng giữ nguyên key cũ. Cả `contains()` và `remove()` cũng chỉ dựa vào `compare`.

Sơ đồ dưới đây tái hiện đúng lỗi mất 360 sản phẩm của ShopNow:

```flow
title: TreeSet sắp theo giá "nuốt" sản phẩm cùng giá
actors: ProductService, TreeSet, TreeMap (cây), Comparator
ProductService -> TreeSet: add(Áo #1, 199.000đ) | Tập đang rỗng.
TreeSet -> TreeMap (cây): put(Áo #1) | TreeSet thực chất là lớp bọc quanh TreeMap.
TreeMap (cây) -> Comparator: compare(Áo #1, Áo #1) | Tự so với chính nó để kiểm tra kiểu.
TreeMap (cây) --> TreeSet: thành nút gốc
ProductService -> TreeSet: add(Mũ #2, 199.000đ) | Sản phẩm khác hẳn, chỉ trùng giá.
TreeSet -> TreeMap (cây): put(Mũ #2)
TreeMap (cây) -> Comparator: compare(Mũ #2, Áo #1)
Comparator --> TreeMap (cây): 0 | Comparator chỉ nhìn giá nên báo "ngang nhau".
TreeMap (cây) -> TreeMap (cây): coi là trùng khóa, bỏ qua | Không gọi equals() ở bất kỳ bước nào.
TreeSet --> ProductService: false | Không exception; Mũ #2 biến mất lặng lẽ.
```

Ví dụ kinh điển ngay trong JDK là `BigDecimal`: `new BigDecimal("2.0")` và `new BigDecimal("2.00")` có `compareTo == 0` nhưng `equals == false` (khác `scale`). Kết quả là `HashSet` giữ cả 2 phần tử, còn `TreeSet` chỉ giữ 1!

### 3.2 Refactor Top 10, `Money` (`Comparable`) và `PriorityBlockingQueue`

**Sửa lỗi Top 10 rẻ nhất:** Nếu cần tập luôn có thứ tự khi thêm/xóa liên tục, truyền comparator đã có tie-breaker `id` vào `TreeSet`. Còn nếu chỉ lấy Top 10 một lần trên danh sách vừa đọc, dùng `Stream.sorted(...).limit(10)` (hoặc `PriorityQueue` cố định kích thước K đạt O(n log K) với hàng triệu phần tử — xem [Collections bên trong](java-collections-internals)):

```java
// ĐÚNG 1: dùng TreeSet có tie-breaker id -> không bao giờ nuốt sản phẩm cùng giá
TreeSet<Product> ordered = new TreeSet<>(ProductSort.PRICE_ASC.comparator());
ordered.addAll(products);

// ĐÚNG 2: chỉ cần Top 10 một lần -> gọn hơn, không cần dựng cây
List<Product> top10 = products.stream()
        .sorted(ProductSort.PRICE_ASC.comparator())
        .limit(10)
        .toList();
```

**Thứ tự tự nhiên cho value object (`Comparable`):** `Money` có thứ tự hiển nhiên khi cùng đơn vị tiền tệ và nhất quán với `equals` của `record`:

```java
public record Money(long amountMinor, String currency) implements Comparable<Money> {
    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    @Override
    public int compareTo(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException(
                    "Không so sánh được " + currency + " với " + other.currency);
        }
        return Long.compare(amountMinor, other.amountMinor);
    }
}
```

Ném `IllegalArgumentException` khi khác loại tiền là cố ý: tự bịa quy ước so `100 USD` với `100 VND` sẽ phá tính bắc cầu hoặc gây bug tiền tệ.

**Hàng đợi ưu tiên đơn VIP:** `Boolean` có thứ tự tự nhiên `false < true`, nên dùng `reverseOrder()` để `vip == true` đứng trước:

```java
record PendingOrder(long id, boolean vip, Instant createdAt) {}

Comparator<PendingOrder> processingOrder = Comparator
        .comparing(PendingOrder::vip, Comparator.reverseOrder()) // VIP trước
        .thenComparing(PendingOrder::createdAt)                  // đơn cũ trước
        .thenComparingLong(PendingOrder::id);                    // tie-breaker duy nhất

PriorityBlockingQueue<PendingOrder> queue =
        new PriorityBlockingQueue<>(1_000, processingOrder);
```

Lưu ý khi dùng `PriorityQueue` / `PriorityBlockingQueue`: cấu trúc heap chỉ đảm bảo **phần tử đầu** (`poll()`/`take()`) là nhỏ nhất; duyệt bằng `for-each` hay `toString()` sẽ không ra thứ tự đã sắp.

## 4. Sắp xếp chuỗi tiếng Việt: Unicode vs `Collator` và `CollationKey`

`String.compareTo` so từng đơn vị UTF-16 (`char`) theo mã số. Chữ hoa có mã nhỏ hơn chữ thường (`"Zippo"` trước `"apple"`), còn chữ tiếng Việt có dấu mang mã lớn hơn toàn bộ Latin cơ bản (`'Á'` là `U+00C1`, `'Đ'` là `U+0110`, đều lớn hơn `'Z'` `U+005A`). Do đó `"Áo khoác"` và `"Đèn bàn"` bị đẩy xuống sau `"Zippo"`.

**`Collator`** (`java.text`) so chuỗi theo bảng quy tắc đa cấp của từng ngôn ngữ (**cấp 1:** chữ cái gốc `A, B, Đ...`, **cấp 2:** dấu, **cấp 3:** hoa/thường; mặc định `strength` là `TERTIARY`, đặt `Collator.PRIMARY` nếu muốn bỏ qua dấu và hoa/thường). Dùng `Locale.forLanguageTag("vi-VN")` (hoặc `Locale.of("vi", "VN")` từ Java 19+; constructor `new Locale(...)` đã deprecated từ Java 19).

**Lưu ý hiệu năng & đa luồng quan trọng:** Trong JDK, `RuleBasedCollator.compare` và `getCollationKey` được khai báo **`synchronized`**. Chia sẻ một instance `Collator` tĩnh giữa nhiều HTTP thread sẽ không sai dữ liệu nhưng biến mọi request sort tiếng Việt thành hàng đợi tuần tự trên một lock duy nhất! Trên đường nóng hoặc danh sách lớn, hãy tạo `Collator` cục bộ trong method (hoặc `.clone()`) và tính sẵn **`CollationKey`** một lần cho mỗi chuỗi để chỉ phải so mảng byte:

```java
public List<Product> sortByNameVi(List<Product> products) {
    Collator collator = Collator.getInstance(Locale.forLanguageTag("vi-VN"));
    record Keyed(Product product, CollationKey key) {} // local record Java 16+

    return products.stream()
            .map(p -> new Keyed(p, collator.getCollationKey(p.name())))
            .sorted(Comparator.comparing(Keyed::key)
                    .thenComparingLong(k -> k.product().id()))
            .map(Keyed::product)
            .toList();
}
```

Với danh sách lớn có phân trang từ database, đừng tải lên Java để sort; hãy cấu hình **collation ICU tiếng Việt** ngay trên cột PostgreSQL để `ORDER BY name, id` vừa đúng ngôn ngữ vừa dùng được index.

**Unit test kiểm chứng cả 3 lỗi cũ** (`TreeSet` không mất sản phẩm, `null` rating xếp cuối, và thứ tự tên tiếng Việt):

```java
@Test
void sortAndTreeSetHandleTiesNullsAndVietnamese() {
    var p1 = new Product(1L, "Áo khoác", 199_000, null);
    var p2 = new Product(2L, "Zippo", 199_000, 4.8);
    var p3 = new Product(3L, "Đèn bàn", 199_000, 4.5);

    TreeSet<Product> set = new TreeSet<>(ProductSort.PRICE_ASC.comparator());
    set.addAll(List.of(p1, p2, p3));
    assertThat(set).hasSize(3); // Không mất sản phẩm cùng giá

    List<Product> byRating = new ArrayList<>(List.of(p1, p2, p3));
    byRating.sort(ProductSort.RATING.comparator());
    assertThat(byRating).extracting(Product::id).containsExactly(2L, 3L, 1L);

    List<Product> byName = sortByNameVi(List.of(p2, p3, p1));
    assertThat(byName).extracting(Product::name)
            .containsExactly("Áo khoác", "Đèn bàn", "Zippo");
}
```

## 5. Bẫy thường gặp và over-engineering

Các bẫy dưới đây đều biên dịch êm ái và chỉ lộ ra khi gặp dữ liệu thật trên production.

### 5.1 Comparator không nhất quán với `equals` trong `TreeSet` / `TreeMap`

- **Triệu chứng:** `TreeSet` bị thiếu phần tử so với đầu vào; `contains(x)` trả `true` cho sản phẩm chưa từng thêm; `TreeMap` âm thầm ghi đè value của khóa khác.
- **Nguyên nhân:** Comparator chỉ so theo tiêu chí dễ trùng (giá, ngày) và trả `0` cho hai object khác nhau; cây đỏ-đen coi `compare == 0` là trùng.
- **Cách phát hiện:** So `treeSet.size()` với `new HashSet<>(input).size()`; viết unit test chèn ít nhất 2 phần tử trùng giá trị tiêu chí chính.
- **Cách sửa:** Luôn thêm tie-breaker duy nhất (`thenComparingLong(Product::id)`); hoặc đổi sang `List.sort` nếu không cần cấu trúc tập duy trì thứ tự liên tục.

### 5.2 TimSort ném `"Comparison method violates its general contract!"`

- **Triệu chứng:** API trả HTTP 500 với `IllegalArgumentException` từ `java.util.TimSort.mergeHi` / `mergeLo`, chỉ nổ ngẫu nhiên trên vài tập dữ liệu lớn (≥ 32 phần tử).
- **Nguyên nhân:** Comparator vi phạm đối xứng/bắc cầu do: trừ `int` bị tràn số (`a - b`), so dựa trên trường thay đổi trong lúc sort (giá lấy từ cache đang cập nhật), xử lý `null` một chiều (`if (a == null) return -1` mà quên kiểm tra `b`), hoặc trả giá trị ngẫu nhiên để "xáo trộn".
- **Cách phát hiện:** Tìm `TimSort` trong stack trace; chạy property test kiểm tra `Integer.signum(c.compare(a, b)) == -Integer.signum(c.compare(b, a))` trên nhiều cặp dữ liệu biên.
- **Cách sửa:** Dựng comparator bằng factory method chuẩn; chụp dữ liệu vào `record` bất biến trước khi sort; muốn xáo trộn dùng `Collections.shuffle`.

:::pitfall Không tắt kiểm tra TimSort bằng cờ JVM cũ
Cờ `-Djava.util.Arrays.useLegacyMergeSort=true` chỉ đổi về merge sort cũ không kiểm tra hợp đồng. Bug thứ tự sai vẫn còn nguyên trên production, chỉ là JVM không báo lỗi nữa. Hãy sửa thẳng comparator.
:::

### 5.3 `NullPointerException` khi khóa so sánh là `null`

- **Triệu chứng:** Chức năng sắp xếp theo `ratingAvg` hoặc `updatedAt` ném NPE ngay khi có bản ghi đầu tiên mang giá trị `null`.
- **Nguyên nhân:** `Comparator.comparing(Product::ratingAvg)` gọi `compareTo` trên `null`, hoặc đặt `nullsLast(...)` bọc nhầm ra ngoài cùng thay vì bọc comparator của khóa.
- **Cách phát hiện:** Stack trace dừng ở `Comparator.lambda$comparing...`; test thiếu case có field `null`.
- **Cách sửa:** Dùng `Comparator.comparing(Product::ratingAvg, Comparator.nullsLast(Comparator.naturalOrder()))` và chốt rõ với nghiệp vụ xem `null` đứng đầu hay cuối.

### 5.4 Ép entity cài `Comparable` hoặc sắp chuỗi tiếng Việt bằng `compareTo`

- **Triệu chứng:** Entity như `Product` implement `Comparable` theo `priceVnd`, vài tháng sau đội khác đổi sang so theo `name` làm gãy hàng loạt chỗ đang gọi `.sorted()` ngầm; hoặc tên tiếng Việt hiển thị bị sai thứ tự (`Á`, `Đ` sau `Z`).
- **Nguyên nhân:** Ép thứ tự nghiệp vụ vốn dễ đổi vào `Comparable` (over-engineering / chọn sai công cụ); hoặc dùng `String.compareTo` (mã UTF-16) cho chuỗi hiển thị người Việt.
- **Cách phát hiện:** Thấy entity domain (`Order`, `Product`, `User`) implement `Comparable`; hoặc test danh sách tên bắt đầu bằng `Á`, `Đ`, `Ư` cùng chữ thường.
- **Cách sửa:** Chỉ cài `Comparable` cho value object có thứ tự hiển nhiên (`Money`, `Version`); dùng các `Comparator` đặt tên rõ nghĩa cho entity, và dùng `Collator` (`vi-VN`) hoặc collation DB cho chuỗi hiển thị.

## 6. Trade-off và khi nào không dùng

Chỉ chọn sắp xếp trong Java khi tập dữ liệu nhỏ và đã nằm sẵn trong bộ nhớ — tuyệt đối không kéo 100.000 dòng từ database lên chỉ để `.sort()` rồi cắt 20 dòng phân trang.

| Phương án | Ưu điểm | Đánh đổi / Giới hạn | Chọn khi |
|---|---|---|---|
| `Comparable` trong class | Gọn, tự dùng với `sorted()`, `TreeSet()` | Chỉ có **1** thứ tự; sửa class mới đổi được | Value object có thứ tự duy nhất (`Money`, `LocalDate`) |
| `Comparator` bên ngoài | Đa tiêu chí, dễ ghép, không chạm class gốc | Phải truyền tường minh ở chỗ gọi | Thứ tự theo màn hình / nghiệp vụ (`ProductSort`) |
| `ORDER BY` trong DB | Dùng index, đúng toàn bộ dữ liệu phân trang | Tiêu chí phải viết được bằng SQL, phụ thuộc collation DB | Dữ liệu lớn, có phân trang (`ORDER BY ..., id`) |
| `TreeSet` / `TreeMap` | Luôn có thứ tự khi thêm/bớt, hỗ trợ `floor`/`subMap` | Comparator phải có tie-breaker duy nhất | Cập nhật liên tục + truy vấn khoảng |
| `PriorityQueue` | Lấy min/max O(log n), tốt cho Top K | Chỉ phần tử đầu đúng thứ tự, duyệt không theo thứ tự | Hàng đợi ưu tiên, Top K trên luồng dữ liệu lớn |

Cây quyết định nhanh khi gặp yêu cầu sắp xếp:

```text
Cần sắp xếp dữ liệu?
├─ Dữ liệu ở DB hoặc có phân trang  -> ORDER BY <cột>, id (kèm index)
└─ Dữ liệu nhỏ đã có trong RAM
   ├─ Sắp 1 lần rồi trả về          -> List.sort(...thenComparing(id))
   ├─ Thêm/bớt liên tục, cần range  -> TreeSet/TreeMap + tie-breaker id
   ├─ Chỉ lấy ưu tiên nhất / Top K  -> PriorityQueue
   └─ Chuỗi hiển thị tiếng Việt     -> Collator("vi-VN") / CollationKey
```

## 7. Checklist khi Review PR

Năm điểm soi nhanh mỗi khi PR có động tới `sort`, `TreeSet`, `Comparator` hoặc phân trang:

- **Có biểu thức trừ `(a, b) -> a.x - b.x` không?** Bắt buộc đổi sang `Integer.compare`/`Long.compare` hoặc `Comparator.comparingInt/Long`.
- **Có dùng `comparing()` cho kiểu nguyên thủy (`int`, `long`, `double`) không?** Đổi sang `comparingInt/Long/Double` để tránh boxing hàng trăm nghìn object.
- **Vị trí `.reversed()` và `nullsLast()` đã đúng tầng chưa?** Kiểm tra xem `.reversed()` có vô tình đảo luôn tie-breaker hay `nullsLast()` có đang bọc nhầm object thay vì field có thể `null`.
- **Comparator đưa vào `TreeSet`/`TreeMap` hoặc `Pageable` phân trang đã có tie-breaker duy nhất (`id`) chưa?** Thiếu là chắc chắn mất phần tử hoặc lặp trang.
- **Có gọi `list.sort(...)` trực tiếp lên list đầu vào hoặc `List.of(...)`/`Stream.toList()` không?** Cần tạo bản sao `new ArrayList<>(...)` trước khi sắp xếp tại chỗ.

## 8. Góc phỏng vấn

Phỏng vấn Java Core hay mở đầu bằng câu hỏi phân biệt `Comparable` và `Comparator`, rồi xoáy nhanh sang hợp đồng TimSort, `TreeSet` và phân trang thực tế.

:::interview "`Comparable` và `Comparator` khác nhau thế nào? Dựng comparator nhiều tiêu chí ra sao?"
**Trả lời thực chiến:**
- `Comparable.compareTo(other)` nằm trong chính class để định nghĩa **một** thứ tự tự nhiên duy nhất (hợp với value object như `Money`, `LocalDate`). `Comparator.compare(a, b)` nằm bên ngoài, cho phép định nghĩa nhiều cách sắp xếp khác nhau cho cùng một class (`ProductSort` theo giá, điểm, tên) mà không sửa class gốc.
- Cả hai trả âm / 0 / dương (chỉ dấu có nghĩa) và phải thỏa hợp đồng: đối xứng về dấu, bắc cầu, nhất quán ngang nhau.
- Từ Java 8+, dựng bằng `Comparator.comparingLong(Product::priceVnd).reversed().thenComparing(Product::ratingAvg, nullsLast(reverseOrder())).thenComparingLong(Product::id)` — tránh boxing bằng `comparingLong`, xử lý `null` bằng `nullsLast`, luôn kết thúc bằng tie-breaker `id`.

**Follow-up hay gặp:**
- *"Vì sao `(a, b) -> a - b` là comparator sai?"* → Phép trừ hai `int` bị tràn số khi hiệu vượt ±2,1 tỉ (ví dụ `Integer.MIN_VALUE - 1` thành số dương), làm đảo dấu kết quả, phá vỡ hợp đồng và có thể khiến TimSort ném `IllegalArgumentException`.
- *"`List.sort` có stable không và điều đó mang ý nghĩa gì?"* → Có, `List.sort` dùng **TimSort** (stable sort), nghĩa là các phần tử ngang nhau giữ nguyên thứ tự tương đối ban đầu; riêng mảng nguyên thủy (`int[]`) dùng Dual-Pivot Quicksort không stable.
- *"Sắp tên tiếng Việt làm sao để 'Ánh' đứng sau 'An' chứ không đứng sau 'Zung'?"* → Dùng `Collator.getInstance(Locale.forLanguageTag("vi-VN"))` (hoặc tính sẵn `CollationKey` cho đường nóng để tránh contention vì `RuleBasedCollator.compare` là `synchronized`); nếu phân trang từ DB thì dùng collation ICU của PostgreSQL.

**Bị trừ điểm:** Chỉ trả lời "`Comparable` ở `java.lang`, `Comparator` ở `java.util`" mà không nói về số thứ tự, hợp đồng hay đặt `.reversed()` sai chỗ làm đảo cả tie-breaker.
:::

:::interview "Vì sao `TreeSet` có thể làm mất phần tử dù `equals()` trả về `false`? Comparator sai hợp đồng gây ra lỗi gì?"
**Trả lời thực chiến:**
- `TreeSet` bọc quanh `TreeMap` (cây đỏ-đen) và **chỉ gọi `compare()`** để điều hướng cây và xác định trùng, hoàn toàn không gọi `equals()` hay `hashCode()`. Khi comparator trả `0` cho hai object khác nhau (ví dụ hai sản phẩm cùng giá), `TreeSet.add` trả `false` và bỏ qua phần tử mới, còn `TreeMap.put` ghi đè value.
- Ví dụ ngay trong JDK: `new BigDecimal("2.0")` và `new BigDecimal("2.00")` có `compareTo == 0` nhưng `equals == false` → `HashSet` giữ 2 phần tử, `TreeSet` chỉ giữ 1.
- Nếu comparator vi phạm hợp đồng (tràn số, dữ liệu đổi lúc đang sort, xử lý `null` một chiều), TimSort sẽ ném `IllegalArgumentException: Comparison method violates its general contract!` ở một số tập dữ liệu. Cách sửa là thêm tie-breaker duy nhất (`id`) và dùng factory method chuẩn — tuyệt đối không tắt kiểm tra bằng `useLegacyMergeSort`.

**Follow-up hay gặp:**
- *"Vì sao truy vấn phân trang `ORDER BY price` hay bị lặp sản phẩm giữa trang 1 và trang 2?"* → Với các dòng cùng giá, database không cam kết thứ tự giữa hai query độc lập. Phải thêm cột duy nhất làm tie-breaker (`ORDER BY price, id`) kèm index tương ứng.
- *"Khi nào chọn `PriorityQueue` thay vì `TreeSet` để lấy Top N?"* → Khi chỉ cần Top N từ một tập lớn (hàng triệu phần tử) mà không cần truy vấn khoảng hay duy trì toàn bộ tập đã sắp: giữ min-heap `PriorityQueue` cỡ N chỉ tốn O(n log N) thời gian và O(N) bộ nhớ thay vì O(n log n) và O(n).

**Bị trừ điểm:** Nói "`TreeSet` dùng `hashCode`/`equals` giống `HashSet`" hoặc khuyên bật cờ `-Djava.util.Arrays.useLegacyMergeSort=true`.
:::

## Key takeaways

- `Comparable` định nghĩa một thứ tự tự nhiên cho value object (`Money`); `Comparator` định nghĩa nhiều thứ tự nghiệp vụ bên ngoài (`ProductSort`).
- Không bao giờ viết `a - b`; dùng `comparingLong`, `thenComparing`, `reversed` và `nullsLast` đúng tầng để chuẩn hợp đồng và tránh boxing.
- `TreeSet`/`TreeMap` coi `compare == 0` là trùng và không gọi `equals()`; luôn gắn tie-breaker duy nhất (`id`) cho cả `TreeSet` lẫn `ORDER BY` phân trang.
- TimSort là thuật toán stable O(n log n) dùng trong `List.sort`; gặp lỗi vi phạm hợp đồng phải sửa comparator, không dùng cờ `useLegacyMergeSort`.
- Sắp chuỗi hiển thị tiếng Việt bằng `Collator` (`vi-VN`) hoặc `CollationKey` (tránh lock contention), không dùng `String.compareTo`.
