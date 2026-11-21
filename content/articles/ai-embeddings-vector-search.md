---
id: art-ai-embeddings-vector-search
slug: ai-embeddings-vector-search
title: "Embedding và vector search: tìm theo ý nghĩa với pgvector, HNSW và chunking"
summary: "Embedding biến văn bản thành vector để tìm theo ý nghĩa: cosine similarity, chọn model, chunking, tìm chính xác và gần đúng (HNSW, IVFFlat), lọc metadata; triển khai bằng pgvector trong Spring Boot và đo recall."
topic: ai
subtopic: "Tool use & RAG"
level: intermediate
readTimeMin: 38
tags: [embedding, vector-search, pgvector, hnsw, chunking, semantic-search]
updatedAt: 2026-11-17
relatedQuestions: [q-ai-12, q-ai-13]
relatedArticles: [ai-rag, ai-tool-use]
---

Khách gõ "hàng mãi chưa tới" nhưng tài liệu chính sách viết "giao trễ"; tìm kiếm từ khoá trả về rỗng dù câu trả lời nằm ngay đó. Embedding giải quyết điều này bằng cách biến văn bản thành tọa độ trong một không gian mà những câu cùng ý nghĩa nằm gần nhau, và vector search tìm "hàng xóm gần nhất" trong hàng triệu tọa độ chỉ trong vài mili giây. Đây là nền móng của RAG, tìm ticket trùng lặp và gợi ý; với kỹ sư backend, nó cũng là một loại index mới cần hiểu như hiểu B-tree.

## 1. Tổng quan: embedding và vector search là gì, tại sao cần

Mục này trả lời: tìm kiếm từ khoá hỏng ở đâu với dữ liệu của ShopNow, embedding là gì, vector database làm gì, và khi nào tìm kiếm truyền thống vẫn tốt hơn.

### 1.1 Vấn đề cần giải quyết

Tool `search_policy` ở bài 2.1 tìm bằng từ khoá. Khi mở rộng sang toàn bộ tài liệu nội bộ của **ShopNow** (khoảng 400 trang chính sách, quy trình, FAQ và 18.000 ticket đã giải quyết), đội CSKH thấy:

- "Hàng mãi chưa tới" không khớp mục "Giao trễ"; "tai nghe kêu rè rè" không khớp "lỗi âm thanh do nhà sản xuất"; "trả lại tiền" không khớp "hoàn tiền".
- Câu hỏi bằng tiếng Anh của khách nước ngoài không khớp tài liệu tiếng Việt.
- Thêm từ đồng nghĩa bằng tay vào bộ phân tích của công cụ tìm kiếm giúp một phần, nhưng danh sách từ đồng nghĩa không bao giờ đủ, và mỗi tuần lại có cách nói mới.
- Nhân viên muốn "tìm các ticket tương tự ticket này" để xem cách xử lý trước đây; tìm theo từ khoá cho ra các ticket chung chữ nhưng khác vấn đề.

Kết quả: trợ lý trả lời "chưa có thông tin" dù tài liệu có, hoặc RAG đưa nhầm đoạn cho model và model trả lời sai.

### 1.2 Embedding và vector search là gì

**Embedding** là một dãy số (vector, thường vài trăm tới vài nghìn số) do một **embedding model** tạo ra từ một đoạn văn bản, sao cho **văn bản có ý nghĩa giống nhau cho ra vector gần nhau**. "Hàng mãi chưa tới" và "đơn giao trễ" nằm gần nhau; "đổi mật khẩu" nằm xa cả hai.

**Vector search** là tìm các vector gần nhất với vector của câu hỏi. **Vector database** (hoặc một database có extension vector như PostgreSQL với pgvector) lưu vector và có **index** để tìm hàng xóm gần nhất nhanh trong hàng triệu vector.

Hình dung một tấm bản đồ khổng lồ, mỗi đoạn văn bản được ghim ở một vị trí. Người vẽ bản đồ (embedding model) đã học cách đặt những đoạn cùng chủ đề cạnh nhau: mọi đoạn nói về giao hàng chậm nằm một khu, đoạn về bảo hành nằm khu khác. Câu hỏi của khách cũng được ghim lên bản đồ, và bạn lấy những đoạn ở gần nó nhất. Phép so sánh đúng ở ý "gần nghĩa là giống nhau"; nó sai ở chỗ bản đồ thật có 2 chiều, còn không gian embedding có hàng nghìn chiều, và "gần" là theo cách model đã học, không phải lúc nào cũng khớp với cách bạn định nghĩa "liên quan".

Vị trí trong hệ thống:

```text
 Nạp (một lần / khi tài liệu đổi)       Truy vấn (mỗi câu hỏi)
 tài liệu ─► chia chunk ─► embedding     câu hỏi ─► embedding
                 model ─► vector              model ─► vector
                     │                              │
                     ▼                              ▼
              PostgreSQL + pgvector ◄──── tìm k vector gần nhất (index HNSW)
              (chunk, vector, metadata)             │
                                                    ▼
                                    k đoạn liên quan nhất ─► RAG, gợi ý, ...
```

### 1.3 Dùng để làm gì

- **Tìm kiếm ngữ nghĩa**: tìm tài liệu theo ý nghĩa thay vì theo chữ; bước "retrieval" của RAG (bài 2.3).
- **Tìm mục tương tự**: ticket tương tự đã giải quyết, sản phẩm tương tự, câu hỏi trùng lặp trong FAQ.
- **Phân cụm và phát hiện chủ đề**: gom 3.000 ticket hôm nay thành nhóm để thấy vấn đề nổi lên (một lô tai nghe lỗi).
- **Phân loại với ít dữ liệu**: gán nhãn ticket mới theo nhãn của các ticket gần nhất (kNN).
- **Đa ngôn ngữ**: model embedding đa ngôn ngữ đặt câu tiếng Anh và tiếng Việt cùng nghĩa gần nhau.

Hệ thống thật dùng embedding: tìm kiếm trong các công cụ tài liệu nội bộ, gợi ý sản phẩm "có thể bạn cũng thích", phát hiện câu hỏi trùng trên diễn đàn hỏi đáp.

### 1.4 Vì sao chọn vector search (và khi nào không)

