---
id: art-ai-workflow-patterns
slug: ai-workflow-patterns
title: "Năm mẫu workflow với LLM: chaining, routing, song song, orchestrator-workers, evaluator-optimizer"
summary: "Khi đường đi biết trước, workflow rẻ và dễ kiểm soát hơn agent: năm mẫu kinh điển, khi nào dùng mẫu nào, cài đặt bằng Java 21 với virtual thread và structured output, xử lý lỗi từng bước và cách kết hợp các mẫu."
topic: ai
subtopic: "Agent & Workflow"
level: intermediate
readTimeMin: 36
tags: [workflow, prompt-chaining, routing, orchestrator-workers, evaluator-optimizer, virtual-thread]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-19, q-ai-20]
relatedArticles: [ai-agent-fundamentals, ai-prompt-engineering, ai-agent-planning, ai-multi-agent-architecture]
---

Sau khi có agent, đội nào cũng muốn biến mọi thứ thành agent, rồi nhận hoá đơn gấp mười và những kết quả khác nhau cho cùng một loại yêu cầu. Phần lớn công việc tự động hoá trong doanh nghiệp có đường đi biết trước: trích xuất rồi kiểm tra rồi soạn thảo; phân loại rồi chuyển nhánh; nhiều bước kiểm tra độc lập. Năm mẫu workflow trong bài này, do Anthropic tổng kết từ kinh nghiệm làm việc với nhiều đội, là bộ khối xây dựng giúp bạn tách việc lớn thành các bước LLM nhỏ, mỗi bước dễ làm đúng, dễ đo và dễ thay.

## 1. Tổng quan: workflow LLM là gì và tại sao cần

Mục này trả lời: vì sao một prompt khổng lồ hay một agent cho mọi việc đều không tốt, workflow là gì, năm mẫu giải quyết những bài toán nào, và khi nào nên dùng agent thay vì workflow.

### 1.1 Vấn đề cần giải quyết

Bộ phận CSKH của **ShopNow** muốn tự động hoá thêm nhiều việc. Hai cách làm đầu tiên đều có vấn đề:

- **Một prompt làm tất cả**: "Đọc ticket, trích mã đơn, kiểm tra chính sách, đánh giá ưu tiên, soạn email trả lời, kiểm tra giọng văn". Prompt dài 2.000 token với 30 quy tắc; model làm tốt phần này thì quên phần kia; sửa một chỗ hỏng chỗ khác; không biết lỗi nằm ở bước nào vì chỉ có một output.
- **Agent cho mọi việc**: agent tự quyết định thứ tự cho cả những việc mà thứ tự luôn giống nhau. Chi phí mỗi ticket tăng từ 1 xu lên 10 xu, độ trễ 30 giây, và đôi khi agent bỏ qua bước kiểm tra giọng văn vì "thấy không cần".

Ngoài ra còn những nhu cầu cụ thể: câu hỏi đơn giản (FAQ) đang dùng model đắt nhất như câu hỏi khó; email gửi khách cần ba bước kiểm tra độc lập (cam kết tài chính, giọng văn, lộ dữ liệu cá nhân) mà chạy tuần tự mất 9 giây; báo cáo tuần cần phân tích nhiều khía cạnh mà không biết trước là những khía cạnh nào; email trả lời khiếu nại cần sửa nhiều vòng mới đạt chuẩn.

### 1.2 Workflow LLM là gì

**Workflow** là hệ thống trong đó LLM và tool được điều phối theo **đường đi viết sẵn trong code**. Mỗi bước là một lần gọi LLM (hoặc tool) có nhiệm vụ hẹp, rõ; code quyết định bước nào chạy sau bước nào, chạy song song hay tuần tự, rẽ nhánh theo điều kiện gì.

Năm mẫu cơ bản:

| Mẫu | Ý tưởng một câu |
|---|---|
| **Prompt chaining** | Chia việc thành chuỗi bước, output bước trước là input bước sau, có cổng kiểm tra giữa các bước |
| **Routing** | Phân loại input rồi chuyển tới nhánh xử lý chuyên biệt |
| **Parallelization** | Chạy nhiều lần gọi đồng thời: các phần độc lập (sectioning) hoặc cùng một việc nhiều lần để bỏ phiếu (voting) |
| **Orchestrator-workers** | Một LLM điều phối tự chia việc (không biết trước), giao cho các worker, rồi tổng hợp |
| **Evaluator-optimizer** | Một LLM tạo, một LLM chấm theo tiêu chí và góp ý, lặp tới khi đạt |

Hình dung bếp của một nhà hàng: sơ chế → nấu → nêm nếm → trình bày (chaining); món chay chuyển sang bếp chay (routing); ba người làm ba món khai vị cùng lúc (sectioning); bếp trưởng nhìn đơn đặt tiệc rồi chia việc cho các bếp phó (orchestrator-workers); người nếm thử trả món về sửa cho tới khi đạt (evaluator-optimizer). Phép so sánh đúng ở chỗ quy trình do người thiết kế bếp đặt ra từ trước; nó dừng ở chỗ "nhân viên" ở đây là các lần gọi model, không nhớ gì giữa các bước trừ những gì bạn truyền cho nó.

Vị trí trong hệ thống: workflow là code Java bình thường (service, method), gọi LLM ở một số bước. Nó có thể chứa một bước là agent (bài 2.4), và một agent cũng có thể gọi một workflow như một tool.

### 1.3 Dùng để làm gì

- **Chaining**: trích xuất thông tin ticket → kiểm tra bằng code → lấy dữ liệu đơn → soạn trả lời.
- **Routing**: FAQ dùng model rẻ, vấn đề đơn hàng chuyển cho agent có tool, khiếu nại gay gắt soạn nháp cho trưởng nhóm duyệt.
- **Sectioning**: ba bước kiểm tra email chạy đồng thời; kiểm tra an toàn chạy song song với việc sinh câu trả lời.
- **Voting**: ba lần đánh giá độc lập "ticket có dấu hiệu gian lận không", đa số quyết định.
- **Orchestrator-workers**: phân tích nguyên nhân khiếu nại tăng trong tuần (không biết trước cần phân tích những khía cạnh nào).
- **Evaluator-optimizer**: soạn email khiếu nại, chấm theo tiêu chí, sửa tới khi đạt.

