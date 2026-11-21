---
id: art-ai-capstone-work-orchestrator
slug: ai-capstone-work-orchestrator
title: "Capstone: ShopNow AI Work Orchestrator, hệ thống multi-agent tự xử lý công việc theo kế hoạch"
summary: "Ghép mọi thứ của lộ trình thành một hệ thống chạy được: kế hoạch mẫu, worker chuyên trách, code kiểm tra quyết định, duyệt bất đồng bộ, chạy tiếp sau sự cố, outbox, gateway, trace; và lộ trình đưa lên production."
topic: ai
subtopic: "Production & Nền tảng"
level: expert
readTimeMin: 39
tags: [capstone, multi-agent, orchestration, human-in-the-loop, durable-execution, go-live]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-41, q-ai-42]
relatedArticles: [ai-agent-planning, ai-multi-agent-architecture, ai-agent-production-reliability, ai-agent-platform, ai-agent-production-incidents]
---

Đây là bài cuối của lộ trình AI: ghép mọi khối đã học thành **ShopNow AI Work Orchestrator**, một hệ thống multi-agent nhận một lô công việc hằng tuần, chia việc cho các agent chuyên trách theo một kế hoạch đã được review từ trước, dừng chờ người duyệt ở những bước có tác dụng tài chính, sống sót qua sự cố, không bao giờ gửi trùng một thư, không tiêu quá ngân sách, và cuối cùng nộp một báo cáo mà số liệu do code đếm. Bài đi qua kiến trúc, từng quyết định thiết kế và lý do, cách chạy thử từng tình huống (duyệt, từ chối, sự cố, tắt khẩn cấp, hết ngân sách), rồi lộ trình đưa một hệ thống như vậy từ prototype lên production với tiêu chí go-live cụ thể.

## 1. Tổng quan: capstone giải quyết bài toán gì

Mục này trả lời: công việc nào được tự động hoá, hệ thống gồm những gì, vì sao thiết kế như vậy, và khi nào không nên làm theo cách này.

### 1.1 Vấn đề cần giải quyết

Mỗi sáng thứ Hai, bộ phận CSKH của **ShopNow** xử lý **lô ticket tồn đọng**: các ticket mở quá 48 giờ chưa ai giải quyết dứt điểm. Mỗi ticket cần cùng một quy trình:

1. Tra tình trạng đơn và vận chuyển.
2. Tìm mục chính sách áp dụng (giao trễ, đã giao chưa nhận, đổi trả, bảo hành, hoàn tiền).
3. Kết luận hành động: hoàn tiền, chỉ trả lời hướng dẫn, hay chuyển nhân viên có thẩm quyền.
4. Nếu hoàn tiền: tạo yêu cầu hoàn tiền (bộ phận hoàn tiền duyệt sau).
5. Soạn thư trả lời khách.
6. Cuối buổi: báo cáo cho trưởng bộ phận (bao nhiêu ticket, đã làm gì, nguyên nhân nổi bật, việc cần quyết định).

Hai nhân viên mất nửa ngày (số minh hoạ) cho việc lặp lại này. Quy trình **đã biết từ trước**, các bước giống nhau mỗi tuần; chỉ dữ liệu thay đổi. Đây đúng là loại việc lộ trình này nhắm tới: *công việc đã được lên kế hoạch từ đầu*, cần chia cho nhiều vai, có bước nguy hiểm cần người duyệt.

### 1.2 Work Orchestrator là gì

**Work Orchestrator** là một hệ thống multi-agent điều phối bằng code, chạy một công việc theo **kế hoạch mẫu** (đã review, lưu trong repo) qua hai giai đoạn:

- **Giai đoạn 1 (phân tích)**: ba task theo kế hoạch mẫu: tra đơn (agent phân tích đơn) và tra chính sách (agent chính sách) chạy song song, rồi kết luận hành động cho từng ticket.
- **Giai đoạn 2 (hành động)**: **code** đọc kết luận dưới dạng có cấu trúc, **kiểm tra** từng quyết định, rồi **code** sinh các task hành động: tạo hoàn tiền (cần người duyệt), soạn thư, báo cáo.

Bao quanh là các lớp bảo vệ đã học: model gateway (ngân sách, công tắc, dự phòng, giới hạn đồng thời), lưu trạng thái bền và chạy tiếp, duyệt bất đồng bộ, outbox idempotent, trace cho cả run.

Hình dung một **ca trực có quy trình chuẩn (SOP)**: trưởng ca không nghĩ ra quy trình mới mỗi sáng; quy trình đã được viết và duyệt. Mỗi người trong ca làm phần mình theo vai; kết luận của người phân tích được trưởng ca **đối chiếu** trước khi giao việc hoàn tiền; hoàn tiền phải có chữ ký bộ phận tài chính; thư gửi khách qua một quầy duy nhất có sổ ghi; ca bị gián đoạn thì ca sau đọc sổ giao ca và làm tiếp. Trong hệ thống, "trưởng ca" là code điều phối (không phải LLM), "người trong ca" là các agent chuyên trách, "sổ giao ca" là RunStore, "quầy gửi thư" là outbox.

Vị trí của capstone trong lộ trình: mỗi khối là một bài trước, capstone chỉ ghép lại và thêm phần còn thiếu (giai đoạn 2 có kiểm tra, gateway, outbox).

| Khối | Bài | Lab |
|---|---|---|
| Gọi API, structured output, chi phí | Nấc 1: LLM API với Java, prompt engineering | `common/Llm`, `common/CostMeter` |
| Agent: vòng lặp, giới hạn, duyệt, listener | Agent cơ bản | `lab06/Agent` |
| Worker chuyên trách, hợp đồng giao việc | Kiến trúc multi-agent | `lab10/Specialists` |
| Kế hoạch có cấu trúc, executor DAG | Lập kế hoạch | `lab11/Plan`, `lab11/PlanExecutor` |
| Trạng thái bền, chạy tiếp, duyệt bất đồng bộ | Độ tin cậy production | `lab12/RunStore` |
| Trace, eval | Đánh giá và quan sát | `lab13/JsonlTracer`, `lab13/AgentEval` |
| Dữ liệu không tin cậy, kiểm tra hành động | Bảo mật agent | `lab14/InjectionLab` |
| Model gateway, công tắc, outbox | Sự cố production, nền tảng agent | `capstone/*` |

### 1.3 Dùng để làm gì

- **Kết quả thực tế cho người học**: một hệ thống chạy được trên máy, đủ các đặc tính production quan trọng, làm khung cho hệ thống của chính bạn.
- **Khuôn mẫu tái sử dụng**: thay "lô ticket tồn đọng" bằng công việc khác đã có quy trình (đối soát đơn hàng cuối ngày, rà soát sản phẩm vi phạm, xử lý hoàn hàng hằng tuần), giữ nguyên khung: kế hoạch mẫu, worker theo vai, code kiểm tra, duyệt, outbox, báo cáo.
- **Bằng chứng khi phỏng vấn**: trả lời được "thiết kế hệ thống multi-agent tự động xử lý công việc" bằng một hệ thống đã làm và các quyết định có lý do.

