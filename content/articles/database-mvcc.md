---
id: art-database-mvcc
slug: database-mvcc
title: "MVCC trong PostgreSQL: phiên bản dòng, snapshot, VACUUM và transaction ID wraparound"
summary: "Giải phẫu MVCC PostgreSQL từ cấu trúc tuple (xmin, xmax, ctid) trong Heap Page, thuật toán Snapshot visibility, cơ chế VACUUM/Autovacuum/Freeze chống wraparound 32-bit, so sánh Undo Log của InnoDB và vận hành production."
topic: database
subtopic: "MVCC"
level: advanced
readTimeMin: 36
tags: [mvcc, postgresql, snapshot, vacuum, autovacuum, bloat, wraparound, innodb]
updatedAt: 2026-12-19
relatedQuestions: [q-database-24, q-database-25]
relatedArticles: [database-locking, database-isolation-levels, database-replication, database-zero-downtime-migration]
---

Trên PostgreSQL, một truy vấn báo cáo chạy 8 phút vẫn không hề chặn hàng nghìn đơn hàng đang cập nhật tồn kho mỗi giây, và các đơn hàng đó cũng không làm sai lệch số liệu báo cáo. Nhưng chỉ cần một phiên admin mở transaction rồi quên đóng qua đêm, bảng 200.000 dòng có thể phình thành **18 GB**, truy vấn chậm dần từng ngày, và tệ nhất là database tự **ngừng nhận toàn bộ lệnh ghi** để chống mất dữ liệu. Hiểu tận gốc cơ chế lưu trữ nhiều phiên bản (**MVCC**), cách **Snapshot** chọn dòng và vòng đời **VACUUM** là ranh giới giữa người chỉ biết gọi JPA với một Senior vận hành PostgreSQL an toàn trên production.

*(Đã quen cơ bản về `xmin`/`xmax` và Snapshot? Bạn có thể nhảy thẳng tới Mục 3–4 cho cơ chế VACUUM/Wraparound và tinh chỉnh bảng nóng, hoặc Mục 7 cho runbook vận hành production.)*

## 1. Tổng quan: bài toán và bản chất của MVCC

Mục này giải thích bài toán đồng thời mà MVCC giải quyết và nguyên lý lưu nhiều phiên bản dòng thay vì khoá đọc/ghi.

### 1.1 Vấn đề thực tế trên production

Ba hiện tượng xảy ra liên tiếp trên cụm PostgreSQL của **ShopNow** trong một quý:

- **Báo cáo không chặn đặt hàng:** Truy vấn đối soát doanh thu cuối ngày chạy 8 phút trên bảng `orders` ở mức Repeatable Read. Trong lúc đó, khách hàng vẫn đặt đơn và cập nhật trạng thái bình thường, còn báo cáo vẫn trả đúng con số nhất quán tại thời điểm bắt đầu.
- **Bảng nhỏ nhưng nặng 18 GB:** Bảng `inventory` chỉ có đúng **200.000 dòng** hoạt động, nhưng kiểm tra dung lượng chiếm tới **18 GB** trên đĩa; mọi câu `SELECT` đều chậm dần qua từng tuần dù không thêm cột hay thêm dòng.
- **Cảnh báo đỏ trong log:** Log PostgreSQL đột ngột phun dòng `WARNING: database "shopnow" must be vacuumed within 39812400 transactions`. Nếu bỏ qua, PostgreSQL sẽ chủ động **khoá cứng mọi lệnh ghi** để bảo vệ toàn bộ dữ liệu.

Cả ba hiện tượng tưởng chừng rời rạc này đều bắt nguồn từ đúng một thiết kế cốt lõi: **MVCC**.

### 1.2 MVCC là gì và nguyên lý cốt lõi

Ở các hệ quản trị CSDL cổ điển dùng **Two-Phase Locking (2PL)**, người đọc phải giữ khoá chia sẻ (shared lock) và người ghi phải giữ khoá độc quyền (exclusive lock) — hệ quả là đọc chặn ghi và ghi chặn đọc.

**MVCC (*Multi-Version Concurrency Control*)** phá bỏ nút thắt đó bằng nguyên lý đơn giản: **không sửa đè dòng dữ liệu tại chỗ, mà tạo ra nhiều phiên bản vật lý của cùng một dòng**.

- Mỗi phiên bản vật lý của một dòng trong bảng Heap được gọi là một **tuple**.
- Trong PostgreSQL, một lệnh `UPDATE` thực chất là **`INSERT` một tuple mới** + **đánh dấu tuple cũ đã bị thay thế**; còn lệnh `DELETE` chỉ đánh dấu tuple cũ là đã bị xoá chứ không xoá vật lý ngay.
- Mỗi truy vấn đọc dữ liệu thông qua một **snapshot** (ảnh chụp danh sách các transaction đã hoàn tất tại một thời điểm) để lọc ra đúng tuple hợp lệ với mình. Người đọc nhìn tuple cũ, người ghi tạo tuple mới — **đọc không chặn ghi, ghi không chặn đọc**.
- Khi không còn bất kỳ snapshot nào cần tới tuple cũ nữa, nó trở thành **dead tuple** (dòng chết) và cần tiến trình **VACUUM** dọn dẹp để tái sử dụng không gian trống.

Mọi bài toán hiệu năng và sự cố vận hành của PostgreSQL về sau đều quy về một câu hỏi duy nhất: **tốc độ sinh dead tuple có vượt quá tốc độ VACUUM dọn rác không, và có ai đang giữ chân VACUUM không?**

## 2. Giải phẫu Tuple trong Heap Page và cơ chế Snapshot Visibility

Mục này đi thẳng xuống bố cục byte của một dòng dữ liệu trên page 8 KB của PostgreSQL, theo dõi chuỗi phiên bản biến đổi qua `INSERT`/`UPDATE`/`DELETE`, và giải mã cách Snapshot quyết định transaction nào thấy dòng nào.

### 2.1 Cấu trúc một dòng (Tuple) trong Heap Page: `xmin`, `xmax`, `ctid`

Mỗi file bảng của PostgreSQL (**Heap**) gồm các **page 8 KB**. Mỗi page có mảng con trỏ ở đầu trang (**ItemId / Line Pointer**) trỏ xuống vùng chứa các **Tuple** nằm ở cuối trang. Điểm cốt lõi của MVCC nằm trong **Tuple Header (23 byte)** gắn trước dữ liệu thật của mỗi phiên bản:

```text
Heap Page 0 (8 KB) của bảng inventory (product_id = 101):
+--------------------------------------------------------------------+
| Page Header | Line Pointers: [1]->T1  [2]->T2  [3]->T3             |
+--------------------------------------------------------------------+
|                       (vùng trống ở giữa)                          |
+--------------------------------------------------------------------+
| Tuple 3 (ctid=0,3) [SỐNG - hiện tại]                               |
|   Header: xmin=1010 | xmax=0    | ctid=(0,3) | infomask=COMMITTED  |
|   Data  : product_id=101, qty=8                                    |
+--------------------------------------------------------------------+
| Tuple 2 (ctid=0,2) [CHẾT sau khi tx cũ đóng]                       |
|   Header: xmin=1005 | xmax=1010 | ctid=(0,3) | infomask=COMMITTED  |
|   Data  : product_id=101, qty=9                                    |
+--------------------------------------------------------------------+
| Tuple 1 (ctid=0,1) [CHẾT sau khi tx cũ đóng]                       |
|   Header: xmin=900  | xmax=1005 | ctid=(0,2) | infomask=COMMITTED  |
|   Data  : product_id=101, qty=10                                   |
+--------------------------------------------------------------------+
```

