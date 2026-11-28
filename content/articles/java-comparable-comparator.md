---
id: art-java-comparable-comparator
slug: java-comparable-comparator
title: "So sánh và sắp xếp trong Java: Comparable, Comparator và các bẫy"
summary: "Comparable khác Comparator thế nào, cách ghép nhiều tiêu chí bằng comparing/thenComparing, xử lý null, sắp xếp tiếng Việt, và vì sao TreeSet làm mất phần tử khi comparator không nhất quán với equals."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 32
tags: [comparable, comparator, sorting, treeset, collator, timsort]
updatedAt: 2026-11-28
relatedQuestions: [q-java-36, q-java-37]
relatedArticles: [java-core-essentials, java-collections-internals]
---

Trang danh sách sản phẩm sắp theo giá, bảng xếp hạng người bán theo điểm, hàng đợi ưu tiên đơn hàng VIP: mọi chức năng đó đều dựa vào một câu hỏi rất nhỏ, "object này đứng trước hay sau object kia". Trả lời sai câu hỏi đó gây ra những lỗi khó tìm: sản phẩm biến mất khỏi `TreeSet`, phân trang lặp sản phẩm, tên "Ánh" đứng sau "Zung". Bài này giải thích hai interface `Comparable` và `Comparator`, hợp đồng mà chúng phải tuân theo, và cách dùng đúng trong code backend.

## 1. Tổng quan: so sánh object trong Java là gì và tại sao cần

Mục này trả lời: Java so sánh hai object để sắp xếp bằng cách nào, hai interface khác nhau ra sao, và vì sao một comparator viết sai lại gây mất dữ liệu.

### 1.1 Vấn đề cần giải quyết

Trang tìm kiếm của **ShopNow** cho phép khách sắp sản phẩm theo giá, theo điểm đánh giá, theo tên. Ba lỗi được báo trong cùng một tuần:

- Khách sắp theo giá tăng dần và xem trang 2: vài sản phẩm của trang 1 lại xuất hiện, vài sản phẩm khác không bao giờ hiện.
- Một service gom sản phẩm vào `TreeSet` sắp theo giá để lấy "10 sản phẩm rẻ nhất". Với 1.000 sản phẩm đầu vào, tập chỉ còn 640 phần tử, không có exception nào.
- Sắp theo tên, "Áo khoác", "Đèn bàn" xếp **sau** "Zippo". Khách tưởng sản phẩm không tồn tại.

Không lỗi nào làm service sập. Tất cả đều đến từ cách **định nghĩa thứ tự** giữa hai object.

### 1.2 So sánh object là gì

Với số, thứ tự đã có sẵn: `3 < 5`. Với object như `Product`, Java không biết "nhỏ hơn" nghĩa là gì: rẻ hơn, tên đứng trước, hay mới hơn? Bạn phải tự định nghĩa bằng một trong hai interface:

- **`Comparable<T>`**: class **tự nói** thứ tự "mặc định" của nó, qua method `compareTo(T other)`. Gọi là **thứ tự tự nhiên** (natural ordering). `String`, `Integer`, `LocalDate`, `BigDecimal` đều implement `Comparable`.
- **`Comparator<T>`**: một object **bên ngoài** định nghĩa một cách sắp xếp, qua method `compare(T a, T b)`. Một class có thể có nhiều comparator: theo giá, theo tên, theo điểm.

Cả hai method trả về một số `int` theo cùng quy ước: **âm** nếu `a` đứng trước `b`, **0** nếu coi như ngang nhau, **dương** nếu `a` đứng sau `b`. Chỉ có **dấu** là có nghĩa, độ lớn thì không.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một lớp học xếp hàng. `Comparable` giống quy định của nhà trường: "xếp theo số thứ tự trong sổ điểm", ghi luôn vào hồ sơ mỗi học sinh. `Comparator` giống yêu cầu của từng thầy cô: thầy thể dục xếp theo chiều cao, cô văn nghệ xếp theo giọng hát. Cùng một nhóm học sinh, nhiều cách xếp, không ai phải sửa hồ sơ.

Phép so sánh này đúng ở chỗ phân biệt thứ tự "gắn với class" và thứ tự "theo nhu cầu". Nó không nói tới hợp đồng: một thầy cô xếp hàng mâu thuẫn ("An đứng trước Bình, Bình trước Chi, Chi trước An") sẽ làm cả hàng rối. Comparator mâu thuẫn trong Java cũng vậy, mục 3 nói kỹ.

**Vị trí trong hệ thống.** Comparator không đứng một mình mà được các cấu trúc khác gọi tới:

```text
                       ┌──────────────── gọi compare(a, b) ───────────┐
                       ▼                                              │
  Comparator<Product>  ◀── List.sort / Stream.sorted  (sắp một lần)   │
                       ◀── TreeSet / TreeMap          (giữ luôn thứ tự)
                       ◀── PriorityQueue              (lấy phần tử đầu)
                       ◀── Collections.max/min, binarySearch
```

### 1.3 Dùng để làm gì

- **Sắp danh sách trả về cho client**: sản phẩm theo giá, đơn hàng theo ngày tạo mới nhất.
- **Giữ tập luôn có thứ tự**: `TreeMap<LocalDate, Revenue>` để lấy doanh thu theo khoảng ngày.
- **Hàng đợi ưu tiên**: `PriorityQueue` xử lý đơn của khách VIP trước, đơn cũ trước đơn mới.
- **Tìm lớn nhất, nhỏ nhất**: sản phẩm có điểm cao nhất, người bán có tỉ lệ huỷ thấp nhất.
- **Top N**: 10 sản phẩm bán chạy nhất mà không cần sắp cả danh sách.

### 1.4 Vì sao chọn Comparable hay Comparator (và khi nào không sắp trong Java)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `Comparable` trong class | Một thứ tự mặc định rõ ràng, collection tự dùng | Chỉ có **một** thứ tự; sửa class mới đổi được | Kiểu giá trị có thứ tự hiển nhiên: `Money`, `Version`, `Sku` |
| `Comparator` riêng | Nhiều thứ tự, không sửa class, ghép tiêu chí dễ | Phải truyền vào mỗi chỗ dùng | Thứ tự theo nghiệp vụ: giá, điểm, tên |
| `ORDER BY` trong database | Sắp trên toàn bộ dữ liệu, dùng được index, phân trang đúng | Phải biết trước tiêu chí; collation của DB quyết định | Dữ liệu lớn, có phân trang |

