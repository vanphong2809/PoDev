---
id: art-system-design-background-jobs
slug: system-design-background-jobs
title: "Job nền và lập lịch: hàng đợi công việc, worker, thử lại và cron trên nhiều instance"
summary: "Đưa việc chậm ra khỏi request bằng job nền: trả 202 kèm trạng thái, hàng đợi trên database với SKIP LOCKED hoặc broker, lease khi worker chết, thử lại có backoff, cron không chạy trùng trên nhiều pod."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 34
tags: [background-job, job-queue, worker, skip-locked, scheduling, cron]
updatedAt: 2026-11-28
relatedQuestions: [q-system-design-51, q-system-design-52]
relatedArticles: [system-design-message-queues, system-design-idempotency]
---

Xuất báo cáo 2 triệu dòng, tạo 50.000 hoá đơn PDF cuối tháng, gửi email cho cả danh sách khách hàng, chạy đối soát lúc nửa đêm: những việc này không thể nằm trong một request HTTP. Chúng cần chạy **nền**, có thể mất vài phút tới vài giờ, phải sống sót khi một máy khởi động lại, và không được chạy hai lần khi hệ thống có nhiều instance. Bài này giải thích cách thiết kế job nền và job định kỳ, từ bảng database đơn giản tới broker, và những bẫy khiến job chạy trùng hoặc biến mất.

## 1. Tổng quan: job nền là gì và tại sao cần

Mục này trả lời: vì sao việc chậm không nên chạy trong request, job nền và job định kỳ là gì, và khi nào chọn cách nào.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow** trong một tháng:

- **Xuất báo cáo bị cắt giữa chừng.** API `GET /admin/reports/monthly` chạy trực tiếp trong request, mất 4 phút. Load balancer có timeout 60 giây nên trả 504; nhưng code vẫn chạy tiếp tới hết, chiếm một thread và một connection database. Kế toán bấm lại thêm 3 lần: 4 lần xuất song song làm database chậm cho mọi người.
- **Email chào mừng gửi trùng 3 lần.** Job `@Scheduled` gửi email cho khách mới đăng ký chạy mỗi 5 phút. Service chạy 3 pod, mỗi pod đều chạy job đó: mỗi khách nhận 3 email.
- **Hoá đơn tháng bị thiếu.** Job tạo hoá đơn chạy lúc 1 giờ sáng trên một pod; pod bị Kubernetes khởi động lại lúc 1 giờ 20 do deploy. 18.000 trên 50.000 hoá đơn chưa được tạo, và không ai biết cho tới khi khách khiếu nại.

Ba lỗi có chung gốc: công việc dài và công việc định kỳ được xử lý như một lời gọi method bình thường, gắn với **một request** hoặc **một tiến trình**, không có nơi ghi lại "việc gì cần làm, đã làm tới đâu, ai đang làm".

### 1.2 Job nền là gì

**Job nền** (background job) là một đơn vị công việc được **ghi lại** ở một nơi bền vững (bảng database, hàng đợi trong broker), rồi được một **worker** (tiến trình xử lý) lấy ra và thực hiện **tách khỏi** request đã tạo ra nó. Request chỉ nói "hãy làm việc này" và trả về ngay; việc làm diễn ra sau, có thể trên máy khác.

**Job định kỳ** (scheduled job) là job được tạo ra theo lịch (mỗi 5 phút, 1 giờ sáng mỗi ngày) thay vì theo request. Phần khó của job định kỳ không phải "chạy đúng giờ" mà là **chạy đúng một lần** khi có nhiều instance.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới tiệm giặt là. Khách mang đồ tới, nhân viên ghi **phiếu** (job), đưa khách một **số phiếu** (job id), và khách ra về ngay, không đứng chờ máy giặt chạy xong. Phiếu được treo lên bảng; thợ giặt (worker) nào rảnh thì gỡ phiếu xuống và giặt. Khách quay lại hỏi theo số phiếu để biết đồ đã xong chưa. Nếu một thợ giặt nghỉ ốm giữa chừng, phiếu vẫn còn trên bảng, thợ khác tiếp tục.

Phép so sánh đúng ở chỗ: ghi phiếu trước, làm sau, ai rảnh thì làm, phiếu không mất khi người làm vắng mặt. Nó thiếu một chi tiết: hai thợ giặt có thể cùng gỡ một phiếu nếu không có quy tắc "gỡ phiếu thì ghi tên mình lên". Đó là vấn đề "nhận việc" (claim) ở mục 3.2.

**Vị trí trong hệ thống.**

```text
 Request ──▶ API ──(1) ghi job──▶ [ Hàng đợi job: bảng DB hoặc broker ] ◀──(3) lấy job── Worker 1
   ▲          │                                                          ◀────────────── Worker 2
   │          └──(2) 202 Accepted + jobId                                       │
   │                                                                            ▼ (4) làm việc
   └──────── (5) GET /jobs/{id} → trạng thái, link kết quả ◀──── cập nhật trạng thái, lưu kết quả

 Scheduler (cron) ──theo lịch──▶ tạo job vào cùng hàng đợi (đúng một lần cho mỗi mốc giờ)
```

### 1.3 Dùng để làm gì

- **Việc chậm do người dùng yêu cầu:** xuất báo cáo, tạo file Excel, xử lý video, nhập file CSV lớn.
- **Việc phụ sau một thao tác:** gửi email, tạo hoá đơn PDF, đồng bộ sang hệ thống đối tác.
- **Việc theo lịch:** đối soát cuối ngày, gửi email nhắc giỏ hàng bỏ dở, dọn dữ liệu hết hạn, tính báo cáo tổng hợp.
- **Việc trì hoãn:** huỷ đơn chưa thanh toán sau 30 phút, gửi khảo sát 3 ngày sau khi giao hàng.
- **Việc hàng loạt chia nhỏ:** gửi 1 triệu email theo lô, mỗi lô một job, chạy song song trên nhiều worker.

