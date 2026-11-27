---
id: art-spring-data-jpa-performance
slug: spring-data-jpa-performance
title: "Hiệu năng Spring Data JPA: LAZY/EAGER, N+1, Open Session in View và phân trang"
summary: "Vì sao JPA sinh quá nhiều câu SQL, LAZY và EAGER khác nhau ra sao, LazyInitializationException và Open Session in View, xử lý N+1 bằng fetch join, @EntityGraph, batch fetch, và phân trang đúng cách."
topic: spring
subtopic: "Data JPA"
level: advanced
readTimeMin: 25
tags: [jpa, hibernate, n-plus-one, lazy-loading, open-session-in-view, entitygraph, pagination, projection]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-22, q-spring-23, q-spring-24]
relatedArticles: [spring-data-jpa-basics, spring-transactional, spring-data-jpa-relationships, spring-data-jpa-queries, spring-batch]
---

Phần lớn sự cố hiệu năng của service dùng JPA không nằm ở chỗ database chậm. Chúng nằm ở **số lượng và hình dạng** của các câu SQL mà Hibernate sinh ra. Ví dụ: một màn hình chạy 201 câu `SELECT`; một trang danh sách tải cả bảng vào bộ nhớ chỉ để phân trang; một request giữ connection suốt quá trình render JSON.

Ở cấp Senior, bạn cần đọc được SQL do JPA sinh ra, hiểu vì sao nó sinh ra như vậy, và chọn đúng công cụ để sửa.

## 1. Tổng quan: hiệu năng JPA là gì và tại sao cần quan tâm

Mục này trả lời hai câu hỏi: vì sao JPA dễ sinh SQL kém hiệu quả, và các vấn đề hiệu năng chia thành những nhóm nào.

### 1.1 Vấn đề cần giải quyết

Màn hình "Lịch sử đơn hàng" của **ShopNow** hiển thị 20 đơn gần nhất, mỗi đơn kèm tên khách hàng và các dòng sản phẩm. Khi lượng đơn tăng, đội gặp bốn hiện tượng:

- **Quá nhiều câu SQL.** API mất 1,2 giây. Log SQL cho thấy **41 câu `SELECT`** cho một request: 1 câu lấy đơn, 20 câu lấy khách hàng, 20 câu lấy dòng sản phẩm (số liệu minh hoạ).
- **Sửa một chỗ, chậm chỗ khác.** Đội đổi quan hệ sang `EAGER` để "lấy luôn một lần". Giờ màn hình **chi tiết một đơn** cũng tải mọi dòng, mọi sản phẩm, và mọi đánh giá của từng sản phẩm.
- **Lỗi khi chuyển sang DTO.** Ở một API khác, việc chuyển entity sang DTO **sau khi** transaction đã kết thúc gây `LazyInitializationException`. Có người đề xuất bật Open Session in View để "hết lỗi".
- **Bộ nhớ tăng vọt.** Trang quản trị phân trang danh sách đơn kèm dòng sản phẩm bằng `JOIN FETCH` + `Pageable`. Bộ nhớ tăng vọt, và log Hibernate có cảnh báo "applying in memory".

### 1.2 Hiệu năng JPA là gì

Hiệu năng của JPA chủ yếu là bài toán **kiểm soát ba điều: dữ liệu nào được nạp, nạp khi nào, và bằng bao nhiêu câu SQL**. Có ba khái niệm chính:

- **Fetch type:** quan hệ được nạp **ngay** cùng entity (`EAGER`), hay **khi được chạm tới** lần đầu (`LAZY`).
- **Fetch strategy:** dữ liệu liên quan được nạp **bằng cách nào**: một câu `JOIN`, nhiều câu riêng lẻ, hay theo lô.
- **Hình dạng kết quả:** nạp **entity đầy đủ** (được theo dõi, nặng), hay chỉ **các cột cần thiết** (projection, DTO).

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới việc đặt món ở nhà hàng.

- **LAZY** là gọi món nào mang món đó, mỗi món một chuyến vào bếp. Gọi 20 món là 20 chuyến. Đây chính là N+1.
- **EAGER** là bếp mang ra **mọi món có thể ăn kèm**, kể cả món không ai gọi.
- **Fetch join** là gọi cả bữa trong **một lần**, chỉ những món cần.

