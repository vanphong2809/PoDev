---
id: art-ai-tool-use
slug: ai-tool-use
title: "Tool use (function calling): cho LLM tra dữ liệu và hành động qua code của bạn"
summary: "Cơ chế tool use từ JSON Schema tới vòng tool_use → tool_result, gọi song song, lỗi tool, strict; thiết kế tool tốt cho agent; tự viết vòng lặp tool trong Java và giữ an toàn khi tool có tác dụng phụ."
topic: ai
subtopic: "Tool use & RAG"
level: intermediate
readTimeMin: 36
tags: [tool-use, function-calling, json-schema, agent, aci]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-10, q-ai-11]
relatedArticles: [ai-prompt-engineering, ai-agent-fundamentals, ai-mcp, ai-embeddings-vector-search, ai-rag, ai-agent-security]
---

LLM chỉ biết những gì nằm trong prompt và trong dữ liệu train, nên nó không thể biết đơn #A1029 đang nằm ở kho nào, và càng không thể tạo một yêu cầu hoàn tiền. Tool use (còn gọi là function calling) là cơ chế cho model **đề nghị** gọi một hàm do bạn định nghĩa, code của bạn chạy hàm đó, rồi đưa kết quả lại cho model. Đây là viên gạch nền của mọi agent: hiểu đúng ai làm gì trong vòng lặp này quyết định hệ thống của bạn an toàn hay nguy hiểm.

## 1. Tổng quan: tool use là gì và tại sao cần

Mục này trả lời: vì sao prompt và RAG chưa đủ cho trợ lý CSKH của ShopNow, tool use là gì, dùng vào việc gì và khi nào không nên dùng.

### 1.1 Vấn đề cần giải quyết

Sau Nấc 1, **ShopNow** có bộ phân loại ticket và gợi ý trả lời dựa trên chính sách. Khi thử cho trợ lý trả lời trực tiếp câu "Đơn #A1029 của tôi đâu rồi?", đội gặp ba vấn đề:

- **Model không có dữ liệu sống.** Không có thông tin đơn trong prompt, model hoặc trả lời chung chung ("đơn của bạn đang được xử lý") hoặc bịa ("đơn sẽ tới ngày mai").
- **Nạp trước mọi thứ thì lãng phí và vẫn thiếu.** Bản thứ hai cho code tự tra đơn, tra vận chuyển, tra 4 tài liệu chính sách rồi dán hết vào prompt cho **mọi** ticket: mỗi request thêm khoảng 3.000 token, phần lớn không liên quan; còn ticket nhắc tới hai đơn, hay hỏi về đơn mà khách chỉ nói "đơn hôm thứ Hai", thì code không biết tra gì.
- **Không làm được việc.** Khách đủ điều kiện hoàn tiền theo chính sách, nhưng trợ lý chỉ có thể nói "bạn liên hệ bộ phận hoàn tiền"; nhân viên vẫn phải mở hệ thống, tra lại từ đầu, tạo yêu cầu bằng tay.

Điều ShopNow cần: để model **tự quyết định** cần tra gì dựa trên nội dung ticket, nhận dữ liệu thật từ hệ thống, và **đề xuất** hành động có cấu trúc mà code kiểm soát được.

### 1.2 Tool use là gì

**Tool use** (function calling) là tính năng của LLM API cho phép bạn khai báo một danh sách **tool**: mỗi tool có tên, mô tả và **JSON Schema** của tham số. Khi trả lời, model có thể dừng lại và trả về một khối `tool_use` nói "tôi muốn gọi `get_order` với `order_id = A1029`". **Code của bạn** quyết định có chạy hay không, chạy hàm thật, rồi gửi kết quả lại trong khối `tool_result`. Model đọc kết quả và tiếp tục: gọi thêm tool hoặc trả lời.

Hình dung một bác sĩ khám bệnh. Bác sĩ (model) không tự chạy máy xét nghiệm; họ **kê phiếu**: "xét nghiệm máu, chỉ số A, B". Phòng xét nghiệm (code của bạn) kiểm tra phiếu hợp lệ, làm xét nghiệm, trả kết quả. Bác sĩ đọc kết quả, có thể kê thêm phiếu khác, rồi mới chẩn đoán. Phép so sánh đúng ở chỗ **người quyết định thực thi là phòng xét nghiệm**, không phải bác sĩ; nó dừng ở chỗ bác sĩ thật chịu trách nhiệm về phiếu kê, còn model có thể "kê phiếu" sai tham số hoặc bị nội dung độc hại dẫn dắt, nên phòng xét nghiệm phải tự kiểm tra mọi phiếu.

Vị trí trong hệ thống:

```text
 Khách ──► ticket-service ──(prompt + danh sách tool)──► LLM API
                 ▲    │                                   │
                 │    │◄───── tool_use: get_order(A1029) ─┘
                 │    ▼
                 │  OrderTools (code của bạn) ──► order-service, kho, chính sách
                 │    │
                 │    └───── tool_result: "Đơn A1029 | IN_TRANSIT | ..." ──► LLM API
                 └────────── câu trả lời cuối ◄──────────────────────────────┘
```

### 1.3 Dùng để làm gì

- **Tra dữ liệu sống**: đơn hàng, tồn kho, giá, trạng thái vận chuyển, lịch sử ticket.
- **Hành động có kiểm soát**: tạo yêu cầu hoàn tiền chờ duyệt, mở ticket cho đội vận chuyển, gửi email (sau khi người duyệt).
- **Tính toán chính xác**: tính phí ship, tổng tiền, ngày làm việc; model gọi hàm thay vì tự tính (bài 1.1, sự cố 5.4).
- **Gọi dịch vụ ngoài**: tìm kiếm web, dịch vụ bản đồ, API của đối tác.
- **Nền móng của agent**: agent chính là model gọi tool lặp đi lặp lại cho tới khi xong việc (bài 2.4).

Ví dụ sản phẩm thật: trợ lý lập trình đọc file, chạy lệnh, sửa code đều qua tool; chatbot ngân hàng tra số dư qua tool; Claude.ai tìm kiếm web qua tool phía server.

