---
id: art-system-design-distributed-transactions
slug: system-design-distributed-transactions
title: "Giao dịch phân tán: 2PC, saga, TCC hay thiết kế lại ranh giới? Bản đồ lựa chọn"
summary: "Khi một thao tác trải trên nhiều database hoặc service: bảo đảm nào bị mất, so sánh 2PC/XA, saga, TCC, giữ chỗ có hạn và outbox theo atomicity, isolation, availability, và cây quyết định."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 34
tags: [distributed-transaction, two-phase-commit, saga, tcc, reservation, consistency]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-67, q-system-design-68]
relatedArticles: [system-design-saga-outbox, system-design-two-phase-commit, system-design-saga-deep-dive]
---

Trong một database, "trừ tồn kho, tạo đơn, trừ tiền ví" là một transaction: hoặc cả ba xảy ra, hoặc không gì cả. Khi ba việc đó nằm ở ba service với ba database, câu "hoặc tất cả, hoặc không gì" không còn miễn phí nữa. Có nhiều cách để lấy lại một phần bảo đảm đó: two-phase commit, saga, TCC, giữ chỗ có hạn, outbox. Mỗi cách đổi một thứ lấy một thứ khác. Bài này là bản đồ: đặt các lựa chọn cạnh nhau theo cùng tiêu chí để bạn chọn đúng cho từng bài toán. Hai bài [2PC và 3PC](system-design-two-phase-commit) và [Saga chuyên sâu](system-design-saga-deep-dive) đi chi tiết vào từng giao thức.

## 1. Tổng quan: giao dịch phân tán là gì và tại sao khó

Mục này trả lời: điều gì mất đi khi một thao tác trải trên nhiều nơi lưu dữ liệu, có những họ giải pháp nào, và khi nào câu trả lời đúng là "đừng làm giao dịch phân tán".

### 1.1 Vấn đề cần giải quyết

Luồng đặt hàng của **ShopNow** sau khi tách service gồm ba bước ở ba nơi:

1. **Inventory service**: trừ tồn kho (database inventory).
2. **Order service**: tạo đơn (database order).
3. **Wallet service**: trừ tiền ví ShopNow Pay của khách (database wallet).

Đội viết code đơn giản nhất: gọi lần lượt ba service. Trong tháng đầu tiên, đối soát phát hiện:

- **412 đơn có tồn kho bị trừ nhưng không có đơn hàng**: order service timeout sau khi inventory đã trừ; không ai trả lại tồn kho. Sản phẩm hiển thị "hết hàng" dù kho vẫn còn.
- **37 khách bị trừ tiền ví hai lần**: wallet trả lời chậm, checkout thử lại, ví trừ thêm lần nữa.
- **9 đơn hàng tồn tại nhưng ví không bị trừ**: wallet lỗi sau khi đơn đã tạo; đơn vẫn được giao.
- **Một đội đề xuất dùng XA (2PC) cho cả ba database** để "có transaction thật". Thử trên staging: mỗi lần đặt hàng chậm thêm vài chục mili giây, và khi một lần coordinator bị khởi động lại giữa chừng, các dòng tồn kho của sản phẩm nóng bị khoá gần một phút, chặn mọi đơn khác.

Không có cách nào lấy lại **đầy đủ** bảo đảm của một transaction cục bộ mà không trả giá. Câu hỏi đúng là: thao tác này cần bảo đảm **nào**, và chấp nhận trả giá **gì**.

### 1.2 Giao dịch phân tán là gì

**Transaction cục bộ** (trong một database) cho bốn bảo đảm ACID: **nguyên tử** (tất cả hoặc không gì), **nhất quán** (ràng buộc luôn đúng), **cô lập** (transaction khác không thấy trạng thái dở dang), **bền** (đã commit thì không mất).

**Giao dịch phân tán** là một thao tác nghiệp vụ thay đổi dữ liệu ở **nhiều nơi lưu trữ độc lập** (nhiều database, nhiều service, hoặc database cộng một hệ thống ngoài như cổng thanh toán, message broker). Không có một transaction manager chung nào thấy được tất cả, nên mỗi bảo đảm phải được dựng lại bằng giao thức hoặc thiết kế.

Các họ giải pháp chính:

| Họ | Ý tưởng một câu |
|---|---|
| **Thiết kế lại ranh giới** | Đưa những dữ liệu phải đổi cùng nhau về một database để dùng transaction cục bộ |
| **Two-phase commit (2PC/XA)** | Một coordinator hỏi mọi bên "chuẩn bị xong chưa", rồi ra lệnh "commit" hoặc "huỷ" cho tất cả |
| **Saga** | Chuỗi transaction cục bộ; nếu bước sau thất bại thì chạy các bước **bù trừ** để huỷ hiệu ứng của bước trước |
| **TCC** (Try-Confirm-Cancel) | Mỗi bên có ba thao tác: giữ tạm tài nguyên (Try), xác nhận (Confirm), huỷ giữ (Cancel) |
| **Giữ chỗ có hạn** (reservation) | Giữ tài nguyên với thời hạn; hết hạn mà chưa xác nhận thì tự trả |
| **Outbox + consumer idempotent** | Ghi dữ liệu và sự kiện trong một transaction cục bộ; bên khác cập nhật theo sự kiện, chấp nhận nhất quán sau |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc tổ chức một chuyến du lịch cần đặt vé máy bay, khách sạn và xe đưa đón ở ba công ty khác nhau:

- **2PC** giống một đại lý gọi cả ba công ty: "giữ giúp tôi, đừng bán cho ai khác, chờ tôi xác nhận". Khi cả ba đồng ý giữ, đại lý nói "chốt" với cả ba. Nếu đại lý ngất xỉu giữa chừng, ba công ty cứ giữ chỗ mãi không dám bán.
- **Saga** giống tự đặt từng thứ một: đặt vé, rồi đặt phòng; phòng hết thì huỷ vé (có thể mất phí huỷ). Không ai phải chờ ai, nhưng có lúc bạn đã có vé mà chưa có phòng.
- **TCC / giữ chỗ có hạn** giống đặt vé "giữ chỗ 24 giờ chưa thanh toán": giữ được, có thời hạn, không xác nhận thì tự huỷ.
- **Thiết kế lại ranh giới** giống mua tour trọn gói của một công ty: một hợp đồng cho tất cả.

Phép so sánh cho thấy đúng đánh đổi chính: 2PC giữ nhất quán chặt nhưng làm mọi bên **chờ** người điều phối; saga không ai chờ ai nhưng có những khoảng trạng thái dở dang **nhìn thấy được** và bù trừ không phải lúc nào cũng hoàn hảo (phí huỷ, email đã gửi).

**Vị trí trong hệ thống.**

```text
                   ┌── 2PC: coordinator ──prepare/commit──▶ DB inventory, DB order, DB wallet
 placeOrder() ─────┤
                   ├── Saga: orchestrator ──bước 1──▶ inventory ──bước 2──▶ order ──bước 3──▶ wallet
                   │                        ◀──bù trừ khi bước sau lỗi──
                   └── Một DB: BEGIN; UPDATE stock; INSERT order; UPDATE wallet; COMMIT;
```

### 1.3 Dùng để làm gì

Bài toán nào cũng có dạng "nhiều thay đổi phải nhất quán với nhau":

- **Đặt hàng**: tồn kho, đơn hàng, thanh toán.
- **Chuyển tiền giữa hai ví** ở hai service hoặc hai ngân hàng.
- **Đặt chỗ**: vé, ghế, phòng, suất giao hàng; giữ rồi xác nhận khi thanh toán xong.
- **Ghi dữ liệu và phát sự kiện**: lưu đơn và gửi message Kafka (database + broker là hai hệ thống).
- **Đồng bộ với hệ thống ngoài**: đơn trong ShopNow và đơn ở đối tác vận chuyển.

### 1.4 Vì sao chọn cách nào (và khi nào không cần giao dịch phân tán)

| Tiêu chí | Một DB (thiết kế lại) | 2PC / XA | Saga | TCC / giữ chỗ | Outbox + nhất quán sau |
|---|---|---|---|---|---|
| Nguyên tử | Có | Có (nếu không có sự cố "heuristic") | Không: dùng bù trừ | Gần đúng: Confirm/Cancel | Không: các bên cập nhật dần |
| Cô lập | Có | Có (giữ khoá tới khi commit) | **Không**: thấy trạng thái dở dang | Một phần: tài nguyên bị giữ, không bị dùng | Không |
| Khi một bên chết | Không áp dụng | **Chặn**: khoá bị giữ tới khi phục hồi | Bước khác vẫn chạy; bù trừ sau | Hết hạn tự trả | Sự kiện chờ, xử lý khi bên kia sống lại |
| Độ trễ thêm | Không | 2 vòng đi về + ghi log đồng bộ | Mỗi bước một vòng; tổng thời gian dài hơn | Thêm vòng Confirm | Bất đồng bộ |
| Yêu cầu với các bên | — | Mọi bên hỗ trợ XA/prepare | Mỗi bước có bù trừ idempotent | Mỗi bên cài Try/Confirm/Cancel | Consumer idempotent |
| Độ phức tạp | Thấp | Trung bình (hạ tầng), cao khi sự cố | Cao (thiết kế bù trừ) | Cao | Thấp tới trung bình |

**Khi nào không cần giao dịch phân tán:**

- **Dữ liệu vốn thuộc về nhau**: đơn hàng và các dòng của nó, ví và lịch sử giao dịch của ví. Chúng phải nằm cùng một database; tách chúng ra service riêng là ranh giới sai (bài [Monolith hay microservices](system-design-monolith-microservices)).
- **Nghiệp vụ chấp nhận nhất quán sau vài giây**: cộng điểm thưởng sau khi đặt hàng, cập nhật thống kê. Outbox và consumer idempotent là đủ; không cần saga hay 2PC.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Saga và transactional outbox](system-design-saga-outbox) (giới thiệu saga và outbox). Bài [Idempotency](system-design-idempotency) giúp hiểu yêu cầu với các bước và bù trừ.

- **Mục 2**: thuật ngữ và mô hình tư duy "bảo đảm nào, trả giá gì".
- **Mục 3**: vì sao không thể có ACID miễn phí qua nhiều nơi, 2PC hoạt động và vướng ở đâu (ở mức đủ để so sánh), saga đổi isolation lấy availability ra sao, TCC và giữ chỗ có hạn, outbox cho trường hợp database cộng broker, các trạng thái "không rõ".
- **Mục 4**: áp vào ShopNow: gom ví và đơn về đâu, giữ chỗ tồn kho có hạn, saga đặt hàng có bù trừ, outbox cho điểm thưởng, chuyển tiền giữa hai ví, và bảng quyết định cho từng luồng.
- **Mục 5–6**: các bẫy và cây quyết định.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn nói được với từng luồng nghiệp vụ "luồng này cần bảo đảm gì và dùng cách nào", thay vì mặc định một công cụ cho mọi nơi.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để chọn giải pháp.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Participant** (resource manager) | Một nơi lưu dữ liệu tham gia giao dịch | DB inventory |
| **Coordinator** (transaction manager) | Thành phần điều phối 2PC | Narayana, Atomikos |
| **XA** | Chuẩn giao tiếp 2PC giữa coordinator và resource manager | `XAResource` trong Java (JTA) |
| **Compensating transaction** | Transaction cục bộ huỷ hiệu ứng nghiệp vụ của một bước trước | Trả lại tồn kho đã trừ |
| **Pivot step** | Bước mà sau đó saga không quay lui được nữa, chỉ đi tiếp | Trừ tiền thành công |
| **Orchestration / choreography** | Saga có một bộ điều phối / các service phản ứng theo sự kiện của nhau | `OrderSaga` / sự kiện `StockReserved` |
| **Try / Confirm / Cancel** | Ba thao tác của TCC | Giữ 50.000 đồng / trừ hẳn / huỷ giữ |
| **Reservation with TTL** | Giữ tài nguyên có thời hạn, tự trả nếu không xác nhận | Giữ hàng 15 phút |
| **Semantic lock** | Đánh dấu trạng thái "đang xử lý" ở mức nghiệp vụ để các thao tác khác biết | Đơn ở trạng thái `PENDING` |
| **Eventual consistency** | Các bên sẽ nhất quán sau một khoảng thời gian | Điểm thưởng cập nhật sau vài giây |

