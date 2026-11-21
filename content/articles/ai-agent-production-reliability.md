---
id: art-ai-agent-production-reliability
slug: ai-agent-production-reliability
title: "Agent tin cậy trên production: durable execution, idempotency, human-in-the-loop và ngân sách"
summary: "Agent chạy hàng giờ, chờ người duyệt, có tác dụng phụ: lưu trạng thái để chạy tiếp sau sự cố, lease cho worker, idempotency và outbox, duyệt bất đồng bộ, deploy không làm hỏng run, ngân sách và cầu dao; so với Temporal."
topic: ai
subtopic: "Multi-agent & Production"
level: advanced
readTimeMin: 38
tags: [durable-execution, idempotency, human-in-the-loop, outbox, temporal, agent-reliability]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-31, q-ai-32]
relatedArticles: [ai-agent-planning, ai-agent-evals-observability, ai-agent-fundamentals, ai-agent-security, ai-agent-production-incidents, ai-capstone-work-orchestrator]
---

Bản demo agent chạy trong một tiến trình, trong vài chục giây, với một người ngồi trước console để gõ "y". Công việc thật của ShopNow thì khác: một run tồn đọng tuần kéo dài cả buổi sáng, chờ trưởng bộ phận duyệt hoàn tiền lúc họ họp xong, trong lúc đó service được deploy hai lần và một worker chết vì hết bộ nhớ. Nếu run chạy lại từ đầu, khách nhận hai email và có thể hai yêu cầu hoàn tiền; nếu run mất, không ai biết việc nào đã làm. Bài này áp dụng những kỹ thuật bạn đã biết từ hệ thống phân tán (trạng thái bền, idempotency, outbox, lease, saga) vào đặc thù của agent: các bước đắt, không xác định và có người chen giữa.

## 1. Tổng quan: agent tin cậy trên production là gì và tại sao cần

Mục này trả lời: điều gì hỏng khi đưa agent chạy dài lên production, durable execution là gì, và các cách hiện thực nó.

### 1.1 Vấn đề cần giải quyết

Tuần đầu tiên chạy job tồn đọng (bài 3.3) trên môi trường thật, đội **ShopNow** ghi nhận:

- **Deploy giết run**: 9 giờ 15, service được deploy; run đang ở task thứ 5/7 biến mất. Chạy lại thì planner lập kế hoạch mới, các task đầu chạy lại (tốn tiền lần hai), và một email xin lỗi được gửi lần hai cho khách.
- **Duyệt không thể làm trên console**: trưởng bộ phận duyệt từ điện thoại, sau cuộc họp kéo dài 2 giờ; trong 2 giờ đó một thread bị giữ để chờ.
- **Retry gây trùng**: lời gọi model timeout sau 60 giây nhưng thực ra đã xong ở phía nhà cung cấp; SDK retry, model gọi tool gửi email lần nữa.
- **Kafka giao lại sự kiện**: sau khi consumer rebalance, sự kiện "ticket.created" được giao hai lần, agent xử lý một ticket hai lần.
- **8 giờ sáng thứ Hai**: mọi job định kỳ của các đội cùng khởi động, vượt hạn mức của nhà cung cấp model, 429 hàng loạt.
- **Một đêm, chi phí vượt 15 lần**: một lỗi khiến agent lặp; không có ngân sách theo ngày nên không gì dừng nó.

### 1.2 Durable execution là gì

**Durable execution** (thực thi bền vững) là cách chạy một quy trình dài sao cho **trạng thái của nó được lưu bền sau mỗi bước**; khi tiến trình chết, một tiến trình khác tiếp tục **đúng từ chỗ đã dừng**, không làm lại các bước đã hoàn thành và không lặp lại tác dụng phụ đã xảy ra. Quy trình có thể **tạm dừng** hàng giờ hay hàng ngày (chờ người duyệt) mà không giữ thread hay bộ nhớ nào.

Hình dung một hồ sơ thủ tục hành chính có **sổ theo dõi**: mỗi bước xong, cán bộ ghi vào sổ (bước nào, kết quả, ai làm). Cán bộ nghỉ ốm thì người khác mở sổ và làm tiếp bước kế; hồ sơ chờ chữ ký lãnh đạo thì nằm trong khay, không ai phải đứng chờ; giấy báo đã gửi cho công dân được ghi số công văn, nên không gửi trùng. Phép so sánh đúng ở chỗ sổ là nguồn sự thật duy nhất; nó dừng ở chỗ với agent, mỗi "bước" có thể cho kết quả khác nhau nếu làm lại (không xác định), nên lưu **kết quả** của bước, không chỉ "đã làm bước này".

```text
  Scheduler / sự kiện ──► Kho trạng thái (PostgreSQL): run, task, duyệt, sự kiện, outbox
                                 ▲  │ lấy task có lease
                checkpoint mỗi   │  ▼
                bước, nguyên tử  Worker 1..N ──► LLM API, tool (idempotent)
                                 │
  Người duyệt (web, điện thoại) ─┘ ghi quyết định → run được đánh thức, chạy tiếp
  Outbox sender ──► email, tin nhắn cho khách (đúng một lần theo khoá idempotent)
```

### 1.3 Dùng để làm gì

- **Run kéo dài**: kế hoạch tuần, đối soát tháng, xử lý lô hàng nghìn ticket.
- **Chờ người**: duyệt hoàn tiền, duyệt nội dung chiến dịch, xác nhận của khách.
- **Tác dụng phụ ra ngoài**: gửi email, tạo yêu cầu hoàn tiền, cập nhật hệ thống của đối tác.
- **Chịu lỗi hạ tầng**: deploy, worker chết, nhà cung cấp model quá tải.

### 1.4 Vì sao chọn durable execution (và khi nào không)

| Cách | Chạy tiếp sau sự cố | Chờ người | Công sức | Hợp khi |
|---|---|---|---|---|
| Chạy trong bộ nhớ, đồng bộ | Không | Giữ thread | Thấp | Tác vụ ngắn (dưới một phút), không tác dụng phụ |
| **Máy trạng thái trong database + worker** | Có | Lưu và thoát | Vừa | Đã có PostgreSQL, quy trình vừa phải |
| Workflow engine (Temporal, AWS Step Functions...) | Có, sẵn | Signal, timer sẵn | Học engine, vận hành thêm hệ thống | Nhiều quy trình dài, phức tạp |
| Dịch vụ agent được quản lý | Có (theo phiên của dịch vụ) | Tuỳ dịch vụ | Thấp | Chấp nhận phụ thuộc nhà cung cấp |

