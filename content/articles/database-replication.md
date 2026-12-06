---
id: art-database-replication
slug: database-replication
title: "Replication trong PostgreSQL: đồng bộ, bất đồng bộ, replication lag, read-your-writes và failover"
summary: "Streaming replication hoạt động thế nào, replication đồng bộ và bất đồng bộ đánh đổi gì, vì sao replica chậm hơn primary và cách đảm bảo người dùng thấy dữ liệu vừa ghi, failover và split brain."
topic: database
subtopic: "Replication"
level: advanced
readTimeMin: 26
tags: [replication, streaming-replication, replication-lag, read-your-writes, failover, split-brain, rpo]
updatedAt: 2026-11-13
relatedQuestions: [q-database-27, q-database-28, q-database-06]
relatedArticles: [database-mvcc, database-partitioning-sharding, database-backup-restore]
---

Một database duy nhất là một điểm chết: máy hỏng là hệ thống dừng, và mọi truy vấn đọc dồn vào một chỗ. **Replication** sao chép dữ liệu sang các máy khác để chịu lỗi và chia tải đọc. Nhưng bản sao luôn đi sau bản gốc một chút, và chính khoảng trễ đó gây ra những lỗi khó hiểu: khách vừa đặt hàng xong mở "Đơn của tôi" thì không thấy đơn, hay sau một lần failover thì mất vài giao dịch đã báo thành công. Senior phải chọn được mức đánh đổi giữa độ bền, độ trễ và tính sẵn sàng.

## 1. Tổng quan: replication là gì và tại sao cần

Mục này trả lời: replication giải quyết vấn đề gì, có những kiểu nào, và cái giá của từng kiểu.

### 1.1 Vấn đề cần giải quyết

**ShopNow** chạy PostgreSQL với một primary và hai replica. Ba sự cố trong một quý:

- Khách đặt hàng xong, ứng dụng chuyển sang trang "Đơn của tôi" (đọc từ replica): **đơn vừa đặt không có**. Vài giây sau tải lại thì thấy. Tổng đài nhận hàng trăm cuộc gọi "đơn của tôi bị mất".
- Giờ cao điểm, một báo cáo nặng chạy trên replica làm replica **chậm 40 giây** so với primary; mọi API đọc từ replica trả dữ liệu cũ.
- Primary hỏng ổ đĩa, hệ thống tự chuyển một replica lên làm primary (failover). Mọi thứ chạy lại sau 30 giây, nhưng đối soát phát hiện **12 thanh toán** đã báo thành công cho khách không tồn tại trong database mới (số liệu minh hoạ).

### 1.2 Replication là gì

**Replication** là việc duy trì bản sao dữ liệu của một database (**primary**) trên một hoặc nhiều database khác (**replica**, standby). Trong PostgreSQL, cách phổ biến là **streaming replication**: primary gửi liên tục **WAL** (nhật ký mọi thay đổi, xem bài Transaction và ACID) cho replica; replica **phát lại** WAL để có cùng dữ liệu. Replica có thể nhận truy vấn đọc (**hot standby**) và sẵn sàng được **promote** thành primary khi primary hỏng.

Hai chế độ chính:

- **Bất đồng bộ** (asynchronous, mặc định): primary commit và báo thành công ngay khi WAL được ghi trên disk của **chính nó**; WAL được gửi sang replica sau. Nhanh, nhưng replica có thể đi sau, và nếu primary chết, các commit chưa kịp sang replica bị **mất**.
- **Đồng bộ** (synchronous): primary chỉ báo commit thành công sau khi ít nhất một replica xác nhận đã nhận (hoặc đã ghi xuống disk, hoặc đã áp dụng) WAL đó. Không mất dữ liệu khi primary chết, nhưng mỗi commit chậm thêm một vòng mạng, và replica chậm thì primary chậm theo.

Hình dung một bác sĩ chính (primary) đọc bệnh án cho thư ký ghi lại vào sổ phụ (replica). Đọc xong dặn "ghi đi" rồi chuyển bệnh nhân khác ngay (bất đồng bộ): nhanh, nhưng nếu bác sĩ đột ngột vắng mặt, vài dòng cuối có thể chưa vào sổ phụ. Chờ thư ký xác nhận "đã ghi" mới chuyển bệnh nhân (đồng bộ): chắc chắn, nhưng thư ký chậm thì bác sĩ chậm theo. Phép so sánh dừng ở chỗ: replica không "ghi lại" theo trí nhớ mà phát lại đúng từng dòng nhật ký theo thứ tự.