Phép so sánh này còn thiếu một điểm: "một chuyến" tới database cũng có cái giá riêng. Kết quả của một câu `JOIN` có thể lặp lại dữ liệu ở rất nhiều dòng (mục 3.4).

```text
 N+1:          SELECT orders ... LIMIT 20                     (1)
               SELECT customer WHERE id = ?   x 20            (N)
               SELECT lines    WHERE order_id = ?  x 20       (N)

 Fetch join:   SELECT o, c FROM orders o JOIN customer c ...  (1)
 Batch fetch:  SELECT lines WHERE order_id IN (?, ?, ..., ?)  (1 cho mỗi lô)
```

### 1.3 Dùng để làm gì

Các kỹ thuật trong bài này dùng cho bốn loại màn hình, API hay gặp:

- **Màn hình danh sách** cần dữ liệu từ nhiều bảng.
- **API chi tiết** cần một entity kèm vài quan hệ.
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

**Khi nào bỏ JPA:** với màn hình báo cáo, tổng hợp từ nhiều bảng, hay xuất dữ liệu lớn, SQL trực tiếp (`JdbcClient`, jOOQ) rõ ràng và nhanh hơn.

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

**Mô hình tư duy:** với mỗi use case, hãy hỏi: "**cần những dữ liệu gì, từ bảng nào, bao nhiêu dòng?**". Rồi viết query nạp đúng chừng đó.

Fetch type khai báo trên entity chỉ là **giá trị mặc định**. Mỗi query nên tự quyết định nó cần nạp gì.

## 3. Cơ chế hoạt động

Mục này giải thích bốn hiện tượng ở mục 1.1 từ bên trong Hibernate.

### 3.1 LAZY hoạt động thế nào

Khi nạp `Order` có `@ManyToOne(fetch = LAZY) Customer customer`:

1. Hibernate chạy `SELECT` trên bảng `orders`, và đọc được giá trị cột `customer_id`.
2. Thay vì nạp `Customer`, Hibernate đặt vào field một **proxy**: một object thuộc class con của `Customer`, chỉ biết mỗi id.
3. Lần đầu bạn gọi một method lấy dữ liệu trên proxy, ví dụ `order.getCustomer().getName()`, proxy dùng **persistence context hiện tại** để chạy `SELECT` trên bảng `customer`.
4. Nếu lúc đó persistence context đã đóng (transaction đã kết thúc), bước 3 không làm được, và bạn nhận **`LazyInitializationException`**.

Collection LAZY (`@OneToMany`) hoạt động tương tự. Thay vì proxy, Hibernate dùng một wrapper (`PersistentBag`), và nạp toàn bộ collection khi nó được chạm tới lần đầu.

#### Mặc định của JPA

- `@ManyToOne` và `@OneToOne` mặc định là **EAGER**.
- `@OneToMany` và `@ManyToMany` mặc định là **LAZY**.

Mặc định EAGER của `@ManyToOne` là nguồn N+1 rất phổ biến. Lý do: EAGER **không** có nghĩa là "nạp bằng `JOIN`". Với query JPQL, Hibernate nạp danh sách trước, rồi chạy thêm câu riêng cho từng quan hệ EAGER chưa có trong persistence context.

#### Ba chi tiết của proxy LAZY

**1. Gọi `getId()` không kích hoạt việc nạp.** Proxy đã biết id, nên `order.getCustomer().getId()` không chạy câu SQL nào. Các getter khác thì có.

**2. Proxy là một class con sinh ra lúc chạy.** Vì vậy `customer.getClass()` trả về một class dạng `Customer$HibernateProxy$...`, không phải `Customer`.

Hệ quả: `equals` viết bằng `getClass() != o.getClass()` sẽ coi proxy và entity thật là khác nhau. Hãy dùng `instanceof` (xem bài Java core, mục equals cho entity). Hai hàm tiện ích hữu ích: `Hibernate.isInitialized(x)` cho biết proxy đã được nạp chưa, `Hibernate.unproxy(x)` lấy object thật bên trong.

**3. Phía không sở hữu của `@OneToOne` không lười được.** Ở phía có `mappedBy`, Hibernate phải biết field là `null` hay có object. Thông tin đó nằm ở bảng bên kia, nên Hibernate luôn phải chạy truy vấn.

