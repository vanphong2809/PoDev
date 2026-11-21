---
id: art-java-generics
slug: java-generics
title: "Generics trong Java: type erasure, wildcard và quy tắc PECS"
summary: "Generics giải quyết vấn đề gì, compiler kiểm tra rồi xoá kiểu (type erasure) ra sao, vì sao List<Dog> không phải List<Animal>, và dùng ? extends / ? super theo quy tắc PECS."
topic: java
subtopic: "Java Core"
level: intermediate
readTimeMin: 20
tags: [generics, type-erasure, wildcard, pecs, raw-type, bounded-type]
updatedAt: 2026-11-12
relatedQuestions: [q-java-30]
relatedArticles: [java-oop-fundamentals, java-collections-internals]
---

Mỗi lần bạn viết `List<Order>` hay `Map<Sku, Product>`, bạn đang dùng generics. Phần lớn thời gian chúng "cứ thế chạy", cho tới khi gặp một lỗi khó hiểu: không thêm được phần tử vào `List<? extends Product>`, Jackson trả về `LinkedHashMap` thay vì DTO, hoặc hai method chỉ khác tham số generic lại không biên dịch được. Hiểu generics là hiểu nền của toàn bộ Collections Framework và API của Spring.

## 1. Tổng quan: generics là gì và tại sao cần

Mục này trả lời: trước khi có generics, code gặp vấn đề gì, generics giải quyết nó ra sao, và giới hạn của nó nằm ở đâu.

### 1.1 Vấn đề cần giải quyết

Module báo cáo cũ của **ShopNow** viết từ thời chưa có generics (trước Java 5), dùng `List` không kiểu:

- Một hàm trả `List` chứa `Order`, nhưng một chỗ khác vô tình thêm `String` (mã đơn) vào cùng list. Mọi thứ biên dịch được; ba ngày sau, job báo cáo chết với `ClassCastException` ở một dòng cách xa chỗ gây lỗi.
- Mọi chỗ lấy phần tử đều phải ép kiểu `(Order) list.get(i)`, dài và dễ sai.

Khi chuyển sang generics, đội gặp loạt câu hỏi mới: vì sao `sumPrices(List<Product>)` không nhận được `List<DiscountedProduct>`, vì sao không thêm được gì vào `List<? extends Product>`, và vì sao Jackson đọc `List<OrderDto>` ra một danh sách `LinkedHashMap`.

### 1.2 Generics là gì

**Generics** (Java 5+) cho phép class, interface và method nhận **tham số kiểu** (type parameter), ví dụ `List<E>`, `Map<K, V>`. Khi dùng, bạn cung cấp kiểu cụ thể (`List<Order>`), và **compiler** kiểm tra mọi thao tác thêm/lấy đều đúng kiểu. Lỗi bị phát hiện **lúc biên dịch** thay vì `ClassCastException` lúc chạy.

Hình dung các thùng đựng hàng trong kho có dán nhãn "chỉ chứa điện thoại". Nhân viên kiểm tra nhãn ở cửa kho (compiler), nên lúc lấy ra không cần mở thùng kiểm tra lại. Phép so sánh dừng ở một chỗ quan trọng: trong Java, **nhãn bị bóc ra sau khi qua cửa**; lúc chạy, thùng chỉ còn là "thùng chứa đồ" (type erasure, mục 3.1).

```text
 Lúc biên dịch:  List<Order>  -> compiler kiểm tra add/get đúng kiểu
                      |
                 type erasure
                      v
 Lúc chạy:       List          -> chỉ còn List chứa Object + các phép ép kiểu tự sinh
```

### 1.3 Dùng để làm gì

- **Collection an toàn kiểu**: `List<Order>`, `Map<Sku, Product>`.
- **Class dùng chung cho nhiều kiểu**: `Page<T>`, `ApiResponse<T>`, `Result<T, E>`.
- **Method dùng chung**: `<T> Optional<T> firstOf(List<T> list)`.
- **API linh hoạt mà vẫn an toàn**: method nhận "danh sách bất kỳ loại sản phẩm nào" bằng wildcard.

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

