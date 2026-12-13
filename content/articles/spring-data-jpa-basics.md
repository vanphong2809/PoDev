---
id: art-spring-data-jpa-basics
slug: spring-data-jpa-basics
title: "Spring Data JPA cơ bản: entity, persistence context, dirty checking và save()"
summary: "Cách persistence context, 4 trạng thái entity, dirty checking và flush hoạt động trong Hibernate; vì sao sửa entity không cần save(), save() gọi persist hay merge, tối ưu batch insert bằng SEQUENCE và Persistable."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 20
tags: [jpa, hibernate, spring-data-jpa, persistence-context, dirty-checking, entity-state]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-10, q-spring-11]
relatedArticles: [spring-transactional, spring-data-jpa-performance, spring-boot-testing, spring-data-jpa-relationships, spring-data-jpa-queries, spring-jdbc-client, spring-flyway-migrations]
---

Spring Data JPA cho phép bạn đọc ghi database mà gần như không viết dòng SQL nào, chỉ cần khai báo một interface repository. Nhưng chính sự tiện lợi đó tạo ra hàng loạt hiện tượng khó hiểu trong dự án thực tế: dữ liệu tự bị ghi đè dù không gọi `save()`, mỗi lần chèn đơn hàng UUID lại chạy thừa một câu `SELECT`, hay đọc cùng một dòng hai lần chỉ thấy đúng một câu SQL. Tất cả đều bắt nguồn từ một cơ chế lõi duy nhất: **persistence context**.

*(Đã quen cấu trúc `@Entity` và `JpaRepository`? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng sang Mục 2–3 để xem sơ đồ dirty checking, cách `save()` chọn `persist`/`merge`, batch insert bằng `SEQUENCE` và Checklist Review PR.)*

## 1. Tổng quan: bài toán và bản chất của Spring Data JPA

### 1.1 Vấn đề thực tế

Phiên bản đầu tiên của `order-service` tại **ShopNow** viết bằng JDBC thuần: mỗi bảng tốn hàng chục dòng boilerplate mở connection, gán tham số `PreparedStatement`, map từng cột `ResultSet` và đóng tài nguyên; thêm một cột mới vào bảng `orders` phải rà sửa SQL ở năm nơi.

Khi chuyển sang Spring Data JPA, lượng code giảm rõ rệt nhưng đội lại đụng ngay ba hiện tượng bất ngờ:

- **Dữ liệu tự bị sửa dù không gọi `save()`:** một hàm tính thử giá giảm tạm trên `order.setTotalVnd(...)` trong luồng có `@Transactional` vô tình ghi đè luôn số tiền thật xuống database.
- **Một lần `save()` đẻ thêm một câu `SELECT`:** bảng `payments` dùng UUID tự sinh trong code Java; log SQL cho thấy trước mỗi câu `INSERT`, Hibernate đều chạy thêm một câu `SELECT ... WHERE id = ?`.
- **Job nhập 50.000 đơn từ đối tác chạy mất 40 phút và ngốn sạch heap:** dù đã bật `hibernate.jdbc.batch_size=50`, Hibernate vẫn bắn 50.000 câu `INSERT` rời rạc và giữ toàn bộ 50.000 entity trong RAM tới tận lúc commit (số liệu minh hoạ).

### 1.2 JPA, Hibernate, Spring Data JPA và vị trí trong hệ thống

Đừng gộp ba cái tên này làm một — chúng xếp thành ba tầng tách biệt trên nền **ORM** (Object-Relational Mapping — ánh xạ giữa class/field Java và bảng/cột database):

- **JPA (Jakarta Persistence API):** bản **đặc tả** chuẩn định nghĩa các annotation (`@Entity`, `@Id`) và interface `EntityManager`; bản thân JPA không chứa code chạy.
- **Hibernate:** **cài đặt** phổ biến nhất của JPA — thành phần thật sự sinh SQL, giữ cache cấp 1 và theo dõi thay đổi field.
- **Spring Data JPA:** lớp tiện ích trên cùng tự sinh proxy cài đặt cho interface `OrderRepository extends JpaRepository<Order, Long>` (kể cả sinh query từ tên method như `findByCustomerIdAndStatus`).

```text
OrderService --> OrderRepository (proxy Spring Data JPA)
                       |
                 EntityManager (đặc tả JPA)
                       |
             Persistence Context (Hibernate: Map<ID, Entity> + snapshot)
                       |  sinh SQL khi flush
                   JDBC --> HikariCP --> PostgreSQL
```

