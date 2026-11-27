---
id: art-spring-data-jpa-queries
slug: spring-data-jpa-queries
title: "Truy vấn với Spring Data JPA: derived query, @Query, Specification và tìm kiếm động"
summary: "Các cách viết truy vấn trong Spring Data JPA và khi nào dùng cách nào: derived query, @Query JPQL, native query, Specification cho bộ lọc động, phân trang, cùng các bẫy SQL injection và truy vấn chậm."
topic: spring
subtopic: "Data JPA"
level: intermediate
readTimeMin: 25
tags: [spring-data-jpa, jpql, derived-query, specification, native-query, dynamic-query]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-37, q-spring-38]
relatedArticles: [spring-data-jpa-basics, spring-data-jpa-relationships, spring-data-jpa-performance, database-index-basics, spring-multi-tenancy]
---

Màn hình quản trị đơn hàng có tám ô lọc, ô nào cũng có thể để trống: trạng thái, khoảng ngày, khách hàng, tổng tiền, mã giảm giá... Viết một method repository cho mỗi tổ hợp bộ lọc là không thể. Còn nối chuỗi SQL bằng tay thì mở cửa cho SQL injection.

Bài này đi qua mọi cách viết truy vấn mà Spring Data JPA cung cấp, từ method có tên dài tới Specification, để bạn chọn đúng công cụ cho từng việc.

## 1. Tổng quan: truy vấn trong Spring Data JPA là gì và tại sao cần chọn đúng cách

Mục này trả lời ba câu hỏi: Spring Data JPA cho bạn những cách nào để lấy dữ liệu, mỗi cách giải quyết bài toán gì, và khi nào nên bỏ JPA để viết SQL.

### 1.1 Vấn đề cần giải quyết

Back-office của **ShopNow** có ba nhu cầu truy vấn khác nhau:

- **Truy vấn đơn giản, cố định:** "lấy đơn theo mã", "10 đơn mới nhất của khách".
- **Truy vấn cố định nhưng phức tạp:** "doanh thu theo ngày của 30 ngày gần nhất", cần `GROUP BY` và hàm riêng của PostgreSQL.
- **Truy vấn động:** màn hình tìm kiếm đơn với 8 bộ lọc tuỳ chọn, có phân trang, và sắp xếp theo cột người dùng chọn.

Ban đầu đội viết mọi thứ bằng tên method. Tới lúc xuất hiện method `findByStatusAndCreatedAtBetweenAndCustomerEmailContainingIgnoreCaseAndTotalGreaterThanEqualOrderByCreatedAtDesc` thì không ai đọc nổi nữa.

Với màn hình tìm kiếm, một lập trình viên nối chuỗi kiểu `"... where email like '%" + keyword + "%'"`. Trong một đợt kiểm thử bảo mật, người kiểm thử đã rút được toàn bộ bảng khách hàng qua chính ô tìm kiếm đó.

### 1.2 Truy vấn trong Spring Data JPA là gì

**Spring Data JPA** cho phép bạn khai báo repository dưới dạng interface; Spring tự sinh phần cài đặt lúc khởi động. Riêng phần truy vấn, có năm cách chính:

- **Derived query:** Spring đọc **tên method** (như `findByStatus`) và tự tạo truy vấn.
- **`@Query` với JPQL:** bạn tự viết truy vấn bằng **JPQL**. JPQL là ngôn ngữ giống SQL, nhưng thao tác trên entity và field Java thay vì bảng và cột.
- **`@Query` với native SQL:** bạn viết SQL thật của database, nên dùng được mọi tính năng riêng như hàm cửa sổ hay JSON của PostgreSQL.
- **Specification:** dựng điều kiện `WHERE` bằng code Java, ghép được từng mảnh. Rất hợp cho bộ lọc động.
- **Query by Example** và **Querydsl:** hai lựa chọn khác cho truy vấn động. Querydsl cần thêm thư viện và một bước sinh code.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới việc gọi món ở nhà hàng.

- **Derived query** là thực đơn có sẵn: gọi tên món là xong, nhưng chỉ có những món trong thực đơn.
- **JPQL** là dặn đầu bếp công thức, bằng ngôn ngữ chung của nghề nấu ăn.
- **Native SQL** là tự vào bếp nấu: làm được mọi thứ, nhưng đổi sang bếp khác (đổi database) thì phải học lại.
- **Specification** là quầy tự chọn: khách thích gì lấy nấy, ghép tuỳ ý.

