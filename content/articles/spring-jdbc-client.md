---
id: art-spring-jdbc-client
slug: spring-jdbc-client
title: "SQL thuần trong Spring: JdbcTemplate, JdbcClient, ánh xạ kết quả và xử lý lỗi"
summary: "Khi nào viết SQL thuần thay vì JPA; JdbcTemplate và JdbcClient mượn connection, ánh xạ record, dịch SQLException ra sao; trừ tồn kho không bán vượt, batch insert và đọc dữ liệu lớn."
topic: spring
subtopic: "JDBC"
level: basic
readTimeMin: 31
tags: [jdbc, jdbctemplate, jdbcclient, sql, dataaccessexception, batch]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-53, q-spring-54]
relatedArticles: [spring-data-jpa-basics, spring-transactional]
---

Không phải truy vấn nào cũng nên đi qua JPA. Báo cáo doanh thu gộp nhiều bảng, câu lệnh trừ tồn kho có điều kiện, nhập 100.000 dòng từ file: với những việc này, viết thẳng SQL vừa nhanh hơn vừa dễ đọc hơn. Spring có sẵn `JdbcTemplate` và từ Spring Framework 6.1 có thêm `JdbcClient` với API gọn hơn, lo giúp bạn phần việc nhàm chán và dễ sai của JDBC: mượn và trả connection, đóng tài nguyên, đổi `SQLException` thành exception có nghĩa. Bài này giải thích chúng làm gì bên dưới và cách dùng an toàn trong service Spring Boot.

## 1. Tổng quan: JdbcTemplate và JdbcClient là gì và tại sao cần

Mục này trả lời: JDBC thuần khó ở đâu, Spring giúp được gì, và khi nào nên chọn SQL thuần thay vì JPA.

### 1.1 Vấn đề cần giải quyết

Ba tình huống trong module kho và báo cáo của **ShopNow**:

- **Báo cáo "top sản phẩm bán chạy theo danh mục trong 7 ngày"** gộp bảng `orders`, `order_lines`, `products`, `categories`, có `GROUP BY` và hàm cửa sổ. Viết bằng JPQL rất gượng, còn tải hàng nghìn entity lên rồi tính trong Java thì chậm và tốn bộ nhớ.
- **Trừ tồn kho khi đặt hàng.** Code cũ đọc entity, kiểm tra `stockQty >= quantity`, rồi gán giá trị mới. Hai request đồng thời cùng đọc thấy còn 1 sản phẩm, cùng trừ, kết quả là bán vượt.
- **Một bạn viết JDBC thuần** để nhập file giá: tự mở `Connection`, `PreparedStatement`, `ResultSet`. Ở nhánh lỗi, connection không được đóng; sau vài lần nhập file lỗi, pool HikariCP cạn và toàn bộ API của ShopNow treo.

Hai vấn đề đầu cần SQL viết tay. Vấn đề thứ ba cho thấy JDBC thuần có quá nhiều chỗ để quên dọn dẹp.

### 1.2 JdbcTemplate và JdbcClient là gì

**JDBC** (Java Database Connectivity) là API chuẩn của Java để nói chuyện với database bằng SQL: mở connection, gửi câu lệnh, đọc kết quả. Nó mạnh nhưng dài dòng: mỗi truy vấn cần khoảng 15 dòng code cho mở, gán tham số, đọc, đóng, và bắt `SQLException`.

**`JdbcTemplate`** (có từ Spring 1.0) là class của Spring **bọc JDBC**: bạn chỉ đưa câu SQL, tham số và cách đổi một dòng kết quả thành object; mọi phần còn lại do nó lo. **`JdbcClient`** (từ Spring Framework 6.1, Spring Boot 3.2) là API mới, kiểu "chuỗi lời gọi" (fluent), dùng `JdbcTemplate` bên dưới, gọn hơn và hỗ trợ tham số có tên lẫn tham số theo vị trí.

**Một hình ảnh để dễ nhớ.** JDBC thuần giống tự đi thuê xe tải để chở hàng: tự tìm xe, tự lái, tự đổ xăng, tự trả xe đúng hạn, quên trả là bị phạt. `JdbcTemplate`/`JdbcClient` giống gọi dịch vụ giao hàng: bạn chỉ nói "chở cái này tới đây"; dịch vụ lo xe, tài xế và trả xe, kể cả khi chuyến đi gặp sự cố.

Phép so sánh đúng ở chỗ phần "thuê và trả" được lo hộ trọn vẹn. Nó thiếu một điểm: bạn vẫn là người viết "hàng gì, chở đi đâu", tức là vẫn viết SQL. Spring không viết SQL thay bạn như JPA.

**Vị trí trong hệ thống.**

```text
 Service ──▶ JdbcClient / JdbcTemplate ──▶ DataSource (HikariCP) ──▶ JDBC driver ──▶ PostgreSQL
               │  mượn/trả connection          │ pool connection
               │  gán tham số, đọc kết quả     │
               │  SQLException → DataAccessException
               └─ dùng chung connection của transaction hiện tại (@Transactional)
```

Nó đứng **ngang hàng** với JPA/Hibernate, không thay thế: cả hai dùng chung `DataSource` và có thể chạy trong cùng một transaction.

### 1.3 Dùng để làm gì

- **Truy vấn báo cáo, thống kê:** `GROUP BY`, hàm cửa sổ, CTE; đọc thẳng vào record DTO.
- **Câu lệnh cập nhật có điều kiện, nguyên tử:** trừ tồn kho chỉ khi còn đủ, đổi trạng thái chỉ khi trạng thái hiện tại đúng.
- **Ghi số lượng lớn:** batch insert từ file, sao chép dữ liệu giữa bảng.
- **Tính năng riêng của database:** `INSERT ... ON CONFLICT`, `RETURNING`, `FOR UPDATE SKIP LOCKED`.
- **Service nhỏ không cần ORM:** một vài bảng đơn giản, không có quan hệ phức tạp.

