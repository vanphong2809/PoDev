---
id: art-database-transactions-acid
slug: database-transactions-acid
title: "Transaction và ACID: COMMIT, ROLLBACK, autocommit và WAL"
summary: "Giải phẫu 4 chữ A-C-I-D theo đúng cơ chế kỹ thuật, kiến trúc WAL + Buffer Pool + Checkpoint giúp COMMIT vừa nhanh vừa bền khi crash, vòng đời BEGIN/ROLLBACK/SAVEPOINT và bẫy autocommit trong Java/Spring."
topic: database
subtopic: "Transaction"
level: basic
readTimeMin: 34
tags: [transaction, acid, commit, rollback, autocommit, wal, durability]
updatedAt: 2026-12-19
relatedQuestions: [q-database-13, q-database-14, q-database-02]
relatedArticles: [database-query-execution-basics, database-locking, database-isolation-levels, database-connections-and-pooling, database-upsert-batch-writes, database-backup-restore, database-jdbc-basics]
---

Đặt một đơn hàng trên hệ thống thương mại điện tử luôn cần ít nhất ba câu SQL đi cùng nhau: trừ tồn kho, tạo đơn hàng và ghi nhận thanh toán. Nếu câu thứ nhất chạy xong còn câu thứ hai văng lỗi hoặc máy chủ database đột ngột mất điện, dữ liệu không được phép rơi vào trạng thái "nửa vời": kho đã trừ sạch mà đơn hàng không hề tồn tại. **Transaction** là cơ chế gom cả nhóm thao tác thành một đơn vị sống chết cùng nhau, còn **ACID** và **WAL (Write-Ahead Log)** là toàn bộ bộ máy hậu trường giúp lời hứa đó đứng vững ngay cả khi máy chủ sập nguồn.

*(Đã vững khái niệm ACID và vòng đời `BEGIN/COMMIT`? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng tới Mục 2 để xem kiến trúc WAL/Checkpoint và Mục 4–5 cho cách viết & test trên Spring Boot 3.)*

## 1. Tổng quan: bài toán và bản chất của Transaction & ACID

Mục này giải thích vì sao chạy từng câu SQL rời rạc sẽ làm hỏng dữ liệu thật trên production, và mổ xẻ bốn chữ **A-C-I-D** theo đúng cơ chế bên trong database thay vì định nghĩa chung chung.

### 1.1 Vấn đề thực tế khi không có Transaction

Trong giai đoạn đầu của **ShopNow**, một số luồng đặt hàng và ví điện tử chạy từng câu SQL độc lập (không bọc transaction) và lập tức gây ra ba sự cố điển hình:

- **Kho lệch không rõ nguyên nhân:** Câu `UPDATE inventory` trừ 2 sản phẩm thành công, ngay sau đó câu `INSERT INTO orders` bị lỗi vi phạm ràng buộc `NOT NULL` do thiếu trường từ client. Kho đã mất hàng nhưng không có đơn; cuối tháng đối soát lệch **312 sản phẩm** (số liệu minh hoạ).
- **Tiền biến mất khi chuyển ví:** Hệ thống chạy `UPDATE wallets` trừ 500.000 đồng từ ví A xong thì database bị khởi động lại đột ngột, câu cộng 500.000 đồng vào ví B chưa kịp chạy. Tổng tiền trong hệ thống hụt mất 500.000 đồng.
- **Nỗi lo sau sự cố mất điện:** Máy chủ database sập nguồn lúc cao điểm. Đội vận hành không dám chắc những đơn hàng vừa trả HTTP 200 "Thanh toán thành công" vài giây trước lúc sập có còn nguyên trên ổ đĩa hay đã bay màu cùng RAM.

### 1.2 Transaction là gì và giải phẫu 4 chữ A-C-I-D

**Transaction** là một chuỗi một hoặc nhiều thao tác database được gom lại thành **một đơn vị làm việc không thể tách rời**: hoặc tất cả cùng có hiệu lực vĩnh viễn khi gọi **`COMMIT`**, hoặc không thao tác nào từng xảy ra khi gọi **`ROLLBACK`** (hay khi có lỗi/crash giữa chừng).

```text
  BEGIN;
    UPDATE wallets SET balance = balance - 500000 WHERE id = 'A';
    UPDATE wallets SET balance = balance + 500000 WHERE id = 'B';
  COMMIT;    --> cả 2 câu cùng có hiệu lực và bền vững trên đĩa
  (lỗi / ROLLBACK / crash trước COMMIT --> cả 2 câu đều bị huỷ)
```

Bốn chữ **ACID** không phải khẩu hiệu lý thuyết mà tương ứng với bốn cơ chế kỹ thuật cụ thể bên trong hệ quản trị CSDL (ở đây lấy **PostgreSQL 16+** làm trục chính, đối chiếu với **MySQL 8 InnoDB**):

| Tính chất | Lời hứa với ứng dụng | Cơ chế kỹ thuật thực thi (PostgreSQL) |
|---|---|---|
| **A — Atomicity** *(Nguyên tử)* | Hoặc toàn bộ thay đổi có hiệu lực, hoặc không thay đổi nào tồn tại | Mỗi transaction mang mã **`xid`** (Transaction ID); trạng thái `committed`/`aborted` ghi trong `pg_xact`. Nếu rollback hoặc crash trước commit, mọi phiên bản dòng mang `xid` đó tự động vô hình *(InnoDB sửa tại chỗ và hoàn tác bằng Undo Log)*. |
| **C — Consistency** *(Nhất quán)* | Database chuyển từ trạng thái hợp lệ này sang trạng thái hợp lệ khác | DB cưỡng chế ràng buộc (`PRIMARY KEY`, `FOREIGN KEY`, `UNIQUE`, `NOT NULL`, `CHECK`, trigger) trên mọi thao tác; phần quy tắc nghiệp vụ liên bảng (như tổng tiền ví A + ví B không đổi) do logic ứng dụng đảm bảo. |
| **I — Isolation** *(Cô lập)* | Các transaction chạy đồng thời không thấy trạng thái dở dang của nhau | Đọc qua ảnh chụp **MVCC snapshot**, ghi cùng dòng điều phối bằng **row lock**, mức cao nhất dùng **SSI**. Mức mặc định: **PostgreSQL là Read Committed**, **MySQL InnoDB là Repeatable Read** *(khác ngữ nghĩa!)*. |
| **D — Durability** *(Bền vững)* | Đã báo `COMMIT` thành công thì không mất dữ liệu kể cả khi sập điện ngay sau đó | Mọi thay đổi được ghi tuần tự và **`fsync`** xuống file nhật ký **WAL** (InnoDB gọi là **redo log**) trước khi trả kết quả `COMMIT`; khởi động sau crash sẽ phát lại WAL. |

