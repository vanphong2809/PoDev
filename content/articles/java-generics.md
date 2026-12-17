---
id: art-java-generics
slug: java-generics
title: "Generics trong Java: type erasure, wildcard và quy tắc PECS"
summary: "Hiểu bản chất type erasure, bridge method và tính bất biến của Generics trong Java; áp dụng PECS, TypeReference của Jackson, ConfigRegistry và Spring generic DI kèm unit test và checklist review PR."
topic: java
subtopic: "Java Core"
level: intermediate
readTimeMin: 20
tags: [generics, type-erasure, wildcard, pecs, raw-type, bounded-type]
updatedAt: 2026-12-12
relatedQuestions: [q-java-30]
relatedArticles: [java-oop-fundamentals, java-collections-internals]
---

Mỗi ngày viết `List<Order>` hay `Map<Sku, Product>`, mọi thứ đều êm ả cho tới khi bạn đụng phải những lỗi tưởng vô lý: truyền `List<DiscountedProduct>` vào hàm nhận `List<Product>` thì không biên dịch, Jackson deserialize `List<OrderDto>` lại trả ra `LinkedHashMap`, hay stack trace hiện hai dòng `compare()` dính liền nhau. Bài này đi thẳng vào cơ chế **type erasure**, **tính bất biến** và quy tắc **PECS** theo góc nhìn code Java 21 / Spring Boot 3 thực chiến, để bạn thiết kế API generic an toàn và xử lý gọn các lỗi runtime do xóa kiểu.

