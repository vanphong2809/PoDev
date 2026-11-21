---
id: art-ai-llm-api-java
slug: ai-llm-api-java
title: "Gọi LLM API từ Java và Spring Boot: hội thoại, streaming, lỗi, retry và chi phí"
summary: "Messages API từ góc nhìn backend: request và response, API không trạng thái, stop_reason, streaming SSE, phân loại lỗi, retry và timeout, giới hạn đồng thời, đo token; tích hợp đúng cách vào Spring Boot."
topic: ai
subtopic: "Nền tảng LLM"
level: basic
readTimeMin: 39
tags: [llm-api, anthropic-sdk, streaming, retry, spring-boot, rate-limit]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-04, q-ai-05, q-ai-06]
relatedArticles: [ai-llm-fundamentals, ai-prompt-engineering, ai-context-engineering-memory]
---

Gọi LLM trông giống gọi mọi REST API khác: gửi JSON, nhận JSON. Nhưng một request có thể mất 2 tới 30 giây, response có thể bị cắt giữa chừng mà HTTP vẫn trả 200, API không nhớ gì về lần gọi trước, và một vòng retry đặt sai có thể nhân hoá đơn lên nhiều lần trong ngày cao điểm. Bài này đi qua Messages API từ góc nhìn kỹ sư backend và cách đưa nó vào một service Spring Boot sao cho chịu được tải, lỗi và kiểm soát được chi phí.

## 1. Tổng quan: gọi LLM API là gì và vì sao phải làm đúng

Mục này trả lời: điều gì xảy ra khi tích hợp LLM theo kiểu "gọi API như mọi API", Messages API gồm những gì, và nên dùng SDK, framework hay HTTP tự viết.

### 1.1 Vấn đề cần giải quyết

Sau bài 1.1, đội **ShopNow** đưa tính năng phân loại ticket và gợi ý trả lời vào `ticket-service` (Spring Boot 3, Java 21). Bản đầu tiên viết nhanh trong một buổi chiều:

- Mỗi request tạo một HTTP client mới, tự ghép chuỗi JSON, không đặt timeout.
- Chatbot hỗ trợ khách "quên" ngay câu trước: khách nói "đơn #A1029", câu sau hỏi "bao giờ tới?" thì bot hỏi lại "đơn nào ạ?".
- Ngày 11/11, lưu lượng gấp 5 lần. Nhà cung cấp trả lỗi 429 (vượt hạn mức); code bọc thêm một lớp retry 3 lần, gateway phía trước cũng retry 3 lần. Mỗi thao tác của nhân viên thành hàng chục request, càng làm vượt hạn mức nặng hơn.
- Thread Tomcat bị giữ chờ LLM tới hàng phút; các API khác của `ticket-service` (không liên quan AI) cũng chậm theo vì hết thread.
- Thỉnh thoảng email gợi ý dừng giữa câu, nhân viên bấm gửi luôn.
- Cuối tháng, hoá đơn LLM gấp ba dự kiến; không ai biết tính năng nào tốn bao nhiêu.

Không lỗi nào ở trên là do model. Tất cả là lỗi **tích hợp**: chưa hiểu API không trạng thái, chưa đọc `stop_reason`, retry và timeout sai, không giới hạn đồng thời, không đo token.

### 1.2 Messages API là gì

**Messages API** là giao diện HTTP chính để gọi model Claude (OpenAI, Gemini có API tương tự về ý tưởng): một endpoint `POST /v1/messages`, nhận vào **model**, **system prompt**, **danh sách tin nhắn** theo lượt (người dùng, trợ lý), **giới hạn token output** và tuỳ chọn khác; trả về **các khối nội dung**, **lý do dừng** và **số token đã dùng**.

Hình dung bạn gửi thư cho một chuyên gia tư vấn rất giỏi nhưng **không lưu hồ sơ khách hàng**. Mỗi lá thư phải kèm bản sao toàn bộ thư từ trước đó, nếu không chuyên gia không biết bạn là ai. Chuyên gia trả lời và ghi chú cuối thư "tôi dừng vì đã trả lời xong" hoặc "tôi dừng vì hết giấy", kèm hoá đơn tính theo số chữ đọc và viết. Phép so sánh đúng ở chỗ API không trạng thái và tính tiền theo token; nó không phản ánh việc response có thể được gửi về dần từng mảnh (streaming).

Vị trí trong hệ thống: đừng để mọi nơi trong code gọi thẳng SDK. Gom vào một lớp mỏng do bạn sở hữu:

```text
 Controller / Kafka listener
        │
        ▼
 TicketClassifier, ReplyDrafter     ← nghiệp vụ, không biết HTTP
        │
        ▼
 LlmGateway (của bạn)               ← client dùng chung, timeout, giới hạn
        │                             đồng thời, đo token, log, fallback
        ▼
 Anthropic Java SDK ──HTTPS──► api.anthropic.com/v1/messages
```

### 1.3 Dùng để làm gì

Có bốn kiểu gọi, mỗi kiểu hợp một bài toán của ShopNow:

- **Đồng bộ**: phân loại ticket ngay khi khách gửi (cần kết quả trong vài giây để định tuyến).
- **Streaming**: gợi ý trả lời hiển thị dần trên màn hình nhân viên; chatbot cho khách.
- **Bất đồng bộ qua hàng đợi**: tóm tắt lịch sử ticket khi đóng ticket; không ai chờ kết quả ngay.
- **Batch**: phân tích lại 90.000 ticket của tháng trước để báo cáo; xử lý trong vài giờ, giá rẻ hơn một nửa.

### 1.4 Vì sao chọn SDK chính thức (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| HTTP tự viết (RestClient, WebClient) | Không thêm thư viện | Tự lo JSON, streaming SSE, retry, kiểu dữ liệu; dễ lệch khi API đổi | Ngôn ngữ không có SDK; cần kiểm soát từng byte |
| **SDK chính thức** (`anthropic-java`) | Kiểu dữ liệu đầy đủ, retry và timeout sẵn, streaming, structured output, tool use | Gắn với một nhà cung cấp | Dùng một nhà cung cấp chính; muốn hiểu cơ chế thật |
| Spring AI | Tích hợp Spring Boot sâu, đổi nhà cung cấp bằng cấu hình, có sẵn RAG, MCP | Thêm lớp trừu tượng; tính năng mới của nhà cung cấp có thể tới chậm | Dự án Spring, cần đổi nhà cung cấp |
| LangChain4j | Nhiều tích hợp, AI Service khai báo bằng interface, module agent | Thêm lớp trừu tượng, nhiều khái niệm riêng | Cần nhiều tích hợp sẵn ngoài Spring |

Lộ trình này dùng **SDK chính thức** cho các bài nền tảng để bạn thấy đúng request, response, vòng lặp tool ở mức thật; framework được so sánh ở mục 4.8 và các bài sau. Khuyến nghị chung của cộng đồng xây agent cũng vậy: hiểu API trực tiếp trước, rồi mới chọn framework nếu nó giảm được code thật.

**Khi nào không gọi đồng bộ trong request của người dùng:**

