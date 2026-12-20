---
id: art-database-backup-restore
slug: database-backup-restore
title: "Backup và khôi phục PostgreSQL: pg_dump, base backup, WAL và PITR"
summary: "Phân biệt Logical Backup (pg_dump/pg_restore) với Physical Backup (pg_basebackup + WAL archiving), giải phẫu PITR khôi phục trước thời điểm xoá nhầm, RPO/RTO trên trục thời gian và diễn tập restore."
topic: database
subtopic: "Operations"
level: basic
readTimeMin: 27
tags: [database, backup, restore, pitr, wal, pg-dump, postgresql]
updatedAt: 2026-12-19
relatedQuestions: [q-database-47, q-database-48]
relatedArticles: [database-replication, database-transactions-acid, database-users-permissions]
---

Một câu lệnh `DELETE FROM orders` thiếu `WHERE` chạy nhầm lúc 14:05 sẽ lập tức được nhân bản sang toàn bộ Read Replica chỉ sau vài mili giây — lúc đó failover không cứu được bạn. Thứ duy nhất kéo hệ thống về đúng trạng thái lúc **14:04** là một hệ thống **Backup + WAL Archive (PITR)** được thiết lập đúng và đã từng được khôi phục thử. Bởi vì một bản sao lưu chưa từng chạy restore thành công thực chất chỉ là một giả định, không phải là backup.

*(Đã rành sự khác nhau giữa `pg_dump` và `pg_basebackup`? Bạn có thể lướt nhanh Mục 1–2.1 rồi nhảy sang Mục 2.2–4 để xem mô hình PITR từng bước, bài học khôi phục sai trên PostgreSQL 17, kịch bản lấy lại đúng dòng bị xoá và các bẫy vận hành.)*

## 1. Tổng quan: vì sao Replica không phải Backup, và mục tiêu RPO / RTO

Mục này đặt rõ bối cảnh những sự cố mất dữ liệu phổ biến nhất trong thực tế, chốt ranh giới giữa Replication và Backup, và giải thích hai thước đo bắt buộc **RPO** và **RTO** trên trục thời gian trước khi chọn công cụ.

### 1.1 Vấn đề thực tế trên ShopNow

Đội vận hành **ShopNow** từng yên tâm vì "đã có 2 Read Replica rồi", cho tới khi gặp liền năm sự cố:

1. **Xoá nhầm dữ liệu thật:** Lúc 14:05, một script dọn dữ liệu chạy `DELETE FROM orders WHERE created_at < ...` sai điều kiện ngày, xoá mất **1.400 đơn hàng** của tháng hiện tại. Cả hai Replica áp dụng lệnh xoá tức thì.
2. **Bản backup 0 byte suốt ba tuần:** Tới lúc cần khôi phục mới phát hiện ổ đĩa lưu dump đã đầy từ ba tuần trước; file `pg_dump` hằng đêm đều nặng 0 byte mà cron job không gửi cảnh báo.
3. **Mất 15 tiếng đơn hàng và mất 9 tiếng restore:** Backup duy nhất là bản `pg_dump` lúc 2 giờ sáng; sự cố xảy ra lúc 17 giờ làm mất 15 tiếng giao dịch, và khôi phục bản dump 200 GB tuần tự tốn tới 9 tiếng đóng cửa hệ thống.
4. **WAL archive chết âm thầm:** `archive_command` lỗi quyền ghi thư mục; các file WAL ùn ứ trong `pg_wal` tới khi đầy cứng ổ đĩa làm database sập ngang.
5. **Restore xong dữ liệu nhưng Spring Boot không kết nối được:** Bản `pg_dump` chỉ xuất 1 database, không hề chứa user/role và phân quyền ở cấp cluster.

### 1.2 RPO, RTO trên trục thời gian và vị trí của Backup trong hệ thống

**Backup** là bản sao dữ liệu **độc lập** với cụm đang chạy (khác máy, khác vùng địa lý, khác tài khoản cloud) đủ để dựng lại database về một trạng thái sạch đã biết. Trước khi chọn công cụ backup nào, đội kỹ thuật và nghiệp vụ phải thống nhất hai con số trên trục thời gian:

```text
  [Backup/WAL cuối]    [Sự cố 14:05]          [Hệ thống lên lại]
  -------|-------------------|------------------------|-------> t
         |<------ RPO ------>|<-------- RTO --------->|
         (Dữ liệu tối đa       (Thời gian ngừng tối đa
          chấp nhận mất)        chấp nhận được)
```

- **RPO (*Recovery Point Objective*):** Lượng dữ liệu gần nhất tối đa chấp nhận mất. RPO quyết định **tần suất sao lưu**: `pg_dump` mỗi đêm cho RPO tới 24 giờ; lưu trữ WAL liên tục với `archive_timeout = 60` giây cho RPO chỉ khoảng 1 phút.
- **RTO (*Recovery Time Objective*):** Thời gian tối đa để khôi phục dịch vụ chạy lại. RTO quyết định **cách sao lưu và kiến trúc khôi phục**: `pg_dump` 200 GB phải chèn dòng và dựng lại toàn bộ B-Tree index nên tốn hàng giờ; bản chụp vật lý kết hợp backup tăng dần (*incremental*) và lưu bản sao gần vùng chạy giúp kéo RTO xuống nhanh hơn nhiều.

