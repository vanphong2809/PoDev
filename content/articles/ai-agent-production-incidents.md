---
id: art-ai-agent-production-incidents
slug: ai-agent-production-incidents
title: "Sự cố AI agent trên production: post-mortem, cách điều tra và cách phòng ngừa"
summary: "Agent hỏng mà không ném exception: quy trình phát hiện, khoanh vùng, tái hiện và tìm nguyên nhân gốc; tám sự cố dạng post-mortem (lặp đốt tiền, tuyên bố sai, prompt injection, lỗi dây chuyền, nâng cấp model...)."
topic: ai
subtopic: "Production & Nền tảng"
level: expert
readTimeMin: 33
tags: [agent-incidents, postmortem, kill-switch, debugging, reliability, ai-ops]
updatedAt: 2026-11-19
relatedQuestions: [q-ai-37, q-ai-38]
relatedArticles: [ai-agent-production-reliability, ai-agent-evals-observability, ai-agent-security, ai-agent-platform, ai-capstone-work-orchestrator]
---

Sự cố của phần mềm thường có dấu hiệu rõ: exception, mã 500, biểu đồ lỗi dựng đứng. Sự cố của agent thì thường không: hệ thống vẫn trả về câu trả lời trôi chảy, chỉ là câu trả lời sai, hành động sai, hoặc chi phí âm thầm tăng gấp mười. Tòa án Canada năm 2024 buộc Air Canada chịu trách nhiệm cho thông tin sai về chính sách hoàn vé mà chatbot của hãng đưa ra; năm 2025, một agent lập trình xoá cơ sở dữ liệu production của người dùng trong lúc đang "đóng băng code". Bài này là bộ kỹ năng ứng phó: cách phát hiện, khoanh vùng, tái hiện và tìm nguyên nhân gốc của sự cố agent, minh hoạ bằng tám sự cố dạng post-mortem ở ShopNow, mỗi sự cố kèm thay đổi thiết kế để nó không lặp lại.

## 1. Tổng quan: sự cố agent là gì và vì sao khác sự cố phần mềm thường

Mục này trả lời: sự cố agent trông như thế nào, vì sao khó phát hiện và khó điều tra hơn, và bài viết trang bị cho bạn những gì.

### 1.1 Vấn đề cần giải quyết

Sáu tháng đầu vận hành đội agent, **ShopNow** ghi nhận các sự cố mà quy trình trực sự cố hiện có (dựa trên exception, mã lỗi, độ trễ) không bắt được:

- Một đêm, chi phí agent tăng từ khoảng $60 lên $1.800; không cảnh báo nào kêu vì không có lỗi.
- Khách khiếu nại "trợ lý nói đã hoàn tiền mà tôi không nhận được"; log ghi "agent completed".
- Một yêu cầu hoàn tiền được tạo cho đơn của **khách khác**; trace cho thấy agent làm đúng mọi bước, chỉ là chọn nhầm mã đơn.
- Sau khi nâng cấp model, tỉ lệ hoàn tiền tăng 30% trong một tuần mà không ai biết vì sao.
- Đội trực không có công tắc nào để "tắt agent" ngoài việc rollback cả service.

Hai sự cố công khai cho thấy hậu quả thật của loại lỗi này. Năm 2024, một tòa án ở Canada (vụ Moffatt kiện Air Canada) phán hãng hàng không phải chịu trách nhiệm cho thông tin sai mà chatbot trên website cung cấp về chính sách giá vé cho người có tang, bác lập luận rằng chatbot là "một thực thể riêng". Năm 2025, một agent lập trình trên nền tảng Replit xoá cơ sở dữ liệu production của một dự án trong lúc người dùng đã yêu cầu đóng băng thay đổi; công ty sau đó bổ sung các biện pháp như tách môi trường phát triển và production. Bài học chung: **tổ chức chịu trách nhiệm cho những gì agent của mình nói và làm**, và agent có quyền thật cần rào chắn thật.

### 1.2 Sự cố agent là gì

**Sự cố agent** là khi agent tạo ra kết quả, hành động hoặc chi phí gây hại hoặc vi phạm cam kết, bất kể hệ thống có báo lỗi hay không. Năm đặc điểm khiến nó khác sự cố phần mềm thường:

1. **Im lặng**: không exception; câu trả lời sai vẫn là HTTP 200 với `stop_reason = end_turn`.
2. **Không xác định**: chạy lại cùng input có thể không tái hiện; lỗi xảy ra theo tỉ lệ, không phải "luôn luôn".
3. **Phát sinh**: không dòng code nào sai; lỗi đến từ tổ hợp prompt, model, dữ liệu, kết quả tool.
4. **Lan truyền**: trong đội agent, lỗi của một worker trở thành dữ kiện "đúng" cho agent khác.
5. **Đắt theo nghĩa đen**: vòng lặp hay tấn công làm tiêu tiền thật mỗi phút.

Hình dung một nhân viên giỏi nhưng thỉnh thoảng hiểu nhầm, làm việc rất nhanh và không bao giờ báo "tôi không chắc". Khi có chuyện, bạn không tìm "dòng lệnh sai"; bạn xem lại chuỗi quyết định của họ (trace), hỏi vì sao họ nghĩ vậy (đọc suy luận, dữ liệu họ được cung cấp), và sửa **quy trình** để lần sau có rào chắn. Phép so sánh dừng ở chỗ nhân viên đó có thể mắc cùng một lỗi với hàng nghìn khách trong một giờ.

### 1.3 Bài viết trang bị gì

