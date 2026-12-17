---
id: art-spring-data-jpa-performance
slug: spring-data-jpa-performance
title: "Hiệu năng Spring Data JPA: LAZY/EAGER, N+1, Open Session in View và phân trang"
summary: "Chẩn đoán và xử lý tận gốc lỗi hiệu năng JPA: N+1 ẩn trong mapper/Jackson, LAZY/EAGER, tắt Open Session in View, phân trang an toàn không dính OOM với JOIN FETCH, keyset pagination, projection và giám sát production."
topic: spring
subtopic: "Data JPA"
level: advanced
readTimeMin: 24
tags: [jpa, hibernate, n-plus-one, lazy-loading, open-session-in-view, entitygraph, pagination, projection]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-22, q-spring-23, q-spring-24]
relatedArticles: [spring-data-jpa-basics, spring-transactional, spring-data-jpa-relationships, spring-data-jpa-queries, spring-batch]
---

Phần lớn sự cố hiệu năng của service Spring Boot không phải do PostgreSQL yếu, mà do **số lượng và hình dạng các câu SQL Hibernate âm thầm sinh ra**: một trang lịch sử 20 đơn hàng bắn 41 câu `SELECT`, một màn hình phân trang tải cả bảng hàng trăm nghìn dòng vào RAM gây OOM, hay một API giữ chặt connection HikariCP suốt lúc Jackson đang serialize JSON. Ở cấp Senior, bạn cần đọc được SQL sinh ra, hiểu cơ chế bên dưới Hibernate và khoá chặn N+1 ngay từ CI thay vì đợi production chậm rồi mới đi mò.

*(Đã biết khái niệm N+1 và LAZY/EAGER? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem sơ đồ OSIV, phân trang `JOIN FETCH`, Keyset/Stream export, test chặn N+1 trong CI và vận hành production.)*

## 1. Bài toán thực tế và bản chất của hiệu năng JPA

### 1.1 Nỗi đau trong codebase: 41 câu SQL và cảnh báo OOM trên một màn hình

Màn hình "Lịch sử đơn hàng" của **ShopNow** hiển thị 20 đơn gần nhất kèm tên khách hàng và số lượng sản phẩm. Nhìn 20 dòng code rất phổ biến sau — không có dòng nào báo lỗi biên dịch, chạy trên máy dev với 5 đơn vẫn mượt 15 ms:

```java
// TRƯỚC KHI SỬA: @ManyToOne mặc định EAGER, trả Entity ra Controller, JOIN FETCH + Pageable
@Entity
public class Order {
    @ManyToOne // mặc định JPA là EAGER!
    private Customer customer;

    @OneToMany(mappedBy = "order") // mặc định LAZY
    private List<OrderLine> lines = new ArrayList<>();
}

@GetMapping("/orders")
public Page<Order> history(@RequestParam Long customerId, Pageable pageable) {
    // 1. N+1 ẩn khi Jackson gọi o.getLines() trên 20 đơn (chạy nhờ OSIV đang bật!)
    return orderRepository.findByCustomerId(customerId, pageable);
}

// 2. Cố "sửa" N+1 bằng JOIN FETCH collection + Pageable -> Hibernate phân trang trên RAM!
@Query("select o from Order o join fetch o.lines where o.customer.id = :cid")
Page<Order> findWithLines(@Param("cid") Long customerId, Pageable pageable);
```

Khi lên production với vài trăm nghìn đơn, bốn vấn đề nổ đồng thời:

- **41 câu `SELECT` cho 1 request (N+1):** API mất 1,2 giây (số liệu minh hoạ) gồm 1 câu lấy 20 đơn, 20 câu lấy `customer` và 20 câu lấy `lines`.
- **Đổi sang `EAGER` làm chậm dây chuyền:** sửa quan hệ thành `EAGER` khiến cả màn hình chỉ cần `order.status` cũng kéo theo toàn bộ `lines`, `product` và đánh giá sản phẩm.
- **`LazyInitializationException` và cái bẫy OSIV:** chuyển sang map DTO ngoài transaction làm nổ lỗi; bật mặc định Open Session in View che được lỗi nhưng lại giữ connection qua cả bước render JSON.
- **Tăng vọt RAM ở trang quản trị:** `findWithLines` kèm `Pageable` làm Hibernate in cảnh báo `HHH90003004: applying in memory` và kéo toàn bộ bảng vào heap.

### 1.2 Bản chất và mô hình tư duy

Tối ưu JPA quy về việc kiểm soát đúng **ba trục** cho từng use case: **nạp dữ liệu gì** (Entity đầy đủ hay Projection vài cột), **nạp lúc nào** (`LAZY` hay `EAGER`), và **nạp bằng bao nhiêu câu SQL** (`JOIN FETCH`, `@EntityGraph`, hay batch `IN`).

Hãy coi fetch type khai báo trên `@Entity` chỉ là **giá trị mặc định an toàn (`LAZY`)**; còn nạp cụ thể quan hệ nào là quyền quyết định của **từng query** trong từng use case.

Khi một quan hệ được đặt `FetchType.LAZY`, Hibernate không nạp dữ liệu từ bảng kia mà đặt vào field một **proxy** (`Customer$HibernateProxy$...` — class con sinh lúc chạy chỉ chứa ID) hoặc wrapper (`PersistentBag` cho collection). Lần đầu code chạm vào một getter dữ liệu (như `order.getCustomer().getName()`), proxy dùng **persistence context đang mở** để bắn câu `SELECT`. Nếu transaction đã đóng, nó ném `LazyInitializationException`.

