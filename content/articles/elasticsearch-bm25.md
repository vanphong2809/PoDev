---
id: art-elasticsearch-bm25
slug: elasticsearch-bm25
title: "BM25 và relevance trong Elasticsearch: chấm điểm, explain, function_score"
summary: "Elasticsearch xếp hạng kết quả thế nào: TF, IDF, độ dài trường, công thức BM25 với k1 và b; IDF theo shard và dfs_query_then_fetch; đọc explain; boost, function_score, rank_feature; đo chất lượng bằng rank eval."
topic: elasticsearch
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [elasticsearch, bm25, relevance, scoring, explain, function-score, rank-eval]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-02, q-elasticsearch-16]
relatedArticles: [elasticsearch-analyzers, elasticsearch-query-dsl, elasticsearch-why-fast, elasticsearch-search-execution, elasticsearch-product-search]
---

Tìm ra 3.000 sản phẩm khớp "tai nghe sony" không khó. Khó là đặt đúng 10 sản phẩm người dùng muốn lên đầu, vì gần như không ai xem trang thứ hai. Thứ tự đó do **điểm liên quan** quyết định, và điểm mặc định của Elasticsearch là **BM25**: một công thức dựa trên ba trực giác đơn giản về từ ngữ. Khi kết quả "lạ" (phụ kiện đứng trên sản phẩm chính, điểm của cùng truy vấn thay đổi giữa hai lần gọi), câu trả lời nằm trong ba trực giác đó cộng với vài chi tiết cài đặt. Bài này giải thích BM25 từ đầu, cách đọc `explain` để biết vì sao một document có điểm đó, và cách đưa tín hiệu nghiệp vụ (bán chạy, mới, còn hàng) vào xếp hạng mà không phá độ liên quan.

## 1. Tổng quan: relevance là gì và tại sao cần

Mục này trả lời: điểm liên quan đo cái gì, ai quyết định nó, và vì sao xếp hạng là bài toán phải đo lường chứ không đoán.

### 1.1 Vấn đề cần giải quyết

Những phàn nàn về thứ hạng ở **ShopNow**:

- Tìm "tai nghe sony", ba kết quả đầu là "Hộp đựng tai nghe Sony", "Đệm tai nghe Sony", "Dây cáp tai nghe Sony": phụ kiện có tên ngắn, khớp đủ từ.
- Tìm "iphone 15", máy cũ hết hàng đứng trên máy mới còn hàng.
- Cùng một truy vấn, gọi hai lần, thứ tự hai sản phẩm đổi chỗ.
- Mỗi lần ai đó "chỉnh boost cho đẹp" với vài truy vấn, các truy vấn khác lại tệ đi mà không ai biết.

### 1.2 Relevance và BM25 là gì

**Relevance** (độ liên quan) là ước lượng một document phù hợp với truy vấn tới mức nào; Elasticsearch biểu diễn bằng `_score`, sắp xếp giảm dần mặc định. Với truy vấn toàn văn, điểm mặc định do **BM25** (Okapi Best Matching 25) tính, áp dụng từ Elasticsearch 5 (trước đó là TF-IDF cổ điển). BM25 dựa trên ba trực giác:

1. **Tần suất trong document (TF)**: từ xuất hiện nhiều lần trong document thì document liên quan hơn, nhưng **bão hoà**: lần thứ 10 đóng góp ít hơn nhiều so với lần thứ 2.
2. **Độ hiếm trong toàn bộ dữ liệu (IDF)**: từ hiếm mang nhiều thông tin hơn từ phổ biến. Khớp "wh-1000xm5" có giá trị hơn khớp "tai".
3. **Độ dài trường**: khớp trong trường ngắn có ý nghĩa hơn khớp trong trường dài. Tên 4 từ chứa "sony" tập trung hơn mô tả 300 từ chứa "sony".

Hình dung chấm hồ sơ xin việc theo từ khoá "Java": hồ sơ nhắc "Java" ba lần đáng chú ý hơn một lần, nhưng nhắc 50 lần không đáng hơn 10 lần (bão hoà); từ khoá "Kafka" hiếm hơn "làm việc nhóm" nên khớp "Kafka" được tính nhiều hơn (IDF); một hồ sơ một trang nhắc "Java" ba lần tập trung hơn hồ sơ 20 trang nhắc ba lần (độ dài).

### 1.3 Dùng để làm gì