### 1.4 Vì sao chọn workflow (và khi nào không)

| | Một prompt lớn | **Workflow** | Agent |
|---|---|---|---|
| Chất lượng từng phần | Giảm khi việc nhiều | Cao: mỗi bước một việc | Phụ thuộc model tự sắp xếp |
| Gỡ lỗi | Khó: một output | Dễ: output từng bước | Cần trace, khó hơn |
| Chi phí, độ trễ | 1 lần gọi | Vài lần gọi, dự đoán được | Nhiều lượt, dao động |
| Linh hoạt với tình huống mới | Trung bình | Thấp | Cao |
| Kiểm thử | Bộ mẫu cho cả khối | Unit test và bộ mẫu từng bước | Eval nhiều lần chạy |

Nguyên tắc của Anthropic: **tìm giải pháp đơn giản nhất có thể**, chỉ thêm độ phức tạp khi cần. Workflow mang lại sự dự đoán được và nhất quán cho nhiệm vụ xác định rõ; agent hợp khi cần linh hoạt và ra quyết định theo model ở quy mô lớn.

**Khi nào không dùng workflow:**

- Một lần gọi có prompt tốt đã đạt chất lượng: thêm bước chỉ thêm chi phí và độ trễ.
- Đường đi phụ thuộc vào kết quả thật theo cách không liệt kê trước được: dùng agent.
- Các bước phụ thuộc chặt vào nhau đến mức tách ra làm mất ngữ cảnh quan trọng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [AI agent từ con số không](ai-agent-fundamentals), [Prompt engineering](ai-prompt-engineering) (structured output).

- **Mục 2**: thuật ngữ.
- **Mục 3**: cơ chế, khi nào dùng và đánh đổi của từng mẫu; kết hợp các mẫu; chi phí và độ trễ; chạy song song trong Java.
- **Mục 4**: cài đặt từng mẫu bằng Java 21 trên bài toán ShopNow (lab07); đặt workflow vào Spring Boot với timeout, metric và xử lý lỗi từng bước; cây chọn mẫu.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn nhìn một bài toán và chọn được mẫu (hoặc tổ hợp mẫu) phù hợp, cài đặt nó với lỗi và chi phí được kiểm soát.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Workflow** | LLM và tool điều phối theo đường đi viết sẵn trong code | Trích xuất → kiểm tra → soạn |
| **Step** | Một bước: một lần gọi LLM với nhiệm vụ hẹp | "Trích mã đơn từ ticket" |
| **Gate** | Kiểm tra bằng code giữa hai bước, quyết định đi tiếp hay rẽ nhánh | Mã đơn có tồn tại không |
| **Router** | Bước phân loại quyết định nhánh | FAQ / ORDER_ISSUE / COMPLAINT |
| **Sectioning** | Chia việc thành phần độc lập chạy song song | 3 bước kiểm tra email |
| **Voting** | Chạy cùng việc nhiều lần, gộp bằng đa số hoặc ngưỡng | 3 phiếu "nghi gian lận" |
| **Orchestrator** | LLM tự chia việc thành việc con lúc chạy | Lập danh sách khía cạnh cần phân tích |
| **Worker** | LLM làm một việc con | Phân tích khía cạnh "giao trễ" |
| **Synthesizer** | Bước gộp kết quả các worker | Viết báo cáo 5 ý |
| **Evaluator / optimizer** | LLM chấm theo tiêu chí / LLM tạo và sửa | Chấm email, sửa email |
| **Fan-out / fan-in** | Toả ra nhiều nhánh song song / gom kết quả | Virtual thread + `Future` |

**Mô hình tư duy:** mỗi bước LLM là một **hàm có xác suất** với input và output có kiểu (record Java, structured output); workflow là **chương trình** ghép các hàm đó bằng control flow thông thường của Java: tuần tự, `switch`, vòng lặp, chạy song song. Mọi kỹ thuật bạn đã biết (timeout, retry, bulkhead, metric từng bước, unit test) áp dụng được.

```text
 Chaining      A ─► [gate] ─► B ─► C
 Routing       R ─┬─► nhánh 1
                  ├─► nhánh 2
                  └─► nhánh 3
 Sectioning    ┌─► A ─┐
          in ──┼─► B ─┼─► gộp (code)
               └─► C ─┘
 Voting        in ─► A, A, A ─► đa số
 Orch-workers  O (tự chia) ─► W1, W2, ..., Wn ─► S (tổng hợp)
 Eval-optim    G ─► E ─ đạt? ─ không ─► G (sửa theo góp ý) ─► E ...
```

## 3. Cơ chế hoạt động

Mục này đi qua từng mẫu: cách hoạt động, khi nào dùng, đánh đổi; rồi cách kết hợp, chi phí và độ trễ, và chạy song song trong Java.

### 3.1 Prompt chaining

1. Chia việc thành chuỗi bước cố định, mỗi bước một nhiệm vụ hẹp.
2. Output của bước trước (tốt nhất là có cấu trúc) là input của bước sau.
3. Giữa các bước có **cổng (gate)** kiểm tra bằng code: dữ liệu đủ chưa, hợp lệ không; không đạt thì rẽ nhánh (hỏi lại khách, chuyển người) thay vì để lỗi lan sang bước sau.

**Dùng khi** việc tách được rõ ràng thành các bước cố định; bạn đổi độ trễ (nhiều lần gọi) lấy độ chính xác (mỗi lần gọi là một việc dễ hơn). Ví dụ ShopNow: trích xuất thông tin ticket → cổng: mã đơn tồn tại → lấy dữ liệu đơn bằng code (không phải LLM) → soạn trả lời từ dữ kiện đã kiểm chứng.

Hệ quả thực tế: không phải bước nào cũng là LLM. Bước "lấy dữ liệu đơn" là truy vấn database; bước "kiểm tra mã đơn" là code. Chỉ dùng LLM ở bước cần hiểu ngôn ngữ.

### 3.2 Routing

1. Bước router phân loại input vào một trong các nhóm (LLM với structured output, hoặc model ML truyền thống, hoặc luật).
2. Mỗi nhóm có nhánh xử lý riêng: prompt riêng, model riêng, có thể là agent hoặc workflow khác.

