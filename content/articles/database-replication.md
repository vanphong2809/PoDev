---
id: art-database-replication
slug: database-replication
title: "Replication trong PostgreSQL: đồng bộ, bất đồng bộ, replication lag, read-your-writes và failover"
summary: "Giải phẫu Streaming Physical Replication (walsender, WAL, walreceiver, slot) vs Logical Replication, 5 mức synchronous_commit, Replication Lag, Read-Your-Writes với Spring Boot, Failover và chống Split-Brain."
topic: database
subtopic: "Replication"
level: advanced
readTimeMin: 37
tags: [replication, streaming-replication, replication-lag, read-your-writes, failover, split-brain, rpo]
updatedAt: 2026-12-19
relatedQuestions: [q-database-27, q-database-28, q-database-06]
relatedArticles: [database-mvcc, database-partitioning-sharding, database-backup-restore]
---

Một máy chủ database duy nhất là điểm chết đơn lẻ: ổ đĩa hỏng là toàn bộ dịch vụ dừng, và mọi truy vấn đọc lẫn ghi đều chen chúc vào cùng một CPU. **Replication** nhân bản dữ liệu sang các máy khác để chịu lỗi và chia tải đọc — nhưng bản sao gần như luôn đi sau bản gốc vài mili giây đến vài giây. Chính khoảng trễ mỏng manh đó sinh ra những bug khó chịu nhất trên production: khách vừa đặt hàng mở "Đơn của tôi" thì trắng trơn, hay sau một lần failover tự động lại bốc hơi đúng 12 giao dịch thanh toán đã báo thành công.

*(Đã nắm rõ kiến trúc WAL streaming và các mức `synchronous_commit`? Bạn có thể lướt nhanh Mục 1–2 rồi nhảy sang Mục 3–7 để xem xử lý Read-Your-Writes bằng Spring Boot, chống Split-Brain với Patroni và bộ metric vận hành production.)*

## 1. Tổng quan: bài toán chịu lỗi, chia tải đọc và bản chất Replication

Mục này làm rõ những sự cố thật khi vận hành một cụm có bản sao dữ liệu, định nghĩa chính xác **Replication** là gì, và đặt ranh giới rõ ràng giữa Replication với Backup.

### 1.1 Vấn đề thực tế trên production

Cụm PostgreSQL của hệ thống thương mại điện tử **ShopNow** chạy 1 máy ghi (**Primary**) và 2 máy đọc (**Replica**). Chỉ trong một quý, đội backend đụng liền ba sự cố kinh điển:

1. **Đơn hàng vừa đặt bỗng "biến mất":** Khách bấm đặt hàng xong, frontend chuyển sang trang "Đơn của tôi" (định tuyến sang Replica). Đơn vừa tạo không hiện ra; 3 giây sau tải lại mới thấy. Tổng đài nhận hàng trăm cuộc gọi báo lỗi mất đơn.
2. **Báo cáo nặng kéo cả API đọc lạc hậu 40 giây:** Giờ cao điểm, một truy vấn tổng hợp chạy trên Replica dùng chung cho API khiến Replica tụt sau Primary **40 giây**, toàn bộ API đọc trả dữ liệu cũ.
3. **Failover làm bốc hơi tiền đã thu:** Primary hỏng ổ đĩa lúc 14:10. Hệ thống tự đẩy một Replica lên làm Primary mới trong 30 giây, nhưng đối soát cuối ngày phát hiện **12 giao dịch thanh toán** đã báo thành công cho khách không còn tồn tại trong database mới *(số liệu minh hoạ)*.

### 1.2 Replication là gì và đứng ở đâu trong hệ thống

**Replication** là cơ chế duy trì liên tục một hoặc nhiều bản sao dữ liệu của máy chủ nhận ghi (**Primary**) sang các máy chủ dự phòng (**Replica** hay **Standby**). Trong PostgreSQL, mọi thay đổi trên Primary đều được ghi tuần tự vào **WAL** (*Write-Ahead Log* — nhật ký ghi trước, xem bài [Transaction và ACID](database-transactions-acid)) kèm một địa chỉ vị trí tăng dần gọi là **LSN** (*Log Sequence Number*, ví dụ `0/5A3C1F8`). Primary phát dòng WAL đó sang Replica, và Replica **phát lại** (*replay*) từng bản ghi WAL vào file dữ liệu của mình.

```text
                     Streaming WAL (TCP)
App --ghi/đọc--> [Primary] ==============> [Replica 1] <-- API đọc
                   |  |    ==============> [Replica 2] <-- Báo cáo
                   |  |
                   |  +-> (Hot Standby: CHỈ SELECT, cấm INSERT)
                   v
          Kho Backup (S3) <-- Cần riêng để chống xoá nhầm!
```

Nhìn vào sơ đồ trên, bạn cần chốt ngay hai nguyên tắc sống còn trước khi đi sâu:

- **Replica mở rộng ĐỌC và tính sẵn sàng (HA), KHÔNG mở rộng GHI:** Một Replica chạy ở chế độ **Hot Standby** chỉ chấp nhận truy vấn `SELECT`; mọi lệnh `INSERT/UPDATE/DELETE` đều bị từ chối. Toàn bộ lưu lượng ghi vẫn đổ về duy nhất Primary, và mỗi Replica còn phải tốn CPU/IO phát lại đúng 100% lượng WAL đó.
- **Replication KHÔNG phải là Backup:** Replica sao chép trung thực *mọi* câu lệnh từ Primary chỉ trong vài mili giây — kể cả câu `DELETE FROM orders` quên `WHERE` hay `DROP TABLE`. Nó bảo vệ bạn khỏi **hỏng phần cứng**, còn chống lỗi con người/ứng dụng phải dùng Backup + PITR (xem bài [Backup và khôi phục PostgreSQL](database-backup-restore)).

## 2. Giải phẫu Streaming Physical Replication vs Logical Replication

Mục này mổ xẻ cơ chế bên dưới của hai họ Replication trong PostgreSQL: dòng byte WAL đi qua những tiến trình nào, 5 mức `synchronous_commit` chặn `COMMIT` ở đâu, và khi nào cần dùng Logical Replication thay cho Physical.

### 2.1 Streaming Physical Replication: đường đi của một bản ghi WAL

**Streaming Physical Replication** sao chép toàn bộ cụm PostgreSQL ở **mức byte của disk page**: mọi database, mọi bảng, mọi index đều là bản sao y hệt từng bit, bắt buộc chạy cùng phiên bản chính (*major version*, ví dụ cùng PostgreSQL 16).

Hãy nhìn vào bố cục các tiến trình và đường đi của giao dịch ghi đơn hàng `#5001` tại vị trí `LSN 0/5A3C1F8`:

```text
  [ PRIMARY (db-1) ]                    [ REPLICA (db-2) ]
  1. Backend ghi WAL                    3. walreceiver nhận TCP
     pg_wal (LSN 0/5A3C1F8)                ghi & flush WAL xuống đĩa
          |                                       |
          v                                       v
  2. walsender đọc WAL == TCP stream ==> [ pg_wal trên replica ]
     (giữ WAL theo Slot)                          |
          ^                                       v
          |                             4. startup (1 luồng) replay
          +-- báo ngược: write/flush/replay LSN   vào Heap & Index
```