```text
                    WAL stream
 App --ghi--> Primary =========> Replica 1  <--đọc-- App (báo cáo, danh sách)
                 |   =========> Replica 2  <--đọc--
                 |
           commit: chờ disk của primary (async)
                   hoặc chờ thêm replica xác nhận (sync)
```

### 1.3 Dùng để làm gì

- **Chịu lỗi (high availability)**: primary hỏng thì promote replica, hệ thống chạy lại trong vài chục giây.
- **Chia tải đọc**: truy vấn đọc (danh sách, tìm kiếm, báo cáo) chạy trên replica.
- **Sao lưu và phục hồi theo thời điểm**: WAL được lưu trữ, kết hợp bản sao lưu nền.
- **Dự phòng thảm hoạ**: replica ở vùng (region) khác.

### 1.4 Vì sao chọn kiểu nào (và khi nào không)

| Chế độ | Mất dữ liệu khi primary chết (RPO) | Độ trễ commit | Primary bị ảnh hưởng khi replica chậm/chết | Hợp khi |
|---|---|---|---|---|
| **Bất đồng bộ** | Có thể mất vài commit cuối | Không thêm | Không | Mặc định, đa số dữ liệu |
| **Đồng bộ (1 replica)** | Không (với replica đồng bộ) | Thêm một vòng mạng | Có: primary chờ | Dữ liệu tài chính |
| **Đồng bộ quorum** (`ANY 1 (r1, r2)`) | Không | Thêm một vòng mạng tới replica nhanh nhất | Ít hơn: chỉ cần một trong số replica | Cần RPO = 0 mà vẫn chịu được một replica chậm |

**Khi nào không nên đọc từ replica:** dữ liệu người dùng vừa ghi và mong thấy ngay (read-your-writes), dữ liệu dùng để ra quyết định ghi (kiểm tra số dư trước khi trừ). Những luồng này đọc từ primary.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Transaction và ACID](database-transactions-acid) (WAL) và [MVCC trong PostgreSQL](database-mvcc).

- **Mục 2**: thuật ngữ (WAL, LSN, replication lag, RPO, RTO, split brain...).
- **Mục 3**: WAL đi từ primary sang replica thế nào; vì sao có lag; read-your-writes; failover và mất dữ liệu.
- **Mục 4**: cấu hình đồng bộ/bất đồng bộ, đo lag, định tuyến đọc theo LSN cho ShopNow.
- **Mục 5–6**: các bẫy; bảng chọn chế độ.
- **Mục 7**: vận hành và failover có quản lý.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được chế độ replication theo RPO, xử lý được lỗi "không thấy dữ liệu vừa ghi", và giải thích được rủi ro khi failover.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Primary** | Node nhận ghi | `db-1` |
| **Replica / standby** | Node nhận WAL và phát lại; hot standby nhận đọc | `db-2`, `db-3` |
| **WAL sender / receiver** | Tiến trình gửi WAL trên primary / nhận WAL trên replica | |
| **LSN** | Log Sequence Number: vị trí trong WAL, tăng dần | `0/5A3C1F8` |
| **Replication lag** | Khoảng trễ giữa primary và replica (theo thời gian hoặc theo byte WAL) | 2 giây |
| **`synchronous_commit`** | Mức chờ khi commit: `local`, `remote_write`, `on`, `remote_apply` | `on` |
| **RPO** | Recovery Point Objective: lượng dữ liệu tối đa chấp nhận mất | RPO = 0 với thanh toán |
| **RTO** | Recovery Time Objective: thời gian tối đa để hệ thống chạy lại | 60 giây |
| **Failover / promote** | Đưa replica lên làm primary khi primary hỏng | `pg_promote()` |
| **Split brain** | Hai node cùng nghĩ mình là primary và cùng nhận ghi | Primary cũ sống lại sau failover |
| **Read-your-writes** | Bảo đảm người dùng luôn thấy dữ liệu họ vừa ghi | Thấy đơn vừa đặt |

**Mô hình tư duy:** replica là **primary của vài mili giây (hoặc vài giây) trước**. Mọi quyết định về replication đều quay về câu hỏi: luồng này chấp nhận dữ liệu cũ bao lâu, và chấp nhận mất bao nhiêu dữ liệu khi primary chết?

## 3. Cơ chế hoạt động

Mục này đi theo WAL từ primary sang replica, rồi xem ba tình huống của ShopNow: đọc ngay sau ghi, replica chậm, và failover.

### 3.1 WAL đi từ primary sang replica