- Việc mất hơn vài giây mà người dùng không cần chờ: đẩy vào hàng đợi.
- Xử lý hàng loạt không gấp: dùng batch.
- Đường đi cần độ trễ thấp và độ sẵn sàng cao (thanh toán, đặt hàng): không đặt LLM trên đường đi chính; nếu cần, có phương án dự phòng khi LLM lỗi.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [LLM nhập môn](ai-llm-fundamentals) (token, context window, chi phí).

- **Mục 2**: thuật ngữ của API.
- **Mục 3**: cấu trúc request và response; API không trạng thái và lịch sử hội thoại; khối nội dung và `stop_reason`; streaming SSE; lỗi, retry, timeout; hạn mức và đồng thời; batch.
- **Mục 4**: client dùng chung trong Spring Boot, service phân loại, hội thoại nhiều lượt, streaming tới trình duyệt, xử lý lỗi, giới hạn đồng thời, đo token bằng Micrometer, so với Spring AI; lab 02.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn viết được một lớp gọi LLM trong Spring Boot chịu được lỗi và tải cao điểm, và giải thích được vì sao chatbot "nhớ" được hội thoại.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Role** | Vai của tin nhắn: `user` (người dùng/ứng dụng), `assistant` (model); `system` là chỉ dẫn chung tách riêng | System: "Bạn phân loại ticket..." |
| **Content block** | Một khối trong tin nhắn: `text`, `thinking`, `tool_use`, `tool_result`, ảnh, tài liệu | Response có 1 khối thinking + 1 khối text |
| **`max_tokens`** | Trần số token output của một lần gọi (gồm cả thinking) | 1024 |
| **`stop_reason`** | Lý do model dừng | `end_turn`, `max_tokens`, `tool_use`, `refusal` |
| **Usage** | Số token vào, ra (và token đọc/ghi cache) của request | 214 vào, 61 ra |
| **Streaming (SSE)** | Response gửi về dần qua Server-Sent Events | Chữ hiện dần trên UI |
| **TTFT** | Thời gian tới token đầu tiên | 700 ms |
| **Rate limit** | Hạn mức theo số request và số token mỗi phút | Vượt thì nhận 429 |
| **Overloaded (529)** | Nhà cung cấp tạm quá tải | Thử lại sau |
| **Exponential backoff + jitter** | Chờ tăng dần (1s, 2s, 4s...) cộng ngẫu nhiên giữa các lần thử lại | Tránh mọi client cùng retry một lúc |
| **Message Batches** | API gửi lô request, xử lý bất đồng bộ, giá giảm một nửa | Phân tích 90.000 ticket qua đêm |

**Mô hình tư duy:** mỗi lần gọi là một **giao dịch độc lập, đắt và chậm** với một dịch vụ bên ngoài có hạn mức. Mọi nguyên tắc tích hợp dịch vụ ngoài bạn đã biết (timeout, retry có giới hạn, bulkhead, circuit breaker, idempotency, đo lường) đều áp dụng, cộng thêm ba điều riêng của LLM: **phải tự quản lý lịch sử**, **phải đọc `stop_reason`**, **phải đếm token**.

```text
   Request                                Response
 ┌──────────────────────────┐         ┌──────────────────────────┐
 │ model, max_tokens        │         │ content: [thinking, text]│
 │ system: "chỉ dẫn"        │  ───►   │ stop_reason: end_turn    │
 │ messages: [user, asst,   │         │ usage: in 214, out 61    │
 │            user, ...]    │         └──────────────────────────┘
 │ (tools, output_config)   │         Không có gì được lưu lại ở server
 └──────────────────────────┘         cho lần gọi sau.
```

## 3. Cơ chế hoạt động

Mục này mở từng phần của một lần gọi: request và response trông thế nào, lịch sử hội thoại được duy trì ra sao, streaming gửi gì qua dây, lỗi nào nên thử lại, và hạn mức ảnh hưởng tới thiết kế thế nào.

### 3.1 Cấu trúc một request và response

Dạng JSON thô giúp hiểu SDK đang làm gì. Một request phân loại ticket (rút gọn):

```json
{
  "model": "claude-opus-5-5",
  "max_tokens": 1024,
  "system": "Bạn là nhân viên phân loại ticket CSKH của ShopNow...",
  "output_config": { "effort": "low" },
  "messages": [
    { "role": "user", "content": "Đơn #A1029 hẹn thứ Tư mà thứ Bảy chưa tới..." }
  ]
}
```

Response tương ứng (rút gọn):

```json
{
  "id": "msg_01...",
  "role": "assistant",
  "content": [
    { "type": "thinking", "thinking": "", "signature": "..." },
    { "type": "text", "text": "HOAN_TIEN | CAO | Đòi hoàn tiền đơn giao trễ" }
  ],
  "stop_reason": "end_turn",
  "usage": { "input_tokens": 214, "output_tokens": 61 }
}
```

Các bước bên trong một lần gọi đồng bộ:

1. SDK dựng JSON từ builder, thêm header xác thực (`x-api-key`) và phiên bản API (`anthropic-version`).
2. Gửi HTTPS tới endpoint; giữ kết nối mở trong suốt thời gian model sinh (vài giây tới vài phút).
3. Server kiểm tra hạn mức, xếp hàng, chạy model (prefill rồi decode, bài 1.1 mục 3.2).
4. Khi model dừng, server trả về toàn bộ response một lần.
5. SDK parse thành đối tượng `Message`; bạn đọc `content()`, `stopReason()`, `usage()`.

Để ý: **content là danh sách khối**, không phải một chuỗi. Với model có thinking, khối đầu thường là `thinking` (nội dung để trống theo mặc định, vẫn tính token), khối sau là `text`. Khi model muốn gọi công cụ, sẽ có khối `tool_use` (bài 2.1). Code đọc response phải lọc theo loại khối, không lấy "phần tử đầu tiên".

Hệ quả thực tế: không bao giờ viết `response.content().get(0).text()`; luôn lọc khối `text`, kiểm tra `stop_reason`, và log `usage`.

### 3.2 API không trạng thái và lịch sử hội thoại

Server **không lưu** cuộc trò chuyện. Mỗi request phải chứa đủ ngữ cảnh. Chatbot "nhớ" được là do **ứng dụng** giữ danh sách tin nhắn và gửi lại toàn bộ mỗi lượt:

1. Lượt 1: gửi `[user: "Đơn #A1029 của tôi đâu?"]`, nhận câu trả lời A1.
2. Ứng dụng nối A1 vào lịch sử với role `assistant`.
3. Lượt 2: gửi `[user: Q1, assistant: A1, user: "Bao giờ tới?"]`. Model thấy Q1 nên hiểu "bao giờ tới" là hỏi về đơn #A1029.
4. Cứ thế: lượt thứ n gửi lại toàn bộ n−1 lượt trước.

