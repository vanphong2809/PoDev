---
id: art-database-users-permissions
slug: database-users-permissions
title: "User, role và phân quyền trong PostgreSQL: GRANT, quyền mặc định và RLS"
summary: "Giải phẫu mô hình Role thống nhất trong PostgreSQL, chuỗi phân cấp quyền 4 tầng, bẫy schema PUBLIC từ PG 15, ALTER DEFAULT PRIVILEGES, tách role Flyway vs Spring Boot và Row-Level Security (RLS) cô lập tenant."
topic: database
subtopic: "Security"
level: basic
readTimeMin: 28
tags: [database, security, roles, grant, rls, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-49, q-database-50]
relatedArticles: [database-connections-and-pooling, database-backup-restore, database-zero-downtime-migration]
---

Cho Spring Boot kết nối production bằng user `postgres` (hoặc `root`) rất tiện trong 5 phút đầu, nhưng đó là quả bom nổ chậm cho mọi lỗi về sau: một lỗ hổng SQL injection ở service phụ đủ sức `DROP` sạch bảng thanh toán, một nhà phân tích chạy nhầm câu `UPDATE` trên công cụ BI sửa mất 300 đơn hàng, hay một dòng code quên `WHERE tenant = ?` làm khách hàng chi nhánh Hà Nội nhìn thấy toàn bộ đơn hàng của TP.HCM. Phân quyền đúng nguyên tắc **quyền tối thiểu** (*least privilege*) biến những sự cố thảm hoạ đó thành một dòng lỗi `permission denied` vô hại ngay tại cửa database.

*(Đã rành cú pháp `CREATE ROLE` và `GRANT` cơ bản? Bạn có thể lướt nhanh Mục 1 rồi nhảy sang Mục 2–4 để xem bẫy schema `public` từ PostgreSQL 15, bẫy `ALTER DEFAULT PRIVILEGES`, cách tách role Flyway khỏi Spring Boot và cơ chế Row-Level Security kèm Testcontainers.)*

## 1. Tổng quan: bài toán phân quyền tối thiểu và mô hình Role thống nhất

Mục này đi qua những sự cố bảo mật thực tế hay gặp nhất trong các dự án backend, rồi giải phẫu khái niệm cốt lõi nhất của PostgreSQL: vì sao **User** và **Group** thực chất đều là **Role**.

### 1.1 Vấn đề thực tế trên hệ thống ShopNow

Đợt rà soát bảo mật đầu tiên của hệ thống **ShopNow** phơi bày sáu lỗ hổng điển hình mà rất nhiều team đang mắc:

1. **Mọi microservice dùng chung superuser `postgres`:** Một lỗi ở dịch vụ đánh giá sản phẩm đủ quyền xoá bảng thanh toán và đọc toàn bộ các database khác.
2. **Công cụ BI sửa được dữ liệu thật:** Một chuyên viên dữ liệu chạy nhầm `UPDATE` trong công cụ BI, làm lệch trạng thái 300 đơn hàng.
3. **Bảng mới tạo xong không đọc được:** Sau mỗi lần Flyway tạo bảng mới, dashboard BI báo `permission denied` cho tới khi DBA nhớ chạy `GRANT` bù bằng tay.
4. **Thư viện tự tạo bảng rác trong `public`:** Một dependency của dịch vụ đơn hàng tự tạo bảng tạm vào schema `public` mỗi khi khởi động, gây xung đột migration.
5. **Rò rỉ dữ liệu giữa các đối tác (tenant):** Bảng `orders` dùng chung cho nhiều chi nhánh qua cột `tenant`; một câu `@Query` quên lọc `WHERE tenant = ?` làm đối tác Hà Nội thấy đơn hàng của đối tác TP.HCM.
6. **Một dịch vụ báo cáo chiếm cạn kết nối:** Job báo cáo mở hàng trăm connection khiến các dịch vụ đặt hàng không kết nối được nữa.

### 1.2 Mô hình Role thống nhất: User, Group và Owner

Khác với nhiều hệ thống tách riêng khái niệm "User" và "Group", PostgreSQL gom mọi chủ thể quyền hạn vào **duy nhất một khái niệm là Role** (nằm ở cấp *cluster*, dùng chung cho mọi database trên server):

- **Role đăng nhập (`LOGIN`) = User:** Dùng cho một dịch vụ hoặc một con người cụ thể. Lệnh `CREATE USER app_svc` thực chất chỉ là cách viết tắt của `CREATE ROLE app_svc LOGIN`.
- **Role nhóm (`NOLOGIN`) = Group:** Không thể đăng nhập trực tiếp, dùng để gom sẵn bộ quyền theo chức năng (ví dụ `order_rw` đọc/ghi, `report_ro` chỉ đọc). Khi gán một Login Role làm thành viên (`GRANT order_rw TO order_svc`), thành viên mặc định tự động **kế thừa (`INHERIT`)** mọi quyền của nhóm.
- **Role chủ sở hữu (`Owner` — `NOLOGIN`):** Role tạo ra đối tượng (schema, bảng) mặc định là chủ sở hữu của nó. **Chỉ chủ sở hữu** (hoặc superuser) mới có quyền `ALTER TABLE`, `DROP TABLE`, `CREATE INDEX` — đây là những quyền **không thể cấp bằng `GRANT`**. Vì vậy, tuyệt đối không để role đăng nhập của ứng dụng làm chủ sở hữu bảng!

Kiến trúc phân tách 3 lớp Role chuẩn cho một hệ thống Spring Boot:

```text
  [ Role LOGIN ]        [ Nhóm/Owner NOLOGIN ]   [ Quyền DB ]
  order_svc (Spring)  --INHERIT--> order_rw    -> SELECT/INSERT/UPDATE
  bi_user   (BI)      --INHERIT--> report_ro   -> SELECT (chỉ đọc)
  migrator  (Flyway)  --SET ROLE-> shop_owner  -> OWNER (ALTER/DROP)
```

Từ **PostgreSQL 16+**, bạn còn tách biệt rạch ròi quyền kế thừa tự động và quyền chuyển vai trò: `GRANT shop_owner TO migrator WITH INHERIT FALSE, SET TRUE` — nghĩa là `migrator` đăng nhập vào không tự mang quyền owner ngay, mà phải chủ động gọi `SET ROLE shop_owner` khi chạy migration.

## 2. Giải phẫu chuỗi quyền 4 tầng, bẫy `PUBLIC`, Default Privileges và RLS

Mục này mổ xẻ bốn cơ chế nền tảng mà bất kỳ backend developer nào làm việc với PostgreSQL cũng cần nắm chắc từ gốc để không dính lỗi `permission denied` bí ẩn hay lỗ hổng rò rỉ dữ liệu.

### 2.1 Chuỗi phân cấp quyền 4 tầng (DATABASE → SCHEMA → TABLE/SEQUENCE → ROW)

Trong PostgreSQL, một truy vấn từ ứng dụng muốn chạm được tới dữ liệu phải đi qua **chuỗi 4 cánh cửa liên tiếp** — thiếu bất kỳ mắt xích nào cũng bị chặn ngay:

```text
[1. DATABASE]  -> [2. SCHEMA]   -> [3. TABLE / SEQ]  -> [4. ROW]
 CONNECT           USAGE            SELECT, INSERT,      RLS Policy
 (vào toà nhà)     (lên tầng;       UPDATE, DELETE       (USING &
                   CREATE = xây     (+ USAGE Sequence    WITH CHECK
                   phòng mới)       nếu dùng serial)     theo tenant)
```

Thử nghiệm thực tế trên PostgreSQL 17 với `order_svc` (thành viên của nhóm `order_rw` chỉ được cấp `SELECT, INSERT, UPDATE`, **không** phải owner `shop_owner` và không có `DELETE`):

```text
  order_svc: INSERT INTO orders.orders ...
             -> THÀNH CÔNG
  order_svc: DELETE FROM orders.orders ...
             -> ERROR: permission denied for table orders
  order_svc: DROP TABLE orders.orders
             -> ERROR: must be owner of table orders
```

Ba điểm kỹ thuật hay thiếu khi cấp quyền theo chuỗi:
1. **Thiếu `USAGE` trên Schema:** Dù bạn đã chạy `GRANT SELECT ON orders.orders TO bi_user`, nếu quên `GRANT USAGE ON SCHEMA orders TO report_ro`, PostgreSQL vẫn từ chối với `permission denied for schema orders`.
2. **Thiếu `USAGE` trên `SEQUENCE`:** Với bảng cũ dùng kiểu `SERIAL`, khi `INSERT` PostgreSQL gọi `nextval()` trên sequence đi kèm nên cần thêm `GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA orders TO order_rw`. (Với chuẩn hiện đại `GENERATED ALWAYS AS IDENTITY`, quyền `INSERT` trên bảng đã tự đủ).
3. **Ẩn cột nhạy cảm:** Có thể cấp quyền theo từng cột (`GRANT SELECT (id, status, total_vnd) ON orders.orders TO report_ro`) — khi đó `SELECT *` sẽ báo lỗi, buộc phải liệt kê cột (hoặc sạch hơn là tạo một `VIEW` chỉ gồm các cột công khai rồi `GRANT SELECT` trên view đó).

### 2.2 Bẫy schema `PUBLIC` từ PostgreSQL 15+ và lỗ hổng `search_path`

PostgreSQL có một nhóm ảo đặc biệt tên là **`PUBLIC`** mà **mọi role đều tự động là thành viên**. Theo mặc định, `PUBLIC` có quyền `CONNECT` trên mọi database mới tạo, và **trước PostgreSQL 15**, `PUBLIC` còn có sẵn quyền **`CREATE` trên schema `public`**! Điều đó có nghĩa bất kỳ user bình thường nào cũng có thể tự do tạo bảng rác, hoặc tệ hơn là tạo một function trùng tên trong `public` để đánh lừa cơ chế tìm kiếm `search_path` (`"$user", public`) của role khác.

Từ **PostgreSQL 15 trở đi**, cộng đồng PostgreSQL đã vá mặc định: thu hồi quyền `CREATE` trên schema `public` khỏi `PUBLIC` và giao quyền sở hữu cho `pg_database_owner`. Kiểm chứng trên PostgreSQL 17:

```text
  order_svc: CREATE TABLE public.tmp_cache (id int);
             -> ERROR: permission denied for schema public
  SELECT has_schema_privilege('order_svc', 'public', 'CREATE'); -> f
```

**Cảnh báo sống còn:** Database được **nâng cấp từ PostgreSQL 14 trở xuống** (qua `pg_upgrade` hoặc `pg_dump`/`pg_restore`) vẫn **giữ nguyên quyền `CREATE` cũ trên `public`**! Bạn bắt buộc phải tự chạy:

```sql
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
REVOKE CONNECT ON DATABASE shop FROM PUBLIC;
ALTER ROLE order_svc SET search_path = orders; -- cố định schema, loại bỏ public khỏi đường tìm
```

### 2.3 `ALTER DEFAULT PRIVILEGES` — giải dứt điểm lỗi bảng mới không đọc được

