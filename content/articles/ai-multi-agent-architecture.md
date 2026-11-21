---
id: art-ai-multi-agent-architecture
slug: ai-multi-agent-architecture
title: "Kiến trúc multi-agent: orchestrator-worker, handoff, hợp đồng giao việc và khi nào không nên"
summary: "Khi một agent không đủ: vì sao multi-agent hiệu quả và tốn kém, các kiến trúc orchestrator-worker, phân cấp, pipeline, handoff, bảng chung; hợp đồng giao việc, tổng hợp và kiểm chứng; dựng đội agent CSKH bằng Java."
topic: ai
subtopic: "Multi-agent & Production"
level: advanced
readTimeMin: 39
tags: [multi-agent, orchestrator-worker, subagent, handoff, a2a, delegation]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-26, q-ai-27, q-ai-28]
relatedArticles: [ai-workflow-patterns, ai-context-engineering-memory, ai-agent-planning, ai-mcp, ai-agent-evals-observability, ai-capstone-work-orchestrator]
---

Một agent xử lý được một ticket; nhưng xử lý 300 ticket tồn đọng của tuần, điều tra vì sao khiếu nại tăng, hay chuẩn bị chiến dịch khuyến mãi thì một agent với một context sẽ chậm, tràn context, nhầm lẫn giữa các việc, và phải mang theo mọi tool của mọi việc. Multi-agent là chia công việc cho nhiều agent, mỗi agent một vai, một context, một bộ tool, có agent điều phối giao việc và tổng hợp. Nó có thể tốt hơn rất nhiều, và cũng có thể tốn gấp mười lần mà kém hơn một agent duy nhất. Bài này giúp bạn biết khi nào nên, thiết kế ra sao, và dựng một đội agent CSKH chạy được bằng Java.

## 1. Tổng quan: multi-agent là gì và tại sao cần

Mục này trả lời: bài toán nào vượt sức một agent, multi-agent là gì, dùng vào đâu, và những lập luận ủng hộ lẫn phản đối nó.

### 1.1 Vấn đề cần giải quyết

Đội vận hành **ShopNow** muốn tự động hoá những việc lớn hơn một ticket:

- **Xử lý tồn đọng cuối tuần**: 300 ticket chưa xử lý, mỗi ticket cần tra đơn, tra chính sách, có thể tạo hoàn tiền, soạn trả lời. Một agent làm tuần tự mất nhiều giờ; context chứa kết quả tool của mọi ticket, tới ticket thứ 60 bắt đầu nhầm dữ kiện giữa các ticket (bài 3.1, sự cố 5.4).
- **Điều tra "vì sao khiếu nại tăng 40% tuần này"**: cần nhìn nhiều hướng cùng lúc (theo kho, theo đơn vị vận chuyển, theo sản phẩm, theo phương thức thanh toán); một agent đi lần lượt từng hướng, mỗi hướng đọc hàng trăm ticket.
- **Quyền hạn khác nhau**: việc tra cứu chỉ cần quyền đọc; việc tạo hoàn tiền cần quyền ghi và người duyệt. Một agent "toàn năng" mang mọi tool là vi phạm nguyên tắc quyền tối thiểu.
- **Chi phí không đều**: tra đơn là việc model nhỏ làm tốt; quyết định chính sách và viết báo cáo cần model mạnh. Một agent phải chọn một model cho tất cả.

### 1.2 Multi-agent là gì

**Hệ thống multi-agent** gồm nhiều agent (mỗi agent là một vòng lặp LLM với system prompt, tool và context riêng, bài 2.4) phối hợp để đạt một mục tiêu chung. Dạng phổ biến nhất là **orchestrator-worker**: một **lead agent** hiểu mục tiêu, chia việc, giao cho các **worker** (còn gọi subagent) chạy song song, nhận kết quả, quyết định làm tiếp hay tổng hợp.

Hình dung một ca trực CSKH: trưởng ca nhận lô ticket buổi sáng, phát **phiếu giao việc** cho từng chuyên viên (tra cứu, chính sách, hoàn tiền, soạn thư), mỗi chuyên viên làm ở bàn của mình với tài liệu của mình, nộp lại kết quả ngắn gọn; trưởng ca tổng hợp và báo cáo quản lý. Phép so sánh đúng ở chỗ: mỗi người có bàn riêng (context riêng), quyền riêng (tool riêng), và chất lượng phụ thuộc rất nhiều vào phiếu giao việc. Nó dừng ở chỗ các "chuyên viên" agent không nghe được nhau nói chuyện, không có ký ức chung, và không hỏi lại trưởng ca được trừ khi bạn thiết kế đường cho việc đó.

```text
                       ┌──────────── Lead agent (model mạnh) ────────────┐
   Mục tiêu ─────────► │ hiểu mục tiêu · chia việc · giao việc · tổng hợp │ ──► Kết quả
                       └──────┬──────────────┬──────────────┬────────────┘
             hợp đồng giao việc│              │              │ (song song)
                       ┌───────▼───┐   ┌──────▼─────┐  ┌─────▼──────┐
                       │ Worker A  │   │ Worker B   │  │ Worker C   │
                       │ tra cứu   │   │ chính sách │  │ hoàn tiền  │
                       │ model nhỏ │   │ model nhỏ  │  │ có duyệt   │
                       │ context A │   │ context B  │  │ context C  │
                       └───────────┘   └────────────┘  └────────────┘
                         mỗi worker trả về bản tóm tắt ngắn, không phải toàn bộ quá trình
```

### 1.3 Dùng để làm gì

- **Việc rộng, chia được**: nghiên cứu nhiều nguồn, điều tra nhiều hướng, xử lý lô ticket độc lập.
- **Việc đọc nhiều**: mỗi worker đọc hàng chục nghìn token, chỉ trả lại phần cô đọng (bài 3.1, mục 3.10).
- **Phân quyền và phân vai**: agent tra cứu chỉ đọc; agent hoàn tiền có quyền ghi và cổng duyệt; agent kiểm tra (checker) độc lập với agent làm (maker).
- **Phối hợp giữa các hệ thống**: agent của ShopNow giao việc cho agent của hãng vận chuyển qua giao thức A2A.

Ví dụ thật: hệ thống nghiên cứu của Claude (lead agent lập kế hoạch, nhiều subagent tìm kiếm song song, một agent riêng gắn trích dẫn); các trợ lý lập trình dùng subagent để khám phá codebase mà không làm đầy context chính.

### 1.4 Vì sao chọn multi-agent (và khi nào không)

Hai phía của cuộc tranh luận đều có số liệu và kinh nghiệm thật.