### 1.4 Vì sao chọn JdbcClient/JdbcTemplate (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| JDBC thuần | Không phụ thuộc gì | Dài dòng, dễ rò connection, `SQLException` khó dùng | Hầu như không bao giờ trong ứng dụng Spring |
| **`JdbcTemplate` / `JdbcClient`** | SQL rõ ràng, nhanh, không có "phép màu", tự dọn tài nguyên, dịch lỗi | Tự viết SQL và ánh xạ; không có dirty checking, lazy loading | Báo cáo, cập nhật có điều kiện, batch, bảng đơn giản |
| Spring Data JPA | CRUD gần như không cần viết code, quan hệ entity, dirty checking | Khó kiểm soát SQL sinh ra, N+1, chi phí persistence context | Mô hình domain có quan hệ, nghiệp vụ thao tác trên entity |
| jOOQ, MyBatis | SQL có kiểm tra kiểu (jOOQ), ánh xạ cấu hình (MyBatis) | Thêm thư viện, công cụ sinh code | Dự án nặng SQL, đội muốn kiểm tra kiểu cho truy vấn |

**Khi nào không nên dùng SQL thuần:**

- **Nghiệp vụ thao tác trên đồ thị object** (đơn hàng có dòng, có địa chỉ, có thanh toán) với nhiều thay đổi nhỏ: JPA với dirty checking và cascade đỡ hơn rất nhiều code.
- **Truy vấn động có nhiều tiêu chí tuỳ chọn** mà bạn định ghép chuỗi SQL: dễ sai và dễ bị SQL injection. Dùng Specification của JPA, jOOQ, hoặc ghép có kiểm soát với tham số.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) (bean, tiêm phụ thuộc). Bài [Spring Data JPA cơ bản](spring-data-jpa-basics) và [@Transactional từ A–Z](spring-transactional) giúp đặt bài này vào bối cảnh, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "bạn viết SQL, Spring lo tài nguyên".
- **Mục 3**: một lời gọi `JdbcClient` đi qua những bước nào, connection được mượn và trả ra sao (trong và ngoài transaction), kết quả được ánh xạ thế nào, `SQLException` được dịch ra sao, batch và đọc dữ liệu lớn.
- **Mục 4**: repository sản phẩm bằng `JdbcClient`, trừ tồn kho nguyên tử, báo cáo bán chạy, batch insert, đọc dạng stream, test.
- **Mục 5–6**: các bẫy hay gặp và bảng so sánh với JPA.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được truy vấn SQL an toàn trong Spring, dùng chung transaction với JPA, và chống bán vượt bằng một câu `UPDATE`.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về việc ai làm phần nào.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`DataSource`** | Nơi cấp connection; Spring Boot mặc định dùng pool HikariCP | `HikariDataSource` |
| **Connection pool** | Tập connection mở sẵn, cho mượn và nhận lại | Mặc định 10 connection |
| **`PreparedStatement`** | Câu SQL có chỗ trống cho tham số, database biên dịch một lần | `where sku = ?` |
| **Tham số theo vị trí / có tên** | `?` gán theo thứ tự / `:sku` gán theo tên | `.param("sku", v)` |
| **`RowMapper`** | Hàm đổi một dòng `ResultSet` thành object | `(rs, n) -> new Product(...)` |
| **`DataClassRowMapper`** | `RowMapper` tự ánh xạ cột vào constructor của record/class theo tên | `price_vnd` → `priceVnd` |
| **`DataAccessException`** | Gốc của cây exception không phụ thuộc database của Spring (unchecked) | `DuplicateKeyException` |
| **Exception translation** | Đổi `SQLException` (mã lỗi riêng từng database) sang `DataAccessException` | Vi phạm `UNIQUE` → `DuplicateKeyException` |
| **Batch** | Gửi nhiều câu lệnh trong một lần đi về database | `batchUpdate` |
| **`KeyHolder`** | Nhận khoá do database sinh (auto-increment, identity) | `update(keyHolder, "id")` |

**Mô hình tư duy: phân chia việc.**

```text
            Bạn viết                              Spring làm
 ┌────────────────────────────────┐   ┌──────────────────────────────────────┐
 │ câu SQL và tham số              │   │ mượn connection (hoặc dùng của tx)    │
 │ cách đổi một dòng thành object  │   │ tạo PreparedStatement, gán tham số    │
 │ (hoặc để DataClassRowMapper lo) │   │ chạy, duyệt ResultSet, gọi RowMapper  │
 │ xử lý DataAccessException       │   │ đóng ResultSet, Statement             │
 │ khi có ý nghĩa nghiệp vụ        │   │ trả connection (kể cả khi lỗi)        │
 └────────────────────────────────┘   │ SQLException → DataAccessException    │
                                      └──────────────────────────────────────┘
```

Phần bên phải là chỗ JDBC thuần hay sai nhất, đặc biệt là "kể cả khi lỗi". Phần bên trái là thứ không ai làm thay bạn được: SQL đúng, và quyết định lỗi nào có ý nghĩa nghiệp vụ.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: một lời gọi đi qua những bước nào, connection được mượn ra sao trong và ngoài transaction, ánh xạ kết quả hoạt động thế nào, `SQLException` được dịch ra sao, và batch cùng đọc dữ liệu lớn chạy thế nào.

### 3.1 Một lời gọi `JdbcClient` đi qua những bước nào

`JdbcClient` là lớp vỏ fluent; mọi việc thật do `JdbcTemplate` (hoặc `NamedParameterJdbcTemplate` khi có tham số tên) làm. Sơ đồ dưới đây theo lời gọi đọc danh sách sản phẩm theo SKU của ShopNow, cả nhánh thành công và nhánh lỗi trùng khoá khi ghi.

