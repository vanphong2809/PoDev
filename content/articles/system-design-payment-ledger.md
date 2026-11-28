---
id: art-system-design-payment-ledger
slug: system-design-payment-ledger
title: "Case study sổ cái thanh toán: bút toán kép, trạng thái không rõ và đối soát"
summary: "Thiết kế ví và thanh toán không tạo ra hay làm mất tiền: sổ cái bút toán kép bất biến, số dư và giữ tiền, máy trạng thái với cổng thanh toán khi timeout, đối soát ba bên, tài khoản nóng và các bất biến cần giám sát."
topic: system-design
subtopic: "Chuyên gia"
level: expert
readTimeMin: 26
tags: [payment, ledger, double-entry, reconciliation, idempotency, state-machine, hot-account, case-study]
updatedAt: 2026-11-22
relatedQuestions: [q-system-design-43]
relatedArticles: [system-design-idempotency, system-design-saga-outbox, system-design-event-sourcing-cqrs, system-design-ride-hailing, system-design-webhooks, system-design-resilience-payments-booking]
---

Trong phần lớn hệ thống, một bug làm dữ liệu sai là chuyện sửa dữ liệu. Trong hệ thống tiền, cùng bug đó là tiền thật đã rời khỏi công ty, hoặc khách bị trừ tiền mà không nhận được hàng, và kế toán sẽ phát hiện ra nó ba tuần sau khi đối chiếu với ngân hàng. Bài này thiết kế phần lõi tiền của ShopNow Pay: một sổ cái bút toán kép không bao giờ tạo ra hay làm mất tiền, cách nói chuyện với cổng thanh toán khi câu trả lời là "không biết", và quy trình đối soát bắt được những gì code đã bỏ lọt.

## 1. Tổng quan

Phần này nêu yêu cầu, những sự cố điển hình của hệ tiền thiết kế ngây thơ, và hình dạng của lời giải.

### 1.1 Bối cảnh

**ShopNow Pay** cho phép khách nạp tiền vào ví (qua thẻ, qua chuyển khoản ngân hàng), thanh toán đơn hàng bằng ví hoặc trực tiếp bằng thẻ, nhận hoàn tiền; cửa hàng nhận doanh thu vào ví cửa hàng và rút về ngân hàng theo chu kỳ; ShopNow giữ phí sàn. Mọi luồng tiền ra vào bên ngoài đi qua một **cổng thanh toán** (*PSP*, payment service provider) và ngân hàng.

### 1.2 Phiên bản đầu và các sự cố

Phiên bản đầu có bảng `wallets(id, balance)` và code `UPDATE wallets SET balance = balance - ? WHERE id = ?`. Trong nửa năm, đội gặp các sự cố sau (tình huống minh hoạ tổng hợp từ các lỗi phổ biến):

1. **Tiền "biến mất"**: thanh toán đơn hàng trừ ví khách thành công, nhưng service chết trước khi cộng ví cửa hàng. Không ai biết 2,4 triệu đồng đi đâu.
2. **Trừ tiền nhưng huỷ đơn**: gọi PSP thu tiền thẻ, PSP phản hồi chậm quá timeout 10 giây; code coi là thất bại và huỷ đơn. Thực tế PSP đã thu tiền. Khách bị trừ tiền, không có hàng.
3. **Hoàn tiền hai lần**: job hoàn tiền retry sau lỗi mạng, gọi PSP hai lần, khách nhận hoàn gấp đôi.
4. **Số dư không giải thích được**: khách khiếu nại số dư; đội chỉ có con số hiện tại, không dựng lại được vì sao.
5. **Lệch một đồng**: tính phí 2,5% trên số thực, làm tròn ở nhiều chỗ khác nhau; sau một tháng tổng phí lệch với báo cáo của PSP vài trăm nghìn đồng.

### 1.3 Yêu cầu

**Bất biến tuyệt đối:**

- Tiền **không được tạo ra hay mất đi**: mọi thay đổi số dư phải có nguồn và đích.
- Mọi thay đổi phải **truy được**: ai, khi nào, vì sao, liên quan giao dịch bên ngoài nào.
- **Không thực hiện một tác dụng tài chính hai lần** (thu, hoàn, chi trả).

**Chức năng:** nạp, thanh toán, hoàn tiền (toàn phần, một phần), giữ tiền (*authorization hold*), chi trả cho cửa hàng, phí.

**Phi chức năng:** nhất quán mạnh cho số dư khả dụng (không cho chi vượt); khả dụng cao nhưng **chọn từ chối hơn là sai** khi có nghi ngờ; độ trễ thanh toán vài trăm mili giây tới vài giây là chấp nhận được.

### 1.4 Hình dạng của lời giải