Muốn lười thật, bạn cần bật bytecode enhancement, hoặc thiết kế lại thành `@ManyToOne`, hoặc dùng chung khoá chính (`@MapsId`).

### 3.2 Vì sao N+1 xảy ra

Màn hình lịch sử đơn:

```text
List<Order> orders = repo.findTop20ByCustomerIdOrderByCreatedAtDesc(customerId);   // 1 câu
for (Order o : orders) {
    o.getCustomer().getName();      // proxy chưa nạp: 1 câu cho mỗi customer khác nhau
    o.getLines().size();            // collection chưa nạp: 1 câu cho mỗi đơn
}
```

1. Query đầu tiên trả về 20 đơn: **1 câu**.
2. Vòng lặp chạm vào `customer` của từng đơn: tối đa **20 câu**. Có thể ít hơn nếu nhiều đơn thuộc cùng một khách, nhờ cache cấp 1.
3. Vòng lặp chạm vào `lines` của từng đơn: **20 câu**.

Mỗi câu có thể chỉ mất 1–2 ms. Nhưng mỗi câu còn tốn thêm độ trễ mạng tới database, nên tổng thời gian tăng tuyến tính theo số đơn.

N+1 thường không lộ ra khi phát triển với 5 bản ghi. Nó chỉ lộ ra trên production, khi dữ liệu đủ lớn.

**N+1 hay ẩn ở đâu.** Việc chuyển entity sang JSON (Jackson gọi mọi getter), hay sang DTO bằng mapper, cũng "chạm" vào mọi quan hệ. Vì vậy N+1 hay xảy ra **ngầm** ở những bước này, không nằm trong code bạn nhìn thấy.

#### Batch fetch giảm N+1 thế nào

Đây là cơ chế dùng ở mục 4.2. Khi một proxy hoặc collection LAZY cần nạp, Hibernate không chỉ nạp đúng cái đó:

1. Nó nhìn vào persistence context, gom thêm tối đa `default_batch_fetch_size` proxy hoặc collection **cùng loại** đang chờ nạp.
2. Nó nạp tất cả bằng **một** câu `WHERE id IN (...)`. Với Hibernate 6.3+ trên PostgreSQL, câu này có dạng `= ANY(mảng)`.

Ví dụ: với 20 đơn và kích thước lô là 50, chạm vào `lines` của đơn đầu tiên sẽ nạp luôn `lines` của cả 20 đơn.

So với join fetch, batch fetch có ba ưu điểm: không nhân dòng, không ảnh hưởng tới phân trang, và tự áp dụng cho mọi chỗ, kể cả N+1 ngầm trong mapper.

Đổi lại có hai nhược điểm: vẫn là 2–3 câu thay vì 1, và chỉ gom được những gì **đang có** trong persistence context.

### 3.3 Open Session in View

Spring Boot **mặc định bật** OSIV (`spring.jpa.open-in-view=true`), và in một cảnh báo về nó lúc khởi động. Khi OSIV bật, một request diễn ra như sau:

1. Một interceptor mở persistence context (`EntityManager`) **ngay từ đầu request**.
2. Transaction của service kết thúc, nhưng persistence context vẫn mở.
3. Controller và Jackson chạm vào quan hệ LAZY: vẫn nạp được, không có `LazyInitializationException`.
4. Persistence context chỉ đóng khi response đã được ghi xong.

OSIV làm lỗi biến mất, nhưng có ba cái giá:

- N+1 vẫn xảy ra, chỉ là bị che đi.
- Các câu nạp lười chạy **bên ngoài transaction**.
- Connection có thể bị giữ lâu hơn cần thiết, kể cả trong lúc render JSON.

Vì vậy, bật OSIV để "hết lỗi" không phải là cách sửa.

### 3.4 Vì sao `JOIN FETCH` một collection + phân trang nguy hiểm

Câu `select o from Order o join fetch o.lines` trả về **một dòng SQL cho mỗi cặp (đơn, dòng sản phẩm)**. Một đơn có 5 dòng sản phẩm sẽ xuất hiện 5 lần trong kết quả.

