---
id: art-elasticsearch-aggregations
slug: elasticsearch-aggregations
title: "Aggregation trong Elasticsearch: facet, terms có chính xác không, cardinality"
summary: "Aggregation chạy thế nào: bucket, metric, pipeline trên doc values; terms trên nhiều shard và sai số; cardinality bằng HyperLogLog++; date_histogram theo múi giờ; facet chọn nhiều với post_filter; composite."
topic: elasticsearch
subtopic: "Core"
level: intermediate
readTimeMin: 27
tags: [elasticsearch, aggregations, facets, terms-aggregation, cardinality, composite, doc-values]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-19, q-elasticsearch-20]
relatedArticles: [elasticsearch-inverted-index-mapping, elasticsearch-query-dsl, elasticsearch-why-fast, elasticsearch-search-execution, elasticsearch-product-search]
---

Bên trái mọi trang kết quả tìm kiếm là một cột bộ lọc: "Sony (124)", "JBL (58)", "Dưới 1 triệu (312)". Mỗi con số là một phép đếm trên tập kết quả hiện tại, phải tính lại mỗi khi người dùng gõ hay chọn bộ lọc, trong cùng request với kết quả. Trong Elasticsearch, việc đó do **aggregation** đảm nhận, và chính nó biến Elasticsearch thành cả công cụ phân tích: doanh thu theo ngày, số khách hàng khác nhau, phân vị độ trễ. Nhưng aggregation trên một hệ phân tán có những điều không hiển nhiên: `terms` có thể trả số sai một chút, `cardinality` là ước lượng, và một aggregation sai chỗ có thể ngốn hết heap. Bài này giải thích aggregation chạy trên cấu trúc dữ liệu nào, sai số đến từ đâu, và cách làm facet đúng cho trang tìm kiếm.

## 1. Tổng quan: aggregation là gì và tại sao cần

Mục này trả lời: aggregation trả lời loại câu hỏi nào, khác `GROUP BY` ở đâu, và khi nào kết quả là xấp xỉ.

### 1.1 Vấn đề cần giải quyết

Yêu cầu ở **ShopNow**:

- Trang tìm kiếm: facet thương hiệu, danh mục, khoảng giá, đánh giá; người dùng chọn "Sony" thì facet thương hiệu vẫn hiện các thương hiệu khác để chọn thêm (chọn nhiều).
- Dashboard kinh doanh: doanh thu theo ngày (giờ Việt Nam), số khách hàng khác nhau mỗi ngày, top 10 sản phẩm bán chạy theo danh mục.
- Đối soát: xuất số lượng sản phẩm theo từng thương hiệu (hơn 8.000 thương hiệu).

Những gì đã xảy ra: facet thương hiệu biến mất khi người dùng chọn một thương hiệu; số "top 10 thương hiệu" lệch vài đơn vị so với đếm trong database; doanh thu ngày lệch vì cắt theo giờ UTC; một aggregation `terms` với `size: 10000` làm node hết bộ nhớ.

### 1.2 Aggregation là gì

**Aggregation** là phép tổng hợp chạy trên tập document khớp truy vấn, trả về cùng kết quả tìm kiếm trong một request. Ba nhóm:

1. **Bucket**: chia document thành nhóm: `terms` (theo giá trị), `range`, `histogram`, `date_histogram`, `filters`, `composite`, `nested`.
2. **Metric**: tính số trên mỗi nhóm hoặc toàn tập: `sum`, `avg`, `min`, `max`, `stats`, `cardinality`, `percentiles`, `top_hits`.
3. **Pipeline**: tính trên kết quả của aggregation khác: `cumulative_sum`, `derivative`, `bucket_sort`, `bucket_selector`.

Aggregation lồng nhau được: mỗi bucket của `terms` theo danh mục có `sum` doanh thu và `top_hits` sản phẩm.

Hình dung kiểm kê kho: tổ kho chia hàng thành từng kệ theo thương hiệu (bucket), rồi đếm và cộng giá trị mỗi kệ (metric), rồi tính kệ nào tăng so với tuần trước (pipeline). Với nhiều kho ở nhiều tỉnh (shard), mỗi kho kiểm kê riêng rồi gửi báo cáo về tổng công ty để cộng lại.

### 1.3 Dùng để làm gì

- Facet và bộ lọc có số đếm trên trang tìm kiếm.
- Dashboard, báo cáo gần thời gian thực (Kibana dùng aggregation cho mọi biểu đồ).
- Phát hiện bất thường, thống kê log (lỗi theo service theo phút).
- Gợi ý: danh mục phổ biến nhất cho truy vấn.

### 1.4 Khi nào nên và không nên dùng

