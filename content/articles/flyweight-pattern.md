---
id: art-flyweight-pattern
slug: flyweight-pattern
title: "Flyweight pattern: dùng chung object nhỏ để tiết kiệm bộ nhớ"
summary: "Cách dùng Flyweight giảm hàng GB heap cho triệu object lặp lại: tách intrinsic/extrinsic state, Integer cache và String interning trong JVM, đo trước bằng heap dump/JOL, G1 String Deduplication và bẫy synchronized."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 18
tags: [flyweight, structural, memory, interning, integer-cache, immutable]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-56, q-design-pattern-57]
relatedArticles: [singleton-pattern, factory-method-pattern, proxy-pattern]
---

Dịch vụ tìm kiếm nạp 5 triệu biến thể sản phẩm vào RAM, mỗi biến thể có 6 thuộc tính như `"Màu: Đen"`, `"Size: M"`. Tạo object mới cho từng dòng khiến heap phình hơn 3,5 GB và pod liên tục `OOMKilled`, dù thực tế toàn bộ sàn chỉ có khoảng 4.000 cặp thuộc tính khác nhau. **Flyweight** giải quyết bài toán này bằng cách chia sẻ các object nhỏ, bất biến — và ngay cả khi bạn hiếm khi tự viết Flyweight, bạn vẫn đang dùng nó mỗi ngày qua `Integer.valueOf()` và String Pool kèm những cái bẫy cực hiểm về `==` và `synchronized`.

*(Đã nắm khái niệm Intrinsic/Extrinsic và `IntegerCache`? Bạn có thể đi thẳng xuống Mục 2–4 để xem cách tính toán heap, so sánh bounded pool với Guava `WeakInterner`, đo bằng Eclipse MAT/JOL và sự cố deadlock do khoá nhầm flyweight.)*

## 1. Bài toán thực tế và bản chất của Flyweight

### 1.1 Nỗi đau `OOMKilled` vì 30 triệu object trùng giá trị

Dịch vụ catalog in-memory của **ShopNow** đọc 5 triệu biến thể từ database lúc khởi động để lọc tìm kiếm dưới 10 ms. Code nạp dữ liệu ban đầu viết hoàn toàn bình thường nhưng lại là sát thủ bộ nhớ:

```java
// TRƯỚC KHI DÙNG FLYWEIGHT: 5 triệu biến thể × 6 thuộc tính = 30 triệu object trùng nhau
List<Variant> variants = new ArrayList<>(5_000_000);
for (VariantRow row : dbRows) {
    List<Attribute> attrs = row.rawAttributes().stream()
        .map(a -> new Attribute(a.name(), a.value())) // tạo mới liên tục dù giá trị y hệt!
        .toList();
    variants.add(new Variant(row.sku(), row.price(), row.stock(), attrs));
}
```

Khi chụp heap dump trên môi trường staging, 30 triệu instance `Attribute` và 60 triệu `String` nội bộ chiếm khoảng **3,5 GB** RAM (số liệu minh hoạ). Phép tính trên HotSpot 64-bit (bật Compressed Oops) giải thích ngay lý do: một `Attribute` (record hai tham chiếu) tốn 24 byte, cộng hai `String` ngắn (~40–48 byte mỗi chuỗi gồm header + `byte[]`) thành **~100–120 byte/thuộc tính** × 30 triệu ≈ 3–3,6 GB — trong khi số cặp tên–giá trị **khác nhau** chỉ vỏn vẹn 4.000!

### 1.2 Bản chất và mô hình tư duy

**Flyweight** chia sẻ các object nhỏ, **bất biến** có nội dung giống nhau thay vì cấp phát bản mới mỗi lần. Để chia sẻ được, trạng thái của đối tượng được tách thành hai phần rõ ràng:

- **Intrinsic state (trạng thái nội tại):** phần giống nhau, bất biến, dùng chung được và nằm **bên trong** flyweight (ví dụ `Attribute("Màu", "Đen")`).
- **Extrinsic state (trạng thái ngoại tại):** phần riêng của từng ngữ cảnh, **không** lưu trong flyweight mà nằm ở đối tượng gọi hoặc truyền vào lúc chạy (ví dụ `sku`, `price`, `stock` của từng `Variant`).

