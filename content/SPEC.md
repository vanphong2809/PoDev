# InterviewVault – Đặc tả nội dung

Nội dung là **dữ liệu trong repo** (Markdown + YAML), không nằm trong database. Backend nạp (import) vào PostgreSQL khi khởi động, idempotent theo `id`. Sửa nội dung = sửa file + commit + restart (hoặc gọi `POST /api/admin/content/reload`).

## 1. Phân loại (taxonomy)

### 13 chủ đề (`topic`)

| topic | Tên hiển thị | subtopic gợi ý |
|---|---|---|
| `java` | Java | Core, Collections, Concurrency/JMM, JVM & GC, Java 17/21, Spring Boot |
| `spring` | Spring | IoC/DI, Spring Boot, MVC, Data JPA, @Transactional, Testing |
| `design-pattern` | Design Pattern | Nhập môn, Creational, Structural, Behavioral, Patterns trong Spring, Patterns trong Java hiện đại, Thiết kế & refactoring |
| `solid-clean` | SOLID & Clean Architecture | SOLID, Clean/Hexagonal, DDD nhẹ |
| `system-design` | System Design | Scaling, Consistency, Rate limiting, Saga |
| `security` | Security | AuthN/AuthZ, OAuth2/OIDC, OWASP, Crypto |
| `kafka` | Kafka | Delivery semantics, Consumer group, Exactly-once |
| `redis` | Redis | Caching, Cluster, Persistence, Lock |
| `database` | Database | Isolation, Index, Query plan, Replication |
| `elasticsearch` | Elasticsearch | Relevance, Mapping, Shard, Aggregation |
| `aws` | AWS | VPC, IAM, Compute, Messaging |
| `devops` | DevOps | Docker, Kubernetes, CI/CD, IaC, SRE |
| `ai` | AI & Agents | Nền tảng LLM, Prompt, Tool use & RAG, Agent & Workflow, Multi-agent, Production |

### 4 cấp độ (`level`)

| level | Nhãn | Người đọc cần gì |
|---|---|---|
| `basic` | Cơ bản | Biết định nghĩa, dùng được API |
| `intermediate` | Trung cấp | Hiểu cơ chế bên trong, biết khi nào dùng |
| `advanced` | Nâng cao | Biết trade-off, cấu hình production, debug |
| `expert` | Chuyên gia | Phân tích sự cố, thiết kế hệ thống, so sánh phương án |

## 2. Bài viết (`content/articles/<slug>.md`)

Front matter bắt buộc:

```yaml
id: art-<slug>            # duy nhất, bắt đầu bằng "art-"
slug: <slug>              # kebab-case, trùng tên file
title: string             # ≤ 80 ký tự
summary: string           # ≤ 220 ký tự, hiện ở thẻ bài viết
topic: java               # thuộc 10 topic ở trên
subtopic: "JVM & GC"
level: advanced           # basic | intermediate | advanced | expert
readTimeMin: 14           # số nguyên, ~200 từ/phút kèm code
tags: [gc, g1, zgc]
updatedAt: 2026-11-10     # YYYY-MM-DD
relatedQuestions: [q-java-03, ...]   # id câu hỏi tồn tại → "Câu hỏi liên quan"
relatedArticles: [other-slug]        # tuỳ chọn
```

Thân bài (Markdown, GFM):

