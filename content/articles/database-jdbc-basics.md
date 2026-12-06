---
id: art-database-jdbc-basics
slug: database-jdbc-basics
title: "JDBC cơ bản: PreparedStatement, transaction, batch, fetch size và timeout"
summary: "Ứng dụng Java nói chuyện với database qua JDBC: vòng đời Connection, PreparedStatement chống SQL injection, autocommit và transaction, batch nhanh gấp 80 lần, fetch size cho triệu dòng, timeout và SQLState. Số đo thật."
topic: database
subtopic: "Connection"
level: basic
readTimeMin: 28
tags: [database, jdbc, java, prepared-statement, batch, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-45, q-database-46]
relatedArticles: [database-connections-and-pooling, database-transactions-acid, database-upsert-batch-writes, database-data-types]
---

Dù dùng Spring Data JPA, jOOQ hay MyBatis, mọi truy vấn từ ứng dụng Java tới PostgreSQL hay MySQL cuối cùng đều đi qua JDBC. Những hành vi mặc định của tầng này quyết định rất nhiều thứ: chèn 10.000 dòng mất 8 giây hay 0,1 giây, đọc một triệu dòng tốn 0 MB hay 139 MB heap, một truy vấn treo bị huỷ sau 1 giây hay giữ kết nối mãi. Bài này đi qua các khái niệm JDBC cốt lõi với các bài toán của ShopNow, kèm số đo thật bằng pgjdbc 42.7.8 trên PostgreSQL 17 và mysql-connector-j 9.4.0 trên MySQL 8.4.

## 1. Tổng quan: JDBC là gì và vì sao cần hiểu nó

Mục này trả lời: JDBC nằm ở đâu trong ứng dụng, các đối tượng chính là gì, và những sự cố nào đến từ việc không hiểu nó.

### 1.1 Vấn đề cần giải quyết

Các dịch vụ Java của **ShopNow** gặp những vấn đề đều nằm ở tầng JDBC, dù code nghiệp vụ không sai:

- **Lỗ hổng SQL injection.** Một API tìm đơn hàng ghép chuỗi `"... WHERE code = '" + code + "'"`; ai đó gửi `' or '1'='1` và nhận về đơn của khách khác.
- **Job nhập dữ liệu chậm.** Chèn 10.000 dòng tồn kho mất gần 8 giây, vì mỗi lệnh `INSERT` là một transaction và một chuyến khứ hồi.
- **Dịch vụ báo cáo hết bộ nhớ.** Xuất một triệu dòng đơn hàng ra CSV làm JVM `OutOfMemoryError`, dù code đọc từng dòng và ghi ra file ngay.
- **Kết nối bị treo.** Một truy vấn chậm bất thường giữ kết nối hàng phút; pool cạn, mọi request khác chờ.
- **Lỗi "current transaction is aborted".** Sau một lỗi nhỏ đã được bắt và bỏ qua, mọi lệnh tiếp theo trên cùng kết nối đều thất bại.
- **Rò rỉ kết nối.** Code quên đóng `ResultSet`/`Statement` ở nhánh lỗi; sau vài giờ pool hết kết nối.
- **Batch trên MySQL không nhanh hơn.** Chuyển sang `addBatch()` nhưng nhập liệu trên MySQL vẫn chậm như cũ.

### 1.2 JDBC là gì

**JDBC** (Java Database Connectivity) là API chuẩn của Java để làm việc với database quan hệ, nằm trong gói `java.sql`. JDBC định nghĩa **giao diện**; mỗi database có một **driver** cài đặt các giao diện đó và nói giao thức mạng riêng của database (pgjdbc cho PostgreSQL, mysql-connector-j cho MySQL).

Năm đối tượng chính:

| Đối tượng | Vai trò |
|---|---|
| `DataSource` | Nhà máy cấp kết nối, thường là một pool (HikariCP) |
| `Connection` | Một phiên làm việc với database; mang trạng thái transaction |
| `PreparedStatement` | Câu SQL có tham số `?`, gửi SQL và dữ liệu tách biệt |
| `ResultSet` | Con trỏ duyệt kết quả từng dòng |
| `SQLException` | Lỗi, mang `SQLState` chuẩn và mã lỗi riêng của database |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc gọi điện tới tổng đài ngân hàng. `DataSource` là tổng đài phân line; `Connection` là một cuộc gọi đang mở với một nhân viên, và nhân viên nhớ mọi thứ bạn nói trong cuộc gọi (transaction). `PreparedStatement` là mẫu đơn in sẵn với các ô trống: bạn điền số tài khoản vào ô, nhân viên không bao giờ đọc ô đó như một mệnh lệnh. `ResultSet` là nhân viên đọc kết quả cho bạn từng dòng. Gác máy (đóng kết nối) là trả line cho người khác.

Phép so sánh đúng ở chỗ: kết nối mang trạng thái, và dữ liệu điền vào mẫu không bao giờ bị hiểu thành lệnh. Nó thiếu một điểm: "nhân viên" có thể đọc trước toàn bộ kết quả vào bộ nhớ của bạn trước khi bạn kịp nghe dòng đầu tiên, nếu bạn không dặn trước (fetch size).

**Vị trí trong ứng dụng.**

