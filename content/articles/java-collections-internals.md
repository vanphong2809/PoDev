---
id: art-java-collections-internals
slug: java-collections-internals
title: "Collections bên trong: ArrayList, HashMap và ConcurrentHashMap"
summary: "Collection nào dùng cho bài toán nào, HashMap Java 8+ hoạt động ra sao (hash, bucket, treeify, resize) và ConcurrentHashMap đạt thread-safe thế nào mà vẫn nhanh."
topic: java
subtopic: "Collections"
level: intermediate
readTimeMin: 35
tags: [collections, arraylist, hashmap, concurrenthashmap, treeify, fail-fast]
updatedAt: 2026-11-27
relatedQuestions: [q-java-02, q-java-10, q-java-12]
relatedArticles: [java-core-essentials, java-memory-model, java-generics, java-comparable-comparator]
---

Collection là thứ bạn dùng nhiều nhất trong code Java. Chọn sai hoặc dùng sai có thể làm chương trình chậm hẳn, hoặc làm dữ liệu sai mà không có lỗi nào được báo. Ba ví dụ quen thuộc là truy cập `LinkedList` theo chỉ số, cho nhiều thread dùng chung một `HashMap`, và dùng `ConcurrentHashMap` theo kiểu "kiểm tra trước rồi mới ghi". "HashMap hoạt động thế nào" cũng là câu phỏng vấn Java rất phổ biến, và câu trả lời tốt cần hiểu cơ chế chứ không chỉ thuộc con số.

## 1. Tổng quan: Collections Framework là gì và tại sao cần hiểu bên trong

Mục này đặt bối cảnh: collection giải quyết vấn đề gì, vì sao chỉ biết API là chưa đủ.

### 1.1 Vấn đề cần giải quyết

Service catalog của **ShopNow** giữ khoảng 500.000 sản phẩm trong bộ nhớ để trả lời nhanh trang danh sách. Ba sự cố xảy ra trong một quý:

- Trang "sản phẩm vừa xem" lấy phần tử thứ `i` trong một `LinkedList` bên trong vòng lặp. Danh sách 10.000 phần tử làm API mất **hơn 1 giây**.
- Bộ đếm lượt xem sản phẩm dùng `HashMap<Sku, Integer>` chung cho 200 thread của Tomcat. Số liệu cuối ngày **thấp hơn thực tế khoảng 7%** (số liệu minh hoạ), không có exception nào.
- Sau khi đổi sang `ConcurrentHashMap`, số liệu vẫn sai, vì code viết `map.put(sku, map.get(sku) + 1)`.

Cả ba đều là code "chạy được", qua test đơn vị, chỉ sai khi dữ liệu lớn hoặc có tải đồng thời.

### 1.2 Collections Framework là gì

**Java Collections Framework** là bộ công cụ có sẵn để lưu và lấy một nhóm object. Nó gồm hai lớp:

| Lớp | Ví dụ | Nói lên điều gì |
|---|---|---|
| **Interface** | `List`, `Set`, `Map`, `Queue` | Bạn **làm được gì** với nhóm object |
| **Cài đặt** | `ArrayList`, `HashMap`, `TreeMap` | Việc nào chạy **nhanh**, việc nào **chậm**, tuỳ cấu trúc dữ liệu bên trong |

**Một hình ảnh để dễ nhớ** là ba cách cất đồ:

| Cách cất | Giống | Nhanh ở | Chậm ở |
|---|---|---|---|
| Kệ sách đánh số | `ArrayList` | Lấy theo số thứ tự | Chèn vào giữa, vì phải dời cả hàng phía sau |
| Đoàn tàu nhiều toa | `LinkedList` | Nối thêm toa ở đầu hoặc cuối | Tìm toa thứ 50, vì phải đi qua 49 toa trước |
| Tủ ngăn kéo có nhãn | `HashMap` | Biết nhãn thì mở đúng ngăn ngay | Muốn xem đồ theo thứ tự |

Cả ba đều "chứa được đồ", nhưng mỗi cách hợp với một kiểu sử dụng. Phép so sánh này không nói lên chi phí bộ nhớ và việc CPU đọc dữ liệu nhanh hay chậm, hai điều sẽ được bàn ở mục 3.

Sơ đồ rút gọn các interface và cài đặt chính:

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

**Mô hình tư duy:** mỗi collection là một sự **đánh đổi** giữa tốc độ đọc, tốc độ ghi, bộ nhớ và an toàn khi nhiều thread cùng dùng. Vì vậy trước khi chọn, hãy trả lời hai câu hỏi:

1. Thao tác nào xảy ra nhiều nhất?
2. Có bao nhiêu thread cùng đọc, ghi vào nó?