Nên dùng khi cần số đếm, tổng, phân bố trên dữ liệu đã có trong Elasticsearch, nhanh, và chấp nhận xấp xỉ có kiểm soát ở một số loại. Không nên dùng cho báo cáo tài chính cần chính xác tuyệt đối đến từng đồng và đối soát pháp lý (dùng database hoặc kho dữ liệu), cho join phức tạp giữa nhiều thực thể, hoặc cho phép đếm trên trường `text`.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Query DSL](elasticsearch-query-dsl), [Inverted index và mapping](elasticsearch-inverted-index-mapping).

- **Mục 2**: thuật ngữ.
- **Mục 3**: aggregation chạy trên doc values và global ordinals; thực thi trên nhiều shard; `terms` và sai số; `cardinality` bằng HyperLogLog++; `percentiles`; `date_histogram` và múi giờ; facet với `post_filter`; `composite`; giới hạn bucket và bộ nhớ.
- **Mục 4**: facet chọn nhiều, dashboard doanh thu, khách hàng duy nhất, xuất mọi bucket, top sản phẩm theo danh mục, đọc kết quả trong Java, tăng tốc facet.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Bucket** | Nhóm document | Thương hiệu "sony" |
| **Metric** | Giá trị tính trên nhóm | Tổng doanh thu |
| **Doc values** | Dữ liệu dạng cột document → giá trị | Cột `brand`, `price` |
| **Ordinal** | Số nguyên thay cho giá trị chuỗi trong một segment | "sony" → 412 |
| **Global ordinals** | Ánh xạ ordinal của mọi segment trong shard về chung một dãy | Dựng lại sau refresh |
| **`shard_size`** | Số bucket mỗi shard gửi về cho `terms` | `size × 1,5 + 10` |
| **`doc_count_error_upper_bound`** | Cận trên sai số đếm | 6 |
| **HyperLogLog++** | Thuật toán ước lượng số phần tử khác nhau | `cardinality` |
| **`post_filter`** | Lọc kết quả hits sau khi tính aggregation | Facet chọn nhiều |
| **`after_key`** | Vị trí để lấy trang bucket kế tiếp của `composite` | `{"brand": "jbl"}` |

**Mô hình tư duy:** tìm kiếm dùng inverted index (từ giá trị tìm ra document); aggregation dùng **doc values** (từ document đọc ra giá trị). Truy vấn chọn ra tập document, rồi aggregation **duyệt cột** của tập đó để gom nhóm. Trên nhiều shard, mỗi shard gom phần của mình rồi gửi **bản tóm tắt** về; mọi sai số của aggregation phân tán đến từ việc bản tóm tắt bị cắt bớt.

## 3. Cơ chế hoạt động

Mục này đi từ cấu trúc dữ liệu aggregation đọc, qua cách gộp kết quả nhiều shard, tới các loại aggregation xấp xỉ và facet.

### 3.1 Doc values và global ordinals

Trên mỗi shard, với mỗi document khớp truy vấn, aggregation đọc giá trị từ **doc values** (dạng cột, nén, được ánh xạ bộ nhớ từ đĩa):

1. Trường số và ngày: đọc giá trị trực tiếp, cộng dồn vào bucket hoặc metric.
2. Trường `keyword`: doc values lưu **ordinal** (số thứ tự của giá trị trong từ điển đã sắp xếp của segment) thay vì chuỗi. Đếm theo ordinal (mảng số nguyên) nhanh hơn nhiều so với băm chuỗi.
3. Vì mỗi segment có từ điển riêng, `terms` trên toàn shard cần **global ordinals**: một ánh xạ từ ordinal của từng segment sang một dãy chung của shard. Global ordinals được dựng **lười** ở lần aggregation đầu tiên sau mỗi lần refresh (khi có segment mới), lưu trong heap, chi phí tỉ lệ với số giá trị khác nhau.
4. Đếm xong theo ordinal, chỉ những bucket được trả về mới được đổi ngược ra chuỗi.

Trường `text` không có doc values; aggregation trên nó cần `fielddata` (dựng trong heap từ inverted index, tắt mặc định), và kết quả là đếm theo **term** chứ không theo giá trị: "Tai nghe Sony" thành ba bucket `tai`, `nghe`, `sony`. Đó là lý do facet luôn dùng `keyword`.

Hệ quả thực tế: lần facet đầu tiên sau refresh trên trường có hàng trăm nghìn giá trị khác nhau có thể chậm hơn hẳn (dựng global ordinals); `eager_global_ordinals: true` chuyển chi phí đó sang lúc refresh (mục 4.7).

### 3.2 Thực thi trên nhiều shard

1. Coordinating node gửi request (truy vấn + aggregation) tới một bản của mỗi shard.
2. Mỗi shard chạy truy vấn, với mỗi document khớp, cập nhật cấu trúc aggregation trong bộ nhớ.
3. Mỗi shard trả về **kết quả trung gian**: với `sum` là một số; với `avg` là tổng và số lượng; với `terms` là danh sách bucket đã cắt bớt; với `cardinality` là cấu trúc HLL.
4. Coordinating node **gộp** (reduce): cộng tổng, tính lại trung bình từ tổng và số lượng, hợp các HLL, gộp danh sách bucket.

