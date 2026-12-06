---
id: art-database-transactions-acid
slug: database-transactions-acid
title: "Transaction và ACID: COMMIT, ROLLBACK, autocommit và WAL"
summary: "Transaction giải quyết vấn đề gì, bốn tính chất ACID nghĩa là gì trong thực tế, COMMIT và ROLLBACK hoạt động ra sao, autocommit là gì, và WAL giúp dữ liệu đã commit không mất khi database crash."
topic: database
subtopic: "Transaction"
level: basic
readTimeMin: 24
tags: [transaction, acid, commit, rollback, autocommit, wal, durability]
updatedAt: 2026-11-27
relatedQuestions: [q-database-13, q-database-14, q-database-02]
relatedArticles: [database-query-execution-basics, database-locking, database-isolation-levels, database-connections-and-pooling, database-upsert-batch-writes, database-backup-restore, database-jdbc-basics]
---

Đặt một đơn hàng ở ShopNow gồm nhiều thao tác: tạo đơn, ghi các dòng sản phẩm, trừ tồn kho, ghi nhận thanh toán. Nếu database dừng giữa chừng, hoặc một bước lỗi, dữ liệu không được phép ở trạng thái "nửa vời": đã trừ kho mà không có đơn. **Transaction** là cơ chế đảm bảo điều đó, và bốn chữ **ACID** là lời hứa của database về transaction. Đây là nền cho mọi bài sau về khoá, MVCC, isolation và replication.

## 1. Tổng quan: transaction là gì và tại sao cần

Mục này trả lời: transaction giải quyết vấn đề gì, ACID hứa hẹn điều gì, và cái giá của những lời hứa đó.

### 1.1 Vấn đề cần giải quyết

Ba sự cố trong luồng đặt hàng và ví điện tử của **ShopNow**, khi code chạy mỗi câu SQL như một thao tác độc lập:

- Trừ tồn kho thành công, rồi câu `INSERT` đơn hàng lỗi vì một ràng buộc. Kết quả: kho bị trừ, không có đơn. Cuối tháng tồn kho lệch 312 sản phẩm (số liệu minh hoạ).
- Chuyển tiền giữa hai ví: trừ ví A xong thì database bị khởi động lại; ví B chưa được cộng. **Tiền biến mất.**
- Sau một lần mất điện máy chủ database, đội lo lắng: các đơn đã báo "thành công" cho khách trước lúc mất điện có còn không?

### 1.2 Transaction và ACID là gì

**Transaction** là một nhóm thao tác database được xử lý như **một đơn vị**: hoặc tất cả có hiệu lực (**COMMIT**), hoặc không thao tác nào có hiệu lực (**ROLLBACK**). Database hứa bốn tính chất, viết tắt **ACID**:

- **Atomicity (nguyên tử)**: tất cả hoặc không gì cả. Lỗi giữa chừng thì mọi thay đổi trước đó bị huỷ.
- **Consistency (nhất quán)**: transaction đưa database từ trạng thái hợp lệ sang trạng thái hợp lệ; mọi ràng buộc (khoá ngoại, `CHECK`, `UNIQUE`) đều được giữ.
- **Isolation (cô lập)**: các transaction chạy đồng thời không thấy trạng thái dở dang của nhau, ở mức độ do **isolation level** quy định.
- **Durability (bền vững)**: đã COMMIT thì không mất, kể cả khi database crash ngay sau đó.

Hình dung chuyển tiền ở quầy ngân hàng: giao dịch viên ghi phiếu, trừ tài khoản A, cộng tài khoản B, rồi mới đóng dấu "hoàn tất". Nếu mất điện trước khi đóng dấu, mọi thứ được huỷ như chưa xảy ra (A). Không ai thấy lúc tiền đã rời A mà chưa tới B (I). Đã đóng dấu thì giao dịch nằm trong sổ cái, mất điện cũng không mất (D). Phép so sánh dừng ở chỗ: "sổ cái" của database là **WAL**, được ghi xuống disk trước cả dữ liệu thật.

```text
 BEGIN
   UPDATE wallets SET balance = balance - 500000 WHERE id = 'A';
   UPDATE wallets SET balance = balance + 500000 WHERE id = 'B';
 COMMIT        -> cả hai thay đổi có hiệu lực, không mất
 (lỗi giữa chừng / ROLLBACK -> không thay đổi nào có hiệu lực)
```

