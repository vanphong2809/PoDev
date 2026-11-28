---
id: art-system-design-retry-pattern
slug: system-design-retry-pattern
title: "Retry pattern chuyên sâu: phân loại lỗi, backoff có jitter, retry budget và deadline"
summary: "Thử lại đúng lỗi, đúng tầng, đúng lúc: phân loại lỗi tạm thời và vĩnh viễn, các công thức backoff và jitter, vì sao retry nhân lên qua nhiều tầng, retry budget, deadline, Retry-After, hedging và cấu hình Resilience4j."
topic: system-design
subtopic: "Core"
level: intermediate
readTimeMin: 35
tags: [retry, backoff, jitter, retry-budget, deadline, resilience4j]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-57, q-system-design-58]
relatedArticles: [system-design-resilience, system-design-idempotency, system-design-circuit-breaker, system-design-dead-letter-queue]
---

Thử lại là công cụ resilience rẻ nhất và cũng nguy hiểm nhất. Một lần thử lại đúng chỗ biến lỗi mạng thoáng qua thành một request thành công mà người dùng không hề biết. Thử lại sai chỗ biến một dịch vụ đang chậm thành một dịch vụ chết hẳn, vì chính các lần thử lại nhân tải lên gấp nhiều lần đúng lúc nó yếu nhất. Bài [Resilience](system-design-resilience) đã giới thiệu retry cùng circuit breaker và bulkhead; bài này đi sâu riêng vào retry: thử lại lỗi nào, chờ bao lâu, ở tầng nào, tối đa bao nhiêu, và làm sao để retry không bao giờ là nguyên nhân của sự cố.

## 1. Tổng quan: retry là gì và tại sao cần làm kỹ

Mục này trả lời: lỗi nào thử lại thì có ích, vì sao retry có thể làm sự cố tệ hơn, và một chính sách retry đầy đủ gồm những phần nào.

### 1.1 Vấn đề cần giải quyết

Service đặt hàng của **ShopNow** gọi service giá, service giá gọi service khuyến mãi, service khuyến mãi gọi database. Một tối thứ Sáu, database của service khuyến mãi chậm lên 800 ms vì một truy vấn báo cáo chạy nhầm giờ. Diễn biến sau đó:

- **Mỗi tầng tự thử lại 3 lần** khi hết thời gian chờ. App mobile thử 3 lần, gateway thử 3 lần, service đặt hàng thử 3 lần, service giá thử 3 lần. Một lần khách bấm "đặt hàng" thành tối đa 3 × 3 × 3 × 3 = **81 request** tới service khuyến mãi.
- **Các lần thử lại diễn ra cùng lúc.** Mọi client dùng cùng một khoảng chờ cố định 1 giây; mỗi giây có một "đợt sóng" request đổ về cùng một mili giây.
- **Truy vấn báo cáo đã dừng sau 5 phút**, nhưng service khuyến mãi vẫn quá tải thêm 20 phút: lượng retry dồn lại lớn hơn sức chứa bình thường của nó, nên nó không bao giờ "kịp hồi phục".
- **Một số đơn hàng bị tạo hai lần**: lời gọi `POST /orders` hết thời gian chờ ở phía client nhưng thực ra đã thành công ở server; client thử lại và server tạo đơn thứ hai.

Không có tầng nào "sai" khi nhìn riêng: mỗi tầng chỉ thử lại 3 lần, nghe rất hợp lý. Sự cố đến từ việc **không ai nhìn retry như một chính sách của cả hệ thống**.

### 1.2 Retry là gì

**Retry** (thử lại) là việc gọi lại một thao tác đã thất bại, với hy vọng lần sau thành công vì nguyên nhân lỗi đã qua. Nó chỉ có ý nghĩa với **lỗi tạm thời** (transient failure): mất gói tin, kết nối bị đóng giữa chừng, instance đang khởi động lại, dịch vụ tạm quá tải.

Một **chính sách retry** đầy đủ trả lời sáu câu hỏi:

1. **Lỗi nào** được thử lại? (phân loại lỗi)
2. **Thao tác nào** được thử lại an toàn? (idempotency)
3. **Bao nhiêu lần** tối đa? (số lần thử)
4. **Chờ bao lâu** giữa các lần? (backoff và jitter)
5. **Còn bao nhiêu thời gian**? (deadline của cả request)
6. **Cả hệ thống đang thử lại bao nhiêu**? (retry budget, và chỉ thử lại ở một tầng)

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới việc gọi điện tới tổng đài ngân hàng. Máy bận thì bạn gọi lại: đó là retry. Nếu bạn gọi lại ngay lập tức liên tục, bạn chỉ làm tổng đài bận thêm. Nếu cả nghìn người cùng gọi lại đúng sau 1 phút, tổng đài lại nghẽn đúng lúc đó. Nếu tổng đài nói "vui lòng gọi lại sau 10 phút", nghe theo là tốt nhất. Còn nếu nhân viên đã nói "tài khoản của anh bị khoá", gọi lại 10 lần không thay đổi được gì.

Phép so sánh đúng với gần như mọi phần của chính sách: lỗi nào gọi lại được, chờ bao lâu, rải đều thời điểm gọi lại, nghe theo chỉ dẫn của bên kia. Nó thiếu một điểm: khi bạn gọi chuyển khoản và cuộc gọi rớt giữa chừng, bạn **không biết** lệnh đã được thực hiện hay chưa. Gọi lại và đọc lệnh một lần nữa có thể chuyển tiền hai lần. Đó là vấn đề idempotency ở mục 3.2.

**Vị trí trong hệ thống.**

```text
 Client ──▶ Gateway ──▶ OrderService ──▶ PricingService ──▶ PromotionService ──▶ DB
   │           │             │                 │
   └── retry? ─┴── retry? ───┴──── retry? ─────┘   mỗi tầng thử lại 3 lần → 3^4 = 81 lần
                                                   Đúng: chỉ một tầng thử lại (thường là
                                                   tầng gọi trực tiếp phụ thuộc đang lỗi),
                                                   các tầng khác truyền lỗi và deadline lên
```