Hai hiểu lầm rất hay gặp khi đi làm lẫn khi phỏng vấn:

1. **Chữ C của ACID hoàn toàn khác chữ C của định lý CAP:** Consistency trong ACID nói về **tính hợp lệ theo ràng buộc dữ liệu** (số dư không âm, đơn hàng phải trỏ tới khách hàng tồn tại). Consistency trong CAP nói về việc **mọi node trong cụm phân tán nhìn thấy cùng dữ liệu** tại một thời điểm. Một database Primary có thể đạt chuẩn ACID 100% trong khi Read Replica bất đồng bộ phía sau vẫn trễ vài trăm mili giây.
2. **Mở Transaction không đồng nghĩa "hết race condition":** Chữ I phụ thuộc hoàn toàn vào **isolation level**. Ở mức Read Committed mặc định của PostgreSQL, hai request cùng đọc số dư bằng `SELECT` rồi tính trong Java rồi `UPDATE` vẫn ghi đè lên nhau (**lost update** — xem chi tiết ở bài [Isolation level và anomaly](database-isolation-levels)).

## 2. Kiến trúc WAL, Buffer Pool và Checkpoint: vì sao COMMIT nhanh mà vẫn bền

Mục này giải phẫu chủ thể quan trọng nhất tạo nên chữ **D (Durability)**: dữ liệu khi bạn chạy `UPDATE` và `COMMIT` thực chất nằm ở đâu giữa RAM và ổ đĩa, vì sao database không ghi thẳng xuống file bảng lúc commit, và nó hồi sinh dữ liệu sau sự cố mất điện thế nào.

### 2.1 Kiến trúc vật lý: Buffer Pool (RAM) + WAL (ghi tuần tự) + Data Files

Như đã thấy ở bài [Một câu SQL được thực thi thế nào](database-query-execution-basics), bảng dữ liệu trên đĩa (gọi là **heap**) gồm hàng trăm nghìn **page** kích thước cố định **8 KB** (PostgreSQL) nằm rải rác trên ổ đĩa. Khi một transaction sửa 1 dòng ví A ở Page 120 và 1 dòng ví B ở Page 8.450, nếu `COMMIT` phải nhảy đi ghi trực tiếp hai page rải rác đó xuống file bảng thì ổ đĩa sẽ nghẽn cổ chai vì **random I/O** (ghi ngẫu nhiên).

Database giải quyết bằng kiến trúc **WAL (Write-Ahead Log — nhật ký ghi trước)**: mọi thay đổi được sửa trực tiếp trên bản sao page trong RAM (**Buffer Pool**), đồng thời mô tả thay đổi đó dưới dạng một dòng nhật ký ngắn nối tiếp vào cuối file **WAL** (`pg_wal`) theo kiểu **sequential I/O** (ghi tuần tự — nhanh gấp nhiều lần ghi ngẫu nhiên):

```text
  [ RAM: Shared Buffers (Buffer Pool) ]    [ RAM: WAL Buffers ]
  +-----------------------------------+    +------------------------+
  | Page 120 (BẨN, LSN=0/1A040)       |    | LSN 0/1A040: P120 A-500|
  |   id='A', balance=500.000         |    | LSN 0/1A070: P8450B+500|
  | Page 8450 (BẨN, LSN=0/1A070)      |    | LSN 0/1A098: COMMIT T9 |
  |   id='B', balance=700.000         |    +-----------+------------+
  +-----------------+-----------------+                |
                    | Flush sau (Checkpoint            | fsync NGAY
                    | / Background Writer)             | lúc COMMIT
                    v                                  v
  [ DISK: Data Files (rải rác) ]         [ DISK: pg_wal (tuần tự) ]
  +-----------------------------------+    +------------------------+
  | Page 120  (LSN=0/19F00 - bản cũ)  |    | ...|CKPT|1A040|1A070|  |
  | Page 8450 (LSN=0/19E10 - bản cũ)  |    | 1A098(COMMIT)|...      |
  +-----------------------------------+    +------------------------+
```

Nhìn vào sơ đồ trên, năm quy tắc cốt lõi giúp cơ chế WAL vận hành an toàn và đạt hàng nghìn giao dịch/giây:

- **LSN (Log Sequence Number):** Mỗi bản ghi WAL mang một địa chỉ byte tăng dần đơn điệu (ví dụ `0/1A040`). Mỗi page 8 KB trong data file cũng lưu **LSN của thay đổi cuối cùng** đã áp lên nó. Nhờ so sánh LSN, khi crash recovery, database biết chính xác bản ghi WAL nào đã có trên đĩa (bỏ qua) và bản ghi nào chưa có (áp lại).
- **Quy tắc Write-Ahead bất di bất dịch:** Một **page bẩn** (*dirty page* — page đã sửa trong RAM nhưng chưa ghi xuống data file) **không bao giờ** được ghi xuống data file trước khi bản ghi WAL tương ứng đã được `fsync` xuống đĩa. Nhờ vậy, data file có thể đi chậm hơn WAL mà không lo mất dữ liệu.
- **Full-Page Image (`full_page_writes = on`):** Hệ điều hành ghi đĩa theo khối 4 KB còn page PostgreSQL là 8 KB. Nếu sập điện đúng lúc ghi nửa page (gọi là **torn page** — nửa cũ nửa mới), bản ghi delta trong WAL không đủ để cứu. Vì vậy lần đầu một page bị sửa sau mỗi checkpoint, PostgreSQL chép **nguyên vẹn cả 8 KB page** vào WAL.
- **Group Commit:** Nếu 20 transaction cùng gọi `COMMIT` trong cùng một khoảng mili giây, PostgreSQL gộp cả 20 bản ghi commit đó vào **một lần `fsync` duy nhất** xuống ổ đĩa, giúp hệ thống đạt hàng nghìn TPS dù mỗi lần `fsync` tốn hàng trăm micro giây tới vài mili giây.
- **`synchronous_commit = off` (đánh đổi có kiểm soát):** Cho phép báo `COMMIT` thành công về ứng dụng trước khi WAL kịp `fsync`. Nếu DB crash, các transaction commit trong khoảng tối đa `3 × wal_writer_delay` (mặc định `wal_writer_delay = 200 ms`, tức tối đa ~600 ms cuối) có thể bị mất, nhưng **dữ liệu không bao giờ bị hỏng hay nửa vời**. Bạn có thể bật riêng cho transaction ghi log không quan trọng bằng `SET LOCAL synchronous_commit = off;` và giữ nguyên `on` cho đơn hàng/thanh toán.

