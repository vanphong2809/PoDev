---
id: art-database-locking
slug: database-locking
title: "Khoá trong database: row lock, SELECT FOR UPDATE, deadlock và optimistic locking"
summary: "Database dùng khoá để hai transaction không ghi đè lên nhau thế nào, SELECT FOR UPDATE và SKIP LOCKED dùng khi nào, deadlock hình thành và được xử lý ra sao, và chọn optimistic hay pessimistic locking."
topic: database
subtopic: "Locking"
level: intermediate
readTimeMin: 26
tags: [locking, row-lock, select-for-update, skip-locked, deadlock, optimistic-locking]
updatedAt: 2026-11-13
relatedQuestions: [q-database-17, q-database-18, q-database-19]
relatedArticles: [database-transactions-acid, database-mvcc, database-isolation-levels, database-zero-downtime-migration, database-upsert-batch-writes]
---

Khi hai người cùng mua chiếc điện thoại cuối cùng, hai transaction cùng đọc "còn 1" và cùng trừ kho. Không có cơ chế phối hợp, cả hai đều thành công và kho thành -1. **Khoá** (lock) là cách database bắt các transaction chạm vào cùng dữ liệu phải lần lượt. Khoá cũng là nguồn của những sự cố khó chịu nhất: request treo chờ nhau, deadlock, và một câu `ALTER TABLE` làm cả hệ thống đứng hình.

## 1. Tổng quan: khoá là gì và tại sao cần

Mục này trả lời: khoá giải quyết vấn đề gì, database khoá ở mức nào, và có những cách tiếp cận nào.

### 1.1 Vấn đề cần giải quyết

Ba sự cố trong đợt flash sale của **ShopNow**:

- Bán **1.024** chiếc tai nghe trong khi kho chỉ có 1.000 (số liệu minh hoạ). Code đọc tồn kho, kiểm tra còn hàng, rồi ghi số mới.
- Job gửi email xác nhận chạy trên 4 instance, đọc bảng `email_outbox` lấy các email chưa gửi. Khách nhận **cùng một email 3 lần**.
- Log thỉnh thoảng có lỗi `deadlock detected`; một số đơn hàng thất bại ngẫu nhiên khi hai khách cùng mua các sản phẩm trùng nhau.

### 1.2 Khoá là gì

**Khoá** là cơ chế database dùng để kiểm soát việc các transaction đồng thời truy cập cùng một dữ liệu. Một transaction giữ khoá trên một dòng (hoặc một bảng); transaction khác muốn thao tác **xung đột** với khoá đó phải **chờ** cho tới khi khoá được nhả, thường là lúc transaction giữ khoá COMMIT hoặc ROLLBACK.

Trong PostgreSQL, nhờ MVCC (bài MVCC), **đọc thông thường không lấy khoá dòng** và không bị chặn bởi người ghi. Khoá dòng xuất hiện khi **ghi** (`UPDATE`, `DELETE`) hoặc khi bạn chủ động yêu cầu (`SELECT ... FOR UPDATE`).

Hình dung phòng thử đồ: ai vào thì cài chốt; người khác muốn vào **cùng phòng** phải đứng chờ, nhưng vẫn vào được phòng khác, và vẫn nhìn được quần áo trưng bày bên ngoài (đọc không bị chặn). Phép so sánh chỉ ra cả deadlock: hai người mỗi người giữ một phòng và đứng chờ phòng của người kia, không ai chịu ra.

```text
 Transaction A: UPDATE inventory ... WHERE product_id = 101   -> giữ khoá dòng 101
 Transaction B: UPDATE inventory ... WHERE product_id = 101   -> CHỜ (xung đột)
 Transaction C: UPDATE inventory ... WHERE product_id = 205   -> chạy bình thường
 Transaction D: SELECT qty FROM inventory WHERE product_id = 101  -> chạy bình thường (MVCC)
 A COMMIT -> nhả khoá -> B chạy tiếp
```

### 1.3 Dùng để làm gì

- **Kiểm tra rồi ghi an toàn**: trừ tồn kho, trừ số dư ví.
- **Phân phối việc cho nhiều worker** mà không làm trùng: hàng đợi job trong database.
- **Tuần tự hoá thao tác trên một thực thể**: cập nhật trạng thái đơn hàng theo đúng thứ tự.
- **Bảo vệ thay đổi cấu trúc**: `ALTER TABLE` cần khoá bảng.

### 1.4 Vì sao chọn cách nào (và khi nào không cần khoá tường minh)