Ký hiệu **O(1)**, **O(log n)**, **O(n)** trong bài cho biết thời gian tăng thế nào khi số phần tử `n` tăng: gần như không đổi, tăng rất chậm, và tăng tỉ lệ thuận với `n`.

## 3. Cơ chế hoạt động

Mục này đi từ cấu trúc đơn giản nhất (`ArrayList`) tới phức tạp nhất (`ConcurrentHashMap`).

### 3.1 ArrayList: mảng tự mở rộng

Bên trong, `ArrayList` là một mảng `Object[]`. Từ Java 8, nếu bạn không chỉ định kích thước thì ban đầu mảng rỗng, tới lần `add` đầu tiên mới được cấp 10 ô.

Chi phí của từng thao tác phụ thuộc vào việc có phải dời hay chép phần tử không:

| Thao tác | Điều xảy ra | Chi phí |
|---|---|---|
| `add(x)` khi còn chỗ | Đặt x vào ô trống ở cuối | O(1) |
| `add(x)` khi hết chỗ | Tạo mảng mới lớn gấp khoảng **1,5 lần**, chép mọi phần tử sang, rồi đặt x | O(n) cho lần đó |
| `add(0, x)`, `remove(0)` | Dời mọi phần tử phía sau đi một ô | O(n) |
| `get(i)` | Đọc thẳng ô thứ i | O(1) |

Việc phải chép cả mảng xảy ra hiếm, vì mỗi lần mở rộng lại có thêm nhiều chỗ trống. Tính trung bình, `add` ở cuối vẫn là O(1).

#### Vì sao duyệt `ArrayList` nhanh hơn `LinkedList`

- Trong `ArrayList`, các tham chiếu nằm **liền nhau** trong bộ nhớ. CPU đọc trước được cả đoạn vào cache (gọi là cache-friendly), nên duyệt rất nhanh.
- Trong `LinkedList`, mỗi phần tử nằm trong một **node** riêng. Các node có thể nằm rải rác trong heap, mỗi node còn giữ thêm hai tham chiếu `prev` và `next`. Kết quả là vừa tốn bộ nhớ hơn, vừa duyệt chậm hơn.

### 3.2 HashMap: từ key tới bucket

`HashMap` trong Java 8+ là một mảng các **bucket** (gọi là `table`). Mỗi bucket chứa các cặp key–value được xếp vào cùng vị trí đó:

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

Thông thường một bucket rỗng hoặc là một danh sách liên kết ngắn. Khi quá dài, nó được chuyển thành cây (mục 3.3).

#### Các bước của `put(key, value)`

**Bước 1. Tính hash và trộn bit.** Lấy `h = key.hashCode()`, rồi tính `hash = h ^ (h >>> 16)`. Phép này trộn các bit cao xuống các bit thấp. Cần làm vậy vì bước 2 chỉ dùng một số bit thấp.

**Bước 2. Tìm bucket.** `index = (capacity - 1) & hash`. **Capacity** (số bucket) luôn là **luỹ thừa của 2**. Nhờ vậy phép `&` này cho kết quả như phép chia lấy dư, nhưng nhanh hơn.

**Bước 3. Bucket đang rỗng:** tạo node mới và đặt vào.

**Bước 4. Bucket đã có node:** duyệt từng node, so `hash` trước rồi mới gọi `equals`.

- Gặp key bằng nhau thì **ghi đè value**.
- Không gặp thì nối node mới vào **cuối** danh sách.

**Bước 5. Kiểm tra độ dài bucket.** Ngưỡng là `TREEIFY_THRESHOLD = 8`. Khi nối node thứ 9, tức danh sách **vượt quá 8 node**, `HashMap` xử lý theo capacity:

- capacity **nhỏ hơn 64:** mở rộng bảng (resize), chưa tạo cây;
- capacity **từ 64 trở lên:** chuyển bucket đó thành cây (**treeify**).

**Bước 6. Cập nhật kích thước.** Với key mới, tăng `size`. Nếu `size` vượt **threshold** (capacity × load factor) thì resize.

`get(key)` lặp lại bước 1 và 2 để tìm đúng bucket, rồi tìm trong bucket đó bằng `hash` và `equals`.

`HashMap` cho phép **một key `null`** (key này luôn nằm ở bucket 0) và nhiều value `null`.

### 3.3 Resize và treeify

Hai cơ chế này giải quyết hai vấn đề khác nhau: **resize** xử lý việc bảng quá đầy, còn **treeify** xử lý việc một bucket quá dài.

#### Resize

Resize tạo bảng mới lớn **gấp đôi** và chia lại các entry vào bảng mới. Java 8 có một cách chia rất gọn: vì capacity tăng đúng gấp đôi, mỗi entry chỉ có thể rơi vào một trong hai chỗ:

- giữ **nguyên vị trí cũ**; hoặc
- chuyển tới **vị trí cũ + capacity cũ**.