Bảng dưới định nghĩa các thuật ngữ dùng trong phần cơ chế.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Type parameter** | Biến kiểu khai báo trong class/method | `E` trong `List<E>` |
| **Type argument** | Kiểu cụ thể truyền vào khi dùng | `Order` trong `List<Order>` |
| **Generic method** | Method có tham số kiểu riêng | `<T> T first(List<T> list)` |
| **Bounded type** | Tham số kiểu bị giới hạn bởi kiểu cha | `<T extends Comparable<T>>` |
| **Wildcard** | Kiểu "chưa biết" `?` dùng khi khai báo biến/tham số | `List<?>`, `List<? extends Product>` |
| **Invariance** | `A` là con của `B` nhưng `List<A>` **không** là con của `List<B>` | `List<Dog>` không phải `List<Animal>` |
| **Type erasure** | Compiler xoá thông tin tham số kiểu sau khi kiểm tra | `List<Order>` thành `List` trong bytecode |
| **Raw type** | Dùng class generic mà không có tham số kiểu | `List list = new ArrayList();` |
| **Reifiable type** | Kiểu còn đầy đủ thông tin lúc chạy | `String`, `List<?>`, `int[]` |
| **PECS** | Producer `extends`, Consumer `super` | `copy(List<? super T> dst, List<? extends T> src)` |

**Mô hình tư duy:** generics là **lời hứa với compiler**, không phải thông tin lúc chạy. Mọi quy tắc khó hiểu của generics (không `new T()`, không `instanceof List<String>`, không thêm vào `List<? extends X>`) đều xuất phát từ hai điều: compiler phải đảm bảo an toàn kiểu chỉ bằng thông tin lúc biên dịch, và lúc chạy thông tin đó đã bị xoá.

## 3. Cơ chế hoạt động

Mục này giải thích ba cơ chế: type erasure, tính bất biến, và wildcard.

### 3.1 Type erasure

Khi biên dịch `List<Order> orders = new ArrayList<>(); Order o = orders.get(0);`:

1. Compiler kiểm tra: `orders.add(...)` chỉ nhận `Order`; `get` trả `Order`.
2. Compiler **xoá** tham số kiểu: `List<Order>` thành `List`, `E` trong `ArrayList` thành `Object` (hoặc thành kiểu bound nếu có, ví dụ `<T extends Product>` thành `Product`).
3. Compiler **chèn phép ép kiểu** ở chỗ lấy ra: `Order o = (Order) orders.get(0);`.
4. Nếu cần, compiler sinh **bridge method** để override vẫn đúng sau khi xoá kiểu.

Java chọn erasure để bytecode mới **tương thích ngược** với code và thư viện viết trước Java 5. Hệ quả lúc chạy:

| Không làm được | Lý do |
|---|---|
| `new T()` | Lúc chạy không biết `T` là gì |
| `new T[10]`, `new List<String>[10]` | Mảng cần biết kiểu phần tử lúc chạy |
| `obj instanceof List<String>` | Lúc chạy chỉ còn `List` |
| Hai method `f(List<String>)` và `f(List<Integer>)` | Sau erasure cùng chữ ký `f(List)` |
| `static T field` | Field static dùng chung cho mọi `T` |
| `catch (MyException<T> e)` | Class exception không được là generic |

Đây cũng là lý do Jackson không biết phải tạo `OrderDto` khi đọc `List<OrderDto>`: lúc chạy, nó chỉ thấy `List`, nên tạo mặc định `LinkedHashMap` cho mỗi phần tử.

**Bridge method trông như thế nào.** Class sắp xếp đơn hàng theo tổng tiền:

```java
class OrderTotalComparator implements Comparator<Order> {
    public int compare(Order a, Order b) { return Long.compare(a.totalVnd(), b.totalVnd()); }
}
```

Sau erasure, interface `Comparator` có method `compare(Object, Object)`, còn class chỉ có `compare(Order, Order)`: hai chữ ký khác nhau, nên về mặt bytecode class chưa cài interface. Compiler tự sinh thêm (rút gọn):

```java
public int compare(Object a, Object b) {          // bridge method, đánh dấu synthetic
    return compare((Order) a, (Order) b);          // ép kiểu rồi gọi bản thật
}
```