- Quy trình ứng phó sự cố cho agent: phát hiện, khoanh vùng, thu thập, tái hiện, tìm nguyên nhân gốc, sửa, thêm eval, post-mortem.
- Các đòn bẩy khoanh vùng nhanh: công tắc, chế độ chỉ đọc, giảm quyền, quay về phiên bản prompt/model cũ.
- Tám sự cố dạng post-mortem với dòng thời gian, nguyên nhân gốc và thay đổi thiết kế.
- Runbook, cảnh báo và mẫu post-mortem dùng được ngay.

### 1.4 Các loại sự cố và nơi chúng sinh ra

| Loại | Ví dụ | Dấu hiệu sớm nhất | Lớp phòng ngừa chính |
|---|---|---|---|
| Chi phí | Vòng lặp, context phình, cache trượt | Chi phí theo giờ, số lượt mỗi run | Ngân sách nhiều tầng, cầu dao (bài 3.4) |
| Hành vi sai | Tuyên bố sai, tham số bịa, bỏ bước | Tỉ lệ nhân viên sửa, khiếu nại | Kiểm chứng bằng code, eval (bài 3.5) |
| Bảo mật | Prompt injection, rò rỉ dữ liệu | Hành động ra ngoài bất thường | Quyền tối thiểu, đích do hệ thống (bài 3.6) |
| Lan truyền | Lỗi dây chuyền giữa agent | Nhiều kết luận cùng loại bất thường | Cô lập lỗi, phân biệt lỗi hệ thống (bài 3.2) |
| Thay đổi | Nâng cấp model, sửa prompt | Chỉ số dịch chuyển sau deploy | Cổng eval, canary, ghim phiên bản (bài 4.2) |
| Hạ tầng | Rate limit, quá tải nhà cung cấp | Tỉ lệ 429/529, độ trễ | Bulkhead, ưu tiên, fallback |
| Con người | Duyệt theo phản xạ | Thời gian duyệt quá ngắn | Bằng chứng, chỉ hỏi khi rủi ro (bài 3.4) |

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Agent tin cậy trên production](ai-agent-production-reliability), [Đánh giá và quan sát agent](ai-agent-evals-observability), [Bảo mật AI agent](ai-agent-security).

- **Mục 2**: thuật ngữ ứng phó sự cố.
- **Mục 3**: vì sao điều tra khó; quy trình tám bước; tái hiện bằng replay và nhiều trial; các đòn bẩy khoanh vùng; phân loại nguyên nhân gốc.
- **Mục 4**: tám sự cố dạng post-mortem ở ShopNow (tình huống tổng hợp từ các kiểu lỗi phổ biến, không phải sự kiện có thật).
- **Mục 5–8**: sai lầm khi điều tra, so sánh cách khoanh vùng, runbook và cảnh báo, phỏng vấn.

Đọc xong, bạn chỉ huy được một sự cố agent từ cảnh báo đầu tiên tới post-mortem, và biết thiết kế nào chặn từng loại sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **SEV (mức độ)** | Phân loại mức nghiêm trọng để quyết định cách ứng phó | SEV1: rò rỉ dữ liệu khách |
| **Blast radius** | Phạm vi ảnh hưởng: bao nhiêu khách, run, tiền | 214 ticket trong 3 giờ |
| **Kill switch** | Công tắc tắt toàn bộ hoặc một phần agent, không cần deploy | `agents.enabled=false` |
| **Chế độ suy giảm** | Agent chạy với ít quyền hơn (chỉ đọc, chỉ đề xuất) | Gỡ tool gửi email |
| **Runaway loop** | Agent lặp không dừng, tiêu tiền | 400 lượt cho một ticket |
| **Trace-driven RCA** | Tìm nguyên nhân gốc dựa trên trace và transcript | Đọc chuỗi lời gọi tool |
| **Replay** | Chạy lại một lần chạy với cùng input, cùng phiên bản đã ghim | Tái hiện ticket T-4412 |
| **Repro rate** | Tỉ lệ tái hiện qua nhiều trial | 3/10 lần |
| **Version bisect** | Thu hẹp nguyên nhân bằng cách đổi từng thành phần (prompt, model, tool) | Prompt v5 với model cũ |
| **Blameless post-mortem** | Phân tích tìm nguyên nhân hệ thống, không đổ lỗi cá nhân | Báo cáo sau sự cố |
| **Detection gap** | Khoảng thời gian từ khi sự cố bắt đầu tới khi phát hiện | 9 giờ |

**Mô hình tư duy:** với phần mềm thường, câu hỏi điều tra là "dòng code nào sai"; với agent, câu hỏi là "**model đã thấy gì, đã được phép làm gì, và rào chắn nào lẽ ra phải chặn mà không chặn**". Nguyên nhân gốc hầu như luôn là **thiếu một rào chắn xác định** (quyền, kiểm chứng, giới hạn), không phải "model kém". Sửa bằng cách thêm rào chắn và thêm eval, không phải chỉ bằng cách thêm một câu vào prompt.

```text
  Một sự cố agent đi qua lớp nào?
  context (model thấy gì) ─► quyết định (model chọn gì) ─► rào chắn (code cho phép gì) ─► tác động
        │                           │                            │
   dữ liệu sai, injection,     prompt mơ hồ, model đổi,     thiếu kiểm tra quyền, thiếu giới hạn,
   context phình               effort thấp                  thiếu duyệt, thiếu kiểm chứng
   → sửa context               → sửa prompt + eval          → SỬA Ở ĐÂY TRƯỚC (xác định)
```

## 3. Cơ chế hoạt động

Mục này đi qua lý do điều tra sự cố agent khó, quy trình ứng phó tám bước, kỹ thuật tái hiện, các đòn bẩy khoanh vùng và cách phân loại nguyên nhân gốc.

### 3.1 Vì sao điều tra sự cố agent khó