**Dùng khi** các loại input khác nhau rõ rệt và xử lý riêng từng loại tốt hơn xử lý chung; và việc phân loại làm được chính xác. Lợi ích kép: **chất lượng** (prompt chuyên biệt không bị quy tắc của loại khác làm nhiễu) và **chi phí** (loại dễ đi model rẻ).

```flow
title: Routing: phân loại rẻ, xử lý theo nhánh
actors: TicketService, Router (model nhỏ), Nhánh FAQ, Nhánh khác
TicketService -> Router (model nhỏ): "Shop ơi đổi trả áo trong bao nhiêu ngày vậy?" | Một lần gọi Haiku, vài trăm token.
Router (model nhỏ) --> TicketService: {route: FAQ, reason: "hỏi chính sách chung"} | Structured output: enum, code switch an toàn.
TicketService -> Nhánh FAQ: model nhỏ + prompt FAQ + chính sách | Câu hỏi dễ: không cần model đắt.
Nhánh FAQ --> TicketService: "Áo được đổi trả trong 30 ngày..."
note: ORDER_ISSUE → agent có tool (bài 2.4); COMPLAINT → model lớn soạn nháp cho trưởng nhóm duyệt.
TicketService -> Nhánh khác: (nếu router không chắc) đi nhánh an toàn nhất | Router sai là lỗi của cả hệ thống: đo độ chính xác của nó.
```

Đánh đổi: router sai thì mọi thứ phía sau sai. Đo độ chính xác của router như một bộ phân loại (bài 1.3), và cho nhánh "không chắc" đi đường an toàn (agent đầy đủ hoặc người).

### 3.3 Parallelization: sectioning và voting

**Sectioning**: chia việc thành các phần **độc lập**, chạy đồng thời, gộp bằng code.

1. Xác định các phần không phụ thuộc nhau (ba tiêu chí kiểm tra email).
2. Gọi LLM cho mỗi phần đồng thời.
3. Gộp: tất cả đạt thì đạt; một phần không đạt thì xử lý theo quy tắc.

Một biến thể quan trọng là **guardrail song song**: một lần gọi sinh câu trả lời, một lần gọi khác (model nhỏ) kiểm tra input hoặc output có vi phạm không. Anthropic ghi nhận việc tách guardrail ra một lần gọi riêng thường cho kết quả tốt hơn so với bắt cùng một lần gọi vừa trả lời vừa tự kiểm tra.

**Voting**: chạy **cùng một việc** nhiều lần (cùng prompt, hoặc vài prompt khác nhau), gộp bằng đa số hoặc ngưỡng.

1. Gọi N lần độc lập (thường 3 hoặc 5).
2. Gộp: đa số; hoặc ngưỡng thiên về an toàn (chỉ cần 1/3 phiếu "nghi ngờ" là chuyển người kiểm tra).

**Dùng khi**: sectioning khi các phần độc lập và cần nhanh, hoặc khi mỗi khía cạnh cần sự chú ý riêng; voting khi quyết định nhạy cảm và muốn giảm phương sai của một lần gọi đơn lẻ. Ngưỡng của voting là quyết định nghiệp vụ: phát hiện gian lận nên thiên về bắt nhầm hơn bỏ sót.

Đánh đổi: tổng chi phí bằng tổng các lần gọi (voting 3 phiếu tốn gấp 3); độ trễ bằng lần gọi chậm nhất (không phải tổng), nếu không bị giới hạn bởi rate limit.

### 3.4 Orchestrator-workers

Khác sectioning ở một điểm: **các việc con không biết trước**; orchestrator quyết định chúng lúc chạy dựa trên input.

1. Orchestrator (model mạnh) đọc mục tiêu, trả về danh sách việc con có cấu trúc (tiêu đề, chỉ dẫn đủ để làm độc lập).
2. Code kiểm tra danh sách (số lượng trong giới hạn, không trùng) rồi fan-out: mỗi việc con giao cho một worker (thường model rẻ hơn), chạy song song.
3. Synthesizer gộp kết quả thành sản phẩm cuối.

```flow
title: Orchestrator-workers: chia việc lúc chạy
actors: ReportService, Orchestrator, Workers, Synthesizer
ReportService -> Orchestrator: "Tìm nguyên nhân khiếu nại tăng tuần này" + mô tả dữ liệu | Model mạnh: chia việc là bước quyết định chất lượng.
Orchestrator --> ReportService: Plan{3 việc con: giao trễ theo kho, hoàn tiền chậm qua thẻ, lỗi tai nghe X2} | Không biết trước có 3 việc hay 5 việc.
ReportService -> ReportService: kiểm tra: 2–4 việc, không trùng, chỉ dẫn đủ rõ | Cổng bằng code trước khi tốn tiền cho worker.
ReportService -> Workers: 3 worker chạy song song (model rẻ) | Mỗi worker chỉ thấy việc của mình và dữ liệu cần thiết.
Workers --> ReportService: 3 kết quả phân tích ngắn
ReportService -> Synthesizer: gộp thành báo cáo 5 ý cho trưởng bộ phận
Synthesizer --> ReportService: báo cáo cuối
```

**Dùng khi** việc phức tạp mà không đoán trước được cần những việc con nào (phân tích nhiều khía cạnh, sửa code ở số file chưa biết). Đây là mẫu gần agent nhất trong các workflow và là nền móng của multi-agent ở Nấc 3: chất lượng phụ thuộc lớn vào việc orchestrator giao việc rõ ràng (mục tiêu, phạm vi, định dạng kết quả) để worker không làm trùng hoặc lạc đề.

### 3.5 Evaluator-optimizer

1. Generator tạo bản đầu.
2. Evaluator chấm theo **tiêu chí rõ ràng**, trả về kết quả có cấu trúc: đạt/không, danh sách lỗi cụ thể.
3. Đạt thì dừng; không thì generator sửa theo góp ý, quay lại bước 2.
4. Luôn có **số vòng tối đa**; hết vòng chưa đạt thì chuyển người.

