---
id: art-database-isolation-levels
slug: database-isolation-levels
title: "Isolation level và anomaly: lost update, write skew và Serializable trong PostgreSQL, MySQL"
summary: "Giải phẫu từng anomaly bằng timeline xen kẽ (dirty read, phantom, lost update, write skew), 4 mức Isolation & SSI trên PostgreSQL so với Next-Key Lock của MySQL InnoDB, kèm retry 40001 và vận hành."
topic: database
subtopic: "Transaction & Isolation"
level: advanced
readTimeMin: 35
tags: [isolation, anomaly, lost-update, write-skew, serializable, ssi, postgresql, mysql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-04, q-database-23, q-database-26]
relatedArticles: [database-mvcc, database-transactions-acid, database-locking]
---

Chữ **I (Isolation)** là phần khó nhất trong ACID: chuẩn SQL định nghĩa một đằng, PostgreSQL và MySQL cài đặt theo hai cơ chế khác hẳn nhau, và mọi bug ở tầng này đều **vượt qua bài test một luồng** để rồi âm thầm phá hỏng dữ liệu lúc production đông khách. Voucher 1.000 lượt bị dùng thành 1.087 lượt, báo cáo đối soát lệch tiền, hay hai quản lý kho cùng xin nghỉ trực dù hệ thống đã kiểm tra "còn người khác trực" — nắm rõ bản chất từng **anomaly** và cơ chế cài đặt thật của database giúp bạn chọn đúng vũ khí bảo vệ mà không biến cả hệ thống thành nút thắt cổ chai.

*(Đã thuộc các anomaly cơ bản của chuẩn SQL? Bạn có thể lướt nhanh Mục 1–2 rồi đi thẳng vào Mục 3 để giải phẫu SSI của PostgreSQL vs MySQL InnoDB, và Mục 4 & 7 cho pattern retry `40001`, exclusion constraint và vận hành production.)*

## 1. Tổng quan: bài toán và bản chất của Isolation Level

Mục này đặt ra ba sự cố đồng thời thật trên hệ thống **ShopNow** và xác lập mô hình tư duy cốt lõi để bạn nhìn thấy bug isolation ngay khi đọc code.

### 1.1 Vấn đề thực tế trên production

Cả ba luồng dưới đây của **ShopNow** đều bọc `@Transactional` đầy đủ, chạy trên PostgreSQL với mức mặc định **Read Committed**, và 100% pass unit test lẫn staging đơn luồng:

- **Voucher bị dùng lố:** Mã `SALE10` giới hạn `max_uses = 1.000`. Code chạy `SELECT used`, kiểm tra `used < 1000` trong Java rồi `UPDATE vouchers SET used = used + 1` (hoặc ghi giá trị `used` đã tính). Cuối chiến dịch, mã được áp tới **1.087 lần** (số liệu minh hoạ).
- **Báo cáo đối soát tự lệch:** Job cuối ngày mở một transaction đọc `SUM(total)` từ bảng `orders`, sau đó đọc `SUM(amount)` từ bảng `payments`. Dữ liệu thực tế khớp từng đồng, nhưng báo cáo vẫn liên tục báo lệch hàng chục triệu.
- **Kho hàng không còn ai trực:** Quy định nghiệp vụ: "mỗi kho phải luôn có ít nhất 1 quản lý đang trực". Kho Hà Nội có 2 người trực là An và Bình. Cả hai bấm nút "Xin nghỉ trực" gần như cùng lúc; mỗi request đều kiểm tra `count(*) >= 2` rồi cập nhật dòng của chính mình thành `on_duty = false`. Kết quả: **0 người trực**.

### 1.2 Isolation Level là gì và câu hỏi vàng khi đọc code

**Isolation Level** quy định mức độ cách ly giữa các transaction chạy song song: một transaction được phép nhìn thấy hoặc bị ảnh hưởng bởi thay đổi của transaction khác tới đâu. Mức càng cao, càng ít **anomaly** (hiện tượng sai lệch do chạy đồng thời), nhưng cái giá phải trả là nhiều chờ khoá hơn hoặc nhiều transaction bị huỷ phải retry hơn:

```text
Mức thấp --------------------------------------------------> Mức cao
Read Uncommitted | Read Committed  | Repeatable Read | Serializable
(đọc dữ liệu dở) | (1 snapshot /   | (1 snapshot /   | (như tuần tự;
                 |  mỗi câu SQL)   |  cả tx)         |  đụng -> huỷ)
<-- ít chờ, nhiều anomaly        ít anomaly, tốn retry / lock -->
```

**Câu hỏi vàng cần tự vấn trước mọi đoạn code "đọc → kiểm tra → ghi":** *"Nếu một transaction khác làm thay đổi chính dữ liệu tôi vừa đọc ngay trước lúc tôi `COMMIT`, kết quả cuối cùng có bị sai nghiệp vụ không?"* Nếu câu trả lời là **CÓ**, `@Transactional` mặc định (Read Committed trên PostgreSQL) **không hề bảo vệ bạn**.

## 2. Giải phẫu 5 Anomaly kinh điển bằng Timeline xen kẽ

Thay vì học vẹt bảng lý thuyết, mục này vẽ trực tiếp trục thời gian hai transaction T1 và T2 chạy xen kẽ để bạn nhìn tận mắt từng anomaly xảy ra ở đúng mili giây nào.

### 2.1 Dirty Read, Non-Repeatable Read (Read Skew) và Phantom Read

Đây là ba anomaly gốc được định nghĩa trong chuẩn ANSI SQL-92:

```text
1) DIRTY READ (đọc dữ liệu CHƯA COMMIT rồi bị ROLLBACK):
   t1: T1 UPDATE wallets SET balance = 0 WHERE id='A' (chưa commit)
   t2: T2 SELECT balance FROM wallets WHERE id='A'    --> thấy 0 (!)
   t3: T1 ROLLBACK                                    (thực tế 500k)

2) NON-REPEATABLE READ (đọc 2 lần ra 2 số) & READ SKEW:
   t1: T1 SELECT sum(total) FROM orders               --> 10.000.000
   t2: T2 INSERT orders (+2M); INSERT payments (+2M); COMMIT
   t3: T1 SELECT sum(amount) FROM payments            --> 12.000.000
       (Hoặc T1 đọc lại đúng dòng ở t1 -> thấy giá trị mới)

3) PHANTOM READ (chạy lại cùng WHERE ra SỐ DÒNG khác nhau):
   t1: T1 SELECT count(*) FROM orders WHERE status='NEW' --> 5 dòng
   t2: T2 INSERT INTO orders (status) VALUES ('NEW'); COMMIT
   t3: T1 SELECT count(*) FROM orders WHERE status='NEW' --> 6 (!)
```

