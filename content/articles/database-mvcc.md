---
id: art-database-mvcc
slug: database-mvcc
title: "MVCC trong PostgreSQL: phiên bản dòng, snapshot, VACUUM và transaction ID wraparound"
summary: "MVCC cho phép đọc không chặn ghi bằng cách giữ nhiều phiên bản của một dòng; snapshot quyết định transaction thấy phiên bản nào; VACUUM dọn phiên bản chết; vì sao transaction chạy lâu làm bảng phình và nguy hiểm."
topic: database
subtopic: "MVCC"
level: advanced
readTimeMin: 30
tags: [mvcc, postgresql, snapshot, vacuum, autovacuum, bloat, wraparound, innodb]
updatedAt: 2026-11-27
relatedQuestions: [q-database-24, q-database-25]
relatedArticles: [database-locking, database-isolation-levels, database-replication, database-zero-downtime-migration]
---

Trong PostgreSQL, một báo cáo chạy 10 phút không chặn hàng nghìn đơn hàng được cập nhật trong lúc đó, và các đơn hàng đó cũng không làm sai kết quả báo cáo. Bí mật nằm ở **MVCC**: database giữ nhiều phiên bản của cùng một dòng. Cái giá của MVCC là các phiên bản cũ phải được dọn, và khi việc dọn bị chặn (thường bởi một transaction quên đóng), bảng phình to, truy vấn chậm dần, và trong trường hợp xấu nhất database ngừng nhận ghi. Senior cần hiểu cơ chế này để vận hành PostgreSQL an toàn.

## 1. Tổng quan: MVCC là gì và tại sao cần

Mục này trả lời: MVCC giải quyết vấn đề gì, nó hoạt động theo nguyên lý nào, và cái giá phải trả.

### 1.1 Vấn đề cần giải quyết

Ba hiện tượng ở database của **ShopNow**:

- Báo cáo doanh thu cuối ngày chạy 8 phút trên bảng `orders`. Trong lúc đó, đơn hàng vẫn được tạo và cập nhật bình thường; báo cáo vẫn ra con số nhất quán tại thời điểm bắt đầu. Đội muốn hiểu vì sao hai việc không chặn nhau.
- Bảng `inventory` chỉ có 200.000 dòng nhưng chiếm **18 GB** trên disk; truy vấn đơn giản trên bảng này chậm dần qua từng tuần.
- Log PostgreSQL bắt đầu xuất hiện cảnh báo `database "shopnow" must be vacuumed within ... transactions`. Không ai biết nó nghĩa là gì, cho tới khi được giải thích rằng nếu bỏ qua, database sẽ **ngừng nhận lệnh ghi**.

Cả ba đều xuất phát từ cùng một cơ chế.

### 1.2 MVCC là gì

**MVCC** (Multi-Version Concurrency Control) là cách database cho phép nhiều transaction đọc và ghi đồng thời bằng cách **giữ nhiều phiên bản của một dòng** thay vì sửa tại chỗ:

- Khi `UPDATE`, PostgreSQL **không ghi đè** dòng cũ; nó tạo một **phiên bản mới** và đánh dấu phiên bản cũ là "đã bị thay thế bởi transaction X".
- Mỗi transaction (hoặc mỗi câu lệnh, tuỳ isolation level) đọc dữ liệu qua một **snapshot**: ảnh chụp danh sách transaction nào đã commit tại một thời điểm. Từ snapshot đó, database chọn phiên bản dòng **nhìn thấy được** cho người đọc.
- Phiên bản cũ không còn transaction nào cần tới gọi là **dead tuple**, được **VACUUM** dọn sau.

Hình dung một tài liệu dùng chung có lịch sử phiên bản. Người đang đọc bản lúc 9 giờ vẫn đọc trọn vẹn bản đó, dù người khác đã sửa và lưu bản 9 giờ 05. Người mở tài liệu sau 9 giờ 05 thấy bản mới. Không ai phải chờ ai. Thỉnh thoảng hệ thống dọn những bản cũ không ai còn mở. Phép so sánh dừng ở chỗ: nếu có một người mở bản 9 giờ rồi để đó cả tuần, hệ thống không được xoá **bất kỳ** bản nào cũ hơn, và kho lưu trữ phình to.

```text
 Dòng inventory product_id = 101, qua thời gian:
   v1: qty = 10   xmin = 900  xmax = 1005     (bị transaction 1005 thay thế)
   v2: qty = 9    xmin = 1005 xmax = 1010     (bị transaction 1010 thay thế)
   v3: qty = 8    xmin = 1010 xmax = 0        (phiên bản hiện tại)
   Transaction có snapshot trước 1005 thấy v1; sau 1010 commit thấy v3.
```

### 1.3 Dùng để làm gì

- **Đọc không chặn ghi, ghi không chặn đọc**: báo cáo dài chạy song song với giao dịch.
- **Snapshot nhất quán**: một transaction thấy dữ liệu như ở một thời điểm, nền của Repeatable Read và Serializable.
- **Rollback rẻ**: phiên bản mới của transaction bị huỷ đơn giản là không bao giờ được nhìn thấy.
- **Sao lưu và replica nhất quán** dựa trên snapshot.

### 1.4 Vì sao chọn MVCC (và cái giá)