Với `sum`, `min`, `max`, `avg`, `value_count`: kết quả gộp **chính xác**. Với `terms`, `cardinality`, `percentiles`: có thể **xấp xỉ**, vì kết quả trung gian bị cắt hoặc là bản tóm tắt xác suất.

Đặt `"size": 0` khi chỉ cần aggregation (dashboard): bỏ qua pha fetch, và cho phép **shard request cache** lưu kết quả của shard (mặc định chỉ cache request `size: 0`), được dùng lại tới lần refresh kế tiếp.

### 3.3 `terms` và sai số

`terms` với `size: 10` trên index nhiều shard:

1. Mỗi shard tính số đếm cho mọi giá trị trong phần của nó, nhưng chỉ gửi về **top `shard_size`** (mặc định `size × 1,5 + 10` = 25).
2. Coordinating node cộng các danh sách, lấy top 10.
3. Một thương hiệu đứng thứ 26 ở shard A (không được gửi) nhưng đứng thứ 3 ở shard B sẽ có tổng **thiếu** phần ở shard A; thậm chí một thương hiệu đáng vào top 10 có thể bị loại.

Elasticsearch báo:

- `doc_count_error_upper_bound`: cận trên số đếm có thể bị thiếu cho mọi bucket.
- `sum_other_doc_count`: tổng document không nằm trong các bucket trả về.
- `show_term_doc_count_error: true`: cận sai số cho từng bucket.

```flow
title: Terms aggregation: mỗi shard trả top shard_size, coordinating node gộp và sai số phát sinh
actors: Coordinating node, Shard 0, Shard 1, Kết quả
Coordinating node -> Shard 0: terms brand, size 3 (shard_size = 3×1,5+10 = 14)
Coordinating node -> Shard 1: terms brand, size 3
Shard 0 --> Coordinating node: sony 900, jbl 700, anker 650 ... (14 bucket), baseus đứng thứ 15 với 120: không gửi
Shard 1 --> Coordinating node: baseus 880, sony 860, xiaomi 500 ... (14 bucket)
Coordinating node -> Coordinating node: cộng: sony 1760, baseus 880 (thiếu 120 của shard 0), jbl 700...
Coordinating node --> Kết quả: top 3: sony 1760, baseus 880, jbl 700+ | baseus thật ra là 1000.
Coordinating node --> Kết quả: doc_count_error_upper_bound = 120 | Bằng số đếm nhỏ nhất mỗi shard có thể đã bỏ sót.
note Kết quả: sửa: tăng shard_size, hoặc index một shard, hoặc dùng routing để mỗi giá trị nằm trọn một shard
```

Giảm sai số:

- Tăng `shard_size` (tốn bộ nhớ và mạng hơn, chính xác hơn).
- Index một shard: chính xác tuyệt đối (mọi số đếm trong một shard).
- Sắp theo `_count` giảm dần (mặc định) là trường hợp ít sai nhất; sắp theo `_key` hay theo sub-aggregation (doanh thu) sai nhiều hơn.
- Cần chính xác cho **mọi** bucket: dùng `composite` (mục 3.8), duyệt hết, không cắt.

### 3.4 `cardinality`: đếm giá trị khác nhau bằng HyperLogLog++

Đếm khách hàng khác nhau chính xác trên phân tán cần gửi **toàn bộ** tập id về coordinating node: tốn bộ nhớ tỉ lệ số id. `cardinality` dùng **HyperLogLog++**:

1. Băm mỗi giá trị thành số 64 bit (Elasticsearch dùng MurmurHash3).
2. Với tập nhỏ hơn `precision_threshold` (mặc định 3.000, tối đa 40.000), giữ tập băm tuyến tính: gần như chính xác.
3. Lớn hơn: chuyển sang cấu trúc HLL: chia không gian băm thành nhiều thanh ghi, mỗi thanh ghi nhớ số bit 0 đứng đầu dài nhất từng thấy; độ dài đó ước lượng số phần tử khác nhau (giống tung đồng xu: thấy chuỗi 10 mặt sấp liên tiếp thì có lẽ đã tung khoảng 1.000 lần).
4. HLL của các shard **hợp được** bằng cách lấy max từng thanh ghi: gộp phân tán không mất thêm độ chính xác.

Bộ nhớ khoảng `precision_threshold × 8` byte mỗi bucket, độc lập với số phần tử thật. Sai số thực tế thường dưới vài phần trăm với tập lớn, và gần 0 dưới ngưỡng.

Hệ quả thực tế: "số khách hàng duy nhất hôm nay" trên dashboard là xấp xỉ tốt; đối soát pháp lý cần số chính xác thì làm ở database.

### 3.5 `percentiles`

