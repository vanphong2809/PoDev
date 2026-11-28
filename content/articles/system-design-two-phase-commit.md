---
id: art-system-design-two-phase-commit
slug: system-design-two-phase-commit
title: "Two-phase commit và three-phase commit: giao thức, phục hồi sau sự cố, XA và giới hạn"
summary: "2PC đạt nguyên tử qua nhiều tài nguyên thế nào: log của coordinator và participant, vì sao chặn khi coordinator chết, 3PC và mạng chia cắt, XA trong Java, PREPARE TRANSACTION của PostgreSQL."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 36
tags: [two-phase-commit, three-phase-commit, xa, jta, prepared-transaction, atomic-commit]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-69, q-system-design-70]
relatedArticles: [system-design-distributed-transactions, system-design-consensus-leader-election]
---

Two-phase commit là lời giải "đúng sách giáo khoa" cho câu hỏi "làm sao commit cùng lúc ở nhiều database". Nó cho kết quả nguyên tử thật, được hỗ trợ bởi hầu hết database và chuẩn XA, và vẫn chạy bên trong nhiều hệ thống lớn (Kafka transactions, Google Spanner). Nó cũng nổi tiếng vì một điểm yếu mà mọi người phỏng vấn đều hỏi: khi coordinator chết đúng lúc, các participant bị kẹt và giữ khoá mà không thể tự quyết. Bài [Giao dịch phân tán](system-design-distributed-transactions) đặt 2PC cạnh saga và TCC; bài này đi vào chính giao thức: từng bước, từng bản ghi log, từng kịch bản sự cố, 3PC và vì sao nó không được dùng, và cách vận hành 2PC trên production.

## 1. Tổng quan: atomic commit là gì và tại sao cần giao thức

Mục này trả lời: bài toán atomic commit phát biểu thế nào, 2PC giải nó ra sao ở mức ý tưởng, và khi nào 2PC là lựa chọn hợp lý.

### 1.1 Vấn đề cần giải quyết

Bộ phận tài chính của **ShopNow** có hai database PostgreSQL trên cùng một cụm nội bộ: `ledger` (sổ cái kế toán) và `settlement` (lệnh quyết toán cho người bán). Cuối mỗi ngày, job quyết toán làm hai việc cho mỗi người bán:

- Ghi bút toán "phải trả người bán X: 12.400.000 đồng" vào `ledger`.
- Tạo lệnh chuyển tiền 12.400.000 đồng cho người bán X trong `settlement`.

Yêu cầu kiểm toán: **không được** có bút toán mà không có lệnh chuyển, và ngược lại, kể cả khi job chết giữa chừng. Phiên bản đầu tiên commit hai database lần lượt:

- Một lần job bị OOMKilled sau khi commit `ledger`, trước khi commit `settlement`: 37 người bán có bút toán mà không có lệnh chuyển. Kế toán mất hai ngày đối soát bằng tay.
- Đội thử đảo thứ tự (commit `settlement` trước): một lần khác có lệnh chuyển mà không có bút toán, và tiền được chuyển đi thật.

Cả hai database đều hỗ trợ prepared transaction, cùng nằm trong một trung tâm dữ liệu, giao dịch ngắn, và cần **nguyên tử tuyệt đối**. Đây đúng là bài toán 2PC được thiết kế cho.

### 1.2 Two-phase commit là gì

**Atomic commit** là bài toán: một tập các **participant** (mỗi bên có một transaction cục bộ) phải cùng đi tới **một** quyết định, COMMIT hoặc ABORT, sao cho:

1. Mọi participant ra cùng một quyết định (nhất trí).
2. Quyết định COMMIT chỉ có khi **mọi** participant đều đồng ý commit được.
3. Nếu không có lỗi và mọi bên đồng ý, kết quả là COMMIT.
4. Quyết định đã ra thì không đổi.

**Two-phase commit** (2PC) giải bài toán này bằng một **coordinator** và hai pha:

- **Pha 1 (prepare / voting):** coordinator hỏi từng participant "anh có chắc commit được không?". Participant nào trả lời YES phải **ghi bền** mọi thứ cần để commit, và từ lúc đó **không được tự ý huỷ**.
- **Pha 2 (commit / completion):** nếu mọi bên YES, coordinator ghi quyết định COMMIT vào log bền rồi gửi COMMIT cho mọi bên; nếu có bên NO (hoặc không trả lời), coordinator gửi ABORT.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một đám cưới. Người chủ hôn (coordinator) hỏi cô dâu "con có đồng ý không", rồi hỏi chú rể. Mỗi người nói "đồng ý" là đã cam kết: không được rút lại, phải chờ tuyên bố. Khi cả hai đồng ý, chủ hôn tuyên bố "hai con đã là vợ chồng" (quyết định), và từ đó mọi người tuân theo. Nếu chủ hôn ngất xỉu ngay sau khi cả hai đã nói "đồng ý" và trước khi tuyên bố, cô dâu chú rể đứng chờ trên lễ đài: không ai có quyền tự tuyên bố, cũng không ai được bỏ về.

Phép so sánh đúng ở ba điểm: mỗi bên bỏ phiếu trước, nói "đồng ý" là cam kết, và chỉ một người có quyền tuyên bố. Nó minh hoạ luôn điểm yếu: người tuyên bố biến mất thì mọi người phải chờ. Nó chỉ thiếu một chi tiết: nếu **một** trong hai người nói "không đồng ý", chủ hôn có thể tuyên bố huỷ ngay, không có gì bị kẹt.

**Vị trí trong hệ thống.**

```text
 Job quyết toán
     │ begin XA
     ▼
 Transaction manager (coordinator) ── log bền: "XID 7f3a: COMMIT"
     │ prepare / commit                      │ prepare / commit
     ▼                                       ▼
 PostgreSQL ledger (participant)        PostgreSQL settlement (participant)
   PREPARE TRANSACTION 'xid-7f3a'         PREPARE TRANSACTION 'xid-7f3a'
   COMMIT PREPARED 'xid-7f3a'             COMMIT PREPARED 'xid-7f3a'
```

### 1.3 Dùng để làm gì

