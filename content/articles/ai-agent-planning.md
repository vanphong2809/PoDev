---
id: art-ai-agent-planning
slug: ai-agent-planning
title: "Agent lập kế hoạch: phân rã công việc thành DAG, duyệt, thực thi song song và lập lại kế hoạch"
summary: "Tách lập kế hoạch khỏi thực thi: kế hoạch là dữ liệu (task DAG, vai trò, tiêu chí kiểm chứng), kiểm tra bằng code, người duyệt, thực thi song song theo phụ thuộc, kiểm chứng từng task, replan; chạy công việc định kỳ."
topic: ai
subtopic: "Multi-agent & Production"
level: advanced
readTimeMin: 41
tags: [agent-planning, plan-and-execute, task-decomposition, dag, scheduled-jobs, replanning]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-29, q-ai-30]
relatedArticles: [ai-multi-agent-architecture, ai-agent-production-reliability, ai-workflow-patterns, ai-capstone-work-orchestrator]
---

Mỗi sáng thứ Hai, ba nhân viên vận hành của ShopNow mất nửa ngày để làm cùng một việc: rà ticket tồn đọng, quyết định ca nào hoàn tiền, ca nào chuyển đội vận chuyển, soạn trả lời, rồi viết báo cáo cho trưởng bộ phận. Một agent có thể làm việc này, nhưng nếu nó tự quyết định từng bước trong đầu thì không ai xem trước được nó định làm gì, không duyệt được trước khi tiền được hoàn, và khi một bước hỏng thì không biết chạy tiếp từ đâu. Bài này xây phần lõi của mục tiêu cả chủ đề: biến một mục tiêu công việc thành **kế hoạch là dữ liệu**, cho người duyệt, rồi để đội agent tự thực thi theo kế hoạch, song song, có kiểm chứng và tự lập lại kế hoạch khi có sự cố.

## 1. Tổng quan: agent lập kế hoạch là gì và tại sao cần

Mục này trả lời: vì sao để agent "tự nghĩ từng bước" không đủ cho công việc vận hành, lập kế hoạch tường minh là gì, và khi nào nên hoặc không nên dùng.

### 1.1 Vấn đề cần giải quyết

Đội **ShopNow** đã có đội agent ở bài 3.2: lead agent nhận lô ticket, tự giao việc cho các worker. Khi đưa vào công việc định kỳ hằng tuần, các vấn đề lộ ra:

- **Không xem trước được**: trưởng bộ phận muốn biết tuần này agent định hoàn tiền cho những đơn nào **trước khi** nó làm; nhưng thứ tự và nội dung công việc chỉ nằm trong suy luận của lead agent.
- **Không lặp lại được**: chạy lại cùng lô, lead chia việc khác đi; khó so sánh, khó kiểm toán.
- **Không chạy tiếp được**: tiến trình chết giữa chừng (deploy, lỗi mạng) thì phải chạy lại từ đầu, với nguy cơ làm lại những việc đã có tác dụng phụ.
- **Hỏng một bước thì hoặc dừng tất cả, hoặc ứng biến**: worker chính sách lỗi, lead có lúc dừng cả lô, có lúc tự đoán chính sách rồi giao hoàn tiền.
- **Chi phí khó dự đoán**: lead dùng model mạnh suốt cả quá trình, kể cả lúc chỉ chờ worker.

Điều cần có: một bước **lập kế hoạch** tạo ra danh sách công việc có cấu trúc mà người đọc và duyệt được, code kiểm tra được, lưu lại được; và một bộ **thực thi** chạy kế hoạch đó một cách xác định, song song, có kiểm chứng, chạy tiếp được.

### 1.2 Agent lập kế hoạch là gì

Mẫu **plan-and-execute** tách agent thành hai vai:

1. **Planner**: nhận mục tiêu và dữ liệu đầu vào, sinh ra **kế hoạch**: danh sách task, mỗi task có vai trò thực hiện, chỉ dẫn, các task phải xong trước (phụ thuộc), và tiêu chí kiểm chứng. Vì có phụ thuộc, kế hoạch là một **đồ thị có hướng không chu trình (DAG)**.
2. **Executor**: chạy các task theo thứ tự phụ thuộc, task nào sẵn sàng thì giao cho agent chuyên trách tương ứng, kiểm chứng kết quả, chuyển kết quả cho các task sau; khi có task hỏng, gọi lại planner để **lập lại kế hoạch** cho phần còn lại.

Điểm cốt lõi: kế hoạch là **dữ liệu** (JSON, record Java, dòng trong database), không phải đoạn văn trong suy luận của model.

Hình dung một dự án nhỏ ở công ty: trưởng dự án viết bảng công việc (ai làm gì, việc nào chờ việc nào, thế nào là xong), quản lý duyệt bảng trước khi bắt đầu, cả đội làm theo bảng, mỗi việc xong được kiểm tra, và cuộc họp hằng ngày điều chỉnh kế hoạch khi có việc trễ. Phép so sánh đúng ở chỗ kế hoạch là thứ được viết ra, duyệt, theo dõi; nó dừng ở chỗ "trưởng dự án" ở đây là một model, có thể lập kế hoạch hợp lý trên giấy nhưng giao việc cho một vai không có công cụ cần thiết, nên code phải kiểm tra kế hoạch trước khi chạy.

```text
 Mục tiêu + dữ liệu
       │
       ▼
 Planner (model mạnh) ──► Kế hoạch (DAG, dữ liệu) ──► Validator (code) ──► Người duyệt
                                                                              │
       ┌──────────────────────────────────────────────────────────────────────┘
       ▼
 Executor: task sẵn sàng → agent chuyên trách (song song) → kiểm chứng → lưu trạng thái
       │                                    ▲
       │ task hỏng / bị từ chối             │ kế hoạch bổ sung (đã duyệt)
       └──────────► Planner: lập lại kế hoạch cho phần còn lại
       ▼
 Báo cáo + nhật ký đầy đủ
```

### 1.3 Dùng để làm gì

- **Công việc vận hành định kỳ**: xử lý tồn đọng hằng tuần, đối soát hoàn tiền hằng tháng, rà soát đơn kẹt kho mỗi ngày.
- **Chiến dịch nhiều bước**: chuẩn bị khuyến mãi 12/12 (kiểm tra tồn kho, soạn nội dung, cập nhật FAQ, chuẩn bị kịch bản CSKH).
- **Khắc phục sự cố theo runbook**: lập kế hoạch các bước xử lý, người trực duyệt, agent thực thi phần an toàn.
- **Xử lý lô lớn có phụ thuộc**: 300 ticket, trong đó hoàn tiền phụ thuộc kết luận chính sách, trả lời khách phụ thuộc kết quả hoàn tiền.

### 1.4 Vì sao chọn lập kế hoạch tường minh (và khi nào không)

| Cách | Ai quyết định thứ tự | Xem trước, duyệt | Chạy tiếp sau sự cố | Linh hoạt | Hợp khi |
|---|---|---|---|---|---|
| Agent tự quyết từng bước (ReAct) | Model, từng bước | Không | Khó | Cao nhất | Việc ngắn, môi trường thay đổi liên tục |
| Lead agent giao việc (bài 3.2) | Model, ngầm trong suy luận | Không | Khó | Cao | Việc vừa, không cần duyệt trước |
| **Plan-and-execute** | Model lập, code thực thi | Có | Có (kế hoạch và trạng thái là dữ liệu) | Vừa (có replan) | Việc nhiều bước, có hành động cần duyệt, cần kiểm toán |
| Mẫu kế hoạch cố định | Người viết sẵn | Có (duyệt một lần) | Có | Thấp | Việc định kỳ ổn định |