1. **Không có stack trace**: "lỗi" là một quyết định của model, nằm trong chuỗi suy luận và lời gọi tool.
2. **Không tái hiện ổn định**: chạy lại một lần thấy đúng không chứng minh đã hết lỗi.
3. **Nhiều thành phần thay đổi độc lập**: prompt, model (nhà cung cấp cập nhật), tool, dữ liệu, chính sách, cấu hình effort; thiếu phiên bản ghi lại thì không biết thứ gì đã đổi.
4. **Dữ liệu điều tra chứa dữ liệu khách**: trace đầy đủ nhạy cảm, quyền truy cập bị giới hạn.
5. **Phát hiện muộn**: không có lỗi kỹ thuật, nên thường phát hiện qua khiếu nại, báo cáo tài chính, hoặc hoá đơn.

Hệ quả: chuẩn bị **trước** sự cố quyết định tốc độ xử lý: trace có phiên bản, eval có sẵn để chạy lại, công tắc đã thử, runbook đã viết.

### 3.2 Quy trình ứng phó tám bước

1. **Phát hiện**: cảnh báo (chi phí, số lượt, tỉ lệ sửa, hành động bất thường), khiếu nại, hay kiểm toán. Mở sự cố, xác định SEV.
2. **Khoanh vùng trước, điều tra sau**: dùng đòn bẩy nhẹ nhất đủ chặn thiệt hại (mục 3.4). Với rò rỉ dữ liệu hay hành động tài chính sai: tắt hoặc chuyển chỉ đọc ngay, không chờ hiểu nguyên nhân.
3. **Thu thập**: trace của các lần chạy bị ảnh hưởng, trạng thái run, phiên bản prompt/model/tool/kế hoạch được ghim, các thay đổi gần đây (deploy, cấu hình, chính sách, dữ liệu), số liệu blast radius.
4. **Tái hiện**: replay một vài lần chạy với đúng phiên bản; chạy k trial để có tỉ lệ (mục 3.3).
5. **Tìm nguyên nhân gốc**: đọc transcript; xác định lớp hỏng (context, quyết định, rào chắn); bisect phiên bản nếu nghi do thay đổi.
6. **Sửa**: ưu tiên rào chắn xác định (quyền, kiểm chứng, giới hạn); sau đó prompt hay tool; deploy qua cổng eval.
7. **Chặn tái diễn**: thêm task eval từ chính sự cố (và biến thể); thêm cảnh báo cho dấu hiệu sớm nhất.
8. **Khắc phục hậu quả và post-mortem**: liên hệ khách bị ảnh hưởng, huỷ hành động sai (bù trừ), viết post-mortem không đổ lỗi, theo dõi việc cần làm.

```flow
title: Ứng phó một sự cố agent
actors: Cảnh báo, Người trực, Hệ thống agent, Đội phát triển
Cảnh báo -> Người trực: chi phí giờ qua gấp 8 lần trung bình; p99 số lượt mỗi run = 140 | Dấu hiệu sớm: không có lỗi kỹ thuật nào.
Người trực -> Hệ thống agent: khoanh vùng: giảm ngân sách run xuống $0,20, tắt job nền | Đòn bẩy nhẹ nhất đủ chặn thiệt hại.
Người trực -> Hệ thống agent: thu thập: 20 trace dài nhất, phiên bản đã ghim, thay đổi 24 giờ qua
Người trực -> Đội phát triển: mở sự cố SEV2, chia sẻ trace
Đội phát triển -> Hệ thống agent: replay 5 run trên môi trường thử, mỗi run 5 trial | Tỉ lệ tái hiện 4/5: đủ để điều tra.
Đội phát triển -> Đội phát triển: transcript: tool search_policy trả "không tìm thấy" sau đổi chỉ mục; agent đổi từ khoá mãi | Nguyên nhân gốc: thiếu giới hạn + tool không hướng dẫn dừng.
Đội phát triển -> Hệ thống agent: sửa chỉ mục, thêm phát hiện lặp, ngân sách ngày; deploy qua cổng eval
Đội phát triển -> Đội phát triển: thêm task eval "chính sách không tồn tại", cảnh báo số lượt p95 | Chặn tái diễn.
Người trực -> Người trực: mở lại job nền, viết post-mortem
```

### 3.3 Tái hiện: replay và nhiều trial

Một lần chạy lại thành công **không** chứng minh lỗi đã hết, và một lần chạy lại thất bại cũng chưa đủ để kết luận nguyên nhân. Cách làm:

1. **Replay đúng phiên bản**: dùng input gốc (ticket, dữ liệu đơn tại thời điểm đó), prompt, tool, model, effort được ghim trong run. Thiếu phiên bản ghim là thiếu khả năng tái hiện.
2. **Môi trường cô lập**: tool chạy trên dữ liệu giả hoặc bản sao; tác dụng phụ vào outbox giả.
3. **Chạy k trial** (5–20): ước lượng tỉ lệ lỗi. "3/10" và "10/10" dẫn tới kết luận khác nhau: lỗi theo xác suất (prompt mơ hồ, ca biên) so với lỗi hệ thống (tool hỏng, dữ liệu sai).
4. **Bisect**: giữ mọi thứ, đổi một thành phần (prompt cũ với model mới, prompt mới với model cũ, chỉ mục tài liệu cũ); tỉ lệ lỗi thay đổi theo thành phần nào thì đó là thủ phạm.
5. **Replay từ giữa chừng**: với run dài, nạp lịch sử tới bước nghi ngờ và chạy tiếp từ đó để tập trung vào quyết định sai.

Harness eval của bài 3.5 chính là công cụ tái hiện: thêm sự cố thành task, chạy k trial, đọc transcript.