*So sánh nhanh với MySQL 8 InnoDB:* InnoDB dùng đúng nguyên lý này nhưng gọi WAL là **redo log**, điều khiển bằng `innodb_flush_log_at_trx_commit = 1` (mặc định: `fsync` ở mỗi commit). Điểm khác là InnoDB có thêm **binlog** phục vụ replication và PITR; MySQL giữ redo log và binlog đồng bộ bằng cơ chế **two-phase commit nội bộ** (và nên đặt `sync_binlog = 1` trên production để không lệch replication khi crash).

### 2.2 Luồng COMMIT, Checkpoint và Crash Recovery từng bước

Theo dõi luồng chuyển 500.000 đồng từ ví A sang ví B qua sơ đồ tương tác dưới đây — chú ý đúng điểm duy nhất phải đợi ổ đĩa là lúc ghi và `fsync` WAL:

```flow
title: Luồng COMMIT chuyển tiền qua Buffer Pool và WAL
actors: WalletService, PostgreSQL, Buffer Pool (RAM), WAL (pg_wal)
WalletService -> PostgreSQL: BEGIN | Mở transaction T9; chưa cấp xid cho tới khi có lệnh ghi.
WalletService -> PostgreSQL: UPDATE ví A: balance - 500.000 | Cấp xid T9, khoá dòng ví A.
PostgreSQL -> Buffer Pool (RAM): Sửa Page 120 (LSN 0/1A040) | Đánh dấu Page 120 là page bẩn trong RAM.
PostgreSQL -> WAL (pg_wal): Đưa bản ghi WAL "P120: A - 500k" vào WAL buffer
WalletService -> PostgreSQL: UPDATE ví B: balance + 500.000 | Sửa Page 8450 trong RAM và thêm bản ghi WAL.
WalletService -> PostgreSQL: COMMIT
PostgreSQL -> WAL (pg_wal): Ghi bản ghi COMMIT T9 và gọi fsync() xuống đĩa | Bước duy nhất phải chờ I/O đĩa (tuần tự, có Group Commit).
WAL (pg_wal) --> PostgreSQL: fsync hoàn tất | Dữ liệu T9 đã an toàn 100% trước mất điện.
PostgreSQL --> WalletService: COMMIT thành công | Page 120 & 8450 sẽ được đẩy xuống data file sau ở Checkpoint.
```

Chuyện gì xảy ra nếu máy chủ database **mất điện ngay 1 mili giây sau khi `WalletService` nhận "COMMIT thành công"**, khi Page 120 và Page 8450 vẫn chưa hề được ghi xuống data file? Khi điện có lại và PostgreSQL khởi động, quá trình **Crash Recovery** chạy tự động theo 4 bước:

1. **Tìm điểm Checkpoint gần nhất:** **Checkpoint** là thời điểm định kỳ PostgreSQL đẩy toàn bộ page bẩn trong Buffer Pool xuống data file rồi ghi một mốc `CHECKPOINT` vào WAL. Mọi thay đổi trước mốc này chắc chắn đã nằm yên trong data file.
2. **Phát lại (Redo) WAL theo đúng thứ tự LSN:** PostgreSQL đọc tuần tự `pg_wal` từ mốc checkpoint cuối cho tới bản ghi cuối cùng trên đĩa. Với từng bản ghi, nếu LSN của bản ghi lớn hơn LSN đang nằm trên page dữ liệu, nó áp lại thay đổi vào page.
3. **Phân biệt giao dịch đã commit và chưa commit:** Các transaction có bản ghi `COMMIT` trong WAL (như `T9` chuyển 500.000đ) được khôi phục nguyên vẹn 100%. Những transaction đang chạy dở lúc mất điện (không có bản ghi `COMMIT`) vẫn bị đánh dấu chưa commit — với MVCC của PostgreSQL, phiên bản dòng của chúng hoàn toàn vô hình nên coi như chưa từng tồn tại.
4. **Mở cổng nhận kết nối:** Database sẵn sàng phục vụ trở lại mà không mất bất kỳ đơn hàng nào đã báo thành công.

**Vai trò và đánh đổi của Checkpoint:** PostgreSQL chạy checkpoint khi chạm `checkpoint_timeout` (mặc định **5 phút**) hoặc khi lượng WAL sinh ra tiến gần `max_wal_size` (mặc định **1 GB**), tuỳ điều kiện nào tới trước. Để tránh làm nghẽn ổ đĩa đột ngột, quá trình ghi page bẩn được dàn trải đều trong tỷ lệ `checkpoint_completion_target` (mặc định **0,9** từ PostgreSQL 14+, tức 90% chu kỳ).
- Nếu checkpoint **quá dày** (log báo `checkpoints are occurring too frequently`): tốn I/O ghi lại nhiều lần cùng một page nóng và sinh rất nhiều full-page image làm phình WAL. Hệ thống ghi nhiều thường tăng `max_wal_size` lên 8–32 GB.
- Nếu checkpoint **quá thưa**: I/O lúc chạy êm hơn, nhưng nếu crash, database phải phát lại hàng chục GB WAL nên thời gian khởi động lại lâu hơn.

*(Mở rộng: chính dòng WAL này cũng là nguồn dữ liệu được truyền sang Read Replica trong [Replication](database-replication) và được lưu trữ qua `archive_mode` để khôi phục về từng giây cụ thể — Point-in-Time Recovery trong [Backup và Restore](database-backup-restore)).*

*(Lưu ý giới hạn vật lý của Durability: `fsync` chỉ bền vững khi ổ đĩa thật sự ghi xuống bộ nhớ không bay hơi. Ổ cứng hoặc RAID controller có bộ nhớ đệm ghi không trang bị tụ/pin bảo vệ — write-back cache — có thể nói dối hệ điều hành là "đã ghi" trong khi dữ liệu vẫn nằm trên cache dễ bay hơi. Trên các cloud disk được quản lý như AWS EBS/RDS, tầng hạ tầng đã bảo đảm yêu cầu này.)*

## 3. Vòng đời Transaction: `BEGIN`, `ROLLBACK`, `SAVEPOINT` và bẫy `autocommit`