Lợi ích kỹ thuật thêm: model mạnh chỉ dùng **một lần** để lập kế hoạch, phần thực thi dùng model rẻ hơn cho từng vai; các task độc lập chạy **song song** theo DAG thay vì tuần tự. Nghiên cứu như LLMCompiler (ICML 2024) cũng cho thấy lập kế hoạch các lời gọi thành DAG rồi chạy song song giảm độ trễ và chi phí so với để model quyết định từng bước.

**Khi nào không cần:** việc ngắn vài bước (một agent là đủ); môi trường thay đổi nhanh tới mức kế hoạch lỗi thời ngay sau khi lập (agent từng bước với khả năng điều chỉnh liên tục phù hợp hơn); việc mà thứ tự đã biết rõ và cố định (viết workflow hoặc mẫu kế hoạch, không cần planner).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kiến trúc multi-agent](ai-multi-agent-architecture), [Năm mẫu workflow](ai-workflow-patterns).

- **Mục 2**: thuật ngữ.
- **Mục 3**: vì sao tách lập kế hoạch và thực thi; kế hoạch là dữ liệu; planner; validator; người duyệt; thực thi theo thứ tự topo; kiểm chứng; lập lại kế hoạch; công việc định kỳ; giới hạn.
- **Mục 4**: cài đặt bằng Java (lab11): record kế hoạch, planner, validator dùng thuật toán Kahn, executor song song, verifier, chạy job tuần, replan, chạy định kỳ trong Spring Boot, mẫu kế hoạch cố định.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn dựng được hệ thống nhận mục tiêu, lập kế hoạch có cấu trúc, cho người duyệt, rồi tự động thực thi song song, có kiểm chứng và tự phục hồi; bài 3.4 làm nó bền vững khi chạy production.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Plan-and-execute** | Tách bước lập kế hoạch và bước thực thi | Planner + executor |
| **Task decomposition** | Phân rã mục tiêu thành việc con | 3 ticket → 8 task |
| **DAG** | Đồ thị có hướng không chu trình: task và quan hệ phụ thuộc | t4 hoàn tiền phụ thuộc t2 chính sách |
| **Thứ tự topo** | Thứ tự chạy sao cho mọi phụ thuộc xong trước | t1, t2 → t3, t4 → t5 |
| **Ready set** | Các task mà mọi phụ thuộc đã xong | Chạy song song |
| **Acceptance criteria** | Tiêu chí kiểm chứng kết quả task | "Có trạng thái, ngày hẹn, số ngày trễ cho đủ 3 đơn" |
| **Verifier** | Bước kiểm tra kết quả theo tiêu chí (code hoặc LLM) | Model nhỏ chấm đạt/không |
| **Validator** | Kiểm tra kế hoạch bằng code trước khi chạy | Không vòng, không phụ thuộc lạ |
| **Replanning** | Lập lại kế hoạch cho phần còn lại khi có sự cố | Chính sách bị từ chối → báo nhân viên |
| **Plan template** | Kế hoạch cố định viết sẵn, tái sử dụng | Kế hoạch tồn đọng hằng tuần |
| **Run** | Một lần thực thi kế hoạch, có mã riêng | `weekly-ops-2026-w47` |
| **Scoped approval** | Duyệt có phạm vi: chỉ cho đúng hành động đã duyệt | Chỉ hoàn tiền đơn A1029 |

**Mô hình tư duy:** planner giống **trình biên dịch**: biến yêu cầu ngôn ngữ tự nhiên thành một chương trình có cấu trúc (DAG); validator giống **bước kiểm tra kiểu**; người duyệt giống **code review**; executor giống **runtime** chạy chương trình, có lập lịch song song và xử lý lỗi. Mỗi tầng có một trách nhiệm và kiểm thử được riêng; lỗi của model ở tầng trên bị chặn ở tầng dưới trước khi gây hậu quả.

```text
  "Xử lý tồn đọng tuần 46"           t1 ORDER_ANALYST   ─┐
          │ planner                   t2 POLICY_EXPERT   ─┼─► t4 REFUND_OPS(A1029) ─┐
          ▼                           t3 ORDER_ANALYST   ─┘                          ├─► t7 REPORTER
   Kế hoạch (dữ liệu):                       └──────────► t5 CUSTOMER_WRITER ────────┤
   [{id,title,role,instructions,              t2 ────────► t6 CUSTOMER_WRITER ────────┘
     dependsOn,acceptanceCriteria}]
```

## 3. Cơ chế hoạt động

Mục này đi theo một lần chạy từ mục tiêu tới báo cáo: lập kế hoạch, kiểm tra, duyệt, thực thi, kiểm chứng, lập lại kế hoạch; rồi tới việc chạy định kỳ và những giới hạn của cách tiếp cận.

### 3.1 Vì sao tách lập kế hoạch khỏi thực thi

Năm lợi ích, mỗi cái giải quyết một vấn đề ở mục 1.1:

1. **Xem trước và duyệt**: kế hoạch là dữ liệu, hiển thị được thành bảng; người duyệt thấy toàn bộ việc sẽ làm, đặc biệt là việc có tác dụng phụ.
2. **Kiểm tra bằng code**: phụ thuộc vô lý, vai không tồn tại, quá nhiều task bị chặn trước khi tốn tiền chạy.
3. **Chạy song song theo cấu trúc**: executor biết chính xác task nào độc lập.
4. **Chạy tiếp được**: kế hoạch và trạng thái từng task lưu lại được (bài 3.4); sau sự cố, chạy tiếp từ task chưa xong.
5. **Chi phí rõ ràng**: model mạnh lập kế hoạch một lần; mỗi task dùng model của vai đó.

Cái giá: kế hoạch lập trước có thể **sai** hoặc **lỗi thời** khi thực tế khác dự kiến; vì vậy cần kiểm chứng từng task và cơ chế lập lại kế hoạch (mục 3.7, 3.8).

### 3.2 Kế hoạch là dữ liệu

Một task trong kế hoạch có sáu trường, mỗi trường có lý do:

| Trường | Lý do |
|---|---|
| `id` | Tham chiếu ổn định cho phụ thuộc, trạng thái, log, duyệt |
| `title` | Người duyệt đọc nhanh |
| `role` | Giao cho vai có sẵn (enum), không cho tên tool hay model tuỳ ý |
| `instructions` | Đủ để worker làm độc lập (worker chỉ thấy chỉ dẫn và kết quả của task phụ thuộc) |
| `dependsOn` | Tạo DAG: quyết định thứ tự và mức song song |
| `acceptanceCriteria` | Biến "xong" thành điều kiểm tra được |

Hai điều **không** để planner quyết định:

- **Có cần duyệt hay không**: suy ra bằng code từ vai (mọi task của vai có tác dụng phụ đều cần duyệt). Nếu để planner điền trường `requiresApproval`, một kế hoạch sai (hoặc bị prompt injection dẫn dắt) có thể đánh dấu hoàn tiền là "không cần duyệt".
- **Model và tool của từng vai**: cố định trong code (bài 3.2, mục 4.1). Planner chỉ chọn vai trong danh sách.

Structured output (bài 1.3) bảo đảm kế hoạch đúng **cú pháp**: đúng trường, `role` thuộc enum. Nó không bảo đảm kế hoạch **hợp lý**: đó là việc của validator, người duyệt và kiểm chứng khi chạy.

### 3.3 Planner

Planner là một lần gọi model mạnh với structured output. Prompt của planner gồm:

1. **Danh mục vai**: mỗi vai làm được gì, có tool gì, có cần duyệt không. Planner chỉ biết những năng lực được liệt kê; thiếu danh mục, nó sẽ "phát minh" vai không có.
2. **Nguyên tắc phân rã**: mỗi task một việc, một vai; việc độc lập không phụ thuộc nhau để chạy song song; hành động có hậu quả chỉ sau khi có căn cứ (hoàn tiền sau kết luận chính sách); số task trong khoảng cho phép.
3. **Mục tiêu và dữ liệu đầu vào** (danh sách ticket, số liệu tuần).

Độ chi tiết của phân rã là một đánh đổi: task quá lớn thì worker làm không tốt và khó kiểm chứng; task quá nhỏ thì tốn chi phí điều phối (mỗi task là một lần chạy agent, một lần kiểm chứng). Quy tắc thực dụng: một task là một việc mà một chuyên viên làm trong vài phút, với kết quả kiểm chứng được bằng một câu.

### 3.4 Validator: kiểm tra kế hoạch bằng code

Trước khi tốn tiền chạy và trước khi đưa người duyệt, code kiểm tra:

1. Số task trong giới hạn (ví dụ 1–10).
2. Mã task không trùng; mọi task có tiêu chí kiểm chứng.
3. Mọi phụ thuộc trỏ tới task tồn tại; không task nào phụ thuộc chính nó.
4. **Không có vòng phụ thuộc**, kiểm tra bằng thuật toán Kahn:
   - Đếm số phụ thuộc chưa xong (in-degree) của mỗi task.
   - Đưa mọi task có in-degree 0 vào hàng đợi.
   - Lấy từng task khỏi hàng đợi, đánh dấu đã thăm, giảm in-degree của các task phụ thuộc vào nó; task nào về 0 thì vào hàng đợi.
   - Nếu số task đã thăm nhỏ hơn tổng số task: còn task nằm trên vòng, kế hoạch không hợp lệ.
5. Ràng buộc nghiệp vụ: task hoàn tiền phải phụ thuộc (trực tiếp hoặc gián tiếp) vào một task chính sách; mỗi đơn tối đa một task hoàn tiền.

Kế hoạch không hợp lệ được gửi lại planner kèm **danh sách lỗi cụ thể** (một vòng sửa), hoặc báo người nếu vẫn sai.

### 3.5 Người duyệt kế hoạch

Duyệt có hai mức, phục vụ hai mục đích khác nhau:

- **Duyệt kế hoạch** (một lần, đầu run): người duyệt xem bảng task, phụ thuộc, các task cần duyệt riêng, ước tính chi phí; chấp nhận, từ chối, hoặc sửa (bỏ task, sửa chỉ dẫn). Đây là chỗ con người đặt định hướng.
- **Duyệt từng hành động** (khi task có tác dụng phụ sẵn sàng chạy): người duyệt thấy dữ kiện cụ thể đã có lúc đó (kết luận chính sách, thông tin đơn), quyết định cho hành động đó. Đây là chỗ con người kiểm soát rủi ro.

Duyệt hành động phải có **phạm vi**: khi người duyệt cho phép task "hoàn tiền đơn A1029", worker thực hiện task đó chỉ được tạo hoàn tiền cho A1029, không cho đơn nào khác dù model muốn. Phạm vi này được kiểm tra trong code thực thi tool (mục 4.4).

### 3.6 Thực thi theo thứ tự topo

Vòng lặp của executor:

1. Tính **ready set**: task đang chờ mà mọi phụ thuộc đã xong.
2. Với mỗi task sẵn sàng cần duyệt: hỏi quyết định; chưa có quyết định thì đánh dấu **chờ duyệt**; bị từ chối thì đánh dấu **bị từ chối**.
3. Chạy song song các task được phép: dựng hợp đồng giao việc từ chỉ dẫn của task, đầu vào chung và **chỉ kết quả của các task phụ thuộc** (không phải mọi kết quả), giao cho agent của vai đó.
4. Kiểm chứng kết quả (mục 3.7).
5. Lưu trạng thái (checkpoint).
6. Lặp lại tới khi không còn task chạy được: nếu còn task chờ duyệt thì **tạm dừng** (không giữ thread chờ người); nếu mọi task xong thì **hoàn thành**; còn lại là **thất bại một phần**.

```flow
title: Một lần chạy kế hoạch tồn đọng tuần
actors: Executor, Worker agent, Verifier, Người duyệt
Executor -> Worker agent: đợt 1: t1 tra 3 đơn, t2 kết luận chính sách, t3 tra lịch sử khiếu nại (song song) | Ba task không phụ thuộc gì: chạy cùng lúc.
Worker agent --> Executor: 3 kết quả
Executor -> Verifier: kiểm tra t1, t2, t3 theo tiêu chí | t3 thiếu một đơn: chưa đạt.
Verifier --> Executor: t1 đạt, t2 đạt, t3 chưa đạt (thiếu B2210)
Executor -> Worker agent: t3 lần 2, kèm góp ý "thiếu B2210" | Thử lại một lần với phản hồi cụ thể.
Executor -> Người duyệt: t4 hoàn tiền A1029 1.290.000đ, căn cứ t2 | Task có tác dụng phụ: hỏi duyệt với dữ kiện đã có.
Người duyệt --> Executor: đồng ý
Executor -> Worker agent: đợt 2: t4 (chỉ được hoàn A1029), t5 soạn thư T-2002, t6 soạn thư T-2003
Worker agent --> Executor: kết quả, đã kiểm chứng, checkpoint
Executor -> Worker agent: đợt 3: t7 báo cáo tổng hợp từ t1..t6
Executor --> Executor: hoàn thành, lưu báo cáo và nhật ký
```

Chỉ truyền kết quả của task phụ thuộc là một quyết định context engineering (bài 3.1): worker soạn thư cho ticket T-2002 không cần thấy kết quả hoàn tiền của T-2001.

### 3.7 Kiểm chứng từng task

Một task "xong" khi kết quả đạt tiêu chí, không phải khi worker nói xong. Ba lớp kiểm chứng, dùng lớp rẻ nhất làm được:

1. **Bằng code**: kết quả có đủ mã đơn không; yêu cầu hoàn tiền có thật trong hệ thống không; số tiền khớp không.
2. **Bằng LLM** (verifier, thường model nhỏ): đọc tiêu chí và kết quả, trả về đạt/không kèm lý do có cấu trúc.
3. **Bằng người**: cho task quan trọng mà máy khó đánh giá (báo cáo gửi lãnh đạo).