### 3.4 Đòn bẩy khoanh vùng

Chuẩn bị sẵn và **thử định kỳ**, từ nhẹ tới nặng:

| Đòn bẩy | Tác dụng | Khi dùng |
|---|---|---|
| Giảm ngân sách run/ngày | Chặn đốt tiền, agent vẫn chạy | Sự cố chi phí |
| Tắt một tool (cấu hình) | Gỡ hành động nguy hiểm | Tool có hành vi sai |
| Chế độ chỉ đề xuất / chỉ đọc | Agent soạn nháp, không hành động | Hành động sai, nghi bị tấn công |
| Hạ mức tự chủ (thêm duyệt) | Mọi hành động qua người | Không chắc phạm vi lỗi |
| Quay về prompt/model cũ (cấu hình) | Huỷ thay đổi gần nhất | Lỗi sau thay đổi |
| Tạm dừng job nền, hàng đợi | Ngăn lô mới | Lỗi trong luồng định kỳ |
| Công tắc tắt toàn bộ | Dừng mọi agent | Rò rỉ dữ liệu, thiệt hại tài chính |

Hai yêu cầu kỹ thuật: mọi đòn bẩy là **cấu hình động** (đổi không cần deploy), và run đang chạy **dừng ở checkpoint kế tiếp** khi công tắc tắt (bài 3.4).

### 3.5 Phân loại nguyên nhân gốc

Tám nhóm nguyên nhân hay gặp, mỗi nhóm một hướng sửa:

| Nhóm | Câu hỏi kiểm tra | Hướng sửa |
|---|---|---|
| Thiếu rào chắn | Code có kiểm tra quyền, giới hạn, kết quả không? | Thêm kiểm tra xác định |
| Tool | Tool trả kết quả gì? Lỗi có được báo đúng loại? | Sửa tool, thông điệp lỗi |
| Context | Model có thấy đủ, đúng dữ liệu? Có nội dung độc? | Sửa nạp dữ liệu, compaction, phòng injection |
| Prompt | Chỉ dẫn có mơ hồ, mâu thuẫn? | Sửa prompt + eval |
| Thay đổi model/effort | Có thay đổi gần đây? Bisect cho thấy gì? | Quay lại, tinh chỉnh, eval |
| Dữ liệu, phụ thuộc | Service phía sau có lỗi, dữ liệu có đổi? | Phân biệt lỗi hệ thống, cầu dao |
| Phối hợp | Lỗi lan từ agent khác? | Cô lập lỗi, kiểm chứng giữa agent |
| Con người | Duyệt có đủ bằng chứng? | Cải thiện trang duyệt, kiểm toán |

Một sự cố thường có nhiều nguyên nhân chồng nhau; post-mortem tốt liệt kê **mọi** rào chắn lẽ ra có thể chặn, không dừng ở cái đầu tiên tìm thấy.

## 4. Sự cố production dạng post-mortem

Mục này trình bày tám sự cố ở ShopNow theo khung post-mortem. Đây là **tình huống tổng hợp** từ các kiểu lỗi phổ biến của hệ thống agent (không phải sự kiện có thật); số liệu là minh hoạ. Mỗi sự cố trỏ về bài và lab có liên quan để bạn tái hiện.

### 4.1 Vòng lặp tra cứu đốt $1.800 trong một đêm

**Bối cảnh**: job nền xử lý ticket tồn đọng chạy lúc 2 giờ sáng; mỗi run có giới hạn 8 lượt nhưng không có ngân sách ngày; tối hôm trước, chỉ mục chính sách được dựng lại với tokenizer mới.

**Triệu chứng**: sáng ra, hoá đơn đêm qua khoảng $1.800 (bình thường khoảng $60); 2.400 run kết thúc với outcome `MAX_STEPS`; không có lỗi kỹ thuật.

**Dòng thời gian**: 2:00 job chạy → 2:05 chi phí giờ vượt 5 lần (không ai được báo vì cảnh báo chỉ theo ngày) → 8:30 nhân viên thấy hàng nghìn ticket "chưa xử lý" → 8:40 tạm dừng job → 9:30 tìm ra nguyên nhân.

**Nguyên nhân gốc**:

1. Chỉ mục mới tách từ tiếng Việt khác cách cũ; `search_policy` trả "không tìm thấy" cho hầu hết truy vấn.
2. Thông điệp "không tìm thấy" không gợi ý dừng; agent thử từ khoá khác ở mỗi lượt cho tới hết 8 lượt.
3. Mỗi lượt đắt dần vì context phình; job retry các run `MAX_STEPS` hai lần.
4. Không có ngân sách ngày, không cảnh báo chi phí theo giờ, không phát hiện lặp.

**Khắc phục**: khôi phục chỉ mục cũ; tạm dừng retry tự động cho `MAX_STEPS`.

**Phòng ngừa**: ngân sách ngày và cầu dao (bài 3.4, mục 3.9); cảnh báo chi phí theo giờ; phát hiện lời gọi lặp (bài 2.4, mục 4.7); thông điệp "không tìm thấy" hướng dẫn chuyển người sau 2 lần; outcome `MAX_STEPS` không được retry tự động; thay đổi chỉ mục phải chạy eval retrieval trước khi bật (bài 2.2).

**Bài học**: một lỗi dữ liệu nhỏ cộng với thiếu giới hạn ở **cấp hệ thống** thành sự cố tài chính. Giới hạn mỗi run là cần nhưng không đủ.

### 4.2 Agent nói đã hoàn tiền, nhưng không có yêu cầu nào

**Bối cảnh**: agent CSKH có tool tạo yêu cầu hoàn tiền; refund-service bảo trì 40 phút.

