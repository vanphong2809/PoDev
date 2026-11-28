---
id: art-spring-data-jpa-basics
slug: spring-data-jpa-basics
title: "Spring Data JPA cơ bản: entity, persistence context, dirty checking và save()"
summary: "JPA, Hibernate và Spring Data JPA là gì, persistence context hoạt động ra sao, bốn trạng thái của entity, vì sao sửa entity không cần gọi save(), và save() thực sự làm gì."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 23
tags: [jpa, hibernate, spring-data-jpa, persistence-context, dirty-checking, entity-state]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-10, q-spring-11]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-testing, spring-data-jpa-relationships, spring-data-jpa-queries, spring-jdbc-client, spring-flyway-migrations]
---

Spring Data JPA cho phép đọc ghi database mà gần như không viết SQL. Chỉ cần khai báo một interface repository là có sẵn `save`, `findById`, phân trang.

Sự tiện lợi đó đi kèm những hành vi bất ngờ: dữ liệu được ghi xuống dù bạn không gọi `save()`; một lần `save()` lại sinh thêm câu `SELECT`; đọc cùng một dòng hai lần chỉ chạy một câu SQL. Tất cả đều quy về một khái niệm: **persistence context**.

## 1. Tổng quan: JPA, Hibernate và Spring Data JPA là gì và tại sao cần

Mục này trả lời ba câu hỏi: ba cái tên JPA, Hibernate, Spring Data JPA liên quan với nhau thế nào, chúng giải quyết vấn đề gì, và cái giá của sự tiện lợi là gì.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của order service ở **ShopNow** dùng JDBC thuần:

- **Code lặp lại nhiều.** Mỗi bảng cần hàng chục dòng code giống nhau: mở connection, viết SQL, gán tham số, đọc `ResultSet` vào object, đóng tài nguyên.
- **Khó thay đổi.** Thêm một cột vào bảng `orders` phải sửa SQL ở năm chỗ.

Khi chuyển sang Spring Data JPA, code ngắn hẳn. Nhưng đội gặp ba hiện tượng khó hiểu:

- **Ghi mà không cần `save()`.** Một method chỉ gọi `order.setStatus(PAID)`, **không gọi `save()`**, vậy mà database vẫn được cập nhật. Có lúc điều này gây bug: dữ liệu bị ghi khi không ai muốn.
- **`SELECT` thừa.** Khi tạo đơn với id UUID sinh trong code, log cho thấy mỗi lần `save()` chạy thêm một câu **`SELECT`** trước câu `INSERT`.
- **Đọc hai lần, một câu SQL.** Đọc cùng một đơn hai lần trong một request, nhưng chỉ có **một câu SQL** được chạy.

### 1.2 JPA, Hibernate và Spring Data JPA là gì

Bốn khái niệm, xếp từ nền tảng lên trên:

- **ORM** (Object-Relational Mapping) là kỹ thuật ánh xạ giữa hai thế giới: class Java với bảng, object với dòng, field với cột.
- **JPA** (Jakarta Persistence API) là **đặc tả** chuẩn của Java cho ORM. Nó định nghĩa các annotation (`@Entity`, `@Id`...) và interface `EntityManager`. JPA chỉ là bộ quy tắc, không có code nào chạy.
- **Hibernate** là **cài đặt** phổ biến nhất của JPA. Hibernate là thứ thật sự sinh SQL, quản lý cache và theo dõi thay đổi.
- **Spring Data JPA** là lớp trên cùng. Nó tự sinh **repository** từ một interface, ví dụ `OrderRepository extends JpaRepository<Order, String>`, kể cả sinh query từ tên method như `findByCustomerIdAndStatus`.

**Persistence context** là trái tim của JPA. Nó là tập các entity đang được Hibernate theo dõi trong một transaction.

**Một hình ảnh để dễ nhớ:** persistence context giống **bàn làm việc** trong ngày của một kế toán.