```text
 Code nghiệp vụ
   │  Spring Data JPA / Hibernate / jOOQ / MyBatis / JdbcTemplate
   ▼
 JDBC API (java.sql: Connection, PreparedStatement, ResultSet)
   │
 HikariCP (DataSource pool: giữ sẵn N kết nối, cho mượn, nhận lại)
   │
 Driver (pgjdbc / mysql-connector-j): giao thức mạng, ánh xạ kiểu, batch, fetch
   ▼  TCP
 PostgreSQL / MySQL
 Mọi ORM đều chạy trên tầng này: hiểu JDBC giúp đọc log, chẩn đoán hiệu năng và lỗi
```

### 1.3 Dùng để làm gì

Biết JDBC giúp:

- **Viết code truy cập dữ liệu an toàn**: tham số hoá chống SQL injection, đóng tài nguyên đúng.
- **Kiểm soát transaction**: biết khi nào lệnh được commit.
- **Ghi và đọc khối lượng lớn hiệu quả**: batch, fetch size, COPY.
- **Đặt giới hạn**: timeout cho truy vấn, kết nối.
- **Xử lý lỗi theo loại**: phân biệt lỗi trùng khoá, deadlock, timeout qua `SQLState`.
- **Hiểu ORM làm gì bên dưới**: Hibernate cũng gọi `addBatch`, `setFetchSize`.

### 1.4 Khi nào dùng JDBC trực tiếp

- **Ghi và đọc hàng loạt**: nhập file, xuất báo cáo, nơi ORM thêm chi phí không cần thiết.
- **Truy vấn SQL đặc thù**: window function, `ON CONFLICT`, CTE đệ quy (qua `JdbcTemplate` hoặc `NamedParameterJdbcTemplate`).
- **Thư viện nhỏ, không muốn kéo theo ORM.**

Với CRUD thông thường trên entity, JPA tiện hơn; nhưng các khái niệm trong bài vẫn áp dụng vì JPA chạy trên JDBC.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid). Quản lý pool kết nối (HikariCP, kích thước pool) có ở bài [Kết nối và connection pool](database-connections-and-pooling).

- **Mục 2**: thuật ngữ và mô hình "kết nối là phiên có trạng thái".
- **Mục 3**: vòng đời tài nguyên, PreparedStatement và SQL injection, autocommit và transaction, batch, fetch size, timeout, SQLException và SQLState.
- **Mục 4**: tìm đơn an toàn, nhập liệu nhanh, xuất triệu dòng, đặt timeout, xử lý lỗi, JdbcTemplate.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ và mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Driver** | Thư viện cài đặt JDBC cho một database | `org.postgresql:postgresql:42.7.8` |
| **JDBC URL** | Chuỗi mô tả địa chỉ và tham số kết nối | `jdbc:postgresql://db:5432/shop?reWriteBatchedInserts=true` |
| **autocommit** | Mỗi lệnh tự commit ngay; mặc định `true` | `conn.setAutoCommit(false)` |
| **Batch** | Gom nhiều lần thực thi một lệnh vào một lần gửi | `addBatch()` / `executeBatch()` |
| **Fetch size** | Số dòng driver lấy mỗi lần từ server | `setFetchSize(1000)` |
| **Query timeout** | Thời gian tối đa của một lệnh phía client | `setQueryTimeout(5)` |
| **statement_timeout** | Thời gian tối đa của một lệnh phía PostgreSQL | `SET statement_timeout = '5s'` |
| **SQLState** | Mã lỗi 5 ký tự theo chuẩn SQL | `23505` trùng khoá, `40P01` deadlock |
| **Server-side prepared statement** | Server lưu kế hoạch của câu lệnh để dùng lại | pgjdbc tự bật sau 5 lần chạy (`prepareThreshold`) |

**Mô hình tư duy: kết nối là một phiên có trạng thái, và mặc định của driver tối ưu cho truy vấn nhỏ.**

```text
 Kết nối mang theo:  transaction đang mở, cài đặt phiên (timezone, statement_timeout, search_path),
                     prepared statement đã lưu, con trỏ đang mở
   → trả về pool khi còn transaction dở hoặc cài đặt lạ: request sau thừa hưởng
 Mặc định driver:    autocommit = true, isolation READ COMMITTED (PostgreSQL), đọc TOÀN BỘ kết quả vào bộ nhớ,
                     không timeout, batch gửi từng lệnh (MySQL)
   → đúng cho truy vấn nhỏ; khối lượng lớn hoặc chậm phải cấu hình tường minh
```

## 3. Cơ chế hoạt động

Mục này đi qua từng cơ chế với số đo thật. Các phép đo chạy trên laptop, database trong Docker, kết nối qua cổng TCP local; con số tuyệt đối phụ thuộc máy, tỉ lệ giữa các cách mới là điều đáng nhớ.

### 3.1 Vòng đời tài nguyên và try-with-resources

`Connection`, `Statement` và `ResultSet` đều giữ tài nguyên: kết nối mượn từ pool, con trỏ phía server, bộ nhớ. Phải đóng theo thứ tự ngược với lúc mở, kể cả khi có exception. Cách đúng là **try-with-resources**:

```java
try (Connection conn = dataSource.getConnection();
     PreparedStatement ps = conn.prepareStatement(
         "SELECT id, total_vnd FROM orders WHERE customer_id = ?")) {
    ps.setLong(1, customerId);
    try (ResultSet rs = ps.executeQuery()) {
        while (rs.next()) {
            long id = rs.getLong("id");
            BigDecimal total = rs.getBigDecimal("total_vnd");
            // ...
        }
    }
}   // đóng rs, ps, conn theo thứ tự ngược, kể cả khi có exception
```

