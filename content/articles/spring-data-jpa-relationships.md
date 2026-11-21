---
id: art-spring-data-jpa-relationships
slug: spring-data-jpa-relationships
title: "Quan hệ entity trong JPA: @ManyToOne, @OneToMany, owning side, cascade và orphanRemoval"
summary: "Ánh xạ quan hệ giữa entity cho đúng: phía sở hữu khoá ngoại, mappedBy, giữ hai phía đồng bộ, cascade và orphanRemoval, @ManyToMany và @OneToOne, kèm các bẫy làm mất dữ liệu hoặc sinh SQL thừa."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 23
tags: [jpa, hibernate, entity-relationship, cascade, orphan-removal, mappedby]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-35, q-spring-36]
relatedArticles: [spring-data-jpa-basics, spring-data-jpa-performance, spring-data-jpa-queries, ddd-aggregates-domain-events]
---

Thêm một dòng sản phẩm vào đơn hàng, gọi `save()`, không có lỗi gì, nhưng trong database cột `order_id` vẫn `NULL`. Xoá một dòng đơn hàng, và sản phẩm tương ứng biến mất khỏi danh mục. Đó là hai sự cố có thật ở rất nhiều dự án dùng JPA, và cả hai đều đến từ việc ánh xạ quan hệ sai. Bài này giải thích cách JPA hiểu quan hệ giữa entity để bạn ánh xạ đúng ngay từ đầu.

## 1. Tổng quan: quan hệ entity trong JPA là gì và tại sao cần

Mục này trả lời: quan hệ giữa các bảng được thể hiện trong code Java thế nào, vì sao dễ sai, và khi nào không nên ánh xạ quan hệ.

### 1.1 Vấn đề cần giải quyết

Database của **ShopNow** có các bảng liên kết bằng khoá ngoại: một đơn hàng (`orders`) có nhiều dòng (`order_items`), mỗi đơn thuộc một khách (`customers`), mỗi sản phẩm thuộc nhiều danh mục (`product_categories`). Trong code Java, đội muốn viết `order.getItems()` thay vì tự viết câu `JOIN`.

Sau khi ánh xạ "theo cảm tính", đội gặp ba lỗi trong một tuần:

- Code thêm `OrderItem` vào `order.getItems()` rồi lưu, nhưng cột `order_id` của dòng mới là `NULL`. Đơn hàng mất dòng sản phẩm.
- Một lập trình viên thêm `cascade = CascadeType.ALL` lên quan hệ từ `OrderItem` tới `Product` "cho tiện". Khi khách xoá một dòng khỏi giỏ, Hibernate xoá luôn sản phẩm khỏi danh mục (hoặc ném lỗi khoá ngoại nếu sản phẩm còn ở đơn khác).
- Bỏ một danh mục khỏi sản phẩm sinh ra 1 câu `DELETE` xoá toàn bộ liên kết danh mục của sản phẩm đó, rồi 9 câu `INSERT` thêm lại 9 liên kết còn lại.

### 1.2 Quan hệ entity trong JPA là gì

**Quan hệ entity** (entity relationship) là cách JPA biểu diễn khoá ngoại giữa các bảng bằng field tham chiếu giữa các object Java. Thay vì field `Long customerId`, entity `Order` có field `Customer customer`; thay vì tự truy vấn bảng `order_items`, `Order` có `List<OrderItem> items`. Hibernate dịch qua lại giữa hai thế giới khi đọc và ghi.

Có bốn loại annotation: `@ManyToOne`, `@OneToMany`, `@OneToOne`, `@ManyToMany`. Quan hệ có thể **một chiều** (chỉ một entity tham chiếu entity kia) hoặc **hai chiều** (cả hai tham chiếu nhau).

Hình dung sổ hộ khẩu. Trong database, thông tin "người này thuộc hộ nào" chỉ được ghi ở **một chỗ**: dòng của từng người có số hộ khẩu (khoá ngoại). Danh sách thành viên in ở trang đầu cuốn sổ chỉ là bản tóm tắt suy ra từ đó. Nếu bạn viết thêm tên vào danh sách tóm tắt mà không ghi số hộ khẩu vào dòng của người đó, về mặt pháp lý người đó vẫn chưa thuộc hộ. JPA hoạt động giống vậy: chỉ phía giữ khoá ngoại mới quyết định dữ liệu được ghi.