```text
  API thanh toán (idempotency key)
          |
  Payment orchestrator  -- máy trạng thái mỗi payment, outbox -->  PSP / ngân hàng
          |                                                         |
          | ghi bút toán (một transaction, cân bằng)                webhook, báo cáo
          v                                                         v
  +--------------------+         đối soát hằng ngày         +----------------+
  |  LEDGER (bất biến) |  <------------------------------>  | file PSP, sao  |
  |  account, entry,   |                                    | kê ngân hàng   |
  |  posting           |                                    +----------------+
  +--------------------+
          |
   read model: số dư, lịch sử, báo cáo
```

Ba ý chính, ứng với ba mục lớn của bài: **sổ cái bút toán kép** làm nguồn sự thật cho tiền bên trong (mục 3–4); **máy trạng thái có trạng thái "không rõ"** cho tiền đi ra ngoài (mục 5); **đối soát** như lưới an toàn bắt mọi lệch giữa bên trong và bên ngoài (mục 6).

### 1.5 Bài viết đi qua những gì

Mục 2 là thuật ngữ kế toán tối thiểu cho kỹ sư. Mục 3–4 thiết kế sổ cái và xử lý đồng thời, tài khoản nóng. Mục 5 là thanh toán với PSP. Mục 6 là đối soát. Mục 7–9 là code, sự cố, vận hành. Đọc xong bạn thiết kế được lõi tiền chịu được retry, timeout và crash ở bất kỳ dòng code nào, và biết đo những bất biến nào để phát hiện lỗi trước kế toán.

## 2. Thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| **Account** (tài khoản sổ cái) | Một "ngăn" giữ tiền theo một loại tiền tệ; không chỉ là ví khách | Ví khách 42, ví cửa hàng 7, doanh thu phí, tiền đang ở PSP |
| **Journal entry** (bút toán) | Một sự việc tài chính, gồm hai hoặc nhiều posting | "Thanh toán đơn ord_123" |
| **Posting** (dòng bút toán) | Một thay đổi trên một account: ghi nợ hoặc ghi có một số tiền | Ví khách −500.000 |
| **Double-entry** (bút toán kép) | Tổng các posting trong một entry luôn bằng 0 | −500.000 + 487.500 + 12.500 = 0 |
| **Ledger balance** | Tổng mọi posting của account | 2.000.000 |
| **Available balance** | Ledger balance trừ tiền đang bị giữ | 2.000.000 − 300.000 giữ = 1.700.000 |
| **Hold / authorization** | Giữ chỗ một khoản tiền cho giao dịch chưa hoàn tất | Giữ 300.000 khi đặt xe, trừ thật khi xong chuyến |
| **Capture** | Chuyển khoản đã giữ thành khoản trừ thật | Đơn giao xong thì capture |
| **Settlement** | PSP/ngân hàng chuyển tiền thật vào tài khoản ngân hàng của công ty | PSP trả tiền ngày T+1 |
| **Reconciliation** (đối soát) | So sánh sổ cái với dữ liệu bên ngoài để tìm chênh lệch | Đối chiếu file giao dịch PSP mỗi sáng |
| **Break** | Một chênh lệch trong đối soát | Có trong PSP, không có trong sổ cái |

Một lưu ý về "nợ/có": kế toán dùng ghi nợ (*debit*) và ghi có (*credit*) với quy ước dấu khác nhau theo loại tài khoản. Trong hệ thống phần mềm, cách dễ làm đúng hơn là dùng **số có dấu**: mỗi posting là một số nguyên dương hoặc âm, và quy tắc duy nhất là **tổng các posting của một entry bằng 0**. Lớp báo cáo cho kế toán chuyển đổi sang nợ/có.

## 3. Sổ cái bút toán kép

Phần này thiết kế cấu trúc dữ liệu trung tâm, giải thích vì sao bút toán kép giải quyết sự cố 1 và 4 ở mục 1.2.

### 3.1 Mọi thứ là account, mọi thay đổi là entry cân bằng

Sự cố 1 xảy ra vì "trừ ví khách" và "cộng ví cửa hàng" là hai thao tác riêng. Trong sổ cái bút toán kép, chúng là **một entry** với các posting có tổng bằng 0, ghi trong **một transaction**: hoặc tất cả, hoặc không có gì.

Thanh toán đơn 500.000 đồng bằng ví, phí sàn 2,5%:

```text
 Entry: PAYMENT ord_123
   account                       posting
   wallet:customer:42           −500.000
   wallet:merchant:7            +487.500
   revenue:platform-fee          +12.500
                                 ------
                                       0   <- bất biến: luôn bằng 0
```

Tiền đi vào và ra khỏi hệ thống cũng là entry cân bằng, nhờ những **account đại diện cho thế giới bên ngoài**:

```text
 Khách nạp 1.000.000 qua thẻ (PSP báo thu thành công):
   external:psp-receivable       −1.000.000   (PSP "nợ" ta khoản này)
   wallet:customer:42            +1.000.000

 PSP chuyển tiền về ngân hàng (settlement), trừ phí PSP 1,1%:
   external:bank:vcb             −989.000   (tiền thật đã về ngân hàng của ta)
   expense:psp-fee                −11.000
   external:psp-receivable     +1.000.000   -> khoản phải thu từ PSP về 0
```

Quy ước dấu dùng trong bài: số **dương** là tiền ta đang nợ người khác hoặc đã ghi nhận là doanh thu (ví khách, ví cửa hàng, doanh thu phí); số **âm** là tiền thuộc về ta đang nằm ở đâu đó hoặc đã tiêu (tiền ở PSP, ở ngân hàng, chi phí). Nhờ vậy tổng của toàn sổ luôn bằng 0. Chọn quy ước nào cũng được, miễn là cả hệ thống dùng một quy ước duy nhất.

Hệ quả mạnh nhất của thiết kế này là một **bất biến kiểm tra được bằng máy**: tổng mọi posting của mọi account, theo từng loại tiền, luôn bằng 0. Bất kỳ bug nào tạo ra hay làm mất tiền đều phá bất biến này và bị phát hiện bằng một câu SQL.

### 3.2 Bất biến: không sửa, không xoá

Posting **không bao giờ bị sửa hay xoá**. Ghi sai thì thêm một entry đảo ngược (*reversal*) có các posting ngược dấu, kèm tham chiếu tới entry gốc và lý do. Đây chính là tư tưởng của [event sourcing](system-design-event-sourcing-cqrs) áp dụng cho tiền, và cũng là cách kế toán làm hàng trăm năm nay. Sự cố 4 được giải quyết: số dư của bất kỳ account nào, tại bất kỳ thời điểm nào, là tổng các posting tới thời điểm đó; mọi posting trỏ về entry có loại, tham chiếu nghiệp vụ, người thực hiện.

### 3.3 Schema

```sql
CREATE TABLE ledger_account (
  id          bigint PRIMARY KEY,
  code        text UNIQUE NOT NULL,          -- wallet:customer:42
  currency    char(3) NOT NULL,              -- VND
  type        text NOT NULL,                 -- WALLET, REVENUE, EXTERNAL, HOLD...
  allow_negative boolean NOT NULL DEFAULT false,
  balance     bigint NOT NULL DEFAULT 0,     -- số dư cache, cập nhật cùng transaction
  version     bigint NOT NULL DEFAULT 0
);

CREATE TABLE journal_entry (
  id              bigint PRIMARY KEY,
  type            text NOT NULL,             -- PAYMENT, REFUND, TOPUP, REVERSAL...
  idempotency_key text UNIQUE NOT NULL,      -- chặn ghi trùng ở tầng sổ cái
  reference       text NOT NULL,             -- ord_123, pay_789
  reverses_entry  bigint REFERENCES journal_entry(id),
  created_at      timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE posting (
  id         bigint PRIMARY KEY,
  entry_id   bigint NOT NULL REFERENCES journal_entry(id),
  account_id bigint NOT NULL REFERENCES ledger_account(id),
  amount     bigint NOT NULL CHECK (amount <> 0),   -- đơn vị nhỏ nhất, có dấu
  currency   char(3) NOT NULL
);
```

Ba quyết định đáng chú ý:

- **Tiền là `bigint` ở đơn vị nhỏ nhất** (đồng với VND, cent với USD), không bao giờ là `float` hay `double`. Phép chia (phí phần trăm, chia đơn cho nhiều cửa hàng) làm tròn **một lần, ở một chỗ**, theo quy tắc ghi rõ, và phần dư làm tròn được gán tường minh cho một account. Đây là lời giải của sự cố 5.
- **`idempotency_key` unique trên entry**: cùng một sự việc ghi hai lần (retry, message trùng) bị database từ chối. Khoá là định danh nghiệp vụ ổn định, ví dụ `payment:pay_789:capture`.
- **`balance` cache trên account**, cập nhật trong cùng transaction với posting. Tính số dư bằng `SUM(posting)` mỗi lần là đúng nhưng chậm với account có hàng triệu posting; cột cache nhanh và vẫn kiểm tra được bằng cách so với `SUM` trong job định kỳ.

Ràng buộc "tổng posting của entry bằng 0" không biểu diễn được bằng `CHECK` trên một dòng. Kiểm tra nó trong code trước khi ghi **và** bằng một constraint trigger hoãn tới cuối transaction (`DEFERRABLE INITIALLY DEFERRED`), để không đường ghi nào, kể cả script sửa dữ liệu tay, vượt qua được.