Theo dõi vòng đời dòng `product_id = 101` qua 4 thao tác:
1. **`INSERT` (xid = 900):** Ghi `Tuple 1` với `xmin = 900`, `xmax = 0`, `ctid = (0,1)`.
2. **`UPDATE qty = 9` (xid = 1005):** Giữ nguyên `Tuple 1`, đặt `Tuple 1.xmax = 1005` và trỏ `Tuple 1.ctid -> (0,2)`. Chèn `Tuple 2` với `xmin = 1005`, `xmax = 0`, `ctid = (0,2)`.
3. **`UPDATE qty = 8` (xid = 1010):** Đánh dấu `Tuple 2.xmax = 1010`, trỏ `Tuple 2.ctid -> (0,3)` và chèn `Tuple 3` với `xmin = 1010`, `xmax = 0`.
4. **`DELETE` (xid = 1020):** Không tạo tuple mới; chỉ đặt `Tuple 3.xmax = 1020`.

Bốn chi tiết nội bộ cực kỳ quan trọng từ bố cục trên:

- **Transaction ID (`xid`) chỉ cấp khi có ghi:** Transaction chỉ đọc chỉ dùng *virtual xid* cục bộ, không tiêu thụ xid 32-bit thật. Do đó lưu lượng đọc lớn không đẩy hệ thống tới gần giới hạn wraparound.
- **Chuỗi `ctid` phục vụ HOT Update và ghi đồng thời:** Nếu bản `UPDATE` mới nằm trong cùng page 8 KB và không sửa cột nào có index (**HOT — Heap-Only Tuple**), B-Tree index vẫn chỉ trỏ vào `Tuple 1`, rồi executor tự lần theo `ctid` trong cùng page tới `Tuple 3` — vừa tránh sửa index, vừa cho phép dọn nhanh các tuple chết đầu chuỗi ngay trong page (**HOT pruning**) mà không cần đợi VACUUM. Khi hai transaction ghi cùng một dòng ở Read Committed, transaction đến sau thấy `xmax` đang chạy sẽ chờ; khi bên trước commit, nó lần theo `ctid` tới phiên bản mới nhất để đánh giá lại mệnh đề `WHERE`.
- **`t_infomask` và Hint Bits:** Muốn biết `xmin = 1005` đã commit hay rollback, PostgreSQL tra bảng trạng thái commit **`pg_xact`**. Để lần đọc sau khỏi tra lại `pg_xact`, tiến trình đọc đầu tiên sẽ ghi tắt kết quả (`COMMITTED` / `ABORTED`) ngay vào cờ **hint bit** trong `t_infomask` của tuple. *Điểm bất ngờ:* một câu `SELECT count(*)` ngay sau khi nạp 10 triệu dòng có thể gây **ghi đĩa** hàng loạt vì nó cập nhật hint bit và làm bẩn các page vừa đọc!
- **Rollback rẻ tức thì:** Nếu `xid = 1010` gọi `ROLLBACK`, PostgreSQL chỉ ghi trạng thái `ABORTED` vào `pg_xact` — `Tuple 3` lập tức vô hình, còn `Tuple 2` (dù có `xmax = 1010`) vẫn hoàn toàn sống sót vì `xmax` bị abort.

### 2.2 Snapshot (`xmin`, `xmax`, `xip_list`) và quy tắc quyết định Visibility

Khi báo cáo doanh thu (Transaction R, mức `REPEATABLE READ`) chạy song song với luồng trừ kho (Transaction W), cả hai tương tác với hai phiên bản khác nhau như sau:

```flow
title: Đọc không chặn ghi nhờ MVCC Snapshot trên PostgreSQL
actors: Report (R), PostgreSQL, Order (W)
Report (R) -> PostgreSQL: BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT qty FROM inventory WHERE id=101 | Chụp snapshot S1: W (1005) chưa tồn tại.
PostgreSQL --> Report (R): qty = 10 (Tuple 1: xmin=900, xmax=0) | R đọc bản v1 hoàn toàn không lấy row lock.
Order (W) -> PostgreSQL: UPDATE inventory SET qty = 9 WHERE id = 101 | W được cấp xid=1005; không phải chờ R.
PostgreSQL -> PostgreSQL: Tạo Tuple 2 (xmin=1005, qty=9), ghi Tuple 1.xmax = 1005 | Tuple 1 vẫn nằm nguyên trên page.
Order (W) -> PostgreSQL: COMMIT | Ghi COMMIT vào WAL & pg_xact; snapshot mới từ giờ sẽ thấy Tuple 2.
Report (R) -> PostgreSQL: SELECT lại dòng id = 101 trong cùng transaction | R vẫn dùng snapshot S1: xid 1005 nằm trong tương lai của S1.
PostgreSQL --> Report (R): qty = 10 (Tuple 1 vẫn hiển thị, Tuple 2 vô hình) | Báo cáo nhất quán trọn vẹn tại mốc bắt đầu.
note: Tuple 1 chỉ trở thành dead tuple dọn được sau khi R (và mọi snapshot cũ hơn 1005) kết thúc
```

**Một Snapshot thực chất chứa gì?** Snapshot **không** phải bản sao của bảng 100 GB — nó là một cấu trúc siêu nhỏ chỉ gồm 3 thông tin chụp tại thời điểm lấy snapshot:
1. **`xmin` (của snapshot):** `xid` nhỏ nhất đang còn chạy. Mọi `xid < snapshot.xmin` chắc chắn đã kết thúc (commit hoặc abort).
2. **`xmax` (của snapshot):** `xid` kế tiếp sẽ được cấp. Mọi `xid >= snapshot.xmax` đều thuộc "tương lai" và vô hình với snapshot này.
3. **`xip_list` (*xids in progress*):** Danh sách các `xid` nằm giữa `xmin` và `xmax` đang chạy dở tại đúng thời điểm chụp (cũng vô hình với snapshot này dù sau đó chúng có commit).

Minh hoạ trục `xid` với Snapshot `S = (xmin=1002, xmax=1008, xip_list=[1002, 1005])`:

```text
Trục XID: ... 900 .. [1002*] 1003 1004 [1005*] 1006 1007 | 1008 ...
                     ^                                     ^
              snapshot.xmin                         snapshot.xmax
         (< 1002: đã xong)  (* xip_list: đang chạy)   (tương lai)

Áp lên các Tuple khi Transaction dùng Snapshot S đọc bảng:
  - Tuple A (xmin=900,  xmax=1005): xmin đã commit (<1002); xmax=1005
    trong xip_list (chưa xong lúc chụp) ==> HIỂN THỊ (thấy bản cũ!)
  - Tuple B (xmin=1005, xmax=0)   : xmin=1005 nằm trong xip_list
    (vô hình với S dù 1005 commit sau đó)    ==> ẨN
  - Tuple C (xmin=1003, xmax=1004): cả xmin & xmax đã commit trước S
    và không thuộc xip_list                  ==> ẨN (đã bị thay thế)
```