- Xếp hạng kết quả tìm kiếm toàn văn.
- Giải thích và gỡ lỗi thứ hạng (`explain`).
- Kết hợp với tín hiệu nghiệp vụ (độ phổ biến, độ mới, tồn kho) bằng `function_score`, `rank_feature`.
- Làm nền cho xếp hạng kết hợp với tìm kiếm ngữ nghĩa (bài [Tìm kiếm sản phẩm](elasticsearch-product-search)).

### 1.4 Khi nào điểm không quan trọng

Khi bạn chỉ lọc (`filter`) hoặc sắp theo trường (giá, ngày), điểm không được tính hoặc không được dùng; đặt điều kiện vào `filter` để Elasticsearch không tốn công chấm điểm (bài [Query DSL](elasticsearch-query-dsl)). Trang quản trị tìm đơn theo mã, trang danh sách sắp theo giá: không cần BM25.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Analyzer](elasticsearch-analyzers).

- **Mục 2**: thuật ngữ.
- **Mục 3**: các thành phần BM25; công thức và `k1`, `b`; IDF theo shard; điểm cho nhiều từ và nhiều trường; độ dài trường được lưu thế nào; kết hợp tín hiệu nghiệp vụ.
- **Mục 4**: đọc `explain`, boost theo trường, `function_score` cho bán chạy và độ mới, `rank_feature`, chỉnh `similarity`, đo bằng `_rank_eval`, xử lý điểm dao động giữa shard.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Ký hiệu | Giải thích |
|---|---|---|
| **Term frequency** | `freq` | Số lần term xuất hiện trong trường của document |
| **Document frequency** | `n` | Số document có term (trong shard) |
| **Tổng số document** | `N` | Số document có trường đó (trong shard) |
| **IDF** | — | `ln(1 + (N − n + 0,5) / (n + 0,5))` |
| **Độ dài trường** | `dl` | Số term của trường trong document |
| **Độ dài trung bình** | `avgdl` | Trung bình `dl` trong shard |
| **`k1`** | 1,2 | Tốc độ bão hoà của TF |
| **`b`** | 0,75 | Mức phạt độ dài trường (0: không phạt, 1: phạt tối đa) |
| **Norms** | — | Độ dài trường lưu nén một byte mỗi document |
| **Boost** | `^3` | Hệ số nhân điểm của trường hoặc mệnh đề |

**Mô hình tư duy:** điểm BM25 của một document cho một truy vấn là **tổng đóng góp của từng term truy vấn**; mỗi đóng góp = (term đó hiếm cỡ nào) × (document dùng term đó nhiều cỡ nào, đã bão hoà và điều chỉnh theo độ dài). Mọi cách tinh chỉnh đều là thay đổi một trong hai thừa số đó, hoặc nhân/cộng thêm một tín hiệu khác.

## 3. Cơ chế hoạt động

Mục này đi qua cách tính điểm của một term, của nhiều term, của nhiều trường, rồi tới các chi tiết cài đặt làm điểm khác với dự đoán.

### 3.1 Công thức BM25 trong Lucene

Với term `t` trong truy vấn và document `D`, Lucene (từ phiên bản 8) tính:

```text
score(t, D) = boost × idf(t) × tf(t, D)

idf(t)    = ln( 1 + (N − n + 0,5) / (n + 0,5) )
tf(t, D)  = freq / ( freq + k1 × (1 − b + b × dl / avgdl) )
```

(BM25 gốc có thêm thừa số `(k1 + 1)` ở tử số của `tf`; Lucene bỏ nó vì là hằng số nhân, không đổi thứ hạng. Output `explain` phản ánh dạng của Lucene.)

Phân tích từng phần:

1. **IDF**: term có ở mọi document (`n ≈ N`) thì `idf ≈ ln(1 + 0,5/N)`, gần 0; term có ở 1 trong 1.000.000 document thì `idf ≈ ln(1 + 666.666) ≈ 13,4`. Thêm 1 trong logarit đảm bảo IDF không âm.
2. **TF bão hoà**: với `dl = avgdl`, `tf = freq / (freq + 1,2)`. `freq = 1` → 0,45; `freq = 2` → 0,62; `freq = 5` → 0,81; `freq = 50` → 0,98. Tối đa tiến tới 1.
3. **Chuẩn hoá độ dài**: thừa số `(1 − b + b × dl/avgdl)`. Trường dài gấp đôi trung bình với `b = 0,75` thành `1,75`, làm `tf` nhỏ đi; trường ngắn bằng nửa trung bình thành `0,625`, làm `tf` lớn lên.

