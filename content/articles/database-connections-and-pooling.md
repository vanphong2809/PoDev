---
id: art-database-connections-and-pooling
slug: database-connections-and-pooling
title: "Connection và connection pool: max_connections, pool ở ứng dụng và PgBouncer"
summary: "Giải phẫu mô hình process-per-connection của PostgreSQL, kiến trúc 2 tầng pool HikariCP và PgBouncer (Session/Transaction/Statement), bẫy PreparedStatement và SET LOCAL, công thức Little tính pool size."
topic: database
subtopic: "Connection"
level: intermediate
readTimeMin: 30
tags: [connection, connection-pool, max-connections, pgbouncer, hikaricp, postgresql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-20]
relatedArticles: [database-transactions-acid, spring-boot-production, database-jdbc-basics, database-users-permissions]
---

Đang giữa buổi rolling deploy bình thường, hàng loạt pod Spring Boot mới bỗng báo lỗi `FATAL: sorry, too many clients already`. Phản xạ đầu tiên của nhiều đội là nâng `max_connections` của PostgreSQL từ 500 lên 3.000 — hết lỗi kết nối, nhưng toàn hệ thống lại **chậm đi rõ rệt** dù phần lớn connection đang rảnh. Muốn thiết kế kết nối vững vàng ở quy mô hàng trăm pod mà không tự tay bóp nghẹt database, bạn cần hiểu **1 connection thực chất ngốn tài nguyên gì bên trong PostgreSQL**, **kiến trúc 2 tầng pool HikariCP + PgBouncer vận hành ra sao**, và **công thức tính kích thước pool theo số liệu thật**.

*(Đã nắm rõ mô hình process-per-connection và cơ chế HikariCP? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy thẳng tới Mục 3–5 để xem PgBouncer Transaction Mode, bẫy `PreparedStatement`/`SET LOCAL` và công thức định cỡ pool.)*

## 1. Tổng quan: bài toán cạn connection và bức tranh 2 tầng pool

Mục này tóm gọn ba sự cố kết nối điển hình khi hệ thống microservices mở rộng số pod, đồng thời phác hoạ kiến trúc hai tầng connection pool giúp tách rời số lượng pod ứng dụng khỏi giới hạn tiến trình của PostgreSQL.

### 1.1 Ba sự cố kinh điển của ShopNow khi số pod phình to

Hệ thống **ShopNow** chạy 8 microservice Spring Boot, mỗi service từ 10–20 pod (tổng ~150 pod) cùng trỏ về một cụm PostgreSQL 16 nhân CPU. Trong quá trình scale, đội hạ tầng liên tiếp đụng ba cú vấp:

1. **Mở/đóng connection theo từng request:** Một service cũ không dùng pool, cứ mỗi HTTP request lại tự mở kết nối rồi đóng lại. Ở mức 800 request/giây, riêng chi phí bắt tay mạng, TLS, xác thực và tạo/huỷ tiến trình ngốn đáng kể CPU của database và cộng thêm vài mili giây độ trễ cho mọi request.
2. **Bùng nổ kết nối lúc Rolling Deploy:** Mỗi pod giữ HikariCP `maximum-pool-size = 20`. Với 150 pod (chưa tính +25% pod mới dựng song song lúc deploy), tổng số kết nối đòi mở lên tới **3.000–3.750**, đập thẳng vào trần `max_connections = 500` và văng `FATAL: sorry, too many clients already`.
3. **Tăng `max_connections = 3000` để chữa cháy:** Lỗi từ chối kết nối biến mất, nhưng p99 latency của mọi câu SQL tăng gấp đôi và RAM hệ điều hành cạn dần.

### 1.2 Connection là gì và kiến trúc 2 tầng Pool đứng ở đâu?

Một **connection** PostgreSQL không chỉ là một socket TCP. Nó là một phiên làm việc hoàn chỉnh gồm kết nối TCP/TLS đã xác thực, gắn trực tiếp với **một tiến trình hệ điều hành riêng biệt** (*backend process*) trên máy chủ database và mang theo toàn bộ **trạng thái phiên** (*session state*: transaction đang mở, biến `SET`, bảng tạm `TEMP TABLE`, `PreparedStatement`, advisory lock cấp phiên).

Để không phải tạo lại phiên đắt đỏ này mỗi request — đồng thời ngăn hàng trăm pod mở hàng nghìn tiến trình đè bẹp PostgreSQL — hệ thống lớn luôn áp dụng **kiến trúc Connection Pool 2 tầng**:

```text
  TRỰC TIẾP 1 TẦNG (Vỡ khi số pod lớn):
  [ 150 Pod × HikariCP 20 ] =====> [ PostgreSQL: 3.000 OS Process! ]
                                   (ngốn RAM, tranh CPU & LWLock)

  KIẾN TRÚC 2 TẦNG POOL (Chuẩn Production):
  [ 150 Pod × HikariCP 8 ] -(1.200 TCP)-> [ PgBouncer (Event-loop) ]
    (Tầng 1: Tái dùng                       (Tầng 2: Ghép kênh
     connection tại pod)                     Transaction Mode)
                                                   |
                                            (60 kết nối thật!)
                                                   v
                                          [ PostgreSQL: 60 Process ]
```

Cần nhìn đúng bản chất của pool: một máy chủ database 16 nhân CPU chỉ xử lý **hiệu quả** một số lượng câu lệnh đồng thời vừa tầm (thường khoảng **2–4 lần số nhân CPU** trên ổ SSD). Connection Pool chính là cơ chế **xếp hàng có trật tự ở phía ngoài** để database luôn chạy ở vùng thông lượng tối ưu thay vì chen chúc nhau bên trong.

## 2. Giải phẫu 1 Connection trong PostgreSQL (Process-per-Connection)

Mục này đi xuống tầng hệ điều hành của máy chủ PostgreSQL để trả lời hai câu hỏi gốc rễ: vì sao mở 1 connection mới lại đắt, và vì sao tăng `max_connections` lên vài nghìn lại khiến database chạy chậm hơn.

