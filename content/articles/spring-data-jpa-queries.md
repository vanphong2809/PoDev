---
id: art-spring-data-jpa-queries
slug: spring-data-jpa-queries
title: "Truy vấn với Spring Data JPA: derived query, @Query, Specification và tìm kiếm động"
summary: "Chọn đúng công cụ truy vấn trong Spring Data JPA: derived query, @Query JPQL trả DTO record, native SQL PostgreSQL, Specification cho bộ lọc động an toàn, phân trang Page vs Slice và checklist review PR."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 21
tags: [spring-data-jpa, jpql, derived-query, specification, native-query, dynamic-query]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-37, q-spring-38]
relatedArticles: [spring-data-jpa-basics, spring-data-jpa-relationships, spring-data-jpa-performance, database-index-basics, spring-multi-tenancy]
---

Màn hình quản trị đơn hàng có 8 ô lọc đều là tuỳ chọn: trạng thái, khoảng ngày, email khách hàng, tổng tiền tối thiểu, cột sắp xếp... Viết một derived method cho từng tổ hợp bộ lọc là bất khả thi, gộp tất cả vào một câu `(:x is null or ...)` thì giết chết index, còn nối chuỗi JPQL/SQL bằng tay thì mở thẳng cửa cho SQL injection. Bài này hướng dẫn bạn chọn đúng trong 5 cơ chế truy vấn của Spring Data JPA và dựng bộ lọc động vừa sạch, vừa an toàn, vừa dùng đúng index.

