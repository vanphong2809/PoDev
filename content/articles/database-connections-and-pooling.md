---
id: art-database-connections-and-pooling
slug: database-connections-and-pooling
title: "Connection và connection pool: max_connections, pool ở ứng dụng và PgBouncer"
summary: "Một connection database tốn những gì, vì sao PostgreSQL giới hạn số connection, connection pool ở ứng dụng hoạt động ra sao, khi nào cần PgBouncer và các chế độ session/transaction pooling."
topic: database
subtopic: "Connection"
level: intermediate
readTimeMin: 23
tags: [connection, connection-pool, max-connections, pgbouncer, hikaricp, postgresql]
updatedAt: 2026-11-13
relatedQuestions: [q-database-20]
relatedArticles: [database-transactions-acid, spring-boot-production, database-jdbc-basics, database-users-permissions]
---

Mọi câu SQL đều đi qua một **connection**. Với PostgreSQL, mỗi connection là một tiến trình riêng trên máy chủ database, tốn bộ nhớ và CPU ngay cả khi không làm gì. Khi số service và số pod tăng, connection trở thành tài nguyên khan hiếm: lỗi `too many clients already` lúc deploy, database chậm đi vì quá nhiều connection, hay request treo chờ connection dù database còn khoẻ. Bài này giải thích connection tốn gì và cách dùng pool ở ứng dụng và PgBouncer để chia sẻ chúng.

## 1. Tổng quan: connection và pooling là gì và tại sao cần

Mục này trả lời: mở một connection tốn gì, vì sao phải dùng lại, và có những tầng pool nào.

### 1.1 Vấn đề cần giải quyết

Hệ thống **ShopNow** có 8 service, mỗi service 10–20 pod, cùng dùng một PostgreSQL. Ba sự cố:

- Một service cũ mở connection mới cho **mỗi request** rồi đóng lại. Ở 800 request/giây, CPU database dành phần đáng kể cho việc tạo và huỷ tiến trình; latency mỗi request tăng thêm vài mili giây chỉ để kết nối.
- Mỗi pod có pool 20 connection; 150 pod là 3.000 connection. Database đặt `max_connections = 500`. Lúc deploy rolling, pod mới không kết nối được: `FATAL: sorry, too many clients already`.
- Đội nâng `max_connections` lên 3.000. Database chạy **chậm hơn**, dù phần lớn connection đang rảnh.

### 1.2 Connection và connection pool là gì

**Connection** là một phiên làm việc giữa ứng dụng và database: một kết nối TCP (thường kèm TLS), đã xác thực, gắn với một **tiến trình backend** trên máy chủ PostgreSQL. Mọi trạng thái của phiên (transaction đang mở, biến `SET`, prepared statement, bảng tạm) gắn với connection đó.

**Connection pool** là một tập connection được mở sẵn và **dùng lại**: ứng dụng mượn một connection, chạy truy vấn hoặc transaction, rồi trả lại thay vì đóng. Có hai tầng pool phổ biến:

- **Pool trong ứng dụng** (HikariCP trong Java): mỗi tiến trình ứng dụng giữ vài connection.
- **Pool đứng trước database** (PgBouncer): nhiều ứng dụng kết nối tới PgBouncer, PgBouncer chia sẻ một số ít connection thật tới PostgreSQL.

Hình dung tổng đài của một công ty: mỗi đường dây thật (connection) tốn tiền thuê bao hằng tháng dù không ai gọi. Thay vì mỗi nhân viên một đường dây riêng, công ty có một tổng đài (pool) với vài chục đường dây; ai cần gọi thì mượn một đường, gọi xong trả lại. Phép so sánh dừng ở chỗ: với database, một "cuộc gọi" có thể là cả một transaction, và trong lúc đó đường dây không thể chia cho ai khác.

```text
 Không pool:    request -> mở connection (TCP+TLS+auth+tạo tiến trình) -> SQL -> đóng
 Pool ứng dụng: request -> mượn connection có sẵn -> SQL -> trả lại

 150 pod x pool 20 ----------------------------> PostgreSQL (3.000 tiến trình)
 150 pod x pool 20 --> PgBouncer (300 kết nối thật) --> PostgreSQL (300 tiến trình)
```