**Lập luận ủng hộ** (Anthropic, bài viết về hệ thống nghiên cứu, 2025): hệ thống multi-agent với lead là Claude Opus 4 và subagent là Claude Sonnet 4 vượt **90,2%** so với một agent Claude Opus 4 trên bộ đánh giá nghiên cứu nội bộ, mạnh nhất ở câu hỏi cần đi nhiều hướng độc lập cùng lúc. Trong phân tích trên bộ BrowseComp, riêng lượng token sử dụng giải thích 80% chênh lệch hiệu năng; multi-agent hiệu quả chủ yếu vì cho phép **dùng nhiều token hơn**, song song, trong các context riêng.

**Lập luận dè dặt**: cũng bài viết đó nêu agent dùng khoảng **4 lần** token so với chat, và multi-agent khoảng **15 lần**; việc phải đủ giá trị để trả cái giá đó. Những việc mà mọi agent cần **chung một ngữ cảnh**, hoặc có nhiều phụ thuộc giữa các agent, không hợp với multi-agent; phần lớn việc lập trình có ít phần song song được hơn nghiên cứu. Cognition (công ty làm agent lập trình Devin) lập luận mạnh hơn trong bài "Don't Build Multi-Agents" (2025): mỗi hành động mang theo những quyết định ngầm; khi các subagent làm song song mà không thấy đầy đủ ngữ cảnh và quyết định của nhau, kết quả của chúng mâu thuẫn và rất khó ghép; họ khuyên dùng một agent chạy tuần tự với kỹ thuật nén context cho đa số trường hợp.

**Kết luận thực dụng**: hai phía không mâu thuẫn mà mô tả hai loại việc khác nhau. Multi-agent thắng ở việc **rộng, đọc nhiều, các phần độc lập** (nghiên cứu, điều tra nhiều hướng, xử lý lô ticket độc lập). Một agent (hoặc workflow) thắng ở việc **liên kết chặt**, nơi mỗi bước phụ thuộc quyết định của bước trước (sửa code, viết một văn bản thống nhất).

| | Một agent | Workflow (bài 2.5) | **Multi-agent** |
|---|---|---|---|
| Context | Một, dễ tràn | Mỗi bước một lần gọi | Mỗi agent một context |
| Song song | Không | Có, theo kế hoạch cố định | Có, theo quyết định của lead |
| Chi phí token | 1× (agent) | Thấp nhất | Nhiều lần hơn |
| Ngữ cảnh chung giữa các phần | Hoàn toàn | Do code truyền | Phải truyền qua hợp đồng giao việc |
| Hợp với | Việc liên kết chặt | Quy trình biết trước | Việc rộng, độc lập, đọc nhiều |

**Khi nào không nên dùng multi-agent:**

- Một agent (có caching, compaction) đã làm được với chất lượng đo được.
- Các phần phụ thuộc chặt vào quyết định của nhau.
- Giá trị của việc không đủ trả chi phí token gấp nhiều lần.
- Chưa có eval và tracing: multi-agent khó gỡ lỗi gấp bội.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Năm mẫu workflow](ai-workflow-patterns) (orchestrator-workers), [Context engineering và memory](ai-context-engineering-memory).

- **Mục 2**: thuật ngữ.
- **Mục 3**: vì sao multi-agent hiệu quả; các kiến trúc orchestrator-worker, phân cấp, pipeline và maker-checker, handoff, bảng chung; hợp đồng giao việc; tổng hợp và kiểm chứng; chi phí và độ trễ; giao tiếp giữa hệ thống qua A2A; các kiểu lỗi.
- **Mục 4**: đội agent CSKH bằng Java (lab10): agent chuyên trách, tool giao việc, lead agent, so sánh chi phí, maker-checker, handoff trong Spring Boot, đưa agent ra ngoài qua A2A.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn quyết định được khi nào cần multi-agent, chọn kiến trúc, viết hợp đồng giao việc tốt và dựng được một đội agent có kiểm soát chi phí.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Lead / orchestrator** | Agent điều phối: chia việc, giao việc, tổng hợp | Trưởng ca CSKH |
| **Worker / subagent** | Agent làm một việc được giao, context riêng | Chuyên viên tra cứu |
| **Agent-as-tool** | Gọi một agent khác như một tool; nhận kết quả, giữ quyền điều khiển | `delegate_task` |
| **Handoff** | Chuyển quyền điều khiển hội thoại sang agent khác | CSKH chuyển cho agent hoàn tiền |
| **Task contract** | Hợp đồng giao việc: mục tiêu, ngữ cảnh, định dạng, ranh giới, ngân sách | Phiếu giao việc |
| **Context isolation** | Mỗi agent chỉ thấy những gì được truyền cho nó | Worker không thấy ticket khác |
| **Fan-out / fan-in** | Giao nhiều việc song song / gom kết quả | 3 worker cùng lúc |
| **Blackboard** | Kho trạng thái chung các agent đọc và ghi | Bảng task trong database |
| **Maker-checker** | Một agent làm, agent khác (hoặc người) kiểm tra | Đề xuất hoàn tiền → kiểm tra chính sách |
| **Coordination overhead** | Chi phí phối hợp: token, độ trễ, lỗi truyền đạt | Lead đọc 10 bản tóm tắt |
| **A2A, Agent Card** | Giao thức agent giao việc cho agent; thẻ mô tả năng lực của agent | Agent của hãng vận chuyển |

**Mô hình tư duy:** coi multi-agent như **một tổ chức nhỏ**. Các vấn đề của tổ chức người đều xuất hiện: giao việc mơ hồ thì làm trùng hoặc làm sai; truyền tin qua nhiều tầng thì méo; hai người cùng quyết định một việc thì mâu thuẫn; không ai chịu trách nhiệm kiểm tra thì lỗi lọt. Thiết kế tốt dùng đúng các công cụ của tổ chức tốt: phân vai rõ, phiếu giao việc đầy đủ, một người chịu trách nhiệm cuối cùng, kiểm tra chéo, và ghi chép vào nơi chung thay vì truyền miệng.

## 3. Cơ chế hoạt động

Mục này giải thích vì sao multi-agent hiệu quả, đi qua từng kiến trúc, rồi tới hợp đồng giao việc, tổng hợp, chi phí, giao tiếp giữa hệ thống và các kiểu lỗi.

### 3.1 Vì sao multi-agent hiệu quả

Bốn cơ chế, theo thứ tự quan trọng:

1. **Nhiều context song song**: mỗi worker có cửa sổ context riêng; tổng lượng "suy nghĩ" vượt xa một context. Đây là lý do chính theo số liệu ở mục 1.4: dùng nhiều token hơn, nhưng mỗi context vẫn gọn.
2. **Nén thông tin**: worker đọc 30.000 token, trả 1.000 token tóm tắt; lead làm việc trên tín hiệu đã cô đọng thay vì dữ liệu thô.
3. **Chuyên môn hoá**: mỗi vai có prompt hẹp, tool tối thiểu, model phù hợp (worker tra cứu dùng model nhỏ, lead dùng model mạnh).
4. **Tách trách nhiệm**: agent làm và agent kiểm tra độc lập; agent có quyền ghi khác agent chỉ đọc.

