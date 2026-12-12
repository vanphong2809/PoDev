---
id: art-composite-pattern
slug: composite-pattern
title: "Composite pattern: xử lý một phần tử và cả cây phần tử như nhau"
summary: "Cách dùng Composite với Java 21 sealed interface và record cho combo sản phẩm lồng nhau, cây điều kiện khuyến mãi, dựng cây danh mục từ bảng parent_id tránh N+1 và chu trình, kết hợp SQL WITH RECURSIVE."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 20
tags: [composite, structural, tree, recursion, sealed-interface, specification]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-18, q-design-pattern-43]
relatedArticles: [iterator-pattern, visitor-pattern, interpreter-pattern, decorator-pattern]
---

Một combo "Gói văn phòng" chứa laptop và combo con "Phụ kiện", combo con lại chứa chuột và bàn phím. Nếu code tính giá, tính cân nặng và xuất hoá đơn ở đâu cũng phải viết `if (item instanceof Combo)` rồi tự đệ quy, chỉ cần thêm một loại "quà tặng kèm" là chắc chắn sẽ sót ít nhất một chỗ. **Composite** cho phần tử đơn và nhóm phần tử dùng chung một interface để toàn bộ cây trả lời chỉ qua một lời gọi duy nhất — và trong thực chiến backend, phần khó nhất nằm ở việc dựng cây từ database sao cho không dính N+1 hay vòng lặp vô hạn.

*(Đã quen cấu trúc Component/Leaf/Composite? Bạn có thể nhảy thẳng xuống Mục 2–3 để xem cách viết Composite bất biến bằng Java 21 `sealed interface` + `record`, dựng cây từ `parent_id` tránh chu trình và dùng `WITH RECURSIVE` của PostgreSQL.)*

## 1. Bài toán thực tế và bản chất của Composite

### 1.1 Nỗi đau trong codebase khi tự đệ quy bằng `instanceof`

Trên **ShopNow**, giỏ hàng có thể chứa sản phẩm lẻ hoặc combo nhiều tầng. Trước khi refactor, logic duyệt cây bị lặp ở ba service khác nhau (tính giá giỏ hàng, tính phí ship theo cân nặng, xuất dòng hoá đơn):

```java
// TRƯỚC KHI DÙNG COMPOSITE: instanceof + đệ quy rải rác ở nhiều service
public long calculatePrice(Object item) {
    if (item instanceof Product p) {
        return p.listPrice();
    }
    if (item instanceof Combo c) {
        long sum = 0;
        for (Object child : c.children()) {
            sum += calculatePrice(child);
        }
        return sum * (100 - c.discountPercent()) / 100;
    }
    throw new IllegalArgumentException("Không hỗ trợ: " + item);
}
```

Khi đội Marketing thêm loại `Gift` (quà tặng kèm có giá 0 đồng nhưng vẫn có cân nặng để tính phí ship), lập trình viên cập nhật `CartPricingService` và `ShippingWeightService` nhưng quên mất `InvoiceService`. Kết quả là đơn hàng có quà tặng xuất hoá đơn lỗi suốt hai tuần mà không có cảnh báo nào từ compiler.

### 1.2 Bản chất và mô hình tư duy

**Composite** tổ chức object thành **cấu trúc cây** và cho **phần tử đơn (Leaf)** lẫn **nhóm phần tử (Composite)** cài đặt chung một interface (**Component**). Composite giữ danh sách con kiểu Component và cài đặt mỗi phép toán bằng cách gộp kết quả của các con (**đệ quy cấu trúc**). Client chỉ gọi thao tác trên nút gốc mà không cần biết bên dưới sâu mấy tầng.

```text
           <<sealed interface>> CatalogItem
                 price()  |  weightGram()
               /            |            \
        Product (leaf)  Gift (leaf)   Combo (composite)
        tự trả giá      giá = 0       children: List<CatalogItem>
                                      gộp price()/weightGram() các con
```

Mô hình tư duy rất gọn: mọi thao tác trên cây chỉ cần hai câu trả lời — **Leaf** trả lời *"về chính mình"*, còn **Composite** trả lời *"gộp kết quả các con bằng phép gì"* (tổng, lớn nhất, `AND`, `OR`).

Trong JDK và Spring, Composite xuất hiện ở khắp nơi:

- **JDK:** `Predicate.and(...)` / `or(...)` / `negate()` dựng cây điều kiện khuyến mãi; `Comparator.thenComparing(...)` nối chuỗi tiêu chí sắp xếp; `java.awt.Container` chứa các `Component`.
- **Spring:** `CompositeCacheManager` gộp nhiều cache provider sau một `CacheManager`; `CompositePropertySource` gộp nguồn cấu hình; `CompositeMeterRegistry` đẩy metric tới nhiều backend; Spring Boot Actuator dùng `CompositeHealthContributor` tổng hợp trạng thái sức khoẻ từ các nhánh con (một nhánh `DOWN` thì gốc `DOWN`).

## 2. Composite bất biến với Java 21 `sealed interface` và `record`

Mục này đi trọn vòng cho bài toán combo lồng nhau: từ luồng đệ quy, tranh luận kinh điển về chỗ đặt `add()`, đến cách Java 21 giúp vừa loại bỏ `instanceof`, vừa chặn chu trình ngay từ lúc tạo object.

### 2.1 Luồng đệ quy qua cây và bài toán Transparency vs Safety

Sơ đồ dưới đây theo dõi một lời gọi `price()` đi xuống hai tầng combo rồi gộp kết quả ngược lên cho `CartService`:

```flow
title: Một lời gọi price() trên gốc tự đệ quy qua mọi tầng combo
actors: CartService, Gói văn phòng (combo), Phụ kiện (combo), Sản phẩm lá
CartService -> Gói văn phòng (combo): price() | Chỉ gọi 1 lần, không cần instanceof.
Gói văn phòng (combo) -> Sản phẩm lá: Laptop.price()
Sản phẩm lá --> Gói văn phòng (combo): 20.000.000
Gói văn phòng (combo) -> Phụ kiện (combo): price() | Con là combo nhưng cùng interface CatalogItem.
Phụ kiện (combo) -> Sản phẩm lá: Chuột + Bàn phím.price()
Sản phẩm lá --> Phụ kiện (combo): 400.000 + 600.000
Phụ kiện (combo) --> Gói văn phòng (combo): 950.000 | Giảm 5% của 1.000.000.
Gói văn phòng (combo) --> CartService: 18.855.000 | Giảm 10% của 20.950.000.
```

Khi thiết kế Composite, câu hỏi hay gặp nhất là: **đặt method quản lý con (`add`, `remove`) ở interface chung hay chỉ ở Composite?**

- **Minh bạch (*Transparency*):** đặt `add(child)` ở interface chung để client đối xử mọi node hệt nhau — nhưng Leaf bắt buộc phải ném `UnsupportedOperationException`, biến lỗi thiết kế thành lỗi runtime.
- **An toàn kiểu (*Safety*):** chỉ đặt ở Composite — compiler chặn việc thêm con vào Leaf, nhưng client cần biết kiểu khi muốn chỉnh sửa cây.
- **Cách hiện đại với Java 21 (khuyên dùng):** làm cây **bất biến bằng `record`** và truyền toàn bộ danh sách con qua constructor. Không cần `add()` ở bất kỳ đâu, và một `Combo` **không bao giờ có thể chứa chính nó** (vì mọi con phải tồn tại trước khi cha được tạo).

### 2.2 Refactor thực tế với `sealed interface` và kiểm thử

Khai báo `CatalogItem` là `sealed interface` với ba biến thể `Product`, `Gift` và `Combo`:

```java
public sealed interface CatalogItem permits Product, Gift, Combo {
    String name();
    long price();
    int weightGram();
}

public record Product(String name, long listPrice, int weightGram)
    implements CatalogItem {
    @Override
    public long price() { return listPrice; }
}

public record Gift(String name, int weightGram) implements CatalogItem {
    @Override
    public long price() { return 0; }
}
```

Còn `Combo` giữ danh sách con bất biến qua `List.copyOf` và tự gộp giá/cân nặng đệ quy:

```java
public record Combo(
    String name,
    List<CatalogItem> children,
    int discountPercent
) implements CatalogItem {
    public Combo {
        children = List.copyOf(children); // bất biến: chống sửa sau khi tạo
        if (children.isEmpty()) {
            throw new IllegalArgumentException("Combo không được rỗng");
        }
    }

    @Override
    public long price() {
        long sum = children.stream().mapToLong(CatalogItem::price).sum();
        return sum * (100 - discountPercent) / 100;
    }

    @Override
    public int weightGram() {
        return children.stream().mapToInt(CatalogItem::weightGram).sum();
    }
}
```