| Cách kiểm soát đồng thời | Đọc chặn ghi? | Chi phí |
|---|---|---|
| Khoá đọc/ghi (two-phase locking) | Có: người đọc giữ khoá chung, người ghi phải chờ | Ít phiên bản, nhiều chờ đợi |
| **MVCC kiểu PostgreSQL** (phiên bản mới nằm trong bảng) | Không | Bảng chứa phiên bản chết, cần VACUUM; cập nhật tạo dòng mới |
| MVCC kiểu InnoDB/Oracle (phiên bản cũ nằm trong undo log) | Không | Undo log phình khi có transaction dài; đọc phiên bản cũ phải dựng lại từ undo |

**Hệ quả cần biết khi dùng PostgreSQL:**

- Bảng cập nhật rất nhiều trên cùng một số dòng (bộ đếm, giỏ hàng, phiên) sinh nhiều phiên bản chết: cân nhắc Redis hoặc thiết kế lại.
- Transaction chạy lâu (kể cả đang rảnh) là **nguy hiểm**, không chỉ chậm.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Khoá trong database](database-locking) và [Transaction và ACID](database-transactions-acid).

- **Mục 2**: thuật ngữ (tuple, xmin/xmax, snapshot, dead tuple, xmin horizon, freeze...).
- **Mục 3**: UPDATE tạo phiên bản thế nào; database chọn phiên bản nhìn thấy được ra sao; VACUUM dọn gì; vì sao transaction dài chặn VACUUM; wraparound.
- **Mục 4**: quan sát phiên bản dòng, tìm transaction chặn VACUUM, điều chỉnh autovacuum cho bảng nóng của ShopNow.
- **Mục 5–6**: các bẫy; so sánh PostgreSQL và InnoDB.
- **Mục 7**: checklist vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao đọc không chặn ghi, chẩn đoán được bảng phình và transaction chặn VACUUM, và hiểu cảnh báo wraparound.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Tuple** | Một phiên bản vật lý của một dòng | v2 của dòng 101 |
| **Transaction ID (xid)** | Số định danh tăng dần cấp cho transaction có ghi | 1005 |
| **`xmin`** | xid của transaction tạo phiên bản | v2 có `xmin = 1005` |
| **`xmax`** | xid của transaction xoá/thay thế (hoặc khoá) phiên bản; 0 nếu còn sống | v2 có `xmax = 1010` |
| **Snapshot** | Ảnh chụp: transaction nào đã commit, transaction nào đang chạy | Lấy khi câu lệnh hoặc transaction bắt đầu |
| **Visibility** | Phiên bản có được nhìn thấy với một snapshot không | v1 thấy được với báo cáo bắt đầu sớm |
| **Dead tuple** | Phiên bản không còn snapshot nào thấy được | v1 sau khi mọi transaction cũ kết thúc |
| **VACUUM** | Dọn dead tuple, cập nhật visibility map, đóng băng xid cũ | Autovacuum chạy định kỳ |
| **xmin horizon** | Mốc xid cũ nhất còn phải giữ lại; VACUUM chỉ dọn phiên bản chết trước mốc này | Bị giữ bởi transaction dài |
| **Bloat** | Dung lượng bị chiếm bởi dead tuple và chỗ trống không dùng | Bảng 18 GB cho 200.000 dòng |
| **Freeze** | Đánh dấu phiên bản đủ cũ là "nhìn thấy được với mọi người", để tái sử dụng xid | Chống wraparound |

**Mô hình tư duy:** một `UPDATE` trong PostgreSQL ≈ `INSERT` phiên bản mới + "đánh dấu xoá" phiên bản cũ. Mỗi lần cập nhật để lại một dòng chết; VACUUM là người dọn rác. Mọi vấn đề vận hành của MVCC quy về một câu: **người dọn rác có theo kịp và có bị ai chặn không**.

## 3. Cơ chế hoạt động

Mục này đi từ một lần `UPDATE` tới việc VACUUM dọn phiên bản chết, rồi tới hai rủi ro: transaction dài và wraparound.

### 3.1 Đọc không chặn ghi: hai phiên bản cùng tồn tại

Báo cáo doanh thu (transaction R, Repeatable Read) bắt đầu lúc tồn kho sản phẩm 101 là 10. Trong lúc báo cáo chạy, transaction W trừ kho. Sơ đồ dưới đây cho thấy cả hai làm việc trên hai phiên bản khác nhau của cùng một dòng.

```flow
title: Báo cáo đọc phiên bản cũ trong khi đơn hàng cập nhật dòng
actors: Report (R), PostgreSQL, Order (W)
Report (R) -> PostgreSQL: BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT ... | R lấy snapshot: W chưa tồn tại nên mọi thay đổi của W sẽ vô hình với R.
PostgreSQL --> Report (R): qty = 10 (phiên bản v1, xmin = 900) | R đọc v1.
Order (W) -> PostgreSQL: UPDATE inventory SET qty = 9 WHERE id = 101 | W (xid 1005) cập nhật dòng; không phải chờ R.
PostgreSQL -> PostgreSQL: tạo v2 (qty = 9, xmin = 1005), đặt v1.xmax = 1005 | Không ghi đè: v1 vẫn còn nguyên trong bảng, v2 được thêm vào.
Order (W) -> PostgreSQL: COMMIT | Từ giờ, snapshot mới sẽ thấy v2.
Report (R) -> PostgreSQL: SELECT lại dòng 101 | R dùng snapshot cũ: xid 1005 nằm sau snapshot nên v2 vô hình, v1 vẫn thấy được.
PostgreSQL --> Report (R): qty = 10 | Báo cáo nhất quán tại thời điểm bắt đầu; không ai chờ ai.
note: v1 giờ là phiên bản "chết dần": nó chỉ được dọn khi R và mọi snapshot cũ hơn 1005 kết thúc
```