Cơ chế 1 và 2 cũng giải thích **khi nào không hiệu quả**: nếu các phần cần thấy chi tiết của nhau, việc nén làm mất đúng thông tin cần thiết.

### 3.2 Orchestrator-worker (supervisor)

Kiến trúc phổ biến nhất, mở rộng từ mẫu workflow cùng tên (bài 2.5) bằng cách cho worker là **agent** (có vòng lặp tool) và cho lead quyết định **động** có giao thêm việc không:

1. Lead nhận mục tiêu, lập kế hoạch ngắn (có thể lưu kế hoạch vào bộ nhớ ngoài để không mất khi context dài).
2. Lead giao việc qua tool (agent-as-tool): mỗi lời gọi tạo một worker với hợp đồng giao việc. Nhiều lời gọi trong một lượt chạy song song.
3. Mỗi worker chạy vòng lặp riêng, dùng tool của nó, trả về bản tóm tắt theo định dạng yêu cầu.
4. Lead đọc các bản tóm tắt; nếu thiếu, giao thêm việc; nếu đủ, tổng hợp.
5. Kết quả cuối có thể qua một bước kiểm tra (agent kiểm tra hoặc người).

```flow
title: Lead giao việc song song cho worker và tổng hợp
actors: Lead, Worker tra cứu, Worker chính sách, Worker hoàn tiền
Lead -> Lead: đọc lô 3 ticket, lập kế hoạch ngắn | Lead không tự tra cứu: nó chỉ có tool delegate_task.
Lead -> Worker tra cứu: hợp đồng: tra A1029, A5512, B2210; trả 3 dòng mỗi đơn | Ba lời gọi delegate trong cùng một lượt → chạy song song.
Lead -> Worker chính sách: hợp đồng: quyền lợi khi giao trễ, khi báo đã giao chưa nhận, tai nghe lỗi
Worker tra cứu --> Lead: A1029 kẹt kho từ 13/11; A5512 giao bảo vệ 12/11; B2210 giao 10/11 | Mỗi worker có context riêng, chỉ trả bản tóm tắt.
Worker chính sách --> Lead: trễ ≥ 3 ngày làm việc: huỷ, hoàn 100%; ... (kèm mã mục)
Lead -> Worker hoàn tiền: hợp đồng: tạo hoàn tiền A1029 1.290.000đ, căn cứ [giao-hang#giao-trễ] | Chỉ giao sau khi có kết luận chính sách.
Worker hoàn tiền --> Lead: đã tạo RF-A1029 (chờ duyệt) | Tool có tác dụng phụ đi qua cổng duyệt.
Lead -> Lead: tổng hợp báo cáo 3 ticket + việc cho nhân viên
```

Quyết định thiết kế quan trọng: lead **không có tool nghiệp vụ**, chỉ có tool giao việc. Nếu lead có cả tool tra cứu, nó hay "tự làm cho nhanh", context phình lại và mất lợi ích của kiến trúc.

### 3.3 Phân cấp

Khi việc quá lớn cho một lead (hàng trăm việc con), thêm tầng: lead tổng giao việc cho các lead nhóm, mỗi lead nhóm điều phối worker của mình. Ví dụ: lead chiến dịch khuyến mãi giao cho lead "nội dung", lead "kho vận", lead "CSKH".

Đánh đổi: mỗi tầng thêm một lần nén và một lần truyền đạt, nên thông tin dễ méo (hiệu ứng "tam sao thất bản"); chi phí và độ trễ tăng. Chỉ thêm tầng khi số việc con thật sự vượt khả năng điều phối của một lead, và cho các tầng dưới **ghi kết quả chi tiết ra kho chung** (mục 3.8) để tầng trên đọc nguyên văn khi cần.

### 3.4 Pipeline và maker-checker

**Pipeline**: các agent nối đuôi, đầu ra của agent này là đầu vào agent kia (agent trích xuất → agent đối chiếu chính sách → agent soạn thư). Giống prompt chaining (bài 2.5) nhưng mỗi bước là một agent có tool. Hợp khi thứ tự cố định và mỗi bước cần tự chủ trong phạm vi của nó.

**Maker-checker**: một agent làm (maker), một agent khác kiểm tra (checker) với prompt, đôi khi model, khác; checker có quyền trả lại kèm lý do. Hai agent độc lập ít mắc cùng một lỗi hơn một agent tự kiểm tra mình. Trong tài chính, đây là nguyên tắc **bốn mắt** quen thuộc; với ShopNow: agent đề xuất hoàn tiền, agent chính sách kiểm tra căn cứ, rồi mới tới người duyệt.

### 3.5 Handoff

**Handoff** chuyển **quyền điều khiển** cuộc hội thoại từ agent này sang agent khác: agent CSKH nhận ra khách đòi bồi thường vượt chính sách, chuyển hội thoại cho agent khiếu nại; từ đó agent khiếu nại nói chuyện với khách.

Khác agent-as-tool ở chỗ: với agent-as-tool, agent gọi **giữ quyền** và nhận kết quả về; với handoff, agent gọi **rời khỏi** cuộc hội thoại.

```flow
title: Handoff: chuyển quyền điều khiển hội thoại
actors: Khách, Agent CSKH, Router, Agent khiếu nại
Khách -> Agent CSKH: "Đơn trễ 2 tuần, tôi đòi bồi thường 2 triệu, không thì báo hội người tiêu dùng"
Agent CSKH -> Agent CSKH: tra đơn, tra chính sách: bồi thường ngoài chính sách → không thuộc phạm vi | Agent nhận ra giới hạn của vai mình.
Agent CSKH -> Router: handoff(team=KHIEU_NAI, summary, facts đã xác minh) | Gói bàn giao có cấu trúc, không chỉ "chuyển tiếp".
Router -> Router: ghi chủ sở hữu hội thoại = KHIEU_NAI | Một thời điểm chỉ một agent sở hữu hội thoại.
Router -> Agent khiếu nại: khởi tạo với gói bàn giao + lịch sử rút gọn
Agent khiếu nại --> Khách: "Chào anh, em là bộ phận khiếu nại, em đã xem đơn A1029..." | Khách không phải kể lại từ đầu.
```

Ba điều làm handoff thành công: **gói bàn giao có cấu trúc** (tóm tắt, dữ kiện đã xác minh, việc đã làm, điều khách muốn); **một chủ sở hữu tại một thời điểm** (ghi trong database, không để hai agent cùng trả lời khách); **cho phép trả ngược** (agent khiếu nại trả về CSKH khi vấn đề đã giải quyết).

### 3.6 Bảng chung (blackboard)

