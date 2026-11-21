---
id: art-spring-data-jpa-basics
slug: spring-data-jpa-basics
title: "Spring Data JPA cơ bản: entity, persistence context, dirty checking và save()"
summary: "JPA, Hibernate và Spring Data JPA là gì, persistence context hoạt động ra sao, bốn trạng thái của entity, vì sao sửa entity không cần gọi save(), và save() thực sự làm gì."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 20
tags: [jpa, hibernate, spring-data-jpa, persistence-context, dirty-checking, entity-state]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-10, q-spring-11]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-testing, spring-data-jpa-relationships, spring-data-jpa-queries]
---

Spring Data JPA cho phép đọc ghi database mà gần như không viết SQL: khai báo một interface repository là có `save`, `findById`, phân trang. Sự tiện lợi đó đi kèm những hành vi bất ngờ: dữ liệu được ghi xuống dù không gọi `save()`, một lần `save()` lại sinh thêm câu `SELECT`, hai object đại diện cùng một dòng nhưng `==` khác nhau. Tất cả đều quy về một khái niệm: **persistence context**.

## 1. Tổng quan: JPA, Hibernate và Spring Data JPA là gì và tại sao cần

Mục này trả lời: ba cái tên này liên quan với nhau thế nào, chúng giải quyết vấn đề gì, và cái giá của sự tiện lợi.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của order service ở **ShopNow** dùng JDBC thuần:

- Mỗi bảng cần hàng chục dòng code lặp lại: mở connection, viết SQL, gán tham số, đọc `ResultSet` vào object, đóng tài nguyên.
- Thêm một cột vào bảng `orders` phải sửa SQL ở năm chỗ.

Khi chuyển sang Spring Data JPA, code ngắn hẳn, nhưng xuất hiện ba câu hỏi mới:

- Một method chỉ đổi `order.setStatus(PAID)` mà **không gọi `save()`**, vậy mà database vẫn được cập nhật. Có lúc điều này là bug: dữ liệu bị ghi khi không muốn.
- Tạo đơn với id UUID tự sinh trong code, log cho thấy mỗi `save()` chạy một câu **`SELECT` thừa** trước `INSERT`.
- Đọc cùng một đơn hai lần trong một request chỉ sinh **một câu SQL**.

### 1.2 JPA, Hibernate và Spring Data JPA là gì

- **ORM** (Object-Relational Mapping): kỹ thuật ánh xạ class Java với bảng, object với dòng, field với cột.
- **JPA** (Jakarta Persistence API): **đặc tả** chuẩn của Java cho ORM: các annotation (`@Entity`, `@Id`...) và interface `EntityManager`. Chỉ là bộ quy tắc, không có code chạy.
- **Hibernate**: **cài đặt** phổ biến nhất của JPA; nó sinh SQL, quản lý cache, theo dõi thay đổi.
- **Spring Data JPA**: lớp trên cùng, tự sinh **repository** từ interface (`OrderRepository extends JpaRepository<Order, String>`), kể cả query từ tên method (`findByCustomerIdAndStatus`).

Hình dung **persistence context**, trái tim của JPA, như **bàn làm việc** của một kế toán trong ngày. Khi cần hồ sơ, kế toán lấy từ tủ (database) đặt lên bàn; hỏi lại cùng hồ sơ thì lấy ngay trên bàn, không ra tủ. Kế toán sửa thẳng trên hồ sơ trên bàn, và cuối ngày (commit) mọi hồ sơ bị sửa được cất lại vào tủ theo bản mới. Phép so sánh dừng ở chỗ: "cuối ngày" trong JPA là khi transaction kết thúc (hoặc trước một câu query cần dữ liệu mới nhất), và mỗi transaction có một bàn riêng.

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

- **CRUD nghiệp vụ**: tạo, đọc, sửa đơn hàng, khách hàng với ít code.
- **Mô hình hoá quan hệ**: đơn hàng có nhiều dòng sản phẩm (`@OneToMany`).
- **Query theo tên method hoặc JPQL** mà không phụ thuộc cú pháp SQL của từng database.
- **Theo dõi thay đổi tự động** trong transaction.

### 1.4 Vì sao chọn JPA (và khi nào không)

