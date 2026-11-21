---
id: art-visitor-pattern
slug: visitor-pattern
title: "Visitor pattern: thêm thao tác mới cho cây kiểu cố định"
summary: "Visitor thêm thao tác mới cho cây kiểu cố định mà không sửa các kiểu đó: double dispatch, accept và visit, FileVisitor của NIO, trade-off thêm thao tác và thêm kiểu, so với sealed + switch của Java 21."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 17
tags: [visitor, behavioral, double-dispatch, composite, file-visitor, sealed, pattern-matching]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-58, q-design-pattern-59]
relatedArticles: [composite-pattern, iterator-pattern, interpreter-pattern, design-patterns-modern-java]
---

Cây danh mục sản phẩm có sáu loại phần tử, và mỗi tháng có thêm một thao tác mới trên cây: tính thuế, tính cân nặng, xuất hoá đơn, kiểm tra tồn kho. Thêm method vào sáu class cho mỗi thao tác làm các class đó phình ra và trộn lẫn đủ loại trách nhiệm. Visitor là pattern đưa mỗi thao tác ra một class riêng, và dùng một kỹ thuật gọi là **double dispatch** để vẫn chọn đúng code cho từng loại phần tử. Visitor nổi tiếng là khó hiểu; bài này đi từ lý do vì sao Java cần nó, tới lý do vì sao Java 21 nhiều khi không cần nó nữa.

## 1. Tổng quan: Visitor là gì và tại sao cần

Mục này trả lời: thêm thao tác mới cho một cây kiểu cố định gặp khó gì, và Visitor giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

Cây sản phẩm của **ShopNow** gồm `Product`, `Combo`, `Gift`, `DigitalProduct`, `Service`, `Bundle`. Tập kiểu này gần như không đổi trong một năm. Ngược lại, thao tác trên cây tăng đều: tính thuế VAT (mỗi loại một quy tắc), tính cân nặng vận chuyển, xuất dòng hoá đơn, xuất dữ liệu cho sàn đối tác. Mỗi thao tác mới thêm một method vào cả sáu class; class `Product` giờ biết về thuế, vận chuyển, hoá đơn và định dạng của sàn đối tác. Đội thuế muốn sửa quy tắc thuế phải chạm vào class mà đội catalog sở hữu.

Cách thay thế là viết thao tác bên ngoài với chuỗi `if (item instanceof Product) ... else if (item instanceof Combo) ...`; nhưng thêm loại thứ bảy thì không có gì nhắc bạn sửa các chuỗi `instanceof` đó.

### 1.2 Visitor là gì

**Visitor** là pattern cho phép định nghĩa **thao tác mới** trên một cấu trúc object mà **không sửa class** của các phần tử. Mỗi thao tác là một class visitor với một method `visit` cho mỗi loại phần tử; mỗi phần tử có một method `accept(visitor)` gọi lại đúng method `visit` dành cho nó.

Hình dung một thanh tra thuế đi qua các cửa hàng trong một khu chợ: mỗi cửa hàng (phần tử) chỉ cần "mở cửa đón thanh tra" (`accept`); thanh tra (visitor) mang theo quy tắc riêng cho tiệm vàng, tiệm thuốc, quán ăn. Mai có đoàn kiểm tra an toàn thực phẩm thì đó là một visitor khác, cửa hàng không phải thay đổi gì. Phép so sánh dừng ở chỗ: khi chợ mở thêm loại cửa hàng mới, **mọi đoàn** thanh tra đều phải bổ sung quy tắc cho loại đó.

```text
 Phần tử (ít đổi):  Product, Combo, Gift   -- mỗi cái có accept(visitor)
 Thao tác (hay thêm): TaxVisitor, WeightVisitor, InvoiceVisitor -- mỗi cái có visit(Product), visit(Combo), visit(Gift)
```

### 1.3 Dùng để làm gì

- Nhiều thao tác trên một cây kiểu ổn định: catalog sản phẩm, cây điều kiện khuyến mãi, cây cú pháp (AST) của một ngôn ngữ nhỏ.
- Duyệt cấu trúc phức tạp với logic duyệt đóng gói sẵn. Trong JDK: `FileVisitor` và `Files.walkFileTree()`; `ElementVisitor` của API xử lý annotation; công cụ như ASM (đọc bytecode) dùng Visitor rộng rãi.

