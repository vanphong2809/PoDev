---
id: art-database-backup-restore
slug: database-backup-restore
title: "Backup và khôi phục PostgreSQL: pg_dump, base backup, WAL và PITR"
summary: "Backup logic với pg_dump và backup vật lý với pg_basebackup cộng WAL archive; khôi phục về một thời điểm trước sự cố (PITR); RPO, RTO, diễn tập khôi phục. Quy trình đã chạy thật trên PostgreSQL 17."
topic: database
subtopic: "Operations"
level: basic
readTimeMin: 29
tags: [database, backup, restore, pitr, wal, pg-dump, postgresql]
updatedAt: 2026-12-06
relatedQuestions: [q-database-47, q-database-48]
relatedArticles: [database-replication, database-transactions-acid, database-users-permissions]
---

Backup chỉ có giá trị ở lần khôi phục, và phần lớn đội chỉ biết backup của mình có dùng được không vào đúng ngày tệ nhất. Một lệnh `DELETE` thiếu `WHERE` lúc 14:05 không được replica cứu (replica chép luôn lệnh xoá trong vài mili giây); thứ cứu được là khả năng đưa database về **14:04**. Bài này đi qua hai loại backup của PostgreSQL, cơ chế WAL cho phép khôi phục về một thời điểm bất kỳ (PITR), và cách đặt mục tiêu RPO, RTO cho ShopNow. Toàn bộ quy trình, kể cả một lần khôi phục **sai** đáng nhớ, đã chạy thật trên PostgreSQL 17 trong Docker.

## 1. Tổng quan: backup và khôi phục là gì

Mục này trả lời: backup bảo vệ trước những sự cố nào, có những loại nào, và các con số cần đặt ra trước khi chọn công cụ.

### 1.1 Vấn đề cần giải quyết

**ShopNow** từng tin rằng "có replica là an toàn", cho tới các sự cố sau:

- **Xoá nhầm dữ liệu.** Một script dọn dữ liệu chạy `DELETE FROM orders WHERE created_at < ...` với điều kiện sai, xoá 1.400 đơn của tháng hiện tại. Replica nhận và áp dụng lệnh xoá ngay lập tức; failover sang replica không giúp gì.
- **Backup hằng đêm không khôi phục được.** Khi cần, đội phát hiện file `pg_dump` ba tuần gần nhất có kích thước 0 byte vì ổ đĩa đích đầy; job không báo lỗi.
- **Khôi phục mất quá lâu.** Bản dump 200 GB khôi phục tuần tự mất 9 tiếng; trong thời gian đó cửa hàng đóng cửa.
- **Mất dữ liệu cả ngày.** Backup duy nhất là bản dump lúc 2 giờ sáng; sự cố lúc 17 giờ làm mất 15 tiếng đơn hàng.
- **WAL archive âm thầm thất bại.** `archive_command` lỗi quyền ghi; WAL dồn lại trong `pg_wal` tới khi đầy đĩa và database dừng.
- **Khôi phục thiếu quyền và cài đặt.** Bản dump của một database khôi phục xong nhưng ứng dụng không đăng nhập được, vì role và quyền nằm ở cấp cluster, không có trong dump.

### 1.2 Backup là gì, các loại backup

**Backup** là bản sao dữ liệu đủ để **dựng lại** database ở một trạng thái đã biết, **độc lập** với hệ thống đang chạy (khác máy, khác vùng, khác tài khoản). PostgreSQL có hai họ:

| | Backup logic (`pg_dump`) | Backup vật lý (`pg_basebackup` + WAL) |
|---|---|---|
| Nội dung | Lệnh SQL / dữ liệu để dựng lại đối tượng | Bản sao file dữ liệu của cả cluster |
| Phạm vi | Một database, một bảng, một schema | Cả cluster (mọi database) |
| Khôi phục về | Đúng thời điểm chạy dump | **Bất kỳ thời điểm nào** có WAL (PITR) |
| Khác phiên bản | Khôi phục được sang phiên bản mới hơn | Cùng phiên bản chính |
| Tốc độ với dữ liệu lớn | Chậm (phải tạo lại index) | Nhanh (chép file) |

**Replica không phải backup.** Replica chép mọi thay đổi, kể cả thay đổi sai, gần như ngay lập tức. Nó bảo vệ trước **hỏng máy**, không bảo vệ trước **lỗi của con người hoặc ứng dụng**.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc giữ một cuốn sổ cái kế toán. Backup logic giống bản photo toàn bộ sổ vào cuối ngày: đọc được ở bất cứ đâu, nhưng chỉ phản ánh cuối ngày. Backup vật lý cộng WAL giống bản photo đầu tháng cộng **cuốn nhật ký ghi từng bút toán theo giờ**: lấy bản photo đầu tháng rồi chép lại từng bút toán tới đúng 14:04, bạn có sổ cái lúc 14:04. Replica giống một nhân viên chép theo sổ cái theo thời gian thực: viết sai ở sổ chính thì sổ chép cũng sai ngay.

