---
id: art-database-upsert-batch-writes
slug: database-upsert-batch-writes
title: "Upsert và ghi theo lô: ON CONFLICT, MERGE, ON DUPLICATE KEY và INSERT nhiều dòng"
summary: "Làm chủ Upsert nguyên tử và ghi theo lô: vì sao SELECT rồi INSERT dính race condition, cơ chế ON CONFLICT trên unique index, MERGE (PG 15+), ON DUPLICATE KEY MySQL, bẫy sequence nhảy số, batch JDBC và COPY."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 29
tags: [database, upsert, on-conflict, merge, batch, idempotency, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-43, q-database-44]
relatedArticles: [database-transactions-acid, database-jdbc-basics, database-data-types, database-locking]
---

"Chưa có thì chèn, có rồi thì cập nhật" là mẫu ghi dữ liệu xuất hiện ở khắp mọi hệ thống backend: đồng bộ tồn kho từ nhà cung cấp, cộng điểm thưởng cho khách, lưu cấu hình người dùng, hay chống trùng khi consumer Kafka xử lý lại message. Cách viết trực giác nhất — `SELECT` kiểm tra trước rồi `INSERT` hoặc `UPDATE` — lại vỡ ngay khi hai request chạy song song trên production. Bài viết này giải phẫu cơ chế **Upsert nguyên tử** trên PostgreSQL và MySQL, lý giải các bẫy khó chịu (lỗ hổng sequence, lỗi chạm cùng một dòng hai lần), và chỉ ra cách ghi, xoá hàng triệu dòng theo lô mà không kéo sập database.

*(Đã rành cú pháp `ON CONFLICT`? Bạn có thể lướt nhanh Mục 1–2 để xem sâu cơ chế đồng thời, `MERGE` PostgreSQL 15+, rồi nhảy sang Mục 3–6 cho ghi lô `COPY`, Kafka idempotency trong Spring Boot và Checklist Review PR.)*

## 1. Tổng quan: bài toán ghi đồng thời và bản chất của Upsert

Mục này đặt vấn đề từ các sự cố ghi dữ liệu thực tế trên ShopNow, đồng thời định vị rõ **Upsert** và **ghi theo lô** (batch write) đứng ở đâu trong luồng xử lý.

### 1.1 Những sự cố ghi dữ liệu kinh điển trên ShopNow

Khi lưu lượng ghi tăng cao và nhiều pod Spring Boot chạy song song, đội backend của **ShopNow** vấp hàng loạt lỗi ở tầng ghi:

- **Văng `duplicate key` lúc cao điểm:** Service đồng bộ tồn kho chạy `SELECT` xem SKU đã có chưa rồi mới `INSERT`. Khi hai bản tin cho cùng một SKU mới tới sát nhau, cả hai đều thấy "chưa có", cùng `INSERT` và một bên nổ lỗi `23505`.
- **Cộng điểm thưởng bị hụt:** Hai đơn của cùng một khách hoàn tất đồng thời; cả hai luồng cùng đọc điểm cũ `100`, tự cộng thêm rồi ghi đè kết quả của nhau (**lost update**).
- **Consumer Kafka tạo bản ghi thanh toán trùng:** Khi consumer restart và nhận lại message (cơ chế *at-least-once*), bảng `payments` bị chèn 2 dòng cho cùng một giao dịch.
- **ID đơn hàng nhảy cóc `1, 2, 4, 6`:** Team kế toán phát hiện ID không liền mạch và báo động nghi mất dữ liệu.
- **Cả file nhập tồn kho thất bại:** File có một mã SKU xuất hiện 2 lần làm lệnh `INSERT ... ON CONFLICT` báo lỗi và không ghi được dòng nào.
- **Nhập 2 triệu dòng mất hàng giờ và xoá 50 triệu dòng log làm trễ replica:** Chèn từng dòng một với autocommit và chạy một lệnh `DELETE` khổng lồ duy nhất trong một transaction.

### 1.2 Upsert và ghi theo lô là gì

**Upsert** (*update + insert*) là **một câu lệnh SQL nguyên tử** yêu cầu database: *"hãy chèn dòng mới; nếu vi phạm ràng buộc duy nhất (unique index) thì tự động chuyển sang cập nhật dòng đang có hoặc bỏ qua"*. Thay vì ứng dụng tự hỏi rồi tự ghi, database là người duy nhất quyết định xung đột dựa trên **unique index** (hoặc Primary Key).

**Ghi theo lô** (*batch write*) là gom hàng trăm đến hàng nghìn dòng vào một lệnh hoặc một chuyến gửi mạng (`INSERT ... VALUES (...), (...)`, JDBC `addBatch`, PostgreSQL `COPY`), và ở chiều ngược lại là chia thao tác xoá/cập nhật hàng chục triệu dòng thành nhiều transaction nhỏ.

```text
Nguồn (Kafka / File)    Spring Boot                PostgreSQL
[Trùng, sai thứ tự] --> [Gom lô 500-5.000 dòng] -> [Unique Index]
                        [Khử trùng theo SKU]            |
                                                        v
                                               INSERT ... ON CONFLICT
                                               (Chèn mới / Cập nhật)
```

## 2. Cơ chế Upsert: vì sao SELECT-rồi-INSERT sai và `ON CONFLICT` chạy ra sao

Mục này giải phẫu tận gốc vì sao code kiểm tra rồi chèn luôn hỏng dưới tải đồng thời, cơ chế khoá trên unique index của `ON CONFLICT`, lý do sequence nhảy số, cùng sự khác biệt sống còn giữa `ON CONFLICT`, `MERGE` (PostgreSQL 15+) và `ON DUPLICATE KEY UPDATE` (MySQL).

