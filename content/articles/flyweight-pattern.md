---
id: art-flyweight-pattern
slug: flyweight-pattern
title: "Flyweight pattern: dùng chung object nhỏ để tiết kiệm bộ nhớ"
summary: "Flyweight dùng chung object bất biến giống nhau thay vì tạo mới: intrinsic và extrinsic state, Integer cache và String interning, khi nào đáng làm, cách đo bằng heap dump, và bẫy khoá trên object dùng chung."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 17
tags: [flyweight, structural, memory, interning, integer-cache, immutable]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-56, q-design-pattern-57]
relatedArticles: [singleton-pattern, factory-method-pattern, proxy-pattern]
---

Một catalog 5 triệu biến thể sản phẩm, mỗi biến thể có 6 thuộc tính như "Màu: Đen", "Size: M". Nếu mỗi thuộc tính là một object riêng, bộ nhớ chứa 30 triệu object, trong khi số giá trị **khác nhau** chỉ vài nghìn. Flyweight là pattern dùng chung những object bất biến giống hệt nhau thay vì tạo bản mới mỗi lần. Ít người viết Flyweight tường minh, nhưng ai cũng dùng nó mỗi ngày qua `Integer.valueOf()` và chuỗi hằng; phỏng vấn hay hỏi nó qua đúng những ví dụ đó.

## 1. Tổng quan: Flyweight là gì và tại sao cần

Mục này trả lời: khi nào số lượng object trở thành vấn đề, và Flyweight giảm nó ra sao.

### 1.1 Vấn đề cần giải quyết

Dịch vụ tìm kiếm của **ShopNow** nạp toàn bộ catalog vào bộ nhớ để lọc nhanh: 5 triệu biến thể, mỗi biến thể 6 thuộc tính. Mỗi thuộc tính là một object `Attribute(name, value)` với hai `String`, tạo mới khi đọc từ database. Heap dump cho thấy 30 triệu object `Attribute` và 60 triệu `String` chiếm khoảng 3,5 GB (số liệu minh hoạ), trong khi chỉ có khoảng 4.000 cặp tên–giá trị khác nhau. Pod bị `OOMKilled` mỗi lần catalog lớn thêm.

### 1.2 Flyweight là gì

**Flyweight** là pattern **chia sẻ** các object nhỏ, bất biến, giống nhau thay vì tạo mới. Trạng thái của object được chia làm hai phần:

- **Intrinsic state**: phần giống nhau, có thể chia sẻ, nằm **trong** flyweight ("Màu: Đen").
- **Extrinsic state**: phần riêng của từng ngữ cảnh, **không** nằm trong flyweight mà được truyền vào khi cần (biến thể nào đang dùng thuộc tính này).

Một **flyweight factory** giữ kho các flyweight và trả về object có sẵn thay vì tạo mới.

Hình dung con dấu chữ trong nhà in cổ: không ai khắc riêng một con chữ "a" cho mỗi lần chữ "a" xuất hiện; cả trang dùng chung vài con chữ "a", còn **vị trí** trên trang là thông tin riêng của từng lần dùng. Phép so sánh dừng ở chỗ: con chữ thật bị mòn khi dùng chung; flyweight bất biến thì không.

```text
 Không có Flyweight                     Có Flyweight
 variant1 -> Attribute("Màu","Đen")     variant1 --+
 variant2 -> Attribute("Màu","Đen")     variant2 --+--> Attribute("Màu","Đen") (một object)
 variant3 -> Attribute("Màu","Đen")     variant3 --+
 30 triệu object                        ~4.000 object + 30 triệu tham chiếu
```

### 1.3 Dùng để làm gì

- Giá trị lặp lại rất nhiều lần trong bộ nhớ: thuộc tính sản phẩm, mã tiền tệ, mã vùng, đơn vị.
- Trong JDK: `Integer.valueOf()` dùng lại object cho -128 tới 127 (tương tự `Long`, `Short`, `Byte`, `Character`); `Boolean.valueOf()`; chuỗi hằng trong mã nguồn được intern; `String.intern()`.
- Kết hợp với static factory: `Money.of(0, "VND")` trả về một instance dùng chung.

