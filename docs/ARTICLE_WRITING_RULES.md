# Quy tắc viết bài chuyên sâu – InterviewVault

Tài liệu này là **bộ quy tắc bắt buộc** khi viết (hoặc yêu cầu AI viết) một bài chuyên sâu cho InterviewVault. Nó bổ sung cho [`content/SPEC.md`](../content/SPEC.md): SPEC quy định **định dạng dữ liệu** (front matter, callout, validator), còn tài liệu này quy định **cách dẫn dắt, cấu trúc và chất lượng nội dung**.

> **Nguyên tắc số 1:** Người đọc phải hiểu **mình đang đọc về cái gì, nó dùng để làm gì và tại sao cần nó** trước khi thấy bất kỳ dòng code, cấu hình hay chi tiết nội bộ nào.

---

## 1. Người đọc là ai

- Lập trình viên Java backend người Việt, đang ôn phỏng vấn lên **Senior**.
- Có nền tảng lập trình vững nhưng **có thể chưa từng dùng** công nghệ của bài (chưa đụng Kafka, chưa nghe virtual thread, chưa đọc plan của PostgreSQL bao giờ).
- Đọc trên web và điện thoại, thường đọc từng đoạn ngắn, cần biết mình đang ở đâu trong bài.

Hệ quả: **không được giả định người đọc đã biết thuật ngữ, bối cảnh hay động cơ.** Bài viết phải tự đứng được một mình.

## 2. Nguyên tắc dẫn dắt: đi từ "tại sao" tới "như thế nào"

Mọi bài đi theo trình tự **từ tổng quan tới chi tiết**, không đảo ngược:

```text
Vấn đề  →  Nó là gì  →  Dùng để làm gì / vì sao chọn nó  →  Khái niệm nền
   →  Cơ chế hoạt động (sơ đồ)  →  Cách dùng (code)  →  Bẫy & sự cố
   →  Trade-off & lựa chọn thay thế  →  Vận hành production  →  Góc phỏng vấn  →  Key takeaways
```

Năm quy tắc dẫn dắt:

1. **Không code trước mục Tổng quan.** Code, cấu hình, lệnh CLI, plan, log chỉ được xuất hiện từ mục 3 trở đi.
2. **Định nghĩa trước khi dùng.** Thuật ngữ lần đầu xuất hiện phải được **in đậm** và giải thích ngay trong câu đó hoặc đã có trong bảng thuật ngữ (mục 2 của bài).
3. **Sơ đồ trước code.** Khi giải thích một cơ chế, đưa sơ đồ hoặc mô tả từng bước trước, sau đó mới tới code minh hoạ.
4. **Mỗi mục lớn mở đầu bằng một "câu cầu nối"** (1–2 câu) nói mục này trả lời câu hỏi gì và vì sao người đọc cần nó lúc này.
5. **Mỗi khối code có câu dẫn trước và giải thích sau.** Câu dẫn nói khối code minh hoạ điều gì, cần để ý dòng nào; phần sau giải thích kết quả hoặc điều rút ra.

## 3. Cấu trúc bắt buộc của một bài

### 3.1 Khung mục (H2)

| # | Mục | Bắt buộc | Có code? | Mục đích |
|---|---|---|---|---|
| — | **Lead** (đoạn mở đầu, không có heading) | Có | Không | 2–3 câu: chủ đề là gì, vấn đề gì, vì sao Senior phải biết |
| 1 | **Tổng quan: X là gì và tại sao cần** | Có | **Không** | Bức tranh toàn cảnh (xem 3.2) |
| 2 | **Khái niệm nền và thuật ngữ** | Có | Không (sơ đồ được phép) | Bảng thuật ngữ + mô hình tư duy |
| 3 | **Cơ chế hoạt động** | Có | Ít, chỉ để minh hoạ | Bên trong nó chạy thế nào, có sơ đồ |
| 4 | **Sử dụng trong thực tế** | Có | Có | Code/cấu hình Java, Spring Boot, CLI chạy được |
| 5 | **Bẫy thường gặp và sự cố** | Có | Có | Lỗi kinh điển, triệu chứng, cách phát hiện, cách sửa |
| 6 | **Trade-off, so sánh và khi nào không dùng** | Có | Không bắt buộc | Bảng so sánh với phương án thay thế, cây quyết định |
| 7 | **Vận hành production** | Bắt buộc với `advanced`, `expert` | Có | Metric, công cụ chẩn đoán, cấu hình, checklist |
| 8 | **Góc phỏng vấn** | Có | Không bắt buộc | Câu hỏi hay gặp, cách trả lời tốt, câu trả lời bị trừ điểm |
| — | **Key takeaways** | Có (luôn là mục cuối) | Không | 3–6 ý, mỗi ý ≤ 160 ký tự |