Khi nghiệp vụ phát sinh một thao tác **cần phân biệt Leaf và Composite** (ví dụ xuất hoá đơn điện tử bắt buộc liệt kê từng sản phẩm lá kèm giá đã phân bổ chiết khấu), trước đây bạn phải cài thêm **Visitor pattern** khá cồng kềnh. Từ Java 21, `sealed interface` kết hợp pattern matching `switch` thay thế gọn gàng và vẫn buộc compiler báo lỗi nếu sau này thêm loại `CatalogItem` mới mà quên xử lý:

```java
public List<InvoiceLine> flatten(CatalogItem item, double priceFactor) {
    return switch (item) {
        case Product p -> List.of(
            new InvoiceLine(p.name(), Math.round(p.listPrice() * priceFactor))
        );
        case Gift g -> List.of(new InvoiceLine(g.name() + " (quà tặng)", 0));
        case Combo c -> {
            double nextFactor = priceFactor * (100 - c.discountPercent()) / 100.0;
            yield c.children().stream()
                .flatMap(child -> flatten(child, nextFactor).stream())
                .toList();
        }
    };
}
```

*Lưu ý khi làm tròn tiền trên từng dòng hoá đơn:* tổng các dòng `Math.round(...)` có thể lệch 1–2 đồng so với `combo.price()`; trên production hãy dồn phần chênh lệch vào dòng sản phẩm có giá trị lớn nhất hoặc dòng cuối.

Với các cây **điều kiện khuyến mãi** (*"VIP và (tổng >= 500.000 hoặc có hàng điện tử)"*), Java đã có sẵn Composite trong `java.util.function.Predicate` (`isVip.and(minTotal.or(inElectronics))`), không cần tự viết lại hai class `AndRule` / `OrRule` trừ khi cần lưu xuống DB hoặc in ra lý do không đủ điều kiện.

Kiểm chứng nhanh cả đệ quy `price()` lẫn `flatten()` bằng JUnit thuần:

```java
@Test
void nestedComboCalculatesPriceAndFlattensToLeafItems() {
    Combo accessories = new Combo("Phụ kiện", List.of(
        new Product("Chuột", 400_000, 120),
        new Product("Bàn phím", 600_000, 700)
    ), 5);
    Combo officePack = new Combo("Gói văn phòng", List.of(
        new Product("Laptop", 20_000_000, 1_500),
        accessories,
        new Gift("Túi chống sốc", 200)
    ), 10);

    assertThat(officePack.price()).isEqualTo(18_855_000);
    assertThat(officePack.weightGram()).isEqualTo(2_520);
    assertThat(flatten(officePack, 1.0)).hasSize(4);
}
```

## 3. Dựng cây danh mục từ database: tránh N+1, chu trình và quá sâu

Trên hệ thống thực tế, cây ít khi được tạo bằng tay trong code mà thường nằm trong bảng `categories(id, parent_id, name)` theo mô hình **Adjacency List** (mỗi dòng trỏ về `parent_id`). Đây là nơi các sự cố production của Composite hay nổ ra nhất.

### 3.1 Sự cố chu trình gây `StackOverflowError`

Nếu giao diện admin cho kéo thả danh mục và backend không chặn việc kéo `"Laptop"` vào làm con của `"Laptop gaming"` (vốn là hậu duệ của nó), đệ quy trên cây sẽ không bao giờ chạm đáy:

```flow
title: Chu trình trong dữ liệu cây gây StackOverflowError
actors: CategoryService, Laptop, Laptop gaming
CategoryService -> Laptop: countProducts()
Laptop -> Laptop gaming: countProducts() | Laptop gaming là con của Laptop.
Laptop gaming -> Laptop: countProducts() | Dữ liệu lỗi: Laptop lại là con của Laptop gaming.
Laptop -> Laptop gaming: countProducts() | Mỗi vòng cộng thêm một stack frame.
Laptop gaming -x CategoryService: StackOverflowError | Tràn call stack, API trả 500.
note: Phải chặn cả lúc LƯU (admin update) lẫn lúc DỰNG cây từ DB
```

### 3.2 Đọc một lần, dựng trong bộ nhớ và dùng `path` Set chống chu trình