| Cách truy cập dữ liệu | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| JDBC thuần | Kiểm soát tuyệt đối, nhanh | Nhiều code lặp | Công cụ nhỏ, câu lệnh đặc biệt |
| `JdbcClient` / `JdbcTemplate` | SQL rõ ràng, ít code lặp | Tự ánh xạ, tự theo dõi thay đổi | Báo cáo, truy vấn phức tạp |
| **Spring Data JPA** | Ít code, theo dõi thay đổi, mô hình hoá quan hệ | Hành vi ngầm, dễ sinh SQL kém hiệu quả | Nghiệp vụ CRUD với mô hình miền phong phú |
| jOOQ | SQL an toàn kiểu, mạnh với truy vấn phức tạp | Sinh code từ schema | Truy vấn phức tạp, cần kiểm soát SQL |

**Khi nào không nên dùng JPA:** báo cáo tổng hợp nặng, xử lý hàng triệu dòng theo lô, hoặc truy vấn dùng tính năng riêng của database: dùng SQL trực tiếp sẽ rõ và nhanh hơn. Nhiều hệ thống dùng JPA cho phần ghi nghiệp vụ và SQL cho phần đọc báo cáo.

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

**Mô hình tư duy:** trong transaction, bạn **không làm việc với bảng**, bạn làm việc với **object trong persistence context**. SQL chỉ là hệ quả: được sinh ra khi flush, dựa trên những gì đã thay đổi trên các object đó.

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

- **Transient → managed**: `persist()` đưa object vào persistence context; `INSERT` chạy khi flush (hoặc ngay lập tức nếu id do database sinh bằng `IDENTITY`, vì cần biết id).
- **Managed**: mọi thay đổi trên field được theo dõi.
- **Detached**: object vẫn còn, nhưng không ai theo dõi nữa; sửa nó không có tác dụng gì với database.
- **`merge()`**: chép trạng thái của object detached vào một instance managed (nạp từ database nếu cần) và trả về **instance managed đó**, không phải object bạn truyền vào.

### 3.2 Persistence context và dirty checking

Trong một transaction gọi `orderRepository.findById("ORD-1")`:

1. Hibernate xem persistence context đã có `Order` id `ORD-1` chưa. Có thì trả ngay, **không chạy SQL** (cache cấp 1). Đây là lý do đọc hai lần chỉ thấy một câu SQL.
2. Chưa có thì chạy `SELECT`, tạo object, đặt vào persistence context, đồng thời lưu một **ảnh chụp** (snapshot) giá trị các field.
3. Code của bạn gọi `order.markPaid()`, field `status` đổi thành `PAID`. Chưa có SQL nào chạy.
4. Khi **flush** (mặc định: trước khi commit, và trước một câu query có thể bị ảnh hưởng bởi thay đổi chưa ghi), Hibernate so từng entity managed với ảnh chụp của nó.
5. Field nào khác ảnh chụp thì sinh `UPDATE`. Đây là **dirty checking**.
6. Transaction commit, persistence context đóng, các entity trở thành detached.

Vì vậy method `@Transactional` chỉ cần sửa entity đã nạp; **không cần gọi `save()`** để cập nhật. Ngược lại, mọi thay đổi trên entity managed đều sẽ được ghi, kể cả thay đổi bạn chỉ định làm "tạm" để tính toán.

Trong Spring, persistence context thường gắn với **transaction**: mỗi method `@Transactional` (ngoài cùng) có một persistence context riêng.

Ba hệ quả của persistence context hay bị bỏ qua:

1. **Một id, một object.** Trong cùng persistence context, nạp `Order` id 1 bằng `findById`, bằng một query JPQL, hay qua quan hệ từ `OrderLine` đều trả về **cùng một instance Java**. Sửa ở một chỗ thì mọi chỗ khác thấy ngay.
2. **Dirty checking tốn tỉ lệ với số entity managed.** Mỗi entity được nạp giữ thêm một bản snapshot (khoảng gấp đôi bộ nhớ), và mỗi lần flush so sánh **mọi field của mọi entity**. Job nạp 200.000 đơn trong một transaction để cập nhật vài trăm đơn sẽ chậm dần và ngốn heap; cần xử lý theo lô, gọi `flush()` rồi `clear()` sau mỗi lô.
3. **Transaction chỉ đọc bỏ qua cả hai chi phí.** Với `@Transactional(readOnly = true)`, Spring đặt session của Hibernate ở chế độ chỉ đọc và không tự flush: entity được nạp không kèm snapshot và không bao giờ bị kiểm tra thay đổi. Đây là lý do nên đánh dấu `readOnly` cho các method chỉ đọc, ngoài việc báo ý định rõ ràng.