**Snapshot gồm những gì.** Một snapshot không phải bản sao dữ liệu; nó chỉ là ba thông tin nhỏ được chụp lúc bắt đầu:

1. `xmin`: xid nhỏ nhất còn đang chạy. Mọi xid nhỏ hơn đều đã kết thúc (commit hoặc rollback).
2. `xmax`: xid tiếp theo sẽ được cấp. Mọi xid từ đây trở đi đều "trong tương lai" với snapshot này.
3. Danh sách các xid nằm giữa hai mốc mà **đang chạy** lúc chụp.

Nhờ vậy chụp snapshot rất rẻ, và một transaction đọc bảng 100 GB không cần chép gì cả. Một chi tiết hay bị bỏ qua: transaction **chỉ đọc** không được cấp xid thật (chỉ có xid ảo cục bộ); xid chỉ được cấp khi transaction ghi lần đầu. Vì vậy hệ thống nhiều đọc không tiêu thụ xid, và tốc độ tiến tới wraparound (mục 3.5) chỉ phụ thuộc lượng transaction ghi.

### 3.2 Database chọn phiên bản nhìn thấy được thế nào

Với mỗi phiên bản, PostgreSQL áp dụng quy tắc (rút gọn):

1. Transaction tạo phiên bản (`xmin`) phải **đã commit** và **nằm trước snapshot** (không nằm trong danh sách đang chạy lúc chụp). Nếu không, phiên bản vô hình.
2. Nếu `xmax = 0` (chưa ai thay thế): phiên bản thấy được.
3. Nếu `xmax` là transaction **chưa commit**, **đã rollback**, hoặc **commit sau snapshot**: phiên bản vẫn thấy được (việc thay thế chưa có hiệu lực với người đọc này).
4. Nếu `xmax` đã commit trước snapshot: phiên bản đã bị thay thế, vô hình.

Trạng thái commit của từng xid được tra trong `pg_xact` (commit log) và được ghi tắt vào chính phiên bản dưới dạng "hint bit" để lần sau khỏi tra.

Hint bit có một hệ quả bất ngờ: lần **đọc** đầu tiên sau một đợt ghi lớn có thể **ghi** ra disk, vì nó cập nhật hint bit trên các page vừa đọc (page thành "bẩn"). Một câu `SELECT count(*)` ngay sau khi nạp 10 triệu dòng chậm hơn hẳn lần chạy thứ hai vì lý do này.

**Chuỗi phiên bản.** Mỗi phiên bản cũ giữ con trỏ `t_ctid` tới phiên bản thay thế nó, tạo thành chuỗi từ cũ tới mới. Chuỗi này phục vụ hai việc:

- **HOT update:** khi phiên bản mới nằm cùng page và không cột nào được index thay đổi, index vẫn chỉ trỏ tới phiên bản đầu chuỗi; lần đọc qua index đi theo chuỗi trong page để tìm phiên bản thấy được. Phần đầu chuỗi đã chết được dọn ngay khi có người đọc hoặc ghi page đó (**pruning**), không cần đợi VACUUM.
- **Ghi đồng thời:** khi transaction B muốn cập nhật dòng mà phiên bản nó thấy đã có `xmax` của transaction A **đang chạy**, B chờ A kết thúc (đây chính là "khoá dòng" trong bài Khoá trong database). A commit thì ở Read Committed, B đi theo `t_ctid` tới phiên bản mới nhất, đánh giá lại điều kiện `WHERE` trên đó, rồi mới cập nhật. Ở Repeatable Read, B không được phép làm vậy vì phiên bản mới nằm ngoài snapshot của nó, nên B nhận lỗi `40001` (bài Isolation level).

**Khi nào lấy snapshot:** ở **Read Committed** (mặc định), mỗi **câu lệnh** lấy snapshot mới, nên hai câu `SELECT` trong cùng transaction có thể thấy dữ liệu khác nhau. Ở **Repeatable Read** và **Serializable**, snapshot được lấy ở câu lệnh đầu tiên và dùng cho cả transaction (bài Isolation level).

### 3.3 VACUUM dọn gì

Autovacuum (hoặc lệnh `VACUUM`) duyệt bảng và:

1. Xác định **xmin horizon**: mốc xid cũ nhất mà lần dọn này còn phải giữ lại. Với bảng thường, mốc này tính từ snapshot đang được giữ và xid đang mở của các phiên **trong cùng database**, từ prepared transaction, và từ `xmin` mà replica gửi về qua `hot_standby_feedback` (kể cả `xmin` lưu trong replication slot vật lý).
2. Phiên bản có `xmax` đã commit **trước** mốc đó: không còn ai thấy được, là dead tuple. Đánh dấu chỗ trống của nó để dòng mới dùng lại; xoá mục index trỏ tới nó.
3. Cập nhật **visibility map** (page nào toàn dòng ai cũng thấy: dùng cho index-only scan) và **free space map**.
4. **Freeze** các phiên bản đủ cũ (mục 3.5).

VACUUM thường **không** trả dung lượng lại cho hệ điều hành; nó chỉ làm chỗ trống tái sử dụng được trong bảng. Muốn thu nhỏ file phải viết lại bảng (`VACUUM FULL`, khoá toàn bảng; hoặc công cụ như `pg_repack`).

Autovacuum bắt đầu dọn một bảng khi số dead tuple vượt `autovacuum_vacuum_threshold + autovacuum_vacuum_scale_factor × số dòng` (mặc định 50 + 20%). Với bảng lớn, 20% là rất nhiều dòng chết trước khi được dọn.