Hiểu phần ổ đĩa rồi, giờ ta đi lên tầng kết nối giữa ứng dụng Java và PostgreSQL: làm sao một transaction được mở ra, chuyện gì xảy ra khi một câu SQL văng lỗi giữa đường, và vì sao giữ transaction mở quá lâu lại nguy hiểm.

### 3.1 Autocommit và 4 trạng thái của kết nối

Theo mặc định của cả công cụ `psql` lẫn chuẩn **JDBC** (`Connection.getAutoCommit() == true`), database chạy ở chế độ **autocommit**: **mỗi câu SQL riêng lẻ tự động được bọc trong một transaction riêng và `COMMIT` ngay khi chạy xong**.

Đó là nguồn gốc trực tiếp của sự cố mất tiền ở Mục 1.1: khi quên tắt autocommit (hoặc không bọc `@Transactional`), câu `UPDATE` trừ ví A chạy xong là commit ngay lập tức; nếu app crash trước khi gửi câu cộng ví B, không ai có thể hoàn tác câu thứ nhất nữa. Muốn gom nhiều câu thành một đơn vị, ứng dụng bắt buộc mở transaction tường minh (`BEGIN` trong SQL, `conn.setAutoCommit(false)` trong JDBC, hoặc `@Transactional` trong Spring).

Khi một kết nối đang làm việc với transaction tường minh, bạn có thể nhìn thấy 4 trạng thái trong cột `pg_stat_activity.state`:

- **`active`**: Đang thực thi một câu SQL.
- **`idle in transaction`**: Đã `BEGIN`, vừa chạy xong một câu và đang ngồi chờ ứng dụng gửi câu tiếp theo (hoặc chờ `COMMIT`).
- **`idle in transaction (aborted)`**: Một câu lệnh trong transaction đã lỗi, transaction đang ở trạng thái hỏng và chờ ứng dụng gửi `ROLLBACK`.
- **`idle`**: Transaction đã kết thúc, connection đang rảnh trong pool.

Trạng thái `idle in transaction` kéo dài là tín hiệu đỏ trên production: ứng dụng đang giữ kết nối HikariCP, giữ chặt mọi row lock đã lấy, và nếu transaction đã có `xid` hoặc còn giữ snapshot (kể cả transaction chỉ đọc chạy qua PgJDBC extended protocol) thì nó sẽ chặn tiến trình `VACUUM` dọn rác, làm bảng phình to dần (chi tiết ở bài [MVCC trong PostgreSQL](database-mvcc)).

### 3.2 Lỗi giữa chừng, ROLLBACK tức thì và SAVEPOINT

Trong PostgreSQL, **bất kỳ lỗi SQL nào xảy ra bên trong transaction đều lập tức đánh dấu toàn bộ transaction là hỏng (`aborted`)**. Nếu ứng dụng cố tình `try-catch` nuốt lỗi rồi gửi tiếp câu SQL khác trên cùng connection đó, PostgreSQL sẽ từ chối thẳng với mã lỗi `25P02`: `current transaction is aborted, commands ignored until end of transaction block` cho tới khi bạn gửi `ROLLBACK`.

Sơ đồ dưới đây minh hoạ cách transaction cứu sự cố lệch tồn kho ở Mục 1.1:

```flow
title: Lỗi giữa chừng: tồn kho tự huỷ nhờ Atomicity
actors: OrderService, PostgreSQL
OrderService -> PostgreSQL: BEGIN
OrderService -> PostgreSQL: UPDATE inventory SET qty = qty - 2 WHERE product_id = 101 | Trừ kho tạm thời trong phạm vi transaction.
OrderService -> PostgreSQL: INSERT INTO orders (id, customer_id, status) VALUES (...) | Lỗi bug ở app truyền thiếu cột NOT NULL.
PostgreSQL -x OrderService: ERROR 23502 not_null_violation | PostgreSQL đánh dấu cả transaction ở trạng thái aborted.
OrderService -> PostgreSQL: ROLLBACK | Spring @Transactional tự gửi ROLLBACK khi nhận RuntimeException.
PostgreSQL --> OrderService: ROLLBACK xong | Mọi thay đổi của câu UPDATE trước đó trở nên vô hình; tồn kho giữ nguyên.
```

**Vì sao `ROLLBACK` trên PostgreSQL rẻ gần như tức thì, còn MySQL InnoDB thì chậm?**
- **PostgreSQL:** Không ghi đè dòng cũ mà tạo phiên bản mới mang mã `xid`. Khi `ROLLBACK`, PostgreSQL chỉ ghi một bit trạng thái "aborted" cho `xid` đó vào `pg_xact` — tốn vài micro giây bất kể bạn vừa sửa 1 dòng hay 1 triệu dòng! Các phiên bản rác sẽ được `VACUUM` dọn ngầm sau.
- **MySQL InnoDB:** Sửa dữ liệu tại chỗ trên page và chép bản cũ sang **Undo Log**. Do đó khi `ROLLBACK` một transaction lỡ sửa 2 triệu dòng, InnoDB phải đọc ngược Undo Log để chép trả lại từng dòng — có thể tốn thời gian tương đương lúc chạy `UPDATE`.

**Rollback một phần với `SAVEPOINT`:** Đôi khi trong cùng một transaction có một bước phụ **được phép thất bại** mà không làm hỏng cả giao dịch (ví dụ áp mã voucher khuyến mãi: nếu voucher hết lượt thì bỏ voucher nhưng vẫn tạo đơn hàng). Bạn đặt một điểm đánh dấu bằng `SAVEPOINT sp_name;`, và nếu bước phụ lỗi thì gọi `ROLLBACK TO SAVEPOINT sp_name;` để đưa transaction thoát khỏi trạng thái hỏng mà giữ nguyên phần công việc trước savepoint.

*Chi tiết nội bộ cần biết:* Mỗi `SAVEPOINT` thực chất tạo ra một **subtransaction** có mã riêng. Một số driver như PgJDBC hỗ trợ tham số `autosave=conservative` để tự đặt savepoint ngầm trước mỗi câu SQL. Tuy nhiên đừng lạm dụng: trong PostgreSQL, mỗi backend chỉ cache tối đa **64 subtransaction** đang mở trong bộ nhớ cục bộ; vượt ngưỡng 64 (ví dụ đặt savepoint trong vòng lặp `for` chạy 500 lần), mọi transaction đồng thời khác trên toàn hệ thống phải đọc cấu trúc `pg_subtrans` trên đĩa/SLRU gây sụt hiệu năng diện rộng.

## 4. Triển khai thực tế và kiểm thử với JDBC, Spring Boot 3 & Testcontainers

