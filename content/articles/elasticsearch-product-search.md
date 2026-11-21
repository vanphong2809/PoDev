---
id: art-elasticsearch-product-search
slug: elasticsearch-product-search
title: "Xây tìm kiếm sản phẩm với Elasticsearch: gõ sai, facet, xếp hạng, hybrid search"
summary: "Xây trọn tìm kiếm sản phẩm cho sàn thương mại điện tử: hiểu truy vấn, gõ sai và gợi ý, đồng nghĩa, facet, xếp hạng kết hợp tín hiệu kinh doanh, đa dạng kết quả, vector kNN HNSW và hybrid RRF."
topic: elasticsearch
subtopic: "Nâng cao"
level: advanced
readTimeMin: 31
tags: [elasticsearch, product-search, spell-correction, ranking, vector-search, knn, hybrid-search]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-30, q-elasticsearch-31]
relatedArticles: [elasticsearch-analyzers, elasticsearch-bm25, elasticsearch-aggregations, elasticsearch-data-modeling, elasticsearch-sync-database]
---

Các bài trước đi qua từng mảnh: analyzer, BM25, Query DSL, aggregation, mô hình hoá dữ liệu. Bài này ghép chúng thành một hệ thống chạy thật: ô tìm kiếm của ShopNow, từ lúc người dùng gõ phím đầu tiên tới lúc nhấp vào sản phẩm. Một tìm kiếm sản phẩm tốt không đến từ một truy vấn thông minh, mà từ một **đường ống** nhiều tầng, mỗi tầng giải quyết một kiểu thất bại: không hiểu người dùng muốn gì, gõ sai, không có kết quả, kết quả đúng nhưng xếp sai, kết quả toàn một thương hiệu, hay người dùng mô tả nhu cầu bằng câu chữ không có trong tên sản phẩm ("tai nghe để chạy bộ"). Cuối bài là tìm kiếm ngữ nghĩa bằng vector và cách kết hợp nó với tìm theo từ khoá.

## 1. Tổng quan: tìm kiếm sản phẩm là gì và tại sao khó

Mục này trả lời: tìm kiếm sản phẩm khác tìm kiếm văn bản ở đâu, và những tầng nào cần có.

### 1.1 Vấn đề cần giải quyết

Số liệu từ log tìm kiếm của **ShopNow** trước khi xây lại:

- 9% truy vấn không có kết quả ("samsong", "tai nghe chay bo", "sac du phong 20000").
- 35% truy vấn gõ không dấu; 6% có lỗi chính tả.
- Ở truy vấn chung ("tai nghe"), top 10 toàn phụ kiện và sản phẩm hết hàng; tỉ lệ nhấp ở top 3 chỉ 18%.
- Tìm "iphone" ra 10 ốp lưng trước điện thoại.
- Người dùng ngày càng gõ mô tả nhu cầu ("quà tặng mẹ dưới 500k", "laptop cho sinh viên lập trình"), từ khoá không khớp tên sản phẩm.

### 1.2 Tìm kiếm sản phẩm là gì

Một đường ống gồm các tầng:

1. **Gợi ý khi gõ** (autocomplete): dẫn người dùng tới truy vấn tốt trước khi họ nhấn tìm.
2. **Hiểu truy vấn** (query understanding): chuẩn hoá, sửa chính tả, đồng nghĩa, nhận diện ý định (danh mục, thương hiệu, khoảng giá có trong câu).
3. **Truy xuất** (retrieval): lấy tập ứng viên khớp: theo từ khoá (BM25), theo ngữ nghĩa (vector), hoặc cả hai.
4. **Xếp hạng** (ranking): kết hợp độ liên quan với tín hiệu kinh doanh: bán chạy, đánh giá, còn hàng, chất lượng người bán.
5. **Trình bày**: facet, đa dạng kết quả, sản phẩm được ghim, "có phải bạn muốn tìm".
6. **Đo và học**: log truy vấn và nhấp chuột, bộ đánh giá, thử nghiệm A/B.

Hình dung một nhân viên bán hàng giỏi. Khách nói "cái tai nghe chạy bộ ấy, loại không rớt": nhân viên hiểu khách cần tai nghe thể thao không dây (hiểu truy vấn), lấy ra mọi mẫu phù hợp ở kho (truy xuất), đưa mẫu bán chạy và còn hàng lên trước (xếp hạng), bày vài thương hiệu khác nhau để khách so (đa dạng), và nhớ lần sau khách quay lại thì mẫu nào được chọn nhiều (học).

### 1.3 Dùng để làm gì

- Ô tìm kiếm và trang kết quả của sàn thương mại điện tử.
- Tìm trong danh mục nội bộ (trang quản trị, công cụ chăm sóc khách hàng).
- Gợi ý sản phẩm tương tự (cùng kỹ thuật vector).
- Làm nền cho trợ lý mua sắm dùng mô hình ngôn ngữ (truy xuất sản phẩm làm ngữ cảnh).

### 1.4 Khi nào không cần đầy đủ các tầng

Danh mục vài nghìn sản phẩm, truy vấn ít: analyzer tốt, `multi_match`, facet là đủ. Tìm kiếm ngữ nghĩa và học xếp hạng đáng đầu tư khi có lưu lượng đủ lớn để đo và học, và khi phần truy vấn mô tả nhu cầu chiếm tỉ lệ đáng kể.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Analyzer](elasticsearch-analyzers), [BM25 và relevance](elasticsearch-bm25), [Aggregation](elasticsearch-aggregations).

