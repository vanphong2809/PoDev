---
id: art-prototype-pattern
slug: prototype-pattern
title: "Prototype pattern: tạo object mới bằng cách sao chép, shallow và deep copy"
summary: "Cách dùng Prototype an toàn trong Java 21 / Spring Boot 3: phân biệt shallow vs deep copy, lý do tránh Cloneable/clone(), copy constructor, Prototype Registry, nhân bản JPA entity và thiết kế bất biến với record."
topic: design-pattern
subtopic: "Creational"
level: intermediate
readTimeMin: 20
tags: [prototype, creational, clone, cloneable, shallow-copy, deep-copy, copy-constructor, immutable]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-15, q-design-pattern-40]
relatedArticles: [builder-pattern, abstract-factory-pattern, memento-pattern]
---

Tính năng *"đặt lại đơn hàng cũ"* hay *"nhân bản chiến dịch khuyến mãi"* nghe tưởng chỉ mất mười phút: chép object cũ ra bản mới rồi cho người dùng sửa. Nhưng chỉ cần sao chép sai độ sâu, khách xoá một món trong giỏ đặt lại là món đó cũng biến mất khỏi hoá đơn tháng trước. **Prototype** tạo object mới bằng cách sao chép một mẫu sẵn có; cái khó không nằm ở cấu trúc pattern mà ở quyết định **"chép sâu tới đâu"** và tránh cái bẫy `Cloneable` có sẵn trong Java.

*(Đã rành shallow/deep copy? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–3 để xem lý do bỏ `Cloneable`, AssertJ test chống quên field, Prototype Registry và cách nhân bản JPA `@Entity` không ghi đè bản gốc.)*

## 1. Bài toán thực tế và bản chất của Prototype

### 1.1 Nỗi đau trong codebase thực tế

Ở **ShopNow**, đội phát triển gặp hai bài toán giống nhau: khách muốn **đặt lại đơn tháng trước** (rồi chỉnh số lượng vài món) và đội Marketing muốn **nhân bản chiến dịch khuyến mãi** có sẵn 40 điều kiện lọc cùng 12 mức thưởng. Dựng lại từ đầu phải truy vấn nhiều bảng và điền lại hàng chục trường cấu hình.

Phiên bản đầu cài copy constructor theo kiểu sao chép nông (**shallow copy**):

```java
// TRƯỚC KHI SỬA: gán thẳng tham chiếu List<DraftItem> giữa bản gốc và bản sao
public class OrderDraft {
    private final long customerId;
    private final List<DraftItem> items;
    private String note;

    public OrderDraft(OrderDraft other) {
        this.customerId = other.customerId;
        this.items = other.items; // ĐIỂM NỔ: hai đơn cùng trỏ vào đúng một ArrayList!
        this.note = other.note;
    }

    public void removeSku(String sku) {
        items.removeIf(item -> item.sku().equals(sku));
    }
}
```

Ngay khi khách xoá *"Chuột không dây"* khỏi bản nháp đặt lại, danh sách món của đơn gốc trong bộ nhớ cũng mất luôn món đó; tương tự, khi Marketing sửa điều kiện của bản nháp chiến dịch mới, chiến dịch đang chạy ngoài production lập tức đổi luật theo.

### 1.2 Bản chất và mô hình tư duy

**Prototype** (nhóm Creational của GoF) tạo object mới bằng cách **sao chép một object mẫu (prototype)** thay vì khởi tạo từ đầu. Object mẫu tự biết cách nhân bản chính nó, nên bên gọi không cần biết class cụ thể hay các bước cấu hình phức tạp đằng sau.

Khác biệt cốt lõi giữa **shallow copy** (chép giá trị field, field tham chiếu vẫn trỏ chung object) và **deep copy** (tạo mới cả các object mutable bên trong):

```text
 Shallow copy                         Deep copy
 order1 --> items --+                 order1 --> items1 [A, B]
 order2 --> items --+--> [A, B]       order2 --> items2 [A, B]
 sửa qua order2: order1 đổi theo      hai danh sách độc lập nhau
```

**Mô hình tư duy quan trọng — "Deep copy" không có nghĩa là chép mù quáng mọi thứ:** với từng field của object, bạn phải phân loại rõ theo bảng sau:

| Loại field | Quyết định sao chép | Lý do thực tế |
|---|---|---|
| Kiểu nguyên thuỷ (`long`, `int`) | Chép giá trị | Tự độc lập |
| Object bất biến (`String`, `LocalDate`, `record` bất biến) | **Chia sẻ tham chiếu** | Không ai sửa được, chép chỉ tốn bộ nhớ |
| Object mutable **thuộc riêng** object này (`List<DraftItem>`) | **Chép sâu** | Sửa bản sao không được ảnh hưởng bản gốc |
| Tham chiếu thực thể **độc lập** (`Seller`, `Customer`, sản phẩm catalog) | **Giữ tham chiếu / ID** | Chép luôn `Customer` sẽ đẻ ra khách hàng "ma" sai nghiệp vụ |
| Tài nguyên (`Connection`, `Lock`, I/O stream) | **Không bao giờ chép** | Hai object không được sở hữu chung một tài nguyên |
| Đồ thị có tham chiếu vòng (`A → B → A`) | Chép kèm `IdentityHashMap` | Tránh đệ quy vô hạn `StackOverflowError` và giữ đúng node dùng chung |

**Đừng nhầm tên trong Spring:** `@Scope("prototype")` của Spring **không phải** Prototype pattern của GoF. Khi bạn xin một bean `prototype` (ví dụ qua `ObjectProvider`), Spring tạo mới hoàn toàn bằng constructor và DI — không sao chép từ object mẫu nào cả. Hai khái niệm chỉ trùng tên.

## 2. Shallow Copy, Deep Copy và vì sao nên tránh `Cloneable`

### 2.1 Theo dõi sự cố shallow copy và cách deep copy xử lý

Sơ đồ dưới đây tái hiện chính xác sự cố ở Mục 1.1 khi hai object cùng trỏ vào một `List<DraftItem>`:

```flow
title: Sao chép nông: xoá món trong đơn mới làm mất món ở đơn cũ
actors: Khách hàng, Đơn mới, List items (chung), Đơn lịch sử
Khách hàng -> Đơn mới: đặt lại từ đơn #1001 | Copy constructor gán this.items = old.items.
note List items (chung): Cả Đơn mới và Đơn lịch sử cùng trỏ vào một danh sách
Khách hàng -> Đơn mới: removeSku("CHUOT-01")
Đơn mới -> List items (chung): remove("CHUOT-01") | Sửa trực tiếp danh sách dùng chung.
Khách hàng -> Đơn lịch sử: xem lại đơn #1001
Đơn lịch sử -> List items (chung): đọc danh sách món
List items (chung) --> Đơn lịch sử: thiếu "CHUOT-01" | Dữ liệu lịch sử bị hỏng ngầm.
```

Khi chuyển sang **deep copy** có chọn lọc — tạo mới `ArrayList` và từng `DraftItem` mutable, nhưng vẫn chia sẻ `String` và `record Address` bất biến — hai đơn hoàn toàn độc lập:

```flow
title: Sao chép sâu: mỗi đơn sở hữu danh sách riêng
actors: ReorderService, Đơn lịch sử, Đơn mới
ReorderService -> Đơn lịch sử: đọc danh sách items và shippingAddress
ReorderService -> Đơn mới: new ArrayList<>(size) | Cấp phát danh sách mới riêng biệt.
ReorderService -> Đơn mới: thêm new DraftItem(item) cho từng món | DraftItem có thể đổi số lượng nên chép sâu.
note Đơn mới: shippingAddress (record bất biến) được chia sẻ an toàn
ReorderService -> Đơn mới: removeSku("CHUOT-01") | Chỉ danh sách của Đơn mới thay đổi.
Đơn lịch sử -> Đơn lịch sử: vẫn giữ đủ toàn bộ món | Lịch sử nguyên vẹn tuyệt đối.
```

### 2.2 Vì sao `Cloneable` và `Object.clone()` bị coi là thiết kế lỗi

Java có sẵn cơ chế nhân bản từ JDK 1.0, nhưng *Effective Java* (Item 13) dành hẳn một chương khuyên lập trình viên tránh dùng nó vì 5 khiếm khuyết không thể sửa:

1. **Hợp đồng ngược đời:** `Cloneable` là marker interface **không có method `clone()`**; còn `clone()` lại là method `protected` nằm ở `Object`. Gọi `clone()` trên class quên `implements Cloneable` ném checked exception `CloneNotSupportedException`.
2. **Mặc định là shallow copy và bỏ qua constructor:** `Object.clone()` chép raw memory từng field mà **không chạy constructor**, làm mọi kiểm tra invariant trong constructor bị qua mặt hoàn toàn.
3. **Xung đột với field `final`:** để deep copy một field `private final List<DraftItem> items`, bạn phải gán lại `copy.items = new ArrayList<>(...)` sau `super.clone()` — điều compiler cấm với field `final`, buộc bạn phải bỏ `final` đi.
4. **Ép kiểu và checked exception phiền toái:** `Object.clone()` trả về `Object` và khai báo `throws CloneNotSupportedException`.
5. **Dễ gãy khi kế thừa:** lớp con thêm field mutable mới nhưng quên override `clone()` sẽ lặng lẽ chia sẻ field đó giữa bản gốc và bản sao.

### 2.3 Giải pháp chuẩn: Copy Constructor, Static Copy Factory và Unit Test bằng AssertJ

Thay cho `clone()`, hãy dùng **copy constructor** (`new OrderDraft(other)`) hoặc **static copy factory** (`OrderDraft.reorderFrom(pastOrder)`). Mọi quyết định chép sâu hay chia sẻ đều tường minh, đi qua constructor (giữ trọn kiểm tra invariant) và tương thích hoàn toàn với field `final`:

```java
public class OrderDraft {
    private final long customerId;
    private final List<DraftItem> items;      // mutable, thuộc riêng: chép sâu
    private String note;                      // String bất biến: chia sẻ an toàn
    private final Address shippingAddress;    // record bất biến: chia sẻ an toàn

    public OrderDraft(OrderDraft other) {
        this.customerId = other.customerId;
        this.items = new ArrayList<>(other.items.size());
        for (DraftItem item : other.items) {
            this.items.add(new DraftItem(item));
        }
        this.note = other.note;
        this.shippingAddress = other.shippingAddress;
    }

    public static OrderDraft reorderFrom(Order past) {
        List<DraftItem> copiedItems = past.items().stream()
            .map(i -> new DraftItem(i.sku(), i.quantity()))
            .collect(Collectors.toCollection(ArrayList::new));
        return new OrderDraft(past.customerId(), copiedItems, past.shippingAddress());
    }
}
```

Hai rủi ro lớn nhất của copy constructor viết tay là **quên chép một field mới thêm sau này** và **vô tình chia sẻ nhầm object mutable**. AssertJ bắt trọn cả hai lỗi chỉ trong một bài unit test ngắn:

```java
class OrderDraftCopyTest {

    @Test
    void copyMatchesEveryFieldAndRemainsIndependent() {
        OrderDraft original = draftWith(item("PHONE-X", 1), item("CASE-1", 2));
        OrderDraft copy = new OrderDraft(original);

        // Nếu sau này ai thêm field giftMessage mà quên chép, dòng này đỏ ngay!
        assertThat(copy).usingRecursiveComparison().isEqualTo(original);
        assertThat(copy.items()).isNotSameAs(original.items());
        assertThat(copy.items().get(0)).isNotSameAs(original.items().get(0));
        assertThat(copy.shippingAddress()).isSameAs(original.shippingAddress());

        copy.items().get(0).changeQuantity(5);
        assertThat(original.items().get(0).quantity()).isEqualTo(1);
    }
}
```

## 3. Prototype thực chiến trong Java 21 / Spring Boot 3

### 3.1 Java 21 `record` bất biến: khi nhu cầu sao chép gần như biến mất

Nếu thiết kế domain model theo hướng **bất biến** với Java 21 `record` và **defensive copy** (`List.copyOf` trong compact constructor), bạn gần như không bao giờ cần Prototype pattern nữa. Khi cần một bản mới chỉnh sửa 1–2 trường, chỉ cần viết một method **wither** (hoặc dùng Lombok `@Builder(toBuilder = true)` nếu toàn bộ collection bên trong đều bất biến):