```text
  Java (object)                         Database (bảng)
  Order ──items──> [OrderItem, ...]     orders(id, customer_id, ...)
    │                   │                 ▲
    └─customer─> Customer                 │ khoá ngoại
                        └─order─> Order   order_items(id, order_id, product_id, qty)
```

### 1.3 Dùng để làm gì

- **Aggregate cha con**: đơn hàng và các dòng đơn, giỏ hàng và sản phẩm trong giỏ, lưu và xoá cùng nhau.
- **Tham chiếu tới dữ liệu dùng chung**: dòng đơn trỏ tới sản phẩm, đơn trỏ tới khách; vòng đời độc lập.
- **Quan hệ nhiều nhiều**: sản phẩm và danh mục, người dùng và vai trò.
- **Tách dữ liệu ít dùng sang bảng phụ**: đơn hàng và thông tin thanh toán chi tiết (một một).

### 1.4 Vì sao ánh xạ quan hệ (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Chỉ giữ id (`Long customerId`) | Đơn giản, không có bất ngờ khi tải dữ liệu | Phải tự truy vấn khi cần dữ liệu liên quan | Tham chiếu sang aggregate hoặc service khác |
| `@ManyToOne` một chiều | Đơn giản, khoá ngoại rõ ràng | Không đi ngược được từ cha sang con | Dòng đơn trỏ tới sản phẩm |
| **`@OneToMany` + `@ManyToOne` hai chiều** | Đi được hai chiều, cascade được từ cha | Phải giữ hai phía đồng bộ | Aggregate cha con (đơn và dòng đơn) |
| `@ManyToMany` | Không cần entity trung gian | Không thêm được cột vào bảng nối, SQL thừa với `List` | Liên kết thuần, không có thuộc tính |

**Khi nào không nên ánh xạ quan hệ:**

- Hai entity thuộc **hai aggregate khác nhau** (ví dụ `Order` và `Customer` theo DDD): giữ `customerId` để tránh vô tình sửa cả khách hàng khi lưu đơn, và để tránh tải dây chuyền.
- Quan hệ có **rất nhiều phần tử** (một khách có 200.000 đơn): đừng ánh xạ `Customer.orders`; truy vấn có phân trang khi cần.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Data JPA cơ bản](spring-data-jpa-basics) (persistence context, dirty checking, `save()`).

- **Mục 2**: thuật ngữ: owning side, inverse side, `mappedBy`, cascade, orphan.
- **Mục 3**: Hibernate quyết định câu SQL dựa vào đâu; cascade và orphanRemoval lan truyền ra sao.
- **Mục 4**: ánh xạ đơn hàng, dòng đơn, sản phẩm, danh mục, thanh toán cho đúng.
- **Mục 5–6**: các bẫy và cách chọn kiểu ánh xạ.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn nhìn một entity là biết khoá ngoại được ghi từ phía nào, xoá con có làm mất dữ liệu ngoài ý muốn không, và câu SQL nào sẽ được sinh ra.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Owning side** (phía sở hữu) | Phía của quan hệ mà Hibernate đọc để ghi khoá ngoại | `OrderItem.order` có `@JoinColumn` |
| **Inverse side** (phía nghịch) | Phía chỉ để đọc, khai báo bằng `mappedBy`; thay đổi ở đây không ghi khoá ngoại | `Order.items` với `mappedBy = "order"` |
| **`@JoinColumn`** | Chỉ định cột khoá ngoại | `@JoinColumn(name = "order_id")` |
| **`mappedBy`** | Báo "quan hệ này do field kia quản lý" | `@OneToMany(mappedBy = "order")` |
| **Cascade** | Lan truyền thao tác (persist, merge, remove...) từ entity này sang entity liên quan | Lưu `Order` thì lưu luôn các `OrderItem` mới |
| **Orphan** (con mồ côi) | Entity con bị tách khỏi collection của cha | Bỏ một dòng khỏi `order.items` |
| **`orphanRemoval`** | Tự xoá con mồ côi khỏi database | `orphanRemoval = true` |
| **Bảng nối** (join table) | Bảng trung gian của quan hệ nhiều nhiều | `product_categories(product_id, category_id)` |
| **Fetch type** | Tải dữ liệu liên quan ngay (`EAGER`) hay khi dùng tới (`LAZY`) | `@ManyToOne(fetch = LAZY)` |
| **Bag** | Collection kiểu `List` không có cột thứ tự; Hibernate không phân biệt được từng phần tử trong bảng nối | `List<Category>` trong `@ManyToMany` |