### 2.1 Vì sao kiểm tra rồi chèn (`SELECT` → `INSERT`) bị race condition

Nhìn đoạn code tưởng như vô hại này trong service tồn kho:

```java
Integer qty = jdbc.query("SELECT qty FROM inv WHERE sku = ?", ...);      // (1)
if (qty == null) {
    jdbc.update("INSERT INTO inv (sku, qty) VALUES (?, ?)", sku, delta); // (2)
} else {
    jdbc.update("UPDATE inv SET qty = ? WHERE sku = ?", qty + delta, sku); // (3)
}
```

Giữa bước `(1)` và bước `(2)`/`(3)` luôn có một khoảng hở thời gian (**check-then-act race condition**):
- **Hai luồng cùng thấy `qty == null` ở `(1)`** rồi cùng `INSERT` ở `(2)`: nếu bảng có unique index, phiên đến sau chờ phiên đầu commit rồi nổ `ERROR: duplicate key value violates unique constraint` (`23505`); nếu bảng quên đánh unique index, cả hai chèn trót lọt tạo ra **hai dòng trùng vĩnh viễn**.
- **Hai luồng cùng đọc `qty = 10` ở `(1)`**, tự cộng ở Java rồi ghi đè ở `(3)`: gây **lost update** (sự cố hụt điểm thưởng).

Bọc đoạn code trên vào `@Transactional` ở mức cô lập mặc định `READ COMMITTED` **không giải quyết được** (xem thêm [Transaction và ACID](database-transactions-acid)): PostgreSQL không khoá một dòng *chưa tồn tại* ở bước `SELECT`, và `SELECT` thường không khoá dòng đã tồn tại. Dùng từ khoá `synchronized` của Java cũng vô tác dụng khi hệ thống chạy nhiều instance/pod.

### 2.2 Cơ chế `INSERT ... ON CONFLICT` của PostgreSQL trên Unique Index

Từ PostgreSQL 9.5+, lệnh **`INSERT ... ON CONFLICT`** giải quyết triệt để bài toán bằng kỹ thuật **chèn thử kết hợp kiểm tra trên B-Tree unique index**:

```sql
INSERT INTO inv AS i (sku, qty)
VALUES ('A', 5), ('C', 3)
ON CONFLICT (sku) DO UPDATE
    SET qty = i.qty + excluded.qty,
        updated_at = now()
RETURNING sku, qty, (xmax = 0) AS inserted;
```

Ba thành phần quan trọng cần nắm rõ trong câu lệnh:
- **`ON CONFLICT (sku)` (conflict target):** Bắt buộc phải khớp chính xác một `UNIQUE INDEX` hoặc ràng buộc (`ON CONFLICT ON CONSTRAINT inv_pkey`). Không có unique index thì PostgreSQL từ chối chạy ngay.
- **Bảng ảo `excluded`:** Chứa giá trị của dòng *đang định chèn* nhưng bị xung đột. `i.qty` (qua alias `AS i`) là giá trị hiện có trong bảng. Phép cộng `i.qty + excluded.qty` chạy trực tiếp bên trong database nên triệt tiêu hoàn toàn lost update.
- **`RETURNING` và mẹo `(xmax = 0)`:** Trả về kết quả sau ghi; với dòng vừa chèn mới, cột hệ thống `xmax` bằng `0` (`inserted = true`), còn dòng bị cập nhật có `xmax` khác `0` (`inserted = false`). Riêng với **`ON CONFLICT DO NOTHING RETURNING ...`**, PostgreSQL **không trả về bất kỳ dòng nào** cho các bản ghi bị bỏ qua (nếu cần lấy ID dòng đã có, phải chạy thêm `SELECT`).

Điều đáng giá nhất của `ON CONFLICT` nằm ở **hành vi khi hai phiên chạy đồng thời** trên cùng một SKU chưa tồn tại (đã đo thực tế trên PostgreSQL 17):

```flow
title: Hai phiên đồng thời upsert cùng một SKU mới bằng ON CONFLICT
actors: Phiên A, Unique Index (sku), PostgreSQL Heap, Phiên B
Phiên A -> Unique Index (sku): BEGIN; INSERT ('X', 5) ON CONFLICT | Chưa thấy 'X': chèn thử và giữ khoá trên mục index 'X'.
Phiên A -> PostgreSQL Heap: Ghi phiên bản dòng ('X', 5) chưa commit
Phiên B -> Unique Index (sku): INSERT ('X', 2) ON CONFLICT DO UPDATE SET qty = i.qty + excluded.qty
Unique Index (sku) -> Phiên B: Phát hiện 'X' đang được Phiên A chèn! | B tự động ĐỨNG CHỜ A (đo thực tế chờ 2,35 giây).
Phiên A -> PostgreSQL Heap: COMMIT | Dòng ('X', 5) chính thức có hiệu lực và nhả khoá.
Unique Index (sku) -> PostgreSQL Heap: Đánh thức Phiên B, chuyển sang nhánh DO UPDATE: 5 + 2 = 7
PostgreSQL Heap --> Phiên B: Trả ('X', qty=7, inserted=false) | Không lỗi duplicate key, không mất cập nhật!
note: SELECT rồi INSERT ở cùng tình huống sẽ làm B nổ lỗi 23505 hoặc tạo dòng trùng
```

**Cập nhật có điều kiện (`DO UPDATE ... WHERE`):** Khi bản tin từ nhà cung cấp hoặc Kafka có thể đến sai thứ tự thời gian, thêm điều kiện `WHERE` ngay sau `DO UPDATE` để chặn bản tin cũ ghi đè dữ liệu mới hơn:

```sql
INSERT INTO supplier_stock AS s (sku, qty, source_ts)
VALUES (:sku, :qty, :sourceTs)
ON CONFLICT (sku) DO UPDATE
    SET qty = excluded.qty, source_ts = excluded.source_ts, updated_at = now()
    WHERE s.source_ts < excluded.source_ts -- chỉ ghi khi bản tin mới hơn
RETURNING sku;
```

Nếu điều kiện `WHERE` sai (bản tin cũ đến muộn), lệnh vẫn thành công, không ghi đè dòng cũ và `RETURNING` trả về 0 dòng để ứng dụng dễ phân biệt.

### 2.3 Bẫy Sequence nhảy số (gap) và lỗi "cannot affect row a second time"

Hai hiện tượng sau khiến rất nhiều đội dự án bất ngờ khi đưa `ON CONFLICT` lên production:

**1. Lỗ hổng Sequence (ID nhảy cóc):** Xét bảng có cột `id bigint GENERATED ALWAYS AS IDENTITY` và `sku UNIQUE`. Khi bạn chèn liên tiếp và có xung đột, giá trị sequence bị tiêu thụ như sau:

```text
Thao tác SQL                         | Sequence cấp | Kết quả bảng
-------------------------------------+--------------+----------------
INSERT 'A'                           | id = 1       | (1, 'A')
INSERT 'B'                           | id = 2       | (2, 'B')
INSERT 'A' ON CONFLICT DO NOTHING    | id = 3 (vứt) | Bỏ qua (trùng)
INSERT 'C'                           | id = 4       | (4, 'C')
INSERT 'C' ON CONFLICT DO NOTHING    | id = 5 (vứt) | Bỏ qua (trùng)
INSERT 'D'                           | id = 6       | (6,'D') 1,2,4,6
```

Tại sao? Vì **Sequence cấp số mới trước khi database kiểm tra unique index**, và sequence **chạy ngoài transaction** để tránh biến thành nút cổ chai khoá toàn cục (transaction rollback cũng để lại lỗ hổng tương tự). Điều này là hoàn toàn bình thường — không hề mất dữ liệu! Hệ quả quan trọng:
- Bảng upsert nhiều (đa số là conflict) sẽ "đốt" sequence rất nhanh → **luôn dùng `BIGINT`** (`BIGSERIAL` / `GENERATED ALWAYS AS IDENTITY`), tuyệt đối tránh `INT` (tràn ở ~2,1 tỷ).
- Nếu nghiệp vụ pháp lý bắt buộc số chứng từ/hoá đơn không có lỗ hổng, **đừng dùng sequence** (và tuyệt đối không dùng `MAX(id) + 1`), mà tạo bảng đếm riêng `UPDATE invoice_counters SET last_no = last_no + 1 RETURNING last_no` trong cùng transaction (chấp nhận tuần tự hoá việc xuất số).

**2. Lỗi `ON CONFLICT DO UPDATE command cannot affect row a second time`:** Trong cùng một câu lệnh `INSERT ... VALUES ('A', 1), ('A', 2) ON CONFLICT (sku) DO UPDATE ...`, PostgreSQL **cấm cập nhật cùng một dòng hai lần** vì kết quả sẽ phụ thuộc vào thứ tự xử lý ngẫu nhiên. Cả lô sẽ thất bại và rollback sạch (riêng `DO NOTHING` bỏ qua dòng thứ hai mà không lỗi). Cách xử lý chuẩn là **khử trùng theo khoá trong lô** trước khi upsert (cộng dồn bằng `GROUP BY` hoặc lấy bản mới nhất bằng `DISTINCT ON`):

```sql
INSERT INTO inv AS i (sku, qty)
SELECT sku, sum(qty)
FROM (VALUES ('A', 1), ('A', 2), ('B', 4)) AS v(sku, qty)
GROUP BY sku                                 -- khử trùng 'A' -> 3 trước khi ghi
ON CONFLICT (sku) DO UPDATE SET qty = i.qty + excluded.qty;
```

### 2.4 `MERGE` (PostgreSQL 15+) và MySQL `ON DUPLICATE KEY UPDATE`

**`MERGE` (chuẩn SQL, có từ PostgreSQL 15+):** Đối chiếu một nguồn dữ liệu với bảng đích và hỗ trợ đồng thời cả `UPDATE`, `INSERT` lẫn **`DELETE`** (PostgreSQL 17+ bổ sung `RETURNING merge_action()` để biết mỗi dòng vừa bị `INSERT`, `UPDATE` hay `DELETE`):

```sql
MERGE INTO inv AS t
USING (VALUES ('A', 0), ('B', 7), ('E', 2)) AS s(sku, qty)
ON t.sku = s.sku
WHEN MATCHED AND s.qty = 0 THEN DELETE
WHEN MATCHED THEN UPDATE SET qty = s.qty
WHEN NOT MATCHED THEN INSERT (sku, qty) VALUES (s.sku, s.qty)
RETURNING merge_action(), t.sku; -- từ PostgreSQL 17+
```

Điểm khác biệt cực kỳ quan trọng: `MERGE` đối chiếu bằng điều kiện `ON` tuỳ ý chứ không gắn chặt vào unique index, nên **không có cơ chế đứng chờ rồi tự chuyển nhánh** như `ON CONFLICT`. Hai phiên `MERGE` chạy đồng thời cho cùng một SKU mới vẫn có thể văng lỗi `duplicate key`! Do đó: dùng **`ON CONFLICT`** cho API/consumer đồng thời, và chỉ dùng **`MERGE`** cho các job đồng bộ một luồng (ETL, đối soát có cả nhánh `DELETE`).

**MySQL 8.4 (`ON DUPLICATE KEY UPDATE`):**