### 1.4 Vì sao chọn job nền (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Chạy trong request | Đơn giản, có kết quả ngay | Bị timeout cắt, giữ thread, mất khi client ngắt | Việc dưới khoảng vài trăm mili giây |
| `@Async` / thread pool trong bộ nhớ | Không chặn request | Mất việc khi tiến trình dừng; không theo dõi, không thử lại bền | Việc phụ chấp nhận mất hiếm hoi |
| **Hàng đợi job trên database** | Không thêm hạ tầng, cùng transaction với dữ liệu, truy vấn trạng thái dễ | Tải lớn làm nặng database; phải tự viết lease, retry | Vài nghìn job mỗi phút, đã có PostgreSQL |
| **Broker (RabbitMQ, SQS, Kafka)** | Thông lượng cao, có sẵn ack, giao lại, DLQ | Thêm hệ thống; trạng thái job phải lưu riêng; khó "cùng transaction" với dữ liệu | Khối lượng lớn, nhiều loại consumer |
| Thư viện job (JobRunr, Quartz clustered, db-scheduler) | Có sẵn lease, retry, lịch, dashboard | Thêm phụ thuộc, phải hiểu cách nó dùng database | Muốn tính năng đầy đủ mà không tự viết |

**Khi nào không nên dùng job nền:**

- **Người dùng cần kết quả ngay để làm bước tiếp theo** và việc đó đủ nhanh: tính giá giỏ hàng, kiểm tra mã giảm giá. Đưa ra nền chỉ thêm độ trễ và độ phức tạp.
- **Luồng dữ liệu liên tục** (mỗi sự kiện click, mỗi thay đổi giá cần cập nhật ngay): đó là stream processing với Kafka consumer, không phải job.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Message queue](system-design-message-queues) (ack, giao lại, DLQ). Bài [Idempotency](system-design-idempotency) giúp hiểu mục 3.3, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "job là một dòng dữ liệu có vòng đời".
- **Mục 3**: vòng đời của job từ lúc tạo tới lúc xong, nhận việc bằng `SKIP LOCKED`, lease khi worker chết, thử lại có backoff, cron trên nhiều instance.
- **Mục 4**: API xuất báo cáo trả 202, bảng job và worker trên PostgreSQL, job trì hoãn, cron không trùng, job dài có checkpoint, tắt worker an toàn.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn đưa được việc chậm ra khỏi request, bảo đảm job không mất khi máy khởi động lại, và chạy job định kỳ đúng một lần trên nhiều pod.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy cho vòng đời của một job.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Job** | Một đơn vị công việc được ghi lại bền vững | "Xuất báo cáo tháng 11 cho admin 7" |
| **Worker** | Tiến trình lấy job ra và thực hiện | Pod `report-worker` |
| **Claim** (nhận việc) | Worker đánh dấu một job là của mình để không ai khác làm | `UPDATE ... SET status = 'RUNNING'` |
| **Lease** (hạn giữ việc) | Thời hạn worker được giữ job; quá hạn thì job được trả lại | `locked_until = now() + 5 phút` |
| **Visibility timeout** | Khái niệm tương đương lease của SQS: message bị ẩn trong một thời gian sau khi được nhận | 30 giây mặc định |
| **At-least-once** | Mỗi job được thực hiện ít nhất một lần, có thể nhiều hơn | Worker chết sau khi gửi email, trước khi đánh dấu xong |
| **Backoff** | Khoảng chờ tăng dần giữa các lần thử lại | 1 phút, 5 phút, 30 phút |
| **Cron expression** | Chuỗi mô tả lịch chạy | `0 0 1 * * *` (1 giờ sáng mỗi ngày, cú pháp Spring 6 trường) |
| **`SKIP LOCKED`** | Tuỳ chọn khoá của PostgreSQL/MySQL 8: bỏ qua dòng đang bị khoá thay vì chờ | Nhiều worker lấy job không đụng nhau |
| **202 Accepted** | Mã HTTP: đã nhận yêu cầu, sẽ xử lý sau | Trả kèm `Location: /jobs/123` |

**Mô hình tư duy: job là một dòng dữ liệu có vòng đời.**

```text
            claim (worker A)          xong
 READY ───────────────────▶ RUNNING ──────────▶ SUCCEEDED
   ▲                          │  │
   │ lease hết hạn            │  │ lỗi, còn lượt thử
   │ (worker A chết)          │  └────────────▶ READY (run_at = now + backoff)
   └──────────────────────────┘
                              │ lỗi, hết lượt thử
                              └────────────▶ FAILED (cần người xem)
```

Mọi câu hỏi về job đều quy về vòng đời này: ai được chuyển trạng thái nào, khi nào, và chuyện gì xảy ra nếu tiến trình chết ở giữa hai trạng thái.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: vòng đời một job từ request tới kết quả, nhiều worker nhận việc mà không đụng nhau, lease khi worker chết, thử lại có backoff, và job định kỳ trên nhiều instance.

### 3.1 Vòng đời của một job do người dùng yêu cầu

Sơ đồ dưới đây theo lần kế toán ShopNow yêu cầu xuất báo cáo tháng, từ lúc bấm nút tới lúc tải file.

```flow
title: Xuất báo cáo bằng job nền
actors: Kế toán (web), ReportAPI, Bảng jobs (PostgreSQL), ReportWorker
Kế toán (web) -> ReportAPI: POST /reports {month: 2026-11}
ReportAPI -> Bảng jobs (PostgreSQL): INSERT job READY (dedupe theo người + tháng) | Ghi lại việc cần làm trước khi trả lời.
ReportAPI --> Kế toán (web): 202 Accepted, Location: /jobs/981 | Request kết thúc trong vài chục mili giây.
ReportWorker -> Bảng jobs (PostgreSQL): claim job: READY -> RUNNING, lease 10 phút | Dùng FOR UPDATE SKIP LOCKED.
ReportWorker -> ReportWorker: đọc dữ liệu theo luồng, ghi CSV, tải lên object storage | Có thể mất vài phút; gia hạn lease định kỳ.
Kế toán (web) -> ReportAPI: GET /jobs/981 (mỗi 5 giây) | Hoặc nhận thông báo qua SSE/WebSocket.
ReportAPI --> Kế toán (web): RUNNING, 60%
ReportWorker -> Bảng jobs (PostgreSQL): SUCCEEDED, resultKey = reports/981.csv
Kế toán (web) -> ReportAPI: GET /jobs/981
ReportAPI --> Kế toán (web): SUCCEEDED + link tải có hạn | Link presigned tới object storage.
```