**Mô hình tư duy:** với mỗi quan hệ, hỏi ba câu. (1) **Khoá ngoại nằm ở bảng nào?** Field tương ứng ở entity đó là owning side. (2) **Vòng đời có gắn với nhau không?** Có (dòng đơn sống chết theo đơn) thì cascade và orphanRemoval từ cha; không (sản phẩm tồn tại độc lập) thì tuyệt đối không cascade. (3) **Có cần đi theo chiều ngược lại không?** Không cần thì đừng ánh xạ chiều ngược.

## 3. Cơ chế hoạt động

Mục này giải thích Hibernate dựa vào đâu để sinh câu `INSERT`, `UPDATE`, `DELETE` khi bạn thay đổi quan hệ, và vì sao ba lỗi ở mục 1.1 xảy ra.

### 3.1 Hibernate chỉ nhìn owning side khi ghi khoá ngoại

Trong quan hệ hai chiều, cùng một khoá ngoại `order_items.order_id` được biểu diễn ở **hai** chỗ trong Java: `OrderItem.order` và `Order.items`. Hai chỗ này có thể mâu thuẫn nhau (ví dụ item nằm trong list của đơn A nhưng field `order` trỏ tới đơn B). Để không phải đoán, JPA quy định: **chỉ owning side được dùng để ghi**.

Sơ đồ dưới đây cho thấy chuyện gì xảy ra khi code chỉ thêm item vào list (phía nghịch) mà không gán `item.order`.

```flow
title: Thêm OrderItem chỉ ở phía nghịch
actors: Code, PersistenceContext, Hibernate, Database
Code -> PersistenceContext: order.getItems().add(item) | Chỉ sửa Order.items (mappedBy, phía nghịch)
Code -> PersistenceContext: commit
PersistenceContext -> Hibernate: flush: cascade PERSIST tới item mới
Hibernate -> Hibernate: đọc item.order để lấy order_id | item.order đang null
Hibernate -> Database: INSERT order_items(order_id = NULL, ...)
note Database: dòng đơn không thuộc đơn nào
```

Các bước:

1. Code thêm `item` vào `order.items`. Nhờ cascade `PERSIST` trên `items`, Hibernate biết phải lưu `item`.
2. Khi flush, Hibernate dựng câu `INSERT` cho `order_items` từ các field của **chính `OrderItem`**. Cột `order_id` lấy từ `item.order`.
3. `item.order` là `null` nên cột `order_id` là `NULL` (hoặc lỗi nếu cột `NOT NULL`, đây là trường hợp may mắn).

Ngược lại, nếu bạn chỉ gán `item.setOrder(order)` mà không thêm vào list, database vẫn đúng, nhưng trong cùng persistence context, `order.getItems()` không chứa item mới cho tới khi tải lại. Vì vậy quy tắc là **luôn cập nhật cả hai phía**, thường qua method tiện ích ở phía cha.

### 3.2 Cascade lan truyền thao tác theo mũi tên

**Cascade** áp dụng khi thao tác trên entity "nguồn" được lặp lại trên entity "đích" theo hướng của field có khai báo cascade.

| CascadeType | Khi gọi trên entity nguồn | Thì cũng làm với entity đích |
|---|---|---|
| `PERSIST` | `persist()` (hoặc flush entity mới có cascade) | `persist()` |
| `MERGE` | `merge()` (Spring Data `save()` với entity đã có id) | `merge()` |
| `REMOVE` | `remove()` | `remove()` |
| `REFRESH`, `DETACH` | `refresh()`, `detach()` | tương ứng |
| `ALL` | Tất cả các thao tác trên | |

