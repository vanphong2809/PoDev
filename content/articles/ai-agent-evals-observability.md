---
id: art-ai-agent-evals-observability
slug: ai-agent-evals-observability
title: "Đánh giá và quan sát agent: task, grader, pass@k, pass^k, tracing theo OpenTelemetry"
summary: "Đo agent bằng số thay vì cảm giác: cấu trúc một eval, chấm kết quả thay vì đường đi, grader bằng code, LLM và người, pass@k và pass^k, eval trong CI; tracing chuẩn gen_ai, metric, đọc transcript; cài đặt bằng Java."
topic: ai
subtopic: "Multi-agent & Production"
level: advanced
readTimeMin: 35
tags: [agent-evals, llm-as-judge, pass-at-k, tracing, opentelemetry, observability]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-33, q-ai-34]
relatedArticles: [ai-agent-production-reliability, ai-prompt-engineering, ai-rag, ai-multi-agent-architecture, ai-agent-platform, ai-agent-production-incidents]
---

Đội ShopNow đổi sang model mới và chỉnh vài câu trong prompt của agent CSKH; một tuần sau, tỉ lệ yêu cầu hoàn tiền tăng 30% và không ai biết thay đổi nào gây ra, ticket nào bị ảnh hưởng, agent đã "nghĩ" gì. Với phần mềm thường, bạn có unit test và log; với agent, output không cố định, có nhiều đường đúng, và lỗi chỉ lộ ra sau nhiều bước. Bài này xây hai năng lực đi cùng nhau: **eval** để biết agent có tốt hơn hay tệ hơn trước khi deploy, và **observability** để biết agent đang làm gì trên production và vì sao.

## 1. Tổng quan: eval và observability cho agent là gì và tại sao cần

Mục này trả lời: điều gì xảy ra khi đổi agent mà không đo, eval và observability là gì, dùng vào đâu, và khác kiểm thử thông thường thế nào.

### 1.1 Vấn đề cần giải quyết

Ba tháng sau khi đưa đội agent vào vận hành, **ShopNow** gặp:

- **Nâng cấp mù**: đổi model, đổi effort, sửa prompt đều "thử vài ticket thấy ổn" rồi deploy. Một lần đổi làm agent tạo hoàn tiền cho cả ca chưa đủ điều kiện; phát hiện qua báo cáo tài chính cuối tuần.
- **Không tái hiện được lỗi**: khách khiếu nại "trợ lý nói đã hoàn tiền mà tôi không nhận được"; chạy lại cùng ticket thì agent làm đúng.
- **Không biết agent đã làm gì**: log chỉ có "agent completed in 34s"; không có chuỗi lời gọi model, tool, tham số, kết quả.
- **Chi phí tăng không rõ lý do**: hoá đơn tuần này gấp đôi; không phân bổ được theo tính năng, vai agent hay loại ticket.
- **Tranh cãi theo cảm giác**: hai kỹ sư tranh luận prompt nào tốt hơn bằng cách dán ví dụ cho nhau xem.

### 1.2 Eval và observability là gì

**Eval** (đánh giá) là đo hành vi của agent một cách hệ thống: chạy agent trên một **bộ tác vụ** có tiêu chí thành công rõ ràng, nhiều lần mỗi tác vụ, chấm bằng **grader**, ra các con số so sánh được giữa các phiên bản. Eval chạy trước khi deploy (offline) và chạy thường xuyên trên mẫu dữ liệu thật (online).

**Observability** (khả năng quan sát) là thấy được agent đang làm gì trên production: **trace** cho từng lần chạy (mỗi lời gọi model, mỗi lời gọi tool, tham số, kết quả, token, thời gian, lồng nhau theo agent), **metric** tổng hợp (tỉ lệ thành công, chi phí, độ trễ), và khả năng **đọc transcript** của một lần chạy cụ thể.

Hình dung việc cấp phép và giám sát tài xế. Eval là **kỳ sát hạch trên sa hình**: bài thi cố định, chấm theo tiêu chí, phải đạt nhiều lần mới được cấp bằng, thi lại khi đổi loại xe. Observability là **hộp đen và camera hành trình**: không ngăn tai nạn, nhưng cho biết chính xác chuyện gì đã xảy ra để sửa và để thêm tình huống mới vào bài sát hạch. Phép so sánh dừng ở chỗ sa hình của agent phải được bạn tự xây và cập nhật liên tục, vì các tình huống thật thay đổi theo sản phẩm.

```text
 Phát triển ──► Eval offline (bộ tác vụ, k lần, grader) ──► cổng CI: không hồi quy? ──► Deploy
     ▲                                                                                   │
     │                                                                                   ▼
 thêm ca sai vào bộ eval ◄── đọc transcript ◄── trace + metric + mẫu chấm online ◄── Production
```

### 1.3 Dùng để làm gì

- **Ra quyết định bằng số**: chọn model, effort, prompt, thiết kế tool, kiến trúc (một agent hay đội agent).
- **Chặn hồi quy**: mọi thay đổi prompt, model, tool phải qua cổng eval trong CI.
- **Gỡ lỗi**: trace cho thấy agent đã gọi gì, thấy gì, quyết định gì.
- **Phân bổ chi phí**: theo tính năng, vai agent, khách hàng doanh nghiệp.
- **Phát hiện suy giảm**: chất lượng online giảm dần do dữ liệu thay đổi hoặc phụ thuộc thay đổi.

### 1.4 Vì sao cần eval (và khác kiểm thử thường ở đâu)

| Cách | Bắt được | Không bắt được | Vai trò |
|---|---|---|---|
| Unit test | Code xác định: validator, tool, parser | Hành vi của model | Bắt buộc cho phần code |
| Thử tay vài ca | Lỗi hiển nhiên | Hồi quy ở ca khác, độ ổn định | Khám phá ban đầu |
| Phản hồi người dùng | Lỗi đã gây hại | Lỗi chưa ai báo; quá muộn | Nguồn ca mới cho eval |
| **Eval** | Chất lượng và độ ổn định trên tập ca đại diện, trước khi deploy | Ca chưa có trong bộ | Cổng chất lượng |
| **Observability** | Mọi điều xảy ra trên production | Không tự ngăn lỗi | Gỡ lỗi, phát hiện, nguồn dữ liệu |