*(Đã quen cú pháp cơ bản của Generics? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem sơ đồ bridge method, PECS trong Spring/Jackson và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Generics

### 1.1 Nỗi đau trong codebase thực tế

Khi nâng cấp module báo cáo và đồng bộ đơn hàng của **ShopNow**, đội backend đụng liền ba lỗi xoay quanh kiểu dữ liệu:

```java
// TRƯỚC KHI SỬA: raw type, signature quá chặt và mất kiểu lúc chạy
@SuppressWarnings("unchecked")
public void processLegacyReport(List rawOrders, String jsonPayload) throws Exception {
    rawOrders.add("ORD-999");                                   // biên dịch êm, nhét nhầm String!

    List<DiscountedProduct> saleItems = findFlashSaleItems();
    // long total = sumPrices(saleItems);                       // lỗi biên dịch dù DiscountedProduct extends Product

    List<OrderDto> dtos = objectMapper.readValue(jsonPayload, List.class);
    OrderDto first = dtos.get(0);                               // nổ ClassCastException: LinkedHashMap!
}

long sumPrices(List<Product> products) {
    return products.stream().mapToLong(Product::priceVnd).sum();
}
```

Ba dòng code trên gói gọn gần như toàn bộ nỗi đau của Generics trong dự án Java thực tế:

- **Raw type** (dùng `List` bỏ trống tham số kiểu) tắt luôn cơ chế kiểm tra của compiler. Dòng `rawOrders.add("ORD-999")` vượt qua build bình thường, nhưng ba ngày sau job báo cáo chết với `ClassCastException` ở một file khác hẳn.
- `sumPrices(List<Product>)` từ chối `List<DiscountedProduct>` dù `DiscountedProduct` kế thừa `Product` (xem thêm [OOP trong Java](java-oop-fundamentals)).
- `objectMapper.readValue(jsonPayload, List.class)` biên dịch được (kèm cảnh báo `unchecked`), rồi nổ `ClassCastException` đúng lúc đọc phần tử đầu tiên vì Jackson chỉ thấy kiểu `List` trơn nên mặc định parse từng object JSON thành `LinkedHashMap`.

### 1.2 Bản chất và mô hình tư duy

**Generics** (Java 5+) cho phép class, interface và method nhận **tham số kiểu** (type parameter, ví dụ `E` trong `List<E>`) rồi điền **đối số kiểu** cụ thể (type argument, ví dụ `Order` trong `List<Order>`) lúc sử dụng. Nhờ đó, compiler kiểm tra sai kiểu ngay lúc build thay vì đẩy `ClassCastException` lên production.

Nhưng có một sự thật quyết định mọi hành vi kỳ lạ của Generics trong Java: **Generics là lời cam kết với compiler, không phải thông tin mang theo trên object lúc chạy.** Hãy hình dung thùng hàng trong kho dán nhãn "chỉ chứa điện thoại": bảo vệ kho (compiler) soi đúng nhãn lúc xếp hàng vào; nhưng qua khỏi cổng, nhãn bị bóc sạch (**type erasure** — xóa kiểu) để tương thích ngược với code viết trước Java 5.

```text
  Lúc biên dịch (javac):   List<Order>  -> kiểm tra add/get đúng kiểu
                                |
                           type erasure
                                v
  Lúc chạy (JVM bytecode): List         -> chứa Object + ép kiểu tự sinh
```

Mọi quy tắc khó nhớ của Generics đều suy ra được từ hai sự thật:

1. Compiler phải đảm bảo an toàn kiểu **chỉ bằng** những gì biết lúc biên dịch (nên mới cấm thêm phần tử vào `List<? extends Product>`).
2. Lúc chạy, thông tin kiểu trên instance và biến cục bộ đã bị xóa (nên không viết được `new T()` hay `instanceof List<String>`).

## 2. Type erasure, bridge method và thông tin còn lại lúc chạy

Mục này đi trọn vòng từ cơ chế `javac` xóa kiểu, cách sinh **bridge method**, cho tới cách Jackson và Spring vượt qua giới hạn erasure bằng metadata còn giữ lại trong file `.class`.

### 2.1 Bốn việc compiler làm và bridge method

Khi biên dịch `List<Order> orders = new ArrayList<>(); Order o = orders.get(0);`, `javac` thực hiện đúng bốn bước:

1. **Kiểm tra kiểu:** xác nhận mọi lời gọi `add` chỉ truyền `Order` và nơi nhận `get` khớp `Order`.
2. **Xóa tham số kiểu:** đổi `List<Order>` thành `List`, thay `E` không giới hạn thành `Object`. Nếu có giới hạn (**bounded type**) như `<T extends Product>`, `T` bị xóa về `Product`.
3. **Chèn phép ép kiểu tự động:** dòng đọc trở thành `Order o = (Order) orders.get(0);` trong bytecode.
4. **Sinh bridge method** (hàm cầu nối đánh dấu `synthetic`) khi một class implement interface hoặc override method generic.

Hãy xem class sắp xếp đơn hàng dưới đây:

```java
// Code bạn viết: chỉ có compare(Order, Order)
class OrderTotalComparator implements Comparator<Order> {
    @Override
    public int compare(Order a, Order b) {
        return Long.compare(a.totalVnd(), b.totalVnd());
    }
}
```

Sau khi xóa kiểu, `Comparator` yêu cầu chữ ký `compare(Object, Object)`, trong khi class của bạn chỉ có `compare(Order, Order)`. Ở mức bytecode, class này coi như chưa implement interface! Vì vậy `javac` tự sinh thêm một bridge method làm cầu nối:

```java
// Bytecode mà javac tự sinh thêm (dạng rút gọn)
public int compare(Object a, Object b) {   // synthetic bridge method
    return compare((Order) a, (Order) b);  // ép kiểu rồi gọi bản thật
}
```

Sơ đồ dưới đây minh họa cách raw type tạo ra **heap pollution** (làm bẩn heap — biến generic chứa object sai kiểu) và kích nổ `ClassCastException` ngay tại bridge method do compiler sinh:

```flow
title: Type erasure và lỗi nổ tại bridge method khi dùng raw type
actors: Dev / Legacy Caller, javac (biên dịch), Comparator (bridge), OrderTotalComparator
Dev / Legacy Caller -> javac (biên dịch): biên dịch OrderTotalComparator | Class chỉ viết compare(Order, Order).
javac (biên dịch) -> Comparator (bridge): sinh compare(Object, Object) | Cầu nối ép (Order) a, (Order) b vì erasure.
Dev / Legacy Caller -> Comparator (bridge): compare(order, "ORD-999") qua raw Comparator | Bỏ tham số kiểu nên compiler chỉ cảnh báo unchecked.
Comparator (bridge) -> Comparator (bridge): ép kiểu (Order) "ORD-999" | Lỗi xảy ra ở dòng bytecode tự sinh.
Comparator (bridge) -x Dev / Legacy Caller: ClassCastException | Stack trace hiện hai dòng compare liền nhau.
note: Đọc stack trace thấy 2 dòng cùng tên method trong 1 class -> gần như chắc chắn là bridge method.
```

Những việc bị compiler chặn ngay lập tức do type erasure:

| Không viết được | Lý do trực tiếp |
|---|---|
| `new T()` | Lúc chạy không biết `T` là class nào để gọi constructor |
| `new T[10]`, `new List<String>[10]` | Mảng cần biết kiểu phần tử lúc chạy để kiểm tra ghi |
| `obj instanceof List<String>` | Lúc chạy chỉ còn kiểu thô `List` (chỉ kiểm tra được `instanceof List<?>`) |
| Overload `f(List<String>)` và `f(List<Integer>)` | Sau erasure cả hai thành `f(List)`, trùng chữ ký bytecode |
| `static T field` | Field `static` dùng chung cho cả class, không gắn theo từng `T` |
| `catch (MyException<T> e)` | Class kế thừa `Throwable` không được phép khai báo generic |

### 2.2 Thông tin generic nào còn sống trong bytecode?

Nói "Java xóa sạch mọi thông tin generic" là **chưa chính xác**. Cần phân biệt rõ hai nơi:

- **Object đang chạy và biến cục bộ:** mất hoàn toàn. Từ `new ArrayList<OrderDto>()`, reflection không thể hỏi ra `OrderDto`.
- **Khai báo ở cấp class/member** (thuộc tính `Signature` trong file `.class`): **vẫn còn nguyên**. Reflection đọc được qua `getGenericSuperclass()`, `Field.getGenericType()` và `Method.getGenericReturnType()`.

Đây chính là lý do Jackson (`TypeReference`), Spring `RestClient` (`ParameterizedTypeReference`), Hibernate (field `List<OrderLine>`) và Spring DI đều biết chính xác kiểu generic dù có type erasure.

Sơ đồ dưới đây so sánh trực tiếp lệnh đọc JSON sai (`List.class`) với lệnh đúng (`TypeReference`):

```flow
title: Jackson deserialize List<OrderDto>: List.class vs TypeReference
actors: OrderSyncService, ObjectMapper, Bytecode Signature, JVM Heap
OrderSyncService -> ObjectMapper: readValue(json, List.class) | Không truyền thông tin kiểu phần tử.
ObjectMapper -> JVM Heap: tạo ArrayList chứa LinkedHashMap | Mặc định JSON object -> LinkedHashMap.
OrderSyncService -> JVM Heap: orders.get(0) kèm cast (OrderDto) | Cast tự sinh do erasure.
JVM Heap -x OrderSyncService: ClassCastException: LinkedHashMap -> OrderDto
OrderSyncService -> ObjectMapper: readValue(json, new TypeReference<List<OrderDto>>() {}) | Cặp {} tạo class con ẩn danh.
ObjectMapper -> Bytecode Signature: getGenericSuperclass() | Đọc Signature: TypeReference<List<OrderDto>>.
Bytecode Signature --> ObjectMapper: List<OrderDto>
ObjectMapper --> OrderSyncService: List<OrderDto> đúng kiểu
```

### 2.3 Giải pháp thực tế: Jackson, `ConfigRegistry` và Spring Generic DI

**1. Deserialize generic với Jackson và Spring `RestClient`:** tạo class con ẩn danh bằng cặp ngoặc `{}` để compiler ghi kiểu vào `Signature` của class con đó:

```java
// ĐÚNG: class ẩn danh giữ nguyên Signature TypeReference<List<OrderDto>>
List<OrderDto> orders = objectMapper.readValue(
        jsonPayload,
        new TypeReference<List<OrderDto>>() {}
);

// Spring Boot 3.2+ RestClient dùng cùng cơ chế Super Type Token
List<OrderDto> remoteOrders = restClient.get()
        .uri("/internal/orders")
        .retrieve()
        .body(new ParameterizedTypeReference<List<OrderDto>>() {});
```

**2. Container đa kiểu an toàn với `Class<T>` làm khóa:** khi ShopNow cần lưu nhiều loại cấu hình (`ShippingConfig`, `PaymentConfig`) trong một map dùng chung, đừng dùng `Map<String, Object>` rồi ép kiểu tay khắp nơi. Dùng `Class<T>` làm khóa kết hợp `type.cast(value)`:

```java
public final class ConfigRegistry {
    private final Map<Class<?>, Object> configs = new ConcurrentHashMap<>();

    public <T> void put(Class<T> type, T value) {
        // Kiểm tra lúc chạy ngay tại put() để chặn heap pollution từ raw type
        configs.put(type, Objects.requireNonNull(type.cast(value)));
    }

    public <T> T get(Class<T> type) {
        Object value = configs.get(type);
        if (value == null) {
            throw new IllegalStateException("Thiếu cấu hình " + type.getSimpleName());
        }
        return type.cast(value); // An toàn kiểu thật lúc chạy, không cần (T) unchecked cast
    }
}
```

Lưu ý giới hạn: `Class<T>` chỉ biểu diễn được kiểu không generic (không có `List<OrderDto>.class`); muốn làm khóa cho kiểu generic phải dùng `TypeReference` hoặc `ResolvableType` của Spring.

**3. Spring DI chọn bean theo tham số generic:** Spring đọc khai báo `implements DomainEventHandler<OrderPlaced>` trong bytecode để inject đúng nhóm handler mà không nhầm sang `OrderCancelled`:

```java
public interface DomainEventHandler<E extends DomainEvent> {
    void handle(E event);
}

@Component
class ReserveStockHandler implements DomainEventHandler<OrderPlaced> {
    @Override public void handle(OrderPlaced event) { /* giữ tồn kho */ }
}

@Component
class RefundOrderHandler implements DomainEventHandler<OrderCancelled> {
    @Override public void handle(OrderCancelled event) { /* hoàn tiền */ }
}

@Service
class OrderPlacedDispatcher {
    private final List<DomainEventHandler<OrderPlaced>> handlers;

    // Spring chỉ inject các bean implement DomainEventHandler<OrderPlaced>
    OrderPlacedDispatcher(List<DomainEventHandler<OrderPlaced>> handlers) {
        this.handlers = List.copyOf(handlers);
    }

    void dispatch(OrderPlaced event) {
        handlers.forEach(h -> h.handle(event));
    }
}
```

**Bẫy Spring dễ dính:** nếu bạn tạo bean bằng `@Bean` method nhưng khai báo kiểu trả về là raw type `DomainEventHandler` hoặc trả về một lambda ẩn kiểu, Spring có thể không suy ra được `<OrderPlaced>` và bỏ qua bean đó lúc inject. Luôn ghi đầy đủ `DomainEventHandler<OrderPlaced>` ở kiểu trả về của `@Bean`.

**Unit test kiểm chứng nhanh** cả `TypeReference` lẫn cơ chế chặn raw type của `ConfigRegistry`:

```java
@Test
void configRegistryRejectsHeapPollutionFromRawCall() {
    ConfigRegistry registry = new ConfigRegistry();
    registry.put(ShippingConfig.class, new ShippingConfig(30_000));

    assertThat(registry.get(ShippingConfig.class).defaultFeeVnd()).isEqualTo(30_000);

    @SuppressWarnings({"rawtypes", "unchecked"})
    Class rawKey = ShippingConfig.class;
    assertThatThrownBy(() -> registry.put(rawKey, "not-a-config"))
            .isInstanceOf(ClassCastException.class);
}
```

## 3. Tính bất biến, Wildcard và quy tắc PECS

Mục này giải quyết câu hỏi thứ hai ở Mục 1.1: vì sao `List<DiscountedProduct>` không truyền được vào `List<Product>`, và dùng `? extends` / `? super` thế nào để không đoán mò.

### 3.1 Vì sao Generics bất biến còn mảng thì hiệp biến?

`DiscountedProduct` là class con của `Product`, nhưng `List<DiscountedProduct>` **không** phải kiểu con của `List<Product>`. Quan hệ này gọi là **invariance** (tính bất biến về kiểu). Giả sử Java cho phép gán như sau:

```text
List<DiscountedProduct> sale = new ArrayList<>();
List<Product> all = sale;          // giả sử compiler cho phép
all.add(new GiftCard());           // GiftCard là Product -> hợp lệ trên 'all'
DiscountedProduct d = sale.get(0); // phần tử thật là GiftCard -> ClassCastException!
```

`sale` và `all` cùng trỏ tới một danh sách duy nhất trên heap. Nhờ `all`, một `GiftCard` lọt vào danh sách đáng lẽ chỉ chứa `DiscountedProduct`, rồi phát nổ lúc đọc qua `sale`. Compiler chặn ngay dòng thứ hai để chuỗi lỗi này không bao giờ xảy ra.

Ngược lại, **mảng Java có tính hiệp biến (covariant)**: `DiscountedProduct[]` **là** kiểu con của `Product[]`. Nếu gán `Product[] all = saleArr; all[0] = new GiftCard();`, code vẫn biên dịch được nhưng JVM phải kiểm tra kiểu mỗi lần ghi phần tử và ném `ArrayStoreException` lúc chạy. Generics chọn hướng an toàn hơn: bắt lỗi sớm ngay khi biên dịch.

Chính sự lệch pha giữa mảng (biết kiểu lúc chạy) và generics (bị xóa kiểu lúc chạy) gây ra cảnh báo ở **varargs generic** (`static <T> List<T> listOf(T... items)`): bên dưới `T...` là mảng `Object[]`, dễ dính heap pollution nếu method ghi đè vào mảng hoặc trả mảng ra ngoài. Khi method chỉ **đọc** mảng varargs và không để lọt tham chiếu mảng ra ngoài (như `List.of` hay `Arrays.asList`), hãy gắn `@SafeVarargs` trên method `static`, `final` hoặc `private` để báo compiler biết nó an toàn.

### 3.2 Quy tắc PECS và bảng tra cứu đọc/ghi

Để viết hàm chấp nhận `List<DiscountedProduct>` mà vẫn an toàn kiểu, Java cung cấp **wildcard** (`?` — một kiểu chưa xác định). Nhìn tham số **từ góc nhìn bên trong method** để áp dụng quy tắc **PECS** (*Producer Extends, Consumer Super*):

```text
  Khai báo tham số        Đọc ra được      Thêm vào được (trừ null)
  ----------------------  ---------------  -------------------------
  List<Product>           Product          Product và lớp con
  List<? extends Product> Product          KHÔNG (Producer - chỉ đọc)
  List<? super Product>   Object           Product và lớp con (Consumer)
  List<?>                 Object           KHÔNG (chỉ đọc Object)
```

Lưu ý nhỏ: "không thêm được" vào `List<? extends Product>` không có nghĩa là list bất biến — bạn vẫn gọi được `clear()`, `remove(0)` hay `add(null)`. Lý do cấm `add(new Product())` là vì lúc chạy list đó có thể là `List<GiftCard>`, thêm `Product` thường vào sẽ phá an toàn kiểu. Ví dụ kinh điển trong JDK là `Collections.copy(List<? super T> dest, List<? extends T> src)`: `src` sinh dữ liệu để đọc (`extends`), `dest` nhận dữ liệu để ghi (`super`).

### 3.3 Refactor PECS, Bounded Type và Wildcard Capture

Áp dụng PECS cho service tính giá và tặng quà của ShopNow:

```java
// SAU KHI SỬA: dùng PECS để mở rộng kiểu đầu vào mà vẫn an toàn biên dịch
long sumPrices(List<? extends Product> products) {   // Producer: chỉ đọc giá
    long sum = 0;
    for (Product p : products) {
        sum += p.priceVnd();
    }
    return sum;
}

void addGiftItems(List<? super GiftItem> cart) {     // Consumer: chỉ ghi thêm quà
    cart.add(new GiftItem("SKU-GIFT-01"));
}

// Gọi được với cả lớp con lẫn lớp cha phù hợp
long saleTotal = sumPrices(saleItems);               // List<DiscountedProduct> -> OK
addGiftItems(cartLines);                             // List<CartLine> (GiftItem extends CartLine) -> OK
```

Với API trả dữ liệu dạng phân trang (`Page<T>`), PECS áp dụng luôn cho `Function` trong method `map`: hàm nhận đầu vào là consumer (`? super T`) và trả đầu ra là producer (`? extends R`):

```java
public record Page<T>(List<T> items, int page, int size, long total) {
    public Page {
        items = List.copyOf(items);
    }

    public <R> Page<R> map(Function<? super T, ? extends R> mapper) {
        return new Page<>(items.stream().<R>map(mapper).toList(), page, size, total);
    }
}
```

Khi viết hàm tìm giá trị lớn nhất theo **bounded type**, hãy viết `<T extends Comparable<? super T>>` thay vì `<T extends Comparable<T>>`:

```java
public static <T extends Comparable<? super T>> Optional<T> maxOf(
        Collection<? extends T> items) {
    T best = null;
    for (T item : items) {
        if (best == null || item.compareTo(best) > 0) {
            best = item;
        }
    }
    return Optional.ofNullable(best);
}
```

Vì sao cần `? super T`? Nếu `Product implements Comparable<Product>` và `DiscountedProduct extends Product`, thì `DiscountedProduct` kế thừa `Comparable<Product>` chứ **không** implement `Comparable<DiscountedProduct>`. Có `? super T`, `maxOf(saleItems)` mới biên dịch được.

Một tình huống hay làm dev bối rối là **wildcard capture**: bạn muốn đổi chỗ hai phần tử đầu của `List<?>`, nhưng `list.set(0, list.get(1))` không biên dịch vì compiler không chứng minh được `Object` lấy ra khớp với kiểu tạm vô danh của `?`. Giải pháp chuẩn là đẩy vào một hàm helper `private` có tên kiểu `<E>` để "bắt" dấu `?`:

```java
public static void swapFirstTwo(List<?> list) {
    swapHelper(list); // API công khai gọn nhẹ với List<?>
}

private static <E> void swapHelper(List<E> list) {
    E first = list.get(0);
    list.set(0, list.get(1));
    list.set(1, first);
}
```

### 3.4 Suy luận kiểu (Type Inference) và bẫy `var` + diamond

Compiler suy luận kiểu từ bốn nguồn chính: (1) đối số truyền vào (`maxOf(orderTotals)` suy ra `Money`), (2) kiểu nơi nhận — **target typing** mở rộng từ Java 8 (`List<Order> empty = Collections.emptyList()`), (3) toán tử diamond `<>` (Java 7; dùng được cho class ẩn danh từ Java 9), và (4) từ khóa `var` (Java 10).

Điểm cần canh chừng khi dùng `var`: `var` suy kiểu từ **vế phải**, nên kết hợp `var` với `<>` rỗng sẽ mất thông tin kiểu:

| Khai báo | Kiểu suy ra | Ghi chú |
|---|---|---|
| `var orders = new ArrayList<Order>();` | `ArrayList<Order>` | Rõ ràng, nên dùng |
| `var list = new ArrayList<>();` | `ArrayList<Object>` | Mất kiểu vì hai bên đều không nêu kiểu! |
| `Collections.<Order>emptyList()` | `List<Order>` | Ghi tường minh (type witness) khi chuỗi Stream suy luận lỗi |

## 4. Bẫy thường gặp và over-engineering

Các sự cố liên quan tới Generics thường nằm ở ranh giới giữa compiler warning và hành vi runtime.

### 4.1 Dùng raw type để "đỡ phải gõ kiểu"

- **Triệu chứng:** `ClassCastException` nổ lúc chạy ở một dòng chỉ đơn thuần gọi `list.get(i)` hoặc duyệt `for-each`, cách rất xa nơi chèn dữ liệu sai.
- **Nguyên nhân:** Khai báo `List`, `Map` bỏ tham số kiểu khiến compiler tắt kiểm tra an toàn kiểu (chỉ phát cảnh báo `unchecked`).
- **Cách phát hiện:** Thêm cờ biên dịch `-Xlint:unchecked,rawtypes` trong Maven/Gradle và coi cảnh báo là lỗi trên CI.
- **Cách sửa:** Luôn ghi rõ tham số kiểu; khi thật sự không biết kiểu phần tử, dùng unbounded wildcard `List<?>` thay vì raw `List`.

### 4.2 Overload method trùng chữ ký sau type erasure

- **Triệu chứng:** Lỗi biên dịch `name clash: export(List<Order>) and export(List<Product>) have the same erasure`.
- **Nguyên nhân:** Sau erasure, cả hai method đều biến thành `export(List)`, nên JVM không thể phân biệt lúc gọi.
- **Cách phát hiện:** Compiler chặn ngay lúc build.
- **Cách sửa:** Đặt tên rõ nghĩa theo nghiệp vụ (`exportOrders`, `exportProducts`) thay vì cố ép overload.

### 4.3 Varargs generic gây heap pollution

- **Triệu chứng:** Compiler cảnh báo `Possible heap pollution from parameterized vararg type T`, hoặc nổ `ClassCastException` khi trả mảng `T[]` ra ngoài.
- **Nguyên nhân:** Tham số `T... items` được compiler bọc thành mảng (thường là `Object[]` bên trong hàm generic); gán giá trị vào mảng đó hoặc trả nó ra ngoài phá vỡ an toàn kiểu.
- **Cách phát hiện:** Rà các method nhận `T...` hoặc `List<String>...` trong code tiện ích dùng chung.
- **Cách sửa:** Chỉ đọc từ mảng varargs, tuyệt đối không ghi đè hay trả tham chiếu mảng ra ngoài; khi đã đảm bảo an toàn thì gắn `@SafeVarargs`.

### 4.4 Cố viết `new T()` hoặc lạm dụng tham số kiểu thừa

- **Triệu chứng:** Không biên dịch được `new T()` trong generic repository/mapper; hoặc thiết kế class/method có chữ ký rối rắm kiểu `<T, R, E extends BaseEntity<T>>` dù thực tế chỉ dùng cho 1–2 kiểu cố định.
- **Nguyên nhân:** Kỳ vọng `T` còn tồn tại lúc chạy để khởi tạo; hoặc over-engineer biến mọi helper thành generic khi chưa có nhu cầu tái sử dụng thật.
- **Cách phát hiện:** Review PR thấy hàm generic nhận `<T>` nhưng bên trong chỉ dùng như `Object`, hoặc dev phải truyền kèm cả `Class<T>` chỉ để gọi reflection.
- **Cách sửa:** Khi cần tạo instance `T`, ưu tiên nhận `Supplier<T>` (ví dụ `Order::new`, kiểm tra ngay lúc biên dịch) thay vì `Class<T>` + reflection; bỏ generic thừa nếu class chỉ phục vụ đúng một kiểu nghiệp vụ.

:::pitfall Cấm đặt `@SuppressWarnings("unchecked")` lên cả class
Đặt `@SuppressWarnings("unchecked")` ở cấp class để "dọn sạch warning" sẽ bịt luôn cảnh báo ở các method thêm mới sau này. Nếu bắt buộc phải tắt (ví dụ khi bọc thư viện cũ), chỉ đặt ở phạm vi hẹp nhất (một biến cục bộ) và viết comment giải thích rõ vì sao phép ép kiểu đó an toàn.
:::

## 5. Trade-off và khi nào không dùng

**Chọn wildcard hay tham số kiểu `<T>`** phụ thuộc vào việc kiểu đó có cần liên kết nhiều vị trí trong chữ ký method hay không:

| Nhu cầu trong chữ ký method | Cách chọn gọn nhất | Ví dụ chuẩn |
|---|---|---|
| Tham số chỉ xuất hiện 1 lần, chỉ đọc | `? extends T` hoặc `?` | `long sumPrices(List<? extends Product> items)` |
| Tham số chỉ xuất hiện 1 lần, chỉ ghi | `? super T` | `void addGiftItems(List<? super GiftItem> cart)` |
| Cần ràng buộc 2 tham số hoặc kiểu trả về dùng chung 1 kiểu | Tham số kiểu `<T>` | `<T> Optional<T> firstOf(List<T> list)` |
| Vừa đọc vừa ghi trên cùng một collection | Đúng `List<T>` (không wildcard) | `<T> void reverseInPlace(List<T> list)` |
| Kiểu trả về của method | Không nên trả wildcard | Trả `List<Product>`, đừng trả `List<? extends Product>` |

**Góc nhìn thiết kế (Java erasure so với C# reified generics):** Java đánh đổi khả năng giữ kiểu lúc chạy (không có `new T()`, không có `List<int>` nguyên thủy — phải boxing sang `List<Integer>`, không dùng `instanceof List<String>`) để đổi lấy tương thích nhị phân hoàn toàn với hàng triệu dòng code viết trước Java 5 mà không phải nhân đôi bộ Collections Framework như C#.

Cây quyết định nhanh trước khi thêm `<T>` hoặc wildcard vào code:

```text
Class/method chỉ dùng cho 1 kiểu cụ thể?       -> Không cần generic (YAGNI)
Cần liên kết kiểu giữa đầu vào và đầu ra?      -> Dùng type parameter <T>
Tham số chỉ đọc (Producer)?                    -> Dùng ? extends T
Tham số chỉ ghi (Consumer)?                    -> Dùng ? super T
Vừa đọc vừa ghi cùng collection?               -> Dùng đúng T
Cần đọc JSON / HTTP trả List<Dto>?             -> Dùng TypeReference / ParameterizedTypeReference
```

## 6. Checklist khi Review PR

Năm điểm kiểm tra nhanh mỗi khi thấy code đụng tới Generics trong PR:

- **Có raw type (`List`, `Map`, `Class`) hoặc `var x = new ArrayList<>()` không?** Nếu có, yêu cầu ghi rõ kiểu hoặc dùng wildcard `?` — đặc biệt tránh `var` ghép với diamond rỗng.
- **Có dùng `List.class` / `Map.class` khi gọi Jackson `readValue` hoặc `RestClient` không?** Bắt buộc chuyển sang `TypeReference<...>` hoặc `ParameterizedTypeReference<...>`.
- **Method chỉ đọc/chỉ ghi collection có đang đóng chặt `List<Base>` thay vì PECS không?** Đề xuất `? extends` / `? super` cho các hàm tiện ích hoặc API dùng chung nhiều nơi (nhưng tránh đặt wildcard ở kiểu trả về).
- **Có `@SuppressWarnings("unchecked")` ở cấp method/class không?** Yêu cầu thu hẹp xuống đúng dòng biến cần thiết kèm comment chứng minh an toàn.
- **Method `@Bean` trả về generic interface có bị khai báo raw type hoặc trả lambda ẩn kiểu không?** Kiểm tra lại để chắc chắn Spring DI phân giải đúng generic type lúc khởi động.

## 7. Góc phỏng vấn

Phỏng vấn Middle/Senior Java ít hỏi cú pháp `List<T>` mà thường đào thẳng vào **type erasure**, **invariance** và tình huống vỡ code lúc chạy với Jackson hoặc Spring.

:::interview "Type erasure là gì? Nó gây ra những giới hạn nào trong Java?"
**Trả lời thực chiến:**
- **Bản chất:** `javac` kiểm tra an toàn kiểu lúc biên dịch, sau đó xóa tham số kiểu (thay bằng `Object` hoặc kiểu bound), tự chèn phép ép kiểu lúc đọc, và sinh synthetic **bridge method** để giữ nguyên đa hình. Mục đích chính là tương thích ngược với code trước Java 5.
- **Hệ quả thực tế:** Không viết được `new T()`, không tạo mảng generic `new T[10]`, không kiểm tra `instanceof List<String>`, không overload `f(List<String>)` cùng `f(List<Integer>)`, và không có field `static T`. Trong dự án thật, Jackson không thể deserialize `List<OrderDto>` chỉ từ `List.class` mà phải dùng `new TypeReference<List<OrderDto>>() {}`.

**Follow-up hay gặp:**
- *"Vì sao `TypeReference` của Jackson vẫn biết `List<OrderDto>` nếu Java đã xóa kiểu?"* → Erasure xóa kiểu trên object và biến cục bộ, nhưng vẫn lưu metadata trong thuộc tính `Signature` của file `.class` cho khai báo class cha, field và chữ ký method. Cặp `{}` tạo class con ẩn danh kế thừa `TypeReference<List<OrderDto>>`, nên Jackson đọc lại được bằng `getGenericSuperclass()`.
- *"Không viết được `new T()` thì xử lý thế nào trong dự án thật?"* → Ưu tiên truyền `Supplier<T>` (ví dụ `Order::new`) để compiler kiểm tra được; chỉ dùng `Class<T>` + reflection khi tích hợp framework bắt buộc.

**Bị trừ điểm:** Nói "mọi thông tin generic đều biến mất khỏi file `.class`" (không giải thích được Jackson/Hibernate/Spring DI), hoặc không nhắc lý do tương thích ngược.
:::

:::interview "`List<Object>`, `List<?>`, `List<? extends T>` và `List<? super T>` khác nhau thế nào? Giải thích quy tắc PECS."
**Trả lời thực chiến:**
- **Tính bất biến:** `List<String>` không phải kiểu con của `List<Object>`. Nếu cho phép, ta có thể gán `List<String>` sang `List<Object>`, chèn `Integer` vào rồi làm nổ `ClassCastException` ở nơi giữ tham chiếu `List<String>`.
- **So sánh 4 dạng:**
  - `List<Object>`: chỉ nhận đúng `List<Object>`, thêm/đọc mọi object.
  - `List<?>`: nhận list mọi kiểu, chỉ đọc ra `Object`, không thêm được (trừ `null`).
  - `List<? extends T>`: nhận `T` hoặc lớp con; đọc ra `T`, không thêm được (trừ `null`).
  - `List<? super T>`: nhận `T` hoặc lớp cha; thêm được `T` và lớp con, đọc ra `Object`.
- **PECS:** Nhìn từ bên trong method — tham số cung cấp dữ liệu (**Producer**) dùng `? extends T`, tham số nhận dữ liệu (**Consumer**) dùng `? super T`, vừa đọc vừa ghi dùng đúng `T` (ví dụ `Collections.copy(List<? super T> dest, List<? extends T> src)`).

**Follow-up hay gặp:**
- *"Vì sao mảng Java cho phép `String[]` gán sang `Object[]` còn Generics thì cấm?"* → Mảng được thiết kế hiệp biến từ Java 1.0 (trước khi có Generics) và mang theo thông tin kiểu lúc chạy nên JVM ném `ArrayStoreException` khi ghi sai. Generics không mang kiểu lúc chạy nên phải chặn bằng invariance ngay lúc biên dịch.
- *"Bridge method là gì và bạn nhận ra nó lúc debug thế nào?"* → Là method `synthetic` do `javac` sinh (ví dụ `compare(Object, Object)` gọi `compare(Order, Order)`) để giữ override sau erasure. Lúc debug, stack trace sẽ hiện hai dòng cùng tên method trong cùng một class khi `ClassCastException` xảy ra ở phép ép kiểu tự sinh.

**Bị trừ điểm:** Khẳng định `List<Object>` là kiểu cha của `List<String>`, hoặc không giải thích được vì sao không thể gọi `add(...)` trên `List<? extends T>`.
:::

## Key takeaways

- Generics chỉ kiểm tra kiểu lúc biên dịch rồi xóa kiểu (type erasure); lúc chạy chỉ còn kiểu thô, phép ép kiểu tự sinh và bridge method.
- Erasure cấm `new T()`, mảng generic và `instanceof List<String>`; thông tin generic chỉ còn ở bytecode `Signature` (nền tảng của Jackson `TypeReference` và Spring DI).
- Generics bất biến (`List<Dog>` không phải `List<Animal>`) để chặn lỗi kiểu từ lúc build, khác với mảng hiệp biến báo lỗi muộn lúc chạy.
- Áp dụng PECS theo góc nhìn bên trong method: Producer dùng `? extends T`, Consumer dùng `? super T`, vừa đọc vừa ghi dùng đúng `T`.
- Tránh raw type và `var x = new ArrayList<>()`; bật `-Xlint:unchecked,rawtypes` trên CI và không đặt `@SuppressWarnings("unchecked")` trên cả class.