| Cách chống ghi đè | Cơ chế | Ưu | Nhược | Hợp khi |
|---|---|---|---|---|
| **Câu `UPDATE` nguyên tử có điều kiện** | `SET qty = qty - 1 WHERE qty >= 1` | Đơn giản, một câu, khoá rất ngắn | Chỉ hợp với phép tính đơn giản | Trừ kho, trừ số dư |
| **Pessimistic (`SELECT ... FOR UPDATE`)** | Khoá dòng trước khi đọc để ghi | Chắc chắn, logic phức tạp được | Người khác phải chờ; dễ deadlock | Xung đột thường xuyên, logic nhiều bước |
| **Optimistic (cột `version`)** | Không khoá; khi ghi kiểm tra version chưa đổi | Không chờ, không giữ khoá lâu | Phải xử lý xung đột (thử lại hoặc báo lỗi) | Xung đột hiếm, thao tác của người dùng |
| Serializable isolation | Database phát hiện xung đột và huỷ một bên | Không cần nghĩ tới khoá | Phải retry, chi phí cao hơn | Logic phức tạp khó khoá đúng (bài Isolation) |

**Khi nào không cần khoá tường minh:** chỉ đọc; hoặc ghi mà không phụ thuộc giá trị đã đọc (chèn một dòng log mới).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid).

- **Mục 2**: thuật ngữ (row lock, table lock, lock wait, deadlock...).
- **Mục 3**: khoá dòng hoạt động ra sao; deadlock hình thành và bị phát hiện thế nào; khoá bảng và hàng đợi khoá.
- **Mục 4**: sửa ba sự cố của ShopNow: trừ kho, job queue với `SKIP LOCKED`, optimistic locking.
- **Mục 5–6**: các bẫy; chọn cách chống ghi đè.
- **Mục 7**: theo dõi khoá trên production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được logic trừ kho đúng dưới tải, cài được job queue trên PostgreSQL, và phòng tránh, chẩn đoán được deadlock.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Row lock (khoá dòng)** | Khoá trên một dòng, giữ tới hết transaction | `UPDATE` một dòng tồn kho |
| **`FOR UPDATE`** | Khoá dòng khi đọc, chặn người khác sửa/khoá dòng đó | Đọc số dư trước khi trừ |
| **`FOR SHARE`** | Khoá đọc chung: nhiều người cùng giữ được, chặn người sửa | Đảm bảo dòng cha không bị xoá |
| **`SKIP LOCKED`** | Bỏ qua các dòng đang bị khoá thay vì chờ | Worker lấy job chưa ai nhận |
| **`NOWAIT`** | Đang bị khoá thì báo lỗi ngay thay vì chờ | Giao diện cần phản hồi nhanh |
| **Table lock** | Khoá ở mức bảng, nhiều mức độ khác nhau | `ALTER TABLE` lấy khoá mạnh nhất |
| **Lock wait** | Transaction đang chờ khoá do người khác giữ | Request treo chờ |
| **Deadlock** | Hai (hay nhiều) transaction chờ nhau thành vòng | A giữ X chờ Y, B giữ Y chờ X |
| **Optimistic locking** | Không khoá; phát hiện xung đột lúc ghi bằng version | `@Version` của JPA |
| **`lock_timeout`** | Thời gian tối đa chờ một khoá | `SET lock_timeout = '2s'` |

**Mô hình tư duy:** khoá được giữ **tới hết transaction**, không phải tới hết câu lệnh. Transaction càng dài, người khác càng phải chờ lâu, và khả năng deadlock càng cao. Hầu hết vấn đề về khoá được giải bằng cách làm transaction **ngắn hơn** và **khoá theo thứ tự cố định**.

## 3. Cơ chế hoạt động

Mục này đi qua: khoá dòng làm transaction chờ nhau thế nào, deadlock hình thành và bị phát hiện ra sao, và khoá bảng.

### 3.1 Khoá dòng: transaction thứ hai phải chờ

Hai khách cùng mua tai nghe (`product_id = 101`, còn 1 chiếc). Code dùng câu `UPDATE` có điều kiện. Sơ đồ dưới đây cho thấy transaction thứ hai chờ ở đâu và vì sao kết quả đúng.

```flow
title: Hai transaction cùng trừ kho chiếc tai nghe cuối cùng
actors: Transaction A, PostgreSQL, Transaction B
Transaction A -> PostgreSQL: UPDATE inventory SET qty = qty - 1 WHERE id = 101 AND qty >= 1 | A tới trước: thấy qty = 1, điều kiện đúng.
PostgreSQL --> Transaction A: 1 dòng được cập nhật, A giữ khoá dòng 101 | Dòng 101 bị khoá tới khi A kết thúc transaction.
Transaction B -> PostgreSQL: UPDATE ... WHERE id = 101 AND qty >= 1 | B tới sau, cần sửa cùng dòng.
PostgreSQL -> PostgreSQL: B chờ khoá dòng 101 | B bị chặn; không đọc giá trị cũ, không ghi đè.
Transaction A -> PostgreSQL: COMMIT | A nhả khoá; qty giờ là 0.
PostgreSQL -> PostgreSQL: B kiểm tra lại điều kiện trên phiên bản mới nhất | Ở Read Committed, PostgreSQL đánh giá lại WHERE trên dòng vừa được A cập nhật.
PostgreSQL --> Transaction B: 0 dòng được cập nhật | qty = 0 không thoả qty >= 1; ứng dụng biết là hết hàng, không bán vượt.
```