Với pool, `conn.close()` **không đóng** kết nối TCP mà trả nó về pool. Quên `close()` ở một nhánh lỗi là rò rỉ: kết nối không bao giờ quay về, sau một thời gian pool cạn và mọi request chờ `connectionTimeout`. Đó là sự cố "rò rỉ kết nối". HikariCP có `leakDetectionThreshold` (ví dụ 30 giây) để in stack trace của nơi mượn kết nối mà chưa trả.

Đối tượng JDBC **không an toàn đa luồng**: không chia sẻ một `Connection` hay `PreparedStatement` giữa các thread; mỗi đơn vị công việc mượn kết nối riêng.

**Hệ quả thực tế:** luôn dùng try-with-resources (hoặc `JdbcTemplate`, tự đóng hộ); bật phát hiện rò rỉ ở môi trường test.

### 3.2 PreparedStatement và SQL injection

Ghép chuỗi đưa dữ liệu người dùng vào **văn bản SQL**, nên dữ liệu có thể thay đổi cấu trúc câu lệnh. Đã thử trên bảng có hai đơn:

```java
String code = "' or '1'='1";
// Ghép chuỗi: SELECT * FROM orders WHERE code = '' or '1'='1'
stmt.executeQuery("SELECT * FROM orders WHERE code = '" + code + "'");   // → 2 dòng: mọi đơn
// PreparedStatement: giá trị gửi riêng, không bao giờ là SQL
ps = conn.prepareStatement("SELECT * FROM orders WHERE code = ?");
ps.setString(1, code);                                                    // → 0 dòng
```

Kết quả đo: ghép chuỗi trả **2 dòng** (toàn bộ bảng), `PreparedStatement` trả **0 dòng**. Với PreparedStatement, driver gửi câu SQL có chỗ trống và giá trị qua kênh riêng của giao thức (PostgreSQL: thông điệp Parse/Bind tách biệt); giá trị không bao giờ được phân tích như SQL.

Giới hạn: tham số chỉ thay được **giá trị**, không thay được tên bảng, tên cột, từ khoá (`ORDER BY ?` không sắp theo cột được truyền). Phần động đó phải chọn từ danh sách cho phép:

```java
String sortColumn = switch (request.sort()) {          // whitelist, không ghép trực tiếp input
    case "newest" -> "created_at DESC";
    case "total"  -> "total_vnd DESC";
    default       -> "id DESC";
};
String sql = "SELECT id, total_vnd FROM orders WHERE customer_id = ? ORDER BY " + sortColumn;
```

Danh sách `IN` với số phần tử thay đổi: PostgreSQL dùng `WHERE id = ANY(?)` với `conn.createArrayOf("bigint", ids)`, giữ một câu lệnh cố định thay vì sinh `IN (?, ?, ?...)` với số dấu `?` khác nhau mỗi lần.

**Hệ quả thực tế:** mọi giá trị từ bên ngoài đi qua `?`; phần cấu trúc động chỉ chọn từ whitelist.

### 3.3 Autocommit và transaction

Đã kiểm tra trên kết nối mới của cả hai driver: `getAutoCommit()` là `true`, `getTransactionIsolation()` là `2` (`TRANSACTION_READ_COMMITTED`) với PostgreSQL. MySQL InnoDB mặc định `REPEATABLE READ`.

**Autocommit = true** nghĩa là mỗi lệnh là một transaction riêng và được commit ngay. Hai hệ quả:

- **Không nguyên tử**: trừ tồn kho rồi tạo đơn bằng hai lệnh autocommit; lệnh thứ hai lỗi thì lệnh đầu đã commit.
- **Chậm khi ghi nhiều**: mỗi commit chờ WAL được ghi xuống đĩa (`fsync`). Đo 10.000 lệnh `INSERT` trên PostgreSQL: từng lệnh tự commit **7.843 ms**; cùng 10.000 lệnh trong **một transaction** **5.139 ms**. Phần còn lại là chi phí 10.000 chuyến khứ hồi, phần tiếp theo xử lý.

Transaction thủ công:

```java
try (Connection conn = dataSource.getConnection()) {
    conn.setAutoCommit(false);
    try {
        // ... nhiều lệnh
        conn.commit();
    } catch (SQLException | RuntimeException e) {
        conn.rollback();
        throw e;
    }
}
```

Trong Spring, `@Transactional` làm đúng việc này: mượn kết nối, tắt autocommit, commit hoặc rollback, rồi trả kết nối về pool (HikariCP khôi phục autocommit). Lỗi hay gặp: gọi phương thức `@Transactional` từ chính trong cùng class (bỏ qua proxy, không có transaction).

**Transaction bị huỷ trong PostgreSQL.** Đã thử: trong một transaction, lệnh `SELECT 1/0` lỗi `22012 division by zero`; code bắt exception rồi chạy lệnh tiếp theo, và lệnh đó lỗi **`25P02 current transaction is aborted, commands ignored until end of transaction block`**. PostgreSQL đánh dấu cả transaction là hỏng sau lỗi đầu tiên; chỉ `ROLLBACK` (hoặc `ROLLBACK TO SAVEPOINT`) mới thoát. MySQL thì khác: lỗi ở một lệnh thường chỉ huỷ lệnh đó, transaction vẫn tiếp tục. Đó là sự cố "current transaction is aborted": bắt lỗi rồi đi tiếp như không có gì.

**Hệ quả thực tế:** nhóm các lệnh liên quan vào một transaction; trong PostgreSQL, lỗi giữa transaction nghĩa là phải rollback (hoặc dùng savepoint có chủ đích).

### 3.4 Batch