Một hiểu lầm cực kỳ phổ biến: nhiều dev nghĩ câu `GRANT SELECT ON ALL TABLES IN SCHEMA orders TO report_ro;` sẽ áp dụng cho cả các bảng tương lai. Thực tế nó **chỉ cấp quyền cho những bảng đang tồn tại đúng giây phút đó**. Ngày mai Flyway chạy migration tạo bảng `orders.refunds`, `report_ro` hoàn toàn không có quyền đọc!

Để PostgreSQL **tự động** cấp quyền cho mọi đối tượng tạo sau này, bạn phải khai báo **`ALTER DEFAULT PRIVILEGES`** gắn với đúng **role sẽ tạo bảng (`FOR ROLE shop_owner`)**:

```text
  Khai báo: ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner
            IN SCHEMA orders GRANT SELECT ON TABLES TO report_ro;

  [A] Flyway (SET ROLE shop_owner) tạo orders.refunds
      -> Khớp FOR ROLE shop_owner -> bi_user SELECT NGAY ĐƯỢC!

  [B] DBA dùng postgres tạo tay bảng orders.notes2
      -> KHÔNG khớp shop_owner    -> bi_user: permission denied!
```

Đó là lý do vì sao câu `FOR ROLE <owner>` lại quan trọng đến vậy — và mọi migration DDL bắt buộc phải chạy dưới đúng một role chủ sở hữu thống nhất (`shop_owner`). Bạn có thể xem lại danh sách quyền mặc định hiện có bất kỳ lúc nào bằng lệnh `\ddp` trong `psql`.

### 2.4 Giải phẫu Row-Level Security (RLS): tự động gắn điều kiện lọc tenant ở tầng DB

`GRANT` chỉ kiểm soát ở mức bảng (được đọc cả bảng hoặc không). Khi nhiều khách hàng doanh nghiệp/chi nhánh (**tenant**) dùng chung một bảng `orders` có cột `tenant`, **Row-Level Security (RLS)** đóng vai trò lưới an toàn thứ hai ngay trong động cơ truy vấn: PostgreSQL **tự động chèn thêm mệnh đề lọc của policy vào mọi câu lệnh SQL** trên bảng đó.

```sql
ALTER TABLE orders.orders ENABLE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON orders.orders
    USING (tenant = current_setting('app.tenant', true))       -- tự lọc khi SELECT/UPDATE/DELETE
    WITH CHECK (tenant = current_setting('app.tenant', true)); -- chặn INSERT/UPDATE sang tenant khác
```

Hãy theo dõi từng bước một request từ đối tác TP.HCM (`hcm`) chạy qua HikariCP và RLS (kể cả khi code Java vô tình quên `WHERE tenant = 'hcm'`):

```flow
title: Request của đối tác HCM đi qua chuỗi GRANT và Row-Level Security
actors: Partner API, HikariCP, PostgreSQL, Bảng orders
Partner API -> HikariCP: Mượn kết nối (login bằng order_svc, KHÔNG phải owner)
Partner API -> PostgreSQL: BEGIN; SELECT set_config('app.tenant', 'hcm', true) | Cờ true = SET LOCAL, chỉ sống trong transaction này!
Partner API -> PostgreSQL: SELECT * FROM orders.orders WHERE status = 'PAID' | Code Java cố tình quên lọc WHERE tenant!
PostgreSQL -> PostgreSQL: Kiểm tra Cửa 1-3: CONNECT -> USAGE orders -> SELECT bảng | Thông qua nhóm order_rw.
PostgreSQL -> Bảng orders: Tự động gắn thêm policy: AND tenant = 'hcm' | Quét bảng: đơn 901, 903 (hcm) giữ lại; đơn 902 (hn) bị loại!
Bảng orders --> PostgreSQL: Trả đúng 2 dòng: đơn 901, 903
PostgreSQL --> Partner API: Trả 2 dòng; COMMIT -> app.tenant tự động xoá sạch! | Kết nối sạch trả về pool HikariCP.
note: Nếu quên đặt app.tenant -> current_setting(..., true) trả NULL -> 0 dòng (an toàn mặc định!)
```

Ba đặc tính sống còn của RLS đã kiểm chứng trực tiếp trên PostgreSQL 17 (với 3 đơn: 901, 903 của `hcm` và 902 của `hn`):

1. **Mặc định an toàn (Fail-Closed):** Tham số `true` trong `current_setting('app.tenant', true)` báo PostgreSQL trả `NULL` thay vì ném lỗi khi biến chưa được đặt. Phép so sánh `tenant = NULL` cho ra `UNKNOWN`, nên nếu code quên đặt tenant thì `SELECT` trả về **0 dòng** thay vì làm lộ dữ liệu toàn sàn.
2. **Owner và Superuser mặc định BỎ QUA RLS:** Trong thí nghiệm trên PG 17, cả `postgres` (superuser) lẫn `shop_owner` (owner bảng) đều đọc thấy đủ cả 3 dòng bất kể `app.tenant` là gì! Muốn áp dụng RLS cho cả owner phải bật thêm `ALTER TABLE orders.orders FORCE ROW LEVEL SECURITY;` (riêng `SUPERUSER` và role mang cờ `BYPASSRLS` vẫn luôn bỏ qua).
3. **Bắt buộc `SET LOCAL` / `set_config(..., true)` và giữ `WHERE tenant = ?`:** Vì HikariCP tái sử dụng connection giữa hàng nghìn request, dùng `SET app.tenant = 'hcm'` ở mức session sẽ làm request kế tiếp của đối tác Hà Nội đọc trộm dữ liệu của TP.HCM! Luôn đặt biến ở phạm vi transaction (`is_local = true`). Ngoài ra, vẫn nên giữ `WHERE tenant = ?` trong câu query ứng dụng để Query Planner tận dụng tốt Composite Index `(tenant, ...)` — coi RLS là lớp bảo vệ phòng thủ chiều sâu.