`percentiles` (p50, p95, p99 độ trễ) dùng **TDigest**: tóm tắt phân phối bằng các cụm, chính xác ở hai đầu (p1, p99) hơn ở giữa; tham số `compression` (mặc định 100) đổi bộ nhớ lấy độ chính xác. Tuỳ chọn `hdr` (HDR Histogram) cho độ chính xác cố định theo số chữ số có nghĩa, tốn bộ nhớ hơn với dải giá trị rộng. Cả hai gộp được giữa các shard.

### 3.6 `date_histogram` và múi giờ

```json
"date_histogram": {
  "field": "paid_at",
  "calendar_interval": "day",
  "time_zone": "Asia/Ho_Chi_Minh",
  "min_doc_count": 0,
  "extended_bounds": { "min": "2026-11-01", "max": "2026-11-30" }
}
```

- `calendar_interval` (`day`, `week`, `month`) tôn trọng lịch (tháng có độ dài khác nhau); `fixed_interval` (`30m`, `12h`) chia đều theo thời lượng.
- `time_zone`: ngày được cắt theo nửa đêm giờ Việt Nam. Ngày lưu là UTC; không có `time_zone`, đơn lúc 2 giờ sáng ngày 15 (giờ Việt Nam) rơi vào ngày 14 (UTC): nguồn gốc của "doanh thu ngày lệch" ở mục 1.1.
- `min_doc_count: 0` kèm `extended_bounds`: hiện cả ngày không có đơn (biểu đồ không bị đứt).

### 3.7 Facet và `post_filter`

Thứ tự áp dụng trong một request: **truy vấn** chọn tập document → **aggregation** chạy trên tập đó → **`post_filter`** lọc thêm danh sách hits trả về (không ảnh hưởng aggregation).

Facet chọn nhiều cần: khi người dùng chọn "Sony", danh sách sản phẩm chỉ có Sony, nhưng facet thương hiệu vẫn đếm mọi thương hiệu (để chọn thêm JBL), còn các facet khác (danh mục, giá) đếm trên tập đã lọc Sony.

Cách làm:

1. Điều kiện của facet đang được chọn (thương hiệu) đặt vào `post_filter`, không vào truy vấn.
2. Facet thương hiệu tính trên tập **chưa** lọc thương hiệu (nhưng đã lọc theo các facet khác).
3. Các facet khác bọc trong aggregation `filter` có điều kiện thương hiệu, để chúng đếm trên tập đã lọc.

```flow
title: Facet chọn nhiều: query lọc chung, aggregation đếm, post_filter áp cho danh sách sau cùng
actors: search-api, Query phase, Aggregations, post_filter
search-api -> Query phase: match "tai nghe" + filter in_stock | Điều kiện chung cho mọi facet.
Query phase --> Aggregations: 3.200 document khớp
Aggregations -> Aggregations: facet brand: đếm trên 3.200 (không lọc brand) | Người dùng vẫn thấy JBL (410), Anker (220)... để chọn thêm.
Aggregations -> Aggregations: facet category, price: bọc trong filter brand = sony, đếm trên tập đã lọc Sony
Query phase -> post_filter: danh sách hits: áp brand = sony
post_filter --> search-api: 420 sản phẩm Sony, trang đầu 24
Aggregations --> search-api: brand: sony 420, jbl 410, anker 220...; category và price theo Sony
note post_filter: post_filter không được cache và không giúp tăng tốc truy vấn: chỉ dùng cho điều kiện của facet chọn nhiều
```

### 3.8 `composite`: duyệt mọi bucket

`terms` không phân trang được (chỉ cắt top). `composite` trả bucket theo thứ tự khoá, từng trang, với `after_key` để lấy trang sau:

1. Mỗi shard trả về `size` bucket đầu tiên theo thứ tự khoá **lớn hơn** `after`.
2. Coordinating node gộp và cắt: vì sắp theo khoá (không theo số đếm), kết quả **chính xác**.
3. Lặp tới khi không còn `after_key`.

Hỗ trợ nhiều nguồn khoá (thương hiệu × danh mục), nguồn là `terms`, `histogram`, `date_histogram`. Phù hợp cho xuất dữ liệu, đối soát, không phù hợp cho "top N theo số đếm".

### 3.9 Giới hạn bucket và bộ nhớ

- `search.max_buckets` (mặc định 65.536 từ Elasticsearch 7.x trở đi) giới hạn tổng số bucket một request được tạo; vượt thì request lỗi.
- **Request circuit breaker** (mặc định 60% heap) chặn request có cấu trúc aggregation quá lớn trước khi node hết bộ nhớ.
- `terms` lồng `terms` lồng `terms` với kích thước lớn nhân số bucket theo cấp số nhân; `collect_mode: breadth_first` giúp cắt sớm khi cấp ngoài chỉ cần top nhỏ.