`addBatch()` gom nhiều lần thực thi một `PreparedStatement`, `executeBatch()` gửi chúng đi. Đo 10.000 dòng, batch 1.000 dòng, một transaction:

| Cách | PostgreSQL 17 | MySQL 8.4 |
|---|---|---|
| Từng lệnh, autocommit | 7.843 ms | |
| Từng lệnh, một transaction | 5.139 ms | |
| `addBatch` mặc định | **98 ms** | 3.848 ms |
| `addBatch` + tham số URL gộp lệnh | 94 ms (`reWriteBatchedInserts=true`) | **103 ms** (`rewriteBatchedStatements=true`) |
| `COPY` (CopyManager) | **18 ms** | |

Ba điều rút ra:

- **pgjdbc mặc định đã gửi batch hiệu quả** (pipeline nhiều lệnh trong một lần gửi): 98 ms, nhanh gấp 80 lần từng lệnh autocommit. `reWriteBatchedInserts=true` gộp thành `INSERT ... VALUES (...), (...)` nhiều dòng, nhanh hơn chút nữa, rõ hơn khi bảng có nhiều index hoặc mạng có độ trễ.
- **mysql-connector-j mặc định gửi từng lệnh một** dù dùng `addBatch`: 3.848 ms, gần như không cải thiện. Phải bật `rewriteBatchedStatements=true` để driver viết lại thành `INSERT` nhiều dòng: 103 ms. Đó là sự cố "batch trên MySQL không nhanh hơn".
- **`COPY` nhanh nhất** cho nạp hàng loạt vào PostgreSQL.

```java
try (PreparedStatement ps = conn.prepareStatement(
        "INSERT INTO supplier_stock (sku, qty, source_ts) VALUES (?, ?, ?)")) {
    int n = 0;
    for (StockRow r : rows) {
        ps.setString(1, r.sku());
        ps.setInt(2, r.qty());
        ps.setObject(3, r.sourceTs());          // OffsetDateTime ↔ timestamptz
        ps.addBatch();
        if (++n % 1000 == 0) ps.executeBatch(); // giới hạn bộ nhớ của batch
    }
    ps.executeBatch();
}
```

Kích thước batch 500–5.000 là vùng hợp lý; batch quá lớn tốn bộ nhớ ở cả hai phía, và một dòng lỗi làm cả batch thất bại (`BatchUpdateException`, `getUpdateCounts()` cho biết vị trí).

**Hệ quả thực tế:** ghi nhiều dòng luôn dùng batch trong một transaction; MySQL bật `rewriteBatchedStatements=true`; nạp rất lớn vào PostgreSQL dùng `COPY`.

### 3.5 Fetch size và đọc khối lượng lớn

Mặc định, pgjdbc **đọc toàn bộ kết quả vào bộ nhớ** trước khi `executeQuery()` trả về; `rs.next()` chỉ duyệt mảng đã có. Với một triệu dòng, toàn bộ nằm trong heap cùng lúc: sự cố "báo cáo hết bộ nhớ".

`setFetchSize(n)` yêu cầu driver lấy từng đợt n dòng bằng con trỏ phía server. Nhưng với pgjdbc, nó **chỉ có tác dụng khi autocommit = false** (con trỏ phải sống trong một transaction). Đo đọc bảng một triệu dòng với `setFetchSize(1000)`:

| Cấu hình | Dòng đầu tiên sau | Heap tăng sau `executeQuery` |
|---|---|---|
| `fetchSize=1000`, autocommit = **true** | 482 ms | **+139 MB** (fetch size bị bỏ qua) |
| `fetchSize=1000`, autocommit = **false** | **2 ms** | **+0 MB** |

Cùng một dòng `setFetchSize(1000)`, khác biệt chỉ ở autocommit. Đây là cái bẫy kinh điển: code "đã đặt fetch size" nhưng vẫn hết bộ nhớ.

MySQL Connector/J có cơ chế riêng: mặc định cũng đọc toàn bộ; muốn đọc dần dùng `useCursorFetch=true` kèm `setFetchSize(n)`, hoặc chế độ streaming với `setFetchSize(Integer.MIN_VALUE)` (khi đó kết nối không chạy được lệnh khác tới khi đọc xong).

Với JPA, `Stream<Order> findAllBy...()` trong Spring Data cần `@Transactional(readOnly = true)` và gợi ý `@QueryHints(@QueryHint(name = HINT_FETCH_SIZE, value = "1000"))`, kèm `entityManager.detach()` hoặc xoá persistence context định kỳ, vì Hibernate giữ mọi entity đã nạp.

**Hệ quả thực tế:** đọc nhiều dòng trên PostgreSQL cần `autocommit=false` **và** `setFetchSize`; đo heap, đừng tin rằng đặt fetch size là đủ.

### 3.6 Timeout

Không có timeout, một truy vấn chậm bất thường (thiếu index, chờ khoá) giữ kết nối vô hạn. Có ba lớp:

- **`Statement.setQueryTimeout(giây)`**: driver hẹn giờ phía client; hết giờ, pgjdbc gửi yêu cầu huỷ (cancel request) qua một kết nối phụ. Đo `setQueryTimeout(1)` với `pg_sleep(5)`: lỗi sau **1.050 ms**, SQLState **`57014`**, thông điệp `canceling statement due to user request`.
- **`statement_timeout` phía PostgreSQL**: server tự huỷ. Đo `SET statement_timeout = '500ms'`: lỗi sau **508 ms**, cùng SQLState `57014`, thông điệp `canceling statement due to statement timeout`. Đặt được cho cả role (`ALTER ROLE report_user SET statement_timeout = '30s'`) hoặc qua tham số URL `options=-c%20statement_timeout=5000`.
- **Timeout mạng**: `connectTimeout` và `socketTimeout` (pgjdbc, tính bằng giây) bảo vệ khi mạng hoặc server treo hẳn; `socketTimeout` phải lớn hơn truy vấn dài nhất hợp lệ, vì nó cắt kết nối chứ không huỷ lệnh.