Chỗ nào trong hai chỗ đó được quyết định bởi **một bit** của hash. JDK chỉ cần xem bit này, không phải tính lại từ đầu, và vẫn giữ được thứ tự trước sau giữa các node. Ví dụ:

```text
capacity 16 -> 32, hash của SKU-17 = ...1 0001
  bit thứ 5 (giá trị 16) = 1  -> chuyển từ [1] sang [1 + 16] = [17]
hash của SKU-1  = ...0 0001
  bit thứ 5 = 0               -> ở lại [1]
```

#### Treeify

Treeify đề phòng trường hợp xấu: rất nhiều key rơi vào cùng một bucket. Nguyên nhân có thể là `hashCode` viết kém, hoặc có người cố ý gửi lên các key trùng hash để tấn công. Khi đó danh sách trong bucket dài ra, và `get` phải đi qua từng node, tức O(n).

Chuyển bucket thành **cây đỏ-đen** (một loại cây tìm kiếm tự cân bằng) đưa chi phí về O(log n). Cây được sắp theo hash; khi hash trùng nhau và key implement `Comparable`, cây dùng `compareTo` để phân biệt.

Chiều ngược lại cũng có: khi resize tách một cây ra và một phần chỉ còn **6 node** trở xuống, phần đó trở lại thành danh sách. Hai ngưỡng khác nhau (8 và 6) tránh cho bucket bị chuyển qua chuyển lại liên tục.

Với `hashCode` tốt, một bucket vượt quá 8 node là chuyện cực hiếm. Vì vậy hãy coi treeify là **lưới an toàn**, không phải cách `HashMap` hoạt động bình thường.

### 3.4 Vì sao HashMap không an toàn đa luồng

`HashMap` không có cơ chế nào ngăn hai thread cùng sửa nó một lúc. Dưới đây là ba tình huống hỏng điển hình:

| Tình huống | Hậu quả |
|---|---|
| Hai thread cùng `put` vào một bucket rỗng; cả hai thấy bucket rỗng (bước 3) và cùng ghi | Một entry **bị mất** |
| Hai thread cùng tăng `size` | Có thể mất một lần đếm |
| Một thread đang resize, thread khác đọc bảng | Thấy bảng ở trạng thái dở dang |

Với Java 7, resize đồng thời còn có thể biến danh sách liên kết trong bucket thành **vòng lặp**, khiến `get` chạy mãi không dừng và CPU lên 100%.

Điều đáng sợ nhất là thường **không có exception nào** báo cho bạn biết.

### 3.5 ConcurrentHashMap trong Java 8+

`ConcurrentHashMap` cũng tổ chức dữ liệu bằng bảng, bucket và cây. Khác biệt nằm ở cách nó cho nhiều thread cùng đọc, ghi an toàn.

#### Năm cơ chế chính

**1. Đọc (`get`) không dùng khoá.** Bảng và các field quan trọng của node được đọc theo ngữ nghĩa `volatile` (bảo đảm thread đọc thấy dữ liệu mới nhất đã ghi xong), nên không bao giờ thấy một node đang ghi dở.

**2. Ghi vào bucket rỗng bằng CAS.** **CAS** (compare-and-swap) là thao tác của CPU: chỉ ghi giá trị mới nếu giá trị hiện tại vẫn đúng như lúc đọc. Nếu thread khác vừa đặt node vào trước, CAS thất bại và thread này thử lại. Không cần khoá.

**3. Ghi vào bucket đã có node thì khoá riêng bucket đó.** Thread dùng `synchronized` trên **node đầu của bucket**. Hai thread ghi vào hai bucket khác nhau không phải chờ nhau.

**4. Đếm kích thước bằng nhiều ô đếm.** Nếu mọi thread cùng cập nhật một biến đếm, chúng sẽ tranh nhau. Thay vào đó, việc đếm được chia ra nhiều ô, theo cách giống `LongAdder`.

**5. Nhiều thread cùng giúp resize.** Mỗi thread nhận chuyển một đoạn bucket sang bảng mới. Bucket đã chuyển xong được đánh dấu bằng một node đặc biệt, để thread đọc biết phải tìm ở bảng mới.

Sơ đồ dưới đây cho thấy ba thread làm việc cùng lúc:

```text
Thread A put(SKU-1)  ---> bucket 1:  synchronized(node đầu bucket 1)
Thread B put(SKU-9)  ---> bucket 15: synchronized(node đầu bucket 15)   chạy song song
Thread C get(SKU-1)  ---> bucket 1:  không khoá, đọc volatile
```

Java 7 làm khác: map được chia thành các **segment** (mặc định 16), mỗi segment có một `ReentrantLock`. Từ Java 8, segment bị bỏ để khoá ở phạm vi nhỏ hơn, là từng bucket.

