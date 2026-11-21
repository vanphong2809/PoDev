---
id: art-database-isolation-levels
slug: database-isolation-levels
title: "Isolation level và anomaly: lost update, write skew và Serializable trong PostgreSQL, MySQL"
summary: "Các anomaly khi transaction chạy đồng thời (dirty read, phantom, lost update, write skew), mỗi isolation level chặn được gì, PostgreSQL và MySQL cài đặt khác nhau ra sao, dùng Serializable kèm retry."
topic: database
subtopic: "Transaction & Isolation"
level: advanced
readTimeMin: 28
tags: [isolation, anomaly, lost-update, write-skew, serializable, ssi, postgresql, mysql]
updatedAt: 2026-11-13
relatedQuestions: [q-database-04, q-database-23, q-database-26]
relatedArticles: [database-mvcc, database-transactions-acid, database-locking]
---

Chữ **I** trong ACID là chữ khó nhất: tiêu chuẩn SQL nói một đằng, mỗi database cài đặt một nẻo, và lỗi ở tầng này chỉ xuất hiện khi có nhiều transaction chạy cùng lúc. Kết quả là những bug khó tái hiện nhất: bán vượt tồn kho, voucher dùng quá số lượt, hai bác sĩ cùng xin nghỉ ca trực mà không ai bị chặn. Senior cần biết mỗi mức isolation **thật sự** chặn được gì trên database mình đang dùng, và chọn cách bảo vệ phù hợp.

## 1. Tổng quan: isolation level là gì và tại sao cần

Mục này trả lời: khi các transaction chạy đồng thời có thể xảy ra những sai lệch gì, isolation level kiểm soát chúng ra sao, và cái giá của mức cao.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow**, tất cả chạy trên PostgreSQL với mức mặc định Read Committed và đều "chạy đúng" khi test một người dùng:

- Voucher `SALE10` giới hạn 1.000 lượt dùng. Code đọc `used`, kiểm tra `< 1000`, rồi ghi `used + 1`. Kết thúc chương trình, voucher được dùng **1.087 lần** (số liệu minh hoạ).
- Báo cáo đối soát đọc tổng tiền đơn hàng rồi đọc tổng tiền thanh toán trong cùng transaction; hai con số **lệch nhau** dù dữ liệu thật khớp.
- Quy định "mỗi kho phải có ít nhất một quản lý trực". Hai quản lý của kho Hà Nội cùng bấm "xin nghỉ" một lúc; mỗi transaction kiểm tra "còn người khác trực" rồi cập nhật. Kết quả: **không ai trực**.

### 1.2 Isolation level là gì

**Isolation level** là mức độ database cách ly các transaction chạy đồng thời: một transaction được phép thấy (hoặc bị ảnh hưởng bởi) thay đổi của transaction khác tới đâu. Mức càng cao, càng ít **anomaly** (hiện tượng sai lệch do chạy đồng thời), nhưng càng nhiều chờ khoá hoặc transaction bị huỷ phải chạy lại.

Tiêu chuẩn SQL định nghĩa bốn mức: **Read Uncommitted**, **Read Committed**, **Repeatable Read**, **Serializable**. Mức cao nhất, Serializable, hứa rằng kết quả giống như các transaction chạy **lần lượt từng cái một** theo một thứ tự nào đó.

Hình dung nhiều người cùng sửa một bảng tính chia sẻ. Mức thấp: bạn có thể thấy con số người khác đang gõ dở. Mức cao hơn: chỉ thấy những gì người khác đã bấm lưu. Cao hơn nữa: bạn làm việc trên bản chụp lúc bắt đầu, không bị ai làm thay đổi giữa chừng. Cao nhất: hệ thống đảm bảo kết quả cuối cùng như thể mọi người làm lần lượt, và nếu không đảm bảo được thì bắt một người làm lại. Phép so sánh dừng ở chỗ: "làm việc trên bản chụp" vẫn để lọt những xung đột tinh vi (write skew), và đó là điểm nhiều người hiểu sai.

```text
 Mức thấp -------------------------------------------------------------> Mức cao
 Read Uncommitted   Read Committed     Repeatable Read       Serializable
 (thấy dữ liệu dở)  (thấy dữ liệu đã   (một snapshot cho     (như chạy lần lượt;
                     commit, mỗi câu    cả transaction)        xung đột thì huỷ một bên)
                     một snapshot)
 ít chờ, nhiều anomaly                               ít anomaly, phải xử lý huỷ và retry
```

### 1.3 Dùng để làm gì

- **Hiểu đúng bảo đảm** của database mình đang dùng (mặc định của PostgreSQL và MySQL khác nhau).
- **Chọn cách bảo vệ** cho từng luồng: mức isolation cao hơn, khoá tường minh, hay ràng buộc.
- **Đọc nhất quán** nhiều bảng cho báo cáo, đối soát.
- **Bảo vệ quy tắc nghiệp vụ** trải nhiều dòng (ít nhất một người trực, tổng hạn mức không vượt).

### 1.4 Vì sao chọn mức nào (và khi nào không cần mức cao)