- **Nhiều database trong cùng một hạ tầng tin cậy**, giao dịch ngắn, cần nguyên tử: như quyết toán của ShopNow.
- **Database và message queue hỗ trợ XA** trong ứng dụng doanh nghiệp truyền thống (JMS broker hỗ trợ XA, ví dụ ActiveMQ/Artemis, IBM MQ).
- **Bên trong hệ thống phân tán** như một khối xây dựng: Kafka transactions dùng một transaction coordinator và marker commit trên nhiều partition; Google Spanner chạy 2PC giữa các nhóm Paxos khi transaction chạm nhiều shard.
- **Database phân tán** (sharded) commit transaction trải nhiều shard: nhiều hệ thống NewSQL dùng biến thể của 2PC.

### 1.4 Vì sao chọn 2PC (và khi nào không)

| Tiêu chí | 2PC | Saga | Gộp về một database |
|---|---|---|---|
| Nguyên tử | Có | Không (bù trừ) | Có |
| Cô lập | Có (giữ khoá tới pha 2) | Không | Có |
| Khi coordinator chết sau pha 1 | Participant **chặn**, giữ khoá | Không áp dụng | Không áp dụng |
| Độ trễ thêm | 2 vòng đi về + log bền ở coordinator và participant | Mỗi bước một vòng | Không |
| Yêu cầu | Mọi bên hỗ trợ prepare (XA) | Mỗi bước có bù trừ | Dữ liệu cùng chỗ |

**Khi nào không nên dùng 2PC:**

- **Giữa các microservice qua HTTP**, hoặc với hệ thống bên ngoài (cổng thanh toán, ngân hàng): chúng không có pha prepare, và bạn không muốn khoá của mình phụ thuộc vào sức khoẻ của đội khác.
- **Giao dịch dài hoặc có người dùng tham gia** (chờ khách thanh toán): khoá bị giữ trong suốt thời gian đó.
- **Availability quan trọng hơn cô lập**: một participant chậm làm mọi transaction toàn cục chậm theo, và coordinator chết làm dữ liệu bị khoá.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Giao dịch phân tán: bản đồ lựa chọn](system-design-distributed-transactions). Bài [Consensus và bầu leader](system-design-consensus-leader-election) giúp hiểu mục 3.6.

- **Mục 2**: thuật ngữ và mô hình tư duy "điểm không thể quay lại".
- **Mục 3**: giao thức từng bước với log, phân tích sự cố ở từng thời điểm, vì sao 2PC chặn, các tối ưu (presumed abort, read-only, one-phase), 3PC và lý do nó thất bại khi mạng chia cắt, cách các hệ thống hiện đại gỡ nút chặn (2PC trên Paxos).
- **Mục 4**: prepared transaction trên PostgreSQL bằng tay, XA trong Java với JTA, viết một coordinator tối giản có log để hiểu phục hồi, quyết toán của ShopNow.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: theo dõi transaction treo, timeout, xử lý heuristic.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được từng bước của 2PC, chỉ ra chính xác thời điểm nó chặn, phân biệt 2PC với 3PC và Paxos Commit, và vận hành được prepared transaction mà không để chúng giữ khoá mãi mãi.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về thời điểm một bên mất quyền tự quyết.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Coordinator** (transaction manager) | Điều phối hai pha, ghi và phát quyết định | Narayana, Atomikos, coordinator của Kafka |
| **Participant** (resource manager) | Một tài nguyên có transaction cục bộ tham gia | PostgreSQL `ledger` |
| **XID** | Định danh toàn cục của giao dịch phân tán | `xid-7f3a` |
| **Vote YES / NO** | Trả lời pha 1: commit được / không | `PREPARE` thành công / lỗi |
| **Prepared** (in-doubt) | Trạng thái của participant sau khi vote YES, trước khi nhận quyết định | Có trong `pg_prepared_xacts` |
| **Decision record** | Bản ghi quyết định COMMIT/ABORT trên log bền của coordinator | "XID 7f3a: COMMIT" |
| **Blocking** | Participant không thể tiến tiếp tới khi liên lạc được với coordinator | Giữ khoá chờ |
| **Heuristic decision** | Participant tự commit hoặc rollback một transaction đang treo (vi phạm giao thức) | XA `HEURRB`, `HEURCOM`, `HEURMIX` |
| **Presumed abort** | Tối ưu: không có bản ghi quyết định nghĩa là ABORT | Ít ghi log hơn |
| **XA / JTA** | Chuẩn X/Open cho 2PC / API Java (`jakarta.transaction`) | `XAResource.prepare(xid)` |

**Mô hình tư duy: điểm không thể quay lại của mỗi bên.**

```text
 Participant:  làm việc ──▶ [vote YES: ghi bền "prepared"] ──▶ chờ ──▶ COMMIT/ABORT
               ↑ tự huỷ được                ↑ từ đây KHÔNG tự quyết được nữa (in-doubt)

 Coordinator:  gửi prepare ──▶ nhận đủ vote ──▶ [ghi bền "COMMIT"] ──▶ gửi commit
                                                  ↑ điểm quyết định toàn cục duy nhất

 Quy tắc an toàn:  participant không bao giờ quên mình đã vote YES (ghi bền trước khi trả lời)
                   coordinator không bao giờ quên quyết định (ghi bền trước khi gửi)
 Cái giá:         giữa "vote YES" và "nhận quyết định", participant phụ thuộc hoàn toàn coordinator
```

Mọi phân tích sự cố ở mục 3 đều là đặt câu hỏi "lỗi xảy ra trước hay sau điểm không thể quay lại của ai".

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: giao thức với log, sự cố ở từng thời điểm, vì sao chặn, các tối ưu, 3PC, và cách hệ thống hiện đại gỡ nút chặn.

### 3.1 Giao thức từng bước, kèm log

Sơ đồ dưới đây theo giao dịch quyết toán của ShopNow qua hai database, với các lần ghi log bền được nêu rõ.

