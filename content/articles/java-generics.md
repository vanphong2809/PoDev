---
id: art-java-generics
slug: java-generics
title: "Generics trong Java: type erasure, wildcard và quy tắc PECS"
summary: "Generics giải quyết vấn đề gì, compiler kiểm tra rồi xoá kiểu (type erasure) ra sao, vì sao List<Dog> không phải List<Animal>, và dùng ? extends / ? super theo quy tắc PECS."
topic: java
subtopic: "Java Core"
level: intermediate
readTimeMin: 26
tags: [generics, type-erasure, wildcard, pecs, raw-type, bounded-type]
updatedAt: 2026-11-27
relatedQuestions: [q-java-30]
relatedArticles: [java-oop-fundamentals, java-collections-internals]
---

Mỗi lần viết `List<Order>` hay `Map<Sku, Product>`, bạn đang dùng generics. Phần lớn thời gian mọi thứ chạy êm, cho tới khi gặp một lỗi khó hiểu: không thêm được phần tử vào `List<? extends Product>`, Jackson trả về `LinkedHashMap` thay vì DTO, hoặc hai method chỉ khác tham số generic lại không biên dịch được. Bài này giải thích vì sao các lỗi đó xảy ra. Generics cũng là nền của Collections Framework và rất nhiều API của Spring.

## 1. Tổng quan: generics là gì và tại sao cần

Mục này trả lời: trước khi có generics, code gặp vấn đề gì, generics giải quyết nó ra sao, và giới hạn của nó nằm ở đâu.

### 1.1 Vấn đề cần giải quyết

Module báo cáo cũ của **ShopNow** viết từ thời chưa có generics (trước Java 5), dùng `List` không kiểu:

- Một hàm trả `List` chứa `Order`, nhưng một chỗ khác vô tình thêm `String` (mã đơn) vào cùng list. Mọi thứ biên dịch được; ba ngày sau, job báo cáo chết với `ClassCastException` ở một dòng cách xa chỗ gây lỗi.
- Mọi chỗ lấy phần tử đều phải ép kiểu `(Order) list.get(i)`, dài và dễ sai.

Khi chuyển sang generics, đội gặp loạt câu hỏi mới: vì sao `sumPrices(List<Product>)` không nhận được `List<DiscountedProduct>`, vì sao không thêm được gì vào `List<? extends Product>`, và vì sao Jackson đọc `List<OrderDto>` ra một danh sách `LinkedHashMap`.

### 1.2 Generics là gì

**Generics** (Java 5+) cho phép class, interface và method nhận **tham số kiểu** (type parameter). Giống như method nhận tham số là giá trị, một class generic nhận tham số là **một kiểu**.

Ví dụ, `List<E>` được viết một lần với kiểu để trống là `E`. Khi dùng, bạn điền kiểu cụ thể vào, như `List<Order>`.

Nhờ đó, **compiler** biết list này chứa gì và kiểm tra mọi thao tác thêm, lấy. Nếu bạn thêm sai kiểu, lỗi xuất hiện **ngay lúc biên dịch**, thay vì thành `ClassCastException` lúc chạy.

**Một hình ảnh để dễ nhớ:** một thùng hàng trong kho dán nhãn "chỉ chứa điện thoại". Người gác cửa kho (compiler) kiểm tra mọi món đưa vào theo nhãn. Vì vậy khi lấy ra, không ai phải mở kiểm tra lại.

Phép so sánh này sai ở một điểm rất quan trọng. Trong Java, **nhãn bị bóc đi sau khi qua cửa**: lúc chương trình chạy, thùng chỉ còn là "thùng đựng đồ". Việc xoá nhãn này gọi là **type erasure** (mục 3.1).

```text
 Lúc biên dịch:  List<Order>  -> compiler kiểm tra add/get đúng kiểu
                      |
                 type erasure
                      v
 Lúc chạy:       List          -> chỉ còn List chứa Object + các phép ép kiểu tự sinh
```

### 1.3 Dùng để làm gì

- **Collection an toàn về kiểu:** `List<Order>`, `Map<Sku, Product>`.
- **Một class dùng cho nhiều kiểu:** `Page<T>`, `ApiResponse<T>`, `Result<T, E>`. Chữ `T`, `E` là tên của tham số kiểu.
- **Một method dùng cho nhiều kiểu**, ví dụ `<T> Optional<T> firstOf(List<T> list)` lấy phần tử đầu của list bất kỳ.
- **API linh hoạt mà vẫn an toàn:** dùng **wildcard** (dấu `?`) để viết method nhận "list của bất kỳ loại sản phẩm nào".

### 1.4 Vì sao chọn generics (và khi nào không)

