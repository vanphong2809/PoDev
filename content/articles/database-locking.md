---
id: art-database-locking
slug: database-locking
title: "Khoá trong database: row lock, SELECT FOR UPDATE, deadlock và optimistic locking"
summary: "Giải phẫu cơ chế khoá PostgreSQL từ tuple header (xmax + infomask) và 8 mức table lock, luồng SELECT FOR UPDATE / SKIP LOCKED / NOWAIT, cơ chế phát hiện deadlock (40P01) và chọn giữa Pessimistic với Optimistic Locking."
topic: database
subtopic: "Locking"
level: intermediate
readTimeMin: 31
tags: [locking, row-lock, select-for-update, skip-locked, deadlock, optimistic-locking]
updatedAt: 2026-12-19
relatedQuestions: [q-database-17, q-database-18, q-database-19]
relatedArticles: [database-transactions-acid, database-mvcc, database-isolation-levels, database-zero-downtime-migration, database-upsert-batch-writes]
---

Trong đợt flash sale, hai khách hàng cùng bấm mua chiếc tai nghe cuối cùng: cả hai transaction cùng đọc thấy tồn kho bằng 1 rồi cùng ghi về 0, kết quả là bán vượt kho. **Khoá (lock)** là cơ chế database bắt các transaction chạm vào cùng dữ liệu phải đi lần lượt, nhưng dùng sai khoá lại là nguyên nhân số một gây treo request, lỗi `deadlock detected` ngẫu nhiên và những cú `ALTER TABLE` làm đứng hình toàn bộ hệ thống. Nắm rõ khoá nằm ở đâu bên trong PostgreSQL và cách phòng tránh vòng chờ giúp bạn tự tin thiết kế mọi luồng ghi đồng thời chịu tải cao.

*(Đã vững cơ bản về `FOR UPDATE` và `OptimisticLockException`? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng tới Mục 2–3 để xem bố cục lưu trữ row lock, 8 mức table lock, cơ chế deadlock detector và Mục 4 cho code JPA + retry + test.)*

## 1. Tổng quan: bài toán và bản chất của Khoá trong Database

Mục này giải thích vì sao các lỗi tranh chấp dữ liệu chỉ bùng nổ khi nhiều request chạy song song, và khoá phối hợp với MVCC như thế nào.

### 1.1 Vấn đề thực tế trong đợt Flash Sale

Ba sự cố thực tế tại **ShopNow** khi lưu lượng tăng gấp 10 lần trong giờ mở bán:

- **Bán vượt tồn kho:** Kho chỉ còn **1.000** chiếc tai nghe, nhưng cuối buổi hệ thống ghi nhận **1.024** đơn thành công (số liệu minh hoạ). Code cũ chạy `SELECT qty`, kiểm tra `qty > 0` trong Java rồi mới chạy `UPDATE inventory SET qty = newQty`.
- **Gửi trùng email 3 lần:** Job gửi email xác nhận chạy trên 4 pod Spring Boot, mỗi pod đều chạy `SELECT ... FROM email_outbox WHERE sent_at IS NULL LIMIT 10`. Cả 4 pod vớ cùng 10 dòng và gửi cho khách 3–4 email giống hệt nhau.
- **Lỗi `deadlock detected` ngẫu nhiên:** Khách An đặt giỏ gồm `[SKU 101, SKU 205]` cùng lúc khách Bình đặt `[SKU 205, SKU 101]`. Hai đơn trừ kho theo đúng thứ tự trong giỏ hàng và tự khoá chéo nhau.

### 1.2 Khoá là gì và ranh giới với MVCC

**Khoá (lock)** là cơ chế điều phối quyền truy cập đồng thời vào một dòng (row lock) hoặc cả bảng (table lock). Khi Transaction A đang giữ một khoá, mọi Transaction B yêu cầu thao tác **xung đột** với khoá đó buộc phải đứng chờ cho tới khi A kết thúc.

Hai quy tắc cốt lõi bạn cần ghim chặt khi làm việc với PostgreSQL:

1. **Khoá được giữ tới tận lúc `COMMIT` hoặc `ROLLBACK`**, hoàn toàn **không** nhả khi câu lệnh `UPDATE` chạy xong. Transaction càng dài, hàng đợi chờ khoá càng lớn.
2. **Đọc thường không lấy khoá dòng:** Nhờ [MVCC](database-mvcc), câu `SELECT` thông thường đọc bản snapshot đã commit nên không lấy row lock và không bị chặn bởi `UPDATE`/`DELETE`. Khoá dòng chỉ sinh ra khi **ghi** (`UPDATE`, `DELETE`) hoặc khi bạn chủ động đọc có khoá (`SELECT ... FOR UPDATE` / `FOR SHARE`).

```text
Tx A: UPDATE inventory SET qty=qty-1 WHERE id=101 -> khoá dòng 101
Tx B: UPDATE inventory SET qty=qty-1 WHERE id=101 -> CHỜ (xung đột)
Tx C: UPDATE inventory SET qty=qty-1 WHERE id=205 -> chạy (khác dòng)
Tx D: SELECT qty FROM inventory WHERE id=101      -> chạy ngay (MVCC)
Tx A: COMMIT -> nhả khoá dòng 101 -> Tx B được đánh thức chạy tiếp
```

## 2. Giải phẫu hệ thống khoá PostgreSQL: Row Lock, Table Lock và Advisory Lock

Mục này mở nắp bên trong PostgreSQL để trả lời ba câu hỏi kỹ thuật: khoá dòng thực chất được lưu ở đâu mà không tốn RAM, 8 mức khoá bảng xếp hàng ra sao, và khi nào cần dùng Advisory Lock.

### 2.1 Row-level Lock lưu ngay trong Tuple Header (`xmax` + `infomask`)

Khác với nhiều hệ quản trị CSDL giữ một bảng băm (hash table) chứa toàn bộ row lock trên RAM, **PostgreSQL không lưu row lock trong bộ nhớ chung**. Thay vào đó, khi Transaction A (`xid = 501`) khoá dòng `product_id = 101`, PostgreSQL ghi thẳng mã `501` vào trường `t_xmax` và bật cờ mức khoá trong `t_infomask` ngay trên **Header của Tuple** đó trong Heap Page:

```text
Heap Page 0 - Tuple dòng product_id = 101 (đang bị Tx A giữ khoá):
+--------------------------------------------------------------------+
| Tuple Header:                                                      |
|   t_xmin = 480 | t_xmax = 501 (Tx A) | t_infomask = LOCK_ONLY      |
|                                        + FOR_UPDATE                |
| Data: product_id = 101, qty = 1                                    |
+--------------------------------------------------------------------+
                               ^
                               | Tx B (pid 4321) đọc thấy t_xmax = 501
                               | đang chạy -> không sửa được!
                               |
   [ RAM: Lock Table (pg_locks) ]
   +-----------------------------------------------------------------+
   | Tx A (xid 501): giữ ExclusiveLock trên chính transactionid 501  |
   | Tx B (pid 4321): ĐỨNG CHỜ ShareLock trên transactionid 501      |
   +-----------------------------------------------------------------+
```

Thiết kế này đem lại hai hệ quả cực kỳ quan trọng cho kiến trúc hệ thống:

- **Không giới hạn số dòng khoá và KHÔNG có Lock Escalation:** Dù một transaction khoá 5 triệu dòng, RAM của bảng khoá chung hầu như không tăng, nên PostgreSQL **không bao giờ** tự nâng khoá dòng lên khoá cả bảng (*lock escalation*) như SQL Server.
- **Tối ưu khoá chia sẻ bằng 4 mức Row Lock và MultiXact:** PostgreSQL chia khoá dòng thành **4 mức** từ mạnh tới yếu để giảm xung đột không cần thiết (đặc biệt với khoá ngoại):

| Mức khoá dòng | Câu lệnh kích hoạt | Chặn các mức nào? |
|---|---|---|
| **`FOR UPDATE`** | `DELETE`, `UPDATE` sửa cột PK/UNIQUE, `SELECT ... FOR UPDATE` | Chặn **tất cả** 4 mức |
| **`FOR NO KEY UPDATE`** | `UPDATE` thường (không sửa cột khoá được FK trỏ tới) | Chặn `FOR UPDATE`, `FOR NO KEY UPDATE`, `FOR SHARE` *(không chặn `FOR KEY SHARE`!)* |
| **`FOR SHARE`** | `SELECT ... FOR SHARE` (nhiều bên cùng giữ được) | Chặn `FOR UPDATE` và `FOR NO KEY UPDATE` |
| **`FOR KEY SHARE`** | Tự động lấy trên dòng bảng cha khi `INSERT`/`UPDATE` dòng con có FK | Chỉ chặn `FOR UPDATE` |

Nhờ cặp `FOR NO KEY UPDATE` và `FOR KEY SHARE`, khi khách hàng đặt đơn (`INSERT INTO order_lines` lấy `FOR KEY SHARE` trên bảng `products`), nó hoàn toàn **không bị chặn** bởi luồng đang chạy `UPDATE products SET price = ...` (chỉ lấy `FOR NO KEY UPDATE`). Khi nhiều transaction cùng giữ khoá chia sẻ trên một dòng, PostgreSQL cất danh sách các `xid` đó vào cấu trúc **MultiXact ID** (lưu ý nếu một dòng cha quá nóng bị hàng nghìn transaction đồng thời tham chiếu FK, MultiXact có thể phình và làm chậm đọc).

*Khác biệt lớn với MySQL 8 InnoDB:* InnoDB không lưu khoá trong tuple mà giữ trên RAM và **khoá các bản ghi trên cây B+Tree Index** (ở Repeatable Read mặc định còn khoá luôn khoảng trống giữa các khoá — **Gap Lock / Next-Key Lock** — để chặn phantom). Do đó trên InnoDB, một câu `UPDATE ... WHERE status = 'NEW'` **không có index trên `status`** sẽ quét và khoá toàn bộ các bản ghi nó duyệt qua — tương đương khoá cứng cả bảng!

### 2.2 Tám mức Table-level Lock và bẫy "Hàng đợi khoá" của DDL

Mọi câu lệnh SQL, bên cạnh row lock (nếu có), luôn lấy một trong **8 mức khoá bảng** trong PostgreSQL:

```text
Mức mạnh tăng dần của 8 Table Lock (PostgreSQL 16+):
  1. ACCESS SHARE           <- SELECT (chỉ xung đột với mức 8)
  2. ROW SHARE              <- SELECT ... FOR UPDATE / FOR SHARE
  3. ROW EXCLUSIVE          <- INSERT, UPDATE, DELETE (chặn mức 5..8)
  4. SHARE UPDATE EXCLUSIVE <- VACUUM, ANALYZE, CREATE INDEX CONC.
  5. SHARE                  <- CREATE INDEX (thường -> chặn mọi ghi!)
  6. SHARE ROW EXCLUSIVE    <- CREATE TRIGGER, một số ALTER TABLE
  7. EXCLUSIVE              <- REFRESH MATERIALIZED VIEW CONCURRENTLY
  8. ACCESS EXCLUSIVE      <- ALTER TABLE, DROP, TRUNCATE, VACUUM FULL
                               (CHẶN MỌI THỨ, KỂ CẢ SELECT!)
```

Bẫy chết người trên production đến từ cơ chế **Hàng đợi khoá (Lock Queue)** của PostgreSQL: các yêu cầu khoá bảng được cấp theo thứ tự đến trước phục vụ trước để tránh DDL bị đói khoá vĩnh viễn:

```text
Hàng đợi Lock trên bảng orders:
  [Tx 1: Báo cáo SELECT 5 phút]  --> Đang giữ ACCESS SHARE (mức 1)
  [Tx 2: ALTER TABLE ADD COLUMN] --> Đứng CHỜ ACCESS EXCLUSIVE (mức 8)
  [Tx 3..500: API SELECT mới]    --> XẾP HÀNG SAU Tx 2 -> TREO HẾT!
```