**Khi nào không nên sắp trong Java:**

- **Dữ liệu cần phân trang từ database.** Kéo 100.000 dòng lên để sắp trong bộ nhớ rồi cắt 20 dòng là lãng phí và chậm; dùng `ORDER BY` kèm index.
- **Không có thứ tự tự nhiên rõ ràng.** `Product` không nên implement `Comparable`, vì "sản phẩm A nhỏ hơn B" không có nghĩa duy nhất; dùng các `Comparator` có tên.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Lớp Object, equals/hashCode, String](java-core-essentials) (hợp đồng `equals`).

- **Mục 2**: thuật ngữ và hợp đồng của phép so sánh.
- **Mục 3**: thuật toán sắp xếp của Java gọi comparator thế nào, `TreeSet` dùng comparator để quyết định "trùng", các factory method của `Comparator`, so sánh chuỗi.
- **Mục 4**: sửa ba lỗi của ShopNow và thêm vài tình huống hay gặp.
- **Mục 5–6**: các bẫy kinh điển và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được comparator nhiều tiêu chí đúng hợp đồng, biết khi nào `TreeSet` làm mất phần tử, và sắp tên tiếng Việt đúng thứ tự.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ và nêu hợp đồng mà mọi phép so sánh phải tuân theo. Hầu hết bẫy ở mục 5 là vi phạm một điều trong hợp đồng này.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Natural ordering** | Thứ tự mặc định do class định nghĩa qua `Comparable` | `String` theo bảng chữ cái Unicode |
| **`compareTo` / `compare`** | Trả âm, 0, dương để chỉ trước, ngang, sau | `Long.compare(a, b)` |
| **Consistent with equals** | `compare(a, b) == 0` đúng khi và chỉ khi `a.equals(b)` | `String` thoả; `BigDecimal` không |
| **Stable sort** | Sắp xếp giữ nguyên thứ tự ban đầu của các phần tử ngang nhau | `List.sort` là stable |
| **Tie-breaker** | Tiêu chí phụ dùng khi tiêu chí chính bằng nhau | Cùng giá thì so theo `id` |
| **Key extractor** | Hàm lấy ra giá trị dùng để so sánh | `Product::priceVnd` |
| **TimSort** | Thuật toán sắp xếp object của Java, lai giữa merge sort và insertion sort | Dùng trong `List.sort` |
| **Collator** | So sánh chuỗi theo quy tắc ngôn ngữ, không theo mã Unicode | `Collator.getInstance(Locale.forLanguageTag("vi-VN"))` |

**Hợp đồng của phép so sánh.** Javadoc của `Comparator` yêu cầu ba điều, viết lại bằng lời thường:

1. **Đối xứng về dấu:** nếu `a` trước `b` thì `b` phải sau `a`. Tức `compare(a, b)` và `compare(b, a)` trái dấu (hoặc cùng bằng 0).
2. **Bắc cầu:** `a` trước `b` và `b` trước `c` thì `a` phải trước `c`.
3. **Ngang nhau là ngang nhau với mọi người:** nếu `compare(a, b) == 0` thì `a` và `b` phải cho cùng kết quả khi so với bất kỳ `c` nào.

Ngoài ra Javadoc **khuyến nghị mạnh** (không bắt buộc) điều thứ tư: **nhất quán với `equals`**. Không thoả điều này, các tập có thứ tự như `TreeSet` sẽ cư xử khác `HashSet` (mục 3.3).

**Mô hình tư duy.** Một comparator là một **cái cân hai đĩa**: đặt `a` và `b` lên, nó chỉ trả lời "bên nào nặng hơn hay cân bằng". Thuật toán sắp xếp và cây đỏ đen không bao giờ nhìn vào bên trong object; chúng chỉ tin cái cân. Cân sai thì mọi thứ dựng trên nó đều sai, mà không ai báo lỗi.

## 3. Cơ chế hoạt động

Mục này đi qua bốn cơ chế: thuật toán sắp xếp gọi comparator thế nào, `TreeSet`/`TreeMap` dùng nó để quyết định "trùng", các factory method của `Comparator` ghép tiêu chí ra sao, và so sánh chuỗi bên dưới làm gì.

### 3.1 `List.sort` gọi comparator thế nào

Khi bạn gọi `products.sort(byPrice)`, chuỗi lời gọi diễn ra như sau (Java 8 trở đi):

1. `ArrayList.sort(c)` sắp thẳng mảng bên trong của nó bằng `Arrays.sort(elementData, 0, size, c)`. Với các `List` khác, method `default` của `List` chép phần tử ra mảng, sắp, rồi ghi ngược lại. `Collections.sort(list, c)` chỉ gọi `list.sort(c)`.
2. Nếu `c` là `null`, Java dùng **thứ tự tự nhiên**: mọi phần tử phải implement `Comparable`, nếu không sẽ ném `ClassCastException` lúc chạy.
3. Với mảng object, `Arrays.sort` dùng **TimSort**. Mảng nhỏ (dưới 32 phần tử) được sắp bằng insertion sort; mảng lớn được chia thành các đoạn đã có thứ tự sẵn (gọi là **run**), rồi trộn các run lại theo kiểu merge sort.
4. Trong mọi bước, TimSort chỉ hỏi `c.compare(a, b)`. Nó không đọc field nào của `Product`.
5. Khi trộn, nếu hai phần tử ngang nhau (`compare` trả 0), TimSort luôn lấy phần tử bên trái trước. Nhờ vậy sắp xếp là **stable**: phần tử ngang nhau giữ nguyên thứ tự ban đầu.
6. TimSort có vài phép kiểm tra nội bộ. Nếu phát hiện kết quả so sánh mâu thuẫn (vi phạm hợp đồng ở mục 2), nó ném `IllegalArgumentException: Comparison method violates its general contract!`. Phát hiện này **không chắc chắn xảy ra**: cùng một comparator sai có thể chạy êm với dữ liệu này và nổ với dữ liệu khác.