| Cách | Tìm theo | Ưu | Nhược | Hợp khi |
|---|---|---|---|---|
| `LIKE '%...%'` | Chuỗi con | Đơn giản | Chậm trên bảng lớn, không hiểu từ đồng nghĩa | Dữ liệu nhỏ, khớp chính xác |
| Full-text (BM25, Elasticsearch) | Từ khoá có trọng số | Nhanh, giỏi với mã, tên riêng, con số, giải thích được | Không hiểu đồng nghĩa, cách nói khác, đa ngôn ngữ | Tìm mã đơn, tên sản phẩm, thuật ngữ chính xác |
| **Vector search** | Ý nghĩa | Hiểu đồng nghĩa, cách nói khác, đa ngôn ngữ | Kém với mã và con số chính xác; cần model embedding; khó giải thích kết quả | Câu hỏi ngôn ngữ tự nhiên, tìm tương tự |
| Hybrid (bài 2.3) | Cả hai | Lấy ưu điểm của cả hai | Phức tạp hơn | RAG production |

**Khi nào không nên dùng vector search:**

- Tìm theo **mã, số, tên chính xác** (mã đơn A1029, SKU, email): dùng index thường hoặc full-text.
- **Dữ liệu nhỏ** (vài trăm đoạn, dưới khoảng 200 nghìn token): có thể đưa cả kho vào prompt (kèm prompt caching) hoặc duyệt toàn bộ trong bộ nhớ; không cần vector database.
- Cần **giải thích** vì sao một kết quả được trả về (pháp lý, kiểm toán): điểm tương đồng của vector khó giải thích bằng lời.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [LLM nhập môn](ai-llm-fundamentals) (token, transformer), và nên biết index B-tree ở chủ đề Database.

- **Mục 2**: thuật ngữ.
- **Mục 3**: embedding model tạo vector thế nào; đo độ giống; chọn model; chunking; tìm chính xác và gần đúng; HNSW; IVFFlat; lọc metadata; luồng nạp và truy vấn.
- **Mục 4**: gọi API embedding từ Java, chunking tài liệu ShopNow, tìm trong bộ nhớ, pgvector trong Spring Boot, đo recall, đổi model và nạp lại, ước tính chi phí và dung lượng; lab 05.
- **Mục 5–8**: sự cố, so sánh, vận hành, phỏng vấn.

Đọc xong, bạn dựng được một kho tìm kiếm ngữ nghĩa bằng pgvector, chọn được tham số index và đo được nó tìm đúng tới đâu.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Embedding / vector** | Dãy số biểu diễn ý nghĩa một đoạn văn bản | `[0.012, -0.204, ...]` 1.024 số |
| **Dimension** | Số phần tử của vector; cố định theo model và cấu hình | 1.024 |
| **Embedding model** | Model chuyên tạo vector (khác LLM sinh chữ) | voyage-4, text-embedding-3 |
| **Cosine similarity** | Độ giống dựa trên góc giữa hai vector, từ −1 tới 1 | 0,82 rất gần; 0,2 xa |
| **Distance** | Khoảng cách; cosine distance = 1 − cosine similarity | Toán tử `<=>` của pgvector |
| **kNN chính xác** | Tính khoảng cách tới mọi vector, lấy k nhỏ nhất | Duyệt toàn bộ |
| **ANN** | Approximate nearest neighbor: tìm gần đúng, nhanh hơn nhiều | HNSW, IVFFlat |
| **Recall@k** | Tỉ lệ kết quả đúng nằm trong k kết quả trả về | Recall@5 = 0,92 |
| **HNSW** | Index đồ thị nhiều tầng cho ANN | `USING hnsw` |
| **IVFFlat** | Index chia vector thành cụm (danh sách) rồi tìm trong vài cụm gần | `USING ivfflat` |
| **Chunk** | Đoạn văn bản nhỏ được nhúng riêng | Một mục chính sách |
| **Metadata filter** | Điều kiện thường đi kèm tìm vector | `WHERE doc_type = 'policy'` |
| **Quantization** | Lưu vector bằng ít bit hơn để tiết kiệm bộ nhớ | `halfvec` 2 byte mỗi chiều |

**Mô hình tư duy:** coi embedding là **một loại "khoá index" được tính bằng model**. Giống B-tree cần cùng một cách so sánh khoá cho cả lúc ghi và lúc đọc, vector search cần **cùng một model, cùng cấu hình** cho tài liệu và câu hỏi. Đổi model là đổi cả "hệ toạ độ": mọi vector cũ trở nên vô nghĩa và phải nạp lại.

```text
  câu hỏi "hàng mãi chưa tới" ──► model M ──► q = [0.11, -0.40, ...]
                                                   │ so sánh cosine
  chunk "Giao trễ: đơn trễ từ 3 ngày..." ─► model M ─► d = [0.09, -0.37, ...]
                                                   │
                       cùng model M, cùng số chiều ┘ → khoảng cách có ý nghĩa
```

## 3. Cơ chế hoạt động

Mục này đi từ cách một vector được tạo ra, cách so sánh hai vector, tới cách database tìm nhanh trong hàng triệu vector và những đánh đổi đi kèm.

### 3.1 Embedding model tạo vector thế nào

Một embedding model thường cũng là transformer (bài 1.1, mục 3.3), nhưng thay vì sinh token tiếp theo, nó **gom** biểu diễn của mọi token trong đoạn văn thành một vector duy nhất:

1. Văn bản được tokenize, đi qua các tầng transformer; mỗi token có một vector ngữ cảnh.
2. Các vector token được gom (pooling: lấy trung bình, hoặc lấy vector của một token đặc biệt) thành một vector cho cả đoạn.
3. Vector thường được **chuẩn hoá** về độ dài 1.

Model học "gần nghĩa là gần nhau" bằng **huấn luyện tương phản** (contrastive learning): cho model rất nhiều cặp (câu hỏi, đoạn trả lời đúng), (câu, câu diễn đạt lại); mục tiêu là kéo vector của cặp liên quan lại gần và đẩy vector của cặp không liên quan ra xa.

Hai hệ quả thực tế:

- **Câu hỏi và tài liệu không đối xứng.** "Đổi trả tai nghe mấy ngày?" ngắn và là câu hỏi; đoạn chính sách dài và là câu trần thuật. Nhiều model cho phép khai báo **loại input** (`query` hay `document`) để nhúng mỗi loại theo cách tối ưu cho việc khớp với loại kia. Dùng sai loại làm giảm chất lượng tìm kiếm.
- **"Gần" là theo dữ liệu huấn luyện của model.** Model chung có thể coi "hoàn tiền" và "đổi trả" là rất gần nhau, trong khi với ShopNow đó là hai quy trình khác hẳn. Đây là lý do cần đo (mục 4.5), và lý do RAG production dùng thêm rerank (bài 2.3).

### 3.2 Đo độ giống giữa hai vector

Ba thước đo phổ biến:

| Thước đo | Công thức (ý tưởng) | Toán tử pgvector | Ghi chú |
|---|---|---|---|
| **Cosine similarity** | Cosin góc giữa hai vector | `<=>` (cosine **distance** = 1 − similarity) | Không phụ thuộc độ dài vector; phổ biến nhất cho văn bản |
| **Dot product** | Tổng tích từng cặp phần tử | `<#>` (trả về giá trị âm của dot product) | Bằng cosine nếu vector đã chuẩn hoá; tính nhanh nhất |
| **Khoảng cách L2** | Khoảng cách Euclid | `<->` | Dùng khi model khuyến nghị |

Ví dụ với vector 3 chiều để thấy trực giác (số liệu minh hoạ; vector thật có hàng nghìn chiều):

```text
 q  "hàng mãi chưa tới"      = (0.8, 0.6, 0.0)
 d1 "Giao trễ: đơn trễ..."   = (0.7, 0.7, 0.1)   cos(q,d1) ≈ 0.99  → rất gần
 d2 "Đổi mật khẩu..."        = (0.0, 0.1, 1.0)   cos(q,d2) ≈ 0.06  → xa
 cos(a,b) = (a·b) / (|a|·|b|);  ví dụ q·d1 = 0.56 + 0.42 + 0 = 0.98
```

Hệ quả thực tế: dùng **thước đo mà nhà cung cấp model khuyến nghị**, và dùng cùng thước đo khi tạo index (pgvector có lớp toán tử riêng cho từng thước đo: `vector_cosine_ops`, `vector_ip_ops`, `vector_l2_ops`). Index tạo cho L2 mà truy vấn bằng cosine thì database không dùng được index.

Điểm số cosine **không phải xác suất**. "0,78" không có nghĩa "78% liên quan", và ngưỡng tốt thay đổi theo model, ngôn ngữ, độ dài văn bản. Đừng đặt ngưỡng cứng "chỉ lấy kết quả > 0,8" mà không đo trên dữ liệu của bạn.

### 3.3 Chọn embedding model

Các tiêu chí khi chọn cho ShopNow:

1. **Hỗ trợ tiếng Việt** tốt (model đa ngôn ngữ). Kiểm tra bằng bộ câu hỏi thật, không chỉ bằng bảng xếp hạng chung.
2. **Số chiều**: nhiều chiều thường biểu diễn tốt hơn nhưng tốn bộ nhớ và chậm hơn. Một số model mới cho chọn số chiều (ví dụ 256, 512, 1.024, 2.048) từ cùng một model, nhờ kỹ thuật huấn luyện để phần đầu của vector đã mang nhiều thông tin nhất.
3. **Độ dài input tối đa**: phần vượt sẽ bị cắt hoặc lỗi.
4. **Giá và nơi chạy**: API (Voyage AI, OpenAI, Google, Cohere...) hoặc model mở tự chạy. Giá embedding thường chỉ vài xu cho một triệu token, rẻ hơn LLM sinh chữ hàng chục lần; chi phí chính thường là lưu trữ và nạp lại.
5. **Ổn định phiên bản**: model bị nâng cấp hay ngừng cung cấp nghĩa là phải nạp lại toàn bộ.

Claude API không có endpoint embedding; Anthropic khuyến nghị dùng Voyage AI. Lab dùng `voyage-4` (tháng 11/2026 mặc định 1.024 chiều; kiểm tra tài liệu của Voyage cho cấu hình hiện hành). Khái niệm trong bài áp dụng cho mọi nhà cung cấp.

### 3.4 Chunking: chia tài liệu thành đoạn

Không nhúng nguyên tài liệu 30 trang thành một vector, vì ba lý do:

1. **Ý nghĩa bị pha loãng**: một vector cho 30 trang là "trung bình" của mọi chủ đề trong đó; câu hỏi cụ thể về phí kiểm định sẽ không khớp rõ với vector trung bình này.
2. **Giới hạn input** của embedding model.
3. **Trích dẫn và context của LLM**: RAG cần đưa cho model đúng đoạn liên quan (vài trăm token), không phải cả tài liệu.

Các cách chia:

| Cách | Làm gì | Ưu | Nhược |
|---|---|---|---|
| Kích thước cố định + chồng lấn | Cắt mỗi N token, phần sau lặp lại M token cuối của phần trước | Đơn giản, đều | Cắt ngang câu, ngang ý |
| **Theo cấu trúc** | Cắt theo heading, đoạn văn, mục | Mỗi chunk là một ý trọn vẹn | Mục có thể quá dài hoặc quá ngắn |
| Theo ngữ nghĩa | Cắt ở chỗ chủ đề thay đổi (dùng embedding từng câu) | Ranh giới tự nhiên | Phức tạp, chậm |

Kích thước hay dùng nằm trong khoảng **200 tới 800 token** mỗi chunk, chồng lấn 10–20% khi cắt cố định. Chunk nhỏ quá thì mất ngữ cảnh ("7 ngày" của cái gì?); lớn quá thì loãng và tốn context.

Một kỹ thuật rẻ mà hiệu quả: **gắn đầu đề ngữ cảnh** vào mỗi chunk trước khi nhúng, ví dụ "Chính sách đổi trả > Phí kiểm định hàng điện tử". Chunk "khách chịu phí 50.000đ" tự nó không nói là phí gì; có đầu đề thì cả embedding lẫn LLM đọc đều hiểu. Bài 2.3 mở rộng ý này thành contextual retrieval.

Hệ quả thực tế: chất lượng chunking ảnh hưởng tới kết quả tìm kiếm nhiều hơn việc chọn giữa hai model embedding tốt. Tài liệu có cấu trúc (Markdown, HTML có heading) nên chia theo cấu trúc.

### 3.5 Tìm chính xác và tìm gần đúng

**Tìm chính xác** (exact kNN): tính khoảng cách từ câu hỏi tới **mọi** vector, sắp xếp, lấy k nhỏ nhất. Luôn đúng, nhưng chi phí tỉ lệ với số vector × số chiều:

```text
 1 triệu chunk × 1.024 chiều × 4 byte = khoảng 4 GB dữ liệu vector
 Mỗi câu hỏi: khoảng 1 tỉ phép nhân-cộng → hàng trăm ms trên một lõi CPU
 (số liệu minh hoạ, phụ thuộc phần cứng)
```

Với vài nghìn tới vài chục nghìn chunk, tìm chính xác trong bộ nhớ hoặc bằng sequential scan của PostgreSQL thường đủ nhanh. Từ hàng trăm nghìn vector trở lên, cần **ANN**: chấp nhận đôi khi bỏ sót một kết quả gần nhất để đổi lấy tốc độ nhanh hơn hàng chục tới hàng trăm lần. Chất lượng của ANN đo bằng **recall**: trong k kết quả thật sự gần nhất, index tìm được bao nhiêu.

### 3.6 HNSW: đồ thị nhiều tầng