```flow
title: 2PC quyết toán qua hai database, kèm log bền
actors: Coordinator, ledger (PostgreSQL), settlement (PostgreSQL)
Coordinator -> ledger (PostgreSQL): BEGIN; INSERT bút toán (XID 7f3a) | Làm việc như transaction thường, giữ khoá dòng.
Coordinator -> settlement (PostgreSQL): BEGIN; INSERT lệnh chuyển (XID 7f3a)
Coordinator -> Coordinator: ghi log "7f3a: BEGIN, participants = ledger, settlement" | Để biết phải hỏi ai khi phục hồi.
Coordinator -> ledger (PostgreSQL): PREPARE TRANSACTION 'xid-7f3a' | Pha 1.
ledger (PostgreSQL) -> ledger (PostgreSQL): ghi WAL + trạng thái prepared, fsync | Sống sót qua khởi động lại.
ledger (PostgreSQL) --> Coordinator: YES
Coordinator -> settlement (PostgreSQL): PREPARE TRANSACTION 'xid-7f3a'
settlement (PostgreSQL) --> Coordinator: YES
Coordinator -> Coordinator: ghi log "7f3a: COMMIT", fsync | Điểm quyết định: từ đây giao dịch CHẮC CHẮN commit.
Coordinator -> ledger (PostgreSQL): COMMIT PREPARED 'xid-7f3a' | Pha 2: commit, nhả khoá.
Coordinator -> settlement (PostgreSQL): COMMIT PREPARED 'xid-7f3a'
Coordinator -> Coordinator: ghi log "7f3a: END" (không cần fsync) | Có thể dọn bản ghi.
```

Chi tiết các bước:

1. **Thực hiện:** coordinator (hoặc ứng dụng thay mặt nó) chạy các thao tác trên từng participant trong transaction cục bộ gắn với XID. Khoá được giữ như bình thường.
2. **Ghi danh sách participant** (tuỳ cài đặt; với presumed abort có thể bỏ qua, mục 3.4).
3. **Prepare:** gửi `prepare(xid)` cho từng bên. Mỗi bên kiểm tra mọi ràng buộc (deferred constraint, trigger), ghi **bền** toàn bộ thay đổi cùng trạng thái "prepared", rồi trả YES. Lỗi bất kỳ thì trả NO và tự rollback.
4. **Quyết định:** đủ YES thì ghi **bền** bản ghi COMMIT vào log của coordinator. Có NO hoặc timeout thì quyết định ABORT.
5. **Phát quyết định:** gửi `commit(xid)` (hoặc `rollback(xid)`) cho mọi bên. Mỗi bên áp dụng, nhả khoá, trả ACK.
6. **Kết thúc:** nhận đủ ACK thì ghi END; bản ghi có thể được dọn.

Số lần đi về: 2 (prepare, commit) cho mỗi participant. Số lần ghi bền bắt buộc: 1 ở mỗi participant (prepare) cộng 1 ở coordinator (quyết định), cộng commit ở participant. Đây là chi phí tối thiểu cho nguyên tử qua nhiều nơi.

Đã chạy thử trên PostgreSQL 16 (bật `max_prepared_transactions = 10`; mặc định là 0 nghĩa là tắt): `PREPARE TRANSACTION 'order-5001-inventory'` sau một `UPDATE` trừ tồn kho từ 10 xuống 8; transaction xuất hiện trong `pg_prepared_xacts`; một transaction khác cố `UPDATE` cùng dòng bị chặn và hết `lock_timeout` 2 giây; **khởi động lại** PostgreSQL, prepared transaction vẫn còn, dữ liệu vẫn là 10 (chưa commit); `COMMIT PREPARED` xong, dữ liệu thành 8.

**Hệ quả thực tế:** prepared transaction là trạng thái **bền** và **giữ khoá**, sống qua cả khởi động lại database; chỉ một lệnh `COMMIT PREPARED` hoặc `ROLLBACK PREPARED` mới gỡ được nó.

### 3.2 Sự cố ở từng thời điểm

Phân tích theo thời điểm xảy ra lỗi, dựa trên mô hình "điểm không thể quay lại":

| Lỗi xảy ra | Trạng thái | Phục hồi |
|---|---|---|
| Participant chết **trước khi** vote | Transaction cục bộ của nó bị rollback khi khởi động lại | Coordinator không nhận YES → ABORT mọi bên |
| Participant chết **sau khi** vote YES | Khi khởi động lại, nó thấy trạng thái prepared trong log | Hỏi coordinator quyết định, hoặc chờ coordinator gửi lại |
| Coordinator chết **trước khi** ghi quyết định | Không có bản ghi COMMIT | Khi phục hồi: ABORT (presumed abort); participant prepared được rollback |
| Coordinator chết **sau khi** ghi COMMIT, trước khi gửi xong | Có bản ghi COMMIT | Khi phục hồi: gửi lại COMMIT cho mọi bên (commit là idempotent) |
| Mạng mất giữa coordinator và một participant đã prepared | Participant in-doubt | Participant chờ; coordinator thử gửi lại cho tới khi được |
| Coordinator mất **vĩnh viễn** log (ổ đĩa hỏng) | Không ai biết quyết định | Cần người can thiệp: đối soát và quyết định heuristic |

Hai tính chất giữ cho giao thức đúng trong mọi trường hợp (trừ dòng cuối):

- **Participant không quên vote YES**: vì đã ghi bền trước khi trả lời.
- **Coordinator không quên quyết định**: vì đã ghi bền trước khi gửi; và có thể gửi lại bao nhiêu lần cũng được.

**Hệ quả thực tế:** 2PC **an toàn** (không bao giờ có một bên commit và một bên abort) dưới mọi kiểu sự cố có phục hồi; cái nó không bảo đảm là **tiến triển** (liveness): có những lúc mọi bên phải chờ.

### 3.3 Vì sao 2PC chặn

Trường hợp xấu nhất: mọi participant đã vote YES, coordinator chết **trước khi** gửi quyết định cho bất kỳ ai (dù có thể đã ghi COMMIT vào log của nó).

Các participant đang ở trạng thái prepared tự hỏi: "có nên commit không?"

1. Không thể tự **commit**: có thể coordinator đã quyết định ABORT (vì một bên khác đã vote NO mà mình không biết).
2. Không thể tự **abort**: có thể coordinator đã ghi COMMIT, và một bên khác đã nhận COMMIT và commit rồi.
3. Hỏi nhau cũng không đủ: nếu **mọi** participant còn sống đều đã vote YES và không ai nhận được quyết định, vẫn có khả năng coordinator đã ghi COMMIT (hoặc chưa), nên không ai biết chắc.

Vì vậy chúng **chờ** coordinator phục hồi, trong khi giữ mọi khoá của transaction. Đây chính là sự cố trên staging của ShopNow trong bài giao dịch phân tán: coordinator khởi động lại gần một phút, các dòng tồn kho bị khoá suốt thời gian đó.