### 1.4 Vì sao chọn tool use (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Code nạp trước dữ liệu vào prompt | Đơn giản, một lần gọi, dễ đoán | Phải biết trước cần gì; thừa token; không hành động được | Luôn cần cùng một bộ dữ liệu (ví dụ thông tin đơn khi nhân viên mở ticket) |
| RAG (bài 2.3) | Tìm đúng đoạn trong kho tài liệu lớn | Chỉ đọc tài liệu tĩnh, không có dữ liệu sống, không hành động | Hỏi đáp trên tài liệu |
| **Tool use** | Model tự chọn tra gì, bao nhiêu lần; hành động có cấu trúc | Nhiều lượt gọi (chậm, tốn hơn); phải thiết kế và bảo vệ tool | Dữ liệu cần thiết phụ thuộc nội dung yêu cầu; cần hành động |
| Structured output (bài 1.3) | Ép output đúng schema trong một lần gọi | Không có vòng lặp, không lấy thêm dữ liệu | Chỉ cần trích xuất/phân loại |

**Khi nào không nên dùng tool use:**

- Luồng cố định, luôn cần cùng dữ liệu: code tra trước rẻ và nhanh hơn để model "tự quyết định" mỗi lần.
- Hành động không đảo ngược được mà không có lớp kiểm soát (duyệt, hạn mức, kiểm tra quyền): đừng đưa nó thành tool.
- Việc cần độ trễ rất thấp: mỗi vòng tool là thêm một lần gọi model.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Gọi LLM API từ Java](ai-llm-api-java), [Prompt engineering](ai-prompt-engineering).

- **Mục 2**: thuật ngữ.
- **Mục 3**: model thấy tool thế nào; một vòng tool use trọn vẹn; gọi song song; lỗi tool; `tool_choice` và `strict`; tool phía client và phía server; thiết kế tool cho agent; chi phí và bảo mật.
- **Mục 4**: định nghĩa tool trong Java, tự viết vòng lặp, chạy song song, xử lý lỗi, thiết kế lại một tool tệ, tool có tác dụng phụ, so với Spring AI; lab 04.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn tự viết được vòng lặp tool use bằng Java, thiết kế được bộ tool mà model dùng đúng, và biết chặn những lời gọi tool nguy hiểm.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Tool definition** | Tên, mô tả, JSON Schema tham số của một tool | `get_order(order_id: string)` |
| **`input_schema`** | JSON Schema mô tả tham số; model sinh tham số theo schema này | `{"type":"object","properties":{...}}` |
| **Khối `tool_use`** | Yêu cầu gọi tool trong response: `id`, `name`, `input` | `get_order {"order_id":"A1029"}` |
| **Khối `tool_result`** | Kết quả bạn gửi lại, gắn với `tool_use_id` | "Đơn A1029 \| IN_TRANSIT..." |
| **`stop_reason: tool_use`** | Model dừng để chờ kết quả tool | Code phải chạy tool và gọi tiếp |
| **Parallel tool use** | Một response chứa nhiều khối `tool_use` | Tra đơn và tra chính sách cùng lúc |
| **`is_error`** | Đánh dấu `tool_result` là lỗi để model tự sửa | "Không tìm thấy đơn A9999" |
| **`tool_choice`** | Điều khiển việc dùng tool: `auto`, `none` (model mới không còn ép buộc `any`/`tool`) | `auto` |
| **`strict`** | Bảo đảm tham số model sinh ra khớp chính xác schema | Không thừa trường, đúng kiểu |
| **Client tool / server tool** | Tool do code của bạn chạy / do nhà cung cấp chạy | `get_order` / web search |
| **ACI** | Agent-computer interface: "giao diện" giữa agent và hệ thống, gồm thiết kế tool | Tên, mô tả, định dạng kết quả |
| **Poka-yoke** | Thiết kế để khó dùng sai | Chuẩn hoá "#A1029" thành "A1029" |

**Mô hình tư duy:** model là **người lập kế hoạch**, code là **người thực thi và người gác cổng**. Model chỉ sinh ra văn bản có cấu trúc; không có lời gọi nào chạm tới hệ thống của bạn nếu code không chạy nó.

```text
       Model (đề xuất)                    Code của bạn (quyết định + thực thi)
 ┌──────────────────────────┐        ┌──────────────────────────────────────┐
 │ đọc ticket + mô tả tool  │        │ 1. tool có tồn tại? tham số hợp lệ?  │
 │ → tool_use: get_order    │ ─────► │ 2. người gọi có quyền với đơn này?   │
 │   {"order_id":"A1029"}   │        │ 3. cần người duyệt?                  │
 │                          │ ◄───── │ 4. chạy, giới hạn kích thước kết quả │
 │ đọc tool_result, tiếp tục│        │ 5. tool_result (hoặc is_error)       │
 └──────────────────────────┘        └──────────────────────────────────────┘
```

## 3. Cơ chế hoạt động

Mục này đi theo một ticket qua vòng tool use, rồi xem các trường hợp song song, lỗi, ép dùng tool, tool phía server, và cuối cùng là nguyên tắc thiết kế tool để model dùng đúng.

### 3.1 Model "thấy" tool như thế nào

Khi request có `tools`, phía API đưa các định nghĩa tool (tên, mô tả, schema) vào context của model cùng với một chỉ dẫn hệ thống về cách gọi tool. Model đã được post-training để: đọc mô tả, quyết định có cần tool không, và khi cần thì sinh một khối `tool_use` có tham số theo schema thay vì văn bản thường.

Ba hệ quả trực tiếp:

1. **Mô tả tool là prompt.** Model quyết định gọi tool nào chủ yếu dựa vào tên và mô tả. Mô tả mơ hồ ("lấy dữ liệu đơn") khiến model gọi sai lúc hoặc không gọi; mô tả nói rõ **khi nào dùng** ("Dùng khi khách nhắc tới một mã đơn cụ thể") cải thiện đáng kể.
2. **Tool tốn token ở mọi request.** Định nghĩa tool là token input ở mọi lượt gọi. Mười tool với mô tả kỹ có thể chiếm vài nghìn token; với 3.000 ticket/ngày và mỗi ticket vài lượt, đây là khoản đáng kể (prompt caching giảm phần này, bài 3.1).
3. **Danh sách tool nên cố định trong một phiên.** Thêm hoặc bớt tool giữa chừng làm thay đổi phần đầu request, phá prompt cache và (với model đời mới có khối thinking gắn với hội thoại) có thể làm khối thinking cũ không còn hợp lệ. Khai báo đủ tool từ lượt đầu.