Ba chi tiết thực chiến của proxy LAZY mà Senior cần thuộc lòng:

1. **Gọi `getId()` không chạy SQL:** proxy đã giữ sẵn khoá ngoại trong bộ nhớ nên `order.getCustomer().getId()` miễn phí.
2. **Đừng dùng `getClass() != o.getClass()` trong `equals()`:** proxy có class là `Customer$HibernateProxy`, khác `Customer` thật — hãy dùng `instanceof` (hoặc `Hibernate.unproxy(x)` / `Hibernate.isInitialized(x)` khi cần kiểm tra).
3. **Phía `mappedBy` của `@OneToOne` không thể `LAZY` mặc định:** Hibernate buộc phải query bảng kia để biết nên gán `null` hay proxy (trừ khi bật bytecode enhancement hoặc chuyển sang `@MapsId` một chiều).

## 2. Xử lý tận gốc N+1: `LAZY` mặc định, `@EntityGraph`, `JOIN FETCH` và Batch Fetch

### 2.1 Vì sao N+1 xảy ra (kể cả khi dùng `EAGER`) và cách gom xuống 3 câu SQL

Nhiều dev nghĩ đổi `@ManyToOne` sang `FetchType.EAGER` sẽ hết N+1. Sai hoàn toàn: `EAGER` **không đảm bảo Hibernate dùng `JOIN`**. Khi chạy query JPQL (`select o from Order o where ...`), Hibernate lấy danh sách 20 `Order` trước rồi vẫn bắn thêm các câu `SELECT` riêng lẻ cho từng quan hệ `EAGER` chưa có trong cache cấp 1. Tệ hơn, N+1 rất hay **ẩn trong MapStruct mapper hoặc Jackson** lúc chuyển entity sang JSON.

So sánh trực tiếp hai luồng SQL trên cùng màn hình 20 đơn hàng trong sơ đồ dưới đây:

```flow
title: N+1 (41 câu SQL) vs @EntityGraph + default_batch_fetch_size (3 câu SQL)
actors: OrderService, Hibernate, PostgreSQL
note: Trước khi sửa: 20 đơn, vòng lặp/mapper chạm vào customer và lines
OrderService -> PostgreSQL: Câu 1: SELECT * FROM orders ... LIMIT 20
OrderService -> PostgreSQL: Câu 2..21: SELECT * FROM customers WHERE id = ? (x20 lần) | N+1 trên @ManyToOne.
OrderService -> PostgreSQL: Câu 22..41: SELECT * FROM order_lines WHERE order_id = ? (x20 lần) | N+1 trên @OneToMany.
note: Sau khi sửa: @EntityGraph("customer") + default_batch_fetch_size = 50
OrderService -> Hibernate: findByCustomerId(cid, pageable)
Hibernate -> PostgreSQL: Câu 1: SELECT o.*, c.* FROM orders o LEFT JOIN customers c ... LIMIT 20
Hibernate -> PostgreSQL: Câu 2: SELECT count(*) FROM orders WHERE customer_id = ?
OrderService -> Hibernate: chạm vào order.getLines() của đơn đầu tiên | Gom cả 20 đơn trong persistence context.
Hibernate -> PostgreSQL: Câu 3: SELECT * FROM order_lines WHERE order_id = ANY(?) | 1 câu duy nhất cho cả trang!
```

Cơ chế **batch fetch** (`hibernate.default_batch_fetch_size: 50`) rất đáng bật toàn cục: khi một proxy hoặc collection LAZY được chạm tới, Hibernate quét persistence context, gom tối đa 50 proxy/collection cùng loại đang chờ nạp và tải tất cả bằng đúng **một câu `IN (...)`** (từ **Hibernate 6.3+** trên PostgreSQL được tối ưu thành `= ANY(array)` giúp tái sử dụng query plan).

### 2.2 Refactor (After): `LAZY` mọi nơi, `@EntityGraph` + batch fetch và CI test chặn N+1

Bước 1: luôn khai báo `FetchType.LAZY` tường minh cho mọi `@ManyToOne` (ghi đè mặc định `EAGER`):

```java
@Entity
@Table(name = "orders")
public class Order {
    @ManyToOne(fetch = FetchType.LAZY) // bắt buộc ghi rõ LAZY
    private Customer customer;

    @OneToMany(mappedBy = "order")     // mặc định đã là LAZY
    private List<OrderLine> lines = new ArrayList<>();
}
```

Bước 2: cho màn hình danh sách có phân trang, dùng `@EntityGraph` nạp quan hệ đơn (`customer`, không nhân dòng) kết hợp `default_batch_fetch_size` nạp collection (`lines`):

```java
public interface OrderRepository extends JpaRepository<Order, Long> {
    @EntityGraph(attributePaths = "customer") // LEFT JOIN customer, an toàn với Pageable
    Page<Order> findByCustomerId(Long customerId, Pageable pageable);

    // Màn hình chi tiết 1 đơn (không phân trang): JOIN FETCH 1 collection + quan hệ đơn
    @Query("""
           select distinct o from Order o
           join fetch o.customer
           join fetch o.lines l
           join fetch l.product
           where o.id = :id
           """)
    Optional<Order> findDetail(@Param("id") Long id);
}
```