### 1.3 Dùng để làm gì

- **Bỏ chi phí mở connection** khỏi mỗi request.
- **Giới hạn số câu lệnh đồng thời** tới database ở mức nó xử lý tốt.
- **Chia sẻ connection** giữa rất nhiều pod, service, job (PgBouncer).
- **Bảo vệ database khi tải tăng đột ngột**: request chờ ở pool thay vì dồn hết vào database.

### 1.4 Vì sao dùng pool (và các tầng khác nhau)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Mở connection mỗi request | Đơn giản | Tốn vài mili giây và tài nguyên database mỗi lần | Script chạy một lần |
| **Pool trong ứng dụng** (HikariCP) | Nhanh, tích hợp sẵn | Tổng connection = số pod × kích thước pool | Số pod vừa phải |
| **PgBouncer** | Chia ít connection thật cho rất nhiều client | Thêm một thành phần; chế độ transaction hạn chế tính năng theo phiên | Nhiều service, nhiều pod, autoscale, serverless |
| Proxy của cloud (RDS Proxy...) | Quản lý sẵn | Chi phí, hạn chế tương tự PgBouncer | Đang dùng dịch vụ cloud tương ứng |

**Khi nào chưa cần PgBouncer:** tổng connection của mọi pod (kể cả lúc deploy và autoscale) vẫn thấp hơn nhiều so với khả năng của database.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid).

- **Mục 2**: thuật ngữ (backend process, `max_connections`, session/transaction pooling...).
- **Mục 3**: mở một connection tốn gì; vì sao nhiều connection làm database chậm; PgBouncer chia sẻ connection thế nào.
- **Mục 4**: tính kích thước pool cho ShopNow, cấu hình PgBouncer.
- **Mục 5–6**: các bẫy; chọn tầng pool.
- **Mục 7**: theo dõi connection trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn tính được tổng connection của hệ thống, giải thích được vì sao tăng `max_connections` không phải lời giải, và biết khi nào cần PgBouncer.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Backend process** | Tiến trình PostgreSQL phục vụ một connection | Mỗi connection một tiến trình |
| **`max_connections`** | Số connection tối đa PostgreSQL chấp nhận (mặc định 100) | `max_connections = 500` |
| **Connection pool** | Tập connection mở sẵn, mượn và trả | HikariCP `maximum-pool-size = 10` |
| **Session pooling** | PgBouncer gán một connection thật cho client suốt phiên | Giống không có pool về tính năng |
| **Transaction pooling** | PgBouncer gán connection thật cho client chỉ trong một transaction | Chia sẻ tốt nhất |
| **Session state** | Trạng thái gắn với connection: `SET`, bảng tạm, advisory lock, `LISTEN` | `SET search_path` |
| **Idle connection** | Connection mở nhưng không chạy gì | Pool giữ sẵn |
| **Idle in transaction** | Connection đang trong transaction nhưng không chạy câu lệnh | Ứng dụng mở transaction rồi đi gọi HTTP |

**Mô hình tư duy:** database chỉ xử lý **hiệu quả** một số lượng câu lệnh đồng thời nhất định (cỡ vài lần số nhân CPU). Connection vượt quá con số đó không làm database làm được nhiều việc hơn, chỉ làm các việc chen nhau. Pool là cách **xếp hàng ở phía ứng dụng** thay vì để database tự chen chúc.

## 3. Cơ chế hoạt động

Mục này đi qua chi phí của một connection, vì sao quá nhiều connection có hại, và cách PgBouncer chia sẻ connection.

### 3.1 Mở một connection tốn gì

Sơ đồ dưới đây so sánh một request mở connection mới với một request mượn từ pool. Bấm từng bước để thấy các chặng mà pool bỏ qua.