Lý thuyết đã chứng minh đây không phải lỗi cài đặt: với mô hình mạng có thể mất tin và tiến trình có thể chết, không có giao thức atomic commit nào vừa luôn an toàn vừa luôn không chặn (kết quả liên quan tới bài toán đồng thuận và định lý FLP về việc không thể đạt đồng thuận tất định trong hệ bất đồng bộ có lỗi). Các giải pháp thực tế chỉ có thể: giảm khả năng chặn (3PC dưới giả định mạnh hơn), hoặc làm cho coordinator **không bao giờ thật sự chết** (nhân bản coordinator bằng đồng thuận, mục 3.6).

**Hệ quả thực tế:** thiết kế dùng 2PC phải tính tới việc một transaction treo có thể giữ khoá trong nhiều phút; giữ transaction ngắn, chạm ít dòng nóng, và có quy trình phục hồi coordinator nhanh.

### 3.4 Các tối ưu thường gặp

Cài đặt thật dùng vài tối ưu để giảm số lần ghi log và số tin nhắn:

1. **Presumed abort:** coordinator **không** ghi gì trước pha 1 và không ghi bản ghi ABORT; khi phục hồi, giao dịch không có bản ghi COMMIT được coi là ABORT. Participant hỏi về một XID mà coordinator không biết thì nhận ABORT. Giảm một lần ghi bền cho mỗi giao dịch, và hợp với thực tế (đa số giao dịch thất bại thì abort sớm).
2. **Read-only optimization:** participant không thay đổi gì trả lời "READ-ONLY" ở pha 1 và bị loại khỏi pha 2; nó không giữ khoá chờ quyết định.
3. **One-phase commit:** nếu chỉ có **một** participant ghi dữ liệu, coordinator bỏ qua pha prepare và gọi commit một pha (`XAResource.commit(xid, onePhase = true)`); không còn rủi ro chặn.
4. **Last resource commit / last agent:** một participant không hỗ trợ XA (ví dụ một database chỉ có transaction thường) có thể được commit **cuối cùng**, sau khi mọi bên khác đã prepared: coordinator dùng kết quả commit của nó làm quyết định. Chỉ dùng được cho **một** tài nguyên như vậy, và có kẽ hở khi mất kết nối đúng lúc commit tài nguyên đó (không biết nó đã commit chưa).

**Hệ quả thực tế:** transaction manager tốt tự áp dụng các tối ưu này; khi đọc log hoặc tính độ trễ của 2PC, nhớ rằng giao dịch chỉ ghi một tài nguyên thực chất không chạy 2PC.

### 3.5 Three-phase commit và lý do nó không được dùng rộng rãi

**Three-phase commit** (3PC, Dale Skeen, 1981) thêm một pha ở giữa để participant **không** bị chặn khi coordinator chết:

1. **CanCommit:** như prepare, nhưng participant chưa ghi bền cam kết; trả YES/NO.
2. **PreCommit:** nếu mọi bên YES, coordinator gửi PRECOMMIT ("mọi người đều đồng ý; chuẩn bị commit"); participant ghi nhận và ACK.
3. **DoCommit:** nhận đủ ACK, coordinator gửi COMMIT.

Ý tưởng then chốt: khi coordinator chết, các participant còn sống có thể **bầu** một coordinator mới và tự quyết theo quy tắc:

- Nếu **bất kỳ** participant nào đã nhận PRECOMMIT: nghĩa là mọi bên đã vote YES, nên an toàn để COMMIT.
- Nếu **không ai** nhận PRECOMMIT: chưa ai có thể đã commit (vì commit chỉ đến sau precommit), nên an toàn để ABORT.

Kèm timeout: participant ở trạng thái "chờ precommit" quá lâu thì tự abort; ở trạng thái "đã precommit, chờ commit" quá lâu thì tự commit.

3PC **không chặn** dưới giả định **fail-stop** (tiến trình chết là chết hẳn, và lỗi được phát hiện chính xác) và **mạng không chia cắt**. Trong thực tế, mạng có thể chia cắt:

1. Coordinator gửi PRECOMMIT tới participant A, rồi mạng chia đôi: {A} và {B, C}.
2. Nhóm {B, C} không ai nhận PRECOMMIT, bầu coordinator mới, quyết định **ABORT**.
3. A đã nhận PRECOMMIT, hết timeout chờ commit, tự quyết định **COMMIT**.
4. Kết quả: A commit, B và C abort. **Vi phạm nguyên tử**.

Thêm vào đó, 3PC tốn thêm một vòng đi về cho mỗi giao dịch. Với cái giá cao hơn 2PC mà vẫn không an toàn khi mạng chia cắt (điều thường gặp hơn "coordinator chết vĩnh viễn"), 3PC gần như không được dùng trong hệ thống thật. Câu trả lời của ngành cho "2PC chặn" là đi theo hướng khác (mục 3.6).

**Hệ quả thực tế:** trong phỏng vấn, 3PC là ví dụ tốt để chỉ ra rằng **bỏ chặn bằng timeout** đổi lấy **mất an toàn khi mạng chia cắt**; đó là đánh đổi cơ bản của hệ phân tán.

### 3.6 Gỡ nút chặn bằng coordinator nhân bản

Nếu vấn đề là "coordinator chết thì mọi người chờ", lời giải bền vững là làm cho **quyết định** của coordinator sống được qua việc một máy chết: lưu quyết định trên một nhóm máy đạt đồng thuận (Paxos, Raft).

- **Paxos Commit** (Jim Gray và Leslie Lamport, 2006): thay coordinator đơn lẻ bằng một nhóm acceptor chạy Paxos cho vote của từng participant; chừng nào đa số acceptor còn sống, quyết định luôn được biết. Không chặn trừ khi đa số acceptor cùng hỏng.
- **Google Spanner:** mỗi shard là một nhóm Paxos; transaction chạm nhiều shard chạy 2PC, nhưng coordinator và participant của 2PC là các **nhóm Paxos** (leader của mỗi nhóm), không phải máy đơn. Một máy chết, nhóm bầu leader mới và tiếp tục với cùng log.
- **Kafka transactions:** transaction coordinator là một broker, nhưng trạng thái giao dịch nằm trong topic nội bộ `__transaction_state` được nhân bản; coordinator chết thì broker khác (leader mới của partition đó) đọc log và hoàn tất giao dịch.

Ý tưởng chung: **2PC + đồng thuận để nhân bản log** = atomic commit không phụ thuộc vào một máy. Bài [Consensus và bầu leader](system-design-consensus-leader-election) giải thích đồng thuận.