- Khi cần hồ sơ, kế toán lấy từ tủ (database) đặt lên bàn.
- Cần lại cùng hồ sơ đó, kế toán lấy ngay trên bàn, không ra tủ nữa.
- Kế toán sửa thẳng trên hồ sơ đang ở trên bàn.
- Cuối ngày (commit), mọi hồ sơ bị sửa được cất lại vào tủ theo bản mới.

Phép so sánh cần chỉnh ở hai điểm. Thứ nhất, "cuối ngày" trong JPA là lúc transaction kết thúc, hoặc sớm hơn, ngay trước một câu query cần dữ liệu mới nhất. Thứ hai, mỗi transaction có một bàn làm việc riêng.

```text
 OrderService --> OrderRepository (Spring Data, tự sinh)
                        |
                  EntityManager (JPA)
                        |
              Persistence context (Hibernate): bản đồ id -> entity
                        |  sinh SQL khi flush
                     JDBC --> HikariCP --> PostgreSQL
```

### 1.3 Dùng để làm gì

- **CRUD nghiệp vụ:** tạo, đọc, sửa đơn hàng, khách hàng với ít code.
- **Mô hình hoá quan hệ:** đơn hàng có nhiều dòng sản phẩm (`@OneToMany`).
- **Query theo tên method hoặc JPQL**, không phụ thuộc cú pháp SQL riêng của từng database.
- **Tự theo dõi thay đổi** trong transaction, không cần tự viết câu `UPDATE`.

### 1.4 Vì sao chọn JPA (và khi nào không)

| Cách truy cập dữ liệu | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| JDBC thuần | Kiểm soát tuyệt đối, nhanh | Nhiều code lặp | Công cụ nhỏ, câu lệnh đặc biệt |
| `JdbcClient` / `JdbcTemplate` | SQL rõ ràng, ít code lặp | Tự ánh xạ, tự theo dõi thay đổi | Báo cáo, truy vấn phức tạp |
| **Spring Data JPA** | Ít code, theo dõi thay đổi, mô hình hoá quan hệ | Hành vi ngầm, dễ sinh SQL kém hiệu quả | Nghiệp vụ CRUD với mô hình miền phong phú |
| jOOQ | SQL an toàn kiểu, mạnh với truy vấn phức tạp | Sinh code từ schema | Truy vấn phức tạp, cần kiểm soát SQL |

**Khi nào không nên dùng JPA:**

- báo cáo tổng hợp nặng;
- xử lý hàng triệu dòng theo lô;
- truy vấn dùng tính năng riêng của database.

Với những việc này, SQL trực tiếp rõ ràng và nhanh hơn. Nhiều hệ thống kết hợp cả hai: JPA cho phần ghi nghiệp vụ, SQL cho phần đọc báo cáo.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) và [Lớp Object, equals/hashCode](java-core-essentials) (cho phần `equals` của entity).

- **Mục 2**: thuật ngữ (entity, persistence context, flush, dirty checking...).
- **Mục 3**: bốn trạng thái của entity, persistence context theo dõi thay đổi thế nào, `save()` làm gì.
- **Mục 4**: entity và repository của ShopNow; cập nhật không cần `save()`; sửa câu `SELECT` thừa.
- **Mục 5–6**: các bẫy hay gặp; chọn cách truy cập dữ liệu.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn đoán được câu SQL nào sẽ chạy và khi nào, giải thích được dirty checking, và tránh được các lần ghi ngoài ý muốn.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài này và hai bài JPA nâng cao.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Entity** | Class ánh xạ với một bảng, có `@Entity` và `@Id` | `Order` ↔ bảng `orders` |
| **`EntityManager`** | API của JPA để thao tác entity | `em.persist(order)` |
| **Persistence context** | Tập entity đang được theo dõi, mỗi id một instance; cũng là cache cấp 1 | Gắn với transaction hiện tại |
| **Managed** | Entity đang nằm trong persistence context, thay đổi được theo dõi | Vừa `findById` trong transaction |
| **Transient** | Object mới `new`, chưa liên quan tới database | `new Order(...)` |
| **Detached** | Entity từng managed nhưng persistence context đã đóng | Entity trả về controller sau transaction |
| **Removed** | Entity đã đánh dấu xoá, sẽ `DELETE` khi flush | Sau `em.remove(order)` |
| **Flush** | Đồng bộ thay đổi trong persistence context xuống database bằng SQL | Trước commit |
| **Dirty checking** | So entity với ảnh chụp lúc nạp để biết cần `UPDATE` gì | `setStatus` → `UPDATE orders SET status=...` |
| **Repository** | Interface truy cập dữ liệu do Spring Data cài đặt | `OrderRepository` |