| Cách | Ưu điểm | Nhược điểm |
|---|---|---|
| Dùng `Object` và ép kiểu | Linh hoạt | Lỗi kiểu chỉ lộ ra lúc chạy, code đầy ép kiểu |
| Viết class riêng cho từng kiểu (`OrderList`, `ProductList`) | An toàn kiểu | Lặp code |
| **Generics** | An toàn kiểu lúc biên dịch, không lặp code | Có giới hạn do type erasure, cú pháp wildcard khó |

**Khi nào không cần generics:**

- Class chỉ phục vụ đúng một kiểu dữ liệu và không có kế hoạch dùng lại.
- Tham số kiểu không mang ý nghĩa gì (method nhận `<T>` nhưng chỉ dùng như `Object`): bỏ đi cho đơn giản.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (kế thừa, đa hình).

- **Mục 2**: thuật ngữ (type parameter, wildcard, invariance, erasure...).
- **Mục 3**: type erasure làm gì; vì sao generics bất biến (invariant); wildcard và PECS.
- **Mục 4**: class `Page<T>`, method generic, PECS và Jackson trong ShopNow.
- **Mục 5–6**: bẫy do erasure và raw type; chọn wildcard hay type parameter.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được type erasure và hệ quả của nó, viết được method dùng `? extends`/`? super` đúng quy tắc PECS, và sửa được lỗi deserialize generic.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong phần cơ chế. Bạn chưa cần hiểu hết ngay; mục 3 giải thích lại từng khái niệm bằng ví dụ.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Type parameter** | Tên đại diện cho một kiểu, khai báo ở class hoặc method | `E` trong `List<E>` |
| **Type argument** | Kiểu cụ thể được điền vào khi dùng | `Order` trong `List<Order>` |
| **Generic method** | Method có tham số kiểu riêng của nó | `<T> T first(List<T> list)` |
| **Bounded type** | Tham số kiểu bị giới hạn trong một nhóm kiểu | `<T extends Comparable<T>>` |
| **Wildcard** | Dấu `?`, nghĩa là "một kiểu nào đó chưa xác định" | `List<?>`, `List<? extends Product>` |
| **Invariance** (bất biến về kiểu) | `A` là con của `B` nhưng `List<A>` **không** là con của `List<B>` | `List<Dog>` không phải `List<Animal>` |
| **Type erasure** | Compiler xoá tham số kiểu sau khi đã kiểm tra xong | `List<Order>` thành `List` trong bytecode |
| **Raw type** | Dùng class generic mà bỏ trống tham số kiểu | `List list = new ArrayList();` |
| **Reifiable type** | Kiểu vẫn còn đầy đủ thông tin lúc chạy | `String`, `List<?>`, `int[]` |
| **PECS** | Quy tắc chọn wildcard: Producer `extends`, Consumer `super` | `copy(List<? super T> dst, List<? extends T> src)` |

**Mô hình tư duy:** generics là **lời cam kết với compiler**, không phải thông tin dùng được lúc chạy. Các quy tắc khó hiểu của generics đều đến từ hai sự thật sau:

1. Compiler phải bảo đảm an toàn kiểu **chỉ bằng** những gì biết được lúc biên dịch.
2. Khi chương trình chạy, phần lớn thông tin đó đã bị xoá.

Vì sự thật thứ nhất mà bạn không thêm được vào `List<? extends X>`. Vì sự thật thứ hai mà bạn không viết được `new T()` hay `instanceof List<String>`.

## 3. Cơ chế hoạt động

Mục này giải thích ba cơ chế: type erasure, tính bất biến, và wildcard.

### 3.1 Type erasure

Xét hai dòng code: `List<Order> orders = new ArrayList<>();` rồi `Order o = orders.get(0);`. Khi biên dịch, compiler làm bốn việc:

1. **Kiểm tra kiểu:** `orders.add(...)` chỉ nhận `Order`, và `get` trả về `Order`.
2. **Xoá tham số kiểu:** `List<Order>` thành `List`. Bên trong `ArrayList`, `E` trở thành `Object`. Nếu tham số kiểu có giới hạn, nó trở thành kiểu giới hạn đó, ví dụ `<T extends Product>` thành `Product`.
3. **Chèn phép ép kiểu** ở chỗ lấy dữ liệu ra: `Order o = (Order) orders.get(0);`. Bạn không thấy dòng này, nhưng nó có trong bytecode.
4. Nếu cần, **sinh thêm bridge method** để việc override vẫn đúng sau khi đã xoá kiểu (giải thích ở dưới).

Lý do Java chọn cách này là **tương thích ngược**: code mới dùng generics vẫn chạy cùng được với code và thư viện viết trước Java 5.

#### Những việc không làm được do erasure