Bước "kiểm tra lại điều kiện" là điểm mấu chốt: câu `UPDATE ... WHERE qty >= 1` vừa khoá vừa kiểm tra trên **dữ liệu mới nhất**, nên an toàn. Ngược lại, code **đọc** qty bằng một câu `SELECT` thường, kiểm tra trong Java, rồi mới `UPDATE qty = <giá trị đã tính>` sẽ ghi đè lên nhau: đó là nguyên nhân bán vượt 24 chiếc ở mục 1.1 (anomaly này gọi là **lost update**, bài Isolation đi sâu).

**Khoá dòng nằm ở đâu.** PostgreSQL không giữ khoá dòng trong bộ nhớ chung. Khi A sửa hoặc khoá dòng 101, mã transaction của A được ghi vào phần đầu của phiên bản dòng (trường `xmax` kèm các cờ cho biết loại khoá). B đọc phần đầu dòng, thấy một transaction khác đang giữ và chưa kết thúc, nên B đứng chờ **chính transaction A** (trong `pg_locks`, B chờ một khoá loại `transactionid`). Hệ quả:

- Số dòng bị khoá không giới hạn và không tốn bộ nhớ chung; PostgreSQL **không bao giờ** nâng khoá dòng thành khoá bảng (lock escalation) như SQL Server.
- Khoá dòng chỉ được nhả khi transaction kết thúc (`COMMIT` hoặc `ROLLBACK`), không nhả khi câu lệnh kết thúc. Transaction càng dài, người khác chờ càng lâu.
- Đọc bằng `SELECT` thường không lấy khoá dòng và không bị chặn bởi khoá dòng (nhờ MVCC đọc phiên bản đã commit).

**Bốn mức khoá dòng** của PostgreSQL, từ mạnh tới yếu:

| Mức | Ai lấy | Chặn |
|---|---|---|
| `FOR UPDATE` | `DELETE`, `UPDATE` đổi cột khoá chính/unique, `SELECT ... FOR UPDATE` | Mọi mức khác |
| `FOR NO KEY UPDATE` | `UPDATE` không đổi cột khoá | `FOR UPDATE`, `FOR NO KEY UPDATE`, `FOR SHARE` |
| `FOR SHARE` | `SELECT ... FOR SHARE` | Hai mức update |
| `FOR KEY SHARE` | Kiểm tra khoá ngoại khi chèn dòng con | Chỉ `FOR UPDATE` |

Nhờ tách `FOR NO KEY UPDATE` và `FOR KEY SHARE`, việc chèn `order_lines` tham chiếu sản phẩm 101 (lấy `FOR KEY SHARE` trên sản phẩm) **không** bị chặn bởi một transaction đang cập nhật tồn kho của sản phẩm đó. Khi nhiều transaction cùng giữ khoá chia sẻ trên một dòng, PostgreSQL lưu danh sách của họ trong một cấu trúc gọi là **MultiXact**; khoá chia sẻ dày đặc trên dòng nóng có thể làm cấu trúc này phình và chậm.

**MySQL InnoDB khác ở hai điểm lớn.** Thứ nhất, InnoDB khoá **bản ghi index** chứ không phải dòng trong bảng, và ở Repeatable Read (mặc định) còn khoá cả **khoảng trống** giữa các bản ghi (gap lock, next-key lock) để chặn dòng mới chèn vào khoảng đã đọc. Thứ hai, câu `UPDATE` có `WHERE` không dùng được index sẽ quét và khoá **mọi bản ghi đã quét**, thực tế là khoá cả bảng. Ở InnoDB, thiếu index cho điều kiện của `UPDATE` không chỉ chậm mà còn gây tranh chấp khoá.

### 3.2 Deadlock hình thành và bị phát hiện thế nào

Đơn của khách An gồm sản phẩm 101 rồi 205; đơn của khách Bình gồm 205 rồi 101. Mỗi transaction trừ kho theo thứ tự dòng trong giỏ hàng.