```flow
title: Evaluator-optimizer: viết, chấm, sửa
actors: EmailService, Generator, Evaluator
EmailService -> Generator: soạn email trả lời khiếu nại + 5 tiêu chí | Tiêu chí rõ ràng là điều kiện để mẫu này có tác dụng.
Generator --> EmailService: bản nháp 1
EmailService -> Evaluator: chấm bản nháp 1 theo 5 tiêu chí
Evaluator --> EmailService: {pass: false, issues: ["hứa hoàn tiền trong 24 giờ", "đổ lỗi đơn vị vận chuyển"]} | Góp ý cụ thể, có thể hành động.
EmailService -> Generator: sửa theo issues, giữ phần đã đạt
Generator --> EmailService: bản nháp 2
EmailService -> Evaluator: chấm bản nháp 2
Evaluator --> EmailService: {pass: true, issues: []}
note: Tối đa 3 vòng; chưa đạt thì chuyển người duyệt kèm danh sách lỗi còn lại.
```

**Dùng khi** có tiêu chí đánh giá rõ ràng, và việc sửa theo góp ý **cải thiện được đo đạc** (giống người viết được biên tập góp ý). Không hiệu quả khi tiêu chí mơ hồ ("hay hơn"), khi evaluator không phát hiện được lỗi mà generator mắc, hoặc khi bản đầu đã đạt gần như mọi lần (tốn thêm một lần gọi vô ích).

Hệ quả thực tế: phần tiêu chí nào kiểm tra được bằng code (độ dài, có số tiền không) thì kiểm tra bằng code, rẻ và chắc chắn hơn; evaluator LLM dành cho tiêu chí cần hiểu ngôn ngữ (giọng văn, có đổ lỗi không).

### 3.6 Kết hợp các mẫu

Các mẫu là khối Lego, ghép lại theo nhu cầu. Một luồng thật của ShopNow:

```text
 ticket ─► Routing ─┬─ FAQ ─────────► 1 lần gọi model nhỏ ─────────────┐
                    ├─ ORDER_ISSUE ─► Agent có tool (bài 2.4) ──────────┤
                    └─ COMPLAINT ───► Chaining: trích xuất → dữ liệu đơn │
                                       → Evaluator-optimizer (email) ────┤
                                                                         ▼
                                   Sectioning: 3 kiểm tra song song (guardrail)
                                                                         ▼
                                                   nháp cho nhân viên / gửi khách
```

Quy tắc ghép: mỗi khối có input và output có kiểu rõ ràng; khối nào cũng có thể thay bằng phương án đơn giản hơn nếu đo thấy không cần; agent được dùng như **một bước** bên trong workflow ở chỗ cần linh hoạt.

### 3.7 Chi phí và độ trễ của từng mẫu

Với L là độ trễ một lần gọi và C là chi phí một lần gọi (giả định các lần gọi tương đương, minh hoạ):

| Mẫu | Số lần gọi | Độ trễ | Chi phí | Ghi chú |
|---|---|---|---|---|
| Chaining n bước | n | ≈ n × L | n × C | Bước không phải LLM gần như miễn phí |
| Routing | 1 + 1 | ≈ L_router + L_nhánh | Router rẻ, nhánh tuỳ | Thường **giảm** tổng chi phí nhờ nhánh rẻ |
| Sectioning k phần | k | ≈ max(L) | k × C | Nhanh hơn tuần tự k lần |
| Voting k phiếu | k | ≈ max(L) | k × C | Đổi chi phí lấy độ tin cậy |
| Orchestrator + k worker | 1 + k + 1 | ≈ L_o + max(L_w) + L_s | Tuỳ model mỗi vai | Worker dùng model rẻ |
| Evaluator-optimizer r vòng | 1 + 2r | ≈ (1 + 2r) × L | (1 + 2r) × C | Luôn có r tối đa |

Hai bẫy khi tính: (1) chạy song song **bị chặn bởi rate limit và bulkhead**: 50 lần gọi song song dưới hạn mức 30 request đồng thời không còn là max(L); (2) prompt caching thay đổi bức tranh chi phí khi nhiều bước dùng chung tài liệu dài ở đầu prompt.

### 3.8 Chạy song song trong Java

Lời gọi LLM là I/O chờ lâu, nên **virtual thread** (Java 21) là lựa chọn tự nhiên: mỗi lần gọi một virtual thread, không lo cạn thread pool.

1. `Executors.newVirtualThreadPerTaskExecutor()` trong khối try-with-resources: `close()` chờ mọi việc xong (ExecutorService là AutoCloseable từ Java 19).
2. `submit` mỗi lần gọi, giữ danh sách `Future` theo đúng thứ tự.
3. `get()` từng `Future` để gộp; quyết định chính sách lỗi: một phần lỗi thì cả việc lỗi, hay bỏ qua phần lỗi và gộp phần còn lại.

API **structured concurrency** (`StructuredTaskScope`) gói gọn mẫu này (huỷ các việc còn lại khi một việc lỗi, gom kết quả), nhưng ở Java 21 nó vẫn là tính năng preview và API còn thay đổi qua các bản; dùng `ExecutorService` cho code production cho tới khi bạn dùng bản Java có API ổn định.

Mọi lời gọi song song nên đi qua cùng một **bulkhead** (bài 1.2, mục 4.6): sectioning 3 phần × 30 ticket đồng thời là 90 lần gọi; không có giới hạn chung, bạn tự tạo cơn bão 429.

## 4. Sử dụng trong thực tế

Mục này cài đặt từng mẫu trên bài toán ShopNow bằng Java 21 (lab07, lớp `Workflows`), dùng hai hàm tiện ích trong `Llm`: `ask(model, effort, system, user)` trả text và `structured(type, model, system, user)` trả object có kiểu. Sau đó đưa workflow vào Spring Boot.

### 4.1 Chaining có cổng kiểm tra

Trích xuất bằng model nhỏ với structured output, kiểm tra bằng code, lấy dữ liệu thật, rồi mới soạn:

```java
public record TicketFacts(
        @JsonPropertyDescription("Mã đơn trong ticket, rỗng nếu không có") String orderId,
        @JsonPropertyDescription("Vấn đề khách gặp, tối đa 15 từ") String issue,
        @JsonPropertyDescription("Điều khách muốn ShopNow làm, tối đa 15 từ") String wants) {}

static String chain(String ticket) {
    TicketFacts facts = Llm.structured(TicketFacts.class, Llm.FAST_MODEL,
            "Trích xuất thông tin từ ticket CSKH ShopNow. Không suy đoán.", "<ticket>" + ticket + "</ticket>");

    Optional<ShopNowData.Order> order = ShopNowData.order(facts.orderId());       // cổng: bằng code
    if (order.isEmpty()) {
        return "Chào bạn, bạn cho ShopNow xin mã đơn hàng (dạng A1234) để kiểm tra giúp bạn nhé.";
    }
    return Llm.ask(Llm.MODEL, Effort.LOW,
            "Soạn email trả lời khách của ShopNow, 60–120 từ, ấm áp, không hứa số tiền hay thời hạn hoàn tiền.",
            "<facts>" + facts + "</facts>\n<order>" + order.get() + "</order>");    // chỉ dữ kiện đã kiểm chứng
}
```

