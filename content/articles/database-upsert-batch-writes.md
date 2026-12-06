---
id: art-database-upsert-batch-writes
slug: database-upsert-batch-writes
title: "Upsert và ghi theo lô: ON CONFLICT, MERGE, ON DUPLICATE KEY và INSERT nhiều dòng"
summary: "Ghi 'có thì cập nhật, chưa có thì chèn' an toàn khi đồng thời: ON CONFLICT, MERGE, ON DUPLICATE KEY UPDATE; vì sao kiểm tra rồi chèn bị race; lỗ hổng sequence; ghi, xoá theo lô. Chạy thật trên PostgreSQL 17, MySQL 8.4."
topic: database
subtopic: "SQL"
level: basic
readTimeMin: 28
tags: [database, upsert, on-conflict, merge, batch, idempotency, postgresql, mysql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-43, q-database-44]
relatedArticles: [database-transactions-acid, database-jdbc-basics, database-data-types, database-locking]
---

"Nếu đã có thì cập nhật, chưa có thì chèn" là một trong những thao tác ghi phổ biến nhất: đồng bộ tồn kho từ nhà cung cấp, cộng điểm thưởng, lưu cấu hình người dùng, xử lý lại một message Kafka đã nhận. Cách viết tự nhiên nhất, `SELECT` rồi `INSERT` hoặc `UPDATE`, lại sai khi hai request chạy cùng lúc. Bài này đi qua các câu lệnh upsert nguyên tử của PostgreSQL và MySQL, những hành vi bất ngờ của chúng (lỗ hổng id, lỗi khi một lệnh chạm một dòng hai lần), và cách ghi, xoá hàng loạt dữ liệu theo lô mà không làm nghẽn database. Mọi kết quả đã chạy trên PostgreSQL 17 và MySQL 8.4.

## 1. Tổng quan: upsert và ghi theo lô là gì

Mục này trả lời: vì sao cần câu lệnh upsert riêng, ghi theo lô giải quyết gì, và các sự cố điển hình.

### 1.1 Vấn đề cần giải quyết

Các luồng ghi của **ShopNow** gặp lỗi khi tải tăng:

- **Lỗi duplicate key lúc cao điểm.** Dịch vụ tồn kho nhận cập nhật từ nhà cung cấp: `SELECT` xem SKU đã có chưa, chưa có thì `INSERT`. Khi hai cập nhật cho cùng một SKU mới tới cùng lúc, cả hai thấy "chưa có", cả hai chèn, một bên lỗi `duplicate key`.
- **Cộng điểm thưởng bị mất.** Hai đơn của cùng một khách hoàn tất cùng lúc; mỗi luồng đọc điểm hiện tại, cộng thêm, ghi lại. Một lần cộng bị ghi đè.
- **Message Kafka xử lý lại tạo dòng trùng.** Consumer khởi động lại và nhận lại vài message đã xử lý; mỗi message chèn một dòng `payments`, nên một thanh toán có hai dòng.
- **Id đơn hàng "nhảy cóc".** Đội kế toán phát hiện id đơn hàng không liên tục (1, 2, 4, 6...) và nghi ngờ mất dữ liệu.
- **Lệnh upsert hàng loạt báo lỗi khó hiểu.** File đồng bộ tồn kho có một SKU xuất hiện hai lần; lệnh `INSERT ... ON CONFLICT` cho cả file báo lỗi và không ghi được gì.
- **Nhập 2 triệu dòng mất hàng giờ.** Job nhập dữ liệu chèn từng dòng, mỗi dòng một transaction.
- **Xoá dữ liệu cũ làm replica trễ.** Một lệnh `DELETE` xoá hàng chục triệu dòng log trong một transaction, giữ khoá lâu và làm replica tụt lại vài phút.

### 1.2 Upsert là gì

**Upsert** (update + insert) là **một câu lệnh** thực hiện "chèn dòng mới; nếu vi phạm ràng buộc duy nhất thì cập nhật dòng đã có (hoặc bỏ qua)". Điểm cốt lõi: database làm cả việc kiểm tra và ghi **nguyên tử**, dựa vào **unique index** để phát hiện xung đột, nên hai phiên đồng thời không thể cùng "thấy chưa có rồi cùng chèn".

| Database | Cú pháp |
|---|---|
| PostgreSQL 9.5+ | `INSERT ... ON CONFLICT (cột) DO UPDATE / DO NOTHING` |
| PostgreSQL 15+, chuẩn SQL | `MERGE INTO ... USING ... WHEN MATCHED / NOT MATCHED` |
| MySQL | `INSERT ... ON DUPLICATE KEY UPDATE`, `INSERT IGNORE`, `REPLACE` |

**Ghi theo lô** là gom nhiều dòng vào một câu lệnh hoặc một chuyến khứ hồi (`INSERT` nhiều dòng `VALUES`, `INSERT ... SELECT`, `COPY`), và ngược lại chia một thao tác khổng lồ (xoá 50 triệu dòng) thành nhiều transaction nhỏ.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới quầy gửi đồ có số thẻ. Cách "kiểm tra rồi chèn" giống hai người cùng nhìn bảng, thấy ô số 17 trống, rồi cùng chạy tới treo đồ: một người thất bại. Upsert giống việc đưa đồ cho nhân viên quầy và nói "treo vào ô 17; nếu ô có đồ rồi thì gộp vào": nhân viên là người duy nhất chạm vào bảng, nên không bao giờ có hai người tranh một ô.