```java
public record CampaignRule(
    String name,
    Spec condition,
    Reward reward,
    LocalDate validTo
) {
    public CampaignRule withValidTo(LocalDate newDate) {
        // condition và reward bất biến nên chia sẻ tham chiếu hoàn toàn an toàn
        return new CampaignRule(name, condition, reward, newDate);
    }
}
```

### 3.2 Prototype Registry trong Spring Boot 3 cho cấu hình mẫu

Khi hệ thống có nhiều bộ mẫu phức tạp được đặt tên sẵn (ví dụ `"FLASH_SALE"`, `"NEW_USER"`), **Prototype Registry** quản lý kho mẫu và **luôn trả về bản sao sâu** ở cả hai chiều (lúc đăng ký lẫn lúc lấy ra) để không ai có thể làm bẩn mẫu gốc trong bộ nhớ:

```java
@Component
public class CampaignTemplates {
    private final Map<String, Campaign> templates = new ConcurrentHashMap<>();

    public void register(String name, Campaign template) {
        // Sao chép ngay khi đăng ký để bên gọi sửa object của họ không ảnh hưởng mẫu
        templates.put(name, Campaign.copyOf(template));
    }

    public Campaign newFrom(String name, String newCode) {
        Campaign template = templates.get(name);
        if (template == null) {
            throw new UnknownTemplateException(name);
        }
        Campaign copy = Campaign.copyOf(template);
        copy.rename(newCode);
        copy.setStatus(CampaignStatus.DRAFT); // bản sao luôn bắt đầu ở trạng thái nháp
        return copy;
    }
}
```

### 3.3 Nhân bản JPA `@Entity` đúng chuẩn nghiệp vụ

Khi người bán trên ShopNow bấm *"Nhân bản sản phẩm"* (hoặc nhân bản hợp đồng đã ký thành bản nháp mới), việc sao chép JPA `@Entity` có những quy tắc nghiệp vụ bắt buộc không thể phó mặc cho bất kỳ thư viện clone tự động nào:

```java
@Entity
public class Product {
    @Id @GeneratedValue
    private Long id;

    @Version
    private Long version;

    private String name;

    @ManyToOne(fetch = FetchType.LAZY)
    private Seller seller; // thực thể độc lập: giữ nguyên tham chiếu

    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<ProductVariant> variants = new ArrayList<>();

    public Product duplicate(String newName) {
        Product copy = new Product(); // để id và version là null để Hibernate sinh INSERT
        copy.name = newName;
        copy.seller = this.seller;
        for (ProductVariant variant : this.variants) {
            copy.variants.add(variant.copyFor(copy)); // entity con mới trỏ về cha mới
        }
        return copy;
    }
}
```

Bốn điểm bắt buộc khi nhân bản JPA entity:
1. **`id` và `@Version` phải là `null`**: giữ nguyên `id` sẽ khiến `repository.save(copy)` chạy `UPDATE` ghi đè thẳng lên sản phẩm cũ.
2. **Reset mọi định danh nghiệp vụ duy nhất và trạng thái vòng đời**: `sku` (có ràng buộc `UNIQUE`), mã hợp đồng, chữ ký, thời điểm thanh toán đều phải để trống/reset; trạng thái luôn về `DRAFT`.
3. **Không chép dữ liệu thực tế gắn với bản gốc**: số lượng tồn kho vật lý hay lịch sử giao dịch không được chép sang sản phẩm mới.
4. **Gọi `duplicate()` trong phạm vi `@Transactional`**: để các quan hệ `FetchType.LAZY` như `variants` được nạp đầy đủ, tránh `LazyInitializationException`.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Sao chép nông object chứa collection (kể cả khi dùng `toBuilder()`)

