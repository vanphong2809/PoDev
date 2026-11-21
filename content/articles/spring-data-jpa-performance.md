---
id: art-spring-data-jpa-performance
slug: spring-data-jpa-performance
title: "Hiệu năng Spring Data JPA: LAZY/EAGER, N+1, Open Session in View và phân trang"
summary: "Vì sao JPA sinh quá nhiều câu SQL, LAZY và EAGER khác nhau ra sao, LazyInitializationException và Open Session in View, xử lý N+1 bằng fetch join, @EntityGraph, batch fetch, và phân trang đúng cách."
topic: spring
subtopic: "Data JPA"
level: advanced
readTimeMin: 22
tags: [jpa, hibernate, n-plus-one, lazy-loading, open-session-in-view, entitygraph, pagination, projection]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-22, q-spring-23, q-spring-24]
relatedArticles: [spring-data-jpa-basics, spring-transactional, spring-data-jpa-relationships, spring-data-jpa-queries, spring-batch]
---

Phần lớn sự cố hiệu năng của service dùng JPA không nằm ở database chậm, mà ở **số lượng và hình dạng** câu SQL mà Hibernate sinh ra: một màn hình gọi 201 câu `SELECT`, một trang danh sách tải cả bảng vào bộ nhớ để phân trang, một request giữ connection suốt quá trình render JSON. Senior cần đọc được SQL do JPA sinh, biết vì sao nó sinh ra như vậy, và chọn đúng công cụ để sửa.

## 1. Tổng quan: hiệu năng JPA là gì và tại sao cần quan tâm

Mục này trả lời: vì sao JPA dễ sinh SQL kém hiệu quả, và có những nhóm vấn đề nào.

### 1.1 Vấn đề cần giải quyết

Màn hình "Lịch sử đơn hàng" của **ShopNow** hiển thị 20 đơn gần nhất, mỗi đơn kèm tên khách hàng và các dòng sản phẩm. Bốn hiện tượng xuất hiện khi lượng đơn tăng:

- API mất 1,2 giây. Log SQL cho thấy **41 câu `SELECT`** cho một request: 1 câu lấy đơn, 20 câu lấy khách hàng, 20 câu lấy dòng sản phẩm (số liệu minh hoạ).
- Đổi quan hệ sang `EAGER` để "lấy luôn một lần": màn hình **chi tiết một đơn** giờ cũng tải mọi dòng, mọi sản phẩm, mọi đánh giá của sản phẩm.
- Ở một API khác, chuyển entity sang DTO **sau khi** transaction kết thúc gây `LazyInitializationException`. Có người đề xuất bật Open Session in View để "hết lỗi".
- Trang quản trị phân trang đơn kèm dòng sản phẩm bằng `JOIN FETCH` + `Pageable`. Bộ nhớ tăng vọt; log Hibernate có cảnh báo "applying in memory".

### 1.2 Hiệu năng JPA là gì

Hiệu năng của JPA chủ yếu là bài toán **kiểm soát dữ liệu nào được nạp, khi nào, bằng bao nhiêu câu SQL**. Ba khái niệm chính:

- **Fetch type**: quan hệ được nạp **ngay** cùng entity (`EAGER`) hay **khi chạm tới** lần đầu (`LAZY`).
- **Fetch strategy**: nạp dữ liệu liên quan **bằng cách nào**: một câu `JOIN`, nhiều câu riêng lẻ, hay theo lô.
- **Hình dạng kết quả**: nạp **entity đầy đủ** (được theo dõi, nặng) hay chỉ **các cột cần thiết** (projection/DTO).

Hình dung đặt món ở nhà hàng. LAZY là gọi món nào mang món đó, mỗi lần một chuyến bếp: gọi 20 món là 20 chuyến (N+1). EAGER là bếp mang ra **mọi món có thể ăn kèm**, kể cả món không ai gọi. Fetch join là gọi cả bữa trong **một lần**, chỉ những món cần. Phép so sánh dừng ở chỗ: "một chuyến" với database còn có cái giá riêng là một kết quả `JOIN` có thể lặp dữ liệu rất nhiều dòng.

