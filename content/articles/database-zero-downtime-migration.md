---
id: art-database-zero-downtime-migration
slug: database-zero-downtime-migration
title: "Migration schema không downtime: khoá của DDL, index CONCURRENTLY, backfill và expand/contract"
summary: "Vì sao một câu ALTER TABLE có thể làm cả hệ thống treo, cách thêm cột NOT NULL, tạo index, khoá ngoại trên bảng hàng trăm triệu dòng mà không chặn ghi, backfill theo lô và expand/contract."
topic: database
subtopic: "Migration"
level: expert
readTimeMin: 29
tags: [migration, zero-downtime, alter-table, lock-timeout, create-index-concurrently, backfill, expand-contract]
updatedAt: 2026-11-27
relatedQuestions: [q-database-33, q-database-34]
relatedArticles: [database-locking, database-mvcc, database-schema-design, database-users-permissions]
---

Thay đổi schema là việc làm hằng tuần, và phần lớn thời gian nó vô hại. Rồi một ngày, câu `ALTER TABLE orders ADD COLUMN ...` chạy lúc 10 giờ sáng làm toàn bộ API đặt hàng treo 4 phút, dù câu lệnh "chỉ mất vài mili giây". Hoặc một bản deploy đổi tên cột làm các pod đời cũ đang chạy song song ném lỗi hàng loạt. Migration không downtime đòi hỏi hiểu **khoá mà mỗi câu DDL cần**, **câu nào viết lại cả bảng**, và **ứng dụng cũ và mới cùng chạy trong lúc deploy**. Đây là kỹ năng phân biệt rõ người vận hành hệ thống thật.

## 1. Tổng quan: migration không downtime là gì và tại sao cần

Mục này trả lời: vì sao thay đổi schema có thể làm dừng hệ thống, và mục tiêu của migration không downtime là gì.

### 1.1 Vấn đề cần giải quyết

Bốn sự cố liên quan tới migration của **ShopNow**:

- `ALTER TABLE orders ADD COLUMN gift_note text;` (lệnh tức thì) chạy đúng lúc một báo cáo dài đang đọc `orders`. Câu `ALTER` chờ báo cáo; trong lúc nó chờ, **mọi** truy vấn mới vào `orders` xếp hàng sau nó. API đặt hàng treo 4 phút, health check thất bại, Kubernetes khởi động lại hàng loạt pod.
- `CREATE INDEX ON order_lines (product_id);` trên bảng 600 triệu dòng chặn mọi `INSERT` vào `order_lines` trong 25 phút.
- Thêm cột `NOT NULL` kèm giá trị cập nhật bằng một câu `UPDATE` cho cả bảng: replica trễ 40 phút, bảng phình gấp đôi.
- Bản deploy đổi tên cột `shipping_address` thành `delivery_address`. Trong 6 phút rolling deploy, các pod bản cũ ném `column "shipping_address" does not exist`.

### 1.2 Migration không downtime là gì

**Migration không downtime** là cách thay đổi schema (thêm/xoá/đổi cột, index, ràng buộc, bảng) **trong khi hệ thống vẫn phục vụ người dùng**, bằng cách:

1. Chỉ dùng thao tác **không giữ khoá mạnh lâu** và **không viết lại cả bảng**, hoặc chia thao tác nặng thành các bước nhẹ.
2. Giới hạn thời gian chờ khoá (`lock_timeout`) để migration tự huỷ thay vì làm cả hệ thống xếp hàng.
3. Chia thay đổi không tương thích thành nhiều bước tương thích ngược (**expand/contract**), để mọi phiên bản ứng dụng đang chạy đều làm việc đúng với schema ở mọi thời điểm.

Hình dung sửa một cây cầu đang có xe chạy. Không ai chặn cả cầu để thay một làn: làm cầu tạm bên cạnh (expand), chuyển xe dần sang cầu tạm, sửa xong làn cũ, chuyển xe về, rồi tháo cầu tạm (contract). Mỗi bước đều để xe vẫn qua được. Phép so sánh dừng ở chỗ: với database, "chặn cầu" có thể xảy ra **ngoài ý muốn** chỉ vì một câu lệnh phải chờ khoá, dù bản thân nó chạy rất nhanh.

```text
 Thay đổi không tương thích (đổi tên cột) chia thành các bước tương thích:
   expand:   thêm cột mới            -> app ghi cả hai, đọc cột cũ
   migrate:  backfill dữ liệu cũ     -> app đọc cột mới
   contract: app ngừng dùng cột cũ   -> xoá cột cũ
   Mỗi mũi tên là một lần deploy riêng; app bản cũ và mới cùng chạy được ở mọi bước.
```

### 1.3 Dùng để làm gì

- **Thêm cột, ràng buộc, index** trên bảng lớn đang nhận ghi liên tục.
- **Đổi tên, đổi kiểu, tách hoặc gộp cột/bảng** khi có rolling deploy.
- **Backfill dữ liệu** cho cột mới mà không làm replica trễ.
- **Chạy migration tự động trong CI/CD** một cách an toàn.

