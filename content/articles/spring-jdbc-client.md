---
id: art-spring-jdbc-client
slug: spring-jdbc-client
title: "SQL thuần trong Spring: JdbcTemplate, JdbcClient, ánh xạ kết quả và xử lý lỗi"
summary: "Khi nào bỏ JPA để viết SQL thuần bằng JdbcClient (Spring 6.1+) và JdbcTemplate: mượn connection chung transaction, ánh xạ record, dịch SQLException, trừ tồn kho nguyên tử, batch insert, stream 3 triệu dòng và test."
topic: spring
subtopic: "JDBC"
level: basic
readTimeMin: 22
tags: [jdbc, jdbctemplate, jdbcclient, sql, dataaccessexception, batch]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-53, q-spring-54]
relatedArticles: [spring-data-jpa-basics, spring-transactional]
---

Không phải truy vấn nào cũng nên ép đi qua JPA. Báo cáo doanh thu gộp 4 bảng có hàm cửa sổ, câu lệnh trừ tồn kho chống bán vượt, hay job nhập 100.000 dòng giá sản phẩm: với những bài toán này, viết thẳng SQL vừa nhanh hơn vừa dễ đọc hơn nhiều. Spring cung cấp `JdbcTemplate` và từ **Spring Framework 6.1 (Spring Boot 3.2)** có thêm **`JdbcClient`** với API fluent cực gọn — tự lo hộ toàn bộ phần dễ sai nhất của JDBC thuần là mượn/trả connection, đóng tài nguyên và dịch `SQLException` sang exception có nghĩa.