```text
 N+1:          SELECT orders ... LIMIT 20                     (1)
               SELECT customer WHERE id = ?   x 20            (N)
               SELECT lines    WHERE order_id = ?  x 20       (N)

 Fetch join:   SELECT o, c FROM orders o JOIN customer c ...  (1)
 Batch fetch:  SELECT lines WHERE order_id IN (?, ?, ..., ?)  (1 cho mỗi lô)
```

### 1.3 Dùng để làm gì

- **Màn hình danh sách** cần dữ liệu từ nhiều bảng.
- **API chi tiết** cần một entity kèm một vài quan hệ.
- **Phân trang** trên bảng lớn.
- **Báo cáo và màn hình chỉ đọc** chỉ cần vài cột.

### 1.4 Vì sao cần chọn đúng kỹ thuật (và khi nào không dùng JPA)

| Kỹ thuật | Giải quyết | Nhược điểm |
|---|---|---|
| LAZY mặc định cho mọi quan hệ | Không nạp thừa | Dễ sinh N+1 nếu không chủ động nạp |
| Fetch join (`JOIN FETCH`) | N+1 trong một câu | Nhân bản dòng; không phân trang được khi join collection |
| `@EntityGraph` | Như fetch join, khai báo trên repository | Cùng giới hạn với collection |
| Batch fetch (`default_batch_fetch_size`) | N+1 thành vài câu `IN` | Vẫn nhiều hơn một câu |
| Projection / DTO query | Chỉ lấy cột cần, không theo dõi | Không sửa được qua entity |

**Khi nào bỏ JPA:** màn hình báo cáo, tổng hợp nhiều bảng, xuất dữ liệu lớn: SQL trực tiếp (`JdbcClient`, jOOQ) rõ và nhanh hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Data JPA cơ bản](spring-data-jpa-basics) và [@Transactional từ A–Z](spring-transactional).

- **Mục 2**: thuật ngữ (fetch type, proxy LAZY, OSIV, cartesian product...).
- **Mục 3**: LAZY hoạt động thế nào; vì sao N+1 xảy ra; vì sao `JOIN FETCH` + phân trang nguy hiểm.
- **Mục 4**: sửa màn hình lịch sử đơn của ShopNow bằng nhiều cách; phân trang keyset; projection.
- **Mục 5–6**: các bẫy; bảng chọn kỹ thuật.
- **Mục 7**: phát hiện N+1 và đo lường trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn đọc được log SQL để chỉ ra N+1, chọn được giữa fetch join, entity graph, batch fetch và projection, và phân trang bảng lớn đúng cách.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`FetchType.LAZY`** | Quan hệ được nạp khi chạm tới lần đầu | `order.getLines()` mới chạy SQL |
| **`FetchType.EAGER`** | Quan hệ luôn được nạp cùng entity | Mặc định của `@ManyToOne`, `@OneToOne` |
| **LAZY proxy / collection wrapper** | Object đứng thay quan hệ chưa nạp | `Customer$HibernateProxy`, `PersistentBag` |
| **N+1** | 1 câu lấy danh sách + N câu lấy quan hệ của từng phần tử | 1 + 20 + 20 câu |
| **Fetch join** | `JOIN FETCH` trong JPQL để nạp quan hệ cùng câu | `select o from Order o join fetch o.customer` |
| **`@EntityGraph`** | Khai báo các quan hệ cần nạp cho một query | `@EntityGraph(attributePaths = "customer")` |
| **Batch fetch** | Nạp quan hệ của nhiều entity bằng một câu `IN` | `hibernate.default_batch_fetch_size=50` |
| **Open Session in View (OSIV)** | Giữ persistence context mở suốt request, tới khi render xong | `spring.jpa.open-in-view=true` (mặc định) |
| **Projection** | Query chỉ trả các cột cần, vào interface hoặc DTO | `record OrderSummary(Long id, String status)` |
| **Keyset pagination** | Phân trang bằng điều kiện "sau giá trị cuối" thay vì `OFFSET` | `where created_at < :lastSeen` |