### 1.4 Vì sao cần (và khi nào chấp nhận downtime)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Chạy DDL trực tiếp, không cân nhắc | Nhanh để viết | Có thể khoá bảng, viết lại bảng, làm treo hệ thống | Bảng nhỏ, môi trường dev |
| Cửa sổ bảo trì (dừng hệ thống) | Đơn giản, chắc chắn | Downtime có kế hoạch, ảnh hưởng người dùng | Hệ thống nội bộ, thay đổi cực lớn hiếm khi |
| **Migration không downtime** | Người dùng không bị ảnh hưởng | Nhiều bước, nhiều lần deploy, cần kỷ luật | Hệ thống phục vụ người dùng liên tục |

**Khi nào chấp nhận cửa sổ bảo trì:** thay đổi cực lớn (đổi khoá chính của bảng tỉ dòng) mà chi phí làm không downtime vượt xa chi phí vài phút dừng có thông báo trước.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Khoá trong database](database-locking) (khoá bảng, hàng đợi khoá) và [MVCC trong PostgreSQL](database-mvcc) (vì sao `UPDATE` hàng loạt làm bảng phình).

- **Mục 2**: thuật ngữ (DDL, lock level, table rewrite, NOT VALID, backfill, expand/contract...).
- **Mục 3**: vì sao DDL nhanh vẫn làm treo hệ thống; thao tác nào viết lại bảng; expand/contract qua các lần deploy.
- **Mục 4**: công thức cho từng loại thay đổi trên PostgreSQL: thêm cột NOT NULL, tạo index, khoá ngoại, backfill, đổi tên cột.
- **Mục 5–6**: các bẫy; bảng tra nhanh mức độ nguy hiểm.
- **Mục 7**: quy trình, công cụ và case study.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn đánh giá được rủi ro của một file migration trước khi chạy, viết được migration an toàn cho bảng lớn, và thiết kế được chuỗi deploy expand/contract.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **DDL** | Câu lệnh thay đổi cấu trúc | `ALTER TABLE`, `CREATE INDEX` |
| **ACCESS EXCLUSIVE** | Khoá bảng mạnh nhất, chặn cả `SELECT` | Phần lớn dạng `ALTER TABLE` |
| **SHARE UPDATE EXCLUSIVE** | Khoá không chặn đọc ghi thông thường | `VALIDATE CONSTRAINT`, `CREATE INDEX CONCURRENTLY` |
| **Lock queue** | Hàng đợi khoá: yêu cầu tới sau phải chờ yêu cầu đang chờ phía trước | `SELECT` chờ sau `ALTER` đang chờ |
| **`lock_timeout`** | Thời gian tối đa chờ khoá | `SET lock_timeout = '3s'` |
| **Table rewrite** | Database viết lại toàn bộ bảng | Đổi kiểu cột phần lớn trường hợp |
| **Metadata-only change** | Thay đổi chỉ sửa catalog, không chạm dữ liệu | Thêm cột có default hằng số (PostgreSQL 11+) |
| **`NOT VALID`** | Thêm ràng buộc chỉ kiểm tra dòng mới, chưa kiểm tra dòng cũ | Khoá ngoại, `CHECK` |
| **Backfill** | Điền dữ liệu cho cột mới trên các dòng cũ | Sao chép `shipping_address` sang `delivery_address` |
| **Expand / contract** | Mở rộng schema tương thích ngược, rồi thu hẹp khi không còn ai dùng phần cũ | Đổi tên cột qua 4 bước |

**Mô hình tư duy:** với mỗi câu migration, hỏi ba câu: (1) **nó lấy khoá gì và giữ bao lâu?** (2) **nó có viết lại hoặc quét toàn bảng không?** (3) **phiên bản ứng dụng cũ có còn chạy đúng sau câu này không?** Một câu "nguy hiểm" theo bất kỳ tiêu chí nào cần được viết lại thành nhiều bước an toàn.

## 3. Cơ chế hoạt động

Mục này giải thích ba nguồn rủi ro: hàng đợi khoá, viết lại bảng, và các phiên bản ứng dụng cùng chạy.

### 3.1 Vì sao một câu DDL tức thì vẫn làm treo hệ thống

`ALTER TABLE orders ADD COLUMN gift_note text` chỉ sửa catalog, chạy trong vài mili giây, nhưng cần khoá **ACCESS EXCLUSIVE**. Khoá được cấp theo **hàng đợi**:

```flow
title: ALTER TABLE chờ khoá làm mọi truy vấn xếp hàng
actors: Report, PostgreSQL, Migration, API
Report -> PostgreSQL: BEGIN; SELECT ... FROM orders (chạy 4 phút) | Báo cáo giữ khoá ACCESS SHARE trên orders tới hết transaction.
Migration -> PostgreSQL: ALTER TABLE orders ADD COLUMN gift_note text | Cần ACCESS EXCLUSIVE, xung đột với khoá của báo cáo: phải chờ.
PostgreSQL -> PostgreSQL: ALTER đứng đầu hàng đợi khoá của orders | ALTER chưa chạy, chỉ đang chờ.
API -> PostgreSQL: SELECT / INSERT vào orders | Khoá của API không xung đột với báo cáo, nhưng xung đột với ALTER đang chờ phía trước.
PostgreSQL -> PostgreSQL: API phải xếp hàng sau ALTER | Mọi truy vấn mới vào orders bị chặn; connection pool cạn dần.
Report -> PostgreSQL: COMMIT (sau 4 phút) | Báo cáo kết thúc, ALTER chạy trong vài ms, rồi các truy vấn API mới được chạy.
note: Cách sửa: SET lock_timeout = '3s' trước ALTER; chờ quá 3 giây thì ALTER tự huỷ và được thử lại sau, API không bị chặn
```