Một **Flyweight Factory** đóng vai trò kho chuẩn hoá (**interning**): tra cứu xem giá trị đã tồn tại chưa — có thì trả lại đúng tham chiếu cũ, chưa có thì tạo một lần rồi giữ lại.

```text
  Không có Flyweight                Có Flyweight (dùng chung)
  v1 -> Attribute("Màu", "Đen")     v1 --+
  v2 -> Attribute("Màu", "Đen")     v2 --+--> Attribute("Màu", "Đen")
  v3 -> Attribute("Màu", "Đen")     v3 --+    (1 object duy nhất)

  30 triệu object (~3,5 GB)         ~4.000 object + 30M ref (~120 MB)
```

Mô hình tư duy rất rõ: **bộ nhớ khi dùng Flyweight tỉ lệ với số giá trị khác nhau (cardinality), không tỉ lệ với số lần sử dụng.** Flyweight chỉ đáng làm khi hai con số này chênh nhau hàng trăm đến hàng nghìn lần và object sống lâu trong bộ nhớ.

## 2. Flyweight trong JVM (`Integer.valueOf`, String Pool) và Flyweight Factory thực chiến

### 2.1 Cách JVM dùng Flyweight mỗi ngày qua `IntegerCache`

Mỗi khi bạn autoboxing (`Integer x = 100`), trình biên dịch gọi `Integer.valueOf(100)`. JDK cài sẵn một Flyweight Factory gọi là `IntegerCache` cho khoảng **-128 đến 127** (cận dưới cố định -128, cận trên chỉnh được qua cờ JVM `-XX:AutoBoxCacheMax`). Tương tự áp dụng cho `Long`, `Short`, `Byte`, `Character` (0..127), `Boolean.valueOf` và các chuỗi hằng (String literals) trong String Pool:

```flow
title: Integer.valueOf: chia sẻ instance trong -128..127, tạo mới ở ngoài
actors: Code, Integer.valueOf, IntegerCache
Code -> Integer.valueOf: valueOf(100) | Autoboxing Integer x = 100.
Integer.valueOf -> IntegerCache: kiểm tra 100 trong [-128..127]
IntegerCache --> Integer.valueOf: trả Integer@A dựng sẵn lúc nạp class
Integer.valueOf --> Code: Integer@A (dùng chung toàn JVM)
Code -> Integer.valueOf: valueOf(1000)
Integer.valueOf -> Integer.valueOf: ngoài cache -> new Integer(1000)
Integer.valueOf --> Code: Integer@B (object mới mỗi lần gọi)
note: Hệ quả kinh điển: Integer 100 == 100 là true, còn 1000 == 1000 là false
```

### 2.2 Xây Flyweight Factory an toàn (chống memory leak) trong Java 21

Quay lại bài toán catalog 5 triệu biến thể của ShopNow. Luồng nạp dữ liệu đi qua factory `Attributes.of(name, value)` để 1,2 triệu biến thể màu đen trỏ về cùng một instance:

```flow
title: Nạp catalog qua Flyweight Factory: 1,2 triệu biến thể dùng chung 1 object
actors: CatalogLoader, Attributes (Factory), Flyweight Pool
CatalogLoader -> Attributes (Factory): of("Màu", "Đen") cho biến thể 1
Attributes (Factory) -> Flyweight Pool: tìm key ("Màu", "Đen")
Flyweight Pool --> Attributes (Factory): chưa có
Attributes (Factory) -> Flyweight Pool: putIfAbsent -> lưu Attribute@1
Attributes (Factory) --> CatalogLoader: Attribute@1
CatalogLoader -> Attributes (Factory): of("Màu", "Đen") cho biến thể 2..1.200.000
Attributes (Factory) -> Flyweight Pool: tìm key ("Màu", "Đen")
Flyweight Pool --> CatalogLoader: Attribute@1 | Không giữ thêm bản sao mới trên heap.
```