Hệ quả: cascade đi theo **chiều của field**. Đặt cascade trên `Order.items` nghĩa là "thao tác trên đơn thì làm luôn trên dòng đơn": đúng, vì dòng đơn thuộc về đơn. Đặt cascade `REMOVE` trên `OrderItem.product` nghĩa là "xoá dòng đơn thì xoá luôn sản phẩm": sai hoàn toàn, vì sản phẩm dùng chung cho mọi đơn. Đây là lỗi thứ hai ở mục 1.1.

### 3.3 orphanRemoval khác cascade REMOVE thế nào

Hai tuỳ chọn này hay bị nhầm:

- **`CascadeType.REMOVE`**: khi **xoá cha** bằng `remove()`, xoá luôn các con. Bỏ con khỏi collection thì **không** xoá con.
- **`orphanRemoval = true`**: ngoài việc xoá con khi xoá cha, còn xoá con khi nó **bị tách khỏi collection** (`items.remove(item)`) hoặc khi field `@OneToOne` được gán sang giá trị khác hay `null`.

```text
                              cascade=REMOVE     orphanRemoval=true
 em.remove(order)             xoá mọi item       xoá mọi item
 order.getItems().remove(it)  không làm gì(*)    DELETE item đó
 (*) item vẫn còn trong DB, vẫn trỏ tới đơn nếu không đổi item.order
```

Hệ quả: với aggregate thật sự (dòng đơn không thể tồn tại nếu không có đơn), dùng cả hai: `cascade = ALL, orphanRemoval = true`. Khi đó, thao tác trên collection trong Java phản ánh đúng dữ liệu trong database.

### 3.4 Vì sao `@ManyToMany` với `List` sinh nhiều SQL thừa

Bảng nối `product_categories(product_id, category_id)` không có khoá riêng cho từng dòng. Khi collection là `List` không có cột thứ tự (Hibernate gọi là **bag**), Hibernate không biết dòng nào trong bảng ứng với phần tử nào đã bị bỏ, nên chọn cách an toàn: xoá hết liên kết của sản phẩm đó rồi chèn lại toàn bộ phần tử còn lại.

```text
product.getCategories().remove(sale)   // List, 10 danh mục
  -> DELETE FROM product_categories WHERE product_id = 42
  -> INSERT ... (42, c1)  ...  INSERT ... (42, c9)       // 1 + 9 câu

Với Set<Category>:
  -> DELETE FROM product_categories WHERE product_id = 42 AND category_id = 7
```

Hệ quả: dùng `Set` cho `@ManyToMany`, kèm `equals`/`hashCode` ổn định (xem [Spring Data JPA cơ bản](spring-data-jpa-basics), mục bẫy `equals`/`hashCode`). Khi bảng nối cần thêm cột (thứ tự hiển thị, ngày gắn), chuyển sang một entity trung gian với hai `@ManyToOne`.

### 3.5 Giá trị mặc định của fetch type

| Annotation | Fetch mặc định | Ghi chú |
|---|---|---|
| `@ManyToOne` | `EAGER` | Nên đổi thành `LAZY` |
| `@OneToOne` | `EAGER` | Phía nghịch khó lazy, xem mục 4.5 |
| `@OneToMany` | `LAZY` | Giữ nguyên |
| `@ManyToMany` | `LAZY` | Giữ nguyên |

Mặc định `EAGER` của `@ManyToOne` là nguồn gốc của nhiều câu truy vấn ngầm. Chi tiết về N+1 và cách tải dữ liệu hiệu quả nằm ở [Hiệu năng Spring Data JPA](spring-data-jpa-performance); bài này chỉ nhấn mạnh: khai báo `fetch = FetchType.LAZY` cho mọi `@ManyToOne` như một thói quen.

## 4. Sử dụng trong thực tế

Mục này ánh xạ các entity của ShopNow theo từng loại quan hệ, mỗi loại có cách viết đúng và lỗi hay gặp.

### 4.1 Aggregate đơn hàng: `@OneToMany` và `@ManyToOne` hai chiều

Đoạn code dưới đây ánh xạ `Order` và `OrderItem`. Để ý ba điểm: `mappedBy` ở phía cha, `@JoinColumn` ở phía con, và hai method `addItem`/`removeItem` giữ hai phía đồng bộ.

