---
id: art-visitor-pattern
slug: visitor-pattern
title: "Visitor pattern: thêm thao tác mới cho cây kiểu cố định"
summary: "Hiểu đúng Visitor và double dispatch trong Java: tách thao tác khỏi cây Composite, dùng FileVisitor của NIO đúng cách, và biết khi nào sealed interface + switch pattern matching ở Java 21 thay gọn Visitor cổ điển."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 21
tags: [visitor, behavioral, double-dispatch, composite, file-visitor, sealed, pattern-matching]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-58, q-design-pattern-59]
relatedArticles: [composite-pattern, iterator-pattern, interpreter-pattern, design-patterns-modern-java]
---

Visitor là pattern hay bị phàn nàn "vòng vo, khó đọc" nhất trong bộ GoF — đơn giản vì người học thường nhìn vào `accept(visitor)` rồi `visitor.visit(this)` mà không thấy vấn đề thực sự của hệ thống kiểu trong Java. Trong codebase thật, cây danh mục sản phẩm có 5–6 loại phần tử gần như không đổi cả năm, nhưng mỗi tháng lại mọc thêm một thao tác mới: tính thuế VAT, tính cân nặng giao vận, xuất dòng hoá đơn, xuất XML sàn đối tác. Bài này đi thẳng từ nỗi đau đó tới cơ chế **double dispatch**, chỉ cách dùng `FileVisitor` trong JDK NIO không dính bẫy, và chốt rõ khi nào **Java 21 `sealed interface` + `switch` pattern matching** thay thế gọn luôn Visitor cổ điển.

*(Đã quen double dispatch? Bạn có thể lướt qua Mục 1–2 rồi nhảy thẳng tới Mục 3 để so với `sealed` + `switch` Java 21 và Mục 4 để xem `FileVisitor` kèm unit test `@TempDir`.)*

## 1. Bài toán thực tế và bản chất của Visitor

### 1.1 Nỗi đau trong codebase: class dữ liệu phình to và chuỗi `instanceof` dễ sót

Trong hệ thống **ShopNow**, cây danh mục sản phẩm gồm `Product`, `Combo`, `Gift`, `DigitalProduct`, `Service`. Tập kiểu này rất ổn định, nhưng các đội nghiệp vụ lại liên tục yêu cầu thêm thao tác mới chạy trên cây. Nếu nhồi hết method vào các class catalog, `Product` sớm biến thành thùng chứa đủ thứ không liên quan:

```java
// TRƯỚC KHI TÁCH (Cách 1): nhồi mọi thao tác vào class dữ liệu của đội Catalog
public record Product(String name, long price, TaxClass taxClass, int weightGram)
        implements CatalogItem {
    public long vatAmount() { /* luật của đội Thuế */ }
    public int shippingWeight() { /* luật của đội Vận chuyển */ }
    public InvoiceLine toInvoiceLine() { /* luật của đội Kế toán */ }
    public PartnerFeedRow toPartnerFeed() { /* luật của đội Đối tác */ }
}

// TRƯỚC KHI TÁCH (Cách 2): kéo ra ngoài bằng chuỗi instanceof -> dễ sót khi thêm kiểu mới
long taxOf(CatalogItem item) {
    if (item instanceof Product p) {
        return calcProductTax(p);
    } else if (item instanceof Combo c) {
        return c.children().stream().mapToLong(this::taxOf).sum();
    } else if (item instanceof Gift) {
        return 0L;
    }
    return 0L; // Điểm nổ: thêm DigitalProduct, compiler KHÔNG báo thiếu nhánh ở đây!
}
```

Cả hai cách đều để lại hậu quả rõ rệt trong PR hàng tuần:

- **Cách 1 phá vỡ quyền sở hữu (SRP):** đội Thuế muốn đổi công thức VAT phải mở PR sửa 6 class do đội Catalog quản lý; mỗi thao tác mới là một PR đụng toàn bộ cây kiểu.
- **Cách 2 mất an toàn lúc biên dịch:** chuỗi `if (instanceof)` kéo được logic ra ngoài, nhưng khi thêm loại `DigitalProduct`, nhánh mặc định ở cuối âm thầm trả `0L` và hoá đơn thiếu thuế mà không một cảnh báo biên dịch nào vang lên.