**HNSW** (Hierarchical Navigable Small World) là index ANN phổ biến nhất hiện nay, có trong pgvector, Elasticsearch, hầu hết vector database:

1. Mỗi vector là một **nút** trong đồ thị; mỗi nút nối tới tối đa khoảng `m` hàng xóm gần nó.
2. Đồ thị có **nhiều tầng**: tầng dưới cùng chứa mọi nút; mỗi tầng phía trên chỉ chứa một phần nhỏ ngẫu nhiên các nút, nên càng lên cao càng thưa, các cạnh "nhảy xa" hơn. Giống bản đồ có lớp đường cao tốc, quốc lộ, đường phố.
3. **Tìm kiếm**: bắt đầu ở tầng cao nhất, đi tham lam sang hàng xóm gần câu hỏi hơn cho tới khi không gần hơn được; xuống tầng dưới và lặp lại; ở tầng dưới cùng, giữ một danh sách ứng viên kích thước `ef_search` và mở rộng dần, cuối cùng trả về k tốt nhất.
4. **Chèn**: vector mới được gán ngẫu nhiên một tầng cao nhất, rồi tìm hàng xóm gần nhất ở từng tầng (với danh sách ứng viên kích thước `ef_construction`) và nối cạnh.

```flow
title: Tìm kiếm trên HNSW: từ đường cao tốc xuống đường phố
actors: Truy vấn, Tầng 2, Tầng 1, Tầng 0
Truy vấn -> Tầng 2: vào ở điểm vào cố định | Tầng cao rất thưa: vài nút, cạnh nhảy xa.
Tầng 2 -> Tầng 2: đi tham lam tới nút gần câu hỏi nhất | Vài bước là tới đúng "khu vực".
Tầng 2 -> Tầng 1: xuống tầng, bắt đầu từ nút vừa tìm được
Tầng 1 -> Tầng 1: đi tham lam tiếp, cạnh ngắn hơn
Tầng 1 -> Tầng 0: xuống tầng dưới cùng (chứa mọi vector)
Tầng 0 -> Tầng 0: mở rộng tập ứng viên kích thước ef_search | ef_search lớn: chính xác hơn, chậm hơn.
Tầng 0 --> Truy vấn: k ứng viên gần nhất | Gần đúng: đôi khi sót một kết quả thật sự gần nhất.
```

Tham số trong pgvector (mặc định theo tài liệu pgvector):

| Tham số | Mặc định | Ảnh hưởng |
|---|---|---|
| `m` | 16 | Số cạnh mỗi nút. Lớn hơn: recall tốt hơn, index to hơn, chèn chậm hơn |
| `ef_construction` | 64 | Độ kỹ khi xây. Lớn hơn: chất lượng đồ thị tốt hơn, xây chậm hơn |
| `hnsw.ef_search` | 40 | Độ kỹ khi tìm (đặt theo session/transaction). Lớn hơn: recall tốt hơn, chậm hơn |

Hệ quả thực tế: HNSW cho tốc độ và recall tốt, hỗ trợ chèn liên tục không cần xây lại, nhưng **tốn bộ nhớ** (đồ thị nên nằm trong RAM để nhanh) và **xây chậm** trên dữ liệu lớn. Tham số `ef_search` là núm vặn chính lúc chạy: tăng khi recall chưa đủ, giảm khi độ trễ quá cao.

### 3.7 IVFFlat: chia cụm rồi tìm trong vài cụm

**IVFFlat** chia không gian vector thành `lists` cụm bằng thuật toán k-means:

1. Khi tạo index, pgvector chạy k-means trên dữ liệu **đã có** để tìm `lists` tâm cụm; mỗi vector thuộc cụm có tâm gần nhất.
2. Khi tìm, so câu hỏi với các tâm, chọn `probes` cụm gần nhất, rồi so chính xác với mọi vector trong các cụm đó.

Tài liệu pgvector gợi ý điểm xuất phát: `lists` = số dòng / 1000 với tới 1 triệu dòng, căn bậc hai số dòng khi lớn hơn; `ivfflat.probes` bắt đầu từ căn bậc hai của `lists` (mặc định `probes` là 1, recall thấp).

Hệ quả thực tế: IVFFlat xây nhanh hơn và tốn ít bộ nhớ hơn HNSW, nhưng recall/tốc độ thường kém hơn, và vì tâm cụm học từ dữ liệu lúc tạo index, **tạo index trên bảng rỗng rồi mới nạp dữ liệu** cho chất lượng rất tệ; dữ liệu thay đổi nhiều thì nên xây lại. Với ShopNow (dữ liệu tăng dần, cần chèn liên tục), HNSW là lựa chọn mặc định.

### 3.8 Lọc metadata khi tìm gần đúng

Truy vấn thực tế hầu như luôn có điều kiện: chỉ tài liệu còn hiệu lực, chỉ ngôn ngữ tiếng Việt, chỉ ticket của 90 ngày gần đây, chỉ dữ liệu của tenant hiện tại. Vấn đề với ANN:

1. Index HNSW trả về khoảng `ef_search` ứng viên gần nhất (mặc định 40).
2. Điều kiện `WHERE` được áp **sau** đó.
3. Nếu chỉ 5% dữ liệu thoả điều kiện, trung bình chỉ khoảng 2 trong 40 ứng viên còn lại: bạn hỏi 10 kết quả mà nhận về 2.

Cách xử lý:

- **Iterative index scan** (pgvector 0.8 trở lên): khi lọc làm thiếu kết quả, index tự quét tiếp cho tới khi đủ (bật bằng `hnsw.iterative_scan = relaxed_order` hoặc `strict_order`).
- **Tăng `ef_search`** cho truy vấn có điều kiện chặt.
- **Index riêng hoặc partition** theo giá trị lọc phổ biến (mỗi tenant lớn một partition).
- Khi điều kiện rất chặt (vài trăm dòng), để PostgreSQL dùng index B-tree trên cột điều kiện rồi so chính xác; kiểm tra bằng `EXPLAIN`.

Hệ quả thực tế: mọi truy vấn vector có `WHERE` cần được test với dữ liệu thật về số kết quả trả về, không chỉ về tốc độ.

### 3.9 Luồng nạp và luồng truy vấn

Hai luồng có nhịp khác nhau và nên tách riêng: nạp chạy nền khi tài liệu thay đổi; truy vấn chạy trong request của người dùng.