Nhìn vào sơ đồ vị trí dưới đây để thấy rõ vai trò tách biệt của **Replica** và **Backup**:

```text
  [Primary DB] ==WAL stream==> [Replica]     (Chống hỏng máy;
       |                                      KHÔNG chống xoá nhầm!)
       |-- archive_command --> [Kho WAL S3]  (Từng file WAL 16 MB)
       |-- pg_basebackup ----> [Kho Backup]  (Chụp vật lý cả cụm)
       +-- pg_dump (tuỳ) ----> [Kho Backup]  (SQL 1 DB / 1 bảng)

  PITR = Base Backup gần nhất trước T + Phát lại WAL tới đúng mốc T
```

## 2. Giải phẫu hai họ Backup: Logical vs Physical và mô hình PITR

Mục này giải phẫu cách dữ liệu được đóng gói và khôi phục trong hai họ backup của PostgreSQL (**Logical** bằng `pg_dump`/`pg_restore` và **Physical** bằng `pg_basebackup` + WAL archiving), sau đó đi sâu từng bước cơ chế **PITR** trên kết quả thực nghiệm thật từ PostgreSQL 17.

### 2.1 Logical Backup (`pg_dump` / `pg_restore`): lưu gì và giới hạn ở đâu

**Logical Backup** đọc dữ liệu thông qua giao diện SQL bình thường ở một **snapshot nhất quán** (không chặn người dùng đang ghi vào bảng) rồi xuất cấu trúc bảng, ràng buộc và các dòng dữ liệu ra file.

```text
  [ Logical (pg_dump) ]            [ Physical (pg_basebackup) ]
  +----------------------------+   +------------------------------+
  | CREATE TABLE orders (...); |   | File nhị phân cả cluster     |
  | COPY orders FROM stdin;    |   | $PGDATA/base/ (page 8 KB)    |
  |   101, 42, 'PAID', 500000  |   | $PGDATA/global/ (mọi Role!)  |
  | CREATE INDEX idx_...;      |   | + backup_manifest (checksum) |
  +----------------------------+   +------------------------------+
  -> 1 DB, thiếu Role cluster      -> Cả cụm, cùng major version
  -> Restore phải tạo lại Index    -> Chép file + phát WAL (PITR!)
```

Những điểm cốt lõi cần nắm về `pg_dump` và `pg_restore`:
- **Chọn định dạng `-Fc` (custom nén) hoặc `-Fd` (thư mục):** Cho phép xem mục lục (`pg_restore -l`), khôi phục **chọn lọc đúng 1 bảng** (`-t orders`), và chạy **song song nhiều luồng** (`-j 8`). Tránh dùng định dạng plain SQL (`.sql`) cho database trung bình trở lên.
- **Khôi phục được sang phiên bản chính mới hơn:** Ví dụ dump từ PostgreSQL 14 và nạp sang PostgreSQL 17 hoàn toàn bình thường.
- **Hai giới hạn cứng:**
  1. **Chỉ phản ánh đúng khoảnh khắc chạy lệnh:** Nếu `pg_dump` chạy *sau* sự cố xoá nhầm 1.400 đơn, bản dump chỉ còn 100 đơn — không có cách nào quay ngược về 14:04.
  2. **Không chứa Role, User và Tablespace cấp cluster:** Bạn bắt buộc chạy kèm `pg_dumpall --globals-only` để xuất riêng file phân quyền, nếu không ứng dụng sẽ không đăng nhập được sau khi restore. Ngoài ra, với database hàng trăm GB, `pg_restore` rất chậm vì phải chèn lại từng dòng và **xây lại toàn bộ cây B-Tree index** từ đầu.

### 2.2 Physical Backup (`pg_basebackup`) và chuỗi WAL Archive

Mọi thay đổi trong PostgreSQL đều được ghi tuần tự vào **WAL** (*Write-Ahead Log* — gồm các file **WAL segment** mặc định **16 MB** nằm trong thư mục `pg_wal`, xem bài [Transaction và ACID](database-transactions-acid)) trước khi sửa file dữ liệu. Mặc định PostgreSQL sẽ xoá hoặc tái sử dụng các file WAL cũ sau mỗi checkpoint.

Để khôi phục về bất kỳ giây nào trong quá khứ, bạn cần ghép đúng hai mảnh:

1. **Bản chụp nền vật lý (`pg_basebackup`):** Chép trực tiếp các file page 8 KB của **toàn bộ cluster** (bao gồm mọi database, mọi role, mọi cấu hình) trong khi database vẫn nhận ghi bình thường. Cờ `-X stream` đính kèm các đoạn WAL phát sinh trong lúc đang chụp để bản backup tự đủ khả năng khởi động về trạng thái nhất quán, và file `backup_manifest` chứa checksum mọi file để xác minh toàn vẹn bằng `pg_verifybackup`. Từ **PostgreSQL 17+**, bạn còn có **Incremental Backup** (`pg_basebackup --incremental` kết hợp `summarize_wal = on`, ghép lại bằng `pg_combinebackup`) chỉ chép các block đã thay đổi kể từ lần chụp trước — rút ngắn mạnh cả dung lượng lẫn thời gian backup cho DB lớn.
2. **Lưu trữ WAL liên tục (WAL Archiving):** Cấu hình trong `postgresql.conf` (`wal_level = replica`, `archive_mode = on`) để mỗi khi một segment 16 MB đầy (hoặc chạm ngưỡng **`archive_timeout = 60` giây** khi hệ thống ít ghi), PostgreSQL tự động gọi `archive_command` đẩy bản sao file WAL ra kho ngoài (S3, máy chủ riêng) *trước khi* cho phép xoá segment đó trong `pg_wal`:

```ini
# postgresql.conf (đổi archive_mode cần restart PostgreSQL)
wal_level = replica
archive_mode = on
archive_command = 'test ! -f /archive/%f && cp %p /archive/%f' # KHÔNG ghi đè file đã có
archive_timeout = 60                                           # giới hạn RPO ~1 phút khi tải thấp
```

Trong thực tế production, đừng tự viết script `cp` mà hãy dùng công cụ chuyên dụng như **pgBackRest**, **WAL-G** hoặc **Barman**: chúng tự động nén, mã hoá, đẩy lên S3, thử lại khi lỗi mạng và dọn vòng đời WAL khớp với từng bản base backup.

### 2.3 Cơ chế PITR (Point-in-Time Recovery), Timeline và bài học khôi phục sai

**PITR** hoạt động bằng cách đặt bản **Base Backup** lên một máy chủ mới rồi ra lệnh cho PostgreSQL phát lại lần lượt chuỗi **WAL Archive** liên tiếp cho tới đúng mốc dừng bạn chỉ định (`recovery_target_time`), và dừng ngay trước giao dịch phá hoại:

```text
  Base Backup (00:00)
       |
       v  Phát lại chuỗi WAL liền mạch từ kho Archive:
  [WAL ..03] -> [WAL ..04] -> [WAL ..05: T=14:04 | tx 741 DELETE]
                                            ^
                                  DỪNG TẠI ĐÂY (1.500 đơn)
                                            |
                                            v
                              Promote -> Timeline 2 (nhận ghi mới)
```

*Chú ý điều kiện bắt buộc:* Chuỗi WAL từ bản Base Backup tới mốc `T` phải **liền mạch 100%**; nếu hổng dù chỉ 1 segment WAL ở giữa (ví dụ thiếu `...04`), quá trình khôi phục buộc phải dừng lại trước chỗ hổng đó.

Sơ đồ luồng dưới đây mô phỏng lại chính xác thí nghiệm PITR đã chạy thật trên PostgreSQL 17 (bảng 1.500 đơn hàng, lệnh `DELETE ... WHERE id > 100` xoá 1.400 đơn thành 100 đơn ở transaction `741`):

```flow
title: Khôi phục PITR ra máy mới về mốc T ngay trước lệnh DELETE nhầm
actors: Kỹ sư vận hành, Kho Backup/WAL, Máy khôi phục
Kỹ sư vận hành -> Kho Backup/WAL: Tải Base Backup gần nhất trước mốc T | Không bao giờ thao tác đè lên Primary đang chạy!
Kỹ sư vận hành -> Máy khôi phục: Giải nén base.tar.gz, đặt restore_command & recovery_target_time = T | Tạo thêm file rỗng recovery.signal.
Máy khôi phục -> Kho Backup/WAL: Gọi restore_command kéo lần lượt WAL ...03, ...04, ...05
Máy khôi phục -> Máy khôi phục: Phát lại WAL, log ghi "starting point-in-time recovery to T" | Đạt trạng thái nhất quán (consistent state).
Máy khôi phục -> Máy khôi phục: Gặp commit của tx 741 (DELETE) sau mốc T -> DỪNG trước tx 741! | Khôi phục xong còn nguyên vẹn 1.500 đơn.
Máy khôi phục --> Kỹ sư vận hành: Tự promote sang Timeline 2 (00000002.history) | Tách nhánh lịch sử, không lẫn WAL với Timeline 1 cũ.
note: Chép riêng 1.400 đơn đã mất từ Máy khôi phục về Primary, KHÔNG trỏ cả app sang máy mới!
```

Ngoài mốc thời gian `recovery_target_time`, PostgreSQL hỗ trợ dừng chính xác theo ID transaction (`recovery_target_xid`), theo LSN (`recovery_target_lsn`), hoặc **theo tên điểm khôi phục đặt trước** (`recovery_target_name` tạo bằng `pg_create_restore_point('before_migration_42')` — cực hữu ích ngay trước các lần migration rủi ro!). Cờ `recovery_target_inclusive = false` đảm bảo dừng ngay *trước* giao dịch chạm đúng mốc mục tiêu.

:::pitfall Bài học khôi phục sai có thật trên PostgreSQL 17: phát lại âm thầm tới cuối WAL
Trong lần chạy thử nghiệm đầu tiên, giá trị thời điểm `'2026-12-06 06:26:30+00'` chứa dấu cách bị lỗi trích dẫn trong shell script khiến tham số `recovery_target_time` không được nạp hợp lệ. Điều đáng sợ là PostgreSQL **không hề báo lỗi dừng lại** — nó âm thầm phát lại WAL tới tận cuối kho archive, áp dụng luôn cả lệnh `DELETE`, và máy khôi phục chỉ còn 100 dòng y hệt sau sự cố!