```flow
title: Mở connection mới so với mượn từ pool
actors: OrderService, HikariCP, PostgreSQL
note: Không có pool: mỗi request tự mở connection
OrderService -> PostgreSQL: TCP connect + TLS handshake | Vài round trip mạng trước khi gửi được câu SQL nào.
PostgreSQL -> PostgreSQL: xác thực, tạo backend process mới | Postmaster fork một tiến trình mới, nạp cấu hình, cấp bộ nhớ.
OrderService -> PostgreSQL: SELECT ... | Câu SQL thật chỉ chạy 1 ms.
OrderService -> PostgreSQL: đóng connection | Tiến trình bị huỷ; request sau lặp lại từ đầu.
note: Có pool: connection đã được mở sẵn lúc khởi động
OrderService -> HikariCP: getConnection() | Mượn connection rảnh trong pool, mất vài micro giây.
HikariCP --> OrderService: connection có sẵn
OrderService -> PostgreSQL: SELECT ... | Chỉ còn chi phí của câu SQL.
OrderService -> HikariCP: close() = trả lại pool | Connection không đóng thật, sẵn sàng cho request sau.
```

Chi phí mở một connection mới thường từ vài mili giây trở lên (số liệu minh hoạ, phụ thuộc mạng, TLS và cơ chế xác thực), lớn hơn cả nhiều câu truy vấn đơn giản. Ở 800 request/giây, đó là 800 lần tạo và huỷ tiến trình mỗi giây trên máy chủ database.

Tách nhỏ các chặng của một lần mở connection tới PostgreSQL:

1. **TCP handshake:** một round trip.
2. **TLS:** thêm một round trip với TLS 1.3 (hai với TLS 1.2), cộng chi phí trao đổi khoá trên CPU cả hai phía. Theo mặc định client còn gửi một gói `SSLRequest` và chờ trả lời trước khi bắt đầu TLS, tốn thêm một round trip; PostgreSQL 17 cho phép bắt đầu TLS trực tiếp (`sslnegotiation=direct`) để bỏ bước này.
3. **Startup message:** client gửi tên user, database, các tham số phiên (`application_name`...).
4. **Xác thực:** với `scram-sha-256` (mặc định từ PostgreSQL 14), client và server trao đổi thêm hai lượt; phía client phải băm mật khẩu hàng nghìn vòng (4.096 vòng PBKDF2 theo mặc định) nên tốn CPU có chủ đích.
5. **Tạo tiến trình:** tiến trình chính (postmaster) `fork` một backend mới; backend nạp cấu hình, gắn vào bộ nhớ dùng chung.
6. **Cache rỗng:** backend mới chưa có cache về catalog (thông tin bảng, cột, hàm, kế hoạch đã chuẩn bị). Vài câu lệnh đầu tiên trên connection mới chậm hơn bình thường vì phải tra catalog.

Bỏ qua cả sáu chặng là lợi ích chính của pool. Chặng 6 cũng giải thích vì sao pool nên giữ connection sống đủ lâu (`max-lifetime` hàng chục phút) thay vì liên tục thay mới.

### 3.2 Vì sao quá nhiều connection làm database chậm

Mỗi connection của PostgreSQL là một tiến trình. Khi có hàng nghìn connection:

1. **Bộ nhớ**: mỗi tiến trình tốn bộ nhớ riêng (vài MB khi rảnh, nhiều hơn khi chạy truy vấn có sắp xếp, hash dùng `work_mem`). Hàng nghìn tiến trình lấy mất RAM lẽ ra dùng cho cache dữ liệu.
2. **Tranh chấp**: khi nhiều connection cùng chạy, chúng tranh CPU, tranh các khoá nội bộ và bộ đệm dùng chung; mỗi câu lệnh chậm đi.
3. **Chi phí kiểm tra snapshot**: với MVCC, mỗi câu lệnh phải xác định transaction nào đang chạy; nhiều connection làm việc này tốn hơn (PostgreSQL 14 đã cải thiện đáng kể, nhưng chi phí vẫn tăng theo số connection).