```text
   Repository interface
        │  Spring Data đọc lúc khởi động
        ├─ findByStatus(...)         -> derived query  -> JPQL -> SQL
        ├─ @Query("select o ...")    -> JPQL           -> SQL
        ├─ @Query(nativeQuery=true)  -> SQL gửi thẳng
        └─ findAll(Specification)    -> Criteria API   -> SQL
                                               Hibernate dịch, JDBC gửi đi
```

### 1.3 Dùng để làm gì

- **Tra cứu theo khoá nghiệp vụ**, như tìm đơn theo mã, khách theo email: dùng derived query.
- **Truy vấn có join và điều kiện cố định**, như đơn chưa thanh toán quá 24 giờ kèm thông tin khách: dùng `@Query` JPQL.
- **Báo cáo, thống kê**, như doanh thu theo ngày, top sản phẩm bán chạy: dùng JPQL trả DTO, hoặc native SQL.
- **Tìm kiếm với nhiều bộ lọc tuỳ chọn**, như màn hình quản trị, trang lọc sản phẩm: dùng Specification hoặc Querydsl.
- **Truy vấn dùng tính năng riêng của database**, như tìm trong cột JSONB, full-text search của PostgreSQL: dùng native SQL.

### 1.4 Vì sao chọn cách nào (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Derived query | Không viết truy vấn, Spring kiểm tra lúc khởi động | Tên dài khó đọc, không có join phức tạp, không có `GROUP BY` | 1–2 điều kiện đơn giản |
| `@Query` JPQL | Rõ ràng, độc lập database, kiểm tra cú pháp lúc khởi động | Không có hàm riêng của database, vẫn là chuỗi | Truy vấn cố định có join |
| Native SQL | Mọi tính năng của database | Gắn với một database, không được kiểm tra lúc khởi động | Báo cáo, tính năng riêng PostgreSQL |
| Specification | Ghép điều kiện động an toàn, tái sử dụng | Code Criteria API dài, khó đọc | Bộ lọc tuỳ chọn |
| Querydsl | Truy vấn động type-safe, dễ đọc hơn Criteria | Thêm thư viện và bước sinh code | Dự án có nhiều truy vấn động |

**Khi nào không nên dùng JPA để truy vấn:**

- **Báo cáo nặng**, quét hàng triệu dòng trên nhiều bảng. Tải entity vào persistence context lúc này chỉ tốn bộ nhớ. Hãy dùng `JdbcClient` (Spring 6.1+) hoặc jOOQ, hoặc chuyển sang một kho dữ liệu phân tích.
- **Tìm kiếm toàn văn có xếp hạng độ liên quan** trên dữ liệu lớn: dùng công cụ chuyên dụng như Elasticsearch.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Data JPA cơ bản](spring-data-jpa-basics) (entity, repository, persistence context). Nên đọc kèm [Quan hệ entity trong JPA](spring-data-jpa-relationships).

- **Mục 2**: thuật ngữ: JPQL, derived query, Specification, Pageable, projection.
- **Mục 3**: Spring biến tên method và Specification thành SQL ra sao, khi nào lỗi được phát hiện.
- **Mục 4**: viết từng loại truy vấn cho ShopNow, kết thúc bằng màn hình tìm kiếm đơn.
- **Mục 5–6**: các bẫy (injection, `LIKE`, điều kiện `IS NULL OR`, đếm chậm) và cách chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn biết với mỗi yêu cầu truy vấn nên dùng cách nào, và viết được một màn hình tìm kiếm động an toàn, có phân trang.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **JPQL** | Ngôn ngữ truy vấn của JPA, viết trên entity và field | `select o from Order o where o.status = :status` |
| **Derived query** | Truy vấn suy ra từ tên method | `findByCustomerIdAndStatus` |
| **Named parameter** | Tham số đặt tên, giá trị được bind riêng, không nối chuỗi | `:status` + `@Param("status")` |
| **Criteria API** | API Java chuẩn của JPA để dựng truy vấn bằng object | `cb.equal(root.get("status"), s)` |
| **Specification** | Interface của Spring Data bọc một điều kiện Criteria, ghép bằng `and`/`or` | `hasStatus(PAID).and(createdAfter(d))` |
| **`Pageable`** | Thông tin trang: số trang, kích thước, sắp xếp | `PageRequest.of(0, 20, Sort.by("createdAt").descending())` |
| **`Page` / `Slice`** | Kết quả có phân trang; `Page` có tổng số phần tử (thêm câu `count`), `Slice` chỉ biết có trang sau không | `Page<OrderRow>` |
| **Projection** | Chỉ lấy một số cột vào interface hoặc record thay vì cả entity | `record OrderRow(Long id, String code)` |
| **`@Modifying`** | Đánh dấu `@Query` là câu `UPDATE`/`DELETE` | Huỷ hàng loạt đơn quá hạn |

