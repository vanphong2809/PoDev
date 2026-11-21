---
id: art-java-collections-internals
slug: java-collections-internals
title: "Collections bên trong: ArrayList, HashMap và ConcurrentHashMap"
summary: "Collection nào dùng cho bài toán nào, HashMap Java 8+ hoạt động ra sao (hash, bucket, treeify, resize) và ConcurrentHashMap đạt thread-safe thế nào mà vẫn nhanh."
topic: java
subtopic: "Collections"
level: intermediate
readTimeMin: 28
tags: [collections, arraylist, hashmap, concurrenthashmap, treeify, fail-fast]
updatedAt: 2026-11-12
relatedQuestions: [q-java-02, q-java-10, q-java-12]
relatedArticles: [java-core-essentials, java-memory-model, java-generics]
---

Collection là thứ bạn dùng nhiều nhất trong code Java, và cũng là nơi lựa chọn sai gây chậm hoặc hỏng dữ liệu một cách âm thầm: `LinkedList` truy cập theo chỉ số, `HashMap` dùng chung giữa nhiều thread, `ConcurrentHashMap` dùng kiểu "kiểm tra rồi ghi". Câu hỏi "HashMap hoạt động thế nào" gần như có mặt trong mọi buổi phỏng vấn Java, và câu trả lời tốt đòi hỏi hiểu cơ chế chứ không chỉ thuộc con số.

## 1. Tổng quan: Collections Framework là gì và tại sao cần hiểu bên trong

Mục này đặt bối cảnh: collection giải quyết vấn đề gì, vì sao chỉ biết API là chưa đủ.

### 1.1 Vấn đề cần giải quyết

Service catalog của **ShopNow** giữ khoảng 500.000 sản phẩm trong bộ nhớ để trả lời nhanh trang danh sách. Ba sự cố xảy ra trong một quý:

- Trang "sản phẩm vừa xem" lấy phần tử thứ `i` trong một `LinkedList` bên trong vòng lặp. Danh sách 10.000 phần tử làm API mất **hơn 1 giây**.
- Bộ đếm lượt xem sản phẩm dùng `HashMap<Sku, Integer>` chung cho 200 thread của Tomcat. Số liệu cuối ngày **thấp hơn thực tế khoảng 7%** (số liệu minh hoạ), không có exception nào.
- Sau khi đổi sang `ConcurrentHashMap`, số liệu vẫn sai, vì code viết `map.put(sku, map.get(sku) + 1)`.

Cả ba đều là code "chạy được", qua test đơn vị, chỉ sai khi dữ liệu lớn hoặc có tải đồng thời.

### 1.2 Collections Framework là gì

**Java Collections Framework** là bộ interface (`List`, `Set`, `Map`, `Queue`) và các cài đặt (`ArrayList`, `HashMap`, `TreeMap`...) để lưu và truy xuất nhóm object. Interface nói **làm được gì**, còn mỗi cài đặt quyết định **làm nhanh hay chậm việc gì** nhờ cấu trúc dữ liệu bên dưới.

Hình dung như chọn chỗ để đồ: một kệ sách đánh số (truy cập theo vị trí rất nhanh, chèn giữa phải dời cả hàng), một chuỗi toa tàu (thêm toa ở đầu/cuối dễ, tìm toa thứ 50 phải đi bộ qua 49 toa), và một tủ có nhãn ngăn kéo (biết tên thì mở đúng ngăn ngay). Cả ba đều "chứa đồ", nhưng mỗi cái hợp một kiểu dùng. Phép so sánh không nói lên chi phí bộ nhớ và cache CPU, phần sẽ bàn ở mục 3.

```text
            Collection                       Map
         /      |       \              /      |       \
      List     Set     Queue      HashMap  TreeMap  ConcurrentHashMap
       |        |        |           |
  ArrayList  HashSet  ArrayDeque  LinkedHashMap
  LinkedList TreeSet  PriorityQueue
```

### 1.3 Dùng để làm gì

- **Danh sách có thứ tự, truy cập theo chỉ số**: dòng trong giỏ hàng (`ArrayList`).
- **Tra cứu theo khoá**: catalog `Sku → Product` (`HashMap`).
- **Dữ liệu cần sắp xếp hoặc truy vấn khoảng**: bảng giá theo mốc thời gian (`TreeMap`).
- **Cache LRU nhỏ**: sản phẩm vừa xem (`LinkedHashMap` với access order).
- **Chia sẻ giữa nhiều thread**: bộ đếm lượt xem (`ConcurrentHashMap`).

### 1.4 Vì sao phải hiểu bên trong (và khi nào không cần collection của JDK)

| Cài đặt | Mạnh ở | Yếu ở | Hợp khi |
|---|---|---|---|
| `ArrayList` | `get(i)` O(1), duyệt nhanh, ít bộ nhớ | Chèn/xoá giữa O(n) | Mặc định cho `List` |
| `LinkedList` | Thêm/xoá ở đầu/cuối O(1) | `get(i)` O(n), tốn bộ nhớ | Hiếm khi; `ArrayDeque` thường tốt hơn |
| `HashMap` | `get`/`put` trung bình O(1) | Không thứ tự, không thread-safe | Mặc định cho `Map` |
| `TreeMap` | Có thứ tự, truy vấn khoảng O(log n) | Chậm hơn `HashMap` | Cần sắp xếp, `floorKey`, `subMap` |
| `ConcurrentHashMap` | Thread-safe, đọc gần như không khoá | Không cho `null`, thao tác ghép phải dùng API riêng | Chia sẻ giữa thread |