**Mô hình tư duy:** trong một transaction, bạn **không làm việc trực tiếp với bảng**. Bạn làm việc với **các object trong persistence context**.

SQL chỉ là hệ quả. Nó được sinh ra khi flush, dựa trên những gì đã thay đổi trên các object đó.

## 3. Cơ chế hoạt động

Mục này giải thích ba điều gây bất ngờ ở mục 1.1: ghi mà không `save()`, đọc hai lần chỉ một câu SQL, và câu `SELECT` thừa.

### 3.1 Bốn trạng thái của entity

```text
            new Order()
                |
           [TRANSIENT]
                | persist() / save() với entity mới
                v
   find() -> [MANAGED] --remove()--> [REMOVED] --flush--> DELETE
                |  ^
  transaction   |  | merge() / save() với entity cũ
  kết thúc,     v  |
  clear()    [DETACHED]
```

Cách đọc sơ đồ:

- **Transient → managed:** `persist()` đưa object vào persistence context. Câu `INSERT` chạy khi flush. Riêng khi id do database sinh bằng `IDENTITY`, `INSERT` chạy ngay lập tức, vì Hibernate cần biết id.
- **Managed:** mọi thay đổi trên field đều được theo dõi.
- **Detached:** object vẫn tồn tại, nhưng không ai theo dõi nữa. Sửa nó không có tác dụng gì với database.
- **`merge()`:** chép trạng thái của object detached vào một instance managed (nạp từ database nếu cần), rồi trả về **instance managed đó**. Lưu ý: kết quả không phải object bạn truyền vào.

### 3.2 Persistence context và dirty checking

Trong một transaction gọi `orderRepository.findById("ORD-1")`:

1. Hibernate xem persistence context đã có `Order` với id `ORD-1` chưa. Nếu có, nó trả ngay, **không chạy SQL**. Vai trò này gọi là cache cấp 1, và là lý do đọc hai lần chỉ thấy một câu SQL.
2. Nếu chưa có, Hibernate chạy `SELECT`, tạo object, đặt vào persistence context. Đồng thời nó lưu một **ảnh chụp** (snapshot) giá trị các field lúc nạp.
3. Code của bạn gọi `order.markPaid()`, field `status` đổi thành `PAID`. Lúc này **chưa có SQL nào** chạy.
4. Khi **flush**, Hibernate so từng entity managed với ảnh chụp của nó. Mặc định, flush xảy ra trước khi commit, và trước một câu query có thể bị ảnh hưởng bởi thay đổi chưa ghi.
5. Field nào khác với ảnh chụp thì Hibernate sinh câu `UPDATE` cho field đó. Cơ chế này gọi là **dirty checking**.
6. Transaction commit, persistence context đóng, các entity trở thành detached.

**Hệ quả quan trọng nhất:** trong một method `@Transactional`, bạn chỉ cần sửa entity đã nạp, **không cần gọi `save()`** để cập nhật.

Mặt trái cũng từ đó mà ra: **mọi** thay đổi trên entity managed đều được ghi, kể cả thay đổi bạn chỉ định làm "tạm" để tính toán.

Trong Spring, persistence context thường gắn với **transaction**: mỗi method `@Transactional` ngoài cùng có một persistence context riêng.

#### Ba hệ quả hay bị bỏ qua

**1. Một id, một object.** Trong cùng một persistence context, dù bạn nạp `Order` id 1 bằng `findById`, bằng một query JPQL, hay đi qua quan hệ từ `OrderLine`, kết quả đều là **cùng một instance Java**. Sửa ở một chỗ thì mọi chỗ khác thấy ngay.