**Chi phí.** TimSort tốn O(n log n) phép so sánh ở trường hợp xấu và gần O(n) khi dữ liệu đã gần có thứ tự (ví dụ danh sách đơn hàng vốn đã theo thời gian, chỉ lệch vài phần tử). Nó cần thêm bộ nhớ tạm tối đa khoảng n/2 tham chiếu. Với 10.000 sản phẩm, số lần gọi `compare` vào khoảng 10.000 × log₂(10.000) ≈ 130.000 (số liệu minh hoạ, ước lượng bậc). Vì vậy comparator phải **rẻ**: không gọi database, không tạo object lớn, không parse chuỗi mỗi lần.

**Mảng kiểu nguyên thuỷ thì khác.** `Arrays.sort(int[])`, `Arrays.sort(long[])` dùng **Dual-Pivot Quicksort**, không stable. Với số nguyên thuỷ, stable hay không chẳng có ý nghĩa (hai số `5` không phân biệt được), nên không ảnh hưởng gì.

**Hệ quả thực tế:** vì sắp xếp là stable, bạn có thể sắp nhiều lần theo các tiêu chí khác nhau và thứ tự của lần trước vẫn được giữ cho các phần tử ngang nhau. Nhưng đừng dựa vào mẹo đó: viết một comparator đầy đủ với `thenComparing` (mục 3.4) rõ ràng hơn nhiều.

### 3.2 Vì sao `return a - b` là sai

Cách viết comparator "kinh điển" trong nhiều tài liệu cũ là `(a, b) -> a.priceVnd() - b.priceVnd()` với giá kiểu `int`. Nó đúng với số nhỏ và sai với số lớn:

1. Phép trừ hai `int` có thể **tràn số**: kết quả vượt khoảng ±2,1 tỉ bị quay vòng sang dấu ngược lại.
2. Ví dụ: `Integer.MIN_VALUE - 1` cho ra `2147483647` (dương), tức comparator khẳng định số âm nhỏ nhất **lớn hơn** 1.
3. Kết quả dấu sai làm vỡ hợp đồng đối xứng và bắc cầu, dẫn tới thứ tự sai hoặc exception của TimSort ở mục 3.1.

Với giá sản phẩm thật, chênh lệch hiếm khi vượt 2,1 tỉ đồng, nên lỗi này thường nằm im nhiều năm. Nó lộ ra ở những chỗ bất ngờ: so sánh điểm "ưu tiên" có giá trị đặc biệt `Integer.MIN_VALUE`, so sánh timestamp mili-giây bị ép về `int`. Cách đúng luôn là `Integer.compare(a, b)`, `Long.compare(a, b)`, hoặc `Comparator.comparingInt`.

Với số thực còn có thêm bẫy: so sánh bằng `<` và `>` xử lý sai `NaN` (mọi phép so sánh với `NaN` đều `false`, nên `NaN` "ngang bằng" mọi số). `Double.compare` coi `NaN` lớn hơn mọi số và phân biệt `-0.0` nhỏ hơn `0.0`, nhờ đó thoả hợp đồng.

**Hệ quả thực tế:** không bao giờ tự viết phép trừ hay chuỗi `if (a < b) return -1` cho số. Các method `compare` có sẵn vừa đúng vừa đọc dễ hơn.

### 3.3 `TreeSet` và `TreeMap` dùng comparator để quyết định "trùng"

`HashSet` dùng `hashCode` và `equals` để biết hai phần tử có trùng không. `TreeSet` thì **không dùng `equals`**. Nó là một `TreeMap` bên dưới (cây đỏ đen), và cây chỉ biết một phép toán: `compare`. Hai phần tử có `compare(a, b) == 0` bị coi là **cùng một phần tử**.

Sơ đồ dưới đây theo lỗi thứ hai của ShopNow: service thêm hai sản phẩm khác nhau nhưng cùng giá vào `TreeSet` sắp theo giá.

```flow
title: TreeSet sắp theo giá "nuốt" sản phẩm cùng giá
actors: ProductService, TreeSet, TreeMap (cây), Comparator
ProductService -> TreeSet: add(Áo #1, 199.000đ) | Tập đang rỗng.
TreeSet -> TreeMap (cây): put(Áo #1) | TreeSet chỉ là lớp bọc quanh một TreeMap.
TreeMap (cây) -> Comparator: compare(Áo #1, Áo #1) | Phần tử đầu tiên: tự so với chính nó để kiểm tra kiểu.
TreeMap (cây) --> TreeSet: thành nút gốc
ProductService -> TreeSet: add(Mũ #2, 199.000đ) | Sản phẩm khác hẳn, chỉ trùng giá.
TreeSet -> TreeMap (cây): put(Mũ #2)
TreeMap (cây) -> Comparator: compare(Mũ #2, Áo #1)
Comparator --> TreeMap (cây): 0 | Comparator chỉ nhìn giá, nên kết luận "ngang nhau".
TreeMap (cây) -> TreeMap (cây): coi là trùng khoá, không thêm nút | Với TreeMap.put thì value bị ghi đè; với TreeSet thì giữ phần tử cũ.
TreeSet --> ProductService: false | Không exception; Mũ #2 lặng lẽ biến mất.
```

Sơ đồ cho thấy không có bước nào gọi `equals`. Các bước khi cây đỏ đen thêm một phần tử:

1. Nếu cây rỗng, phần tử thành nút gốc. Java gọi `compare(key, key)` một lần để bảo đảm kiểu so sánh được; nếu không có comparator và phần tử không implement `Comparable`, đây là nơi `ClassCastException` được ném.
2. Từ nút gốc, so sánh phần tử mới với nút hiện tại: âm thì đi sang trái, dương thì sang phải.
3. Gặp nút có `compare == 0`: coi là đã tồn tại. `TreeMap.put` ghi đè value của nút đó và **giữ nguyên key cũ**; `TreeSet.add` trả `false`.
4. Gặp chỗ trống: gắn nút mới, rồi cân bằng lại cây (đổi màu, xoay) để chiều cao luôn khoảng log₂(n).