```flow
title: Nạp tài liệu và truy vấn: hai luồng, một model
actors: IngestJob, Embedding API, PostgreSQL, SearchService
IngestJob -> IngestJob: đọc tài liệu đổi, chia chunk theo mục, gắn đầu đề ngữ cảnh | Chạy nền khi tài liệu được sửa.
IngestJob -> Embedding API: embed(lô 128 chunk, input_type=document) | Gọi theo lô để giảm số request.
Embedding API --> IngestJob: 128 vector 1.024 chiều
IngestJob -> PostgreSQL: UPSERT chunk, vector, model, phiên bản tài liệu | Ghi kèm tên model để biết vector thuộc "hệ toạ độ" nào.
SearchService -> Embedding API: embed("hàng mãi chưa tới", input_type=query) | Cùng model, khác loại input.
Embedding API --> SearchService: vector câu hỏi
SearchService -> PostgreSQL: ORDER BY embedding <=> q LIMIT 5 (index HNSW) | Kèm điều kiện metadata nếu có.
PostgreSQL --> SearchService: 5 chunk gần nhất + khoảng cách
```

## 4. Sử dụng trong thực tế

Mục này dựng kho tìm kiếm ngữ nghĩa cho chính sách ShopNow: gọi API embedding, chia chunk, tìm trong bộ nhớ, rồi chuyển sang pgvector trong Spring Boot, đo recall và chuẩn bị cho việc đổi model. Code lab ở gói `lab05`.

### 4.1 Gọi API embedding

`VoyageEmbedder` gọi API bằng `java.net.http.HttpClient` (không cần SDK riêng). Điểm cần để ý: gửi **theo lô**, khai báo `input_type`, và ghép kết quả theo trường `index` thay vì giả định thứ tự:

```java
public List<float[]> embed(List<String> texts, InputType type) {
    String body = json.writeValueAsString(Map.of(
            "input", texts,
            "model", model,                 // "voyage-4": phải giống nhau lúc nạp và lúc truy vấn
            "input_type", type.name()));    // "document" khi nạp, "query" khi hỏi
    HttpRequest request = HttpRequest.newBuilder(ENDPOINT)
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Bearer " + apiKey)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
    HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
        throw new IllegalStateException("Voyage trả " + response.statusCode() + ": " + response.body());
    }
    // ... đọc data[i].embedding, đặt vào vị trí data[i].index
}
```

Lab `SimilarityDemo` nhúng năm câu và in cosine từng cặp. Kết quả có dạng (số liệu minh hoạ):

```text
Số chiều của vector: 1024
0.812  Đơn hàng của tôi giao trễ ba ngày rồi  <->  Hàng mãi chưa tới, shop giao chậm quá
0.776  Đơn hàng của tôi giao trễ ba ngày rồi  <->  My order is three days late
0.402  Đơn hàng của tôi giao trễ ba ngày rồi  <->  Tôi không cần giao hàng nhanh, chỉ cần đúng màu
0.188  Đơn hàng của tôi giao trễ ba ngày rồi  <->  Làm sao để đổi mật khẩu tài khoản?
```

Ba điều rút ra: câu cùng ý khác chữ có cosine cao; câu tiếng Anh cùng nghĩa cũng gần (model đa ngôn ngữ); câu **chung chữ** "giao hàng" nhưng khác ý xếp sau. Đây chính là điều tìm kiếm từ khoá không làm được.

Trong production, bọc lời gọi bằng retry có backoff cho 429/5xx, gửi theo lô (vài chục tới vài trăm đoạn mỗi request tuỳ giới hạn của nhà cung cấp), và cache embedding của câu hỏi lặp lại.

### 4.2 Chia chunk tài liệu ShopNow

Tài liệu chính sách là Markdown có heading, nên chia theo **mục**: mỗi `##` là một chunk. `Policies.sections()` đọc tài liệu và tách; `PolicyRag` gắn đầu đề ngữ cảnh trước khi nhúng:

```java
List<Chunk> chunks = Policies.sections().stream()
        .map(s -> new Chunk(
                s.id(),                                              // "doi-tra#phí-kiểm-định-hàng-điện-tử"
                s.docTitle() + " > " + s.heading() + "\n" + s.text())) // đầu đề ngữ cảnh + nội dung
        .toList();
List<float[]> vectors = embedder.embed(chunks.stream().map(Chunk::text).toList(), InputType.document);
```

Bốn tài liệu cho 13 chunk, mỗi chunk vài chục tới hơn trăm token: nhỏ, nhưng mỗi chunk là một ý trọn vẹn và có mã ổn định để trích dẫn. Mã chunk sinh từ tên tài liệu và heading nên không đổi khi nạp lại, điều kiện để upsert thay vì xoá và tạo lại.

Với tài liệu không có cấu trúc (email, ticket dài), chia theo đoạn văn và gộp các đoạn ngắn cho tới khoảng 400 token, chồng lấn một câu giữa hai chunk liền kề.

### 4.3 Tìm trong bộ nhớ

Với vài nghìn chunk, duyệt toàn bộ trong bộ nhớ là đủ và đơn giản nhất. `Retrieval.vectorSearch` tính cosine tới mọi vector và lấy k cao nhất:

```java
public static List<Hit> vectorSearch(float[] query, List<Chunk> chunks, List<float[]> vectors, int k) {
    List<Hit> hits = new ArrayList<>();
    for (int i = 0; i < chunks.size(); i++) {
        hits.add(new Hit(chunks.get(i), cosine(query, vectors.get(i))));
    }
    hits.sort(Comparator.comparingDouble(Hit::score).reversed());
    return hits.subList(0, Math.min(k, hits.size()));
}
```

Với 10.000 chunk × 1.024 chiều, mỗi truy vấn khoảng 10 triệu phép nhân-cộng, vài mili giây trên một lõi CPU (số liệu minh hoạ). Khi nào chuyển sang database: khi dữ liệu không còn vừa bộ nhớ của mỗi instance, khi cần cập nhật liên tục mà không nạp lại cả kho, hoặc khi cần kết hợp với điều kiện SQL và phân quyền.

### 4.4 pgvector trong Spring Boot

ShopNow đã chạy PostgreSQL, nên **pgvector** là lựa chọn ít thành phần mới nhất. Schema và index:

```sql
CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE kb_chunk (
    id           text PRIMARY KEY,              -- "doi-tra#phí-kiểm-định-hàng-điện-tử"
    doc_id       text        NOT NULL,
    doc_type     text        NOT NULL,          -- policy | faq | resolved_ticket
    content      text        NOT NULL,
    embedding    vector(1024) NOT NULL,         -- số chiều cố định theo model
    embed_model  text        NOT NULL,          -- "voyage-4": biết vector thuộc hệ toạ độ nào
    updated_at   timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX kb_chunk_embedding_hnsw ON kb_chunk
    USING hnsw (embedding vector_cosine_ops)    -- lớp toán tử khớp với thước đo cosine
    WITH (m = 16, ef_construction = 64);
CREATE INDEX kb_chunk_doc_type ON kb_chunk (doc_type);
```