**Khi nào không cần:** agent trả lời một câu hỏi trong vài giây và không có tác dụng phụ: lỗi thì người dùng hỏi lại; tốn công làm bền là không đáng. Thêm durable execution khi có ít nhất một trong ba: chạy lâu, chờ người, tác dụng phụ không được lặp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Agent lập kế hoạch](ai-agent-planning); nên biết outbox và saga ở chủ đề System Design, consumer group ở chủ đề Kafka.

- **Mục 2**: thuật ngữ.
- **Mục 3**: agent khác request thường ở đâu; mô hình trạng thái; chạy tiếp sau sự cố và lease; idempotency, outbox, bù trừ; human-in-the-loop; chạy bất đồng bộ và chống dồn tải; workflow engine; deploy an toàn; ngân sách và cầu dao; timeout nhiều tầng.
- **Mục 4**: lưu trạng thái run (lab12), mô phỏng sự cố và chạy tiếp, duyệt bất đồng bộ trong Spring Boot, schema production, worker có lease, outbox, phác thảo bằng Temporal, ngân sách và công tắc, tắt máy êm.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn đưa được hệ thống agent của bài 3.3 lên production: chịu được deploy và sự cố, duyệt bất đồng bộ, không lặp tác dụng phụ, có ngân sách và nút dừng.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Durable execution** | Quy trình lưu trạng thái mỗi bước, chạy tiếp được sau sự cố | Run tồn đọng tuần |
| **Checkpoint** | Thời điểm lưu trạng thái bền | Sau mỗi task |
| **At-least-once** | Mỗi bước chạy ít nhất một lần; có thể chạy lại | Worker chết sau khi gọi tool, trước khi ghi |
| **Idempotency key** | Khoá xác định một hành động; làm lại với cùng khoá không tạo hành động mới | `run:w47:t4:refund` |
| **Outbox** | Ghi việc cần gửi ra ngoài vào bảng cùng transaction; tiến trình khác gửi | Email cho khách |
| **Compensation (saga)** | Hành động bù cho bước không đảo ngược trực tiếp được | Huỷ yêu cầu hoàn tiền đã tạo |
| **Lease** | Quyền xử lý task có hạn; hết hạn thì worker khác nhận | 5 phút, gia hạn bằng heartbeat |
| **Human-in-the-loop** | Người duyệt, sửa, từ chối ở điểm định trước | Duyệt hoàn tiền |
| **Interrupt / resume** | Tạm dừng run chờ sự kiện, đánh thức khi có | Có quyết định duyệt |
| **Budget, kill switch** | Giới hạn chi tiêu; công tắc dừng toàn bộ | $50/ngày cho job tồn đọng |
| **Circuit breaker** | Ngắt tạm khi phụ thuộc lỗi liên tục | Nhà cung cấp trả 529 |
| **Version pinning** | Run giữ phiên bản prompt/kế hoạch lúc bắt đầu | `prompt=support.v4` |

**Mô hình tư duy:** coi mỗi run là một **máy trạng thái lưu trong database**, còn mọi tiến trình (worker, scheduler, API duyệt) là **không trạng thái**, có thể chết bất cứ lúc nào. Mọi bước phải trả lời được hai câu: "nếu tiến trình chết ngay sau bước này, ai biết và tiếp tục thế nào?" và "nếu bước này chạy hai lần, điều gì xảy ra?".

```text
                         ┌────────────────────────────┐
   tạo run ─► PLANNED ─► │ RUNNING ◄──────────────┐   │
                         │   │ task xong          │   │
                         │   ▼                    │   │
                         │ (còn task?) ── có ─────┘   │
                         │   │ cần duyệt              │
                         │   ▼                        │
                         │ PAUSED (WAITING_APPROVAL) ─┼── có quyết định ─► RUNNING
                         └───┬────────────────────────┘
                             ├─► COMPLETED
                             └─► FAILED (một phần) ─► replan / chuyển người
     Mỗi mũi tên là một ghi vào database. Tiến trình chết ở đâu cũng chạy tiếp được.
```

## 3. Cơ chế hoạt động

Mục này đi từ lý do agent cần bền hơn request thường, qua mô hình trạng thái, cách chạy tiếp sau sự cố, cách chống lặp tác dụng phụ, cách đưa người vào vòng lặp, tới vận hành: dồn tải, deploy, ngân sách, timeout.

### 3.1 Agent khác request thông thường ở đâu

| Đặc điểm | Request REST thường | Run của agent |
|---|---|---|
| Thời gian | Mili giây tới vài giây | Phút tới ngày |
| Xác định | Cùng input, cùng kết quả | Mỗi lần chạy có thể khác |
| Chi phí mỗi bước | Rất nhỏ | Từ vài xu tới vài đô la |
| Chờ con người | Không | Thường xuyên |
| Tác dụng phụ | Một, trong transaction | Nhiều, ra hệ thống ngoài |

Hệ quả: "lỗi thì chạy lại từ đầu" (đúng với request thường) là **sai** với agent: tốn tiền, cho kết quả khác, và lặp tác dụng phụ. Phải lưu **kết quả** của từng bước đã xong và chạy tiếp từ đó.

### 3.2 Mô hình trạng thái của run và task

Hai mức trạng thái:

- **Run**: `PLANNED → RUNNING → (PAUSED ↔ RUNNING) → COMPLETED | FAILED`.
- **Task**: `PENDING → RUNNING → DONE | FAILED`, cộng `WAITING_APPROVAL`, `REJECTED`, `SKIPPED` (bài 3.3).

Quy tắc ghi:

1. Mọi chuyển trạng thái ghi vào database **trước** khi coi là đã xảy ra.
2. Kết quả của task (output của agent) được lưu cùng lúc với trạng thái `DONE`, trong một lần ghi nguyên tử.
3. Mọi sự kiện (task bắt đầu, xong, thử lại, duyệt) ghi vào **nhật ký sự kiện** chỉ-nối-thêm, phục vụ audit và gỡ lỗi.
4. Kế hoạch, phiên bản prompt, phiên bản tool của run được **ghim** lúc tạo run (mục 3.8).

### 3.3 Chạy tiếp sau sự cố

Kịch bản: worker chết khi đang chạy task t5.

1. Trước khi chạy, worker **nhận** task bằng cách đặt `RUNNING` kèm **lease**: tên worker và hạn (ví dụ 5 phút).
2. Trong khi chạy, worker gia hạn lease định kỳ (**heartbeat**), ví dụ mỗi phút.
3. Worker chết: không còn heartbeat; lease hết hạn.
4. Một tiến trình dọn dẹp (hoặc chính câu truy vấn nhận việc) coi task có lease hết hạn là **chưa xong**, đưa về `PENDING`.
5. Worker khác nhận t5 và chạy lại **từ đầu task** (không phải từ đầu run): các task đã `DONE` giữ nguyên kết quả.