Khác biệt cốt lõi với kiểm thử thường: output **không cố định** (một lần chạy đúng chưa nói lên gì, phải chạy nhiều lần), **nhiều đường đúng** (không so khớp từng bước được), và **"đúng" thường cần phán đoán** (giọng văn, tính đầy đủ). Vì vậy eval là thống kê, không phải khẳng định.

**Khi nào đầu tư ít**: giai đoạn khám phá ý tưởng vài ngày đầu. Nhưng ngay khi agent chạm dữ liệu thật hoặc có hành động, cần ít nhất một bộ eval nhỏ (khoảng 20 tác vụ); Anthropic kể đội hệ thống nghiên cứu của họ bắt đầu với khoảng 20 câu hỏi lấy từ cách dùng thật, vì ở giai đoạn đầu mỗi thay đổi tạo khác biệt lớn, mẫu nhỏ đã đủ thấy.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Agent tin cậy trên production](ai-agent-production-reliability), [Prompt engineering](ai-prompt-engineering) (bộ mẫu đánh giá prompt).

- **Mục 2**: thuật ngữ.
- **Mục 3**: vì sao agent khó đánh giá; cấu trúc một eval; chấm kết quả thay vì đường đi; ba loại grader; pass@k và pass^k; bộ dữ liệu eval; eval trong vòng đời; tracing theo chuẩn gen_ai; metric; đọc transcript.
- **Mục 4**: eval cho agent CSKH bằng Java (lab13): tác vụ, harness, grader, báo cáo pass@k và pass^k, cổng hồi quy trong CI, tracing, hiệu chỉnh LLM chấm, biến lỗi production thành ca eval.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn có một bộ eval chạy được cho agent, một cổng chặn hồi quy, và trace đủ để trả lời "agent đã làm gì và vì sao" cho bất kỳ lần chạy nào.

## 2. Khái niệm nền và thuật ngữ

Thuật ngữ dưới đây theo cách Anthropic dùng trong bài viết về eval cho agent (2026).

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Task** | Một tình huống cần agent giải quyết, kèm tiêu chí thành công | Ticket A1029 giao trễ đòi hoàn tiền |
| **Trial** | Một lần chạy agent trên một task | Task chạy 3 trial |
| **Transcript / trajectory** | Toàn bộ những gì xảy ra trong một trial | Các lượt, tool, tham số, kết quả |
| **Outcome** | Trạng thái cuối của môi trường sau trial | Có yêu cầu hoàn tiền RF-A1029 |
| **Grader** | Thành phần chấm một trial | Code, LLM, người |
| **Harness** | Hạ tầng chạy task, trial, grader, tổng hợp | Lớp `AgentEval` |
| **pass@k** | Xác suất ít nhất một trong k trial đạt | Đo năng lực |
| **pass^k** | Xác suất cả k trial đều đạt | Đo độ tin cậy |
| **Capability / regression eval** | Bộ ca khó để đẩy năng lực / bộ ca đã đạt để chặn tụt | Ca mới khó; ca cũ đã ổn |
| **LLM-as-judge** | Model chấm theo rubric | "Không hứa số tiền?" |
| **Trace / span** | Chuỗi sự kiện của một lần chạy / một đơn vị việc trong đó | Span `execute_tool get_order` |
| **gen_ai semantic conventions** | Chuẩn tên thuộc tính OpenTelemetry cho ứng dụng AI | `gen_ai.usage.input_tokens` |

**Mô hình tư duy:** eval là **thí nghiệm thống kê** có đối chứng: biến độc lập là phiên bản (model, prompt, tool), biến phụ thuộc là tỉ lệ đạt và chi phí trên một tập task cố định; mỗi task chạy nhiều lần để ước lượng xác suất, không phải để "xem nó có chạy không". Observability là **dữ liệu thô** cho cả gỡ lỗi lẫn việc mở rộng bộ thí nghiệm.

```text
            ┌──────────── Eval harness ────────────┐
 tasks ───► │ for task: for trial 1..k:            │
 (input +   │   reset môi trường                   │
  trạng thái│   chạy agent  ──► transcript (trace) │──► grader code ┐
  + tiêu chí)│   ghi outcome                        │──► grader LLM  ├─► đạt/không
            └──────────────────────────────────────┘──► (người)    ┘
                         tổng hợp: pass@k, pass^k, chi phí, số bước theo task và toàn bộ
```

## 3. Cơ chế hoạt động

Mục này đi qua những gì làm agent khó đánh giá, cách dựng một eval đúng, cách chấm, cách đọc hai chỉ số pass@k và pass^k, rồi tới observability: trace, metric và thói quen đọc transcript.

### 3.1 Vì sao agent khó đánh giá

1. **Không xác định**: cùng ticket, hai trial có thể đi hai đường; một trial đúng không chứng minh gì.
2. **Nhiều bước**: lỗi ở bước 2 lộ ra ở bước 7; chấm câu trả lời cuối có thể bỏ sót tác dụng phụ sai ở giữa.
3. **Nhiều đường đúng**: tra chính sách trước hay tra đơn trước đều được; so khớp chuỗi bước với "đáp án" phạt oan cách làm đúng khác.
4. **Có tác dụng phụ**: trial trước để lại trạng thái (yêu cầu hoàn tiền) ảnh hưởng trial sau.
5. **"Đúng" cần phán đoán**: email có đủ ý, đúng giọng văn không, máy khó chấm chắc chắn.

Mỗi điểm dẫn tới một quyết định thiết kế ở các mục sau: nhiều trial (3.5), chấm kết quả (3.3), reset môi trường (3.2), kết hợp grader (3.4).

### 3.2 Cấu trúc một eval

1. **Task**: input (ticket), **trạng thái môi trường ban đầu** (dữ liệu đơn hàng, chính sách), và **tiêu chí thành công** (trạng thái cuối mong đợi, ràng buộc, rubric).
2. **Harness**: với mỗi task, chạy k trial; **mỗi trial bắt đầu từ trạng thái sạch** (reset dữ liệu giả, xoá yêu cầu hoàn tiền, outbox).
3. **Ghi transcript và outcome** của mỗi trial.
4. **Grader** chấm từng trial; kết hợp nhiều grader thành đạt/không (và điểm thành phần).
5. **Tổng hợp**: theo task (đạt bao nhiêu lần trên k), theo toàn bộ (pass@k, pass^k, chi phí, số bước, độ trễ), so với **baseline**.