Các bước:

1. **Tạo job:** API kiểm tra quyền và tham số, rồi ghi job với trạng thái `READY`. Với yêu cầu dễ bị bấm lặp, dùng khoá chống trùng (ví dụ duy nhất theo `(người yêu cầu, loại, tháng, trạng thái chưa xong)`): bấm lần hai trả lại job đang có.
2. **Trả 202 Accepted** kèm id và đường dẫn trạng thái. Client không giữ kết nối.
3. **Worker nhận job** (mục 3.2) và chuyển sang `RUNNING`.
4. **Worker làm việc**, có thể cập nhật tiến độ định kỳ; kết quả lớn (file) lưu vào object storage, job chỉ giữ đường dẫn.
5. **Kết thúc**: `SUCCEEDED` kèm đường dẫn kết quả, hoặc quay về `READY` để thử lại, hoặc `FAILED`.
6. **Client biết kết quả** bằng cách hỏi định kỳ (polling), hoặc nhận thông báo đẩy (email, SSE, WebSocket).

So với chạy trong request: không còn timeout của load balancer, kế toán bấm lại không tạo thêm việc, và job còn đó dù pod API hay pod worker khởi động lại.

**Hệ quả thực tế:** việc dài hơn vài giây do người dùng yêu cầu nên theo mẫu "ghi job, trả 202, hỏi trạng thái"; giới hạn độ dài request ở tầng web không còn là vấn đề.

### 3.2 Nhiều worker nhận việc mà không đụng nhau

Có 3 worker cùng hỏi "có job nào sẵn sàng không". Nếu cả ba cùng `SELECT` ra job 981 rồi cùng `UPDATE` thành `RUNNING`, báo cáo được tạo ba lần. Có hai cách nhận việc an toàn trên database:

**Cách 1: cập nhật có điều kiện.** `UPDATE jobs SET status = 'RUNNING' WHERE id = 981 AND status = 'READY'`; worker nào nhận được "1 dòng" thì là người thắng. An toàn, nhưng các worker tranh nhau cùng một job, nhiều lần thử uổng.

**Cách 2: `FOR UPDATE SKIP LOCKED`** (PostgreSQL 9.5+, MySQL 8.0+). Các bước trong một transaction:

1. `SELECT id FROM jobs WHERE status = 'READY' AND run_at <= now() ORDER BY run_at LIMIT 10 FOR UPDATE SKIP LOCKED`: khoá tối đa 10 dòng phù hợp; dòng nào đang bị transaction khác khoá thì **bỏ qua** thay vì chờ.
2. `UPDATE` các dòng đó thành `RUNNING`, đặt `locked_until`, tăng `attempts`.
3. `COMMIT`: khoá dòng được nhả, nhưng trạng thái `RUNNING` đã được ghi, nên worker khác không chọn lại các job này.

Đã chạy thử trên PostgreSQL 16 với 10 job và hai worker chạy gần như cùng lúc, mỗi worker nhận tối đa 3 job và giữ transaction 2 giây: worker thứ nhất nhận job 1, 2, 3; worker thứ hai nhận job 4, 5, 6, không chờ và không trùng; 4 job còn lại vẫn ở `READY`.

Cần index phù hợp cho truy vấn nhận việc, ví dụ `CREATE INDEX ON jobs (run_at) WHERE status = 'READY'` (partial index chỉ gồm job sẵn sàng), để bảng có hàng triệu job đã xong không làm truy vấn chậm dần.

**Hệ quả thực tế:** với hàng đợi trên PostgreSQL, `SKIP LOCKED` cho phép thêm worker để tăng thông lượng mà không có tranh chấp; transaction nhận việc phải **ngắn** (chỉ đánh dấu), không giữ khoá trong lúc làm việc.

### 3.3 Lease: khi worker chết giữa chừng

Worker đã đánh dấu job `RUNNING` rồi bị khởi động lại (deploy, OOMKilled). Nếu không có cơ chế gì, job nằm ở `RUNNING` mãi mãi: đó là sự cố hoá đơn thiếu của ShopNow. **Lease** giải quyết:

1. Khi nhận job, worker ghi `locked_until = now() + 10 phút` (thời gian lớn hơn thời gian chạy bình thường của job).
2. Với job dài, worker **gia hạn** định kỳ (heartbeat): mỗi 2 phút cập nhật `locked_until` thêm 10 phút, chỉ khi job vẫn là của nó.
3. Một tiến trình dọn dẹp (hoặc chính truy vấn nhận việc) coi job `RUNNING` có `locked_until < now()` là **bị bỏ rơi** và đưa về `READY`. Đã chạy thử: đặt `locked_until` của job 1 về quá khứ, câu lệnh dọn dẹp trả job 1 về `READY`.
4. Worker khác nhận lại job và làm từ đầu (hoặc từ checkpoint, mục 4.5).

Hệ quả không tránh được: lease cho bảo đảm **at-least-once**. Worker A có thể đã gửi email xong rồi mới chết trước khi đánh dấu `SUCCEEDED`; worker B làm lại và gửi lần hai. Một worker chậm (GC dừng lâu, mạng treo) cũng có thể bị coi là chết trong khi vẫn đang làm. Vì vậy:

- **Job phải idempotent:** làm hai lần cho cùng kết quả như một lần. Ví dụ tạo hoá đơn kiểm tra "hoá đơn cho đơn 42 đã có chưa" bằng ràng buộc `UNIQUE (order_id)`; gửi email ghi lại "đã gửi email chào mừng cho khách X" trước hoặc cùng lúc gửi.
- **Khi đánh dấu xong, kiểm tra vẫn là người giữ job:** `UPDATE jobs SET status = 'SUCCEEDED' WHERE id = ? AND locked_by = ?`, để worker cũ chậm không ghi đè kết quả của worker mới.