```java
@Entity
@Table(name = "orders")
public class Order {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderItem> items = new ArrayList<>();

    public void addItem(Product product, int quantity) {
        OrderItem item = new OrderItem(this, product, quantity);
        items.add(item);                 // phía nghịch: để Java nhìn thấy
    }

    public void removeItem(OrderItem item) {
        items.remove(item);              // orphanRemoval -> DELETE khi flush
        item.detachFromOrder();          // gỡ phía sở hữu
    }

    public List<OrderItem> getItems() { return Collections.unmodifiableList(items); }
}
```

`getItems()` trả về danh sách chỉ đọc để không ai thêm item mà quên gán `order`. Mọi thay đổi phải đi qua `addItem`/`removeItem`, đúng tinh thần aggregate: cha kiểm soát các con.

Phía con giữ khoá ngoại. Để ý `fetch = LAZY` và việc constructor nhận luôn `Order` để `order` không bao giờ là `null`.

```java
@Entity
@Table(name = "order_items")
public class OrderItem {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)     // owning side
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "product_id", nullable = false)   // KHÔNG cascade
    private Product product;

    private int quantity;

    protected OrderItem() {}                             // JPA cần constructor rỗng
    OrderItem(Order order, Product product, int quantity) {
        this.order = order; this.product = product; this.quantity = quantity;
    }
    void detachFromOrder() { this.order = null; }
}
```

Kết quả: `order.addItem(product, 2)` rồi commit sinh đúng một `INSERT INTO order_items (order_id, product_id, quantity, ...)` với `order_id` đúng. Quan hệ tới `Product` không có cascade, nên không có thao tác nào trên dòng đơn chạm tới sản phẩm.

### 4.2 Tham chiếu sản phẩm mà không cần tải nó

Khi tạo đơn từ request chỉ có `productId`, bạn không cần tải toàn bộ sản phẩm chỉ để gán quan hệ. `getReferenceById` trả về một proxy chỉ có id, đủ để Hibernate ghi khoá ngoại.

```java
@Transactional
public Long placeOrder(PlaceOrderRequest req) {
    Order order = new Order(req.customerId());
    for (var line : req.lines()) {
        Product product = productRepository.getReferenceById(line.productId()); // không SELECT
        order.addItem(product, line.quantity());
    }
    return orderRepository.save(order).getId();   // cascade PERSIST lưu các item
}
```

Lưu ý: nếu `productId` không tồn tại, lỗi chỉ xuất hiện khi flush (vi phạm khoá ngoại) hoặc khi truy cập field của proxy (`EntityNotFoundException`). Khi cần kiểm tra giá hay tồn kho của sản phẩm, bạn vẫn phải tải nó thật.

### 4.3 `@ManyToMany` với `Set` cho sản phẩm và danh mục

Đoạn code dưới đây ánh xạ quan hệ nhiều nhiều, phía `Product` là owning side (có `@JoinTable`). Để ý collection là `Set` và **không** có cascade `REMOVE`.

```java
@Entity
public class Product {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToMany
    @JoinTable(name = "product_categories",
            joinColumns = @JoinColumn(name = "product_id"),
            inverseJoinColumns = @JoinColumn(name = "category_id"))
    private Set<Category> categories = new HashSet<>();

    public void addCategory(Category c)    { categories.add(c);    c.getProducts().add(this); }
    public void removeCategory(Category c) { categories.remove(c); c.getProducts().remove(this); }
}

@Entity
public class Category {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;

    @ManyToMany(mappedBy = "categories")
    private Set<Product> products = new HashSet<>();
    Set<Product> getProducts() { return products; }
}
```

`removeCategory` giờ chỉ sinh một câu `DELETE` cho đúng một dòng trong bảng nối. Nếu danh mục có hàng chục nghìn sản phẩm, cân nhắc **bỏ** `Category.products` (chỉ để một chiều) vì thêm một phần tử vào `Set` có thể buộc Hibernate tải toàn bộ collection lên để kiểm tra trùng.

### 4.4 Bảng nối có thêm cột: chuyển sang entity trung gian