Đó là lý do nâng `max_connections` lên 3.000 làm database chậm hơn ở mục 1.1: vấn đề không phải "thiếu chỗ", mà là quá nhiều người cùng chen vào. Số câu lệnh **thật sự chạy đồng thời** nên được giữ ở mức vừa với CPU và disk; phần còn lại nên **chờ trong pool**.

**Cần bao nhiêu connection: định luật Little.** Số connection đang bận trung bình bằng **số request mỗi giây nhân với thời gian mỗi request giữ connection**. `order-service` nhận 400 request/giây, mỗi request giữ connection trung bình 15 ms (tính từ lúc mượn tới lúc trả, gồm cả thời gian ứng dụng xử lý giữa các câu lệnh trong transaction): 400 × 0,015 = **6 connection** bận trung bình trên toàn bộ dịch vụ. Chia cho 20 pod, mỗi pod cần chưa tới một connection trung bình; pool 10 mỗi pod đã dư nhiều lần để chịu đỉnh tải. Ngược lại, nếu mỗi request giữ connection 2 giây vì gọi API thanh toán bên trong transaction, nhu cầu thành 800 connection: vấn đề nằm ở thời gian giữ, không phải ở kích thước pool.

`max_connections` của PostgreSQL chỉ thay đổi được khi khởi động lại, và một phần bộ nhớ dùng chung được cấp theo con số này ngay cả khi không dùng hết. Ba connection (`superuser_reserved_connections`, mặc định 3) luôn được giữ riêng cho superuser để quản trị viên vẫn vào được khi ứng dụng đã dùng hết chỗ.

### 3.3 PgBouncer chia sẻ connection thế nào

PgBouncer là một proxy nhẹ đứng giữa ứng dụng và PostgreSQL. Ứng dụng kết nối tới PgBouncer như thể nó là PostgreSQL. Ở chế độ **transaction pooling**, PgBouncer chỉ gán một connection thật cho client trong thời gian **một transaction**:

```flow
title: PgBouncer transaction pooling: 2 connection thật phục vụ 3 client
actors: Pod A, Pod B, PgBouncer, PostgreSQL
Pod A -> PgBouncer: BEGIN; UPDATE inventory ... | Pod A bắt đầu transaction.
PgBouncer -> PostgreSQL: gán connection thật #1 cho Pod A | Connection #1 thuộc Pod A cho tới khi transaction kết thúc.
Pod B -> PgBouncer: SELECT ... (autocommit) | Pod B chạy một câu lệnh độc lập.
PgBouncer -> PostgreSQL: gán connection thật #2 cho Pod B
PostgreSQL --> PgBouncer: kết quả cho Pod B | Câu lệnh xong, connection #2 trả về pool của PgBouncer ngay.
Pod A -> PgBouncer: COMMIT | Transaction của Pod A kết thúc.
PgBouncer -> PgBouncer: connection #1 trở lại pool | Hai connection thật lại sẵn sàng cho bất kỳ client nào.
note: Hàng trăm pod giữ connection tới PgBouncer, nhưng PostgreSQL chỉ thấy vài chục connection thật đang làm việc
```

Cái giá của transaction pooling: các câu lệnh **ngoài transaction** của cùng một client có thể chạy trên **các connection thật khác nhau**. Mọi thứ gắn với phiên sẽ không còn đúng: `SET` ngoài transaction, bảng tạm sống qua nhiều transaction, advisory lock cấp phiên, `LISTEN/NOTIFY`, và prepared statement phía server (PgBouncer từ 1.21 hỗ trợ prepared statement ở mức giao thức khi bật `max_prepared_statements`).

So sánh ba chế độ của PgBouncer:

| Chế độ | Connection thật được gán trong | Giữ được trạng thái phiên | Mức chia sẻ |
|---|---|---|---|
| `session` | Suốt thời gian client kết nối | Có (PgBouncer chạy `DISCARD ALL` khi client rời đi) | Thấp: chỉ đỡ chi phí mở connection |
| `transaction` | Một transaction | Không | Cao: phổ biến nhất |
| `statement` | Một câu lệnh | Không, và cấm transaction nhiều câu | Cao nhất, ít dùng |