Không đạt thì **thử lại một lần kèm lý do** (góp ý cụ thể giúp lần sau đúng hơn nhiều so với chạy lại y nguyên); vẫn không đạt thì task **thất bại**, và mọi task phụ thuộc vào nó bị **bỏ qua** (không chạy trên dữ liệu chưa kiểm chứng). Đây là cách cô lập lỗi dây chuyền (bài 3.2, mục 3.11).

Tiêu chí kiểm chứng càng cụ thể, kiểm chứng càng tin cậy: "có kết luận cho đủ 3 đơn A1029, A5512, B2210, mỗi đơn có trạng thái và số ngày trễ" tốt hơn nhiều "kết luận tình trạng các đơn".

### 3.8 Lập lại kế hoạch

Khi kế hoạch không thể hoàn thành như dự kiến (task thất bại, hành động bị từ chối, xuất hiện thông tin mới), executor gọi lại planner với:

1. Mục tiêu và dữ liệu đầu vào ban đầu.
2. **Tiến độ**: task nào đã xong (kèm kết quả), task nào hỏng hoặc bị từ chối (kèm lý do).
3. Chỉ dẫn: chỉ lập task cho phần còn thiếu, dùng mã mới, không làm lại việc đã xong; hành động bị người từ chối thì không lập lại mà chuyển thành việc báo nhân viên.

Kế hoạch bổ sung đi qua cùng quy trình: validator, người duyệt, executor.

```flow
title: Lập lại kế hoạch khi hành động bị từ chối
actors: Executor, Planner, Người duyệt
Executor -> Executor: t4 hoàn tiền A1029 bị người duyệt từ chối ("khách đã nhận hàng hôm qua") | Thông tin mới mà kế hoạch ban đầu không có.
Executor -> Executor: t5 (soạn thư báo đã hoàn tiền) phụ thuộc t4 → bỏ qua | Không chạy trên tiền đề đã sai.
Executor -> Planner: tiến độ: t1,t2,t3,t6 xong (kèm kết quả); t4 bị từ chối (lý do); t5 bỏ qua
Planner --> Executor: kế hoạch bổ sung: r1 xác minh lại việc giao A1029, r2 soạn thư phù hợp, r3 cập nhật báo cáo | Mã mới, không lặp việc đã xong.
Executor -> Người duyệt: duyệt kế hoạch bổ sung
Người duyệt --> Executor: đồng ý
Executor -> Executor: chạy r1 → r2 → r3
note: Giới hạn số lần lập lại (1–2); vượt quá thì chuyển toàn bộ cho nhân viên kèm nhật ký.
```

Luôn **giới hạn số lần lập lại**: một kế hoạch cứ hỏng và lập lại là dấu hiệu mục tiêu vượt khả năng của đội agent, cần con người.

### 3.9 Công việc định kỳ đã lên kế hoạch

Với việc lặp lại theo lịch (tồn đọng thứ Hai, đối soát cuối tháng), có hai cách, và cách thứ nhất thường tốt hơn:

**Cách 1 – Mẫu kế hoạch cố định**: con người (hoặc planner, một lần) soạn kế hoạch mẫu, review và duyệt **một lần**; mỗi kỳ, executor chạy mẫu với dữ liệu mới. LLM chỉ làm việc **bên trong** từng task. Đây thực chất là workflow (bài 2.5) có các bước là agent: xác định, rẻ, dễ kiểm toán.

**Cách 2 – Planner mỗi kỳ**: mỗi kỳ planner lập kế hoạch mới theo dữ liệu kỳ đó; người duyệt kế hoạch mỗi kỳ. Linh hoạt hơn khi công việc mỗi kỳ khác nhau nhiều (chiến dịch, điều tra sự cố).

Cơ chế chạy theo lịch, chung cho cả hai cách:

1. **Lịch** (cron) theo múi giờ nghiệp vụ (Asia/Ho_Chi_Minh), không theo múi giờ máy chủ.
2. **Mã run theo kỳ** (`weekly-ops-2026-w47`): chạy lại trong cùng kỳ không tạo run thứ hai (idempotent).
3. **Không chạy chồng**: nhiều instance của service đều có scheduler; dùng khoá phân tán (advisory lock của PostgreSQL, ShedLock) để chỉ một instance chạy.
4. **Bỏ lỡ lịch** (service tắt đúng giờ chạy): quy định rõ có chạy bù không, chạy bù tối đa bao lâu sau.
5. **Thông báo** cho người duyệt khi có việc cần duyệt; run tạm dừng, không giữ tài nguyên khi chờ (bài 3.4).

### 3.10 Giới hạn của lập kế hoạch bằng LLM

- **Năng lực tưởng tượng**: planner giao việc cho vai không có tool cần thiết ("REPORTER gửi email cho khách"). Danh mục vai trong prompt và validator giảm, không loại bỏ; kiểm chứng khi chạy sẽ bắt phần còn lại.
- **Phân rã quá mức hoặc quá thô**: đo số task và tỉ lệ task thất bại; điều chỉnh nguyên tắc trong prompt.
- **Kế hoạch lỗi thời**: dữ liệu thay đổi giữa lúc lập và lúc chạy (khách đã nhận hàng); kiểm chứng và lập lại kế hoạch xử lý.
- **Chi phí lập kế hoạch**: một lần gọi model mạnh với effort cao; không đáng cho việc ba bước.
- **Kế hoạch đẹp chưa chắc đúng**: một kế hoạch đọc hợp lý vẫn có thể bỏ sót ticket; kiểm tra độ phủ bằng code (mọi ticket đầu vào phải xuất hiện trong ít nhất một task).

## 4. Sử dụng trong thực tế

Mục này cài đặt plan-and-execute bằng Java (lab11), dùng lại các agent chuyên trách của bài 3.2; sau đó chạy job tồn đọng tuần, lập lại kế hoạch, và đưa job vào Spring Boot theo lịch.

### 4.1 Kế hoạch là record Java

Kế hoạch là record, dùng trực tiếp làm schema của structured output. Mô tả trường đi vào schema để planner hiểu ý nghĩa:

```java
public record Plan(
        @JsonPropertyDescription("Mục tiêu tổng, nhắc lại ngắn gọn") String goal,
        @JsonPropertyDescription("Từ 2 đến 10 task") List<PlanTask> tasks) {

    public record PlanTask(
            @JsonPropertyDescription("Mã ngắn duy nhất: t1, t2, ...") String id,
            @JsonPropertyDescription("Tên việc, tối đa 12 từ") String title,
            @JsonPropertyDescription("Vai trò thực hiện") Role role,
            @JsonPropertyDescription("Chỉ dẫn đủ để làm độc lập: dùng dữ liệu nào, ra kết quả gì") String instructions,
            @JsonPropertyDescription("Mã các task phải xong trước; rỗng nếu làm ngay được") List<String> dependsOn,
            @JsonPropertyDescription("Tiêu chí kiểm chứng kết quả: cụ thể, kiểm tra được") String acceptanceCriteria) {

        /** Chính sách trong CODE, không để planner quyết: việc có tác dụng phụ luôn cần người duyệt. */
        public boolean requiresApproval() {
            return role == Role.REFUND_OPS;
        }
    }
}
```