Quy tắc **Visibility** rút gọn cho mọi phiên bản dòng: một tuple **hiển thị** với snapshot `S` khi và chỉ khi:
- `tuple.xmin` đã **committed** (theo `pg_xact`/hint bit) và **nằm trước `S`** (`< S.xmax` và không thuộc `S.xip_list`), **VÀ**
- `tuple.xmax` bằng `0`, **hoặc** `tuple.xmax` chưa commit / đã rollback, **hoặc** `tuple.xmax` thuộc tương lai của `S` (`>= S.xmax` hay nằm trong `S.xip_list`).

**Thời điểm chụp Snapshot theo Isolation Level:** Ở **Read Committed** (mặc định PostgreSQL), **mỗi câu lệnh SQL** chụp một snapshot mới. Ở **Repeatable Read** và **Serializable**, snapshot được chụp đúng một lần ở **câu lệnh đầu tiên** của transaction và giữ cố định tới khi `COMMIT`/`ROLLBACK` (xem chi tiết tại [Isolation level và anomaly](database-isolation-levels)).

## 3. VACUUM, Autovacuum, Visibility Map và Transaction ID Wraparound

Hiểu cơ chế tạo phiên bản rồi, mục này mổ xẻ bộ máy dọn rác của PostgreSQL: **VACUUM** làm chính xác những gì qua 4 pha, vì sao một phiên `idle in transaction` lại làm bảng phình hàng chục GB, và cơ chế **Freeze** bảo vệ database khỏi thảm hoạ **Transaction ID Wraparound** ra sao.

### 3.1 Quy trình 4 pha của VACUUM, Visibility Map và điều tiết Autovacuum

Khi `DELETE` hoặc `UPDATE` hàng triệu dòng, dung lượng file bảng trên đĩa **không tự giảm** vì các dead tuple vẫn nằm trong Heap page và các mục index vẫn trỏ tới chúng. Tiến trình nền **Autovacuum** (hoặc lệnh `VACUUM` thủ công) đảm nhiệm việc dọn dẹp dựa trên mốc **`xmin horizon`** (mốc `xid` cũ nhất còn có thể bị ai đó đọc thấy; chỉ những dead tuple có `xmax` commit **trước** mốc này mới được dọn).

Một chu kỳ `VACUUM` chuẩn đi qua **4 pha** (quan sát trực tiếp trong `pg_stat_progress_vacuum`):

1. **Quét Heap (`scanning heap`):** Duyệt các page của bảng nhưng **nhảy cóc bỏ qua** mọi page đã được đánh dấu bit **`all-visible`** trong **Visibility Map (VM)** (bản đồ 2 bit mỗi page cho biết toàn bộ tuple trên page đều thấy được bởi mọi snapshot hiện hành). Gom địa chỉ `TID` của các dead tuple vào RAM trong giới hạn `autovacuum_work_mem` (mặc định theo `maintenance_work_mem = 64 MB`). *Cải tiến phiên bản:* trước PostgreSQL 17, mỗi TID tốn 6 byte và bị trần cứng 1 GB RAM; từ **PostgreSQL 17+**, cấu trúc `TidStore` (radix tree) gọn hơn nhiều và gỡ bỏ trần 1 GB.
2. **Dọn Index (`vacuuming indexes`):** Với **từng index** trên bảng, quét toàn bộ cây index để gỡ bỏ các mục trỏ tới tập TID chết vừa gom. Bảng có 10 index phải quét đủ 10 cây — đây thường là pha tốn thời gian nhất. Nếu bộ nhớ `autovacuum_work_mem` bị đầy giữa chừng (trước PG 17), VACUUM buộc phải chạy pha dọn index **nhiều vòng lặp** (`index_vacuum_count > 1`).
3. **Dọn Heap (`vacuuming heap`):** Giải phóng line pointer của dead tuple, ghi dung lượng trống vào **Free Space Map (FSM)** để các lệnh `INSERT`/`UPDATE` sau tái sử dụng chỗ ngay trong bảng, đồng thời cập nhật bit **`all-visible`** và **`all-frozen`** trên Visibility Map (nhờ bit `all-visible` mà **Index-Only Scan** không cần quay vào Heap kiểm tra MVCC!).
4. **Cắt đuôi file (`truncating heap`):** Chỉ khi cuối file có chuỗi page hoàn toàn rỗng, VACUUM mới thử lấy khoá bảng ngắn để cắt bớt phần đuôi trả dung lượng cho hệ điều hành. Nếu khoảng trống nằm rải rác giữa file (trường hợp 99% ngoài thực tế), **VACUUM thường KHÔNG thu nhỏ kích thước file** — muốn lấy lại dung lượng đĩa phải viết lại bảng bằng `pg_repack` (trực tuyến) hoặc `VACUUM FULL` (khoá toàn bảng).

**Khi nào Autovacuum kích hoạt?** Ngưỡng mặc định:
`dead_tuples > autovacuum_vacuum_threshold + autovacuum_vacuum_scale_factor × số_dòng_sống`
Với giá trị mặc định **`50 + 20%`** (scale factor = `0.2`), một bảng **100 triệu dòng** phải tích tụ tới **20 triệu dead tuple** mới bắt đầu được dọn! Đó là lý do các bảng lớn hoặc cập nhật nóng bắt buộc phải đặt ngưỡng riêng theo từng bảng.

Ngoài ra, Autovacuum được điều tiết để không giành hết I/O của traffic thật: tối đa `autovacuum_max_workers` (mặc định **3** worker) chạy song song, chu kỳ đánh thức `autovacuum_naptime` (mặc định **1 phút**), đọc/ghi đủ `autovacuum_vacuum_cost_limit` (mặc định **200**) thì tạm nghỉ `autovacuum_vacuum_cost_delay` (mặc định **2 ms** từ PostgreSQL 12+). Trên ổ NVMe/SSD hiện đại, mức cost limit 200 là quá chậm cho bảng ghi nặng.

### 3.2 Vì sao Transaction chạy lâu (và Replica) chặn VACUUM gây Bloat

Đây chính là nguyên nhân khiến bảng `inventory` 200.000 dòng của ShopNow phình thành **18 GB** ở Mục 1.1:

```flow
title: Một phiên idle in transaction giữ xmin horizon làm bảng phình 18 GB
actors: Admin Tool (T0), PostgreSQL, Orders Traffic, Autovacuum
Admin Tool (T0) -> PostgreSQL: BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT ... | Mở tool rồi bỏ quên cả ngày; giữ snapshot cũ (xmin horizon bị đóng đinh).
Orders Traffic -> PostgreSQL: UPDATE inventory ... (hàng triệu lượt/ngày) | Mỗi lượt tạo 1 tuple mới và để lại 1 tuple cũ trên bảng + index.
Autovacuum -> PostgreSQL: Chạy VACUUM inventory theo lịch
PostgreSQL --> Autovacuum: 0 dead tuple dọn được! | Mọi tuple cũ có thể vẫn cần cho snapshot của T0 nên cấm xoá.
Orders Traffic -> PostgreSQL: SELECT * FROM inventory WHERE product_id = 101 | Phải quét qua hàng nghìn phiên bản chết để tìm đúng 1 bản sống.
PostgreSQL --> Orders Traffic: Truy vấn chậm dần, bảng phình lên 18 GB | Kể cả sau khi cắt T0, 18 GB file vẫn không tự co lại nếu không repack.
```