### 1.4 Vì sao chọn Flyweight (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tạo mới mỗi lần | Đơn giản | Hàng triệu bản trùng nhau | Số lượng nhỏ |
| **Flyweight factory** | Bộ nhớ theo số giá trị **khác nhau** | Một bước tra cứu; object phải bất biến | Rất nhiều object, ít giá trị khác nhau |
| Thay object bằng mã số (`int`) | Nhỏ nhất | Mất kiểu, khó đọc | Cấu trúc dữ liệu chuyên dụng, hiệu năng cực cao |

**Khi nào không nên dùng:**

- Chưa đo thấy vấn đề bộ nhớ: Flyweight thêm độ phức tạp cho một tối ưu có thể không cần.
- Object mutable: chia sẻ object mutable là lỗi, không phải tối ưu.
- Số giá trị khác nhau gần bằng số object: không có gì để chia sẻ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Singleton pattern](singleton-pattern), [Factory Method](factory-method-pattern) (static factory).

- **Mục 2**: thuật ngữ (intrinsic, extrinsic, interning).
- **Mục 3**: Integer cache, flyweight factory cho thuộc tính sản phẩm (có sơ đồ động).
- **Mục 4**: cài đặt, đo trước và sau.
- **Mục 5**: bẫy: so sánh bằng `==`, khoá đồng bộ trên object dùng chung, kho không giới hạn.
- **Mục 6–7**: so sánh và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Flyweight** | Object bất biến được chia sẻ | `Attribute("Màu", "Đen")` |
| **Intrinsic state** | Trạng thái chung, nằm trong flyweight | Tên và giá trị thuộc tính |
| **Extrinsic state** | Trạng thái riêng từng ngữ cảnh, truyền vào khi cần | Biến thể đang dùng thuộc tính |
| **Flyweight factory** | Kho trả về flyweight có sẵn hoặc tạo mới một lần | `Attributes.of(name, value)` |
| **Interning** | Thay các bản trùng bằng một bản chuẩn duy nhất | `String.intern()` |
| **Retained size** | Bộ nhớ được giải phóng nếu object bị thu hồi; đo trong heap dump | Công cụ Eclipse MAT |

**Mô hình tư duy:** bộ nhớ của Flyweight tỉ lệ với **số giá trị khác nhau**, không với **số lần dùng**. Tối ưu chỉ đáng khi hai con số này chênh nhau hàng trăm, hàng nghìn lần.

## 3. Cơ chế hoạt động

### 3.1 Integer cache: Flyweight trong JDK

```flow
title: Integer.valueOf: dùng lại object trong khoảng -128..127
actors: Code, Integer.valueOf, IntegerCache
Code -> Integer.valueOf: valueOf(100) | Autoboxing (Integer x = 100) cũng gọi valueOf.
Integer.valueOf -> IntegerCache: 100 nằm trong -128..127?
IntegerCache --> Integer.valueOf: có: trả object dựng sẵn lúc khởi động | Không tạo object mới.
Integer.valueOf --> Code: Integer@A (dùng chung)
Code -> Integer.valueOf: valueOf(1000)
Integer.valueOf -> Integer.valueOf: ngoài khoảng cache: new Integer(1000) | Mỗi lần gọi một object mới.
Integer.valueOf --> Code: Integer@B (mới)
note: Vì thế Integer 100 == 100 là true, còn 1000 == 1000 là false
```

Giới hạn trên của cache chỉnh được bằng tuỳ chọn JVM `-XX:AutoBoxCacheMax`, giới hạn dưới cố định là -128.

### 3.2 Flyweight factory cho thuộc tính sản phẩm