## 3. Triển khai thực tế và kiểm thử với PostgreSQL, Flyway và Spring Boot

Mục này cung cấp script phân quyền hoàn chỉnh cho ShopNow, cấu hình tách role Flyway khỏi role runtime của Spring Boot, code Java đặt tenant an toàn kèm bài test Testcontainers kiểm chứng phân quyền + RLS, và đối chiếu nhanh sang MySQL 8.4.

### 3.1 Script phân quyền chuẩn Production và giới hạn tài nguyên theo Role

Lưu script khởi tạo này trong repo hạ tầng (Terraform/Ansible/bootstrap SQL):

```sql
-- 1. Tạo Role Owner & Role nhóm chức năng (tất cả đều NOLOGIN)
CREATE ROLE shop_owner NOLOGIN;
CREATE ROLE order_rw   NOLOGIN;
CREATE ROLE report_ro  NOLOGIN;

-- 2. Khoá PUBLIC, tạo schema thuộc shop_owner và cấp đủ chuỗi quyền
REVOKE ALL ON DATABASE shop FROM PUBLIC;
GRANT CONNECT ON DATABASE shop TO shop_owner, order_rw, report_ro;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;

CREATE SCHEMA IF NOT EXISTS orders AUTHORIZATION shop_owner;
GRANT USAGE ON SCHEMA orders TO order_rw, report_ro;
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA orders TO order_rw;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA orders TO order_rw;
GRANT SELECT ON ALL TABLES IN SCHEMA orders TO report_ro;

-- 3. Quyền mặc định cho mọi bảng/sequence do shop_owner tạo trong tương lai
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT, INSERT, UPDATE ON TABLES TO order_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT USAGE, SELECT ON SEQUENCES TO order_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT ON TABLES TO report_ro;

-- 4. Role đăng nhập riêng từng dịch vụ kèm giới hạn kết nối & timeout
CREATE ROLE order_svc LOGIN PASSWORD '...' IN ROLE order_rw CONNECTION LIMIT 60;
CREATE ROLE bi_user   LOGIN PASSWORD '...' IN ROLE report_ro CONNECTION LIMIT 10;
CREATE ROLE migrator  LOGIN PASSWORD '...';
GRANT shop_owner TO migrator WITH INHERIT FALSE, SET TRUE;

ALTER ROLE order_svc SET search_path = orders;
ALTER ROLE order_svc SET statement_timeout = '5s';
ALTER ROLE order_svc SET idle_in_transaction_session_timeout = '30s';
ALTER ROLE bi_user   SET statement_timeout = '5min';
ALTER ROLE bi_user   SET default_transaction_read_only = on;
```

Bốn lớp bảo vệ hạ tầng đi kèm script trên:
- **Giới hạn kết nối và thuộc tính cấm:** `CONNECTION LIMIT` chặn sự cố một service/BI chiếm sạch kết nối (thử với `CONNECTION LIMIT 2`, kết nối thứ 3 bị từ chối ngay với `too many connections for role`). Không bao giờ cấp `SUPERUSER`, `CREATEROLE`, `CREATEDB`, `BYPASSRLS`, `REPLICATION` cho role ứng dụng; với công cụ giám sát (Prometheus exporter) hãy dùng role có sẵn **`pg_monitor`** (và `pg_read_all_data` từ PG 14+ nếu cần role chỉ đọc toàn DB).
- **Xác thực & truyền tải:** Dùng mã hoá mật khẩu **`scram-sha-256`** (mặc định từ PG 14, bỏ `md5`/`trust`), cấu hình `pg_hba.conf` dùng `hostssl` giới hạn đúng dải IP nguồn cho từng role, kết hợp `sslmode=verify-full` ở JDBC và quản lý mật khẩu bằng Vault / AWS Secrets Manager (tốt nhất là dynamic credentials có hạn dùng).
- **Truy vết & thu hồi khi nhân sự/dịch vụ nghỉ:** Bật `log_connections = on` và extension `pgaudit` để biết chính xác role cá nhân nào chạy lệnh gì. Khi thu hồi một role (vd `contractor`), chặn đăng nhập ngay (`ALTER ROLE contractor NOLOGIN`), ngắt phiên đang mở (`pg_terminate_backend`), rồi chạy trên từng database có đối tượng: `REASSIGN OWNED BY contractor TO shop_owner;` → `DROP OWNED BY contractor;` → `DROP ROLE contractor;`.

### 3.2 Tách Role Flyway khỏi Role Runtime trong Spring Boot và Testcontainers kiểm chứng

Trong `application.yml` của Spring Boot 3.x, tách rạch ròi tài khoản chạy ứng dụng hàng ngày (`order_svc` chỉ có DML) khỏi tài khoản chạy migration (`migrator` tự động `SET ROLE shop_owner` để mọi bảng mới tạo ra đều mang chủ sở hữu `shop_owner` và hưởng trọn `ALTER DEFAULT PRIVILEGES`):

```yaml
spring:
  datasource:
    url: jdbc:postgresql://db:5432/shop?sslmode=verify-full
    username: order_svc               # chỉ SELECT/INSERT/UPDATE, KHÔNG có quyền DDL/DROP
    password: ${DB_APP_PASSWORD}
  flyway:
    user: migrator                    # chạy ở bước CI/CD Job riêng thì càng tốt!
    password: ${DB_MIGRATOR_PASSWORD}
    init-sqls:
      - SET ROLE shop_owner           # đảm bảo bảng tạo ra thuộc shop_owner
    schemas: [orders]
```