MySQL có `max_execution_time` (mili giây, chỉ cho `SELECT`) và `setQueryTimeout` qua lệnh `KILL QUERY`.

Bên cạnh đó là `lock_timeout` (PostgreSQL) cho thời gian chờ khoá, hữu ích cho migration (bài [Migration không downtime](database-zero-downtime-migration)), và `idle_in_transaction_session_timeout` để server cắt phiên mở transaction rồi bỏ quên.

**Hệ quả thực tế:** mỗi loại truy vấn có ngân sách thời gian: request web vài giây, báo cáo vài phút; đặt ở database (role hoặc phiên) để bảo vệ cả khi code quên.

### 3.7 SQLException và SQLState

`SQLException.getSQLState()` trả mã 5 ký tự, hai ký tự đầu là **lớp lỗi**:

| SQLState | Ý nghĩa | Xử lý |
|---|---|---|
| `23505` | Vi phạm unique | Lỗi nghiệp vụ (email đã dùng) hoặc dùng upsert |
| `23503` | Vi phạm khoá ngoại | Lỗi dữ liệu đầu vào |
| `23514` | Vi phạm CHECK | Lỗi dữ liệu đầu vào |
| `40001` | Serialization failure | **Thử lại** cả transaction |
| `40P01` | Deadlock (PostgreSQL) | **Thử lại** cả transaction |
| `57014` | Bị huỷ (timeout) | Không thử lại mù quáng; xem vì sao chậm |
| `25P02` | Transaction đã hỏng | Lỗi code: phải rollback sau lỗi trước đó |
| `08xxx` | Lỗi kết nối | Kết nối hỏng; pool loại bỏ; có thể thử lại |

Spring dịch `SQLException` thành cây `DataAccessException` theo SQLState và mã lỗi: `DuplicateKeyException`, `DataIntegrityViolationException`, `CannotAcquireLockException`, `QueryTimeoutException`... nên code xử lý theo loại mà không phụ thuộc database.

Sơ đồ dưới đây theo một lệnh bị `statement_timeout` huỷ và cách lỗi đi ngược lên ứng dụng.

```flow
title: Truy vấn chậm bị statement_timeout huỷ và lỗi đi về ứng dụng
actors: OrderService, HikariCP, pgjdbc, PostgreSQL
OrderService -> HikariCP: getConnection() | Mượn một kết nối từ pool.
OrderService -> pgjdbc: executeQuery("SELECT ... báo cáo nặng")
pgjdbc -> PostgreSQL: Parse / Bind / Execute
PostgreSQL -> PostgreSQL: chạy tới 500 ms thì statement_timeout huỷ lệnh
PostgreSQL --> pgjdbc: ERROR 57014 canceling statement due to statement timeout
pgjdbc --> OrderService: SQLException, SQLState 57014 (Spring đổi thành QueryTimeoutException) | Đã đo 508 ms.
OrderService -> HikariCP: close() trả kết nối, vẫn dùng được cho request sau
note: Không có timeout, kết nối bị giữ tới khi truy vấn xong; vài truy vấn như vậy làm cạn pool
```

**Hệ quả thực tế:** xử lý lỗi theo SQLState: thử lại `40001`/`40P01`, báo lỗi nghiệp vụ cho `23xxx`, điều tra `57014`.

## 4. Sử dụng trong thực tế

Mục này sửa các sự cố ở mục 1.1 bằng code cụ thể.

### 4.1 Tìm đơn hàng an toàn với tham số động

Bối cảnh: API tìm đơn theo nhiều tiêu chí tuỳ chọn và cách sắp xếp, trước đây ghép chuỗi.

```java
public List<OrderRow> search(OrderSearch q) {
    StringBuilder sql = new StringBuilder(
        "SELECT id, code, status, total_vnd, created_at FROM orders WHERE customer_id = :customerId");
    MapSqlParameterSource params = new MapSqlParameterSource("customerId", q.customerId());

    if (q.status() != null) {
        sql.append(" AND status = :status");
        params.addValue("status", q.status());
    }
    if (q.from() != null) {
        sql.append(" AND created_at >= :from");
        params.addValue("from", q.from());               // OffsetDateTime
    }
    sql.append(" ORDER BY ").append(switch (q.sort()) {  // whitelist
        case TOTAL -> "total_vnd DESC, id DESC";
        default    -> "created_at DESC, id DESC";
    });
    sql.append(" LIMIT :limit");
    params.addValue("limit", Math.min(q.limit(), 100));

    return namedJdbc.query(sql.toString(), params, (rs, i) -> new OrderRow(
        rs.getLong("id"), rs.getString("code"), rs.getString("status"),
        rs.getBigDecimal("total_vnd"), rs.getObject("created_at", OffsetDateTime.class)));
}
```

Mọi giá trị qua tham số có tên; chỉ các mảnh SQL cố định trong code được nối. Giới hạn `LIMIT` ở phía server để một request không tải toàn bảng.

### 4.2 Nhập dữ liệu nhanh

Bối cảnh: job nhập 10.000 dòng tồn kho mất 8 giây.