**Mô hình tư duy:** với mỗi use case, hỏi "**cần những dữ liệu gì, từ bảng nào, bao nhiêu dòng**", rồi viết query nạp đúng thế. Fetch type trên entity chỉ là **mặc định**; mỗi query nên tự quyết định nạp gì.

## 3. Cơ chế hoạt động

Mục này giải thích bốn hiện tượng ở mục 1.1 từ bên trong Hibernate.

### 3.1 LAZY hoạt động thế nào

Khi nạp `Order` có `@ManyToOne(fetch = LAZY) Customer customer`:

1. Hibernate chạy `SELECT` bảng `orders`, đọc cột `customer_id`.
2. Thay vì nạp `Customer`, nó đặt vào field một **proxy**: object class con của `Customer`, chỉ biết id.
3. Lần đầu gọi một method lấy dữ liệu trên proxy (`order.getCustomer().getName()`), proxy dùng **persistence context hiện tại** để chạy `SELECT` bảng `customer`.
4. Nếu persistence context đã đóng (transaction kết thúc), bước 3 không thực hiện được: **`LazyInitializationException`**.

Collection LAZY (`@OneToMany`) tương tự, với một wrapper (`PersistentBag`) nạp toàn bộ collection khi chạm vào lần đầu.

**Mặc định của JPA:** `@ManyToOne` và `@OneToOne` là **EAGER**; `@OneToMany` và `@ManyToMany` là LAZY. Mặc định EAGER của `@ManyToOne` là nguồn N+1 rất phổ biến, vì EAGER không có nghĩa là "nạp bằng `JOIN`": với query JPQL, Hibernate nạp danh sách trước rồi chạy thêm câu riêng cho từng quan hệ EAGER chưa có trong persistence context.

Ba chi tiết của proxy LAZY trong Hibernate:

1. **Gọi `getId()` không kích hoạt nạp**: proxy đã biết id, nên `order.getCustomer().getId()` không chạy câu SQL nào. Các getter khác thì có.
2. **Proxy là class con sinh lúc chạy**, nên `customer.getClass()` trả về một class kiểu `Customer$HibernateProxy$...` chứ không phải `Customer`. `equals` viết bằng `getClass() != o.getClass()` sẽ coi proxy và entity thật là khác nhau; dùng `instanceof` (bài Java core, mục equals cho entity). `Hibernate.isInitialized(x)` cho biết proxy đã nạp chưa, `Hibernate.unproxy(x)` lấy object thật.
3. **`@OneToOne` ở phía không sở hữu quan hệ không lười được** (phía có `mappedBy`): Hibernate phải biết field là `null` hay có object, mà thông tin đó nằm ở bảng bên kia, nên nó luôn chạy truy vấn. Muốn lười thật cần bật bytecode enhancement, hoặc thiết kế lại thành `@ManyToOne` / chia sẻ khoá chính (`@MapsId`).

### 3.2 Vì sao N+1 xảy ra

Màn hình lịch sử đơn:

```text
List<Order> orders = repo.findTop20ByCustomerIdOrderByCreatedAtDesc(customerId);   // 1 câu
for (Order o : orders) {
    o.getCustomer().getName();      // proxy chưa nạp: 1 câu cho mỗi customer khác nhau
    o.getLines().size();            // collection chưa nạp: 1 câu cho mỗi đơn
}
```

1. Query đầu trả 20 đơn: **1 câu**.
2. Vòng lặp chạm vào `customer` của từng đơn: tối đa **20 câu** (ít hơn nếu nhiều đơn cùng khách, nhờ cache cấp 1).
3. Chạm vào `lines` của từng đơn: **20 câu**.

Mỗi câu có thể chỉ mất 1–2 ms, nhưng cộng thêm độ trễ mạng tới database cho từng câu, tổng thời gian tăng tuyến tính theo số đơn. Thường N+1 không lộ ra khi dev với 5 bản ghi, chỉ lộ ra trên production.

Việc chuyển entity sang JSON (Jackson gọi mọi getter) hoặc sang DTO bằng mapper cũng "chạm" vào mọi quan hệ, nên N+1 hay xảy ra **ngầm** ở đó.