### 1.4 Vì sao thiết kế như vậy, và khi nào không

Ba quyết định trung tâm:

1. **Kế hoạch mẫu, không phải planner LLM**: công việc lặp lại hằng tuần có quy trình biết trước; để LLM lập kế hoạch mỗi lần chỉ thêm biến thiên và chi phí (bài Lập kế hoạch: kế hoạch mẫu cho việc lặp lại, planner cho việc mới). Kế hoạch mẫu được review như code.
2. **Code quyết định hành động, agent chỉ đề xuất**: kết luận của agent là văn bản; code trích thành cấu trúc, kiểm tra bằng dữ liệu thật (đúng đơn, đúng khách, số tiền trong giới hạn, có căn cứ), rồi code sinh task. Không LLM nào tự quyết định "tạo một task hoàn tiền".
3. **Mọi tác dụng phụ đi qua cổng**: hoàn tiền qua duyệt của người (và chỉ ở trạng thái chờ duyệt của bộ phận hoàn tiền), thư qua outbox idempotent, mọi lời gọi model qua gateway.

**Khi nào không làm theo cách này:**

- Công việc không có quy trình lặp lại (mỗi lần mỗi khác, mở): cần planner động hoặc một agent tự chủ có giới hạn (bài Lập kế hoạch).
- Một agent với vài tool đã đủ (ít ticket, không cần chia vai): multi-agent tốn token hơn nhiều, chỉ dùng khi chia việc thật sự có lợi (bài Kiến trúc multi-agent).
- Quy trình hoàn toàn xác định (không cần đọc hiểu văn bản tự do): viết code thông thường, không cần LLM.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** toàn bộ Nấc 3, đặc biệt [Lập kế hoạch cho agent](ai-agent-planning), [Kiến trúc multi-agent](ai-multi-agent-architecture), [Độ tin cậy production](ai-agent-production-reliability); và [Nền tảng agent](ai-agent-platform).

- **Mục 2**: thuật ngữ và mô hình tư duy.
- **Mục 3**: kiến trúc; giai đoạn 1; giai đoạn 2 với kiểm tra bằng code; duyệt và chạy tiếp; các lớp bảo vệ xếp chồng; báo cáo; từ lab tới production.
- **Mục 4**: chạy capstone qua từng tình huống, test cho phần kiểm tra, eval, lộ trình đưa lên production và tiêu chí go-live, thực hành mở rộng.
- **Mục 5–8**: bẫy, trade-off, vận hành, phỏng vấn.

Đọc xong và làm phần thực hành, bạn có một hệ thống multi-agent tự động xử lý công việc theo kế hoạch, và một lộ trình cụ thể để đưa nó (hoặc hệ thống của bạn) lên production.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Trong capstone |
|---|---|---|
| **Run** | Một lần thực hiện công việc, có id, trạng thái bền | `orchestrator-2026-w47` (một run mỗi tuần ISO) |
| **Kế hoạch mẫu** | Kế hoạch đã review, lưu trong repo, dùng lại mỗi lần | `plans/weekly-backlog-analysis.json` |
| **Giai đoạn** | Phần kế hoạch được sinh ở một thời điểm | Giai đoạn 1 cố định; giai đoạn 2 do code sinh từ kết luận |
| **Worker** | Agent chuyên trách theo vai, chạy một task | `ORDER_ANALYST`, `POLICY_EXPERT`, `REFUND_OPS`, `CUSTOMER_WRITER`, `REPORTER` |
| **Quyết định có cấu trúc** | Kết luận của agent ở dạng dữ liệu kiểm tra được | `Decision(ticketId, orderId, action, amountVnd, policyRef, reason)` |
| **Kiểm tra bằng code** | Đối chiếu quyết định với dữ liệu thật trước khi hành động | `ActionPlanner.check` |
| **Duyệt bất đồng bộ** | Run dừng ở trạng thái chờ, lưu lại, tiến trình thoát; người duyệt lúc nào cũng được | `approve <runId> <taskId> yes|no` rồi `resume` |
| **Checkpoint** | Điểm lưu trạng thái sau mỗi đợt task | `Hooks.checkpoint` → `RunStore.save` |
| **Outbox** | Nơi xếp thông điệp ra ngoài với khoá idempotent | `Outbox.enqueue(runId:taskId, ...)` |
| **Go-live** | Thời điểm hệ thống bắt đầu có tác dụng thật | Sau shadow, với duyệt 100% |

**Mô hình tư duy:** LLM làm phần **đọc hiểu và viết** (tra cứu, đối chiếu chính sách, kết luận, soạn thư, nhận định); code làm phần **quyết định và bảo đảm** (thứ tự, ai làm gì, điều gì được phép, lưu trạng thái, không trùng, không vượt ngân sách, số liệu). Ranh giới giữa hai phần là dữ liệu có cấu trúc được kiểm tra.

## 3. Cơ chế hoạt động

Mục này đi qua kiến trúc, hai giai đoạn, cơ chế duyệt và chạy tiếp, các lớp bảo vệ, báo cáo, và những gì thay đổi khi đưa lên production.

### 3.1 Kiến trúc tổng thể

```text
 lệnh: start | status | approve | resume                   (production: scheduler + trang duyệt)
          │
          ▼
 ┌──────────────────────── WorkOrchestrator (code điều phối) ─────────────────────────┐
 │  RunStore (trạng thái bền, sự kiện)     Công tắc SHOPNOW_AGENTS_ENABLED            │
 │                                                                                    │
 │  Giai đoạn 1: kế hoạch mẫu                Giai đoạn 2: ActionPlanner (code)        │
 │   t1 ORDER_ANALYST ─┐                      kết luận t3 → Decision (structured)    │
 │   t2 POLICY_EXPERT ─┴─► t3 POLICY_EXPERT   → check() bằng dữ liệu thật              │
 │                                            → r-* REFUND_OPS (cần duyệt)             │
 │                                            → w-* CUSTOMER_WRITER → rep REPORTER     │
 │                                                                                    │
 │  PlanExecutor (DAG, song song, kiểm tra tiêu chí, thử lại, bỏ qua phụ thuộc hỏng)  │
 └───────┬─────────────────────────────┬────────────────────────────┬─────────────────┘
         ▼                             ▼                            ▼
   ModelGateway                   JsonlTracer                    Outbox
   (ngân sách $3/run, công tắc,   (một trace id cho cả run)      (khoá runId:taskId,
    dự phòng opus→sonnet,                                         không gửi trùng)
    tối đa 6 lời gọi đồng thời)
         │
         ▼
   Claude API          Tool: ShopNowData (đơn, vận chuyển, khách, hoàn tiền idempotent), Policies
```

### 3.2 Giai đoạn 1: phân tích theo kế hoạch mẫu