Cùng lý do, `contains`, `remove` của `TreeSet` cũng chỉ dùng `compare`. `treeSet.contains(mu2)` trả `true` dù `Mũ #2` chưa từng nằm trong tập, vì nó "ngang giá" với `Áo #1`.

**Ví dụ có sẵn trong JDK:** `BigDecimal` có `compareTo` **không nhất quán** với `equals`. `new BigDecimal("2.0")` và `new BigDecimal("2.00")` có `compareTo == 0` (cùng giá trị) nhưng `equals` là `false` (khác scale). Kết quả: `HashSet` chứa 2 phần tử, `TreeSet` chứa 1.

**Hệ quả thực tế:** comparator dùng cho `TreeSet`, `TreeMap` phải phân biệt được mọi phần tử khác nhau. Cách làm đơn giản nhất là thêm tie-breaker duy nhất ở cuối, thường là `id`.

### 3.4 Các factory method của `Comparator` ghép tiêu chí ra sao

Từ Java 8, `Comparator` là functional interface có nhiều method `static` và `default` để dựng comparator mà không viết `compare` bằng tay:

| Method | Làm gì |
|---|---|
| `Comparator.comparing(keyExtractor)` | So theo một khoá `Comparable` lấy từ object |
| `comparingInt` / `comparingLong` / `comparingDouble` | Như trên nhưng khoá là số nguyên thuỷ, không boxing |
| `comparing(keyExtractor, keyComparator)` | Lấy khoá rồi so khoá bằng một comparator khác |
| `thenComparing(...)` | Khi comparator trước trả 0, dùng tiêu chí tiếp theo |
| `reversed()` | Đảo chiều toàn bộ comparator đứng trước nó |
| `Comparator.naturalOrder()` / `reverseOrder()` | Thứ tự tự nhiên / ngược lại |
| `Comparator.nullsFirst(c)` / `nullsLast(c)` | Bọc `c` để xử lý `null` thay vì ném NPE |

Bên trong, mỗi method trả về **một lambda mới bọc lambda cũ**. Ví dụ `comparingLong(Product::priceVnd).thenComparing(Product::id)` tạo ra comparator chạy như sau:

1. Gọi `priceVnd()` trên `a` và `b`, so bằng `Long.compare`.
2. Nếu kết quả khác 0, trả luôn kết quả đó.
3. Nếu bằng 0, gọi `id()` trên `a` và `b`, so tiếp, trả kết quả.

Có hai chi tiết dễ nhầm khi ghép:

- **`reversed()` áp cho mọi thứ đứng trước nó.** `comparing(A).thenComparing(B).reversed()` đảo cả A và B. Nếu chỉ muốn đảo A, viết `comparing(A, reverseOrder()).thenComparing(B)` hoặc `comparing(A).reversed().thenComparing(B)`.
- **Suy luận kiểu với lambda.** `Comparator.comparing(p -> p.priceVnd()).reversed()` **không biên dịch**: compiler suy luận `p` từ ngữ cảnh, nhưng lời gọi `.reversed()` phía sau làm mất ngữ cảnh, nên `p` bị coi là `Object` và báo "cannot find symbol". Dùng method reference `Product::priceVnd` hoặc ghi kiểu `(Product p) -> p.priceVnd()`.

**Chi phí của `comparing` so với `comparingLong`.** `comparing(Product::priceVnd)` với giá kiểu `long` buộc mỗi lần so sánh phải **box** giá trị thành `Long` (hai object mỗi lần gọi `compare`, trừ khi giá trị nằm trong cache nhỏ). Với 130.000 lần so sánh ở mục 3.1, đó là khoảng 260.000 object rác. `comparingLong` so trực tiếp giá trị `long`, không tạo object nào.

**Xử lý `null`.** `comparing(Product::ratingAvg)` ném `NullPointerException` khi một sản phẩm chưa có điểm (`ratingAvg == null`). `nullsLast` bọc comparator khoá: gặp `null` thì xếp cuối, còn lại giao cho comparator bên trong. Chỗ đặt `nullsLast` quyết định ý nghĩa:

| Viết | Ý nghĩa |
|---|---|
| `nullsLast(comparing(Product::ratingAvg))` | **Bản thân sản phẩm** có thể `null` |
| `comparing(Product::ratingAvg, nullsLast(naturalOrder()))` | **Điểm của sản phẩm** có thể `null` |

**Hệ quả thực tế:** dựng comparator bằng factory method gần như luôn đúng hợp đồng (vì các method bên trong dùng `compare` chuẩn), đọc như một câu tiếng Anh, và dễ thêm tiêu chí mới. Chỉ cần nhớ đặt `reversed()` và `nullsLast` đúng chỗ.

### 3.5 So sánh chuỗi: mã Unicode và quy tắc ngôn ngữ

`String.compareTo` so từng **đơn vị UTF-16** (`char`) theo giá trị số, từ trái sang phải. Ký tự đầu tiên khác nhau quyết định kết quả; nếu một chuỗi là tiền tố của chuỗi kia thì chuỗi ngắn đứng trước. Cách so này nhanh và đúng hợp đồng, nhưng không phải thứ tự mà con người mong đợi:

- Chữ hoa có mã nhỏ hơn chữ thường: `"Zippo"` đứng trước `"apple"`.
- Chữ có dấu tiếng Việt có mã lớn hơn mọi chữ Latin cơ bản: `'Á'` là U+00C1, `'Đ'` là U+0110, đều lớn hơn `'Z'` (U+005A). Vì vậy `"Áo khoác"` và `"Đèn bàn"` đứng sau `"Zippo"`, đúng lỗi thứ ba của ShopNow.

**`Collator`** (gói `java.text`) so chuỗi theo quy tắc của một ngôn ngữ. Với `Locale` tiếng Việt, nó xếp `A, Á, Ă, Â, B, ..., D, Đ, ...` đúng như từ điển. Các bước bên trong (rút gọn):