```flow
title: Một lời gọi JdbcClient và việc Spring làm hộ
actors: ProductRepository, JdbcClient (JdbcTemplate), HikariCP, PostgreSQL
ProductRepository -> JdbcClient (JdbcTemplate): sql(...).param("skus", list).query(Product.class).list() | Bạn chỉ viết SQL, tham số và kiểu kết quả.
JdbcClient (JdbcTemplate) -> JdbcClient (JdbcTemplate): đổi :skus thành ?, ?, ? | Tham số có tên được đổi sang dạng JDBC; list được bung thành nhiều chỗ trống.
JdbcClient (JdbcTemplate) -> HikariCP: DataSourceUtils.getConnection() | Có transaction thì dùng connection của nó; không thì mượn từ pool.
JdbcClient (JdbcTemplate) -> PostgreSQL: PreparedStatement + gán tham số + executeQuery
PostgreSQL --> JdbcClient (JdbcTemplate): ResultSet 2 dòng
JdbcClient (JdbcTemplate) -> JdbcClient (JdbcTemplate): DataClassRowMapper: price_vnd -> priceVnd | Mỗi dòng thành một record Product.
JdbcClient (JdbcTemplate) -> HikariCP: đóng ResultSet, Statement; trả connection | Luôn chạy trong finally, kể cả khi lỗi.
JdbcClient (JdbcTemplate) --> ProductRepository: List<Product>
note: Nhánh lỗi: INSERT trùng sku
PostgreSQL -x JdbcClient (JdbcTemplate): SQLException SQLState 23505 | Mã lỗi riêng của database.
JdbcClient (JdbcTemplate) -x ProductRepository: DuplicateKeyException | Đã dịch sang exception chung của Spring, connection vẫn được trả.
```

Theo sơ đồ, các bước của một lời gọi đọc:

1. **Chuẩn bị SQL:** nếu dùng tham số có tên (`:sku`), Spring phân tích câu SQL, thay mỗi tham số bằng `?` và ghi nhớ thứ tự. Tham số là `Collection` được bung thành `?, ?, ?` tương ứng số phần tử.
2. **Lấy connection** qua `DataSourceUtils.getConnection(dataSource)` (mục 3.2).
3. **Tạo `PreparedStatement`** và gán tham số bằng `setObject` theo kiểu phù hợp. Giá trị **không bao giờ** được ghép vào chuỗi SQL, nên không có SQL injection qua tham số.
4. **Chạy** `executeQuery` (đọc) hoặc `executeUpdate` (ghi).
5. **Duyệt `ResultSet`**, gọi `RowMapper` cho mỗi dòng, gom vào list.
6. **Dọn dẹp** trong `finally`: đóng `ResultSet`, `Statement`, rồi `DataSourceUtils.releaseConnection`.
7. **Nếu có `SQLException`** ở bất kỳ bước nào, dịch sang `DataAccessException` (mục 3.4) rồi ném ra. Exception là unchecked, nên code gọi không bị buộc phải `try/catch`.

Các method kết thúc của `JdbcClient` cho kết quả khác nhau (đã chạy thử trên Spring Boot 3.4.9):

| Method | Kết quả | Khi không có dòng nào |
|---|---|---|
| `.query(X.class).list()` | `List<X>` | List rỗng |
| `.query(X.class).single()` | Một `X` | `EmptyResultDataAccessException`; nhiều hơn một dòng thì `IncorrectResultSizeDataAccessException` |
| `.query(X.class).optional()` | `Optional<X>` | `Optional.empty()` |
| `.query(X.class).stream()` | `Stream<X>` lười, **phải đóng** | Stream rỗng |
| `.update()` | Số dòng bị ảnh hưởng | `0` |

`JdbcTemplate.queryForObject` có cùng hành vi với `single()`: ném `EmptyResultDataAccessException` khi không có dòng. Đây là nguồn lỗi 500 phổ biến khi dùng nó cho truy vấn "có thể không có kết quả".

**Hệ quả thực tế:** chọn method kết thúc theo ý nghĩa nghiệp vụ: "phải có đúng một" thì `single()`, "có thể không có" thì `optional()`; đừng dùng `single()` rồi bắt exception để biểu diễn "không tìm thấy".

### 3.2 Connection được mượn và trả thế nào

Cách lấy connection quyết định hai điều quan trọng: có rò connection không, và có dùng chung transaction không. `JdbcTemplate` không gọi thẳng `dataSource.getConnection()` mà gọi `DataSourceUtils.getConnection(dataSource)`:

1. Hỏi `TransactionSynchronizationManager`: **trên thread hiện tại** đã có connection gắn với `DataSource` này chưa (do một transaction đang chạy đặt vào `ThreadLocal`)?
2. **Có** (đang trong `@Transactional`): dùng lại đúng connection đó. Mọi câu lệnh trong transaction chạy trên cùng connection, cùng commit hoặc rollback.
3. **Không** (ngoài transaction): mượn một connection mới từ HikariCP, ở chế độ auto-commit. Mỗi câu lệnh tự commit ngay.
4. Khi xong, `releaseConnection`: nếu connection thuộc transaction thì **không** đóng (transaction còn dùng); nếu mượn riêng thì trả về pool ngay.

Hệ quả của bước 3: ngoài transaction, hai lời gọi `jdbcClient` liên tiếp có thể chạy trên **hai connection khác nhau**, mỗi câu tự commit. Nếu câu thứ hai lỗi, câu thứ nhất đã commit, không có rollback. Đã chạy thử: trong `TransactionTemplate`, một `INSERT` qua `JdbcClient` rồi ném exception thì dòng đó bị rollback (đếm lại được 0 dòng).

**Dùng chung transaction với JPA.** `JpaTransactionManager` (mặc định khi có Spring Data JPA) mở transaction trên một connection JDBC và đăng ký connection đó cho `DataSource`. Vì vậy trong cùng một method `@Transactional`, cả `orderRepository.save(...)` (JPA) lẫn `jdbcClient.sql("update ...")` đều chạy trên một connection và commit cùng nhau. Có một điều cần nhớ: JPA giữ thay đổi trong persistence context và chỉ gửi SQL khi flush. Nếu bạn sửa entity bằng JPA rồi đọc lại bằng `JdbcClient` trong cùng transaction, câu `SELECT` của JDBC có thể **chưa thấy** thay đổi đó; gọi `entityManager.flush()` trước khi đọc. Ngược lại, câu `UPDATE` bằng JDBC không làm mới các entity đã nạp trong persistence context.