| Mức | Chặn | Còn lọt (PostgreSQL) | Cái giá |
|---|---|---|---|
| Read Committed (mặc định PostgreSQL) | Dirty read | Non-repeatable read, phantom, lost update (đọc rồi ghi trong code), write skew | Thấp nhất |
| Repeatable Read (mặc định MySQL) | Thêm non-repeatable read, phantom; PostgreSQL còn phát hiện lost update khi hai bên cùng sửa một dòng | Write skew | Một bên bị huỷ (PostgreSQL) và phải retry |
| Serializable | Mọi anomaly | Không | Nhiều transaction bị huỷ hơn, phải retry; chi phí theo dõi |

**Khi nào không cần nâng isolation level:**

- Luồng chỉ đọc một bảng, không cần nhất quán giữa nhiều câu lệnh.
- Xung đột có thể giải bằng **một câu `UPDATE` nguyên tử có điều kiện** hoặc **ràng buộc** (`UNIQUE`, `CHECK`): đơn giản và nhanh hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [MVCC trong PostgreSQL](database-mvcc) (snapshot) và [Khoá trong database](database-locking).

- **Mục 2**: bảng anomaly và thuật ngữ.
- **Mục 3**: mỗi mức hoạt động thế nào trên PostgreSQL; lost update và write skew diễn ra ra sao; Serializable (SSI) phát hiện xung đột thế nào; MySQL khác ở đâu.
- **Mục 4**: sửa ba sự cố của ShopNow; viết retry cho Serializable.
- **Mục 5–6**: các bẫy; bảng chọn cách bảo vệ.
- **Mục 7**: vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn nhận diện được anomaly trong một đoạn code, biết mức mặc định của database mình chặn được gì, và chọn đúng giữa nâng isolation, khoá và ràng buộc.

## 2. Khái niệm nền và thuật ngữ

Bảng anomaly là trọng tâm của bài; mỗi anomaly kèm ví dụ trong ShopNow.

| Anomaly | Mô tả | Ví dụ |
|---|---|---|
| **Dirty read** | Đọc thay đổi chưa commit của transaction khác (có thể bị rollback) | Thấy số dư mà transaction chuyển tiền sau đó huỷ |
| **Non-repeatable read** | Đọc cùng một dòng hai lần trong transaction, kết quả khác nhau | Tổng tiền đơn hàng đổi giữa hai câu của báo cáo |
| **Phantom read** | Chạy cùng điều kiện hai lần, tập dòng khác nhau (có dòng mới xuất hiện) | Đếm đơn của ngày hôm nay hai lần ra hai số |
| **Read skew** | Đọc hai dữ liệu liên quan ở hai thời điểm khác nhau, thấy trạng thái không nhất quán | Tổng đơn và tổng thanh toán lệch nhau |
| **Lost update** | Hai transaction đọc cùng giá trị, cùng ghi giá trị tính từ đó; một cập nhật bị mất | Voucher dùng quá số lượt |
| **Write skew** | Hai transaction đọc cùng tập dữ liệu, mỗi bên ghi **dòng khác nhau** dựa trên điều kiện đã đọc; kết hợp lại vi phạm quy tắc | Hai quản lý cùng nghỉ trực |

| Thuật ngữ | Giải thích |
|---|---|
| **Snapshot isolation** | Transaction đọc trên một snapshot cố định; cách PostgreSQL cài Repeatable Read |
| **SSI** | Serializable Snapshot Isolation: snapshot isolation + phát hiện mẫu phụ thuộc nguy hiểm, huỷ một transaction |
| **Serialization failure** | Lỗi database trả khi phải huỷ transaction để giữ bảo đảm; SQLSTATE `40001` |
| **Gap lock / next-key lock** | Khoá khoảng giá trị trong index (InnoDB) để chặn chèn dòng mới vào khoảng đó |

**Mô hình tư duy:** với mỗi đoạn code "đọc rồi quyết định rồi ghi", hỏi: "**nếu một transaction khác thay đổi điều tôi vừa đọc trước khi tôi commit, kết quả có sai không?**". Nếu có, đoạn code cần được bảo vệ, và Read Committed mặc định **không** bảo vệ nó.

## 3. Cơ chế hoạt động

Mục này đi qua từng mức trên PostgreSQL bằng ba sự cố của ShopNow, rồi so sánh với MySQL.

Tiêu chuẩn SQL định nghĩa bốn mức bằng cách liệt kê hiện tượng nào **bị cấm**; mỗi database được phép chặt hơn. Bảng dưới đây ghi hành vi thật của PostgreSQL:

| Mức | Dirty read | Non-repeatable read | Phantom | Lost update | Write skew |
|---|---|---|---|---|---|
| Read Uncommitted | Không (PostgreSQL coi như Read Committed) | Có | Có | Có | Có |
| Read Committed (mặc định) | Không | Có | Có | Có (khi đọc rồi ghi giá trị tính sẵn) | Có |
| Repeatable Read | Không | Không | Không (chặt hơn tiêu chuẩn) | Phát hiện, một bên lỗi `40001` | Có |
| Serializable | Không | Không | Không | Phát hiện | Phát hiện |