1. Mỗi ký tự được tra trong bảng quy tắc của ngôn ngữ và đổi thành các **khoá** nhiều cấp: cấp 1 là chữ cái gốc (A, B, Đ...), cấp 2 là dấu, cấp 3 là hoa thường.
2. Hai chuỗi được so theo cấp 1 trước trên toàn chuỗi; chỉ khi cấp 1 bằng nhau mới so tới cấp 2, rồi cấp 3.
3. Thuộc tính **strength** quyết định so tới cấp nào. `Collator.PRIMARY` bỏ qua dấu và hoa thường; mặc định là `TERTIARY`, phân biệt cả hai.

Tra bảng quy tắc tốn hơn so `char` nhiều lần. Khi cần sắp cùng một danh sách nhiều lần, `Collator.getCollationKey(s)` tính khoá một lần cho mỗi chuỗi, sau đó so các `CollationKey` rất nhanh.

Lưu ý về đa luồng: trong JDK, `RuleBasedCollator.compare` và `getCollationKey` được khai báo `synchronized`. Dùng chung một instance giữa nhiều thread vì vậy không sai kết quả, nhưng mọi lời so sánh phải xếp hàng qua cùng một khoá; dưới tải cao, đó là điểm nghẽn. Đổi thuộc tính (`setStrength`) trên instance đang dùng chung thì ảnh hưởng mọi thread. Với đường nóng, tạo instance riêng (`clone()`) hoặc tính `CollationKey` trước. Database cũng có khái niệm tương tự gọi là **collation**; `ORDER BY name` trong PostgreSQL xếp tiếng Việt đúng hay không phụ thuộc collation của cột.

**Hệ quả thực tế:** sắp chuỗi để **hiển thị cho người dùng** thì dùng `Collator` (hoặc collation của database). Sắp chuỗi để **máy dùng** (khoá trong `TreeMap`, mã SKU, tìm kiếm nhị phân) thì dùng `String.compareTo`, nhanh và không phụ thuộc ngôn ngữ.

## 4. Sử dụng trong thực tế

Mục này sửa ba lỗi của ShopNow ở mục 1.1, rồi thêm các tình huống hay gặp: thứ tự tự nhiên cho value object, hàng đợi ưu tiên và lấy top N. Code dùng Java 21.

Các ví dụ dùng chung record sau:

```java
public record Product(long id, String name, long priceVnd, Double ratingAvg, int soldCount) {}
```

`ratingAvg` là `Double` (có thể `null`) vì sản phẩm mới chưa có đánh giá.

### 4.1 Một nơi khai báo các cách sắp sản phẩm

Bối cảnh: API tìm kiếm nhận tham số `sort=price_asc|price_desc|rating|name`. Code cũ viết lambda rải rác trong controller. Ta gom vào một enum, mỗi giá trị một comparator có tên.

Để ý ba quyết định trong đoạn code: dùng `comparingLong` cho giá (không boxing), điểm `null` xếp cuối, và **mọi** comparator kết thúc bằng `id` làm tie-breaker.

```java
import java.text.Collator;
import java.util.Comparator;
import java.util.Locale;

public enum ProductSort {
    PRICE_ASC(Comparator.comparingLong(Product::priceVnd)),
    PRICE_DESC(Comparator.comparingLong(Product::priceVnd).reversed()),
    RATING(Comparator.comparing(Product::ratingAvg,
            Comparator.nullsLast(Comparator.reverseOrder()))),   // điểm cao trước, chưa có điểm xếp cuối
    NAME(Comparator.comparing(Product::name, vietnameseCollator()));

    private final Comparator<Product> comparator;

    ProductSort(Comparator<Product> primary) {
        this.comparator = primary.thenComparingLong(Product::id);  // tie-breaker duy nhất
    }

    public Comparator<Product> comparator() { return comparator; }

    private static Comparator<Object> vietnameseCollator() {
        return Collator.getInstance(Locale.forLanguageTag("vi-VN"));
    }
}
```

`Collator` implement `Comparator<Object>`, nên truyền thẳng làm comparator khoá được. Ở đây constant `NAME` giữ một collator dùng chung cho mọi request và không bao giờ đổi thuộc tính. Kết quả luôn đúng vì `compare` của JDK là `synchronized` (mục 3.5); cái giá là các request sắp theo tên phải xếp hàng qua cùng một khoá. Với lưu lượng vừa phải thì không đáng kể; nếu sắp theo tên là đường nóng, đổi sang `CollationKey` như mục 4.4.

`thenComparingLong(Product::id)` được thêm trong constructor, nên không ai quên được. Với `PRICE_DESC`, `reversed()` đứng trước khi thêm `id`, nên chỉ giá bị đảo; `id` vẫn tăng dần.

Controller chỉ còn đổi tham số sang enum và gọi `sort`:

```java
List<Product> sorted = new ArrayList<>(products);   // không sắp thẳng list do repository trả về
sorted.sort(ProductSort.valueOf(sortParam.toUpperCase(Locale.ROOT)).comparator());
```

`new ArrayList<>(products)` tránh hai vấn đề: list nguồn có thể là `List.of(...)` không sửa được (sắp sẽ ném `UnsupportedOperationException`), và list nguồn có thể đang được chỗ khác dùng. Với chuỗi `sortParam` lạ, `valueOf` ném exception; xử lý thành lỗi 400 như bài [Enum trong Java](java-enums) mô tả.

**Cách kiểm chứng:** test với hai sản phẩm cùng giá, khẳng định thứ tự theo `id` và kết quả giống nhau qua nhiều lần chạy; test sản phẩm có `ratingAvg == null` nằm cuối khi sắp `RATING`.

### 4.2 Phân trang lặp sản phẩm: thứ tự phải xác định

Bối cảnh: lỗi thứ nhất ở mục 1.1. Trang 2 lặp sản phẩm của trang 1.