**Hệ quả thực tế:** thao tác nào cần "tất cả hoặc không gì" phải nằm trong `@Transactional`; trộn JPA và JDBC trong một transaction được, nhưng nhớ flush trước khi đọc bằng JDBC thứ vừa ghi bằng JPA.

### 3.3 Ánh xạ kết quả sang object

Khi gọi `.query(Product.class)`, `JdbcClient` chọn `RowMapper` theo kiểu đích:

1. **Kiểu đơn giản** (`String`, `Long`, `Integer`, `BigDecimal`, `LocalDate`...): dùng `SingleColumnRowMapper`, đọc cột đầu tiên. Truy vấn trả nhiều cột thì lỗi.
2. **Record hoặc class có constructor nhận tham số**: dùng `DataClassRowMapper`. Nó đọc tên tham số của constructor, với mỗi tham số tìm cột cùng tên, **không phân biệt hoa thường và bỏ qua dấu gạch dưới**: `price_vnd` khớp `priceVnd`. Rồi gọi constructor.
3. **Class có constructor rỗng và setter**: dùng cách ánh xạ theo thuộc tính (property), tương tự `BeanPropertyRowMapper`.

Đã chạy thử: record `Product(long id, String sku, String name, long priceVnd, int stockQty)` ánh xạ đúng từ các cột `id, sku, name, price_vnd, stock_qty` mà không cần viết `RowMapper`.

Ba lưu ý:

- **Tên tham số của record phải đọc được lúc chạy.** Với record thì luôn đọc được (thông tin thành phần record nằm trong file `.class`); với class thường cần cờ `-parameters` của compiler.
- **Cột `NULL` vào kiểu nguyên thuỷ** (`int stockQty` mà cột là `NULL`): ánh xạ theo kiểu dữ liệu sẽ cho giá trị mặc định hoặc lỗi tuỳ mapper; dùng wrapper (`Integer`) cho cột cho phép `NULL`.
- **Ánh xạ tự động dùng reflection**, nhanh đủ cho hầu hết trường hợp. Với truy vấn trả hàng triệu dòng trên đường nóng, `RowMapper` viết tay (`rs.getLong("id")`) nhanh hơn và rõ ràng hơn khi đổi tên cột.

**Hệ quả thực tế:** đặt tên cột trong SQL (dùng `AS` khi cần) khớp với tên thành phần record, và dùng record làm kiểu kết quả: bạn có DTO bất biến mà không phải viết code ánh xạ.

### 3.4 `SQLException` được dịch thế nào

JDBC báo mọi lỗi bằng một loại `SQLException` (checked), kèm **SQLState** (mã chuẩn 5 ký tự) và **error code** (mã riêng của từng database). Bắt đúng lỗi "trùng khoá" bằng JDBC thuần nghĩa là phải so mã lỗi của PostgreSQL, MySQL, Oracle khác nhau.

Spring dịch theo các bước:

1. Bắt `SQLException` từ driver.
2. Gọi `SQLExceptionTranslator` của `JdbcTemplate`. Mặc định (Spring 6) dùng `SQLErrorCodeSQLExceptionTranslator` khi có file mã lỗi `sql-error-codes.xml` cho database đó, và dùng cách dịch theo loại exception con của JDBC 4 (`SQLIntegrityConstraintViolationException`...) cùng SQLState khi không có.
3. Ra một exception trong cây `DataAccessException` (unchecked), giữ `SQLException` gốc làm `cause`.

Một số exception hay gặp:

| Exception | Khi nào | Nên xử lý thế nào |
|---|---|---|
| `DuplicateKeyException` | Vi phạm `UNIQUE`/khoá chính | Lỗi nghiệp vụ (409 "SKU đã tồn tại") |
| `DataIntegrityViolationException` | Vi phạm `NOT NULL`, khoá ngoại, `CHECK` | Thường là lỗi dữ liệu đầu vào hoặc bug |
| `EmptyResultDataAccessException` | `single()`/`queryForObject` không có dòng | Dùng `optional()` thay vì bắt |
| `CannotAcquireLockException`, `DeadlockLoserDataAccessException` | Hết thời gian chờ khoá, deadlock | Có thể thử lại cả transaction |
| `BadSqlGrammarException` | SQL sai cú pháp, sai tên cột | Bug, phải sửa code |
| `QueryTimeoutException` | Quá thời gian truy vấn | Có thể thử lại hoặc báo lỗi tạm thời |

Đã chạy thử trên H2: chèn SKU trùng ném `DuplicateKeyException` với `cause` là `JdbcSQLIntegrityConstraintViolationException` của H2. Trên PostgreSQL, cùng code nhận `DuplicateKeyException` với cause là `PSQLException` (SQLState `23505`).

**Hệ quả thực tế:** code của bạn bắt `DuplicateKeyException`, không phụ thuộc database. Cây exception này cũng chính là thứ Spring Data JPA dùng, nên lỗi từ JPA và JDBC được xử lý chung một chỗ.

### 3.5 Batch và đọc dữ liệu lớn

**Batch.** `jdbcTemplate.batchUpdate(sql, listOfArgs)` gộp nhiều bộ tham số cho cùng một câu lệnh:

1. Tạo **một** `PreparedStatement`.
2. Với mỗi bộ tham số: gán tham số, gọi `addBatch()`.
3. Gọi `executeBatch()`: driver gửi cả lô trong ít lần đi về database.
4. Trả về mảng số dòng ảnh hưởng của từng câu (đã chạy thử: `[1, 1]` cho 2 dòng).

Mức gộp thật sự phụ thuộc driver. Với PostgreSQL JDBC, bật `reWriteBatchedInserts=true` trên URL kết nối để driver viết lại thành `INSERT ... VALUES (...), (...), ...` nhiều dòng, nhanh hơn đáng kể so với gửi từng câu trong lô. Với MySQL, thuộc tính tương ứng là `rewriteBatchedStatements=true`. Một số driver trả `-2` (`Statement.SUCCESS_NO_INFO`) thay vì số dòng khi đã gộp lô; đừng dựa vào giá trị chính xác của mảng kết quả.

