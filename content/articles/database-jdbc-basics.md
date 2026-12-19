---
id: art-database-jdbc-basics
slug: database-jdbc-basics
title: "JDBC cơ bản: PreparedStatement, transaction, batch, fetch size và timeout"
summary: "Giải phẫu kiến trúc JDBC: đường đi từ App qua DataSource/Driver tới PostgreSQL, cơ chế Parse/Bind/Execute của PreparedStatement, autocommit, bẫy OOM khi setFetchSize thiếu autoCommit=false, batch và timeout nhiều lớp."
topic: database
subtopic: "Connection"
level: basic
readTimeMin: 28
tags: [database, jdbc, java, prepared-statement, batch, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-45, q-database-46]
relatedArticles: [database-connections-and-pooling, database-transactions-acid, database-upsert-batch-writes, database-data-types]
---

Dù dự án của bạn dùng Spring Data JPA, Hibernate, jOOQ hay MyBatis, mọi câu truy vấn từ JVM tới PostgreSQL hay MySQL cuối cùng đều đi qua **JDBC**. Chính những hành vi mặc định ở tầng này quyết định sống còn hiệu năng và độ ổn định của ứng dụng: chèn 10.000 dòng mất 8 giây hay 0,1 giây, xuất 1 triệu dòng tốn 0 MB hay 139 MB heap, và một câu SQL treo cứng bị cắt sau 5 giây hay kéo cạn toàn bộ connection pool. Hiểu rõ **kiến trúc tầng JDBC**, **giao thức `PreparedStatement`**, **cơ chế con trỏ `setFetchSize`** và **timeout nhiều lớp** giúp bạn bắt bệnh hệ thống ngay từ gốc.

*(Đã rành vòng đời Connection và `try-with-resources`? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng sang Mục 2–4 để xem sâu cơ chế `Parse/Bind`, số đo batch PostgreSQL/MySQL, bẫy OOM `setFetchSize` và kiểm chứng bằng Testcontainers.)*

## 1. Tổng quan: bài toán thực tế và kiến trúc của JDBC

Mục này điểm lại các sự cố tầng JDBC rất hay gặp trong dự án Java/Spring, rồi vẽ rõ kiến trúc và đường đi vật lý từ code nghiệp vụ xuống tới socket TCP của database.

### 1.1 Những sự cố tầng JDBC thường gặp trên ShopNow

Đội backend **ShopNow** từng xử lý hàng loạt sự cố mà code nghiệp vụ hoàn toàn đúng, nguyên nhân lại nằm ở cách dùng JDBC mặc định:

- **Lỗ hổng SQL Injection:** Một API tìm đơn nối chuỗi `"... WHERE code = '" + code + "'"`; kẻ tấn công gửi `' or '1'='1` và đọc được toàn bộ đơn hàng của người khác.
- **Job nhập 10.000 dòng tồn kho mất gần 8 giây:** Mỗi lệnh `INSERT` tự động commit riêng và tốn một chuyến khứ hồi mạng TCP.
- **Service xuất báo cáo CSV dính `OutOfMemoryError`:** Dù code duyệt `ResultSet` từng dòng và ghi thẳng ra file, JVM vẫn phình hơn 139 MB heap khi xuất 1 triệu dòng.
- **Cạn connection pool dù CPU database thấp:** Một vài truy vấn chậm hoặc chờ khoá không có timeout giữ kết nối hàng phút.
- **Chuỗi lỗi `25P02 current transaction is aborted`:** Code bắt một `SQLException` nhỏ giữa transaction PostgreSQL rồi chạy tiếp lệnh sau, khiến mọi lệnh kế tiếp đều nổ lỗi.
- **Rò rỉ kết nối sau vài giờ chạy và batch trên MySQL không nhanh lên:** Quên đóng `Connection`/`ResultSet` ở nhánh exception, hoặc gọi `addBatch()` trên MySQL nhưng tốc độ vẫn chậm y như chèn lẻ.

### 1.2 Kiến trúc JDBC và 5 đối tượng cốt lõi

**JDBC** (*Java Database Connectivity*, gói `java.sql`) là bộ giao diện chuẩn của Java để giao tiếp với cơ sở dữ liệu quan hệ. Bản thân JDK chỉ định nghĩa **interface**; mỗi hãng database cung cấp một **JDBC Driver** cài đặt các interface đó và biên dịch lời gọi Java thành giao thức mạng nhị phân (*wire protocol*) qua **TCP socket** (`pgjdbc` cho PostgreSQL, `mysql-connector-j` cho MySQL):

```text
+--------------------------------------------------------------------+
|  Ứng dụng Spring Boot (Service / Repository)                       |
|  Spring Data JPA (Hibernate) | jOOQ | MyBatis | JdbcTemplate       |
+---------------------------------+----------------------------------+
                                  v
+--------------------------------------------------------------------+
|  JDBC API (java.sql: DataSource, Connection, PreparedStatement...) |
+---------------------------------+----------------------------------+
                                  v
+--------------------------------------------------------------------+
|  DataSource Pool (HikariCP) / DriverManager                        |
|  (Giữ sẵn N kết nối TCP, cho mượn và thu hồi khi gọi close())      |
+---------------------------------+----------------------------------+
                                  v
+--------------------------------------------------------------------+
|  JDBC Driver (pgjdbc / mysql-connector-j)                          |
|  (Giao thức Parse/Bind/Execute, ánh xạ kiểu, batch, cursor fetch)  |
+---------------------------------+----------------------------------+
                                  v  TCP Socket (Port 5432 / 3306)
+--------------------------------------------------------------------+
|  Database Server (PostgreSQL / MySQL)                              |
+--------------------------------------------------------------------+
```