**Hệ quả thực tế:** khi dùng 2PC qua transaction manager trong ứng dụng (JTA), log của transaction manager phải nằm trên lưu trữ bền và được phục hồi nhanh khi instance chết (ổ đĩa bền gắn với pod, hoặc log lưu trong database); đó là điểm yếu cần thiết kế, không phải chi tiết cài đặt.

## 4. Sử dụng trong thực tế

Mục này giải bài toán quyết toán của ShopNow ở mục 1.1. Phần prepared transaction đã chạy thử trên PostgreSQL 16; phần XA trong Java dùng JTA (`jakarta.transaction`) với một transaction manager như Narayana.

### 4.1 Bật và quan sát prepared transaction trên PostgreSQL

Bối cảnh: trước khi dùng XA, đội hiểu cơ chế bằng cách chạy tay. PostgreSQL mặc định **tắt** prepared transaction (`max_prepared_transactions = 0`).

```text
# postgresql.conf (cần khởi động lại)
max_prepared_transactions = 20        # ≥ số giao dịch XA đồng thời tối đa; 0 = tắt
```

Chạy tay một giao dịch hai pha trên một database (participant):

```sql
BEGIN;
INSERT INTO ledger_entries(merchant_id, amount_vnd, kind, settlement_xid)
VALUES (881, 12400000, 'PAYABLE', 'xid-7f3a');
PREPARE TRANSACTION 'xid-7f3a';          -- pha 1: ghi bền, giữ khoá, phiên có thể đóng

-- Từ một phiên khác, bất kỳ lúc nào (kể cả sau khi PostgreSQL khởi động lại):
SELECT gid, prepared, owner, database FROM pg_prepared_xacts;
COMMIT PREPARED 'xid-7f3a';              -- pha 2 (hoặc ROLLBACK PREPARED 'xid-7f3a')
```

Những gì đã kiểm chứng trên PostgreSQL 16 (mục 3.1): transaction prepared giữ khoá dòng (transaction khác bị chặn), sống qua lần khởi động lại, và dữ liệu chỉ thay đổi sau `COMMIT PREPARED`. Thêm hai điều cần biết:

- Sau `PREPARE TRANSACTION`, phiên (connection) **không còn** gắn với transaction đó; transaction tồn tại độc lập, được định danh bằng `gid`. Bất kỳ phiên nào có quyền đều có thể commit nó.
- Prepared transaction giữ **mọi** tài nguyên của transaction: khoá dòng, khoá bảng, và chặn `VACUUM` dọn các phiên bản dòng cũ hơn nó. Một prepared transaction bị bỏ quên vài ngày làm bảng phình to và khoá tồn tại mãi (mục 5.1).

Sơ đồ dưới đây theo đúng thí nghiệm đó trên database ledger: phiên A prepare rồi đóng, database khởi động lại, phiên B bị chặn, và chỉ một lệnh commit tường minh mới gỡ được.

```flow
title: Prepared transaction sống qua lần khởi động lại và giữ khoá tới khi được commit
actors: Phiên A (coordinator), PostgreSQL ledger, Phiên B (job khác), Phiên C (DBA)
Phiên A (coordinator) -> PostgreSQL ledger: BEGIN; UPDATE dòng merchant 881; PREPARE TRANSACTION 'xid-7f3a' | Pha 1: thay đổi đã ghi bền vào WAL, khoá dòng vẫn giữ.
Phiên A (coordinator) -> Phiên A (coordinator): đóng kết nối, coordinator chết | Transaction không bị huỷ khi phiên đóng.
PostgreSQL ledger -> PostgreSQL ledger: khởi động lại | Khi phục hồi, transaction prepared được dựng lại từ WAL.
Phiên B (job khác) -> PostgreSQL ledger: UPDATE cùng dòng merchant 881
PostgreSQL ledger -x Phiên B (job khác): bị chặn (chờ khoá) | Không có timeout mặc định: job đứng mãi nếu không đặt lock_timeout.
Phiên C (DBA) -> PostgreSQL ledger: SELECT gid, prepared FROM pg_prepared_xacts
PostgreSQL ledger --> Phiên C (DBA): xid-7f3a, prepared từ trước lần khởi động lại
Phiên C (DBA) -> PostgreSQL ledger: COMMIT PREPARED 'xid-7f3a' | Chỉ làm khi đã biết quyết định của coordinator.
PostgreSQL ledger --> Phiên B (job khác): khoá được nhả, UPDATE của B chạy tiếp
note: Quyết định COMMIT hay ROLLBACK phải lấy từ log của coordinator, không được đoán
```

Ba bài học vận hành từ sơ đồ. Một, đặt `lock_timeout` cho các job và request chạm vào bảng có tham gia 2PC, để một prepared transaction bị bỏ quên biến thành lỗi rõ ràng (`canceling statement due to lock timeout`) thay vì hàng loạt kết nối đứng chờ và cạn connection pool. Hai, cảnh báo khi `pg_prepared_xacts` có dòng có `prepared` cũ hơn vài phút: trong luồng bình thường, khoảng giữa `PREPARE` và `COMMIT PREPARED` chỉ là vài mili giây. Ba, quyền `COMMIT PREPARED` bằng tay chỉ dành cho runbook có bước tra log của coordinator (hoặc của transaction manager JTA) để lấy quyết định; commit một nhánh mà nhánh kia đã rollback chính là phá vỡ tính nguyên tử mà 2PC sinh ra để bảo vệ.

### 4.2 XA trong Java với JTA

Bối cảnh: job quyết toán dùng hai `DataSource` XA và một transaction manager JTA. Ứng dụng viết như một transaction bình thường; transaction manager lo hai pha.

```java
import javax.sql.XADataSource;
import org.postgresql.xa.PGXADataSource;

XADataSource ledgerXa() {
    PGXADataSource ds = new PGXADataSource();          // driver PostgreSQL có sẵn class XA
    ds.setUrl("jdbc:postgresql://pg-fin-1:5432/ledger");
    ds.setUser("settlement_job");
    ds.setPassword(secret("ledger"));
    return ds;
}
```

Hai `XADataSource` được bọc bởi pool có hỗ trợ XA của transaction manager (Narayana, Atomikos), và Spring dùng `JtaTransactionManager`. Spring Boot 3 không còn tự cấu hình Atomikos hay Bitronix như Spring Boot 2; dùng starter do cộng đồng Narayana (dự án Snowdrop) hoặc Atomikos cung cấp cho Spring Boot 3, và kiểm tra phiên bản tương thích trước khi chọn.

