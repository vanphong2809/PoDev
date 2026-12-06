---
id: art-database-users-permissions
slug: database-users-permissions
title: "User, role và phân quyền trong PostgreSQL: GRANT, quyền mặc định và RLS"
summary: "Phân quyền theo nguyên tắc tối thiểu: role nhóm và role đăng nhập, chủ sở hữu, GRANT trên schema, bảng, sequence, quyền mặc định, schema public từ PG15, Row-Level Security cho nhiều tenant. Chạy thật trên PG17."
topic: database
subtopic: "Security"
level: basic
readTimeMin: 28
tags: [database, security, roles, grant, rls, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-49, q-database-50]
relatedArticles: [database-connections-and-pooling, database-backup-restore, database-zero-downtime-migration]
---

Rất nhiều ứng dụng kết nối database bằng user `postgres` hoặc `root`: tiện lúc đầu, và nguy hiểm mãi về sau. Một lỗ hổng SQL injection khi đó không chỉ đọc được bảng đơn hàng mà còn `DROP` được cả database; một script báo cáo viết nhầm có thể `UPDATE` dữ liệu production. Phân quyền đúng giới hạn thiệt hại của mọi sai sót: dịch vụ đơn hàng chỉ chèn và sửa được bảng của nó, công cụ BI chỉ đọc được, và không ai ngoài migration được đổi schema. Bài này đi qua mô hình role của PostgreSQL với cấu hình phân quyền của ShopNow, mọi hành vi đã chạy thật trên PostgreSQL 17, kèm đối chiếu MySQL 8.4.

## 1. Tổng quan: phân quyền database là gì và vì sao quan trọng

Mục này trả lời: phân quyền bảo vệ trước những rủi ro nào, mô hình chung ra sao, và những sự cố nào đến từ cấu hình sai.

### 1.1 Vấn đề cần giải quyết

Đợt rà soát bảo mật của **ShopNow** phát hiện:

- **Mọi dịch vụ dùng chung user `postgres`.** Một lỗ hổng ở dịch vụ đánh giá sản phẩm, nếu bị khai thác, cho phép xoá bảng thanh toán.
- **Công cụ BI ghi được dữ liệu.** Một người phân tích chạy nhầm câu `UPDATE` trong công cụ BI, sửa trạng thái 300 đơn hàng.
- **Bảng mới không đọc được.** Mỗi lần migration tạo bảng mới, công cụ BI báo `permission denied` cho tới khi ai đó nhớ chạy `GRANT` thủ công.
- **Dịch vụ tạo bảng rác trong schema public.** Một thư viện của dịch vụ đơn hàng tự tạo bảng khi khởi động, làm schema lộn xộn và migration xung đột.
- **Dữ liệu các chi nhánh lẫn nhau.** Ứng dụng đối tác dùng chung bảng `orders` với cột `tenant`; một bug quên `WHERE tenant = ?` làm đối tác Hà Nội thấy đơn của đối tác TP.HCM.
- **Không biết ai đã làm gì.** Mọi thay đổi đều ghi nhận bởi cùng một user, không truy được nguồn.
- **Một dịch vụ chiếm hết kết nối.** Dịch vụ báo cáo mở hàng trăm kết nối, các dịch vụ khác không kết nối được.

### 1.2 Role, quyền và chủ sở hữu

Trong PostgreSQL, mọi chủ thể đều là **role**. Một role có thể:

- **Đăng nhập được** (`LOGIN`): tương đương "user". `CREATE USER` chỉ là `CREATE ROLE ... LOGIN`.
- **Không đăng nhập** (`NOLOGIN`): dùng như **nhóm** để gom quyền; các role khác là thành viên và thừa hưởng quyền.

**Quyền** (privilege) gắn trên từng đối tượng: `CONNECT` trên database; `USAGE`, `CREATE` trên schema; `SELECT`, `INSERT`, `UPDATE`, `DELETE`, `TRUNCATE`, `REFERENCES`, `TRIGGER` trên bảng; `USAGE`, `SELECT`, `UPDATE` trên sequence; `EXECUTE` trên function.

**Chủ sở hữu** (owner) của một đối tượng là role đã tạo nó. Chủ sở hữu có mọi quyền trên đối tượng, và **chỉ chủ sở hữu** (hoặc superuser) mới `ALTER`, `DROP` được nó; quyền này không cấp được bằng `GRANT`.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một toà văn phòng. Database là toà nhà (cần thẻ `CONNECT` để vào cửa chính), schema là các tầng (cần `USAGE` để bước ra khỏi thang máy ở tầng đó, `CREATE` để kê thêm phòng), bảng là các phòng (mỗi phòng có quyền xem, thêm, sửa, huỷ hồ sơ riêng). Role nhóm là chức danh ("Kế toán", "Kiểm toán viên") gắn sẵn một chùm chìa khoá; nhân viên mới chỉ cần được gán chức danh. Chủ sở hữu là người đứng tên thuê phòng: chỉ họ mới đập tường, phá phòng được.

Phép so sánh đúng ở chỗ: quyền cần đủ cả chuỗi (vào toà, lên tầng, mở phòng), và gán theo chức danh dễ quản lý hơn từng người. Nó thiếu một điểm: trong PostgreSQL, phòng xây **sau** khi phát chìa không tự có chìa cho chức danh cũ; phải khai báo quyền mặc định (mục 3.4).