**Khi nào flush xảy ra.** Ở chế độ mặc định (`AUTO`), Hibernate flush trước khi commit, và trước một query mà kết quả **có thể** phụ thuộc thay đổi chưa ghi (ví dụ query JPQL trên bảng `orders` khi có `Order` vừa sửa). Gọi `flush()` thủ công chỉ đẩy SQL xuống database, **không** commit: transaction vẫn có thể rollback sau đó.

### 3.3 `save()` thực sự làm gì

`JpaRepository.save(entity)` của Spring Data (cài đặt trong `SimpleJpaRepository`) làm một việc đơn giản:

1. Hỏi "entity này **mới** hay không?". Mặc định: mới nếu id là `null` (với id kiểu nguyên thuỷ là `0`), hoặc nếu có field `@Version` thì mới khi version là `null`.
2. Mới: gọi `em.persist(entity)`.
3. Không mới: gọi `em.merge(entity)` và **trả về kết quả của merge**.

Với id do bạn tự gán trong code (UUID, mã đơn), id **không bao giờ `null`**, nên Spring Data cho rằng entity đã tồn tại và gọi `merge`. Hibernate phải `SELECT` để xem dòng có tồn tại không, thấy không có mới `INSERT`. Đó là câu `SELECT` thừa ở mục 1.1.

Cách sinh id cũng quyết định Hibernate có gom được nhiều câu `INSERT` hay không:

| Chiến lược | Cách lấy id | Gom `INSERT` theo lô (JDBC batch) |
|---|---|---|
| `IDENTITY` | Database sinh khi chèn (`GENERATED ... AS IDENTITY`, `bigserial`) | **Không**: Hibernate phải chèn ngay từng dòng để biết id |
| `SEQUENCE` | Lấy từ sequence trước khi chèn; với `allocationSize = 50`, một lần gọi sequence cấp đủ id cho 50 entity | Có |
| Tự gán (UUID) | Code tạo trước | Có, nếu tránh được `merge` (mục 4.3) |

Với hệ thống chèn nhiều (nhập 50.000 đơn từ đối tác), `IDENTITY` nghĩa là 50.000 round trip; `SEQUENCE` kèm batch có thể gom thành khoảng 1.000 lần gửi (mục 4.5).

### 3.4 Repository là interface, ai cài đặt nó?

Bạn chỉ viết `interface OrderRepository extends JpaRepository<Order, Long>`. Lúc khởi động, Spring Data:

1. Tìm các interface repository (trong package của class chính hoặc theo `@EnableJpaRepositories`).
2. Với mỗi interface, tạo một **proxy** cài interface đó. Các method có sẵn (`save`, `findById`, `findAll`) được chuyển cho `SimpleJpaRepository`.
3. Với mỗi method tự khai báo, chuẩn bị query **ngay lúc khởi động**:
   - Method có `@Query`: kiểm tra câu JPQL; sai tên entity hay tên field thì ứng dụng **không khởi động**.
   - Method đặt tên theo quy ước (`findByCustomerIdAndStatus`): tách tên thành các phần (`find`, `By`, `CustomerId`, `And`, `Status`), đối chiếu từng phần với field của entity; tên field sai cũng làm khởi động thất bại với thông báo `No property 'customerID' found for type 'Order'`.
4. Khi gọi method, proxy chạy query đã chuẩn bị với tham số thật.

Từ khoá hay dùng trong tên method: `And`, `Or`, `Between`, `LessThan`, `GreaterThanEqual`, `IsNull`, `In`, `Like`, `StartingWith`, `OrderBy...Desc`, `Top10`/`First`. Tên method dài quá ba điều kiện thường khó đọc; khi đó viết `@Query` rõ ràng hơn.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây lấy từ order service của ShopNow.

### 4.1 Entity và repository