Trong Java 21 / Spring, khi gọi các thao tác bảng bật RLS, đặt `app.tenant` bằng `set_config(..., true)` ngay đầu transaction để chắc chắn tự xoá khi kết thúc:

```java
@Service
public class TenantOrderService {

    private final JdbcClient jdbc;

    public TenantOrderService(JdbcClient jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public List<Long> findPaidOrderIds(String tenantId) {
        // Tham số thứ 3 = true (is_local): tự động reset khi transaction COMMIT/ROLLBACK
        jdbc.sql("SELECT set_config('app.tenant', :tenant, true)")
            .param("tenant", tenantId).query().singleValue();
        // Vẫn giữ WHERE tenant = :tenant để Planner dùng index hiệu quả; RLS là lưới bảo vệ
        return jdbc.sql("SELECT id FROM orders.orders WHERE tenant = :tenant AND status = 'PAID'")
            .param("tenant", tenantId).query(Long.class).list();
    }
}
```

Bạn có thể viết một bài **Integration Test với JUnit 5 + Testcontainers** chạy thẳng trên CI để khoá chặt hai yêu cầu bảo mật sống còn: `order_svc` không `DROP` được bảng và RLS không bao giờ làm lộ đơn của `hn` sang `hcm` ngay cả khi câu `SELECT` thiếu `WHERE tenant`:

```java
@Testcontainers
class PostgresPermissionsAndRlsIT {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17-alpine");

    @Test
    void enforcesLeastPrivilegeAndTenantRlsIsolation() throws Exception {
        // Giả sử @BeforeAll đã chạy script khởi tạo role, bảng orders (901:'hcm', 902:'hn') và RLS
        try (var conn = DriverManager.getConnection(pg.getJdbcUrl(), "order_svc", "secret")) {
            conn.setAutoCommit(false);
            // 1. Ứng dụng không phải owner -> DROP TABLE bị chặn ngay tại DB
            assertThatThrownBy(() -> conn.createStatement().execute("DROP TABLE orders.orders"))
                .hasMessageContaining("must be owner of table orders");
            conn.rollback();

            // 2. Chưa đặt app.tenant -> Fail-closed: trả về 0 dòng
            try (var rs = conn.createStatement().executeQuery("SELECT count(*) FROM orders.orders")) {
                rs.next();
                assertThat(rs.getInt(1)).isZero();
            }
            // 3. Đặt SET LOCAL 'hcm' -> dù SELECT thiếu WHERE tenant cũng chỉ thấy đúng đơn 901
            conn.createStatement().execute("SELECT set_config('app.tenant', 'hcm', true)");
            try (var rs = conn.createStatement().executeQuery("SELECT id FROM orders.orders")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getLong(1)).isEqualTo(901L);
                assertThat(rs.next()).isFalse();
            }
            conn.commit();
        }
    }
}
```

*(Đối chiếu nhanh **MySQL 8.4**: MySQL định danh user theo cặp `'tên'@'host'` như `'order_svc'@'10.20.%'`; role sau khi gán **không tự kích hoạt** khi đăng nhập nên phải chạy `SET DEFAULT ROLE 'order_rw' TO 'order_svc'@'10.20.%'` hoặc bật `activate_all_roles_on_login`; `GRANT ... ON shop.*` tự áp cho bảng tạo sau nên không cần `ALTER DEFAULT PRIVILEGES`; và điểm khác biệt lớn nhất là **MySQL không có Row-Level Security**, nên cô lập multi-tenant phải dựa vào view, điều kiện trong code hoặc tách database riêng.)*

## 4. Bẫy thường gặp và sự cố

Năm lỗi dưới đây là nguyên nhân phổ biến nhất khiến hệ thống tưởng đã phân quyền kỹ nhưng vẫn lộ dữ liệu hoặc gãy sau mỗi lần deploy.

### 4.1 Ứng dụng đăng nhập bằng Superuser hoặc Owner của bảng

- **Triệu chứng:** Một lỗ hổng SQL injection đủ sức xoá sạch bảng; RLS đã bật nhưng ứng dụng vẫn đọc thấy toàn bộ dữ liệu của mọi tenant.
- **Nguyên nhân:** `SUPERUSER` bỏ qua mọi kiểm tra quyền; `Owner` có quyền `ALTER`/`DROP` và mặc định bỏ qua chính sách RLS.
- **Cách phát hiện:** Chạy `SELECT current_user;` từ kết nối ứng dụng và truy vấn kiểm tra `tableowner` trong `pg_tables`.
- **Cách sửa:** Tách chủ sở hữu sang role `NOLOGIN` (`shop_owner`), chỉ cấp DML tối thiểu cho `order_svc`, và bật `FORCE ROW LEVEL SECURITY` nếu muốn chặn thêm lớp bảo vệ với owner.

### 4.2 Quên `ALTER DEFAULT PRIVILEGES` hoặc tạo bảng bằng sai role `postgres`

- **Triệu chứng:** Sau mỗi bản deploy có bảng mới, dịch vụ báo cáo BI hoặc microservice khác văng `permission denied for table ...`, dù trước đó đội đã từng chạy `ALTER DEFAULT PRIVILEGES`.
- **Nguyên nhân:** Hoặc quên khai báo quyền mặc định (vì `GRANT ON ALL TABLES` chỉ áp cho bảng đang có), hoặc ai đó chạy migration bằng tay dưới user `postgres` nên không khớp mệnh đề `FOR ROLE shop_owner`.
- **Cách phát hiện:** Gõ `\ddp` kiểm tra quyền mặc định và chạy query tìm bảng sai chủ sở hữu (`SELECT tablename, tableowner FROM pg_tables WHERE schemaname = 'orders' AND tableowner <> 'shop_owner'`).
- **Cách sửa:** Đổi chủ sở hữu bảng bị lệch bằng `ALTER TABLE ... OWNER TO shop_owner;`, cấp bù quyền hiện có, và cấu hình bắt buộc `SET ROLE shop_owner` cho mọi pipeline Flyway.

