---
id: art-system-design-resilience-payments-booking
slug: system-design-resilience-payments-booking
title: "Resilience cho hệ thống trọng yếu: thanh toán và đặt vé khi mọi thứ hỏng giữa chừng"
summary: "Phối hợp các pattern resilience cho thanh toán và đặt vé: bất biến nghiệp vụ, ngân sách thời gian, kết quả không rõ, giữ ghế khi đang thanh toán, chuyển PSP an toàn, giảm tải theo ưu tiên, kèm case study sự cố."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 47
tags: [resilience, payments, ticket-booking, timeout, idempotency, load-shedding, failover]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-79, q-system-design-80]
relatedArticles: [system-design-payment-ledger, system-design-flash-sale]
---

Với trang danh sách sản phẩm, "resilience" nghĩa là vẫn hiển thị được gì đó khi một phụ thuộc chết: ẩn khối gợi ý, dùng giá trong cache. Với thanh toán và đặt vé, cùng những công cụ đó có thể gây hậu quả ngược: retry có thể trừ tiền hai lần, fallback "coi như thành công" có thể xuất vé không thu tiền, chuyển sang cổng thanh toán dự phòng khi cổng chính timeout có thể thu tiền khách hai nơi, và giữ ghế hết hạn đúng lúc khách đang nhập OTP có thể bán một ghế cho hai người. Bài này không giới thiệu lại từng pattern (đã có bài riêng cho [retry](system-design-retry-pattern), [circuit breaker](system-design-circuit-breaker), [bulkhead](system-design-bulkhead)); nó đi vào cách **phối hợp** chúng khi điều đáng bảo vệ không phải là thời gian hoạt động mà là **tiền và quyền sở hữu**.

## 1. Tổng quan: resilience khi sai một lần là mất tiền

Mục này trả lời: hệ thống trọng yếu khác hệ thống thông thường ở đâu khi có sự cố, mục tiêu của resilience ở đây là gì, và khi nào thiết kế này là quá mức.

### 1.1 Vấn đề cần giải quyết

**ShopNow Ticket** là mảng bán vé sự kiện của ShopNow. Đêm mở bán một concert 20.000 ghế, khoảng 300.000 người vào trong 10 phút đầu. Thanh toán đi qua hai cổng thanh toán (PSP, payment service provider): PSP-A là chính, PSP-B là dự phòng. Trong 40 phút, khi PSP-A bắt đầu chậm, hệ thống tạo ra năm loại hậu quả:

- **Trừ tiền hai lần.** Booking service gọi PSP-A với timeout 5 giây. PSP-A chậm, request timeout, code coi đó là thất bại và chuyển sang PSP-B. Thực ra PSP-A đã trừ tiền xong ở giây thứ 7. 1.140 khách bị trừ tiền ở cả hai cổng.
- **Bán một ghế cho hai người.** Giữ ghế có hạn 8 phút. Khách nhập OTP ở trang của ngân hàng mất 6 phút, quay lại thì PSP xác nhận thanh toán ở phút thứ 9. Tác vụ dọn giữ chỗ đã giải phóng ghế ở phút thứ 8 và người khác đã giữ ghế đó. Cả hai người đều có email "đặt vé thành công".
- **Thanh toán thành công nhưng không có vé.** Webhook từ PSP tới khi booking service đang quá tải; nó trả 503, PSP thử lại vài lần rồi bỏ. Tiền đã thu, đơn vẫn "đang chờ thanh toán" và hết hạn.
- **Retry làm PSP chậm hơn.** Mỗi tầng (app, booking service, payment client) thử lại 3 lần: một lần bấm thanh toán thành tới 27 request tới PSP-A đang quá tải.
- **Trang chủ làm chết thanh toán.** Lượt tải bản đồ ghế (đọc nặng) và lượt xác nhận thanh toán dùng chung thread pool và connection pool. Khi hàng trăm nghìn người làm mới bản đồ ghế, request xác nhận thanh toán xếp hàng và timeout.

Mỗi pattern resilience đều có mặt: retry, timeout, fallback (PSP-B), giữ chỗ có hạn. Vấn đề là chúng được thiết kế cho "giữ hệ thống chạy", không phải cho "giữ đúng tiền và đúng quyền sở hữu".

### 1.2 Resilience cho hệ thống trọng yếu là gì

Với thanh toán và đặt vé, **resilience** là khả năng giữ các **bất biến nghiệp vụ** đúng trong mọi kiểu hỏng, và đưa mọi giao dịch về **trạng thái cuối** trong thời gian giới hạn, kể cả khi phải giảm tính năng hoặc từ chối bớt người dùng.

Ba bất biến của ShopNow Ticket:

1. **Tiền khớp với hàng**: tổng tiền đã thu của mỗi khách bằng giá trị vé khách nhận được (hoặc đã được hoàn).
2. **Một ghế một chủ**: không có hai vé hợp lệ cho cùng một ghế của cùng một suất diễn.
3. **Không treo vô hạn**: mọi đơn tới trạng thái cuối (đã xuất vé, đã huỷ, đã hoàn tiền) trong thời gian giới hạn (ví dụ 30 phút), dù có những bước phải xử lý tay.

Thứ tự ưu tiên khi phải chọn: giữ bất biến 1 và 2 trước, rồi mới tới tính sẵn sàng. Từ chối một khách ("hệ thống đang bận, vui lòng thử lại") tốt hơn nhiều so với trừ tiền khách hai lần.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc chuyển tiền ở quầy ngân hàng khi hệ thống chập chờn. Một giao dịch viên giỏi không bấm "chuyển" lần nữa khi màn hình treo; họ kiểm tra giao dịch đã đi chưa trước khi làm lại. Họ không đưa tiền mặt cho khách khi chưa chắc tài khoản đã bị trừ. Khi quá đông, họ phát số thứ tự và ưu tiên người đang làm dở giao dịch hơn người mới tới hỏi lãi suất. Và cuối ngày, họ đối chiếu sổ với két.

Phép so sánh đúng ở chỗ: không làm lại khi chưa biết kết quả, không giao hàng khi chưa chắc thu tiền, ưu tiên việc đang làm dở, và đối chiếu cuối cùng. Nó thiếu quy mô: hệ thống phải làm những việc đó tự động cho hàng nghìn giao dịch mỗi giây, với những phụ thuộc (PSP, ngân hàng) chậm theo cách không báo trước.

**Vị trí trong hệ thống.**

```text
 Client ──▶ Waiting room ──▶ Gateway (admission control theo ưu tiên, deadline)
                                │
                                ▼
            Booking service ─── seat_holds (PostgreSQL: nguồn sự thật của ghế)
              │      ▲  │
              │      │  └── outbox ──▶ Kafka ──▶ Ticketing (xuất vé), Notification, Refund worker
              ▼      │
            Payment service ── payment_attempts (khoá idempotency, trạng thái từng lần thử)
              │      ▲
   CB + bulkhead     │ webhook (có xác thực) + truy vấn trạng thái chủ động
   theo từng PSP     │
              ▼      │
            PSP-A (chính)      PSP-B (dự phòng: chỉ dùng khi chắc chắn PSP-A chưa thu)
                                │
            Bộ kiểm tra bất biến chạy liên tục + đối soát với file của PSP mỗi ngày
```

### 1.3 Dùng để làm gì

- **Không trừ tiền hai lần** dù client, gateway, service hay worker thử lại.
- **Không bán một ghế hai lần** dù giữ chỗ hết hạn, thanh toán tới muộn hay worker chạy chồng.
- **Không mất giao dịch** khi webhook mất, service chết giữa chừng hay PSP không trả lời.
- **Giữ được luồng thanh toán** khi lượng đọc tăng gấp trăm lần.
- **Chuyển sang PSP dự phòng** khi PSP chính sự cố, mà không thu tiền hai nơi.

### 1.4 Khác resilience thông thường ở đâu