Khi mọi connection thật đều bận, client mới **xếp hàng trong PgBouncer** (thấy ở cột `cl_waiting` của `SHOW POOLS`), không bị từ chối ngay; chờ quá `query_wait_timeout` (mặc định 120 giây) thì bị ngắt. Hàng đợi này chính là nơi "phần còn lại chờ" như mục 3.2 mô tả: đặt ở PgBouncer, nó không tốn tiến trình nào trên database.

PgBouncer xử lý mọi client bằng **một luồng** dùng vòng lặp sự kiện, nên một tiến trình PgBouncer dùng tối đa một nhân CPU. Hệ thống rất nhiều câu lệnh nhỏ có thể chạm giới hạn này; khi đó chạy nhiều tiến trình PgBouncer cùng cổng (tuỳ chọn `so_reuseport`) hoặc đặt PgBouncer cạnh từng nhóm ứng dụng.

### 3.4 Bên trong pool của ứng dụng (HikariCP)

Pool trong ứng dụng Spring Boot mặc định là HikariCP. Một lần mượn và trả connection diễn ra như sau (rút gọn):

1. **Mượn:** luồng gọi `getConnection()`. Hikari thử trước các connection mà chính luồng này vừa dùng (danh sách cục bộ theo luồng), rồi tới danh sách chung; tìm được connection rảnh thì đánh dấu đang dùng bằng một phép so sánh-và-đổi nguyên tử, không cần khoá.
2. **Kiểm tra sống:** nếu connection đã rảnh lâu hơn 500 ms, Hikari kiểm tra nó còn dùng được (`Connection.isValid()`, một round trip) trước khi giao; connection chết bị loại và thay mới.
3. **Không còn connection rảnh:** nếu pool chưa đạt `maximum-pool-size`, một luồng nền mở thêm connection; luồng gọi **chờ** tối đa `connection-timeout` (mặc định 30 giây) rồi nhận `SQLTransientConnectionException`.
4. **Trả:** `close()` trên connection thực ra trả nó về pool. Hikari khôi phục các thuộc tính đã bị đổi (autocommit, isolation level, read-only, schema) và **rollback** nếu còn transaction chưa kết thúc, để người mượn sau nhận một connection sạch.
5. **Thay mới định kỳ:** connection sống quá `max-lifetime` (mặc định 30 phút) bị đóng khi rảnh và thay bằng connection mới, để không bị firewall, load balancer hay database cắt ngang một cách âm thầm. Giá trị này nên nhỏ hơn mọi timeout phía hạ tầng vài phút.

Hệ quả: cạn pool biểu hiện ở ứng dụng là các luồng **chờ** ở bước 3, chứ không phải lỗi từ database. Metric `hikaricp_connections_pending` (số luồng đang chờ) lớn hơn 0 kéo dài là tín hiệu cần nhìn; kèm `hikaricp_connections_usage_seconds` (thời gian giữ connection) để biết nguyên nhân là thiếu connection hay giữ connection quá lâu.

## 4. Sử dụng trong thực tế

Phần này tính toán và cấu hình connection cho ShopNow.

### 4.1 Tính tổng connection từ phía database

Bắt đầu từ khả năng của database, không phải từ nhu cầu của từng pod:

```text
Máy chủ database: 16 nhân CPU, SSD
Số câu lệnh chạy đồng thời hiệu quả (điểm khởi đầu, cần đo): khoảng 2-4 x số nhân = 32-64

Không PgBouncer:
  order-service: 20 pod x 10 = 200   (+25% khi deploy rolling = 250)
  7 service khác: 130 pod x 5 = 650
  Tổng ~900 connection -> quá nhiều so với 32-64 câu lệnh đồng thời hiệu quả

Có PgBouncer (transaction pooling):
  Các pod kết nối tới PgBouncer (giữ nhiều connection client, rất rẻ)
  PgBouncer -> PostgreSQL: default_pool_size = 60 cho database shopnow
```

