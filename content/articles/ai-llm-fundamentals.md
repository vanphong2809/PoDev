---
id: art-ai-llm-fundamentals
slug: ai-llm-fundamentals
title: "LLM nhập môn cho kỹ sư backend: token, context window, chi phí và hallucination"
summary: "LLM là gì và sinh chữ thế nào: token, context window, transformer, thinking, sampling, hallucination; chi phí và độ trễ đến từ đâu; chọn model; bản đồ cả lộ trình AI tới hệ thống multi-agent."
topic: ai
subtopic: "Nền tảng LLM"
level: basic
readTimeMin: 43
tags: [llm, token, context-window, hallucination, transformer, chi-phi]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-01, q-ai-02, q-ai-03]
relatedArticles: [ai-llm-api-java, ai-prompt-engineering]
---

Đội chăm sóc khách hàng của một sàn thương mại điện tử nhận 3.000 ticket mỗi ngày, và 12 nhân viên dành gần nửa ca chỉ để đọc, phân loại, chuyển ticket cho đúng bộ phận. Large Language Model (LLM) làm được việc đó trong vài giây, với chi phí vài chục đô la mỗi tháng, nhưng cũng có thể tự tin bịa ra một chính sách hoàn tiền không tồn tại. Bài này giải thích LLM thật sự làm gì bên trong, vì sao nó mạnh và vì sao nó sai theo những cách rất đặc trưng; đây là nền móng cho cả lộ trình đi tới việc tự xây một đội AI agent chia việc và tự động hoá công việc.

## 1. Tổng quan: LLM là gì và tại sao kỹ sư backend cần hiểu

Mục này trả lời: bài toán nào khiến các đội backend đưa LLM vào hệ thống, LLM là gì nói bằng ngôn ngữ thường, nó làm được gì và không nên dùng vào việc gì.

### 1.1 Vấn đề cần giải quyết

**ShopNow** là sàn thương mại điện tử dùng làm ví dụ xuyên suốt cho cả chủ đề. Bộ phận chăm sóc khách hàng (CSKH) của ShopNow:

- Nhận khoảng **3.000 ticket/ngày** qua email, chat, form; viết bằng tiếng Việt đời thường, sai chính tả, lẫn tiếng Anh, có khi chửi thề.
- Mỗi ticket phải được **đọc, phân loại** (giao hàng, hoàn tiền, sản phẩm lỗi, tài khoản...), **xác định mức ưu tiên**, rồi chuyển tới đúng đội. Một nhân viên mất trung bình 40 giây cho việc này: 3.000 × 40 giây ≈ 33 giờ công mỗi ngày, tức hơn 4 người làm toàn thời gian chỉ để phân loại (số liệu minh hoạ).
- Đội kỹ thuật từng thử phân loại bằng **luật từ khoá** ("hoàn tiền" → HOAN_TIEN). Kết quả tệ: "tôi *không* cần hoàn tiền, chỉ cần giao đúng màu" bị xếp vào HOAN_TIEN; "trả lại tiền cho tôi" thì trượt vì không có chữ "hoàn". Mỗi tuần lại thêm vài chục luật vá.
- Ticket khẩn (khách dọa khiếu nại, sản phẩm bốc khói) nằm lẫn trong hàng đợi chung, có khi 6 giờ sau mới có người đọc.

Không có giải pháp tốt hơn, ShopNow hoặc thuê thêm người cho một việc nhàm chán, hoặc chấp nhận khách chờ lâu và bỏ đi. Vấn đề cốt lõi: **dữ liệu là ngôn ngữ tự nhiên**, và mọi công cụ backend quen thuộc (SQL, regex, luật if-else) đều không hiểu ngôn ngữ.

### 1.2 LLM là gì

**LLM (Large Language Model)** là một chương trình đã "đọc" một lượng văn bản khổng lồ và học được cách **dự đoán phần chữ tiếp theo** của một đoạn văn. Chỉ từ khả năng tưởng chừng đơn giản đó, nó làm được rất nhiều việc liên quan tới ngôn ngữ: hiểu yêu cầu, tóm tắt, phân loại, trích xuất thông tin, viết trả lời, viết code.

Hình dung một người đã đọc gần hết thư viện của thế giới nhưng **không có trí nhớ về bất kỳ cuộc trò chuyện nào** và **không được tra cứu gì thêm**. Đưa cho người đó một tờ giấy ghi sẵn phần đầu, họ viết tiếp phần còn lại sao cho hợp lý nhất. Muốn họ phân loại ticket, bạn viết lên giấy: "Đây là hướng dẫn phân loại... Đây là ticket... Kết quả phân loại là:", và họ viết tiếp chữ "HOAN_TIEN".

Phép so sánh đúng ở chỗ: LLM chỉ biết những gì nằm trên "tờ giấy" (gọi là **context**) cộng với kiến thức đã học; mỗi lần gọi là một tờ giấy mới, không nhớ lần trước. Phép so sánh sai ở chỗ: LLM không "đọc hiểu" như người, nó tính xác suất trên các mảnh chữ, nên có thể viết ra câu trôi chảy mà sai sự thật; và nó không mệt, không đọc chậm, nhưng mỗi chữ đọc vào hay viết ra đều **tốn tiền**.

Trong hệ thống, LLM thường là **một dịch vụ bên ngoài** gọi qua HTTP API, đứng cạnh database và các service khác:

```text
 Khách hàng ──► ticket-service (Spring Boot) ──► PostgreSQL
                     │
                     │ HTTPS: "phân loại ticket này"
                     ▼
              LLM API (Claude, GPT, Gemini...)
              hoặc model mở tự host (Llama, Qwen...)
```

Với service của bạn, LLM giống một API thời tiết hay cổng thanh toán: gửi request, nhận response, có độ trễ, có lỗi, có hạn mức, có hoá đơn. Khác biệt lớn nhất: **response không cố định** và **có thể sai một cách tự tin**.

### 1.3 Dùng để làm gì

- **Phân loại và định tuyến**: ticket, email, review sản phẩm → nhóm, mức ưu tiên, đội xử lý.
- **Trích xuất có cấu trúc**: từ email "đơn #A1029 giao nhầm màu" → `{orderId, issue, wantedAction}` để code xử lý tiếp.
- **Tóm tắt và soạn thảo**: tóm tắt lịch sử 40 tin nhắn cho nhân viên ca sau; soạn email xin lỗi để người duyệt.
- **Trả lời dựa trên tài liệu** (RAG): trợ lý trả lời câu hỏi về chính sách đổi trả bằng đúng văn bản chính sách.
- **Agent**: LLM tự quyết định gọi công cụ nào (tra đơn, tra kho, tạo yêu cầu hoàn tiền) để hoàn thành một việc nhiều bước; nhiều agent phối hợp để tự động hoá cả quy trình.

Ví dụ ngoài đời: trợ lý lập trình (GitHub Copilot, Claude Code), chatbot CSKH của ngân hàng và sàn thương mại điện tử, công cụ tóm tắt cuộc họp, hệ thống "deep research" tự tìm và tổng hợp tài liệu.