Một lần VACUUM trên bảng có index đi qua các pha (rút gọn, xem tiến độ trong `pg_stat_progress_vacuum`):

1. **Quét heap:** đọc các page của bảng, **bỏ qua** page đã được đánh dấu all-visible trong visibility map (không có gì để dọn). Gom TID của các dead tuple vào bộ nhớ, giới hạn bởi `autovacuum_work_mem` (mặc định lấy theo `maintenance_work_mem`, 64 MB). Trước PostgreSQL 17, mỗi TID tốn 6 byte và bộ nhớ dùng tối đa 1 GB; từ 17, cấu trúc lưu mới gọn hơn nhiều và không còn giới hạn đó.
2. **Dọn index:** với **mỗi** index, quét **toàn bộ** index và xoá các mục trỏ tới TID đã gom. Đây thường là pha đắt nhất; bảng có 10 index thì quét 10 index. Nếu bộ nhớ đầy trước khi quét hết heap, VACUUM phải dọn index giữa chừng rồi quét tiếp, nghĩa là quét mọi index **nhiều lần**.
3. **Dọn heap:** đánh dấu các con trỏ dòng đã chết là chỗ trống tái sử dụng, cập nhật free space map và visibility map.
4. **Cắt đuôi:** nếu cuối file có các page hoàn toàn trống, VACUUM thử cắt bỏ chúng và trả dung lượng cho hệ điều hành. Việc này cần khoá bảng mạnh trong chốc lát; đây là trường hợp duy nhất VACUUM thường làm file nhỏ lại.

Autovacuum được **điều tiết** để không chiếm hết I/O: mỗi page đọc hoặc ghi cộng "điểm chi phí"; đủ `autovacuum_vacuum_cost_limit` điểm thì nghỉ `autovacuum_vacuum_cost_delay` (mặc định 2 ms từ PostgreSQL 12). Tối đa `autovacuum_max_workers` (mặc định 3) bảng được dọn cùng lúc, và tiến trình điều phối kiểm tra mỗi database sau mỗi `autovacuum_naptime` (mặc định 1 phút). Trên disk nhanh, mức điều tiết mặc định thường quá chậm cho bảng lớn ghi nhiều.

### 3.4 Transaction dài chặn VACUUM

Đây là nguyên nhân của bảng `inventory` 18 GB ở mục 1.1. Một công cụ quản trị mở transaction rồi để đó cả ngày (trạng thái `idle in transaction`):

```flow
title: Một transaction bỏ quên chặn VACUUM, bảng phình dần
actors: Admin tool (T0), PostgreSQL, Orders, Autovacuum
Admin tool (T0) -> PostgreSQL: BEGIN ISOLATION LEVEL REPEATABLE READ; SELECT ... (rồi để đó cả ngày) | T0 giữ một snapshot cũ; xmin horizon của database bị kẹt tại thời điểm T0 chụp snapshot.
Orders -> PostgreSQL: UPDATE inventory ... (hàng triệu lần) | Mỗi lần cập nhật tạo một phiên bản mới và để lại một phiên bản cũ.
Autovacuum -> PostgreSQL: VACUUM inventory | Autovacuum vẫn chạy đều đặn.
PostgreSQL --> Autovacuum: 0 dead tuple dọn được | Phiên bản cũ có thể vẫn cần cho snapshot của T0, nên không được xoá.
Orders -> PostgreSQL: SELECT ... WHERE id = 101 | Index trỏ tới hàng nghìn phiên bản của dòng 101; phải kiểm tra từng cái xem cái nào thấy được.
PostgreSQL --> Orders: kết quả, chậm hơn mỗi ngày | Bảng và index phình to; truy vấn đọc nhiều page hơn.
note: T0 kết thúc thì VACUUM dọn được, nhưng file đã phình không tự co lại
```

Không phải phiên `idle in transaction` nào cũng cản VACUUM. Điều quyết định là nó còn **giữ snapshot** hoặc đã **được cấp xid** hay không. Bảng dưới đây là kết quả đo trên PostgreSQL 16:

| Phiên đang rảnh giữa transaction | Cản dọn? | Còn giữ gì |
|---|---|---|
| Đã ghi, hoặc đã `SELECT ... FOR UPDATE` | Có | xid |
| Repeatable Read hay Serializable, đã chạy câu đầu | Có | snapshot |
| Còn cursor đang mở | Có | snapshot |
| Read Committed chỉ đọc, qua extended protocol (PgJDBC mặc định) | Có | snapshot của câu gần nhất |
| Read Committed chỉ đọc, qua simple protocol (gõ lệnh trong `psql`) | Không | không giữ gì |

Hai dòng cuối dễ gây bất ngờ. Read Committed chụp snapshot mới cho mỗi câu lệnh, nhưng với **extended protocol** (giao thức tách một lần chạy thành các bước Parse, Bind, Execute), snapshot của truy vấn gần nhất còn được giữ cho tới khi phiên chạy lệnh tiếp theo hoặc transaction kết thúc. Ứng dụng đã đọc hết và đóng `ResultSet` cũng vậy (đo với PgJDBC 42.7.8; `psql` dùng `\bind` cho cùng kết quả). Vì thế, đừng thử bằng cách gõ lệnh trong `psql` rồi kết luận cho ứng dụng Java, và đừng chỉ suy từ isolation level: hãy xem `backend_xmin` và `backend_xid` của phiên (mục 4.2).