Luồng xử lý đi qua đúng 5 bước tuần tự:

1. **Ghi WAL trên Primary:** Khi ứng dụng gọi `COMMIT`, backend trên Primary ghi bản ghi WAL xuống đĩa (`pg_wal`) tới vị trí `0/5A3C1F8`.
2. **Gửi WAL (`walsender`):** Tiến trình **`walsender`** trên Primary đọc ngay các byte WAL mới phát sinh và đẩy qua kết nối TCP sang Replica.
3. **Nhận và lưu WAL (`walreceiver`):** Tiến trình **`walreceiver`** trên Replica nhận luồng byte, ghi vào bộ đệm hệ điều hành (`write_lsn`) rồi ép xuống ổ đĩa (`flush_lsn`).
4. **Phát lại dữ liệu (`startup`):** Tiến trình **`startup`** (chỉ có **một luồng duy nhất**) đọc WAL vừa lưu và áp dụng thay đổi vào các page dữ liệu trên Replica (`replay_lsn`). **Chỉ sau bước 4**, câu `SELECT` trên Replica mới nhìn thấy đơn `#5001`.
5. **Phản hồi trạng thái:** `walreceiver` gửi đều đặn 3 mốc `write_lsn`, `flush_lsn`, `replay_lsn` ngược về Primary để Primary tính độ trễ và quyết định giải phóng các `COMMIT` đang chờ (nếu chạy đồng bộ).

**Replica mới khởi tạo từ đâu và làm sao không bị đứt đoạn WAL?** Bạn dựng Replica mới bằng một bản chụp vật lý toàn bộ thư mục dữ liệu của Primary (`pg_basebackup`), kèm mốc LSN bắt đầu. Sau đó Replica nối vào Primary xin WAL từ LSN đó trở đi. Vì Primary tự động xoá các file WAL cũ sau mỗi checkpoint, nếu Replica rớt mạng 2 tiếng rồi nối lại, nó sẽ không còn tìm thấy WAL cũ nữa trừ khi bạn cấu hình một trong ba cơ chế giữ WAL:

| Cơ chế giữ WAL | Cách hoạt động | Rủi ro vận hành |
|---|---|---|
| `wal_keep_size` | Luôn giữ tối thiểu một lượng WAL cố định (vd `4GB`) | Replica tụt quá `4GB` WAL thì đứt chuỗi, phải dựng lại từ đầu |
| **Replication Slot** | Primary ghim chặt WAL cho từng Replica tới khi Replica xác nhận đã nhận | Replica chết dài ngày → WAL phình vô hạn làm **đầy cứng đĩa Primary**; bắt buộc đặt `max_slot_wal_keep_size` (PostgreSQL 13+) |
| **WAL Archive** (`archive_command`) | Đẩy mọi đoạn WAL 16 MB ra S3/kho ngoài | Replica tự kéo bù qua `restore_command`; cần giám sát kho archive |

### 2.2 Đồng bộ vs Bất đồng bộ và 5 mức `synchronous_commit`

Điểm khác biệt duy nhất giữa **Asynchronous (bất đồng bộ — mặc định)** và **Synchronous (đồng bộ)** nằm ở câu hỏi: *Primary đợi tới bước nào trên sơ đồ trên rồi mới trả `COMMIT OK` về cho Spring Boot?*

```text
Mức synchronous_commit (khi đã đặt synchronous_standby_names):

  [Primary]                [Replica đồng bộ]
  RAM --> Disk (flush) ==> OS Cache --> Disk (flush) --> Replay
   ^        ^                ^            ^                ^
  off     local        remote_write      on          remote_apply
  (mất   (async: mất   (chống chết    (RPO = 0,       (RPO = 0 +
  khi PG  khi Primary   1 máy, rủi     chưa chắc       đọc replica
  crash)  hỏng đĩa)     cúp điện kép)  đọc thấy ngay)  thấy NGAY)
```

Hiểu 5 mức này giúp bạn tránh nhầm lẫn tai hại mà rất nhiều dev Senior vẫn dính:

| Mức `synchronous_commit` | `COMMIT` chờ tới đâu? | RPO khi Primary hỏng đĩa | Đọc trên Replica thấy ngay? |
|---|---|---|---|
| `off` | Chưa flush WAL trên Primary (ghi bất đồng bộ ra đĩa) | Có thể mất vài trăm ms ngay cả khi chỉ crash tiến trình PG | Không |
| `local` | WAL đã flush xuống đĩa **Primary** (tương đương async) | Có thể mất vài commit cuối chưa kịp sang Replica | Không |
| `remote_write` | Replica đã nhận WAL và ghi vào OS cache (chưa `fsync`) | 0 (trừ khi cả Primary và Replica cùng cúp điện đột ngột) | Không |
| `on` *(mặc định)* | Replica đã **flush WAL xuống ổ đĩa** (`fsync`) | **0** (không mất giao dịch đã commit) | **Không!** (chưa chắc đã replay) |
| `remote_apply` | Replica đã **replay** xong WAL vào page dữ liệu | **0** | **Có** (trên chính replica đồng bộ đó) |

**Bẫy kinh điển của 1 Replica đồng bộ và giải pháp Quorum:** Nếu bạn cấu hình `synchronous_standby_names = 'replica_a'` (chỉ 1 máy) và `replica_a` rớt mạng, PostgreSQL **không bao giờ tự hạ cấp xuống bất đồng bộ** — mọi lệnh `COMMIT` trên Primary sẽ treo vô thời hạn! Giải pháp chuẩn trên production là dùng **Quorum** với ít nhất 2 Replica:

```ini
# postgresql.conf trên Primary: chỉ cần 1 trong 2 replica xác nhận là COMMIT xong
synchronous_standby_names = 'ANY 1 (replica_a, replica_b)'
synchronous_commit = on
```

*(Ghi chú MySQL 8: MySQL không dùng redo log cho replication mà dựa trên **binlog** ở định dạng `ROW`. Replica dùng luồng I/O kéo binlog về **relay log**, sau đó có thể bật nhiều luồng SQL worker áp dụng song song. Chế độ **semi-synchronous** của MySQL chờ ít nhất 1 replica ghi vào relay log rồi mới trả `COMMIT`, tương đương mức `remote_write` của PostgreSQL.)*

### 2.3 Logical Replication (Publication / Subscription)

Khác với Physical sao chép nguyên cụm ở mức byte, **Logical Replication** dùng bộ giải mã (*logical decoding*) đọc WAL trên máy nguồn (**Publisher**) rồi dịch ngược thành các thao tác mức dòng (`INSERT`, `UPDATE`, `DELETE`) chỉ cho **những bảng bạn chọn**, đẩy sang máy đích (**Subscriber**):

```text
  [ Publisher (PG 15) ]                  [ Subscriber (PG 17) ]
  orders  (chọn) ---+                    +-> orders  (thêm index
  payments(chọn) ---+-> PUBLICATION ---->+-> payments riêng, hoặc
  logs    (bỏ qua)      (logical slot)   |   mở ghi bảng khác)
                                         +-> CDC / Debezium -> Kafka
```