### 1.4 Vì sao chọn LLM (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Luật, regex, từ khoá | Nhanh (micro giây), rẻ, đoán trước được | Không hiểu ngữ nghĩa, phủ định, cách nói khác; bảo trì nặng | Định dạng cố định: mã đơn, số điện thoại |
| ML truyền thống (phân loại văn bản tự train) | Rẻ khi chạy, nhanh, chạy nội bộ | Cần hàng nghìn mẫu gán nhãn, train lại khi thêm nhóm | Bài toán ổn định, dữ liệu nhãn nhiều |
| LLM qua API | Hiểu ngôn ngữ tự nhiên ngay, không cần train; đổi yêu cầu bằng sửa prompt | Chậm hơn (trăm ms tới vài giây), tốn tiền theo token, có thể sai tự tin, dữ liệu đi ra ngoài | Ngôn ngữ đa dạng, yêu cầu thay đổi nhanh, ít dữ liệu nhãn |
| LLM mở tự host | Dữ liệu ở trong nhà, chi phí cố định | Phải vận hành GPU, chất lượng thường thấp hơn model lớn nhất | Ràng buộc dữ liệu chặt, lưu lượng rất lớn |

**Khi nào không nên dùng LLM:**

- **Tính toán cần chính xác tuyệt đối**: tổng tiền đơn hàng, thuế, số dư. Để code làm; LLM chỉ quyết định *gọi* hàm tính.
- **Quyết định không đảo ngược được mà không có người duyệt**: hoàn tiền, xoá tài khoản, gửi thông báo pháp lý.
- **Yêu cầu độ trễ cực thấp**: kiểm tra trong đường đi của mỗi request thanh toán (dưới 50 ms).
- **Bài toán luật đơn giản đã giải tốt**: kiểm tra định dạng email không cần LLM.
- **Dữ liệu không được phép rời hệ thống** mà không có thoả thuận phù hợp với nhà cung cấp hoặc model tự host.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không cần; đây là bài mở đầu chủ đề AI.

- **Mục 2**: thuật ngữ và mô hình tư duy.
- **Mục 3**: chữ thành token; sinh văn bản từng token; transformer và attention; model được dạy thế nào; sampling; vì sao model bịa; context window; chi phí và độ trễ; chọn model.
- **Mục 4**: gọi LLM lần đầu từ Java, đếm token, ước tính chi phí cho ShopNow, giảm bịa bằng tài liệu, chọn model; bài thực hành lab 01.
- **Mục 5–7**: sự cố hay gặp, so sánh, phỏng vấn.

Đọc xong, bạn giải thích được LLM sinh chữ thế nào, ước tính được chi phí một tính năng AI, và biết vì sao không được tin mù quáng vào output.

**Bản đồ cả chủ đề AI.** Bài này là nấc đầu của lộ trình 18 bài, kết thúc bằng dự án tự xây hệ thống multi-agent:

```text
Nấc 1 Nền tảng   LLM (bài này) → Gọi API từ Java → Prompt
Nấc 2 Core       Tool use → Embedding → RAG → Agent → Workflow → MCP
Nấc 3 Nâng cao   Context & memory → Multi-agent → Lập kế hoạch
                 → Production → Eval & quan sát → Bảo mật
Nấc 4 Chuyên gia Sự cố → Nền tảng agent → Capstone:
                 ShopNow AI Work Orchestrator (đội agent tự chia việc)
```

Mỗi bài có mục **Thực hành** chạy trên dự án `labs/ai-agents` (Java 21). Làm hết các lab, bạn có một hệ thống agent chạy được, không chỉ kiến thức đọc.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài và cả chủ đề. Không cần nhớ hết ngay; quay lại khi gặp.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **AI / ML / Deep learning** | AI là lĩnh vực rộng; ML là học từ dữ liệu thay vì viết luật; deep learning là ML dùng mạng nơ-ron nhiều tầng | LLM là deep learning |
| **Generative AI** | Model tạo ra nội dung mới (chữ, ảnh, code) | Viết email trả lời khách |
| **Token** | Mảnh chữ nhỏ nhất model xử lý; một từ có thể là 1 hoặc nhiều token | "hoàn tiền" ≈ vài token |
| **Tokenizer** | Bộ cắt văn bản thành token và ngược lại; mỗi họ model có tokenizer riêng | Cùng câu, model khác đếm khác |
| **Context window** | Số token tối đa model đọc được trong một lần gọi (input + output) | 1 triệu token |
| **Prompt** | Toàn bộ những gì gửi cho model: chỉ dẫn, dữ liệu, lịch sử | System prompt + ticket |
| **Inference** | Một lần chạy model để sinh câu trả lời | Một request API |
| **Parameters (weights)** | Các con số model học được khi train; quyết định "kiến thức" của nó | Hàng tỉ tới hàng nghìn tỉ số |
| **Pre-training / post-training** | Giai đoạn học đoán chữ trên dữ liệu khổng lồ / giai đoạn dạy làm theo chỉ dẫn, an toàn, hữu ích | Instruction tuning, RLHF |
| **Thinking (reasoning)** | Model viết ra suy luận nội bộ trước khi trả lời; tốn thêm token output | Adaptive thinking của Claude |
| **Sampling** | Cách chọn token tiếp theo từ phân phối xác suất | Lấy token xác suất cao nhất hoặc bốc ngẫu nhiên có trọng số |
| **Hallucination** | Model tạo ra thông tin sai nhưng trông hợp lý | Bịa "đổi trả 15 ngày" |
| **Knowledge cutoff** | Thời điểm dữ liệu train dừng lại; sau đó model không biết | Không biết chính sách mới tháng trước |
| **Latency: TTFT** | Thời gian tới token đầu tiên; phụ thuộc độ dài input | 600 ms |

**Mô hình tư duy:** coi LLM là một **hàm thuần tuý, đắt tiền và có xác suất**:

```text
 output = LLM( model, prompt[system + lịch sử + dữ liệu], tham số )
          │                 │
          │                 └─ mọi thứ model biết về tình huống hiện tại
          └─ kiến thức "đóng băng" lúc train (tới knowledge cutoff)

 - Thuần tuý: không có trạng thái giữa các lần gọi; muốn "nhớ" thì gửi lại.
 - Đắt: tính tiền theo token vào và token ra.
 - Xác suất: cùng input có thể ra output khác; đúng với xác suất cao,
   không phải luôn luôn.
```

Mọi kỹ thuật ở các bài sau (prompt, RAG, tool, agent) đều là cách **xây prompt tốt hơn** cho hàm này và **kiểm soát rủi ro** của output.

## 3. Cơ chế hoạt động

Mục này đi theo một ticket của ShopNow từ lúc là chữ cho tới khi model trả về kết quả phân loại, rồi giải thích những đặc tính quyết định cách bạn dùng LLM: vì sao không cố định, vì sao bịa, vì sao có giới hạn độ dài, tiền và thời gian đến từ đâu.

### 3.1 Từ chữ tới token

Model không đọc chữ cái hay từ; nó đọc **token**. Tokenizer cắt văn bản theo một bảng từ vựng học từ dữ liệu (thường dùng thuật toán họ **BPE – byte pair encoding**: bắt đầu từ byte, ghép dần các cặp hay đi cùng nhau thành mảnh lớn hơn):