Code nghiệp vụ không thấy hai pha:

```java
@Transactional                                              // JtaTransactionManager: giao dịch XA
public void settleMerchant(long merchantId, long amountVnd, String settlementId) {
    ledgerJdbc.sql("""
            insert into ledger_entries(merchant_id, amount_vnd, kind, settlement_id)
            values (:m, :a, 'PAYABLE', :s)
            """).param("m", merchantId).param("a", amountVnd).param("s", settlementId).update();
    settlementJdbc.sql("""
            insert into payout_orders(merchant_id, amount_vnd, settlement_id, status)
            values (:m, :a, :s, 'NEW')
            """).param("m", merchantId).param("a", amountVnd).param("s", settlementId).update();
}   // khi method trả về: TM gọi prepare() trên cả hai, ghi log quyết định, rồi commit()
```

Khi method kết thúc, transaction manager:

1. Gọi `XAResource.end(xid)` rồi `prepare(xid)` trên từng tài nguyên (driver gửi `PREPARE TRANSACTION` với gid mã hoá từ XID).
2. Đủ YES: ghi quyết định vào **log của transaction manager** (thư mục object store của Narayana, hoặc file log của Atomikos).
3. Gọi `commit(xid, false)` trên từng tài nguyên.

Nếu chỉ một `DataSource` có ghi trong transaction, transaction manager dùng one-phase commit (mục 3.4).

**Yêu cầu vận hành quan trọng nhất:** log của transaction manager phải nằm trên **lưu trữ bền**, không phải hệ thống file tạm của container. Pod job bị xoá cùng với log của nó nghĩa là các giao dịch đã prepared mà chưa commit sẽ không còn ai biết quyết định (mục 5.2).

### 4.3 Coordinator tối giản để hiểu phục hồi

Bối cảnh: để đội hiểu rõ trách nhiệm của coordinator (và để có thể tự phục hồi khi transaction manager hỏng), ta viết một coordinator tối giản cho đúng hai database PostgreSQL, với log là một bảng trong database thứ ba. Đây là code học tập, không phải để thay transaction manager thật.

```sql
-- Log của coordinator (database riêng, bền)
CREATE TABLE tx_log (
    xid          text PRIMARY KEY,
    decision     text,                    -- NULL (chưa quyết), COMMIT, ABORT
    participants text[] NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    finished_at  timestamptz
);
```

```java
final class MiniCoordinator {
    private final JdbcClient log;                            // database của coordinator
    private final Map<String, JdbcClient> participants;     // "ledger", "settlement"

    void run(String xid, Map<String, String> sqlByParticipant) {
        log.sql("insert into tx_log(xid, participants) values (:x, :p)")
           .param("x", xid).param("p", sqlByParticipant.keySet().toArray(String[]::new)).update();

        boolean allYes = true;
        for (var e : sqlByParticipant.entrySet()) {          // pha 1
            try {
                participants.get(e.getKey()).sql("begin; " + e.getValue() + "; prepare transaction '" + xid + "'").update();
            } catch (Exception ex) {
                allYes = false;
                break;
            }
        }

        String decision = allYes ? "COMMIT" : "ABORT";
        log.sql("update tx_log set decision = :d where xid = :x").param("d", decision).param("x", xid).update();  // điểm quyết định
        finish(xid, decision);                               // pha 2
    }

    void finish(String xid, String decision) {
        String cmd = decision.equals("COMMIT") ? "commit prepared '" : "rollback prepared '";
        for (String p : participantsOf(xid)) {
            try { participants.get(p).sql(cmd + xid + "'").update(); }
            catch (Exception ex) { if (!isUnknownGid(ex)) throw ex; }   // đã xong từ trước: idempotent
        }
        log.sql("update tx_log set finished_at = now() where xid = :x").param("x", xid).update();
    }

    /** Chạy khi coordinator khởi động lại. */
    void recover() {
        for (var row : log.sql("select xid, decision from tx_log where finished_at is null")
                          .query((rs, n) -> Map.entry(rs.getString(1), Optional.ofNullable(rs.getString(2)).orElse("ABORT")))
                          .list()) {
            finish(row.getKey(), row.getValue());            // không có quyết định = ABORT (presumed abort)
        }
    }
}
```

Bản này rút gọn (ghép SQL bằng chuỗi chỉ chấp nhận được vì XID do chính coordinator sinh và có định dạng cố định; câu lệnh nghiệp vụ không bao giờ nên ghép chuỗi). Điều nó cho thấy:

- **Thứ tự ghi log quyết định trước pha 2** là thứ làm cho phục hồi đúng: sau khi coordinator chết ở bất kỳ điểm nào, `recover()` biết phải commit hay abort.
- **Pha 2 idempotent**: commit một gid đã commit báo "không tồn tại", coi như xong.
- **Presumed abort**: giao dịch chưa có quyết định khi coordinator chết được rollback ở mọi bên.
- **Điểm yếu của 2PC hiện ra rõ**: nếu database của coordinator không truy cập được, `recover()` không chạy được, và các prepared transaction ở `ledger`, `settlement` giữ khoá chờ.

### 4.4 Quyết toán của ShopNow: có nên dùng 2PC?

Bối cảnh: so sánh 2PC với phương án không dùng 2PC cho cùng bài toán, rồi chọn.

**Phương án A: XA qua hai database** (mục 4.2). Ưu: nguyên tử thật, code nghiệp vụ đơn giản. Nhược: cần transaction manager và lưu trữ bền cho log của nó, `max_prepared_transactions` trên hai database, quy trình xử lý transaction treo.

**Phương án B: không 2PC, dùng tham chiếu chéo và đối soát.** Ghi bút toán và lệnh chuyển với cùng `settlement_id`; ghi `ledger` trước trong transaction cục bộ; một job quét các `settlement_id` có ở `ledger` mà chưa có ở `settlement` và tạo bù (idempotent theo `settlement_id`); lệnh chuyển chỉ được thực thi sau khi kiểm tra bút toán tương ứng tồn tại.

**Phương án C: gộp hai bảng về một database** (bút toán và lệnh chuyển cùng `ledger`), dùng transaction cục bộ; service quyết toán đọc lệnh chuyển qua outbox.

