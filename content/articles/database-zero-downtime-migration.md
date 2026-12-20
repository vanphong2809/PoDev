---
id: art-database-zero-downtime-migration
slug: database-zero-downtime-migration
title: "Migration schema không downtime: khoá của DDL, index CONCURRENTLY, backfill và expand/contract"
summary: "Giải phẫu ma trận xung đột khoá DDL và Lock Queue, cách dùng lock_timeout + retry, CREATE INDEX CONCURRENTLY, ADD CONSTRAINT NOT VALID/VALIDATE, backfill theo lô và quy trình Expand-Migrate-Contract."
topic: database
subtopic: "Migration"
level: expert
readTimeMin: 33
tags: [migration, zero-downtime, alter-table, lock-timeout, create-index-concurrently, backfill, expand-contract]
updatedAt: 2026-12-19
relatedQuestions: [q-database-33, q-database-34]
relatedArticles: [database-locking, database-mvcc, database-schema-design, database-users-permissions]
---

Hầu hết các file Flyway bạn gộp mỗi tuần đều chạy êm ru trên staging chỉ mất vài mili giây. Rồi một sáng thứ Hai, câu `ALTER TABLE orders ADD COLUMN gift_note text;` tưởng chừng vô hại làm toàn bộ API đặt hàng treo cứng 4 phút và Kubernetes khởi động lại cả dàn pod. Hoặc một lần đổi tên cột lúc rolling deploy khiến các pod bản cũ ném `column does not exist` liên hoàn. Muốn làm **Zero-Downtime Migration** thật sự, bạn phải nhìn xuyên qua ba lớp: **mức khoá và hàng đợi khoá của DDL**, **thao tác nào viết lại bảng**, và **hai phiên bản Spring Boot đang chạy song song trên cùng một schema**.

*(Đã nắm rõ các mức khoá của PostgreSQL? Bạn có thể lướt Mục 1–2 rồi nhảy thẳng sang Mục 3–7 để xem quy trình Expand-Migrate-Contract, công thức Flyway + Testcontainers kiểm chứng `lock_timeout`, backfill theo lô và bộ công cụ giám sát production.)*

## 1. Tổng quan: vì sao DDL gây sập production và bản chất Zero-Downtime Migration

Mục này đặt lên bàn bốn sự cố migration kinh điển trên production, rồi chốt bộ ba câu hỏi giúp bạn nhận diện ngay một file SQL có an toàn hay không trước khi bấm nút deploy.

### 1.1 Bốn sự cố thật trên hệ thống ShopNow

Đội backend **ShopNow** từng phải trả học phí thật trên bảng `orders` (500 triệu dòng) và `order_lines` (600 triệu dòng) qua bốn lần deploy *(số liệu minh hoạ)*:

1. **DDL "tức thì" làm sập cả site 4 phút:** Lệnh `ALTER TABLE orders ADD COLUMN gift_note text;` chạy đúng lúc một truy vấn báo cáo 4 phút đang đọc `orders`. `ALTER` đứng chờ báo cáo, và toàn bộ hàng nghìn request đặt hàng phía sau bị chặn cứng theo nó cho tới khi cạn sạch connection pool HikariCP.
2. **Đánh index khoá cứng bảng 25 phút:** Lệnh `CREATE INDEX ON order_lines (product_id);` thiếu `CONCURRENTLY` giữ khoá `SHARE` chặn sạch mọi `INSERT/UPDATE` vào `order_lines` trong suốt 25 phút dựng cây B-Tree.
3. **Một câu `UPDATE` backfill làm phình gấp đôi bảng:** Thêm cột mới rồi chạy `UPDATE orders SET ...` cho cả 500 triệu dòng trong 1 transaction làm bảng phình từ 180 GB lên 350 GB và kéo Read Replica trễ gần 40 phút.
4. **Rolling deploy vỡ mặt vì đổi tên cột:** Đổi `shipping_address` thành `delivery_address` trong một bản deploy; suốt 6 phút thay dần pod, các pod bản cũ đang phục vụ khách hàng liên tục văng `ERROR: column "shipping_address" does not exist`.

### 1.2 Bản chất của Zero-Downtime Migration

**Zero-Downtime Migration** là kỷ luật biến mọi thay đổi schema có rủi ro thành chuỗi các bước nhỏ **an toàn ở cả tầng database lẫn tầng ứng dụng**. Trước khi review bất kỳ file migration nào, hãy đi qua đúng ba câu hỏi:

1. **Khoá:** Câu lệnh lấy khoá mức nào, giữ trong bao lâu, và nếu bị chặn thì có tự bỏ cuộc sớm (`lock_timeout`) không?
2. **Dữ liệu:** Nó chỉ sửa *metadata* trong catalog hay phải quét / viết lại toàn bộ file dữ liệu bảng (*Table Rewrite*)?
3. **Tương thích ngược:** Ngay sau khi migration chạy xong, phiên bản ứng dụng cũ đang chạy song song (và cả kịch bản rollback code về bản cũ) có còn `SELECT`/`INSERT`/`UPDATE` thành công không?

Nếu câu trả lời cho bước 3 là "không" (như đổi tên cột, đổi kiểu dữ liệu, tách bảng), bạn bắt buộc phải tách thay đổi qua mô hình ba pha **Expand → Migrate → Contract**:

```text
  Pha 1: EXPAND    Thêm cột/bảng mới (tương thích ngược 100%)
                   Deploy App mới: ghi kép cả cũ & mới, vẫn đọc cũ
         |
         v
  Pha 2: MIGRATE   Backfill dữ liệu cũ theo lô nhỏ (điều tốc lag)
                   Đối soát khớp -> Deploy App đọc mới (vẫn ghi kép)
         |
         v
  Pha 3: CONTRACT  Deploy App ngừng ghi/ánh xạ cột cũ hoàn toàn
                   Đợi qua chu kỳ rollback -> DROP cột/bảng cũ
```

## 2. Giải phẫu Ma trận xung đột khoá DDL, Lock Queue và Table Rewrite

Mục này giải phẫu nguyên nhân sâu xa của 90% sự cố migration trên PostgreSQL: bảng xung đột giữa các mức khoá, cơ chế **Lock Queue** biến câu lệnh 5 ms thành vụ sập 4 phút, thao tác nào viết lại bảng, và 5 pha bên trong `CREATE INDEX CONCURRENTLY`.

### 2.1 Ma trận xung đột khoá DDL và cơ chế Hàng đợi khoá (Lock Queue)