```sql
-- MySQL 8.0.19+: dùng alias dòng AS new (thay cho VALUES(qty) đã lỗi thời)
INSERT INTO inv (sku, qty) VALUES ('A', 5), ('C', 3) AS new
ON DUPLICATE KEY UPDATE qty = inv.qty + new.qty;
```

Bốn điểm khác biệt cần nhớ khi làm việc trên MySQL:
1. `ON DUPLICATE KEY UPDATE` kích hoạt khi xung đột với **bất kỳ unique index nào** trên bảng (không chỉ định riêng được 1 cột như PostgreSQL). Nếu bảng có cả `PK (id)` lẫn `UNIQUE (sku)`, cẩn thận cập nhật nhầm dòng.
2. `AUTO_INCREMENT` cũng nhảy số khi gặp xung đột tương tự PostgreSQL; và hàm `ROW_COUNT()` tính `1` cho mỗi dòng chèn mới nhưng tính **`2`** cho mỗi dòng được cập nhật.
3. Khi lô có hai dòng trùng khoá, MySQL không báo lỗi mà xử lý tuần tự từ trái sang phải.
4. **Tránh `INSERT IGNORE` và `REPLACE`:** `INSERT IGNORE` âm thầm biến cả các lỗi dữ liệu (chuỗi quá dài, sai kiểu) thành cảnh báo; còn `REPLACE` thực chất **xoá dòng cũ rồi chèn dòng mới** — làm thay đổi ID, mất giá trị các cột không liệt kê và kích hoạt `ON DELETE CASCADE` ở bảng con!

## 3. Cơ chế ghi và xoá theo lô: Multi-row `VALUES`, JDBC Batch và `COPY`

Mục này giải thích vì sao chèn 10.000 dòng từng câu một lại chậm hơn gần 80 lần so với ghi theo lô, và cách xoá hàng chục triệu dòng mà không gây trễ Read Replica.

### 3.1 So sánh 3 tầng nạp dữ liệu (Round-trip & WAL `fsync`)

Chi phí lớn nhất khi chèn dữ liệu hàng loạt không nằm ở CPU mà ở **số chuyến khứ hồi mạng TCP (round-trip)** và **số lần đồng bộ WAL xuống đĩa (`fsync`)** khi commit:

```text
Nạp 10.000 dòng vào PostgreSQL 17 (số đo thực tế từ bài JDBC cơ bản):

1. Từng lệnh + autocommit (10.000 round-trip + 10.000 WAL fsync)
   App --[1]--> DB --[fsync]--> App ... (lặp 10.000 lần)   ~ 7.843 ms

2. JDBC addBatch / Multi-row VALUES trong 1 tx (10 lô x 1.000 dòng)
   App ==[1.000 dòng]==> DB ... (10 lô, 1 lần WAL fsync)   ~ 94–98 ms

3. PostgreSQL COPY qua CopyManager (1 luồng stream nhị phân/CSV)
   App ====[Stream thẳng vào Heap, bỏ parser SQL]====> DB  ~ 18 ms
```

Trên **PostgreSQL** (`pgjdbc`), `addBatch()` mặc định đã pipeline nhiều lệnh rất nhanh (**98 ms** cho 10.000 dòng), bật thêm `reWriteBatchedInserts=true` trong JDBC URL sẽ gom thành `INSERT ... VALUES (...), (...)` nhiều dòng giúp nhanh thêm nữa (**94 ms**, đặc biệt rõ khi mạng có độ trễ cao). Trên **MySQL** (`mysql-connector-j`), `addBatch()` mặc định vẫn gửi **từng lệnh lẻ** (**3.848 ms**); bạn bắt buộc phải thêm **`rewriteBatchedStatements=true`** vào JDBC URL để kéo xuống **103 ms** (chi tiết ở bài [JDBC cơ bản](database-jdbc-basics)).

Với bài toán nhập file hàng triệu dòng cần Upsert trên PostgreSQL, mẫu nhanh và sạch nhất là **`COPY` vào bảng tạm → khử trùng → Upsert 1 lần**:

```sql
CREATE TEMP TABLE price_stage (sku varchar(20), price_vnd numeric(14,0)) ON COMMIT DROP;
-- Ứng dụng đẩy luồng CSV vào bảng tạm qua PGConnection.getCopyAPI().copyIn(...)
COPY price_stage FROM STDIN WITH (FORMAT csv, HEADER true);

INSERT INTO product_prices AS p (sku, price_vnd)
SELECT DISTINCT ON (sku) sku, price_vnd
FROM price_stage
ORDER BY sku                                           -- khử trùng khoá trong file
ON CONFLICT (sku) DO UPDATE
    SET price_vnd = excluded.price_vnd
    WHERE p.price_vnd IS DISTINCT FROM excluded.price_vnd; -- bỏ qua nếu giá không đổi
```

Để ý điều kiện cuối `WHERE p.price_vnd IS DISTINCT FROM excluded.price_vnd`: nếu 90% sản phẩm trong file không đổi giá, dòng này giúp PostgreSQL **không ghi phiên bản tuple MVCC mới**, tiết kiệm rất lớn WAL và tránh phình bảng (*bloat*).

### 3.2 Xoá và cập nhật hàng chục triệu dòng theo lô

Chạy một câu duy nhất `DELETE FROM app_logs WHERE created_at < now() - interval '180 days'` trên 50 triệu dòng là thảm hoạ production: nó giữ khoá hàng chục triệu dòng suốt hàng chục phút, xả một khối lượng WAL khổng lồ làm Read Replica tụt lại phía sau, giữ snapshot cũ cản `VACUUM` dọn rác, và nếu đứt kết nối giữa chừng thì mất thêm hàng chục phút để rollback!