Mục này đưa lý thuyết vào code thật cho **ShopNow**: viết transaction SQL có `SAVEPOINT`, so sánh JDBC thuần với Spring `@Transactional`, viết bài test tự động bằng Testcontainers và câu SQL bắt các transaction mở quá lâu trên production.

### 4.1 Transaction đặt hàng và SAVEPOINT trong SQL

Đoạn SQL đặt hàng dưới đây kiểm tra đủ tồn kho ngay trong mệnh đề `WHERE qty >= 2`. Nếu câu `UPDATE` trả về 0 dòng cập nhật, ứng dụng biết ngay hết hàng và gửi `ROLLBACK` thay vì tạo đơn rỗng:

```sql
BEGIN;

-- Vừa khoá dòng, vừa kiểm tra tồn kho trên dữ liệu mới nhất
UPDATE inventory
SET qty = qty - 2
WHERE product_id = 101 AND qty >= 2;

INSERT INTO orders (id, customer_id, status) VALUES (5001, 42, 'NEW');
INSERT INTO order_lines (order_id, product_id, quantity, price_vnd)
VALUES (5001, 101, 2, 199000);

SAVEPOINT apply_voucher;
UPDATE vouchers
SET used = used + 1
WHERE code = 'SALE10' AND used < max_uses;
-- Giả sử voucher hết lượt hoặc câu áp voucher lỗi -> huỷ riêng phần voucher:
ROLLBACK TO SAVEPOINT apply_voucher;

COMMIT; -- Đơn hàng và bước trừ kho vẫn được lưu trọn vẹn
```

### 4.2 Viết Transaction trong Java 21: JDBC thuần vs Spring Boot 3 `@Transactional`

Ở tầng JDBC thuần, chính bạn phải gọi `setAutoCommit(false)`, `commit()` và `rollback()` trong khối `try-catch` (nhiều lỗi rò rỉ transaction ngoài thực tế đến từ việc quên `rollback` hoặc trả connection còn `autoCommit = false` về pool mà không cấu hình chuẩn — xem bài [JDBC cơ bản](database-jdbc-basics)):

```java
try (Connection conn = dataSource.getConnection()) {
    conn.setAutoCommit(false); // tắt autocommit -> bắt đầu transaction
    try (var debit = conn.prepareStatement(
                 "UPDATE wallets SET balance = balance - ? WHERE id = ? AND balance >= ?");
         var credit = conn.prepareStatement(
                 "UPDATE wallets SET balance = balance + ? WHERE id = ?")) {
        debit.setLong(1, amount);
        debit.setString(2, fromId);
        debit.setLong(3, amount);
        if (debit.executeUpdate() != 1) {
            throw new InsufficientBalanceException(fromId);
        }
        credit.setLong(1, amount);
        credit.setString(2, toId);
        if (credit.executeUpdate() != 1) {
            throw new WalletNotFoundException(toId);
        }
        conn.commit(); // chỉ báo thành công sau khi WAL đã fsync
    } catch (Exception e) {
        conn.rollback(); // huỷ toàn bộ thay đổi trong transaction
        throw e;
    }
}
```

Với Spring Boot 3.x, bạn uỷ thác toàn bộ vòng đời `setAutoCommit(false)` / `commit()` / `rollback()` cho `@Transactional` và dùng `JdbcClient` (có từ Spring Framework 6.1):

```java
@Service
public class WalletService {

    private final JdbcClient jdbc;

    public WalletService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void transfer(String fromId, String toId, long amount) {
        int debited = jdbc.sql("""
                UPDATE wallets SET balance = balance - :amt
                WHERE id = :fromId AND balance >= :amt
                """)
            .param("amt", amount).param("fromId", fromId)
            .update();
        if (debited != 1) {
            throw new InsufficientBalanceException(fromId); // RuntimeException -> rollback
        }

        int credited = jdbc.sql("""
                UPDATE wallets SET balance = balance + :amt
                WHERE id = :toId
                """)
            .param("amt", amount).param("toId", toId)
            .update();
        if (credited != 1) {
            throw new WalletNotFoundException(toId); // ví đích sai -> rollback luôn bước trừ tiền
        }
    }
}
```

Ba điểm quyết định trong đoạn code Spring trên mà reviewer phải để ý:

1. **Kiểm tra `balance >= :amt` ngay trong câu `UPDATE`:** Tuyệt đối không chạy `SELECT balance` lên Java, dùng `if` kiểm tra rồi mới `UPDATE balance = newBalance`. Câu `UPDATE` có điều kiện vừa khoá dòng vừa đánh giá lại điều kiện trên giá trị mới nhất, tránh lost update khi hai request cùng rút tiền từ một ví (xem bài [Khoá trong database](database-locking)).
2. **Mặc định Spring chỉ rollback với `RuntimeException` và `Error`:** Nếu `InsufficientBalanceException` là checked exception (kế thừa trực tiếp `Exception`), Spring sẽ **commit** luôn câu trừ tiền trừ khi bạn khai báo rõ `@Transactional(rollbackFor = InsufficientBalanceException.class)`.
3. **Phải gọi qua bean proxy của Spring:** Nếu một method khác trong chính class `WalletService` gọi `this.transfer(...)`, lời gọi bỏ qua proxy nên `@Transactional` hoàn toàn không chạy — code quay lại chế độ autocommit!

### 4.3 Kiểm chứng Atomicity bằng Testcontainers và giám sát transaction treo

Đoạn integration test dưới đây dùng PostgreSQL thật qua Testcontainers để chứng minh: khi ví đích không tồn tại, câu trừ tiền ở ví nguồn bắt buộc phải bị rollback sạch sẽ:

```java
@SpringBootTest
@Testcontainers
class WalletServiceIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired WalletService wallets;
    @Autowired JdbcClient jdbc;

    @Test
    void failedTransferRollsBackDebitAtomically() {
        jdbc.sql("INSERT INTO wallets (id, balance) VALUES ('A', 1000000)").update();

        assertThatThrownBy(() -> wallets.transfer("A", "KHONG_TON_TAI", 500_000L))
            .isInstanceOf(WalletNotFoundException.class);

        long balanceA = jdbc.sql("SELECT balance FROM wallets WHERE id = 'A'")
            .query(Long.class).single();
        assertThat(balanceA).isEqualTo(1_000_000L); // bước trừ 500k đã bị huỷ
    }
}
```