- **Triệu chứng:** Chỉnh sửa danh sách món ở bản sao làm thay đổi luôn đơn gốc trong bộ nhớ hoặc trong cache.
- **Nguyên nhân:** Dùng `Object.clone()`, gán trực tiếp tham chiếu `this.items = other.items`, hoặc dùng Lombok `toBuilder()` trên class có `List` mutable (`toBuilder()` chỉ sao chép tham chiếu collection, không tạo list mới).
- **Cách phát hiện:** Viết test sao chép → mutate phần tử bên trong collection của bản sao → kiểm chứng bản gốc không đổi.
- **Cách sửa:** Chép sâu collection lẫn phần tử mutable trong copy constructor; tốt nhất thiết kế object bất biến với `List.copyOf(...)` trong constructor.

### 4.2 Chép nguyên xi định danh và trạng thái của bản gốc

- **Triệu chứng:** Đơn đặt lại mang theo `id`, `paymentId` hoặc trạng thái `DELIVERED`; lưu xuống DB thì ghi đè đơn cũ hoặc nổ lỗi `DuplicateKeyException` do trùng `sku`/mã hợp đồng.
- **Nguyên nhân:** Dùng thư viện copy toàn bộ thuộc tính (như `BeanUtils.copyProperties` hay serialize JSON) mà không quyết định từng field theo nghiệp vụ.
- **Cách phát hiện:** Kiểm tra các trường `@Id`, `@Version`, `status`, `createdAt`, mã `UNIQUE` trên object vừa nhân bản.
- **Cách sửa:** Viết method nghiệp vụ tường minh (`duplicate()`, `reorderFrom()`) chỉ chép những trường được phép nhân bản và luôn reset định danh lẫn trạng thái về đầu vòng đời.

### 4.3 Lạm dụng Serialization (Java / JSON) làm công cụ deep copy tổng quát

- **Triệu chứng:** API nhân bản chậm bất thường, CPU tăng vọt, ném `NotSerializableException`, mất sạch giá trị các field `transient`, hoặc kéo theo cả đồ thị lazy JPA entity gây `OutOfMemoryError`.
- **Nguyên nhân:** Ngại viết copy constructor nên dùng mẹo *serialize sang byte/JSON rồi deserialize ngược lại* cho mọi class.
- **Cách phát hiện:** Thấy `ObjectOutputStream`/`ObjectInputStream` hoặc `objectMapper.convertValue(obj, Clazz.class)` nằm trong tầng domain chỉ để nhân bản object.
- **Cách sửa:** Chỉ cân nhắc cho tool/test với DTO nhỏ; ở production luôn dùng copy constructor, static copy factory hoặc `record` bất biến.

:::pitfall Tham chiếu vòng (cyclic graph) khi viết deep copy đệ quy
Nếu đồ thị object có vòng (ví dụ `Node` trỏ xuống danh sách con và con trỏ ngược về `parent`, hoặc hai nhánh cùng trỏ tới một node dùng chung), deep copy đệ quy ngây thơ sẽ chạy mãi cho tới `StackOverflowError` hoặc nhân đôi nhầm node dùng chung. Hãy truyền thêm một `Map<Object, Object>` theo danh tính tham chiếu — **`IdentityHashMap`** (so bằng `==` thay vì `equals()`) — để lưu cặp `bản gốc -> bản sao` ngay trước khi đệ quy sang các field con.
:::

## 5. Trade-off và khi nào không dùng

Bảng so sánh một lần duy nhất các cách nhân bản object trong Java 21 / Spring Boot 3:

| Cách thực hiện | Đi qua constructor | Kiểm soát độ sâu | Hiệu năng & An toàn | Phù hợp khi |
|---|---|---|---|---|
| `Cloneable` / `clone()` | **Không** | Khó (xung đột `final`) | Thấp, nhiều bẫy | **Tránh dùng** trong code mới |
| **Copy constructor / Static factory** | **Có** | Tường minh từng field | Nhanh, an toàn cao | Mặc định cho object mutable / JPA entity |
| **Lombok `toBuilder()`** | Có | Shallow với collection | Nhanh, ít code | Object bất biến đã có `List.copyOf` |
| Serialization (Java / JSON) | Không (Java) / Tuỳ | Sâu toàn bộ | Chậm, dễ chép thừa | Hiếm khi (chỉ test/tool với DTO nhỏ) |
| **Thiết kế bất biến (`record` + wither)** | Có | Không cần chép sâu | Cao nhất, an toàn nhất | Mặc định cho hầu hết Value Object / DTO |