### 1.3 Dùng để làm gì

- **Nhiều thay đổi phải đi cùng nhau**: tạo đơn + dòng đơn + trừ kho; chuyển tiền.
- **Đọc nhất quán** nhiều bảng tại cùng một thời điểm (báo cáo, đối soát).
- **Kiểm tra rồi ghi** an toàn khi kết hợp với khoá (bài Khoá và deadlock).
- **Bảo đảm dữ liệu đã báo "thành công" cho người dùng thì không mất**.

### 1.4 Vì sao dùng transaction (và cái giá)

| Cách làm | Đúng khi có lỗi giữa chừng? | Đúng khi crash? | Chi phí |
|---|---|---|---|
| Mỗi câu một lần ghi độc lập (autocommit) | Không | Từng câu thì có, cả nhóm thì không | Thấp nhất |
| **Transaction** | Có | Có | Giữ khoá và connection lâu hơn; phải chờ ghi WAL lúc commit |
| Tự viết bù trừ trong code | Dễ sai | Rất khó | Cao |

**Khi nào không cần transaction nhiều câu:** một câu lệnh đơn (một `INSERT`, một `UPDATE`) đã là một transaction riêng; và các thao tác **không cần** đi cùng nhau (ghi log truy cập) không nên bị gộp vào transaction lớn, vì transaction dài giữ khoá và connection.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Một câu SQL được thực thi thế nào](database-query-execution-basics) (page, buffer pool).

- **Mục 2**: thuật ngữ (BEGIN, COMMIT, ROLLBACK, autocommit, WAL, checkpoint...).
- **Mục 3**: database thực hiện COMMIT và ROLLBACK thế nào; WAL đảm bảo durability ra sao; phục hồi sau crash.
- **Mục 4**: viết transaction đặt hàng và chuyển tiền của ShopNow bằng SQL và từ Java.
- **Mục 5–6**: các bẫy; transaction dài hay ngắn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được từng chữ ACID bằng ví dụ thật, biết dữ liệu nằm ở đâu lúc commit, và tránh được các lỗi transaction phổ biến.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài và các bài transaction sau.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`BEGIN` / `START TRANSACTION`** | Bắt đầu transaction | `BEGIN;` |
| **`COMMIT`** | Kết thúc, làm mọi thay đổi có hiệu lực và bền vững | `COMMIT;` |
| **`ROLLBACK`** | Huỷ mọi thay đổi từ `BEGIN` | `ROLLBACK;` |
| **Autocommit** | Chế độ mỗi câu lệnh tự là một transaction | Mặc định của `psql` và JDBC |
| **Savepoint** | Điểm đánh dấu để rollback một phần | `SAVEPOINT s1; ROLLBACK TO s1;` |
| **WAL (Write-Ahead Log)** | Nhật ký mọi thay đổi, ghi xuống disk **trước** dữ liệu thật | Thư mục `pg_wal` |
| **Checkpoint** | Thời điểm database ghi các page đã sửa trong RAM xuống file dữ liệu | Chạy định kỳ |
| **Crash recovery** | Khởi động sau crash, phát lại WAL từ checkpoint cuối | Tự động khi PostgreSQL khởi động |
| **Isolation level** | Mức độ các transaction đồng thời thấy thay đổi của nhau | Mặc định PostgreSQL: Read Committed |

**Mô hình tư duy:** trong transaction, thay đổi của bạn tồn tại ở **hai nơi**: page dữ liệu trong RAM (nhanh, có thể mất khi crash) và **WAL trên disk** (bền vững). COMMIT chỉ cần WAL đã nằm an toàn trên disk; file dữ liệu được cập nhật sau.

## 3. Cơ chế hoạt động

Mục này đi theo transaction chuyển tiền của ShopNow Pay từ `BEGIN` tới `COMMIT`, rồi xem chuyện gì xảy ra khi có lỗi và khi database crash.

### 3.1 COMMIT: dữ liệu đi đâu

Chuyển 500.000 đồng từ ví A sang ví B. Sơ đồ dưới đây cho thấy dữ liệu được ghi vào đâu ở từng bước; để ý COMMIT chỉ chờ **WAL** được ghi xuống disk.