- **Mục 2**: thuật ngữ.
- **Mục 3**: kiến trúc đường ống; hiểu truy vấn; gõ sai và gợi ý; xếp hạng nhiều tín hiệu; đa dạng và ghim; tìm kiếm vector và HNSW; hybrid search và RRF; đo chất lượng.
- **Mục 4**: search template cho trang kết quả, xử lý không có kết quả, nhận diện danh mục, đa dạng bằng `collapse`, mapping và truy vấn vector, hybrid bằng retriever RRF, dịch vụ Java điều phối, vòng lặp đo và cải thiện.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Query understanding** | Biến chuỗi người dùng thành ý định có cấu trúc | "tai nghe sony dưới 2tr" → danh mục, thương hiệu, giá |
| **Spell correction** | Sửa lỗi gõ | "samsong" → "samsung" |
| **Zero-result rate** | Tỉ lệ truy vấn không có kết quả | 9% → 1,5% |
| **Embedding** | Vector số biểu diễn nghĩa của văn bản | 384 chiều |
| **`dense_vector`** | Kiểu trường lưu vector | `dims: 384` |
| **kNN** | Tìm k vector gần nhất | Top 50 sản phẩm gần nghĩa |
| **HNSW** | Đồ thị nhiều tầng cho kNN xấp xỉ | `m`, `ef_construction`, `num_candidates` |
| **Hybrid search** | Kết hợp tìm từ khoá và tìm vector | BM25 + kNN |
| **RRF** | Gộp nhiều danh sách theo thứ hạng | `1/(60 + hạng)` |
| **Collapse** | Gộp kết quả theo một trường, mỗi nhóm một đại diện | Mỗi `product_group` một sản phẩm |
| **CTR** | Tỉ lệ nhấp | Nhấp ở top 3 |
| **NDCG** | Chỉ số chất lượng xếp hạng có trọng số theo vị trí | NDCG@10 |

**Mô hình tư duy:** tìm kiếm sản phẩm là **truy xuất rộng, xếp hạng tinh**. Tầng truy xuất phải đủ rộng để không bỏ sót sản phẩm đúng (chịu gõ sai, không dấu, đồng nghĩa, ngữ nghĩa); tầng xếp hạng phải đủ tinh để đưa sản phẩm đúng lên đầu (liên quan, có hàng, bán chạy, đa dạng). Lỗi ở tầng đầu là "không tìm thấy"; lỗi ở tầng sau là "tìm thấy nhưng không ai thấy". Mỗi thay đổi phải biết nó đang sửa tầng nào, và được đo.

## 3. Cơ chế hoạt động

Mục này đi theo một truy vấn qua từng tầng của đường ống, rồi đi sâu vào tìm kiếm vector và cách gộp với tìm từ khoá.

### 3.1 Kiến trúc đường ống

```flow
title: Một truy vấn đi qua các tầng: hiểu truy vấn, truy xuất, lọc, facet, xếp hạng
actors: App, search-api, Elasticsearch, Log tìm kiếm
App -> search-api: q = "tai nghe chay bo sony duoi 2tr"
search-api -> search-api: hiểu truy vấn: chuẩn hoá, tách "dưới 2tr" thành price ≤ 2.000.000, "sony" thành brand | Phần còn lại "tai nghe chạy bộ" dùng để tìm.
search-api -> search-api: từ điển ý định: "chạy bộ" gợi ý thuộc tính sport; "tai nghe" gợi ý danh mục audio/headphones (boost, không lọc cứng)
search-api -> Elasticsearch: hybrid: BM25 trên name, name.folded + kNN trên embedding; filter brand, price, status
Elasticsearch -> Elasticsearch: truy xuất, gộp bằng RRF, áp tín hiệu xếp hạng (bán chạy, còn hàng), facet trên tập kết quả
Elasticsearch --> search-api: 24 sản phẩm + facet + gợi ý chính tả (nếu ít kết quả)
search-api -> search-api: đa dạng: tối đa 3 sản phẩm cùng nhóm mẫu trong top 12; chèn sản phẩm được ghim nếu có chiến dịch
search-api --> App: kết quả, facet, "đã áp dụng: Sony, dưới 2 triệu" (người dùng gỡ được)
App -> Log tìm kiếm: truy vấn, kết quả hiển thị, vị trí nhấp, thêm giỏ | Dữ liệu cho đo lường và học.
note search-api: mỗi tầng có thể tắt bằng cờ để thử nghiệm A/B và để cô lập khi có sự cố
```

Quyết định kiến trúc: logic đường ống nằm trong **search-api** (dịch vụ riêng), không rải trong từng client; Elasticsearch làm truy xuất, lọc, chấm điểm, facet. Truy vấn được lưu dưới dạng **search template** (mục 4.1) để đổi cách xếp hạng không cần deploy client.

### 3.2 Hiểu truy vấn

Các bước, từ rẻ tới đắt:

1. **Chuẩn hoá**: chữ thường, khoảng trắng, ký tự đặc biệt, đơn vị ("2tr", "2 triệu", "2000k" → 2.000.000; "20000mah" → "20000 mAh").
2. **Trích xuất thực thể bằng từ điển**: thương hiệu (danh sách thương hiệu có trong index, kể cả dạng không dấu và viết sai phổ biến), khoảng giá ("dưới", "từ... đến"), màu, kích cỡ. Thực thể nhận diện được trở thành **filter có thể gỡ** (hiện thành chip trên giao diện) hoặc **boost** (khi không chắc).
3. **Nhận diện danh mục**: truy vấn "tai nghe" nên ưu tiên danh mục tai nghe, không phải phụ kiện tai nghe. Cách đơn giản: chạy truy vấn, lấy aggregation danh mục của top 100 kết quả có trọng số theo nhấp chuột lịch sử; cách nâng cao: mô hình phân loại truy vấn. Kết quả dùng để **boost** danh mục, không lọc cứng (lọc sai là mất kết quả).
4. **Loại cụm thương mại** không mô tả sản phẩm ("chính hãng", "giá rẻ", "freeship", "hot"), hoặc chuyển thành ý định sắp xếp ("giá rẻ" → ưu tiên giá thấp).