Broker có cơ chế tương đương: SQS có visibility timeout, RabbitMQ giao lại message khi kết nối của consumer đóng mà chưa ack, Kafka giao lại từ offset chưa commit (bài message queue trong chủ đề này).

**Hệ quả thực tế:** mọi hệ thống job đáng tin đều là at-least-once; thiết kế job idempotent ngay từ đầu, và chọn thời hạn lease dài hơn thời gian chạy bình thường nhưng đủ ngắn để việc bị bỏ rơi được nhận lại sớm.

### 3.4 Thử lại có backoff và job hỏng

Job lỗi vì nhiều lý do, và mỗi loại cần cách xử lý khác:

| Loại lỗi | Ví dụ | Xử lý |
|---|---|---|
| Tạm thời | Dịch vụ email trả 503, timeout database | Thử lại sau một khoảng chờ |
| Vĩnh viễn do dữ liệu | Email khách sai định dạng, đơn đã bị xoá | Không thử lại; đánh dấu `FAILED` kèm lý do |
| Do code (bug) | `NullPointerException` | Thử lại vô ích tới khi sửa code; `FAILED`, cảnh báo |

Các bước khi một lần chạy lỗi tạm thời:

1. Worker bắt lỗi, phân loại.
2. Nếu `attempts < max_attempts` (ví dụ 5): đặt `status = 'READY'`, `run_at = now() + backoff(attempts)`, ghi `last_error`.
3. Backoff tăng dần, ví dụ `1 phút × 3^(attempts-1)`: 1, 3, 9, 27, 81 phút, kèm một chút ngẫu nhiên (jitter) để nhiều job lỗi cùng lúc không cùng thử lại cùng lúc.
4. Hết lượt: `status = 'FAILED'`. Job hỏng nằm lại để người xem, sửa nguyên nhân, rồi chạy lại bằng tay (tương đương dead letter queue của broker).

**Hệ quả thực tế:** luôn có giới hạn số lần thử và trạng thái `FAILED` có cảnh báo; một job lỗi do bug mà thử lại vô hạn sẽ chiếm worker và che mất các job khác.

### 3.5 Job định kỳ trên nhiều instance

`@Scheduled(cron = "0 */5 * * * *")` của Spring chạy method **trên mỗi instance** của ứng dụng. 3 pod là 3 lần chạy (sự cố email trùng). Có bốn cách để mỗi mốc lịch chỉ chạy một lần:

1. **Khoá phân tán** (ShedLock và tương tự): trước khi chạy, instance cố lấy một khoá có hạn trong database/Redis theo tên job; instance nào lấy được thì chạy, các instance khác bỏ qua lần đó. Đơn giản, phổ biến; cần chọn thời hạn khoá đúng (dài hơn thời gian chạy).
2. **Một tiến trình chuyên lập lịch**: chỉ một instance (hoặc một deployment riêng có 1 replica, hoặc instance được bầu làm leader) chạy scheduler. Đơn giản về logic; cần xử lý khi instance đó chết.
3. **Scheduler bên ngoài**: Kubernetes CronJob, cron của cloud gọi một endpoint hoặc chạy một container theo lịch. Tách lịch khỏi ứng dụng; Kubernetes CronJob có `concurrencyPolicy: Forbid` để không chạy chồng.
4. **Lịch tạo job, không tự làm việc**: mỗi instance đến giờ thì cố **chèn** một job với khoá duy nhất `(tên job, mốc giờ)`; nhờ ràng buộc `UNIQUE` và `ON CONFLICT DO NOTHING`, chỉ một lần chèn thành công. Việc thật do worker thực hiện như mọi job khác, nên có luôn lease, retry, theo dõi.

Đã chạy thử cách 4 trên PostgreSQL 16: hai lần `INSERT ... ON CONFLICT DO NOTHING RETURNING` cho cùng `('daily-report', '2026-11-29 00:00+07')`, chỉ lần đầu trả về dòng; lần thứ hai không chèn gì.

Cách 4 có một ưu điểm lớn: mốc giờ được ghi lại, nên nếu tại 0 giờ không có instance nào chạy (đang deploy), lần khởi động tiếp theo có thể phát hiện "mốc 0 giờ hôm nay chưa có job" và bù lại. Với cron trong bộ nhớ, lần chạy bị lỡ mất hẳn.

**Hệ quả thực tế:** không bao giờ để `@Scheduled` làm việc thật khi ứng dụng chạy nhiều instance mà không có cơ chế chống trùng; cách bền nhất là để lịch chỉ **tạo** job có khoá duy nhất theo mốc giờ.

## 4. Sử dụng trong thực tế

Mục này dựng hệ thống job nền cho ShopNow trên PostgreSQL và Spring Boot, sửa ba sự cố ở mục 1.1. Code dùng Java 21, Spring Boot 3.x, `JdbcClient`; các câu SQL đã chạy thử trên PostgreSQL 16.

### 4.1 Bảng job

Bối cảnh: ShopNow có vài nghìn job mỗi giờ, đã có PostgreSQL; dùng bảng job thay vì thêm broker.

```sql
CREATE TABLE jobs (
    id            bigserial PRIMARY KEY,
    type          varchar(50)  NOT NULL,                 -- 'monthly-report', 'invoice', 'welcome-email'
    payload       jsonb        NOT NULL,
    dedupe_key    varchar(200),                          -- chống tạo trùng
    status        varchar(20)  NOT NULL DEFAULT 'READY', -- READY, RUNNING, SUCCEEDED, FAILED
    run_at        timestamptz  NOT NULL DEFAULT now(),   -- chạy từ lúc này (cho job trì hoãn, backoff)
    attempts      int          NOT NULL DEFAULT 0,
    max_attempts  int          NOT NULL DEFAULT 5,
    locked_by     varchar(100),
    locked_until  timestamptz,
    progress      int,                                   -- 0–100, cho job dài
    result        jsonb,
    last_error    text,
    created_at    timestamptz  NOT NULL DEFAULT now(),
    finished_at   timestamptz
);

CREATE INDEX idx_jobs_ready ON jobs (run_at) WHERE status = 'READY';
CREATE INDEX idx_jobs_running_lease ON jobs (locked_until) WHERE status = 'RUNNING';
CREATE UNIQUE INDEX uq_jobs_dedupe_active ON jobs (dedupe_key)
    WHERE dedupe_key IS NOT NULL AND status IN ('READY', 'RUNNING');
```