Chỉ cần một truy vấn báo cáo đang chạy 5 phút trên bảng `orders`, lệnh `ALTER TABLE` của bạn không chỉ tự chờ mà còn **chặn đứng toàn bộ 500 request `SELECT`/`INSERT` mới tới sau**, làm cạn sạch HikariCP chỉ trong vài giây!

Cách phòng ngừa duy nhất: đặt **`lock_timeout`** trước mọi lệnh DDL (ví dụ `SET lock_timeout = '3s'`). Nếu quá 3 giây chưa lấy được khoá, câu `ALTER TABLE` tự huỷ với lỗi `55P03` (`lock_not_available`) và thoát khỏi hàng đợi để toàn bộ traffic phía sau đi tiếp (xem thêm bài [Migration không downtime](database-zero-downtime-migration)). Lưu ý `lock_timeout` chỉ đếm thời gian **chờ khoá**, khác với `statement_timeout` đếm toàn bộ thời gian thực thi.

### 2.3 Advisory Lock: khoá theo tên do ứng dụng tự đặt

Khi bạn cần khoá một tài nguyên logic không gắn với dòng cụ thể (ví dụ "chỉ 1 pod được chạy job đối soát lúc 2 giờ sáng", hay "chỉ 1 request tạo hoá đơn cho đơn 5001"), PostgreSQL cung cấp **Advisory Lock** theo một khoá `bigint` (hoặc cặp 2 số `int`) do ứng dụng tự quy ước:

- **`pg_advisory_xact_lock(key)`:** Chờ cho tới khi lấy được khoá; **tự động nhả** khi transaction kết thúc.
- **`pg_try_advisory_xact_lock(key)`:** Thử lấy khoá và trả về `true`/`false` ngay lập tức, không chờ; tự nhả hết transaction.
- **`pg_advisory_lock(key)` / `pg_advisory_unlock(key)`:** Khoá **theo phiên (session/connection)**, tồn tại xuyên qua nhiều transaction cho tới khi nhả tường minh hoặc đóng kết nối.

Trong ứng dụng Spring Boot chạy sau HikariCP hoặc PgBouncer (transaction pooling), **tuyệt đối tránh biến thể theo session** vì connection trả về pool mà quên `unlock` sẽ ôm khoá mãi mãi (hoặc lệnh `unlock` đi nhầm sang connection vật lý khác). Luôn dùng biến thể `_xact_`, và nhớ rằng advisory lock mang tính **tự nguyện** — code nào không gọi hàm lấy khoá thì không bị chặn.

## 3. Cơ chế thực thi: `FOR UPDATE`, `SKIP LOCKED`, Deadlock và Optimistic Locking

Mục này theo dõi trực tiếp dòng chảy theo thời gian của từng cơ chế chống ghi đè để bạn biết chính xác database làm gì ở mỗi mili giây.

### 3.1 `UPDATE` có điều kiện, `FOR UPDATE`, `NOWAIT` và `SKIP LOCKED`

Khi hai khách hàng cùng mua chiếc tai nghe cuối cùng (`qty = 1`), câu `UPDATE ... WHERE id = 101 AND qty >= 1` giải quyết gọn gàng như sau:

```flow
title: Hai transaction cùng trừ chiếc tai nghe cuối cùng bằng UPDATE nguyên tử
actors: Tx A (Khách 1), PostgreSQL, Tx B (Khách 2)
Tx A (Khách 1) -> PostgreSQL: UPDATE inventory SET qty = qty - 1 WHERE id=101 AND qty >= 1 | A tới trước, thấy qty=1 thoả điều kiện.
PostgreSQL --> Tx A (Khách 1): 1 dòng cập nhật (A giữ row lock dòng 101) | Ghi xid của A vào xmax dòng 101 tới hết transaction.
Tx B (Khách 2) -> PostgreSQL: UPDATE inventory SET qty = qty - 1 WHERE id=101 AND qty >= 1 | B chạm đúng dòng đang bị A khoá.
PostgreSQL -> PostgreSQL: B đứng chờ ShareLock trên transactionid của A | B bị chặn, không thể ghi đè.
Tx A (Khách 1) -> PostgreSQL: COMMIT | Nhả khoá; phiên bản mới nhất giờ có qty = 0.
PostgreSQL -> PostgreSQL: Đánh thức B, lần theo ctid đánh giá lại WHERE trên bản mới nhất | Cơ chế re-evaluation của Read Committed.
PostgreSQL --> Tx B (Khách 2): 0 dòng cập nhật! | qty=0 không thoả qty >= 1; app báo "Hết hàng", không bán vượt.
```

Nếu logic cần kiểm tra nhiều điều kiện phức tạp trên nhiều bảng trước khi ghi, bạn dùng **`SELECT ... FOR UPDATE`** để khoá trước các dòng liên quan rồi mới tính toán và `UPDATE`. Ba biến thể quan trọng đi kèm `FOR UPDATE`:

- **Mặc định (`FOR UPDATE`):** Gặp dòng đang bị khoá thì **đứng chờ** cho tới khi bên kia commit/rollback.
- **`FOR UPDATE NOWAIT`:** Gặp dòng đang bị khoá thì **trả lỗi ngay lập tức** (`SQLSTATE 55P03`) thay vì chờ — rất hợp cho thao tác người dùng cần phản hồi tức thì ("Đơn hàng đang được nhân viên khác xử lý").
- **`FOR UPDATE SKIP LOCKED`:** **Bỏ qua** các dòng đang bị transaction khác khoá và lấy những dòng rảnh kế tiếp — vũ khí lý tưởng để xây **Job Queue / Outbox Worker** ngay trên PostgreSQL:

```flow
title: Hai worker lấy batch email bằng FOR UPDATE SKIP LOCKED
actors: Worker 1, PostgreSQL, Worker 2
Worker 1 -> PostgreSQL: BEGIN; SELECT id ... WHERE sent_at IS NULL ORDER BY id LIMIT 10 FOR UPDATE SKIP LOCKED
PostgreSQL --> Worker 1: Trả về & khoá job 1–10 | Dòng 1–10 được gắn xmax của Worker 1.
Worker 2 -> PostgreSQL: BEGIN; SELECT id ... WHERE sent_at IS NULL ORDER BY id LIMIT 10 FOR UPDATE SKIP LOCKED
PostgreSQL --> Worker 2: Trả về & khoá job 11–20 | Bỏ qua dòng 1–10 đang khoá: không chờ, không trùng!
Worker 1 -> PostgreSQL: UPDATE email_outbox SET sent_at = now() WHERE id IN (1..10); COMMIT | Đánh dấu xong và nhả khoá.
note: Nếu Worker 1 chết giữa chừng, DB tự rollback và nhả khoá để worker khác nhận lại job 1–10
```

*Lưu ý sống còn khi dùng `SKIP LOCKED` cho job chạy lâu:* Đừng bao giờ giữ transaction `FOR UPDATE SKIP LOCKED` mở suốt 10 phút trong lúc gửi email hay gọi API ngoài (sẽ cạn connection pool và chặn VACUUM!). Thay vào đó, mở transaction ngắn vài mili giây chỉ để claim job và gán cột `locked_until = now() + interval '5 min', worker_id = ?` rồi `COMMIT`; sau đó xử lý job **bên ngoài transaction**; xong thì mở transaction ngắn thứ hai đánh dấu `sent_at = now()`. Một job bị worker chết giữa chừng sẽ hết hạn `locked_until` và được worker khác nhặt lại — do đó phía nhận (email/webhook) cần xử lý **idempotent**. Nhớ tạo partial index `ON email_outbox (id) WHERE sent_at IS NULL` để query claim luôn đi qua index siêu nhanh.

### 3.2 Deadlock: vòng chờ khép kín và bộ phát hiện `deadlock_timeout`

**Deadlock** xảy ra khi hai (hoặc nhiều) transaction mỗi bên đang giữ một khoá và cùng đứng chờ khoá của bên kia tạo thành vòng khép kín:

```flow
title: Deadlock khi hai đơn trừ kho theo thứ tự giỏ hàng ngược nhau
actors: Tx A (An), PostgreSQL, Tx B (Bình)
Tx A (An) -> PostgreSQL: UPDATE inventory SET qty=qty-1 WHERE id=101 | A giữ khoá dòng 101.
Tx B (Bình) -> PostgreSQL: UPDATE inventory SET qty=qty-1 WHERE id=205 | B giữ khoá dòng 205.
Tx A (An) -> PostgreSQL: UPDATE inventory SET qty=qty-1 WHERE id=205 | Dòng 205 bị B giữ -> A chờ B.
Tx B (Bình) -> PostgreSQL: UPDATE inventory SET qty=qty-1 WHERE id=101 | Dòng 101 bị A giữ -> B chờ A (khép vòng!).
PostgreSQL -> PostgreSQL: Chờ hết deadlock_timeout (mặc định 1s) rồi duyệt đồ thị wait-for | Phát hiện vòng A <-> B.
PostgreSQL -x Tx B (Bình): ERROR 40P01 deadlock detected | Huỷ và rollback toàn bộ transaction B để phá vòng.
PostgreSQL --> Tx A (An): Cấp khoá dòng 205 cho A -> A tiếp tục và COMMIT | App của B cần retry toàn bộ transaction.
```

Bốn chi tiết nội bộ về bộ phát hiện Deadlock cần nắm:

1. **PostgreSQL không kiểm tra deadlock ngay lập tức** vì 99% lần chờ khoá chỉ kéo dài vài mili giây. Chỉ khi một backend đứng chờ chạm **`deadlock_timeout`** (mặc định **1 giây**), nó mới dựng đồ thị "ai chờ ai" tìm vòng. *(Không nên tăng `deadlock_timeout` để "giảm deadlock" — tăng chỉ làm deadlock bị phát hiện chậm hơn và giữ khoá lâu hơn!)*
2. **Bên nào bị huỷ?** Trong PostgreSQL, tiến trình nào chạm `deadlock_timeout` và chạy kiểm tra trước thường **tự huỷ chính transaction của mình** (mã lỗi `40P01`), bất kể nó lớn hay nhỏ. Nếu bật `log_lock_waits = on`, mọi lần chờ vượt `deadlock_timeout` (kể cả không có vòng) đều được ghi chi tiết vào log.
3. **MySQL InnoDB hoạt động ngược lại:** Mặc định `innodb_deadlock_detect = ON` kiểm tra đồ thị chờ **ngay khi** yêu cầu khoá bị chặn và chọn huỷ transaction **nhỏ hơn** (sửa ít dòng hơn để rollback Undo Log rẻ nhất). Trên hệ thống quá nóng tranh 1 dòng, kiểm tra liên tục tốn CPU nên DBA đôi khi tắt nó và dựa vào `innodb_lock_wait_timeout` (mặc định 50s).
4. **Ba nguồn deadlock ẩn ít ngờ tới:**
   - **Khoá ngoại:** Transaction `INSERT` dòng con (lấy `FOR KEY SHARE` dòng cha) rồi `UPDATE` dòng cha (nâng lên `FOR NO KEY UPDATE`), hai transaction làm cùng lúc sẽ deadlock lúc nâng khoá.
   - **`UPDATE ... WHERE id IN (...)` hàng loạt:** Một câu `UPDATE` nhiều dòng không đảm bảo thứ tự khoá từng dòng giữa các lần chạy (tuỳ vào Heap/Index scan). Muốn an toàn tuyệt đối, luôn khoá trước bằng `SELECT ... WHERE id = ANY($1) ORDER BY id FOR UPDATE`.
   - **Gap Lock trên MySQL InnoDB:** Hai transaction cùng giữ gap lock trên một khoảng trống rồi cùng `INSERT` vào khoảng đó.

### 3.3 Optimistic Locking (`@Version` / Conditional `UPDATE`)

Khi nhân viên CSKH mở màn hình sửa địa chỉ đơn hàng mất **2 phút**, bạn không thể giữ `FOR UPDATE` suốt 2 phút (sẽ giữ connection và chặn các tiến trình khác). **Optimistic Locking** (khoá lạc quan) không giữ bất kỳ row lock nào lúc đọc:

1. Lúc mở form, đọc dữ liệu kèm cột số phiên bản: `SELECT id, shipping_address, version FROM orders WHERE id = 5001;` (ví dụ `version = 7`).
2. 2 phút sau nhân viên bấm Lưu, câu `UPDATE` đính kèm điều kiện kiểm tra phiên bản cũ và tăng thêm 1:
   `UPDATE orders SET shipping_address = $1, version = version + 1 WHERE id = 5001 AND version = 7;`
3. Nếu kết quả cập nhật **1 dòng**: lưu thành công. Nếu **0 dòng**: đã có người khác sửa trước khiến `version` thành 8 — ứng dụng báo người dùng tải lại hoặc tự retry nếu nghiệp vụ cho phép.

Trong Hibernate/JPA, chỉ cần gắn **`@Version private long version;`** lên Entity, framework tự động thêm `AND version = ?` vào mọi câu `UPDATE` và ném `OptimisticLockException` (`ObjectOptimisticLockingFailureException` trong Spring) khi đụng độ.

## 4. Triển khai thực tế và kiểm thử trong Spring Boot 3 & PostgreSQL

Mục này sửa triệt để cả 3 sự cố flash sale của **ShopNow** bằng SQL/JPA chuẩn Java 21, cài đặt lớp retry đặt đúng chỗ và viết bài test tích hợp Testcontainers chứng minh không còn deadlock.

### 4.1 Khoá theo thứ tự ID và Job Queue với Spring Data JPA

Với PostgreSQL + Hibernate 6 (Spring Boot 3.x), `@Lock(LockModeType.PESSIMISTIC_WRITE)` sinh ra `FOR UPDATE` và `@Lock(LockModeType.PESSIMISTIC_READ)` sinh ra `FOR SHARE`. Riêng hint `jakarta.persistence.lock.timeout` được Hibernate dịch sang hai tuỳ chọn đặc biệt trên PostgreSQL: **`0` → `NOWAIT`**, **`-2` → `SKIP LOCKED`**:

```java
public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    // Luôn sắp xếp theo productId để mọi transaction khoá cùng 1 thứ tự -> hết deadlock!
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.productId in :ids order by i.productId")
    List<Inventory> lockAllInOrder(@Param("ids") Collection<Long> ids);

    // Job queue: bỏ qua dòng đang bị pod khác giữ khoá
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select e from EmailOutbox e where e.sentAt is null order by e.id")
    List<EmailOutbox> claimUnsentBatch(Pageable page);
}
```

Đừng quên trường hợp trừ kho đơn giản không cần nhiều bước kiểm tra: chỉ cần một câu `UPDATE` nguyên tử `UPDATE inventory SET qty = qty - :n WHERE product_id = :id AND qty >= :n` — không cần đọc trước lên Entity, giữ khoá cực ngắn.

### 4.2 Lớp Retry đặt ngoài Transaction và Testcontainers chứng minh 0 Deadlock

Deadlock (`40P01`) và lỗi serialization (`40001`) là lỗi tạm thời: **vòng lặp retry bắt buộc phải nằm ở bean bên ngoài method `@Transactional`** để mỗi lần thử lại mở một transaction mới sạch sẽ (vì transaction đã dính lỗi trong PostgreSQL không thể chạy tiếp được):

```java
@Service
public class CheckoutFacade {

    private final CheckoutService checkoutService; // placeOrder() có @Transactional

    public CheckoutFacade(CheckoutService checkoutService) {
        this.checkoutService = checkoutService;
    }

    public OrderId placeOrder(Cart cart) {
        for (int attempt = 1; ; attempt++) {
            try {
                return checkoutService.placeOrder(cart);
            } catch (ConcurrencyFailureException e) { // bao gồm 40P01 (deadlock) & 40001
                if (attempt >= 3) throw e;
                long delayMs = 30L * attempt + ThreadLocalRandom.current().nextInt(30);
                sleepUninterruptibly(delayMs); // backoff có jitter tránh đụng lại cùng nhịp
            }
        }
    }
}
```

Kiểm chứng trực tiếp bằng JUnit 5 + Testcontainers: ép 2 luồng đặt chéo `[101, 205]` và `[205, 101]` đồng bộ qua `CountDownLatch`, lặp 40 lượt và kiểm tra `pg_stat_database.deadlocks` phải bằng đúng **0**:

```java
@SpringBootTest
@Testcontainers
class DeadlockPreventionIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired CheckoutService checkoutService;
    @Autowired JdbcClient jdbc;

    @Test
    void lockingProductsInFixedOrderProducesZeroDeadlocks() throws Exception {
        jdbc.sql("INSERT INTO inventory (product_id, qty) VALUES (101, 500), (205, 500)").update();
        long deadlocksBefore = queryDeadlockCount();

        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 40; i++) {
                var startGate = new CountDownLatch(1);
                Future<?> f1 = pool.submit(() -> runAfter(startGate,
                    () -> checkoutService.reserveCart(List.of(101L, 205L))));
                Future<?> f2 = pool.submit(() -> runAfter(startGate,
                    () -> checkoutService.reserveCart(List.of(205L, 101L))));
                startGate.countDown();
                f1.get(); f2.get();
            }
        }
        assertThat(queryDeadlockCount() - deadlocksBefore).isZero();
    }

    private long queryDeadlockCount() {
        return jdbc.sql("SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()")
            .query(Long.class).single();
    }
}
```

Nếu bạn xoá `order by i.productId` khỏi `lockAllInOrder`, bài test trên sẽ nổ `CannotAcquireLockException` (SQLSTATE `40P01`) chỉ sau vài vòng lặp.

## 5. Bẫy thường gặp và sự cố

### 5.1 Đọc tồn kho bằng `SELECT` thường rồi tính toán trong Java