### 1.2 Bản chất và mô hình tư duy: Double Dispatch và Expression Problem

**Visitor** giải quyết đúng trục đau trên: **tách mỗi thao tác ra thành một class riêng** có một method `visit...` cho từng loại phần tử, còn mỗi phần tử giữ đúng một method `accept(visitor)` để chuyển quyền xử lý về cho visitor.

Vì sao trong Java bạn **không thể gọi thẳng** `taxVisitor.visit(item)` khi `item` có kiểu khai báo là `CatalogItem`? Lý do nằm ở hai quy tắc của ngôn ngữ:

- **Single dispatch (đa hình đơn):** tại runtime, JVM chỉ chọn method override dựa trên kiểu thật của **một** object — đó là object đứng trước dấu chấm (`taxVisitor`).
- **Overload resolution (chọn nạp chồng lúc biên dịch):** đối với tham số truyền vào (`item`), trình biên dịch quyết định gọi overload nào dựa trên **kiểu khai báo lúc biên dịch**, không phải kiểu thật lúc chạy. Vì thế `visit(CatalogItem)` (nếu có) sẽ luôn được chọn, không bao giờ nhảy vào `visit(Product)`.

Visitor vượt qua giới hạn này bằng **double dispatch** (hai lần phân phối liên tiếp): lần 1 gọi `item.accept(visitor)` để JVM đa hình vào đúng class `Product`; lần 2 bên trong `Product.accept()`, `this` đã có kiểu khai báo chắc chắn là `Product`, nên `visitor.visitProduct(this)` gọi đúng nhánh của `TaxVisitor`.

Về mặt mở rộng, Visitor là một nửa của bài toán kinh điển **Expression Problem**:

```text
  Trục mở rộng    | Đa hình OOP          | Visitor
  ----------------|----------------------|---------------------------
  Thêm KIỂU mới   | Dễ: 1 class mới      | Khó: sửa mọi visitor
  Thêm THAO TÁC   | Khó: sửa mọi class   | Dễ: 1 class visitor mới
  Logic thao tác  | Rải trong mọi class  | Gom trọn trong 1 visitor
```

Chọn đa hình OOP khi tập kiểu tăng liên tục (cổng thanh toán, loại voucher); chỉ chọn Visitor (hoặc `sealed` + `switch` ở Mục 3) khi **tập kiểu ổn định còn thao tác tăng đều**.

## 2. Visitor cổ điển qua `accept` / `visit` trên cây Composite

### 2.1 Cơ chế Double Dispatch và duyệt cây `Combo`

Sơ đồ đầu tiên minh hoạ hai bước nhảy của double dispatch trên một `Product` đơn lẻ:

```flow
title: Double dispatch qua accept và visit
actors: Caller, Product, TaxVisitor
Caller -> Product: item.accept(taxVisitor) | Lần 1: JVM đa hình chọn đúng Product.accept().
Product -> TaxVisitor: visitor.visitProduct(this) | Bên trong Product, this có kiểu chắc chắn là Product.
TaxVisitor -> TaxVisitor: tính thuế cho Product | Lần 2: JVM đa hình chọn đúng TaxVisitor.
TaxVisitor --> Caller: 2.000.000
```

Khi cấu trúc là cây [Composite](composite-pattern) (`Combo` chứa các `Product`, `Gift` hoặc `Combo` lồng nhau), `TaxVisitor` duyệt đệ quy xuống từng phần tử con mà không cần sửa class catalog nào:

```flow
title: TaxVisitor duyệt cây Combo lồng phần tử con
actors: InvoiceService, Combo, TaxVisitor, LeafItem
InvoiceService -> Combo: accept(taxVisitor)
Combo -> TaxVisitor: visitCombo(this)
TaxVisitor -> LeafItem: child.accept(this) | Duyệt từng con: Laptop (Product) rồi Túi vải (Gift).
LeafItem -> TaxVisitor: visitProduct / visitGift | Mỗi lá tự gọi lại đúng method visit của nó.
TaxVisitor --> InvoiceService: tổng thuế 2.000.000 | Toàn bộ luật thuế gói gọn trong TaxVisitor.
```

