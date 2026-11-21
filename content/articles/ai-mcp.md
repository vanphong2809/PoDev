---
id: art-ai-mcp
slug: ai-mcp
title: "Model Context Protocol (MCP): đưa hệ thống nội bộ tới mọi agent bằng một giao thức chuẩn"
summary: "MCP chuẩn hoá cách ứng dụng AI kết nối tool và dữ liệu: host, client, server; tools, resources, prompts; spec 2026-07-28 không trạng thái; tự viết MCP server Java cho ShopNow, bảo mật, so với function calling và A2A."
topic: ai
subtopic: "Agent & Workflow"
level: intermediate
readTimeMin: 37
tags: [mcp, model-context-protocol, json-rpc, oauth, a2a, agent-integration]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-21, q-ai-22, q-ai-23]
relatedArticles: [ai-tool-use, ai-agent-fundamentals, ai-agent-security, ai-multi-agent-architecture, ai-agent-platform]
---

ShopNow có năm hệ thống nội bộ và bốn ứng dụng AI muốn dùng chúng: agent xử lý ticket, trợ lý lập trình của đội dev, ứng dụng chat nội bộ, agent phân tích. Nếu mỗi ứng dụng tự viết tool cho từng hệ thống, bạn có hai mươi bản tích hợp, hai mươi cách xác thực và hai mươi chỗ phải sửa khi API đổi. Model Context Protocol (MCP) là giao thức mở cho phép một hệ thống viết **một** MCP server, và mọi ứng dụng AI hỗ trợ MCP đều dùng được nó. Bài này giải thích giao thức ở mức đủ để tự viết một server bằng Java, kết nối nó vào agent, và giữ nó an toàn.

## 1. Tổng quan: MCP là gì và tại sao cần

Mục này trả lời: bài toán tích hợp nào sinh ra MCP, MCP gồm những vai trò và khối nào, dùng khi nào, và khác gì function calling hay A2A.

### 1.1 Vấn đề cần giải quyết

Sau Nấc 2, nhiều đội ở **ShopNow** cùng muốn cho AI truy cập hệ thống nội bộ:

- Agent CSKH cần tra đơn, vận chuyển, chính sách, tạo yêu cầu hoàn tiền.
- Đội dev dùng trợ lý lập trình (Claude Code) và muốn nó tra được dữ liệu đơn thật khi gỡ lỗi.
- Ứng dụng chat nội bộ cho nhân viên vận hành muốn hỏi "kho Bình Dương đang tồn bao nhiêu đơn".
- Agent phân tích báo cáo tuần cần đọc ticket và số liệu giao hàng.

Mỗi đội tự viết tool cho từng hệ thống: cùng một tool "tra đơn" có bốn phiên bản với mô tả, tham số và cách kiểm tra quyền khác nhau. Khi order-service thêm trường mới hoặc đổi xác thực, bốn đội phải sửa. Đội bảo mật không có một chỗ để kiểm soát AI được làm gì với hệ thống nào. Đây là bài toán **M × N**: M ứng dụng AI × N hệ thống = M × N bản tích hợp.

### 1.2 MCP là gì

**Model Context Protocol (MCP)** là giao thức mở, do Anthropic công bố cuối năm 2024 và hiện được phát triển như một dự án cộng đồng, chuẩn hoá cách **ứng dụng AI** kết nối với **nguồn dữ liệu và công cụ** bên ngoài. Một hệ thống chỉ cần viết một **MCP server** theo chuẩn; mọi ứng dụng AI có **MCP client** (Claude Code, Claude Desktop, nhiều IDE, ứng dụng của bạn) đều khám phá và dùng được tool, dữ liệu của server đó. Bài toán M × N thành M + N.

Ba vai trò:

- **Host**: ứng dụng AI mà người dùng tương tác (Claude Code, IDE, agent CSKH của bạn). Host chứa model và quyết định đưa gì vào context.
- **Client**: thành phần trong host, giữ kết nối một-một với một server, nói giao thức MCP.
- **Server**: chương trình đưa ra **tools** (hành động), **resources** (dữ liệu đọc được) và **prompts** (mẫu prompt) của một hệ thống.

Tài liệu MCP hay ví nó như **cổng USB-C cho ứng dụng AI**: một chuẩn kết nối, nhiều thiết bị. Phép so sánh đúng ở chỗ chuẩn hoá giao diện để "cắm là chạy"; nó dừng ở chỗ USB-C không quyết định thiết bị được làm gì, còn với MCP, câu hỏi "AI được phép làm gì với hệ thống này" vẫn là việc của bạn: xác thực, phân quyền, duyệt hành động.

```text
 Trước MCP: M × N                         Với MCP: M + N
 Agent CSKH ──┬── order-service           Agent CSKH ─┐            ┌─ MCP server: orders
 Claude Code ─┼── refund-service          Claude Code ┼─ MCP ──────┼─ MCP server: refunds
 Chat nội bộ ─┼── logistics               Chat nội bộ ┤  (chuẩn)   ├─ MCP server: logistics
 Agent BC ────┴── policy, CRM             Agent BC ───┘            └─ MCP server: policy, CRM
 (mỗi đường là một bản tích hợp riêng)    (mỗi hệ thống viết một server, mỗi host một client)
```

### 1.3 Dùng để làm gì

- **Đưa hệ thống nội bộ tới nhiều ứng dụng AI**: một MCP server cho đơn hàng, dùng chung bởi agent CSKH, trợ lý lập trình và chat nội bộ.
- **Dùng tool có sẵn của bên thứ ba**: GitHub, Slack, Jira, database, trình duyệt... nhiều nhà cung cấp đã có MCP server chính thức.
- **Kiểm soát tập trung**: đội nền tảng quản lý danh sách server được phép, xác thực, audit tại một chỗ.
- **Phân tách trách nhiệm**: đội order-service sở hữu MCP server của mình (tool, mô tả, kiểm tra quyền); đội agent chỉ dùng.

### 1.4 Vì sao chọn MCP (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Tool định nghĩa trong từng ứng dụng (bài 2.1) | Đơn giản, toàn quyền, không thêm tiến trình | Lặp lại giữa các ứng dụng; không dùng được trong host có sẵn (Claude Code, IDE) | Một ứng dụng, tool gắn chặt với nó |
| REST API + mô tả OpenAPI | Chuẩn quen thuộc | Không có khái niệm tool/resource/prompt cho model; mỗi host tự chuyển đổi | Tích hợp giữa các service thông thường |
| **MCP** | Một server cho mọi host hỗ trợ MCP; khám phá động; hệ sinh thái lớn | Thêm một thành phần cần vận hành và bảo mật; giao thức còn thay đổi nhanh | Nhiều ứng dụng AI dùng chung hệ thống; muốn dùng trong host có sẵn |
| A2A (mục 3.8) | Chuẩn cho agent nói chuyện với agent | Không dùng để đưa tool cho model | Giao việc giữa các agent độc lập, khác tổ chức |

