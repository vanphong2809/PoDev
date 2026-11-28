---
id: art-system-design-idempotency
slug: system-design-idempotency
title: "Idempotency: thử lại an toàn với idempotency key và consumer chịu trùng lặp"
summary: "Vì sao thử lại có thể trừ tiền hai lần, thiết kế idempotency key cho API (lưu kết quả, xử lý hai request đồng thời, thời hạn khoá) và consumer xử lý đúng một lần khi message bị giao lại."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 27
tags: [idempotency, idempotency-key, retry, exactly-once, deduplication, payment]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-03, q-system-design-15]
relatedArticles: [system-design-communication, system-design-message-queues, system-design-resilience, system-design-saga-outbox, system-design-api-design, system-design-webhooks, system-design-notification-system, system-design-payment-ledger, system-design-background-jobs, system-design-retry-pattern]
---

Mạng không đáng tin, nên mọi hệ thống phân tán đều phải thử lại. Nhưng thử lại một lời gọi "thu 1.250.000 đồng" mà không biết lần trước đã thành công hay chưa là cách nhanh nhất để thu tiền khách hai lần. Idempotency là kỹ thuật biến "làm lại" thành "an toàn": cùng một yêu cầu gửi một hay mười lần, kết quả nghiệp vụ chỉ xảy ra một lần. Bài này đi từ khái niệm tới cài đặt đúng, kể cả trường hợp khó nhất: hai lần gửi tới cùng một lúc.

## 1. Tổng quan: idempotency là gì và tại sao cần

Mục này trả lời: vì sao thử lại gây trùng lặp, idempotency nghĩa là gì chính xác, và nó áp dụng ở đâu.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow** trong một tháng, cùng một gốc:

- App mobile gửi "Thanh toán" khi mạng 4G chập chờn. Request tới server, server thu tiền thành công, nhưng phản hồi bị mất trên đường về. App báo "lỗi kết nối", khách bấm lại: thu tiền lần hai.
- Order service gọi payment service, timeout sau 2 giây (bài [Giao tiếp giữa các service](system-design-communication)), thư viện tự thử lại. Lần đầu thật ra đã thành công, chỉ chậm.
- Email service nhận sự kiện `OrderPlaced`, gửi email xong thì bị tắt khi đang deploy, trước khi kịp báo cho broker. Sự kiện được giao lại, khách nhận hai email xác nhận; tệ hơn, service điểm thưởng gặp đúng tình huống đó và cộng điểm hai lần.

Trong cả ba trường hợp, **người gửi không thể biết** lần trước đã thành công hay chưa. Lỗi kết nối và timeout chỉ nói "không nhận được câu trả lời", không nói "việc chưa xảy ra".

### 1.2 Idempotency là gì

Một thao tác là **idempotent** khi thực hiện nó nhiều lần cho **cùng kết quả** như thực hiện một lần. Gán giá trị là idempotent: "đặt giá sản phẩm 101 thành 450.000" chạy năm lần vẫn ra giá 450.000. Cộng dồn thì không: "tăng giá thêm 50.000" chạy năm lần là tăng 250.000. Tạo mới cũng không: "tạo đơn hàng" chạy hai lần là hai đơn.

**Idempotency key** là kỹ thuật biến thao tác vốn không idempotent (thu tiền, tạo đơn) thành idempotent: client gắn cho mỗi **ý định** của người dùng một mã duy nhất; server ghi nhớ mã đã xử lý cùng kết quả, và khi gặp lại mã đó thì trả **lại kết quả cũ** thay vì làm lại.

Hình dung gửi tiền ở quầy ngân hàng bằng phiếu có số seri in sẵn. Bạn đưa phiếu số 7731, giao dịch viên nhập xong thì máy in hỏng, bạn không nhận được biên lai. Bạn đưa lại đúng tờ phiếu đó; giao dịch viên tra số 7731, thấy đã ghi nhận, in lại biên lai cũ, không ghi có thêm lần nữa. Số seri là idempotency key; nếu mỗi lần bạn viết một tờ phiếu mới không có số, ngân hàng không thể phân biệt "gửi lại" với "gửi thêm".

```text
 Client                         Server                          Bảng idempotency_keys
  | POST /payments                |                                key      | trạng thái | kết quả
  | Idempotency-Key: 7f3a...  --> | chưa có 7f3a: thu tiền     -->  7f3a...  | COMPLETED  | {paymentId: P-881}
  |  (phản hồi bị mất)            |
  | POST /payments  (gửi lại)     |
  | Idempotency-Key: 7f3a...  --> | đã có 7f3a: trả kết quả cũ
  | <-- 201 {paymentId: P-881}    |  (không thu tiền lần hai)
```

### 1.3 Dùng để làm gì