Bridge method giải thích hai hiện tượng: stack trace đôi khi có hai dòng `compare` liên tiếp cho cùng một lời gọi; và truyền nhầm một object không phải `Order` vào comparator qua raw type sẽ nhận `ClassCastException` tại dòng ép kiểu do compiler sinh, không phải ở dòng code bạn viết.

**Thông tin generic nào còn lại lúc chạy.** Erasure xoá kiểu của **object** và **biến cục bộ**, nhưng class file vẫn giữ một thuộc tính `Signature` cho **khai báo**: kiểu cha của class, kiểu của field, kiểu tham số và kiểu trả về của method. Reflection đọc được chúng qua `getGenericSuperclass()`, `getGenericType()`, `getGenericReturnType()`. Vì vậy:

- `new ArrayList<OrderDto>()` lúc chạy không biết `OrderDto`.
- `class OrderList extends ArrayList<OrderDto> {}` thì có: kiểu cha `ArrayList<OrderDto>` được ghi trong class file. `TypeReference` của Jackson (mục 4.4) dựa đúng vào điều này.
- Field `private List<OrderLine> lines;` của entity cũng có: Hibernate và Jackson đọc nó để biết kiểu phần tử.

**Raw type và heap pollution.** Dùng `List` không tham số (raw type, còn lại để tương thích code trước Java 5) tắt mọi kiểm tra; compiler chỉ cảnh báo `unchecked`. Một `List<Order>` có thể bị nhét `String` qua một tham chiếu raw, và lỗi chỉ nổ ở chỗ lấy ra rất xa nơi gây ra. Hiện tượng biến generic chứa object sai kiểu gọi là **heap pollution**. Cảnh báo `unchecked` vì vậy đáng được đọc, không nên tắt hàng loạt bằng `@SuppressWarnings`.

### 3.2 Vì sao generics bất biến

`DiscountedProduct` là con của `Product`, nhưng `List<DiscountedProduct>` **không** là con của `List<Product>`. Nếu được phép, compiler sẽ không ngăn được đoạn sau:

```text
List<DiscountedProduct> sale = new ArrayList<>();
List<Product> all = sale;          // giả sử được phép
all.add(new GiftCard());           // GiftCard cũng là Product -> hợp lệ với List<Product>
DiscountedProduct d = sale.get(0); // nhưng phần tử thật là GiftCard -> ClassCastException
```

Mảng thì ngược lại: `DiscountedProduct[]` **là** con của `Product[]` (mảng hiệp biến, covariant). Đổi lại, lỗi trên chỉ bị phát hiện lúc chạy với `ArrayStoreException`. Generics chọn cách an toàn hơn: chặn từ lúc biên dịch.

Khác biệt giữa mảng và generics gây ra một xung đột ở **varargs generic**: method `static <T> List<T> listOf(T... items)` thực chất nhận một mảng `T[]`, mà mảng generic không tạo được an toàn (mục 3.1). Compiler vẫn cho phép nhưng cảnh báo khả năng heap pollution. Method thật sự an toàn (chỉ đọc mảng, không lưu hay trả nó ra ngoài) đánh dấu `@SafeVarargs` để tắt cảnh báo cho người gọi; `List.of(E...)` và `Arrays.asList(T...)` của JDK đều có chú thích này.

### 3.3 Wildcard và PECS

Để viết API linh hoạt mà vẫn an toàn, Java có wildcard:

- **`List<? extends Product>`**: danh sách của **một kiểu nào đó là con của** `Product`. Đọc ra chắc chắn được `Product`. **Không thêm được** (trừ `null`), vì compiler không biết kiểu chính xác là gì: có thể là `List<GiftCard>`.
- **`List<? super Product>`**: danh sách của **một kiểu nào đó là cha của** `Product` (`Product` hoặc `Object`). **Thêm được** `Product` và con của nó. Đọc ra chỉ chắc chắn là `Object`.
- **`List<?>`**: danh sách của kiểu chưa biết; chỉ đọc ra `Object`, không thêm được.

```text
                 đọc ra được         thêm vào được
 List<Product>   Product             Product (và con)
 ? extends P     Product             không (trừ null)
 ? super P       Object              Product (và con)
 ?               Object              không (trừ null)
```

Quy tắc ghi nhớ **PECS** (Producer Extends, Consumer Super):