### 3.3 Gõ sai, không có kết quả và gợi ý

Ba lớp chịu lỗi gõ, cái sau chỉ chạy khi cái trước không đủ:

1. **Trong truy vấn chính**: mệnh đề `fuzziness: AUTO` trên `name.folded` với boost thấp hơn mệnh đề chính xác (bài [Query DSL](elasticsearch-query-dsl)).
2. **Gợi ý chính tả** bằng suggester chạy cùng request:
   - `term` suggester: sửa từng từ dựa trên từ điển term của trường (khoảng cách sửa, tần suất term).
   - `phrase` suggester: sửa cả cụm, dùng mô hình n-gram dựng từ trường shingle để chọn tổ hợp từ hợp lý ("samsong galaxi" → "samsung galaxy" chứ không phải "samsung galaxi").
3. **Khi không có kết quả**: chạy lại với truy vấn đã sửa (nếu suggester đủ tự tin), hoặc nới điều kiện (`minimum_should_match` thấp hơn, bỏ filter suy luận), và hiển thị rõ "Kết quả cho: samsung galaxy. Tìm chính xác: samsong galaxi".

Nguồn gợi ý tốt nhất thường không phải tên sản phẩm mà là **log truy vấn thành công**: truy vấn được nhiều người gõ và dẫn tới nhấp chuột. ShopNow có index `search-suggestions` dựng hằng đêm từ log, dùng cho cả autocomplete (bài [Analyzer](elasticsearch-analyzers)) lẫn "có phải bạn muốn tìm".

### 3.4 Xếp hạng nhiều tín hiệu

Điểm cuối cùng của một sản phẩm kết hợp:

| Tín hiệu | Cách đưa vào | Lý do |
|---|---|---|
| Độ liên quan văn bản | BM25 trên nhiều trường (`name^3`, `name.folded`, `name.pairs`, `brand`, `category_name`) | Khớp đúng cái người dùng gõ |
| Độ liên quan ngữ nghĩa | kNN trên embedding, gộp RRF | Khớp nhu cầu không trùng từ |
| Danh mục suy luận | `should` boost theo danh mục | "tai nghe" ra tai nghe, không ra phụ kiện |
| Độ phổ biến | `rank_feature` `popularity` (bán 30 ngày, đã chuẩn hoá) | Sản phẩm người khác chọn |
| Đánh giá | `rank_feature` `rating_score` (Bayes: kết hợp điểm và số lượt) | Tránh 5 sao từ 1 đánh giá |
| Còn hàng | `function_score` hệ số 0,2 khi hết hàng | Không giấu, nhưng đẩy xuống |
| Chất lượng người bán | boost theo `seller.tier` | Ưu tiên cửa hàng chính hãng, giao nhanh |

Nguyên tắc: tín hiệu kinh doanh **điều chỉnh có trần**; độ liên quan là điều kiện cần. Một cách kiểm tra đơn giản: với truy vấn rất cụ thể ("sony wh-1000xm5 đen"), sản phẩm khớp chính xác phải đứng đầu bất kể độ phổ biến.

### 3.5 Đa dạng và sản phẩm được ghim

- **Collapse**: tham số `collapse` gộp kết quả theo một trường `keyword` (ví dụ `product_group`: các phiên bản màu của cùng mẫu là những document khác nhau), mỗi nhóm trả một đại diện tốt nhất, kèm `inner_hits` để lấy vài thành viên. Tránh trang đầu toàn biến thể màu của một mẫu.
- **Giới hạn mỗi thương hiệu** trong top N: làm ở search-api sau khi lấy top 100 (xếp lại nhẹ), vì Elasticsearch không có ràng buộc đa dạng tổng quát.
- **Ghim**: truy vấn `pinned` đặt các id chỉ định lên đầu theo thứ tự, phần còn lại theo truy vấn hữu cơ; dùng cho chiến dịch có hợp đồng, có nhãn "Tài trợ" trên giao diện.

### 3.6 Tìm kiếm vector và HNSW

Truy vấn "tai nghe để chạy bộ" không chứa từ "thể thao", "chống mồ hôi", "móc tai" có trong tên sản phẩm phù hợp. Tìm kiếm ngữ nghĩa:

1. **Embedding**: một mô hình (chạy ngoài, hoặc qua inference endpoint của Elasticsearch) biến văn bản thành vector, ví dụ 384 chiều, sao cho văn bản gần nghĩa có vector gần nhau. Mỗi sản phẩm có vector dựng từ tên, danh mục, mô tả ngắn, thuộc tính; truy vấn được biến thành vector lúc tìm bằng **cùng** mô hình.
2. **Lưu**: trường `dense_vector` với `index: true` được đánh chỉ mục bằng **HNSW** (Hierarchical Navigable Small World): đồ thị nhiều tầng, tầng trên thưa (nhảy xa), tầng dưới dày (tìm chính xác), mỗi nút nối tới khoảng `m` (mặc định 16) láng giềng gần.
3. **Tìm kNN xấp xỉ**: bắt đầu từ tầng trên cùng, đi tham lam về phía vector truy vấn, xuống dần từng tầng; ở tầng dưới cùng, giữ một hàng đợi `num_candidates` ứng viên tốt nhất; trả về `k` gần nhất. `num_candidates` lớn hơn: chính xác hơn, chậm hơn.
4. **Theo segment và shard**: mỗi segment có đồ thị riêng; tìm trên mọi segment rồi gộp; mỗi shard trả top k, coordinating node gộp.
5. **Lọc**: `filter` trong truy vấn `knn` được áp **trong khi** duyệt đồ thị (chỉ chấp nhận nút thoả filter), nên vẫn trả đủ k kết quả thoả điều kiện, khác với lọc sau (có thể còn ít hơn k).
6. **Lượng tử hoá**: từ các bản 8.x gần đây, kiểu chỉ mục mặc định cho vector số thực là `int8_hnsw` (mỗi chiều 1 byte thay vì 4), giảm bộ nhớ khoảng 4 lần với ảnh hưởng nhỏ tới độ chính xác; có các kiểu nén mạnh hơn (ví dụ BBQ) ở bản mới hơn.

Chi phí: đồ thị HNSW và vector cần nằm trong page cache để tìm nhanh (2 triệu × 384 chiều × 1 byte ≈ 770 MB với int8, cộng đồ thị); ghi chậm hơn (chèn vào đồ thị); merge segment phải dựng lại đồ thị (tốn CPU).

### 3.7 Hybrid search và RRF

BM25 giỏi khớp chính xác (mã sản phẩm, thương hiệu, model "wh-1000xm5"); vector giỏi khớp nghĩa. Kết hợp cả hai:

1. Chạy song song: truy vấn BM25 (với filter) và kNN (với cùng filter).
2. Mỗi bên cho một danh sách xếp hạng. Điểm hai bên **không cùng thang** (BM25 có thể là 12,4, cosine là 0,83), nên cộng điểm trực tiếp không có nghĩa nếu không chuẩn hoá.
3. **RRF** (reciprocal rank fusion) gộp theo **thứ hạng**: điểm của document = Σ qua các danh sách của `1 / (k + hạng trong danh sách)`, với hằng số `k` mặc định 60. Document đứng cao ở cả hai danh sách được ưu tiên; document chỉ có ở một danh sách vẫn có mặt.
4. Elasticsearch có `retriever` `rrf` (các bản 8.x gần đây) gộp các retriever con (`standard` cho truy vấn thường, `knn`) trong một request; `rank_window_size` quyết định lấy bao nhiêu ứng viên từ mỗi bên trước khi gộp.

```flow
title: Hybrid search: BM25 và kNN chạy song song, gộp bằng RRF
actors: search-api, Retriever BM25, Retriever kNN, RRF
search-api -> search-api: embedding("tai nghe chạy bộ") bằng cùng mô hình đã dùng cho sản phẩm
search-api -> Retriever BM25: multi_match "tai nghe chạy bộ", filter còn hàng, lấy top 100
search-api -> Retriever kNN: knn embedding, k 100, num_candidates 300, cùng filter | Filter áp trong khi duyệt đồ thị HNSW.
Retriever BM25 --> RRF: hạng 1: "Tai nghe chạy bộ JBL Endurance", hạng 2: "Bao đựng tai nghe"...
Retriever kNN --> RRF: hạng 1: "Tai nghe thể thao móc tai chống mồ hôi", hạng 2: "Tai nghe chạy bộ JBL Endurance"...
RRF -> RRF: JBL Endurance: 1/(60+1) + 1/(60+2) ≈ 0,0325 | Đứng cao ở cả hai danh sách: lên đầu.
RRF -> RRF: tai nghe thể thao móc tai: 0 + 1/(60+1) ≈ 0,0164; bao đựng tai nghe: 1/(60+2) + 0 ≈ 0,0161
RRF --> search-api: thứ tự gộp: JBL Endurance, tai nghe thể thao móc tai, bao đựng tai nghe...
note search-api: sản phẩm không có từ "chạy bộ" trong tên vẫn lên nhờ kNN; khớp mã model chính xác vẫn mạnh nhờ BM25
```

Hạn chế của RRF: bỏ qua độ lớn của điểm (document đứng thứ 1 với khoảng cách rất xa so với thứ 2 vẫn chỉ hơn một chút); không trực tiếp đưa tín hiệu kinh doanh vào. Thực tế: tín hiệu kinh doanh được áp ở truy vấn BM25 (rank_feature), hoặc ở bước xếp lại sau gộp; thử cả kết hợp tuyến tính có chuẩn hoá điểm, chọn bằng đo lường.

### 3.8 Đo chất lượng

- **Offline**: bộ truy vấn có nhãn (đội nội dung chấm 0–3), `_rank_eval` với NDCG@10; chạy trước mọi thay đổi.
- **Online**: tỉ lệ không kết quả, CTR ở top 3/top 10, tỉ lệ thêm giỏ và chuyển đổi từ tìm kiếm, tỉ lệ tìm lại ngay (người dùng sửa truy vấn: dấu hiệu kết quả tệ), độ trễ.
- **A/B test**: chia người dùng theo phiên; so sánh chỉ số online; chạy đủ lâu và đủ lưu lượng để kết luận.
- **Từ nhấp chuột tới nhãn**: nhấp và mua cho tín hiệu liên quan tiềm ẩn (có thiên lệch vị trí: thứ ở trên được nhấp nhiều hơn); dùng để mở rộng bộ đánh giá và, ở mức cao hơn, huấn luyện mô hình học xếp hạng.

## 4. Sử dụng trong thực tế

### 4.1 Search template cho trang kết quả

Logic truy vấn được lưu trong Elasticsearch, search-api chỉ truyền tham số:

```http
PUT /_scripts/product-search-v7
{
  "script": {
    "lang": "mustache",
    "source": """
{
  "size": {{size}}{{^size}}24{{/size}},
  "query": { "bool": {
    "must": [ { "multi_match": { "query": "{{q}}", "type": "most_fields",
                "fields": ["name^3", "name.folded", "name.pairs^2", "brand_name^2", "category_name"],
                "minimum_should_match": "2<75%" } } ],
    "should": [
      { "multi_match": { "query": "{{q}}", "fields": ["name.folded"], "fuzziness": "AUTO",
                         "prefix_length": 1, "boost": 0.3 } },
      {{#category}} { "term": { "category_path": { "value": "{{category}}", "boost": 2 } } }, {{/category}}
      { "rank_feature": { "field": "popularity", "saturation": { "pivot": 200 }, "boost": 1.5 } },
      { "rank_feature": { "field": "rating_score", "log": { "scaling_factor": 4 } } }
    ],
    "filter": [
      { "term": { "status": "ACTIVE" } }
      {{#brands}}, { "terms": { "brand": {{#toJson}}brands{{/toJson}} } }{{/brands}}
      {{#max_price}}, { "range": { "min_price": { "lte": {{max_price}} } } }{{/max_price}}
    ] } },
  "suggest": { "fix": { "text": "{{q}}", "phrase": { "field": "name.trigram", "size": 1,
               "direct_generator": [ { "field": "name.trigram", "suggest_mode": "always" } ] } } }
}
"""
  }
}
```

Gọi:

```http
GET /products/_search/template
{ "id": "product-search-v7",
  "params": { "q": "tai nghe chay bo", "brands": ["sony"], "max_price": 2000000, "category": "audio/headphones" } }
```

Điểm quyết định:

- Phiên bản trong tên template (`-v7`): A/B test giữa `v7` và `v8` chỉ là đổi tham số `id` theo nhóm người dùng.
- `toJson` để đưa mảng an toàn vào JSON; mọi giá trị người dùng đi qua tham số, không ghép chuỗi trong search-api.
- Phần hết hàng không nằm ở đây vì ShopNow áp nó bằng `function_score` bọc ngoài trong bản `v8` đang thử; mỗi thay đổi một biến số.
- `phrase` suggester trên trường `name.trigram` (shingle 1–3) trả gợi ý cùng request; search-api chỉ hiển thị khi số kết quả thấp.

### 4.2 Khi không có kết quả

```java
SearchResult search(SearchRequestDto req) {
    SearchResult first = templates.run("product-search-v7", req.params());
    if (first.total() > 0) return first;

    String fixed = first.topSuggestion();                     // từ phrase suggester
    if (fixed != null && !fixed.equals(req.q())) {
        SearchResult corrected = templates.run("product-search-v7", req.params().withQ(fixed));
        if (corrected.total() > 0) return corrected.withNotice("Kết quả cho: " + fixed, req.q());
    }
    // nới điều kiện: bỏ filter suy luận (không bỏ filter người dùng tự chọn), giảm minimum_should_match
    SearchResult relaxed = templates.run("product-search-relaxed-v7", req.params().withoutInferredFilters());
    return relaxed.withNotice("Không có kết quả khớp hoàn toàn, hiển thị kết quả gần đúng", null);
}
```

Điểm quyết định: thứ tự sửa chính tả trước, nới điều kiện sau; chỉ bỏ **filter suy luận** (thương hiệu, giá do hệ thống tách từ câu), không bỏ filter người dùng tự chọn; luôn nói rõ cho người dùng điều đã thay đổi. Kết quả ở ShopNow: tỉ lệ không kết quả từ 9% xuống 1,5%; mỗi truy vấn "không kết quả" còn lại được ghi lại cho đội nội dung xem hằng tuần (thiếu sản phẩm thật, hay thiếu đồng nghĩa).

### 4.3 Nhận diện danh mục từ hành vi

Job hằng đêm tính, cho mỗi truy vấn phổ biến, phân bố danh mục của các sản phẩm được nhấp trong 30 ngày:

```text
"tai nghe"    → audio/headphones 0,82; audio/accessories 0,09; ...
"ốp iphone"   → phone/cases 0,95
"iphone"      → phone/smartphones 0,71; phone/cases 0,18
```

Lưu vào bảng tra (Redis hoặc index nhỏ). Lúc tìm, nếu danh mục đầu có tỉ lệ trên 0,6, search-api truyền `category` để template boost. Truy vấn mới chưa có dữ liệu: dùng aggregation `terms` theo `category_path` trên top 100 kết quả BM25 làm ước lượng. Kết quả: "iphone" ra điện thoại trước ốp lưng; CTR top 3 của nhóm truy vấn chung tăng từ 18% lên 31%.

### 4.4 Đa dạng kết quả bằng `collapse`

Mỗi màu của một mẫu áo là một document (có tồn kho và ảnh riêng), cùng `product_group`:

```json
{
  "query": { "...": "..." },
  "collapse": { "field": "product_group",
                "inner_hits": { "name": "colors", "size": 4, "_source": ["sku", "color", "image_url"] } },
  "size": 24
}
```

Trang đầu có 24 mẫu khác nhau thay vì 6 mẫu × 4 màu; mỗi mẫu kèm tối đa 4 màu để hiển thị chấm màu. Lưu ý: `collapse` không đi cùng `search_after` theo mọi cách sắp xếp, và aggregation vẫn đếm trên document (không theo nhóm), nên facet "màu" vẫn đúng còn số "kết quả" phải lấy bằng `cardinality` của `product_group` nếu muốn đếm theo mẫu.