### 2.1 Kiến trúc Process-per-Connection và 6 chặng mở một kết nối mới

Khác với MySQL sử dụng mô hình luồng (*thread-per-connection*), PostgreSQL sử dụng kiến trúc **mỗi kết nối một tiến trình hệ điều hành độc lập (Process-per-Connection)**:

```text
                       [ PostgreSQL Server (Linux) ]
  +----------------------------------------------------------------+
  | Shared Memory (dùng chung toàn server):                        |
  |  [ shared_buffers (RAM) ] [ ProcArray (MVCC) ] [ LWLocks ]     |
  +----------------------------------------------------------------+
             ^                     ^                       ^
             |                     |                       |
   +------------------+  +------------------+    +------------------+
   | Backend PID 101  |  | Backend PID 102  | .. | Backend PID 160  |
   | Private RAM:     |  | Private RAM:     |    | Private RAM:     |
   | - Catalog cache  |  | - Catalog cache  |    | - Catalog cache  |
   | - Prepared stmts |  | - Prepared stmts |    | - Prepared stmts |
   | - work_mem (4MB+)|  | - work_mem (4MB+)|    | - work_mem (4MB+)|
   +------------------+  +------------------+    +------------------+
             ^ (fork từ tiến trình cha postmaster khi có client mới)
```

Mỗi khi một client mở mới một kết nối tới PostgreSQL, cả hai đầu phải đi qua đúng **6 chặng tốn kém**:
1. **TCP Handshake:** Tốn 1 round trip mạng.
2. **TLS Handshake:** Tốn thêm 1 round trip với TLS 1.3 (2 với TLS 1.2) cộng CPU trao đổi khoá. Mặc định client còn gửi gói `SSLRequest` chờ trả lời trước khi bắt tay TLS (thêm 1 round trip); từ **PostgreSQL 17**, tuỳ chọn `sslnegotiation=direct` cho phép vào thẳng TLS để cắt chặng này.
3. **Startup Message:** Gửi user, database và tham số phiên (`application_name`).
4. **Xác thực `scram-sha-256`** (mặc định từ **PostgreSQL 14+**): Trao đổi thêm 2 lượt mạng và chạy băm PBKDF2 mặc định **4.096 vòng** (cố ý tốn CPU để chống brute-force).
5. **`fork()` OS Process:** Tiến trình cha `postmaster` sinh ra một `backend process` mới, gắn vào Shared Memory và khởi tạo cấu trúc bộ nhớ riêng.
6. **Catalog Cache rỗng:** Tiến trình mới tinh chưa cache thông tin bảng/cột/hàm (`relcache`, `syscache`), nên vài câu SQL đầu tiên trên kết nối mới sẽ chạy chậm hơn bình thường.

Sơ đồ luồng dưới đây cho thấy HikariCP cắt gọn gần như toàn bộ 6 chặng trên như thế nào:

```flow
title: Mở connection mới mỗi request so với mượn từ HikariCP
actors: OrderService, HikariCP, PostgreSQL
note: Không có pool — trả trọn 6 chặng tốn kém ở mọi request
OrderService -> PostgreSQL: TCP + TLS + SCRAM Auth | Tốn nhiều round trip mạng và CPU băm mật khẩu.
PostgreSQL -> PostgreSQL: postmaster fork() backend process mới | Cấp RAM riêng; catalog cache ban đầu trống rỗng.
OrderService -> PostgreSQL: SELECT id, status FROM orders ... | Câu SQL thực chất chỉ chạy ~1 ms.
OrderService -> PostgreSQL: Đóng socket -> huỷ backend process | Request tiếp theo lại lặp lại từ con số 0!
note: Có HikariCP — tái sử dụng connection đã mở và ấm cache
OrderService -> HikariCP: dataSource.getConnection() | Mượn connection rảnh trong bộ nhớ JVM (~vài µs).
HikariCP --> OrderService: Trả về Connection Proxy có sẵn
OrderService -> PostgreSQL: SELECT id, status FROM orders ... | Gửi thẳng câu SQL, bỏ sạch chi phí bắt tay và fork.
OrderService -> HikariCP: conn.close() -> trả lại pool | Không đóng TCP thật; reset state và sẵn sàng cho request sau.
```

### 2.2 Vì sao tăng `max_connections` lên vài nghìn làm PostgreSQL chậm đi?

Mặc định `max_connections = 100` (chỉ đổi được khi **restart** PostgreSQL, và luôn có `superuser_reserved_connections = 3` giữ riêng cho quản trị viên đăng nhập cứu hộ khi ứng dụng làm cạn slot). Khi bạn cố tình tăng `max_connections` lên 3.000 và để các pod mở kín, ba nút thắt vật lý sẽ đánh gục hiệu năng:

1. **Cạn RAM và bóp nghẹt OS Page Cache:** Mỗi backend process dù đang `idle` vẫn ăn vài MB RAM riêng (càng sống lâu, catalog cache càng phình); khi chạy câu SQL có sort/hash, mỗi node trong đó lại xin thêm tới `work_mem`. Ba nghìn tiến trình ngốn hàng chục GB RAM — chính là phần RAM lẽ ra dùng làm OS Page Cache giữ dữ liệu nóng!
2. **Context Switch và tranh chấp khoá nội bộ (LWLock):** Khi hàng trăm tiến trình cùng tranh nhau 16 nhân CPU, nhân Linux phải liên tục chuyển ngữ cảnh (*context switch*), làm nguội CPU L1/L2 cache và gây tắc nghẽn tại các khoá bộ nhớ dùng chung bảo vệ `shared_buffers`.
3. **Chi phí chụp MVCC Snapshot (`ProcArray`):** Mỗi câu lệnh phải quét mảng tiến trình đang hoạt động để biết transaction nào chưa commit. Dù **PostgreSQL 14+** đã tối ưu đáng kể việc snapshot khi có nhiều connection `idle`, tổng chi phí bộ nhớ dùng chung và tranh chấp khi hàng trăm phiên cùng `active` vẫn tăng phi tuyến.

