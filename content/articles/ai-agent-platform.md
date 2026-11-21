---
id: art-ai-agent-platform
slug: ai-agent-platform
title: "Nền tảng agent cho nhiều đội: model gateway, MCP gateway, cổng phát hành và quản trị"
summary: "Khi nhiều đội cùng xây agent: model gateway (định tuyến, hạn mức, dự phòng, chi phí), MCP gateway và registry, prompt có phiên bản, eval làm cổng phát hành, nâng cấp model an toàn, quản trị rủi ro."
topic: ai
subtopic: "Production & Nền tảng"
level: expert
readTimeMin: 38
tags: [agent-platform, llm-gateway, mcp-gateway, model-upgrade, governance, platform-engineering]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-39, q-ai-40]
relatedArticles: [ai-agent-production-incidents, ai-mcp, ai-agent-evals-observability, ai-capstone-work-orchestrator]
---

Khi chỉ có một đội làm agent, mọi thứ nằm trong một repo: API key, prompt, tool, eval. Khi sáu đội cùng làm, ShopNow có sáu cách gọi model, ba bản MCP server cho cùng hệ thống đơn hàng, không ai biết tổng chi phí, và lần nâng cấp model vừa rồi làm hỏng hai đội mà không ai báo trước. Nền tảng agent là tập dịch vụ dùng chung giúp mọi đội xây agent nhanh hơn **và** an toàn hơn: một cổng gọi model, một cổng gọi tool, một nơi quản lý prompt và phiên bản, một cổng phát hành bằng eval, một chuẩn quan sát và một bộ quy tắc quản trị theo mức rủi ro. Bài này thiết kế nền tảng đó, và trả lời câu hỏi mà mọi trưởng nhóm sẽ gặp: nâng cấp model hay prompt mà không làm hỏng những hệ thống đang chạy.

## 1. Tổng quan: nền tảng agent là gì và tại sao cần

Mục này trả lời: vấn đề nào chỉ xuất hiện khi nhiều đội cùng làm agent, nền tảng agent gồm những gì, và khi nào chưa nên xây.

### 1.1 Vấn đề cần giải quyết

Một năm sau agent đầu tiên, **ShopNow** có sáu đội làm agent (CSKH, vận hành kho, marketing, tài chính đối soát, công cụ nội bộ cho dev, phân tích dữ liệu). Kiểm tra của đội nền tảng cho thấy:

- **Chi phí không ai nắm**: mười một API key rải rác; hoá đơn chung tăng 4 lần trong một quý; không phân bổ được cho đội nào.
- **Hạn mức tranh chấp**: 8 giờ sáng thứ Hai, job nền của đội đối soát chiếm hết hạn mức của tổ chức; chatbot CSKH trả lỗi 429 cho khách.
- **Tích hợp trùng lặp**: ba MCP server cho hệ thống đơn hàng, ba cách kiểm tra quyền khác nhau, một cái không kiểm tra.
- **Nâng cấp làm vỡ ngầm**: một đội đổi model mặc định trong thư viện dùng chung; hai đội khác bị lỗi 400 do thay đổi API, một đội thấy hành vi agent thay đổi mà không hiểu vì sao.
- **Không có danh mục**: đội an ninh không trả lời được "công ty đang có bao nhiêu agent, mỗi agent có quyền gì, ai chịu trách nhiệm".
- **Lặp lại công sức**: mỗi đội tự viết harness, trace, eval, trang duyệt; chất lượng không đều.

### 1.2 Nền tảng agent là gì

**Nền tảng agent** là tập dịch vụ và thư viện dùng chung, do một đội nền tảng vận hành, cung cấp cho các đội sản phẩm những khối cần để xây, chạy, đo và quản trị agent:

1. **Model gateway**: một cổng duy nhất gọi mọi model; xác thực theo đội, hạn mức, định tuyến, dự phòng, đo chi phí.
2. **Tool gateway và registry**: danh mục MCP server được phép, xác thực uỷ quyền, chính sách tool cho từng agent, audit.
3. **Registry prompt và cấu hình**: prompt, cấu hình model, effort có phiên bản, gắn kết quả eval.
4. **Cổng phát hành**: mọi thay đổi prompt, model, tool phải qua eval; canary; quay lại bằng cấu hình.
5. **Runtime dùng chung**: thư viện harness (giới hạn, duyệt, trace), dịch vụ thực thi bền, trang duyệt, outbox.
6. **Quan sát và phân bổ chi phí**: chuẩn trace, dashboard, chi phí theo đội.
7. **Quản trị**: danh mục agent, phân mức rủi ro, chính sách bắt buộc theo mức, quy trình sự cố.

Hình dung **nền tảng phát triển nội bộ** quen thuộc trong DevOps (chủ đề DevOps, bài platform engineering): đội nền tảng làm sẵn "con đường trải nhựa" (golden path) gồm template service, pipeline, dashboard mặc định; các đội đi đường đó thì nhanh và an toàn, không phải tự lo hạ tầng. Phép so sánh đúng ở mục tiêu và cách vận hành; nó dừng ở chỗ với agent, "hạ tầng" còn bao gồm cả **hành vi** (prompt, model) có thể thay đổi kết quả nghiệp vụ, nên cổng phát hành bằng eval quan trọng hơn nhiều.

```text
  Đội CSKH   Đội kho   Đội marketing   Đội đối soát  ...
     │          │            │               │
     ▼          ▼            ▼               ▼
 ┌──────────────── Thư viện harness dùng chung (Agent, giới hạn, duyệt, trace) ───────────────┐
 └──────┬──────────────────────┬───────────────────────┬──────────────────────┬────────────────┘
        ▼                      ▼                       ▼                      ▼
  Model gateway          Tool / MCP gateway     Registry prompt/cấu hình   Runtime bền + duyệt + outbox
  (định tuyến, hạn mức,  (danh mục server,      (phiên bản, kết quả eval,  (trạng thái run, lease,
   fallback, chi phí)     chính sách, audit)     ghim theo run)             trang duyệt)
        │                      │
        ▼                      ▼
  Nhà cung cấp model      order-service, refund-service, CRM ...
  ════════════ Quan sát (trace chuẩn gen_ai) · Cổng phát hành (eval, canary) · Danh mục & quản trị ════════════
```

### 1.3 Dùng để làm gì