Hệ quả thực tế: "xuất mọi thương hiệu" bằng `terms` `size: 10000` (sự cố ở mục 1.1) nên viết bằng `composite` phân trang.

## 4. Sử dụng trong thực tế

### 4.1 Facet chọn nhiều cho trang tìm kiếm

Người dùng tìm "tai nghe", đã chọn thương hiệu Sony và JBL, khoảng giá 1–5 triệu:

```http
GET /products/_search
{
  "size": 24,
  "query": { "bool": {
    "must":   [ { "multi_match": { "query": "tai nghe", "fields": ["name^3", "name.folded"] } } ],
    "filter": [ { "term": { "in_stock": true } } ] } },
  "post_filter": { "bool": { "filter": [
    { "terms": { "brand": ["sony", "jbl"] } },
    { "range": { "price": { "gte": 1000000, "lt": 5000000 } } } ] } },
  "aggs": {
    "brand_facet": {
      "filter": { "range": { "price": { "gte": 1000000, "lt": 5000000 } } },
      "aggs": { "brands": { "terms": { "field": "brand", "size": 15 } } } },
    "price_facet": {
      "filter": { "terms": { "brand": ["sony", "jbl"] } },
      "aggs": { "prices": { "range": { "field": "price", "ranges": [
        { "key": "Dưới 1 triệu", "to": 1000000 },
        { "key": "1–5 triệu", "from": 1000000, "to": 5000000 },
        { "key": "Trên 5 triệu", "from": 5000000 } ] } } } },
    "category_facet": {
      "filter": { "bool": { "filter": [
        { "terms": { "brand": ["sony", "jbl"] } },
        { "range": { "price": { "gte": 1000000, "lt": 5000000 } } } ] } },
      "aggs": { "categories": { "terms": { "field": "category", "size": 10 } } } }
  }
}
```

Quy tắc dựng: mỗi facet đếm trên tập đã áp **mọi lựa chọn của facet khác**, trừ lựa chọn của chính nó; danh sách sản phẩm áp **mọi** lựa chọn (qua `post_filter`). Danh mục chưa được chọn nên lọc bởi cả hai facet kia.

Điểm quyết định: phần chung (văn bản, còn hàng) ở truy vấn chính để thu hẹp sớm và được cache; chỉ điều kiện facet nằm ở `post_filter`. Kiểm chứng: tổng số trong `brand_facet` khi chọn tất cả thương hiệu phải bằng `hits.total`.

### 4.2 Dashboard doanh thu theo ngày

Index `orders` (đồng bộ từ database, bài [Đồng bộ database](elasticsearch-sync-database)):

```http
GET /orders/_search
{
  "size": 0,
  "query": { "bool": { "filter": [
    { "term": { "status": "PAID" } },
    { "range": { "paid_at": { "gte": "now-30d/d", "time_zone": "Asia/Ho_Chi_Minh" } } } ] } },
  "aggs": {
    "per_day": {
      "date_histogram": { "field": "paid_at", "calendar_interval": "day",
                          "time_zone": "Asia/Ho_Chi_Minh", "min_doc_count": 0 },
      "aggs": {
        "revenue":      { "sum": { "field": "total" } },
        "buyers":       { "cardinality": { "field": "customer_id", "precision_threshold": 10000 } },
        "revenue_cum":  { "cumulative_sum": { "buckets_path": "revenue" } }
      } }
  }
}
```

Điểm quyết định:

- `size: 0`: không lấy hits; kết quả shard được cache tới lần refresh sau.
- `now-30d/d` với `time_zone`: làm tròn về đầu ngày theo giờ Việt Nam; request trong cùng ngày giống hệt nhau nên dùng được cache.
- `total` lưu dạng `scaled_float` (`scaling_factor: 100`) hoặc `long` theo đồng: `sum` không cộng sai số thực.
- `precision_threshold: 10000`: dưới 10.000 khách mỗi ngày gần như chính xác; trên đó vẫn sai số nhỏ.
- `cumulative_sum` là pipeline: tính trên kết quả `revenue` của từng bucket, sau khi gộp.

Kiểm chứng: so tổng doanh thu 30 ngày với truy vấn trong database (phải khớp chính xác, vì `sum` chính xác); so `buyers` với `COUNT(DISTINCT customer_id)` để biết sai số thực tế của HLL trên dữ liệu ShopNow.

### 4.3 Top sản phẩm bán chạy theo danh mục

```http
GET /order-lines/_search
{
  "size": 0,
  "query": { "range": { "paid_at": { "gte": "now-7d/d" } } },
  "aggs": {
    "by_category": {
      "terms": { "field": "category", "size": 20, "shard_size": 100 },
      "aggs": {
        "by_product": {
          "terms": { "field": "sku", "size": 10, "order": { "qty": "desc" }, "shard_size": 200 },
          "aggs": {
            "qty": { "sum": { "field": "quantity" } },
            "sample": { "top_hits": { "size": 1, "_source": ["name", "image_url"] } } } } } }
  }
}
```