Nhờ làm việc ở mức logic, Logical Replication cho phép đồng bộ **giữa hai phiên bản PostgreSQL chính khác nhau** (ví dụ nâng cấp PG 15 → PG 17 gần như không downtime), và bên Subscriber vẫn mở ghi bình thường. Tuy nhiên bạn phải **tự lo ba giới hạn** mà nó không tự làm:

1. **Không sao chép DDL:** Lệnh `ALTER TABLE` thêm cột trên Publisher không tự chạy sang Subscriber; bạn phải tự áp dụng DDL trước ở cả hai bên.
2. **Không đồng bộ giá trị `SEQUENCE`:** Khi cắt tải (*cutover*) sang cụm PG 17 mới, phải đồng bộ lại giá trị hiện tại của mọi sequence (`setval`) nếu không sẽ văng lỗi trùng `PRIMARY KEY`.
3. **Bắt buộc có `PRIMARY KEY` (hoặc `REPLICA IDENTITY`):** Để biết cần `UPDATE`/`DELETE` đúng dòng nào bên đích. Ngoài ra, ở PostgreSQL 16 trở xuống, **logical replication slot** nằm cục bộ trên Primary và không tự sao chép sang Physical Standby khi failover (khiến CDC như Debezium báo mất slot và có nguy cơ bỏ sót dữ liệu trong khoảng trống); từ **PostgreSQL 17+**, tính năng `failover` slot (`sync_replication_slots = on`) mới hỗ trợ đồng bộ slot logical sang standby.

## 3. Replication Lag, Read-Your-Writes và Failover / Split-Brain

Hiểu đường đi của WAL rồi, mục này giải phẫu ba hiện tượng thực tế nhất gây sự cố production: vì sao Replica bị trễ, cách vá lỗi người dùng không thấy dữ liệu vừa ghi, và chuyện gì xảy ra khi Primary chết thật (hoặc chỉ bị đứt mạng).

### 3.1 Ba nguồn gây Replication Lag và xung đột truy vấn

**Replication lag** là khoảng cách giữa dữ liệu mới nhất đã commit trên Primary và dữ liệu đã được phát lại trên Replica (đo theo thời gian hoặc theo số byte LSN). Lag luôn xuất phát từ một trong ba nút cổ chai:

1. **Khâu gửi (mạng & lượng WAL đột biến):** Đường truyền chật (nhất là replica khác region), hoặc Primary vừa chạy một câu `UPDATE` hàng chục triệu dòng / dựng index sinh hàng chục GB WAL trong vài phút.
2. **Khâu ghi & phát lại (`startup` đơn luồng):** Primary có 32 CPU nhận hàng trăm giao dịch ghi song song, trong khi tiến trình `startup` trên Replica phát lại WAL tuần tự trên một luồng. Nếu đĩa của Replica yếu hơn Primary, `replay_lag` sẽ tăng vùn vụt.
3. **Xung đột với truy vấn đọc dài trên Replica:** Giả sử Primary chạy `VACUUM` dọn các phiên bản dòng cũ (*dead tuple*) mà một báo cáo 10 phút trên Replica vẫn đang cần đọc theo snapshot cũ của nó. Replica bị kẹt giữa hai lựa chọn:
   - **Dừng replay WAL** để chờ báo cáo chạy xong → làm **Replication Lag tăng mạnh** (tối đa tới ngưỡng `max_standby_streaming_delay`, mặc định **30 giây**).
   - Quá 30 giây, Replica **huỷ ngang báo cáo** với lỗi `ERROR: canceling statement due to conflict with recovery`.
   - Nếu bật `hot_standby_feedback = on`, Replica sẽ báo ngược lên Primary đừng dọn các phiên bản dòng đó nữa — báo cáo chạy êm, nhưng cái giá là **Primary bị phình dead tuple (bloat)** nếu báo cáo kéo dài hàng giờ (xem bài [MVCC trong PostgreSQL](database-mvcc)).

### 3.2 Read-Your-Writes và Monotonic Reads

Hãy xem lại sự cố đầu tiên của ShopNow qua sơ đồ luồng theo thời gian:

```flow
title: Khách đặt hàng xong nhưng "Đơn của tôi" trống rỗng do Replication Lag
actors: App, Primary, Replica
App -> Primary: INSERT order 5001; COMMIT | Ghi đơn hàng mới vào Primary.
Primary --> App: COMMIT OK | Chế độ async: trả về ngay khi WAL đã flush trên Primary.
Primary -> Replica: Gửi WAL chứa order 5001 | Mạng bận hoặc Replica đang replay tồn đọng, trễ 2 giây.
App -> Replica: SELECT * FROM orders WHERE customer_id = 42 | Màn hình "Đơn của tôi" định tuyến sang Replica.
Replica --> App: Trả 12 đơn cũ (thiếu 5001) | Replica chưa replay tới LSN của 5001: dữ liệu cũ.
Replica -> Replica: Replay xong WAL của order 5001 | 2 giây sau Replica bắt kịp, khách F5 mới thấy.
note: Khách hàng không biết lag là gì; họ chỉ thấy đơn vừa trả tiền bị mất
```

Đảm bảo người dùng luôn thấy chính dữ liệu họ vừa ghi gọi là tính chất **Read-Your-Writes**. Có 4 chiến lược thực chiến, sắp từ đơn giản tới chặt chẽ:

1. **Sticky-to-Primary trong cửa sổ ngắn:** Ngay sau khi user thực hiện thao tác ghi, lưu dấu mốc thời gian ghi vào session/cookie ký số hoặc Redis (ví dụ TTL **5–10 giây**, lớn hơn `replay_lag` p99). Trong cửa sổ đó, mọi request đọc của đúng user đó đi thẳng về Primary. Đủ tốt cho 90% hệ thống web.
2. **Phân loại luồng đọc theo mức nhạy cảm:** Mọi truy vấn đọc ngay sau ghi (trang xác nhận thanh toán, kiểm tra số dư ví, trang chi tiết sau khi bấm Lưu) **luôn đọc Primary**; chỉ đẩy danh sách sản phẩm, tìm kiếm, báo cáo sang Replica.
3. **Định tuyến chính xác theo LSN:** Sau khi `COMMIT` trên Primary, gọi `SELECT pg_current_wal_lsn()` (hoặc GTID trên MySQL) và gắn LSN đó vào token/session của user. Trước khi đọc trên Replica, kiểm tra `pg_last_wal_replay_lsn() >= token_lsn`; nếu Replica chưa bắt kịp thì chờ vài chục ms hoặc fallback về Primary.
4. **Dùng `synchronous_commit = remote_apply` cho transaction đặc biệt:** Chờ Replica đồng bộ replay xong mới trả `COMMIT` — đánh đổi bằng độ trễ ghi cao hơn và chỉ áp dụng khi bạn đọc đúng từ Replica đồng bộ đó.

Ngoài ra, khi cụm có từ 2 Replica trở lên với độ trễ lệch nhau (Replica 1 trễ 100 ms, Replica 2 trễ 3 giây), người dùng tải trang lần 1 dính Replica 1 (thấy đơn mới), tải lại lần 2 dính Replica 2 (đơn lại biến mất — "thời gian chạy ngược"). Để đảm bảo **Monotonic Reads** (không bao giờ đọc thấy trạng thái cũ hơn lần đọc trước), hãy gắn cố định phiên của mỗi user vào cùng một Replica (sticky session theo `user_id`) hoặc kiểm tra mốc LSN đã đọc gần nhất.