**Khi nào không nên dùng collection của JDK:**

- Dữ liệu cần **giới hạn kích thước, hết hạn, thống kê hit/miss**: dùng thư viện cache (Caffeine) thay vì tự viết trên `HashMap`.
- Hàng triệu số nguyên thuỷ trong hot path: boxing `Integer` tốn bộ nhớ; cân nhắc mảng `int[]` hoặc thư viện primitive collection.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Lớp Object, equals/hashCode, String](java-core-essentials) và [Generics](java-generics).

- **Mục 2**: thuật ngữ (bucket, load factor, treeify, CAS...).
- **Mục 3**: bên trong `ArrayList`, `HashMap` (put, resize, treeify) và `ConcurrentHashMap`.
- **Mục 4**: chọn và dùng đúng collection cho catalog, giỏ hàng, bộ đếm của ShopNow.
- **Mục 5–6**: các bẫy kinh điển và bảng lựa chọn.
- **Mục 7–8**: theo dõi ở production và cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được từng bước của `HashMap.put`, chọn đúng collection theo mẫu truy cập, và viết bộ đếm đa luồng không mất dữ liệu.

## 2. Khái niệm nền và thuật ngữ

Phần cơ chế dùng các thuật ngữ sau. Đọc bảng trước giúp các bước ở mục 3 dễ theo dõi hơn.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Bucket** | Một ô trong mảng nội bộ của `HashMap`, chứa các entry có cùng vị trí | `table[5]` |
| **Capacity** | Số bucket của mảng | Mặc định 16 |
| **Load factor** | Tỉ lệ đầy cho phép trước khi mở rộng | Mặc định 0,75 |
| **Threshold** | Số entry tối đa trước khi resize = capacity × load factor | 16 × 0,75 = 12 |
| **Collision** | Hai key khác nhau rơi vào cùng bucket | `"Aa"` và `"BB"` cùng `hashCode` |
| **Treeify** | Chuyển bucket từ danh sách liên kết sang cây đỏ-đen | Khi một bucket vượt ngưỡng 8 node |
| **Amortized O(1)** | Trung bình O(1) dù thỉnh thoảng có lần tốn O(n) | `ArrayList.add` khi phải mở rộng mảng |
| **CAS** | Compare-And-Swap: lệnh CPU ghi giá trị mới chỉ khi giá trị hiện tại đúng như mong đợi | Đặt node vào bucket rỗng |
| **Fail-fast iterator** | Iterator ném `ConcurrentModificationException` khi collection bị sửa cấu trúc trong lúc duyệt | Iterator của `ArrayList`, `HashMap` |
| **Weakly consistent iterator** | Iterator không ném lỗi, có thể thấy hoặc không thấy thay đổi xảy ra trong lúc duyệt | Iterator của `ConcurrentHashMap` |

**Mô hình tư duy:** mỗi collection là một **đánh đổi** giữa tốc độ đọc, tốc độ ghi, bộ nhớ và an toàn đa luồng. Chọn collection là trả lời câu hỏi: "thao tác nào xảy ra nhiều nhất, có bao nhiêu thread cùng chạm vào".

## 3. Cơ chế hoạt động

Mục này đi từ cấu trúc đơn giản nhất (`ArrayList`) tới phức tạp nhất (`ConcurrentHashMap`).

### 3.1 ArrayList: mảng tự mở rộng

`ArrayList` giữ một mảng `Object[]`. Từ Java 8, mảng ban đầu rỗng và chỉ được cấp 10 ô ở lần `add` đầu tiên.

1. `add(x)`: còn chỗ thì đặt vào cuối, O(1).
2. Hết chỗ: tạo mảng mới lớn gấp **1,5 lần**, chép toàn bộ sang, rồi đặt x. Lần này tốn O(n), nhưng xảy ra hiếm nên trung bình vẫn O(1).
3. `add(0, x)` hoặc `remove(0)`: phải dời mọi phần tử phía sau một ô, O(n).

Vì các phần tử (tham chiếu) nằm liền nhau trong bộ nhớ, CPU đọc trước được (cache-friendly), nên duyệt `ArrayList` rất nhanh. `LinkedList` thì mỗi phần tử là một node riêng nằm rải rác trong heap, kèm hai con trỏ `prev`/`next`, vừa tốn bộ nhớ vừa chậm khi duyệt.

### 3.2 HashMap: từ key tới bucket

Cấu trúc của `HashMap` trong Java 8+:

```text
table (capacity = 16)
 [0] -> null
 [1] -> (SKU-1, P1) -> (SKU-17, P17)        danh sách liên kết
 [2] -> null
 ...
 [9] -> TreeNode (cây đỏ-đen, > 8 node)
 ...
[15] -> (SKU-9, P9)
```

Các bước của `put(key, value)`:

1. Tính `h = key.hashCode()`, rồi **trộn bit**: `hash = h ^ (h >>> 16)`. Bước này đưa bit cao xuống bit thấp, vì bước 2 chỉ dùng vài bit thấp.
2. Tính vị trí: `index = (capacity - 1) & hash`. Capacity luôn là **luỹ thừa của 2** để phép `&` thay được phép chia lấy dư (nhanh hơn).
3. Bucket rỗng: tạo node mới, đặt vào.
4. Bucket có node: duyệt từng node, so `hash` rồi `equals`. Gặp key bằng nhau thì **ghi đè value**; không gặp thì nối node mới vào **cuối** danh sách.
5. Nếu danh sách trong bucket **vượt ngưỡng 8 node** (`TREEIFY_THRESHOLD = 8`, tức khi nối node thứ 9): nếu capacity < **64** thì resize thay vì tạo cây; nếu đã ≥ 64 thì **treeify** bucket đó.
6. Tăng `size`. Nếu `size > threshold` thì **resize**.

`get(key)` làm lại bước 1–2 rồi tìm trong bucket bằng `hash` + `equals`.

`HashMap` cho phép **một key `null`** (luôn nằm ở bucket 0) và nhiều value `null`.

### 3.3 Resize và treeify

**Resize** tạo mảng mới gấp đôi và phân bổ lại entry. Mẹo của Java 8: vì capacity gấp đôi, mỗi entry chỉ có hai khả năng, hoặc ở **nguyên vị trí cũ** hoặc chuyển tới **vị trí cũ + capacity cũ**. JDK chỉ cần nhìn một bit của hash để quyết định, không cần tính lại từ đầu, và giữ nguyên thứ tự tương đối của các node.

```text
capacity 16 -> 32, hash của SKU-17 = ...1 0001
  bit thứ 5 (giá trị 16) = 1  -> chuyển từ [1] sang [1 + 16] = [17]
hash của SKU-1  = ...0 0001
  bit thứ 5 = 0               -> ở lại [1]
```

**Treeify** bảo vệ trường hợp xấu. Nếu nhiều key cùng rơi vào một bucket (do `hashCode` tệ, hoặc do kẻ tấn công cố ý gửi các key trùng hash), danh sách dài làm `get` thành O(n). Cây đỏ-đen đưa về O(log n). Cây được sắp theo hash; nếu hash trùng và key là `Comparable` thì dùng `compareTo`. Khi bucket co lại còn **6** node trở xuống (lúc resize tách cây) thì đổi về danh sách. Khoảng cách 8/6 tránh việc đổi qua đổi lại liên tục.

Với `hashCode` tốt, xác suất một bucket vượt 8 node là cực nhỏ, nên treeify là **lưới an toàn** chứ không phải đường chạy bình thường.

### 3.4 Vì sao HashMap không an toàn đa luồng

Hai thread cùng `put` vào cùng một bucket rỗng có thể cùng thấy bucket rỗng ở bước 3 và cùng ghi: một entry **mất**. Hai thread cùng tăng `size` có thể mất một lần đếm. Trong lúc resize, thread khác có thể đọc bảng ở trạng thái dở dang. (Ở Java 7, resize đồng thời còn có thể tạo vòng lặp trong danh sách liên kết, làm `get` chạy vô hạn và CPU lên 100%.) Không có exception nào báo lỗi.

### 3.5 ConcurrentHashMap trong Java 8+

`ConcurrentHashMap` dùng cùng bố cục bảng + bucket + cây, nhưng thay đổi cách ghi:

1. **Đọc (`get`)**: không khoá. Bảng và các field quan trọng của node được đọc theo ngữ nghĩa `volatile`, nên thread đọc luôn thấy node đã được ghi đầy đủ.
2. **Ghi vào bucket rỗng**: dùng **CAS** để đặt node đầu tiên. Thất bại (thread khác vừa đặt) thì thử lại.
3. **Ghi vào bucket đã có node**: `synchronized` trên **node đầu của bucket đó**. Hai thread ghi vào hai bucket khác nhau không chặn nhau.
4. **Đếm `size`**: không dùng một biến chung, mà phân tán ra nhiều ô đếm (giống `LongAdder`) để tránh tranh chấp.
5. **Resize**: nhiều thread cùng **giúp** chuyển dữ liệu, mỗi thread nhận một đoạn bucket. Bucket đã chuyển được đánh dấu bằng một node đặc biệt để thread đọc biết tìm sang bảng mới.

```text
Thread A put(SKU-1)  ---> bucket 1:  synchronized(node đầu bucket 1)
Thread B put(SKU-9)  ---> bucket 15: synchronized(node đầu bucket 15)   chạy song song
Thread C get(SKU-1)  ---> bucket 1:  không khoá, đọc volatile
```

Java 7 dùng cách khác: chia map thành 16 **Segment**, mỗi segment một `ReentrantLock`. Java 8 bỏ segment để khoá mịn hơn (theo từng bucket).

`ConcurrentHashMap` **không cho key hoặc value `null`**. Lý do: với map đồng thời, `get(k) == null` phải có nghĩa duy nhất là "không có key". Nếu cho phép value `null`, bạn không thể phân biệt hai trường hợp bằng một lần gọi mà không có thread khác chen vào.