Ngay cả câu DDL nhanh nhất cũng phải được đặt `lock_timeout` khi chạy trên bảng đang phục vụ traffic.

Hàng đợi khoá vận hành theo các quy tắc sau (rút gọn):

1. Mỗi bảng có một danh sách khoá đã cấp và một hàng đợi các yêu cầu đang chờ. Một yêu cầu mới được cấp ngay chỉ khi nó **không xung đột** với khoá đã cấp **và** với các yêu cầu **đang chờ phía trước**. Quy tắc thứ hai ngăn ALTER bị "bỏ đói" mãi bởi dòng `SELECT` liên tục, nhưng cũng là lý do API bị chặn dù không xung đột với báo cáo.
2. Khoá giữ tới **cuối transaction**, không phải cuối câu lệnh. Công cụ migration chạy nhiều câu trong một transaction (Flyway mặc định bọc mỗi file migration trong một transaction) nên khoá ACCESS EXCLUSIVE của câu `ALTER` đầu tiên được giữ cho tới khi **mọi** câu sau trong file chạy xong. Một file gồm `ALTER TABLE ... ADD COLUMN` rồi một câu `UPDATE` backfill là công thức cho sự cố: bảng bị khoá hoàn toàn suốt thời gian backfill.
3. Autovacuum thường trên bảng **tự nhường**: khi có yêu cầu khoá xung đột chờ quá `deadlock_timeout`, autovacuum bị huỷ. Autovacuum chống wraparound thì không (bài MVCC), nên ALTER có thể phải chờ nó; `pg_stat_activity` hiển thị nó với chữ `(to prevent wraparound)`.
4. Đang chờ có thể nhìn thấy: `pg_locks` có dòng `granted = false`, và `pg_blocking_pids(pid)` chỉ ra ai chặn ai (bài Khoá trong database, mục 4.4).

`lock_timeout` cắt đúng vòng xoáy này: ALTER bỏ cuộc sau 3 giây, rời hàng đợi, các truy vấn API đang xếp sau nó được cấp khoá ngay.

### 3.2 Thao tác nào viết lại hoặc quét toàn bảng

Mức độ nguy hiểm của các thao tác thường gặp trên PostgreSQL (11+):

| Thao tác | Khoá | Viết lại / quét bảng? | An toàn trên bảng lớn? |
|---|---|---|---|
| `ADD COLUMN` không default hoặc default hằng số | ACCESS EXCLUSIVE (rất ngắn) | Không (metadata-only) | Có, với `lock_timeout` |
| `ADD COLUMN` default biến thiên (`gen_random_uuid()`) | ACCESS EXCLUSIVE | **Viết lại** | Không |
| `ALTER COLUMN TYPE` (đa số trường hợp) | ACCESS EXCLUSIVE | **Viết lại** | Không |
| `ALTER COLUMN SET NOT NULL` | ACCESS EXCLUSIVE | **Quét** toàn bảng (trừ khi có `CHECK` đã validate, PostgreSQL 12+) | Không, nếu làm trực tiếp |
| `ADD CONSTRAINT ... FOREIGN KEY` / `CHECK` | Khoá mạnh | **Quét** để kiểm tra | Không, nếu làm trực tiếp |
| `... NOT VALID` rồi `VALIDATE CONSTRAINT` | Ngắn, rồi SHARE UPDATE EXCLUSIVE | Quét nhưng không chặn ghi | Có |
| `CREATE INDEX` | SHARE (chặn ghi) | Quét | Không |
| `CREATE INDEX CONCURRENTLY` | SHARE UPDATE EXCLUSIVE | Quét, không chặn ghi | Có (chậm hơn, không chạy trong transaction) |
| `RENAME COLUMN` | ACCESS EXCLUSIVE (rất ngắn) | Không | Về DB thì có; **về ứng dụng thì không** (mục 3.3) |
| `DROP COLUMN` | ACCESS EXCLUSIVE (rất ngắn) | Không (chỉ đánh dấu) | Có, khi không còn code dùng |

Vì sao một số thao tác chỉ sửa metadata:

- **`ADD COLUMN ... DEFAULT 'VND'`** (PostgreSQL 11+): giá trị mặc định được lưu một lần trong catalog (`pg_attribute.attmissingval`). Dòng cũ không có cột đó trên disk; khi đọc, database trả giá trị trong catalog. Dòng chỉ thật sự mang giá trị khi được ghi lại. Default biến thiên (`now()`, `gen_random_uuid()`) phải có giá trị riêng cho từng dòng nên bắt buộc viết lại bảng.
- **`ALTER COLUMN TYPE`** không viết lại khi kiểu mới có **cùng biểu diễn nhị phân** và không cần kiểm tra lại: `varchar(50)` → `varchar(200)`, `varchar` → `text`. Đổi `int` sang `bigint` thì khác độ dài (4 sang 8 byte) nên viết lại toàn bảng và **mọi index** chứa cột đó. Thu hẹp `varchar(200)` → `varchar(50)` không viết lại nhưng phải quét để kiểm tra.
- **`DROP COLUMN`** chỉ đánh dấu cột là đã xoá trong catalog; dữ liệu cũ vẫn chiếm chỗ cho tới khi dòng được ghi lại hoặc bảng được viết lại.