### 3.2 Một vòng tool use trọn vẹn

Ticket: "Đơn #A1029 hẹn giao 11/11 mà giờ vẫn chưa tới. Tôi có được huỷ và hoàn tiền không?". Request mang ba tool: `get_order`, `get_shipment`, `search_policy`.

1. **Lượt 1 – gửi**: system prompt, ticket, danh sách tool.
2. Model suy luận (thinking) rằng cần biết trạng thái đơn, vận chuyển và chính sách giao trễ. Response chứa ba khối `tool_use` với ba `id` khác nhau; `stop_reason = tool_use`.
3. **Code nối nguyên response** (gồm cả khối thinking và các khối `tool_use`) vào lịch sử với vai `assistant`.
4. Code chạy ba tool (song song được), tạo ba khối `tool_result`, mỗi khối có `tool_use_id` khớp đúng `id` tương ứng.
5. **Lượt 2 – gửi**: lịch sử + một tin nhắn `user` chứa **cả ba** `tool_result`.
6. Model đọc kết quả: đơn hẹn 11/11, đang kẹt ở kho, chính sách cho huỷ khi trễ từ 3 ngày làm việc. Nó đủ thông tin nên trả lời; `stop_reason = end_turn`.

```flow
title: Một vòng tool use: model đề xuất, code thực thi
actors: TicketService, LLM API, OrderTools
TicketService -> LLM API: ticket + tools [get_order, get_shipment, search_policy] | Lượt 1: định nghĩa tool đi kèm mọi request.
LLM API --> TicketService: stop_reason=tool_use, 3 khối tool_use | Model chỉ ĐỀ NGHỊ gọi; chưa có gì chạm vào hệ thống.
TicketService -> TicketService: nối nguyên response vào lịch sử | Giữ cả khối thinking và tool_use, không sửa.
TicketService -> OrderTools: get_order(A1029), get_shipment(A1029), search_policy("giao trễ hoàn tiền") | Code kiểm tra tham số, quyền, rồi mới chạy.
OrderTools --> TicketService: 3 kết quả (văn bản ngắn, có ý nghĩa)
TicketService -> LLM API: lịch sử + MỘT user message chứa 3 tool_result | Mỗi tool_result mang tool_use_id khớp với khối tool_use tương ứng.
LLM API --> TicketService: stop_reason=end_turn, câu trả lời có trích chính sách | Model dùng dữ liệu thật, không phải đoán.
```

Bước dễ sai nhất là bước 3 và 5: với vòng tool use, **lịch sử phải giữ nguyên các khối của response**. Nếu chỉ giữ lại phần text, API sẽ không thấy khối `tool_use` mà `tool_result` tham chiếu tới và trả lỗi 400; với model có thinking, bỏ khối thinking của lượt đang dùng tool cũng có thể bị từ chối. Trong SDK Java, `builder.addMessage(response)` nối nguyên response đúng cách.

Hệ quả thực tế: một câu hỏi đơn giản tốn hai lần gọi model thay vì một. Độ trễ và chi phí của tool use tỉ lệ với **số vòng**, nên thiết kế tool sao cho model cần ít vòng (gọi song song, mỗi tool trả đủ thông tin cần thiết).

### 3.3 Gọi nhiều tool song song

Model có thể đặt nhiều khối `tool_use` trong một response khi các lời gọi độc lập với nhau (tra đơn và tra chính sách không cần chờ nhau). Quy tắc khi trả kết quả:

- Mỗi `tool_use` phải có đúng một `tool_result` với `tool_use_id` tương ứng; thiếu một cái là lỗi 400.
- **Mọi `tool_result` của một lượt nằm chung một tin nhắn `user`.** Tách thành nhiều tin nhắn liên tiếp không chỉ sai cấu trúc mà còn "dạy" model ngừng gọi song song trong các lượt sau.
- Thứ tự các `tool_result` nên theo thứ tự `tool_use`; nhiều triển khai giữ đúng thứ tự cho dễ đọc log.
- Thực thi phía bạn có thể song song thật (virtual thread) vì các lời gọi độc lập; tiết kiệm thời gian khi mỗi tool gọi một service mất vài trăm mili giây.

Muốn tắt gọi song song (ví dụ tool không an toàn khi chạy đồng thời), đặt `disable_parallel_tool_use: true` trong `tool_choice`: model gọi tối đa một tool mỗi lượt.

### 3.4 Lỗi tool và `is_error`

Có hai loại lỗi, xử lý khác nhau:

| Loại | Ví dụ | Cách báo | Model làm gì |
|---|---|---|---|
| Lỗi **thực thi/nghiệp vụ** | Mã đơn không tồn tại, số tiền vượt giá trị đơn, service tạm lỗi | `tool_result` với `is_error: true` và thông điệp nói rõ cách sửa | Tự điều chỉnh: hỏi lại khách, đổi tham số, chọn hướng khác |
| Lỗi **hệ thống/lập trình** | Tool không tồn tại, bug trong code, hết hạn mức gọi | Log, có thể dừng vòng lặp | Không sửa được; đừng giấu |

Điểm mấu chốt: **thông điệp lỗi là prompt**. "Error 404" không giúp model; "Không tìm thấy đơn 'A9999'. Mã đơn có dạng 1 chữ cái + 4 chữ số, ví dụ A1029. Hỏi lại khách nếu không chắc." giúp model tự sửa ngay lượt sau.

```flow
title: Lỗi tool: báo cho model để nó tự sửa
actors: TicketService, LLM API, OrderTools
TicketService -> LLM API: "Đơn A9999 của tôi đâu rồi?" + tools
LLM API --> TicketService: tool_use get_order(order_id=A9999)
TicketService -> OrderTools: get_order(A9999)
OrderTools -x TicketService: không tìm thấy đơn | Lỗi nghiệp vụ, không phải lỗi hệ thống.
TicketService -> LLM API: tool_result is_error=true: "Không tìm thấy đơn 'A9999'... hỏi lại khách nếu không chắc" | Thông điệp nói cách sửa, không phải mã lỗi trần.
LLM API --> TicketService: end_turn: "Mình chưa tìm thấy đơn A9999, bạn kiểm tra giúp mình mã đơn trong email xác nhận nhé" | Model tự chọn hướng đúng thay vì bịa thông tin đơn.
```