Đoạn code dưới đây khai báo entity `Order` với các dòng sản phẩm. Để ý: constructor `protected` không tham số cho Hibernate, không có setter tuỳ tiện, thay đổi trạng thái qua method nghiệp vụ.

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

Đoạn code dưới đây đánh dấu đơn đã thanh toán. Không có `save()`; `UPDATE` sinh ra lúc commit.

```java
@Transactional
public void confirmPayment(Long orderId) {
    Order order = orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    order.markPaid();                         // entity managed: thay đổi được theo dõi
}                                             // commit -> flush -> UPDATE orders SET status='PAID' ...
```

Bật log SQL khi phát triển để thấy rõ điều này:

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

Khi id được sinh trong code (ví dụ mã đơn dạng UUID để client biết trước), cho Spring Data biết entity nào là mới bằng `Persistable`:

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

`save(new Payment(uuid))` giờ gọi `persist`, chỉ một câu `INSERT`. Cách khác là thêm field `@Version`: version `null` nghĩa là mới.

### 4.4 Dùng giá trị trả về của `save()`

Với entity detached, `save()` trả về **instance managed mới**; object bạn truyền vào vẫn detached:

```java
Order detached = ...;                    // ví dụ nhận từ nơi khác, không managed
Order managed = orders.save(detached);   // merge: trả instance khác
managed.markPaid();                      // được theo dõi
detached.markPaid();                     // KHÔNG có tác dụng với database
```

Quy tắc an toàn: luôn dùng giá trị trả về của `save()`.

### 4.5 Nhập đơn hàng số lượng lớn bằng sequence và batch insert

Đối tác gửi file 50.000 đơn mỗi đêm. Với id `IDENTITY` ở mục 4.1, job chạy 40 phút vì mỗi đơn và mỗi dòng hàng là một round trip. Đổi sang sequence và bật batch:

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

```sql
CREATE SEQUENCE orders_seq INCREMENT BY 50;      -- phải khớp allocationSize
```

```yaml
spring:
  jpa:
    properties:
      hibernate:
        jdbc.batch_size: 50          # gom tối đa 50 câu cùng loại vào một lần gửi
        order_inserts: true          # sắp xếp INSERT theo bảng để gom được nhiều hơn
        order_updates: true
```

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

1. **`INCREMENT BY 50` khớp `allocationSize = 50`**: Hibernate (bộ tối ưu *pooled*) hiểu mỗi giá trị lấy từ sequence là đầu một khoảng 50 id. Lệch nhau thì id bị trùng hoặc nhảy cóc; Hibernate đọc increment của sequence lúc khởi động và cảnh báo hoặc báo lỗi (tuỳ phiên bản) khi phát hiện lệch.
2. **`flush` + `clear` mỗi lô** giữ persistence context nhỏ (mục 3.2, hệ quả 2); thiếu `clear`, 50.000 entity và snapshot nằm trong bộ nhớ tới cuối transaction.
3. **Với PostgreSQL**, thêm `reWriteBatchedInserts=true` vào URL JDBC để driver gộp lô thành một câu `INSERT ... VALUES (...), (...)`, nhanh hơn nữa.
4. **Kiểm chứng**: bật thống kê Hibernate (`hibernate.generate_statistics=true`) ở môi trường thử, log in `... JDBC batches executed`; số lô phải xấp xỉ số entity chia 50, không phải bằng số entity.

### 4.6 Cập nhật hàng loạt bằng `@Modifying`

Huỷ mọi đơn `NEW` quá 24 giờ chưa thanh toán. Nạp từng entity rồi sửa (dirty checking) là hàng nghìn câu `UPDATE`; một câu JPQL làm việc đó trong database:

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

1. **Câu `update` chạy thẳng trong database, bỏ qua persistence context**: entity `Order` đang nằm trong persistence context vẫn mang `status = NEW` cũ. `clearAutomatically = true` xoá persistence context sau câu lệnh để lần đọc sau nạp lại giá trị mới; `flushAutomatically = true` đẩy các thay đổi đang chờ xuống **trước**, để chúng không bị mất khi clear.
2. **Không chạy listener và không tăng `@Version`**: các callback `@PreUpdate`, auditing, và optimistic locking của entity không được kích hoạt bởi câu cập nhật hàng loạt. Nếu nghiệp vụ dựa vào chúng (ghi lịch sử trạng thái), phải xử lý riêng.
3. **Giá trị trả về** là số dòng bị ảnh hưởng, dùng để ghi log và kiểm chứng.
4. Với bảng rất lớn, câu cập nhật một lần có thể khoá nhiều dòng lâu; chia theo lô khoảng id (bài Migration không downtime, mục backfill).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều xuất phát từ việc quên rằng entity managed được theo dõi tự động.