Trái tim của toàn bộ luồng này là **persistence context** — tập hợp các entity đang được Hibernate quản lý trong phạm vi một transaction. Hãy hình dung nó như **bàn làm việc** của kế toán: cần hồ sơ nào thì lấy từ tủ (database) đặt lên bàn; cần lại đúng hồ sơ đó thì dùng ngay bản trên bàn không ra tủ nữa; mọi vết sửa trên giấy đều giữ tại bàn và chỉ đồng bộ lại vào tủ khi kết thúc phiên (hoặc ngay trước khi chạy một truy vấn cần số liệu mới nhất).

Spring Data JPA phát huy sức mạnh nhất trong bốn tình huống: CRUD nghiệp vụ trên mô hình domain (đơn hàng, giỏ hàng), quản lý đồ thị quan hệ cha–con, sinh query an toàn không phụ thuộc cú pháp SQL từng hãng, và tự động theo dõi thay đổi trong transaction.

## 2. Kiến trúc và cơ chế hoạt động

Mô hình tư duy quan trọng nhất khi làm việc với JPA: **bên trong một transaction, bạn thao tác trên object trong persistence context chứ không thao tác trực tiếp lên bảng**. Mọi câu `INSERT`, `UPDATE`, `DELETE` chỉ là hệ quả được Hibernate sinh ra khi **flush** (đồng bộ bộ nhớ xuống database).

| Khái niệm | Bản chất kỹ thuật | Điểm cần nhớ trong Spring Boot |
|---|---|---|
| **Persistence context** | Cache cấp 1 gắn theo transaction, đảm bảo mỗi ID chỉ có 1 instance Java | Gắn theo `@Transactional` ngoài cùng qua `ThreadLocal` |
| **Dirty checking** | So sánh từng field của entity managed với bản chụp (snapshot) lúc nạp | Không cần gọi `save()` để update entity đã nạp |
| **Flush** | Đẩy các câu SQL chờ xuống database (chưa commit) | Mặc định `FlushMode.AUTO`: chạy trước commit và trước JPQL query liên quan |
| **`save()`** | Gọi `em.persist()` nếu `isNew == true`, ngược lại gọi `em.merge()` | ID tự gán (UUID) làm `isNew == false` → `merge()` sinh `SELECT` thừa |

### 2.1 Bốn trạng thái của entity

Mọi entity trong vòng đời JPA luôn ở đúng một trong bốn trạng thái sau:

```text
           new Order()
               |
          [TRANSIENT]
               | persist() / save() entity mới
               v
  find() -> [MANAGED] --remove()--> [REMOVED] --flush--> DELETE
               |   ^
 tx kết thúc,  |   | merge() / save() entity đã có ID
 clear()       v   |
          [DETACHED]
```

- **Transient:** object vừa `new`, chưa có bản ghi nào trong database và Hibernate chưa theo dõi. Gọi `persist()` chuyển nó sang **managed**; câu `INSERT` thường đợi tới lúc flush mới chạy (riêng với `GenerationType.IDENTITY`, Hibernate buộc phải chạy `INSERT` ngay lập tức để lấy ID do database sinh).
- **Managed:** đang nằm trong persistence context, mọi thay đổi trên field đều được ghi nhận.
- **Detached:** persistence context đã đóng (hết transaction) hoặc đã bị gọi `clear()`/`detach()`. Object vẫn còn trên heap Java nhưng sửa field trên nó hoàn toàn không ảnh hưởng database. Gọi `merge(detached)` sẽ chép trạng thái vào một **instance managed khác** và trả về instance đó — object bạn truyền vào vẫn là detached.
- **Removed:** đã gọi `remove()`, Hibernate sẽ phát câu `DELETE` khi flush.

### 2.2 Persistence context, dirty checking và thời điểm flush

Sơ đồ dưới đây theo dõi chính xác cách Hibernate xử lý cache cấp 1, lưu snapshot, tự phát hiện thay đổi (**dirty checking**) và quyết định thời điểm **flush** trong một transaction:

```flow
title: Cache cấp 1, dirty checking và flush trong một transaction
actors: OrderService, PersistenceContext, Hibernate, PostgreSQL
OrderService -> PersistenceContext: findById(1L) lần 1 | Chưa có trong cache cấp 1.
PersistenceContext -> PostgreSQL: SELECT * FROM orders WHERE id = 1
PostgreSQL --> PersistenceContext: dòng dữ liệu (status = NEW)
PersistenceContext -> PersistenceContext: lưu Order#1 + chụp snapshot gốc | Mỗi ID đúng 1 instance Java.
OrderService -> PersistenceContext: findById(1L) lần 2 | Trả ngay cùng instance, KHÔNG chạy SQL.
OrderService -> OrderService: order.markPaid() | Chỉ đổi field trên RAM, chưa có SQL.
OrderService -> PersistenceContext: kết thúc method -> chuẩn bị commit
PersistenceContext -> Hibernate: flush -> so Order#1 với snapshot | Phát hiện field status đổi.
Hibernate -> PostgreSQL: UPDATE orders SET status='PAID' WHERE id=1
Hibernate -> PostgreSQL: COMMIT | Đóng persistence context; Order#1 thành detached.
```