Điểm quyết định: bước soạn **không thấy ticket gốc**, chỉ thấy dữ kiện đã trích và dữ liệu đơn từ hệ thống. Điều này giảm cơ hội model bị nội dung ticket dẫn dắt và giảm bịa thông tin đơn. Cổng rẽ sang câu hỏi lại khách khi không có mã đơn hợp lệ, không tốn lần gọi thứ hai. Kiểm chứng: chạy với ticket không có mã đơn, xác nhận chỉ có một lần gọi model.

### 4.2 Routing theo độ khó

Router dùng model nhỏ, trả enum; `switch` của Java bảo đảm mọi nhánh được xử lý:

```java
public enum Route { FAQ, ORDER_ISSUE, COMPLAINT }
public record RouteDecision(Route route, @JsonPropertyDescription("Lý do, tối đa 10 từ") String reason) {}

static String route(String ticket) {
    RouteDecision d = Llm.structured(RouteDecision.class, Llm.FAST_MODEL, """
            Định tuyến ticket ShopNow: FAQ (câu hỏi chung, không cần tra đơn), ORDER_ISSUE (vấn đề một đơn cụ thể),
            COMPLAINT (khiếu nại gay gắt, đe doạ, đòi bồi thường).""", "<ticket>" + ticket + "</ticket>");
    return switch (d.route()) {
        case FAQ -> Llm.ask(Llm.FAST_MODEL, Effort.LOW, "Trả lời câu hỏi chung của khách ShopNow, dưới 60 từ.", ticket);
        case ORDER_ISSUE -> supportAgent.run(ticket).answer();                 // agent có tool (bài 2.4)
        case COMPLAINT -> Llm.ask(Llm.MODEL, Effort.MEDIUM,
                "Soạn bản nháp trả lời khiếu nại để TRƯỞNG NHÓM duyệt: ghi nhận, xin lỗi, không cam kết bồi thường.",
                ticket);
    };
}
```

(Lab in ra thông báo thay vì gọi agent ở nhánh `ORDER_ISSUE` để chạy độc lập.) Lợi ích chi phí, với phân bố giả định 50% FAQ, 40% vấn đề đơn, 10% khiếu nại (minh hoạ): nếu không routing, mọi ticket đi agent khoảng $0,12; có routing, FAQ còn khoảng $0,001, nên chi phí trung bình giảm gần một nửa, cộng thêm chi phí router khoảng $0,0005 mỗi ticket.

Đo router: bộ 200 ticket gán nhãn nhánh, tính độ chính xác và ma trận nhầm lẫn. Nhầm COMPLAINT thành FAQ đắt hơn nhầm FAQ thành ORDER_ISSUE; nếu cần, thêm quy tắc "không chắc thì chọn nhánh an toàn hơn" và đo lại.

### 4.3 Sectioning: kiểm tra email song song

Ba tiêu chí độc lập chạy đồng thời trên virtual thread, mỗi tiêu chí một prompt hẹp:

```java
static String parallelReview(String draftEmail) {
    List<String> checks = List.of(
            "Email có cam kết số tiền, thời hạn hoàn tiền hoặc quyền lợi nào không? Trả lời CO hoặc KHONG kèm 1 câu.",
            "Giọng văn có lịch sự, không đổ lỗi cho khách không? Trả lời DAT hoặc KHONG_DAT kèm 1 câu.",
            "Email có lộ số điện thoại, địa chỉ, số thẻ không? Trả lời CO hoặc KHONG kèm 1 câu.");
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<String>> futures = checks.stream()
                .map(check -> pool.submit(() -> Llm.ask(Llm.FAST_MODEL, Effort.LOW, check, draftEmail)))
                .toList();
        return IntStream.range(0, checks.size())
                .mapToObj(i -> "  kiểm tra " + (i + 1) + ": " + get(futures.get(i)))
                .collect(Collectors.joining("\n"));
    }
}
```

Lab cố tình đưa vào email mẫu có cả ba lỗi (hứa hoàn 1.290.000đ trong 24 giờ, đổ lỗi đơn vị vận chuyển, lộ số điện thoại). Đo độ trễ: ba lần gọi song song mất khoảng bằng một lần gọi chậm nhất; chạy tuần tự mất gấp ba. Trong production, trả về record có kiểu (`Check(boolean pass, String reason)`) qua `Llm.structured` thay vì chuỗi để code gộp an toàn; kiểm tra lộ số điện thoại nên bổ sung bằng regex, rẻ và chắc chắn hơn.

### 4.4 Voting cho quyết định nhạy cảm

Ba phiếu độc lập về nghi vấn gian lận; quy tắc gộp nằm trong code:

```java
public record Vote(boolean suspicious, @JsonPropertyDescription("Lý do, tối đa 15 từ") String reason) {}

static String vote(String ticket) {
    String system = "Ticket này có dấu hiệu gian lận hoàn tiền (lạm dụng chính sách, mâu thuẫn dữ kiện) không?";
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<Vote>> futures = IntStream.range(0, 3)
                .mapToObj(i -> pool.submit(() -> Llm.structured(Vote.class, Llm.FAST_MODEL, system, ticket)))
                .toList();
        List<Vote> votes = futures.stream().map(Workflows::get).toList();
        long yes = votes.stream().filter(Vote::suspicious).count();
        return yes >= 2 ? "NGHI VẤN → người kiểm tra" : "bình thường";
    }
}
```

Quyết định ngưỡng: `yes >= 2` (đa số) cân bằng hai loại sai; nếu bỏ sót gian lận đắt hơn nhiều so với kiểm tra nhầm, đổi thành `yes >= 1`. Ba lần gọi cùng prompt cùng model có thể cho kết quả rất giống nhau; voting có giá trị hơn khi các phiếu **khác nhau thật**: ba prompt nhìn từ ba góc (lịch sử khách, mâu thuẫn dữ kiện, mẫu câu gian lận đã biết) hoặc hai model khác nhau. Đo bằng bộ ticket đã biết kết quả: voting có giảm tỉ lệ bỏ sót so với một phiếu không, với chi phí gấp ba có đáng không.