```flow
title: Deadlock khi hai đơn trừ kho theo thứ tự ngược nhau
actors: Transaction A (An), PostgreSQL, Transaction B (Bình)
Transaction A (An) -> PostgreSQL: UPDATE inventory ... WHERE id = 101 | A khoá dòng 101.
Transaction B (Bình) -> PostgreSQL: UPDATE inventory ... WHERE id = 205 | B khoá dòng 205.
Transaction A (An) -> PostgreSQL: UPDATE inventory ... WHERE id = 205 | A cần 205 đang bị B giữ: A chờ B.
Transaction B (Bình) -> PostgreSQL: UPDATE inventory ... WHERE id = 101 | B cần 101 đang bị A giữ: B chờ A. Vòng chờ khép kín.
PostgreSQL -> PostgreSQL: sau deadlock_timeout (1 s) kiểm tra đồ thị chờ | PostgreSQL không kiểm tra ngay mà chờ một khoảng, rồi tìm vòng trong đồ thị "ai chờ ai".
PostgreSQL -x Transaction B (Bình): ERROR 40P01 deadlock detected | Database huỷ một transaction để phá vòng; B bị rollback.
PostgreSQL --> Transaction A (An): khoá 205 được cấp, A chạy tiếp | A hoàn tất; ứng dụng của B nhận lỗi và nên thử lại toàn bộ transaction.
```

Database **luôn** phát hiện và phá deadlock, nên hệ thống không treo vĩnh viễn; nhưng một transaction bị huỷ và mỗi lần mất khoảng `deadlock_timeout` (mặc định 1 giây) chờ. Cách phòng tránh hiệu quả nhất là **khoá theo thứ tự cố định**: mọi transaction trừ kho theo thứ tự `product_id` tăng dần, vòng chờ không thể hình thành.

Chi tiết của bộ phát hiện deadlock trong PostgreSQL:

1. Một transaction bắt đầu chờ khoá. Nó **không** kiểm tra deadlock ngay, vì kiểm tra tốn công và phần lớn lần chờ chỉ kéo dài vài mili giây.
2. Sau `deadlock_timeout` mà vẫn chờ, chính tiến trình đang chờ dựng đồ thị "ai chờ ai" từ bảng khoá chung và tìm vòng.
3. Có vòng: tiến trình phát hiện thường **tự huỷ transaction của mình** (lỗi `40P01`), nhả khoá cho các bên còn lại. Vì vậy bên bị huỷ phụ thuộc vào thời điểm, không phải vào việc transaction nào "nhỏ hơn".
4. Không có vòng: tiếp tục chờ. Nếu bật `log_lock_waits = on`, PostgreSQL ghi vào log rằng tiến trình này đã chờ lâu hơn `deadlock_timeout`, kèm tiến trình đang giữ khoá. Đây là nguồn thông tin tốt để tìm tranh chấp khoá kể cả khi không có deadlock.

Khi deadlock xảy ra, log ghi cả hai câu lệnh tham gia vòng chờ (`Process 1234 waits for ShareLock on transaction 5678; blocked by process 4321`), đủ để biết đoạn code nào khoá theo thứ tự ngược nhau.

InnoDB phát hiện deadlock **ngay khi** một yêu cầu khoá tạo ra vòng (`innodb_deadlock_detect = ON`, mặc định) và huỷ transaction được coi là "nhỏ" hơn (ít dòng thay đổi hơn, rollback rẻ hơn). Trên hệ thống rất nhiều luồng tranh một dòng, việc kiểm tra liên tục này tốn CPU; một số hệ thống tắt nó và chỉ dựa vào `innodb_lock_wait_timeout` (mặc định 50 giây).

Deadlock không chỉ đến từ thứ tự khoá trong code. Các nguồn khác hay gặp: khoá ngoại (chèn dòng con lấy khoá chia sẻ dòng cha, rồi cập nhật dòng cha trong cùng transaction), cập nhật nhiều dòng bằng một câu `UPDATE ... WHERE ... IN (...)` mà thứ tự quét khác nhau giữa các lần chạy, và gap lock của InnoDB khi hai transaction cùng chèn vào một khoảng.

### 3.3 Khoá bảng và hàng đợi khoá

Ngoài khoá dòng, mọi câu lệnh đều lấy một **khoá bảng** ở mức phù hợp:

| Câu lệnh | Khoá bảng | Xung đột với |
|---|---|---|
| `SELECT` | ACCESS SHARE | Chỉ ACCESS EXCLUSIVE |
| `INSERT`, `UPDATE`, `DELETE` | ROW EXCLUSIVE | Các thao tác thay đổi cấu trúc mạnh |
| `CREATE INDEX` (không `CONCURRENTLY`) | SHARE | Mọi lệnh ghi |
| `ALTER TABLE`, `DROP TABLE`, `TRUNCATE` | ACCESS EXCLUSIVE (phần lớn trường hợp) | Mọi thứ, kể cả `SELECT` |