**Đọc dữ liệu lớn.** `list()` gom mọi dòng vào bộ nhớ. Với hàng triệu dòng, dùng `.stream()` (hoặc `JdbcTemplate.queryForStream`), nhận `Stream` lười, mỗi dòng được ánh xạ khi stream cần tới:

1. Stream giữ `ResultSet` và connection mở cho tới khi được **đóng**, nên luôn đặt trong try-with-resources.
2. Driver vẫn có thể tải **toàn bộ** kết quả vào bộ nhớ trước khi trả dòng đầu tiên. PostgreSQL JDBC chỉ đọc theo từng đợt (dùng cursor phía server) khi **có** `fetchSize` > 0 **và** connection không ở chế độ auto-commit, tức là phải nằm trong transaction.
3. Đặt `fetchSize` bằng `JdbcClient.create(jdbcTemplate)` với một `JdbcTemplate` đã `setFetchSize(1_000)`, hoặc qua thuộc tính `spring.jdbc.template.fetch-size`.

**Hệ quả thực tế:** ghi số lượng lớn dùng batch kèm tham số driver phù hợp; đọc số lượng lớn dùng stream trong transaction có `fetchSize`, nếu không, "stream" chỉ là list trá hình.

## 4. Sử dụng trong thực tế

Mục này giải ba tình huống của ShopNow ở mục 1.1 và thêm các cách dùng hay gặp. Code dùng Java 21, Spring Boot 3.4 với `spring-boot-starter-jdbc` (hoặc starter JPA, đã kéo theo JDBC), PostgreSQL; các hành vi đã chạy thử trên H2.

Spring Boot 3.2+ tự tạo bean `JdbcClient` và `JdbcTemplate` khi có `DataSource`, nên chỉ cần tiêm vào.

### 4.1 Repository sản phẩm bằng JdbcClient

Bối cảnh: module kho chỉ cần vài thao tác trên bảng `products`, không cần entity và persistence context.

```java
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

public record Product(long id, String sku, String name, long priceVnd, int stockQty) {}

@Repository
public class ProductJdbcRepository {
    private final JdbcClient jdbc;

    public ProductJdbcRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Product> findBySku(String sku) {
        return jdbc.sql("""
                select id, sku, name, price_vnd, stock_qty
                from products where sku = :sku
                """)
            .param("sku", sku)
            .query(Product.class)          // DataClassRowMapper: price_vnd -> priceVnd
            .optional();                   // không có thì Optional.empty, không ném exception
    }

    public List<Product> findBySkus(List<String> skus) {
        if (skus.isEmpty()) return List.of();          // IN () rỗng là SQL sai cú pháp
        return jdbc.sql("select id, sku, name, price_vnd, stock_qty from products where sku in (:skus)")
            .param("skus", skus)                       // list được bung thành ?, ?, ?
            .query(Product.class)
            .list();
    }

    public long insert(String sku, String name, long priceVnd, int stockQty) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("insert into products(sku, name, price_vnd, stock_qty) values (:sku, :name, :price, :qty)")
            .param("sku", sku).param("name", name).param("price", priceVnd).param("qty", stockQty)
            .update(keys, "id");                       // lấy id do database sinh
        return keys.getKey().longValue();
    }
}
```

Các quyết định:

- **Text block (`"""`)** giữ SQL nhiều dòng dễ đọc, không cần nối chuỗi.
- **`optional()`** cho "có thể không có"; caller quyết định trả 404 hay tạo mới.
- **Kiểm tra list rỗng** trước `IN (:skus)`: list rỗng sinh ra `IN ()`, sai cú pháp với hầu hết database.
- **`update(keys, "id")`**: chỉ rõ cột khoá cần lấy về; trên PostgreSQL, không chỉ rõ thì driver có thể trả mọi cột của dòng vừa chèn vào `KeyHolder`, và `getKey()` báo lỗi vì có nhiều giá trị.

Khi chèn SKU trùng, `insert` ném `DuplicateKeyException`. Service đổi nó thành lỗi nghiệp vụ:

```java
public long createProduct(CreateProductRequest req) {
    try {
        return repository.insert(req.sku(), req.name(), req.priceVnd(), req.stockQty());
    } catch (DuplicateKeyException e) {
        throw new SkuAlreadyExistsException(req.sku());     // advice trả 409
    }
}
```

Không kiểm tra "SKU đã tồn tại chưa" bằng một câu `SELECT` trước khi `INSERT`: hai request đồng thời đều thấy "chưa có" và cùng chèn. Ràng buộc `UNIQUE` của database cộng với bắt `DuplicateKeyException` là cách đúng duy nhất.

### 4.2 Trừ tồn kho nguyên tử, không bán vượt

Bối cảnh: lỗi thứ hai. Code cũ "đọc, kiểm tra trong Java, ghi" có khoảng hở giữa đọc và ghi, nơi request khác chen vào.

**Phiên bản sai** (rút gọn):

```java
Product p = repository.findBySku(sku).orElseThrow();
if (p.stockQty() < quantity) throw new OutOfStockException(sku);
jdbc.sql("update products set stock_qty = :q where sku = :sku")        // SAI: ghi giá trị đã tính sẵn
    .param("q", p.stockQty() - quantity).param("sku", sku).update();
```

Hai request cùng đọc `stockQty = 1`, cùng thấy đủ hàng, cùng ghi `0`: bán 2 sản phẩm trong khi chỉ có 1.

**Phiên bản đúng:** đưa điều kiện vào chính câu `UPDATE`, để database kiểm tra và trừ trong **một** thao tác nguyên tử.