**Vị trí trong hệ thống.**

```text
 Ứng dụng / người dùng              Role đăng nhập (LOGIN)       Role nhóm (NOLOGIN)        Đối tượng
 order-service        ──kết nối──▶   order_svc          ──thành viên──▶ order_rw   ──GRANT──▶ schema orders: USAGE
 công cụ BI           ──kết nối──▶   bi_user            ──thành viên──▶ report_ro  ──GRANT──▶ bảng orders.*: SELECT
 Flyway (migration)   ──kết nối──▶   migrator           ──SET ROLE────▶ shop_owner ──OWNER──▶ mọi bảng (ALTER, DROP)
 Quyền kiểm tra theo chuỗi: CONNECT database → USAGE schema → quyền trên bảng / sequence → RLS trên từng dòng
```

### 1.3 Dùng để làm gì

- **Giới hạn thiệt hại**: dịch vụ bị khai thác hoặc có bug chỉ làm được những gì quyền cho phép.
- **Tách biệt trách nhiệm**: ứng dụng ghi dữ liệu, migration đổi schema, BI chỉ đọc.
- **Cô lập dữ liệu** giữa các tenant, chi nhánh bằng Row-Level Security.
- **Truy vết**: mỗi dịch vụ, mỗi người một role riêng, log ghi được ai làm gì.
- **Giới hạn tài nguyên**: số kết nối, thời gian truy vấn theo từng role.

### 1.4 Nguyên tắc chung

| Nguyên tắc | Áp dụng |
|---|---|
| **Quyền tối thiểu** | Mỗi role chỉ có quyền cần cho việc của nó |
| **Cấp quyền cho nhóm, không cho người** | `GRANT` cho `report_ro`, rồi `GRANT report_ro TO bi_user` |
| **Tách chủ sở hữu khỏi ứng dụng** | Bảng thuộc role `NOLOGIN` riêng; ứng dụng không phải owner |
| **Mỗi dịch vụ một role đăng nhập** | Truy vết và giới hạn riêng |
| **Không dùng superuser cho ứng dụng** | Superuser bỏ qua mọi kiểm tra quyền, kể cả RLS |

**Khi nào không cần làm kỹ:** môi trường phát triển cá nhân, database dùng một lần cho test. Nhưng ở staging và production, ít nhất phải tách user ứng dụng khỏi superuser và chủ sở hữu.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kết nối và connection pool](database-connections-and-pooling).

- **Mục 2**: thuật ngữ và mô hình "chuỗi quyền".
- **Mục 3**: role nhóm và role đăng nhập, chủ sở hữu, GRANT theo từng tầng, quyền mặc định, schema public từ PostgreSQL 15, Row-Level Security, giới hạn và thuộc tính role.
- **Mục 4**: cấu hình phân quyền của ShopNow, migration với role chủ sở hữu, quản lý mật khẩu, kiểm tra quyền, MySQL.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ và mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Role** | Chủ thể có quyền; có thể đăng nhập hoặc không | `order_svc`, `report_ro` |
| **Thành viên role** | Role thừa hưởng quyền của role khác | `GRANT report_ro TO bi_user` |
| **Owner** | Role sở hữu đối tượng, có quyền ALTER/DROP | `shop_owner` |
| **GRANT / REVOKE** | Cấp / thu hồi quyền | `GRANT SELECT ON orders TO report_ro` |
| **Default privileges** | Quyền tự cấp cho đối tượng tạo sau này | `ALTER DEFAULT PRIVILEGES ...` |
| **PUBLIC** | Nhóm giả gồm mọi role | `REVOKE ALL ON DATABASE shop FROM PUBLIC` |
| **Superuser** | Role bỏ qua mọi kiểm tra quyền | `postgres` |
| **RLS** | Row-Level Security: chính sách lọc từng dòng theo role/phiên | `CREATE POLICY ...` |
| **SET ROLE** | Chuyển sang quyền của một role mình là thành viên | `SET ROLE shop_owner` |

**Mô hình tư duy: quyền là một chuỗi, thiếu một mắt là bị từ chối; và quyền gắn với đối tượng đã tồn tại.**

```text
 Truy cập orders.orders cần:  CONNECT trên database  →  USAGE trên schema orders  →  SELECT/INSERT trên bảng
                              (+ USAGE trên sequence nếu INSERT dùng identity/serial cũ)  →  qua chính sách RLS
 GRANT ... ON ALL TABLES IN SCHEMA  →  chỉ áp dụng cho bảng ĐANG có
 ALTER DEFAULT PRIVILEGES FOR ROLE X →  áp dụng cho bảng X tạo SAU NÀY (chỉ khi X là người tạo)
 Owner và superuser                →  bỏ qua GRANT; owner bỏ qua RLS trừ khi FORCE
```

## 3. Cơ chế hoạt động

Mục này đi qua từng cơ chế với cấu hình đã chạy trên PostgreSQL 17. Bối cảnh: schema `orders` thuộc role `shop_owner`; dịch vụ đơn hàng đăng nhập bằng `order_svc`, công cụ BI bằng `bi_user`.