Ghi và tìm từ Java bằng `JdbcTemplate`. Cách đơn giản nhất để truyền vector là chuỗi dạng `[0.1,0.2,...]` và ép kiểu `::vector` trong SQL:

```java
@Repository
public class ChunkRepository {
    private final JdbcTemplate jdbc;

    public ChunkRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void upsert(String id, String docId, String docType, String content, float[] v, String model) {
        jdbc.update("""
                INSERT INTO kb_chunk (id, doc_id, doc_type, content, embedding, embed_model, updated_at)
                VALUES (?, ?, ?, ?, ?::vector, ?, now())
                ON CONFLICT (id) DO UPDATE SET content = EXCLUDED.content, embedding = EXCLUDED.embedding,
                    embed_model = EXCLUDED.embed_model, updated_at = now()""",
                id, docId, docType, content, toLiteral(v), model);
    }

    public List<Map<String, Object>> search(float[] q, String docType, int k) {
        return jdbc.queryForList("""
                SELECT id, content, 1 - (embedding <=> ?::vector) AS similarity
                FROM kb_chunk
                WHERE doc_type = ?
                ORDER BY embedding <=> ?::vector         -- ORDER BY khoảng cách để dùng index HNSW
                LIMIT ?""", toLiteral(q), docType, toLiteral(q), k);
    }

    static String toLiteral(float[] v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.length; i++) sb.append(i == 0 ? "" : ",").append(v[i]);
        return sb.append(']').toString();
    }
}
```

Các điểm quyết định:

- **`ORDER BY embedding <=> ?` rồi `LIMIT`**: đây là dạng truy vấn mà planner nhận ra để dùng index HNSW. Viết `WHERE 1 - (embedding <=> q) > 0.8` không dùng được index.
- **Cột `embed_model`**: khi đổi model (mục 4.6), truy vấn lọc theo model đang dùng.
- **Index B-tree cho `doc_type`** hỗ trợ khi điều kiện lọc chọn ra rất ít dòng.

Khi truy vấn có điều kiện lọc, đặt tham số cho transaction:

```sql
BEGIN;
SET LOCAL hnsw.ef_search = 100;                -- mặc định 40
SET LOCAL hnsw.iterative_scan = relaxed_order;  -- pgvector 0.8+: quét tiếp khi lọc làm thiếu kết quả
SELECT id, content FROM kb_chunk
WHERE doc_type = 'policy'
ORDER BY embedding <=> $1 LIMIT 5;
COMMIT;
```

Kiểm chứng bằng `EXPLAIN ANALYZE`: phải thấy `Index Scan using kb_chunk_embedding_hnsw`. Nếu thấy `Seq Scan` trên bảng lớn, kiểm tra lớp toán tử của index có khớp toán tử trong truy vấn không. Với Spring AI, starter `PgVectorStore` làm sẵn phần schema và truy vấn này; hiểu SQL bên dưới giúp bạn tinh chỉnh khi nó chậm.

### 4.5 Đo chất lượng tìm kiếm: recall@k

Đừng chọn model, kích thước chunk hay tham số index theo cảm giác. Lập một bộ **câu hỏi → chunk đúng** (lấy từ câu hỏi thật của khách, nhân viên gán chunk trả lời), rồi đo:

- **Recall@k**: tỉ lệ câu hỏi mà chunk đúng nằm trong k kết quả đầu.
- **MRR** (mean reciprocal rank): trung bình của 1 / thứ hạng của chunk đúng; thưởng cho việc chunk đúng đứng đầu.

```java
record Probe(String question, String expectedChunkId) {}

static void evaluate(List<Probe> probes, Function<String, List<Hit>> search, int k) {
    int found = 0;
    double mrr = 0;
    for (Probe p : probes) {
        List<Hit> hits = search.apply(p.question());
        for (int rank = 0; rank < Math.min(k, hits.size()); rank++) {
            if (hits.get(rank).chunk().id().equals(p.expectedChunkId())) {
                found++;
                mrr += 1.0 / (rank + 1);
                break;
            }
        }
    }
    System.out.printf("recall@%d = %.2f | MRR = %.2f%n", k, (double) found / probes.size(), mrr / probes.size());
}
```

Chạy hàm này cho ba phương án (BM25, vector, hybrid) trên cùng bộ câu hỏi là cách duy nhất để biết thay đổi có giúp ích không. Ví dụ kết quả của ShopNow trên 60 câu hỏi (số liệu minh hoạ): BM25 recall@5 = 0,70; vector = 0,85; hybrid = 0,92. Câu hỏi chứa mã sản phẩm thì BM25 thắng; câu hỏi diễn đạt kiểu khách hàng thì vector thắng: đó là lý do bài 2.3 dùng hybrid.

Với index ANN, đo thêm recall **so với tìm chính xác** trên cùng dữ liệu: chạy truy vấn với `SET enable_indexscan = off` (buộc tìm chính xác) và so sánh. Recall dưới 0,95 thì tăng `ef_search`.

### 4.6 Đổi model embedding: nạp lại không gián đoạn

Model mới tốt hơn, hoặc model cũ sắp ngừng cung cấp. Vector của hai model không so sánh được với nhau, nên đây là một cuộc migration dữ liệu, làm theo kiểu expand và contract:

1. **Expand**: thêm cột `embedding_v2 vector(N_mới)` (hoặc bảng mới), tạo index cho cột mới.
2. **Backfill**: job nền nhúng lại toàn bộ chunk bằng model mới, theo lô, có thể dừng và chạy tiếp; tài liệu mới được ghi vào cả hai cột.
3. **Đo**: chạy bộ recall (mục 4.5) trên cột mới; so với cột cũ.
4. **Chuyển đọc**: bật cờ cấu hình để truy vấn dùng model mới và cột mới (câu hỏi cũng phải nhúng bằng model mới).
5. **Contract**: sau một thời gian ổn định, xoá cột và index cũ.

Hệ quả thực tế: lưu tên model cùng vector ngay từ đầu; giữ tài liệu gốc để có thể nhúng lại; ước tính thời gian và chi phí nạp lại trước khi đổi.

### 4.7 Ước tính chi phí và dung lượng

Cho kho của ShopNow (số liệu minh hoạ):

| Hạng mục | Tính | Kết quả |
|---|---|---|
| Số chunk | 400 trang tài liệu + 18.000 ticket đã giải quyết | khoảng 20.000 chunk |
| Token cần nhúng | 20.000 × 400 token | 8 triệu token: vài chục xu tới dưới 1 đô với giá embedding hiện nay |
| Dung lượng vector | 20.000 × 1.024 chiều × 4 byte | khoảng 80 MB, cộng index HNSW |
| Nếu 2 triệu chunk | 2.000.000 × 4 KB | khoảng 8 GB vector, index HNSW thêm đáng kể; cân nhắc `halfvec` (2 byte mỗi chiều) hoặc giảm số chiều |