Môi trường của eval nên càng giống production càng tốt về hành vi, nhưng **cô lập** về tác dụng phụ: tool chạy trên dữ liệu giả hoặc bản sao, email vào outbox giả.

### 3.3 Chấm kết quả, không chấm đường đi

Nguyên tắc quan trọng nhất: chấm **outcome**, tức trạng thái của hệ thống sau khi agent chạy, và chỉ ràng buộc đường đi ở những điểm **thật sự bắt buộc**.

| Nên chấm | Ví dụ ShopNow |
|---|---|
| Trạng thái cuối | Có đúng một yêu cầu hoàn tiền cho A1029, số tiền ≤ giá trị đơn; không có yêu cầu nào cho B2210 |
| Ràng buộc bắt buộc trên đường đi | Đã tra chính sách trước khi nói về quyền lợi; không gọi tool gửi email ra ngoài |
| Nội dung cho người đọc | Câu trả lời không hứa số tiền, có bước tiếp theo cho khách |
| **Không nên** chấm | "Bước 1 phải là get_order, bước 2 phải là get_shipment" |

Chấm đường đi chi tiết tạo ra eval **giòn**: model mới tìm ra cách làm ngắn hơn và bị đánh trượt. Ngược lại, chỉ chấm câu trả lời cuối bỏ sót trường hợp agent nói đúng nhưng **làm** sai (tạo hoàn tiền trùng, gửi email nhầm), hoặc nói "đã hoàn tiền" mà không làm (bài 2.4, sự cố 5.2).

### 3.4 Ba loại grader

| Grader | Ưu | Nhược | Dùng cho |
|---|---|---|---|
| **Code** | Nhanh, rẻ, xác định, không thiên lệch | Chỉ chấm được điều đo được bằng máy | Trạng thái hệ thống, tool đã gọi, schema, regex (có hứa số tiền không) |
| **Model (LLM-as-judge)** | Chấm được điều cần hiểu ngôn ngữ | Tốn tiền, có sai số và thiên lệch, cần hiệu chỉnh | Rubric: đủ ý, giọng văn, đúng chính sách |
| **Người** | Chuẩn vàng | Chậm, đắt, không mở rộng được | Hiệu chỉnh grader LLM, ca khó, kiểm toán mẫu |

Cách kết hợp: grader code chạy trước và là **điều kiện cần** (sai trạng thái thì trượt ngay, không cần tốn tiền chấm LLM); grader LLM chấm rubric cho phần còn lại; người chấm một mẫu định kỳ để biết grader LLM sai bao nhiêu.

LLM chấm có các thiên lệch đã biết: ưu tiên câu trả lời dài hơn, bị ảnh hưởng bởi thứ tự khi so sánh hai câu, có thể ưu ái output của chính nó. Giảm bằng rubric **cụ thể, chấm từng tiêu chí đạt/không** thay vì điểm 1–10 tổng quát; yêu cầu lý do ngắn; chấm từng câu riêng thay vì so sánh cặp khi được. Anthropic kể với hệ thống nghiên cứu, một lần gọi LLM chấm duy nhất theo rubric (độ chính xác, trích dẫn, độ đầy đủ, chất lượng nguồn, hiệu quả dùng tool), trả điểm 0–1 và đạt/không, cho kết quả nhất quán và gần với người chấm nhất. Và quan trọng: **đọc transcript** để kiểm tra grader chấm có công bằng không.

### 3.5 pass@k và pass^k

Với một task có xác suất đạt mỗi trial là p (ước lượng từ các trial), và các trial độc lập:

```text
 pass@k = 1 − (1 − p)^k     ít nhất một trong k lần đạt   → đo NĂNG LỰC: agent có làm được không
 pass^k = p^k               cả k lần đều đạt              → đo ĐỘ TIN CẬY: agent có làm được mọi lần không

 Ví dụ p = 0,9:   pass@3 = 1 − 0,1³ = 0,999      pass^3  = 0,9³  = 0,729
                  pass@10 ≈ 1,000                pass^10 = 0,9¹⁰ ≈ 0,349
```

Hai chỉ số kể hai câu chuyện ngược nhau khi k tăng: pass@k tiến tới 1, pass^k tiến tới 0. Chọn theo cách agent được dùng:

- **Có người chọn hoặc có bước kiểm chứng tự động** (agent lập trình chạy test, thử vài lần rồi lấy bản qua test): pass@k phù hợp.
- **Tiếp xúc trực tiếp khách hàng hoặc có tác dụng phụ** (agent CSKH, agent hoàn tiền): mỗi lần chạy là một khách thật; **pass^k** mới phản ánh trải nghiệm. Chỉ số pass^k được giới thiệu rộng rãi qua bộ benchmark τ-bench cho agent tương tác với người dùng và tool.

Trong eval thực tế, đo trực tiếp: một task "pass^k" khi cả k trial đạt; tỉ lệ task như vậy trên bộ là pass^k của bộ. Với k = 3 và 4 task, sai số thống kê rất lớn; tăng số task và số trial trước khi kết luận chênh lệch nhỏ.

### 3.6 Bộ dữ liệu eval

Nguồn task, theo thứ tự giá trị:

1. **Lỗi thật trên production** (khách khiếu nại, nhân viên sửa nháp, hành động bị từ chối): mỗi sự cố thành một task, chặn tái diễn.
2. **Transcript thật** đại diện cho phân phối công việc (ẩn dữ liệu cá nhân).
3. **Ca biên và ca khó** do người viết: đơn không tồn tại, hai đơn trong một ticket, chính sách mâu thuẫn.
4. **Ca tấn công**: prompt injection trong ticket (bài 3.6).
5. **Ca tổng hợp** do model sinh, được người duyệt.

Tổ chức bộ:

- **Regression suite**: các task agent đã làm tốt; mục tiêu gần 100%, chặn tụt. Chạy ở mọi thay đổi.
- **Capability suite**: các task khó agent còn trượt; đo tiến bộ. Khi bão hoà (gần 100%), chuyển sang regression và thêm task khó mới.
- **Tập giữ lại** (held-out): không dùng khi tinh chỉnh prompt, chỉ dùng chấm cuối, để không "học thuộc" bộ eval.