Nhìn vào timeline số 2, bạn thấy ngay nguyên nhân sự cố báo cáo đối soát ở Mục 1.1: **Read Skew** (biến thể nhiều bảng của Non-Repeatable Read) xảy ra vì hai câu `SELECT` trong cùng transaction ở Read Committed nhìn thấy hai thời điểm khác nhau.

### 2.2 Lost Update và Write Skew — hai anomaly ngoài bảng chuẩn SQL

Hai lỗi thực sự gây thiệt hại tiền bạc trên production lại không nằm trong bảng 3 anomaly của chuẩn SQL-92:

```text
4) LOST UPDATE (2 tx cùng đọc và ghi đè LÊN CÙNG 1 DÒNG):
   t1: T1 SELECT used FROM vouchers WHERE code='SALE10' --> 999
   t2: T2 SELECT used FROM vouchers WHERE code='SALE10' --> 999
   t3: T1 UPDATE vouchers SET used = 1000; COMMIT       (ghi 999+1)
   t4: T2 UPDATE vouchers SET used = 1000; COMMIT       (đè mất T1!)
   ==> 2 khách cùng dùng voucher nhưng cột used chỉ tăng lên 1!

5) WRITE SKEW (2 tx cùng đọc tập chung, ghi 2 DÒNG KHÁC NHAU):
   t1: An   SELECT count(*) FROM shifts WHERE wh='HN' & on_duty -> 2
   t2: Bình SELECT count(*) FROM shifts WHERE wh='HN' & on_duty -> 2
   t3: An   UPDATE shifts SET on_duty=false WHERE manager='An'
   t4: Bình UPDATE shifts SET on_duty=false WHERE manager='Bình'
   t5: An COMMIT; Bình COMMIT (2 dòng khác nhau -> KHÔNG đụng lock!)
   ==> Kết quả: 0 người trực ở kho HN, phá quy tắc ">= 1 người trực"!
```

**Phân biệt Phantom Read với Write Skew (câu hỏi follow-up rất hay gặp):**
- **Phantom Read** là câu chuyện của việc **đọc**: chạy lại cùng câu `SELECT ... WHERE ...` thì thấy dòng mới được ai đó chèn vào khớp điều kiện.
- **Write Skew** là câu chuyện của việc **ghi chéo nhau**: hai transaction cùng dựa trên một điều kiện đọc chung (có thể là tập dòng có sẵn hoặc khoảng trống chưa có dòng nào), rồi mỗi bên ghi vào **những dòng tách biệt** khiến cả hai không hề đụng khoá dòng của nhau, nhưng kết hợp sau khi commit lại vi phạm ràng buộc tổng thể. Chính vì không đụng cùng dòng nên **Snapshot Isolation (Repeatable Read của PostgreSQL) dù chặn sạch Phantom Read vẫn để lọt Write Skew!**

## 3. Bên trong 4 mức Isolation của PostgreSQL và so sánh với MySQL InnoDB

Mục này giải phẫu cách từng mức hoạt động dựa trên kiến trúc MVCC Snapshot, Row Lock và **SSI** của PostgreSQL, rồi đối chiếu thẳng với **MySQL 8 InnoDB** để bạn không bao giờ chuyển code giữa hai database mà ngộ nhận bảo đảm giống nhau.

Chuẩn SQL chỉ quy định mức tối thiểu phải chặn; database được phép làm **chặt hơn**. Bảng dưới đây là hành vi **thực tế của PostgreSQL 16+**:

| Mức Isolation (PostgreSQL) | Dirty Read | Non-Repeatable / Read Skew | Phantom Read | Lost Update *(cùng dòng)* | Write Skew *(khác dòng)* |
|---|---|---|---|---|---|
| **Read Uncommitted** *(coi như Read Committed)* | Không | Có | Có | Có *(nếu đọc rồi ghi ở code)* | Có |
| **Read Committed** *(mặc định)* | Không | Có | Có | Có *(nếu đọc rồi ghi ở code)* | Có |
| **Repeatable Read** *(Snapshot Isolation)* | Không | Không | **Không** *(chặt hơn chuẩn SQL)* | **Phát hiện**, huỷ 1 bên (`40001`) | **Có (vẫn lọt!)** |
| **Serializable** *(SSI)* | Không | Không | Không | **Phát hiện** (`40001`) | **Phát hiện** (`40001`) |

*(Lưu ý: Trên PostgreSQL, `Read Uncommitted` được ánh xạ y hệt `Read Committed` vì MVCC không bao giờ đọc tuple chưa commit).*

### 3.1 Read Committed (Mặc định PostgreSQL): mỗi câu lệnh một Snapshot

Ở Read Committed, **mỗi câu lệnh SQL chụp một snapshot mới ngay tại thời điểm câu đó bắt đầu**. Nhờ đó không bao giờ có Dirty Read, nhưng hai câu `SELECT` cách nhau vài mili giây trong cùng transaction vẫn thấy dữ liệu khác nhau (Non-Repeatable Read, Read Skew, Phantom).

Với thao tác đọc rồi ghi giá trị đã tính trong Java, ngay cả khi PostgreSQL có row lock cho `UPDATE`, **Lost Update vẫn xảy ra**:

```flow
title: Lost Update dưới Read Committed dù có row lock khi UPDATE
actors: Tx A (Khách 1), PostgreSQL, Tx B (Khách 2)
Tx A (Khách 1) -> PostgreSQL: SELECT used FROM vouchers WHERE code='SALE10' | A đọc snapshot 1: used = 999.
Tx B (Khách 2) -> PostgreSQL: SELECT used FROM vouchers WHERE code='SALE10' | B đọc snapshot 2: cũng thấy used = 999.
Tx A (Khách 1) -> PostgreSQL: UPDATE vouchers SET used = 1000 WHERE code='SALE10' | Code Java A đã tự tính 999+1=1000; A giữ row lock.
Tx B (Khách 2) -> PostgreSQL: UPDATE vouchers SET used = 1000 WHERE code='SALE10' | B đứng chờ row lock của A.
Tx A (Khách 1) -> PostgreSQL: COMMIT | A nhả khoá; giá trị mới trên đĩa là 1000.
PostgreSQL --> Tx B (Khách 2): Cho B đi tiếp, ghi đè used = 1000! | Khoá dòng chỉ bắt B chờ chứ không tính lại số 1000 trong Java.
note: Kết quả: cả A và B đều áp mã thành công (dùng 1.001 lần) dù cột used chỉ ghi 1.000
```