`Role` là enum của bài 3.2, nên planner chỉ có thể chọn vai có thật. `requiresApproval()` là method, không phải trường: nó không nằm trong schema, planner không điền được. Record cũng tuần tự hoá thẳng ra JSON để lưu (bài 3.4).

### 4.2 Planner

Prompt planner mô tả danh mục vai và nguyên tắc phân rã; lời gọi là structured output với model mạnh:

```java
static final String SYSTEM = """
        Bạn lập kế hoạch công việc cho đội agent CSKH của ShopNow. Chỉ lập kế hoạch, không tự làm.
        Vai trò có sẵn:
        - ORDER_ANALYST: tra đơn và vận chuyển (có tool).
        - POLICY_EXPERT: tra chính sách, kết luận quyền lợi (có tool).
        - REFUND_OPS: tạo yêu cầu hoàn tiền chờ duyệt cho MỘT đơn (có tool, cần người duyệt).
        - CUSTOMER_WRITER: soạn trả lời khách từ dữ kiện của các task trước.
        - REPORTER: viết báo cáo tổng hợp cho trưởng bộ phận.
        Nguyên tắc:
        - Mỗi task một việc, một vai; chỉ dẫn đủ để làm độc lập (worker chỉ thấy chỉ dẫn và kết quả các task phụ thuộc).
        - Việc độc lập thì không phụ thuộc nhau, để chạy song song.
        - Hoàn tiền chỉ sau khi đã có kết luận chính sách cho đơn đó; mỗi đơn một task REFUND_OPS.
        - Tiêu chí kiểm chứng cụ thể, kiểm tra được bằng cách đọc kết quả.
        - Từ 2 đến 10 task.""";

public static Plan plan(String goal, String inputs) {
    return Llm.structured(Plan.class, Llm.MODEL, SYSTEM,
            "<goal>" + goal + "</goal>\n<inputs>\n" + inputs + "\n</inputs>");
}
```

Điểm quyết định: câu "worker chỉ thấy chỉ dẫn và kết quả các task phụ thuộc" khiến planner viết chỉ dẫn tự đủ; quy tắc "mỗi đơn một task REFUND_OPS" làm phạm vi duyệt rõ ràng (một quyết định cho một đơn). Trong production, nên tăng effort cho planner (lập kế hoạch là bước quyết định chất lượng) và đo chất lượng kế hoạch bằng bộ mục tiêu mẫu.

### 4.3 Validator với thuật toán Kahn

Phần kiểm tra vòng phụ thuộc:

```java
static boolean hasCycle(Plan plan) {
    Map<String, Integer> inDegree = new HashMap<>();
    Map<String, List<String>> dependents = new HashMap<>();
    plan.tasks().forEach(t -> {
        inDegree.put(t.id(), t.dependsOn().size());
        t.dependsOn().forEach(d -> dependents.computeIfAbsent(d, k -> new ArrayList<>()).add(t.id()));
    });
    Deque<String> queue = new ArrayDeque<>();
    inDegree.forEach((id, deg) -> { if (deg == 0) queue.add(id); });
    int visited = 0;
    while (!queue.isEmpty()) {
        String id = queue.poll();
        visited++;
        for (String next : dependents.getOrDefault(id, List.of())) {
            if (inDegree.merge(next, -1, Integer::sum) == 0) queue.add(next);
        }
    }
    return visited != plan.tasks().size();          // còn task chưa thăm: chúng nằm trên vòng
}
```

`validate` gọi hàm này sau khi đã kiểm tra mã trùng, phụ thuộc không tồn tại, tự phụ thuộc và thiếu tiêu chí, trả về danh sách lỗi đọc được. Viết unit test cho validator với các kế hoạch tay: hợp lệ, có vòng t1→t2→t1, phụ thuộc t9 không tồn tại. Đây là phần **xác định** của hệ thống, test như mọi code thường.

### 4.4 Executor song song với duyệt có phạm vi

Vòng chính của `PlanExecutor` (rút gọn; bản đầy đủ trong lab):

```java
while (true) {
    skipDependentsOfBroken(plan, states, hooks);           // không chạy trên tiền đề đã hỏng
    List<PlanTask> runnable = new ArrayList<>();
    for (PlanTask t : plan.tasks()) {
        TaskState s = states.get(t.id());
        boolean ready = (s.status == Status.PENDING || s.status == Status.WAITING_APPROVAL)
                && t.dependsOn().stream().allMatch(d -> states.get(d).status == Status.DONE);
        if (!ready) continue;
        if (t.requiresApproval()) {
            Decision d = hooks.approval(t);
            if (d == Decision.PENDING) { s.status = Status.WAITING_APPROVAL; continue; }
            if (d == Decision.REJECTED) { s.status = Status.REJECTED; s.note = "Người duyệt từ chối"; continue; }
        }
        runnable.add(t);
    }
    if (runnable.isEmpty()) {
        hooks.checkpoint(states);
        if (states.values().stream().anyMatch(s -> s.status == Status.WAITING_APPROVAL)) return RunStatus.PAUSED;
        return states.values().stream().allMatch(s -> s.status == Status.DONE) ? RunStatus.COMPLETED : RunStatus.FAILED;
    }
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        runnable.forEach(t -> pool.submit(() -> runOne(plan, t, states, hooks)));
    }                                                      // close() chờ cả đợt xong
    hooks.checkpoint(states);
}
```

Trong `runOne`, hợp đồng giao việc chỉ chứa kết quả của các task phụ thuộc, và worker nhận một **approver có phạm vi**:

```java
// Task đã được duyệt ở cấp kế hoạch: worker chỉ được tạo hoàn tiền cho đơn có trong chỉ dẫn của task
Agent.Approver scoped = (tool, args) -> args.get("order_id") instanceof String orderId
        && !orderId.isBlank()
        && t.instructions().contains(ShopNowData.normalize(orderId));
Agent.Result r = Specialists.create(t.role(), scoped).run(contract.render());
```

Các điểm quyết định:

- **`Hooks` tách chính sách duyệt và lưu trữ khỏi thuật toán**: lab11 dùng hook hỏi trên console; lab12 dùng hook đọc quyết định từ kho và lưu trạng thái xuống đĩa, không sửa executor.
- **Chờ duyệt thì trả về `PAUSED`**, không chặn thread hàng giờ chờ người.
- **Duyệt có phạm vi trong code**: dù worker REFUND_OPS bị dẫn dắt gọi hoàn tiền cho đơn khác, approver từ chối vì mã đơn không có trong chỉ dẫn của task đã được duyệt.
- **Trạng thái là dữ liệu thuần** (`TaskState` với trường public), sẵn sàng lưu và nạp lại.

### 4.5 Verifier

Verifier là một lần gọi model nhỏ với structured output; prompt yêu cầu khắt khe và chỉ dựa vào nội dung kết quả:

```java
public record Verdict(boolean pass, @JsonPropertyDescription("Lý do ngắn, chỉ ra tiêu chí chưa đạt") String reason) {}

Verdict v = Llm.structured(Verdict.class, Llm.FAST_MODEL,
        "Kiểm tra kết quả có đạt tiêu chí không. Khắt khe, chỉ dựa vào nội dung kết quả.",
        "<criteria>" + t.acceptanceCriteria() + "</criteria>\n<result>" + r.answer() + "</result>");
if (v.pass()) {
    s.status = Status.DONE;
    s.output = r.answer();
} else {
    fail(t, s, v.reason(), hooks);      // lần 1: về PENDING kèm lý do để thử lại; lần 2: FAILED
}
```