Phép so sánh đúng ở chỗ: một bên duy nhất (database, qua unique index) quyết định có xung đột hay không. Nó thiếu một điểm: "nhân viên quầy" chỉ biết xung đột trên những cột có unique index; không có unique index thì upsert không có gì để dựa vào.

**Vị trí trong luồng xử lý.**

```text
 Nguồn dữ liệu                         Ứng dụng                             Database
 Kafka / file nhà cung cấp  ──▶   gom lô 500–5.000 dòng    ──▶   INSERT ... VALUES (...), (...), ...
 (có thể gửi lặp, trùng)          khử trùng trong lô              ON CONFLICT (sku) DO UPDATE
                                                                   ↑ unique index trên sku quyết định xung đột
 Ghi lặp lại cùng dữ liệu cho cùng kết quả (idempotent) → an toàn khi xử lý lại
```

### 1.3 Dùng để làm gì

- **Đồng bộ dữ liệu từ nguồn ngoài**: tồn kho, bảng giá, danh mục.
- **Bộ đếm và tích luỹ**: điểm thưởng, lượt xem, số lượng trong giỏ.
- **Xử lý idempotent**: message, webhook, request có idempotency key được ghi đúng một lần dù tới nhiều lần.
- **Lưu cấu hình theo khoá**: thiết lập của người dùng, cờ tính năng.
- **Nhập và dọn dữ liệu hàng loạt**: nhập file, xoá dữ liệu hết hạn.

### 1.4 Khi nào không nên dùng

- **Khi "đã tồn tại" là lỗi nghiệp vụ**: đăng ký email đã dùng phải báo lỗi cho người dùng, không phải cập nhật tài khoản người khác. Dùng `INSERT` thường và bắt lỗi `23505`.
- **Khi không có khoá duy nhất tự nhiên**: upsert cần một unique index phản ánh đúng "cùng một bản ghi"; nếu không có, cần thiết kế khoá trước.
- **Logic cập nhật phức tạp, nhiều bước**: cập nhật phụ thuộc nhiều bảng khác hợp với transaction và khoá dòng (`SELECT ... FOR UPDATE`), như bài [Khoá trong database](database-locking).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid).

- **Mục 2**: thuật ngữ và mô hình "để unique index quyết định".
- **Mục 3**: vì sao kiểm tra rồi chèn bị race, `ON CONFLICT` và hành vi đồng thời, cập nhật có điều kiện, lỗ hổng sequence, giới hạn một dòng một lần, `MERGE`, MySQL.
- **Mục 4**: đồng bộ tồn kho, cộng điểm, xử lý message idempotent, nhập file lớn, xoá theo lô, JPA.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ và mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Upsert** | Chèn hoặc cập nhật trong một lệnh nguyên tử | `ON CONFLICT DO UPDATE` |
| **Conflict target** | Cột hoặc ràng buộc dùng để phát hiện xung đột | `ON CONFLICT (sku)` |
| **excluded** | Dòng "định chèn" bị từ chối, dùng trong `DO UPDATE` (PostgreSQL) | `excluded.qty` |
| **Race condition kiểm tra rồi hành động** | Hai phiên cùng kiểm tra, cùng thấy điều kiện đúng, cùng hành động | SELECT rồi INSERT |
| **Idempotent** | Thực hiện nhiều lần cho cùng kết quả như một lần | Ghi payment theo `payment_id` |
| **Lỗ hổng sequence** | Giá trị sequence đã cấp nhưng không dùng, không trả lại | id 1, 2, 4 |
| **Multi-row VALUES** | Một lệnh INSERT nhiều dòng | `VALUES (...), (...), (...)` |
| **COPY** | Lệnh nạp dữ liệu hàng loạt nhanh nhất của PostgreSQL | `COPY inv FROM STDIN` |
| **Lô (batch)** | Nhóm dòng xử lý trong một lệnh hoặc transaction | 1.000 dòng mỗi lô |

**Mô hình tư duy: đừng hỏi rồi ghi; hãy ghi và để unique index quyết định.**

```text
 Sai:   SELECT có chưa? ── (khoảng hở: phiên khác chèn) ──▶ INSERT  →  duplicate key / dòng trùng
 Đúng:  INSERT ... ON CONFLICT (khoá) DO UPDATE / DO NOTHING
        → database kiểm tra và ghi trong một bước, phiên đến sau chờ phiên trước rồi đi nhánh UPDATE
 Điều kiện cần: unique index (hoặc PK) đúng trên khoá nghiệp vụ
 Với khối lượng lớn: gom nhiều dòng một lệnh; chia thao tác khổng lồ thành nhiều transaction nhỏ
```

## 3. Cơ chế hoạt động

Mục này đi qua cơ chế của upsert và các hành vi cần biết. Bảng mẫu `inv(sku text PRIMARY KEY, qty int)` cho tồn kho.

### 3.1 Vì sao kiểm tra rồi chèn bị race

Luồng "kiểm tra rồi chèn" của dịch vụ tồn kho:

```java
Integer qty = jdbc.query("SELECT qty FROM inv WHERE sku = ?", ...);   // (1)
if (qty == null) {
    jdbc.update("INSERT INTO inv (sku, qty) VALUES (?, ?)", sku, delta);  // (2)
} else {
    jdbc.update("UPDATE inv SET qty = ? WHERE sku = ?", qty + delta, sku); // (3)
}
```

Hai lỗi đồng thời:

- **Hai phiên cùng thấy chưa có ở (1)** rồi cùng chèn ở (2). Đã thử với hai phiên PostgreSQL: phiên A chèn `'Y'` trong một transaction chưa commit; phiên B chèn `'Y'` sẽ **chờ** A, và khi A commit thì B báo `ERROR: duplicate key value violates unique constraint "inv_pkey"`. Unique index đã bảo vệ dữ liệu (không có dòng trùng), nhưng request của B thất bại. Nếu bảng **không có** unique index, cả hai dòng được chèn: dữ liệu trùng lặp vĩnh viễn.
- **Hai phiên cùng đọc qty ở (1)** rồi cùng ghi `qty + delta` ở (3): cập nhật mất (lost update), đó là sự cố "cộng điểm bị mất".

Đặt cả đoạn trong một transaction **không** sửa được ở mức `READ COMMITTED` mặc định: transaction không khoá dòng chưa tồn tại, và `SELECT` thường không khoá dòng đã tồn tại. Cách sửa là để database làm phép tính và kiểm tra trong một lệnh.

**Hệ quả thực tế:** mọi luồng "có thì cập nhật, chưa có thì chèn" chạy đồng thời đều cần upsert nguyên tử hoặc khoá tường minh.

### 3.2 INSERT ... ON CONFLICT trong PostgreSQL

```sql
INSERT INTO inv AS i (sku, qty) VALUES ('A', 5), ('C', 3)
ON CONFLICT (sku) DO UPDATE
    SET qty = i.qty + excluded.qty,
        updated_at = now()
RETURNING sku, qty, (xmax = 0) AS inserted;
```

- `ON CONFLICT (sku)`: conflict target, phải khớp một unique index hoặc ràng buộc (có thể ghi tên: `ON CONFLICT ON CONSTRAINT inv_pkey`).
- `excluded`: dòng định chèn. `i.qty` (qua alias) là giá trị hiện tại trong bảng.
- `RETURNING`: trả dòng kết quả; mẹo `(xmax = 0)` cho biết dòng được chèn mới (`true`) hay cập nhật (`false`).

Đã chạy với `A` đã có `qty` 10: kết quả `A | 15 | f` (cập nhật) và `C | 3 | t` (chèn mới).

`DO NOTHING` bỏ qua dòng xung đột. Lưu ý: `INSERT ... ON CONFLICT DO NOTHING RETURNING ...` **không trả gì** cho dòng bị bỏ qua (đã thử: kết quả rỗng). Muốn lấy id của dòng đã có, phải `SELECT` thêm hoặc dùng `DO UPDATE SET sku = excluded.sku` (cập nhật giả, có chi phí ghi).

**Hành vi đồng thời.** Đã thử: phiên A chèn `'X'` với qty 5 trong transaction chưa commit (giữ 3 giây); phiên B chạy `INSERT ... VALUES ('X', 2) ON CONFLICT DO UPDATE SET qty = i.qty + excluded.qty`. B **chờ 2,35 giây** tới khi A commit, rồi đi nhánh cập nhật: kết quả `X | 7 | f`. Không lỗi, không mất cập nhật, không dòng trùng. Đó là điều "kiểm tra rồi chèn" không làm được.

`DO UPDATE` khoá dòng xung đột như một lệnh `UPDATE`, nên vẫn có thể deadlock nếu hai lệnh upsert nhiều dòng chạm các khoá theo thứ tự ngược nhau: sắp xếp dòng theo khoá trước khi ghi lô.

**Hệ quả thực tế:** `ON CONFLICT ... DO UPDATE SET x = bảng.x + excluded.x` cho bộ đếm và tích luỹ; phép tính nằm trong lệnh SQL, không ở ứng dụng.

### 3.3 Cập nhật có điều kiện

`DO UPDATE ... WHERE` chỉ cập nhật khi điều kiện đúng. Ứng dụng phổ biến: chỉ ghi khi dữ liệu mới hơn, để message đến muộn không ghi đè dữ liệu mới:

```sql
INSERT INTO inv AS i (sku, qty, source_version) VALUES ('A', 8, 42)
ON CONFLICT (sku) DO UPDATE
    SET qty = excluded.qty, source_version = excluded.source_version
    WHERE i.source_version < excluded.source_version;
```

Đã thử với điều kiện sai (`WHERE inv.qty < excluded.qty` khi giá trị mới nhỏ hơn): lệnh chạy thành công, **không** dòng nào được cập nhật, và `RETURNING` không trả gì. Ứng dụng phân biệt "đã ghi" và "bỏ qua vì cũ" qua số dòng trả về.

**Hệ quả thực tế:** đồng bộ từ nguồn có thể giao không theo thứ tự cần cột phiên bản hoặc thời điểm nguồn, và điều kiện `WHERE` trong `DO UPDATE`.