Toàn bộ API xoay quanh 5 đối tượng chính:
- **`DataSource`** (production luôn dùng pool như **HikariCP**, tránh `DriverManager` tạo kết nối TCP mới mỗi request — xem [Kết nối và connection pool](database-connections-and-pooling)): nhà máy cho mượn kết nối.
- **`Connection`**: đại diện cho **một phiên (session) có trạng thái** trên database — mang theo transaction đang mở, `statement_timeout`, timezone, server-side prepared statements và các cursor. `Connection` **không an toàn đa luồng** (*not thread-safe*), tuyệt đối không chia sẻ giữa các thread; khi dùng pool, gọi `conn.close()` chỉ trả kết nối về pool chứ không ngắt TCP.
- **`PreparedStatement`**: câu SQL có tham số `?`, tách biệt khung lệnh và dữ liệu.
- **`ResultSet`**: con trỏ duyệt từng dòng dữ liệu trả về.
- **`SQLException`**: ngoại lệ mang mã chuẩn 5 ký tự **`SQLState`** và mã lỗi riêng của database.

Luôn mở `Connection`, `PreparedStatement`, `ResultSet` trong khối **`try-with-resources`** (hoặc để `JdbcTemplate` quản lý) để đảm bảo đóng đúng thứ tự ngược lại kể cả khi văng exception.

## 2. Cơ chế `PreparedStatement`, Transaction và Batch Update

Mục này giải phẫu cách giao thức mạng của `PreparedStatement` vô hiệu hoá SQL Injection và cache kế hoạch thực thi, cách `autocommit` ảnh hưởng đến dữ liệu và tốc độ, cùng sự khác biệt giữa batch của PostgreSQL và MySQL.

### 2.1 `PreparedStatement`: giao thức Parse / Bind / Execute và Plan Cache

Nhiều lập trình viên hiểu nhầm rằng `PreparedStatement` chống SQL Injection bằng cách "tự động escape dấu nháy đơn". Thực tế hoàn toàn khác: trên PostgreSQL (**Extended Query Protocol**), driver tách câu SQL và dữ liệu người dùng thành các gói tin hoàn toàn riêng biệt trên TCP socket:

```flow
title: Luồng Parse / Bind / Execute của PreparedStatement trên PostgreSQL
actors: App (Java), pgjdbc Driver, PostgreSQL Parser, Executor
App (Java) -> pgjdbc Driver: prepareStatement("SELECT * FROM orders WHERE code = ?")
App (Java) -> pgjdbc Driver: setString(1, "' or '1'='1") và executeQuery()
pgjdbc Driver -> PostgreSQL Parser: 1. PARSE: khung SQL "... WHERE code = $1" | Chỉ khung SQL đi qua Parser dựng cây cú pháp!
pgjdbc Driver -> Executor: 2. BIND: tham số $1 = "' or '1'='1" | Gửi ở kênh dữ liệu riêng, không bao giờ parse thành SQL.
pgjdbc Driver -> Executor: 3. EXECUTE: so sánh cột code bằng đúng chuỗi đó
Executor --> pgjdbc Driver: 0 dòng khớp | Ghép chuỗi thông thường trả 2 dòng (toàn bảng).
pgjdbc Driver --> App (Java): ResultSet rỗng | An toàn 100% trước SQL Injection.
note: Sau 5 lần chạy (prepareThreshold=5), pgjdbc chuyển sang Server-side Prepared Statement để tái dùng Plan Cache
```

Thí nghiệm đo thật với `pgjdbc 42.7.8` trên bảng có 2 đơn hàng và input `' or '1'='1`: nối chuỗi trả **2 dòng** (lộ toàn bảng), còn `PreparedStatement` trả **0 dòng**.

Ba chi tiết thực chiến Senior cần nắm về `PreparedStatement`:
1. **Plan Cache (`prepareThreshold = 5`) và bẫy PgBouncer:** Sau 5 lần thực thi cùng một `PreparedStatement` trên một kết nối, `pgjdbc` yêu cầu PostgreSQL lưu câu lệnh đã parse ở phía server (*server-side prepared statement*, ví dụ `S_1`) để bỏ qua bước parse/plan ở các lần gọi sau. Tuy nhiên, nếu đứng giữa App và PostgreSQL là **PgBouncer ở chế độ transaction pooling**, mỗi transaction có thể trỏ sang một kết nối backend khác gây lỗi `prepared statement "S_1" does not exist` — cần dùng **PgBouncer 1.21+** với `max_prepared_statements > 0`, hoặc đặt `prepareThreshold=0` trong JDBC URL.
2. **Giới hạn của dấu `?`:** Tham số `?` **chỉ thay thế được cho giá trị (value)**, không bao giờ thay được tên bảng, tên cột, hướng sắp xếp (`ORDER BY ?`) hay từ khoá SQL. Mọi phần cấu trúc động bắt buộc phải chọn từ **whitelist** cố định trong code Java.
3. **Danh sách `IN` có độ dài thay đổi và ORM:** Thay vì ghép chuỗi sinh `IN (?, ?, ...)` khác nhau mỗi lần (vừa dễ lỗi vừa làm loãng plan cache), trên PostgreSQL hãy dùng `WHERE id = ANY(?)` truyền mảng qua `conn.createArrayOf("bigint", ids)`. Đừng chủ quan nghĩ dùng ORM là miễn nhiễm: ghép chuỗi vào **JPQL** hay `@Query(nativeQuery = true)` vẫn dính SQL Injection như thường; và role database của app chỉ nên có quyền DML (không làm owner / không có quyền `DROP`) để phòng thủ nhiều lớp.

### 2.2 `autocommit`, Transaction và bẫy `25P02` của PostgreSQL

Khi mượn một kết nối mới nguyên từ driver, mặc định **`getAutoCommit()` là `true`** (mỗi lệnh SQL là một transaction độc lập và commit ngay lập tức). Mức cô lập mặc định là `READ COMMITTED` trên PostgreSQL và `REPEATABLE READ` trên MySQL InnoDB (xem [Transaction và ACID](database-transactions-acid)).