```flow
title: Nạp catalog: thuộc tính trùng dùng chung một object
actors: CatalogLoader, Attributes (factory), Kho flyweight
CatalogLoader -> Attributes (factory): of("Màu", "Đen") cho biến thể 1
Attributes (factory) -> Kho flyweight: tìm key Màu=Đen
Kho flyweight --> Attributes (factory): chưa có
Attributes (factory) -> Kho flyweight: lưu Attribute(Màu, Đen) | Tạo đúng một lần.
Attributes (factory) --> CatalogLoader: Attribute@1
CatalogLoader -> Attributes (factory): of("Màu", "Đen") cho biến thể 2..1.200.000
Attributes (factory) -> Kho flyweight: tìm key Màu=Đen
Kho flyweight --> Attributes (factory): Attribute@1 | Mọi biến thể màu đen trỏ tới cùng object.
note: Biến thể nào dùng thuộc tính là extrinsic state: nằm ở biến thể, không ở Attribute
```

### 3.3 Khi nào chia sẻ được, và tiết kiệm bao nhiêu

Flyweight chia trạng thái của object thành hai phần: **intrinsic** (dùng chung được, không phụ thuộc ngữ cảnh: tên và giá trị thuộc tính) và **extrinsic** (riêng của từng nơi dùng: biến thể nào, giá bao nhiêu). Chỉ phần intrinsic nằm trong flyweight. Pattern chỉ đáng dùng khi đủ bốn điều kiện:

1. **Rất nhiều object** cùng loại (hàng triệu).
2. **Phần lớn trạng thái lặp lại** giữa chúng (1,2 triệu biến thể nhưng chỉ vài nghìn tổ hợp thuộc tính khác nhau).
3. **Flyweight bất biến**: một nơi sửa "Màu = Đen" thành "Màu = Đỏ" thì mọi biến thể đều đổi theo.
4. **Không ai dựa vào danh tính** của từng object (không dùng object làm khoá khoá đồng bộ, không phân biệt bằng `==`).

Ước lượng tiết kiệm (HotSpot 64-bit, nén con trỏ, rút gọn): một `Attribute` (record hai tham chiếu) tốn 24 byte; hai `String` ngắn như "Màu", "Đen" mỗi chuỗi khoảng 24 byte cho object cộng 16–24 byte cho mảng byte bên trong. Mỗi thuộc tính không chia sẻ vì vậy tốn khoảng **100–120 byte**. 30 triệu thuộc tính là khoảng 3 GB; chia sẻ còn khoảng 4.000 object, cộng 30 triệu tham chiếu 4 byte trong danh sách của các biến thể (khoảng 120 MB). Phần lớn tiết kiệm đến từ việc bỏ các chuỗi trùng lặp.

Cái giá của việc chia sẻ:

- **Mỗi lần tạo phải tra kho**: tính hash và so sánh `equals`, đắt hơn một lần `new` đơn thuần. Đáng khi object sống lâu (catalog nạp một lần, dùng cả ngày), không đáng cho object tạm thời trong mỗi request.
- **Kho dùng tham chiếu mạnh giữ object sống mãi**: không giới hạn kích thước thì kho là một rò rỉ bộ nhớ khi dữ liệu đầu vào đa dạng (người bán tự nhập giá trị thuộc tính tuỳ ý). Mục 4.1 giới hạn số phần tử; mục 4.4 dùng tham chiếu yếu.
- **`String.intern()`** là flyweight có sẵn của JVM cho chuỗi: bảng chuỗi nằm trong heap từ Java 7, được GC dọn khi không còn ai dùng; kích thước bảng băm chỉnh bằng `-XX:StringTableSize`. Gọi `intern()` cho mọi chuỗi đầu vào làm bảng phình to và chậm; chỉ dùng cho tập giá trị có giới hạn.

### 3.4 Flyweight, cache và object pool

Ba kỹ thuật "dùng lại object" hay bị lẫn:

| | Flyweight | Cache | Object pool |
|---|---|---|---|
| Thứ được dùng lại | Object **bất biến** | **Kết quả** của một phép tính đắt | Object **có thể thay đổi**, đắt khi tạo |
| Dùng chung đồng thời | Có, bởi mọi nơi cùng lúc | Có | **Không**: mượn độc quyền rồi trả |
| Ví dụ | `Integer.valueOf`, `Attribute` | Báo giá vận chuyển 5 phút (bài Decorator) | Connection pool (HikariCP), pool thread |
| Mục tiêu | Giảm bộ nhớ | Giảm thời gian tính | Giảm chi phí tạo, giới hạn tài nguyên |