**Batch fetch giảm N+1 thế nào** (cơ chế dùng ở mục 4.2): khi một proxy hoặc collection LAZY cần nạp, Hibernate không chỉ nạp đúng cái đó. Nó nhìn vào persistence context, gom thêm tối đa `default_batch_fetch_size` proxy hoặc collection **cùng loại** đang chờ nạp, rồi nạp tất cả bằng **một** câu `WHERE id IN (...)` (Hibernate 6 trên PostgreSQL dùng `= ANY(mảng)`). Với 20 đơn và kích thước lô 50, chạm vào `lines` của đơn đầu tiên nạp luôn `lines` của cả 20 đơn. Ưu điểm so với join fetch: không nhân dòng, không ảnh hưởng phân trang, và áp dụng tự động cho mọi chỗ, kể cả N+1 ngầm trong mapper. Nhược điểm: vẫn là 2–3 câu thay vì 1, và chỉ gom được những gì **đang có** trong persistence context.

### 3.3 Open Session in View

Spring Boot **mặc định bật** OSIV (`spring.jpa.open-in-view=true`) và in cảnh báo lúc khởi động. Với OSIV:

1. Một interceptor mở persistence context (`EntityManager`) **ngay đầu request**.
2. Transaction của service kết thúc, nhưng persistence context vẫn mở.
3. Controller và Jackson chạm vào quan hệ LAZY: vẫn nạp được, không có `LazyInitializationException`.
4. Persistence context chỉ đóng khi response đã ghi xong.

Cái giá: (1) N+1 vẫn xảy ra, chỉ bị che đi; (2) các câu nạp lười chạy **ngoài transaction**; (3) connection có thể bị giữ lâu hơn cần thiết, gồm cả thời gian render JSON. Đó là lý do bật OSIV để "hết lỗi" không phải là cách sửa.

### 3.4 Vì sao `JOIN FETCH` một collection + phân trang nguy hiểm

`select o from Order o join fetch o.lines` trả **một dòng SQL cho mỗi cặp (đơn, dòng sản phẩm)**: đơn có 5 dòng sản phẩm xuất hiện 5 lần. Nếu áp `LIMIT 20` ở SQL, bạn nhận 20 **dòng kết quả**, có thể chỉ là 4 đơn không đầy đủ dòng. Hibernate không thể phân trang đúng ở SQL, nên nó **tải toàn bộ kết quả vào bộ nhớ rồi mới cắt trang**, kèm cảnh báo:

```text
HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory
```

(Hibernate 5 dùng mã `HHH000104`.) Với bảng lớn, đây là nguyên nhân `OutOfMemoryError`. Có thể bật `hibernate.query.fail_on_pagination_over_collection_fetch=true` để biến cảnh báo thành lỗi ngay lúc phát triển.

Join fetch **quan hệ đơn** (`@ManyToOne`, như `customer`) thì không nhân dòng, phân trang bình thường.

### 3.5 Hibernate biến JPQL thành SQL thế nào, và cái giá của nó

Mỗi câu JPQL (kể cả câu Spring Data sinh từ tên method) đi qua: phân tích cú pháp, đối chiếu với mô hình entity, dịch sang SQL của dialect. Hibernate lưu kết quả trong **query plan cache** (mặc định tối đa 2.048 mục, `hibernate.query.plan_cache_max_size`), nên lần thứ hai cùng câu JPQL không phải dịch lại.

Cache theo **chuỗi JPQL**, nên chuỗi sinh động làm cache vô dụng và tốn bộ nhớ:

- Ghép giá trị vào chuỗi (`"... where o.status = '" + status + "'"`) sinh vô số chuỗi khác nhau, vừa hỏng cache vừa là lỗ hổng injection. Luôn dùng tham số.
- Tham số danh sách trong `IN (:ids)`: danh sách 3 phần tử và 4 phần tử dịch thành hai câu SQL khác nhau (`?, ?, ?` và `?, ?, ?, ?`), mỗi độ dài một mục trong cache và một prepared statement ở database. Bật `hibernate.query.in_clause_parameter_padding=true` để Hibernate làm tròn độ dài lên luỹ thừa của 2 (lặp lại phần tử cuối), giảm số biến thể.