### 3.1 Role nhóm và role đăng nhập

```sql
-- Role sở hữu: không đăng nhập, chỉ để làm owner
CREATE ROLE shop_owner NOLOGIN;

-- Role nhóm theo chức năng
CREATE ROLE order_rw  NOLOGIN;      -- đọc ghi dữ liệu đơn hàng
CREATE ROLE report_ro NOLOGIN;      -- chỉ đọc

-- Role đăng nhập, mỗi dịch vụ / người một role
CREATE ROLE order_svc LOGIN PASSWORD '...' IN ROLE order_rw;
CREATE ROLE bi_user   LOGIN PASSWORD '...' IN ROLE report_ro;
```

Quyền được cấp cho `order_rw`, `report_ro`; role đăng nhập chỉ là thành viên. Thêm một dịch vụ mới cần đọc dữ liệu đơn: tạo role đăng nhập mới, `GRANT report_ro TO new_svc`; không phải lặp lại hàng chục lệnh `GRANT`. Thu hồi: `REVOKE report_ro FROM new_svc` hoặc `DROP ROLE`.

Thành viên mặc định **thừa hưởng** quyền của nhóm (`INHERIT`). PostgreSQL 16 tách rõ các tuỳ chọn khi cấp thành viên: `GRANT shop_owner TO migrator WITH INHERIT FALSE, SET TRUE` cho phép `migrator` chủ động `SET ROLE shop_owner` khi cần, nhưng không mang quyền owner mọi lúc.

**Hệ quả thực tế:** quyền gắn vào role nhóm theo chức năng; role đăng nhập gắn với một dịch vụ hoặc một người cụ thể.

### 3.2 Chủ sở hữu và quyền không cấp được

Chủ sở hữu có toàn quyền trên đối tượng, và một số thao tác **chỉ** chủ sở hữu làm được. Đã thử với `order_svc` (đã có `INSERT`, `SELECT`, `UPDATE` qua `order_rw`):

```text
order_svc: INSERT INTO orders.orders ...         → thành công
order_svc: DELETE FROM orders.orders ...         → ERROR: permission denied for table orders
order_svc: DROP TABLE orders.orders              → ERROR: must be owner of table orders
```

`DELETE` bị từ chối vì không được cấp (ShopNow chọn không cho dịch vụ xoá đơn, chỉ đổi trạng thái `CANCELLED`). `DROP` bị từ chối vì `order_svc` không phải owner, và không có `GRANT` nào cấp quyền `DROP`. `ALTER TABLE`, `CREATE INDEX`, `TRUNCATE` (trừ khi được cấp riêng `TRUNCATE`) cũng vậy.

Đây là lý do bảng **không nên** thuộc role mà ứng dụng dùng để đăng nhập: nếu `order_svc` là owner, một lỗ hổng SQL injection ở dịch vụ đó có thể `DROP TABLE`. Tách owner ra role `NOLOGIN` riêng làm thao tác phá huỷ không thể thực hiện qua kết nối của ứng dụng.

Đổi owner: `ALTER TABLE ... OWNER TO shop_owner`; đổi hàng loạt: `REASSIGN OWNED BY old_role TO shop_owner`.

**Hệ quả thực tế:** đối tượng thuộc một role `NOLOGIN`; ứng dụng chỉ có quyền DML được cấp.

### 3.3 GRANT theo từng tầng

Cấp quyền phải đủ chuỗi database → schema → bảng → sequence:

```sql
-- Database: chặn mặc định, chỉ cho role cần thiết
REVOKE CONNECT ON DATABASE shop FROM PUBLIC;
GRANT  CONNECT ON DATABASE shop TO order_rw, report_ro;

-- Schema: USAGE để "nhìn thấy" đối tượng bên trong
GRANT USAGE ON SCHEMA orders TO order_rw, report_ro;

-- Bảng và sequence hiện có
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA orders TO order_rw;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA orders TO order_rw;
GRANT SELECT ON ALL TABLES IN SCHEMA orders TO report_ro;
```

Đã thử: `bi_user` `SELECT` thành công, `UPDATE` báo `permission denied for table orders`: công cụ BI không còn sửa nhầm được dữ liệu (sự cố ở mục 1.1).

Những chỗ hay thiếu:

- **Thiếu `USAGE` trên schema**: có `SELECT` trên bảng vẫn báo `permission denied for schema orders`.
- **Thiếu quyền sequence**: bảng dùng `serial` (sequence riêng) cần `USAGE` trên sequence để `INSERT` lấy giá trị `nextval`; cột `GENERATED ... AS IDENTITY` thì quyền `INSERT` trên bảng là đủ.
- **Quyền theo cột**: `GRANT SELECT (id, status, total_vnd) ON orders.orders TO report_ro` giấu cột nhạy cảm như số điện thoại; `SELECT *` khi đó báo lỗi, phải liệt kê cột. View là cách thay thế dễ dùng hơn.

**Hệ quả thực tế:** viết script cấp quyền đủ cả bốn tầng, chạy lại được nhiều lần, lưu cùng mã nguồn.

### 3.4 Quyền mặc định cho bảng tạo sau