**`CREATE INDEX CONCURRENTLY` hoạt động thế nào** (rút gọn), giải thích vì sao nó chậm và có thể để lại index hỏng:

1. Thêm index vào catalog ở trạng thái **chưa hợp lệ** (`indisvalid = false`, `indisready = false`): truy vấn chưa đọc nó, lệnh ghi cũng chưa thêm mục vào nó.
2. **Chờ** các transaction đang ghi vào bảng này kết thúc.
3. **Quét bảng lần 1** để dựng index từ một snapshot, rồi bật `indisready`: từ đây các câu ghi mới phải cập nhật index.
4. **Chờ** tiếp các transaction đang ghi vào bảng, rồi **quét lần 2** để bổ sung các dòng được ghi trong lúc quét lần 1.
5. **Chờ** các transaction còn giữ snapshot cũ hơn lần quét 2 kết thúc, rồi đánh dấu index **hợp lệ**.

Hai loại chờ khác nhau. Bước 2 và 4 chỉ chờ transaction đã ghi vào **chính bảng đó**. Bước 5 chờ snapshot cũ của các phiên **trong cùng database**, kể cả phiên chỉ đụng tới bảng khác. Vì vậy một phiên `idle in transaction` bỏ quên có thể làm lệnh treo vô thời hạn nếu nó đã ghi vào bảng đang tạo index, hoặc còn giữ snapshot cũ. Với PgJDBC, transaction chỉ đọc ở Read Committed cũng có thể còn giữ snapshot (bài MVCC, mục 3.4). Đo trên PostgreSQL 16, phiên ở database khác không làm lệnh phải chờ.

Lỗi giữa chừng (vi phạm unique, deadlock, bị huỷ) để lại index **INVALID**: planner không dùng nó để đọc. Nó có còn được cập nhật hay không tuỳ chỗ hỏng:

- **Hỏng trước khi dựng xong ở bước 3** (ví dụ bảng đã có sẵn khoá trùng, hoặc bị huỷ lúc chờ ở bước 2): `indisready = false`, lệnh ghi không thêm mục mới vào index.
- **Hỏng sau đó** (ví dụ bị huỷ lúc chờ ở bước 5): `indisready = true`, index vẫn được cập nhật ở mỗi lần ghi, và nếu là unique thì vẫn từ chối khoá trùng.

Dù rơi vào trường hợp nào, hãy xoá index đó (`DROP INDEX CONCURRENTLY`) rồi tạo lại.

### 3.3 Hai phiên bản ứng dụng cùng chạy

Rolling deploy thay pod dần dần: trong vài phút, pod bản cũ và pod bản mới **cùng chạy**, cùng truy cập một database. Migration thường chạy **trước** khi pod mới khởi động. Vì vậy mọi trạng thái schema phải dùng được với **cả hai** phiên bản ứng dụng. Đổi tên cột trong một bước vi phạm điều này: pod cũ vẫn truy vấn tên cũ.

Expand/contract giải quyết bằng cách tách thay đổi thành các bước mà mỗi bước tương thích với phiên bản trước và sau nó:

```flow
title: Đổi tên cột shipping_address thành delivery_address qua bốn lần deploy
actors: Database, App v1, App v2, App v3
Database -> Database: Deploy 1 (expand): ADD COLUMN delivery_address | Thêm cột mới, metadata-only; App v1 không biết cột này và vẫn chạy đúng.
note App v1: vẫn đọc và ghi shipping_address | Bản đang chạy không bị ảnh hưởng vì schema chỉ được mở rộng.
App v2 -> Database: ghi cả shipping_address và delivery_address, đọc shipping_address | Deploy 2: v1 và v2 cùng chạy trong lúc rolling, cả hai đều đọc cột cũ nên dữ liệu nhất quán.
Database -> Database: backfill delivery_address theo lô cho dòng cũ | Chạy sau khi không còn pod v1 nào ghi chỉ vào cột cũ.
App v3 -> Database: đọc delivery_address, vẫn ghi cả hai | Deploy 3: đọc cột mới; v2 và v3 cùng chạy vẫn đúng vì cả hai đều ghi cả hai cột.
App v3 -> Database: ngừng ghi shipping_address | Deploy 4 (bản v4, cùng code đọc): không còn ai đọc hay ghi cột cũ.
Database -> Database: Contract: DROP COLUMN shipping_address | Chỉ xoá khi chắc chắn không phiên bản nào đang chạy còn dùng cột cũ.
```

Mỗi bước có thể dừng hoặc quay lui an toàn: đó là lợi ích lớn nhất của expand/contract, đổi lại là nhiều lần deploy hơn.

Ba chi tiết khiến tương thích hai chiều khó hơn tưởng tượng:

1. **ORM ánh xạ cột tường minh.** Hibernate sinh câu `INSERT` liệt kê mọi cột của entity. Xoá một cột mà entity của bản đang chạy vẫn ánh xạ thì mọi `INSERT`, `SELECT` của bản đó lỗi ngay. Cột chỉ được xoá khi **không** bản nào còn ánh xạ, kể cả bản có thể được rollback về.
2. **Cột mới `NOT NULL` không có default** làm bản cũ (không biết cột đó) không chèn được dòng nào. Cột mới cần default, hoặc nullable cho tới khi mọi bản đều ghi nó.
3. **Rollback ứng dụng không kéo theo rollback schema.** Khi bản v3 lỗi và quay về v2, schema vẫn ở trạng thái mà v3 cần; vì thế mỗi trạng thái schema phải chạy được với bản **trước** nó. Đa số đội tránh viết migration "down": sửa tiến (forward fix) bằng một migration mới thay vì đảo ngược migration cũ.

Thứ tự triển khai rút ra từ đây: migration **mở rộng** chạy **trước** khi rollout bản mới; migration **thu hẹp** chạy ở một bản phát hành **sau**, khi bản cũ đã biến mất khỏi mọi môi trường (và khỏi danh sách bản có thể rollback về).

## 4. Sử dụng trong thực tế

Các công thức dưới đây cho PostgreSQL 12+, áp dụng cho bảng lớn đang phục vụ traffic của ShopNow.

### 4.1 Mọi migration: đặt `lock_timeout` và thử lại

```sql
SET lock_timeout = '3s';          -- chờ khoá tối đa 3 giây rồi huỷ, không làm hệ thống xếp hàng
SET statement_timeout = '15s';    -- cho câu DDL nhanh; tăng riêng cho bước dài có chủ đích
ALTER TABLE orders ADD COLUMN gift_note text;
```

Công cụ migration (Flyway, Liquibase) hoặc script deploy nên **thử lại** vài lần với khoảng nghỉ khi gặp lỗi timeout khoá, thay vì thất bại cả lần deploy.

### 4.2 Thêm cột NOT NULL vào bảng lớn

Mục tiêu: cột `currency` bắt buộc, giá trị `'VND'` cho dữ liệu cũ.

Cách 1, khi giá trị mặc định là hằng số (PostgreSQL 11+): một câu, metadata-only.

```sql
ALTER TABLE orders ADD COLUMN currency text NOT NULL DEFAULT 'VND';   -- không viết lại bảng
```

Cách 2, khi cột đã tồn tại (có `NULL`) và cần thêm ràng buộc `NOT NULL` mà không quét bảng dưới khoá mạnh:

```sql
-- 1. Thêm CHECK chưa kiểm tra dòng cũ: khoá rất ngắn
ALTER TABLE orders ADD CONSTRAINT orders_currency_not_null
    CHECK (currency IS NOT NULL) NOT VALID;

-- 2. Backfill các dòng còn NULL theo lô (mục 4.5)

-- 3. Kiểm tra dòng cũ: quét bảng nhưng chỉ khoá SHARE UPDATE EXCLUSIVE, không chặn đọc ghi
ALTER TABLE orders VALIDATE CONSTRAINT orders_currency_not_null;

-- 4. SET NOT NULL: PostgreSQL 12+ dùng CHECK đã validate để bỏ qua việc quét
ALTER TABLE orders ALTER COLUMN currency SET NOT NULL;
ALTER TABLE orders DROP CONSTRAINT orders_currency_not_null;
```

### 4.3 Tạo index không chặn ghi

```sql
SET lock_timeout = '3s';
CREATE INDEX CONCURRENTLY order_lines_product_id_idx ON order_lines (product_id);
```

Lưu ý khi dùng `CONCURRENTLY`:

- Không chạy được **bên trong transaction**. Với PostgreSQL, Flyway nhận ra câu `CREATE INDEX CONCURRENTLY` và chạy file đó ngoài transaction; để câu này **một mình trong một file** (trộn với câu khác cần `mixed=true` và file mất tính nguyên tử). Liquibase cần `runInTransaction="false"` trên changeset.
- Chạy lâu hơn (quét bảng hai lần) và phải chờ một số transaction đang chạy kết thúc (mục 3.2).
- Thất bại giữa chừng để lại index ở trạng thái `INVALID`: kiểm tra, `DROP INDEX CONCURRENTLY`, rồi tạo lại.

```sql
SELECT indexrelid::regclass AS index_name FROM pg_index WHERE NOT indisvalid;
```

### 4.4 Thêm khoá ngoại không chặn ghi

```sql
ALTER TABLE order_lines
    ADD CONSTRAINT order_lines_product_fk FOREIGN KEY (product_id)
    REFERENCES products (id) NOT VALID;          -- áp dụng cho dòng mới ngay, khoá ngắn

ALTER TABLE order_lines VALIDATE CONSTRAINT order_lines_product_fk;   -- kiểm tra dòng cũ, không chặn ghi
```

Nên tạo index trên `order_lines(product_id)` trước (mục 4.3), để việc xoá sản phẩm sau này không phải quét `order_lines`.

### 4.5 Backfill theo lô

Một câu `UPDATE` cho 500 triệu dòng tạo 500 triệu phiên bản mới trong một transaction: giữ khoá dòng rất lâu, sinh WAL khổng lồ (replica trễ), bảng phình gấp đôi, và nếu lỗi ở cuối thì rollback toàn bộ. Backfill theo lô nhỏ, mỗi lô một transaction ngắn:

```sql
-- Mỗi lần chạy một lô 10.000 dòng theo khoảng id, lặp từ ứng dụng hoặc script
UPDATE orders
SET delivery_address = shipping_address
WHERE id >= $1 AND id < $1 + 10000
  AND delivery_address IS NULL;
```