**Bốn nguồn giữ `xmin horizon` cần rà soát khi `n_dead_tup` không chịu giảm:**

1. **Phiên trong cùng database còn giữ snapshot hoặc `xid`** (session `idle in transaction`, truy vấn BI/báo cáo chạy nhiều giờ, cursor mở không đóng).
2. **Prepared Transaction treo** từ giao dịch phân tán 2PC (`pg_prepared_xacts`) chưa `COMMIT PREPARED` hay `ROLLBACK PREPARED`.
3. **Read Replica bật `hot_standby_feedback = on`** đang chạy query dài, hoặc **physical replication slot** của một replica đã chết nhưng vẫn còn lưu giá trị `xmin` cũ.
4. *(Phân biệt để tránh chẩn đoán nhầm)* **Logical replication slot** (dùng cho CDC như Debezium) giữ **`catalog_xmin`** — nó chỉ cản VACUUM dọn các bảng hệ thống (`pg_catalog`), **không** cản bảng nghiệp vụ như `inventory`, nhưng rủi ro lớn nhất của slot logical bỏ quên là giữ file **WAL** phình tới khi đầy cứng ổ đĩa.

Một bẫy rất tinh vi đo thực tế trên **PostgreSQL 16** với **PgJDBC**: không phải phiên `idle in transaction` nào cũng giống nhau — đừng suy đoán từ isolation level mà hãy nhìn thẳng cột `backend_xmin` và `backend_xid`:

| Trạng thái phiên đang `idle in transaction` | Chặn VACUUM? | Cột giữ mốc |
|---|---|---|
| Đã chạy câu ghi (`INSERT`/`UPDATE`/`DELETE`) hoặc `SELECT ... FOR UPDATE` | **Có** | `backend_xid` |
| `REPEATABLE READ` hoặc `SERIALIZABLE` đã chạy câu lệnh đầu tiên | **Có** | `backend_xmin` |
| Còn giữ `CURSOR` đang mở | **Có** | `backend_xmin` |
| `READ COMMITTED` chỉ đọc, chạy qua **extended protocol (mặc định PgJDBC)** | **Có** | `backend_xmin` (giữ snapshot câu gần nhất!) |
| `READ COMMITTED` chỉ đọc, chạy qua simple protocol (gõ thẳng `psql`) | Không | Cả hai đều `NULL` |

Chi tiết dòng thứ tư rất hay đánh lừa dev Java: khi test thử trên `psql`, phiên `READ COMMITTED` chỉ đọc không chặn VACUUM, nhưng khi chạy từ ứng dụng Spring Boot dùng PgJDBC (giao thức extended Parse/Bind/Execute), ngay cả khi bạn đã đóng `ResultSet`, snapshot của câu truy vấn gần nhất vẫn bị giữ cho tới khi connection chạy câu tiếp theo hoặc kết thúc transaction!

### 3.3 Transaction ID Wraparound và cơ chế Freeze trên vòng tròn 32-bit

`xid` của PostgreSQL là số nguyên **32-bit không dấu** (chỉ có khoảng **4,29 tỷ** giá trị) được so sánh theo **số học đồng hồ vòng tròn**: đứng ở `xid` hiện tại, ~2,1 tỷ giá trị phía sau là **quá khứ** (hiển thị được) và ~2,1 tỷ giá trị phía trước là **tương lai** (ẩn đi):

```text
                      Vòng tròn 32-bit XID (~4 tỷ)
                         current_xid (hiện tại)
                                   |
                       .-----------+-----------.
                QUÁ KHỨ (~2 tỷ)    |    TƯƠNG LAI (~2 tỷ)
               (nhìn thấy được)    |      (vô hình)
                     /             |             \
                    |   Tuple cũ   |              |
                    |   xmin=900   |              |
                     \             v             /
                       '-----------+-----------'
                 Ranh giới wraparound (~2 tỷ xid trước)
          Nếu không FREEZE trước khi chạm đáy, tuple cũ sẽ lật
          sang nửa TƯƠNG LAI và "biến mất" khỏi mọi câu SELECT!
```

Với hệ thống giao dịch lớn đốt vài trăm triệu xid ghi mỗi ngày, chỉ sau vài tuần `current_xid` sẽ quay nửa vòng. Để tuple cũ không bao giờ lật sang "tương lai", VACUUM thực hiện **Freeze** (đóng băng): gắn cờ `Frozen` lên tuple (coi như "cũ hơn mọi transaction, hiển thị với tất cả mọi người" mà không cần so sánh số `xid` nữa) và bật bit **`all-frozen`** trên Visibility Map (từ PostgreSQL 9.6+) để lần quét chống wraparound sau bỏ qua hoàn toàn các page ít thay đổi.

Năm mốc tuổi `xid` (`age(relfrozenxid)` / `age(datfrozenxid)`) mà mọi Senior vận hành PostgreSQL phải nắm:

| Mốc tuổi XID | Tham số / Mặc định | Hành vi của PostgreSQL |
|---|---|---|
| **50 triệu** | `vacuum_freeze_min_age` | VACUUM thường tiện tay freeze các tuple cũ hơn 50M trên những page nó ghé qua. |
| **150 triệu** | `vacuum_freeze_table_age` | VACUUM chuyển sang chế độ **tích cực (aggressive)**: quét mọi page chưa có bit `all-frozen`, kể cả page không có dead tuple. |
| **200 triệu** | `autovacuum_freeze_max_age` | Ép chạy **autovacuum chống wraparound** kể cả khi bạn đã tắt autovacuum. *Lưu ý:* worker chống wraparound **không tự nhường** khi có `ALTER TABLE` chờ lock! |
| **Còn ~40 triệu tới trần 2 tỷ** | *(cứng trong engine)* | Bắt đầu phun cảnh báo `database must be vacuumed within N transactions` vào log và client. |
| **Còn ~3 triệu tới trần 2 tỷ** | *(cứng trong engine)* | **Từ chối mọi lệnh cấp xid mới** (dừng toàn bộ lệnh ghi) để bảo toàn dữ liệu; phải khởi động single-user mode để `VACUUM FREEZE`. |

*(Cơ chế tương tự cũng tồn tại cho **MultiXact ID** — sinh ra khi nhiều transaction cùng giữ khoá chia sẻ trên một dòng — với bộ tham số `*_multixact_*` riêng).*

## 4. Triển khai thực tế và kiểm chứng trên PostgreSQL 16+ & Spring Boot

Mục này thực hành quan sát trực tiếp phiên bản tuple, tinh chỉnh autovacuum cho bảng nóng của **ShopNow**, đo bloat chính xác bằng `pgstattuple` và kiểm chứng hành vi MVCC bằng Testcontainers.