| Công cụ | Ở trang sản phẩm | Ở thanh toán và đặt vé |
|---|---|---|
| Timeout | Hết giờ thì báo lỗi | Hết giờ nghĩa là **không biết** kết quả, không phải thất bại |
| Retry | Thử lại khi lỗi tạm thời | Chỉ thử lại với **cùng khoá idempotency**, có ngân sách |
| Fallback | Trả dữ liệu cũ hoặc mặc định | Không có "kết quả mặc định" cho tiền; fallback là xếp hàng xử lý sau hoặc từ chối |
| Hedging (gửi song song) | Giảm độ trễ đuôi | **Cấm** với thao tác thu tiền |
| Failover sang nhà cung cấp khác | Bình thường | Chỉ khi **chắc chắn** nhà cung cấp chính chưa thực hiện |
| Giảm tải | Từ chối request mới | Từ chối việc mới, **ưu tiên** việc đang làm dở (xác nhận thanh toán, webhook) |

**Khi nào không cần thiết kế này:**

- Lượng giao dịch nhỏ, một PSP, không có đợt mở bán: idempotency key, truy vấn trạng thái và đối soát hằng ngày (bài [Sổ cái thanh toán](system-design-payment-ledger)) là đủ; admission control theo ưu tiên và failover PSP là chi phí không cần.
- Hàng không có "chỗ cụ thể" (bán theo số lượng): mô hình giữ chỗ theo số lượng của bài [Flash sale](system-design-flash-sale) đơn giản hơn giữ ghế theo vị trí.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Idempotency](system-design-idempotency), [Retry pattern](system-design-retry-pattern), [Circuit breaker](system-design-circuit-breaker), [Sổ cái thanh toán](system-design-payment-ledger).

- **Mục 2**: thuật ngữ và mô hình tư duy "ba kết quả, ba bất biến".
- **Mục 3**: phân tích kiểu hỏng theo bất biến, ngân sách thời gian và deadline, kết quả không rõ, giữ ghế khi đang thanh toán, chuyển PSP an toàn, giảm tải theo ưu tiên, retry trong hệ thống tài chính, ổn định tĩnh và kiểm chứng.
- **Mục 4**: lời giải cho ShopNow Ticket: ngân sách, lan truyền deadline, bảng giữ ghế, bảng lần thử thanh toán và failover, xử lý thanh toán tới muộn, admission control, bộ kiểm tra bất biến.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: metric, cảnh báo, runbook, game day và case study đêm mở bán.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chỉ ra được với từng bước của luồng thanh toán: nó hỏng theo những kiểu nào, bất biến nào bị đe doạ, và dùng pattern nào, cấu hình ra sao để bảo vệ.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Bất biến** (invariant) | Điều kiện nghiệp vụ phải luôn đúng | Một ghế một chủ |
| **Kết quả không rõ** (unknown outcome) | Không biết thao tác ở phía bên kia đã xảy ra hay chưa | Timeout khi gọi PSP |
| **Deadline** | Thời điểm tuyệt đối mà sau đó kết quả không còn giá trị với người gọi | `now + 15s` khi khách bấm thanh toán |
| **Ngân sách thời gian** | Phần deadline còn lại chia cho các bước | 15s = 1s gateway + 2s booking + 10s PSP + 2s dự phòng |
| **Fencing token** | Giá trị kèm theo quyền, dùng để từ chối thao tác của chủ cũ | `hold_id` của lần giữ ghế |
| **Admission control** | Quyết định có nhận request vào xử lý hay không | Từ chối tải bản đồ ghế khi quá tải |
| **Load shedding** | Chủ động bỏ bớt việc để giữ việc quan trọng | Trả 503 cho request ưu tiên thấp |
| **Brownout** | Tắt tạm tính năng phụ để giảm tải | Bản đồ ghế tĩnh thay vì cập nhật realtime |
| **Static stability** | Hệ thống tiếp tục chạy đúng khi phần điều khiển hỏng, không cần hành động mới | Đã có đủ máy trước giờ mở bán, không chờ autoscale |
| **Đối soát** (reconciliation) | So sánh dữ liệu của mình với nguồn bên ngoài để tìm chênh lệch | So `payment_attempts` với file quyết toán PSP |

**Mô hình tư duy: mọi lời gọi ra ngoài có ba kết quả, và mọi quyết định phải giữ ba bất biến.**

```text
 Lời gọi PSP "thu 1.200.000đ" có ba kết quả, không phải hai:
   SUCCESS  → có bằng chứng (mã giao dịch)     → xác nhận ghế
   FAILED   → có bằng chứng (mã từ chối rõ ràng) → được phép thử cách khác (PSP-B, thẻ khác)
   UNKNOWN  → timeout, lỗi kết nối, 5xx         → KHÔNG được coi là FAILED
                                                   giữ nguyên trạng thái, hỏi lại PSP (cùng khoá)
                                                   giữ ghế cho tới khi biết

 Mỗi quyết định trong lúc sự cố, tự hỏi:
   Bất biến 1 (tiền khớp hàng)?   Bất biến 2 (một ghế một chủ)?   Bất biến 3 (không treo)?
   Không chắc giữ được 1 và 2 → chọn cách chậm hơn hoặc từ chối, không chọn cách nhanh hơn.
```

Sự cố "trừ tiền hai lần" của ShopNow là hệ quả trực tiếp của việc gộp `UNKNOWN` vào `FAILED`.

## 3. Cơ chế hoạt động

Mục này đi qua tám cơ chế. Mỗi cơ chế bảo vệ một hoặc nhiều bất biến ở mục 1.2.

### 3.1 Phân tích kiểu hỏng theo bất biến

Trước khi chọn pattern, liệt kê từng bước của luồng, từng kiểu hỏng, và bất biến bị đe doạ. Đây là dạng rút gọn của FMEA (failure mode and effects analysis):

| Bước | Kiểu hỏng | Bất biến bị đe doạ | Cách bảo vệ |
|---|---|---|---|
| Giữ ghế | Hai người giữ cùng ghế cùng lúc | 2 | Ràng buộc khoá chính, cập nhật có điều kiện |
| Giữ ghế | Giữ chỗ hết hạn khi đang thanh toán | 2 | Trạng thái `PAYMENT_PENDING` không bị dọn (mục 3.4) |
| Gọi PSP | Timeout, không rõ kết quả | 1 | `UNKNOWN`, hỏi lại cùng khoá idempotency (mục 3.3) |
| Gọi PSP | PSP chậm, retry dồn dập | 1, 3 | Ngân sách retry, circuit breaker, deadline (mục 3.2, 3.7) |
| Chuyển PSP | Chuyển khi chưa chắc PSP chính chưa thu | 1 | Chỉ chuyển khi `FAILED` hoặc chắc chắn chưa gửi (mục 3.5) |
| Webhook | Mất, tới muộn, tới trùng, giả mạo | 1, 3 | Xác thực chữ ký, idempotent, truy vấn chủ động (mục 3.3) |
| Xác nhận ghế | Thanh toán thành công sau khi ghế đã giải phóng | 1, 2 | Fencing token, hoàn tiền tự động (mục 3.4) |
| Xuất vé | Service chết sau khi ghi `SOLD` | 3 | Outbox, consumer idempotent |
| Toàn hệ thống | Lượng đọc lấn luồng thanh toán | 3 | Admission control theo ưu tiên, bulkhead (mục 3.6) |

Bảng này là đầu vào cho mọi quyết định thiết kế sau đó, và cũng là danh sách kịch bản cho game day (mục 7).

**Hệ quả thực tế:** phân tích theo bất biến cho biết chỗ nào được phép "fail fast" và chỗ nào bắt buộc "fail safe".

### 3.2 Ngân sách thời gian và deadline lan truyền

Khách bấm "Thanh toán" và chờ tối đa khoảng 15 giây trước khi bấm lại hoặc bỏ đi. Mọi bước phía sau phải nằm trong 15 giây đó. Nếu từng bước tự đặt timeout độc lập (gateway 30s, booking 20s, PSP client 25s), bước bên trong vẫn đang làm việc khi bên ngoài đã bỏ cuộc: công sức bị phí, và tệ hơn, khách bấm lại tạo ra một yêu cầu thứ hai trong khi yêu cầu thứ nhất vẫn đang thu tiền.

Các nguyên tắc:

1. **Deadline tuyệt đối, đặt một lần ở biên**: gateway tính `deadline = now + 15s` và truyền xuống (header, hoặc deadline có sẵn của gRPC).
2. **Mỗi tầng dùng phần còn lại**: timeout của lời gọi tiếp theo = `min(deadline - now - dự phòng, giới hạn riêng của lời gọi đó)`.
3. **Không bắt đầu việc không kịp làm xong**: nếu phần còn lại nhỏ hơn thời gian tối thiểu của bước tiếp theo, trả lỗi ngay (hoặc chuyển sang xử lý bất đồng bộ) thay vì gọi.
4. **Timeout bên trong luôn ngắn hơn bên ngoài**: nếu không, retry bên trong vô nghĩa.
5. **Với thanh toán, hết deadline của khách không có nghĩa là huỷ thanh toán**: khách nhận "đang xử lý, chúng tôi sẽ báo kết quả", còn hệ thống tiếp tục xác định kết quả bất đồng bộ (mục 3.3).

Với ghế, ngân sách còn có chiều dài hơn: **giữ chỗ phải dài hơn thời gian thanh toán xấu nhất**, hoặc phải được bảo vệ trong lúc thanh toán (mục 3.4). Một giữ chỗ 8 phút với bước OTP có thể mất 10 phút là một lỗi thiết kế ngân sách.

**Hệ quả thực tế:** viết ngân sách thời gian thành một bảng (mục 4.1), lan truyền deadline qua mọi tầng, và kiểm tra rằng timeout bên trong luôn nhỏ hơn bên ngoài.

### 3.3 Kết quả không rõ

Khi lời gọi PSP timeout, tiền có thể đã bị trừ, chưa bị trừ, hoặc đang được trừ. Cách xử lý đúng:

1. **Ghi lần thử trước khi gọi**: `payment_attempts` có trạng thái `SENDING` cùng khoá idempotency **trước** khi gửi request. Nếu service chết giữa chừng, lần thử vẫn còn để xử lý tiếp.
2. **Timeout, lỗi kết nối, 5xx → `UNKNOWN`**, không phải `FAILED`.
3. **Hỏi lại với cùng khoá**: gửi lại cùng request với cùng khoá idempotency (PSP trả kết quả của lần đầu nếu đã xử lý), hoặc gọi API truy vấn trạng thái theo mã tham chiếu của mình. Lặp với backoff tới khi có kết quả rõ.
4. **Webhook là một nguồn, không phải nguồn duy nhất**: webhook có thể mất (như sự cố của ShopNow), nên một worker quét các lần thử `UNKNOWN` và `SENDING` quá hạn và hỏi PSP chủ động.
5. **Đối soát cuối ngày** với file quyết toán của PSP bắt nốt những gì cả webhook và truy vấn bỏ sót.

Lưu ý thời hạn của khoá idempotency phía PSP: PSP thường chỉ giữ khoá trong một khoảng (Stripe cho biết khoá có thể bị xoá sau khi đủ 24 giờ). Gửi lại cùng khoá sau thời hạn đó có thể tạo một giao dịch mới. Hỏi lại bằng API truy vấn theo mã tham chiếu an toàn hơn gửi lại request thu tiền khi đã lâu.

Chi tiết máy trạng thái của một payment và đối soát nằm trong bài [Sổ cái thanh toán](system-design-payment-ledger), mục 5 và 6.

**Hệ quả thực tế:** mọi thao tác có tác dụng bên ngoài có ba kết quả, và `UNKNOWN` có quy trình riêng: giữ nguyên, hỏi lại, đối soát.

### 3.4 Giữ ghế khi đang thanh toán

Ghế là tài nguyên có vị trí: không thể "bán thêm một ghế tương tự". Giữ ghế dùng một máy trạng thái trên PostgreSQL, với `hold_id` mới cho mỗi lần giữ làm **fencing token**. Sơ đồ dưới đây theo hai khách: B đang thanh toán khi giữ chỗ hết hạn, A có thanh toán tới muộn sau khi ghế đã thuộc về người khác.

```flow
title: Giữ ghế với PAYMENT_PENDING và fencing token khi thanh toán tới muộn
actors: Khách, Booking service, seat_holds, Sweeper
Khách -> Booking service: khách B bắt đầu thanh toán ghế A2 (hold_id h2, còn 30 giây)
Booking service -> seat_holds: HELD -> PAYMENT_PENDING nếu hold_id = h2 và chưa hết hạn | Thành công: ghế được bảo vệ tới hết hạn thanh toán (15 phút).
Sweeper -> seat_holds: giải phóng mọi HELD đã hết hạn | A1 (của khách A, đã hết hạn) bị giải phóng; A2 không bị động tới vì đang PAYMENT_PENDING.
Booking service -> seat_holds: PSP báo B thành công: PAYMENT_PENDING -> SOLD nếu hold_id = h2 | 1 dòng: xuất vé cho B.
Khách -> Booking service: khách C giữ ghế A1 vừa được giải phóng (hold_id h3)
Booking service -> seat_holds: RELEASED -> HELD với hold_id h3 | hold_id mới vô hiệu hoá mọi xác nhận của lần giữ cũ.
Booking service -> seat_holds: PSP báo khách A thành công cho A1 (hold_id h1), tới muộn: -> SOLD nếu hold_id = h1 | 0 dòng: A1 đã thuộc khách C.
Booking service --> Khách: khách A được hoàn tiền tự động, đề nghị ghế khác cùng hạng
note: Đã chạy thử trên PostgreSQL 16: sweeper chỉ giải phóng A1; xác nhận A2 cập nhật 1 dòng; xác nhận muộn A1 với h1 cập nhật 0 dòng
```

Các quy tắc:

1. **Bắt đầu thanh toán chỉ khi giữ chỗ còn hiệu lực**: chuyển `HELD → PAYMENT_PENDING` có điều kiện `hold_id` khớp và `expires_at > now()`. Giữ chỗ đã hết hạn thì không cho thanh toán (khách phải giữ lại).
2. **Sweeper chỉ giải phóng `HELD` đã hết hạn**, không động tới `PAYMENT_PENDING`.
3. **`PAYMENT_PENDING` có hạn riêng dài hơn** (ví dụ 15 phút, dài hơn thời gian thanh toán xấu nhất gồm OTP). Hết hạn này mà kết quả vẫn `UNKNOWN`, ghế chuyển sang **xử lý riêng** (giữ tiếp tới khi đối soát xong, hoặc giải phóng kèm cờ "hoàn tiền nếu thanh toán thành công"), không giải phóng âm thầm.
4. **Mọi xác nhận đều mang `hold_id`**: thanh toán của lần giữ cũ không thể ghi đè chủ mới. Kết quả 0 dòng là tín hiệu rõ ràng để kích hoạt hoàn tiền.
5. **Hoàn tiền tự động có quy trình riêng**: thanh toán tới muộn cho ghế đã mất không phải lỗi hiếm, nó xảy ra mỗi đêm mở bán. Hoàn tiền phải tự động, idempotent, và khách được báo ngay.

**Hệ quả thực tế:** giữ ghế không chỉ là TTL; nó là máy trạng thái biết rằng "đang thanh toán" phải được bảo vệ, và mọi xác nhận đều kiểm tra fencing token.

### 3.5 Chuyển PSP an toàn

Có PSP dự phòng là tốt, nhưng chuyển sai thời điểm là nguyên nhân trực tiếp của trừ tiền hai lần. Quy tắc:

| Kết quả từ PSP-A | Được chuyển sang PSP-B? | Lý do |
|---|---|---|
| Không gửi được (circuit breaker của PSP-A đang mở, lỗi DNS/TLS trước khi gửi) | Có | Chắc chắn PSP-A chưa nhận request |
| Từ chối rõ ràng do lỗi hệ thống PSP-A (mã lỗi "dịch vụ không khả dụng" được tài liệu hoá là chưa xử lý) | Có | PSP-A khẳng định chưa thu |
| Thẻ bị từ chối (không đủ tiền, nghi gian lận) | **Không** | Chuyển PSP để "thử lại" thẻ bị từ chối có thể vi phạm quy định của tổ chức thẻ; báo khách |
| Timeout, lỗi kết nối sau khi gửi, 5xx không rõ | **Không** | `UNKNOWN`: PSP-A có thể đã thu |

Hai cơ chế đi kèm:

1. **Một lần thử đang hoạt động cho mỗi payment**: ràng buộc trong database đảm bảo không thể có hai lần thử `SENDING`/`UNKNOWN`/`SUCCEEDED` cùng lúc cho một payment. Lần thử với PSP-B chỉ được tạo khi lần thử với PSP-A đã ở trạng thái cuối `FAILED` hoặc `NOT_SENT`.
2. **Định tuyến theo sức khoẻ ở mức request mới**: khi circuit breaker của PSP-A mở, các payment **mới** đi thẳng sang PSP-B. Các payment đang `UNKNOWN` ở PSP-A vẫn ở lại PSP-A cho tới khi có kết quả.

Như vậy failover có hiệu quả với lưu lượng mới (đó là phần lớn lợi ích), trong khi phần đang dở được xử lý đúng.

**Hệ quả thực tế:** failover giữa các nhà cung cấp thanh toán được quyết định theo từng payment, dựa trên bằng chứng "chưa thu", không dựa trên "đã chờ quá lâu".

### 3.6 Giảm tải theo ưu tiên

Trong đêm mở bán, phần lớn request là đọc (bản đồ ghế, trạng thái hàng chờ), phần nhỏ là ghi có giá trị cao (xác nhận thanh toán, webhook). Nếu tất cả dùng chung tài nguyên, đọc lấn ghi. Phân hạng ưu tiên:

| Hạng | Ví dụ | Khi quá tải |
|---|---|---|
| P0: hoàn tất việc đang dở | Webhook PSP, xác nhận thanh toán, hoàn tiền | Không bao giờ bị từ chối trước các hạng khác |
| P1: bắt đầu giao dịch | Giữ ghế, bắt đầu thanh toán | Giới hạn theo năng lực; vượt thì vào hàng chờ |
| P2: đọc | Bản đồ ghế, chi tiết suất diễn | Brownout: bản tĩnh, cache dài hơn; rồi từ chối |
| P3: phụ | Gợi ý, lịch sử đơn, đánh giá | Tắt đầu tiên |

Các cơ chế thực hiện:

1. **Bulkhead theo hạng**: mỗi hạng có thread pool và connection pool riêng (hoặc giới hạn đồng thời riêng), để hạng thấp không lấy hết tài nguyên của hạng cao (bài [Bulkhead](system-design-bulkhead)).
2. **Admission control ở biên**: gateway gắn hạng cho request theo route; khi độ trễ hoặc số request đang xử lý vượt ngưỡng, từ chối hạng thấp trước với `503` và `Retry-After`.
3. **Brownout có kế hoạch**: danh sách tính năng có thể tắt bằng cờ, đã thử trước, theo thứ tự (P3 trước, rồi giảm P2).
4. **Waiting room** ở trước cùng: giới hạn số người được vào luồng mua mỗi phút (bài [Flash sale](system-design-flash-sale), mục 3.7).
5. **Webhook có đường riêng**: endpoint webhook không đi qua cùng gateway và cùng pool với lưu lượng người dùng; nhận webhook chỉ cần xác thực, ghi vào bảng/hàng đợi, trả 200 ngay; xử lý bất đồng bộ.

**Hệ quả thực tế:** khi phải bỏ bớt việc, bỏ việc mới và việc phụ trước; việc đang dở có tiền liên quan luôn được ưu tiên.

### 3.7 Retry trong hệ thống tài chính

Bốn quy tắc thay đổi so với retry thông thường (bài [Retry pattern](system-design-retry-pattern)):

1. **Chỉ một tầng thử lại** lời gọi PSP: payment client. App và booking service không tự thử lại lời gọi thanh toán; app dùng cùng khoá idempotency nếu khách bấm lại. Sự cố 27 request của ShopNow đến từ ba tầng cùng thử lại 3 lần.
2. **Cùng khoá idempotency cho mọi lần thử lại** của cùng một ý định thanh toán; khoá mới chỉ khi là ý định mới (khách đổi thẻ).
3. **Ngân sách retry**: tổng số retry trong một cửa sổ không vượt quá một tỉ lệ (ví dụ 10%) số request gốc. Khi PSP quá tải, retry dồn dập là thứ làm nó không hồi phục.
4. **Không hedging** với thao tác thu tiền. Hedging (gửi song song lần hai khi lần một chậm) hợp với đọc idempotent, không hợp với ghi có tác dụng bên ngoài, kể cả khi có khoá idempotency: hai request đồng thời cùng khoá phụ thuộc vào cách PSP xử lý tranh chấp (thường trả lỗi xung đột), và tăng tải cho PSP đang chậm.

**Hệ quả thực tế:** trong luồng tiền, retry là công cụ để **xác định kết quả**, không phải để "thử vận may thêm lần nữa".

### 3.8 Ổn định tĩnh và kiểm chứng

Hai nguyên tắc cuối cùng làm cho mọi cơ chế trên còn đúng vào đêm mở bán:

**Ổn định tĩnh** (static stability): trong lúc sự kiện, hệ thống không cần hành động mới của phần điều khiển để chạy đúng.

1. Cấp sẵn năng lực trước giờ mở bán (số instance, kích thước pool, partition), không dựa vào autoscale phản ứng trong vài phút đầu.
2. Cấu hình (giá, sơ đồ ghế, cờ tính năng) được nạp sẵn vào bộ nhớ; dịch vụ cấu hình chết không làm thanh toán dừng.
3. Không triển khai code trong khung giờ mở bán.

**Kiểm chứng liên tục**:

1. **Bộ kiểm tra bất biến** chạy mỗi phút: thanh toán thành công không có vé, vé không có thanh toán, `PAYMENT_PENDING` quá hạn, lần thử `UNKNOWN` quá lâu (mục 4.7).
2. **Game day trước sự kiện**: tiêm lỗi theo bảng ở mục 3.1 (PSP chậm 10 giây, PSP trả 503, webhook mất, database failover) trên môi trường giống production, đo xem bất biến có giữ không.
3. **Đối soát sau sự kiện** với file của PSP trước khi đóng sổ.

**Hệ quả thực tế:** pattern đúng trên giấy chỉ có giá trị khi được kiểm chứng dưới lỗi thật và được giám sát bằng bất biến, không chỉ bằng tỉ lệ lỗi HTTP.

## 4. Sử dụng trong thực tế

Mục này là lời giải cho ShopNow Ticket sau sự cố. Code dùng Java 21, Spring Boot 3.x, Resilience4j 2.x và PostgreSQL; các câu chuyển trạng thái của `seat_holds` đã chạy thử trên PostgreSQL 16.

### 4.1 Yêu cầu và ngân sách

| Thông số | Giá trị |
|---|---|
| Suất diễn | 20.000 ghế |
| Người vào trong 10 phút đầu | khoảng 300.000 |
| Waiting room cho vào luồng mua | 3.000 người/phút |
| Thanh toán đồng thời tối đa ước tính | khoảng 1.500 |
| Deadline của khách khi bấm thanh toán | 15 giây |
| Giữ ghế (`HELD`) | 8 phút |
| Bảo vệ khi thanh toán (`PAYMENT_PENDING`) | 15 phút (OTP ngân hàng xấu nhất khoảng 10 phút) |
| Mục tiêu trạng thái cuối | 30 phút cho 99,9% đơn; còn lại xử lý tay trong 24 giờ |

Ngân sách thời gian của một lần bấm "Thanh toán":

```text
 Deadline 15s (đặt ở gateway)
 ├─ Gateway + xác thực                                   ≤ 0,3s
 ├─ Booking: HELD → PAYMENT_PENDING, tạo payment         ≤ 0,5s
 ├─ Payment: ghi payment_attempts SENDING                ≤ 0,2s
 ├─ Gọi PSP (timeout = min(còn lại − 1s, 10s))           ≤ 10s
 │    timeout / 5xx → UNKNOWN, trả khách "đang xử lý"     (không retry trong deadline của khách)
 └─ Dự phòng trả kết quả                                 1s
 Sau deadline: worker hỏi lại PSP (cùng mã tham chiếu) mỗi 5s, 10s, 20s, ... tối đa 15 phút
```

### 4.2 Lan truyền deadline

Bối cảnh: sửa sự cố timeout lồng nhau. Gateway đặt header `X-Deadline` (epoch millis); mọi service đọc nó vào một `Deadline` gắn với request.