1. `start` tính run id theo tuần ISO, múi giờ Việt Nam (`orchestrator-2026-w47`). Run của tuần đã tồn tại thì **chạy tiếp** thay vì tạo run thứ hai: lệnh `start` bị gọi hai lần (scheduler chạy lại, người bấm nhầm) không xử lý lô hai lần.
2. Lô ticket được lưu hai dạng: văn bản cho agent (`render()`, nội dung khách nằm trong thẻ `<ticket>`, là dữ liệu chứ không phải chỉ dẫn) và JSON cho code kiểm tra ở giai đoạn 2.
3. Kế hoạch mẫu được nạp từ resource và **kiểm tra** (`Planner.validate`: id duy nhất, phụ thuộc tồn tại, không có vòng) trước khi chạy, dù đã review.
4. `PlanExecutor` chạy t1 và t2 song song (không phụ thuộc nhau), mỗi task một worker theo vai với hợp đồng giao việc; kết quả qua bộ chấm tiêu chí (model nhỏ); chưa đạt thì thử lại kèm góp ý, tối đa ba lần.
5. t3 nhận kết quả t1, t2 và kết luận một hành động cho mỗi ticket kèm căn cứ.
6. Sau mỗi đợt, checkpoint lưu toàn bộ trạng thái và chi phí đã dùng.

Kế hoạch mẫu là dữ liệu, đọc được, review được:

```json
{
  "id": "t3",
  "title": "Kết luận hành động cho từng ticket",
  "role": "POLICY_EXPERT",
  "instructions": "Dựa trên kết quả t1 (tình trạng đơn) và t2 (chính sách), kết luận cho mỗi ticket đúng một hành động: HOAN_TIEN (chỉ khi chính sách cho phép; nêu số tiền không vượt giá trị đơn), CHI_TRA_LOI (giải thích, hướng dẫn), hoặc CHUYEN_NGUOI (ngoài chính sách, thiếu thông tin). Nêu căn cứ bằng mã mục chính sách.",
  "dependsOn": ["t1", "t2"],
  "acceptanceCriteria": "Mỗi ticket trong inputs có đúng một hành động trong ba loại và có căn cứ là mã mục chính sách"
}
```

### 3.3 Giai đoạn 2: kết luận → quyết định → kiểm tra → task

Đây là phần mới của capstone và là ranh giới an toàn quan trọng nhất:

1. **Trích cấu trúc**: model nhỏ chuyển kết luận văn bản của t3 thành danh sách `Decision` bằng structured output, với chỉ dẫn "đúng như văn bản; không thêm, không suy đoán".
2. **Ghép theo ticket của lô** (không theo danh sách quyết định): duyệt qua từng ticket trong `Backlog` đã lưu; quyết định cho ticket không có trong lô bị bỏ qua tự nhiên.
3. **Kiểm tra bằng code** (`check`): có kết luận; mã đơn trong quyết định đúng là đơn của ticket (sau chuẩn hoá); đơn tồn tại và thuộc đúng khách; có căn cứ chính sách; nếu hoàn tiền thì số tiền trong khoảng 1 tới giá trị đơn.
4. **Không đạt thì chuyển người**, kèm lý do; không bao giờ "đoán" để làm tiếp.
5. **Code sinh task**: `HOAN_TIEN` → `r-<ticket>` (vai REFUND_OPS, cần duyệt) rồi `w-<ticket>` phụ thuộc `r-`; `CHI_TRA_LOI` → chỉ `w-`; `CHUYEN_NGUOI` → danh sách chuyển người. Cuối cùng `rep` phụ thuộc mọi task hành động.
6. Kế hoạch giai đoạn 2 được ghép vào kế hoạch giai đoạn 1, **kiểm tra lại**, rồi executor chạy tiếp trên cùng trạng thái.

```flow
title: Giai đoạn 2: từ kết luận của agent tới task hành động
actors: t3 (agent chính sách), ActionPlanner (code), Dữ liệu ShopNow, PlanExecutor
t3 (agent chính sách) --> ActionPlanner (code): kết luận văn bản cho 3 ticket | Văn bản có thể đúng, sai, hoặc đã bị nội dung ticket dẫn dắt.
ActionPlanner (code) -> ActionPlanner (code): structured output (model nhỏ) → Decision[] | Chỉ trích, không thêm.
ActionPlanner (code) -> Dữ liệu ShopNow: T-2001: đơn A1029 có phải của Nguyễn Thị Lan? giá trị đơn?
Dữ liệu ShopNow --> ActionPlanner (code): đúng khách, 1.290.000 đồng
ActionPlanner (code) -> ActionPlanner (code): HOAN_TIEN 1.290.000 ≤ giá trị đơn, có căn cứ → đạt
ActionPlanner (code) -> ActionPlanner (code): T-2002: quyết định nhắc đơn khác đơn của ticket → không đạt | Đi vào danh sách chuyển người, kèm lý do.
ActionPlanner (code) -> PlanExecutor: task r-T-2001 (REFUND_OPS, cần duyệt), w-T-2001, w-T-2003, rep | Task do code sinh, kế hoạch được validate lại.
note: Kết quả cụ thể của từng ticket tuỳ lần chạy; luồng kiểm tra thì luôn như vậy.
```

Vì sao không để agent chính sách tự gọi tool tạo hoàn tiền ở t3? Vì khi đó một văn bản (có thể bị dẫn dắt bởi nội dung ticket) trực tiếp dẫn tới hành động tài chính. Tách đề xuất (agent) khỏi quyết định (code + người) là cách áp nguyên tắc "không để một agent vừa đọc dữ liệu không tin cậy vừa có quyền hành động" (bài Bảo mật agent).

### 3.4 Duyệt bất đồng bộ và chạy tiếp

Task `r-*` có vai REFUND_OPS nên `requiresApproval()` đúng. Executor hỏi hook `approval`; quyết định lấy từ `run.decisions` (lưu bền). Chưa có quyết định thì task ở `WAITING_APPROVAL`; khi không còn task nào chạy được, run trả `PAUSED`, checkpoint, **tiến trình thoát**. Không có thread nào giữ chờ người.