```yaml
spring:
  jpa:
    open-in-view: false
    properties:
      hibernate:
        default_batch_fetch_size: 50
        query:
          fail_on_pagination_over_collection_fetch: true
```

Lưu ý giới hạn của `JOIN FETCH`: **không bao giờ `JOIN FETCH` hai collection (`List`) cùng lúc** (ví dụ `o.lines` và `o.payments`), vì SQL sẽ sinh tích Descartes (cartesian product) nhân chéo số dòng và Hibernate ném `MultipleBagFetchException`. Hãy nạp collection thứ hai bằng một câu truy vấn riêng trong cùng transaction (tận dụng L1 cache) hoặc dùng batch fetch.

Bước 3: N+1 rất dễ quay lại vài tháng sau khi đồng nghiệp thêm một field vào DTO. Hãy khoá chặn nó ngay trong CI bằng integration test kiểm tra `Statistics` của Hibernate (bật `hibernate.generate_statistics=true` **chỉ trong test**, dữ liệu mẫu phải đủ lớn như 20 đơn × 5 dòng để N+1 lộ diện):

```java
@SpringBootTest
@Import(TestcontainersConfig.class)
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class OrderHistoryQueryIT {
    @Autowired OrderHistoryService history;
    @Autowired EntityManagerFactory emf;

    @Test
    void historyPageExecutesConstantNumberOfQueries() {
        seedOrders(42L, 20, 5); // 20 đơn, mỗi đơn 5 dòng hàng
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        history.page(42L, PageRequest.of(0, 20)); // gọi đúng tầng service trả DTO

        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3); // đơn+khách, count, lines
        assertThat(stats.getEntityFetchCount()).isZero();                    // không N+1 customer
        assertThat(stats.getCollectionFetchCount()).isLessThanOrEqualTo(1);  // gom 1 lô lines
    }
}
```

## 3. Tắt Open Session in View (OSIV), DTO Projection và xuất dữ liệu lớn

### 3.1 Vì sao OSIV là con dao hai lưỡi

Spring Boot mặc định đặt `spring.jpa.open-in-view=true` (và in cảnh báo vàng lúc khởi động). Với OSIV, một interceptor mở `EntityManager` ngay đầu HTTP request và giữ mở suốt cho tới khi response JSON ghi xong. Sơ đồ dưới đây chỉ rõ sự khác biệt giữa bật và tắt OSIV:

```flow
title: Bật OSIV (giữ connection tới lúc render JSON) vs Tắt OSIV (map DTO trong service)
actors: Controller / Jackson, OSIV Interceptor, OrderService, HikariCP / DB
note: Khi OSIV = true (mặc định Spring Boot)
OSIV Interceptor -> HikariCP / DB: mở EntityManager ngay đầu request
OrderService -> HikariCP / DB: @Transactional chạy xong, COMMIT | EntityManager VẪN MỞ!
Controller / Jackson -> HikariCP / DB: Jackson gọi order.getLines() | Bắn N+1 NGOÀI transaction, giữ connection!
OSIV Interceptor -> HikariCP / DB: đóng EntityManager sau khi ghi xong HTTP response
note: Khi OSIV = false (cách làm chuẩn production)
OrderService -> HikariCP / DB: @Transactional(readOnly=true) nạp đủ dữ liệu + map sang DTO record
OrderService -> HikariCP / DB: đóng EntityManager, trả connection ngay lập tức
Controller / Jackson -> Controller / Jackson: serialize DTO record thuần | 0 câu SQL, không bao giờ LazyInitException.
```

Tắt OSIV trên dự án mới chỉ tốn 1 dòng cấu hình. Nhưng nếu bạn tiếp quản một dự án legacy đang bật OSIV và sợ tắt một phát nổ `LazyInitializationException` khắp nơi, hãy tắt theo **4 bước an toàn**:
1. Giữ OSIV tạm thời trên production, nhưng **tắt ở môi trường test/staging** để integration test và QA gom toàn bộ endpoint bị chạm lazy ở Controller/View.
2. Di chuyển mọi phép chuyển đổi Entity → DTO (MapStruct/factory) vào bên trong method `@Transactional(readOnly = true)` của tầng `@Service`.
3. Nạp đủ quan hệ cần thiết bằng `@EntityGraph`, `JOIN FETCH`, batch fetch hoặc đổi hẳn sang DTO projection.
4. Khi staging không còn lỗi `LazyInitializationException`, bật `spring.jpa.open-in-view=false` trên production và theo dõi `hikaricp.connections.usage` giảm rõ rệt.

### 3.2 Projection / DTO query, `readOnly = true` và xuất 2 triệu dòng bằng `Stream`

Khi màn hình chỉ cần đọc 5 cột (không chỉnh sửa nghiệp vụ), nạp cả `@Entity` vào persistence context là lãng phí gấp đôi bộ nhớ (entity + snapshot). Hãy trả thẳng **DTO `record` projection** bằng constructor expression (`select new ...`) hoặc **interface projection** (`interface OrderSummaryView { Long getId(); String getStatus(); }` cho derived query — lưu ý interface projection dùng proxy của Spring Data còn DTO `record` khởi tạo trực tiếp không qua proxy nên nhẹ và sạch hơn):