Phép so sánh đúng ở chỗ: PITR là "bản chụp cơ sở + nhật ký thay đổi". Nó thiếu một điểm: nhật ký (WAL) chỉ có ích nếu **liền mạch** từ bản chụp tới thời điểm cần; mất một đoạn WAL là không đi qua được đoạn đó.

**Vị trí trong hệ thống.**

```text
 PostgreSQL primary ──WAL stream──▶ Replica           (sẵn sàng cao: hỏng máy → failover; KHÔNG chống xoá nhầm)
        │
        ├── archive_command ──▶ Kho WAL (S3 / máy khác)      mỗi đoạn WAL 16 MB, liên tục
        ├── pg_basebackup hằng ngày ──▶ Kho backup           bản chụp vật lý cả cluster
        └── pg_dump hằng ngày (tuỳ chọn) ──▶ Kho backup      từng database, khôi phục từng bảng, chuyển phiên bản
 Khôi phục PITR = base backup gần nhất trước thời điểm T + phát lại WAL từ đó tới T
```

### 1.3 Dùng để làm gì

- **Khôi phục sau lỗi con người hoặc ứng dụng**: xoá nhầm, migration hỏng, bug ghi sai dữ liệu.
- **Khôi phục sau mất toàn bộ hệ thống**: mất vùng, mất tài khoản cloud, ransomware.
- **Lấy lại một phần dữ liệu**: khôi phục sang máy khác rồi chép lại những dòng bị xoá.
- **Tạo môi trường mới**: dựng staging từ dữ liệu production (đã ẩn danh).
- **Tuân thủ**: giữ dữ liệu theo yêu cầu pháp lý trong thời gian quy định.

### 1.4 RPO và RTO: đặt mục tiêu trước khi chọn công cụ

| Mục tiêu | Câu hỏi | Ví dụ ShopNow |
|---|---|---|
| **RPO** (Recovery Point Objective) | Chấp nhận mất tối đa bao nhiêu dữ liệu? | 5 phút đơn hàng |
| **RTO** (Recovery Time Objective) | Chấp nhận ngừng dịch vụ tối đa bao lâu? | 1 giờ |

RPO quyết định **tần suất** backup: dump hằng đêm cho RPO tới 24 giờ; WAL archive liên tục với `archive_timeout = 60s` cho RPO khoảng 1 phút. RTO quyết định **cách** khôi phục: dump 200 GB mất nhiều giờ; base backup vật lý cộng WAL thường nhanh hơn nhiều, và có sẵn replica trễ (delayed replica) còn nhanh hơn nữa.

**Khi nào backup đơn giản là đủ:** database nhỏ (vài GB), dữ liệu có thể tạo lại, chấp nhận mất một ngày: `pg_dump` hằng đêm, có kiểm tra khôi phục, là đủ. Dịch vụ cloud quản lý (RDS, Cloud SQL) đã làm PITR sẵn; việc của đội là biết cách dùng và diễn tập.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid) (phần WAL và durability). Bài [Replication](database-replication) giải thích vì sao replica không thay được backup.

- **Mục 2**: thuật ngữ và mô hình "bản chụp + nhật ký".
- **Mục 3**: WAL, `pg_dump` và `pg_restore`, `pg_basebackup`, WAL archive, khôi phục PITR từng bước, lần khôi phục sai, giữ backup và kiểm tra.
- **Mục 4**: phương án backup của ShopNow, xử lý sự cố xoá nhầm, khôi phục một bảng, giám sát, diễn tập, MySQL.
- **Mục 5–6**: các bẫy và lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom thuật ngữ và mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **WAL** | Write-Ahead Log: nhật ký mọi thay đổi, ghi trước khi sửa file dữ liệu | File 16 MB trong `pg_wal` |
| **WAL segment** | Một file WAL, mặc định 16 MB | `000000010000000000000005` |
| **WAL archive** | Bản sao các WAL segment đã đầy, chép ra kho riêng | `archive_command` |
| **Base backup** | Bản chụp vật lý cả cluster, điểm xuất phát của PITR | `pg_basebackup` |
| **PITR** | Point-In-Time Recovery: khôi phục về một thời điểm cụ thể | Về 14:04 |
| **recovery target** | Điểm dừng phát lại WAL | `recovery_target_time` |
| **Timeline** | Nhánh lịch sử mới sau mỗi lần khôi phục và promote | Timeline 2 |
| **Logical dump** | Xuất đối tượng và dữ liệu dạng SQL hoặc định dạng riêng | `pg_dump -Fc` |
| **RPO / RTO** | Lượng dữ liệu tối đa được mất / thời gian ngừng tối đa | 5 phút / 1 giờ |

**Mô hình tư duy: một backup chưa từng được khôi phục thử là một giả định, không phải một backup.**

```text
 Backup có ích = (bản chụp cơ sở) + (WAL liền mạch tới thời điểm cần) + (quy trình khôi phục đã diễn tập)
 Thiếu bản chụp      → không có điểm xuất phát
 Thiếu một đoạn WAL  → chỉ khôi phục được tới trước chỗ thiếu
 Chưa diễn tập       → không biết RTO thật, không biết backup có hỏng không
 Thêm: lưu ở nơi khác (khác vùng, khác tài khoản), mã hoá, có thời hạn giữ
```