- **API có tác dụng phụ** được gọi qua mạng không ổn định: thanh toán, tạo đơn, chuyển tiền, gửi tin nhắn.
- **Thử lại tự động** ở client, load balancer, thư viện resilience mà không sợ làm hai lần.
- **Consumer của hàng đợi**: broker giao "ít nhất một lần", consumer phải xử lý trùng lặp thành "đúng một lần" về mặt nghiệp vụ.
- **Job chạy lại** sau khi bị gián đoạn: chạy lại từ đầu mà không tạo dữ liệu trùng.

### 1.4 Vì sao cần (và khi nào không cần thêm cơ chế)

| Thao tác | Tự nhiên idempotent? | Cần cơ chế riêng? |
|---|---|---|
| `GET` đọc dữ liệu | Có (không đổi trạng thái) | Không |
| `PUT /addresses/9` thay toàn bộ địa chỉ | Có | Không, nếu thật sự ghi đè toàn bộ |
| `DELETE /cart/items/5` | Có (xoá rồi xoá lại vẫn là đã xoá) | Không; lần hai trả 404 hoặc 204 tuỳ quy ước |
| `UPDATE ... SET status = 'PAID'` | Có | Không |
| `UPDATE ... SET points = points + 100` | **Không** | Có |
| `POST /payments` thu tiền | **Không** | Có: idempotency key |
| Gửi email | **Không** (gửi lại là hai email) | Có: ghi nhận đã gửi |

**Khi nào không cần thêm cơ chế:** thao tác vốn đã idempotent, hoặc có thể **viết lại** cho idempotent: thay "cộng 100 điểm" bằng "ghi nhận điểm thưởng cho đơn 5001" với ràng buộc unique trên mã đơn, thì chạy lại vô hại mà không cần bảng khoá riêng (mục 3.5). Đây thường là cách đơn giản nhất.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Giao tiếp giữa các service](system-design-communication) (timeout, vì sao timeout không có nghĩa là thất bại); hiểu ràng buộc `UNIQUE` (bài [Mô hình quan hệ và SQL](database-relational-basics)).

- **Mục 2**: thuật ngữ.
- **Mục 3**: luồng xử lý idempotency key; hai request cùng khoá tới đồng thời; vòng đời và phạm vi của khoá; truyền khoá xuống hệ thống phía sau; consumer chịu trùng lặp.
- **Mục 4**: bảng khoá trong PostgreSQL, cài đặt cho API thanh toán của ShopNow, consumer xử lý đúng một lần, test hai request đồng thời.
- **Mục 5–6**: các bẫy; so sánh các cách.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn cài được idempotency key đúng cả khi có request đồng thời và khi server chết giữa chừng, và viết được consumer không cộng điểm hai lần.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Idempotent** | Làm nhiều lần cho cùng kết quả như làm một lần | Đặt trạng thái đơn thành `PAID` |
| **Idempotency key** | Mã duy nhất cho một ý định của người dùng, gửi kèm request | Header `Idempotency-Key: 7f3a9c...` |
| **Retry** | Gửi lại request sau lỗi hoặc timeout | Thư viện HTTP thử lại 2 lần |
| **At-least-once delivery** | Broker đảm bảo message tới ít nhất một lần, có thể nhiều lần | Kafka, RabbitMQ với ack thủ công |
| **Deduplication** | Nhận ra và bỏ qua bản trùng | Bảng `processed_messages` |
| **Natural key** | Khoá nghiệp vụ vốn đã duy nhất | Mã đơn hàng cho bản ghi điểm thưởng |
| **Request fingerprint** | Mã băm nội dung request, để phát hiện dùng lại khoá cho nội dung khác | SHA-256 của body |
| **Exactly-once processing** | Hiệu ứng nghiệp vụ xảy ra đúng một lần dù message tới nhiều lần | Cộng điểm đúng một lần cho mỗi đơn |

**Mô hình tư duy:** mạng chỉ cho bạn hai lựa chọn: gửi **tối đa một lần** (có thể mất) hoặc gửi **ít nhất một lần** (có thể trùng). Không có "đúng một lần" ở tầng truyền tải. "Đúng một lần" chỉ đạt được ở tầng **nghiệp vụ**, bằng cách gửi ít nhất một lần **cộng với** bên nhận nhận ra bản trùng.

## 3. Cơ chế hoạt động

Mục này đi qua luồng chuẩn của idempotency key, trường hợp đồng thời, vòng đời của khoá, việc truyền khoá xuống dưới, và consumer chịu trùng lặp.

### 3.1 Luồng chuẩn: lần đầu xử lý, lần sau trả kết quả cũ

Sơ đồ dưới đây chạy lại sự cố đầu tiên ở mục 1.1 với idempotency key:

```flow
title: Phản hồi bị mất, client gửi lại cùng khoá, server trả kết quả cũ
actors: App, PaymentAPI, Bảng khoá, Cổng thanh toán
App -> PaymentAPI: POST /payments, Idempotency-Key: 7f3a | Khoá sinh một lần khi khách bấm "Thanh toán", giữ nguyên qua mọi lần gửi lại.
PaymentAPI -> Bảng khoá: INSERT 7f3a trạng thái IN_PROGRESS | Ghi nhận "đang xử lý" trước khi làm bất cứ điều gì.
PaymentAPI -> Cổng thanh toán: charge 1.250.000 (kèm khoá) | Thu tiền thật.
Cổng thanh toán --> PaymentAPI: thành công, mã P-881
PaymentAPI -> Bảng khoá: UPDATE 7f3a COMPLETED, lưu phản hồi | Lưu nguyên mã HTTP và body sẽ trả.
PaymentAPI -x App: phản hồi 201 bị mất trên mạng | Server đã xong, nhưng app không biết.
App -> PaymentAPI: gửi lại, cùng Idempotency-Key: 7f3a | App thử lại sau vài giây.
PaymentAPI -> Bảng khoá: tra 7f3a: COMPLETED
PaymentAPI --> App: 201 P-881 (phản hồi đã lưu) | Không gọi cổng thanh toán lần hai.
```

Các bước chi tiết phía server:

1. **Đọc khoá** từ header. Thiếu khoá với endpoint bắt buộc có khoá: trả 400. Cách này buộc mọi client gửi khoá, thay vì để idempotency là tuỳ chọn.
2. **Tính fingerprint** của request (băm body, đường dẫn) để phát hiện cùng khoá nhưng nội dung khác (mục 3.3).
3. **Ghi khoá với trạng thái `IN_PROGRESS`** trong một bước nguyên tử nhờ ràng buộc unique. Đây là "giữ chỗ" cho lần xử lý này.
4. **Thực hiện thao tác** (thu tiền).
5. **Ghi kết quả**: chuyển khoá sang `COMPLETED` và lưu **chính xác phản hồi** sẽ trả (mã HTTP, body). Lần gửi lại phải nhận phản hồi giống hệt, không phải một phản hồi "tương tự".
6. **Trả phản hồi.**

Khi gặp lại khoá:

- `COMPLETED` và fingerprint khớp: trả phản hồi đã lưu.
- `COMPLETED` nhưng fingerprint khác: trả **422** (client dùng lại khoá cho một yêu cầu khác, là lỗi của client).
- `IN_PROGRESS`: lần đầu chưa xong (mục 3.2).

Hệ quả thực tế: khoá phải được sinh **ở client, một lần cho mỗi ý định**, và giữ nguyên qua mọi lần gửi lại. Server tự sinh khoá thì vô nghĩa (mỗi request một khoá mới); client sinh khoá mới cho mỗi lần thử lại cũng vô nghĩa. Với app mobile, khoá được tạo khi khách bấm "Thanh toán" và lưu lại cho tới khi nhận được kết quả cuối cùng.

### 3.2 Hai request cùng khoá tới đồng thời

Khách bấm "Thanh toán" hai lần liên tiếp rất nhanh; hai request mang cùng khoá tới hai instance khác nhau gần như cùng lúc. Cách "đọc xem khoá có chưa, chưa có thì xử lý" sai ở đây: cả hai cùng đọc thấy "chưa có", cả hai cùng thu tiền. Bước giữ chỗ ở mục 3.1 phải là **một thao tác ghi nguyên tử** để chỉ một bên thắng:

```flow
title: Hai request cùng khoá: ràng buộc unique chỉ cho một bên xử lý
actors: Request A, Request B, PostgreSQL, Cổng thanh toán
Request A -> PostgreSQL: INSERT key 7f3a IN_PROGRESS | Bảng có PRIMARY KEY trên cột key.
Request B -> PostgreSQL: INSERT key 7f3a IN_PROGRESS | Cùng lúc, trên instance khác.
PostgreSQL --> Request A: 1 dòng | A giành được khoá.
note Request B: chờ A commit rồi nhận lỗi trùng khoá 23505 | Database xử lý chèn đồng thời cùng khoá unique.
Request A -> Cổng thanh toán: charge | Chỉ A thu tiền.
Request B -> PostgreSQL: đọc khoá 7f3a: IN_PROGRESS | B biết đang có lần xử lý khác.
Request B --> Request B: trả 409 "đang xử lý, thử lại sau" | Hoặc chờ ngắn rồi đọc lại.
Request A -> PostgreSQL: UPDATE 7f3a COMPLETED + phản hồi
note: Lần gửi lại tiếp theo của B nhận phản hồi đã lưu của A
```

Cơ chế database phía dưới: khi hai transaction cùng chèn một giá trị vào cột unique, transaction đến sau **chờ** transaction đến trước kết thúc; nếu bên trước commit, bên sau nhận lỗi `unique_violation` (bài [Mô hình quan hệ và SQL](database-relational-basics)). Không cần khoá ứng dụng nào khác.