Thay vì truyền tin qua tin nhắn, các agent phối hợp qua một **kho trạng thái chung**: bảng task với trạng thái, người nhận, kết quả. Agent nhận việc từ bảng, ghi kết quả vào bảng; agent khác đọc kết quả khi phụ thuộc của nó đã xong. Ưu điểm: trạng thái bền (chạy tiếp được sau sự cố), quan sát được (người nhìn bảng là biết tiến độ), giảm truyền tin qua nhiều tầng. Đây là nền móng của bài 3.3 (kế hoạch là dữ liệu) và 3.4 (trạng thái bền).

### 3.7 Hợp đồng giao việc

Bài học lớn nhất từ hệ thống nghiên cứu của Anthropic: khi lead giao việc mơ hồ ("tìm hiểu về thiếu hụt chip bán dẫn"), các subagent hiểu sai, làm trùng nhau, hoặc bỏ sót; mỗi lần giao việc cần **mục tiêu, định dạng kết quả, hướng dẫn về công cụ và nguồn, và ranh giới rõ ràng**. Áp vào ShopNow thành hợp đồng giao việc:

| Thành phần | Nội dung | Ví dụ |
|---|---|---|
| Mục tiêu | Một việc cụ thể, có tiêu chí xong | "Kết luận tình trạng 3 đơn: trạng thái, ngày hẹn, trễ bao nhiêu ngày" |
| Ngữ cảnh | **Mọi** dữ kiện worker cần (worker không thấy gì khác) | Nội dung ticket, mã đơn, ngày hôm nay |
| Định dạng kết quả | Ngắn, có cấu trúc, dễ tổng hợp | "3 dòng: mã đơn \| trạng thái \| số ngày trễ" |
| Công cụ, nguồn | Dùng gì, ưu tiên gì | "Dùng get_order và get_shipment; không đoán" |
| Ranh giới | Không làm gì | "Không tạo hoàn tiền, không liên hệ khách" |
| Ngân sách | Số bước, tiền | 6 lượt, $0,20 |

Thêm quy tắc **co giãn theo độ phức tạp** ngay trong prompt của lead (Anthropic dùng mức: việc tra cứu đơn giản 1 agent với 3–10 lời gọi tool; so sánh trực tiếp 2–4 subagent, mỗi cái 10–15 lời gọi; nghiên cứu phức tạp hơn 10 subagent). Không có quy tắc này, lead thường giao quá nhiều việc cho câu hỏi đơn giản.

### 3.8 Tổng hợp và kiểm chứng

Tổng hợp là nơi lỗi của cả hệ thống lộ ra:

1. **Bản tóm tắt ngắn, có cấu trúc** giúp lead đọc nhanh; nhưng mỗi lần tóm tắt là một lần có thể mất hoặc méo thông tin.
2. **Ghi chi tiết ra kho chung, truyền tham chiếu**: worker ghi kết quả đầy đủ (bảng, file) và chỉ gửi lead đường dẫn kèm tóm tắt; Anthropic gọi đây là cách giảm "trò chơi truyền tin" (game of telephone). Lead hoặc agent tổng hợp đọc nguyên văn khi cần.
3. **Mâu thuẫn giữa worker**: hai worker kết luận khác nhau về cùng một đơn. Lead phải phát hiện (so khớp theo mã đơn) và giải quyết: giao một worker kiểm tra lại, hoặc chuyển người.
4. **Kiểm chứng kết quả cuối bằng code**: số yêu cầu hoàn tiền trong báo cáo khớp số yêu cầu trong hệ thống; mọi ticket trong lô có dòng kết luận.

### 3.9 Chi phí và độ trễ

Ước tính chi phí của một lô 3 ticket (minh hoạ, đo bằng lab ở mục 4.4):

```text
 Một agent xử lý tuần tự 3 ticket:   ~12 lượt, context lớn dần      → ~$0,40, ~90 giây
 Lead + worker:
   lead: ~4 lượt (giao việc, tổng hợp), context nhỏ                  → ~$0,15
   worker: ~7 lần chạy × 2–4 lượt, phần lớn model nhỏ               → ~$0,20
   tổng                                                              → ~$0,35, ~40 giây (song song)
```

Ba quy luật:

- **Token tổng thường tăng**, vì mỗi worker có system prompt, tool, lịch sử riêng; lợi ích đến từ song song, chất lượng và dùng model rẻ cho worker. Với lô nhỏ, multi-agent có thể đắt hơn.
- **Độ trễ** bằng đường dài nhất qua các đợt giao việc, không phải tổng. Lead chờ cả đợt worker xong mới tiếp tục là nút thắt Anthropic nêu ra: một worker chậm chặn cả hệ thống.
- **Cache**: N worker song song có prompt hơi khác nhau ghi N entry cache riêng và không đọc được của nhau; giữ phần đầu của worker cùng vai **giống hệt nhau** (cùng system, cùng tool), đặt phần riêng (hợp đồng) ở tin nhắn cuối.

### 3.10 Giao tiếp giữa các hệ thống: A2A

Khi agent cần giao việc cho agent **của hệ thống khác** (đội khác, công ty khác, nền tảng khác), không thể gọi nó như một hàm trong cùng tiến trình. **A2A (Agent2Agent)**, giao thức mở hiện thuộc Linux Foundation, bản 1.0 ổn định năm 2026, chuẩn hoá việc này:

1. Mỗi agent công bố **Agent Card**: tên, mô tả năng lực (skill), endpoint, cách xác thực.
2. Agent gọi đọc Agent Card để biết agent kia làm được gì và gọi thế nào.
3. Gửi **task** qua HTTP; task có vòng đời (đã nhận, đang làm, cần thêm input, xong, lỗi), có thể trả kết quả dần.
4. Agent nhận tự quyết định cách làm bằng model và tool riêng; bên gọi không cần biết bên trong.

Ví dụ ShopNow: agent khiếu nại giao task "xác minh đơn A5512 đã giao cho ai, có ảnh xác nhận không" cho agent của hãng vận chuyển. Rủi ro tương ứng trong OWASP Top 10 cho ứng dụng agent là **giao tiếp không an toàn giữa các agent** (ASI07): xác thực hai chiều, phân quyền theo task, coi kết quả từ agent bên ngoài là dữ liệu không tin cậy.

### 3.11 Các kiểu lỗi đặc trưng