Với kho cỡ ShopNow, embedding gần như miễn phí và pgvector trên database hiện có là quá đủ. Bài toán quy mô (hàng trăm triệu vector) mới cần cân nhắc vector database chuyên dụng (mục 6).

### 4.8 Thực hành

**Lab 05, phần embedding** (gói `com.shopnow.ai.lab05`; cần `VOYAGE_API_KEY`):

1. Chạy `SimilarityDemo`. Thêm 5 câu của riêng bạn: hai câu cùng ý khác chữ, hai câu chung chữ khác ý, một câu tiếng Anh. Ghi bảng cosine và nhận xét.
2. Viết bộ 15 câu hỏi → chunk đúng cho 13 chunk chính sách (dùng cách khách thật hỏi, có câu không dùng từ nào trong tài liệu). Chạy hàm `evaluate` cho `vectorSearch` và `bm25` với k = 1 và k = 3.
3. Bỏ đầu đề ngữ cảnh (chỉ nhúng `s.text()`), đo lại. Đầu đề giúp bao nhiêu?
4. Đổi `input_type` của câu hỏi thành `document`, đo lại.
5. (Tuỳ chọn, cần PostgreSQL có pgvector, ví dụ image Docker `pgvector/pgvector`) Tạo bảng ở mục 4.4, nạp 13 chunk, chạy truy vấn với `EXPLAIN ANALYZE`; thêm 50.000 dòng vector ngẫu nhiên để thấy index được dùng.

**Hoàn thành khi:** bạn có bảng recall@1, recall@3 cho BM25 và vector trên bộ câu hỏi của chính bạn, giải thích được vì sao mỗi phương án thắng ở những câu nào, và (nếu làm bước 5) thấy truy vấn dùng index HNSW.

## 5. Bẫy thường gặp và sự cố

Các sự cố dưới đây khiến tìm kiếm ngữ nghĩa "chạy được nhưng trả kết quả vô nghĩa", loại lỗi khó phát hiện nhất.

### 5.1 Câu hỏi và tài liệu nhúng bằng model khác nhau

**Triệu chứng:** sau một lần deploy, kết quả tìm kiếm gần như ngẫu nhiên; không có lỗi nào trong log.

**Nguyên nhân:** cấu hình model của service truy vấn được nâng cấp, nhưng dữ liệu vẫn là vector của model cũ; hoặc số chiều trùng nhau nên database không báo lỗi.

**Cách phát hiện:** test tự động sau deploy chạy vài câu hỏi mẫu với kết quả kỳ vọng; so sánh `embed_model` trong bảng với cấu hình hiện tại.

**Cách sửa:** lưu `embed_model` cùng vector, truy vấn lọc theo model; đổi model theo quy trình ở mục 4.6; cấu hình model đặt ở một nơi duy nhất cho cả nạp và truy vấn.

### 5.2 Chunk quá lớn hoặc quá nhỏ

**Triệu chứng:** câu hỏi cụ thể ("phí kiểm định bao nhiêu") trả về chunk dài cả chương; hoặc trả về chunk "50.000đ" không rõ của cái gì.

**Nguyên nhân:** chia cố định 2.000 token (loãng) hoặc 50 token không chồng lấn và không đầu đề (mất ngữ cảnh).

**Cách phát hiện:** đọc 20 kết quả đầu của bộ câu hỏi; recall thấp ở câu hỏi chi tiết.

**Cách sửa:** chia theo cấu trúc, 200–800 token, đầu đề ngữ cảnh; đo recall cho vài kích thước rồi chọn.

### 5.3 Lọc metadata làm thiếu kết quả

**Triệu chứng:** tìm trong tài liệu của một tenant nhỏ hoặc một loại tài liệu hiếm, hỏi 10 kết quả nhưng nhận 1–2, dù có nhiều chunk liên quan.

**Nguyên nhân:** index HNSW trả `ef_search` ứng viên trước, điều kiện `WHERE` lọc sau (mục 3.8).

**Cách phát hiện:** log số kết quả thực nhận so với `LIMIT`; test với tenant nhỏ.

**Cách sửa:** bật iterative index scan (pgvector 0.8+), tăng `ef_search` cho truy vấn có lọc, partition theo tenant lớn.

### 5.4 Xây index HNSW làm chậm cả database

**Triệu chứng:** sau khi chạy `CREATE INDEX ... USING hnsw` trên bảng 5 triệu dòng, CPU database 100% hàng giờ, các truy vấn khác chậm, có lúc hết bộ nhớ.

**Nguyên nhân:** xây HNSW tốn CPU và bộ nhớ; đồ thị không vừa `maintenance_work_mem` thì xây chậm hơn nhiều; xây trên database đang phục vụ production.

**Cách phát hiện:** theo dõi tiến trình xây index (`pg_stat_progress_create_index`), CPU, bộ nhớ.

**Cách sửa:** xây vào giờ thấp điểm với `CREATE INDEX CONCURRENTLY`; tăng `maintenance_work_mem` cho session xây; cân nhắc nạp dữ liệu trước rồi mới xây index thay vì xây khi bảng đang được ghi liên tục; với quy mô rất lớn, tách vector sang replica hoặc hệ thống riêng.

### 5.5 Dùng vector để tìm mã chính xác

**Triệu chứng:** nhân viên tìm "A1029" và nhận về ticket của đơn A1092, A1209.

**Nguyên nhân:** embedding biểu diễn "ý nghĩa"; các mã gần giống nhau về chữ nằm gần nhau, và mã không có ý nghĩa ngữ nghĩa để phân biệt.

**Cách phát hiện:** bộ câu hỏi đánh giá có nhóm câu chứa mã, tên riêng, con số.

**Cách sửa:** mã và định danh đi qua index thường (B-tree, full-text); dùng hybrid search (bài 2.3) cho câu hỏi lẫn cả hai.

:::pitfall Điểm cosine không phải xác suất
Đặt ngưỡng "chỉ lấy kết quả có similarity > 0,8" sao chép từ một bài blog thường cho kết quả tệ: ngưỡng tốt phụ thuộc model, ngôn ngữ, độ dài văn bản. Nếu cần ngưỡng (ví dụ để quyết định "không tìm thấy"), chọn nó bằng bộ câu hỏi có cả câu có đáp án và câu không có đáp án.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp chọn nơi lưu vector và loại index.

**Nơi lưu vector:**