| Không làm được | Lý do |
|---|---|
| `new T()` | Lúc chạy không biết `T` là kiểu gì |
| `new T[10]`, `new List<String>[10]` | Mảng cần biết chính xác kiểu phần tử lúc chạy |
| `obj instanceof List<String>` | Lúc chạy chỉ còn `List` |
| Khai báo cả `f(List<String>)` và `f(List<Integer>)` | Sau khi xoá, cả hai thành `f(List)`, trùng chữ ký |
| `static T field` | Field `static` chỉ có một bản cho cả class, không thể mỗi `T` một kiểu |
| `catch (MyException<T> e)` | Class exception không được phép là generic |

Erasure cũng là lý do của lỗi Jackson ở mục 1.1. Nếu bạn chỉ đưa cho Jackson `List.class`, nó không có cách nào biết phần tử phải là `OrderDto`. Nó dùng kiểu mặc định cho một object JSON, tức `LinkedHashMap`.

#### Bridge method

Xét một class dùng để sắp xếp đơn hàng theo tổng tiền:

```java
class OrderTotalComparator implements Comparator<Order> {
    public int compare(Order a, Order b) { return Long.compare(a.totalVnd(), b.totalVnd()); }
}
```

Vấn đề nằm ở chỗ sau khi xoá kiểu:

- Interface `Comparator` yêu cầu method `compare(Object, Object)`.
- Class của bạn chỉ có `compare(Order, Order)`.

Hai chữ ký khác nhau, nên ở mức bytecode class coi như chưa implement interface. Compiler giải quyết bằng cách tự sinh thêm một method làm cầu nối (đã rút gọn):

```java
public int compare(Object a, Object b) {          // bridge method, đánh dấu synthetic
    return compare((Order) a, (Order) b);          // ép kiểu rồi gọi bản thật
}
```

Biết về bridge method giúp bạn hiểu hai hiện tượng:

- Stack trace đôi khi có hai dòng `compare` liền nhau cho cùng một lời gọi.
- Nếu một object không phải `Order` lọt vào comparator qua raw type, bạn nhận `ClassCastException` tại phép ép kiểu do compiler sinh, không phải ở dòng code bạn viết.

#### Thông tin generic nào còn lại lúc chạy

Nói "mọi thông tin generic bị xoá" là chưa chính xác. Cần phân biệt hai loại:

- **Object** đang chạy và **biến cục bộ** không còn thông tin generic.
- **Khai báo** được ghi trong class file (ở thuộc tính `Signature`) thì vẫn còn: kiểu cha của class, kiểu của field, kiểu tham số và kiểu trả về của method.

Reflection đọc được loại thứ hai bằng `getGenericSuperclass()`, `getGenericType()`, `getGenericReturnType()`. Ví dụ:

| Trường hợp | Lúc chạy có biết `OrderDto` không |
|---|---|
| `new ArrayList<OrderDto>()` | Không |
| `class OrderList extends ArrayList<OrderDto> {}` | Có, vì kiểu cha được ghi trong class file. `TypeReference` của Jackson (mục 4.4) dựa đúng vào điều này |
| Field `private List<OrderLine> lines;` | Có. Hibernate và Jackson đọc nó để biết kiểu phần tử |

#### Raw type và heap pollution

**Raw type** là dùng `List` mà không ghi tham số kiểu. Java vẫn cho phép để tương thích với code cũ, nhưng khi đó việc kiểm tra kiểu bị bỏ qua, compiler chỉ hiện cảnh báo `unchecked`.

Qua một tham chiếu raw, người ta có thể nhét một `String` vào một `List<Order>`. Lỗi không xảy ra lúc nhét vào, mà ở chỗ lấy ra, có thể cách rất xa. Tình trạng một biến generic đang chứa object sai kiểu gọi là **heap pollution** ("làm bẩn heap"). Vì vậy cảnh báo `unchecked` đáng được đọc kỹ, không nên tắt hàng loạt bằng `@SuppressWarnings`.

### 3.2 Vì sao generics bất biến

`DiscountedProduct` là class con của `Product`. Tuy vậy, `List<DiscountedProduct>` **không** phải kiểu con của `List<Product>`. Đây gọi là tính bất biến về kiểu (invariance).

Để hiểu vì sao, hãy giả sử Java cho phép. Khi đó đoạn code sau sẽ biên dịch được:

```text
List<DiscountedProduct> sale = new ArrayList<>();
List<Product> all = sale;          // giả sử được phép
all.add(new GiftCard());           // GiftCard cũng là Product -> hợp lệ với List<Product>
DiscountedProduct d = sale.get(0); // nhưng phần tử thật là GiftCard -> ClassCastException
```

Chuỗi sự việc là:

1. `sale` và `all` cùng trỏ tới **một** list.
2. Qua `all`, ta thêm được một `GiftCard`, vì `all` tưởng đây là list chứa mọi loại `Product`.
3. Qua `sale`, ta lấy ra và tưởng đó là `DiscountedProduct`. Lỗi xảy ra.

Compiler chặn ngay dòng thứ hai để chuỗi này không thể bắt đầu.

#### Mảng thì làm ngược lại

`DiscountedProduct[]` **là** kiểu con của `Product[]` (mảng có tính **covariant**, hiệp biến). Vì cho phép như vậy, lỗi tương tự chỉ bị phát hiện **lúc chạy**, dưới dạng `ArrayStoreException`. Generics chọn cách an toàn hơn là chặn ngay lúc biên dịch.

#### Khi mảng gặp generics: varargs

Sự khác nhau này gây rắc rối với **varargs generic**, ví dụ `static <T> List<T> listOf(T... items)`. Tham số `T...` thực chất là một mảng `T[]`, mà mảng của kiểu generic không thể được tạo một cách an toàn (mục 3.1). Compiler vẫn cho viết, nhưng cảnh báo có khả năng heap pollution.

Method được coi là an toàn khi nó chỉ **đọc** mảng đó, không ghi thêm vào và không để mảng lọt ra ngoài. Khi đó bạn đánh dấu `@SafeVarargs` để người gọi không còn thấy cảnh báo. Trong JDK, `List.of(E...)` và `Arrays.asList(T...)` được đánh dấu như vậy.

### 3.3 Wildcard và PECS

Vì generics bất biến, method khai báo nhận `List<Product>` sẽ không nhận `List<DiscountedProduct>`. **Wildcard** `?` giải quyết việc này. Có ba dạng.

#### `List<? extends Product>`

Nghĩa là: list của **một kiểu nào đó**, là `Product` hoặc con của `Product`.

- **Đọc ra** chắc chắn được một `Product`.
- **Không thêm được** gì (trừ `null`). Compiler không biết kiểu chính xác là gì. List có thể đang là `List<GiftCard>`, khi đó thêm một `DiscountedProduct` là sai.

#### `List<? super Product>`

Nghĩa là: list của **một kiểu nào đó**, là `Product` hoặc cha của `Product` (ví dụ `Object`).

- **Thêm được** `Product` và các class con. Dù list thật là `List<Product>` hay `List<Object>`, nó đều chứa được chúng.
- **Đọc ra** chỉ chắc chắn là `Object`.

#### `List<?>`

Nghĩa là: list của một kiểu hoàn toàn chưa biết. Chỉ đọc ra được `Object`, và không thêm được gì (trừ `null`).

Tóm tắt:

```text
                 đọc ra được         thêm vào được
 List<Product>   Product             Product (và con)
 ? extends P     Product             không (trừ null)
 ? super P       Object              Product (và con)
 ?               Object              không (trừ null)
```

"Không thêm được" không có nghĩa list là bất biến: bạn vẫn gọi được `remove` hay `clear`.

#### Quy tắc PECS

**PECS** là viết tắt của Producer Extends, Consumer Super. Hãy nhìn tham số **từ phía method**:

| Tham số đóng vai trò | Method làm gì với nó | Khai báo |
|---|---|---|
| **Producer** (nơi cung cấp dữ liệu) | Đọc từ nó | `? extends T` |
| **Consumer** (nơi nhận dữ liệu) | Ghi vào nó | `? super T` |
| Cả hai | Vừa đọc vừa ghi | Đúng `T`, không dùng wildcard |

Ví dụ trong JDK là `Collections.copy(List<? super T> dest, List<? extends T> src)`. `src` cung cấp phần tử nên dùng `extends`; `dest` nhận phần tử nên dùng `super`.

#### Vì sao đổi chỗ phần tử trong `List<?>` cũng không được

Method sau không biên dịch, dù nó chỉ đổi chỗ hai phần tử đã có sẵn trong list:

```java
static void swapFirstTwo(List<?> list) {
    Object first = list.get(0);
    list.set(0, list.get(1));        // lỗi: không biết kiểu phần tử, set(Object) không được phép
    list.set(1, first);
}
```

Lý do: compiler đặt cho dấu `?` một kiểu tạm không có tên (gọi là **capture**). Phần tử lấy ra bằng `get` được cất vào biến kiểu `Object`, và compiler không còn chứng minh được nó thuộc đúng kiểu tạm đó để ghi trở lại.

Cách giải quyết là thêm một method phụ có tham số kiểu. Khi đó kiểu tạm có được một cái tên là `E`:

```java
static void swapFirstTwo(List<?> list) { swapHelper(list); }

private static <E> void swapHelper(List<E> list) {   // ? được bắt thành E
    E first = list.get(0);
    list.set(0, list.get(1));
    list.set(1, first);
}
```