Ba index đều là **partial index**: chỉ gồm các dòng cần tra. Bảng có thể chứa hàng triệu job đã xong mà truy vấn nhận việc vẫn nhanh. `uq_jobs_dedupe_active` cho phép tạo lại cùng loại báo cáo sau khi lần trước đã xong, nhưng không cho hai job cùng khoá đang chờ hoặc đang chạy.

Job đã xong được dọn định kỳ (xoá sau 30 ngày, hoặc dùng partition theo tháng rồi bỏ cả partition cũ) để bảng không phình mãi.

### 4.2 API trả 202 và trạng thái

Bối cảnh: sự cố thứ nhất. Kế toán yêu cầu báo cáo; API tạo job (hoặc trả job đang có) và trả 202.

```java
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

@RestController
class ReportJobController {
    private final JdbcClient jdbc;

    ReportJobController(JdbcClient jdbc) { this.jdbc = jdbc; }

    record JobView(long id, String status, Integer progress, String resultUrl, String error) {}

    @PostMapping("/admin/reports")
    ResponseEntity<JobView> requestReport(@RequestParam String month, @AuthenticationPrincipal AdminUser admin) {
        String dedupe = "monthly-report:" + admin.id() + ":" + month;
        Long id = jdbc.sql("""
                insert into jobs(type, payload, dedupe_key)
                values ('monthly-report', jsonb_build_object('month', :month, 'adminId', :adminId), :dedupe)
                on conflict (dedupe_key) where dedupe_key is not null and status in ('READY','RUNNING')
                do nothing
                returning id
                """)
            .param("month", month).param("adminId", admin.id()).param("dedupe", dedupe)
            .query(Long.class).optional()
            .orElseGet(() -> jdbc.sql("select id from jobs where dedupe_key = :d and status in ('READY','RUNNING')")
                    .param("d", dedupe).query(Long.class).single());     // bấm lại: trả job đang có
        return ResponseEntity.accepted().location(URI.create("/jobs/" + id)).body(view(id));
    }

    @GetMapping("/jobs/{id}")
    JobView status(@PathVariable long id) { return view(id); }        // kiểm tra quyền xem job (rút gọn)

    private JobView view(long id) { ... }
}
```

`ON CONFLICT ... DO NOTHING` với điều kiện khớp partial unique index giúp lần bấm thứ hai không tạo job mới. Giữa lúc `INSERT` không chèn được và lúc `SELECT` lại, job cũ có thể vừa xong; khi đó `single()` không tìm thấy dòng, và cách xử lý đơn giản là thử lại toàn bộ thao tác một lần.

Client hỏi trạng thái mỗi vài giây; khi `SUCCEEDED`, `resultUrl` là link tải có hạn tới object storage (xem bài upload và download trong chủ đề Spring). Với trang quản trị đang mở, có thể đẩy thông báo qua SSE thay cho polling (bài giao tiếp thời gian thực trong chủ đề này).

### 4.3 Worker nhận việc, làm việc, thử lại

Bối cảnh: một hoặc nhiều pod worker chạy vòng lặp nhận job. Phần nhận việc dùng đúng truy vấn đã chạy thử ở mục 3.2.

```java
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

class JobQueue {
    private final JdbcClient jdbc;
    private final String workerId;                            // ví dụ tên pod

    JobQueue(JdbcClient jdbc, String workerId) { this.jdbc = jdbc; this.workerId = workerId; }

    record Job(long id, String type, String payload, int attempts, int maxAttempts) {}

    @Transactional                                             // transaction ngắn: chỉ nhận việc
    List<Job> claim(int limit, Duration lease) {
        return jdbc.sql("""
                with next as (
                  select id from jobs
                  where status = 'READY' and run_at <= now()
                  order by run_at, id
                  limit :limit
                  for update skip locked)
                update jobs j
                   set status = 'RUNNING', attempts = attempts + 1,
                       locked_by = :worker, locked_until = now() + make_interval(secs => :leaseSecs)
                  from next where j.id = next.id
                returning j.id, j.type, j.payload::text as payload, j.attempts, j.max_attempts
                """)
            .param("limit", limit).param("worker", workerId).param("leaseSecs", lease.toSeconds())
            .query(Job.class).list();
    }

    void succeed(long id, String resultJson) {
        jdbc.sql("""
                update jobs set status = 'SUCCEEDED', result = cast(:r as jsonb), finished_at = now(),
                       locked_by = null, locked_until = null
                 where id = :id and locked_by = :worker            -- chỉ người đang giữ job mới được đánh dấu
                """).param("r", resultJson).param("id", id).param("worker", workerId).update();
    }

    void failOrRetry(Job job, Exception e, boolean permanent) {
        boolean giveUp = permanent || job.attempts() >= job.maxAttempts();
        long backoffSecs = (long) (60 * Math.pow(3, job.attempts() - 1) * (0.8 + Math.random() * 0.4)); // 1, 3, 9... phút ±20%
        jdbc.sql("""
                update jobs set status = :status, last_error = :err, locked_by = null, locked_until = null,
                       run_at = case when :giveUp then run_at else now() + make_interval(secs => :backoff) end,
                       finished_at = case when :giveUp then now() end
                 where id = :id and locked_by = :worker
                """)
            .param("status", giveUp ? "FAILED" : "READY").param("err", e.toString())
            .param("giveUp", giveUp).param("backoff", backoffSecs)
            .param("id", job.id()).param("worker", workerId).update();
    }
}
```

Vòng lặp worker:

```java
@Component
class JobWorker implements SmartLifecycle {
    private final JobQueue queue;
    private final Map<String, JobHandler> handlers;            // theo job.type
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private volatile boolean running;

    // constructor (rút gọn)

    @Override public void start() {
        running = true;
        Thread.ofPlatform().name("job-poller").start(this::loop);
    }

    private void loop() {
        while (running) {
            List<JobQueue.Job> jobs = queue.claim(4, Duration.ofMinutes(10));
            if (jobs.isEmpty()) { sleepQuietly(Duration.ofSeconds(2)); continue; }   // không có việc: chờ rồi hỏi lại
            for (var job : jobs) pool.submit(() -> run(job));
        }
    }

    private void run(JobQueue.Job job) {
        try {
            String result = handlers.get(job.type()).handle(job);
            queue.succeed(job.id(), result);
        } catch (PermanentJobException e) {
            queue.failOrRetry(job, e, true);
        } catch (Exception e) {
            queue.failOrRetry(job, e, false);
        }
    }

    @Override public void stop() { running = false; pool.shutdown(); awaitQuietly(pool, Duration.ofSeconds(25)); }
    @Override public boolean isRunning() { return running; }
}
```

Các quyết định:

- **Nhận tối đa bằng số thread rảnh** (4) để job không nằm chờ trong bộ nhớ của worker trong khi lease đang chạy; ở đây vòng lặp nhận 4 job mỗi lần và giao cho pool 4 thread (rút gọn; bản đầy đủ chỉ nhận khi có thread rảnh, ví dụ dùng `Semaphore`).
- **Polling mỗi 2 giây khi rảnh**: đơn giản, độ trễ tối đa 2 giây. PostgreSQL có `LISTEN/NOTIFY` để đánh thức worker ngay khi có job mới, nếu cần độ trễ thấp hơn.
- **`PermanentJobException`** cho lỗi do dữ liệu: không thử lại.
- **`stop()` chờ job đang chạy tối đa 25 giây** khi tắt pod (Kubernetes mặc định cho 30 giây trước khi giết); job chưa xong sẽ được worker khác nhận lại khi lease hết hạn.

**Cách kiểm chứng:** test tích hợp với PostgreSQL thật (Testcontainers) chạy 3 instance `JobQueue` song song trên 100 job, khẳng định mỗi job `SUCCEEDED` đúng một lần và không job nào bị nhận hai lần trong cùng một lease.

### 4.4 Job trì hoãn: huỷ đơn chưa thanh toán sau 30 phút

Bối cảnh: đơn hàng chọn chuyển khoản phải được thanh toán trong 30 phút, quá hạn thì huỷ và trả tồn kho.

Không cần scheduler riêng: tạo job với `run_at` ở tương lai ngay khi tạo đơn, **trong cùng transaction**.

```java
@Transactional
public long placeOrder(PlaceOrderCommand cmd) {
    long orderId = orders.create(cmd);
    jdbc.sql("""
            insert into jobs(type, payload, run_at, dedupe_key)
            values ('cancel-unpaid-order', jsonb_build_object('orderId', :id), now() + interval '30 minutes', :dk)
            """)
        .param("id", orderId).param("dk", "cancel-unpaid:" + orderId).update();
    return orderId;                                          // đơn và job cùng commit hoặc cùng rollback
}
```

Handler của job kiểm tra trạng thái **hiện tại** trước khi làm:

```java
class CancelUnpaidOrderHandler implements JobHandler {
    @Override
    public String handle(JobQueue.Job job) {
        long orderId = readOrderId(job.payload());
        boolean cancelled = orders.cancelIfStillUnpaid(orderId);   // UPDATE ... WHERE id = ? AND status = 'AWAITING_PAYMENT'
        return "{\"cancelled\":" + cancelled + "}";                 // đã thanh toán thì không làm gì: vẫn là thành công
    }
}
```

Vì job và đơn hàng cùng transaction, không có trường hợp đơn đã tạo mà job huỷ không tồn tại (khác với việc đặt hẹn giờ trong bộ nhớ). Vì handler dùng cập nhật có điều kiện, chạy lại hai lần hay chạy khi khách vừa thanh toán xong đều an toàn. Đây là lợi thế lớn của hàng đợi trên database so với broker: tạo job **cùng transaction** với dữ liệu nghiệp vụ mà không cần outbox.

### 4.5 Cron không trùng trên nhiều pod

Bối cảnh: sự cố thứ hai (email trùng) và thứ ba (hoá đơn thiếu). Ta dùng cách 4 ở mục 3.5: `@Scheduled` trên mọi pod chỉ **tạo** job với khoá theo mốc giờ; worker làm việc thật.

```java
import java.time.*;
import java.time.temporal.ChronoUnit;
import org.springframework.scheduling.annotation.Scheduled;

@Component
class DailyJobScheduler {
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private final JdbcClient jdbc;
    private final Clock clock;

    DailyJobScheduler(JdbcClient jdbc, Clock clock) { this.jdbc = jdbc; this.clock = clock; }

    @Scheduled(cron = "0 0 1 * * *", zone = "Asia/Ho_Chi_Minh")     // mọi pod đều gọi; chỉ một lần chèn thành công
    void createMonthlyInvoiceJob() {
        LocalDate today = LocalDate.now(clock.withZone(VN));
        if (today.getDayOfMonth() != 1) return;
        enqueueOnce("monthly-invoices", today.atStartOfDay(VN).toInstant(),
                "{\"month\":\"" + YearMonth.from(today.minusDays(1)) + "\"}");
    }

    void enqueueOnce(String jobName, Instant slot, String payload) {
        int inserted = jdbc.sql("""
                insert into scheduled_runs(job_name, scheduled_for) values (:n, :slot)
                on conflict do nothing
                """).param("n", jobName).param("slot", slot).update();
        if (inserted == 1) {
            jdbc.sql("insert into jobs(type, payload) values (:t, cast(:p as jsonb))")
                .param("t", jobName).param("p", payload).update();
        }
    }
}
```

```sql
CREATE TABLE scheduled_runs (
    job_name      varchar(100) NOT NULL,
    scheduled_for timestamptz  NOT NULL,
    PRIMARY KEY (job_name, scheduled_for)
);
```