## 3. Cơ chế hoạt động

Mục này đi qua từng thành phần với quy trình đã chạy trên PostgreSQL 17 (image `postgres:17` trong Docker).

### 3.1 WAL: nền tảng của khôi phục

Mọi thay đổi trong PostgreSQL được ghi vào **WAL** trước, rồi mới sửa trang dữ liệu trong bộ nhớ; trang được ghi xuống file dữ liệu sau, ở checkpoint. Khi commit, PostgreSQL chỉ cần đảm bảo bản ghi WAL đã xuống đĩa. Nếu server sập, lúc khởi động lại nó phát lại WAL từ checkpoint gần nhất để đưa file dữ liệu về trạng thái nhất quán (crash recovery).

PITR dùng đúng cơ chế đó, kéo dài ra: lấy một bản chụp file dữ liệu (base backup) rồi phát lại WAL từ thời điểm chụp tới thời điểm mong muốn. Điều kiện: phải giữ **mọi** WAL segment từ lúc chụp. Mặc định PostgreSQL tái sử dụng hoặc xoá WAL sau checkpoint, nên cần **WAL archiving** để chép từng segment ra kho riêng trước khi bị xoá.

`wal_level` phải là `replica` (mặc định) hoặc `logical`; `minimal` không đủ thông tin để PITR.

**Hệ quả thực tế:** PITR = base backup + WAL archive liền mạch; không có archive thì chỉ khôi phục được về đúng lúc chụp.

### 3.2 pg_dump và pg_restore

`pg_dump` xuất một database thành bản dump nhất quán (dùng một snapshot, không chặn ghi):

```bash
pg_dump -h db -U backup -d shop -Fc -f shop_2026-12-06.dump        # định dạng custom, nén
pg_dump -h db -U backup -d shop -Fd -j 4 -f shop_dir/               # định dạng thư mục, 4 luồng
pg_dumpall -h db -U postgres --globals-only -f globals.sql          # role, tablespace: cấp cluster
```

Định dạng custom (`-Fc`) hoặc thư mục (`-Fd`) cho phép khôi phục **chọn lọc** và **song song**. Đã chạy: bản dump `-Fc` của database thử nghiệm (2.199 byte); `pg_restore -l` liệt kê mục lục gồm `TABLE`, `TABLE DATA`, `CONSTRAINT`; `pg_restore -j 2 -d restored_db` khôi phục vào database mới với hai luồng.

```bash
pg_restore -l shop.dump > toc.txt                                  # xem mục lục
pg_restore -d shop_restore -j 8 shop.dump                          # khôi phục song song
pg_restore -d shop_restore -t orders --data-only shop.dump         # chỉ dữ liệu một bảng
```

Hai giới hạn quan trọng:

- **Dump chỉ phản ánh đúng thời điểm chạy.** Đã thử: bản dump chạy **sau** sự cố xoá chứa đúng 100 dòng còn lại; không có cách nào lấy lại 1.400 dòng đã xoá từ nó. RPO của dump hằng đêm là tới 24 giờ.
- **Role và quyền không nằm trong dump của một database.** Phải dump riêng bằng `pg_dumpall --globals-only`: sự cố "khôi phục thiếu quyền".

Khôi phục dump lớn chậm vì phải chèn lại dữ liệu và **tạo lại mọi index**; `-j` giúp song song hoá theo bảng và index.

**Hệ quả thực tế:** `pg_dump` hợp cho database nhỏ, khôi phục từng bảng, chuyển phiên bản chính; luôn dump kèm globals.

### 3.3 Bật WAL archive

Cấu hình trong `postgresql.conf` (đổi `archive_mode` cần khởi động lại):

```ini
wal_level = replica
archive_mode = on
archive_command = 'test ! -f /archive/%f && cp %p /archive/%f'
archive_timeout = 60          # ép chuyển segment mỗi 60 giây dù chưa đầy (thí nghiệm dùng 10)
```

- `%p` là đường dẫn file WAL, `%f` là tên file. `test ! -f` không ghi đè file đã có: một nguyên tắc an toàn quan trọng.
- `archive_command` phải trả mã 0 **chỉ khi** file đã được lưu an toàn; trả lỗi thì PostgreSQL giữ segment và thử lại.
- `archive_timeout` giới hạn RPO khi tải thấp: không có nó, segment 16 MB có thể mất hàng giờ mới đầy. Đổi lại, mỗi lần chuyển tạo một file 16 MB (phần lớn trống, nén rất tốt).

Trong thí nghiệm, thư mục archive sau vài phút có các file `000000010000000000000001` tới `...05`, mỗi file 16.777.216 byte, cùng file `...03.00000028.backup` đánh dấu điểm base backup. View `pg_stat_archiver` cho `archived_count`, `failed_count`, `last_failed_wal`: lần chạy thử có `failed_count = 1` ở segment đầu tiên do quyền thư mục chưa đúng, PostgreSQL tự thử lại thành công sau khi sửa. Nếu lỗi kéo dài, WAL dồn trong `pg_wal` tới đầy đĩa: sự cố "archive âm thầm thất bại".