**Khi nào KHÔNG nên dùng Prototype:**
- Object đã được thiết kế **bất biến** (Java `record` chỉ chứa kiểu nguyên thuỷ và object bất biến): chia sẻ trực tiếp tham chiếu là an toàn tuyệt đối, không cần sao chép.
- Object đơn giản, rẻ khi tạo mới bằng constructor hoặc Builder (dựng mới rõ ràng và ít rủi ro dính dữ liệu cũ hơn nhân bản).

Cây quyết định nhanh:

```text
Object bất biến (record + List.copyOf)? -> chia sẻ; sửa bằng wither
Object mutable cần nhân bản (JPA)?      -> copy constructor / factory
Cần kho nhiều mẫu gọi theo tên?         -> Prototype Registry
Đồ thị có tham chiếu vòng (A -> B -> A)?-> deep copy + IdentityHashMap
Đang dùng Cloneable / Object.clone()?   -> đổi sang copy constructor
```

## 6. Checklist khi Review PR

Rà nhanh 5 điểm sau khi review PR có tính năng nhân bản, `copyOf`, `toBuilder` hay `clone`:

- **PR có `implements Cloneable` hoặc gọi `super.clone()` không?** Yêu cầu chuyển sang copy constructor hoặc static copy factory trừ khi bắt buộc kế thừa API cũ.
- **Có field collection/object mutable nào đang bị gán tham chiếu trực tiếp (`this.items = other.items`) hoặc dùng `toBuilder()` trên `List` mutable không?** Kiểm tra ngay khả năng rò rỉ mutation về bản gốc.
- **Nhân bản JPA `@Entity` hoặc chứng từ nghiệp vụ có quên reset `id`, `@Version`, `status`, `sku`/`code` duy nhất không?** Nếu có, nguy cơ ghi đè dòng cũ hoặc lỗi `UNIQUE` trên production rất cao.
- **Có đang dùng `ObjectMapper` / Java Serialization để deep copy trong luồng nóng không?** Kiểm tra hiệu năng, field `transient` và nguy cơ kích hoạt lazy loading toàn bộ đồ thị entity.
- **Đã có unit test kiểm chứng bản sao độc lập (`usingRecursiveComparison()` + sửa bản sao không đổi bản gốc) chưa?** Test này sẽ tự động bảo vệ khi người khác thêm field mới vào class.

## 7. Góc phỏng vấn

Phỏng vấn Prototype luôn kiểm tra hai trục: sự khác biệt giữa shallow/deep copy ở mức bộ nhớ tham chiếu, và hiểu biết sâu về lý do Java `Cloneable` bị đánh giá là thiết kế lỗi.

:::interview "Prototype là gì? Shallow copy và deep copy khác nhau thế nào? Vì sao `Cloneable`/`clone()` bị coi là thiết kế lỗi?"
Trình bày đủ 3 phần ngắn gọn, chính xác kỹ thuật:

1. **Prototype & Shallow vs Deep copy:** Prototype tạo object mới bằng cách sao chép object mẫu khi khởi tạo từ đầu tốn kém (ví dụ cấu hình chiến dịch, đơn hàng mẫu). **Shallow copy** chỉ chép giá trị field nên các field tham chiếu (`List<DraftItem>`) vẫn trỏ chung một object — sửa bản sao làm hỏng bản gốc. **Deep copy** tạo mới các object mutable thuộc riêng nó (nhưng vẫn chia sẻ an toàn các thành phần bất biến như `String`, `record` và giữ tham chiếu tới thực thể độc lập như `Customer`).
2. **Vì sao `Cloneable`/`clone()` bị coi là thiết kế lỗi (*Effective Java*):** `Cloneable` là marker interface không khai báo method nào; `Object.clone()` là `protected`, mặc định chỉ shallow copy, tạo object **không qua constructor** (bỏ qua invariant), xung đột với field `final` khi muốn deep copy, trả về `Object` phải ép kiểu và ném checked exception `CloneNotSupportedException`.
3. **Thay thế thực chiến:** Dùng **copy constructor**, **static copy factory** (`OrderDraft.copyOf`), hoặc thiết kế **bất biến** (`record` + method wither) để loại bỏ nhu cầu sao chép.