ShopNow muốn lưu thứ tự hiển thị của sản phẩm trong từng danh mục. `@ManyToMany` không thêm được cột, nên tạo entity `ProductCategory` với khoá ghép.

```java
@Entity
@Table(name = "product_categories")
public class ProductCategory {
    @EmbeddedId
    private ProductCategoryId id;

    @ManyToOne(fetch = FetchType.LAZY) @MapsId("productId")
    private Product product;

    @ManyToOne(fetch = FetchType.LAZY) @MapsId("categoryId")
    private Category category;

    private int displayOrder;
}

@Embeddable
public record ProductCategoryId(Long productId, Long categoryId) implements Serializable {}
```

`@MapsId` báo rằng khoá ghép lấy giá trị từ hai quan hệ, không cần cột riêng. Khi đó `Product` có `@OneToMany(mappedBy = "product", cascade = ALL, orphanRemoval = true) Set<ProductCategory>`, và mọi thay đổi trên liên kết trở thành thao tác trên một entity bình thường. Record dùng được cho `@EmbeddedId` từ Hibernate 6.2.

### 4.5 `@OneToOne` dùng chung khoá chính

Thông tin thanh toán chi tiết (`PaymentDetail`) chỉ cần khi xem một đơn, nên tách bảng riêng. Cách hiệu quả nhất là để `PaymentDetail` dùng chung khoá chính với `Order` bằng `@MapsId`.

```java
@Entity
public class PaymentDetail {
    @Id
    private Long id;                      // = order.id

    @OneToOne(fetch = FetchType.LAZY) @MapsId
    @JoinColumn(name = "order_id")
    private Order order;

    private String gatewayTransactionId;
    private String cardLast4;
}
```

Tránh ánh xạ chiều ngược `Order.paymentDetail` với `mappedBy`: ở phía nghịch của `@OneToOne`, Hibernate không biết có bản ghi hay không nếu không truy vấn (vì phải quyết định trả `null` hay proxy), nên mỗi lần tải `Order` sẽ kèm thêm một câu truy vấn dù khai báo `LAZY` (trừ khi bật bytecode enhancement). Khi cần chi tiết thanh toán, gọi `paymentDetailRepository.findById(orderId)`: vì dùng chung khoá, không cần cột khoá ngoại nào khác.

### 4.6 Xoá đơn hàng có nhiều dòng một cách hiệu quả

`orderRepository.delete(order)` với `cascade = ALL` tải mọi item lên rồi xoá **từng dòng một**. Với vài chục dòng thì ổn; với job dọn hàng triệu đơn cũ thì quá chậm. Đoạn code dưới đây xoá theo lô bằng truy vấn trực tiếp.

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

Gọi `deleteByOrderIds` trước, `deleteByIds` sau, trong cùng transaction, theo lô 1.000 id. Truy vấn trực tiếp bỏ qua cascade và persistence context, nên `clearAutomatically` dọn persistence context để không còn entity cũ. Một lựa chọn khác là khai báo `ON DELETE CASCADE` ở khoá ngoại trong database; khi đó hãy ghi rõ trong code để người đọc biết việc xoá con do database làm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây làm mất dữ liệu hoặc sinh ra lượng SQL lớn bất ngờ; chúng đều đến từ việc hiểu sai owning side và cascade.

### 5.1 Chỉ cập nhật phía nghịch

- **Triệu chứng:** dòng mới có khoá ngoại `NULL`, hoặc lỗi `null value in column "order_id" violates not-null constraint`.
- **Nguyên nhân:** chỉ gọi `order.getItems().add(item)`, không gán `item.setOrder(order)`. Hibernate chỉ đọc owning side.
- **Cách phát hiện:** bật log SQL trong test (`spring.jpa.show-sql` hoặc nhóm log `sql`), xem giá trị cột khoá ngoại trong câu `INSERT`; test repository với database thật.
- **Cách sửa:** gom thay đổi vào method tiện ích (`addItem`) cập nhật cả hai phía; trả collection chỉ đọc ra ngoài.

### 5.2 Cascade sang entity dùng chung