Mọi câu lệnh trong PostgreSQL đều phải xin một mức **Table Lock** (xem thêm bài [Khoá trong database](database-locking)). Dưới đây là ma trận xung đột rút gọn của 5 mức khoá quan trọng nhất bạn đụng hàng ngày khi làm migration (`X` = xung đột, phải chờ):

```text
Mức khoá (Lệnh tiêu biểu)      | AS  | RE  | SUE |  S  |  AE
-------------------------------+-----+-----+-----+-----+-----
AS  : SELECT                   |  .  |  .  |  .  |  .  |  X
RE  : INSERT / UPDATE / DELETE |  .  |  .  |  .  |  X  |  X
SUE : CONCURRENTLY / VALIDATE  |  .  |  .  |  X  |  X  |  X
S   : CREATE INDEX (thường)    |  .  |  X  |  X  |  .  |  X
AE  : ALTER TABLE / DROP TABLE |  X  |  X  |  X  |  X  |  X

(AS=ACCESS SHARE, RE=ROW EXCLUSIVE, SUE=SHARE UPDATE EXCLUSIVE,
 S=SHARE, AE=ACCESS EXCLUSIVE)
```

Nhìn vào cột cuối cùng (**`ACCESS EXCLUSIVE`** — viết tắt `AE`): nó xung đột với **tất cả mọi thứ**, kể cả một câu `SELECT` đơn giản nhất. Nhưng thủ phạm thật sự làm sập hệ thống không phải thời gian chạy của `ALTER TABLE`, mà là quy tắc **Hàng đợi khoá (Lock Queue)** của PostgreSQL: *một yêu cầu mới chỉ được cấp khoá ngay nếu nó không xung đột với khoá đang giữ **VÀ** không xung đột với bất kỳ yêu cầu nào đang xếp hàng chờ phía trước* (để chống tình trạng `ALTER TABLE` bị "bỏ đói" vĩnh viễn bởi dòng `SELECT` liên tục).

Hãy theo dõi chính xác vụ sập 4 phút của ShopNow qua sơ đồ luồng sau:

```flow
title: Hiệu ứng Lock Queue: ALTER TABLE 5 ms chặn đứng toàn bộ API 4 phút
actors: Báo cáo, PostgreSQL, Migration, API Đặt hàng
Báo cáo -> PostgreSQL: BEGIN; SELECT ... FROM orders (chạy 4 phút) | Giữ khoá ACCESS SHARE suốt 4 phút.
Migration -> PostgreSQL: ALTER TABLE orders ADD COLUMN gift_note text | Cần ACCESS EXCLUSIVE -> xung đột AS -> đứng đầu hàng đợi!
PostgreSQL -> PostgreSQL: Đặt ALTER vào hàng đợi khoá (granted = false) | ALTER chưa hề chạy, chỉ đang chờ Báo cáo xong.
API Đặt hàng -> PostgreSQL: SELECT / INSERT vào orders (hàng trăm request) | Không xung đột Báo cáo, nhưng xung đột với ALTER đang chờ!
PostgreSQL -> PostgreSQL: Bắt toàn bộ API xếp hàng sau ALTER | HikariCP cạn sạch connection, pod K8s chết health check!
Báo cáo -> PostgreSQL: COMMIT (sau 4 phút) | Báo cáo nhả AS -> ALTER chạy đúng 5 ms -> API mới được chạy.
note: Đặt SET lock_timeout = '3s' trước ALTER: sau 3s ALTER tự huỷ rời hàng đợi, API thông ngay!
```

Ba quy tắc vận hành rút thẳng từ cơ chế khoá trên:

1. **Khoá giữ tới CUỐI TRANSACTION, không phải cuối câu lệnh:** Flyway mặc định bọc toàn bộ một file `.sql` trong một `BEGIN ... COMMIT`. Nếu bạn viết `ALTER TABLE orders ADD COLUMN ...;` rồi nối ngay `UPDATE orders SET ...;` trong cùng file, khoá `ACCESS EXCLUSIVE` của câu `ALTER` đầu tiên sẽ **khóa cứng cả bảng `orders` (chặn sạch `SELECT`) suốt cả tiếng chạy câu `UPDATE` phía sau**!
2. **Autovacuum chống wraparound không tự nhường DDL:** Autovacuum thông thường sẽ tự huỷ sau `deadlock_timeout` (mặc định 1 giây) để nhường đường cho `ALTER TABLE`. Nhưng **Autovacuum chống wraparound** (hiển thị `(to prevent wraparound)` trong `pg_stat_activity`) sẽ **không bao giờ tự nhường** — `ALTER` không đặt `lock_timeout` sẽ đứng chờ nó suốt hàng giờ.
3. **Luôn đặt `lock_timeout` ngắn + Retry:** Khi `SET lock_timeout = '3s'`, nếu gặp báo cáo dài, `ALTER` tự huỷ với mã lỗi `55P03` (`lock_not_available`), rời khỏi hàng đợi ngay để traffic API chảy bình thường, rồi pipeline thử lại sau 10–15 giây.

### 2.2 Thao tác nào Metadata-only, thao tác nào viết lại bảng (Table Rewrite)?

Kể cả khi xin được khoá `ACCESS EXCLUSIVE` ngay lập tức, một thao tác phải **quét** hoặc **viết lại toàn bộ file bảng** (*Table Rewrite*) sẽ giữ chặt khoá đó suốt hàng chục phút. Đây là bản đồ hành vi chính xác trên **PostgreSQL 12+**:

| Thao tác DDL | Mức khoá | Quét / Viết lại bảng? | Đánh giá trên bảng lớn |
|---|---|---|---|
| `ADD COLUMN` nullable hoặc `DEFAULT <hằng số>` (kể cả `NOT NULL`, PG 11+) | `ACCESS EXCLUSIVE` (vài ms) | **Không** (metadata-only) | An toàn nếu có `lock_timeout` |
| `ADD COLUMN ... DEFAULT gen_random_uuid()` / `now()` (hàm volatile) | `ACCESS EXCLUSIVE` | **Viết lại cả bảng!** | **Nguy hiểm** — phải tách bước |
| `ALTER COLUMN TYPE` cùng biểu diễn nhị phân (`varchar(50)->varchar(200)`, `varchar->text`) | `ACCESS EXCLUSIVE` (vài ms) | **Không** | An toàn nếu có `lock_timeout` |
| `ALTER COLUMN TYPE` khác nhị phân (`int -> bigint`, `timestamp -> timestamptz`) | `ACCESS EXCLUSIVE` | **Viết lại bảng + mọi index!** | **Rất nguy hiểm** — dùng Expand/Contract |
| `ALTER COLUMN ... SET NOT NULL` trực tiếp | `ACCESS EXCLUSIVE` | **Quét cả bảng** (trừ PG 12+ đã có `CHECK` hợp lệ) | **Nguy hiểm** — dùng `CHECK NOT VALID` trước |
| `ADD CONSTRAINT ... FOREIGN KEY` / `CHECK` trực tiếp | `SHARE ROW EXCLUSIVE` / `ACCESS EXCLUSIVE` | **Quét cả bảng** | **Nguy hiểm** — dùng `NOT VALID` + `VALIDATE` |
| `VALIDATE CONSTRAINT` | `SHARE UPDATE EXCLUSIVE` | Quét nhưng **không chặn đọc/ghi** | **An toàn** |
| `CREATE INDEX` thường | `SHARE` (chặn sạch ghi!) | Quét cả bảng | **Nguy hiểm** |
| `CREATE INDEX CONCURRENTLY` | `SHARE UPDATE EXCLUSIVE` | Quét 2 lần, **không chặn đọc/ghi** | **An toàn** (ngoài transaction) |
| `DROP COLUMN` | `ACCESS EXCLUSIVE` (vài ms) | **Không** (chỉ đánh dấu ẩn) | An toàn với DB; **kiểm tra App trước!** |

**Vì sao `ADD COLUMN currency text NOT NULL DEFAULT 'VND'` lại tức thì từ PostgreSQL 11+?** PostgreSQL lưu duy nhất một giá trị `'VND'` trong bảng catalog `pg_attribute.attmissingval` mà không đụng tới 500 triệu dòng trên đĩa. Khi đọc một dòng cũ thiếu cột đó, động cơ thực thi tự điền `'VND'` vào kết quả. Ngược lại, hàm biến thiên (*volatile*) như `gen_random_uuid()` sinh giá trị khác nhau cho từng dòng nên bắt buộc phải ghi lại từng dòng trên đĩa.

### 2.3 Bên trong `CREATE INDEX CONCURRENTLY` và bẫy Index `INVALID`

`CREATE INDEX CONCURRENTLY` dùng khoá nhẹ `SHARE UPDATE EXCLUSIVE` (không chặn `SELECT/INSERT/UPDATE/DELETE`), nhưng để đảm bảo cây B-Tree nhất quán trong khi dữ liệu vẫn đang thay đổi liên tục, nó phải đi qua **5 pha**:

1. **Đăng ký vỏ index:** Ghi index vào catalog ở trạng thái `indisvalid = false`, `indisready = false` (chưa ai đọc, lệnh ghi cũng chưa cập nhật).
2. **Chờ đợt 1:** Chờ các transaction đang ghi vào **bảng này** kết thúc.
3. **Quét bảng lần 1:** Dựng cây B-Tree từ snapshot, xong bật `indisready = true` (từ giây này, mọi `INSERT/UPDATE` mới phải tự chèn thêm mục vào index).
4. **Chờ đợt 2 & Quét bảng lần 2:** Chờ các writer đang chạy kết thúc rồi quét bảng lần 2 để vá các dòng được ghi xen vào trong suốt lần quét 1.
5. **Chờ đợt 3 (điểm hay gây treo bí ẩn nhất!):** Chờ **mọi transaction trong CÙNG database còn giữ snapshot cũ hơn lần quét 2** kết thúc — **kể cả một phiên `idle in transaction` chẳng hề đụng tới bảng đang tạo index!** (Đặc biệt với PgJDBC ở Read Committed, transaction chỉ đọc mở dở cũng có thể giữ snapshot cũ). Xong hết mới bật `indisvalid = true`.

Nếu `CONCURRENTLY` bị lỗi giữa chừng (deadlock, trùng khoá unique, bị huỷ), nó để lại một index ở trạng thái **`INVALID`**: Planner không bao giờ dùng để đọc, nhưng nếu hỏng *sau bước 3* (`indisready = true`) thì **mọi lệnh ghi vẫn tốn công cập nhật nó** (và nếu là unique index, nó vẫn từ chối khoá trùng!). Dù hỏng ở pha nào, bạn cũng phải chạy `DROP INDEX CONCURRENTLY` rồi tạo lại.

## 3. Mô hình Expand → Migrate → Contract và Backfill an toàn

Khi bạn cần đổi tên cột, đổi kiểu `integer -> bigint`, hay tách bảng trên cụm Kubernetes đang rolling deploy, bản cũ và bản mới sẽ **cùng đọc/ghi chung một schema** trong nhiều phút. Mục này đi qua nhịp deploy chuẩn và kỹ thuật backfill an toàn.

### 3.1 Quy trình 4 lần deploy đổi tên cột (Expand → Migrate → Contract)

Xem luồng tương tác giữa các phiên bản Spring Boot đang chạy song song khi đổi `shipping_address` sang `delivery_address`:

```flow
title: Đổi tên cột shipping_address -> delivery_address không downtime
actors: Database, App v1, App v2, App v3
Database -> Database: Deploy 1 (Expand): ADD COLUMN delivery_address | Cột nullable, metadata-only; App v1 không biết và chạy êm.
note App v1: Đọc & ghi shipping_address bình thường | Rolling deploy sang v2 bắt đầu.
App v2 -> Database: Ghi CẢ HAI cột, vẫn đọc shipping_address | v1 và v2 chạy song song; cả hai đều đọc cột cũ nên nhất quán.
Database -> Database: Backfill delivery_address theo lô cho dòng cũ | Chỉ chạy sau khi 100% pod đã là v2 (không còn v1 ghi thiếu).
App v3 -> Database: Đọc delivery_address, VẪN ghi cả hai cột | Giữ ghi kép để nếu v3 lỗi, rollback về v2 vẫn đầy đủ dữ liệu!
App v3 -> Database: Deploy v4: Chỉ đọc & ghi delivery_address | Bỏ ánh xạ shipping_address khỏi Entity JPA hoàn toàn.
Database -> Database: Contract: DROP COLUMN shipping_address | Chỉ xoá sau khi v4 đã chạy ổn định qua cửa sổ rollback.
```

Ba chi tiết cực kỳ quan trọng với lập trình viên Java / Spring Data JPA:

1. **Hibernate ánh xạ cột tường minh:** Nếu bạn `DROP COLUMN shipping_address` ngay trong lúc bất kỳ pod v1/v2/v3 nào còn chạy (hoặc còn khả năng bị rollback về), Hibernate sinh câu `SELECT ... shipping_address ...` hoặc `INSERT` sẽ ném lỗi chết hàng loạt.
2. **Rollback ứng dụng KHÔNG rollback schema:** Nếu v3 vừa deploy migration thêm cột `channel text NOT NULL` (không default), rồi v3 gặp bug phải rollback về v2: v2 không hề biết cột `channel` và mọi `INSERT` của v2 sẽ chết vì vi phạm `NOT NULL`! Cách chữa an toàn là **forward-fix** (chạy thêm 1 migration nới `DROP NOT NULL` hoặc thêm `DEFAULT`), không chạy migration "down" phá dữ liệu.
3. **Khi nhiều service cùng ghi vào 1 bảng:** Nếu khó sửa cùng lúc 5 service để ghi kép ở bước v2, hãy dùng một **Trigger PostgreSQL** tạm thời đồng bộ hai chiều `shipping_address <-> delivery_address` (lưu ý `CREATE TRIGGER` lấy khoá `SHARE ROW EXCLUSIVE` nên vẫn cần `lock_timeout`, và nhớ `DROP TRIGGER` trước khi `DROP COLUMN` ở bước Contract):

```sql
CREATE OR REPLACE FUNCTION sync_delivery_address() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.delivery_address := COALESCE(NEW.delivery_address, NEW.shipping_address);
        NEW.shipping_address := COALESCE(NEW.shipping_address, NEW.delivery_address);
    ELSIF NEW.shipping_address IS DISTINCT FROM OLD.shipping_address THEN
        NEW.delivery_address := NEW.shipping_address;   -- pod cũ cập nhật cột cũ
    ELSIF NEW.delivery_address IS DISTINCT FROM OLD.delivery_address THEN
        NEW.shipping_address := NEW.delivery_address;   -- pod mới cập nhật cột mới
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER trg_sync_delivery_address
BEFORE INSERT OR UPDATE ON orders
FOR EACH ROW EXECUTE FUNCTION sync_delivery_address();
```

### 3.2 Chiến lược Backfill theo lô không gây Bloat và Replica Lag

Chạy một câu `UPDATE orders SET delivery_address = shipping_address;` trên 500 triệu dòng là công thức phá cụm hoàn hảo: PostgreSQL phải tạo 500 triệu phiên bản dòng mới (MVCC) trong 1 transaction khổng lồ, giữ khoá dòng kéo dài, khiến `VACUUM` không thể dọn (bảng phình gấp đôi), xả hàng trăm GB WAL kéo Replica trễ hàng chục phút, và nếu mất kết nối ở dòng thứ 499 triệu thì toàn bộ công sức bị rollback sạch.

Mọi job **Backfill** trên bảng lớn bắt buộc tuân thủ 4 nguyên tắc:
- **Đi theo khoảng khoá chính (`WHERE id >= :from AND id < :to`):** Dùng thẳng B-Tree Primary Key, tuyệt đối không dùng `LIMIT ... OFFSET`.
- **Mỗi lô 5.000–10.000 dòng = 1 transaction ngắn + `COMMIT`:** Nhả khoá dòng tức thì và cho `VACUUM` có cơ hội tái sử dụng dung lượng trống (*dead tuple*).
- **Điều tốc theo `replay_lag` của Replica:** Sau mỗi lô, đọc `replay_lag` từ `pg_stat_replication`; nếu lag > 2 giây thì tạm ngủ chờ Replica thở.
- **Idempotent và lưu tiến độ (checkpoint):** Luôn kẹp thêm `AND delivery_address IS NULL` để lỡ dừng giữa chừng có thể chạy tiếp an toàn.

## 4. Triển khai thực tế và kiểm thử với PostgreSQL, Flyway và Spring Boot

Mục này đưa ra bộ công thức copy-dùng-ngay cho PostgreSQL 12+, cấu hình Flyway an toàn cho cụm Kubernetes, procedure backfill, và đoạn integration test bằng Testcontainers chứng minh cơ chế `lock_timeout`.

### 4.1 Bộ công thức SQL Zero-Downtime chuẩn Production

**Công thức 1 — Thêm ràng buộc `NOT NULL` lên cột đã tồn tại (PostgreSQL 12+):**

```sql
-- Migration A: Thêm CHECK chưa kiểm tra dòng cũ (giữ khoá vài ms, áp ngay cho dòng mới)
SET lock_timeout = '3s';
ALTER TABLE orders ADD CONSTRAINT orders_currency_not_null
    CHECK (currency IS NOT NULL) NOT VALID;

-- (Chạy job Backfill theo lô để điền sạch các dòng còn NULL ở ngoài migration)

-- Migration B: Quét kiểm tra dòng cũ với khoá SHARE UPDATE EXCLUSIVE (KHÔNG chặn đọc/ghi!)
SET statement_timeout = 0;
ALTER TABLE orders VALIDATE CONSTRAINT orders_currency_not_null;

-- Migration C: SET NOT NULL tức thì nhờ PG 12+ tự nhận diện CHECK đã hợp lệ, không quét lại
SET lock_timeout = '3s';
ALTER TABLE orders ALTER COLUMN currency SET NOT NULL;
ALTER TABLE orders DROP CONSTRAINT orders_currency_not_null;
```

**Công thức 2 — Thêm Khoá ngoại (`FOREIGN KEY`) và Index không chặn ghi:**

```sql
-- File 1 (để RIÊNG 1 file Flyway để chạy ngoài transaction): tạo index trên cột FK trước
SET lock_timeout = '3s';
CREATE INDEX CONCURRENTLY IF NOT EXISTS idx_order_lines_product_id
    ON order_lines (product_id);

-- File 2: Thêm FK với NOT VALID (khoá rất ngắn, chặn ngay dòng mới sai tham chiếu)
SET lock_timeout = '3s';
ALTER TABLE order_lines ADD CONSTRAINT fk_order_lines_product
    FOREIGN KEY (product_id) REFERENCES products (id) NOT VALID;

-- File 3: Validate dòng cũ không chặn đọc/ghi
SET statement_timeout = 0;
ALTER TABLE order_lines VALIDATE CONSTRAINT fk_order_lines_product;
```

**Công thức 3 — Backfill theo lô ngay trong PostgreSQL bằng Procedure (PG 11+ cho `COMMIT` bên trong):**