1. Transaction trên primary sinh bản ghi WAL; lúc commit, WAL được ghi xuống disk của primary.
2. Tiến trình **WAL sender** đọc WAL mới và gửi qua kết nối tới **WAL receiver** trên replica.
3. Replica **ghi** WAL vào disk của nó.
4. Tiến trình **startup** của replica **phát lại** (replay) WAL: áp dụng thay đổi vào page dữ liệu. Từ lúc này, truy vấn trên replica mới thấy thay đổi.
5. Replica báo lại vị trí đã nhận, đã ghi, đã phát lại (LSN) cho primary.

Với chế độ bất đồng bộ, bước 1 xong là primary báo commit thành công; bước 2–4 diễn ra sau. Với `synchronous_commit = on` và một replica đồng bộ, primary chờ tới bước 3 (WAL đã nằm trên disk replica); với `remote_apply`, chờ tới bước 4 (replica đã phát lại, tức đọc trên replica chắc chắn thấy).

**Replica bắt đầu từ đâu.** Một replica mới được dựng từ **bản sao vật lý** của toàn bộ thư mục dữ liệu primary (`pg_basebackup`), kèm vị trí LSN lúc sao chép. Sau đó nó kết nối tới primary và xin WAL **từ LSN đó trở đi**. Nếu replica mất kết nối một thời gian, khi nối lại nó xin tiếp từ LSN cuối cùng đã nhận. Điều kiện là primary **còn giữ** đoạn WAL đó; WAL cũ được xoá sau mỗi checkpoint, nên cần một trong ba cơ chế:

| Cơ chế | Cách giữ WAL | Rủi ro |
|---|---|---|
| `wal_keep_size` | Luôn giữ tối thiểu một lượng WAL cố định (ví dụ 2 GB) | Replica tụt quá lượng đó thì phải dựng lại từ đầu |
| Replication slot | Primary giữ mọi WAL mà replica gắn với slot chưa nhận | Replica chết lâu: WAL tích tụ tới **đầy disk primary**; giới hạn bằng `max_slot_wal_keep_size` |
| Lưu trữ WAL (`archive_command`) | Mọi đoạn WAL được chép ra kho ngoài (S3...) | Replica tự lấy từ kho qua `restore_command`; cần quản lý dung lượng kho |

**Physical và logical replication.** Cơ chế ở trên là **physical** (streaming): replica nhận WAL ở mức page nên là bản sao **từng byte** của cả cụm: mọi database, mọi bảng, cùng phiên bản PostgreSQL chính, và chỉ đọc. **Logical replication** giải mã WAL thành thay đổi ở mức dòng (`INSERT` dòng này vào bảng kia) và gửi theo từng bảng được chọn qua cặp `PUBLICATION`/`SUBSCRIPTION`. Nó chạy được giữa hai phiên bản chính khác nhau (dùng để nâng cấp gần như không downtime), bên nhận có thể ghi, nhưng không sao chép DDL và giá trị sequence, và mỗi bảng cần khoá chính (hoặc `REPLICA IDENTITY`) để cập nhật đúng dòng. Các công cụ CDC như Debezium dùng chính cơ chế giải mã này.

MySQL replication dựa trên **binlog** (thường ở định dạng `ROW`), không phải redo log; replica đọc binlog qua luồng I/O vào *relay log* rồi áp dụng bằng các luồng SQL (song song được theo cấu hình). Chế độ **semi-synchronous** cho primary chờ ít nhất một replica xác nhận đã **nhận** sự kiện (chưa áp dụng) trước khi trả commit, tương tự `remote_write` của PostgreSQL.

### 3.2 Đọc ngay sau khi ghi: vì sao "đơn biến mất"

Sơ đồ dưới đây chạy lại sự cố đầu tiên: ứng dụng ghi vào primary, rồi đọc ngay từ replica đang trễ.

```flow
title: Khách đặt hàng xong nhưng "Đơn của tôi" không có đơn vừa đặt
actors: App, Primary, Replica
App -> Primary: INSERT order 5001; COMMIT | Ghi đơn hàng vào primary.
Primary --> App: COMMIT thành công | Bất đồng bộ: primary báo thành công ngay khi WAL nằm trên disk của chính nó.
Primary -> Replica: gửi WAL chứa order 5001 | WAL đang trên đường; replica đang phát lại WAL cũ hơn, trễ khoảng 2 giây.
App -> Replica: SELECT * FROM orders WHERE customer_id = 42 | Trang "Đơn của tôi" được định tuyến sang replica để giảm tải primary.
Replica --> App: 12 đơn (chưa có 5001) | Replica chưa phát lại tới WAL của đơn 5001: dữ liệu cũ, không sai về mặt kỹ thuật.
Replica -> Replica: phát lại WAL, giờ đã có order 5001 | Hai giây sau, replica bắt kịp.
note: Người dùng không quan tâm "replica trễ"; họ chỉ thấy đơn vừa đặt biến mất
```