Các method "đọc, tính, ghi" nguyên tử (`compute`, `computeIfAbsent`, `merge`) chạy hàm của bạn **trong khi giữ khoá của bucket**. Hệ quả:

1. Hàm phải **ngắn và không chặn**: gọi database hay HTTP bên trong `computeIfAbsent` làm mọi thread khác muốn ghi vào cùng bucket phải chờ.
2. Hàm **không được sửa chính map đó**. Từ Java 9, `computeIfAbsent` gọi đệ quy vào cùng map có thể bị phát hiện và ném `IllegalStateException: Recursive update`; ở Java 8 cùng tình huống có thể treo vĩnh viễn.
3. `computeIfAbsent` đảm bảo hàm tạo giá trị chạy **tối đa một lần** cho mỗi key vắng mặt khi nhiều thread cùng gọi; `get` rồi `putIfAbsent` thì không, hai thread có thể cùng tạo giá trị và một bản bị bỏ.

### 3.6 Fail-fast và weakly consistent

`ArrayList` và `HashMap` giữ biến `modCount`, tăng mỗi lần thay đổi cấu trúc (thêm, xoá). Iterator ghi nhớ `modCount` lúc tạo; mỗi bước `next()` nó so sánh lại, khác thì ném `ConcurrentModificationException`. Cơ chế này là **best-effort**: nó giúp phát hiện bug, không phải cơ chế đồng bộ.

Iterator của `ConcurrentHashMap` là **weakly consistent**: không bao giờ ném `ConcurrentModificationException`, duyệt trên bảng tại thời điểm đó và có thể thấy một phần thay đổi đồng thời. `CopyOnWriteArrayList` duyệt trên một **bản chụp** (snapshot) của mảng lúc tạo iterator.

### 3.7 ArrayDeque và PriorityQueue

Hai cấu trúc ít được nói tới nhưng thường là lựa chọn đúng hơn `LinkedList`:

**`ArrayDeque`** là một **mảng vòng**: giữ hai chỉ số `head` và `tail` trên một mảng; thêm hoặc lấy ở **cả hai đầu** là O(1) bằng cách dịch chỉ số, khi chỉ số chạm biên mảng thì quay vòng về đầu bên kia. Hết chỗ thì mảng được mở rộng và chép lại như `ArrayList`. So với `LinkedList` dùng làm hàng đợi hay ngăn xếp, `ArrayDeque` không tạo node cho mỗi phần tử, các phần tử nằm liền nhau, nên nhanh hơn và tốn ít bộ nhớ hơn đáng kể. Nó không nhận phần tử `null` (dùng `null` làm tín hiệu "rỗng" cho `poll()`) và không thread-safe. Tài liệu Java khuyên dùng `ArrayDeque` thay cho class `Stack` cũ.

**`PriorityQueue`** là một **binary heap** cài trên mảng: phần tử ở vị trí `i` có hai con ở `2i + 1` và `2i + 2`, và luôn nhỏ hơn hoặc bằng hai con (theo `Comparable` hoặc `Comparator`).

1. `offer(x)`: đặt x vào cuối mảng rồi **đẩy lên** (sift up), đổi chỗ với cha chừng nào còn nhỏ hơn cha. O(log n).
2. `poll()`: lấy phần tử gốc (nhỏ nhất), đưa phần tử cuối lên gốc rồi **đẩy xuống** (sift down). O(log n).
3. `peek()`: đọc gốc, O(1).

Hệ quả hay bị bỏ qua: **duyệt** một `PriorityQueue` (for-each, `toString`, stream) cho thứ tự của **mảng**, không phải thứ tự ưu tiên; chỉ chuỗi `poll()` mới cho phần tử theo đúng thứ tự. `contains` và `remove(Object)` là O(n).

### 3.8 Collection bất biến của `List.of`, `Set.of`, `Map.of`

Các factory method (Java 9+) trả về cài đặt riêng, không phải `ArrayList` hay `HashMap` được bọc lại:

- **Gọn bộ nhớ:** danh sách 1–2 phần tử dùng class chuyên biệt lưu thẳng phần tử trong field; tập và map lớn hơn dùng một mảng phẳng với dò tuyến tính (open addressing), không có object node cho từng entry.
- **Không nhận `null`** ở bất kỳ đâu (phần tử, key, value); `contains(null)` cũng ném `NullPointerException`.
- **`Set.of(...)` và `Map.of(...)` báo lỗi khi có phần tử trùng** (`IllegalArgumentException`), thay vì lặng lẽ bỏ qua như `HashSet`.
- **Thứ tự duyệt của `Set.of` và `Map.of` được xáo ngẫu nhiên theo mỗi lần chạy JVM** (dựa trên một giá trị "salt" khởi tạo lúc khởi động). Thứ tự ổn định trong một tiến trình nhưng khác giữa hai lần chạy. Test vô tình dựa vào thứ tự duyệt của `Map.of` sẽ lúc qua lúc hỏng; đây là thiết kế có chủ đích để lộ sớm các phụ thuộc như vậy.

### 3.9 Collection tốn bao nhiêu bộ nhớ