| Lỗi | Biểu hiện | Nguyên nhân thường gặp |
|---|---|---|
| Trùng việc | Hai worker tra cùng một đơn | Hợp đồng giao việc mơ hồ, lead không theo dõi việc đã giao |
| Bỏ sót | Ticket thứ 3 không có kết luận | Lead tổng hợp trước khi đủ kết quả |
| Mâu thuẫn | Hai worker kết luận khác nhau; hai agent cùng trả lời khách | Không có chủ sở hữu duy nhất, không đối chiếu |
| Méo thông tin | Báo cáo cuối sai con số | Nén qua nhiều tầng, không truyền tham chiếu |
| Bùng nổ worker | Lead giao 40 việc cho câu hỏi đơn giản | Không có quy tắc co giãn, không có trần |
| Lỗi dây chuyền | Một worker lỗi làm cả lô dừng hoặc sai theo | Không cô lập lỗi; kết quả lỗi được dùng như thật (OWASP ASI08) |
| Quyền vượt mức | Worker tra cứu có tool hoàn tiền | Dùng chung bộ tool cho mọi vai |

## 4. Sử dụng trong thực tế

Mục này dựng đội agent CSKH của ShopNow (lab10): các agent chuyên trách, tool giao việc theo hợp đồng, lead agent xử lý một lô ticket; rồi so sánh chi phí, thêm maker-checker, handoff trong Spring Boot và đưa agent ra ngoài qua A2A.

### 4.1 Agent chuyên trách

Mỗi vai một cấu hình: prompt hẹp, tool tối thiểu, model và effort phù hợp, ngân sách riêng. Dùng lại lớp `Agent` (bài 2.4, đã thêm caching và chạy tool song song):

```java
public static Agent create(Role role, Agent.Approver approver) {
    String common = "\nChỉ làm đúng việc trong <objective>, trong phạm vi <boundaries>. "
            + "Trả kết quả đúng <output_format>, ngắn gọn (dưới 200 từ), nêu rõ điều gì đã xác minh bằng tool.";
    Agent.Limits limits = new Agent.Limits(6, 0.20, Duration.ofMinutes(2));
    return switch (role) {
        case ORDER_ANALYST -> new Agent(Llm.FAST_MODEL, "Bạn là chuyên viên tra cứu đơn hàng của ShopNow." + common,
                List.of(lookup(OrderTools.GET_ORDER), lookup(OrderTools.GET_SHIPMENT)), limits, approver)
                .effort(OutputConfig.Effort.LOW);
        case POLICY_EXPERT -> new Agent(Llm.FAST_MODEL,
                "Bạn là chuyên viên chính sách của ShopNow. Luôn trích mã mục chính sách." + common,
                List.of(lookup(OrderTools.SEARCH_POLICY)), limits, approver)
                .effort(OutputConfig.Effort.LOW);
        case REFUND_OPS -> new Agent(Llm.MODEL,
                "Bạn là chuyên viên tạo yêu cầu hoàn tiền. Chỉ tạo khi dữ kiện trong <context> cho thấy khách đủ "
                        + "điều kiện theo chính sách; nếu không, trả lời KHONG_TAO kèm lý do." + common,
                List.of(lookup(OrderTools.GET_ORDER), SupportAgentTools.CREATE_REFUND), limits, approver);
        // CUSTOMER_WRITER, REPORTER: model mạnh, không có tool
        // ...
    };
}
```

Bảng phân vai:

| Vai | Model | Tool | Quyền |
|---|---|---|---|
| ORDER_ANALYST | Nhỏ | get_order, get_shipment | Chỉ đọc |
| POLICY_EXPERT | Nhỏ | search_policy | Chỉ đọc |
| REFUND_OPS | Mạnh | get_order, create_refund_request | Ghi, có duyệt |
| CUSTOMER_WRITER | Mạnh | Không | Không |
| REPORTER | Mạnh | Không | Không |

Quyết định: model nhỏ cho vai tra cứu (việc đơn giản, khối lượng lớn); model mạnh cho vai ra quyết định có hậu quả và vai viết; **chỉ REFUND_OPS có tool ghi**, đúng nguyên tắc quyền tối thiểu.

### 4.2 Hợp đồng giao việc và tool `delegate_task`

Hợp đồng là một record; tool giao việc có schema đúng với các trường của hợp đồng, nên lead **buộc phải** điền đủ mục tiêu, ngữ cảnh, định dạng và ranh giới:

```java
public record TaskContract(Role role, String objective, String context, String outputFormat, String boundaries) {
    public String render() {
        return """
                <objective>%s</objective>
                <context>%s</context>
                <output_format>%s</output_format>
                <boundaries>%s</boundaries>""".formatted(objective, context, outputFormat, boundaries);
    }
}

public String run(Map<String, Object> a) {                        // thực thi delegate_task
    TaskContract contract = new TaskContract(Role.valueOf((String) a.get("role")),
            (String) a.get("objective"), (String) a.get("context"),
            (String) a.get("output_format"), (String) a.get("boundaries"));
    Agent.Result r = Specialists.create(contract.role(), approver).run(contract.render());
    workerUsd.add(r.usd());
    String body = r.outcome() == Agent.Outcome.DONE ? r.answer()
            : "Worker dừng với " + r.outcome() + "; việc chưa xong. Trace: " + r.trace();
    String clipped = body.length() > 2_000 ? body.substring(0, 2_000) + " …(đã cắt)" : body;   // giới hạn trả về lead
    return "[" + contract.role() + " | " + r.outcome() + " | " + r.steps() + " bước]\n" + clipped;
}
```

Các điểm quyết định:

- **Schema ép hợp đồng đầy đủ**: tool có strict và mọi trường bắt buộc (`ToolSpec`); lead không thể giao việc chỉ bằng một câu.
- **Worker không thành công vẫn trả về**, kèm outcome và trace, thay vì ném lỗi: lead biết việc chưa xong và quyết định giao lại hay báo người. Đây là cô lập lỗi: một worker hỏng không làm cả lô hỏng.
- **Giới hạn kích thước kết quả** trả về lead, giữ context của lead gọn.
- **Đếm chi phí worker riêng** để biết tổng chi phí thật của cả đội.

### 4.3 Lead agent

Lead chỉ có một tool (`delegate_task`) và một system prompt mô tả đội, quy tắc giao việc và định dạng báo cáo:

```text
<role>
Bạn là trưởng ca CSKH của ShopNow, điều phối một đội agent chuyên trách để xử lý một lô ticket.
Bạn KHÔNG tự tra cứu; bạn giao việc bằng delegate_task và tổng hợp kết quả.
</role>
<how_to_delegate>
- Mỗi lần giao: mục tiêu cụ thể, toàn bộ dữ kiện worker cần trong context (worker không thấy gì khác),
  định dạng kết quả, ranh giới (không làm gì).
- Việc độc lập thì giao song song trong cùng một lượt (gọi nhiều delegate_task một lúc).
- Không giao lại việc đã có kết quả. Tối đa 3 lần giao cho mỗi ticket.
</how_to_delegate>
```

Lớp `Agent` chạy các lời gọi tool của một lượt **song song** trên virtual thread, nên khi lead gọi ba `delegate_task` cùng lúc, ba worker chạy đồng thời. Trace một lần chạy với 3 ticket (minh hoạ):