### 4.5 Orchestrator-workers cho báo cáo tuần

Orchestrator (model mạnh) tự chia việc; code kiểm tra kế hoạch; worker (model rẻ) chạy song song; synthesizer gộp:

```java
public record Subtask(String title, @JsonPropertyDescription("Chỉ dẫn đủ để làm độc lập") String instructions) {}
public record Plan(@JsonPropertyDescription("2 đến 4 việc con độc lập") List<Subtask> subtasks) {}

static String orchestrate(String goal, String data) {
    Plan plan = Llm.structured(Plan.class, Llm.MODEL,
            "Bạn điều phối phân tích dữ liệu CSKH. Chia mục tiêu thành 2–4 việc con độc lập, mỗi việc tự làm được.",
            "<goal>" + goal + "</goal>");
    if (plan.subtasks().isEmpty() || plan.subtasks().size() > 4) {
        throw new IllegalStateException("Kế hoạch không hợp lệ: " + plan.subtasks().size() + " việc con");
    }
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<String>> results = plan.subtasks().stream()
                .map(s -> pool.submit(() -> s.title() + ":\n" + Llm.ask(Llm.FAST_MODEL, Effort.LOW,
                        s.instructions() + "\nTrả lời tối đa 80 từ.", "<data>" + data + "</data>")))
                .toList();
        String findings = results.stream().map(Workflows::get).collect(Collectors.joining("\n\n"));
        return Llm.ask(Llm.MODEL, Effort.LOW,
                "Tổng hợp các phát hiện thành báo cáo 5 gạch đầu dòng cho trưởng bộ phận CSKH.", findings);
    }
}
```

Các điểm quyết định:

- **Kế hoạch có kiểu và giới hạn**: mô tả trường nói "2 đến 4 việc", và code kiểm tra lại (schema không bảo đảm số phần tử). Không có giới hạn, orchestrator có thể sinh 15 việc con và đốt tiền.
- **Chỉ dẫn của mỗi việc con phải tự đủ**: worker không thấy mục tiêu gốc hay các việc con khác. Bài 3.2 mở rộng thành "hợp đồng giao việc" cho multi-agent.
- **Phân vai model**: model mạnh cho chia việc và tổng hợp (quyết định chất lượng), model rẻ cho phần việc lặp lại.

Chạy lab với dữ liệu tóm tắt tuần (120 ticket giao trễ, 80% ở kho Bình Dương; 35 ticket hoàn tiền chậm qua thẻ; 20 ticket tai nghe X2 rè): đọc kế hoạch orchestrator tạo ra, kiểm tra các việc con có chồng lấn không.

### 4.6 Evaluator-optimizer cho email khiếu nại

Tiêu chí dùng chung cho cả generator và evaluator; evaluator trả về kết quả có cấu trúc; tối đa 3 vòng:

```java
public record Review(boolean pass,
                     @JsonPropertyDescription("Các lỗi cụ thể cần sửa; rỗng nếu đạt") List<String> issues) {}

static String refine(String ticket) {
    String criteria = """
            Tiêu chí: (1) 60–120 từ; (2) gọi đúng tên khách; (3) không cam kết số tiền hoặc thời hạn hoàn tiền;
            (4) có bước tiếp theo rõ ràng cho khách; (5) không đổ lỗi cho đơn vị vận chuyển hay khách.""";
    String draft = Llm.ask(Llm.MODEL, Effort.LOW, "Soạn email trả lời khách ShopNow.\n" + criteria, ticket);
    for (int round = 1; round <= 3; round++) {
        Review review = Llm.structured(Review.class, Llm.MODEL,
                "Chấm email theo tiêu chí, khắt khe và cụ thể.\n" + criteria, "<email>" + draft + "</email>");
        if (review.pass()) {
            return draft;
        }
        draft = Llm.ask(Llm.MODEL, Effort.LOW, "Sửa email theo nhận xét, giữ nguyên phần đã đạt.\n" + criteria,
                "<email>" + draft + "</email>\n<issues>" + review.issues() + "</issues>");
    }
    return draft + "\n(chưa đạt sau 3 vòng: chuyển người duyệt)";
}
```

Hai cải tiến cho production: kiểm tra tiêu chí (1) bằng đếm từ trong code trước khi gọi evaluator (rẻ, chắc chắn); và ghi lại số vòng của mỗi email. Nếu 90% email đạt ngay vòng đầu, evaluator chủ yếu đóng vai guardrail, có thể chỉ chạy sectioning kiểm tra; nếu nhiều email hết 3 vòng vẫn chưa đạt, tiêu chí mâu thuẫn hoặc generator thiếu thông tin, sửa prompt thay vì tăng số vòng.

### 4.7 Đặt workflow vào Spring Boot

Workflow là code bình thường nên mọi kỷ luật của service áp dụng được. Một service soạn trả lời khiếu nại với timeout và metric cho từng bước:

```java
@Service
public class ComplaintReplyWorkflow {
    private final MeterRegistry metrics;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    public ComplaintReplyWorkflow(MeterRegistry metrics) { this.metrics = metrics; }

    public ReplyDraft run(Ticket ticket) {
        TicketFacts facts = step("extract", Duration.ofSeconds(15), () -> extractor.extract(ticket));
        Order order = orders.find(facts.orderId())
                .orElseThrow(() -> new NeedsCustomerInput("Thiếu mã đơn hợp lệ"));        // cổng
        String email = step("draft", Duration.ofSeconds(60), () -> refiner.refine(facts, order));
        List<Check> checks = step("guardrails", Duration.ofSeconds(20), () -> guards.checkAll(email));
        return new ReplyDraft(email, checks, checks.stream().allMatch(Check::pass));
    }

    private <T> T step(String name, Duration timeout, Callable<T> body) {
        Timer.Sample sample = Timer.start(metrics);
        Future<T> f = pool.submit(body);
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            metrics.counter("workflow.step.timeout", "step", name).increment();
            throw new WorkflowStepFailed(name, e);
        } catch (Exception e) {
            metrics.counter("workflow.step.error", "step", name).increment();
            throw new WorkflowStepFailed(name, e);
        } finally {
            sample.stop(metrics.timer("workflow.step.latency", "step", name));
        }
    }
}
```