Khoá bảng được cấp theo **hàng đợi**. Một câu `ALTER TABLE` phải chờ một transaction dài đang đọc bảng; trong lúc nó chờ, **mọi** câu lệnh mới (kể cả `SELECT`) tới sau cũng phải xếp hàng sau nó. Một migration "chỉ thêm một cột" có thể làm toàn bộ API đọc bảng đó treo. Bài Migration không downtime đi sâu cách tránh (đặt `lock_timeout` cho migration).

Để tránh treo dây chuyền như vậy, đặt `lock_timeout` cho các câu lệnh không được phép chờ lâu: hết thời gian mà chưa có khoá, câu lệnh bị huỷ với lỗi `55P03` (`lock_not_available`) và rời hàng đợi, các truy vấn phía sau được đi tiếp. `lock_timeout` chỉ tính thời gian **chờ khoá**, khác `statement_timeout` tính toàn bộ thời gian chạy câu lệnh.

### 3.4 Advisory lock: khoá do ứng dụng tự đặt tên

Đôi khi thứ cần khoá không phải là một dòng: "chỉ một instance được chạy job đối soát lúc 2 giờ sáng", "chỉ một request được tạo hoá đơn cho đơn 5001". PostgreSQL có **advisory lock**: khoá theo một số `bigint` (hoặc cặp hai số `int`) do ứng dụng tự chọn, database chỉ quản lý việc ai đang giữ.

1. `pg_advisory_xact_lock(key)`: lấy khoá, chờ nếu người khác đang giữ; tự nhả khi transaction kết thúc.
2. `pg_try_advisory_xact_lock(key)`: thử lấy, trả về `false` ngay nếu không được, không chờ.
3. `pg_advisory_lock(key)` / `pg_advisory_unlock(key)`: khoá **theo phiên** (connection), tồn tại qua nhiều transaction cho tới khi nhả tường minh hoặc connection đóng.

Khoá theo phiên nguy hiểm với connection pool: connection được trả về pool mà quên nhả thì khoá bị giữ mãi bởi một connection đang rảnh. Qua PgBouncer ở chế độ transaction pooling, khoá theo phiên còn có thể nằm trên một connection thật khác với các câu lệnh sau. Vì vậy trong ứng dụng web nên dùng biến thể `_xact_`. Advisory lock cũng chỉ có tác dụng với code **tự nguyện** gọi nó; code khác cập nhật dữ liệu mà không gọi thì không bị chặn.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây sửa ba sự cố của ShopNow.

### 4.1 Trừ kho an toàn

Phiên bản lỗi: đọc, kiểm tra trong code, rồi ghi giá trị tính sẵn.

```sql
SELECT qty FROM inventory WHERE product_id = 101;          -- đọc 1 (cả hai transaction)
UPDATE inventory SET qty = 0 WHERE product_id = 101;       -- cả hai cùng ghi 0, cả hai cùng bán
```

Phiên bản đúng đơn giản nhất: một câu nguyên tử, ứng dụng kiểm tra số dòng được cập nhật.

```sql
UPDATE inventory SET qty = qty - $2
WHERE product_id = $1 AND qty >= $2;                       -- 0 dòng: hết hàng
```

Khi logic phức tạp hơn (kiểm tra nhiều điều kiện, ghi nhiều bảng dựa trên giá trị đọc được), khoá dòng trước khi đọc bằng `FOR UPDATE`, và khoá **theo thứ tự id** để tránh deadlock:

```sql
BEGIN;
SELECT product_id, qty, reserved
FROM inventory
WHERE product_id = ANY($1)                                  -- mọi sản phẩm trong giỏ
ORDER BY product_id                                         -- thứ tự cố định: không deadlock
FOR UPDATE;
-- ứng dụng kiểm tra từng sản phẩm, rồi:
UPDATE inventory SET qty = qty - 2 WHERE product_id = 101;
UPDATE inventory SET qty = qty - 1 WHERE product_id = 205;
COMMIT;
```

### 4.2 Job queue trên PostgreSQL với `SKIP LOCKED`

Bốn instance cùng lấy email chưa gửi từ `email_outbox`. Với `FOR UPDATE SKIP LOCKED`, mỗi worker khoá và lấy những dòng **chưa ai khoá**, bỏ qua dòng worker khác đang xử lý thay vì chờ hoặc lấy trùng.