`GRANT ... ON ALL TABLES IN SCHEMA` chỉ áp dụng cho bảng **đang có**. Bảng do migration tạo ngày mai không có quyền đó: sự cố "bảng mới không đọc được". `ALTER DEFAULT PRIVILEGES` khai báo quyền tự cấp cho đối tượng tạo sau này:

```sql
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT ON TABLES TO report_ro;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT, INSERT, UPDATE ON TABLES TO order_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT USAGE, SELECT ON SEQUENCES TO order_rw;
```

Điểm quan trọng nhất: `FOR ROLE shop_owner` nghĩa là quyền mặc định chỉ áp dụng cho đối tượng **do `shop_owner` tạo**. Đã thử:

```text
shop_owner tạo bảng orders.refunds    → bi_user SELECT được (quyền mặc định áp dụng)
postgres tạo bảng orders.notes2       → bi_user: ERROR: permission denied for table notes2
```

Bảng `notes2` do superuser `postgres` tạo (ai đó chạy migration bằng tay với tài khoản quản trị) không được áp quyền mặc định của `shop_owner`, và còn thuộc sở hữu của `postgres`. Đây là lý do mọi DDL phải chạy dưới **cùng một role owner** (mục 4.2). Xem quyền mặc định hiện có bằng `\ddp` trong psql.

**Hệ quả thực tế:** khai báo quyền mặc định `FOR ROLE` đúng role owner; mọi migration tạo đối tượng dưới role đó.

### 3.5 Schema public từ PostgreSQL 15

Trước PostgreSQL 15, mọi role (`PUBLIC`) có quyền `CREATE` trên schema `public` của mọi database: bất kỳ user nào cũng tạo được bảng, function trong đó. Từ PostgreSQL 15, quyền này bị thu hồi mặc định và schema `public` thuộc role `pg_database_owner`. Đã thử trên PostgreSQL 17:

```text
order_svc: CREATE TABLE public.tmp_cache (...)              → ERROR: permission denied for schema public
SELECT has_schema_privilege('order_svc', 'public', 'CREATE') → f
```

Đó là cách chặn sự cố "dịch vụ tạo bảng rác trong public". Database nâng cấp từ phiên bản cũ (qua `pg_upgrade` hoặc dump/restore) **giữ lại** quyền cũ; phải tự thu hồi:

```sql
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
```

Ngoài ra, `search_path` mặc định (`"$user", public`) quyết định bảng không ghi schema được tìm ở đâu. Một role có quyền tạo đối tượng trong schema nằm trước trên `search_path` của role khác có thể tạo bảng hoặc function trùng tên để "đánh tráo" (một dạng tấn công đã biết). Ghi schema tường minh trong code (`orders.orders`) hoặc đặt `search_path` cố định cho từng role: `ALTER ROLE order_svc SET search_path = orders`.

**Hệ quả thực tế:** trên database cũ, thu hồi `CREATE` trên `public`; đặt `search_path` rõ ràng cho role ứng dụng.

### 3.6 Row-Level Security

GRANT kiểm soát theo **bảng**; Row-Level Security (RLS) kiểm soát theo **dòng**. Bảng `orders` dùng chung cho nhiều đối tác (tenant), mỗi đối tác chỉ được thấy đơn của mình:

```sql
ALTER TABLE orders.orders ENABLE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON orders.orders
    USING (tenant = current_setting('app.tenant', true))          -- lọc dòng khi đọc, sửa, xoá
    WITH CHECK (tenant = current_setting('app.tenant', true));    -- chặn ghi dòng của tenant khác
```

Đã thử với ba đơn (901 và 903 của `hcm`, 902 của `hn`):

```text
order_svc, chưa đặt app.tenant          → SELECT trả 0 dòng
order_svc, SET app.tenant = 'hcm'        → SELECT trả 901, 903
postgres (superuser) / shop_owner (owner) → SELECT trả cả 3 dòng
```

Ba điểm cần hiểu:

- **Không đặt tenant thì không thấy gì**: `current_setting('app.tenant', true)` trả NULL khi chưa đặt (tham số `true` để không báo lỗi), so sánh với NULL là UNKNOWN nên mọi dòng bị lọc. Mặc định an toàn: bug quên đặt tenant cho ra kết quả rỗng thay vì lộ dữ liệu.
- **Owner và superuser bỏ qua RLS**: đó là lý do ứng dụng không được là owner. `ALTER TABLE ... FORCE ROW LEVEL SECURITY` áp chính sách cả với owner; superuser và role có `BYPASSRLS` vẫn bỏ qua.
- **Đặt tenant ở mỗi transaction**: với connection pool, kết nối được dùng lại giữa các request; dùng `SET LOCAL app.tenant = 'hcm'` (hoặc `set_config('app.tenant', ?, true)`) bên trong transaction để giá trị tự mất khi transaction kết thúc, không rò sang request sau.

RLS không thay thế điều kiện `WHERE tenant = ?` trong truy vấn (vẫn cần để planner dùng index hiệu quả), mà là **lưới an toàn** khi code quên: sự cố "dữ liệu các chi nhánh lẫn nhau".

Sơ đồ dưới đây theo một request của đối tác TP.HCM đi qua chuỗi kiểm tra quyền.

