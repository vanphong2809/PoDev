---
id: art-composite-pattern
slug: composite-pattern
title: "Composite pattern: xử lý một phần tử và cả cây phần tử như nhau"
summary: "Composite cho leaf và nhóm cùng một interface để client không cần instanceof: combo sản phẩm lồng nhau, cây danh mục, quy tắc khuyến mãi; dựng cây từ bảng parent_id, chống vòng lặp, độ sâu và hiệu năng."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 17
tags: [composite, structural, tree, recursion, sealed-interface, specification]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-18, q-design-pattern-43]
relatedArticles: [iterator-pattern, visitor-pattern, interpreter-pattern, decorator-pattern]
---

Combo "Gói văn phòng" gồm một laptop và combo "Phụ kiện", combo đó lại gồm chuột và bàn phím. Hỏi "combo này giá bao nhiêu" thì câu trả lời phải đúng ở mọi độ sâu, và code tính giá không nên phải hỏi "đây là sản phẩm hay combo" ở mỗi tầng. Composite là pattern cho phần tử đơn và nhóm phần tử **cùng một interface**, để thao tác trên cây trở thành một lời gọi duy nhất. Phỏng vấn hay hỏi bài toán này kèm câu hỏi thực tế: dựng cây từ database thế nào cho an toàn.

## 1. Tổng quan: Composite là gì và tại sao cần

Mục này trả lời: dữ liệu dạng cây gây khó gì cho code, và Composite giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

**ShopNow** bán sản phẩm lẻ và combo; combo có thể chứa combo khác. Code tính giá, tính cân nặng, xuất hoá đơn ở ba nơi đều có cùng một khối: `if (item instanceof Combo c) { for (child : c.children()) ...đệ quy... } else { ... }`. Khi thêm loại "quà tặng kèm" (giá 0, vẫn có cân nặng), đội sửa hai trong ba nơi; hoá đơn của combo có quà bị sai trong hai tuần.

Cây danh mục sản phẩm (Điện tử → Máy tính → Laptop → Laptop gaming) cũng gặp vấn đề tương tự khi đếm số sản phẩm của một nhánh.

### 1.2 Composite là gì

**Composite** là pattern tổ chức object thành **cấu trúc cây** và cho **phần tử đơn** (leaf) và **nhóm** (composite) cài đặt **cùng một interface** (component). Composite giữ danh sách con kiểu component và cài đặt mỗi thao tác bằng cách gộp kết quả của các con. Client gọi thao tác trên gốc mà không cần biết bên dưới sâu bao nhiêu tầng.

Hình dung thùng hàng: thùng chứa các hộp, hộp chứa sản phẩm hoặc hộp nhỏ hơn. Hỏi "tổng khối lượng" thì thùng hỏi từng thứ bên trong, hộp cũng làm y như vậy, sản phẩm thì tự trả lời. Phép so sánh dừng ở chỗ: trong code, một hộp có thể vô tình chứa chính nó, điều không thể xảy ra với hộp thật.

```text
 <<interface>> CatalogItem: price(), weightGram()
       ^                         ^
   Product (leaf)           Combo (composite)
   tự trả lời               children: List<CatalogItem>
                            gộp kết quả của các con
```

### 1.3 Dùng để làm gì

- Combo, gói sản phẩm, bộ quà lồng nhau.
- Cây danh mục, cây tổ chức, menu nhiều cấp.
- Điều kiện lồng nhau: "khách VIP **và** (đơn từ 500.000 **hoặc** có sản phẩm điện tử)".
- Trong thư viện: `java.awt.Container` chứa `Component`; `CompositeCacheManager` của Spring.

### 1.4 Vì sao chọn Composite (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `instanceof` + đệ quy ở mỗi nơi dùng | Không thêm interface | Lặp lại, sót khi thêm loại mới | Một thao tác, một nơi |
| **Composite** | Một lời gọi cho cả cây; thêm loại phần tử không sửa client | Interface chung có thể gượng ép với leaf | Nhiều thao tác trên cùng cây |
| Bảng phẳng + truy vấn đệ quy SQL | Không dựng cây trong bộ nhớ | Logic nằm ở SQL, khó test | Cây rất lớn, chỉ cần tổng hợp |