Khi tự cài Flyweight Factory bằng `ConcurrentHashMap`, **bắt buộc phải chặn rò rỉ bộ nhớ** (phòng trường hợp dữ liệu đầu vào bất thường có trường mô tả tự do đẩy hàng triệu giá trị độc nhất vào kho):

```java
// Intrinsic state: bắt buộc bất biến (Java record)
public record Attribute(String name, String value) {}

public final class Attributes {
    private static final ConcurrentHashMap<Attribute, Attribute> POOL =
        new ConcurrentHashMap<>();
    private static final int MAX_DISTINCT = 100_000;

    private Attributes() {}

    public static Attribute of(String name, String value) {
        // Chuẩn hoá khoảng trắng để "Đen" và "Đen " không tạo thành 2 khoá khác nhau
        Attribute candidate = new Attribute(name.strip(), value.strip());
        Attribute existing = POOL.get(candidate);
        if (existing != null) {
            return existing;
        }
        // Kho đầy: trả về object mới không lưu vào kho để chặn memory leak
        if (POOL.size() >= MAX_DISTINCT) {
            return candidate;
        }
        Attribute prev = POOL.putIfAbsent(candidate, candidate);
        return prev != null ? prev : candidate;
    }
}
```

Còn `Variant` giữ **extrinsic state** (`sku`, `price`, `stock`) cùng danh sách tham chiếu bất biến trỏ tới các flyweight:

```java
public record Variant(
    String sku,
    long price,
    int stock,
    List<Attribute> attributes
) {
    public Variant {
        attributes = List.copyOf(attributes);
    }
}
```

Object `candidate` tạo tạm trong `Attributes.of(...)` sẽ chết ngay trong Eden space nếu đã có bản trong `POOL`; các GC hiện đại (G1, ZGC) thu hồi object sống cực ngắn rất rẻ.

### 2.3 Lựa chọn nhẹ hơn và hiện đại hơn trong hệ sinh thái Java

Trước khi tự viết Flyweight Factory bằng `ConcurrentHashMap`, luôn cân nhắc ba phương án có sẵn gọn hơn nhiều:

1. **Tập giá trị nhỏ, cố định biết trước** (ví dụ kích cỡ `S, M, L, XL`, đơn vị tiền tệ chính): dùng **`enum`** của Java. Mỗi hằng `enum` chính là một Flyweight do JVM quản lý sẵn, không cần viết một dòng factory nào.
2. **Dữ liệu có vòng đời động (sản phẩm ngừng bán cần được giải phóng):** dùng **Weak Interner** của Guava (`Interners.newWeakInterner()`). Kho dùng tham chiếu yếu (*weak reference*), nên khi biến thể cuối cùng dùng một thuộc tính bị xoá khỏi RAM, GC tự động dọn thuộc tính đó khỏi kho:

```java
public final class WeakAttributes {
    private static final Interner<Attribute> INTERNER = Interners.newWeakInterner();

    private WeakAttributes() {}

    public static Attribute of(String name, String value) {
        return INTERNER.intern(new Attribute(name.strip(), value.strip()));
    }
}
```

3. **Chỉ bị trùng lặp `String` (không có class bọc phức tạp):** trước khi viết code interning, hãy bật cờ JVM **`-XX:+UseStringDeduplication`** (hỗ trợ trên G1GC từ Java 8u20, ZGC từ Java 18+). GC sẽ tự động trỏ các mảng `byte[]` giống nhau của nhiều `String` sống lâu về cùng một mảng mà không phải sửa dòng code ứng dụng nào.

## 3. Đo đạc thực chiến: Heap Dump, Eclipse MAT và test bằng JOL

Flyweight là tối ưu bộ nhớ — nguyên tắc vàng là **đo trước khi làm, đo lại sau khi làm**, không bao giờ tối ưu theo cảm giác.

### 3.1 Quy trình đo trên dữ liệu thật