```flow
title: Request của đối tác HCM qua GRANT và RLS
actors: Partner API, HikariCP, PostgreSQL, Bảng orders
Partner API -> HikariCP: mượn kết nối (đăng nhập bằng order_svc)
Partner API -> PostgreSQL: BEGIN; SELECT set_config('app.tenant', 'hcm', true) | Giá trị chỉ sống trong transaction này.
Partner API -> PostgreSQL: SELECT * FROM orders.orders WHERE status = 'PAID'
PostgreSQL -> PostgreSQL: kiểm tra CONNECT, USAGE schema orders, SELECT trên bảng (qua nhóm order_rw)
PostgreSQL -> Bảng orders: thêm điều kiện của policy, tenant = 'hcm'
Bảng orders --> PostgreSQL: đơn 901, 903 | Đơn 902 của hn bị lọc dù truy vấn quên điều kiện tenant.
PostgreSQL --> Partner API: 2 dòng; COMMIT, app.tenant tự xoá trước khi kết nối về pool
note: Không đặt app.tenant thì truy vấn trả 0 dòng; owner và superuser bỏ qua RLS nên ứng dụng không được dùng các role đó
```

**Hệ quả thực tế:** RLS cho dữ liệu nhiều tenant trong cùng bảng; đặt tenant bằng `SET LOCAL` trong transaction, ứng dụng không phải owner.

### 3.7 Thuộc tính role và giới hạn tài nguyên

Một số thuộc tính gắn trực tiếp trên role:

```sql
ALTER ROLE report_svc CONNECTION LIMIT 20;                  -- tối đa 20 kết nối đồng thời
ALTER ROLE report_svc SET statement_timeout = '5min';
ALTER ROLE order_svc  SET statement_timeout = '5s';
ALTER ROLE order_svc  SET idle_in_transaction_session_timeout = '30s';
ALTER ROLE contractor VALID UNTIL '2027-01-31';             -- mật khẩu hết hạn
```

Đã thử `ALTER ROLE ... CONNECTION LIMIT 2`: `pg_roles.rolconnlimit` thành 2, kết nối thứ ba bị từ chối với `too many connections for role`. Đó là cách xử lý sự cố "một dịch vụ chiếm hết kết nối" ở phía database, bổ sung cho kích thước pool ở phía ứng dụng.

Các thuộc tính nguy hiểm, không cấp cho role ứng dụng: `SUPERUSER`, `CREATEROLE`, `CREATEDB`, `BYPASSRLS`, `REPLICATION`. PostgreSQL có sẵn các role định nghĩa trước hữu ích: `pg_read_all_data` (đọc mọi bảng, PostgreSQL 14+), `pg_monitor` (xem thống kê cho công cụ giám sát), `pg_signal_backend` (huỷ truy vấn của role khác không phải superuser).

**Hệ quả thực tế:** mỗi role ứng dụng có giới hạn kết nối và timeout riêng; công cụ giám sát dùng `pg_monitor` thay vì superuser.

## 4. Sử dụng trong thực tế

Mục này dựng cấu hình phân quyền của ShopNow, rồi đi qua migration, mật khẩu, kiểm tra và MySQL.

### 4.1 Cấu hình phân quyền của ShopNow

Bối cảnh: thay việc mọi dịch vụ dùng `postgres` bằng mô hình role có cấu trúc. Script chạy lại được nhiều lần, lưu trong repo hạ tầng.

```sql
-- Chủ sở hữu và nhóm
CREATE ROLE shop_owner NOLOGIN;
CREATE ROLE order_rw   NOLOGIN;
CREATE ROLE report_ro  NOLOGIN;

-- Database và schema
REVOKE ALL ON DATABASE shop FROM PUBLIC;
GRANT CONNECT ON DATABASE shop TO order_rw, report_ro, shop_owner;
REVOKE CREATE ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA IF NOT EXISTS orders AUTHORIZATION shop_owner;
GRANT USAGE ON SCHEMA orders TO order_rw, report_ro;

-- Bảng hiện có
GRANT SELECT, INSERT, UPDATE ON ALL TABLES IN SCHEMA orders TO order_rw;
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA orders TO order_rw;
GRANT SELECT ON ALL TABLES IN SCHEMA orders TO report_ro;

-- Bảng tạo sau (bởi shop_owner)
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT, INSERT, UPDATE ON TABLES TO order_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT USAGE, SELECT ON SEQUENCES TO order_rw;
ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner IN SCHEMA orders
    GRANT SELECT ON TABLES TO report_ro;

-- Role đăng nhập
CREATE ROLE order_svc LOGIN IN ROLE order_rw CONNECTION LIMIT 60;
CREATE ROLE bi_user   LOGIN IN ROLE report_ro CONNECTION LIMIT 10;
CREATE ROLE migrator  LOGIN;
GRANT shop_owner TO migrator;
ALTER ROLE order_svc SET search_path = orders;
ALTER ROLE order_svc SET statement_timeout = '5s';
ALTER ROLE bi_user   SET statement_timeout = '5min';
ALTER ROLE bi_user   SET default_transaction_read_only = on;
```

`default_transaction_read_only = on` cho `bi_user` là lớp bảo vệ thứ hai: kể cả khi ai đó lỡ cấp thêm quyền ghi cho `report_ro`, phiên của BI vẫn mặc định chỉ đọc. (Người dùng có thể tự tắt bằng `SET`, nên đây là lớp phụ, không thay quyền.) Lý tưởng hơn nữa, công cụ BI kết nối tới **replica**, nơi mọi ghi đều bị từ chối.