1. Tham số **cung cấp** dữ liệu cho method (method đọc từ nó): dùng `? extends T`.
2. Tham số **nhận** dữ liệu từ method (method ghi vào nó): dùng `? super T`.
3. Vừa đọc vừa ghi: dùng đúng `T`, không wildcard.

Ví dụ kinh điển trong JDK: `Collections.copy(List<? super T> dest, List<? extends T> src)`: `src` cung cấp, `dest` nhận.

**Vì sao không thêm được vào `List<?>` dù chỉ là đổi chỗ phần tử.** Method sau không biên dịch:

```java
static void swapFirstTwo(List<?> list) {
    Object first = list.get(0);
    list.set(0, list.get(1));        // lỗi: không biết kiểu phần tử, set(Object) không được phép
    list.set(1, first);
}
```

Compiler gán cho mỗi `?` một kiểu tạm không tên (gọi là *capture*), và không thể chứng minh `Object` lấy ra thuộc kiểu đó. Cách giải là một method generic trợ giúp, nơi kiểu bị "bắt" thành một biến kiểu có tên:

```java
static void swapFirstTwo(List<?> list) { swapHelper(list); }

private static <E> void swapHelper(List<E> list) {   // ? được bắt thành E
    E first = list.get(0);
    list.set(0, list.get(1));
    list.set(1, first);
}
```

API công khai giữ chữ ký `List<?>` dễ dùng; phần cài đặt dùng `E` để compiler theo dõi được kiểu.

### 3.4 Suy luận kiểu

Phần lớn thời gian bạn không viết tham số kiểu ra: compiler **suy luận** chúng.

1. **Từ đối số:** `maxOf(orderTotals)` với `orderTotals` là `List<Money>` suy ra `T = Money`.
2. **Từ kiểu đích** (target typing, Java 8 mở rộng mạnh): `List<Order> empty = Collections.emptyList();` không có đối số nào, `T` được suy ra từ kiểu của biến nhận. Cùng cơ chế giúp lambda biết kiểu tham số: `Comparator<Order> c = (a, b) -> ...` suy ra `a`, `b` là `Order`.
3. **Diamond `<>`** (Java 7): `new HashMap<>()` lấy tham số kiểu từ kiểu đích. Từ Java 9 dùng được cả với lớp ẩn danh khi kiểu suy ra được biểu diễn rõ ràng.
4. **`var`** (Java 10) đi theo chiều ngược lại: kiểu của biến suy ra từ biểu thức bên phải. `var orders = new ArrayList<Order>();` là `ArrayList<Order>`; nhưng `var list = new ArrayList<>();` thành `ArrayList<Object>` vì không còn kiểu đích nào để diamond dựa vào.

Khi suy luận thất bại hoặc ra kiểu quá rộng (thường gặp trong chuỗi stream dài hoặc biểu thức điều kiện `? :`), ghi tường minh tham số kiểu tại chỗ gọi: `Collections.<Order>emptyList()`, hoặc tách bước trung gian ra biến có kiểu rõ ràng.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây lấy từ API của ShopNow.

### 4.1 Class generic: kết quả phân trang

Mọi API danh sách của ShopNow trả cùng một cấu trúc phân trang. Một class generic dùng được cho mọi loại phần tử:

```java
public record Page<T>(List<T> items, int page, int size, long total) {
    public Page {
        items = List.copyOf(items);
    }

    public <R> Page<R> map(Function<? super T, ? extends R> mapper) {   // đổi kiểu phần tử
        return new Page<>(items.stream().map(mapper).toList(), page, size, total);
    }
}

Page<Order> orders = orderRepository.findPage(0, 20);
Page<OrderDto> dtos = orders.map(OrderDto::from);          // compiler biết chắc kiểu OrderDto
```

Để ý tham số `Function<? super T, ? extends R>`: hàm nhận được `T` hoặc kiểu cha của nó (consumer), trả về `R` hoặc kiểu con (producer). Đó là PECS áp dụng cho `Function`.

### 4.2 Bounded type: tìm giá trị lớn nhất

Đoạn code dưới đây chỉ chấp nhận kiểu so sánh được. Phần `<T extends Comparable<? super T>>` nghĩa là `T` so sánh được với chính nó hoặc với kiểu cha của nó.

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