1. Chụp heap dump trên môi trường staging có dữ liệu thật: `jcmd <pid> GC.heap_dump /tmp/catalog.hprof`.
2. Mở bằng **Eclipse MAT** (hoặc VisualVM), mở mục Histogram và *Duplicate Strings* để phân biệt rõ hai chỉ số:
   - **Shallow size:** dung lượng bản thân một object (ví dụ `Attribute` chỉ 24 byte).
   - **Retained size:** tổng bộ nhớ sẽ được giải phóng nếu object đó bị thu hồi (gồm cả các `String` và `byte[]` mà chỉ riêng nó giữ). Một class có shallow size nhỏ nhưng retained size hàng GB là ứng viên số một cho Flyweight.
3. Sau khi áp Flyweight, chụp lại heap dump với đúng tập dữ liệu đó để xác nhận mức giảm (ở ví dụ ShopNow minh hoạ: từ 3,5 GB xuống dưới 1 GB).

### 3.2 Unit test giữ vững tối ưu bằng JOL và `IdentityHashMap`

Tối ưu bộ nhớ rất dễ bị phá hỏng ngầm vài tháng sau khi có đồng nghiệp viết `new Attribute(...)` thay vì gọi `Attributes.of(...)`. Viết một unit test kiểm tra **danh tính object** (bằng `IdentityHashMap`) kết hợp đo tổng kích thước đồ thị object bằng **JOL (`GraphLayout`)**:

```java
class AttributeFlyweightTest {
    @Test
    void variantsShareExactSameAttributeInstances() {
        List<Variant> variants = IntStream.range(0, 100_000)
            .mapToObj(i -> new Variant(
                "SKU-" + i,
                199_000,
                5,
                List.of(
                    Attributes.of("Màu", i % 2 == 0 ? "Đen" : "Trắng"),
                    Attributes.of("Kích cỡ", "M")
                )
            ))
            .toList();

        // IdentityHashMap so sánh bằng == để khẳng định thực sự dùng chung instance
        Set<Attribute> distinctRefs = Collections.newSetFromMap(new IdentityHashMap<>());
        variants.forEach(v -> distinctRefs.addAll(v.attributes()));
        assertThat(distinctRefs).hasSize(3);

        long totalBytes = GraphLayout.parseInstance(variants).totalSize();
        assertThat(totalBytes).isLessThan(30_000_000L);
    }
}
```

## 4. Bẫy thường gặp và over-engineering

### 4.1 `synchronized` trên object dùng chung (Integer nhỏ, chuỗi hằng)

- **Triệu chứng:** Hai luồng nghiệp vụ hoàn toàn không liên quan (ví dụ Tồn kho và Điểm thưởng) bỗng nhiên chờ khoá lẫn nhau, tăng độ trễ đột biến hoặc deadlock khó tái hiện.
- **Nguyên nhân:** Dùng `synchronized(warehouseId)` (với `Integer` = 7) hoặc `synchronized("LOCK")`. Vì `Integer` 7 nằm trong `IntegerCache` và `"LOCK"` nằm trong String Pool **dùng chung toàn JVM**, hai module vô tình tranh chấp đúng cùng một monitor lock!

```flow
title: Hai module vô tình dùng chung một lock vì IntegerCache
actors: Module tồn kho, Integer@7 (dùng chung), Module điểm thưởng
Module tồn kho -> Integer@7 (dùng chung): synchronized(warehouseId = 7) | Tưởng là lock riêng cho kho 7.
Module điểm thưởng -> Integer@7 (dùng chung): synchronized(tierId = 7) | Nhận đúng Integer@7 từ cache!
note Module điểm thưởng: Bị block hoàn toàn dù không liên quan gì đến kho
Integer@7 (dùng chung) --> Module tồn kho: giữ lock 2 giây gọi API ngoài
Integer@7 (dùng chung) --> Module điểm thưởng: mới được chạy tiếp | Độ trễ lan chéo giữa 2 module.
```