```java
public record OrderSummary(
    Long id, OrderStatus status, long totalVnd, String customerName, Instant createdAt
) {}

@Query("""
       select new com.shopnow.order.OrderSummary(
              o.id, o.status, o.totalVnd, c.name, o.createdAt)
       from Order o join o.customer c
       where c.id = :customerId
       order by o.createdAt desc
       """)
List<OrderSummary> findSummaries(@Param("customerId") Long customerId, Pageable pageable);
```

Khi bắt buộc phải nạp entity cho luồng chỉ đọc (ví dụ tái sử dụng logic tính toán trên domain entity), luôn gắn `@Transactional(readOnly = true)`: Spring đặt connection chỉ đọc (có thể định tuyến sang read replica) và Hibernate đặt session read-only + `FlushMode.MANUAL` (bỏ hoàn toàn snapshot và dirty checking). Nhớ rằng `readOnly = true` chỉ là **gợi ý tối ưu**, không phải cơ chế khoá quyền ghi tuyệt đối trên mọi JDBC driver/DB.

Với tác vụ **xuất 2 triệu đơn ra CSV**, tuyệt đối không dùng `findAll()` trả `List`. Hãy kết hợp 4 điều kiện: projection (không tích tụ trong persistence context), `Stream<OrderExportRow>`, `HINT_FETCH_SIZE = 1000` và `@Transactional(readOnly = true)` (PostgreSQL JDBC cần cả `fetchSize > 0` lẫn tắt auto-commit mới dùng server-side cursor đọc từng đợt 1.000 dòng):

```java
public interface OrderExportRepository extends JpaRepository<Order, Long> {
    @QueryHints(@QueryHint(name = org.hibernate.jpa.HibernateHints.HINT_FETCH_SIZE, value = "1000"))
    @Query("select new com.shopnow.order.OrderExportRow(o.id, o.status, o.totalVnd, o.createdAt) from Order o")
    Stream<OrderExportRow> streamForExport();
}

@Transactional(readOnly = true)
public void exportCsv(Writer out) {
    try (Stream<OrderExportRow> rows = orders.streamForExport()) { // bắt buộc đóng cursor!
        rows.forEach(r -> writeCsvLine(out, r));
    }
}
```

Vì transaction đọc kéo dài vài phút sẽ giữ MVCC snapshot trên PostgreSQL, hãy chạy job xuất dữ liệu lớn trên read replica hoặc ngoài giờ cao điểm (và nếu buộc phải stream entity thay vì DTO, gọi `entityManager.detach(entity)` sau mỗi dòng).

## 4. Phân trang không dính OOM, Keyset Pagination và Query Plan Cache

### 4.1 Vì sao `JOIN FETCH` collection + `Pageable` gây OOM và hai cách sửa chuẩn

Câu `select o from Order o join fetch o.lines` sinh ra một dòng SQL cho mỗi cặp `(order, line)` — một đơn có 5 dòng hàng bị nhân thành 5 dòng kết quả. Nếu PostgreSQL áp `LIMIT 20`, bạn sẽ chỉ nhận về khoảng 4 đơn bị cắt cụt dòng hàng. Vì vậy Hibernate bỏ `LIMIT` khỏi SQL, kéo **toàn bộ kết quả** về JVM rồi mới tự cắt trang trong RAM!

```flow
title: JOIN FETCH collection + Pageable (OOM) vs Phân trang 2 bước theo ID
actors: OrderService, Hibernate, PostgreSQL
note: Cách sai: JOIN FETCH o.lines kèm Pageable (bảng có 500.000 đơn)
OrderService -> Hibernate: findWithLines(pageable = 0..20)
Hibernate -> PostgreSQL: SELECT o.*, l.* FROM orders o JOIN order_lines l ... | KHÔNG có LIMIT!
PostgreSQL --> Hibernate: trả về 2.500.000 dòng qua mạng
Hibernate -> Hibernate: log HHH90003004 (applying in memory) -> cắt lấy 20 đơn | Nguy cơ OOM!
note: Cách đúng (2 bước): phân trang ID trước, JOIN FETCH collection theo đúng 20 ID
OrderService -> PostgreSQL: Câu 1: SELECT o.id FROM orders WHERE ... ORDER BY ... LIMIT 20
PostgreSQL --> OrderService: danh sách đúng 20 orderId
OrderService -> PostgreSQL: Câu 2: SELECT o.*, l.* FROM orders o JOIN order_lines l WHERE o.id IN (:20_ids)
PostgreSQL --> OrderService: chỉ tải đúng ~100 dòng cho 20 đơn đó
```

Lưu ý cảnh báo của Hibernate là **`HHH90003004`** trên Hibernate 6 (Spring Boot 3) và **`HHH000104`** trên Hibernate 5. Luôn bật `hibernate.query.fail_on_pagination_over_collection_fetch: true` để biến cảnh báo thành exception ngay từ lúc chạy test. (Còn `JOIN FETCH` quan hệ đơn `@ManyToOne` không nhân bản dòng nên phân trang SQL bình thường.)

Để phân trang khi cần collection, chọn một trong hai cách:
- **Cách 1 (gọn nhất):** dùng `default_batch_fetch_size: 50` như Mục 2.2 (1 câu phân trang `Order`, 1 câu `IN` nạp `lines` cho 20 đơn).
- **Cách 2 (2 bước tường minh):** bước 1 query `Page<Long> ids = repo.findOrderIds(..., pageable)`, bước 2 `repo.findAllWithLinesByIdIn(ids.getContent())` (nhớ sắp xếp lại kết quả theo đúng thứ tự `ids`).