**Khi nào không nên dùng:** dữ liệu không thật sự lồng nhau (danh sách phẳng); hoặc leaf và nhóm có hành vi khác nhau tới mức interface chung toàn method "không áp dụng".

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction), [OOP trong Java](java-oop-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: lời gọi đệ quy đi qua cây; đánh giá cây điều kiện (có sơ đồ động).
- **Mục 4**: combo bằng `sealed interface` và `record`; dựng cây danh mục từ bảng `parent_id`.
- **Mục 5**: bẫy: vòng lặp, độ sâu, cây lớn (có sơ đồ động).
- **Mục 6–7**: so sánh và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Component** | Interface chung cho leaf và composite | `CatalogItem` |
| **Leaf** | Phần tử không có con | `Product`, `Gift` |
| **Composite** | Phần tử có danh sách con kiểu component | `Combo` |
| **Đệ quy cấu trúc** | Thao tác trên composite gọi chính thao tác đó trên các con | `Combo.price()` gọi `child.price()` |
| **Adjacency list** | Lưu cây trong database bằng cột `parent_id` | Bảng `categories` |
| **Chu trình (cycle)** | Một nút là tổ tiên của chính nó | A là cha B, B là cha A |

**Mô hình tư duy:** mỗi thao tác của Composite có hai câu trả lời: leaf trả lời "về chính mình", composite trả lời "gộp các con như thế nào" (tổng, lớn nhất, và, hoặc...). Viết đúng hai câu đó là đủ cho cây sâu bao nhiêu cũng được.

## 3. Cơ chế hoạt động

### 3.1 Lời gọi đệ quy qua cây combo

```flow
title: price() đi xuống cây và gộp kết quả đi lên
actors: CartService, Gói văn phòng (combo -10%), Laptop (leaf), Phụ kiện (combo -5%), Chuột và Bàn phím (leaf)
CartService -> Gói văn phòng (combo -10%): price() | CartService gọi một lần trên gốc.
Gói văn phòng (combo -10%) -> Laptop (leaf): price()
Laptop (leaf) --> Gói văn phòng (combo -10%): 20.000.000
Gói văn phòng (combo -10%) -> Phụ kiện (combo -5%): price() | Con cũng là combo: cùng interface, cùng lời gọi.
Phụ kiện (combo -5%) -> Chuột và Bàn phím (leaf): price() x 2
Chuột và Bàn phím (leaf) --> Phụ kiện (combo -5%): 400.000 + 600.000
Phụ kiện (combo -5%) --> Gói văn phòng (combo -10%): 950.000 | 1.000.000 trừ 5%.
Gói văn phòng (combo -10%) --> CartService: 18.855.000 | (20.000.000 + 950.000) trừ 10%.
```

CartService không có một dòng `instanceof` nào. Thêm loại `Gift` (giá 0) là thêm một leaf.

### 3.2 Cây điều kiện khuyến mãi

Điều kiện lồng nhau cũng là Composite: `And`, `Or` là composite, các điều kiện nguyên tố là leaf. `And` dừng sớm khi gặp điều kiện sai:

```flow
title: Đánh giá "VIP và (tổng >= 500.000 hoặc có hàng điện tử)"
actors: And (gốc), IsVip (leaf), Or, MinTotal (leaf), InCategory (leaf)
And (gốc) -> And (gốc): test(cart) do PromotionEngine gọi trên gốc | Engine chỉ biết gốc của cây điều kiện.
And (gốc) -> IsVip (leaf): test(cart)
IsVip (leaf) --> And (gốc): true
And (gốc) -> Or: test(cart) | Con thứ hai của And là một composite khác.
Or -> MinTotal (leaf): test(cart): tổng 420.000
MinTotal (leaf) --> Or: false
Or -> InCategory (leaf): test(cart): electronics | Or thử tiếp vì con đầu sai.
InCategory (leaf) --> Or: true
Or --> And (gốc): true | Or dừng ngay khi có một con đúng.
And (gốc) -> And (gốc): trả true cho PromotionEngine
```

### 3.3 Đặt method quản lý con ở đâu: minh bạch hay an toàn

GoF nêu một lựa chọn thiết kế không có đáp án chung: method `add(child)`, `remove(child)`, `children()` nằm ở **interface chung** hay chỉ ở **composite**?

| Lựa chọn | Ưu | Nhược |
|---|---|---|
| **Minh bạch** (*transparency*): mọi node có `add`, `children` | Client đối xử leaf và composite giống hệt nhau | Leaf phải ném `UnsupportedOperationException` khi `add`: lỗi lộ ra lúc chạy |
| **An toàn** (*safety*): chỉ composite có | Compiler chặn việc thêm con vào leaf | Client cần biết kiểu khi muốn sửa cây |

Cách viết ở mục 4.1 chọn hướng thứ ba mà Java hiện đại cho phép: cây **bất biến**, con được truyền vào lúc tạo, không có `add` ở đâu cả, và `sealed interface` cho phép `switch` theo kiểu khi thật sự cần phân biệt leaf với composite (mục 4.4).

Hệ quả của đệ quy cần để ý:

1. **Độ sâu**: mỗi tầng là một frame trên stack; cây do người dùng nhập (danh mục, combo lồng nhau) cần giới hạn độ sâu (mục 4.2).
2. **Chi phí tính lặp**: `price()` của gốc duyệt toàn bộ cây ở mỗi lần gọi. Với cây lớn được đọc nhiều lần, cây bất biến cho phép tính một lần trong constructor và lưu lại; cây sửa được thì mỗi thay đổi phải làm mất hiệu lực giá trị đã lưu của mọi tổ tiên.
3. **Chia sẻ cây con**: một combo "Phụ kiện" dùng chung trong nhiều combo lớn chỉ an toàn khi nó bất biến. Cây chia sẻ nút (thực chất là đồ thị có hướng không chu trình) không thể có con trỏ ngược lên "cha", vì một nút có nhiều cha.

### 3.4 Composite trong JDK và Spring

- `Predicate.and(...)`, `or(...)`, `negate()` dựng một cây điều kiện đúng như mục 3.2; `Comparator.thenComparing(...)` dựng chuỗi so sánh tổng hợp.
- AWT/Swing: `Container` là `Component` chứa các `Component` khác; vẽ một cửa sổ là gọi `paint` đệ quy xuống cây.
- Spring: `CompositePropertySource` gộp nhiều nguồn cấu hình thành một; `CompositeMeterRegistry` gửi metric tới nhiều hệ thống giám sát qua một registry; trạng thái health của Actuator là một cây (`CompositeHealthContributor`), trạng thái của nút cha tổng hợp từ các con theo quy tắc "một con DOWN thì cha DOWN".

Điểm chung: client làm việc với **một** object, không biết phía sau là một hay nhiều.

## 4. Sử dụng trong thực tế

### 4.1 Combo bằng `sealed interface` và `record`

Leaf và composite cùng một interface. Để ý `Combo.price()` không cần biết con là gì.

```java
public sealed interface CatalogItem permits Product, Combo, Gift {
    String name();
    long price();
    int weightGram();
}

public record Product(String name, long listPrice, int weightGram) implements CatalogItem {
    public long price() { return listPrice; }
}

public record Gift(String name, int weightGram) implements CatalogItem {
    public long price() { return 0; }
}

public record Combo(String name, List<CatalogItem> children, int discountPercent) implements CatalogItem {
    public Combo {
        children = List.copyOf(children);        // bất biến: không thể thêm chính mình sau khi tạo
        if (children.isEmpty()) throw new IllegalArgumentException("Combo rỗng");
    }
    public long price() {
        long sum = children.stream().mapToLong(CatalogItem::price).sum();
        return sum * (100 - discountPercent) / 100;
    }
    public int weightGram() { return children.stream().mapToInt(CatalogItem::weightGram).sum(); }
}
```

Vì `Combo` bất biến và chỉ nhận con lúc tạo, một combo không thể chứa chính nó: muốn đặt combo X vào trong Y thì X phải tồn tại trước Y. `sealed` cho compiler biết đủ các loại phần tử, hữu ích khi cần thêm thao tác bằng `switch` (xem [Visitor pattern](visitor-pattern)).

### 4.2 Dựng cây danh mục từ bảng `parent_id`

Bảng `categories(id, parent_id, name)` lưu cây theo kiểu adjacency list. Dựng cây trong bộ nhớ bằng **một** truy vấn và một vòng lặp, kèm kiểm tra chu trình và độ sâu:

```java
public CategoryNode buildTree(List<CategoryRow> rows, long rootId) {
    Map<Long, List<CategoryRow>> byParent = rows.stream()
        .filter(r -> r.parentId() != null)
        .collect(Collectors.groupingBy(CategoryRow::parentId));
    Map<Long, CategoryRow> byId = rows.stream().collect(Collectors.toMap(CategoryRow::id, r -> r));
    return build(byId.get(rootId), byParent, new HashSet<>(), 0);
}

private CategoryNode build(CategoryRow row, Map<Long, List<CategoryRow>> byParent, Set<Long> path, int depth) {
    if (depth > MAX_DEPTH) throw new CategoryTreeException("Cây sâu quá " + MAX_DEPTH + " tầng tại " + row.id());
    if (!path.add(row.id())) throw new CategoryTreeException("Chu trình tại danh mục " + row.id());
    List<CategoryNode> children = byParent.getOrDefault(row.id(), List.of()).stream()
        .map(child -> build(child, byParent, path, depth + 1))
        .toList();
    path.remove(row.id());                       // ra khỏi nhánh: bỏ khỏi đường đi hiện tại
    return new CategoryNode(row.id(), row.name(), children);
}
```

`path` chứa các nút trên **đường đi hiện tại** từ gốc xuống; gặp lại một nút đã có trong đường đi nghĩa là có chu trình. Dữ liệu do người quản trị nhập (kéo thả danh mục) là nguồn chu trình phổ biến nhất, nên kiểm tra cả khi lưu: không cho đặt một danh mục làm con của chính hậu duệ của nó.

### 4.3 Lấy mọi danh mục con bằng một câu SQL đệ quy

Trang "Điện tử" phải hiển thị sản phẩm của mọi danh mục con ở mọi tầng (Điện thoại, Điện thoại > Phụ kiện...). Không cần dựng cả cây trong Java; PostgreSQL duyệt cây ngay trong database bằng CTE đệ quy:

```sql
WITH RECURSIVE subtree AS (
    SELECT id, parent_id, name, 1 AS depth
    FROM categories
    WHERE id = :rootId                                   -- điểm bắt đầu: "Điện tử"
  UNION ALL
    SELECT c.id, c.parent_id, c.name, s.depth + 1
    FROM categories c
    JOIN subtree s ON c.parent_id = s.id                 -- đi xuống một tầng
    WHERE s.depth < 10                                   -- giới hạn độ sâu
) CYCLE id SET is_cycle USING path                       -- PostgreSQL 14+: dừng khi gặp lại một nút
SELECT p.*
FROM products p
WHERE p.category_id IN (SELECT id FROM subtree WHERE NOT is_cycle);
```

Cách câu lệnh chạy:

1. Phần trước `UNION ALL` cho tập khởi đầu (nút gốc).
2. Phần sau được lặp lại: mỗi vòng nối các dòng **vừa tìm được ở vòng trước** với bảng `categories` để tìm con của chúng.
3. Dừng khi một vòng không tìm thêm được dòng nào.
4. `CYCLE` ghi lại đường đi và đánh dấu khi gặp lại một nút đã có, chặn vòng lặp vô hạn do dữ liệu lỗi (danh mục A là cha của B, B lại là cha của A). Phiên bản PostgreSQL cũ hơn dùng giới hạn `depth` như trên làm lưới an toàn.

Cần index trên `categories(parent_id)` để mỗi vòng lặp tra con nhanh. Với cây đọc rất nhiều và hiếm khi đổi, có thể lưu sẵn đường dẫn (cột `path` dạng `/1/4/17/`, hoặc kiểu `ltree` của PostgreSQL) để lấy cả cây con bằng một điều kiện tiền tố, đổi lại việc di chuyển một nhánh phải cập nhật đường dẫn của mọi nút trong nhánh đó.

### 4.4 Duyệt cây bằng `switch` theo kiểu

Hoá đơn điện tử phải liệt kê **từng sản phẩm** trong combo (cơ quan thuế yêu cầu), kèm giá đã phân bổ chiết khấu. Đây là thao tác cần phân biệt leaf và composite, nên dùng `switch` trên `sealed interface` thay vì thêm method vào mọi node:

```java
List<InvoiceLine> flatten(CatalogItem item, double priceFactor) {
    return switch (item) {
        case Product p -> List.of(new InvoiceLine(p.name(), Math.round(p.listPrice() * priceFactor)));
        case Gift g    -> List.of(new InvoiceLine(g.name() + " (quà tặng)", 0));
        case Combo c   -> c.children().stream()
                .flatMap(child -> flatten(child, priceFactor * (100 - c.discountPercent()) / 100.0).stream())
                .toList();
    };                                                         // sealed: thiếu một loại là lỗi biên dịch
}
```

Mỗi tầng combo nhân thêm hệ số chiết khấu của nó xuống các con, nên sản phẩm nằm sâu hai tầng nhận cả hai mức giảm. Làm tròn từng dòng có thể làm tổng hoá đơn lệch vài đồng so với `price()` của combo; cách xử lý là dồn phần chênh vào dòng cuối (bài Kiểu dữ liệu, mục chia tiền).

Kiểm chứng bằng test: với combo ở mục 3.1, tổng các dòng của `flatten` phải bằng đúng `price()` của gốc (18.855.000 đồng) sau khi xử lý phần làm tròn, và số dòng bằng số sản phẩm lá (3 dòng).

## 5. Bẫy thường gặp và sự cố

### 5.1 Chu trình gây `StackOverflowError`

- **Triệu chứng:** trang danh mục treo rồi lỗi 500; log có `StackOverflowError`.
- **Nguyên nhân:** người quản trị kéo danh mục "Laptop" vào trong "Laptop gaming", vốn là con của "Laptop".

```flow
title: Chu trình trong cây: đệ quy không bao giờ chạm đáy
actors: CategoryService, Laptop, Laptop gaming
CategoryService -> Laptop: countProducts()
Laptop -> Laptop gaming: countProducts() | Laptop gaming là con của Laptop.
Laptop gaming -> Laptop: countProducts() | Sau khi kéo thả sai, Laptop cũng là con của Laptop gaming.
Laptop -> Laptop gaming: countProducts() | Lặp mãi, mỗi vòng thêm một khung stack.
Laptop gaming -x CategoryService: StackOverflowError
note: Chặn khi LƯU (không cho làm con của hậu duệ) và khi DỰNG cây (kiểm tra đường đi)
```

- **Cách phát hiện:** kiểm tra chu trình khi dựng cây như mục 4.2; truy vấn đệ quy định kỳ tìm chu trình trong bảng.
- **Cách sửa:** chặn khi lưu, kiểm tra khi dựng, composite bất biến khi có thể.

### 5.2 N+1 khi dựng cây

- **Triệu chứng:** mở cây danh mục 2.000 nút tốn 2.000 câu truy vấn.
- **Nguyên nhân:** mỗi nút tự truy vấn danh sách con của nó (`findByParentId`).
- **Cách sửa:** đọc cả bảng (hoặc cả nhánh bằng `WITH RECURSIVE`) một lần, dựng cây trong bộ nhớ như mục 4.2; cache cây vì danh mục ít thay đổi.

### 5.3 Interface chung đầy method "không áp dụng"

- **Triệu chứng:** `Product.addChild()` ném `UnsupportedOperationException`.
- **Nguyên nhân:** đặt method quản lý con ở interface chung để "đối xử như nhau tuyệt đối".
- **Cách sửa:** method quản lý con chỉ ở composite; interface chung chỉ chứa thao tác có nghĩa với mọi phần tử. Đây là lựa chọn "an toàn kiểu" thay vì "trong suốt" mà GoF đã bàn.

:::tip Cây ít đổi, đọc nhiều: tính trước
Tổng số sản phẩm của mỗi nhánh danh mục có thể tính một lần khi cây thay đổi và lưu lại, thay vì đệ quy ở mỗi request. Composite vẫn là nơi định nghĩa phép tính; chỉ thời điểm tính thay đổi.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Composite | `instanceof` + đệ quy | Truy vấn đệ quy SQL |
|---|---|---|---|
| Thêm loại phần tử | Thêm một class | Sửa mọi nơi dùng | Sửa SQL |
| Thêm thao tác | Thêm method vào mọi class (hoặc dùng Visitor/switch) | Viết thêm một hàm | Viết thêm câu SQL |
| Cây rất lớn | Tốn bộ nhớ khi dựng | Như Composite | Tốt |
| Test | Unit test thuần | Unit test thuần | Cần database |

```text
Dữ liệu lồng nhau, nhiều thao tác cần chạy trên cây?   -> Composite
Hay thêm thao tác mới trên cây kiểu cố định?            -> Composite + Visitor / sealed + switch
Cây khổng lồ, chỉ cần tổng hợp?                         -> truy vấn đệ quy SQL, hoặc tính trước
Danh sách phẳng?                                        -> không cần Composite
```

## 7. Góc phỏng vấn

:::interview "Composite pattern giải quyết bài toán gì? Ví dụ combo sản phẩm."
Cho leaf và nhóm cùng một interface; composite giữ danh sách con kiểu interface đó và cài đặt thao tác bằng cách gộp kết quả của các con. Client gọi trên gốc, không cần `instanceof`, cây sâu bao nhiêu cũng được. Ví dụ: `Combo.price()` = tổng `price()` của con trừ chiết khấu; thêm `Gift` là thêm một leaf. Điểm cộng: nêu lựa chọn đặt `addChild` ở interface chung hay chỉ ở composite, và giữ cây bất biến để tránh chu trình. Bị trừ điểm: vẫn dùng `instanceof` ở client.
:::

:::interview "Dựng cây danh mục từ bảng có parent_id: chống vòng lặp, độ sâu và hiệu năng thế nào?"
Đọc cả bảng (hoặc cả nhánh bằng `WITH RECURSIVE`) một lần, nhóm theo `parent_id`, dựng cây trong bộ nhớ: tránh N+1. Khi dựng, giữ tập nút trên đường đi hiện tại để phát hiện chu trình, đặt giới hạn độ sâu. Chặn chu trình ngay khi lưu (không cho làm con của hậu duệ). Cache cây vì ít thay đổi, tính trước các số tổng hợp. Bị trừ điểm: mỗi nút một truy vấn, không nghĩ tới dữ liệu sai do người dùng nhập.
:::

## Key takeaways

- Composite cho leaf và nhóm cùng một interface; thao tác trên cây là một lời gọi trên gốc.
- Leaf trả lời về chính nó, composite trả lời cách gộp các con; viết đúng hai câu đó là đủ cho mọi độ sâu.
- Composite bất biến không thể chứa chính nó; cây dựng từ database phải kiểm tra chu trình và độ sâu.
- Dựng cây bằng một truy vấn rồi ghép trong bộ nhớ, tránh N+1.
- Method quản lý con chỉ đặt ở composite để leaf không phải ném UnsupportedOperationException.