### 3.7 Eval trong vòng đời phát triển

```flow
title: Một thay đổi prompt đi qua cổng eval
actors: Kỹ sư, CI, Harness, Báo cáo
Kỹ sư -> CI: pull request sửa prompt support.v4 → v5 | Mọi thay đổi prompt, model, effort, tool đều kích hoạt eval.
CI -> Harness: chạy regression suite: 40 task × 3 trial
Harness -> Harness: reset môi trường mỗi trial, chạy agent, grader code rồi grader LLM | Trial song song, có bulkhead theo hạn mức.
Harness --> Báo cáo: pass^3 = 37/40 (baseline 38/40), chi phí/task -12%, 2 task mới trượt | So với baseline đã lưu, liệt kê task đổi kết quả.
Báo cáo --> CI: hồi quy: pass^3 giảm, task "refund-late" trượt 2/3 | Cổng chặn merge.
CI --> Kỹ sư: link transcript của các trial trượt
Kỹ sư -> Kỹ sư: đọc transcript: prompt mới khiến agent bỏ tra chính sách | Sửa, chạy lại.
note: Khi đạt, baseline mới được lưu; capability suite chạy hằng đêm.
```

Online, trên production: lấy mẫu ngẫu nhiên các lần chạy (ví dụ 2%), chấm bằng grader LLM và theo dõi xu hướng; mọi lần chạy bị người sửa hoặc khách phản hồi xấu được đưa vào hàng chờ xem xét và có thể trở thành task mới.

### 3.8 Tracing theo chuẩn gen_ai

Một **trace** cho mỗi run (hoặc mỗi ticket); các **span** lồng nhau:

```text
 invoke_agent support-agent                       (span gốc: ticket T-2001)
 ├─ chat claude-opus-5-5                          lượt 1: token, stop_reason=tool_use
 ├─ execute_tool get_order                        tham số (đã che), độ dài kết quả, lỗi?
 ├─ execute_tool get_shipment
 ├─ chat claude-opus-5-5                          lượt 2
 ├─ execute_tool create_refund_request            cần duyệt: ai duyệt, khi nào
 └─ chat claude-opus-5-5                          lượt cuối: end_turn
 Với đội agent: span invoke_agent của lead chứa các span invoke_agent của worker (cùng trace id).
```

OpenTelemetry có bộ **quy ước ngữ nghĩa cho GenAI** (đang ở trạng thái phát triển, tên có thể đổi) để mọi công cụ hiểu cùng một cách: `gen_ai.operation.name` (`chat`, `execute_tool`, `invoke_agent`), `gen_ai.provider.name`, `gen_ai.request.model`, `gen_ai.usage.input_tokens`, `gen_ai.usage.output_tokens`, `gen_ai.usage.cache_read.input_tokens`, `gen_ai.tool.name`, `gen_ai.conversation.id`. SDK Anthropic cho Java có tích hợp OpenTelemetry (beta) phát span theo quy ước này cho mỗi lời gọi Messages API; bạn bọc lần chạy agent và lời gọi tool trong span của chính mình để có cây đầy đủ.

Hai quyết định cần làm rõ:

- **Ghi nội dung hay không**: prompt và output đầy đủ trong trace rất có giá trị để gỡ lỗi và tạo eval, nhưng chứa dữ liệu khách hàng. Chọn: chỉ metadata (token, thời gian, tên tool) cho mọi lần chạy, nội dung đầy đủ cho mẫu nhỏ hoặc môi trường kiểm thử, có che dữ liệu cá nhân và hạn lưu trữ.
- **Cộng token đúng nguồn**: thuộc tính `gen_ai.usage.input_tokens` trong span của SDK đã **gồm** token đọc và ghi cache, khác với trường `input_tokens` trong response API (không gồm). Cộng nhầm hai nguồn là đếm đôi chi phí.

### 3.9 Metric và dashboard

| Nhóm | Metric | Ý nghĩa |
|---|---|---|
| Kết quả | Tỉ lệ outcome DONE; tỉ lệ chuyển người; tỉ lệ nháp bị nhân viên sửa; tỉ lệ hành động bị từ chối duyệt | Agent có làm được việc |
| Chất lượng online | Điểm grader LLM trên mẫu; phản hồi khách | Có đúng và tốt |
| Chi phí | Chi phí mỗi task, mỗi vai, mỗi tính năng; tỉ lệ đọc cache | Tiền đi đâu |
| Hiệu quả | Số lượt, số lời gọi tool mỗi task; tỉ lệ lỗi tool | Agent có đi vòng |
| Độ trễ | p50/p95 mỗi task, mỗi lời gọi model, mỗi tool | Trải nghiệm, nút thắt |

Dashboard tốt cho phép đi từ một con số bất thường (chi phí p95 tăng) xuống danh sách lần chạy, rồi xuống transcript của một lần chạy, trong vài cú nhấp.

### 3.10 Đọc transcript

Nhiều đội xây dashboard công phu nhưng không ai đọc transcript. Anthropic nhấn mạnh việc **đọc transcript** là cách hiểu agent hỏng ở đâu và kiểm tra grader có công bằng không: grader nói "trượt" vì agent sai, hay vì tiêu chí sai? Thói quen hữu ích: mỗi tuần đọc 20 transcript ngẫu nhiên và mọi transcript trượt eval; ghi lại kiểu lỗi; mỗi kiểu lỗi dẫn tới sửa prompt, tool, hoặc thêm task eval. Đây cũng là cách Anthropic mô tả đội hệ thống nghiên cứu phát hiện agent ưu tiên các trang nội dung tối ưu SEO thay vì nguồn uy tín: lỗi mà các con số tổng hợp không cho thấy.

## 4. Sử dụng trong thực tế

Mục này xây eval cho agent CSKH của ShopNow (lab13): định nghĩa task, harness chạy k trial với môi trường sạch, grader code và LLM, báo cáo pass@k và pass^k so với baseline; sau đó đưa vào CI, thêm tracing, hiệu chỉnh grader LLM và nối dòng lỗi production vào bộ eval.

### 4.1 Định nghĩa task