```flow
title: Worker chết giữa chừng, run chạy tiếp từ checkpoint
actors: Worker A, Database, Worker B, LLM API
Worker A -> Database: nhận t5: status=RUNNING, lease A đến 09:20 | Nhận việc nguyên tử: FOR UPDATE SKIP LOCKED.
Worker A -> LLM API: chạy agent của t5 (lượt 1, 2...)
Worker A -x Worker A: deploy: tiến trình bị dừng | Kết quả dở của t5 mất; t1–t4 đã DONE và lưu kết quả.
Database -> Database: 09:20 lease hết hạn, không có heartbeat → t5 về PENDING
Worker B -> Database: nhận t5: lease B đến 09:26
Worker B -> LLM API: chạy lại t5 từ đầu task, với kết quả t1–t4 từ database | Làm lại một task, không phải cả run.
Worker B -> Database: t5 DONE + output (một lần ghi nguyên tử)
Worker B -> Database: nhận t6 ...
note: Mọi tool có tác dụng phụ trong t5 phải idempotent: lần chạy của A có thể đã gọi chúng.
```

Bản chất ở đây là **at-least-once**: một task có thể chạy hơn một lần. Exactly-once cho cả task là không thể khi task gọi ra bên ngoài; ta đạt "hiệu quả như exactly-once" cho **tác dụng phụ** bằng idempotency (mục 3.4), giống cách xử lý consumer Kafka (chủ đề Kafka, bài exactly-once).

Lease dài hay ngắn: ngắn thì phát hiện worker chết nhanh nhưng dễ "cướp" nhầm task của worker còn sống mà bị chậm (GC, mạng); dài thì chậm phục hồi. Chọn lease khoảng vài lần chu kỳ heartbeat, và worker kiểm tra lease còn hiệu lực trước khi ghi kết quả (ghi có điều kiện `WHERE lease_owner = ?`).

### 3.4 Idempotency, outbox và bù trừ

Mỗi tác dụng phụ cần trả lời "chạy hai lần thì sao":

1. **Idempotency key** cho mỗi hành động, dựng từ ngữ cảnh xác định, không từ thời gian hay số ngẫu nhiên: `weekly-ops-2026-w47:t4:refund:A1029`. Tool hoàn tiền kiểm tra khoá đã có thì trả kết quả cũ (lab đã làm theo mã đơn, bài 2.1 mục 4.6). API bên ngoài thường hỗ trợ header `Idempotency-Key`.
2. **Outbox** cho thông điệp ra ngoài (email, SMS, sự kiện): tool "gửi email" **không gửi**, mà ghi một dòng vào bảng `outbox` với khoá idempotent, trong cùng transaction với việc lưu kết quả task. Một tiến trình riêng đọc outbox và gửi, đánh dấu đã gửi; gửi lại với cùng khoá không tạo email thứ hai (nhà cung cấp email hỗ trợ khoá, hoặc kiểm tra trạng thái trước khi gửi).
3. **Bù trừ (compensation)** khi hành động không đảo ngược trực tiếp được và kế hoạch sau đó bị huỷ: yêu cầu hoàn tiền đã tạo nhưng người duyệt cấp cao từ chối cả run → hành động bù là huỷ yêu cầu (vì nó mới ở trạng thái chờ duyệt). Thiết kế tool sao cho hành động có hậu quả lớn nhất (chuyển tiền) nằm **ngoài** agent, sau người duyệt, để việc bù trừ luôn còn khả thi.

Nguyên tắc chung: agent chỉ tạo **ý định** (yêu cầu chờ duyệt, email trong outbox); hệ thống xác định, có người duyệt, biến ý định thành **hành động**.

### 3.5 Human-in-the-loop

Người tham gia ở bốn dạng:

| Dạng | Người làm gì | Ví dụ |
|---|---|---|
| **Duyệt** | Đồng ý hoặc từ chối hành động | Hoàn tiền A1029 |
| **Sửa** | Sửa tham số hoặc nội dung trước khi chạy | Sửa email trước khi gửi |
| **Trả lời** | Cung cấp thông tin agent thiếu | "Khách đã nhận hàng qua bảo vệ" |
| **Tiếp quản** | Nhận cả việc, agent dừng | Khiếu nại có yếu tố pháp lý |

Cơ chế bất đồng bộ:

1. Task cần duyệt sẵn sàng: executor ghi `WAITING_APPROVAL`, tạo bản ghi duyệt (task, dữ kiện, đề xuất, hạn), gửi thông báo (web, Slack, email) kèm đường dẫn.
2. Run chuyển `PAUSED`; worker nhả task và làm việc khác. Không thread nào chờ.
3. Người duyệt mở trang duyệt: thấy đề xuất, **bằng chứng** (kết quả các task phụ thuộc: tình trạng đơn, kết luận chính sách kèm mã mục), chi phí, rủi ro; chọn duyệt, sửa, từ chối.
4. Quyết định được ghi (ai, khi nào, quyết định gì, sửa gì); sự kiện "có quyết định" đánh thức run.
5. Hết hạn mà chưa ai duyệt: áp quy tắc định trước (từ chối và chuyển người, hoặc nhắc người duyệt dự phòng); **không bao giờ** tự động đồng ý.

```flow
title: Duyệt bất đồng bộ: run tạm dừng, không giữ tài nguyên
actors: Executor, Database, Người duyệt, Worker
Executor -> Database: t4 WAITING_APPROVAL, tạo approval(A1029, 1.290.000đ, bằng chứng từ t1, t2), run PAUSED | Ghi xong mới coi là đang chờ.
Executor -> Người duyệt: thông báo: "1 yêu cầu hoàn tiền chờ duyệt" + đường dẫn | Worker được giải phóng ngay.
note: 2 giờ trôi qua; service được deploy một lần; không ảnh hưởng gì.
Người duyệt -> Database: duyệt t4 (ghi người duyệt, thời điểm) | Có thể sửa số tiền trong giới hạn.
Database -> Worker: sự kiện "approval decided" (hoặc worker quét định kỳ)
Worker -> Database: nạp run, t4 → PENDING (đã duyệt), chạy tiếp
Worker -> Database: t4 DONE, t5 sẵn sàng ... | Phạm vi duyệt áp dụng: chỉ hoàn A1029.
```

Hai bẫy con người: **mệt mỏi vì duyệt** (approval fatigue), hỏi người quá nhiều thứ thì họ bấm "đồng ý" theo phản xạ; chỉ hỏi cho hành động thật sự rủi ro, gom các yêu cầu cùng loại, và đưa bằng chứng dễ đọc. Và **thiếu bằng chứng**, hỏi "duyệt hoàn tiền A1029?" mà không kèm lý do thì người duyệt hoặc tin máy mù quáng hoặc phải tự tra lại.

