---
id: art-prototype-pattern
slug: prototype-pattern
title: "Prototype pattern: tạo object mới bằng cách sao chép, shallow và deep copy"
summary: "Prototype tạo object từ một mẫu có sẵn: shallow copy và deep copy khác nhau thế nào, vì sao tránh Cloneable và clone(), copy constructor, toBuilder và object bất biến, prototype registry cho mẫu cấu hình."
topic: design-pattern
subtopic: "Creational"
level: intermediate
readTimeMin: 17
tags: [prototype, creational, clone, cloneable, shallow-copy, deep-copy, copy-constructor, immutable]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-15, q-design-pattern-40]
relatedArticles: [builder-pattern, abstract-factory-pattern, memento-pattern]
---

Tính năng "đặt lại đơn cũ" nghe đơn giản: sao chép đơn hàng cũ, cho khách sửa, rồi đặt. Cho tới khi khách xoá một món trong đơn mới và món đó cũng biến mất khỏi đơn cũ trong lịch sử. Prototype là pattern tạo object mới bằng cách sao chép một mẫu; khó khăn của nó không nằm ở cấu trúc mà ở câu hỏi "**sao chép sâu tới đâu**". Phỏng vấn Middle hay hỏi shallow và deep copy, và vì sao `Cloneable` bị coi là thiết kế lỗi.

## 1. Tổng quan: Prototype là gì và tại sao cần

Mục này trả lời: khi nào sao chép tốt hơn tạo mới, và sao chép sai gây ra chuyện gì.

### 1.1 Vấn đề cần giải quyết

Hai nhu cầu ở **ShopNow**:

- **Đặt lại đơn cũ.** Khách muốn mua lại đúng những món của đơn tháng trước, có thể sửa số lượng. Dựng lại từ đầu phải truy vấn sản phẩm, giá, địa chỉ; sao chép đơn cũ nhanh hơn nhiều.
- **Nhân bản chiến dịch khuyến mãi.** Đội marketing tạo chiến dịch mới bằng cách sao chép chiến dịch tháng trước (40 điều kiện, 12 phần thưởng) rồi sửa vài chỗ.

Phiên bản đầu dùng sao chép nông: bản sao và bản gốc dùng chung danh sách sản phẩm. Khách xoá một món trong đơn mới, đơn cũ trong lịch sử cũng mất món đó; marketing sửa điều kiện của chiến dịch mới, chiến dịch đang chạy cũng đổi theo.

### 1.2 Prototype là gì

**Prototype** là pattern tạo object mới bằng cách **sao chép một object mẫu** (prototype) thay vì dựng lại từ đầu. Object mẫu biết cách sao chép chính nó, nên client không cần biết class cụ thể hay cách khởi tạo.

Hình dung photocopy một hợp đồng mẫu rồi điền tên khách: nhanh hơn soạn lại, và bản gốc giữ nguyên. Nhưng nếu bản photo chỉ ghi "phụ lục: xem bản gốc", thì sửa phụ lục sẽ ảnh hưởng mọi bản; đó là **shallow copy**. Phép so sánh dừng ở chỗ: trong code, việc "chép sâu tới đâu" phải được quyết định cho từng field.

```text
 Shallow copy                         Deep copy
 order1 --> items --+                 order1 --> items1 [A, B]
 order2 --> items --+--> [A, B]       order2 --> items2 [A, B]
 sửa qua order2: order1 đổi theo      hai danh sách độc lập
```

### 1.3 Dùng để làm gì

- Tạo object từ mẫu khi dựng từ đầu tốn kém: đặt lại đơn cũ, nhân bản cấu hình, tạo dữ liệu test từ một mẫu chuẩn.
- Lưu bản chụp trạng thái để khôi phục (gần với Memento).
- Trong JDK: copy constructor của collection (`new ArrayList<>(other)`), `List.copyOf()`.