Ba quy tắc sắt rút ra cho mọi runbook khôi phục:
1. **Bắt buộc soi log tìm đúng dòng `starting point-in-time recovery to <thời điểm>`**; thiếu dòng này nghĩa là PostgreSQL đang chạy tới tận cuối WAL.
2. **Luôn khôi phục ra một máy / container MỚI hoàn toàn** để kiểm tra dữ liệu trước, tuyệt đối không khôi phục đè lên máy duy nhất.
3. **Luôn ghi múi giờ tường minh (`+00` hoặc `+07`)** để không bị lệch múi giờ `TimeZone` giữa máy gốc và máy khôi phục.
:::

## 3. Triển khai thực tế và diễn tập khôi phục định kỳ

Mục này gom toàn bộ câu lệnh thực chiến cho cả `pg_dump` lẫn PITR, quy trình xử lý sự cố xoá nhầm mà không làm mất đơn hàng mới, giám sát `pg_stat_archiver` và quy trình diễn tập đo RTO thật.

### 3.1 Bộ lệnh chuẩn: `pg_dump`, `pg_basebackup`, Restore Point và PITR

**1. Sao lưu và khôi phục Logical (`pg_dump` + `globals` + `pg_restore`):**

```bash
# Backup định dạng custom nén (-Fc) hoặc thư mục song song 4 luồng (-Fd -j 4)
pg_dump -h db -U backup -d shop -Fc -f shop_2026-12-19.dump
pg_dumpall -h db -U postgres --globals-only -f globals.sql   # role & quyền cấp cluster

# Xem mục lục và khôi phục song song 8 luồng (hoặc chỉ khôi phục 1 bảng shipping_rates)
pg_restore -l shop_2026-12-19.dump | grep shipping_rates
pg_restore -h restore-db -d shop_tmp -j 8 shop_2026-12-19.dump
pg_restore -h restore-db -d shop_tmp -t shipping_rates shop_2026-12-19.dump
```

**2. Chụp Physical Base Backup và tạo điểm khôi phục có tên trước Migration rủi ro:**

```bash
# Chụp base backup kèm WAL phát sinh (-X stream) và checkpoint ngay (-c fast)
pg_basebackup -h db -U replicator -D /backup/base -Ft -z -X stream -c fast -P
# Kiểm tra toàn vẹn file checksum bằng backup_manifest (với định dạng plain -Fp)
pg_verifybackup /backup/base_plain
```

```sql
-- Đặt mốc đặt tên ngay trước khi chạy một migration hoặc script rủi ro:
SELECT pg_create_restore_point('before_orders_migration_2026_12_19');
SELECT pg_switch_wal();   -- đẩy ngay segment hiện tại ra kho archive
```

**3. Thực hiện PITR ra máy mới về đúng thời điểm trước sự cố:**

```bash
# 1. Giải nén base backup vào thư mục dữ liệu trống $PGDATA
tar -xzf base.tar.gz   -C "$PGDATA"
tar -xzf pg_wal.tar.gz -C "$PGDATA/pg_wal"

# 2. Ghi cấu hình khôi phục (có múi giờ tường minh!) và tạo cờ recovery.signal
cat >> "$PGDATA/postgresql.auto.conf" <<'EOF'
restore_command = 'cp /pitr/archive/%f %p'
recovery_target_time = '2026-12-19 14:04:55+07'
recovery_target_action = 'promote'
EOF
touch "$PGDATA/recovery.signal"

# 3. Khởi động và soi ngay log xác nhận dòng "starting point-in-time recovery to ..."
pg_ctl -D "$PGDATA" start
```

### 3.2 Xử lý sự cố xoá nhầm 1.400 đơn và đối chiếu MySQL 8.4

Khi sự cố xoá nhầm xảy ra lúc 14:05 và bạn phát hiện lúc 14:20, quy trình chuẩn trên production gồm 5 bước:

1. **Chặn nguồn gây hại:** Tắt cron job hoặc thu hồi quyền của script chạy nhầm.
2. **Tìm chính xác thời điểm commit lệnh `DELETE`:** Tra log ứng dụng, log PostgreSQL (`log_statement = 'mod'`), hoặc dùng công cụ `pg_waldump` đọc trực tiếp file WAL tìm transaction xoá.
3. **Dựng PITR ra máy mới** về mốc 14:04:55+07 (như bước 3 ở Mục 3.1) và xác minh bảng `orders` còn đủ 1.500 đơn.
4. **Trích riêng các dòng bị xoá chép về Primary:** Tuyệt đối **không** chuyển cả hệ thống sang máy PITR vì bạn sẽ làm mất sạch toàn bộ đơn hàng hợp lệ khách đặt từ 14:05 đến 14:20! Dùng `\copy` (hoặc `postgres_fdw`) để đưa đúng các dòng mất về:

```bash
# Xuất đúng các đơn bị xoá từ máy khôi phục
psql -h restore-db -d shop -c "\copy (SELECT * FROM orders WHERE id BETWEEN 101 AND 1500) TO 'lost_orders.csv' CSV HEADER"
# Nạp vào bảng tạm trên Primary rồi chèn lại an toàn (kèm bảng con nếu có ON DELETE CASCADE!)
psql -h primary -d shop -c "\copy orders_recovered FROM 'lost_orders.csv' CSV HEADER"
psql -h primary -d shop -c "INSERT INTO orders SELECT * FROM orders_recovered ON CONFLICT (id) DO NOTHING;"
```

5. **Bổ sung lưới an toàn nhanh bằng Replica trễ:** Cấu hình thêm một Read Replica với `recovery_min_apply_delay = '1h'`. Nếu phát hiện xoá nhầm trong vòng 1 giờ, chỉ cần gọi `SELECT pg_wal_replay_pause();` trên replica đó rồi trích thẳng dữ liệu ra mà không cần chờ tải hàng trăm GB từ S3! *(Lưu ý: Replica trễ không thay được backup vì thường nằm cùng cụm/tài khoản cloud.)*

*(Đối chiếu nhanh cho team có dịch vụ chạy **MySQL 8.4**: `mysqldump --single-transaction` hoặc MySQL Shell `util.dumpInstance()` tương đương `pg_dump`; **Percona XtraBackup** hoặc `CLONE` plugin tương đương `pg_basebackup`; và **Binary Log (`binlog`)** chạy qua `mysqlbinlog --stop-datetime=...` tương đương WAL archive + PITR.)*

### 3.3 Giám sát Archive và Diễn tập Restore tự động định kỳ

Giám sát hai câu SQL này liên tục bằng Prometheus/Grafana để không bao giờ chết vì lỗi archive âm thầm:

```sql
-- 1. Kiểm tra trạng thái WAL archiving (alert ngay khi failed_count tăng hoặc quá hạn)
SELECT archived_count, failed_count, last_archived_wal, last_failed_wal,
       now() - last_archived_time AS since_last_archive
FROM pg_stat_archiver;

-- 2. Kiểm tra WAL có đang dồn ứ trong thư mục pg_wal không
SELECT count(*) AS wal_files, pg_size_pretty(sum(size)) AS wal_size
FROM pg_ls_waldir();
```

**Chính sách lưu trữ 3-2-1 và Diễn tập khôi phục:**
- Tuân thủ nguyên tắc **3-2-1**: 3 bản sao, trên 2 phương tiện/kho lưu trữ, tối thiểu 1 bản nằm ở **vùng địa lý (region) và tài khoản cloud khác**, bật **mã hoá** và **S3 Object Lock** (chống sửa/xoá trong cửa sổ giữ 14 ngày để ransomware hoặc kẻ chiếm quyền tài khoản production không xoá được backup).
- **Diễn tập tự động hằng tháng:** Một pipeline tự động dựng máy tạm, chạy PITR về mốc "1 giờ trước", kiểm tra `SELECT count(*), max(created_at)` khớp với Primary và chạy `pg_amcheck` phát hiện hỏng page dữ liệu, ghi lại **RTO đo được thực tế** rồi huỷ máy tạm. Ở lần diễn tập đầu tiên của ShopNow, đội mới tá hoả thấy RTO thật mất tới **3 giờ** thay vì mục tiêu 1 giờ do băng thông tải từ region khác chậm — và kịp điều chỉnh (giữ thêm 1 bản sao gần cùng region) *trước khi* sự cố thật xảy ra.

## 4. Bẫy thường gặp và sự cố

Năm lỗi dưới đây hầu như không gây ảnh hưởng gì trong ngày thường — chúng chỉ phát nổ vào đúng ngày bạn cần cứu dữ liệu nhất.

### 4.1 Coi Read Replica là Backup

- **Triệu chứng:** Ai đó chạy `DELETE` thiếu `WHERE` hoặc `DROP TABLE`, đội vận hành định failover sang Replica thì thấy Replica cũng trống trơn.
- **Nguyên nhân:** Streaming Replication sao chép mọi thay đổi ở mức WAL sang Replica chỉ trong vài mili giây, bất kể lệnh đó đúng hay sai.
- **Cách phát hiện:** Đặt câu hỏi kiểm tra: *"Nếu bây giờ chạy nhầm `TRUNCATE orders`, bao lâu nữa lấy lại được dữ liệu 5 phút trước?"*
- **Cách sửa:** Triển khai `pg_basebackup` (qua pgBackRest/WAL-G) + WAL Archive liên tục; cân nhắc bổ sung 1 Replica trễ 1 giờ để cứu nhanh các lỗi phát hiện sớm.

### 4.2 Backup chạy "xanh" mỗi đêm nhưng chưa từng khôi phục thử

- **Triệu chứng:** Tới ngày xảy ra sự cố, file `.dump` nặng 0 byte, bị hỏng nén, hổng 1 file WAL ở giữa, hoặc restore mất 8 tiếng vượt xa RTO cam kết.
- **Nguyên nhân:** Cron job không bắt mã lỗi đường ống (pipe) hoặc không có bước xác minh nội dung sau khi ghi.
- **Cách phát hiện:** Kiểm tra kích thước file backup, chạy `pg_verifybackup`, và chạy job restore thử định kỳ.
- **Cách sửa:** Thiết lập pipeline khôi phục tự động hằng tháng kèm kiểm tra số dòng/`pg_amcheck` và đo RTO thật; thêm alert khi kích thước bản backup giảm bất thường > 20%.