### 3.3 Failover, Timeline, `pg_rewind` và chống Split-Brain

Sự cố thứ ba của ShopNow xảy ra khi Primary chết đột ngột ở chế độ bất đồng bộ:

```flow
title: Failover với Replication bất đồng bộ làm mất thanh toán #771
actors: App, Primary, Replica, Patroni
App -> Primary: INSERT payment #771; COMMIT | Primary ghi WAL xuống đĩa của mình.
Primary --> App: COMMIT OK | Ứng dụng báo khách "Thanh toán thành công".
Primary -x Replica: Ổ đĩa Primary hỏng, WAL #771 chưa gửi kịp | Mất kết nối hoàn toàn.
Patroni -> Primary: Kiểm tra leader key hết hạn | Primary không gia hạn được lease trong etcd.
Patroni -> Replica: Promote thành Primary mới (Timeline 2) | Replica chỉ có dữ liệu tới LSN cuối đã nhận.
App -> Replica: Kết nối lại và tiếp tục ghi | Hệ thống hoạt động trở lại sau ~30 giây (RTO).
note: Thanh toán #771 biến mất trên Primary mới: RPO > 0 là cái giá của Async
```

Bên dưới lệnh **promote**, PostgreSQL tạo một **Timeline** mới (ví dụ nhảy từ `Timeline 1` sang `Timeline 2`) kèm file lịch sử `00000002.history` đánh dấu chính xác LSN rẽ nhánh. Khi Primary cũ được sửa phần cứng và bật lại, nó vẫn đang giữ WAL của `#771` nằm trên nhánh `Timeline 1` đã bị bỏ rơi — nó **không thể** tự nhập lại làm Replica vì lịch sử đã rẽ đôi. Bạn phải dùng công cụ **`pg_rewind`** (yêu cầu bật sẵn `wal_log_hints = on` hoặc `data_checksums` từ lúc khởi tạo) để tua ngược các page bị lệch về đúng điểm rẽ nhánh rồi theo Primary mới (nên trích xuất các giao dịch bị bỏ rơi như `#771` ra đối soát trước khi rewind).

**Nguy hiểm hơn mất dữ liệu là Split-Brain:** Primary cũ không thật sự chết mà chỉ bị đứt mạng tới bộ giám sát. Nếu một script failover thô sơ thấy ping không được liền promote Replica, cả **hai máy sẽ cùng tưởng mình là Primary và cùng nhận lệnh ghi** — dữ liệu rẽ làm hai nhánh không thể tự gộp!

Công cụ failover chuẩn công nghiệp như **Patroni + etcd** chặn đứng Split-Brain bằng **Leader Lease** và **Fencing**:

```text
  [ Cụm etcd (3 hoặc 5 node - cần đa số/quorum) ]
       ^  gia hạn leader key (TTL=30s) mỗi loop_wait=10s
       |
  [ Patroni trên Primary ]         [ Patroni trên Replica ]
   - Mất etcd > 10s                 - Chờ leader key hết hạn (30s)
   - TỰ HẠ PostgreSQL -> ReadOnly   - So LSN (<= max_lag_on_failover)
   - Agent treo -> Linux Watchdog   - Giành leader key mới promote!
     tự reboot cứng máy
```

Lưu ý chi tiết then chốt: nếu chính cụm **etcd mất đa số** (ví dụ cụm 3 node etcd chết mất 2 node) trong khi các máy PostgreSQL vẫn khoẻ, Primary sẽ không gia hạn được leader key và **tự hạ xuống chế độ chỉ đọc** (ngừng ghi). Đây là thiết kế cố ý theo nguyên tắc an toàn: *thà tạm dừng ghi chứ tuyệt đối không chấp nhận nguy cơ tồn tại hai Primary cùng lúc*.

## 4. Triển khai thực tế và kiểm thử trong Spring Boot

Mục này áp dụng trực tiếp vào codebase Java 21 / Spring Boot 3.x của ShopNow: cấu hình Quorum theo từng mức độ quan trọng của giao dịch, định tuyến Read/Write chống lỗi Read-Your-Writes, và viết integration test xác minh định tuyến.

### 4.1 Cấu hình Quorum và hạ `synchronous_commit` theo từng transaction

Với ShopNow, thanh toán cần `RPO = 0`, nhưng bảng `product_views` (lịch sử xem sản phẩm) ghi hàng nghìn dòng/giây không đáng phải chịu thêm độ trễ mạng. Vì `synchronous_commit` có thể ghi đè theo từng transaction, ta đặt đồng bộ làm mặc định ở cụm và hạ xuống `local` riêng cho luồng log:

```sql
-- Trong postgresql.conf trên Primary:
-- synchronous_standby_names = 'ANY 1 (replica_a, replica_b)'
-- synchronous_commit = on

-- Luồng ghi hành vi ít quan trọng: không cần chờ replica xác nhận
BEGIN;
SET LOCAL synchronous_commit = local;
INSERT INTO product_views (user_id, product_id, viewed_at)
VALUES (42, 101, now());
COMMIT;
```

Cách này giữ vững `RPO = 0` cho toàn bộ đơn hàng và ví tiền mà không làm nghẽn băng thông chờ xác nhận ở các bảng ghi tần suất cao.

### 4.2 Định tuyến Read/Write và Read-Your-Writes trong Spring Boot

Trong Spring, bạn tách 2 `DataSource` (2 HikariCP pool riêng: `primaryDs` và `replicaDs`) đằng sau `AbstractRoutingDataSource`. Điểm quyết định dễ dính bug nhất là **bắt buộc bọc ngoài bằng `LazyConnectionDataSourceProxy`**.

```java
public class ReadWriteRoutingDataSource extends AbstractRoutingDataSource {

    @Override
    protected Object determineCurrentLookupKey() {
        boolean readOnly = TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        boolean recentlyWrote = RecentWriteContext.wroteWithin(Duration.ofSeconds(5));
        return (readOnly && !recentlyWrote) ? "replica" : "primary";
    }
}

@Configuration
public class DataSourceConfig {

    @Bean
    @Primary
    public DataSource dataSource(
            @Qualifier("primaryDs") DataSource primaryDs,
            @Qualifier("replicaDs") DataSource replicaDs) {
        var routing = new ReadWriteRoutingDataSource();
        routing.setTargetDataSources(Map.of("primary", primaryDs, "replica", replicaDs));
        routing.setDefaultTargetDataSource(primaryDs);
        routing.afterPropertiesSet();
        // BẮT BUỘC: hoãn mượn connection tới câu SQL đầu tiên, sau khi cờ readOnly đã gắn
        return new LazyConnectionDataSourceProxy(routing);
    }
}
```

Ba chi tiết thực chiến cần đúng khi lên production:

1. **Vì sao thiếu `LazyConnectionDataSourceProxy` sẽ hỏng âm thầm?** Khi vào method `@Transactional(readOnly = true)`, `DataSourceTransactionManager` mượn connection *trước* rồi mới gán cờ `readOnly` lên thread hiện tại. Không có `LazyConnectionDataSourceProxy`, `determineCurrentLookupKey()` luôn đọc thấy `readOnly = false` và đẩy 100% truy vấn đọc về Primary mà bạn không hề hay biết!
2. **`RecentWriteContext` phải chia sẻ giữa các pod:** Đừng lưu cờ "user vừa ghi" trong RAM cục bộ (`Map` trên 1 instance); hãy gắn vào cookie ký số (hoặc Redis theo `userId` với TTL 5–10 giây) để mọi pod đứng sau Load Balancer đều đọc được.
3. **Cấu hình JDBC multi-host và timeout để sống sót qua Failover:** Trỏ URL JDBC qua điểm định tuyến hoặc dùng tính năng multi-host của PgJDBC kèm `socketTimeout` hữu hạn:

```yaml
# Pool Primary: chỉ kết nối đúng máy đang là Primary, cắt sớm nếu máy chết ngang
primary-url: >-
  jdbc:postgresql://db-1:5432,db-2:5432,db-3:5432/shopnow?targetServerType=primary&connectTimeout=3&socketTimeout=10&ApplicationName=shopnow-primary

# Pool Replica: ưu tiên Replica, tự cân bằng tải và fallback về Primary nếu mọi Replica chết
replica-url: >-
  jdbc:postgresql://db-1:5432,db-2:5432,db-3:5432/shopnow?targetServerType=preferSecondary&loadBalanceHosts=true&connectTimeout=3&socketTimeout=10&ApplicationName=shopnow-replica
```

Không đặt `socketTimeout`, một kết nối TCP tới Primary vừa sập phần cứng có thể treo hàng phút chờ OS TCP timeout, làm kẹt sạch connection pool HikariCP trong lúc failover.

### 4.3 Kiểm chứng định tuyến bằng Integration Test và kiểm tra LSN

Bạn có thể khoá chặt logic định tuyến Read/Write và Read-Your-Writes ngay trên CI bằng JUnit 5 + Testcontainers. Mẹo là gán `ApplicationName` khác nhau cho hai pool rồi truy vấn `current_setting('application_name')` bên trong transaction:

```java
@SpringBootTest
@Testcontainers
class ReadWriteRoutingIT {

    @Autowired OrderQueryService queryService; // @Transactional(readOnly = true)
    @Autowired OrderCommandService commandService; // ghi dữ liệu + đánh dấu RecentWriteContext

    @Test
    void routesReadOnlyToReplicaAndFallsBackToPrimaryAfterWrite() {
        // Chưa ghi gì -> @Transactional(readOnly = true) phải đi vào pool replica
        assertThat(queryService.currentPoolAppName()).isEqualTo("shopnow-replica");

        // Sau khi ghi đơn hàng -> trong cửa sổ 5 giây phải đi về primary (Read-Your-Writes)
        commandService.placeOrder(42L, 500_000L);
        assertThat(queryService.currentPoolAppName()).isEqualTo("shopnow-primary");
    }
}
```

Nếu hệ thống cần đảm bảo Read-Your-Writes chặt hơn nữa (không đoán thời gian cố định 5 giây), bạn dùng cặp câu SQL kiểm tra **LSN** sau khi ghi:

```sql
-- 1. Trên Primary, ngay sau COMMIT đơn hàng: lấy mốc LSN lưu vào session/token
SELECT pg_current_wal_lsn();                         -- vd: '0/5A3C1F8'

-- 2. Trên Replica, trước khi đọc "Đơn của tôi": kiểm tra đã replay tới mốc đó chưa
SELECT pg_last_wal_replay_lsn() >= '0/5A3C1F8'::pg_lsn AS caught_up;
-- true -> đọc thẳng Replica; false -> chờ vài chục ms hoặc fallback đọc Primary
```

## 5. Bẫy thường gặp và sự cố

Bốn bẫy dưới đây đều bắt nguồn từ một ảo giác duy nhất: đối xử với Replica như thể nó là "Primary thứ hai".

### 5.1 Đọc dữ liệu từ Replica để ra quyết định ghi lên Primary

- **Triệu chứng:** Ví khách hàng bị trừ âm tiền, mã giảm giá giới hạn 1 lượt bị áp dụng 2–3 lần liên tiếp trong đợt flash sale.
- **Nguyên nhân:** Ứng dụng kiểm tra số dư hoặc trạng thái voucher bằng một hàm `@Transactional(readOnly = true)` chạy trên Replica (dữ liệu trễ 500 ms), thấy còn đủ rồi mới gọi lệnh trừ tiền trên Primary.
- **Cách phát hiện:** Kiểm tra log đối soát thấy 2 giao dịch thành công gần sát nhau dựa trên cùng trạng thái cũ; kiểm tra trace cho thấy query kiểm tra điều kiện đi vào pool replica.
- **Cách sửa:** Mọi câu `SELECT` phục vụ quyết định thay đổi trạng thái (kiểm tra số dư, tồn kho, trạng thái đơn) **bắt buộc** chạy trên Primary, nằm trong cùng transaction với lệnh ghi (kèm `SELECT ... FOR UPDATE` hoặc điều kiện cập nhật nguyên tử `UPDATE ... WHERE balance >= :amount`).

### 5.2 Replication Slot bị bỏ quên làm đầy đĩa `pg_wal` trên Primary

- **Triệu chứng:** Ổ đĩa của máy Primary tăng đều mỗi ngày dù bảng không phình to, tới một đêm thư mục `pg_wal` chạm 100% và PostgreSQL sập đột ngột.
- **Nguyên nhân:** Một Replica tạm (dùng để test hoặc nâng cấp) hoặc một connector Debezium đã tắt từ tuần trước nhưng **Replication Slot** của nó không bị xoá. Primary giữ toàn bộ WAL từ thời điểm đó chờ bên tiêu thụ quay lại.
- **Cách phát hiện:** Truy vấn `pg_replication_slots` thấy cột `active = false` và lượng WAL bị ghim tính bằng chục GB:

```sql
SELECT slot_name, slot_type, active,
       pg_size_pretty(pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn)) AS retained_wal
FROM pg_replication_slots
ORDER BY pg_wal_lsn_diff(pg_current_wal_lsn(), restart_lsn) DESC;
```

- **Cách sửa:** Xoá ngay slot chết bằng `SELECT pg_drop_replication_slot('ten_slot');` và thiết lập van an toàn cứng `max_slot_wal_keep_size = '50GB'` (PostgreSQL 13+) trong `postgresql.conf` để Primary tự huỷ slot nếu WAL ghim vượt ngưỡng thay vì tự sát vì hết đĩa.

### 5.3 Dùng chung một Replica cho cả API đọc và báo cáo phân tích nặng