**2. Chi phí dirty checking tăng theo số entity managed.** Mỗi entity được nạp kèm một bản snapshot, tức tốn khoảng gấp đôi bộ nhớ. Mỗi lần flush, Hibernate so sánh **mọi field của mọi entity**.

Ví dụ: một job nạp 200.000 đơn trong một transaction chỉ để cập nhật vài trăm đơn sẽ chậm dần và ngốn heap. Cách xử lý là chia theo lô, gọi `flush()` rồi `clear()` sau mỗi lô.

**3. Transaction chỉ đọc bỏ qua cả hai chi phí trên.** Với `@Transactional(readOnly = true)`, Spring đặt session của Hibernate ở chế độ chỉ đọc và không tự flush. Entity được nạp không kèm snapshot, và không bao giờ bị kiểm tra thay đổi.

Vì vậy nên đánh dấu `readOnly` cho các method chỉ đọc: vừa nhanh hơn, vừa nói rõ ý định.

#### Khi nào flush xảy ra

Ở chế độ mặc định (`AUTO`), Hibernate flush vào hai thời điểm:

- trước khi commit;
- trước một query mà kết quả **có thể** phụ thuộc vào thay đổi chưa ghi. Ví dụ: chạy một query JPQL trên bảng `orders` trong khi có một `Order` vừa bị sửa.

Lưu ý: gọi `flush()` thủ công chỉ đẩy SQL xuống database, **không** commit. Transaction vẫn có thể rollback sau đó.

### 3.3 `save()` thực sự làm gì

`JpaRepository.save(entity)` của Spring Data (cài đặt trong `SimpleJpaRepository`) làm một việc khá đơn giản:

1. Hỏi: "entity này có **mới** không?". Mặc định, entity là mới nếu id là `null` (hoặc `0` với id kiểu nguyên thuỷ). Nếu entity có field `@Version`, nó là mới khi version là `null`.
2. Nếu mới: gọi `em.persist(entity)`.
3. Nếu không mới: gọi `em.merge(entity)`, và **trả về kết quả của merge**.

**Nguồn gốc câu `SELECT` thừa.** Với id do bạn tự gán trong code (UUID, mã đơn), id **không bao giờ `null`**. Spring Data vì thế cho rằng entity đã tồn tại, và gọi `merge`. Hibernate phải chạy `SELECT` để xem dòng đó có trong database chưa; thấy chưa có, nó mới `INSERT`. Đó chính là câu `SELECT` thừa ở mục 1.1. Cách sửa ở mục 4.3.

#### Cách sinh id ảnh hưởng tới batch insert

Cách sinh id còn quyết định Hibernate có gom được nhiều câu `INSERT` vào một lần gửi (JDBC batch) hay không:

| Chiến lược | Cách lấy id | Gom `INSERT` theo lô (JDBC batch) |
|---|---|---|
| `IDENTITY` | Database sinh khi chèn (`GENERATED ... AS IDENTITY`, `bigserial`) | **Không**: Hibernate phải chèn ngay từng dòng để biết id |
| `SEQUENCE` | Lấy từ sequence trước khi chèn; với `allocationSize = 50`, một lần gọi sequence cấp đủ id cho 50 entity | Có |
| Tự gán (UUID) | Code tạo trước | Có, nếu tránh được `merge` (mục 4.3) |

Với hệ thống chèn nhiều, khác biệt rất lớn. Ví dụ nhập 50.000 đơn từ đối tác: `IDENTITY` nghĩa là 50.000 lượt gọi database (round trip), còn `SEQUENCE` kèm batch có thể gom lại thành khoảng 1.000 lần gửi (mục 4.5).

### 3.4 Repository là interface, ai cài đặt nó?

Bạn chỉ viết `interface OrderRepository extends JpaRepository<Order, Long>`, không có class nào cài đặt nó. Lúc khởi động, Spring Data làm bốn việc:

1. **Tìm các interface repository**, trong package của class chính, hoặc theo chỉ dẫn của `@EnableJpaRepositories`.
2. **Tạo một proxy** cài đặt mỗi interface. Các method có sẵn (`save`, `findById`, `findAll`) được chuyển cho class `SimpleJpaRepository` xử lý.
3. **Chuẩn bị query cho mỗi method tự khai báo, ngay lúc khởi động:**
   - Method có `@Query`: Spring kiểm tra câu JPQL. Sai tên entity hay tên field thì ứng dụng **không khởi động**.
   - Method đặt tên theo quy ước, như `findByCustomerIdAndStatus`: Spring tách tên thành các phần (`find`, `By`, `CustomerId`, `And`, `Status`) và đối chiếu từng phần với field của entity. Sai tên field cũng làm khởi động thất bại, với thông báo kiểu `No property 'customerID' found for type 'Order'`.
4. **Khi bạn gọi method**, proxy chạy query đã chuẩn bị với tham số thật.

Lợi ích của bước 3: lỗi gõ sai tên field lộ ra lúc deploy, không phải lúc khách đang dùng.

**Từ khoá hay dùng trong tên method:** `And`, `Or`, `Between`, `LessThan`, `GreaterThanEqual`, `IsNull`, `In`, `Like`, `StartingWith`, `OrderBy...Desc`, `Top10`/`First`.

Tên method có quá ba điều kiện thường rất khó đọc. Khi đó, viết `@Query` sẽ rõ ràng hơn.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây lấy từ order service của ShopNow.

### 4.1 Entity và repository

Đoạn code dưới đây khai báo entity `Order` cùng các dòng sản phẩm. Để ý ba điểm:

- constructor `protected` không tham số, dành riêng cho Hibernate;
- không có setter tuỳ tiện;
- trạng thái chỉ thay đổi qua method nghiệp vụ như `markPaid()`, nên luôn được kiểm tra hợp lệ.

```java
@Entity
@Table(name = "orders")
public class Order {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private Long customerId;

    @Enumerated(EnumType.STRING)
    private OrderStatus status = OrderStatus.NEW;

    private long totalVnd;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderLine> lines = new ArrayList<>();

    protected Order() {}                                     // cho Hibernate

    public Order(Long customerId) { this.customerId = customerId; }

    public void addLine(String sku, int qty, long priceVnd) {
        lines.add(new OrderLine(this, sku, qty, priceVnd));
        totalVnd += qty * priceVnd;
    }

    public void markPaid() {
        if (status != OrderStatus.NEW) throw new IllegalStateException("Đơn không ở trạng thái NEW");
        status = OrderStatus.PAID;
    }
}

public interface OrderRepository extends JpaRepository<Order, Long> {
    List<Order> findByCustomerIdAndStatus(Long customerId, OrderStatus status);   // query sinh từ tên
}
```

### 4.2 Cập nhật bằng dirty checking

Đoạn code dưới đây đánh dấu đơn đã thanh toán. Để ý không có lời gọi `save()` nào; câu `UPDATE` được sinh ra lúc commit.

```java
@Transactional
public void confirmPayment(Long orderId) {
    Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    order.markPaid();                         // entity managed: thay đổi được theo dõi
}                                             // commit -> flush -> UPDATE orders SET status='PAID' ...
```

Khi phát triển, hãy bật log SQL để thấy rõ điều này. Cấu hình dưới đây in câu SQL qua logger (thay vì in thẳng ra console), kèm giá trị tham số:

```yaml
spring:
  jpa:
    show-sql: false                            # dùng logger thay vì in thẳng
logging:
  level:
    org.hibernate.SQL: debug
    org.hibernate.orm.jdbc.bind: trace         # giá trị tham số (Hibernate 6)
```

### 4.3 Bỏ câu `SELECT` thừa với id tự gán

Đôi khi id được sinh ngay trong code, ví dụ mã thanh toán dạng UUID để client biết trước. Khi đó, hãy tự nói cho Spring Data biết entity nào là mới, bằng cách implement `Persistable`:

```java
@Entity
public class Payment implements Persistable<String> {
    @Id private String id;                         // UUID tự gán
    @Transient private boolean isNew = true;

    protected Payment() {}
    public Payment(String id) { this.id = id; }

    @Override public String getId() { return id; }
    @Override public boolean isNew() { return isNew; }

    @PostLoad @PostPersist
    void markNotNew() { this.isNew = false; }      // sau khi nạp hoặc lưu thì không còn mới
}
```

Cách hoạt động: field `isNew` mặc định là `true`. Sau khi entity được nạp từ database hoặc vừa được lưu, callback `markNotNew()` đổi nó thành `false`.

Kết quả: `save(new Payment(uuid))` giờ gọi `persist`, và chỉ chạy một câu `INSERT`.

Một cách khác đơn giản hơn là thêm field `@Version`. Version `null` nghĩa là entity mới.

### 4.4 Dùng giá trị trả về của `save()`

Với entity detached, `save()` trả về một **instance managed khác**. Object bạn truyền vào vẫn là detached:

```java
Order detached = ...;                    // ví dụ nhận từ nơi khác, không managed
Order managed = orders.save(detached);   // merge: trả instance khác
managed.markPaid();                      // được theo dõi
detached.markPaid();                     // KHÔNG có tác dụng với database
```

Quy tắc an toàn: luôn dùng giá trị trả về của `save()`, không dùng tiếp object đã truyền vào.

### 4.5 Nhập đơn hàng số lượng lớn bằng sequence và batch insert

Đối tác gửi file 50.000 đơn mỗi đêm. Với id `IDENTITY` như mục 4.1, job chạy mất 40 phút, vì mỗi đơn và mỗi dòng hàng là một lượt gọi database. Cách sửa gồm ba phần.

Phần 1, đổi cách sinh id sang sequence:

```java
@Entity
@Table(name = "orders")
public class Order {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "orders_seq")
    @SequenceGenerator(name = "orders_seq", sequenceName = "orders_seq", allocationSize = 50)
    private Long id;
    // ...
}
```

Sequence tương ứng trong database:

```sql
CREATE SEQUENCE orders_seq INCREMENT BY 50;      -- phải khớp allocationSize
```

Phần 2, bật batch trong Hibernate:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc.batch_size: 50          # gom tối đa 50 câu cùng loại vào một lần gửi
        order_inserts: true          # sắp xếp INSERT theo bảng để gom được nhiều hơn
        order_updates: true
```

Phần 3, flush và dọn persistence context sau mỗi lô:

```java
@Transactional
public void importBatch(List<PartnerOrder> rows) {
    for (int i = 0; i < rows.size(); i++) {
        orders.save(toOrder(rows.get(i)));
        if ((i + 1) % 50 == 0) {
            entityManager.flush();               // gửi lô 50 đơn xuống database
            entityManager.clear();               // bỏ entity khỏi persistence context, giải phóng bộ nhớ
        }
    }
}
```

Các điểm quyết định:

1. **`INCREMENT BY 50` phải khớp `allocationSize = 50`.** Hibernate (với bộ tối ưu *pooled*) hiểu mỗi giá trị lấy từ sequence là đầu của một khoảng 50 id. Nhờ vậy một lần gọi sequence đủ cho 50 entity. Nếu hai con số lệch nhau, id có thể bị trùng hoặc nhảy cóc. Hibernate đọc increment của sequence lúc khởi động, và cảnh báo hoặc báo lỗi (tuỳ phiên bản) khi thấy lệch.
2. **`flush` + `clear` sau mỗi lô** giữ persistence context luôn nhỏ (mục 3.2, hệ quả 2). Thiếu `clear`, cả 50.000 entity cùng snapshot của chúng nằm trong bộ nhớ tới cuối transaction.
3. **Với PostgreSQL**, thêm `reWriteBatchedInserts=true` vào URL JDBC. Driver sẽ gộp mỗi lô thành một câu `INSERT ... VALUES (...), (...)`, nhanh hơn nữa.
4. **Kiểm chứng:** bật thống kê Hibernate (`hibernate.generate_statistics=true`) ở môi trường thử. Log in dòng `... JDBC batches executed`. Số lô phải xấp xỉ số entity chia cho 50, chứ không bằng số entity.

### 4.6 Cập nhật hàng loạt bằng `@Modifying`

Yêu cầu: huỷ mọi đơn `NEW` đã quá 24 giờ mà chưa thanh toán.

Nếu nạp từng entity rồi sửa (dựa vào dirty checking), bạn sẽ có hàng nghìn câu `UPDATE`. Một câu JPQL duy nhất làm được việc đó ngay trong database:

```java
public interface OrderRepository extends JpaRepository<Order, Long> {

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Order o set o.status = :to where o.status = :from and o.createdAt < :cutoff")
    int changeStatusBefore(@Param("from") OrderStatus from, @Param("to") OrderStatus to,
                           @Param("cutoff") Instant cutoff);
}