### 4.3 WAL Archive thất bại âm thầm làm đầy đĩa Primary

- **Triệu chứng:** Thư mục `pg_wal` trên Primary tăng liên tục cho tới khi ổ đĩa đầy 100% và PostgreSQL crash cứng.
- **Nguyên nhân:** `archive_command` bị lỗi quyền, hết hạn credentials S3 hoặc đứt mạng; PostgreSQL giữ nguyên mọi WAL segment chưa archive thành công để tránh mất chuỗi PITR.
- **Cách phát hiện:** `pg_stat_archiver.failed_count` tăng liên tục, `since_last_archive` vượt quá `2 × archive_timeout`, `pg_ls_waldir()` phình to bất thường.
- **Cách sửa:** Gắn alert trực tiếp lên `pg_stat_archiver.failed_count` và dung lượng `pg_wal`; dùng pgBackRest/WAL-G thay vì lệnh shell `cp` tự chế.

### 4.4 Khôi phục PITR thiếu hoặc sai cú pháp `recovery_target_time`

- **Triệu chứng:** Dựng xong máy khôi phục PITR nhưng mở bảng lên vẫn thấy dữ liệu đã bị xoá y hệt trên Primary.
- **Nguyên nhân:** Tham số `recovery_target_time` bị thiếu nháy đơn hoặc đặt sai file nên PostgreSQL âm thầm phát lại tới hết chuỗi WAL hiện có.
- **Cách phát hiện:** Soi file log PostgreSQL lúc khởi động không thấy dòng `starting point-in-time recovery to ...`.
- **Cách sửa:** Luôn khôi phục ra máy mới, ghi múi giờ tường minh (`+00` / `+07`), đọc kỹ log xác nhận điểm dừng trước khi xử lý dữ liệu.

### 4.5 Khôi phục từ `pg_dump` nhưng quên `globals` và cấu hình cụm

- **Triệu chứng:** Nạp xong toàn bộ 100 GB dữ liệu từ `pg_dump` vào server mới, bật Spring Boot lên thì báo `FATAL: role "order_svc" does not exist` hoặc `permission denied`.
- **Nguyên nhân:** `pg_dump` chỉ xuất bên trong 1 database; Role, User, mật khẩu và Tablespace nằm ở cấp cluster.
- **Cách phát hiện:** Diễn tập khôi phục từ đầu lên một container PostgreSQL hoàn toàn trống.
- **Cách sửa:** Chạy kèm `pg_dumpall --globals-only -f globals.sql` trong mọi lịch trình Logical Backup và lưu cấu hình server (`postgresql.conf`, `pg_hba.conf`) trong mã nguồn IaC.

:::pitfall Lưu Backup chung máy, chung vùng hoặc chung tài khoản cloud với Production
Nếu file backup nằm ngay trên ổ đĩa thứ hai của máy database, hoặc chung một tài khoản AWS với hạ tầng production, một sự cố mất vùng (region outage), thao tác xoá nhầm account, hay tấn công ransomware chiếm quyền admin sẽ quét sạch **cả database lẫn toàn bộ backup cùng lúc**. Luôn đẩy ít nhất 1 bản sang tài khoản cloud tách biệt ở region khác và bật cơ chế chống xoá (S3 Object Lock).
:::

## 5. Trade-off, so sánh và khi nào không dùng

Mỗi chiến lược backup đánh đổi giữa **RPO**, **RTO**, **chi phí lưu trữ** và **độ phức tạp vận hành**:

| Phương án | RPO đạt được | RTO với DB lớn (> 100 GB) | Khôi phục lẻ 1 bảng | Phù hợp nhất khi |
|---|---|---|---|---|
| **`pg_dump` hằng đêm (+ globals)** | Tới 24 giờ | Chậm (nhiều giờ dựng lại index) | Rất dễ (`pg_restore -t`) | DB nhỏ (< vài chục GB), dữ liệu chấp nhận mất 1 ngày, nâng cấp major version |
| **`pg_basebackup` + WAL Archive (pgBackRest)** | ~`archive_timeout` (vài chục giây–1 phút) | Trung bình (phụ thuộc kích thước & lượng WAL) | Phải dựng PITR cả cluster ra máy tạm | **Tiêu chuẩn mặc định** cho mọi hệ thống production OLTP |
| **+ Incremental / Differential (PG 17 / pgBackRest)** | ~1 phút | Nhanh hơn rõ rệt | Dựng ra máy tạm | Database lớn (vài trăm GB – hàng TB) cần RTO chặt |
| **Delayed Replica (`1h`)** | Theo giây | Rất nhanh (vài phút trong cửa sổ 1h) | Đọc trực tiếp sau khi pause replay | Lớp bổ sung cứu nhanh lỗi xoá nhầm (KHÔNG thay thế Backup) |
| **Cloud Managed (RDS / Cloud SQL)** | Vài phút (tự động WAL) | Phụ thuộc kích thước snapshot | Dựng ra instance mới rồi copy | Đội nhỏ không muốn tự quản trị hạ tầng backup (nhưng **vẫn phải diễn tập!**) |