#### Vì sao không cho `null`

`ConcurrentHashMap` **không nhận key hay value `null`**. Với map thường, khi `get(k)` trả `null`, bạn có thể gọi thêm `containsKey(k)` để biết là "không có key" hay "value là `null`". Với map đang bị nhiều thread sửa, một thread khác có thể thay đổi dữ liệu **giữa hai lời gọi** đó, nên câu trả lời không đáng tin. Cấm `null` làm cho `get(k) == null` chỉ còn một nghĩa là không có key.

#### Dùng đúng `compute`, `computeIfAbsent`, `merge`

Ba method này thực hiện trọn chuỗi "đọc, tính, ghi" một cách nguyên tử (không thread nào chen vào giữa được). Để làm vậy, chúng chạy hàm của bạn **trong khi đang giữ khoá của bucket**. Điều này dẫn tới ba quy tắc:

1. **Hàm phải ngắn và không chờ đợi.** Nếu gọi database hay HTTP bên trong `computeIfAbsent`, mọi thread muốn ghi vào cùng bucket phải đứng chờ.
2. **Hàm không được sửa chính map đó.** Với Java 9+, `computeIfAbsent` gọi lồng vào cùng map có thể bị phát hiện và ném `IllegalStateException: Recursive update`. Ở Java 8, tình huống tương tự có thể làm chương trình treo.
3. **Nên dùng `computeIfAbsent` khi cần tạo giá trị một lần.** Nó bảo đảm với mỗi key đang vắng, hàm tạo giá trị được chạy **tối đa một lần** dù nhiều thread cùng gọi. Nếu tự viết `get` rồi `putIfAbsent`, hai thread có thể cùng tạo giá trị và một bản bị bỏ đi.

### 3.6 Fail-fast và weakly consistent

Phần này trả lời câu hỏi: chuyện gì xảy ra khi bạn đang duyệt một collection mà nó bị sửa?

#### Fail-fast: `ArrayList`, `HashMap`

Hai class này có một bộ đếm tên là `modCount`, tăng lên mỗi khi cấu trúc thay đổi (thêm hoặc xoá phần tử).

1. Khi tạo iterator, iterator ghi nhớ giá trị `modCount` hiện tại.
2. Mỗi lần gọi `next()`, nó so lại. Nếu `modCount` đã khác, nó ném `ConcurrentModificationException`.

Cơ chế này chỉ **cố gắng phát hiện** (best-effort) để giúp bạn tìm bug. Nó không bảo đảm phát hiện được mọi trường hợp, và không phải cơ chế đồng bộ giữa các thread.

#### Các cách duyệt không ném lỗi

| Collection | Iterator duyệt trên cái gì |
|---|---|
| `ConcurrentHashMap` | **Weakly consistent:** không ném `ConcurrentModificationException`; có thể thấy hoặc không thấy những thay đổi xảy ra trong lúc đang duyệt |
| `CopyOnWriteArrayList` | Một **bản chụp** (snapshot) của mảng tại lúc tạo iterator; không thấy thay đổi nào sau đó |

### 3.7 ArrayDeque và PriorityQueue

Hai cấu trúc này ít được nhắc tới, nhưng thường là lựa chọn đúng hơn `LinkedList`.

#### `ArrayDeque`: hàng đợi hai đầu

**`ArrayDeque`** là một **mảng vòng**. Nó giữ hai chỉ số `head` và `tail` trên một mảng. Thêm hoặc lấy phần tử ở **cả hai đầu** chỉ là dịch chỉ số, nên tốn O(1); khi chỉ số chạm mép mảng, nó quay vòng sang đầu bên kia. Khi hết chỗ, mảng được mở rộng và chép sang, giống `ArrayList`.

So với việc dùng `LinkedList` làm hàng đợi hay ngăn xếp, `ArrayDeque` không phải tạo node cho từng phần tử và các tham chiếu nằm liền nhau. Vì vậy nó nhanh hơn và tốn ít bộ nhớ hơn đáng kể.

Hai giới hạn cần nhớ:

- Không nhận phần tử `null`, vì `null` được `poll()` dùng để báo "hàng đợi rỗng".
- Không thread-safe.

Tài liệu Java khuyên dùng `ArrayDeque` thay cho class `Stack` cũ.

#### `PriorityQueue`: lấy phần tử nhỏ nhất trước

**`PriorityQueue`** được cài bằng **binary heap** trên một mảng. Binary heap là một cây nhị phân xếp vào mảng: phần tử ở vị trí `i` có hai con ở vị trí `2i + 1` và `2i + 2`. Quy tắc duy nhất là cha luôn nhỏ hơn hoặc bằng con (so theo `Comparable` hoặc `Comparator`). Nhờ vậy phần tử nhỏ nhất luôn nằm ở gốc.