### 2.2 Triển khai Java 21 sạch và Unit Test cho cả cây lồng nhau

Nên đặt tên method tường minh `visitProduct`, `visitCombo`, `visitGift` thay vì nạp chồng cùng tên `visit(...)` để đọc stack trace dễ hơn và loại bỏ hẳn rủi ro nhầm overload. Dùng generic `<R>` cho giá trị trả về giúp visitor **không cần giữ biến đếm mutable** (nên hoàn toàn thread-safe và dùng lại được làm Spring bean singleton):

```java
// SAU KHI TÁCH: phần tử chỉ giữ đúng 1 dòng accept, không biết gì về thuế hay cân nặng
public interface CatalogVisitor<R> {
    R visitProduct(Product p);
    R visitCombo(Combo c);
    R visitGift(Gift g);
}

public interface CatalogItem {
    <R> R accept(CatalogVisitor<R> visitor);
}

public record Product(String name, long price, TaxClass taxClass, int weightGram)
        implements CatalogItem {
    @Override
    public <R> R accept(CatalogVisitor<R> v) {
        return v.visitProduct(this);
    }
}

public record Gift(String name) implements CatalogItem {
    @Override
    public <R> R accept(CatalogVisitor<R> v) {
        return v.visitGift(this);
    }
}

public record Combo(String name, List<CatalogItem> children) implements CatalogItem {
    @Override
    public <R> R accept(CatalogVisitor<R> v) {
        return v.visitCombo(this);
    }
}
```

Mỗi thao tác của từng đội giờ là một class riêng biệt, hoàn toàn stateless:

```java
@Component
public class TaxVisitor implements CatalogVisitor<Long> {
    @Override
    public Long visitProduct(Product p) {
        return switch (p.taxClass()) {
            case STANDARD -> p.price() * 10 / 100;
            case REDUCED -> p.price() * 5 / 100;
            case EXEMPT -> 0L;
        };
    }

    @Override
    public Long visitCombo(Combo c) {
        return c.children().stream().mapToLong(child -> child.accept(this)).sum();
    }

    @Override
    public Long visitGift(Gift g) {
        return 0L;
    }
}

@Component
public class WeightVisitor implements CatalogVisitor<Integer> {
    @Override
    public Integer visitProduct(Product p) { return p.weightGram(); }

    @Override
    public Integer visitGift(Gift g) { return 150; } // vỏ hộp cố định 150 g

    @Override
    public Integer visitCombo(Combo c) {
        return c.children().stream().mapToInt(child -> child.accept(this)).sum();
    }
}
```

Một quyết định thiết kế cần lưu ý là **ai chịu trách nhiệm duyệt các phần tử con**:

- **Visitor tự duyệt** (như `visitCombo` ở trên): mỗi visitor chủ động thứ tự duyệt và có thể bỏ qua nhánh không cần thiết (*pruning*), đổi lại logic duyệt lặp lại ở các visitor.
- **Phần tử tự duyệt:** viết logic duyệt một lần trong `Combo.accept()`, nhưng visitor mất quyền dừng sớm hay bỏ qua nhánh.
- **Bộ duyệt độc lập:** như `Files.walkFileTree()` (Mục 4) — tách hẳn thuật toán duyệt ra ngoài và để visitor trả tín hiệu điều khiển.

Viết unit test dùng chung một cây mẫu có combo lồng nhau cho mọi visitor:

```java
class CatalogVisitorTest {
    private static final CatalogItem OFFICE_PACK = new Combo("Gói văn phòng", List.of(
        new Product("Laptop", 20_000_000L, TaxClass.STANDARD, 1_800),
        new Combo("Phụ kiện", List.of(
            new Product("Sách hướng dẫn", 200_000L, TaxClass.EXEMPT, 300),
            new Gift("Túi vải")
        ))
    ));

    @Test
    void calculatesTaxAndWeightAcrossNestedCombos() {
        assertThat(OFFICE_PACK.accept(new TaxVisitor())).isEqualTo(2_000_000L);
        assertThat(OFFICE_PACK.accept(new WeightVisitor())).isEqualTo(2_250);
    }
}
```