**Follow-up hay gặp:**
- *"Sao chép sâu một đồ thị object có tham chiếu vòng (ví dụ node con trỏ ngược về cha) thì xử lý thế nào?"* → Truyền theo một `IdentityHashMap<Object, Object>` ánh xạ từ *bản gốc → bản sao* (so sánh theo `==`, không bị ảnh hưởng bởi `equals()`). Trước khi đệ quy sang các field con, kiểm tra xem node hiện tại đã có trong map chưa; nếu có thì trả về ngay bản sao đã tạo. Cách này vừa chặn `StackOverflowError` vừa bảo toàn cấu trúc các node dùng chung.
- *"Scope `prototype` của Spring có phải là Prototype pattern không?"* → **Không.** Spring tạo bean `prototype` mới bằng cách gọi constructor và inject phụ thuộc mỗi lần được yêu cầu, hoàn toàn không sao chép từ một object mẫu nào.

**Bị trừ điểm:** nói `Object.clone()` mặc định là deep copy, hoặc không biết `clone()` bỏ qua constructor và xung đột với field `final`.
:::

:::interview "Copy constructor, Lombok `toBuilder()` và serialization: so sánh và chọn cách nào để sao chép object?"
So sánh trực tiếp theo tiêu chí kiểm soát, hiệu năng và độ an toàn:

1. **Copy constructor / Static copy factory (mặc định cho object mutable):** tường minh, đi qua constructor nên giữ trọn validation, tự quyết định từng field chép sâu hay chia sẻ, dễ reset `id`/`status` cho JPA entity; chỉ cần kèm AssertJ `usingRecursiveComparison()` trong test để tránh quên field mới.
2. **Lombok `toBuilder()`:** gọn cho object bất biến sửa vài trường, nhưng **chỉ shallow copy với collection** — chỉ an toàn khi collection bên trong bất biến (`List.copyOf` trong constructor).
3. **Serialization (Java / JSON):** tự động chép sâu toàn bộ không cần viết tay, nhưng chậm, tốn CPU, bỏ qua constructor (với Java serialization), mất field `transient`, dễ kéo theo cả đồ thị object khổng lồ và lỗi với field không serializable — chỉ hợp cho test hoặc DTO nhỏ hiếm khi dùng.
4. **Java 21 `record` bất biến:** ưu tiên cao nhất cho value object — không cần sao chép, chỉ dùng method wither trả object mới.

**Follow-up hay gặp:**
- *"Vì sao thiết kế bất biến làm việc sao chép trở nên gần như không cần thiết?"* → Vì không ai thay đổi được trạng thái bên trong của object bất biến sau khi tạo, nên mọi nơi có thể chia sẻ chung một tham chiếu mà không sợ tác dụng phụ; khi cần biến thể mới chỉ cần tạo `record` mới thay đúng 1–2 trường khác biệt.

**Bị trừ điểm:** dùng `toBuilder()` trên class có `List` mutable rồi sửa list của bản sao mà không nhận ra bản gốc bị đổi theo; hoặc khuyên dùng serialization làm cách deep copy chuẩn trên production.
:::

## Key takeaways

- Prototype tạo object bằng cách sao chép mẫu; cốt lõi là phân loại từng field (chép sâu field mutable riêng, chia sẻ bất biến, giữ tham chiếu thực thể độc lập).
- Tránh Cloneable và Object.clone() vì mặc định shallow copy, bỏ qua constructor, xung đột field final và dễ gãy khi kế thừa.
- Dùng copy constructor hoặc static copy factory cho object mutable, và dùng AssertJ usingRecursiveComparison() để bắt lỗi quên chép field mới.
- Khi nhân bản JPA entity hay chứng từ nghiệp vụ, luôn reset id, @Version, mã duy nhất và trạng thái về đầu vòng đời; dùng IdentityHashMap nếu đồ thị có vòng.
- Thiết kế bất biến bằng Java 21 record + wither giúp chia sẻ an toàn và giảm hẳn nhu cầu sao chép; lưu ý @Scope("prototype") của Spring không phải Prototype.