```flow
title: Hội thoại nhiều lượt: ứng dụng giữ lịch sử, không phải API
actors: Khách, ChatService, Lịch sử, LLM API
Khách -> ChatService: "Đơn #A1029 của tôi đâu?"
ChatService -> Lịch sử: thêm user: Q1
ChatService -> LLM API: messages = [Q1] | Lượt 1: khoảng 300 token vào.
LLM API --> ChatService: A1: "Đơn đang ở kho Bình Dương..."
ChatService -> Lịch sử: thêm assistant: A1 | Chỉ nối thêm vào cuối, không sửa lượt cũ.
Khách -> ChatService: "Bao giờ tới?"
ChatService -> LLM API: messages = [Q1, A1, Q2] | Lượt 2 gửi lại cả lượt 1: khoảng 550 token vào.
LLM API --> ChatService: A2: "Dự kiến thứ Hai tới..." | Model hiểu "bao giờ tới" nhờ thấy Q1 trong request.
note: Lượt 20 gửi lại 19 lượt trước; chi phí tăng theo độ dài hội thoại.
```

Ba hệ quả quan trọng:

- **Chi phí tăng dần**: nếu mỗi lượt thêm khoảng 250 token, lượt thứ n gửi khoảng 300 + 250 × (n−1) token vào. Tổng token vào của 20 lượt ≈ 20 × 300 + 250 × (0 + 1 + ... + 19) = 6.000 + 47.500 = 53.500 token, gấp gần 9 lần 20 câu hỏi độc lập (số liệu minh hoạ). Bài 3.1 dùng prompt caching và tóm tắt để giảm.
- **Lịch sử là trạng thái của bạn**: lưu ở đâu (bộ nhớ, Redis, database), sống bao lâu, ai được xem, có chứa dữ liệu cá nhân không: đều là quyết định thiết kế của ứng dụng.
- **Chỉ nối thêm, không sửa**: giữ nguyên system prompt và các lượt cũ, chỉ thêm vào cuối. Hai lý do. (1) Prompt caching chỉ trúng khi phần đầu request giống hệt lần trước byte-by-byte; chèn thời gian hiện tại vào system prompt mỗi lượt làm cache trượt hoàn toàn. (2) Với các model Claude thế hệ mới, khối thinking trong lịch sử gắn với đúng đoạn hội thoại đã sinh ra nó; sửa các lượt trước rồi gửi lại khối thinking cũ có thể bị API từ chối. Muốn thêm chỉ dẫn giữa phiên, nối một tin nhắn mới vào cuối thay vì sửa system prompt.

### 3.3 Khối nội dung và `stop_reason`: code phải làm gì

`stop_reason` cho biết response có dùng được không. HTTP 200 **không** có nghĩa là có câu trả lời hoàn chỉnh.

| `stop_reason` | Nghĩa | Code nên làm |
|---|---|---|
| `end_turn` | Model trả lời xong | Dùng kết quả (vẫn kiểm tra nội dung) |
| `max_tokens` | Hết ngân sách output, bị cắt | Không dùng; tăng `max_tokens` hoặc rút yêu cầu; log cảnh báo |
| `stop_sequence` | Gặp chuỗi dừng bạn đặt | Dùng theo quy ước của bạn |
| `tool_use` | Model muốn gọi công cụ | Thực thi tool, gửi kết quả, gọi tiếp (bài 2.1) |
| `pause_turn` | Server tạm dừng vòng tool phía server (web search...) | Gửi lại để model làm tiếp |
| `refusal` | Model từ chối vì lý do an toàn | Không dùng nội dung; xử lý dự phòng; đọc `stop_details` |

Hệ quả thực tế: mọi chỗ gọi LLM cần một `switch` trên `stop_reason`. Lỗi "email dừng giữa câu" ở mục 1.1 là do bỏ qua `max_tokens`.

### 3.4 Streaming: response gửi về từng mảnh

Với request đồng bộ, người dùng nhìn màn hình trống cho tới khi model viết xong (10 giây cho một email dài). **Streaming** gửi về từng mảnh ngay khi model sinh ra, qua giao thức **Server-Sent Events (SSE)**: một kết nối HTTP mở, server ghi lần lượt các sự kiện dạng `event: ...` / `data: {...}`.

Trình tự sự kiện của Messages API:

1. `message_start`: thông tin message (id, model, usage ban đầu).
2. Với mỗi khối nội dung: `content_block_start` → nhiều `content_block_delta` (mỗi delta là một mảnh chữ, hoặc một mảnh JSON của tool) → `content_block_stop`.
3. `message_delta`: `stop_reason` và usage cuối cùng.
4. `message_stop`: kết thúc.

Xen giữa có thể có sự kiện `ping` (giữ kết nối) và, hiếm khi, sự kiện `error` giữa dòng (ví dụ quá tải) dù HTTP đã trả 200.

```flow
title: Streaming SSE: chữ tới tay người dùng trước khi model viết xong
actors: Trình duyệt, ticket-service, LLM API
Trình duyệt -> ticket-service: GET /tickets/A1029/draft-reply (SSE) | Nhân viên bấm "Gợi ý trả lời".
ticket-service -> LLM API: POST /v1/messages, stream: true
LLM API --> ticket-service: message_start | Sau khoảng TTFT (prefill xong).
LLM API --> ticket-service: content_block_delta: "Chào chị Lan,"
ticket-service --> Trình duyệt: data: "Chào chị Lan," | Chuyển tiếp ngay; người dùng thấy chữ sau chưa tới 1 giây.
LLM API --> ticket-service: content_block_delta (nhiều lần) | Mỗi mảnh vài token.
ticket-service --> Trình duyệt: data: ... (từng mảnh)
LLM API --> ticket-service: message_delta: stop_reason, usage | Chỉ tới cuối mới biết lý do dừng và tổng token.
LLM API --> ticket-service: message_stop
ticket-service --> Trình duyệt: event: done | Lúc này mới kiểm tra stop_reason và ghi usage.
```

Hệ quả thực tế:

- Streaming **không giảm tổng thời gian**, chỉ giảm thời gian người dùng chờ thấy chữ đầu tiên. Với xử lý nền không ai nhìn, streaming không có lợi về trải nghiệm, nhưng vẫn hữu ích cho request rất dài vì tránh timeout của kết nối "im lặng" quá lâu.
- `stop_reason` và usage chỉ có ở cuối dòng. Nếu đã hiển thị chữ cho người dùng rồi mới phát hiện `max_tokens` hay `refusal`, UI cần trạng thái "câu trả lời chưa hoàn chỉnh".
- Người dùng đóng tab giữa chừng: đóng kết nối tới nhà cung cấp để model dừng sinh; token đã sinh tới lúc đó vẫn tính tiền.

### 3.5 Lỗi, retry và timeout

Lỗi khi gọi LLM chia hai nhóm, xử lý khác hẳn nhau:

| Mã | Ý nghĩa | Thử lại? |
|---|---|---|
| 400 | Request sai (tham số, model không hỗ trợ tính năng, lịch sử sai cấu trúc) | **Không**: lỗi code |
| 401 / 403 | Sai key, không có quyền | **Không**: báo người vận hành |
| 404 | Sai tên model hoặc tài nguyên | **Không** |
| 413 | Request quá lớn | **Không**: cắt input |
| 429 | Vượt hạn mức (request hoặc token mỗi phút) | **Có**, chờ theo header `retry-after` nếu có |
| 500 | Lỗi phía nhà cung cấp | **Có**, có giới hạn |
| 529 | Nhà cung cấp quá tải | **Có**, có giới hạn, backoff dài hơn |
| Lỗi mạng, timeout kết nối | Không tới được server | **Có** |