Đây là vi phạm **read-your-writes**: người dùng không thấy chính dữ liệu họ vừa ghi. Cách xử lý ở mục 4.3.

### 3.3 Vì sao replica trễ

Lag có ba nguồn chính:

1. **Mạng**: băng thông hoặc độ trễ giữa primary và replica, đặc biệt khi replica ở vùng khác.
2. **Replica phát lại chậm hơn primary sinh WAL**: replica yếu hơn, disk chậm hơn, hoặc primary vừa chạy một thao tác sinh WAL lớn (tạo index, cập nhật hàng loạt). Phát lại WAL chạy bằng một tiến trình, nên thao tác ghi song song trên primary có thể vượt tốc độ phát lại của replica.
3. **Xung đột với truy vấn trên replica**: VACUUM trên primary xoá phiên bản dòng mà một truy vấn dài trên replica vẫn cần. Replica phải chọn: **dừng phát lại** để truy vấn chạy xong (lag tăng, tối đa `max_standby_streaming_delay`, mặc định 30 giây), hoặc **huỷ truy vấn** (`canceling statement due to conflict with recovery`). Bật `hot_standby_feedback` để replica báo primary đừng xoá các phiên bản đó, đổi lại primary bị giữ dead tuple (bloat, xem bài MVCC).

Báo cáo nặng trên replica ở mục 1.1 rơi vào nguồn thứ ba.

### 3.4 Failover với replication bất đồng bộ: mất dữ liệu

Sơ đồ dưới đây chạy lại sự cố thứ ba: primary chết khi một phần WAL đã commit chưa kịp sang replica.

```flow
title: Failover với replication bất đồng bộ làm mất thanh toán đã báo thành công
actors: App, Primary, Replica, Failover manager
App -> Primary: thanh toán #771; COMMIT | Primary ghi WAL trên disk của mình và báo thành công.
Primary --> App: COMMIT thành công | Khách nhận thông báo "thanh toán thành công".
Primary -x Replica: WAL của #771 chưa kịp gửi | Ổ đĩa primary hỏng đúng lúc này.
Failover manager -> Primary: kiểm tra sức khoẻ: không phản hồi | Sau vài lần kiểm tra thất bại, primary được coi là đã chết.
Failover manager -> Replica: promote thành primary mới | Replica trở thành primary với dữ liệu tới LSN cuối cùng nó đã nhận.
App -> Replica: tiếp tục ghi vào primary mới | Hệ thống chạy lại sau khoảng 30 giây (RTO).
note: Thanh toán #771 không tồn tại trên primary mới: RPO > 0 là cái giá của replication bất đồng bộ
```

Với replication **đồng bộ**, bước "COMMIT thành công" chỉ xảy ra sau khi replica xác nhận đã có WAL, nên promote replica đó không mất #771.

Điều gì xảy ra bên trong khi promote:

1. Replica phát lại nốt WAL đã nhận, rồi **dừng chế độ phục hồi**.
2. Nó chọn một **timeline** mới (số thứ tự lịch sử, từ 1 lên 2) và ghi một file lịch sử cho biết timeline 2 rẽ nhánh từ timeline 1 tại LSN nào.
3. Nó bắt đầu nhận ghi; WAL mới mang số timeline 2.
4. Các replica khác (nếu có) chuyển sang theo primary mới; nhờ file lịch sử, chúng biết đi theo nhánh nào.