### 4.5 Mapping và truy vấn vector

```http
PUT /products-v8/_mapping
{
  "properties": {
    "embedding": {
      "type": "dense_vector", "dims": 384, "index": true, "similarity": "cosine",
      "index_options": { "type": "int8_hnsw", "m": 16, "ef_construction": 100 }
    }
  }
}

GET /products/_search
{
  "knn": {
    "field": "embedding",
    "query_vector": [0.012, -0.044, "...384 số..."],
    "k": 50, "num_candidates": 200,
    "filter": { "bool": { "filter": [ { "term": { "status": "ACTIVE" } },
                                      { "range": { "min_price": { "lte": 2000000 } } } ] } }
  },
  "_source": ["sku", "name"]
}
```

Điểm quyết định:

- `dims` khớp đầu ra của mô hình; `cosine` khi mô hình huấn luyện với độ tương tự cosine (nếu vector đã chuẩn hoá độ dài, `dot_product` nhanh hơn và cho kết quả tương đương).
- `int8_hnsw`: giảm bộ nhớ 4 lần; đo độ chính xác (recall) so với `hnsw` không lượng tử trên bộ truy vấn mẫu trước khi chốt.
- `num_candidates: 200` cho `k: 50`: tỉ lệ 3–5 lần là điểm xuất phát; tăng nếu recall thấp, giảm nếu độ trễ cao.
- Vector sản phẩm tính trong luồng đồng bộ (bài [Đồng bộ database](elasticsearch-sync-database)), không tính lúc truy vấn; đổi mô hình embedding nghĩa là tính lại mọi vector và dựng index mới (vector của hai mô hình khác nhau không so sánh được).

### 4.6 Hybrid search bằng retriever RRF

```http
GET /products/_search
{
  "retriever": {
    "rrf": {
      "retrievers": [
        { "standard": { "query": { "bool": {
            "must":   [ { "multi_match": { "query": "tai nghe chạy bộ",
                          "fields": ["name^3", "name.folded", "brand_name^2"] } } ],
            "should": [ { "rank_feature": { "field": "popularity", "saturation": { "pivot": 200 } } } ],
            "filter": [ { "term": { "status": "ACTIVE" } } ] } } } },
        { "knn": { "field": "embedding", "query_vector": [ "...384 số..." ],
                   "k": 100, "num_candidates": 300,
                   "filter": { "term": { "status": "ACTIVE" } } } }
      ],
      "rank_window_size": 100,
      "rank_constant": 60
    }
  },
  "size": 24
}
```

Điểm quyết định:

- Cùng filter ở cả hai retriever: không để vector đưa sản phẩm ẩn hoặc ngoài khoảng giá vào.
- `rank_window_size: 100`: mỗi bên đóng góp tối đa 100 ứng viên; nhỏ hơn thì nhanh hơn nhưng dễ bỏ sót.
- Tín hiệu độ phổ biến đặt trong nhánh BM25: ảnh hưởng thứ hạng của nhánh đó, do đó ảnh hưởng RRF.
- Cú pháp retriever và các tuỳ chọn RRF thay đổi qua các bản 8.x; kiểm tra tài liệu đúng phiên bản. Trên phiên bản chưa có retriever, cách thay thế là gửi `query` và `knn` cùng request (điểm được cộng, cần chuẩn hoá bằng boost) hoặc gộp RRF ở search-api.

Kết quả thử nghiệm A/B 3 tuần ở ShopNow (50% người dùng): tỉ lệ không kết quả giảm thêm 0,6 điểm phần trăm (truy vấn mô tả nhu cầu), chuyển đổi từ tìm kiếm tăng 4%; độ trễ p95 tăng từ 45 ms lên 70 ms (tính embedding truy vấn + kNN). Hybrid chỉ được bật cho truy vấn từ 3 từ trở lên; truy vấn ngắn (thường là tên thương hiệu, model) giữ BM25 vì không cải thiện.

### 4.7 search-api điều phối các tầng

```java
@Service
class ProductSearchService {
    private final QueryUnderstanding qu;
    private final EmbeddingClient embeddings;
    private final SearchTemplates templates;
    private final ExperimentAssignment experiments;

    SearchPage search(String rawQuery, UserFilters userFilters, String sessionId) {
        ParsedQuery pq = qu.parse(rawQuery);                    // chuẩn hoá, thực thể, danh mục, cụm thương mại
        Variant v = experiments.variantFor(sessionId, "search-ranking");
        Map<String, Object> params = pq.toParams(userFilters);

        if (v.hybridEnabled() && pq.wordCount() >= 3) {
            float[] vector = embeddings.embed(pq.textForSearch());   // timeout 80 ms; lỗi thì bỏ qua nhánh vector
            if (vector != null) params.put("query_vector", vector);
        }
        SearchPage page = templates.run(v.templateId(), params, sessionId);   // preference = sessionId
        page = Diversifier.limitPerBrand(page, 3, 12);           // tối đa 3 sản phẩm một thương hiệu trong top 12
        searchLog.record(sessionId, rawQuery, pq, v, page);      // cho đo lường
        return page.withAppliedFilters(pq.inferredFilters());     // hiện chip "Sony", "dưới 2 triệu" có thể gỡ
    }
}
```

Điểm quyết định:

- Gọi mô hình embedding có **timeout ngắn và đường lùi**: dịch vụ embedding chậm hoặc lỗi thì tìm kiếm vẫn chạy bằng BM25.
- `preference = sessionId`: kết quả ổn định khi người dùng chuyển trang.
- Biến thể thử nghiệm quyết định template và việc bật hybrid; log ghi lại biến thể để phân tích.
- Filter suy luận hiển thị thành chip: người dùng thấy và gỡ được khi hệ thống đoán sai ("Sony" trong "ốp lưng cho sony xperia" là thương hiệu điện thoại, không phải thương hiệu ốp).

### 4.8 Vòng lặp đo và cải thiện

Quy trình hằng tuần của đội tìm kiếm ShopNow:

1. **Bảng điều khiển**: tỉ lệ không kết quả, CTR top 3, chuyển đổi, p95 theo nhóm truy vấn (ngắn, dài, có thương hiệu, không dấu).
2. **Danh sách việc**: 50 truy vấn không kết quả nhiều nhất; 50 truy vấn phổ biến có CTR thấp nhất; phản hồi từ chăm sóc khách hàng.
3. **Sửa theo tầng**: thiếu đồng nghĩa (Synonyms API), thiếu thương hiệu trong từ điển thực thể, analyzer, dữ liệu sản phẩm sai (tên, danh mục), xếp hạng.
4. **Kiểm tra offline**: `_rank_eval` trên bộ 400 truy vấn có nhãn (bổ sung các truy vấn mới phát hiện); không đưa thay đổi nào làm NDCG@10 trung bình giảm hoặc làm truy vấn trong nhóm "quan trọng" giảm mạnh.
5. **A/B** cho thay đổi xếp hạng lớn; đồng nghĩa và sửa dữ liệu đưa thẳng lên.

Kết quả sau hai quý: không kết quả 9% → 1,5%; CTR top 3 18% → 34%; chuyển đổi từ tìm kiếm tăng 11%.

## 5. Bẫy thường gặp và sự cố

### 5.1 Lọc cứng theo ý định suy luận sai

- **Triệu chứng:** "ốp lưng cho sony xperia" không ra kết quả nào.
- **Nguyên nhân gốc:** "sony" được nhận diện thành filter `brand = sony`; ốp lưng có thương hiệu khác.
- **Khắc phục ngay:** chuyển filter suy luận thành boost; khi không có kết quả thì bỏ filter suy luận.
- **Phòng ngừa:** filter suy luận chỉ áp khi độ tin cậy cao, luôn hiện chip có thể gỡ; bộ test truy vấn có các trường hợp nhập nhằng.

### 5.2 Đổi mô hình embedding mà không dựng lại vector

- **Triệu chứng:** sau khi nâng cấp dịch vụ embedding, kết quả hybrid vô nghĩa.
- **Nguyên nhân gốc:** vector truy vấn từ mô hình mới, vector sản phẩm từ mô hình cũ: hai không gian khác nhau.
- **Khắc phục ngay:** quay về mô hình cũ cho truy vấn.
- **Phòng ngừa:** phiên bản mô hình là một phần của tên index (`products-v8-e5small`); đổi mô hình là dựng index mới và hoán đổi alias cùng lúc với cấu hình truy vấn.

### 5.3 Vector không vừa bộ nhớ

- **Triệu chứng:** sau khi thêm embedding 1.024 chiều không lượng tử, p99 kNN 2 giây, đọc đĩa tăng vọt.
- **Nguyên nhân gốc:** 2 triệu × 1.024 × 4 byte ≈ 8 GB vector cộng đồ thị, không vừa page cache của node tìm kiếm.
- **Khắc phục ngay:** chuyển sang `int8_hnsw`, hoặc mô hình nhỏ hơn.
- **Phòng ngừa:** ước lượng bộ nhớ vector trước khi chọn mô hình; đo recall và độ trễ với lượng tử hoá.

### 5.4 Tín hiệu kinh doanh áp đảo

- **Triệu chứng:** mọi truy vấn có chữ "iphone" ra cùng một chiếc iPhone bán chạy đầu tiên, kể cả "cáp sạc iphone".
- **Nguyên nhân gốc:** boost độ phổ biến không trần, nhân trực tiếp.
- **Khắc phục ngay:** `rank_feature` bão hoà, giảm boost.
- **Phòng ngừa:** bộ đánh giá có truy vấn phụ kiện; kiểm tra truy vấn cụ thể luôn ra sản phẩm khớp chính xác đầu tiên.

### 5.5 Thay đổi xếp hạng không đo

- **Triệu chứng:** sau một tuần "cải thiện" liên tục theo phản hồi lẻ tẻ, chuyển đổi từ tìm kiếm giảm 6%; không ai biết thay đổi nào gây ra.
- **Nguyên nhân gốc:** nhiều thay đổi cùng lúc, không rank eval, không A/B.
- **Khắc phục ngay:** quay về template phiên bản trước.
- **Phòng ngừa:** template có phiên bản; mỗi thay đổi đi qua rank eval; thay đổi lớn qua A/B.

:::pitfall Coi vector search là thay thế cho tìm từ khoá
Embedding giỏi nắm ý nghĩa nhưng kém với mã model, số liệu, tên riêng hiếm ("wh-1000xm5", "20000mAh"): người dùng gõ đúng mã mà nhận sản phẩm "gần nghĩa" là trải nghiệm tệ. Trong thương mại điện tử, vector là **bổ sung** cho BM25 qua hybrid, và cần đo trên từng nhóm truy vấn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Kỹ thuật | Giải quyết | Chi phí | Khi nào |
|---|---|---|---|
| Analyzer tốt (gấp dấu, shingle) | Không dấu, từ ghép | Index lớn hơn | Luôn |
| Đồng nghĩa (Synonyms API) | Từ khác nhau cùng nghĩa | Duy trì từ điển | Luôn |
| Fuzzy + phrase suggester | Gõ sai | Truy vấn đắt hơn | Luôn, có giới hạn |
| Hiểu truy vấn bằng từ điển | Thương hiệu, giá, danh mục trong câu | Duy trì từ điển | Khi có nhiều truy vấn dạng này |
| `rank_feature` | Độ phổ biến, đánh giá | Trường thêm | Luôn |
| Hybrid (BM25 + kNN, RRF) | Truy vấn mô tả nhu cầu | Mô hình embedding, bộ nhớ, độ trễ | Khi có nhiều truy vấn dài, có hạ tầng |
| Học xếp hạng | Kết hợp nhiều tín hiệu tối ưu | Dữ liệu nhấp chuột, mô hình | Lưu lượng lớn, đội có năng lực ML |