- **Triệu chứng:** Bán vượt tồn kho, ví bị trừ âm, bộ đếm bị hụt khi có nhiều request chạy cùng lúc (đều lọt qua test 1 luồng).
- **Nguyên nhân:** Hai transaction cùng đọc `qty = 1` ở mức Read Committed, cùng tự tính `1 - 1 = 0` rồi cùng `UPDATE qty = 0` — dính **lost update**.
- **Cách phát hiện:** Review code thấy cặp `findById()` → `entity.setQty(entity.getQty() - n)` → `save()` không có `@Version` hoặc `@Lock`; chạy load test đa luồng trên cùng 1 SKU.
- **Cách sửa:** Đổi sang `UPDATE inventory SET qty = qty - :n WHERE product_id = :id AND qty >= :n`, hoặc dùng `@Lock(PESSIMISTIC_WRITE)` / `@Version`.

### 5.2 Khoá nhiều dòng không sắp xếp thứ tự (kể cả trong một câu `UPDATE ... IN`)

- **Triệu chứng:** Thỉnh thoảng văng lỗi `ERROR: deadlock detected` (`40P01`) lúc cao điểm; tỷ lệ lỗi tăng vọt khi giỏ hàng có nhiều sản phẩm trùng nhau.
- **Nguyên nhân:** Mỗi transaction trừ kho theo thứ tự sản phẩm trong giỏ hàng của khách (hoặc chạy `UPDATE ... WHERE id IN (...)` không cố định thứ tự quét) tạo thành vòng chờ khoá.
- **Cách phát hiện:** Xem log PostgreSQL ghi chi tiết 2 PID và 2 câu SQL trong vòng deadlock; bật `log_lock_waits = on`; theo dõi metric `pg_stat_database.deadlocks`.
- **Cách sửa:** Luôn khoá tập dòng bằng `SELECT ... ORDER BY id FOR UPDATE` trước khi cập nhật, giữ transaction ngắn và thêm retry ở bean ngoài transaction cho lỗi `40P01`.

### 5.3 Giữ Row Lock hoặc `SKIP LOCKED` trong lúc gọi API ngoài / xử lý job nặng

- **Triệu chứng:** Một đối tác gửi email hoặc cổng thanh toán phản hồi chậm 8 giây kéo theo toàn bộ API chạm cùng dòng hoặc cùng bảng outbox treo hàng loạt, cạn connection pool.
- **Nguyên nhân:** Lấy `FOR UPDATE` (hoặc `FOR UPDATE SKIP LOCKED`) rồi gọi HTTP bên trong transaction — khoá bị ôm trọn suốt thời gian chờ mạng.
- **Cách phát hiện:** Chạy truy vấn `pg_blocking_pids()` thấy nhiều phiên bị chặn bởi một `blocking_pid` đang ở trạng thái `idle in transaction`.
- **Cách sửa:** Tách bước gọi mạng ra khỏi transaction; với job queue chạy lâu, dùng mô hình claim nhanh bằng cột `locked_until` + commit rồi mới xử lý ngoài transaction.

### 5.4 Gộp `ALTER TABLE` và `UPDATE` hàng triệu dòng trong cùng một file Flyway

- **Triệu chứng:** Deploy một migration "nhỏ" thêm cột rồi backfill dữ liệu khiến toàn bộ hệ thống ngừng nhận cả `SELECT` suốt 15 phút.
- **Nguyên nhân:** Mặc định Flyway chạy cả file SQL trong **một transaction duy nhất**. Lệnh `ALTER TABLE` đầu file lấy khoá `ACCESS EXCLUSIVE` và **ôm chặt khoá bảng đó** suốt thời gian câu `UPDATE` phía sau chạy hàng triệu dòng!
- **Cách phát hiện:** `pg_locks` hiển thị `AccessExclusiveLock` được giữ bởi PID của Flyway trong khi hàng trăm query API đứng đợi `wait_event_type = 'Lock'`.
- **Cách sửa:** Tách bước DDL (`ALTER TABLE` kèm `SET lock_timeout = '3s'`) ra riêng một file migration, sau đó backfill dữ liệu từng batch nhỏ 1.000–5.000 dòng ở các transaction độc lập.

:::pitfall Chạy `ALTER TABLE` trên bảng lớn mà quên đặt `lock_timeout`
Ngay cả khi câu `ALTER TABLE orders ADD COLUMN note text;` trên PostgreSQL 11+ chỉ chạy hết 5 mili giây, nếu lúc nó vừa chạy có một truy vấn báo cáo dài đang đọc bảng `orders`, lệnh `ALTER` sẽ đứng chờ và lập tức **chặn đứng toàn bộ request `SELECT` mới tới sau trong hàng đợi khoá**. Luôn mở đầu script DDL bằng `SET lock_timeout = '3s';` và sẵn sàng retry nếu chưa lấy được khoá.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Không có một loại khoá vạn năng cho mọi bài toán đồng thời. Bảng dưới đây so sánh 4 chiến lược chống ghi đè phổ biến:

| Chiến lược | Cơ chế hoạt động | Ưu điểm | Nhược điểm | Phù hợp khi nào |
|---|---|---|---|---|
| **Atomic Conditional `UPDATE`** | `SET qty = qty - n WHERE qty >= n` | 1 câu duy nhất, giữ khoá cực ngắn, không deadlock 1 dòng | Chỉ viết được cho biểu thức tính toán đơn giản | Trừ tồn kho, trừ số dư ví, tăng lượt dùng voucher |
| **Pessimistic (`FOR UPDATE`)** | Khoá dòng trước khi đọc để sửa | Đảm bảo thành công, xử lý được logic nhiều bước liên bảng | Bên sau phải chờ; giữ khoá tới hết tx; dễ deadlock nếu sai thứ tự | Xung đột thường xuyên, transaction ngắn (< vài chục ms) |
| **Optimistic (`@Version`)** | Không giữ khoá; kiểm tra `version` lúc ghi | Không chờ khoá, không deadlock, không ôm connection | Xung đột nhiều sẽ fail & retry dồn dập tốn CPU/DB | Xung đột hiếm, thao tác có con người tham gia (sửa form vài phút) |
| **Serializable Isolation** | SSI phát hiện mọi xung đột kể cả write skew | Không phải tự thiết kế thứ tự khoá | Tỷ lệ huỷ `40001` cao hơn, bắt buộc retry cả tx | Quy tắc nghiệp vụ phức tạp trải nhiều dòng khó khoá thủ công |