Điểm quyết định: sắp `by_product` theo **sub-aggregation** `qty` (không theo số dòng đơn) là trường hợp dễ sai nhất của `terms` phân tán, nên nâng `shard_size` lên 200; hoặc chạy trên index `order-lines` một shard mỗi tháng. `top_hits` lấy tên và ảnh của một dòng đơn để hiển thị, không cần truy vấn thêm.

### 4.4 Xuất số sản phẩm theo mọi thương hiệu

```http
GET /products/_search
{
  "size": 0,
  "aggs": { "all_brands": { "composite": {
    "size": 1000,
    "sources": [ { "brand": { "terms": { "field": "brand" } } } ] } } }
}
```

Phản hồi có `after_key` (ví dụ `{"brand": "dareu"}`); request tiếp theo thêm `"after": {"brand": "dareu"}`. Code Java lặp:

```java
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.aggregations.CompositeAggregate;
import co.elastic.clients.elasticsearch._types.aggregations.CompositeBucket;
import java.util.HashMap;
import java.util.Map;

Map<String, Long> countAllBrands() throws IOException {
    Map<String, Long> result = new HashMap<>();
    Map<String, FieldValue> after = null;
    do {
        final Map<String, FieldValue> afterKey = after;
        var resp = es.search(s -> s.index("products").size(0)
            .aggregations("all_brands", a -> a.composite(c -> {
                c.size(1000).sources(Map.of("brand", cs -> cs.terms(t -> t.field("brand"))));
                if (afterKey != null) c.after(afterKey);
                return c;
            })), Void.class);
        CompositeAggregate agg = resp.aggregations().get("all_brands").composite();
        for (CompositeBucket b : agg.buckets().array()) {
            result.put(b.key().get("brand").stringValue(), b.docCount());
        }
        after = agg.afterKey().isEmpty() ? null : agg.afterKey();
    } while (after != null);
    return result;
}
```

Điểm quyết định: trang 1.000 bucket cân bằng giữa số request và bộ nhớ mỗi request; kết quả chính xác (không cắt theo số đếm), đúng cho đối soát. Cú pháp builder có thể khác nhẹ giữa các phiên bản Java client.

### 4.5 Phân vị độ trễ từ log

```http
GET /logs-app-*/_search
{
  "size": 0,
  "query": { "bool": { "filter": [
    { "term": { "service": "checkout-api" } },
    { "range": { "@timestamp": { "gte": "now-1h/m" } } } ] } },
  "aggs": { "per_5m": {
    "date_histogram": { "field": "@timestamp", "fixed_interval": "5m" },
    "aggs": { "latency": { "percentiles": { "field": "duration_ms", "percents": [50, 95, 99] } } } } }
}
```

Kết quả là xấp xỉ TDigest, đủ cho cảnh báo và biểu đồ. Không lấy trung bình của các p99 theo từng 5 phút để ra p99 của cả giờ: phân vị không cộng trung bình được; chạy một aggregation trên cả khoảng.

### 4.6 Tăng tốc facet trên trường nhiều giá trị

Facet `brand` có 8.000 giá trị; index refresh mỗi giây vì cập nhật tồn kho liên tục. Mỗi lần có segment mới, request facet đầu tiên phải dựng global ordinals (~150 ms ở ShopNow). Hai thay đổi:

```http
PUT /products/_mapping
{ "properties": { "brand": { "type": "keyword", "normalizer": "lower_folded",
                             "eager_global_ordinals": true } } }

PUT /products/_settings
{ "index.refresh_interval": "5s" }
```

- `eager_global_ordinals: true`: dựng global ordinals ngay khi refresh, trước khi segment mới được mở cho tìm kiếm; người dùng không chịu độ trễ đó, đổi lại refresh tốn hơn một chút.
- `refresh_interval: 5s`: ít lần dựng lại hơn; tồn kho hiển thị trễ tối đa 5 giây, chấp nhận được với trang tìm kiếm.

Kiểm chứng: metric `indices.fielddata` và thời gian refresh trong `_nodes/stats`; p99 của request có facet trước và sau.

### 4.7 Giới hạn rủi ro bộ nhớ

Đặt giới hạn trong API thay vì tin client:

- `size` của `terms` từ người dùng giới hạn tối đa 50.
- Aggregation lồng tối đa hai cấp cho API công khai.
- Dashboard nội bộ chạy trên node phối hợp riêng (coordinating-only) để việc gộp bucket lớn không làm chậm node phục vụ tìm kiếm khách hàng.
- Theo dõi `breakers.request.tripped` trong `_nodes/stats/breaker`: tăng là có request đang chạm giới hạn.

### 4.8 Tổng hợp trước bằng transform cho dashboard nặng