Pool trong ứng dụng vẫn cần (để không mở connection tới PgBouncer mỗi request), nhưng giờ con số tổng không còn trực tiếp đè lên PostgreSQL.

### 4.2 Cấu hình PgBouncer

Đoạn cấu hình dưới đây cho PgBouncer ở chế độ transaction pooling. Để ý `default_pool_size` (connection thật tới PostgreSQL) nhỏ hơn rất nhiều so với `max_client_conn` (client kết nối tới PgBouncer).

```text
[databases]
shopnow = host=10.0.1.20 port=5432 dbname=shopnow

[pgbouncer]
listen_port = 6432
pool_mode = transaction            ; gán connection thật theo từng transaction
max_client_conn = 5000             ; số client (pod) được kết nối tới PgBouncer
default_pool_size = 60             ; số connection thật tới PostgreSQL cho mỗi cặp user/database
reserve_pool_size = 10             ; dự phòng khi tải tăng đột ngột
server_idle_timeout = 600
max_prepared_statements = 100      ; PgBouncer 1.21+: hỗ trợ prepared statement ở transaction mode
```

Ứng dụng đổi chuỗi kết nối sang cổng của PgBouncer (`6432`). Với driver JDBC của PostgreSQL trên PgBouncer bản cũ (chưa hỗ trợ prepared statement), thêm `prepareThreshold=0` vào URL để driver không dùng prepared statement phía server.

### 4.3 Pool trong ứng dụng

Pool trong ứng dụng nên **nhỏ** và **lỗi nhanh** khi cạn, để request không treo dây chuyền:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://pgbouncer:6432/shopnow
    hikari:
      maximum-pool-size: 10        # nhỏ: nhu cầu thật = RPS x thời gian giữ connection
      minimum-idle: 10
      connection-timeout: 2000     # chờ tối đa 2 s rồi báo lỗi thay vì treo
      max-lifetime: 1500000        # nhỏ hơn timeout phía PgBouncer/proxy mạng
```

Chi tiết cấu hình HikariCP và chẩn đoán cạn pool phía ứng dụng nằm ở bài Spring Boot production.

### 4.4 Quan sát connection từ phía database và PgBouncer

Đặt `ApplicationName` trong URL JDBC của từng service (`jdbc:postgresql://pgbouncer:6432/shopnow?ApplicationName=order-service`) để biết connection nào thuộc service nào. Rồi đếm theo service và trạng thái:

```sql
SELECT application_name, state, count(*)
FROM pg_stat_activity
WHERE datname = 'shopnow'
GROUP BY application_name, state
ORDER BY count(*) DESC;
```

```text
 application_name | state               | count
------------------+---------------------+-------
 order-service    | idle                |   180
 order-service    | active              |     9
 report-job       | idle in transaction |     4
 order-service    | idle in transaction |     2
```

Đọc kết quả: 180 connection `idle` của `order-service` là connection pool đang chờ sẵn (bình thường nếu không có PgBouncer, nhưng là dấu hiệu pool quá lớn); chỉ 9 đang thật sự chạy. `idle in transaction` là connection đang giữ transaction mở mà không làm gì, cần tìm nguyên nhân (bài Transaction và ACID, mục 4.5). Lưu ý: qua PgBouncer ở transaction pooling, `application_name` trên connection thật là của client dùng nó gần nhất, nên con số theo service chỉ mang tính tham khảo; khi đó nhìn số liệu của PgBouncer.

PgBouncer có console quản trị qua chính giao thức PostgreSQL (`psql -p 6432 -U pgbouncer pgbouncer`):

```text
pgbouncer=# SHOW POOLS;
 database | user        | cl_active | cl_waiting | sv_active | sv_idle | maxwait
----------+-------------+-----------+------------+-----------+---------+---------
 shopnow  | shopnow_api |      1200 |         35 |        60 |       0 |       2
```