Lựa chọn cho bên thua khi thấy `IN_PROGRESS`:

| Cách | Hành vi | Hợp khi |
|---|---|---|
| Trả 409 ngay | Client tự thử lại sau | API công khai, client có logic thử lại |
| Chờ ngắn rồi đọc lại | Chờ tới vài giây cho bên thắng xong, rồi trả kết quả | Thao tác thường xong nhanh |

**Trường hợp server chết giữa chừng.** Bên thắng ghi `IN_PROGRESS`, thu tiền xong, rồi chết trước khi ghi `COMPLETED`. Khoá kẹt ở `IN_PROGRESS` mãi, mọi lần gửi lại đều nhận 409. Cần một **thời hạn giữ chỗ** (`locked_until`): quá hạn thì lần gửi lại tiếp theo được phép tiếp quản. Nhưng tiếp quản là nguy hiểm, vì lần đầu **có thể đã thu tiền**. Bên tiếp quản không được thu lại mù quáng; nó phải hỏi hệ thống phía sau "khoá 7f3a đã thu chưa" (mục 3.4), hoặc chuyển giao dịch sang trạng thái cần đối soát.

Hệ quả thực tế: phần khó của idempotency không nằm ở lần gửi lại sau khi đã xong (dễ), mà ở hai trường hợp này: đồng thời (giải bằng ràng buộc unique) và chết giữa chừng (giải bằng thời hạn kèm truy vấn trạng thái ở phía sau).

### 3.3 Phạm vi, thời hạn và nội dung của khoá

Ba quyết định thiết kế cho bảng khoá:

1. **Phạm vi**: khoá duy nhất theo **khách hàng** (hoặc theo API key của đối tác), không duy nhất toàn cục. Nếu toàn cục, khách A vô tình (hoặc cố ý) dùng khoá của khách B sẽ nhận được phản hồi thanh toán của B. Khoá chính của bảng là `(customer_id, key)`.
2. **Thời hạn**: khoá chỉ cần sống trong khoảng client có thể gửi lại. Stripe, một trong những API phổ biến nhất có cơ chế này qua header `Idempotency-Key`, giữ khoá ít nhất 24 giờ. Quá hạn thì xoá để bảng không lớn mãi; lần gửi lại sau thời hạn được coi là yêu cầu mới, nên client không được thử lại sau quá lâu.
3. **Lưu gì**: mã HTTP và body phản hồi, fingerprint của request, trạng thái, thời điểm tạo, thời hạn giữ chỗ. Phản hồi **lỗi** có lưu không? Lỗi do dữ liệu (400, 422, thẻ bị từ chối) nên lưu: gửi lại cùng dữ liệu cũng sẽ lỗi như vậy. Lỗi **tạm thời** phía server (500, 503, timeout tới phía sau) **không** nên lưu thành kết quả cuối, để lần gửi lại có cơ hội thành công; xoá khoá hoặc đưa về trạng thái cho phép thử lại.

Về chuẩn: IETF có bản thảo đặc tả header `Idempotency-Key` cho HTTP, mô tả đúng các hành vi trên (409 khi đang xử lý, 422 khi dùng lại khoá cho nội dung khác).

### 3.4 Truyền khoá xuống hệ thống phía sau

Idempotency chỉ đúng khi **toàn bộ** chuỗi tác dụng phụ đều chống trùng. Payment API của ShopNow chống trùng ở cổng vào, nhưng lời gọi tới cổng thanh toán bên ngoài cũng có thể timeout và được thử lại. Vì vậy:

1. **Gửi khoá xuống dưới**: payment API gửi kèm một khoá (dẫn xuất từ khoá gốc, ví dụ `shopnow:7f3a`) tới cổng thanh toán, nếu cổng hỗ trợ. Cổng nhận cùng khoá hai lần thì chỉ thu một lần.
2. **Hỏi trạng thái khi không chắc**: khi lời gọi timeout hoặc khi tiếp quản một khoá kẹt (mục 3.2), hỏi cổng thanh toán "giao dịch với mã tham chiếu này đã có chưa" trước khi quyết định thu.
3. **Tác dụng phụ ngoài database** (gửi email, gọi API không hỗ trợ khoá): không thể đưa vào cùng transaction với bảng khoá. Đưa chúng ra sau, qua outbox và consumer chịu trùng (mục 3.5, bài [Saga và outbox](system-design-saga-outbox)).

Một quy tắc giúp đơn giản hoá: **tách việc ghi vào database của chính mình khỏi lời gọi ra ngoài**. Ghi khoá và kết quả cuối vào database của ShopNow trong các transaction ngắn; lời gọi ra cổng thanh toán nằm giữa hai transaction đó, không nằm trong transaction nào (giữ transaction mở trong lúc gọi mạng làm giữ connection và khoá dòng, bài [@Transactional](spring-transactional)).

### 3.5 Consumer chịu trùng lặp