@Transactional
public int cancelExpiredOrders() {
    return orders.changeStatusBefore(OrderStatus.NEW, OrderStatus.CANCELLED,
                                     Instant.now().minus(Duration.ofHours(24)));
}
```

Các điểm quyết định:

1. **Câu `update` chạy thẳng trong database, bỏ qua persistence context.** Vì vậy, entity `Order` đang nằm trong persistence context vẫn mang `status = NEW` cũ. Hai tuỳ chọn của `@Modifying` xử lý chuyện này:
   - `flushAutomatically = true` đẩy các thay đổi đang chờ xuống database **trước** câu lệnh, để chúng không bị mất.
   - `clearAutomatically = true` xoá persistence context **sau** câu lệnh, để lần đọc sau nạp lại giá trị mới.
2. **Không chạy listener và không tăng `@Version`.** Các callback `@PreUpdate`, auditing, và optimistic locking của entity đều không được kích hoạt bởi câu cập nhật hàng loạt. Nếu nghiệp vụ dựa vào chúng (ví dụ ghi lịch sử trạng thái), bạn phải xử lý riêng.
3. **Giá trị trả về** là số dòng bị ảnh hưởng. Dùng nó để ghi log và kiểm chứng.
4. **Cẩn thận với bảng rất lớn.** Một câu cập nhật duy nhất có thể khoá nhiều dòng trong thời gian dài. Hãy chia theo từng khoảng id (xem bài Migration không downtime, mục backfill).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều bắt nguồn từ việc quên rằng entity managed được theo dõi tự động.

### 5.1 Ghi dữ liệu ngoài ý muốn

- **Triệu chứng:** dữ liệu trong database bị đổi dù code "chỉ đọc".
- **Nguyên nhân:** code sửa entity managed để tính toán tạm, ví dụ áp thử giảm giá vào `order.totalVnd` để hiển thị, bên trong một method có transaction. Dirty checking ghi luôn thay đổi đó xuống database.
- **Cách phát hiện:** log SQL có câu `UPDATE` ở một luồng đáng lẽ chỉ đọc.
- **Cách sửa:** tính toán trên DTO hoặc một object riêng; đánh dấu `@Transactional(readOnly = true)` cho luồng đọc để Hibernate bỏ qua dirty checking.

### 5.2 Sửa entity detached và tưởng đã lưu

- **Triệu chứng:** thay đổi "biến mất", không có trong database.
- **Nguyên nhân:** có hai trường hợp:
  - sửa entity sau khi transaction đã kết thúc;
  - sửa object đã truyền vào `save()`, thay vì object mà `save()` trả về.
- **Cách phát hiện:** log SQL không có câu `UPDATE` nào sau dòng code sửa entity.
- **Cách sửa:** sửa entity managed bên trong transaction; luôn dùng giá trị trả về của `save()`.

### 5.3 `equals`/`hashCode` của entity

- **Triệu chứng:** entity "biến mất" khỏi `HashSet` sau khi được lưu: `set.contains(entity)` trả về `false`.
- **Nguyên nhân:** `hashCode` tính từ id tự sinh. Trước `persist`, id là `null`; sau `persist`, id thành một số. `hashCode` đổi theo, nên entity nằm sai "ngăn" trong `HashSet`.
- **Cách phát hiện:** test thêm entity mới vào `HashSet`, lưu, rồi kiểm tra `contains`; hoặc dùng thư viện EqualsVerifier.
- **Cách sửa:** dùng business key bất biến (như mã đơn); hoặc cho `hashCode` trả giá trị cố định theo class, và `equals` chỉ so id khi id khác `null`.

:::pitfall IDENTITY và insert theo lô
Với `GenerationType.IDENTITY`, Hibernate phải chạy `INSERT` ngay để lấy id từ database. Vì thế nó không gộp được nhiều `INSERT` thành một lô (JDBC batch): nhập 100.000 dòng là 100.000 lượt gọi database.

Với bảng cần ghi số lượng lớn, hãy dùng `SEQUENCE` với `allocationSize` phù hợp, và bật `hibernate.jdbc.batch_size`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn chiến lược sinh id:**

| Chiến lược | Ưu điểm | Nhược điểm |
|---|---|---|
| `IDENTITY` (auto-increment) | Đơn giản | Không batch insert được |
| `SEQUENCE` (PostgreSQL) | Batch được, Hibernate lấy trước nhiều id | Cần sequence trong database |
| UUID tự gán trong code | Biết id trước khi lưu, không phụ thuộc database | Cần `Persistable` hoặc `@Version` để tránh `SELECT` thừa; index lớn hơn |

**JPA hay SQL trực tiếp cho từng loại việc:**

| Việc | Gợi ý |
|---|---|
| Tạo/sửa một aggregate nghiệp vụ (đơn hàng và các dòng) | JPA |
| Màn hình danh sách chỉ đọc vài cột | Projection hoặc SQL |
| Báo cáo tổng hợp, `GROUP BY` phức tạp | SQL (`JdbcClient`) |
| Cập nhật hàng loạt (`UPDATE ... WHERE ...` cho 1 triệu dòng) | SQL hoặc `@Modifying` query, không nạp entity |

## 7. Góc phỏng vấn

Hai câu kinh điển của chủ đề này: persistence context và dirty checking, và `save()` thực sự làm gì.

:::interview "Persistence context là gì? Các trạng thái entity và dirty checking?"
- **Persistence context** là tập các entity managed, mỗi id một instance, gắn với transaction, đóng vai trò cache cấp 1.
- **Bốn trạng thái của entity:** transient, managed, detached, removed.
- **Dirty checking:** Hibernate chụp giá trị lúc nạp. Khi flush (trước commit, hoặc trước query liên quan), nó so với giá trị hiện tại và sinh `UPDATE` cho phần thay đổi.
- **Hệ quả:** sửa entity managed không cần `save()`, nhưng mọi thay đổi đều bị ghi. Vì vậy luồng đọc nên dùng `readOnly`.

Bị trừ điểm: nói "phải gọi `save()` thì mới update được".
:::

:::interview "save() của Spring Data JPA làm gì?"
- `save()` kiểm tra entity có mới không (id `null`, hoặc version `null`).
- Mới thì gọi `persist`. Không mới thì gọi `merge`, và trả về instance managed.
- Với id tự gán, `merge` gây ra một câu `SELECT` thừa. Sửa bằng `Persistable` hoặc `@Version`.
- Luôn dùng giá trị trả về của `save()`.

Điểm cộng: nhắc rằng `IDENTITY` không batch insert được.
:::

## Key takeaways

- JPA là đặc tả, Hibernate là cài đặt, Spring Data JPA sinh repository từ interface.
- Persistence context giữ mỗi id một entity managed, đóng vai trò cache cấp 1 trong transaction.
- Dirty checking ghi mọi thay đổi trên entity managed khi flush; không cần `save()` để cập nhật.
- `save()` gọi `persist` cho entity mới và `merge` cho entity cũ; luôn dùng giá trị trả về.
- Id tự gán khiến `save()` chạy `SELECT` thừa; dùng `Persistable` hoặc `@Version`.
- Luồng chỉ đọc dùng `@Transactional(readOnly = true)` hoặc DTO để tránh ghi ngoài ý muốn.