Thực tế không dùng `cp` mà dùng công cụ chuyên dụng: **pgBackRest**, **WAL-G**, **Barman**; chúng nén, mã hoá, đẩy lên S3, kiểm tra toàn vẹn, quản lý thời hạn giữ.

**Hệ quả thực tế:** bật archive và giám sát `failed_count` ngay từ ngày đầu; dùng công cụ chuyên dụng thay vì script tự viết.

### 3.4 Base backup với pg_basebackup

```bash
pg_basebackup -h db -U replicator -D /backup/base -Ft -z -X stream -c fast -P
```

- `-Ft -z`: định dạng tar nén. `-X stream`: đồng thời stream WAL cần thiết trong lúc chụp, để bản backup tự đủ để khởi động.
- `-c fast`: yêu cầu checkpoint ngay thay vì chờ.

Đã chạy: kết quả gồm `base.tar.gz` (3,09 MB), `pg_wal.tar.gz` và `backup_manifest` (danh sách file kèm checksum; `pg_verifybackup` dùng nó để kiểm tra bản backup không hỏng). Base backup chụp **cả cluster** khi database vẫn đang nhận ghi: file dữ liệu có thể không nhất quán tại một thời điểm, và chính WAL đi kèm sẽ sửa điều đó khi khôi phục.

PostgreSQL 17 có thêm **backup tăng dần** (`pg_basebackup --incremental` dựa trên manifest của lần trước, cần `summarize_wal = on`), ghép lại bằng `pg_combinebackup`: giảm thời gian và dung lượng cho database lớn.

**Hệ quả thực tế:** base backup định kỳ (hằng ngày hoặc hằng tuần) giới hạn lượng WAL phải phát lại khi khôi phục, tức giới hạn RTO.

### 3.5 Khôi phục về một thời điểm (PITR)

Kịch bản đã chạy: bảng có 1.500 đơn; ghi lại thời điểm T; sau đó một lệnh `DELETE ... WHERE id > 100` xoá 1.400 dòng, còn 100. Mục tiêu: dựng database về **T**, trước lệnh xoá.

Các bước trên một máy (container) mới, không đụng vào primary:

```bash
# 1. Giải nén base backup vào thư mục dữ liệu trống
tar -xzf base.tar.gz   -C $PGDATA
tar -xzf pg_wal.tar.gz -C $PGDATA/pg_wal

# 2. Cấu hình khôi phục (postgresql.auto.conf hoặc postgresql.conf)
cat >> $PGDATA/postgresql.auto.conf <<EOF
restore_command = 'cp /pitr/archive/%f %p'
recovery_target_time = '2026-12-06 06:26:30.871676+00'
recovery_target_action = 'promote'
EOF

# 3. Báo cho PostgreSQL rằng đây là khôi phục từ archive
touch $PGDATA/recovery.signal

# 4. Khởi động
pg_ctl -D $PGDATA start
```

Log khi khởi động (rút gọn từ lần chạy thật):

```text
LOG:  starting backup recovery with redo LSN 0/3000028 ... on timeline ID 1
LOG:  restored log file "000000010000000000000003" from archive
LOG:  starting point-in-time recovery to 2026-12-06 06:26:30.871676+00
LOG:  restored log file "000000010000000000000004" from archive
LOG:  consistent recovery state reached at 0/3000120
LOG:  restored log file "000000010000000000000005" from archive
LOG:  recovery stopping before commit of transaction 741, time 2026-12-06 06:26:32.960672+00
LOG:  archive recovery complete
```

PostgreSQL phát lại WAL từ base backup, và dừng **trước commit của transaction 741**, chính là lệnh `DELETE`, vì nó commit sau T. Truy vấn trên máy khôi phục: **1.500 dòng**. Sau `promote`, máy chuyển sang **timeline 2** (log có dòng tìm file `00000002.history`) và nhận ghi; các WAL của timeline mới không lẫn với timeline cũ.

Các loại điểm dừng khác: `recovery_target_xid` (theo id transaction), `recovery_target_lsn`, `recovery_target_name` (điểm đặt trước bằng `pg_create_restore_point('before_migration_42')`, rất hữu ích trước migration rủi ro). `recovery_target_inclusive = false` dừng ngay trước transaction ở đúng điểm đó.

**Hệ quả thực tế:** PITR khôi phục ra một máy **mới**; chọn điểm dừng chính xác, kiểm tra dữ liệu, rồi mới quyết định chuyển ứng dụng sang hay chỉ chép lại phần dữ liệu bị mất.

### 3.6 Lần khôi phục sai: phát lại tới cuối WAL

Lần chạy đầu tiên của thí nghiệm **thất bại**, và đó là bài học đáng giá nhất. Thời điểm T được lưu vào file và đọc lại bằng script shell; giá trị `2026-12-06 06:26:30.871676+00` chứa dấu cách, và do cách trích dẫn sai, `recovery_target_time` không được đặt đúng. PostgreSQL không báo lỗi: nó phát lại WAL **tới cuối archive**, bao gồm cả lệnh xoá. Kết quả: database khôi phục chỉ có **100 dòng**, giống hệt trạng thái sau sự cố.

