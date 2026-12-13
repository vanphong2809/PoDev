---
id: art-spring-data-jpa-relationships
slug: spring-data-jpa-relationships
title: "Quan hệ entity trong JPA: @ManyToOne, @OneToMany, owning side, cascade và orphanRemoval"
summary: "Ánh xạ quan hệ JPA đúng ngay từ đầu: phân biệt owning side và mappedBy, đồng bộ hai phía bằng helper method, cascade vs orphanRemoval, @ManyToMany với Set, @OneToOne dùng @MapsId và checklist review PR."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 21
tags: [jpa, hibernate, entity-relationship, cascade, orphan-removal, mappedby]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-35, q-spring-36]
relatedArticles: [spring-data-jpa-basics, spring-data-jpa-performance, spring-data-jpa-queries, ddd-aggregates-domain-events]
---

Thêm một `OrderItem` vào `order.getItems()`, gọi `save()` không thấy lỗi gì nhưng mở database ra thì cột `order_id` là `NULL`. Hay xoá một dòng khỏi giỏ hàng và sản phẩm tương ứng bị xoá sạch khỏi danh mục. Cả hai sự cố kinh điển này đều đến từ việc dán annotation quan hệ JPA theo cảm tính mà bỏ qua quy tắc **owning side** và **vòng đời aggregate**. Bài này giúp bạn nhìn một entity là biết ngay khoá ngoại ghi từ phía nào, cascade lan tới đâu và Hibernate sẽ bắn câu SQL gì.