Thay vì để mỗi node gọi `repository.findByParentId(id)` (gây **N+1 query**: 2.000 danh mục tốn 2.000 câu SQL), hãy đọc toàn bộ bảng (hoặc cả nhánh) **một lần**, nhóm theo `parent_id`, rồi dựng cây trong bộ nhớ kèm giới hạn độ sâu và tập nút trên đường đi hiện tại (`path`):

```java
public CategoryNode buildTree(List<CategoryRow> rows, long rootId) {
    Map<Long, List<CategoryRow>> byParent = rows.stream()
        .filter(r -> r.parentId() != null)
        .collect(Collectors.groupingBy(CategoryRow::parentId));
    Map<Long, CategoryRow> byId = rows.stream()
        .collect(Collectors.toMap(CategoryRow::id, r -> r));

    CategoryRow root = byId.get(rootId);
    if (root == null) {
        throw new CategoryTreeException("Không tìm thấy gốc: " + rootId);
    }
    return build(root, byParent, new HashSet<>(), 0);
}

private CategoryNode build(
    CategoryRow row,
    Map<Long, List<CategoryRow>> byParent,
    Set<Long> path,
    int depth
) {
    if (depth > MAX_DEPTH) {
        throw new CategoryTreeException("Cây sâu quá " + MAX_DEPTH + " tại " + row.id());
    }
    if (!path.add(row.id())) {
        throw new CategoryTreeException("Phát hiện chu trình tại danh mục " + row.id());
    }
    List<CategoryNode> children = byParent.getOrDefault(row.id(), List.of()).stream()
        .map(child -> build(child, byParent, path, depth + 1))
        .toList();
    path.remove(row.id()); // rời nhánh: gỡ khỏi đường đi hiện tại
    return new CategoryNode(row.id(), row.name(), children);
}
```

Tại sao dùng **`path`** (và gọi `path.remove(row.id())` khi quay lui) thay vì một `visited` toàn cục? Vì nếu một cấu trúc đồ thị cho phép **chia sẻ nút con** (ví dụ cùng một combo con "Phụ kiện" xuất hiện ở hai combo cha khác nhau — cấu trúc DAG), `visited` sẽ báo nhầm là chu trình; còn `path` chỉ chứa các **tổ tiên trực tiếp đang mở trên stack**, nên gặp lại một nút trong `path` chắc chắn là chu trình thật.

Test nhanh tình huống chu trình để bảo vệ logic dựng cây:

```java
@Test
void detectsCycleWhenBuildingCategoryTree() {
    List<CategoryRow> cyclicRows = List.of(
        new CategoryRow(1L, 2L, "Laptop"),
        new CategoryRow(2L, 1L, "Laptop gaming")
    );

    assertThatThrownBy(() -> builder.buildTree(cyclicRows, 1L))
        .isInstanceOf(CategoryTreeException.class)
        .hasMessageContaining("chu trình");
}
```

### 3.3 Khi chỉ cần lọc sản phẩm của cả nhánh: `WITH RECURSIVE` trong PostgreSQL

Khi khách mở trang danh mục `"Điện tử"` (có hàng chục danh mục con nhiều cấp), bạn không cần nạp hàng nghìn node vào JVM để duyệt. Dùng **CTE đệ quy** của PostgreSQL (từ PostgreSQL 14+ hỗ trợ mệnh đề `CYCLE` tự chặn vòng lặp):

```sql
WITH RECURSIVE subtree AS (
    SELECT id, parent_id, name, 1 AS depth
    FROM categories
    WHERE id = :rootId
  UNION ALL
    SELECT c.id, c.parent_id, c.name, s.depth + 1
    FROM categories c
    JOIN subtree s ON c.parent_id = s.id
    WHERE s.depth < 10
) CYCLE id SET is_cycle USING path
SELECT p.*
FROM products p
WHERE p.category_id IN (SELECT id FROM subtree WHERE NOT is_cycle);
```

Nhớ đặt index trên `categories(parent_id)` để mỗi bước nối chạy nhanh. Với cây danh mục ít thay đổi nhưng đọc rất nhiều, kết hợp cache cây trong Redis/Caffeine và tính sẵn các số tổng hợp (như tổng số sản phẩm của nhánh) khi danh mục cập nhật.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Cho phép sửa cây (mutable `addChild`) mà không chặn chu trình