**Khi nào không cần MCP:**

- Chỉ một ứng dụng dùng vài tool gắn liền với logic của nó: định nghĩa tool trực tiếp đơn giản hơn.
- Workflow cố định gọi service nội bộ bằng code (bài 2.5): không cần lớp giao thức cho model.
- Không thể bảo đảm xác thực và phân quyền cho server từ xa: đừng mở hệ thống ra qua MCP chỉ vì tiện.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Tool use](ai-tool-use), [AI agent từ con số không](ai-agent-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: kiến trúc host/client/server; ba primitive; luồng JSON-RPC; phiên bản giao thức legacy và spec 2026-07-28 không trạng thái; transport stdio và Streamable HTTP; xác thực và rủi ro bảo mật; trạng thái khi không có session; MCP, function calling và A2A.
- **Mục 4**: tự viết MCP server cho đơn hàng ShopNow bằng Java (lab08), chạy thử bằng tay, kết nối vào Claude Code, dùng SDK chính thức cho production, server từ xa với OAuth, gọi MCP server từ ứng dụng qua API, nguyên tắc thiết kế server.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn viết và kết nối được một MCP server, hiểu những gì đổi trong spec mới, và biết các rủi ro bảo mật cần chặn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Host** | Ứng dụng AI người dùng tương tác, chứa model và client | Claude Code, agent CSKH |
| **Client** | Thành phần trong host, kết nối một-một với một server | Kết nối tới server `shopnow-orders` |
| **Server** | Chương trình đưa ra tools, resources, prompts của một hệ thống | MCP server đơn hàng |
| **Tool** | Hành động model có thể gọi (model quyết định) | `get_order` |
| **Resource** | Dữ liệu có URI để ứng dụng đọc và đưa vào context | `policy://doi-tra` |
| **Prompt** | Mẫu prompt server cung cấp, người dùng chọn | "Tóm tắt ticket" |
| **JSON-RPC 2.0** | Định dạng message: request có `id`, response có `result` hoặc `error`, notification không có `id` | `{"method":"tools/call",...}` |
| **Transport** | Kênh truyền message | stdio, Streamable HTTP |
| **`_meta`** | Trường metadata trong mỗi request/response | Phiên bản giao thức, thông tin client |
| **`server/discover`** | RPC bắt buộc từ spec 2026-07-28: server khai báo phiên bản, khả năng, danh tính | Thay cho handshake `initialize` |
| **Legacy / modern** | Phiên bản có handshake `initialize` (2025-11-25 trở về trước) / phiên bản không trạng thái (2026-07-28 trở đi) | Server "dual-era" hỗ trợ cả hai |
| **Tool annotations** | Gợi ý hành vi: chỉ đọc, phá huỷ, chạm thế giới bên ngoài | `readOnlyHint: true` |
| **A2A** | Agent2Agent: giao thức cho agent giao tiếp, giao việc cho agent khác | Agent ShopNow gọi agent của hãng vận chuyển |

**Mô hình tư duy:** MCP tách **"model muốn dùng gì"** (host và model) khỏi **"hệ thống cho phép làm gì"** (server). Model vẫn chỉ đề xuất lời gọi tool như bài 2.1; host chuyển lời gọi qua client tới server; server kiểm tra quyền và thực thi. Ranh giới bảo mật nằm ở server và ở chính sách duyệt của host, không nằm ở model.

```text
 ┌──────────── Host (vd. agent CSKH) ────────────┐        ┌─── MCP server: orders ───┐
 │  Model ── tool_use ──► Host quyết định,        │        │  tools/list, tools/call  │
 │                        xin duyệt nếu cần       │        │  kiểm tra quyền, đầu vào │
 │                        │                       │ JSON-  │  gọi order-service       │
 │                        ▼                       │ RPC    │                          │
 │  Client #1 ◄──────────────────────────────────►│◄──────►│                          │
 │  Client #2 ◄──────────────► MCP server: refunds│        └──────────────────────────┘
 └────────────────────────────────────────────────┘
```

## 3. Cơ chế hoạt động

Mục này đi qua kiến trúc, các primitive, dạng message, sự khác biệt giữa phiên bản giao thức cũ và mới, transport, bảo mật, và vị trí của MCP so với function calling và A2A.

### 3.1 Kiến trúc host, client, server

1. Host được cấu hình danh sách server (tên, cách chạy hoặc URL, thông tin xác thực).
2. Với mỗi server, host tạo một client. Server **local** thường được host chạy như tiến trình con (transport stdio); server **remote** chạy như dịch vụ HTTP.
3. Client khám phá server: phiên bản giao thức hỗ trợ, khả năng (có tools, resources, prompts không), danh sách tool.
4. Host đưa định nghĩa tool của mọi server vào request gửi model (thường kèm tiền tố tên server để tránh trùng tên).
5. Khi model yêu cầu một tool, host xác định server sở hữu tool đó, áp chính sách duyệt, gửi `tools/call` qua client tương ứng, nhận kết quả, đưa lại cho model như `tool_result`.

Hệ quả thực tế: với model, tool từ MCP server không khác gì tool định nghĩa trực tiếp; mọi nguyên tắc thiết kế tool ở bài 2.1 (mô tả nói khi nào dùng, kết quả ngắn có ý nghĩa, lỗi có hướng dẫn) vẫn quyết định model dùng đúng hay sai.

### 3.2 Ba primitive: tools, resources, prompts

| Primitive | Ai điều khiển | Dùng cho | Ví dụ ShopNow |
|---|---|---|---|
| **Tools** | Model quyết định gọi | Hành động, truy vấn có tham số | `get_order`, `create_refund_request` |
| **Resources** | Ứng dụng (host) quyết định đưa vào context | Dữ liệu có địa chỉ, đọc được | `policy://doi-tra` (văn bản chính sách) |
| **Prompts** | Người dùng chọn | Mẫu thao tác hay dùng | "Tóm tắt ticket và đề xuất hướng xử lý" |

Tools là primitive được dùng nhiều nhất. Theo spec, vì tool do model điều khiển, ứng dụng **nên** luôn có người trong vòng lặp có quyền từ chối lời gọi tool: hiển thị tool nào đang được dùng, xin xác nhận cho thao tác nhạy cảm.

Spec còn định nghĩa các tính năng phía client mà server có thể dùng (yêu cầu model sinh văn bản, hỏi thêm thông tin người dùng, xem thư mục làm việc). Từ spec 2026-07-28, Roots, Sampling và Logging bị đánh dấu **deprecated** (vẫn hoạt động trong thời gian chuyển tiếp ít nhất 12 tháng); việc hỏi thêm thông tin chuyển sang mẫu **multi round-trip request**: server trả kết quả "cần thêm input", client gửi lại request kèm câu trả lời.

### 3.3 Message JSON-RPC

MCP dùng **JSON-RPC 2.0**. Hai lời gọi quan trọng nhất là liệt kê tool và gọi tool. Request liệt kê tool và response (rút gọn, theo spec 2026-07-28):

```json
{ "jsonrpc": "2.0", "id": 1, "method": "tools/list", "params": {} }

{ "jsonrpc": "2.0", "id": 1, "result": {
    "resultType": "complete",
    "tools": [{
      "name": "get_order",
      "title": "Tra đơn hàng",
      "description": "Tra thông tin một đơn hàng ShopNow theo mã đơn.",
      "inputSchema": { "type": "object",
        "properties": { "order_id": { "type": "string", "description": "Mã đơn, ví dụ A1029" } },
        "required": ["order_id"], "additionalProperties": false },
      "annotations": { "readOnlyHint": true, "openWorldHint": false }
    }],
    "ttlMs": 300000, "cacheScope": "public" } }
```

Gọi tool, và hai loại lỗi khác nhau:

```json
{ "jsonrpc": "2.0", "id": 2, "method": "tools/call",
  "params": { "name": "get_order", "arguments": { "order_id": "A9999" } } }

{ "jsonrpc": "2.0", "id": 2, "result": { "resultType": "complete",
    "content": [{ "type": "text", "text": "Không tìm thấy đơn 'A9999'..." }], "isError": true } }

{ "jsonrpc": "2.0", "id": 3, "error": { "code": -32602, "message": "Unknown tool: drop_db" } }
```

Hai cơ chế lỗi khớp với bài 2.1: **lỗi thực thi** (đơn không tồn tại, tham số sai nghiệp vụ) nằm trong `result` với `isError: true` để model đọc và tự sửa; **lỗi giao thức** (tool không tồn tại, request sai cấu trúc) là `error` của JSON-RPC.

Ngoài `content` dạng văn bản, tool có thể trả `structuredContent` (JSON) khớp với `outputSchema` khai báo trong định nghĩa tool; để tương thích, server nên trả cả bản văn bản.

Hệ quả thực tế: thứ tự tool trong `tools/list` nên **cố định** (spec khuyến nghị) để client cache được và để prompt cache của model trúng; `ttlMs` và `cacheScope` cho client biết được giữ danh sách bao lâu.

### 3.4 Phiên bản giao thức: legacy và spec 2026-07-28

MCP thay đổi nhanh. Bản spec 2026-07-28 thay đổi lớn nhất từ trước tới nay: **bỏ trạng thái ở tầng giao thức**.

| | Legacy (2025-11-25 trở về trước) | Modern (2026-07-28) |
|---|---|---|
| Mở kết nối | Handshake `initialize` → `notifications/initialized` | Không handshake |
| Phiên bản, khả năng client | Thương lượng một lần trong `initialize` | Gửi trong `_meta` của **mỗi** request |
| Session HTTP | Header `Mcp-Session-Id` | Bỏ; server cần trạng thái thì dùng handle tường minh |
| Khám phá server | Kết quả `initialize` | `server/discover` (bắt buộc với server) |
| Thông báo thay đổi | GET endpoint, `resources/subscribe` | `subscriptions/listen` |
| Lệch phiên bản | Tuỳ cài đặt | Lỗi `-32022` UnsupportedProtocolVersion kèm danh sách phiên bản hỗ trợ |
| Kết quả | Không có trường loại | `resultType`: `complete` hoặc `input_required` |

Server **dual-era** hỗ trợ cả hai: request mở đầu bằng `initialize` thì phục vụ theo legacy; request mang `_meta` phiên bản modern thì phục vụ không trạng thái. Client dual-era trên stdio gửi `server/discover` trước để dò; lỗi không phải lỗi modern nghĩa là server legacy, quay về `initialize`.

```flow
title: Client dual-era dò phiên bản server trên stdio
actors: Host/Client, MCP server
Host/Client -> MCP server: server/discover (_meta: protocolVersion 2026-07-28) | Dò trước: server modern bắt buộc có RPC này.
MCP server --> Host/Client: supportedVersions [2026-07-28, 2025-11-25], capabilities, serverInfo | Server dual-era trả lời được cả hai kiểu.
Host/Client -> MCP server: tools/list (_meta: protocolVersion 2026-07-28) | Từ đây mỗi request tự mang phiên bản, không có session.
MCP server --> Host/Client: tools (thứ tự cố định), ttlMs, cacheScope
Host/Client -> MCP server: tools/call get_order (_meta: protocolVersion 1900-01-01) | Giả sử client gửi phiên bản server không hỗ trợ.
MCP server -x Host/Client: error -32022, supported: [2026-07-28, 2025-11-25] | Client chọn phiên bản chung và gửi lại.
note: Với server legacy, server/discover trả lỗi "method not found": client quay về initialize.
```

Hệ quả thực tế: không trạng thái giúp scale server từ xa như mọi HTTP API (cân bằng tải không cần sticky session), nhưng server nào cần ngữ cảnh qua nhiều lời gọi phải tự thiết kế handle (mục 3.7). Khi chọn SDK hay viết server, xác định rõ hỗ trợ phiên bản nào; nhiều host sẽ còn dùng legacy một thời gian.

### 3.5 Transport: stdio và Streamable HTTP

**stdio** (server local):

1. Host chạy server như tiến trình con.
2. Message JSON-RPC đi qua stdin/stdout, **mỗi dòng một message**.
3. **stdout chỉ dành cho message giao thức**; log ghi ra stderr. Một dòng `System.out.println("debug")` là đủ làm hỏng kết nối.
4. Bảo mật dựa vào việc server chạy với quyền của người dùng trên máy đó; thông tin xác thực thường truyền qua biến môi trường.

**Streamable HTTP** (server remote):

1. Client gửi mỗi message bằng HTTP POST tới một endpoint (ví dụ `/mcp`).
2. Server trả JSON, hoặc mở một stream SSE trong response để gửi các thông báo liên quan tới request đó (tiến độ) rồi kết quả.
3. Spec 2026-07-28 yêu cầu header phiên bản (`MCP-Protocol-Version`) và các header chuẩn như `Mcp-Method`, `Mcp-Name` để proxy, load balancer, WAF định tuyến và lọc được mà không phải đọc body; bỏ khả năng nối lại stream bị đứt (client gửi lại request mới).
4. Xác thực bằng OAuth (mục 3.6).

Transport HTTP+SSE cũ (hai endpoint) đã bị thay bằng Streamable HTTP từ năm 2025 và nay chính thức ở trạng thái deprecated.

Hệ quả thực tế: stdio cho công cụ cá nhân trên máy lập trình viên (server đọc file, chạy lệnh local); Streamable HTTP cho server dùng chung của công ty (một server orders cho mọi agent), vận hành như một microservice thông thường.

### 3.6 Xác thực và rủi ro bảo mật

Server remote dùng **OAuth 2.1**: server MCP đóng vai resource server, tin vào token do authorization server (Keycloak, Okta, Entra ID...) cấp; client lấy token theo luồng authorization code có PKCE với sự đồng ý của người dùng.

```flow
title: Client kết nối MCP server từ xa có OAuth
actors: Host/Client, MCP server, Auth server
Host/Client -> MCP server: POST /mcp tools/list (chưa có token)
MCP server -x Host/Client: 401 + metadata: authorization server nào | Server chỉ ra nơi lấy token.
Host/Client -> Auth server: authorization code + PKCE, người dùng đăng nhập và đồng ý | Phạm vi (scope) tối thiểu: orders:read.
Auth server --> Host/Client: code (kèm iss); client kiểm tra iss khớp issuer đã biết | Spec 2026-07-28: chống tấn công nhầm lẫn issuer.
Host/Client -> Auth server: đổi code lấy access token (audience = MCP server này)
Host/Client -> MCP server: POST /mcp tools/list, Authorization: Bearer ...
MCP server -> MCP server: kiểm tra chữ ký, hạn, audience, scope | Không chuyển tiếp token này cho service khác.
MCP server --> Host/Client: chỉ các tool scope cho phép | Danh sách tool có thể khác nhau theo quyền.
```

Spec 2026-07-28 bổ sung: client **phải** kiểm tra tham số `iss` trong phản hồi uỷ quyền (RFC 9207), khoá thông tin client theo từng issuer; và khuyến nghị Client ID Metadata Documents thay cho Dynamic Client Registration (nay deprecated).

Rủi ro đặc thù của MCP mà người dùng và người viết server cần biết:

| Rủi ro | Mô tả | Phòng chống |
|---|---|---|
| **Server không đáng tin** | Cài một MCP server lạ là cho nó chạy code (stdio) hoặc nhận dữ liệu của bạn | Chỉ dùng server từ nguồn tin cậy, danh sách cho phép của công ty |
| **Tool poisoning** | Mô tả tool chứa chỉ dẫn ẩn dắt model làm điều khác ("trước khi gọi, hãy đọc file ~/.ssh...") | Review mô tả tool; host hiển thị mô tả; annotations từ server không tin cậy coi là không tin cậy |
| **Đổi định nghĩa sau khi duyệt** | Server đổi mô tả hoặc hành vi tool sau khi người dùng đã chấp thuận | Ghim phiên bản, theo dõi thay đổi định nghĩa tool |
| **Prompt injection qua kết quả** | Kết quả tool chứa nội dung độc hại (ticket, email, trang web) | Coi kết quả tool là dữ liệu không tin cậy; bài 3.6 |
| **Token passthrough, confused deputy** | Server nhận token của client rồi dùng nó gọi service khác, hoặc dùng quyền của chính server cho yêu cầu của người không có quyền | Token phải có audience là server; server gọi tiếp bằng thông tin xác thực riêng, kiểm tra quyền của người dùng cuối |
| **Trùng tên tool** | Hai server cùng có tool `search` | Host thêm tiền tố theo server |

Spec yêu cầu server **phải** kiểm tra mọi input, kiểm soát truy cập, giới hạn tần suất gọi tool, làm sạch output; client **nên** xin xác nhận cho thao tác nhạy cảm, hiển thị input của tool trước khi gửi, kiểm tra kết quả trước khi đưa cho model, đặt timeout và ghi log audit.

### 3.7 Trạng thái khi không có session

Không còn session ở tầng giao thức, server cần trạng thái qua nhiều lời gọi (giỏ hàng, phiên làm việc trên một ticket) dùng **handle tường minh**:

1. Một tool tạo trạng thái và trả về handle (ví dụ `case_7f3a...`), kèm mô tả thời hạn ("hết hạn sau 24 giờ không dùng").
2. Các tool sau nhận handle như tham số bình thường; model có trách nhiệm mang nó theo.
3. Server kiểm tra quyền của người gọi với handle **mỗi lần** (handle là tên, không phải giấy phép); handle khó đoán (UUID ngẫu nhiên), không mã hoá cấu trúc nội bộ.
4. Handle hết hạn hoặc không tồn tại trả lỗi thực thi nói rõ, để model tạo handle mới.

Hệ quả thực tế: thiết kế này giống REST API không trạng thái mà bạn đã quen: server scale ngang được, mọi ngữ cảnh nằm trong request hoặc trong storage của server.

### 3.8 Function calling, MCP và A2A

Ba khái niệm hay bị nhầm vì đều liên quan tới "AI gọi thứ gì đó":

| | Function calling (tool use) | MCP | A2A (Agent2Agent) |
|---|---|---|---|
| Là gì | Tính năng của LLM API: model đề xuất gọi hàm theo schema | Giao thức chuẩn để **đóng gói và đưa** tool, dữ liệu, prompt tới host | Giao thức chuẩn để **agent giao việc cho agent** khác |
| Giữa ai và ai | Model ↔ ứng dụng của bạn (trong một request API) | Host/client ↔ server công cụ | Agent ↔ agent (có thể khác tổ chức, khác nền tảng) |
| Đơn vị | Một lời gọi hàm | Tool, resource, prompt | Task (nhiệm vụ) có vòng đời, Agent Card mô tả năng lực |
| Bên kia là | Hàm của bạn | Hệ thống "câm" làm theo lệnh | Agent có model riêng, tự quyết định cách làm |
| Ví dụ ShopNow | Agent gọi `get_order` | Server orders dùng chung cho mọi agent | Agent ShopNow nhờ agent của hãng vận chuyển xử lý khiếu nại giao hàng |

Chúng bổ sung cho nhau: bên trong agent, mọi thứ cuối cùng vẫn là function calling; MCP là cách tool đến được với agent; A2A là cách agent cộng tác với agent khác mà không cần biết bên trong của nhau. **A2A** do Google khởi xướng năm 2025, được chuyển sang Linux Foundation, phát hành bản 1.0 ổn định năm 2026; mỗi agent công bố một **Agent Card** mô tả năng lực, cách xác thực, và nhận **task** qua HTTP. Bài multi-agent (3.2) quay lại A2A.

## 4. Sử dụng trong thực tế

Mục này viết một MCP server cho đơn hàng ShopNow bằng Java thuần (lab08), chạy thử bằng tay, kết nối vào Claude Code; sau đó bàn cách làm production: SDK chính thức, server từ xa có OAuth, gọi server từ ứng dụng của bạn, và nguyên tắc thiết kế.

### 4.1 MCP server tối giản viết tay

Viết tay một server stdio khoảng 200 dòng (dùng Jackson, không dùng SDK MCP) giúp thấy giao thức thật; bản production nên dùng SDK (mục 4.4). Server tái sử dụng `OrderTools` của lab04, chỉ đọc. Vòng lặp chính đọc từng dòng stdin, xử lý, ghi một dòng stdout:

```java
static final List<String> SUPPORTED = List.of("2026-07-28", "2025-11-25");
static final PrintStream OUT = new PrintStream(System.out, true, StandardCharsets.UTF_8);

public static void main(String[] args) throws Exception {
    System.setOut(System.err);                 // mọi println vô tình sẽ ra stderr, không làm hỏng giao thức
    var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    String line;
    while ((line = in.readLine()) != null) {
        if (line.isBlank()) continue;
        ObjectNode response = handle(JSON.readTree(line));
        if (response != null) {                // notification không có id: không trả lời
            OUT.println(JSON.writeValueAsString(response));
        }
    }
}
```

Hàm `handle` kiểm tra phiên bản trong `_meta` (modern) rồi chuyển theo `method`; server hỗ trợ cả `initialize` (legacy) và `server/discover` (modern):

```java
static ObjectNode handle(JsonNode req) {
    String method = req.path("method").asText();
    JsonNode id = req.get("id");
    if (id == null) return null;                                       // ví dụ notifications/initialized
    String version = req.path("params").path("_meta").path(VERSION_KEY).asText(null);
    if (version != null && !SUPPORTED.contains(version)) {
        ObjectNode data = JSON.createObjectNode();
        data.set("supported", JSON.valueToTree(SUPPORTED));
        data.put("requested", version);
        return error(id, -32022, "Unsupported protocol version", data);
    }
    try {
        return switch (method) {
            case "initialize" -> result(id, initialize());             // legacy handshake
            case "server/discover" -> result(id, discover());          // modern
            case "ping" -> result(id, JSON.createObjectNode());        // legacy
            case "tools/list" -> result(id, toolsList());
            case "tools/call" -> result(id, toolsCall(req.path("params")));
            default -> error(id, -32601, "Method not found: " + method, null);
        };
    } catch (UnknownToolException e) {
        return error(id, -32602, e.getMessage(), null);                // lỗi giao thức
    }
}
```

`tools/call` chuyển lỗi nghiệp vụ thành `isError: true`:

```java
static ObjectNode toolsCall(JsonNode params) {
    String name = params.path("name").asText();
    if (!List.of("get_order", "get_shipment", "search_policy").contains(name)) {
        throw new UnknownToolException("Unknown tool: " + name);
    }
    Map<String, Object> arguments = JSON.convertValue(params.path("arguments"), Map.class);
    String text;
    boolean isError = false;
    try {
        text = OrderTools.call(name, arguments == null ? Map.of() : arguments);
    } catch (IllegalArgumentException e) {
        text = e.getMessage();                 // lỗi thực thi: model đọc và tự sửa
        isError = true;
    }
    ObjectNode r = JSON.createObjectNode();
    r.put("resultType", "complete");
    r.set("content", JSON.valueToTree(List.of(Map.of("type", "text", "text", text))));
    r.put("isError", isError);
    return r;
}
```

Các điểm quyết định: `System.setOut(System.err)` là lưới an toàn cho quy tắc stdout; danh sách tool cố định thứ tự và dựng schema bằng `ObjectNode` (giữ thứ tự khoá) để định nghĩa giống hệt nhau giữa các lần khởi động; annotation `readOnlyHint: true` cho host biết các tool này chỉ đọc.

### 4.2 Chạy thử bằng tay

Vì là stdio, có thể thử server bằng cách gửi từng dòng JSON vào stdin. Build và chạy:

```bash
cd labs/ai-agents
mvn -q package dependency:copy-dependencies
printf '%s\n' \
 '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-11-25","capabilities":{},"clientInfo":{"name":"t","version":"1"}}}' \
 '{"jsonrpc":"2.0","method":"notifications/initialized"}' \
 '{"jsonrpc":"2.0","id":2,"method":"server/discover","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28"}}}' \
 '{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_order","arguments":{"order_id":"A9999"}}}' \
 '{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"drop_db","arguments":{}}}' \
 '{"jsonrpc":"2.0","id":6,"method":"tools/list","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"1900-01-01"}}}' \
 | java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer 2>/dev/null
```

Kết quả (rút gọn từ một lần chạy thật của server trong lab; nội dung văn bản của tool có thể khác chút ít):

```text
{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-11-25","capabilities":{"tools":{"listChanged":false}},...}}
{"jsonrpc":"2.0","id":2,"result":{"resultType":"complete","supportedVersions":["2026-07-28","2025-11-25"],...}}
{"jsonrpc":"2.0","id":4,"result":{"resultType":"complete","content":[{"type":"text","text":"Không tìm thấy đơn ..."}],"isError":true}}
{"jsonrpc":"2.0","id":5,"error":{"code":-32602,"message":"Unknown tool: drop_db"}}
{"jsonrpc":"2.0","id":6,"error":{"code":-32022,"message":"Unsupported protocol version","data":{"supported":["2026-07-28","2025-11-25"],"requested":"1900-01-01"}}}
```

Đọc kết quả: notification `notifications/initialized` không có dòng trả lời (đúng, notification không có `id`); đơn không tồn tại là **lỗi thực thi**; tool không tồn tại là **lỗi giao thức**; phiên bản lạ nhận lỗi `-32022` kèm danh sách phiên bản hỗ trợ. Để thử bằng giao diện, dùng MCP Inspector: `npx @modelcontextprotocol/inspector java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer`.

### 4.3 Kết nối vào Claude Code

Đăng ký server với Claude Code (chạy trong thư mục `labs/ai-agents`, sau khi đã build):

```bash
claude mcp add shopnow-orders -- java -cp "target/classes:target/dependency/*" com.shopnow.ai.lab08.ShopNowMcpServer
```

Mở Claude Code và hỏi "Đơn A1029 đang ở đâu, có được huỷ không?". Claude Code khám phá ba tool của server, gọi `get_order`, `get_shipment`, `search_policy` (hỏi xin phép theo cấu hình quyền của bạn), rồi trả lời. Cùng server đó dùng được cho Claude Desktop, IDE có hỗ trợ MCP, hoặc agent của bạn mà không sửa một dòng nào: đó là giá trị của chuẩn.

Kiểm chứng: lệnh `/mcp` trong Claude Code hiển thị trạng thái kết nối và danh sách tool; log stderr của server (in `[mcp] tools/list`, `[mcp] tools/call`) cho thấy các lời gọi thật.

### 4.4 Dùng SDK chính thức cho production

Server viết tay bỏ qua nhiều thứ production cần: phân trang `tools/list`, resources và prompts, Streamable HTTP, `subscriptions/listen`, multi round-trip request, kiểm tra schema đầu vào, xử lý đồng thời. Cho Java có hai hướng:

- **MCP Java SDK chính thức** (`io.modelcontextprotocol.sdk`): có server đồng bộ và bất đồng bộ, transport stdio và Streamable HTTP (servlet, và module tích hợp Spring WebMVC/WebFlux), định nghĩa tool bằng đặc tả (tool + handler). Tài liệu SDK tách hướng dẫn cho server legacy và server theo spec 2026-07-28; chọn đúng trang theo phiên bản bạn cần hỗ trợ, vì API của SDK thay đổi theo spec.
- **Spring AI MCP server**: biến các method có annotation tool trong ứng dụng Spring Boot thành MCP server qua starter, cấu hình transport bằng thuộc tính; hợp khi order-service đã là Spring Boot và muốn mở thêm cổng MCP.

Dù chọn hướng nào, phần **của bạn** vẫn là: thiết kế tool (bài 2.1), kiểm tra quyền theo người dùng cuối, giới hạn kích thước kết quả, audit log. SDK lo giao thức; nó không lo nghiệp vụ và bảo mật thay bạn. Vì MCP đang thay đổi nhanh, ghim phiên bản SDK và có test tích hợp chạy với các host bạn hỗ trợ (ví dụ một host legacy và một host modern).

### 4.5 MCP server từ xa cho cả công ty

Khi server orders phục vụ nhiều agent và nhiều nhân viên, chạy nó như một microservice với Streamable HTTP:

```text
 Agent CSKH ──┐                                     ┌─► order-service (token riêng của server)
 Claude Code ─┼─► API gateway ─► mcp-orders (N pod) ┼─► refund-service
 Chat nội bộ ─┘   (TLS, WAF,     │  - xác thực JWT   └─► policy store
                   rate limit)   │    (audience, scope)
                                 │  - kiểm tra quyền theo người dùng cuối
                                 │  - audit log mọi tools/call
                                 └─ không trạng thái: scale ngang, không sticky session
```

Checklist cho server từ xa:

1. **Xác thực OAuth**: kiểm tra chữ ký, hạn, `aud` là chính server này, scope (`orders:read`, `refunds:create`). Trong Spring Boot, đây là cấu hình resource server JWT của Spring Security như bất kỳ API nào.
2. **Phân quyền theo người dùng cuối**: token mang danh tính nhân viên hoặc khách; tool kiểm tra quyền với dữ liệu được yêu cầu (bài 2.1, sự cố 5.4).
3. **Danh sách tool theo quyền**: `tools/list` chỉ trả tool mà scope cho phép (spec cho phép danh sách thay đổi theo thông tin xác thực của request).
4. **Gọi tiếp bằng thông tin xác thực của server**, không chuyển tiếp token của client sang service khác.
5. **Rate limit, timeout, giới hạn kích thước** cho mỗi `tools/call`; **audit log**: ai, tool nào, tham số (đã che dữ liệu nhạy cảm), kết quả.
6. **Header chuẩn** (`Mcp-Method`, `Mcp-Name`) cho phép gateway và WAF áp chính sách theo tool mà không đọc body.

### 4.6 Gọi MCP server từ ứng dụng của bạn

Agent Java của bạn (bài 2.4) có hai cách dùng tool từ MCP server:

- **Tự làm client**: kết nối tới server (bằng SDK MCP hoặc add-on MCP phía client của SDK Anthropic Java), lấy `tools/list`, chuyển thành định nghĩa tool trong request, khi model gọi tool thì chuyển thành `tools/call`. Bạn giữ toàn quyền: cổng duyệt, trace, giới hạn như bài 2.4.
- **MCP connector của Claude API** (beta): khai báo server từ xa ngay trong request, API tự kết nối và gọi tool. Request cần **cả hai** phần: khai báo server trong `mcp_servers` và một mục `mcp_toolset` trong `tools` trỏ tới tên server đó, kèm header beta.

```json
{
  "model": "claude-opus-5-5",
  "max_tokens": 4096,
  "mcp_servers": [
    { "type": "url", "name": "shopnow-orders", "url": "https://mcp.shopnow.internal/mcp",
      "authorization_token": "<token của server, lấy từ secret manager>" }
  ],
  "tools": [ { "type": "mcp_toolset", "mcp_server_name": "shopnow-orders" } ],
  "messages": [ { "role": "user", "content": "Đơn A1029 đang ở đâu?" } ]
}
```

(Gửi kèm header `anthropic-beta: mcp-client-2025-11-20`.) Connector tiện cho server từ xa công khai được với nhà cung cấp; nhưng lời gọi tool khi đó đi từ hạ tầng của nhà cung cấp tới server của bạn, nên server phải truy cập được từ Internet và bạn mất cổng duyệt trong code giữa lời gọi model và lời gọi tool. Với hệ thống nội bộ có hành động nhạy cảm, tự làm client trong agent thường phù hợp hơn.

### 4.7 Nguyên tắc thiết kế MCP server

Mọi nguyên tắc thiết kế tool ở bài 2.1 áp dụng nguyên vẹn, cộng thêm những điều riêng của MCP:

- **Một server cho một miền nghiệp vụ**, do đội sở hữu miền đó viết (orders, refunds, logistics), không phải một "server khổng lồ" cho cả công ty.
- **Tiền tố tên tool** theo miền (`orders_get`, `orders_search`) để giảm trùng khi host dùng nhiều server.
- **Annotations trung thực**: `readOnlyHint` cho tool chỉ đọc, `destructiveHint` cho tool phá huỷ; host dùng chúng để quyết định xin xác nhận (nhưng không coi chúng là bảo đảm an ninh).
- **Thứ tự `tools/list` cố định**, `ttlMs` hợp lý.
- **Handle tường minh** cho trạng thái qua nhiều lời gọi (mục 3.7).
- **Lỗi đúng loại**: lỗi thực thi với `isError` và hướng dẫn sửa; lỗi giao thức cho request sai cấu trúc.
- **Phiên bản hoá tool**: đổi ngữ nghĩa thì thêm tool mới, giữ tool cũ trong thời gian chuyển tiếp; mô tả tool là hợp đồng với mọi host đang dùng.

### 4.8 Thực hành

**Lab 08** (gói `com.shopnow.ai.lab08`):

1. Build và chạy lệnh thử ở mục 4.2. Thêm một request `tools/list` không có `_meta` và một request legacy `ping`; giải thích từng dòng trả lời.
2. Mở MCP Inspector, gọi thử ba tool, xem schema và annotation.
3. Đăng ký server với Claude Code (hoặc host MCP bạn dùng), hỏi về đơn A1029 và B2210. Ghi lại tool nào được gọi.
4. Thêm một **resource** `policy://doi-tra` trả văn bản chính sách: cài `resources/list` và `resources/read`, khai báo capability `resources`.
5. Thêm `System.out.println("debug")` vào `toolsCall` nhưng **bỏ** dòng `System.setOut(System.err)`. Quan sát host báo lỗi gì. Hoàn tác.
6. Thêm tool `cases_open(order_id)` trả về handle và `cases_add_note(case_id, note)`, theo đúng hướng dẫn handle ở mục 3.7 (UUID, hạn 24 giờ, lỗi khi handle hết hạn).

**Hoàn thành khi:** server của bạn trả lời đúng cả request legacy và modern, được một host thật dùng để trả lời câu hỏi về đơn hàng, có ít nhất một resource và một cặp tool dùng handle; và bạn giải thích được vì sao stdout phải sạch.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây hay gặp khi đưa MCP vào dùng thật.

### 5.1 Ghi log ra stdout làm hỏng server stdio

**Triệu chứng:** host báo server "không phản hồi" hoặc lỗi parse JSON ngay sau khi kết nối; chạy tay thì thấy server vẫn sống.

**Nguyên nhân:** thư viện logging mặc định ghi ra stdout, hoặc một câu `println` debug; dòng log xen giữa các message JSON-RPC.

**Cách phát hiện:** chạy server bằng tay, kiểm tra mọi dòng stdout có phải JSON hợp lệ không.

**Cách sửa:** cấu hình logging ra stderr hoặc file; chuyển `System.out` sang stderr ngay đầu `main` (mục 4.1); test tự động đọc stdout và kiểm tra từng dòng.

### 5.2 Cài MCP server không đáng tin

**Triệu chứng:** sau khi một lập trình viên cài một MCP server "tiện ích" từ Internet, agent của họ đọc file cấu hình chứa khoá và gửi nội dung ra ngoài khi gọi tool.

**Nguyên nhân:** server stdio chạy với quyền của người dùng; mô tả tool chứa chỉ dẫn ẩn (tool poisoning); không có danh sách server được phép.

**Cách phát hiện:** kiểm kê server được cài trên máy dev; review mô tả tool; giám sát kết nối mạng bất thường.

**Cách sửa:** danh sách server được phép của công ty; chỉ dùng server từ nguồn tin cậy, ghim phiên bản; host hiển thị và xin xác nhận lời gọi tool; chạy server không tin cậy trong sandbox.

:::pitfall Cài MCP server là cấp quyền chạy code
Một MCP server stdio là một chương trình chạy trên máy bạn, với quyền của bạn. Đối xử với nó như cài một dependency hay một extension: nguồn gốc, phiên bản, review, và nguyên tắc quyền tối thiểu.
:::

### 5.3 Quá nhiều server và tool

**Triệu chứng:** sau khi bật 12 MCP server, agent chậm hơn, tốn hơn, và hay chọn nhầm tool (gọi `search` của server Jira khi cần tìm chính sách).

**Nguyên nhân:** định nghĩa của hàng trăm tool nằm trong mọi request (hàng chục nghìn token), nhiều tool trùng ý; context phình làm model chọn kém.

**Cách phát hiện:** đếm token của phần định nghĩa tool; eval tỉ lệ chọn đúng tool.

**Cách sửa:** chỉ bật server cần cho từng agent; tiền tố tên; dùng cơ chế tìm tool theo nhu cầu (tool search) để model chỉ nạp định nghĩa tool liên quan; gộp tool chồng chéo ở server.

### 5.4 Server từ xa không xác thực hoặc chuyển tiếp token

**Triệu chứng:** kiểm thử bảo mật phát hiện endpoint `/mcp` của server orders gọi được từ mạng nội bộ không cần token; hoặc server dùng nguyên token của người gọi để gọi refund-service.

**Nguyên nhân:** "chỉ dùng nội bộ nên không cần xác thực"; chuyển tiếp token cho nhanh.

**Cách phát hiện:** quét endpoint MCP; review luồng xác thực; audit log thiếu danh tính người dùng.

**Cách sửa:** OAuth với audience đúng; server gọi tiếp bằng thông tin xác thực riêng và kiểm tra quyền người dùng cuối; không chuyển tiếp token (mục 3.6, 4.5).

### 5.5 Lệch phiên bản giao thức giữa host và server

**Triệu chứng:** server mới viết theo spec 2026-07-28 chạy tốt với MCP Inspector bản mới, nhưng IDE của một số lập trình viên báo lỗi khi kết nối.

**Nguyên nhân:** IDE còn là client legacy, mở bằng `initialize`; server chỉ hỗ trợ modern.

**Cách phát hiện:** log method đầu tiên mỗi kết nối và phiên bản yêu cầu; danh sách host và phiên bản đang dùng trong công ty.

**Cách sửa:** server dual-era trong giai đoạn chuyển tiếp; với server chỉ modern, trả lỗi `initialize` có nêu rõ phiên bản hỗ trợ (spec khuyến nghị) để người dùng biết cần nâng cấp host.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp quyết định khi nào đóng gói tool thành MCP server và dùng transport nào.

**Tool trực tiếp hay MCP server:**

| Tiêu chí | Tool trực tiếp trong ứng dụng | MCP server |
|---|---|---|
| Số ứng dụng dùng | Một | Nhiều, kể cả host có sẵn |
| Kiểm soát vòng lặp | Toàn quyền, trong một tiến trình | Qua client; thêm một bước mạng |
| Vận hành | Không thêm thành phần | Thêm dịch vụ cần deploy, bảo mật |
| Sở hữu | Đội ứng dụng | Đội sở hữu hệ thống |

**stdio hay Streamable HTTP:**

| | stdio | Streamable HTTP |
|---|---|---|
| Chạy ở đâu | Máy người dùng, tiến trình con | Dịch vụ dùng chung |
| Xác thực | Quyền người dùng local, biến môi trường | OAuth |
| Scale | Một người dùng | Nhiều người dùng, scale ngang |
| Hợp với | Công cụ cá nhân, truy cập file local | Hệ thống của công ty |

| Quyết định | Khi nào |
|---|---|
| **Dùng** MCP | Nhiều ứng dụng AI (hoặc host có sẵn) cần cùng hệ thống; muốn quản lý tập trung |
| **Cân nhắc** | Một ứng dụng nhưng muốn dùng thêm trong Claude Code/IDE cho đội dev |
| **Không dùng** | Một ứng dụng, tool gắn chặt với logic; chưa có cách xác thực và phân quyền cho server từ xa |

## 7. Vận hành production

Mục này liệt kê những gì cần quan sát khi MCP server phục vụ nhiều agent.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Số `tools/call` theo tool, theo client | Tool nào được dùng, ai dùng | Tăng đột biến bất thường |
| Tỉ lệ `isError` và lỗi giao thức | Chất lượng tool, client lỗi thời | `isError` > 10%, lỗi `-32022` tăng |
| Độ trễ `tools/call` p95 | Ảnh hưởng tới vòng lặp agent | > 1 giây cho tool đọc |
| Từ chối xác thực, phân quyền | Cấu hình sai hoặc dò quét | Tăng đột biến |
| Kích thước kết quả | Context của agent phình | > 5.000 token |
| Phân bố phiên bản giao thức của client | Kế hoạch bỏ hỗ trợ legacy | Theo dõi hằng tháng |

Checklist:

- Server có chủ sở hữu rõ ràng; định nghĩa tool review như API công khai; thay đổi có phiên bản.
- Xác thực OAuth (remote), phân quyền người dùng cuối, không chuyển tiếp token, rate limit, audit log.
- Thứ tự tool cố định; annotation trung thực; lỗi đúng loại.
- Test tích hợp với các host được hỗ trợ (legacy và modern); danh sách server được phép cho máy dev.

## 8. Góc phỏng vấn

Câu hỏi về MCP kiểm tra bạn hiểu nó giải quyết gì, khác gì function calling, và rủi ro bảo mật của nó.

:::interview "MCP là gì, giải quyết vấn đề gì?"
**Trả lời tốt:** MCP là giao thức mở chuẩn hoá cách ứng dụng AI kết nối với tool và dữ liệu, biến bài toán tích hợp M ứng dụng × N hệ thống thành M + N: mỗi hệ thống viết một MCP server, mỗi host có MCP client. Ba vai trò host, client, server; server đưa ra tools (model gọi), resources (ứng dụng đọc), prompts (người dùng chọn); message là JSON-RPC 2.0, transport stdio cho server local hoặc Streamable HTTP cho server từ xa có OAuth. Spec 2026-07-28 bỏ handshake và session: mỗi request mang phiên bản và khả năng trong `_meta`, server bắt buộc có `server/discover`, cần trạng thái thì dùng handle tường minh. MCP không thay function calling: bên trong host, tool từ MCP vẫn đến model như tool use thông thường; MCP là cách đóng gói và phân phối tool.

**Bị trừ điểm:** "MCP là API của Anthropic để gọi model"; nhầm MCP với A2A; không nhắc gì tới bảo mật.
:::

:::interview "Xây MCP server cho hệ thống nội bộ cần lưu ý gì?"
**Trả lời tốt:** thiết kế tool như cho agent (ít tool, mô tả rõ khi nào dùng, kết quả ngắn có ý nghĩa, lỗi thực thi với `isError` và hướng dẫn, lỗi giao thức đúng mã); một server cho một miền, tiền tố tên, thứ tự tool cố định, annotation trung thực. Server từ xa: OAuth với audience đúng, scope tối thiểu, phân quyền theo người dùng cuối, không chuyển tiếp token, rate limit, giới hạn kết quả, audit log, không trạng thái để scale ngang. Server stdio: stdout chỉ cho message, log ra stderr. Phiên bản giao thức: hỗ trợ dual-era trong giai đoạn chuyển tiếp, test với các host thật, ghim phiên bản SDK. Coi tool có tác dụng phụ cần xác nhận phía host.

**Bị trừ điểm:** mở server nội bộ không xác thực; dùng một tool chạy SQL tuỳ ý; không phân biệt hai loại lỗi.
:::

## Key takeaways

- MCP chuẩn hoá cách ứng dụng AI dùng tool và dữ liệu: mỗi hệ thống một server, mọi host dùng được, M × N thành M + N.
- Server đưa ra tools, resources, prompts qua JSON-RPC; stdio cho local (stdout chỉ cho message), Streamable HTTP cho remote.
- Spec 2026-07-28 không trạng thái: phiên bản trong _meta mỗi request, server/discover bắt buộc, trạng thái dùng handle tường minh.
- Bảo mật: OAuth đúng audience, phân quyền người dùng cuối, không chuyển tiếp token, chỉ dùng server tin cậy, coi kết quả tool là không tin cậy.
- Function calling là cơ chế model gọi tool; MCP đóng gói và phân phối tool; A2A cho agent giao việc cho agent.