## 3. Java 21 `sealed interface` + Pattern Matching `switch`: khi nào thay gọn Visitor?

Từ **Java 21 (LTS)**, khi cây kiểu nằm hoàn toàn trong phạm vi kiểm soát của bạn, sự kết hợp giữa `sealed interface` (ra mắt Java 17) và **pattern matching cho `switch` + record pattern** giải quyết đúng bài toán của Visitor mà **xoá sạch toàn bộ `accept()` và interface `CatalogVisitor`**:

```java
// JAVA 21+: Không còn accept(), không còn CatalogVisitor
public sealed interface CatalogItem permits Product, Combo, Gift {}

public record Product(String name, long price, TaxClass taxClass, int weightGram)
        implements CatalogItem {}
public record Gift(String name) implements CatalogItem {}
public record Combo(String name, List<CatalogItem> children) implements CatalogItem {}

public final class CatalogOperations {
    private CatalogOperations() {}

    public static long taxOf(CatalogItem item) {
        return switch (item) {
            case Product(var name, var price, var taxClass, var w) -> switch (taxClass) {
                case STANDARD -> price * 10 / 100;
                case REDUCED -> price * 5 / 100;
                case EXEMPT -> 0L;
            };
            case Gift g -> 0L;
            case Combo(var name, var children) ->
                children.stream().mapToLong(CatalogOperations::taxOf).sum();
        }; // KHÔNG viết default: thêm DigitalProduct là compiler báo lỗi ngay tại đây!
    }
}
```

Lợi ích nhìn thấy ngay trên diff PR: không phải gắn `accept()` vào từng record, truyền tham số phụ (như `LocalDate billingDate`) hay trả kết quả trực tiếp bằng chữ ký method bình thường mà không phải nhét vào field của visitor.

Tuy vậy, **Visitor cổ điển vẫn chưa chết hẳn** và vẫn có ba chỗ đứng rất rõ:

1. **Tập kiểu không thể `sealed`:** thư viện hoặc framework cho phép bên ngoài tự định nghĩa phần tử con nằm khác module/package nhưng vẫn cần cơ chế double dispatch.
2. **Đóng gói thuật toán duyệt phức tạp tái sử dụng nhiều lần:** như `Files.walkFileTree()` (duyệt đệ quy hệ thống tệp, xử lý symlink, lỗi quyền truy cập), `ASM ClassVisitor` (duyệt bytecode theo sự kiện), hay `javax.lang.model.element.ElementVisitor`.
3. **Codebase chưa nâng lên Java 21:** ở Java 17, pattern matching cho `switch` chỉ là preview — không dùng trên production.

## 4. `FileVisitor` trong JDK NIO: Visitor đóng gói logic duyệt cây thư mục

Trong JDK chuẩn, ví dụ thực tế nhất của Visitor nằm ở `java.nio.file.FileVisitor` đi kèm `Files.walkFileTree()`. Khác với Visitor GoF cổ điển ở chỗ `Path` không có method `accept()` — chính `walkFileTree()` đóng vai trò bộ duyệt gọi lại 4 điểm móc trên visitor theo từng loại sự kiện (`preVisitDirectory`, `visitFile`, `visitFileFailed`, `postVisitDirectory`), còn visitor điều khiển lượt duyệt qua giá trị trả về `FileVisitResult` (`CONTINUE`, `SKIP_SUBTREE`, `SKIP_SIBLINGS`, `TERMINATE`).

```flow
title: Files.walkFileTree duyệt cây, FileVisitor điều khiển từng bước
actors: walkFileTree, FileVisitor, FileSystem
walkFileTree -> FileSystem: đọc /data/product-images
walkFileTree -> FileVisitor: preVisitDirectory(tmp) | Gặp thư mục tạm không cần tính.
FileVisitor --> walkFileTree: SKIP_SUBTREE | Visitor ra lệnh bỏ qua toàn bộ nhánh tmp.
walkFileTree -> FileVisitor: visitFile(sp-001.jpg, attrs) | attrs.size() có sẵn không cần mở file.
FileVisitor --> walkFileTree: CONTINUE
walkFileTree -> FileVisitor: visitFileFailed(sp-404.jpg, AccessDenied)
FileVisitor --> walkFileTree: CONTINUE | Ghi log cảnh báo thay vì làm sập cả lượt duyệt.
```

