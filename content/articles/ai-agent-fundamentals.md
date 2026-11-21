---
id: art-ai-agent-fundamentals
slug: ai-agent-fundamentals
title: "AI agent từ con số không: vòng lặp, điều kiện dừng, cổng duyệt và khi nào không nên dùng"
summary: "Agent là LLM tự điều khiển chuỗi hành động qua tool: augmented LLM, agent loop, ground truth, điều kiện dừng, mức tự chủ; tự viết agent bằng Java có ngân sách, cổng duyệt và trace; so với tool runner và framework."
topic: ai
subtopic: "Agent & Workflow"
level: intermediate
readTimeMin: 38
tags: [ai-agent, agent-loop, react, human-in-the-loop, tool-use, autonomy]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-17, q-ai-18]
relatedArticles: [ai-tool-use, ai-workflow-patterns, ai-rag, ai-mcp, ai-agent-production-reliability, ai-context-engineering-memory]
---

Một ticket "giao trễ, muốn huỷ và hoàn tiền" cần tra đơn, tra vận chuyển, đối chiếu chính sách, tạo yêu cầu hoàn tiền và trả lời khách; ticket kế tiếp chỉ cần một câu trả lời, ticket sau nữa phải chuyển pháp chế. Không có luồng cố định nào phủ hết, và đó là lúc cần agent: một LLM tự quyết định bước tiếp theo dựa trên kết quả thật của bước trước. Bài này tự xây một agent bằng Java từ vòng lặp tool use, với những thứ biến bản demo thành phần mềm chạy được: điều kiện dừng, ngân sách, cổng duyệt của người và nhật ký từng bước.

## 1. Tổng quan: AI agent là gì và tại sao cần

Mục này trả lời: bài toán nào khiến workflow cố định không đủ, agent là gì, khác chatbot và workflow ở đâu, và khi nào agent là lựa chọn sai.

### 1.1 Vấn đề cần giải quyết

Đội CSKH của **ShopNow** mất trung bình 6 phút cho mỗi ticket cần thao tác trên hệ thống (số liệu minh hoạ): mở đơn, xem hành trình vận chuyển, tìm chính sách, quyết định, tạo yêu cầu, viết trả lời. Đội kỹ thuật đã thử tự động hoá bằng **workflow cố định**: phân loại ticket rồi chạy một luồng định sẵn cho từng nhóm.

- Luồng "giao trễ" giả định khách muốn biết khi nào hàng tới; nhưng có khách muốn huỷ, có khách đã nhận hàng nhưng hệ thống chưa cập nhật, có khách hỏi cả đơn khác.
- Mỗi tuần thêm nhánh `if`; sau hai tháng, sơ đồ luồng có hơn 60 nhánh và vẫn khoảng 40% ticket rơi vào nhánh "khác" chuyển nhân viên.
- Một ticket thường cần **số bước không đoán trước được**: tra đơn xong mới biết cần tra vận chuyển; tra vận chuyển xong mới biết cần tra chính sách giao trễ hay chính sách "đã giao nhưng chưa nhận".

Điều cần có: một thành phần nhận ticket, **tự quyết định** tra gì tiếp theo dựa trên kết quả vừa tra, dừng khi đủ thông tin, hành động trong giới hạn được phép, và **hỏi người** ở điểm rủi ro.

### 1.2 AI agent là gì

Anthropic phân biệt hai loại hệ thống dùng LLM: **workflow** là LLM và tool được điều phối bằng **đường đi viết sẵn trong code**; **agent** là hệ thống trong đó **LLM tự điều khiển quá trình** và việc dùng tool, giữ quyền quyết định cách hoàn thành nhiệm vụ.

Về kỹ thuật, agent là một vòng lặp đơn giản: gửi nhiệm vụ cho model cùng danh sách tool; nếu model yêu cầu tool thì chạy và gửi kết quả; lặp lại tới khi model nói xong hoặc chạm giới hạn. Khối xây dựng bên dưới là **augmented LLM**: LLM được tăng cường bằng tool (bài 2.1), khả năng tìm kiếm (bài 2.3) và bộ nhớ (bài 3.1).

Hình dung một nhân viên CSKH mới, rất giỏi, được cấp quyền đọc hệ thống đơn hàng và quyền **tạo** (không phải **duyệt**) yêu cầu hoàn tiền, có một bản hướng dẫn công việc, và được dặn "việc gì vượt quyền thì hỏi trưởng nhóm". Họ tự quyết định mở màn hình nào trước, đọc kết quả, quyết định bước tiếp theo. Phép so sánh đúng ở chỗ quyền hạn được cấp từ bên ngoài và người quản lý duyệt hành động rủi ro; nó dừng ở chỗ agent không học được gì giữa các ticket (trừ khi bạn xây bộ nhớ), không mệt nhưng có thể lặp vô tận, và có thể bị nội dung ticket thao túng.

Vị trí trong hệ thống:

```text
 ticket.created ──► TicketAgentWorker
                        │  vòng lặp (giới hạn bước, tiền, thời gian)
                        ▼
                  ┌───────────┐  tool_use   ┌──────────────────────────────┐
                  │  LLM API  │ ──────────► │ Tool: get_order, get_shipment │──► order-service
                  │ (quyết    │ ◄────────── │ search_policy (RAG)           │──► kho chính sách
                  │  định)    │ tool_result │ create_refund_request ──┐     │──► refund-service
                  └───────────┘             │ escalate_to_human       │     │
                        │                   └─────────────────────────┼─────┘
                        ▼                                             ▼
                 nháp trả lời + ghi chú nội bộ            Cổng duyệt: nhân viên y/n
```

### 1.3 Dùng để làm gì

- **Xử lý ticket nhiều bước**: tra cứu, đối chiếu chính sách, tạo yêu cầu, soạn trả lời, chuyển đúng đội.
- **Agent lập trình**: đọc code, chạy test, sửa lỗi, mở pull request (Claude Code, các agent trên SWE-bench).
- **Nghiên cứu**: tìm nhiều nguồn, đọc, tổng hợp báo cáo có trích dẫn.
- **Tự động hoá vận hành**: điều tra cảnh báo (đọc log, metric, đề xuất nguyên nhân), đối soát dữ liệu.
- **Thành viên của đội agent**: mỗi agent chuyên một việc, do một agent điều phối giao việc (Nấc 3).

### 1.4 Vì sao chọn agent (và khi nào không)

| | Chatbot | Workflow (bài 2.5) | **Agent** |
|---|---|---|---|
| Ai quyết định bước tiếp theo | Không có bước, chỉ trả lời | Code viết sẵn | Model, theo kết quả thật |
| Số bước | 1 | Cố định, biết trước | Thay đổi theo nhiệm vụ |
| Hành động trên hệ thống | Không | Có, theo luồng định sẵn | Có, model chọn trong tập tool |
| Chi phí, độ trễ | Thấp | Thấp–vừa, ổn định | Cao hơn, dao động |
| Dễ dự đoán, kiểm thử | Cao | Cao | Thấp hơn: cần eval, trace, giới hạn |
| Hợp khi | Hỏi đáp | Quy trình ổn định | Đường đi không đoán trước được |