### 1.3 Dùng để làm gì

- **Vượt qua lỗi mạng thoáng qua:** kết nối bị đóng do load balancer đổi instance, gói tin mất.
- **Vượt qua lúc phụ thuộc khởi động lại hoặc failover:** database chuyển primary mất vài giây.
- **Xử lý giới hạn tần suất:** dịch vụ bên ngoài trả 429 kèm `Retry-After`.
- **Consumer message:** xử lý lại message khi phụ thuộc tạm lỗi (bài [Dead Letter Queue](system-design-dead-letter-queue) trình bày phần này).
- **Giảm độ trễ đuôi** (tail latency) bằng hedging: gửi thêm một bản request khi bản đầu chậm bất thường (mục 3.6).

### 1.4 Vì sao làm retry kỹ (và khi nào không thử lại)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Không thử lại | Đơn giản, không khuếch đại tải | Lỗi thoáng qua thành lỗi cho người dùng | Thao tác không idempotent, không có khoá |
| Thử lại ngay, nhiều lần | Code ngắn | Tấn công chính dịch vụ đang yếu; đồng loạt | Không nên dùng |
| **Backoff + jitter + giới hạn lần** | Rải tải, cho dịch vụ thời gian hồi phục | Vẫn nhân tải nếu nhiều tầng cùng làm | Mặc định cho lời gọi idempotent |
| **+ retry budget + deadline + một tầng** | Giới hạn tải thêm ở mức hệ thống | Phải cấu hình và theo dõi có chủ đích | Hệ thống nhiều tầng, lưu lượng lớn |

**Khi nào không nên thử lại:**

- **Lỗi vĩnh viễn:** 400, 401, 403, 404, 409, 422. Lần sau vẫn sai y như vậy, chỉ tốn tài nguyên.
- **Thao tác không idempotent và không có idempotency key:** `POST /payments` thất bại do timeout có thể đã trừ tiền.
- **Hết thời gian của request gốc:** người dùng đã bỏ đi, kết quả không còn ai dùng.
- **Phụ thuộc đã được xác định là đang hỏng** (circuit breaker mở): thử lại chỉ làm chậm quá trình hồi phục (bài [Circuit breaker](system-design-circuit-breaker)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Resilience: retry, circuit breaker, bulkhead](system-design-resilience) (tổng quan các công cụ), [Idempotency](system-design-idempotency) (khoá idempotency).

- **Mục 2**: thuật ngữ và mô hình tư duy "retry là tải thêm, phải có ngân sách".
- **Mục 3**: phân loại lỗi, idempotency và lỗi "không rõ kết quả", các công thức backoff và jitter, khuếch đại qua nhiều tầng, retry budget và deadline, hedging.
- **Mục 4**: chính sách retry cho client HTTP của ShopNow bằng Resilience4j (phân loại theo mã HTTP, tôn trọng `Retry-After`), deadline truyền qua các tầng, retry budget, retry cho `POST` có idempotency key, quan sát retry.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được một chính sách retry không bao giờ khuếch đại sự cố, và giải thích được vì sao mỗi tham số có giá trị đó.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về tải mà retry tạo ra.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Transient failure** | Lỗi tự hết sau một thời gian ngắn | Kết nối bị reset, 503 lúc deploy |
| **Permanent failure** | Lỗi lặp lại mỗi lần, do dữ liệu hoặc quyền | 400, 404, 422 |
| **Ambiguous outcome** | Không biết thao tác đã thực hiện hay chưa | Timeout sau khi đã gửi `POST` |
| **Max attempts** | Tổng số lần gọi, gồm cả lần đầu (theo cách đếm của Resilience4j) | `maxAttempts = 3`: 1 lần đầu + 2 lần thử lại |
| **Backoff** | Khoảng chờ giữa các lần thử, thường tăng dần | 100 ms, 200 ms, 400 ms |
| **Jitter** | Phần ngẫu nhiên thêm vào khoảng chờ để client không thử lại cùng lúc | 400 ms ± 50% |
| **Retry amplification** | Tải bị nhân lên khi nhiều tầng cùng thử lại | 3 tầng × 3 lần = 27 lần |
| **Retry budget** | Giới hạn tỉ lệ request thử lại so với request gốc | Thử lại tối đa 10% lưu lượng |
| **Deadline** | Thời điểm tuyệt đối mà sau đó kết quả vô nghĩa | Request phải xong trước 10:00:02,500 |
| **Hedged request** | Gửi thêm bản sao request khi bản đầu chậm bất thường, lấy kết quả về trước | Gửi bản thứ hai sau p95 |

**Mô hình tư duy: retry là tải thêm, phải có ngân sách.**

```text
 Tải tới phụ thuộc = lưu lượng gốc × (1 + tỉ lệ lỗi × số lần thử lại trung bình)
                     × (tích số lần thử của mọi tầng phía trên)

 Bình thường:   tỉ lệ lỗi 0,1% → retry gần như không thêm tải
 Lúc sự cố:     tỉ lệ lỗi 100% → mỗi tầng thử 3 lần → tải × 3 ở mỗi tầng
                → phụ thuộc đang yếu nhận gấp nhiều lần tải bình thường đúng lúc nó yếu nhất

 Vì vậy: chỉ một tầng thử lại · giới hạn tỉ lệ retry (budget) · có backoff + jitter ·
         dừng khi hết deadline · không thử lại khi breaker mở
```

Retry giúp khi lỗi **hiếm và ngẫu nhiên**; nó hại khi lỗi **phổ biến và có hệ thống**. Một chính sách tốt tự động "tắt dần" retry khi tỉ lệ lỗi tăng cao.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: phân loại lỗi, idempotency và kết quả không rõ, backoff và jitter, khuếch đại qua nhiều tầng, retry budget cùng deadline, và hedging.

### 3.1 Phân loại lỗi: thử lại cái gì

Quyết định đầu tiên của mọi lần thử lại là "lỗi này có khả năng tự hết không". Với lời gọi HTTP:

| Tình huống | Thử lại? | Lý do |
|---|---|---|
| Không kết nối được (connection refused, DNS lỗi tạm) | Có | Request chưa tới server, chắc chắn chưa được xử lý |
| Connect timeout | Có | Như trên |
| Read timeout (đã gửi request, chờ phản hồi quá lâu) | **Chỉ khi idempotent** | Server có thể đã xử lý |
| Kết nối bị reset giữa chừng | Chỉ khi idempotent | Như trên |
| `502`, `503`, `504` | Có (idempotent) | Phía sau tạm không sẵn sàng |
| `429 Too Many Requests` | Có, **sau `Retry-After`** | Bị giới hạn tần suất, có chỉ dẫn thời gian |
| `500` | Tuỳ: thường không | Có thể là bug, lặp lại mỗi lần |
| `400`, `401`, `403`, `404`, `409`, `422` | Không | Lỗi của request, lần sau vẫn vậy |

Với lời gọi database, lỗi tạm thời thường là: không lấy được connection trong thời gian chờ, deadlock (`DeadlockLoserDataAccessException`), lỗi tuần tự hoá ở mức `SERIALIZABLE` (SQLState `40001`), failover. Khi đó thử lại **cả transaction**, không thử lại một câu lệnh lẻ trong transaction đã hỏng.

**Hệ quả thực tế:** chính sách retry phải có danh sách **cho phép** (allow-list) các lỗi được thử lại, không phải "thử lại mọi exception". Một danh sách chặn (deny-list) sẽ luôn sót lỗi mới.

### 3.2 Idempotency và kết quả không rõ

Đây là nguồn gốc của đơn hàng bị tạo hai lần ở ShopNow. Sơ đồ dưới đây cho thấy vì sao timeout không có nghĩa là "chưa làm".

```flow
title: Timeout khi tạo đơn và lần thử lại tạo đơn thứ hai
actors: CheckoutClient, OrderService, Database
CheckoutClient -> OrderService: POST /orders (timeout đọc 2 s) | Lần thử thứ nhất.
OrderService -> Database: INSERT order 5001; COMMIT | Database chậm, mất 2,3 s.
CheckoutClient -> CheckoutClient: hết 2 s, chưa có phản hồi: coi là lỗi | Client không biết server đã xử lý tới đâu.
Database --> OrderService: OK
OrderService -x CheckoutClient: 201 (tới sau khi client đã bỏ kết nối) | Kết quả thành công bị mất.
CheckoutClient -> OrderService: POST /orders (lần thử thứ hai, không có khoá) | Server coi là đơn mới.
OrderService -> Database: INSERT order 5002; COMMIT
OrderService --> CheckoutClient: 201 order 5002 | Khách có hai đơn, bị giữ tiền hai lần.
note: Có Idempotency-Key: lần thử thứ hai trả lại kết quả của đơn 5001, không tạo đơn mới
```

Từ góc nhìn của client, có ba kết quả: thành công, thất bại, và **không rõ** (timeout sau khi đã gửi). Chỉ được thử lại kết quả "không rõ" khi thao tác **idempotent**:

- **Tự nhiên idempotent:** `GET`, `PUT` đặt toàn bộ trạng thái, `DELETE` theo id. Gọi hai lần cho cùng kết quả cuối.
- **Idempotent nhờ khoá:** `POST` kèm header `Idempotency-Key` mà server lưu lại cùng kết quả; lần gọi thứ hai cùng khoá trả lại kết quả cũ (bài [Idempotency](system-design-idempotency)).
- **Không idempotent:** `POST` không khoá, "cộng thêm 1", "gửi email". Không được thử lại tự động khi kết quả không rõ.

Hai chi tiết thường bị bỏ sót:

- **Khoá phải giữ nguyên qua mọi lần thử.** Sinh khoá mới cho mỗi lần thử lại làm mất toàn bộ tác dụng.
- **Thư viện HTTP có thể tự thử lại** ở tầng thấp. Một số client tự gửi lại request khi kết nối trong pool đã bị server đóng (kết nối "cũ"). Cần biết thư viện của bạn làm gì với `POST`.

**Hệ quả thực tế:** mỗi lời gọi được gắn nhãn "an toàn để thử lại khi kết quả không rõ" hay không; với thao tác thay đổi trạng thái quan trọng, thêm idempotency key thay vì bỏ retry.

### 3.3 Backoff và jitter

Khi đã quyết định thử lại, câu hỏi tiếp theo là **chờ bao lâu**. Bốn cách phổ biến, với `base` là khoảng chờ cơ sở, `n` là số thứ tự lần thử lại (bắt đầu từ 1), `cap` là giới hạn trên:

| Cách | Công thức khoảng chờ | Đặc điểm |
|---|---|---|
| Cố định | `base` | Mọi client thử lại cùng nhịp: tạo các "đợt sóng" |
| Exponential | `min(cap, base × 2^(n-1))` | Giảm dần áp lực, nhưng client cùng bắt đầu vẫn thử lại cùng lúc |
| **Full jitter** | `random(0, min(cap, base × 2^(n-1)))` | Rải đều nhất; tổng số lần gọi tới server thấp |
| Equal jitter | `x/2 + random(0, x/2)` với `x = min(cap, base × 2^(n-1))` | Luôn chờ ít nhất một nửa; ít rải hơn full jitter |
| Decorrelated jitter | `min(cap, random(base, prev × 3))` | Mỗi lần dựa trên lần trước; rải tốt, không cần đếm lần |

Bài "Exponential Backoff And Jitter" trên AWS Architecture Blog (Marc Brooker, 2015) mô phỏng nhiều client tranh một tài nguyên và cho thấy exponential **không jitter** vẫn tạo các đợt request dồn dập, trong khi các biến thể có jitter giảm mạnh cả tổng số lần gọi lẫn thời gian hoàn thành. Kết luận được trích nhiều nhất: dùng jitter.

Các bước khi một client dùng exponential backoff có jitter (base 100 ms, hệ số 2, độ ngẫu nhiên ±50%, cap 2 giây):