*(Đã quen derived query và `@Query`? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 3–4 để xem thiết kế `Specification` động, whitelist `Sort`, bẫy `IS NULL OR` / `deleteBy...` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của truy vấn JPA

### 1.1 Nỗi đau trong codebase thực tế

Hệ thống back-office của **ShopNow** từng rơi vào cả ba sai lầm phổ biến nhất khi viết truy vấn với Spring Data JPA:

```java
// TRƯỚC KHI SỬA: tên method dài không đọc nổi, nối chuỗi gây injection và IS NULL OR phá index
public interface BadOrderRepository extends JpaRepository<Order, Long> {
    // 1. Derived query dài cả dòng, thêm 1 điều kiện là gãy toàn bộ caller
    List<Order> findByStatusAndCreatedAtBetweenAndCustomerEmailContainingIgnoreCaseOrderByCreatedAtDesc(
            OrderStatus status, Instant from, Instant to, String email);

    // 2. "Tất cả trong một" với IS NULL OR -> PostgreSQL lập kế hoạch Seq Scan
    @Query("""
           select o from Order o join o.customer c
           where (:status is null or o.status = :status)
             and (:email is null or lower(c.email) like concat('%', lower(:email), '%'))
           """)
    Page<Order> searchAllInOne(OrderStatus status, String email, Pageable pageable);
}

// 3. Nối chuỗi trong EntityManager -> pentest rút sạch bảng customers qua ô tìm kiếm!
String jpql = "select o from Order o where o.customer.email like '%" + keyword + "%'";
```

Kết quả chỉ sau vài tháng: dev không dám đụng vào các method dài ngoằng, màn hình quản trị chậm 5–8 giây dù mọi cột đều đã đánh index, và đợt kiểm thử bảo mật phát hiện ngay lỗ hổng **JPQL/SQL injection** từ đoạn nối chuỗi thủ công.

### 1.2 Bản chất và mô hình tư duy

Dù bạn khai báo truy vấn theo cách nào trong Spring Data JPA, đích cuối cùng vẫn là một câu SQL có tham số được bind an toàn qua JDBC:

```text
Repository interface (Spring Data đọc lúc khởi động)
  ├─ findByStatus(...)         -> Derived query  -> JPQL -> SQL
  ├─ @Query("select o ...")    -> JPQL           -> SQL
  ├─ @Query(nativeQuery=true)  -> Native SQL gửi thẳng xuống DB
  └─ findAll(Specification)    -> Criteria API   -> SQL
```

Hình dung 4 công cụ chính như đi gọi món ở nhà hàng: **Derived query** là thực đơn sẵn (nhanh nhưng giới hạn); **JPQL** (ngôn ngữ truy vấn hướng entity/field Java của JPA) là công thức chung độc lập hãng database; **Native SQL** là vào thẳng bếp dùng tính năng riêng của PostgreSQL; còn **Specification** (bọc **Criteria API** của JPA thành từng mảnh điều kiện ghép bằng `and`/`or`) là quầy tự chọn cho bộ lọc động.

Trước khi viết bất kỳ method repository nào, chỉ cần trả lời ba câu hỏi:

1. Truy vấn là **cố định** hay **động** (có bộ lọc tuỳ chọn)?
2. Có cần **tính năng riêng của database** (như `generate_series`, `JSONB`, window function) không?
3. Cần **entity managed để sửa**, hay chỉ cần **DTO để hiển thị**?

## 2. Truy vấn cố định: Derived query, `@Query` JPQL và Native SQL

### 2.1 Fail-fast lúc khởi động và phân tích tên method

Lúc ứng dụng Spring Boot khởi động, Spring Data quét các interface kế thừa `JpaRepository` và chọn cách tạo truy vấn theo thứ tự: có `@Query` → dùng `@Query`; không có → tìm named query; không có nữa → phân tích tên method.

Điểm ăn tiền rất lớn về chất lượng code là thời điểm phát hiện lỗi: **derived query và `@Query` JPQL đều được Hibernate phân tích ngay lúc startup**, nên gõ sai tên field sẽ làm app dừng ngay trên CI. Ngược lại, **native SQL không được Hibernate hiểu**, nên lỗi sai tên cột chỉ nổ lúc người dùng gọi trúng API đó.

```flow
title: Vòng đời kiểm tra truy vấn lúc startup và thực thi phân trang Page
actors: Spring Boot Startup, Hibernate, Repository Proxy, PostgreSQL
Spring Boot Startup -> Hibernate: kiểm tra derived query & @Query JPQL | Sai tên field -> dừng app ngay (fail-fast).
Spring Boot Startup -> Repository Proxy: bỏ qua phân tích native SQL | Lỗi cột chỉ lộ lúc runtime!
note: Lúc runtime gọi findRowsByCustomer(customerId, pageable) trả Page<OrderRow>
Repository Proxy -> PostgreSQL: Câu 1: SELECT ... LIMIT 20 OFFSET 0 | Lấy 20 dòng của trang hiện tại.
PostgreSQL --> Repository Proxy: 20 dòng OrderRow
Repository Proxy -> PostgreSQL: Câu 2: SELECT count(*) ... | Đếm tổng số dòng cho Page (Slice thì bỏ bước này).
PostgreSQL --> Repository Proxy: totalElements = 14820
```

Với derived query, Spring tách tên method thành phần hành động (`find`, `exists`, `count`, `delete`, giới hạn `Top10`/`First`) và phần điều kiện (`And`, `Or`, `Between`, `In`, `StartingWith`, `IgnoreCase`, `OrderBy...Desc`):

```text
findTop10ByCustomerIdAndStatusInOrderByCreatedAtDesc(customerId, statuses)
└─┬─┘└─┬─┘  └───┬───┘   └──┬──┘   └──────┬───────┘
hành  giới  o.customer.id  IN ?2     ORDER BY createdAt DESC
động  hạn      = ?1
```

Giữ derived query gọn cho **1–2 điều kiện đơn giản**; dùng `Optional` khi có tối đa 1 kết quả, và `existsBy...` thay cho `findBy...` khi chỉ cần kiểm tra tồn tại (chỉ lấy tối đa 1 dòng):

```java
public interface OrderRepository extends JpaRepository<Order, Long>,
                                         JpaSpecificationExecutor<Order> {
    Optional<Order> findByCode(String code);

    List<Order> findTop10ByCustomerIdOrderByCreatedAtDesc(Long customerId);

    boolean existsByCustomerIdAndStatus(Long customerId, OrderStatus status);

    long countByStatusAndCreatedAtAfter(OrderStatus status, Instant after);
}
```

### 2.2 `@Query` JPQL cho join cố định, DTO `record` và Native SQL cho báo cáo

Từ 3 điều kiện trở lên hoặc khi cần join, viết `@Query` JPQL với text block (`"""`, từ Java 15) rõ ràng hơn hẳn tên method dài. Luôn dùng **named parameter** (`:status`, `@Param("status")`) để giá trị được bind qua JDBC thay vì ghép chuỗi:

```java
@Query("""
       select o from Order o
       join fetch o.customer c
       where o.status = :status
         and o.createdAt < :before
       order by o.createdAt
       """)
List<Order> findStaleOrders(@Param("status") OrderStatus status,
                            @Param("before") Instant before);
```

Với màn hình danh sách chỉ đọc, đừng tải nguyên entity — hãy dùng **constructor expression** (`select new ...`) để trả thẳng Java `record` (không đưa entity vào persistence context, không tốn snapshot dirty checking và không dính lazy loading):

```java
public record OrderRow(
    Long id, String code, String customerEmail,
    BigDecimal total, OrderStatus status, Instant createdAt
) {}

@Query("""
       select new com.shopnow.order.OrderRow(
              o.id, o.code, c.email, o.total, o.status, o.createdAt)
       from Order o join o.customer c
       where o.customer.id = :customerId
       """)
Page<OrderRow> findRowsByCustomer(@Param("customerId") Long customerId, Pageable pageable);
```

Khi báo cáo cần hàm riêng của PostgreSQL (ví dụ `generate_series` để đủ 30 ngày kể cả ngày không có đơn), chuyển sang `nativeQuery = true` kết hợp **interface projection** (alias cột trong SQL phải khớp tên getter):

```java
public interface DailyRevenue {
    LocalDate getDay();
    BigDecimal getRevenue();
}

@Query(value = """
       select d::date as day, coalesce(sum(o.total), 0) as revenue
       from generate_series(current_date - 29, current_date, interval '1 day') d
       left join orders o
              on o.created_at >= d and o.created_at < d + interval '1 day'
             and o.status = 'PAID'
       group by d
       order by d
       """, nativeQuery = true)
List<DailyRevenue> revenueLast30Days();
```

Để ý điều kiện join theo khoảng `o.created_at >= d and o.created_at < d + interval '1 day'` thay vì `date_trunc('day', o.created_at) = d`: bọc hàm lên cột `created_at` sẽ vô hiệu hoá B-tree index thông thường. Và vì native SQL không được kiểm tra lúc startup, luôn test nó trên **Testcontainers PostgreSQL** (không dùng H2).

## 3. Truy vấn động an toàn với `Specification`, `Page`/`Slice` và `@Modifying`

### 3.1 Vì sao `Specification` vượt trội `(:x is null or ...)`

Với câu `@Query` kiểu `where (:status is null or o.status = :status) and (:email is null or ...)`, database thường lập một execution plan chung cho mọi tổ hợp tham số — và phương án "an toàn" nhất cho mọi tổ hợp lại là quét toàn bảng (`Seq Scan`), bất chấp từng cột đã có index.

Ngược lại, **Specification** chỉ ghép những mảnh `Predicate` mà người dùng thực sự điền. Sơ đồ dưới đây theo dõi luồng xử lý một yêu cầu tìm kiếm động an toàn:

```flow
title: Ghép Specification động, whitelist Sort và sinh SQL dùng đúng index
actors: Controller, OrderSearchService, OrderSpecs, PostgreSQL
Controller -> OrderSearchService: search(filter={status=PAID, email="an"}, sort="total", size=500)
OrderSearchService -> OrderSpecs: ghép hasStatus(PAID) và customerEmailStartsWith("an") | Bỏ qua các bộ lọc null.
OrderSpecs -> OrderSpecs: thoát ký tự % và _ trong "an" | Chống người dùng nhập "%" gây quét toàn bảng.
OrderSearchService -> OrderSearchService: kiểm tra "total" trong allowedSort + chặn size <= 100 | Chặn sort cột nhạy cảm/không index.
OrderSearchService -> PostgreSQL: SELECT ... WHERE o.status = ? AND lower(c.email) LIKE ? ORDER BY o.total DESC LIMIT 100
PostgreSQL --> OrderSearchService: dùng index trên status / lower(email), trả kết quả nhanh
note: Câu SQL chỉ chứa đúng 2 điều kiện được chọn; mọi giá trị đều là tham số bind an toàn
```

### 3.2 Refactor (After): `OrderSpecs`, `OrderSearchService` và cập nhật hàng loạt `@Modifying`

Tách từng bộ lọc thành một hàm tĩnh gọn trong `OrderSpecs` (dùng `StartingWith` + escape `%`, `_` thay vì `Containing`):

```java
// SAU KHI SỬA: mỗi bộ lọc là một mảnh Specification độc lập, an toàn tham số
public final class OrderSpecs {
    private OrderSpecs() {}

    public static Specification<Order> hasStatus(OrderStatus status) {
        return (root, q, cb) -> cb.equal(root.get("status"), status);
    }

    public static Specification<Order> createdBetween(Instant from, Instant to) {
        return (root, q, cb) -> cb.between(root.get("createdAt"), from, to);
    }

    public static Specification<Order> totalAtLeast(BigDecimal min) {
        return (root, q, cb) -> cb.greaterThanOrEqualTo(root.get("total"), min);
    }

    public static Specification<Order> customerEmailStartsWith(String prefix) {
        return (root, q, cb) -> {
            Join<Order, Customer> c = root.join("customer");
            String safe = prefix.toLowerCase().replace("%", "\\%").replace("_", "\\_");
            return cb.like(cb.lower(c.get("email")), safe + "%", '\\');
        };
    }
}
```

Service chỉ ghép các bộ lọc có giá trị, kiểm soát chặt `allowedSort` và chặn trần kích thước trang `Math.min(size, 100)`:

```java
@Service
public class OrderSearchService {
    private static final Set<String> ALLOWED_SORT = Set.of("createdAt", "total", "code");
    private final OrderRepository orderRepository;

    public OrderSearchService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(readOnly = true)
    public Page<Order> search(OrderFilter f, int page, int size, String sortField) {
        Specification<Order> spec = (root, q, cb) -> cb.conjunction(); // luôn đúng
        if (f.status() != null) spec = spec.and(OrderSpecs.hasStatus(f.status()));
        if (f.from() != null && f.to() != null) {
            spec = spec.and(OrderSpecs.createdBetween(f.from(), f.to()));
        }
        if (f.minTotal() != null) spec = spec.and(OrderSpecs.totalAtLeast(f.minTotal()));
        if (StringUtils.hasText(f.email())) {
            spec = spec.and(OrderSpecs.customerEmailStartsWith(f.email()));
        }

        String field = ALLOWED_SORT.contains(sortField) ? sortField : "createdAt";
        Pageable pageable = PageRequest.of(page, Math.min(size, 100),
                Sort.by(Sort.Direction.DESC, field));
        return orderRepository.findAll(spec, pageable);
    }
}
```

Khi màn hình tìm kiếm động cần trả DTO thay vì entity đầy đủ, bạn có hai lựa chọn sạch: dùng `Specification` lấy danh sách ID của trang hiện tại rồi nạp DTO theo các ID đó, hoặc chuyển sang **Querydsl** để chọn cột tự do.

**Phân trang `Page` vs `Slice`:** `Page<T>` luôn chạy thêm một câu `SELECT count(*)`. Nếu câu đếm tự sinh của `@Query` quá chậm hoặc sai do join, hãy khai báo thuộc tính `countQuery` riêng. Còn khi giao diện chỉ cần nút "Xem thêm / Trang sau", đổi kiểu trả về sang **`Slice<T>`** — Spring chỉ lấy dư 1 dòng (`size + 1`) để biết còn trang kế hay không và bỏ hẳn câu `count`. (Với bảng hàng chục triệu dòng và trang sâu, dùng keyset pagination xem ở [Hiệu năng Spring Data JPA](spring-data-jpa-performance).)

**Cập nhật và xoá hàng loạt bằng `@Modifying`:** đừng dùng derived delete kiểu `deleteByCreatedAtBefore(date)` cho bảng lớn vì Spring Data sẽ `SELECT` toàn bộ entity lên RAM rồi gọi `remove()` từng cái một. Thay bằng `@Modifying @Query` với đủ hai cờ giữ sạch persistence context:

```java
@Modifying(clearAutomatically = true, flushAutomatically = true)
@Query("""
       update Order o
       set o.status = com.shopnow.order.OrderStatus.CANCELLED, o.cancelledAt = :now
       where o.status = com.shopnow.order.OrderStatus.PENDING_PAYMENT
         and o.createdAt < :before
       """)
int cancelStaleOrders(@Param("before") Instant before, @Param("now") Instant now);
```

Lưu ý `@Modifying` bỏ qua `@PreUpdate`, JPA auditing, cascade và không tự tăng `@Version` — nếu nghiệp vụ dựa vào các trường này, phải cập nhật tường minh ngay trong câu query (và khi xoá hàng loạt phải xoá bảng con trước để không vi phạm FK).

### 3.3 Kiểm thử truy vấn động và whitelist sắp xếp

Viết test với `@DataJpaTest` (hoặc Testcontainers cho native query) để khẳng định bộ lọc động kết hợp chính xác và cột sắp xếp lạ bị đưa về mặc định an toàn:

```java
@DataJpaTest
@Import(OrderSearchService.class)
class OrderSearchServiceTest {
    @Autowired OrderSearchService searchService;
    @Autowired TestEntityManager tem;

    @Test
    void filtersDynamicallyAndFallsBackOnDisallowedSortField() {
        Customer an = tem.persist(new Customer("an.nguyen@shopnow.vn"));
        tem.persist(new Order("ORD-1", an, OrderStatus.PAID, BigDecimal.valueOf(500_000)));
        tem.persist(new Order("ORD-2", an, OrderStatus.NEW, BigDecimal.valueOf(100_000)));
        tem.flush();

        var filter = new OrderFilter(OrderStatus.PAID, null, null, null, "an.");
        Page<Order> result = searchService.search(filter, 0, 500, "customer.passwordHash");

        assertThat(result.getPageable().getPageSize()).isEqualTo(100); // bị chặn trần 100
        assertThat(result.getContent()).extracting(Order::getCode).containsExactly("ORD-1");
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Nối chuỗi vào JPQL/SQL và mở cửa cho `Sort` tuỳ ý từ request

- **Triệu chứng:** Kiểm thử bảo mật rút được dữ liệu trái phép qua ô tìm kiếm (`' OR '1'='1`), hoặc người dùng truyền `?sort=customer.passwordHash` gây lỗi nội bộ / quét toàn bảng trên cột không có index.
- **Nguyên nhân:** Ghép giá trị đầu vào trực tiếp vào chuỗi truy vấn (kể cả `EntityManager.createQuery`, vì JPQL cũng bị injection như SQL), hoặc nhận thẳng `Pageable` từ HTTP request mà không lọc tên cột sắp xếp.
- **Cách phát hiện:** Rà tìm `createQuery(` / `createNativeQuery(` có dấu `+` hoặc `String.format`; bật quy tắc bảo mật SonarQube/Semgrep; kiểm tra mọi Controller nhận `Pageable` trực tiếp.
- **Cách sửa:** Mọi giá trị phải đi qua named parameter hoặc Criteria API; mọi tên cột sắp xếp và chiều sắp xếp phải đối chiếu qua whitelist (`Set.of(...)`) và chặn trần `size`.

:::pitfall `Pageable` gắn thẳng trên `@GetMapping` là đầu vào chưa kiểm duyệt
Cho phép client truyền trực tiếp `Pageable` giúp code ngắn đi vài dòng, nhưng đồng nghĩa bạn cho phép bên ngoài gửi `?size=1000000` (gây OOM) hoặc `?sort=cộtKhôngIndex` (treo CPU database). Luôn giới hạn `size` tối đa và lọc `Sort` qua whitelist.
:::

### 4.2 `LIKE '%từ khoá%'` (`Containing`) và `lower(...)` phá index B-tree

- **Triệu chứng:** Ô tìm kiếm chạy mượt lúc mới ra mắt, vài tháng sau chậm 5–10 giây và đẩy CPU database lên 100%.
- **Nguyên nhân:** `Containing` sinh `like '%x%'`, còn `IgnoreCase` bọc `lower(col)` — cả hai đều không tận dụng được B-tree index thông thường nên PostgreSQL phải `Seq Scan` toàn bảng (xem [Database Index cơ bản](database-index-basics)).
- **Cách phát hiện:** Chạy `EXPLAIN ANALYZE` thấy `Seq Scan` trên bảng lớn; câu query đứng đầu slow query log.
- **Cách sửa:** Đổi sang tìm tiền tố (`StartingWith`) kết hợp functional index trên `lower(email)` với `text_pattern_ops` (PostgreSQL); nếu bắt buộc tìm ở giữa chuỗi thì dùng index trigram (`pg_trgm`); nếu cần tìm kiếm toàn văn có xếp hạng thì chuyển sang Elasticsearch.

### 4.3 Một câu `@Query` "tất cả trong một" với `(:x is null or ...)`

- **Triệu chứng:** Màn hình lọc chậm đồng đều với mọi tổ hợp tham số dù bộ lọc rất hẹp và mọi cột đều đã có index.
- **Nguyên nhân:** Câu SQL cố định chứa nhiều nhánh `(:param is null or col = :param)` buộc database chọn một kế hoạch tổng quát (thường là quét toàn bảng); một số driver PostgreSQL còn báo lỗi không suy luận được kiểu của tham số `null`.
- **Cách phát hiện:** Chạy `EXPLAIN ANALYZE` với vài tổ hợp lọc khác nhau — thời gian và plan gần như giống hệt nhau.
- **Cách sửa:** Chuyển sang `Specification` hoặc Querydsl để SQL chỉ chứa đúng các điều kiện khác `null`.

### 4.4 Câu `COUNT` của `Page<T>` chậm hơn câu lấy dữ liệu

- **Triệu chứng:** API trả 20 dòng đơn hàng mất 3 giây, trong đó câu `SELECT` chính chỉ mất 20 ms còn câu `SELECT count(*)` mất tới 2,9 giây.
- **Nguyên nhân:** `Page<T>` bắt buộc đếm toàn bộ dòng khớp điều kiện trên bảng hàng chục triệu dòng, hoặc câu `count` Spring tự suy ra từ `@Query` kéo theo join không cần thiết.
- **Cách phát hiện:** Đối chiếu thời gian của hai câu SQL liên tiếp trong log hoặc tracing span.
- **Cách sửa:** Đổi sang `Slice<T>` khi giao diện chỉ cần nút "Trang tiếp"; nếu bắt buộc có tổng số thì viết `countQuery` tối giản (bỏ các join thừa) hoặc hiển thị số ước lượng ("hơn 10.000 kết quả").

### 4.5 Dùng derived `deleteBy...` để xoá hàng trăm nghìn dòng

- **Triệu chứng:** Job dọn dữ liệu gọi `deleteByCreatedAtBefore(cutoff)` chạy hàng giờ và phình RAM liên tục.
- **Nguyên nhân:** Derived delete của Spring Data tải **toàn bộ** entity khớp điều kiện vào persistence context rồi gọi `em.remove()` từng cái một (để chạy cascade và lifecycle callback).
- **Cách phát hiện:** Log SQL hiện 1 câu `SELECT` khổng lồ tiếp nối bởi hàng nghìn câu `DELETE ... WHERE id = ?`.
- **Cách sửa:** Dùng `@Modifying(clearAutomatically = true) @Query("delete from ...")` chia theo từng lô và tự xoá bảng con trước nếu có khoá ngoại.

## 5. Trade-off và khi nào không dùng

**So sánh 5 cách viết truy vấn trong Spring Data JPA:**

| Công cụ | Kiểm tra lúc startup | Truy vấn động | Tính năng riêng DB | Phù hợp nhất khi |
|---|---|---|---|---|
| **Derived query** | Có | Không | Không | 1–2 điều kiện cố định (`findByCode`, `existsBy...`) |
| **`@Query` JPQL** | Có | Không | Không | Truy vấn cố định có join, trả DTO record |
| **Native SQL** | **Không** (chỉ lỗi lúc chạy) | Khó | **Đầy đủ** | Báo cáo dùng hàm riêng PostgreSQL (`generate_series`, `JSONB`) |
| **`Specification`** | Một phần (kèm metamodel) | **Rất tốt** | Hạn chế | Màn hình tìm kiếm nhiều bộ lọc tuỳ chọn (không thêm thư viện) |
| **Querydsl** | Có (type-safe lúc compile) | **Rất tốt** | Hạn chế | Dự án có nhiều màn hình lọc động + cần projection động |
| **Query by Example** | Có | Rất hạn chế | Không | Form lọc chỉ so khớp bằng, không khoảng ngày, không `OR` |

**Khi nào KHÔNG nên dùng JPA để truy vấn:**
- **Báo cáo phân tích nặng / ETL quét hàng triệu dòng trên nhiều bảng:** dùng `JdbcClient`, jOOQ hoặc đẩy sang kho dữ liệu phân tích để tránh chi phí ORM.
- **Tìm kiếm toàn văn có xếp hạng độ liên quan, gợi ý sai chính tả trên tập sản phẩm lớn:** dùng công cụ chuyên dụng như Elasticsearch thay vì ép PostgreSQL chạy `LIKE`.

Cây quyết định nhanh khi viết một truy vấn mới:

```text
Có nhiều bộ lọc tuỳ chọn (tìm kiếm động)?
  ├─ Có -> Specification (mặc định) hoặc Querydsl (nếu nhiều màn hình)
  └─ Không -> Cần tính năng riêng DB (window, JSONB, generate_series)?
       ├─ Có -> Native SQL + interface projection (hoặc JdbcClient)
       └─ Không -> Chỉ 1–2 điều kiện đơn giản?
            ├─ Có    -> Derived query (existsBy / findBy)
            └─ Không -> @Query JPQL (select new Record nếu chỉ đọc)
Cập nhật / xoá hàng loạt? -> @Modifying @Query (không dùng deleteBy...)
```

## 6. Checklist khi Review PR

- **Có derived method nào dài quá 2–3 điều kiện không?** Đề nghị chuyển sang `@Query` JPQL có tên ngắn gọn, mang nghĩa nghiệp vụ.
- **Có nối chuỗi (`+`, `String.format`) vào JPQL/SQL hay dùng `(:x is null or ...)` không?** Bắt buộc đổi sang named parameter và `Specification`.
- **Controller có nhận thẳng `Pageable` từ client mà không kiểm soát `size` tối đa và whitelist `Sort` không?** Kiểm tra chặn trần `size` và lọc field sắp xếp.
- **Màn hình danh sách chỉ đọc có đang tải toàn bộ `@Entity` thay vì DTO/projection không?** Đề xuất `select new Record(...)` hoặc interface projection.
- **Native query mới thêm có đi kèm test chạy trên Testcontainers PostgreSQL không?** Không duyệt PR chỉ test native query bằng H2 hoặc mock.
- **Có dùng derived `deleteBy...` trên bảng lớn hay quên `clearAutomatically`/`flushAutomatically` trên `@Modifying` không?** Yêu cầu sửa trước khi merge.

## 7. Góc phỏng vấn

:::interview "Spring Data JPA có những cách viết truy vấn nào? Khi nào chọn cách nào?"
Spring Data JPA có 5 công cụ chính, chọn theo mức độ cố định và nhu cầu database:
- **Derived query:** gọn cho 1–2 điều kiện (`findByCode`, `existsBy...`), Spring kiểm tra tên field ngay lúc khởi động.
- **`@Query` JPQL:** rõ ràng cho truy vấn cố định có join; cũng được kiểm tra lúc khởi động; dùng `select new Record(...)` để trả DTO khi chỉ đọc, tránh đưa vào persistence context.
- **Native query:** dùng khi cần tính năng riêng của database (`generate_series`, `JSONB`, window function), chấp nhận gắn chặt DB và chỉ phát hiện lỗi lúc chạy nên bắt buộc test với Testcontainers.
- **`Specification` (hoặc Querydsl):** dành cho bộ lọc động nhiều tiêu chí tuỳ chọn.
- **`@Modifying @Query`:** cho cập nhật/xoá hàng loạt trong 1 câu SQL (nhớ nó bỏ qua persistence context, callback và `@Version`).

**Follow-up hay gặp:**
- *"`deleteByCreatedAtBefore` của Spring Data hoạt động thế nào trên 1 triệu dòng?"* → Derived delete sẽ `SELECT` toàn bộ 1 triệu entity vào RAM rồi chạy 1 triệu câu `DELETE` từng dòng một để kích hoạt cascade/callback, dễ gây OOM và treo job. Phải thay bằng `@Modifying @Query("delete from ...")` chạy theo lô và tự xoá bảng con trước.
- *"Khi nào nên dùng `Slice` thay cho `Page`?"* → `Page` luôn chạy thêm một câu `SELECT count(*)` có thể chậm hàng giây trên bảng lớn. Khi UI chỉ cần nút "Xem thêm / Trang sau" mà không cần tổng số trang, dùng `Slice` để Spring chỉ lấy `size + 1` dòng và bỏ hẳn câu `count`.

**Bị trừ điểm:** chỉ kể mỗi derived query, viết tên method dài cả dòng, hoặc đề xuất "dùng native query cho nhanh" mà không nhắc trade-off kiểm tra lúc chạy và phụ thuộc DB.
:::

:::interview "Thiết kế màn hình tìm kiếm đơn hàng có 8 bộ lọc tuỳ chọn sao cho an toàn và hiệu quả?"
1. **Dựng truy vấn bằng `Specification` (hoặc Querydsl):** tách mỗi bộ lọc thành một mảnh nhỏ (`OrderSpecs`), chỉ `.and(...)` những bộ lọc người dùng thật sự điền để câu SQL cuối gọn và tận dụng được index.
2. **Bảo mật & phòng thủ:** mọi giá trị bind qua Criteria API (không bao giờ nối chuỗi), escape `%` và `_` trong từ khoá `LIKE`, lọc cột `Sort` qua whitelist các cột có index, và chặn trần `pageSize` (ví dụ ≤ 100).
3. **Hiệu năng bảng lớn:** tránh `like '%x%'` (chuyển sang tiền tố + index `lower(email) text_pattern_ops` hoặc `pg_trgm`); đổi `Page` sang `Slice` hoặc viết `countQuery` gọn nếu đếm chậm; đánh index ghép theo các tổ hợp lọc thực tế hay dùng nhất.
4. **Biết giới hạn:** nếu yêu cầu tiến hoá sang tìm kiếm toàn văn có xếp hạng độ liên quan và gợi ý chính tả, đề xuất Elasticsearch.

**Follow-up hay gặp:**
- *"Vì sao câu `(:x is null or col = :x)` chậm dù mọi cột đều có index?"* → Vì câu SQL không đổi với mọi tổ hợp tham số, database lập một kế hoạch thực thi tổng quát duy nhất cho prepared statement — mà kế hoạch an toàn nhất cho trường hợp tất cả là `null` lại là `Seq Scan` toàn bảng.
- *"Khi nào bạn đề xuất Elasticsearch thay vì tối ưu tiếp PostgreSQL?"* → Khi cần full-text search tiếng Việt (tokenization, bỏ dấu, đồng nghĩa), tính điểm relevance/boosting, facet/aggregation theo nhiều chiều trên hàng chục triệu bản ghi mà B-tree hoặc `pg_trgm` không đáp ứng được độ trễ.

**Bị trừ điểm:** đề xuất viết một câu `@Query` với `(:x is null or ...)` cho cả 8 bộ lọc, nhận nguyên `Pageable` từ request không lọc `Sort`, hoặc nối chuỗi SQL.
:::

## Key takeaways

- Chọn công cụ theo nhu cầu: derived query cho 1–2 điều kiện, `@Query` JPQL cho join cố định và DTO record, native SQL cho tính năng riêng DB.
- Derived query và JPQL được kiểm tra fail-fast lúc khởi động; native SQL chỉ lỗi lúc chạy nên bắt buộc test trên Testcontainers đúng DB production.
- Bộ lọc động dùng `Specification` hoặc Querydsl để chỉ ghép điều kiện được điền, tránh anti-pattern `(:x is null or ...)` làm mất index.
- Không bao giờ nối chuỗi vào JPQL/SQL; luôn escape `%`/`_` cho `LIKE`, chặn trần `pageSize` và lọc cột `Sort` qua whitelist.
- `Page` chạy thêm câu `count(*)`; với bảng lớn hãy chuyển sang `Slice` hoặc khai báo `countQuery` gọn hơn.
- Tránh derived `deleteBy...` trên tập dữ liệu lớn vì nó tải từng entity; dùng `@Modifying @Query` theo lô và lưu ý nó bỏ qua cascade và `@Version`.