Cấu hình URL:

```properties
# PostgreSQL
spring.datasource.url=jdbc:postgresql://db:5432/shop?reWriteBatchedInserts=true
# MySQL
spring.datasource.url=jdbc:mysql://db:3306/shop?rewriteBatchedStatements=true
```

Code dùng `JdbcTemplate.batchUpdate` trong một transaction:

```java
@Transactional
public void importStock(List<StockRow> rows) {
    jdbc.batchUpdate(
        "INSERT INTO supplier_stock (sku, qty, source_ts) VALUES (?, ?, ?) " +
        "ON CONFLICT (sku) DO UPDATE SET qty = excluded.qty, source_ts = excluded.source_ts",
        rows, 1000,
        (ps, r) -> { ps.setString(1, r.sku()); ps.setInt(2, r.qty()); ps.setObject(3, r.sourceTs()); });
}
```

Từ 7,8 giây xuống khoảng 0,1 giây. Lô lớn hơn (hàng triệu dòng) dùng `COPY` vào bảng tạm rồi upsert, như bài [Upsert và ghi theo lô](database-upsert-batch-writes):

```java
CopyManager copy = conn.unwrap(PGConnection.class).getCopyAPI();
long n = copy.copyIn("COPY price_stage (sku, price_vnd) FROM STDIN WITH (FORMAT csv)", reader);
```

### 4.3 Xuất một triệu dòng ra CSV

Bối cảnh: dịch vụ báo cáo hết bộ nhớ.