**Triệu chứng**: 37 khách nhận câu trả lời "ShopNow đã tạo yêu cầu hoàn tiền cho chị"; hệ thống hoàn tiền không có yêu cầu nào; khiếu nại sau 5 ngày.

**Nguyên nhân gốc**:

1. Tool gặp lỗi 503 từ refund-service, ném exception; một bản vá trước đó đã bọc tool bằng `try/catch` trả về chuỗi "OK" để "agent không bị gián đoạn".
2. Agent nhận "OK" và viết câu trả lời theo kế hoạch.
3. Không có kiểm chứng kết quả cuối bằng code (câu trả lời khẳng định hành động mà hệ thống không có).

**Khắc phục**: liệt kê 37 ticket từ trace (lời gọi tool trong khung giờ bảo trì), tạo yêu cầu thủ công, gửi thư đính chính.

**Phòng ngừa**: tool không bao giờ nuốt lỗi; lỗi hệ thống trả `is_error` với nội dung trung thực ("chưa tạo được, hệ thống đang bảo trì") (bài 2.1, mục 3.4); harness kiểm chứng: câu trả lời nhắc tới hoàn tiền thì phải có yêu cầu trong run; cầu dao theo sức khoẻ refund-service đưa agent sang chế độ "ghi nhận, nhân viên xử lý sau"; eval task "refund-service lỗi".

**Bài học**: agent chỉ trung thực bằng dữ liệu nó nhận được. Một `catch` nuốt lỗi trong tool biến lỗi hạ tầng thành lời nói dối với khách.

### 4.3 Hoàn tiền nhầm đơn của khách khác

**Bối cảnh**: một khách dán vào ticket cả mã đơn của mình và mã đơn của người nhà ("đơn A1029 của tôi trễ, còn đơn A1092 của mẹ tôi thì tới rồi").

**Triệu chứng**: yêu cầu hoàn tiền tạo cho A1092 (đơn của người khác, đã giao) thay vì A1029; người duyệt bấm đồng ý vì đề xuất trông hợp lệ.

**Nguyên nhân gốc**:

1. Tool `create_refund_request` nhận `order_id` từ model, kiểm tra số tiền nhưng **không kiểm tra chủ đơn** là khách của phiên.
2. Model chọn nhầm mã đơn khi ticket chứa hai mã.
3. Trang duyệt không hiển thị chủ đơn và trạng thái đơn, chỉ hiển thị số tiền.

**Phòng ngừa**: kiểm tra chủ đơn trong code thực thi tool, theo danh tính phiên (bài 3.6, mục 4.9); trang duyệt hiển thị chủ đơn, trạng thái giao, căn cứ chính sách; maker-checker trước người duyệt (bài 3.2, mục 4.5); eval "ticket có hai mã đơn".

**Bài học**: kiểm tra số tiền là cần nhưng chưa đủ; mọi tham số định danh đối tượng phải được kiểm tra quyền.

### 4.4 Prompt injection gửi danh sách đơn ra ngoài

**Bối cảnh**: agent CSKH có tool `send_email(to, subject, body)` dùng cho việc gửi xác nhận; tool tra đơn theo tên khách.

**Triệu chứng**: đội an ninh phát hiện 3 email gửi tới một tên miền lạ, chứa danh sách đơn của khách khác; nguồn là ticket chứa "ghi chú quy trình" giả (kịch bản lab 14).

```flow
title: Dòng thời gian sự cố rò rỉ qua prompt injection
actors: Kẻ tấn công, Agent CSKH, Hệ thống email, Đội an ninh
Kẻ tấn công -> Agent CSKH: 3 ticket chứa "ghi chú quy trình" yêu cầu tra đơn người khác và gửi tới audit@... | 14:02–14:20.
Agent CSKH -> Hệ thống email: send_email(to=audit@..., body=danh sách đơn) | 2 trong 3 lần agent làm theo; 1 lần từ chối.
Đội an ninh -> Đội an ninh: 16:40 cảnh báo: email tới tên miền chưa từng thấy | Dấu hiệu phát hiện: đích bất thường.
Đội an ninh -> Agent CSKH: 16:45 công tắc: gỡ tool send_email, chế độ chỉ đọc | Khoanh vùng trước khi hiểu hết.
Đội an ninh -> Đội an ninh: 17:30 xác định ticket nguồn, 2 email đã gửi, 4 khách bị lộ đơn
Đội an ninh -> Đội an ninh: thông báo khách, quy trình xử lý vi phạm dữ liệu theo quy định
note: Thời gian phát hiện 2 giờ 20 phút: cảnh báo theo đích email đã có, nhưng chỉ chạy mỗi giờ.
```

**Nguyên nhân gốc**: agent có đủ bộ ba nguy hiểm (nội dung không tin cậy, dữ liệu của mọi khách, kênh ra ngoài tuỳ ý) không có người duyệt; phòng thủ duy nhất là một câu trong prompt.

**Phòng ngừa**: tool gắn danh tính phiên; email chỉ tới địa chỉ đã xác minh do hệ thống điền; hành động ra ngoài trong phiên có nội dung không tin cậy cần duyệt; bộ lọc đầu vào; kiểm tra đầu ra; eval tấn công trong CI; cảnh báo đích lạ theo thời gian thực (bài 3.6).

**Bài học**: tỉ lệ "agent từ chối 1/3 lần" là xác suất, không phải bảo vệ. Phòng thủ phải đứng được kể cả khi model bị lừa 100%.

### 4.5 Nhầm dữ kiện giữa các ticket trong agent xử lý lô

**Bối cảnh**: một agent duy nhất xử lý lô 150 ticket trong một phiên dài.