### 1.4 Vì sao chọn Visitor (và khi nào không)

| Cách làm | Thêm thao tác | Thêm kiểu | Phát hiện thiếu trường hợp |
|---|---|---|---|
| Method trong mỗi class (đa hình) | Sửa mọi class | Dễ: một class mới | Compiler (method abstract) |
| `instanceof` bên ngoài | Dễ: một hàm | Phải tìm mọi chuỗi `if` | Không |
| **Visitor** | Dễ: một visitor | Sửa interface visitor và mọi visitor | Compiler |
| **sealed + switch (Java 21)** | Dễ: một method | Sửa mọi `switch` | Compiler (không `default`) |

**Khi nào không nên dùng:** tập kiểu hay thay đổi (thêm loại thường xuyên hơn thêm thao tác): giữ đa hình thông thường. Codebase Java 21 với cây kiểu do bạn kiểm soát: sealed + switch gọn hơn hẳn (mục 6).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Composite pattern](composite-pattern) (Visitor hay đi cùng cây Composite).

- **Mục 2**: thuật ngữ, đặc biệt single dispatch và double dispatch.
- **Mục 3**: vì sao overload không tự chọn theo kiểu thật; double dispatch qua `accept`/`visit`; visitor đi qua cây (có sơ đồ động).
- **Mục 4**: `TaxVisitor` cho catalog; `FileVisitor` của NIO.
- **Mục 5–6**: bẫy và so sánh với sealed + switch.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Element** | Phần tử của cấu trúc, có `accept(visitor)` | `Product`, `Combo` |
| **Visitor** | Interface có một `visit` cho mỗi loại phần tử | `CatalogVisitor<R>` |
| **Concrete visitor** | Một thao tác cụ thể | `TaxVisitor` |
| **Single dispatch** | Chọn method theo kiểu thật của **một** object (object được gọi) | Override thông thường |
| **Overload resolution** | Chọn overload lúc biên dịch theo kiểu **khai báo** của tham số | `visit(CatalogItem)` vs `visit(Product)` |
| **Double dispatch** | Chọn code theo kiểu thật của **hai** object | `item.accept(v)` rồi `v.visit(this)` |

**Mô hình tư duy:** Visitor là cách giả lập double dispatch trong ngôn ngữ chỉ có single dispatch. Lần dispatch thứ nhất chọn **phần tử**, lần thứ hai chọn **thao tác**.

## 3. Cơ chế hoạt động

### 3.1 Vì sao không gọi thẳng `visitor.visit(item)`

Nếu `item` khai báo là `CatalogItem`, lời gọi `taxVisitor.visit(item)` được compiler chọn overload **lúc biên dịch** theo kiểu khai báo. Không có `visit(CatalogItem)` thì lỗi biên dịch; có thì luôn chạy bản tổng quát, không bao giờ chạy `visit(Product)`. JVM chỉ đa hình theo object **được gọi** (`taxVisitor`), không theo tham số.

### 3.2 Double dispatch qua `accept` và `visit`

```flow
title: Double dispatch trong Visitor
actors: Code gọi, item (Product), TaxVisitor
Code gọi -> item (Product): item.accept(visitor) | Lần 1: đa hình theo kiểu thật của item, nên Product.accept() chạy.
item (Product) -> TaxVisitor: visitor.visit(this) | Trong Product, this có kiểu khai báo Product nên compiler chọn overload visit(Product).
TaxVisitor -> TaxVisitor: visit(Product p) | Lần 2: đa hình theo kiểu thật của visitor, nên TaxVisitor.visit(Product) chạy.
TaxVisitor --> Code gọi: tiền thuế của sản phẩm
```

Mẹo nằm ở dòng thứ hai: bên trong `Product.accept()`, `this` có kiểu **khai báo** là `Product`, nên overload đúng được chọn ngay lúc biên dịch.

### 3.3 Visitor đi qua cây Composite