Các nguồn giữ xmin horizon thường gặp: transaction bỏ quên (thường ở trạng thái `idle in transaction`), truy vấn phân tích chạy nhiều giờ, prepared transaction treo, replica bật `hot_standby_feedback` đang chạy truy vấn dài, và slot vật lý của một replica đã chết nhưng còn lưu `xmin`. Replication slot **logical** (của consumer CDC) thì khác: nó giữ `catalog_xmin` nên chỉ cản dọn các bảng hệ thống, không cản bảng nghiệp vụ. Rủi ro lớn hơn của một slot logical bị bỏ quên là giữ WAL cho tới khi đầy đĩa.

### 3.5 Transaction ID wraparound

xid của PostgreSQL là số 32-bit (khoảng 4 tỉ giá trị), được so sánh theo kiểu vòng tròn: với mỗi xid, khoảng 2 tỉ giá trị trước nó là "quá khứ" và 2 tỉ giá trị sau là "tương lai". Một hệ thống ghi nhiều tiêu thụ hàng trăm triệu xid mỗi ngày. Nếu một phiên bản dòng giữ `xmin` cũ hơn 2 tỉ giao dịch, nó sẽ bỗng nhiên bị coi là "tương lai" và **biến mất** khỏi mọi truy vấn.

Để tránh, VACUUM **freeze** các phiên bản đủ cũ: đánh dấu "nhìn thấy được với mọi transaction", không cần so sánh xid nữa. Khi tuổi xid cũ nhất chưa freeze của một bảng vượt `autovacuum_freeze_max_age` (mặc định 200 triệu), autovacuum chạy freeze bắt buộc kể cả khi bị tắt. Nếu freeze vẫn không theo kịp (thường do transaction dài chặn VACUUM, hoặc bảng khổng lồ), PostgreSQL bắt đầu cảnh báo, và khi quá gần giới hạn sẽ **từ chối mọi lệnh cấp xid mới** (tức mọi lệnh ghi) để bảo vệ dữ liệu, cho tới khi được VACUUM. Đó là cảnh báo ở mục 1.1.

Các mốc của quá trình freeze, theo tuổi xid (rút gọn):

| Mốc | Mặc định | Điều xảy ra |
|---|---|---|
| `vacuum_freeze_min_age` | 50 triệu | VACUUM thường freeze các phiên bản cũ hơn mốc này trên những page nó ghé qua |
| `vacuum_freeze_table_age` | 150 triệu | VACUUM chuyển sang chế độ **tích cực**: quét mọi page chưa được đánh dấu all-frozen, không chỉ page có dead tuple |
| `autovacuum_freeze_max_age` | 200 triệu | Autovacuum buộc chạy "chống wraparound" trên bảng, kể cả khi autovacuum bị tắt hoặc bảng không có dead tuple |
| Còn khoảng 40 triệu xid tới giới hạn | | Log và client nhận cảnh báo `database must be vacuumed within N transactions` |
| Còn khoảng 3 triệu xid | | Từ chối mọi lệnh cần cấp xid mới |

Visibility map có bit thứ hai, **all-frozen** (từ PostgreSQL 9.6): page đã được freeze hết thì VACUUM tích cực cũng bỏ qua. Nhờ vậy bảng lớn ít thay đổi chỉ tốn công freeze một lần. Autovacuum chống wraparound **không tự nhường** khi có câu lệnh cần khoá bảng (khác autovacuum thường), nên một migration `ALTER TABLE` có thể phải chờ nó chạy xong trên bảng lớn. Cơ chế tương tự áp dụng cho **MultiXact ID** (dùng khi nhiều transaction cùng giữ khoá chia sẻ trên một dòng), với các tham số `*_multixact_*` riêng.

### 3.6 MySQL InnoDB làm MVCC khác thế nào

InnoDB cũng cho phép đọc không chặn ghi, nhưng đặt phiên bản cũ ở chỗ khác:

1. `UPDATE` **sửa dòng tại chỗ** trong clustered index; giá trị cũ được ghi vào **undo log**, dòng giữ con trỏ tới bản ghi undo.
2. Người đọc có snapshot cũ (InnoDB gọi là *read view*) thấy dòng đã bị sửa bởi transaction nằm ngoài snapshot, nên đi ngược chuỗi undo để dựng lại phiên bản phù hợp.
3. **Purge thread** xoá các bản ghi undo không còn read view nào cần, tương đương VACUUM.

| | PostgreSQL | InnoDB |
|---|---|---|
| Phiên bản cũ nằm ở | Ngay trong bảng | Undo log |
| Đọc dòng mới nhất | Nhanh nếu chuỗi phiên bản ngắn | Nhanh: dòng mới nằm tại chỗ |
| Đọc phiên bản cũ | Nhanh: phiên bản cũ nằm trong bảng | Chậm dần theo độ dài chuỗi undo |
| Rollback | Gần như tức thì | Phải áp undo, tỉ lệ với lượng đã sửa |
| Transaction dài gây ra | Bảng và index phình | Undo log phình (*history list length* trong `SHOW ENGINE INNODB STATUS` tăng) |
| Dọn rác | VACUUM / autovacuum | Purge thread, chạy liên tục |

Cả hai đều chịu cùng một quy luật: transaction mở càng lâu, càng nhiều phiên bản cũ phải giữ lại.

## 4. Sử dụng trong thực tế

Các truy vấn dưới đây giúp nhìn thấy MVCC và xử lý ba hiện tượng của ShopNow.

### 4.1 Nhìn thấy phiên bản dòng

Cột hệ thống `xmin`, `xmax`, `ctid` (vị trí vật lý) cho thấy phiên bản đang đọc:

```sql
SELECT ctid, xmin, xmax, product_id, qty FROM inventory WHERE product_id = 101;
--  ctid   | xmin | xmax | product_id | qty
--  (0,7)  | 1010 |    0 |        101 |   8

UPDATE inventory SET qty = qty - 1 WHERE product_id = 101;

SELECT ctid, xmin, xmax, product_id, qty FROM inventory WHERE product_id = 101;
--  (0,12) | 1011 |    0 |        101 |   7      -- vị trí mới: một phiên bản mới đã được tạo
```

`ctid` đổi sau `UPDATE`: dòng "cũ" vẫn nằm ở `(0,7)` chờ VACUUM dọn.

### 4.2 Tìm transaction đang chặn VACUUM

Đoạn truy vấn dưới đây liệt kê những gì đang giữ xmin horizon, theo độ tuổi:

```sql
-- Phiên đang giữ snapshot (backend_xmin) hoặc đã được cấp xid (backend_xid)
SELECT datname, pid, state, now() - xact_start AS tx_age,
       backend_xmin, backend_xid, left(query, 60) AS query
FROM pg_stat_activity
WHERE (backend_xmin IS NOT NULL OR backend_xid IS NOT NULL)
  AND pid <> pg_backend_pid()
ORDER BY greatest(age(backend_xmin), age(backend_xid)) DESC
LIMIT 5;

-- Transaction đã PREPARE nhưng chưa COMMIT hay ROLLBACK
SELECT gid, database, prepared, age(transaction) FROM pg_prepared_xacts;

-- Replication slot đang giữ phiên bản cũ
SELECT slot_name, slot_type, active, xmin, catalog_xmin, restart_lsn
FROM pg_replication_slots;
```

Phải lọc cả hai cột. Một phiên Read Committed đã `UPDATE` rồi bị bỏ quên có thể chỉ có `backend_xid`, còn `backend_xmin` để trống, nên truy vấn chỉ lọc `backend_xmin` sẽ bỏ sót đúng thủ phạm. Khi truy một bảng nghiệp vụ, chú ý các phiên có `datname` là database chứa bảng đó, và các slot có cột `xmin` khác trống.

Với ShopNow, kết quả cho thấy một session của công cụ quản trị ở trạng thái `idle in transaction` 26 giờ. Kết thúc nó (`SELECT pg_terminate_backend(pid)`) cho phép VACUUM dọn lần tới. Phòng ngừa: `idle_in_transaction_session_timeout = '10min'` và giới hạn thời gian cho truy vấn phân tích (`statement_timeout`) hoặc chạy chúng trên replica không bật `hot_standby_feedback`.

### 4.3 Điều chỉnh autovacuum cho bảng nóng

Bảng `inventory` nhỏ nhưng bị cập nhật liên tục. Ngưỡng mặc định 20% quá cao; đặt riêng cho bảng này:

```sql
ALTER TABLE inventory SET (
    autovacuum_vacuum_scale_factor = 0.01,     -- dọn khi dead tuple vượt 1% thay vì 20%
    autovacuum_vacuum_threshold    = 1000,
    fillfactor = 80                            -- chừa 20% chỗ trống mỗi page cho HOT update
);

-- Theo dõi
SELECT relname, n_live_tup, n_dead_tup, last_autovacuum,
       round(n_dead_tup * 100.0 / greatest(n_live_tup, 1), 1) AS dead_pct
FROM pg_stat_user_tables
ORDER BY n_dead_tup DESC
LIMIT 10;
```

`fillfactor` thấp hơn giúp phiên bản mới nằm cùng page với phiên bản cũ (HOT update), không phải cập nhật index. Bảng đã phình 18 GB chỉ co lại sau khi viết lại bằng `pg_repack` (không khoá lâu) hoặc `VACUUM FULL` (khoá toàn bảng, chỉ dùng trong cửa sổ bảo trì).

### 4.4 Theo dõi tuổi xid để tránh wraparound

```sql
SELECT datname, age(datfrozenxid) AS xid_age,
       round(age(datfrozenxid) * 100.0 / 2000000000, 1) AS pct_to_limit
FROM pg_database
ORDER BY xid_age DESC;
```

Đặt cảnh báo khi `xid_age` vượt khoảng 500 triệu–1 tỉ: còn nhiều thời gian để tìm nguyên nhân (thường là transaction dài hoặc autovacuum không theo kịp trên bảng lớn) trước khi PostgreSQL buộc phải dừng nhận ghi.

### 4.5 Quan sát autovacuum đang làm gì

Muốn biết autovacuum có chạy kịp không, bật ghi log cho mỗi lần chạy lâu và theo dõi tiến độ trực tiếp:

```sql
ALTER SYSTEM SET log_autovacuum_min_duration = '1s';   -- ghi log mọi lần autovacuum chạy lâu hơn 1 giây
SELECT pg_reload_conf();

SELECT p.pid, p.relid::regclass AS table_name, p.phase,
       round(p.heap_blks_scanned * 100.0 / greatest(p.heap_blks_total, 1), 1) AS scanned_pct,
       p.index_vacuum_count,
       now() - a.xact_start AS running_for
FROM pg_stat_progress_vacuum p
JOIN pg_stat_activity a USING (pid);
```

Cách đọc:

- Mỗi dòng log của autovacuum ghi số dead tuple đã xoá, số **không xoá được** (`tuples: ... removed, ... remain, ... are dead but not yet removable`), mốc xmin horizon đã dùng, số page bỏ qua nhờ visibility map và thời gian I/O. Con số "dead but not yet removable" lớn là dấu hiệu xmin horizon bị giữ (mục 4.2).
- `index_vacuum_count` lớn hơn 1 trên một lần chạy nghĩa là bộ nhớ không đủ chứa hết TID và index bị quét nhiều lần; tăng `autovacuum_work_mem` (trước PostgreSQL 17) giúp mỗi lần chạy nhanh hơn hẳn.
- `phase = 'vacuuming indexes'` kéo dài hàng giờ trên bảng lớn nhiều index: cân nhắc xoá index thừa, hoặc nới mức điều tiết cho riêng bảng đó (`autovacuum_vacuum_cost_limit` ở mức bảng).
- Từ PostgreSQL 15, `log_autovacuum_min_duration` mặc định là 10 phút; bản cũ hơn mặc định tắt.

### 4.6 Đo mức phình và quyết định viết lại bảng

`n_dead_tup` chỉ đếm dòng chết **chưa dọn**. Bảng đã được dọn nhưng vẫn to do chỗ trống bên trong thì cần đo trực tiếp bằng extension `pgstattuple`:

```sql
CREATE EXTENSION IF NOT EXISTS pgstattuple;

SELECT pg_size_pretty(table_len) AS size,
       tuple_percent, dead_tuple_percent, free_percent
FROM pgstattuple('inventory');
--  size  | tuple_percent | dead_tuple_percent | free_percent
--  18 GB |           0.9 |                0.2 |         98.4
```

`pgstattuple` đọc toàn bộ bảng, nên chạy ngoài giờ cao điểm với bảng lớn (hoặc dùng `pgstattuple_approx` nhanh hơn, dựa vào visibility map). Kết quả trên cho thấy 98% của 18 GB là chỗ trống: dữ liệu thật chỉ khoảng 170 MB. VACUUM không thể trả lại phần này vì chỗ trống nằm rải rác khắp file.

Viết lại bảng bằng `pg_repack` (extension và công cụ dòng lệnh riêng):

```text
pg_repack --host=db-primary --dbname=shopnow --table=public.inventory --jobs=2
```

Các điều kiện và đánh đổi:

1. Bảng phải có **khoá chính** hoặc index `UNIQUE` trên cột `NOT NULL`.
2. Cần thêm dung lượng disk bằng kích thước **dữ liệu thật** của bảng cộng index (ở đây vài trăm MB), vì nó tạo bản sao rồi tráo đổi.
3. Trong lúc chạy, thay đổi trên bảng gốc được ghi lại bằng trigger và áp vào bản sao; chỉ có hai lần khoá mạnh ngắn ở đầu và cuối. Vẫn nên đặt thời gian chờ khoá (`--wait-timeout`) và chạy lúc tải thấp.
4. Sửa nguyên nhân trước (transaction bỏ quên, autovacuum quá chậm); viết lại bảng mà không sửa nguyên nhân thì vài tuần sau bảng lại phình.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguyên nhân phổ biến của sự cố hiệu năng "chậm dần" trên PostgreSQL.

### 5.1 Transaction bỏ quên

- **Triệu chứng:** bảng và index phình dần; truy vấn chậm dần qua nhiều ngày; `n_dead_tup` tăng dù autovacuum vẫn chạy.
- **Nguyên nhân:** session `idle in transaction` còn giữ snapshot hoặc đã có xid, truy vấn phân tích nhiều giờ, prepared transaction treo, slot vật lý bỏ quên còn lưu `xmin`. Slot logical bỏ quên thì cản dọn bảng hệ thống và giữ WAL.
- **Cách phát hiện:** `pg_stat_activity` (`backend_xmin`, `backend_xid`, `state`), `pg_prepared_xacts`, `pg_replication_slots`.
- **Cách sửa:** kết thúc session; `COMMIT PREPARED` hoặc `ROLLBACK PREPARED` giao dịch treo; đặt `idle_in_transaction_session_timeout`; xoá slot không dùng; đưa truy vấn phân tích dài sang replica hoặc hệ thống phân tích riêng.

### 5.2 Tắt autovacuum vì "nó làm chậm hệ thống"

- **Triệu chứng:** bảng phình nhanh, index-only scan mất tác dụng, cuối cùng là cảnh báo wraparound.
- **Nguyên nhân:** autovacuum bị tắt hoặc giới hạn quá chặt (`autovacuum_vacuum_cost_limit` thấp) nên không theo kịp.
- **Cách sửa:** không tắt; điều chỉnh để nó chạy **thường xuyên hơn với từng phần nhỏ** (ngưỡng theo bảng thấp hơn, tăng cost limit, thêm worker).

### 5.3 Cập nhật một dòng hàng nghìn lần mỗi giây

- **Triệu chứng:** bảng nhỏ nhưng nóng (bộ đếm lượt xem, số dư "hot") sinh dead tuple liên tục, tranh khoá dòng.
- **Nguyên nhân:** mỗi `UPDATE` là một phiên bản mới.
- **Cách sửa:** gom cập nhật (cộng dồn trong bộ nhớ rồi ghi định kỳ), chia bộ đếm thành nhiều dòng rồi cộng khi đọc, hoặc dùng Redis cho bộ đếm.

:::pitfall VACUUM FULL giữa giờ cao điểm
`VACUUM FULL` viết lại toàn bộ bảng và giữ khoá ACCESS EXCLUSIVE trong suốt thời gian đó: mọi đọc ghi trên bảng bị chặn, có thể hàng chục phút với bảng lớn. Dùng `pg_repack` để thu hồi dung lượng trực tuyến, hoặc chỉ chạy `VACUUM FULL` trong cửa sổ bảo trì.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**MVCC của PostgreSQL và InnoDB (MySQL):**