- **Kiểm soát chi phí và hạn mức**: ngân sách theo đội, ưu tiên lưu lượng tiếp xúc khách hơn job nền.
- **Tốc độ**: đội mới dựng agent đầu tiên trong vài ngày bằng template, không phải vài tuần.
- **An toàn đồng nhất**: kiểm tra quyền, duyệt, audit, kiểm tra đầu ra là mặc định, không phải tuỳ chọn.
- **Thay đổi có kiểm soát**: nâng cấp model một lần cho cả công ty, với cổng eval của từng đội.
- **Quản trị**: biết công ty có agent nào, quyền gì, ai sở hữu, rủi ro mức nào.

### 1.4 Tự xây, dùng dịch vụ, hay chưa cần (và khi nào không)

| Lựa chọn | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Mỗi đội tự làm | Nhanh lúc đầu, không phụ thuộc | Trùng lặp, không kiểm soát chi phí và rủi ro | 1–2 đội, giai đoạn thử nghiệm |
| **Nền tảng tự xây** (gateway, registry, thư viện) | Kiểm soát hoàn toàn, khớp hệ thống nội bộ | Cần đội nền tảng, vận hành | Nhiều đội, yêu cầu quản trị cao, nhiều nhà cung cấp |
| Gateway mã nguồn mở / thương mại | Có sẵn định tuyến, hạn mức, log | Phụ thuộc thêm một thành phần; tính năng mới của nhà cung cấp tới chậm | Cần nhanh, ít đặc thù |
| Dịch vụ agent được quản lý (của nhà cung cấp model hoặc cloud) | Vòng lặp, sandbox, phiên chạy bền, bí mật, lịch chạy có sẵn | Phụ thuộc nhà cung cấp, ít kiểm soát | Agent cần sandbox, chạy dài, đội nhỏ |

Ví dụ dịch vụ agent được quản lý: Claude Managed Agents của Anthropic cung cấp cấu hình agent có phiên bản, phiên chạy với sandbox riêng, kho thông tin xác thực được thay vào ở tầng mạng (sandbox không giữ bí mật), chính sách quyền cho tool, workflow nhiều agent, chạy theo lịch; các cloud lớn có dịch vụ tương tự (ví dụ Amazon Bedrock AgentCore, Vertex AI Agent Engine của Google). Các dịch vụ này giải quyết phần runtime; phần định tuyến chi phí giữa các đội, danh mục, quy tắc quản trị và cổng eval thường vẫn là việc của bạn.

**Khi nào chưa nên xây nền tảng:** chỉ một hoặc hai đội; chưa có agent nào trên production; chưa biết các đội thực sự cần chung những gì. Xây nền tảng từ trường hợp thật thứ hai, thứ ba (rút trích thứ đã lặp lại), không từ tưởng tượng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Sự cố AI agent trên production](ai-agent-production-incidents), [MCP](ai-mcp), [Đánh giá và quan sát agent](ai-agent-evals-observability).

- **Mục 2**: thuật ngữ.
- **Mục 3**: kiến trúc tổng thể; model gateway; tool gateway và registry; registry prompt; cổng phát hành; runtime dùng chung; quan sát và phân bổ chi phí; quản trị theo mức rủi ro; nâng cấp model và prompt an toàn; tự xây hay dùng dịch vụ.
- **Mục 4**: từ `ModelGateway` của capstone tới dịch vụ gateway, cấu hình định tuyến, sổ chi phí và hạn mức, manifest agent, phát hành canary, playbook nâng cấp model, chính sách MCP gateway.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn thiết kế được nền tảng agent cho nhiều đội và một quy trình nâng cấp model, prompt không làm hỏng hệ thống đang chạy.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Model gateway** | Dịch vụ trung gian mọi lời gọi model đi qua | `llm-gateway` nội bộ |
| **Virtual key** | Khoá do gateway cấp cho từng đội/agent, ánh xạ tới key thật | `vk-cskh-prod` |
| **Route** | Quy tắc chọn model cho một loại việc | `triage` → model nhỏ |
| **Quota / budget** | Hạn mức request, token, tiền theo đội, theo kỳ | $500/ngày cho đội CSKH |
| **Priority class** | Mức ưu tiên lưu lượng | Tiếp xúc khách > job nền |
| **Tool gateway / MCP gateway** | Trung gian giữa agent và MCP server: xác thực, chính sách, audit | Chỉ agent CSKH gọi `refunds_create` |
| **MCP registry** | Danh mục MCP server được phép, có chủ sở hữu, phiên bản | `orders-mcp@2.3` |
| **Prompt registry** | Kho prompt có phiên bản, gắn kết quả eval | `support.v5` (pass^3 = 0,94) |
| **Release gate** | Điều kiện phải đạt trước khi phát hành thay đổi | Không hồi quy eval |
| **Shadow / canary** | Chạy song song không ảnh hưởng / phát hành cho một phần lưu lượng | 5% ticket dùng prompt mới |
| **Agent manifest** | Khai báo agent: chủ sở hữu, model, tool, mức rủi ro, ngân sách | `support-agent.yaml` |
| **Risk tier** | Mức rủi ro quyết định kiểm soát bắt buộc | Tier 3: có hành động tài chính |
| **Chargeback** | Phân bổ chi phí cho đội sử dụng | Báo cáo chi phí tháng theo đội |

**Mô hình tư duy:** nền tảng tách **cái gì** (đội sản phẩm quyết định: agent làm gì, prompt, tool nghiệp vụ) khỏi **bằng cách nào an toàn** (nền tảng bảo đảm: gọi model qua đâu, quyền gì, duyệt ở đâu, đo thế nào, phát hành ra sao). Mỗi chính sách quan trọng được thực thi **ở một chỗ** (gateway, runtime), không dựa vào việc mỗi đội nhớ làm đúng.

## 3. Cơ chế hoạt động

Mục này đi qua từng khối của nền tảng, rồi tới quy trình nâng cấp model và prompt, và tiêu chí tự xây hay dùng dịch vụ.

### 3.1 Kiến trúc tổng thể

Một lời gọi model của agent CSKH đi qua nền tảng:

1. Agent (thư viện harness dùng chung) gọi gateway với virtual key của đội và **tên route** (`support-agent`), không phải tên model cụ thể.
2. Gateway xác thực virtual key, kiểm tra công tắc, hạn mức của đội và của route, lớp ưu tiên.
3. Gateway phân giải route thành model và tham số (effort) theo cấu hình hiện hành; với run đã ghim phiên bản, dùng phiên bản ghim.
4. Gateway gọi nhà cung cấp; khi quá tải sau retry, dùng model dự phòng của route (nếu cấu hình cho phép).
5. Gateway ghi sổ: đội, agent, route, model thật, token vào/ra/cache, chi phí, độ trễ, trace id.
6. Khi agent gọi tool, lời gọi đi qua tool gateway: kiểm tra chính sách tool của agent, uỷ quyền với danh tính người dùng cuối, audit.

```flow
title: Một lời gọi model đi qua model gateway
actors: Agent CSKH, Model gateway, Sổ chi phí, Nhà cung cấp
Agent CSKH -> Model gateway: route=support-agent, virtual key vk-cskh, trace id, run ghim support.v5 | Agent không biết key thật, không chọn model trực tiếp.
Model gateway -> Model gateway: công tắc bật? hạn mức đội còn? lớp ưu tiên: tiếp xúc khách | Job nền bị xếp sau khi gần hạn mức tổ chức.
Model gateway -> Model gateway: phân giải route → model chính, effort medium (theo bản ghim) | Đổi model cho cả công ty = đổi cấu hình route.
Model gateway -> Nhà cung cấp: messages.create
Nhà cung cấp -x Model gateway: 529 quá tải (sau retry)
Model gateway -> Nhà cung cấp: thử model dự phòng của route | Chỉ khi route cho phép; ghi sự kiện fallback.
Nhà cung cấp --> Model gateway: response + usage
Model gateway -> Sổ chi phí: đội CSKH, route, model thật, token, $0,021, trace id | Nguồn của chargeback và cảnh báo.
Model gateway --> Agent CSKH: response
```

### 3.2 Model gateway

Các chức năng, theo thứ tự giá trị:

| Chức năng | Vì sao ở gateway |
|---|---|
| Virtual key theo đội/agent | Không phát tán key thật; thu hồi theo đội; biết ai gọi |
| Hạn mức và ngân sách | Một đội không làm cạn hạn mức của tổ chức; chặn đốt tiền |
| Lớp ưu tiên | Lưu lượng tiếp xúc khách được phục vụ trước job nền khi gần hạn mức |
| Định tuyến theo route | Đổi model của một loại việc ở một chỗ; thử nghiệm A/B |
| Dự phòng | Quá tải ở model chính không làm sập tính năng (cẩn trọng: model dự phòng có chất lượng khác) |
| Sổ chi phí | Phân bổ chi phí, cảnh báo, dữ liệu cho tối ưu |
| Công tắc | Tắt theo đội, theo route, toàn bộ, không cần deploy |
| Che dữ liệu, log | Chính sách dữ liệu thống nhất |

Hai điều **không** nên làm ở gateway:

- **Một tầng retry nữa**: SDK (hoặc gateway) retry ở đúng một tầng (bài 1.2, mục 3.5); gateway retry chồng lên SDK của agent là nhân số lần thử.
- **Cache câu trả lời theo ngữ nghĩa** cho câu hỏi "giống nhau": câu hỏi giống nhau của hai khách khác nhau về hai đơn khác nhau cần hai câu trả lời khác nhau; cache câu trả lời là nguồn rò rỉ dữ liệu và trả lời sai. Prompt caching của nhà cung cấp (bài 3.1) thì an toàn vì nó chỉ tái sử dụng tính toán của phần đầu giống hệt, không tái sử dụng câu trả lời.

Lưu ý khi định tuyến và dự phòng: đổi model giữa một hội thoại làm trượt cache, và khối thinking của model này có thể không đọc được bởi model kia (API bỏ qua chúng); chất lượng và hành vi khác nhau. Dự phòng phù hợp cho lời gọi độc lập hoặc lượt đầu; với agent đang chạy dở, thường tốt hơn là tạm dừng và chạy tiếp khi model chính phục hồi.

### 3.3 Tool gateway và MCP registry

Khi các đội dùng chung MCP server (bài 2.6), một lớp trung gian giải quyết:

1. **Registry**: danh sách server được phép, chủ sở hữu, phiên bản, mức rủi ro của từng tool (chỉ đọc, ghi, ra ngoài), mô tả tool đã được review.
2. **Chính sách theo agent**: manifest của agent khai báo tool được dùng; gateway từ chối tool ngoài danh sách (agent tra cứu không gọi được `refunds_create` dù cùng kết nối tới server refunds).
3. **Uỷ quyền**: gateway truyền danh tính người dùng cuối (không phải danh tính agent dùng chung) để server kiểm tra quyền dữ liệu; không chuyển tiếp token sai audience.
4. **Theo dõi thay đổi**: định nghĩa tool đổi (mô tả, schema) thì gắn cờ, chặn cho tới khi review (chống đổi định nghĩa sau khi duyệt, bài 2.6 mục 3.6).
5. **Audit tập trung** mọi lời gọi tool có tác dụng phụ.

### 3.4 Registry prompt và cấu hình

Prompt quyết định hành vi như code, nên nền tảng quản lý nó như artifact:

- Mỗi prompt có tên và **phiên bản bất biến** (`support.v5`); sửa là tạo phiên bản mới.
- Mỗi phiên bản gắn **kết quả eval** lúc phát hành (pass^k, chi phí mỗi task), để so sánh và quay lại có căn cứ.
- **Cấu hình chạy** (route, model, effort, giới hạn) cũng có phiên bản, đi cùng prompt.
- **Ghim theo run**: run lưu phiên bản lúc bắt đầu; worker chạy tiếp với đúng phiên bản đó (bài 3.4, mục 3.8).
- Đổi phiên bản đang dùng là **thay đổi cấu hình**, không cần deploy code; quay lại cũng vậy.

### 3.5 Cổng phát hành

Mọi thay đổi có thể đổi hành vi agent đi qua cùng một quy trình:

1. **Eval offline**: regression suite của agent (bài 3.5) với pass^k, chi phí, độ trễ; so baseline; chặn khi hồi quy.
2. **Shadow** (khi rủi ro cao): phiên bản mới chạy song song trên lưu lượng thật, kết quả không tới khách, không có tác dụng phụ (tool ghi chạy ở chế độ giả); so sánh với phiên bản hiện hành bằng grader và người.
3. **Canary**: một phần lưu lượng (1% → 5% → 25% → 100%) dùng phiên bản mới, chia theo khoá ổn định (mã khách) để một khách luôn gặp cùng phiên bản; so chỉ số nghiệp vụ (tỉ lệ sửa nháp, tỉ lệ hoàn tiền, chuyển người, khiếu nại, chi phí) giữa hai nhóm.
4. **Quay lại tự động** khi chỉ số canary vượt ngưỡng.
5. **Ghi nhận**: phiên bản, kết quả eval, kết quả canary vào registry.