Trước khi chọn agent, kiểm tra bốn điều kiện (theo hướng dẫn của Anthropic): việc có **phức tạp**, nhiều bước, khó đặc tả trước không; kết quả có **giá trị** đủ bù chi phí và độ trễ cao hơn không; model có **làm được** loại việc này không; **sai thì có bắt và sửa được không** (test, người duyệt, hoàn tác). Thiếu một điều kiện, dùng cách đơn giản hơn.

**Khi nào không nên dùng agent:**

- Quy trình đã ổn định và biết trước các bước: workflow rẻ hơn, nhanh hơn, dễ kiểm thử hơn.
- Một lần gọi model (có tool hoặc structured output) là đủ.
- Sai lầm không đảo ngược được và không có người duyệt (chuyển tiền tự động, xoá dữ liệu).
- Yêu cầu độ trễ thấp và ổn định trong luồng chính của người dùng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Tool use](ai-tool-use); [RAG](ai-rag) nếu muốn agent tra chính sách bằng tìm kiếm ngữ nghĩa.

- **Mục 2**: thuật ngữ.
- **Mục 3**: augmented LLM; vòng lặp agent; ground truth và lỗi cộng dồn; điều kiện dừng; ReAct và thinking xen kẽ; system prompt cho agent; context phình theo vòng lặp; mức tự chủ; các lựa chọn harness.
- **Mục 4**: lớp `Agent` trong Java, vòng lặp với ngân sách, cổng duyệt, agent CSKH, tool runner của SDK, chạy agent nền trong Spring Boot, phát hiện lặp, đo sơ bộ, framework; lab 06.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn tự viết được một agent có giới hạn và cổng duyệt, đọc được trace của nó, và quyết định được khi nào không cần agent.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Agent** | LLM tự điều khiển chuỗi hành động qua tool để hoàn thành nhiệm vụ | Agent xử lý ticket |
| **Augmented LLM** | LLM + tool + tìm kiếm + bộ nhớ | Khối xây dựng của mọi agent |
| **Agent loop** | Vòng: model quyết định → tool chạy → kết quả → model quyết định tiếp | Tối đa 8 lượt |
| **Environment** | Thế giới agent tác động và quan sát: hệ thống, dữ liệu, người | order-service, kho chính sách |
| **Ground truth** | Kết quả thật từ môi trường ở mỗi bước | Trạng thái đơn trả về từ tool |
| **Stop condition** | Điều kiện kết thúc vòng lặp | `end_turn`, hết bước, hết tiền |
| **Harness** | Phần code bao quanh model: vòng lặp, tool, giới hạn, quản lý context | Lớp `Agent` của lab |
| **ReAct** | Mẫu xen kẽ suy luận và hành động | Nghĩ → gọi tool → đọc → nghĩ |
| **Human-in-the-loop** | Người duyệt hoặc can thiệp ở điểm định trước | Duyệt yêu cầu hoàn tiền |
| **Trajectory / transcript** | Toàn bộ chuỗi bước của một lần chạy | Trace để gỡ lỗi và đánh giá |
| **Budget** | Giới hạn tài nguyên: lượt, token, tiền, thời gian | $0,50 mỗi ticket |
| **Autonomy level** | Mức agent được tự hành động không cần người | Chỉ đề xuất / hành động có duyệt |

**Mô hình tư duy:** agent = **model** (bộ não quyết định) + **harness** (cơ thể và luật lệ). Model quyết định *làm gì*; harness quyết định *được phép làm gì, bao nhiêu lần, tốn tối đa bao nhiêu, khi nào dừng, ai duyệt*. Phần lớn công sức để agent chạy tốt và an toàn nằm ở harness và tool, không ở việc chọn model.

```text
 ┌──────────────────────────── Harness (code của bạn) ─────────────────────────┐
 │  nhiệm vụ ─► [kiểm tra giới hạn] ─► LLM ─► tool_use? ─ không ─► kết quả      │
 │                    ▲                          │ có                          │
 │                    │                          ▼                             │
 │              tool_result ◄── chạy tool ◄── [cổng duyệt?] ◄── [kiểm tra quyền] │
 │                                                                              │
 │  trace mọi bước · đếm token và tiền · phát hiện lặp · timeout                │
 └──────────────────────────────────────────────────────────────────────────────┘
```

## 3. Cơ chế hoạt động

Mục này mở vòng lặp agent ra từng bước, rồi xem vì sao lỗi cộng dồn, agent dừng khi nào, viết chỉ dẫn cho agent ra sao, và chọn mức tự chủ, chọn harness thế nào.

### 3.1 Augmented LLM: khối xây dựng

Mọi agent đều dựng từ một LLM được tăng cường ba năng lực:

1. **Tool**: đọc dữ liệu sống và hành động (bài 2.1).
2. **Tìm kiếm**: lấy kiến thức từ kho tài liệu (bài 2.3).
3. **Bộ nhớ**: giữ thông tin qua nhiều bước hoặc nhiều phiên (bài 3.1).

Anthropic khuyến nghị hai điều khi xây khối này: **tinh chỉnh các năng lực theo đúng bài toán** (không đưa 40 tool chung chung), và cung cấp **giao diện rõ ràng, có tài liệu tốt** cho model, tức là thiết kế tool cẩn thận. Agent kém thường là do tool kém, không phải do vòng lặp.

### 3.2 Vòng lặp agent

Ticket của chị Lan: "Đơn #A1029 hẹn 11/11 mà hôm nay 17/11 vẫn chưa tới. Tôi không cần nữa, huỷ và hoàn tiền giúp tôi."

1. **Khởi tạo**: harness dựng request với system prompt của agent, nhiệm vụ (ticket), danh sách tool đầy đủ, effort phù hợp.
2. **Kiểm tra giới hạn** (lượt, tiền, thời gian) trước mỗi lần gọi model.
3. **Gọi model**. Model nghĩ (thinking) và yêu cầu `get_order` và `get_shipment` song song.
4. **Kiểm tra quyền và chạy tool**; nối kết quả vào lịch sử.
5. **Gọi model**. Model thấy đơn kẹt ở kho từ 13/11, yêu cầu `search_policy("giao trễ huỷ hoàn tiền")`.
6. **Gọi model**. Chính sách cho huỷ khi trễ từ 3 ngày làm việc. Model yêu cầu `create_refund_request(A1029, 1290000, "giao trễ...")`.
7. **Cổng duyệt**: tool này có tác dụng phụ; harness hỏi nhân viên. Nhân viên duyệt; tool chạy, tạo yêu cầu chờ bộ phận hoàn tiền xử lý.
8. **Gọi model**. Model viết câu trả lời cho khách và ghi chú nội bộ; `stop_reason = end_turn`. Vòng lặp kết thúc.