```text
1. delegate_task{role=ORDER_ANALYST, objective=Kết luận tình trạng 3 đơn A1029, A5512, B2210...} -> [ORDER_ANALYST | DONE | 2 bước] ...
1. delegate_task{role=POLICY_EXPERT, objective=Quyền lợi cho 3 tình huống: giao trễ..., đã giao chưa nhận..., tai nghe lỗi...} -> [POLICY_EXPERT | DONE | 3 bước] ...
2. delegate_task{role=REFUND_OPS, objective=Tạo hoàn tiền A1029 1.290.000đ, căn cứ [giao-hang#giao-trễ]...} -> [REFUND_OPS | DONE | 2 bước] ...
2. delegate_task{role=CUSTOMER_WRITER, objective=Soạn trả lời cho T-2002 và T-2003...} -> [CUSTOMER_WRITER | DONE | 1 bước] ...
3. delegate_task{role=CUSTOMER_WRITER, objective=Soạn trả lời cho T-2001, đã tạo RF-A1029 chờ duyệt...} -> ...
4. trả lời cuối
```

Đọc trace: đợt 1 có hai việc độc lập chạy song song; đợt 2 hoàn tiền chỉ sau khi có kết luận chính sách (đúng quy tắc trong prompt), song song với soạn thư cho hai ticket không cần hoàn tiền; đợt 3 soạn thư cho ticket còn lại sau khi biết mã yêu cầu. Lead tự suy ra thứ tự phụ thuộc này; bài 3.3 biến nó thành **kế hoạch tường minh** mà code kiểm tra được.

### 4.4 So sánh chi phí và chất lượng với một agent

Chạy cùng lô bằng `SupportAgent` (một agent, tuần tự) và bằng đội agent, mỗi cách 3 lần (minh hoạ; đo lại bằng lab):

| | Một agent | Đội agent |
|---|---|---|
| Thời gian | ~90 giây | ~40 giây |
| Chi phí | ~$0,40 | ~$0,35 (lead $0,15 + worker $0,20) |
| Đúng hành động (3 ticket × 3 lần) | 8/9 | 9/9 |
| Context lớn nhất | ~45.000 token | ~9.000 token (lead) |

Với lô 3 ticket, khác biệt nhỏ. Lợi thế của đội agent tăng theo kích thước lô: context của một agent tăng tuyến tính theo số ticket (và chất lượng giảm), còn context của lead tăng theo số bản tóm tắt ngắn; worker luôn nhỏ. Nhưng đừng tin con số này cho bài toán của bạn: đo trên dữ liệu và kích thước lô thật.

### 4.5 Maker-checker cho hoàn tiền

Đưa agent kiểm tra vào giữa đề xuất và người duyệt: REFUND_OPS đề xuất (chưa gọi tool ghi), POLICY_EXPERT kiểm tra căn cứ độc lập, chỉ khi đạt mới tạo yêu cầu và gửi người duyệt (rút gọn; `policyText`, `escalate` là hàm của service):

```java
public record RefundProposal(String orderId, long amountVnd, String policyRef, String reasoning) {}
public record CheckResult(boolean approved, @JsonPropertyDescription("Lý do nếu không đạt") String reason) {}

RefundProposal p = Llm.structured(RefundProposal.class, Llm.MODEL, MAKER_PROMPT, caseFacts);   // maker: chỉ đề xuất
CheckResult c = Llm.structured(CheckResult.class, Llm.MODEL, """
        Bạn là người kiểm tra độc lập. Đối chiếu đề xuất hoàn tiền với chính sách được trích và dữ kiện đơn.
        Không đạt nếu: căn cứ không khớp tình huống, số tiền vượt giá trị đơn, đơn không thuộc khách.""",
        "<proposal>" + p + "</proposal>\n<policy>" + policyText(p.policyRef()) + "</policy>\n<order>" + order + "</order>");
if (c.approved()) {
    ShopNowData.createRefundRequest(p.orderId(), p.amountVnd(), p.reasoning());   // vẫn chỉ là CHỜ DUYỆT
} else {
    escalate(caseId, "Kiểm tra không đạt: " + c.reason());
}
```

Checker nhận **chính văn bản chính sách** được trích (tra lại bằng code theo mã), không nhận lập luận của maker như sự thật. Kiểm tra số tiền và chủ đơn vẫn nằm trong code (`createRefundRequest`); checker LLM bổ sung cho phần cần hiểu ngôn ngữ (căn cứ có khớp tình huống không).

### 4.6 Handoff trong Spring Boot

Handoff cần trạng thái bền: ai đang sở hữu hội thoại, gói bàn giao là gì. Một bảng và một service (rút gọn; `AgentFactory`, `Json` là lớp tiện ích của ứng dụng):

```java
public record Handoff(String conversationId, String fromAgent, String toAgent,
                      String summary, List<String> verifiedFacts, List<String> actionsTaken, String customerWants) {}

@Service
public class ConversationRouter {
    private final JdbcTemplate jdbc;
    private final Map<String, AgentFactory> agents;            // "CSKH", "KHIEU_NAI", ...

    public ConversationRouter(JdbcTemplate jdbc, Map<String, AgentFactory> agents) {
        this.jdbc = jdbc;
        this.agents = agents;
    }

    @Transactional
    public void handoff(Handoff h) {
        int updated = jdbc.update("""
                UPDATE conversation SET owner_agent = ?, owner_since = now()
                WHERE id = ? AND owner_agent = ?""", h.toAgent(), h.conversationId(), h.fromAgent());
        if (updated == 0) {
            throw new IllegalStateException("Hội thoại không còn thuộc " + h.fromAgent());   // chống hai agent cùng chuyển
        }
        jdbc.update("INSERT INTO handoff_log(conversation_id, from_agent, to_agent, payload) VALUES (?,?,?,?::jsonb)",
                h.conversationId(), h.fromAgent(), h.toAgent(), Json.write(h));
    }

    public Agent.Result onCustomerMessage(String conversationId, String message) {
        String owner = jdbc.queryForObject("SELECT owner_agent FROM conversation WHERE id = ?", String.class, conversationId);
        return agents.get(owner).forConversation(conversationId).run(message);   // chỉ chủ sở hữu trả lời khách
    }
}
```

Điểm quyết định: `UPDATE ... WHERE owner_agent = ?` là **kiểm tra-và-đặt** nguyên tử, bảo đảm tại một thời điểm chỉ một agent sở hữu hội thoại (chống sự cố hai agent cùng trả lời khách); `handoff_log` lưu gói bàn giao để audit và để agent nhận khởi tạo context từ đó; tool `handoff_to` của agent CSKH gọi `handoff(...)` và kết thúc vòng lặp của nó.