Ước lượng bộ nhớ (HotSpot 64-bit, bật nén con trỏ, rút gọn) giải thích vì sao map lớn ăn heap nhanh hơn dự đoán:

| Thành phần | Kích thước |
|---|---|
| Header của mỗi object | 12 byte, làm tròn kích thước object lên bội của 8 |
| Một tham chiếu | 4 byte |
| `HashMap.Node` (hash, key, value, next) | 12 + 4 + 4 + 4 + 4 = 28, làm tròn 32 byte |
| `Long` (key hoặc value đóng hộp) | 24 byte |
| Mảng bucket | 4 byte mỗi ô, khoảng 1,33 ô cho mỗi entry với load factor 0,75 |

Một `HashMap<Long, Long>` 1 triệu entry vì vậy tốn khoảng 1 triệu × (32 + 24 + 24) + vài MB cho mảng bucket, tức **hơn 80 MB**, trong khi dữ liệu thật là 16 MB (hai số 8 byte mỗi entry). Bucket chuyển thành cây còn tốn hơn: `TreeNode` khoảng 64 byte. Với tập dữ liệu số rất lớn, các thư viện collection cho kiểu nguyên thuỷ (Eclipse Collections, fastutil) hoặc một mảng đã sắp xếp kèm tìm kiếm nhị phân có thể giảm bộ nhớ vài lần.

## 4. Sử dụng trong thực tế

Các ví dụ sau giải quyết đúng ba sự cố ở mục 1.1 và vài nhu cầu thường gặp khác của ShopNow.

### 4.1 Khởi tạo đúng kích thước

Catalog biết trước có khoảng 500.000 sản phẩm. Khởi tạo `HashMap` mặc định (16 bucket) sẽ resize khoảng 16 lần. Đoạn code dưới đây cấp đủ ngay từ đầu:

```java
// Java 19+: tính sẵn capacity theo số phần tử và load factor 0,75
Map<Sku, Product> catalog = HashMap.newHashMap(500_000);

// Java cũ hơn: tự tính; "new HashMap<>(500_000)" vẫn resize giữa chừng
Map<Sku, Product> legacy = new HashMap<>((int) (500_000 / 0.75f) + 1);

var lines = new ArrayList<CartLine>(cart.size());   // ArrayList cũng vậy
```

Để ý dòng thứ hai: tham số của constructor `HashMap` là **capacity**, không phải số phần tử. `new HashMap<>(500_000)` làm tròn capacity lên 524.288 nên vẫn resize khi vượt khoảng 393.000 entry (524.288 × 0,75). `newHashMap` (Java 19) tránh nhầm lẫn này.

### 4.2 Danh sách "vừa xem": từ LinkedList sang cấu trúc đúng

Phiên bản chậm: `get(i)` trên `LinkedList` phải đi qua i node mỗi lần, cả vòng lặp thành O(n²).

```java
List<Sku> viewed = new LinkedList<>(history);
for (int i = 0; i < viewed.size(); i++) {
    render(viewed.get(i));                 // mỗi lần get(i) là O(i)
}
```

Nhu cầu thật là "giữ 50 sản phẩm xem gần nhất, không trùng, mới nhất ở cuối". `LinkedHashMap` với **access order** làm đúng việc này và tự loại phần tử cũ nhất:

```java
class RecentlyViewed extends LinkedHashMap<Sku, Product> {
    private static final int MAX = 50;
    RecentlyViewed() { super(64, 0.75f, true); }        // true = access order

    @Override
    protected boolean removeEldestEntry(Map.Entry<Sku, Product> eldest) {
        return size() > MAX;                             // vượt 50 thì bỏ cái cũ nhất
    }
}
```

Mỗi lần `get` hoặc `put` một sản phẩm, nó được chuyển xuống cuối danh sách. Duyệt map cho thứ tự từ cũ nhất tới mới nhất. Lưu ý class này không thread-safe; mỗi phiên người dùng giữ một bản riêng thì không sao.

### 4.3 Bộ đếm lượt xem đa luồng

Phiên bản sai, dù đã dùng `ConcurrentHashMap`: hai bước `get` rồi `put` tách rời, hai thread có thể cùng đọc 41 và cùng ghi 42.

```java
Map<Sku, Long> views = new ConcurrentHashMap<>();
views.put(sku, views.getOrDefault(sku, 0L) + 1);      // check-then-act: mất cập nhật
```

Phiên bản đúng dùng thao tác nguyên tử theo từng key của chính map:

```java
views.merge(sku, 1L, Long::sum);                       // nguyên tử cho từng key
```

Khi một vài sản phẩm "hot" nhận hàng nghìn lượt mỗi giây, mọi thread tranh nhau khoá cùng một bucket. Dùng `LongAdder` làm value để phân tán tranh chấp:

```java
Map<Sku, LongAdder> views = new ConcurrentHashMap<>();

void onView(Sku sku) {
    views.computeIfAbsent(sku, k -> new LongAdder()).increment();
}

long count(Sku sku) {
    LongAdder a = views.get(sku);
    return a == null ? 0 : a.sum();
}
```

`computeIfAbsent` chỉ khoá lần đầu tạo `LongAdder`; các lần sau là `get` không khoá cộng `increment` gần như không tranh chấp.