```java
public boolean tryDecreaseStock(String sku, int quantity) {
    int updated = jdbc.sql("""
            update products
               set stock_qty = stock_qty - :q
             where sku = :sku and stock_qty >= :q
            """)
        .param("q", quantity)
        .param("sku", sku)
        .update();
    return updated == 1;            // 0 dòng: không đủ hàng (hoặc SKU không tồn tại)
}
```

Cơ chế: database khoá dòng khi thực hiện `UPDATE`; request thứ hai phải chờ request thứ nhất commit, rồi đánh giá lại điều kiện `stock_qty >= :q` trên giá trị **mới**. Với PostgreSQL ở mức `READ COMMITTED` mặc định, câu `UPDATE` thứ hai thấy `stock_qty = 0`, điều kiện sai, cập nhật 0 dòng. Đã chạy thử: với tồn kho 5, trừ 3 lần đầu trả 1 dòng, lần thứ hai trả 0 dòng.

Service dùng kết quả trong transaction đặt hàng:

```java
@Transactional
public OrderId placeOrder(PlaceOrderRequest req) {
    for (var line : req.lines()) {
        if (!inventory.tryDecreaseStock(line.sku(), line.quantity())) {
            throw new OutOfStockException(line.sku());   // rollback mọi dòng đã trừ trước đó
        }
    }
    return orders.create(req);                           // JPA hoặc JDBC, cùng transaction
}
```

Vì cả vòng lặp nằm trong `@Transactional`, các câu `UPDATE` dùng chung một connection (mục 3.2); một dòng thiếu hàng làm rollback mọi dòng đã trừ trước đó.

**Cách kiểm chứng:** test tích hợp (Testcontainers PostgreSQL) với tồn kho 10, chạy 50 thread cùng đặt 1 sản phẩm; khẳng định đúng 10 lần thành công và tồn kho cuối bằng 0, không âm.

**Biến thể:** để tránh nhiều đơn cùng khoá một dòng nóng trong flash sale, cần giải pháp khác (giữ hàng trong bộ nhớ hoặc Redis); xem bài Disruptor trong chủ đề Java và case study flash sale trong chủ đề System Design.

### 4.3 Báo cáo top sản phẩm bán chạy

Bối cảnh: truy vấn báo cáo gộp nhiều bảng, đọc thẳng vào DTO, không cần entity.

```java
public record TopProduct(String categoryName, String sku, String name, long soldQty, long revenueVnd, int rankInCategory) {}

public List<TopProduct> topSellers(Instant from, Instant to, int topN) {
    return jdbc.sql("""
            with sales as (
                select c.name as category_name, p.sku, p.name,
                       sum(l.quantity)                as sold_qty,
                       sum(l.quantity * l.price_vnd)  as revenue_vnd
                from orders o
                join order_lines l on l.order_id = o.id
                join products p    on p.id = l.product_id
                join categories c  on c.id = p.category_id
                where o.status = 'PAID' and o.created_at >= :from and o.created_at < :to
                group by c.name, p.sku, p.name
            )
            select * from (
                select s.*, row_number() over (partition by category_name order by sold_qty desc, sku) as rank_in_category
                from sales s
            ) ranked
            where rank_in_category <= :topN
            order by category_name, rank_in_category
            """)
        .param("from", from)
        .param("to", to)
        .param("topN", topN)
        .query(TopProduct.class)
        .list();
}
```

Tên cột sau `AS` (`category_name`, `sold_qty`, `rank_in_category`) khớp với thành phần record (`categoryName`, `soldQty`, `rankInCategory`), nên `DataClassRowMapper` tự ánh xạ. `order by sold_qty desc, sku` có tie-breaker để thứ hạng ổn định giữa các lần chạy. Khoảng thời gian nửa mở `>= :from and < :to` dùng `Instant`, cùng quy tắc với bài ngày giờ trong chủ đề Java.

Truy vấn này chạy hoàn toàn trong database: chỉ vài chục dòng kết quả đi qua mạng, thay vì hàng nghìn entity. Kiểm tra kế hoạch thực thi bằng `EXPLAIN ANALYZE` và thêm index trên `orders(status, created_at)` nếu cần.

### 4.4 Nhập 100.000 giá sản phẩm bằng batch

Bối cảnh: file giá từ nhà cung cấp có 100.000 dòng. Gọi `update()` từng dòng là 100.000 lần đi về database.

```java
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

public record PriceRow(String sku, long priceVnd) {}

@Transactional
public void importPrices(List<PriceRow> rows) {
    jdbcTemplate.batchUpdate(
        "update products set price_vnd = ? where sku = ?",
        rows,
        1_000,                                       // gửi theo lô 1.000 dòng
        (ps, row) -> {                               // ParameterizedPreparedStatementSetter
            ps.setLong(1, row.priceVnd());
            ps.setString(2, row.sku());
        });
}
```

```yaml
spring:
  datasource:
    url: jdbc:postgresql://db:5432/shopnow?reWriteBatchedInserts=true
```

Phiên bản `batchUpdate(sql, collection, batchSize, setter)` chia danh sách thành các lô 1.000 dòng, mỗi lô một lần `executeBatch`. Toàn bộ nằm trong một transaction: lỗi giữa chừng thì không có giá nào bị cập nhật dở. Với file thật sự lớn (hàng triệu dòng), đọc file theo luồng và commit theo từng phần (Spring Batch, hoặc một transaction cho mỗi 10.000 dòng) để transaction không quá dài.

`reWriteBatchedInserts` chỉ tối ưu `INSERT`; với `UPDATE` như trên, lợi ích chính là giảm số lần đi về nhờ gửi theo lô.

**Cách kiểm chứng:** đo thời gian nhập 100.000 dòng theo hai cách (từng dòng và batch) trên môi trường staging; bật log `org.springframework.jdbc.core.JdbcTemplate=DEBUG` để thấy câu lệnh được gửi theo lô.

### 4.5 Xuất toàn bộ đơn hàng tháng mà không tải hết vào bộ nhớ

Bối cảnh: job cuối tháng xuất 3 triệu đơn hàng ra file CSV cho kế toán.