Cách làm chuẩn là **xoá theo lô nhỏ 5.000 dòng mỗi transaction ngắn** (có index trên `created_at`), nghỉ nhẹ giữa các lô và dừng nếu replica lag tăng:

```sql
-- Lặp ở tầng ứng dụng tới khi số dòng bị xoá = 0 (mỗi vòng tự commit)
WITH doomed AS (
    SELECT id FROM app_logs
    WHERE created_at < now() - interval '180 days'
    ORDER BY id
    LIMIT 5000
)
DELETE FROM app_logs l USING doomed d WHERE l.id = d.id;
```

Với bảng log/sự kiện sinh theo thời gian, giải pháp tối ưu hơn cả xoá lô là **phân vùng theo tháng** (*time-based partitioning*) rồi chạy `DROP TABLE app_logs_2026_05` — xoá tức thì trong vài mili giây, không sinh dead tuple (xem [Phân vùng và sharding](database-partitioning-sharding)).

## 4. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này đưa Upsert vào hai bài toán quen thuộc nhất của backend Java/Spring: **xử lý message Kafka idempotent**, **tránh bẫy `JpaRepository.save()`**, và viết **Integration Test đồng thời** với Testcontainers.

### 4.1 Consumer Kafka idempotent bằng `ON CONFLICT DO NOTHING`

Kafka mặc định giao tin theo cơ chế *at-least-once* (một sự kiện có thể tới consumer 2 lần). Cách xử lý sạch nhất là ghi nhận `event_id` bằng `ON CONFLICT DO NOTHING` và thực hiện nghiệp vụ cộng điểm trong **cùng một `@Transactional`**:

```java
@Transactional
public void onOrderCompleted(OrderCompletedEvent event) {
    // Bước 1: Đánh dấu đã xử lý nguyên tử dựa trên PK event_id
    int inserted = jdbc.update(
        "INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING",
        event.eventId()
    );
    if (inserted == 0) {
        return; // Message đã xử lý trước đó -> bỏ qua an toàn
    }
    // Bước 2: Cộng điểm nguyên tử trong cùng transaction
    jdbc.update("""
        INSERT INTO loyalty_points AS p (customer_id, points) VALUES (?, ?)
        ON CONFLICT (customer_id) DO UPDATE
            SET points = p.points + excluded.points
        """, event.customerId(), event.points());
}
```

Vì cả hai câu nằm trong cùng một transaction, không bao giờ có chuyện đã đánh dấu `processed_events` mà chưa cộng điểm (hoặc ngược lại). Nếu hai consumer nhận trùng một `event_id` cùng lúc, phiên thứ hai sẽ đứng chờ ở unique index của `processed_events`, nhận về `inserted == 0` sau khi phiên đầu commit và thoát êm.

### 4.2 Cẩn thận với `JpaRepository.save()` và Hibernate Batch

Rất nhiều team dùng Spring Data JPA bị dính hai bẫy ngầm:
1. **Gọi `repository.save(entity)` với khoá chính gán tay (như `sku`):** Hibernate không biết bản ghi đã tồn tại hay chưa nên gọi `EntityManager.merge()` → phát sinh `SELECT` trước rồi mới quyết định `INSERT` hay `UPDATE` — tức là quay lại đúng lỗ hổng check-then-act! Khi cần upsert đồng thời trong JPA, hãy viết `@Query(nativeQuery = true)` (lưu ý native query không tự làm mới entity đang nằm trong persistence context) hoặc dùng `JdbcTemplate.batchUpdate`:

```java
public interface StockRepository extends JpaRepository<SupplierStock, String> {

    @Modifying
    @Query(value = """
        INSERT INTO supplier_stock AS s (sku, qty, source_ts)
        VALUES (:sku, :qty, :ts)
        ON CONFLICT (sku) DO UPDATE
            SET qty = excluded.qty, source_ts = excluded.source_ts
            WHERE s.source_ts < excluded.source_ts
        """, nativeQuery = true)
    int upsert(@Param("sku") String sku, @Param("qty") int qty, @Param("ts") Instant ts);
}
```

2. **Hibernate tắt ngầm batch insert khi dùng `GenerationType.IDENTITY`:** Vì Hibernate cần lấy ID sinh ra ngay sau từng câu `INSERT` để quản lý entity trong persistence context, cấu hình `hibernate.jdbc.batch_size` bị vô hiệu hoá hoàn toàn với cột `IDENTITY`. Bảng cần ghi lô lớn qua Hibernate nên dùng `@SequenceGenerator` với `allocationSize = 50`, hoặc chuyển hẳn sang `JdbcTemplate.batchUpdate` kèm `reWriteBatchedInserts=true`.

### 4.3 Integration Test kiểm chứng Upsert đồng thời bằng Testcontainers

Bạn có thể tái hiện kịch bản 2 request bắn song song vào cùng một SKU chưa tồn tại ngay trong JUnit 5 để chứng minh `ON CONFLICT` không nổ `23505` và không bị lost update:

```java
@SpringBootTest
@Testcontainers
class ConcurrentUpsertIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired JdbcClient jdbc;

    @Test
    void concurrentUpsertsOnNewSkuAccumulateWithoutDuplicateError() throws Exception {
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        Runnable upsert = () -> {
            ready.countDown();
            try { start.await(); } catch (InterruptedException ignored) {}
            jdbc.sql("""
                INSERT INTO inv AS i (sku, qty) VALUES ('SKU-X', 5)
                ON CONFLICT (sku) DO UPDATE SET qty = i.qty + excluded.qty
                """).update();
        };

        try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<?> f1 = exec.submit(upsert);
            Future<?> f2 = exec.submit(upsert);
            ready.await(); start.countDown(); // bắn cùng thời điểm
            f1.get(); f2.get();
        }
        int totalQty = jdbc.sql("SELECT qty FROM inv WHERE sku = 'SKU-X'")
                           .query(Integer.class).single();
        assertThat(totalQty).isEqualTo(10); // cộng đủ 5 + 5, không lỗi 23505
    }
}
```