```sql
CREATE OR REPLACE PROCEDURE backfill_delivery_address(batch_size int DEFAULT 10000)
LANGUAGE plpgsql AS $$
DECLARE
    cur_id bigint; max_id bigint; n_rows bigint;
BEGIN
    SELECT min(id), max(id) INTO cur_id, max_id FROM orders;
    WHILE cur_id <= max_id LOOP
        UPDATE orders SET delivery_address = shipping_address
        WHERE id >= cur_id AND id < cur_id + batch_size AND delivery_address IS NULL;
        GET DIAGNOSTICS n_rows = ROW_COUNT;
        COMMIT;                                       -- mỗi lô 1 transaction ngắn
        cur_id := cur_id + batch_size;
        PERFORM pg_sleep(0.05);                       -- nhường I/O và cho autovacuum chạy
    END LOOP;
END $$;
-- Gọi ngoài transaction tường minh: CALL backfill_delivery_address(10000);
```

Với bảng hàng trăm triệu dòng có Read Replica, ưu tiên viết worker bằng Java/Spring đọc `pg_stat_replication` để tự phanh tốc độ khi `replay_lag > 2s` và lưu `cur_id` vào bảng checkpoint.

### 4.2 Tách Flyway khỏi Pod Startup và cấu hình `lock_timeout` + Retry

Mặc định Spring Boot chạy Flyway ngay lúc ứng dụng khởi động. Trên cụm Kubernetes có 20 pod, cả 20 pod cùng tranh khoá bảng `flyway_schema_history`, 19 pod còn lại đứng chờ khiến liveness/readiness probe chết hàng loạt. **Chuẩn production:** tắt Flyway trên pod ứng dụng (`spring.flyway.enabled: false` ở profile app) và chạy migration bằng một **Kubernetes Job / bước CI/CD riêng** trước khi bắt đầu rolling update pod.

Cấu hình giới hạn khoá mặc định cho mọi phiên Flyway:

```yaml
spring:
  flyway:
    init-sqls:
      - SET lock_timeout = '3s'        # bỏ cuộc sớm thay vì tạo Lock Queue chặn API
      - SET statement_timeout = '60s'  # chặn câu DDL vô tình quét bảng dài
```

Vì Flyway **không tự retry** khi gặp lỗi timeout khoá (mã SQLState `55P03` — `lock_not_available`), hãy bọc lệnh chạy `flyway migrate` trong script CI/CD thử lại tối đa 5 lần, mỗi lần nghỉ 10–15 giây. File bị timeout sẽ không được ghi vào `flyway_schema_history` nên lần thử lại tiếp theo chạy tiếp hoàn toàn an toàn.

### 4.3 Kiểm chứng cơ chế `lock_timeout` bằng JUnit 5 & Testcontainers

Thay vì tin vào lý thuyết, bạn có thể viết bài test 15 dòng tái hiện trực tiếp cảnh một transaction đọc kéo dài chặn `ALTER TABLE`, và chứng minh `lock_timeout` giúp DDL tự rút lui sạch sẽ với mã `55P03`:

```java
@Testcontainers
class MigrationLockTimeoutIT {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void alterTableAbortsWith55P03InsteadOfBlockingQueueForever() throws Exception {
        try (var reader = pg.createConnection(""); var migrator = pg.createConnection("")) {
            reader.createStatement().execute("CREATE TABLE orders (id bigint PRIMARY KEY)");
            reader.setAutoCommit(false);
            reader.createStatement().executeQuery("SELECT count(*) FROM orders").close(); // giữ ACCESS SHARE

            var stmt = migrator.createStatement();
            stmt.execute("SET lock_timeout = '300ms'");
            assertThatThrownBy(() -> stmt.execute("ALTER TABLE orders ADD COLUMN note text"))
                .isInstanceOf(PSQLException.class)
                .extracting(e -> ((PSQLException) e).getSQLState())
                .isEqualTo("55P03"); // lock_not_available: tự rút khỏi Lock Queue!
        }
    }
}
```

Trước khi chạy một migration lớn lên production, luôn diễn tập trên bản sao staging sát kích thước thật trong lúc có công cụ load test bắn traffic đọc/ghi liên tục vào bảng đó và đo độ trễ p99.

## 5. Bẫy thường gặp và sự cố

Bốn bẫy dưới đây đều xuất phát từ những thói quen mặc định của công cụ migration và thói quen dev trên database local trống trơn.

### 5.1 Gộp `ALTER TABLE` và `UPDATE` backfill vào cùng một file Flyway

- **Triệu chứng:** Toàn bộ API đọc lẫn ghi vào bảng `orders` bị treo suốt 20 phút ngay khi deploy file migration tưởng chừng rất gọn.
- **Nguyên nhân:** Flyway chạy cả file trong 1 transaction. Câu `ALTER TABLE` ở dòng 1 lấy khoá `ACCESS EXCLUSIVE` và giữ khoá đó **tới tận cuối file**, tức là khoá cứng bảng trong suốt thời gian câu `UPDATE` ở dòng 2 chạy!
- **Cách phát hiện:** Truy vấn `pg_locks` thấy PID của Flyway đang giữ `AccessExclusiveLock` với `granted = true` trong khi `pg_stat_activity` hiện câu đang chạy là `UPDATE`.
- **Cách sửa:** Kỷ luật cứng **một file migration = một thay đổi DDL độc lập**; mọi thao tác backfill dữ liệu tách hẳn ra job riêng chạy theo lô ngoài Flyway.

### 5.2 Quên `lock_timeout` cho câu DDL "tức thì"

- **Triệu chứng:** Một câu `ADD COLUMN` không default làm API treo 5 phút, HikariCP văng `Connection is not available` hàng loạt.
- **Nguyên nhân:** Hiệu ứng **Lock Queue** khi DDL đứng chờ một truy vấn báo cáo dài hoặc một tiến trình autovacuum chống wraparound.
- **Cách phát hiện:** `pg_stat_activity` thấy câu `ALTER` ở trạng thái `wait_event_type = 'Lock'` và hàng chục session API bị chặn bởi chính PID của câu `ALTER` qua hàm `pg_blocking_pids(pid)`.
- **Cách sửa:** Luôn cấu hình `SET lock_timeout = '3s'` ở cấp `init-sqls` của Flyway kèm vòng lặp retry ở pipeline, và đặt `idle_in_transaction_session_timeout = '30s'` cho ứng dụng để không còn transaction mở dở.

### 5.3 `CREATE INDEX CONCURRENTLY` treo mãi trên bảng nhỏ không ai dùng