Hệ quả thực tế: không ném exception ra ngoài vòng lặp cho lỗi nghiệp vụ; chuyển nó thành `tool_result` lỗi. Ngược lại, đừng nuốt lỗi hệ thống bằng cách đưa stack trace cho model.

### 3.5 `tool_choice` và `strict`

**`tool_choice`** điều khiển việc dùng tool:

- `auto` (mặc định): model tự quyết định có gọi tool hay không.
- `none`: cấm gọi tool trong lượt này (ví dụ lượt cuối buộc model tổng kết).
- `any` (bắt buộc gọi ít nhất một tool) và `tool` (bắt buộc gọi một tool cụ thể): **các model Claude thế hệ mới nhất (Opus 5.5, Sonnet 5.5, Fable 5.1/5.2) không hỗ trợ và trả lỗi 400**. Cách thay thế: dùng `auto` và nói rõ trong prompt ("Dùng tool get_order để tra đơn trước khi trả lời"), kiểm tra trong code xem model đã gọi chưa, và dùng structured output khi mục đích thật chỉ là lấy JSON.

**`strict: true`** trên định nghĩa tool bảo đảm `input` khớp chính xác schema: đúng kiểu, đủ trường bắt buộc, không có trường lạ (schema cần `additionalProperties: false`). Nó loại bỏ cả một lớp lỗi "model gửi `orderId` thay vì `order_id`" hay gửi số dưới dạng chuỗi. Giống structured output, `strict` bảo đảm **cú pháp**, không bảo đảm **giá trị đúng**: `order_id = "A9999"` vẫn khớp schema.

### 3.6 Tool phía client và tool phía server

- **Client tool**: bạn định nghĩa và **bạn** thực thi (mọi tool của ShopNow). Vòng lặp nằm trong code của bạn.
- **Server tool**: nhà cung cấp định nghĩa và **họ** thực thi trong hạ tầng của họ, ví dụ web search, web fetch, code execution (sandbox chạy code). Bạn chỉ khai báo tool trong request; kết quả nằm ngay trong response. Khi vòng lặp phía server chạy quá lâu, response có `stop_reason = pause_turn`: gửi lại request (kèm response đó) để server làm tiếp.
- Ở giữa là các tool **do nhà cung cấp định nghĩa, client thực thi** (bash, text editor, memory): schema chuẩn có sẵn, model đã được huấn luyện dùng thành thạo, nhưng bạn tự chạy lệnh trong môi trường của bạn.

Hệ quả thực tế: tra cứu web cho agent không cần tự viết crawler; nhưng dữ liệu nội bộ của ShopNow luôn đi qua client tool do bạn kiểm soát.

### 3.7 Thiết kế tool cho agent (ACI)

Đội xây agent lập trình cho benchmark SWE-bench ở Anthropic kể rằng họ dành nhiều thời gian tối ưu tool hơn tối ưu prompt tổng thể. Các nguyên tắc rút ra từ kinh nghiệm của họ, áp vào ShopNow:

1. **Ít tool, tác động lớn; đừng bọc mọi endpoint.** Thay vì `list_orders`, `get_order_items`, `get_order_status`, `get_payment`, hãy có một `get_order` trả đủ những gì CSKH cần. Gộp việc nhiều bước thành một tool khi chúng luôn đi cùng nhau (ví dụ của Anthropic: một `schedule_event` tự tìm giờ trống và đặt lịch, thay vì `list_users` + `list_events` + `create_event`).
2. **Tên rõ, không trùng lặp, có tiền tố khi nhiều hệ thống.** `orders_get`, `orders_search`, `policy_search`: model ít nhầm giữa hai tool na ná nhau.
3. **Mô tả như hướng dẫn nhân viên mới**: làm gì, **khi nào dùng**, khi nào không, tham số định dạng thế nào (kèm ví dụ), quan hệ với tool khác.
4. **Tham số không mơ hồ**: `order_id` thay vì `id`; `amount_vnd` thay vì `amount`; enum cho tập giá trị hữu hạn.
5. **Trả về ngữ cảnh có ý nghĩa**: tên sản phẩm, trạng thái bằng chữ, ngày; bỏ UUID nội bộ, mã MIME, trường kỹ thuật. Nếu cần cả bản ngắn và bản chi tiết, cho tham số `response_format` (`concise`/`detailed`).
6. **Tiết kiệm token**: phân trang, lọc, cắt bớt với giá trị mặc định hợp lý; khi cắt, nói cho model biết và gợi ý cách thu hẹp. Claude Code mặc định giới hạn kết quả tool ở 25.000 token là một mốc tham khảo.
7. **Thông điệp lỗi có thể hành động** (mục 3.4).
8. **Poka-yoke**: thiết kế để khó dùng sai. Chấp nhận "#A1029", "a1029" và chuẩn hoá trong code; tool tạo hoàn tiền tự kiểm tra số tiền ≤ giá trị đơn; tool có tác dụng phụ là idempotent.
9. **Đo bằng eval**: tạo bộ tác vụ thật, chạy agent, đọc transcript xem model hiểu sai tool ở đâu, sửa mô tả, chạy lại.

Hệ quả thực tế: khi agent gọi sai tool, câu hỏi đầu tiên không phải "model có kém không" mà là "một lập trình viên mới đọc tên và mô tả này có hiểu đúng không".

### 3.8 Chi phí và bảo mật của tool use

**Chi phí**: mỗi vòng là một lần gọi model, gửi lại toàn bộ lịch sử (gồm định nghĩa tool và mọi kết quả tool trước đó). Một tác vụ 4 vòng với kết quả tool lớn có thể tốn gấp 5–10 lần một lần gọi đơn. Ba đòn bẩy: kết quả tool ngắn gọn, khuyến khích gọi song song để giảm số vòng, prompt caching cho phần đầu cố định.

**Bảo mật**: tham số trong `tool_use` là **dữ liệu do model sinh ra**, và model có thể bị nội dung trong ticket dẫn dắt (prompt injection). Quy tắc:

- **Phân quyền theo danh tính phiên làm việc, không theo tham số model gửi.** Khách đang đăng nhập là `customer-7`; tool `get_order` phải kiểm tra đơn thuộc `customer-7`, dù model gửi mã đơn nào. Nếu không, khách có thể viết "tra giúp đơn B2210" và đọc được đơn của người khác.
- **Kiểm tra mọi tham số** như input từ người dùng: kiểu, khoảng giá trị, định dạng.
- **Hành động khó đảo ngược cần người duyệt** hoặc giới hạn cứng (số tiền, số lần).
- **Giới hạn kết quả**: tool không trả dữ liệu nhạy cảm mà nghiệp vụ không cần (số thẻ, mật khẩu).

Bài 3.6 đi sâu về các lớp phòng thủ cho agent.

## 4. Sử dụng trong thực tế

Mục này dựng trợ lý tra cứu của ShopNow bằng Java: định nghĩa ba tool, tự viết vòng lặp, chạy song song, xử lý lỗi; rồi thiết kế lại một tool tệ, thêm tool có tác dụng phụ an toàn và so với Spring AI. Code nằm ở `labs/ai-agents`, gói `lab04` và `common`.

### 4.1 Định nghĩa tool bằng JSON Schema

SDK Java dựng tool bằng `Tool.builder()` với `Tool.InputSchema`. Lớp `ToolSpec` trong lab bọc builder đó cho gọn và bật `strict`:

```java
public Tool build() {
    Tool.InputSchema.Properties.Builder props = Tool.InputSchema.Properties.builder();
    properties.forEach((k, v) -> props.putAdditionalProperty(k, JsonValue.from(v)));
    return Tool.builder()
            .name(name)
            .description(description)
            .inputSchema(Tool.InputSchema.builder()
                    .properties(props.build())
                    .required(List.copyOf(properties.keySet()))                     // mọi tham số bắt buộc
                    .putAdditionalProperty("additionalProperties", JsonValue.from(false)) // điều kiện của strict
                    .build())
            .strict(true)
            .build();
}
```

Ba tool tra cứu của ShopNow khai báo bằng `ToolSpec`. Để ý mô tả nói **khi nào dùng**, và mô tả tham số có ví dụ:

```java
public static final Tool GET_ORDER = ToolSpec.named("get_order",
                "Tra thông tin một đơn hàng ShopNow: sản phẩm, giá trị, trạng thái, ngày hẹn giao, "
                        + "phương thức thanh toán. Dùng khi khách nhắc tới một mã đơn cụ thể.")
        .string("order_id", "Mã đơn, ví dụ A1029 (có hoặc không có dấu #)")
        .build();

public static final Tool SEARCH_POLICY = ToolSpec.named("search_policy",
                "Tìm trong chính sách chính thức của ShopNow (đổi trả, giao hàng, hoàn tiền, bảo hành). "
                        + "Luôn dùng trước khi trả lời khách về quyền lợi, thời hạn, phí. "
                        + "Trả về tối đa 2 mục liên quan nhất kèm mã mục để trích dẫn.")
        .string("query", "Từ khoá tiếng Việt ngắn, ví dụ 'giao trễ hoàn tiền' hoặc 'đổi trả tai nghe'")
        .build();
```

Quyết định thiết kế: chỉ một tham số mỗi tool (dễ đúng), mọi tham số bắt buộc (hợp với `strict`), mô tả `search_policy` ép một hành vi nghiệp vụ ("luôn dùng trước khi trả lời về quyền lợi") ngay tại nơi model đọc khi chọn tool. Kiểm chứng: in `GET_ORDER` ra JSON (`toString()`) và đọc như một lập trình viên mới.

### 4.2 Tự viết vòng lặp tool use

Vòng lặp của lab `ToolUseLoop` làm đúng các bước ở mục 3.2, có giới hạn số lượt:

```java
public String run(String userText) {
    MessageCreateParams.Builder conversation = MessageCreateParams.builder()
            .model(Llm.MODEL)
            .maxTokens(4096L)
            .system(SYSTEM)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
            .addUserMessage(userText);
    OrderTools.ALL.forEach(conversation::addTool);     // khai báo đủ tool từ đầu, không đổi giữa chừng

    for (int step = 1; step <= MAX_STEPS; step++) {
        Message response = Llm.client().messages().create(conversation.build());
        conversation.addMessage(response);              // nối NGUYÊN response (thinking + tool_use)

        if (!StopReason.TOOL_USE.equals(response.stopReason().orElse(null))) {
            return Llm.text(response);                  // end_turn (hoặc lý do khác: xem bài 2.4)
        }
        List<ToolUseBlock> calls = response.content().stream()
                .flatMap(block -> block.toolUse().stream())
                .toList();
        // mọi tool_result của một lượt nằm chung MỘT user message
        conversation.addUserMessageOfContentBlockParams(executeAll(calls));
    }
    throw new IllegalStateException("Vượt " + MAX_STEPS + " lượt mà model chưa trả lời xong");
}
```

Các điểm quyết định:

- **`addMessage(response)`** thay vì tự dựng lại tin nhắn assistant: giữ đúng mọi khối, kể cả thinking (mục 3.2).
- **`MAX_STEPS = 6`**: vòng lặp luôn có trần. Trợ lý tra cứu hiếm khi cần quá 3 vòng; chạm trần là tín hiệu tool hoặc prompt có vấn đề, không phải lý do tăng trần.
- **Effort thấp**: chọn tool tra cứu không cần suy luận sâu. Bài 2.4 dùng effort trung bình cho agent có hành động.
- System prompt yêu cầu trích mã mục chính sách và **không hứa số tiền hay thời điểm hoàn**, gắn hành vi nghiệp vụ vào prompt (bài 1.3).

### 4.3 Thực thi song song và xử lý lỗi

Khi model trả về nhiều `tool_use`, lab chạy chúng song song trên virtual thread và giữ đúng thứ tự:

```java
static List<ContentBlockParam> executeAll(List<ToolUseBlock> calls) {
    try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<ToolResultBlockParam>> futures = calls.stream()
                .map(call -> pool.submit(() -> execute(call)))
                .toList();
        return futures.stream().map(f -> ContentBlockParam.ofToolResult(join(f))).toList();
    }
}

static ToolResultBlockParam execute(ToolUseBlock call) {
    Map<String, Object> args = call._input().convert(new TypeReference<Map<String, Object>>() { });
    try {
        String output = OrderTools.call(call.name(), args == null ? Map.of() : args);
        return ToolResultBlockParam.builder().toolUseId(call.id()).content(output).build();
    } catch (IllegalArgumentException e) {
        // lỗi nghiệp vụ → is_error để model tự sửa; lỗi khác (bug, mất kết nối) để nổi lên
        return ToolResultBlockParam.builder().toolUseId(call.id()).content(e.getMessage()).isError(true).build();
    }
}
```