1. Lần gọi đầu thất bại với lỗi trong danh sách cho phép.
2. Khoảng chờ danh nghĩa lần 1 là 100 ms; khoảng thực tế là một số ngẫu nhiên trong khoảng 50–150 ms.
3. Lần 2 thất bại: danh nghĩa 200 ms, thực tế 100–300 ms.
4. Lần 3: danh nghĩa 400 ms... cho tới khi chạm cap 2 giây hoặc hết số lần thử.
5. Trước mỗi lần chờ, kiểm tra deadline còn lại có đủ cho khoảng chờ cộng một lần gọi không (mục 3.5); không đủ thì dừng ngay.

Đã chạy thử với Resilience4j 2.2.0 và cấu hình trên (`maxAttempts = 3`): ba lần gọi diễn ra ở các mốc khoảng 0, 97 và 226 ms; các lần chạy khác cho mốc khác nhau do jitter.

**`Retry-After` thắng mọi công thức.** Khi server trả `429` hoặc `503` kèm `Retry-After: 2` (giây) hoặc một mốc thời gian, nó đang nói chính xác lúc nào nên quay lại. Đã chạy thử: với chính sách đọc `Retry-After` (700 ms trong thử nghiệm), lần thử lại diễn ra sau khoảng 701 ms thay vì theo công thức backoff.

**Hệ quả thực tế:** luôn dùng backoff có jitter cho thử lại tự động, có cap; ưu tiên `Retry-After` khi server cung cấp; khoảng chờ cơ sở và cap chọn theo thời gian hồi phục điển hình của phụ thuộc (vài trăm mili giây cho lỗi mạng, vài giây cho failover).

### 3.4 Khuếch đại qua nhiều tầng

Sự cố "81 request" của ShopNow là phép nhân đơn giản. Nếu có `L` tầng, mỗi tầng thử tổng cộng `A` lần, thì khi tầng dưới cùng lỗi hoàn toàn, nó nhận `A^L` lần gọi cho mỗi request gốc:

| Số tầng thử lại | Mỗi tầng 2 lần | Mỗi tầng 3 lần |
|---|---|---|
| 1 | 2 | 3 |
| 2 | 4 | 9 |
| 3 | 8 | 27 |
| 4 | 16 | 81 |

Tệ hơn, các tầng trên thường có timeout dài hơn tầng dưới, nên trong lúc tầng trên còn chờ một lần thử, tầng dưới đã thử thêm vài lần. Và tầng dưới vốn đang chậm (đó là lý do có lỗi), nên mỗi lần gọi thêm làm nó chậm hơn nữa: vòng xoáy tự củng cố.

Sơ đồ dưới đây theo một lần bấm "Đặt hàng" khi payment service lỗi hoàn toàn, với ba tầng phía trên, mỗi tầng thử tổng cộng 3 lần.

```flow
title: Ba tầng cùng thử lại 3 lần: một lần bấm thành 27 lời gọi tới payment
actors: App mobile, API gateway, Order service, Payment service
App mobile -> API gateway: POST /orders (lần 1/3) | Khách bấm một lần.
API gateway -> Order service: chuyển tiếp (lần 1/3 của gateway)
Order service -> Payment service: charge (lần 1/3 của order service)
Payment service -x Order service: 503
Order service -> Payment service: charge lần 2, rồi lần 3 | Order service thử đủ 3 lần cho mỗi lần gateway gọi.
Order service -x API gateway: 503 sau 3 lần thử
API gateway -> Order service: thử lại lần 2, rồi lần 3 | Mỗi lần lại kéo theo 3 lời gọi payment: 9 lời gọi.
API gateway -x App mobile: 503 sau 3 lần thử
App mobile -> API gateway: app tự thử lại lần 2, rồi lần 3 | Mỗi lần app thử lại là thêm 9 lời gọi payment.
note: Tổng cộng 3 × 3 × 3 = 27 lời gọi tới payment service đang lỗi, cho một lần bấm
```

Với 1.000 khách bấm đặt hàng trong một phút, payment service đang hồi phục nhận 27.000 lời gọi thay vì 1.000. Chỉ cần bỏ thử lại ở gateway và app, con số còn 3.000; thêm retry budget (mục 3.5) thì còn ít hơn nữa khi lỗi kéo dài.

Quy tắc phổ biến để chặn khuếch đại:

1. **Chỉ một tầng thử lại** cho mỗi loại lỗi, thường là tầng **gọi trực tiếp** phụ thuộc đang lỗi (nó biết rõ nhất lỗi nào là tạm thời).
2. **Các tầng phía trên không thử lại** lỗi đã được tầng dưới thử lại. Tầng dưới báo rõ "đã thử lại, đừng thử nữa" (ví dụ trả `503` kèm header nội bộ, hoặc gRPC có cơ chế `grpc-retry-pushback-ms` để server báo client không thử lại).
3. **Client ngoài cùng** (app mobile) chỉ thử lại lỗi mạng cục bộ (mất sóng), không thử lại 5xx từ backend một cách tự động.

**Hệ quả thực tế:** vẽ chuỗi gọi của một request quan trọng và đánh dấu tầng nào thử lại; nếu có hơn một tầng thử lại cho cùng một lỗi, đó là rủi ro khuếch đại.

### 3.5 Retry budget và deadline

Kể cả chỉ một tầng thử lại, khi phụ thuộc lỗi 100%, tầng đó vẫn gửi gấp `A` lần lưu lượng gốc. **Retry budget** giới hạn điều này theo **tỉ lệ**:

1. Đếm số request gốc và số lần thử lại trong một cửa sổ thời gian gần đây (ví dụ 10 giây).
2. Chỉ cho phép thử lại nếu `số lần thử lại < tỉ lệ cho phép × số request gốc` (ví dụ 10%), cộng một lượng tối thiểu nhỏ để lưu lượng thấp vẫn thử lại được.
3. Vượt ngân sách thì **không thử lại**, trả lỗi ngay.