```flow
title: Phát hành phiên bản prompt mới qua cổng eval và canary
actors: Đội CSKH, Cổng phát hành, Registry, Lưu lượng production
Đội CSKH -> Cổng phát hành: đề xuất support.v6 (sửa quy tắc giao trễ)
Cổng phát hành -> Cổng phát hành: regression suite: pass^3 0,95 (v5: 0,94), chi phí -4% | Đạt: không hồi quy.
Cổng phát hành -> Registry: lưu v6 + kết quả eval
Cổng phát hành -> Lưu lượng production: canary 5% khách (chia theo hash mã khách) dùng v6 | Một khách luôn gặp cùng phiên bản.
Lưu lượng production --> Cổng phát hành: sau 24 giờ: tỉ lệ sửa nháp v6 8,1% vs v5 8,4%; hoàn tiền ngang nhau
Cổng phát hành -> Lưu lượng production: 25% → 100% | Mỗi bước có ngưỡng quay lại tự động.
note: Nếu tỉ lệ hoàn tiền của nhóm canary vượt 15% so với nhóm đối chứng → tự quay về v5, báo đội.
```

### 3.6 Runtime dùng chung

Những gì các bài trước dựng cho một hệ thống, nền tảng đóng gói cho mọi đội:

- **Thư viện harness** (Java): `Agent` với giới hạn, duyệt, trace, gọi model qua gateway, chạy tool song song, phát hiện lặp; hợp đồng giao việc cho multi-agent; executor kế hoạch.
- **Dịch vụ thực thi bền**: bảng run/task, worker có lease, chạy tiếp sau sự cố (bài 3.4), hoặc một workflow engine dùng chung.
- **Dịch vụ duyệt**: một trang duyệt cho mọi agent, quyền theo vai, bằng chứng, hạn, audit.
- **Outbox dùng chung** cho thông điệp ra ngoài.
- **Template agent**: dự án mẫu có sẵn eval suite trống, manifest, dashboard, runbook.

Đội sản phẩm chỉ viết prompt, tool nghiệp vụ và task eval; mọi thứ khác là mặc định đúng.

### 3.7 Quan sát và phân bổ chi phí

- **Chuẩn trace**: quy ước gen_ai của OpenTelemetry (bài 3.5) cộng các thuộc tính nền tảng (đội, agent, route, phiên bản prompt, run id); thư viện harness và gateway tự phát.
- **Dashboard mặc định** cho mỗi agent: kết quả, chi phí, hiệu quả, độ trễ, an toàn.
- **Chargeback**: sổ chi phí của gateway tổng hợp theo đội, agent, route; báo cáo hằng tháng; ngân sách và cảnh báo theo đội.
- **Chỉ số nền tảng**: số agent, mức rủi ro, tỉ lệ agent có eval trong CI, thời gian đưa agent mới lên production.

### 3.8 Quản trị theo mức rủi ro

Không phải agent nào cũng cần cùng mức kiểm soát. Phân mức theo **thứ agent có thể làm** (gần với bộ ba nguy hiểm, bài 3.6):

| Mức | Đặc điểm | Kiểm soát bắt buộc |
|---|---|---|
| 1 | Chỉ đọc, dữ liệu nội bộ không nhạy cảm, người dùng nội bộ | Manifest, gateway, trace |
| 2 | Đọc dữ liệu khách theo phiên, trả lời khách | + Eval trong CI, kiểm tra đầu ra, eval tấn công |
| 3 | Có hành động ghi hoặc ra ngoài (hoàn tiền, email) | + Duyệt có phạm vi, outbox, idempotency, review bảo mật, runbook sự cố |
| 4 | Hành động tài chính lớn, dữ liệu rất nhạy cảm, tự chủ cao | + Shadow trước phát hành, maker-checker, kiểm toán định kỳ, phê duyệt của quản lý |

**Danh mục agent** (agent inventory) là nguồn sự thật: mọi agent có manifest (chủ sở hữu, mục đích, mức rủi ro, model route, tool, mức tự chủ, ngân sách, eval suite, người trực); gateway từ chối virtual key của agent không có trong danh mục. Đây là cách trả lời câu hỏi của đội an ninh ở mục 1.1, và cách áp OWASP Top 10 cho agent một cách hệ thống.

### 3.9 Nâng cấp model và prompt an toàn

Nâng cấp model là thay đổi hành vi lớn nhất, xảy ra định kỳ (model mới ra, model cũ ngừng hỗ trợ). Những gì có thể vỡ:

1. **API**: các thế hệ model mới có thể bỏ hoặc đổi tham số. Ví dụ với các model Claude mới nhất (11/2026): ép gọi tool (`tool_choice` loại `any`/`tool`) trả lỗi 400 trên Opus 5.5 và Sonnet 5.5; cấu hình thinking theo ngân sách token (`budget_tokens`) bị bỏ, thay bằng adaptive thinking và effort; từ phiên bản API 2026-10-21, gửi `temperature`/`top_p`/`top_k` bị từ chối; mức effort mặc định thay đổi giữa các model.
2. **Hành vi**: model mới làm theo chỉ dẫn sát chữ hơn, phản ứng mạnh hơn với ngôn ngữ nhấn mạnh, dùng tool nhiều hoặc ít hơn, viết dài hoặc ngắn hơn; quy tắc trong prompt cũ có thể bị áp dụng quá tay.
3. **Chi phí và độ trễ**: tokenizer khác (cùng văn bản, số token khác), giá khác, effort mặc định khác.
4. **Trạng thái đang chạy**: cache gắn với model; khối thinking gắn với model và hội thoại; run đang dở chạy tiếp bằng model khác sẽ mất lợi ích cache và hành xử không nhất quán.

Playbook nâng cấp (mục 4.6 cụ thể hoá):