:::tip Không gắn `@Transactional` lên method test khi đang test hành vi commit/rollback
Nếu bạn gắn `@Transactional` lên `failedTransferRollsBackDebitAtomically()`, toàn bộ bài test chạy bên trong một transaction bao ngoài do Spring Test quản lý và mặc định luôn rollback cuối test — vô tình che giấu lỗi khi service thực tế quên `@Transactional` hoặc quên rollback checked exception!
:::

Trên môi trường staging/production, dùng câu truy vấn sau trên `pg_stat_activity` để tìm ngay các transaction đang mở quá 30 giây (đặc biệt là `idle in transaction`), và đặt lưới an toàn timeout cho role của ứng dụng:

```sql
SELECT pid, usename, application_name, state,
       now() - xact_start   AS tx_age,
       now() - state_change AS in_state_for,
       left(query, 80)      AS last_query
FROM pg_stat_activity
WHERE xact_start IS NOT NULL
  AND now() - xact_start > interval '30 seconds'
ORDER BY tx_age DESC;

-- Lưới an toàn: tự cắt phiên rảnh trong transaction quá 60s và câu lệnh quá 30s
ALTER ROLE shopnow_api SET idle_in_transaction_session_timeout = '60s';
ALTER ROLE shopnow_api SET statement_timeout = '30s';
```

Lưu ý chỉ gán timeout ngắn cho role phục vụ API web (`shopnow_api`); các job báo cáo hoặc Flyway migration cần dùng role riêng với giới hạn phù hợp.

## 5. Bẫy thường gặp và sự cố

### 5.1 Quên tắt autocommit hoặc dính bẫy self-invocation của `@Transactional`

- **Triệu chứng:** Dữ liệu lệch nửa vời mỗi khi có lỗi ở bước sau (trừ kho rồi nhưng không có đơn, trừ tiền ví A nhưng ví B không cộng).
- **Nguyên nhân:** Dùng JDBC mà quên `conn.setAutoCommit(false)`, hoặc trong Spring gọi `this.transfer(...)` từ cùng class khiến proxy `@Transactional` bị bỏ qua nên mỗi câu SQL tự commit riêng lẻ.
- **Cách phát hiện:** Bật log SQL/transaction (`logging.level.org.springframework.transaction.interceptor=TRACE`) hoặc kiểm tra log PostgreSQL thấy thiếu cặp `BEGIN`/`COMMIT` bao quanh nhóm câu lệnh; chạy integration test rollback (không gắn `@Transactional` trên test).
- **Cách sửa:** Tách method `@Transactional` sang bean khác (hoặc dùng `TransactionTemplate`), luôn đảm bảo checked exception được khai báo `rollbackFor` hoặc chuyển sang `RuntimeException`.

### 5.2 Bắt exception rồi chạy tiếp trong cùng transaction PostgreSQL

- **Triệu chứng:** Ứng dụng văng lỗi hàng loạt `ERROR: current transaction is aborted, commands ignored until end of transaction block` (`SQLSTATE 25P02`) ở những câu SQL vô hại đứng sau.
- **Nguyên nhân:** Một câu `INSERT` trùng khoá hoặc lỗi ràng buộc bên trong `@Transactional` bị code `try-catch` nuốt mất exception, rồi tiếp tục chạy câu SQL kế tiếp trong cùng transaction đã bị PostgreSQL đánh dấu hỏng.
- **Cách phát hiện:** Soi stack trace sẽ thấy lỗi `25P02` luôn đứng ngay sau một lỗi SQL gốc đã bị bắt gọn trong khối `catch`.
- **Cách sửa:** Không nuốt lỗi SQL trong transaction — để exception nổi ra ngoài cho transaction rollback; nếu cần xử lý trùng khoá, dùng `INSERT ... ON CONFLICT DO NOTHING/UPDATE` (xem bài [UPSERT và ghi theo lô](database-upsert-batch-writes)), hoặc dùng `SAVEPOINT` cho bước phụ được phép lỗi.

### 5.3 Giữ Transaction mở trong lúc gọi HTTP hoặc xử lý file

- **Triệu chứng:** Khi cổng thanh toán bên thứ ba chậm 5 giây, toàn bộ hệ thống ShopNow hết sạch connection HikariCP, các API khác treo theo, và bảng `orders` phình dung lượng nhanh bất thường.
- **Nguyên nhân:** Gọi `RestClient`/`WebClient` sang cổng thanh toán hoặc đọc file S3 **ngay bên trong** method `@Transactional`. Kết nối DB chuyển sang trạng thái `idle in transaction`, vừa chiếm slot pool, vừa giữ chặt row lock và chặn `VACUUM`.
- **Cách phát hiện:** Truy vấn `pg_stat_activity` thấy hàng loạt phiên ở trạng thái `idle in transaction` với `in_state_for` kéo dài nhiều giây; metric `hikaricp_connections_active` chạm trần pool.
- **Cách sửa:** Đẩy toàn bộ lời gọi mạng, gửi email, xử lý file **ra khỏi** `@Transactional`. Dùng mô hình hai bước ngắn (tạo đơn trạng thái `PENDING` và commit → gọi cổng thanh toán ngoài transaction → mở transaction ngắn thứ hai cập nhật `PAID`) hoặc dùng Outbox Pattern.

### 5.4 Đặt `SAVEPOINT` trong vòng lặp lớn (tràn 64 subtransaction)

- **Triệu chứng:** Batch import vài nghìn dòng dùng `SAVEPOINT` trong vòng lặp chạy ổn lúc ít traffic, nhưng khi chạy song song giờ cao điểm thì toàn bộ hệ thống đột ngột chậm gấp nhiều lần, wait event `SubtransSLRU` tăng vọt.
- **Nguyên nhân:** Quá 64 subtransaction đồng thời làm tràn bộ nhớ đệm cục bộ của backend PostgreSQL, ép các truy vấn khác đọc liên tục cấu trúc `pg_subtrans`.
- **Cách phát hiện:** Giám sát `pg_stat_activity` thấy `wait_event_type = 'LWLock'` với `wait_event = 'SubtransSLRU'` hoặc `SubtransBuffer`.
- **Cách sửa:** Không dùng `SAVEPOINT` bên trong vòng lặp lớn; thay bằng `INSERT ... ON CONFLICT`, lọc dữ liệu hợp lệ trước khi ghi, hoặc chia nhỏ thành các transaction độc lập theo từng lô.