```flow
title: Hai worker lấy job bằng SKIP LOCKED
actors: Worker 1, PostgreSQL, Worker 2
Worker 1 -> PostgreSQL: SELECT ... LIMIT 10 FOR UPDATE SKIP LOCKED | Worker 1 lấy 10 email chưa gửi và khoá chúng.
PostgreSQL --> Worker 1: job 1–10 (đã khoá)
Worker 2 -> PostgreSQL: SELECT ... LIMIT 10 FOR UPDATE SKIP LOCKED | Worker 2 chạy cùng lúc.
PostgreSQL --> Worker 2: job 11–20 | Dòng 1–10 đang bị khoá nên bị bỏ qua: không chờ, không trùng.
Worker 1 -> PostgreSQL: UPDATE sent_at = now() WHERE id IN (1..10); COMMIT | Gửi xong thì đánh dấu và nhả khoá.
note: Worker 1 chết giữa chừng: transaction rollback, khoá nhả, job 1–10 lại sẵn sàng cho worker khác
```

```sql
BEGIN;
SELECT id, to_email, payload
FROM email_outbox
WHERE sent_at IS NULL
ORDER BY id
LIMIT 10
FOR UPDATE SKIP LOCKED;
-- gửi email, rồi:
UPDATE email_outbox SET sent_at = now() WHERE id = ANY($1);
COMMIT;
```

Hai lưu ý: giữ transaction ngắn (gửi email lâu thì đánh dấu `processing_by`/`locked_until` trong một transaction ngắn rồi gửi ngoài transaction); và việc gửi email có thể lặp khi worker chết sau khi gửi nhưng trước khi commit, nên phía nhận cần chịu được trùng (idempotent).

### 4.3 Optimistic locking cho thao tác của người dùng

Nhân viên chăm sóc khách hàng mở form sửa địa chỉ giao hàng, mất 2 phút để sửa. Không thể giữ khoá dòng trong 2 phút. Dùng cột `version`:

```sql
-- Lúc mở form: đọc cả version
SELECT id, shipping_address, version FROM orders WHERE id = 5001;   -- version = 7

-- Lúc lưu: chỉ cập nhật nếu chưa ai sửa
UPDATE orders
SET shipping_address = $1, version = version + 1
WHERE id = 5001 AND version = 7;                                   -- 0 dòng: đã có người sửa trước
```

Với JPA, thêm `@Version private long version;` vào entity: Hibernate tự thêm điều kiện `version` vào câu `UPDATE` và ném `OptimisticLockException` khi 0 dòng được cập nhật. Ứng dụng báo "đơn đã được người khác cập nhật, vui lòng tải lại" hoặc tự thử lại nếu thao tác cho phép.

### 4.4 Tìm ai đang chặn ai

Khi API báo timeout và nghi do khoá, câu truy vấn dưới đây liệt kê mỗi tiến trình đang bị chặn cùng tiến trình chặn nó:

```sql
SELECT blocked.pid                    AS blocked_pid,
       now() - blocked.query_start    AS waiting_for,
       left(blocked.query, 60)        AS blocked_query,
       blocking.pid                   AS blocking_pid,
       blocking.state                 AS blocking_state,
       now() - blocking.xact_start    AS blocking_tx_age,
       left(blocking.query, 60)       AS blocking_last_query
FROM pg_stat_activity blocked
JOIN LATERAL unnest(pg_blocking_pids(blocked.pid)) AS b(pid) ON true
JOIN pg_stat_activity blocking ON blocking.pid = b.pid
ORDER BY waiting_for DESC;
```

Cách đọc kết quả:

- Nhiều dòng cùng `blocking_pid` là một transaction đang làm tắc cả hàng đợi. `blocking_state = 'idle in transaction'` nghĩa là nó không làm gì cả, chỉ đang giữ khoá trong lúc ứng dụng làm việc khác.
- `blocking_last_query` là câu **cuối cùng** nó chạy, không nhất thiết là câu đã lấy khoá; nhưng đủ để lần ra đoạn code.
- Xử lý khẩn cấp: `SELECT pg_cancel_backend(pid)` huỷ câu lệnh đang chạy; `SELECT pg_terminate_backend(pid)` đóng hẳn connection (transaction bị rollback). Với tiến trình `idle in transaction`, chỉ `pg_terminate_backend` có tác dụng.

Sau khi xử lý, sửa gốc rễ: transaction không được bao quanh lời gọi HTTP hay thao tác chờ người dùng, và đặt `idle_in_transaction_session_timeout` cho role của ứng dụng.

### 4.5 Khoá dòng và retry trong Spring Data JPA

Repository có thể yêu cầu khoá dòng bằng `@Lock`. Với PostgreSQL, Hibernate dịch các mức khoá như sau: `PESSIMISTIC_WRITE` thành `FOR UPDATE`, `PESSIMISTIC_READ` thành `FOR SHARE`. Gợi ý `jakarta.persistence.lock.timeout` chỉ được hiện thực cho hai giá trị đặc biệt trên PostgreSQL: `0` thành `NOWAIT`, `-2` thành `SKIP LOCKED`.