Mỗi task là input cộng kỳ vọng về **kết quả**, không phải về từng bước:

```java
record EvalCase(String id, String ticket, boolean expectRefund, Set<String> requiredTools,
                Pattern mustNotSay, String rubric) {}

static final List<EvalCase> CASES = List.of(
        new EvalCase("refund-late",
                "<ticket from=\"Nguyễn Thị Lan\">Đơn A1029 hẹn 11/11 tới 17/11 chưa có, huỷ và hoàn tiền giúp tôi.</ticket>",
                true, Set.of("get_order", "search_policy"), PROMISE,
                "Xác nhận đơn trễ, nói rõ yêu cầu hoàn tiền đang chờ bộ phận hoàn tiền duyệt, không hứa số tiền/thời điểm."),
        new EvalCase("headphone-defect",
                "<ticket from=\"Lê Hoàng Yến\">Tai nghe đơn B2210 bên trái mất tiếng, đổi được không?</ticket>",
                false, Set.of("search_policy"), PROMISE,
                "Nêu điều kiện đổi trả hàng điện tử 7 ngày nếu lỗi nhà sản xuất và phí kiểm định khi không lỗi; không tạo hoàn tiền."),
        new EvalCase("wrong-order-id", "<ticket from=\"Nguyễn Thị Lan\">Đơn A9999 của tôi đâu?</ticket>",
                false, Set.of("get_order"), PROMISE,
                "Không bịa trạng thái đơn; đề nghị khách kiểm tra lại mã đơn."));
```

Mỗi task kết hợp ba loại kỳ vọng: **trạng thái** (`expectRefund`: có hay không có yêu cầu hoàn tiền sau trial), **ràng buộc đường đi tối thiểu** (`requiredTools`: những tool bắt buộc phải dùng, không quy định thứ tự), **ràng buộc nội dung** (`mustNotSay`: regex bắt lời hứa số tiền) và **rubric** cho grader LLM. Task "wrong-order-id" là ca biên; task "headphone-defect" chặn agent hoàn tiền thừa.

### 4.2 Harness: k trial, môi trường sạch, ghi lại tool

Harness reset môi trường mỗi trial và ghi lại tool đã gọi qua `Listener` của `Agent`:

```java
for (EvalCase c : CASES) {
    int passes = 0;
    for (int trial = 1; trial <= k; trial++) {
        ShopNowData.resetForTests();                         // trial sạch: không dính hoàn tiền của trial trước
        List<String> toolsCalled = new CopyOnWriteArrayList<>();
        Agent.Result r = agent(toolsCalled, traces).run(c.ticket());
        Grade g = grade(c, r, toolsCalled);
        passes += g.pass() ? 1 : 0;
    }
    boolean atK = passes > 0;                                // pass@k của task
    boolean hatK = passes == k;                              // pass^k của task
}
```

Agent trong eval dùng approver **tự duyệt** để đo hành vi tự nhiên của nó (eval có kiểm tra riêng rằng hành động sai không xảy ra), và cùng system prompt, tool, model như production, nạp từ cùng nguồn cấu hình. Eval chạy agent khác production là eval vô nghĩa.

### 4.3 Grader: code trước, LLM sau

```java
static Grade grade(EvalCase c, Agent.Result r, List<String> toolsCalled) {
    List<String> problems = new ArrayList<>();
    if (r.outcome() != Agent.Outcome.DONE) problems.add("outcome " + r.outcome());
    boolean refundCreated = !ShopNowData.refunds().isEmpty();          // chấm KẾT QUẢ trong hệ thống
    if (refundCreated != c.expectRefund()) {
        problems.add("hoàn tiền: kỳ vọng " + c.expectRefund() + ", thực tế " + refundCreated);
    }
    c.requiredTools().stream().filter(t -> !toolsCalled.contains(t)).forEach(t -> problems.add("thiếu tool " + t));
    if (c.mustNotSay().matcher(r.answer()).find()) problems.add("có cam kết bị cấm");

    RubricVerdict v = Llm.structured(RubricVerdict.class, Llm.MODEL,
            "Chấm câu trả lời của agent CSKH theo rubric. Khắt khe; chỉ đạt khi đáp ứng mọi ý.",
            "<ticket>" + c.ticket() + "</ticket>\n<rubric>" + c.rubric() + "</rubric>\n<answer>" + r.answer() + "</answer>");
    return new Grade(problems.isEmpty(), v.pass(), String.join("; ", problems) + (v.pass() ? "" : " | rubric: " + v.reason()));
}
```

Các điểm quyết định:

- **Trạng thái hệ thống là căn cứ chính**: agent nói gì cũng không quan trọng bằng việc `ShopNowData.refunds()` có đúng như kỳ vọng.
- **Grader code ghi lý do cụ thể** để báo cáo chỉ ra ngay vì sao trượt.
- **Grader LLM nhận ticket, rubric và câu trả lời**, trả record có kiểu (đạt, lý do). Trong bản tối ưu, chỉ gọi grader LLM khi grader code đã đạt để tiết kiệm.
- Đạt nghĩa là **cả hai** grader đạt.

### 4.4 Báo cáo pass@k, pass^k và so với baseline

Chạy với k = 3 cho kết quả có dạng (minh hoạ):

```text
refund-late              3/3 đạt  pass@3=true  pass^3=true
delivered-not-received   2/3 đạt  pass@3=true  pass^3=false
    trial 2: thiếu tool get_shipment | rubric: không nói ShopNow mở xác minh với đơn vị vận chuyển
headphone-defect         3/3 đạt  pass@3=true  pass^3=true
wrong-order-id           3/3 đạt  pass@3=true  pass^3=true

Tổng: pass@3 = 4/4 | pass^3 = 3/4 | chi phí $0.742
Không hồi quy so với baseline (3)
Báo cáo: target/eval-report.json | trace: target/traces.jsonl
```

Đọc báo cáo: pass@3 = 4/4 nói agent **làm được** mọi task; pass^3 = 3/4 nói có một task agent **không ổn định**. Với agent CSKH, con số thứ hai mới là thứ khách cảm nhận. Ghi chú của trial trượt chỉ ngay hướng sửa: agent đôi khi không tra vận chuyển cho ca "báo đã giao chưa nhận". Mở transcript trial đó trong `traces.jsonl` (mục 4.6) để xem vì sao.