**Khi nào `pg_dump` đơn giản là đủ (không cần tự dựng pgBackRest + PITR phức tạp):**
- Database nội bộ hoặc môi trường staging nhỏ (< 10 GB), nghiệp vụ chấp nhận mất tối đa dữ liệu trong ngày (RPO 24 giờ).
- Hệ thống đã chạy trên dịch vụ Cloud Managed (AWS RDS, Google Cloud SQL) có sẵn PITR tự động — lúc đó bạn chỉ cần bật backup retention dài ngày, bật cross-region copy và dùng thêm `pg_dump` khi cần xuất nhanh từng bảng hoặc chuyển đổi phiên bản.

Cây quyết định nhanh khi thiết kế chiến lược Backup cho dự án:

```text
Thiết kế Backup cho database mới?
  |-- Bước 1: Chốt RPO và RTO với nghiệp vụ trước!
  |-- DB nhỏ (< 20 GB) & chấp nhận RPO 24h?
  |     -> pg_dump (-Fc) đêm + --globals-only + test restore
  +-- RPO tính bằng phút (OLTP / tài chính / đơn hàng)?
        |-- Cloud Managed? -> Bật PITR + Cross-Region + diễn tập
        +-- Tự vận hành?   -> pgBackRest/WAL-G (Full + Incremental
                              + WAL Archive archive_timeout=60s)
                              + S3 Object Lock (account/region riêng)
                              + Delayed Replica 1h (DB lớn, RTO gấp)
```

## 6. Checklist áp dụng và Review chiến lược Backup

Dùng 6 điểm kiểm tra này trước khi đưa một hệ thống PostgreSQL mới lên production:

- **Đã chốt RPO và RTO thành văn bản chưa?** Kiểm tra `archive_timeout` và chu kỳ full/incremental backup có đáp ứng đúng con số đã cam kết không.
- **Có tách biệt nơi lưu backup theo nguyên tắc 3-2-1 không?** Xác nhận có ít nhất 1 bản ở tài khoản cloud / region khác, có mã hoá và bật chống xoá (Object Lock).
- **Đã bật alert cho `pg_stat_archiver.failed_count`, `since_last_archive` và dung lượng `pg_wal` chưa?** Tuyệt đối không để `archive_command` lỗi âm thầm làm đầy đĩa Primary.
- **Nếu dùng `pg_dump`, đã sao lưu kèm `pg_dumpall --globals-only` chưa?** Đảm bảo không thiếu role và phân quyền khi khôi phục lên máy trống.
- **Runbook khôi phục đã có bước tạo `pg_create_restore_point` trước migration rủi ro và bước kiểm tra log `starting point-in-time recovery to` chưa?**
- **Đã có lịch diễn tập khôi phục tự động định kỳ (hằng tháng) và đo RTO thật chưa?**

## 7. Góc phỏng vấn

:::interview "Hệ thống đã có 2 Read Replica rồi, còn cần Backup không? Nếu có người chạy nhầm `DELETE` thiếu `WHERE` lúc 14:05 thì khôi phục thế nào?"
Trả lời đi thẳng vào bản chất phân biệt High Availability với Backup, rồi trình bày quy trình PITR thực chiến:

1. **Replica KHÔNG thay được Backup:** Streaming Replication sao chép mọi bản ghi WAL sang Replica chỉ trong vài mili giây — kể cả câu `DELETE` hay `DROP TABLE` nhầm. Replica chống **hỏng phần cứng**, còn Backup chống **lỗi con người, bug ứng dụng và thảm hoạ toàn cục**.
2. **Cơ chế khôi phục bằng PITR:** Kết hợp bản **Base Backup** gần nhất trước sự cố + chuỗi **WAL Archive** liên tục. Dựng lên một **máy chủ mới** (không đè lên Primary), cấu hình `restore_command`, `recovery_target_time = '14:04:55+07'` (có múi giờ tường minh), tạo `recovery.signal` rồi khởi động. PostgreSQL phát lại WAL và dừng ngay trước commit của transaction xoá, rồi promote lên **Timeline mới**.
3. **Cách đưa dữ liệu về Primary không làm mất giao dịch mới:** Không chuyển cả ứng dụng sang máy PITR (vì sẽ mất sạch các đơn hàng hợp lệ phát sinh sau 14:05). Thay vào đó, trích riêng các dòng bị xoá (và bảng con bị `ON DELETE CASCADE`) từ máy khôi phục rồi chèn lại về Primary bằng `\copy` hoặc `postgres_fdw`.
4. **Kiểm chứng bắt buộc:** Soi log xác nhận có dòng `starting point-in-time recovery to ...` (thiếu dòng này là PostgreSQL đã chạy tới cuối WAL và xoá luôn dữ liệu).