### 4.2 Migration chạy dưới role chủ sở hữu

Bối cảnh: Flyway tạo bảng; bảng phải thuộc `shop_owner` để quyền mặc định áp dụng.

`migrator` đăng nhập, rồi chuyển sang `shop_owner` trước khi chạy DDL:

```properties
spring.flyway.url=jdbc:postgresql://db:5432/shop
spring.flyway.user=migrator
spring.flyway.password=${FLYWAY_PASSWORD}
spring.flyway.init-sqls=SET ROLE shop_owner
spring.flyway.schemas=orders
```

Mọi bảng Flyway tạo thuộc `shop_owner`, nên `order_rw` và `report_ro` tự có quyền theo default privileges. Ứng dụng chạy bằng `order_svc`, **không** có quyền DDL; tách thông tin đăng nhập migration khỏi ứng dụng (Flyway chạy như một job riêng trong pipeline, hoặc dùng `spring.flyway.user` khác `spring.datasource.username`). Nếu ai đó lỡ tạo bảng bằng `postgres`, truy vấn kiểm tra ở mục 4.4 phát hiện bảng có owner sai.

### 4.3 Mật khẩu, xác thực và kết nối

Bối cảnh: role riêng chỉ có ý nghĩa khi thông tin đăng nhập được quản lý tốt.

- **Mã hoá mật khẩu `scram-sha-256`** (mặc định từ PostgreSQL 14); kiểm tra `password_encryption` và các dòng `pg_hba.conf` dùng `scram-sha-256` thay vì `md5` hoặc `trust`.
- **`pg_hba.conf` giới hạn nguồn**: `order_svc` chỉ kết nối từ dải IP của cụm ứng dụng, `bi_user` từ mạng nội bộ của đội dữ liệu, superuser chỉ từ máy chủ quản trị (hoặc chỉ qua socket local).
- **Bắt buộc TLS**: dòng `hostssl` thay vì `host`; driver đặt `sslmode=verify-full` để kiểm tra chứng chỉ server.
- **Mật khẩu không nằm trong mã nguồn**: lấy từ secret manager (Vault, AWS Secrets Manager); tốt hơn là thông tin đăng nhập động có thời hạn (Vault database secrets engine tạo role tạm cho mỗi lần triển khai) hoặc xác thực IAM của dịch vụ cloud.
- **Người thật dùng role cá nhân**: kỹ sư truy cập production bằng role riêng (`dev_an`), thành viên `report_ro` khi cần đọc; quyền ghi cấp tạm thời có thời hạn và có phê duyệt.

### 4.4 Kiểm tra quyền định kỳ

Bối cảnh: phát hiện quyền thừa và owner sai trước khi thành sự cố.

```sql
-- Role nào có thuộc tính nguy hiểm?
SELECT rolname, rolsuper, rolcreaterole, rolcreatedb, rolbypassrls, rolconnlimit
FROM pg_roles
WHERE rolsuper OR rolcreaterole OR rolcreatedb OR rolbypassrls;

-- Bảng trong schema orders không thuộc shop_owner
SELECT schemaname, tablename, tableowner
FROM pg_tables
WHERE schemaname = 'orders' AND tableowner <> 'shop_owner';

-- Ai có quyền gì trên bảng orders
SELECT grantee, privilege_type
FROM information_schema.role_table_grants
WHERE table_schema = 'orders' AND table_name = 'orders'
ORDER BY grantee, privilege_type;

-- Một role cụ thể có quyền này không?
SELECT has_table_privilege('bi_user', 'orders.orders', 'UPDATE');   -- mong đợi: f
```

Chạy các truy vấn này trong test tích hợp sau migration và theo lịch trên production; khẳng định kết quả khớp với cấu hình mong đợi. Kết hợp với log: `log_connections = on` và extension `pgaudit` ghi lại ai chạy lệnh gì, giải quyết sự cố "không biết ai đã làm gì".

### 4.5 MySQL tương đương

Bối cảnh: các dịch vụ chạy MySQL 8.4 áp dụng cùng nguyên tắc.

```sql
CREATE ROLE 'order_rw', 'report_ro';
GRANT SELECT, INSERT, UPDATE ON shop.* TO 'order_rw';
GRANT SELECT ON shop.* TO 'report_ro';

CREATE USER 'order_svc'@'10.20.%' IDENTIFIED BY '...' WITH MAX_USER_CONNECTIONS 60;
GRANT 'order_rw' TO 'order_svc'@'10.20.%';
SET DEFAULT ROLE 'order_rw' TO 'order_svc'@'10.20.%';
```

Khác biệt cần nhớ:

- User MySQL gồm **tên và máy nguồn** (`'order_svc'@'10.20.%'`); cùng tên khác máy là hai user khác nhau.
- Role trong MySQL **không tự kích hoạt**: phải `SET DEFAULT ROLE` (hoặc bật `activate_all_roles_on_login`), nếu không user đăng nhập mà không có quyền nào của role.
- Quyền cấp ở mức `database.*` tự áp dụng cho bảng tạo sau, nên không cần cơ chế như default privileges; đổi lại khó giới hạn chi tiết hơn.
- MySQL không có Row-Level Security; cô lập tenant dựa vào view, điều kiện trong code, hoặc database riêng mỗi tenant.