Dashboard "doanh thu theo danh mục theo ngày trong 12 tháng" chạy aggregation trên 80 triệu dòng đơn mỗi lần mở, mất 4–6 giây và tranh tài nguyên với tìm kiếm. Vì dữ liệu cũ không đổi, ShopNow tính trước bằng **transform** (tính năng có sẵn của Elasticsearch): một tác vụ nền đọc index nguồn, gom nhóm, và ghi kết quả vào index đích.

```http
PUT /_transform/revenue-daily-by-category
{
  "source": { "index": "order-lines",
              "query": { "term": { "status": "PAID" } } },
  "dest":   { "index": "revenue-daily-by-category" },
  "frequency": "5m",
  "sync":   { "time": { "field": "paid_at", "delay": "120s" } },
  "pivot": {
    "group_by": {
      "day":      { "date_histogram": { "field": "paid_at", "calendar_interval": "1d",
                                        "time_zone": "Asia/Ho_Chi_Minh" } },
      "category": { "terms": { "field": "category" } } },
    "aggregations": {
      "revenue": { "sum": { "field": "amount" } },
      "orders":  { "value_count": { "field": "order_id" } } } }
}
POST /_transform/revenue-daily-by-category/_start
```

Cơ chế: ở chế độ liên tục (`sync`), mỗi 5 phút transform tìm các document mới theo `paid_at`, xác định những bucket (ngày, danh mục) bị ảnh hưởng, tính lại **chỉ những bucket đó** bằng `composite` aggregation và ghi đè document tương ứng ở index đích (id được sinh từ khoá nhóm, nên ghi lại là idempotent).

Điểm quyết định:

- `delay: 120s`: bỏ qua dữ liệu mới hơn 2 phút để chờ document đến muộn (đồng bộ trễ, refresh); đổi lại dashboard trễ vài phút.
- Index đích chỉ còn khoảng 365 ngày × 300 danh mục ≈ 110.000 document: dashboard truy vấn nó trong vài chục mili giây.
- `value_count` của `order_id` đếm dòng có mã đơn (một đơn nhiều dòng sẽ đếm nhiều lần); số đơn duy nhất cần `cardinality` (xấp xỉ) hoặc tính ở nguồn.
- Thay đổi ở dữ liệu cũ (hoàn tiền một đơn tháng trước) chỉ được phản ánh nếu document đó được ghi lại với `paid_at` nằm trong cửa sổ đồng bộ; với nghiệp vụ có điều chỉnh lùi ngày, chạy lại transform cho khoảng bị ảnh hưởng hoặc tính ở kho dữ liệu.

Kiểm chứng: `GET /_transform/revenue-daily-by-category/_stats` cho số document đã xử lý, thời gian lần chạy cuối, và trạng thái lỗi; đối chiếu tổng của một ngày giữa index đích và aggregation trực tiếp trên nguồn.

## 5. Bẫy thường gặp và sự cố

### 5.1 Facet biến mất khi chọn

- **Triệu chứng:** chọn "Sony", facet thương hiệu chỉ còn "Sony (420)".
- **Nguyên nhân gốc:** điều kiện thương hiệu nằm trong truy vấn chính; aggregation chạy trên tập đã lọc.
- **Khắc phục ngay:** chuyển điều kiện facet sang `post_filter` và filter aggregation (mục 4.1).
- **Phòng ngừa:** thư viện dựng truy vấn facet dùng chung, có test.

### 5.2 Số top không khớp database

- **Triệu chứng:** top 10 thương hiệu bán chạy lệch vài trăm đơn so với báo cáo database; thứ hạng 9–10 đổi chỗ.
- **Nguyên nhân gốc:** `terms` cắt `shard_size` mỗi shard; sắp theo sub-aggregation.
- **Khắc phục ngay:** tăng `shard_size`, hiển thị kèm cận sai số cho dashboard nội bộ.
- **Phòng ngừa:** báo cáo cần chính xác dùng `composite` hoặc database; index phân tích nhỏ dùng một shard.

### 5.3 Doanh thu ngày lệch múi giờ

- **Triệu chứng:** doanh thu "ngày 15" trên dashboard thấp hơn báo cáo kế toán, "ngày 14" cao hơn.
- **Nguyên nhân gốc:** `date_histogram` không có `time_zone`, cắt ngày theo UTC.
- **Khắc phục ngay:** thêm `time_zone: Asia/Ho_Chi_Minh` cả ở `range` và `date_histogram`.
- **Phòng ngừa:** quy ước múi giờ trong thư viện truy vấn báo cáo.

### 5.4 `terms` cỡ lớn làm node hết bộ nhớ

- **Triệu chứng:** API xuất thương hiệu làm request circuit breaker kêu; có lúc node GC dài, rời cluster.
- **Nguyên nhân gốc:** `terms` `size: 10000` lồng `terms` theo danh mục.
- **Khắc phục ngay:** giới hạn `size` ở API.
- **Phòng ngừa:** `composite` cho xuất dữ liệu; giới hạn số bucket và độ sâu lồng.