- **Triệu chứng:** Tạo index `CONCURRENTLY` trên bảng mới chỉ có 10.000 dòng mà đợi 40 phút vẫn chưa xong, dù không hề có câu SQL nào đang chạm vào bảng đó.
- **Nguyên nhân:** Ở pha 5 của `CREATE INDEX CONCURRENTLY`, PostgreSQL phải chờ **mọi transaction trong cùng database còn giữ snapshot cũ hơn lần quét 2** kết thúc — bao gồm cả một phiên `idle in transaction` bỏ quên hoặc một báo cáo đang quét một bảng hoàn toàn khác!
- **Cách phát hiện:** Soi `pg_stat_progress_create_index` (cột `phase` hiện `waiting for old snapshots`) và tìm transaction mở lâu nhất trong `pg_stat_activity` (`ORDER BY xact_start ASC`).
- **Cách sửa:** Tìm và xử lý/huỷ phiên `idle in transaction` đang treo; kiểm tra `pg_index WHERE NOT indisvalid` nếu lệnh tạo index bị huỷ để dọn index `INVALID`.

### 5.4 Chạy Flyway tự động lúc ứng dụng khởi động trên cụm nhiều Pod

- **Triệu chứng:** Khi deploy một bước `VALIDATE CONSTRAINT` mất 3 phút, Kubernetes thấy pod không lên kịp readiness probe liền giết pod giữa chừng, kéo theo rollout thất bại vòng lặp (`CrashLoopBackOff`).
- **Nguyên nhân:** Gắn vòng đời migration chung với vòng đời khởi động của 20 pod ứng dụng.
- **Cách phát hiện:** Log Kubernetes hiện nhiều pod báo chờ khoá bảng `flyway_schema_history` và bị `SIGKILL` bởi probe timeout.
- **Cách sửa:** Tách migration thành một **Kubernetes Job / stage riêng trong CI/CD** chạy hoàn tất trước khi rolling update pod ứng dụng.

:::pitfall Rollback bản deploy sau khi thêm cột `NOT NULL` không có `DEFAULT`
Phiên bản v3 vừa thêm cột `channel text NOT NULL` (không default) thành công vì bảng lúc đó rỗng hoặc v3 luôn ghi cột đó. Một giờ sau v3 lỗi nghiệp vụ, đội bấm rollback code về v2. Vì **rollback ứng dụng không rollback schema**, mọi lệnh `INSERT` của v2 (không biết cột `channel`) lập tức văng lỗi `null value in column "channel" violates not-null constraint`! Quy tắc sống còn: mọi cột mới thêm ở bản v3 phải là `NULLABLE` hoặc có `DEFAULT` hằng số cho tới khi chắc chắn không bao giờ rollback về v2 nữa.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Không phải mọi hệ thống đều cần cắn răng làm 4 lần deploy Expand/Contract cho từng lần đổi tên cột. Hãy cân nhắc giữa chi phí phát triển và chi phí downtime nghiệp vụ:

**Bảng tra nhanh an toàn cho các lệnh DDL phổ biến (PostgreSQL 12+):**

| Câu lệnh muốn làm | Rủi ro nếu chạy thẳng | Cách viết lại Zero-Downtime |
|---|---|---|
| `ADD COLUMN ... DEFAULT <hằng>` | Rủi ro Lock Queue | Chạy thẳng kèm `SET lock_timeout = '3s'` + retry |
| `ADD COLUMN ... DEFAULT <volatile>` | Viết lại toàn bảng | Thêm cột nullable → Backfill theo lô → `ALTER ... SET DEFAULT` |
| `ALTER COLUMN TYPE` (`int->bigint`) | Viết lại bảng + mọi index | Expand/Contract với cột mới `*_v2` |
| `SET NOT NULL` trên cột có sẵn | Quét toàn bảng dưới `AE` | `CHECK ... NOT VALID` → Backfill → `VALIDATE` → `SET NOT NULL` |
| `ADD FOREIGN KEY` / `ADD CHECK` | Quét bảng dưới khoá mạnh | `ADD CONSTRAINT ... NOT VALID` → `VALIDATE CONSTRAINT` |
| `CREATE INDEX` | Chặn ghi (`SHARE`) | `CREATE INDEX CONCURRENTLY` (tách riêng 1 file ngoài transaction) |
| `RENAME` / `DROP COLUMN` | Phá pod cũ khi rolling deploy | Expand → Migrate → Contract qua nhiều bản phát hành |

**So sánh Expand/Contract với Cửa sổ bảo trì (Maintenance Window):**

| Tiêu chí | Expand → Migrate → Contract | Cửa sổ bảo trì (tạm dừng hệ thống) |
|---|---|---|
| Ảnh hưởng người dùng | 0 giây downtime | Có thời gian bảo trì thông báo trước |
| Công sức kỹ thuật | Cao (2–4 lần deploy, code ghi kép, dọn dẹp) | Thấp (1 lần chạy, code sạch ngay) |
| Rủi ro quay lui | Rất thấp (rollback được ở từng bước trước Contract) | Khó (phải khôi phục backup nếu hỏng giữa chừng) |
| Phù hợp cho | Dịch vụ 24/7 (thương mại điện tử, ví điện tử, SaaS) | Hệ thống nội bộ chỉ chạy giờ hành chính, hoặc đổi khoá chính bảng tỉ dòng cực hiếm |

**Khi nào KHÔNG cần làm quy trình Zero-Downtime phức tạp:**
- Bảng mới tạo chưa có traffic hoặc bảng cấu hình nhỏ vài nghìn dòng (quét/viết lại mất < 5 ms; chỉ cần giữ `lock_timeout` để tránh Lock Queue và tương thích rolling deploy).
- Hệ thống nội bộ có khung bảo trì đêm cuối tuần mà chi phí 10 phút dừng hệ thống rẻ hơn nhiều so với 2 tuần công kỹ sư làm Expand/Contract cho một thay đổi đại phẫu hiếm gặp.

Cây quyết định nhanh khi chuẩn bị một file Migration:

```text
Thay đổi schema này có phá code bản cũ đang chạy song song không?
  |-- Có (đổi tên, đổi kiểu, xoá cột, tách bảng)
  |     --> Bắt buộc Expand -> Migrate -> Contract (nhiều deploy)
  +-- Không (thêm cột, thêm index, thêm ràng buộc)
        |
        |-- Có quét / viết lại bảng hoặc khoá ghi lâu?
        |     |-- Index      -> CREATE INDEX CONCURRENTLY (file riêng)
        |     |-- FK / CHECK -> NOT VALID -> VALIDATE CONSTRAINT
        |     |-- NOT NULL   -> CHECK NOT VALID -> VALIDATE -> SET
        |     +-- Dữ liệu cũ -> Backfill theo lô điều tốc lag
        +-- Metadata-only    -> Chạy thẳng + lock_timeout='3s' + retry
```

## 7. Vận hành production