Bên ngoài, method công khai vẫn nhận `List<?>` nên dễ dùng. Bên trong, nhờ có tên `E`, compiler theo dõi được rằng phần tử lấy ra và ghi vào cùng một kiểu.

### 3.4 Suy luận kiểu

Phần lớn thời gian bạn không phải ghi tham số kiểu, vì compiler tự **suy luận** (type inference). Nó dựa vào những nguồn sau.

**1. Dựa vào đối số truyền vào.** Gọi `maxOf(orderTotals)` với `orderTotals` kiểu `List<Money>`, compiler suy ra `T` là `Money`.

**2. Dựa vào kiểu của nơi nhận kết quả** (gọi là target typing, được mở rộng nhiều từ Java 8). Trong `List<Order> empty = Collections.emptyList();` không có đối số nào, nên `T` được suy từ kiểu của biến `empty`. Lambda cũng nhờ cơ chế này mà biết kiểu tham số: với `Comparator<Order> c = (a, b) -> ...`, compiler hiểu `a` và `b` là `Order`.

**3. Dấu diamond `<>`** (Java 7). Trong `new HashMap<>()`, tham số kiểu được lấy từ nơi nhận. Từ Java 9, diamond dùng được cả cho class ẩn danh trong đa số trường hợp.

**4. `var`** (Java 10) đi theo chiều ngược lại: kiểu của biến được suy ra **từ biểu thức bên phải**. Hai dòng sau cho kết quả khác nhau:

| Dòng code | Kiểu của biến | Vì sao |
|---|---|---|
| `var orders = new ArrayList<Order>();` | `ArrayList<Order>` | Bên phải ghi rõ `Order` |
| `var list = new ArrayList<>();` | `ArrayList<Object>` | `var` không cho diamond thông tin gì để suy ra |

**Khi suy luận thất bại** hoặc cho ra kiểu quá rộng, thường gặp trong chuỗi stream dài hoặc biểu thức `? :`, bạn có hai cách: ghi rõ tham số kiểu ở chỗ gọi, như `Collections.<Order>emptyList()`; hoặc tách bước trung gian ra một biến có kiểu rõ ràng.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây lấy từ API của ShopNow.

### 4.1 Class generic: kết quả phân trang

API danh sách nào của ShopNow cũng trả về cùng một cấu trúc: các phần tử của trang hiện tại, số trang, cỡ trang và tổng số. Chỉ có kiểu phần tử là khác nhau. Một class generic phục vụ được mọi loại:

```java
public record Page<T>(List<T> items, int page, int size, long total) {
    public Page {
        items = List.copyOf(items);
    }

    public <R> Page<R> map(Function<? super T, ? extends R> mapper) {   // đổi kiểu phần tử
        return new Page<>(items.stream().<R>map(mapper).toList(), page, size, total);
    }
}

Page<Order> orders = orderRepository.findPage(0, 20);
Page<OrderDto> dtos = orders.map(OrderDto::from);          // compiler biết chắc kiểu OrderDto
```

Method `map` có tham số kiểu riêng là `R`, để biến một trang `T` thành một trang `R`. Kiểu `Function<? super T, ? extends R>` là PECS áp dụng cho một hàm:

- Hàm **nhận vào** phần tử, nên chấp nhận hàm nhận `T` hoặc kiểu cha của `T` (`? super T`).
- Hàm **trả ra** kết quả, nên chấp nhận hàm trả `R` hoặc kiểu con của `R` (`? extends R`).

### 4.2 Bounded type: tìm giá trị lớn nhất

Muốn tìm phần tử lớn nhất, các phần tử phải so sánh được với nhau. Ta nói điều đó với compiler bằng **bounded type**: `<T extends Comparable<? super T>>`. Đọc là: "`T` là kiểu so sánh được với chính nó, hoặc so sánh được theo cách do một class cha định nghĩa".

```java
public static <T extends Comparable<? super T>> Optional<T> maxOf(Collection<? extends T> items) {
    T best = null;
    for (T item : items) {
        if (best == null || item.compareTo(best) > 0) best = item;
    }
    return Optional.ofNullable(best);
}

Optional<Money> highest = maxOf(orderTotals);   // Money implements Comparable<Money>
```

Vì sao cần `? super T` mà không viết gọn là `Comparable<T>`? Giả sử `DiscountedProduct` kế thừa `compareTo` từ `Product`, mà `Product` implement `Comparable<Product>`. Khi đó `DiscountedProduct` **không** phải `Comparable<DiscountedProduct>`. Nhờ `? super T`, nó vẫn được chấp nhận.

### 4.3 PECS trong service: tính tổng và thêm sản phẩm mặc định