### 3.4 Lỗ hổng sequence

Đã chạy trên bảng có `id bigint GENERATED ALWAYS AS IDENTITY` và `sku UNIQUE`:

```text
insert 'A' → id 1;  insert 'B' → id 2
insert 'A' ON CONFLICT DO NOTHING → không chèn, nhưng sequence đã cấp id 3
insert 'C' → id 4;  insert 'C' ON CONFLICT DO NOTHING (cấp 5);  insert 'D' → id 6
```

Sequence cấp giá trị **trước** khi biết có xung đột, và không bao giờ trả lại (sequence không nằm trong transaction, để không thành điểm nghẽn). Transaction rollback cũng để lại lỗ hổng. MySQL tương tự: đã thử `INSERT ... ON DUPLICATE KEY UPDATE` cho hai dòng (`A` đã có nên cập nhật, `C` chèn mới với id 3), rồi chèn `D`: `D` nhận id 5 thay vì 4, vì `AUTO_INCREMENT` đã cấp giá trị cho cả dòng xung đột.

Đó là sự cố "id nhảy cóc": không có dữ liệu nào bị mất. Id là định danh, không phải số đếm. Nếu nghiệp vụ cần số liên tục (số hoá đơn theo luật), dùng một bảng đếm riêng cập nhật trong cùng transaction (`UPDATE invoice_counters SET last_no = last_no + 1 ... RETURNING last_no`), chấp nhận nó tuần tự hoá việc tạo hoá đơn.

Upsert với khối lượng lớn mà phần lớn là xung đột (đồng bộ lặp lại cùng dữ liệu) tiêu sequence rất nhanh: thêm một lý do để id là `bigint`.

**Hệ quả thực tế:** không dựa vào id liên tục; dùng `bigint` cho bảng upsert nhiều.

### 3.5 Một lệnh không được chạm một dòng hai lần

Đã chạy:

```text
insert into inv as i values ('A', 1), ('A', 2)
on conflict (sku) do update set qty = i.qty + excluded.qty;
→ ERROR: ON CONFLICT DO UPDATE command cannot affect row a second time
  HINT: Ensure that no rows proposed for insertion within the same command have duplicate constrained values.
```

Trong cùng một lệnh, PostgreSQL không cho cập nhật một dòng hai lần, vì kết quả sẽ phụ thuộc thứ tự xử lý. Cả lệnh thất bại, không dòng nào được ghi: sự cố "file có SKU lặp" ở mục 1.1. `DO NOTHING` không báo lỗi (dòng thứ hai bị bỏ qua), và `MERGE` cũng báo lỗi tương tự.

Cách sửa: **khử trùng trong lô** trước khi gửi, theo quy tắc nghiệp vụ (cộng dồn, hoặc lấy bản mới nhất):

```sql
INSERT INTO inv AS i (sku, qty)
SELECT sku, sum(qty) FROM (VALUES ('A', 1), ('A', 2), ('B', 4)) v(sku, qty)
GROUP BY sku
ON CONFLICT (sku) DO UPDATE SET qty = i.qty + excluded.qty;
```

MySQL `ON DUPLICATE KEY UPDATE` thì xử lý tuần tự từng dòng và không báo lỗi; kết quả phụ thuộc thứ tự dòng trong lệnh.

**Hệ quả thực tế:** ứng dụng gom lô phải khử trùng theo khoá xung đột trước khi gửi.

### 3.6 MERGE

`MERGE` (chuẩn SQL, PostgreSQL 15+) đối chiếu một nguồn với bảng đích và cho mỗi trường hợp một hành động, kể cả xoá:

```sql
MERGE INTO inv AS t
USING (VALUES ('A', 0), ('B', 7), ('E', 2)) AS s(sku, qty)
ON t.sku = s.sku
WHEN MATCHED AND s.qty = 0 THEN DELETE
WHEN MATCHED THEN UPDATE SET qty = s.qty
WHEN NOT MATCHED THEN INSERT (sku, qty) VALUES (s.sku, s.qty)
RETURNING merge_action(), t.sku;          -- PostgreSQL 17+
```

Đã chạy trên PostgreSQL 17: `merge_action()` trả `DELETE`, `UPDATE`, `INSERT` cho ba dòng tương ứng.

Khác biệt quan trọng với `ON CONFLICT`: `MERGE` dựa vào điều kiện `ON` tuỳ ý chứ không dựa vào unique index, nên **không có cơ chế chờ rồi chuyển nhánh** khi đồng thời. Hai phiên `MERGE` cùng chèn một khoá mới vẫn có thể lỗi `duplicate key` (nếu có unique index) như "kiểm tra rồi chèn". Dùng `MERGE` cho đồng bộ hàng loạt chạy một luồng (job nhập file, đối soát), và `ON CONFLICT` cho upsert đồng thời từ nhiều request.

**Hệ quả thực tế:** `ON CONFLICT` cho ghi đồng thời; `MERGE` cho đồng bộ có cả xoá, chạy một luồng.

### 3.7 MySQL: ON DUPLICATE KEY UPDATE, INSERT IGNORE, REPLACE

```sql
INSERT INTO inv (sku, qty) VALUES ('A', 5), ('C', 3) AS new
ON DUPLICATE KEY UPDATE qty = inv.qty + new.qty;
```