`_input()` trả về `JsonValue` thô; `convert(...)` chuyển thành `Map`. Khi tool nhiều tham số, chuyển thẳng thành record của bạn (`convert(RefundArgs.class)`) để có kiểu. Việc chỉ bắt `IllegalArgumentException` là chủ ý: các tool trong `OrderTools` dùng exception này cho lỗi nghiệp vụ có thông điệp hướng dẫn; mọi lỗi khác là lỗi hệ thống, phải nổi lên để được log và cảnh báo.

Kiểm chứng: chạy lab, ticket thứ hai hỏi đơn `A9999`. Log in dòng `lỗi: Không tìm thấy đơn 'A9999'...` và câu trả lời cuối đề nghị khách kiểm tra mã đơn thay vì bịa trạng thái.

### 4.4 Đọc trace của một lần chạy

Kết quả chạy ticket đầu (minh hoạ; mỗi lần chạy có thể khác):

```text
  -> get_order {order_id=A1029}
  -> get_shipment {order_id=A1029}
  -> search_policy {query=giao trễ hoàn tiền}
  [xong sau 2 lượt gọi model | 2 lần gọi | 3.412 token vào | 486 token ra | $0.0234]
Chào chị Lan, đơn A1029 (nồi chiên không dầu 5L) hẹn giao 11/11 hiện vẫn đang ở kho Bình Dương
do quá tải. Theo chính sách, đơn trễ từ 3 ngày làm việc trở lên được huỷ để hoàn tiền 100%
[giao-hang#giao-trễ]. ShopNow sẽ tạo yêu cầu huỷ và bộ phận hoàn tiền sẽ liên hệ chị...
```

Điều cần đọc trong trace: model gọi **ba tool song song trong một lượt** (tốt: 2 lượt thay vì 4); câu trả lời trích đúng mã mục chính sách có thật; không có số tiền hay thời điểm hoàn cụ thể. Nếu trace cho thấy model gọi `search_policy` ba lần với từ khoá na ná nhau, đó là dấu hiệu mô tả tool hoặc kết quả tìm kiếm cần sửa.

### 4.5 Thiết kế lại một tool tệ

Phiên bản đầu của ShopNow có tool `query_order_db` nhận câu SQL và trả về JSON thô của bảng `orders` và `order_events`:

| Tiêu chí | `query_order_db(sql)` | `get_order(order_id)` |
|---|---|---|
| Model phải biết | Lược đồ bảng, tên cột, cú pháp SQL | Mã đơn |
| Kết quả | JSON 4 KB, UUID, mã trạng thái số, timestamp epoch | Một dòng: sản phẩm, giá trị, trạng thái bằng chữ, ngày |
| Token kết quả | Khoảng 1.500 | Khoảng 60 |
| Rủi ro | Model đọc được mọi đơn, SQL tốn kém hoặc sai | Chỉ đọc đơn được phép, logic trong code |
| Lỗi hay gặp | Sai tên cột, quên `WHERE` | Sai mã đơn, có thông điệp hướng dẫn |

Đây là ví dụ điển hình của nguyên tắc "trả ngữ cảnh có ý nghĩa" và "poka-yoke": tool tốt chuyển phần khó (truy vấn, ghép bảng, đổi mã sang chữ, kiểm tra quyền) vào **code**, để model chỉ làm phần nó giỏi là hiểu yêu cầu và quyết định.

Tool trả về văn bản một dòng thay vì JSON vì model đọc văn bản tự nhiên tốt và tốn ít token. Khi kết quả có nhiều trường mà code phía sau cũng cần đọc, trả JSON gọn với tên trường rõ nghĩa là lựa chọn hợp lý.

### 4.6 Tool có tác dụng phụ: tạo yêu cầu hoàn tiền

Hành động là nơi tool use trở nên nguy hiểm. Lab dùng `ShopNowData.createRefundRequest` với ba lớp bảo vệ nằm trong **code**, không trong prompt:

```java
public static RefundRequest createRefundRequest(String orderId, long amountVnd, String reason) {
    Order o = order(orderId).orElseThrow(() ->
            new IllegalArgumentException("Không tìm thấy đơn " + orderId + ". Kiểm tra lại mã đơn."));
    if (amountVnd <= 0 || amountVnd > o.totalVnd()) {               // giới hạn cứng
        throw new IllegalArgumentException("Số tiền " + amountVnd + " không hợp lệ: phải trong khoảng 1.."
                + o.totalVnd() + " (giá trị đơn " + o.id() + ").");
    }
    return REFUNDS.computeIfAbsent(o.id(), id ->                     // idempotent theo mã đơn
            new RefundRequest("RF-" + id, id, amountVnd, reason, "CHO_DUYET"));  // chỉ tạo, không chi tiền
}
```

1. **Giới hạn cứng**: số tiền không vượt giá trị đơn, dù prompt nói gì.
2. **Idempotent**: model gọi lại cùng mã đơn (do retry hoặc lặp) không tạo yêu cầu thứ hai.
3. **Chỉ tạo yêu cầu chờ duyệt**: tiền chỉ chuyển khi nhân viên duyệt trên hệ thống hoàn tiền.

Trong service thật, thêm lớp thứ tư: kiểm tra đơn thuộc khách hàng của phiên hiện tại (`SecurityContext`), không tin `order_id` model gửi. Bài 2.4 nối tool này vào agent kèm cổng duyệt của người trước khi thực thi.

### 4.7 So với Spring AI

Spring AI cho phép khai báo tool bằng annotation trên method và tự chạy vòng lặp:

```java
public class SpringAiOrderTools {

    @Tool(description = "Tra thông tin một đơn hàng ShopNow theo mã đơn. Dùng khi khách nhắc tới mã đơn.")
    public String getOrder(@ToolParam(description = "Mã đơn, ví dụ A1029") String orderId) {
        return OrderTools.call("get_order", Map.of("order_id", orderId));
    }
}

String answer = chatClient.prompt()
        .user(ticketText)
        .tools(new SpringAiOrderTools())     // Spring AI chạy vòng tool_use → tool_result
        .call()
        .content();
```