Vận hành migration an toàn không dựa vào trí nhớ của lập trình viên mà dựa vào **rào chắn tự động trên CI** và **công cụ quan sát theo thời gian thực** khi chạy.

### 7.1 Linter tự động trên CI và câu SQL chẩn đoán khi chạy

Cài đặt linter chuyên dụng cho PostgreSQL như **`squawk`** ngay trong bước CI/CD để tự động đánh trượt PR nếu file `.sql` có `CREATE INDEX` thiếu `CONCURRENTLY`, `SET NOT NULL` trực tiếp, `ADD FOREIGN KEY` thiếu `NOT VALID`, hoặc thiếu `lock_timeout`.

Trong lúc chạy migration trên production, mở sẵn 3 câu SQL chẩn đoán sau để phát hiện ngay bất kỳ nút thắt nào:

```sql
-- 1. Ai đang chờ khoá và PID nào đang chặn họ?
SELECT blocked.pid AS waiting_pid,
       blocked.query AS waiting_query,
       now() - blocked.query_start AS wait_time,
       pg_blocking_pids(blocked.pid) AS blocking_pids
FROM pg_stat_activity blocked
WHERE blocked.wait_event_type = 'Lock';

-- 2. Theo dõi tiến độ CREATE INDEX CONCURRENTLY (PG 12+)
SELECT phase, blocks_done, blocks_total, tuples_done, tuples_total
FROM pg_stat_progress_create_index;

-- 3. Kiểm tra còn sót index INVALID sau rollout không
SELECT indexrelid::regclass AS invalid_index
FROM pg_index
WHERE NOT indisvalid;
```

| Metric theo dõi khi chạy Migration/Backfill | Ngưỡng dừng khẩn cấp | Hành động |
|---|---|---|
| Số session chờ khoá (`wait_event_type = 'Lock'`) | `> 10` session quá 3 giây | Kiểm tra ngay `lock_timeout` hoặc `pg_cancel_backend(migration_pid)` |
| `replay_lag` của Read Replica khi backfill | `> 2` giây | Worker backfill tự tạm dừng (*pause*) cho tới khi lag < 500 ms |
| Độ trễ p99 của API cốt lõi | Tăng `> 2x` bình thường | Giảm `batch_size` hoặc tăng thời gian nghỉ giữa các lô |
| Số index `INVALID` sau deploy | `> 0` | `DROP INDEX CONCURRENTLY` rồi chạy lại bước tạo index |

### 7.2 Case study: Thêm cột `currency NOT NULL` cho bảng `orders` 500 triệu dòng

So sánh trực tiếp hai cách làm trên cùng một yêu cầu ở ShopNow *(số liệu minh hoạ)*:

```text
 Cách ban đầu (chạy thử staging):
   ALTER TABLE orders ADD COLUMN currency text;
   UPDATE orders SET currency = 'VND';   -- trong cùng 1 transaction!
   ALTER TABLE orders ALTER COLUMN currency SET NOT NULL;
   -> Kết quả staging: chạy 47 phút, bảng phình 180 GB -> 350 GB,
      Replica trễ 38 phút, khoá cứng bảng suốt 47 phút!

 Cách viết lại Zero-Downtime (chạy thật production lúc 03:00):
   SET lock_timeout = '3s';
   ALTER TABLE orders ADD COLUMN currency text NOT NULL DEFAULT 'VND';
   (retry tự động 5 lần, nghỉ 10 giây)
   -> Lần 1: tự huỷ sau 3s (55P03) do job đọc; API KHÔNG bị ảnh hưởng.
   -> Lần 2: xin được khoá, xong trong 12 ms (metadata-only PG 11+)!
```

## 8. Checklist khi Review PR có File Migration (Flyway / Liquibase)

Dùng 6 gạch đầu dòng này cho mọi PR đụng tới thư mục `db/migration`:

- **Mọi câu DDL đã được bảo vệ bằng `lock_timeout` (từ `init-sqls` hoặc đầu file) chưa?** Đảm bảo không câu `ALTER TABLE` nào có quyền đứng chờ khoá vô thời hạn tạo Lock Queue.
- **File migration có gộp chung `ALTER TABLE` với `UPDATE` dữ liệu lớn không?** Nếu có, yêu cầu tách ngay backfill ra job chạy theo lô riêng để không giữ `ACCESS EXCLUSIVE` suốt thời gian `UPDATE`.
- **`CREATE INDEX CONCURRENTLY` đã đứng một mình một file (không lẫn DDL khác) chưa?** Kèm kế hoạch kiểm tra `pg_index WHERE NOT indisvalid` sau khi deploy.
- **Thêm `FOREIGN KEY`, `CHECK`, hoặc `SET NOT NULL` trên bảng lớn đã tách qua `NOT VALID` → `VALIDATE CONSTRAINT` chưa?** Đảm bảo cột FK mới đã có index trước.
- **Thay đổi có tương thích ngược với phiên bản Spring Boot đang chạy (và cả kịch bản rollback code) không?** Chặn thẳng mọi `RENAME COLUMN`, `DROP COLUMN`, `ALTER COLUMN TYPE` (viết lại bảng), hoặc thêm `NOT NULL` không default trong cùng 1 lần deploy với code.
- **Có tách chạy Flyway ra Job riêng trước rolling update chưa?** Không để 20 pod ứng dụng tranh nhau chạy migration lúc khởi động.

## 9. Góc phỏng vấn

:::interview "Làm sao thêm một cột `NOT NULL` hoặc tạo index trên bảng 500 triệu dòng đang chạy production mà không downtime?"
Trả lời đi từ **khoá và Lock Queue**, sau đó tới từng thao tác cụ thể trên PostgreSQL 12+:

- **Chống Lock Queue cho mọi DDL:** Dù câu `ALTER TABLE` chỉ chạy 5 ms, nó đòi khoá **`ACCESS EXCLUSIVE`**; nếu phải đứng chờ một báo cáo dài giữ `ACCESS SHARE`, mọi `SELECT/INSERT` mới sẽ xếp hàng chết đứng phía sau nó. Do đó bắt buộc đặt **`SET lock_timeout = '3s'`** kèm cơ chế retry ở pipeline (bắt mã `55P03`).
- **Thêm cột `NOT NULL`:**
  - Nếu có giá trị mặc định là **hằng số** (vd `DEFAULT 'VND'`): trên PostgreSQL 11+, câu `ADD COLUMN ... NOT NULL DEFAULT 'VND'` là **metadata-only** (lưu 1 lần trong `pg_attribute.attmissingval`), hoàn tất trong vài mili giây.
  - Nếu giá trị phải tính toán / hàm biến thiên (hoặc cột đã tồn tại chứa `NULL`): tách thành 4 bước — (1) thêm cột nullable, (2) backfill theo lô 5.000–10.000 dòng theo khoảng khoá chính + điều tốc theo `replay_lag`, (3) `ADD CONSTRAINT ... CHECK (col IS NOT NULL) NOT VALID` (khoá rất ngắn) rồi `VALIDATE CONSTRAINT` (khoá `SHARE UPDATE EXCLUSIVE`, không chặn đọc/ghi), (4) `ALTER COLUMN ... SET NOT NULL` (PostgreSQL 12+ dùng CHECK đã validate nên bỏ qua quét bảng) rồi xoá CHECK thừa.