SDK Java đã **tự retry 2 lần** (mặc định) với backoff lũy thừa ngắn cho lỗi kết nối, 408, 409, 429 và 5xx, và tôn trọng chỉ dẫn retry của server. Timeout mặc định là 10 phút (với request không streaming, SDK tự điều chỉnh từ 30 giây tới 10 phút theo `maxTokens`). Bạn cấu hình số lần retry và timeout ở client hoặc cho từng request.

Trình tự khi gặp 429 với retry đúng cách:

```flow
title: Vượt hạn mức: retry có backoff thay vì dồn dập
actors: ticket-service, SDK, LLM API
ticket-service -> SDK: messages().create(params)
SDK -> LLM API: lần 1
LLM API -x SDK: 429 rate_limit_error, retry-after: 2 | Vượt hạn mức token mỗi phút vì lưu lượng 11/11.
SDK -> SDK: chờ khoảng 2 giây | Tôn trọng retry-after, cộng ngẫu nhiên để các instance không retry cùng lúc.
SDK -> LLM API: lần 2
LLM API -x SDK: 429
SDK -> SDK: chờ lâu hơn (backoff lũy thừa)
SDK -> LLM API: lần 3 (lần retry cuối theo cấu hình)
LLM API --> SDK: 200 OK
SDK --> ticket-service: Message | Nếu lần cuối vẫn lỗi: ném RateLimitException, service chuyển sang phương án dự phòng.
```

Ba nguyên tắc:

1. **Retry ở đúng một tầng.** Nếu SDK đã retry 3 lần, đừng bọc thêm Resilience4j retry 3 lần và để API gateway retry thêm 3 lần: 4 × 4 × 4 = 64 lần thử cho một thao tác, đúng lúc nhà cung cấp đang quá tải.
2. **Timeout theo nhu cầu nghiệp vụ**, không theo mặc định. Phân loại ticket mà sau 20 giây chưa có thì ticket nên vào hàng đợi chung; giữ thread 10 phút không giúp ai.
3. **Có phương án dự phòng**: khi hết retry, nghiệp vụ vẫn chạy (ticket vào hàng đợi chưa phân loại, nút "gợi ý" báo tạm không khả dụng), không trả 500 cho khách.

### 3.6 Hạn mức và số request đồng thời

Nhà cung cấp giới hạn theo tổ chức và theo model, thường bằng ba con số: **request mỗi phút**, **token vào mỗi phút**, **token ra mỗi phút**. Vượt bất kỳ con số nào cũng nhận 429. Hạn mức tăng theo hạng tài khoản (mức chi tiêu).

Số request LLM **đang chạy đồng thời** trong service của bạn tính theo định luật Little:

```text
 đồng thời = tốc độ đến × thời gian xử lý
 Ngày thường: 2 ticket/giây × 2 giây  =  4 request đang chạy
 11/11:      10 ticket/giây × 4 giây  = 40 request đang chạy
             (lưu lượng gấp 5, và nhà cung cấp chậm hơn khi tải cao)
```

Hệ quả: với thread platform truyền thống, 40 request chờ LLM giữ 40 thread Tomcat. Hai biện pháp bổ sung cho nhau:

- **Virtual thread** (Java 21, Spring Boot 3.2+ với `spring.threads.virtual.enabled=true`): chờ I/O không giữ thread hệ điều hành, nên chờ LLM lâu không làm cạn thread cho các API khác.
- **Bulkhead** (giới hạn số request LLM đồng thời bằng `Semaphore`): virtual thread làm việc chờ rẻ, nhưng không làm hạn mức của nhà cung cấp tăng lên. Giới hạn 30 request đồng thời giữ service dưới hạn mức và chừa chỗ cho tính năng quan trọng hơn.

### 3.7 Batch cho việc không gấp

**Message Batches API** nhận một lô request (mỗi request có `custom_id` của bạn), xử lý bất đồng bộ và trả kết quả khi xong (trong vòng 24 giờ), với giá bằng một nửa so với gọi thường. Trình tự: tạo batch → hỏi trạng thái định kỳ → khi `ended`, đọc kết quả. Kết quả về **không theo thứ tự** gửi; ghép lại bằng `custom_id`.

Hệ quả thực tế: mọi việc "chạy qua đêm" của ShopNow (phân tích lại ticket tháng trước, gắn nhãn dữ liệu cho bộ đánh giá, tóm tắt hàng loạt) nên đi batch: rẻ một nửa và không chiếm hạn mức của luồng trực tuyến.

### 3.8 Đo lường: token là đơn vị chi phí

Mỗi response có `usage` với `input_tokens`, `output_tokens` và (khi dùng prompt caching) số token ghi và đọc cache. Đây là dữ liệu duy nhất để biết tiền đi đâu. Ba quy tắc:

1. Ghi usage của **mọi** request, gắn nhãn **tính năng** (phân loại, gợi ý trả lời, chatbot), **model**, và nếu được, **khách hàng/tenant**.
2. Quy ra tiền bằng bảng giá (bài 1.1 mục 3.8) trong code hoặc trên dashboard.
3. Đặt ngưỡng: ngân sách theo tính năng mỗi ngày, cảnh báo khi một phiên hay một request vượt bất thường.

Hệ quả thực tế: "cuối tháng hoá đơn gấp ba mà không biết vì sao" (mục 1.1) chỉ xảy ra khi bỏ qua quy tắc 1.

## 4. Sử dụng trong thực tế

Mục này dựng lớp gọi LLM cho `ticket-service` theo từng bước: client dùng chung, service phân loại có timeout và dự phòng, hội thoại nhiều lượt, streaming tới trình duyệt, giới hạn đồng thời, đo token; cuối cùng so sánh với Spring AI. Code đầy đủ nằm ở `labs/ai-agents` (gói `lab02`); các đoạn Spring Boot là cách đặt cùng logic đó vào ứng dụng thật.

### 4.1 Một client cho cả ứng dụng

Client của SDK giữ connection pool và thread pool; tạo mới mỗi request làm rò kết nối và chậm. Trong Spring Boot, khai báo một bean:

```java
@Configuration
public class LlmConfig {

    @Bean
    AnthropicClient anthropicClient() {
        return AnthropicOkHttpClient.builder()
                .fromEnv()                          // đọc ANTHROPIC_API_KEY
                .maxRetries(3)                      // retry ở MỘT tầng duy nhất: tại đây
                .timeout(Duration.ofSeconds(60))    // trần chung; từng nghiệp vụ đặt chặt hơn
                .build();
    }
}
```

Hai quyết định ở đây: `maxRetries(3)` (mặc định 2) vì lỗi 429/529 lúc cao điểm thường qua sau vài giây; và **không** thêm retry ở tầng nào khác. Timeout chung 60 giây là trần an toàn; các nghiệp vụ cần nhanh hơn đặt timeout riêng ở mục 4.2. Trên server, `ANTHROPIC_API_KEY` được nạp từ secret manager vào biến môi trường của container, không nằm trong `application.yml`.