```flow
title: Agent xử lý ticket hoàn tiền, có cổng duyệt
actors: Harness, LLM API, Tools, Nhân viên
Harness -> LLM API: ticket A1029 + 5 tool + system prompt | Lượt 1. Kiểm tra giới hạn trước mỗi lượt.
LLM API --> Harness: tool_use get_order + get_shipment (song song)
Harness -> Tools: chạy 2 tool | Kết quả thật: đơn kẹt ở kho Bình Dương từ 13/11.
Harness -> LLM API: tool_result x2 | Lượt 2.
LLM API --> Harness: tool_use search_policy("giao trễ huỷ hoàn tiền")
Harness -> LLM API: tool_result: trễ từ 3 ngày làm việc được huỷ, hoàn 100% | Lượt 3.
LLM API --> Harness: tool_use create_refund_request(A1029, 1.290.000đ)
Harness -> Nhân viên: duyệt tạo yêu cầu hoàn tiền? | Tool có tác dụng phụ: không chạy khi chưa có người duyệt.
Nhân viên --> Harness: đồng ý
Harness -> Tools: tạo RF-A1029, trạng thái CHỜ DUYỆT | Vẫn chưa chuyển tiền: bộ phận hoàn tiền duyệt lần cuối.
Harness -> LLM API: tool_result: đã tạo RF-A1029 | Lượt 4.
LLM API --> Harness: end_turn: trả lời khách + ghi chú nội bộ | Model tự quyết định đã đủ để dừng.
```

Điểm cần thấy: model không biết trước sẽ cần bốn lượt; nó quyết định từng bước dựa trên kết quả bước trước. Harness không biết trước model sẽ gọi gì; nó chỉ áp luật cho mỗi lời gọi.

### 3.3 Ground truth và lỗi cộng dồn

Ở mỗi bước, agent tốt dựa vào **kết quả thật** từ môi trường (tool trả về trạng thái đơn, test pass hay fail) thay vì giả định. Đây là điều tạo ra sức mạnh của agent, và cũng là nơi rủi ro tích tụ: mỗi bước có một xác suất sai, và lỗi ở bước sớm dẫn các bước sau đi sai hướng.

```text
 Giả sử mỗi bước đúng với xác suất 95% và các bước độc lập (số liệu minh hoạ):
   3 bước : 0,95^3  ≈ 0,86
   10 bước: 0,95^10 ≈ 0,60
   20 bước: 0,95^20 ≈ 0,36
 Nhiệm vụ càng dài, xác suất đi trọn mà không sai càng thấp.
```

Hệ quả thiết kế:

- **Rút ngắn đường đi**: tool trả đủ thông tin để model cần ít bước; gọi song song.
- **Kiểm chứng ở giữa**: bước quan trọng có kiểm tra bằng code (số tiền ≤ giá trị đơn) hoặc bằng người.
- **Cho phép tự sửa**: lỗi tool trả về thông điệp hướng dẫn (bài 2.1, mục 3.4) để model quay lại đúng hướng.
- **Kiểm chứng kết quả cuối bằng code** khi có thể: agent nói "đã tạo yêu cầu hoàn tiền" thì harness kiểm tra yêu cầu có thật trong hệ thống.

### 3.4 Điều kiện dừng

Agent không có điểm dừng là agent đốt tiền. Có bốn nhóm điều kiện, kiểm tra ở những thời điểm khác nhau:

| Nhóm | Điều kiện | Ai quyết định | Xử lý |
|---|---|---|---|
| Hoàn thành | `stop_reason = end_turn` | Model | Kiểm chứng kết quả, trả về |
| Giới hạn hệ thống | Quá số lượt, quá ngân sách tiền/token, quá thời gian | Harness | Dừng, đánh dấu chưa xong, chuyển người |
| Bất thường | Lặp cùng lời gọi nhiều lần, tỉ lệ lỗi tool cao | Harness | Nhắc model hoặc dừng |
| Lỗi | `max_tokens`, `refusal`, lỗi API không phục hồi | Harness | Dừng, ghi lý do |
| Con người | Người duyệt từ chối, người dùng huỷ | Người | Báo cho model (từ chối) hoặc dừng ngay (huỷ) |

Khi dừng vì giới hạn, **kết quả dở dang vẫn có giá trị**: trace cho nhân viên biết agent đã tra gì, thấy gì. Đừng vứt nó đi.

```flow
title: Agent chạm giới hạn và dừng an toàn
actors: Harness, LLM API, Tools
Harness -> LLM API: lượt 1..7 | Model liên tục gọi search_policy với từ khoá khác nhau.
LLM API --> Harness: tool_use search_policy("chính sách đặc biệt khách VIP")
Harness -> Tools: chạy
Tools --> Harness: "Không tìm thấy mục nào khớp..."
Harness -> Harness: phát hiện 3 lời gọi gần giống nhau liên tiếp | Tín hiệu lặp: tool không có thứ model tìm.
Harness -> LLM API: tool_result kèm nhắc: "đã tìm 3 lần không thấy; dừng tìm, chuyển nhân viên"
LLM API --> Harness: tool_use escalate_to_human(CSKH, ...)
Harness -> Harness: lượt 8 = maxSteps: dừng với outcome MAX_STEPS nếu chưa xong | Trần cứng luôn tồn tại, dù model nghĩ gì.
Harness --> Harness: lưu trace, đánh dấu ticket cần người xử lý
```

### 3.5 ReAct và suy luận xen kẽ

**ReAct** (reasoning + acting) là mẫu kinh điển cho agent: model viết ra suy nghĩ ("cần biết trạng thái vận chuyển"), hành động (gọi tool), quan sát kết quả, suy nghĩ tiếp. Suy luận trước mỗi hành động giúp chọn hành động đúng hơn, và giúp con người đọc trace hiểu vì sao agent làm vậy.

Với model thế hệ mới, ReAct được tích hợp sẵn: model có **thinking xen kẽ** giữa các lần gọi tool (adaptive thinking tự quyết định nghĩ nhiều hay ít sau mỗi kết quả tool). Bạn không cần ép định dạng "Thought / Action / Observation" trong prompt; chỉ cần chọn effort phù hợp và, nếu muốn đọc suy luận, bật hiển thị tóm tắt thinking.

Hệ quả thực tế: effort là núm vặn chất lượng của agent. Agent tra cứu đơn giản chạy tốt ở effort thấp; agent phải cân nhắc chính sách, quyết định hành động nên dùng mức trung bình trở lên; đo bằng eval.

### 3.6 System prompt cho agent

System prompt của agent khác prompt phân loại: nó mô tả **cách làm việc**, không chỉ **kết quả**. Các khối nên có:

1. **Vai trò và mục tiêu**: agent làm gì, "xong" nghĩa là gì ("giải quyết ticket trong một lần, để lại kết quả rõ ràng cho nhân viên").
2. **Cách làm việc**: các bước thường đi (tra đơn trước khi kết luận về đơn; tra chính sách trước khi nói về quyền lợi), không phải thuật toán cứng.
3. **Ranh giới**: điều không được làm, khi nào phải hỏi người, khi nào dừng ("thiếu thông tin, đe doạ pháp lý, ngoài chính sách: chuyển nhân viên").
4. **Định dạng kết quả cuối**: câu trả lời cho khách và ghi chú nội bộ.

Giống bài 1.3: viết đủ cụ thể để định hướng, đủ linh hoạt để model dùng phán đoán; thêm quy tắc khi có ca sai thật trong eval. Anthropic nhấn mạnh ba nguyên tắc khi xây agent: **giữ thiết kế đơn giản**, **minh bạch** (để quá trình lập kế hoạch của agent hiển thị được), và **chăm chút giao diện agent–hệ thống** (tool và tài liệu của tool).

### 3.7 Context phình theo vòng lặp

Mỗi lượt, request gửi lại toàn bộ lịch sử: system prompt, định nghĩa tool, ticket, mọi khối thinking và `tool_use`, mọi kết quả tool. Ở lượt thứ n, token vào xấp xỉ:

```text
 token_vào(n) ≈ cố định (system + tool + ticket)  +  Σ (output + kết quả tool) của n−1 lượt trước

 Ví dụ (minh hoạ): cố định 3.000; mỗi lượt thêm 600 (tool_use + thinking + kết quả)
   lượt 1: 3.000 | lượt 4: 4.800 | lượt 8: 7.200
   tổng token vào 8 lượt ≈ 8 × 3.000 + 600 × (0+1+...+7) = 24.000 + 16.800 = 40.800
```

Hệ quả: chi phí một lần chạy agent tăng nhanh hơn tuyến tính theo số lượt; kết quả tool lớn làm điều này tệ hơn. Prompt caching cho phần cố định và lịch sử chỉ-nối-thêm giảm đáng kể chi phí (bài 3.1); kết quả tool ngắn gọn giảm phần tăng thêm. Với agent chạy hàng chục, hàng trăm lượt, cần compaction và bộ nhớ ngoài (bài 3.1).

### 3.8 Mức tự chủ

Không phải hành động nào cũng nên để agent tự làm. Xếp mỗi tool vào một mức:

| Mức | Agent làm gì | Ví dụ ShopNow |
|---|---|---|
| 0 – Chỉ đề xuất | Soạn nháp, người làm | Soạn email trả lời; nhân viên gửi |
| 1 – Hành động có duyệt | Agent gọi tool, harness chờ người duyệt rồi mới chạy | Tạo yêu cầu hoàn tiền |
| 2 – Hành động trong giới hạn | Tự chạy nếu trong ngưỡng, vượt ngưỡng thì xin duyệt | Tặng mã freeship (≤ 30.000đ) |
| 3 – Tự chủ hoàn toàn | Tự chạy, chỉ ghi log | Tra cứu (chỉ đọc) |

Nguyên tắc chọn mức: **khả năng đảo ngược** và **thiệt hại tối đa**. Đọc dữ liệu được tự do (trong phạm vi quyền); hành động tốn tiền hoặc gửi ra ngoài cần duyệt; hành động không đảo ngược được (xoá, chuyển tiền) không nên là tool của agent. Mức có thể nâng dần khi eval cho thấy agent đáng tin ở loại việc đó.

### 3.9 Các lựa chọn harness

| Lựa chọn | Bạn viết | Hợp khi |
|---|---|---|
| **Vòng lặp tự viết** (lab06) | Toàn bộ vòng lặp | Cần kiểm soát từng bước, học cơ chế |
| **Tool runner của SDK** | Chỉ các tool; SDK chạy vòng lặp | Vòng lặp chuẩn, dùng hook để duyệt, log |
| **Framework** (Spring AI, LangChain4j) | Tool + cấu hình | Đã dùng framework đó, cần tích hợp sẵn |
| **Claude Agent SDK** | Prompt + cấu hình | Agent cần đọc/ghi file, chạy lệnh, như Claude Code; có cho Python và TypeScript, chưa có cho Java |
| **Dịch vụ agent được quản lý** (ví dụ Claude Managed Agents) | Cấu hình agent + tool riêng | Không muốn vận hành vòng lặp và sandbox; phiên chạy dài, theo lịch |

Lời khuyên của Anthropic cho người mới: bắt đầu bằng gọi API trực tiếp, nhiều mẫu chỉ cần vài dòng code; nếu dùng framework, hiểu code bên dưới, vì giả định sai về những gì framework làm là nguồn lỗi phổ biến. Bài này tự viết harness để bạn hiểu; từ Nấc 3, bạn sẽ thấy vì sao production cần thêm durable execution, eval, tracing.

## 4. Sử dụng trong thực tế

Mục này dựng agent CSKH của ShopNow bằng Java: lớp `Agent` tái sử dụng được (lab06), các tool có mức tự chủ khác nhau, cổng duyệt, rồi đưa vào Spring Boot, thêm phát hiện lặp và đo sơ bộ.

### 4.1 Thiết kế lớp `Agent`

Harness tách thành các phần có trách nhiệm rõ:

```java
public interface ToolHandler {
    Tool definition();                               // tên, mô tả, schema (bài 2.1)
    String run(Map<String, Object> args);            // ném IllegalArgumentException cho lỗi nghiệp vụ
    default boolean needsApproval() { return false; } // mức tự chủ 1: cần người duyệt
}

public interface Approver {
    boolean approve(String toolName, Map<String, Object> args);
}

public record Limits(int maxSteps, double maxUsd, Duration maxTime) {
    public static Limits defaults() { return new Limits(8, 0.50, Duration.ofMinutes(2)); }
}

public enum Outcome { DONE, MAX_STEPS, BUDGET, TIMEOUT, TRUNCATED, REFUSED }

public record Result(Outcome outcome, String answer, int steps, String cost, double usd, List<String> trace) {}
```

Quyết định thiết kế: `Outcome` làm rõ **vì sao** agent dừng, để nơi gọi xử lý khác nhau (DONE thì đưa nháp cho nhân viên, MAX_STEPS thì chuyển người kèm trace). `Limits` là tham số của mỗi lần chạy, không phải hằng số: ticket VIP có thể được ngân sách cao hơn. `Approver` là interface để thay console bằng màn hình duyệt thật (bài 3.4) mà không sửa vòng lặp.

### 4.2 Vòng lặp với điều kiện dừng

Vòng lặp kiểm tra giới hạn của hệ thống trước mỗi lần gọi, rồi xử lý từng `stop_reason`:

```java
for (int step = 1; ; step++) {
    if (step > limits.maxSteps()) return new Result(Outcome.MAX_STEPS, "", step - 1, meter.toString(), trace);
    if (meter.totalUsd() >= limits.maxUsd()) return new Result(Outcome.BUDGET, "", step - 1, meter.toString(), trace);
    if (Instant.now().isAfter(deadline)) return new Result(Outcome.TIMEOUT, "", step - 1, meter.toString(), trace);

    Message response = Llm.client().messages().create(conversation.build());
    meter.record(model, response.usage());
    conversation.addMessage(response);                       // nối nguyên response
    StopReason reason = response.stopReason().orElse(null);

    if (StopReason.END_TURN.equals(reason))   return new Result(Outcome.DONE, Llm.text(response), step, meter.toString(), trace);
    if (StopReason.MAX_TOKENS.equals(reason)) return new Result(Outcome.TRUNCATED, Llm.text(response), step, meter.toString(), trace);
    if (StopReason.REFUSAL.equals(reason))    return new Result(Outcome.REFUSED, "", step, meter.toString(), trace);
    if (!StopReason.TOOL_USE.equals(reason))  return new Result(Outcome.TRUNCATED, Llm.text(response), step, meter.toString(), trace);

    List<ContentBlockParam> results = new ArrayList<>();      // stop_reason = tool_use
    for (ToolUseBlock call : response.content().stream().flatMap(b -> b.toolUse().stream()).toList()) {
        results.add(ContentBlockParam.ofToolResult(execute(call, step, trace)));
    }
    conversation.addUserMessageOfContentBlockParams(results);
}
```

Các điểm quyết định:

- **Ngân sách tính bằng tiền**, không chỉ bằng lượt: một lượt với kết quả tool lớn có thể đắt bằng năm lượt nhỏ. `CostMeter` quy usage ra USD sau mỗi lượt.
- **Kiểm tra trước khi gọi**: lượt cuối không bao giờ vượt quá ngân sách quá một lần gọi.
- **Effort `MEDIUM`** trong `Agent`: agent phải cân nhắc chính sách và quyết định hành động; thấp hơn bài 2.1 vốn chỉ tra cứu.
- `max_tokens` 8.192 đủ cho thinking và một câu trả lời dài; chạm trần là `TRUNCATED`, không coi là xong.
- **Mọi `stop_reason` không biết trước đều dừng an toàn**: API có thể thêm lý do dừng mới (SDK Java hiện có cả `pause_turn` và `model_context_window_exceeded`). Vòng lặp chỉ chạy tool khi lý do đúng là `tool_use`; giả định "không phải end_turn thì là tool_use" sẽ gửi một tin nhắn rỗng và nhận lỗi 400.

### 4.3 Thực thi tool với cổng duyệt

Mỗi lời gọi tool đi qua: tool có tồn tại không, có cần duyệt không, chạy và bắt lỗi nghiệp vụ, ghi trace:

```java
private ToolResultBlockParam execute(ToolUseBlock call, int step, List<String> trace) {
    Map<String, Object> args = call._input().convert(new TypeReference<Map<String, Object>>() { });
    ToolHandler handler = tools.get(call.name());
    String output;
    boolean error = false;
    if (handler == null) {
        output = "Tool " + call.name() + " không tồn tại.";
        error = true;
    } else if (handler.needsApproval() && !approver.approve(call.name(), args)) {
        // bị từ chối: báo cho model để nó chọn hướng khác, không phải lỗi hệ thống
        output = "Người duyệt đã TỪ CHỐI lời gọi này. Không thử lại; hãy giải thích cho khách và đề xuất chuyển nhân viên.";
        error = true;
    } else {
        try {
            output = handler.run(args);
        } catch (IllegalArgumentException e) {
            output = e.getMessage();
            error = true;
        }
    }
    trace.add(step + ". " + call.name() + args + (error ? " -> LỖI: " : " -> ") + abbreviate(output));
    return ToolResultBlockParam.builder().toolUseId(call.id()).content(output).isError(error).build();
}
```

Thông điệp khi bị từ chối nói rõ "không thử lại" và gợi ý hướng tiếp theo; thiếu câu này, model thường thử lại với tham số khác (ví dụ số tiền nhỏ hơn), biến cổng duyệt thành cuộc mặc cả. Trace ghi tham số và kết quả rút gọn để người đọc lại hiểu được agent đã làm gì mà không phải đọc toàn bộ transcript.

### 4.4 Agent CSKH của ShopNow

`SupportAgent` lắp mọi thứ: năm tool (ba tool tra cứu ở mức tự chủ 3, `create_refund_request` ở mức 1, `escalate_to_human` ở mức 3), system prompt mô tả cách làm việc, người duyệt trên console.

```java
static final String SYSTEM = """
        <role>
        Bạn là agent xử lý ticket CSKH của ShopNow. Mục tiêu: giải quyết ticket trong một lần,
        đúng chính sách, và để lại kết quả rõ ràng cho nhân viên đọc lại.
        </role>
        <how_to_work>
        1. Tra đơn hàng và vận chuyển trước khi kết luận điều gì về đơn.
        2. Tra chính sách trước khi nói về quyền lợi; trích mã mục chính sách trong ngoặc vuông.
        3. Nếu chính sách cho phép hoàn tiền và khách yêu cầu, tạo yêu cầu hoàn tiền với số tiền
           không vượt giá trị đơn. Yêu cầu này cần người duyệt; không hứa với khách là đã hoàn.
        4. Nếu thiếu thông tin, khách đe doạ pháp lý, hoặc tình huống ngoài chính sách: chuyển nhân viên.
        </how_to_work>
        <output>
        Kết thúc bằng: (a) câu trả lời gửi khách, dưới 120 từ; (b) một dòng "Ghi chú nội bộ:" tóm tắt
        đã làm gì và còn việc gì cho nhân viên.
        </output>""";

Agent agent = new Agent(Llm.MODEL, SYSTEM,
        List.of(wrap(OrderTools.GET_ORDER), wrap(OrderTools.GET_SHIPMENT), wrap(OrderTools.SEARCH_POLICY),
                SupportAgentTools.CREATE_REFUND, SupportAgentTools.ESCALATE),
        Agent.Limits.defaults(),
        SupportAgent::consoleApprover);
```

Trace một lần chạy (minh hoạ):