### 4.3 Thiếu `USAGE` trên Schema hoặc thiếu quyền trên `SEQUENCE`

- **Triệu chứng:** Đã chạy `GRANT SELECT, INSERT ON orders.orders TO order_rw` nhưng ứng dụng vẫn báo `permission denied for schema orders` hoặc lỗi `permission denied for sequence orders_id_seq` lúc `INSERT`.
- **Nguyên nhân:** Bỏ sót một mắt xích trong chuỗi 4 tầng quyền (schema `USAGE` hoặc sequence cho cột `SERIAL`).
- **Cách phát hiện:** Kiểm tra nhanh bằng hàm `SELECT has_schema_privilege('order_svc', 'orders', 'USAGE');` và `has_sequence_privilege(...)`.
- **Cách sửa:** Cấp đủ 4 tầng trong script phân quyền chuẩn và ưu tiên dùng `GENERATED ALWAYS AS IDENTITY` thay cho `SERIAL` ở các bảng mới.

### 4.4 Dùng `SET app.tenant` mức phiên thay vì `SET LOCAL` trên HikariCP

- **Triệu chứng:** Lâu lâu một request của đối tác Hà Nội lại nhìn thấy đơn hàng của đối tác TP.HCM, đặc biệt khi tải cao hoặc có một API quên gọi `SET` trước khi truy vấn.
- **Nguyên nhân:** `SET app.tenant = 'hcm'` (không có `LOCAL`) gắn biến vào suốt vòng đời của connection TCP. Khi connection trả về pool HikariCP, nó mang nguyên giá trị `'hcm'` sang cho request tiếp theo!
- **Cách phát hiện:** Viết test bắn xen kẽ request của hai tenant qua một HikariCP pool cố định `maximumPoolSize = 1`.
- **Cách sửa:** Luôn đặt tenant bằng `SET LOCAL app.tenant = ...` hoặc `SELECT set_config('app.tenant', ?, true)` bên trong `@Transactional` (và chỉ dùng ở chế độ pool transaction/session an toàn, không giữ state ở connection).

### 4.5 Thiếu `CONNECTION LIMIT` và `statement_timeout` theo từng Role

- **Triệu chứng:** Một câu truy vấn báo cáo lỗi hoặc một dịch vụ phụ tăng đột biến số pod chiếm hết `max_connections` của PostgreSQL, khiến dịch vụ đặt hàng cốt lõi chết lây (`remaining connection slots are reserved`).
- **Nguyên nhân:** Chỉ giới hạn pool ở từng pod Java nhưng quên đặt trần ở phía database cho từng role.
- **Cách phát hiện:** Xem `SELECT usename, count(*) FROM pg_stat_activity GROUP BY usename;` khi hệ thống nghẽn.
- **Cách sửa:** Đặt `ALTER ROLE ... CONNECTION LIMIT <n>` và `statement_timeout` riêng cho từng role (`order_svc` 5 giây, `bi_user` 5 phút + trỏ vào Read Replica).

:::pitfall Database nâng cấp từ PostgreSQL ≤ 14 vẫn hở quyền `CREATE` trên schema `public`
Thay đổi bảo mật "thu hồi quyền `CREATE` trên schema `public` khỏi nhóm `PUBLIC`" của PostgreSQL 15 chỉ tự áp dụng cho **database tạo mới hoàn toàn**. Nếu cụm production của bạn được nâng cấp từ PostgreSQL 12/13/14 lên 16/17 bằng `pg_upgrade` hoặc restore từ bản dump cũ, mọi user vẫn có toàn quyền tạo bảng và function trong `public`. Hãy chạy `REVOKE CREATE ON SCHEMA public FROM PUBLIC;` ngay sau khi nâng cấp và kiểm chứng bằng `has_schema_privilege`.
:::

## 5. Trade-off, so sánh và khi nào không dùng

Riêng với bài toán **cô lập dữ liệu nhiều tenant (multi-tenant)**, không phải lúc nào RLS cũng là lựa chọn duy nhất. Bảng dưới so sánh 4 mức cô lập phổ biến:

| Mô hình cô lập Tenant | Mức độ an toàn | Độ phức tạp vận hành | Phù hợp nhất khi |
|---|---|---|---|
| **Cột `tenant` + `WHERE` thuần code** | Thấp (1 dòng code quên là lộ dữ liệu) | Rất đơn giản | Hệ thống nội bộ rủi ro thấp, dữ liệu không nhạy cảm |
| **Cột `tenant` + RLS (khuyến nghị)** | Cao (DB chặn ngay kể cả khi code quên) | Trung bình (phải đặt `SET LOCAL` mỗi transaction) | **Mặc định** cho ứng dụng SaaS hàng trăm tới hàng chục nghìn tenant |
| **Schema riêng mỗi tenant** | Rất cao (tách hẳn bảng vật lý) | Cao (Flyway phải chạy lặp cho từng schema; catalog phình khi > vài trăm tenant) | Vài chục tenant doanh nghiệp, cần backup/xuất dữ liệu riêng theo schema |
| **Database riêng mỗi tenant** | Tuyệt đối | Rất cao (nhiều connection pool, nhiều lịch backup/migration) | Ít tenant cực lớn, có yêu cầu pháp lý/tuân thủ cô lập hoàn toàn (ngân hàng, y tế) |