*(Đã quen `@ManyToOne`/`@OneToMany` cơ bản? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem sơ đồ owning side, bẫy `CascadeType.ALL`, `@ManyToMany`/`@OneToOne` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của quan hệ JPA

### 1.1 Nỗi đau trong codebase: ba bug trong một tuần

Nhìn 20 dòng ánh xạ entity `Order` và `OrderItem` mà đội **ShopNow** từng viết vội cho kịp sprint:

```java
// TRƯỚC KHI SỬA: đặt sai cascade, để lộ setter collection và quên đồng bộ hai phía
@Entity
public class Order {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    public List<OrderItem> getItems() { return items; } // lộ list gốc ra ngoài
    public void setItems(List<OrderItem> items) { this.items = items; } // vỡ orphanRemoval!
}

@Entity
public class OrderItem {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToOne // mặc định EAGER!
    @JoinColumn(name = "order_id")
    private Order order;

    @ManyToOne(cascade = CascadeType.ALL) // NGUY HIỂM: cascade sang entity dùng chung!
    @JoinColumn(name = "product_id")
    private Product product;
}
```

Chỉ sau một tuần đưa vào staging và production, ba lỗi liên tiếp xảy ra:

- **Mất dòng đơn hàng:** caller viết `order.getItems().add(new OrderItem(product, 2))` rồi lưu — `OrderItem` được chèn xuống bảng nhưng `order_id` là `NULL` (hoặc nổ lỗi `NOT NULL constraint`).
- **Xoá nhầm sản phẩm danh mục:** khách bỏ một dòng khỏi đơn, nhờ `orphanRemoval` kết hợp `cascade = ALL` trên `OrderItem.product`, Hibernate kéo luôn lệnh `DELETE FROM products` (gây lỗi khoá ngoại hoặc xoá mất sản phẩm đang bán).
- **SQL thừa hàng loạt ở `@ManyToMany`:** gỡ 1 trong 10 danh mục khỏi `List<Category>` của sản phẩm khiến Hibernate chạy 1 câu `DELETE` xoá sạch cả 10 liên kết rồi bắn 9 câu `INSERT` chèn lại 9 liên kết còn lại.

### 1.2 Bản chất và mô hình tư duy

Trong database, quan hệ giữa hai bảng chỉ được định nghĩa bằng đúng một **cột khoá ngoại** (ví dụ `order_items.order_id`). Nhưng trong Java, **quan hệ hai chiều** lại biểu diễn cùng một khoá ngoại đó ở hai nơi: `Order.items` và `OrderItem.order`.

```text
  Thế giới Java (Object)                 Thế giới Database (Bảng)
  Order ──items──> [OrderItem, ...]      orders(id, customer_id, ...)
    │                   │                  ▲
    └─customerId        └─order─> Order    │ khoá ngoại (nguồn sự thật)
                                         order_items(id, order_id, product_id)
```

Hãy nhớ hình ảnh **sổ hộ khẩu**: thông tin một người thuộc hộ nào chỉ được ghi chính thức trên dòng của chính người đó (cột khoá ngoại). Danh sách thành viên in ở bìa sổ chỉ là bản tóm tắt để đọc. Nếu bạn ghi thêm tên lên bìa sổ mà quên điền số hộ khẩu vào hồ sơ người đó, dữ liệu chính thức vẫn trống.

Trước khi gắn bất kỳ annotation quan hệ nào, luôn trả lời ba câu hỏi cốt lõi:

1. **Khoá ngoại nằm ở bảng nào?** Field tương ứng trên entity của bảng đó là **owning side** (phía sở hữu, gắn `@JoinColumn`); phía còn lại chỉ là **inverse side** (phía nghịch, gắn `mappedBy`).
2. **Hai entity có chung vòng đời (cùng aggregate) không?** Dòng đơn sống chết theo đơn → dùng `cascade` và `orphanRemoval` từ cha xuống con. Sản phẩm, khách hàng tồn tại độc lập → tuyệt đối không cascade.
3. **Có thật sự cần đi ngược từ cha sang con không?** Nếu không cần hoặc số con có thể lên hàng chục nghìn (như `Customer.orders`), đừng ánh xạ chiều ngược.

Ngoài ra, hãy tạo thói quen ghi đè mặc định fetch type của JPA ngay khi viết entity:

| Annotation | Fetch mặc định của JPA | Quy tắc thực chiến |
|---|---|---|
| `@ManyToOne` | `EAGER` | **Luôn đổi sang `FetchType.LAZY`** để tránh truy vấn ngầm |
| `@OneToOne` | `EAGER` | Đổi sang `LAZY` và tránh ánh xạ chiều `mappedBy` (Mục 4.2) |
| `@OneToMany` | `LAZY` | Giữ nguyên |
| `@ManyToMany` | `LAZY` | Giữ nguyên |

## 2. Owning side, `mappedBy` và đồng bộ hai phía

### 2.1 Vì sao chỉ thêm vào `order.getItems()` để lại khoá ngoại `NULL`

Vì hai field `Order.items` và `OrderItem.order` có thể mâu thuẫn (ví dụ một item nằm trong list của đơn A nhưng field `order` lại trỏ sang đơn B), JPA quy định dứt khoát: **Hibernate chỉ đọc owning side để ghi cột khoá ngoại**. Trong cặp `@OneToMany` / `@ManyToOne`, owning side luôn là phía `@ManyToOne` (nơi giữ cột `order_id`).

Sơ đồ dưới đây cho thấy đúng điều xảy ra khi caller chỉ gọi `order.getItems().add(item)` mà quên gán `item.order`:

```flow
title: Chỉ thêm OrderItem ở phía nghịch (mappedBy): order_id bị NULL
actors: OrderService, PersistenceContext, Hibernate, PostgreSQL
OrderService -> PersistenceContext: order.getItems().add(item) | Chỉ sửa Order.items (inverse side).
OrderService -> PersistenceContext: commit transaction
PersistenceContext -> Hibernate: flush -> cascade PERSIST tới item mới
Hibernate -> Hibernate: đọc owning side (item.order) | item.order đang là null!
Hibernate -> PostgreSQL: INSERT INTO order_items (order_id, ...) VALUES (NULL, ...)
PostgreSQL -x Hibernate: lỗi NOT NULL constraint (hoặc lưu dòng mồ côi nếu cột cho phép NULL)
note: Luôn đồng bộ cả hai phía qua method addItem() đặt trên entity cha
```

Ở chiều ngược lại, nếu bạn chỉ gán `item.setOrder(order)` mà không thêm vào `order.items`, database vẫn ghi đúng `order_id`, nhưng trong cùng persistence context lời gọi `order.getItems()` sẽ không thấy item mới cho tới khi nạp lại từ DB.

### 2.2 Refactor (After): gói kín đồng bộ hai phía trong `Order` và dùng `getReferenceById`

Giải pháp chuẩn là đóng kín collection ở phía cha: `getItems()` trả `Collections.unmodifiableList(items)`, bỏ hẳn `setItems()`, mọi thao tác đi qua `addItem()` / `removeItem()`, và constructor của `OrderItem` bắt buộc nhận `Order`:

```java
// SAU KHI SỬA: phía cha kiểm soát toàn bộ vòng đời và đồng bộ 2 phía
@Entity
@Table(name = "orders")
public class Order {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    public void addItem(Product product, int quantity) {
        OrderItem item = new OrderItem(this, product, quantity); // gán owning side ngay
        items.add(item);                                         // đồng bộ inverse side
    }

    public void removeItem(OrderItem item) {
        items.remove(item);      // orphanRemoval -> sinh DELETE khi flush
        item.detachFromOrder();  // gỡ tham chiếu phía sở hữu
    }

    public List<OrderItem> getItems() {
        return Collections.unmodifiableList(items); // chặn sửa list trực tiếp từ ngoài
    }
}
```

Phía con (`OrderItem`) giữ khoá ngoại, đặt `fetch = FetchType.LAZY` và tuyệt đối không đặt cascade lên `product`:

```java
@Entity
@Table(name = "order_items")
public class OrderItem {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false) // owning side
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false) // KHÔNG cascade!
    private Product product;

    private int quantity;

    protected OrderItem() {}

    OrderItem(Order order, Product product, int quantity) {
        this.order = order;
        this.product = product;
        this.quantity = quantity;
    }

    void detachFromOrder() { this.order = null; }
}
```

**Mẹo tối ưu khi chỉ có `productId`:** nếu request đặt hàng gửi lên `productId` và bạn không cần đọc field nào của `Product`, hãy dùng `productRepository.getReferenceById(line.productId())` — Hibernate tạo proxy chỉ chứa ID mà **không chạy `SELECT`**, đủ để điền cột `product_id`. Chỉ lưu ý rằng nếu `productId` không tồn tại, lỗi chỉ nổ lúc flush (vi phạm FK) hoặc lúc gọi getter trên proxy (`EntityNotFoundException`).

```java
@Transactional
public Long placeOrder(PlaceOrderRequest req) {
    Order order = new Order();
    for (var line : req.lines()) {
        Product productRef = productRepository.getReferenceById(line.productId()); // không SELECT
        order.addItem(productRef, line.quantity());
    }
    return orderRepository.save(order).getId(); // cascade PERSIST tự lưu mọi OrderItem
}
```

## 3. `Cascade` vs `orphanRemoval` và xoá hàng loạt

### 3.1 Phân biệt `CascadeType.REMOVE` và `orphanRemoval = true`

**Cascade** lan truyền thao tác JPA (`PERSIST`, `MERGE`, `REMOVE`, `REFRESH`, `DETACH`, hoặc `ALL`) theo đúng chiều của field có khai báo annotation. Nhiều dev nhầm `CascadeType.REMOVE` với `orphanRemoval = true`:

```text
Thao tác trong Java             cascade = REMOVE      orphanRemoval = true
---------------------------------------------------------------------------
em.remove(order)                Xoá mọi item          Xoá mọi item
order.getItems().remove(item)   Không làm gì (*)      DELETE đúng item đó
(*) item vẫn nằm lại trong DB nếu không tự xoá.
```

Với một aggregate đúng nghĩa (dòng đơn không có ý nghĩa khi tách khỏi đơn), hãy kết hợp cả hai ở phía cha: `cascade = CascadeType.ALL, orphanRemoval = true`.

Ngược lại, sơ đồ dưới đây minh hoạ thảm hoạ khi ai đó đặt nhầm `cascade = CascadeType.ALL` lên `@ManyToOne Product product` của `OrderItem`:

```flow
title: Thảm hoạ đặt CascadeType.ALL trên @ManyToOne tới entity dùng chung
actors: OrderService, PersistenceContext, Hibernate, PostgreSQL
OrderService -> PersistenceContext: order.removeItem(item) | Bỏ 1 dòng khỏi đơn.
OrderService -> PersistenceContext: commit transaction
PersistenceContext -> Hibernate: flush -> orphanRemoval đánh dấu remove(item)
Hibernate -> Hibernate: đọc OrderItem.product có cascade = ALL | Lan truyền REMOVE sang Product!
Hibernate -> PostgreSQL: DELETE FROM order_items WHERE id = 105
Hibernate -> PostgreSQL: DELETE FROM products WHERE id = 9 | Cố xoá luôn sản phẩm dùng chung!
PostgreSQL -x Hibernate: lỗi FK constraint (nếu còn đơn khác) hoặc MẤT LUÔN sản phẩm khỏi danh mục!
note: Chỉ đặt cascade từ cha xuống con cùng vòng đời; không bao giờ cascade trên @ManyToOne / @ManyToMany
```

### 3.2 Xoá số lượng lớn không tải từng entity qua cascade

Khi cần dọn 100.000 đơn cũ trong batch job, gọi `orderRepository.delete(order)` với `cascade = ALL` sẽ ép Hibernate tải toàn bộ `OrderItem` lên RAM rồi bắn từng câu `DELETE ... WHERE id = ?` một. Thay vào đó, hãy xoá trực tiếp bằng `@Modifying` theo từng lô khoảng 1.000 ID — xoá bảng con trước, bảng cha sau trong cùng transaction:

```java
public interface OrderItemRepository extends JpaRepository<OrderItem, Long> {
    @Modifying(clearAutomatically = true)
    @Query("delete from OrderItem i where i.order.id in :orderIds")
    int deleteByOrderIds(@Param("orderIds") List<Long> orderIds);
}

public interface OrderRepository extends JpaRepository<Order, Long> {
    @Modifying(clearAutomatically = true)
    @Query("delete from Order o where o.id in :ids")
    int deleteByIds(@Param("ids") List<Long> ids);
}
```

(Nếu dùng `ON DELETE CASCADE` ở tầng database thay vì xoá hai bước, cần ghi chú rõ ngay trên entity để đồng đội biết DB đang tự dọn bảng con.)

### 3.3 Kiểm thử quan hệ bằng `@DataJpaTest`

Viết test ngắn trên database thật (hoặc Testcontainers) để khoá hai bất biến: `addItem` ghi đúng `order_id`, và `removeItem` chỉ xoá `order_items` mà giữ nguyên `products`:

```java
@DataJpaTest
class OrderRelationshipTest {
    @Autowired OrderRepository orders;
    @Autowired ProductRepository products;
    @Autowired TestEntityManager tem;

    @Test
    void orphanRemovalDeletesOnlyOrderItemAndKeepsProduct() {
        Product phone = tem.persistFlushFind(new Product("PHONE-X"));
        Order order = new Order();
        order.addItem(phone, 2);
        Order saved = orders.saveAndFlush(order);
        tem.clear();

        Order loaded = orders.findById(saved.getId()).orElseThrow();
        loaded.removeItem(loaded.getItems().getFirst());
        tem.flush();
        tem.clear();

        assertThat(orders.findById(saved.getId()).orElseThrow().getItems()).isEmpty();
        assertThat(products.findById(phone.getId())).isPresent(); // sản phẩm còn nguyên
    }
}
```

## 4. `@ManyToMany` và `@OneToOne`: làm gọn để không sinh SQL thừa

### 4.1 `@ManyToMany`: dùng `Set` thay vì `List`, và chuyển sang entity trung gian khi cần cột phụ

Trong `@ManyToMany`, phía khai báo `@JoinTable` là owning side (phía kia dùng `mappedBy`). Bảng nối `product_categories(product_id, category_id)` không có khoá chính riêng cho từng dòng. Nếu bạn dùng `List<Category>` không có cột thứ tự (Hibernate gọi là **bag**), khi gọi `remove(category)` Hibernate không biết xoá dòng nào nên phải chạy `DELETE FROM product_categories WHERE product_id = ?` (xoá sạch) rồi `INSERT` lại toàn bộ các phần tử còn lại!

Đổi sang `Set<Category>` (kèm `equals`/`hashCode` ổn định) sẽ rút 10 câu SQL xuống đúng 1 câu `DELETE ... WHERE product_id = ? AND category_id = ?`. Tuyệt đối không đặt `CascadeType.REMOVE` (hay `ALL`) trên `@ManyToMany` để tránh xoá một sản phẩm kéo sập luôn danh mục dùng chung:

```java
@Entity
public class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToMany(cascade = {CascadeType.PERSIST, CascadeType.MERGE}) // KHÔNG REMOVE
    @JoinTable(
        name = "product_categories",
        joinColumns = @JoinColumn(name = "product_id"),
        inverseJoinColumns = @JoinColumn(name = "category_id")
    )
    private Set<Category> categories = new HashSet<>();

    public void addCategory(Category c) { categories.add(c); }
    public void removeCategory(Category c) { categories.remove(c); }
}
```

Nếu một danh mục chứa hàng chục nghìn sản phẩm, hãy **bỏ hẳn** chiều ngược `Category.products` để tránh Hibernate tải hàng chục nghìn dòng lên RAM chỉ để kiểm tra trùng khi thêm 1 sản phẩm.

Khi bảng nối cần thêm cột nghiệp vụ (như `display_order` hay `assigned_at`), `@ManyToMany` không thể đáp ứng — hãy chuyển sang một **entity trung gian** `ProductCategory` với hai `@ManyToOne(fetch = LAZY)` và khoá ghép `@EmbeddedId` dùng Java `record` (được hỗ trợ từ **Hibernate 6.2+**):

```java
@Embeddable
public record ProductCategoryId(Long productId, Long categoryId) implements Serializable {}

@Entity
@Table(name = "product_categories")
public class ProductCategory {
    @EmbeddedId
    private ProductCategoryId id;

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("productId")
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY)
    @MapsId("categoryId")
    private Category category;

    private int displayOrder;
}
```

`@MapsId` báo cho Hibernate lấy giá trị khoá ghép trực tiếp từ hai quan hệ `@ManyToOne` mà không tạo trùng cột khoá ngoại.

### 4.2 `@OneToOne`: dùng `@MapsId` dùng chung khoá chính và tránh chiều `mappedBy`

Khi tách thông tin chi tiết ít đọc (như `PaymentDetail`) sang bảng phụ, cách gọn và hiệu quả nhất là dùng chung khoá chính với `Order` qua `@MapsId` và **chỉ ánh xạ một chiều** từ `PaymentDetail` sang `Order`:

```java
@Entity
@Table(name = "payment_details")
public class PaymentDetail {
    @Id
    private Long id; // trùng giá trị với order.id

    @OneToOne(fetch = FetchType.LAZY)
    @MapsId
    @JoinColumn(name = "order_id")
    private Order order;

    private String gatewayTransactionId;
    private String cardLast4;
}
```

Vì sao nên tránh ánh xạ chiều ngược `Order.paymentDetail` với `@OneToOne(mappedBy = "order", fetch = LAZY)`? Vì khi tải `Order`, Hibernate cần biết phải đặt field `paymentDetail` là `null` hay là một proxy — nhưng khoá ngoại lại nằm ở bảng `payment_details`. Kết quả là Hibernate buộc phải bắn thêm một câu `SELECT` phụ cho mỗi `Order` dù bạn đã ghi `LAZY` (trừ khi bật bytecode enhancement). Với `@MapsId` một chiều, lúc nào cần chi tiết thanh toán bạn chỉ cần gọi `paymentDetailRepository.findById(orderId)`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Chỉ cập nhật phía nghịch (`mappedBy`)

- **Triệu chứng:** Lưu entity cha xong không thấy báo lỗi nhưng cột khoá ngoại ở bảng con là `NULL`, hoặc nổ `null value in column "order_id" violates not-null constraint`.
- **Nguyên nhân:** Caller gọi `order.getItems().add(item)` mà quên gán `item.order = order`; Hibernate chỉ đọc owning side để dựng câu `INSERT`.
- **Cách phát hiện:** Bật log `org.hibernate.SQL: debug` khi chạy `@DataJpaTest` và kiểm tra tham số cột khoá ngoại trong câu `INSERT`.
- **Cách sửa:** Đóng kín collection (`Collections.unmodifiableList`) và cung cấp method tiện ích `addItem`/`removeItem` đồng bộ cả hai phía.

### 5.2 Đặt `CascadeType.ALL` / `REMOVE` / `MERGE` lên entity dùng chung

- **Triệu chứng:** Xoá dòng đơn hàng làm mất luôn sản phẩm hoặc nổ lỗi vi phạm khoá ngoại; lưu đơn hàng vô tình ghi đè dữ liệu mới của khách hàng bằng bản cũ.
- **Nguyên nhân:** Gắn `cascade = ALL` (hoặc `REMOVE`/`MERGE`) trên `@ManyToOne` tới `Product`/`Customer` hoặc `@ManyToMany` tới `Category` — các entity có vòng đời độc lập.
- **Cách phát hiện:** Tìm toàn bộ từ khoá `cascade` trên các field `@ManyToOne` và `@ManyToMany` trong codebase.
- **Cách sửa:** Chỉ giữ cascade từ cha xuống con trong cùng một aggregate; gỡ bỏ mọi cascade trên quan hệ trỏ sang entity dùng chung.

### 5.3 Gán lại object collection mới khi bật `orphanRemoval = true`

- **Triệu chứng:** Nổ `HibernateException: A collection with cascade="all-delete-orphan" was no longer referenced by the owning entity instance` lúc flush.
- **Nguyên nhân:** Code gọi `order.setItems(newList)` thay thế hoàn toàn `PersistentBag` mà Hibernate đang theo dõi để tìm phần tử bị gỡ bỏ.
- **Cách phát hiện:** Exception xuất hiện ngay lúc flush/commit; stack trace chỉ vào thao tác cập nhật entity có `orphanRemoval = true`.
- **Cách sửa:** Xoá bỏ setter cho collection; nếu cần thay toàn bộ phần tử, dùng `items.clear()` rồi thêm từng phần tử qua `addItem()`.

### 5.4 Tràn stack vì vòng lặp JSON / Lombok `@Data` và tải collection không giới hạn

- **Triệu chứng:** API trả về `StackOverflowError` khi serialize JSON hoặc log entity; hoặc thêm 1 đơn hàng cho khách VIP mất nhiều giây và tăng vọt RAM.
- **Nguyên nhân:** Trả trực tiếp entity quan hệ hai chiều ra Controller khiến Jackson (hoặc `toString()` do Lombok `@Data` sinh ra) đi vòng `Order → items → order → ...`; còn gọi `customer.getOrders().add(order)` trên `@OneToMany` có 200.000 đơn ép Hibernate tải cả 200.000 dòng lên heap.
- **Cách phát hiện:** `StackOverflowError` ngay lúc test API/log; hoặc log SQL hiện `SELECT * FROM orders WHERE customer_id = ?` không có `LIMIT` ngay trước câu `INSERT`.
- **Cách sửa:** Luôn trả DTO/record ra API, cấm dùng `@Data`/`@ToString` mặc định trên `@Entity`, và **không ánh xạ `@OneToMany`** cho các quan hệ phía "nhiều" không có trần kích thước (chỉ giữ `Order.customerId` rồi query phân trang).

:::pitfall `CascadeType.ALL` không phải "đặt cho tiện"
Đặt `CascadeType.ALL` lên một quan hệ là lời khẳng định với Hibernate rằng hai entity sống chết cùng nhau. Đặt nó lên `@ManyToOne Product` hay `@ManyToMany Category` đồng nghĩa bạn trao quyền xoá luôn sản phẩm hoặc danh mục mỗi khi một đơn hàng bị gỡ.
:::

## 6. Trade-off và khi nào không dùng

**So sánh mức độ ánh xạ quan hệ theo bài toán:**

| Tình huống | Không ánh xạ (chỉ giữ ID) | Ánh xạ vừa đủ (mục tiêu) | Ánh xạ quá đà (dễ nổ bug) |
|---|---|---|---|
| **Cha–con cùng aggregate** (`Order` – `OrderItem`) | Tự quản lý save/delete con thủ công | `@OneToMany(mappedBy)` + `@ManyToOne(LAZY)` + `ALL` + `orphanRemoval` | Lộ `getItems()` cho sửa trực tiếp, thêm `setItems()` |
| **Tham chiếu entity dùng chung** (`OrderItem` – `Product`) | Giữ `productId` nếu ít join | `@ManyToOne(LAZY)` **một chiều**, không cascade | Hai chiều + `cascade = ALL`, `EAGER` |
| **Tham chiếu liên aggregate / DDD** (`Order` – `Customer`) | **Chỉ giữ `customerId`** (tối ưu ranh giới) | `@ManyToOne(LAZY)` một chiều nếu cần join JPQL | Ánh xạ `Customer.orders` tải hàng trăm nghìn đơn |
| **Nhiều–nhiều** (`Product` – `Category`) | — | `@ManyToMany` với `Set` (hoặc entity trung gian `@MapsId` nếu có cột phụ) | Dùng `List` (bag) + `cascade = ALL` |

**Khi nào KHÔNG nên ánh xạ quan hệ entity:**
- **Hai entity thuộc hai aggregate khác nhau (DDD):** giữ `Long customerId` giúp ranh giới rõ ràng, không vô tình sửa khách hàng khi lưu đơn và tránh kéo tải dây chuyền (xem [DDD Aggregates](ddd-aggregates-domain-events)).
- **Collection không có giới hạn kích thước** (`Customer.orders`, `Category.products`): luôn truy vấn có phân trang thay vì đặt `@OneToMany`.
- **Màn hình đọc tổng hợp nhiều bảng:** viết truy vấn trả DTO trực tiếp (xem [Truy vấn với Spring Data JPA](spring-data-jpa-queries)) thay vì duyệt đồ thị entity.

Cây quyết định nhanh khi thiết kế quan hệ giữa hai bảng:

```text
Khoá ngoại nằm ở bảng nào? -> Field ở entity đó là owning side (@JoinColumn)
Con có sống độc lập khi xoá cha?
  ├─ Không (cùng aggregate) -> cascade ALL + orphanRemoval ở cha, addX/removeX
  └─ Có (dùng chung)        -> TUYỆT ĐỐI không cascade; @ManyToOne(LAZY)
Có cần đi ngược từ cha sang con?
  ├─ Không, hoặc con có thể > vài trăm -> chỉ giữ 1 chiều (hoặc chỉ giữ ID)
  └─ Có và số con nhỏ                  -> mappedBy ở phía nghịch
Quan hệ N-N cần thêm cột ở bảng nối?
  ├─ Không -> @ManyToMany dùng Set (không REMOVE)
  └─ Có    -> Entity trung gian + @EmbeddedId + @MapsId
```

## 7. Checklist khi Review PR

- **Mọi `@ManyToOne` và `@OneToOne` đã ghi rõ `fetch = FetchType.LAZY` chưa?** Mặc định JPA là `EAGER`.
- **Có `cascade = ALL` hoặc `REMOVE` nào đặt trên `@ManyToOne` / `@ManyToMany` không?** Yêu cầu gỡ ngay nếu trỏ tới entity dùng chung.
- **Quan hệ hai chiều có method tiện ích (`addX`/`removeX`) đồng bộ cả hai phía và trả `unmodifiableList` không?** Đảm bảo không có setter thay thế cả collection khi bật `orphanRemoval`.
- **`@ManyToMany` có đang dùng `List` thay vì `Set` không?** Đổi sang `Set` để tránh xoá sạch rồi chèn lại cả bảng nối.
- **Có ánh xạ `@OneToOne(mappedBy = ...)` hoặc `@OneToMany` trên tập dữ liệu không giới hạn không?** Đề xuất đổi sang `@MapsId` một chiều hoặc bỏ collection để query phân trang.
- **Entity có dính `@Data` của Lombok hay bị trả thẳng ra Controller không?** Yêu cầu dùng DTO và viết `toString()` an toàn.

## 8. Góc phỏng vấn

:::interview "Owning side và `mappedBy` trong quan hệ hai chiều là gì? Vì sao thêm item vào `order.getItems()` rồi lưu mà cột `order_id` vẫn NULL?"
Trong quan hệ hai chiều, cùng một khoá ngoại được biểu diễn ở hai field nên dễ mâu thuẫn. JPA quy định chỉ **owning side** (field gắn `@JoinColumn` — với `@OneToMany`/`@ManyToOne` luôn là phía `@ManyToOne`) quyết định giá trị ghi xuống database; phía có `mappedBy` chỉ để đọc.

Khi bạn chỉ gọi `order.getItems().add(item)`, cascade `PERSIST` vẫn kích hoạt lưu `item`, nhưng Hibernate đọc `item.order` để điền `order_id` — mà field đó đang `null`. Cách sửa đúng là đặt helper method `addItem()` trên `Order` để cập nhật cả hai phía và trả `Collections.unmodifiableList(items)` ra ngoài.

**Follow-up hay gặp:**
- *"Trong `@ManyToMany`, phía nào là owning side?"* → Bạn được tự chọn một phía để gắn `@JoinTable` làm owning side; phía còn lại gắn `mappedBy` và không ghi vào bảng nối. Thường chọn phía thao tác nghiệp vụ chính (như `Product` gắn danh mục).
- *"Vì sao nên trả `Collections.unmodifiableList(items)` thay vì `List` gốc?"* → Để ép mọi caller phải đi qua `addItem()`/`removeItem()` (đảm bảo đồng bộ hai phía và bất biến của aggregate), đồng thời tránh ai đó sửa list làm vỡ logic nghiệp vụ hoặc thay collection làm lỗi `orphanRemoval`.

**Bị trừ điểm:** trả lời "phải gọi `save()` riêng cho từng `OrderItem`", hoặc "đổi sang `FetchType.EAGER` là hết".
:::

:::interview "`CascadeType.REMOVE` khác `orphanRemoval = true` thế nào? Khi nào tuyệt đối không dùng cascade?"
- **`CascadeType.REMOVE`** chỉ xoá các entity con khi bạn gọi xoá entity cha (`em.remove(order)`).
- **`orphanRemoval = true`** làm cả việc đó và xoá thêm entity con khi nó bị gỡ khỏi collection (`items.remove(item)`) hoặc bị thay thế trong `@OneToOne`. Với aggregate cha–con thực thụ (như đơn và dòng đơn), dùng cả `cascade = ALL` và `orphanRemoval = true`.
- **Tuyệt đối không dùng cascade** trên quan hệ trỏ tới dữ liệu dùng chung (`@ManyToOne` từ `OrderItem` tới `Product`/`Customer`, hoặc `REMOVE` trên `@ManyToMany` tới `Category`), vì xoá một đơn hàng sẽ kéo theo xoá sản phẩm hoặc gây lỗi khoá ngoại, còn `MERGE` có thể ghi đè dữ liệu khách hàng bằng bản cũ.

**Follow-up hay gặp:**
- *"Vì sao `@ManyToMany` với `List` sinh nhiều SQL thừa?"* → `List` không có cột thứ tự (bag) nên Hibernate không định danh được dòng nào trong bảng nối cần xoá; nó phải chạy 1 câu `DELETE` xoá toàn bộ liên kết của entity đó rồi `INSERT` lại các phần tử còn lại. Đổi sang `Set` sẽ chỉ sinh đúng 1 câu `DELETE`.
- *"Xoá một đơn có 10.000 dòng bằng `cascade = REMOVE` có vấn đề gì?"* → Hibernate phải nạp toàn bộ 10.000 `OrderItem` lên bộ nhớ rồi chạy 10.000 câu `DELETE` riêng lẻ; với dữ liệu lớn nên dùng `@Modifying @Query("delete ...")` xoá bảng con trước rồi bảng cha sau theo từng lô (hoặc `ON DELETE CASCADE` ở DB).

**Bị trừ điểm:** nói `REMOVE` và `orphanRemoval` giống hệt nhau, hoặc bảo "luôn đặt `CascadeType.ALL` cho đỡ quên".
:::

## Key takeaways

- Owning side là phía gắn `@JoinColumn` (luôn là `@ManyToOne`); Hibernate chỉ đọc phía này để ghi khoá ngoại, còn phía `mappedBy` chỉ để đọc.
- Đồng bộ quan hệ hai chiều bằng `addX`/`removeX` trên entity cha, trả `unmodifiableList` và không viết setter thay cả collection khi bật `orphanRemoval`.
- Chỉ dùng `cascade` và `orphanRemoval` từ cha xuống con cùng vòng đời; tuyệt đối không cascade trên `@ManyToOne` hoặc `REMOVE` trên `@ManyToMany`.
- Luôn đặt `fetch = FetchType.LAZY` cho mọi `@ManyToOne`; dùng `@MapsId` một chiều cho `@OneToOne` để tránh truy vấn phụ ở chiều `mappedBy`.
- Dùng `Set` cho `@ManyToMany` để tránh xoá-rồi-chèn-lại cả bảng nối, và chuyển sang entity trung gian với `@EmbeddedId` khi bảng nối có thêm cột.
- Không ánh xạ `@OneToMany` cho tập con không giới hạn và chỉ giữ ID khi tham chiếu sang aggregate khác.