Hệ quả thực tế: phụ kiện "Hộp đựng tai nghe Sony" (5 âm tiết) và tai nghe "Tai nghe Sony WH-1000XM5 chống ồn chủ động" (9 âm tiết) cùng khớp "tai", "nghe", "sony" một lần mỗi từ, nhưng tên phụ kiện **ngắn hơn** nên điểm cao hơn. BM25 không biết đâu là sản phẩm chính; đó là việc của tín hiệu nghiệp vụ (mục 3.6).

### 3.2 Điểm của truy vấn nhiều từ

Truy vấn `match: "tai nghe sony"` trên `name` được biến thành truy vấn `bool` với ba mệnh đề `should` (mặc định `operator: or`), mỗi mệnh đề một term. Điểm document = **tổng** điểm các term khớp. Document khớp cả ba term có ba đóng góp; document chỉ khớp "tai" có một.

```flow
title: Chấm điểm "Hộp đựng tai nghe Sony" cho truy vấn "tai nghe sony"
actors: Truy vấn, Thống kê shard, BM25, Kết quả
Truy vấn -> Thống kê shard: term tai, nghe, sony trên trường name
Thống kê shard --> BM25: N = 600.000; n(tai) = 9.000, n(nghe) = 9.200, n(sony) = 4.100; avgdl = 9 | Thống kê của riêng shard này.
BM25 -> BM25: idf(tai) ≈ 4,2; idf(nghe) ≈ 4,2; idf(sony) ≈ 5,0 | Sony hiếm hơn nên nặng hơn.
BM25 -> BM25: document có dl = 5 (ngắn hơn trung bình), freq = 1 mỗi term
BM25 -> BM25: tf = 1 / (1 + 1,2 × (0,25 + 0,75 × 5/9)) ≈ 0,54 | Trường ngắn: tf cao hơn mức 0,45 của trường độ dài trung bình.
BM25 -> BM25: điểm = 0,54 × (4,2 + 4,2 + 5,0) ≈ 7,2
BM25 --> Kết quả: "Hộp đựng tai nghe Sony": 7,2
BM25 --> Kết quả: "Tai nghe Sony WH-1000XM5 chống ồn chủ động" (dl = 9): tf ≈ 0,45, điểm ≈ 6,1 | Dài hơn nên điểm thấp hơn, dù là sản phẩm người dùng muốn.
note Kết quả: sửa không bằng chỉnh BM25 mà bằng tín hiệu nghiệp vụ: loại sản phẩm, độ bán chạy
```

Các tham số đổi cách gộp:

- `operator: and`: mọi term phải khớp (điểm vẫn là tổng).
- `minimum_should_match: "75%"`: ít nhất 3/4 số term phải khớp; cân bằng giữa đầy đủ và chính xác.

### 3.3 Nhiều trường: `best_fields`, `most_fields`, `cross_fields`

Tìm trên `name` và `description` cùng lúc bằng `multi_match`:

1. **`best_fields`** (mặc định): lấy điểm của **trường tốt nhất** (truy vấn `dis_max`), cộng thêm `tie_breaker × điểm các trường khác`. Hợp khi các từ nên cùng nằm trong một trường.
2. **`most_fields`**: **cộng** điểm mọi trường khớp. Hợp khi cùng nội dung được đánh chỉ mục nhiều cách (`name`, `name.folded`, `name.pairs`).
3. **`cross_fields`**: coi các trường như **một trường lớn**: mỗi term được tìm trên mọi trường với thống kê IDF trộn lẫn. Hợp khi thông tin trải ra nhiều trường (`brand` + `name`: "sony wh1000"), tránh việc term hiếm ở trường nhỏ (`brand: sony` có IDF lạ) chiếm điểm.

Boost trường (`name^3`) nhân điểm của trường đó; nó thay đổi **tỉ lệ** giữa các trường, không phải thứ tự bên trong một trường.

### 3.4 IDF theo shard và `dfs_query_then_fetch`

`N`, `n`, `avgdl` được tính **trong từng shard**, không phải toàn index. Với `query_then_fetch` (mặc định), mỗi shard chấm điểm bằng thống kê của riêng nó:

1. Document được chia vào shard theo hash id, nên với dữ liệu lớn, thống kê các shard gần giống nhau.
2. Với dữ liệu nhỏ hoặc phân bố lệch (dùng routing), một term có thể hiếm ở shard này và phổ biến ở shard kia: cùng document nếu nằm ở shard khác sẽ có điểm khác.
3. Thêm nữa: document đã xoá hoặc đã cập nhật (bản cũ đánh dấu xoá) vẫn được tính vào thống kê cho tới khi segment được merge, và primary với replica có thể merge ở thời điểm khác nhau. Gọi hai lần, request rơi vào primary rồi replica, điểm khác một chút, thứ tự hai kết quả sát điểm đổi chỗ.