- `##` mục lớn, đánh số "1. …"; `###` mục con. `#` (H1) **không dùng** (tiêu đề lấy từ front matter).
- Đoạn mở đầu ngay sau front matter là **lead** (1–3 câu): vấn đề + vì sao Senior phải biết.
- Code: fenced block có ngôn ngữ (` ```java `, ` ```yaml `, ` ```bash `, ` ```json `, ` ```sql `, ` ```text `, ` ```flow `).
- Callout dạng container directive, 3 loại, tiêu đề tuỳ chọn:

  ```
  :::tip Tiêu đề ngắn
  Nội dung (Markdown inline).
  :::
  ```

  | Loại | Ý nghĩa |
  |---|---|
  | `tip` | Mẹo / best practice |
  | `pitfall` | Lỗi hay gặp, bẫy |
  | `interview` | Interviewer thường hỏi gì, trả lời đúng ra sao |

- Sơ đồ luồng có hoạt ảnh: fenced block ngôn ngữ `flow`. Web vẽ thành sequence diagram chạy từng bước (tự phát khi cuộn tới, có nút Phát/Dừng, bước trước/sau, tôn trọng `prefers-reduced-motion`); mobile hiện tại hiển thị nguyên văn như khối code. Dùng cho **luồng giao tiếp giữa nhiều thành phần theo thời gian** (ai gọi ai, theo thứ tự nào, lỗi lan đi đâu); sơ đồ cấu trúc (class, khối) vẫn dùng ` ```text `. Luôn có câu dẫn trước khối. Nên ≤ 4 actor và ≤ 12 bước.

  ````
  ```flow
  title: Tiêu đề sơ đồ
  actors: Client, OrderService, Database
  Client -> OrderService: placeOrder() | Giải thích hiện ở dòng chú thích khi tới bước này
  OrderService -> OrderService: kiểm tra giỏ hàng
  OrderService -> Database: INSERT orders
  Database --> OrderService: ok
  note OrderService: ghi chú trên một actor
  note: ghi chú trải ngang sơ đồ
  OrderService -x Client: 500
  ```
  ````

  | Cú pháp | Ý nghĩa |
  |---|---|
  | `A -> B: nhãn` | Lời gọi (nét liền). `A -> A` là tự gọi |
  | `A --> B: nhãn` | Trả về (nét đứt) |
  | `A -x B: nhãn` | Lỗi / exception (màu đỏ) |
  | `note A: chữ`, `note: chữ` | Ghi chú trên một actor / trải ngang |
  | `nhãn \| giải thích` | Phần sau ` \| ` chỉ hiện ở dòng chú thích bên dưới sơ đồ |
  | `title:`, `actors:` | Tiêu đề; thứ tự cột (bỏ qua thì theo thứ tự xuất hiện). Đã khai báo `actors` thì mọi actor phải nằm trong danh sách |
  | `# ...` | Chú thích của tác giả, không hiển thị |

  Quanh mũi tên phải có khoảng trắng. Parser và layout ở `web/src/lib/flow.ts`, component ở `web/src/components/FlowDiagram.tsx`; validator kiểm tra cùng cú pháp.

- Mục cuối **bắt buộc**: `## Key takeaways` – 3–6 gạch đầu dòng, mỗi dòng ≤ 160 ký tự. Importer tách mục này ra trường `keyTakeaways` (không render lặp ở body).
- Không chèn "Câu hỏi liên quan" vào body; UI lấy từ `relatedQuestions`.
- Không dùng HTML thô. Bảng dùng cú pháp GFM.
- Giọng văn: tiếng Việt, giữ nguyên thuật ngữ kỹ thuật tiếng Anh. Câu ngắn, có số liệu/giá trị mặc định cụ thể khi có.

Mục lục (TOC) do client sinh từ các `##`/`###`.

## 3. Câu hỏi (`content/questions/<topic>.yml`)

```yaml
topic: kafka
questions:
  - id: q-kafka-01              # q-<topic>-NN, duy nhất toàn bộ
    title: "Làm sao không mất message trong Kafka?"
    subtopic: "Delivery semantics"
    level: advanced
    frequent: true              # gắn nhãn "Hay gặp"
    tags: [acks, replication]
    estimatedSeconds: 180       # thời gian trả lời mẫu khi mock
    article: art-kafka-exactly-once   # id bài viết hoặc null → nút "Đọc bài chuyên sâu"
    short: |                    # Trả lời ngắn (30 giây), 2–4 câu
      ...
    detail: |                   # Giải thích sâu (Markdown), 120–300 từ
      ...
    code:                       # tuỳ chọn (null nếu không cần)
      language: properties
      text: |
        ...
    followups:                  # 2–4 câu hỏi nối tiếp interviewer hay hỏi
      - "..."
    pitfalls:                   # 1–3 lỗi hay gặp / câu trả lời bị trừ điểm
      - "..."
```

Mỗi câu hỏi **phải** có `short`, `detail`, ≥ 2 `followups`, ≥ 1 `pitfalls`.

Luồng học (UI): ẩn đáp án → "Hiện đáp án" → hiển thị theo thứ tự `short` → `detail` → `code` → `followups` → `pitfalls` → tự chấm Quên / Mơ hồ / Nhớ / Thành thạo.

### 3.1 Trắc nghiệm (`content/quizzes/<topic>.yml`)

Bộ câu hỏi trắc nghiệm 4 phương án, tách riêng khỏi câu hỏi phỏng vấn (không có SRS, không liên kết hai chiều với bài viết). Số câu mỗi chủ đề đang được mở rộng **từng chủ đề một**:

| Mức | Tổng | `basic` | `intermediate` | `advanced` | `expert` | Chọn nhiều (`multiple`) | Chủ đề |
|---|---|---|---|---|---|---|---|
| Mở rộng (đích của mọi chủ đề) | **200** | 80 | 60 | 40 | 20 | khoảng 60 (48–80) | `java`, `spring`, `design-pattern`, `solid-clean`, `system-design`, `security`, `kafka`, `redis`, `database`, `elasticsearch` |
| Ban đầu (chưa mở rộng) | 50 | 14 | 16 | 12 | 8 | khoảng 15 (12–20) | các chủ đề còn lại |

Mở rộng xong chủ đề nào thì thêm chủ đề đó vào `QUIZ_TOPIC_LEVEL_QUOTA` của validator và cập nhật bảng trên. Trong một chủ đề, hai câu không được hỏi cùng một ý (validator chỉ bắt được trường hợp trùng nguyên văn câu hỏi, code và phương án).

```yaml
topic: java
quizzes:
  - id: qz-java-01              # qz-<topic>-NN hoặc -NNN, duy nhất toàn bộ; không đánh lại số câu cũ
    type: single                # single (đúng 1 đáp án) | multiple (2–3 đáp án đúng)
    subtopic: "Java Core"
    level: basic
    tags: [string, equals]      # chữ, không dùng số trần
    question: |                 # Markdown (có thể có `code` inline)
      Đoạn code sau in ra gì?
    code:                       # tuỳ chọn (null nếu không cần)
      language: java
      text: |
        ...
    options:                    # đúng 4 phương án, đặt trong dấu nháy kép, không trùng nhau
      - "..."
      - "..."
      - "..."
      - "..."
    answer: [C]                 # chữ cái A–D; multiple: [A, C]
    explanation: |              # Markdown, 15–220 từ: vì sao đúng và vì sao các phương án khác sai
      ...
    article: art-java-core-essentials   # id bài viết hoặc null → nút "Đọc bài"
```

Quy ước viết:

- Phương án luôn **đặt trong dấu nháy kép** (YAML đọc `true`, `1`, `null` trần thành kiểu khác và importer sẽ từ chối).
- Không nhắc chữ cái trong phương án hoặc lời giải thích ("đáp án A", "cả B và C"): thứ tự phương án có thể đổi sau này.
- Phân bố vị trí đáp án đều giữa A–D: câu chọn 1 không chữ nào quá 40%, câu chọn nhiều không chữ nào chiếm quá 35% tổng số lần được chọn đúng (tránh đoán mò kiểu "chọn A và B"); câu chọn nhiều có 2–3 đáp án đúng.
- Chấm theo kiểu tất cả hoặc không: câu chọn nhiều chỉ đúng khi chọn đủ và không chọn thừa.
- Web chấm ngay trên trình duyệt (API trả luôn `answers`), nên nội dung này chỉ để học, không dùng để thi có tính điểm.

## 4. Quy mô nội dung

Kế hoạch chi tiết (chủ đề, bài viết, thứ tự thực hiện) nằm ở [`docs/CONTENT_PLAN.md`](../docs/CONTENT_PLAN.md).

Mỗi chủ đề mặc định **25 câu hỏi**, phân bố cấp độ: 6 `basic` (Junior), 8 `intermediate` (Middle), 7 `advanced` (Senior), 4 `expert` (Senior+). Chủ đề có lộ trình nấc thang mở rộng được tăng hạn mức cho các nấc nền (Java: 47 câu = 17 / 17 / 9 / 4; Spring: 62 câu = 18 / 22 / 14 / 8; System Design: 80 câu = 23 / 26 / 20 / 11; Kafka: 54 câu = 27 / 11 / 11 / 5; Design Pattern, mỗi pattern một bài: 61 câu = 13 / 27 / 17 / 4; SOLID & Clean: 30 câu = 8 / 10 / 8 / 4; Redis: 56 câu = 26 / 12 / 10 / 8; Database: 50 câu = 25 / 11 / 9 / 5; AWS: 36 câu = 8 / 12 / 11 / 5; AI & Agents: 42 câu = 9 / 14 / 13 / 6); hạn mức từng chủ đề khai báo trong `TOPIC_LEVEL_QUOTA` của validator. Mỗi bài viết liên kết 2–4 câu hỏi qua `relatedQuestions`; mỗi câu hỏi trỏ về đúng một bài qua `article`.

Bài viết mới phải theo [`docs/ARTICLE_WRITING_RULES.md`](../docs/ARTICLE_WRITING_RULES.md) (cấu trúc, mục Tổng quan bắt buộc, checklist chất lượng).

## 5. Kiểm tra

`python3 content/tools/validate_content.py` – kiểm tra front matter, giá trị enum, id duy nhất, liên kết chéo hai chiều hợp lệ, độ dài, callout đóng mở đủ, mục Key takeaways, số lượng; với trắc nghiệm: đúng 4 phương án chuỗi không trùng, không có hai câu trùng nguyên văn, `answer` khớp `type`, bài viết liên kết tồn tại, phân bố level và vị trí đáp án.