## 3. Giải phẫu 2 tầng Pool: HikariCP (Ứng dụng) và PgBouncer (Trung gian)

Hiểu vì sao không thể thả cửa connection vào PostgreSQL rồi, mục này mổ xẻ cách **HikariCP** vận hành trong JVM của Spring Boot, cách **PgBouncer** ghép hàng nghìn kết nối ở giữa, và lý do **Transaction Mode** lại dễ gây lỗi với `PreparedStatement` hay `SET`.

### 3.1 Bên trong HikariCP: mượn, trả, kiểm tra sống và vòng đời connection

Trong Spring Boot 3.x, **HikariCP** là connection pool mặc định nhờ thiết kế giảm thiểu khoá tối đa:

1. **Mượn connection (`getConnection()`):** Luồng tìm trước trong danh sách cục bộ theo luồng (*ThreadLocal bag* — các connection chính luồng đó vừa dùng), sau đó mới tìm ở danh sách dùng chung `ConcurrentBag` bằng phép nguyên tử CAS không cần lock.
2. **Kiểm tra còn sống:** Nếu connection đã rảnh lâu hơn **500 ms**, Hikari gọi `Connection.isValid()` trước khi giao; nếu chết thì loại bỏ và thay mới.
3. **Xếp hàng khi cạn pool:** Nếu mọi connection đang bận và đã chạm `maximum-pool-size`, luồng gọi sẽ ngủ chờ tối đa **`connection-timeout`** (mặc định **30 giây** — quá dài cho API web!) rồi mới ném `SQLTransientConnectionException`.
4. **Trả connection (`conn.close()`):** Hikari giao cho code của bạn một lớp **Proxy** bọc connection thật. Gọi `close()` (hoặc thoát khối `try-with-resources` / kết thúc `@Transactional`) **không đóng socket TCP**, mà Hikari reset lại trạng thái đã bị sửa (`autoCommit`, `readOnly`, isolation level, schema), **`ROLLBACK` mọi transaction dở dang**, rồi đặt lại vào pool. Nếu code tự gọi `getConnection()` mà quên `close()` ở nhánh exception, connection bị **rò rỉ (leak)** vĩnh viễn cho tới khi pool cạn sạch!
5. **Thay mới định kỳ (`max-lifetime`):** Mặc định **30 phút** (`1800000 ms`). Connection hết tuổi sẽ được đóng sạch lúc rảnh và mở mới để không bị NAT/Firewall/Load Balancer hay PgBouncer cắt ngang âm thầm. Quy tắc bắt buộc: `max-lifetime` phải **nhỏ hơn vài phút** so với mọi idle timeout ở phía mạng hoặc PgBouncer.

### 3.2 PgBouncer: kiến trúc Event-loop và 3 chế độ Pooling

**PgBouncer** là một proxy siêu nhẹ chạy bằng **một luồng đơn với vòng lặp sự kiện (*single-threaded event loop*)** — nhờ vậy nó có thể giữ **5.000+ kết nối client TCP** chỉ tốn vài chục MB RAM, nhưng đổi lại mỗi tiến trình PgBouncer chỉ tận dụng tối đa **1 nhân CPU** (nếu hệ thống bắn hàng trăm nghìn câu SQL cực ngắn/giây chạm trần 1 nhân, bạn có thể chạy nhiều tiến trình PgBouncer dùng chung cổng với `so_reuseport` hoặc đặt theo từng cụm service).

Bên trong PgBouncer quản lý song song hai hàng đợi kết nối tách biệt cho mỗi cặp `(database, user)`:

```text
  [ Phía Client (Pod Spring Boot) ]    [ Phía Server (PostgreSQL) ]
  +---------------------------------+  +----------------------------+
  | cl_active  : 1.200 đang mở      |  | sv_active : 60 chạy TX     |
  | cl_waiting :    35 đang xếp hàng|->| sv_idle   :  0 rảnh        |
  | (quá query_wait_timeout -> ngắt)|  | (default_pool_size = 60)   |
  +---------------------------------+  +----------------------------+
```

PgBouncer hỗ trợ **3 chế độ ghép kênh (`pool_mode`)**, khác nhau ở thời điểm nó thu hồi connection thật về pool:

| Chế độ (`pool_mode`) | Connection thật gắn với Client trong | Giữ được trạng thái phiên? | Mức tiết kiệm & Mục đích |
|---|---|---|---|
| **`session`** | Suốt thời gian client giữ kết nối (chạy `DISCARD ALL` khi client ngắt) | **Có** (100% tương thích) | **Thấp:** 1 client vẫn ăn 1 server connection; chỉ giảm chi phí bắt tay |
| **`transaction`** | Chỉ trong phạm vi **1 transaction** (`BEGIN` → `COMMIT`/`ROLLBACK`) | **Không** giữa các transaction | **Cao (chuẩn production):** hàng nghìn pod chia sẻ vài chục connection thật |
| **`statement`** | Chỉ trong **1 câu SQL đơn** | **Không** (cấm luôn transaction nhiều câu) | **Rất cao nhưng hiếm dùng:** chỉ hợp câu `SELECT` autocommit độc lập |

Hãy xem **Transaction Pooling** xoay vòng 2 connection thật phục vụ nhiều pod Spring Boot cùng lúc:

```flow
title: PgBouncer Transaction Pooling: 2 kết nối thật phục vụ nhiều pod
actors: Pod A, Pod B, PgBouncer, PostgreSQL
Pod A -> PgBouncer: BEGIN; UPDATE wallets ... | Pod A mở transaction.
PgBouncer -> PostgreSQL: Gán Server Conn #1 cho Pod A | Conn #1 dính chặt Pod A cho tới khi COMMIT/ROLLBACK.
Pod B -> PgBouncer: SELECT * FROM products WHERE id=9 | Câu autocommit = 1 transaction ngắn.
PgBouncer -> PostgreSQL: Gán Server Conn #2 cho Pod B
PostgreSQL --> PgBouncer: Trả sản phẩm #9 cho Pod B | Transaction của Pod B kết thúc -> Conn #2 về pool ngay!
PgBouncer --> Pod B: Trả kết quả
Pod A -> PgBouncer: COMMIT | Transaction của Pod A kết thúc.
PgBouncer -> PostgreSQL: COMMIT trên Conn #1 | Thu hồi Conn #1 về pool; cả 2 kết nối thật sẵn sàng cho pod khác!
```