`search_type=dfs_query_then_fetch` thêm một pha đầu: thu thập thống kê term từ mọi shard, rồi chấm điểm bằng thống kê toàn cục. Chính xác hơn, tốn thêm một vòng request.

```flow
title: Cùng truy vấn cho điểm khác nhau ở hai shard vì IDF cục bộ
actors: Coordinating node, Shard 0, Shard 1, Kết quả gộp
Coordinating node -> Shard 0: query "loa bluetooth jbl"
Coordinating node -> Shard 1: query "loa bluetooth jbl"
Shard 0 -> Shard 0: n(jbl) = 3 trong N = 1.000 → idf(jbl) ≈ 5,6 | Index nhỏ, JBL tình cờ ít ở shard này.
Shard 1 -> Shard 1: n(jbl) = 40 trong N = 1.000 → idf(jbl) ≈ 3,2
Shard 0 --> Kết quả gộp: "Loa JBL Go 3": 9,8
Shard 1 --> Kết quả gộp: "Loa JBL Flip 6": 7,1 | Sản phẩm tốt hơn nhưng nằm ở shard có JBL phổ biến.
Kết quả gộp -> Kết quả gộp: Go 3 đứng trên Flip 6 chỉ vì nơi document được lưu
note Coordinating node: sửa: index nhỏ dùng 1 shard, hoặc dfs_query_then_fetch để dùng thống kê toàn cục
```

Hệ quả thực tế: index sản phẩm vài GB nên dùng **một** primary shard: đúng thống kê, ít chi phí, nhanh hơn. Thứ tự ổn định giữa các lần gọi còn cần `preference` (ví dụ id phiên người dùng) để cùng người dùng luôn hỏi cùng bản sao, và một tiêu chí sắp xếp phụ cho kết quả bằng điểm.

### 3.5 Độ dài trường được lưu thế nào

`dl` không được lưu chính xác: Lucene mã hoá độ dài trường vào **một byte** mỗi document (norms), độ chính xác giảm dần với trường dài. Trường 5 và 6 từ có thể phân biệt; trường 200 và 210 từ có thể cùng giá trị. `avgdl` tính từ tổng số term của shard.

Có thể tắt norms (`"norms": false`) cho trường không cần chuẩn hoá độ dài: tiết kiệm một byte mỗi document mỗi trường, và mọi document được coi như độ dài trung bình. Đặt `b` thấp (ví dụ 0,3) qua `similarity` tuỳ biến để giảm phạt độ dài mà vẫn giữ norms.

### 3.6 Kết hợp với tín hiệu nghiệp vụ

BM25 chỉ biết văn bản. Thứ hạng thực tế cần thêm: sản phẩm bán chạy, đánh giá cao, còn hàng, mới. Ba công cụ:

1. **`function_score`**: tính điểm truy vấn gốc, rồi áp các hàm (`field_value_factor`, hàm suy giảm `gauss`/`exp`/`linear` theo ngày hoặc khoảng cách, `weight` theo điều kiện, `script_score`), kết hợp bằng `score_mode` (giữa các hàm) và `boost_mode` (với điểm gốc: `multiply`, `sum`, `replace`...). Linh hoạt, nhưng phải tính hàm cho **mọi** document khớp.
2. **`rank_feature`** (kiểu trường và truy vấn): lưu tín hiệu số dương (`popularity`, `rating`) dưới dạng đặc biệt; truy vấn `rank_feature` trong `should` cộng điểm theo hàm bão hoà (`saturation`), `log` hoặc `sigmoid`. Lợi thế lớn: tương thích với tối ưu bỏ qua document không thể vào top (block-max WAND, bài [Vì sao nhanh](elasticsearch-why-fast)), nên nhanh hơn `function_score` trên tập lớn.
3. **Boost theo điều kiện** trong `bool.should`: `term: {in_stock: true}` với `boost: 2`; hoặc giảm điểm bằng truy vấn `boosting` (`negative` với `negative_boost: 0,3` cho phụ kiện).

Nguyên tắc: tín hiệu nghiệp vụ nên **điều chỉnh** độ liên quan, không **thay thế** nó. Một hàm nhân thẳng `sold_7d` làm sản phẩm bán chạy nhất xuất hiện ở mọi truy vấn.