```flow
title: Transaction chuyển tiền: từ BEGIN tới COMMIT
actors: WalletService, PostgreSQL, Buffer pool (RAM), WAL (disk)
WalletService -> PostgreSQL: BEGIN | Mở transaction; từ đây mọi thay đổi thuộc một đơn vị.
WalletService -> PostgreSQL: UPDATE ví A: -500.000 | Trừ tiền ví A.
PostgreSQL -> Buffer pool (RAM): sửa page chứa ví A | Thay đổi nằm trong RAM; transaction khác chưa thấy (isolation).
PostgreSQL -> WAL (disk): bản ghi WAL "ví A -500.000" | Bản ghi nhật ký được đưa vào bộ đệm WAL.
WalletService -> PostgreSQL: UPDATE ví B: +500.000 | Cộng tiền ví B; cũng sửa page trong RAM và thêm bản ghi WAL.
WalletService -> PostgreSQL: COMMIT
PostgreSQL -> WAL (disk): ghi và fsync WAL, thêm bản ghi COMMIT | Bước duy nhất phải chờ disk: WAL của transaction được đảm bảo nằm trên disk.
PostgreSQL --> WalletService: COMMIT thành công | Chỉ báo thành công sau khi WAL đã an toàn; page dữ liệu trong RAM được ghi xuống file sau, ở checkpoint.
```

Vì WAL là ghi **tuần tự** vào cuối file, nó nhanh hơn nhiều so với việc ghi các page dữ liệu nằm rải rác. Đó là lý do database dùng WAL thay vì ghi thẳng mọi page xuống disk lúc commit.

Các chi tiết của WAL trong PostgreSQL (rút gọn):

- **Bản ghi WAL** mô tả thay đổi ở mức page: "trong page 1.532 của bảng `wallets`, tại vị trí 7, ghi phiên bản dòng mới với nội dung...". Mỗi bản ghi có một vị trí tăng dần gọi là **LSN** (log sequence number). Mỗi page dữ liệu ghi nhớ LSN của thay đổi cuối cùng áp lên nó, nhờ đó lúc khôi phục database biết bản ghi nào đã có hiệu lực trên page, bản ghi nào cần áp lại.
- **Quy tắc ghi WAL trước:** một page bẩn không bao giờ được ghi xuống file dữ liệu trước khi WAL mô tả thay đổi trên page đó đã nằm trên disk. Nhờ quy tắc này, file dữ liệu có thể chậm hơn WAL bao lâu cũng được.
- **Full-page image:** lần đầu một page bị sửa sau mỗi checkpoint, PostgreSQL ghi **toàn bộ** page 8 KB vào WAL (`full_page_writes = on`). Lý do: nếu mất điện đúng lúc page đang được ghi dở xuống file (page "rách", nửa cũ nửa mới), bản sao nguyên vẹn trong WAL cho phép khôi phục. Đây là một nguồn chính làm WAL phình ngay sau checkpoint.
- **Group commit:** nhiều transaction commit gần như cùng lúc được gộp vào **một** lần fsync. Vì vậy hệ thống chịu được hàng nghìn commit mỗi giây dù mỗi lần fsync tốn từ vài chục micro giây (SSD có tụ bảo vệ) tới vài mili giây.
- **`synchronous_commit = off`** cho phép báo COMMIT thành công trước khi fsync. Nếu database crash, các transaction commit trong khoảng thời gian ngắn cuối cùng (tối đa khoảng ba lần `wal_writer_delay`, mặc định 200 ms) bị mất, nhưng dữ liệu **không hỏng**. Có thể bật riêng cho transaction ít quan trọng (`SET LOCAL synchronous_commit = off` khi ghi log hoạt động) và giữ `on` cho đơn hàng, thanh toán.

MySQL InnoDB dùng cùng ý tưởng với tên khác: **redo log** đóng vai trò WAL, `innodb_flush_log_at_trx_commit = 1` (mặc định) fsync redo log ở mỗi commit. InnoDB còn có **binlog** dùng cho replication; hai log được giữ khớp nhau bằng cơ chế commit hai pha nội bộ, và `sync_binlog = 1` cần bật để binlog cũng bền.

### 3.2 ROLLBACK và lỗi giữa chừng