### 3.4 Giữ tiền: available khác ledger

Nhiều luồng cần **giữ** tiền trước khi trừ thật: đặt hàng trả bằng ví nhưng chỉ trừ khi cửa hàng xác nhận, hoặc đặt xe giữ trước ước tính. Mô hình hoá giữ tiền cũng bằng posting, chuyển tiền từ ví sang một account giữ riêng:

```text
 Giữ 300.000:     wallet:customer:42  −300.000 | hold:customer:42  +300.000
 Capture 280.000: hold:customer:42    −300.000 | wallet:merchant:7 +273.000
                  revenue:fee           +7.000 | wallet:customer:42 +20.000  (trả phần thừa)
 Huỷ giữ:         hold:customer:42    −300.000 | wallet:customer:42 +300.000
```

Số dư khả dụng chính là số dư của account ví, vì tiền giữ đã nằm ở account khác. Mỗi hold cần **thời hạn**; một job giải phóng hold quá hạn, như cách giữ chỗ tồn kho trong bài [Flash sale](system-design-flash-sale).

## 4. Đồng thời và tài khoản nóng

Phần này đảm bảo bất biến "không chi vượt số dư" khi nhiều giao dịch chạm cùng một account, và xử lý những account mà mọi giao dịch đều chạm vào.

### 4.1 Không chi vượt

Hai lệnh thanh toán 600.000 cùng lúc trên ví có 1.000.000: nếu cả hai đọc số dư rồi mới trừ, cả hai thấy đủ tiền. Hai cách chặn:

- **Cập nhật có điều kiện**: `UPDATE ledger_account SET balance = balance - 600000, version = version + 1 WHERE id = ? AND (balance >= 600000 OR allow_negative)`. Không có dòng nào được cập nhật nghĩa là không đủ tiền; database khoá dòng nên hai lệnh được xếp hàng.
- **Khoá dòng tường minh**: `SELECT ... FOR UPDATE` các account liên quan, kiểm tra, ghi posting, cập nhật balance.

Một entry chạm nhiều account (ví khách, ví cửa hàng, phí). Nếu hai entry khoá các account theo thứ tự khác nhau, chúng có thể **deadlock**. Quy tắc đơn giản: **luôn khoá theo thứ tự id tăng dần**. Isolation `READ COMMITTED` là đủ khi mọi kiểm tra số dư nằm trong câu `UPDATE` có điều kiện hoặc sau `FOR UPDATE` (xem bài [Isolation level](database-isolation-levels)).

### 4.2 Tài khoản nóng

Mọi thanh toán đều cộng vào `revenue:platform-fee`; mọi giao dịch của một cửa hàng lớn đều chạm `wallet:merchant:7`. Với khoá dòng, các giao dịch này **xếp hàng tuần tự** trên một dòng: nếu mỗi transaction giữ khoá 5 ms, account đó chỉ chịu được khoảng 200 giao dịch/giây, bất kể database mạnh tới đâu.

Các kỹ thuật, theo thứ tự nên thử:

1. **Không cần khoá account chỉ nhận tiền vào**. Account doanh thu phí không bao giờ bị trừ trong luồng thanh toán và có `allow_negative` hoặc không cần kiểm tra số dư. Ghi posting **không cập nhật balance cache** cho account này; số dư tính bằng tổng hợp định kỳ. Không có dòng nào bị khoá.
2. **Chia nhỏ account** (*sub-accounts*): `wallet:merchant:7` có 16 account con; mỗi giao dịch cộng vào một account con chọn theo băm. Số dư thật là tổng 16 account con. Rút tiền (cần kiểm tra số dư) khoá cả 16 theo thứ tự, nhưng rút tiền hiếm.
3. **Gộp lô** (*batching*): giao dịch cộng vào account nóng được đưa vào hàng đợi, một worker gộp mỗi 100 ms thành một posting tổng. Tiền vào ví cửa hàng trễ một chút, điều mà cửa hàng chấp nhận được.

Điểm chung: phân biệt account **cần nhất quán mạnh khi trừ** (ví khách, phải chặn chi vượt) với account **chỉ cần đúng cuối cùng** (doanh thu, ví nhận tiền). Chỉ trả giá khoá cho nhóm thứ nhất.

Khi khối lượng vượt khả năng của một database quan hệ, có những database chuyên cho sổ cái như **TigerBeetle**, thiết kế riêng cho bút toán kép thông lượng cao. Với đa số công ty, PostgreSQL với các kỹ thuật trên là đủ trong thời gian dài.

## 5. Nói chuyện với cổng thanh toán