Ngược lại, nếu bạn viết **câu nguyên tử** `UPDATE vouchers SET used = used + 1 WHERE code = 'SALE10' AND used < 1000`, Read Committed chạy cơ chế **đánh giá lại (re-evaluation)**: sau khi B chờ A commit xong, PostgreSQL lần theo chuỗi `ctid` tới phiên bản mới nhất (`used = 1000`), kiểm tra lại điều kiện `WHERE used < 1000` thấy sai nên bỏ qua và trả về 0 dòng cập nhật!

*Ghi chú biên của re-evaluation:* Cơ chế này chỉ kiểm tra lại trên **những dòng đã khớp ở lần quét ban đầu**. Nếu một câu `UPDATE orders SET status = 'EXPIRED' WHERE status = 'NEW' AND ...` đang chạy song song với một transaction vừa đổi một đơn từ `'DRAFT'` sang `'NEW'`, đơn mới chuyển trạng thái đó sẽ **không** nằm trong tập dòng được quét lại ở lượt chạy này.

### 3.2 Repeatable Read (Snapshot Isolation): chặn Phantom nhưng vẫn lọt Write Skew

PostgreSQL cài đặt Repeatable Read bằng **Snapshot Isolation**:

1. `BEGIN ISOLATION LEVEL REPEATABLE READ` **chưa** chụp snapshot; chính **câu lệnh SQL đầu tiên** trong transaction (kể cả `SELECT 1`) mới chụp snapshot và ghim chặt cho toàn bộ transaction.
2. Mọi câu `SELECT` sau đó đều nhìn thấy dữ liệu tại đúng một mốc duy nhất → chặn sạch Non-Repeatable Read, Read Skew và cả Phantom Read. Transaction `READ ONLY` ở mức này **không bao giờ** bị lỗi serialization khi có người khác ghi đồng thời.
3. **Phát hiện cập nhật cùng dòng (First-Committer-Wins):** Khi Tx B muốn `UPDATE` hoặc `FOR UPDATE` một dòng mà phiên bản mới nhất của dòng đó vừa được Tx A cập nhật và commit **sau** snapshot của B, PostgreSQL không được phép re-evaluate (vì phiên bản của A nằm ngoài thế giới snapshot của B) nên huỷ Tx B ngay với lỗi **`SQLSTATE 40001`: `could not serialize access due to concurrent update`**. Ứng dụng phải rollback và chạy lại cả transaction.

Tuy nhiên, khi An và Bình cập nhật **hai dòng khác nhau** (không đụng cùng phiên bản dòng), Repeatable Read hoàn toàn bất lực trước **Write Skew**:

```flow
title: Write Skew lọt qua Repeatable Read (Snapshot Isolation)
actors: Tx An, PostgreSQL, Tx Bình
Tx An -> PostgreSQL: BEGIN REPEATABLE READ; SELECT count(*) ... WHERE wh='HN' AND on_duty | Snapshot của An: thấy 2 người trực (An, Bình).
Tx Bình -> PostgreSQL: BEGIN REPEATABLE READ; SELECT count(*) ... WHERE wh='HN' AND on_duty | Snapshot của Bình: cũng thấy 2 người trực.
Tx An -> PostgreSQL: UPDATE shifts SET on_duty=false WHERE manager='An' | 2 > 1 nên hợp lệ; An chỉ sửa dòng của An.
Tx Bình -> PostgreSQL: UPDATE shifts SET on_duty=false WHERE manager='Bình' | Bình cũng thấy 2 > 1; Bình sửa dòng khác (dòng của Bình).
Tx An -> PostgreSQL: COMMIT | Thành công.
Tx Bình -> PostgreSQL: COMMIT | Thành công vì không hề đụng cùng dòng với An!
note: Kết quả: 0 người trực ở kho Hà Nội — vi phạm hoàn toàn quy tắc nghiệp vụ
```

### 3.3 Serializable trên PostgreSQL: cơ chế SSI (Serializable Snapshot Isolation)

Thay vì dùng khoá đọc nặng nề (Two-Phase Locking) làm đọc chặn ghi, PostgreSQL (từ bản 9.1+) cài đặt Serializable bằng thuật toán **SSI (*Serializable Snapshot Isolation*)**: vẫn giữ toàn bộ tốc độ "đọc không chặn ghi" của Snapshot Isolation, nhưng theo dõi ngầm các **phụ thuộc đọc–ghi** giữa các transaction chạy chồng thời gian để phát hiện vòng phụ thuộc và huỷ một bên bằng lỗi `40001`:

```flow
title: Serializable (SSI) phát hiện Write Skew và huỷ một bên bằng 40001
actors: Tx An, PostgreSQL (SSI), Tx Bình
Tx An -> PostgreSQL (SSI): SELECT count(*) ... (SERIALIZABLE) | Gắn SIRead lock (dấu vết đọc, KHÔNG chặn ai) lên khoảng kho HN.
Tx Bình -> PostgreSQL (SSI): SELECT count(*) ... (SERIALIZABLE) | Gắn SIRead lock của Bình lên khoảng kho HN.
Tx An -> PostgreSQL (SSI): UPDATE dòng của An | An ghi vào tập Bình đã đọc -> cạnh phụ thuộc: Bình đọc trước An ghi.
Tx Bình -> PostgreSQL (SSI): UPDATE dòng của Bình | Bình ghi vào tập An đã đọc -> cạnh ngược lại: An đọc trước Bình ghi!
Tx An -> PostgreSQL (SSI): COMMIT | An commit trước thành công; dấu vết vẫn giữ tới khi tx chồng lấn xong.
PostgreSQL (SSI) -x Tx Bình: ERROR 40001 could not serialize access | Phát hiện cấu trúc nguy hiểm (vòng 2 chiều) -> huỷ Bình!
Tx Bình -> PostgreSQL (SSI): Retry từ đầu: BEGIN; SELECT count(*) ... | Ứng dụng bắt 40001 và chạy lại toàn bộ transaction.
PostgreSQL (SSI) --> Tx Bình: count = 1 (chỉ còn mình Bình) | Logic nghiệp vụ từ chối cho nghỉ -> quy tắc được bảo toàn!
```

Bốn chi tiết nội bộ của **SSI** cực kỳ quan trọng khi chạy production:

1. **SIRead Lock (Predicate Lock) không phải khoá chặn:** Nó chỉ là dấu vết ghi nhớ "transaction này đã quét phạm vi dữ liệu X" trong bộ nhớ chia sẻ (`pg_locks` với `mode = 'SIReadLock'`), được giữ **ngay cả sau khi transaction đã commit** cho tới khi mọi transaction chạy chồng lấn với nó kết thúc.
2. **Cấu trúc nguy hiểm (*Dangerous Structure*) và nguồn gốc huỷ nhầm (*False Positive*):** SSI không tốn CPU duyệt toàn bộ đồ thị phụ thuộc khổng lồ; chỉ cần thấy một transaction nằm giữa 2 cạnh phụ thuộc đọc–ghi liên tiếp thoả điều kiện commit là nó chủ động huỷ 1 bên. Do đó SSI thỉnh thoảng huỷ nhầm cả những transaction không thật sự tạo vòng.
3. **Thiếu Index sẽ biến SSI thành thảm hoạ `40001`:** Nếu câu `SELECT count(*) ... WHERE warehouse = 'HN'` dùng B-Tree index trên `warehouse`, SIRead lock chỉ đánh dấu trên đúng khoảng page lá của kho `'HN'`. Nếu **thiếu index** khiến PostgreSQL chạy `Seq Scan`, SIRead lock buộc phải đánh dấu lên **toàn bộ bảng `shifts`** — lúc đó nhân viên ở kho Sài Gòn cập nhật ca trực cũng va chạm SIRead lock với kho Hà Nội và nổ `40001` hàng loạt! Tương tự, mỗi transaction có trần `max_pred_locks_per_transaction` (mặc định **64**); vượt trần, lock bị gộp thô lên cấp page rồi cấp bảng làm tăng mạnh huỷ nhầm.
4. **Mọi transaction liên quan đều phải chạy ở Serializable** thì bảo đảm mới trọn vẹn. Riêng với báo cáo chỉ đọc chạy lâu cần nhất quán tuyệt đối theo thứ tự tuần tự, PostgreSQL cung cấp **`BEGIN ISOLATION LEVEL SERIALIZABLE READ ONLY DEFERRABLE`**: transaction đợi ngắn lúc đầu để lấy một *safe snapshot* rồi chạy mượt mà không cần tạo SIRead lock và **không bao giờ bị huỷ `40001`** (ngăn cả read-only anomaly rất hiếm gặp ở Repeatable Read).

### 3.4 Khác biệt cốt tử: PostgreSQL 16+ vs MySQL 8 InnoDB

Cùng tên gọi theo chuẩn SQL, nhưng cách cài đặt giữa PostgreSQL và MySQL InnoDB khác nhau ở những chỗ chết người:

| Khía cạnh | PostgreSQL 16+ | MySQL 8 (InnoDB) |
|---|---|---|
| **Mức mặc định** | **Read Committed** | **Repeatable Read** |
| **`SELECT` thường ở Repeatable Read** | Đọc trên 1 snapshot của cả transaction | Đọc trên 1 snapshot (*Consistent Read* qua Undo Log) |
| **`UPDATE` / `FOR UPDATE` ở Repeatable Read** | Kiểm tra bản mới nhất; nếu đã đổi sau snapshot → **lỗi `40001`** | Chuyển sang **Current Read** (đọc bản mới nhất đã commit), **không báo lỗi**; dùng **Next-Key Lock / Gap Lock** chặn phantom |
| **Lost Update (đọc rồi ghi giá trị tính trong Java) ở Repeatable Read** | **Bị phát hiện** (bên sau lỗi `40001`) | **KHÔNG phát hiện — vẫn âm thầm mất cập nhật!** |
| **Cài đặt `Serializable`** | **SSI** (đọc không chặn ghi; phát hiện phụ thuộc thì huỷ `40001`) | **Khoá (2PL)**: mọi `SELECT` thường (khi tắt autocommit) tự biến thành `SELECT ... FOR SHARE` → chờ khoá và deadlock tăng mạnh |

*(Mở rộng với 2 hệ quản trị lớn khác: **Oracle** đặt tên mức Snapshot Isolation là `SERIALIZABLE` nên thực chất vẫn để lọt Write Skew; còn **SQL Server** mặc định chạy Read Committed dùng khoá đọc chặn ghi trừ khi bật `READ_COMMITTED_SNAPSHOT`, và cung cấp mức `SNAPSHOT` riêng tương đương Repeatable Read của PostgreSQL).*

## 4. Triển khai thực tế và kiểm thử trong Spring Boot 3 & PostgreSQL

Mục này giải quyết dứt điểm cả 3 sự cố của **ShopNow** (cộng thêm bài toán tập dòng rỗng bằng Exclusion Constraint) và cung cấp bài test Testcontainers ép hai luồng xen kẽ để kiểm chứng Write Skew ngay trên CI.

### 4.1 Sửa 3 sự cố ShopNow và bài toán "Tập dòng rỗng"

**1. Voucher (Lost Update) — dùng câu nguyên tử + `CHECK`, không cần nâng Isolation:**

```sql
ALTER TABLE vouchers ADD CONSTRAINT chk_vouchers_used CHECK (used <= max_uses);

UPDATE vouchers
SET used = used + 1
WHERE code = 'SALE10' AND used < max_uses
RETURNING used; -- 0 dòng trả về -> voucher đã hết lượt
```

**2. Báo cáo đối soát (Read Skew) — dùng `REPEATABLE READ` + `readOnly = true` trong Spring:**

```java
@Service
public class ReconciliationService {

    private final OrderRepository orders;
    private final PaymentRepository payments;

    public ReconciliationService(OrderRepository orders, PaymentRepository payments) {
        this.orders = orders;
        this.payments = payments;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public ReconciliationReport reconcile(LocalDate day) {
        long orderTotal = orders.sumPaidOn(day);     // câu 1 chụp snapshot cho cả tx
        long paymentTotal = payments.sumSettledOn(day); // câu 2 dùng chung đúng snapshot đó
        return new ReconciliationReport(day, orderTotal, paymentTotal);
    }
}
```

Bốn lưu ý Spring khi đặt `isolation` trên `@Transactional`: (1) với JPA cần `HibernateJpaDialect` (Spring Boot tự cấu hình sẵn); (2) `isolation` **chỉ có tác dụng ở transaction ngoài cùng** — gọi vào method con có `Propagation.REQUIRED` sẽ giữ nguyên mức của transaction cha; (3) `readOnly = true` vừa tắt bước dirty checking của Hibernate, vừa đặt kết nối PostgreSQL thành `READ ONLY` (không thể ghi nhầm); (4) HikariCP tự khôi phục lại mức isolation mặc định khi trả connection về pool.

**3. Ca trực (Write Skew) — dùng `SERIALIZABLE` + vòng lặp Retry ngoài Transaction:**