### 3.3 Bẫy trạng thái phiên ở Transaction Mode: `PreparedStatement`, `SET LOCAL`, `LISTEN`

Vì ở **Transaction Mode**, Transaction #1 của Pod A có thể chạy trên **Server Conn #1**, nhưng sang Transaction #2 ngay sau đó PgBouncer lại gán **Server Conn #2** cho Pod A — mọi trạng thái bám vào phiên (*session-level state*) đều sẽ bị **gãy ngẫu nhiên**:

```text
  Pod A (Transaction Mode):
    Lệnh 1 (ngoài TX): SET timezone = 'Asia/Ho_Chi_Minh' -> Conn #1
    Lệnh 2 (TX sau)  : SELECT now()                      -> Conn #2!
    => Conn #2 vẫn UTC! Trạng thái SET rò sang client dùng Conn #1!

  Tương tự với PreparedStatement phía server:
    Lần 5 (PgJDBC): PREPARE S_1 AS SELECT ... -> đăng ký trên Conn #1
    Lần 6 (TX sau): EXECUTE S_1               -> đi vào Conn #2
    => LỖI: ERROR: prepared statement "S_1" does not exist!
```

Bảng xử lý triệt để 5 tính năng nhạy cảm khi chuyển sang PgBouncer Transaction Mode:

| Tính năng hay gãy ở Transaction Mode | Cách thay thế chuẩn Production |
|---|---|
| **`PreparedStatement` phía server** (`S_1 does not exist`) | Dùng **PgBouncer 1.21+** và bật `max_prepared_statements = 100` (theo dõi ở tầng giao thức); nếu dùng PgBouncer cũ hơn, thêm `prepareThreshold=0` vào URL PgJDBC để tắt server-side prepare. |
| **`SET work_mem / SET search_path`** ngoài transaction | Bắt buộc đưa vào bên trong transaction và dùng **`SET LOCAL`** (tự reset khi `COMMIT`/`ROLLBACK`). |
| **Advisory Lock cấp phiên** (`pg_advisory_lock`) | Đổi sang bản cấp transaction: **`pg_advisory_xact_lock`** (tự nhả khoá khi hết transaction). |
| **Bảng tạm (`CREATE TEMP TABLE`)** | Chỉ dùng bên trong 1 transaction kèm `ON COMMIT DROP`, hoặc chuyển sang CTE. |
| **`LISTEN` / `NOTIFY`** | Không thể chạy qua Transaction Mode; tách kết nối riêng cho listener trỏ thẳng PostgreSQL hoặc qua một pool `session` mode riêng. |

## 4. Công thức tính Pool Size và Triển khai thực tế với Spring Boot & PgBouncer

Mục này đưa ra cách tính số connection dựa trên toán học (Định luật Little) thay vì đoán mò, cung cấp bộ cấu hình hoàn chỉnh cho PgBouncer + Spring Boot 3.x và cách kiểm chứng trên thực tế.

### 4.1 Tính Pool Size khoa học: Định luật Little và Ngân sách toàn hệ thống

Đừng đoán pool size theo cảm tính ("đặt 20 cho thoải mái"). Hãy tính từ **hai đầu**: nhu cầu thật của 1 pod (Định luật Little) và trần chịu tải của máy chủ PostgreSQL.