```java
import java.io.Writer;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

public record OrderExportRow(long id, String customerName, long totalVnd, Instant createdAt) {}

private final JdbcClient streamingJdbc;

public OrderExporter(JdbcTemplate base) {
    JdbcTemplate t = new JdbcTemplate(base.getDataSource());
    t.setFetchSize(1_000);                                  // driver đọc từng đợt 1.000 dòng
    this.streamingJdbc = JdbcClient.create(t);
}

@Transactional(readOnly = true)                            // PostgreSQL cần tắt auto-commit để dùng cursor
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
        rows.forEach(r -> writeCsvLine(out, r));            // mỗi lần chỉ giữ ~1.000 dòng
    }
}
```

Ba điều kiện cùng lúc mới cho bộ nhớ cố định: `stream()` (không `list()`), `fetchSize` > 0, và transaction (connection không auto-commit). Thiếu transaction, PostgreSQL JDBC vẫn tải cả 3 triệu dòng vào bộ nhớ trước khi trả dòng đầu tiên. Try-with-resources đóng `ResultSet` và trả connection; quên đóng là giữ connection cho tới khi transaction kết thúc.

Ghi file theo cách an toàn (file tạm rồi đổi tên) như bài I/O trong chủ đề Java. Job dài giữ một connection trong suốt thời gian chạy; chạy trên replica đọc nếu có, và ngoài giờ cao điểm.

### 4.6 Test repository với database thật

Bối cảnh: SQL viết tay chỉ đúng khi chạy trên database thật; mock `JdbcClient` không chứng minh được gì về câu SQL.

```java
import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@JdbcTest                                                      // chỉ dựng DataSource, JdbcClient, transaction
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(ProductJdbcRepository.class)
class ProductJdbcRepositoryTest {
    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16");

    @Autowired ProductJdbcRepository repo;

    @Test
    void stock_never_goes_negative() {
        repo.insert("AOK-00001", "Áo khoác", 199_000, 5);
        assertThat(repo.tryDecreaseStock("AOK-00001", 3)).isTrue();
        assertThat(repo.tryDecreaseStock("AOK-00001", 3)).isFalse();
        assertThat(repo.findBySku("AOK-00001")).get().extracting(Product::stockQty).isEqualTo(2);
    }

    @Test
    void duplicate_sku_is_translated() {
        repo.insert("AOK-00001", "Áo", 1, 1);
        assertThatThrownBy(() -> repo.insert("AOK-00001", "Áo 2", 1, 1)).isInstanceOf(DuplicateKeyException.class);
    }
}
```

`@JdbcTest` chỉ dựng phần JDBC (nhanh hơn `@SpringBootTest`) và mặc định bọc mỗi test trong transaction rồi rollback, nên các test không ảnh hưởng nhau. `@ServiceConnection` (Spring Boot 3.1+) tự trỏ `DataSource` tới container. Schema được tạo bởi Flyway nếu dự án có, hoặc bằng file `schema.sql` trong `src/test/resources`. Ở đây `tryDecreaseStock` được giả định nằm trong `ProductJdbcRepository` như mục 4.2.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler và thường qua được test đơn giản với H2.

### 5.1 Ghép giá trị vào chuỗi SQL

- **Triệu chứng:** tìm kiếm với từ khoá có dấu nháy (`O'Reilly`) lỗi cú pháp; tệ hơn, một request với `' or '1'='1` trả về toàn bộ bảng.
- **Nguyên nhân:** `"... where name = '" + keyword + "'"`: giá trị trở thành một phần của câu SQL, tức SQL injection.
- **Cách phát hiện:** tìm `sql("..." + ` và `String.format` dùng để dựng SQL; công cụ phân tích tĩnh (SonarQube, SpotBugs với Find Security Bugs) có quy tắc cho lỗi này.
- **Cách sửa:** luôn dùng tham số (`:keyword`, `?`). Tên cột hoặc chiều sắp xếp không truyền được qua tham số: chọn từ một danh sách trắng (`Map.of("price", "price_vnd")`), không bao giờ ghép chuỗi từ request.

### 5.2 `queryForObject`/`single()` cho kết quả có thể vắng

- **Triệu chứng:** API trả 500 với `EmptyResultDataAccessException` khi tra mã không tồn tại.
- **Nguyên nhân:** `single()` và `queryForObject` coi "không có dòng" là lỗi (mục 3.1, đã chạy thử).
- **Cách phát hiện:** log lỗi có `Incorrect result size: expected 1, actual 0`.
- **Cách sửa:** dùng `optional()` cho tra cứu có thể vắng; chỉ dùng `single()` khi "không có" thật sự là bug (ví dụ `select count(*)`).

### 5.3 "Đọc rồi ghi" thay vì cập nhật có điều kiện

- **Triệu chứng:** tồn kho âm, voucher dùng quá số lượt, trạng thái đơn bị ghi đè; chỉ xảy ra khi tải cao.
- **Nguyên nhân:** khoảng hở giữa `SELECT` và `UPDATE` cho request khác chen vào (mục 4.2).
- **Cách phát hiện:** test đồng thời nhiều thread; truy vấn kiểm tra dữ liệu bất thường (`where stock_qty < 0`).
- **Cách sửa:** đưa điều kiện vào `UPDATE ... WHERE` và kiểm tra số dòng; hoặc khoá dòng bằng `SELECT ... FOR UPDATE` trong transaction khi logic phức tạp hơn.

### 5.4 Thao tác nhiều bước ngoài transaction

- **Triệu chứng:** sau một lỗi, dữ liệu ở trạng thái nửa vời: đã trừ tồn kho nhưng không có đơn hàng.
- **Nguyên nhân:** mỗi lời gọi `JdbcClient` ngoài transaction mượn connection riêng và tự commit (mục 3.2).
- **Cách phát hiện:** log `DataSourceTransactionManager`/`JpaTransactionManager` ở mức DEBUG không thấy "Creating new transaction" cho thao tác đó.
- **Cách sửa:** đặt cả chuỗi thao tác trong method `@Transactional` (gọi qua bean để proxy hoạt động).