Giả sử áp `LIMIT 20` ngay ở SQL. Bạn nhận về 20 **dòng kết quả**, có thể chỉ tương ứng với 4 đơn, và mỗi đơn còn thiếu dòng sản phẩm.

Vì không thể phân trang đúng ở SQL, Hibernate chọn cách **tải toàn bộ kết quả vào bộ nhớ, rồi mới cắt trang**. Nó in kèm cảnh báo:

```text
HHH90003004: firstResult/maxResults specified with collection fetch; applying in memory
```

Hibernate 5 dùng mã cảnh báo `HHH000104` cho cùng hiện tượng.

Với bảng lớn, đây là nguyên nhân gây `OutOfMemoryError`. Hãy bật `hibernate.query.fail_on_pagination_over_collection_fetch=true` để biến cảnh báo thành lỗi ngay từ lúc phát triển.

Lưu ý: join fetch **quan hệ đơn** (`@ManyToOne`, như `customer`) không nhân dòng, nên phân trang bình thường.

### 3.5 Hibernate biến JPQL thành SQL thế nào, và cái giá của nó

Mỗi câu JPQL, kể cả câu Spring Data sinh từ tên method, đi qua ba bước: phân tích cú pháp, đối chiếu với mô hình entity, và dịch sang SQL của dialect.

Hibernate lưu kết quả dịch trong **query plan cache** (mặc định tối đa 2.048 mục, cấu hình bằng `hibernate.query.plan_cache_max_size`). Nhờ vậy, lần thứ hai gặp cùng một câu JPQL, nó không phải dịch lại.

Cache này dùng **chính chuỗi JPQL** làm khoá. Vì vậy, chuỗi sinh ra động sẽ làm cache vô dụng và tốn bộ nhớ. Hai trường hợp hay gặp:

- **Ghép giá trị vào chuỗi**, kiểu `"... where o.status = '" + status + "'"`. Mỗi giá trị sinh ra một chuỗi khác nhau, vừa làm hỏng cache, vừa là lỗ hổng injection. Luôn dùng tham số.
- **Tham số danh sách trong `IN (:ids)`.** Danh sách 3 phần tử và 4 phần tử được dịch thành hai câu SQL khác nhau (`?, ?, ?` và `?, ?, ?, ?`). Mỗi độ dài chiếm một mục trong cache và một prepared statement ở database. Bật `hibernate.query.in_clause_parameter_padding=true` để Hibernate làm tròn độ dài lên luỹ thừa của 2 (bằng cách lặp lại phần tử cuối), giảm số biến thể.

#### Đo thay vì đoán

Bật `hibernate.generate_statistics=true` để có các con số theo session và toàn cục:

- `prepareStatementCount`: số câu SQL đã chuẩn bị;
- `entityFetchCount`: số lần nạp lười từng entity riêng lẻ;
- `collectionFetchCount`: số collection được nạp lười;
- số lần flush.

`entityFetchCount` và `collectionFetchCount` cao bất thường chính là dấu hiệu của N+1 (dùng trong test ở mục 4.6). Việc thu thống kê có chi phí, nên chỉ bật ở môi trường test và môi trường thử.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa màn hình lịch sử đơn của ShopNow theo từng hướng, rồi đi qua phân trang bảng lớn, test và xuất dữ liệu.

### 4.1 Đặt LAZY cho mọi quan hệ

Bước đầu tiên: đặt mọi quan hệ là LAZY, để mỗi query tự quyết định nạp gì.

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

Màn hình cần phân trang 20 đơn kèm khách hàng và dòng sản phẩm. Cách làm chia hai phần:

- `customer` là quan hệ đơn, không nhân dòng, nên join luôn bằng entity graph.
- `lines` là collection, nên nạp theo lô bằng batch fetch.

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

Kết quả cho 20 đơn là ba câu SQL:

1. một câu lấy đơn kèm khách hàng;
2. một câu `count` cho `Page`;
3. một câu lấy mọi dòng sản phẩm của 20 đơn (`WHERE order_id IN (...)`).

Từ 41 câu xuống còn 3 câu.

### 4.3 Fetch join cho màn hình chi tiết một đơn

Màn hình chi tiết cần một đơn, kèm mọi dòng sản phẩm, và sản phẩm của từng dòng. Vì không có phân trang, fetch join cả collection là phù hợp:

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