MySQL 8.0.19+ dùng alias dòng (`AS new`); cú pháp cũ `VALUES(qty)` đã bị đánh dấu lỗi thời. Đã chạy: `ROW_COUNT()` trả 3 cho hai dòng (một cập nhật tính 2, một chèn tính 1), và `AUTO_INCREMENT` tăng cả cho dòng xung đột (mục 3.4).

Khác `ON CONFLICT`: MySQL phản ứng với xung đột trên **bất kỳ** unique index nào của bảng, không chỉ định được cột. Bảng có cả `PRIMARY KEY (id)` và `UNIQUE (sku)` có thể cập nhật nhầm dòng khi một lệnh xung đột trên index không mong đợi.

- **`INSERT IGNORE`**: bỏ qua xung đột, nhưng cũng biến nhiều **lỗi khác** (dữ liệu quá dài, sai kiểu) thành cảnh báo. Tránh dùng; ưu tiên `ON DUPLICATE KEY UPDATE id = id` khi muốn "bỏ qua nếu có".
- **`REPLACE`**: xoá dòng cũ rồi chèn dòng mới. Dòng mới có id mới, mất các cột không được ghi, kích hoạt `ON DELETE CASCADE` ở bảng con. Gần như không bao giờ là điều bạn muốn.

Sơ đồ dưới đây theo hai request cộng tồn kho cho cùng một SKU mới, chạy đồng thời bằng `ON CONFLICT`.

```flow
title: Hai phiên upsert cùng một SKU mới với ON CONFLICT DO UPDATE
actors: Phiên A, PostgreSQL, Phiên B
Phiên A -> PostgreSQL: BEGIN; INSERT ('X', 5) ON CONFLICT DO UPDATE | Chưa có X: chèn, giữ khoá trên mục index của X.
Phiên B -> PostgreSQL: INSERT ('X', 2) ON CONFLICT DO UPDATE SET qty = qty + 2
PostgreSQL -> PostgreSQL: phát hiện X đang được A chèn, B chờ A kết thúc | Đã đo phiên B chờ 2,35 giây.
Phiên A -> PostgreSQL: COMMIT
PostgreSQL -> PostgreSQL: X đã tồn tại, B chuyển sang nhánh UPDATE: 5 + 2
PostgreSQL --> Phiên B: X, qty 7, inserted = false
note: Kiểm tra rồi chèn ở cùng tình huống làm B lỗi duplicate key (có unique index) hoặc tạo dòng trùng (không có)
```

**Hệ quả thực tế:** trên MySQL, bảng upsert nên chỉ có đúng một unique index phản ánh khoá nghiệp vụ; tránh `INSERT IGNORE` và `REPLACE`.

## 4. Sử dụng trong thực tế

Mục này sửa các luồng ghi ở mục 1.1. Lệnh đã chạy trên PostgreSQL 17 và MySQL 8.4.

### 4.1 Đồng bộ tồn kho từ nhà cung cấp

Bối cảnh: thay "kiểm tra rồi chèn" bằng upsert, cập nhật có thể đến không theo thứ tự.

```sql
CREATE TABLE supplier_stock (
    sku            varchar(20) PRIMARY KEY,
    qty            int NOT NULL CHECK (qty >= 0),
    source_ts      timestamptz NOT NULL,            -- thời điểm nhà cung cấp tạo bản tin
    updated_at     timestamptz NOT NULL DEFAULT now()
);

INSERT INTO supplier_stock AS s (sku, qty, source_ts)
VALUES (:sku, :qty, :sourceTs)
ON CONFLICT (sku) DO UPDATE
    SET qty = excluded.qty, source_ts = excluded.source_ts, updated_at = now()
    WHERE s.source_ts < excluded.source_ts          -- bản tin cũ đến muộn bị bỏ qua
RETURNING sku;
```

Ứng dụng đọc số dòng trả về: 1 nghĩa là đã ghi, 0 nghĩa là bản tin cũ hơn dữ liệu hiện có (ghi log mức debug). Lệnh này an toàn khi nhiều consumer chạy song song và khi bản tin bị gửi lặp.

### 4.2 Cộng điểm thưởng không mất cập nhật

Bối cảnh: hai đơn hoàn tất cùng lúc cho cùng một khách.

```sql
INSERT INTO loyalty_points AS p (customer_id, points)
VALUES (:customerId, :earned)
ON CONFLICT (customer_id) DO UPDATE
    SET points = p.points + excluded.points
RETURNING points;
```

Phép cộng nằm trong lệnh, không có bước đọc ở ứng dụng, nên không có cập nhật mất. Với khách đã có dòng, `UPDATE loyalty_points SET points = points + :earned WHERE customer_id = :id` cũng an toàn (dòng bị khoá trong lúc cập nhật); upsert gộp thêm trường hợp khách chưa có dòng.

Nhưng chỉ cộng điểm thì chưa đủ: nếu luồng "đơn hoàn tất" chạy lại hai lần cho cùng một đơn, điểm bị cộng hai lần. Phần tiếp theo xử lý điều đó.

### 4.3 Xử lý message idempotent

Bối cảnh: consumer Kafka nhận lại message đã xử lý sau khi khởi động lại.