:::pitfall Test bằng H2 cho SQL viết riêng cho PostgreSQL
H2 có chế độ tương thích nhưng không giống PostgreSQL ở `ON CONFLICT`, `RETURNING`, hàm cửa sổ nâng cao, kiểu `jsonb`, và hành vi khoá. Test xanh trên H2 rồi lỗi cú pháp trên production là chuyện thường gặp. Với repository SQL thuần, test bằng Testcontainers với đúng phiên bản database của production.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh `JdbcTemplate`, `JdbcClient` và JPA để chọn đúng công cụ cho từng việc.

**`JdbcTemplate`, `NamedParameterJdbcTemplate` hay `JdbcClient`:**

| Tiêu chí | `JdbcTemplate` | `NamedParameterJdbcTemplate` | `JdbcClient` (6.1+) |
|---|---|---|---|
| Tham số | `?` theo vị trí | `:name` | Cả hai |
| Ánh xạ record tự động | Truyền `DataClassRowMapper` | Như bên trái | `.query(Record.class)` |
| Kết quả có thể vắng | Tự xử lý exception | Như bên trái | `.optional()` |
| Batch nâng cao, callback cấp thấp | Đầy đủ | Có | Dùng `JdbcTemplate` bên dưới |
| Chọn khi | Batch, callback đặc biệt, code cũ | Code cũ | Mặc định cho code mới |

**SQL thuần hay JPA:**

| Tiêu chí | `JdbcClient` | Spring Data JPA |
|---|---|---|
| Kiểm soát SQL | Hoàn toàn | Gián tiếp (JPQL, SQL sinh ra) |
| CRUD đơn giản | Phải viết SQL | Gần như không cần code |
| Quan hệ, cascade, dirty checking | Không | Có |
| Báo cáo, cập nhật có điều kiện, batch | Tự nhiên | Gượng (native query, `@Modifying`) |
| Chi phí ẩn | Không | Persistence context, N+1 nếu không cẩn thận |

Hai thứ không loại trừ nhau: một service có thể dùng JPA cho mô hình domain và `JdbcClient` cho báo cáo, cập nhật nguyên tử, trong cùng transaction.

**Cây quyết định nhanh:**

```text
Thao tác dữ liệu này là gì?
├─ Tạo/sửa đồ thị entity có quan hệ, nhiều thay đổi nhỏ → Spring Data JPA
├─ Báo cáo gộp nhiều bảng, GROUP BY, hàm cửa sổ          → JdbcClient + record DTO
├─ Cập nhật có điều kiện, chống race condition           → JdbcClient: UPDATE ... WHERE điều kiện
├─ Ghi hàng nghìn dòng                                   → JdbcTemplate.batchUpdate + tham số driver
├─ Đọc hàng triệu dòng                                   → stream() + fetchSize + transaction
└─ Truy vấn động nhiều tiêu chí tuỳ chọn                 → Specification/jOOQ, không ghép chuỗi
```

## 7. Góc phỏng vấn

Câu hỏi về JDBC trong Spring thường kiểm tra bạn có hiểu Spring làm gì hộ, và có biết khi nào không dùng JPA.

:::interview "JdbcTemplate giúp gì so với JDBC thuần? JdbcClient khác gì?"
**Ý chính:**

1. `JdbcTemplate` lo phần lặp lại và dễ sai: mượn connection (dùng lại connection của transaction hiện tại qua `DataSourceUtils`), tạo `PreparedStatement`, gán tham số, duyệt `ResultSet`, đóng tài nguyên và trả connection kể cả khi lỗi.
2. Dịch `SQLException` sang cây `DataAccessException` unchecked, không phụ thuộc database: `DuplicateKeyException`, `DataIntegrityViolationException`...
3. `JdbcClient` (Spring 6.1) là API fluent trên `JdbcTemplate`: tham số tên và vị trí, `.query(Record.class)` tự ánh xạ, `single()`/`optional()`/`list()`/`stream()`.

**Điểm cộng:** nêu `single()`/`queryForObject` ném `EmptyResultDataAccessException` khi không có dòng; JDBC và JPA dùng chung transaction qua `JpaTransactionManager`, nhớ flush trước khi đọc bằng JDBC.

**Câu trả lời bị trừ điểm:** "JdbcTemplate là ORM nhẹ" hoặc không biết connection được trả lại thế nào.
:::

:::interview "Trừ tồn kho thế nào để không bán vượt khi nhiều request đồng thời?"
**Trả lời:** không đọc rồi ghi giá trị tính trong Java. Dùng một câu `UPDATE products SET stock_qty = stock_qty - :q WHERE sku = :sku AND stock_qty >= :q` và kiểm tra số dòng cập nhật: 1 là thành công, 0 là hết hàng. Database khoá dòng khi cập nhật và đánh giá lại điều kiện trên giá trị mới, nên request thứ hai thấy tồn kho đã giảm.

**Điểm cộng:** đặt các lần trừ của một đơn trong một transaction để rollback cùng nhau; nhắc giới hạn khi một SKU quá nóng (tranh chấp khoá dòng) và hướng giải quyết như giữ hàng trong bộ nhớ hoặc Redis.

**Câu trả lời bị trừ điểm:** "thêm `synchronized` vào method" (không có tác dụng khi chạy nhiều instance).
:::

## Key takeaways

- `JdbcTemplate`/`JdbcClient` cho bạn viết SQL, còn Spring lo connection, tài nguyên và dịch `SQLException` sang `DataAccessException`.
- Trong `@Transactional`, mọi lời gọi dùng chung một connection với JPA; ngoài transaction, mỗi câu tự commit trên connection riêng.
- Dùng `optional()` cho kết quả có thể vắng; `single()`/`queryForObject` ném exception khi không có dòng.
- Chống race condition bằng `UPDATE ... WHERE điều kiện` và kiểm tra số dòng, không đọc rồi ghi.
- Ghi nhiều dùng batch; đọc nhiều dùng `stream()` + `fetchSize` + transaction; test SQL bằng database thật.