Ít code hơn đáng kể. Cái giá: vòng lặp nằm trong framework, nên giới hạn số lượt, ngân sách, cổng duyệt, trace và cách xử lý lỗi phải tìm điểm mở rộng của framework (advisor, cấu hình tool execution) thay vì nằm thẳng trong code của bạn. Lời khuyên: tự viết vòng lặp ít nhất một lần (lab 04, lab 06) để biết framework đang làm gì; khi dùng framework, kiểm tra nó có giữ nguyên khối thinking và gom mọi `tool_result` vào một tin nhắn không.

### 4.8 Thực hành

**Lab 04** (gói `com.shopnow.ai.lab04`):

1. Chạy `ToolUseLoop`. Ghi lại số lượt gọi model, số tool gọi mỗi lượt, token và chi phí cho hai ticket.
2. Sửa mô tả `search_policy` thành "Tìm chính sách" (bỏ phần "khi nào dùng"). Chạy lại năm lần: model có còn tra chính sách trước khi nói về quyền lợi không?
3. Đổi `executeAll` thành gửi mỗi `tool_result` trong một tin nhắn riêng. Quan sát lỗi hoặc hành vi thay đổi; giải thích theo mục 3.3. Hoàn tác.
4. Thêm tool `calculate_business_days(from_date, to_date)` tính số ngày làm việc (bỏ thứ Bảy, Chủ nhật); sửa prompt để model dùng nó khi xét điều kiện "trễ từ 3 ngày làm việc". Kiểm tra model gọi tool thay vì tự đếm.
5. Thêm kiểm tra quyền: `ToolUseLoop` nhận `customerName` của phiên; `get_order` trả lỗi nếu đơn không thuộc khách đó. Thử ticket "tra giúp tôi đơn B2210" với phiên của "Nguyễn Thị Lan".

**Hoàn thành khi:** vòng lặp của bạn giữ nguyên response, gom kết quả đúng cách, có trần số lượt; mọi tool có mô tả nói khi nào dùng, lỗi có hướng dẫn sửa; và bạn chặn được việc đọc đơn của người khác bằng code.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây xuất hiện ở hầu hết lần đầu triển khai tool use.

### 5.1 Lỗi 400 vì lịch sử tool sai cấu trúc

**Triệu chứng:** lượt thứ hai luôn lỗi 400, thông điệp nhắc tới `tool_use_id` không khớp hoặc thiếu khối thinking.

**Nguyên nhân:** code chỉ nối phần text của response vào lịch sử (mất khối `tool_use`), quên trả `tool_result` cho một trong nhiều `tool_use`, hoặc tự dựng lại tin nhắn assistant mà bỏ khối thinking.

**Cách phát hiện:** log JSON của request lỗi; đếm số `tool_use` trong lượt trước và số `tool_result` trong lượt này.

**Cách sửa:** `addMessage(response)` để nối nguyên response; mỗi `tool_use` đúng một `tool_result`, cùng một tin nhắn; viết unit test cho hàm dựng lịch sử.

### 5.2 Kết quả tool làm phình context và hoá đơn

**Triệu chứng:** chi phí mỗi ticket tăng gấp 6 sau khi thêm tool "lịch sử đơn hàng"; câu trả lời chậm và đôi khi bỏ sót thông tin quan trọng.

**Nguyên nhân:** tool trả toàn bộ 200 đơn của khách dạng JSON đầy đủ; kết quả nằm lại trong lịch sử và được gửi lại ở mọi lượt sau.

**Cách phát hiện:** đo kích thước (token) kết quả từng tool; phân phối token theo lượt.

**Cách sửa:** phân trang và lọc mặc định (10 đơn gần nhất), trả trường cần thiết, tham số `response_format`; cắt kết quả quá lớn kèm thông báo "đã cắt, hãy lọc theo ngày".

### 5.3 Model bịa tham số

**Triệu chứng:** model gọi `get_order(order_id = "A1028")` cho ticket không có mã đơn nào; hoặc gửi số tiền hoàn bằng toàn bộ giá trị đơn cộng phí "bồi thường".

**Nguyên nhân:** prompt không nói phải làm gì khi thiếu thông tin; tool không kiểm tra nghiệp vụ.

**Cách phát hiện:** so sánh tham số tool với nội dung ticket (mã đơn có xuất hiện trong ticket không); log tỉ lệ `is_error` theo tool.

**Cách sửa:** prompt "nếu không có mã đơn, hỏi lại khách"; tool kiểm tra và trả lỗi hướng dẫn; giới hạn cứng trong code cho mọi giá trị có hậu quả.

### 5.4 Tin tham số của model để phân quyền

**Triệu chứng:** khách A đọc được địa chỉ và số điện thoại trong đơn của khách B bằng cách hỏi trợ lý về mã đơn của B.

**Nguyên nhân:** tool `get_order` tra theo `order_id` model gửi mà không kiểm tra chủ sở hữu; model chỉ đơn giản làm theo yêu cầu trong ticket.

**Cách phát hiện:** kiểm thử bảo mật với ticket chứa mã đơn của người khác; audit log so khớp chủ đơn với người hỏi.

**Cách sửa:** truyền danh tính phiên (customerId từ token đăng nhập) vào lớp thực thi tool, không qua model; mọi tool kiểm tra quyền như một API công khai.

:::pitfall Model không phải ranh giới bảo mật
Mọi kiểm tra quyền phải nằm trong code thực thi tool. Prompt "chỉ tra đơn của khách hiện tại" có thể bị vượt qua bằng một câu khéo léo trong ticket. Hãy thiết kế như thể kẻ tấn công điều khiển được mọi tham số model gửi.
:::

### 5.5 Vòng lặp không có điểm dừng

**Triệu chứng:** một ticket gọi `search_policy` 40 lần với từ khoá thay đổi chút ít, tốn vài đô la và vài phút.

**Nguyên nhân:** tool không bao giờ trả về thứ model cần (từ khoá không khớp tài liệu), model cố gắng mãi; vòng lặp không có trần.

**Cách phát hiện:** metric số lượt mỗi tác vụ; cảnh báo khi vượt ngưỡng; phát hiện lời gọi lặp lại gần giống nhau.