- **Triệu chứng:** API treo rồi nổ `StackOverflowError` trên production sau khi admin sắp xếp lại danh mục hoặc ghép combo.
- **Nguyên nhân:** Class composite có `addChild()` cho phép chèn nút cha vào chính con của nó, hoặc màn hình admin cập nhật `parent_id` mà không kiểm tra đích mới có phải hậu duệ của chính nó không.
- **Cách phát hiện:** Rà lại các endpoint cập nhật `parent_id` xem có bước kiểm tra chuỗi tổ tiên trước khi `UPDATE` không; kiểm tra xem `buildTree` có dùng `path` Set và `MAX_DEPTH` không.
- **Cách sửa:** Dùng Composite bất biến (`record` + `List.copyOf`) trong bộ nhớ; chặn chu trình ngay tại service lưu DB và kiểm tra lại lúc dựng cây.

### 4.2 Dựng cây bằng truy vấn N+1 theo từng node

- **Triệu chứng:** Trang danh mục chỉ có 1.500 nút nhưng mất 3 giây để tải và làm tăng đột biến số câu SQL trên DB monitor.
- **Nguyên nhân:** Dùng `@OneToMany(fetch = LAZY)` trên entity `Category` tự tham chiếu rồi duyệt đệ quy trong Java, khiến Hibernate bắn một câu `SELECT ... WHERE parent_id = ?` cho từng node.
- **Cách phát hiện:** Bật thống kê SQL (`spring.jpa.properties.hibernate.generate_statistics=true`) hoặc log query count trong integration test dựng cây 50 nút.
- **Cách sửa:** Đọc phẳng cả bảng (hoặc cả nhánh bằng `WITH RECURSIVE`) trong đúng 1 query rồi ghép cây bằng `Map<Long, List<CategoryRow>>` trong bộ nhớ, kết hợp cache.

### 4.3 Ép interface chung chứa đầy method "không áp dụng" cho Leaf

- **Triệu chứng:** `Product.addChild()` hoặc `Product.discountPercent()` phải ném `UnsupportedOperationException` hay trả về số vô nghĩa.
- **Nguyên nhân:** Muốn đạt tính "minh bạch tuyệt đối" nên đẩy cả các thao tác riêng của nhóm lên interface `Component`.
- **Cách phát hiện:** Tìm `UnsupportedOperationException` hoặc method trả giá trị giả trong các class Leaf.
- **Cách sửa:** Interface chung chỉ giữ đúng các hành vi có nghĩa với mọi phần tử (`price()`, `weightGram()`); phần quản lý con chỉ nằm ở Composite (hoặc bỏ hẳn nhờ bất biến).

### 4.4 Tính đệ quy lặp lại trên cây lớn ở mỗi request

- **Triệu chứng:** CPU tăng cao khi liên tục gọi `countProducts()` hoặc `price()` trên một cây hàng nghìn nút dù dữ liệu cả ngày không đổi.
- **Nguyên nhân:** Mỗi lần gọi đều đệ quy duyệt lại toàn bộ cây từ gốc xuống lá.
- **Cách phát hiện:** Profile bằng JFR/async-profiler thấy nóng ở các hàm đệ quy trên cây.
- **Cách sửa:** Với cây bất biến, có thể tính trước tổng giá/cân nặng một lần trong constructor (hoặc cache tại nút gốc); với cây danh mục DB, cache kết quả tổng hợp và chỉ tính lại khi có thay đổi.

:::tip Bắt buộc phân biệt 3 cách lưu cây trong SQL khi tối ưu
- **Adjacency list (`parent_id`)**: ghi/di chuyển nhánh cực dễ, đọc cả nhánh dùng `WITH RECURSIVE` + index `parent_id` (lựa chọn mặc định tốt nhất).
- **Materialized path (`/1/4/17/` hoặc `ltree` của PostgreSQL)**: lọc cả cây con bằng một truy vấn tiền tố cực nhanh, đổi lại di chuyển nhánh phải update toàn bộ hậu duệ.
- **Closure table** (bảng phụ lưu mọi cặp tổ tiên–hậu duệ): truy vấn linh hoạt mọi chiều nhưng tốn dung lượng và phức tạp lúc cập nhật.
:::

## 5. Trade-off và khi nào không dùng

Composite làm sạch toàn bộ code client khỏi `instanceof`, nhưng đổi lại mỗi khi thêm thao tác mới vào interface `Component`, bạn phải cài đặt ở mọi lớp Leaf và Composite (trừ khi tách thao tác đó ra bằng `sealed interface` + `switch` hoặc Visitor).