```java
public record Deadline(Instant at) {
    public static final String HEADER = "X-Deadline";

    public Duration remaining() { return Duration.between(Instant.now(), at); }

    /** Timeout cho lời gọi tiếp theo: phần còn lại trừ dự phòng, không vượt giới hạn riêng. */
    public Duration budgetFor(Duration cap, Duration reserve) {
        Duration left = remaining().minus(reserve);
        if (left.compareTo(Duration.ofMillis(200)) < 0)                 // không kịp làm: dừng sớm
            throw new DeadlineExceededException("remaining=" + remaining().toMillis() + "ms");
        return left.compareTo(cap) < 0 ? left : cap;
    }
}

@Component
class DeadlineFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String h = req.getHeader(Deadline.HEADER);
        Instant at = h != null ? Instant.ofEpochMilli(Long.parseLong(h)) : Instant.now().plusSeconds(15);
        ScopedDeadline.run(new Deadline(at), () -> chain.doFilter(req, res));   // ThreadLocal hoặc ScopedValue
    }
}
```

Payment client đặt timeout cho lời gọi PSP từ deadline, và chuyển tiếp deadline cho service phía sau (nếu là service nội bộ):

```java
Duration timeout = ScopedDeadline.current().budgetFor(Duration.ofSeconds(10), Duration.ofSeconds(1));
PspResult result = pspA.charge(request, timeout);      // HttpClient: request.timeout(timeout)
```

`DeadlineExceededException` được ánh xạ thành `UNKNOWN` nếu lần thử đã được gửi, và thành lỗi "thử lại sau" (không có tác dụng) nếu chưa gửi.

### 4.3 Bảng giữ ghế và các chuyển trạng thái

Bối cảnh: sửa sự cố bán một ghế cho hai người.

```sql
CREATE TABLE seat_holds (
    show_id          bigint NOT NULL,
    seat             text   NOT NULL,
    hold_id          uuid   NOT NULL,                  -- fencing token, mới cho mỗi lần giữ
    customer_id      bigint NOT NULL,
    status           text   NOT NULL CHECK (status IN ('HELD', 'PAYMENT_PENDING', 'SOLD', 'RELEASED')),
    expires_at       timestamptz NOT NULL,             -- hạn của HELD
    payment_deadline timestamptz,                      -- hạn của PAYMENT_PENDING
    PRIMARY KEY (show_id, seat)                        -- một ghế một dòng: bất biến 2 ở mức schema
);
```

Các chuyển trạng thái, mỗi câu là một `UPDATE` có điều kiện; số dòng cập nhật là kết quả:

```sql
-- Bắt đầu thanh toán: chỉ khi đúng chủ và giữ chỗ còn hiệu lực
UPDATE seat_holds SET status = 'PAYMENT_PENDING', payment_deadline = now() + interval '15 minutes'
 WHERE show_id = :show AND seat = :seat AND hold_id = :hold AND status = 'HELD' AND expires_at > now();

-- Sweeper: chỉ giải phóng HELD đã hết hạn
UPDATE seat_holds SET status = 'RELEASED' WHERE status = 'HELD' AND expires_at < now();

-- Thanh toán thành công: chỉ khi fencing token còn hiệu lực
UPDATE seat_holds SET status = 'SOLD'
 WHERE show_id = :show AND seat = :seat AND hold_id = :hold AND status IN ('HELD', 'PAYMENT_PENDING');

-- Giữ ghế mới trên ghế đã giải phóng: hold_id mới vô hiệu hoá mọi xác nhận của lần giữ cũ
UPDATE seat_holds SET hold_id = :newHold, customer_id = :customer, status = 'HELD',
       expires_at = now() + interval '8 minutes', payment_deadline = NULL
 WHERE show_id = :show AND seat = :seat AND status = 'RELEASED';
```

Kết quả chạy thử: bắt đầu thanh toán A2 cập nhật 1 dòng, bắt đầu thanh toán A1 (đã hết hạn) cập nhật 0 dòng; sweeper chỉ giải phóng A1, A2 vẫn `PAYMENT_PENDING`; xác nhận A2 cập nhật 1 dòng; sau khi khách khác giữ lại A1, xác nhận muộn của `hold_id` cũ cập nhật 0 dòng.

`PAYMENT_PENDING` quá `payment_deadline` không bị sweeper động tới; một worker riêng xử lý (mục 4.5).

### 4.4 Lần thử thanh toán và chuyển PSP

Bối cảnh: sửa sự cố trừ tiền hai lần. Mỗi payment có nhiều lần thử (`payment_attempts`); ràng buộc chỉ cho một lần thử "chưa thất bại" tại một thời điểm.

```sql
CREATE TABLE payment_attempts (
    id               uuid PRIMARY KEY,
    payment_id       uuid NOT NULL,
    psp              text NOT NULL CHECK (psp IN ('PSP_A', 'PSP_B')),
    idempotency_key  text NOT NULL UNIQUE,              -- gửi cho PSP, dùng lại khi hỏi lại
    status           text NOT NULL CHECK (status IN ('SENDING', 'UNKNOWN', 'SUCCEEDED', 'FAILED', 'NOT_SENT')),
    psp_reference    text,
    failure_code     text,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now()
);
-- Tối đa một lần thử còn có thể thu tiền cho mỗi payment
CREATE UNIQUE INDEX one_live_attempt ON payment_attempts (payment_id)
    WHERE status IN ('SENDING', 'UNKNOWN', 'SUCCEEDED');
```

Logic chọn PSP và phân loại kết quả:

```java
sealed interface PspOutcome permits Succeeded, Declined, NotProcessed, Unknown {}
record Succeeded(String reference) implements PspOutcome {}
record Declined(String code) implements PspOutcome {}           // thẻ bị từ chối: báo khách, không chuyển PSP
record NotProcessed(String reason) implements PspOutcome {}     // chắc chắn PSP chưa xử lý: được chuyển PSP
record Unknown(String reason) implements PspOutcome {}          // timeout, 5xx: giữ nguyên, hỏi lại

public PaymentView pay(Payment p) {
    String psp = router.choose(p);                              // PSP_B nếu circuit breaker của PSP_A đang mở
    Attempt a = attempts.insertSending(p.id(), psp);            // ghi TRƯỚC khi gọi; unique index chặn lần thử song song
    PspOutcome out = callWithBreaker(psp, a);
    switch (out) {
        case Succeeded s    -> { attempts.markSucceeded(a, s.reference()); booking.confirm(p); }
        case Declined d     -> { attempts.markFailed(a, d.code()); booking.paymentDeclined(p); }
        case Unknown u      -> attempts.markUnknown(a, u.reason());       // worker hỏi lại sau
        case NotProcessed n -> {
            attempts.markNotSent(a, n.reason());
            String other = router.fallbackFor(psp);
            if (other != null && ScopedDeadline.current().remaining().toSeconds() > 3)
                return pay(p.withPreferred(other));             // lần thử mới, khoá idempotency mới, PSP khác
        }
    }
    return view(p);
}

private PspOutcome callWithBreaker(String psp, Attempt a) {
    CircuitBreaker cb = breakers.circuitBreaker(psp);
    if (!cb.tryAcquirePermission()) return new NotProcessed("breaker-open");   // chưa gửi gì
    long start = System.nanoTime();
    try {
        PspOutcome out = clients.get(psp).charge(a.idempotencyKey(), a.amount(), budget());
        cb.onResult(System.nanoTime() - start, TimeUnit.NANOSECONDS, out);
        return out;
    } catch (ConnectException e) {                              // lỗi trước khi request rời máy
        cb.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
        return new NotProcessed("connect-failed");
    } catch (IOException | DeadlineExceededException e) {       // đã gửi, không rõ kết quả
        cb.onError(System.nanoTime() - start, TimeUnit.NANOSECONDS, e);
        return new Unknown(e.getClass().getSimpleName());
    }
}
```

Các điểm then chốt:

- **`ConnectException`** (không mở được kết nối) là `NotProcessed`: request chưa rời máy. Mọi lỗi sau khi đã gửi là `Unknown`.
- **Unique index một phần** `one_live_attempt` đảm bảo ở mức database: muốn tạo lần thử với PSP-B, lần thử với PSP-A phải đã là `FAILED` hoặc `NOT_SENT`. Một lỗi logic trong code cũng không thể tạo hai lần thu song song.
- **Mỗi PSP một circuit breaker và một bulkhead**: PSP-A chậm không chiếm hết luồng gọi PSP-B.