| Thao tác | Cách làm | Chi phí |
|---|---|---|
| `offer(x)` | Đặt x vào cuối mảng, rồi **đẩy lên** (sift up): đổi chỗ với cha chừng nào x còn nhỏ hơn cha | O(log n) |
| `poll()` | Lấy gốc ra, đưa phần tử cuối lên gốc, rồi **đẩy xuống** (sift down) tới đúng chỗ | O(log n) |
| `peek()` | Chỉ đọc gốc | O(1) |
| `contains`, `remove(Object)` | Phải dò trong mảng | O(n) |

Một điểm hay bị bỏ qua: khi **duyệt** `PriorityQueue` (for-each, `toString`, stream), bạn nhận thứ tự các phần tử **trong mảng**, không phải thứ tự ưu tiên. Chỉ gọi `poll()` liên tiếp mới lấy ra đúng thứ tự.

### 3.8 Collection bất biến của `List.of`, `Set.of`, `Map.of`

Các method `List.of`, `Set.of`, `Map.of` (Java 9+) trả về những cài đặt riêng của JDK. Chúng không phải là `ArrayList` hay `HashMap` được bọc lại. Bốn điểm khác biệt cần biết:

**1. Tốn ít bộ nhớ.** Với trường hợp một, hai phần tử, JDK dùng class chuyên biệt lưu thẳng phần tử trong field. `Set` và `Map` lớn hơn dùng một mảng phẳng (kỹ thuật open addressing: va chạm thì tìm ô trống kế tiếp), không tạo object node cho từng entry.

**2. Không nhận `null`** ở bất kỳ vị trí nào (phần tử, key, value). Ngay cả `contains(null)` cũng ném `NullPointerException`.

**3. Báo lỗi khi trùng.** `Set.of(...)` có phần tử trùng, hoặc `Map.of(...)` có key trùng, sẽ ném `IllegalArgumentException`. `HashSet` thì chỉ lặng lẽ bỏ qua.

**4. Thứ tự duyệt thay đổi giữa các lần chạy.** Với `Set.of` và `Map.of`, thứ tự duyệt được xáo theo một giá trị ngẫu nhiên (salt) chọn lúc JVM khởi động. Trong một lần chạy thì thứ tự ổn định, nhưng lần chạy sau có thể khác. Một test vô tình phụ thuộc thứ tự này sẽ lúc qua lúc hỏng. Đây là thiết kế có chủ đích, để bạn phát hiện sớm những chỗ phụ thuộc như vậy.

### 3.9 Collection tốn bao nhiêu bộ nhớ

Ước lượng bộ nhớ (HotSpot 64-bit, bật nén con trỏ, rút gọn) giải thích vì sao map lớn ăn heap nhanh hơn dự đoán:

| Thành phần | Kích thước |
|---|---|
| Header của mỗi object | 12 byte, làm tròn kích thước object lên bội của 8 |
| Một tham chiếu | 4 byte |
| `HashMap.Node` (hash, key, value, next) | 12 + 4 + 4 + 4 + 4 = 28, làm tròn 32 byte |
| `Long` (key hoặc value đóng hộp) | 24 byte |
| Mảng bucket | 4 byte mỗi ô, khoảng 1,33 ô cho mỗi entry với load factor 0,75 |

**Ví dụ tính toán** với một `HashMap<Long, Long>` có 1 triệu entry:

- Mỗi entry cần một node (32 byte), một `Long` làm key (24 byte) và một `Long` làm value (24 byte), tổng 80 byte.
- Cộng thêm vài MB cho mảng bucket, tổng bộ nhớ là **hơn 80 MB**.
- Trong khi dữ liệu thật chỉ khoảng 16 MB (mỗi entry hai số 8 byte).

Bucket đã chuyển thành cây còn tốn hơn, vì mỗi `TreeNode` khoảng 64 byte.

Với tập dữ liệu số rất lớn, bạn có thể giảm bộ nhớ vài lần bằng thư viện collection cho kiểu nguyên thuỷ (Eclipse Collections, fastutil), hoặc dùng mảng đã sắp xếp rồi tìm kiếm nhị phân.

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

Hai phần trong đoạn code làm nên hành vi này:

- Tham số `true` trong `super(...)` bật **access order**: mỗi lần `get` hoặc `put`, sản phẩm đó được chuyển xuống cuối. Vì vậy duyệt map sẽ đi từ sản phẩm lâu chưa xem nhất tới sản phẩm vừa xem.
- `removeEldestEntry` được gọi sau mỗi lần thêm. Trả `true` thì phần tử cũ nhất bị loại.

Class này không thread-safe. Nếu mỗi phiên người dùng giữ một bản riêng và không có hai thread cùng dùng một bản thì không sao.

### 4.3 Bộ đếm lượt xem đa luồng