Để kiểm chứng client chỉ tạo một lần, log khi bean khởi tạo và kiểm tra số kết nối mở tới `api.anthropic.com` (`ss -tn | grep 443`) không tăng theo số request.

### 4.2 Service phân loại có timeout và dự phòng

Phân loại chạy khi khách gửi ticket. Yêu cầu nghiệp vụ: có kết quả trong 15 giây, nếu không thì ticket vào hàng đợi "chưa phân loại" và vẫn được tạo bình thường.

```java
@Service
public class TicketClassifier {
    private static final Logger log = LoggerFactory.getLogger(TicketClassifier.class);
    private final AnthropicClient llm;

    public TicketClassifier(AnthropicClient llm) {
        this.llm = llm;
    }

    public Optional<String> classify(String ticketText) {
        MessageCreateParams params = MessageCreateParams.builder()
                .model("claude-haiku-5-5")                       // việc đơn giản, khối lượng lớn
                .maxTokens(1024L)
                .system(ClassifierPrompt.SYSTEM)                 // hằng số: không đổi giữa các request
                .addUserMessage(ticketText)
                .build();
        RequestOptions fast = RequestOptions.builder()
                .timeout(Duration.ofSeconds(15)).build();        // ngân sách thời gian của nghiệp vụ
        try {
            Message response = llm.messages().create(params, fast);
            if (!StopReason.END_TURN.equals(response.stopReason().orElse(null))) {
                log.warn("classify stop_reason={}", response.stopReason());
                return Optional.empty();
            }
            return Optional.of(Llm.text(response));
        } catch (RateLimitException | InternalServerException | AnthropicIoException e) {
            log.warn("LLM không khả dụng, ticket vào hàng đợi chưa phân loại: {}", e.getMessage());
            return Optional.empty();                             // dự phòng: nghiệp vụ vẫn chạy
        }
    }
}
```

Điểm quyết định trong code:

- **Model nhỏ** cho việc phân loại (bài 1.1 mục 4.6); system prompt là **hằng số** để có thể cache về sau.
- **Timeout theo request** (`RequestOptions`), không sửa client chung.
- **Chỉ coi `end_turn` là thành công**; mọi lý do dừng khác đều đi đường dự phòng.
- **Bắt lỗi tạm thời** (429, 5xx, mạng) và trả `Optional.empty()`; **không bắt** `BadRequestException` hay `UnauthorizedException` ở đây: đó là lỗi cấu hình, phải nổ ra để được sửa.

Nơi gọi xử lý `Optional.empty()` bằng cách lưu ticket với trạng thái `UNCLASSIFIED`. Kiểm chứng: viết test dùng WireMock trả 429 liên tục cho endpoint giả lập, xác nhận ticket vẫn được tạo và log cảnh báo xuất hiện; trỏ client tới WireMock bằng `ANTHROPIC_BASE_URL`.

Biến thể: nếu sau này ShopNow muốn phân loại cả khi LLM sập lâu, thêm một bộ phân loại dự phòng đơn giản (luật từ khoá cho vài nhóm rõ ràng) chạy trong nhánh `Optional.empty()`.

### 4.3 Hội thoại nhiều lượt

Lab `ChatSession` giữ lịch sử trong một `MessageCreateParams.Builder` và chỉ **nối thêm**: thêm câu hỏi của người dùng, gửi toàn bộ, thêm câu trả lời. Builder của SDK dùng lại được sau khi `build()`.

```java
public class ChatSession {
    private final MessageCreateParams.Builder history;

    public ChatSession(String system) {
        // system prompt cố định suốt phiên
        this.history = MessageCreateParams.builder()
                .model(Llm.MODEL)
                .maxTokens(2048L)
                .system(system)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build());
    }

    public String send(String userText) {
        history.addUserMessage(userText);                                  // 1. lượt người dùng
        Message response = Llm.client().messages().create(history.build()); // 2. gửi toàn bộ lịch sử
        String reply = Llm.text(response);
        Llm.appendAssistantText(history, reply);                           // 3. nối câu trả lời
        return reply;
    }
}
```

`Llm.appendAssistantText` thêm một tin nhắn `assistant` chứa khối text. Ở đây ta chỉ giữ lại phần text và bỏ **toàn bộ** khối thinking của mọi lượt; đó là cách hợp lệ (API chấp nhận việc bỏ hết khối thinking), đơn giản và đủ cho chatbot. Với vòng lặp tool của agent (bài 2.4), cần giữ nguyên cả các khối khác của response.

Chạy lab và quan sát dòng log `[lượt này: N token vào...]`: N tăng dần mỗi lượt đúng như mục 3.2. Thử hỏi "Đơn #A1029 đâu rồi?" rồi "Bao giờ tới?": câu hai được hiểu đúng ngữ cảnh.

Trong Spring Boot, lịch sử không nằm trong bộ nhớ một instance (người dùng có thể được cân bằng tải sang instance khác). Lưu danh sách tin nhắn theo `conversationId` trong Redis hoặc PostgreSQL, đặt hạn sống (ví dụ 24 giờ), và giới hạn số lượt (ví dụ 30); vượt quá thì tóm tắt hoặc mời khách mở phiên mới. Lịch sử chứa dữ liệu khách hàng, nên áp dụng cùng chính sách bảo mật như dữ liệu ticket.

### 4.4 Streaming tới trình duyệt bằng SseEmitter

Nút "Gợi ý trả lời" cần chữ hiện dần. Spring MVC có `SseEmitter`; ta chạy dòng stream của SDK trên một virtual thread và chuyển tiếp từng mảnh chữ:

```java
@GetMapping(path = "/api/tickets/{id}/draft-reply", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
public SseEmitter draftReply(@PathVariable String id) {
    SseEmitter emitter = new SseEmitter(Duration.ofMinutes(2).toMillis());
    MessageCreateParams params = replyDrafter.params(tickets.get(id));   // dựng prompt từ ticket

    Thread.startVirtualThread(() -> {
        MessageAccumulator acc = MessageAccumulator.create();
        try (StreamResponse<RawMessageStreamEvent> stream = llm.messages().createStreaming(params)) {
            stream.stream()
                    .peek(acc::accumulate)                                // gom để đọc usage, stop_reason
                    .flatMap(e -> e.contentBlockDelta().stream())
                    .flatMap(d -> d.delta().text().stream())
                    .forEach(t -> send(emitter, t.text()));
            Message full = acc.message();
            usage.record("draft-reply", full);                            // mục 4.6
            String status = StopReason.END_TURN.equals(full.stopReason().orElse(null)) ? "done" : "incomplete";
            emitter.send(SseEmitter.event().name(status).data(""));
            emitter.complete();
        } catch (Exception e) {
            emitter.completeWithError(e);       // gồm cả trường hợp trình duyệt đã đóng kết nối
        }
    });
    return emitter;
}

private static void send(SseEmitter emitter, String text) {
    try {
        emitter.send(SseEmitter.event().data(text));
    } catch (IOException e) {
        throw new UncheckedIOException(e);      // trình duyệt đóng tab: dừng stream tới nhà cung cấp
    }
}
```