Để `autocommit = true` gây ra hai hệ quả trực tiếp:
- **Mất tính nguyên tử:** Trừ tồn kho ở câu 1 rồi tạo đơn ở câu 2 — nếu câu 2 lỗi thì câu 1 đã commit không thể quay lại.
- **Tốc độ ghi cực chậm:** Mỗi lần commit đều buộc database ghi đồng bộ WAL xuống đĩa (`fsync`). Đo thực tế 10.000 câu `INSERT` trên PostgreSQL 17: chạy autocommit mất **7.843 ms**, gom vào một transaction kéo xuống **5.139 ms** (vẫn còn tốn 10.000 chuyến khứ hồi mạng).

**Điểm khác biệt sống còn giữa PostgreSQL và MySQL khi gặp lỗi trong transaction:** Trong một transaction PostgreSQL (`autoCommit = false`), ngay khi một câu lệnh thất bại (ví dụ `SELECT 1/0` văng `22012 division by zero`), PostgreSQL **đánh dấu hỏng toàn bộ transaction**. Nếu code Java `catch` exception rồi cố chạy tiếp câu SQL khác trên cùng kết nối, PostgreSQL sẽ từ chối mọi lệnh kế tiếp với lỗi **`25P02 current transaction is aborted, commands ignored until end of transaction block`** cho tới khi bạn gọi `conn.rollback()` (hoặc `conn.rollback(savepoint)`). Ngược lại, MySQL thường chỉ huỷ câu lệnh bị lỗi và vẫn cho transaction đi tiếp.

### 2.3 Batch Update: `addBatch` / `executeBatch` trên PostgreSQL vs MySQL

Thay vì chờ khứ hồi mạng sau từng dòng, `ps.addBatch()` gom nhiều bộ tham số trên RAM rồi `ps.executeBatch()` đẩy đi một lượt. Dưới đây là số liệu đo thật khi chèn **10.000 dòng** (lô 1.000 dòng, 1 transaction) bằng `pgjdbc 42.7.8` trên PostgreSQL 17 và `mysql-connector-j 9.4.0` trên MySQL 8.4:

| Phương pháp chèn 10.000 dòng | PostgreSQL 17 | MySQL 8.4 | Cơ chế gửi qua mạng |
|---|---|---|---|
| Từng lệnh, `autocommit = true` | 7.843 ms | — | 10.000 round-trip + 10.000 WAL `fsync` |
| Từng lệnh, 1 transaction | 5.139 ms | — | 10.000 round-trip + 1 WAL `fsync` |
| `addBatch` mặc định | **98 ms** | **3.848 ms** | PG pipeline sẵn; MySQL vẫn gửi từng lệnh lẻ! |
| `addBatch` + URL rewrite | **94 ms** (`reWriteBatchedInserts=true`) | **103 ms** (`rewriteBatchedStatements=true`) | Driver tự viết lại thành `INSERT ... VALUES (...), (...)` nhiều dòng |
| `COPY` (`CopyManager`) | **18 ms** | — | Stream CSV/nhị phân thẳng, bỏ qua SQL parser |

Hai điều cực kỳ đáng nhớ từ bảng đo:
1. **`mysql-connector-j` mặc định KHÔNG gộp batch:** Thiếu tham số `rewriteBatchedStatements=true` trong JDBC URL, gọi `addBatch()` trên MySQL chậm gần gấp **37 lần** (3.848 ms so với 103 ms). Trên PostgreSQL, `reWriteBatchedInserts=true` viết lại thành multi-row `VALUES` giúp tiết kiệm thêm CPU parse và đặc biệt lợi khi độ trễ mạng cao.
2. **Kích thước lô 500–5.000 dòng** là vùng cân bằng tốt nhất giữa tốc độ và bộ nhớ. Khi một dòng trong lô vi phạm ràng buộc, JDBC ném `BatchUpdateException` (có thể kiểm tra `getUpdateCounts()`). Với Hibernate/JPA, nhớ rằng chiến lược sinh khoá `GenerationType.IDENTITY` khiến Hibernate **tự động tắt batch insert** — hãy dùng `SEQUENCE` kèm `allocationSize` hoặc dùng trực tiếp `JdbcTemplate.batchUpdate`.

## 3. Đọc triệu dòng bằng `setFetchSize`, Timeout nhiều lớp và `SQLState`

Mục này giải phẫu cái bẫy `OutOfMemoryError` kinh điển nhất của PostgreSQL JDBC khi xuất dữ liệu lớn, phân biệt rạch ròi `setQueryTimeout` với `statement_timeout`, và cách xử lý lỗi sạch bằng `SQLState`.

### 3.1 `setFetchSize`: vì sao PostgreSQL cần `autoCommit = false` để tránh OOM

Hành vi mặc định của cả `pgjdbc` và `mysql-connector-j` khi gọi `ps.executeQuery()` là **hút toàn bộ kết quả vào bộ nhớ JVM** trước khi trả `ResultSet` về cho bạn. Gọi `rs.next()` thực chất chỉ là duyệt mảng đã tải sẵn trong RAM! Với 1 triệu dòng, dịch vụ lập tức nổ `OutOfMemoryError`.

Muốn driver kéo từng đợt 1.000 dòng, bạn gọi `ps.setFetchSize(1000)`. Tuy nhiên trên **PostgreSQL (`pgjdbc`)**, server phải mở một **cursor (portal)** sống trong phạm vi một transaction — nên nếu bạn quên tắt `autocommit`, **`pgjdbc` âm thầm bỏ qua `setFetchSize(1000)`** và lại tải toàn bộ 1 triệu dòng lên RAM!