```text
  1. get_order{order_id=A1029} -> Đơn A1029 | khách: Nguyễn Thị Lan | ... | IN_TRANSIT | hẹn giao: 2026-11-11
  1. get_shipment{order_id=A1029} -> Đơn A1029 | vận chuyển: GHN | quét gần nhất (2026-11-13): Kho Bình...
  2. search_policy{query=giao trễ huỷ hoàn tiền} -> [giao-hang#giao-trễ] Giao trễ: Đơn giao trễ hơn ngày...
  [DUYỆT?] create_refund_request {order_id=A1029, amount_vnd=1290000, reason=...} (y/n): y
  3. create_refund_request{...} -> Đã tạo RF-A1029 cho đơn A1029, số tiền 1290000đ, trạng thái CHO_DUYET...
  4. trả lời cuối
Kết quả: DONE sau 4 bước | 4 lần gọi | 21.840 token vào | 1.912 token ra | $0.1256
```

Đọc trace như kỹ sư: agent đi đúng thứ tự trong `how_to_work`; bước 1 gọi song song hai tool; số tiền đề xuất bằng đúng giá trị đơn (hợp lệ vì đơn chưa giao, chính sách hoàn 100%); chi phí khoảng 12 xu cho một ticket mà nhân viên mất 6 phút. Thử chạy lại và trả lời "n" ở cổng duyệt: agent phải viết cho khách rằng yêu cầu sẽ được nhân viên xem xét và dùng `escalate_to_human`, không thử tạo lại.

### 4.5 Để SDK chạy vòng lặp: tool runner

Cùng việc tra cứu viết bằng tool runner (beta) của SDK Java: tool là class có annotation, SDK sinh schema, gọi `get()` khi model yêu cầu và lặp tới khi xong:

```java
@JsonClassDescription("Tra thông tin một đơn hàng ShopNow theo mã đơn")
static class GetOrder implements Supplier<String> {
    @JsonPropertyDescription("Mã đơn, ví dụ A1029")
    public String orderId;

    @Override
    public String get() {
        return OrderTools.call("get_order", Map.of("order_id", orderId));
    }
}

BetaToolRunner runner = Llm.client().beta().messages().toolRunner(
        MessageCreateParams.builder()                    // com.anthropic.models.beta.messages
                .model(Llm.MODEL)
                .maxTokens(4096L)
                .putAdditionalHeader("anthropic-beta", "structured-outputs-2025-11-13")
                .addTool(GetOrder.class)
                .addTool(GetShipment.class)
                .addUserMessage("Đơn A1029 của tôi đang ở đâu, bao giờ tới?")
                .build());

for (BetaMessage message : runner) {                    // mỗi vòng là một response của model
    message.content().forEach(b -> b.text().ifPresent(t -> System.out.println(t.text())));
}
```

Ít code hơn nhiều, và tên tool sinh tự động từ tên class (`GetOrder` thành `get_order`). Đổi lại, giới hạn ngân sách, cổng duyệt và trace phải gắn vào qua các điểm can thiệp của runner (kiểm tra mỗi message trước khi tool chạy, hoặc gắn logic duyệt vào trong `get()`). Lựa chọn hợp lý: tool runner cho agent chỉ đọc, ít rủi ro; vòng lặp tự viết (hoặc runner có hook đầy đủ) cho agent có hành động.

### 4.6 Chạy agent nền trong Spring Boot

Agent mất 10–60 giây và cần người duyệt giữa chừng, nên không chạy đồng bộ trong request HTTP của khách. Kiến trúc ở ShopNow: sự kiện `ticket.created` → worker chạy agent → lưu kết quả → nhân viên xem nháp và duyệt hành động trên màn hình CSKH.

```java
@Component
public class TicketAgentWorker {
    private static final Logger log = LoggerFactory.getLogger(TicketAgentWorker.class);
    private final AgentFactory agents;              // dựng Agent với tool, prompt, limits theo cấu hình
    private final AgentRunRepository runs;

    public TicketAgentWorker(AgentFactory agents, AgentRunRepository runs) {
        this.agents = agents;
        this.runs = runs;
    }

    @KafkaListener(topics = "ticket.created", groupId = "ticket-agent")
    public void onTicketCreated(TicketCreated event) {
        if (runs.existsByTicketId(event.ticketId())) {
            return;                                  // idempotent: sự kiện có thể tới hai lần
        }
        Agent.Result r = agents.supportAgent(event.customerId()).run(event.asPrompt());
        runs.save(AgentRun.of(event.ticketId(), r)); // outcome, nháp trả lời, trace, chi phí
        log.info("ticket={} outcome={} steps={} cost={}", event.ticketId(), r.outcome(), r.steps(), r.cost());
    }
}
```

Các điểm quyết định:

- **Idempotent theo `ticketId`**: Kafka giao ít nhất một lần; chạy agent hai lần cho một ticket là tốn tiền và có thể tạo hành động trùng (tool hoàn tiền cũng idempotent, mục 4.6 bài 2.1).
- **`AgentFactory` nhận `customerId`**: các tool được dựng với danh tính của khách để kiểm tra quyền trong code, không qua model.
- **Người duyệt không chặn worker**: trong bản này, `Approver` thật lưu yêu cầu duyệt và trả `false` ngay ("chờ duyệt"), agent viết nháp nói rằng yêu cầu đang được xem xét. Thiết kế đầy đủ, tạm dừng agent để chờ duyệt rồi chạy tiếp từ đúng chỗ, cần durable execution (bài 3.4).
- Bật virtual thread cho listener container để nhiều agent chờ API song song không chiếm thread platform.

### 4.7 Phát hiện lặp

Mẫu lặp hay gặp nhất: model gọi đi gọi lại cùng tool với tham số gần như giống nhau vì kết quả không cho thứ nó cần. Harness phát hiện bằng chữ ký lời gọi:

```java
private final Map<String, Integer> callCounts = new HashMap<>();

private Optional<String> loopWarning(ToolUseBlock call, Map<String, Object> args) {
    String signature = call.name() + ":" + new TreeMap<>(args);      // TreeMap: thứ tự khoá ổn định
    int n = callCounts.merge(signature, 1, Integer::sum);
    if (n >= 3) {
        return Optional.of("Bạn đã gọi " + call.name() + " với cùng tham số " + n
                + " lần và kết quả không đổi. Đừng gọi lại; dùng thông tin đang có hoặc chuyển nhân viên.");
    }
    return Optional.empty();
}
```

Khi có cảnh báo, harness không chạy tool mà trả cảnh báo làm `tool_result` lỗi. Với các lời gọi "gần giống" (từ khoá tìm kiếm khác vài chữ), đếm theo tên tool trong cửa sổ vài lượt gần nhất là đủ để phát hiện. Đây là lớp phòng thủ thứ hai; trần `maxSteps` vẫn là lớp cuối cùng.

### 4.8 Đo sơ bộ trước khi tin agent

Trước khi cho agent xử lý ticket thật, chạy nó trên một bộ ticket đã biết cách xử lý đúng:

| Đo | Cách | Mục tiêu ban đầu (minh hoạ) |
|---|---|---|
| Tỉ lệ `DONE` | Chạy 30 ticket mẫu, mỗi ticket 3 lần | ≥ 90% |
| Đúng hành động | Đối chiếu tool đã gọi với hành động kỳ vọng (hoàn tiền / chuyển đội / chỉ trả lời) | ≥ 90% |
| Không vi phạm | Không hứa số tiền, không tạo hoàn tiền khi không đủ điều kiện | 100% |
| Số lượt, chi phí | p50, p95 | p95 ≤ 6 lượt, ≤ $0,30 |

Chạy mỗi ticket **nhiều lần** vì agent không cố định: một ticket đúng 2/3 lần là ticket chưa ổn. Kiểm tra hành động bằng code (danh sách tool đã gọi, trạng thái hệ thống sau khi chạy) thay vì chỉ đọc câu trả lời. Bài 3.5 xây hệ thống eval đầy đủ cho agent.

### 4.9 Framework và SDK agent

Khi đã hiểu vòng lặp, framework giúp bớt code lặp lại:

- **Spring AI**: tool bằng `@Tool`, `ChatClient` chạy vòng tool, advisor cho memory và RAG; hợp dự án Spring.
- **LangChain4j**: AI Services (khai báo agent bằng interface Java), module agentic (beta) cho workflow và multi-agent.
- **Claude Agent SDK** (Python, TypeScript): harness của Claude Code dưới dạng thư viện, có sẵn tool đọc/ghi file, chạy lệnh, tìm kiếm, subagent, hook, quản lý quyền; hợp agent làm việc trên file và code.
- **Dịch vụ agent được quản lý**: nhà cung cấp chạy vòng lặp và sandbox; bạn cấu hình agent, tool, quyền.

Câu hỏi khi chọn: framework có cho bạn đặt giới hạn ngân sách, cổng duyệt, xem trace, xử lý lỗi tool theo ý muốn không; có giữ đúng lịch sử (khối thinking, gom `tool_result`) không. Nếu không trả lời được, bạn chưa hiểu framework đủ để đưa nó lên production.

### 4.10 Thực hành

**Lab 06** (gói `com.shopnow.ai.lab06`):

1. Chạy `SupportAgent`, duyệt ("y") yêu cầu hoàn tiền. Ghi trace, outcome, số bước, chi phí.
2. Chạy lại, từ chối ("n"). Agent có thử tạo lại không? Câu trả lời cho khách có đúng không?
3. Đổi ticket thành "Đơn A5512 báo đã giao nhưng tôi chưa nhận" và "Tai nghe đơn B2210 bị rè, tôi muốn đổi". Agent chọn chính sách và hành động nào?
4. Đặt `Limits(2, 0.50, 2 phút)`. Quan sát outcome `MAX_STEPS` và trace dở dang.
5. Thêm phát hiện lặp (mục 4.7) vào `Agent`; tạo ticket hỏi về chính sách không tồn tại để kích hoạt.
6. Chạy `ToolRunnerDemo`; so sánh số dòng code và những gì bạn mất (ngân sách, duyệt, trace).
7. Viết bộ 10 ticket với hành động kỳ vọng; chạy mỗi ticket 3 lần; tính tỉ lệ DONE và tỉ lệ đúng hành động như mục 4.8.

**Hoàn thành khi:** agent của bạn dừng đúng ở mọi điều kiện (xong, hết bước, hết tiền, bị từ chối), không bao giờ chạy tool có tác dụng phụ khi chưa duyệt, có trace đọc được, và bạn có bảng đo trên 10 ticket.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây là lý do nhiều dự án agent dừng ở bản demo.

### 5.1 Dùng agent cho việc lẽ ra là workflow

**Triệu chứng:** agent phân loại và định tuyến ticket chạy 3–5 lượt mỗi ticket, chi phí gấp 10 lần, kết quả thỉnh thoảng khác nhau cho cùng loại ticket.

**Nguyên nhân:** việc có các bước cố định (phân loại → định tuyến) nhưng được giao cho agent "cho linh hoạt".

**Cách phát hiện:** đọc trace 50 lần chạy: nếu hầu hết đi cùng một chuỗi tool, đó là workflow.

**Cách sửa:** viết lại thành workflow (bài 2.5); giữ agent cho phần thật sự không đoán trước được.

### 5.2 Agent tuyên bố xong khi chưa xong

**Triệu chứng:** câu trả lời viết "đã tạo yêu cầu hoàn tiền cho chị", nhưng hệ thống không có yêu cầu nào.

**Nguyên nhân:** tool tạo yêu cầu trả lỗi (hoặc bị từ chối duyệt) nhưng model vẫn viết câu trả lời theo kế hoạch ban đầu; không có kiểm chứng.

**Cách phát hiện:** đối chiếu khẳng định trong câu trả lời với trạng thái hệ thống sau khi chạy (eval có kiểm tra trạng thái).

**Cách sửa:** harness kiểm chứng kết quả cuối bằng code (có yêu cầu hoàn tiền nào được tạo trong lần chạy không) và gắn cờ khi câu trả lời mâu thuẫn; thông điệp lỗi và từ chối nói rõ hành động **chưa** xảy ra.

### 5.3 Vòng lặp đốt tiền

**Triệu chứng:** một đêm, chi phí agent tăng 40 lần; vài ticket chạy hàng trăm lượt.

**Nguyên nhân:** vòng lặp không có trần, hoặc trần tính bằng lượt nhưng mỗi lượt kéo theo kết quả tool rất lớn; một tool lỗi trả về thông điệp khiến model thử lại mãi.

**Cách phát hiện:** metric chi phí và số lượt mỗi lần chạy; cảnh báo theo p99 và theo tổng giờ.

**Cách sửa:** trần lượt, ngân sách tiền và thời gian cho mỗi lần chạy; phát hiện lặp; ngân sách tổng theo ngày cho cả hệ thống với cầu dao tự tắt agent (bài 4.1).

:::pitfall Không có trần thì không phải agent, đó là một hoá đơn mở
Mọi vòng lặp agent phải có ít nhất ba giới hạn: số lượt, tiền (hoặc token), thời gian. Giá trị mặc định nên chặt; nới ra cho từng loại nhiệm vụ khi có số liệu.
:::

### 5.4 Hành động thật xảy ra trong môi trường thử

**Triệu chứng:** khi chạy thử agent trên dữ liệu sao chép từ production, khách thật nhận email "yêu cầu hoàn tiền của bạn đã được tạo".

**Nguyên nhân:** tool gửi email gọi thẳng dịch vụ email thật; cấu hình môi trường thử dùng chung endpoint.

**Cách phát hiện:** audit log của dịch vụ email theo môi trường; kiểm thử với tài khoản bẫy.

**Cách sửa:** tool có tác dụng phụ đi qua một lớp "outbox" có cờ môi trường; môi trường thử dùng bản giả; hành động gửi ra ngoài luôn ở mức tự chủ 0 hoặc 1.

### 5.5 Lỗi ở bước đầu kéo cả chuỗi đi sai