Pool cho object rẻ khi tạo (DTO, buffer nhỏ) thường làm chậm hơn: GC hiện đại thu hồi object sống ngắn gần như miễn phí, còn pool thêm đồng bộ và rủi ro trả object bẩn.

## 4. Sử dụng trong thực tế

### 4.1 Flyweight bất biến và factory

Để ý `Attribute` là `record` (bất biến) và constructor không được gọi trực tiếp từ ngoài factory theo quy ước.

```java
public record Attribute(String name, String value) {}

public final class Attributes {
    private static final ConcurrentHashMap<Attribute, Attribute> POOL = new ConcurrentHashMap<>();
    private static final int MAX_DISTINCT = 100_000;

    private Attributes() {}

    public static Attribute of(String name, String value) {
        Attribute candidate = new Attribute(name, value);
        Attribute existing = POOL.get(candidate);
        if (existing != null) return existing;
        if (POOL.size() >= MAX_DISTINCT) return candidate;     // kho đầy: không chia sẻ, không rò rỉ
        Attribute prev = POOL.putIfAbsent(candidate, candidate);
        return prev != null ? prev : candidate;
    }
}
```

Object `candidate` tạm thời chết ngay sau lời gọi nếu đã có bản chuẩn; GC thu hồi rất rẻ các object sống ngắn như vậy. Giới hạn `MAX_DISTINCT` chặn trường hợp dữ liệu bất thường (ví dụ trường "ghi chú" tự do bị đưa nhầm vào thuộc tính) làm kho phình vô hạn.

### 4.2 Extrinsic state ở object dùng flyweight

Biến thể sản phẩm giữ tham chiếu tới flyweight; thông tin riêng (mã SKU, giá, tồn kho) nằm ở biến thể:

```java
public record Variant(String sku, long price, int stock, List<Attribute> attributes) {
    public Variant {
        attributes = List.copyOf(attributes);
    }
    public boolean matches(Attribute filter) { return attributes.contains(filter); }
}

// Khi nạp:
List<Attribute> attrs = row.attributes().stream()
    .map(a -> Attributes.of(a.name(), a.value()))
    .toList();
variants.add(new Variant(row.sku(), row.price(), row.stock(), attrs));
```

### 4.3 Đo trước khi tối ưu

Flyweight là tối ưu hiệu năng, nên phải có số đo:

1. Lấy heap dump trên môi trường có dữ liệu thật (`jcmd <pid> GC.heap_dump`), mở bằng Eclipse MAT hoặc VisualVM.
2. Xem histogram: class nào có nhiều instance nhất, retained size bao nhiêu; dùng tính năng tìm chuỗi/object trùng lặp.
3. Áp Flyweight, đo lại cùng dữ liệu. Với ví dụ ShopNow (số liệu minh hoạ), 30 triệu `Attribute` còn khoảng 4.000, heap giảm từ 3,5 GB xuống dưới 1 GB; phần còn lại là 30 triệu **tham chiếu** trong các danh sách.

Riêng chuỗi trùng lặp, bộ thu gom G1 có tuỳ chọn `-XX:+UseStringDeduplication` tự gộp mảng ký tự của các `String` giống nhau, không cần sửa code; đáng thử trước khi tự viết interning cho chuỗi.

### 4.4 Kho flyweight không giữ object sống mãi

Kho ở mục 4.1 dùng giới hạn cứng: quá 100.000 giá trị thì ngừng chia sẻ. Một cách khác là kho giữ **tham chiếu yếu**: object chỉ ở trong kho khi còn ai đó ngoài kho dùng nó, và tự biến mất khi không còn ai dùng (bài GC cơ bản, mục loại tham chiếu). Thư viện Guava có sẵn:

```java
public final class Attributes {
    private static final Interner<Attribute> INTERNER = Interners.newWeakInterner();
    private Attributes() {}

    public static Attribute of(String name, String value) {
        return INTERNER.intern(new Attribute(name.strip(), value.strip()));   // chuẩn hoá trước khi tra
    }
}
```

Các điểm quyết định:

1. **Kho yếu không rò rỉ**: thuộc tính của sản phẩm đã ngừng bán được GC thu hồi khỏi kho khi biến thể cuối cùng dùng nó bị bỏ.
2. **Chuẩn hoá trước khi tra** (`strip`, có thể cả chữ hoa chữ thường): "Đen" và "Đen " là hai khoá khác nhau, làm giảm tỉ lệ chia sẻ.
3. **Tập giá trị nhỏ, cố định, biết trước** (kích cỡ S, M, L, XL) thì không cần kho nào: một `enum` chính là flyweight được JVM tạo sẵn, mỗi giá trị một object duy nhất.
4. Kho yếu tốn thêm chút chi phí cho GC (phải xử lý tham chiếu yếu); với vài nghìn phần tử, chi phí này không đáng kể.

### 4.5 Đo hiệu quả bằng test

Tối ưu bộ nhớ dễ bị vô hiệu bởi một thay đổi nhỏ (ai đó tạo `new Attribute(...)` trực tiếp thay vì qua `Attributes.of`). Một test đo bằng thư viện JOL giữ lại con số:

```java
class AttributeSharingTest {

    @Test
    void variantsShareAttributeInstances() {
        List<Variant> variants = IntStream.range(0, 100_000)
                .mapToObj(i -> new Variant("SKU-" + i, 199_000, 5,
                        List.of(Attributes.of("Màu", i % 2 == 0 ? "Đen" : "Trắng"),
                                Attributes.of("Kích cỡ", "M"))))
                .toList();

        long distinct = variants.stream()
                .flatMap(v -> v.attributes().stream())
                .map(System::identityHashCode)                      // đếm theo danh tính object, không theo equals
                .distinct().count();
        assertThat(distinct).isEqualTo(3);                          // Đen, Trắng, M: ba object duy nhất

        long bytes = GraphLayout.parseInstance(variants).totalSize();
        assertThat(bytes).isLessThan(30_000_000);                   // ngưỡng rút ra từ lần đo đầu, có biên an toàn
    }
}
```

Dòng đếm `identityHashCode` kiểm tra đúng điều Flyweight hứa: các biến thể **dùng chung object**, không chỉ có giá trị bằng nhau. (`identityHashCode` có thể trùng giữa hai object khác nhau trong trường hợp hiếm; với test nhỏ như trên, có thể dùng `Collections.newSetFromMap(new IdentityHashMap<>())` để đếm chính xác tuyệt đối.) Ngưỡng bộ nhớ lấy từ lần đo đầu tiên kèm biên an toàn, để test không hỏng vì thay đổi nhỏ của JVM nhưng vẫn bắt được việc mất chia sẻ (bộ nhớ tăng nhiều lần).

## 5. Bẫy thường gặp và sự cố

### 5.1 So sánh wrapper bằng `==`

- **Triệu chứng:** `order.quantity() == limit` đúng trong test (giá trị nhỏ) và sai trên production (số lượng 500).
- **Nguyên nhân:** hai `Integer` ngoài khoảng cache là hai object khác nhau; `==` so tham chiếu.
- **Cách sửa:** so sánh wrapper bằng `equals()` hoặc unbox về kiểu nguyên thuỷ.

### 5.2 Khoá đồng bộ trên object dùng chung

- **Triệu chứng:** hai luồng xử lý không liên quan chặn lẫn nhau; deadlock khó giải thích.
- **Nguyên nhân:** `synchronized` trên một flyweight (một `Integer` nhỏ, một chuỗi hằng). Vì object được chia sẻ toàn JVM, mọi đoạn code khác khoá trên cùng giá trị đều dùng **cùng một khoá**.

```flow
title: Hai module vô tình dùng chung một khoá vì Integer cache
actors: Module tồn kho, Integer 7 (dùng chung), Module điểm thưởng
Module tồn kho -> Integer 7 (dùng chung): synchronized(warehouseId = 7) | Tưởng là khoá riêng cho kho số 7.
Module điểm thưởng -> Integer 7 (dùng chung): synchronized(tierId = 7) | Cũng nhận đúng object Integer@7 từ cache.
note Module điểm thưởng: chờ, dù không liên quan gì tới kho
Integer 7 (dùng chung) --> Module tồn kho: giữ khoá trong 2 giây gọi API
Integer 7 (dùng chung) --> Module điểm thưởng: mới được chạy | Độ trễ lan từ module này sang module kia.
```