```sql
CREATE TABLE processed_events (
    event_id     uuid PRIMARY KEY,
    processed_at timestamptz NOT NULL DEFAULT now()
);
```

```java
@Transactional
public void onOrderCompleted(OrderCompletedEvent e) {
    int inserted = jdbc.update(
        "INSERT INTO processed_events (event_id) VALUES (?) ON CONFLICT DO NOTHING", e.eventId());
    if (inserted == 0) {
        return;                          // đã xử lý, bỏ qua
    }
    jdbc.update("""
        INSERT INTO loyalty_points AS p (customer_id, points) VALUES (?, ?)
        ON CONFLICT (customer_id) DO UPDATE SET points = p.points + excluded.points
        """, e.customerId(), e.points());
}
```

Hai lệnh nằm trong **cùng một transaction**: hoặc cả "đánh dấu đã xử lý" và "cộng điểm" cùng commit, hoặc không gì cả. Nếu hai consumer nhận cùng message đồng thời, phiên thứ hai chờ ở `ON CONFLICT DO NOTHING` rồi nhận 0 dòng và bỏ qua. Với bảng `payments`, chính `payment_id` từ cổng thanh toán là khoá duy nhất, nên `INSERT ... ON CONFLICT (payment_id) DO NOTHING` đủ để chống dòng trùng. Dọn `processed_events` cũ hơn thời gian giữ message tối đa bằng job xoá theo lô (mục 4.5).

### 4.4 Nhập file lớn

Bối cảnh: nhập 2 triệu dòng giá sản phẩm mất hàng giờ vì chèn từng dòng, mỗi dòng một transaction.

Ba mức cải thiện, từ dễ tới nhanh nhất:

1. **Gom nhiều dòng một lệnh** (`VALUES (...), (...)` 500–5.000 dòng) và **nhiều lệnh một transaction**: giảm số chuyến khứ hồi và số lần ghi WAL đồng bộ khi commit. Bài [JDBC cơ bản](database-jdbc-basics) đo 10.000 dòng: từng dòng tự commit 7,8 giây, batch 98 ms.
2. **`COPY` vào bảng tạm rồi upsert một lần** (PostgreSQL):

```sql
CREATE TEMP TABLE price_stage (sku varchar(20), price_vnd numeric(14,0)) ON COMMIT DROP;
COPY price_stage FROM STDIN WITH (FORMAT csv, HEADER true);    -- từ ứng dụng qua CopyManager
INSERT INTO product_prices AS p (sku, price_vnd)
SELECT DISTINCT ON (sku) sku, price_vnd FROM price_stage ORDER BY sku   -- khử trùng
ON CONFLICT (sku) DO UPDATE SET price_vnd = excluded.price_vnd
    WHERE p.price_vnd IS DISTINCT FROM excluded.price_vnd;              -- không ghi khi giá không đổi
```

`COPY` là cách nạp nhanh nhất (cùng bài JDBC đo 18 ms cho 10.000 dòng). Bảng tạm cho phép kiểm tra, khử trùng, và upsert bằng một lệnh. Điều kiện `IS DISTINCT FROM` tránh tạo phiên bản dòng mới khi dữ liệu không đổi, giảm WAL và bloat.

3. **Lô theo khoảng** khi upsert một lần vẫn quá lớn: chia `price_stage` theo khoảng `sku` và chạy nhiều transaction, mỗi transaction vài chục nghìn dòng, để không giữ khoá lâu và không làm replica tụt lại.

MySQL: `LOAD DATA INFILE` tương tự `COPY`; driver JDBC cần `rewriteBatchedStatements=true` để gom batch thành `INSERT` nhiều dòng.

### 4.5 Xoá và cập nhật theo lô

Bối cảnh: xoá log cũ hơn 180 ngày (hàng chục triệu dòng) làm replica trễ.

Một lệnh `DELETE` khổng lồ: giữ khoá trên mọi dòng tới khi commit, sinh lượng WAL lớn trong một transaction (replica phải áp dụng xong mới theo kịp), giữ snapshot cũ làm `VACUUM` không dọn được gì khác, và nếu thất bại ở phút thứ 40 thì rollback toàn bộ. Cách làm theo lô:

```sql
-- Lặp tới khi không còn dòng nào bị xoá; mỗi vòng một transaction ngắn
WITH doomed AS (
    SELECT id FROM app_logs
    WHERE created_at < now() - interval '180 days'
    ORDER BY id
    LIMIT 5000
)
DELETE FROM app_logs l USING doomed d WHERE l.id = d.id;
```

```java
int deleted;
do {
    deleted = jdbc.update(DELETE_BATCH_SQL);       // tự commit mỗi lô
    Thread.sleep(50);                               // nhường tài nguyên, để replica theo kịp
} while (deleted > 0);
```

Cần index trên `created_at` để mỗi lô tìm dòng nhanh. Theo dõi độ trễ replica và tạm dừng khi vượt ngưỡng. Với dữ liệu theo thời gian, cách tốt nhất là **phân vùng theo tháng** và `DROP` phân vùng cũ: tức thì, không sinh dead tuple, như bài [Phân vùng và sharding](database-partitioning-sharding).