Giải thích các điểm quyết định:

- **Virtual thread** cho mỗi stream: hàng trăm stream đồng thời không giữ hàng trăm thread hệ điều hành.
- **`try-with-resources` trên `StreamResponse`**: khi `send` ném lỗi vì người dùng đóng tab, khối `try` kết thúc, stream bị đóng, kết nối tới nhà cung cấp bị huỷ và model ngừng sinh (không tiếp tục tính tiền cho chữ không ai đọc).
- **`MessageAccumulator`** gom các sự kiện thành `Message` đầy đủ để đọc `stop_reason` và usage ở cuối; sự kiện `done` hoặc `incomplete` cho UI biết câu trả lời có trọn vẹn không.

Kiểm chứng bằng `curl -N http://localhost:8080/api/tickets/A1029/draft-reply`: chữ xuất hiện dần. Nếu chữ chỉ hiện một lần ở cuối khi đi qua Nginx, xem sự cố 5.5.

Biến thể: với WebFlux, dùng client bất đồng bộ của SDK (`client.async()`) và trả `Flux<ServerSentEvent<String>>`; logic giống hệt.

### 4.5 Xử lý lỗi theo nhóm

Lab `SafeLlmCall` gom cách xử lý lỗi thành một mẫu dùng lại: bắt từ cụ thể tới tổng quát, mỗi nhóm một cách xử lý.

```java
try {
    Message response = Llm.client().messages().create(params);
    StopReason reason = response.stopReason().orElse(null);
    if (StopReason.MAX_TOKENS.equals(reason) || StopReason.REFUSAL.equals(reason)) {
        return Optional.empty();                          // không dùng nội dung không trọn vẹn
    }
    return Optional.of(Llm.text(response));
} catch (BadRequestException e) {                          // 400: lỗi code, retry vô ích
    throw new IllegalStateException("Request không hợp lệ: " + e.getMessage(), e);
} catch (UnauthorizedException e) {                        // 401: sai key, báo động
    throw new IllegalStateException("API key không hợp lệ", e);
} catch (RateLimitException | InternalServerException e) { // 429, 5xx: SDK đã retry hết lượt
    return Optional.empty();
} catch (AnthropicServiceException e) {                    // mã HTTP khác
    log.warn("Lỗi API {}: {}", e.statusCode(), e.getMessage());
    return Optional.empty();
} catch (AnthropicIoException e) {                         // lỗi mạng
    return Optional.empty();
}
```

Thứ tự `catch` quan trọng: các lớp cụ thể (`RateLimitException`...) là lớp con của `AnthropicServiceException`, nên phải đứng trước. Một `catch (Exception e)` duy nhất sẽ nuốt luôn lỗi 401 và khiến hệ thống âm thầm chạy ở chế độ dự phòng nhiều ngày mà không ai biết key đã hết hạn.

Kiểm chứng: đặt `ANTHROPIC_API_KEY=sai` rồi chạy lab: phải thấy ngoại lệ rõ ràng, không phải chuỗi dự phòng.

### 4.6 Giới hạn đồng thời và đo token

Hai việc nên nằm ở cùng một lớp `LlmGateway` để mọi tính năng hưởng chung: **bulkhead** giới hạn số request đang bay, và **đo token** theo tính năng bằng Micrometer.

```java
@Component
public class LlmGateway {
    private final AnthropicClient llm;
    private final MeterRegistry metrics;
    private final Semaphore inFlight = new Semaphore(30);     // dưới hạn mức nhà cung cấp, chừa chỗ

    public LlmGateway(AnthropicClient llm, MeterRegistry metrics) {
        this.llm = llm;
        this.metrics = metrics;
    }

    public Message call(String feature, MessageCreateParams params) throws InterruptedException {
        if (!inFlight.tryAcquire(5, TimeUnit.SECONDS)) {       // chờ tối đa 5 giây để có chỗ
            metrics.counter("llm.rejected", "feature", feature).increment();
            throw new LlmBusyException(feature);
        }
        Timer.Sample sample = Timer.start(metrics);
        try {
            Message m = llm.messages().create(params);
            String model = params.model().asString();
            metrics.counter("llm.tokens", "feature", feature, "model", model, "dir", "in")
                    .increment(m.usage().inputTokens());
            metrics.counter("llm.tokens", "feature", feature, "model", model, "dir", "out")
                    .increment(m.usage().outputTokens());
            return m;
        } finally {
            sample.stop(metrics.timer("llm.latency", "feature", feature));
            inFlight.release();
        }
    }
}
```

Giải thích:

- **`Semaphore(30)`** đặt theo định luật Little ở mục 3.6 và hạn mức thực tế của tài khoản. `tryAcquire` có thời hạn: thà từ chối nhanh (và đi đường dự phòng) còn hơn xếp hàng vô hạn.
- **Counter theo `feature` và `model`** cho phép vẽ dashboard "tiền theo tính năng" bằng cách nhân với đơn giá. `LlmBusyException` là exception của bạn; nơi gọi xử lý giống lỗi 429.
- `params.model().asString()` lấy tên model từ request. Nếu bạn chỉ dùng vài model cố định, có thể truyền tên model vào hàm như một tham số rõ ràng.

Kiểm chứng: chạy test tải bắn 100 request đồng thời vào endpoint phân loại; trên `/actuator/prometheus` thấy `llm_rejected_total` tăng còn số request tới nhà cung cấp không vượt 30 cùng lúc.

Bảng tham số đáng chỉnh:

| Tham số | Giá trị ví dụ | Căn cứ |
|---|---|---|
| `maxRetries` (client) | 3 | Lỗi tạm thời ngắn; chỉ một tầng retry |
| Timeout phân loại | 15 giây | Nghiệp vụ chấp nhận chờ |
| Timeout gợi ý trả lời (stream) | 2 phút | Email dài, người dùng thấy chữ dần |
| Bulkhead | 30 | Định luật Little × hạn mức tài khoản |
| `max_tokens` phân loại | 1.024 | Rộng hơn nhu cầu; không tốn tiền nếu không dùng |

### 4.7 Lịch sử hội thoại trong Redis

Bản Spring Boot của `ChatSession` lưu lịch sử bên ngoài để mọi instance dùng chung. Đoạn dưới lưu từng lượt dạng JSON trong Redis list, sống 24 giờ, giới hạn 30 lượt:

```java
public record Turn(String role, String text) {}

@Component
public class ChatHistoryStore {
    private static final int MAX_TURNS = 30;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public ChatHistoryStore(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    public void append(String conversationId, Turn turn) throws JsonProcessingException {
        String key = "chat:" + conversationId;
        redis.opsForList().rightPush(key, json.writeValueAsString(turn));   // chỉ nối thêm
        redis.expire(key, Duration.ofHours(24));
    }

    public List<Turn> load(String conversationId) {
        List<String> raw = redis.opsForList().range("chat:" + conversationId, 0, -1);
        return raw == null ? List.of() : raw.stream().map(this::parse).toList();
    }

    public boolean isFull(String conversationId) {
        Long size = redis.opsForList().size("chat:" + conversationId);
        return size != null && size >= MAX_TURNS * 2L;                  // mỗi lượt = user + assistant
    }

    private Turn parse(String s) {
        try { return json.readValue(s, Turn.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    }
}
```