1. Đọc hướng dẫn chuyển đổi của nhà cung cấp; liệt kê thay đổi phá vỡ; chạy test tích hợp mọi lời gọi API trong codebase với model mới.
2. Chạy regression suite của **mọi** agent bị ảnh hưởng với model mới, cùng prompt; so pass^k, chi phí, độ trễ.
3. Rà soát prompt cho model mới (bỏ nhấn mạnh thừa, chỉnh quy tắc bị áp dụng quá tay); chỉnh lại effort theo đo đạc.
4. Shadow (mức rủi ro cao), rồi canary từng agent với chỉ số nghiệp vụ.
5. Run mới dùng model mới; run cũ chạy hết với model đã ghim.
6. Giữ khả năng quay lại bằng cấu hình cho tới khi model cũ ngừng hỗ trợ; theo dõi lịch ngừng hỗ trợ để không bị ép nâng cấp gấp.

Nâng cấp prompt đi cùng quy trình, ngắn hơn (bỏ bước 1).

### 3.10 Tự xây hay dùng dịch vụ

Câu hỏi đúng không phải "tự xây toàn bộ hay mua toàn bộ", mà "**lớp nào** khác biệt với công ty mình":

| Lớp | Thường nên | Lý do |
|---|---|---|
| Vòng lặp agent, sandbox, phiên chạy dài | Dùng dịch vụ hoặc thư viện có sẵn khi phù hợp | Hàng hoá hoá nhanh; tự xây tốn công vận hành |
| Model gateway | Dùng sản phẩm có sẵn hoặc tự xây mỏng | Tự xây khi cần định tuyến, chargeback theo cấu trúc tổ chức riêng |
| Tool nghiệp vụ, MCP server nội bộ | Tự xây | Gắn chặt hệ thống và quyền của công ty |
| Danh mục, quản trị, chính sách theo mức rủi ro | Tự xây (có thể trên công cụ có sẵn) | Phản ánh quy trình, pháp lý của công ty |
| Eval suite, dữ liệu eval | Tự xây | Là tri thức nghiệp vụ, không ai làm thay |

Rủi ro khi dùng dịch vụ: phụ thuộc nhà cung cấp, chính sách dữ liệu, giới hạn tuỳ biến (ví dụ cách duyệt, cách lưu trạng thái). Rủi ro khi tự xây: đội nền tảng trở thành nút thắt, chậm theo kịp tính năng mới của nhà cung cấp.

## 4. Sử dụng trong thực tế

Mục này đi từ `ModelGateway` thu nhỏ trong capstone tới thiết kế nền tảng của ShopNow: dịch vụ gateway, cấu hình định tuyến, sổ chi phí và hạn mức, manifest agent, phát hành canary, playbook nâng cấp model và chính sách MCP gateway.

### 4.1 Từ `ModelGateway` của capstone tới dịch vụ gateway

Capstone (bài 4.3) có một gateway trong tiến trình, gắn vào mọi agent qua điểm mở rộng `caller` của lớp `Agent`:

```java
public Message create(String model, MessageCreateParams params) {
    if (!enabled()) throw new AgentsDisabled();                          // công tắc
    if (spentUsd.sum() >= budgetUsd) throw new BudgetExceeded(...);     // ngân sách run
    acquire();                                                           // bulkhead: giới hạn đồng thời
    try {
        try {
            return record(model, Llm.client().messages().create(params));
        } catch (RateLimitException | InternalServerException e) {      // quá tải sau khi SDK đã retry
            String fallback = FALLBACK.get(model);
            if (fallback == null) throw e;
            events.accept("fallback " + model + " → " + fallback);
            return record(fallback, Llm.client().messages().create(params.toBuilder().model(fallback).build()));
        }
    } finally {
        inFlight.release();
    }
}

// gắn vào mọi worker của run, không sửa code agent
PlanExecutor executor = new PlanExecutor(run.inputs, agent -> agent
        .listener(new JsonlTracer(traceFile, "worker", run.runId, agent.model()))
        .caller(p -> gateway.create(agent.model(), p)));
```

Ở quy mô công ty, logic này chuyển thành một **dịch vụ** (`llm-gateway`, Spring Boot) đứng giữa mọi service và nhà cung cấp: agent dùng SDK như cũ nhưng trỏ `baseUrl` tới gateway và xác thực bằng virtual key; gateway giữ key thật trong secret manager. Vì SDK cho phép đổi `baseUrl` (biến `ANTHROPIC_BASE_URL`), agent không phải đổi code; gateway chuyển tiếp request theo đúng định dạng của Messages API (kể cả streaming), áp chính sách trước và ghi sổ sau. Hai yêu cầu vận hành: gateway phải **sẵn sàng cao** (nhiều instance, không trạng thái, hạn mức dùng Redis hoặc database) và thêm **độ trễ rất nhỏ** (đo p99 thêm vào).

### 4.2 Cấu hình định tuyến

Route tách "loại việc" khỏi "model cụ thể"; đổi model của một loại việc cho cả công ty là đổi một dòng cấu hình:

```yaml
routes:
  triage:                       # phân loại khối lượng lớn
    model: claude-haiku-5-5
    effort: low
    fallback: null              # thà xếp hàng còn hơn đổi sang model khác hành vi
    priority: customer
  support-agent:                # agent CSKH, tiếp xúc khách
    model: claude-opus-5-5
    effort: medium
    fallback: claude-sonnet-5-5 # chỉ cho lượt đầu của phiên mới
    priority: customer
  batch-analysis:               # job nền
    model: claude-sonnet-5-5
    effort: medium
    priority: background        # bị hoãn khi tổ chức gần hạn mức
    use_batch_api: true         # rẻ một nửa, không cần kết quả ngay
teams:
  cskh:      { daily_budget_usd: 500, routes: [triage, support-agent] }
  doi-soat:  { daily_budget_usd: 150, routes: [batch-analysis] }
```

Gateway phân giải: virtual key → đội → route được phép → model, effort. Agent gửi `model` là tên route; gateway thay bằng model thật trước khi gọi nhà cung cấp. Lớp ưu tiên `background` bị hoãn (trả 429 có `retry-after` dài) khi hạn mức tổ chức vượt 80%, giữ chỗ cho lưu lượng tiếp xúc khách.

### 4.3 Sổ chi phí và hạn mức

Mỗi lời gọi ghi một dòng sổ; hạn mức kiểm tra trước khi gọi:

```sql
CREATE TABLE llm_usage (
    id            bigserial PRIMARY KEY,
    at            timestamptz NOT NULL DEFAULT now(),
    team          text NOT NULL,
    agent         text NOT NULL,
    route         text NOT NULL,
    model         text NOT NULL,          -- model thật đã dùng (kể cả dự phòng)
    input_tokens  int, output_tokens int, cache_read_tokens int, cache_write_tokens int,
    cost_usd      numeric(12,6) NOT NULL,
    trace_id      text,
    prompt_version text
);
CREATE INDEX ON llm_usage (team, at);
```

```java
public void checkBudget(String team) {
    BigDecimal spentToday = jdbc.queryForObject("""
            SELECT coalesce(sum(cost_usd), 0) FROM llm_usage
            WHERE team = ? AND at >= date_trunc('day', now() AT TIME ZONE 'Asia/Ho_Chi_Minh')""",
            BigDecimal.class, team);
    if (spentToday.compareTo(config.dailyBudget(team)) >= 0) {
        throw new QuotaExceeded(team);        // trả 429 cho agent; agent dừng ở checkpoint, báo đội
    }
}
```

Truy vấn tổng mỗi request tốn kém ở lưu lượng lớn; bản production giữ bộ đếm trong Redis (cộng nguyên tử sau mỗi lời gọi, đồng bộ định kỳ với sổ) và chỉ dùng bảng cho báo cáo. Ngày theo múi giờ nghiệp vụ, không theo UTC. Báo cáo chargeback hằng tháng là một truy vấn `GROUP BY team, agent, route` trên bảng này.

### 4.4 Manifest agent và danh mục

Mỗi agent khai báo trong repo của đội, được CI kiểm tra và đẩy vào danh mục:

```yaml
agent: support-agent
owner: team-cskh
oncall: cskh-oncall
purpose: Xử lý ticket CSKH: tra cứu, đối chiếu chính sách, đề xuất hoàn tiền, soạn trả lời
risk_tier: 3                         # có hành động ghi (tạo yêu cầu hoàn tiền) và gửi ra ngoài (qua outbox)
routes: [support-agent, triage]
prompts: { system: support.v5 }
tools:
  - orders_get                       # chỉ đọc, theo danh tính phiên
  - orders_shipment_get
  - policy_search
  - refunds_create: { approval: required, max_amount_vnd: 5000000 }
  - reply_to_customer: { via: outbox }
autonomy: act-with-approval
limits: { max_steps: 8, max_usd_per_run: 0.50, max_usd_per_day: 300 }
eval:
  suite: eval/support-agent
  gate: { metric: pass^3, min: 0.90, no_regression: true }
  attack_suite: eval/support-agent-attacks
```

CI kiểm tra: tool khai báo có trong registry; mức rủi ro khớp với tool (có `refunds_create` mà khai mức 1 thì từ chối); mức 3 trở lên bắt buộc có `approval` cho tool ghi, có `attack_suite`, có `oncall`. Tool gateway dùng chính manifest này làm chính sách: `support-agent` gọi tool ngoài danh sách bị từ chối. Gateway từ chối virtual key của agent không có manifest hợp lệ.

### 4.5 Phát hành canary cho prompt và model

Chia lưu lượng theo khoá ổn định để một khách luôn gặp cùng phiên bản trong suốt thời gian canary:

```java
public String promptVersionFor(String agent, String customerId) {
    Rollout r = rollouts.current(agent);                          // ví dụ: stable=v5, canary=v6, percent=5
    if (r.canary() == null) return r.stable();
    int bucket = Math.floorMod(Hashing.murmur3_32_fixed().hashString(agent + ":" + customerId, UTF_8).asInt(), 100);
    return bucket < r.percent() ? r.canary() : r.stable();
}
```

(Ví dụ dùng hàm băm của thư viện Guava; bất kỳ hàm băm ổn định nào cũng được, miễn không phải `String.hashCode()` của dữ liệu do người dùng kiểm soát nếu lo ngại phân bố.) Phiên bản được chọn ghi vào run và mọi span, nên dashboard so sánh được hai nhóm theo từng chỉ số: tỉ lệ sửa nháp, tỉ lệ hoàn tiền, chuyển người, chi phí mỗi ticket, điểm chấm online. Một job kiểm tra định kỳ: chỉ số canary xấu hơn nhóm ổn định quá ngưỡng thì đặt `percent = 0` và báo đội.

### 4.6 Playbook nâng cấp model

Checklist ShopNow dùng khi nâng cấp model mặc định của một route:

| Bước | Việc | Ai | Tiêu chí qua |
|---|---|---|---|
| 1 | Đọc hướng dẫn chuyển đổi; liệt kê thay đổi API phá vỡ | Đội nền tảng | Danh sách thay đổi, chỗ bị ảnh hưởng |
| 2 | Test tích hợp mọi lời gọi API trong các repo với model mới | Đội nền tảng | Không lỗi 400 (ví dụ ép gọi tool, temperature, thinking theo ngân sách) |
| 3 | Đo lại token và chi phí trên mẫu (tokenizer có thể khác) | Đội nền tảng | Ước tính chi phí mới theo đội |
| 4 | Regression suite của từng agent dùng route | Từng đội | Không hồi quy pass^k; chênh chi phí chấp nhận được |
| 5 | Rà soát prompt, chỉnh effort cho model mới | Từng đội | Phiên bản prompt mới qua eval |
| 6 | Shadow cho agent mức rủi ro 4 | Đội sở hữu | Kết quả tương đương hoặc tốt hơn |
| 7 | Canary theo route: 5% → 25% → 100% | Đội nền tảng + đội sở hữu | Chỉ số nghiệp vụ trong ngưỡng |
| 8 | Run mới dùng model mới; run đang dở giữ model ghim | Runtime | Không run nào đổi model giữa chừng |
| 9 | Giữ cấu hình quay lại tới khi model cũ ngừng hỗ trợ | Đội nền tảng | Quay lại trong vài phút |

Lý do phải chạy eval của **từng** agent: một model mới có thể tốt hơn cho agent tra cứu và tệ hơn cho agent soạn thư theo chính sách; một con số trung bình che mất điều đó.

### 4.7 Chính sách MCP gateway

Từ manifest, tool gateway dựng chính sách; một phần cấu hình (minh hoạ) cho server refunds:

```yaml
mcp_servers:
  refunds-mcp:
    url: https://refunds-mcp.internal/mcp
    owner: team-tai-chinh
    version: "2.3"                     # ghim; phiên bản mới cần review mô tả tool
    tools:
      refunds_get:    { risk: read }
      refunds_create: { risk: write, requires_approval: true, audit: full }
policies:
  - agent: support-agent
    allow: [refunds_get, refunds_create]
    identity: end_user                 # truyền danh tính khách của phiên, không dùng tài khoản dịch vụ chung
  - agent: analytics-agent
    allow: [refunds_get]               # agent phân tích chỉ đọc
```

Gateway chặn lời gọi `refunds_create` từ `analytics-agent` dù kết nối kỹ thuật có thể thực hiện; mọi lời gọi `write` được audit đầy đủ; định nghĩa tool của server đổi khác bản đã ghim thì gateway từ chối cho tới khi có review.

### 4.8 Thực hành

**Bài tập thiết kế** (không cần chạy API):

1. Viết manifest cho ba agent của ShopNow (CSKH, phân tích, đối soát) theo mẫu mục 4.4; xếp mức rủi ro và giải thích.
2. Viết cấu hình route và ngân sách đội như mục 4.2 cho các agent đó; quyết định route nào được phép dự phòng và vì sao.
3. Mở rộng `ModelGateway` của capstone: thêm lớp ưu tiên (`customer`, `background`) với hai semaphore; khi đã dùng quá 80% ngân sách thì từ chối `background`.
4. Viết hàm chọn phiên bản canary (mục 4.5) và một test xác nhận cùng khách luôn nhận cùng phiên bản, và tỉ lệ khoảng 5% trên 10.000 mã khách.
5. Lập playbook nâng cấp từ model hiện tại lên một model mới giả định: liệt kê ba thay đổi API có thể phá vỡ code của lab (gợi ý: `tool_choice`, tham số sampling, cấu hình thinking) và cách kiểm tra.

**Hoàn thành khi:** bạn có manifest và cấu hình route cho ba agent, gateway có lớp ưu tiên, hàm canary có test, và playbook nâng cấp model áp vào được codebase của lab.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây đến từ chính nền tảng.

### 5.1 Gateway thành điểm lỗi duy nhất

**Triệu chứng:** gateway bị lỗi cấu hình sau deploy; mọi agent của mọi đội ngừng hoạt động 40 phút.

**Nguyên nhân:** một instance, hoặc nhiều instance cùng cấu hình lỗi; không có đường dự phòng; deploy cấu hình không qua canary.

**Cách phát hiện:** tỉ lệ lỗi của gateway; health check tổng hợp từ phía agent.

**Cách sửa:** gateway không trạng thái, nhiều instance, deploy canary cả cấu hình; cấu hình có kiểm tra trước khi áp dụng; chế độ an toàn khi không đọc được cấu hình mới (giữ cấu hình cũ).

### 5.2 Cache câu trả lời theo ngữ nghĩa trả sai cho khách

**Triệu chứng:** khách B nhận câu trả lời nhắc đơn của khách A.

**Nguyên nhân:** gateway bật cache câu trả lời cho câu hỏi "giống nhau" để tiết kiệm; hai câu "đơn của tôi đâu?" được coi là giống nhau.

**Cách phát hiện:** kiểm tra đầu ra (mã đơn không thuộc khách); khiếu nại.

**Cách sửa:** không cache câu trả lời cho nội dung phụ thuộc người dùng; dùng prompt caching của nhà cung cấp (an toàn, chỉ tái sử dụng tính toán phần đầu).

:::pitfall Tối ưu chi phí ở gateway không được đổi ngữ nghĩa
Gateway được quyền định tuyến, hạn mức, ghi sổ; nó không được quyền trả về một câu trả lời khác với câu trả lời model sẽ sinh cho đúng request đó. Mọi "tối ưu" làm điều đó là một lỗ hổng dữ liệu tiềm tàng.
:::

### 5.3 Đổi model mặc định làm vỡ đội khác

**Triệu chứng:** một đội đổi model mặc định trong thư viện dùng chung; hai đội khác lỗi 400 và một đội thay đổi hành vi.

**Nguyên nhân:** model mặc định nằm trong code thư viện; không có cổng eval xuyên đội; không ghim theo route.

**Cách phát hiện:** lỗi 400 tăng sau phát hành thư viện; chỉ số hành vi dịch chuyển.

**Cách sửa:** model chỉ chọn qua route ở gateway; đổi route đi qua playbook nâng cấp (mục 4.6) với eval của mọi agent dùng route.

### 5.4 Đội nền tảng thành nút thắt

**Triệu chứng:** đội sản phẩm chờ 3 tuần để được thêm một tool vào registry; các đội bắt đầu gọi thẳng nhà cung cấp bằng key cá nhân.

**Nguyên nhân:** mọi thay đổi cần đội nền tảng làm tay; quy trình review không phân mức.

**Cách phát hiện:** thời gian chờ yêu cầu; lưu lượng gọi thẳng nhà cung cấp ngoài gateway (giám sát mạng, hoá đơn).

**Cách sửa:** tự phục vụ cho mức rủi ro thấp (manifest qua CI là đủ); review của người chỉ cho mức cao; chặn gọi thẳng nhà cung cấp ở tầng mạng và chỉ phát key thật cho gateway.

### 5.5 Phiên bản trôi

**Triệu chứng:** điều tra sự cố không biết agent đang chạy prompt nào; hai instance của cùng agent dùng hai phiên bản khác nhau.

**Nguyên nhân:** prompt nạp từ registry "phiên bản mới nhất" lúc khởi động; registry đổi giữa hai lần khởi động.

**Cách phát hiện:** span có phiên bản khác nhau cho cùng agent trong cùng thời điểm.

**Cách sửa:** phiên bản được chọn tường minh theo rollout (stable, canary), ghi vào run và span; không có khái niệm "mới nhất" ở runtime.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm tắt các lựa chọn kiến trúc nền tảng.