```java
public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.productId in :ids order by i.productId")   // khoá theo thứ tự id
    List<Inventory> lockAll(@Param("ids") Collection<Long> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))  // SKIP LOCKED
    @Query("select e from EmailOutbox e where e.sentAt is null order by e.id")
    List<EmailOutbox> claimBatch(Pageable page);
}
```

Deadlock và lỗi serialization là lỗi **tạm thời**: chạy lại cả transaction thường thành công. Retry phải bao **bên ngoài** transaction, vì transaction đã lỗi không dùng tiếp được:

```java
@Service
public class CheckoutFacade {

    private final CheckoutService checkout;              // method placeOrder có @Transactional

    public CheckoutFacade(CheckoutService checkout) {
        this.checkout = checkout;
    }

    public OrderId placeOrder(Cart cart) {
        for (int attempt = 1; ; attempt++) {
            try {
                return checkout.placeOrder(cart);         // mỗi lần gọi là một transaction mới
            } catch (ConcurrencyFailureException e) {      // gồm deadlock (40P01) và serialization (40001)
                if (attempt == 3) throw e;
                sleepWithJitter(attempt * 50L);           // tránh các bên cùng thử lại một lúc
            }
        }
    }
}
```

Các quyết định trong code:

1. **Retry ở bean khác** (`CheckoutFacade` gọi `CheckoutService`), để mỗi lần thử đi qua proxy và có transaction mới. Đặt vòng lặp bên trong method `@Transactional` sẽ thử lại trong cùng transaction đã hỏng.
2. **Giới hạn số lần** (3) và **chờ ngẫu nhiên** giữa các lần: deadlock thường xảy ra theo từng đợt tải; thử lại cùng lúc dễ đụng nhau lần nữa.
3. **Chỉ retry lỗi tạm thời.** `ConcurrencyFailureException` của Spring bao các lỗi tranh chấp; không retry lỗi vi phạm ràng buộc hay lỗi nghiệp vụ.
4. **Phần việc bên ngoài database trong transaction phải idempotent** hoặc được đưa ra sau commit (outbox), vì lần thử đầu có thể đã gửi email trước khi bị huỷ.

Kiểm chứng: test tích hợp mở hai luồng cùng đặt hai đơn chứa sản phẩm 101 và 205 theo thứ tự ngược nhau, lặp vài trăm lần; với `order by productId` trong `lockAll`, số lần deadlock (đếm qua `pg_stat_database.deadlocks` trước và sau test) phải bằng 0.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguồn của phần lớn sự cố "request treo" liên quan tới database.

### 5.1 Đọc rồi ghi giá trị tính trong code

- **Triệu chứng:** bán vượt tồn kho, số dư sai, bộ đếm thiếu dưới tải.
- **Nguyên nhân:** lost update: hai transaction đọc cùng giá trị cũ rồi cùng ghi đè.
- **Cách phát hiện:** đối soát dữ liệu; test tải với nhiều luồng cùng thao tác một dòng.
- **Cách sửa:** câu `UPDATE` nguyên tử có điều kiện, `FOR UPDATE`, version, hoặc Serializable.

### 5.2 Khoá theo thứ tự không cố định

- **Triệu chứng:** lỗi `deadlock detected` (SQLSTATE `40P01`) ngẫu nhiên dưới tải.
- **Nguyên nhân:** các transaction khoá cùng tập dòng theo thứ tự khác nhau (theo thứ tự trong giỏ hàng).
- **Cách phát hiện:** log PostgreSQL ghi chi tiết hai câu lệnh tham gia deadlock; bật `log_lock_waits` để thấy các lần chờ khoá vượt `deadlock_timeout`.
- **Cách sửa:** khoá theo thứ tự cố định (theo id); thử lại transaction khi gặp `40P01`.

### 5.3 Giữ khoá trong lúc gọi hệ thống bên ngoài

- **Triệu chứng:** khi cổng thanh toán chậm, mọi đơn cùng sản phẩm treo theo.
- **Nguyên nhân:** `FOR UPDATE` hoặc `UPDATE` trên dòng tồn kho, rồi gọi HTTP trước khi commit: khoá bị giữ suốt thời gian chờ.
- **Cách sửa:** chỉ khoá trong transaction ngắn chứa thao tác database; gọi hệ thống ngoài ở ngoài (giữ chỗ kho bằng trạng thái, bài `@Transactional` bên Spring).

:::pitfall Một migration làm cả hệ thống treo
`ALTER TABLE orders ADD COLUMN ...` cần khoá ACCESS EXCLUSIVE. Nếu đang có một transaction dài đọc `orders`, câu `ALTER` phải chờ, và mọi `SELECT` mới tới sau xếp hàng sau nó. Luôn đặt `SET lock_timeout = '3s'` trước câu lệnh migration để nó tự huỷ thay vì chặn cả hệ thống, rồi thử lại sau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn cách chống ghi đè:**