Không có mức nào cho phép đọc dữ liệu chưa commit trên PostgreSQL: MVCC luôn đọc phiên bản đã commit, nên "Read Uncommitted" không có gì để nới thêm.

### 3.1 Read Committed: mỗi câu lệnh một snapshot

Ở Read Committed, **mỗi câu lệnh** lấy snapshot mới tại lúc nó bắt đầu. Hệ quả:

- Không bao giờ thấy dữ liệu chưa commit (không dirty read).
- Hai câu `SELECT` trong cùng transaction có thể thấy dữ liệu khác nhau nếu có transaction khác commit ở giữa: non-repeatable read, phantom, read skew. Đây là báo cáo đối soát lệch ở mục 1.1.
- Code đọc giá trị rồi ghi giá trị đã tính trong ứng dụng bị **lost update**:

```flow
title: Lost update dưới Read Committed: voucher dùng quá số lượt
actors: Transaction A, PostgreSQL, Transaction B
Transaction A -> PostgreSQL: SELECT used FROM vouchers WHERE code = 'SALE10' | A đọc used = 999.
Transaction B -> PostgreSQL: SELECT used FROM vouchers WHERE code = 'SALE10' | B cũng đọc used = 999 vì A chưa ghi gì.
Transaction A -> PostgreSQL: UPDATE vouchers SET used = 1000 | Code A kiểm tra 999 < 1000 rồi ghi giá trị đã tính sẵn trong ứng dụng.
Transaction B -> PostgreSQL: UPDATE vouchers SET used = 1000 | B cũng ghi 1000; B phải chờ khoá dòng của A.
Transaction A -> PostgreSQL: COMMIT
PostgreSQL --> Transaction B: cập nhật thành công, used = 1000 | Read Committed cho B ghi đè: lần dùng của A bị "mất", voucher được dùng 1.001 lần.
note: Khoá dòng chỉ bắt B chờ, không bắt B đọc lại giá trị; giá trị B ghi đã được tính từ dữ liệu cũ
```

Nếu viết `UPDATE vouchers SET used = used + 1 WHERE code = 'SALE10' AND used < 1000`, câu lệnh đọc và ghi trên dữ liệu mới nhất (PostgreSQL đánh giá lại điều kiện sau khi chờ khoá), nên lost update không xảy ra (bài Khoá trong database).

Cơ chế "đánh giá lại" của Read Committed hoạt động như sau (rút gọn):

1. Câu `UPDATE` quét bảng bằng snapshot của chính nó, tìm các dòng thoả `WHERE`.
2. Với mỗi dòng tìm được, nó thử khoá phiên bản đó. Nếu phiên bản đã bị một transaction khác cập nhật và transaction đó **đang chạy**, câu lệnh chờ.
3. Transaction kia commit: câu lệnh đi theo chuỗi phiên bản tới **phiên bản mới nhất**, đánh giá lại `WHERE` trên phiên bản đó. Còn thoả thì cập nhật phiên bản mới nhất; không thoả thì bỏ qua dòng.
4. Transaction kia rollback: dùng lại phiên bản ban đầu.

Cơ chế này chỉ xem lại những dòng **đã tìm thấy ở bước 1**. Một dòng không thoả điều kiện trong snapshot nhưng vừa được transaction khác sửa thành thoả sẽ **không** được cập nhật. Ví dụ `UPDATE orders SET status = 'EXPIRED' WHERE status = 'NEW' AND created_at < ...` chạy song song với một transaction chuyển đơn từ `DRAFT` sang `NEW`: đơn đó bị bỏ sót ở lần chạy này. Với job định kỳ, lần chạy sau sẽ xử lý; với logic cần chính xác tuyệt đối, cần khoá hoặc mức isolation cao hơn.

### 3.2 Repeatable Read: một snapshot cho cả transaction

Ở Repeatable Read, PostgreSQL lấy snapshot ở **câu lệnh đầu tiên** và dùng nó cho cả transaction (snapshot isolation, xem bài MVCC):

- Đọc lại cùng dòng luôn cùng kết quả; chạy lại cùng điều kiện không thấy dòng mới (PostgreSQL chặn cả phantom, chặt hơn tiêu chuẩn yêu cầu).
- Báo cáo đối soát chạy ở mức này thấy mọi bảng tại **cùng một thời điểm**: hết lệch.
- Khi hai transaction cùng sửa **một dòng**, bên sau không được ghi đè lên thay đổi mà nó không nhìn thấy: PostgreSQL huỷ bên sau với lỗi `could not serialize access due to concurrent update` (SQLSTATE `40001`). Lost update trên cùng một dòng được phát hiện, nhưng ứng dụng phải **retry**.

Chi tiết của Repeatable Read trên PostgreSQL:

1. `BEGIN ISOLATION LEVEL REPEATABLE READ` **chưa** chụp snapshot; câu lệnh đầu tiên (kể cả `SELECT 1`) mới chụp. Thời gian giữa `BEGIN` và câu đầu tiên không được tính vào "thời điểm" của transaction.
2. Khi transaction cập nhật hoặc khoá (`FOR UPDATE`) một dòng, PostgreSQL kiểm tra phiên bản mới nhất của dòng. Nếu phiên bản đó do một transaction **commit sau snapshot** tạo ra, hoặc dòng đã bị xoá bởi một transaction như vậy, câu lệnh lỗi `40001` ngay (nếu transaction kia còn đang chạy thì chờ nó kết thúc trước). Không có bước "đánh giá lại trên phiên bản mới" như Read Committed, vì phiên bản mới nằm ngoài snapshot.
3. Sau lỗi, transaction ở trạng thái hỏng; chỉ còn cách `ROLLBACK` và chạy lại từ đầu với snapshot mới.
4. Transaction chỉ đọc không bao giờ gặp lỗi này, vì lỗi chỉ phát sinh khi **ghi**.

Nhưng Repeatable Read vẫn để lọt **write skew**, khi hai transaction ghi **hai dòng khác nhau**:

```flow
title: Write skew dưới Repeatable Read: hai quản lý cùng nghỉ trực
actors: Transaction An, PostgreSQL, Transaction Bình
Transaction An -> PostgreSQL: SELECT count(*) FROM shifts WHERE warehouse = 'HN' AND on_duty | Snapshot của An: 2 người đang trực (An và Bình).
Transaction Bình -> PostgreSQL: SELECT count(*) ... (cùng điều kiện) | Snapshot của Bình: cũng thấy 2 người.
Transaction An -> PostgreSQL: UPDATE shifts SET on_duty = false WHERE manager = 'An' | 2 > 1 nên An được nghỉ; An chỉ sửa dòng của mình.
Transaction Bình -> PostgreSQL: UPDATE shifts SET on_duty = false WHERE manager = 'Bình' | Bình cũng thấy 2 > 1 và sửa dòng của Bình: hai dòng khác nhau, không tranh khoá.
Transaction An -> PostgreSQL: COMMIT
Transaction Bình -> PostgreSQL: COMMIT | Cả hai đều thành công vì không ai ghi đè dòng của ai.
note: Kết quả: 0 người trực. Mỗi transaction đúng trên snapshot của nó, nhưng kết hợp lại vi phạm quy tắc
```

### 3.3 Serializable (SSI): phát hiện và huỷ

PostgreSQL cài Serializable bằng **SSI** (từ 9.1): vẫn đọc trên snapshot như Repeatable Read, nhưng theo dõi **ai đã đọc dữ liệu mà người khác sau đó ghi** (phụ thuộc đọc–ghi). Khi phát hiện mẫu phụ thuộc có thể tạo ra kết quả không tương đương với bất kỳ thứ tự chạy lần lượt nào, nó **huỷ một transaction** với lỗi `40001`:

```flow
title: Serializable phát hiện write skew và huỷ một bên
actors: Transaction An, PostgreSQL, Transaction Bình
Transaction An -> PostgreSQL: SELECT count(*) ... (SERIALIZABLE) | PostgreSQL ghi nhận: An đã đọc tập "người trực ở HN".
Transaction Bình -> PostgreSQL: SELECT count(*) ... (SERIALIZABLE) | Bình cũng đọc cùng tập dữ liệu.
Transaction An -> PostgreSQL: UPDATE dòng của An | Ghi vào tập mà Bình đã đọc: phụ thuộc Bình đọc trước An ghi.
Transaction Bình -> PostgreSQL: UPDATE dòng của Bình | Ghi vào tập mà An đã đọc: vòng phụ thuộc theo hai chiều.
Transaction An -> PostgreSQL: COMMIT | An commit trước, thành công.
PostgreSQL -x Transaction Bình: ERROR 40001 could not serialize access | Không có thứ tự lần lượt nào cho ra kết quả này; Bình bị huỷ.
Transaction Bình -> PostgreSQL: retry: BEGIN; SELECT count(*) ... | Ứng dụng chạy lại transaction của Bình từ đầu.
PostgreSQL --> Transaction Bình: 1 người đang trực | Lần này Bình thấy chỉ còn mình; quy tắc nghiệp vụ từ chối cho nghỉ.
```

Ba điều quan trọng về Serializable trên PostgreSQL:

1. **Bắt buộc retry**: ứng dụng phải bắt lỗi `40001` và chạy lại toàn bộ transaction (kể cả các câu đọc).
2. **Có thể huỷ nhầm** (false positive): SSI theo dõi ở mức page hoặc khoảng giá trị, đôi khi huỷ transaction không thật sự xung đột. Index phù hợp giúp theo dõi chính xác hơn và giảm huỷ nhầm.
3. **Mọi transaction tham gia** phải chạy ở Serializable thì bảo đảm mới trọn vẹn.

Bên trong SSI (rút gọn):