### 3.6 Chạy bất đồng bộ và chống dồn tải

Run không chạy trong thread của request hay của scheduler. Mô hình:

1. Tạo run, lưu, đưa các task sẵn sàng vào **hàng đợi** (bảng task với trạng thái `PENDING` là hàng đợi đơn giản nhất; Kafka hoặc SQS khi lưu lượng lớn).
2. Một nhóm **worker** lấy task (có lease), chạy, ghi kết quả, đưa task kế tiếp vào hàng đợi.
3. Số worker và số lời gọi model đồng thời bị giới hạn bởi **bulkhead** dùng chung (bài 1.2), tính theo hạn mức của nhà cung cấp.

Chống dồn tải giờ cao điểm (8 giờ sáng thứ Hai): rải lịch các job (8:00, 8:10, 8:20) hoặc thêm độ trễ ngẫu nhiên; **ưu tiên** trong hàng đợi (ticket khách đang chờ trước, báo cáo nền sau); job nền dùng Batch API khi không cần kết quả ngay (rẻ một nửa, không chiếm hạn mức trực tuyến).

### 3.7 Workflow engine

Thay vì tự xây máy trạng thái, có thể dùng engine chuyên dụng. Mô hình của **Temporal** (phổ biến cho Java):

1. **Workflow**: code Java mô tả quy trình (lập kế hoạch, lặp qua task, chờ duyệt). Code workflow phải **xác định** (không gọi mạng, không đọc thời gian hệ thống trực tiếp, không random).
2. **Activity**: mọi thứ không xác định hoặc có tác dụng phụ (gọi LLM, gọi tool, gửi email) chạy như activity, có timeout và chính sách retry.
3. Engine ghi **lịch sử sự kiện** của workflow; khi worker chết, worker khác **phát lại** (replay) code workflow từ lịch sử, dùng kết quả activity đã lưu thay vì gọi lại, cho tới đúng điểm dừng.
4. **Signal** đưa sự kiện từ bên ngoài vào workflow (quyết định duyệt); **timer** bền cho phép chờ hàng ngày.

Vì lời gọi LLM không xác định, nó **phải** là activity: kết quả được ghi vào lịch sử, lúc phát lại dùng kết quả đã ghi. Đánh đổi của engine: học mô hình lập trình mới (ràng buộc xác định), vận hành thêm một hệ thống (hoặc dùng bản cloud), lịch sử sự kiện lớn khi kết quả LLM dài (lưu kết quả lớn ở kho ngoài, chỉ đưa tham chiếu vào lịch sử). Các lựa chọn tương tự: AWS Step Functions, các engine workflow khác, và dịch vụ agent được quản lý của nhà cung cấp model (phiên chạy bền phía nhà cung cấp).

### 3.8 Deploy không làm hỏng run đang chạy

1. **Ghim phiên bản**: run lưu phiên bản kế hoạch, prompt, định nghĩa tool lúc bắt đầu; worker mới chạy tiếp run cũ với **phiên bản cũ**. Đổi prompt giữa run khiến các task trước và sau hành xử theo hai bộ quy tắc khác nhau.
2. **Tương thích trạng thái**: trạng thái đã lưu phải đọc được bởi code mới (thêm trường có giá trị mặc định, không đổi nghĩa trường cũ), giống migration database không gián đoạn.
3. **Tắt máy êm**: worker nhận tín hiệu dừng thì không nhận task mới, chờ task đang chạy xong trong một khoảng; quá hạn thì dừng và để lease hết hạn (task chạy lại ở worker khác).
4. **Chuyển dần**: Anthropic kể họ dùng rainbow deployment cho hệ thống agent nghiên cứu, chuyển dần lưu lượng từ phiên bản cũ sang mới, để không cắt ngang các agent đang chạy. Với run dài, nghĩa là giữ worker phiên bản cũ cho tới khi các run cũ kết thúc, hoặc bảo đảm phiên bản mới chạy tiếp được run cũ.

### 3.9 Ngân sách và cầu dao

Ba tầng giới hạn, mỗi tầng chặn một kiểu sự cố:

| Tầng | Ví dụ | Chặn |
|---|---|---|
| Mỗi lượt agent | Số lượt, tiền, thời gian (bài 2.4) | Một agent lặp |
| Mỗi run | $5 cho run tồn đọng tuần | Kế hoạch phình, replan lặp |
| Toàn hệ thống theo ngày, theo đội | $200/ngày cho mọi agent CSKH | Lỗi lan rộng, tấn công làm tốn tiền |

Khi chạm ngân sách run: tạm dừng run, báo người. Khi chạm ngân sách ngày: **cầu dao** tắt agent mới, các run đang chạy dừng ở checkpoint kế tiếp. Ngoài ra, cầu dao theo **sức khoẻ phụ thuộc**: nhà cung cấp trả lỗi quá tải liên tục, hoặc order-service sập, thì tạm dừng nhận task mới thay vì để mọi task thất bại và kích hoạt replan. Và một **công tắc tay** (cờ cấu hình) để đội trực tắt toàn bộ agent trong vài giây.

### 3.10 Timeout nhiều tầng

| Tầng | Ví dụ | Khi hết |
|---|---|---|
| Lời gọi model | 60 giây | SDK retry (một tầng), rồi lỗi tạm thời |
| Lời gọi tool | 10 giây | Trả `tool_result` lỗi để model xử lý |
| Một lượt chạy agent của task | 5 phút | Task thử lại hoặc thất bại |
| Chờ duyệt | 24 giờ làm việc | Từ chối và chuyển người, hoặc nhắc người dự phòng |
| Cả run | 1 ngày | Dừng, báo người, giữ trạng thái |

Mỗi timeout có một hành động rõ ràng khi hết. Timeout không có hành động là timeout chỉ dời sự cố đi chỗ khác.

## 4. Sử dụng trong thực tế

Mục này làm bền hệ thống kế hoạch của bài 3.3: lưu trạng thái (lab12), mô phỏng sự cố và chạy tiếp, duyệt bất đồng bộ; rồi thiết kế bản production với PostgreSQL, worker có lease, outbox, phác thảo bằng Temporal, ngân sách và tắt máy êm.

### 4.1 Lưu trạng thái run nguyên tử

`RunStore` lưu toàn bộ run (kế hoạch, trạng thái task, quyết định duyệt, nhật ký) thành JSON; ghi ra file tạm rồi đổi tên nguyên tử để không bao giờ để lại file hỏng nửa chừng:

```java
public static final class RunState {
    public String runId;
    public String goal;
    public String inputs;
    public Plan plan;                                         // kế hoạch được ghim lúc tạo run
    public Map<String, TaskState> states = new LinkedHashMap<>();
    public Map<String, String> decisions = new LinkedHashMap<>(); // taskId → "yes" | "no"
    public String status = "CREATED";
    public List<String> events = new ArrayList<>();
}

public synchronized void save(RunState run) {
    Path target = dir.resolve(run.runId + ".json");
    Path tmp = dir.resolve(run.runId + ".json.tmp");
    JSON.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), run);
    Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
}
```

`PlanExecutor` của bài 3.3 không phải sửa: lab12 truyền vào `Hooks` mà `checkpoint` gọi `STORE.save(run)` và `approval` đọc quyết định từ `run.decisions`, trả `PENDING` khi chưa có. Đây là lợi ích của việc giữ trạng thái là dữ liệu thuần và tách hook từ đầu.

### 4.2 Mô phỏng sự cố và chạy tiếp

`DurableOpsRunner` có bốn lệnh: `start`, `status`, `approve`, `resume`. Mã run theo tuần ISO và múi giờ Việt Nam, nên `start` hai lần trong cùng tuần chạy tiếp run cũ thay vì lập kế hoạch lần hai. Biến môi trường `CRASH_AFTER` làm tiến trình tự chết **ngay sau checkpoint** của một task:

```java
public void checkpoint(Map<String, TaskState> states) {
    STORE.save(run);
    if (crashAfter != null && states.containsKey(crashAfter)
            && states.get(crashAfter).status == Status.DONE) {
        System.out.println("  !!! mô phỏng sự cố: tiến trình chết sau checkpoint của " + crashAfter);
        Runtime.getRuntime().halt(1);                         // chết đột ngột, không chạy finally hay hook
    }
}
```

Trình tự thử (rút gọn, minh hoạ):

```text
$ CRASH_AFTER=t2 mvn -q exec:java -Dexec.mainClass=...lab12.DurableOpsRunner -Dexec.args="start"
  ▶ t1 ORDER_ANALYST ... ▶ t2 POLICY_EXPERT ...
  ✔ t1 đạt  ✔ t2 đạt
  !!! mô phỏng sự cố: tiến trình chết sau checkpoint của t2

$ mvn -q exec:java ... -Dexec.args="resume weekly-ops-2026-w47"
  ▶ t3 REFUND_OPS?  → chờ duyệt          (t1, t2 không chạy lại: đã DONE trong file)
Run weekly-ops-2026-w47 — PAUSED
Chờ duyệt: approve weekly-ops-2026-w47 t3 yes|no

$ mvn ... -Dexec.args="approve weekly-ops-2026-w47 t3 yes"
$ mvn ... -Dexec.args="resume weekly-ops-2026-w47"
  ▶ t3 ... ✔ t3 đạt  ▶ t4 ... ▶ t5 ... ▶ t6 ... ▶ t7 ...
Run weekly-ops-2026-w47 — COMPLETED
```

Ba điều cần thấy: task đã `DONE` không chạy lại sau sự cố; run **tạm dừng và thoát** khi chờ duyệt; người duyệt ghi quyết định ở một lệnh riêng (một tiến trình khác, lúc nào cũng được). Giới hạn của bản file: một tiến trình mỗi run (không có lease); task đang chạy dở lúc chết sẽ chạy lại từ đầu task, nên tool có tác dụng phụ phải idempotent (tool hoàn tiền của lab đã idempotent theo mã đơn).

### 4.3 Duyệt bất đồng bộ trong Spring Boot

Bản production thay lệnh `approve` bằng API và giao diện. Controller ghi quyết định, kiểm tra quyền và trạng thái, rồi đánh thức run:

```java
@RestController
@RequestMapping("/api/approvals")
public class ApprovalController {
    private final ApprovalRepository approvals;
    private final RunWakeup wakeup;                  // đẩy run vào hàng đợi worker

    public ApprovalController(ApprovalRepository approvals, RunWakeup wakeup) {
        this.approvals = approvals;
        this.wakeup = wakeup;
    }

    public record Decision(boolean approve, Long amountVnd, String comment) {}

    @PostMapping("/{id}/decision")
    @PreAuthorize("hasRole('REFUND_APPROVER')")
    public ResponseEntity<Void> decide(@PathVariable long id, @RequestBody Decision d, Principal who) {
        Approval a = approvals.findPending(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "Yêu cầu không còn chờ duyệt"));           // đã duyệt, hết hạn, hoặc run bị huỷ
        if (d.amountVnd() != null && d.amountVnd() > a.proposedAmountVnd()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Chỉ được giảm số tiền, không tăng");
        }
        approvals.decide(id, d.approve(), d.amountVnd(), d.comment(), who.getName());   // UPDATE ... WHERE status='PENDING'
        wakeup.enqueue(a.runId());
        return ResponseEntity.noContent().build();
    }
}
```

Điểm quyết định: quyền duyệt theo vai (`REFUND_APPROVER`); chỉ duyệt được yêu cầu còn `PENDING` (cập nhật có điều kiện, chống hai người duyệt cùng lúc); người duyệt chỉ được **giảm** số tiền (sửa trong giới hạn an toàn); mọi quyết định lưu người duyệt và bình luận. Trang duyệt hiển thị bằng chứng từ kết quả các task phụ thuộc, không chỉ đề xuất. Một job quét các yêu cầu quá hạn: từ chối và chuyển nhân viên, không tự đồng ý.

### 4.4 Schema production

Máy trạng thái trong PostgreSQL:

```sql
CREATE TABLE agent_run (
    id            text PRIMARY KEY,                 -- weekly-ops-2026-w47 (idempotent theo kỳ)
    kind          text NOT NULL,
    status        text NOT NULL,                    -- PLANNED|RUNNING|PAUSED|COMPLETED|FAILED|CANCELLED
    plan          jsonb NOT NULL,
    prompt_version text NOT NULL,                   -- ghim phiên bản lúc tạo run
    budget_usd    numeric(10,2) NOT NULL,
    spent_usd     numeric(10,4) NOT NULL DEFAULT 0,
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE agent_task (
    run_id      text REFERENCES agent_run(id),
    task_id     text,
    status      text NOT NULL,                      -- PENDING|RUNNING|WAITING_APPROVAL|DONE|FAILED|REJECTED|SKIPPED
    attempts    int  NOT NULL DEFAULT 0,
    output      text,
    note        text,
    lease_owner text,
    lease_until timestamptz,
    PRIMARY KEY (run_id, task_id)
);
CREATE TABLE approval (
    id bigserial PRIMARY KEY, run_id text, task_id text, proposal jsonb, evidence jsonb,
    status text NOT NULL DEFAULT 'PENDING', decided_by text, decided_at timestamptz, expires_at timestamptz
);
CREATE TABLE agent_event (id bigserial PRIMARY KEY, run_id text, at timestamptz DEFAULT now(), type text, data jsonb);
CREATE TABLE outbox (
    idempotency_key text PRIMARY KEY, kind text, payload jsonb, status text DEFAULT 'NEW', sent_at timestamptz
);
```