Đây là lời giải cho câu hỏi "vì sao `sumPrices` không nhận được `List<DiscountedProduct>`" ở mục 1.1. Phiên bản đầu khai báo quá chặt:

```java
long sumPrices(List<Product> products) { ... }       // sumPrices(saleItems) không biên dịch
```

Áp dụng PECS: trước hết xác định method **đọc** hay **ghi** vào list, rồi chọn wildcard tương ứng:

```java
long sumPrices(List<? extends Product> products) {    // producer: chỉ đọc
    long sum = 0;
    for (Product p : products) sum += p.priceVnd();
    return sum;
}

void addGiftItems(List<? super GiftItem> cart) {      // consumer: chỉ ghi
    cart.add(new GiftItem("SKU-GIFT-01"));
}

sumPrices(saleItems);         // List<DiscountedProduct>: OK
addGiftItems(cartLines);      // List<CartLine> với GiftItem extends CartLine: OK
```

- `sumPrices` chỉ đọc giá, nên list là producer. Nhờ `? extends Product`, nó nhận được list của mọi loại sản phẩm.
- `addGiftItems` chỉ thêm quà, nên list là consumer. Nhờ `? super GiftItem`, nó nhận được mọi list đủ chỗ chứa một `GiftItem`.

### 4.4 Deserialize generic với Jackson

**Deserialize** là chuyển dữ liệu (ở đây là JSON) thành object Java. Phiên bản lỗi chỉ cho Jackson biết "đây là một `List`":

```java
List<OrderDto> orders = mapper.readValue(json, List.class);   // phần tử thật là LinkedHashMap
OrderDto first = orders.get(0);                              // ClassCastException
```

Dòng đầu vẫn biên dịch được (chỉ có cảnh báo `unchecked`). Lỗi xảy ra ở dòng thứ hai, khi phép ép kiểu do compiler chèn gặp một `LinkedHashMap`.

Phiên bản đúng tạo một class con ẩn danh của `TypeReference`. Cặp `{}` ở cuối chính là chỗ tạo ra class con đó:

```java
List<OrderDto> orders = mapper.readValue(json, new TypeReference<List<OrderDto>>() {});

// Spring RestClient / RestTemplate dùng cùng kỹ thuật:
List<OrderDto> list = restClient.get().uri("/orders").retrieve()
        .body(new ParameterizedTypeReference<List<OrderDto>>() {});
```

Cách này hoạt động nhờ điều nói ở mục 3.1: thông tin generic trong **khai báo** class vẫn còn trong class file. Class ẩn danh có khai báo là `extends TypeReference<List<OrderDto>>`, nên Jackson dùng reflection đọc ra được đầy đủ `List<OrderDto>`.

### 4.5 Container an toàn kiểu với `Class<T>` làm khoá

ShopNow cần một nơi lưu cấu hình, mỗi loại cấu hình (`ShippingConfig`, `PaymentConfig`, `PromotionConfig`) một object. Nếu dùng `Map<String, Object>`, mọi nơi đọc đều phải tự ép kiểu và phải đoán đúng kiểu. Cách tốt hơn là dùng chính object `Class<T>` làm khoá. Khi đó khoá cho compiler biết kiểu của giá trị tương ứng:

```java
public final class ConfigRegistry {
    private final Map<Class<?>, Object> configs = new ConcurrentHashMap<>();

    public <T> void put(Class<T> type, T value) {
        configs.put(type, Objects.requireNonNull(type.cast(value)));   // kiểm tra cả lúc chạy
    }

    public <T> T get(Class<T> type) {
        Object value = configs.get(type);
        if (value == null) throw new IllegalStateException("Thiếu cấu hình " + type.getSimpleName());
        return type.cast(value);                                         // không cần ép kiểu ở nơi gọi
    }
}

registry.put(ShippingConfig.class, new ShippingConfig(30_000));
ShippingConfig shipping = registry.get(ShippingConfig.class);           // đúng kiểu, không cảnh báo
```

Các điểm quyết định:

1. **`type.cast(value)`** thay cho `(T) value`: ép kiểu generic `(T)` bị xoá lúc chạy nên không kiểm tra gì (chỉ cảnh báo `unchecked`), còn `Class.cast` kiểm tra thật và ném `ClassCastException` ngay tại chỗ sai.
2. **`put` cũng gọi `cast`**: chặn trường hợp ai đó gọi qua raw type và đưa object sai kiểu vào (heap pollution, mục 3.1).
3. **Giới hạn của `Class<T>`**: không biểu diễn được kiểu generic. Không có `List<OrderDto>.class`; muốn làm khoá cho kiểu đó phải dùng kỹ thuật "type token" như `TypeReference` (mục 4.4) hoặc `ResolvableType` của Spring.