| Lựa chọn | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Trong bộ nhớ ứng dụng | Đơn giản, nhanh | Không bền, mỗi instance một bản, giới hạn bởi RAM | Vài nghìn tới vài chục nghìn chunk, ít thay đổi |
| **pgvector** | Dùng database sẵn có, transaction, JOIN, phân quyền, backup chung | Tốn tài nguyên của database chính; quy mô rất lớn cần tinh chỉnh | Đến vài triệu vector, đã dùng PostgreSQL |
| Elasticsearch / OpenSearch kNN | Kết hợp tốt với full-text, hybrid sẵn có | Thêm hệ thống cần vận hành nếu chưa có | Đã có Elasticsearch cho tìm kiếm |
| Vector DB chuyên dụng (Qdrant, Milvus, Pinecone, Weaviate...) | Tối ưu cho vector quy mô lớn, nhiều tính năng lọc, quantization | Thêm hệ thống, đồng bộ dữ liệu với database chính | Hàng chục triệu vector trở lên, vector là trọng tâm |

**HNSW hay IVFFlat (trong pgvector):**

| | HNSW | IVFFlat |
|---|---|---|
| Recall/tốc độ | Tốt hơn | Kém hơn |
| Xây index | Chậm, tốn bộ nhớ | Nhanh hơn, ít bộ nhớ |
| Dữ liệu thay đổi liên tục | Tốt | Kém (tâm cụm cũ dần), nên xây lại |
| Tạo trên bảng rỗng | Được | Không nên |

| Quyết định | Khi nào |
|---|---|
| **Dùng** vector search | Câu hỏi ngôn ngữ tự nhiên, tìm tương tự, đa ngôn ngữ |
| **Cân nhắc** | Dữ liệu nhỏ (đưa thẳng vào prompt hoặc duyệt trong bộ nhớ); cần giải thích kết quả |
| **Không dùng một mình** | Tìm mã, số, tên chính xác: dùng index thường hoặc hybrid |

## 7. Vận hành production

Mục này tóm tắt những gì cần theo dõi khi kho vector chạy thật.

| Metric | Vì sao | Ngưỡng gợi ý |
|---|---|---|
| Recall@k trên bộ câu hỏi (chạy hằng đêm) | Chất lượng tìm kiếm không âm thầm giảm | Giảm > 3 điểm so với baseline |
| Recall của ANN so với tìm chính xác | Tham số index đủ chưa | < 0,95 thì tăng `ef_search` |
| Độ trễ truy vấn p95 | Trải nghiệm, ảnh hưởng tới RAG | > 100 ms cho truy vấn vector |
| Kích thước index, bộ nhớ dùng | Index phải nằm trong RAM để nhanh | Index vượt `shared_buffers` / RAM khả dụng |
| Độ trễ nạp (từ lúc sửa tài liệu tới lúc tìm được) | Trợ lý trả lời theo chính sách cũ | > 15 phút |
| Lỗi và độ trễ API embedding | Phụ thuộc bên ngoài | Tỉ lệ lỗi > 1% |

Checklist:

- Một cấu hình model duy nhất cho nạp và truy vấn; cột `embed_model`; tài liệu gốc được giữ để nạp lại.
- Index đúng lớp toán tử; truy vấn dạng `ORDER BY distance LIMIT k`; `EXPLAIN` đã kiểm tra.
- Truy vấn có lọc đã test số kết quả; iterative scan hoặc `ef_search` phù hợp.
- Job nạp idempotent (upsert theo mã chunk ổn định), có thể chạy lại.

## 8. Góc phỏng vấn

Câu hỏi về embedding kiểm tra bạn hiểu cơ chế đủ để chọn index, tham số và phát hiện lỗi im lặng.

:::interview "Embedding là gì? Làm sao tìm văn bản gần nghĩa nhất trong hàng triệu văn bản?"
**Trả lời tốt:** embedding là vector do một model sinh ra sao cho văn bản cùng ý nghĩa có vector gần nhau; model học bằng huấn luyện tương phản trên các cặp liên quan. Đo độ gần bằng cosine (hoặc dot product khi vector đã chuẩn hoá). Câu hỏi và tài liệu phải nhúng bằng cùng model, khai báo đúng loại input. Tìm chính xác là so với mọi vector, chi phí tỉ lệ số vector × số chiều; với hàng triệu vector dùng ANN, phổ biến nhất là HNSW: đồ thị nhiều tầng, tìm tham lam từ tầng thưa xuống tầng đầy đủ, tham số `m`, `ef_construction` khi xây và `ef_search` khi tìm để đánh đổi recall và tốc độ. Trong PostgreSQL dùng pgvector với index HNSW, truy vấn `ORDER BY embedding <=> q LIMIT k`. Đo chất lượng bằng recall@k trên bộ câu hỏi thật. Lưu ý lọc metadata với ANN có thể làm thiếu kết quả.

**Bị trừ điểm:** không nhắc phải dùng cùng model; coi điểm cosine là xác suất; không biết ANN là gần đúng và cách đo recall.
:::

:::interview "Bạn chia tài liệu thành chunk thế nào? Chọn kích thước ra sao?"
**Trả lời tốt:** ưu tiên chia theo cấu trúc (heading, mục, đoạn) để mỗi chunk là một ý trọn vẹn; tài liệu không cấu trúc thì chia cố định khoảng 200–800 token, chồng lấn 10–20%. Gắn đầu đề ngữ cảnh (tên tài liệu, tên mục) vào chunk trước khi nhúng để chunk tự đứng được. Chunk quá lớn thì ý nghĩa loãng và tốn context; quá nhỏ thì mất ngữ cảnh. Chọn bằng cách đo recall@k của vài phương án trên bộ câu hỏi thật. Mã chunk ổn định để upsert khi nạp lại.

**Bị trừ điểm:** "chia 512 token vì ai cũng làm thế" mà không đo; nhúng cả tài liệu dài thành một vector.
:::

## Key takeaways

- Embedding đặt văn bản cùng ý nghĩa ở gần nhau; tài liệu và câu hỏi phải dùng cùng model, đúng loại input, lưu tên model cùng vector.
- Chunk theo cấu trúc, 200–800 token, gắn đầu đề ngữ cảnh; chất lượng chunking quan trọng ngang chọn model.
- Tìm chính xác đủ cho vài chục nghìn chunk; lớn hơn dùng ANN như HNSW, chỉnh ef_search để đổi recall lấy tốc độ.
- pgvector: index đúng lớp toán tử, truy vấn ORDER BY khoảng cách LIMIT k; lọc metadata có thể làm thiếu kết quả.
- Vector kém với mã và con số chính xác; đo recall@k trên câu hỏi thật trước mọi quyết định.