### 5.5 Aggregation trên trường `text` bằng fielddata

- **Triệu chứng:** ai đó bật `fielddata: true` trên `name` để làm "từ khoá phổ biến"; heap tăng vọt, kết quả là các âm tiết rời rạc.
- **Nguyên nhân gốc:** fielddata dựng trong heap toàn bộ term của trường cho mọi document.
- **Khắc phục ngay:** tắt fielddata, xoá cache fielddata.
- **Phòng ngừa:** đếm trên `keyword`; phân tích từ khoá tìm kiếm dùng log truy vấn, không dùng tên sản phẩm.

:::pitfall Cộng `cardinality` của từng ngày để ra số khách cả tháng
Khách mua ba ngày khác nhau bị đếm ba lần. `cardinality` không cộng được giữa các bucket; muốn số khách duy nhất cả tháng, chạy một `cardinality` trên cả khoảng tháng (HLL gộp được giữa shard, không gộp được bằng phép cộng số).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Aggregation | Chính xác | Bộ nhớ | Dùng khi |
|---|---|---|---|
| `sum`, `avg`, `min`, `max` | Chính xác | Rất ít | Mọi lúc |
| `terms` (top N) | Xấp xỉ trên nhiều shard | `shard_size` × shard | Facet, top N |
| `composite` | Chính xác | Theo trang | Duyệt hết, xuất, đối soát |
| `cardinality` | Xấp xỉ (gần đúng dưới ngưỡng) | Cố định theo ngưỡng | Đếm duy nhất trên tập lớn |
| `percentiles` (TDigest) | Xấp xỉ | Nhỏ | Độ trễ, phân phối |
| `top_hits` | Chính xác | Theo số hits | Ví dụ đại diện cho bucket |

| Nơi tính | Ưu điểm | Nhược điểm |
|---|---|---|
| Elasticsearch | Nhanh, cùng request với tìm kiếm, gần thời gian thực | Xấp xỉ một số loại, không join |
| Database | Chính xác, join | Chậm trên dữ liệu lớn, tải lên nguồn sự thật |
| Kho dữ liệu (ClickHouse, BigQuery) | Phân tích lớn, chính xác | Trễ hơn, thêm hệ thống |

## 7. Góc phỏng vấn

:::interview "Aggregation hoạt động thế nào? terms aggregation có chính xác tuyệt đối không?"
Truy vấn chọn tập document, aggregation duyệt doc values (dạng cột) của tập đó trên từng shard; trường `keyword` dùng ordinal và global ordinals (dựng lười sau refresh) để đếm bằng số nguyên. Mỗi shard trả kết quả trung gian, coordinating node gộp: `sum`, `avg`, `min`, `max` chính xác. `terms` không chính xác tuyệt đối trên nhiều shard: mỗi shard chỉ gửi top `shard_size` (mặc định size × 1,5 + 10), giá trị nằm ngoài top ở một shard bị thiếu phần đếm; Elasticsearch báo `doc_count_error_upper_bound`. Giảm sai số bằng tăng `shard_size`, một shard, sắp theo `_count`; cần chính xác mọi bucket thì dùng `composite`.
:::

:::interview "Làm facet cho trang tìm kiếm thế nào? cardinality và composite dùng khi nào?"
Facet là aggregation `terms`, `range` trên trường `keyword`/số, chạy cùng request tìm kiếm. Facet chọn nhiều: điều kiện chung trong truy vấn, điều kiện của các facet đưa vào `post_filter` (chỉ lọc hits), mỗi facet bọc trong `filter` aggregation áp lựa chọn của các facet khác trừ chính nó, để người dùng vẫn thấy lựa chọn khác. `cardinality` ước lượng số giá trị khác nhau bằng HyperLogLog++, bộ nhớ cố định theo `precision_threshold`, gộp được giữa shard, gần chính xác dưới ngưỡng; không cộng được giữa bucket. `composite` phân trang qua mọi bucket theo thứ tự khoá với `after_key`, chính xác, dùng cho xuất dữ liệu và đối soát thay vì `terms` cỡ lớn.
:::

## Key takeaways

- Tìm kiếm dùng inverted index; aggregation dùng doc values và ordinal, nên facet luôn trên `keyword` hoặc số.
- `sum`, `avg`, `min`, `max` chính xác; `terms` trên nhiều shard xấp xỉ do `shard_size`; `cardinality` và `percentiles` là thuật toán xấp xỉ có kiểm soát.
- Facet chọn nhiều: `post_filter` cho danh sách, filter aggregation cho từng facet trừ lựa chọn của chính nó.
- `date_histogram` luôn có `time_zone`; `size: 0` cho dashboard để dùng shard request cache.
- Duyệt hết bucket bằng `composite`, không bằng `terms` cỡ lớn; giới hạn kích thước và độ sâu aggregation ở API.