### 4.4 Xoá phần tử trong lúc duyệt

Phiên bản sai ném `ConcurrentModificationException`:

```java
for (CartLine line : lines) {
    if (line.quantity() == 0) lines.remove(line);       // sửa list trong for-each
}
```

Phiên bản đúng:

```java
lines.removeIf(line -> line.quantity() == 0);            // Java 8+
```

`removeIf` dùng iterator nội bộ và gom việc dời phần tử, vừa đúng vừa nhanh hơn xoá từng cái.

### 4.5 Truy vấn khoảng với TreeMap

Bảng giá khuyến mãi theo mốc thời gian: "giá áp dụng tại thời điểm t là mốc gần nhất ≤ t". `TreeMap` trả lời trong O(log n):

```java
NavigableMap<Instant, Money> priceTimeline = new TreeMap<>();
priceTimeline.put(Instant.parse("2026-11-11T00:00:00Z"), new Money(199_000, "VND"));
priceTimeline.put(Instant.parse("2026-11-12T00:00:00Z"), new Money(249_000, "VND"));

Money priceAt(Instant t) {
    var entry = priceTimeline.floorEntry(t);            // mốc lớn nhất <= t
    return entry == null ? basePrice : entry.getValue();
}
```

Với `HashMap` bạn sẽ phải duyệt toàn bộ key để tìm mốc gần nhất.

### 4.6 Đo bộ nhớ thật của collection

Ước lượng ở mục 3.9 nên được kiểm chứng trên dữ liệu thật. Với service đang chạy, histogram class cho biết loại object nào chiếm heap:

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

Cách đọc: 14 triệu `HashMap$Node` và 14 triệu `Long` là dấu hiệu một (hoặc vài) map khoá `Long` rất lớn; `[Ljava.util.HashMap$Node;` là mảng bucket. Hơn 900 MB cho phần cấu trúc, so với 40 MB cho chính các `Product`. Lệnh này buộc một lần GC toàn phần trước khi đếm (chỉ đếm object còn sống), nên tránh chạy lặp lại trên service đang chịu tải cao.

Trong test hoặc khi thử nghiệm thiết kế, thư viện **JOL** (Java Object Layout của OpenJDK) đo chính xác một cấu trúc:

```java
Map<Long, Long> m = new HashMap<>();
for (long i = 0; i < 1_000_000; i++) m.put(i, i);
System.out.println(GraphLayout.parseInstance(m).toFootprint());   // liệt kê theo class và tổng byte
```

### 4.7 Cache có giới hạn dùng chung giữa các thread

`RecentlyViewed` ở mục 4.2 không thread-safe. Một cache sản phẩm dùng chung cho mọi request cần: giới hạn kích thước, hết hạn theo thời gian, an toàn đa luồng, và không khoá toàn bộ khi đọc. Bọc `LinkedHashMap` bằng `Collections.synchronizedMap` đúng nhưng mọi lần đọc đều tranh một khoá (với access order, `get` cũng sửa cấu trúc). Thư viện **Caffeine** giải quyết đúng bài toán này:

```java
LoadingCache<Sku, Product> productCache = Caffeine.newBuilder()
        .maximumSize(100_000)                              // giới hạn số phần tử
        .expireAfterWrite(Duration.ofMinutes(5))           // dữ liệu không cũ quá 5 phút
        .recordStats()                                     // đếm hit/miss để theo dõi
        .build(sku -> productRepository.findBySku(sku));   // tải khi thiếu, một lần cho mỗi key

Product p = productCache.get(Sku.of("PHONE-X"));
```

Các điểm quyết định:

1. **`maximumSize` thay vì để không giới hạn**: map cache không giới hạn là rò rỉ bộ nhớ chậm. Caffeine loại phần tử theo thuật toán Window TinyLFU, giữ lại phần tử được dùng **thường xuyên** chứ không chỉ phần tử **mới dùng gần đây** như LRU.
2. **Hàm tải chạy tối đa một lần cho mỗi key** dù nhiều thread cùng hỏi (tương tự `computeIfAbsent`, mục 3.5), tránh 100 request cùng truy vấn database cho một sản phẩm vừa hết hạn.
3. **Hàm tải nằm ngoài khoá toàn cục** nhưng vẫn chặn các thread hỏi **cùng key**; truy vấn chậm trong hàm tải làm chậm đúng các request cần key đó.
4. Với Spring, `spring-boot-starter-cache` kèm Caffeine cho phép dùng `@Cacheable("products")` và cấu hình `spring.cache.caffeine.spec=maximumSize=100000,expireAfterWrite=5m`.

Theo dõi `productCache.stats().hitRate()` (hoặc metric `cache.gets` qua Micrometer): tỉ lệ hit thấp nghĩa là kích thước quá nhỏ so với tập dữ liệu nóng, hoặc thời gian hết hạn quá ngắn.

### 4.8 Top 10 sản phẩm bán chạy bằng heap kích thước cố định

Job thống kê duyệt 5 triệu dòng bán hàng đã gộp theo sản phẩm, cần 10 sản phẩm doanh thu cao nhất. Sắp xếp cả 5 triệu phần tử là O(n log n) và giữ toàn bộ trong bộ nhớ. Một **min-heap** chỉ 10 phần tử làm việc này trong O(n log 10):