## 5. Bẫy thường gặp và sự cố

### 5.1 Kiểm tra rồi chèn (`SELECT` → `INSERT`) hoặc dùng `JpaRepository.save()`

- **Triệu chứng:** Thỉnh thoảng văng `DuplicateKeyException` (`23505`) khi traffic tăng, hoặc phát sinh bản ghi trùng nếu bảng thiếu unique index.
- **Nguyên nhân:** Khoảng hở thời gian giữa `SELECT` và `INSERT` cho phép hai phiên cùng đi vào nhánh chèn; transaction `READ COMMITTED` không khoá dòng chưa tồn tại.
- **Cách phát hiện:** Tìm log lỗi `23505`, rà soát code có mẫu `findBy...` rồi `save(...)` / `insert(...)`, hoặc truy vấn `GROUP BY sku HAVING count(*) > 1`.
- **Cách sửa:** Đảm bảo có `UNIQUE INDEX` đúng trên khoá nghiệp vụ và thay bằng một lệnh `INSERT ... ON CONFLICT` (PostgreSQL) hoặc `ON DUPLICATE KEY UPDATE` (MySQL).

### 5.2 Đọc–cộng ở Java rồi ghi đè (Lost Update)

- **Triệu chứng:** Điểm thưởng, số dư, số lượng tồn kho bị thiếu hụt dần so với tổng lịch sử giao dịch.
- **Nguyên nhân:** Hai luồng cùng đọc giá trị cũ `100`, tự tính ở ứng dụng rồi ghi đè giá trị của nhau.
- **Cách phát hiện:** Đối soát tổng thực tế với bảng lịch sử giao dịch (`ledger`), hoặc viết test đồng thời với `CountDownLatch`.
- **Cách sửa:** Đẩy phép cộng dồn xuống thẳng SQL (`SET points = p.points + excluded.points`) hoặc dùng khoá bi quan `SELECT ... FOR UPDATE` (xem [Khoá trong database](database-locking)).

### 5.3 Trùng khoá trong cùng lô Upsert và Deadlock do lệch thứ tự khoá

- **Triệu chứng:** Lệnh ghi lô thất bại toàn bộ với lỗi `ON CONFLICT DO UPDATE command cannot affect row a second time`, hoặc xuất hiện `40P01 deadlock detected` khi hai lô upsert chạy song song.
- **Nguyên nhân:** Một khoá xuất hiện từ 2 lần trở lên trong cùng lệnh `INSERT`, hoặc hai transaction upsert cập nhật các khoá theo thứ tự ngược nhau (phiên 1 khoá `A` rồi chờ `B`, phiên 2 khoá `B` rồi chờ `A`).
- **Cách phát hiện:** Kiểm tra log lỗi `21000` / `40P01` và kiểm tra trùng khoá trong file/danh sách đầu vào.
- **Cách sửa:** Khử trùng theo khoá xung đột (`GROUP BY` / `DISTINCT ON` hoặc gộp bằng `Map` ở Java) **và sắp xếp toàn bộ lô theo thứ tự khoá tăng dần** trước khi gửi xuống database.

### 5.4 Chạy một lệnh `DELETE` / `UPDATE` hàng chục triệu dòng trong một transaction

- **Triệu chứng:** Read Replica tụt hậu nhiều phút, bảng phình to (`bloat`), truy vấn bình thường chậm theo, và nếu job bị huỷ thì database đứng hình nhiều phút để rollback.
- **Nguyên nhân:** Một transaction giữ khoá và snapshot quá lâu đồng thời đẩy lượng WAL khổng lồ trong một lần commit.
- **Cách phát hiện:** Soi thời lượng transaction dài nhất trong `pg_stat_activity` và biểu đồ replication lag.
- **Cách sửa:** Chia thành các lô `5.000` dòng mỗi transaction ngắn có index hỗ trợ, nghỉ giữa các lô; với dữ liệu thời gian hãy phân vùng và `DROP` phân vùng cũ.

:::pitfall MERGE không thay được ON CONFLICT khi ghi đồng thời
Nhiều đội nâng cấp lên PostgreSQL 15+ vội thay `ON CONFLICT` bằng `MERGE` cho gọn, nhưng `MERGE` **không có cơ chế chờ phiên trước rồi tự chuyển sang nhánh UPDATE**. Khi hai request đồng thời chạy `MERGE` cho cùng một khoá mới, một bên vẫn sẽ văng lỗi `23505 duplicate key`. Hãy chỉ dùng `MERGE` cho job đồng bộ một luồng, còn mọi API và consumer chạy song song bắt buộc dùng `ON CONFLICT`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng so sánh một lần duy nhất các cơ chế Upsert trên PostgreSQL và MySQL:

| Cơ chế | Nguyên tử khi đồng thời | Hỗ trợ `DELETE` | Điểm cần lưu ý |
|---|---|---|---|
| `SELECT` rồi `INSERT`/`UPDATE` | Không | Có | Dính race condition & lost update nếu không khoá tường minh |
| `ON CONFLICT DO UPDATE` (PG) | **Có** | Không | Lựa chọn mặc định cho upsert đồng thời trên PostgreSQL |
| `ON CONFLICT DO NOTHING` (PG) | **Có** | Không | Chuẩn cho idempotent insert; `RETURNING` rỗng ở dòng bị bỏ qua |
| `MERGE` (PG 15+) | Không đảm bảo | **Có** | Chỉ dùng cho job đồng bộ một luồng (ETL, đối soát) |
| `ON DUPLICATE KEY UPDATE` (MySQL) | **Có** | Không | Bắt xung đột trên **mọi** unique index của bảng |
| `INSERT IGNORE` (MySQL) | Có | Không | Nuốt luôn lỗi truncation/kiểu dữ liệu → **tránh dùng** |
| `REPLACE` (MySQL) | Có | Xoá rồi chèn | Đổi ID, mất cột cũ, kích hoạt `ON DELETE CASCADE` → **tránh dùng** |