Phần `? super T` cho phép dùng cả khi `Comparable` được cài ở class cha (ví dụ `DiscountedProduct` kế thừa `compareTo` từ `Product`).

### 4.3 PECS trong service: tính tổng và thêm sản phẩm mặc định

Phiên bản quá chặt, không nhận được `List<DiscountedProduct>`:

```java
long sumPrices(List<Product> products) { ... }       // sumPrices(saleItems) không biên dịch
```

Phiên bản đúng theo PECS:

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

### 4.4 Deserialize generic với Jackson

Phiên bản lỗi: Jackson không biết kiểu phần tử, trả `List<LinkedHashMap>`.

```java
List<OrderDto> orders = mapper.readValue(json, List.class);   // phần tử thật là LinkedHashMap
OrderDto first = orders.get(0);                              // ClassCastException
```

Phiên bản đúng: dùng một lớp con ẩn danh để "giữ lại" thông tin kiểu. Thông tin generic trong **khai báo class con** (`extends TypeReference<List<OrderDto>>`) vẫn còn trong bytecode và đọc được qua reflection.

```java
List<OrderDto> orders = mapper.readValue(json, new TypeReference<List<OrderDto>>() {});

// Spring RestClient / RestTemplate dùng cùng kỹ thuật:
List<OrderDto> list = restClient.get().uri("/orders").retrieve()
        .body(new ParameterizedTypeReference<List<OrderDto>>() {});
```

### 4.5 Container an toàn kiểu với `Class<T>` làm khoá

ShopNow cần một nơi lưu cấu hình theo từng loại (`ShippingConfig`, `PaymentConfig`, `PromotionConfig`), mỗi loại một object. `Map<String, Object>` buộc mọi nơi đọc phải ép kiểu và đoán đúng. Dùng chính `Class<T>` làm khoá, compiler đảm bảo kiểu ở mọi chỗ gọi:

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

Spring đọc thông tin generic của khai báo (mục 3.1) để chọn đúng bean khi inject. ShopNow có các handler cho sự kiện miền:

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

Spring đọc `implements DomainEventHandler<OrderPlaced>` trong class file của từng bean và so với kiểu tham số của constructor, nên `RefundOnOrderCancelled` không bị đưa vào danh sách. Điều kiện để cơ chế này hoạt động: kiểu generic phải được **ghi trong khai báo class** của bean. Bean tạo bằng lambda hoặc bằng method `@Bean` trả về kiểu thô (`DomainEventHandler` không tham số) mất thông tin này; khi đó khai báo kiểu trả về đầy đủ `DomainEventHandler<OrderPlaced>` trên method `@Bean`.

Kiểm chứng bằng một test `@SpringBootTest` nhỏ: inject `OrderPlacedDispatcher`, đọc danh sách handler qua một method chỉ dùng cho test, và khẳng định nó có đúng hai phần tử với đúng hai class mong đợi.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều xuất phát từ type erasure hoặc từ việc bỏ qua cảnh báo của compiler.

### 5.1 Raw type

- **Triệu chứng:** `ClassCastException` ở chỗ lấy phần tử ra, cách xa chỗ thêm sai.
- **Nguyên nhân:** dùng `List` thay vì `List<Order>` tắt toàn bộ kiểm tra kiểu; compiler chỉ cảnh báo "unchecked".
- **Cách phát hiện:** bật `-Xlint:unchecked`, coi cảnh báo là lỗi trong CI.
- **Cách sửa:** luôn có tham số kiểu; khi thật sự không biết kiểu, dùng `List<?>`.

### 5.2 Overload bị trùng sau erasure

- **Triệu chứng:** lỗi biên dịch "name clash: ... have the same erasure".
- **Nguyên nhân:** `void export(List<Order> o)` và `void export(List<Product> p)` cùng thành `export(List)`.
- **Cách sửa:** đặt tên khác (`exportOrders`, `exportProducts`).

### 5.3 Varargs generic và heap pollution

- **Triệu chứng:** cảnh báo "possible heap pollution"; hiếm khi `ClassCastException` lạ.
- **Nguyên nhân:** `static <T> List<T> listOf(T... items)` tạo mảng `T[]` thực chất là `Object[]`; nếu method lưu hoặc trả mảng này ra ngoài, an toàn kiểu bị phá.
- **Cách sửa:** chỉ đọc từ mảng varargs; khi chắc chắn an toàn thì đánh dấu `@SafeVarargs`.