```java
public void exportOrders(LocalDate month, Writer out) throws SQLException, IOException {
    try (Connection conn = dataSource.getConnection()) {
        conn.setAutoCommit(false);                       // bắt buộc để pgjdbc dùng con trỏ
        conn.setReadOnly(true);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT id, customer_id, total_vnd, created_at FROM orders " +
                "WHERE created_at >= ? AND created_at < ? ORDER BY id")) {
            ps.setFetchSize(1000);
            ps.setObject(1, month.atStartOfDay().atOffset(ZoneOffset.ofHours(7)));
            ps.setObject(2, month.plusMonths(1).atStartOfDay().atOffset(ZoneOffset.ofHours(7)));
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

Heap gần như không đổi theo số dòng. Lưu ý: transaction mở suốt thời gian xuất; trên primary, nó giữ snapshot cũ và cản `VACUUM`. Chạy job này ở replica, hoặc chia theo khoảng `id` (keyset) thành nhiều truy vấn ngắn. Với Spring, `JdbcTemplate` có `setFetchSize` và phương thức `queryForStream`, nhưng vẫn cần chạy trong `@Transactional`.

### 4.4 Đặt timeout nhiều lớp

Bối cảnh: một truy vấn chậm giữ kết nối hàng phút.

```properties
# Kết nối và mạng (pgjdbc, giây)
spring.datasource.url=jdbc:postgresql://db:5432/shop?connectTimeout=5&socketTimeout=120
# Pool
spring.datasource.hikari.connection-timeout=3000          # chờ mượn kết nối tối đa 3 giây
spring.datasource.hikari.leak-detection-threshold=30000
# Mặc định cho mọi truy vấn qua JPA (mili giây)
spring.jpa.properties.jakarta.persistence.query.timeout=5000
```

```sql
-- Phía database: chặn cả khi code quên
ALTER ROLE shop_api    SET statement_timeout = '5s';
ALTER ROLE shop_report SET statement_timeout = '5min';
ALTER ROLE shop_api    SET idle_in_transaction_session_timeout = '30s';
```

Từng truy vấn đặc biệt có thể ghi đè: `@Transactional(timeout = 2)` trong Spring, hoặc `SET LOCAL statement_timeout = '60s'` trong một transaction cho tác vụ dài có chủ đích.

### 4.5 Xử lý lỗi và thử lại có chọn lọc

Bối cảnh: sự cố "current transaction is aborted" và các lỗi đồng thời.

```java
public <T> T inTransactionWithRetry(Supplier<T> work) {
    for (int attempt = 1; ; attempt++) {
        try {
            return txTemplate.execute(status -> work.get());     // rollback tự động khi lỗi
        } catch (DataAccessException e) {
            String state = sqlState(e);
            boolean retryable = "40001".equals(state) || "40P01".equals(state);
            if (!retryable || attempt == 3) throw e;
            sleep(50L * attempt + ThreadLocalRandom.current().nextLong(50));   // backoff có jitter
        }
    }
}
```

Hai quy tắc: thử lại **cả transaction** (không phải lệnh đơn lẻ, vì transaction đã bị rollback), và chỉ thử lại lỗi tạm thời. Không bao giờ bắt `SQLException` giữa transaction PostgreSQL rồi đi tiếp; nếu thật sự muốn "thử chèn, lỗi thì thôi" trong một transaction lớn, dùng `ON CONFLICT DO NOTHING` hoặc savepoint:

```java
Savepoint sp = conn.setSavepoint();
try {
    insertOptionalAudit(conn);
} catch (SQLException e) {
    conn.rollback(sp);              // transaction chính vẫn dùng được
}
```

### 4.6 Ánh xạ kiểu và kiểm tra cấu hình

Bối cảnh: tránh lỗi kiểu khi đọc ghi.

- `getInt()` trả 0 cho NULL; dùng `getObject(col, Integer.class)` hoặc `wasNull()` (bài [NULL trong SQL](database-null-semantics)).
- Tiền: `getBigDecimal`/`setBigDecimal`, không `getDouble`.
- `timestamptz`: `getObject(col, OffsetDateTime.class)`, không `getTimestamp` (phụ thuộc múi giờ JVM). Chi tiết ở bài [Chọn kiểu dữ liệu](database-data-types).
- UUID: `setObject(i, uuid)` với pgjdbc.

Một test tích hợp nhỏ chạy trên Testcontainers khẳng định cấu hình URL đã có hiệu lực: chèn 10.000 dòng bằng batch phải dưới một ngưỡng thời gian, và kiểm tra `SHOW statement_timeout` với user của ứng dụng trả đúng giá trị mong đợi. Cấu hình bị mất khi ai đó đổi URL sẽ được phát hiện trước khi lên production.

### 4.7 Nhìn thấy những gì driver thực sự gửi

Bối cảnh: đội nghi ngờ batch không có hiệu lực và một màn hình chạy quá nhiều truy vấn, nhưng code đi qua JPA nên không thấy SQL.

- **Phía database**: bật `pg_stat_statements` để xem mỗi câu lệnh chạy bao nhiêu lần, tổng thời gian, số dòng. Một câu `INSERT INTO supplier_stock ...` có `calls` bằng số dòng nhập nghĩa là batch không gộp; một câu `SELECT ... WHERE order_id = $1` có `calls` gấp hàng trăm lần số request là dấu hiệu N+1. Với MySQL, `performance_schema.events_statements_summary_by_digest` cho thông tin tương tự.
- **Phía ứng dụng**: một proxy DataSource như datasource-proxy hoặc P6Spy ghi lại từng lệnh kèm tham số và thời gian, kể cả lệnh do Hibernate sinh ra; bật trong môi trường test để viết test khẳng định "màn hình này chạy tối đa 3 truy vấn". Hibernate có `hibernate.generate_statistics=true` để đếm lệnh và batch.
- **Server-side prepared statement**: pgjdbc chuyển một `PreparedStatement` sang dạng lưu kế hoạch phía server sau 5 lần chạy (`prepareThreshold=5`). Khi đi qua PgBouncer ở chế độ transaction pooling, mỗi transaction có thể rơi vào một kết nối server khác, nên prepared statement đã lưu không còn: lỗi `prepared statement "S_1" does not exist`. Cách xử lý: PgBouncer 1.21+ với `max_prepared_statements`, hoặc đặt `prepareThreshold=0` trong URL để tắt.

Nhìn số lần gọi và thời gian thật trước khi tối ưu; phần lớn vấn đề hiệu năng ở tầng này lộ ra ngay khi đếm được số lệnh.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ mặc định của JDBC hoặc driver.

### 5.1 Ghép chuỗi SQL

- **Triệu chứng:** dữ liệu lộ, truy vấn hỏng khi input có dấu nháy.
- **Nguyên nhân:** input trở thành một phần văn bản SQL (mục 3.2).
- **Cách phát hiện:** tìm `+` hoặc `String.format` ghép biến vào câu SQL; công cụ quét mã tĩnh.
- **Cách sửa:** `PreparedStatement` với `?`; whitelist cho tên cột, hướng sắp xếp.

### 5.2 Fetch size bị bỏ qua

- **Triệu chứng:** `OutOfMemoryError` khi đọc nhiều dòng dù đã đặt fetch size.
- **Nguyên nhân:** pgjdbc chỉ dùng con trỏ khi autocommit = false (mục 3.5).
- **Cách phát hiện:** đo heap; thời gian tới dòng đầu tiên tăng theo số dòng.
- **Cách sửa:** `setAutoCommit(false)` (hoặc `@Transactional`) kèm `setFetchSize`.

### 5.3 Batch MySQL không gộp

- **Triệu chứng:** dùng `addBatch` nhưng tốc độ gần như từng lệnh.
- **Nguyên nhân:** Connector/J mặc định gửi từng lệnh (mục 3.4).
- **Cách phát hiện:** general log của MySQL cho thấy từng `INSERT` một dòng.
- **Cách sửa:** `rewriteBatchedStatements=true` trong URL.

### 5.4 Đi tiếp sau lỗi trong transaction PostgreSQL

- **Triệu chứng:** `25P02 current transaction is aborted` ở mọi lệnh sau.
- **Nguyên nhân:** PostgreSQL đánh dấu cả transaction hỏng sau lỗi đầu tiên (mục 3.3).
- **Cách phát hiện:** log có một lỗi khác ngay trước chuỗi `25P02`.
- **Cách sửa:** rollback; dùng savepoint hoặc `ON CONFLICT` khi lỗi là dự kiến.

### 5.5 Không có timeout

- **Triệu chứng:** pool cạn, request chờ `connectionTimeout`, dù database không quá tải CPU.
- **Nguyên nhân:** vài truy vấn chậm hoặc chờ khoá giữ kết nối vô hạn.
- **Cách phát hiện:** `pg_stat_activity` có truy vấn chạy lâu; metric pool `active` chạm `max`.
- **Cách sửa:** `statement_timeout` theo role, `setQueryTimeout`, `socketTimeout`.

:::pitfall Rò rỉ kết nối không báo lỗi ngay
Quên đóng kết nối ở nhánh exception không gây lỗi tại chỗ; pool chỉ cạn sau vài giờ, và lỗi xuất hiện ở một request hoàn toàn khác. Luôn dùng try-with-resources hoặc JdbcTemplate, và bật `leakDetectionThreshold` của HikariCP ở môi trường test để thấy stack trace nơi mượn mà không trả.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các lựa chọn ở tầng truy cập dữ liệu.

**Mức trừu tượng:**

| Cách | Ưu | Nhược | Khi nào |
|---|---|---|---|
| JDBC thuần | Kiểm soát hoàn toàn | Dài dòng, dễ quên đóng tài nguyên | Thư viện, công cụ đặc biệt |
| `JdbcTemplate` / `NamedParameterJdbcTemplate` | Tự đóng tài nguyên, dịch lỗi, SQL rõ ràng | Tự viết ánh xạ | Truy vấn đặc thù, batch, báo cáo |
| jOOQ | SQL kiểu an toàn, sinh từ schema | Thêm bước sinh code | Nhiều SQL phức tạp |
| JPA / Hibernate | CRUD entity nhanh, quản lý quan hệ | Ẩn SQL, N+1, khó tối ưu batch lớn | Nghiệp vụ CRUD |

**Ghi nhiều dòng:**

| Cách | 10.000 dòng (PostgreSQL) | Ghi chú |
|---|---|---|
| Từng lệnh, autocommit | 7.843 ms | Không dùng |
| Một transaction | 5.139 ms | Vẫn 10.000 chuyến khứ hồi |
| Batch | 94–98 ms | Mặc định cho ghi nhiều |
| COPY | 18 ms | Nạp hàng loạt |

**Cây quyết định nhanh:**

```text
Viết code truy cập database?
├─ Có giá trị từ bên ngoài?     → luôn PreparedStatement; cấu trúc động chỉ từ whitelist
├─ Nhiều lệnh phải cùng thành công? → một transaction (autocommit=false / @Transactional)
├─ Ghi nhiều dòng?               → batch 500–5.000 trong một transaction; MySQL bật rewriteBatchedStatements;
│                                  rất lớn → COPY
├─ Đọc nhiều dòng?               → autocommit=false + setFetchSize (PostgreSQL); chạy ở replica
├─ Truy vấn có thể chậm?        → statement_timeout theo role + setQueryTimeout / timeout của Spring
└─ Bắt lỗi?                      → theo SQLState: thử lại 40001/40P01 cả transaction; 23xxx là lỗi dữ liệu;
                                   PostgreSQL sau lỗi phải rollback