| Tiêu chí | Composite (in-memory) | `instanceof` + đệ quy | SQL `WITH RECURSIVE` |
|---|---|---|---|
| **Thêm loại phần tử mới** | Tạo 1 class/record mới | Phải rà sửa mọi nơi dùng | Sửa cấu trúc bảng / SQL |
| **Thêm thao tác mới** | Thêm method (hoặc `switch` trên `sealed`) | Viết 1 hàm mới | Viết 1 câu query mới |
| **Cây rất lớn (hàng trăm nghìn nút)** | Tốn RAM khi dựng toàn bộ | Tốn RAM như Composite | Rất hiệu quả ngay tại DB |
| **Unit test** | Thuần Java, cực nhanh | Thuần Java | Cần DB / Testcontainers |

**Khi nào không nên dùng Composite:**
- Dữ liệu thực chất chỉ là danh sách phẳng (1 cấp, không lồng nhau).
- Hành vi giữa phần tử đơn và nhóm khác nhau quá nhiều khiến interface chung gần như rỗng hoặc đầy ngoại lệ.
- Chỉ cần truy vấn tổng hợp trên một cây rất lớn nằm sẵn trong database → để SQL `WITH RECURSIVE` xử lý thay vì kéo hết lên RAM.

Cây quyết định nhanh:

```text
Dữ liệu lồng nhiều cấp, nhiều phép giống nhau? -> Composite (record)
Thêm thao tác phân biệt leaf và composite?     -> sealed + switch
Cây rất lớn trong DB, chỉ lọc hoặc tổng hợp?   -> SQL WITH RECURSIVE
Danh sách 1 cấp, không bao giờ lồng nhau?      -> List thường
```

## 6. Checklist khi Review PR

Kiểm tra nhanh 5 điểm này khi review PR đụng tới dữ liệu dạng cây:

- **Code client có còn dùng `instanceof` để phân biệt node đơn và nhóm không?** Nếu thao tác có nghĩa cho cả hai, hãy đẩy nó vào interface chung.
- **Composite có được giữ bất biến (`List.copyOf`) hoặc kiểm tra chu trình khi thêm con không?** Chặn nguy cơ `StackOverflowError` ngay từ thiết kế.
- **Có vòng lặp nào gọi repository theo từng node (`findByParentId` hoặc JPA lazy `@OneToMany`) không?** Đề nghị chuyển sang đọc 1 query rồi ghép cây bằng `Map`.
- **Hàm dựng cây từ DB đã có cả giới hạn `MAX_DEPTH` lẫn kiểm tra chu trình bằng `path` Set chưa?** Nhớ kiểm tra luôn lệnh `path.remove(id)` sau khi rời nhánh.
- **Truy vấn `WITH RECURSIVE` đã có index trên `parent_id` và giới hạn độ sâu / mệnh đề `CYCLE` chưa?** Tránh để dữ liệu lỗi làm treo connection DB.

## 7. Góc phỏng vấn

:::interview "Composite pattern giải quyết bài toán gì? Cho ví dụ combo sản phẩm hoặc cây danh mục."
Đi thẳng vào vấn đề `instanceof` lặp lại và cấu trúc đệ quy thống nhất:

- **Bản chất:** Composite cho phép xử lý một phần tử đơn (**Leaf**) và một nhóm phần tử (**Composite**) theo cùng một cách thông qua một interface chung (**Component**). Composite giữ danh sách con kiểu Component và tự đệ quy gộp kết quả.
- **Ví dụ thực tế:** `Product` (leaf), `Gift` (leaf) và `Combo` (composite) cùng cài `sealed interface CatalogItem` với `price()` và `weightGram()`. Combo lồng combo bao nhiêu tầng thì `cartService` vẫn chỉ gọi đúng một lần `item.price()` mà không cần `instanceof`.
- **Trong JDK/Spring:** `Predicate.and`/`or`, `CompositeCacheManager`, `CompositeHealthContributor` của Spring Boot Actuator.