1. Văn bản "Đơn #A1029 giao trễ" được chuyển thành byte UTF-8.
2. Tokenizer tìm cách ghép byte thành các mảnh có trong bảng từ vựng (vài chục nghìn tới vài trăm nghìn mảnh).
3. Mỗi mảnh được thay bằng một **mã số** (token id). Model chỉ nhìn thấy dãy số này.
4. Khi trả lời, quá trình đảo ngược: model sinh ra token id, tokenizer ghép lại thành chữ.

```text
 "Đơn #A1029 giao trễ"
   │ tokenizer (minh hoạ, cách cắt thật tuỳ model)
   ▼
 ["Đ","ơn"," #","A","102","9"," giao"," tr","ễ"]
   ▼
 [ 9182, 3021, 671, 32, 4410, 24, 18832, 1402, 99 ]   ← model thấy cái này
```

Hệ quả thực tế:

- **Tiền tính theo token**, không theo ký tự hay từ. Với tiếng Anh, một token trung bình khoảng 3–4 ký tự. **Tiếng Việt có dấu thường tốn nhiều token hơn** cho cùng một nội dung, vì bảng từ vựng học chủ yếu từ dữ liệu tiếng Anh nên ít mảnh tiếng Việt "nguyên khối" (đo chính xác ở mục 4.3).
- **Mỗi họ model đếm khác nhau**: cùng một câu, tokenizer của Claude, GPT, Llama cho số token khác nhau; thậm chí hai thế hệ cùng hãng cũng khác. Muốn biết chính xác, gọi API đếm token của đúng model đó.
- Model **kém ở việc liên quan tới từng ký tự** (đếm số chữ "a", đảo ngược chuỗi) vì nó không nhìn thấy ký tự riêng lẻ.

### 3.2 Sinh văn bản: dự đoán token tiếp theo, lặp lại

Cốt lõi của LLM là một phép tính: nhận dãy token, trả ra **phân phối xác suất cho token tiếp theo** trên toàn bộ bảng từ vựng. Sinh một câu trả lời dài là lặp lại phép tính đó (gọi là sinh **tự hồi quy – autoregressive**):

1. **Prefill**: model đọc toàn bộ token của prompt một lượt (tính song song trên GPU), tạo ra trạng thái nội bộ.
2. Model tính phân phối xác suất cho token đầu tiên của câu trả lời, ví dụ: "HO" 71%, "GI" 18%, "SAN" 6%...
3. Chọn một token (mục 3.5 nói cách chọn), gửi về cho client nếu đang streaming.
4. **Nối** token vừa chọn vào cuối dãy, tính phân phối cho token tiếp theo (gọi là bước **decode**).
5. Lặp lại tới khi model sinh token đặc biệt "kết thúc lượt" (`end_turn`), hoặc chạm giới hạn `max_tokens` do bạn đặt, hoặc gặp chuỗi dừng.

Sơ đồ dưới đi theo một lần phân loại ticket. Để ý: prefill làm một lần cho cả input, còn decode làm tuần tự từng token.

```flow
title: Model sinh câu trả lời từng token một
actors: TicketService, Tokenizer, Model
TicketService -> Tokenizer: prompt: hướng dẫn phân loại + ticket #A1029 | Toàn bộ chữ gửi đi, gồm cả system prompt.
Tokenizer -> Model: 412 token id | Model chỉ thấy dãy số; 412 token vào là phần bạn trả tiền "input".
Model -> Model: prefill: đọc cả 412 token một lượt | Tính song song; input càng dài, chờ token đầu tiên càng lâu.
Model --> TicketService: "HO" | Token đầu tiên: mốc đo TTFT (time to first token).
Model -> Model: nối "HO" vào dãy, tính token tiếp | Decode: mỗi bước một token, tuần tự, không song song được.
Model --> TicketService: "AN_TIEN"
Model --> TicketService: " | CAO | Đòi hoàn tiền đơn giao trễ" | Mỗi token ra cũng tính tiền, đơn giá cao hơn token vào.
Model --> TicketService: end_turn (dừng) | Dừng vì model sinh token kết thúc; nếu chạm max_tokens thì câu bị cắt.
```

Hệ quả thực tế:

- **Model không lập kế hoạch cả câu trước rồi mới viết** theo nghĩa thông thường; mỗi token là một quyết định dựa trên mọi thứ trước nó. Vì thế yêu cầu model "suy nghĩ trước khi trả lời" (mục 3.4) cải thiện kết quả: suy luận viết ra trở thành context cho phần trả lời.
- **Output dài thì chậm và đắt**: thời gian decode tỉ lệ với số token ra. Yêu cầu "trả lời một dòng" vừa rẻ vừa nhanh hơn "giải thích chi tiết".
- **`max_tokens` là cầu chì**: đặt quá thấp thì câu trả lời bị cắt (`stop_reason = max_tokens`), code đọc kết quả phải kiểm tra điều này.

### 3.3 Transformer và attention ở mức đủ dùng

Hầu hết LLM hiện nay dùng kiến trúc **transformer** (công bố năm 2017 trong bài báo "Attention Is All You Need"). Bạn không cần biết toán, nhưng cần hiểu ý chính vì nó giải thích giới hạn của context:

1. Mỗi token được đổi thành một **vector** (dãy vài nghìn số) biểu diễn ý nghĩa của nó.
2. Qua mỗi tầng, cơ chế **attention** cho mỗi token "nhìn" vào mọi token đứng trước và quyết định nên chú ý tới token nào. Trong câu "Tôi *không* cần hoàn tiền, chỉ cần đổi màu", vector của "hoàn tiền" được điều chỉnh bởi chữ "không" đứng trước; đây là điều luật từ khoá không làm được.
3. Sau hàng chục tới hàng trăm tầng như vậy, vector của token cuối cùng chứa đủ thông tin để dự đoán token tiếp theo.

Hai hệ quả kỹ thuật bạn sẽ gặp lại:

- **Chi phí attention tăng theo độ dài**: mỗi token nhìn mọi token trước nó, nên context càng dài, tính toán và bộ nhớ càng lớn. Đây là lý do có **context window** (giới hạn cứng) và giá theo token.
- **KV cache**: khi decode, kết quả trung gian của các token đã xử lý được giữ lại để không tính lại. Ý tưởng tương tự được nhà cung cấp mở rộng thành **prompt caching** giữa các request: phần đầu prompt giống hệt lần trước thì đọc lại rẻ hơn nhiều (bài 3.1 dùng kỹ thuật này).

```text
 Attention: token "hoàn" nhìn lại các token trước nó
   Tôi   không   cần   hoàn
    │      │       │     ▲
    └──────┴───────┴─────┘  trọng số: "không" rất cao → nghĩa phủ định
```

### 3.4 Model được dạy thế nào: pre-training, post-training, model suy luận

Một LLM dùng được qua API trải qua các giai đoạn:

1. **Pre-training**: model học đoán token tiếp theo trên lượng văn bản cực lớn (web, sách, code). Kết quả là một model "biết nhiều" nhưng chỉ giỏi viết tiếp văn bản; hỏi nó một câu, nó có thể viết tiếp thêm năm câu hỏi khác thay vì trả lời.
2. **Post-training**: dạy model trở thành trợ lý. Gồm **instruction tuning** (học trên các cặp chỉ dẫn – câu trả lời mẫu), và học tăng cường từ đánh giá (**RLHF** – reinforcement learning from human feedback, hoặc từ phản hồi do AI tạo theo bộ nguyên tắc như cách tiếp cận Constitutional AI của Anthropic). Giai đoạn này dạy model làm theo hướng dẫn, từ chối yêu cầu có hại, dùng công cụ, trả lời theo định dạng.
3. **Model suy luận (reasoning/thinking)**: được huấn luyện thêm để viết ra chuỗi suy luận trước câu trả lời cuối, giỏi hơn ở bài toán nhiều bước (toán, code, lập kế hoạch). Với các model Claude thế hệ mới, **thinking** là một phần của câu trả lời: model tự quyết định nghĩ nhiều hay ít (adaptive thinking), bạn điều chỉnh độ sâu qua tham số **effort** (`low`, `medium`, `high`...). Token suy luận **tính tiền như token output** dù bạn không đọc chúng.

Hệ quả thực tế:

- Kiến thức của model **đóng băng ở knowledge cutoff** của dữ liệu pre-training. Chính sách ShopNow sửa tháng trước, giá hôm nay, tồn kho hiện tại: model không thể biết, phải đưa vào prompt hoặc cho model gọi công cụ.
- Việc đơn giản (phân loại) nên chạy **effort thấp**; việc cần suy luận (lập kế hoạch nhiều bước) mới cần effort cao. Đây là núm vặn chi phí quan trọng nhất sau việc chọn model.

### 3.5 Chọn token: xác suất, sampling và vì sao kết quả không cố định

Ở bước 3 của mục 3.2, có nhiều cách chọn token từ phân phối:

| Cách | Làm gì | Hệ quả |
|---|---|---|
| **Greedy** | Luôn lấy token xác suất cao nhất | Ổn định hơn nhưng dễ lặp, văn đơn điệu |
| **Sampling theo xác suất** | Bốc ngẫu nhiên có trọng số | Đa dạng, tự nhiên; cùng input ra output khác |
| **Temperature** | "Làm phẳng" (cao) hoặc "làm nhọn" (thấp) phân phối trước khi bốc | Cao: sáng tạo hơn, dễ lạc đề; thấp: bảo thủ hơn |
| **Top-p / top-k** | Chỉ bốc trong nhóm token xác suất cao nhất | Cắt đuôi các lựa chọn vô lý |

Nhiều tài liệu cũ dạy "đặt `temperature = 0` để kết quả cố định". Hai điều cần biết:

- Ngay cả khi luôn chọn token cao nhất, kết quả **vẫn có thể khác nhau** giữa các lần gọi do tính toán số thực song song trên phần cứng, cách gom request. Đừng thiết kế hệ thống dựa trên giả định output lặp lại y hệt.
- Các nhà cung cấp đang bỏ dần núm vặn này: trên Claude API, các model mới từ chối giá trị sampling khác mặc định, và từ phiên bản API `2026-10-21` mọi request gửi `temperature`, `top_p` hoặc `top_k` đều bị trả lỗi 400. Độ ổn định đạt được bằng **prompt rõ ràng, ví dụ mẫu và structured output** (bài 1.3), không bằng temperature.

Hệ quả thực tế: coi output LLM như **dữ liệu từ nguồn không hoàn toàn tin cậy**: kiểm tra định dạng, kiểm tra giá trị hợp lệ, có phương án khi sai.

### 3.6 Vì sao model "bịa": hallucination và knowledge cutoff

**Hallucination** không phải lỗi hiếm gặp hay bug sẽ sớm được sửa; nó là hệ quả tự nhiên của cơ chế dự đoán token:

1. Model được tối ưu để sinh ra văn bản **trông hợp lý**, không phải văn bản **đúng**. Câu "ShopNow cho đổi trả trong 15 ngày" trông rất hợp lý với một sàn thương mại điện tử.
2. Khi thông tin cần thiết **không có** trong context và cũng không có trong dữ liệu train (chính sách nội bộ, dữ liệu sau knowledge cutoff), model vẫn phải sinh token tiếp theo. Nếu không được dạy hoặc không được cho phép nói "không biết", nó điền vào khoảng trống bằng thứ có xác suất cao.
3. Lỗi trong chuỗi token sớm **lan sang** phần sau: một con số bịa ở câu đầu được dùng làm căn cứ cho lập luận ở câu sau.

Các dạng hay gặp trong backend: bịa chính sách, bịa mã đơn hoặc số liệu, bịa tên API hay tham số cấu hình không tồn tại, trích dẫn tài liệu không có thật, tự tin trả lời câu hỏi về sự kiện sau knowledge cutoff.

Giảm hallucination (mỗi bài sau đi sâu một cách):

- **Đưa sự thật vào context** (grounding): dán chính sách vào prompt, hoặc dùng RAG (bài 2.3) để tự tìm đoạn liên quan.
- **Cho phép và yêu cầu nói không biết** khi tài liệu không đề cập.
- **Cho model công cụ** tra dữ liệu thật thay vì nhớ (bài 2.1).
- **Yêu cầu trích dẫn** nguồn và kiểm tra trích dẫn bằng code.
- **Kiểm chứng ở tầng ứng dụng**: mã đơn phải tồn tại trong database, số tiền hoàn không vượt giá trị đơn.

### 3.7 Context window: bộ nhớ làm việc có giới hạn

**Context window** là tổng số token model xử lý được trong một lần gọi, tính cả input lẫn output. Model Claude hiện tại (Opus 5.5, Sonnet 5.5, Haiku 5.5) có context 1 triệu token và cho phép sinh tối đa 128 nghìn token output mỗi lần (tháng 11/2026). Một triệu token tương đương vài nghìn trang văn bản, nhưng có ba điều cần hiểu:

1. **Không phải "nhớ"**: context chỉ tồn tại trong một lần gọi. API không giữ lại gì giữa các lần gọi; chatbot "nhớ" cuộc trò chuyện vì ứng dụng gửi lại toàn bộ lịch sử mỗi lượt (bài 1.2 cài đặt điều này).
2. **Đầy context là đắt và chậm**: gửi 500 nghìn token mỗi lượt nghĩa là trả tiền 500 nghìn token mỗi lượt, và prefill lâu hơn.
3. **Context càng dài, model càng dễ bỏ sót**: hiện tượng gọi là **context rot**: khả năng tìm và dùng đúng thông tin giảm dần khi context phình ra, nhất là khi thông tin quan trọng lẫn trong nhiều thứ không liên quan. Context lớn là sức chứa tối đa, không phải mức nên dùng.

Hệ quả thực tế: kỹ năng quan trọng khi xây agent không phải là "nhồi mọi thứ vào context" mà là **chọn đúng những token đáng đưa vào** (gọi là context engineering, bài 3.1).

### 3.8 Chi phí và độ trễ đến từ đâu

Hoá đơn LLM có công thức đơn giản:

```text
 chi phí = token_vào × đơn_giá_vào + token_ra × đơn_giá_ra
           (giá niêm yết theo USD cho 1 triệu token, gọi tắt là MTok)
```