```java
@Service
public class ShiftLeaveService {

    private final TransactionTemplate serializableTx;
    private final ShiftRepository shifts;

    public ShiftLeaveService(PlatformTransactionManager txManager, ShiftRepository shifts) {
        this.serializableTx = new TransactionTemplate(txManager);
        this.serializableTx.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        this.shifts = shifts;
    }

    public void requestLeave(String manager, String warehouse) {
        for (int attempt = 1; ; attempt++) {
            try {
                serializableTx.executeWithoutResult(status -> {
                    int onDuty = shifts.countOnDuty(warehouse);
                    if (onDuty <= 1) throw new LastManagerOnDutyException(warehouse);
                    shifts.markOffDuty(manager);
                });
                return;
            } catch (ConcurrencyFailureException e) { // Spring gom cả 40001 và 40P01 vào đây
                if (attempt >= 3) throw e;
                long waitMs = 20L * attempt + ThreadLocalRandom.current().nextInt(25);
                sleepUninterruptibly(waitMs);
            }
        }
    }
}
```

*(Thay thế rẻ hơn khi tập dòng đã tồn tại: giữ Read Committed và chạy `SELECT manager FROM shifts WHERE warehouse = 'HN' AND on_duty FOR UPDATE` — cả hai transaction buộc phải khoá cùng tập dòng đang trực nên xếp hàng lần lượt).*

**4. Khi tập dòng đang RỖNG — dùng Exclusion Constraint thay cho `FOR UPDATE`:**
Giả sử khách đặt khung giờ giao hàng cho xe tải số 7 từ 9:00–10:00. Vì **chưa có dòng nào tồn tại** trong khoảng đó, `SELECT ... FOR UPDATE` trả về 0 dòng và **không khoá được gì cả** — hai khách vẫn cùng `INSERT` đè lịch nhau! Thay vì nâng cả hệ thống lên Serializable, PostgreSQL có vũ khí **Exclusion Constraint** (kết hợp `btree_gist`) chặn tuyệt đối mọi khung giờ giao nhau ở **mọi mức isolation** mà không cần vòng lặp retry:

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;