Sơ đồ dưới đây theo hai payment trong lúc PSP-A suy giảm: payment P1 gặp timeout khi breaker còn đóng, payment P2 tới sau khi breaker đã mở.

```flow
title: PSP-A suy giảm: payment không rõ kết quả ở lại PSP-A, payment mới chuyển sang PSP-B
actors: Payment service, payment_attempts, PSP-A, PSP-B
Payment service -> payment_attempts: P1: insert lần thử PSP-A, SENDING, khoá k1 | Ghi trước khi gọi.
Payment service -> PSP-A: charge(k1, 1.200.000đ)
PSP-A -x Payment service: hết 10 giây, không có phản hồi | Đã gửi: tiền có thể đã bị trừ.
Payment service -> payment_attempts: P1: UNKNOWN | Không chuyển PSP-B; khách thấy "đang xử lý".
Payment service -> payment_attempts: P1: thử tạo lần thử PSP-B | Unique index one_live_attempt từ chối: PSP-A còn UNKNOWN.
Payment service -> Payment service: breaker psp-a: OPEN | Đủ lời gọi chậm và lỗi trong cửa sổ 30 giây.
Payment service -> payment_attempts: P2: lần thử PSP-A NOT_SENT (breaker-open) | Chưa gửi gì: được phép thử cách khác.
Payment service -> PSP-B: P2: charge(k2) với lần thử mới
PSP-B --> Payment service: P2: SUCCEEDED | Lưu lượng mới đi PSP-B trong lúc PSP-A suy giảm.
Payment service -> PSP-A: worker hỏi trạng thái k1 sau 20 giây
PSP-A --> Payment service: P1: SUCCEEDED (đã thu ở giây thứ 12) | Xác nhận ghế cho P1; không ai bị trừ tiền hai lần.
note: Đã chạy thử trên PostgreSQL 16: index một phần từ chối lần thử PSP-B khi PSP-A còn UNKNOWN, chấp nhận sau khi PSP-A là NOT_SENT
```

### 4.5 Worker xác định kết quả và thanh toán tới muộn

Bối cảnh: sửa sự cố "thanh toán thành công nhưng không có vé" và xử lý thanh toán tới muộn.

```java
@Scheduled(fixedDelay = 5_000)
void resolveUnknown() {
    for (Attempt a : attempts.findStale(List.of("SENDING", "UNKNOWN"), Duration.ofSeconds(20), 200)) {
        PspStatus st = clients.get(a.psp()).lookup(a.idempotencyKey());   // API truy vấn theo mã tham chiếu
        switch (st.state()) {                                              // record PspStatus(State state, String reference, String code)
            case SUCCEEDED  -> onSucceeded(a, st.reference());
            case FAILED     -> attempts.markFailed(a, st.code());
            case NOT_FOUND  -> { if (a.age().toMinutes() > 30) attempts.markNotSent(a, "not-found-at-psp"); }
            case PENDING    -> attempts.touch(a);                          // hỏi lại sau, backoff theo tuổi
        }
    }
}

@Transactional
void onSucceeded(Attempt a, String ref) {
    attempts.markSucceeded(a, ref);                                         // idempotent: where status <> 'SUCCEEDED'
    Payment p = payments.get(a.paymentId());
    int sold = seatHolds.markSold(p.showId(), p.seats(), p.holdId());     // UPDATE có điều kiện hold_id
    if (sold == p.seats().size()) {
        outbox.add("TicketsToIssue", p.id());                              // xuất vé qua outbox
    } else {
        outbox.add("RefundRequested", p.id(), "seat-lost-after-late-payment"); // 0 dòng: ghế đã mất
        seatHolds.releaseSold(p.showId(), p.seats(), p.holdId());          // nhả các ghế vừa SOLD (nếu có) của lần giữ này
    }
}
```

`NOT_FOUND` chỉ được coi là "chưa gửi" sau một khoảng đủ dài, vì một số PSP cần thời gian mới thấy giao dịch qua API truy vấn. Webhook đi qua cùng hàm `onSucceeded`, nên webhook và worker tới trước hay sau đều cho cùng kết quả.

`PAYMENT_PENDING` quá `payment_deadline` mà lần thử vẫn `UNKNOWN`: worker giữ ghế thêm (đánh dấu cần chú ý) thay vì giải phóng, và cảnh báo cho đội vận hành. Ghế quan trọng hơn tốc độ bán lại.

### 4.6 Admission control theo ưu tiên

Bối cảnh: sửa sự cố bản đồ ghế làm chết thanh toán. Mỗi hạng một bulkhead với giới hạn đồng thời riêng; webhook đi trên một cổng riêng của ứng dụng.

```yaml
resilience4j:
  bulkhead:
    instances:
      p0-complete:   { maxConcurrentCalls: 200, maxWaitDuration: 2s }    # webhook, xác nhận, hoàn tiền
      p1-start:      { maxConcurrentCalls: 300, maxWaitDuration: 100ms } # giữ ghế, bắt đầu thanh toán
      p2-read:       { maxConcurrentCalls: 400, maxWaitDuration: 0 }     # bản đồ ghế: từ chối ngay khi đầy
  circuitbreaker:
    instances:
      psp-a: { slidingWindowType: TIME_BASED, slidingWindowSize: 30, minimumNumberOfCalls: 50,
               failureRateThreshold: 30, slowCallDurationThreshold: 4s, slowCallRateThreshold: 50,
               waitDurationInOpenState: 20s, permittedNumberOfCallsInHalfOpenState: 20,
               recordExceptions: [java.io.IOException, vn.shopnow.pay.DeadlineExceededException] }
      psp-b: { slidingWindowType: TIME_BASED, slidingWindowSize: 30, minimumNumberOfCalls: 50,
               failureRateThreshold: 30, slowCallDurationThreshold: 4s, slowCallRateThreshold: 50,
               waitDurationInOpenState: 20s }
```

Bulkhead được áp dụng theo route ở một filter: khi `p2-read` đầy, request nhận `503` với `Retry-After: 5` ngay lập tức (không xếp hàng giữ thread), còn bản đồ ghế phía client chuyển sang bản tĩnh từ CDN (brownout). Connection pool của database cũng được chia: pool cho P0/P1 tách khỏi pool cho đọc (đọc đi replica khi có thể).

Mặc định của Resilience4j (cửa sổ 100 lời gọi, ngưỡng 50%, chờ 60 giây ở OPEN) quá chậm cho đêm mở bán: với 1.500 thanh toán đồng thời, ShopNow muốn breaker mở trong vài chục giây khi PSP-A chậm, và đóng lại sớm để không đẩy toàn bộ lưu lượng sang PSP-B lâu hơn cần thiết. `slowCallDurationThreshold` 4 giây coi lời gọi chậm là dấu hiệu sự cố trước khi chúng thành timeout.

### 4.7 Bộ kiểm tra bất biến

Bối cảnh: phát hiện vi phạm trong vài phút thay vì từ khiếu nại của khách. Các truy vấn chạy mỗi phút, kết quả khác 0 là cảnh báo.

```sql
-- Bất biến 1a: thanh toán thành công nhưng ghế không SOLD và chưa yêu cầu hoàn tiền
SELECT count(*) FROM payment_attempts a JOIN payments p ON p.id = a.payment_id
WHERE a.status = 'SUCCEEDED' AND a.updated_at < now() - interval '5 minutes'
  AND NOT EXISTS (SELECT 1 FROM seat_holds s WHERE s.hold_id = p.hold_id AND s.status = 'SOLD')
  AND NOT EXISTS (SELECT 1 FROM refunds r WHERE r.payment_id = p.id);

-- Bất biến 1b: một payment có nhiều hơn một lần thử thành công (không được xảy ra; index đã chặn)
SELECT payment_id FROM payment_attempts WHERE status = 'SUCCEEDED' GROUP BY payment_id HAVING count(*) > 1;

-- Bất biến 3: lần thử không rõ kết quả quá 15 phút
SELECT count(*) FROM payment_attempts
WHERE status IN ('SENDING', 'UNKNOWN') AND created_at < now() - interval '15 minutes';

-- Bất biến 2 được bảo đảm bởi khoá chính (show_id, seat); kiểm tra thêm vé đã xuất:
SELECT show_id, seat FROM tickets WHERE status = 'VALID' GROUP BY show_id, seat HAVING count(*) > 1;
```