Kết quả: một câu SQL cho cả màn hình.

Một giới hạn cần nhớ: đừng join fetch **hai collection cùng lúc**, ví dụ `lines` và `payments`. Kết quả sẽ bị nhân chéo (cartesian product), và với `List` Hibernate báo `MultipleBagFetchException`. Hãy nạp collection thứ hai bằng một câu riêng, hoặc bằng batch fetch.

### 4.4 Projection cho màn hình chỉ đọc

Màn hình danh sách chỉ cần mã đơn, trạng thái, tổng tiền và tên khách. Không cần entity, cũng không cần theo dõi thay đổi, nên trả thẳng DTO:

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

Kết quả: một câu SQL, chỉ chọn các cột cần thiết; không tạo entity, không có snapshot cho dirty checking.

Spring Data còn hỗ trợ projection bằng interface, ví dụ `interface OrderSummaryView { Long getId(); ... }`, dùng được với query sinh từ tên method.

### 4.5 Phân trang bảng lớn: keyset thay vì offset

`OFFSET 200000 LIMIT 20` buộc database đọc rồi bỏ qua 200.000 dòng. Trang càng sâu, truy vấn càng chậm.

**Keyset pagination** giải quyết bằng cách khác: dùng giá trị của dòng cuối cùng ở trang trước làm điều kiện cho trang sau.

```java
@Query("""
       select new com.shopnow.order.OrderSummary(o.id, o.status, o.totalVnd, c.name, o.createdAt)
       from Order o join o.customer c
       where (o.createdAt < :lastCreatedAt) or (o.createdAt = :lastCreatedAt and o.id < :lastId)
       order by o.createdAt desc, o.id desc
       """)
List<OrderSummary> nextPage(Instant lastCreatedAt, Long lastId, Pageable firstPageOnly);   // truyền PageRequest.ofSize(20)
```

Điều kiện có hai vế vì nhiều đơn có thể cùng `createdAt`. Vế thứ hai dùng `id` để phân định thứ tự trong trường hợp đó, nên không dòng nào bị lặp hay bỏ sót.

Ưu và nhược của keyset:

- **Ưu:** với index trên `(created_at, id)`, mỗi trang chỉ đọc 20 dòng, dù sâu tới đâu.
- **Nhược:** không nhảy thẳng tới "trang 500" được; và cần trả về một "con trỏ" (giá trị của dòng cuối) cho client để lấy trang tiếp.

Spring Data 3.1+ có sẵn hỗ trợ cuộn theo keyset, qua `ScrollPosition` và `Window`.

Một lưu ý nữa: `Page` luôn chạy thêm một câu `count(*)`. Khi không cần tổng số, hãy dùng `Slice` hoặc `List`.

### 4.6 Test khẳng định không có N+1

N+1 sẽ quay lại mỗi khi ai đó thêm vào DTO một trường lấy từ quan hệ. Một test dùng thống kê Hibernate (mục 3.5) bắt được điều đó ngay ở CI:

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

1. **Dữ liệu đủ lớn để N+1 lộ ra:** 20 đơn, mỗi đơn có nhiều dòng hàng. Với chỉ 1 đơn, cách viết N+1 và cách viết đúng cho cùng số câu SQL.
2. **Gọi đúng tầng mà người dùng chạm vào**, tức service trả về DTO đã chuyển đổi. N+1 thường nằm trong bước chuyển entity sang DTO, không nằm trong repository.
3. **Ngưỡng là hằng số**, không phụ thuộc số đơn. Chạy lại với 50 đơn phải cho cùng con số.
4. **Gom các test hiệu năng JPA vào cùng cấu hình.** `TestcontainersConfig` dùng chung (bài Testing, mục 4.5) giúp tận dụng context cache. Property thống kê làm context này khác các test khác, nên hãy gom mọi test hiệu năng JPA lại để chúng dùng chung một context.

### 4.7 Xuất dữ liệu lớn mà không nạp hết vào bộ nhớ

Báo cáo cần xuất 2 triệu đơn ra file CSV. Nếu dùng `findAll()` trả `List`, 2 triệu entity và 2 triệu snapshot sẽ nằm cùng lúc trong heap.

Spring Data cho phép trả về `Stream` để đọc dần từng phần:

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