Sửa bằng cách đặt giá trị trong dấu nháy đơn đúng cú pháp và truyền qua biến môi trường thay vì ghép chuỗi trong script; lần chạy thứ hai cho log "starting point-in-time recovery to ..." và 1.500 dòng.

Ba quy tắc rút ra:

1. **Kiểm tra log có dòng `starting point-in-time recovery to <thời điểm>`**. Không có dòng này nghĩa là không có điểm dừng, và khôi phục sẽ đi tới cuối WAL.
2. **Luôn khôi phục ra máy mới** và kiểm tra dữ liệu trước khi làm gì khác. Nếu khôi phục đè lên máy duy nhất, lần sai đầu tiên có thể đã là lần cuối.
3. **Ghi thời điểm có múi giờ tường minh** (`+00` hoặc `+07`). Thời điểm không múi giờ được hiểu theo `TimeZone` của máy khôi phục, có thể khác máy gốc.

**Hệ quả thực tế:** khôi phục là quy trình có thể sai theo những cách im lặng; viết runbook, diễn tập, và đọc log.

### 3.7 Giữ backup và kiểm tra

**Nguyên tắc 3-2-1**: 3 bản sao dữ liệu, trên 2 loại lưu trữ, 1 bản ở nơi khác (khác vùng, khác tài khoản cloud). Thêm vào đó, kho backup nên **không thể sửa xoá** trong thời hạn giữ (S3 Object Lock), để kẻ tấn công chiếm được tài khoản production không xoá được backup.

**Thời hạn giữ**: base backup và WAL đủ cho cửa sổ PITR mong muốn (ví dụ 14 ngày); bản dump hằng tháng giữ lâu hơn cho tuân thủ. Xoá WAL cũ phải xoá theo base backup (không xoá WAL mà base backup còn cần); công cụ như pgBackRest làm việc này tự động.

**Kiểm tra**: kích thước và checksum (`pg_verifybackup`), và quan trọng nhất là **khôi phục thử định kỳ** ra máy riêng, chạy truy vấn kiểm tra số dòng, thời điểm dữ liệu mới nhất. Bản dump 0 byte ba tuần liền ở mục 1.1 sẽ bị phát hiện ngay ở lần khôi phục thử đầu tiên.

Sơ đồ dưới đây theo lần khôi phục PITR đã chạy, từ base backup tới điểm dừng trước lệnh xoá.

```flow
title: Khôi phục PITR về thời điểm T trước lệnh DELETE nhầm
actors: Kỹ sư vận hành, Máy khôi phục, Kho WAL, Kho backup
Kỹ sư vận hành -> Kho backup: lấy base backup gần nhất trước T
Kỹ sư vận hành -> Máy khôi phục: giải nén, đặt restore_command, recovery_target_time = T, tạo recovery.signal
Máy khôi phục -> Kho WAL: restore_command lấy segment ...03, ...04, ...05 theo thứ tự
Máy khôi phục -> Máy khôi phục: phát lại WAL, đạt trạng thái nhất quán | Log ghi starting point-in-time recovery to T.
Máy khôi phục -> Máy khôi phục: gặp commit của transaction 741 (lệnh DELETE) sau T, dừng trước nó
Máy khôi phục --> Kỹ sư vận hành: promote sang timeline 2, bảng có 1.500 dòng
Kỹ sư vận hành -> Máy khôi phục: kiểm tra dữ liệu, chép 1.400 dòng bị xoá về primary hoặc chuyển ứng dụng sang
note: Thiếu recovery_target_time, máy khôi phục phát lại tới cuối WAL và chỉ còn 100 dòng như sau sự cố
```

**Hệ quả thực tế:** backup lưu ở nơi khác, không sửa xoá được, có thời hạn giữ rõ ràng, và được khôi phục thử định kỳ.

## 4. Sử dụng trong thực tế

Mục này dựng phương án backup cho ShopNow và đi qua các tình huống khôi phục.

### 4.1 Phương án backup của ShopNow

Bối cảnh: database đơn hàng 200 GB, RPO 5 phút, RTO 1 giờ, cửa sổ PITR 14 ngày.

| Thành phần | Cấu hình | Phục vụ |
|---|---|---|
| WAL archive | pgBackRest đẩy lên S3 (vùng khác), `archive_timeout = 60` | RPO khoảng 1 phút |
| Full backup | Chủ nhật hằng tuần | Điểm xuất phát |
| Incremental / differential | Hằng ngày | Giảm WAL phải phát lại, giảm RTO |
| Giữ | 14 ngày PITR; bản full hằng tháng giữ 12 tháng | Cửa sổ khôi phục, tuân thủ |
| `pg_dump` | Hằng đêm, chỉ các bảng cấu hình nhỏ | Khôi phục nhanh một bảng |
| `pg_dumpall --globals-only` | Hằng đêm | Role, quyền |
| Bảo vệ | Mã hoá phía client, S3 Object Lock 14 ngày, tài khoản AWS riêng | Chống xoá, ransomware |
| Replica | Một replica đồng bộ cho failover; một replica trễ 1 giờ | Hỏng máy; xoá nhầm phát hiện nhanh |