Từ cơ chế này rút ra ba điểm ảnh hưởng trực tiếp tới hiệu năng và độ đúng của code production:

1. **Một ID, đúng một instance Java:** dù bạn nạp `Order#1` qua `findById`, qua một câu JPQL hay đi từ `OrderLine.getOrder()` trong cùng transaction, tất cả đều trỏ tới cùng một object. Sửa ở một chỗ thì mọi chỗ khác trong transaction thấy ngay.
2. **Chi phí bộ nhớ và CPU của snapshot tỷ lệ thuận với số entity managed:** nạp 200.000 entity trong một transaction nghĩa là Hibernate phải giữ 200.000 entity cộng 200.000 snapshot; tới lúc flush nó duyệt từng field của từng entity để so sánh. Với job batch lớn, bắt buộc phải `flush()` và `clear()` theo từng lô.
3. **`@Transactional(readOnly = true)` bỏ qua hoàn toàn bước chụp snapshot và dirty checking:** Spring đặt session Hibernate sang chế độ chỉ đọc (`FlushMode.MANUAL`), không tạo snapshot và không bao giờ tự flush — vừa giảm một nửa áp lực heap, vừa ngăn bug ghi đè dữ liệu ngoài ý muốn.

Ngoài thời điểm ngay trước commit, ở chế độ mặc định (`FlushMode.AUTO`), Hibernate còn tự flush **trước khi chạy một câu query JPQL/HQL** có khả năng bị ảnh hưởng bởi các thay đổi đang chờ trong persistence context (ví dụ bạn vừa sửa `order.markPaid()` rồi ngay sau đó query `findByStatus(PAID)`). Lưu ý rằng gọi `entityManager.flush()` thủ công chỉ đẩy SQL xuống database chứ **không commit** — nếu sau đó ném `RuntimeException`, database vẫn rollback bình thường.

### 2.3 Bên trong `save()`: `persist` hay `merge` và chiến lược sinh ID

Rất nhiều dev tưởng `JpaRepository.save()` là lệnh "lưu hoặc cập nhật thẳng xuống DB". Thực tế, cài đặt trong `SimpleJpaRepository` chỉ làm một phép rẽ nhánh dựa trên `entityInformation.isNew(entity)`:

- Mặc định, entity được coi là **mới** nếu ID là `null` (hoặc `0` với kiểu nguyên thuỷ), hoặc nếu entity có field `@Version` kiểu wrapper thì khi version là `null`.
- Nếu mới → gọi `em.persist(entity)` và trả về chính object đó.
- Nếu không mới → gọi `em.merge(entity)` và **trả về instance managed mới** do Hibernate tạo/tải.

Sơ đồ dưới đây giải thích vì sao entity dùng UUID tự gán lại phát sinh một câu `SELECT` thừa mỗi lần tạo mới:

```flow
title: Vì sao save() với UUID tự gán chạy thừa một câu SELECT trước INSERT
actors: PaymentService, SimpleJpaRepository, EntityManager, PostgreSQL
PaymentService -> SimpleJpaRepository: save(new Payment("uuid-01")) | ID đã có sẵn, khác null.
SimpleJpaRepository -> SimpleJpaRepository: isNew(entity)? -> false | Không có @Version và không implement Persistable.
SimpleJpaRepository -> EntityManager: em.merge(payment) | Tưởng là entity detached cần cập nhật!
EntityManager -> PostgreSQL: SELECT * FROM payments WHERE id='uuid-01' | Câu SELECT thừa!
PostgreSQL --> EntityManager: 0 dòng (chưa tồn tại)
EntityManager -> EntityManager: tạo bản copy managed mới | Object truyền vào vẫn là detached!
EntityManager -> PostgreSQL: INSERT INTO payments (id, ...) VALUES ('uuid-01', ...) | Chạy khi flush.
SimpleJpaRepository --> PaymentService: trả về bản copy managed
note: Sửa bằng cách implement Persistable<ID> (hoặc thêm @Version) để isNew() trả true -> đi thẳng persist()
```

Chiến lược sinh khoá chính còn quyết định Hibernate có gom được nhiều câu `INSERT` thành một lô (**JDBC batch**) hay không:

| Chiến lược `@GeneratedValue` | Cách lấy ID | Có gom JDBC batch `INSERT` được không? |
|---|---|---|
| `IDENTITY` (`bigserial`, auto-increment) | Database sinh khi chèn dòng | **Không** — Hibernate buộc chạy từng câu `INSERT` ngay lập tức để lấy ID |
| `SEQUENCE` (`allocationSize = 50`) | Gọi sequence trước 1 lần để lấy dải 50 ID | **Có** — gom 50 câu `INSERT` trong 1 round-trip |
| Tự gán trong code (UUID/ULID) | Ứng dụng sinh trước | **Có**, với điều kiện tránh được `merge()` (dùng `Persistable`/`@Version`) |

Với job nhập 50.000 đơn hàng, `IDENTITY` tương đương 50.000 round-trip mạng tới PostgreSQL, còn `SEQUENCE` kèm `batch_size = 50` rút xuống chỉ còn khoảng 1.000 round-trip.

### 2.4 Cách Spring Data sinh cài đặt repository lúc khởi động

Khi bạn chỉ viết `interface OrderRepository extends JpaRepository<Order, Long>`, lúc ứng dụng khởi động Spring Data thực hiện bốn bước:

1. Quét các interface kế thừa `Repository` (theo package của `@SpringBootApplication` hoặc `@EnableJpaRepositories`).
2. Tạo một **proxy** bọc `SimpleJpaRepository` để phục vụ các method có sẵn (`save`, `findById`, `findAll`).
3. Phân tích và **kiểm tra ngay lúc startup** mọi method tự khai báo: kiểm tra cú pháp JPQL trong `@Query`, và tách tên derived method (như `findByCustomerIdAndStatus` với các từ khoá `And`, `Or`, `Between`, `In`, `Like`, `StartingWith`, `OrderBy...Desc`, `Top10`) để đối chiếu với tên field của entity. Nếu gõ nhầm tên field (`customerID`), ứng dụng fail-fast ngay lúc deploy thay vì đợi tới khi khách bấm nút.
4. Lúc runtime, proxy gắn tham số thật và thực thi query đã chuẩn bị.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Entity đóng gói nghiệp vụ và cập nhật không cần `save()`

Entity `Order` dưới đây dùng constructor không tham số `protected` dành riêng cho Hibernate, bỏ các setter bừa bãi để mọi thay đổi trạng thái đi qua method nghiệp vụ `markPaid()`, và dùng `SEQUENCE` để sẵn sàng cho batch insert:

```java
@Entity
@Table(name = "orders")
public class Order {
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "orders_seq")
    @SequenceGenerator(name = "orders_seq", sequenceName = "orders_seq", allocationSize = 50)
    private Long id;

    private Long customerId;

    @Enumerated(EnumType.STRING)
    private OrderStatus status = OrderStatus.NEW;

    private long totalVnd;

    protected Order() {} // bắt buộc cho proxy/reflection của Hibernate

    public Order(Long customerId, long totalVnd) {
        this.customerId = customerId;
        this.totalVnd = totalVnd;
    }

    public void markPaid() {
        if (status != OrderStatus.NEW) {
            throw new IllegalStateException("Đơn không ở trạng thái NEW");
        }
        this.status = OrderStatus.PAID;
    }

    public Long getId() { return id; }
    public OrderStatus getStatus() { return status; }
}
```

Khi cập nhật đơn đã tồn tại bên trong `@Transactional`, bạn chỉ cần gọi `order.markPaid()` — tuyệt đối không cần gọi thừa `orders.save(order)`:

```java
@Transactional
public void confirmPayment(Long orderId) {
    Order order = orders.findById(orderId)
            .orElseThrow(() -> new OrderNotFoundException(orderId));
    order.markPaid(); // dirty checking tự sinh UPDATE khi flush trước commit
}
```

Ở môi trường dev, hãy tắt `show-sql` (vốn in thẳng ra `System.out` không qua logger) và bật logger SQL chuẩn của **Hibernate 6** (Spring Boot 3.x) để quan sát cả câu SQL lẫn tham số được bind:

```yaml
spring:
  jpa:
    show-sql: false
logging:
  level:
    org.hibernate.SQL: debug
    org.hibernate.orm.jdbc.bind: trace # in giá trị tham số (Hibernate 6)
```

### 3.2 Tránh `SELECT` thừa cho UUID bằng `Persistable` và quy tắc dùng kết quả `save()`

Với entity dùng ID tự sinh (như mã giao dịch UUID), cài đặt `Persistable<ID>` để báo rõ cho Spring Data biết object nào mới tạo, giúp `save()` đi thẳng vào `em.persist()` mà không chạy `SELECT`:

```java
@Entity
@Table(name = "payments")
public class Payment implements Persistable<String> {
    @Id
    private String id;

    @Transient
    private boolean isNew = true;

    protected Payment() {}

    public Payment(String id) {
        this.id = id;
    }

    @Override
    public String getId() { return id; }

    @Override
    public boolean isNew() { return isNew; }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false; // sau khi nạp từ DB hoặc vừa insert xong thì không còn mới
    }
}
```

Một lựa chọn gọn hơn nếu bảng đã cần optimistic locking là thêm `@Version private Long version;` (kiểu wrapper `Long`, không dùng `long` nguyên thuỷ) — khi `version == null`, Spring Data tự hiểu là entity mới.

Ngoài ra, bất cứ khi nào bạn gọi `save()` (đặc biệt với entity detached), **luôn dùng lại giá trị trả về**:

```java
Order detached = incomingOrder;
Order managed = orders.save(detached); // merge trả về instance managed KHÁC
managed.markPaid();                    // được dirty checking ghi xuống DB
detached.markPaid();                   // vô tác dụng — object này vẫn là detached!
```

### 3.3 Nhập 50.000 đơn bằng `SEQUENCE` + batch insert và cập nhật hàng loạt `@Modifying`

Để nhập 50.000 đơn từ đối tác trong vài giây thay vì 40 phút, kết hợp đủ 3 mảnh ghép: sequence có `INCREMENT BY` khớp `allocationSize = 50`, cấu hình batch của Hibernate + driver PostgreSQL (`reWriteBatchedInserts=true`), và gọi `flush()` + `clear()` sau mỗi lô để giải phóng persistence context:

```sql
CREATE SEQUENCE orders_seq INCREMENT BY 50; -- PHẢI khớp allocationSize = 50
```

```yaml
spring:
  datasource:
    url: jdbc:postgresql://db:5432/shopnow?reWriteBatchedInserts=true
  jpa:
    properties:
      hibernate:
        jdbc.batch_size: 50
        order_inserts: true
        order_updates: true
```

```java
@Transactional
public void importBatch(List<PartnerOrder> rows) {
    for (int i = 0; i < rows.size(); i++) {
        orders.save(toOrder(rows.get(i)));
        if ((i + 1) % 50 == 0) {
            entityManager.flush(); // đẩy lô 50 INSERT xuống DB
            entityManager.clear(); // giải phóng entity & snapshot khỏi heap
        }
    }
}
```

Kiểm chứng batch thật sự chạy bằng cách bật `hibernate.generate_statistics=true` ở môi trường test/staging: dòng log `JDBC batches executed` phải xấp xỉ `số entity / 50`.

Còn với tác vụ **cập nhật hàng loạt** (ví dụ huỷ toàn bộ đơn `NEW` quá 24 giờ), không bao giờ nạp entity lên vòng lặp rồi sửa — hãy dùng `@Modifying` để chạy đúng 1 câu SQL trên database:

```java
public interface OrderRepository extends JpaRepository<Order, Long> {
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Order o set o.status = :to where o.status = :from and o.createdAt < :cutoff")
    int changeStatusBefore(@Param("from") OrderStatus from,
                           @Param("to") OrderStatus to,
                           @Param("cutoff") Instant cutoff);
}
```

Lưu ý hai điểm sống còn của `@Modifying`: câu `UPDATE` chạy thẳng xuống DB và **bỏ qua persistence context**, nên cần `flushAutomatically = true` (đẩy thay đổi chờ trước khi chạy) và `clearAutomatically = true` (xoá cache cũ sau khi chạy). Đồng thời nó **không kích hoạt** `@PreUpdate`, JPA auditing hay tăng `@Version`; với bảng hàng chục triệu dòng, nên chia theo khoảng ID để tránh khoá bảng lâu.

### 3.4 Kiểm chứng bằng `@DataJpaTest` và Hibernate Statistics

Viết một test ngắn để khoá chặt hai hành vi: `Payment` (dùng `Persistable`) chèn mới chỉ tốn đúng 1 câu SQL (không có `SELECT` thừa), và `Order` tự cập nhật qua dirty checking mà không cần `save()`:

```java
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class PersistenceContextBehaviorTest {
    @Autowired PaymentRepository payments;
    @Autowired OrderRepository orders;
    @Autowired TestEntityManager tem;

    @Test
    void persistableUuidInsertsWithoutExtraSelect() {
        Statistics stats = tem.getEntityManager().getEntityManagerFactory()
                .unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        payments.save(new Payment(UUID.randomUUID().toString()));
        tem.flush();

        assertThat(stats.getPrepareStatementCount()).isEqualTo(1); // chỉ INSERT, không SELECT
    }

    @Test
    void dirtyCheckingUpdatesManagedEntityWithoutSave() {
        Order saved = tem.persistAndFlush(new Order(42L, 250_000));
        tem.clear();

        Order managed = orders.findById(saved.getId()).orElseThrow();
        managed.markPaid();
        tem.flush();
        tem.clear();

        assertThat(orders.findById(saved.getId()).orElseThrow().getStatus())
                .isEqualTo(OrderStatus.PAID);
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Ghi dữ liệu ngoài ý muốn khi sửa entity managed để tính tạm

- **Triệu chứng:** Dữ liệu trong database bị thay đổi âm thầm ở một API đáng lẽ chỉ để xem hoặc ước tính giá.
- **Nguyên nhân:** Code sửa trực tiếp field trên entity managed (ví dụ `order.applyTempPromo(...)` để hiển thị preview) bên trong method `@Transactional` (mặc định `readOnly = false`); khi kết thúc method, dirty checking tự động sinh `UPDATE`.
- **Cách phát hiện:** Bật `org.hibernate.SQL: debug` khi chạy test/dev — thấy câu `UPDATE` xuất hiện trong luồng chỉ đọc.
- **Cách sửa:** Không bao giờ dùng entity làm biến tính toán tạm (tính trên DTO/record riêng), và luôn đánh dấu `@Transactional(readOnly = true)` cho các method chỉ đọc.

### 4.2 Sửa entity detached hoặc quên lấy giá trị trả về của `save()`

- **Triệu chứng:** Code chạy không lỗi gì nhưng thay đổi "bốc hơi", kiểm tra lại DB vẫn là giá trị cũ.
- **Nguyên nhân:** Sửa field của entity sau khi transaction đã đóng (đã thành detached), hoặc gọi `orders.save(detached)` rồi tiếp tục sửa trên biến `detached` thay vì biến managed trả về từ `save()`.
- **Cách phát hiện:** Log SQL không hề có câu `UPDATE` nào sau thao tác sửa field.
- **Cách sửa:** Đảm bảo thao tác sửa diễn ra trên entity managed bên trong `@Transactional`, và luôn gán lại `entity = repo.save(entity)`.

### 4.3 `equals`/`hashCode` tính theo ID tự sinh làm entity "biến mất" khỏi `HashSet`

- **Triệu chứng:** Thêm entity mới vào `HashSet`, gọi `save()`/`persist()`, sau đó `set.contains(entity)` trả về `false` hoặc tạo ra phần tử trùng trong collection.
- **Nguyên nhân:** Trước `persist`, `id == null` nên `hashCode()` trả một giá trị; sau `persist`, `id` được gán số mới làm `hashCode()` đổi, khiến object nằm sai bucket trong `HashSet` (xem thêm [Lớp Object, equals/hashCode](java-core-essentials)).
- **Cách phát hiện:** Viết unit test thêm entity transient vào `Set`, gán ID/persist rồi assert `contains()`; hoặc kiểm tra bằng EqualsVerifier.
- **Cách sửa:** Dùng business key bất biến (như `sku`, `orderCode`) để tính `equals`/`hashCode`; nếu không có business key, cho `hashCode()` trả hằng số cố định theo class (`getClass().hashCode()` hoặc `HibernateProxy` effective class) và `equals()` chỉ so ID khi `id != null`.

### 4.4 Dùng `IDENTITY` hoặc quên `clear()` khiến batch job chậm và OOM

- **Triệu chứng:** Job nhập dữ liệu lớn chạy chậm dần theo thời gian, log thống kê cho thấy số JDBC batch bằng đúng số dòng, cuối cùng văng `OutOfMemoryError: Java heap space`.
- **Nguyên nhân:** `GenerationType.IDENTITY` vô hiệu hoá hoàn toàn JDBC batch insert của Hibernate; đồng thời giữ hàng trăm nghìn entity trong một transaction mà không `flush()` + `clear()` khiến persistence context và snapshot phình kín heap.
- **Cách phát hiện:** Bật `hibernate.generate_statistics=true` xem `JDBC batches executed`, kết hợp heap dump thấy `StatefulPersistenceContext` chiếm phần lớn RAM.
- **Cách sửa:** Chuyển sang `SEQUENCE` (`allocationSize = 50` khớp `INCREMENT BY 50`), bật `hibernate.jdbc.batch_size`, và gọi `flush()` + `clear()` sau mỗi lô (hoặc chuyển thẳng sang `JdbcTemplate.batchUpdate` cho ETL thuần).

:::pitfall Đừng để `GenerationType.IDENTITY` cho bảng cần ghi theo lô lớn
Với `IDENTITY`, Hibernate buộc phải chạy ngay từng câu `INSERT` tại thời điểm `persist()` để lấy ID về đưa vào persistence context — cấu hình `hibernate.jdbc.batch_size` bị bỏ qua hoàn toàn. Trên PostgreSQL, `SEQUENCE` với `allocationSize = 50` + `reWriteBatchedInserts=true` thường là lựa chọn tốt hơn hẳn.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh các công cụ truy cập database trong hệ sinh thái Spring:**

| Công cụ | Ưu điểm | Nhược điểm | Phù hợp nhất khi |
|---|---|---|---|
| **JDBC thuần** | Kiểm soát tuyệt đối, không phụ thuộc | Quá nhiều boilerplate, dễ rò connection | Gần như không dùng trong Spring Boot |
| **`JdbcClient` / `JdbcTemplate`** | SQL tường minh, nhanh, không chi phí persistence context | Tự viết SQL, không có dirty checking | Báo cáo phức tạp, cập nhật nguyên tử, ETL/batch |
| **Spring Data JPA** | Ít code CRUD, dirty checking, mô hình hoá aggregate | Hành vi ngầm, dễ dính N+1 nếu thiếu cẩn trọng | Nghiệp vụ CRUD có luật domain & quan hệ |
| **jOOQ** | SQL type-safe lúc biên dịch, mạnh với query động phức tạp | Cần bước sinh code từ schema | Dự án nặng truy vấn SQL phức tạp |

**Khi nào KHÔNG nên dùng JPA:**
- **Báo cáo tổng hợp nhiều bảng (`GROUP BY`, window function, CTE):** tải entity vào persistence context vừa thừa vừa chậm — dùng [JdbcClient](spring-jdbc-client) hoặc projection.
- **Xử lý ETL / cập nhật hàng triệu dòng theo lô:** dùng SQL trực tiếp hoặc `@Modifying` chia lô thay vì nạp entity lên RAM.
- **Truy vấn tận dụng sâu tính năng riêng của PostgreSQL** (`JSONB`, `ON CONFLICT`, `FOR UPDATE SKIP LOCKED`): SQL thuần rõ ràng và dễ tối ưu hơn nhiều.

Cây quyết định nhanh khi chọn cách làm việc với DB:

```text
Thao tác ghi nghiệp vụ trên aggregate (đơn hàng, giỏ hàng)?
  └─ Có -> Spring Data JPA (SEQUENCE nếu có batch, Persistable nếu UUID)