Khi một câu lệnh trong transaction lỗi (vi phạm ràng buộc, chia cho 0), PostgreSQL đánh dấu cả transaction là **đã hỏng**: mọi câu lệnh tiếp theo bị từ chối với lỗi `current transaction is aborted, commands ignored until end of transaction block`, cho tới khi ứng dụng gửi `ROLLBACK`. Các thay đổi trước đó trong transaction không bao giờ có hiệu lực.

```flow
title: Lỗi giữa chừng: tồn kho không bị trừ khi đơn hàng lỗi
actors: OrderService, PostgreSQL
OrderService -> PostgreSQL: BEGIN
OrderService -> PostgreSQL: UPDATE inventory SET qty = qty - 2 | Trừ kho thành công, nhưng mới chỉ có hiệu lực bên trong transaction.
OrderService -> PostgreSQL: INSERT orders (...) | Câu này vi phạm ràng buộc NOT NULL do bug ở ứng dụng.
PostgreSQL -x OrderService: ERROR 23502 not_null_violation | Transaction bị đánh dấu hỏng; câu lệnh tiếp theo sẽ bị từ chối.
OrderService -> PostgreSQL: ROLLBACK | Ứng dụng (hoặc Spring @Transactional) gửi ROLLBACK khi nhận exception.
PostgreSQL --> OrderService: đã huỷ | Lệnh trừ kho bị huỷ cùng; tồn kho không lệch (atomicity).
```

Đây là cách transaction sửa sự cố đầu tiên ở mục 1.1.

Rollback trong PostgreSQL rất rẻ: database **không** phải đi ngược lại từng thay đổi. Mỗi phiên bản dòng do transaction tạo ra mang mã transaction đó; khi transaction bị huỷ, trạng thái "aborted" được ghi vào bảng trạng thái commit (`pg_xact`), và mọi phiên bản dòng của nó tự động trở thành vô hình với mọi người. Phần rác được VACUUM dọn sau (bài MVCC). InnoDB thì ngược lại: nó sửa dòng tại chỗ và giữ bản cũ trong **undo log**, nên rollback phải áp lại undo log; rollback một transaction đã sửa hàng triệu dòng có thể mất lâu tương đương lúc ghi.

**Savepoint** bên trong là một **subtransaction** có mã riêng. `ROLLBACK TO SAVEPOINT` đánh dấu subtransaction đó là huỷ, giữ nguyên phần trước savepoint và đưa transaction về trạng thái dùng được. Một số framework và driver dùng cơ chế này ngầm: PgJDBC có tuỳ chọn `autosave=conservative` tự đặt savepoint trước mỗi câu lệnh để một câu lỗi không làm hỏng cả transaction. Subtransaction có chi phí: một transaction tạo hơn 64 subtransaction đồng thời còn mở sẽ làm các truy vấn khác phải tra thêm cấu trúc `pg_subtrans`, gây chậm cả hệ thống ở tải cao.

### 3.3 Crash recovery: vì sao đã COMMIT thì không mất

Giả sử máy chủ database mất điện ngay sau khi trả "COMMIT thành công", trước khi page dữ liệu kịp ghi xuống file. Khi khởi động lại:

1. PostgreSQL tìm **checkpoint** gần nhất: tại thời điểm đó, mọi page đã sửa đều đã nằm trong file dữ liệu.
2. Đọc WAL từ checkpoint trở đi, **phát lại** (redo) mọi thay đổi theo đúng thứ tự.
3. Transaction có bản ghi COMMIT trong WAL: thay đổi được khôi phục đầy đủ.
4. Transaction chưa có bản ghi COMMIT: thay đổi coi như chưa từng có hiệu lực (với MVCC của PostgreSQL, các phiên bản dòng do transaction đó tạo ra không bao giờ được nhìn thấy).
5. Database mở cho kết nối.

Vì WAL của mọi transaction đã báo thành công đều nằm trên disk (bước fsync lúc commit), không đơn hàng nào đã báo thành công cho khách bị mất. Đó là câu trả lời cho sự cố thứ ba ở mục 1.1.

**Checkpoint quyết định thời gian khôi phục.** Checkpoint ghi mọi page bẩn xuống file dữ liệu, rồi ghi vào WAL một bản ghi đánh dấu "mọi thay đổi trước vị trí này đã nằm trong file". PostgreSQL tạo checkpoint khi hết `checkpoint_timeout` (mặc định 5 phút) hoặc khi lượng WAL từ checkpoint trước tiến gần `max_wal_size` (mặc định 1 GB), tuỳ điều kiện nào tới trước. Việc ghi page được trải đều trong khoảng `checkpoint_completion_target` (mặc định 0,9) của chu kỳ để không tạo đỉnh I/O.