- **Cách phát hiện:** Rà code (hoặc bật rule SonarQube/ErrorProne) tìm `synchronized` trên kiểu wrapper (`Integer`, `Long`, `Boolean`), `String`, hoặc class flyweight bất biến.
- **Cách sửa:** Luôn khoá trên object riêng `private final Object lock = new Object()`. Nếu cần khoá theo key động, dùng cấu trúc chuyên dụng (như `Striped.lock(...)` của Guava) hoặc khoá phân tán (Redis/DB lock).

### 4.2 So sánh wrapper bằng `==`

- **Triệu chứng:** `order.quantity() == maxLimit` (hai biến `Integer`) pass hết unit test (vì test dùng số 5, 10) nhưng chạy sai logic trên production khi đơn có số lượng 500.
- **Nguyên nhân:** `Integer` trong `[-128..127]` trả về cùng tham chiếu nên `==` vô tình là `true`; ngoài khoảng đó tạo hai object khác nhau nên `==` là `false`.
- **Cách phát hiện:** Bật cảnh báo IDE / SonarQube cho toán tử `==` / `!=` giữa hai kiểu boxed wrapper.
- **Cách sửa:** Luôn dùng `Objects.equals(a, b)` hoặc unbox sang `int`/`long` trước khi so sánh.

### 4.3 Kho Flyweight không giới hạn hoặc lạm dụng `String.intern()`

- **Triệu chứng:** RAM tăng dần đều theo thời gian rồi `OutOfMemoryError`, hoặc CPU chậm dần ở bước tra bảng chuỗi.
- **Nguyên nhân:** Cho phép đưa dữ liệu đầu vào có độ đa dạng cao (như mã đơn, ghi chú tự do của người dùng) vào `ConcurrentHashMap` không giới hạn hoặc gọi `.intern()` bừa bãi. Bảng String Pool của JVM (nằm trong heap từ Java 7, chỉnh cỡ bằng `-XX:StringTableSize`) sẽ bị xung đột hash nặng nếu nhồi hàng triệu chuỗi độc nhất.
- **Cách phát hiện:** Theo dõi kích thước `POOL.size()` qua Micrometer metric hoặc kiểm tra bảng StringTable bằng `jcmd <pid> VM.stringtable`.
- **Cách sửa:** Chỉ intern các trường có cardinality thấp; luôn đặt giới hạn `MAX_DISTINCT` hoặc dùng `WeakInterner` (Guava).

### 4.4 Chia sẻ object có thể sửa đổi (mutable Flyweight)

- **Triệu chứng:** Sửa nhãn hiển thị cho một sản phẩm thì hàng trăm nghìn sản phẩm khác đổi theo, gây lỗi dữ liệu nghiêm trọng.
- **Nguyên nhân:** Đặt setter hoặc giữ `List`/`Map` mutable bên trong class flyweight.
- **Cách phát hiện:** Review class nằm trong pool xem mọi field có `final` và kiểu bên trong có bất biến không.
- **Cách sửa:** Bắt buộc dùng Java `record` với các field hoàn toàn bất biến (`String`, primitive, `List.copyOf`).

## 5. Trade-off và khi nào không dùng

Flyweight đánh đổi **thêm chi phí CPU cho bước tra hash (`get`/`equals`)** và độ phức tạp quản lý vòng đời kho để đổi lấy **tiết kiệm hàng GB RAM**. Ba kỹ thuật "dùng lại object" hay bị nhầm với nhau khi đi làm và phỏng vấn:

| Tiêu chí | Flyweight | Cache | Object Pool | Singleton |
|---|---|---|---|---|
| **Thứ dùng lại** | Object nhỏ, **bất biến** | Kết quả phép tính / gọi mạng đắt | Object **mutable**, tốn công tạo | Duy nhất 1 instance cả class |
| **Chia sẻ đồng thời?** | Có, mọi thread dùng cùng lúc | Có | **Không** (mượn độc quyền rồi trả) | Có |
| **Mục tiêu chính** | Giảm **bộ nhớ (RAM)** | Giảm **độ trễ / CPU** | Giới hạn tài nguyên, giảm chi phí tạo | Điểm truy cập chung |
| **Ví dụ thực tế** | `Integer.valueOf`, `Attribute` | Caffeine cache báo giá 5 phút | HikariCP connection pool | `AppClock.INSTANCE` |