**Mô hình tư duy:** dù viết bằng cách nào, kết quả cuối cùng vẫn là một câu SQL có tham số được bind. Khi chọn cách viết, hãy trả lời ba câu hỏi:

1. Truy vấn **cố định** hay **động**?
2. Có cần **tính năng riêng** của database không?
3. Trả về **entity để sửa**, hay **DTO để hiển thị**?

Từ đó suy ra lựa chọn:

- cố định và đơn giản: derived query;
- cố định và phức tạp: `@Query`;
- động: Specification;
- cần SQL riêng của database: native query.

## 3. Cơ chế hoạt động

Mục này giải thích điều gì xảy ra phía sau một method repository, và vì sao một số lỗi được phát hiện ngay lúc khởi động còn số khác chỉ lộ ra khi chạy.

### 3.1 Spring sinh cài đặt repository lúc khởi động

1. Spring quét các interface kế thừa `Repository` (thường là `JpaRepository`), và tạo một **proxy** cho mỗi interface.
2. Với từng method, Spring chọn cách tạo truy vấn theo thứ tự ưu tiên:
   - có `@Query` thì dùng nó;
   - nếu không, có named query trùng tên thì dùng named query;
   - nếu vẫn không, **phân tích tên method**.
3. Truy vấn JPQL, dù viết tay hay suy ra từ tên, được Hibernate **phân tích ngay lúc khởi động**. Sai tên field hay sai cú pháp làm ứng dụng không khởi động được, kèm thông báo chỉ rõ method nào.
4. Native query thì Hibernate không hiểu được. Lỗi cú pháp hay sai tên cột chỉ lộ ra khi method được gọi lần đầu.

**Hệ quả thực tế:** một test chỉ cần khởi động ứng dụng (hoặc `@DataJpaTest`) là đã bắt được phần lớn lỗi của derived query và JPQL. Riêng native query cần test chạy thật trên database giống production, ví dụ bằng Testcontainers.

### 3.2 Tên method được phân tích ra sao

Spring tách tên method thành hai phần: **chủ ngữ** (làm gì, lấy bao nhiêu) và **vị ngữ** (điều kiện và sắp xếp). Ví dụ:

```text
findTop10ByCustomerIdAndStatusInOrderByCreatedAtDesc(Long customerId, List<Status> s)
└─┬─┘└─┬─┘  └────┬───┘   └──┬───┘   └──────┬───────┘
 hành  giới   điều kiện 1  điều kiện 2  sắp xếp
 động  hạn    (= ?)        (IN (?))
-> select o from Order o
   where o.customer.id = ?1 and o.status in ?2
   order by o.createdAt desc  fetch first 10 rows
```

Ba quy tắc khi đọc tên method:

- `CustomerId` được hiểu là đi theo quan hệ `customer`, rồi tới field `id` của nó.
- Mỗi điều kiện ứng với một tham số của method, theo đúng thứ tự.
- Các từ khoá hay dùng: `And`, `Or`, `Between`, `LessThan`, `GreaterThanEqual`, `IsNull`, `In`, `Like`, `Containing`, `StartingWith`, `IgnoreCase`, `OrderBy...Asc/Desc`, `Top`/`First`, `exists...By`, `count...By`, `delete...By`.

Hệ quả: derived query rất tốt cho 1–2 điều kiện. Từ 3 điều kiện trở lên, tên method trở nên khó đọc, và nên chuyển sang `@Query`.

### 3.3 Specification ghép điều kiện thành một câu WHERE