Phần này giải quyết sự cố 2 và 3: tiền đi ra thế giới bên ngoài, nơi bạn không có transaction, và câu trả lời có thể là "không biết".

### 5.1 Máy trạng thái của một payment

Mỗi lần thu tiền thẻ là một **payment** với máy trạng thái lưu bền:

```text
            create                  gọi PSP
  (start) --------> CREATED -----------------> PENDING
                                                 |  |  \
                                  PSP: thành công|  |   \ timeout, lỗi mạng, 5xx
                                                 v  |    v
                                          SUCCEEDED |   UNKNOWN ---- truy vấn PSP ----+
                                                    |      ^                          |
                                       PSP: từ chối |      +---- vẫn chưa rõ ---------+
                                                    v                                 |
                                                 FAILED  <---- PSP: không có / lỗi ---+
                                                    ^
                                     SUCCEEDED <----+---- PSP: đã thu (từ truy vấn/webhook)
```

Trạng thái quan trọng nhất là **`UNKNOWN`**. Timeout **không** có nghĩa là thất bại: request có thể đã tới PSP và được xử lý, chỉ có câu trả lời bị mất. Sự cố 2 xảy ra vì code coi `UNKNOWN` là `FAILED`. Quy tắc:

- Từ `UNKNOWN` chỉ có thể đi tới `SUCCEEDED` hoặc `FAILED` khi có **bằng chứng** từ PSP: kết quả truy vấn theo mã giao dịch, webhook, hoặc báo cáo đối soát.
- Trong lúc `UNKNOWN`, đơn hàng ở trạng thái "đang xử lý thanh toán", không huỷ, không giao.
- Một job truy vấn lại PSP với backoff tăng dần; quá lâu vẫn không rõ thì chuyển cho người xử lý.

### 5.2 Idempotency với PSP

Sự cố 3 (hoàn hai lần) xảy ra vì lần gọi thứ hai không được PSP nhận ra là cùng một yêu cầu. Hầu hết PSP hiện đại nhận một **idempotency key** hoặc mã tham chiếu duy nhất do bên gọi cung cấp. Quy tắc:

1. Sinh khoá **trước** lần gọi đầu tiên, **lưu vào database** cùng payment ở trạng thái `PENDING`.
2. Mọi lần thử lại dùng **đúng khoá đó**. PSP thấy khoá đã xử lý thì trả kết quả cũ thay vì thu hay hoàn lần nữa.
3. Không bao giờ sinh khoá mới khi thử lại cùng một ý định nghiệp vụ.

Nếu khoá chỉ sống trong bộ nhớ, service chết rồi khởi động lại sẽ sinh khoá mới, và PSP coi đó là yêu cầu mới. Bài [Idempotency](system-design-idempotency) bàn kỹ phía server; ở đây bạn đóng vai **client** của PSP và phải giữ cùng kỷ luật.

### 5.3 Ghi sổ cái và gọi PSP: thứ tự nào

Không có transaction chung giữa database và PSP. Luồng an toàn dùng **outbox** và máy trạng thái (xem bài [Saga và transactional outbox](system-design-saga-outbox)):

```flow
title: Thu tiền thẻ khi PSP timeout
actors: PaymentService, Database, PSP, Reconciler
PaymentService -> Database: INSERT payment(pay_789, PENDING, key=K) + outbox | Một transaction: ý định được lưu trước khi gọi ra ngoài.
PaymentService -> PSP: charge(amount, idempotencyKey=K)
note PSP: đã thu tiền thành công | Nhưng câu trả lời bị mất trên đường về.
PSP -x PaymentService: timeout sau 10 giây
PaymentService -> Database: UPDATE payment SET status = UNKNOWN | Không huỷ đơn, không hoàn tiền.
Reconciler -> PSP: getPayment(idempotencyKey=K) | Job truy vấn lại sau 30 giây.
PSP --> Reconciler: SUCCEEDED, pspRef=ch_55
Reconciler -> Database: payment SUCCEEDED + entry TOPUP/PAYMENT (key payment:pay_789:capture) | Sổ cái ghi đúng một lần nhờ idempotency_key unique.
```

Sổ cái chỉ được ghi khi đã có bằng chứng thành công. Webhook của PSP và job truy vấn có thể cùng tới; cả hai cố ghi entry với cùng `idempotency_key`, một bên thắng, bên kia nhận lỗi trùng khoá và coi là đã xong.

### 5.4 Webhook không đáng tin hơn API