```flow
title: TaxVisitor đi qua combo: mỗi phần tử tự gọi lại đúng visit
actors: InvoiceService, Combo, TaxVisitor, Laptop (Product), Quà tặng (Gift)
InvoiceService -> Combo: accept(taxVisitor)
Combo -> TaxVisitor: visit(Combo)
TaxVisitor -> Laptop (Product): child.accept(this) | Visitor tự duyệt các con của combo.
Laptop (Product) -> TaxVisitor: visit(Product): 10% x 20.000.000
TaxVisitor -> Quà tặng (Gift): child.accept(this)
Quà tặng (Gift) -> TaxVisitor: visit(Gift): 0 | Quy tắc thuế của quà tặng nằm trong TaxVisitor, không nằm trong Gift.
TaxVisitor --> InvoiceService: tổng thuế 2.000.000
```

Toàn bộ quy tắc thuế nằm trong `TaxVisitor`; đội thuế sửa một class, không chạm vào các class catalog.

### 3.4 Thêm thao tác dễ, thêm kiểu khó: bài toán biểu thức

Visitor đánh đổi một chiều mở rộng lấy chiều kia. Với đa hình thông thường (mỗi class tự cài `tax()`, `weight()`), thêm **kiểu** mới dễ (một class mới, cài đủ method) nhưng thêm **thao tác** mới khó (sửa mọi class). Visitor đảo ngược: thêm thao tác là thêm một visitor, nhưng thêm kiểu mới buộc sửa interface visitor và **mọi** visitor hiện có. Vấn đề kinh điển này được gọi là *expression problem*.

| | Đa hình trong class | Visitor |
|---|---|---|
| Thêm loại phần tử (`DigitalProduct`) | Một class mới | Sửa interface visitor và mọi visitor |
| Thêm thao tác (tính phí đóng gói) | Sửa mọi class | Một visitor mới |
| Logic một thao tác nằm ở | Rải trong mọi class | Một chỗ |

Visitor vì vậy hợp khi tập kiểu **ổn định** và tập thao tác **tăng dần** (thuế, cân nặng, xuất hoá đơn, xuất XML cho cơ quan thuế...), đúng trường hợp của catalog.

**Java 21 thay đổi bức tranh.** Với `sealed interface` và `switch` theo kiểu (mục 4.3), một thao tác mới là một method có `switch` đủ mọi kiểu; compiler báo lỗi khi thêm kiểu mới mà chưa xử lý, đúng sự an toàn mà Visitor mang lại, nhưng không cần `accept` và double dispatch. Visitor cổ điển vẫn đáng dùng khi:

1. Tập kiểu không thể `sealed` (thư viện cho phép bên ngoài thêm kiểu, nhưng vẫn muốn mỗi kiểu tự gọi đúng `visit`).
2. API của thư viện đã dùng nó: `javax.lang.model` (`ElementVisitor` cho annotation processor), ASM (`ClassVisitor` duyệt bytecode theo kiểu sự kiện), `FileVisitor` của NIO (mục 4.2).
3. Cần chạy trên Java cũ hơn 21.

### 3.5 Ai chịu trách nhiệm duyệt cấu trúc

Ở mục 3.3, chính visitor duyệt các con của combo. Có ba lựa chọn, mỗi lựa chọn một hệ quả:

1. **Visitor duyệt** (`visitCombo` tự gọi `child.accept(this)`): mỗi visitor quyết định duyệt thế nào, có thể bỏ qua nhánh không cần (pruning), nhưng code duyệt lặp lại ở mọi visitor.
2. **Phần tử duyệt** (`Combo.accept` gọi `visitCombo` rồi tự gọi `accept` cho các con): cách duyệt viết một lần, nhưng visitor không điều khiển được thứ tự hay việc dừng sớm.
3. **Một bộ duyệt riêng** (như `Files.walkFileTree` gọi `FileVisitor`): bộ duyệt hỏi visitor sau mỗi bước nên làm gì tiếp (`CONTINUE`, `SKIP_SUBTREE`, `TERMINATE`), kết hợp ưu điểm của hai cách trên.

Visitor có trạng thái tích luỹ (bộ cộng dồn tổng thuế trong field) chỉ dùng cho **một** lần duyệt và không chia sẻ giữa thread; visitor trả kết quả qua giá trị trả về (`CatalogVisitor<R>` ở mục 4.1) thì không có vấn đề này.

## 4. Sử dụng trong thực tế

### 4.1 Visitor cho catalog

Interface visitor dùng generic `R` cho kết quả. Để ý mỗi phần tử chỉ có một dòng `accept`.