**Cách sửa:** trần số lượt và ngân sách (bài 2.4); thông điệp "không tìm thấy" gợi ý cách khác hoặc bảo model dừng và chuyển nhân viên; cải thiện chất lượng tìm kiếm (bài 2.3).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp chọn giữa tool use và các cách khác, và giữa tự viết vòng lặp với dùng framework.

**Cách đưa dữ liệu/hành động tới model:**

| Cách | Số lần gọi model | Linh hoạt | Kiểm soát | Dùng khi |
|---|---|---|---|---|
| Code nạp trước | 1 | Thấp | Cao nhất | Dữ liệu cần thiết biết trước |
| Tool use | 2+ | Cao | Cao (code gác cổng) | Dữ liệu phụ thuộc nội dung, cần hành động |
| Server tool (web search...) | 1 (vòng lặp phía server) | Cao | Thấp hơn (chạy ở nhà cung cấp) | Dữ liệu công khai trên web, chạy code trong sandbox |
| MCP (bài 2.6) | Như tool use | Cao | Cao | Muốn dùng lại cùng bộ tool cho nhiều ứng dụng, nhiều host |

**Tự viết vòng lặp hay dùng framework/tool runner:** tự viết khi cần kiểm soát từng bước (ngân sách, duyệt, trace, xử lý lỗi riêng) hoặc khi học; dùng tool runner của SDK hoặc framework khi vòng lặp chuẩn là đủ và điểm mở rộng của nó đáp ứng được yêu cầu kiểm soát.

| Quyết định | Khi nào |
|---|---|
| **Dùng** tool use | Cần dữ liệu sống hoặc hành động, model cần quyết định tra gì |
| **Cân nhắc** | Tool có tác dụng phụ: chỉ khi có giới hạn cứng, idempotent, người duyệt |
| **Không dùng** | Luồng cố định (code nạp trước rẻ hơn); hành động không đảo ngược được mà thiếu kiểm soát; yêu cầu độ trễ cực thấp |

## 7. Vận hành production

Mục này liệt kê những gì cần quan sát khi tool use chạy thật.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Số lượt gọi model mỗi tác vụ (p50, p95) | Chi phí, độ trễ, dấu hiệu lặp | p95 > 5 lượt: xem transcript |
| Số lời gọi và tỉ lệ `is_error` theo tool | Tool nào khó dùng hoặc hay lỗi | `is_error` > 10%: sửa mô tả hoặc tool |
| Độ trễ từng tool | Tool chậm kéo cả vòng | p95 > 1 giây với tool tra cứu |
| Token kết quả tool | Context phình | Kết quả > 5.000 token |
| Lời gọi bị chặn (quyền, giới hạn) | Dấu hiệu tấn công hoặc lỗi prompt | Bất kỳ tăng đột biến nào |

Checklist trước khi bật:

- Mỗi tool: mô tả nói khi nào dùng, tham số có ví dụ, lỗi có hướng dẫn, kết quả giới hạn kích thước.
- Phân quyền theo phiên trong code; tool có tác dụng phụ idempotent, có giới hạn cứng, có duyệt.
- Vòng lặp có trần số lượt; log trace (tool, tham số đã che dữ liệu nhạy cảm, kết quả rút gọn, `is_error`).
- Bộ eval gồm tác vụ cần tool, tác vụ không cần tool, và tác vụ có chèn lệnh.

## 8. Góc phỏng vấn

Câu hỏi về tool use thường kiểm tra bạn có hiểu ai thực thi và ai chịu trách nhiệm an toàn.

:::interview "Function calling / tool use hoạt động thế nào? Model có tự gọi API không?"
**Trả lời tốt:** không. Bạn khai báo tool bằng tên, mô tả và JSON Schema. Khi cần, model dừng với `stop_reason = tool_use` và trả về khối `tool_use` có `id`, tên tool và tham số. Code của bạn quyết định có chạy không, kiểm tra tham số và quyền, chạy hàm, rồi gửi `tool_result` gắn `tool_use_id`. Model đọc kết quả và tiếp tục cho tới `end_turn`. Lưu ý kỹ thuật: nối nguyên response vào lịch sử (gồm khối thinking), mọi `tool_result` của một lượt nằm chung một tin nhắn, lỗi nghiệp vụ trả về với `is_error` và thông điệp hướng dẫn, vòng lặp có trần. `strict` bảo đảm tham số khớp schema nhưng không bảo đảm giá trị đúng. Tool phía server như web search do nhà cung cấp chạy.

**Bị trừ điểm:** "model gọi API trực tiếp"; tin tham số của model để phân quyền; không nhắc giới hạn vòng lặp và xử lý lỗi.
:::

:::interview "Bạn thiết kế tool cho agent thế nào để nó dùng đúng?"
**Trả lời tốt:** ít tool có tác động lớn thay vì bọc mọi endpoint; tên rõ, có tiền tố theo hệ thống, không chồng lấn; mô tả như hướng dẫn nhân viên mới, nói khi nào dùng; tham số không mơ hồ, enum cho tập hữu hạn; kết quả có ý nghĩa (tên, trạng thái bằng chữ), ngắn, có phân trang và cắt bớt; lỗi có hướng dẫn sửa; poka-yoke: chuẩn hoá input, giới hạn cứng, idempotent cho tool có tác dụng phụ. Cuối cùng đo bằng eval và đọc transcript để biết model hiểu sai tool ở đâu.

**Bị trừ điểm:** cho model một tool chạy SQL tuỳ ý; trả JSON thô của database; không có cách đo chất lượng tool.
:::

## Key takeaways

- Model chỉ đề xuất lời gọi tool; code của bạn kiểm tra, phân quyền, thực thi và là ranh giới bảo mật thật sự.
- Nối nguyên response vào lịch sử, mọi tool_result của một lượt chung một tin nhắn, mỗi tool_use đúng một tool_result.
- Lỗi nghiệp vụ trả về is_error kèm hướng dẫn sửa; vòng lặp luôn có trần số lượt.
- Thiết kế tool là thiết kế prompt: ít tool, mô tả khi nào dùng, kết quả ngắn có ý nghĩa, poka-yoke.
- Tool có tác dụng phụ cần giới hạn cứng trong code, idempotent và người duyệt; phân quyền theo phiên, không theo tham số.