### 5.1 Ghi dữ liệu ngoài ý muốn

- **Triệu chứng:** dữ liệu trong database bị đổi dù code "chỉ đọc".
- **Nguyên nhân:** sửa entity managed để tính toán tạm (áp thử giảm giá vào `order.totalVnd` để hiển thị) trong một method có transaction; dirty checking ghi luôn.
- **Cách phát hiện:** log SQL thấy `UPDATE` ở luồng đáng lẽ chỉ đọc.
- **Cách sửa:** tính toán trên DTO hoặc object riêng; dùng `@Transactional(readOnly = true)` cho luồng đọc (Hibernate bỏ qua dirty checking).

### 5.2 Sửa entity detached và tưởng đã lưu

- **Triệu chứng:** thay đổi "biến mất".
- **Nguyên nhân:** sửa entity sau khi transaction đã kết thúc, hoặc sửa object truyền vào `save()` thay vì object trả về.
- **Cách sửa:** sửa trong transaction trên entity managed; dùng giá trị trả về của `save()`.

### 5.3 `equals`/`hashCode` của entity

- **Triệu chứng:** entity "biến mất" khỏi `HashSet` sau khi lưu.
- **Nguyên nhân:** `hashCode` dựa trên id tự sinh, id đổi từ `null` thành số sau `persist`.
- **Cách sửa:** dùng business key bất biến, hoặc `hashCode` cố định theo class và `equals` so id khác `null`.

:::pitfall IDENTITY và insert theo lô
Với `GenerationType.IDENTITY`, Hibernate phải chạy `INSERT` ngay để lấy id từ database, nên không gộp được nhiều `INSERT` thành một lô (JDBC batch). Nhập 100.000 dòng sẽ là 100.000 lượt gọi database. Với bảng cần ghi số lượng lớn, dùng `SEQUENCE` với `allocationSize` phù hợp và bật `hibernate.jdbc.batch_size`.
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

Hai câu kinh điển: persistence context/dirty checking, và `save()` làm gì.

:::interview "Persistence context là gì? Các trạng thái entity và dirty checking?"
Persistence context là tập entity managed, mỗi id một instance, gắn với transaction, đóng vai trò cache cấp 1. Bốn trạng thái: transient, managed, detached, removed. Dirty checking: Hibernate chụp giá trị lúc nạp, khi flush (trước commit hoặc trước query liên quan) so với giá trị hiện tại và sinh `UPDATE`. Hệ quả: sửa entity managed không cần `save()`, nhưng mọi thay đổi đều bị ghi; dùng `readOnly` cho luồng đọc. Bị trừ điểm: nói "phải gọi `save()` để update".
:::

:::interview "save() của Spring Data JPA làm gì?"
`save()` kiểm tra entity mới (id `null` hoặc version `null`): mới thì `persist`, không thì `merge` và trả instance managed. Với id tự gán, `merge` gây `SELECT` thừa; sửa bằng `Persistable` hoặc `@Version`. Luôn dùng giá trị trả về. Điểm cộng: nhắc `IDENTITY` không batch insert được.
:::

## Key takeaways

- JPA là đặc tả, Hibernate là cài đặt, Spring Data JPA sinh repository từ interface.
- Persistence context giữ mỗi id một entity managed, đóng vai trò cache cấp 1 trong transaction.
- Dirty checking ghi mọi thay đổi trên entity managed khi flush; không cần `save()` để cập nhật.
- `save()` gọi `persist` cho entity mới và `merge` cho entity cũ; luôn dùng giá trị trả về.
- Id tự gán khiến `save()` chạy `SELECT` thừa; dùng `Persistable` hoặc `@Version`.
- Luồng chỉ đọc dùng `@Transactional(readOnly = true)` hoặc DTO để tránh ghi ngoài ý muốn.