| Quyết định | Phương án A | Phương án B | Chọn khi |
|---|---|---|---|
| Gateway | Thư viện trong tiến trình | Dịch vụ riêng | B khi nhiều đội, nhiều ngôn ngữ, cần chargeback tập trung |
| Chọn model | Agent chọn | Route ở gateway | B khi cần nâng cấp, A/B, kiểm soát chi phí tập trung |
| Hạn mức | Theo key nhà cung cấp | Theo đội ở gateway | B khi nhiều đội chung một tổ chức |
| Runtime | Mỗi đội tự lo | Dùng chung / dịch vụ quản lý | Dùng chung khi các đội lặp lại cùng harness |
| Quản trị | Review từng agent | Phân mức rủi ro, tự phục vụ ở mức thấp | Phân mức khi số agent tăng |
| Phát hành | Deploy là xong | Eval + canary + quay lại bằng cấu hình | Luôn chọn B cho agent tiếp xúc khách |

| Quyết định | Khi nào |
|---|---|
| **Xây** nền tảng | Từ đội thứ ba, khi chi phí, rủi ro và trùng lặp đã thấy rõ |
| **Cân nhắc** dịch vụ quản lý | Agent cần sandbox, chạy dài, đội nhỏ; chấp nhận phụ thuộc |
| **Chưa xây** | Một hai đội, chưa có agent production; bắt đầu bằng thư viện và quy ước |

## 7. Vận hành production

Mục này liệt kê chỉ số của chính nền tảng.

| Chỉ số | Vì sao | Mục tiêu gợi ý |
|---|---|---|
| Độ sẵn sàng gateway | Mọi agent phụ thuộc | ≥ 99,95% |
| Độ trễ thêm vào của gateway (p99) | Không làm chậm agent | < 30 ms |
| Tỉ lệ lưu lượng model đi qua gateway | Phát hiện gọi thẳng | 100% |
| Agent có manifest, eval trong CI | Mức độ tuân thủ | 100% với mức 2 trở lên |
| Thời gian đưa agent mới lên production | Giá trị cho đội sản phẩm | Theo dõi xu hướng |
| Chi phí theo đội so với ngân sách | Chargeback, cảnh báo | Cảnh báo ở 80% |
| Số lần quay lại tự động của canary | Chất lượng thay đổi | Theo dõi, review mỗi lần |

Checklist nền tảng:

- Gateway: virtual key, route, hạn mức theo đội, lớp ưu tiên, công tắc, sổ chi phí, sẵn sàng cao, không cache câu trả lời.
- Tool gateway: registry MCP có chủ sở hữu và phiên bản, chính sách theo manifest, danh tính người dùng cuối, audit.
- Registry prompt và cấu hình: phiên bản bất biến, kết quả eval, ghim theo run, rollout stable/canary.
- Cổng phát hành: eval, shadow cho mức cao, canary với quay lại tự động.
- Danh mục agent và phân mức rủi ro; review con người chỉ cho mức cao.
- Playbook nâng cấp model; theo dõi lịch ngừng hỗ trợ model.

## 8. Góc phỏng vấn

Câu hỏi nền tảng thường dành cho vị trí Staff hoặc trưởng nhóm: người phỏng vấn muốn thấy bạn cân bằng tốc độ của các đội với an toàn và chi phí.

:::interview "Thiết kế nền tảng agent cho nhiều đội thế nào?"
**Trả lời tốt:** xuất phát từ vấn đề thật: chi phí không nắm, hạn mức tranh chấp, tích hợp trùng lặp, nâng cấp làm vỡ ngầm, không có danh mục. Nền tảng gồm: model gateway (virtual key theo đội, route tách loại việc khỏi model, hạn mức và lớp ưu tiên, dự phòng có kiểm soát, công tắc, sổ chi phí cho chargeback; không retry chồng, không cache câu trả lời); tool/MCP gateway với registry có chủ sở hữu, chính sách theo manifest agent, danh tính người dùng cuối, audit; registry prompt và cấu hình có phiên bản, ghim theo run; cổng phát hành bằng eval, shadow, canary theo khoá ổn định với quay lại tự động; runtime dùng chung (harness, thực thi bền, duyệt, outbox); chuẩn trace gen_ai; danh mục agent với phân mức rủi ro quyết định kiểm soát bắt buộc, tự phục vụ ở mức thấp. Tự xây lớp gắn với nghiệp vụ và quản trị, dùng sản phẩm hoặc dịch vụ quản lý cho lớp hàng hoá (vòng lặp, sandbox). Xây từ trường hợp thật thứ hai, thứ ba.

**Bị trừ điểm:** chỉ nói "một proxy gọi OpenAI/Claude"; không có quản trị và phân mức rủi ro; xây nền tảng khi chưa có agent nào chạy.
:::

:::interview "Nâng cấp model hoặc prompt mà không làm hỏng hệ thống agent đang chạy thế nào?"
**Trả lời tốt:** coi đó là thay đổi hành vi, đi qua cổng phát hành. Với model: đọc hướng dẫn chuyển đổi, test tích hợp mọi lời gọi API (ví dụ model Claude mới từ chối ép gọi tool, bỏ thinking theo ngân sách token, phiên bản API mới từ chối temperature); đo lại token và chi phí (tokenizer có thể khác); chạy regression suite của từng agent với pass^k; rà soát prompt và effort cho model mới; shadow cho agent rủi ro cao; canary theo khoá ổn định với chỉ số nghiệp vụ và quay lại tự động. Model được chọn qua route ở gateway nên đổi và quay lại là cấu hình. Run đang dở giữ model và prompt đã ghim, vì cache và khối thinking gắn với model và hội thoại. Prompt đi cùng quy trình, có phiên bản bất biến và kết quả eval trong registry. Theo dõi lịch ngừng hỗ trợ để nâng cấp chủ động.

**Bị trừ điểm:** "đổi tên model trong config rồi deploy"; chỉ thử tay vài ca; đổi model cho run đang chạy dở.
:::

## Key takeaways

- Nền tảng agent tách việc đội sản phẩm quyết định (agent làm gì) khỏi việc nền tảng bảo đảm (gọi model, quyền, duyệt, đo, phát hành).
- Model gateway: virtual key, route, hạn mức theo đội, ưu tiên, công tắc, sổ chi phí; không retry chồng, không cache câu trả lời.
- Tool gateway và registry MCP áp chính sách theo manifest agent, danh tính người dùng cuối, audit, ghim phiên bản.
- Mọi thay đổi prompt và model qua eval, canary theo khoá ổn định, quay lại bằng cấu hình; run đang dở giữ phiên bản ghim.
- Phân mức rủi ro quyết định kiểm soát bắt buộc; xây nền tảng từ trường hợp thật, dùng dịch vụ cho lớp hàng hoá.