CREATE TABLE delivery_slots (
    id        BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    truck_id  BIGINT    NOT NULL,
    during    TSTZRANGE NOT NULL,
    order_id  BIGINT    NOT NULL,
    EXCLUDE USING gist (truck_id WITH =, during WITH &&) -- cùng xe & khoảng thời gian giao nhau -> CẤM
);
```

Khi hai transaction chèn khung giờ chồng lấn đồng thời, PostgreSQL xử lý giống ràng buộc `UNIQUE`: bên sau đợi bên trước kết thúc rồi văng lỗi `23P01` (`exclusion_violation` — Spring dịch sang `DataIntegrityViolationException`), ứng dụng chỉ việc báo "Khung giờ đã có người đặt".

### 4.2 Integration Test ép 2 luồng xen kẽ chứng minh chặn Write Skew

Lỗi isolation không bao giờ lộ ra khi test tuần tự. Dùng `CountDownLatch(2)` để ép đúng kịch bản An và Bình cùng đọc thấy `2` người trực trước khi cả hai cùng `UPDATE`:

```java
@SpringBootTest
@Testcontainers
class WriteSkewIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired PlatformTransactionManager txManager;
    @Autowired ShiftRepository shifts;

    @Test
    void serializableBlocksWriteSkewWhenBothManagersLeaveSimultaneously() throws Exception {
        shifts.seedOnDuty("HN", List.of("An", "Bình"));
        var tx = new TransactionTemplate(txManager);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);

        var bothRead = new CountDownLatch(2);
        Callable<String> leave = () -> tx.execute(status -> {
            int onDuty = shifts.countOnDuty("HN");   // cả 2 luồng đều đọc thấy 2
            bothRead.countDown();
            await(bothRead);                         // giữ lại cho tới khi cả 2 cùng đọc xong
            if (onDuty <= 1) return "REJECTED";
            shifts.markOffDuty(Thread.currentThread().getName());
            return "LEFT";
        });

        try (var pool = Executors.newFixedThreadPool(2, namedThreads("An", "Bình"))) {
            List<Future<String>> results = pool.invokeAll(List.of(leave, leave));
            long serializedErrors = results.stream()
                .filter(this::failedWithSqlState40001).count();

            assertThat(serializedErrors).isEqualTo(1);         // đúng 1 bên bị SSI huỷ (40001)
            assertThat(shifts.countOnDuty("HN")).isEqualTo(1); // vẫn còn đúng 1 người trực!
        }
    }
}
```

Nếu bạn thử đổi `ISOLATION_SERIALIZABLE` trong test trên thành `ISOLATION_REPEATABLE_READ`, test sẽ lập tức đỏ: `serializedErrors == 0` và `countOnDuty("HN") == 0`! Giữ bài test này trong pipeline CI để chặn mọi PR vô tình hạ mức isolation.

## 5. Bẫy thường gặp và sự cố

### 5.1 Nghĩ rằng `@Transactional` mặc định đã chống được Lost Update

- **Triệu chứng:** Số lượt voucher vượt hạn mức, ví bị âm, điểm thưởng bị cộng thiếu lúc cao điểm.
- **Nguyên nhân:** Read Committed mặc định của PostgreSQL không chặn mẫu `SELECT` → tính trong Java → `UPDATE` giá trị đã tính; và dù đặt câu `UPDATE ... WHERE balance >= ?` đúng, nếu API không có idempotency key mà client tự retry khi timeout mạng thì vẫn có thể trừ tiền 2 lần!
- **Cách phát hiện:** Kiểm tra các service có mẫu `findById()` + `setX(getX() + 1)` + `save()` thiếu `@Version`/`@Lock`; viết test đa luồng (50 thread cùng gọi 1 API).
- **Cách sửa:** Ưu tiên câu `UPDATE` nguyên tử có điều kiện kèm ràng buộc `CHECK`, hoặc `FOR UPDATE` / `@Version`; kết hợp idempotency key cho API tài chính.

### 5.2 Nâng lên `SERIALIZABLE` (hoặc `REPEATABLE READ` ghi trên PG) mà không có Retry

- **Triệu chứng:** Ngay sau khi nâng isolation level lên production, người dùng liên tục dính lỗi HTTP 500 ngẫu nhiên vào giờ cao điểm với log `ERROR: could not serialize access due to read/write dependencies` (`SQLSTATE 40001`).
- **Nguyên nhân:** `40001` **không phải bug**, mà là cơ chế thiết kế mặc định của SSI (và Repeatable Read khi ghi cùng dòng trên PostgreSQL).
- **Cách phát hiện:** Log ứng dụng xuất hiện `CannotSerializeTransactionException` hoặc `PessimisticLockingFailureException` mang SQLSTATE `40001`.
- **Cách sửa:** Luôn bọc vòng lặp retry **bên ngoài** `@Transactional` để chạy lại toàn bộ transaction từ câu `SELECT` đầu tiên, có giới hạn số lần thử (3–5 lần) và backoff có jitter.

### 5.3 Đặt side effect ngoài database bên trong Transaction có Retry

- **Triệu chứng:** Khi có xung đột `40001`, khách hàng nhận 2 email xác nhận hoặc bị trừ thẻ thanh toán 2 lần dù đơn hàng chỉ tạo 1 lần.
- **Nguyên nhân:** Transaction lần 1 đã kịp gọi HTTP cổng thanh toán / gửi email rồi mới bị SSI huỷ lúc `COMMIT`; vòng retry chạy lại transaction lần 2 tiếp tục gọi HTTP lần nữa.
- **Cách phát hiện:** Đối chiếu số lượt gọi đối tác bên ngoài cao hơn số dòng commit trong DB, trùng thời điểm tăng metric `40001`.
- **Cách sửa:** Tuyệt đối chỉ đặt thao tác DB trong transaction có retry; mọi tác động ngoài DB đẩy sang Outbox Pattern hoặc `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` kèm idempotency key.

### 5.4 Dùng `SELECT ... FOR UPDATE` để chặn ghi trùng trên tập dòng đang rỗng

- **Triệu chứng:** Quy tắc "mỗi khách chỉ có tối đa 1 đơn nháp đang mở" hoặc "mỗi xe chỉ nhận 1 khung giờ không chồng lấn" vẫn bị phá khi hai request tới cùng mili giây.
- **Nguyên nhân:** Khi chưa có dòng nào trong bảng, `SELECT ... WHERE user_id = 42 AND status = 'ACTIVE' FOR UPDATE` trả về **0 dòng** nên **không có dòng nào được khoá** — cả hai transaction đều qua lọt và cùng chạy `INSERT`!
- **Cách phát hiện:** Dữ liệu xuất hiện 2 bản ghi `'ACTIVE'` cùng `user_id` hoặc 2 khung giờ giao nhau tạo trong cùng mili giây.
- **Cách sửa:** Dùng **Partial Unique Index** (`CREATE UNIQUE INDEX ON bookings (user_id) WHERE status = 'ACTIVE'`), **Exclusion Constraint** (cho khoảng thời gian), khoá trên một **dòng cha/người gác** đã tồn tại (`SELECT id FROM users WHERE id = 42 FOR UPDATE`), hoặc `SERIALIZABLE`.

:::pitfall Giả định Repeatable Read của MySQL InnoDB bảo vệ giống PostgreSQL
Khi chuyển codebase từ PostgreSQL sang MySQL InnoDB (hoặc ngược lại), đây là cái bẫy cực dễ sập: trên PostgreSQL, đoạn code đọc rồi ghi giá trị đã tính ở mức Repeatable Read sẽ báo lỗi `40001` khi đụng nhau. Nhưng trên **MySQL InnoDB**, ở cùng mức Repeatable Read, `SELECT` đọc snapshot cũ còn `UPDATE` lại đọc bản mới nhất (**current read**) và **không báo bất kỳ lỗi nào** — cập nhật của bên trước vẫn bị ghi đè mất trắng!
:::

## 6. Trade-off, so sánh và khi nào không dùng

Đừng bao giờ mặc định nâng cả hệ thống lên Serializable "cho an toàn". Luôn chọn công cụ **đơn giản và hẹp nhất** nhưng giải quyết triệt để đúng loại xung đột:

| Loại xung đột / Yêu cầu nghiệp vụ | Công cụ tối ưu nhất | Lý do chọn |
|---|---|---|
| **Cập nhật 1 dòng theo giá trị của chính nó** (tồn kho, số dư ví, lượt voucher) | `UPDATE ... SET x = x - n WHERE x >= n` + `CHECK` | 1 câu lệnh, khoá cực ngắn, không cần nâng isolation hay retry `40001` |
| **Cấm trùng lặp hoặc cấm chồng khoảng trên dòng chưa tồn tại** (email, đặt phòng, khung giờ) | `UNIQUE` / Partial Unique Index / **Exclusion Constraint** | Đúng ở mọi mức isolation, chặn hoàn hảo kể cả khi tập dòng đang rỗng |
| **Đọc nhất quán nhiều bảng tại cùng 1 thời điểm** (báo cáo, đối soát) | `REPEATABLE READ READ ONLY` *(trên Replica nếu chạy lâu)* | Không bị Read Skew, không bao giờ dính lỗi `40001` |
| **Quy tắc trải nhiều dòng đã tồn tại rõ ràng** (ca trực, giỏ nhiều SKU) | `SELECT ... FOR UPDATE` (sắp xếp theo ID) ở Read Committed | Không tạo SIRead lock, không bị false positive `40001` |
| **Quy tắc phức tạp trải nhiều bảng khó xác định tập khoá** | `SERIALIZABLE` (SSI) + vòng retry ngoài tx + Index chuẩn | Đảm bảo toán học tương đương chạy tuần tự, chặn mọi Write Skew |
| **Thao tác kéo dài có con người tương tác** (sửa form nhiều phút) | Optimistic Locking (`@Version`) | Không giữ khoá, không giữ snapshot chặn VACUUM |

**Khi nào KHÔNG nên bật `SERIALIZABLE`:**
- **Đặt `default_transaction_isolation = 'serializable'` cho toàn bộ database:** Mọi API đọc/ghi đơn giản đều phải trả chi phí theo dõi SIRead lock và gánh rủi ro `40001` dù không cần thiết; nhiều thư viện hoặc code cũ chưa viết vòng retry sẽ ném HTTP 500 khắp nơi.
- **Luồng có câu truy vấn chạy `Seq Scan` trên bảng lớn ghi nhiều:** SIRead lock bị nâng lên cấp toàn bảng khiến tỷ lệ huỷ nhầm `40001` vọt lên 30–50%, đánh sập throughput hệ thống.

Cây quyết định nhanh chọn cơ chế bảo vệ đồng thời:

```text
Đoạn code đọc rồi ghi có thể sai nếu dữ liệu đổi giữa chừng?
  |-- Chỉ đọc nhiều bảng cần cùng thời điểm?
  |     +-- Có -> REPEATABLE READ READ ONLY (chạy Replica nếu dài)
  +-- Có ghi dữ liệu:
        |-- Sửa 1 dòng theo giá trị chính nó? -> Atomic UPDATE + CHECK
        |-- Cấm trùng / chồng khoảng INSERT?  -> UNIQUE / EXCLUDE gist
        |-- Tập dòng tồn tại rõ ràng?         -> FOR UPDATE (ORDER BY)
        +-- Quy tắc đa bảng phức tạp khó khoá? -> SERIALIZABLE + Retry