**Mô hình tư duy: mỗi giải pháp là một lựa chọn trong tam giác "nhất quán chặt, sẵn sàng, đơn giản".**

```text
                  Nhất quán chặt (atomic + isolated)
                          ▲
                 Một DB ● │ ● 2PC/XA (đổi: chặn khi coordinator/participant chết, độ trễ)
                          │
                          │      ● TCC / giữ chỗ (đổi: mỗi bên thêm 2 thao tác, thời hạn)
                          │
      Đơn giản ◀──────────┼──────────────────────▶ Sẵn sàng khi một bên lỗi
                          │   ● Saga (đổi: thấy trạng thái dở dang, thiết kế bù trừ)
                          │ ● Outbox + nhất quán sau (đổi: trễ, không quay lui)

 Câu hỏi cho mỗi luồng: nếu trong 5 giây người dùng/hệ thống khác thấy trạng thái dở dang
 thì có hại gì? Nếu một bên chết 5 phút thì các bên khác có được phép đứng chờ không?
```

Hai câu hỏi cuối thường quyết định nhanh nhất: luồng cần **cô lập** thì nghiêng về một DB hoặc 2PC; luồng cần **sẵn sàng** khi một bên lỗi thì nghiêng về saga, giữ chỗ có hạn, outbox.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế ở mức đủ để so sánh: vì sao không có ACID miễn phí qua nhiều nơi, 2PC, saga, TCC và giữ chỗ có hạn, outbox, và các trạng thái "không rõ".

### 3.1 Vì sao không có ACID miễn phí qua nhiều nơi

Bản chất của vấn đề là **không có một điểm commit chung**. Trong một database, commit là một thao tác duy nhất (ghi một bản ghi commit vào WAL): trước nó, không có gì; sau nó, có tất cả. Với ba database, có ba điểm commit riêng, và giữa chúng luôn có khoảng thời gian một số đã commit, một số chưa.

Mạng làm vấn đề tệ hơn: khi gửi "commit" cho một bên và không nhận được phản hồi, bên gửi **không biết** bên kia đã commit hay chưa. Đây là bài toán "hai vị tướng" (two generals problem) kinh điển: qua một kênh có thể mất tin, hai bên không thể chắc chắn cùng đạt được đồng thuận trong thời gian hữu hạn.

Mọi giải pháp vì vậy chọn một trong hai hướng:

1. **Tạo ra một điểm quyết định chung** và bắt mọi bên chờ nó (2PC: quyết định của coordinator). Đổi lại, mọi bên có thể phải **chờ** khi điểm quyết định không trả lời.
2. **Chấp nhận các điểm commit riêng** và xử lý các trạng thái trung gian bằng nghiệp vụ (saga, TCC, giữ chỗ, outbox). Đổi lại, trạng thái trung gian **tồn tại và có thể nhìn thấy**.

**Hệ quả thực tế:** "giao dịch phân tán hoàn hảo, nhanh, luôn sẵn sàng" không tồn tại; mỗi thiết kế chỉ chọn nơi đặt sự không hoàn hảo.

### 3.2 2PC ở mức đủ để so sánh

Sơ đồ dưới đây theo luồng đặt hàng của ShopNow nếu dùng 2PC qua ba database.

```flow
title: 2PC cho đặt hàng qua ba database
actors: Coordinator, DB inventory, DB order, DB wallet
Coordinator -> DB inventory: chạy UPDATE stock (trong transaction toàn cục) | Mỗi bên giữ khoá dòng như transaction thường.
Coordinator -> DB order: chạy INSERT order
Coordinator -> DB wallet: chạy UPDATE balance
Coordinator -> DB inventory: PREPARE | Pha 1: "anh có commit được không?"
DB inventory --> Coordinator: YES (đã ghi bền, vẫn giữ khoá) | Từ đây inventory không được tự ý huỷ.
Coordinator -> DB order: PREPARE
DB order --> Coordinator: YES
Coordinator -> DB wallet: PREPARE
DB wallet --> Coordinator: YES
Coordinator -> Coordinator: ghi quyết định COMMIT vào log bền | Điểm quyết định chung duy nhất.
Coordinator -> DB inventory: COMMIT (rồi DB order, DB wallet) | Pha 2. Mỗi bên commit và nhả khoá.
note: Nếu coordinator chết sau khi mọi bên đã YES: các bên giữ khoá, chờ, không tự quyết được
```

Điểm mạnh: kết quả **nguyên tử** và **cô lập** như một transaction (khoá được giữ tới pha 2). Điểm yếu, đủ để loại 2PC khỏi nhiều thiết kế:

1. **Blocking**: một bên đã trả YES thì không được tự commit hay huỷ; nếu coordinator chết, bên đó giữ khoá cho tới khi coordinator phục hồi. Với dòng tồn kho của sản phẩm nóng, đó là mọi đơn khác bị chặn (sự cố trên staging của ShopNow).
2. **Độ trễ và khoá dài hơn**: khoá được giữ qua hai vòng đi về và các lần ghi log bền.
3. **Mọi bên phải hỗ trợ prepare**: database thường hỗ trợ (XA), nhưng REST API của service khác, cổng thanh toán, hầu hết message broker thì không.

Bài [2PC và 3PC](system-design-two-phase-commit) đi chi tiết vào giao thức, phục hồi sau sự cố, XA trong Java và các trường hợp 2PC vẫn là lựa chọn đúng.

**Hệ quả thực tế:** 2PC hợp khi các bên là database (hoặc tài nguyên hỗ trợ XA) trong cùng một hạ tầng tin cậy, giao dịch ngắn, và cần cô lập; nó không hợp giữa các microservice nói chuyện qua HTTP.

### 3.3 Saga: đổi isolation lấy khả năng chịu lỗi

**Saga** (Hector Garcia-Molina và Kenneth Salem, 1987) chia thao tác thành chuỗi transaction cục bộ `T1, T2, ..., Tn`, mỗi `Ti` (trừ bước cuối) có một bù trừ `Ci`. Nếu `Tk` thất bại, chạy `C(k-1), ..., C1` theo thứ tự ngược.

Các bước với luồng đặt hàng (orchestration):

1. `T1` giữ tồn kho (inventory, commit cục bộ).
2. `T2` tạo đơn ở trạng thái `PENDING` (order, commit cục bộ).
3. `T3` trừ tiền ví (wallet, commit cục bộ).
4. `T4` xác nhận đơn `CONFIRMED`.
5. Nếu `T3` thất bại (ví không đủ tiền): chạy `C2` (huỷ đơn) và `C1` (trả tồn kho).

Mỗi bước commit ngay, không giữ khoá chờ ai, nên một service chết chỉ làm saga **dừng** ở bước đó; các saga khác và các service khác vẫn chạy. Đổi lại:

- **Không cô lập**: giữa `T1` và `C1`, người khác thấy tồn kho đã bị giảm. Giữa `T2` và `C2`, đơn `PENDING` tồn tại. Thiết kế phải chịu được điều đó (semantic lock: trạng thái `PENDING` mà các luồng khác hiểu).
- **Bù trừ là nghiệp vụ, không phải rollback**: email "đã đặt hàng" đã gửi thì không "un-send" được; bù trừ là gửi email huỷ. Một số bước không có bù trừ hợp lý, nên phải đặt chúng **sau** pivot.
- **Phải chịu lỗi giữa chừng**: orchestrator chết giữa các bước, message bị giao hai lần, bù trừ chạy trước bước (thứ tự đảo). Mọi bước và bù trừ phải idempotent, và trạng thái saga phải được lưu bền.

Bài [Saga và transactional outbox](system-design-saga-outbox) giới thiệu cấu trúc saga; bài [Saga chuyên sâu](system-design-saga-deep-dive) đi vào lưu trạng thái, timeout, đổi phiên bản saga đang chạy và vận hành.

**Hệ quả thực tế:** saga là mặc định cho luồng nghiệp vụ dài qua nhiều microservice; nó chỉ đúng khi mọi trạng thái trung gian đều có ý nghĩa nghiệp vụ và mọi bước trước pivot đều bù trừ được.

### 3.4 TCC và giữ chỗ có hạn

**TCC** làm "giữ chỗ" thành một phần của hợp đồng mỗi bên:

1. **Try**: kiểm tra và **giữ** tài nguyên mà không dùng hẳn (giữ 2 sản phẩm, giữ 500.000 đồng trong ví). Tài nguyên giữ không được ai khác dùng.
2. Nếu mọi Try thành công: gọi **Confirm** ở mọi bên (dùng hẳn phần đã giữ).
3. Nếu có Try thất bại: gọi **Cancel** ở những bên đã Try (trả phần đã giữ).

So với saga, TCC có **cô lập tốt hơn** ở mức tài nguyên: tiền đang giữ không hiển thị như "đã trừ" và không bị dùng hai lần; người dùng không thấy trạng thái nửa vời như "đã trừ tiền rồi hoàn lại". So với 2PC, TCC **không giữ khoá database** qua các vòng mạng: phần giữ là dữ liệu nghiệp vụ (cột `held_amount`), commit ngay.

**Giữ chỗ có hạn** (reservation with TTL) thêm một điều quan trọng: mỗi phần giữ có **thời hạn**. Nếu không có Confirm trước hạn (coordinator chết, khách bỏ trang thanh toán), phần giữ **tự hết hạn** và tài nguyên được trả lại. Đây là cách giải quyết vấn đề "chặn mãi" của 2PC ở tầng nghiệp vụ: không ai phải giữ mãi khi bên điều phối biến mất.

Yêu cầu với mỗi bên: ba thao tác idempotent; Cancel chịu được việc tới **trước** Try (Try bị chậm trên mạng, coordinator đã timeout và gửi Cancel): ghi nhận Cancel, rồi khi Try tới thì từ chối; Confirm chỉ thành công khi phần giữ còn hiệu lực.

**Hệ quả thực tế:** giữ chỗ có hạn là cách tự nhiên cho tồn kho, ghế, phòng, tiền đặt cọc; TCC đầy đủ đáng làm khi cả ba bên do bạn kiểm soát và luồng cần cô lập ở mức tài nguyên.

### 3.5 Outbox: database cộng message broker

Một dạng giao dịch phân tán phổ biến nhất bị bỏ qua: **lưu dữ liệu và gửi message**. `orderRepository.save(order)` rồi `kafkaTemplate.send(...)` là hai hệ thống; tiến trình chết giữa chừng thì có đơn mà không có sự kiện (hoặc ngược lại nếu gửi trước).