Script điều khiển backfill nên:

- Đi theo khoảng khoá chính (dùng index), không dùng `OFFSET`.
- Nghỉ ngắn giữa các lô và **điều tốc theo replication lag**: lag vượt ngưỡng thì tạm dừng.
- Ghi lại tiến độ để chạy tiếp được khi bị dừng.
- Để autovacuum theo kịp (bảng có thể cần ngưỡng autovacuum riêng trong thời gian backfill).

Khi không có sẵn công cụ điều khiển, một procedure PL/pgSQL (PostgreSQL 11+ cho phép `COMMIT` trong procedure) là cách đơn giản để chạy backfill từng lô ngay trong database:

```sql
CREATE OR REPLACE PROCEDURE backfill_delivery_address(batch_size int DEFAULT 10000)
LANGUAGE plpgsql AS $$
DECLARE
    cur_id  bigint;
    max_id  bigint;
    n_rows  bigint;
BEGIN
    SELECT min(id), max(id) INTO cur_id, max_id FROM orders;
    WHILE cur_id <= max_id LOOP
        UPDATE orders
        SET delivery_address = shipping_address
        WHERE id >= cur_id AND id < cur_id + batch_size
          AND delivery_address IS NULL;
        GET DIAGNOSTICS n_rows = ROW_COUNT;
        COMMIT;                                            -- mỗi lô một transaction ngắn
        RAISE NOTICE 'id < %: % rows', cur_id + batch_size, n_rows;
        cur_id := cur_id + batch_size;
        PERFORM pg_sleep(0.05);                            -- nhường tài nguyên cho traffic thật
    END LOOP;
END $$;

CALL backfill_delivery_address();     -- gọi ngoài transaction tường minh, nếu không COMMIT bên trong sẽ lỗi
```

Bản này chưa điều tốc theo replication lag và không lưu tiến độ ra ngoài: dừng giữa chừng thì chạy lại từ đầu (an toàn nhờ điều kiện `delivery_address IS NULL`, chỉ tốn thời gian quét lại các khoảng đã xong). Với bảng hàng trăm triệu dòng, nên dùng script ở ứng dụng hoặc công cụ chuyên dụng có đủ các điều kiện trên.

### 4.6 Đổi kiểu cột

Đổi `orders.total` từ `integer` sang `bigint` trực tiếp sẽ viết lại bảng dưới ACCESS EXCLUSIVE. Áp dụng expand/contract: thêm cột `total_v2 bigint`, ghi cả hai từ ứng dụng (hoặc bằng trigger), backfill theo lô, chuyển đọc sang cột mới, đổi tên trong một transaction ngắn với `lock_timeout` (hoặc giữ tên mới), xoá cột cũ.

### 4.7 Cấu hình Flyway trong Spring Boot cho migration an toàn

Mặc định Spring Boot chạy Flyway **lúc ứng dụng khởi động**. Với nhiều pod, pod đầu tiên chạy migration, các pod khác chờ khoá trên bảng lịch sử migration của Flyway. Cách này đơn giản nhưng gắn migration với rollout: migration chậm làm pod khởi động chậm, health check thất bại, rollout bị kẹt. Hệ thống có bảng lớn nên tách migration thành **bước riêng** trong pipeline (Kubernetes Job hoặc lệnh `flyway migrate`) chạy trước rollout.

Dù chạy ở đâu, đặt giới hạn khoá cho mọi phiên migration:

```yaml
spring:
  flyway:
    init-sqls:
      - SET lock_timeout = '3s'           # mọi câu DDL bỏ cuộc thay vì làm nghẽn hàng đợi khoá
      - SET statement_timeout = '60s'
```

Quy ước cho từng file migration:

1. **Một file, một thay đổi DDL**, không kèm backfill (mục 3.1, quy tắc 2).
2. **`CREATE INDEX CONCURRENTLY` một mình một file**, như ở mục 4.3.
3. **Pipeline tự thử lại** cả lệnh `flyway migrate` vài lần khi gặp lỗi `55P03` (`lock_not_available`); file lỗi không được ghi là đã chạy nên lần sau chạy lại đúng file đó. Flyway không tự retry lỗi này.
4. **Bước dài có chủ đích** (validate constraint trên bảng lớn) đặt `SET statement_timeout = 0` ở đầu chính file đó và chạy ngoài giờ cao điểm.

Kiểm chứng trước khi lên production: chạy migration trên bản sao dữ liệu production (hoặc staging có kích thước tương đương) trong lúc một công cụ tải giả lập traffic đọc ghi bảng đó, và đo độ trễ p99 của truy vấn trong suốt quá trình. Migration "chạy được" trên database trống của môi trường dev không nói lên gì về hành vi trên bảng 500 triệu dòng.

### 4.8 Đồng bộ hai cột bằng trigger thay cho ghi kép trong ứng dụng

Ở bước ghi kép của expand/contract (mục 3.3), nếu có nhiều nơi ghi bảng `orders` (nhiều service, job cũ, script hỗ trợ) thì sửa tất cả để ghi cả hai cột rất khó. Một trigger trong database giữ hai cột khớp nhau bất kể ai ghi:

```sql
CREATE OR REPLACE FUNCTION orders_sync_delivery_address() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        NEW.delivery_address := COALESCE(NEW.delivery_address, NEW.shipping_address);
        NEW.shipping_address := COALESCE(NEW.shipping_address, NEW.delivery_address);
    ELSIF NEW.shipping_address IS DISTINCT FROM OLD.shipping_address THEN
        NEW.delivery_address := NEW.shipping_address;      -- bản cũ ghi cột cũ
    ELSIF NEW.delivery_address IS DISTINCT FROM OLD.delivery_address THEN
        NEW.shipping_address := NEW.delivery_address;      -- bản mới ghi cột mới
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER orders_sync_delivery_address
BEFORE INSERT OR UPDATE ON orders
FOR EACH ROW EXECUTE FUNCTION orders_sync_delivery_address();
```

Các điểm cần cân nhắc:

1. **Trigger chạy trên mọi lần ghi** của bảng, làm mỗi `INSERT`, `UPDATE` chậm thêm một chút; đo trước trên bảng ghi nhiều.
2. **Tạo trigger cần khoá** trên bảng (`SHARE ROW EXCLUSIVE`), nên cũng đặt `lock_timeout`.
3. **Backfill vẫn cần** cho dữ liệu cũ; trigger chỉ xử lý dòng được ghi từ lúc nó tồn tại. Câu `UPDATE` backfill ở mục 4.5 ghi `delivery_address`, trigger sẽ thấy cột mới thay đổi và chép ngược sang cột cũ cùng giá trị, vô hại.
4. **Xoá trigger trước bước contract**, trong cùng migration với `DROP COLUMN` hoặc trước đó, vì hàm tham chiếu cột sắp bị xoá.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây từng làm dừng hệ thống production ở nhiều công ty.

### 5.1 DDL không có `lock_timeout`

- **Triệu chứng:** một migration "nhanh" làm API treo vài phút; health check thất bại hàng loạt.
- **Nguyên nhân:** DDL chờ khoá sau một transaction dài, mọi truy vấn mới xếp hàng sau DDL.
- **Cách phát hiện:** `pg_stat_activity` thấy DDL ở `wait_event_type = 'Lock'`, rất nhiều session chờ phía sau (`pg_blocking_pids`).
- **Cách sửa:** luôn `SET lock_timeout`; thử lại; chạy migration lúc ít tải; tìm và xử lý transaction dài.

### 5.2 `CREATE INDEX` thiếu `CONCURRENTLY`

- **Triệu chứng:** mọi lệnh ghi vào bảng bị chặn trong suốt thời gian tạo index.
- **Nguyên nhân:** `CREATE INDEX` thường lấy khoá SHARE.
- **Cách sửa:** quy định trong review và kiểm tra tự động: index trên bảng lớn phải dùng `CONCURRENTLY`.

### 5.3 Thay đổi không tương thích trong một lần deploy

- **Triệu chứng:** lỗi hàng loạt từ pod phiên bản cũ trong lúc rolling deploy; hoặc không quay lui được bản deploy.
- **Nguyên nhân:** đổi tên, xoá cột, đổi kiểu trong cùng lần deploy với code dùng nó.
- **Cách sửa:** expand/contract; quy tắc "migration chỉ được thêm, không được xoá hoặc đổi tên" trong cùng một bản phát hành.

### 5.4 Backfill bằng một câu `UPDATE` khổng lồ

- **Triệu chứng:** replica trễ hàng chục phút, disk đầy vì WAL, bảng phình, khoá dòng giữ lâu.
- **Nguyên nhân:** một transaction cập nhật hàng trăm triệu dòng.
- **Cách sửa:** backfill theo lô có điều tốc (mục 4.5).

:::pitfall Migration chạy tự động lúc ứng dụng khởi động trên mọi pod
Cấu hình Flyway/Liquibase chạy migration khi ứng dụng khởi động khiến 20 pod cùng cố chạy migration (một pod giữ khoá migration, 19 pod chờ và có thể bị health check giết), và một migration dài kéo theo cả lần khởi động. Chạy migration bằng một bước riêng (Kubernetes Job, bước trong pipeline) trước khi rollout ứng dụng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Bảng tra nhanh khi review migration:**

| Câu lệnh trong migration | Hành động |
|---|---|
| `ADD COLUMN` (không default, hoặc default hằng số) | Được, kèm `lock_timeout` |
| `ADD COLUMN ... DEFAULT <hàm biến thiên>` | Tách: thêm cột không default, backfill theo lô, rồi đặt default |
| `ALTER COLUMN TYPE` | Expand/contract với cột mới |
| `SET NOT NULL` trực tiếp | `CHECK ... NOT VALID` → backfill → `VALIDATE` → `SET NOT NULL` |
| `ADD FOREIGN KEY` / `ADD CHECK` trực tiếp | `NOT VALID` rồi `VALIDATE CONSTRAINT` |
| `CREATE INDEX` | `CREATE INDEX CONCURRENTLY`, ngoài transaction |
| `RENAME COLUMN` / `RENAME TABLE` | Expand/contract qua nhiều lần deploy |
| `DROP COLUMN` / `DROP TABLE` | Chỉ sau khi mọi phiên bản code đang chạy đã ngừng dùng |
| `UPDATE` toàn bảng | Backfill theo lô, ngoài migration chính |