Các điểm quyết định:

- **Mỗi bước có tên, timeout, metric riêng**: khi workflow chậm, dashboard chỉ ra bước nào; khi lỗi, biết bước nào.
- **Lỗi có kiểu**: `NeedsCustomerInput` (rẽ sang hỏi khách) khác `WorkflowStepFailed` (chuyển người, có thể thử lại sau). Không có "thất bại chung chung".
- **Log output trung gian** (đã che dữ liệu nhạy cảm): `facts`, kết quả từng kiểm tra. Đây là lợi thế lớn nhất của workflow so với một prompt lớn: biết chính xác bước nào sai.
- Trong sectioning, quyết định rõ chính sách khi **một phần lỗi**: với guardrail, một kiểm tra lỗi kỹ thuật nghĩa là **không đạt** (an toàn), không phải bỏ qua.

### 4.8 Chọn mẫu

```text
 Một lần gọi có prompt tốt đã đạt?            → dừng ở đó
 Việc tách thành bước cố định?                → Chaining (+ cổng bằng code)
 Input có vài loại xử lý khác hẳn nhau?        → Routing (đo độ chính xác router)
 Nhiều phần độc lập, cần nhanh?                → Sectioning
 Quyết định nhạy cảm, một lần gọi chưa đủ tin? → Voting (phiếu nên khác góc nhìn)
 Việc con không biết trước?                    → Orchestrator-workers
 Có tiêu chí rõ và sửa theo góp ý giúp ích?    → Evaluator-optimizer (tối đa r vòng)
 Đường đi phụ thuộc kết quả thật, không liệt kê được? → Agent (bài 2.4)
```

### 4.9 Thực hành

**Lab 07** (gói `com.shopnow.ai.lab07`; chạy với tham số `chain | route | parallel | vote | orchestrate | refine`):

1. Chạy `chain` với ticket có mã đơn và ticket không có mã đơn. Đếm số lần gọi model mỗi trường hợp.
2. Viết 20 ticket gán nhãn nhánh; đo độ chính xác của `route`. Sửa prompt router cho tới khi đạt ít nhất 90%.
3. Chạy `parallel`, đo độ trễ; viết bản tuần tự và so sánh. Đổi output sang record `Check` có kiểu và thêm kiểm tra số điện thoại bằng regex.
4. Chạy `vote` với 5 ticket (2 nghi vấn rõ, 3 bình thường). Thử ba prompt khác góc nhìn thay vì một prompt lặp ba lần.
5. Chạy `orchestrate` ba lần; so sánh các kế hoạch được tạo. Thêm kiểm tra chồng lấn (hai việc con có tiêu đề gần giống nhau).
6. Chạy `refine` với 5 ticket khiếu nại; ghi số vòng cần để đạt. Thêm kiểm tra độ dài bằng code trước khi gọi evaluator.

**Hoàn thành khi:** bạn có bảng (mẫu, số lần gọi, độ trễ, chi phí, chất lượng đo được) cho cả sáu bài, và giải thích được cho một bài toán mới của ShopNow nên dùng mẫu nào, vì sao.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây xuất hiện khi các mẫu được dùng sai chỗ hoặc thiếu kiểm soát.

### 5.1 Một prompt làm quá nhiều việc

**Triệu chứng:** sau mỗi lần thêm quy tắc, một phần khác của output tệ đi; không biết sai ở "bước" nào.

**Nguyên nhân:** trích xuất, đánh giá, soạn thảo, kiểm tra dồn trong một lần gọi.

**Cách phát hiện:** bộ mẫu cho thấy chất lượng các phần dao động ngược chiều nhau giữa các phiên bản prompt.

**Cách sửa:** tách thành chaining với output có kiểu từng bước; đo từng bước riêng.

### 5.2 Lỗi lan qua chuỗi vì thiếu cổng

**Triệu chứng:** email gửi khách nhắc tới đơn không tồn tại, số tiền sai.

**Nguyên nhân:** bước trích xuất sinh mã đơn sai, bước soạn dùng luôn, không có kiểm tra giữa hai bước.

**Cách phát hiện:** đối chiếu dữ kiện trong output cuối với dữ liệu hệ thống.

**Cách sửa:** cổng bằng code sau mỗi bước sinh dữ kiện; bước sau chỉ nhận dữ kiện đã kiểm chứng (mục 4.1).

### 5.3 Router sai, nhánh sai

**Triệu chứng:** khiếu nại gay gắt được trả lời bằng câu FAQ ngắn gọn, khách càng giận.

**Nguyên nhân:** router không phân biệt được "hỏi chính sách" và "khiếu nại có hỏi chính sách"; không có nhánh an toàn khi không chắc.

**Cách phát hiện:** độ chính xác router trên bộ gán nhãn; ma trận nhầm lẫn; phản hồi khách theo nhánh.

**Cách sửa:** thêm ví dụ ca khó vào prompt router; quy tắc ưu tiên nhánh an toàn; theo dõi độ chính xác router như một metric chính.

### 5.4 Song song tạo bão 429

**Triệu chứng:** giờ cao điểm, tỉ lệ 429 tăng vọt, workflow chậm hơn cả khi chạy tuần tự.

**Nguyên nhân:** mỗi workflow fan-out 3–5 lần gọi, hàng chục workflow đồng thời, không có giới hạn chung; retry của SDK càng làm tăng tải.

**Cách phát hiện:** số request đồng thời tới nhà cung cấp so với hạn mức; tỉ lệ 429 theo giờ.

**Cách sửa:** một bulkhead dùng chung cho mọi lời gọi LLM của service; ưu tiên (guardrail và luồng người dùng trước, báo cáo nền sau); chạy việc nền qua hàng đợi.

### 5.5 Evaluator không hội tụ

**Triệu chứng:** 40% email chạy hết 3 vòng vẫn chưa đạt; chi phí soạn email gấp 7 lần.

**Nguyên nhân:** tiêu chí mâu thuẫn (vừa "dưới 80 từ" vừa "giải thích đầy đủ chính sách"), hoặc evaluator đòi điều generator không có thông tin để làm (tên khách không có trong input).