```text
Đọc 1.000.000 dòng trên PostgreSQL 17 với ps.setFetchSize(1000):

[autoCommit = TRUE]  --> pgjdbc BỎ QUA fetchSize!
  PG Server ====(Đổ 1.000.000 dòng 1 lúc)====> JVM Heap (+139 MB!)
  -> Dòng đầu tiên sau 482 ms -> nguy cơ OutOfMemoryError rất cao!

[autoCommit = FALSE] --> pgjdbc mở Server-side Cursor (Portal)
  PG Server ==(Đợt 1: 1.000 dòng)==> JVM Heap (+0 MB, ghi CSV luôn)
  PG Server ==(Đợt 2: 1.000 dòng)==> JVM Heap (+0 MB, ghi CSV luôn)
  -> Dòng đầu tiên sau 2 ms -> Heap phẳng lì dù xuất 10 triệu dòng!
```

Trên **MySQL Connector/J**, có hai cách tránh tải hết vào RAM: bật `useCursorFetch=true` trên JDBC URL kèm `setFetchSize(1000)`, hoặc bật chế độ streaming bằng `setFetchSize(Integer.MIN_VALUE)` (lưu ý chế độ streaming khoá kết nối đó không cho chạy lệnh khác tới khi đọc hết `ResultSet`).

Nếu dùng **Spring Data JPA** với `Stream<Order>`, bạn cần đủ 3 thứ: `@Transactional(readOnly = true)`, `@QueryHint(name = HINT_FETCH_SIZE, value = "1000")`, và gọi `entityManager.detach(entity)` / `clear()` định kỳ (nếu không, Hibernate vẫn giữ mọi entity trong Persistence Context gây OOM). Ngoài ra, vì transaction mở suốt thời gian xuất CSV sẽ giữ snapshot MVCC cản `VACUUM` trên Primary, hãy luôn chạy job xuất lớn trên **Read Replica** hoặc phân trang theo khoảng `id` (keyset).

### 3.2 Timeout nhiều lớp: `setQueryTimeout` vs `statement_timeout` vs `socketTimeout`

Một hệ thống production không bao giờ chỉ dựa vào một loại timeout duy nhất — bạn cần phối hợp cả 3 lớp từ server xuống client:

1. **`statement_timeout` (phía PostgreSQL server):** Server tự đo thời gian thực thi lệnh và tự huỷ khi quá hạn — đo thật `SET statement_timeout = '500ms'` cắt ở **508 ms**, trả SQLState **`57014`** (`canceling statement due to statement timeout`). Lợi thế cực lớn: gắn cố định theo **Role** (`ALTER ROLE shop_api SET statement_timeout = '5s'`) giúp bảo vệ database ngay cả khi developer quên cấu hình trong code Java! (Trên MySQL 8, biến tương đương cho lệnh `SELECT` là `max_execution_time` tính theo mili giây).
2. **`Statement.setQueryTimeout(giây)` (phía JDBC client):** Driver tự chạy timer trên JVM; hết giờ, `pgjdbc` mở một **kết nối TCP phụ** gửi gói tin *Cancel Request* lên PostgreSQL (MySQL gửi lệnh `KILL QUERY`). Đo thật `setQueryTimeout(1)` với `pg_sleep(5)` dừng ở **1.050 ms**, cùng SQLState **`57014`** (`canceling statement due to user request`).
3. **Timeout tầng mạng (`connectTimeout` & `socketTimeout` trong URL, đơn vị giây):** Bảo vệ khi đường mạng đứt ngầm hoặc server treo cứng không phản hồi gói tin cancel. **`socketTimeout` bắt buộc phải lớn hơn thời gian chạy hợp lệ dài nhất**, vì nó cắt phăng kết nối TCP (pool phải huỷ kết nối đó) thay vì huỷ êm câu SQL.

Kết hợp thêm **`lock_timeout`** (chống lệnh migration chờ khoá làm tắc hàng đợi) và **`idle_in_transaction_session_timeout`** (cắt các kết nối lỡ mở transaction rồi treo ở tầng Java không commit).

```flow
title: Truy vấn chậm bị statement_timeout huỷ êm và trả kết nối sạch về HikariCP
actors: OrderService, HikariCP, pgjdbc, PostgreSQL
OrderService -> HikariCP: getConnection() | Mượn một kết nối từ pool.
OrderService -> pgjdbc: executeQuery("SELECT ... báo cáo nặng")
pgjdbc -> PostgreSQL: Parse / Bind / Execute
PostgreSQL -> PostgreSQL: Đạt mốc statement_timeout (500 ms) -> tự huỷ truy vấn
PostgreSQL -x pgjdbc: ERROR 57014 canceling statement due to statement timeout | Đo thực tế ở 508 ms.
pgjdbc -x OrderService: SQLException (57014) -> Spring dịch thành QueryTimeoutException
OrderService -> HikariCP: close() trả kết nối về pool | Kết nối TCP vẫn lành lặn, dùng lại ngay cho request sau.
note: Không có timeout, vài truy vấn treo sẽ chiếm sạch kết nối và làm chết cả service
```

### 3.3 Xử lý lỗi có chủ đích theo `SQLState`

Thay vì `catch (SQLException e)` rồi xử lý chung chung hoặc kiểm tra chuỗi thông điệp tiếng Anh (rất dễ vỡ khi nâng cấp DB), hãy dựa vào 5 ký tự chuẩn **`e.getSQLState()`** (trong Spring, `JdbcTemplate` và JPA tự dịch chúng thành cây **`DataAccessException`** không phụ thuộc hãng DB):

| `SQLState` | Ý nghĩa chuẩn | Spring Exception tương ứng | Cách xử lý đúng |
|---|---|---|---|
| `23505` | Vi phạm `UNIQUE` | `DuplicateKeyException` | Trả `409 Conflict` hoặc chuyển sang Upsert |
| `23503` / `23514` | Vi phạm FK / `CHECK` | `DataIntegrityViolationException` | Lỗi dữ liệu đầu vào (`400 Bad Request`) |
| `40001` / `40P01` | Serialization failure / Deadlock | `CannotAcquireLockException` | **Thử lại cả transaction** kèm backoff + jitter |
| `57014` | Truy vấn bị huỷ (timeout) | `QueryTimeoutException` | Không retry mù quáng; kiểm tra query plan/lock |
| `25P02` | Transaction PG đã hỏng | `UncategorizedSQLException` | Lỗi code: phải `rollback` sau lỗi trước đó |
| `08xxx` | Mất kết nối mạng / DB | `DataAccessResourceFailureException` | Pool tự loại kết nối hỏng; retry nếu idempotent |