### 4.1 Quan sát trực tiếp `ctid`, `xmin`, `xmax` và đo Bloat thật

Bạn có thể nhìn tận mắt `UPDATE` tạo tuple mới bằng cách truy vấn các cột hệ thống ẩn `ctid`, `xmin`, `xmax`:

```sql
SELECT ctid, xmin, xmax, product_id, qty
FROM inventory WHERE product_id = 101;
--  ctid  | xmin | xmax | product_id | qty
--  (0,7) | 1010 |    0 |        101 |   8

UPDATE inventory SET qty = qty - 1 WHERE product_id = 101;

SELECT ctid, xmin, xmax, product_id, qty
FROM inventory WHERE product_id = 101;
--  ctid   | xmin | xmax | product_id | qty
--  (0,12) | 1011 |    0 |        101 |   7   -- ctid đã nhảy sang slot mới!
```

Khi nghi ngờ bảng bị bloat, đừng chỉ nhìn `n_dead_tup` (vì cột đó chỉ đếm dòng chết **chưa được dọn**, không đếm khoảng trống rải rác đã dọn xong nhưng chưa trả đĩa). Hãy đo bằng extension `pgstattuple` (hoặc `pgstattuple_approx` nhanh hơn cho bảng lớn):

```sql
CREATE EXTENSION IF NOT EXISTS pgstattuple;

SELECT pg_size_pretty(table_len) AS total_size,
       tuple_percent, dead_tuple_percent, free_percent
FROM pgstattuple('inventory');
-- total_size | tuple_percent | dead_tuple_percent | free_percent
-- 18 GB      |           0.9 |                0.2 |         98.4
```

Kết quả `free_percent = 98.4` chứng minh 98% của 18 GB là khoảng trống rải rác (dữ liệu sống thực chỉ ~170 MB). Để thu hồi dung lượng trực tuyến không chặn traffic, dùng **`pg_repack`**:

```bash
pg_repack --host=db-primary --dbname=shopnow --table=public.inventory \
  --jobs=2 --wait-timeout=10
```

Bốn điều kiện bắt buộc trước khi chạy `pg_repack`: (1) bảng phải có `PRIMARY KEY` hoặc `UNIQUE` trên cột `NOT NULL`; (2) ổ đĩa còn trống ít nhất bằng dung lượng dữ liệu thật + index của bảng; (3) luôn đặt `--wait-timeout` và chạy ngoài giờ cao điểm vì nó cần 2 lần lấy khoá bảng cực ngắn ở đầu và cuối để tráo bảng; (4) **phải diệt xong nguyên nhân giữ `xmin horizon` trước**, nếu không vài tuần sau bảng sẽ phình lại y cũ.

### 4.2 Tinh chỉnh Autovacuum theo bảng nóng & Integration Test kiểm chứng MVCC

Với bảng `inventory` nhỏ nhưng cập nhật dày đặc của ShopNow, hạ `autovacuum_vacuum_scale_factor` xuống `0.01` (dọn ngay khi dead tuple vượt 1% thay vì 20%) và hạ `fillfactor = 80` để chừa 20% chỗ trống trong mỗi page 8 KB cho **HOT Update** (không phải cập nhật B-Tree index):

```sql
ALTER TABLE inventory SET (
    autovacuum_vacuum_scale_factor = 0.01,
    autovacuum_vacuum_threshold    = 1000,
    autovacuum_vacuum_cost_limit   = 1000, -- nới tốc độ dọn cho bảng nóng trên SSD
    fillfactor = 80                        -- chừa 20% chỗ trống mỗi page cho HOT Update
);
```

Đoạn JUnit 5 + Testcontainers dưới đây tái hiện trực tiếp cơ chế MVCC giữa hai transaction chạy song song: Transaction đọc (`REPEATABLE READ`) vẫn thấy giá trị cũ dù Transaction ghi đã `UPDATE` + `COMMIT` và `ctid` đã đổi sang slot mới:

```java
@SpringBootTest
@Testcontainers
class MvccSnapshotIT {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres =
        new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired PlatformTransactionManager txManager;
    @Autowired JdbcClient jdbc;

    @Test
    void repeatableReadSeesOldTupleWhileWriterCreatesNewCtid() {
        jdbc.sql("INSERT INTO inventory (product_id, qty) VALUES (101, 10)").update();
        var rrTx = new TransactionTemplate(txManager);
        rrTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        var writerTx = new TransactionTemplate(txManager);
        writerTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        rrTx.executeWithoutResult(status -> {
            String ctidBefore = jdbc.sql("SELECT ctid::text FROM inventory WHERE product_id = 101")
                .query(String.class).single();

            // Transaction W độc lập cập nhật và COMMIT ngay giữa lúc R đang mở
            String ctidAfterWrite = writerTx.execute(s -> {
                jdbc.sql("UPDATE inventory SET qty = 9 WHERE product_id = 101").update();
                return jdbc.sql("SELECT ctid::text FROM inventory WHERE product_id = 101")
                    .query(String.class).single();
            });

            int qtySeenByReader = jdbc.sql("SELECT qty FROM inventory WHERE product_id = 101")
                .query(Integer.class).single();

            assertThat(ctidAfterWrite).isNotEqualTo(ctidBefore); // UPDATE tạo tuple mới ở ctid mới
            assertThat(qtySeenByReader).isEqualTo(10);           // R vẫn đọc tuple cũ theo snapshot
        });
    }
}
```

## 5. Bẫy thường gặp và sự cố

### 5.1 Transaction bỏ quên hoặc Physical Replication Slot chết giữ `xmin horizon`

- **Triệu chứng:** `n_dead_tup` tăng liên tục ngày qua ngày dù `last_autovacuum` vẫn cập nhật; log autovacuum báo `dead but not yet removable` rất lớn; bảng và index phình to, query chậm dần.
- **Nguyên nhân:** Một phiên `idle in transaction` (kể cả Read Committed chỉ đọc qua PgJDBC), truy vấn BI chạy nhiều giờ, prepared transaction treo, hoặc replica bật `hot_standby_feedback` / physical slot chết còn lưu `xmin` cũ.
- **Cách phát hiện:** Chạy truy vấn kiểm tra `backend_xmin` và `backend_xid` trên `pg_stat_activity`, kiểm tra `pg_prepared_xacts` và `pg_replication_slots` (chi tiết câu SQL ở Mục 7).
- **Cách sửa:** Cắt phiên treo bằng `SELECT pg_terminate_backend(pid)`, dọn slot chết (`pg_drop_replication_slot`), đặt lưới an toàn `idle_in_transaction_session_timeout` (ví dụ `'5min'`) và đẩy truy vấn phân tích sang replica riêng không bật `hot_standby_feedback`.

### 5.2 Tắt Autovacuum hoặc giữ nguyên ngưỡng mặc định 20% trên bảng trăm triệu dòng