Replica trễ (`recovery_min_apply_delay = '1h'`) là "lưới an toàn nhanh": nếu phát hiện xoá nhầm trong vòng một giờ, dừng áp dụng WAL trên replica đó (`pg_wal_replay_pause()`), đọc lại dữ liệu trước sự cố mà không cần khôi phục từ backup. Nó không thay được backup (cùng vùng, cùng tài khoản).

### 4.2 Xử lý sự cố xoá nhầm

Bối cảnh: 14:05, script xoá nhầm 1.400 đơn; phát hiện lúc 14:20.

1. **Dừng nguồn gây hại**: tắt job, thu hồi quyền của script.
2. **Xác định thời điểm**: tìm trong log ứng dụng hoặc log PostgreSQL (`log_min_duration_statement`, `log_statement = 'mod'` nếu bật) thời điểm lệnh `DELETE` commit; hoặc dùng `pg_waldump` trên WAL để tìm transaction xoá.
3. **Khôi phục PITR ra máy mới** về thời điểm ngay trước lệnh xoá, như mục 3.5; xác nhận log có dòng "starting point-in-time recovery to".
4. **Quyết định**: thường **không** chuyển toàn bộ ứng dụng sang máy khôi phục, vì sẽ mất các đơn hợp lệ từ 14:05 tới giờ. Thay vào đó, chép riêng các dòng bị xoá về primary:

```bash
# Trên máy khôi phục: xuất đúng những dòng bị xoá
psql -h restore-db -d shop -c "\copy (SELECT * FROM orders WHERE id IN (...danh sách...)) TO 'lost_orders.csv' CSV HEADER"
# Trên primary: nạp vào bảng tạm, kiểm tra, rồi chèn lại
psql -h primary -d shop -c "\copy orders_recovered FROM 'lost_orders.csv' CSV HEADER"
psql -h primary -d shop -c "INSERT INTO orders SELECT * FROM orders_recovered ON CONFLICT (id) DO NOTHING"
```

5. **Hậu kiểm**: các bảng con (`order_items`, `payments`) có bị xoá theo `ON DELETE CASCADE` không; chép lại cùng lúc.

Lưu ý `postgres_fdw` có thể nối trực tiếp máy khôi phục với primary để `INSERT ... SELECT` mà không qua file.

### 4.3 Khôi phục một bảng từ pg_dump

Bối cảnh: bảng cấu hình `shipping_rates` bị ghi đè sai bởi một màn hình quản trị.

```bash
pg_restore -l nightly_config.dump | grep shipping_rates
createdb -h restore-db shop_tmp
pg_restore -h restore-db -d shop_tmp -t shipping_rates nightly_config.dump
psql -h restore-db -d shop_tmp -c "SELECT count(*), max(updated_at) FROM shipping_rates"
```

So sánh với dữ liệu hiện tại, rồi cập nhật lại những dòng cần thiết trên primary trong một transaction. Với bảng nhỏ ít thay đổi, cách này nhanh hơn nhiều so với PITR cả cluster.

### 4.4 Giám sát backup

Bối cảnh: phát hiện sớm backup và archive hỏng.

```sql
-- Archive có đang chạy không?
SELECT archived_count, failed_count, last_archived_wal, last_archived_time,
       last_failed_wal, last_failed_time,
       now() - last_archived_time AS since_last_archive
FROM pg_stat_archiver;

-- WAL có đang dồn lại không?
SELECT count(*) AS wal_files, pg_size_pretty(sum(size)) AS wal_size FROM pg_ls_waldir();
```

Cảnh báo khi: `since_last_archive` vượt 2 lần `archive_timeout`; `failed_count` tăng; dung lượng `pg_wal` tăng liên tục; backup hằng ngày không hoàn tất đúng giờ; kích thước backup giảm bất thường (dấu hiệu bản 0 byte). pgBackRest có lệnh `check` và `info` cho các kiểm tra này.

### 4.5 Diễn tập khôi phục

Bối cảnh: biết RTO thật trước khi cần.

Mỗi tháng, một job tự động:

1. Khôi phục PITR backup mới nhất về "1 giờ trước" ra một máy tạm.
2. Chạy truy vấn kiểm tra: số đơn hàng gần với primary tại thời điểm đó, `max(created_at)` đúng khoảng thời gian, các bảng chính có dữ liệu, `pg_amcheck` không báo lỗi trang.
3. Ghi lại thời gian từng bước: tải backup, phát lại WAL, kiểm tra.
4. Huỷ máy tạm; báo kết quả lên kênh vận hành.

Mỗi quý, diễn tập có người: một kỹ sư chưa từng làm, theo runbook, khôi phục trong giới hạn RTO. Runbook được sửa sau mỗi lần diễn tập. Lần ShopNow diễn tập đầu tiên mất 3 giờ thay vì 1 giờ dự tính, vì tải backup từ vùng khác chậm hơn dự kiến; phương án được sửa (giữ thêm một bản sao gần) trước khi có sự cố thật.