- **Triệu chứng:** Mỗi sáng lúc đội dữ liệu kéo báo cáo doanh thu tháng, hàng loạt API đọc bị chậm hoặc trả dữ liệu cũ hàng phút; hoặc công cụ BI liên tục văng lỗi `canceling statement due to conflict with recovery`.
- **Nguyên nhân:** Truy vấn báo cáo chạy hàng phút xung đột với `VACUUM` từ Primary. Replica dừng replay tới hết `max_standby_streaming_delay` (30 giây) khiến `replay_lag` vọt lên cho mọi API dùng chung máy đó, rồi sau 30 giây lại giết luôn báo cáo.
- **Cách phát hiện:** Soi `pg_stat_database_conflicts` trên Replica (cột `confl_snapshot`) và biểu đồ `replay_lag` tăng đúng khung giờ chạy báo cáo.
- **Cách sửa:** Tách riêng **Replica cho API** (giữ `max_standby_streaming_delay` thấp như 5–10 giây để ưu tiên lag thấp) với **Replica riêng cho báo cáo** (hoặc đẩy dữ liệu qua CDC sang kho phân tích / data warehouse).

### 5.4 Tự bật lại Primary cũ sau sự cố mà không chạy `pg_rewind`

- **Triệu chứng:** Primary cũ hồi phục, quản trị viên khởi động lại PostgreSQL nhưng nó từ chối kết nối vào Primary mới, log báo lỗi lịch sử timeline phân kỳ (`requested timeline 2 does not contain minimum recovery point`). Tệ hơn, nếu có service nào còn trỏ thẳng IP vào nó, dữ liệu sẽ bị ghi vào hai nơi.
- **Nguyên nhân:** Primary mới đã rẽ sang `Timeline 2`; Primary cũ còn vài bản ghi WAL chưa kịp gửi trên `Timeline 1`.
- **Cách phát hiện:** Kiểm tra `pg_is_in_recovery()` trên tất cả các node (nếu có 2 node cùng trả `false` là đang Split-Brain!).
- **Cách sửa:** Không bao giờ cho phép Primary cũ mở cổng nhận traffic từ ứng dụng; dùng Patroni với `use_pg_rewind: true` (kèm `wal_log_hints = on`) để tự động tua lại Primary cũ thành Replica sạch, hoặc dựng lại bằng `pg_basebackup`.

:::pitfall Tự viết script failover bằng ping mà thiếu Fencing
Một script giám sát đơn giản kiểu *"ping Primary 3 lần trượt thì chạy `pg_promote()` trên Replica"* là công thức hoàn hảo tạo ra **Split-Brain** khi đường mạng giữa máy giám sát và Primary bị chập chờn. Luôn dùng giải pháp dựa trên đồng thuận có khoá leader và fencing như **Patroni + etcd** (kèm Linux watchdog) hoặc dịch vụ quản lý như AWS RDS Multi-AZ / Aurora.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mọi cấu hình Replication là một cuộc mặc cả giữa ba trục: **RPO (không mất dữ liệu)**, **độ trễ ghi (latency)** và **tính sẵn sàng khi 1 node trục trặc**.

**So sánh các chế độ đồng bộ trên Streaming Physical Replication:**

| Chế độ | RPO khi Primary hỏng | Tác động lên độ trễ `COMMIT` | Ảnh hưởng khi 1 Replica chết | Phù hợp cho |
|---|---|---|---|---|
| **Bất đồng bộ** (`async`) | > 0 (có thể mất vài commit cuối) | Không tăng thêm | Primary chạy bình thường | Mặc định cho dữ liệu không phải tiền, log, nội dung |
| **Đồng bộ 1 Replica** (`on`) | **0** | +1 vòng mạng + `fsync` Replica | **Treo cứng mọi lệnh ghi trên Primary!** | Tránh dùng trên production |
| **Đồng bộ Quorum** (`ANY 1 (r1, r2)`, `on`) | **0** | +1 vòng mạng tới Replica nhanh nhất | Primary vẫn ghi bình thường qua Replica còn lại | **Khuyến nghị** cho thanh toán, ví tiền, đơn hàng (cùng region) |
| **Đồng bộ `remote_apply`** | **0** + đọc thấy ngay trên Replica đồng bộ | Cao nhất (chờ mạng + `fsync` + replay) | Nhẹ nếu dùng Quorum | Luồng cực ít ghi nhưng yêu cầu đọc nhất quán mạnh từ Replica |

**So sánh Streaming Physical Replication vs Logical Replication:**

| Tiêu chí | Streaming Physical | Logical (Pub/Sub) |
|---|---|---|
| Đơn vị sao chép | Cả cụm, mức byte page WAL | Chọn từng bảng, mức thao tác dòng |
| Quyền trên Replica | Chỉ đọc (Hot Standby) | Ghi được, tạo index phụ riêng được |
| Phiên bản PostgreSQL | Bắt buộc cùng major version & kiến trúc CPU | Khác major version được (vd PG 15 → PG 17) |
| Sao chép DDL & Sequence | Tự động 100% | **Không** (phải tự quản lý) |
| Mục đích chính | High Availability (HA), chia tải đọc | Nâng cấp zero-downtime, đồng bộ chọn lọc, CDC |

**Khi nào KHÔNG nên dùng Read Replica hoặc Replication đồng bộ:**

- **Không dùng Replica để mở rộng tải GHI:** Nếu Primary đang chạm 90% CPU vì `INSERT/UPDATE`, thêm 5 Replica chỉ tốn thêm băng thông WAL chứ không giảm tải ghi cho Primary — lúc đó hãy xem bài [Partitioning và Sharding](database-partitioning-sharding).
- **Không bật Replication đồng bộ xuyên lục địa (cross-region) cho toàn cụm:** Mỗi vòng mạng liên vùng cộng thêm 50–150 ms vào **mọi** câu `COMMIT`, phá nát throughput của hệ thống OLTP. Chỉ bật đồng bộ trong cùng region (giữa các Availability Zone cách nhau 1–2 ms) và để replica liên vùng chạy bất đồng bộ cho dự phòng thảm hoạ (DR).

Cây quyết định nhanh khi thiết kế cụm PostgreSQL:

```text
Mục tiêu chính của bạn là gì?
  |-- Chống xoá nhầm / lỗi logic --> Backup + WAL Archive (PITR)
  |-- Mở rộng lưu lượng GHI      --> Tối ưu SQL/Index -> Sharding
  +-- Chịu lỗi (HA) / Mở rộng ĐỌC
        |
        |-- Cần RPO = 0 (tiền, ví, đơn hàng)?
        |     |-- >= 2 replica cùng region -> Sync Quorum ANY 1
        |     +-- Chỉ có 1 replica         -> Thêm replica rồi Sync
        +-- Chấp nhận RPO > 0 (vài giây)   -> Async + Read-Your-Writes
```

## 7. Vận hành production

Vận hành một cụm Replication an toàn đòi hỏi đo lường liên tục ba thứ: **độ trễ phát lại**, **slot giữ WAL**, và **diễn tập failover thật**.

### 7.1 Câu SQL chẩn đoán và bộ ngưỡng Alert

Chạy trên **Primary** để nhìn toàn cảnh mọi Replica theo thời gian thực (PostgreSQL 10+ có sẵn 3 cột lag theo từng công đoạn):

```sql
SELECT application_name, state, sync_state,
       write_lag, flush_lag, replay_lag,
       pg_wal_lsn_diff(pg_current_wal_lsn(), replay_lsn) AS replay_lag_bytes
FROM pg_stat_replication;
```