Kết quả: lúc bình thường (lỗi hiếm), mọi lỗi đều được thử lại; lúc sự cố (lỗi phổ biến), tải thêm tối đa 10%, không phải 200%. Một số hệ thống có sẵn cơ chế này: Finagle (thư viện RPC của Twitter) có retry budget; gRPC có retry throttling dựa trên token bucket theo tỉ lệ thành công.

**Deadline** giải quyết câu hỏi "còn đáng thử lại không":

1. Request gốc có một **deadline tuyệt đối** (ví dụ: phải trả lời trước 10:00:02,500 vì client chờ 2,5 giây).
2. Deadline được **truyền xuống** các lời gọi con (header nội bộ, hoặc deadline có sẵn của gRPC).
3. Trước mỗi lần thử lại, so sánh thời gian còn lại với `khoảng chờ + thời gian gọi dự kiến`. Không đủ thì dừng.
4. Timeout của mỗi lời gọi con là `min(timeout riêng, thời gian còn lại)`.

Không có deadline, tầng dưới có thể vẫn đang thử lại lần thứ ba cho một request mà client đã bỏ đi từ lâu: tải hoàn toàn vô ích.

**Hệ quả thực tế:** retry budget giới hạn tải thêm khi sự cố; deadline giới hạn công sức bỏ ra cho mỗi request. Cả hai cùng biến retry từ "có thể khuếch đại vô hạn" thành "tải thêm có giới hạn đã biết".

### 3.6 Hedging: một dạng retry để giảm độ trễ đuôi

Retry thông thường chờ lỗi rồi mới gọi lại. **Hedged request** gọi thêm bản thứ hai khi bản đầu **chưa trả lời sau một khoảng** (thường là quanh p95 độ trễ), rồi dùng kết quả về trước và huỷ bản còn lại. Bài báo "The Tail at Scale" (Jeffrey Dean và Luiz André Barroso, 2013) mô tả kỹ thuật này để giảm độ trễ p99 trong hệ thống fan-out lớn.

Các bước:

1. Gửi request tới instance A.
2. Nếu sau khoảng `t` (ví dụ p95 = 80 ms) chưa có phản hồi, gửi bản sao tới instance B.
3. Nhận phản hồi đầu tiên, huỷ request còn lại.

Chi phí tăng thêm khoảng 5% số request (chỉ bản chậm hơn p95 mới bị nhân đôi), đổi lại p99 giảm rõ khi độ chậm là do một instance cụ thể (GC dừng, ổ đĩa chậm). Hedging **chỉ** dùng cho thao tác đọc idempotent và phải có giới hạn (không hedge khi phụ thuộc đang quá tải chung, vì khi đó nhân đôi tải chỉ làm tệ hơn).

**Hệ quả thực tế:** hedging là công cụ cho dịch vụ đọc độ trễ thấp ở quy mô lớn (tìm kiếm, cache phân tán), không phải mặc định cho mọi lời gọi.

## 4. Sử dụng trong thực tế

Mục này xây chính sách retry cho ShopNow sau sự cố ở mục 1.1. Code dùng Java 21, Resilience4j 2.2 (module `resilience4j-retry`), Spring Boot 3.x; các hành vi chính đã chạy thử với Resilience4j 2.2.0.

### 4.1 Quy ước retry cho cả hệ thống

Bối cảnh: trước khi viết code, đội thống nhất một bảng quy ước, vì retry là chính sách của cả hệ thống chứ không phải của từng service.

| Tầng | Thử lại gì | Số lần | Backoff |
|---|---|---|---|
| App mobile | Chỉ lỗi mạng cục bộ (không có kết nối), request idempotent | 2 | 1 s, 3 s + jitter |
| Gateway | Không thử lại | — | — |
| Service gọi service | Lỗi kết nối, 502/503/504, read timeout **chỉ với idempotent** | Tổng 3 lần | 100 ms × 2^n, jitter 50%, cap 1 s |
| Service gọi API bên ngoài | 429/503 theo `Retry-After`, lỗi kết nối | Tổng 4 lần | `Retry-After` hoặc 500 ms × 2^n, cap 8 s |
| Truy cập database | Deadlock, serialization failure: thử lại **cả transaction** | Tổng 3 lần | 20–100 ms ngẫu nhiên |
| Consumer message | Lỗi tạm thời: retry topic có độ trễ; lỗi vĩnh viễn: DLQ | Theo bài DLQ | Theo bài DLQ |

Ba nguyên tắc đi kèm: mọi service tôn trọng deadline truyền xuống; retry budget 10% cho lời gọi giữa các service; service đã thử lại hết lượt thì trả `503` kèm header `X-Retry-Exhausted: true` để tầng trên biết không thử nữa.

### 4.2 Chính sách retry cho client HTTP bằng Resilience4j

Bối cảnh: service đặt hàng gọi service giá bằng `RestClient`. Ta viết chính sách: chỉ thử lại lỗi tạm thời, chỉ với request idempotent, tôn trọng `Retry-After`.

Đầu tiên, đổi các phản hồi HTTP thành exception có nghĩa (bài gọi API bên ngoài trong chủ đề Spring trình bày chi tiết):

```java
public sealed class DownstreamException extends RuntimeException
        permits TransientDownstreamException, PermanentDownstreamException {
    DownstreamException(String msg, Throwable cause) { super(msg, cause); }
}

public final class TransientDownstreamException extends DownstreamException {
    private final Long retryAfterMs;                          // null nếu server không gửi Retry-After
    public TransientDownstreamException(String msg, Long retryAfterMs, Throwable cause) {
        super(msg, cause);
        this.retryAfterMs = retryAfterMs;
    }
    public Long retryAfterMs() { return retryAfterMs; }
}

public final class PermanentDownstreamException extends DownstreamException {
    public PermanentDownstreamException(String msg, Throwable cause) { super(msg, cause); }
}
```

Chính sách retry:

```java
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.core.functions.Either;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import java.time.Duration;

final class RetryPolicies {
    private static final IntervalFunction BACKOFF =
            IntervalFunction.ofExponentialRandomBackoff(Duration.ofMillis(100), 2.0, 0.5, Duration.ofSeconds(1));

    static Retry interServiceIdempotent(String name) {
        RetryConfig config = RetryConfig.custom()
                .maxAttempts(3)                                        // tổng 3 lần, gồm lần đầu
                .retryOnException(e -> e instanceof TransientDownstreamException)
                .intervalBiFunction((Integer attempt, Either<Throwable, Object> outcome) -> {
                    if (outcome.isLeft() && outcome.getLeft() instanceof TransientDownstreamException t
                            && t.retryAfterMs() != null) {
                        return Math.min(t.retryAfterMs(), 5_000L);     // tôn trọng Retry-After, có trần
                    }
                    return BACKOFF.apply(attempt);
                })
                .build();
        return Retry.of(name, config);
    }
}
```

Các quyết định:

- **`retryOnException` là allow-list**: chỉ `TransientDownstreamException`; `PermanentDownstreamException` (400, 404, 422...) đi thẳng ra ngoài. Đã chạy thử: lỗi kiểu "400" chỉ được gọi **một** lần, lỗi tạm thời được gọi đủ 3 lần.
- **`maxAttempts(3)` là tổng số lần**, không phải số lần thử lại; mặc định của Resilience4j cũng là 3 lần, chờ 500 ms cố định (đã kiểm tra hằng số `DEFAULT_MAX_ATTEMPTS = 3`, `DEFAULT_WAIT_DURATION = 500`), nên luôn cấu hình tường minh.
- **Exponential random backoff** 100 ms × 2^n, độ ngẫu nhiên 50%, trần 1 giây.
- **`Retry-After` được ưu tiên** nhưng có trần 5 giây: server trả `Retry-After: 3600` không được giữ request một giờ.

Dùng chính sách cho một lời gọi:

```java
private final Retry pricingRetry = RetryPolicies.interServiceIdempotent("pricing");

PriceQuote quote(QuoteRequest req) {                       // POST nhưng chỉ đọc: idempotent về ngữ nghĩa
    return Retry.decorateSupplier(pricingRetry, () -> pricingClient.quote(req)).get();
}
```

Với Spring Boot, `resilience4j-spring-boot3` cho phép khai báo cùng chính sách trong YAML và dùng annotation `@Retry(name = "pricing")`; cách này tiện nhưng che mất logic ưu tiên `Retry-After`, nên các chính sách đặc biệt vẫn nên viết bằng code như trên.

### 4.3 Deadline truyền qua các tầng

Bối cảnh: gateway cho mỗi request đặt hàng tối đa 2,5 giây. Deadline phải đi theo request để mọi tầng biết còn bao nhiêu thời gian.

```java
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

public record Deadline(Instant at) {
    static final String HEADER = "X-Request-Deadline";       // epoch millis

    static Deadline fromHeaderOr(String header, Duration fallback, Clock clock) {
        return header != null ? new Deadline(Instant.ofEpochMilli(Long.parseLong(header)))
                              : new Deadline(Instant.now(clock).plus(fallback));
    }

    Duration remaining(Clock clock) {
        Duration d = Duration.between(Instant.now(clock), at);
        return d.isNegative() ? Duration.ZERO : d;
    }

    boolean canAfford(Duration wait, Duration expectedCall, Clock clock) {
        return remaining(clock).compareTo(wait.plus(expectedCall)) > 0;
    }
}
```

Mỗi service đọc deadline ở filter đầu vào (lưu trong request scope hoặc `ScopedValue`/`ThreadLocal`), dùng `remaining()` làm timeout cho lời gọi con, và gửi tiếp header cho phụ thuộc. Trong chính sách retry, thêm kiểm tra trước khi chờ:

```java
.retryOnException(e -> e instanceof TransientDownstreamException
        && currentDeadline().canAfford(Duration.ofMillis(200), Duration.ofMillis(150), clock))
```

Khi deadline gần hết, retry tự dừng và trả lỗi ngay; không còn trường hợp tầng dưới vẫn thử lại cho request mà client đã bỏ. Header dùng mốc thời gian tuyệt đối giả định đồng hồ các máy được đồng bộ (NTP); lệch vài mili giây chấp nhận được. Nếu không tin đồng hồ, truyền **thời gian còn lại** (ví dụ `X-Request-Timeout-Ms`) và mỗi tầng trừ đi thời gian nó đã dùng. gRPC có sẵn deadline theo cách này.

### 4.4 Retry budget

Bối cảnh: đảm bảo lúc service giá lỗi hoàn toàn, service đặt hàng chỉ gửi thêm tối đa 10% tải, không phải gấp 3.

Resilience4j không có sẵn retry budget theo tỉ lệ; ta viết một bộ đếm nhỏ dùng cửa sổ trượt theo giây:

```java
import java.util.concurrent.atomic.AtomicLongArray;

final class RetryBudget {
    private static final int WINDOW_SECONDS = 10;
    private final double ratio;                          // ví dụ 0.1 = 10%
    private final int minRetriesPerWindow;               // cho phép thử lại tối thiểu khi lưu lượng thấp
    private final AtomicLongArray requests = new AtomicLongArray(WINDOW_SECONDS);
    private final AtomicLongArray retries = new AtomicLongArray(WINDOW_SECONDS);
    private final AtomicLongArray stamps = new AtomicLongArray(WINDOW_SECONDS);

    RetryBudget(double ratio, int minRetriesPerWindow) {
        this.ratio = ratio;
        this.minRetriesPerWindow = minRetriesPerWindow;
    }

    void onRequest() { requests.incrementAndGet(slot()); }

    boolean tryAcquireRetry() {
        long req = sum(requests), ret = sum(retries);
        if (ret >= Math.max(minRetriesPerWindow, (long) (req * ratio))) return false;   // hết ngân sách
        retries.incrementAndGet(slot());
        return true;
    }

    private int slot() {                                 // ô của giây hiện tại; xoá ô cũ khi sang giây mới
        long sec = System.currentTimeMillis() / 1000;
        int i = (int) (sec % WINDOW_SECONDS);
        long old = stamps.get(i);
        if (old != sec && stamps.compareAndSet(i, old, sec)) { requests.set(i, 0); retries.set(i, 0); }
        return i;
    }

    private static long sum(AtomicLongArray a) {
        long s = 0;
        for (int i = 0; i < a.length(); i++) s += a.get(i);
        return s;
    }
}
```