**Expand/contract hay cửa sổ bảo trì:**

| | Expand/contract | Cửa sổ bảo trì |
|---|---|---|
| Ảnh hưởng người dùng | Không | Có, có kế hoạch |
| Số lần deploy | Nhiều (2–4) | Một |
| Quay lui | Dễ ở mỗi bước | Khó sau khi đã chạy |
| Hợp khi | Hệ thống phục vụ liên tục, thay đổi thường xuyên | Thay đổi cực lớn, hiếm, chấp nhận dừng |

## 7. Vận hành production

**Quy trình migration an toàn cho ShopNow:**

1. **Review tự động**: công cụ kiểm tra file migration (ví dụ quy tắc tự viết hoặc linter như `squawk` cho PostgreSQL) chặn `CREATE INDEX` thiếu `CONCURRENTLY`, `SET NOT NULL` trực tiếp, đổi kiểu, đổi tên trong cùng bản phát hành.
2. **Chạy migration là một bước riêng** trước rollout, với `lock_timeout` và cơ chế thử lại.
3. **Backfill là job riêng** có điều tốc theo replication lag, theo dõi được tiến độ.
4. **Theo dõi trong lúc chạy**: số session chờ khoá, replication lag, dung lượng WAL, latency của API.
5. **Quay lui**: mỗi bước expand/contract có thể quay lui; bước contract (xoá) chỉ chạy khi đã ổn định qua ít nhất một chu kỳ phát hành.

**Case study: thêm cột `currency NOT NULL` cho `orders` 500 triệu dòng (minh hoạ).**

```text
 Ngày 1, 10:00  Phiên bản đầu: ALTER TABLE orders ADD COLUMN currency text;
                UPDATE orders SET currency = 'VND';  ALTER ... SET NOT NULL;  (trong một migration)
 Ngày 1, 10:02  Staging: UPDATE chạy 47 phút, bảng phình từ 180 GB lên 350 GB, replica trễ 38 phút
 Ngày 1, 14:00  Viết lại theo công thức an toàn:
                - ADD COLUMN currency text NOT NULL DEFAULT 'VND'  (PostgreSQL 11+, metadata-only)
                - lock_timeout = 3s, retry 5 lần
 Ngày 2, 03:00  Chạy trên production: hoàn tất sau 12 ms ở lần thử thứ 2
                (lần 1 timeout vì một job đối soát đang đọc orders; API không bị ảnh hưởng)
 Bài học        Với giá trị mặc định là hằng số, không cần backfill; với dữ liệu cần tính toán,
                dùng cột nullable + backfill theo lô + CHECK NOT VALID + VALIDATE + SET NOT NULL
```

## 8. Góc phỏng vấn

Câu hỏi migration ở cấp Senior+ thường là một tình huống cụ thể trên bảng rất lớn.

:::interview "Thêm cột NOT NULL hoặc tạo index trên bảng 500 triệu dòng mà không downtime?"
Phân tích theo khoá và việc viết lại bảng: `ADD COLUMN ... NOT NULL DEFAULT <hằng số>` là metadata-only từ PostgreSQL 11; nếu cần giá trị tính toán thì thêm cột nullable, backfill theo lô có điều tốc theo replication lag, `CHECK (col IS NOT NULL) NOT VALID`, `VALIDATE CONSTRAINT` (không chặn ghi), rồi `SET NOT NULL` (PostgreSQL 12+ bỏ quét nhờ CHECK). Index: `CREATE INDEX CONCURRENTLY`, ngoài transaction, xử lý index `INVALID` khi thất bại. Mọi DDL đặt `lock_timeout` và thử lại để tránh hàng đợi khoá. Bị trừ điểm: một câu `UPDATE` cho cả bảng, hoặc không nhắc tới khoá.
:::

:::interview "Đổi tên cột khi nhiều phiên bản ứng dụng cùng chạy: expand/contract làm thế nào?"
Trong rolling deploy, bản cũ và mới cùng chạy nên mọi trạng thái schema phải tương thích với cả hai. Các bước: thêm cột mới; deploy code ghi cả hai, đọc cột cũ; backfill; deploy code đọc cột mới, vẫn ghi cả hai; deploy code ngừng ghi cột cũ; xoá cột cũ. Mỗi bước là một lần deploy và có thể quay lui. Điểm cộng: dùng trigger để đồng bộ hai cột khi không sửa được mọi nơi ghi; chạy migration như bước riêng trước rollout.
:::

## Key takeaways

- DDL nhanh vẫn có thể làm treo hệ thống vì hàng đợi khoá; luôn đặt `lock_timeout` và thử lại.
- Biết thao tác nào viết lại hoặc quét bảng: đổi kiểu, `SET NOT NULL` trực tiếp, `CREATE INDEX` không `CONCURRENTLY`.
- Ràng buộc trên bảng lớn: thêm `NOT VALID` rồi `VALIDATE CONSTRAINT` để không chặn ghi.
- Backfill theo lô nhỏ, theo khoảng khoá chính, có điều tốc theo replication lag.
- Thay đổi không tương thích (đổi tên, đổi kiểu, xoá) đi qua expand/contract với nhiều lần deploy.
- Chạy migration như một bước riêng trước khi rollout ứng dụng, không chạy trên mọi pod lúc khởi động.