Cập nhật hàng loạt (backfill cột mới) theo cùng mẫu: `UPDATE ... WHERE id BETWEEN :from AND :to`, tăng dần khoảng.

### 4.6 Upsert trong JPA và Spring

Bối cảnh: đội dùng Spring Data JPA và gọi `repository.save()`.

`save()` của Spring Data JPA với entity có id do ứng dụng gán sẽ `SELECT` trước (qua `merge`) để quyết định chèn hay cập nhật: chính là "kiểm tra rồi chèn", với cùng race condition. Hai lựa chọn:

```java
public interface StockRepository extends JpaRepository<SupplierStock, String> {

    @Modifying
    @Query(value = """
        INSERT INTO supplier_stock AS s (sku, qty, source_ts) VALUES (:sku, :qty, :ts)
        ON CONFLICT (sku) DO UPDATE SET qty = excluded.qty, source_ts = excluded.source_ts
        WHERE s.source_ts < excluded.source_ts
        """, nativeQuery = true)
    int upsert(@Param("sku") String sku, @Param("qty") int qty, @Param("ts") Instant ts);
}
```

Hoặc dùng `JdbcTemplate.batchUpdate` cho lô lớn. Lưu ý native query bỏ qua persistence context: entity đã nạp trong cùng transaction không tự cập nhật. Với Hibernate, bật `hibernate.jdbc.batch_size` và `hibernate.order_inserts=true` để gom lệnh `INSERT`; nhưng id kiểu `IDENTITY` làm Hibernate **tắt** batch insert (cần id sau từng lệnh), nên bảng nhập nhiều dùng sequence (`@SequenceGenerator` với `allocationSize`) hoặc JDBC trực tiếp.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều xuất hiện khi tải tăng hoặc khi dữ liệu bị gửi lặp.

### 5.1 Kiểm tra rồi chèn

- **Triệu chứng:** lỗi `duplicate key` rải rác lúc cao điểm, hoặc dòng trùng nếu thiếu unique index.
- **Nguyên nhân:** khoảng hở giữa `SELECT` và `INSERT` (mục 3.1).
- **Cách phát hiện:** log lỗi `23505`; truy vấn tìm khoá nghiệp vụ trùng.
- **Cách sửa:** unique index + `ON CONFLICT` / `ON DUPLICATE KEY UPDATE`.

### 5.2 Đọc, tính ở ứng dụng, rồi ghi

- **Triệu chứng:** bộ đếm, số dư, tồn kho lệch dần, thấp hơn thực tế.
- **Nguyên nhân:** lost update khi hai phiên cùng đọc giá trị cũ.
- **Cách phát hiện:** đối soát tổng với nhật ký giao dịch.
- **Cách sửa:** phép tính trong SQL (`SET x = x + ?`), upsert, hoặc `SELECT ... FOR UPDATE`.

### 5.3 Khoá trùng trong một lô upsert

- **Triệu chứng:** `ON CONFLICT DO UPDATE command cannot affect row a second time`, cả lô thất bại.
- **Nguyên nhân:** một khoá xuất hiện nhiều lần trong cùng lệnh (mục 3.5).
- **Cách phát hiện:** đếm khoá trùng trong dữ liệu đầu vào.
- **Cách sửa:** khử trùng trước (`GROUP BY`, `DISTINCT ON`, hoặc ở ứng dụng).

### 5.4 Xử lý lại không idempotent

- **Triệu chứng:** thanh toán hai dòng, điểm cộng hai lần sau khi consumer khởi động lại.
- **Nguyên nhân:** at-least-once delivery, mỗi lần nhận đều ghi thêm.
- **Cách phát hiện:** tìm bản ghi trùng `event_id` / `payment_id`.
- **Cách sửa:** khoá duy nhất theo id nghiệp vụ; bảng `processed_events` trong cùng transaction (mục 4.3).

### 5.5 Xoá khổng lồ một transaction

- **Triệu chứng:** replica trễ, bloat tăng, khoá giữ lâu, rollback mất hàng chục phút khi lỗi.
- **Nguyên nhân:** hàng chục triệu dòng trong một transaction (mục 4.5).
- **Cách phát hiện:** theo dõi độ trễ replica, thời gian transaction dài nhất trong `pg_stat_activity`.
- **Cách sửa:** xoá theo lô có index; phân vùng và `DROP` phân vùng cũ.

:::pitfall MERGE không thay được ON CONFLICT khi ghi đồng thời
`MERGE` đối chiếu theo điều kiện `ON` tuỳ ý, không chờ rồi chuyển nhánh như `ON CONFLICT`. Hai phiên `MERGE` cùng chèn một khoá mới vẫn lỗi `duplicate key`. Dùng `MERGE` cho job đồng bộ một luồng; upsert từ nhiều request dùng `ON CONFLICT`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách ghi.