Được phép tách một mục thành hai (ví dụ cơ chế phức tạp thành "3. Cơ chế A" và "4. Cơ chế B") nhưng **không được bỏ hoặc đảo thứ tự** các mục 1, 2 và mục cơ chế. Tiêu đề H2 luôn đánh số `## N. ...` (yêu cầu của validator), trừ `## Key takeaways`.

### 3.2 Mục 1 "Tổng quan" – chi tiết bắt buộc

Đây là mục quan trọng nhất của bài. Người đọc chỉ đọc mục này cũng phải trả lời được: **nó là gì, giải quyết vấn đề gì, dùng khi nào, tại sao chọn nó.** Mục 1 có đủ các mục con sau, theo đúng thứ tự:

#### 1.1 Vấn đề cần giải quyết

- Mô tả một **tình huống thực tế cụ thể** trong hệ thống backend (ưu tiên bối cảnh thương mại điện tử, thanh toán, SaaS mà người đọc dễ hình dung).
- Nói rõ **chuyện gì xảy ra nếu không có giải pháp**: chậm, mất dữ liệu, trùng giao dịch, sập service, tốn tiền.
- Có thể dùng một con số đơn giản để thấy mức độ nghiêm trọng (ví dụ: 200 thread × 100 ms = tối đa 2.000 request/giây).

#### 1.2 X là gì