Đây là bản rút gọn: các ô không được xoá nếu một giây trôi qua mà không có request nào chạm vào (tổng có thể bao gồm dữ liệu cũ hơn 10 giây); bản dùng cho production nên kiểm tra mốc thời gian của từng ô khi cộng. Gắn vào chính sách retry:

```java
.retryOnException(e -> e instanceof TransientDownstreamException && budget.tryAcquireRetry())
```

và gọi `budget.onRequest()` cho mỗi request gốc. Với 1.000 request mỗi giây và service giá lỗi hoàn toàn, số lần thử lại bị chặn ở khoảng 100 mỗi giây thay vì 2.000. Lúc bình thường (lỗi 0,1%, tức 1 lỗi mỗi giây), mọi lỗi vẫn được thử lại.

### 4.5 Thử lại `POST` có idempotency key

Bối cảnh: sửa đơn hàng trùng. Client checkout tạo khoá **một lần** cho mỗi lần khách bấm "đặt hàng", và dùng lại khoá đó cho mọi lần thử.

```java
import java.util.UUID;

OrderCreated placeOrder(CheckoutCommand cmd) {
    String idempotencyKey = UUID.randomUUID().toString();     // sinh MỘT lần, bên ngoài vòng thử lại
    return Retry.decorateSupplier(orderRetry, () ->
            orderClient.create(cmd, idempotencyKey)           // header Idempotency-Key giống nhau mọi lần
    ).get();
}
```

Với khoá, lời gọi tạo đơn trở thành idempotent: server lưu khoá cùng kết quả, lần thử thứ hai cùng khoá nhận lại đơn 5001 thay vì tạo đơn 5002 (xem sơ đồ mục 3.2). Lúc này chính sách retry của `orderClient` được phép thử lại cả read timeout.

Khoá sinh ở **client gần người dùng nhất** (app, hoặc service checkout khi nhận lệnh từ người dùng) và được lưu cùng trạng thái màn hình, để cả khi app bị đóng rồi mở lại, lần gửi lại vẫn dùng khoá cũ. Phía server dùng bảng khoá idempotency như bài [Idempotency](system-design-idempotency) mô tả.

### 4.6 Quan sát retry

Bối cảnh: retry che giấu lỗi khỏi người dùng, nên cũng che giấu lỗi khỏi đội vận hành nếu không đo.

Resilience4j đếm bốn loại kết quả cho mỗi `Retry` (đã chạy thử, các bộ đếm tăng đúng loại):

| Bộ đếm | Ý nghĩa | Theo dõi |
|---|---|---|
| Thành công không cần thử lại | Bình thường | — |
| Thành công **sau** khi thử lại | Lỗi tạm thời đã được che | Tăng dần: phụ thuộc đang suy giảm |
| Thất bại **sau** khi thử lại | Hết lượt | Cảnh báo |
| Thất bại **không** thử lại | Lỗi không nằm trong allow-list | Lỗi vĩnh viễn hoặc bug |

Với `resilience4j-micrometer`, các bộ đếm xuất ra metric `resilience4j_retry_calls_total` có tag `kind` (`successful_without_retry`, `successful_with_retry`, `failed_with_retry`, `failed_without_retry`). Hai cảnh báo hữu ích:

- **Tỉ lệ `successful_with_retry` / tổng** vượt vài phần trăm: phụ thuộc đang có vấn đề dù người dùng chưa thấy lỗi. Đây là tín hiệu sớm.
- **Tỉ lệ lần thử lại bị retry budget từ chối** lớn hơn 0 kéo dài: đang có sự cố thật.

Thêm vào log của mỗi lần thử lại: tên phụ thuộc, số thứ tự lần thử, loại lỗi, khoảng chờ, request id. Không log ở mức ERROR cho mỗi lần thử (sẽ gây nhiễu); log ERROR một lần khi hết lượt.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều có trong sự cố của ShopNow ở mục 1.1, và đều phổ biến ở hệ thống thật.

### 5.1 Thử lại ở mọi tầng

- **Triệu chứng:** khi một phụ thuộc chậm, lưu lượng tới nó tăng gấp nhiều lần; sự cố kéo dài sau khi nguyên nhân gốc đã hết.
- **Nguyên nhân:** client, gateway, và từng service đều tự thử lại cùng lỗi (mục 3.4).
- **Cách phát hiện:** so lưu lượng tới phụ thuộc với lưu lượng request gốc trong lúc sự cố; tracing cho thấy cùng một request gốc có nhiều lời gọi lặp tới cùng phụ thuộc.
- **Cách sửa:** chỉ tầng gọi trực tiếp thử lại; tầng trên không thử lại lỗi đã được thử; báo hết lượt bằng mã hoặc header rõ ràng.

### 5.2 Thử lại thao tác không idempotent

- **Triệu chứng:** đơn, thanh toán, email bị tạo hai lần, thường trùng với lúc hệ thống chậm.
- **Nguyên nhân:** read timeout trên `POST` không có khoá được coi là "chưa làm" và thử lại (mục 3.2).
- **Cách phát hiện:** tìm bản ghi trùng nội dung tạo cách nhau đúng bằng timeout của client.
- **Cách sửa:** idempotency key sinh một lần, dùng lại qua mọi lần thử; không thử lại read timeout cho thao tác không idempotent.

### 5.3 Khoảng chờ cố định, không jitter

- **Triệu chứng:** biểu đồ lưu lượng tới phụ thuộc có các gai đều đặn đúng bằng khoảng chờ; phụ thuộc hồi phục rồi lại sập theo nhịp.
- **Nguyên nhân:** mọi client thất bại cùng lúc và thử lại cùng lúc (mục 3.3).
- **Cách phát hiện:** biểu đồ request theo giây có nhịp tuần hoàn trong lúc sự cố.
- **Cách sửa:** exponential backoff có jitter, có cap; ưu tiên `Retry-After`.