| Model (11/2026) | Vào ($/MTok) | Ra ($/MTok) | Ghi chú |
|---|---|---|---|
| Claude Opus 5.5 | 4,00 | 20,00 | Mạnh nhất trong dòng Opus; mặc định cho việc khó |
| Claude Sonnet 5.5 | 2,00 | 10,00 | Cân bằng tốc độ và năng lực |
| Claude Haiku 5.5 | 0,10 | 0,50 | Nhỏ, nhanh, rẻ; giá này cho prompt tới 100K token |

Vài quy luật rút ra từ bảng và từ cơ chế ở mục 3.2:

- **Token ra đắt gấp 5 lần token vào** ở cả ba model. Yêu cầu output ngắn gọn là cách tiết kiệm trực tiếp nhất.
- **Token thinking là token ra**. Effort cao trên việc dễ là đốt tiền vô ích.
- **Chênh lệch giữa model là 40 lần** (Opus 5.5 so với Haiku 5.5). Chọn model theo việc (mục 3.9) quan trọng hơn mọi tối ưu nhỏ khác.
- **Độ trễ = TTFT + thời gian decode**. TTFT tăng theo độ dài input (prefill); decode tăng theo số token ra và tốc độ sinh của model (model nhỏ sinh nhanh hơn). Streaming (bài 1.2) không làm tổng thời gian ngắn lại, nhưng người dùng thấy chữ sớm hơn.

Giá thay đổi theo thời gian và theo nền tảng (Claude API, AWS Bedrock, Google Cloud...), nên luôn kiểm tra bảng giá hiện hành trước khi lập ngân sách.

### 3.9 Họ model và cách chọn

Thị trường có hai nhóm lớn:

- **Model đóng qua API**: Claude (Anthropic), GPT (OpenAI), Gemini (Google). Chất lượng cao nhất, không phải vận hành, trả tiền theo token, dữ liệu đi qua nhà cung cấp (theo điều khoản của họ).
- **Model mở (open-weight)**: Llama (Meta), Qwen (Alibaba), DeepSeek, Mistral, Gemma (Google)... Tải trọng số về tự chạy (vLLM, Ollama) hoặc thuê dịch vụ host. Kiểm soát dữ liệu, chi phí theo GPU thay vì token.

Trong mỗi hãng thường có các **tầng** (tier): model lớn mạnh nhất, model cân bằng, model nhỏ nhanh. Nguyên tắc chọn cho ShopNow:

1. Bắt đầu với **model mạnh** để biết bài toán có giải được không và chất lượng trần là bao nhiêu.
2. Xây **bộ mẫu đánh giá** (bài 1.3, 3.5); thử hạ xuống model rẻ hơn hoặc effort thấp hơn; giữ lại nếu chất lượng trên bộ mẫu không giảm đáng kể.
3. Mỗi việc một lựa chọn: phân loại hàng nghìn ticket → model nhỏ; lập kế hoạch nhiều bước cho agent → model lớn.

Hệ quả thực tế: không có "model tốt nhất" chung chung; có model phù hợp nhất cho **từng việc**, đo bằng chất lượng trên bộ mẫu, chi phí trên mỗi việc hoàn thành và độ trễ.

## 4. Sử dụng trong thực tế

Mục này biến lý thuyết thành số đo: gọi model lần đầu từ Java, đếm token, tính chi phí cho bài toán ShopNow, thấy hallucination tận mắt và sửa nó. Mọi code nằm trong dự án `labs/ai-agents` (gói `com.shopnow.ai.lab01`).

### 4.1 Chuẩn bị: API key và dự án lab

Bạn cần Java 21, Maven, và một API key của nhà cung cấp model (lab dùng Claude API; tạo key trong Claude Console). Ba nguyên tắc với API key ngay từ đầu:

1. **Không bao giờ ghi key vào code hay commit vào Git.** Key lộ trên GitHub công khai thường bị quét và lạm dụng trong vài phút.
2. Đọc key từ **biến môi trường** (`ANTHROPIC_API_KEY`); trên server, lấy từ secret manager (bài bảo mật trong chủ đề AWS/DevOps).
3. Đặt **giới hạn chi tiêu** trong console của nhà cung cấp trước khi chạy bất kỳ vòng lặp nào.

Lệnh chạy một lab (từ thư mục dự án):

```bash
export ANTHROPIC_API_KEY=sk-ant-...        # chỉ trong terminal hiện tại
cd labs/ai-agents
mvn -q compile exec:java -Dexec.mainClass=com.shopnow.ai.lab01.HelloLlm
```

Dự án có hai lớp dùng chung. `Llm` tạo **một** client cho cả ứng dụng (client giữ connection pool, tạo mới mỗi request là lãng phí), đặt retry và timeout; `CostMeter` quy token ra tiền theo bảng giá ở mục 3.8. Model mặc định là `claude-opus-5-5`, đổi bằng biến `SHOPNOW_MODEL`; model rẻ cho việc đơn giản là `claude-haiku-5-5` (`SHOPNOW_FAST_MODEL`).

### 4.2 Lần gọi đầu tiên: phân loại ticket

Đoạn code dưới gửi một ticket kèm hướng dẫn phân loại và in ra kết quả, số token, chi phí, thời gian. Để ý ba điểm: hướng dẫn nằm ở `system` (chỉ dẫn cho model) còn ticket nằm ở user message (dữ liệu); `maxTokens` là cầu chì cho output; `effort` đặt `LOW` vì phân loại là việc đơn giản.

```java
static final String SYSTEM = """
        Bạn là nhân viên phân loại ticket chăm sóc khách hàng của ShopNow.
        Trả lời đúng MỘT dòng theo mẫu: <nhóm> | <ưu tiên> | <tóm tắt tối đa 15 từ>
        Nhóm: GIAO_HANG, HOAN_TIEN, SAN_PHAM, TAI_KHOAN, KHAC.
        Ưu tiên: CAO, TRUNG_BINH, THAP.""";

MessageCreateParams params = MessageCreateParams.builder()
        .model(Llm.MODEL)                       // "claude-opus-5-5"
        .maxTokens(1024L)                       // trần token output, gồm cả thinking
        .system(SYSTEM)
        .outputConfig(OutputConfig.builder()
                .effort(OutputConfig.Effort.LOW).build())   // nghĩ ít: nhanh, rẻ
        .addUserMessage(ticket)
        .build();

long start = System.nanoTime();
Message response = Llm.client().messages().create(params);
long elapsedMs = (System.nanoTime() - start) / 1_000_000;

long in = response.usage().inputTokens();
long out = response.usage().outputTokens();
System.out.println("Trả lời : " + Llm.text(response));
System.out.println("Dừng vì : " + response.stopReason().map(Object::toString).orElse("?"));
System.out.printf("Token   : %d vào, %d ra%n", in, out);
System.out.printf("Chi phí : $%.6f | %d ms%n", CostMeter.cost(Llm.MODEL, in, out), elapsedMs);
```

Kết quả có dạng sau (số liệu minh hoạ; mỗi lần chạy có thể khác):

```text
Trả lời : HOAN_TIEN | CAO | Đơn #A1029 giao trễ, khách đòi huỷ và hoàn tiền
Dừng vì : end_turn
Token   : 214 vào, 61 ra
Chi phí : $0.002076 | 1840 ms
```