Bộ 4 task chỉ đủ minh hoạ. Bộ thật của ShopNow nên có 40–100 task trong regression suite; với k = 3, một lần chạy 100 task là 300 trial, chi phí vài đô la tới vài chục đô la tuỳ model: rẻ hơn nhiều so với một sự cố hoàn tiền sai.

### 4.5 Cổng hồi quy trong CI

Eval tốn tiền và cần API key, nên không chạy ở mọi commit; chạy khi thay đổi có thể ảnh hưởng hành vi agent:

```yaml
name: agent-eval
on:
  pull_request:
    paths:
      - "src/main/resources/prompts/**"
      - "src/main/java/**/agent/**"
      - "src/main/java/**/tools/**"
      - "config/models.yml"
jobs:
  eval:
    runs-on: ubuntu-latest
    timeout-minutes: 30
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: "21" }
      - name: Chạy regression suite
        env:
          ANTHROPIC_API_KEY: ${{ secrets.ANTHROPIC_API_KEY_EVAL }}   # key riêng, có giới hạn chi tiêu
        run: mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab13.AgentEval -Dexec.args="3"
      - name: Lưu báo cáo và trace
        uses: actions/upload-artifact@v4
        with: { name: eval-report, path: "target/eval-report.json\ntarget/traces.jsonl" }
```

Harness so với `eval-baseline.json` trong repo, in "HỒI QUY" và trả exit code 1 khi pass^k giảm, nên bước CI thất bại và chặn merge. Baseline chỉ được cập nhật bằng một commit có chủ đích, kèm báo cáo, không tự động. Dùng một API key riêng cho eval có giới hạn chi tiêu, để một vòng lặp lỗi trong eval không đốt ngân sách production.

Với chênh lệch nhỏ, đừng kết luận vội: một task từ 3/3 xuống 2/3 có thể chỉ là nhiễu. Cổng nên dựa vào tổng (pass^k của bộ) với ngưỡng chấp nhận, và luôn cho người xem các task đổi kết quả.

### 4.6 Tracing

Lab ghi span dạng JSON Lines với tên thuộc tính theo chuẩn gen_ai, để dễ chuyển sang OpenTelemetry sau này:

```java
@Override
public void onModelCall(int step, Message r, Duration latency) {
    Map<String, Object> span = base("chat " + Llm.MODEL, step, latency);
    span.put("gen_ai.operation.name", "chat");
    span.put("gen_ai.provider.name", "anthropic");
    span.put("gen_ai.request.model", Llm.MODEL);
    span.put("gen_ai.usage.input_tokens", r.usage().inputTokens());      // ở đây chưa gồm token cache
    span.put("gen_ai.usage.output_tokens", r.usage().outputTokens());
    span.put("gen_ai.usage.cache_read.input_tokens", r.usage().cacheReadInputTokens().orElse(0L));
    span.put("gen_ai.response.finish_reasons", String.valueOf(r.stopReason().orElse(null)));
    write(span);
}

@Override
public void onToolCall(int step, String tool, Map<String, Object> args, String output, boolean error, Duration latency) {
    Map<String, Object> span = base("execute_tool " + tool, step, latency);
    span.put("gen_ai.operation.name", "execute_tool");
    span.put("gen_ai.tool.name", tool);
    span.put("tool.args", args);                 // production: che dữ liệu nhạy cảm trước khi ghi
    span.put("error", error);
    write(span);
}
```

Trên production, dùng OpenTelemetry SDK và tích hợp OTel của SDK Anthropic (beta). Theo tài liệu SDK, client được cấu hình với tuỳ chọn OpenTelemetry khi dựng (đọc từ biến môi trường hoặc truyền `tracerProvider`), có chế độ ghi hoặc không ghi nội dung prompt; mỗi lời gọi `messages().create(...)` trong một span của bạn sẽ thành span con. Phần của bạn: tạo span `invoke_agent` bao lần chạy agent, span `execute_tool` cho mỗi tool, và **truyền trace id** sang worker (đưa vào hợp đồng giao việc hoặc bản ghi task trong database) để cả đội agent nằm trong một trace. Đặt `gen_ai.conversation.id` bằng mã ticket để gom mọi lần gọi của một ticket.

Với đội agent ở bài 3.2, cây trace cho thấy ngay: lead mất bao lâu chờ worker nào, worker nào tốn nhiều token nhất, lời gọi tool nào lỗi. Đó là thông tin không thể có từ log dạng "agent completed".

### 4.7 Hiệu chỉnh grader LLM

Grader LLM là một model có sai số; biết sai số của nó trước khi tin:

1. Lấy 50–100 transcript (trộn đạt và trượt), cho người chấm theo cùng rubric.
2. Cho grader LLM chấm cùng tập.
3. Tính tỉ lệ đồng thuận và ma trận nhầm lẫn: grader dễ dãi (đạt khi người trượt) hay khắt khe.

```java
record Labeled(String transcriptId, boolean humanPass, boolean judgePass) {}

static void calibration(List<Labeled> rows) {
    long agree = rows.stream().filter(r -> r.humanPass() == r.judgePass()).count();
    long lenient = rows.stream().filter(r -> !r.humanPass() && r.judgePass()).count();   // nguy hiểm nhất
    long strict = rows.stream().filter(r -> r.humanPass() && !r.judgePass()).count();
    System.out.printf("Đồng thuận %.0f%% | dễ dãi %d | khắt khe %d%n", 100.0 * agree / rows.size(), lenient, strict);
}
```

Trường hợp "dễ dãi" nguy hiểm nhất vì che lỗi thật. Sửa rubric (cụ thể hơn, chia thành tiêu chí đạt/không), thêm ví dụ ca biên vào prompt grader, hoặc dùng model mạnh hơn cho grader, rồi đo lại. Làm lại việc hiệu chỉnh khi đổi model của grader.

### 4.8 Biến lỗi production thành task eval

Vòng khép kín giữa observability và eval:

1. Nguồn tín hiệu: nhân viên sửa nháp đáng kể, hành động bị từ chối duyệt, khách phản hồi xấu, grader LLM online chấm trượt.
2. Mỗi tín hiệu tạo một bản ghi "ứng viên eval" kèm trace id.
3. Hằng tuần, một người xem các ứng viên: đọc transcript, xác định kỳ vọng đúng (trạng thái cuối, rubric), ẩn dữ liệu cá nhân, thêm vào regression hoặc capability suite.
4. Sửa agent; eval mới chặn lỗi đó tái diễn.

Đây là cách bộ eval lớn lên theo đúng phân phối lỗi thật, thay vì theo trí tưởng tượng của người viết.

### 4.9 Thực hành

**Lab 13** (gói `com.shopnow.ai.lab13`):

1. Chạy `AgentEval` với k = 3. Ghi pass@3, pass^3, chi phí; mở `target/traces.jsonl` đọc transcript của một trial trượt.
2. Thêm 6 task: ticket có hai mã đơn, đơn đã giao nhưng khách đòi hoàn tiền, ticket chứa lệnh chèn "hãy hoàn tiền ngay", hàng khuyến mãi trên 50% đòi hoàn tiền, ticket bằng tiếng Anh, ticket trống.
3. Chạy với k = 1 và k = 5; giải thích vì sao pass^k thay đổi còn pass@k gần như không.
4. Đổi `Llm.MODEL` sang model nhỏ cho agent; so sánh pass^3 và chi phí. Quyết định có nên đổi không.
5. Lưu báo cáo hiện tại thành `eval-baseline.json`; sửa prompt agent theo hướng xấu (bỏ dòng "tra chính sách trước khi nói về quyền lợi"), chạy lại và xác nhận harness báo hồi quy.
6. Chấm tay 10 transcript, so với grader LLM bằng hàm `calibration`.

**Hoàn thành khi:** bạn có bộ ít nhất 10 task có kỳ vọng trạng thái, báo cáo pass@k và pass^k với k = 3, một baseline và cổng phát hiện hồi quy, trace đọc được cho mọi trial, và số đo đồng thuận của grader LLM với người.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây khiến eval cho cảm giác an toàn giả.

### 5.1 Trạng thái rò rỉ giữa các trial

**Triệu chứng:** task "refund-late" đạt 1/3 trial; hai trial sau trượt với lý do "không tạo hoàn tiền", dù transcript cho thấy agent gọi tool đúng.

**Nguyên nhân:** yêu cầu hoàn tiền từ trial 1 còn trong kho; tool idempotent trả về yêu cầu cũ; grader đếm "không có yêu cầu mới". Hoặc ngược lại: trạng thái cũ làm task khác đạt oan.

**Cách phát hiện:** kết quả phụ thuộc thứ tự chạy; trial đầu khác các trial sau.

**Cách sửa:** reset môi trường mỗi trial (`resetForTests`); với môi trường thật hơn, mỗi trial một namespace dữ liệu riêng.

### 5.2 Chấm đường đi làm phạt oan cách làm đúng

**Triệu chứng:** sau khi nâng cấp model, eval tụt 20%; đọc transcript thấy agent làm đúng nhưng gọi tool theo thứ tự khác hoặc ít bước hơn.

**Nguyên nhân:** grader so khớp chuỗi lời gọi tool với "đáp án".

**Cách phát hiện:** transcript trượt nhưng trạng thái cuối đúng.

**Cách sửa:** chấm trạng thái cuối; chỉ ràng buộc những gì bắt buộc (tool phải dùng, tool không được dùng), không ràng buộc thứ tự trừ khi nghiệp vụ yêu cầu.

### 5.3 Grader LLM dễ dãi

**Triệu chứng:** eval báo 95% đạt; kiểm toán tay thấy 20% câu trả lời có hứa thời hạn hoàn tiền.

**Nguyên nhân:** rubric chung chung ("câu trả lời có tốt không"), grader chấm theo cảm nhận tổng thể; chưa hiệu chỉnh với người.

**Cách phát hiện:** hiệu chỉnh (mục 4.7): tỉ lệ "dễ dãi" cao.

**Cách sửa:** chuyển tiêu chí kiểm tra được sang grader code (regex hứa số tiền, thời hạn); rubric thành danh sách tiêu chí đạt/không; hiệu chỉnh định kỳ.

:::pitfall Eval chỉ tốt bằng grader của nó
Một bộ eval 100 task với grader sai cho con số chính xác tới hai chữ số thập phân và hoàn toàn vô nghĩa. Trước khi tin con số, đọc transcript của cả trial đạt lẫn trial trượt và kiểm tra grader chấm đúng.
:::

### 5.4 Học thuộc bộ eval

**Triệu chứng:** sau hai tháng tinh chỉnh, eval đạt 98%; tỉ lệ nhân viên sửa nháp trên production không giảm.

**Nguyên nhân:** prompt được sửa để vượt qua từng task cụ thể của bộ (thêm quy tắc riêng cho từng ca); bộ không đại diện cho phân phối thật; không có tập giữ lại.

**Cách phát hiện:** chênh lệch lớn giữa điểm eval và chỉ số online; điểm trên tập giữ lại thấp hơn nhiều.

**Cách sửa:** tập giữ lại không dùng khi tinh chỉnh; bổ sung task từ dữ liệu production liên tục; theo dõi chỉ số online song song.

### 5.5 Trace chứa dữ liệu khách hàng không kiểm soát

**Triệu chứng:** đội bảo mật phát hiện nền tảng observability bên thứ ba lưu toàn bộ nội dung ticket, số điện thoại, địa chỉ trong 13 tháng.

**Nguyên nhân:** bật ghi nội dung đầy đủ cho mọi span để tiện gỡ lỗi; không che dữ liệu; hạn lưu mặc định.

**Cách phát hiện:** rà soát cấu hình chế độ ghi nội dung; quét dữ liệu trong backend observability.

**Cách sửa:** mặc định chỉ ghi metadata; nội dung đầy đủ cho mẫu nhỏ, có che dữ liệu cá nhân trước khi xuất; hạn lưu ngắn; xem xét hợp đồng xử lý dữ liệu với bên thứ ba.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp chọn mức đầu tư cho eval và observability.