- **Tạo Index:** Dùng **`CREATE INDEX CONCURRENTLY`** đặt riêng một file ngoài transaction (Flyway tự chạy non-transactional nếu đứng một mình); sau khi chạy luôn kiểm tra `pg_index WHERE NOT indisvalid` để dọn index `INVALID` nếu có lỗi giữa chừng.

**Follow-up hay gặp:**
- *"Tại sao `CREATE INDEX CONCURRENTLY` trên bảng nhỏ đôi khi treo mãi dù chẳng ai truy vấn bảng đó?"* → Ở pha cuối (pha 5), `CONCURRENTLY` phải đợi **mọi transaction trong cùng database còn giữ snapshot cũ hơn lần quét 2** kết thúc — kể cả một phiên `idle in transaction` đang mở trên một bảng hoàn toàn khác.
- *"Nếu một file Flyway chạy trong 1 transaction có cả `ALTER TABLE ADD COLUMN` và `UPDATE` backfill 50 triệu dòng thì sao?"* → Khoá `ACCESS EXCLUSIVE` của `ALTER` được giữ tới tận **cuối transaction**, khoá cứng cả `SELECT` suốt thời gian `UPDATE` chạy.

**Bị trừ điểm:** Chạy một câu `UPDATE` cho cả 500 triệu dòng, quên đặt `lock_timeout`, dùng `CREATE INDEX` thường trên bảng lớn, hoặc không biết sự khác nhau giữa default hằng số và default biến thiên (`gen_random_uuid()`).
:::

:::interview "Đổi tên cột (hoặc đổi kiểu `integer` sang `bigint`) khi cụm Kubernetes đang rolling deploy nhiều phiên bản: Expand/Contract làm thế nào?"
Trong rolling deploy, pod bản cũ và pod bản mới **cùng chạy song song trên cùng một schema** (và rollback code không hoàn tác schema), nên mọi trạng thái schema phải tương thích cả hai chiều.

Quy trình **Expand → Migrate → Contract** cho việc đổi `shipping_address` → `delivery_address` (hoặc `total int` → `total_v2 bigint`):
1. **Expand (Deploy 1):** Thêm cột mới nullable `delivery_address` (metadata-only, có `lock_timeout`). Pod v1 không biết cột này và chạy bình thường.
2. **Ghi kép (Deploy 2 - v2):** Ứng dụng ghi cả hai cột, vẫn đọc từ cột cũ (hoặc dùng Trigger đồng bộ nếu có nhiều service cùng ghi). Khi v1 và v2 chạy song song, cả hai đều đọc cột cũ nên không lệch dữ liệu.
3. **Backfill:** Sau khi 100% pod đã là v2, chạy worker backfill theo lô điền dữ liệu lịch sử vào cột mới, rồi đối soát số dòng/checksum.
4. **Chuyển đọc (Deploy 3 - v3):** Chuyển luồng đọc sang cột mới, nhưng **vẫn giữ ghi kép cả hai cột** — để nếu v3 lỗi nghiệp vụ cần rollback về v2, dữ liệu ở cột cũ vẫn đầy đủ.
5. **Ngừng dùng cột cũ (Deploy 4 - v4):** Bỏ hoàn toàn cột cũ khỏi Entity Hibernate/JPA và câu SQL (không còn đọc/ghi).
6. **Contract (Migration cuối):** Sau khi v4 chạy ổn định qua cửa sổ rollback, xoá Trigger (nếu có) và chạy `DROP COLUMN shipping_address`.

**Follow-up hay gặp:**
- *"Nếu ở bước v3 vừa triển khai xong bị lỗi phải rollback về v2, xử lý thế nào?"* → Vì v3 vẫn ghi kép vào cột cũ và chưa xoá cột cũ, bạn chỉ việc rollback pod về v2 mà không cần đụng tới database — mọi dữ liệu phát sinh trong lúc v3 chạy đều đã có mặt ở cột cũ.
- *"Vì sao không chạy thẳng `ALTER COLUMN total TYPE bigint` giữa giờ phục vụ?"* → Vì `integer` (4 byte) và `bigint` (8 byte) khác biểu diễn nhị phân, PostgreSQL buộc phải **viết lại toàn bộ bảng và dựng lại mọi index** chứa cột đó trong khi giữ chặt khoá `ACCESS EXCLUSIVE`.

**Bị trừ điểm:** Dùng `ALTER TABLE ... RENAME COLUMN` trực tiếp khi đang rolling deploy, xoá cột cũ ngay trong cùng bản phát hành chuyển đọc, hoặc quên rằng Hibernate ánh xạ cột tường minh sẽ văng lỗi ngay khi cột bị xoá.
:::

## Key takeaways

- `ALTER TABLE` đòi khoá `ACCESS EXCLUSIVE` nên dù chạy 5 ms vẫn có thể tạo Lock Queue làm treo cả hệ thống; luôn đặt `lock_timeout` ngắn kèm cơ chế retry.
- Khoá giữ tới cuối transaction: không bao giờ gộp `ALTER TABLE` và `UPDATE` backfill vào cùng một file Flyway.
- `ADD COLUMN ... NOT NULL DEFAULT <hằng số>` là metadata-only từ PG 11+; còn đổi `int -> bigint` hay default hàm volatile sẽ viết lại toàn bảng.
- Dùng `CREATE INDEX CONCURRENTLY` (tách file riêng, kiểm tra `indisvalid`) và `ADD CONSTRAINT ... NOT VALID` → `VALIDATE CONSTRAINT` để không chặn ghi.
- Backfill bảng lớn theo lô 5.000–10.000 dòng theo khoảng khoá chính, commit từng lô và điều tốc theo `replay_lag` của Replica.
- Thay đổi không tương thích ngược (đổi tên, đổi kiểu, xoá cột) phải qua Expand → Migrate → Contract nhiều lần deploy; chạy Flyway tách khỏi lúc boot pod.