:::pitfall Tắt `fsync = off` hoặc đặt `synchronous_commit = off` toàn cục để "tăng tốc"
Đừng bao giờ tắt `fsync = off` trên production: chỉ cần một lần mất điện đột ngột là **toàn bộ cluster database có thể hỏng cấu trúc không thể khởi động lại**. Còn `synchronous_commit = off` tuy không làm hỏng cấu trúc DB nhưng sẽ làm **mất các giao dịch vừa báo thành công trong vài trăm mili giây cuối** trước lúc crash — tuyệt đối không dùng toàn cục cho hệ thống tiền bạc hay đơn hàng; chỉ bật theo từng transaction (`SET LOCAL`) cho các bảng log/metric chấp nhận mất nhẹ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mọi transaction đều là sự đánh đổi giữa **độ an toàn dữ liệu** và **thời gian giữ tài nguyên** (connection pool, row lock, MVCC snapshot, độ trễ `fsync` WAL).

| Chiến lược xử lý | Đúng khi có lỗi / crash? | Chi phí lock & connection | Phù hợp khi nào |
|---|---|---|---|
| **Autocommit (đơn câu SQL)** | Đúng cho từng câu riêng lẻ; **sai** cho nhóm nhiều câu | Thấp nhất, nhả tài nguyên ngay | Thao tác độc lập đúng 1 câu (`INSERT` log, cập nhật trạng thái đơn lẻ) |
| **Transaction ngắn (mặc định nên dùng)** | Đầy đủ ACID | Thấp, ít tranh chấp lock, thân thiện với VACUUM | 95% nghiệp vụ OLTP: đặt hàng, chuyển tiền, cập nhật đơn |
| **Transaction dài nhiều bước** | Đầy đủ ACID | Rất cao: dễ deadlock, nghẽn HikariCP, chặn VACUUM gây bloat | Hiếm khi cần; chỉ dùng cho đối soát nhiều bảng ngắn gọn (chỉ đọc trên Replica) |
| **Tự viết logic bù trừ trong code** | Dễ sót trường hợp biên, cực khó xử lý khi app crash | Thấp ở DB, rất cao ở độ phức tạp hệ thống | Chỉ dùng khi buộc phải đi xuyên **nhiều microservice / database khác nhau** (Saga pattern) |

**Mức Isolation mặc định của các hệ quản trị CSDL phổ biến:**

| Database | Isolation mặc định | Lưu ý nhanh cho dev Java/Spring |
|---|---|---|
| **PostgreSQL 16+** | Read Committed | Mỗi câu lệnh lấy 1 snapshot mới; vẫn bị lost update nếu đọc rồi ghi trong Java |
| **MySQL 8 (InnoDB)** | Repeatable Read | `SELECT` thường đọc 1 snapshot cho cả tx, nhưng `UPDATE` đọc bản mới nhất |
| **Oracle / SQL Server** | Read Committed | SQL Server mặc định dùng lock khi đọc trừ khi bật `READ_COMMITTED_SNAPSHOT` |

**Khi nào KHÔNG nên gộp vào một Transaction lớn:**
- **Batch cập nhật hoặc xoá hàng triệu dòng:** Đẩy 5 triệu dòng `DELETE` vào 1 transaction sẽ giữ khoá cực lâu, làm phình WAL hàng chục GB và cản `VACUUM` cả tiếng đồng hồ. Hãy chia nhỏ thành từng batch 1.000–5.000 dòng, mỗi batch là 1 transaction riêng.
- **Thao tác phụ không cần nguyên tử với nghiệp vụ chính:** Ví dụ ghi lịch sử xem sản phẩm, gửi thông báo đẩy hay gọi API đối tác — tách ra ngoài transaction chính để tránh làm chậm luồng mua hàng hoặc khiến lỗi phụ kéo rollback cả đơn hàng.

Cây quyết định nhanh khi thiết kế phạm vi transaction:

```text
Nghiệp vụ có >= 2 câu SQL phải cùng thành công hoặc cùng huỷ?
  |-- Không -> Chạy 1 câu nguyên tử (không cần bọc tx dài)
  +-- Có    -> Có gọi HTTP / I/O chậm ở giữa không?
                 |-- Có    -> Tách I/O ra ngoài (2 tx ngắn / Outbox)
                 +-- Không -> Bọc 1 transaction ngắn (@Transactional)
                              Chấp nhận mất vài trăm ms cuối khi sập?
                              |-- Không (tiền/đơn) -> sync_commit=on
                              +-- Có (log/metric)  -> SET LOCAL off
```

## 7. Checklist khi Review PR có Transaction

Dùng 5 câu hỏi sau khi review bất kỳ PR nào có `@Transactional`, JDBC hoặc Flyway:

- **Có lời gọi mạng hay I/O chậm nào nằm bên trong `@Transactional` không?** Tuyệt đối chặn `RestClient`, `WebClient`, `KafkaTemplate.send().get()`, gửi SMTP hay đọc/ghi S3 bên trong transaction.
- **Có bị lỗi self-invocation hoặc checked exception không rollback không?** Kiểm tra xem method `@Transactional` có đang bị gọi bằng `this.method()` không, và exception nghiệp vụ ném ra có kế thừa `RuntimeException` (hoặc có `rollbackFor`) không.
- **Kiểm tra điều kiện trừ kho/ví có nằm trong câu `UPDATE` hay lại `SELECT` rồi tính ở Java?** Nhắc đổi sang `UPDATE ... WHERE qty >= ?` hoặc `FOR UPDATE` để không dính lost update dưới Read Committed.
- **Có khối `try-catch` nào nuốt exception của repository bên trong transaction PostgreSQL không?** Nếu nuốt lỗi mà không có `SAVEPOINT` hay `ON CONFLICT`, câu SQL tiếp theo sẽ văng lỗi `25P02`.
- **Integration test có vô tình gắn `@Transactional` lên class/method test không?** Đảm bảo các bài test kiểm tra atomicity và rollback chạy không bọc `@Transactional` trên test để thấy đúng hành vi commit/rollback thật.

## 8. Góc phỏng vấn

:::interview "ACID nghĩa là gì? Database dùng cơ chế kỹ thuật nào để đảm bảo từng chữ, và Isolation mặc định của PostgreSQL với MySQL khác nhau ra sao?"
Trả lời đi từ ví dụ chuyển tiền giữa hai ví A và B rồi gắn từng chữ vào cơ chế thật trong database:

- **Atomicity (Nguyên tử):** Trừ ví A và cộng ví B phải cùng xảy ra hoặc cùng bị huỷ. PostgreSQL đánh dấu trạng thái `committed`/`aborted` của mỗi `xid` trong `pg_xact` nên phiên bản của transaction lỗi tự động vô hình; MySQL InnoDB dùng **Undo Log** để hoàn tác các thay đổi tại chỗ.
- **Consistency (Nhất quán):** Dữ liệu chuyển từ trạng thái hợp lệ này sang trạng thái hợp lệ khác nhờ ràng buộc ở DB (`PRIMARY KEY`, `FOREIGN KEY`, `UNIQUE`, `CHECK`, `NOT NULL`) kết hợp với logic ứng dụng. Lưu ý chữ C này nói về ràng buộc dữ liệu, **khác hoàn toàn** chữ C của định lý CAP (nhất quán giữa các bản sao phân tán).
- **Isolation (Cô lập):** Các transaction đồng thời không thấy trạng thái dở dang của nhau nhờ **MVCC snapshot** (đọc) và **row lock** (ghi cùng dòng), ở mức độ do isolation level quy định. Mặc định **PostgreSQL là Read Committed** (mỗi câu lệnh lấy một snapshot mới), còn **MySQL InnoDB là Repeatable Read** (cả transaction đọc trên một snapshot, dùng next-key lock cho đọc khoá).
- **Durability (Bền vững):** Đã báo `COMMIT` thành công thì không mất kể cả khi mất điện ngay sau đó, nhờ cơ chế ghi tuần tự và `fsync` xuống **WAL** (PostgreSQL) hoặc **redo log** (InnoDB) trước khi trả kết quả.

**Follow-up hay gặp:**
- *"Mở `@Transactional` mặc định ở PostgreSQL đã chắc chắn chống được race condition như bán vượt tồn kho chưa?"* → Chưa. Mức mặc định Read Committed chỉ chặn dirty read, không chặn **lost update** nếu code đọc số dư bằng `SELECT` rồi tự tính trong Java rồi `UPDATE`. Phải dùng `UPDATE ... WHERE qty >= ?` nguyên tử, `SELECT ... FOR UPDATE`, optimistic locking (`@Version`) hoặc nâng mức isolation kèm retry.
- *"Savepoint hoạt động thế nào và cần lưu ý gì?"* → Savepoint là một subtransaction giúp `ROLLBACK TO SAVEPOINT` huỷ riêng một bước phụ mà giữ phần còn lại của transaction. Tuy nhiên không được đặt savepoint trong vòng lặp lớn vì vượt quá 64 subtransaction đang mở sẽ tràn sang `pg_subtrans`, làm chậm toàn bộ hệ thống.

**Bị trừ điểm:** Nhầm chữ C của ACID với đồng bộ dữ liệu giữa Primary và Replica (CAP), khẳng định bọc `@Transactional` là hết mọi race condition, hoặc nói chung chung về Repeatable Read mà không phân biệt PostgreSQL với MySQL.
:::

:::interview "Bên dưới một lệnh COMMIT chuyện gì xảy ra? Vì sao database không ghi thẳng page dữ liệu xuống đĩa ngay lúc COMMIT mà vẫn không mất dữ liệu khi crash?"
Trả lời theo kiến trúc **Buffer Pool + WAL + Checkpoint**:

1. Khi chạy `UPDATE`, PostgreSQL sửa các page 8 KB ngay trên **Buffer Pool (RAM)** (đánh dấu page bẩn) và đồng thời ghi mô tả thay đổi có đánh số **LSN** vào bộ đệm **WAL**.
2. Khi gọi `COMMIT`, PostgreSQL chỉ ghi thêm bản ghi `COMMIT` vào WAL và gọi **`fsync`** đẩy WAL xuống đĩa (`pg_wal`), sau đó lập tức báo thành công cho ứng dụng. Các page bẩn trong RAM chưa cần ghi xuống data file ngay — chúng sẽ được tiến trình nền và **Checkpoint** đẩy xuống đĩa sau.
3. **Vì sao thiết kế vậy?** File bảng dữ liệu nằm rải rác hàng trăm nghìn page (random I/O rất chậm), còn WAL ghi nối đuôi tuần tự vào cuối file (sequential I/O rất nhanh) và còn gộp được nhiều transaction cùng lúc bằng **Group Commit**.
4. **Crash Recovery:** Nếu mất điện ngay sau `COMMIT`, lúc khởi động lại PostgreSQL tìm mốc **Checkpoint** gần nhất (nơi mọi page trước đó đã nằm yên trên data file), đọc tuần tự WAL từ mốc đó trở đi để phát lại (**redo**): transaction nào có bản ghi `COMMIT` trong WAL sẽ sống lại đủ 100%, transaction chưa có `COMMIT` bị bỏ qua.

**Follow-up hay gặp:**
- *"Bật `synchronous_commit = off` giúp tăng tốc thế nào và đánh đổi điều gì?"* → PostgreSQL trả kết quả `COMMIT` trước khi chờ `fsync` WAL xuống đĩa nên giảm mạnh độ trễ ghi. Đánh đổi là nếu crash có thể mất các giao dịch vừa commit trong vài trăm mili giây cuối (tối đa khoảng `3 × wal_writer_delay`), nhưng dữ liệu không bị hỏng. Chỉ nên đặt cục bộ (`SET LOCAL`) cho log/metric, không đặt toàn cục cho thanh toán.
- *"Nếu tăng `max_wal_size` và `checkpoint_timeout` để checkpoint chạy thưa hơn thì đánh đổi là gì?"* → Giảm I/O lúc vận hành và giảm lượng Full-Page Image ghi vào WAL, nhưng khi DB crash phải phát lại nhiều WAL hơn nên thời gian khởi động hồi phục lâu hơn.

**Bị trừ điểm:** Nói `COMMIT` ghi toàn bộ page dữ liệu xuống file bảng ngay lập tức, hoặc đề xuất tắt `fsync = off` trên production để tối ưu hiệu năng.
:::

## Key takeaways

- Transaction gom nhóm câu SQL thành một đơn vị sống chết cùng nhau: `COMMIT` tất cả hoặc `ROLLBACK` tất cả.
- Chữ C trong ACID là ràng buộc tính hợp lệ dữ liệu, khác hẳn chữ C (đồng bộ replica) trong định lý CAP.
- `COMMIT` chỉ chờ ghi tuần tự và `fsync` WAL xuống đĩa; page dữ liệu ghi sau ở Checkpoint và crash recovery sẽ phát lại WAL.
- JDBC và `psql` mặc định bật `autocommit`; nhóm nhiều câu phải mở transaction tường minh và tránh self-invocation trong Spring.
- Luôn giữ transaction thật ngắn, tuyệt đối không gọi HTTP hay chờ I/O chậm bên trong và đặt `idle_in_transaction_session_timeout`.