**Khi nào KHÔNG nên dùng Upsert:**
- **Khi "đã tồn tại" là lỗi nghiệp vụ rõ ràng:** Ví dụ người dùng đăng ký một `email` đã có người sử dụng — tuyệt đối không dùng Upsert để ghi đè tài khoản người khác! Hãy chạy `INSERT` thường và bắt `DuplicateKeyException` (`23505`) để trả lỗi `409 Conflict`.
- **Khi bảng chưa có khoá duy nhất tự nhiên:** Upsert chỉ đúng khi unique index phản ánh chính xác khái niệm "cùng một thực thể nghiệp vụ".
- **Khi quy trình cập nhật phức tạp trải rộng nhiều bảng** (ví dụ trừ kho + tạo bút toán sổ cái + kiểm tra hạn mức): hãy dùng transaction kết hợp khoá dòng tường minh (`SELECT ... FOR UPDATE`) thay vì cố nhồi vào một câu Upsert.

Cây quyết định nhanh khi thiết kế luồng ghi:

```text
Cần ghi "chưa có thì chèn, có rồi thì cập nhật"?
  |-- Trùng khoá là lỗi nghiệp vụ (vd: đăng ký email)?
  |     -> INSERT thường + bắt lỗi 23505 (409 Conflict)
  |-- Ghi đồng thời từ nhiều API / Kafka consumer?
  |     -> Unique Index + PG ON CONFLICT / MySQL ON DUPLICATE KEY
  |        * Cộng dồn     -> SET x = tbl.x + excluded.x
  |        * Sai thứ tự   -> DO UPDATE ... WHERE tbl.ts < excluded.ts
  |-- Job đồng bộ 1 luồng cần cả nhánh DELETE?
  |     -> MERGE (PostgreSQL 15+)
  |-- Nạp hàng trăm nghìn / triệu dòng?
  |     -> Khử trùng + xếp khoá -> Batch VALUES hoặc COPY + TEMP TABLE
  +-- Xoá / backfill hàng chục triệu dòng?
        -> Chia lô 5.000 dòng/tx (có index) hoặc DROP PARTITION
```

## 7. Checklist khi Review PR có Upsert và Batch Write

- **Đã có `UNIQUE INDEX` đúng khoá nghiệp vụ chưa?** Kiểm tra file Flyway: `ON CONFLICT (col)` bắt buộc khớp một unique index thật; trên MySQL kiểm tra bảng không vô tình có nhiều unique index gây cập nhật nhầm.
- **Có mẫu `findBy...` rồi `save(...)` hay cộng dồn ở tầng Java không?** Yêu cầu chuyển sang Upsert nguyên tử (`SET x = x + excluded.x`) thay vì tính trong Java hay gọi `JpaRepository.save()` cho entity gán ID tay.
- **Lô Upsert đã được khử trùng và sắp xếp theo khoá chưa?** Chống lỗi `cannot affect row a second time` trên PostgreSQL và ngăn deadlock khi nhiều lô chạy song song.
- **Bản tin ngoài có thể đến sai thứ tự đã có `DO UPDATE ... WHERE` chưa?** Kiểm tra xem `DO UPDATE` có điều kiện so sánh `source_ts` / `version` hoặc `IS DISTINCT FROM` để tránh ghi đè dữ liệu mới và tránh ghi MVCC thừa không.
- **Cấu hình JDBC URL cho batch và ID đã chuẩn chưa?** Kiểm tra `reWriteBatchedInserts=true` (PG) hoặc `rewriteBatchedStatements=true` (MySQL), dùng `BIGINT` cho cột ID có sequence, và tránh `GenerationType.IDENTITY` nếu batch qua Hibernate.

## 8. Góc phỏng vấn

:::interview "Hai request cùng lúc tạo bản ghi tồn kho cho một SKU chưa tồn tại. Code SELECT rồi INSERT sai ở đâu và sửa thế nào?"
Trả lời đi thẳng vào bản chất đồng thời và cơ chế unique index:

1. **Lỗi cốt lõi (Check-then-Act Race Condition):** Cả hai request cùng chạy `SELECT` thấy "chưa có", rồi cùng chạy `INSERT`. Nếu có unique index thì một bên nổ lỗi `23505 duplicate key`; nếu quên unique index thì tạo 2 dòng trùng vĩnh viễn. Nếu đã có dòng mà cả hai đọc `qty` ra Java cộng rồi ghi lại thì dính **lost update**.
2. **Vì sao `@Transactional` (`READ COMMITTED`) và `synchronized` không cứu được:** Transaction mặc định không khoá dòng chưa tồn tại; còn `synchronized` chỉ có tác dụng trong 1 JVM, vô nghĩa khi chạy nhiều instance/pod.
3. **Cách sửa chuẩn:** Đánh `UNIQUE INDEX` trên `sku` và dùng một lệnh nguyên tử: `INSERT INTO inv AS i (sku, qty) VALUES (?, ?) ON CONFLICT (sku) DO UPDATE SET qty = i.qty + excluded.qty`. PostgreSQL giữ khoá trên mục unique index trong lúc phiên A chèn; phiên B tự động đứng chờ phiên A commit rồi rẽ sang nhánh `DO UPDATE` cộng dồn trực tiếp trong SQL.