- **Cách sửa:** khoá trên object riêng, `private final Object lock = new Object()`; khoá theo key thì dùng một map khoá riêng (hoặc khoá phân tán), không khoá trên chính giá trị.

### 5.3 Kho flyweight không giới hạn

- **Triệu chứng:** bộ nhớ tăng dần, không bao giờ giảm.
- **Nguyên nhân:** kho giữ mọi giá trị từng gặp, kể cả giá trị chỉ xuất hiện một lần.
- **Cách sửa:** giới hạn số phần tử như mục 4.1; chỉ intern trường có ít giá trị khác nhau; với `String.intern()`, nhớ rằng bảng chuỗi của JVM có kích thước riêng (`-XX:StringTableSize`) và intern hàng triệu chuỗi khác nhau làm chậm.

:::pitfall Flyweight mutable
Chia sẻ một object rồi có người gọi setter trên nó thì mọi nơi đang dùng đều đổi theo. Flyweight bắt buộc bất biến; dùng `record` với thành phần bất biến.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Flyweight | Singleton | Cache (caching proxy) |
|---|---|---|---|
| Số instance | Một cho **mỗi giá trị** khác nhau | Một cho cả class | Một kết quả cho mỗi khoá |
| Mục đích | Tiết kiệm bộ nhớ | Một điểm truy cập dùng chung | Tránh tính lại / gọi lại |
| Object | Bất biến, nhỏ | Bất kỳ | Kết quả tính toán |

```text
Hàng triệu object, vài nghìn giá trị khác nhau, đã đo thấy tốn bộ nhớ?  -> Flyweight factory
Chuỗi trùng lặp nhiều, dùng G1?                                          -> thử UseStringDeduplication trước
Object mutable?                                                          -> không dùng Flyweight
Chưa đo?                                                                 -> đo trước
```

## 7. Góc phỏng vấn

:::interview "Flyweight là gì? Intrinsic và extrinsic state khác nhau thế nào? Ví dụ trong JDK."
Flyweight chia sẻ các object nhỏ, bất biến, giống nhau thay vì tạo mới; một factory trả về bản có sẵn. Intrinsic: phần chung nằm trong flyweight (tên và giá trị thuộc tính); extrinsic: phần riêng từng ngữ cảnh, truyền vào hoặc giữ ở object dùng flyweight (biến thể nào). JDK: `Integer.valueOf` cache -128..127, `Boolean.valueOf`, chuỗi hằng được intern. Điểm cộng: nêu hệ quả `==` với `Integer` và yêu cầu bất biến. Bị trừ điểm: nhầm Flyweight với Singleton.
:::

:::interview "Khi nào Flyweight hay interning đáng làm? Đo thế nào, có bẫy gì?"
Khi heap dump cho thấy rất nhiều instance của một class nhỏ mà số giá trị khác nhau ít hơn hàng trăm lần. Đo bằng heap dump (Eclipse MAT: histogram, chuỗi trùng lặp), áp dụng, đo lại trên cùng dữ liệu. Với chuỗi, thử `-XX:+UseStringDeduplication` của G1 trước. Bẫy: kho không giới hạn thành rò rỉ, `String.intern()` hàng loạt làm chậm, `synchronized` trên flyweight dùng chung khoá với code không liên quan, so wrapper bằng `==`.
:::

## Key takeaways

- Flyweight chia sẻ object nhỏ, bất biến; bộ nhớ tỉ lệ với số giá trị khác nhau, không với số lần dùng.
- Intrinsic state nằm trong flyweight; extrinsic state nằm ở nơi dùng hoặc được truyền vào.
- Integer.valueOf, Boolean.valueOf và chuỗi hằng là Flyweight trong JDK; vì thế không so wrapper bằng ==.
- Không synchronized trên object dùng chung như Integer nhỏ hay chuỗi hằng.
- Đo bằng heap dump trước và sau; kho flyweight phải có giới hạn.