**Đo thay vì đoán**: `hibernate.generate_statistics=true` cho các con số theo session và toàn cục: số câu đã chuẩn bị (`prepareStatementCount`), số lần nạp entity riêng lẻ do lười (`entityFetchCount`), số collection nạp lười (`collectionFetchCount`), số lần flush. `entityFetchCount` và `collectionFetchCount` cao bất thường chính là chữ ký của N+1 (mục 4.6). Thống kê có chi phí, chỉ bật ở test và môi trường thử.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa màn hình lịch sử đơn của ShopNow theo từng hướng.

### 4.1 Đặt LAZY cho mọi quan hệ

Bước đầu tiên: mọi quan hệ là LAZY, để mỗi query tự quyết định nạp gì:

```java
@Entity
public class Order {
    @ManyToOne(fetch = FetchType.LAZY)              // ghi đè mặc định EAGER của @ManyToOne
    private Customer customer;

    @OneToMany(mappedBy = "order")                   // mặc định LAZY
    private List<OrderLine> lines = new ArrayList<>();
}
```

### 4.2 Nạp quan hệ đơn bằng `@EntityGraph`, collection bằng batch fetch

Phân trang 20 đơn kèm khách hàng: join `customer` (quan hệ đơn, không nhân dòng) bằng entity graph; `lines` nạp theo lô.

```java
public interface OrderRepository extends JpaRepository<Order, Long> {

    @EntityGraph(attributePaths = "customer")        // LEFT JOIN customer trong cùng câu
    Page<Order> findByCustomerId(Long customerId, Pageable pageable);
}
```

```yaml
spring:
  jpa:
    open-in-view: false
    properties:
      hibernate:
        default_batch_fetch_size: 50                 # nạp lines của tối đa 50 đơn bằng một câu IN
        query:
          fail_on_pagination_over_collection_fetch: true
```

Kết quả cho 20 đơn: 1 câu lấy đơn + khách hàng, 1 câu `count` cho `Page`, 1 câu lấy mọi dòng sản phẩm của 20 đơn (`WHERE order_id IN (...)`). Từ 41 câu xuống 3 câu.

### 4.3 Fetch join cho màn hình chi tiết một đơn

Một đơn kèm mọi dòng sản phẩm và sản phẩm của từng dòng: không phân trang, nên fetch join collection là phù hợp:

```java
@Query("""
       select distinct o from Order o
       join fetch o.customer
       join fetch o.lines l
       join fetch l.product
       where o.id = :id
       """)
Optional<Order> findDetail(@Param("id") Long id);
```

Một câu SQL cho cả màn hình. Không join fetch **hai collection cùng lúc** (`lines` và `payments`): kết quả nhân chéo (cartesian product) và Hibernate báo `MultipleBagFetchException` với `List`. Nạp collection thứ hai bằng câu riêng hoặc batch fetch.

### 4.4 Projection cho màn hình chỉ đọc

Màn hình danh sách chỉ cần mã đơn, trạng thái, tổng tiền và tên khách. Không cần entity, không cần theo dõi thay đổi:

```java
public record OrderSummary(Long id, OrderStatus status, long totalVnd, String customerName, Instant createdAt) {}

@Query("""
       select new com.shopnow.order.OrderSummary(o.id, o.status, o.totalVnd, c.name, o.createdAt)
       from Order o join o.customer c
       where c.id = :customerId
       order by o.createdAt desc
       """)
List<OrderSummary> findSummaries(@Param("customerId") Long customerId, Pageable pageable);
```

Một câu SQL, chỉ các cột cần thiết, không tạo entity, không snapshot cho dirty checking. Spring Data còn hỗ trợ projection bằng interface (`interface OrderSummaryView { Long getId(); ... }`) với query sinh từ tên method.

### 4.5 Phân trang bảng lớn: keyset thay vì offset