### 1.4 Vì sao chọn Prototype (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Dựng lại từ đầu | Không dính dữ liệu cũ | Tốn kém, lặp logic khởi tạo | Object đơn giản |
| `clone()` mặc định | Có sẵn | Shallow, bỏ qua constructor, nhiều bẫy | Tránh dùng |
| **Copy constructor / static copy factory** | Tường minh, đi qua constructor, tự quyết chép sâu | Phải viết tay | Object mutable cần nhân bản |
| Object bất biến | Không cần sao chép | Mỗi thay đổi tạo object mới | Phần lớn value object |

**Khi nào không nên dùng:** object bất biến (`record` với thành phần bất biến) không cần sao chép; chia sẻ tham chiếu là an toàn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Builder pattern](builder-pattern) (object bất biến, `toBuilder()`).

- **Mục 2**: thuật ngữ (shallow, deep, defensive copy...).
- **Mục 3**: shallow copy gây lỗi thế nào, deep copy đúng ra sao (có sơ đồ động); vấn đề của `Cloneable`.
- **Mục 4**: sao chép đơn hàng, prototype registry cho chiến dịch khuyến mãi.
- **Mục 5–6**: bẫy và so sánh các cách sao chép.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Prototype** | Object mẫu được sao chép | Đơn tháng trước, chiến dịch mẫu |
| **Shallow copy** | Chép giá trị field; field tham chiếu vẫn trỏ chung object | Hai đơn chung một `List<OrderItem>` |
| **Deep copy** | Chép cả các object mutable bên trong | Mỗi đơn một danh sách riêng |
| **Copy constructor** | Constructor nhận object cùng kiểu và sao chép | `new OrderDraft(other)` |
| **Static copy factory** | Method `static` tạo bản sao | `OrderDraft.copyOf(other)` |
| **Defensive copy** | Sao chép tham số mutable khi nhận vào hoặc trả ra, để bên ngoài không sửa được trạng thái | `List.copyOf(items)` trong constructor |
| **Prototype registry** | Kho các mẫu có tên, client lấy bản sao theo tên | `CampaignTemplates.copyOf("FLASH_SALE")` |

**Mô hình tư duy:** với mỗi field, hỏi "field này **mutable** và **thuộc riêng** object không?". Bất biến (`String`, `Long`, `record` bất biến): chia sẻ an toàn. Mutable và thuộc riêng: phải chép. Mutable nhưng là tham chiếu dùng chung có chủ đích (khách hàng): giữ tham chiếu.

## 3. Cơ chế hoạt động

### 3.1 Shallow copy: bản sao sửa luôn bản gốc

```flow
title: Sao chép nông: xoá món trong đơn mới làm mất món ở đơn cũ
actors: Khách, ReorderService, Đơn cũ (lịch sử), Danh sách items, Đơn mới
Khách -> ReorderService: đặt lại đơn #1001
ReorderService -> Đơn mới: new OrderDraft(old) với this.items = old.items | Chỉ chép tham chiếu tới danh sách.
note Danh sách items: một danh sách, hai object cùng trỏ vào
Khách -> Đơn mới: xoá "Chuột không dây"
Đơn mới -> Danh sách items: remove("Chuột không dây") | Sửa danh sách dùng chung.
Khách -> Đơn cũ (lịch sử): xem lại đơn #1001
Đơn cũ (lịch sử) -> Danh sách items: đọc items
Danh sách items --> Đơn cũ (lịch sử): thiếu "Chuột không dây" | Lịch sử bị sửa ngầm: hoá đơn cũ không còn khớp số tiền.
```

### 3.2 Deep copy: hai object độc lập

```flow
title: Sao chép sâu: mỗi đơn một danh sách riêng
actors: ReorderService, Đơn cũ (lịch sử), Đơn mới
ReorderService -> Đơn cũ (lịch sử): đọc items
ReorderService -> Đơn mới: tạo danh sách mới | new ArrayList<>(size)
ReorderService -> Đơn mới: thêm new DraftItem(item) cho từng món | DraftItem mutable (đổi số lượng) nên chép từng cái.
note: String, Long, record bất biến được chia sẻ, không cần chép
ReorderService -> Đơn mới: xoá "Chuột không dây" | Chỉ danh sách của đơn mới thay đổi.
Đơn cũ (lịch sử) -> Đơn cũ (lịch sử): vẫn đủ món | Lịch sử nguyên vẹn.
```