Đọc kết quả như một kỹ sư:

- **`end_turn`** nghĩa là model tự kết thúc; nếu thấy `max_tokens`, câu trả lời bị cắt và không được dùng.
- **Token ra lớn hơn số chữ bạn thấy**: phần chênh là token thinking (bị ẩn nhưng vẫn tính tiền). Thử đổi `LOW` thành `HIGH` và so sánh số token ra.
- **Model hiểu được** "mai không có thì huỷ" là ý định hoàn tiền, và "sinh nhật con" là lý do khẩn: đúng thứ mà luật từ khoá ở mục 1.1 không làm được.
- **Nhưng output là chuỗi tự do**: model có thể thêm dấu chấm, viết thường, đổi thứ tự. Code `split("\\|")` trên chuỗi này sẽ vỡ vào một ngày nào đó. Bài 1.3 thay bằng structured output có kiểu.

### 4.3 Đếm token trước khi gửi

API cung cấp endpoint **đếm token** cho đúng model bạn dùng, không tính phí (có giới hạn số request mỗi phút). Dùng nó để ước tính chi phí trước khi chạy hàng loạt, hoặc để chặn input quá dài trước khi gửi.

```java
static long count(String text) {
    return Llm.client().messages().countTokens(
            MessageCountTokensParams.builder()
                    .model(Llm.MODEL)
                    .addUserMessage(text)
                    .build()
    ).inputTokens();
}

String vi = "Đơn hàng của tôi giao trễ năm ngày, tôi muốn huỷ đơn và được hoàn tiền đầy đủ.";
String en = "My order is five days late, I want to cancel it and get a full refund.";
System.out.printf("VI: %d token | EN: %d token%n", count(vi), count(en));
```

Chạy `TokenCounter` và ghi lại tỉ lệ VI/EN. Với hầu hết tokenizer hiện nay, câu tiếng Việt có dấu tốn nhiều token hơn câu tiếng Anh cùng nghĩa; tỉ lệ cụ thể phụ thuộc model, nên **đo trên dữ liệu thật của bạn** thay vì dùng con số chung trên mạng. Lưu ý kết quả có thêm vài token "khung" của request, nên so sánh văn bản dài (vài đoạn) sẽ chính xác hơn so sánh một câu.

Một cách dùng thực tế: trước khi gửi email khách hàng dài bất thường (có người dán cả file log 200 trang vào form), đếm token và cắt hoặc từ chối theo quy tắc rõ ràng, thay vì để request lỗi hoặc tốn vài đô la cho một ticket.

### 4.4 Ước tính chi phí cho ShopNow

Trước khi đề xuất tính năng AI, một kỹ sư Senior phải trả lời được "mỗi tháng tốn bao nhiêu". Giả định (số liệu minh hoạ, đo lại bằng lab):

- 3.000 ticket/ngày, 30 ngày/tháng.
- Mỗi lần phân loại: 600 token vào (system prompt khoảng 350 token + ticket khoảng 250 token), 150 token ra (gồm thinking ở effort thấp).

| | Opus 5.5 | Haiku 5.5 |
|---|---|---|
| Token vào/ngày | 1,8 triệu × $4 = $7,20 | 1,8 triệu × $0,10 = $0,18 |
| Token ra/ngày | 0,45 triệu × $20 = $9,00 | 0,45 triệu × $0,50 = $0,225 |
| **Mỗi ngày** | **$16,20** | **$0,405** |
| **Mỗi tháng** | **khoảng $486** | **khoảng $12** |

So với hơn 4 người làm toàn thời gian chỉ để phân loại (mục 1.1), cả hai phương án đều rẻ. Nhưng chênh lệch 40 lần giữa hai model sẽ trở thành hàng nghìn đô khi ShopNow thêm tóm tắt, soạn trả lời, agent xử lý. Câu hỏi đúng là: **Haiku có phân loại đủ tốt không?** Câu đó chỉ trả lời được bằng bộ mẫu đánh giá (lab 03), không bằng cảm giác.

Hai yếu tố hay bị quên khi ước tính:

1. **System prompt lặp lại ở mọi request**: 350 token × 3.000 lần = hơn 1 triệu token/ngày chỉ cho phần hướng dẫn giống hệt nhau. Prompt caching (bài 3.1) giảm mạnh phần này.
2. **Hội thoại nhiều lượt tăng theo cấp số cộng**: lượt thứ 10 gửi lại cả 9 lượt trước. Một chatbot 20 lượt tốn nhiều hơn 20 lần một lượt đơn (bài 1.2 đo điều này).

### 4.5 Neo câu trả lời vào tài liệu để giảm bịa

Lab `GroundingDemo` hỏi cùng một câu hai lần: "Mua tai nghe ở ShopNow được đổi trả trong bao nhiêu ngày? Có mất phí không?"

Lần 1 không đưa tài liệu. Model không thể biết chính sách nội bộ của ShopNow, nhưng thường vẫn trả lời bằng một con số nghe hợp lý (7, 15 hay 30 ngày) kèm vài điều kiện chung chung. Đó là hallucination đúng như mục 3.6 mô tả: khoảng trống được lấp bằng thứ có xác suất cao. Với model được post-training tốt, câu trả lời có khi kèm lời rào "tuỳ chính sách của shop", nhưng khách hàng đọc lướt vẫn sẽ nhớ con số.

Lần 2 đưa chính sách vào system prompt, bọc trong thẻ để model phân biệt tài liệu với chỉ dẫn, và cho phép một câu trả lời "không biết" cụ thể:

```java
static final String POLICY = """
        <policy name="doi-tra" version="2026-10">
        - Hàng thời trang: đổi trả trong 30 ngày, miễn phí lần đầu.
        - Hàng điện tử (điện thoại, tai nghe, laptop): đổi trả trong 7 ngày nếu lỗi nhà sản xuất;
          phí kiểm định 50.000đ nếu không phát hiện lỗi.
        - Hàng đã kích hoạt bảo hành điện tử: chỉ bảo hành, không đổi trả.
        </policy>""";

String grounded = """
        Bạn là trợ lý CSKH của ShopNow. Chỉ trả lời dựa trên chính sách trong thẻ <policy>.
        Nếu chính sách không nói tới điều khách hỏi, trả lời đúng câu:
        "Mình chưa có thông tin này, mình chuyển bạn tới nhân viên hỗ trợ."
        """ + POLICY;
```

Kết quả lần 2 trả lời đúng "7 ngày nếu lỗi nhà sản xuất, phí kiểm định 50.000đ nếu không lỗi". Hỏi tiếp một câu chính sách không đề cập (ví dụ "đổi trả hàng mua trả góp thế nào?"), model trả về đúng câu chuyển nhân viên thay vì bịa.

Điều rút ra: chất lượng câu trả lời bị chặn trên bởi **chất lượng context**. Model tốt nhất cũng không biết chính sách của bạn nếu bạn không đưa cho nó. Khi tài liệu dài hàng trăm trang, không thể dán hết; bài 2.3 (RAG) tự động tìm đúng đoạn cần dán.

### 4.6 Chọn model cho từng việc ở ShopNow