1. **Dùng projection thay vì entity.** DTO không nằm trong persistence context, nên không tích tụ trong bộ nhớ và không có snapshot (mục 4.4). Nếu buộc phải dùng entity, gọi `entityManager.detach(entity)` sau khi xử lý xong từng dòng.
2. **Cần cả fetch size lẫn transaction.** Fetch size 1.000 cùng transaction `readOnly` (autocommit tắt) khiến driver PostgreSQL dùng cursor và đọc theo từng đợt 1.000 dòng (bài Thực thi truy vấn, mục 4.5). Thiếu một trong hai, driver vẫn đọc hết 2 triệu dòng vào bộ nhớ trước khi trả về dòng đầu tiên.
3. **Đóng stream bằng `try-with-resources`.** Việc đóng giải phóng cursor và connection. Quên đóng là giữ connection tới hết transaction.
4. **Transaction dài giữ snapshot trên database** (xem bài MVCC). Việc xuất dữ liệu kéo dài nhiều phút nên chạy trên replica, hoặc ngoài giờ cao điểm.

**Kiểm chứng:** chạy export với heap nhỏ (`-Xmx256m`) trên dữ liệu thử 2 triệu dòng. Phiên bản `List` hết bộ nhớ; phiên bản `Stream` chạy xong với mức heap ổn định.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây có điểm chung: không báo lỗi gì, chỉ làm hệ thống chậm đi hoặc tốn bộ nhớ.

### 5.1 N+1 ẩn trong mapper và Jackson

- **Triệu chứng:** API chậm dần khi dữ liệu tăng; số câu SQL tỉ lệ với số phần tử trả về.
- **Nguyên nhân:** mapper hoặc Jackson chạm vào mọi quan hệ LAZY trong lúc chuyển đổi.
- **Cách phát hiện:** đếm số câu SQL theo request (mục 7); viết test như mục 4.6.
- **Cách sửa:** nạp đúng dữ liệu cần thiết bằng entity graph, fetch join hay batch fetch; hoặc dùng projection.

### 5.2 Đổi sang EAGER để sửa N+1

- **Triệu chứng:** mọi nơi dùng entity đều chậm hơn, mà query JPQL vẫn còn N+1.
- **Nguyên nhân:** EAGER áp dụng cho **mọi** use case, và không đảm bảo dữ liệu được nạp bằng `JOIN` (mục 3.1).
- **Cách phát hiện:** tìm `FetchType.EAGER`, và các `@ManyToOne`/`@OneToOne` không khai báo `fetch` (mặc định EAGER).
- **Cách sửa:** quay về LAZY; để mỗi query tự quyết định nạp gì.

### 5.3 Bật OSIV để tránh `LazyInitializationException`

- **Triệu chứng:** hết lỗi, nhưng API chậm hơn, connection bị giữ lâu, và có câu SQL chạy ngoài transaction.
- **Nguyên nhân:** OSIV che lỗi đi, thay vì nạp đúng dữ liệu bên trong transaction.
- **Cách phát hiện:** log khởi động có cảnh báo `spring.jpa.open-in-view is enabled by default`; metric `hikaricp.connections.usage` cao.
- **Cách sửa:** đặt `spring.jpa.open-in-view=false`; chuyển entity sang DTO **ngay trong** service (còn trong transaction), và nạp đủ các quan hệ cần thiết.

### 5.4 `JOIN FETCH` collection với `Pageable`

- **Triệu chứng:** bộ nhớ tăng vọt ở trang danh sách; log có cảnh báo `HHH90003004` (hoặc `HHH000104` với Hibernate 5).
- **Nguyên nhân:** Hibernate phải phân trang trong bộ nhớ (mục 3.4).
- **Cách phát hiện:** tìm cảnh báo trên trong log; hoặc bật `fail_on_pagination_over_collection_fetch` để lỗi lộ ra ngay khi chạy test.
- **Cách sửa:** có hai cách:
  - phân trang theo id trước (lấy danh sách id của trang), rồi nạp entity kèm collection cho đúng các id đó;
  - hoặc dùng batch fetch cho collection.

:::pitfall Sửa hàng loạt bằng cách nạp entity
Cập nhật trạng thái 1 triệu đơn bằng `findAll()` rồi `setStatus()` sẽ nạp 1 triệu entity vào persistence context, tạo snapshot cho từng cái, rồi sinh 1 triệu câu `UPDATE`.