### 3.3 Vì sao tránh `Cloneable` và `clone()`

Java có sẵn cơ chế sao chép, nhưng thiết kế của nó có nhiều vấn đề (sách *Effective Java* dành hẳn một mục để khuyên tránh):

1. `Cloneable` là marker interface **không có method**. `clone()` nằm ở `Object` và là `protected`; gọi `clone()` trên object không cài `Cloneable` ném `CloneNotSupportedException`.
2. `Object.clone()` chép từng field theo kiểu **shallow**, và tạo object **không qua constructor**: mọi kiểm tra trong constructor bị bỏ qua.
3. Muốn deep copy phải gán lại field sau khi clone, điều này **xung đột với field `final`**.
4. Kiểu trả về là `Object`, phải ép kiểu; checked exception gây phiền.
5. Lớp con kế thừa `clone()` của lớp cha có thể quên chép field mới của mình.

Thay thế: **copy constructor**, **static copy factory**, `toBuilder()`, và thiết kế **bất biến** để khỏi phải sao chép.

### 3.4 Quyết định chép hay chia sẻ cho từng loại field

"Deep copy" không có nghĩa là chép mọi thứ. Mỗi field cần một quyết định riêng, và quyết định sai theo hướng nào cũng gây lỗi:

| Loại field | Quyết định | Lý do |
|---|---|---|
| Kiểu nguyên thuỷ (`long`, `int`) | Chép giá trị | Không có gì để chia sẻ |
| Object bất biến (`String`, `LocalDate`, record bất biến) | Chia sẻ | Không ai sửa được, chép chỉ tốn bộ nhớ |
| Object có thể thay đổi **thuộc riêng** object này (danh sách món của đơn nháp) | Chép sâu | Sửa bản sao không được ảnh hưởng bản gốc |
| Tham chiếu tới thực thể **độc lập** (khách hàng, sản phẩm trong catalog) | Giữ tham chiếu (hoặc id) | Bản sao vẫn thuộc về cùng khách hàng; chép khách hàng là sai về nghiệp vụ |
| Tài nguyên (connection, khoá, luồng I/O) | **Không** chép | Hai object không được cùng sở hữu một tài nguyên |
| Đồ thị có vòng (A trỏ B, B trỏ lại A) | Chép kèm bảng "đã chép" theo danh tính | Không có bảng này, đệ quy chép vô hạn |

Dòng thứ tư là chỗ hay sai nhất: "đặt lại đơn" cần bản sao của **danh sách món**, nhưng mỗi món vẫn trỏ tới **cùng** sản phẩm trong catalog; chép luôn object sản phẩm tạo ra một sản phẩm "ma" không có trong hệ thống.

### 3.5 Những cách sao chép khác và một sự nhầm lẫn tên gọi

- **Sao chép qua serialize** (ghi object ra JSON hoặc byte rồi đọc lại): ngắn gọn, tự xử lý độ sâu, nhưng chậm hơn copy constructor nhiều lần, bỏ qua kiểm tra trong constructor (với Java serialization), và chép luôn những thứ không nên chép (bảng trên). Chỉ hợp cho công cụ, test, hoặc object nhỏ ít khi sao chép.
- **Entity JPA**: bản sao của một entity phải có `id` và `@Version` là `null` để được chèn thành dòng mới, và các entity con phải được tạo mới với tham chiếu cha trỏ về bản sao (mục 4.4). Chép nguyên entity đang được quản lý rồi `save` sẽ ghi đè dòng cũ.
- **Scope `prototype` của Spring không phải pattern Prototype**: Spring tạo bean prototype bằng cách gọi constructor và tiêm phụ thuộc mỗi lần được hỏi (bài Bean scope), không sao chép object mẫu nào. Hai thứ trùng tên, khác cơ chế.