Áp dụng nguyên tắc ở mục 3.9 cho các việc ShopNow sẽ làm trong lộ trình:

| Việc | Đặc điểm | Gợi ý xuất phát | Đo gì trước khi chốt |
|---|---|---|---|
| Phân loại 3.000 ticket/ngày | Đơn giản, khối lượng lớn | Haiku 5.5, effort thấp | Tỉ lệ đúng trên bộ 100–200 ticket gán nhãn |
| Soạn email trả lời khách | Cần giọng văn, đúng chính sách | Sonnet 5.5 | Người duyệt chấm 50 email mẫu |
| Agent xử lý ticket bằng tool | Nhiều bước, gọi tool | Opus 5.5 hoặc Sonnet 5.5 | Tỉ lệ hoàn thành đúng, số bước, chi phí mỗi ticket |
| Lập kế hoạch cho đội agent | Suy luận dài, sai thì tốn kém | Opus 5.5, effort cao | Chất lượng kế hoạch trên bộ mục tiêu mẫu |

Đây là điểm xuất phát, không phải kết luận. Bài 3.5 xây hệ thống eval để ra quyết định này bằng số.

### 4.7 Thực hành

**Lab 01** (gói `com.shopnow.ai.lab01`):

1. Chạy `HelloLlm`. Đổi `Effort.LOW` thành `HIGH`, chạy lại, ghi số token ra và thời gian. Giải thích chênh lệch.
2. Chạy `HelloLlm` 5 lần với cùng ticket. Kết quả có y hệt nhau không? Phần nào ổn định, phần nào thay đổi?
3. Đặt `maxTokens(20L)`, chạy lại. Quan sát `stopReason` và nội dung bị cắt; viết code phát hiện trường hợp này.
4. Chạy `TokenCounter` với một email khách dài (10–20 câu) viết bằng tiếng Việt và bản dịch tiếng Anh. Ghi tỉ lệ token.
5. Chạy `GroundingDemo`. Thêm vào chính sách một dòng mới (ví dụ hàng giảm giá trên 50% không được đổi trả), hỏi câu liên quan và câu không liên quan.
6. Lập bảng chi phí tháng cho ShopNow như mục 4.4, nhưng dùng số token **đo được** từ bước 1 thay vì giả định.

**Hoàn thành khi:** bạn giải thích được bằng số liệu của chính mình: một ticket tốn bao nhiêu token, bao nhiêu tiền, bao lâu; vì sao output thay đổi giữa các lần chạy; và chặn được trường hợp bị cắt do `max_tokens`.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây xảy ra với hầu hết đội lần đầu đưa LLM vào production. Mỗi sự cố có đủ triệu chứng, nguyên nhân, cách phát hiện và cách sửa.

### 5.1 Tin output của model như sự thật

**Triệu chứng:** trợ lý CSKH trả lời khách "đơn của bạn được hoàn tiền 100% trong 24 giờ"; khách chụp màn hình đòi quyền lợi; chính sách thật là hoàn trong 5–7 ngày làm việc.

**Nguyên nhân:** prompt không có chính sách hoàn tiền, model lấp khoảng trống bằng câu trông hợp lý (mục 3.6); không có bước kiểm tra nào trước khi gửi cho khách.

**Cách phát hiện:** lấy mẫu ngẫu nhiên câu trả lời hằng ngày cho người kiểm tra; tìm các cam kết cụ thể (số ngày, số tiền, phần trăm) không xuất hiện trong tài liệu nguồn.

**Cách sửa:** đưa chính sách vào context (mục 4.5, bài RAG); yêu cầu model chỉ trả lời từ tài liệu và nói không biết khi thiếu; câu trả lời có cam kết về tiền phải qua người duyệt.

:::pitfall Output LLM là dữ liệu chưa kiểm chứng
Mọi thứ model sinh ra đi vào hệ thống phải được đối xử như input từ người dùng: kiểm tra định dạng, kiểm tra giá trị hợp lệ, đối chiếu với nguồn sự thật. Không để output đi thẳng tới khách hàng, database hay lệnh thực thi khi chưa có lớp kiểm tra.
:::

### 5.2 Câu trả lời bị cắt cụt mà code vẫn dùng

**Triệu chứng:** thỉnh thoảng email gửi khách dừng giữa câu; JSON parse lỗi ngẫu nhiên khoảng 1% request.

**Nguyên nhân:** `max_tokens` đặt quá thấp cho một số input dài (thinking chiếm phần lớn ngân sách output); code chỉ đọc text mà không kiểm tra `stop_reason`.

**Cách phát hiện:** log `stop_reason` của mọi request; cảnh báo khi tỉ lệ `max_tokens` vượt 0,1%.

**Cách sửa:** luôn kiểm tra `stop_reason` trước khi dùng nội dung; đặt `max_tokens` rộng rãi (không tốn tiền nếu model không dùng tới); giảm độ dài output bằng prompt, không bằng `max_tokens` nhỏ.

### 5.3 Hoá đơn tăng gấp mười sau một tuần

**Triệu chứng:** chi phí ngày thứ 7 cao gấp 10 lần ngày đầu dù số người dùng không đổi.

**Nguyên nhân:** chatbot gửi lại toàn bộ lịch sử mỗi lượt và không giới hạn số lượt; một số phiên kéo dài hàng trăm lượt, mỗi lượt gửi hàng trăm nghìn token. Hoặc đổi sang model đắt hơn, hoặc tăng effort mà không ước tính lại.

**Cách phát hiện:** ghi `input_tokens`, `output_tokens`, model, tính năng cho mọi request; dashboard chi phí theo tính năng và theo phiên; cảnh báo khi một phiên vượt ngưỡng.

**Cách sửa:** giới hạn độ dài phiên, tóm tắt lịch sử cũ (bài 3.1), prompt caching cho phần cố định, đặt giới hạn chi tiêu ở console nhà cung cấp và ngân sách theo tính năng trong code.

### 5.4 Dùng LLM để tính tiền

**Triệu chứng:** email tổng kết đơn ghi "tổng cộng 1.247.000đ" trong khi tổng đúng là 1.274.000đ.

**Nguyên nhân:** cộng số là việc đòi chính xác tuyệt đối, trong khi model sinh số theo từng token có xác suất; số dài và nhiều phép tính tăng khả năng sai.

**Cách phát hiện:** đối chiếu mọi con số trong output với giá trị tính bằng code; test với đơn nhiều dòng hàng.

**Cách sửa:** code tính toán, LLM chỉ trình bày kết quả đã tính, hoặc cho model gọi tool `calculate_order_total` (bài 2.1). Nguyên tắc chung: **logic xác định giao cho code, phần ngôn ngữ giao cho LLM**.

### 5.5 Gửi dữ liệu cá nhân ra ngoài không kiểm soát

**Triệu chứng:** đội bảo mật phát hiện số điện thoại, địa chỉ, số thẻ (khách tự dán vào ticket) nằm trong log request gửi nhà cung cấp LLM và trong log ứng dụng.

**Nguyên nhân:** gửi nguyên văn ticket; log toàn bộ prompt để debug; chưa xem điều khoản lưu trữ dữ liệu của nhà cung cấp.