Nếu đo trên **Replica**, chú ý bẫy phổ biến: câu `SELECT now() - pg_last_xact_replay_timestamp();` sẽ tăng vọt thành hàng giờ vào ban đêm khi Primary **không có giao dịch ghi nào**, khiến alert báo động giả! Để đo chính xác trên Replica, luôn kết hợp đo theo byte LSN từ Primary hoặc cho một job định kỳ ghi một dòng **heartbeat** (nhịp tim) mỗi giây vào bảng nhỏ trên Primary.

| Metric cần giám sát | Nguồn đo | Ngưỡng Warning / Critical (gợi ý) | Hành động ngay |
|---|---|---|---|
| `replay_lag` (Replica API) | `pg_stat_replication` | Warn > 2s · Crit > 10s | Kiểm tra query xung đột (`pg_stat_database_conflicts`) hoặc tạm rút khỏi pool đọc |
| `replay_lag_bytes` | `pg_wal_lsn_diff` | Warn > 512 MB · Crit > 2 GB | Kiểm tra job bulk update / `CREATE INDEX` trên Primary |
| Inactive Slot WAL | `pg_replication_slots` | `active = false` > 15 phút hoặc > 10 GB | Kiểm tra consumer/replica; xoá slot thừa trước khi đầy đĩa |
| `pg_wal` disk usage | OS / `pg_ls_waldir()` | Warn > 70% · Crit > 85% | Kiểm tra slot chết hoặc `archive_command` lỗi |
| Trạng thái `sync_state` | `pg_stat_replication` | Không còn node `quorum`/`sync` | Kiểm tra ngay các Replica đồng bộ trước khi mất hết quorum |

### 7.2 Quy trình diễn tập Switchover và Failover định kỳ

Một cấu hình failover chưa từng chạy thử dưới tải thật là một canh bạc. Mỗi quý, thực hiện diễn tập trên staging (giống cấu hình production) trong khi chạy load test ghi liên tục các bản ghi có số thứ tự tăng dần:

1. **Diễn tập chuyển chủ có kế hoạch (Switchover):** Chạy `patronictl switchover --leader db-1 --candidate db-2`. Đo chính xác thời gian lỗi ghi trên ứng dụng (RTO thực tế).
2. **Diễn tập chết cứng đột ngột (Failover):** Ngắt nguồn/mạng đột ngột máy Primary (không graceful shutdown). Kiểm tra Patroni từ chối promote nếu Replica có độ trễ vượt `maximum_lag_on_failover`.
3. **Đếm số giao dịch bị mất (RPO thật):** So sánh danh sách mã giao dịch mà load test đã nhận `HTTP 200 / COMMIT OK` với bảng trên Primary mới. Với Quorum đồng bộ `ANY 1`, số dòng thiếu phải đúng bằng **0**.
4. **Kiểm tra khả năng tự hồi phục của Spring Boot:** Xác nhận HikariCP tự loại connection chết và chuyển sang Primary mới mà **không cần restart pod** (nhờ `targetServerType=primary` và `socketTimeout`).
5. **Xác nhận `pg_rewind`:** Bật lại node cũ, kiểm tra Patroni tự tua lại lịch sử và đưa nó quay về làm Replica sạch.

## 8. Checklist khi Review PR và cấu hình Replication

Dùng 6 điểm kiểm tra này trước khi gộp PR liên quan tới Read/Write routing hoặc thay đổi cấu hình cụm database:

- **Có bọc `LazyConnectionDataSourceProxy` quanh `AbstractRoutingDataSource` chưa?** Nếu chưa, mọi truy vấn `@Transactional(readOnly = true)` vẫn âm thầm đánh vào Primary.
- **Mọi luồng đọc để ra quyết định ghi (trừ tiền, trừ kho, kiểm tra trùng) có chạy trên Primary không?** Tuyệt đối không đặt `@Transactional(readOnly = true)` cho các bước đọc làm tiền đề cho lệnh ghi.
- **Các luồng user vừa tạo/sửa xong chuyển trang ngay đã xử lý Read-Your-Writes chưa?** Kiểm tra cửa sổ sticky hoặc kiểm tra LSN đã lớn hơn `replay_lag` p99 thực tế chưa.
- **JDBC URL đã có `socketTimeout`, `connectTimeout` và `targetServerType` chưa?** Đảm bảo ứng dụng không treo hàng phút khi Primary sập đột ngột.
- **Mọi Replication Slot mới (Replica hoặc Debezium CDC) đã có `max_slot_wal_keep_size` và alert chưa?** Không bao giờ tạo slot mà thiếu ngưỡng chặn đầy đĩa.
- **Cụm bật đồng bộ đã dùng Quorum `ANY 1 (r1, r2)` từ 2 Replica trở lên chưa?** Không cấu hình đồng bộ chỉ với duy nhất 1 Replica.

## 9. Góc phỏng vấn

:::interview "Streaming Replication đồng bộ và bất đồng bộ trong PostgreSQL hoạt động thế nào? Replication Lag đến từ đâu?"
Trả lời theo đúng đường đi vật lý của WAL:

- **Cơ chế Streaming Physical Replication:** Primary ghi thay đổi vào WAL (gắn mốc LSN); tiến trình **`walsender`** stream WAL sang **`walreceiver`** trên Replica ghi xuống đĩa; tiến trình **`startup`** (đơn luồng) phát lại (*replay*) vào các page dữ liệu.
- **Bất đồng bộ (mặc định):** Primary trả `COMMIT OK` ngay sau khi WAL đã flush xuống đĩa của **chính nó** → độ trễ thấp, không phụ thuộc Replica, nhưng có `replication lag` và khi Primary chết sẽ mất các commit chưa kịp gửi (`RPO > 0`).
- **Đồng bộ (`synchronous_standby_names`):** Primary đợi Replica đồng bộ xác nhận tuỳ theo `synchronous_commit`: `remote_write` (OS cache), `on` (đã flush xuống đĩa Replica — `RPO = 0` nhưng **chưa chắc đọc thấy ngay**), `remote_apply` (đã replay xong — đọc thấy ngay). Trên production phải dùng Quorum `ANY 1 (r1, r2)` để 1 Replica chết không làm treo Primary, và có thể hạ `SET LOCAL synchronous_commit = local` theo từng transaction ít quan trọng.
- **Ba nguồn gây Lag:** Đường truyền mạng / lượng WAL lớn đột biến (bulk update, tạo index); tiến trình `startup` replay 1 luồng chậm hơn Primary ghi song song; và **xung đột với truy vấn đọc dài trên Replica** khiến replay phải dừng chờ tới `max_standby_streaming_delay` (mặc định 30 giây).

**Follow-up hay gặp:**
- *"Nếu Replica đồng bộ duy nhất chết thì chuyện gì xảy ra trên Primary?"* → PostgreSQL **không** tự hạ xuống bất đồng bộ; mọi lệnh `COMMIT` đồng bộ trên Primary sẽ treo vô thời hạn cho tới khi Replica sống lại hoặc DBA đổi `synchronous_standby_names`. Đó là lý do bắt buộc dùng Quorum `ANY 1` với tối thiểu 2 Replica.
- *"Bật `hot_standby_feedback = on` giải quyết gì và gây ra tác dụng phụ nào?"* → Nó giúp Replica báo Primary không chạy `VACUUM` xoá các tuple mà truy vấn dài trên Replica đang cần, tránh lỗi `conflict with recovery` và giảm lag; đánh đổi là **Primary bị tích tụ dead tuple (table bloat)** nếu báo cáo trên Replica chạy quá lâu.