**Transactional outbox** biến nó thành transaction cục bộ:

1. Trong **cùng** transaction với việc ghi đơn, ghi một dòng vào bảng `outbox` chứa sự kiện.
2. Commit: đơn và sự kiện cùng tồn tại hoặc cùng không.
3. Một tiến trình relay (polling hoặc CDC) đọc `outbox` và gửi lên broker, thử lại cho tới khi thành công.
4. Consumer xử lý **idempotent** vì sự kiện có thể tới hơn một lần.

Outbox không làm cho bên nhận cập nhật "cùng lúc"; nó bảo đảm **chắc chắn sẽ** cập nhật (nhất quán sau). Nó là viên gạch nền của saga choreography và mọi luồng "cập nhật theo sự kiện". Bài [Transactional outbox chuyên sâu](system-design-transactional-outbox) đi vào chi tiết relay, thứ tự và vận hành.

**Hệ quả thực tế:** mọi chỗ "ghi DB rồi gửi message" trong code đều là một giao dịch phân tán ẩn; dùng outbox thay vì hy vọng tiến trình không chết giữa hai dòng.

### 3.6 Trạng thái "không rõ" là trạng thái thứ ba

Bất kể chọn giải pháp nào, mọi lời gọi qua mạng có ba kết quả: thành công, thất bại, **không rõ** (timeout sau khi đã gửi). Sự cố "trừ tiền ví hai lần" của ShopNow là do coi "không rõ" là "thất bại" và thử lại không có idempotency key.

Mỗi giải pháp xử lý trạng thái không rõ theo cách riêng:

| Giải pháp | Khi không rõ kết quả của một bên |
|---|---|
| 2PC | Coordinator hỏi lại bên đó (bên đó nhớ trạng thái prepared/committed); hoặc bên đó chờ coordinator |
| Saga | Thử lại bước với cùng idempotency key cho tới khi có kết quả rõ; không bù trừ một bước chưa rõ đã xảy ra hay chưa mà không có idempotency |
| TCC | Thử lại Try/Confirm/Cancel với cùng mã giao dịch; mọi thao tác idempotent |
| Gọi hệ thống ngoài (cổng thanh toán) | Truy vấn trạng thái theo mã giao dịch; đối soát cuối ngày |

**Hệ quả thực tế:** mọi bước của giao dịch phân tán cần một **mã định danh duy nhất** đi kèm (mã saga + tên bước, mã TCC), để "không rõ" luôn có thể được làm rõ bằng cách hỏi lại hoặc thử lại an toàn.

## 4. Sử dụng trong thực tế

Mục này áp bản đồ ở mục 3 vào ShopNow, sửa từng loại sai lệch ở mục 1.1. Code minh hoạ dùng Java 21 và Spring Boot 3.x; mục này tập trung vào **quyết định** cho từng luồng, các bài chuyên sâu có cài đặt đầy đủ.

### 4.1 Đầu tiên: có cần giao dịch phân tán không?

Bối cảnh: trước khi chọn giao thức, đội rà lại ranh giới. Ví ShopNow Pay và lịch sử giao dịch ví đã ở cùng service wallet (đúng). Nhưng có một phát hiện: **số dư điểm thưởng** đang nằm ở service loyalty, còn **điểm dùng để giảm giá khi đặt hàng** cần trừ cùng lúc với tiền ví.

Câu hỏi quyết định: điểm thưởng và ví có **luôn** đổi cùng nhau không, và có cùng một đội sở hữu không? Câu trả lời là có (cả hai là "phương tiện thanh toán" của ShopNow Pay). Đội gộp số dư điểm vào service wallet: một database, một transaction cho "trừ tiền + trừ điểm".

```sql
-- Một transaction cục bộ thay cho một giao dịch phân tán
BEGIN;
UPDATE wallets SET balance_vnd = balance_vnd - 450000 WHERE customer_id = 42 AND balance_vnd >= 450000;
UPDATE wallets SET points = points - 5000 WHERE customer_id = 42 AND points >= 5000;
INSERT INTO wallet_entries(customer_id, order_id, amount_vnd, points, kind) VALUES (42, 5001, -450000, -5000, 'ORDER_PAYMENT');
COMMIT;
```

Đây là giải pháp tốt nhất khi làm được: không giao thức, không bù trừ, không trạng thái dở dang. Bài học: một phần đáng kể các "giao dịch phân tán" là triệu chứng của ranh giới service chọn sai.

### 4.2 Tồn kho: giữ chỗ có hạn

Bối cảnh: sửa 412 đơn "trừ tồn kho mà không có đơn". Inventory không **trừ** ngay mà **giữ** có thời hạn; đơn hàng xác nhận phần giữ khi thanh toán xong.

```sql
CREATE TABLE stock_reservations (
    reservation_id  uuid PRIMARY KEY,          -- = mã saga đặt hàng: thử lại không giữ thêm
    sku             varchar(20) NOT NULL,
    quantity        int NOT NULL,
    status          varchar(20) NOT NULL,      -- HELD, CONFIRMED, RELEASED
    expires_at      timestamptz NOT NULL
);
```

```java
@Transactional
public boolean hold(UUID reservationId, String sku, int qty, Duration ttl) {
    if (reservations.exists(reservationId)) return reservations.isHeld(reservationId);   // idempotent
    int updated = jdbc.sql("""
            update stock set available = available - :q, held = held + :q
             where sku = :sku and available >= :q
            """).param("q", qty).param("sku", sku).update();
    if (updated == 0) return false;                                    // không đủ hàng
    reservations.insert(reservationId, sku, qty, "HELD", Instant.now(clock).plus(ttl));
    return true;
}

@Transactional
public void confirm(UUID reservationId) { ... }   // HELD -> CONFIRMED; held -= q (đã bán)

@Transactional
public void release(UUID reservationId) { ... }   // HELD -> RELEASED; available += q, held -= q (idempotent)
```