1. **Ghi nhận việc đọc:** mỗi lần đọc ở mức Serializable để lại một **SIRead lock** (còn gọi là predicate lock). Đây không phải khoá chặn ai; nó chỉ là dấu vết "transaction này đã đọc dữ liệu ở đây". Mức chi tiết tuỳ cách đọc: đọc qua index để lại dấu vết trên dòng và trên **khoảng page index** đã quét; Seq Scan để lại dấu vết trên **cả bảng**.
2. **Phát hiện phụ thuộc đọc–ghi:** khi một transaction ghi vào chỗ mà transaction khác đã để dấu vết đọc (và hai bên chạy chồng thời gian), PostgreSQL ghi nhận một cạnh phụ thuộc "người đọc phải đứng trước người ghi trong thứ tự lần lượt".
3. **Tìm cấu trúc nguy hiểm:** một transaction có **cả** cạnh vào và cạnh ra loại này (đứng giữa hai cạnh liên tiếp), kèm điều kiện về thứ tự commit, là dấu hiệu có thể tồn tại vòng phụ thuộc. PostgreSQL không dựng toàn bộ đồ thị để chứng minh có vòng; thấy cấu trúc nguy hiểm là huỷ một bên. Đây là nguồn của huỷ nhầm.
4. **Dấu vết được giữ cả sau commit**, cho tới khi mọi transaction chạy chồng với nó kết thúc, vì phụ thuộc có thể hình thành muộn.

Hệ quả thực tế:

- **Index giảm huỷ nhầm.** Truy vấn `count(*) ... WHERE warehouse = 'HN'` chạy bằng Seq Scan đánh dấu đọc cả bảng `shifts`, nên **mọi** lần ghi vào bảng (kể cả kho khác) tạo phụ thuộc. Có index trên `warehouse`, dấu vết chỉ nằm trên khoảng của kho HN.
- **Dấu vết bị gộp khi quá nhiều.** Mỗi transaction có giới hạn số SIRead lock (`max_pred_locks_per_transaction`, mặc định 64, cùng các ngưỡng `max_pred_locks_per_relation`, `max_pred_locks_per_page`); vượt ngưỡng thì nhiều dấu vết dòng được gộp thành dấu vết page, rồi cả bảng. Transaction đọc nhiều dòng vì thế dễ bị huỷ nhầm hơn.
- **`SERIALIZABLE READ ONLY DEFERRABLE`** cho báo cáo dài: transaction chờ tới khi lấy được một snapshot "an toàn" (không thể tham gia vòng phụ thuộc nào), rồi chạy không cần ghi dấu vết và không bao giờ bị huỷ. Cái giá là có thể phải chờ một lúc lúc bắt đầu.

Lý do có tuỳ chọn trên: ngay cả transaction **chỉ đọc** ở Repeatable Read cũng có thể thấy một trạng thái không tương ứng với thứ tự lần lượt nào (ví dụ báo cáo thấy khoản chi đã ghi nhận nhưng chưa thấy khoản thu được commit trước đó trong logic nghiệp vụ). Hiện tượng này hiếm, nhưng là lý do báo cáo cần đúng tuyệt đối nên dùng Serializable thay vì Repeatable Read.

### 3.4 MySQL (InnoDB) khác ở đâu

| | PostgreSQL | MySQL InnoDB |
|---|---|---|
| Mặc định | Read Committed | Repeatable Read |
| `SELECT` thường ở Repeatable Read | Snapshot của transaction | Snapshot của transaction (consistent read) |
| `UPDATE`, `SELECT ... FOR UPDATE` ở Repeatable Read | Ghi xung đột với thay đổi mới hơn snapshot thì lỗi `40001` | Đọc **bản mới nhất** đã commit (current read), không lỗi; dùng next-key lock chặn phantom |
| Lost update kiểu đọc rồi ghi trong code ở Repeatable Read | Bị phát hiện (một bên lỗi) | **Không** bị phát hiện, vẫn mất cập nhật |
| Serializable | SSI, huỷ khi phát hiện xung đột | Khoá: `SELECT` thường thành khoá chia sẻ (khi không autocommit), nhiều chờ khoá và deadlock |

Bài học: cùng tên "Repeatable Read" nhưng hành vi khác nhau; đừng chuyển code giữa hai database mà giả định bảo đảm giống nhau.

Hai database phổ biến khác cũng đặt tên theo cách riêng: **Oracle** gọi mức snapshot isolation là `SERIALIZABLE`, nên vẫn để lọt write skew; **SQL Server** mặc định Read Committed dùng khoá (đọc bị chặn bởi ghi) trừ khi bật `READ_COMMITTED_SNAPSHOT`, và có mức `SNAPSHOT` riêng tương đương Repeatable Read của PostgreSQL. Khi đọc tài liệu hay câu trả lời trên mạng về isolation level, luôn kiểm tra nó nói về database nào.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba sự cố của ShopNow, mỗi sự cố bằng công cụ phù hợp nhất.

### 4.1 Voucher: câu lệnh nguyên tử có điều kiện

Không cần nâng isolation; một câu `UPDATE` vừa kiểm tra vừa ghi trên dữ liệu mới nhất:

```sql
UPDATE vouchers
SET used = used + 1
WHERE code = 'SALE10' AND used < max_uses
RETURNING used;                              -- không trả dòng nào: voucher đã hết lượt
```