Pattern Prototype của GoF có giá trị nhất khi **tạo object từ đầu đắt hơn sao chép** (object nạp từ nhiều nguồn, hoặc đã được cấu hình qua nhiều bước) hoặc khi loại object cần tạo chỉ biết lúc chạy qua một mẫu (mục 4.3).

## 4. Sử dụng trong thực tế

### 4.1 Copy constructor cho bản nháp đơn hàng

Phiên bản đúng. Để ý quyết định cho từng field.

```java
public class OrderDraft {
    private final long customerId;                 // long: giá trị, chép trực tiếp
    private final List<DraftItem> items;           // mutable, thuộc riêng: chép sâu
    private String note;                           // String bất biến: chia sẻ an toàn
    private final Address shippingAddress;         // record bất biến: chia sẻ an toàn

    public OrderDraft(OrderDraft other) {
        this.customerId = other.customerId;
        this.items = new ArrayList<>(other.items.size());
        for (DraftItem item : other.items) this.items.add(new DraftItem(item));
        this.note = other.note;
        this.shippingAddress = other.shippingAddress;
    }

    public static OrderDraft reorderFrom(Order past) {           // static copy factory từ đơn đã đặt
        OrderDraft draft = new OrderDraft(past.customerId(), past.shippingAddress());
        past.items().forEach(i -> draft.items.add(new DraftItem(i.sku(), i.quantity())));
        return draft;
    }
}
```

Đơn trong lịch sử nên là object bất biến (`record Order` với `List.copyOf`). Khi đó dù ai giữ tham chiếu, nó không bao giờ bị sửa; bản nháp mutable được tạo **từ** nó, không dùng chung gì với nó.

### 4.2 Object bất biến: "bản sao có chỉnh sửa" là object mới

Với `record` bất biến, không cần sao chép; method wither trả về object mới:

```java
public record CampaignRule(String name, Spec condition, Reward reward, LocalDate validTo) {
    public CampaignRule withValidTo(LocalDate newDate) {
        return new CampaignRule(name, condition, reward, newDate);    // các thành phần khác dùng chung
    }
}
```

Chia sẻ `condition` và `reward` giữa hai object là an toàn vì chúng cũng bất biến. Đây là lý do thiết kế bất biến làm Prototype gần như biến mất.

### 4.3 Prototype registry cho chiến dịch khuyến mãi

Đội marketing tạo chiến dịch từ các mẫu có tên. Registry giữ mẫu và luôn trả về **bản sao**, để không ai sửa được mẫu gốc.

```java
@Component
public class CampaignTemplates {
    private final Map<String, Campaign> templates = new ConcurrentHashMap<>();

    public void register(String name, Campaign template) { templates.put(name, Campaign.copyOf(template)); }

    public Campaign newFrom(String name, String newCode) {
        Campaign template = templates.get(name);
        if (template == null) throw new UnknownTemplateException(name);
        Campaign copy = Campaign.copyOf(template);                    // luôn là bản sao sâu
        copy.rename(newCode);
        copy.setStatus(CampaignStatus.DRAFT);                         // bản sao luôn bắt đầu ở nháp
        return copy;
    }
}
```

Sao chép cả khi đăng ký và khi lấy ra: bên đăng ký sửa object của mình sau đó cũng không ảnh hưởng mẫu.

### 4.4 Nhân bản một trang sản phẩm (entity JPA)

Người bán muốn tạo sản phẩm mới bằng cách nhân bản một sản phẩm có sẵn rồi sửa vài chỗ. `Product` là entity có danh sách `ProductImage` và `ProductVariant` con:

```java
@Entity
public class Product {
    @Id @GeneratedValue private Long id;
    @Version private Long version;
    private String name;
    @ManyToOne(fetch = FetchType.LAZY) private Seller seller;       // thực thể độc lập: giữ tham chiếu
    @OneToMany(mappedBy = "product", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<ProductVariant> variants = new ArrayList<>();

    public Product duplicate(String newName) {
        Product copy = new Product();                                 // id và version để null: sẽ INSERT
        copy.name = newName;
        copy.seller = this.seller;                                    // cùng người bán
        for (ProductVariant v : this.variants) {
            copy.variants.add(v.copyFor(copy));                       // biến thể mới, trỏ về bản sao
        }
        return copy;
    }
}

@Entity
public class ProductVariant {
    @Id @GeneratedValue private Long id;
    @ManyToOne(fetch = FetchType.LAZY) private Product product;
    private String sku; private long price;

    ProductVariant copyFor(Product newOwner) {
        ProductVariant v = new ProductVariant();
        v.product = newOwner;
        v.sku = null;                                                 // SKU phải duy nhất: người bán đặt lại
        v.price = this.price;
        return v;
    }
}
```

Các điểm quyết định:

1. **`id`, `version` để `null`**: `save(copy)` sinh `INSERT`, không ghi đè sản phẩm gốc.
2. **SKU không được chép**: SKU là định danh nghiệp vụ duy nhất; chép nguyên sẽ vi phạm ràng buộc `UNIQUE` ngay khi lưu. Bản sao để trống, buộc người bán nhập.
3. **Tồn kho không thuộc bản sao**: tồn kho là thực tế vật lý của một SKU, không phải thuộc tính có thể nhân bản; method `copyFor` cố tình không có dòng nào cho nó.
4. **Gọi trong transaction** để các quan hệ lazy (`variants`) nạp được khi duyệt.

### 4.5 Test bản sao đầy đủ và độc lập

Hai lỗi phổ biến của sao chép: **quên chép** một field mới thêm sau, và **chia sẻ nhầm** một object có thể thay đổi. AssertJ kiểm tra được cả hai:

```java
class OrderDraftCopyTest {

    @Test
    void copyIsEqualButIndependent() {
        OrderDraft original = draftWith(item("PHONE-X", 1), item("CASE-1", 2));
        OrderDraft copy = new OrderDraft(original);

        assertThat(copy).usingRecursiveComparison().isEqualTo(original);       // không thiếu field nào
        assertThat(copy.items()).isNotSameAs(original.items());                // danh sách riêng
        assertThat(copy.items().get(0)).isNotSameAs(original.items().get(0));  // từng món riêng
        assertThat(copy.shippingAddress()).isSameAs(original.shippingAddress());  // bất biến: chia sẻ có chủ đích

        copy.items().get(0).changeQuantity(5);
        assertThat(original.items().get(0).quantity()).isEqualTo(1);           // gốc không đổi
    }
}
```

`usingRecursiveComparison()` so sánh mọi field theo đệ quy, kể cả field mới thêm vào sau này: thêm field `giftMessage` vào `OrderDraft` mà quên chép trong copy constructor thì test hỏng ngay, chỉ ra đúng tên field. Các dòng `isNotSameAs`/`isSameAs` ghi lại bằng code bảng quyết định ở mục 3.4.

## 5. Bẫy thường gặp và sự cố

### 5.1 Sao chép nông object có collection

- **Triệu chứng:** sửa bản sao làm đổi bản gốc; dữ liệu lịch sử "tự thay đổi".
- **Nguyên nhân:** `clone()` mặc định, copy constructor gán tham chiếu, hoặc Lombok `toBuilder()` (chép tham chiếu collection).
- **Cách phát hiện:** test: sao chép, sửa bản sao, khẳng định bản gốc không đổi.
- **Cách sửa:** chép collection và phần tử mutable; ưu tiên object bất biến.

### 5.2 Sao chép cả thứ không nên sao chép