Broker giao message theo kiểu **ít nhất một lần**: consumer xử lý xong nhưng chết trước khi ack thì message được giao lại (bài [Message queue](system-design-message-queues)). Consumer cộng điểm thưởng phải nhận ra bản trùng:

```flow
title: Consumer ghi nhận message đã xử lý trong cùng transaction với tác dụng
actors: Broker, LoyaltyConsumer, PostgreSQL
Broker -> LoyaltyConsumer: OrderPlaced(id=msg-91, order=5001)
LoyaltyConsumer -> PostgreSQL: BEGIN; INSERT processed(msg-91) | Bảng có khoá chính trên message id.
LoyaltyConsumer -> PostgreSQL: cộng 125 điểm cho khách 42; COMMIT | Ghi nhận và tác dụng nằm trong cùng một transaction.
note LoyaltyConsumer: bị tắt trước khi kịp ack | Broker không biết message đã xử lý xong.
Broker -> LoyaltyConsumer: giao lại OrderPlaced(msg-91)
LoyaltyConsumer -> PostgreSQL: INSERT processed(msg-91) ... ON CONFLICT DO NOTHING
PostgreSQL --> LoyaltyConsumer: 0 dòng | Đã xử lý trước đó.
LoyaltyConsumer -> Broker: ack, không cộng điểm lần hai | Hiệu ứng nghiệp vụ đúng một lần.
```

Điều kiện để cách này đúng: bản ghi "đã xử lý" và tác dụng nghiệp vụ nằm trong **cùng một transaction** của cùng một database. Ghi nhận trước rồi xử lý trong transaction khác thì chết ở giữa làm mất việc; xử lý trước rồi ghi nhận sau thì chết ở giữa làm trùng.

Hai cách nhận diện bản trùng:

1. **Theo id của message** (bảng `processed_messages`): áp dụng được cho mọi loại message, nhưng cần producer gắn id ổn định cho mỗi message (gửi lại cùng sự kiện phải cùng id).
2. **Theo khoá nghiệp vụ tự nhiên**: điểm thưởng ghi vào bảng `loyalty_entries` với ràng buộc unique trên `order_id`. Không cần bảng riêng, và đúng cả khi **cùng một sự kiện** được producer gửi hai lần với hai id khác nhau. Khi có khoá nghiệp vụ, đây là cách tốt hơn.

Với tác dụng phụ không nằm trong database (gửi email), không có transaction chung: ghi "đã gửi email cho đơn 5001" **sau** khi gửi, chấp nhận khả năng nhỏ gửi hai lần khi chết đúng giữa hai bước; hoặc dùng nhà cung cấp email hỗ trợ khoá idempotency.

## 4. Sử dụng trong thực tế

Phần này cài idempotency cho API thanh toán và consumer điểm thưởng của ShopNow, kèm test cho trường hợp đồng thời.

### 4.1 Bảng khoá trong PostgreSQL

```sql
CREATE TABLE idempotency_keys (
    customer_id     bigint      NOT NULL,
    idem_key        text        NOT NULL,
    request_hash    text        NOT NULL,                 -- SHA-256 của method + path + body
    status          text        NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED')),
    response_code   int,
    response_body   jsonb,
    locked_until    timestamptz NOT NULL,                 -- hết hạn giữ chỗ khi xử lý bị gián đoạn
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (customer_id, idem_key)                   -- phạm vi theo khách (mục 3.3)
);
CREATE INDEX idempotency_keys_created_idx ON idempotency_keys (created_at);   -- cho job dọn khoá cũ
```

Các quyết định:

1. **Khoá chính gồm `customer_id`**: khoá không dùng chung giữa các khách.
2. **`request_hash`** phát hiện dùng lại khoá cho nội dung khác (trả 422).
3. **`response_body` kiểu `jsonb`**: lưu đúng phản hồi đã trả. Không lưu dữ liệu nhạy cảm (số thẻ) trong body phản hồi ngay từ đầu.
4. **Bảng nằm trong cùng database với dữ liệu nghiệp vụ** của service, để ghi khoá và ghi kết quả có thể chung transaction khi cần.

### 4.2 Cài đặt cho API thanh toán

Luồng chia thành ba bước: giữ chỗ (transaction ngắn), gọi cổng thanh toán (không có transaction), ghi kết quả (transaction ngắn).