`sv_active = 60` bằng `default_pool_size` và `sv_idle = 0`: mọi connection thật đều bận; `cl_waiting = 35` client đang xếp hàng, người chờ lâu nhất đã chờ 2 giây (`maxwait`). Trước khi tăng `default_pool_size`, kiểm tra database có còn dư CPU không: nếu CPU đã bão hoà thì thêm connection chỉ làm mọi câu lệnh chậm hơn, và việc cần làm là tối ưu truy vấn chậm hoặc giảm thời gian giữ connection.

### 4.5 Chọn kích thước pool cho mỗi pod

Áp dụng định luật Little (mục 3.2) với số liệu đo được, không đoán:

1. **Đo thời gian giữ connection** từ metric `hikaricp_connections_usage_seconds` (p99), ví dụ 40 ms.
2. **Lấy tải đỉnh của một pod**, ví dụ 60 request/giây, mỗi request mượn connection một lần.
3. **Nhu cầu đỉnh** = 60 × 0,04 = 2,4 connection. Nhân hệ số an toàn 2–3 cho đợt tăng đột biến: khoảng **6–8**.
4. **Kiểm tra tổng** = số pod tối đa (kể cả lúc deploy rolling và autoscale) × kích thước pool, so với `max_client_conn` của PgBouncer, hoặc với `max_connections` nếu không có PgBouncer.

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 8
      minimum-idle: 8                 # pool cố định: tránh mở connection mới đúng lúc tải tăng
      connection-timeout: 2000
      max-lifetime: 1500000           # 25 phút
      pool-name: order-service-pool   # tên xuất hiện trong metric và log
```

Kiểm chứng bằng load test ở tải đỉnh dự kiến: `hikaricp_connections_pending` phải gần 0, p99 thời gian mượn connection (`hikaricp_connections_acquire_seconds`) dưới vài mili giây. Nếu số luồng chờ tăng mà database còn rảnh, pool quá nhỏ; nếu database đã bão hoà, tăng pool không giúp gì.

Một lỗi cấu hình hay gặp: **request cần nhiều hơn một connection cùng lúc** (ví dụ một method mở transaction mới với `REQUIRES_NEW` trong khi transaction ngoài vẫn giữ connection). Khi mọi luồng đều đang giữ một connection và chờ connection thứ hai, pool bị **tắc vĩnh viễn** cho tới khi hết `connection-timeout`. Kích thước pool tối thiểu khi đó phải là `số luồng × (số connection mỗi request − 1) + 1`; tốt hơn là sửa code để mỗi request chỉ giữ một connection tại một thời điểm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ xuất hiện khi hệ thống lớn lên.

### 5.1 Tổng connection vượt `max_connections` khi deploy

- **Triệu chứng:** `FATAL: sorry, too many clients already` trong lúc deploy rolling hoặc autoscale.
- **Nguyên nhân:** pod cũ và pod mới cùng giữ pool trong một khoảng; hoặc autoscale tăng số pod.
- **Cách phát hiện:** `SELECT count(*) FROM pg_stat_activity` theo thời gian, so với `max_connections`.
- **Cách sửa:** tính pool theo số pod tối đa (kể cả lúc deploy); dùng PgBouncer khi số pod lớn.

### 5.2 Tăng `max_connections` để chữa cháy

- **Triệu chứng:** hết lỗi kết nối nhưng database chậm hơn, RAM cạn.
- **Nguyên nhân:** quá nhiều tiến trình tranh tài nguyên.
- **Cách sửa:** giữ `max_connections` vừa phải; xếp hàng ở pool hoặc PgBouncer.

### 5.3 Dùng tính năng theo phiên qua transaction pooling

- **Triệu chứng:** lỗi ngẫu nhiên: prepared statement "does not exist", `SET` lúc có lúc không, advisory lock không đúng.
- **Nguyên nhân:** câu lệnh của cùng một client chạy trên các connection thật khác nhau.
- **Cách sửa:** đặt mọi thứ cần trạng thái vào **trong** một transaction (`SET LOCAL`, `pg_advisory_xact_lock`), dùng PgBouncer hỗ trợ prepared statement hoặc tắt prepared statement phía server; dùng session pooling hoặc kết nối thẳng cho job cần `LISTEN`.

:::pitfall Idle in transaction giữ connection thật
Ứng dụng mở transaction rồi đi gọi HTTP hoặc chờ người dùng: connection thật (kể cả qua PgBouncer) bị giữ suốt thời gian đó, cùng các khoá và snapshot. Vài chục session như vậy đủ làm cạn pool thật. Đặt `idle_in_transaction_session_timeout` trên PostgreSQL và giữ transaction ngắn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn chế độ của PgBouncer:**

| Chế độ | Gán connection thật | Tính năng theo phiên | Mức chia sẻ |
|---|---|---|---|
| Session | Suốt phiên client | Đầy đủ | Thấp (giống không pool) |
| **Transaction** | Trong một transaction | Hạn chế (`SET` ngoài transaction, `LISTEN`, bảng tạm...) | Cao, phổ biến nhất |
| Statement | Mỗi câu lệnh | Không cho transaction nhiều câu | Cao nhất, ít dùng |

**Cần PgBouncer hay không:**

| Tình huống | Gợi ý |
|---|---|
| Vài service, tổng connection dưới khả năng database | Pool trong ứng dụng là đủ |
| Nhiều service và pod, autoscale, deploy rolling thường xuyên | PgBouncer transaction pooling |
| Serverless (mỗi lần gọi một tiến trình mới) | Bắt buộc có pooler phía trước database |
| Job dài cần tính năng theo phiên (`LISTEN`) | Kết nối thẳng hoặc session pooling cho job đó |

## 7. Vận hành production

Các truy vấn và metric giúp thấy tình trạng connection:

```sql
SELECT state, count(*) AS connections,
       max(now() - state_change) AS longest_in_state