Webhook có thể tới **trùng**, **sai thứ tự** (`refunded` tới trước `succeeded`), **trễ** hàng giờ, hoặc **không tới**. Xác thực chữ ký webhook, xử lý idempotent theo mã sự kiện của PSP (xem bài [Webhook](system-design-webhooks) cho phía nhận), chỉ áp dụng chuyển trạng thái hợp lệ (bỏ qua chuyển trạng thái lùi), và không bao giờ dựa duy nhất vào webhook: luôn có job truy vấn chủ động và đối soát hằng ngày.

## 6. Đối soát: lưới an toàn cuối cùng

Phần này giải thích vì sao một hệ tiền thiết kế tốt tới đâu vẫn cần đối soát, và đối soát được làm thế nào.

### 6.1 Vì sao cần

Code có bug, PSP có bug, ngân hàng có độ trễ, nhân viên vận hành gõ nhầm. Đối soát là quy trình **độc lập với luồng xử lý chính**, so sổ cái của bạn với dữ liệu của bên ngoài để tìm chênh lệch. Nó là thứ bắt được sự cố 2 ngay cả khi máy trạng thái có bug.

### 6.2 Ba lớp đối soát

```text
   Sổ cái nội bộ  <---- (1) ---->  Báo cáo giao dịch PSP  <---- (2) ---->  Sao kê ngân hàng
   (entry, payment)                (từng giao dịch, phí)                    (tiền thật về)
          ^                                                                        |
          +----------------------------- (3) ---------------------------------------+
                         tổng tiền settlement khớp với sổ cái theo ngày
```

1. **Từng giao dịch, sổ cái ↔ PSP**: mỗi sáng tải file giao dịch ngày hôm trước của PSP, ghép từng dòng với payment nội bộ qua mã tham chiếu.
2. **PSP ↔ ngân hàng**: tổng tiền PSP báo đã settlement khớp với tiền thật về tài khoản ngân hàng.
3. **Tổng thể**: số dư account `external:psp-receivable` và `external:bank:*` trong sổ cái khớp với số dư thật.

### 6.3 Các loại chênh lệch

| Loại break | Ví dụ | Nguyên nhân hay gặp | Xử lý |
|---|---|---|---|
| Có ở PSP, không có trong sổ cái | PSP thu 500.000, sổ cái không có | Payment kẹt `UNKNOWN`, webhook mất | Ghi entry bổ sung hoặc hoàn tiền, điều tra |
| Có trong sổ cái, không có ở PSP | Sổ cái ghi thành công, PSP không có | Bug coi sai thành công | Đảo entry, liên hệ khách |
| Lệch số tiền | Sổ cái 500.000, PSP 495.000 | Phí, tỉ giá, làm tròn | Entry điều chỉnh có lý do |
| Lệch thời điểm | Giao dịch 23:59:58 rơi vào ngày khác | Múi giờ, cắt ngày khác nhau | Đối soát theo cửa sổ chồng lấn, không phải lỗi thật |

Mỗi break có trạng thái (mới, đang điều tra, đã giải quyết) và người chịu trách nhiệm. Chỉ số theo dõi là **số break chưa giải quyết** và **tuổi** của chúng; một break tồn tại hai tuần là tiền thật đang nằm sai chỗ.

:::tip Đối soát tự động trước, con người sau
Phần lớn chênh lệch thuộc vài loại lặp lại (lệch thời điểm, phí được tách dòng). Viết luật tự ghép cho các loại đó, để con người chỉ xem những break thật sự lạ. Một quy trình đối soát mà ngày nào cũng có 3.000 break "bình thường" sẽ khiến break thật bị bỏ qua.
:::

## 7. Code: ghi một entry an toàn

Phần này cho hàm trung tâm của sổ cái: nhận một entry, kiểm tra cân bằng, khoá account theo thứ tự, kiểm tra số dư, ghi posting và cập nhật số dư trong một transaction.

```java
@Service
class LedgerService {
    private final LedgerRepository repo;

    // ... constructor

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public long post(EntryRequest req) {
        Map<String, Long> sumByCurrency = req.postings().stream()
                .collect(Collectors.groupingBy(PostingRequest::currency,
                         Collectors.summingLong(PostingRequest::amount)));
        if (sumByCurrency.values().stream().anyMatch(s -> s != 0))
            throw new UnbalancedEntryException(req.idempotencyKey());          // bất biến bút toán kép

        Optional<Long> existing = repo.findEntryIdByKey(req.idempotencyKey());
        if (existing.isPresent()) return existing.get();                       // đã ghi: trả kết quả cũ

        List<Long> accountIds = req.postings().stream()
                .map(PostingRequest::accountId).distinct().sorted().toList();  // khoá theo id tăng dần
        Map<Long, LedgerAccount> accounts = repo.lockAccounts(accountIds);     // SELECT ... FOR UPDATE ORDER BY id

        for (PostingRequest p : req.postings()) {
            LedgerAccount a = accounts.get(p.accountId());
            if (!a.currency().equals(p.currency())) throw new CurrencyMismatchException(a.id());
            if (!a.allowNegative() && a.balance() + netAmountFor(req, a.id()) < 0)
                throw new InsufficientFundsException(a.id());
        }

        long entryId = repo.insertEntry(req);   // unique(idempotency_key): request song song thua ở đây
        repo.insertPostings(entryId, req.postings());
        repo.applyBalances(req.postings());     // balance += amount, version += 1
        return entryId;
    }

    private long netAmountFor(EntryRequest req, long accountId) {
        return req.postings().stream().filter(p -> p.accountId() == accountId)
                .mapToLong(PostingRequest::amount).sum();
    }
}
```