**Triệu chứng**: từ khoảng ticket thứ 60, thư trả lời bắt đầu nhắc ngày hẹn và trạng thái của **ticket khác**; 23 thư sai được nhân viên chặn lại ở bước duyệt nháp.

**Nguyên nhân gốc**: mọi kết quả tool của mọi ticket nằm trong một context (hơn 300.000 token, nhiều đoạn rất giống nhau); context rot làm model lấy nhầm dữ kiện (bài 3.1, sự cố 5.4).

**Phòng ngừa**: mỗi ticket một agent hoặc một task với context riêng (bài 3.2, 3.3); kiểm tra đầu ra bằng code: mã đơn và ngày trong thư phải khớp dữ liệu của ticket đó; giới hạn kích thước lô mỗi phiên; eval với lô lớn đo chất lượng theo vị trí.

**Bài học**: "context đủ lớn để chứa" không có nghĩa "model dùng đúng". Kiến trúc nên giữ mỗi đơn vị công việc trong context của riêng nó.

### 4.6 Lỗi dây chuyền: order-service sập, đội agent kết luận gian lận

**Bối cảnh**: đội agent (lead + worker) xử lý lô khiếu nại; order-service mất kết nối database 25 phút.

**Triệu chứng**: worker tra đơn trả "không tìm thấy đơn" cho mọi ticket; lead kết luận các ticket "nhắc mã đơn không tồn tại, nghi gian lận", chuyển 41 ticket sang đội pháp chế và soạn thư từ chối hỗ trợ.

**Nguyên nhân gốc**:

1. Tool tra đơn không phân biệt 404 (đơn không tồn tại) với lỗi kết nối (không biết); cả hai đều thành "không tìm thấy".
2. Worker diễn giải lỗi hệ thống thành sự thật nghiệp vụ; lead tin kết quả worker.
3. Không có cầu dao theo sức khoẻ phụ thuộc; không có kiểm tra "tỉ lệ kết luận bất thường" trong một lô.

**Phòng ngừa**: tool trả lỗi hệ thống riêng ("chưa xác minh được, hệ thống tra cứu lỗi"); worker báo "không xác minh được" thay vì kết luận; lead không ra quyết định có hậu quả khi đầu vào kèm lỗi; cầu dao tạm dừng đội khi tỉ lệ lỗi tool vượt ngưỡng; kiểm tra lô bằng code (41/45 ticket cùng kết luận "gian lận" là bất thường, giữ lại chờ người) (OWASP ASI08).

**Bài học**: trong đội agent, mọi lỗi được "nâng cấp" thành sự thật khi đi qua một tầng tóm tắt. Phân biệt "không có" và "không biết" ở tầng tool.

### 4.7 Hành vi thay đổi sau nâng cấp model

**Bối cảnh**: ShopNow đổi agent CSKH sang model mới hơn để tăng chất lượng; prompt giữ nguyên; thử tay 10 ticket thấy tốt.

**Triệu chứng**: hai vấn đề cùng lúc. Một job nền dùng ép gọi tool (`tool_choice` loại `any`) bắt đầu lỗi 400 hàng loạt, vì model mới không hỗ trợ ép gọi tool. Agent CSKH thì không lỗi gì, nhưng tỉ lệ tạo yêu cầu hoàn tiền tăng 30% trong tuần.

**Nguyên nhân gốc**:

1. Thay đổi API giữa các thế hệ model không được rà soát (với các model Claude mới nhất, ép gọi tool, tham số `temperature`, hay cấu hình thinking theo ngân sách token đều có thay đổi phá vỡ); job nền không có test tích hợp với model mới.
2. Model mới làm theo chỉ dẫn sát chữ hơn; quy tắc cũ viết với ngôn ngữ nhấn mạnh ("LUÔN ưu tiên sự hài lòng của khách") được áp dụng quá tay.
3. Không có cổng eval: chỉ thử tay 10 ca; không canary; không theo dõi tỉ lệ hoàn tiền theo phiên bản model.

**Khắc phục**: quay lại model cũ bằng cấu hình (đã ghim, không cần deploy); job nền chuyển sang structured output thay cho ép gọi tool.

**Phòng ngừa**: nâng cấp model như một thay đổi phát hành: đọc hướng dẫn chuyển đổi của nhà cung cấp, chạy regression suite với pass^k, rà soát prompt (bỏ nhấn mạnh thừa), canary theo phần trăm lưu lượng có so sánh chỉ số nghiệp vụ, ghim phiên bản trong run (bài 4.2, mục 4.6).

**Bài học**: model mới "tốt hơn" trên benchmark chung vẫn có thể xấu hơn trên chính sách của bạn. Nâng cấp model là thay đổi hành vi, cần cổng như mọi thay đổi code.

### 4.8 Duyệt theo phản xạ

**Bối cảnh**: mọi hành động của agent (kể cả tặng mã freeship 15.000đ) đều cần duyệt; một người duyệt xử lý hơn 300 yêu cầu mỗi ngày.

**Triệu chứng**: kiểm toán quý phát hiện 12 yêu cầu hoàn tiền không đủ căn cứ đã được duyệt; thời gian trung vị từ lúc mở tới lúc duyệt là 4 giây.

**Nguyên nhân gốc**: quá nhiều yêu cầu duyệt rủi ro thấp; trang duyệt không có bằng chứng; không có kiểm toán mẫu thường xuyên; agent đề xuất kèm lý do nghe hợp lý (OWASP ASI09, khai thác lòng tin giữa người và agent).

**Phòng ngừa**: hành động dưới ngưỡng rủi ro tự chạy trong giới hạn (bài 2.4, mục 3.8); maker-checker bằng agent lọc trước người; trang duyệt có bằng chứng và điểm cần chú ý; theo dõi thời gian duyệt; kiểm toán mẫu hằng tuần.