FROM pg_stat_activity
WHERE datname = 'shopnow'
GROUP BY state
ORDER BY connections DESC;
```

- **`state = 'active'`**: số câu lệnh đang chạy thật; so với số nhân CPU.
- **`state = 'idle'`**: connection rảnh trong pool; nhiều quá là pool lớn quá.
- **`state = 'idle in transaction'`**: dấu hiệu ứng dụng giữ transaction trong lúc làm việc khác.
- **PgBouncer**: `SHOW POOLS;` cho số client đang chờ (`cl_waiting`); client chờ kéo dài nghĩa là `default_pool_size` nhỏ so với tải hoặc transaction quá dài.
- **Ứng dụng**: `hikaricp.connections.pending`, `hikaricp.connections.timeout`.

## 8. Góc phỏng vấn

Câu hỏi connection pool kiểm tra bạn có nhìn được toàn hệ thống (nhiều pod, một database) không.

:::interview "Vì sao cần connection pool? max_connections và PgBouncer giải quyết vấn đề gì?"
Mở connection tốn round trip TCP/TLS, xác thực, và với PostgreSQL là một tiến trình mới; pool dùng lại connection. PostgreSQL mỗi connection một tiến trình, nhiều connection tốn RAM và gây tranh chấp; số câu lệnh đồng thời hiệu quả chỉ cỡ vài lần số nhân CPU. Tổng connection = số pod × pool, phải tính cả lúc deploy. PgBouncer transaction pooling chia ít connection thật cho rất nhiều client, đổi lại hạn chế tính năng theo phiên. Bị trừ điểm: "tăng `max_connections` lên là xong".
:::

## Key takeaways

- Mỗi connection PostgreSQL là một tiến trình; mở mới tốn round trip, xác thực và tạo tiến trình.
- Quá nhiều connection làm database chậm hơn vì tranh RAM, CPU và khoá nội bộ; tăng `max_connections` không phải lời giải.
- Tổng connection = số pod × kích thước pool, tính cả lúc deploy rolling và autoscale.
- PgBouncer transaction pooling chia ít connection thật cho nhiều client; tính năng theo phiên phải nằm trong transaction.
- Theo dõi `pg_stat_activity` theo trạng thái; `idle in transaction` kéo dài là dấu hiệu transaction giữ quá lâu.