Đặt `enqueueOnce` trong một transaction (gọi qua bean có `@Transactional`) để dòng `scheduled_runs` và job cùng commit. 3 pod cùng gọi lúc 1 giờ sáng: một pod chèn được (`inserted == 1`) và tạo job, hai pod còn lại chèn 0 dòng, không làm gì. Job tạo hoá đơn chạy trên worker, nên pod bị khởi động lại giữa chừng không làm mất việc: lease hết hạn, worker khác nhận lại.

Để job hoá đơn chạy lại an toàn (sự cố thứ ba), handler xử lý theo từng lô và mỗi hoá đơn có ràng buộc `UNIQUE (order_id)` (mục 4.6). `zone` trong `@Scheduled` cố định múi giờ của lịch, không phụ thuộc múi giờ của container (thường là UTC).

**Bù mốc bị lỡ:** khi ứng dụng khởi động, kiểm tra `scheduled_runs` của mốc gần nhất; nếu chưa có (ví dụ lúc 1 giờ không có pod nào chạy), gọi `enqueueOnce` cho mốc đó.

### 4.6 Job dài: chia lô và checkpoint

Bối cảnh: job tạo 50.000 hoá đơn tháng mất khoảng 40 phút. Chạy lại từ đầu mỗi khi bị gián đoạn là lãng phí, và lease 10 phút không đủ.

Hai kỹ thuật, có thể kết hợp:

**Chia thành nhiều job nhỏ (fan-out).** Job "tạo hoá đơn tháng" chỉ tìm danh sách đơn cần hoá đơn và tạo 50 job con, mỗi job 1.000 đơn. Các job con chạy song song trên nhiều worker, mỗi cái vài chục giây, lỗi thì chỉ lô đó thử lại.

**Checkpoint trong một job.** Job lưu tiến độ sau mỗi lô:

```java
@Override
public String handle(JobQueue.Job job) {
    long lastOrderId = readCheckpoint(job.id());             // 0 nếu mới bắt đầu
    while (true) {
        List<Long> batch = orders.idsNeedingInvoiceAfter(lastOrderId, 500);   // phân trang theo khoá
        if (batch.isEmpty()) break;
        for (long orderId : batch) invoices.createIfAbsent(orderId);           // UNIQUE(order_id): chạy lại an toàn
        lastOrderId = batch.get(batch.size() - 1);
        saveCheckpointAndExtendLease(job.id(), lastOrderId, Duration.ofMinutes(10));   // tiến độ + gia hạn lease
    }
    return "{\"lastOrderId\":" + lastOrderId + "}";
}
```

Sau mỗi lô 500 đơn, job ghi `lastOrderId` và gia hạn lease thêm 10 phút. Bị gián đoạn thì lần chạy sau tiếp tục từ lô kế tiếp. `createIfAbsent` dựa vào ràng buộc `UNIQUE (order_id)` của bảng hoá đơn: lô bị làm dở dang được làm lại mà không tạo hoá đơn trùng.

**Theo dõi:** cảnh báo khi có job `FAILED` mới, khi **tuổi của job `READY` cũ nhất** (`now() - min(run_at)`) vượt ngưỡng (worker không theo kịp hoặc đã chết), và khi số job `RUNNING` có lease hết hạn tăng (worker chết nhiều).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm job chạy trùng, chạy thiếu, hoặc biến mất mà không ai biết.

### 5.1 `@Scheduled` chạy trên mọi instance

- **Triệu chứng:** email, thông báo gửi N lần với N là số pod; báo cáo bị tạo trùng.
- **Nguyên nhân:** scheduler của Spring chạy độc lập trong mỗi tiến trình (mục 3.5).
- **Cách phát hiện:** log của job có cùng mốc thời gian trên nhiều pod; số email gửi gấp đúng số pod.
- **Cách sửa:** lịch chỉ tạo job có khoá duy nhất theo mốc giờ; hoặc khoá phân tán (ShedLock), Kubernetes CronJob với `concurrencyPolicy: Forbid`.

### 5.2 Job trong bộ nhớ biến mất khi khởi động lại

- **Triệu chứng:** việc "đã nhận" nhưng không bao giờ được làm; thường trùng thời điểm deploy hoặc pod bị OOMKilled.
- **Nguyên nhân:** dùng `@Async`, thread pool hoặc `ScheduledExecutorService` làm hàng đợi; trạng thái chỉ nằm trong bộ nhớ.
- **Cách phát hiện:** so số việc được yêu cầu với số việc hoàn thành theo ngày; đối chiếu với lịch deploy.
- **Cách sửa:** ghi job vào nơi bền vững (bảng database, broker) trước khi trả lời; worker nhận việc có lease.

### 5.3 Job không idempotent gặp at-least-once

- **Triệu chứng:** thỉnh thoảng khách nhận hai email, bị trừ hai lần điểm thưởng, có hai hoá đơn cho một đơn.
- **Nguyên nhân:** worker chết hoặc chậm sau khi làm xong nhưng trước khi đánh dấu xong; job được làm lại (mục 3.3).
- **Cách phát hiện:** tìm dữ liệu trùng (hai hoá đơn cùng `order_id`); log cho thấy cùng job chạy trên hai worker.
- **Cách sửa:** ràng buộc `UNIQUE` theo khoá nghiệp vụ, cập nhật có điều kiện, ghi nhận "đã làm" trước khi tác động ra ngoài; đánh dấu xong chỉ khi vẫn là người giữ job.

### 5.4 Job lỗi thử lại vô hạn

- **Triệu chứng:** worker luôn bận nhưng hàng đợi không giảm; log lặp lại cùng một exception hàng nghìn lần.
- **Nguyên nhân:** không giới hạn số lần thử; lỗi vĩnh viễn (dữ liệu sai, bug) được thử lại như lỗi tạm thời; không có backoff.
- **Cách phát hiện:** số `attempts` lớn bất thường; tỉ lệ lỗi theo loại job.
- **Cách sửa:** `max_attempts`, backoff có jitter, phân loại lỗi vĩnh viễn, trạng thái `FAILED` có cảnh báo và công cụ chạy lại bằng tay.