Để ý thứ tự: kiểm tra cân bằng trước khi chạm database; tra `idempotency_key` để trả lời nhanh trường hợp retry; khoá account **theo id tăng dần** để tránh deadlock; kiểm tra số dư **sau** khi khoá. Hai request song song cùng khoá idempotency đều vượt qua bước tra cứu, nhưng một bên sẽ vi phạm ràng buộc unique khi `insertEntry` và transaction của nó bị rollback; tầng gọi bắt lỗi đó và đọc lại entry đã có.

Account nóng ở mục 4.2 không đi qua `lockAccounts`; chúng được xử lý bằng account con hoặc gộp lô trước khi tới hàm này.

## 8. Sự cố và bài học

Các case study dưới đây là tình huống minh hoạ tổng hợp từ những kiểu lỗi phổ biến trong hệ thanh toán, không phải post-mortem của một công ty cụ thể.

### 8.1 Retry sinh khoá idempotency mới

- **Triệu chứng:** đối soát sáng thứ Hai phát hiện 37 khách bị thu tiền hai lần trong đêm Chủ nhật, cùng số tiền, cách nhau vài phút.
- **Nguyên nhân:** PSP chập chờn; code thử lại bằng cách gọi lại hàm `charge()`, hàm này sinh `UUID.randomUUID()` làm idempotency key mỗi lần gọi. PSP coi mỗi lần là yêu cầu mới.
- **Cách phát hiện:** đối soát (break loại "có ở PSP, không có trong sổ cái" cho lần thu thứ hai); truy vấn nhóm giao dịch PSP cùng khách, cùng số tiền, trong cửa sổ ngắn.
- **Cách sửa:** khoá idempotency sinh một lần khi tạo payment, lưu bền, dùng lại cho mọi lần thử; hoàn tiền cho 37 khách; thêm test mô phỏng timeout rồi retry.

### 8.2 Timeout coi là thất bại

- **Triệu chứng:** khách phàn nàn bị trừ tiền thẻ nhưng đơn bị huỷ; tỉ lệ tăng vọt mỗi khi PSP chậm.
- **Nguyên nhân:** không có trạng thái `UNKNOWN`; timeout được xử lý như từ chối.
- **Cách sửa:** máy trạng thái có `UNKNOWN`, job truy vấn lại, đơn hàng chờ thay vì huỷ; đối soát hằng ngày bắt phần còn sót.

### 8.3 Script sửa dữ liệu phá bất biến

- **Triệu chứng:** job kiểm tra bất biến báo tổng posting toàn hệ thống lệch 1.500.000 đồng.
- **Nguyên nhân:** một kỹ sư chạy `UPDATE ledger_account SET balance = ...` trực tiếp để "sửa nhanh" số dư một khách theo yêu cầu hỗ trợ, không qua entry.
- **Cách sửa:** quyền ghi trực tiếp vào bảng sổ cái bị thu hồi; mọi điều chỉnh đi qua API tạo entry loại `ADJUSTMENT` có người duyệt; job so `balance` cache với `SUM(posting)` mỗi giờ.

### 8.4 Tài khoản phí làm nghẽn giờ cao điểm

- **Triệu chứng:** đợt khuyến mãi, latency thanh toán p99 từ 200 ms lên 4 giây; database CPU thấp nhưng nhiều transaction chờ khoá.
- **Nguyên nhân:** mọi entry thanh toán khoá dòng `revenue:platform-fee` để cập nhật balance cache.
- **Cách sửa:** bỏ cập nhật balance cache cho account chỉ nhận tiền vào; số dư tính bằng tổng hợp định kỳ.

## 9. Vận hành production

Hệ tiền được vận hành bằng **bất biến**, không chỉ bằng latency và tỉ lệ lỗi.