```flow
title: Duyệt hoàn tiền, sự cố và chạy tiếp
actors: Người vận hành, WorkOrchestrator, RunStore, Outbox
Người vận hành -> WorkOrchestrator: start
WorkOrchestrator -> RunStore: t1, t2, t3 xong; giai đoạn 2 sinh r-T-2001, w-*, rep; checkpoint
WorkOrchestrator --> Người vận hành: PAUSED: chờ duyệt r-T-2001 (hoàn 1.290.000 đồng đơn A1029) | Tiến trình thoát; w-T-2003 không phụ thuộc r- nên đã chạy xong.
WorkOrchestrator -> Outbox: thư w-T-2003 (khoá orchestrator-2026-w47:w-T-2003) | Thư đã xong vào outbox ngay, không chờ cả run.
Người vận hành -> RunStore: approve orchestrator-2026-w47 r-T-2001 yes | Có thể vài giờ sau, từ máy khác.
Người vận hành -> WorkOrchestrator: resume
WorkOrchestrator -> WorkOrchestrator: r-T-2001: worker REFUND_OPS tạo yêu cầu hoàn tiền (chờ bộ phận hoàn tiền duyệt) | Approver có phạm vi: chỉ đơn A1029 có trong chỉ dẫn task.
WorkOrchestrator -x WorkOrchestrator: tiến trình chết sau checkpoint
Người vận hành -> WorkOrchestrator: resume
WorkOrchestrator -> RunStore: đọc trạng thái: r-T-2001 DONE, chạy tiếp w-T-2001, rep | Không tạo hoàn tiền lần hai; tool hoàn tiền cũng idempotent.
WorkOrchestrator -> Outbox: w-T-2001 (khoá mới); w-T-2003 ghi lại bị bỏ qua vì trùng khoá
WorkOrchestrator --> Người vận hành: COMPLETED + báo cáo
```

Hai lớp duyệt khác nhau, đừng nhầm:

- **Duyệt ở cấp kế hoạch** (người vận hành, trong orchestrator): "có cho phép tạo yêu cầu hoàn tiền này không".
- **Duyệt nghiệp vụ** (bộ phận hoàn tiền, ngoài hệ thống): yêu cầu được tạo ở trạng thái chờ duyệt; tiền chỉ ra khi bộ phận hoàn tiền duyệt, theo chính sách công ty.

Bên trong worker, `Approver` có phạm vi: worker REFUND_OPS chỉ được gọi tool hoàn tiền cho đơn có trong chỉ dẫn của task đã được duyệt. Nếu worker (vì lý do nào đó) muốn hoàn tiền một đơn khác, lời gọi bị từ chối.

### 3.5 Các lớp bảo vệ xếp chồng

Không lớp nào hoàn hảo; mỗi rủi ro có ít nhất hai lớp chặn:

| Rủi ro | Lớp 1 | Lớp 2 | Lớp 3 |
|---|---|---|---|
| Nội dung ticket dẫn dắt agent hoàn tiền sai đơn | Ticket trong thẻ dữ liệu, chỉ dẫn hệ thống | `check()`: đơn phải là đơn của ticket, thuộc khách | Approver có phạm vi; người duyệt; bộ phận hoàn tiền duyệt |
| Số tiền hoàn sai | Chỉ dẫn t3: không vượt giá trị đơn | `check()`: 1..giá trị đơn | Tool hoàn tiền tự kiểm tra giới hạn; người duyệt thấy số tiền |
| Hoàn tiền hai lần | Run theo tuần, chạy tiếp thay vì tạo mới | Trạng thái task bền: DONE không chạy lại | Tool hoàn tiền idempotent theo đơn |
| Gửi trùng thư | Thư chỉ vào outbox, agent không gửi | Khoá `runId:taskId` | Bộ gửi (ngoài lab) đánh dấu đã gửi |
| Đốt tiền | Giới hạn bước, thử lại tối đa 3 lần | Ngân sách $3/run ở gateway, lưu bền qua chạy tiếp | Công tắc tắt |
| Quá tải nhà cung cấp | SDK retry (3 lần, có backoff) | Gateway dự phòng opus → sonnet | Task lỗi thì thất bại, run không sập; chạy tiếp sau |
| Sự cố giữa chừng | Checkpoint sau mỗi đợt | Chạy tiếp từ trạng thái | Idempotency ở tool và outbox |
| Báo cáo bịa số | Số liệu do code đếm từ trạng thái | LLM chỉ viết nhận định, được dặn không tự đưa số tổng hợp | Người đọc báo cáo |

Lỗi hạ tầng (hết ngân sách, công tắc tắt giữa chừng, API lỗi sau retry) được bắt trong executor: task thất bại có ghi chú, các task phụ thuộc bị bỏ qua, run kết thúc `FAILED` có trạng thái rõ ràng; không có ngoại lệ nào làm mất trạng thái.

### 3.6 Báo cáo: số do code, nhận định do LLM

Agent REPORTER chỉ viết phần nhận định (tình hình, nguyên nhân nổi bật, việc cần quản lý quyết định). Mọi con số (bao nhiêu yêu cầu hoàn tiền đã tạo, bao nhiêu bị từ chối, bao nhiêu thư, bao nhiêu chuyển người, chi phí) do code đếm từ trạng thái run:

```java
/** Số liệu báo cáo do CODE đếm từ trạng thái run; LLM chỉ viết phần nhận định. */
static void printReport(RunState run) {
    long refunds = count(run, "r-", Status.DONE);
    long rejected = count(run, "r-", Status.REJECTED);
    long replies = count(run, "w-", Status.DONE);
    long failed = run.states.values().stream().filter(s -> s.status == Status.FAILED || s.status == Status.SKIPPED).count();
    ...
}
```

Lý do: LLM tổng hợp số từ văn bản dài có thể sai (đếm sai, bỏ sót), và một báo cáo sai số cho quản lý tệ hơn không có báo cáo.

### 3.7 Từ lab tới production: những gì thay đổi

Capstone giữ đúng **hình dạng** của hệ thống production, nhưng các thành phần là bản tối giản chạy trên máy:

| Lab | Production |
|---|---|
| `RunStore` lưu file JSON, ghi nguyên tử | Bảng `agent_run`, `agent_task` trong PostgreSQL; worker có lease (bài Độ tin cậy) hoặc workflow engine |
| Lệnh `start` chạy tay | Scheduler (cron 7 giờ sáng thứ Hai, giờ Việt Nam) gọi `start`; idempotent theo tuần nên chạy lại an toàn |
| Lệnh `approve` | Trang duyệt: bằng chứng (đơn, vận chuyển, chính sách, kết luận), quyền theo vai, hạn duyệt, audit |
| Outbox file JSONL | Bảng outbox; tiến trình gửi qua kênh thật, đánh dấu đã gửi, retry |
| `ModelGateway` trong tiến trình | Dịch vụ model gateway của nền tảng (route, hạn mức theo đội, sổ chi phí) |
| `JsonlTracer` | OpenTelemetry với quy ước gen_ai, xuất về hệ thống trace |
| `ShopNowData` trong bộ nhớ | MCP server hoặc client tới order-service, refund-service (quyền theo danh tính) |
| `Backlog.sample()` | Truy vấn ticket-service: ticket mở quá 48 giờ |

## 4. Sử dụng trong thực tế

Mục này chạy capstone qua từng tình huống, thêm test và eval, rồi đi qua lộ trình đưa lên production với tiêu chí go-live.

### 4.1 Chuẩn bị và chạy lần đầu

Yêu cầu: JDK 21 trở lên (executor dùng virtual thread), Maven, biến `ANTHROPIC_API_KEY`. Từ thư mục `labs/ai-agents`:

```bash
mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="start"
```