Hãy dùng một câu `@Modifying @Query("update Order o set o.status = ... where ...")`, hoặc SQL trực tiếp. Nhớ rằng câu này bỏ qua persistence context: các entity đã nạp từ trước sẽ không được cập nhật theo.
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

N+1 và query kém thường chỉ lộ ra với dữ liệu thật. Vì vậy cần đo, không đoán. Năm công cụ dưới đây bổ sung cho nhau.

**Đếm câu SQL theo request, khi phát triển và test.** Bật `hibernate.generate_statistics=true` (chỉ ở môi trường dev/test) để log số câu. Hoặc dùng thư viện đếm câu lệnh trong test, để khẳng định kiểu "API này chạy tối đa 3 câu".

**Log các câu SQL chậm.** Dùng `hibernate.log_slow_query` (Hibernate 6.2+; bản cũ là `hibernate.session.events.log.LOG_QUERIES_SLOWER_THAN_MS`) để log những câu chạy chậm hơn một ngưỡng.

**Nhìn từ phía database.** `pg_stat_statements` của PostgreSQL cho biết câu nào được chạy nhiều lần nhất. Nếu một câu dạng `select ... from customer where id = $1` đứng đầu về số lần gọi, đó là dấu hiệu rõ của N+1.

**Tracing.** Khi mỗi câu SQL là một span trong trace (Micrometer Tracing, OpenTelemetry), N+1 hiện ra thành hàng chục span giống hệt nhau dưới cùng một request.

**Tắt OSIV**, và theo dõi `hikaricp.connections.usage`.

## 8. Góc phỏng vấn

Câu hỏi về JPA ở cấp Senior thường bắt đầu từ một màn hình chậm, và yêu cầu bạn chẩn đoán.

:::interview "LAZY và EAGER khác nhau thế nào? Vì sao gặp LazyInitializationException và Open Session in View có vấn đề gì?"
- **LAZY** nạp quan hệ khi được chạm tới, qua proxy hoặc collection wrapper; cần persistence context còn mở.
- **EAGER** luôn nạp; là mặc định của `@ManyToOne`/`@OneToOne`; và không đảm bảo dùng `JOIN`.
- **`LazyInitializationException`** xảy ra khi chạm vào proxy sau khi transaction đã đóng.
- **OSIV** giữ persistence context suốt request để che lỗi. Nhưng N+1 vẫn còn, SQL chạy ngoài transaction, và connection bị giữ lâu hơn.

Cách đúng: LAZY ở mọi nơi; nạp đủ dữ liệu trong service bằng entity graph, fetch join hay batch fetch; chuyển sang DTO ngay trong transaction; tắt OSIV.
:::

:::interview "Phân trang với JPA: vì sao JOIN FETCH + Pageable nguy hiểm? Phân trang bảng lớn thế nào?"
- **Vấn đề:** join fetch collection làm nhân dòng, nên không phân trang được ở SQL. Hibernate tải hết vào bộ nhớ rồi mới cắt trang (cảnh báo `HHH90003004`/`HHH000104`).
- **Cách sửa:** dùng batch fetch; hoặc phân trang theo id trước, rồi nạp collection theo danh sách id. Bật `fail_on_pagination_over_collection_fetch` để phát hiện sớm.
- **Bảng lớn:** dùng keyset pagination với index phù hợp, thay vì offset sâu; dùng `Slice` khi không cần `count`.

Điểm cộng: nhắc tới projection cho màn hình chỉ đọc.
:::

## Key takeaways

- Đặt LAZY cho mọi quan hệ (kể cả `@ManyToOne`); mỗi query tự quyết định nạp gì.
- N+1 thường ẩn trong mapper và Jackson; đếm câu SQL theo request để phát hiện.
- Quan hệ đơn: `@EntityGraph`/join fetch; collection: batch fetch hoặc fetch join khi không phân trang.
- Không join fetch collection cùng `Pageable`; Hibernate sẽ phân trang trong bộ nhớ.
- Tắt Open Session in View; chuyển entity sang DTO trong transaction.
- Màn hình chỉ đọc dùng projection; bảng lớn dùng keyset pagination.