Màn hình danh sách chỉ đọc vài cột?
  └─ Có -> Projection / DTO + @Transactional(readOnly = true)
Báo cáo GROUP BY / window function / tính năng riêng DB?
  └─ Có -> JdbcClient / Native SQL
Cập nhật hoặc nhập hàng trăm nghìn dòng?
  └─ Có -> @Modifying chia lô hoặc JdbcTemplate.batchUpdate
```

## 6. Checklist áp dụng và Review PR

- **Có gọi thừa `repo.save(entity)` cho entity đã nạp trong cùng `@Transactional` không?** Xoá đi nếu không cần, tránh hiểu nhầm luồng dirty checking.
- **Entity dùng ID tự gán (UUID) đã implement `Persistable` hoặc có `@Version` chưa?** Kiểm tra log SQL đảm bảo không có `SELECT` thừa trước mỗi `INSERT`.
- **Nếu có gọi `save()` trên entity detached, code có dùng giá trị trả về không?** Tránh sửa tiếp trên biến đầu vào.
- **Luồng chỉ đọc đã gắn `@Transactional(readOnly = true)` chưa?** Đảm bảo không sửa field nào của entity managed để tính toán tạm.
- **Entity có dùng `@Data` của Lombok hay `equals`/`hashCode` phụ thuộc ID tự sinh không?** Tuyệt đối tránh `@Data` trên `@Entity`.
- **Có vòng lặp nạp/lưu hàng nghìn entity trong một transaction không?** Kiểm tra chiến lược ID (`SEQUENCE`), `flush()`/`clear()` theo lô, hoặc chuyển sang `@Modifying`/JDBC batch.

## 7. Góc phỏng vấn

:::interview "Persistence context là gì? Giải thích 4 trạng thái entity và cơ chế dirty checking."
- **Persistence context** là tập hợp các entity đang được Hibernate theo dõi trong phạm vi một transaction, hoạt động như **cache cấp 1** và đảm bảo mỗi ID chỉ ánh xạ tới đúng một instance Java.
- **4 trạng thái entity:** **transient** (mới `new`), **managed** (đang được theo dõi), **detached** (persistence context đã đóng hoặc `clear()`), **removed** (đánh dấu xoá, sẽ `DELETE` khi flush).
- **Dirty checking:** khi nạp entity, Hibernate lưu một ảnh chụp (snapshot) giá trị gốc; tới lúc **flush**, nó so sánh field hiện tại với snapshot và tự động sinh câu `UPDATE` cho phần thay đổi. Vì vậy sửa entity managed bên trong `@Transactional` không cần gọi `save()`.

**Follow-up hay gặp:**
- *"Khi nào Hibernate flush trước khi commit?"* → Ở `FlushMode.AUTO` (mặc định), Hibernate flush trước khi chạy một câu query JPQL/HQL có thể bị ảnh hưởng bởi thay đổi đang chờ trong persistence context, hoặc khi code gọi `entityManager.flush()` thủ công (lưu ý `flush` không commit).
- *"Xử lý 1 triệu bản ghi trong một transaction thì persistence context gặp vấn đề gì?"* → Mọi entity cùng snapshot của nó tích tụ trong heap gây OOM, và mỗi lần flush Hibernate phải duyệt so sánh toàn bộ 1 triệu entity khiến tốc độ tụt thảm hại. Phải chia lô gọi `flush()` + `clear()`, hoặc dùng `@Modifying`/JDBC batch.
- *"`@Transactional(readOnly = true)` thay đổi gì bên dưới Hibernate?"* → Hibernate đặt session sang read-only và `FlushMode.MANUAL`: không chụp snapshot, không dirty checking, không tự flush — giảm bộ nhớ/CPU và tránh ghi đè ngoài ý muốn.

**Bị trừ điểm:** nói "phải gọi `save()` mới update được entity đã nạp", hoặc sửa entity detached sau khi hết transaction mà tưởng đã lưu.
:::

:::interview "`save()` của Spring Data JPA thực sự làm gì (`persist` hay `merge`)?"
Trong `SimpleJpaRepository`, `save(entity)` kiểm tra `entityInformation.isNew(entity)` (mặc định: ID là `null`/`0`, hoặc field `@Version` là `null`):
- Nếu mới → gọi `em.persist(entity)` và trả về chính object đó.
- Nếu không mới → gọi `em.merge(entity)`, chép trạng thái vào một instance managed khác và **trả về instance mới đó** (object truyền vào vẫn detached).

Vì vậy phải luôn dùng giá trị trả về của `save()`. Với entity tự gán UUID, ID khác `null` nên `save()` gọi `merge()`, sinh thêm một câu `SELECT` thừa trước `INSERT`; khắc phục bằng cách implement `Persistable<ID>` (đổi cờ `isNew = false` trong `@PostLoad`/`@PostPersist`) hoặc dùng `@Version` kiểu wrapper.

**Follow-up hay gặp:**
- *"Vì sao `GenerationType.IDENTITY` không batch insert được?"* → Vì ID do database sinh lúc chạy `INSERT`, Hibernate bắt buộc phải thực thi ngay từng câu `INSERT` tại lúc `persist()` để có ID đưa vào persistence context nên không thể gom lô; chuyển sang `SEQUENCE` với `allocationSize` khớp `INCREMENT BY` sẽ bật lại được JDBC batch.
- *"`merge()` khác `persist()` ở điểm cốt lõi nào?"* → `persist()` đưa trực tiếp object truyền vào thành managed (chỉ dùng cho transient); `merge()` dùng cho detached, nạp hoặc tạo bản copy managed và giữ nguyên object truyền vào ở trạng thái detached.

**Bị trừ điểm:** dùng tiếp biến truyền vào `save()` thay vì giá trị trả về, hoặc không giải thích được nguồn gốc câu `SELECT` thừa khi dùng UUID.
:::

## Key takeaways

- JPA là đặc tả, Hibernate là cài đặt sinh SQL, còn Spring Data JPA tạo proxy repository kiểm tra query ngay lúc startup.
- Persistence context là cache cấp 1 gắn theo transaction, đảm bảo mỗi ID một instance Java và giữ snapshot để dirty checking.
- Dirty checking tự sinh `UPDATE` khi flush nên sửa entity managed không cần `save()`, nhưng luồng đọc phải dùng `readOnly = true` hoặc DTO.
- `save()` gọi `persist()` khi mới và `merge()` khi cũ; luôn dùng giá trị trả về, và dùng `Persistable`/`@Version` để tránh `SELECT` thừa với UUID.
- `GenerationType.IDENTITY` tắt JDBC batch insert; với batch lớn hãy dùng `SEQUENCE` (`allocationSize` khớp `INCREMENT BY`) kèm `flush()` + `clear()`.
- Cập nhật hàng loạt dùng `@Modifying(clearAutomatically = true, flushAutomatically = true)` và lưu ý nó bỏ qua callback cũng như `@Version`.