| | PostgreSQL | InnoDB |
|---|---|---|
| Phiên bản mới nằm ở đâu | Trong bảng (tuple mới) | Cập nhật tại chỗ |
| Phiên bản cũ nằm ở đâu | Trong bảng (dead tuple) | Undo log |
| Dọn phiên bản cũ | VACUUM / autovacuum | Purge thread |
| Transaction dài gây gì | Bảng và index phình (bloat) | Undo log phình (history list length tăng), đọc phiên bản cũ chậm |
| Rollback | Rẻ (phiên bản mới đơn giản là vô hình) | Phải áp undo để khôi phục |
| Cập nhật cột được index | Thêm mục index mới (trừ HOT update) | Thay đổi index thứ cấp |

**Thiết kế phù hợp với MVCC của PostgreSQL:**

| Mẫu dữ liệu | Gợi ý |
|---|---|
| Chủ yếu chèn, ít cập nhật (đơn hàng, sự kiện) | Rất phù hợp |
| Cập nhật thường xuyên trên dòng vừa phải | Phù hợp, cần autovacuum theo kịp, `fillfactor` hợp lý |
| Một vài dòng bị cập nhật cực nhiều | Gom cập nhật hoặc đưa sang Redis |
| Truy vấn phân tích nhiều giờ trên database giao dịch | Chạy trên replica hoặc kho phân tích |

## 7. Vận hành production

Checklist giữ MVCC khoẻ mạnh:

1. **Giới hạn transaction**: `idle_in_transaction_session_timeout` (ví dụ 10 phút), `statement_timeout` cho người dùng phân tích.
2. **Theo dõi** (cảnh báo khi vượt ngưỡng):
   - Tuổi transaction lâu nhất (`now() - xact_start` trong `pg_stat_activity`).
   - Tỉ lệ dead tuple và `last_autovacuum` của các bảng lớn, nóng.
   - Tuổi xid (`age(datfrozenxid)`) theo database.
   - Replication slot không hoạt động.
3. **Autovacuum**: ngưỡng riêng cho bảng lớn và bảng nóng; đủ `autovacuum_max_workers`; cost limit đủ cao với disk SSD.
4. **Thu hồi dung lượng**: `pg_repack` thay cho `VACUUM FULL` trên production.
5. **Bảng log, sự kiện lớn**: partition theo thời gian, xoá partition cũ thay vì `DELETE` hàng loạt (không sinh dead tuple; bài Partitioning).

## 8. Góc phỏng vấn

MVCC là câu hỏi phân biệt người "dùng PostgreSQL" với người "vận hành PostgreSQL".

:::interview "MVCC trong PostgreSQL hoạt động thế nào? Vì sao đọc không chặn ghi?"
`UPDATE` không ghi đè mà tạo phiên bản mới (`xmin` = transaction tạo), đánh dấu phiên bản cũ (`xmax`). Mỗi câu lệnh (Read Committed) hoặc transaction (Repeatable Read) đọc qua snapshot và chỉ thấy phiên bản do transaction đã commit trước snapshot tạo ra, chưa bị transaction đã commit trước snapshot thay thế. Người đọc đọc phiên bản cũ, người ghi tạo phiên bản mới, không ai chờ ai; khoá chỉ cần giữa hai người cùng ghi một dòng. Điểm cộng: so sánh với undo log của InnoDB.
:::

:::interview "VACUUM để làm gì? Vì sao transaction chạy lâu nguy hiểm?"
VACUUM dọn dead tuple không còn snapshot nào cần, cập nhật visibility map, freeze xid cũ để chống wraparound. Transaction dài (kể cả `idle in transaction` khi còn giữ snapshot hoặc đã có xid), prepared transaction treo và `xmin` mà replica để lại sẽ giữ xmin horizon, nên VACUUM không dọn được: bảng và index phình, truy vấn chậm dần, và freeze không tiến được, đến mức PostgreSQL phải dừng nhận ghi để chống wraparound. Cách phòng: timeout cho transaction rảnh, theo dõi tuổi transaction và tuổi xid, điều chỉnh autovacuum. Điểm cộng: biết rằng với PgJDBC, transaction Read Committed chỉ đọc đang rảnh vẫn có thể còn giữ snapshot, và slot logical chỉ cản dọn bảng hệ thống nhưng giữ WAL. Bị trừ điểm: "VACUUM để giải phóng dung lượng về hệ điều hành".
:::

## Key takeaways

- MVCC giữ nhiều phiên bản dòng: `UPDATE` tạo phiên bản mới, phiên bản cũ ở lại cho các snapshot cũ.
- Snapshot quyết định phiên bản nào nhìn thấy được; vì vậy đọc không chặn ghi và ngược lại.
- VACUUM dọn phiên bản chết, cập nhật visibility map và freeze xid; nó thường không trả dung lượng cho hệ điều hành.
- Transaction dài, kể cả đang rảnh mà còn giữ snapshot hoặc xid, và `xmin` do replica để lại giữ xmin horizon, khiến bảng phình.
- xid 32-bit cần được freeze định kỳ; để tuổi xid quá cao thì PostgreSQL buộc phải dừng nhận ghi.
- Theo dõi tuổi transaction, tỉ lệ dead tuple và tuổi xid; điều chỉnh autovacuum theo từng bảng.