Ví dụ tính tổng dung lượng ảnh sản phẩm trong thư mục, bỏ qua thư mục `tmp` và không để một file lỗi quyền truy cập làm gãy toàn bộ tác vụ:

```java
public long calculateImageBytes(Path root) throws IOException {
    var total = new AtomicLong();
    Files.walkFileTree(root, new SimpleFileVisitor<>() {
        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
            if ("tmp".equals(dir.getFileName().toString())) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            total.addAndGet(attrs.size());
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
            log.warn("Bỏ qua file không đọc được: {}", file, exc);
            return FileVisitResult.CONTINUE; // Mặc định của SimpleFileVisitor sẽ ném lỗi dừng hẳn!
        }
    });
    return total.get();
}
```

Hai điểm thực chiến cần nắm khi làm việc với `FileVisitor`:

- **Xoá cả thư mục đệ quy:** bạn xoá từng file trong `visitFile()`, rồi xoá chính thư mục đó trong **`postVisitDirectory()`** (chỉ chạy sau khi toàn bộ file và thư mục con bên trong đã được xoá sạch).
- **So với `Files.walk(path)`:** `Files.walk()` trả về `Stream<Path>` nên cực gọn cho việc lọc file đơn giản (nhớ bọc trong `try-with-resources` để đóng stream tránh rò rỉ file descriptor), nhưng `Files.walk()` **không** bỏ qua cả nhánh thư mục kiểu `SKIP_SUBTREE` và không xử lý từng file lỗi linh hoạt như `visitFileFailed()`.

Kiểm chứng nhanh `calculateImageBytes` bằng JUnit 5 `@TempDir`:

```java
@Test
void skipsTmpSubtreeWhenCalculatingImageBytes(@TempDir Path root) throws IOException {
    Files.write(root.resolve("a.jpg"), new byte[1_024]);
    Path tmp = Files.createDirectory(root.resolve("tmp"));
    Files.write(tmp.resolve("ignored.jpg"), new byte[4_096]);

    assertThat(calculateImageBytes(root)).isEqualTo(1_024L);
}
```

## 5. Bẫy thường gặp và over-engineering

### 5.1 Gọi thẳng `visitor.visit(item)` khiến overload bị chọn sai

- **Triệu chứng:** Code chạy không báo lỗi nhưng luôn nhảy vào nhánh tổng quát `visit(CatalogItem)`, không bao giờ vào `visit(Product)`.
- **Nguyên nhân:** Gọi trực tiếp `visitor.visit(item)` với biến `item` khai báo kiểu cha `CatalogItem`; trình biên dịch khóa overload lúc compile thay vì chờ kiểu runtime.
- **Cách phát hiện:** Rà các lời gọi `.visit(...)` nằm ngoài method `accept()` của phần tử.
- **Cách sửa:** Luôn gọi qua `item.accept(visitor)`, và đặt tên method tách bạch (`visitProduct`, `visitCombo`) thay vì overload trùng tên.

### 5.2 Lớp cơ sở Visitor mặc định (hoặc nhánh `default`) nuốt mất kiểu mới

- **Triệu chứng:** Thêm `DigitalProduct` vào catalog, toàn bộ dự án biên dịch xanh mướt, nhưng lên production hoá đơn bỏ sót toàn bộ sản phẩm số.
- **Nguyên nhân:** Kế thừa một `BaseCatalogVisitor` có sẵn cài đặt rỗng trả `0` cho mọi `visit...`, hoặc viết `default -> 0L` trong `switch` trên `sealed interface` — cả hai đều làm compiler không còn cảnh báo khi thêm kiểu mới.
- **Cách phát hiện:** Tìm `extends Base...Visitor` ở các luồng nghiệp vụ quan trọng (thuế, thanh toán, hoá đơn) hoặc tìm từ khoá `default` trong `switch` của kiểu `sealed`.
- **Cách sửa:** Visitor nghiệp vụ cốt lõi phải `implements` trực tiếp interface; `switch` trên `sealed` phải liệt kê tường minh mọi kiểu con, không viết `default`.