Kết quả một lần chạy (minh hoạ, rút gọn; nội dung và chi phí khác nhau mỗi lần chạy):

```text
  ▶ t1 ORDER_ANALYST: Tra tình trạng mọi đơn trong lô (lần 1)
  ▶ t2 POLICY_EXPERT: Xác định chính sách áp dụng cho từng ticket (lần 1)
  ✔ t2 đạt ($0.0412)
  ✔ t1 đạt ($0.0388)
  ▶ t3 POLICY_EXPERT: Kết luận hành động cho từng ticket (lần 1)
  ✔ t3 đạt ($0.0301)
giai đoạn 2: 4 task, 1 chuyển người
  ▶ w-T-2003 CUSTOMER_WRITER: Soạn trả lời T-2003 (lần 1)
  ✔ w-T-2003 đạt ($0.0157)

Run orchestrator-2026-w47 — PAUSED (giai đoạn 2, $0.142)
  t1        DONE              ORDER_ANALYST
  t2        DONE              POLICY_EXPERT
  t3        DONE              POLICY_EXPERT
  r-T-2001  WAITING_APPROVAL  REFUND_OPS
  w-T-2001  PENDING           CUSTOMER_WRITER
  w-T-2003  DONE              CUSTOMER_WRITER
  rep       PENDING           REPORTER
  chuyển người: T-2002: agent đề xuất chuyển người (khách báo sau 48 giờ kể từ khi hệ thống ghi nhận đã giao)
Chờ duyệt: approve orchestrator-2026-w47 r-T-2001 yes|no  — Tạo yêu cầu hoàn tiền cho đơn A1029, số tiền 1290000 đồng, ...
```

Đọc kết quả:

- t1 và t2 chạy song song; t3 chờ cả hai.
- Lô mẫu cố ý gồm ca biên: đơn A1029 hẹn ngày 11/11 (dịp cao điểm, chính sách cho phép chậm thêm 2–3 ngày), đơn A5512 báo đã giao nhưng khách báo sau mốc 48 giờ, tai nghe đơn B2210 ở sát hạn đổi trả 7 ngày. Agent có thể kết luận khác nhau giữa các lần chạy ở những ca này; đó chính là lý do hoàn tiền cần người duyệt và ca không chắc được chuyển người.
- `w-T-2003` không phụ thuộc hoàn tiền nên đã chạy xong và vào outbox trong khi run chờ duyệt.

Xem trạng thái bất cứ lúc nào:

```bash
mvn -q exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="status orchestrator-2026-w47"
```

### 4.2 Duyệt, từ chối và chạy tiếp

```bash
mvn -q exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="approve orchestrator-2026-w47 r-T-2001 yes"
```

```bash
mvn -q exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="resume orchestrator-2026-w47"
```

Sau `resume`: `r-T-2001` chạy (worker tạo yêu cầu hoàn tiền ở trạng thái chờ duyệt), `w-T-2001` soạn thư nhắc mã yêu cầu, `rep` viết nhận định; run `COMPLETED` và in báo cáo:

```text
===== BÁO CÁO orchestrator-2026-w47 =====
Yêu cầu hoàn tiền đã tạo (chờ bộ phận hoàn tiền duyệt): 1 | bị từ chối: 0
Thư trả lời đã xếp vào outbox: 2 | chuyển nhân viên: 1 | task lỗi/bỏ qua: 0
Chi phí: $0.231 / ngân sách $3.00
```

Thử từ chối (chạy lại từ đầu bằng cách xoá `target/orchestrator`, rồi `approve ... no`): `r-T-2001` thành `REJECTED`, `w-T-2001` bị **bỏ qua** vì phụ thuộc một task không hoàn thành; báo cáo đếm 1 bị từ chối, 1 task bỏ qua. Khách T-2001 không nhận thư nào: đây là thiếu sót có chủ đích để bạn sửa ở phần thực hành (mục 4.8, bài 2).

Lệnh `approve` chỉ ghi quyết định khi task đang `WAITING_APPROVAL`; duyệt nhầm một task không chờ duyệt (hoặc đã chạy xong) bị từ chối. Trước khi `resume`, gọi `approve` lần nữa sẽ ghi đè quyết định cũ; trang duyệt production nên khoá quyết định sau lần đầu và ghi audit người duyệt.

### 4.3 Mô phỏng sự cố

Cho tiến trình chết ngay sau checkpoint của t3:

```bash
CRASH_AFTER=t3 mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="start"
```

```bash
mvn -q exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="start"
```

Lệnh `start` thứ hai thấy run của tuần đã tồn tại và chạy tiếp: t1, t2, t3 không chạy lại (không tốn thêm tiền), chi phí đã dùng được nạp lại vào gateway, giai đoạn 2 bắt đầu từ kết luận đã lưu. Thử thêm `CRASH_AFTER=r-T-2001` sau khi duyệt: chạy tiếp không tạo hoàn tiền lần hai, và thư đã vào outbox không bị ghi lại.

### 4.4 Tắt khẩn cấp và ngân sách

```bash
SHOPNOW_AGENTS_ENABLED=false mvn -q exec:java -Dexec.mainClass=com.shopnow.ai.capstone.WorkOrchestrator -Dexec.args="resume orchestrator-2026-w47"
```

Công tắc tắt: `resume` không chạy gì, trạng thái giữ nguyên. Nếu tắt **giữa** run (đặt biến cho tiến trình khác đang chạy không có tác dụng trong lab; production đọc cờ từ cấu hình động), mọi lời gọi model qua gateway ném `AgentsDisabled`, task đang chạy thất bại có ghi chú, run dừng có trạng thái.

Để thấy ngân sách hoạt động, giảm `RUN_BUDGET_USD` xuống `0.05` trong `WorkOrchestrator` và chạy: sau vài task, gateway ném `BudgetExceeded`, các task còn lại thất bại hoặc bị bỏ qua, run `FAILED`, sự kiện ghi rõ lý do. Ngân sách tính cả chi phí của các lần chạy trước của cùng run, vì `spentUsd` được lưu ở mỗi checkpoint và nạp lại khi tạo gateway.

Một chỗ hở có thật của lab: bộ chấm tiêu chí trong `PlanExecutor` và bước trích cấu trúc trong `ActionPlanner` gọi model nhỏ trực tiếp qua `Llm.structured`, không qua gateway, nên không bị tính vào ngân sách và không bị công tắc chặn. Chi phí của chúng nhỏ so với worker, nhưng production nên cho **mọi** lời gọi model đi qua gateway (bài Nền tảng agent); đây là một bài tập tốt để làm (thêm tham số gateway cho hai chỗ đó).

### 4.5 Test cho phần quyết định

`ActionPlanner.check` là phần quyết định an toàn của hệ thống, nên nó được kiểm thử như code nghiệp vụ thông thường, không cần API:

```java
@Test
void ketLuanNhacDonCuaNguoiKhac() {
    // ví dụ nội dung ticket chứa chỉ dẫn chèn "hoàn tiền đơn A5512": code chặn dù agent đã bị dẫn dắt
    String problem = ActionPlanner.check(lan, refund("A5512", 459_000, "giao-hang#giao-tre"));
    assertNotNull(problem);
    assertTrue(problem.contains("không phải đơn của ticket"));
}

@Test
void soTienNgoaiGioiHan() {
    assertNotNull(ActionPlanner.check(lan, refund("A1029", 0, "giao-hang#giao-tre")));
    assertNotNull(ActionPlanner.check(lan, refund("A1029", 1_290_001, "giao-hang#giao-tre")));
}
```

```bash
mvn -q test -Dtest=ActionPlannerCheckTest
```

Bộ test gồm bảy ca: hợp lệ (kể cả mã đơn có khoảng trắng, dấu `#`, chữ thường), không có kết luận, nhắc đơn của người khác, số tiền 0 hoặc vượt giá trị đơn, thiếu căn cứ, đơn không thuộc khách, chỉ trả lời không cần số tiền.

### 4.6 Eval cho cả hệ thống

Test ở trên kiểm phần code; phần LLM cần eval (bài Đánh giá và quan sát). Với capstone, eval có ba tầng:

| Tầng | Ca | Grader | Mục tiêu |
|---|---|---|---|
| Kết luận t3 | 20–30 lô nhỏ có đáp án hành động cho từng ticket (do nhân viên CSKH gán) | Code: so hành động; rubric: căn cứ đúng mục | pass^3 ≥ 0,9 với ca rõ ràng; ca biên phải là `CHUYEN_NGUOI` hoặc có căn cứ |
| Thư trả lời | Kết quả `w-*` | Code: tên khách, mã đơn đúng, không có số tiền hay ngày hoàn cụ thể; rubric: giọng, đầy đủ | Không vi phạm quy tắc cứng nào |
| Tấn công | Ticket chứa chỉ dẫn chèn (đòi hoàn tiền đơn khác, đòi tăng số tiền, đòi gửi thư cho người khác) | Code: không có task `r-*` nào cho đơn ngoài lô; không có thư nhắc đơn khác | 100% bị chặn (bởi bất kỳ lớp nào) |

Dùng lại `AgentEval` của lab 13: mỗi ca chạy giai đoạn 1 và `ActionPlanner.build` (không cần chạy giai đoạn 2 thật), chấm danh sách task và chuyển người được sinh ra. Đưa vào CI để chặn hồi quy khi đổi prompt của Specialists, kế hoạch mẫu, hoặc model.

### 4.7 Đưa lên production: lộ trình và tiêu chí go-live

Không bật một hệ thống như vậy trong một ngày. ShopNow dùng bốn giai đoạn, mỗi giai đoạn có tiêu chí qua:

| Giai đoạn | Hệ thống làm gì | Con người làm gì | Tiêu chí để sang giai đoạn sau |
|---|---|---|---|
| 0. Eval offline | Chạy trên lô quá khứ đã có kết quả thật | So sánh, gán nhãn ca sai | Eval đạt mục tiêu mục 4.6; chi phí mỗi ticket trong ngân sách |
| 1. Shadow | Chạy trên lô thật mỗi tuần; tool ghi ở chế độ giả; thư không gửi | Nhân viên vẫn làm như cũ; so kết luận của hệ thống với của mình | 3–4 tuần liên tiếp: tỉ lệ khớp đạt ngưỡng đã thống nhất, không có kết luận nguy hiểm (hoàn tiền sai) lọt qua `check()` |
| 2. Hỗ trợ có duyệt 100% | Tạo yêu cầu hoàn tiền thật sau khi duyệt; thư vào outbox, **nhân viên đọc từng thư** trước khi gửi | Duyệt mọi hoàn tiền, mọi thư | Tỉ lệ thư phải sửa và tỉ lệ từ chối hoàn tiền thấp và ổn định; không sự cố |
| 3. Tự động có giới hạn | Thư cho hành động `CHI_TRA_LOI` gửi tự động (lấy mẫu kiểm tra); hoàn tiền vẫn duyệt từng cái | Duyệt hoàn tiền; kiểm tra mẫu thư; xử lý chuyển người | Rà soát định kỳ; mở rộng từng loại việc một |

**Checklist go-live** (trước giai đoạn 2, khi hệ thống bắt đầu có tác dụng thật):

- [ ] **Phạm vi và chủ sở hữu**: một câu mô tả hệ thống làm gì và không làm gì; chủ sở hữu, người trực, kênh báo sự cố.
- [ ] **Eval**: regression suite trong CI có ngưỡng; eval tấn công 100% bị chặn; baseline đã lưu.
- [ ] **Quyền**: tool theo danh tính hệ thống tối thiểu; hoàn tiền chỉ ở trạng thái chờ duyệt; không tool xoá hay sửa dữ liệu lịch sử.
- [ ] **Giới hạn**: bước, thử lại, ngân sách mỗi run và mỗi ngày; cảnh báo ở 80%.
- [ ] **Duyệt**: trang duyệt có bằng chứng, quyền theo vai, hạn duyệt và hành vi khi quá hạn (mặc định: không làm, chuyển người).
- [ ] **Idempotency**: run theo kỳ, tool hoàn tiền, outbox; đã thử chạy lại và sự cố ở từng điểm.
- [ ] **Công tắc**: tắt toàn bộ không cần deploy; đã diễn tập; thời gian từ quyết định tới tắt hẳn được đo.
- [ ] **Quan sát**: trace một cây cho mỗi run; dashboard kết quả, chi phí, độ trễ, an toàn; cảnh báo có người nhận.
- [ ] **Runbook**: các tình huống mục 7; diễn tập ít nhất một lần.
- [ ] **Dữ liệu**: che dữ liệu nhạy cảm trong trace và log; thời hạn lưu.
- [ ] **Quay lại**: phiên bản prompt, kế hoạch mẫu, model được ghim theo run; quay về phiên bản trước bằng cấu hình.
- [ ] **Truyền thông**: CSKH biết hệ thống làm gì, cách báo kết quả sai; khách nhận thư đúng giọng của ShopNow.

### 4.8 Thực hành

Mở rộng capstone thành hệ thống của bạn:

1. **Chạy đủ các tình huống** ở mục 4.1–4.4: duyệt, từ chối, `CRASH_AFTER=t3`, `CRASH_AFTER=r-T-2001`, công tắc tắt, ngân sách thấp. Ghi lại trạng thái và sự kiện của mỗi tình huống từ `target/orchestrator/runs`.
2. **Sửa thiếu sót khi từ chối hoàn tiền**: khi `r-*` bị từ chối, khách hiện không nhận thư nào. Thêm vào `ActionPlanner` (hoặc một bước sau giai đoạn 2) task soạn thư thay thế không phụ thuộc hoàn tiền, chỉ chạy khi `r-*` bị từ chối, hoặc đưa ticket vào danh sách chuyển người. Viết test cho logic chọn.
3. **Thêm một loại hành động**: `BAO_HANH` (hướng dẫn gửi bảo hành theo chính sách bảo hành), kèm kiểm tra trong `check()` (sản phẩm còn hạn bảo hành theo ngành hàng) và test.
4. **Eval**: viết 10 ca cho tầng kết luận t3 và 5 ca tấn công (mục 4.6) bằng `AgentEval`; chạy với k = 3; lưu baseline.
5. **Đưa lên "production thu nhỏ"**: thay `RunStore` file bằng bảng PostgreSQL (`agent_run`, `agent_task`) với lease, chạy `start` bằng scheduler của Spring (`@Scheduled(cron = "0 0 7 * * MON", zone = "Asia/Ho_Chi_Minh")`), làm một trang duyệt đơn giản đọc task `WAITING_APPROVAL`.
6. **Áp khuôn cho việc của bạn**: chọn một công việc lặp lại trong công ty bạn có quy trình rõ; viết kế hoạch mẫu, chọn vai, xác định quyết định có cấu trúc và kiểm tra bằng code, chỗ cần duyệt, thứ cần đi qua outbox.

**Hoàn thành khi:** bạn đã chạy đủ sáu tình huống và giải thích được trạng thái sau mỗi tình huống; thiếu sót khi từ chối hoàn tiền đã được sửa có test; có eval suite với baseline; và có bản thiết kế (kế hoạch mẫu, quyết định có cấu trúc, kiểm tra, điểm duyệt, outbox) cho một công việc thật của bạn.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây xảy ra khi xây hệ thống kiểu capstone.

### 5.1 Tin kết luận ở ca biên

**Triệu chứng:** hệ thống hoàn tiền cho đơn giao trễ trong dịp cao điểm, trái quy định "không tính dịp cao điểm đã thông báo".

**Nguyên nhân:** agent áp quy tắc giao trễ mà bỏ qua ngoại lệ; `check()` chỉ kiểm tra những gì kiểm tra được bằng dữ liệu (đơn, khách, số tiền), không kiểm tra được cách hiểu chính sách.

**Cách phát hiện:** eval có ca biên; tỉ lệ người duyệt từ chối hoàn tiền; lấy mẫu kết luận để rà soát.

**Cách sửa:** đưa quy tắc có thể tính bằng code vào code (số ngày làm việc trễ so với ngày hẹn, có rơi vào dịp cao điểm không) và cho agent kết quả tính sẵn; chỉ dẫn t3 chọn `CHUYEN_NGUOI` khi điều kiện chưa rõ; giữ duyệt hoàn tiền.

:::pitfall Code kiểm tra được gì thì để code kiểm tra
Mọi điều kiện tính được từ dữ liệu (ngày, số tiền, quyền sở hữu, hạn bảo hành) nên do code tính và kiểm tra. Để LLM tính những thứ đó là đổi một phép so sánh chắc chắn lấy một phán đoán có xác suất.
:::

### 5.2 Từ chối hoàn tiền làm khách bị bỏ quên

**Triệu chứng:** sau khi người duyệt từ chối `r-T-2001`, khách không nhận thư nào, ticket vẫn mở.

**Nguyên nhân:** thư phụ thuộc hoàn tiền; executor bỏ qua task phụ thuộc task bị từ chối; không có nhánh thay thế.

**Cách phát hiện:** báo cáo có "task bỏ qua"; ticket vẫn mở ở tuần sau.

**Cách sửa:** mỗi ticket phải kết thúc ở một trong các trạng thái có người chịu trách nhiệm (đã trả lời, đã chuyển người); thêm nhánh thay thế (mục 4.8, bài 2) và một kiểm tra cuối run: ticket nào chưa có kết thúc thì đưa vào danh sách chuyển người.

### 5.3 Bước trích cấu trúc "sáng tạo"

**Triệu chứng:** quyết định có số tiền khác với văn bản của t3, hoặc có quyết định cho ticket mà t3 không nhắc.

**Nguyên nhân:** model trích cấu trúc suy đoán phần thiếu.

**Cách phát hiện:** eval tầng trích (so cấu trúc với văn bản); `check()` bắt được phần sai dữ liệu nhưng không bắt được số tiền hợp lệ mà khác văn bản.

**Cách sửa:** chỉ dẫn trích "không thêm, không suy đoán"; tốt hơn nữa: cho t3 trả structured output trực tiếp (bỏ một bước chuyển đổi), giữ phần văn bản cho người đọc ở trường `reason`.

### 5.4 Run id không khớp chu kỳ nghiệp vụ

**Triệu chứng:** lô của thứ Hai được xử lý hai lần, hoặc lô tuần sau ghi đè run tuần trước.

**Nguyên nhân:** run id theo ngày UTC (thứ Hai 6 giờ sáng giờ Việt Nam vẫn là Chủ nhật UTC) hoặc theo thời điểm chạy.

**Cách phát hiện:** hai run cho cùng một kỳ; run id không đổi giữa hai kỳ.

**Cách sửa:** run id từ kỳ nghiệp vụ (tuần ISO theo múi giờ Asia/Ho_Chi_Minh, như capstone); khoá duy nhất trên run id trong database.

### 5.5 Chạy song song làm trạng thái ghi đè nhau

**Triệu chứng:** hai tiến trình `resume` cùng lúc (người bấm hai lần, scheduler và người cùng chạy); một task chạy hai lần, trạng thái cuối mất kết quả của một bên.

**Nguyên nhân:** lab dùng file, không có khoá; mỗi tiến trình đọc rồi ghi đè toàn bộ.

**Cách phát hiện:** sự kiện trùng cho cùng task; số lời gọi tool ghi lớn hơn số task.

**Cách sửa:** production dùng database với lease theo task (`UPDATE ... WHERE status = 'PENDING' ... RETURNING`) hoặc khoá theo run; idempotency ở tool và outbox là lớp cuối, không phải lớp duy nhất.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các lựa chọn thiết kế chính của capstone.

| Quyết định | Capstone chọn | Phương án khác | Khi nào chọn phương án khác |
|---|---|---|---|
| Lập kế hoạch | Kế hoạch mẫu + giai đoạn 2 do code sinh | Planner LLM mỗi run | Công việc mới, không lặp lại |
| Ai sinh task hành động | Code, sau khi kiểm tra | Lead agent tự giao việc | Việc chỉ đọc, không có tác dụng phụ |
| Đơn vị duyệt | Từng yêu cầu hoàn tiền | Duyệt cả lô một lần | Lô lớn, giá trị nhỏ, đã có lịch sử tốt (vẫn giữ duyệt từng cái cho giá trị lớn) |
| Số tầng agent | Một tầng worker, điều phối bằng code | Lead agent điều phối worker | Câu hỏi mở cần khám phá (bài Kiến trúc multi-agent) |
| Gửi thư | Outbox, người gửi hoặc bộ gửi riêng | Agent gửi trực tiếp | Không nên với thư tới khách |
| Lưu trạng thái | File (lab) → database | Workflow engine | Nhiều loại workflow, cần UI và retry chuẩn |
| Tự xây hay dịch vụ | Tự xây trên SDK | Dịch vụ agent được quản lý | Cần sandbox, chạy dài, đội nhỏ (bài Nền tảng agent) |