### 4.6 MySQL tương đương

Bối cảnh: một số dịch vụ của ShopNow chạy MySQL.

| PostgreSQL | MySQL 8.4 |
|---|---|
| `pg_dump` | `mysqldump --single-transaction` hoặc MySQL Shell `util.dumpInstance()` (song song) |
| `pg_basebackup` | Percona XtraBackup, MySQL Enterprise Backup, hoặc `CLONE` plugin |
| WAL archive | Binary log (`binlog`), giữ bằng `binlog_expire_logs_seconds`, sao lưu bằng `mysqlbinlog --read-from-remote-server --raw` |
| PITR | Khôi phục backup vật lý, rồi `mysqlbinlog --stop-datetime=... binlog.* \| mysql` |

Nguyên tắc giống hệt: bản chụp cộng nhật ký thay đổi liền mạch, khôi phục ra máy mới, diễn tập định kỳ.

### 4.7 Trước một thay đổi rủi ro

Bối cảnh: tối nay đội chạy migration đổi kiểu cột và backfill trên bảng `orders`; nếu hỏng, cần quay lại nhanh và chính xác.

Trước khi bắt đầu:

```sql
SELECT pg_create_restore_point('before_orders_migration_2026_12_06');
SELECT pg_switch_wal();          -- đẩy segment hiện tại ra archive ngay
```

Nếu migration ghi sai dữ liệu, khôi phục ra máy mới với `recovery_target_name = 'before_orders_migration_2026_12_06'` thay vì phải đoán thời điểm. Kèm theo:

- Kiểm tra backup gần nhất đã hoàn tất và archive không có lỗi (`pg_stat_archiver`) **trước** khi bắt đầu, không phải sau.
- Với bảng nhỏ, chép thêm một bản `CREATE TABLE orders_backup_20261206 AS TABLE orders` để so sánh và hoàn tác nhanh nhất; xoá bảng này sau vài ngày.
- Trên dịch vụ quản lý (RDS, Cloud SQL), tạo snapshot thủ công có tên trước thay đổi; snapshot tự động có thể không trùng thời điểm cần.

Điểm khôi phục có tên biến câu hỏi "lúc đó là mấy giờ mấy phút mấy giây" thành một cái tên đã ghi sẵn trong runbook.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều chỉ lộ ra vào lúc cần khôi phục.

### 5.1 Coi replica là backup

- **Triệu chứng:** xoá nhầm hoặc ghi sai dữ liệu, replica sai theo ngay lập tức.
- **Nguyên nhân:** replica chép mọi thay đổi, kể cả thay đổi sai (mục 1.2).
- **Cách phát hiện:** hỏi "nếu chạy `DELETE` thiếu `WHERE` lúc này, khôi phục bằng gì?".
- **Cách sửa:** base backup + WAL archive; thêm replica trễ cho phát hiện nhanh.

### 5.2 Backup chưa từng khôi phục thử

- **Triệu chứng:** đến lúc cần mới thấy backup rỗng, hỏng, thiếu WAL, hoặc khôi phục mất gấp ba RTO.
- **Nguyên nhân:** job backup "thành công" nhưng không ai kiểm tra kết quả.
- **Cách phát hiện:** diễn tập khôi phục.
- **Cách sửa:** khôi phục tự động hằng tháng có kiểm tra dữ liệu (mục 4.5).

### 5.3 Archive thất bại âm thầm

- **Triệu chứng:** `pg_wal` phình to, cuối cùng đầy đĩa và database dừng; cửa sổ PITR có lỗ hổng.
- **Nguyên nhân:** `archive_command` lỗi (quyền, mạng, kho đầy) và không ai giám sát (mục 3.3).
- **Cách phát hiện:** `pg_stat_archiver.failed_count`, dung lượng `pg_wal`.
- **Cách sửa:** cảnh báo trên các chỉ số này; công cụ chuyên dụng có thử lại và báo lỗi.

### 5.4 Khôi phục không có điểm dừng

- **Triệu chứng:** khôi phục xong dữ liệu vẫn ở trạng thái sau sự cố.
- **Nguyên nhân:** `recovery_target_time` không được đặt hoặc sai cú pháp; PostgreSQL phát lại tới cuối WAL (mục 3.6).
- **Cách phát hiện:** log không có dòng `starting point-in-time recovery to`.
- **Cách sửa:** đọc log; khôi phục ra máy mới; ghi thời điểm có múi giờ, trích dẫn đúng.

### 5.5 Thiếu globals và cấu hình

- **Triệu chứng:** dữ liệu khôi phục xong nhưng ứng dụng không đăng nhập được, thiếu quyền, thiếu extension.
- **Nguyên nhân:** `pg_dump` một database không chứa role, quyền cấp cluster, cấu hình server.
- **Cách phát hiện:** diễn tập khôi phục từ đầu trên máy trống.
- **Cách sửa:** `pg_dumpall --globals-only`; lưu cấu hình server trong mã nguồn (IaC).