Ghép kiểm chứng bằng code trước verifier LLM cho những gì kiểm tra được chắc chắn. Ví dụ cho task REFUND_OPS: sau khi worker xong, code kiểm tra `ShopNowData.refunds()` có yêu cầu cho đúng đơn trong chỉ dẫn; nếu worker nói đã tạo mà hệ thống không có, task thất bại bất kể verifier LLM nói gì.

### 4.6 Chạy job tồn đọng tuần

`WeeklyOpsJob` nối các phần: planner → validator → in kế hoạch → người duyệt → executor. Kế hoạch planner tạo cho 3 ticket có dạng (minh hoạ; mỗi lần chạy có thể khác):

```text
Kế hoạch: Xử lý tồn đọng CSKH tuần 46 ...
  t1   ORDER_ANALYST    Tra trạng thái 3 đơn A1029, A5512, B2210               sau []
  t2   POLICY_EXPERT    Kết luận quyền lợi cho 3 tình huống                    sau []
  t3   REFUND_OPS       Tạo hoàn tiền đơn A1029 nếu đủ điều kiện               sau [t1, t2]  [CẦN DUYỆT]
  t4   CUSTOMER_WRITER  Soạn trả lời T-2001 (A1029)                            sau [t3]
  t5   CUSTOMER_WRITER  Soạn trả lời T-2002 (A5512)                            sau [t1, t2]
  t6   CUSTOMER_WRITER  Soạn trả lời T-2003 (B2210)                            sau [t1, t2]
  t7   REPORTER         Báo cáo tổng hợp tuần cho trưởng bộ phận               sau [t3, t4, t5, t6]
Duyệt kế hoạch này? (y/n): y
  ▶ t1 ORDER_ANALYST: Tra trạng thái 3 đơn ... (lần 1)
  ▶ t2 POLICY_EXPERT: Kết luận quyền lợi cho 3 tình huống (lần 1)
  ✔ t1 đạt ($0.0042)
  ✔ t2 đạt ($0.0051)
  [DUYỆT TASK] t3 Tạo hoàn tiền đơn A1029 nếu đủ điều kiện — ... (y/n): y
  ▶ t3 REFUND_OPS ... ▶ t5 CUSTOMER_WRITER ... ▶ t6 CUSTOMER_WRITER ...
  ...
Kết quả: COMPLETED
```

Đọc kết quả: DAG có 4 mức (t1,t2 → t3,t5,t6 → t4 → t7); 7 task chạy trong 4 đợt thay vì 7 bước tuần tự; người duyệt quyết định hai lần (kế hoạch, và hoàn tiền với dữ kiện cụ thể). So với lead agent ở bài 3.2, cùng việc nhưng giờ có một tài liệu (kế hoạch) để duyệt, lưu, so sánh giữa các tuần.

### 4.7 Lập lại kế hoạch

Khi run kết thúc `FAILED` (task hỏng hoặc bị từ chối), job gọi `Planner.replan` một lần với tiến độ:

```java
public static Plan replan(Plan original, Map<String, TaskState> states, String inputs) {
    StringBuilder done = new StringBuilder();
    original.tasks().forEach(t -> {
        TaskState s = states.get(t.id());
        done.append("- ").append(t.id()).append(" ").append(t.title()).append(": ").append(s.status)
            .append(s.status == Status.DONE ? " → " + s.output : " (" + s.note + ")").append('\n');
    });
    return Llm.structured(Plan.class, Llm.MODEL, SYSTEM + """

            Đây là lần LẬP LẠI kế hoạch: một số task đã xong, một số thất bại hoặc bị từ chối.
            Chỉ lập task cho phần còn thiếu để đạt mục tiêu, dùng mã mới (r1, r2, ...), không lặp việc đã xong.
            Nếu một hành động bị người duyệt từ chối, không lập lại hành động đó; thay bằng việc báo cho nhân viên.""",
            "<goal>" + original.goal() + "</goal>\n<inputs>\n" + inputs + "\n</inputs>\n<progress>\n" + done + "</progress>");
}
```

Thử bằng cách từ chối t3 ở bước duyệt: t4 (phụ thuộc t3) bị bỏ qua, run thất bại một phần; kế hoạch bổ sung thường gồm "soạn trả lời T-2001 giải thích yêu cầu đang được nhân viên xem xét" và "cập nhật báo cáo", không có hoàn tiền. Kế hoạch bổ sung lại đi qua validator và người duyệt. Job chỉ lập lại **một lần**; nếu vẫn hỏng, chuyển toàn bộ cho nhân viên kèm nhật ký.

### 4.8 Chạy định kỳ trong Spring Boot

Job tồn đọng chạy 8 giờ sáng thứ Hai giờ Việt Nam, chỉ một instance, mỗi tuần một run:

```java
@Component
public class WeeklyBacklogScheduler {
    private static final Logger log = LoggerFactory.getLogger(WeeklyBacklogScheduler.class);
    private final JdbcTemplate jdbc;
    private final PlanRunService runs;            // lập kế hoạch, lưu, thông báo người duyệt (bài 3.4)

    public WeeklyBacklogScheduler(JdbcTemplate jdbc, PlanRunService runs) {
        this.jdbc = jdbc;
        this.runs = runs;
    }

    @Scheduled(cron = "0 0 8 * * MON", zone = "Asia/Ho_Chi_Minh")
    public void weeklyBacklog() {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
        String runId = "weekly-ops-%d-w%02d".formatted(today.get(IsoFields.WEEK_BASED_YEAR),
                today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
        Boolean locked = jdbc.queryForObject("SELECT pg_try_advisory_xact_lock(hashtext(?))", Boolean.class, runId);
        if (!Boolean.TRUE.equals(locked)) {
            return;                                // instance khác đang xử lý tuần này
        }
        if (runs.exists(runId)) {
            log.info("{} đã tồn tại, bỏ qua", runId);   // idempotent: chạy lại trong tuần không tạo run mới
            return;
        }
        runs.startFromTemplate(runId, "weekly-backlog.v3", runs.collectBacklogInputs(today));
    }
}
```

Các điểm quyết định:

- **`zone` tường minh**: máy chủ thường chạy UTC; thiếu `zone`, job chạy lúc 15 giờ giờ Việt Nam.
- **`pg_try_advisory_xact_lock` trong transaction** (đánh dấu method `@Transactional` hoặc chạy trong `TransactionTemplate`): khoá tự nhả khi transaction kết thúc; chỉ một instance qua được. Thư viện ShedLock là lựa chọn tương đương.
- **Mã run theo tuần ISO** làm khoá idempotent, kết hợp kiểm tra `exists`.
- **Không chạy agent trong thread của scheduler** lâu: `startFromTemplate` lưu run và đẩy vào hàng đợi; worker chạy executor; run tạm dừng khi chờ duyệt và chạy tiếp khi có quyết định (bài 3.4).

### 4.9 Mẫu kế hoạch cố định

Với tồn đọng hằng tuần, công việc ổn định nên dùng **mẫu kế hoạch** lưu trong repo, review như code:

```json
{
  "goal": "Xử lý tồn đọng CSKH hằng tuần",
  "tasks": [
    { "id": "t1", "title": "Tra trạng thái mọi đơn trong lô", "role": "ORDER_ANALYST",
      "instructions": "Với mỗi ticket trong <inputs>, tra đơn và vận chuyển...", "dependsOn": [],
      "acceptanceCriteria": "Mỗi mã đơn trong <inputs> có trạng thái, ngày hẹn, số ngày trễ" },
    { "id": "t2", "title": "Kết luận quyền lợi từng ticket", "role": "POLICY_EXPERT",
      "instructions": "...", "dependsOn": [],
      "acceptanceCriteria": "Mỗi ticket có kết luận và mã mục chính sách" },
    { "id": "t3", "title": "Lập danh sách đề xuất hoàn tiền", "role": "POLICY_EXPERT",
      "instructions": "...", "dependsOn": ["t1", "t2"],
      "acceptanceCriteria": "Danh sách đơn đủ điều kiện, kèm căn cứ" }
  ]
}
```

Phần "một task hoàn tiền cho mỗi đơn" có số lượng thay đổi mỗi tuần, nên mẫu sinh **task động** từ kết quả của t3 bằng code (mỗi đơn trong danh sách đề xuất thành một task REFUND_OPS cần duyệt). Executor không đổi: nó chạy một `Plan`, bất kể kế hoạch đến từ planner hay từ mẫu. Kết hợp này cho đúng điều đội vận hành cần: **khung công việc xác định, đã duyệt một lần**; phần linh hoạt (tra cứu, kết luận, soạn thư) do agent làm bên trong từng task; hành động tốn tiền luôn qua người.

### 4.10 Thực hành

**Lab 11** (gói `com.shopnow.ai.lab11`):

1. Chạy `WeeklyOpsJob`, duyệt kế hoạch và duyệt hoàn tiền. Ghi lại kế hoạch, số đợt chạy, chi phí từng task.
2. Chạy lại, lần này từ chối hoàn tiền; quan sát task bị bỏ qua và kế hoạch bổ sung.
3. Viết unit test cho `Planner.validate` với 5 kế hoạch tay (hợp lệ, vòng, phụ thuộc lạ, mã trùng, thiếu tiêu chí).
4. Thêm kiểm tra độ phủ vào validator: mọi mã đơn trong đầu vào phải xuất hiện trong ít nhất một task.
5. Thêm kiểm chứng bằng code cho task REFUND_OPS (mục 4.5): yêu cầu hoàn tiền phải có thật trong `ShopNowData.refunds()`.
6. Viết mẫu kế hoạch cố định (mục 4.9) dạng JSON, nạp bằng Jackson thành `Plan` và chạy bằng `PlanExecutor` thay cho planner. So sánh chi phí và độ ổn định qua 3 lần chạy.

**Hoàn thành khi:** từ một mục tiêu, hệ thống của bạn lập kế hoạch, chặn được kế hoạch sai bằng code, chờ người duyệt, thực thi song song theo phụ thuộc, kiểm chứng từng task, lập lại kế hoạch khi bị từ chối; và bạn chạy được cùng việc bằng mẫu kế hoạch cố định.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây xuất hiện khi kế hoạch của LLM được tin như kế hoạch của người.

### 5.1 Kế hoạch giao việc cho vai không làm được

**Triệu chứng:** task "REPORTER gửi email báo cáo cho trưởng bộ phận" chạy xong với kết quả "Đã gửi email", nhưng không email nào được gửi.

**Nguyên nhân:** planner tưởng tượng năng lực; REPORTER không có tool gửi email, model của worker viết câu "đã gửi" như kết quả.

**Cách phát hiện:** verifier kiểm tra tiêu chí có thể kiểm chứng bằng hệ thống (có bản ghi email không); validator so khớp động từ hành động với danh mục năng lực của vai.

**Cách sửa:** danh mục vai trong prompt planner nói rõ vai làm được và **không** làm được gì; hành động có tác dụng phụ chỉ có ở vai có tool tương ứng; kiểm chứng bằng code cho mọi task hành động.

### 5.2 Verifier dễ dãi, task sai được đánh dấu xong

**Triệu chứng:** báo cáo tuần ghi "đã xử lý 3 ticket", nhưng một ticket không có trả lời nào được soạn.

**Nguyên nhân:** tiêu chí mơ hồ ("soạn trả lời cho khách"); verifier thấy có văn bản là đạt.

**Cách phát hiện:** kiểm tra độ phủ bằng code ở cuối run (mọi ticket đầu vào có kết quả tương ứng); đối chiếu mẫu với người đọc.

**Cách sửa:** tiêu chí liệt kê cụ thể (theo mã ticket); kiểm chứng bằng code trước verifier LLM; verifier nhận cả đầu vào để biết phải có những gì.

### 5.3 Job định kỳ chạy hai lần

**Triệu chứng:** sáng thứ Hai, trưởng bộ phận nhận hai yêu cầu duyệt kế hoạch giống nhau; một số ticket được trả lời hai lần.

**Nguyên nhân:** service chạy 3 instance, mỗi instance có scheduler; không có khoá; mã run sinh ngẫu nhiên.

**Cách phát hiện:** đếm run theo kỳ; log scheduler theo instance.

**Cách sửa:** khoá phân tán; mã run theo kỳ (idempotent); tool có tác dụng phụ idempotent (gửi trả lời theo khoá ticket + kỳ).

:::pitfall Lịch chạy định kỳ cộng với nhiều instance bằng chạy trùng
Mọi `@Scheduled` trong một service chạy nhiều bản sao sẽ chạy ở mọi bản sao. Với job do agent thực hiện, chạy trùng nghĩa là chi phí gấp đôi và hành động gấp đôi. Khoá phân tán và mã run theo kỳ là bắt buộc, không phải tuỳ chọn.
:::

### 5.4 Lập lại kế hoạch không dừng

**Triệu chứng:** một run kéo dài 3 giờ, lập lại kế hoạch 9 lần, tốn hơn 10 đô la, vẫn chưa xong.

**Nguyên nhân:** phụ thuộc bên ngoài lỗi (order-service sập); mỗi kế hoạch mới đều cần tra đơn và đều hỏng; không có giới hạn số lần lập lại.

**Cách phát hiện:** metric số lần lập lại mỗi run; chi phí mỗi run.

**Cách sửa:** giới hạn 1–2 lần lập lại; phân biệt lỗi hệ thống (dừng run, chờ phụ thuộc phục hồi, chạy tiếp từ checkpoint) với lỗi nghiệp vụ (lập lại kế hoạch); ngân sách cho cả run.

### 5.5 Phân rã quá mức

**Triệu chứng:** kế hoạch cho 3 ticket có 15 task (mỗi ticket 5 task: tra đơn, tra vận chuyển, tra chính sách, kết luận, soạn thư); chi phí và thời gian gấp 3 lần lead agent.

**Nguyên nhân:** prompt planner không có giới hạn và nguyên tắc về độ lớn task; mỗi task có chi phí điều phối riêng (một lần chạy agent, một lần kiểm chứng).