### 5.3 Áp dụng Visitor cho cấu trúc liên tục thêm kiểu mới

- **Triệu chứng:** Mỗi sprint thêm một loại phần tử mới (như thêm cổng thanh toán hay loại voucher) là phải mở PR sửa 8–10 class visitor khác nhau, gây merge conflict liên miên.
- **Nguyên nhân:** Chọn nhầm trục mở rộng của Expression Problem — tập kiểu đang biến động mạnh hơn tập thao tác.
- **Cách phát hiện:** Lịch sử Git cho thấy số commit thêm kiểu mới cao gấp nhiều lần số commit thêm thao tác mới.
- **Cách sửa:** Đảo về đa hình OOP thông thường (mỗi kiểu cài đặt trực tiếp các method cốt lõi qua một interface chung).

### 5.4 Visitor giữ trạng thái cộng dồn mutable rồi đem làm Spring bean singleton

- **Triệu chứng:** Tổng tiền thuế của hai đơn hàng chạy đồng thời bị cộng dồn lẫn vào nhau dưới tải cao.
- **Nguyên nhân:** Viết visitor kiểu `void visitProduct(Product p) { this.sum += ...; }` rồi gắn `@Component` để inject vào service.
- **Cách phát hiện:** Thấy field mutable tích luỹ kết quả bên trong class Visitor được quản lý bởi Spring container.
- **Cách sửa:** Thiết kế `CatalogVisitor<R>` trả kết quả qua giá trị trả về (`return`), hoàn toàn stateless; nếu bắt buộc có trạng thái tích luỹ (như builder xuất chuỗi dài), khởi tạo instance visitor mới cho mỗi lần duyệt.

:::pitfall Quên override `visitFileFailed` khi dùng `SimpleFileVisitor`
Mặc định `SimpleFileVisitor.visitFileFailed()` ném thẳng `IOException` ra ngoài và dừng ngay toàn bộ `Files.walkFileTree()`. Trên server Linux chỉ cần một file hoặc thư mục con không đủ quyền đọc là toàn bộ job quét file chết giữa chừng. Luôn override `visitFileFailed` để log và trả `CONTINUE` (nếu nghiệp vụ cho phép bỏ qua).
:::

## 6. Trade-off và khi nào không dùng

Bảng dưới đây chốt sự đánh đổi giữa ba phương án xử lý thao tác trên tập kiểu trong Java hiện đại:

| Tiêu chí | Đa hình OOP (method trong class) | Visitor cổ điển | `sealed` + `switch` (Java 21+) |
|---|---|---|---|
| **Thêm kiểu mới** | Dễ: thêm 1 class | Khó: sửa interface + mọi visitor | Sửa mọi `switch` (compiler chỉ từng chỗ) |
| **Thêm thao tác mới** | Khó: sửa mọi class | Dễ: thêm 1 visitor | Dễ: thêm 1 method |
| **Lượng code nghi thức** | Ít | Nhiều (`accept`, interface visitor) | Rất ít |
| **Compiler bắt thiếu nhánh** | Có (method abstract) | Có (nếu không dùng base rỗng) | Có (nếu không viết `default`) |
| **Kiểu mở rộng từ bên ngoài** | Được | Được (nếu có `accept`) | Không (bắt buộc `sealed` cùng module/package) |

**Khi nào KHÔNG nên dùng Visitor cổ điển:**

- **Tập kiểu hay thay đổi hơn tập thao tác:** giữ đa hình OOP bình thường.
- **Dự án đã dùng Java 21+ và kiểm soát toàn bộ cây kiểu:** dùng `sealed interface` + `switch` pattern matching gọn và ít lỗi hơn nhiều (xem thêm [Design pattern trong Java hiện đại](design-patterns-modern-java)).
- **Thao tác phụ thuộc sâu vào trạng thái nội bộ kín của phần tử:** ép kéo logic ra visitor sẽ buộc phần tử mở toàn bộ getter, phá đóng gói.