`plan` dạng `jsonb` lưu nguyên kế hoạch đã duyệt; `prompt_version` ghim phiên bản; `spent_usd` cộng dồn chi phí để kiểm tra ngân sách run; `outbox.idempotency_key` là khoá chính, nên ghi trùng một thông điệp bị database từ chối.

### 4.5 Worker nhận task với lease

Nhận một task sẵn sàng, nguyên tử, không tranh chấp giữa nhiều worker, bằng `FOR UPDATE SKIP LOCKED`:

```sql
UPDATE agent_task t
SET status = 'RUNNING', attempts = attempts + 1,
    lease_owner = :worker, lease_until = now() + interval '5 minutes'
WHERE (t.run_id, t.task_id) = (
    SELECT run_id, task_id FROM agent_task
    WHERE status = 'PENDING'
       OR (status = 'RUNNING' AND lease_until < now())     -- worker trước đã chết
    ORDER BY run_id, task_id
    FOR UPDATE SKIP LOCKED
    LIMIT 1)
RETURNING t.*;
```

Worker gia hạn lease mỗi phút (`UPDATE ... SET lease_until = now() + interval '5 minutes' WHERE lease_owner = :worker`); khi xong, ghi kết quả **có điều kiện**:

```sql
UPDATE agent_task SET status = 'DONE', output = :output, lease_owner = NULL, lease_until = NULL
WHERE run_id = :run AND task_id = :task AND lease_owner = :worker;   -- 0 dòng: mất lease, bỏ kết quả
```

Nếu worker bị chậm (GC dài) và lease đã bị worker khác nhận, câu ghi cập nhật 0 dòng: kết quả của worker chậm bị bỏ, tránh hai kết quả ghi đè nhau. Trong cùng transaction với ghi `DONE`, ghi các dòng outbox của task và sự kiện vào `agent_event`.

Đây là cùng kỹ thuật hàng đợi trên PostgreSQL quen thuộc (chủ đề Database, bài khoá); điều mới là "đơn vị việc" là một lần chạy agent tốn tiền, nên **phải** ghi kết quả trước khi coi là xong và **phải** có idempotency cho tác dụng phụ.

### 4.6 Outbox cho thông điệp gửi khách

Tool "gửi trả lời cho khách" của agent không gửi gì; nó ghi outbox với khoá idempotent theo run, task và khách:

```java
public String sendReply(String runId, String taskId, String ticketId, String body) {
    String key = runId + ":" + taskId + ":reply:" + ticketId;
    int inserted = jdbc.update("""
            INSERT INTO outbox(idempotency_key, kind, payload) VALUES (?, 'customer_reply', ?::jsonb)
            ON CONFLICT (idempotency_key) DO NOTHING""",
            key, Json.write(Map.of("ticketId", ticketId, "body", body)));
    return inserted == 1 ? "Đã xếp lịch gửi trả lời cho ticket " + ticketId
                         : "Trả lời cho ticket " + ticketId + " đã được xếp lịch trước đó";   // chạy lại: không gửi trùng
}
```

Một `OutboxSender` riêng (scheduler nhỏ hoặc CDC) đọc dòng `NEW`, gửi qua kênh thật kèm khoá idempotent, đánh dấu `SENT`. Lợi ích kép: agent chạy lại không gửi trùng; và có một chỗ để chặn (kiểm tra nội dung lần cuối, giờ gửi hợp lý, cho người xem trước khi gửi nếu cần).

### 4.7 Phác thảo bằng Temporal

Cùng quy trình viết bằng Temporal Java SDK (rút gọn; tên lớp `Plan`, `TaskResult` là của bạn):

```java
@WorkflowInterface
public interface WeeklyOpsWorkflow {
    @WorkflowMethod String run(String runId, String inputs);
    @SignalMethod void decide(String taskId, boolean approve);
}

@ActivityInterface
public interface AgentActivities {
    Plan plan(String goal, String inputs);                 // gọi LLM: activity
    TaskResult runTask(String runId, PlanTask task, Map<String, String> depOutputs);   // agent + tool: activity
}

public class WeeklyOpsWorkflowImpl implements WeeklyOpsWorkflow {
    private final Map<String, Boolean> decisions = new HashMap<>();
    private final AgentActivities acts = Workflow.newActivityStub(AgentActivities.class,
            ActivityOptions.newBuilder()
                    .setStartToCloseTimeout(Duration.ofMinutes(5))
                    .setRetryOptions(RetryOptions.newBuilder().setMaximumAttempts(3).build())
                    .build());

    @Override
    public void decide(String taskId, boolean approve) { decisions.put(taskId, approve); }

    @Override
    public String run(String runId, String inputs) {
        Plan plan = acts.plan(GOAL, inputs);              // kết quả được ghi vào lịch sử, không gọi lại khi replay
        for (PlanTask t : topologicalOrder(plan)) {       // code workflow: xác định
            if (t.requiresApproval()) {
                Workflow.await(Duration.ofHours(24), () -> decisions.containsKey(t.id()));   // chờ signal, bền
                if (!decisions.getOrDefault(t.id(), false)) continue;                       // từ chối hoặc hết hạn
            }
            results.put(t.id(), acts.runTask(runId, t, outputsOf(t.dependsOn())));
        }
        return report();
    }
}
```

So với tự xây: engine lo lưu lịch sử, phát lại, timer bền, signal, retry activity; bạn viết quy trình như code tuần tự. Đổi lại: mọi gọi LLM và tool phải nằm trong activity (code workflow gọi trực tiếp là lỗi xác định), output lớn nên lưu ngoài và truyền tham chiếu, và bạn vận hành thêm Temporal. Bản trên chạy tuần tự cho dễ đọc; chạy song song các task độc lập dùng `Async.function` và `Promise` của SDK.

### 4.8 Ngân sách và công tắc

Kiểm tra ngân sách trước mỗi task bằng database (dùng chung cho mọi worker):