Sơ đồ dưới đây theo hai checkout: một khách thanh toán xong, một khách bỏ dở.

```flow
title: Giữ tồn kho có hạn: xác nhận khi thanh toán xong, tự trả khi hết hạn
actors: Order service, Inventory, stock_reservations, Job dọn giữ chỗ
Order service -> Inventory: hold(r1, sku 1001, 1, 15 phút) | Khách 1 bắt đầu checkout.
Inventory -> stock_reservations: available -1, held +1; insert r1 HELD
Order service -> Inventory: hold(r1, ...) lần nữa do timeout | reservation_id trùng: trả kết quả cũ, không giữ thêm.
Order service -> Inventory: hold(r2, sku 1001, 1, 15 phút) | Khách 2 bắt đầu checkout rồi bỏ đi.
Inventory -> stock_reservations: insert r2 HELD
Order service -> Inventory: confirm(r1) | Thanh toán của khách 1 thành công.
Inventory -> stock_reservations: r1 HELD -> CONFIRMED, held -1 | Hàng đã bán.
Job dọn giữ chỗ -> stock_reservations: tìm HELD có expires_at < now() | 15 phút sau: thấy r2.
Job dọn giữ chỗ -> Inventory: release(r2) | available +1, held -1: hàng quay lại để bán.
note: Không ai phải nhớ gọi bù trừ cho khách 2: thời hạn tự làm việc đó
```

Một job (bài job nền trong chủ đề này) quét `stock_reservations` có `status = 'HELD' and expires_at < now()` và gọi `release`. Kết quả: khi order service timeout hay checkout bị bỏ dở, tồn kho tự quay lại sau 15 phút, không cần ai nhớ bù trừ. Đây là "Try/Cancel tự động bằng thời gian" của TCC cho đúng một bên.

### 4.3 Saga đặt hàng có bù trừ

Bối cảnh: sửa 9 đơn "có đơn mà ví không bị trừ" và 37 lần "trừ hai lần". Đặt hàng thành một saga do order service điều phối; mỗi bước có idempotency key là `sagaId + tên bước`.

```text
Bước                 Service     Thao tác                          Bù trừ
1. Giữ tồn kho        inventory   hold(sagaId, sku, qty, 15 phút)   release(sagaId)
2. Tạo đơn PENDING    order       insert order(sagaId) PENDING       cancel order
3. Thanh toán (PIVOT) wallet      pay(sagaId, amount)                — (không quay lui; nếu cần thì hoàn tiền là nghiệp vụ riêng)
4. Xác nhận           inventory   confirm(sagaId)                    —
5. Xác nhận           order       CONFIRMED                          —
```

Các quyết định:

- **Thanh toán là pivot**: sau khi trừ tiền thành công, saga chỉ đi tiếp; các bước sau (xác nhận tồn kho, xác nhận đơn) phải là thao tác **luôn thành công khi thử lại** (giữ chỗ đã có, chỉ đổi trạng thái). Đó là lý do giữ tồn kho trước, thanh toán sau: bước dễ thất bại (hết hàng) nằm trước pivot.
- **Mã thanh toán = `sagaId`**: wallet coi `pay(sagaId)` lần thứ hai là trả lại kết quả cũ; không còn trừ hai lần.
- **Trạng thái saga lưu bền** trong bảng của order service: orchestrator khởi động lại thì tiếp tục từ bước dở.
- **Đơn `PENDING` là semantic lock**: trang "đơn của tôi" hiển thị "đang xử lý", không cho khách huỷ hay sửa trong lúc saga chạy.

Cài đặt đầy đủ orchestrator, lưu trạng thái, timeout và test nhánh lỗi ở bài [Saga chuyên sâu](system-design-saga-deep-dive) và bài [Saga và transactional outbox](system-design-saga-outbox).

### 4.4 Điểm thưởng và email: outbox, không saga

Bối cảnh: sau khi đơn `CONFIRMED`, cần cộng điểm thưởng tích luỹ (service loyalty) và gửi email. Nếu loyalty đang lỗi, đơn vẫn phải xác nhận; điểm cộng sau vài phút là chấp nhận được.

Đây **không** phải chỗ cho saga (không có gì cần quay lui) hay 2PC (không cần cô lập). Order service ghi sự kiện `OrderConfirmed` vào outbox trong cùng transaction với việc đổi trạng thái đơn; loyalty và notification nghe sự kiện, xử lý idempotent theo `orderId`.

```java
@Transactional
void confirmOrder(UUID sagaId) {
    Order o = orders.findBySagaId(sagaId).orElseThrow();
    o.confirm();
    outbox.append("OrderConfirmed", o.id(), Map.of("orderId", o.id(), "customerId", o.customerId(),
            "totalVnd", o.totalVnd()));                     // cùng transaction với đổi trạng thái
}
```

Quy tắc phân loại mà đội rút ra: **bước nào thất bại thì phải huỷ cả thao tác** thuộc saga; **bước nào thất bại thì chỉ cần thử lại sau** thuộc outbox.

### 4.5 Chuyển tiền giữa hai ví ở hai hệ thống

Bối cảnh: ShopNow cho phép rút tiền từ ví ShopNow Pay sang tài khoản ngân hàng liên kết. Hai bên là hai tổ chức; ngân hàng không hỗ trợ 2PC, chỉ có API với mã giao dịch.

Luồng theo kiểu TCC phía ShopNow, saga với bên ngoài:

```text
1. Try (nội bộ):   wallet giữ 2.000.000 đ: balance -= 2tr, held += 2tr, ghi withdrawal HELD (mã W-881)
2. Gọi ngân hàng:  POST /transfers {ref: W-881, amount: 2tr}   ← ref = idempotency key phía ngân hàng
   ├─ Thành công  → Confirm (nội bộ): held -= 2tr, withdrawal SUCCEEDED
   ├─ Thất bại rõ → Cancel (nội bộ): balance += 2tr, held -= 2tr, withdrawal FAILED
   └─ Không rõ    → KHÔNG cancel; withdrawal UNKNOWN; hỏi lại GET /transfers?ref=W-881 theo lịch,
                    đối soát cuối ngày nếu vẫn không rõ
```

Điểm then chốt là nhánh **không rõ**: huỷ giữ tiền khi ngân hàng có thể đã chuyển tức là cho khách rút hai lần. Trạng thái `UNKNOWN` là một trạng thái thật trong máy trạng thái, có job hỏi lại và có đối soát. Bài [Case study sổ cái thanh toán](system-design-payment-ledger) và bài [Resilience cho thanh toán và đặt vé](system-design-resilience-payments-booking) đi sâu vào trạng thái không rõ với hệ thống ngoài.

### 4.6 Bảng quyết định cho các luồng của ShopNow

Bối cảnh: kết quả cuối cùng của đợt rà soát, dùng làm tài liệu thiết kế.

| Luồng | Cần cô lập? | Một bên chết thì được chờ? | Giải pháp |
|---|---|---|---|
| Trừ tiền + trừ điểm | Có | Không áp dụng | **Một database** (gộp ranh giới) |
| Tồn kho khi đặt hàng | Ở mức tài nguyên | Không | **Giữ chỗ có hạn** |
| Đặt hàng (tồn kho, đơn, thanh toán) | Một phần (semantic lock) | Không | **Saga orchestration**, thanh toán là pivot |
| Điểm thưởng, email sau khi xác nhận | Không | Có (cập nhật sau) | **Outbox + consumer idempotent** |
| Rút tiền ra ngân hàng | Ở mức tiền | Không | **TCC nội bộ + mã giao dịch với ngân hàng + đối soát** |
| Ghi đơn và cập nhật bảng thống kê trong hai database nội bộ cùng cụm, cùng đội | Có | Có (ngắn) | Có thể **2PC**, nhưng đội chọn outbox vì không cần cô lập |

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguồn của phần lớn sai lệch dữ liệu giữa các service.

### 5.1 Gọi tuần tự không có kế hoạch cho thất bại giữa chừng

- **Triệu chứng:** tài nguyên bị trừ mà không có bản ghi tương ứng ở bên khác (tồn kho trừ mà không có đơn); phát hiện qua đối soát hoặc khiếu nại.
- **Nguyên nhân:** gọi các service lần lượt như gọi method; không có bù trừ, không có giữ chỗ có hạn, không lưu trạng thái tiến trình.
- **Cách phát hiện:** job đối soát giữa các service (đếm tồn kho đã trừ so với đơn đã xác nhận).
- **Cách sửa:** chọn rõ saga, giữ chỗ có hạn hoặc outbox cho luồng đó (mục 4.6); lưu trạng thái tiến trình bền.

### 5.2 Coi "không rõ" là "thất bại"

- **Triệu chứng:** trừ tiền hai lần, chuyển tiền hai lần, hoặc huỷ một thao tác thực ra đã thành công.
- **Nguyên nhân:** timeout được xử lý như lỗi: thử lại không có idempotency key, hoặc chạy bù trừ ngay (mục 3.6).
- **Cách phát hiện:** đối soát với bên ngoài; bản ghi trùng cách nhau đúng bằng timeout.
- **Cách sửa:** mỗi bước có mã định danh duy nhất làm idempotency key; trạng thái `UNKNOWN` có hỏi lại và đối soát.

### 5.3 Dùng 2PC giữa các microservice

- **Triệu chứng:** độ trễ tăng; khi coordinator hoặc một service khởi động lại, dữ liệu bị khoá lâu và các thao tác khác bị chặn; các service không độc lập deploy được.
- **Nguyên nhân:** áp 2PC vào môi trường nó không hợp (mục 3.2): nhiều đội, HTTP, availability quan trọng hơn cô lập.
- **Cách phát hiện:** thời gian giữ khoá và số giao dịch "in-doubt" trên database; sự cố chặn dây chuyền khi một bên chậm.
- **Cách sửa:** saga, giữ chỗ có hạn, hoặc gộp ranh giới; chỉ giữ 2PC cho tài nguyên hỗ trợ XA trong cùng hạ tầng tin cậy.

### 5.4 Saga với bước không bù trừ được nằm trước bước dễ thất bại

- **Triệu chứng:** phải "bù trừ" một việc không thể huỷ: email đã gửi, hàng đã xuất kho, tiền đã chuyển ra ngoài; xử lý thủ công nhiều.
- **Nguyên nhân:** thứ tự bước không đặt pivot đúng chỗ (bài [Saga và transactional outbox](system-design-saga-outbox), mục 5.2).
- **Cách phát hiện:** liệt kê bước nào không có bù trừ thật; kiểm tra có bước nào có thể thất bại nằm sau nó không.
- **Cách sửa:** bước dễ thất bại và bù trừ được đặt trước; bước không quay lui được làm pivot; mọi bước sau pivot phải luôn thành công khi thử lại.

:::pitfall Ghi database rồi gửi message mà không có outbox
`save(order); kafka.send(event);` trông như hai dòng vô hại, nhưng là một giao dịch phân tán giữa database và broker. Tiến trình chết sau dòng thứ nhất là có đơn mà các service khác không bao giờ biết; gửi trước rồi lưu thì có sự kiện cho một đơn không tồn tại. Dùng outbox (hoặc CDC) cho mọi chỗ "ghi rồi phát sự kiện".
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại bản đồ lựa chọn ở dạng dùng được ngay khi thiết kế.