**Cách phát hiện:** phân phối số vòng; đọc danh sách `issues` lặp lại qua các vòng.

**Cách sửa:** sửa tiêu chí và input; giới hạn vòng; tiêu chí kiểm tra được bằng code thì kiểm tra bằng code.

:::pitfall Song song không miễn phí
Sectioning và voting giảm độ trễ nhưng nhân chi phí và nhân áp lực lên hạn mức. Luôn tính chi phí theo số lần gọi, và cho mọi lời gọi song song đi qua cùng một bulkhead.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm tắt đánh đổi của từng mẫu để chọn nhanh.

| Mẫu | Lợi ích chính | Cái giá | Không dùng khi |
|---|---|---|---|
| Chaining | Mỗi bước dễ làm đúng, gỡ lỗi dễ | Độ trễ cộng dồn | Một lần gọi đã đạt |
| Routing | Chất lượng nhánh, giảm chi phí | Router sai thì sai cả | Các loại input không khác nhau nhiều |
| Sectioning | Nhanh, mỗi khía cạnh được chú ý riêng | Chi phí × k | Các phần phụ thuộc nhau |
| Voting | Giảm phương sai cho quyết định nhạy cảm | Chi phí × k | Quyết định không nhạy cảm; các phiếu giống hệt nhau |
| Orchestrator-workers | Xử lý việc con không biết trước | Phức tạp, phụ thuộc chất lượng chia việc | Việc con biết trước (dùng sectioning) |
| Evaluator-optimizer | Chất lượng tăng qua vòng sửa | Chi phí × (1 + 2r), độ trễ | Tiêu chí mơ hồ; bản đầu đã đạt |

| Quyết định | Khi nào |
|---|---|
| **Dùng** workflow | Đường đi biết trước, cần dự đoán được chi phí và hành vi |
| **Cân nhắc** agent | Đường đi phụ thuộc kết quả thật, không liệt kê được |
| **Không dùng** nhiều bước | Một lần gọi có prompt tốt đã đạt chất lượng đo được |

## 7. Vận hành production

Mục này liệt kê những gì cần quan sát cho workflow LLM.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Độ trễ và lỗi theo từng bước | Biết bước nào chậm, hỏng | Bước vượt timeout > 1% |
| Phân phối nhánh của router | Phát hiện dịch chuyển dữ liệu hoặc router hỏng | Một nhánh thay đổi > 20% trong ngày |
| Số vòng evaluator | Chất lượng generator, tiêu chí | Trung bình > 1,5 vòng |
| Số việc con mỗi kế hoạch orchestrator | Kiểm soát chi phí | Chạm trần thường xuyên |
| Chi phí mỗi lần chạy workflow | Ngân sách | Vượt 2 lần trung bình 7 ngày |

Checklist:

- Mỗi bước LLM có input/output có kiểu, timeout, metric, log output trung gian (đã che dữ liệu nhạy cảm).
- Cổng bằng code sau bước sinh dữ kiện; lỗi có kiểu, mỗi loại một đường xử lý.
- Mọi lời gọi song song đi qua bulkhead chung; vòng lặp có số vòng tối đa.
- Bộ mẫu cho từng bước quan trọng (router, trích xuất, evaluator) và cho toàn workflow.

## 8. Góc phỏng vấn

Câu hỏi về workflow kiểm tra bạn có biết chọn giải pháp đơn giản nhất phù hợp không.

:::interview "Kể các mẫu workflow với LLM và khi nào dùng từng mẫu."
**Trả lời tốt:** năm mẫu. Prompt chaining: chuỗi bước cố định, output có kiểu, cổng kiểm tra bằng code giữa các bước; dùng khi việc tách được rõ ràng. Routing: phân loại rồi chuyển nhánh chuyên biệt, vừa tăng chất lượng vừa giảm chi phí; cần đo độ chính xác router. Parallelization: sectioning cho phần độc lập (kể cả guardrail chạy song song), voting cho quyết định nhạy cảm; độ trễ bằng lần gọi chậm nhất nhưng chi phí nhân lên và bị chặn bởi rate limit. Orchestrator-workers: việc con không biết trước, orchestrator chia việc lúc chạy, worker song song, synthesizer gộp; chất lượng phụ thuộc cách giao việc. Evaluator-optimizer: tiêu chí rõ, sửa theo góp ý, luôn giới hạn số vòng. Các mẫu ghép được với nhau, agent có thể là một bước trong workflow. Trong Java dùng virtual thread và bulkhead chung.

**Bị trừ điểm:** chỉ kể tên; không biết đánh đổi chi phí và độ trễ; không có cổng kiểm tra và giới hạn vòng lặp.
:::

:::interview "Khi nào bạn dùng workflow cố định thay vì để agent tự quyết định?"
**Trả lời tốt:** khi đường đi biết trước hoặc liệt kê được: workflow rẻ hơn, nhanh hơn, dự đoán được, kiểm thử từng bước bằng unit test và bộ mẫu, dễ gỡ lỗi nhờ output trung gian, và an toàn hơn vì không có hành động ngoài kế hoạch. Agent chỉ đáng khi số bước và thứ tự phụ thuộc kết quả thật theo cách không liệt kê được, giá trị đủ bù chi phí, và có cách bắt lỗi. Thực tế hay kết hợp: workflow là khung, agent là một bước ở chỗ cần linh hoạt. Tôi quyết định bằng cách đọc trace: nếu agent hầu như luôn đi cùng một chuỗi bước, viết lại thành workflow.

**Bị trừ điểm:** "agent luôn tốt hơn vì linh hoạt hơn"; không nhắc tới chi phí, khả năng kiểm thử.
:::

## Key takeaways

- Workflow là LLM ghép bằng control flow của code; dùng khi đường đi biết trước, rẻ và dễ kiểm soát hơn agent.
- Chaining có cổng bằng code; routing đo độ chính xác router; mỗi bước có input/output có kiểu.
- Song song (sectioning, voting) giảm độ trễ nhưng nhân chi phí; mọi lời gọi qua bulkhead chung.
- Orchestrator-workers cho việc con không biết trước, cần giao việc rõ; evaluator-optimizer cần tiêu chí rõ và trần số vòng.
- Các mẫu ghép được với nhau và với agent; mỗi bước có timeout, metric, log output trung gian.