```java
public boolean reserve(String runId, double estimateUsd) {
    int ok = jdbc.update("""
            UPDATE agent_run SET spent_usd = spent_usd + ?
            WHERE id = ? AND spent_usd + ? <= budget_usd""", estimateUsd, runId, estimateUsd);
    return ok == 1;             // hết ngân sách run: không chạy task, chuyển run sang PAUSED và báo người
}
```

Sau khi task xong, điều chỉnh `spent_usd` theo chi phí thật (từ `CostMeter`). Ngân sách ngày cho cả hệ thống dùng một bảng đếm theo ngày tương tự. Công tắc tay là một cờ cấu hình đọc trước mỗi lần nhận task (`agents.enabled=false` thì worker không nhận việc mới); cờ đặt trong hệ thống cấu hình động để đổi không cần deploy.

### 4.9 Tắt máy êm

Cấu hình Spring Boot cho phép worker hoàn thành việc đang làm khi bị dừng:

```yaml
server:
  shutdown: graceful
spring:
  lifecycle:
    timeout-per-shutdown-phase: 120s
```

Trong worker, lắng nghe sự kiện dừng: ngừng nhận task mới ngay, chờ task đang chạy tới hết thời hạn; quá hạn thì thoát, lease hết hạn và task được worker khác nhận. Trên Kubernetes, `terminationGracePeriodSeconds` phải lớn hơn thời gian chờ này (chủ đề DevOps, bài zero-downtime). Với task dài hơn thời hạn tắt máy, chia nhỏ task hoặc chấp nhận chạy lại (task idempotent).

### 4.10 Thực hành

**Lab 12** (gói `com.shopnow.ai.lab12`):

1. Chạy `start` với `CRASH_AFTER=t2`; rồi `status`; rồi `resume`. Xác nhận t1, t2 không chạy lại; mở `target/runs/<runId>.json` xem trạng thái và nhật ký.
2. Khi run `PAUSED`, chạy `approve ... no` rồi `resume`; quan sát task bị từ chối và task phụ thuộc bị bỏ qua.
3. Chạy `start` lần nữa trong cùng tuần; xác nhận không tạo run thứ hai.
4. Đặt `CRASH_AFTER` là task REFUND_OPS; sau khi resume, kiểm tra chỉ có một yêu cầu hoàn tiền (idempotent). Giải thích vì sao an toàn ngay cả khi task chạy lại.
5. Thiết kế (trên giấy hoặc code) bảng `agent_task` với lease như mục 4.5; viết câu SQL nhận việc và ghi kết quả có điều kiện; giải thích điều gì xảy ra khi worker chậm bị mất lease.
6. Thêm ngân sách run vào `RunState` và kiểm tra trước mỗi đợt task; khi vượt, chuyển run sang `PAUSED`.

**Hoàn thành khi:** run của bạn sống sót qua sự cố mà không làm lại task đã xong, tạm dừng khi chờ duyệt và chạy tiếp khi có quyết định, không tạo run trùng trong một kỳ, không lặp tác dụng phụ khi task chạy lại, và dừng khi hết ngân sách.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây là những gì xảy ra khi mang tư duy "request thường" vào agent chạy dài.

### 5.1 Chạy lại từ đầu sau deploy

**Triệu chứng:** sau mỗi lần deploy, một số khách nhận email trùng; chi phí agent tăng vọt vào ngày có nhiều deploy.

**Nguyên nhân:** run giữ trạng thái trong bộ nhớ; khởi động lại thì scheduler hoặc consumer chạy lại toàn bộ run; tool gửi email gửi thẳng, không idempotent.

**Cách phát hiện:** đếm email theo (ticket, kỳ); tương quan chi phí với thời điểm deploy.

**Cách sửa:** trạng thái run trong database, checkpoint sau mỗi task; outbox có khoá idempotent; run theo kỳ có mã cố định.

### 5.2 Retry sau timeout làm lặp tác dụng phụ

**Triệu chứng:** một yêu cầu hoàn tiền xuất hiện hai lần với hai mã khác nhau.

**Nguyên nhân:** lời gọi tool tạo hoàn tiền tới refund-service bị timeout ở phía client nhưng thực ra đã thành công; client retry; refund-service sinh mã mới mỗi lần.

**Cách phát hiện:** đối soát yêu cầu hoàn tiền theo đơn trong khoảng thời gian ngắn.

**Cách sửa:** khoá idempotent gửi kèm mọi lời gọi có tác dụng phụ (header `Idempotency-Key`), service phía sau lưu khoá và trả kết quả cũ; giữ quy tắc một tầng retry.

:::pitfall Timeout không có nghĩa là thất bại
Khi lời gọi có tác dụng phụ bị timeout, bạn không biết nó đã xảy ra hay chưa. Chỉ có hai cách an toàn: hành động idempotent theo khoá (thử lại thoải mái), hoặc kiểm tra trạng thái trước khi thử lại. Không có cách thứ ba.
:::

### 5.3 Duyệt theo phản xạ

**Triệu chứng:** tỉ lệ duyệt 99,6%; một đợt kiểm toán phát hiện 12 yêu cầu hoàn tiền không đủ căn cứ đã được duyệt trong vài giây.

**Nguyên nhân:** hỏi duyệt cho mọi hành động, kể cả rủi ro thấp; trang duyệt chỉ có "Hoàn 1.290.000đ cho A1029? Đồng ý / Từ chối", không có bằng chứng.

**Cách phát hiện:** thời gian từ lúc mở tới lúc duyệt; tỉ lệ duyệt quá cao; kiểm toán mẫu.

**Cách sửa:** chỉ hỏi cho hành động rủi ro (theo số tiền, theo loại); trang duyệt có bằng chứng và điểm cần chú ý; gom yêu cầu cùng loại; kiểm toán mẫu định kỳ; maker-checker bằng agent trước người (bài 3.2).

### 5.4 Task kẹt ở RUNNING mãi mãi

**Triệu chứng:** dashboard có run "RUNNING" từ ba ngày trước; không ai làm gì.

**Nguyên nhân:** worker chết sau khi đặt `RUNNING`; không có lease nên không ai nhận lại.

**Cách phát hiện:** cảnh báo task `RUNNING` quá thời gian tối đa của một task.

**Cách sửa:** lease có hạn và heartbeat; câu nhận việc coi lease hết hạn là chưa xong; ghi kết quả có điều kiện theo người giữ lease.

### 5.5 Đổi prompt giữa run

**Triệu chứng:** báo cáo tuần có nửa đầu theo định dạng cũ, nửa sau theo định dạng mới; một task kiểm chứng thất bại vì tiêu chí của kế hoạch cũ không khớp hành vi của prompt mới.

**Nguyên nhân:** deploy prompt mới trong lúc run đang chạy; worker mới dùng prompt mới cho các task còn lại.