## 4. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này cung cấp các mẫu code sạch Java 21 / Spring Boot 3.x cho toàn bộ các kịch bản trên ShopNow, kèm cách soi SQL thực sự driver gửi đi và Integration Test với Testcontainers.

### 4.1 Tìm kiếm động an toàn, Batch Insert và Xuất CSV 1 triệu dòng

**1. Tìm kiếm nhiều tiêu chí động an toàn (không nối biến vào SQL, whitelist cho `ORDER BY`):**

```java
public List<OrderRow> search(OrderSearch q) {
    StringBuilder sql = new StringBuilder(
        "SELECT id, code, status, total_vnd, created_at FROM orders WHERE customer_id = :cid");
    MapSqlParameterSource params = new MapSqlParameterSource("cid", q.customerId());

    if (q.status() != null) {
        sql.append(" AND status = :status");
        params.addValue("status", q.status());
    }
    sql.append(" ORDER BY ").append(switch (q.sort()) { // whitelist tuyệt đối
        case TOTAL -> "total_vnd DESC, id DESC";
        default    -> "created_at DESC, id DESC";
    }).append(" LIMIT :limit");
    params.addValue("limit", Math.min(q.limit(), 100));

    return namedJdbc.query(sql.toString(), params, (rs, i) -> new OrderRow(
        rs.getLong("id"), rs.getString("code"), rs.getString("status"),
        rs.getBigDecimal("total_vnd"), rs.getObject("created_at", OffsetDateTime.class)));
}
```

**2. Nhập lô nhanh và Xuất CSV 1 triệu dòng không OOM:**

```java
// Nhập 10.000 dòng (kèm reWriteBatchedInserts=true trên PG / rewriteBatchedStatements=true trên MySQL)
@Transactional
public void importStock(List<StockRow> rows) {
    jdbc.batchUpdate(
        "INSERT INTO supplier_stock (sku, qty, source_ts) VALUES (?, ?, ?) " +
        "ON CONFLICT (sku) DO UPDATE SET qty = excluded.qty, source_ts = excluded.source_ts",
        rows, 1000, (ps, r) -> {
            ps.setString(1, r.sku());
            ps.setInt(2, r.qty());
            ps.setObject(3, r.sourceTs()); // OffsetDateTime <-> timestamptz
        });
}

// Xuất 1 triệu dòng ra CSV: bắt buộc autoCommit=false + setFetchSize(1000) trên pgjdbc
public void exportOrdersCsv(OffsetDateTime from, OffsetDateTime to, Writer out) throws Exception {
    try (Connection conn = dataSource.getConnection()) {
        conn.setAutoCommit(false); // bắt buộc để pgjdbc mở cursor server-side
        conn.setReadOnly(true);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, customer_id, total_vnd FROM orders WHERE created_at >= ? AND created_at < ?")) {
            ps.setFetchSize(1000);
            ps.setObject(1, from);
            ps.setObject(2, to);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.write(rs.getLong(1) + "," + rs.getLong(2) + "," + rs.getBigDecimal(3) + "\n");
                }
            }
        }
        conn.commit();
    }
}
```

Với nhu cầu nạp hàng triệu dòng cực nhanh vào PostgreSQL, mở `CopyManager` ngay từ connection gốc: `conn.unwrap(PGConnection.class).getCopyAPI().copyIn("COPY price_stage FROM STDIN WITH (FORMAT csv)", reader)` (xem thêm quy trình `COPY` + bảng tạm ở bài [Upsert và ghi theo lô](database-upsert-batch-writes)).

### 4.2 Cấu hình Timeout nhiều lớp, Retry và soi SQL thực tế

Phối hợp cấu hình phía Spring Boot và Role PostgreSQL:

```properties
# application.properties — PostgreSQL (đổi sang rewriteBatchedStatements=true nếu dùng MySQL)
spring.datasource.url=jdbc:postgresql://db:5432/shop?reWriteBatchedInserts=true&connectTimeout=5&socketTimeout=120
spring.datasource.hikari.connection-timeout=3000
spring.datasource.hikari.leak-detection-threshold=30000
spring.jpa.properties.jakarta.persistence.query.timeout=5000
```

```sql
-- Đặt trực tiếp trên Role PostgreSQL để bảo vệ kể cả khi code quên set timeout
ALTER ROLE shop_api    SET statement_timeout = '5s';
ALTER ROLE shop_report SET statement_timeout = '5min';
ALTER ROLE shop_api    SET idle_in_transaction_session_timeout = '30s';
```

Khi bắt lỗi đồng thời (`40001` hoặc `40P01`), luôn retry **cả transaction** với backoff có jitter; nếu muốn thử một lệnh phụ mà không làm hỏng transaction lớn trên PostgreSQL, dùng `ON CONFLICT DO NOTHING` hoặc tạo `Savepoint` (`Savepoint sp = conn.setSavepoint(); ... conn.rollback(sp);`). Về ánh xạ kiểu: dùng `getObject(col, Integer.class)` cho cột nullable, `BigDecimal` cho tiền tệ (không `double`), `OffsetDateTime` cho `timestamptz` (không `getTimestamp` phụ thuộc timezone JVM — xem [Chọn kiểu dữ liệu](database-data-types)).