**Khi nào KHÔNG nên dùng `FOR UPDATE` hoặc `SKIP LOCKED`:**
- **Dòng siêu nóng kiểu flash sale (hàng nghìn TPS cùng đập vào đúng 1 SKU):** Dùng Optimistic Locking sẽ làm 99% request thất bại và retry sập DB; dùng `FOR UPDATE` sẽ tạo hàng đợi khoá dài làm cạn HikariCP. Hãy chuyển bộ đếm tồn kho nóng sang **Redis (`DECR` / Lua script)** rồi ghi nhận đơn hàng bất đồng bộ về PostgreSQL.
- **Hệ thống message queue quy mô lớn:** Job queue dùng `FOR UPDATE SKIP LOCKED` trên PostgreSQL chạy cực tốt ở mức vài trăm đến vài nghìn job/giây với vài chục worker. Nếu cần throughput hàng chục nghìn message/giây, fan-out nhiều consumer group độc lập hoặc lưu giữ lịch sử dài ngày, hãy dùng hệ thống chuyên dụng như **Kafka**, **RabbitMQ** hoặc **AWS SQS**.

Cây quyết định nhanh chọn cơ chế chống ghi đè:

```text
Thao tác có viết gọn thành 1 câu UPDATE có điều kiện được không?
  |-- Có    -> UPDATE ... SET x = x - n WHERE id=? AND x >= n
  +-- Không -> Có giữ phiên làm việc lâu (người dùng sửa form)?
                 |-- Có    -> Optimistic Locking (@Version)
                 +-- Không -> Xung đột trên cùng dòng có dày đặc?
                              |-- Rất nóng (>1k TPS) -> Redis/tách
                              |-- Thường xuyên       -> FOR UPDATE ID
                              +-- Hiếm gặp           -> @Version+retry
```

## 7. Giám sát khoá trên Production và Checklist khi Review PR

Khi production xuất hiện triệu chứng API chậm đồng loạt hoặc timeout kết nối, dùng ngay câu truy vấn `pg_blocking_pids()` dưới đây để nhìn chính xác ai đang chặn ai:

```sql
SELECT blocked.pid                   AS blocked_pid,
       now() - blocked.query_start   AS waiting_for,
       left(blocked.query, 60)       AS blocked_query,
       blocking.pid                  AS blocking_pid,
       blocking.state                AS blocking_state,
       now() - blocking.xact_start   AS blocking_tx_age,
       left(blocking.query, 60)      AS blocking_last_query
FROM pg_stat_activity blocked
JOIN LATERAL unnest(pg_blocking_pids(blocked.pid)) AS b(pid) ON true
JOIN pg_stat_activity blocking ON blocking.pid = b.pid
ORDER BY waiting_for DESC;
```

- Nhiều dòng cùng chung một `blocking_pid` có `blocking_state = 'idle in transaction'` nghĩa là một phiên treo đang làm tắc cả hệ thống. Để giải cứu khẩn cấp: `pg_cancel_backend(pid)` chỉ huỷ câu SQL đang chạy, còn với phiên `idle in transaction` phải dùng `pg_terminate_backend(pid)` để đóng hẳn phiên và rollback nhả khoá.
- Bật sẵn **`log_lock_waits = on`** (ghi log mọi lần chờ khoá vượt `deadlock_timeout`), theo dõi metric **`pg_stat_database.deadlocks`** và số phiên đang có `wait_event_type = 'Lock'`.

**Checklist khi Review PR có thao tác ghi đồng thời và Migration:**

- **Luồng trừ kho / ví / voucher có bị mẫu "đọc rồi tính trong Java rồi save" không?** Nếu có, yêu cầu đổi sang `UPDATE` có điều kiện, `FOR UPDATE` hoặc `@Version`.
- **Mọi câu `SELECT ... FOR UPDATE` nhiều dòng đã có `ORDER BY <id>` cố định chưa?** Kiểm tra luôn các câu batch `UPDATE ... WHERE id IN (...)` chạy song song.
- **Job worker đọc bảng outbox/queue đã có `FOR UPDATE SKIP LOCKED` + partial index và tách bước xử lý nặng ra ngoài transaction chưa?**
- **Vòng lặp retry cho lỗi `40P01` / `40001` đã đặt ở bean bên ngoài `@Transactional` và có giới hạn số lần + backoff jitter chưa?**
- **File migration Flyway có gộp `ALTER TABLE` chung với `UPDATE` lớn không, và đã đặt `SET lock_timeout` chưa?**

## 8. Góc phỏng vấn

:::interview "Optimistic Locking và Pessimistic Locking khác nhau thế nào? Với bài toán trừ tồn kho flash sale bạn chọn cách nào?"
So sánh trực tiếp cơ chế và hành vi dưới xung đột:

- **Pessimistic Locking (`SELECT ... FOR UPDATE`):** Khoá dòng ngay khi đọc; transaction đến sau phải **chờ** cho tới khi transaction trước `COMMIT`/`ROLLBACK`. Giữ khoá trong suốt transaction nên có thể xảy ra **deadlock** nếu khoá nhiều dòng sai thứ tự. Phù hợp khi xung đột thường xuyên và transaction ngắn.
- **Optimistic Locking (`@Version` / conditional `UPDATE`):** Không giữ khoá lúc đọc; đọc kèm cột `version` rồi khi ghi chạy `UPDATE ... SET version = version + 1 WHERE id = ? AND version = ?`. Nếu cập nhật 0 dòng (Hibernate ném `OptimisticLockException`), ứng dụng phải retry hoặc báo lỗi cho người dùng. Không giữ khoá, không deadlock; phù hợp khi xung đột hiếm hoặc thao tác kéo dài (người dùng sửa form nhiều phút).
- **Chọn cho trừ tồn kho:**
  1. Đơn giản và nhanh nhất trên DB: một câu **`UPDATE inventory SET qty = qty - n WHERE product_id = ? AND qty >= n`** (vừa khoá dòng cực ngắn, vừa kiểm tra điều kiện trên giá trị mới nhất).
  2. Nếu logic nhiều bước phức tạp (trừ nhiều SKU, kiểm tra thêm bảng khác): dùng **`SELECT ... FOR UPDATE`** kèm **`ORDER BY product_id`** trong transaction ngắn.
  3. Nếu flash sale siêu nóng (hàng nghìn request/giây vào đúng 1 chiếc điện thoại): đẩy bộ đếm trừ kho sang **Redis** (`DECR` nguyên tử / Lua script) rồi tạo đơn bất đồng bộ về DB.