### 4.6 Spring dùng generic để chọn bean

Spring cũng đọc thông tin generic trong khai báo (mục 3.1) để chọn đúng **bean** (object do Spring quản lý) khi inject. ShopNow có nhiều handler, mỗi handler xử lý một loại sự kiện nghiệp vụ:

```java
public interface DomainEventHandler<E extends DomainEvent> {
    void handle(E event);
}

@Component
class ReserveStockOnOrderPlaced implements DomainEventHandler<OrderPlaced> { ... }

@Component
class SendEmailOnOrderPlaced implements DomainEventHandler<OrderPlaced> { ... }

@Component
class RefundOnOrderCancelled implements DomainEventHandler<OrderCancelled> { ... }

@Service
class OrderPlacedDispatcher {
    private final List<DomainEventHandler<OrderPlaced>> handlers;   // chỉ nhận 2 handler của OrderPlaced

    OrderPlacedDispatcher(List<DomainEventHandler<OrderPlaced>> handlers) {
        this.handlers = handlers;
    }

    void dispatch(OrderPlaced event) {
        handlers.forEach(h -> h.handle(event));
    }
}
```

Spring so hai thứ với nhau: phần `implements DomainEventHandler<OrderPlaced>` ghi trong class của từng bean, và kiểu tham số của constructor. Vì vậy `RefundOnOrderCancelled`, vốn xử lý `OrderCancelled`, không được đưa vào danh sách.

Cơ chế này chỉ hoạt động khi Spring **tìm được** kiểu generic từ khai báo. Với bean tạo bằng lambda, hoặc method `@Bean` khai báo trả về raw type `DomainEventHandler`, thông tin đó có thể bị mất. Cách khắc phục là khai báo đầy đủ kiểu trả về `DomainEventHandler<OrderPlaced>` trên method `@Bean`.

Kiểm chứng bằng một test `@SpringBootTest` nhỏ: inject `OrderPlacedDispatcher`, đọc danh sách handler qua một method chỉ dùng cho test, và khẳng định nó có đúng hai phần tử với đúng hai class mong đợi.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều xuất phát từ type erasure hoặc từ việc bỏ qua cảnh báo của compiler.

### 5.1 Raw type

- **Triệu chứng:** `ClassCastException` khi lấy phần tử ra, ở một chỗ cách xa nơi thêm sai.
- **Nguyên nhân:** viết `List` thay vì `List<Order>`, nên việc kiểm tra kiểu bị bỏ qua. Compiler chỉ cảnh báo "unchecked".
- **Cách phát hiện:** bật `-Xlint:unchecked,rawtypes`, và cấu hình CI coi cảnh báo là lỗi.
- **Cách sửa:** luôn ghi tham số kiểu. Khi thật sự không biết kiểu, dùng `List<?>`.

### 5.2 Overload bị trùng sau erasure

- **Triệu chứng:** lỗi biên dịch có nội dung "name clash: ... have the same erasure".
- **Nguyên nhân:** hai method `void export(List<Order> o)` và `void export(List<Product> p)` sau khi xoá kiểu đều thành `export(List)`.
- **Cách phát hiện:** compiler báo lỗi ngay, không cần tìm.
- **Cách sửa:** đặt hai tên khác nhau, ví dụ `exportOrders` và `exportProducts`.

### 5.3 Varargs generic và heap pollution

- **Triệu chứng:** compiler cảnh báo "possible heap pollution"; đôi khi gặp `ClassCastException` khó hiểu.
- **Nguyên nhân:** trong `static <T> List<T> listOf(T... items)`, mảng `items` lúc chạy không giữ được đúng kiểu `T` (nhìn từ method generic, nó thường chỉ là `Object[]`). Nếu method ghi vào mảng này, hoặc để nó lọt ra ngoài, an toàn kiểu bị phá vỡ.
- **Cách phát hiện:** đọc mọi cảnh báo liên quan tới varargs generic.
- **Cách sửa:** chỉ đọc từ mảng varargs. Khi đã chắc method an toàn thì đánh dấu `@SafeVarargs`.

### 5.4 Cần tạo instance của `T`

- **Triệu chứng:** bạn muốn viết `new T()` trong một class generic, nhưng không biên dịch được.
- **Nguyên nhân:** lúc chạy, Java không biết `T` là kiểu gì.
- **Cách phát hiện:** compiler báo lỗi ngay.
- **Cách sửa:** để nơi gọi truyền vào cách tạo object. Có hai lựa chọn: truyền một `Supplier<T>`, ví dụ `Order::new` (nên dùng, vì compiler kiểm tra được); hoặc truyền `Class<T>` rồi gọi `type.getDeclaredConstructor().newInstance()` (dùng reflection, lỗi chỉ lộ ra lúc chạy).