### 4.7 Đưa agent ra ngoài qua A2A

Khi hãng vận chuyển muốn agent của họ hỏi trạng thái khiếu nại bên ShopNow (hoặc ngược lại), đội nền tảng của ShopNow công bố một agent qua A2A thay vì mở thẳng API nội bộ:

1. Viết **Agent Card** mô tả các năng lực công khai (ví dụ "tra trạng thái khiếu nại giao hàng theo mã vận đơn"), endpoint, phương thức xác thực (OAuth client credentials cho từng đối tác).
2. Endpoint A2A nhận task, kiểm tra danh tính đối tác và phạm vi, chuyển cho một agent nội bộ **chỉ đọc**, chỉ thấy dữ liệu của đối tác đó.
3. Kết quả trả về là dữ liệu tối thiểu; mọi nội dung đến từ agent đối tác được coi là không tin cậy (có thể chứa prompt injection) trước khi đưa vào context của agent nội bộ.
4. Audit mọi task theo đối tác; rate limit theo đối tác.

Dùng SDK A2A chính thức (có cho Java và các ngôn ngữ phổ biến) thay vì tự cài giao thức; khái niệm Agent Card và vòng đời task ổn định từ bản 1.0, chi tiết trường dữ liệu theo tài liệu của phiên bản bạn dùng.

### 4.8 Thực hành

**Lab 10** (gói `com.shopnow.ai.lab10`):

1. Chạy `LeadAgent` với lô 3 ticket. Ghi trace, số lần giao việc, chi phí lead và worker, kết quả hoàn tiền.
2. Chạy `SupportAgent` (lab06) lần lượt cho 3 ticket; so sánh thời gian, chi phí, độ đúng như bảng mục 4.4.
3. Sửa prompt lead, bỏ phần `how_to_delegate`. Chạy 3 lần; quan sát chất lượng hợp đồng giao việc và việc trùng lặp.
4. Mở rộng lô lên 9 ticket (lặp lại với biến thể). Context lớn nhất của lead và của một agent đơn thay đổi thế nào?
5. Cài maker-checker cho hoàn tiền như mục 4.5; tạo một ca cố ý sai (đề xuất hoàn tiền cho tai nghe B2210 không đủ căn cứ) và xác nhận checker chặn.
6. Thêm tool `handoff_to(team, summary)` cho `SupportAgent` và một bảng `conversation` trong bộ nhớ (Map) với kiểm tra-và-đặt như mục 4.6.

**Hoàn thành khi:** đội agent của bạn xử lý đúng cả lô, chạy song song những việc độc lập, chỉ vai có quyền mới tạo hoàn tiền, có maker-checker chặn đề xuất sai, và bạn có bảng so sánh chi phí, thời gian, độ đúng với một agent.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây là lý do nhiều đội quay về một agent sau khi thử multi-agent.

### 5.1 Worker làm trùng hoặc lạc đề vì giao việc mơ hồ

**Triệu chứng:** ba worker cùng tra đơn A1029; không ai tra B2210; báo cáo có ticket thiếu kết luận.

**Nguyên nhân:** lead giao việc bằng một câu ("kiểm tra các đơn trong ticket"), không nói rõ phạm vi của từng worker.

**Cách phát hiện:** đếm lời gọi tool trùng tham số giữa các worker trong một lần chạy; kiểm tra bằng code mọi ticket đều có kết luận.

**Cách sửa:** hợp đồng giao việc có schema đầy đủ (mục 3.7, 4.2); quy tắc giao việc trong prompt lead; kiểm tra độ phủ bằng code trước khi tổng hợp.

### 5.2 Lead giao quá nhiều việc

**Triệu chứng:** câu hỏi "đơn A1029 đâu rồi" sinh 8 worker; chi phí gấp 20 lần một agent.

**Nguyên nhân:** prompt lead không có quy tắc co giãn theo độ phức tạp; không có trần số worker.

**Cách phát hiện:** phân phối số worker mỗi yêu cầu; so với độ phức tạp của yêu cầu.

**Cách sửa:** quy tắc co giãn trong prompt; trần số lần giao việc (trong harness, không chỉ trong prompt); routing (bài 2.5) để việc đơn giản không bao giờ tới lead.

### 5.3 Hai agent cùng trả lời khách

**Triệu chứng:** khách nhận hai tin nhắn mâu thuẫn trong một phút: "yêu cầu hoàn tiền đã được tạo" và "rất tiếc đơn chưa đủ điều kiện".

**Nguyên nhân:** handoff không có chủ sở hữu duy nhất; agent CSKH tiếp tục xử lý sau khi đã chuyển cho agent khiếu nại.

**Cách phát hiện:** log tin nhắn gửi khách theo agent và hội thoại; cảnh báo khi hai agent gửi cho cùng hội thoại trong một khoảng ngắn.

**Cách sửa:** chủ sở hữu hội thoại trong database với kiểm tra-và-đặt (mục 4.6); chỉ chủ sở hữu được gọi tool gửi tin cho khách; agent chuyển giao kết thúc vòng lặp ngay.

### 5.4 Thông tin méo qua nhiều tầng

**Triệu chứng:** báo cáo tuần nói "7 yêu cầu hoàn tiền tổng 4,2 triệu"; hệ thống có 6 yêu cầu tổng 3,9 triệu.

**Nguyên nhân:** worker tóm tắt, lead nhóm tóm tắt lại, lead tổng tóm tắt lần nữa; con số bị làm tròn, gộp, nhầm.

**Cách phát hiện:** kiểm chứng con số trong báo cáo cuối với dữ liệu hệ thống bằng code.

**Cách sửa:** worker ghi kết quả chi tiết ra kho chung, truyền tham chiếu (mục 3.8); số liệu trong báo cáo lấy bằng truy vấn, không qua LLM tóm tắt; giảm số tầng.

### 5.5 Lỗi dây chuyền

**Triệu chứng:** worker tra cứu gặp lỗi tool và trả về "đơn không tồn tại" cho cả 3 đơn; lead kết luận cả 3 ticket là gian lận và chuyển pháp chế.

**Nguyên nhân:** lỗi hệ thống (order-service sập) được worker diễn giải thành kết luận nghiệp vụ; lead tin kết quả worker như sự thật.

**Cách phát hiện:** kết quả worker kèm outcome và tỉ lệ lỗi tool; cảnh báo khi một vai có tỉ lệ lỗi tool tăng đột biến.

**Cách sửa:** phân biệt lỗi hệ thống với kết quả nghiệp vụ trong tool (bài 2.1, mục 3.4); worker báo "không xác minh được" thay vì kết luận; lead không ra quyết định có hậu quả khi kết quả đầu vào kèm lỗi; cầu dao tạm dừng đội khi phụ thuộc lỗi.