Đội chọn **C** về lâu dài (hai bảng luôn đổi cùng nhau, cùng đội tài chính sở hữu), và dùng **A** trong giai đoạn chuyển đổi vì hai database đã tồn tại và cùng nằm trong một cụm tin cậy. Phương án B bị loại vì khoảng thời gian "có bút toán mà chưa có lệnh" vẫn tồn tại, dù được tự sửa sau.

Bài học khớp với bản đồ ở bài giao dịch phân tán: 2PC là lựa chọn hợp lý khi mọi participant là tài nguyên XA trong cùng hạ tầng, giao dịch ngắn, cần nguyên tử tuyệt đối; và câu hỏi "có nên gộp ranh giới không" luôn được hỏi trước.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều liên quan tới trạng thái prepared: bền, giữ khoá, và chỉ được gỡ bởi quyết định của coordinator.

### 5.1 Prepared transaction bị bỏ quên

- **Triệu chứng:** một số dòng bị khoá mãi (các `UPDATE` chờ tới `lock_timeout`); bảng và index phình to vì `VACUUM` không dọn được; `pg_prepared_xacts` có giao dịch rất cũ.
- **Nguyên nhân:** coordinator chết và không phục hồi (mất log), hoặc ai đó chạy `PREPARE TRANSACTION` bằng tay rồi quên; prepared transaction không tự hết hạn.
- **Cách phát hiện:** cảnh báo khi `pg_prepared_xacts` có bản ghi cũ hơn vài phút; theo dõi `age` của transaction cũ nhất.
- **Cách sửa:** phục hồi coordinator để nó tự hoàn tất; nếu log đã mất, quyết định bằng tay sau khi đối soát với các participant khác (mục 7), rồi `COMMIT PREPARED` hoặc `ROLLBACK PREPARED`.

### 5.2 Log của transaction manager không bền

- **Triệu chứng:** sau khi pod job bị xoá hoặc chuyển node, có giao dịch treo ở database mà transaction manager mới không biết gì.
- **Nguyên nhân:** log (object store) nằm trên hệ thống file tạm của container; mất cùng pod.
- **Cách phát hiện:** kiểm tra cấu hình đường dẫn log; diễn tập xoá pod giữa giao dịch.
- **Cách sửa:** log trên volume bền gắn với một danh tính ổn định (StatefulSet), hoặc cấu hình transaction manager lưu log vào database; quy trình phục hồi được kiểm thử.

### 5.3 Quyết định heuristic làm vỡ nguyên tử

- **Triệu chứng:** sau một sự cố, một database có dữ liệu của giao dịch, database kia không có; transaction manager báo `HeuristicMixedException`.
- **Nguyên nhân:** một participant (hoặc DBA) tự commit/rollback giao dịch đang treo để gỡ khoá mà không biết quyết định của coordinator.
- **Cách phát hiện:** log của transaction manager có ngoại lệ heuristic; đối soát giữa các participant theo XID.
- **Cách sửa:** không bao giờ tự quyết khi còn có thể lấy được quyết định từ coordinator; nếu buộc phải quyết, tra log coordinator hoặc các participant khác trước; đối soát sau đó.

### 5.4 Dùng 2PC cho giao dịch dài hoặc chạm dòng nóng

- **Triệu chứng:** thông lượng giảm mạnh; độ trễ tăng; một participant chậm làm mọi giao dịch toàn cục chậm.
- **Nguyên nhân:** khoá được giữ qua hai vòng đi về và các lần ghi bền; giao dịch dài nhân thời gian giữ khoá; dòng nóng (một tài khoản tổng) bị tuần tự hoá.
- **Cách phát hiện:** thời gian từ prepare tới commit; số giao dịch chờ khoá trên dòng nóng.
- **Cách sửa:** giữ giao dịch XA ngắn, chỉ chạm đúng các dòng cần; tách dòng nóng; nếu không làm được, xem lại có cần 2PC không.

:::pitfall Coi XA là "transaction thường nhưng qua nhiều database"
Code `@Transactional` trông giống hệt, nhưng hành vi lúc sự cố khác hẳn: một giao dịch XA có thể treo ở trạng thái prepared, giữ khoá qua cả khởi động lại database, và chỉ được gỡ bởi transaction manager. Đưa XA vào hệ thống nghĩa là đưa vào một thành phần quan trọng ngang database (log của transaction manager) cùng quy trình xử lý giao dịch treo.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này đặt các giao thức atomic commit cạnh nhau.

**So sánh giao thức:**

| Tiêu chí | 2PC | 3PC | 2PC trên đồng thuận (Paxos Commit, Spanner) |
|---|---|---|---|
| An toàn (không có kết quả lẫn) | Có | **Không** khi mạng chia cắt | Có |
| Chặn khi coordinator chết | Có | Không (dưới fail-stop, không chia cắt) | Không, trừ khi đa số nhóm hỏng |
| Vòng đi về | 2 | 3 | 2 + đồng thuận trong nhóm |
| Dùng trong thực tế | Phổ biến (XA, database phân tán) | Hiếm | Database phân tán hiện đại, Kafka (log nhân bản) |

**2PC hay phương án khác cho một bài toán cụ thể:**

| Điều kiện | Nghiêng về |
|---|---|
| Mọi bên hỗ trợ XA, cùng hạ tầng tin cậy, giao dịch ngắn, cần nguyên tử và cô lập | 2PC |
| Dữ liệu luôn đổi cùng nhau, cùng đội sở hữu | Gộp về một database |
| Có bên là service HTTP hoặc hệ thống ngoài | Saga, TCC, giữ chỗ có hạn |
| Chỉ cần "ghi DB + phát sự kiện" | Outbox |
| Availability khi một bên lỗi quan trọng hơn cô lập | Saga, outbox |

**Cây quyết định nhanh:**

```text
Cần atomic commit qua nhiều tài nguyên?
├─ Gộp được về một database?                          → gộp
├─ Có bên không hỗ trợ prepare (HTTP, bên ngoài)?     → saga / TCC / giữ chỗ (không 2PC)
└─ Mọi bên hỗ trợ XA, cùng hạ tầng, giao dịch ngắn
    ├─ Chấp nhận khả năng chặn khi coordinator chết?  → 2PC qua transaction manager
    │     + log bền, max_prepared_transactions, cảnh báo giao dịch treo, quy trình phục hồi
    └─ Không chấp nhận chặn                           → database/hệ thống có commit trên đồng thuận
3PC: chỉ để hiểu đánh đổi, không dùng trong hệ thống có thể chia cắt mạng
```