**Specification** là một hàm nhận ba thứ: `root` (entity gốc), `query`, và `CriteriaBuilder`. Hàm này trả về một điều kiện (`Predicate`).

Bạn ghép nhiều Specification bằng `and`/`or` để tạo thành một cây điều kiện. Hibernate dịch cả cây thành **một** câu SQL duy nhất, trong đó mọi giá trị đều là tham số được bind.

```text
 spec = all()                                   (luôn đúng)
      .and(hasStatus(PAID))          nếu status != null
      .and(createdBetween(from, to)) nếu có khoảng ngày
      .and(customerEmailLike("an"))  nếu có từ khoá

 -> where o.status = ? and o.created_at between ? and ?
      and lower(c.email) like ?
```

Điểm mấu chốt: bộ lọc nào **để trống thì không thêm điều kiện**. Câu SQL cuối cùng chỉ chứa đúng những điều kiện người dùng đã chọn.

Database nhận được câu SQL gọn, nên chọn được index phù hợp. Cách này khác hẳn kiểu viết một câu `(:status is null or o.status = :status)` cho mọi bộ lọc; mục 5.3 giải thích vì sao kiểu đó chậm.

### 3.4 Phân trang sinh thêm câu đếm

Khi method trả về `Page<T>`, Spring chạy **hai** câu SQL:

1. câu lấy dữ liệu, có `LIMIT/OFFSET`;
2. câu `select count(...)` để biết tổng số phần tử.

Với `@Query` có join phức tạp, Spring tự suy ra câu đếm bằng cách sửa câu gốc. Đôi khi nó suy sai, hoặc ra một câu đếm rất chậm. Khi đó bạn khai báo `countQuery` riêng.

Nếu method trả về `Slice<T>`, không có câu đếm nào. Spring chỉ lấy dư một phần tử để biết còn trang sau hay không.

Một lưu ý nữa: với bảng rất lớn, `OFFSET` lớn cũng chậm. Cách phân trang bằng keyset nằm ở bài [Hiệu năng Spring Data JPA](spring-data-jpa-performance).

## 4. Sử dụng trong thực tế

Mục này viết các truy vấn của ShopNow theo độ phức tạp tăng dần, kết thúc bằng màn hình tìm kiếm đơn hàng.

### 4.1 Derived query cho tra cứu đơn giản

Đoạn code dưới đây khai báo các truy vấn tra cứu thường ngày. Để ý cách chọn kiểu trả về:

- `Optional` khi có tối đa một kết quả;
- `List` khi có thể có nhiều kết quả;
- `boolean` khi chỉ cần kiểm tra tồn tại.

```java
public interface OrderRepository extends JpaRepository<Order, Long>,
                                         JpaSpecificationExecutor<Order> {

    Optional<Order> findByCode(String code);

    List<Order> findTop10ByCustomerIdOrderByCreatedAtDesc(Long customerId);

    boolean existsByCustomerIdAndStatus(Long customerId, OrderStatus status);

    long countByStatusAndCreatedAtAfter(OrderStatus status, Instant after);
}
```

Hai điểm đáng chú ý:

- `existsBy...` sinh câu SQL chỉ lấy tối đa một dòng, nên rẻ hơn `findBy...` rồi kiểm tra danh sách rỗng.
- `JpaSpecificationExecutor` thêm vào repository các method như `findAll(Specification, Pageable)`, dùng ở mục 4.5.

### 4.2 `@Query` với JPQL cho truy vấn có join

Khi cần join và nhiều điều kiện cố định, viết JPQL rõ ràng hơn một tên method dài. Đoạn code dưới đây tìm các đơn chờ thanh toán quá hạn, kèm thông tin khách hàng trong cùng một câu truy vấn. Để ý `join fetch` và các named parameter.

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

Ba điểm trong đoạn code:

- Giá trị của `:status`, `:before` được bind thành tham số JDBC, không bao giờ bị ghép vào chuỗi SQL. Nhờ vậy không có SQL injection.
- `join fetch` tải luôn `customer` trong cùng câu, tránh phải chạy thêm một truy vấn cho từng đơn.
- Text block (`"""`, có từ Java 15) giúp JPQL nhiều dòng dễ đọc.

### 4.3 Trả DTO thay vì entity cho màn hình danh sách