:::pitfall Backup nằm cùng chỗ với database
Backup lưu trên cùng máy, cùng vùng, hoặc cùng tài khoản cloud với database sẽ mất cùng lúc với database khi có sự cố vùng, xoá nhầm tài khoản, hoặc kẻ tấn công chiếm quyền. Lưu ít nhất một bản ở vùng khác, tài khoản khác, với khoá chống sửa xoá trong thời hạn giữ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các lựa chọn.

| Cách | RPO | RTO với dữ liệu lớn | Khôi phục từng bảng | Ghi chú |
|---|---|---|---|---|
| `pg_dump` hằng đêm | Tới 24 giờ | Chậm (tạo lại index) | Dễ | Database nhỏ, chuyển phiên bản |
| Base backup + WAL archive | Khoảng `archive_timeout` | Trung bình | Phải khôi phục cả cluster ra máy khác | Mặc định cho production |
| + incremental | Như trên | Nhanh hơn | Như trên | Database lớn |
| Replica trễ | Phút | Rất nhanh trong cửa sổ trễ | Đọc trực tiếp | Bổ sung, không thay backup |
| Dịch vụ quản lý (RDS, Cloud SQL) | Vài phút | Phụ thuộc kích thước | Khôi phục ra instance mới | Vẫn phải diễn tập |

**Cây quyết định nhanh:**

```text
Thiết kế backup cho một database?
├─ Đặt RPO và RTO cùng đội nghiệp vụ trước
├─ Database nhỏ, chấp nhận mất một ngày?   → pg_dump hằng đêm + globals + khôi phục thử
├─ RPO tính bằng phút?                     → WAL archive liên tục (archive_timeout) + base backup định kỳ
├─ Database lớn, RTO chặt?                 → incremental backup, kho backup gần, replica trễ cho xoá nhầm
├─ Lưu ở đâu?                              → khác vùng, khác tài khoản, mã hoá, chống sửa xoá (3-2-1)
└─ Luôn: giám sát archive, diễn tập khôi phục định kỳ, runbook có bước kiểm tra log và dữ liệu
```

## 7. Góc phỏng vấn

Câu hỏi backup thường kiểm tra bạn có phân biệt sẵn sàng cao với khôi phục dữ liệu, và có hiểu PITR không.

:::interview "Database có replica rồi, còn cần backup không? Một lệnh DELETE nhầm thì khôi phục thế nào?"
**Cấu trúc câu trả lời:**

1. Replica bảo vệ trước hỏng máy, không trước lỗi người dùng: lệnh xoá được chép sang replica trong vài mili giây.
2. Cần base backup + WAL archive liên tục; khôi phục PITR ra máy mới với `recovery_target_time` ngay trước lệnh xoá. PostgreSQL phát lại WAL và dừng trước commit của transaction xoá.
3. Thường không chuyển cả ứng dụng sang máy khôi phục (mất dữ liệu hợp lệ sau sự cố) mà chép riêng các dòng bị xoá về primary.
4. Kiểm tra log có dòng "starting point-in-time recovery to"; thiếu nó, khôi phục chạy tới cuối WAL.

**Điểm cộng:** replica trễ cho phát hiện nhanh; RPO/RTO; nguyên tắc 3-2-1; diễn tập khôi phục.

**Câu trả lời bị trừ điểm:** "failover sang replica".
:::

:::interview "pg_dump và pg_basebackup khác nhau thế nào? RPO và RTO là gì?"
**Trả lời:** `pg_dump` là backup logic của một database tại đúng thời điểm chạy: khôi phục được từng bảng, sang phiên bản mới hơn, nhưng chậm với dữ liệu lớn (tạo lại index) và RPO bằng chu kỳ dump; không chứa role (cần `pg_dumpall --globals-only`). `pg_basebackup` là bản chụp vật lý cả cluster; kết hợp WAL archive cho phép khôi phục về bất kỳ thời điểm nào trong cửa sổ giữ WAL. RPO là lượng dữ liệu tối đa được mất, quyết định tần suất (archive_timeout); RTO là thời gian ngừng tối đa, quyết định cách khôi phục (incremental, kho gần) và phải đo bằng diễn tập.

**Câu trả lời bị trừ điểm:** "dump hằng ngày là đủ" mà không nói RPO nghiệp vụ chấp nhận được.
:::

## Key takeaways

- Replica không phải backup: lệnh xoá nhầm được chép sang ngay; cần base backup cộng WAL archive liên tục.
- PITR phát lại WAL từ base backup tới thời điểm chọn và dừng trước commit của lệnh sai: khôi phục thử lấy lại đủ 1.500 dòng.
- Thiếu recovery_target_time, khôi phục chạy tới cuối WAL và chỉ còn 100 dòng; luôn kiểm tra log và khôi phục ra máy mới.
- pg_dump chỉ phản ánh đúng lúc chạy và không chứa role; hợp cho database nhỏ, từng bảng, chuyển phiên bản.
- Đặt RPO, RTO trước; giám sát pg_stat_archiver; lưu backup khác vùng, khác tài khoản, chống sửa xoá.
- Backup chưa từng khôi phục thử chỉ là giả định: diễn tập tự động hằng tháng và đo RTO thật.