```java
@Service
public class IdempotentPaymentService {
    private static final Duration LOCK = Duration.ofSeconds(30);

    private final IdempotencyStore store;          // truy cập bảng idempotency_keys bằng JdbcClient
    private final PaymentGateway gateway;

    public StoredResponse pay(long customerId, String key, PaymentRequest req) {
        String hash = Hashing.sha256(req);
        Claim claim = store.claim(customerId, key, hash, LOCK);         // bước 1: INSERT ... IN_PROGRESS

        switch (claim) {
            case Claim.Completed c when !c.hash().equals(hash) -> throw new IdempotencyKeyReusedException(key); // 422
            case Claim.Completed c -> { return c.response(); }                                                     // trả lại kết quả cũ
            case Claim.InProgress p -> throw new RequestInProgressException(key);                                  // 409
            case Claim.Acquired a -> { /* tiếp tục bên dưới */ }
        }

        try {
            PaymentResult result = gateway.charge(req, "shopnow:" + customerId + ":" + key);   // bước 2: truyền khoá xuống
            StoredResponse response = StoredResponse.created(result);
            store.complete(customerId, key, response);                                          // bước 3: COMPLETED
            return response;
        } catch (CardDeclinedException e) {
            StoredResponse response = StoredResponse.unprocessable(e.reason());
            store.complete(customerId, key, response);          // lỗi do dữ liệu: lưu, gửi lại cũng nhận lỗi này
            return response;
        } catch (GatewayUnavailableException e) {
            store.release(customerId, key);                     // lỗi tạm thời: xoá giữ chỗ để lần sau thử lại
            throw e;                                            // 503
        }
    }
}
```

Hàm `claim` dùng một câu SQL nguyên tử: chèn nếu chưa có, hoặc **tiếp quản** nếu khoá đang `IN_PROGRESS` nhưng đã quá hạn giữ chỗ:

```sql
INSERT INTO idempotency_keys (customer_id, idem_key, request_hash, status, locked_until)
VALUES (:customerId, :key, :hash, 'IN_PROGRESS', now() + :lock)
ON CONFLICT (customer_id, idem_key) DO UPDATE
    SET locked_until = now() + :lock
    WHERE idempotency_keys.status = 'IN_PROGRESS'
      AND idempotency_keys.locked_until < now()           -- chỉ tiếp quản khi lần trước đã quá hạn
RETURNING status, (xmax = 0) AS inserted;
```

Các điểm quyết định:

1. **Không có transaction bao quanh lời gọi cổng thanh toán**: giữ connection database trong lúc chờ mạng là nguồn cạn pool (bài [Connection pooling](database-connections-and-pooling)).
2. **Câu `ON CONFLICT ... DO UPDATE ... WHERE`** trả về một dòng khi chèn mới hoặc khi tiếp quản được; trả về **không dòng nào** khi khoá đang được giữ hoặc đã `COMPLETED`, khi đó `claim` đọc lại dòng để biết trạng thái. `xmax = 0` là cách phổ biến (đặc thù PostgreSQL) để phân biệt dòng vừa chèn với dòng vừa cập nhật.
3. **Tiếp quản sau 30 giây không thu tiền mù quáng**: `gateway.charge` gửi cùng khoá dẫn xuất, nên nếu lần đầu đã thu, cổng thanh toán trả lại giao dịch cũ thay vì thu thêm (mục 3.4). Với cổng không hỗ trợ khoá, phải hỏi trạng thái theo mã tham chiếu trước khi thu.
4. **Ba loại kết quả được xử lý khác nhau**: thành công và lỗi do dữ liệu được lưu; lỗi tạm thời không lưu.

Controller đọc header, bắt buộc có khoá, và trả đúng phản hồi đã lưu:

```java
@PostMapping("/api/payments")
ResponseEntity<JsonNode> pay(@RequestHeader("Idempotency-Key") @Size(min = 16, max = 64) String key,
                             @AuthenticationPrincipal ShopNowUser user,
                             @Valid @RequestBody PaymentRequest req) {
    StoredResponse r = payments.pay(user.customerId(), key, req);
    return ResponseEntity.status(r.code()).body(r.body());
}
```

### 4.3 Consumer điểm thưởng xử lý đúng một lần

Theo mục 3.5, dùng khoá nghiệp vụ tự nhiên: mỗi đơn hàng chỉ được cộng điểm một lần.

```sql
CREATE TABLE loyalty_entries (
    order_id     text        PRIMARY KEY,                  -- khoá tự nhiên: một đơn, một lần cộng
    customer_id  bigint      NOT NULL,
    points       int         NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now()
);
```

```java
@Component
class LoyaltyConsumer {
    private final JdbcClient jdbc;

    @KafkaListener(topics = "order-placed", groupId = "loyalty-service")
    @Transactional
    void on(OrderPlaced e) {
        int inserted = jdbc.sql("""
                INSERT INTO loyalty_entries (order_id, customer_id, points)
                VALUES (:orderId, :customerId, :points)
                ON CONFLICT (order_id) DO NOTHING
                """)
                .param("orderId", e.orderId())
                .param("customerId", e.customerId())
                .param("points", (int) (e.totalVnd() / 10_000))
                .update();
        if (inserted == 1) {
            jdbc.sql("UPDATE loyalty_balances SET points = points + :p WHERE customer_id = :c")
                .param("p", (int) (e.totalVnd() / 10_000)).param("c", e.customerId()).update();
        }
        // inserted == 0: đơn này đã được cộng điểm, bỏ qua; listener trả về bình thường để message được ack
    }
}
```