### 4.2 Phân trang bảng hàng chục triệu dòng: Keyset Pagination và Query Plan Cache

Với bảng lớn, `OFFSET 200000 LIMIT 20` ép PostgreSQL đọc rồi vứt bỏ 200.000 dòng — trang càng sâu càng chậm, chưa kể dữ liệu mới chèn vào giữa chừng làm kết quả bị trùng hoặc bỏ sót dòng.

**Keyset pagination** (cursor-based) dùng giá trị dòng cuối của trang trước làm điều kiện `WHERE`, kèm tie-breaker `id` để xử lý các đơn trùng `createdAt`:

```java
@Query("""
       select new com.shopnow.order.OrderSummary(
              o.id, o.status, o.totalVnd, c.name, o.createdAt)
       from Order o join o.customer c
       where c.id = :customerId
         and (o.createdAt < :lastCreatedAt
              or (o.createdAt = :lastCreatedAt and o.id < :lastId))
       order by o.createdAt desc, o.id desc
       """)
List<OrderSummary> nextPage(@Param("customerId") Long customerId,
                            @Param("lastCreatedAt") Instant lastCreatedAt,
                            @Param("lastId") Long lastId,
                            Pageable firstPageOnly); // truyền PageRequest.ofSize(20)
```

Chỉ cần index ghép `CREATE INDEX idx_orders_cust_created_id ON orders (customer_id, created_at DESC, id DESC)`, dù cuộn tới trang thứ 10.000 database cũng chỉ đọc đúng 20 dòng! Từ **Spring Data 3.1+**, bạn còn có thể dùng sẵn API `ScrollPosition` và `Window<T>` cho keyset. Và khi giao diện không cần hiển thị "Tổng 145.200 kết quả", hãy dùng `Slice<T>` thay vì `Page<T>` để bỏ câu `SELECT count(*)`.

**Mẹo nhỏ với Query Plan Cache (Hibernate):** Hibernate cache kết quả dịch JPQL → SQL theo chính chuỗi JPQL (`hibernate.query.plan_cache_max_size`, mặc định **2.048** mục). Khi bạn truyền danh sách có độ dài thay đổi vào `IN (:ids)` (3 phần tử, 4 phần tử, 7 phần tử...), mỗi độ dài sinh một câu SQL khác nhau và nhanh chóng làm đầy plan cache. Hãy bật `hibernate.query.in_clause_parameter_padding=true` để Hibernate làm tròn độ dài `IN` lên luỹ thừa của 2 (bằng cách lặp lại phần tử cuối), giảm mạnh áp lực cache và prepared statement ở database.

## 5. Bẫy thường gặp và sự cố

### 5.1 N+1 ẩn trong mapper và Jackson serializer

- **Triệu chứng:** API chậm dần tỷ lệ thuận với `pageSize`; trên dev (3 bản ghi) mất 15 ms, lên production (50 bản ghi) mất 2 giây.
- **Nguyên nhân:** Trả entity ra Controller hoặc dùng MapStruct/mapper duyệt các getter của quan hệ `LAZY`, kích hoạt hàng chục câu `SELECT` ngầm.
- **Cách phát hiện:** Đếm số câu SQL trên mỗi request bằng `hibernate.generate_statistics=true` (dev/test), xem trace span SQL trong OpenTelemetry, hoặc kiểm tra `pg_stat_statements`.
- **Cách sửa:** Chuyển sang DTO projection cho màn hình chỉ đọc, hoặc chủ động nạp quan hệ bằng `@EntityGraph` / `JOIN FETCH` / `default_batch_fetch_size` và viết test chặn N+1 trong CI.

### 5.2 Đổi quan hệ sang `FetchType.EAGER` để "dập" N+1

- **Triệu chứng:** Toàn bộ các API khác cùng dùng entity `Order` đột ngột chậm đi, bộ nhớ tăng, trong khi query JPQL trên màn hình danh sách vẫn dính N+1.
- **Nguyên nhân:** `EAGER` áp đặt lên **mọi** use case bất kể có cần hay không, và JPQL không tự động chuyển quan hệ `EAGER` thành `JOIN`.
- **Cách phát hiện:** Quét codebase tìm `FetchType.EAGER` và mọi `@ManyToOne` / `@OneToOne` bỏ trống thuộc tính `fetch`.
- **Cách sửa:** Đặt `FetchType.LAZY` toàn bộ trên `@Entity`; chỉ nạp quan hệ theo từng query cụ thể.

### 5.3 Giữ bật Open Session in View để né `LazyInitializationException`

- **Triệu chứng:** Hết lỗi `LazyInitializationException`, nhưng p99 API cao, `hikaricp.connections.usage` kéo dài và có các câu `SELECT` chạy ngoài transaction.
- **Nguyên nhân:** OSIV giữ `EntityManager` mở suốt request, che giấu N+1 ở tầng Controller/Jackson và kéo dài thời gian giữ connection.
- **Cách phát hiện:** Log khởi động có cảnh báo `spring.jpa.open-in-view is enabled by default`; metric `hikaricp.connections.usage` lớn hơn thời gian chạy thực tế của `@Transactional`.
- **Cách sửa:** Đặt `spring.jpa.open-in-view=false`, chuyển bước map DTO vào trong `@Service` (`@Transactional(readOnly = true)`), nạp đủ quan hệ trước khi thoát service.