**Follow-up hay gặp:**
- *"Method `add()` nên đặt ở interface chung hay chỉ ở Composite?"* → Đặt ở interface chung (*transparency*) buộc Leaf phải ném `UnsupportedOperationException` lúc chạy; đặt ở Composite (*safety*) an toàn kiểu hơn. Trong Java 21, cách tốt nhất thường là làm cây **bất biến** bằng `record` nhận danh sách con qua constructor, bỏ luôn `add()` và loại trừ khả năng tạo chu trình.
- *"Composite kết hợp với Visitor hoặc pattern matching thế nào khi cần thêm thao tác mới?"* → Khi cần thêm nhiều thao tác phải phân biệt Leaf và Composite (như làm phẳng combo để xuất từng dòng hoá đơn thuế), dùng `sealed interface` kết hợp `switch` pattern matching (Java 21) để gọn hơn Visitor cổ điển mà vẫn được compiler kiểm tra đủ mọi nhánh.

**Bị trừ điểm:** vẫn viết `instanceof` ở client dù đã tạo interface chung, hoặc cho phép `addChild()` mà không nghĩ tới rủi ro vòng lặp.
:::

:::interview "Dựng cây danh mục từ bảng có `parent_id`: chống vòng lặp, giới hạn độ sâu và hiệu năng thế nào?"
Trả lời đủ ba trụ cột **hiệu năng (tránh N+1), an toàn dữ liệu (chu trình + độ sâu), và tối ưu đọc**:

1. **Tránh N+1:** Đọc toàn bộ bảng (hoặc cả nhánh cần lấy bằng `WITH RECURSIVE`) trong **một** câu SQL có index trên `categories(parent_id)`, nhóm theo `parent_id` thành `Map<Long, List<CategoryRow>>` rồi dựng cây trong bộ nhớ.
2. **Chống chu trình ở hai lớp:** Chặn ngay lúc **lưu** (admin cập nhật `parent_id` không được trỏ vào chính nó hoặc hậu duệ), và bảo vệ lúc **dựng cây** bằng tập `path` (tổ tiên đang mở trên nhánh hiện tại) + giới hạn `MAX_DEPTH`. Với SQL, dùng `CYCLE id SET is_cycle USING path` (PostgreSQL 14+) cùng điều kiện `WHERE depth < 10`.
3. **Tối ưu đọc:** Danh mục ít đổi nhưng đọc nhiều → cache cây (Caffeine/Redis) và tính trước các chỉ số tổng hợp.

**Follow-up hay gặp:**
- *"Vì sao dùng tập đường đi (`path` — thêm vào rồi xoá khi quay lui) thay vì tập đã thăm (`visited`) để phát hiện chu trình?"* → Trong cấu trúc cho phép dùng chung nhánh con (DAG — ví dụ 2 combo cùng chứa 1 combo phụ kiện), `visited` sẽ báo nhầm là chu trình; còn `path` chỉ theo dõi tổ tiên trên đường đi hiện tại nên chỉ bắt đúng vòng lặp thật.
- *"Adjacency list, Materialized path và Closure table: chọn cách nào lưu cây trong DB?"* → Mặc định chọn **Adjacency list (`parent_id`)** vì đơn giản, di chuyển nhánh dễ, kết hợp `WITH RECURSIVE` + cache. Chỉ chuyển sang **Materialized path** (`ltree`) hoặc **Closure table** khi cây cực lớn, đọc subtree liên tục không cache được và chấp nhận chi phí ghi phức tạp hơn.

**Bị trừ điểm:** duyệt cây bằng cách gọi `findByParentId` ở mỗi nút (N+1), hoặc không xử lý dữ liệu sai do người dùng nhập gây `StackOverflowError`.
:::

## Key takeaways

- Composite cho Leaf và Composite dùng chung interface để client thao tác trên cả cây bằng một lời gọi, loại bỏ `instanceof` lặp lại.
- Ưu tiên cây bất biến bằng Java 21 `sealed interface` và `record`: vừa bỏ được method `add()` thừa trên Leaf, vừa chặn chu trình lúc khởi tạo.
- Khi cần thao tác phân biệt từng loại node (như xuất hoá đơn chi tiết), dùng `switch` trên `sealed interface` gọn hơn Visitor mà vẫn an toàn kiểu.
- Dựng cây từ bảng `parent_id` bằng 1 truy vấn + `Map` trong bộ nhớ để tránh N+1, luôn kẹp `path` Set và `MAX_DEPTH` để chặn `StackOverflowError`.
- Với cây lớn chỉ cần lọc hoặc tổng hợp trong DB, ưu tiên SQL `WITH RECURSIVE` (có `CYCLE` ở PostgreSQL 14+) thay vì kéo hết lên RAM.
