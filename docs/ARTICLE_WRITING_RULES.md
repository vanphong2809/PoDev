# Quy tắc viết bài chuyên sâu – InterviewVault (v2)

Tài liệu này là **bộ quy tắc bắt buộc** khi viết mới hoặc viết lại bài chuyên sâu cho InterviewVault. Nó bổ sung cho [`content/SPEC.md`](../content/SPEC.md): SPEC quy định **định dạng dữ liệu** (front matter, callout, sơ đồ `flow`, validator), còn tài liệu này quy định **tư duy dẫn dắt, cấu trúc theo loại bài, giọng văn và chất lượng nội dung**.

> **Nguyên tắc số 1:** Viết như **một đồng nghiệp Senior/Staff Java Backend** chia sẻ kinh nghiệm thực chiến — không lên lớp kiểu giáo trình đại học. Người đọc phải thấy ngay **vấn đề thật trong công việc hàng ngày** trước khi đi sâu vào cơ chế hay giải pháp.

---

## 1. Người đọc là ai

- Lập trình viên Java/Spring backend người Việt (phổ biến từ **Middle đến Senior 3–6+ năm kinh nghiệm**), đọc để vừa **áp dụng vào codebase hàng ngày** (thiết kế, review PR, xử lý sự cố), vừa **ôn phỏng vấn lên Senior / Lead**.
- Có nền tảng lập trình và làm dự án thật, nhưng **có thể chưa đụng sâu một công nghệ cụ thể** (ví dụ làm Spring Boot lâu năm nhưng chưa cấu hình Kafka Connect hay chưa đọc `EXPLAIN ANALYZE` của PostgreSQL).
- Đọc trên web và điện thoại, hay quét nhanh theo tiêu đề và code, rất dị ứng với văn học thuật dài dòng, câu mở đầu sáo rỗng và bảng từ điển khô khốc trước khi vào việc.

**Hệ quả:**
- **Không giảng giải vòng vo** những thứ dev đi làm đã biết, nhưng **vẫn tự đứng được một mình** bằng cách giải thích ngắn gọn thuật ngữ chuyên ngành ngay trong ngữ cảnh lần đầu xuất hiện.
- **Tôn trọng thời gian của người có kinh nghiệm**: có gợi ý đọc nhanh để họ nhảy thẳng tới phần sâu nếu đã biết nền.

---

## 2. Nguyên tắc dẫn dắt thực chiến

Mọi bài viết vẫn đi từ **"tại sao cần"** tới **"làm thế nào"** và **"khi nào không dùng"**, nhưng linh hoạt theo bản chất chủ đề thay vì nhồi mọi bài vào một khuôn cứng.

Sáu quy tắc dẫn dắt cốt lõi:

1. **Vào thẳng nỗi đau thực tế ngay từ 3 dòng đầu.** Tránh mở bài sách giáo khoa. Với bài về thiết kế/code (Loại B), **khuyến khích đưa 10–15 dòng code "xấu / gây bug"** ngay ở Mục 1 để người đọc nhận ra vấn đề trong 5 giây.
2. **Luôn làm rõ "chủ thể là gì, lưu trữ ra sao, hoạt động thế nào" trước khi đi chuyên sâu.** Không bao giờ nhảy thẳng vào cách dùng, tham số hay trường hợp biên khi chưa giải phẫu xong bản chất vật lý/cốt lõi của chủ thể kèm **sơ đồ mô hình hoá trực quan** (ví dụ: viết về Index B-Tree phải vẽ rõ dữ liệu trên đĩa nằm ở các page 8 KB ra sao, B+Tree có Root/Branch/Leaf lưu những gì, khi `INSERT` đánh index thì chuyện gì xảy ra và khi `SELECT` tìm dữ liệu đi qua từng tầng thế nào — rồi mới sang composite index hay tuning). Mọi mục lớn (H2) mở đầu bằng 1–2 câu nói rõ chủ thể của mục đó là gì và giải quyết câu hỏi nào.
3. **Giải thích thuật ngữ ngay lúc dùng.** Lần đầu xuất hiện thuật ngữ chuyên ngành, **in đậm** và giải thích ngay trong câu theo ngôn ngữ đi làm. Chỉ tạo bảng thuật ngữ riêng khi bài có hệ thống khái niệm hoàn toàn mới (như OAuth2, Kafka internals, K8s).
4. **Không lặp nội dung giữa đầu bài và cuối bài.** Đầu bài chỉ chốt *Vấn đề* + *Bản chất & Mô hình lưu trữ/vận hành cốt lõi*. Bảng so sánh chi tiết và "khi nào không dùng" chỉ viết **một lần duy nhất, đủ sâu** ở mục Trade-off sau khi người đọc đã hiểu cơ chế.
5. **Không cần mục "Bài viết này đi qua những gì".** Client đã tự sinh Mục lục (TOC) từ `##`/`###`. Thay vào đó, có thể thêm 1 dòng *"Đọc nhanh cho người đã có nền"* ngay dưới Lead (nếu cần).
6. **Mô hình hoá trước, code sau.** Mọi cấu trúc lưu trữ (memory layout, disk page, cây B-Tree, ring buffer) phải có sơ đồ ` ```text ` cụ thể có dữ liệu mẫu thật; mọi luồng chạy theo thời gian dùng ` ```flow ` (sơ đồ động).
7. **Mỗi khối code đều có ngữ cảnh.** Câu dẫn ngắn trước code (chỉ rõ cần để ý điểm gì) và giải thích sắc gọn sau code (kết quả, bẫy Spring/JVM, lý do chọn phương án này thay vì phương án khác).

---

## 3. Ba khuôn mẫu cấu trúc theo loại bài (Article Archetypes)

Thay vì ép mọi bài vào một bộ khung duy nhất, chọn đúng **1 trong 3 khuôn mẫu** dưới đây trước khi viết. Tiêu đề H2 luôn đánh số `## N. ...` (yêu cầu của validator), trừ `## Key takeaways` luôn nằm cuối cùng.

### 3.1 Loại A — Công nghệ, Hạ tầng & Internals

**Áp dụng cho:** Kafka, Redis, Database, AWS, DevOps, Elasticsearch, Security hạ tầng, JVM/GC, kiến trúc phân tán, AI platform/RAG.

| # | Mục (H2) | Bắt buộc | Mục đích |
|---|---|---|---|
| — | **Lead** (2–3 câu) + *(tùy chọn)* dòng **Đọc nhanh** | Có | Vấn đề thật + vì sao Senior cần nắm; gợi ý nhảy mục cho người đã biết nền |
| 1 | **Tổng quan: bài toán và bản chất của X** | Có | `1.1 Vấn đề thực tế` (bối cảnh, hậu quả, con số minh hoạ) · `1.2 X là gì và đứng ở đâu` (định nghĩa ngắn + sơ đồ vị trí trong hệ thống + 3–5 use case) |
| 2 | **Kiến trúc và cơ chế hoạt động** *(có thể tách thành 2 mục nếu phức tạp)* | Có | Bên trong X chạy thế nào theo từng bước đánh số, có sơ đồ `flow`/`text`, giá trị mặc định theo phiên bản. *(Bảng thuật ngữ ngắn đặt ở đầu mục này chỉ khi thực sự có nhiều khái niệm mới)* |
| 3 | **Triển khai thực tế và kiểm thử** | Có | Code/cấu hình Java 21 / Spring Boot 3.x chạy được (Before/After nếu có), giải thích từng tham số quan trọng, kèm cách kiểm chứng (unit/integration test, lệnh CLI, log) |
| 4 | **Bẫy thường gặp và sự cố** | Có | 3–5 lỗi kinh điển, mỗi lỗi đủ 4 ý: **Triệu chứng → Nguyên nhân → Cách phát hiện → Cách sửa** |
| 5 | **Trade-off, so sánh và khi nào không dùng** | Có | Viết **một lần duy nhất**: bảng so sánh với 2–3 phương án thay thế + tối thiểu 2 trường hợp không nên dùng + cây quyết định |
| 6 | **Vận hành production** | Bắt buộc với `advanced`, `expert` | Metric cần alert, công cụ chẩn đoán, cấu hình production, checklist vận hành |
| 7 | **Checklist áp dụng / Review PR** | Khuyến khích | 3–6 điểm kiểm tra nhanh dùng ngay khi review code hoặc cấu hình trong team |
| 8 | **Góc phỏng vấn** | Có | 1–2 callout `:::interview` gồm trả lời mẫu + **1–2 câu follow-up** kiểu Senior + lỗi bị trừ điểm |
| — | **Key takeaways** | Có (mục cuối) | 3–6 gạch đầu dòng, mỗi dòng ≤ 160 ký tự |