**Follow-up hay gặp:**
- *"Vì sao cột ID tự tăng lại bị nhảy cóc (1, 2, 4, 6) khi dùng `ON CONFLICT`?"* → Vì PostgreSQL cấp số từ **Sequence** *trước* khi biết lệnh `INSERT` có gặp xung đột hay không, và Sequence chạy ngoài transaction nên không bao giờ thu hồi số đã cấp (rollback cũng gây lỗ hổng). Không có dữ liệu bị mất; luôn dùng `BIGINT` cho bảng upsert nhiều, còn nếu luật yêu cầu số hoá đơn liên tục phải dùng bảng đếm riêng cập nhật trong transaction.
- *"`MERGE` (PostgreSQL 15+) có thay thế được `ON CONFLICT` trong kịch bản đồng thời này không?"* → **Không.** `MERGE` đối chiếu theo điều kiện `ON` tuỳ ý chứ không gắn vào cơ chế chờ trên unique index như `ON CONFLICT`, nên hai phiên `MERGE` cùng chèn một SKU mới vẫn có thể văng lỗi `duplicate key`. `MERGE` chỉ nên dùng cho job đồng bộ một luồng (đặc biệt khi cần cả nhánh `DELETE`).

**Bị trừ điểm:** Đề xuất dùng `synchronized` trong Java, gọi `JpaRepository.save()` của Spring Data (thực chất vẫn `SELECT` trước), hoặc đề xuất dùng `REPLACE INTO` trên MySQL mà không biết hậu quả đổi ID và kích hoạt `ON DELETE CASCADE`.
:::

:::interview "Lệnh Upsert hàng loạt báo 'cannot affect row a second time', và làm sao để Kafka consumer xử lý message idempotent khi broker giao at-least-once?"
Chia làm hai ý rạch ròi, có giải pháp áp dụng ngay:

1. **Trị lỗi `cannot affect row a second time`:** Trong cùng một câu lệnh `INSERT ... ON CONFLICT DO UPDATE`, PostgreSQL cấm cập nhật cùng một dòng hai lần (vì kết quả phụ thuộc thứ tự ngẫu nhiên), làm cả lô thất bại. Phải **khử trùng lô theo khoá xung đột** trước khi gửi — bằng `GROUP BY` (khi cần cộng dồn) hoặc `DISTINCT ON` (khi lấy bản mới nhất) — và sắp xếp lô theo khoá để tránh deadlock.
2. **Làm Kafka consumer idempotent:** Tạo bảng `processed_events (event_id UUID PRIMARY KEY)`. Trong **cùng một transaction** với nghiệp vụ chính, chạy `INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING`. Nếu số dòng chèn được là `0` thì bỏ qua ngay; nếu là `1` mới chạy lệnh cộng điểm/ghi sổ. Hoặc dùng chính mã giao dịch nghiệp vụ (`payment_id`) làm `UNIQUE` trên bảng đích. Nếu hai consumer xử lý trùng message cùng lúc, phiên thứ hai chờ trên unique index rồi nhận `0` dòng và bỏ qua an toàn.

**Follow-up hay gặp:**
- *"Vì sao Sequence trong PostgreSQL lại được thiết kế chạy ngoài transaction?"* → Để tránh tuần tự hoá mọi lệnh `INSERT` vào cùng một bảng. Nếu transaction A giữ khoá trên Sequence tới khi commit mới nhả, toàn bộ các request khác sẽ phải xếp hàng chờ A xong mới lấy được ID tiếp theo, làm tê liệt throughput ghi.
- *"Làm sao xoá an toàn 50 triệu dòng log cũ trên bảng `processed_events` hay `app_logs`?"* → Tuyệt đối không chạy một lệnh `DELETE` khổng lồ (giữ khoá lâu, trễ replica, cản `VACUUM`). Chia thành các lô `5.000` dòng mỗi transaction ngắn (`WITH doomed AS (SELECT id ... LIMIT 5000) DELETE ...`) có index hỗ trợ và theo dõi replication lag; tối ưu nhất cho dữ liệu theo thời gian là phân vùng theo tháng rồi `DROP PARTITION`.

**Bị trừ điểm:** Kiểm tra trùng message bằng `SELECT` trước rồi mới xử lý mà không có ràng buộc `UNIQUE`, hoặc dùng `MAX(id) + 1` để tạo số liên tục.
:::

## Key takeaways

- `SELECT` rồi `INSERT`/`UPDATE` luôn dính race condition và lost update; hãy để `UNIQUE INDEX` quyết định xung đột bằng một lệnh Upsert nguyên tử.
- `ON CONFLICT DO UPDATE` làm phiên sau chờ phiên trước commit rồi rẽ nhánh cập nhật (`x = tbl.x + excluded.x`); thêm `WHERE` để bỏ qua bản tin cũ.
- Sequence cấp số trước khi kiểm tra conflict và chạy ngoài transaction nên ID nhảy cóc là bình thường (dùng `BIGINT`); lô upsert phải khử trùng và xếp khoá.
- `MERGE` (PG 15+) hỗ trợ `DELETE` nhưng không an toàn khi chèn đồng thời như `ON CONFLICT`; trên MySQL dùng `ON DUPLICATE KEY UPDATE`, tránh `REPLACE`.
- Nạp lớn dùng batch (`reWriteBatchedInserts=true` / `rewriteBatchedStatements=true`) hoặc `COPY` vào bảng tạm; xoá hàng triệu dòng theo lô hoặc `DROP PARTITION`.
- Làm Kafka consumer idempotent bằng `processed_events` (`ON CONFLICT DO NOTHING`) nằm chung một `@Transactional` với lệnh ghi nghiệp vụ.