**Làm sao nhìn thấy chính xác những gì driver thực sự gửi xuống DB?**
- **Phía Database:** Kiểm tra `pg_stat_statements` (PostgreSQL) hoặc `performance_schema.events_statements_summary_by_digest` (MySQL). Nếu nhập 10.000 dòng mà thấy `calls = 10000` cho câu `INSERT` nghĩa là batch đã không gộp; nếu câu `SELECT ... WHERE order_id = $1` có `calls` gấp trăm lần số request là dấu hiệu N+1.
- **Phía ứng dụng (môi trường test):** Gắn `datasource-proxy` hoặc `P6Spy` (hoặc `hibernate.generate_statistics=true`) để đếm chính xác số câu SQL phát sinh trên mỗi API.

### 4.3 Integration Test kiểm chứng `statement_timeout` bằng Testcontainers

Viết test ngắn trên Testcontainers để chắc chắn cấu hình timeout và batch URL không bị ai đó vô tình xoá mất khi sửa `application.properties`:

```java
@SpringBootTest
@Testcontainers
class JdbcTimeoutAndBatchIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired DataSource dataSource;

    @Test
    void statementTimeoutCancelsSlowQueryWithSqlState57014() throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement st = conn.createStatement()) {
            st.execute("SET statement_timeout = '300ms'");
            SQLException ex = assertThrows(SQLException.class,
                () -> st.executeQuery("SELECT pg_sleep(3)"));
            assertThat(ex.getSQLState()).isEqualTo("57014");
        }
    }
}
```

## 5. Bẫy thường gặp và sự cố

### 5.1 Ghép chuỗi vào SQL, JPQL hoặc Native Query

- **Triệu chứng:** Lộ dữ liệu trái phép hoặc câu truy vấn báo lỗi cú pháp khi người dùng nhập tên chứa dấu nháy đơn (như `O'Brien`).
- **Nguyên nhân:** Dữ liệu đầu vào bị trộn trực tiếp vào văn bản SQL thay vì truyền tách biệt qua `PreparedStatement`.
- **Cách phát hiện:** Rà soát các phép `+`, `String.format`, hoặc nối `StringBuilder` đưa biến input vào SQL/JPQL; bật công cụ quét mã tĩnh (SonarQube/SpotBugs).
- **Cách sửa:** Mọi giá trị động đi qua tham số `?` / `:param`; tên cột và hướng `ORDER BY` chọn từ `switch` whitelist; danh sách `IN` dùng `= ANY(?)` trên PostgreSQL.

### 5.2 Đặt `setFetchSize(1000)` nhưng quên tắt `autocommit` trên PostgreSQL

- **Triệu chứng:** Service xuất báo cáo lớn vẫn ném `OutOfMemoryError` dù trong code đã gọi rõ `ps.setFetchSize(1000)`.
- **Nguyên nhân:** `pgjdbc` yêu cầu server-side cursor nằm trong một transaction; khi `autocommit = true`, driver âm thầm bỏ qua `setFetchSize` và tải hết kết quả vào heap.
- **Cách phát hiện:** Theo dõi heap tăng vọt ngay trong lệnh `executeQuery()` và độ trễ tới dòng đầu tiên tăng tuyến tính theo kích thước bảng.
- **Cách sửa:** Đặt `conn.setAutoCommit(false)` (hoặc chạy trong `@Transactional(readOnly = true)`) đi kèm `ps.setFetchSize(1000)`, ghi thẳng ra stream từng dòng.

### 5.3 Gọi `addBatch()` trên MySQL nhưng quên `rewriteBatchedStatements=true`

- **Triệu chứng:** Đã viết lại code dùng `addBatch()`/`executeBatch()` nhưng tốc độ chèn hàng chục nghìn dòng trên MySQL hầu như không cải thiện.
- **Nguyên nhân:** `mysql-connector-j` mặc định vẫn gửi từng câu `INSERT` rời rạc qua mạng.
- **Cách phát hiện:** Bật general log của MySQL hoặc soi `performance_schema` thấy số lần thực thi bằng đúng số dòng.
- **Cách sửa:** Thêm `rewriteBatchedStatements=true` vào JDBC URL của MySQL (và `reWriteBatchedInserts=true` cho PostgreSQL).

### 5.4 Nuốt lỗi trong transaction PostgreSQL (`25P02`) và thiếu timeout làm cạn pool

- **Triệu chứng:** Chuỗi lỗi `25P02 current transaction is aborted` kéo dài; hoặc pool HikariCP chạm `max` và request mới văng `connectionTimeout` dù CPU DB thấp.
- **Nguyên nhân:** Tiếp tục gửi lệnh trên kết nối PostgreSQL sau khi đã có lỗi mà chưa `rollback`; hoặc thiếu `statement_timeout` khiến truy vấn treo giữ kết nối mãi.
- **Cách phát hiện:** Tìm ngoại lệ đầu tiên đứng ngay trước chuỗi `25P02` trong log; kiểm tra `pg_stat_activity` tìm truy vấn chạy quá lâu.
- **Cách sửa:** Luôn `rollback` cả transaction khi lỗi (dùng `Savepoint` hoặc `ON CONFLICT` nếu lỗi là dự kiến); thiết lập `statement_timeout` theo Role + `setQueryTimeout` + `socketTimeout`.

:::pitfall Rò rỉ kết nối không gây lỗi ngay tại chỗ viết sai
Một nhánh `catch` quên gọi `conn.close()` sẽ không văng bất kỳ lỗi nào ở request gây rò rỉ. Chỉ tới vài giờ sau khi đủ 20–30 kết nối bị thất lạc, toàn bộ service mới đồng loạt chết với `SQLTransientConnectionException` ở những API hoàn toàn vô tội! Luôn dùng `try-with-resources` hoặc `JdbcTemplate`, và bật `spring.datasource.hikari.leak-detection-threshold=30000` ở môi trường dev/staging để HikariCP in thẳng stack trace nơi mượn kết nối mà không trả.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Hiểu JDBC không có nghĩa bạn phải viết JDBC thuần cho mọi màn hình. Bảng sau giúp chọn đúng mức trừu tượng cho từng loại công việc trong dự án Spring Boot:

| Tầng truy cập dữ liệu | Ưu điểm | Nhược điểm | Khi nào nên dùng |
|---|---|---|---|
| **JDBC thuần (`java.sql`)** | Kiểm soát tuyệt đối cursor, `CopyManager`, `Savepoint`, không thêm phụ thuộc | Code dài dòng, tự map `ResultSet`, dễ quên đóng tài nguyên nếu thiếu `try-with-resources` | Công cụ xuất CSV hàng triệu dòng, `COPY`, thư viện lõi nhẹ |
| **`JdbcTemplate` / `JdbcClient`** | Tự đóng tài nguyên, dịch `SQLException` sang `DataAccessException`, kiểm soát SQL rõ ràng | Tự viết SQL và ánh xạ dòng (nhưng gọn với Java 21 `record`) | Batch insert lớn, `ON CONFLICT`, báo cáo Window Function/CTE |
| **jOOQ** | Viết SQL type-safe kiểm tra ngay lúc biên dịch, sinh code từ schema thật | Thêm bước build codegen trong CI/CD | Hệ thống nhiều câu SQL báo cáo/lọc phức tạp |
| **Spring Data JPA / Hibernate** | Rất nhanh cho CRUD nhiều entity, quản lý quan hệ & dirty checking tự động | Ẩn SQL dễ dính N+1, `IDENTITY` tắt batch, khó tối ưu streaming triệu dòng | Nghiệp vụ CRUD tiêu chuẩn (vẫn phải nắm JDBC bên dưới để tuning!) |

**Khi nào KHÔNG nên viết JDBC thuần:**
- **Màn hình CRUD thông thường nhiều quan hệ cha–con:** Viết tay hàng trăm dòng `ps.set...` và `rs.get...` tốn công bảo trì và dễ lệch thứ tự chỉ số cột — dùng Spring Data JPA hoặc `JdbcClient` sạch hơn nhiều.
- **Truy vấn động có hàng chục tổ hợp bộ lọc phức tạp:** Nếu không dùng `NamedParameterJdbcTemplate` hay jOOQ/QueryDSL, việc tự quản lý chỉ số `?` (1, 2, 3...) trong JDBC thuần rất dễ đặt nhầm vị trí tham số.

Cây quyết định nhanh cho tầng truy cập dữ liệu Java:

```text
Viết thao tác truy cập Database trong Java/Spring?
  |-- Có input người dùng? -> Luôn PreparedStatement / :param;
  |                           cột & ORDER BY chỉ từ whitelist
  |-- Nhiều lệnh nguyên tử?-> 1 transaction (@Transactional)
  |-- Ghi chục nghìn dòng? -> Batch 500-5000 + rewrite URL; lớn->COPY
  |-- Đọc/xuất triệu dòng? -> PG: autoCommit=false + setFetchSize
  |                           (chạy trên Replica, ghi stream ngay)
  |-- Phòng truy vấn treo? -> statement_timeout Role + socketTimeout
  +-- Xử lý SQLException?  -> Theo SQLState: retry 40001/40P01 cả tx;
                              23xxx trả 4xx; PG lỗi là phải rollback
```

## 7. Checklist khi Review PR tầng truy cập dữ liệu (JDBC / Spring)

- **Chống SQL Injection triệt để:** Có bất kỳ chỗ nào nối biến trực tiếp vào SQL, JPQL hay native `@Query` không? Tên cột động và `ORDER BY` đã qua `switch` whitelist chưa?
- **An toàn tài nguyên và thread:** Mọi `Connection`/`PreparedStatement`/`ResultSet` tự mở đã bọc trong `try-with-resources` chưa? Có đối tượng JDBC nào bị khai báo làm field của bean singleton không?
- **Cấu hình Batch & Streaming đúng driver:** Batch MySQL đã có `rewriteBatchedStatements=true` chưa? Xuất dữ liệu lớn trên PostgreSQL có đảm bảo **cả `autoCommit=false` lẫn `setFetchSize`** không?
- **Timeout và bảo vệ pool:** Role DB và ứng dụng đã có `statement_timeout`, `connectionTimeout`, `socketTimeout` hợp lý chưa?
- **Xử lý lỗi và kiểu dữ liệu:** Code có nuốt lỗi giữa transaction PostgreSQL (gây `25P02`) không? Tiền tệ dùng `BigDecimal`, thời gian dùng `OffsetDateTime`, cột nullable đọc qua `getObject(..., Integer.class)` thay vì `getInt()` chưa?

## 8. Góc phỏng vấn

:::interview "Vì sao PreparedStatement chống được SQL Injection? Nó có giới hạn gì?"
Trả lời đi thẳng vào cơ chế giao thức thay vì nói chung chung:

1. **Bản chất cơ chế (tách khung lệnh khỏi dữ liệu):** Khi ghép chuỗi, input `' or '1'='1` trở thành một phần văn bản SQL và làm đổi cây cú pháp (đo thật trả toàn bộ 2 dòng thay vì 0). Với `PreparedStatement`, driver gửi câu SQL có placeholder (`$1`) qua gói tin **Parse** và gửi giá trị input qua gói tin **Bind** hoàn toàn tách biệt trên giao thức mạng — dữ liệu không bao giờ đi qua bộ phân tích cú pháp SQL. Ngoài ra sau `prepareThreshold` (mặc định 5 lần trên `pgjdbc`), server lưu lại để tái sử dụng plan cache.
2. **Giới hạn bắt buộc phải biết:** Dấu `?` chỉ tham số hoá được **giá trị**, không thay được tên bảng, tên cột, từ khoá hay `ORDER BY`. Mọi phần cấu trúc động đó phải ánh xạ qua **whitelist** cố định (`switch` trong Java).
3. **Phòng thủ nhiều lớp:** Tài khoản database của ứng dụng chỉ nên cấp quyền DML cần thiết (không phải owner, không có quyền DDL) để hạn chế tối đa thiệt hại nếu có sơ suất.