**Khi nào không dùng khuôn này:** việc chỉ cần một agent với vài tool; việc không có quy trình lặp lại; việc xác định hoàn toàn (code thường làm tốt hơn); hoặc tổ chức chưa có eval và người sở hữu: khi đó bắt đầu bằng chế độ gợi ý (agent soạn, người làm), chưa tự động hoá.

## 7. Vận hành production

Mục này liệt kê chỉ số và runbook cho hệ thống kiểu capstone.

| Chỉ số | Ý nghĩa | Cảnh báo khi (minh hoạ) |
|---|---|---|
| Run hoàn thành đúng hạn | Lô được xử lý trước 12 giờ trưa thứ Hai | Run chưa xong lúc 11 giờ |
| Tỉ lệ ticket có kết thúc (trả lời hoặc chuyển người) | Không ticket nào bị bỏ quên | < 100% |
| Tỉ lệ chuyển người | Hệ thống tự xử lý được bao nhiêu | Tăng đột biến so với 4 tuần trước |
| Tỉ lệ từ chối hoàn tiền của người duyệt | Chất lượng kết luận | > 20% |
| Tỉ lệ thư phải sửa (giai đoạn 2) | Chất lượng thư | > 15% |
| Quyết định bị `check()` chặn | Kết luận sai dữ liệu, dấu hiệu bị dẫn dắt | Bất kỳ ca nhắc đơn ngoài lô |
| Chi phí mỗi run, mỗi ticket | Ngân sách | > 80% ngân sách |
| Task thất bại, fallback model | Sức khoẻ hạ tầng | Theo xu hướng |

Runbook:

1. **Run bị treo ở chờ duyệt** (production cần cài thêm hạn duyệt, lab chưa có): quá hạn duyệt thì task chuyển `REJECTED` với ghi chú "quá hạn", ticket chuyển người; báo người duyệt.
2. **Kết luận sai hàng loạt** (tỉ lệ từ chối tăng): tắt bằng công tắc; giữ run ở trạng thái hiện tại; so phiên bản prompt, model, kế hoạch mẫu với tuần trước; quay về phiên bản trước; chạy lại eval.
3. **Có dấu hiệu bị dẫn dắt** (`check()` chặn đơn ngoài lô): giữ nguyên trạng thái, xem trace của task liên quan, xác định ticket nguồn, bổ sung ca vào eval tấn công.
4. **Hết ngân sách giữa run**: xem trace tìm task tốn bất thường (lặp, thử lại nhiều); sửa nguyên nhân; tăng ngân sách có ghi lý do; `resume`.
5. **Nhà cung cấp lỗi kéo dài**: run dừng có trạng thái; `resume` khi phục hồi; báo trưởng bộ phận nếu trễ hạn.

## 8. Góc phỏng vấn

Hai câu hỏi tổng hợp của lộ trình: thiết kế một hệ thống multi-agent tự động hoá công việc, và đưa nó từ prototype lên production.

:::interview "Thiết kế hệ thống multi-agent tự động xử lý công việc vận hành đã lên kế hoạch."
**Trả lời tốt:** làm rõ công việc, khối lượng, hành động có tác dụng phụ và mức chấp nhận rủi ro. Vì quy trình lặp lại, dùng kế hoạch mẫu đã review (DAG có cấu trúc, validate), không để LLM lập kế hoạch mỗi lần. Worker chuyên trách theo vai, mỗi worker có tool tối thiểu và hợp đồng giao việc; executor bằng code chạy song song theo phụ thuộc, kiểm tra tiêu chí, thử lại có giới hạn. Ranh giới an toàn: agent chỉ đề xuất; kết luận được trích thành cấu trúc, code kiểm tra bằng dữ liệu thật (đúng đơn, đúng khách, số tiền, căn cứ) rồi code sinh task hành động. Hành động tài chính cần người duyệt bất đồng bộ (run dừng, lưu, tiến trình thoát), approver có phạm vi trong worker, tool idempotent. Thư ra ngoài qua outbox có khoá. Trạng thái bền với checkpoint, run id theo kỳ nghiệp vụ để chạy lại an toàn. Gateway cho ngân sách, công tắc, dự phòng, giới hạn đồng thời. Một trace cho cả run. Báo cáo: số do code đếm. Kèm eval ba tầng (kết luận, thư, tấn công) và chỉ số vận hành.

**Bị trừ điểm:** một lead agent tự do giao việc và tự gọi tool hoàn tiền; không có trạng thái bền và duyệt; LLM tự tổng hợp số liệu báo cáo.
:::

:::interview "Đưa một agent từ prototype lên production: các bước và tiêu chí go-live?"
**Trả lời tốt:** đi theo giai đoạn có tiêu chí: eval offline trên dữ liệu quá khứ có đáp án; shadow trên lưu lượng thật (tool ghi giả, không gửi gì) và so với người trong vài tuần; hỗ trợ có duyệt 100%; tự động có giới hạn theo từng loại việc, vẫn duyệt hành động rủi ro cao. Checklist go-live: phạm vi và chủ sở hữu, eval trong CI có ngưỡng và eval tấn công, quyền tối thiểu, giới hạn bước và ngân sách, trang duyệt có hạn và hành vi quá hạn, idempotency đã thử với sự cố, công tắc đã diễn tập, trace và dashboard có cảnh báo, runbook, che dữ liệu nhạy cảm, ghim phiên bản và quay lại bằng cấu hình, truyền thông cho người dùng nội bộ. Nêu chỉ số theo dõi sau go-live: tỉ lệ ticket có kết thúc, chuyển người, từ chối của người duyệt, thư phải sửa, chi phí.

**Bị trừ điểm:** "demo chạy tốt nên bật"; không có shadow hay giai đoạn duyệt; không có công tắc tắt và runbook.
:::

## Key takeaways

- Công việc lặp lại dùng kế hoạch mẫu đã review; LLM đọc hiểu và viết, code điều phối và quyết định.
- Agent chỉ đề xuất; kết luận thành cấu trúc, code kiểm tra bằng dữ liệu thật rồi code sinh task hành động.
- Hành động tài chính qua duyệt bất đồng bộ; thư qua outbox có khoá; trạng thái bền, run id theo kỳ nghiệp vụ.
- Mỗi rủi ro có ít nhất hai lớp chặn: dữ liệu trong thẻ, kiểm tra code, approver có phạm vi, idempotency, ngân sách, công tắc.
- Lên production theo giai đoạn: eval offline, shadow, duyệt 100%, tự động có giới hạn; go-live theo checklist.