**Bước 1 — Áp dụng Định luật Little (*Little's Law*):**

```text
Số connection bận trung bình = RPS × Thời gian giữ connection (giây)
```

- *Ví dụ 1:* Dịch vụ nhận **600 request/giây**, mỗi request giữ connection trung bình **20 ms** (`0,02 s`, đo từ lúc mượn tới lúc trả qua `hikaricp_connections_usage_seconds`): trung bình cả dịch vụ chỉ bận đúng `600 × 0,02 = 12` connection!
- *Ví dụ 2:* Dịch vụ `order-service` nhận **400 RPS** chia đều cho **20 pod** (mỗi pod 20 RPS, đỉnh 60 RPS), thời gian giữ p99 là **40 ms** (`0,04 s`): nhu cầu đỉnh của **1 pod** chỉ là `60 × 0,04 = 2,4` connection. Nhân hệ số an toàn 2–3 lần để chịu spike → **`maximum-pool-size = 8`** cho mỗi pod là quá dư dả!
- Ngược lại, nếu bạn để request gọi HTTP sang cổng thanh toán mất **2 giây** ngay bên trong `@Transactional`, nhu cầu lập tức vọt thành `600 × 2 = 1.200` connection — lúc này vấn đề nằm ở **thời gian giữ**, tuyệt đối không phải tăng pool!

**Bước 2 — Kiểm tra ngân sách toàn hệ thống (tính cả Rolling Deploy & Autoscale):**

```text
Máy chủ PostgreSQL: 16 nhân CPU, SSD
-> Câu SQL đồng thời hiệu quả (khởi điểm, cần đo): ~2–4 × 16 = 32–64

Tổng nhu cầu client của ShopNow (kể cả +25% pod lúc rolling deploy):
  order-service : 25 pod × 8 = 200
  7 service khác: 160 pod × 6 = 960
  Tổng client   : ~1.160 kết nối -> vượt xa 64!

Kiến trúc chốt với PgBouncer (Transaction Mode):
  - HikariCP mỗi pod : maximum-pool-size = 6–8 (nhỏ & fail-fast)
  - PgBouncer        : max_client_conn = 5000 | default_pool_size = 60
  - PostgreSQL       : max_connections = 200 (dư admin, replica, job)
```

### 4.2 Cấu hình PgBouncer (`pgbouncer.ini`) và Spring Boot 3.x (`HikariCP`)

Cấu hình PgBouncer 1.21+ hỗ trợ `PreparedStatement` ở Transaction Mode:

```ini
# /etc/pgbouncer/pgbouncer.ini
[databases]
shopnow = host=10.0.1.20 port=5432 dbname=shopnow

[pgbouncer]
listen_port = 6432
pool_mode = transaction            ; ghép kênh theo từng transaction
max_client_conn = 5000             ; chịu thoải mái hàng trăm pod + rolling deploy
default_pool_size = 60             ; số kết nối thật tới PostgreSQL cho mỗi cặp user/db
reserve_pool_size = 10             ; mở thêm tạm thời khi cl_waiting vượt reserve_pool_timeout
server_idle_timeout = 600
query_wait_timeout = 120           ; ngắt client nếu xếp hàng quá 120 s
max_prepared_statements = 100      ; PgBouncer 1.21+: bật hỗ trợ PreparedStatement
```

Cấu hình HikariCP phía Spring Boot 3.x — ưu tiên **pool cố định (`minimum-idle == maximum-pool-size`)**, **fail-fast (`connection-timeout: 2000`)** và gắn `ApplicationName` để truy vết dễ dàng:

```yaml
spring:
  datasource:
    # Nếu PgBouncer < 1.21, thêm &prepareThreshold=0 vào cuối URL
    url: jdbc:postgresql://pgbouncer:6432/shopnow?ApplicationName=order-service
    hikari:
      pool-name: order-service-pool
      maximum-pool-size: 8
      minimum-idle: 8                # pool cố định, không tốn thời gian mở mới lúc tải tăng
      connection-timeout: 2000       # chờ tối đa 2 s rồi lỗi sớm thay vì treo thread Tomcat
      max-lifetime: 1500000          # 25 phút (nhỏ hơn timeout mạng/PgBouncer vài phút)
      leak-detection-threshold: 10000 # ghi stack trace cảnh báo nếu giữ connection > 10 s
```

### 4.3 Quan sát từ DB (`pg_stat_activity`), PgBouncer (`SHOW POOLS`) và Kiểm thử Pool

Chẩn đoán sức khoẻ kết nối trực tiếp trên PostgreSQL bằng `pg_stat_activity`:

```sql
SELECT application_name, state, count(*) AS conns,
       max(now() - state_change) AS longest_in_state
FROM pg_stat_activity
WHERE datname = 'shopnow'
GROUP BY application_name, state
ORDER BY conns DESC;
```

```text
 application_name | state               | conns | longest
------------------+---------------------+-------+----------------
 order-service    | active              |     9 | 00:00:00.045
 order-service    | idle                |    45 | 00:02:11.120
 report-job       | idle in transaction |     4 | 00:04:32.890 !
```

Khi đi qua PgBouncer, truy cập console quản trị (`psql -p 6432 -U pgbouncer pgbouncer`) và chạy **`SHOW POOLS;`**:

```text
 db      | user        | cl_act | cl_wait | sv_act | sv_idl | maxwait
---------+-------------+--------+---------+--------+--------+--------
 shopnow | shopnow_api |   1200 |      35 |     60 |      0 |       2
```

Nhìn ngay bốn con số quyết định: `sv_active = 60` chạm trần `default_pool_size` (`sv_idle = 0`), có `cl_waiting = 35` client đang xếp hàng và người chờ lâu nhất đã đợi `2` giây (`maxwait`). Trước khi nghĩ tới tăng `default_pool_size`, **bắt buộc kiểm tra CPU và I/O của PostgreSQL**: nếu CPU database đã 90% thì tăng thêm connection thật chỉ làm mọi thứ sập nhanh hơn!

**Viết test tái hiện bẫy Pool Deadlock khi lồng `REQUIRES_NEW` (JUnit 5 + Testcontainers):**

Một lỗi kinh điển trong Spring là method `@Transactional` bên ngoài đang giữ 1 connection, rồi gọi một method `@Transactional(propagation = REQUIRES_NEW)` bên trong đòi mượn **thêm 1 connection thứ hai** cùng lúc. Nếu pool có size = 2 và 2 request chạy song song, cả 2 luồng đều giữ 1 connection và chờ connection thứ 2 → **deadlock ngay tại tầng HikariCP** (PostgreSQL không hề thấy deadlock nào vì vòng chờ nằm trong JVM!). Đoạn test dưới đây chứng minh chính xác hiện tượng này:

```java
@Testcontainers
class HikariPoolDeadlockIT {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void nestedConnectionsExhaustSmallPoolAndThrowTimeout() throws Exception {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(pg.getJdbcUrl());
        cfg.setUsername(pg.getUsername());
        cfg.setPassword(pg.getPassword());
        cfg.setMaximumPoolSize(2);
        cfg.setConnectionTimeout(500); // fail nhanh sau 500 ms

        try (HikariDataSource ds = new HikariDataSource(cfg);
             ExecutorService exec = Executors.newFixedThreadPool(2)) {
            CountDownLatch bothHoldFirst = new CountDownLatch(2);
            Callable<Void> task = () -> {
                try (Connection outer = ds.getConnection()) { // giữ conn #1
                    bothHoldFirst.countDown();
                    bothHoldFirst.await();
                    try (Connection inner = ds.getConnection()) { // đòi conn #2 -> deadlock!
                        return null;
                    }
                }
            };
            Future<Void> f1 = exec.submit(task);
            Future<Void> f2 = exec.submit(task);

            assertThatThrownBy(() -> { f1.get(); f2.get(); })
                .hasRootCauseInstanceOf(SQLTransientConnectionException.class);
        }
    }
}
```

Nếu ứng dụng bắt buộc phải có luồng giữ 2 connection lồng nhau, kích thước pool tối thiểu để tránh deadlock phải là `số_luồng × (số_conn_mỗi_request − 1) + 1` — nhưng thiết kế tốt hơn nhiều là **tách logic `REQUIRES_NEW` ra khỏi phạm vi transaction ngoài** (ví dụ chạy qua `@TransactionalEventListener(phase = AFTER_COMMIT)`).

## 5. Bẫy thường gặp và sự cố

### 5.1 Cạn `max_connections` lúc Rolling Deploy và sai lầm tăng `max_connections`

- **Triệu chứng:** Hệ thống chạy êm cả ngày, cứ tới lúc deploy phiên bản mới hoặc Kubernetes autoscale lên thêm pod là văng `FATAL: sorry, too many clients already`. Tăng `max_connections` lên vài nghìn thì hết lỗi kết nối nhưng CPU tăng vọt và query chậm đều.
- **Nguyên nhân:** Quên cộng phần pod dôi dư lúc rolling deploy (`maxSurge`) và autoscale vào ngân sách `tổng pod × maximum-pool-size`; còn việc tăng `max_connections` mở cửa cho quá nhiều OS process tranh RAM, CPU và LWLock.
- **Cách phát hiện:** Biểu đồ `SELECT count(*) FROM pg_stat_activity` chạm trần `max_connections` trùng đúng khung giờ deploy.
- **Cách sửa:** Tính ngân sách theo **số pod tối đa**, giữ `maximum-pool-size` nhỏ theo Định luật Little, và chèn **PgBouncer (Transaction Mode)** khi tổng nhu cầu vượt quá vùng tối ưu của database.

### 5.2 Pool Deadlock (`REQUIRES_NEW`) và Rò rỉ Connection (Leak)

- **Triệu chứng:** Ứng dụng văng `HikariPool - Connection is not available, request timed out` và `hikaricp_connections_pending > 0` kéo dài, trong khi CPU của PostgreSQL chỉ ở mức 5% (gần như nhàn rỗi).
- **Nguyên nhân:** Hoặc một nhánh code thủ công gọi `dataSource.getConnection()` mà quên đóng trong `try-with-resources` khi gặp exception (connection leak); hoặc hai transaction lồng nhau (`REQUIRES_NEW`) tạo vòng chờ connection ngay bên trong HikariCP.
- **Cách phát hiện:** Bật `leak-detection-threshold` (ví dụ `10000 ms`) để Hikari in chính xác stack trace dòng code giữ connection quá lâu; theo dõi `hikaricp_connections_active == max` trong khi DB rảnh.
- **Cách sửa:** Luôn dùng `try-with-resources` hoặc `JdbcClient`/`JdbcTemplate`/`@Transactional` để Spring tự quản lý đóng trả; loại bỏ việc mượn lồng 2 connection trong cùng một request.

### 5.3 Lỗi ngẫu nhiên ở PgBouncer Transaction Mode (`PreparedStatement`, `SET`, Lock)

- **Triệu chứng:** Sau khi đặt PgBouncer Transaction Mode vào giữa, ứng dụng thỉnh thoảng ném `ERROR: prepared statement "S_1" does not exist`, múi giờ `SET timezone` lúc đúng lúc sai, hoặc `pg_advisory_lock` không nhả.
- **Nguyên nhân:** Các câu lệnh khác transaction của cùng một client được PgBouncer phân bổ sang các backend connection thật khác nhau.
- **Cách phát hiện:** Tìm chuỗi `prepared statement` trong log lỗi ứng dụng; rà soát codebase tìm các lệnh `SET` không có `LOCAL`, `CREATE TEMP TABLE`, `pg_advisory_lock`, `LISTEN`.
- **Cách sửa:** Nâng lên **PgBouncer 1.21+** với `max_prepared_statements > 0` (hoặc đặt `prepareThreshold=0` trên PgJDBC bản cũ); chuyển sang `SET LOCAL`, `pg_advisory_xact_lock`, và tách kết nối riêng cho `LISTEN`.

### 5.4 Hiệu ứng Domino: một truy vấn chậm hoặc `idle in transaction` đánh sập mọi API

- **Triệu chứng:** Một câu báo cáo đột ngột chậm gấp 50 lần (hoặc một API gọi thanh toán HTTP bên trong `@Transactional`), chỉ 2 phút sau **mọi endpoint khác không hề chạm tới bảng đó** cũng đồng loạt lỗi `connection-timeout`.
- **Nguyên nhân:** Theo Định luật Little, khi thời gian giữ connection tăng 50 lần, nhóm traffic đó nuốt trọn toàn bộ pool dùng chung khiến các API khoẻ mạnh phải xếp hàng chờ rồi timeout dây chuyền. Với `idle in transaction`, connection thật bên PostgreSQL (kể cả qua PgBouncer!) vẫn bị khoá chặt suốt thời gian app đang chờ HTTP ngoài.
- **Cách phát hiện:** `hikaricp_connections_usage_seconds` tăng vọt cùng `hikaricp_connections_pending > 0`; `pg_stat_activity` hiện hàng loạt phiên `active` lâu hoặc `idle in transaction`.
- **Cách sửa:** Không tăng pool một cách mù quáng (sẽ dồn thêm tải đánh gục DB). Hãy cắt nguồn giữ ngay lập tức bằng hai ngưỡng bảo vệ bắt buộc trên PostgreSQL — **`statement_timeout`** và **`idle_in_transaction_session_timeout`**, đưa mọi lời gọi HTTP/gRPC ra ngoài `@Transactional`, sửa truy vấn chậm và tách pool riêng cho workload báo cáo/batch nặng để khoanh vùng bán kính ảnh hưởng (*blast radius*).

:::pitfall Để `idle in transaction` giữ connection thật qua PgBouncer
Nhiều dev lầm tưởng có PgBouncer là an tâm giữ transaction mở lâu. Thực tế hoàn toàn ngược lại: ở Transaction Mode, PgBouncer **chỉ thu hồi được connection thật sau khi có `COMMIT` hoặc `ROLLBACK`**. Một hàm `@Transactional` gọi HTTP mất 10 giây sẽ khoá chết 1 connection thật trong 60 slot quý giá của cả công ty suốt 10 giây, kèm cả khoá dòng và MVCC snapshot cản `VACUUM`. Luôn đặt `idle_in_transaction_session_timeout = '15s'` ở tầng PostgreSQL!
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mỗi kiến trúc pooling là một sự đánh đổi giữa **độ đơn giản vận hành**, **mức chia sẻ kết nối** và **khả năng hỗ trợ tính năng phiên**:

| Phương án Pooling | Ưu điểm chính | Nhược điểm / Giới hạn | Phù hợp nhất khi |
|---|---|---|---|
| **Không dùng pool** (mở mỗi request) | Không cần cấu hình thêm | Tốn TCP/TLS/SCRAM/`fork` ở mọi request; vỡ DB ở tải cao | Script chạy 1 lần, CLI migration |
| **Chỉ HikariCP ở ứng dụng** | Siêu nhanh, tích hợp sẵn Spring Boot, hỗ trợ 100% tính năng phiên | Tổng kết nối = `số pod × pool`; dễ chạm trần `max_connections` khi scale | Vài service, tổng pod tối đa × pool nhỏ hơn nhiều so với giới hạn DB |
| **HikariCP + PgBouncer (Transaction Mode)** | Hàng nghìn pod chia sẻ vài chục kết nối thật; chịu tốt rolling deploy, autoscale, serverless | Thêm 1 thành phần hạ tầng cần HA; phải tuân thủ quy tắc Transaction Mode (`SET LOCAL`, PG1.21+ prepared stmt) | Hệ thống nhiều microservice/pod, Kubernetes autoscale, AWS Lambda/serverless |
| **Cloud Managed Proxy** (AWS RDS Proxy...) | Tự quản lý HA, hỗ trợ failover nhanh, không phải tự vận hành PgBouncer | Tốn thêm chi phí cloud; vẫn có hiện tượng "pinning" khi dính trạng thái phiên | Hệ thống chạy trọn trên AWS RDS/Aurora muốn giảm công vận hành |

**Khi nào KHÔNG cần (hoặc KHÔNG dùng) PgBouncer Transaction Mode:**
- **Hệ thống nhỏ / Modular Monolith ít pod:** Nếu bạn chỉ chạy 4–10 pod Spring Boot với `maximum-pool-size = 10` (tổng kể cả lúc deploy chỉ ~120 connection trên máy chủ DB đủ khoẻ), chỉ cần **HikariCP** là đủ — đừng thêm PgBouncer sớm chỉ để tăng độ phức tạp và thêm một hop mạng không cần thiết.
- **Worker chuyên dùng `LISTEN/NOTIFY` hoặc tạo bảng tạm sống qua nhiều transaction:** Transaction Mode sẽ phá vỡ các tính năng này; hãy cho worker đó dùng một kênh kết nối riêng đi thẳng PostgreSQL hoặc qua chế độ `session` pooling.

Cây quyết định nhanh khi thiết kế kết nối cho hệ thống Spring Boot + PostgreSQL:

```text
Tính Tổng Conn = (Số pod tối đa lúc autoscale + deploy) × Pool/pod
  |-- Tổng Conn <= ngưỡng an toàn của DB (thường < 100–200)?
  |     +--> Chỉ dùng HikariCP trên từng pod (nhỏ, fail-fast)
  +-- Tổng Conn vượt ngưỡng DB (nhiều service/pod hoặc serverless)?
        +--> Thêm PgBouncer (hoặc RDS Proxy) ở giữa:
              |-- API thông thường --> pool_mode = transaction
              |                        (1.21+ max_prepared_statements)
              +-- Worker LISTEN/temp -> Tách session mode / nối thẳng
```

## 7. Checklist khi Review PR & Vận hành Connection Pool

- **Đã gắn `ApplicationName` và đặt `connection-timeout` ngắn (2–5 s) trong HikariCP chưa?** Giúp nhận diện service trong `pg_stat_activity` và fail-fast thay vì treo cả dàn thread web.
- **`max-lifetime` của HikariCP có nhỏ hơn idle timeout của PgBouncer/NAT/Firewall không?** Giữ khoảng đệm tối thiểu vài phút để tránh lỗi `Connection has been closed` bất ngờ.
- **Có gọi HTTP, gửi Kafka chờ sync, hay xử lý file nặng bên trong `@Transactional` không?** Kiểm tra kỹ để tránh `idle in transaction` và cạn pool dây chuyền; đảm bảo DB đã bật `idle_in_transaction_session_timeout` và `statement_timeout`.
- **Có lồng `@Transactional(propagation = REQUIRES_NEW)` trong luồng tải cao không?** Tránh nguy cơ **Pool Deadlock** ngay trong JVM; cân nhắc đẩy tác vụ phụ ra sau `AFTER_COMMIT`.
- **Đã giám sát đủ 3 tầng metric chưa?** Phía app: `hikaricp_connections_pending`, `hikaricp_connections_usage_seconds`, `hikaricp_connections_acquire_seconds`; phía PgBouncer: `cl_waiting`, `sv_active`, `maxwait` từ `SHOW POOLS`; phía DB: `pg_stat_activity` phân nhóm theo `state`.

## 8. Góc phỏng vấn

:::interview "Vì sao cần connection pool? Tăng `max_connections` của PostgreSQL lên vài nghìn có phải cách giải quyết khi thiếu connection không, và PgBouncer giải quyết bài toán gì?"
Đi từ bản chất vật lý của PostgreSQL lên kiến trúc 2 tầng pool:

1. **Chi phí 1 connection PostgreSQL:** Mở kết nối mới tốn 6 chặng (TCP, TLS, Startup, xác thực `scram-sha-256` 4.096 vòng PBKDF2, `postmaster` **`fork()` 1 OS process độc lập** với RAM riêng + catalog cache rỗng). **Connection Pool** (như HikariCP) mở sẵn và tái sử dụng để bỏ toàn bộ chi phí này khỏi từng request.
2. **Vì sao tăng `max_connections` là phản tác dụng:** Mô hình **process-per-connection** khiến hàng nghìn kết nối ngốn sạch RAM (ăn vào OS Page Cache + `work_mem`), gây **CPU context switch**, tranh chấp khoá bộ nhớ dùng chung (`LWLock`) và tăng chi phí MVCC snapshot. Một máy chủ DB chỉ chạy hiệu quả khoảng `2–4 × số nhân CPU` truy vấn đồng thời — số còn lại cần **xếp hàng ngoài DB**.
3. **Vai trò của PgBouncer:** Tổng kết nối ứng dụng = `số pod tối đa (tính cả rolling deploy + autoscale) × pool/pod`. Khi có hàng trăm pod, tổng này dễ lên hàng nghìn. **PgBouncer ở chế độ `transaction` pooling** dùng event-loop nhẹ nhận hàng nghìn kết nối từ các pod rồi ghép vào vài chục kết nối thật tới PostgreSQL (mỗi kết nối thật chỉ gắn với client trong phạm vi 1 transaction).

**Follow-up hay gặp:**
- *"Khi chuyển sang PgBouncer Transaction Mode, tính năng nào của PostgreSQL/Java bị ảnh hưởng và bạn xử lý thế nào?"* → Mọi trạng thái cấp phiên sẽ hỏng vì các transaction liên tiếp của cùng 1 client có thể đi qua các backend connection khác nhau: `PreparedStatement` báo `"S_1" does not exist` (xử lý bằng **PgBouncer 1.21+ `max_prepared_statements`** hoặc PgJDBC `prepareThreshold=0`), `SET` ngoài transaction (đổi sang **`SET LOCAL`**), `pg_advisory_lock` (đổi sang **`pg_advisory_xact_lock`**), bảng tạm (`ON COMMIT DROP`) và `LISTEN/NOTIFY` (tách sang session mode hoặc nối thẳng).
- *"Tính kích thước HikariCP cho mỗi pod bằng công thức nào?"* → Áp dụng **Định luật Little**: `Connections bận trung bình = RPS × Thời gian giữ connection`. Ví dụ 600 RPS × 20 ms = 12 connection bận trung bình toàn service; chia theo số pod và nhân hệ số an toàn 2–3 cho đỉnh tải (thường chỉ cần **6–10 connection/pod**), rồi đối chiếu tổng toàn cụm với trần của DB/PgBouncer.

**Bị trừ điểm:** Đề xuất tăng `max_connections` lên 3.000 để sửa `too many clients`; nhầm `connection.close()` trên HikariCP là đóng socket TCP thật; hoặc không biết tác động của Transaction Mode lên `PreparedStatement` và `SET`.
:::

:::interview "Trên production, metric `hikaricp_connections_pending` tăng cao kéo dài và API timeout hàng loạt, nhưng CPU của PostgreSQL chỉ ở mức 10%. Bạn điều tra và xử lý thế nào?"
Đây là dấu hiệu kinh điển của việc **connection đang bị giữ lâu mà không chạy SQL**, chứ không phải database quá tải:

1. **Điều tra 3 nguyên nhân hàng đầu:**
   - **Giữ transaction mở khi chờ việc ngoài (`idle in transaction`):** Soi `pg_stat_activity` thấy nhiều phiên ở trạng thái `idle in transaction` lâu (ví dụ code `@Transactional` đi gọi HTTP sang payment gateway bị chậm), cùng với `hikaricp_connections_usage_seconds` tăng đột biến.
   - **Connection Leak (rò rỉ):** Một đường xử lý lỗi mở connection thủ công nhưng không trả về pool; bật `leak-detection-threshold` của HikariCP để lấy stack trace thủ phạm.
   - **Pool Deadlock nội bộ JVM:** Các luồng đang giữ connection ngoài và cùng chờ mượn thêm connection trong (ví dụ `@Transactional(REQUIRES_NEW)` lồng nhau) khiến mọi luồng tự khoá lẫn nhau mà phía PostgreSQL hoàn toàn không thấy lock nào.
2. **Xử lý tức thời và triệt để:** Đặt `idle_in_transaction_session_timeout` và `statement_timeout` trên PostgreSQL để cắt ngay nguồn giữ treo; đưa lời gọi mạng ra ngoài `@Transactional`; bỏ gọi lồng `REQUIRES_NEW` (hoặc đẩy sang `AFTER_COMMIT`); và tách riêng pool cho các job nặng để chặn hiệu ứng domino sang API cốt lõi.

**Follow-up hay gặp:**
- *"Nếu tình huống ngược lại: `hikaricp_connections_pending` cao VÀ CPU database đang 100% do một câu SQL đột nhiên chậm gấp 50 lần, tăng kích thước pool có cứu được không?"* → Không, thậm chí làm sập nhanh hơn vì nhồi thêm truy vấn đồng thời vào database đang quá tải. Phải cắt/giới hạn truy vấn chậm (`statement_timeout`, kill query), sửa plan/index của nó, và sau đó tách pool riêng để cô lập bán kính ảnh hưởng.

**Bị trừ điểm:** Phản xạ đầu tiên là tăng `maximum-pool-size` hay rút ngắn `connection-timeout` (chỉ biến chờ thành lỗi chứ không giải quyết gốc rễ) mà không kiểm tra `idle in transaction` và `hikaricp_connections_usage_seconds`.
:::

## Key takeaways

- PostgreSQL dùng mô hình process-per-connection; mở mới tốn TCP/TLS/SCRAM/`fork`, còn quá nhiều tiến trình làm cạn RAM, tăng context switch và tranh chấp.
- Không tăng `max_connections` để chữa `too many clients`; số truy vấn chạy đồng thời hiệu quả trên DB chỉ cỡ vài lần số nhân CPU, phần dư phải xếp hàng ở pool.
- Định cỡ pool theo Định luật Little (`RPS × thời gian giữ`) và tính tổng ngân sách cho số pod tối đa (kể cả lúc rolling deploy và autoscale).
- HikariCP + PgBouncer Transaction Mode cho phép nghìn pod dùng chung vài chục kết nối thật, nhưng phải dùng `SET LOCAL` và cấu hình `PreparedStatement`.
- Giữ transaction ngắn, tránh lồng `REQUIRES_NEW` gây pool deadlock, bật `idle_in_transaction_session_timeout` và theo dõi `pg_stat_activity`, `SHOW POOLS`.