**Follow-up hay gặp:**
- *"Vì sao Optimistic Locking rất tệ cho một dòng tồn kho bị tranh chấp cực mạnh trong flash sale?"* → Khi 500 request cùng đọc `version = 10`, chỉ đúng 1 request cập nhật thành công lên `version = 11`, còn 499 request còn lại thất bại và đồng loạt retry lại từ đầu — tạo bão retry đốt CPU và connection pool còn tệ hơn chờ khoá tuần tự.
- *"`SELECT ... FOR UPDATE SKIP LOCKED` hoạt động thế nào khi làm job queue trên PostgreSQL?"* → Mỗi worker chạy `SELECT ... WHERE status='NEW' ORDER BY id LIMIT n FOR UPDATE SKIP LOCKED`: dòng nào pod khác đang khoá sẽ bị bỏ qua ngay thay vì chờ, đảm bảo không trùng việc. Nếu job xử lý lâu (gửi email/gọi API), phải dùng transaction ngắn để đánh dấu `locked_until`/`worker_id` rồi xử lý ngoài transaction và đảm bảo phía nhận idempotent.

**Bị trừ điểm:** Đọc tồn kho bằng `SELECT` thường rồi `UPDATE qty = newQty` trong Java, đề xuất dùng Optimistic Locking không giới hạn retry cho dòng flash sale nóng, hoặc không biết cách tránh gửi trùng trên nhiều worker.
:::

:::interview "Deadlock trong database xảy ra thế nào? PostgreSQL phát hiện và xử lý ra sao, và bạn phòng tránh bằng cách nào?"
Giải thích rõ cấu trúc vòng chờ, cơ chế của engine và cách xử lý cả ở tầng DB lẫn tầng Java:

- **Nguyên nhân hình thành:** Hai (hoặc nhiều) transaction mỗi bên giữ một khoá và đồng thời chờ khoá mà bên kia đang nắm (ví dụ Tx A khoá SKU 101 rồi chờ SKU 205; Tx B khoá SKU 205 rồi chờ SKU 101), tạo thành vòng chờ khép kín.
- **PostgreSQL phát hiện và xử lý:** Không kiểm tra ngay lúc vừa chờ; sau khoảng **`deadlock_timeout`** (mặc định **1 giây**) mà vẫn bị chặn, tiến trình đang chờ dựng đồ thị wait-for tìm vòng. Thấy vòng, PostgreSQL **huỷ và rollback một transaction** với mã lỗi **`40P01`** (`deadlock_detected`) để nhả khoá cho bên kia chạy tiếp. *(So sánh: MySQL InnoDB kiểm tra ngay lập tức và ưu tiên huỷ transaction sửa ít dòng hơn).*
- **Phòng tránh và xử lý ở ứng dụng:**
  1. **Khoá theo thứ tự cố định:** Luôn sắp xếp theo ID tăng dần (`ORDER BY product_id FOR UPDATE`) trước khi cập nhật nhiều dòng — phá vỡ điều kiện hình thành vòng chờ.
  2. **Giữ transaction thật ngắn:** Không gọi HTTP hay chờ I/O bên ngoài khi đang giữ khoá.
  3. **Retry toàn bộ transaction ở bên ngoài `@Transactional`:** Bắt `ConcurrencyFailureException` (`40P01`) với số lần giới hạn (ví dụ 3 lần) và backoff có jitter; đảm bảo không có side effect ngoài DB chưa idempotent nằm trong transaction.

**Follow-up hay gặp:**
- *"Deadlock khác gì với chờ khoá lâu (Lock Wait)?"* → Deadlock là vòng chờ khép kín nên database **tự phát hiện và huỷ** sau `deadlock_timeout`. Còn Lock Wait (ví dụ 100 request đứng chờ 1 phiên `idle in transaction` hoặc 1 câu `ALTER TABLE` đứng chờ báo cáo dài) **không tạo vòng** nên database sẽ để chờ vô thời hạn cho tới khi chạm `lock_timeout` hoặc `statement_timeout`.
- *"Làm sao chẩn đoán khi production đang tắc khoá?"* → Chạy truy vấn `pg_blocking_pids()` kết hợp `pg_stat_activity` để tìm đúng `blocking_pid` gốc, bật sẵn `log_lock_waits = on`, và kiểm tra `pg_stat_database.deadlocks`.

**Bị trừ điểm:** Retry riêng câu SQL lỗi bên trong cùng transaction PostgreSQL (sẽ văng lỗi `25P02` aborted), đề xuất tăng `deadlock_timeout` để "giảm deadlock", hoặc không phân biệt được deadlock với hàng đợi khoá của `ALTER TABLE`.
:::

## Key takeaways

- PostgreSQL lưu row lock ngay trong tuple header (`xmax` + `infomask`), không tốn RAM lock table và không có lock escalation.
- Khoá được giữ tới hết transaction; đọc thường không bị chặn nhờ MVCC, còn `ALTER TABLE` xếp hàng đợi `ACCESS EXCLUSIVE` có thể chặn sạch `SELECT`.
- Chống lost update theo ưu tiên: câu `UPDATE` nguyên tử có điều kiện → `FOR UPDATE` theo thứ tự ID → Optimistic Locking (`@Version`) cho thao tác dài.
- Deadlock (`40P01`) được PostgreSQL phá sau `deadlock_timeout` (1s); phòng tránh triệt để bằng khoá theo thứ tự ID cố định và retry ngoài `@Transactional`.
- Dùng `FOR UPDATE SKIP LOCKED` để làm job queue không trùng, nhưng nhớ tách xử lý nặng ra ngoài transaction và luôn đặt `lock_timeout` cho DDL.