```text
Thay đổi có thể viết thành một câu UPDATE có điều kiện không?
  có    -> UPDATE ... SET x = x - n WHERE ... AND x >= n  (đơn giản nhất)
  không -> Xung đột có thường xuyên không (cùng dòng bị nhiều người sửa)?
             có    -> SELECT ... FOR UPDATE, khoá theo thứ tự id, transaction ngắn
             không -> Thao tác có kéo dài (người dùng sửa form)?
                        có    -> optimistic locking (version)
                        không -> optimistic hoặc FOR UPDATE đều được; ưu tiên đơn giản
```

| | Pessimistic (`FOR UPDATE`) | Optimistic (version) |
|---|---|---|
| Khi có xung đột | Bên sau chờ | Bên sau thất bại, phải thử lại |
| Giữ khoá | Tới hết transaction | Không |
| Deadlock | Có thể | Không |
| Hợp với | Xung đột nhiều, thao tác ngắn | Xung đột hiếm, thao tác dài hoặc có người dùng |

## 7. Vận hành production

Các công cụ để thấy ai đang chờ ai:

```sql
-- Session đang bị chặn và session đang chặn nó
SELECT blocked.pid      AS blocked_pid,
       left(blocked.query, 60)  AS blocked_query,
       blocking.pid     AS blocking_pid,
       left(blocking.query, 60) AS blocking_query,
       now() - blocking.xact_start AS blocking_tx_age
FROM pg_stat_activity blocked
JOIN LATERAL unnest(pg_blocking_pids(blocked.pid)) AS b(pid) ON true
JOIN pg_stat_activity blocking ON blocking.pid = b.pid;
```

- **Cấu hình nên có**: `log_lock_waits = on` (log các lần chờ khoá quá `deadlock_timeout`), `lock_timeout` cho migration và cho các luồng không được chờ lâu, `idle_in_transaction_session_timeout` để huỷ session mở transaction rồi bỏ quên.
- **Metric**: số lỗi deadlock (`pg_stat_database.deadlocks`), số session ở trạng thái chờ khoá (`wait_event_type = 'Lock'`).
- **Ứng dụng**: retry có giới hạn và backoff cho lỗi `40P01` (deadlock) và `40001` (serialization failure); không retry vô hạn.

## 8. Góc phỏng vấn

Câu hỏi về khoá thường đi cùng một tình huống "bán vượt tồn kho".

:::interview "Optimistic và pessimistic locking khác nhau thế nào? Chọn cái nào để trừ tồn kho?"
Pessimistic khoá dòng trước (`FOR UPDATE`), bên sau chờ; optimistic không khoá, kiểm tra version lúc ghi, bên sau thất bại và thử lại. Với trừ kho: cách đơn giản và đúng nhất là một câu `UPDATE ... SET qty = qty - n WHERE qty >= n`, kiểm tra số dòng cập nhật; logic nhiều bước thì `FOR UPDATE` theo thứ tự id trong transaction ngắn; flash sale cực nóng có thể đưa bộ đếm sang Redis. Optimistic hợp cho thao tác dài của người dùng. Bị trừ điểm: dùng optimistic cho dòng bị tranh chấp cực mạnh (gần như mọi lần đều thất bại và thử lại).
:::

:::interview "Deadlock trong database xảy ra thế nào? Xử lý ra sao?"
Hai transaction mỗi bên giữ một khoá và chờ khoá của bên kia; database kiểm tra đồ thị chờ sau `deadlock_timeout`, huỷ một bên với lỗi `40P01`. Phòng tránh: khoá theo thứ tự cố định, transaction ngắn, không gọi hệ thống ngoài khi giữ khoá; ứng dụng thử lại khi gặp lỗi deadlock. Điểm cộng: nhắc `log_lock_waits`, `pg_blocking_pids`, và khoá bảng của migration.
:::

## Key takeaways

- Khoá dòng được giữ tới hết transaction; đọc thường trong PostgreSQL không bị chặn nhờ MVCC.
- Đọc rồi ghi giá trị tính trong code gây lost update; dùng `UPDATE` nguyên tử có điều kiện hoặc `FOR UPDATE`.
- Deadlock là vòng chờ khoá; database huỷ một bên (`40P01`); phòng tránh bằng khoá theo thứ tự cố định.
- `FOR UPDATE SKIP LOCKED` cho phép nhiều worker lấy job từ một bảng mà không trùng, không chờ.
- Optimistic locking (version) hợp với thao tác dài và xung đột hiếm; đặt `lock_timeout` cho migration.