**Follow-up hay gặp:**
- *"Làm sao truyền một danh sách ID có độ dài thay đổi vào mệnh đề `IN (...)` một cách an toàn và tốt cho plan cache?"* → Trên PostgreSQL, tránh sinh chuỗi `IN (?, ?, ...)` dài ngắn khác nhau; dùng **`WHERE id = ANY(?)`** và truyền mảng JDBC qua `conn.createArrayOf("bigint", ids)` (một khung câu SQL cố định duy nhất).
- *"Dùng Spring Data JPA / Hibernate có miễn nhiễm 100% với SQL Injection không?"* → **Không.** Nếu bạn nối chuỗi biến người dùng vào câu JPQL (`"SELECT u FROM User u WHERE u.name = '" + name + "'"`) hay `@Query(nativeQuery = true)`, lỗ hổng SQL Injection vẫn xảy ra y hệt JDBC thuần — luôn phải bind tham số qua `:name` hoặc `?1`.

**Bị trừ điểm:** Nói `PreparedStatement` chống SQL Injection bằng cách "escape dấu nháy đơn", nghĩ rằng có thể truyền tên cột vào `ORDER BY ?`, hoặc dùng `String.format` dựng câu SQL.
:::

:::interview "Cần chèn 1 triệu dòng và xuất 1 triệu dòng bằng JDBC: bạn làm thế nào cho nhanh và không bị OutOfMemoryError?"
Trình bày rõ hai chiều Ghi và Đọc kèm các bẫy mặc định của từng driver:

1. **Chiều ghi (chèn 1 triệu dòng):** Tắt `autocommit`, gom lô 1.000–5.000 dòng mỗi lần gọi `addBatch()`/`executeBatch()` và commit theo từng lô hợp lý (đo 10.000 dòng trên PostgreSQL giảm từ 7.843 ms xuống ~94–98 ms). Bắt buộc bật **`rewriteBatchedStatements=true`** trên MySQL (kéo từ 3.848 ms xuống 103 ms) và khuyến nghị `reWriteBatchedInserts=true` trên PostgreSQL. Khi nạp cực lớn vào PostgreSQL, dùng **`COPY`** (`CopyManager`) vào bảng tạm rồi upsert — nhanh nhất (18 ms cho 10.000 dòng).
2. **Chiều đọc (xuất 1 triệu dòng không OOM):** Mặc định `pgjdbc` hút toàn bộ kết quả vào JVM heap (+139 MB cho 1 triệu dòng, 482 ms mới có dòng đầu). Bắt buộc kết hợp **cả hai**: `conn.setAutoCommit(false)` **và** `ps.setFetchSize(1000)` để mở server-side cursor (đo được heap **+0 MB**, dòng đầu sau **2 ms**). Ghi thẳng từng dòng ra `Writer`/output stream (không gom vào `List`), và chạy trên **Read Replica** để transaction dài không giữ snapshot cản `VACUUM`. Trên MySQL dùng `useCursorFetch=true` + `setFetchSize` hoặc streaming `Integer.MIN_VALUE`.

**Follow-up hay gặp:**
- *"Vì sao gọi `addBatch()` trên MySQL mặc định gần như không nhanh hơn chèn từng dòng?"* → Vì mặc định `mysql-connector-j` vẫn gửi từng lệnh `INSERT` riêng lẻ qua mạng; chỉ khi bật `rewriteBatchedStatements=true` trong JDBC URL driver mới gộp chúng thành một câu `INSERT ... VALUES (...), (...)` nhiều dòng.
- *"Khi nào nên chọn PostgreSQL `COPY` thay vì JDBC `batchUpdate`?"* → Khi cần nạp hàng trăm nghìn đến hàng chục triệu dòng từ file/ETL hoặc đồng bộ toàn bảng (cần tốc độ tối đa, bỏ qua bước parse từng lệnh). Với nghiệp vụ cần xử lý lỗi chi tiết từng dòng hoặc lô nhỏ vài trăm dòng từ API, `batchUpdate` gọn và chuẩn JDBC hơn.

**Bị trừ điểm:** Đặt `setFetchSize(1000)` trên PostgreSQL nhưng quên tắt `autocommit`, hoặc đề xuất gọi `repository.findAll()` của Spring Data JPA rồi lặp ghi ra CSV.
:::

## Key takeaways

- Mọi ORM (JPA/Hibernate, MyBatis) đều chạy trên JDBC; mặc định của driver (`autocommit=true`, đọc toàn bộ vào RAM, không timeout) chỉ phù hợp truy vấn nhỏ.
- `PreparedStatement` tách khung lệnh (`Parse`) và dữ liệu (`Bind`) ở tầng giao thức để chống SQL Injection; tên cột và `ORDER BY` động phải dùng whitelist.
- Ghi nhiều dòng luôn tắt `autocommit`, dùng batch 500–5.000 dòng (MySQL bắt buộc `rewriteBatchedStatements=true`); nạp triệu dòng vào PostgreSQL dùng `COPY`.
- Xuất dữ liệu lớn trên PostgreSQL phải đặt cả `autoCommit=false` và `setFetchSize(1000)` để mở cursor tránh OOM, và nên chạy trên Read Replica.
- Bảo vệ connection pool bằng timeout nhiều lớp: `statement_timeout` theo Role DB, `setQueryTimeout`, `socketTimeout` (hết giờ trả SQLState `57014`).
- Bắt lỗi theo `SQLState` (retry `40001`/`40P01` cả transaction); trong PostgreSQL, gặp lỗi giữa transaction phải `rollback` hoặc `Savepoint` để tránh `25P02`.