**Cách phát hiện:** phân phối số task mỗi kế hoạch theo kích thước đầu vào; chi phí điều phối so với chi phí làm việc.

**Cách sửa:** giới hạn số task trong validator; nguyên tắc "một task là việc vài phút của một chuyên viên"; gộp việc cùng loại cho nhiều đối tượng thành một task (tra 3 đơn trong một task).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các cách điều khiển công việc nhiều bước.

| Tiêu chí | Agent từng bước | Lead agent giao việc | Plan-and-execute | Mẫu kế hoạch cố định |
|---|---|---|---|---|
| Xem trước, duyệt | Không | Không | Có, mỗi run | Có, một lần |
| Lặp lại giống nhau | Thấp | Thấp | Vừa | Cao |
| Chạy tiếp sau sự cố | Khó | Khó | Có | Có |
| Thích ứng tình huống mới | Cao | Cao | Vừa (replan) | Thấp |
| Chi phí | Theo số bước | Lead + worker | Planner một lần + worker | Thấp nhất |
| Hợp với | Việc ngắn, khám phá | Việc vừa, không cần duyệt | Việc nhiều bước, cần duyệt, kiểm toán | Việc định kỳ ổn định |

```text
 Việc có lặp lại theo lịch với cấu trúc ổn định?
  ├─ Có → Mẫu kế hoạch cố định (LLM chỉ làm trong từng task)
  └─ Không
      ├─ Nhiều bước, có hành động cần duyệt, cần kiểm toán? → Plan-and-execute
      ├─ Việc vừa, các phần độc lập, không cần duyệt trước? → Lead agent giao việc
      └─ Việc ngắn, môi trường thay đổi liên tục?            → Agent từng bước
```

| Quyết định | Khi nào |
|---|---|
| **Dùng** plan-and-execute | Việc nhiều bước có phụ thuộc, hành động tốn tiền, cần người duyệt và nhật ký |
| **Cân nhắc** mẫu cố định | Việc lặp lại ổn định: rẻ hơn, xác định hơn |
| **Không dùng** | Việc vài bước; môi trường thay đổi nhanh hơn chu kỳ lập kế hoạch |

## 7. Vận hành production

Mục này liệt kê những gì cần đo cho hệ thống lập kế hoạch.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Tỉ lệ kế hoạch qua validator lần đầu | Chất lượng planner | < 90% |
| Tỉ lệ kế hoạch được duyệt không sửa | Kế hoạch có hợp ý người không | < 80% |
| Số task mỗi kế hoạch theo kích thước đầu vào | Phân rã quá mức | Tăng bất thường |
| Tỉ lệ task chưa đạt lần đầu, thất bại hẳn | Chất lượng worker, tiêu chí | > 15% / > 5% |
| Số lần lập lại kế hoạch mỗi run | Độ ổn định | > 1 thường xuyên |
| Thời gian chờ duyệt | Người duyệt có phải nút thắt | p95 > 4 giờ trong giờ làm việc |
| Chi phí và thời gian mỗi run | Ngân sách | Vượt 2 lần trung bình |

Checklist:

- Kế hoạch có schema; vai là enum; quyết định cần duyệt nằm trong code.
- Validator có unit test; kiểm tra độ phủ đầu vào.
- Duyệt kế hoạch và duyệt hành động tách biệt; duyệt có phạm vi.
- Kiểm chứng bằng code trước verifier LLM; thử lại có góp ý, tối đa 2 lần.
- Lập lại kế hoạch có giới hạn; lỗi hệ thống không kích hoạt lập lại.
- Job định kỳ: múi giờ, khoá phân tán, mã run theo kỳ, quy tắc chạy bù.

## 8. Góc phỏng vấn

Câu hỏi lập kế hoạch thường xuất hiện ở vòng thiết kế hệ thống agent: "tự động hoá quy trình X bằng agent thế nào".

:::interview "Agent lập kế hoạch và phân rã công việc thế nào?"
**Trả lời tốt:** tôi tách planner và executor. Planner (model mạnh, structured output) nhận mục tiêu và dữ liệu, sinh kế hoạch là dữ liệu: danh sách task có id, vai (enum từ danh mục có sẵn), chỉ dẫn tự đủ, phụ thuộc và tiêu chí kiểm chứng, tạo thành DAG. Code kiểm tra kế hoạch: giới hạn số task, mã trùng, phụ thuộc lạ, vòng (thuật toán Kahn), độ phủ đầu vào; quyết định task nào cần duyệt nằm trong code theo vai. Người duyệt kế hoạch. Executor chạy theo thứ tự topo: task sẵn sàng chạy song song, mỗi task giao cho agent của vai với hợp đồng chỉ gồm kết quả của task phụ thuộc; kiểm chứng bằng code rồi bằng verifier, thử lại một lần có góp ý; hỏng thì bỏ qua task phụ thuộc. Khi kế hoạch không hoàn thành, lập lại kế hoạch cho phần còn lại với tiến độ, có giới hạn số lần.

**Bị trừ điểm:** "để agent tự nghĩ các bước"; kế hoạch dạng văn bản tự do; để planner tự đánh dấu việc nào cần duyệt.
:::

:::interview "Tự động hoá một công việc vận hành định kỳ bằng agent: bạn thiết kế thế nào để an toàn và kiểm soát được?"
**Trả lời tốt:** với việc ổn định, tôi dùng mẫu kế hoạch cố định, review như code và duyệt một lần; LLM chỉ làm bên trong từng task (tra cứu, kết luận, soạn thảo), task động sinh bằng code. Với việc thay đổi mỗi kỳ, planner lập kế hoạch và người duyệt mỗi kỳ. Lịch chạy theo múi giờ nghiệp vụ, khoá phân tán để chỉ một instance chạy, mã run theo kỳ để idempotent. Kế hoạch và trạng thái lưu bền, run tạm dừng khi chờ duyệt và chạy tiếp khi có quyết định hoặc sau sự cố. Hành động tốn tiền luôn qua người duyệt với phạm vi cụ thể, tool có tác dụng phụ idempotent. Kiểm chứng từng task bằng code và LLM; báo cáo cuối lấy số liệu từ hệ thống. Theo dõi chi phí, tỉ lệ thất bại, số lần lập lại, thời gian chờ duyệt.

**Bị trừ điểm:** chỉ nói `@Scheduled` gọi agent; không nói chạy trùng, chạy tiếp sau sự cố, duyệt hành động.
:::

## Key takeaways

- Tách planner và executor: kế hoạch là dữ liệu (DAG task có vai, chỉ dẫn, phụ thuộc, tiêu chí) để xem trước, duyệt, lưu và chạy tiếp.
- Code kiểm tra kế hoạch (vòng, phụ thuộc, giới hạn, độ phủ); việc nào cần duyệt do code quyết định theo vai, không do planner.
- Executor chạy song song theo thứ tự topo, chỉ truyền kết quả task phụ thuộc, kiểm chứng bằng code rồi LLM, thử lại có góp ý.
- Hỏng hay bị từ chối thì bỏ qua task phụ thuộc và lập lại kế hoạch cho phần còn lại, có giới hạn số lần.
- Việc định kỳ ổn định dùng mẫu kế hoạch cố định; lịch theo múi giờ, khoá phân tán, mã run theo kỳ.