```java
public interface CatalogVisitor<R> {
    R visitProduct(Product p);
    R visitCombo(Combo c);
    R visitGift(Gift g);
}

public interface CatalogItem { <R> R accept(CatalogVisitor<R> v); }

public record Product(String name, long price, TaxClass taxClass) implements CatalogItem {
    public <R> R accept(CatalogVisitor<R> v) { return v.visitProduct(this); }
}
public record Gift(String name) implements CatalogItem {
    public <R> R accept(CatalogVisitor<R> v) { return v.visitGift(this); }
}
public record Combo(String name, List<CatalogItem> children) implements CatalogItem {
    public <R> R accept(CatalogVisitor<R> v) { return v.visitCombo(this); }
}
```

Đặt tên `visitProduct`, `visitCombo` thay vì overload `visit(...)` giúp đọc stack trace dễ hơn và tránh nhầm overload. Thao tác tính thuế là một class riêng:

```java
public class TaxVisitor implements CatalogVisitor<Long> {
    public Long visitProduct(Product p) {
        return switch (p.taxClass()) {
            case STANDARD -> p.price() * 10 / 100;
            case REDUCED -> p.price() * 5 / 100;
            case EXEMPT -> 0L;
        };
    }
    public Long visitCombo(Combo c) {
        return c.children().stream().mapToLong(child -> child.accept(this)).sum();
    }
    public Long visitGift(Gift g) { return 0L; }
}

long tax = combo.accept(new TaxVisitor());
```

Thêm thao tác "tính cân nặng" là thêm `WeightVisitor`; không class catalog nào đổi. Thêm loại `DigitalProduct` thì interface `CatalogVisitor` thêm `visitDigitalProduct` và **mọi** visitor lỗi biên dịch cho tới khi được bổ sung: đó là cái giá, và cũng là sự bảo vệ.

### 4.2 `FileVisitor` của NIO

JDK dùng Visitor để duyệt cây thư mục: `Files.walkFileTree()` lo việc duyệt, bạn viết visitor cho từng loại "sự kiện" (vào thư mục, gặp file, ra khỏi thư mục, lỗi). Ví dụ tính dung lượng ảnh sản phẩm, bỏ qua thư mục tạm:

```java
long[] total = {0};
Files.walkFileTree(Path.of("/data/product-images"), new SimpleFileVisitor<>() {
    @Override
    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
        return dir.getFileName().toString().equals("tmp") ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
    }
    @Override
    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
        total[0] += attrs.size();
        return FileVisitResult.CONTINUE;
    }
    @Override
    public FileVisitResult visitFileFailed(Path file, IOException e) {
        log.warn("Không đọc được {}", file, e);
        return FileVisitResult.CONTINUE;                // một file lỗi không dừng cả lượt duyệt
    }
});
```

```flow
title: walkFileTree duyệt, visitor quyết định từng bước
actors: Files.walkFileTree, Visitor của bạn, Hệ thống file
Files.walkFileTree -> Hệ thống file: đọc /data/product-images
Files.walkFileTree -> Visitor của bạn: preVisitDirectory(product-images)
Visitor của bạn --> Files.walkFileTree: CONTINUE
Files.walkFileTree -> Visitor của bạn: visitFile(sp-001.jpg, 240 KB) | Mỗi file một lần gọi.
Files.walkFileTree -> Visitor của bạn: preVisitDirectory(tmp)
Visitor của bạn --> Files.walkFileTree: SKIP_SUBTREE | Visitor điều khiển việc duyệt: bỏ qua cả nhánh tmp.
Files.walkFileTree -> Visitor của bạn: visitFileFailed(sp-404.jpg, AccessDenied)
Visitor của bạn --> Files.walkFileTree: CONTINUE | Ghi log và đi tiếp.
```

Logic duyệt (đệ quy, thứ tự, theo dõi liên kết) được đóng gói sẵn; visitor chỉ viết phần "làm gì ở mỗi nút" và có thể điều khiển việc duyệt bằng giá trị trả về.

### 4.3 Cùng thao tác viết bằng `sealed` và `switch` (Java 21)

So sánh trực tiếp: tính thuế cho cùng cây catalog, không có `accept`, không có interface visitor:

```java
public sealed interface CatalogItem permits Product, Combo, Gift {}
public record Product(String name, long price, TaxClass taxClass) implements CatalogItem {}
public record Gift(String name) implements CatalogItem {}
public record Combo(String name, List<CatalogItem> children) implements CatalogItem {}

public final class Taxes {
    private Taxes() {}

    public static long of(CatalogItem item) {
        return switch (item) {
            case Product p -> switch (p.taxClass()) {
                case STANDARD -> p.price() * 10 / 100;
                case REDUCED  -> p.price() * 5 / 100;
                case EXEMPT   -> 0L;
            };
            case Gift g    -> 0L;
            case Combo c   -> c.children().stream().mapToLong(Taxes::of).sum();
        };
    }
}
```

| Tiêu chí | Visitor cổ điển (mục 4.1) | `sealed` + `switch` |
|---|---|---|
| Thêm thao tác | Một class visitor | Một method có `switch` |
| Thêm kiểu | Sửa interface và mọi visitor | Sửa mọi `switch` (compiler chỉ ra từng chỗ) |
| Code phụ trong mỗi phần tử | `accept` ở mỗi record | Không có |
| Truyền trạng thái, kết quả | Field của visitor hoặc kiểu `R` | Tham số và giá trị trả về bình thường |
| Phiên bản Java | Mọi phiên bản | 21+ |

Với code mới trên Java 21+, cách thứ hai thường gọn và rõ hơn. Lưu ý: chỉ có `switch` **không** `default` mới được compiler kiểm tra đủ kiểu; thêm `default` là mất đúng lợi ích đó.

### 4.4 Visitor thứ hai và test cho cả hai

Thêm thao tác "tổng cân nặng để tính phí vận chuyển" (giả sử `Product` có thêm `weightGram`) không chạm vào class catalog nào:

```java
public class WeightVisitor implements CatalogVisitor<Integer> {
    public Integer visitProduct(Product p) { return p.weightGram(); }
    public Integer visitGift(Gift g)       { return 150; }                    // quà tặng: hộp cố định 150 g
    public Integer visitCombo(Combo c) {
        return c.children().stream().mapToInt(child -> child.accept(this)).sum();
    }
}
```

Test dùng cùng một cây mẫu cho mọi visitor, để mỗi thao tác được kiểm tra trên cùng dữ liệu, kể cả combo lồng combo:

```java
class CatalogVisitorTest {
    static final CatalogItem OFFICE = new Combo("Gói văn phòng", List.of(
            new Product("Laptop", 20_000_000, TaxClass.STANDARD, 1_800),
            new Combo("Phụ kiện", List.of(
                    new Product("Sách hướng dẫn", 200_000, TaxClass.EXEMPT, 300),
                    new Gift("Túi vải")))));

    @Test
    void taxCoversNestedCombos() {
        assertThat(OFFICE.accept(new TaxVisitor())).isEqualTo(2_000_000L);   // chỉ laptop chịu 10%
    }

    @Test
    void weightIncludesGiftPackaging() {
        assertThat(OFFICE.accept(new WeightVisitor())).isEqualTo(1_800 + 300 + 150);
    }
}
```

Khi thêm loại `DigitalProduct`, compiler buộc mọi visitor cài `visitDigitalProduct`; test với cây mẫu có thêm một sản phẩm số khẳng định từng visitor xử lý đúng (cân nặng 0, thuế theo quy định riêng), thay vì chỉ "biên dịch được".

## 5. Bẫy thường gặp và sự cố

### 5.1 Overload `visit` bị chọn sai

- **Triệu chứng:** visitor luôn chạy nhánh tổng quát, không bao giờ chạy `visit(Product)`.
- **Nguyên nhân:** gọi `visitor.visit(item)` trực tiếp với `item` khai báo là interface, thay vì `item.accept(visitor)`.
- **Cách sửa:** luôn đi qua `accept`; đặt tên method khác nhau (`visitProduct`) để không thể nhầm overload.

### 5.2 Visitor mặc định nuốt kiểu mới

- **Triệu chứng:** thêm `DigitalProduct`, mọi thứ biên dịch được, nhưng hoá đơn bỏ sót sản phẩm số.
- **Nguyên nhân:** dùng lớp cơ sở visitor có cài đặt mặc định (trả 0, không làm gì) cho mọi `visit`, nên visitor cũ "nhận" kiểu mới mà không ai quyết định gì.
- **Cách sửa:** visitor nghiệp vụ quan trọng cài trực tiếp interface để compiler buộc xử lý kiểu mới; lớp cơ sở có mặc định chỉ dành cho visitor thật sự chỉ quan tâm vài kiểu.