```java
List<ProductSales> topK(Iterable<ProductSales> all, int k) {
    PriorityQueue<ProductSales> heap =
            new PriorityQueue<>(k, Comparator.comparingLong(ProductSales::revenueVnd));   // nhỏ nhất ở gốc
    for (ProductSales s : all) {
        if (heap.size() < k) {
            heap.offer(s);
        } else if (s.revenueVnd() > heap.peek().revenueVnd()) {
            heap.poll();                                    // bỏ phần tử nhỏ nhất trong top hiện tại
            heap.offer(s);
        }
    }
    List<ProductSales> result = new ArrayList<>(heap);
    result.sort(Comparator.comparingLong(ProductSales::revenueVnd).reversed());   // duyệt heap không theo thứ tự (mục 3.7)
    return result;
}
```

Các điểm quyết định:

1. **Min-heap, không phải max-heap**: gốc là phần tử **nhỏ nhất trong top hiện tại**, tức ngưỡng mà phần tử mới phải vượt qua. So với gốc là O(1); chỉ khi vượt mới tốn O(log k).
2. **Bộ nhớ O(k)** bất kể số dòng đầu vào, nên đọc dữ liệu theo dòng (stream từ database với `fetchSize`) mà không cần nạp hết.
3. **Sắp xếp lại ở cuối**: chuyển heap sang list rồi sort, vì thứ tự duyệt của heap không phải thứ tự ưu tiên.
4. Khi hai sản phẩm bằng doanh thu, thêm tiêu chí phụ vào `Comparator` (ví dụ `thenComparing(ProductSales::sku)`) để kết quả ổn định giữa các lần chạy.

Kiểm chứng: test so sánh kết quả của `topK` với cách đơn giản (sort toàn bộ rồi lấy 10) trên vài nghìn bộ dữ liệu ngẫu nhiên; hai cách phải luôn ra cùng danh sách.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây không gây lỗi biên dịch và thường qua được test đơn vị.

### 5.1 `HashMap` dùng chung giữa nhiều thread

- **Triệu chứng:** số liệu thiếu, entry biến mất; trên Java 7 có thể CPU 100% do vòng lặp vô hạn.
- **Nguyên nhân:** `HashMap` không đồng bộ (mục 3.4).
- **Cách phát hiện:** tìm field `Map` trong bean singleton của Spring (service, controller) mà không phải `ConcurrentHashMap` hoặc không được khoá.
- **Cách sửa:** `ConcurrentHashMap`, hoặc object immutable được tạo một lần rồi chỉ đọc (`Map.copyOf`).

### 5.2 Check-then-act trên `ConcurrentHashMap`

- **Triệu chứng:** như mục 1.1: đã dùng map thread-safe mà vẫn mất cập nhật hoặc khởi tạo hai lần.
- **Nguyên nhân:** từng thao tác `get`, `put`, `containsKey` là nguyên tử, nhưng **chuỗi** của chúng thì không.
- **Cách phát hiện:** grep `containsKey` hoặc `get(...)` theo sau bởi `put` trên cùng map.
- **Cách sửa:** `merge`, `compute`, `computeIfAbsent`, `putIfAbsent`.

:::pitfall Sửa map bên trong computeIfAbsent
Hàm truyền vào `computeIfAbsent` của `ConcurrentHashMap` không được sửa **chính map đó** (ví dụ tính cache đệ quy). Java 8 có thể treo, Java 9+ thường ném `IllegalStateException: Recursive update`. Hàm này cũng nên ngắn, vì nó chạy trong lúc giữ khoá của bucket.
:::

### 5.3 Collection không sửa được

- **Triệu chứng:** `UnsupportedOperationException` khi `add`; `NullPointerException` khi `contains(null)`.
- **Nguyên nhân:** `List.of`, `Map.of` (Java 9+) và `Stream.toList()` trả collection bất biến, không chấp nhận `null`. `Arrays.asList` trả list **cố định kích thước** gắn với mảng gốc: `set` được, `add`/`remove` thì không.
- **Cách sửa:** cần sửa thì bọc `new ArrayList<>(...)`. Coi collection bất biến là mặc định cho dữ liệu trả về từ service.

### 5.4 `hashCode` tệ

- **Triệu chứng:** `HashMap` lớn chậm bất thường, profile thấy nhiều thời gian trong `TreeNode.find` hoặc `equals`.
- **Nguyên nhân:** `hashCode` trả hằng số hoặc ít giá trị khác nhau (ví dụ chỉ dùng mã danh mục), dồn nhiều key vào ít bucket.
- **Cách sửa:** dùng `record` hoặc `Objects.hash` trên đủ các field định danh.

## 6. Trade-off, so sánh và khi nào không dùng

Bảng dưới tóm tắt cách chọn theo mẫu truy cập. Khi phân vân, bắt đầu với `ArrayList` và `HashMap`, chỉ đổi khi có lý do đo được.