Đây là sự cố thứ ba ở mục 1.1. Phiên bản dưới đây đã dùng `ConcurrentHashMap` nhưng vẫn sai. Lý do: đọc và ghi là **hai bước tách rời**. Hai thread có thể cùng đọc được 41, rồi cùng ghi 42, và một lượt xem bị mất.

```java
Map<Sku, Long> views = new ConcurrentHashMap<>();
views.put(sku, views.getOrDefault(sku, 0L) + 1);      // check-then-act: mất cập nhật
```

Phiên bản đúng gộp hai bước thành một thao tác nguyên tử do chính map cung cấp. `merge` có nghĩa là: nếu key chưa có thì đặt giá trị `1`, nếu có rồi thì cộng thêm bằng `Long::sum`:

```java
views.merge(sku, 1L, Long::sum);                       // nguyên tử cho từng key
```

Cách trên đã đúng. Nhưng nếu vài sản phẩm "hot" nhận hàng nghìn lượt mỗi giây, nhiều thread sẽ tranh nhau khoá của cùng một bucket. Khi đó có thể dùng `LongAdder` làm value. `LongAdder` là bộ đếm chia thành nhiều ô, để các thread cộng vào những ô khác nhau:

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

`computeIfAbsent` chủ yếu tốn khoá ở lần đầu, khi cần tạo `LongAdder` cho sản phẩm. Các lần sau key đã có sẵn, việc tăng đếm diễn ra trong `LongAdder` với rất ít tranh chấp. Đổi lại, `sum()` gọi trong lúc đang có thread cộng thì chỉ cho con số gần đúng tại thời điểm đó, đủ tốt cho thống kê lượt xem.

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

`removeIf` lo phần duyệt và xoá một cách an toàn. Với `ArrayList`, nó còn dời các phần tử còn lại chỉ trong một lượt, nên nhanh hơn xoá từng phần tử.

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

Ước lượng ở mục 3.9 nên được kiểm chứng bằng số đo thật. Với một service đang chạy, lệnh dưới đây in bảng thống kê: mỗi class có bao nhiêu object và chiếm bao nhiêu byte trong heap.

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

Cách đọc kết quả minh hoạ này:

- Khoảng 14 triệu `HashMap$Node` đi cùng 14 triệu `Long` gợi ý có một hoặc vài map rất lớn dùng `Long`.
- `[Ljava.util.HashMap$Node;` là các mảng bucket (dấu `[` nghĩa là mảng).
- Ba dòng đầu cộng lại hơn 900 MB, tức phần cấu trúc, trong khi bản thân các object `Product` chỉ khoảng 40 MB.

Lưu ý lệnh này buộc JVM chạy một lần GC toàn bộ trước khi đếm (để chỉ đếm object còn sống), nên đừng chạy lặp lại trên service đang chịu tải cao.

Trong test hoặc khi thử nghiệm thiết kế, thư viện **JOL** (Java Object Layout của OpenJDK) đo chính xác một cấu trúc:

```java
Map<Long, Long> m = new HashMap<>();
for (long i = 0; i < 1_000_000; i++) m.put(i, i);
System.out.println(GraphLayout.parseInstance(m).toFootprint());   // liệt kê theo class và tổng byte
```

### 4.7 Cache có giới hạn dùng chung giữa các thread

`RecentlyViewed` ở mục 4.2 không thread-safe. Một cache sản phẩm dùng chung cho mọi request cần đủ bốn điều:

- giới hạn kích thước;
- tự hết hạn theo thời gian;
- an toàn khi nhiều thread cùng dùng;
- việc đọc không phải chờ một khoá chung.

Bọc `LinkedHashMap` bằng `Collections.synchronizedMap` thì an toàn, nhưng mọi lần đọc đều phải tranh một khoá duy nhất. Không thể bỏ khoá khi đọc, vì với access order, `get` cũng làm thay đổi cấu trúc bên trong. Thư viện **Caffeine** được làm ra cho đúng bài toán này:

```java
LoadingCache<Sku, Product> productCache = Caffeine.newBuilder()
        .maximumSize(100_000)                              // giới hạn số phần tử
        .expireAfterWrite(Duration.ofMinutes(5))           // dữ liệu không cũ quá 5 phút
        .recordStats()                                     // đếm hit/miss để theo dõi
        .build(sku -> productRepository.findBySku(sku));   // tải khi thiếu, một lần cho mỗi key

Product p = productCache.get(Sku.of("PHONE-X"));
```

Bốn điểm cần hiểu:

**1. Luôn đặt `maximumSize`.** Một map dùng làm cache mà không giới hạn chính là một kiểu rò rỉ bộ nhớ từ từ. Khi đầy, Caffeine chọn phần tử để loại bằng thuật toán Window TinyLFU. Thuật toán này xét cả việc phần tử được dùng **thường xuyên** tới đâu, không chỉ xét phần tử nào **vừa được dùng** như LRU.