### 5.3 Visitor phá đóng gói

- **Triệu chứng:** phần tử phải mở getter cho mọi field nội bộ để visitor tính toán.
- **Nguyên nhân:** logic nằm ngoài class buộc class lộ dữ liệu.
- **Cách sửa:** chấp nhận ở mức dữ liệu công khai (record là tự nhiên); logic cần trạng thái nội bộ phức tạp thì để trong class (đa hình) thay vì visitor.

:::pitfall Dùng Visitor cho cây hay thêm kiểu
Nếu mỗi tháng thêm một loại phần tử mà thao tác thì cố định, Visitor biến mỗi lần thêm kiểu thành một lần sửa mọi visitor. Khi đó đa hình thông thường (method trong mỗi class) là lựa chọn đúng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Đa hình (method trong class) | Visitor | sealed + switch (Java 21) |
|---|---|---|---|
| Thêm kiểu | Dễ | Sửa mọi visitor | Sửa mọi `switch` |
| Thêm thao tác | Sửa mọi class | Dễ | Dễ |
| Nghi thức | Ít | Nhiều (`accept`, interface visitor) | Ít |
| Compiler bắt thiếu | Có | Có | Có (nếu không `default`) |
| Kiểu không do bạn kiểm soát | Được | Được (nếu có `accept`) | Không (cần sealed) |

Với Java 21 và cây kiểu nằm trong module của bạn, sealed + switch giải cùng bài toán mà không cần `accept`:

```java
long tax(CatalogItem item) {
    return switch (item) {
        case Product p -> taxOf(p);
        case Combo c   -> c.children().stream().mapToLong(this::tax).sum();
        case Gift g    -> 0;
    };   // CatalogItem là sealed: thiếu case là lỗi biên dịch
}
```

So sánh chi tiết nằm ở bài [Design pattern trong Java hiện đại](design-patterns-modern-java). Visitor vẫn có lý khi kiểu không sealed được, khi cần đóng gói logic duyệt (như `FileVisitor`), hoặc khi chưa lên Java 21.

## 7. Góc phỏng vấn

:::interview "Visitor pattern là gì? Khi nào thêm thao tác dễ nhưng thêm kiểu khó?"
Visitor đưa mỗi thao tác trên một cấu trúc object ra một class riêng, có một `visit` cho mỗi loại phần tử; phần tử có `accept(visitor)` gọi `visitor.visit(this)` (double dispatch). Thêm thao tác là thêm một visitor, không sửa phần tử; thêm kiểu phần tử phải sửa interface visitor và mọi visitor. Vì vậy hợp với cây kiểu ổn định, thao tác hay thêm (catalog, AST). Điểm cộng: nói Java chỉ có single dispatch nên cần `accept`, và so với sealed + switch của Java 21. Bị trừ điểm: không giải thích được vì sao cần `accept`.
:::

:::interview "FileVisitor của NIO dùng Visitor thế nào?"
`Files.walkFileTree()` đóng gói việc duyệt cây thư mục (đệ quy, thứ tự); bạn truyền một `FileVisitor` với các method `preVisitDirectory`, `visitFile`, `visitFileFailed`, `postVisitDirectory`. Visitor điều khiển việc duyệt bằng giá trị trả về: `CONTINUE`, `SKIP_SUBTREE`, `SKIP_SIBLINGS`, `TERMINATE`. Ví dụ: tính dung lượng, bỏ qua thư mục tạm, ghi log file lỗi mà không dừng. Đây là Visitor kết hợp với việc đóng gói logic duyệt.
:::

## Key takeaways

- Visitor đưa mỗi thao tác ra một class riêng; thêm thao tác không sửa các phần tử.
- Java chỉ có single dispatch; accept rồi visit(this) tạo ra double dispatch để chọn đúng code cho từng kiểu.
- Thêm thao tác dễ, thêm kiểu khó: dùng Visitor khi cây kiểu ổn định và thao tác hay thêm.
- Visitor nghiệp vụ cài trực tiếp interface để compiler buộc xử lý kiểu mới; đừng để mặc định nuốt kiểu mới.
- Java 21 với cây sealed do bạn kiểm soát: switch pattern matching thường gọn hơn Visitor.