Các điểm quyết định:

1. **Bản ghi `loyalty_entries` và cập nhật số dư trong cùng transaction**: hoặc cả hai, hoặc không.
2. **Bản trùng không phải lỗi**: listener kết thúc bình thường để offset được ghi nhận; ném exception sẽ làm message bị giao lại mãi.
3. **Số dư là tổng có thể tính lại** từ `loyalty_entries`; khi nghi ngờ lệch, chạy đối soát `SUM(points)` theo khách.

### 4.4 Test hai request cùng khoá

Trường hợp đồng thời (mục 3.2) không bao giờ lộ ra trong test tuần tự. Test tích hợp với PostgreSQL thật, hai thread gửi cùng khoá cùng lúc, cổng thanh toán giả đếm số lần thu:

```java
@Test
void sameKeyConcurrentlyChargesExactlyOnce() throws Exception {
    CountingGateway gateway = new CountingGateway(Duration.ofMillis(300));   // chậm để hai request chồng lên nhau
    IdempotentPaymentService service = new IdempotentPaymentService(store, gateway);
    CountDownLatch start = new CountDownLatch(1);

    Callable<Object> attempt = () -> {
        start.await();
        try { return service.pay(42L, "key-0001-abcdef", samplePayment()); }
        catch (RequestInProgressException e) { return e; }
    };
    ExecutorService pool = Executors.newFixedThreadPool(2);
    List<Future<Object>> results = List.of(pool.submit(attempt), pool.submit(attempt));
    start.countDown();

    long ok = results.stream().map(this::get).filter(StoredResponse.class::isInstance).count();
    long inProgress = results.stream().map(this::get).filter(RequestInProgressException.class::isInstance).count();

    assertThat(gateway.charges()).isEqualTo(1);              // đúng một lần thu tiền
    assertThat(ok).isEqualTo(1);
    assertThat(inProgress).isEqualTo(1);
    assertThat(service.pay(42L, "key-0001-abcdef", samplePayment()))  // gửi lại sau khi xong: kết quả cũ
            .isEqualTo(results.stream().map(this::get).filter(StoredResponse.class::isInstance).findFirst().orElseThrow());
}
```

Lặp test vài trăm lần trong CI ban đêm để tăng khả năng gặp các thứ tự xen kẽ hiếm. Thêm các test: cùng khoá khác body trả 422; lỗi tạm thời của cổng không lưu kết quả và lần gửi lại thu tiền được; khoá kẹt quá 30 giây được tiếp quản và cổng nhận đúng khoá dẫn xuất cũ.

### 4.5 Dọn khoá cũ và theo dõi

Bảng khoá lớn dần theo số giao dịch. Một job xoá theo lô các khoá quá 48 giờ (dài hơn thời hạn cam kết 24 giờ để có dư):

```sql
DELETE FROM idempotency_keys
WHERE ctid IN (
    SELECT ctid FROM idempotency_keys
    WHERE created_at < now() - interval '48 hours'
    LIMIT 10000
);
```

Chạy lặp lại tới khi không còn dòng nào, mỗi lô một transaction ngắn (bài [Migration không downtime](database-zero-downtime-migration), mục backfill theo lô). Với lượng giao dịch rất lớn, partition bảng theo ngày và xoá cả partition (bài [Partitioning và sharding](database-partitioning-sharding)).

Ba metric cần theo dõi: số lần **trả lại kết quả cũ** (tăng đột biến nghĩa là client đang thử lại nhiều, dấu hiệu mạng hoặc timeout có vấn đề), số lần **409 đang xử lý**, và số khoá **bị tiếp quản** sau khi quá hạn (mỗi lần là một lần server chết giữa chừng, cần xem lại cùng nhật ký đối soát với cổng thanh toán).

## 5. Bẫy thường gặp và sự cố

### 5.1 Kiểm tra rồi mới ghi

- **Triệu chứng:** thỉnh thoảng vẫn thu tiền hai lần dù đã có bảng khoá.
- **Nguyên nhân:** code `SELECT` xem khoá có chưa, chưa có thì xử lý rồi mới `INSERT`; hai request đồng thời cùng thấy "chưa có".
- **Cách phát hiện:** test đồng thời như mục 4.4.
- **Cách sửa:** giữ chỗ bằng một câu `INSERT` có ràng buộc unique, trước khi làm bất cứ việc gì.

### 5.2 Client sinh khoá mới cho mỗi lần thử lại

- **Triệu chứng:** có cơ chế idempotency nhưng vẫn trùng.
- **Nguyên nhân:** thư viện HTTP của app tạo khoá trong interceptor cho **mỗi request**, kể cả request thử lại.
- **Cách sửa:** khoá sinh ở tầng nghiệp vụ, gắn với ý định (lần bấm "Thanh toán"), lưu lại tới khi có kết quả cuối.