**Khi nào KHÔNG nên dùng Flyweight:**
- Chưa đo heap dump thấy vấn đề bộ nhớ (tối ưu sớm làm code phức tạp mà không rõ lợi ích).
- Object sống rất ngắn trong từng request (DTO tạm thời): chi phí tra `ConcurrentHashMap` còn đắt hơn việc để GC dọn Eden space.
- Số giá trị khác nhau gần bằng số object (không có gì để chia sẻ), hoặc object cần trạng thái mutable.

Cây quyết định nhanh:

```text
Heap dump báo triệu object ít giá trị khác? -> Flyweight factory
Chỉ trùng nhiều String sống lâu (G1/ZGC)?   -> UseStringDeduplication
Tập giá trị nhỏ, cố định biết trước?        -> Java enum
Tránh tính lại / gọi lại API tốn thời gian? -> Cache (Caffeine/Redis)
Tái sử dụng kết nối DB / buffer mutable?    -> Object Pool (HikariCP)
Chưa có số đo heap dump?                    -> Đo trước, giữ đơn giản
```

## 6. Checklist khi Review PR

Kiểm tra nhanh 5 dấu hiệu này khi review PR có interning, pool hoặc tối ưu bộ nhớ:

- **Đã có bằng chứng heap dump hoặc benchmark JOL chứng minh cần tối ưu chưa?** Tránh thêm độ phức tạp nếu chưa có số đo thực tế.
- **Object nằm trong kho Flyweight có bất biến hoàn toàn (`record`, không setter, không collection mutable) không?**
- **Kho Flyweight đã có cơ chế chặn memory leak (`MAX_DISTINCT` hoặc `WeakInterner`) chưa?** Đặc biệt cảnh giác khi dữ liệu đến từ người dùng nhập tự do.
- **Có chỗ nào trong PR dùng `synchronized` trên `Integer`, `Long`, `String` hoặc object lấy từ pool không?** Nếu có, yêu cầu đổi sang `private final Object lock` ngay lập tức.
- **Có phép so sánh `==` giữa hai wrapper (`Integer`, `Long`) không?** Yêu cầu đổi sang `Objects.equals()` hoặc primitive.

## 7. Góc phỏng vấn

:::interview "Flyweight là gì? Intrinsic và extrinsic state khác nhau thế nào? Cho ví dụ trong JDK."
Trả lời súc tích theo cấu trúc **bản chất → tách trạng thái → ví dụ JDK → bẫy thực tế**:

- **Bản chất:** Flyweight chia sẻ các object nhỏ, **bất biến**, giống nhau thay vì cấp phát mới, quản lý thông qua một Flyweight Factory. Nhờ đó bộ nhớ tỉ lệ với **số giá trị khác nhau**, không tỉ lệ với tổng số lần dùng.
- **Intrinsic vs Extrinsic state:** **Intrinsic** là phần trạng thái chung, bất biến, nằm bên trong flyweight (ví dụ `"Màu: Đen"` của `Attribute`). **Extrinsic** là phần trạng thái riêng của từng ngữ cảnh, nằm ở nơi dùng hoặc truyền vào lúc gọi (ví dụ mã SKU, giá, tồn kho của từng `Variant`).
- **Ví dụ trong JDK:** `Integer.valueOf()` cache sẵn khoảng `-128..127` (chỉnh cận trên bằng `-XX:AutoBoxCacheMax`), `Boolean.valueOf()`, và String Pool cho chuỗi hằng.

**Follow-up hay gặp:**
- *"Vì sao không nên `synchronized` trên một `Integer` nhỏ hay chuỗi hằng (`synchronized(\"LOCK\")`)?"* → Vì chúng là flyweight dùng chung trên toàn JVM. Hai module hoàn toàn độc lập cùng khoá trên `Integer.valueOf(7)` hoặc cùng chuỗi `"LOCK"` sẽ vô tình dùng chung một monitor, gây nghẽn chéo hoặc deadlock cực khó điều tra.
- *"Flyweight khác Cache và Object Pool thế nào?"* → Flyweight chia sẻ đồng thời **object bất biến** để giảm **RAM**; Cache lưu **kết quả tính toán/I/O** để giảm **độ trễ**; Object Pool (như HikariCP) cho mượn độc quyền rồi trả lại **object mutable đắt khi khởi tạo**.