```

## 7. Vận hành production

Vận hành hệ thống có sử dụng `REPEATABLE READ` và `SERIALIZABLE` đòi hỏi giám sát sát sao tỷ lệ lỗi `40001`, tình trạng gộp SIRead lock và tuổi snapshot.

### 7.1 Câu SQL chẩn đoán SIRead Lock và Transaction Isolation

Khi tỷ lệ lỗi `40001` tăng bất thường trên một bảng dù các giao dịch chạm những dữ liệu khác nhau, kiểm tra ngay xem **SIRead lock** có đang bị phình lên cấp **`relation`** (toàn bảng — dấu hiệu của `Seq Scan` hoặc tràn `max_pred_locks_per_transaction`) hay không:

```sql
-- Kiểm tra phân bổ SIReadLock theo mức độ (tuple / page / relation)
SELECT l.locktype,
       l.relation::regclass AS table_name,
       count(*)             AS siread_locks
FROM pg_locks l
WHERE l.mode = 'SIReadLock'
GROUP BY l.locktype, l.relation
ORDER BY siread_locks DESC;

-- Kiểm tra cấu hình giới hạn predicate lock hiện tại
SHOW max_pred_locks_per_transaction; -- mặc định 64
SHOW max_pred_locks_per_relation;    -- mặc định -2 (tự tính theo page)
SHOW default_transaction_isolation;  -- nên giữ 'read committed' toàn cục
```

### 7.2 Metric và ngưỡng Alert khuyến nghị

| Metric cần theo dõi | Nguồn | Ngưỡng Alert gợi ý | Hành động xử lý |
|---|---|---|---|
| **Tỷ lệ lỗi `40001` (serialization failure)** | App metric (Micrometer counter theo endpoint) | Warning > 1% request; Critical > 5% | Kiểm tra `EXPLAIN ANALYZE` tìm `Seq Scan`, rút ngắn thời gian tx |
| **Tỷ lệ retry chạm trần (exhausted retries)** | App metric / HTTP 500 | > 0 liên tục trong 5 phút | Xem lại mức contention, tăng backoff jitter hoặc đổi sang `FOR UPDATE` / ràng buộc |
| **SIReadLock cấp `relation`** | `pg_locks` (`mode='SIReadLock'`) | Xuất hiện liên tục trên bảng OLTP lớn | Bổ sung B-Tree index cho điều kiện `WHERE` trong tx Serializable |
| **Tuổi snapshot của báo cáo `REPEATABLE READ`** | `pg_stat_activity` (`backend_xmin`) | > 10 phút trên Primary | Dời báo cáo sang Read Replica hoặc tối ưu truy vấn để không chặn VACUUM |

### 7.3 Quy trình xử lý khi bão `40001` xảy ra trên production

1. **Xác định endpoint & cặp câu SQL xung đột:** Xem log ứng dụng và metric `40001` để khoanh vùng đúng luồng nghiệp vụ đang tăng đột biến lỗi.
2. **Soi `EXPLAIN (ANALYZE, BUFFERS)` cho mọi câu `SELECT` bên trong transaction Serializable:** Nếu có bất kỳ câu nào rơi vào `Seq Scan`, tạo ngay B-Tree index (`CREATE INDEX CONCURRENTLY`) để thu hẹp SIRead lock từ toàn bảng về đúng vài trang lá.
3. **Kiểm tra độ dài transaction & ngưỡng `max_pred_locks_per_transaction`:** Nếu transaction đọc quá nhiều dòng gây gộp lock lên cấp page/relation, cân nhắc tăng `max_pred_locks_per_transaction` (ví dụ lên 128–256, cần restart PostgreSQL) hoặc rút gọn phạm vi dữ liệu đọc.
4. **Hạ nhiệt kiến trúc nếu contention tự nhiên quá cao:** Với quy tắc có thể ép bằng ràng buộc (`UNIQUE`, `EXCLUDE USING gist`) hoặc khoá dòng tường minh (`FOR UPDATE`), chuyển sang cách đó để bỏ hẳn chi phí SSI và retry.

## 8. Checklist khi Review PR có Isolation & Retry

- **PR có nâng `isolation` lên `REPEATABLE_READ` hay `SERIALIZABLE` mà quên vòng lặp retry cho `40001` không?** Kiểm tra kỹ vòng retry phải nằm ở bean ngoài `@Transactional`, có giới hạn số lần và backoff jitter.
- **Transaction đặt `isolation` tuỳ chỉnh có đang bị gọi lồng bên trong một `@Transactional` cha không?** Với `Propagation.REQUIRED`, khai báo `isolation` ở method con sẽ bị bỏ qua âm thầm.
- **Mọi câu `SELECT` bên trong transaction `SERIALIZABLE` đã có Index phù hợp cho mệnh đề `WHERE` chưa?** Tránh tuyệt đối `Seq Scan` gây SIRead lock toàn bảng và bão huỷ nhầm `40001`.
- **Có lời gọi API ngoài, gửi email hay publish message trực tiếp nằm trong transaction có retry không?** Yêu cầu chuyển sang Outbox hoặc `AFTER_COMMIT` để không bị gửi đúp khi retry.
- **Có dùng `SELECT ... FOR UPDATE` để chặn tạo trùng khi tập dòng có thể đang rỗng không?** Yêu cầu thay bằng Partial Unique Index, Exclusion Constraint hoặc khoá dòng cha.

## 9. Góc phỏng vấn

:::interview "Repeatable Read khác Serializable thế nào? Write Skew là gì, cho ví dụ thực tế và cách xử lý?"
Trả lời rõ cơ chế của **PostgreSQL** và đối chiếu với **MySQL**:

- **Repeatable Read trên PostgreSQL (Snapshot Isolation):** Chụp một snapshot duy nhất ở câu lệnh đầu tiên và giữ cho cả transaction. Nó chặn sạch Dirty Read, Non-Repeatable Read, Read Skew, Phantom Read, và phát hiện **Lost Update** khi hai bên sửa cùng một dòng (lỗi `40001`). Tuy nhiên nó vẫn để lọt **Write Skew**.
- **Write Skew là gì:** Hai transaction cùng đọc một tập dữ liệu chung để kiểm tra một quy tắc nghiệp vụ, rồi mỗi bên cập nhật **những dòng khác nhau** nên không hề đụng row lock hay xung đột phiên bản dòng; khi cả hai cùng commit, kết quả gộp lại phá vỡ quy tắc. *Ví dụ:* Quy tắc luôn có ít nhất 1 quản lý trực kho Hà Nội — An và Bình cùng đọc thấy `count = 2`, An sửa dòng của An thành nghỉ, Bình sửa dòng của Bình thành nghỉ → cả hai commit thành công, còn 0 người trực.
- **Serializable trên PostgreSQL (SSI):** Vẫn dùng snapshot không chặn đọc, nhưng gắn dấu vết **SIRead lock** theo dõi phụ thuộc đọc–ghi giữa các transaction chạy chồng lấn. Khi phát hiện cấu trúc phụ thuộc hai chiều (như An ↔ Bình), SSI huỷ một bên với **`SQLSTATE 40001`** — ứng dụng **bắt buộc phải retry toàn bộ transaction**.
- **Giải pháp thay thế rẻ hơn Serializable:** Khoá tập dòng chung bằng `SELECT ... FOR UPDATE` (nếu dòng đã tồn tại), khoá dòng cha ("người gác"), hoặc dùng ràng buộc DB (`UNIQUE`, `CHECK`, **Exclusion Constraint** cho khung giờ rỗng).

**Follow-up hay gặp:**
- *"Phantom Read khác Write Skew ở điểm nào?"* → Phantom Read là hiện tượng **đọc lại** cùng điều kiện `WHERE` trong một transaction thấy xuất hiện thêm dòng mới do bên kia chèn; Snapshot Isolation đã chặn được Phantom Read. Còn Write Skew là hiện tượng **hai bên cùng ghi vào các dòng khác nhau** làm vỡ invariant nghiệp vụ — Snapshot Isolation vẫn không chặn được.
- *"Tại sao bật Serializable mà tỷ lệ lỗi `40001` tăng cao dù các transaction thao tác trên các dữ liệu không liên quan nhau?"* → Do hiện tượng huỷ nhầm (*false positive*) của SSI: thường vì câu `SELECT` thiếu index dẫn tới `Seq Scan` làm SIRead lock bị đánh dấu lên **toàn bộ bảng**, hoặc vượt `max_pred_locks_per_transaction` (64) khiến lock bị gộp thô lên page/bảng. Bổ sung index chuẩn và giữ transaction ngắn sẽ giải quyết triệt để.

**Bị trừ điểm:** Khẳng định "Repeatable Read là đủ an toàn cho mọi bài toán", bật Serializable nhưng không đề cập bắt buộc phải retry `40001`, hoặc nói về Repeatable Read mà không nêu rõ sự khác biệt giữa PostgreSQL và MySQL InnoDB.
:::

:::interview "Read Committed của PostgreSQL hoạt động thế nào? Bạn xử lý Lost Update theo thứ tự ưu tiên nào?"
Trả lời trực diện cơ chế snapshot và thang ưu tiên giải pháp thực chiến:

- **Read Committed (mặc định PostgreSQL):** Mỗi câu lệnh SQL chụp một snapshot mới tại thời điểm câu đó bắt đầu. Do đó không bao giờ có Dirty Read, nhưng hai câu `SELECT` trong cùng transaction có thể thấy kết quả khác nhau (**Non-Repeatable Read**, **Read Skew**, **Phantom Read**). Muốn báo cáo nhiều bảng nhất quán tại một thời điểm, nâng riêng transaction đó lên `REPEATABLE READ READ ONLY`.
- **Vì sao Read Committed vẫn bị Lost Update:** Khi code đọc `used = 999` bằng `SELECT` thường, tự tính `1000` trong Java rồi chạy `UPDATE SET used = 1000`, khoá dòng chỉ bắt bên sau chờ chứ không bắt bên sau tính lại — bên sau ghi đè `1000` làm mất cập nhật của bên trước.
- **Thứ tự ưu tiên xử lý Lost Update:**
  1. **Câu `UPDATE` nguyên tử có điều kiện + `CHECK`** (`SET used = used + 1 WHERE used < max_uses`): PostgreSQL chờ khoá rồi tự đánh giá lại `WHERE` trên phiên bản mới nhất (re-evaluation) — nhanh và gọn nhất.
  2. **`SELECT ... FOR UPDATE`** (theo thứ tự ID) cho logic nhiều bước liên bảng.
  3. **Optimistic Locking (`@Version`)** cho thao tác kéo dài có người dùng sửa form.
  4. **Nâng `REPEATABLE READ` / `SERIALIZABLE` trên PostgreSQL** kèm vòng lặp retry toàn bộ transaction khi gặp `40001`.

**Follow-up hay gặp:**
- *"Cùng đoạn code đọc rồi ghi giá trị đã tính trong Java, nếu chạy ở Repeatable Read trên MySQL InnoDB thì có báo lỗi `40001` như PostgreSQL không?"* → **Không!** Trên MySQL InnoDB, ở Repeatable Read, `SELECT` thường đọc snapshot cũ nhưng `UPDATE` lại chuyển sang *current read* (đọc bản mới nhất) và ghi đè luôn mà không văng lỗi — Lost Update vẫn xảy ra âm thầm trừ khi bạn dùng `UPDATE` nguyên tử, `FOR UPDATE` hoặc `@Version`.
- *"Vì sao transaction chỉ đọc (`READ ONLY`) ở mức Repeatable Read trên PostgreSQL không bao giờ gặp lỗi `40001`?"* → Vì lỗi `40001` ở Repeatable Read chỉ phát sinh khi một transaction cố gắng **ghi/khoá** lên một dòng đã bị thay đổi sau snapshot của nó; transaction chỉ đọc không hề ghi nên không xung đột (chỉ lưu ý không chạy báo cáo quá lâu trên Primary để tránh giữ snapshot chặn VACUUM).

**Bị trừ điểm:** Nghĩ mọi câu SQL trong một `@Transactional` mặc định đều nhìn thấy cùng một mốc thời gian, hoặc tin rằng chuyển sang MySQL Repeatable Read mặc định là tự động hết Lost Update.
:::

## Key takeaways

- Read Committed (mặc định PostgreSQL) chụp snapshot mới cho mỗi câu SQL: chặn Dirty Read nhưng còn Non-Repeatable Read, Read Skew, Phantom và Lost Update.
- Repeatable Read trên PostgreSQL là Snapshot Isolation: chặn Phantom và phát hiện Lost Update cùng dòng (`40001`), nhưng vẫn để lọt Write Skew khác dòng.
- Serializable trên PostgreSQL dùng SSI (SIRead lock + phát hiện phụ thuộc): chặn mọi anomaly bằng cách huỷ 1 bên (`40001`), ứng dụng bắt buộc retry cả tx.
- MySQL InnoDB khác PostgreSQL: Repeatable Read mặc định vẫn để lọt Lost Update đọc-rồi-ghi, còn Serializable khoá cả `SELECT` thường bằng `FOR SHARE`.
- Luôn ưu tiên công cụ hẹp nhất: `UPDATE` nguyên tử + `CHECK`, `UNIQUE`/Exclusion Constraint (cho tập dòng rỗng), `FOR UPDATE` trước khi dùng Serializable.