### 4.6 Thu hồi quyền và xoá role

Bối cảnh: một nhân viên hợp đồng nghỉ việc, một dịch vụ cũ ngừng hoạt động.

`DROP ROLE` thất bại nếu role còn sở hữu đối tượng hoặc còn được cấp quyền ở đâu đó (`role "contractor" cannot be dropped because some objects depend on it`). Quy trình đúng, chạy trên **từng database** mà role có đối tượng:

```sql
REASSIGN OWNED BY contractor TO shop_owner;   -- chuyển đối tượng sở hữu (nếu có) về owner chuẩn
DROP OWNED BY contractor;                      -- thu hồi mọi quyền đã cấp cho role
DROP ROLE contractor;                          -- cuối cùng mới xoá role (cấp cluster)
```

Trước đó, chặn đăng nhập ngay (`ALTER ROLE contractor NOLOGIN`) và cắt các phiên đang mở bằng `pg_terminate_backend` cho các tiến trình của role đó. Với role của dịch vụ, đổi mật khẩu hoặc thu hồi secret trước, theo dõi `pg_stat_activity` vài ngày để chắc không còn ai dùng, rồi mới xoá.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc hiểu sai phạm vi của quyền.

### 5.1 Ứng dụng dùng superuser hoặc là owner

- **Triệu chứng:** một lỗ hổng ứng dụng đủ để `DROP` bảng, đọc mọi database; RLS không có tác dụng.
- **Nguyên nhân:** superuser bỏ qua mọi kiểm tra; owner có quyền DDL và bỏ qua RLS (mục 3.2, 3.6).
- **Cách phát hiện:** `SELECT current_user` từ ứng dụng; truy vấn owner ở mục 4.4.
- **Cách sửa:** owner là role `NOLOGIN`; ứng dụng dùng role chỉ có DML.

### 5.2 Quên quyền mặc định cho bảng mới

- **Triệu chứng:** sau mỗi migration, một dịch vụ hoặc BI báo `permission denied` cho bảng mới.
- **Nguyên nhân:** `GRANT ON ALL TABLES` chỉ áp dụng cho bảng đang có (mục 3.4).
- **Cách phát hiện:** `\ddp` không có dòng cho role owner; lỗi xuất hiện ngay sau triển khai.
- **Cách sửa:** `ALTER DEFAULT PRIVILEGES FOR ROLE <owner>`.

### 5.3 Bảng do sai role tạo

- **Triệu chứng:** quyền mặc định đã khai báo nhưng một số bảng vẫn không đọc được.
- **Nguyên nhân:** bảng tạo bởi role khác (thường là `postgres`), không áp quyền mặc định `FOR ROLE shop_owner` (mục 3.4).
- **Cách phát hiện:** truy vấn bảng có owner khác `shop_owner`.
- **Cách sửa:** `ALTER TABLE ... OWNER TO shop_owner` kèm `GRANT` bù; migration luôn `SET ROLE shop_owner`.

### 5.4 Thiếu USAGE trên schema

- **Triệu chứng:** đã `GRANT SELECT` trên bảng mà vẫn `permission denied for schema`.
- **Nguyên nhân:** chuỗi quyền thiếu mắt schema (mục 3.3).
- **Cách phát hiện:** `has_schema_privilege(role, schema, 'USAGE')`.
- **Cách sửa:** `GRANT USAGE ON SCHEMA ... TO <nhóm>`.

### 5.5 Giá trị tenant rò giữa các request

- **Triệu chứng:** thỉnh thoảng một request thấy dữ liệu của tenant khác dù có RLS.
- **Nguyên nhân:** đặt `SET app.tenant` ở mức phiên; kết nối trả về pool mang theo giá trị cho request sau (mục 3.6).
- **Cách phát hiện:** test gửi xen kẽ request của hai tenant qua cùng pool nhỏ.
- **Cách sửa:** `SET LOCAL` / `set_config(..., true)` trong transaction.

:::pitfall Database nâng cấp giữ quyền CREATE trên public
Thay đổi "PUBLIC không còn CREATE trên schema public" của PostgreSQL 15 chỉ áp dụng cho database mới tạo. Database nâng cấp từ phiên bản cũ vẫn cho mọi role tạo bảng, function trong `public`. Chạy `REVOKE CREATE ON SCHEMA public FROM PUBLIC` sau khi nâng cấp và kiểm tra bằng `has_schema_privilege`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách cô lập và phân quyền.

**Cô lập dữ liệu nhiều tenant:**

| Cách | Cô lập | Vận hành | Khi nào |
|---|---|---|---|
| Cột `tenant` + `WHERE` trong code | Dựa hoàn toàn vào code | Đơn giản | Ít tenant, rủi ro thấp |
| Cột `tenant` + RLS | Database chặn khi code quên | Cần đặt tenant mỗi transaction | Mặc định cho dữ liệu chung bảng |
| Schema riêng mỗi tenant | Tốt | Migration lặp theo số tenant | Vài chục tenant, cần tách rõ |
| Database riêng mỗi tenant | Tốt nhất | Nhiều kết nối, nhiều backup | Ít tenant lớn, yêu cầu pháp lý |