Màn hình danh sách chỉ cần vài cột, và không định sửa gì, nên không cần entity đầy đủ. Đoạn code dưới đây dùng **constructor expression** của JPQL (`select new ...`) để tạo thẳng record từ kết quả truy vấn.

```java
public record OrderRow(Long id, String code, String customerEmail,
                       BigDecimal total, OrderStatus status, Instant createdAt) {}

@Query("""
       select new com.shopnow.order.OrderRow(
              o.id, o.code, c.email, o.total, o.status, o.createdAt)
       from Order o join o.customer c
       where o.customer.id = :customerId
       """)
Page<OrderRow> findRowsByCustomer(@Param("customerId") Long customerId, Pageable pageable);
```

Kết quả:

- câu SQL chỉ chọn 6 cột;
- không entity nào đi vào persistence context, nên không tốn chi phí dirty checking;
- không có nguy cơ lỗi lazy loading.

Spring Data cũng hỗ trợ **interface projection** và **class-based projection** cho derived query. So sánh chi tiết các loại projection nằm ở bài Hiệu năng Spring Data JPA.

### 4.4 Native SQL cho báo cáo dùng tính năng riêng

Báo cáo doanh thu theo ngày cần ra đủ 30 dòng, kể cả những ngày không có đơn nào. Việc này cần hàm `generate_series` và `date_trunc` của PostgreSQL. JPQL không có các hàm này, nên dùng native query trả về một interface projection.

```java
public interface DailyRevenue {
    LocalDate getDay();
    BigDecimal getRevenue();
}

@Query(value = """
       select d::date as day, coalesce(sum(o.total), 0) as revenue
       from generate_series(current_date - 29, current_date, interval '1 day') d
       left join orders o
              on date_trunc('day', o.created_at) = d and o.status = 'PAID'
       group by d order by d
       """, nativeQuery = true)
List<DailyRevenue> revenueLast30Days();
```

Ba điều cần lưu ý:

- **Alias cột phải khớp tên getter.** Cột `day` ứng với `getDay()`, cột `revenue` ứng với `getRevenue()`.
- **Phải test với PostgreSQL thật.** Truy vấn gắn chặt với PostgreSQL, nên test bằng Testcontainers, không dùng H2.
- **Cẩn thận với index.** Điều kiện `date_trunc('day', o.created_at) = d` không dùng được index thông thường trên `created_at`. Với bảng lớn, hãy viết lại thành khoảng: `o.created_at >= d and o.created_at < d + interval '1 day'`.

### 4.5 Màn hình tìm kiếm đơn với Specification

Đây là lời giải cho màn hình 8 bộ lọc ở mục 1.1. Bước đầu tiên là định nghĩa từng mảnh điều kiện nhỏ, mỗi mảnh làm đúng một việc:

```java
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

Mỗi mảnh nhận giá trị qua tham số, và để Criteria API tự bind giá trị đó. Vì vậy không có SQL injection.

Riêng `customerEmailStartsWith` còn thoát hai ký tự đặc biệt `%` và `_`. Nếu không, người dùng có thể gõ `%` để biến từ khoá thành một mẫu tìm kiếm quét toàn bảng.

Bước tiếp theo: service ghép các mảnh lại, chỉ với những bộ lọc người dùng thật sự điền. Để ý hai chỗ: điểm xuất phát là một điều kiện "luôn đúng", và kích thước trang bị giới hạn.

```java
@Transactional(readOnly = true)
public Page<Order> search(OrderFilter f, int page, int size, String sortField) {
    Specification<Order> spec = (root, q, cb) -> cb.conjunction();   // luôn đúng
    if (f.status() != null)       spec = spec.and(OrderSpecs.hasStatus(f.status()));
    if (f.from() != null && f.to() != null)
                                  spec = spec.and(OrderSpecs.createdBetween(f.from(), f.to()));
    if (f.minTotal() != null)     spec = spec.and(OrderSpecs.totalAtLeast(f.minTotal()));
    if (StringUtils.hasText(f.email()))
                                  spec = spec.and(OrderSpecs.customerEmailStartsWith(f.email()));

    Set<String> allowedSort = Set.of("createdAt", "total", "code");  // chỉ cho sắp theo cột có index
    String field = allowedSort.contains(sortField) ? sortField : "createdAt";
    Pageable pageable = PageRequest.of(page, Math.min(size, 100),
                                       Sort.by(Sort.Direction.DESC, field));
    return orderRepository.findAll(spec, pageable);
}
```

Kết quả với vài tổ hợp bộ lọc:

- Lọc theo trạng thái và ngày tạo: sinh câu `where o.status=? and o.created_at between ? and ?`.
- Không điền bộ lọc nào: sinh câu không có điều kiện, nhưng vẫn có `limit 100`.

Danh sách cột được phép sắp xếp được kiểm soát bằng `allowedSort`. Nhờ vậy người dùng không thể gửi `sort=password`, hay sắp theo một cột không có index trên bảng hàng triệu dòng.

**Khi màn hình cần DTO thay vì entity**, có hai cách chắc chắn:

- dùng Specification để lấy danh sách id của trang hiện tại, rồi truy vấn DTO theo các id đó;
- hoặc chuyển sang Querydsl, vốn cho phép chọn cột tự do trong truy vấn động.

### 4.6 Cập nhật hàng loạt bằng `@Modifying`

Job ban đêm huỷ mọi đơn chờ thanh toán quá 24 giờ. Tải từng entity lên để đổi trạng thái là lãng phí; một câu `UPDATE` là đủ. Để ý giá trị enum trong JPQL được viết bằng tên đầy đủ của class enum:

```java
@Modifying(clearAutomatically = true, flushAutomatically = true)
@Query("""
       update Order o set o.status = com.shopnow.order.OrderStatus.CANCELLED, o.cancelledAt = :now
       where o.status = com.shopnow.order.OrderStatus.PENDING_PAYMENT and o.createdAt < :before
       """)