`OFFSET 200000 LIMIT 20` buộc database đọc và bỏ qua 200.000 dòng; trang càng sâu càng chậm. **Keyset pagination** dùng giá trị của dòng cuối trang trước làm điều kiện:

```java
@Query("""
       select new com.shopnow.order.OrderSummary(o.id, o.status, o.totalVnd, c.name, o.createdAt)
       from Order o join o.customer c
       where (o.createdAt < :lastCreatedAt) or (o.createdAt = :lastCreatedAt and o.id < :lastId)
       order by o.createdAt desc, o.id desc
       """)
List<OrderSummary> nextPage(Instant lastCreatedAt, Long lastId, Pageable firstPageOnly);   // truyền PageRequest.ofSize(20)
```

Với index trên `(created_at, id)`, mỗi trang chỉ đọc 20 dòng bất kể sâu tới đâu. Đổi lại, không nhảy được tới "trang 500" và cần trả về "con trỏ" (giá trị cuối) cho client. Spring Data 3.1+ có sẵn hỗ trợ cuộn theo keyset (`ScrollPosition`, `Window`). `Page` còn chạy thêm một câu `count(*)`; khi không cần tổng số, dùng `Slice` hoặc `List`.

### 4.6 Test khẳng định không có N+1

N+1 quay lại mỗi khi ai đó thêm một trường lấy từ quan hệ vào DTO. Một test dùng thống kê Hibernate (mục 3.5) bắt được điều đó ngay ở CI:

```java
@SpringBootTest
@Import(TestcontainersConfig.class)
@TestPropertySource(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
class OrderHistoryQueryTest {

    @Autowired OrderHistoryService history;
    @Autowired EntityManagerFactory emf;

    @Test
    void historyPageHasNoLazyLoadingPerOrder() {
        seedOrders(42L, 20, 5);                               // 20 đơn, mỗi đơn 5 dòng hàng
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();

        history.page(42L, PageRequest.of(0, 20));

        assertThat(stats.getPrepareStatementCount()).isLessThanOrEqualTo(3);   // đơn+khách, count, lines theo lô
        assertThat(stats.getEntityFetchCount()).isZero();                      // không nạp lười từng khách
        assertThat(stats.getCollectionFetchCount()).isLessThanOrEqualTo(1);    // lines nạp trong một lô
    }
}
```

Các điểm quyết định:

1. **Dữ liệu đủ lớn để lộ N+1**: 20 đơn, mỗi đơn có dòng hàng. Với 1 đơn, N+1 và cách đúng cho cùng số câu.
2. **Gọi đúng tầng người dùng chạm vào** (service trả DTO đã chuyển đổi), vì N+1 thường nằm trong bước chuyển entity sang DTO, không nằm trong repository.
3. **Ngưỡng là hằng số**, không phụ thuộc số đơn; chạy lại với 50 đơn phải cho cùng con số.
4. `TestcontainersConfig` dùng chung (bài Testing, mục 4.5) giữ context cache; property thống kê khác làm context này tách riêng, nên gom mọi test hiệu năng JPA vào cùng cấu hình.

### 4.7 Xuất dữ liệu lớn mà không nạp hết vào bộ nhớ

Báo cáo xuất 2 triệu đơn ra CSV. `findAll()` trả `List` nạp 2 triệu entity và 2 triệu snapshot vào heap. Spring Data cho phép trả `Stream` và đọc dần:

```java
public interface OrderRepository extends JpaRepository<Order, Long> {

    @QueryHints(@QueryHint(name = org.hibernate.jpa.HibernateHints.HINT_FETCH_SIZE, value = "1000"))
    @Query("select new com.shopnow.order.OrderExportRow(o.id, o.status, o.totalVnd, o.createdAt) from Order o")
    Stream<OrderExportRow> streamForExport();
}

@Transactional(readOnly = true)                       // Stream cần transaction mở suốt thời gian đọc
public void exportCsv(Writer out) {
    try (Stream<OrderExportRow> rows = orders.streamForExport()) {   // phải đóng để giải phóng cursor
        rows.forEach(r -> writeCsvLine(out, r));
    }
}
```