**Cách phát hiện:** so phiên bản prompt trong log của các task cùng run.

**Cách sửa:** ghim phiên bản prompt và tool vào run lúc tạo; giữ prompt cũ khả dụng cho tới khi các run cũ kết thúc.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp chọn mức đầu tư cho độ tin cậy.

| Lựa chọn | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| File/JSON như lab | Hiểu cơ chế, không hạ tầng | Một tiến trình, không lease, không truy vấn | Học, công cụ nội bộ nhỏ |
| **PostgreSQL + worker + outbox** | Dùng hạ tầng sẵn có, truy vấn và audit dễ | Tự viết máy trạng thái, lease, dọn dẹp | Đa số hệ thống agent của doanh nghiệp |
| Temporal / engine workflow | Phát lại, signal, timer, retry có sẵn | Học mô hình xác định, vận hành thêm | Nhiều quy trình dài, phức tạp, nhiều đội |
| Dịch vụ agent được quản lý | Ít vận hành nhất | Phụ thuộc nhà cung cấp, kiểm soát ít hơn | Không muốn vận hành harness |

| Quyết định | Khi nào |
|---|---|
| **Bắt buộc** | Idempotency cho mọi tác dụng phụ; ngân sách; timeout có hành động |
| **Cần** durable execution | Chạy quá vài phút, chờ người, hoặc nhiều tác dụng phụ |
| **Không cần** | Agent trả lời nhanh, chỉ đọc, lỗi thì người dùng thử lại |

## 7. Vận hành production

Mục này liệt kê những gì cần quan sát cho các run chạy dài.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Run theo trạng thái, tuổi run đang chạy | Phát hiện run kẹt | RUNNING > 2 giờ, PAUSED > 1 ngày |
| Task có lease hết hạn, số lần chạy lại | Worker chết, task quá dài | Tăng đột biến |
| Thời gian chờ duyệt, tỉ lệ duyệt, thời gian xem trước khi duyệt | Nút thắt và chất lượng duyệt | Duyệt < 5 giây thường xuyên |
| Outbox: dòng NEW lâu, lỗi gửi | Khách không nhận được tin | NEW > 15 phút |
| Chi phí theo run, theo ngày so với ngân sách | Kiểm soát chi phí | > 80% ngân sách ngày |
| Trùng khoá idempotent bị chặn | Dấu hiệu chạy lại | Theo dõi xu hướng |

Checklist:

- Trạng thái run và task trong database; checkpoint sau mỗi task; nhật ký sự kiện chỉ-nối-thêm.
- Lease và heartbeat; ghi kết quả có điều kiện; dọn dẹp lease hết hạn.
- Mọi tác dụng phụ có khoá idempotent; thông điệp ra ngoài qua outbox.
- Duyệt bất đồng bộ có bằng chứng, quyền, hạn, audit; hết hạn thì từ chối.
- Ghim phiên bản prompt, tool, kế hoạch vào run; tắt máy êm; tương thích trạng thái khi deploy.
- Ngân sách theo lượt, run, ngày; cầu dao theo sức khoẻ phụ thuộc; công tắc tay.

## 8. Góc phỏng vấn

Câu hỏi độ tin cậy của agent là nơi kinh nghiệm hệ thống phân tán của kỹ sư backend được đánh giá cao nhất.

:::interview "Làm agent chạy tin cậy trên production thế nào?"
**Trả lời tốt:** coi mỗi run là máy trạng thái trong database, mọi tiến trình không trạng thái. Kế hoạch, trạng thái và kết quả từng task được lưu sau mỗi bước, nên tiến trình chết thì worker khác chạy tiếp từ task chưa xong, không chạy lại cả run (gọi LLM tốn tiền và không xác định). Worker nhận task bằng `FOR UPDATE SKIP LOCKED` với lease và heartbeat, ghi kết quả có điều kiện theo người giữ lease. Thực thi là at-least-once nên mọi tác dụng phụ có khoá idempotent, thông điệp ra ngoài qua outbox; hành động lớn nhất (chuyển tiền) nằm ngoài agent sau người duyệt. Duyệt là bất đồng bộ: run tạm dừng và thoát, người duyệt có bằng chứng, quyết định đánh thức run. Ghim phiên bản prompt và kế hoạch vào run, tắt máy êm khi deploy. Ngân sách theo lượt, run và ngày, cầu dao, công tắc tay; timeout nhiều tầng có hành động rõ. Khi quy trình nhiều và phức tạp, cân nhắc Temporal: gọi LLM và tool là activity, duyệt là signal.

**Bị trừ điểm:** "thêm retry"; giữ thread chờ người duyệt; không nhắc idempotency; chạy lại từ đầu khi lỗi.
:::

:::interview "Thiết kế human-in-the-loop cho agent thế nào?"
**Trả lời tốt:** xác định điểm cần người theo rủi ro và khả năng đảo ngược, không hỏi cho mọi thứ để tránh duyệt theo phản xạ. Bốn dạng: duyệt, sửa trong giới hạn, trả lời câu hỏi, tiếp quản. Cơ chế bất đồng bộ: ghi trạng thái chờ duyệt và bản ghi duyệt có đề xuất, bằng chứng, hạn; gửi thông báo; run tạm dừng không giữ tài nguyên; quyết định ghi người, thời điểm, nội dung sửa, rồi đánh thức run. Duyệt có phạm vi (chỉ hành động đã duyệt, kiểm tra trong code thực thi tool); quyền duyệt theo vai; cập nhật có điều kiện chống hai người duyệt; hết hạn thì từ chối và chuyển người, không bao giờ tự đồng ý. Đo thời gian chờ, tỉ lệ duyệt, thời gian xem trước khi duyệt, và kiểm toán mẫu.

**Bị trừ điểm:** "hiện popup xác nhận"; người duyệt không thấy bằng chứng; tự động đồng ý khi quá hạn.
:::

## Key takeaways

- Mỗi run là máy trạng thái trong database; checkpoint sau mỗi task để chạy tiếp từ chỗ dừng, không chạy lại cả run.
- Thực thi là at-least-once: mọi tác dụng phụ có khoá idempotent, thông điệp ra ngoài qua outbox, chuyển tiền nằm ngoài agent.
- Worker nhận việc bằng lease và heartbeat, ghi kết quả có điều kiện; task kẹt được nhận lại khi lease hết hạn.
- Duyệt bất đồng bộ có bằng chứng, phạm vi, quyền, hạn; run tạm dừng không giữ tài nguyên; quá hạn thì từ chối.
- Ghim phiên bản prompt và kế hoạch vào run; ngân sách theo lượt, run, ngày; cầu dao và công tắc tay.