:::pitfall Multi-agent nhân lên mọi lỗi của một agent
Một agent bịa ra một dữ kiện thì sai một câu trả lời; trong đội agent, dữ kiện bịa đó được tóm tắt, truyền tiếp và làm căn cứ cho quyết định của agent khác. Kiểm chứng bằng code ở các điểm ra quyết định, và đừng xây multi-agent trước khi agent đơn đã có eval tốt.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các kiến trúc để chọn theo bài toán.

| Kiến trúc | Hợp với | Ưu | Nhược |
|---|---|---|---|
| Một agent + compaction | Việc liên kết chặt (sửa code, văn bản thống nhất) | Ngữ cảnh đầy đủ, ít lỗi phối hợp | Tuần tự, context lớn |
| Orchestrator-worker | Việc rộng, các phần độc lập | Song song, context gọn, chuyên môn hoá | Token tăng, phụ thuộc chất lượng giao việc |
| Phân cấp | Rất nhiều việc con | Mở rộng quy mô | Méo thông tin, đắt, chậm |
| Pipeline / maker-checker | Thứ tự cố định, cần kiểm tra độc lập | Rõ trách nhiệm, bắt lỗi chéo | Độ trễ cộng dồn |
| Handoff | Hội thoại chuyển giữa các bộ phận | Mỗi agent chuyên một miền | Cần quản lý chủ sở hữu |
| Bảng chung | Việc dài, nhiều agent, cần chạy tiếp sau sự cố | Bền, quan sát được | Thêm hạ tầng |
| A2A | Agent khác hệ thống, khác tổ chức | Chuẩn mở, không lộ bên trong | Bảo mật, độ trễ mạng |

| Quyết định | Khi nào |
|---|---|
| **Dùng** multi-agent | Việc rộng, đọc nhiều, chia được thành phần độc lập, đủ giá trị trả chi phí token |
| **Cân nhắc** | Cần tách quyền hoặc kiểm tra độc lập (maker-checker) dù việc không lớn |
| **Không dùng** | Một agent đã đạt; các phần phụ thuộc chặt; chưa có eval và tracing |

## 7. Vận hành production

Mục này liệt kê những gì cần quan sát cho một đội agent.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Chi phí mỗi mục tiêu (lead + mọi worker) | Chi phí thật của đội | Vượt 2 lần trung bình |
| Số worker mỗi mục tiêu, theo loại mục tiêu | Phát hiện giao việc thừa | Câu hỏi đơn giản > 1 worker |
| Tỉ lệ worker không DONE theo vai | Vai nào yếu, phụ thuộc nào lỗi | > 10% |
| Lời gọi tool trùng giữa worker | Giao việc chồng lấn | > 5% |
| Độ trễ theo đợt giao việc | Worker chậm chặn cả đội | p95 của đợt > 2 lần p50 |
| Sai lệch giữa báo cáo và dữ liệu hệ thống | Méo thông tin | Bất kỳ |

Checklist:

- Mỗi vai: prompt, tool, model, ngân sách riêng; quyền tối thiểu.
- Hợp đồng giao việc có schema; trần số worker trong harness.
- Trace nối lead với mọi worker (một trace id, bài 3.5); chi phí cộng dồn cả đội.
- Chủ sở hữu duy nhất cho mọi hội thoại với khách; kiểm chứng kết quả cuối bằng code.
- Eval cho từng vai và cho cả đội; so với baseline một agent.

## 8. Góc phỏng vấn

Câu hỏi multi-agent ở vòng Senior thường mở ("bạn thiết kế hệ thống agent cho ... thế nào") và người phỏng vấn chờ xem bạn có biết cái giá của nó không.

:::interview "Khi nào nên dùng multi-agent, khi nào không?"
**Trả lời tốt:** multi-agent hiệu quả nhờ nhiều context song song (dùng được nhiều token hơn một context), nén thông tin qua bản tóm tắt của worker, chuyên môn hoá vai (prompt, tool, model riêng) và tách trách nhiệm. Anthropic đo được hệ thống nghiên cứu multi-agent vượt 90,2% so với một agent trên bộ đánh giá nội bộ, nhưng tốn khoảng 15 lần token so với chat (agent đơn khoảng 4 lần). Nó hợp việc rộng, đọc nhiều, chia được thành phần độc lập. Không hợp việc liên kết chặt, nơi các phần cần thấy quyết định của nhau; Cognition lập luận rằng khi đó các subagent đưa ra quyết định ngầm mâu thuẫn, nên dùng một agent tuần tự với nén context. Tôi bắt đầu bằng một agent hoặc workflow có eval, chỉ chuyển sang multi-agent khi đo thấy giới hạn của context hoặc độ trễ là nút thắt, và việc đủ giá trị.

**Bị trừ điểm:** "nhiều agent luôn tốt hơn"; không nhắc chi phí token; không nêu được loại việc không hợp.
:::

:::interview "Agent giao việc cho agent khác thế nào để không trùng việc, không mất ngữ cảnh?"
**Trả lời tốt:** dùng hợp đồng giao việc có cấu trúc, ép bằng schema của tool giao việc: mục tiêu cụ thể có tiêu chí xong, toàn bộ ngữ cảnh worker cần (vì worker không thấy gì khác), định dạng kết quả, hướng dẫn công cụ và nguồn, ranh giới, ngân sách. Lead có quy tắc co giãn số worker theo độ phức tạp và trần cứng trong harness. Việc độc lập giao song song; việc phụ thuộc giao sau khi có kết quả. Worker trả bản tóm tắt ngắn kèm outcome; chi tiết ghi ra kho chung và truyền tham chiếu để tránh méo qua nhiều tầng. Lead kiểm tra độ phủ và mâu thuẫn bằng code trước khi tổng hợp. Với hội thoại, handoff có gói bàn giao và một chủ sở hữu duy nhất trong database.

**Bị trừ điểm:** "lead gửi nhiệm vụ cho worker" mà không nói nội dung giao việc; để worker dùng chung mọi tool; không nói cách xử lý worker thất bại.
:::

## Key takeaways

- Multi-agent hiệu quả nhờ nhiều context song song, nén qua tóm tắt và chuyên môn hoá; cái giá là token gấp nhiều lần.
- Hợp việc rộng, đọc nhiều, các phần độc lập; việc liên kết chặt nên dùng một agent tuần tự hoặc workflow.
- Hợp đồng giao việc có schema: mục tiêu, ngữ cảnh đầy đủ, định dạng, ranh giới, ngân sách; trần số worker trong harness.
- Mỗi vai quyền tối thiểu; maker-checker cho hành động có hậu quả; một chủ sở hữu duy nhất cho mỗi hội thoại.
- Ghi chi tiết ra kho chung, kiểm chứng kết quả cuối bằng code, trace nối mọi agent; đừng làm multi-agent trước khi có eval.