Đánh đổi: checkpoint thưa (hệ thống ghi nhiều thường tăng `max_wal_size` lên vài chục GB) giảm I/O và giảm full-page image, nhưng sau crash phải phát lại nhiều WAL hơn nên khởi động lại lâu hơn. Log có dòng `checkpoints are occurring too frequently` nghĩa là `max_wal_size` quá nhỏ so với lượng ghi.

WAL cũ hơn checkpoint gần nhất không còn cần cho crash recovery, nhưng vẫn được giữ lại nếu replica hoặc replication slot chưa nhận, hoặc nếu bật lưu trữ WAL (`archive_mode`) để khôi phục về một thời điểm bất kỳ (PITR, bài Replication).

### 3.4 Autocommit

Ở chế độ **autocommit** (mặc định của `psql` và của driver JDBC), mỗi câu lệnh là một transaction riêng: chạy xong là commit. Hai câu `UPDATE` chuyển tiền chạy ở chế độ này là **hai** transaction; crash giữa hai câu thì tiền biến mất (sự cố thứ hai). Muốn nhóm nhiều câu, phải mở transaction tường minh (`BEGIN`, hoặc `setAutoCommit(false)` trong JDBC, hoặc `@Transactional` trong Spring).

Một transaction tường minh có bốn trạng thái nhìn thấy được trong `pg_stat_activity.state`: `active` (đang chạy câu lệnh), `idle in transaction` (đã `BEGIN`, đang chờ ứng dụng gửi câu tiếp theo), `idle in transaction (aborted)` (đã lỗi, chờ `ROLLBACK`), và `idle` khi transaction đã kết thúc. Trạng thái `idle in transaction` kéo dài là dấu hiệu ứng dụng giữ transaction trong lúc làm việc khác (gọi API bên ngoài, chờ người dùng); trong thời gian đó các khoá đã lấy vẫn bị giữ, và nếu transaction còn giữ snapshot hoặc đã được cấp xid thì VACUUM không dọn được dữ liệu cũ (bài MVCC, mục 3.4; với PgJDBC, transaction chỉ đọc ở Read Committed cũng có thể rơi vào trường hợp này).

### 3.5 Mỗi chữ trong ACID do cơ chế nào đảm bảo

| Tính chất | Đảm bảo điều gì | Cơ chế trong PostgreSQL |
|---|---|---|
| **Atomicity** | Tất cả hoặc không gì | Trạng thái commit/abort của transaction trong `pg_xact`; phiên bản dòng của transaction bị huỷ trở nên vô hình |
| **Consistency** | Dữ liệu luôn thoả ràng buộc | `NOT NULL`, `CHECK`, `UNIQUE`, khoá ngoại, trigger; phần còn lại là trách nhiệm của logic ứng dụng |
| **Isolation** | Transaction đồng thời không thấy trạng thái dở dang của nhau | MVCC (snapshot) cho đọc, khoá dòng cho ghi cùng dòng, SSI cho mức Serializable |
| **Durability** | Đã commit thì không mất | WAL được fsync trước khi báo commit; crash recovery phát lại WAL |

Hai điểm hay bị hiểu sai:

1. **Consistency của ACID khác consistency của CAP.** Chữ C trong ACID nói về ràng buộc dữ liệu; chữ C trong định lý CAP nói về việc mọi máy chủ trong hệ phân tán thấy cùng dữ liệu. Database có thể đạt ACID đầy đủ trên primary trong khi replica bất đồng bộ vẫn chậm hơn vài giây.
2. **Isolation có nhiều mức.** Mức mặc định của PostgreSQL (Read Committed) và MySQL (Repeatable Read) **không** chặn mọi hiện tượng đồng thời; chi tiết ở bài Isolation level.

Durability cũng có giới hạn vật lý: nó dựa vào việc disk thật sự giữ dữ liệu sau fsync. Ổ đĩa hoặc bộ điều khiển có bộ nhớ đệm ghi không có pin/tụ bảo vệ có thể báo "đã ghi" khi dữ liệu còn trong cache và làm mất dữ liệu khi mất điện; trên cloud, volume do nhà cung cấp quản lý đã xử lý việc này.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây viết transaction cho ShopNow ở mức SQL và từ Java.