| Gộp hybrid | Ưu điểm | Nhược điểm |
|---|---|---|
| RRF | Không cần chuẩn hoá điểm, bền | Bỏ qua độ lớn điểm |
| Kết hợp tuyến tính | Kiểm soát trọng số | Cần chuẩn hoá điểm, nhạy với phân phối điểm |
| Xếp lại bằng mô hình | Chính xác nhất | Độ trễ, chi phí |

## 7. Vận hành production

- **Chỉ số sống còn**: tỉ lệ không kết quả, CTR top 3, chuyển đổi từ tìm kiếm, p95 và p99 theo nhóm truy vấn; cảnh báo khi tỉ lệ không kết quả tăng đột ngột (thường là dữ liệu hoặc analyzer hỏng sau một lần deploy).
- **Phiên bản hoá mọi thứ**: template truy vấn, bộ đồng nghĩa, từ điển thực thể, mô hình embedding, mapping; mỗi phiên bản quay lại được.
- **Đường lùi**: dịch vụ embedding lỗi thì BM25; suggester lỗi thì bỏ gợi ý; Elasticsearch quá tải thì tắt các tầng đắt (fuzzy, hybrid) trước.
- **Dữ liệu sản phẩm là một nửa chất lượng tìm kiếm**: theo dõi sản phẩm thiếu danh mục, tên quá dài hoặc nhồi từ khoá, thương hiệu không chuẩn hoá; phản hồi cho đội danh mục.
- **Thử nghiệm**: hạ tầng A/B theo phiên, log ghi biến thể; mỗi thay đổi xếp hạng có giả thuyết và chỉ số đích.
- **Bảo vệ**: giới hạn độ dài truy vấn, số filter, rate limit theo IP cho ô tìm kiếm công khai.

## 8. Góc phỏng vấn

:::interview "Thiết kế tìm kiếm sản phẩm cho sàn thương mại điện tử: gõ sai, đồng nghĩa, facet, xếp hạng."
Tách thành đường ống: autocomplete từ truy vấn phổ biến; hiểu truy vấn (chuẩn hoá, đơn vị, thương hiệu và khoảng giá trong câu thành filter có thể gỡ, danh mục suy luận thành boost, bỏ cụm thương mại); truy xuất bằng `multi_match` trên trường giữ dấu, gấp dấu và shingle, `minimum_should_match` theo độ dài, mệnh đề fuzzy boost thấp, đồng nghĩa `synonym_graph` lúc tìm; xếp hạng kết hợp BM25 với `rank_feature` độ phổ biến và đánh giá có trần, hạ sản phẩm hết hàng, ưu tiên người bán chất lượng; facet bằng aggregation với `post_filter`; đa dạng bằng `collapse` theo nhóm mẫu; không kết quả thì phrase suggester rồi nới filter suy luận. Đo bằng rank eval offline và CTR, tỉ lệ không kết quả, chuyển đổi qua A/B; template có phiên bản.
:::

:::interview "Vector search và hybrid search trong Elasticsearch hoạt động thế nào (kNN, HNSW, RRF)?"
Văn bản được biến thành embedding bằng một mô hình; trường `dense_vector` đánh chỉ mục bằng HNSW, đồ thị nhiều tầng mà mỗi nút nối tới khoảng `m` láng giềng; kNN xấp xỉ đi tham lam từ tầng trên xuống, giữ `num_candidates` ứng viên ở tầng dưới, trả `k` gần nhất; mỗi segment một đồ thị, gộp theo shard. Filter áp trong khi duyệt đồ thị nên vẫn đủ k kết quả. Lượng tử hoá `int8_hnsw` giảm bộ nhớ 4 lần; vector và đồ thị cần vừa page cache. Hybrid chạy BM25 và kNN song song rồi gộp bằng RRF: điểm = Σ 1/(k + hạng), k mặc định 60, không cần chuẩn hoá điểm; BM25 giữ mạnh cho mã model và tên riêng, vector bắt truy vấn mô tả nhu cầu. Đổi mô hình embedding phải dựng lại mọi vector.
:::

## Key takeaways

- Tìm kiếm sản phẩm là đường ống: hiểu truy vấn, truy xuất rộng, xếp hạng tinh, trình bày, đo và học.
- Ý định suy luận (thương hiệu, giá, danh mục) nên là boost hoặc filter có thể gỡ, không lọc cứng âm thầm.
- Gõ sai xử lý nhiều lớp: fuzzy có boost thấp, phrase suggester, nới điều kiện khi không có kết quả.
- Tín hiệu kinh doanh qua `rank_feature` có trần; đa dạng bằng `collapse`; ghim bằng `pinned` có nhãn.
- Vector bổ sung cho BM25 qua hybrid RRF; mô hình embedding là một phần phiên bản của index; mọi thay đổi xếp hạng đều được đo.