**Nguyên nhân:** câu truy vấn sắp `ORDER BY price_vnd` và phân trang bằng `LIMIT 20 OFFSET 20`. Có 50 sản phẩm cùng giá 199.000 đồng. Với các dòng ngang giá, database **không cam kết thứ tự nào**, và thứ tự có thể khác giữa hai lần truy vấn (do kế hoạch thực thi, do dữ liệu thay đổi, do song song hoá). Trang 1 và trang 2 là hai câu truy vấn độc lập, nên có thể "chia" 50 sản phẩm đó theo hai cách khác nhau.

**Cách sửa:** thêm cột duy nhất vào cuối mệnh đề sắp xếp, cả ở database lẫn ở Java.

```java
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

Pageable page = PageRequest.of(pageIndex, 20,
        Sort.by(Sort.Order.asc("priceVnd"), Sort.Order.asc("id")));   // id: tie-breaker
Page<ProductEntity> result = productRepository.findByCategoryId(categoryId, page);
```

Spring Data sinh ra `ORDER BY p.price_vnd ASC, p.id ASC`. Giờ mỗi sản phẩm có đúng một vị trí, các trang không chồng lên nhau. Để truy vấn nhanh, index nên khớp với thứ tự này, ví dụ `CREATE INDEX ON products (category_id, price_vnd, id)`.

Đây là cùng nguyên tắc với `thenComparingLong(Product::id)` ở mục 4.1. Khi sắp trong Java bằng `List.sort` (stable), thứ tự của phần tử ngang nhau phụ thuộc thứ tự ban đầu của list, mà thứ tự ban đầu lại đến từ database, nên cũng không xác định. Tie-breaker là cách duy nhất để thứ tự **luôn giống nhau**.

**Cách kiểm chứng:** test tích hợp tạo 30 sản phẩm cùng giá, đọc lần lượt các trang cỡ 10, khẳng định tổng số `id` khác nhau đúng bằng 30.

### 4.3 Top 10 sản phẩm rẻ nhất mà không mất phần tử

Bối cảnh: lỗi thứ hai. Code cũ:

```java
// SAI: comparator chỉ theo giá, sản phẩm cùng giá bị coi là trùng
TreeSet<Product> cheapest = new TreeSet<>(Comparator.comparingLong(Product::priceVnd));
cheapest.addAll(products);                      // 1.000 vào, 640 còn lại
List<Product> top10 = cheapest.stream().limit(10).toList();
```

Có hai cách sửa, tuỳ mục đích.

**Cách 1: thêm tie-breaker**, nếu thật sự cần một tập luôn có thứ tự (ví dụ cập nhật liên tục và lấy phần tử nhỏ nhất nhiều lần):

```java
TreeSet<Product> cheapest = new TreeSet<>(ProductSort.PRICE_ASC.comparator());  // đã có id ở cuối
```

**Cách 2: không dùng `TreeSet`**, nếu chỉ cần lấy top N một lần. Stream sắp toàn bộ rồi cắt:

```java
List<Product> top10 = products.stream()
        .sorted(ProductSort.PRICE_ASC.comparator())
        .limit(10)
        .toList();
```

`sorted` vẫn sắp toàn bộ danh sách (O(n log n)) trước khi `limit`. Với vài nghìn phần tử, như vậy là đủ nhanh. Với hàng triệu phần tử, dùng `PriorityQueue` kích thước cố định để chỉ giữ 10 phần tử tốt nhất, độ phức tạp O(n log 10); bài [Collections bên trong](java-collections-internals) có ví dụ đầy đủ.

**Cách kiểm chứng:** test thêm 100 sản phẩm có cùng giá vào `TreeSet`, khẳng định `size() == 100`. Test này bắt được ngay comparator thiếu tie-breaker.

### 4.4 Sắp tên tiếng Việt

Bối cảnh: lỗi thứ ba. Danh sách tên sau đây cho thấy khác biệt giữa hai cách so sánh (đã chạy thử trên JDK 21):

```java
List<String> names = new ArrayList<>(List.of("Zung", "Ánh", "An", "Đức", "Dũng", "Bình"));

Collections.sort(names);
// [An, Bình, Dũng, Zung, Ánh, Đức]   -- theo mã Unicode: Á, Đ đứng sau Z

names.sort(Collator.getInstance(Locale.forLanguageTag("vi-VN")));
// [An, Ánh, Bình, Dũng, Đức, Zung]   -- theo quy tắc tiếng Việt
```

Kết quả dòng thứ hai đúng thứ tự từ điển: `Ánh` ngay sau `An`, `Đức` sau `Dũng`.

`Locale.forLanguageTag("vi-VN")` dùng được trên mọi bản Java hiện hành. Từ Java 19 có thêm `Locale.of("vi", "VN")`; constructor `new Locale("vi", "VN")` bị đánh dấu deprecated từ Java 19.

**Khi sắp nhiều lần cùng một danh sách lớn**, tính `CollationKey` trước để không tra bảng quy tắc lặp lại:

```java
import java.text.CollationKey;
import java.text.Collator;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

List<Product> sortByNameVi(List<Product> products) {
    Collator collator = Collator.getInstance(Locale.forLanguageTag("vi-VN"));
    record Keyed(Product p, CollationKey key) {}
    return products.stream()
            .map(p -> new Keyed(p, collator.getCollationKey(p.name())))   // tính khoá một lần mỗi tên
            .sorted(Comparator.comparing(Keyed::key).thenComparingLong(k -> k.p().id()))
            .map(Keyed::p)
            .toList();
}
```

`CollationKey` implement `Comparable`, so sánh hai khoá chỉ là so hai mảng byte. Record cục bộ `Keyed` (Java 16+) gói sản phẩm với khoá của nó cho gọn. Collator được tạo trong method nên mỗi lần gọi có instance riêng, không lo chia sẻ giữa thread.

**Biến thể:** nếu danh sách đến từ database có phân trang, hãy sắp ở database với collation phù hợp (ví dụ PostgreSQL có collation ICU cho tiếng Việt), vì sắp trong Java chỉ đúng trên phần dữ liệu đã tải lên.

### 4.5 Thứ tự tự nhiên cho value object `Money`