### 4.1 Transaction đặt hàng bằng SQL

Đoạn SQL dưới đây đặt hàng trong một transaction. Để ý câu trừ kho có điều kiện `qty >= 2`: không đủ hàng thì không có dòng nào được cập nhật và ứng dụng sẽ rollback.

```sql
BEGIN;

UPDATE inventory SET qty = qty - 2
WHERE product_id = 101 AND qty >= 2;          -- 0 dòng cập nhật nghĩa là hết hàng

INSERT INTO orders (id, customer_id, status) VALUES (5001, 42, 'NEW');
INSERT INTO order_lines (order_id, product_id, quantity, price_vnd)
VALUES (5001, 101, 2, 199000);

COMMIT;
```

Nếu ứng dụng thấy câu `UPDATE` cập nhật 0 dòng, nó gửi `ROLLBACK` thay vì `COMMIT`. Mọi thay đổi trong transaction (kể cả nếu đã chèn đơn) đều bị huỷ.

### 4.2 Transaction từ Java (JDBC)

Đoạn code dưới đây chuyển tiền giữa hai ví bằng JDBC thuần. Trong Spring, `@Transactional` làm đúng những bước này (bài `@Transactional` từ A–Z).

```java
try (Connection conn = dataSource.getConnection()) {
    conn.setAutoCommit(false);                                   // tắt autocommit: bắt đầu transaction
    try (var debit = conn.prepareStatement(
                 "UPDATE wallets SET balance = balance - ? WHERE id = ? AND balance >= ?");
         var credit = conn.prepareStatement(
                 "UPDATE wallets SET balance = balance + ? WHERE id = ?")) {
        debit.setLong(1, amount); debit.setString(2, fromId); debit.setLong(3, amount);
        if (debit.executeUpdate() != 1) throw new InsufficientBalanceException(fromId);

        credit.setLong(1, amount); credit.setString(2, toId);
        credit.executeUpdate();

        conn.commit();                                           // cả hai có hiệu lực
    } catch (Exception e) {
        conn.rollback();                                         // không thay đổi nào có hiệu lực
        throw e;
    }
}
```

### 4.3 Savepoint: rollback một phần

Khi một bước phụ được phép thất bại (ví dụ áp voucher), savepoint cho phép huỷ riêng bước đó mà giữ phần còn lại:

```sql
BEGIN;
INSERT INTO orders (id, customer_id, status) VALUES (5002, 42, 'NEW');
SAVEPOINT apply_voucher;
UPDATE vouchers SET used = used + 1 WHERE code = 'SALE10' AND used < max_uses;
-- voucher hết lượt: ứng dụng huỷ riêng bước này
ROLLBACK TO SAVEPOINT apply_voucher;
COMMIT;                                                         -- đơn vẫn được tạo, không voucher
```

### 4.4 Cùng transaction trong Spring và kiểm chứng rollback

Trong Spring Boot, đoạn JDBC ở mục 4.2 thu gọn thành một method có `@Transactional`. Spring mở transaction trước khi vào method, commit khi method trả về bình thường, và rollback khi method ném `RuntimeException` hoặc `Error` (exception checked **không** gây rollback, trừ khi khai báo `rollbackFor`).

```java
@Service
public class WalletService {

    private final JdbcTemplate jdbc;

    public WalletService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void transfer(String fromId, String toId, long amount) {
        int debited = jdbc.update(
            "UPDATE wallets SET balance = balance - ? WHERE id = ? AND balance >= ?",
            amount, fromId, amount);
        if (debited != 1) {
            throw new InsufficientBalanceException(fromId);        // RuntimeException: rollback
        }
        int credited = jdbc.update("UPDATE wallets SET balance = balance + ? WHERE id = ?", amount, toId);
        if (credited != 1) {
            throw new WalletNotFoundException(toId);               // ví đích sai: huỷ cả lệnh trừ tiền
        }
    }
}
```

Các quyết định trong code:

1. **Điều kiện `balance >= ?` nằm trong câu `UPDATE`**, không đọc số dư ra rồi so sánh trong Java. Câu `UPDATE` khoá dòng và kiểm tra điều kiện trên giá trị mới nhất, nên hai lần chuyển tiền đồng thời từ cùng một ví không làm số dư âm (bài Khoá trong database).
2. **`InsufficientBalanceException` kế thừa `RuntimeException`** để Spring rollback mặc định. Nếu nó là exception checked, phải viết `@Transactional(rollbackFor = InsufficientBalanceException.class)`.
3. **Method phải được gọi qua bean Spring** (từ một bean khác). Gọi `this.transfer(...)` từ bên trong cùng class bỏ qua proxy, nên không có transaction nào cả (bài `@Transactional` từ A–Z).

Test tích hợp khẳng định tính nguyên tử: ví đích không tồn tại khiến câu cộng tiền cập nhật 0 dòng, service ném exception, và số dư ví nguồn phải giữ nguyên dù lệnh trừ tiền đã chạy thành công trước đó.

```java
@SpringBootTest
@Testcontainers
class WalletServiceTest {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17");

    @Autowired WalletService wallets;
    @Autowired JdbcTemplate jdbc;

    @Test
    void failedTransferLeavesBothBalancesUnchanged() {
        jdbc.update("INSERT INTO wallets (id, balance) VALUES ('A', 1000000)");

        assertThatThrownBy(() -> wallets.transfer("A", "KHONG_TON_TAI", 500_000))
            .isInstanceOf(WalletNotFoundException.class);

        Long balance = jdbc.queryForObject("SELECT balance FROM wallets WHERE id = 'A'", Long.class);
        assertThat(balance).isEqualTo(1_000_000L);              // lệnh trừ tiền đã bị rollback
    }
}
```

Bỏ dòng kiểm tra `credited != 1` khỏi service thì test này hỏng: tiền bị trừ ở ví nguồn mà không cộng vào đâu, đúng loại lỗi mà test rollback giúp phát hiện. Test **không** được đánh dấu `@Transactional`: nếu có, toàn bộ test chạy trong một transaction của test và luôn rollback ở cuối, che mất hành vi thật của service.

### 4.5 Phát hiện transaction bị giữ mở quá lâu

Transaction kéo dài là nguồn gốc của khoá bị giữ lâu và bảng phình (mục 3.4). Câu truy vấn dưới đây liệt kê các transaction mở lâu hơn 30 giây:

```sql
SELECT pid, usename, application_name, state,
       now() - xact_start  AS tx_age,
       now() - state_change AS in_state_for,
       left(query, 80)      AS last_query
FROM pg_stat_activity
WHERE xact_start IS NOT NULL
  AND now() - xact_start > interval '30 seconds'
ORDER BY tx_age DESC;
```

Khi thấy một kết nối của `shopnow-api` ở trạng thái `idle in transaction` 10 phút, cột `last_query` cho biết câu cuối cùng nó chạy, đủ để tìm ra đoạn code giữ transaction. Đặt giới hạn để database tự cắt các phiên như vậy:

```sql
ALTER ROLE shopnow_api SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE shopnow_api SET statement_timeout = '30s';
```

Ứng dụng nhận lỗi khi connection bị cắt và transaction bị rollback, nên giới hạn này chỉ nên đặt khi đã biết transaction hợp lệ dài nhất của dịch vụ mất bao lâu; job báo cáo hoặc migration dùng role khác với giới hạn riêng.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm mất tính nguyên tử hoặc gây sự cố hiệu năng.

### 5.1 Quên tắt autocommit

- **Triệu chứng:** dữ liệu ở trạng thái nửa vời sau lỗi (kho bị trừ, không có đơn).
- **Nguyên nhân:** mỗi câu lệnh tự commit; không có transaction bao quanh nhóm.
- **Cách phát hiện:** log database cho thấy mỗi câu lệnh có `COMMIT` riêng; truy vấn đối soát thấy lệch.
- **Cách sửa:** mở transaction tường minh cho nhóm thao tác phải đi cùng nhau.

### 5.2 Bắt exception rồi vẫn commit

- **Triệu chứng:** lỗi `current transaction is aborted` ở câu tiếp theo, hoặc dữ liệu thiếu một phần.
- **Nguyên nhân:** code bắt lỗi của một câu lệnh rồi chạy tiếp trong cùng transaction.
- **Cách sửa:** khi có lỗi thì rollback cả transaction, hoặc dùng savepoint cho bước được phép thất bại.