- **Triệu chứng:** xoá dòng đơn làm mất sản phẩm, hoặc lỗi `violates foreign key constraint` khi xoá; sửa đơn hàng vô tình ghi đè dữ liệu khách hàng (cascade `MERGE`).
- **Nguyên nhân:** `cascade = ALL` hoặc `REMOVE`/`MERGE` trên `@ManyToOne` hay `@ManyToMany` trỏ tới entity có vòng đời độc lập.
- **Cách phát hiện:** tìm `cascade` trên mọi `@ManyToOne` và `@ManyToMany` khi review; với mỗi chỗ hỏi "xoá entity này có được phép xoá entity kia không?".
- **Cách sửa:** chỉ đặt cascade từ cha xuống con trong cùng aggregate. Quan hệ tới dữ liệu dùng chung không có cascade.

:::pitfall `CascadeType.ALL` không phải "cho tiện"
Cascade nói rằng hai entity có chung vòng đời. Đặt nó lên `@ManyToOne` tới sản phẩm, khách hàng hay danh mục là tuyên bố "xoá đơn thì xoá luôn sản phẩm". Hibernate sẽ làm đúng như vậy.
:::

### 5.3 Gán collection mới khi có orphanRemoval

- **Triệu chứng:** lỗi `A collection with cascade="all-delete-orphan" was no longer referenced by the owning entity instance`.
- **Nguyên nhân:** code gọi `order.setItems(newList)` thay thế cả object collection. Hibernate đang theo dõi collection cũ để tìm con mồ côi, giờ mất dấu nó.
- **Cách phát hiện:** lỗi xuất hiện khi flush, stack trace chỉ tới chỗ gán lại collection.
- **Cách sửa:** không có setter cho collection; sửa nội dung bằng `items.clear()` rồi `items.addAll(...)`, hoặc tốt hơn là thêm, bớt từng phần tử qua method của cha.

### 5.4 JSON lặp vô hạn và `toString()` tràn stack

- **Triệu chứng:** API trả `StackOverflowError` hoặc JSON lồng nhau hàng nghìn cấp; log treo khi in entity.
- **Nguyên nhân:** trả entity hai chiều trực tiếp ra JSON (`Order` → `items` → `order` → ...), hoặc dùng Lombok `@Data`/`@ToString` sinh `toString()` duyệt cả hai chiều.
- **Cách phát hiện:** lỗi xuất hiện ngay khi gọi API hoặc khi log entity.
- **Cách sửa:** trả DTO thay vì entity; không dùng `@Data` trên entity, tự viết `toString()` chỉ gồm field đơn giản.

### 5.5 Collection quá lớn bị tải toàn bộ

- **Triệu chứng:** thêm một đơn mới cho khách VIP mất vài giây, bộ nhớ tăng vọt.
- **Nguyên nhân:** ánh xạ `Customer.orders` hai chiều; `customer.getOrders().add(order)` khiến Hibernate tải toàn bộ 200.000 đơn của khách lên.
- **Cách phát hiện:** log SQL thấy câu `SELECT ... FROM orders WHERE customer_id = ?` không giới hạn ngay trước câu `INSERT`.
- **Cách sửa:** bỏ chiều `@OneToMany` khi phía "nhiều" không có giới hạn; chỉ giữ `Order.customer` (hoặc `customerId`) và truy vấn có phân trang khi cần danh sách đơn.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tổng hợp cách chọn kiểu ánh xạ cho từng tình huống.

| Tình huống | Cách ánh xạ | Cascade | Ghi chú |
|---|---|---|---|
| Cha con cùng vòng đời, số con có giới hạn | `@OneToMany(mappedBy)` + `@ManyToOne` | `ALL` + `orphanRemoval` từ cha | Method tiện ích cập nhật hai phía |
| Con trỏ tới dữ liệu dùng chung | `@ManyToOne(LAZY)` một chiều | Không | Sản phẩm, khách hàng, danh mục |
| Tham chiếu sang aggregate khác | Chỉ giữ id | Không | Tránh tải dây chuyền, ranh giới rõ |
| Nhiều nhiều thuần | `@ManyToMany` với `Set` | Không có `REMOVE` | Bỏ chiều ngược nếu collection lớn |
| Nhiều nhiều có thuộc tính | Entity trung gian + 2 `@ManyToOne` | Từ phía cha phù hợp | Khoá ghép với `@MapsId` |
| Một một, dữ liệu phụ | `@OneToOne` + `@MapsId` một chiều | Tuỳ | Tránh phía nghịch của `@OneToOne` |
| Phía "nhiều" không giới hạn | Không ánh xạ collection | Không | Truy vấn có phân trang |