Bối cảnh: `Money` là value object của ShopNow (số tiền + loại tiền). Hai số tiền cùng loại có thứ tự hiển nhiên, nên `Money` implement `Comparable`.

```java
import java.util.Objects;

public record Money(long amountMinor, String currency) implements Comparable<Money> {

    public Money {
        Objects.requireNonNull(currency, "currency");
    }

    @Override
    public int compareTo(Money other) {
        if (!currency.equals(other.currency)) {
            throw new IllegalArgumentException("Không so sánh được " + currency + " với " + other.currency);
        }
        return Long.compare(amountMinor, other.amountMinor);
    }
}
```

`compareTo` này **nhất quán với `equals`**: record tự sinh `equals` so sánh cả `amountMinor` và `currency`; hai `Money` cùng loại tiền có `compareTo == 0` khi và chỉ khi cùng số tiền, tức là `equals`. Nhờ vậy `TreeSet<Money>` và `HashSet<Money>` cho cùng kết quả.

Ném exception khi khác loại tiền là lựa chọn có chủ đích: so `100 USD` với `100 VND` không có nghĩa, và trả một con số bất kỳ sẽ phá hợp đồng bắc cầu. Hệ quả là không nên cho `Money` khác loại tiền vào chung một `TreeSet`.

Với `Comparable`, code dùng thứ tự tự nhiên trở nên rất gọn: `Collections.max(prices)`, `prices.stream().sorted()`, `new TreeMap<Money, ...>()`.

### 4.6 Hàng đợi xử lý đơn: VIP trước, cũ trước

Bối cảnh: worker xử lý đơn cần lấy đơn của khách VIP trước; cùng hạng thì đơn tạo sớm hơn trước.

```java
import java.time.Instant;
import java.util.Comparator;
import java.util.concurrent.PriorityBlockingQueue;

record PendingOrder(long id, boolean vip, Instant createdAt) {}

Comparator<PendingOrder> processingOrder = Comparator
        .comparing(PendingOrder::vip, Comparator.reverseOrder())   // true (VIP) trước false
        .thenComparing(PendingOrder::createdAt)                    // cũ trước
        .thenComparingLong(PendingOrder::id);                      // cùng thời điểm: theo id

PriorityBlockingQueue<PendingOrder> queue = new PriorityBlockingQueue<>(1_000, processingOrder);
```

`Boolean` có thứ tự tự nhiên `false < true`, nên cần `reverseOrder()` để VIP lên trước. `Instant` implement `Comparable`, so theo thời điểm. `PriorityBlockingQueue` là phiên bản an toàn đa luồng của `PriorityQueue`; `take()` luôn trả phần tử "nhỏ nhất" theo comparator.

Lưu ý: hàng đợi ưu tiên chỉ bảo đảm **phần tử đầu** là nhỏ nhất. Duyệt hàng đợi bằng `for` hay `toString()` không cho thứ tự đã sắp. Nếu cần in toàn bộ theo thứ tự, chép ra list rồi `sort`.

**Kiểm chứng:** đưa vào ba đơn (thường cũ, VIP mới, VIP cũ), gọi `poll()` ba lần, khẳng định thứ tự là VIP cũ, VIP mới, thường cũ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không bị compiler bắt, và phần lớn chỉ lộ ra với dữ liệu thật.

### 5.1 Comparator không nhất quán với `equals` trong `TreeSet`/`TreeMap`

- **Triệu chứng:** tập hoặc map có ít phần tử hơn dữ liệu đầu vào; `contains` trả `true` cho phần tử chưa từng thêm; value trong `TreeMap` bị ghi đè bí ẩn.
- **Nguyên nhân:** comparator trả 0 cho hai object khác nhau (chỉ so theo giá, theo ngày). Cấu trúc cây coi chúng là trùng (mục 3.3).
- **Cách phát hiện:** so `treeSet.size()` với `new HashSet<>(input).size()`; viết test thêm nhiều phần tử ngang nhau theo tiêu chí chính.
- **Cách sửa:** thêm tie-breaker duy nhất (`thenComparingLong(Product::id)`); hoặc dùng `List` + `sort` nếu không cần tập có thứ tự.

### 5.2 "Comparison method violates its general contract!"

- **Triệu chứng:** một API sắp xếp thỉnh thoảng trả 500 với `IllegalArgumentException` từ `TimSort`, chỉ với một số tập dữ liệu.
- **Nguyên nhân:** comparator vi phạm hợp đồng. Các dạng hay gặp: phép trừ tràn số (mục 3.2); so sánh dựa trên giá trị thay đổi trong lúc sắp (giá đọc từ cache đang được cập nhật, `System.currentTimeMillis()`); xử lý `null` một chiều (`a` null thì trả -1 nhưng `b` null thì không xét); trả kết quả ngẫu nhiên để "xáo trộn".
- **Cách phát hiện:** stack trace có `java.util.TimSort.mergeHi`/`mergeLo`. Viết test thuộc tính (property-based) kiểm tra `sign(compare(a,b)) == -sign(compare(b,a))` với nhiều cặp ngẫu nhiên.
- **Cách sửa:** dựng comparator bằng factory method; chụp giá trị cần so vào object bất biến trước khi sắp; xáo trộn thì dùng `Collections.shuffle`, không dùng comparator ngẫu nhiên.

:::pitfall Đừng tắt kiểm tra bằng cờ JVM cũ
Trên mạng có lời khuyên thêm `-Djava.util.Arrays.useLegacyMergeSort=true` để "hết lỗi". Cờ này chỉ chuyển về thuật toán cũ không kiểm tra hợp đồng; comparator vẫn sai và kết quả sắp xếp vẫn có thể sai, chỉ là không còn ai báo. Hãy sửa comparator.
:::

### 5.3 `NullPointerException` khi sắp