Các điểm quyết định:

1. **Projection thay vì entity**: DTO không nằm trong persistence context, nên không tích tụ trong bộ nhớ và không có snapshot (mục 4.4). Nếu buộc phải dùng entity, gọi `entityManager.detach(entity)` sau khi xử lý từng dòng.
2. **Fetch size 1.000** cùng transaction `readOnly` (autocommit tắt) khiến driver PostgreSQL dùng cursor và đọc theo đợt (bài Thực thi truy vấn, mục 4.5); thiếu một trong hai, driver vẫn đọc hết 2 triệu dòng vào bộ nhớ trước khi trả dòng đầu.
3. **`try-with-resources`** đóng stream, giải phóng cursor và connection; quên đóng là giữ connection tới hết transaction.
4. **Transaction dài giữ snapshot** trên database (bài MVCC); xuất dữ liệu nhiều phút nên chạy trên replica hoặc ngoài giờ cao điểm.

Kiểm chứng: chạy export với heap giới hạn nhỏ (`-Xmx256m`) trên dữ liệu thử 2 triệu dòng; phiên bản `List` hết bộ nhớ, phiên bản `Stream` chạy xong với mức heap ổn định.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không báo lỗi, chỉ làm chậm hoặc tốn bộ nhớ.

### 5.1 N+1 ẩn trong mapper và Jackson

- **Triệu chứng:** API chậm dần khi dữ liệu tăng; số câu SQL tỉ lệ với số phần tử.
- **Nguyên nhân:** mapper hoặc Jackson chạm vào mọi quan hệ LAZY.
- **Cách phát hiện:** đếm câu SQL theo request (mục 7).
- **Cách sửa:** nạp đúng bằng entity graph/fetch join/batch fetch, hoặc dùng projection.

### 5.2 Đổi sang EAGER để sửa N+1

- **Triệu chứng:** mọi nơi dùng entity đều chậm hơn; vẫn còn N+1 ở query JPQL.
- **Nguyên nhân:** EAGER áp dụng cho mọi use case và không đảm bảo nạp bằng `JOIN`.
- **Cách sửa:** quay về LAZY; nạp theo từng query.

### 5.3 Bật OSIV để tránh `LazyInitializationException`

- **Triệu chứng:** hết lỗi nhưng chậm hơn, connection bị giữ lâu, câu SQL chạy ngoài transaction.
- **Nguyên nhân:** che lỗi thay vì nạp đúng dữ liệu trong transaction.
- **Cách sửa:** `spring.jpa.open-in-view=false`; chuyển sang DTO **trong** service (trong transaction), nạp đủ quan hệ cần thiết.

### 5.4 `JOIN FETCH` collection với `Pageable`

- **Triệu chứng:** bộ nhớ tăng vọt ở trang danh sách; log có `HHH90003004`/`HHH000104`.
- **Nguyên nhân:** Hibernate phân trang trong bộ nhớ.
- **Cách sửa:** phân trang theo id trước (lấy id của trang), rồi nạp entity kèm collection cho các id đó; hoặc batch fetch; bật `fail_on_pagination_over_collection_fetch`.

:::pitfall Sửa hàng loạt bằng cách nạp entity
Cập nhật trạng thái 1 triệu đơn bằng `findAll()` rồi `setStatus()` nạp 1 triệu entity vào persistence context, tạo snapshot cho từng cái, rồi sinh 1 triệu câu `UPDATE`. Dùng một câu `@Modifying @Query("update Order o set o.status = ... where ...")` hoặc SQL trực tiếp, và nhớ rằng câu này bỏ qua persistence context (entity đã nạp trước đó không được cập nhật).
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn kỹ thuật theo use case:**

| Use case | Kỹ thuật |
|---|---|
| Danh sách có phân trang, cần quan hệ đơn (`customer`) | `@EntityGraph` hoặc join fetch quan hệ đơn |
| Danh sách có phân trang, cần collection (`lines`) | Batch fetch, hoặc phân trang id rồi nạp theo id |
| Chi tiết một entity kèm nhiều quan hệ | Fetch join (tối đa một collection mỗi câu) |
| Màn hình chỉ đọc, vài cột | Projection / DTO |
| Báo cáo, tổng hợp | SQL trực tiếp |
| Cập nhật hàng loạt | `@Modifying` query hoặc SQL |