- **Triệu chứng:** Index-Only Scan mất tác dụng (phải liên tục quay về đọc Heap vì Visibility Map không được cập nhật), tốc độ query tụt mạnh, cuối cùng nổ cảnh báo wraparound.
- **Nguyên nhân:** Tắt `autovacuum = off` vì sợ tốn CPU/I/O, hoặc để `autovacuum_vacuum_scale_factor = 0.2` khiến bảng 100 triệu dòng chỉ được dọn sau mỗi 20 triệu dead tuple — lúc chạy lại tạo đỉnh I/O khổng lồ kéo dài hàng giờ.
- **Cách phát hiện:** Xem `pg_stat_user_tables` thấy `last_autovacuum` rất cũ hoặc `NULL`, `n_dead_tup` lên tới hàng chục triệu.
- **Cách sửa:** Tuyệt đối không tắt autovacuum. Ngược lại, hãy chỉnh cho nó chạy **thường xuyên hơn với từng phần nhỏ**: đặt `scale_factor` thấp (`0.01–0.05`) cho bảng lớn/nóng, tăng `autovacuum_vacuum_cost_limit` và `autovacuum_max_workers` phù hợp với ổ SSD.

### 5.3 Cập nhật một dòng nóng hàng nghìn lần mỗi giây (Hot Row)

- **Triệu chứng:** Một bảng chỉ có vài trăm dòng (như bộ đếm lượt xem flash sale, số dư tài khoản ví tổng của sàn) phình hàng trăm MB và tranh chấp khoá dòng dữ dội.
- **Nguyên nhân:** Mỗi `UPDATE` trên PostgreSQL sinh ra một tuple mới (và cập nhật mọi index nếu không đạt HOT Update), tạo ra hàng triệu dead tuple mỗi phút trên cùng một dòng.
- **Cách phát hiện:** `pg_stat_user_tables` cho thấy `n_tup_upd` cực lớn, `n_tup_hot_upd` thấp, đồng thời `wait_event = 'transactionid'` xuất hiện nhiều.
- **Cách sửa:** Gom cập nhật theo lô (flush mỗi vài giây), chia nhỏ bộ đếm thành N dòng con (striped counter) rồi `SUM` khi đọc, hoặc chuyển bộ đếm nóng sang Redis.

### 5.4 Xoá hàng chục triệu dòng cũ bằng `DELETE` thay vì Drop Partition

- **Triệu chứng:** Job dọn dữ liệu 90 ngày trước chạy `DELETE FROM events WHERE created_at < ...` làm WAL tăng vọt hàng chục GB, bảng phình gấp đôi và autovacuum kẹt cứng suốt cả ngày sau đó.
- **Nguyên nhân:** `DELETE` trên PostgreSQL không giải phóng đĩa mà biến toàn bộ 50 triệu dòng đó thành 50 triệu dead tuple chờ VACUUM quét qua từng index.
- **Cách phát hiện:** `n_tup_del` tăng đột biến kèm `pg_stat_progress_vacuum` bị treo ở pha `vacuuming indexes`.
- **Cách sửa:** Phân vùng bảng log/event theo thời gian (tháng/tuần) rồi dùng `DROP TABLE events_2026_09` — xoá file vật lý tức thì, không sinh dead tuple, không cần VACUUM (xem [Partitioning và Sharding](database-partitioning-sharding)).

:::pitfall Chạy `VACUUM FULL` giữa giờ cao điểm để thu hồi dung lượng
Khác với `VACUUM` thường, **`VACUUM FULL` lấy khoá `ACCESS EXCLUSIVE` trên toàn bảng** trong suốt thời gian viết lại bảng và dựng lại mọi index — chặn sạch toàn bộ `SELECT`, `INSERT`, `UPDATE`, `DELETE` từ vài phút tới cả tiếng đồng hồ, khiến toàn bộ API chạm bảng đó chết đứng! Trên production, luôn dùng **`pg_repack`** để thu hồi dung lượng trực tuyến, chỉ dùng `VACUUM FULL` khi đã có cửa sổ bảo trì downtime.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Hiểu rõ kiến trúc lưu phiên bản của PostgreSQL đặt cạnh MySQL InnoDB và cơ chế khoá cổ điển giúp bạn chọn đúng thiết kế dữ liệu cho từng workload:

| Tiêu chí | MVCC kiểu PostgreSQL *(Tuple trong Heap)* | MVCC kiểu MySQL InnoDB *(Sửa tại chỗ + Undo Log)* | Khoá đọc/ghi cổ điển *(2PL)* |
|---|---|---|---|
| **Đọc có chặn ghi không?** | Không | Không (với `SELECT` thường) | **Có** (chờ lock nghiêm trọng) |
| **Phiên bản mới / cũ nằm đâu?** | Cả hai nằm ngay trong bảng Heap | Bản mới ghi đè tại chỗ; bản cũ chép vào **Undo Log** | Chỉ giữ 1 bản duy nhất |
| **Chi phí `ROLLBACK` giao dịch lớn** | **Gần như tức thì** (chỉ ghi cờ abort vào `pg_xact`) | **Rất chậm** (phải đọc Undo Log hoàn tác từng dòng) | Chậm (hoàn tác undo) |
| **Chi phí đọc phiên bản cũ** | Nhanh (đọc trực tiếp tuple trên Heap) | Chậm dần theo độ dài chuỗi Undo Log | Không hỗ trợ đọc phiên bản cũ |
| **Tác hại của Transaction dài** | Phình bảng & index (**bloat**), nguy cơ **wraparound** | Phình Undo Log (**History List Length** tăng vọt) | Giữ khoá chặn hàng loạt luồng khác |
| **Cơ chế dọn rác** | `VACUUM` / `Autovacuum` | **Purge thread** chạy liên tục | Không cần |

**Khi nào KHÔNG nên ép PostgreSQL gánh nguyên trạng workload ghi:**
- **Cập nhật dày đặc trên đúng một vài dòng nóng** (bộ đếm lượt click, rate limiter, tồn kho flash sale vài nghìn TPS trên 1 SKU): MVCC của PostgreSQL sinh bloat rất nhanh và tranh chấp row lock. Đưa tầng đếm nóng sang **Redis** rồi đồng bộ định kỳ xuống DB.
- **Truy vấn phân tích / báo cáo BI chạy nhiều giờ trực tiếp trên Primary:** Chắc chắn giữ `xmin horizon` và bóp nghẹt Autovacuum của toàn bộ hệ thống OLTP. Luôn chạy trên Read Replica tách biệt (không bật `hot_standby_feedback` kéo dài) hoặc đẩy sang Data Warehouse (ClickHouse/BigQuery).

Cây quyết định nhanh khi gặp bảng phình hoặc workload cập nhật lớn trên PostgreSQL:

```text
Bảng trên PostgreSQL bị phình to hoặc chậm dần?
  |-- n_dead_tup tăng mãi dù autovacuum chạy?
  |     +-- Có -> Tìm & diệt blocker giữ xmin horizon trước!
  |-- Bảng đã dọn dead tuple nhưng file vẫn nặng hàng chục GB?
  |     +-- Có -> Đo pgstattuple; free_percent > 50% -> pg_repack
  |-- Bảng cập nhật cực nóng / xoá dữ liệu theo thời gian?
        |-- Cập nhật ít dòng > 500 TPS -> Đưa sang Redis / gom batch
        |-- Xoá dữ liệu cũ định kỳ     -> Đổi sang Partition + DROP
        +-- Bảng OLTP bình thường      -> Hạ scale_factor + fillfactor
```