Primary cũ, nếu sống lại, có WAL **sau** điểm rẽ nhánh trên timeline 1 (chứa #771). Nó không thể tham gia lại làm replica như cũ vì dữ liệu đã lệch nhánh. Công cụ `pg_rewind` so sánh hai nhánh, chép đè các page đã thay đổi từ primary mới, đưa primary cũ về điểm rẽ nhánh để nó theo primary mới như một replica. Những gì chỉ có trên nhánh cũ (thanh toán #771) bị bỏ đi, nên trước khi rewind nên trích xuất chúng để đối soát thủ công nếu cần.

### 3.5 Split brain

Nguy hiểm hơn mất dữ liệu là **split brain**: primary cũ không thật sự chết (chỉ mất mạng với failover manager), replica được promote, và **hai node cùng nhận ghi**. Dữ liệu tách thành hai nhánh không gộp lại được. Hệ thống failover tử tế phòng tránh bằng:

- **Khoá leader** trong một kho cấu hình phân tán (etcd, Consul, ZooKeeper): chỉ node giữ khoá mới được là primary; mất khoá thì tự hạ xuống (Patroni hoạt động như vậy).
- **Fencing**: chắc chắn primary cũ không nhận ghi nữa (tắt nó, cắt mạng, thu hồi địa chỉ IP ảo) trước khi promote.
- **Ứng dụng kết nối qua một điểm định tuyến** (DNS, proxy, IP ảo) chỉ trỏ tới primary hợp lệ.

Cụ thể với **Patroni** (rút gọn, các giá trị là mặc định):

1. Mỗi node chạy một agent Patroni. Node primary giữ **leader key** trong etcd với thời hạn `ttl = 30` giây, và gia hạn mỗi `loop_wait = 10` giây.
2. Primary không gia hạn được (mất kết nối tới etcd quá `retry_timeout = 10` giây): agent tự **hạ PostgreSQL xuống** chỉ đọc, **trước khi** khoá hết hạn. Đây là phần fencing: lúc khoá hết hạn và replica được bầu, primary cũ đã ngừng nhận ghi.
3. Khoá hết hạn: các replica khoẻ tranh khoá; replica nào có LSN đủ mới (độ trễ không vượt `maximum_lag_on_failover`) và giành được khoá thì promote.
4. Để phòng agent Patroni bị treo mà PostgreSQL vẫn chạy, có thể bật **watchdog** của Linux: agent không "cho ăn" watchdog đúng hạn thì cả máy bị khởi động lại.

Etcd tự nó cần đa số node (3 hoặc 5) để hoạt động; mất đa số etcd thì không ai giữ được leader key và primary tự hạ xuống chỉ đọc. Đó là lựa chọn có chủ đích: thà ngừng ghi còn hơn có hai primary.

### 3.6 Replication không phải là sao lưu

Replica sao chép **mọi** thay đổi gần như tức thì, kể cả thay đổi sai. Một câu `DELETE FROM orders` thiếu `WHERE` trên primary xoá dữ liệu trên mọi replica sau vài mili giây. Bảo vệ khỏi lỗi của con người cần cơ chế khác:

1. **Base backup định kỳ** (hằng ngày) cộng **lưu trữ WAL liên tục**. Muốn khôi phục về thời điểm 14:31:59, ngay trước câu lệnh sai, dựng một cụm mới từ base backup gần nhất rồi phát lại WAL tới mốc đó (`recovery_target_time`). Kỹ thuật này gọi là **PITR** (point-in-time recovery). Công cụ như pgBackRest, Barman, WAL-G tự động hoá việc này.
2. **Replica trễ có chủ đích** (`recovery_min_apply_delay = '1h'`): luôn chậm 1 giờ so với primary, cho phép lấy lại dữ liệu bị xoá nhầm trong vòng một giờ mà không cần khôi phục cả cụm.
3. **Kiểm tra khôi phục định kỳ**: bản sao lưu chưa từng được khôi phục thử thì chưa thể coi là có.

Thời gian PITR tỉ lệ với kích thước database và lượng WAL cần phát lại, nên với database vài TB, RTO của PITR là hàng giờ. Đó là lý do cần cả replication (cho sự cố phần cứng, RTO vài chục giây) lẫn sao lưu (cho lỗi logic, RTO hàng giờ).

## 4. Sử dụng trong thực tế

Phần này cấu hình và vận hành replication cho ShopNow.

### 4.1 Chọn đồng bộ hay bất đồng bộ

ShopNow chạy primary và hai replica cùng vùng. Thanh toán cần RPO = 0; phần lớn dữ liệu khác chấp nhận mất vài giây. Cấu hình quorum: commit chờ **ít nhất một** trong hai replica, để một replica chậm hoặc chết không làm primary dừng.

```text
# postgresql.conf trên primary
synchronous_standby_names = 'ANY 1 (replica_a, replica_b)'
synchronous_commit = on          # mặc định: chờ replica đồng bộ ghi WAL xuống disk
```

`synchronous_commit` đặt được **theo transaction**: luồng không quan trọng (ghi lịch sử xem sản phẩm) có thể dùng mức thấp để không trả giá độ trễ.

```sql
BEGIN;
SET LOCAL synchronous_commit = local;    -- chỉ chờ disk của primary cho transaction này
INSERT INTO product_views (user_id, product_id, viewed_at) VALUES (42, 101, now());
COMMIT;
```

Nếu cả hai replica đều chết, mọi commit dùng mức đồng bộ sẽ **treo**: cần cảnh báo và quy trình xử lý (tạm hạ mức đồng bộ có kiểm soát).

### 4.2 Đo replication lag

Trên primary, `pg_stat_replication` cho biết từng replica đang ở đâu (PostgreSQL 10+ có sẵn các cột độ trễ theo thời gian):

```sql
SELECT application_name, state, sync_state,
       write_lag, flush_lag, replay_lag,
       pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) AS replay_lag_bytes
FROM pg_stat_replication;
```

Trên replica:

```sql
SELECT now() - pg_last_xact_replay_timestamp() AS replay_delay;   -- thời gian từ giao dịch cuối được phát lại
```

Lưu ý: khi primary không có ghi nào, `replay_delay` tăng dù replica không thật sự trễ; nên đo theo LSN hoặc có transaction "nhịp tim" định kỳ.

### 4.3 Read-your-writes

Bốn cách, từ đơn giản tới chính xác:

1. **Đọc từ primary sau khi ghi** trong một khoảng thời gian ngắn cho người dùng đó (ví dụ 5 giây sau lần ghi cuối, lưu trong session). Đơn giản, đủ cho đa số trường hợp.
2. **Luồng quan trọng luôn đọc từ primary**: trang xác nhận đơn hàng, số dư ví.
3. **Định tuyến theo LSN**: sau khi commit, lấy LSN hiện tại của primary; khi đọc, chỉ dùng replica đã phát lại tới LSN đó, nếu chưa thì chờ ngắn hoặc đọc primary.
4. **`synchronous_commit = remote_apply`** cho luồng đó: commit chờ replica đồng bộ phát lại xong, nên đọc từ replica đó chắc chắn thấy (đổi lại commit chậm hơn).

Đoạn mã dưới đây minh hoạ cách 3 ở mức SQL:

```sql
-- Trên primary, ngay sau COMMIT của đơn hàng:
SELECT pg_current_wal_lsn();                       -- ví dụ '0/5A3C1F8', lưu vào session của người dùng

-- Trên replica, trước khi đọc "Đơn của tôi":
SELECT pg_last_wal_replay_lsn() >= '0/5A3C1F8'::pg_lsn AS caught_up;
-- true: đọc từ replica; false: đọc từ primary (hoặc chờ vài chục ms rồi kiểm tra lại)
```

Ở tầng ứng dụng Spring, có thể định tuyến bằng `AbstractRoutingDataSource` với hai `DataSource` (primary, replica) và quy tắc: transaction `readOnly` đọc replica, trừ khi người dùng vừa ghi.

### 4.4 Báo cáo nặng không làm replica trễ

Tách replica cho báo cáo khỏi replica phục vụ API:

- Replica API: `max_standby_streaming_delay` thấp (truy vấn xung đột bị huỷ, replica không trễ).
- Replica báo cáo: chấp nhận trễ, bật `hot_standby_feedback` có cân nhắc, hoặc tốt hơn là đưa báo cáo sang kho phân tích riêng.

### 4.5 Định tuyến đọc sang replica trong Spring Boot

Cách phổ biến: hai `DataSource` (primary và replica) sau một `AbstractRoutingDataSource` chọn đích theo cờ `readOnly` của transaction hiện tại.

```java
public class ReadWriteRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        boolean readOnly = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        boolean recentlyWrote = RecentWriteContext.current().wroteWithin(Duration.ofSeconds(5));
        return (readOnly && !recentlyWrote) ? "replica" : "primary";   // read-your-writes kiểu cách 1
    }
}

@Configuration
public class DataSourceConfig {

    @Bean
    @Primary
    public DataSource dataSource(DataSource primaryDs, DataSource replicaDs) {
        var routing = new ReadWriteRoutingDataSource();
        routing.setTargetDataSources(Map.of("primary", primaryDs, "replica", replicaDs));
        routing.setDefaultTargetDataSource(primaryDs);
        routing.afterPropertiesSet();
        return new LazyConnectionDataSourceProxy(routing);            // bắt buộc, xem điểm 1
    }
}
```

Các điểm quyết định:

1. **`LazyConnectionDataSourceProxy` là bắt buộc.** Transaction manager lấy connection **ngay khi bắt đầu** transaction, trước khi cờ `readOnly` được ghi vào `TransactionSynchronizationManager`; không có proxy này, `determineCurrentLookupKey()` luôn thấy `readOnly = false` và mọi thứ đi primary. Proxy hoãn việc lấy connection thật tới câu SQL đầu tiên, lúc cờ đã có.
2. **`RecentWriteContext`** là thông tin "người dùng này vừa ghi lúc nào", lưu theo phiên người dùng (session, hoặc cookie ký số giữa nhiều instance), không lưu trong bộ nhớ một instance.
3. **Mỗi `DataSource` có pool riêng**; pool replica có thể lớn hơn vì phục vụ phần lớn lượt đọc.
4. **Replica chết** thì truy vấn đọc lỗi. Hoặc cho replica một URL nhiều host (`jdbc:postgresql://replica-a,replica-b/shopnow?targetServerType=preferSecondary&loadBalanceHosts=true`) để driver tự chọn host còn sống và quay về primary khi không còn replica, hoặc đặt sau một proxy có kiểm tra sức khoẻ.

Kiểm chứng: trong test tích hợp, đặt `ApplicationName` khác nhau cho hai pool, gọi một method `@Transactional(readOnly = true)`, rồi đọc `current_setting('application_name')` bên trong để khẳng định câu lệnh chạy trên pool replica; gọi lại ngay sau một lần ghi và khẳng định nó chạy trên primary.

### 4.6 Diễn tập failover

Failover chưa từng được thử thì không đáng tin. Quy trình diễn tập trên môi trường staging có cấu hình giống production, với tải giả lập đang chạy:

1. **Chuyển chủ có kế hoạch:** `patronictl switchover --leader node1 --candidate node2`. Đo thời gian ứng dụng không ghi được (RTO thực tế) từ log lỗi của ứng dụng và từ metric của load test.
2. **Sự cố thật:** tắt hẳn máy primary (không tắt êm PostgreSQL), đo lại RTO; kiểm tra Patroni không promote replica có độ trễ vượt ngưỡng.
3. **Kiểm tra mất dữ liệu:** công cụ tải ghi các bản ghi có số thứ tự tăng dần và lưu lại số cuối cùng đã nhận "commit thành công"; sau failover, đếm xem số nào thiếu trên primary mới. Với cấu hình quorum đồng bộ ở mục 4.1, con số này phải là 0.
4. **Phía ứng dụng:** HikariCP phải loại bỏ connection tới primary cũ và mở connection tới primary mới mà không cần khởi động lại pod. Các yếu tố quyết định: URL nhiều host với `targetServerType=primary` hoặc DNS có TTL ngắn, `connection-timeout` và `socketTimeout` hữu hạn (không có `socketTimeout`, một connection tới máy đã chết có thể treo tới khi TCP tự hết thời gian, hàng phút).
5. **Đưa node cũ trở lại:** xác nhận Patroni tự chạy `pg_rewind` (khi bật `use_pg_rewind`) và node cũ trở thành replica.

Ghi lại kết quả mỗi lần diễn tập: RTO đo được, số giao dịch mất, các lỗi phát sinh phía ứng dụng. Những con số này mới là RPO, RTO thật của hệ thống, không phải con số trong tài liệu thiết kế.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi replica như "primary thứ hai".

### 5.1 Đọc từ replica rồi ra quyết định ghi

- **Triệu chứng:** trừ tiền khi số dư đã hết, cấp voucher đã dùng.
- **Nguyên nhân:** kiểm tra điều kiện trên dữ liệu cũ của replica, rồi ghi ở primary.
- **Cách sửa:** mọi đọc để ra quyết định ghi phải chạy trên primary, trong cùng transaction với lệnh ghi.

### 5.2 Định tuyến mọi `readOnly` sang replica mà không xét read-your-writes

- **Triệu chứng:** người dùng không thấy thay đổi vừa thực hiện; khiếu nại "mất dữ liệu".
- **Nguyên nhân:** replication lag.
- **Cách sửa:** đọc primary trong khoảng ngắn sau khi ghi, hoặc định tuyến theo LSN.

### 5.3 Replication slot bỏ quên

- **Triệu chứng:** disk của primary đầy dần vì WAL không được xoá.
- **Nguyên nhân:** replication slot của một replica hoặc consumer CDC đã ngừng; primary giữ mọi WAL cho slot đó.
- **Cách phát hiện:** `pg_replication_slots` với `active = false`, khoảng cách `restart_lsn` lớn.
- **Cách sửa:** xoá slot không dùng; đặt `max_slot_wal_keep_size` (PostgreSQL 13+) để giới hạn.

:::pitfall Failover tự động không có fencing
Một script "primary không phản hồi thì promote replica" mà không chắc chắn primary cũ đã dừng nhận ghi có thể gây split brain khi chỉ có mạng bị gián đoạn. Dùng công cụ có khoá leader và fencing (Patroni, dịch vụ quản lý của cloud), và cho ứng dụng kết nối qua một điểm định tuyến chỉ trỏ tới primary hợp lệ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn chế độ theo RPO và độ trễ:**

| Yêu cầu | Cấu hình |
|---|---|
| Chấp nhận mất vài giây dữ liệu, ưu tiên độ trễ thấp | Bất đồng bộ |
| RPO = 0, cùng vùng | Đồng bộ quorum `ANY 1 (...)` với ít nhất hai replica |
| RPO = 0 xuyên vùng | Đồng bộ xuyên vùng: mỗi commit thêm độ trễ liên vùng; thường chỉ dành cho dữ liệu cực quan trọng |
| Một số luồng cần RPO = 0, số khác không | Đồng bộ ở cấp cụm, hạ `synchronous_commit` theo transaction cho luồng không quan trọng |

**Physical (streaming) và logical replication:**

| | Streaming (physical) | Logical |
|---|---|---|
| Sao chép | Toàn bộ cụm, mức byte WAL | Chọn bảng, mức thay đổi dòng |
| Replica | Chỉ đọc, cùng phiên bản lớn | Ghi được, khác phiên bản được |
| Dùng cho | High availability, chia tải đọc | Nâng cấp phiên bản, đồng bộ sang hệ thống khác, CDC |

## 7. Vận hành production

Checklist cho cụm có replication:

1. **Cảnh báo lag** theo `replay_lag` và theo byte; ngưỡng khác nhau cho replica API và replica báo cáo.
2. **Theo dõi replication slot** không hoạt động và dung lượng `pg_wal`.
3. **Failover có quản lý** (Patroni hoặc dịch vụ cloud) với khoá leader, fencing; diễn tập failover định kỳ và đo RTO thật.
4. **Kết nối qua điểm định tuyến** (proxy, DNS, IP ảo) để ứng dụng không phải đổi cấu hình khi failover; ứng dụng phải chịu được việc mất kết nối và thử lại.
5. **Sau failover**: đối soát giao dịch quanh thời điểm sự cố khi dùng bất đồng bộ; không cho primary cũ quay lại cụm khi chưa đồng bộ lại (`pg_rewind` hoặc dựng lại).

## 8. Góc phỏng vấn

Câu hỏi replication thường bắt đầu từ một triệu chứng người dùng, và người phỏng vấn nghe bạn đi tới đánh đổi.

:::interview "Replication đồng bộ và bất đồng bộ khác nhau thế nào? Replication lag đến từ đâu?"
Bất đồng bộ: commit chỉ chờ disk của primary, WAL gửi sau; nhanh, nhưng primary chết có thể mất các commit cuối (RPO > 0), replica có lag. Đồng bộ: commit chờ replica xác nhận (ghi WAL hoặc phát lại tuỳ `synchronous_commit`); không mất dữ liệu nhưng thêm độ trễ mạng và primary phụ thuộc replica, nên dùng quorum. Lag đến từ mạng, replica phát lại chậm hơn tốc độ sinh WAL, và xung đột với truy vấn trên replica (`max_standby_streaming_delay`, `hot_standby_feedback`). Điểm cộng: chỉnh `synchronous_commit` theo transaction.
:::

:::interview "Failover khi primary chết: mất dữ liệu và split brain xảy ra thế nào?"
Với bất đồng bộ, commit đã báo thành công nhưng chưa sang replica sẽ mất khi promote. Split brain khi primary cũ chưa thật sự chết mà replica đã được promote, hai node cùng nhận ghi. Phòng tránh: đồng bộ quorum cho dữ liệu cần RPO = 0, công cụ failover có khoá leader và fencing, ứng dụng kết nối qua điểm định tuyến, diễn tập failover. Bị trừ điểm: "failover là tự động nên không mất gì".
:::

## Key takeaways

- Streaming replication gửi WAL từ primary sang replica; replica phát lại WAL và có thể nhận đọc.
- Bất đồng bộ nhanh nhưng có lag và có thể mất commit cuối khi failover; đồng bộ không mất nhưng thêm độ trễ.
- Replica là dữ liệu của quá khứ gần: đọc ngay sau ghi cần read-your-writes (đọc primary, hoặc định tuyến theo LSN).
- Lag đến từ mạng, tốc độ phát lại và xung đột với truy vấn trên replica.
- Failover cần khoá leader và fencing để tránh split brain; diễn tập và đo RTO thật.