Mỗi lượt, service tải lịch sử, dựng builder bằng `addUserMessage` cho lượt `user` và `Llm.appendAssistantText` cho lượt `assistant`, thêm câu hỏi mới, gọi model, rồi `append` cả hai lượt mới. Khi `isFull`, trả lời khách bằng thông điệp mời mở phiên mới (hoặc tóm tắt, bài 3.1). Kiểm chứng: mở hai instance sau load balancer, gửi lượt 1 vào instance A, lượt 2 vào instance B, câu trả lời vẫn đúng ngữ cảnh.

### 4.8 So với Spring AI

Cùng việc phân loại viết bằng **Spring AI** (dự án Spring Boot 3.x dùng dòng Spring AI 1.x; Spring AI 2.x đi cùng Spring Boot 4) gọn hơn nhờ `ChatClient` được auto-configure từ `application.yml`:

```java
@Service
public class SpringAiTicketClassifier {
    private final ChatClient chat;

    public SpringAiTicketClassifier(ChatClient.Builder builder) {
        this.chat = builder.defaultSystem(ClassifierPrompt.SYSTEM).build();
    }

    public String classify(String ticketText) {
        return chat.prompt()
                .user(ticketText)
                .call()
                .content();          // chỉ lấy text; muốn xem usage, stop_reason thì gọi chatResponse()
    }
}
```

Spring AI có lợi khi bạn cần đổi nhà cung cấp bằng cấu hình, hoặc dùng sẵn các khối RAG, memory, MCP của nó. Cái giá là một lớp trừu tượng: tính năng mới của nhà cung cấp (tham số effort, kiểu khối mới) có thể tới chậm hơn, và dễ bỏ qua `stop_reason` vì `.content()` trả thẳng chuỗi. Dù dùng framework nào, các nguyên tắc ở mục 3 (lịch sử, stop reason, retry một tầng, bulkhead, đo token) vẫn là việc của bạn.

### 4.9 Thực hành

**Lab 02** (gói `com.shopnow.ai.lab02`):

1. Chạy `ChatSession`, hội thoại 8 lượt về một đơn hàng. Ghi lại token vào của từng lượt, vẽ đồ thị; so với công thức ở mục 3.2.
2. Sửa `ChatSession` để chèn thời gian hiện tại vào system prompt mỗi lượt. Giải thích vì sao đây là thiết kế sai (gợi ý: mục 3.2, bài 3.1 về cache).
3. Chạy `StreamingReply`, ghi TTFT và tổng thời gian. Chạy lại với `maxTokens(50L)`: in thông báo "câu trả lời chưa hoàn chỉnh" khi `stop_reason` là `max_tokens`.
4. Chạy `SafeLlmCall` với API key sai và với tên model sai (`claude-khong-ton-tai`). Xác nhận mỗi trường hợp rơi vào đúng nhánh `catch`.
5. Viết `LlmGateway` như mục 4.6 trong lab (không cần Spring: thay Micrometer bằng `CostMeter`), bắn 50 request song song bằng `Executors.newVirtualThreadPerTaskExecutor()`, giới hạn 5 request đồng thời, in tổng chi phí.

**Hoàn thành khi:** lớp gateway của bạn có một tầng retry, timeout theo nghiệp vụ, giới hạn đồng thời, kiểm tra `stop_reason`, đếm token theo tính năng; và bạn giải thích được vì sao chatbot "nhớ" được hội thoại dù API không trạng thái.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây đều đã xảy ra ở rất nhiều đội khi đưa LLM vào service lần đầu.

### 5.1 Tạo client mới cho mỗi request

**Triệu chứng:** độ trễ tăng dần, số kết nối TCP và thread tăng theo thời gian, cuối cùng `OutOfMemoryError` hoặc "too many open files".

**Nguyên nhân:** mỗi client có connection pool và thread pool riêng; tạo mới mỗi request mà không đóng làm rò tài nguyên, và mất lợi ích tái sử dụng kết nối (mỗi request lại bắt tay TLS).

**Cách phát hiện:** heap dump thấy hàng nghìn đối tượng client/OkHttp; `ss -tn` thấy số kết nối tới nhà cung cấp tăng theo lưu lượng.

**Cách sửa:** một bean client cho cả ứng dụng (mục 4.1); cần cấu hình khác cho một nghiệp vụ thì dùng `RequestOptions` hoặc `withOptions()`, vẫn dùng chung pool.

### 5.2 Timeout mặc định giữ thread hàng phút

**Triệu chứng:** khi nhà cung cấp chậm, mọi API của `ticket-service` đều chậm, kể cả API không dùng LLM; dashboard Tomcat báo hết thread.

**Nguyên nhân:** timeout mặc định dài (tới 10 phút); thread platform bị giữ suốt thời gian chờ; không có bulkhead.

**Cách phát hiện:** thread dump thấy hàng trăm thread đứng ở socket read của HTTP client gọi LLM.

**Cách sửa:** timeout theo nghiệp vụ; bật virtual thread; bulkhead riêng cho LLM (mục 4.6); chuyển việc dài sang hàng đợi.

### 5.3 Bão retry nhiều tầng

**Triệu chứng:** đúng lúc nhà cung cấp trả 429, số request gửi đi tăng gấp hàng chục lần; hạn mức bị vượt kéo dài, hoá đơn tăng dù phần lớn request thất bại.

**Nguyên nhân:** SDK retry, Resilience4j retry, client gọi `ticket-service` cũng retry; số lần thử nhân với nhau (mục 3.5).

**Cách phát hiện:** so sánh số request nghiệp vụ với số request HTTP tới nhà cung cấp; tỉ lệ vượt quá (1 + maxRetries) là có retry chồng.

**Cách sửa:** chỉ retry ở client SDK; các tầng trên dùng timeout và circuit breaker, không retry request LLM; đặt ngân sách retry (ví dụ không quá 10% tổng request).

:::pitfall Retry chồng tầng biến sự cố nhỏ thành sự cố lớn
Ba tầng, mỗi tầng 3 lần thử, cho 27 lần gọi trên một thao tác. Với LLM, mỗi lần gọi có thể tốn vài giây và vài nghìn token. Quyết định rõ ràng tầng nào sở hữu retry, ghi vào tài liệu kiến trúc, và kiểm tra trong code review.
:::

### 5.4 System prompt thay đổi mỗi request

**Triệu chứng:** tỉ lệ cache trúng bằng 0 dù đã bật prompt caching; với model đời mới, thỉnh thoảng lỗi 400 khi gửi lại lịch sử có khối thinking.

**Nguyên nhân:** system prompt chèn `LocalDateTime.now()`, ID request, hoặc danh sách tool sắp xếp ngẫu nhiên; code "dọn dẹp" lịch sử bằng cách sửa các lượt cũ.