:::pitfall Transaction nhận việc giữ suốt thời gian làm việc
Đặt cả việc xử lý (gọi API, tạo PDF) bên trong transaction có `SELECT ... FOR UPDATE` giữ khoá dòng và connection trong nhiều phút. Pool connection cạn, và nếu worker chết, transaction rollback nên công việc đã làm ở ngoài (email đã gửi) không được ghi nhận. Transaction nhận việc chỉ đánh dấu `RUNNING` rồi commit ngay; việc làm diễn ra ngoài transaction đó.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn về hàng đợi job và cách chạy job định kỳ.

**Hàng đợi job:**

| Tiêu chí | Bảng database (`SKIP LOCKED`) | Broker (RabbitMQ, SQS) | Thư viện job (JobRunr, Quartz, db-scheduler) |
|---|---|---|---|
| Hạ tầng thêm | Không | Có | Không (dùng database có sẵn) |
| Tạo job cùng transaction với dữ liệu | Có | Không (cần outbox) | Có (nếu dùng cùng database) |
| Thông lượng | Vài nghìn job mỗi phút là thoải mái; rất lớn thì nặng DB | Rất cao | Tuỳ thư viện, thường dựa vào DB |
| Trạng thái, tiến độ, truy vấn | SQL trực tiếp | Phải lưu riêng | Có sẵn, thường có dashboard |
| Lease, retry, DLQ | Tự viết | Có sẵn | Có sẵn |

**Job định kỳ trên nhiều instance:**

| Cách | Ưu | Nhược |
|---|---|---|
| Khoá phân tán (ShedLock) | Dễ thêm vào `@Scheduled` sẵn có | Lần chạy bị lỡ khi không có instance nào; khoá hết hạn khi job chạy quá lâu |
| Một instance chuyên lập lịch / leader | Logic đơn giản | Phải xử lý khi instance đó chết |
| Kubernetes CronJob | Tách khỏi ứng dụng, có `concurrencyPolicy` | Mỗi lần chạy khởi động một container; lỗi phải theo dõi ở Kubernetes |
| Lịch tạo job có khoá theo mốc giờ | Đúng một lần, bù được mốc lỡ, dùng chung lease/retry | Cần hàng đợi job sẵn có |

**Cây quyết định nhanh:**

```text
Việc này có cần chạy ngoài request không?
├─ Dưới vài trăm ms, người dùng cần kết quả ngay → chạy trong request
└─ Chậm, hoặc chạy theo lịch, hoặc phụ
    ├─ Chấp nhận mất hiếm hoi, không cần theo dõi → @Async / sự kiện trong bộ nhớ
    └─ Phải chắc chắn chạy
        ├─ Vài nghìn job/phút, đã có PostgreSQL     → bảng job + SKIP LOCKED + lease (hoặc thư viện job)
        └─ Khối lượng rất lớn, nhiều consumer      → broker (+ outbox nếu cần cùng transaction)
   Theo lịch, nhiều instance                       → lịch chỉ tạo job, khoá duy nhất theo mốc giờ
   Luôn: job idempotent, giới hạn lần thử, FAILED có cảnh báo, theo dõi tuổi job cũ nhất
```

## 7. Góc phỏng vấn

Job nền xuất hiện trong nhiều bài system design (xuất báo cáo, gửi thông báo, xử lý ảnh). Người phỏng vấn muốn thấy bạn nghĩ tới việc máy chết giữa chừng và chạy trùng.

:::interview "Người dùng yêu cầu xuất báo cáo mất 5 phút. Bạn thiết kế API và phần xử lý thế nào?"
**Cấu trúc câu trả lời:**

1. API ghi job vào nơi bền vững và trả `202 Accepted` kèm id; client hỏi trạng thái hoặc nhận thông báo đẩy. Chống bấm lặp bằng khoá chống trùng.
2. Worker nhận việc an toàn khi có nhiều worker: `FOR UPDATE SKIP LOCKED` trên PostgreSQL, hoặc broker với ack.
3. Lease để job của worker chết được nhận lại; hệ quả là at-least-once nên job phải idempotent.
4. Thử lại có giới hạn và backoff; hết lượt thì `FAILED` có cảnh báo.
5. Kết quả lớn lưu ở object storage, trả link có hạn.

**Điểm cộng:** chia việc lớn thành lô hoặc checkpoint; theo dõi tuổi của job cũ nhất; tạo job cùng transaction với dữ liệu nghiệp vụ khi dùng bảng database.

**Câu trả lời bị trừ điểm:** "tăng timeout của load balancer lên 10 phút".
:::

:::interview "Một job @Scheduled chạy trên 3 pod gửi email 3 lần. Bạn sửa thế nào?"
**Trả lời:** scheduler của Spring chạy trong mỗi tiến trình. Các cách: khoá phân tán theo tên job (ShedLock), chỉ một instance chạy lịch (deployment riêng, leader election), Kubernetes CronJob với `concurrencyPolicy: Forbid`, hoặc để lịch chỉ chèn job với khoá duy nhất `(tên job, mốc giờ)` dùng `ON CONFLICT DO NOTHING` rồi worker xử lý.

**Điểm cộng:** dù chống trùng ở lịch, job vẫn phải idempotent vì worker có thể chạy lại; nêu cách bù mốc lịch bị lỡ khi không có instance nào đang chạy.

**Câu trả lời bị trừ điểm:** "chỉ chạy một pod" cho cả service.
:::

## Key takeaways

- Việc chậm do người dùng yêu cầu: ghi job bền vững, trả 202 kèm id, client hỏi trạng thái; không giữ trong request.
- Nhiều worker nhận việc bằng `FOR UPDATE SKIP LOCKED` trong transaction ngắn; không giữ khoá trong lúc làm việc.
- Lease cho job của worker chết được nhận lại; hệ quả là at-least-once, nên mọi job phải idempotent.
- Thử lại có giới hạn, backoff và jitter; lỗi vĩnh viễn và hết lượt thì `FAILED`, có cảnh báo.
- `@Scheduled` chạy trên mọi pod; để lịch chỉ tạo job với khoá duy nhất theo mốc giờ, worker làm việc thật.
- Job dài chia lô hoặc checkpoint; theo dõi tuổi job cũ nhất, số job `FAILED` và lease hết hạn.