### 5.4 `JOIN FETCH` collection kèm `Pageable` hoặc join fetch 2 collection cùng lúc

- **Triệu chứng:** API danh sách làm RAM pod tăng dựng đứng rồi OOM, log hiện `HHH90003004` (`HHH000104` trên Hibernate 5); hoặc văng `MultipleBagFetchException`.
- **Nguyên nhân:** Join collection làm nhân bản số dòng SQL khiến Hibernate phải tải toàn bộ kết quả vào bộ nhớ để cắt trang; còn join 2 `List` cùng lúc tạo tích Descartes.
- **Cách phát hiện:** Bật `hibernate.query.fail_on_pagination_over_collection_fetch=true` để fail ngay khi chạy test; tìm từ khoá `join fetch` đi kèm `Pageable` hoặc xuất hiện 2 lần trên collection trong cùng `@Query`.
- **Cách sửa:** Dùng `default_batch_fetch_size` hoặc phân trang 2 bước (ID trước, `JOIN FETCH` sau); khi cần 2 collection cho màn hình chi tiết, tách thành 2 câu query riêng trong cùng transaction.

:::pitfall Sửa hàng loạt 1 triệu bản ghi bằng `findAll()` rồi `setStatus()`
Nạp 1 triệu entity lên RAM để sửa một cột nghĩa là tạo 1 triệu object, 1 triệu snapshot và bắn 1 triệu câu `UPDATE` rời rạc. Hãy dùng `@Modifying(clearAutomatically = true) @Query("update ...")` chia lô hoặc SQL trực tiếp, và nhớ rằng câu `@Modifying` bỏ qua persistence context nên các entity đã nạp từ trước sẽ không tự cập nhật.
:::

## 6. Trade-off và khi nào không dùng

**So sánh chiến lược nạp dữ liệu và hình dạng kết quả:**

| Nhu cầu | Cách kém hiệu quả | Cách đúng (mục tiêu) | Trade-off cần lưu ý |
|---|---|---|---|
| **Danh sách phân trang + quan hệ đơn** (`customer`) | Để `EAGER` hoặc gọi getter từng dòng | `@EntityGraph` hoặc `JOIN FETCH` quan hệ đơn | Chỉ áp dụng cho `@ManyToOne` (không nhân dòng) |
| **Danh sách phân trang + collection** (`lines`) | `JOIN FETCH o.lines` + `Pageable` | `default_batch_fetch_size` hoặc phân trang 2 bước theo ID | Chạy 2–3 câu SQL thay vì 1 nhưng không OOM |
| **Chi tiết 1 entity + nhiều quan hệ** | Để LAZY tự bắn từng câu | `JOIN FETCH` (tối đa 1 collection/câu) | Nếu cần 2 collection, tách thành 2 câu trong cùng tx |
| **Màn hình chỉ đọc vài cột** | Load full `@Entity` rồi map DTO | **DTO `record` projection** (`select new ...`) | Không dùng được dirty checking để sửa |
| **Báo cáo tổng hợp / xuất dữ liệu lớn** | Load `List<Entity>` | `JdbcClient` / Native SQL, hoặc `Stream` + `HINT_FETCH_SIZE` | Tách rõ tầng đọc khỏi mô hình domain JPA |

**Offset (`Pageable`) hay Keyset Pagination:**

| Tiêu chí | Offset (`Pageable`) | Keyset (Cursor / `Window`) |
|---|---|---|
| Nhảy thẳng tới trang số 50 | Có | Không (chỉ đi tiếp / lùi) |
| Hiệu năng trang sâu | Chậm dần tuyến tính theo `OFFSET` | Ổn định `O(log N)` nhờ index `(created_at, id)` |
| Ổn định khi có bản ghi mới chèn vào | Có thể lặp hoặc sót dòng | Ổn định tuyệt đối |
| Phù hợp khi | Back-office ít trang, bảng nhỏ–vừa | Feed, lịch sử đơn dài, API cuộn vô hạn |

**Khi nào KHÔNG dùng JPA:**
- Báo cáo phân tích, `GROUP BY` phức tạp nhiều tầng, window function → chuyển sang [JdbcClient](spring-jdbc-client) hoặc jOOQ.
- Cập nhật/di chuyển hàng triệu dòng theo lô → dùng SQL trực tiếp hoặc [Spring Batch](spring-batch).

Cây quyết định nhanh khi tối ưu một màn hình JPA:

```text
Màn hình chỉ đọc, không cần sửa entity?
  ├─ Có -> Cần báo cáo/tổng hợp nặng? -> JdbcClient / Native SQL
  │        Chỉ lấy vài cột danh sách? -> DTO record projection (select new)
  └─ Không (cần nạp Entity) -> Có phân trang?
       ├─ Có -> Quan hệ đơn: @EntityGraph / JOIN FETCH
       │        Collection:  batch fetch hoặc phân trang 2 bước theo ID
       │        Bảng > vài triệu dòng, cuộn sâu? -> Keyset + Slice
       └─ Không (chi tiết 1 entity) -> JOIN FETCH (tối đa 1 collection/câu)
```

## 7. Vận hành production

Hiệu năng JPA phải được đo bằng số liệu thực thay vì đoán qua cảm giác:

- **Chẩn đoán từ PostgreSQL bằng `pg_stat_statements`:** sắp xếp theo `calls` và `total_exec_time`. Nếu thấy một câu dạng `select ... from customers where id = $1` có số lần gọi gấp 20–50 lần số request API, đó là chữ ký không thể chối cãi của N+1.
- **Log câu SQL chậm ngay từ Hibernate:** bật `hibernate.log_slow_query` (đơn vị ms, từ **Hibernate 6.2+**; bản cũ dùng `hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS`) để tự động ghi log các câu vượt ngưỡng (ví dụ `200` ms).
- **Distributed Tracing (Micrometer Tracing / OpenTelemetry):** khi mỗi câu SQL là một span con dưới HTTP request span, một luồng N+1 sẽ hiện rõ như hình răng lược gồm hàng chục span giống hệt nhau xếp nối tiếp.
- **Chỉ bật `hibernate.generate_statistics=true` ở dev/test:** thu thống kê tạo overhead đồng bộ trên production nên không bật đại trà; thay vào đó dùng nó trong CI test như Mục 2.2.
- **Cấu hình production bắt buộc:** `spring.jpa.open-in-view=false`, `hibernate.default_batch_fetch_size=50`, `hibernate.query.fail_on_pagination_over_collection_fetch=true`, `hibernate.query.in_clause_parameter_padding=true`, và đặt alert trên `hikaricp.connections.usage` (p95/p99).

## 8. Checklist khi Review PR

- **Có `@ManyToOne` hoặc `@OneToOne` nào quên khai báo `fetch = FetchType.LAZY` không?** Không duyệt PR để mặc định `EAGER`.
- **Có `@Query` nào vừa `JOIN FETCH` một collection vừa nhận tham số `Pageable` (hoặc `JOIN FETCH` 2 collection cùng lúc) không?** Bắt buộc sửa trước khi merge.
- **Controller có trả trực tiếp `@Entity` ra ngoài không?** Phải chuyển sang DTO/record ngay trong tầng `@Service` (`@Transactional(readOnly = true)`).
- **Màn hình danh sách chỉ đọc có đang nạp toàn bộ `@Entity` thay vì DTO projection không?** Đề xuất đổi sang `select new Record(...)` hoặc interface projection.
- **API danh sách trên bảng lớn có thật sự cần tổng số bản ghi (`Page`) và nhảy trang (`OFFSET`) không?** Cân nhắc đổi sang `Slice` hoặc keyset pagination.
- **Endpoint quan trọng có integration test kiểm tra giới hạn số câu SQL (`prepareStatementCount`) với ≥ 20 bản ghi mẫu không?**

## 9. Góc phỏng vấn

:::interview "LAZY và EAGER khác nhau thế nào? Vì sao gặp `LazyInitializationException` và Open Session in View (OSIV) có vấn đề gì?"
- **`LAZY`** nạp quan hệ khi chạm vào lần đầu thông qua proxy (`Customer$HibernateProxy`) hoặc collection wrapper (`PersistentBag`), yêu cầu persistence context còn mở. **`EAGER`** luôn nạp cùng entity và là mặc định của `@ManyToOne`/`@OneToOne`.
- **`LazyInitializationException`** xảy ra khi code (thường là Jackson hoặc mapper ở Controller) chạm vào proxy LAZY sau khi `@Transactional` đã kết thúc và đóng persistence context.
- **OSIV** (`spring.jpa.open-in-view=true` mặc định của Spring Boot) giữ `EntityManager` mở tới tận lúc ghi xong HTTP response để che lỗi này, nhưng để lại ba hậu quả: N+1 vẫn xảy ra âm thầm, các câu `SELECT` nạp lười chạy ngoài transaction, và connection HikariCP bị giữ lâu hơn qua cả bước serialize JSON.
- **Cách sửa chuẩn:** đặt `LAZY` ở mọi quan hệ, tắt OSIV, nạp đủ dữ liệu cần thiết trong `@Service` bằng `@EntityGraph`/`JOIN FETCH`/batch fetch và map sang DTO ngay trong transaction.

**Follow-up hay gặp:**
- *"Vì sao đổi sang `EAGER` vẫn có thể gây N+1?"* → Vì `EAGER` chỉ quy định thời điểm nạp chứ không bắt buộc Hibernate dùng `JOIN`; với câu query JPQL, Hibernate vẫn tải danh sách entity chính trước rồi bắn thêm N câu `SELECT` riêng cho các quan hệ `EAGER`.
- *"Tắt OSIV trên dự án đang chạy production thì làm theo lộ trình nào để không gây sự cố?"* → Tắt trước ở môi trường test/staging để phát hiện hết các API đang chạm lazy ở Controller/View → dời bước map DTO vào trong `@Service` (`readOnly = true`) và nạp đủ quan hệ → chạy test hồi quy sạch rồi mới bật `open-in-view=false` lên production.

**Bị trừ điểm:** đề xuất sửa `LazyInitializationException` bằng cách đổi sang `EAGER` hoặc giữ bật OSIV, hay trả entity thẳng ra Controller.
:::