Cây quyết định nhanh:

```text
Hay thêm KIỂU mới, tập thao tác ổn định?
  -> Đa hình OOP thông thường (interface + class cài đặt)

Tập kiểu ổn định, hay thêm THAO TÁC mới:
  - Đang chạy Java 21+ và kiểm soát toàn bộ cây kiểu?
      -> sealed interface + switch pattern matching (không default)
  - Cần đóng gói logic duyệt phức tạp (file tree, bytecode)?
      -> Visitor kiểu bộ duyệt riêng (như FileVisitor)
  - Kiểu không sealed được hoặc codebase còn ở Java <= 17?
      -> Visitor cổ điển (accept + visitXxx, trả về generic R)
```

## 7. Checklist khi Review PR

Khi review PR đụng tới Visitor, `FileVisitor` hoặc `switch` đa hình trong codebase Java 21:

- **Có đang dùng Visitor cổ điển trong codebase Java 21 cho cây kiểu đóng không?** Nếu cây kiểu nằm gọn trong cùng module, hãy hỏi tác giả cân nhắc `sealed interface` + `switch` để giảm boilerplate.
- **Trục thay đổi có đúng là "ít kiểu, nhiều thao tác" không?** Nếu đây là loại entity hay thêm mới mỗi tháng, đề nghị đổi về đa hình thường.
- **Visitor nghiệp vụ có vô tình kế thừa lớp mặc định rỗng hoặc có nhánh `default` trong `switch` không?** Bắt buộc gỡ để giữ lớp bảo vệ của compiler khi thêm kiểu mới.
- **Visitor đăng ký `@Component` có giữ field mutable tích luỹ kết quả không?** Bắt buộc chuyển sang trả giá trị `R` stateless hoặc `new` theo từng lần gọi.
- **PR dùng `Files.walkFileTree()` đã override `visitFileFailed()` chưa?** Kiểm tra luôn nếu dùng `Files.walk()` thì stream có nằm trong `try-with-resources` không.

## 8. Góc phỏng vấn

Phỏng vấn Java Senior dùng Visitor để kiểm tra xem ứng viên có hiểu bản chất **single dispatch / overload resolution** của JVM và cập nhật **Java 21 pattern matching** hay không.

:::interview "Visitor pattern là gì? Vì sao nói thêm thao tác mới thì dễ còn thêm kiểu mới thì khó?"
**Trả lời mẫu:**
Visitor tách mỗi thao tác trên một cấu trúc dữ liệu (thường là cây Composite) ra thành một class riêng có các method `visit` cho từng loại phần tử; mỗi phần tử cài đúng một method `accept(visitor)` gọi lại `visitor.visitXxx(this)`.

Bản chất kỹ thuật là **double dispatch**: Java chỉ đa hình runtime theo object được gọi (single dispatch), còn overload tham số lại chọn lúc biên dịch theo kiểu khai báo. Nhờ `item.accept(v)` rồi bên trong gọi `v.visitProduct(this)` (lúc này `this` đã có kiểu cụ thể `Product`), chương trình chọn được đúng logic theo kiểu thật của cả phần tử lẫn thao tác.

Vì mỗi visitor phải có đủ method cho từng kiểu phần tử, nên:
- **Thêm thao tác mới rất dễ:** chỉ cần viết thêm 1 class visitor (ví dụ `WeightVisitor`), không đụng tới class phần tử nào.
- **Thêm kiểu phần tử mới rất đau:** phải thêm method vào interface `CatalogVisitor` và sửa toàn bộ các visitor hiện có. Vì vậy Visitor chỉ hợp khi tập kiểu ổn định và thao tác hay tăng.