## 7. Vận hành production

Mục này nêu những gì cần đo, cảnh báo và quy trình khi dùng 2PC trên production.

**Cấu hình:**

- `max_prepared_transactions` (PostgreSQL) bằng hoặc lớn hơn số giao dịch XA đồng thời tối đa; giá trị này cũng phải được đặt **giống hoặc lớn hơn** trên replica (standby) của PostgreSQL, nếu không replica không khởi động được.
- Log của transaction manager trên lưu trữ bền, có backup; danh tính của instance transaction manager ổn định (node identifier) để phục hồi đúng giao dịch của nó.
- Timeout giao dịch ở transaction manager (ví dụ 30 giây): giao dịch chưa tới pha prepare quá thời hạn bị rollback, không để khoá giữ lâu trước pha 1.

**Metric và cảnh báo:**

| Metric | Nguồn | Cảnh báo |
|---|---|---|
| Số prepared transaction và tuổi lớn nhất | `select count(*), max(now() - prepared) from pg_prepared_xacts` | Tuổi lớn nhất > 1–2 phút |
| Thời gian từ prepare tới commit | Metric của transaction manager | Tăng: participant hoặc coordinator chậm |
| Số giao dịch đang phục hồi (in-doubt) | Transaction manager (recovery manager) | > 0 kéo dài |
| Ngoại lệ heuristic | Log transaction manager | Bất kỳ lần nào |
| Khoá chờ trên bảng tham gia XA | `pg_locks`, `pg_stat_activity` | Số phiên chờ khoá tăng |

**Runbook: có prepared transaction treo lâu.**

1. Lấy `gid` từ `pg_prepared_xacts`; gid do transaction manager sinh thường chứa định danh của nó và XID.
2. Kiểm tra transaction manager có đang chạy và recovery manager có thấy giao dịch đó không. Nếu có, để nó tự hoàn tất; kiểm tra vì sao chưa hoàn tất (participant khác không truy cập được?).
3. Nếu transaction manager đã mất log: kiểm tra **các participant khác** có giao dịch cùng XID. Nếu ở một participant đã commit (không còn trong `pg_prepared_xacts` và dữ liệu đã có), quyết định là COMMIT; nếu mọi participant còn prepared và không có bằng chứng commit, ABORT an toàn theo presumed abort **chỉ khi** chắc chắn coordinator chưa ghi COMMIT.
4. Chạy `COMMIT PREPARED` hoặc `ROLLBACK PREPARED` trên mọi participant còn treo, cùng một quyết định.
5. Ghi lại sự cố, đối soát dữ liệu nghiệp vụ theo XID.

**Kiểm thử:** diễn tập định kỳ trên staging: giết transaction manager ngay sau pha prepare, xác nhận khoá được giữ, khởi động lại và xác nhận giao dịch được hoàn tất tự động; xoá hẳn pod (mất volume nếu cấu hình sai) để chứng minh log bền thật.

## 8. Góc phỏng vấn

2PC là câu hỏi kinh điển. Người phỏng vấn muốn bạn chỉ ra đúng thời điểm nó chặn và vì sao 3PC không phải lời giải.

:::interview "Giải thích two-phase commit. Khi nào nó bị chặn?"
**Ý chính:**

1. Coordinator gửi prepare; mỗi participant ghi bền thay đổi và trạng thái prepared rồi vote YES (từ đó không được tự huỷ) hoặc NO.
2. Đủ YES: coordinator ghi bền quyết định COMMIT rồi gửi commit; có NO hoặc timeout trước khi quyết định: ABORT.
3. An toàn nhờ hai lần ghi bền: participant không quên vote, coordinator không quên quyết định; pha 2 idempotent nên gửi lại được.
4. Chặn khi mọi participant đã vote YES mà coordinator chết trước khi gửi quyết định: participant không tự commit (có thể coordinator đã abort) cũng không tự abort (có thể đã có bên commit), nên giữ khoá chờ.

**Điểm cộng:** nêu presumed abort, read-only và one-phase commit; prepared transaction của PostgreSQL sống qua khởi động lại và chặn VACUUM; hệ thống hiện đại gỡ nút chặn bằng coordinator nhân bản trên Paxos/Raft (Spanner, Kafka).

**Câu trả lời bị trừ điểm:** "2PC chặn vì chậm" (chậm khác với chặn) hoặc không phân biệt được thời điểm trước và sau khi vote.
:::

:::interview "Three-phase commit giải quyết gì? Vì sao không ai dùng?"
**Trả lời:** 3PC thêm pha PreCommit giữa vote và commit, để khi coordinator chết, các participant còn sống tự quyết được: có ai đã nhận PreCommit thì commit, không ai nhận thì abort, kèm timeout. Nó không chặn dưới giả định fail-stop và mạng không chia cắt. Khi mạng chia cắt, một bên đã nhận PreCommit có thể tự commit trong khi nhóm còn lại quyết định abort: vi phạm nguyên tử. Thêm một vòng đi về mà vẫn không an toàn khi chia cắt mạng, nên thực tế người ta dùng 2PC với coordinator nhân bản bằng đồng thuận thay vì 3PC.

**Câu trả lời bị trừ điểm:** "3PC tốt hơn 2PC vì không chặn" mà không nói tới chia cắt mạng.
:::

## Key takeaways

- 2PC: participant ghi bền và vote YES thì mất quyền tự quyết; coordinator ghi bền quyết định rồi mới gửi.
- 2PC an toàn dưới sự cố có phục hồi nhưng chặn khi coordinator chết sau pha vote; participant giữ khoá chờ.
- Prepared transaction của PostgreSQL bền qua khởi động lại, giữ khoá và chặn VACUUM; mặc định tắt (`max_prepared_transactions = 0`).
- 3PC bỏ chặn bằng pha PreCommit và timeout nhưng vi phạm nguyên tử khi mạng chia cắt; gần như không được dùng.
- Hệ thống hiện đại gỡ nút chặn bằng log coordinator nhân bản trên đồng thuận (Paxos Commit, Spanner, Kafka).
- Dùng XA cần log transaction manager bền, cảnh báo giao dịch treo, và runbook quyết định thủ công có đối soát.