**Khi nào KHÔNG cần thiết lập mô hình phân quyền cầu kỳ nhiều lớp:**
- Cơ sở dữ liệu chạy cục bộ trên máy cá nhân của developer hoặc container Testcontainers ngắn hạn phục vụ unit test nghiệp vụ không liên quan bảo mật.
- Tuy nhiên, ngay từ **môi trường staging và production**, mức tối thiểu không thể thương lượng là tách hẳn user ứng dụng khỏi superuser và chủ sở hữu bảng (`shop_owner`), khoá quyền `CREATE` trên `public`, và đặt `CONNECTION LIMIT` / `statement_timeout`.

Cây quyết định nhanh khi thiết lập Role và phân quyền cho dịch vụ mới:

```text
Thiết lập truy cập DB cho một dịch vụ hoặc nhóm người dùng mới?
  |-- Cần chạy DDL (tạo/sửa bảng)?
  |     -> Tách role migrator + SET ROLE shop_owner (ở CI/CD)
  |        KHÔNG cấp quyền DDL cho role runtime của ứng dụng!
  |-- Chỉ đọc (BI, phân tích, tra cứu)?
  |     -> Nhóm report_ro + default_transaction_read_only = on
  |        + ưu tiên trỏ thẳng vào Read Replica
  |-- Ứng dụng đọc/ghi bình thường?
  |     -> Role LOGIN riêng + nhóm *_rw + cấp đủ 4 tầng GRANT
  |        + ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner
  +-- Bảng dùng chung nhiều tenant?
        -> Bật RLS (USING + WITH CHECK) + SET LOCAL mỗi tx
           + giữ WHERE tenant = ? dùng index; app KHÔNG là owner!
```

## 6. Checklist khi Review PR phân quyền, Migration và Multi-tenant

Dùng 6 điểm kiểm tra này khi review hạ tầng, Flyway migration hoặc tính năng multi-tenant, kết hợp chạy câu SQL kiểm toán định kỳ trên production:

```sql
-- Kiểm toán nhanh: phát hiện role có cờ nguy hiểm và bảng bị tạo sai chủ sở hữu
SELECT rolname, rolsuper, rolcreaterole, rolcreatedb, rolbypassrls, rolconnlimit
FROM pg_roles
WHERE rolsuper OR rolcreaterole OR rolcreatedb OR rolbypassrls;

SELECT schemaname, tablename, tableowner
FROM pg_tables
WHERE schemaname = 'orders' AND tableowner <> 'shop_owner';
```

- **Ứng dụng có đang dùng superuser hay chủ sở hữu bảng không?** Xác nhận `spring.datasource.username` là role DML riêng, không có `SUPERUSER`/`BYPASSRLS` và không phải `tableowner`.
- **Flyway / Liquibase đã tách tài khoản riêng và có `SET ROLE <owner>` chưa?** Đảm bảo bảng mới tạo ra thuộc đúng chủ sở hữu để tự hưởng `ALTER DEFAULT PRIVILEGES`.
- **Cơ sở dữ liệu đã thu hồi quyền `CREATE` trên schema `public` và `CONNECT` của `PUBLIC` chưa?** Đặc biệt kiểm tra kỹ các cụm nâng cấp từ PostgreSQL ≤ 14.
- **Mọi role dịch vụ và BI đã có `CONNECTION LIMIT`, `statement_timeout`, `search_path` cố định và giới hạn IP `hostssl` trong `pg_hba.conf` chưa?**
- **Với bảng bật RLS, code Java đã dùng `set_config('app.tenant', ?, true)` bên trong `@Transactional` thay vì `SET` mức session chưa?**
- **Đã có integration test xác nhận quyền tối thiểu (`has_table_privilege('bi_user', ..., 'UPDATE') = false`) và cô lập tenant trên CI chưa?**

## 7. Góc phỏng vấn

:::interview "Bạn thiết kế user và phân quyền PostgreSQL cho ứng dụng Spring Boot, công cụ BI và Flyway migration như thế nào?"
Trả lời theo nguyên tắc **quyền tối thiểu** và mô hình 3 tầng Role của PostgreSQL:

1. **Tách Owner ra role `NOLOGIN` riêng (`shop_owner`):** Mọi schema và bảng đều thuộc sở hữu của `shop_owner`. Ứng dụng không bao giờ dùng `postgres` (superuser) hay làm owner, nên kể cả bị SQL injection cũng không thể `ALTER` hay `DROP TABLE` (`must be owner of table`).
2. **Tách tài khoản Migration:** Flyway chạy ở bước CI/CD riêng bằng role `migrator`, cấu hình `init-sqls: SET ROLE shop_owner` (PG 16+ cấp `WITH INHERIT FALSE, SET TRUE`) để mọi bảng mới tạo ra đều mang chủ sở hữu thống nhất là `shop_owner`.
3. **Cấp quyền cho Role nhóm (`NOLOGIN`), gán thành viên cho Role đăng nhập (`LOGIN`):** Tạo nhóm chức năng (`order_rw` chỉ `SELECT/INSERT/UPDATE`, `report_ro` chỉ `SELECT`), cấp đủ chuỗi 4 tầng (`CONNECT` database → `USAGE` schema → quyền bảng & sequence), rồi tạo role `LOGIN` riêng cho từng service/người (`order_svc`, `bi_user`).
4. **Cấp quyền tự động cho bảng tương lai:** Dùng `ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders ...` để bảng Flyway tạo sau tự động có quyền cho `order_rw` và `report_ro`.
5. **Giới hạn và bảo vệ hạ tầng:** Đặt `CONNECTION LIMIT`, `statement_timeout`, cố định `search_path`, thu hồi quyền `PUBLIC` (kể cả `CREATE` trên `public` với DB nâng cấp từ PG ≤ 14), cho BI dùng `default_transaction_read_only = on` kết nối vào Read Replica, xác thực `scram-sha-256` + `hostssl` + `pgaudit`.