Thêm ràng buộc làm lớp bảo vệ cuối: `CHECK (used <= max_uses)`.

### 4.2 Báo cáo đối soát: Repeatable Read chỉ đọc

Báo cáo đọc nhiều bảng cần một thời điểm nhất quán:

```sql
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT sum(total_vnd)  FROM orders   WHERE paid_at::date = '2026-11-12';
SELECT sum(amount_vnd) FROM payments WHERE settled_at::date = '2026-11-12';
COMMIT;
```

Transaction chỉ đọc không bao giờ bị lỗi `40001` vì cập nhật đồng thời. Nhớ rằng transaction dài giữ snapshot và chặn VACUUM; báo cáo rất dài nên chạy trên replica (bài MVCC).

### 4.3 Ca trực: Serializable kèm retry, hoặc khoá tập dữ liệu

**Cách 1: Serializable và retry.** Đoạn code Java dưới đây chạy transaction ở mức Serializable và thử lại khi gặp lỗi `40001` (và deadlock `40P01`), có giới hạn số lần và backoff:

```java
public void requestLeave(String manager, String warehouse) {
    for (int attempt = 1; ; attempt++) {
        try {
            tx.execute(status -> {                                   // TransactionTemplate, isolation SERIALIZABLE
                int onDuty = shifts.countOnDuty(warehouse);
                if (onDuty <= 1) throw new LastManagerOnDutyException(warehouse);
                shifts.markOffDuty(manager);
                return null;
            });
            return;
        } catch (ConcurrencyFailureException e) {   // Spring dịch 40001 (serialization) và 40P01 (deadlock) thành lớp con của exception này
            if (attempt >= 3) throw e;
            sleep(Duration.ofMillis(20L * attempt + ThreadLocalRandom.current().nextInt(20)));
        }
    }
}
```

Toàn bộ transaction (kể cả câu `SELECT count`) phải nằm trong vòng retry. Không retry chỉ câu lệnh lỗi.

**Cách 2: khoá tập dữ liệu được đọc.** Ở Read Committed, khoá các dòng làm cơ sở cho quyết định trước khi đọc:

```sql
BEGIN;
SELECT manager FROM shifts
WHERE warehouse = 'HN' AND on_duty
FOR UPDATE;                                   -- Bình phải chờ An xong mới đọc
-- đếm trong ứng dụng; nếu > 1 thì:
UPDATE shifts SET on_duty = false WHERE manager = 'An';
COMMIT;
```

Cách này hoạt động vì cả hai transaction cùng khoá **cùng tập dòng**. Nó không chặn được trường hợp tập dòng đang **rỗng** (không có gì để khoá), ví dụ "chỉ cho đặt phòng nếu chưa ai đặt khung giờ này": khi đó dùng ràng buộc (`UNIQUE`, exclusion constraint) hoặc Serializable.

### 4.4 Khai báo isolation trong Spring

Với `@Transactional`, mức isolation được đặt lên connection ở đầu transaction và được HikariCP khôi phục khi connection trả về pool:

```java
@Service
public class ReconciliationService {

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public ReconciliationReport reconcile(LocalDate day) {
        long orders   = orderRepository.sumPaidOn(day);      // cả hai câu dùng chung một snapshot
        long payments = paymentRepository.sumSettledOn(day);
        return new ReconciliationReport(day, orders, payments);
    }
}
```

Các điểm cần đúng:

1. **Với JPA, cần `HibernateJpaDialect`** (Spring Boot cấu hình sẵn khi dùng Hibernate). `JpaDialect` mặc định của chuẩn JPA không hỗ trợ isolation tuỳ chỉnh và ném lỗi khi gặp `isolation` khác mặc định.
2. **Isolation chỉ có tác dụng ở transaction ngoài cùng.** Method được gọi bên trong một transaction đang chạy (propagation `REQUIRED`) dùng lại transaction đó với mức của nó; khai báo `isolation` trên method bên trong bị bỏ qua (Spring chỉ kiểm tra nếu bật `validateExistingTransaction`).
3. **`readOnly = true`** khiến Spring đặt connection ở chế độ chỉ đọc; PostgreSQL từ chối mọi câu ghi trong transaction đó, và Hibernate bỏ qua bước kiểm tra thay đổi (dirty checking) khi flush.
4. **Nhiều đọc dài trên replica:** gắn `readOnly` với định tuyến tới replica (ví dụ `AbstractRoutingDataSource`), nhưng nhớ replica có độ trễ (bài Replication).

### 4.5 Khung giờ trống: exclusion constraint thay cho isolation

Cách 2 ở mục 4.3 không chặn được trường hợp tập dòng **rỗng**. ShopNow cho khách đặt khung giờ giao hàng; mỗi xe chỉ nhận một khung giờ không chồng lấn. Hai khách cùng đặt xe 7 khung 9:00–10:00: cả hai kiểm tra thấy chưa có ai, cả hai chèn. Thay vì nâng isolation, để database cấm chồng lấn bằng **exclusion constraint**:

```sql
CREATE EXTENSION IF NOT EXISTS btree_gist;          -- cho phép dùng toán tử = của kiểu thường trong index GiST

CREATE TABLE delivery_slots (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    truck_id  bigint    NOT NULL,
    during    tstzrange NOT NULL,                    -- khoảng thời gian [bắt đầu, kết thúc)
    order_id  bigint    NOT NULL,
    EXCLUDE USING gist (truck_id WITH =, during WITH &&)   -- cùng xe và khoảng giao nhau: cấm
);

INSERT INTO delivery_slots (truck_id, during, order_id)
VALUES (7, tstzrange('2026-11-14 09:00+07', '2026-11-14 10:00+07'), 5001);
```

Cách ràng buộc hoạt động: khi chèn, database tra index GiST tìm dòng có cùng `truck_id` **và** khoảng giao (`&&`) với khoảng mới. Có thì lỗi `23P01` (`exclusion_violation`). Hai transaction chèn đồng thời được xử lý giống `UNIQUE` (bài Mô hình quan hệ, mục 3.1): bên sau chờ bên trước kết thúc rồi mới quyết định. Ràng buộc đúng ở **mọi** mức isolation, không cần retry vòng lặp; ứng dụng chỉ cần bắt lỗi `23P01` và báo "khung giờ đã có người đặt".

Kiểm chứng bằng test tích hợp: chạy hai luồng cùng chèn khung giờ chồng lấn cho xe 7, đồng bộ bằng `CountDownLatch` để chúng chèn gần như cùng lúc, lặp 100 lần; mỗi lần phải có đúng một luồng thành công và một luồng nhận `DataIntegrityViolationException` có SQLSTATE `23P01`.

### 4.6 Tái hiện write skew trong test

Bug isolation hiếm khi lộ ra khi test tuần tự. Để chứng minh Serializable (mục 4.3, cách 1) thật sự chặn write skew, test phải ép hai transaction **xen kẽ** đúng thứ tự trong sơ đồ ở mục 3.2:

```java
@Test
void serializableBlocksBothManagersFromLeaving() throws Exception {
    CountDownLatch bothRead = new CountDownLatch(2);
    Callable<Boolean> leave = () -> tx.execute(status -> {
        int onDuty = shifts.countOnDuty("HN");     // cả hai cùng đọc thấy 2
        bothRead.countDown();
        await(bothRead);                           // chờ bên kia cũng đọc xong rồi mới ghi
        if (onDuty <= 1) return false;
        shifts.markOffDuty(Thread.currentThread().getName());
        return true;
    });

    ExecutorService pool = Executors.newFixedThreadPool(2, named("An", "Bình"));
    List<Future<Boolean>> results = pool.invokeAll(List.of(leave, leave));

    long failures = results.stream().filter(this::failedWithSerializationError).count();
    assertThat(failures).isEqualTo(1);             // đúng một bên bị huỷ với 40001
    assertThat(shifts.countOnDuty("HN")).isEqualTo(1);
}
```

`tx` là `TransactionTemplate` đặt `ISOLATION_SERIALIZABLE`; `named(...)` là `ThreadFactory` đặt tên luồng theo quản lý, `await` và `failedWithSerializationError` là hàm phụ của test. Đổi `tx` sang Repeatable Read thì test hỏng: cả hai đều thành công và không còn ai trực, đúng hiện tượng của mục 3.2. Giữ test này trong bộ test tích hợp để không ai vô tình hạ mức isolation.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được test đơn luồng.

### 5.1 Tin rằng mức mặc định bảo vệ "đọc rồi ghi"

- **Triệu chứng:** vượt hạn mức, số dư sai, bộ đếm thiếu dưới tải.
- **Nguyên nhân:** Read Committed không chặn lost update và write skew.
- **Cách phát hiện:** tìm mẫu code `SELECT` giá trị → tính trong ứng dụng → `UPDATE` giá trị đã tính.
- **Cách sửa:** câu lệnh nguyên tử, `FOR UPDATE`, version, ràng buộc, hoặc Serializable.

### 5.2 Nâng lên Serializable mà không retry

- **Triệu chứng:** sau khi đổi mức, người dùng gặp lỗi 500 ngẫu nhiên lúc tải cao.
- **Nguyên nhân:** lỗi `40001` là **một phần thiết kế** của Serializable (và của Repeatable Read trên PostgreSQL), không phải sự cố.
- **Cách sửa:** retry toàn bộ transaction, có giới hạn và backoff; giữ transaction ngắn để giảm xung đột.

### 5.3 Retry transaction có tác động bên ngoài

- **Triệu chứng:** retry gửi email hai lần, gọi cổng thanh toán hai lần.
- **Nguyên nhân:** transaction gọi hệ thống ngoài bên trong rồi bị huỷ và chạy lại.
- **Cách sửa:** transaction chỉ chứa thao tác database; tác động ngoài đặt sau commit (outbox, `AFTER_COMMIT`), có idempotency key.