:::pitfall Bỏ qua cảnh báo unchecked
Cảnh báo "unchecked cast" nghĩa là tại chỗ đó compiler không còn bảo đảm an toàn kiểu cho bạn. Đặt `@SuppressWarnings("unchecked")` lên cả class để "cho sạch cảnh báo" sẽ che mất cả những chỗ lỗi thật.

Nếu bắt buộc phải tắt, hãy tắt ở phạm vi nhỏ nhất có thể (một biến), và ghi chú vì sao chỗ đó an toàn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

### 6.1 Dùng wildcard hay type parameter

Khi viết chữ ký method, hãy xét tham số kiểu có cần **liên kết** nhiều chỗ với nhau không:

| Tình huống | Nên dùng | Ví dụ |
|---|---|---|
| Kiểu chỉ xuất hiện một lần, method chỉ đọc | `? extends T` hoặc `?` | `long sumPrices(List<? extends Product>)` |
| Method chỉ ghi vào tham số | `? super T` | `void addGiftItems(List<? super GiftItem>)` |
| Cần nói rằng nhiều tham số, hoặc kiểu trả về, dùng cùng một kiểu | Type parameter | `<T> void swap(List<T> a, List<T> b)` |
| Vừa đọc vừa ghi cùng một list | Đúng `List<T>` | `<T> void reverseInPlace(List<T>)` |

### 6.2 So với generics của C#

So sánh này cho thấy Java đã đánh đổi điều gì khi chọn erasure. C# giữ thông tin kiểu lúc chạy, gọi là **reified generics**.

| | Java (erasure) | C# (reified) |
|---|---|---|
| Thông tin kiểu lúc chạy | Bị xoá (trừ khai báo) | Còn đầy đủ |
| `new T()`, kiểm tra "có phải list chuỗi không" | Không làm được | Làm được (`new T()` cần ràng buộc `new()`) |
| Tương thích với code cũ | Giữ được, dùng chung class collection | Phải thêm bộ collection generic mới |
| List chứa kiểu nguyên thuỷ | Không có `List<int>`, phải dùng `List<Integer>` | Có `List<int>` |

Java chấp nhận hạn chế lúc chạy để đổi lấy việc code viết trước Java 5 vẫn dùng được cùng code mới.

## 7. Góc phỏng vấn

Câu hỏi generics phân biệt người chỉ dùng collection với người hiểu cách compiler làm việc.

:::interview "Type erasure là gì? Nó gây ra những giới hạn nào?"
**Định nghĩa:** compiler kiểm tra kiểu xong thì xoá tham số kiểu, thay bằng `Object` hoặc kiểu giới hạn, và chèn phép ép kiểu ở chỗ lấy dữ liệu ra. Mục đích là tương thích ngược với code trước Java 5.

**Giới hạn gây ra:**

- Không viết được `new T()` và không tạo được mảng generic.
- Không dùng được `instanceof List<String>`.
- Hai overload chỉ khác tham số generic bị trùng chữ ký.
- Jackson cần `TypeReference` để đọc danh sách.

**Điểm cộng:** giải thích vì sao `TypeReference` hoạt động (thông tin kiểu trong khai báo class con vẫn còn).
:::

:::interview "List<Object>, List<?> và List<? extends T> khác nhau thế nào?"
**So sánh ba kiểu:**

- `List<Object>`: tham số kiểu này chỉ nhận đúng `List<Object>`; thêm được mọi object.
- `List<?>`: nhận list của kiểu bất kỳ; chỉ đọc ra `Object`; không thêm được (trừ `null`).
- `List<? extends T>`: nhận list của `T` hoặc kiểu con; đọc ra `T`; không thêm được (trừ `null`).

**Nên giải thích thêm:** dùng một ví dụ để chỉ ra vì sao generics bất biến, rồi nêu quy tắc PECS.

**Câu trả lời bị trừ điểm:** nói `List<Object>` là kiểu cha của `List<String>`.
:::

## Key takeaways

- Generics kiểm tra kiểu lúc biên dịch rồi bị xoá (type erasure); lúc chạy chỉ còn kiểu thô và phép ép kiểu tự sinh.
- Erasure khiến không thể `new T()`, tạo mảng generic hay `instanceof List<String>`; Jackson cần `TypeReference`.
- Generics bất biến: `List<Dog>` không phải `List<Animal>`, để chặn lỗi kiểu từ lúc biên dịch.
- PECS: tham số cung cấp dữ liệu dùng `? extends`, tham số nhận dữ liệu dùng `? super`.
- Không dùng raw type; coi cảnh báo unchecked là lỗi cần xem xét.