| Nhu cầu | Chọn | Tránh |
|---|---|---|
| Danh sách, truy cập theo chỉ số, duyệt | `ArrayList` | `LinkedList` |
| Hàng đợi / stack một thread | `ArrayDeque` | `Stack`, `LinkedList` |
| Tra cứu theo khoá | `HashMap` | `Hashtable` |
| Giữ thứ tự chèn hoặc LRU nhỏ | `LinkedHashMap` | Tự ghép `HashMap` + `List` |
| Sắp xếp, truy vấn khoảng | `TreeMap` / `TreeSet` | Sắp xếp lại mỗi lần đọc |
| Ưu tiên (top-K, lịch hẹn) | `PriorityQueue` | Sắp xếp toàn bộ list |
| Key là enum | `EnumMap` / `EnumSet` | `HashMap<Enum, ...>` |
| Map dùng chung nhiều thread | `ConcurrentHashMap` | `Hashtable`, `Collections.synchronizedMap` |
| List đọc rất nhiều, ghi rất hiếm, nhiều thread (danh sách listener) | `CopyOnWriteArrayList` | Dùng cho list ghi thường xuyên |
| Cache có giới hạn, TTL | Caffeine | `ConcurrentHashMap` tự viết |

**So sánh ba lựa chọn map đồng bộ:**

| | `Hashtable` | `Collections.synchronizedMap` | `ConcurrentHashMap` |
|---|---|---|---|
| Khoá | Mọi phương thức `synchronized` trên cả map | Một mutex chung cho cả map | Khoá theo bucket, đọc không khoá |
| Duyệt | Fail-fast | Phải tự `synchronized(map)` khi duyệt | Weakly consistent, không cần khoá |
| `null` | Không | Theo map gốc | Không |
| Thao tác ghép nguyên tử | Không có API | Không có API | `merge`, `compute`... |
| Hiện trạng | Lớp cũ, không dùng | Khi cần bọc nhanh map có sẵn | Lựa chọn mặc định |

## 7. Vận hành production

Collection hiếm khi là nguyên nhân sự cố trực tiếp, nhưng thường là thứ chiếm nhiều bộ nhớ nhất trong heap dump.

- **Đọc heap dump** (Eclipse MAT, phần "Dominator tree"): một `HashMap` hoặc `ConcurrentHashMap` giữ hàng trăm MB thường là cache không giới hạn. Mỗi entry `HashMap` tốn khoảng 32–48 byte cho node, chưa kể key và value (số liệu minh hoạ, phụ thuộc compressed oops).
- **Profile CPU**: thời gian lớn trong `HashMap.resize` cho thấy cần khởi tạo đúng kích thước; trong `equals`/`hashCode` cho thấy key tệ hoặc `equals` quá nặng.
- **Thread dump**: nhiều thread `BLOCKED` trên `ConcurrentHashMap.putVal` hoặc `computeIfAbsent` cho thấy một key hot hoặc hàm tính toán chậm bên trong `compute`.
- **Thay cache tự viết bằng Caffeine** khi cần giới hạn kích thước, hết hạn và metric hit rate.

## 8. Góc phỏng vấn

`HashMap` và `ConcurrentHashMap` là hai câu hỏi collection kinh điển nhất. Người phỏng vấn muốn nghe cơ chế theo từng bước và hiểu vì sao có từng con số.

:::interview "HashMap hoạt động thế nào trong Java 8+?"
Trả lời theo luồng `put`: trộn hash `h ^ (h >>> 16)`, chọn bucket `(n - 1) & hash`, so `hash` + `equals`, nối cuối danh sách; treeify khi bucket vượt 8 node **và** capacity ≥ 64, untreeify khi ≤ 6; resize gấp đôi khi vượt capacity × 0,75, entry ở lại hoặc dời thêm `oldCap`. Kết thúc bằng: không thread-safe, dùng `ConcurrentHashMap`. Bị trừ điểm: nói treeify chỉ phụ thuộc độ dài bucket mà quên điều kiện capacity ≥ 64, hoặc nói `HashMap` luôn O(1).
:::

:::interview "ConcurrentHashMap khác Hashtable thế nào?"
Nêu: `Hashtable` khoá cả map cho mọi thao tác; `ConcurrentHashMap` Java 8+ đọc không khoá, ghi dùng CAS cho bucket rỗng và `synchronized` trên node đầu bucket, resize có nhiều thread cùng giúp. Không cho `null` vì `get` trả `null` phải có nghĩa duy nhất. Điểm cộng: chỉ ra bẫy check-then-act và dùng `merge`/`compute`, nhắc Java 7 dùng Segment.
:::

## Key takeaways

- `ArrayList` là mặc định cho List; `LinkedList` hiếm khi đúng, `get(i)` của nó là O(n).
- `HashMap`: bucket = `(n-1) & hash`, resize khi vượt 0,75 capacity, treeify khi bucket vượt 8 node và capacity ≥ 64.
- Khởi tạo map đúng kích thước bằng `HashMap.newHashMap(n)` (Java 19+); tham số constructor là capacity.
- `ConcurrentHashMap` đọc không khoá, ghi khoá theo bucket; không cho `null`.
- Map thread-safe vẫn sai nếu check-then-act; dùng `merge`, `compute`, `computeIfAbsent`.
- Xoá khi duyệt bằng `removeIf` hoặc iterator, không sửa collection trong for-each.