**So sánh theo tiêu chí:**

| Tiêu chí | Một DB | 2PC/XA | Saga | TCC / giữ chỗ | Outbox |
|---|---|---|---|---|---|
| Thấy trạng thái dở dang | Không | Không | Có | Thấy "đang giữ" | Có (trễ) |
| Chịu được một bên chết lâu | — | Không (chặn) | Có | Có (hết hạn) | Có (chờ) |
| Qua HTTP / hệ thống ngoài | — | Không | Có | Có | Có |
| Công sức thiết kế nghiệp vụ | Thấp | Thấp | Cao (bù trừ) | Cao (3 thao tác) | Thấp |
| Công sức hạ tầng | Thấp | Cao (coordinator, phục hồi) | Trung bình (trạng thái saga) | Trung bình (job hết hạn) | Trung bình (relay) |

**Cây quyết định nhanh:**

```text
Một thao tác nghiệp vụ thay đổi dữ liệu ở nhiều nơi?
├─ Các dữ liệu này luôn đổi cùng nhau, cùng đội sở hữu?   → gộp về một database
├─ Chỉ là "ghi DB + phát sự kiện" hoặc bên kia cập nhật sau được? → outbox + consumer idempotent
├─ Cần giữ tài nguyên khan hiếm trong lúc chờ bước khác?  → giữ chỗ có hạn (TCC nếu cả hai phía)
├─ Luồng dài qua nhiều service, có bước có thể thất bại cần huỷ cả luồng?
│                                                          → saga (thường orchestration), pivot đúng chỗ
└─ Mọi bên là DB hỗ trợ XA, cùng hạ tầng, giao dịch ngắn, cần cô lập chặt?
                                                           → 2PC có thể chấp nhận
Luôn: mỗi bước một mã định danh làm idempotency key; trạng thái "không rõ" có hỏi lại và đối soát
```

## 7. Góc phỏng vấn

Câu hỏi "2PC hay saga" gần như chắc chắn xuất hiện khi bài system design có nhiều service đụng tới tiền hoặc tồn kho. Người phỏng vấn muốn thấy bạn so sánh theo tiêu chí, không đọc thuộc định nghĩa.

:::interview "Đặt hàng cần trừ tồn kho, tạo đơn, trừ tiền ở ba service. Bạn bảo đảm nhất quán thế nào? Vì sao không dùng 2PC?"
**Cấu trúc câu trả lời:**

1. Trước tiên hỏi: có dữ liệu nào nên gộp về một database không (ví dụ tiền và điểm của cùng một ví).
2. 2PC cho nguyên tử và cô lập nhưng chặn khi coordinator hoặc một bên chết (khoá giữ tới khi phục hồi), thêm độ trễ, và đòi mọi bên hỗ trợ prepare; không hợp giữa microservice qua HTTP.
3. Đề xuất: giữ tồn kho có hạn; saga orchestration: giữ hàng → tạo đơn `PENDING` → thanh toán (pivot) → xác nhận; bù trừ cho các bước trước pivot.
4. Mỗi bước có idempotency key là `sagaId + bước`; trạng thái saga lưu bền; timeout là "không rõ", không phải "thất bại".
5. Việc sau xác nhận (điểm thưởng, email) qua outbox, không thuộc saga.

**Điểm cộng:** nói rõ saga mất cô lập và cách che bằng semantic lock; đặt bước dễ thất bại trước pivot; đối soát như lưới an toàn.

**Câu trả lời bị trừ điểm:** "dùng 2PC để có ACID" hoặc "dùng saga" mà không nói về bù trừ và trạng thái không rõ.
:::

:::interview "Saga khác TCC thế nào? Khi nào chọn TCC?"
**Trả lời:** saga chạy transaction cục bộ thật ở mỗi bước (tài nguyên bị dùng hẳn), thất bại thì bù trừ bằng nghiệp vụ ngược; người khác có thể thấy trạng thái dở dang. TCC chia mỗi bên thành Try (giữ), Confirm (dùng hẳn), Cancel (trả); tài nguyên đang giữ không bị dùng và không hiển thị như đã dùng, nên cô lập tốt hơn ở mức tài nguyên. Chọn TCC (hoặc giữ chỗ có hạn) khi tài nguyên khan hiếm hoặc nhạy (tiền, ghế, tồn kho) và bạn kiểm soát được các bên để cài ba thao tác; kèm thời hạn để phần giữ không bị kẹt khi bên điều phối biến mất.

**Câu trả lời bị trừ điểm:** "TCC là 2PC ở tầng ứng dụng nên cũng chặn" (TCC với thời hạn không chặn).
:::

## Key takeaways

- Không có ACID miễn phí qua nhiều nơi lưu trữ: mỗi giải pháp chọn nơi đặt sự không hoàn hảo.
- Trước khi chọn giao thức, kiểm tra ranh giới: dữ liệu luôn đổi cùng nhau nên ở một database.
- 2PC cho nguyên tử và cô lập nhưng chặn khi coordinator hoặc một bên chết; hợp với tài nguyên XA trong hạ tầng tin cậy.
- Saga đổi cô lập lấy khả năng chịu lỗi; cần bù trừ idempotent, pivot đúng chỗ, trạng thái lưu bền.
- Giữ chỗ có hạn và TCC cô lập ở mức tài nguyên mà không chặn; outbox cho "ghi DB + phát sự kiện".
- Timeout là trạng thái không rõ: mỗi bước một mã định danh làm idempotency key, có hỏi lại và đối soát.