**Cách phát hiện:** so sánh hai request liên tiếp byte-by-byte; theo dõi số token đọc cache trong usage.

**Cách sửa:** system prompt là hằng số; thông tin thay đổi (thời gian, ngữ cảnh mới) đưa vào tin nhắn mới ở cuối; lịch sử chỉ nối thêm.

### 5.5 Streaming bị gom lại khi đi qua proxy

**Triệu chứng:** chạy local thấy chữ hiện dần, lên staging thì chữ hiện một lần sau 10 giây.

**Nguyên nhân:** reverse proxy (Nginx, một số load balancer) bật buffer response; nén gzip cũng có thể gom dữ liệu.

**Cách phát hiện:** `curl -N` thẳng vào service thấy dần, qua proxy thì không.

**Cách sửa:** tắt buffer cho đường dẫn SSE (Nginx: `proxy_buffering off;` hoặc header `X-Accel-Buffering: no` từ ứng dụng), tắt nén cho `text/event-stream`, tăng timeout đọc của proxy cho kết nối dài.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các kiểu gọi và cách tích hợp để chọn đúng cho từng nghiệp vụ.

**Kiểu gọi:**

| Kiểu | Độ trễ cảm nhận | Chi phí | Phức tạp | Dùng cho |
|---|---|---|---|---|
| Đồng bộ | Chờ cả câu trả lời | Giá thường | Thấp | Kết quả ngắn, cần ngay (phân loại) |
| Streaming | Thấy chữ sau TTFT | Giá thường | Trung bình (SSE, proxy) | Văn bản dài cho người đọc (gợi ý, chat) |
| Hàng đợi bất đồng bộ | Không ai chờ | Giá thường | Trung bình (worker, trạng thái) | Việc nền, dài, cần retry bền |
| Batch | Tới 24 giờ | **Rẻ một nửa** | Thấp | Hàng loạt không gấp |

**Cách tích hợp:** SDK chính thức khi dùng một nhà cung cấp chính và muốn tính năng mới sớm; Spring AI hoặc LangChain4j khi cần đổi nhà cung cấp hoặc tận dụng khối dựng sẵn; HTTP tự viết chỉ khi không có SDK.

| Quyết định | Khi nào |
|---|---|
| **Dùng gọi đồng bộ** | Output ngắn, cần trong luồng, có timeout và dự phòng |
| **Cân nhắc** | Gọi LLM trong luồng có SLA chặt: chỉ khi có đường dự phòng không cần LLM |
| **Không dùng đồng bộ** | Xử lý hàng loạt (dùng batch), việc dài phút (dùng hàng đợi), đường thanh toán/đặt hàng |

## 7. Vận hành production

Mục này liệt kê những gì cần nhìn thấy trên dashboard và cảnh báo khi tính năng LLM chạy thật.

| Metric | Vì sao | Cảnh báo gợi ý |
|---|---|---|
| Token vào/ra theo tính năng, model | Chi phí | Chi phí ngày vượt 150% trung bình 7 ngày |
| Độ trễ p50/p95/p99, TTFT (stream) | Trải nghiệm | p95 phân loại > 10 giây |
| Tỉ lệ lỗi theo mã (429, 5xx, 529) | Sức khoẻ nhà cung cấp, hạn mức | 429 > 2% trong 5 phút |
| Tỉ lệ `stop_reason` khác `end_turn` | Chất lượng output | `max_tokens` > 0,5% |
| Số request bị bulkhead từ chối | Thiếu dung lượng | > 1% |
| Tỉ lệ đi đường dự phòng | Tính năng có thực sự chạy | > 5% trong 15 phút |

Checklist trước khi bật tính năng:

- Key nằm trong secret manager; có giới hạn chi tiêu ở console nhà cung cấp.
- Một tầng retry; timeout theo nghiệp vụ; bulkhead; đường dự phòng đã test.
- Log có request id (header `request-id` của response), tính năng, model, usage, `stop_reason`; **không** log nguyên văn dữ liệu cá nhân.
- Dashboard chi phí theo tính năng; cảnh báo ở bảng trên.

## 8. Góc phỏng vấn

Phần tích hợp API là nơi phân biệt người "đã gọi thử ChatGPT" với người đã đưa LLM lên production.

:::interview "Vì sao LLM API không giữ trạng thái? Chatbot nhớ hội thoại bằng cách nào và cái giá là gì?"
**Trả lời tốt:** mỗi request là một lần chạy model độc lập; server không lưu hội thoại để đơn giản hoá việc scale và để client toàn quyền kiểm soát ngữ cảnh. Chatbot nhớ được vì ứng dụng lưu danh sách tin nhắn (bộ nhớ, Redis, database) và gửi lại toàn bộ mỗi lượt. Cái giá: token vào tăng theo độ dài hội thoại, nên tổng chi phí tăng gần theo bình phương số lượt; context có giới hạn. Giảm bằng prompt caching (giữ phần đầu cố định, lịch sử chỉ nối thêm), giới hạn số lượt, tóm tắt lịch sử cũ. Lịch sử là dữ liệu của ứng dụng nên phải tính tới lưu trữ, hạn sống, bảo mật dữ liệu cá nhân.

**Bị trừ điểm:** "model tự nhớ người dùng"; không nhắc tới chi phí tăng theo lượt; sửa lại system prompt mỗi lượt mà không biết nó phá cache.
:::

:::interview "Thiết kế lớp gọi LLM trong một service Spring Boot chịu tải cao điểm thế nào?"
**Trả lời tốt (theo lớp):** (1) một client dùng chung; (2) retry ở đúng một tầng, có backoff và tôn trọng `retry-after`; (3) timeout theo nghiệp vụ; (4) bulkhead giới hạn request đồng thời theo định luật Little và hạn mức; (5) virtual thread để chờ I/O không chiếm thread; (6) kiểm tra `stop_reason`, coi output là dữ liệu chưa kiểm chứng; (7) đường dự phòng khi LLM không khả dụng; (8) streaming cho output dài, batch cho việc không gấp; (9) đo token và độ trễ theo tính năng, cảnh báo chi phí.

**Bị trừ điểm:** chỉ nói "thêm retry"; không có đường dự phòng; không đo chi phí; đặt LLM đồng bộ trong luồng thanh toán.
:::

## Key takeaways

- API không trạng thái: ứng dụng giữ lịch sử và gửi lại mỗi lượt; chỉ nối thêm, giữ system prompt cố định để cache trúng.
- HTTP 200 chưa phải thành công: luôn đọc `stop_reason`; `max_tokens` và `refusal` nghĩa là không dùng nội dung.
- Retry ở đúng một tầng (SDK), timeout theo nghiệp vụ, bulkhead giới hạn đồng thời, có đường dự phòng khi LLM lỗi.
- Streaming giảm thời gian thấy chữ đầu, không giảm tổng thời gian; batch rẻ một nửa cho việc không gấp.
- Ghi token vào/ra của mọi request theo tính năng và model; đó là cách duy nhất biết tiền đi đâu.