- **Triệu chứng:** đơn mới mang theo `id`, `paymentId`, trạng thái `DELIVERED` của đơn cũ; lưu xuống thì ghi đè đơn cũ.
- **Nguyên nhân:** sao chép "toàn bộ" thay vì quyết định từng field.
- **Cách sửa:** copy constructor tường minh; reset định danh và trạng thái; bản sao luôn bắt đầu ở trạng thái đầu vòng đời.

### 5.3 Deep copy bằng serialization

- **Triệu chứng:** chậm, tốn CPU; lỗi khi object có field không serializable; đôi khi chép luôn cả đồ thị object khổng lồ.
- **Nguyên nhân:** dùng "serialize rồi deserialize" làm cách deep copy tổng quát.
- **Cách sửa:** chỉ dùng khi không còn cách khác và object nhỏ; ưu tiên copy constructor.

:::pitfall Tham chiếu vòng khi deep copy
Đồ thị object có vòng (đơn trỏ tới khách, khách trỏ lại danh sách đơn) làm deep copy đệ quy ngây thơ chạy mãi tới `StackOverflowError`. Quyết định rõ ranh giới: chép phần "thuộc riêng" (dòng hàng), giữ tham chiếu với phần "dùng chung" (khách hàng).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách sao chép | Đi qua constructor | Kiểm soát độ sâu | Rủi ro | Dùng khi |
|---|---|---|---|---|
| `clone()` | Không | Phải tự gán lại (xung đột `final`) | Cao | Tránh |
| Copy constructor | Có | Tường minh từng field | Thấp | Mặc định cho object mutable |
| Static copy factory | Có | Tường minh, có tên | Thấp | Nhiều cách sao chép khác nhau |
| `toBuilder()` (Lombok) | Có | Shallow với collection | Trung bình | Object bất biến ít collection |
| Serialization | Không | Sâu toàn bộ | Chậm, dễ chép thừa | Hiếm khi |
| Thiết kế bất biến | — | Không cần sao chép | Thấp | Phần lớn value object |

```text
Object bất biến?                         -> không sao chép, chia sẻ tham chiếu
Object mutable cần nhân bản?             -> copy constructor / static copy factory
Cần nhiều mẫu có tên?                    -> prototype registry, luôn trả bản sao
Đang dùng clone()?                       -> chuyển sang copy constructor
```

## 7. Góc phỏng vấn

:::interview "Shallow copy và deep copy khác nhau thế nào? Vì sao Cloneable/clone() bị coi là thiết kế lỗi?"
Shallow copy chép giá trị field, field tham chiếu vẫn trỏ chung object; deep copy chép cả object mutable bên trong. `Cloneable` là marker interface không có method, `clone()` là `protected` trong `Object`, mặc định shallow, tạo object không qua constructor (bỏ qua kiểm tra), xung đột với field `final`, trả `Object` và ném checked exception. Thay bằng copy constructor hoặc static copy factory, và thiết kế bất biến để khỏi phải sao chép. Bị trừ điểm: nói `clone()` mặc định là deep copy.
:::

:::interview "Copy constructor, toBuilder(), serialization: chọn cách nào để sao chép?"
Copy constructor hoặc static copy factory là mặc định: tường minh, đi qua constructor, quyết định từng field chép sâu hay chia sẻ. `toBuilder()` của Lombok tiện cho object bất biến nhưng chỉ chép tham chiếu collection. Serialization sao chép sâu toàn bộ nhưng chậm, dễ chép thừa và lỗi với field không serializable. Với `record` bất biến thì không cần sao chép, dùng method wither.
:::

## Key takeaways

- Prototype tạo object bằng cách sao chép một mẫu; câu hỏi chính là sao chép sâu tới đâu.
- Shallow copy chia sẻ field mutable: sửa bản sao làm đổi bản gốc; field bất biến thì chia sẻ an toàn.
- Tránh Cloneable và clone(); dùng copy constructor hoặc static copy factory.
- Bản sao reset định danh và trạng thái, không mang theo id hay trạng thái của bản gốc.
- Thiết kế bất biến làm nhu cầu sao chép gần như biến mất.