**Follow-up hay gặp:**
- *"Replica trễ (`recovery_min_apply_delay = '1h'`) giúp ích gì và vì sao nó vẫn không thay được Backup?"* → Nếu phát hiện xoá nhầm trong vòng 1 giờ, bạn chỉ cần gọi `pg_wal_replay_pause()` trên replica trễ và đọc thẳng dữ liệu trước sự cố trong vài phút (rút ngắn RTO cực mạnh). Tuy nhiên nó vẫn không thay được backup vì chỉ cứu được trong cửa sổ 1 giờ và thường nằm cùng vùng/tài khoản cloud với Primary.
- *"Timeline trong PostgreSQL là gì và xuất hiện khi nào?"* → Timeline là số định danh nhánh lịch sử WAL, tăng lên (1 → 2) mỗi khi bạn hoàn tất khôi phục PITR hoặc promote một Replica. Nhờ gắn số Timeline vào tên file WAL và file `.history`, WAL mới phát sinh sau khi khôi phục không bao giờ ghi đè hay lẫn lộn với nhánh WAL cũ.

**Bị trừ điểm:** Trả lời "failover sang Replica để chữa lệnh xoá nhầm", hoặc khuyên chuyển thẳng toàn bộ traffic ứng dụng sang máy khôi phục PITR mà không xét dữ liệu phát sinh sau thời điểm sự cố.
:::

:::interview "`pg_dump` và `pg_basebackup` khác nhau thế nào? RPO và RTO ảnh hưởng ra sao đến thiết kế Backup?"
- **Logical Backup (`pg_dump` / `pg_restore`):** Xuất cấu trúc và dữ liệu của **1 database** tại đúng khoảnh khắc chạy lệnh (nhờ snapshot, không chặn ghi). Ưu điểm: khôi phục lẻ từng bảng (`-t`), chạy song song (`-j`), khôi phục được sang major version mới hơn. Nhược điểm: không hỗ trợ PITR (RPO = chu kỳ chạy dump), không bao gồm Role cấp cluster (phải chạy kèm `pg_dumpall --globals-only`), và restore rất chậm với DB hàng trăm GB vì phải xây lại toàn bộ index.
- **Physical Backup (`pg_basebackup` + WAL Archive):** Chụp thẳng file page vật lý của **toàn bộ cluster** (gồm mọi DB và Role; từ PG 17+ hỗ trợ `--incremental`). Bắt buộc cùng major version, nhưng kết hợp với chuỗi WAL Archive cho phép **PITR về bất kỳ giây nào**, và khôi phục dữ liệu lớn nhanh hơn nhiều (thực tế dùng pgBackRest / WAL-G).
- **RPO & RTO:** **RPO** (lượng dữ liệu tối đa chấp nhận mất) quyết định **tần suất sao lưu** (dump đêm → RPO 24h; WAL archive với `archive_timeout = 60s` → RPO ~1 phút). **RTO** (thời gian tối đa dựng lại hệ thống) quyết định **phương pháp khôi phục** (incremental backup, vị trí kho backup, delayed replica) và chỉ có ý nghĩa khi được đo bằng **diễn tập khôi phục định kỳ**.

**Follow-up hay gặp:**
- *"Giám sát WAL Archive thế nào để không bị mất chuỗi PITR hay đầy đĩa âm thầm?"* → Đặt alert trên view `pg_stat_archiver` (cảnh báo ngay khi `failed_count` tăng hoặc `now() - last_archived_time > 2 * archive_timeout`) và theo dõi dung lượng thư mục `pg_wal` qua `pg_ls_waldir()`.
- *"Vì sao nói một bản backup chưa từng khôi phục thử chỉ là một giả định?"* → Cron job có thể ghi file 0 byte khi đầy đĩa, hổng 1 segment WAL giữa chừng, thiếu file `globals.sql`, hoặc tốc độ tải từ S3 khác region làm RTO thực tế gấp 3 lần con số trên giấy — tất cả chỉ lộ ra khi diễn tập restore lên một máy trống hoàn toàn.

**Bị trừ điểm:** Khẳng định "`pg_dump` hằng ngày là đủ cho mọi production" mà không hỏi yêu cầu RPO/RTO của nghiệp vụ, hoặc quên mất `pg_dump` không chứa Role cấp cluster.
:::

## Key takeaways

- Read Replica bảo vệ khỏi hỏng phần cứng, KHÔNG phải Backup: lệnh `DELETE` nhầm được nhân bản trong vài ms và chỉ có Backup + WAL Archive (PITR) mới cứu được.
- Logical Backup (`pg_dump`) hợp cho DB nhỏ, khôi phục từng bảng hoặc nâng version, nhưng không có PITR, restore DB lớn chậm và phải kèm `--globals-only`.
- Physical Backup (`pg_basebackup` + WAL Archive qua pgBackRest/WAL-G) chụp cả cluster và cho phép PITR về bất kỳ mốc thời gian hoặc restore point đặt tên nào.
- Chạy PITR: luôn khôi phục ra máy mới, ghi rõ múi giờ, soi log dòng `starting point-in-time recovery to`, và trích riêng dòng mất về Primary thay vì đổi app.
- RPO quyết định tần suất (`archive_timeout`), RTO quyết định cách khôi phục (incremental backup, delayed replica); luôn tuân thủ 3-2-1 kèm S3 Object Lock.
- Giám sát `pg_stat_archiver` và dung lượng `pg_wal` để tránh archive chết âm thầm, đồng thời diễn tập restore tự động hằng tháng để đo RTO thật.