## 4. Sử dụng trong thực tế

### 4.1 Đọc `explain`

```http
GET /products/_explain/SKU-ACC-77
{ "query": { "match": { "name": "tai nghe sony" } } }
```

Phần output cho một term (rút gọn):

```text
2.3 = weight(name:sony in 812) [PerFieldSimilarity], result of:
  2.3 = score(freq=1.0), computed as boost * idf * tf from:
    2.2 = boost
    5.0 = idf, computed as log(1 + (N - n + 0.5) / (n + 0.5)) from:
      4100 = n, number of documents containing term
      600000 = N, total number of documents with field
    0.54 = tf, computed as freq / (freq + k1 * (1 - b + b * dl / avgdl)) from:
      1.0 = freq, occurrences of term within document
      1.2 = k1
      0.75 = b
      5.0 = dl, length of field
      9.0 = avgdl, average length of field
```

Cách đọc: bắt đầu từ dòng tổng, đi xuống từng term; với mỗi term xem `idf` (term hiếm hay phổ biến), `tf` (có bị kéo lên vì trường ngắn không), `boost` (2,2 ở đây là boost mặc định `k1 + 1` mà Lucene đặt cho tương thích, nhân với boost bạn đặt). So sánh `explain` của hai document cần đổi chỗ để biết **thành phần nào** tạo khác biệt. Trong `_search`, thêm `"explain": true` để có giải thích cho mọi kết quả (chỉ dùng khi gỡ lỗi; tốn kém).

### 4.2 Boost theo trường và `multi_match`

```http
GET /products/_search
{
  "query": {
    "multi_match": {
      "query": "sony wh1000",
      "type": "cross_fields",
      "fields": ["name^3", "brand^2", "category"],
      "operator": "and"
    }
  }
}
```

Điểm quyết định: `cross_fields` vì "sony" nằm ở `brand` còn "wh1000" nằm ở `name`; `best_fields` sẽ không tìm được trường nào chứa cả hai, còn `cross_fields` coi chúng như một trường. `brand^2`: khớp thương hiệu đáng tin hơn khớp danh mục. Lưu ý `cross_fields` yêu cầu các trường dùng cùng analyzer để gộp theo term; trường `keyword` (`brand`) sẽ được nhóm riêng.

### 4.3 `function_score` cho bán chạy, đánh giá, độ mới

```http
GET /products/_search
{
  "query": {
    "function_score": {
      "query": { "multi_match": { "query": "tai nghe sony", "fields": ["name^3", "name.folded"],
                                  "type": "most_fields", "operator": "and" } },
      "functions": [
        { "field_value_factor": { "field": "sold_30d", "modifier": "log1p", "factor": 0.5, "missing": 0 } },
        { "gauss": { "created_at": { "origin": "now", "scale": "90d", "decay": 0.7 } }, "weight": 0.5 },
        { "filter": { "term": { "in_stock": false } }, "weight": 0.2 },
        { "filter": { "term": { "product_type": "accessory" } }, "weight": 0.5 }
      ],
      "score_mode": "multiply",
      "boost_mode": "multiply",
      "max_boost": 5
    }
  }
}
```

Từng quyết định:

- `log1p` cho lượt bán: 10 và 1.000 lượt bán khác nhau nhưng không gấp 100 lần điểm.
- `gauss` theo `created_at`: sản phẩm 90 ngày tuổi còn 70% hệ số; sản phẩm mới không bị đẩy quá mức.
- Hết hàng nhân 0,2: vẫn hiện (người dùng có thể đặt trước) nhưng xuống dưới.
- Phụ kiện nhân 0,5: sửa đúng sự cố ở mục 1.1. Trường `product_type` do đội danh mục gắn; tín hiệu cấu trúc tốt hơn mọi cách chỉnh công thức văn bản.
- `max_boost: 5`: chặn trần, tín hiệu nghiệp vụ không bao giờ áp đảo độ liên quan.

Kiểm chứng: so `_rank_eval` trước và sau (mục 4.6); xem `explain` của vài sản phẩm để chắc hàm được áp đúng.

### 4.4 `rank_feature` cho tín hiệu dùng thường xuyên

Khi truy vấn nhiều và tập khớp lớn, chuyển độ phổ biến sang `rank_feature`:

```http
PUT /products-v3
{ "mappings": { "properties": {
    "popularity": { "type": "rank_feature" },
    "rating":     { "type": "rank_feature" } } } }

GET /products/_search
{
  "query": { "bool": {
    "must":   [ { "match": { "name": { "query": "tai nghe", "operator": "and" } } } ],
    "should": [ { "rank_feature": { "field": "popularity", "saturation": { "pivot": 500 }, "boost": 2 } },
                { "rank_feature": { "field": "rating", "log": { "scaling_factor": 4 } } } ] } }
}
```

Điểm quyết định: `saturation` với `pivot: 500`: sản phẩm có độ phổ biến 500 nhận nửa điểm tối đa của tín hiệu, sau đó tăng chậm. Vì `rank_feature` là mệnh đề `should` cộng vào điểm, Lucene ước lượng được điểm tối đa từng khối và bỏ qua khối không thể vào top 10, điều không làm được với `function_score` nhân điểm tuỳ ý. Ở ShopNow, p95 của truy vấn rộng ("tai nghe", 40.000 kết quả) giảm từ 85 ms xuống 30 ms sau khi chuyển.

### 4.5 Chỉnh `similarity` cho từng trường

Trường `tags` (danh sách nhãn ngắn, lặp nhãn không có ý nghĩa) không nên dùng TF hay chuẩn hoá độ dài:

```http
PUT /products-v3
{
  "settings": { "index": { "similarity": {
      "short_title": { "type": "BM25", "k1": 1.2, "b": 0.3 } } } },
  "mappings": { "properties": {
      "name": { "type": "text", "similarity": "short_title" },
      "tags": { "type": "text", "similarity": "boolean" } } }
}
```

- `b: 0.3` cho `name`: giảm phạt độ dài để tên sản phẩm đầy đủ không bị tên phụ kiện ngắn vượt mặt chỉ vì độ dài.
- `boolean` cho `tags`: khớp thì điểm bằng boost, không khớp thì 0.

`similarity` gắn với trường lúc tạo, đổi cần index mới. Chỉ chỉnh sau khi `_rank_eval` cho thấy cải thiện; tham số mặc định tốt cho đa số văn bản.

### 4.6 Đo chất lượng bằng `_rank_eval`

Đội nội dung ShopNow duy trì bộ đánh giá: 200 truy vấn thật (lấy từ log, theo tần suất), mỗi truy vấn có danh sách sản phẩm được chấm 0–3.

```http
GET /products/_rank_eval
{
  "requests": [
    { "id": "tai_nghe_sony",
      "request": { "query": { "multi_match": { "query": "tai nghe sony", "fields": ["name^3", "name.folded"] } } },
      "ratings": [ { "_index": "products", "_id": "SKU-1001", "rating": 3 },
                   { "_index": "products", "_id": "SKU-1044", "rating": 2 },
                   { "_index": "products", "_id": "SKU-ACC-77", "rating": 0 } ] }
  ],
  "metric": { "dcg": { "k": 10, "normalize": true } }
}
```

Kết quả: điểm NDCG@10 cho mỗi truy vấn và trung bình. Quy trình: mọi thay đổi analyzer, boost, hàm điểm phải chạy bộ này; chỉ đưa lên production khi điểm trung bình tăng và không truy vấn quan trọng nào giảm mạnh. Bổ sung bằng số liệu trực tuyến: tỉ lệ nhấp ở top 3, tỉ lệ "không có kết quả", tỉ lệ tìm lại ngay sau đó.

### 4.7 Điểm dao động giữa các lần gọi

Sự cố ở mục 1.1 (thứ tự đổi giữa hai lần gọi) được sửa bằng ba việc:

```http
GET /products/_search?preference=session-8f2c91
{
  "query": { "match": { "name": "tai nghe sony" } },
  "sort": [ "_score", { "sku": "asc" } ]
}
```

- `preference` cố định theo phiên: cùng người dùng luôn được phục vụ bởi cùng bản sao shard, thống kê không đổi giữa các trang.
- Sắp xếp phụ theo `sku`: hai sản phẩm bằng điểm luôn cùng thứ tự.
- Index `products` chuyển về một primary shard (dữ liệu 6 GB): thống kê là toàn cục, không cần `dfs_query_then_fetch`.

### 4.8 Chấm lại top kết quả bằng `rescore`

Một số tín hiệu đắt tiền chỉ đáng tính cho những kết quả có khả năng vào trang đầu: khớp đúng cụm từ (`match_phrase` phải kiểm tra vị trí), hoặc một script tính điểm phức tạp. `rescore` chạy truy vấn chính trên mọi document khớp, rồi chạy truy vấn thứ hai **chỉ trên top N mỗi shard**:

```http
GET /products/_search
{
  "query": { "match": { "name": { "query": "máy lọc không khí", "operator": "and" } } },
  "rescore": {
    "window_size": 100,
    "query": {
      "rescore_query": { "match_phrase": { "name": { "query": "máy lọc không khí", "slop": 1 } } },
      "query_weight": 1.0,
      "rescore_query_weight": 2.0,
      "score_mode": "total"
    }
  },
  "size": 20
}
```

Cơ chế:

1. Mỗi shard chạy truy vấn `match` như bình thường, lấy top `window_size` (100) theo điểm BM25.
2. Trên 100 document đó, shard chạy `match_phrase` (cho phép lệch một vị trí với `slop: 1`) và tính điểm mới = `1,0 × điểm gốc + 2,0 × điểm cụm từ` (`score_mode: total`).
3. Sắp xếp lại 100 document theo điểm mới, trả về cho coordinating node như mọi truy vấn khác.

Điểm quyết định:

- `window_size` 100 lớn hơn nhiều so với `size` 20: sản phẩm đúng cụm từ nhưng đứng thứ 60 ở bước 1 vẫn có cơ hội lên trang đầu; lớn hơn nữa thì tốn hơn.
- Chi phí `match_phrase` chỉ trả cho 100 document mỗi shard thay vì toàn bộ 30.000 document khớp.
- `rescore` không dùng được cùng sắp xếp theo trường khác `_score`; và người dùng phân trang qua khỏi `window_size` sẽ thấy thứ tự không còn được chấm lại, nên giới hạn số trang hoặc đặt `window_size` bằng số kết quả tối đa cho phép xem.

Kiểm chứng: `_rank_eval` cho nhóm truy vấn nhiều âm tiết, và `profile: true` để xác nhận phần rescore chỉ chiếm vài mili giây. Đây cũng là chỗ ShopNow cắm mô hình học xếp hạng (learning to rank) về sau: mô hình nặng chỉ chạy trên top vài trăm.

## 5. Bẫy thường gặp và sự cố

### 5.1 Phụ kiện đứng trên sản phẩm chính

- **Triệu chứng:** "Hộp đựng tai nghe Sony" đứng đầu khi tìm "tai nghe sony".
- **Nguyên nhân gốc:** tên phụ kiện ngắn, khớp đủ từ; BM25 thưởng trường ngắn.
- **Khắc phục ngay:** hệ số giảm cho `product_type: accessory`.
- **Phòng ngừa:** dữ liệu có loại sản phẩm; bộ đánh giá có truy vấn loại này.

### 5.2 Chỉnh boost bằng mắt, truy vấn khác tệ đi

- **Triệu chứng:** sau khi tăng `brand^10` để sửa một truy vấn, các truy vấn chung ("tai nghe") toàn sản phẩm một thương hiệu.
- **Nguyên nhân gốc:** thay đổi không được đo trên tập truy vấn đại diện.
- **Khắc phục ngay:** quay lại cấu hình trước.
- **Phòng ngừa:** `_rank_eval` bắt buộc trong pipeline thay đổi relevance.

### 5.3 Điểm khác nhau giữa môi trường và giữa lần gọi

- **Triệu chứng:** staging và production cho thứ tự khác nhau với cùng dữ liệu; production thứ tự thay đổi giữa các lần tải trang.
- **Nguyên nhân gốc:** số shard khác nhau, document đã xoá chưa merge, request rơi vào primary hoặc replica khác nhau.
- **Khắc phục ngay:** `preference` theo phiên và sắp xếp phụ.
- **Phòng ngừa:** index nhỏ dùng một shard; cùng cấu hình shard giữa môi trường.

### 5.4 `function_score` làm truy vấn chậm

- **Triệu chứng:** p99 truy vấn rộng tăng từ 40 ms lên 300 ms sau khi thêm `script_score`.
- **Nguyên nhân gốc:** script chạy cho mọi document khớp (hàng chục nghìn), không bỏ qua được document không thể vào top.
- **Khắc phục ngay:** thay script bằng `field_value_factor` hoặc hàm có sẵn.
- **Phòng ngừa:** tín hiệu thường dùng chuyển sang `rank_feature`; đo bằng profile API.

### 5.5 Tín hiệu nghiệp vụ áp đảo độ liên quan