**Cây quyết định nhanh:**

```text
Khoá ngoại nằm ở bảng nào? -> field ở entity đó là owning side (@JoinColumn)
Con có tồn tại được khi không có cha?
  ├─ Không -> cascade ALL + orphanRemoval từ cha, method addX/removeX
  └─ Có    -> không cascade
Có cần đi chiều ngược?
  ├─ Không, hoặc collection có thể rất lớn -> chỉ ánh xạ một chiều
  └─ Có, và số phần tử có giới hạn -> mappedBy ở phía nghịch
Bảng nối cần thêm cột? -> entity trung gian thay vì @ManyToMany
```

Ánh xạ quan hệ là công cụ cho **ghi dữ liệu trong một aggregate**. Với màn hình đọc dữ liệu phức tạp (danh sách đơn kèm tên khách, tổng tiền), truy vấn thẳng ra DTO thường đơn giản và nhanh hơn duyệt đồ thị entity; xem [Truy vấn với Spring Data JPA](spring-data-jpa-queries).

## 7. Góc phỏng vấn

Câu hỏi về quan hệ entity kiểm tra bạn có thật sự hiểu JPA hay chỉ chép annotation từ ví dụ.

:::interview "Owning side là gì? Vì sao thêm item vào `order.getItems()` rồi lưu mà `order_id` vẫn NULL?"
**Câu trả lời tốt:** Trong quan hệ hai chiều, cùng một khoá ngoại được biểu diễn ở hai field. JPA chỉ đọc **owning side**, tức field có `@JoinColumn` (ở `@OneToMany`/`@ManyToOne` thì luôn là phía `@ManyToOne`), để ghi khoá ngoại. Phía có `mappedBy` chỉ để đọc. Thêm vào list mà không gán `item.order` thì cascade vẫn lưu item nhưng `order_id` lấy từ `item.order` đang `null`. Cách sửa: method `addItem` ở phía cha cập nhật cả hai phía, và không cho bên ngoài sửa collection trực tiếp.

**Câu trả lời bị trừ điểm:** "Phải gọi `save()` cho từng item", hoặc "đổi sang EAGER".
:::

:::interview "`cascade = REMOVE` khác `orphanRemoval = true` thế nào? Khi nào không được dùng cascade?"
**Câu trả lời tốt:** Cascade REMOVE xoá con khi xoá cha. orphanRemoval làm điều đó và còn xoá con khi nó bị bỏ khỏi collection hoặc bị thay trong `@OneToOne`. Dùng cả hai cho con thuộc hẳn về cha (dòng đơn). Không bao giờ cascade từ con sang dữ liệu dùng chung (`@ManyToOne` tới sản phẩm, `@ManyToMany` tới danh mục), vì xoá một dòng đơn sẽ xoá sản phẩm hoặc gặp lỗi khoá ngoại.

**Câu trả lời bị trừ điểm:** "Hai cái như nhau", hoặc "luôn để `CascadeType.ALL` cho chắc".
:::

## Key takeaways

- Owning side là phía có `@JoinColumn`; JPA chỉ đọc phía này để ghi khoá ngoại, phía `mappedBy` chỉ để đọc.
- Luôn cập nhật cả hai phía qua method tiện ích của cha; trả collection chỉ đọc ra ngoài.
- Cascade và orphanRemoval chỉ đặt từ cha xuống con cùng vòng đời; không cascade sang sản phẩm, khách hàng, danh mục.
- Đặt `fetch = LAZY` cho mọi `@ManyToOne`; tránh phía nghịch của `@OneToOne`, dùng `@MapsId` khi tách bảng phụ.
- `@ManyToMany` nên dùng `Set`; bảng nối có thêm cột thì chuyển sang entity trung gian.
- Không ánh xạ collection có thể rất lớn; với dữ liệu thuộc aggregate khác, chỉ giữ id.