- **Triệu chứng:** sắp theo điểm đánh giá ném NPE ngay khi có một sản phẩm mới chưa có điểm.
- **Nguyên nhân:** `comparing(Product::ratingAvg)` gọi `compareTo` trên giá trị `null`; hoặc `nullsLast` đặt sai tầng (bọc cả comparator thay vì bọc comparator khoá).
- **Cách phát hiện:** stack trace dừng ở `Comparator.lambda$comparing...`; test với dữ liệu có trường `null`.
- **Cách sửa:** `comparing(Product::ratingAvg, nullsLast(naturalOrder()))`, quyết định rõ `null` nằm đầu hay cuối theo nghiệp vụ.

### 5.4 Sắp chuỗi hiển thị bằng `compareTo`

- **Triệu chứng:** tên có dấu, tên viết hoa đứng sai chỗ; khách báo "thiếu sản phẩm" vì không thấy ở vị trí mong đợi.
- **Nguyên nhân:** `String.compareTo` so mã UTF-16, không theo quy tắc ngôn ngữ (mục 3.5).
- **Cách phát hiện:** test với các tên bắt đầu bằng `Á`, `Đ`, `Ư` và chữ thường.
- **Cách sửa:** dùng `Collator` cho tiếng Việt khi sắp trong Java; dùng collation phù hợp khi sắp trong database.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại lựa chọn giữa các cách định nghĩa thứ tự và các nơi thực hiện sắp xếp.

**`Comparable` hay `Comparator`:**

| Tiêu chí | `Comparable` | `Comparator` |
|---|---|---|
| Nằm ở đâu | Trong chính class | Object riêng, bên ngoài class |
| Số thứ tự | Một | Bao nhiêu cũng được |
| Sửa class bên thứ ba | Không được | Không cần |
| Dùng mặc định bởi | `TreeSet()`, `sorted()`, `Collections.sort(list)` | Phải truyền vào |
| Chọn khi | Value object có thứ tự hiển nhiên, duy nhất | Thứ tự theo màn hình, theo nghiệp vụ |

**Sắp ở đâu:**

| Nơi | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Database (`ORDER BY`) | Toàn bộ dữ liệu, có index, phân trang đúng | Tiêu chí phải là cột/biểu thức SQL | Danh sách có phân trang, dữ liệu lớn |
| Java `List.sort` | Linh hoạt, tiêu chí tính toán phức tạp | Chỉ trên dữ liệu đã tải | Dữ liệu nhỏ, đã nằm trong bộ nhớ |
| `TreeSet`/`TreeMap` | Luôn có thứ tự khi thêm bớt liên tục, truy vấn khoảng | Comparator phải phân biệt mọi phần tử | Cập nhật liên tục, cần `floor`/`ceiling`/`subMap` |
| `PriorityQueue` | Lấy phần tử nhỏ nhất O(log n) | Chỉ phần tử đầu có thứ tự | Hàng đợi ưu tiên, top N |

**Cây quyết định nhanh:**

```text
Cần sắp dữ liệu?
├─ Dữ liệu ở database và có phân trang → ORDER BY ..., id
└─ Dữ liệu đã trong bộ nhớ
   ├─ Sắp một lần để trả về           → List.sort(comparator ... thenComparing(id))
   ├─ Thêm/bớt liên tục, luôn có thứ tự → TreeSet/TreeMap + tie-breaker duy nhất
   ├─ Chỉ cần phần tử ưu tiên nhất     → PriorityQueue
   └─ Chuỗi hiển thị cho người dùng    → Collator theo Locale
```

## 7. Góc phỏng vấn

Câu hỏi về so sánh thường bắt đầu dễ (khác nhau thế nào) rồi đi vào hợp đồng và `TreeSet`. Người phỏng vấn muốn biết bạn có hiểu chỗ cấu trúc dữ liệu dựa vào comparator.

:::interview "Comparable và Comparator khác nhau thế nào? Khi nào dùng cái nào?"
**Ý chính:**

1. `Comparable.compareTo` nằm trong class, định nghĩa **một** thứ tự tự nhiên; `Comparator.compare` là object riêng, một class có nhiều comparator.
2. Cả hai trả âm/0/dương; chỉ dấu có nghĩa.
3. Dùng `Comparable` cho value object có thứ tự hiển nhiên (`Money`, `LocalDate`); dùng `Comparator` cho thứ tự theo nghiệp vụ (giá, điểm), dựng bằng `comparing`/`thenComparing`/`reversed`/`nullsLast`.

**Điểm cộng:** nhắc tie-breaker cho thứ tự xác định và phân trang ổn định; không dùng `a - b` vì tràn số.

**Câu trả lời bị trừ điểm:** chỉ nói "một cái trong `java.lang`, một cái trong `java.util`" mà không nói về số lượng thứ tự và hợp đồng.
:::

:::interview "Vì sao TreeSet có thể làm mất phần tử dù equals khác nhau?"
**Trả lời theo cơ chế:** `TreeSet` dựa trên `TreeMap` (cây đỏ đen) và chỉ dùng `compare` để tìm vị trí và xác định trùng, không gọi `equals`. Comparator trả 0 cho hai object khác nhau thì phần tử thứ hai bị bỏ (với `TreeMap` thì value bị ghi đè).

**Ví dụ trong JDK:** `BigDecimal("2.0")` và `BigDecimal("2.00")`: `HashSet` giữ 2, `TreeSet` giữ 1.

**Cách sửa:** comparator nhất quán với `equals`, hoặc thêm tie-breaker duy nhất như `id`.

**Câu trả lời bị trừ điểm:** "TreeSet dùng `hashCode` và `equals` như `HashSet`".
:::

## Key takeaways

- `Comparable` định nghĩa một thứ tự tự nhiên trong class; `Comparator` định nghĩa nhiều thứ tự từ bên ngoài.
- Không viết `a - b`; dùng `Long.compare`, `comparingLong`, `thenComparing`, `nullsLast` để đúng hợp đồng và tránh boxing.
- `TreeSet`/`TreeMap` coi `compare == 0` là trùng; luôn thêm tie-breaker duy nhất như `id`.
- Phân trang cần thứ tự xác định: `ORDER BY price, id`, nếu không trang sau sẽ lặp hoặc thiếu dòng.
- Chuỗi hiển thị cho người Việt sắp bằng `Collator` theo `vi-VN`, không bằng `String.compareTo`.