| Cách | Nguyên tử khi đồng thời | Xoá được | Ghi chú |
|---|---|---|---|
| SELECT rồi INSERT/UPDATE | Không | Có | Chỉ an toàn với khoá tường minh |
| `ON CONFLICT DO UPDATE` (PG) | Có | Không | Mặc định cho upsert PostgreSQL |
| `ON CONFLICT DO NOTHING` (PG) | Có | Không | Idempotent insert; RETURNING rỗng khi bỏ qua |
| `MERGE` (PG15+) | Không đảm bảo | Có | Đồng bộ một luồng |
| `ON DUPLICATE KEY UPDATE` (MySQL) | Có | Không | Phản ứng với mọi unique index |
| `INSERT IGNORE` (MySQL) | Có | Không | Nuốt cả lỗi khác: tránh |
| `REPLACE` (MySQL) | Có | Xoá rồi chèn | Đổi id, kích hoạt cascade: tránh |

**Cách nạp khối lượng lớn:**

| Cách | Tốc độ | Khi nào |
|---|---|---|
| Từng dòng, tự commit | Chậm nhất | Không dùng cho nhập liệu |
| Batch / VALUES nhiều dòng | Nhanh | Mặc định từ ứng dụng |
| `COPY` / `LOAD DATA` vào bảng tạm + upsert | Nhanh nhất | Nhập file, đồng bộ lớn |

**Cây quyết định nhanh:**

```text
Cần ghi "có thì cập nhật, chưa có thì chèn"?
├─ "Đã tồn tại" là lỗi nghiệp vụ?          → INSERT thường, bắt lỗi unique violation
├─ Có unique index đúng khoá nghiệp vụ?     → chưa có: tạo trước
├─ Ghi đồng thời từ nhiều request?          → PostgreSQL ON CONFLICT / MySQL ON DUPLICATE KEY UPDATE
│    ├─ cộng dồn                            → SET x = bảng.x + excluded.x
│    └─ dữ liệu có thể đến không theo thứ tự → DO UPDATE ... WHERE phiên bản cũ hơn
├─ Đồng bộ một luồng, có cả xoá?           → MERGE
├─ Nhiều dòng một lần?                      → khử trùng theo khoá, VALUES nhiều dòng hoặc COPY + bảng tạm
└─ Xoá / cập nhật hàng triệu dòng?          → theo lô 1.000–10.000 dòng có index; dữ liệu theo thời gian → phân vùng
```

## 7. Góc phỏng vấn

Câu hỏi về upsert thường gắn với idempotency và xử lý đồng thời.

:::interview "Hai request cùng lúc tạo bản ghi tồn kho cho một SKU chưa có. Code SELECT rồi INSERT có vấn đề gì, sửa thế nào?"
**Cấu trúc câu trả lời:**

1. Race condition kiểm tra rồi hành động: cả hai thấy chưa có, cả hai chèn. Có unique index thì một request lỗi duplicate key; không có thì dữ liệu trùng.
2. Transaction ở READ COMMITTED không giúp: không có dòng nào để khoá.
3. Sửa: unique index trên `sku` + `INSERT ... ON CONFLICT (sku) DO UPDATE SET qty = inv.qty + excluded.qty`; phiên sau chờ phiên trước commit rồi đi nhánh cập nhật.
4. Lưu ý: khử trùng trong lô; sequence vẫn tăng cho dòng xung đột; MySQL dùng `ON DUPLICATE KEY UPDATE`, tránh `REPLACE`.

**Điểm cộng:** biết `MERGE` không có cơ chế chờ như `ON CONFLICT`; dùng `DO UPDATE ... WHERE` để bỏ qua bản tin cũ.

**Câu trả lời bị trừ điểm:** "thêm `synchronized` trong Java" (không đúng khi có nhiều instance).
:::

:::interview "Làm sao để consumer xử lý message đúng một lần khi broker giao ít nhất một lần?"
**Trả lời:** Làm cho phía ghi idempotent. Mỗi message có id duy nhất; trong cùng một transaction, chèn id vào bảng `processed_events` với `ON CONFLICT DO NOTHING`, nếu chèn được thì xử lý nghiệp vụ, nếu 0 dòng thì bỏ qua. Hoặc dùng chính id nghiệp vụ (payment_id) làm khoá duy nhất của bảng kết quả. Phép cộng dồn dùng `SET x = x + ?` trong SQL. Hai consumer nhận cùng message đồng thời thì phiên sau chờ ở unique index rồi nhận 0 dòng. Dọn bảng id cũ theo lô.

**Câu trả lời bị trừ điểm:** "kiểm tra id đã có chưa bằng SELECT rồi mới xử lý" mà không có ràng buộc duy nhất.
:::

## Key takeaways

- Kiểm tra rồi chèn bị race; để unique index quyết định xung đột bằng một lệnh upsert nguyên tử.
- `ON CONFLICT DO UPDATE` làm phiên đến sau chờ rồi chuyển sang cập nhật: đã đo chờ 2,35 giây, kết quả 5 + 2 = 7, không lỗi.
- Phép cộng dồn nằm trong SQL (`x = bảng.x + excluded.x`); `DO UPDATE ... WHERE` bỏ qua bản tin cũ đến muộn.
- Một lệnh upsert không được chạm một khoá hai lần: khử trùng lô trước; sequence vẫn tăng cho dòng xung đột nên id có lỗ hổng.
- MERGE hợp cho đồng bộ một luồng; MySQL tránh INSERT IGNORE và REPLACE.
- Nạp lớn bằng VALUES nhiều dòng hoặc COPY vào bảng tạm; xoá hàng triệu dòng theo lô có index hoặc DROP phân vùng.