:::pitfall Giả định Repeatable Read của MySQL giống PostgreSQL
Trên MySQL, `SELECT` thường đọc snapshot nhưng `UPDATE` đọc bản mới nhất; đoạn code đọc rồi ghi giá trị đã tính vẫn mất cập nhật ở Repeatable Read mà không có lỗi nào. Trên PostgreSQL, cùng đoạn code đó ở Repeatable Read sẽ gặp lỗi `40001`. Kiểm tra bảo đảm của đúng database bạn đang chạy.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn cách bảo vệ theo loại xung đột:**

| Xung đột | Cách đơn giản nhất đúng |
|---|---|
| Cập nhật một dòng dựa trên giá trị của chính nó (bộ đếm, tồn kho, voucher) | `UPDATE ... SET x = x + 1 WHERE ...` nguyên tử |
| Không được trùng (một email một tài khoản, một khung giờ một đặt chỗ) | Ràng buộc `UNIQUE` / exclusion constraint |
| Đọc nhiều bảng cần cùng thời điểm (báo cáo) | Repeatable Read chỉ đọc |
| Quy tắc trải nhiều dòng, tập dòng xác định (ca trực) | `FOR UPDATE` tập dòng, hoặc Serializable |
| Quy tắc phức tạp, khó xác định cần khoá gì | Serializable + retry |
| Thao tác dài có người dùng (sửa form) | Optimistic locking (version) |

**Bảng tổng hợp anomaly theo mức trên PostgreSQL:**

| Anomaly | Read Committed | Repeatable Read | Serializable |
|---|---|---|---|
| Dirty read | Không | Không | Không |
| Non-repeatable read | Có | Không | Không |
| Phantom | Có | Không | Không |
| Lost update (cùng dòng) | Có (đọc rồi ghi trong code) | Phát hiện, lỗi `40001` | Phát hiện, lỗi `40001` |
| Write skew | Có | Có | Phát hiện, lỗi `40001` |

## 7. Vận hành production

- **Đặt mức theo transaction**, không đổi mặc định toàn database: chỉ những luồng cần mới chạy Serializable.
- **Metric retry**: đếm số lần gặp `40001` và `40P01` theo luồng; tăng đột biến là dấu hiệu tranh chấp hoặc transaction quá dài.
- **Giữ transaction Serializable ngắn**: càng dài càng dễ xung đột và giữ snapshot lâu (ảnh hưởng VACUUM).
- **Index cho điều kiện của truy vấn trong transaction Serializable**: giúp SSI theo dõi ở mức khoảng giá trị hẹp, giảm huỷ nhầm.
- **Kiểm thử đồng thời**: test với nhiều luồng chạy cùng luồng nghiệp vụ trên cùng dữ liệu (ví dụ 50 luồng cùng dùng một voucher), kiểm tra bất biến sau đó.

## 8. Góc phỏng vấn

Câu hỏi isolation level là nơi phân biệt rõ người học thuộc bảng với người hiểu cài đặt thật.

:::interview "Repeatable Read khác Serializable thế nào? Write skew là gì?"
Repeatable Read (PostgreSQL) đọc trên một snapshot cho cả transaction: chặn non-repeatable read, phantom, phát hiện hai bên cùng sửa một dòng (lỗi `40001`); nhưng để lọt write skew: hai transaction đọc cùng tập dữ liệu, mỗi bên ghi một dòng khác dựa trên điều kiện đã đọc, kết hợp vi phạm quy tắc (hai quản lý cùng nghỉ trực). Serializable (SSI) theo dõi phụ thuộc đọc–ghi, huỷ một bên; ứng dụng phải retry. Cách khác: `FOR UPDATE` tập dòng hoặc ràng buộc. Điểm cộng: nói MySQL Repeatable Read khác PostgreSQL. Bị trừ điểm: "Repeatable Read là đủ an toàn".
:::

:::interview "Lost update xử lý thế nào?"
Liệt kê theo độ ưu tiên: câu `UPDATE` nguyên tử có điều kiện; `SELECT ... FOR UPDATE` cho logic nhiều bước; optimistic locking bằng version; nâng isolation (Repeatable Read/Serializable trên PostgreSQL phát hiện và huỷ một bên, cần retry). Nêu rõ Read Committed mặc định không chặn lost update khi ứng dụng đọc rồi ghi giá trị đã tính.
:::

## Key takeaways

- Read Committed (mặc định PostgreSQL) chỉ chặn dirty read; đọc rồi ghi giá trị tính trong code bị lost update.
- Repeatable Read của PostgreSQL dùng một snapshot cho cả transaction, phát hiện cập nhật cùng dòng, nhưng để lọt write skew.
- Serializable (SSI) phát hiện mọi anomaly bằng cách huỷ một transaction; ứng dụng bắt buộc phải retry toàn bộ.
- Cùng tên mức nhưng MySQL và PostgreSQL cài đặt khác nhau; kiểm tra bảo đảm của database đang dùng.
- Ưu tiên công cụ đơn giản: câu lệnh nguyên tử, ràng buộc, `FOR UPDATE`; Serializable cho quy tắc khó khoá đúng.