- **Triệu chứng:** tìm "ốp lưng iphone 15" ra iPhone 15 (bán chạy nhất) ở đầu.
- **Nguyên nhân gốc:** `field_value_factor` nhân thẳng `sold_30d` không modifier, không trần.
- **Khắc phục ngay:** `log1p`, `max_boost`.
- **Phòng ngừa:** tín hiệu điều chỉnh có giới hạn; bộ đánh giá có truy vấn mà sản phẩm bán chạy không phải đáp án.

:::pitfall Coi `_score` là xác suất hoặc so sánh giữa các truy vấn
`_score` chỉ có ý nghĩa **tương đối trong cùng một truy vấn**; nó phụ thuộc số term, IDF của shard, boost. Đặt ngưỡng "chỉ hiện kết quả điểm > 5" vỡ ngay khi dữ liệu hoặc truy vấn thay đổi. Muốn cắt kết quả kém, dùng `minimum_should_match` hoặc so với điểm của kết quả đầu.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách đưa tín hiệu vào | Linh hoạt | Tốc độ trên tập lớn | Dùng khi |
|---|---|---|---|
| Boost trường | Thấp | Nhanh | Tỉ lệ giữa các trường |
| `bool.should` có boost | Trung bình | Nhanh | Điều kiện có/không (còn hàng) |
| `function_score` | Cao | Chậm hơn (tính cho mọi document khớp) | Hàm suy giảm, kết hợp phức tạp |
| `rank_feature` | Trung bình | Nhanh (tương thích WAND) | Độ phổ biến, đánh giá |
| `script_score` | Cao nhất | Chậm nhất | Thử nghiệm, tập nhỏ |
| Learning to rank / rescore | Cao | Chỉ trên top N | Đội có dữ liệu nhấp chuột |

| Kiểu thực thi | Độ chính xác điểm | Chi phí |
|---|---|---|
| `query_then_fetch` | Thống kê theo shard | Thấp |
| `dfs_query_then_fetch` | Thống kê toàn cục | Thêm một vòng |
| Một primary shard | Thống kê toàn cục | Không thêm; chỉ hợp index nhỏ |

## 7. Góc phỏng vấn

:::interview "BM25 chấm điểm thế nào? Vì sao điểm khác nhau giữa các shard?"
Điểm là tổng đóng góp của từng term truy vấn: idf × tf. IDF = `ln(1 + (N − n + 0,5)/(n + 0,5))`, term hiếm nặng hơn. TF = `freq / (freq + k1 × (1 − b + b × dl/avgdl))`: bão hoà theo `k1` (1,2) và phạt trường dài theo `b` (0,75). Thống kê N, n, avgdl được tính trong từng shard, và document đã xoá vẫn được tính tới khi merge, nên cùng document có thể có điểm khác ở shard khác hoặc giữa primary và replica. Cách xử lý: index nhỏ dùng một shard, `dfs_query_then_fetch` khi cần thống kê toàn cục, `preference` theo phiên và tiêu chí sắp xếp phụ để thứ tự ổn định.
:::

:::interview "Kết quả xếp hạng không như mong đợi: dùng explain và điều chỉnh relevance thế nào?"
Dùng `_explain` cho hai document cần đổi chỗ, so từng thành phần: term nào khớp, idf, tf, độ dài trường, boost. Nguyên nhân hay gặp: trường ngắn được thưởng (phụ kiện), term phổ biến kéo điểm, thiếu khớp ở trường quan trọng, analyzer làm khớp sai. Điều chỉnh: boost trường, `multi_match` đúng kiểu (`cross_fields` khi thông tin trải nhiều trường), `minimum_should_match`, giảm điểm phụ kiện bằng dữ liệu loại sản phẩm, tín hiệu nghiệp vụ qua `function_score` hoặc `rank_feature` có trần. Mọi thay đổi đo bằng `_rank_eval` (NDCG@10) trên bộ truy vấn thật, kèm số liệu nhấp chuột.
:::

## Key takeaways

- BM25 = tổng theo term của idf (độ hiếm) × tf (tần suất bão hoà, điều chỉnh theo độ dài trường); `k1` 1,2 và `b` 0,75.
- Thống kê tính theo shard và gồm cả document đã xoá chưa merge; index nhỏ nên dùng một shard.
- `explain` cho biết thành phần nào tạo khác biệt; sửa đúng thành phần đó.
- Tín hiệu nghiệp vụ điều chỉnh, không thay thế độ liên quan: `function_score` có trần, `rank_feature` cho tín hiệu dùng thường xuyên.
- Relevance là bài toán đo lường: `_rank_eval` trên bộ truy vấn thật trước mọi thay đổi.