:::interview "Vì sao `JOIN FETCH` collection + `Pageable` nguy hiểm? Phân trang bảng hàng chục triệu dòng thế nào?"
- **Vấn đề:** `JOIN FETCH` một `@OneToMany` nhân bản dòng kết quả SQL theo số phần tử con, nên không thể đặt `LIMIT/OFFSET` chính xác ở tầng SQL. Hibernate buộc phải bỏ `LIMIT`, tải **toàn bộ** dữ liệu vào RAM rồi tự cắt trang (cảnh báo `HHH90003004` trên Hibernate 6, `HHH000104` trên Hibernate 5), rất dễ gây `OutOfMemoryError`.
- **Cách sửa:** bật `hibernate.query.fail_on_pagination_over_collection_fetch=true` để chặn sớm; nạp collection bằng `default_batch_fetch_size` hoặc tách 2 bước (phân trang lấy danh sách ID trước, rồi `JOIN FETCH` theo `WHERE o.id IN :ids`).
- **Bảng lớn:** thay `OFFSET` sâu (đọc rồi bỏ hàng trăm nghìn dòng, dễ trùng/sót khi có insert mới) bằng **keyset pagination** `(created_at, id) < (:lastCreatedAt, :lastId)` (hoặc `ScrollPosition`/`Window` của Spring Data 3.1+), và đổi `Page` sang `Slice` để bỏ câu `SELECT count(*)`.

**Follow-up hay gặp:**
- *"Vì sao không nên `JOIN FETCH` hai collection cùng lúc?"* → Tạo tích Descartes nhân chéo số dòng giữa 2 bảng con (10 dòng hàng × 5 thanh toán = 50 dòng SQL cho 1 đơn) và với `List` Hibernate ném `MultipleBagFetchException`; cần tách thành 2 câu query riêng trong cùng transaction hoặc dùng batch fetch.
- *"Keyset pagination cần index thiết kế thế nào?"* → Cần composite index khớp đúng cột lọc và thứ tự sắp xếp của mệnh đề `ORDER BY`, ví dụ `(customer_id, created_at DESC, id DESC)`, để database nhảy thẳng tới con trỏ và chỉ đọc đúng N dòng của trang.

**Bị trừ điểm:** không biết `JOIN FETCH` collection + `Pageable` phân trang trên RAM, hoặc đề xuất dùng `OFFSET` cho trang sâu trên bảng hàng chục triệu dòng.
:::

:::interview "Khi nào nạp Entity, khi nào dùng Projection/DTO query hay Native SQL? `@Transactional(readOnly = true)` giúp gì?"
- **Nạp `@Entity`:** khi cần thay đổi dữ liệu tuân theo bất biến nghiệp vụ và tận dụng dirty checking / cascade của aggregate.
- **Projection / DTO query (`select new Record(...)` hoặc interface projection):** cho màn hình chỉ đọc vài cột — chỉ chọn đúng cột cần, không tạo entity, không đưa vào persistence context và không dính N+1 ngầm.
- **Native SQL / `JdbcClient`:** cho báo cáo tổng hợp nhiều bảng, window function, CTE, tính năng riêng của PostgreSQL hoặc stream xuất dữ liệu cực lớn.
- **`@Transactional(readOnly = true)`:** đặt connection chỉ đọc và Hibernate session sang chế độ read-only (`FlushMode.MANUAL`), bỏ qua chụp snapshot và dirty checking để giảm RAM/CPU, đồng thời hỗ trợ định tuyến sang read replica.

**Follow-up hay gặp:**
- *"Interface projection khác DTO `record` projection thế nào?"* → Interface projection dùng được trực tiếp với derived method name nhưng Spring Data phải tạo proxy động bọc từng dòng kết quả; DTO `record` (`select new ...`) khởi tạo object bất biến thuần không proxy, nhanh và sạch hơn cho `@Query` JPQL.
- *"`@Modifying` query ảnh hưởng thế nào tới persistence context?"* → Nó chạy thẳng xuống DB và bỏ qua persistence context, nên các entity đã nạp trước đó sẽ bị cũ (stale); cần bật `flushAutomatically = true` và `clearAutomatically = true`, đồng thời nhớ nó bỏ qua `@PreUpdate` và `@Version`.

**Bị trừ điểm:** nạp full `@Entity` cho mọi màn hình danh sách chỉ đọc, hoặc hiểu nhầm `readOnly = true` là khoá cứng chặn mọi lệnh ghi ở mọi DB.
:::

## Key takeaways

- Đặt `FetchType.LAZY` cho mọi quan hệ (đặc biệt `@ManyToOne`/`@OneToOne`); để từng query quyết định dữ liệu cần nạp theo use case.
- N+1 hay ẩn trong mapper và Jackson; dập bằng `@EntityGraph`, `JOIN FETCH` (tối đa 1 collection), `default_batch_fetch_size` và khoá chặn bằng CI test.
- Tắt Open Session in View (`open-in-view=false`) và chuyển Entity sang DTO ngay trong `@Service` (`@Transactional(readOnly = true)`).
- Cấm `JOIN FETCH` collection kèm `Pageable` (phân trang trên RAM gây OOM); bật `fail_on_pagination_over_collection_fetch=true` và dùng batch fetch hoặc phân trang 2 bước theo ID.
- Dùng DTO `record` projection cho màn hình chỉ đọc, keyset pagination + `Slice` cho bảng lớn, và `Stream` + `HINT_FETCH_SIZE` + transaction cho export hàng triệu dòng.
- Giám sát production bằng `pg_stat_statements`, `hibernate.log_slow_query`, tracing span SQL và metric `hikaricp.connections.usage`.