### 3.2 Loại B — Thiết kế, Nguyên lý, Design Pattern & Java/Spring Coding

**Áp dụng cho:** SOLID, Clean Code, Clean/Hexagonal Architecture, DDD, toàn bộ 28 bài Design Pattern, Java Core/Concurrency coding, Spring coding (`@Transactional`, DI, JPA patterns...).

> **Điểm khác biệt cốt lõi:** Không tách cứng lý thuyết vào "Cơ chế hoạt động" rồi mới đẩy hết code xuống dưới. Đi theo **từng cụm vấn đề khép kín** (`Code Before gây đau → Bản chất / Nguyên lý → Code After → Lưu ý Spring/Production & Unit Test`) để người đọc không phải nhảy qua lại trong đầu.

| # | Mục (H2) | Bắt buộc | Mục đích |
|---|---|---|---|
| — | **Lead** (2–3 câu) + *(tùy chọn)* dòng **Đọc nhanh** | Có | Chạm thẳng nỗi đau trong codebase thực tế |
| 1 | **Bài toán thực tế và bản chất của X** | Có | `1.1 Nỗi đau trong codebase` (**được phép kèm 10–15 dòng code xấu minh hoạ**) · `1.2 Bản chất & mô hình tư duy` (mental model ngắn gọn + sơ đồ `text` nếu cần) |
| 2..k | **Đi sâu từng nguyên lý / khía cạnh cốt lõi** *(mỗi phần lớn một H2 rõ nghĩa)* | Có | Mỗi phần đi trọn vòng: **Nỗi đau (Before) → Nguyên lý & sơ đồ `flow` → Refactor thực tế (After) → Bẫy Spring/Java & Unit Test ngắn** |
| k+1 | **Bẫy thường gặp và over-engineering** | Có | Các lỗi dev đi làm hay vấp phải (như `*ServiceImpl` thừa, shared `*Utils`, áp dụng máy móc), đủ 4 ý **Triệu chứng → Nguyên nhân → Cách phát hiện → Cách sửa** |
| k+2 | **Trade-off và khi nào KHÔNG dùng** | Có | Bảng so sánh (Không dùng / Vừa đủ / Quá đà) + cây quyết định nhanh (` ```text `) |
| k+3 | **Checklist khi Review PR** | Có | 4–6 câu hỏi / dấu hiệu cụ thể để dùng ngay khi review PR trong team |
| k+4 | **Góc phỏng vấn** | Có | 1–2 callout `:::interview` có ví dụ Java/Spring thật + **1–2 câu follow-up** xoáy sâu + lỗi bị trừ điểm |
| — | **Key takeaways** | Có (mục cuối) | 3–6 gạch đầu dòng, mỗi dòng ≤ 160 ký tự |

### 3.3 Loại C — Sự cố Production, Post-mortem & Case Study Thiết kế

**Áp dụng cho:** Các bài `*-production-incidents`, `sre-slo-incident`, `system-design-flash-sale`, `system-design-payment-ledger`, `system-design-news-feed`, `system-design-ride-hailing`, `ai-capstone-*`.

| # | Mục (H2) | Bắt buộc | Mục đích |
|---|---|---|---|
| — | **Lead** (2–3 câu) | Có | Bối cảnh hệ thống, mức độ nghiêm trọng và bài học lớn nhất |
| 1 | **Bối cảnh hệ thống và yêu cầu / triệu chứng** | Có | Kiến trúc ban đầu (sơ đồ `text`), tải/ràng buộc cụ thể hoặc triệu chứng sự cố trên production |
| 2..k | **Phân tích chuyên sâu theo từng kịch bản / bài toán con** | Có | Với Post-mortem: `Timeline (sơ đồ flow) → Điều tra & Root cause → Khắc phục tức thời & triệt để`. Với Case Study: `Ước lượng & nút thắt → Thiết kế từng tầng → Xử lý trường hợp biên` |
| k+1 | **Trade-off và phương án thay thế** | Có | Vì sao chọn cách này mà không chọn cách kia; điểm giới hạn của thiết kế |
| k+2 | **Checklist phòng ngừa / Vận hành** | Có | Metric, alert, circuit breaker, diễn tập / runbook cần có trước khi lên production |
| k+3 | **Góc phỏng vấn** | Có | Câu hỏi thiết kế / xử lý sự cố kèm **follow-up** (ví dụ: "tải tăng 10× thì vỡ ở đâu trước?") |
| — | **Key takeaways** | Có (mục cuối) | 3–6 gạch đầu dòng, mỗi dòng ≤ 160 ký tự |

---

## 4. Một ví dụ xuyên suốt (nhưng không gượng ép)

- Ưu tiên chọn **một tình huống nghiệp vụ quen thuộc** (như **ShopNow** — đặt hàng, thanh toán, khuyến mãi, kho hàng — hoặc hệ thống ví điện tử/SaaS) và dùng xuyên suốt trong cùng một bài để người đọc không phải nạp lại ngữ cảnh nhiều lần.
- **Không ép dùng ShopNow** khi một ví dụ khác tự nhiên hơn nhiều (ví dụ bài về bảng xếp hạng game, hệ thống gọi xe, hay ví tiền đa ngoại tệ).
- Tên class, method phải mang nghĩa nghiệp vụ thật (`PlaceOrderService`, `DiscountRule`, `reserveStock()`); tránh `Foo`, `Bar`, `doSomething()`.

---

## 5. Quy tắc cho code, sơ đồ, testing và callout

### 5.1 Code

- Luôn ghi rõ ngôn ngữ cho fenced block: `java`, `yaml`, `properties`, `sql`, `bash`, `json`, `lua`, `text`, `flow`.
- Ưu tiên **Java 21** và **Spring Boot 3.x** (dùng `record`, `sealed interface`, constructor injection, không nhồi nhiều câu lệnh trên 1 dòng).
- **Câu dẫn trước code** + **giải thích sau code** tập trung vào *lý do chọn* và *bẫy dễ dính* (ví dụ `Propagation.REQUIRES_NEW` khi dùng `@TransactionalEventListener`).
- Comment trong code bằng tiếng Việt, ngắn, chỉ đặt ở dòng mang ý nghĩa quyết định.
- Một khối code ≤ 40 dòng. Dài hơn thì tách thành các phần rõ ràng.
- **Góc nhìn Testing**: Với bài Loại A và Loại B có code, khuyến khích kèm ít nhất **1 đoạn test ngắn (5–15 dòng JUnit/Mockito/Testcontainers)** hoặc chỉ rõ cách viết test kiểm chứng/tái hiện bug.

### 5.2 Sơ đồ (`flow` và `text`)

- **Sơ đồ luồng theo thời gian** (request qua các tầng, transaction xen kẽ, retry/failover, sự cố lan truyền): dùng khối ` ```flow ` theo cú pháp ở [`content/SPEC.md`](../content/SPEC.md#L72-L98).
  - Tối thiểu: bài `basic` ≥ 1 sơ đồ `flow`; `intermediate`/`advanced`/`expert` ≥ 2 sơ đồ `flow` (khi chủ đề có luồng tương tác).
  - Giới hạn: ≤ 4 actor, ≤ 12 bước mỗi sơ đồ; có giải thích sau ` | ` ở các bước quan trọng; có câu dẫn trước khối.
- **Sơ đồ cấu trúc** (kiến trúc khối, ranh giới module, cây quyết định, bố cục bộ nhớ): dùng ` ```text ` với ký tự ASCII, **rộng tối đa ~70 ký tự** để không vỡ dòng trên điện thoại.

### 5.3 Bảng

- Dùng cho so sánh phương án, tham số cấu hình (`Tham số | Mặc định | Ý nghĩa`), bảng phân loại.
- Tối đa 4–5 cột, mỗi ô ngắn gọn dễ quét mắt.

### 5.4 Callout

| Loại | Dùng khi | Số lượng gợi ý |
|---|---|---|
| `:::tip` | Mẹo thực chiến, cách kiểm chứng nhanh, kinh nghiệm review PR | 1–3 |
| `:::pitfall` | Bẫy nguy hiểm, dễ mắc trên production, hậu quả lớn | 1–3 |
| `:::interview` | Câu hỏi phỏng vấn + trả lời mẫu + **1–2 câu follow-up Senior** + lỗi bị trừ điểm | 1–2 |

Không lạm dụng callout; nội dung chính phải nằm trong thân bài. Luôn đóng đủ `:::`.

---

## 6. Độ chính xác và trung thực

- **Thông tin phụ thuộc phiên bản phải ghi phiên bản**: "từ Java 21", "PostgreSQL 15+", "Kafka 3.0+", "Spring Boot 3.2+".
- **Giá trị mặc định phải đúng** và nêu rõ phiên bản nếu đã thay đổi theo thời gian.
- **Số liệu minh hoạ phải được đánh dấu** ("số liệu minh hoạ") và phép tính bên trong phải tự nhất quán.
- **Không bịa benchmark, sự cố hay trích dẫn.** Chỉ nhắc tới sự cố công khai khi chắc chắn tồn tại.
- Khi có tranh luận trong cộng đồng (ví dụ Redlock, Microservices vs Modular Monolith), trình bày **lập luận các bên và điều kiện áp dụng** trước khi kết luận.
- Luôn nêu rõ **giới hạn của giải pháp**: nó giải quyết được trục nào và *không* giải quyết được gì.

---

## 7. Giọng văn và ngôn ngữ

- **Giọng văn kỹ sư đi làm, không học thuật:** nói thẳng bằng ngôn ngữ công việc hàng ngày (PR, Jira ticket, merge conflict, regression, blast radius, mock dependency, rollout production).
- **Tránh mẫu câu máy móc lặp đi lặp lại:** không kết thúc mọi mục con bằng cùng một nhãn cứng (như lặp lại "Hệ quả thực tế:" ở mọi đoạn); không dùng câu mở đầu sáo rỗng ("Trong thế giới công nghệ ngày nay...", "Như chúng ta đã biết...").
- Tiếng Việt có dấu, giữ nguyên thuật ngữ kỹ thuật tiếng Anh (`consumer group`, `connection pool`, `blast radius`, `idempotency`).
- Câu ngắn, đoạn văn 2–4 câu, một ý chính mỗi đoạn. Dùng "bạn" khi nói với người đọc; tránh "chúng ta" quá nhiều.
- Số viết theo kiểu Việt Nam trong văn xuôi (`2.000 request`, `0,5 giây`); giữ dạng gốc trong code và cấu hình (`0.01`, `30000`).

---

## 8. Độ dài theo hàm lượng kỹ thuật (không ép nhồi chữ)

Ưu tiên **mật độ thông tin thực chiến** thay vì kéo dài câu chữ cho đủ chỉ tiêu. Độ dài tham khảo (đã gồm code, bảng, sơ đồ):

| level | Độ dài tham khảo | Trọng tâm |
|---|---|---|
| `basic` | 1.800–3.200 từ | Nắm chắc bản chất, phân biệt hiểu lầm phổ biến, ví dụ code Before/After sạch |
| `intermediate` | 2.500–4.200 từ | Đi vào cơ chế chính, tình huống thực tế trong Spring/Java, testability, bẫy thường gặp |
| `advanced` | 3.200–5.200 từ | Chi tiết nội bộ, cấu hình & tham số thật, trade-off sâu, mục vận hành production bắt buộc |
| `expert` | 3.800–6.000 từ | Phân tích sự cố/case study ở quy mô lớn, xử lý trường hợp biên, so sánh kiến trúc |

`readTimeMin` = tổng số từ thân bài (`len(body.split())`) chia 200, làm tròn lên.

---

## 9. Khung bài mẫu nhanh (copy theo loại bài)

### 9.1 Khung Loại A (Công nghệ / Hạ tầng)

````markdown
---
id: art-<slug>
slug: <slug>
title: "<≤ 80 ký tự>"
summary: "<≤ 220 ký tự: bài giúp người đọc giải quyết/làm được gì>"
topic: <topic>
subtopic: "<subtopic>"
level: <basic|intermediate|advanced|expert>
readTimeMin: <số từ / 200 làm tròn lên>
tags: [..]
updatedAt: YYYY-MM-DD
relatedQuestions: [q-<topic>-NN]
relatedArticles: []
---

<Lead 2–3 câu: vấn đề thật trên hệ thống và vì sao Senior phải hiểu.>
*(Đã quen cơ bản? Bạn có thể nhảy thẳng tới Mục 3–4 để xem cấu hình Spring Boot và các bẫy production.)*

## 1. Tổng quan: bài toán và bản chất của <X>

### 1.1 Vấn đề thực tế
### 1.2 <X> là gì và đứng ở đâu trong hệ thống

## 2. Kiến trúc và cơ chế hoạt động

<Câu dẫn. Sơ đồ flow/text. Các bước đánh số và giá trị mặc định.>

## 3. Triển khai thực tế và kiểm thử

<Code/cấu hình Java 21 / Spring Boot 3.x + đoạn test hoặc lệnh kiểm chứng.>

## 4. Bẫy thường gặp và sự cố

### 4.1 <Tên bẫy>
- **Triệu chứng:** ...
- **Nguyên nhân:** ...
- **Cách phát hiện:** ...
- **Cách sửa:** ...

## 5. Trade-off, so sánh và khi nào không dùng

<Bảng so sánh + tối thiểu 2 trường hợp không dùng + cây quyết định text.>

## 6. Vận hành production

<Metric, alert, công cụ chẩn đoán, cấu hình production. (Bắt buộc với advanced/expert)>

## 7. Checklist áp dụng và review

- ...

## 8. Góc phỏng vấn

:::interview "<Câu hỏi chính>"
<Trả lời mẫu có cấu trúc.>

**Follow-up hay gặp:**
- *"..."* → <Hướng trả lời ngắn, thực chiến.>

**Bị trừ điểm:** <Các lỗi thường gặp.>
:::

## Key takeaways

- <3–6 ý, mỗi ý ≤ 160 ký tự>
````

### 9.2 Khung Loại B (Thiết kế / Nguyên lý / Pattern / Java-Spring Coding)

````markdown
---
id: art-<slug>
slug: <slug>
title: "<≤ 80 ký tự>"
summary: "<≤ 220 ký tự>"
topic: <topic>
subtopic: "<subtopic>"
level: <basic|intermediate|advanced|expert>
readTimeMin: <số từ / 200 làm tròn lên>
tags: [..]
updatedAt: YYYY-MM-DD
relatedQuestions: [q-<topic>-NN]
relatedArticles: []
---

<Lead 2–3 câu: nỗi đau thật trong codebase Java/Spring và điều bài viết giúp bạn giải quyết.>

## 1. Bài toán thực tế và bản chất của <X>

### 1.1 Nỗi đau trong codebase (kèm 10–15 dòng code xấu)
### 1.2 Bản chất và mô hình tư duy

## 2. <Khía cạnh / Nguyên lý 1>: từ code xấu tới thiết kế gọn

<Before (code xấu) → Bản chất + sơ đồ flow → After (code sạch) → Lưu ý Spring/Production & Unit Test.>

## 3. <Khía cạnh / Nguyên lý 2>: ...

## 4. Bẫy thường gặp và over-engineering

### 4.1 <Tên bẫy>
Triệu chứng / Nguyên nhân / Cách phát hiện / Cách sửa

## 5. Trade-off và khi nào không dùng

<Bảng so sánh Không áp dụng / Vừa đủ / Quá đà + cây quyết định text.>

## 6. Checklist khi Review PR

- <4–6 dấu hiệu/câu hỏi dùng ngay khi review PR trong team>

## 7. Góc phỏng vấn

:::interview "<Câu hỏi chính>"
<Trả lời mẫu kèm ví dụ Java/Spring thật.>

**Follow-up hay gặp:**
- *"..."* → <Hướng trả lời thực chiến.>

**Bị trừ điểm:** ...
:::

## Key takeaways

- <3–6 ý, mỗi ý ≤ 160 ký tự>
````

---

## 10. Checklist trước khi hoàn thành bài

**Dẫn dắt và giọng văn**

- [ ] Chọn đúng khuôn mẫu (Loại A / Loại B / Loại C), không ép gượng tiêu đề.
- [ ] Giọng văn tự nhiên như Senior chia sẻ kinh nghiệm đi làm; không học thuật, không lặp khuôn mẫu câu cứng nhắc.
- [ ] Không lặp bảng so sánh giữa đầu bài và mục Trade-off; không còn mục thừa "Bài viết này đi qua những gì".
- [ ] Mọi thuật ngữ chuyên ngành được giải thích ngắn gọn ngay lần đầu xuất hiện.
- [ ] Mỗi khối code ≤ 40 dòng, có câu dẫn trước và giải thích điểm quyết định sau.

**Chiều sâu thực chiến**

- [ ] Mỗi mục lớn làm rõ **chủ thể là gì, lưu trữ/cấu tạo ra sao và vận hành thế nào** bằng mô hình trực quan có dữ liệu mẫu trước khi đi vào tham số nâng cao hay edge case.
- [ ] Có ít nhất 1 sơ đồ `flow` (với bài có luồng tương tác) và sơ đồ cấu trúc `text` rộng ≤ 70 ký tự minh hoạ mô hình cốt lõi.
- [ ] Có phiên bản Before → After cho các phần refactor/lỗi phổ biến, kèm góc nhìn Testing hoặc cách kiểm chứng.
- [ ] Mỗi bẫy có đủ 4 phần: Triệu chứng → Nguyên nhân → Cách phát hiện → Cách sửa.
- [ ] Có mục Checklist áp dụng / Review PR (hoặc Checklist vận hành với Loại C).
- [ ] Có ít nhất 1 callout `:::interview` kèm câu hỏi follow-up kiểu Senior và lỗi bị trừ điểm.

**Chính xác & Định dạng (SPEC + validator)**

- [ ] Thông tin theo phiên bản có ghi phiên bản; số liệu minh hoạ được đánh dấu rõ; không bịa benchmark/sự cố.
- [ ] Không làm mất kiến thức đang được kiểm tra bởi `relatedQuestions` và `quizzes` liên quan.
- [ ] Front matter đủ trường; `slug` trùng tên file; `id` = `art-<slug>`; `summary` ≤ 220 ký tự; `readTimeMin` đã tính lại.
- [ ] Không dùng H1, không dùng HTML thô; H2 đánh số `## N. ...` trừ `## Key takeaways` (3–6 ý, mỗi ý ≤ 160 ký tự).
- [ ] `python content/tools/validate_content.py` trả về 0 lỗi.

---

## 11. Cách dùng tài liệu này khi yêu cầu AI viết hoặc sửa bài

```text
Viết lại (hoặc viết mới) bài theo docs/ARTICLE_WRITING_RULES.md (v2) và content/SPEC.md.
Chủ đề: <Tên bài / slug>
Loại bài: <Loại A: Công nghệ | Loại B: Thiết kế & Coding | Loại C: Sự cố & Case Study>
topic: <topic> | level: <level> | relatedQuestions: [...]
Yêu cầu thêm: giọng thực chiến cho Java backend 5–6 năm kinh nghiệm, giữ đủ kiến thức khớp questions/quizzes hiện có, chạy validate_content.py sau khi sửa.
```