int cancelStaleOrders(@Param("before") Instant before, @Param("now") Instant now);
```

Hai tuỳ chọn của `@Modifying` giữ persistence context nhất quán:

- `flushAutomatically` ghi các thay đổi đang chờ xuống database **trước** khi chạy câu `UPDATE`.
- `clearAutomatically` xoá persistence context **sau** đó, để không còn entity nào mang trạng thái cũ.

Lưu ý: câu `UPDATE` này bỏ qua callback (`@PreUpdate`), auditing, và optimistic lock (`@Version` không tự tăng). Nếu hệ thống dựa vào những cơ chế đó, bạn phải tự cập nhật chúng ngay trong câu truy vấn. Cách dùng `@Modifying` cơ bản đã có ở bài [Spring Data JPA cơ bản](spring-data-jpa-basics).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây hoặc mở lỗ hổng bảo mật, hoặc làm truy vấn chậm dần khi dữ liệu lớn lên.

### 5.1 Nối chuỗi vào truy vấn

- **Triệu chứng:** kiểm thử bảo mật rút được dữ liệu qua ô tìm kiếm; log có câu SQL lạ chứa `' OR '1'='1`.
- **Nguyên nhân:** dựng JPQL hoặc SQL bằng cách nối giá trị người dùng nhập, kiểu `"... where email like '%" + keyword + "%'"`, kể cả khi dùng `EntityManager.createQuery`. Lưu ý JPQL cũng bị injection y như SQL.
- **Cách phát hiện:** tìm các lời gọi `createQuery(` và `createNativeQuery(` có dấu `+` trong code; các công cụ quét tĩnh (SonarQube, Semgrep) có quy tắc riêng cho lỗi này.
- **Cách sửa:** luôn dùng named parameter hoặc Specification. Phần không bind được (như tên cột sắp xếp) phải lấy từ một danh sách cho phép, như mục 4.5.

:::pitfall `Sort` từ request cũng là đầu vào người dùng
Nếu nhận `Pageable` trực tiếp từ query string, người dùng có thể sắp xếp theo bất kỳ field nào của entity, kể cả field nhạy cảm hoặc biểu thức tốn kém.

Hãy kiểm tra field sắp xếp theo một danh sách cho phép.
:::

### 5.2 `LIKE '%từ khoá%'` trên bảng lớn

- **Triệu chứng:** ô tìm kiếm chạy nhanh lúc đầu, vài tháng sau mất 5–10 giây; CPU của database tăng vọt khi nhiều người tìm cùng lúc.
- **Nguyên nhân:** `Containing` sinh ra `like '%x%'`. Mẫu bắt đầu bằng `%` và hàm `lower(...)` đều không dùng được index B-tree thông thường, nên database phải quét toàn bảng.
- **Cách phát hiện:** `EXPLAIN ANALYZE` cho thấy `Seq Scan` trên bảng lớn; câu truy vấn xuất hiện trong slow query log.
- **Cách sửa:** chọn một trong ba hướng:
  - đổi yêu cầu sang "bắt đầu bằng" (`StartingWith`), kèm index phù hợp. Với PostgreSQL: index trên `lower(email)` với `text_pattern_ops`;
  - nếu thật sự cần tìm ở giữa chuỗi, dùng index trigram (`pg_trgm`);
  - hoặc dùng công cụ tìm kiếm chuyên dụng.

### 5.3 Một câu truy vấn "tất cả trong một" với `IS NULL OR`

- **Triệu chứng:** màn hình tìm kiếm chậm với mọi tổ hợp bộ lọc, dù từng cột đều có index.
- **Nguyên nhân:** cả màn hình dùng một `@Query` duy nhất, kiểu `where (:status is null or o.status = :status) and (:email is null or c.email = :email) ...`.

  Với prepared statement, database thường lập **một kế hoạch chung** cho mọi tổ hợp giá trị. Kế hoạch an toàn nhất cho mọi tổ hợp lại là quét toàn bảng. Ngoài ra, một số driver còn báo lỗi kiểu dữ liệu khi tham số là `null`.
- **Cách phát hiện:** chạy `EXPLAIN` với vài tổ hợp tham số; thời gian truy vấn gần như không đổi dù bộ lọc rất hẹp.
- **Cách sửa:** dựng truy vấn động bằng Specification hoặc Querydsl, để câu SQL chỉ chứa những điều kiện thật sự được dùng.

### 5.4 Câu đếm chậm hơn câu lấy dữ liệu

- **Triệu chứng:** API danh sách mất 3 giây. Log SQL cho thấy câu lấy 20 dòng chỉ mất 20 ms, còn câu `count` mất gần 3 giây.
- **Nguyên nhân:** method trả `Page<T>` trên bảng hàng chục triệu dòng, nên câu đếm phải đếm mọi dòng khớp điều kiện. Thêm nữa, câu đếm tự suy ra từ `@Query` có thể còn giữ cả `join fetch` hoặc `order by` thừa.
- **Cách phát hiện:** bật log SQL hoặc metric theo từng câu truy vấn, rồi so thời gian của câu `count` với câu lấy dữ liệu.
- **Cách sửa:**
  - dùng `Slice<T>` khi giao diện chỉ cần nút "trang sau";
  - khai báo `countQuery` gọn hơn;
  - hiển thị số ước lượng ("hơn 10.000 kết quả") thay vì con số chính xác.

### 5.5 Derived query xoá từng dòng

- **Triệu chứng:** `deleteByCreatedAtBefore(date)` chạy hàng giờ, bộ nhớ tăng cao.
- **Nguyên nhân:** derived delete (`deleteBy...`) của Spring Data **tải mọi entity khớp điều kiện**, rồi gọi `remove()` cho từng cái. Nó làm vậy để cascade và callback vẫn chạy. Kết quả: một triệu dòng là một triệu entity trong bộ nhớ và một triệu câu `DELETE`.
- **Cách phát hiện:** log SQL có một câu `SELECT`, rồi tới hàng loạt câu `DELETE ... WHERE id = ?`.
- **Cách sửa:** dùng `@Modifying @Query("delete from ...")`, chạy theo từng lô. Nhớ rằng cách này bỏ qua cascade, nên phải tự xoá dữ liệu ở bảng con trước.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tổng hợp cách chọn công cụ truy vấn theo yêu cầu.

| Yêu cầu | Lựa chọn | Lý do |
|---|---|---|
| Tìm theo 1–2 field | Derived query | Không viết truy vấn, kiểm tra lúc khởi động |
| Truy vấn cố định có join, điều kiện phức tạp | `@Query` JPQL | Rõ ràng, độc lập database |
| Màn hình danh sách chỉ đọc | JPQL constructor expression hoặc projection | Ít cột, không vào persistence context |
| Báo cáo dùng hàm riêng của database | Native query | JPQL không có |
| Bộ lọc tuỳ chọn | Specification (hoặc Querydsl) | SQL chỉ chứa điều kiện cần thiết, an toàn |
| Cập nhật, xoá hàng loạt | `@Modifying @Query` | Một câu SQL thay vì tải từng entity |
| Báo cáo cực nặng, ETL | `JdbcClient`, jOOQ hoặc kho dữ liệu riêng | Tránh chi phí của ORM |

**Specification, Querydsl hay Query by Example?**

| Tiêu chí | Specification | Querydsl | Query by Example |
|---|---|---|---|
| Thêm thư viện | Không | Có, kèm sinh code | Không |
| Kiểm tra kiểu lúc biên dịch | Một phần (dùng metamodel) | Có | Có |
| Điều kiện khoảng, `OR`, join | Có | Có | Rất hạn chế |
| Độ dễ đọc | Trung bình | Tốt | Tốt cho trường hợp đơn giản |

Gợi ý chọn:

- **Specification** là lựa chọn mặc định hợp lý, vì có sẵn, không cần thêm gì.
- **Querydsl** đáng để thêm khi dự án có nhiều màn hình tìm kiếm phức tạp.
- **Query by Example** chỉ hợp với form lọc so khớp bằng, không có khoảng ngày, không có `OR`.

## 7. Góc phỏng vấn

Câu hỏi về truy vấn JPA thường bắt đầu bằng "có những cách nào" và kết thúc bằng một bài toán thiết kế như màn hình tìm kiếm.

:::interview "Spring Data JPA có những cách viết truy vấn nào? Khi nào dùng cách nào?"
**Câu trả lời tốt:**

- **Derived query** cho 1–2 điều kiện đơn giản; Spring kiểm tra nó ngay lúc khởi động.
- **`@Query` JPQL** cho truy vấn cố định có join; trả DTO bằng constructor expression khi chỉ để hiển thị.
- **Native query** khi cần tính năng riêng của database; chấp nhận gắn với database đó, và phải test với database thật.
- **Specification hoặc Querydsl** cho bộ lọc động.
- **`@Modifying`** cho cập nhật hàng loạt; lưu ý nó bỏ qua persistence context, callback và `@Version`.

Dù dùng cách nào, mọi giá trị đều phải đi qua tham số được bind.

**Câu trả lời bị trừ điểm:** chỉ biết derived query, hoặc "dùng native query cho nhanh" mà không nêu trade-off.
:::

:::interview "Làm màn hình tìm kiếm đơn hàng có 8 bộ lọc tuỳ chọn, bạn làm thế nào?"
**Câu trả lời tốt:**

1. **Dùng Specification.** Mỗi bộ lọc là một mảnh điều kiện nhỏ, chỉ được ghép vào khi người dùng điền. Câu SQL cuối cùng chỉ chứa điều kiện cần thiết, nên database chọn được index phù hợp.
2. **An toàn:** mọi giá trị đều được bind; tên cột sắp xếp lấy từ danh sách cho phép; kích thước trang có giới hạn.
3. **Hiệu năng với bảng lớn:** tránh `like '%x%'`; cân nhắc `Slice` thay cho `Page` để bỏ câu đếm; tạo index cho các tổ hợp lọc phổ biến, dựa trên thống kê sử dụng thật.
4. **Biết giới hạn:** nếu yêu cầu là tìm kiếm toàn văn có xếp hạng độ liên quan, đề xuất Elasticsearch.

**Câu trả lời bị trừ điểm:** một câu `@Query` với `(:x is null or ...)` cho mọi field, hoặc nối chuỗi SQL.
:::

## Key takeaways

- Derived query cho 1–2 điều kiện; `@Query` JPQL cho truy vấn cố định phức tạp; native SQL khi cần tính năng riêng của database.
- JPQL và derived query được kiểm tra lúc khởi động; native query chỉ lỗi khi chạy, phải test với database thật.
- Bộ lọc động dùng Specification hoặc Querydsl: chỉ thêm điều kiện được điền, tránh `(:x is null or ...)`.
- Không nối chuỗi vào JPQL/SQL; field sắp xếp từ request phải qua danh sách cho phép.
- `Page` chạy thêm câu đếm; dùng `Slice` hoặc `countQuery` riêng khi bảng lớn.
- `deleteBy...` tải từng entity; xoá, cập nhật hàng loạt dùng `@Modifying @Query`, nhớ nó bỏ qua cascade và `@Version`.