### 5.4 Thử lại mọi exception

- **Triệu chứng:** request lỗi do dữ liệu sai mất nhiều giây mới trả lỗi; log đầy các lần thử lại vô ích; bug trong code chạy lặp 3 lần mỗi request.
- **Nguyên nhân:** chính sách thử lại `Exception` chung chung thay vì allow-list.
- **Cách phát hiện:** metric `failed_with_retry` tăng cùng loại lỗi 4xx; thời gian trả lỗi 4xx lớn bất thường.
- **Cách sửa:** chỉ thử lại lỗi tạm thời đã phân loại (mục 3.1).

:::pitfall Thử lại một câu lệnh lẻ bên trong transaction đã hỏng
Khi database báo deadlock hoặc serialization failure, transaction đó đã bị huỷ. Bọc retry quanh một câu `UPDATE` bên trong method `@Transactional` sẽ chạy lại câu lệnh trên một transaction không còn dùng được. Retry phải bọc **bên ngoài** ranh giới transaction để mỗi lần thử là một transaction mới hoàn chỉnh.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi thiết kế chính sách retry.

**Chọn công thức backoff:**

| Công thức | Ưu | Nhược | Dùng khi |
|---|---|---|---|
| Cố định | Dễ hiểu | Đồng loạt | Gần như không bao giờ cho nhiều client |
| Exponential không jitter | Giảm dần áp lực | Vẫn đồng loạt | Một client duy nhất |
| Exponential + full jitter | Rải tốt nhất, ít lần gọi | Có lần chờ rất ngắn | Mặc định cho nhiều client tranh một tài nguyên |
| Exponential + jitter có sàn (equal, ± tỉ lệ) | Luôn chờ ít nhất một khoảng | Rải kém hơn full jitter | Muốn bảo đảm thời gian chờ tối thiểu |
| `Retry-After` | Theo đúng chỉ dẫn của server | Phụ thuộc server gửi | Luôn ưu tiên khi có |

**Các cơ chế giới hạn retry:**

| Cơ chế | Giới hạn điều gì |
|---|---|
| Max attempts | Số lần cho một request |
| Deadline | Thời gian cho một request |
| Một tầng thử lại | Khuếch đại theo chiều sâu |
| Retry budget | Tải thêm cho cả service theo tỉ lệ |
| Circuit breaker | Ngừng gọi hẳn khi phụ thuộc đã hỏng |

**Cây quyết định nhanh:**

```text
Lời gọi thất bại. Có thử lại không?
├─ Lỗi vĩnh viễn (4xx trừ 429, lỗi dữ liệu, bug)?          → không
├─ Kết quả không rõ (read timeout) và thao tác không idempotent, không khoá? → không
├─ Circuit breaker đang mở?                                  → không
├─ Deadline còn đủ cho khoảng chờ + một lần gọi?             → nếu không: không
├─ Retry budget còn?                                          → nếu không: không
├─ Tầng phía dưới đã thử lại rồi?                             → không
└─ Còn lại → thử lại sau Retry-After, hoặc backoff exponential có jitter, có cap
```

## 7. Góc phỏng vấn

Retry là câu hỏi tưởng dễ. Người phỏng vấn muốn nghe bạn nói về khuếch đại, idempotency và giới hạn, không chỉ "thử lại 3 lần".

:::interview "Thiết kế chính sách retry cho lời gọi giữa các microservice."
**Cấu trúc câu trả lời:**

1. Phân loại lỗi: chỉ thử lại lỗi tạm thời (kết nối, 502/503/504, 429 theo `Retry-After`); không thử lại 4xx.
2. Idempotency: read timeout chỉ thử lại với thao tác idempotent hoặc có idempotency key giữ nguyên qua các lần thử.
3. Backoff exponential có jitter và cap; ưu tiên `Retry-After`.
4. Giới hạn: số lần tối đa, deadline truyền qua các tầng, retry budget theo tỉ lệ (ví dụ 10%).
5. Chỉ một tầng thử lại; tầng trên không thử lại lỗi tầng dưới đã thử; kết hợp circuit breaker.
6. Theo dõi: tỉ lệ thành công sau khi thử lại là tín hiệu sớm.

**Điểm cộng:** tính được khuếch đại `A^L`; nhắc hedging cho đọc độ trễ thấp; retry database phải bọc ngoài transaction.

**Câu trả lời bị trừ điểm:** "dùng thư viện retry, thử lại 3 lần, mỗi lần chờ 1 giây".
:::

:::interview "Vì sao retry có thể làm một sự cố nhỏ thành sự cố lớn? Bạn chặn thế nào?"
**Trả lời:** khi phụ thuộc chậm, lỗi tăng; mọi client thử lại làm tải tăng đúng lúc phụ thuộc yếu nhất, nó chậm hơn, lỗi thêm, thử lại thêm: vòng xoáy. Nhiều tầng cùng thử lại nhân tải theo cấp số (3 lần × 4 tầng = 81). Không jitter thì các lần thử dồn thành đợt sóng. Chặn bằng: một tầng thử lại, retry budget, deadline, jitter, `Retry-After`, circuit breaker; và theo dõi lưu lượng tới phụ thuộc so với lưu lượng gốc.

**Câu trả lời bị trừ điểm:** "giảm số lần thử từ 3 xuống 2" mà không nói tới cơ chế giới hạn ở mức hệ thống.
:::

## Key takeaways

- Chỉ thử lại lỗi tạm thời theo allow-list; 4xx (trừ 429) và bug không bao giờ được thử lại.
- Timeout sau khi gửi là kết quả không rõ: chỉ thử lại khi idempotent hoặc có idempotency key giữ nguyên qua mọi lần thử.
- Dùng exponential backoff có jitter và cap; `Retry-After` của server luôn được ưu tiên.
- Retry nhân tải theo cấp số qua các tầng: chỉ một tầng thử lại, thêm retry budget theo tỉ lệ và deadline.
- Retry database bọc ngoài transaction; theo dõi tỉ lệ thành công sau thử lại như tín hiệu sớm.