**Cách phát hiện:** quét log bằng mẫu nhận diện dữ liệu cá nhân (số điện thoại, email, số thẻ); rà soát luồng dữ liệu khi review thiết kế.

**Cách sửa:** che hoặc thay thế dữ liệu cá nhân trước khi gửi khi nghiệp vụ không cần nó; không log prompt nguyên văn ở production hoặc log đã che; chọn nhà cung cấp và cấu hình lưu trữ dữ liệu phù hợp quy định (luật bảo vệ dữ liệu cá nhân của Việt Nam, chính sách công ty).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này gom các lựa chọn lớn khi đưa LLM vào hệ thống và một cây quyết định để dùng ngay.

**API của nhà cung cấp hay model mở tự host:**

| Tiêu chí | API (Claude, GPT, Gemini) | Model mở tự host (Llama, Qwen...) |
|---|---|---|
| Chất lượng | Cao nhất hiện tại | Thường thấp hơn model lớn nhất, khoảng cách thay đổi theo thời gian |
| Vận hành | Không phải lo GPU | Phải vận hành GPU, scale, cập nhật model |
| Chi phí | Theo token, không có chi phí cố định | Chi phí GPU cố định; rẻ khi lưu lượng rất lớn và đều |
| Dữ liệu | Đi qua nhà cung cấp theo điều khoản | Ở trong hạ tầng của bạn |
| Bắt đầu | Vài phút | Vài ngày tới vài tuần |

**Model lớn hay model nhỏ:** model lớn đúng hơn trên việc khó nhưng chậm và đắt; model nhỏ đủ tốt cho việc đơn giản và khối lượng lớn. Quyết định bằng bộ mẫu đánh giá, không bằng bảng xếp hạng chung trên mạng.

**Cây quyết định nhanh:**

```text
Bài toán có quy tắc rõ, định dạng cố định?
 ├─ Có → code/regex. Không dùng LLM.
 └─ Không, liên quan ngôn ngữ tự nhiên
     ├─ Cần chính xác tuyệt đối (tiền, số liệu)? → code tính, LLM trình bày
     ├─ Hành động không đảo ngược được? → LLM đề xuất, người duyệt
     ├─ Độ trễ < 100 ms trong luồng chính? → cân nhắc ML truyền thống/cache
     └─ Còn lại → LLM: bắt đầu model mạnh, đo, hạ dần
```

| Quyết định | Khi nào |
|---|---|
| **Dùng** | Phân loại, trích xuất, tóm tắt, soạn thảo trên ngôn ngữ tự nhiên; có lớp kiểm tra output |
| **Cân nhắc** | Trả lời trực tiếp khách hàng (cần grounding, giám sát); quyết định có hệ quả tài chính (cần người duyệt) |
| **Không dùng** | Tính toán chính xác, kiểm tra định dạng đơn giản, đường đi cần độ trễ cực thấp, dữ liệu bị cấm rời hệ thống mà không có model nội bộ |

## 7. Góc phỏng vấn

Câu hỏi nền tảng về LLM xuất hiện ở hầu hết vòng phỏng vấn backend có dính tới AI. Người phỏng vấn muốn thấy bạn hiểu cơ chế đủ để giải thích được hành vi (vì sao bịa, vì sao đắt), không cần toán.

:::interview "LLM hoạt động thế nào? Giải thích cho một kỹ sư backend."
**Trả lời tốt (có cấu trúc):**

1. **Bản chất:** LLM là model dự đoán token tiếp theo. Văn bản được tokenizer cắt thành token; model tính xác suất cho token kế tiếp, chọn một token, nối vào, lặp lại tới khi gặp token kết thúc hoặc chạm `max_tokens`.
2. **Kiến trúc:** transformer với attention cho mỗi token nhìn mọi token trước đó, nên hiểu được ngữ cảnh như phủ định; chi phí tăng theo độ dài nên có context window.
3. **Huấn luyện:** pre-training trên dữ liệu lớn để học ngôn ngữ và kiến thức; post-training (instruction tuning, RLHF) để làm theo chỉ dẫn; model mới có thinking để suy luận nhiều bước.
4. **Hệ quả thực tế:** API không trạng thái; tính tiền theo token vào/ra (ra đắt hơn); output có xác suất nên không cố định; có thể hallucinate khi thiếu thông tin; kiến thức dừng ở knowledge cutoff.
5. **Cách dùng an toàn:** đưa dữ liệu thật vào context hoặc qua tool, structured output, kiểm tra output, người duyệt hành động rủi ro.

**Bị trừ điểm:** "LLM hiểu và suy nghĩ như con người" (không giải thích được cơ chế); "đặt temperature = 0 là kết quả luôn giống nhau" (sai, và nhiều API mới đã bỏ tham số này); không nhắc tới chi phí token và hallucination khi nói về dùng trong production.
:::

:::interview "Vì sao LLM bịa ra thông tin? Bạn giảm điều đó thế nào trong hệ thống của mình?"
**Trả lời tốt:** model được tối ưu để sinh văn bản trông hợp lý theo xác suất, không có cơ chế kiểm chứng sự thật. Khi thông tin cần thiết không có trong context và dữ liệu train (chính sách nội bộ, dữ liệu mới), nó vẫn sinh token có xác suất cao, tức là đoán. Giảm bằng nhiều lớp: (1) đưa nguồn sự thật vào context, bằng RAG hoặc tool tra dữ liệu; (2) chỉ dẫn chỉ trả lời từ tài liệu và cho phép nói không biết; (3) yêu cầu trích dẫn và kiểm tra trích dẫn; (4) kiểm chứng ở tầng ứng dụng: ID phải tồn tại, số tiền trong giới hạn; (5) người duyệt cho hành động có hậu quả; (6) đo tỉ lệ bịa bằng bộ đánh giá.

**Bị trừ điểm:** "dùng model mới nhất là hết bịa"; chỉ nêu một biện pháp; không phân biệt lỗi do thiếu context với lỗi do model.
:::

Câu hỏi nối tiếp hay gặp: "Một triệu token context thì có cần RAG nữa không?" Trả lời: vẫn cần khi tài liệu lớn hơn context, khi chi phí và độ trễ của việc gửi cả kho tài liệu mỗi request là không chấp nhận được, và vì context càng dài model càng dễ bỏ sót (context rot); với kho nhỏ (dưới khoảng 200 nghìn token) và ít truy vấn, đưa thẳng vào prompt kèm prompt caching có thể đơn giản hơn.

## Key takeaways

- LLM dự đoán token tiếp theo lặp đi lặp lại; mọi khả năng và mọi điểm yếu (bịa, không cố định) đều xuất phát từ cơ chế này.
- Tiền và thời gian tính theo token: token ra đắt gấp 5 lần token vào, thinking là token ra, model lớn và nhỏ chênh tới 40 lần.
- API không có trạng thái; context window là bộ nhớ làm việc của một lần gọi, càng dài càng đắt và dễ bỏ sót.
- Hallucination giảm bằng nhiều lớp: đưa sự thật vào context, cho phép nói không biết, tool, kiểm chứng bằng code, người duyệt.
- Chọn model theo từng việc bằng bộ mẫu đánh giá; logic cần chính xác giao cho code, phần ngôn ngữ giao cho LLM.