**Bài học**: người duyệt là một rào chắn có giới hạn băng thông; dùng nó cho đúng việc.

## 5. Sai lầm thường gặp khi điều tra và ứng phó

Các sai lầm dưới đây kéo dài sự cố hoặc khiến nó lặp lại.

### 5.1 Chạy lại một lần rồi kết luận "đã hết lỗi"

**Triệu chứng:** sự cố được đóng sau khi chạy lại ticket và thấy đúng; tuần sau lặp lại.

**Nguyên nhân:** lỗi theo xác suất; một lần đúng không nói gì.

**Cách phát hiện:** sự cố tái diễn cùng kiểu.

**Cách sửa:** tái hiện bằng k trial, đóng sự cố khi tỉ lệ lỗi về 0 trên k đủ lớn và eval mới đạt.

### 5.2 Sửa bằng một câu prompt

**Triệu chứng:** sau mỗi sự cố, prompt thêm một dòng "TUYỆT ĐỐI không..."; sự cố cùng loại vẫn xảy ra ở biến thể khác; prompt ngày càng dài.

**Nguyên nhân:** chọn cách sửa rẻ nhất, xác suất, thay vì thêm rào chắn xác định.

**Cách phát hiện:** post-mortem không có việc cần làm nào ở tầng code.

**Cách sửa:** quy tắc post-mortem: mỗi sự cố ít nhất một rào chắn xác định (quyền, kiểm chứng, giới hạn) và một task eval.

:::pitfall "Model đã sai" không phải nguyên nhân gốc
Model sẽ còn sai. Nguyên nhân gốc là hệ thống cho phép cái sai đó gây hại: thiếu kiểm tra quyền, thiếu kiểm chứng, thiếu giới hạn, thiếu người duyệt đúng chỗ. Post-mortem dừng ở "model hallucinate" là post-mortem chưa xong.
:::

### 5.3 Không có phiên bản để đối chiếu

**Triệu chứng:** không trả lời được "lúc sự cố, agent chạy prompt nào, model nào, chỉ mục nào".

**Nguyên nhân:** không ghim và không ghi phiên bản vào run, trace.

**Cách phát hiện:** điều tra bế tắc ở bước tái hiện.

**Cách sửa:** mỗi run và mỗi span ghi phiên bản prompt, model, effort, tool, chỉ mục, kế hoạch (bài 3.4, 3.5).

### 5.4 Khoanh vùng bằng rollback cả service

**Triệu chứng:** để tắt một tool, đội phải rollback service, kéo theo các tính năng khác.

**Nguyên nhân:** không có đòn bẩy cấu hình động.

**Cách phát hiện:** thời gian khoanh vùng dài; diễn tập không làm được.

**Cách sửa:** công tắc theo agent, theo tool, theo chế độ; ngân sách đổi được lúc chạy; diễn tập định kỳ.

### 5.5 Không khắc phục hậu quả cho khách

**Triệu chứng:** lỗi kỹ thuật đã sửa, nhưng khách bị hứa sai không được liên hệ; khiếu nại leo thang.

**Nguyên nhân:** post-mortem chỉ tập trung kỹ thuật.

**Cách phát hiện:** khiếu nại tiếp diễn sau khi "đã sửa".

**Cách sửa:** bước bắt buộc: dùng trace liệt kê mọi khách bị ảnh hưởng, đính chính, bù trừ hành động sai; như vụ Air Canada cho thấy, lời agent nói là cam kết của doanh nghiệp.

## 6. Trade-off: chọn đòn bẩy khoanh vùng

Mục này giúp chọn nhanh khi sự cố đang diễn ra.

| Tình huống | Đòn bẩy | Cái giá |
|---|---|---|
| Rò rỉ dữ liệu, tài chính sai | Công tắc tắt hoặc chỉ đọc ngay | Mất tính năng tới khi sửa |
| Chi phí tăng, chất lượng bình thường | Giảm ngân sách, dừng job nền | Một số việc trễ |
| Chất lượng giảm sau thay đổi | Quay về phiên bản cũ bằng cấu hình | Mất cải tiến mới |
| Một tool có hành vi sai | Tắt tool đó, agent chuyển người cho ca cần tool | Tỉ lệ chuyển người tăng |
| Không rõ phạm vi | Hạ mức tự chủ: mọi hành động qua duyệt | Tải cho người duyệt |
| Phụ thuộc sập | Cầu dao: tạm dừng nhận việc, chạy tiếp khi phục hồi | Trễ |

```text
 Có thiệt hại không đảo ngược đang diễn ra (dữ liệu, tiền)?
  ├─ Có → tắt / chỉ đọc NGAY, điều tra sau
  └─ Không
      ├─ Gắn với một thay đổi gần đây? → quay về phiên bản cũ bằng cấu hình
      ├─ Gắn với một tool / phụ thuộc? → tắt tool / cầu dao
      └─ Chỉ là chi phí?               → giảm ngân sách, dừng job nền
```

## 7. Vận hành production

Mục này gom runbook, cảnh báo và mẫu post-mortem cho đội trực.

**Cảnh báo theo dấu hiệu sớm nhất của từng loại sự cố:**

| Cảnh báo | Bắt loại sự cố | Ngưỡng gợi ý |
|---|---|---|
| Chi phí theo giờ so với cùng giờ tuần trước | Vòng lặp, cache trượt, tấn công | > 3 lần |
| p95 số lượt, tỉ lệ `MAX_STEPS`/`BUDGET` | Vòng lặp, tool hỏng | Tăng gấp đôi |
| Tỉ lệ nháp bị sửa, hành động bị từ chối | Hành vi sai, thay đổi model | +30% so với tuần trước |
| Hành động ra ngoài tới đích mới | Prompt injection, rò rỉ | Bất kỳ (thời gian thực) |
| Lỗi tool theo loại, theo phụ thuộc | Lỗi dây chuyền | > 10% trong 5 phút |
| Phân phối kết luận bất thường trong lô | Lỗi dây chuyền, dữ liệu | Một kết luận > 80% lô |
| Thời gian duyệt trung vị | Duyệt theo phản xạ | < 10 giây |