Truy vấn 1b và truy vấn vé là "lưới an toàn của lưới an toàn": chúng kiểm tra những điều mà schema đã chặn, để phát hiện ngay nếu ai đó thay đổi schema hoặc có đường ghi khác (script sửa dữ liệu, import).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều là cách dùng đúng một pattern ở sai chỗ.

### 5.1 Coi timeout là thất bại rồi chuyển PSP

- **Triệu chứng:** khách bị trừ tiền ở cả hai PSP; đối soát cuối ngày có giao dịch không khớp đơn.
- **Nguyên nhân:** `UNKNOWN` bị gộp vào `FAILED`; failover dựa trên "chờ quá lâu" (mục 3.3, 3.5).
- **Cách phát hiện:** truy vấn payment có hơn một lần thử thành công; khiếu nại "bị trừ hai lần".
- **Cách sửa:** ba kết quả; chỉ chuyển PSP khi `NotProcessed` hoặc `FAILED` do hệ thống; unique index một lần thử còn hiệu lực.

### 5.2 Giữ chỗ hết hạn khi đang thanh toán

- **Triệu chứng:** hai khách có vé cùng ghế, hoặc khách thanh toán thành công nhưng mất ghế mà không được hoàn tiền.
- **Nguyên nhân:** giữ chỗ chỉ có TTL, không biết thanh toán đang chạy; xác nhận không kiểm tra fencing token (mục 3.4).
- **Cách phát hiện:** truy vấn vé trùng ghế; thanh toán `SUCCEEDED` không có ghế `SOLD` tương ứng.
- **Cách sửa:** trạng thái `PAYMENT_PENDING`; `hold_id` trong mọi xác nhận; hoàn tiền tự động khi 0 dòng.

### 5.3 Retry ở mọi tầng

- **Triệu chứng:** khi PSP chậm, số request tới PSP tăng gấp nhiều lần lưu lượng người dùng; PSP không hồi phục.
- **Nguyên nhân:** app, service, client đều thử lại (mục 3.7).
- **Cách phát hiện:** tỉ lệ request tới PSP trên số lần bấm thanh toán vượt xa 1.
- **Cách sửa:** một tầng thử lại; ngân sách retry; circuit breaker; cùng khoá idempotency.

### 5.4 Webhook dùng chung đường với người dùng

- **Triệu chứng:** đúng lúc đông nhất, webhook bị trả 503; thanh toán thành công không thành vé.
- **Nguyên nhân:** webhook đi qua cùng gateway, cùng pool, bị giảm tải như request đọc (mục 3.6).
- **Cách phát hiện:** tỉ lệ lỗi của endpoint webhook; số lần thử lại webhook từ phía PSP.
- **Cách sửa:** đường riêng, ưu tiên P0, nhận xong ghi và trả 200 ngay; worker truy vấn chủ động không phụ thuộc webhook.

### 5.5 Fallback "coi như thành công"

- **Triệu chứng:** vé được xuất cho đơn không thu được tiền; thất thoát phát hiện khi đối soát.
- **Nguyên nhân:** fallback của luồng thanh toán được viết như fallback của trang sản phẩm: khi PSP lỗi, "cho qua để không mất khách" (mục 1.4).
- **Cách phát hiện:** vé hợp lệ không có thanh toán thành công tương ứng.
- **Cách sửa:** không có fallback thành công cho tiền; fallback là `UNKNOWN` có quy trình, hoặc từ chối có thông báo rõ.

:::pitfall Timeout bên trong dài hơn bên ngoài
Gateway timeout 10 giây, booking service gọi PSP với timeout 30 giây. Khách thấy lỗi ở giây thứ 10 và bấm lại; lần gọi đầu vẫn chạy và thu tiền ở giây thứ 25; lần bấm thứ hai tạo payment mới nếu không dùng lại khoá idempotency. Lan truyền deadline và kiểm tra trong review rằng mọi timeout bên trong nhỏ hơn bên ngoài.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn chính.

**Khi PSP chính có sự cố:**

| Cách | Bất biến 1 | Tính sẵn sàng | Độ phức tạp |
|---|---|---|---|
| Chỉ một PSP, chờ hồi phục | An toàn | Thấp khi PSP sự cố | Thấp |
| Failover theo timeout | **Vi phạm** (trừ hai lần) | Cao | Trung bình |
| Failover chỉ cho request mới khi breaker mở, `UNKNOWN` ở lại | An toàn | Cao cho lưu lượng mới | Cao |
| Gửi song song hai PSP | **Vi phạm** | Cao nhất | Không chấp nhận được |

**Hết hạn giữ ghế:**

| Cách | Bất biến 2 | Bán lại ghế nhanh | Ghi chú |
|---|---|---|---|
| TTL cố định, không biết thanh toán | **Vi phạm** khi thanh toán chậm | Nhanh | Sự cố của ShopNow |
| TTL rất dài cho mọi giữ chỗ | An toàn | Chậm (ghế bị giữ bởi người bỏ đi) | Mất doanh thu |
| `HELD` ngắn + `PAYMENT_PENDING` dài + fencing token | An toàn | Nhanh cho người bỏ đi | Cần worker và hoàn tiền tự động |

**Khi quá tải:**

| Cách | Bảo vệ việc đang dở | Trải nghiệm |
|---|---|---|
| Không giới hạn | Không | Tất cả cùng chậm rồi lỗi |
| Giới hạn chung | Không phân biệt | Webhook bị từ chối như đọc |
| Theo hạng ưu tiên + brownout + waiting room | Có | Người mới chờ, người đang trả tiền được ưu tiên |

**Cây quyết định nhanh:**

```text
Một bước trong luồng tiền/ghế gặp lỗi?
├─ Chưa gửi gì ra ngoài (breaker mở, không kết nối được) → an toàn để thử cách khác (PSP khác)
├─ Đã gửi, không rõ kết quả (timeout, 5xx)               → UNKNOWN: giữ nguyên, giữ ghế, hỏi lại cùng khoá
│                                                          không retry trong deadline khách, không failover
├─ Bị từ chối rõ ràng (thẻ)                              → báo khách, không chuyển PSP
└─ Thành công                                            → xác nhận ghế với hold_id
     ├─ 1 dòng → xuất vé qua outbox
     └─ 0 dòng → hoàn tiền tự động, đề nghị ghế khác
Quá tải? → bỏ P3, brownout P2, xếp hàng P1, không bao giờ từ chối P0 trước
Mọi lúc → bộ kiểm tra bất biến mỗi phút, đối soát với PSP mỗi ngày
```

## 7. Vận hành production

Mục này nêu metric, cảnh báo, runbook, game day và case study đêm mở bán.

**Metric theo bất biến, không chỉ theo HTTP:**

| Metric | Bất biến | Cảnh báo |
|---|---|---|
| Kết quả bộ kiểm tra bất biến (mục 4.7) | 1, 2, 3 | Bất kỳ giá trị khác 0 (page) |
| Số lần thử `UNKNOWN` và tuổi lớn nhất | 1, 3 | Tuổi > 10 phút; số lượng tăng nhanh |
| Tỉ lệ request tới PSP trên số lần bấm thanh toán | 1 | > 1,2 (retry khuếch đại) |
| Trạng thái circuit breaker từng PSP, tỉ lệ lưu lượng mỗi PSP | 1 | Breaker mở; PSP-B nhận > 50% |
| Số ghế `PAYMENT_PENDING` quá hạn | 2, 3 | > 0 |
| Số hoàn tiền do mất ghế sau thanh toán muộn | 1 | Tăng bất thường (dấu hiệu `HELD` quá ngắn) |
| Tỉ lệ từ chối theo hạng ưu tiên | 3 | P0 bị từ chối bất kỳ lần nào |
| Độ trễ xử lý webhook (nhận → áp dụng) | 3 | p99 > 30 giây |

**Runbook "PSP-A suy giảm":**