| Kiểm tra / chỉ số | Tần suất | Ngưỡng |
|---|---|---|
| Tổng mọi posting theo loại tiền bằng 0 | Mỗi giờ | Khác 0 là sự cố nghiêm trọng, gọi người trực |
| `balance` cache khớp `SUM(posting)` theo account | Mỗi giờ (lấy mẫu) / mỗi đêm (toàn bộ) | Mọi lệch đều điều tra |
| Account không được âm nhưng đang âm | Liên tục | 0 |
| Payment ở `UNKNOWN` quá 15 phút | Liên tục | Cảnh báo; quá 24 giờ chuyển người xử lý |
| Số break đối soát chưa giải quyết và tuổi | Hằng ngày | Theo dõi xu hướng; break quá 7 ngày cần giải trình |
| Tỉ lệ xung đột khoá, thời gian chờ khoá theo account | Liên tục | Phát hiện account nóng mới |
| Tỉ lệ thành công theo PSP | Liên tục | Chuyển hướng hoặc báo PSP |

Ngoài ra: **phân quyền và kiểm toán** (ai tạo entry điều chỉnh, ai duyệt), **sao lưu và luyện khôi phục** (mất sổ cái là mất khả năng chứng minh ai có bao nhiêu tiền), và **giữ dữ liệu theo quy định** về lưu trữ chứng từ tài chính.

## 10. Trade-off và lựa chọn

| Quyết định | Phương án A | Phương án B | Nên chọn |
|---|---|---|---|
| Lưu tiền | `balance` trên bảng ví | Sổ cái bút toán kép | B cho mọi hệ có nhiều hơn một loại luồng tiền |
| Kiểu số | `decimal` | `bigint` đơn vị nhỏ nhất | B (hoặc `numeric` có kiểm soát nếu cần phần lẻ của đơn vị nhỏ nhất, ví dụ tỉ giá) |
| Timeout PSP | Coi là thất bại | Trạng thái `UNKNOWN` + truy vấn | B, luôn luôn |
| Số dư | Tính bằng `SUM` mỗi lần | Cache cập nhật cùng transaction | B, kèm kiểm tra định kỳ |
| Account nóng | Khoá dòng như mọi account | Account con / không cache / gộp lô | B cho account chỉ cần đúng cuối cùng |
| Database | PostgreSQL | Database sổ cái chuyên dụng | A cho đa số; B khi thông lượng vượt trần đã đo |

Khi nào **không** cần sổ cái bút toán kép đầy đủ: khi bạn không giữ tiền của ai (chỉ chuyển khách sang trang thanh toán của PSP và nhận kết quả), sổ cái là của PSP; bạn chỉ cần lưu payment và trạng thái, kèm đối soát với báo cáo PSP.

## 11. Góc phỏng vấn

:::interview "Thiết kế hệ thống ví điện tử cho phép nạp tiền, thanh toán và hoàn tiền"
**Trả lời tốt:** Nêu bất biến trước: tiền không được tạo ra hay mất đi, mọi thay đổi truy được, không thực hiện tác dụng tài chính hai lần. Đề xuất sổ cái bút toán kép bất biến: account cho cả thế giới bên ngoài, entry cân bằng ghi trong một transaction, đảo ngược thay vì sửa, tiền là số nguyên. Chặn chi vượt bằng cập nhật có điều kiện hoặc khoá theo thứ tự id. Với PSP: máy trạng thái có `UNKNOWN`, idempotency key lưu bền dùng lại khi retry, outbox, webhook chỉ là một nguồn tin. Đối soát ba lớp hằng ngày. Chủ động nhắc account nóng và cách chia nhỏ. Kết thúc bằng giám sát bất biến.

**Bị trừ điểm:** `UPDATE balance` hai lần ở hai service; dùng `double` cho tiền; coi timeout là thất bại; sinh idempotency key mới mỗi lần retry; nói "dùng distributed transaction với PSP"; không nhắc đối soát.
:::

## Key takeaways

- Sổ cái bút toán kép: mọi thay đổi là entry có tổng posting bằng 0, ghi trong một transaction; không sửa, chỉ đảo ngược.
- Tiền là số nguyên ở đơn vị nhỏ nhất; làm tròn một lần ở một chỗ, phần dư gán tường minh cho một account.
- Timeout với PSP là UNKNOWN, không phải thất bại: chờ bằng chứng từ truy vấn, webhook hoặc đối soát rồi mới kết luận.
- Idempotency key sinh một lần, lưu bền, dùng lại cho mọi lần thử; idempotency_key unique trên entry chặn ghi sổ hai lần.
- Chỉ trả giá khoá cho account cần chặn chi vượt; account nóng chỉ nhận tiền dùng account con, gộp lô hoặc bỏ balance cache.
- Đối soát ba lớp và giám sát bất biến (tổng posting bằng 0, cache khớp SUM) là lưới an toàn bắt lỗi trước kế toán.