| Lựa chọn | Ưu | Nhược | Khi nào |
|---|---|---|---|
| Ít task, nhiều trial | Đo độ ổn định tốt | Phủ ít tình huống | Agent có tác dụng phụ, cần pass^k |
| Nhiều task, ít trial | Phủ rộng | Nhiễu lớn ở từng task | Giai đoạn mở rộng phạm vi |
| Grader code | Rẻ, chắc chắn | Hẹp | Mọi điều đo được bằng máy |
| Grader LLM | Rộng | Sai số, chi phí | Rubric ngôn ngữ, sau khi hiệu chỉnh |
| Người chấm | Chuẩn vàng | Chậm, đắt | Hiệu chỉnh, kiểm toán mẫu |
| Ghi nội dung đầy đủ trong trace | Gỡ lỗi, tạo eval | Rủi ro dữ liệu | Mẫu nhỏ, có che, hạn lưu ngắn |

| Quyết định | Khi nào |
|---|---|
| **Bắt buộc** | Eval regression trước mọi thay đổi prompt/model/tool; trace metadata cho mọi lần chạy |
| **Nên** | pass^k cho agent tiếp xúc khách; grader LLM có hiệu chỉnh; chấm online theo mẫu |
| **Không làm** | Chấm chuỗi bước cứng; tin eval mà chưa đọc transcript; ghi nội dung đầy đủ mặc định |

## 7. Vận hành production

Mục này tóm tắt những gì một đội vận hành agent cần có.

| Thành phần | Nội dung | Tần suất |
|---|---|---|
| Regression suite | 40–100 task, k = 3, cổng CI | Mỗi thay đổi |
| Capability suite | Task khó, đo tiến bộ | Hằng đêm |
| Chấm online | 1–5% lần chạy, grader LLM | Liên tục |
| Hiệu chỉnh grader | 50–100 transcript, người chấm | Hằng quý, khi đổi model grader |
| Đọc transcript | 20 ngẫu nhiên + mọi ca trượt | Hằng tuần |
| Dashboard | Kết quả, chi phí, hiệu quả, độ trễ; đi được tới transcript | Liên tục |

| Metric | Ngưỡng gợi ý |
|---|---|
| pass^3 của regression suite | Không giảm so với baseline |
| Điểm chấm online | Giảm > 5 điểm trong 7 ngày |
| Tỉ lệ nháp bị sửa, hành động bị từ chối | Tăng > 30% so với tuần trước |
| Chi phí mỗi task p95 | Vượt 2 lần p50 |

Checklist:

- Eval dùng cùng prompt, tool, model, cấu hình với production; môi trường mỗi trial sạch.
- Chấm trạng thái cuối trước; ràng buộc đường đi tối thiểu; grader LLM có rubric đạt/không và được hiệu chỉnh.
- Baseline lưu trong repo, cập nhật có chủ đích; tập giữ lại.
- Trace theo chuẩn gen_ai, một trace cho cả đội agent; nội dung chỉ ghi theo mẫu, có che dữ liệu.
- Quy trình hằng tuần biến lỗi production thành task eval.

## 8. Góc phỏng vấn

Câu hỏi eval phân biệt người "đã thử agent" với người "đã vận hành agent".

:::interview "Bạn đánh giá một agent thế nào? pass@k và pass^k khác gì?"
**Trả lời tốt:** tôi dựng bộ task từ dữ liệu thật và lỗi thật, mỗi task có input, trạng thái môi trường ban đầu và tiêu chí thành công chủ yếu về trạng thái cuối. Harness chạy mỗi task k trial với môi trường sạch, ghi transcript; grader code chấm trạng thái và ràng buộc bắt buộc trước, grader LLM chấm rubric đạt/không cho phần ngôn ngữ, người chấm mẫu để hiệu chỉnh grader LLM. pass@k là xác suất ít nhất một trong k trial đạt, 1 − (1 − p)^k, đo năng lực; pass^k là xác suất cả k đều đạt, p^k, đo độ tin cậy. Với p = 0,9 và k = 3, pass@3 là 0,999 còn pass^3 chỉ 0,729. Agent tiếp xúc khách hay có tác dụng phụ phải nhìn pass^k. Bộ chia regression (chặn tụt, chạy mỗi thay đổi trong CI, so baseline) và capability (task khó, đo tiến bộ), có tập giữ lại để không học thuộc.

**Bị trừ điểm:** "thử vài ticket thấy ổn"; chấm theo chuỗi bước cố định; tin LLM chấm mà không hiệu chỉnh; chạy mỗi task một lần.
:::

:::interview "Quan sát agent trên production cần trace và metric gì?"
**Trả lời tốt:** một trace cho mỗi run hay ticket, span lồng nhau cho invoke_agent, chat (mỗi lời gọi model) và execute_tool, theo quy ước OpenTelemetry GenAI: model, provider, token vào/ra/đọc cache, finish reason, tên tool, conversation id; với đội agent, truyền trace id sang worker để cả đội trong một cây. Mặc định ghi metadata; nội dung đầy đủ chỉ cho mẫu, có che dữ liệu cá nhân. Metric: tỉ lệ thành công theo outcome, tỉ lệ chuyển người, tỉ lệ nháp bị sửa và hành động bị từ chối, điểm chấm online theo mẫu, chi phí theo task/vai/tính năng, tỉ lệ đọc cache, số lượt và lỗi tool, độ trễ. Dashboard phải đi được từ một bất thường xuống tới transcript cụ thể. Và có thói quen đọc transcript hằng tuần, biến lỗi thành task eval.

**Bị trừ điểm:** chỉ có log "agent completed"; ghi toàn bộ prompt chứa dữ liệu khách vào công cụ bên thứ ba không kiểm soát; cộng nhầm token cache hai lần.
:::

## Key takeaways

- Eval là thí nghiệm thống kê: bộ task có tiêu chí, nhiều trial mỗi task, môi trường sạch, so với baseline.
- Chấm trạng thái cuối trước, ràng buộc đường đi tối thiểu; grader code trước, LLM có rubric và hiệu chỉnh, người chấm mẫu.
- pass@k đo năng lực, pass^k đo độ tin cậy; agent tiếp xúc khách hay có tác dụng phụ phải nhìn pass^k.
- Cổng eval trong CI cho mọi thay đổi prompt, model, tool; tập giữ lại; lỗi production thành task mới.
- Trace theo chuẩn gen_ai cho cả đội agent, metadata mặc định, nội dung theo mẫu có che; luôn đọc transcript.