### 5.3 Transaction mở quá lâu

- **Triệu chứng:** hết connection, khoá chờ lâu, bảng phình to (bài MVCC).
- **Nguyên nhân:** gọi HTTP, chờ người dùng, xử lý file **bên trong** transaction.
- **Cách phát hiện:** `pg_stat_activity` có session `idle in transaction` với thời gian dài.
- **Cách sửa:** chỉ đặt thao tác database trong transaction; đặt `idle_in_transaction_session_timeout` làm lưới an toàn.

:::pitfall Tắt synchronous_commit để "tăng tốc"
`synchronous_commit = off` khiến PostgreSQL báo COMMIT thành công **trước** khi WAL được ghi xuống disk. Throughput ghi tăng, nhưng crash có thể làm mất các transaction vừa báo thành công trong khoảng vài trăm mili giây gần nhất (dữ liệu không bị hỏng, chỉ mất). Chỉ dùng cho dữ liệu chấp nhận mất, và có thể đặt riêng cho từng transaction thay vì cả database.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Transaction ngắn hay dài:**

| | Transaction ngắn | Transaction dài |
|---|---|---|
| Giữ khoá và connection | Ít | Nhiều, dễ chặn người khác |
| Ảnh hưởng tới VACUUM (PostgreSQL) | Ít | Giữ phiên bản dòng cũ, bảng phình |
| Khả năng xung đột, deadlock | Thấp | Cao |
| Khi nào | Mặc định | Chỉ khi thật sự cần đọc/ghi nhất quán nhiều bước, và không chứa I/O bên ngoài |

**Isolation level mặc định:**

| Database | Mặc định | Ghi chú |
|---|---|---|
| PostgreSQL | Read Committed | Mỗi câu lệnh thấy dữ liệu đã commit tại lúc câu đó bắt đầu |
| MySQL (InnoDB) | Repeatable Read | Cả transaction đọc trên một snapshot |
| Oracle, SQL Server | Read Committed | |

Chi tiết các mức và anomaly nằm ở bài Isolation level (nấc nâng cao).

## 7. Góc phỏng vấn

Câu ACID là câu kinh điển; câu trả lời tốt dùng ví dụ và nói được database làm gì để giữ từng lời hứa.

:::interview "ACID nghĩa là gì? Database làm gì để đảm bảo từng tính chất?"
Atomicity: tất cả hoặc không gì cả (rollback huỷ mọi thay đổi; crash thì transaction chưa commit bị bỏ). Consistency: ràng buộc luôn được giữ. Isolation: transaction đồng thời không thấy trạng thái dở dang, mức độ theo isolation level (PostgreSQL mặc định Read Committed, MySQL Repeatable Read). Durability: commit xong thì không mất nhờ WAL được fsync xuống disk trước khi báo thành công, crash thì phát lại WAL. Minh hoạ bằng chuyển tiền. Bị trừ điểm: định nghĩa Consistency là "dữ liệu giống nhau giữa các replica" (đó là khái niệm khác, trong CAP).
:::

:::interview "COMMIT hoạt động thế nào? Vì sao dữ liệu đã commit không mất khi crash?"
Thay đổi sửa page trong buffer pool và sinh bản ghi WAL; COMMIT ghi bản ghi commit và fsync WAL xuống disk rồi mới báo thành công; page dữ liệu ghi xuống file sau ở checkpoint. Crash thì khởi động lại phát lại WAL từ checkpoint cuối. Điểm cộng: WAL ghi tuần tự nên rẻ hơn ghi page rải rác; nhắc `synchronous_commit` và trade-off của nó.
:::

## Key takeaways

- Transaction gom nhiều thao tác thành một đơn vị: COMMIT tất cả hoặc ROLLBACK tất cả.
- ACID: nguyên tử, giữ ràng buộc, cô lập theo isolation level, bền vững sau khi commit.
- COMMIT chỉ chờ WAL được ghi xuống disk; page dữ liệu được ghi sau, crash thì phát lại WAL.
- Autocommit làm mỗi câu một transaction; nhóm thao tác phải đi cùng nhau cần transaction tường minh.
- Giữ transaction ngắn, không đặt gọi HTTP hay chờ người dùng bên trong.