**Bị trừ điểm:** nhầm Flyweight với Singleton (Singleton chỉ có 1 instance cho cả class, Flyweight có 1 instance cho mỗi giá trị khác nhau); quên điều kiện bất biến; hoặc so sánh `Integer` bằng `==`.
:::

:::interview "Tối ưu bộ nhớ cho hàng triệu object nhỏ: khi nào Flyweight hay interning đáng làm, đo thế nào, và có bẫy gì?"
Trình bày đúng quy trình kỹ sư production **đo → chọn phương án nhẹ nhất → phòng bẫy**:

1. **Điều kiện áp dụng:** Chỉ làm khi **heap dump** chỉ ra hàng triệu instance của một class nhỏ sống lâu trong RAM, và số giá trị khác nhau nhỏ hơn tổng số instance hàng trăm đến hàng nghìn lần.
2. **Cách đo trước và sau:** Chụp heap dump bằng `jcmd <pid> GC.heap_dump`, phân tích bằng **Eclipse MAT** (xem Histogram, Retained size, Duplicate Strings), áp dụng rồi đo lại trên cùng tập dữ liệu; kèm test JOL + `IdentityHashMap` trong CI để chống hồi quy.
3. **Thứ tự ưu tiên công cụ:** Với tập cố định nhỏ dùng `enum`; với trùng lặp `String` thử cờ JVM **`-XX:+UseStringDeduplication`** (G1/ZGC) trước khi tự code; nếu tự viết factory thì dùng `ConcurrentHashMap` có giới hạn hoặc Guava `WeakInterner`.
4. **Các bẫy lớn:** Kho không giới hạn gây memory leak, gọi `String.intern()` tràn lan làm chậm StringTable, chia sẻ object mutable, `synchronized` trên flyweight và so wrapper bằng `==`.

**Follow-up hay gặp:**
- *"Retained size khác Shallow size thế nào trong Eclipse MAT?"* → **Shallow size** là kích thước bản thân object đó (ví dụ 24 byte của `Attribute`); **Retained size** là tổng bộ nhớ sẽ được GC giải phóng nếu object đó bị thu hồi (bao gồm cả các `String` và `byte[]` mà chỉ mình nó giữ). Phải nhìn Retained size mới biết ai đang thực sự ngốn RAM.
- *"Vì sao không nên dùng Flyweight hoặc Object Pool cho DTO tạm thời trong mỗi HTTP request?"* → Vì object sống ngắn bị GC thu hồi ở Eden space cực rẻ; thêm bước tra bảng băm đồng bộ hoặc mượn/trả pool còn làm chậm CPU và tăng tranh chấp thread hơn.

**Bị trừ điểm:** tối ưu trước khi đo, hoặc viết `ConcurrentHashMap` intern không giới hạn kích thước dẫn tới rò rỉ bộ nhớ trên production.
:::

## Key takeaways

- Flyweight chia sẻ các object nhỏ, bất biến thông qua factory; dung lượng RAM tỉ lệ với số giá trị khác nhau thay vì số lần sử dụng.
- Tách rõ intrinsic state (chung, bất biến, nằm trong flyweight) và extrinsic state (riêng theo ngữ cảnh, nằm ở nơi gọi).
- Luôn đo trước bằng heap dump (Eclipse MAT: Retained size) và thử `-XX:+UseStringDeduplication` hoặc `enum` trước khi tự viết factory.
- Kho Flyweight bắt buộc có cơ chế chống memory leak (giới hạn `MAX_DISTINCT` hoặc dùng Guava `WeakInterner`).
- Tuyệt đối không so sánh wrapper (`Integer`, `Long`) bằng `==` và không `synchronized` trên flyweight như `Integer` nhỏ hay chuỗi hằng.