### 5.4 Cần tạo instance của `T`

- **Triệu chứng:** muốn viết `new T()` trong một class generic, không biên dịch được.
- **Nguyên nhân:** lúc chạy không biết `T`.
- **Cách sửa:** truyền vào `Class<T>` (`type.getDeclaredConstructor().newInstance()`) hoặc tốt hơn là `Supplier<T>` (`Order::new`).

:::pitfall Bỏ qua cảnh báo unchecked
Cảnh báo "unchecked cast" nghĩa là compiler không còn bảo đảm an toàn kiểu ở chỗ đó. Dùng `@SuppressWarnings("unchecked")` trên cả class để "cho sạch" là che mất chỗ lỗi thật. Nếu phải tắt, tắt ở phạm vi nhỏ nhất (một biến) và ghi chú vì sao an toàn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Wildcard hay type parameter trong chữ ký method:**

| Tình huống | Dùng | Ví dụ |
|---|---|---|
| Kiểu chỉ xuất hiện một lần, method chỉ đọc | `? extends T` hoặc `?` | `long sumPrices(List<? extends Product>)` |
| Method chỉ ghi vào tham số | `? super T` | `void addGiftItems(List<? super GiftItem>)` |
| Kiểu liên kết nhiều tham số hoặc kiểu trả về | Type parameter | `<T> void copy(List<T> a, List<T> b)` |
| Vừa đọc vừa ghi cùng một list | Đúng `List<T>` | `void sortInPlace(List<T>)` |

**Generics trong Java so với ngôn ngữ khác:**

| | Java (erasure) | C# (reified) |
|---|---|---|
| Thông tin kiểu lúc chạy | Bị xoá | Còn đầy đủ |
| `new T()`, `instanceof List<String>` | Không | Có |
| Tương thích code cũ | Hoàn toàn | Phải có collection mới |
| `List<int>` | Không, phải `List<Integer>` | Có |

Java đánh đổi khả năng lúc chạy để giữ tương thích ngược với hàng triệu dòng code viết trước Java 5.

## 7. Góc phỏng vấn

Câu hỏi generics phân biệt người chỉ dùng collection với người hiểu cách compiler làm việc.

:::interview "Type erasure là gì? Nó gây ra những giới hạn nào?"
Trả lời: compiler kiểm tra kiểu rồi xoá tham số kiểu, thay bằng `Object` hoặc bound, chèn ép kiểu ở chỗ lấy ra, để tương thích ngược với code trước Java 5. Hệ quả: không `new T()`, không mảng generic, không `instanceof List<String>`, overload trùng erasure, Jackson cần `TypeReference`. Điểm cộng: giải thích vì sao `TypeReference` hoạt động (thông tin kiểu trong khai báo class con vẫn còn).
:::

:::interview "List<Object>, List<?> và List<? extends T> khác nhau thế nào?"
`List<Object>` chỉ nhận đúng `List<Object>`, thêm được mọi thứ. `List<?>` nhận list kiểu bất kỳ, chỉ đọc ra `Object`, không thêm được. `List<? extends T>` nhận list của `T` hoặc kiểu con, đọc ra `T`, không thêm được. Giải thích bằng ví dụ vì sao generics bất biến, rồi nêu PECS. Bị trừ điểm: nói `List<Object>` là cha của `List<String>`.
:::

## Key takeaways

- Generics kiểm tra kiểu lúc biên dịch rồi bị xoá (type erasure); lúc chạy chỉ còn kiểu thô và phép ép kiểu tự sinh.
- Erasure khiến không thể `new T()`, tạo mảng generic hay `instanceof List<String>`; Jackson cần `TypeReference`.
- Generics bất biến: `List<Dog>` không phải `List<Animal>`, để chặn lỗi kiểu từ lúc biên dịch.
- PECS: tham số cung cấp dữ liệu dùng `? extends`, tham số nhận dữ liệu dùng `? super`.
- Không dùng raw type; coi cảnh báo unchecked là lỗi cần xem xét.