**Mức chi tiết của quyền:**

| Mức | Công cụ | Ghi chú |
|---|---|---|
| Database | `CONNECT` | Chặn truy cập chéo database |
| Schema | `USAGE`, `CREATE` | Ranh giới tự nhiên giữa các dịch vụ |
| Bảng | `SELECT`, `INSERT`, ... | Mức phổ biến |
| Cột | `GRANT SELECT (cột)` hoặc view | Giấu dữ liệu nhạy cảm |
| Dòng | RLS | Nhiều tenant, dữ liệu theo người dùng |

**Cây quyết định nhanh:**

```text
Thiết lập quyền cho một dịch vụ / người dùng mới?
├─ Đã có role nhóm phù hợp chức năng?       → tạo role LOGIN, GRANT nhóm; chưa có → tạo nhóm, GRANT đủ 4 tầng
├─ Cần tạo / sửa bảng?                       → không cấp cho ứng dụng; migration dùng role riêng, SET ROLE owner
├─ Bảng sẽ được tạo thêm về sau?             → ALTER DEFAULT PRIVILEGES FOR ROLE <owner>
├─ Chỉ đọc?                                   → nhóm report_ro, default_transaction_read_only, ưu tiên replica
├─ Dữ liệu nhiều tenant trong cùng bảng?     → RLS + SET LOCAL tenant mỗi transaction; ứng dụng không là owner
└─ Luôn: CONNECTION LIMIT, statement_timeout, pg_hba giới hạn nguồn, scram-sha-256, TLS, kiểm tra quyền định kỳ
```

## 7. Góc phỏng vấn

Câu hỏi phân quyền database thường xuất hiện ở vòng thiết kế hệ thống hoặc bảo mật: "ứng dụng của bạn kết nối database bằng user nào, có quyền gì?".

:::interview "Bạn thiết lập user database cho ứng dụng, công cụ BI và migration thế nào?"
**Cấu trúc câu trả lời:**

1. Nguyên tắc quyền tối thiểu; không dùng superuser cho ứng dụng.
2. Bảng thuộc một role `NOLOGIN` (`shop_owner`); migration đăng nhập bằng role riêng và `SET ROLE shop_owner` để chạy DDL.
3. Role nhóm theo chức năng (`order_rw`, `report_ro`), GRANT đủ chuỗi: `CONNECT` database, `USAGE` schema, quyền bảng, quyền sequence; mỗi dịch vụ một role đăng nhập là thành viên nhóm.
4. `ALTER DEFAULT PRIVILEGES FOR ROLE shop_owner` để bảng mới tự có quyền; nhắc rằng nó chỉ áp dụng cho đối tượng do owner đó tạo.
5. Giới hạn: `CONNECTION LIMIT`, `statement_timeout` theo role; BI chỉ đọc, ưu tiên replica.

**Điểm cộng:** nêu rằng ứng dụng không phải owner nên `DROP TABLE` báo "must be owner"; PostgreSQL 15 thu hồi CREATE trên public.

**Câu trả lời bị trừ điểm:** "dùng user postgres, bảo mật ở tầng ứng dụng".
:::

:::interview "Làm sao đảm bảo tenant A không bao giờ đọc được dữ liệu tenant B trong cùng một bảng?"
**Trả lời:** Ngoài `WHERE tenant = ?` trong code, bật Row-Level Security: policy `USING (tenant = current_setting('app.tenant', true))` và `WITH CHECK` tương tự. Ứng dụng đặt tenant bằng `SET LOCAL` hoặc `set_config(..., true)` trong mỗi transaction để giá trị không rò sang request khác qua connection pool. Chưa đặt tenant thì truy vấn trả rỗng (so sánh với NULL), một mặc định an toàn. Ứng dụng không được là owner hay superuser vì họ bỏ qua RLS (có `FORCE ROW LEVEL SECURITY` cho owner). Với yêu cầu cô lập cao hơn, cân nhắc schema hoặc database riêng mỗi tenant.

**Câu trả lời bị trừ điểm:** "chỉ cần code luôn nhớ thêm điều kiện tenant".
:::

## Key takeaways

- Ứng dụng không dùng superuser và không là owner: owner là role NOLOGIN, ứng dụng chỉ có quyền DML nên `DROP` báo "must be owner".
- Cấp quyền cho role nhóm theo chức năng, đủ chuỗi CONNECT database, USAGE schema, quyền bảng và sequence.
- GRANT ON ALL TABLES chỉ áp cho bảng đang có; ALTER DEFAULT PRIVILEGES FOR ROLE owner cho bảng tạo sau, và chỉ khi owner đó tạo.
- Từ PostgreSQL 15, PUBLIC không còn CREATE trên schema public; database nâng cấp phải tự thu hồi.
- RLS lọc từng dòng theo tenant; đặt tenant bằng SET LOCAL mỗi transaction, chưa đặt thì trả rỗng, owner và superuser bỏ qua.
- Mỗi role có CONNECTION LIMIT, statement_timeout, nguồn kết nối giới hạn trong pg_hba, và được kiểm tra quyền định kỳ.