### 5.3 Lưu lỗi tạm thời như kết quả cuối

- **Triệu chứng:** cổng thanh toán chập chờn 1 phút; khách thử lại sau đó vẫn nhận lỗi 503 suốt 24 giờ.
- **Nguyên nhân:** server lưu phản hồi 503 vào bảng khoá, mọi lần gửi lại đều nhận bản lưu.
- **Cách sửa:** chỉ lưu kết quả cuối cùng (thành công, lỗi do dữ liệu); lỗi tạm thời thì giải phóng khoá (mục 3.3).

### 5.4 Ghi nhận và tác dụng ở hai transaction khác nhau

- **Triệu chứng:** điểm thưởng thỉnh thoảng thiếu hoặc thừa sau mỗi lần deploy.
- **Nguyên nhân:** consumer ghi `processed_messages` và cộng điểm trong hai transaction; chết ở giữa làm mất hoặc trùng.
- **Cách sửa:** cùng một transaction, hoặc dùng khoá nghiệp vụ tự nhiên (mục 4.3).

:::pitfall Khoá idempotency toàn cục
Bảng khoá với khoá chính chỉ là `idem_key`: một khách đoán hoặc dùng lại khoá của khách khác sẽ nhận phản hồi thanh toán (kèm mã giao dịch, số tiền) của người đó. Khoá luôn có phạm vi theo khách hàng hoặc theo API key.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Thiết kế thao tác vốn idempotent (`SET`, ghi theo khoá tự nhiên) | Đơn giản nhất, không cần bảng riêng | Không áp dụng được cho mọi thao tác | Luôn thử trước |
| Idempotency key ở API | Áp dụng cho mọi thao tác tạo mới; trả đúng phản hồi cũ | Bảng khoá, xử lý đồng thời, thời hạn | API có tác dụng phụ, client thử lại |
| Bảng `processed_messages` | Chung cho mọi loại message | Cần id message ổn định; bảng lớn dần | Consumer không có khoá nghiệp vụ |
| Khoá nghiệp vụ tự nhiên ở consumer | Đúng cả khi producer gửi trùng với id khác | Cần có khoá như vậy | Điểm thưởng, ghi sổ theo đơn |
| Không làm gì, dựa vào "exactly-once" của broker | Không tốn công | Chỉ đúng trong phạm vi của broker, không bao tác dụng ra ngoài | Gần như không bao giờ đủ |

## 7. Góc phỏng vấn

:::interview "Thiết kế idempotency cho API thanh toán để không trừ tiền hai lần khi client retry."
Client sinh khoá một lần cho mỗi lần bấm, gửi trong header, giữ nguyên khi thử lại. Server giữ chỗ bằng `INSERT` có ràng buộc unique trên `(customer_id, key)` với trạng thái `IN_PROGRESS`, gọi cổng thanh toán ngoài transaction kèm khoá dẫn xuất, ghi `COMPLETED` cùng phản hồi; gặp lại khoá thì trả phản hồi cũ, khác nội dung thì 422, đang xử lý thì 409. Điểm cộng: thời hạn giữ chỗ khi server chết, không thu lại mù quáng khi tiếp quản, không lưu lỗi tạm thời, thời hạn khoá 24 giờ.
:::

:::interview "Consumer nhận cùng một message hai lần: làm sao xử lý đúng một lần?"
Broker chỉ đảm bảo ít nhất một lần, nên "đúng một lần" phải làm ở consumer: ghi nhận đã xử lý (theo id message hoặc tốt hơn theo khoá nghiệp vụ) trong **cùng transaction** với tác dụng, bản trùng thì bỏ qua và vẫn ack. Tác dụng ngoài database (email) không có transaction chung, chấp nhận khả năng nhỏ trùng hoặc dùng dịch vụ hỗ trợ khoá. Bị trừ điểm: nói "dùng Kafka exactly-once là xong".
:::

## Key takeaways

- Timeout và lỗi kết nối không nói việc chưa xảy ra; thử lại thao tác không idempotent sẽ gây trùng.
- Idempotency key do client sinh một lần cho mỗi ý định, giữ nguyên qua mọi lần thử lại; server trả lại đúng phản hồi đã lưu.
- Giữ chỗ khoá bằng một câu `INSERT` có ràng buộc unique để hai request đồng thời chỉ một bên xử lý; có thời hạn giữ chỗ cho trường hợp server chết.
- Khoá có phạm vi theo khách, sống khoảng 24 giờ; lưu kết quả cuối, không lưu lỗi tạm thời; truyền khoá xuống hệ thống phía sau.
- Consumer đạt "đúng một lần" bằng cách ghi nhận đã xử lý trong cùng transaction với tác dụng, ưu tiên khoá nghiệp vụ tự nhiên.