- **Định nghĩa 1–2 câu bằng ngôn ngữ thường**, không dùng thuật ngữ chưa giải thích.
- **Một phép so sánh đời thường** (analogy) giúp hình dung, kèm nói rõ phép so sánh đúng tới đâu.
- Vị trí của X trong hệ thống: nằm ở tầng nào, đứng cạnh những thành phần nào (sơ đồ khối nhỏ bằng ` ```text ` được khuyến khích).

#### 1.3 Dùng để làm gì

- 3–5 **use case điển hình**, mỗi cái một dòng, gắn với bài toán cụ thể.
- Nêu ít nhất một ví dụ hệ thống/sản phẩm thực tế hay dùng (nếu có và chắc chắn đúng).

#### 1.4 Vì sao chọn X (và khi nào không)

- **Bảng so sánh ngắn** X với 2–3 phương án thay thế phổ biến: ưu điểm, nhược điểm, khi nào phù hợp.
- **Khi nào không nên dùng X**: tối thiểu 2 trường hợp.

#### 1.5 Bài viết này đi qua những gì

- Danh sách ngắn các phần tiếp theo và **đọc xong người đọc làm được gì** (ví dụ: "đọc được một plan EXPLAIN ANALYZE và chỉ ra node gây chậm").

### 3.3 Mục 2 "Khái niệm nền và thuật ngữ"

- **Bảng thuật ngữ** gồm 5–12 thuật ngữ sẽ xuất hiện trong bài: `Thuật ngữ | Giải thích ngắn | Ví dụ`.
- Một **mô hình tư duy** (mental model): sơ đồ hoặc mô tả các thành phần chính và quan hệ giữa chúng.
- Thuật ngữ giữ nguyên tiếng Anh; phần giải thích bằng tiếng Việt.

### 3.4 Từ mục 3 trở đi

- **Cơ chế hoạt động**: mô tả theo **từng bước đánh số** ("1. Client gửi... 2. Broker ghi...") hoặc timeline. Có ít nhất một sơ đồ.
- **Sử dụng thực tế**: code tối thiểu nhưng chạy được, ưu tiên Java 21 và Spring Boot 3.x. Luôn có phiên bản "sai" và phiên bản "đúng" nếu có lỗi phổ biến.
- **Bẫy và sự cố**: mỗi bẫy có đủ 4 phần **Triệu chứng → Nguyên nhân → Cách phát hiện → Cách sửa**.
- **Trade-off**: kết thúc bằng bảng hoặc cây quyết định "dùng / cân nhắc / không dùng".
- **Góc phỏng vấn**: tối thiểu 1 callout `:::interview`, đưa câu trả lời mẫu có cấu trúc, và chỉ ra câu trả lời nào bị trừ điểm.

## 4. Một ví dụ xuyên suốt

- Chọn **một tình huống nghiệp vụ** ngay ở mục 1.1 (ví dụ: hệ thống đặt hàng, ví điện tử, trang quản trị SaaS đa tenant) và **dùng lại** nó trong các mục cơ chế, code, sự cố.
- Không đổi bối cảnh ví dụ giữa chừng khi không cần thiết; người đọc không phải tải lại ngữ cảnh mới ở mỗi mục.

## 5. Quy tắc cho code, sơ đồ và bảng

### 5.1 Code

- Luôn có ngôn ngữ cho fenced block: `java`, `yaml`, `properties`, `sql`, `bash`, `json`, `lua`, `text`.
- **Câu dẫn trước code**: "Đoạn code dưới đây cho thấy... Để ý dòng..."
- **Giải thích sau code**: kết quả là gì, điều gì đã thay đổi so với cách cũ.
- Comment trong code bằng tiếng Việt, ngắn, chỉ ở dòng quan trọng.
- Một khối code ≤ 40 dòng. Dài hơn thì tách và giải thích từng phần.
- Không viết code giả kiểu `doSomething()` nếu có thể đặt tên theo ví dụ xuyên suốt (`placeOrder()`, `reserveStock()`).

### 5.2 Sơ đồ

- Dùng ` ```text ` với ký tự ASCII (validator không cho HTML, chưa hỗ trợ Mermaid).
- Rộng tối đa khoảng 70 ký tự để không vỡ trên điện thoại.
- Timeline sự cố vẽ theo cột thời gian hoặc cột tác nhân (Client A | Server | Client B).

### 5.3 Bảng

- Dùng cho so sánh, tham số cấu hình (`Tham số | Mặc định | Ý nghĩa`), thuật ngữ.
- Tối đa khoảng 5 cột; nội dung ô ngắn.

### 5.4 Callout

| Loại | Dùng khi | Số lượng gợi ý |
|---|---|---|
| `:::tip` | Mẹo, best practice có tác động lớn | 1–3 |
| `:::pitfall` | Lỗi nguy hiểm, dễ mắc, hậu quả lớn | 1–3 |
| `:::interview` | Câu hỏi phỏng vấn và cách trả lời | 1–2 |

Không lạm dụng callout; nội dung chính phải nằm trong thân bài.

## 6. Độ chính xác và trung thực

- **Thông tin phụ thuộc phiên bản phải ghi phiên bản**: "từ Java 21", "PostgreSQL 15+", "Kafka 3.0 trở đi", "Spring Boot 3.2+".
- **Giá trị mặc định phải đúng** và ghi rõ là mặc định của phiên bản nào nếu đã thay đổi theo thời gian.
- **Số liệu minh hoạ phải được đánh dấu** ("số liệu minh hoạ") và tự nhất quán (phép tính khớp, đơn vị đúng).
- **Không bịa benchmark, sự cố hay trích dẫn.** Chỉ nhắc tới sự cố công khai (ví dụ bài post-mortem của một công ty) khi chắc chắn tồn tại; mô tả ở mức tóm tắt.
- Khi có tranh luận trong cộng đồng (ví dụ Redlock), trình bày **lập luận của các bên** trước rồi mới nêu kết luận.
- Nói rõ **giới hạn của giải pháp**: nó không xử lý được điều gì.

## 7. Giọng văn và ngôn ngữ

- Tiếng Việt có dấu, giữ nguyên thuật ngữ kỹ thuật tiếng Anh (`consumer group`, `connection pool`, `index`).
- Câu ngắn, mỗi đoạn 2–5 câu, một ý chính mỗi đoạn.
- Viết cho người **chưa biết** nhưng **thông minh**: giải thích đủ, không giảng giải dài dòng, không lặp ý.
- Tránh câu sáo rỗng ("Trong thế giới công nghệ ngày nay...", "Như chúng ta đã biết..."). Câu đầu tiên của bài phải nói tới vấn đề thật.
- Dùng "bạn" khi nói với người đọc; tránh "chúng ta" quá nhiều.
- Số viết theo kiểu Việt Nam: `2.000 request`, `0,5 giây`; giữ dạng gốc trong code và cấu hình (`0.01`, `30000`).

## 8. Độ dài và độ sâu theo cấp độ

| level | Độ dài thân bài | Mục 1 Tổng quan | Cơ chế nội bộ | Mục Vận hành production |
|---|---|---|---|---|
| `basic` | 1.500–2.500 từ | Rất kỹ, nhiều ví dụ đời thường | Mức khái niệm | Không bắt buộc |
| `intermediate` | 2.500–3.500 từ | Kỹ | Đi vào cơ chế chính | Khuyến khích |
| `advanced` | 3.500–5.000 từ | Đủ 5 mục con, súc tích | Chi tiết, có số liệu và cấu hình | Bắt buộc |
| `expert` | 4.000–6.000 từ | Đủ 5 mục con, súc tích | Sâu tới mức triển khai, so sánh phiên bản | Bắt buộc, có case study sự cố |

Ở **mọi cấp độ**, mục 1 Tổng quan đều bắt buộc. Bài cấp cao chỉ được viết mục này **ngắn gọn hơn**, không được bỏ.

`readTimeMin` = số từ thân bài / 200, làm tròn lên.

## 9. Ví dụ: mở bài sai và mở bài đúng

### Sai: nhảy thẳng vào chi tiết

```markdown
## 1. Bài toán: Little's Law và giới hạn thread-per-request

Tomcat mặc định `server.tomcat.threads.max=200`. Nếu mỗi request mất 100 ms...

## 2. Mô hình M:N: virtual thread, carrier và scheduler

Virtual thread là một instance của `java.lang.Thread`... bọc một continuation...
```

Vấn đề: người đọc chưa biết virtual thread là gì, thread-per-request là gì, "carrier" và "continuation" là gì, và tại sao lại phải quan tâm.

### Đúng: tổng quan trước

```markdown
## 1. Tổng quan: virtual thread là gì và tại sao cần

### 1.1 Vấn đề cần giải quyết
Một API đặt hàng mất 100 ms cho mỗi request, nhưng 90 ms trong đó chỉ là chờ
database và dịch vụ thanh toán trả lời. Trong lúc chờ, thread xử lý request
không làm gì nhưng vẫn bị giữ chặt... Khi lượng truy cập tăng đột biến,
server hết thread và request mới phải xếp hàng, dù CPU vẫn rảnh.

### 1.2 Virtual thread là gì
**Virtual thread** là thread "nhẹ" do JVM quản lý thay vì hệ điều hành. Khi nó
phải chờ I/O, JVM cất nó sang một bên và dùng thread hệ điều hành bên dưới để
chạy việc khác. Hình dung như nhân viên nhà hàng: thay vì đứng chờ bếp nấu xong
mới phục vụ bàn tiếp theo, nhân viên ghi order rồi đi phục vụ bàn khác...

### 1.3 Dùng để làm gì
- Service REST gọi nhiều database/API, phần lớn thời gian là chờ.
- ...

### 1.4 Vì sao chọn virtual thread (và khi nào không)
| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Thread pool truyền thống | ... | ... | ... |
| Reactive (WebFlux) | ... | ... | ... |
| Virtual thread | ... | ... | ... |

### 1.5 Bài viết này đi qua những gì
...
```

## 10. Khung bài mẫu (copy để bắt đầu)

````markdown
---
id: art-<slug>
slug: <slug>
title: "<≤ 80 ký tự>"
summary: "<≤ 220 ký tự: bài giúp người đọc hiểu/làm được gì>"
topic: <topic>
subtopic: "<subtopic>"
level: <basic|intermediate|advanced|expert>
readTimeMin: <số từ / 200>
tags: [..]
updatedAt: YYYY-MM-DD
relatedQuestions: [q-<topic>-NN]
relatedArticles: []
---

<Lead 2–3 câu: chủ đề là gì, vấn đề gì, vì sao Senior phải biết.>

## 1. Tổng quan: <X> là gì và tại sao cần

### 1.1 Vấn đề cần giải quyết
### 1.2 <X> là gì
### 1.3 Dùng để làm gì
### 1.4 Vì sao chọn <X> (và khi nào không)
### 1.5 Bài viết này đi qua những gì

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|

## 3. Cơ chế hoạt động

<Câu cầu nối. Sơ đồ. Các bước đánh số.>

## 4. Sử dụng trong thực tế

<Câu dẫn → code → giải thích. Phiên bản sai/đúng nếu có.>

## 5. Bẫy thường gặp và sự cố

### 5.1 <Tên bẫy>
Triệu chứng / Nguyên nhân / Cách phát hiện / Cách sửa

## 6. Trade-off, so sánh và khi nào không dùng

## 7. Vận hành production

## 8. Góc phỏng vấn

:::interview "<Câu hỏi>"
<Câu trả lời mẫu có cấu trúc; câu trả lời bị trừ điểm.>
:::

## Key takeaways

- <3–6 ý, mỗi ý ≤ 160 ký tự>
````

## 11. Checklist trước khi hoàn thành bài

**Dẫn dắt và dễ hiểu**

- [ ] Người chưa từng nghe về X, chỉ đọc lead + mục 1, trả lời được: X là gì, giải quyết vấn đề gì, dùng khi nào, vì sao chọn nó thay vì cách khác.
- [ ] Không có code/cấu hình/lệnh nào trước mục 3.
- [ ] Mọi thuật ngữ được định nghĩa trước hoặc ngay khi xuất hiện lần đầu.
- [ ] Mỗi mục H2 có câu cầu nối ở đầu.
- [ ] Mỗi khối code có câu dẫn trước và giải thích sau.
- [ ] Có một ví dụ nghiệp vụ xuyên suốt.

**Chiều sâu**

- [ ] Có ít nhất một sơ đồ cơ chế hoạt động.
- [ ] Có bảng so sánh với phương án thay thế và trường hợp không nên dùng.
- [ ] Mỗi bẫy có đủ triệu chứng, nguyên nhân, cách phát hiện, cách sửa.
- [ ] Bài `advanced`/`expert` có mục vận hành production với metric và công cụ cụ thể.
- [ ] Có ít nhất một callout `:::interview` với câu trả lời mẫu.

**Chính xác**

- [ ] Thông tin theo phiên bản đều ghi phiên bản; giá trị mặc định đã kiểm tra.
- [ ] Số liệu minh hoạ được đánh dấu và tự nhất quán.
- [ ] Không có benchmark, sự cố hay trích dẫn bịa đặt.

**Định dạng (theo SPEC và validator)**

- [ ] Front matter đủ trường; `slug` trùng tên file; `id` = `art-<slug>`; summary ≤ 220 ký tự.
- [ ] Không dùng H1, không dùng HTML thô; H2 đánh số `## N. ...`.
- [ ] Callout chỉ dùng `tip`, `pitfall`, `interview` và đóng đủ `:::`.
- [ ] Mục cuối là `## Key takeaways` với 3–6 ý, mỗi ý ≤ 160 ký tự.
- [ ] Câu hỏi trong `relatedQuestions` tồn tại và trỏ ngược `article` về bài này.
- [ ] `python3 content/tools/validate_content.py` không báo lỗi.

## 12. Cách dùng tài liệu này khi yêu cầu AI viết bài

Gửi kèm tài liệu này và một yêu cầu ngắn, ví dụ:

```text
Viết bài chuyên sâu theo docs/ARTICLE_WRITING_RULES.md và content/SPEC.md.
Chủ đề: Kafka consumer group và rebalancing
topic: kafka | level: advanced | relatedQuestions: [q-kafka-03]
Ví dụ xuyên suốt: hệ thống xử lý đơn hàng thương mại điện tử.
```

Sau khi nhận bài, đối chiếu với checklist ở mục 11 trước khi đưa vào `content/articles/`.