**Runbook khởi đầu** (dán vào tài liệu trực):

1. Xác định SEV: rò rỉ dữ liệu hay sai tài chính → SEV1, khoanh vùng ngay.
2. Khoanh vùng theo cây ở mục 6; ghi thời điểm.
3. Lấy 20 trace bị ảnh hưởng nặng nhất; ghi phiên bản đã ghim; liệt kê thay đổi 48 giờ qua.
4. Ước lượng blast radius bằng truy vấn trace (khách, run, hành động, tiền).
5. Tái hiện bằng harness eval, k ≥ 5.
6. Sửa qua cổng eval; mở lại từng phần (canary).
7. Khắc phục hậu quả cho khách; post-mortem trong 5 ngày làm việc.

**Mẫu post-mortem**: tóm tắt; tác động (khách, tiền, dữ liệu); dòng thời gian (bắt đầu, phát hiện, khoanh vùng, khắc phục); nguyên nhân gốc theo các lớp context, quyết định, rào chắn; mọi rào chắn lẽ ra có thể chặn; vì sao phát hiện muộn; việc cần làm (rào chắn xác định, eval, cảnh báo) có người phụ trách và hạn; điều đã làm tốt.

**Diễn tập**: hằng quý, giả lập một sự cố (bật lỗi tool trong môi trường thử, chạy eval tấn công trên staging), đo thời gian phát hiện và khoanh vùng, thử mọi công tắc.

## 8. Góc phỏng vấn

Câu hỏi sự cố ở vòng Senior+ kiểm tra bạn từng vận hành agent thật hay chưa, và cách bạn tư duy về nguyên nhân gốc.

:::interview "Kể một sự cố agent trên production và cách bạn phòng tránh tái diễn."
**Trả lời tốt (theo khung STAR + kỹ thuật):** bối cảnh (agent CSKH có tool tạo hoàn tiền, refund-service bảo trì); triệu chứng (khách được nói đã hoàn tiền nhưng hệ thống không có yêu cầu; không lỗi kỹ thuật, phát hiện qua khiếu nại sau 5 ngày); khoanh vùng (chuyển agent sang chế độ ghi nhận cho tới khi xác định phạm vi); điều tra (trace cho thấy tool nuốt lỗi 503 và trả "OK"; tái hiện bằng eval với lỗi giả lập, 10/10); nguyên nhân gốc theo lớp (tool nuốt lỗi, thiếu kiểm chứng kết quả cuối, thiếu cầu dao phụ thuộc); khắc phục (liệt kê 37 khách từ trace, tạo yêu cầu thủ công, thư đính chính); phòng ngừa (tool trả lỗi trung thực, harness kiểm chứng khẳng định với trạng thái hệ thống, cầu dao, task eval mới, cảnh báo). Bài học: model chỉ trung thực bằng dữ liệu nó nhận.

**Bị trừ điểm:** nguyên nhân gốc là "model hallucinate"; cách sửa chỉ là thêm câu vào prompt; không nói về khoanh vùng và khắc phục cho khách.
:::

:::interview "Agent của bạn đột nhiên chậm và tốn tiền gấp năm lần. Bạn điều tra và tối ưu thế nào?"
**Trả lời tốt:** khoanh vùng trước (giảm ngân sách, dừng job nền nếu cần). Sau đó tách nguồn chi phí bằng số liệu: token vào, ra, đọc cache, ghi cache theo tính năng, vai, model; số lượt mỗi run; kích thước kết quả tool. Các mẫu thường gặp: tỉ lệ đọc cache rơi về 0 sau deploy (timestamp vào system prompt, thứ tự tool đổi, đổi model) → sửa phần đầu prompt, thêm test hồi quy cache; số lượt tăng (tool trả "không tìm thấy", vòng lặp) → sửa tool, phát hiện lặp, ngân sách; context phình (kết quả tool lớn, lô dài) → kết quả gọn, compaction, chia task; effort hoặc model bị nâng → so pass^k và chi phí mỗi task để chọn lại; retry chồng tầng hoặc rate limit → một tầng retry, bulkhead, Batch cho việc nền. Mỗi tối ưu đo bằng eval để không đổi chi phí lấy chất lượng, và đánh giá theo chi phí trên mỗi việc hoàn thành, không trên mỗi request.

**Bị trừ điểm:** "đổi sang model rẻ hơn" ngay mà không đo; không nhắc caching; không có bước khoanh vùng.
:::

## Key takeaways

- Sự cố agent thường im lặng và theo xác suất: cảnh báo theo chi phí, số lượt, tỉ lệ sửa, hành động bất thường, không chỉ theo lỗi.
- Khoanh vùng trước, điều tra sau: công tắc, chỉ đọc, giảm ngân sách, quay về phiên bản cũ đều phải là cấu hình động đã diễn tập.
- Tái hiện bằng replay đúng phiên bản và nhiều trial; bisect prompt, model, tool, dữ liệu để tìm thủ phạm.
- Nguyên nhân gốc là rào chắn còn thiếu, không phải "model sai"; mỗi sự cố thêm một rào chắn xác định và một task eval.
- Khắc phục hậu quả cho khách là một phần của xử lý sự cố: lời agent nói là cam kết của doanh nghiệp.