**Follow-up hay gặp:**
- *"Khi nào Java 21 `sealed interface` + `switch` pattern matching thay được Visitor?"* → Khi cây kiểu đóng nằm trong module bạn kiểm soát và đã chạy Java 21+. Cách này bỏ hoàn toàn `accept()` và interface visitor, vẫn giữ nguyên lợi ích compiler báo lỗi nếu thêm kiểu mới mà quên xử lý — với điều kiện **không viết nhánh `default`**. Visitor chỉ còn cần khi kiểu không thể `sealed`, cần đóng gói logic duyệt phức tạp, hoặc dự án còn ở Java cũ.
- *"Nếu một Visitor nghiệp vụ kế thừa từ một `DefaultVisitor` trả 0 cho mọi nhánh thì rủi ro là gì?"* → Mất hoàn toàn kiểm tra lúc biên dịch: khi thêm kiểu mới như `DigitalProduct`, toàn bộ code vẫn compile được nhưng nghiệp vụ âm thầm trả `0` và bỏ sót hoá đơn/thuế trên production.

**Bị trừ điểm:** không giải thích được vì sao Java cần `accept()`; nhầm tưởng gọi thẳng `visitor.visit(item)` sẽ tự chọn overload theo kiểu runtime.
:::

:::interview "`FileVisitor` của JDK NIO áp dụng Visitor như thế nào? So sánh `Files.walkFileTree()` với `Files.walk()`."
**Trả lời mẫu:**
`Files.walkFileTree()` đóng gói toàn bộ logic duyệt cây thư mục (đệ quy, xử lý symlink, đọc thuộc tính `BasicFileAttributes`), còn bạn truyền vào một `FileVisitor` (thường kế thừa `SimpleFileVisitor`) định nghĩa hành vi ở 4 thời điểm: `preVisitDirectory`, `visitFile`, `visitFileFailed` và `postVisitDirectory`. Điểm đặc biệt là visitor điều khiển ngược lại quá trình duyệt bằng `FileVisitResult`: `CONTINUE`, `SKIP_SUBTREE` (bỏ qua cả thư mục con như `tmp`), `SKIP_SIBLINGS` hoặc `TERMINATE`.

Khác với Visitor GoF cổ điển ở chỗ `Path` không có `accept()`; chính `walkFileTree()` thực hiện phân phối sự kiện tới từng method của visitor. So với `Files.walk()`: `Files.walk()` trả về `Stream<Path>` gọn hơn cho tác vụ lọc đơn giản (bắt buộc đóng bằng `try-with-resources`), nhưng không bỏ qua cả nhánh thư mục kiểu `SKIP_SUBTREE` và không xử lý từng file lỗi linh hoạt như `visitFileFailed`.

**Follow-up hay gặp:**
- *"Làm sao xoá sạch một thư mục và toàn bộ file/thư mục con bằng `FileVisitor`?"* → Xoá từng file trong `visitFile()`, rồi gọi `Files.delete(dir)` trong `postVisitDirectory()` vì thời điểm đó toàn bộ phần tử con bên trong thư mục đã được xoá xong.
- *"Quên override `visitFileFailed()` gây hậu quả gì?"* → Cài đặt mặc định của `SimpleFileVisitor` ném lại `IOException`, khiến chỉ một file lỗi quyền truy cập cũng làm dừng ngang toàn bộ lượt duyệt.

**Bị trừ điểm:** nhầm thứ tự xoá thư mục (xoá trong `preVisitDirectory` sẽ ném `DirectoryNotEmptyException`); quên lưu ý đóng stream của `Files.walk()`.
:::

## Key takeaways

- Visitor đưa mỗi thao tác trên cây dữ liệu ra một class riêng, giúp thêm thao tác mới mà không phải sửa các class phần tử.
- Vì Java chỉ có single dispatch và chọn overload lúc biên dịch, Visitor dùng `accept()` gọi lại `visitXxx(this)` để tạo double dispatch.
- Đánh đổi cốt lõi: thêm thao tác dễ nhưng thêm kiểu khó; chỉ dùng khi tập kiểu ổn định và tập thao tác tăng dần.
- Với Java 21+ và cây kiểu đóng bạn kiểm soát, `sealed interface` + `switch` pattern matching (không `default`) gọn hơn hẳn Visitor cổ điển.
- Tránh lớp cơ sở visitor trả mặc định cho nghiệp vụ quan trọng và tránh giữ trạng thái cộng dồn mutable trong bean singleton.
- Khi dùng `Files.walkFileTree()` + `SimpleFileVisitor`, luôn override `visitFileFailed()` để một file lỗi không làm sập cả lượt duyệt.