**Offset hay keyset:**

| | Offset (`Pageable`) | Keyset |
|---|---|---|
| Nhảy tới trang bất kỳ | Có | Không |
| Hiệu năng trang sâu | Chậm dần | Ổn định |
| Ổn định khi có dữ liệu mới chèn vào | Có thể lặp/bỏ sót dòng | Ổn định |
| Hợp khi | Trang quản trị, bảng nhỏ | Feed, lịch sử dài, API cuộn vô hạn |

## 7. Vận hành production

N+1 và query kém thường chỉ lộ ra với dữ liệu thật. Cần đo, không đoán:

- **Đếm câu SQL theo request khi phát triển và test**: bật `hibernate.generate_statistics=true` (chỉ môi trường dev/test) để log số câu, hoặc dùng thư viện đếm câu lệnh trong test để khẳng định "API này chạy tối đa 3 câu".
- **Log SQL chậm**: `hibernate.log_slow_query` (Hibernate 6.2+; bản cũ là `hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS`) để log các câu chạy chậm hơn ngưỡng.
- **Phía database**: `pg_stat_statements` của PostgreSQL cho thấy câu nào chạy nhiều lần nhất; một câu `select ... from customer where id = $1` đứng đầu về số lần gọi là dấu hiệu N+1.
- **Tracing**: span của từng câu SQL trong trace (Micrometer Tracing / OpenTelemetry) làm N+1 hiện thành hàng chục span giống nhau dưới một request.
- **Tắt OSIV** và theo dõi `hikaricp.connections.usage`.

## 8. Góc phỏng vấn

Câu hỏi JPA ở cấp Senior thường bắt đầu từ một màn hình chậm và yêu cầu bạn chẩn đoán.

:::interview "LAZY và EAGER khác nhau thế nào? Vì sao gặp LazyInitializationException và Open Session in View có vấn đề gì?"
LAZY nạp quan hệ khi chạm tới qua proxy/collection wrapper, cần persistence context còn mở; EAGER luôn nạp, mặc định cho `@ManyToOne`/`@OneToOne`, và không đảm bảo dùng `JOIN`. `LazyInitializationException` khi chạm vào proxy sau khi transaction đóng. OSIV giữ persistence context suốt request để che lỗi, nhưng giữ N+1, chạy SQL ngoài transaction và giữ connection lâu hơn. Cách đúng: LAZY mọi nơi, nạp đủ trong service bằng entity graph/fetch join/batch fetch, chuyển sang DTO trong transaction, tắt OSIV.
:::

:::interview "Phân trang với JPA: vì sao JOIN FETCH + Pageable nguy hiểm? Phân trang bảng lớn thế nào?"
Join fetch collection nhân dòng nên không phân trang được ở SQL; Hibernate tải hết vào bộ nhớ (cảnh báo `HHH90003004`/`HHH000104`). Cách sửa: batch fetch, hoặc phân trang theo id rồi nạp collection theo danh sách id; bật `fail_on_pagination_over_collection_fetch`. Bảng lớn: keyset pagination với index phù hợp thay vì offset sâu; dùng `Slice` khi không cần `count`. Điểm cộng: projection cho màn hình chỉ đọc.
:::

## Key takeaways

- Đặt LAZY cho mọi quan hệ (kể cả `@ManyToOne`); mỗi query tự quyết định nạp gì.
- N+1 thường ẩn trong mapper và Jackson; đếm câu SQL theo request để phát hiện.
- Quan hệ đơn: `@EntityGraph`/join fetch; collection: batch fetch hoặc fetch join khi không phân trang.
- Không join fetch collection cùng `Pageable`; Hibernate sẽ phân trang trong bộ nhớ.
- Tắt Open Session in View; chuyển entity sang DTO trong transaction.
- Màn hình chỉ đọc dùng projection; bảng lớn dùng keyset pagination.