**Follow-up hay gặp:**
- *"Vì sao đã chạy `ALTER DEFAULT PRIVILEGES` rồi mà sau khi một DBA tạo thêm bảng mới, công cụ BI vẫn báo `permission denied`?"* → Vì `ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner` chỉ có tác dụng với đối tượng **do chính `shop_owner` tạo**. Nếu DBA đăng nhập `postgres` tạo bảng bằng tay thì quyền mặc định đó không được kích hoạt.
- *"Nếu database được nâng cấp từ PostgreSQL 14 lên PostgreSQL 17, cần lưu ý gì về schema `public`?"* → Quy định thu hồi quyền `CREATE` trên `public` của PG 15 chỉ áp cho database tạo mới; database nâng cấp vẫn giữ quyền cũ, phải chạy thủ công `REVOKE CREATE ON SCHEMA public FROM PUBLIC;`.

**Bị trừ điểm:** Nói "cho ứng dụng dùng user `postgres` rồi kiểm soát quyền ở tầng Spring Security", hoặc nhầm rằng `GRANT ON ALL TABLES` tự áp dụng cho bảng tạo sau này.
:::

:::interview "Nhiều đối tác (tenant) dùng chung một bảng `orders`: làm sao đảm bảo ở tầng database rằng đối tác A không bao giờ đọc hoặc ghi nhầm dữ liệu của đối tác B?"
Kết hợp phòng thủ hai lớp: vẫn giữ `WHERE tenant = ?` trong ứng dụng (để tối ưu B-Tree index), đồng thời bật **Row-Level Security (RLS)** ngay trên PostgreSQL:

1. **Bật RLS và tạo Policy hai chiều:** `ALTER TABLE orders.orders ENABLE ROW LEVEL SECURITY;` kèm `CREATE POLICY ... USING (tenant = current_setting('app.tenant', true)) WITH CHECK (tenant = current_setting('app.tenant', true))`. Mệnh đề `USING` tự động lọc mọi câu `SELECT/UPDATE/DELETE`, còn `WITH CHECK` chặn `INSERT/UPDATE` dữ liệu sang tenant khác.
2. **Mặc định an toàn (Fail-Closed):** Tham số `true` làm `current_setting` trả `NULL` nếu code quên đặt tenant → so sánh với `NULL` trả `UNKNOWN` → truy vấn trả về **0 dòng** thay vì rò rỉ dữ liệu.
3. **An toàn với Connection Pool (HikariCP):** Bắt buộc đặt biến bằng **`SET LOCAL`** hoặc **`set_config('app.tenant', ?, true)`** bên trong transaction để giá trị tự xoá sạch khi `COMMIT`/`ROLLBACK`, không rò sang request của tenant khác mượn lại cùng kết nối.
4. **Role ứng dụng không được là Owner hay Superuser:** Vì owner và superuser mặc định bỏ qua RLS.

**Follow-up hay gặp:**
- *"Vì sao owner bảng mặc định bỏ qua RLS và `FORCE ROW LEVEL SECURITY` giải quyết được gì?"* → PostgreSQL thiết kế owner (dùng cho backup/migration) bỏ qua RLS để tránh bị khoá ngoài dữ liệu của chính mình. Lệnh `ALTER TABLE ... FORCE ROW LEVEL SECURITY` ép policy áp dụng lên cả owner (tuy nhiên `SUPERUSER` và role mang cờ `BYPASSRLS` vẫn luôn bỏ qua).
- *"Khi nào nên chuyển từ RLS sang Schema riêng hoặc Database riêng cho từng tenant?"* → Khi có vài chục tenant lớn cần backup/restore tách rời nhau (Schema riêng), hoặc ít tenant đặc biệt có yêu cầu pháp lý/tuân thủ bắt buộc cô lập hoàn toàn dữ liệu vật lý và tài nguyên (Database riêng).

**Bị trừ điểm:** Khẳng định "chỉ cần code review kỹ nhớ thêm `WHERE tenant = ?` là đủ", hoặc đặt biến tenant bằng `SET app.tenant` ở mức session khi dùng connection pool HikariCP.
:::

## Key takeaways

- PostgreSQL dùng mô hình Role thống nhất (User = `LOGIN`, Group = `NOLOGIN`); tách riêng Owner (`NOLOGIN`), nhóm quyền và Login Role cho từng dịch vụ.
- Ứng dụng không bao giờ dùng superuser hay làm owner của bảng; tách role Flyway dùng `SET ROLE shop_owner` để ứng dụng không thể `ALTER`/`DROP TABLE`.
- Truy cập dữ liệu phải thông suốt chuỗi 4 tầng: `CONNECT` database → `USAGE` schema → quyền bảng/sequence → chính sách RLS ở mức dòng.
- `GRANT ON ALL TABLES` chỉ áp cho bảng đang có; luôn khai báo `ALTER DEFAULT PRIVILEGES FOR ROLE <owner>` và chỉ tạo bảng dưới đúng owner đó.
- Từ PostgreSQL 15, `PUBLIC` không còn quyền `CREATE` trên schema `public`, nhưng database nâng cấp từ bản cũ phải tự chạy `REVOKE` và cố định `search_path`.
- Bật RLS (`USING` + `WITH CHECK`) cho bảng multi-tenant, đặt tenant bằng `SET LOCAL` / `set_config(..., true)` trong transaction để không rò qua HikariCP.