1. Xác nhận breaker `psp-a` mở và lưu lượng mới chuyển sang PSP-B; kiểm tra PSP-B có đủ hạn mức (PSP thường giới hạn tốc độ theo merchant).
2. Theo dõi số `UNKNOWN` ở PSP-A; worker xác định kết quả đang chạy; **không** chuyển chúng sang PSP-B.
3. Nếu PSP-B cũng suy giảm: bật brownout P2, giảm tốc độ waiting room cho vào luồng mua; thông báo trên trang.
4. Sau khi PSP-A hồi phục: kiểm tra mọi `UNKNOWN` đã có kết quả; chạy bộ kiểm tra bất biến; đối soát sớm với báo cáo của PSP-A cho khung giờ sự cố.

**Game day trước mỗi đợt mở bán lớn**: chạy các kịch bản của mục 3.1 trên môi trường staging với lưu lượng mô phỏng: PSP-A chậm 8 giây với 30% request; PSP-A trả lời sau khi client đã timeout; webhook bị bỏ 100%; database primary failover giữa đợt; cấu hình dịch vụ chết. Tiêu chí đạt: bộ kiểm tra bất biến bằng 0 trong và sau kịch bản, mọi đơn về trạng thái cuối trong 30 phút.

### 7.1 Case study: đêm mở bán concert

**Bối cảnh.** 20:00 mở bán 20.000 ghế. Cấu hình trước sự cố: timeout PSP 5 giây, retry 3 lần ở app, booking service và payment client; failover sang PSP-B khi PSP-A timeout; giữ ghế TTL 8 phút; webhook đi qua gateway chung; một connection pool chung.

**Diễn biến.**

| Thời điểm | Sự việc |
|---|---|
| 20:00 | 280.000 người vào; bản đồ ghế chiếm 85% request |
| 20:04 | PSP-A p99 tăng từ 1,2 giây lên 6 giây (chính PSP-A cũng đang chịu tải từ nhiều merchant) |
| 20:05 | Timeout 5 giây kích hoạt failover sang PSP-B; retry ba tầng làm lưu lượng tới PSP-A tăng khoảng 9 lần |
| 20:07 | PSP-A p99 lên 14 giây; nhiều giao dịch hoàn tất ở PSP-A sau khi đã chuyển sang PSP-B |
| 20:09 | Connection pool cạn do request bản đồ ghế và request thanh toán chờ PSP; webhook nhận 503 |
| 20:12 | Sweeper giải phóng ghế của các khách đang ở bước OTP; ghế được giữ lại bởi người khác |
| 20:25 | Đội trực tắt failover và giảm retry bằng cấu hình; bật bản đồ ghế tĩnh |
| 20:40 | Hệ thống ổn định; bắt đầu điều tra |

**Thiệt hại.** 1.140 khách bị trừ tiền hai lần; 212 ghế có hai vé; 860 thanh toán thành công không có vé (webhook mất, đơn hết hạn); 3 ngày xử lý tay, hoàn tiền và xin lỗi.

**Nguyên nhân gốc**, theo bất biến:

1. Bất biến 1: `UNKNOWN` bị coi là `FAILED` và kích hoạt failover; không có ràng buộc một lần thử còn hiệu lực.
2. Bất biến 2: giữ chỗ không biết thanh toán đang chạy; xác nhận không kiểm tra fencing token.
3. Bất biến 3: webhook là nguồn duy nhất cho kết quả, và đi chung đường với lưu lượng đọc.
4. Khuếch đại: retry ba tầng, không có ngân sách retry, không có bulkhead theo hạng.

**Thay đổi sau sự cố**, mỗi thay đổi ứng với một mục của bài: ba kết quả và failover theo bằng chứng (mục 3.5, 4.4); `PAYMENT_PENDING` và `hold_id` (mục 3.4, 4.3); worker xác định kết quả và webhook đường riêng (mục 4.5, 3.6); một tầng retry, ngân sách retry, deadline lan truyền (mục 3.7, 4.2); bulkhead theo hạng và brownout (mục 4.6); bộ kiểm tra bất biến (mục 4.7); game day bắt buộc trước đợt mở bán trên 5.000 ghế.

**Kết quả ở đợt mở bán tiếp theo** (sự kiện 25.000 ghế, PSP-A lại suy giảm trong 6 phút): breaker mở sau khoảng 40 giây, lưu lượng mới sang PSP-B; 410 lần thử `UNKNOWN` ở PSP-A đều được xác định trong 12 phút (377 thành công, 33 thất bại); 0 trừ tiền hai lần; 0 ghế trùng; 18 thanh toán tới muộn cho ghế đã mất được hoàn tiền tự động trong 5 phút.

## 8. Góc phỏng vấn

Câu hỏi về thiết kế thanh toán hoặc đặt vé ở mức senior thường đi tới "chuyện gì xảy ra khi PSP timeout". Người phỏng vấn muốn thấy bạn phân biệt "giữ hệ thống chạy" với "giữ tiền đúng".

:::interview "Gọi cổng thanh toán bị timeout. Hệ thống của bạn làm gì? Có chuyển sang cổng dự phòng không?"
**Cấu trúc câu trả lời:**

1. Timeout là kết quả không rõ, không phải thất bại: tiền có thể đã bị trừ.
2. Lần thử đã được ghi trước khi gọi, cùng khoá idempotency; đánh dấu `UNKNOWN`; trả khách "đang xử lý".
3. Xác định kết quả: webhook, worker hỏi lại PSP theo mã tham chiếu với backoff, đối soát cuối ngày.
4. Không chuyển PSP cho payment đó. Chỉ chuyển khi chắc chắn chưa gửi (breaker mở, không kết nối được) hoặc PSP từ chối rõ ràng do lỗi hệ thống; lưu lượng mới chuyển sang PSP dự phòng khi breaker của PSP chính mở.
5. Ràng buộc database: tối đa một lần thử còn hiệu lực mỗi payment.
6. Tài nguyên liên quan (ghế, hàng) được giữ trong trạng thái "đang thanh toán" cho tới khi có kết quả.

**Điểm cộng:** deadline lan truyền và timeout lồng nhau; một tầng retry và ngân sách retry; không hedging; webhook đường riêng; bộ kiểm tra bất biến.

**Câu trả lời bị trừ điểm:** "retry 3 lần rồi chuyển sang cổng khác".
:::

:::interview "Thiết kế giữ ghế cho bán vé concert. Khách thanh toán thành công sau khi giữ chỗ đã hết hạn thì sao?"
**Trả lời:** giữ ghế là máy trạng thái trên database với khoá chính (suất, ghế) và `hold_id` mới cho mỗi lần giữ. `HELD` có hạn ngắn (vài phút) để người bỏ đi không giữ ghế lâu; khi khách bắt đầu thanh toán, chuyển có điều kiện sang `PAYMENT_PENDING` với hạn dài hơn thời gian thanh toán xấu nhất, và sweeper chỉ giải phóng `HELD`. Xác nhận thanh toán là `UPDATE` có điều kiện `hold_id`; nếu 0 dòng (giữ chỗ đã hết trước khi bắt đầu thanh toán, ghế đã thuộc người khác), kích hoạt hoàn tiền tự động và đề nghị ghế khác. `PAYMENT_PENDING` quá hạn mà kết quả chưa rõ thì giữ ghế thêm và cảnh báo, không giải phóng âm thầm.

**Câu trả lời bị trừ điểm:** "TTL trên Redis, hết hạn thì xoá".
:::

## Key takeaways

- Bảo vệ bất biến nghiệp vụ trước tính sẵn sàng: tiền khớp hàng, một ghế một chủ, mọi đơn về trạng thái cuối trong thời gian giới hạn.
- Lời gọi PSP có ba kết quả; timeout là `UNKNOWN`: giữ nguyên, hỏi lại cùng khoá, đối soát, không coi là thất bại.
- Chỉ chuyển PSP khi có bằng chứng chưa thu; ràng buộc database cho tối đa một lần thử còn hiệu lực mỗi payment.
- Giữ ghế cần trạng thái `PAYMENT_PENDING` và fencing token; thanh toán tới muộn cho ghế đã mất thì hoàn tiền tự động.
- Deadline lan truyền, một tầng retry có ngân sách, không hedging; giảm tải theo hạng, webhook và việc đang dở luôn ưu tiên.
- Giám sát bằng bộ kiểm tra bất biến và kiểm chứng bằng game day trước mỗi đợt mở bán lớn.