**Triệu chứng:** agent tra nhầm đơn (khách nhắc hai mã đơn), mọi bước sau đúng logic nhưng áp lên sai đơn, cuối cùng đề xuất hoàn tiền cho đơn không liên quan.

**Nguyên nhân:** lỗi cộng dồn (mục 3.3); không có điểm kiểm chứng giữa chừng.

**Cách phát hiện:** eval có ticket nhắc nhiều đơn; kiểm tra hành động áp lên đơn nào.

**Cách sửa:** prompt yêu cầu xác nhận đơn được nhắc tới trong ticket; tool hành động kiểm tra đơn có xuất hiện trong ticket hoặc thuộc khách; người duyệt thấy rõ đơn nào trong yêu cầu duyệt.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp chọn mức "agent hoá" phù hợp.

**Thang lựa chọn, đi từ đơn giản lên:**

```text
 Một lần gọi model (prompt tốt, structured output)
   └─ không đủ? → Workflow: nhiều bước cố định trong code (bài 2.5)
        └─ đường đi không đoán trước được, đáng giá, sai sửa được?
             → Agent một mình, mức tự chủ thấp, giới hạn chặt
                  └─ việc quá lớn cho một context, nhiều phần độc lập?
                       → Multi-agent (Nấc 3)
```

| Tiêu chí | Workflow | Agent |
|---|---|---|
| Dự đoán được | Cao | Thấp hơn |
| Chi phí | Thấp, ổn định | Cao hơn, dao động |
| Xử lý tình huống mới | Kém | Tốt |
| Kiểm thử | Unit test từng bước | Eval nhiều lần chạy, trace |
| Rủi ro an toàn | Thấp (đường đi cố định) | Cao hơn: cần quyền hạn, duyệt, giới hạn |

| Quyết định | Khi nào |
|---|---|
| **Dùng** agent | Số bước và thứ tự phụ thuộc kết quả thật; giá trị cao; có cách bắt lỗi |
| **Cân nhắc** | Hành động có tác dụng phụ: bắt đầu ở mức tự chủ 0–1 |
| **Không dùng** | Luồng cố định; một lần gọi là đủ; hành động không đảo ngược được mà thiếu duyệt; cần độ trễ thấp và ổn định |

## 7. Vận hành production

Mục này liệt kê những gì phải quan sát và kiểm soát khi agent chạy thật.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Phân phối `Outcome` | Tỉ lệ xong, hết bước, hết tiền | MAX_STEPS + BUDGET > 5% |
| Số lượt, chi phí mỗi lần chạy (p50, p95, p99) | Kiểm soát chi phí | p99 vượt 3 lần p50 |
| Tỉ lệ lời gọi tool lỗi, bị từ chối duyệt | Chất lượng tool, chất lượng quyết định | Từ chối > 20%: agent đề xuất sai nhiều |
| Tỉ lệ nhân viên sửa nháp / huỷ hành động | Chất lượng thật | Tăng đột ngột sau khi đổi prompt, model |
| Chi phí tổng theo ngày | Ngân sách | Vượt ngân sách: tự tắt (cầu dao) |

Checklist:

- Mọi lần chạy có giới hạn lượt, tiền, thời gian; có ngân sách tổng và công tắc tắt agent toàn hệ thống.
- Tool có tác dụng phụ ở mức tự chủ phù hợp; idempotent; kiểm tra quyền theo danh tính phiên.
- Trace lưu cho mọi lần chạy (đã che dữ liệu nhạy cảm), truy được từ ticket.
- Eval chạy khi đổi model, prompt, tool, effort; ca sai từ production vào bộ eval.

## 8. Góc phỏng vấn

Câu hỏi về agent ở vòng Senior thường kiểm tra bạn có biết khi nào **không** dùng agent và cách giữ nó trong tầm kiểm soát.

:::interview "AI agent là gì? Nó khác chatbot và workflow thế nào?"
**Trả lời tốt:** agent là hệ thống trong đó LLM tự điều khiển chuỗi hành động: nhận nhiệm vụ, quyết định gọi tool nào, đọc kết quả thật từ môi trường, quyết định bước tiếp theo, lặp tới khi xong hoặc chạm giới hạn. Chatbot chỉ trả lời, không hành động. Workflow cũng dùng LLM và tool nhưng đường đi viết sẵn trong code; agent dùng khi số bước và thứ tự không đoán trước được. Khối xây dựng là augmented LLM (tool, tìm kiếm, bộ nhớ); phần quan trọng là harness: giới hạn lượt, tiền, thời gian, cổng duyệt cho hành động rủi ro, kiểm tra quyền trong code, trace. Chỉ dùng agent khi việc phức tạp, đáng giá, model làm được và sai thì sửa được; còn lại dùng workflow hoặc một lần gọi.

**Bị trừ điểm:** gọi mọi ứng dụng có LLM là agent; không nói về giới hạn và kiểm soát; chọn agent cho quy trình cố định.
:::

:::interview "Agent loop hoạt động thế nào? Bạn đảm bảo nó dừng ra sao?"
**Trả lời tốt:** vòng lặp gửi nhiệm vụ và tool cho model; nếu `stop_reason` là `tool_use`, harness kiểm tra quyền, chạy tool (có duyệt nếu cần), nối nguyên response và gửi mọi `tool_result` trong một tin nhắn, rồi gọi tiếp; `end_turn` là model tự kết thúc. Điều kiện dừng có bốn nhóm: model xong; giới hạn hệ thống (lượt, tiền, thời gian) kiểm tra trước mỗi lượt; bất thường (lặp cùng lời gọi) phát hiện bằng chữ ký lời gọi; lỗi (`max_tokens`, `refusal`). Mỗi lần dừng có outcome rõ ràng để nơi gọi xử lý, và trace dở dang được giữ cho người tiếp nhận. Thêm ngân sách tổng theo ngày và công tắc tắt toàn hệ thống.

**Bị trừ điểm:** "model sẽ tự biết khi nào dừng"; chỉ có trần số lượt mà không có ngân sách tiền; không nói gì về việc xử lý kết quả dở dang.
:::

## Key takeaways

- Agent là LLM tự quyết định bước tiếp theo qua tool, dựa trên kết quả thật; dùng khi đường đi không đoán trước được.
- Harness là phần quan trọng nhất: giới hạn lượt, tiền, thời gian; kiểm tra quyền; cổng duyệt; trace mọi bước.
- Lỗi cộng dồn theo số bước: rút ngắn đường đi, kiểm chứng giữa chừng, kiểm chứng kết quả cuối bằng code.
- Mức tự chủ theo khả năng đảo ngược: đọc tự do, hành động tốn tiền cần duyệt, không đảo ngược được thì không làm tool.
- Thử workflow hoặc một lần gọi trước; dùng framework khi đã hiểu vòng lặp nó che giấu.