**2. Mỗi key được tải một lần.** Khi nhiều thread cùng hỏi một key chưa có, hàm tải chỉ chạy một lần, giống `computeIfAbsent` ở mục 3.5. Nhờ vậy tránh được cảnh 100 request cùng truy vấn database cho một sản phẩm vừa hết hạn.

**3. Hàm tải chậm vẫn có giá.** Các thread hỏi **cùng key** phải chờ hàm tải chạy xong. Nó không khoá toàn bộ cache, nhưng truy vấn chậm sẽ làm chậm các request đang cần key đó.

**4. Dùng cùng Spring.** Với `spring-boot-starter-cache` và Caffeine, bạn dùng được `@Cacheable("products")`, cấu hình bằng `spring.cache.caffeine.spec=maximumSize=100000,expireAfterWrite=5m`.

Theo dõi `productCache.stats().hitRate()` (hoặc metric `cache.gets` qua Micrometer): tỉ lệ hit thấp nghĩa là kích thước quá nhỏ so với tập dữ liệu nóng, hoặc thời gian hết hạn quá ngắn.

### 4.8 Top 10 sản phẩm bán chạy bằng heap kích thước cố định

Một job thống kê duyệt 5 triệu dòng doanh thu (đã gộp theo sản phẩm) để tìm 10 sản phẩm doanh thu cao nhất. Nếu sắp xếp cả 5 triệu phần tử, bạn phải giữ tất cả trong bộ nhớ và tốn O(n log n). Cách tốt hơn là giữ một **min-heap** chỉ 10 phần tử, tức một `PriorityQueue` có phần tử nhỏ nhất nằm ở gốc. Chi phí khi đó là O(n log 10):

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

- **Triệu chứng:** số liệu bị thiếu, entry biến mất; với Java 7 còn có thể CPU 100% vì vòng lặp vô hạn.
- **Nguyên nhân:** `HashMap` không tự đồng bộ (mục 3.4).
- **Cách phát hiện:** tìm các field kiểu `Map` trong bean singleton của Spring (service, controller) bị nhiều thread sửa, mà không phải `ConcurrentHashMap` và cũng không được bảo vệ bằng khoá.
- **Cách sửa:** dùng `ConcurrentHashMap`. Nếu dữ liệu chỉ cần tạo một lần rồi đọc, dùng bản bất biến, ví dụ `Map.copyOf`.

### 5.2 Check-then-act trên `ConcurrentHashMap`

- **Triệu chứng:** giống mục 1.1: đã dùng map thread-safe mà vẫn mất cập nhật, hoặc một thứ bị khởi tạo hai lần.
- **Nguyên nhân:** **check-then-act** nghĩa là "kiểm tra rồi mới hành động". Riêng từng lời gọi `get`, `put`, `containsKey` là nguyên tử, nhưng **cả chuỗi** nhiều lời gọi thì không, thread khác có thể chen vào giữa.
- **Cách phát hiện:** tìm trong code những chỗ gọi `containsKey` hoặc `get` rồi gọi `put` trên cùng một map.
- **Cách sửa:** dùng một method làm trọn chuỗi đó: `merge`, `compute`, `computeIfAbsent`, `putIfAbsent`.

:::pitfall Sửa map bên trong computeIfAbsent
Hàm truyền vào `computeIfAbsent` của `ConcurrentHashMap` không được sửa **chính map đó**, ví dụ khi tính cache theo kiểu đệ quy. Java 8 có thể treo; Java 9+ thường ném `IllegalStateException: Recursive update`.

Hàm này cũng nên chạy thật ngắn, vì nó chạy trong lúc đang giữ khoá của bucket.
:::

### 5.3 Collection không sửa được

- **Triệu chứng:** `UnsupportedOperationException` khi gọi `add`; `NullPointerException` khi gọi `contains(null)`.
- **Nguyên nhân:** có nhiều loại danh sách trông giống `ArrayList` nhưng hành vi khác:

| Cách tạo | `set` | `add`, `remove` | Chấp nhận `null` |
|---|---|---|---|
| `List.of(...)`, `Map.of(...)` (Java 9+) | Không | Không | Không |
| `stream.toList()` (Java 16+) | Không | Không | **Có** |
| `Arrays.asList(...)` | Được (ghi xuyên vào mảng gốc) | Không, vì kích thước cố định | Có |

- **Cách phát hiện:** xem danh sách được tạo ở đâu; stack trace có các class như `ImmutableCollections`.
- **Cách sửa:** nếu cần sửa, tạo bản sao bằng `new ArrayList<>(...)`. Với dữ liệu service trả ra, nên coi collection không sửa được là mặc định.

### 5.4 `hashCode` tệ