*(Đã quen `JdbcTemplate`? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem API `JdbcClient`, sơ đồ trừ tồn kho nguyên tử chống race condition, batch/stream 3 triệu dòng và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của `JdbcTemplate` / `JdbcClient`

### 1.1 Nỗi đau trong codebase thực tế

Ở module kho và báo cáo của **ShopNow**, hai đoạn code cũ từng liên tục gây sự cố production:

```java
// TRƯỚC KHI SỬA: rò connection với JDBC thuần và lỗi bán vượt khi đọc-rồi-ghi
public void badDecreaseStock(DataSource ds, String sku, int qty) throws SQLException {
    Connection conn = ds.getConnection(); // 1. Nếu dòng dưới ném lỗi -> rò connection, cạn HikariCP!
    PreparedStatement ps = conn.prepareStatement("select stock_qty from products where sku = ?");
    ps.setString(1, sku);
    ResultSet rs = ps.executeQuery();
    int current = rs.next() ? rs.getInt(1) : 0;
    if (current < qty) throw new OutOfStockException(sku); // thoát sớm mà chưa đóng conn/ps/rs!

    // 2. Hai request cùng đọc current = 1, cùng ghi 0 -> bán 2 món khi kho chỉ còn 1!
    PreparedStatement upd = conn.prepareStatement("update products set stock_qty = ? where sku = ?");
    upd.setInt(1, current - qty);
    upd.setString(2, sku);
    upd.executeUpdate();
    conn.close();
}
```

Cùng lúc đó, báo cáo "top sản phẩm bán chạy theo danh mục trong 7 ngày" gộp 4 bảng với `GROUP BY` và `ROW_NUMBER()` viết bằng JPQL rất gượng gạo, còn tải entity lên tính trong Java thì ngốn RAM và chậm gấp nhiều lần.

### 1.2 Bản chất và mô hình tư duy

**JDBC** (Java Database Connectivity) là API nền của Java để chạy SQL, nhưng cực kỳ dài dòng và dễ quên đóng `ResultSet`, `PreparedStatement`, `Connection` ở nhánh lỗi. **`JdbcTemplate`** (từ Spring 1.0) và **`JdbcClient`** (từ Spring 6.1 / Boot 3.2, bọc trên `JdbcTemplate` và `NamedParameterJdbcTemplate`) giải quyết đúng phần nhàm chán và nguy hiểm đó theo ranh giới trách nhiệm rõ ràng:

```text
         Bạn viết                               Spring làm hộ
+----------------------------------+   +---------------------------------+
| Câu SQL và tham số (:name / ?)   |   | Mượn connection (hoặc dùng tx)  |
| Kiểu kết quả (Record / RowMapper)|   | Tạo PreparedStatement, gán args |
| Bắt DataAccessException khi cần  |   | Chạy SQL, duyệt ResultSet       |
| (ví dụ DuplicateKey -> 409)      |   | Đóng tài nguyên trong finally   |
+----------------------------------+   | Dịch SQLException -> unchecked  |
                                       +---------------------------------+
```

`JdbcClient` đứng **ngang hàng** với Spring Data JPA: cả hai dùng chung `DataSource` (HikariCP) và thậm chí có thể **chạy chung trong một `@Transactional`** nhờ `JpaTransactionManager` gắn JDBC connection vào `ThreadLocal`. Spring Boot 3.2+ tự cấu hình sẵn bean `JdbcClient` và `JdbcTemplate` ngay khi có `DataSource` trên classpath.

## 2. Cơ chế `JdbcClient`: connection, ánh xạ `record` và dịch lỗi `SQLException`

### 2.1 Luồng thực thi và quản lý connection trong/ngoài `@Transactional`

Sơ đồ dưới đây cho thấy trọn vẹn những gì Spring âm thầm làm thay bạn cho cả nhánh đọc thành công lẫn nhánh ghi bị trùng khoá `UNIQUE`:

```flow
title: Một lời gọi JdbcClient: mượn connection, map record và dịch lỗi SQLException
actors: ProductJdbcRepo, JdbcClient (JdbcTemplate), HikariCP, PostgreSQL
ProductJdbcRepo -> JdbcClient (JdbcTemplate): sql(...).param("skus", list).query(Product.class).list()
JdbcClient (JdbcTemplate) -> JdbcClient (JdbcTemplate): đổi :skus thành ?, ?, ? | Bung collection thành nhiều placeholder.
JdbcClient (JdbcTemplate) -> HikariCP: DataSourceUtils.getConnection() | Có @Transactional thì dùng chung conn của tx.
JdbcClient (JdbcTemplate) -> PostgreSQL: PreparedStatement + bind args + executeQuery
PostgreSQL --> JdbcClient (JdbcTemplate): ResultSet 2 dòng
JdbcClient (JdbcTemplate) -> JdbcClient (JdbcTemplate): DataClassRowMapper (price_vnd -> priceVnd)
JdbcClient (JdbcTemplate) -> HikariCP: đóng ResultSet, Statement; trả connection | Luôn chạy trong finally.
JdbcClient (JdbcTemplate) --> ProductJdbcRepo: List<Product>
note: Nhánh lỗi: INSERT trùng SKU
PostgreSQL -x JdbcClient (JdbcTemplate): SQLException (SQLState 23505) | Mã lỗi riêng từng hãng DB.
JdbcClient (JdbcTemplate) -x ProductJdbcRepo: DuplicateKeyException | Unchecked, độc lập DB; connection đã trả sạch.
```

Hai chi tiết sống còn về connection và transaction cần nắm chắc:

- **Trong và ngoài `@Transactional`:** `DataSourceUtils.getConnection()` kiểm tra `TransactionSynchronizationManager` (`ThreadLocal`). Nếu đang trong `@Transactional`, mọi lệnh `JdbcClient` (và cả JPA) chạy trên **cùng một connection** và cùng commit/rollback. Nếu gọi ngoài transaction, mỗi câu lệnh tự mượn một connection riêng ở chế độ auto-commit — câu 2 lỗi thì câu 1 đã commit rồi.
- **Trộn JPA và `JdbcClient` trong cùng `@Transactional`:** vì JPA giữ thay đổi trong persistence context tới lúc flush, nếu bạn vừa `orderRepo.save(...)` bằng JPA rồi đọc lại bảng `orders` bằng `JdbcClient` ngay trong cùng transaction, hãy gọi `entityManager.flush()` trước để JDBC nhìn thấy dữ liệu mới. Ngược lại, `UPDATE` bằng JDBC không tự làm mới entity đã nạp trong persistence context.

**Chọn đúng method kết thúc của `JdbcClient`:**

| Method kết thúc | Kết quả trả về | Khi kết quả rỗng (0 dòng) |
|---|---|---|
| `.query(X.class).list()` | `List<X>` | List rỗng `[]` |
| `.query(X.class).optional()` | `Optional<X>` | `Optional.empty()` (ưu tiên cho tra cứu có thể vắng) |
| `.query(X.class).single()` | `X` | Ném `EmptyResultDataAccessException` (> 1 dòng ném `IncorrectResultSizeDataAccessException`) |
| `.query(X.class).stream()` | `Stream<X>` lười | Stream rỗng (**bắt buộc đóng** trong `try-with-resources`) |
| `.update()` | `int` số dòng ảnh hưởng | `0` |

**Ánh xạ kết quả và dịch `SQLException`:**
- `.query(Product.class)` dùng **`DataClassRowMapper`** cho Java `record` (tự khớp không phân biệt hoa thường và bỏ dấu gạch dưới: `price_vnd` → `priceVnd`). Với class thường cần cờ compiler `-parameters`; cột cho phép `NULL` phải dùng kiểu wrapper (`Integer`) thay vì `int`; và với đường nóng đọc hàng triệu dòng, viết `RowMapper` tay (`rs.getLong("id")`) sẽ nhanh hơn reflection.
- Spring tự dịch mọi `SQLException` (checked, mã lỗi khác nhau giữa PostgreSQL/MySQL/H2) sang cây **`DataAccessException`** (unchecked, giữ nguyên `SQLException` làm `cause`), ví dụ: `DuplicateKeyException` (vi phạm `UNIQUE`/PK → đổi sang lỗi nghiệp vụ 409), `DataIntegrityViolationException` (vi phạm `NOT NULL`/FK/`CHECK`), `CannotAcquireLockException` / `DeadlockLoserDataAccessException` (có thể retry), `BadSqlGrammarException` (lỗi cú pháp SQL), `QueryTimeoutException`.

### 2.2 Refactor (After): `ProductJdbcRepository` sạch gọn với Java 21 `record`

Đoạn code dưới đây xử lý tra cứu, truy vấn `IN (:skus)`, lấy khoá chính tự sinh với `GeneratedKeyHolder` và bắt lỗi trùng SKU đúng chuẩn (dựa vào `UNIQUE` constraint + `DuplicateKeyException`, tuyệt đối không dùng `SELECT` kiểm tra trước rồi mới `INSERT` vì dễ dính race condition):

```java
public record Product(long id, String sku, String name, long priceVnd, int stockQty) {}

@Repository
public class ProductJdbcRepository {
    private final JdbcClient jdbc;

    public ProductJdbcRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Product> findBySku(String sku) {
        return jdbc.sql("""
                select id, sku, name, price_vnd, stock_qty
                from products where sku = :sku
                """)
            .param("sku", sku)
            .query(Product.class)
            .optional();
    }

    public List<Product> findBySkus(List<String> skus) {
        if (skus.isEmpty()) return List.of(); // tránh sinh SQL lỗi cú pháp "IN ()"
        return jdbc.sql("select id, sku, name, price_vnd, stock_qty from products where sku in (:skus)")
            .param("skus", skus)
            .query(Product.class)
            .list();
    }

    public long insert(String sku, String name, long priceVnd, int stockQty) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                insert into products(sku, name, price_vnd, stock_qty)
                values (:sku, :name, :price, :qty)
                """)
            .param("sku", sku).param("name", name).param("price", priceVnd).param("qty", stockQty)
            .update(keys, "id"); // bắt buộc chỉ định cột "id" trên PostgreSQL
        return keys.getKey().longValue();
    }
}
```

Điểm dễ vấp trên PostgreSQL: nếu gọi `.update(keys)` mà không chỉ rõ tên cột `"id"`, PostgreSQL driver trả về **tất cả các cột** của dòng vừa chèn vào `KeyHolder`, làm `keys.getKey()` ném lỗi vì có nhiều hơn 1 giá trị. Ở tầng `@Service`, bạn bắt `DuplicateKeyException` để chuyển thành exception nghiệp vụ `SkuAlreadyExistsException` (HTTP 409).

## 3. Trừ tồn kho nguyên tử chống bán vượt và báo cáo đa bảng

### 3.1 Vì sao "đọc rồi ghi" bán vượt và cơ chế `UPDATE ... WHERE` nguyên tử

Sơ đồ dưới đây so sánh trực tiếp lỗi race condition của cách "đọc rồi ghi" (kể cả khi thêm `synchronized` — vốn vô dụng khi chạy nhiều pod) với câu `UPDATE` có điều kiện nguyên tử ở mức cô lập `READ COMMITTED` mặc định của PostgreSQL:

```flow
title: Đọc-rồi-ghi (bán vượt) vs UPDATE ... WHERE nguyên tử (stock_qty = 1)
actors: Request A, Request B, PostgreSQL (stock=1)
note: Cách sai: đọc rồi ghi -> cả hai đọc thấy 1, cùng ghi 0 (bán 2 món!)
Request A -> PostgreSQL (stock=1): SELECT stock_qty -> 1
Request B -> PostgreSQL (stock=1): SELECT stock_qty -> 1 | Khoảng hở không có khoá!
Request A -> PostgreSQL (stock=1): UPDATE SET stock_qty = 0 -> OK
Request B -> PostgreSQL (stock=1): UPDATE SET stock_qty = 0 -> OK | BÁN VƯỢT!
note: Cách đúng: UPDATE SET stock_qty = stock_qty - 1 WHERE sku = ? AND stock_qty >= 1
Request A -> PostgreSQL (stock=1): UPDATE ... WHERE stock_qty >= 1 | PostgreSQL khoá dòng, trừ còn 0.
Request B -> PostgreSQL (stock=1): UPDATE ... WHERE stock_qty >= 1 | Chờ khoá dòng của Request A.
PostgreSQL (stock=1) --> Request A: COMMIT (updated = 1 -> thành công)
PostgreSQL (stock=1) --> Request B: đánh giá lại WHERE trên stock=0 -> updated = 0 (hết hàng!)
```

### 3.2 Refactor (After): trừ kho trong transaction và báo cáo CTE + Window Function

Đặt điều kiện `stock_qty >= :q` ngay trong câu `UPDATE` (kèm constraint `CHECK (stock_qty >= 0)` dưới DB làm lớp phòng thủ cuối), rồi gom tất cả các dòng hàng của một đơn vào chung một `@Transactional` để dòng sau hết hàng thì rollback toàn bộ các dòng đã trừ trước đó:

```java
// SAU KHI SỬA: cập nhật nguyên tử, không có khoảng hở giữa đọc và ghi
public boolean tryDecreaseStock(String sku, int quantity) {
    int updated = jdbc.sql("""
            update products
               set stock_qty = stock_qty - :q
             where sku = :sku and stock_qty >= :q
            """)
        .param("q", quantity)
        .param("sku", sku)
        .update();
    return updated == 1;
}

@Transactional
public OrderId placeOrder(PlaceOrderRequest req) {
    for (var line : req.lines()) {
        if (!inventory.tryDecreaseStock(line.sku(), line.quantity())) {
            throw new OutOfStockException(line.sku()); // rollback mọi dòng đã trừ trước đó
        }
    }
    return orders.create(req); // JPA hoặc JDBC đều dùng chung transaction này
}
```

Khi logic phức tạp hơn nhiều bảng mới cần khoá bi quan `SELECT ... FOR UPDATE` trong transaction (chấp nhận giữ khoá lâu hơn). Riêng với một SKU quá nóng trong flash sale (hàng nghìn request/giây cùng tranh chấp 1 dòng), kể cả `UPDATE ... WHERE` cũng sẽ tạo hàng đợi khoá dòng trên PostgreSQL — khi đó cần đẩy trừ kho nóng lên Redis/Lua hoặc bộ nhớ cục bộ rồi đồng bộ về DB.

Với báo cáo đa bảng, `JdbcClient` đọc thẳng kết quả CTE + window function vào Java `record` mà không tạo bất kỳ entity nào:

```java
public record TopProduct(
    String categoryName, String sku, String name,
    long soldQty, long revenueVnd, int rankInCategory
) {}

public List<TopProduct> topSellers(Instant from, Instant to, int topN) {
    return jdbc.sql("""
            with sales as (
                select c.name as category_name, p.sku, p.name,
                       sum(l.quantity)               as sold_qty,
                       sum(l.quantity * l.price_vnd) as revenue_vnd
                from orders o
                join order_lines l on l.order_id = o.id
                join products p    on p.id = l.product_id
                join categories c  on c.id = p.category_id
                where o.status = 'PAID' and o.created_at >= :from and o.created_at < :to
                group by c.name, p.sku, p.name
            )
            select * from (
                select s.*,
                       row_number() over (partition by category_name order by sold_qty desc, sku) as rank_in_category
                from sales s
            ) ranked
            where rank_in_category <= :topN
            order by category_name, rank_in_category
            """)
        .param("from", from).param("to", to).param("topN", topN)
        .query(TopProduct.class)
        .list();
}
```

Lưu ý dùng khoảng nửa mở `>= :from and < :to`, thêm tie-breaker `sku` trong `order by` để thứ hạng ổn định, và kiểm tra bằng `EXPLAIN ANALYZE` (đánh index trên `orders(status, created_at)`).

## 4. Batch ghi 100.000 dòng, stream đọc 3 triệu dòng và Testcontainers

### 4.1 Batch update với `JdbcTemplate` và đọc lớn bằng `stream()`

`JdbcClient` không thay thế hoàn toàn `JdbcTemplate` ở thao tác batch nâng cao. Khi nhập 100.000 dòng giá, dùng `jdbcTemplate.batchUpdate(sql, rows, 1_000, setter)` để gom mỗi 1.000 câu thành một lần `executeBatch()`:

```java
public record PriceRow(String sku, long priceVnd) {}

@Transactional
public void importPrices(List<PriceRow> rows) {
    jdbcTemplate.batchUpdate(
        "update products set price_vnd = ? where sku = ?",
        rows,
        1_000,
        (ps, row) -> {
            ps.setLong(1, row.priceVnd());
            ps.setString(2, row.sku());
        }
    );
}
```

Với câu `INSERT` hàng loạt trên PostgreSQL, thêm `?reWriteBatchedInserts=true` vào JDBC URL (MySQL là `rewriteBatchedStatements=true`) để driver viết lại thành `INSERT ... VALUES (...), (...)` nhiều dòng. Đừng dựa vào số đếm chính xác trong mảng kết quả `batchUpdate` vì một số driver trả `-2` (`Statement.SUCCESS_NO_INFO`) khi đã gộp lô. Với hàng triệu dòng, nhớ chia nhỏ commit theo lô (ví dụ 10.000 dòng/tx) hoặc dùng Spring Batch.

Còn khi **xuất 3 triệu đơn hàng ra CSV**, gọi `.list()` sẽ làm OOM ngay. Phải đáp ứng đủ **ba điều kiện cùng lúc** để PostgreSQL JDBC dùng server-side cursor và giữ RAM cố định: `.stream()`, `fetchSize > 0` và nằm trong `@Transactional(readOnly = true)` (tắt auto-commit), kèm `try-with-resources`:

```java
public record OrderExportRow(long id, String customerName, long totalVnd, Instant createdAt) {}

@Component
public class OrderExporter {
    private final JdbcClient streamingJdbc;

    public OrderExporter(JdbcTemplate base) {
        JdbcTemplate t = new JdbcTemplate(base.getDataSource());
        t.setFetchSize(1_000); // đọc từng đợt 1.000 dòng thay vì tải cả 3 triệu dòng
        this.streamingJdbc = JdbcClient.create(t);
    }

    @Transactional(readOnly = true) // bắt buộc trên PostgreSQL để tắt auto-commit
    public void exportMonth(Instant from, Instant to, Writer out) {
        try (Stream<OrderExportRow> rows = streamingJdbc.sql("""
                select o.id, c.name as customer_name, o.total_vnd, o.created_at
                from orders o join customers c on c.id = o.customer_id
                where o.created_at >= :from and o.created_at < :to
                order by o.id
                """)
                .param("from", from).param("to", to)
                .query(OrderExportRow.class)
                .stream()) {
            rows.forEach(r -> writeCsvLine(out, r));
        }
    }
}
```

Chạy các job export kéo dài nhiều phút trên read replica hoặc ngoài giờ cao điểm để tránh giữ connection lâu trên primary.

### 4.2 Integration test với `@JdbcTest` và Testcontainers PostgreSQL

Mock `JdbcClient` không hề kiểm chứng được câu SQL có đúng cú pháp hay constraint có chạy không. Dùng `@JdbcTest` (chỉ dựng tầng JDBC, nhanh hơn `@SpringBootTest`) kèm `@ServiceConnection` (Spring Boot 3.1+) trỏ vào container `postgres:16`:

```java
@JdbcTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(ProductJdbcRepository.class)
class ProductJdbcRepositoryTest {
    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");

    @Autowired ProductJdbcRepository repo;

    @Test
    void stockNeverGoesNegative() {
        repo.insert("AOK-00001", "Áo khoác", 199_000, 5);
        assertThat(repo.tryDecreaseStock("AOK-00001", 3)).isTrue();
        assertThat(repo.tryDecreaseStock("AOK-00001", 3)).isFalse();
        assertThat(repo.findBySku("AOK-00001")).get()
                .extracting(Product::stockQty).isEqualTo(2);
    }

    @Test
    void duplicateSkuIsTranslatedToSpringException() {
        repo.insert("AOK-00001", "Áo", 100_000, 1);
        assertThatThrownBy(() -> repo.insert("AOK-00001", "Áo 2", 100_000, 1))
                .isInstanceOf(DuplicateKeyException.class);
    }
}
```

Để kiểm chứng chịu tải đồng thời thật sự, bạn có thể viết thêm test khởi tạo tồn kho = 10 rồi bắn 50 thread song song gọi `tryDecreaseStock(sku, 1)` và khẳng định đúng 10 lần thành công, tồn kho cuối bằng `0`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Ghép giá trị hoặc tên cột từ request trực tiếp vào chuỗi SQL

- **Triệu chứng:** Từ khoá có dấu nháy (`O'Reilly`) gây lỗi cú pháp 500; payload `' OR '1'='1` làm lộ toàn bộ bảng.
- **Nguyên nhân:** Dựng SQL bằng `"where name = '" + keyword + "'"` hoặc `String.format(...)`.
- **Cách phát hiện:** Tìm `sql("..." +` và `String.format` trong các class repository; chạy SonarQube/Semgrep.
- **Cách sửa:** Mọi giá trị truyền qua `.param("name", val)`; tên cột sắp xếp hoặc tên bảng động phải ánh xạ từ whitelist cố định (`Map.of("price", "price_vnd")`).

### 5.2 Dùng `single()` hoặc `queryForObject()` cho truy vấn có thể không có dữ liệu

- **Triệu chứng:** API trả 500 kèm `EmptyResultDataAccessException: Incorrect result size: expected 1, actual 0` mỗi khi khách tra một mã không tồn tại.
- **Nguyên nhân:** `single()` và `JdbcTemplate.queryForObject()` quy định bắt buộc phải có đúng 1 dòng.
- **Cách phát hiện:** Log production xuất hiện `EmptyResultDataAccessException` ở các API GET chi tiết.
- **Cách sửa:** Dùng `.optional()` cho mọi truy vấn "có thể vắng"; chỉ dùng `.single()` khi chắc chắn luôn có 1 dòng (như `SELECT count(*)`).

### 5.3 "Đọc rồi ghi" hoặc thêm `synchronized` khi trừ tồn kho / dùng voucher

- **Triệu chứng:** Tồn kho bị âm hoặc voucher được dùng quá số lượt giới hạn mỗi đợt cao điểm dù code đã kiểm tra `if (stock >= qty)` (hoặc gắn `synchronized`).
- **Nguyên nhân:** Khoảng hở giữa `SELECT` và `UPDATE` cho phép request song song chen vào; còn `synchronized` chỉ khoá trong 1 JVM, hoàn toàn vô tác dụng khi chạy nhiều pod.
- **Cách phát hiện:** Chạy test 50 thread đồng thời hoặc kiểm tra dữ liệu bất thường `SELECT * FROM products WHERE stock_qty < 0`.
- **Cách sửa:** Dùng câu `UPDATE ... WHERE stock_qty >= :q` và kiểm tra `updated == 1` (kèm `CHECK (stock_qty >= 0)` ở DB); hoặc dùng `SELECT ... FOR UPDATE` trong transaction khi logic phức tạp hơn.

### 5.4 Thực hiện nhiều câu lệnh ngoài `@Transactional` hoặc quên đóng `stream()` / thiếu `fetchSize`

- **Triệu chứng:** Dữ liệu ở trạng thái nửa vời sau lỗi (đã trừ kho nhưng không có đơn); hoặc job xuất CSV dùng `.stream()` vẫn nổ `OutOfMemoryError` hay giữ cạn HikariCP pool.
- **Nguyên nhân:** Ngoài `@Transactional`, mỗi câu `JdbcClient` mượn connection riêng và tự commit; còn trên PostgreSQL, `.stream()` không có `fetchSize > 0` + `@Transactional(readOnly = true)` vẫn tải toàn bộ kết quả vào RAM, và quên `try-with-resources` làm rò cursor.
- **Cách phát hiện:** Log `DataSourceTransactionManager=DEBUG` không thấy `Creating new transaction`; chạy thử export với `-Xmx256m` thấy heap tăng vọt ngay trước khi ghi dòng đầu tiên.
- **Cách sửa:** Bọc chuỗi thao tác nhiều bước trong `@Transactional`; luôn kết hợp đủ `stream()` + `fetchSize` + `@Transactional(readOnly = true)` + `try-with-resources`.

:::pitfall Đừng dùng H2 để test SQL thuần viết cho PostgreSQL
H2 dù bật chế độ tương thích PostgreSQL vẫn khác ở `ON CONFLICT`, `RETURNING`, `jsonb`, hàm cửa sổ nâng cao và hành vi khoá dòng khi `UPDATE`. Test xanh trên H2 rồi nổ lỗi cú pháp trên production là chuyện rất thường gặp — hãy luôn chạy `@JdbcTest` trên Testcontainers đúng phiên bản PostgreSQL production.
:::

## 6. Trade-off và khi nào không dùng

**Chọn giữa `JdbcTemplate`, `NamedParameterJdbcTemplate` và `JdbcClient`:**

| Tiêu chí | `JdbcTemplate` | `NamedParameterJdbcTemplate` | `JdbcClient` (Spring 6.1+) |
|---|---|---|---|
| Kiểu tham số | `?` theo vị trí | `:name` có tên | Cả hai |
| Ánh xạ Java `record` | Tự truyền `DataClassRowMapper` | Tự truyền `DataClassRowMapper` | `.query(Record.class)` gọn sẵn |
| Kết quả có thể vắng | Tự bắt exception hoặc dùng `query` | Tự bắt exception | `.optional()` có sẵn |
| Batch nâng cao / callback cấp thấp | Đầy đủ (`batchUpdate`) | Có | Dùng `JdbcTemplate` bên dưới |
| Khuyến nghị | Batch lớn, cấu hình `fetchSize`, code cũ | Code cũ | **Mặc định cho code mới** |

**SQL thuần (`JdbcClient`) hay Spring Data JPA:**

| Tiêu chí | `JdbcClient` / `JdbcTemplate` | Spring Data JPA |
|---|---|---|
| Kiểm soát câu SQL | 100% tường minh, không "phép màu" | Gián tiếp qua Hibernate |
| CRUD & đồ thị quan hệ cha–con | Phải tự viết SQL và quản lý lưu con | Rất nhanh nhờ dirty checking, cascade |
| Báo cáo đa bảng, cập nhật nguyên tử, batch | Tự nhiên, tối ưu hiệu năng | Gượng, tốn chi phí persistence context |
| Chi phí ẩn (N+1, snapshot RAM) | Không có | Dễ dính nếu thiếu kinh nghiệm |

**Khi nào KHÔNG nên dùng `JdbcClient` / SQL thuần:**
- Nghiệp vụ thao tác trên đồ thị domain phức tạp (đơn hàng kèm nhiều dòng, địa chỉ, khuyến mãi) với nhiều thay đổi nhỏ trên entity: JPA giúp tiết kiệm rất nhiều code lặp.
- Màn hình tìm kiếm có 8–10 bộ lọc tuỳ chọn động: tự ghép chuỗi SQL bằng `if` dễ sinh bug cú pháp hoặc SQL injection — hãy dùng JPA `Specification` hoặc jOOQ.

Cây quyết định nhanh khi chọn tầng truy cập DB trong Spring Boot:

```text
Thao tác trên đồ thị entity có quan hệ, nhiều thay đổi nhỏ? -> Spring Data JPA
Báo cáo nhiều bảng, GROUP BY, CTE, window function?         -> JdbcClient + record
Cập nhật có điều kiện chống race condition?                 -> JdbcClient UPDATE..WHERE
Ghi hàng chục/trăm nghìn dòng?                              -> JdbcTemplate.batchUpdate
Đọc hàng triệu dòng xuất file?                              -> stream() + fetchSize + tx
Tìm kiếm động nhiều bộ lọc tuỳ chọn?                        -> Specification hoặc jOOQ
```

## 7. Checklist khi Review PR

- **Có câu SQL nào ghép chuỗi (`+`, `String.format`) với dữ liệu đầu vào không?** Bắt buộc dùng `:param` / `?`, và dùng whitelist cho cột `ORDER BY`.
- **Truy vấn có thể không tìm thấy bản ghi có dùng `.optional()` thay vì `.single()` / `queryForObject()` không?**
- **Truy vấn `IN (:list)` đã kiểm tra `list.isEmpty()` trước khi chạy SQL chưa?**
- **Lệnh `insert` lấy ID tự sinh trên PostgreSQL có chỉ rõ tên cột khoá `.update(keys, "id")` chưa?**
- **Luồng đọc dữ liệu lớn bằng `.stream()` đã đủ cả 3 yếu tố (`fetchSize > 0`, `@Transactional(readOnly = true)`, `try-with-resources`) chưa?**
- **Repository SQL thuần có test chạy trên Testcontainers PostgreSQL (không mock `JdbcClient`, không dùng H2) không?**

## 8. Góc phỏng vấn

:::interview "`JdbcTemplate` và `JdbcClient` giúp gì so với JDBC thuần? Khi nào nên dùng SQL thuần thay vì JPA?"
- **`JdbcTemplate`** loại bỏ toàn bộ phần boilerplate và rủi ro rò tài nguyên của JDBC thuần: tự mượn connection qua `DataSourceUtils` (tự động dùng chung connection với `@Transactional` hiện tại, kể cả với JPA qua `JpaTransactionManager`), tạo `PreparedStatement`, bind tham số an toàn, duyệt `ResultSet`, đóng sạch tài nguyên trong `finally` kể cả khi lỗi, và dịch `SQLException` (checked, phụ thuộc hãng DB) sang cây **`DataAccessException`** (unchecked, nhất quán giữa mọi DB).
- **`JdbcClient`** (Spring 6.1 / Boot 3.2) là API fluent hiện đại xây trên `JdbcTemplate`, hỗ trợ cả tham số có tên lẫn vị trí, `.query(Record.class)` tự ánh xạ qua `DataClassRowMapper` và `.optional()` thay vì ném `EmptyResultDataAccessException`.
- **Chọn SQL thuần** cho báo cáo nhiều bảng, cập nhật có điều kiện chống race condition, batch/ETL lớn, tính năng riêng của DB (`ON CONFLICT`, `FOR UPDATE SKIP LOCKED`); **chọn JPA** cho CRUD nghiệp vụ trên đồ thị aggregate có quan hệ.

**Follow-up hay gặp:**
- *"Đọc 3 triệu dòng bằng `JdbcClient` mà không bị OOM thế nào?"* → Phải kết hợp đủ 3 điều kiện trên PostgreSQL: dùng `.stream()` đóng bằng `try-with-resources`, đặt `fetchSize > 0` (ví dụ 1.000), và chạy trong `@Transactional(readOnly = true)` để tắt auto-commit giúp driver dùng server-side cursor.
- *"`DuplicateKeyException` nên bắt và xử lý ở tầng nào?"* → Nên để repository ném tự nhiên `DuplicateKeyException`, còn tầng `@Service` bắt nó để dịch thành exception nghiệp vụ rõ nghĩa (như `SkuAlreadyExistsException`), rồi `@RestControllerAdvice` ánh xạ sang HTTP 409 Conflict — tránh kiểm tra trùng bằng `SELECT` trước `INSERT`.
- *"Nếu vừa sửa entity bằng JPA vừa đọc lại bằng `JdbcClient` trong cùng `@Transactional` thì có bẫy gì?"* → Thay đổi JPA vẫn nằm trong persistence context chưa đẩy xuống DB, nên `JdbcClient` có thể đọc phải dữ liệu cũ; cần gọi `entityManager.flush()` trước khi chạy truy vấn JDBC.

**Bị trừ điểm:** gọi `JdbcTemplate` là "ORM nhẹ", dùng `queryForObject()` cho tra cứu có thể vắng, hoặc không biết cách JDBC chia sẻ connection trong `@Transactional`.
:::

:::interview "Trừ tồn kho thế nào để không bán vượt khi nhiều request đồng thời? Batch insert bằng JDBC tối ưu ra sao?"
- **Trừ tồn kho:** tuyệt đối không đọc `stock_qty` lên Java rồi tính và `UPDATE` giá trị mới (và không dùng `synchronized` vì vô dụng trên nhiều pod). Hãy dùng một câu nguyên tử: `UPDATE products SET stock_qty = stock_qty - :q WHERE sku = :sku AND stock_qty >= :q` và kiểm tra `updated == 1`. Ở `READ COMMITTED`, PostgreSQL khoá dòng khi cập nhật và đánh giá lại mệnh đề `WHERE` trên giá trị mới nhất sau khi transaction trước commit. Đặt cả vòng lặp các dòng đơn hàng trong `@Transactional` kèm constraint `CHECK (stock_qty >= 0)` dưới DB.
- **Batch insert:** dùng `jdbcTemplate.batchUpdate(sql, rows, 1_000, setter)` và bật tham số driver `reWriteBatchedInserts=true` (PostgreSQL) hoặc `rewriteBatchedStatements=true` (MySQL) để gộp thành multi-row `INSERT`.

**Follow-up hay gặp:**
- *"Một SKU flash sale bị hàng nghìn request/giây cùng trừ kho thì câu `UPDATE` trên gặp vấn đề gì và giải quyết ra sao?"* → Hàng nghìn transaction cùng chờ khoá trên đúng 1 dòng DB gây nghẽn hàng đợi và cạn connection pool; lúc đó phải tách tồn kho nóng sang Redis (dùng Lua script trừ nguyên tử) hoặc giữ trong bộ nhớ phân mảnh rồi đồng bộ bất đồng bộ về DB.
- *"`SELECT ... FOR UPDATE` khác cập nhật có điều kiện `UPDATE ... WHERE` ở điểm nào?"* → `UPDATE ... WHERE` chỉ tốn 1 round-trip và giữ khoá ngắn hơn hẳn, phù hợp khi chỉ cần kiểm tra điều kiện đơn giản trên chính dòng đó; còn `SELECT ... FOR UPDATE` dùng khi cần đọc dữ liệu, chạy logic phức tạp qua nhiều bước/bảng rồi mới quyết định cập nhật trong cùng transaction.

**Bị trừ điểm:** đề xuất thêm `synchronized` lên method `@Service`, hoặc dùng `SELECT` kiểm tra số lượng rồi mới chạy `UPDATE`.
:::

## Key takeaways

- `JdbcTemplate` và `JdbcClient` (Spring 6.1+) cho bạn toàn quyền viết SQL, còn Spring lo mượn/trả connection, đóng tài nguyên và dịch `SQLException` sang `DataAccessException`.
- Trong `@Transactional`, `JdbcClient` dùng chung connection với JPA (nhớ `entityManager.flush()` trước khi đọc thay đổi JPA); ngoài transaction, mỗi câu tự commit riêng.
- Luôn dùng `.optional()` cho truy vấn có thể rỗng, kiểm tra list rỗng trước `IN (:list)`, và chỉ rõ cột `"id"` trong `GeneratedKeyHolder` trên PostgreSQL.
- Chống bán vượt bằng câu nguyên tử `UPDATE ... WHERE stock_qty >= :q` (kèm `CHECK` ở DB), không bao giờ đọc-rồi-ghi hay dùng `synchronized`.
- Ghi lớn dùng `jdbcTemplate.batchUpdate` + `reWriteBatchedInserts=true`; đọc triệu dòng dùng `.stream()` + `fetchSize > 0` + `@Transactional(readOnly = true)` + `try-with-resources`.
- Test repository SQL thuần bằng `@JdbcTest` và Testcontainers đúng phiên bản database production, không dùng H2 hay mock `JdbcClient`.