**Bị trừ điểm:** Khẳng định bật replication đồng bộ (`synchronous_commit = on`) thì đọc trên Replica lúc nào cũng thấy dữ liệu mới ngay lập tức (chỉ đúng với `remote_apply`), hoặc cấu hình đồng bộ chỉ với 1 Replica.
:::

:::interview "Người dùng vừa đặt hàng xong mở danh sách đơn không thấy vì Replication Lag — xử lý Read-Your-Writes thế nào?"
Phân tích nguyên nhân là ứng dụng ghi vào Primary rồi đọc ngay trên Replica bất đồng bộ chưa kịp replay WAL. Bốn chiến lược theo độ chặt tăng dần:

1. **Sticky-to-Primary trong cửa sổ ngắn:** Sau thao tác ghi, gắn cờ thời gian ghi vào session/cookie ký số hoặc Redis (TTL 5–10 giây lớn hơn lag p99) để các request đọc kế tiếp của chính user đó đi về Primary.
2. **Phân loại luồng đọc:** Luồng nhạy cảm (xác nhận đơn, số dư ví, mọi đọc để ra quyết định ghi) luôn đi Primary; chỉ định tuyến danh sách, tìm kiếm, báo cáo sang Replica.
3. **Định tuyến theo LSN:** Ghi xong lấy `pg_current_wal_lsn()` gắn vào token; trước khi đọc trên Replica kiểm tra `pg_last_wal_replay_lsn() >= token`, chưa kịp thì chờ ngắn hoặc fallback về Primary.
4. **`synchronous_commit = remote_apply`** cho luồng đặc biệt, hoặc cập nhật trực tiếp UI bằng response vừa ghi (optimistic UI).

Trong Spring Boot, triển khai bằng `AbstractRoutingDataSource` bọc bên trong **`LazyConnectionDataSourceProxy`** để hoãn mượn connection cho tới khi cờ `@Transactional(readOnly = true)` đã sẵn sàng.

**Follow-up hay gặp:**
- *"Khi có nhiều Replica, làm sao tránh việc user F5 lúc thấy đơn mới, lúc lại thấy dữ liệu cũ (vi phạm Monotonic Reads)?"* → Gắn cố định mỗi user/session vào cùng một Replica (consistent routing theo `userId`), hoặc kẹp mốc LSN lớn nhất user từng đọc để từ chối Replica nào đang có `replay_lsn` nhỏ hơn mốc đó.
- *"Đo replication lag bằng `now() - pg_last_xact_replay_timestamp()` có điểm mù nào?"* → Khi Primary không có giao dịch ghi nào (như ban đêm), giá trị này tăng liên tục dù Replica hoàn toàn không trễ. Cần đo `replay_lag` và `pg_wal_lsn_diff` trên `pg_stat_replication` ở Primary, hoặc tạo bảng heartbeat ghi định kỳ mỗi giây.

**Bị trừ điểm:** Đẩy toàn bộ câu `SELECT` sang Replica mà không phân tách luồng đọc-để-ghi và không xử lý Read-Your-Writes, hoặc khuyên dùng `Thread.sleep(2000)` để chờ Replica bắt kịp.
:::

:::interview "Failover khi Primary chết: mất dữ liệu và Split-Brain xảy ra thế nào, phòng tránh ra sao?"
- **Mất dữ liệu (`RPO > 0`):** Xảy ra với replication bất đồng bộ khi Primary đã trả `COMMIT OK` nhưng ổ đĩa hỏng trước khi kịp gửi WAL sang Replica. Khi promote Replica, những giao dịch đó biến mất. Khắc phục cho dữ liệu tiền bằng Quorum đồng bộ `ANY 1`.
- **Split-Brain:** Primary cũ thực chất chưa chết (chỉ bị cô lập mạng với bộ giám sát). Nếu Replica được promote trong khi Primary cũ vẫn nhận ghi, cụm xuất hiện **2 Primary cùng lúc**, dữ liệu rẽ thành 2 nhánh không gộp được.
- **Phòng tránh (Patroni + etcd):** Dùng cơ chế đồng thuận giữ **leader key** có TTL (30 giây); Primary mất kết nối tới etcd sẽ **tự hạ xuống chế độ chỉ đọc** (fencing) *trước khi* khoá hết hạn; kết hợp Linux **watchdog** để ép reboot nếu agent bị treo; ứng dụng kết nối qua điểm định tuyến duy nhất hoặc PgJDBC `targetServerType=primary` kèm `socketTimeout`.

**Follow-up hay gặp:**
- *"Primary cũ sống lại sau failover thì đưa nó trở lại cụm thế nào?"* → Vì Primary mới đã rẽ sang **Timeline** mới, không được mở lại quyền ghi cho Primary cũ. Trích xuất các giao dịch bị lệch để đối soát nếu cần, sau đó chạy **`pg_rewind`** (yêu cầu bật sẵn `wal_log_hints = on` hoặc checksums) để tua nó về đúng điểm rẽ nhánh rồi gia nhập làm Replica, hoặc dựng lại từ đầu bằng `pg_basebackup`.
- *"Nếu cụm etcd mất đa số trong khi các máy PostgreSQL vẫn khoẻ thì chuyện gì xảy ra?"* → Primary không gia hạn được leader key nên sẽ tự hạ xuống chỉ đọc (ngừng ghi) để tuyệt đối tránh Split-Brain.

**Bị trừ điểm:** Nói "failover tự động nên không mất dữ liệu", tự viết script failover bằng lệnh ping không có fencing, hoặc khởi động lại Primary cũ cho nhận traffic mà không rewind.
:::

## Key takeaways

- Streaming Physical Replication gửi WAL từ `walsender` sang `walreceiver`, tiến trình `startup` 1 luồng replay vào page; Replica chỉ đọc, không thay Backup.
- `synchronous_commit = on` giữ `RPO = 0` nhưng chưa chắc đọc thấy ngay (cần `remote_apply`); dùng Quorum `ANY 1 (r1, r2)` để 1 Replica chết không treo Primary.
- Logical Replication sao chép mức dòng qua `PUBLICATION`/`SUBSCRIPTION`, chạy được giữa các major version nhưng không sao chép DDL và giá trị sequence.
- Xử lý Read-Your-Writes bằng sticky-to-primary, phân loại đọc hoặc LSN; Spring Boot phải bọc `AbstractRoutingDataSource` trong `LazyConnectionDataSourceProxy`.
- Lag đến từ mạng/WAL đột biến, replay 1 luồng và xung đột query dài trên Replica; luôn đặt `max_slot_wal_keep_size` tránh slot chết làm đầy đĩa Primary.
- Chống Split-Brain bằng Patroni + etcd (leader lease, tự hạ cấp, Linux watchdog), dùng `pg_rewind` khi Primary cũ quay lại và diễn tập failover đo RTO/RPO thật.