- **Triệu chứng:** một `HashMap` lớn chậm bất thường; profile cho thấy nhiều thời gian nằm trong `TreeNode.find` hoặc `equals`.
- **Nguyên nhân:** `hashCode` trả về một hằng số, hoặc chỉ có rất ít giá trị khác nhau (ví dụ chỉ tính từ mã danh mục). Nhiều key bị dồn vào vài bucket.
- **Cách phát hiện:** profile CPU; hoặc thử tính hash cho một tập key thật rồi đếm xem có bao nhiêu giá trị khác nhau.
- **Cách sửa:** dùng `record`, hoặc `Objects.hash` trên đủ các field dùng để phân biệt object.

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

Collection hiếm khi tự nó gây sự cố, nhưng thường là thứ chiếm nhiều bộ nhớ nhất trong **heap dump** (bản chụp toàn bộ heap). Tuỳ công cụ đang dùng, hãy để ý các dấu hiệu sau:

| Công cụ | Dấu hiệu | Thường có nghĩa là |
|---|---|---|
| Heap dump, mở bằng Eclipse MAT, mục "Dominator tree" | Một `HashMap` hoặc `ConcurrentHashMap` giữ hàng trăm MB | Cache không có giới hạn |
| Profile CPU | Nhiều thời gian trong `HashMap.resize` | Nên khởi tạo map đúng kích thước từ đầu |
| Profile CPU | Nhiều thời gian trong `equals`, `hashCode` | Key kém, hoặc `equals` quá nặng |
| Thread dump | Nhiều thread `BLOCKED` trong `ConcurrentHashMap.putVal` hoặc `computeIfAbsent` | Một key bị truy cập dồn dập, hoặc hàm bên trong `compute` chạy chậm |

Khi ước lượng bộ nhớ, nhớ rằng mỗi entry `HashMap` tốn khoảng 32 byte cho node khi bật nén con trỏ (tốn hơn khi không bật), chưa kể key và value (số liệu minh hoạ).

Khi cache cần giới hạn kích thước, tự hết hạn và có số liệu tỉ lệ hit, hãy thay cache tự viết bằng Caffeine.

## 8. Góc phỏng vấn

`HashMap` và `ConcurrentHashMap` là hai câu hỏi collection kinh điển nhất. Người phỏng vấn muốn nghe cơ chế theo từng bước và hiểu vì sao có từng con số.

:::interview "HashMap hoạt động thế nào trong Java 8+?"
**Trả lời theo đúng thứ tự của `put`:**

1. Trộn hash: `h ^ (h >>> 16)`.
2. Chọn bucket: `(n - 1) & hash`.
3. So `hash` rồi `equals`; trùng thì ghi đè, không thì nối vào cuối.
4. Chuyển thành cây khi bucket vượt 8 node **và** capacity từ 64 trở lên; trở lại danh sách khi resize tách cây còn từ 6 node trở xuống.
5. Resize gấp đôi khi số phần tử vượt capacity × 0,75; mỗi entry ở lại chỗ cũ hoặc dời thêm `oldCap` ô.

**Kết thúc bằng:** `HashMap` không thread-safe; khi chia sẻ giữa các thread thì dùng `ConcurrentHashMap`.

**Câu trả lời bị trừ điểm:** quên điều kiện capacity từ 64 trở lên, hoặc nói `HashMap` luôn là O(1).
:::

:::interview "ConcurrentHashMap khác Hashtable thế nào?"
**Khác biệt chính:**

- `Hashtable` khoá **cả map** cho mọi thao tác.
- `ConcurrentHashMap` (Java 8+) đọc không khoá; ghi vào bucket rỗng bằng CAS, ghi vào bucket đã có node thì `synchronized` trên node đầu; nhiều thread cùng giúp resize.

**Giải thích thêm về `null`:** không cho `null`, để `get` trả `null` chỉ có một nghĩa.

**Điểm cộng:** chỉ ra bẫy check-then-act và cách dùng `merge`, `compute`; nhắc rằng Java 7 dùng Segment.
:::

## Key takeaways

- `ArrayList` là mặc định cho List; `LinkedList` hiếm khi đúng, `get(i)` của nó là O(n).
- `HashMap`: bucket = `(n-1) & hash`, resize khi vượt 0,75 capacity, treeify khi bucket vượt 8 node và capacity ≥ 64.
- Khởi tạo map đúng kích thước bằng `HashMap.newHashMap(n)` (Java 19+); tham số constructor là capacity.
- `ConcurrentHashMap` đọc không khoá, ghi khoá theo bucket; không cho `null`.
- Map thread-safe vẫn sai nếu check-then-act; dùng `merge`, `compute`, `computeIfAbsent`.
- Xoá khi duyệt bằng `removeIf` hoặc iterator, không sửa collection trong for-each.