## 7. Vận hành production

Mục này cung cấp trọn bộ câu SQL chẩn đoán, ngưỡng alert và quy trình xử lý sự cố MVCC mà đội backend & SRE cần cài sẵn cho cụm PostgreSQL production.

### 7.1 Bộ câu SQL chẩn đoán bắt buộc phải có sẵn

**1. Tìm mọi thủ phạm đang giữ `xmin horizon` (phải kiểm tra cả `backend_xmin` lẫn `backend_xid`):**

```sql
-- Thủ phạm 1: Session đang mở giữ snapshot (backend_xmin) hoặc đã ghi (backend_xid)
SELECT datname, pid, state, now() - xact_start AS tx_age,
       backend_xmin, backend_xid, left(query, 60) AS query
FROM pg_stat_activity
WHERE (backend_xmin IS NOT NULL OR backend_xid IS NOT NULL)
  AND pid <> pg_backend_pid()
ORDER BY greatest(age(backend_xmin), age(backend_xid)) DESC
LIMIT 5;

-- Thủ phạm 2 & 3: Prepared transaction treo và Replication slot đang giữ xmin
SELECT gid, database, prepared, age(transaction) FROM pg_prepared_xacts;
SELECT slot_name, slot_type, active, xmin, catalog_xmin, restart_lsn
FROM pg_replication_slots;
```

**2. Theo dõi tuổi XID chống Wraparound và tiến độ Autovacuum đang chạy:**

```sql
-- Tuổi XID theo từng database (cảnh báo khi vượt 25%–50% trần 2 tỷ)
SELECT datname, age(datfrozenxid) AS xid_age,
       round(age(datfrozenxid) * 100.0 / 2000000000, 1) AS pct_to_limit
FROM pg_database
ORDER BY xid_age DESC;

-- Bật log cho các đợt autovacuum chạy > 1s (mặc định PG 15+ là 10 phút)
ALTER SYSTEM SET log_autovacuum_min_duration = '1s';
SELECT pg_reload_conf();

-- Quan sát tiến độ VACUUM đang chạy (để ý index_vacuum_count > 1)
SELECT p.pid, p.relid::regclass AS table_name, p.phase,
       round(p.heap_blks_scanned * 100.0 / greatest(p.heap_blks_total, 1), 1) AS pct,
       p.index_vacuum_count, now() - a.xact_start AS running_for
FROM pg_stat_progress_vacuum p
JOIN pg_stat_activity a USING (pid);
```

### 7.2 Metric và ngưỡng Alert khuyến nghị

| Metric cần giám sát | Nguồn lấy | Ngưỡng Alert gợi ý | Ý nghĩa hành động |
|---|---|---|---|
| **Tuổi transaction giữ `xmin`/`xid`** | `pg_stat_activity` | Warning > 5 phút; Critical > 30 phút | Truy ra service/tool mở `idle in transaction` hoặc query BI quá lâu |
| **Tuổi XID (`age(datfrozenxid)`)** | `pg_database` | Warning > 500M (25%); Critical > 1B (50%) | Còn đủ thời gian tìm bảng tắc autovacuum trước ngưỡng dừng ghi 2 tỷ |
| **Tỷ lệ dead tuple trên bảng nóng** | `pg_stat_user_tables` | `dead_pct > 15%` và `n_dead_tup > 100k` | Kiểm tra `last_autovacuum`, log `dead but not yet removable`, nới cost limit |
| **Vòng lặp dọn index** | `pg_stat_progress_vacuum` | `index_vacuum_count > 1` | Tăng `autovacuum_work_mem` (PG <= 16) hoặc gỡ bỏ các index thừa |
| **Replication slot không hoạt động** | `pg_replication_slots` | `active = false` quá 15 phút | Xoá slot chết ngay để tránh giữ `xmin` (slot vật lý) hoặc đầy đĩa WAL (slot logical) |

### 7.3 Quy trình xử lý nhanh khi nhận cảnh báo Wraparound hoặc Bloat nặng

1. **Cắt nguồn kẹt `xmin horizon` trước:** Chạy bộ SQL ở mục 7.1. Nếu thấy phiên admin `idle in transaction` hay slot chết, cắt ngay (`pg_terminate_backend` / `pg_drop_replication_slot`). Chưa cắt nguồn kẹt thì chạy `VACUUM` bao nhiêu lần cũng vô ích.
2. **Xác định bảng có `age(relfrozenxid)` cao nhất** từ `pg_class` (`WHERE relkind = 'r' ORDER BY age(relfrozenxid) DESC LIMIT 10`).
3. **Tăng tốc dọn cho bảng đang cấp bách:** Nếu đang gần ngưỡng wraparound, tăng tạm `maintenance_work_mem` trong phiên quản trị và chạy `VACUUM (VERBOSE, FREEZE) <tên_bảng>;` (hoặc nới `autovacuum_vacuum_cost_limit` cho riêng bảng đó để autovacuum chạy hết tốc lực).
4. **Hậu kiểm thu hồi đĩa & chống tái phát:** Sau khi mọi chỉ số ổn định, dùng `pgstattuple` đo `free_percent`; nếu vượt 50% mới chạy `pg_repack` ngoài giờ cao điểm. Cuối cùng, đặt `idle_in_transaction_session_timeout` và tinh chỉnh `scale_factor` cho bảng nóng.

## 8. Checklist khi Review PR & Thiết kế bảng cho MVCC

- **Bảng mới có cột cập nhật rất thường xuyên cùng hàng loạt index không?** Nếu có nhiều cột hay bị `UPDATE` (`status`, `updated_at`), cân nhắc bỏ các index không thật sự cần thiết và đặt `fillfactor = 80–90` để giữ được **HOT Update**.
- **Bảng lớn (> 5 triệu dòng) đã cấu hình ngưỡng Autovacuum riêng trong Flyway chưa?** Đừng để mặc định 20%; đặt `autovacuum_vacuum_scale_factor = 0.01–0.05` ngay từ khi tạo bảng nóng.
- **Job dọn dữ liệu cũ đang dùng `DELETE` hàng loạt hay Partitioning?** Với bảng log, outbox, sự kiện tăng trưởng theo ngày, yêu cầu thiết kế phân vùng thời gian để `DROP` partition thay vì chạy `DELETE` triệu dòng.
- **Có báo cáo nặng hoặc xuất Excel nào đang mở transaction dài trên Primary không?** Chuyển sang Read Replica hoặc tách nhỏ theo phân trang keyset để không giữ `xmin horizon`.
- **Ứng dụng Java đã cấu hình `idle_in_transaction_session_timeout` ở tầng DB role chưa?** Nhớ rằng với PgJDBC extended protocol, ngay cả phiên `READ COMMITTED` chỉ đọc bị giữ mở vẫn ghim chặt `backend_xmin`.

## 9. Góc phỏng vấn

:::interview "MVCC trong PostgreSQL hoạt động như thế nào? Vì sao đọc không chặn ghi và ghi không chặn đọc?"
Giải thích từ cấu trúc lưu trữ vật lý tới thuật toán visibility:

- **Lưu nhiều phiên bản ngay trong Heap Page:** Khi chạy `UPDATE`, PostgreSQL không sửa đè dòng cũ mà chèn một **tuple mới** (mang `xmin = xid` của transaction tạo) và đánh dấu tuple cũ bằng `xmax = xid` của transaction thay thế, đồng thời trỏ `ctid` từ bản cũ sang bản mới. Khi `DELETE`, nó chỉ ghi `xmax`.
- **Lọc phiên bản bằng Snapshot:** Mỗi câu lệnh (ở Read Committed) hoặc mỗi transaction (ở Repeatable Read/Serializable) chụp một **snapshot** nhẹ gồm `(xmin, xmax, xip_list)`. Một tuple chỉ hiển thị khi `xmin` đã commit trước snapshot và `xmax` bằng `0` (hoặc chưa commit / rollback / commit sau snapshot). Trạng thái commit tra từ `pg_xact` và cache lại bằng **hint bit** ngay trong header của tuple.
- **Vì sao không chặn nhau:** Người đọc cứ đọc tuple cũ hợp lệ với snapshot của mình mà không cần lấy khoá dòng; người ghi cứ tạo tuple mới. Khoá dòng chỉ xảy ra khi **hai transaction cùng ghi vào một dòng**.

**Follow-up hay gặp:**
- *"MVCC của PostgreSQL khác MySQL InnoDB ở điểm nào?"* → PostgreSQL giữ cả bản cũ lẫn bản mới ngay trong bảng Heap nên rollback gần như tức thì và đọc bản cũ nhanh, nhưng sinh **dead tuple** làm phình bảng/index nếu VACUUM không theo kịp. MySQL InnoDB sửa dòng **tại chỗ** trên Clustered Index và đẩy bản cũ sang **Undo Log** — đọc bản mới luôn tại chỗ nhưng đọc bản cũ phải lần ngược chuỗi Undo, rollback giao dịch lớn rất chậm và transaction dài làm phình Undo Log (`History List Length`).
- *"Cột `ctid` thay đổi sau `UPDATE` có hệ quả gì tới index và HOT Update là gì?"* → Vì `ctid` đổi, bình thường mọi B-Tree index trên bảng phải thêm mục trỏ tới `ctid` mới. Riêng khi bản mới nằm cùng page 8 KB và không sửa cột nào có index (**HOT Update**), index giữ nguyên con trỏ cũ rồi PostgreSQL tự lần theo chuỗi `ctid` trong page — giảm mạnh chi phí ghi và bloat index.

**Bị trừ điểm:** Nói `UPDATE` ghi đè dữ liệu tại chỗ trên PostgreSQL, nhầm rằng `SELECT` thường cũng phải lấy shared row lock, hoặc không nhắc được vai trò của `xmin`/`xmax` và snapshot.
:::

:::interview "VACUUM thực chất làm những gì? Vì sao một transaction chạy lâu hoặc bỏ quên trên PostgreSQL lại cực kỳ nguy hiểm?"
Trả lời đủ ba vai trò của VACUUM và chuỗi hậu quả từ `xmin horizon` tới Wraparound:

- **Ba việc VACUUM làm:** (1) Dọn **dead tuple** không còn snapshot nào cần và gỡ mục trỏ tương ứng trong các index, đưa chỗ trống vào Free Space Map để tái sử dụng; (2) Cập nhật **Visibility Map** (bit `all-visible` cho Index-Only Scan và `all-frozen`); (3) **Freeze** các `xid` cũ để chống **Transaction ID Wraparound**. Lưu ý VACUUM thường **không** trả dung lượng file về hệ điều hành (trừ trường hợp hiếm cắt page trống ở đuôi file); muốn co file phải dùng `pg_repack` trực tuyến hoặc `VACUUM FULL` (khoá toàn bảng).
- **Vì sao transaction lâu nguy hiểm:** Transaction chạy lâu (kể cả phiên `idle in transaction` còn giữ snapshot hoặc đã có `xid`), prepared transaction treo, hay `xmin` do replica bật `hot_standby_feedback` / physical slot chết gửi về sẽ đóng đinh **`xmin horizon`**. Autovacuum vẫn chạy nhưng không được phép xoá bất kỳ dead tuple nào sinh ra sau mốc đó → bảng và index phình to (**bloat**), truy vấn chậm dần, và tiến trình **freeze** bị kẹt.
- **Nguy cơ Transaction ID Wraparound:** `xid` là số 32-bit xoay vòng (~2 tỷ quá khứ / 2 tỷ tương lai). Nếu tuổi `xid` chưa freeze vượt `autovacuum_freeze_max_age` (200 triệu), PostgreSQL ép chạy autovacuum chống wraparound; nếu vẫn không kịp tới sát giới hạn 2 tỷ (còn ~3 triệu xid), PostgreSQL **từ chối toàn bộ lệnh ghi** để ngăn dữ liệu cũ biến mất.

**Follow-up hay gặp:**
- *"Phiên `idle in transaction` ở mức Read Committed chỉ đọc có chặn VACUUM không?"* → Nếu chạy qua **PgJDBC (extended protocol)** thì **CÓ**, vì snapshot của truy vấn gần nhất vẫn được giữ tới câu tiếp theo hoặc hết transaction (khác với gõ lệnh simple protocol trong `psql`). Do đó luôn kiểm tra trực tiếp `backend_xmin` và `backend_xid` trên `pg_stat_activity`.
- *"Logical replication slot (CDC) bị bỏ quên có chặn VACUUM dọn bảng `orders` không?"* → Không chặn bảng nghiệp vụ vì slot logical giữ `catalog_xmin` (chỉ chặn dọn bảng hệ thống `pg_catalog`), nhưng nó sẽ giữ file **WAL** phình không ngừng tới khi đầy ổ đĩa và sập DB.

**Bị trừ điểm:** Trả lời "VACUUM để giải phóng dung lượng ổ đĩa trả về cho hệ điều hành", đề xuất tắt autovacuum vì tốn CPU, hoặc chạy `VACUUM FULL` giữa giờ cao điểm production.
:::

## Key takeaways

- PostgreSQL không sửa đè dòng khi `UPDATE`: nó tạo tuple mới (`xmin` mới, `ctid` mới) và đánh dấu bản cũ (`xmax`) ngay trong Heap Page.
- Snapshot nhẹ gồm `(xmin, xmax, xip_list)` lọc ra đúng phiên bản hợp lệ nên đọc không chặn ghi và ghi không chặn đọc.
- VACUUM dọn dead tuple để tái sử dụng nội bộ, cập nhật Visibility Map và Freeze `xid`; nó thường không trả dung lượng về OS (dùng `pg_repack`).
- Phiên `idle in transaction` (kể cả Read Committed qua PgJDBC), prepared tx treo và physical slot giữ `xmin horizon` gây bloat và kẹt freeze.
- `xid` 32-bit xoay vòng: luôn alert theo `age(datfrozenxid)`, tinh chỉnh `scale_factor` cho bảng nóng và đặt `idle_in_transaction_session_timeout`.