```

## 7. Góc phỏng vấn

Câu hỏi JDBC thường kiểm tra hiểu biết thực tế: chống SQL injection, transaction, hiệu năng ghi và đọc lớn.

:::interview "Vì sao PreparedStatement chống được SQL injection? Nó có giới hạn gì?"
**Cấu trúc câu trả lời:**

1. Ghép chuỗi đưa input vào văn bản SQL, nên `' or '1'='1` thay đổi điều kiện: đo được trả 2 dòng thay vì 0.
2. PreparedStatement gửi câu SQL có chỗ trống và giá trị qua kênh riêng của giao thức; giá trị không bao giờ được phân tích như SQL.
3. Giới hạn: chỉ tham số hoá giá trị, không phải tên bảng, tên cột, `ORDER BY`, từ khoá: những phần đó phải chọn từ whitelist.
4. Thêm: danh sách `IN` dùng `= ANY(?)` với mảng (PostgreSQL); server có thể dùng lại kế hoạch thực thi.

**Điểm cộng:** nhắc ORM vẫn có thể bị injection khi ghép chuỗi JPQL hoặc native query.

**Câu trả lời bị trừ điểm:** "PreparedStatement escape dấu nháy" (cơ chế là tách dữ liệu khỏi lệnh, không phải escape).
:::

:::interview "Cần chèn 1 triệu dòng và xuất 1 triệu dòng bằng JDBC. Bạn làm thế nào cho nhanh và không hết bộ nhớ?"
**Trả lời:** Chèn: tắt autocommit, dùng `addBatch`/`executeBatch` mỗi 1.000 dòng, commit theo lô vừa phải; MySQL phải bật `rewriteBatchedStatements=true` (đo 3.848 ms xuống 103 ms cho 10.000 dòng), PostgreSQL có thể bật `reWriteBatchedInserts`, và nhanh nhất là `COPY`. Xuất: mặc định driver đọc toàn bộ kết quả vào heap; với pgjdbc phải `setAutoCommit(false)` **và** `setFetchSize(1000)` để dùng con trỏ: đo được heap +0 MB thay vì +139 MB. Ghi ra stream ngay từng dòng, chạy ở replica vì transaction dài giữ snapshot. Đặt timeout phù hợp cho job.

**Câu trả lời bị trừ điểm:** "dùng `findAll()` của JPA rồi lặp".
:::

## Key takeaways

- Mọi ORM chạy trên JDBC; mặc định của driver (autocommit, đọc hết kết quả, không timeout) chỉ hợp truy vấn nhỏ.
- PreparedStatement tách dữ liệu khỏi lệnh: input `' or '1'='1` trả 0 dòng thay vì cả bảng; cấu trúc động dùng whitelist.
- Batch trong một transaction: 10.000 dòng từ 7,8 giây còn 98 ms; MySQL phải bật rewriteBatchedStatements, COPY nhanh nhất.
- pgjdbc chỉ đọc theo đợt khi autocommit = false và có fetch size: heap +0 MB thay vì +139 MB cho triệu dòng.
- Đặt timeout nhiều lớp (statement_timeout theo role, setQueryTimeout, socketTimeout); hết giờ trả SQLState 57014.
- Xử lý lỗi theo SQLState; sau lỗi trong transaction PostgreSQL phải rollback, nếu không mọi lệnh sau báo 25P02.
