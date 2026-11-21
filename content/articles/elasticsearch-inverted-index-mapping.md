---
id: art-elasticsearch-inverted-index-mapping
slug: elasticsearch-inverted-index-mapping
title: "Inverted index và mapping trong Elasticsearch: text, keyword, doc values"
summary: "Document được lưu thành gì: inverted index với term dictionary và postings, doc values dạng cột, _source; mapping text và keyword, multi-field, kiểu số và ngày, dynamic mapping và vì sao nên khai báo tường minh."
topic: elasticsearch
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [elasticsearch, inverted-index, mapping, text, keyword, doc-values, source]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-01, q-elasticsearch-09, q-elasticsearch-10]
relatedArticles: [elasticsearch-fundamentals, elasticsearch-crud-search-basics, elasticsearch-analyzers, elasticsearch-why-fast, elasticsearch-data-modeling, elasticsearch-aggregations, elasticsearch-write-path-nrt]
---

Khi bạn gửi một document JSON vào Elasticsearch, nó không được cất nguyên như một dòng trong bảng. Mỗi trường được tách ra và lưu vào **một hoặc nhiều cấu trúc khác nhau**, mỗi cấu trúc phục vụ một loại câu hỏi: inverted index để tìm "document nào chứa từ này", doc values để sắp xếp và đếm, `_source` để trả lại nguyên văn. Mapping là bản khai báo trường nào đi vào cấu trúc nào và được biến đổi ra sao. Hiểu điều này trả lời được hầu hết các câu hỏi khó hiểu của người mới: vì sao `term` không tìm ra chữ có trong document, vì sao không sắp xếp được theo tên sản phẩm, vì sao index to gấp đôi dữ liệu gốc.

## 1. Tổng quan: inverted index và mapping là gì, tại sao cần

Mục này trả lời: Elasticsearch biến một document thành những gì trên đĩa, và mapping điều khiển việc đó thế nào.

### 1.1 Vấn đề cần giải quyết

Những thắc mắc của đội **ShopNow** trong tuần đầu dùng Elasticsearch:

- `{"term": {"name": "Tai nghe"}}` không trả về sản phẩm nào, dù tên sản phẩm đúng là "Tai nghe Sony".
- Sắp xếp theo `name` báo lỗi "Text fields are not optimised for operations that require per-document field data".
- Lọc `brand = "sony"` không ra, `brand = "Sony"` thì ra.
- Index `products` chiếm 9 GB trong khi dữ liệu JSON gốc chỉ 4 GB.
- Sau vài tháng, mapping có 3.000 trường do thuộc tính sản phẩm tự sinh, việc ghi bắt đầu lỗi.

### 1.2 Inverted index và mapping là gì

**Inverted index** là cấu trúc ánh xạ từ **term** (một đơn vị đã chuẩn hoá, như `tai`, `sony`) tới **postings list**: danh sách document chứa term đó, kèm tần suất và vị trí. Mỗi trường được đánh chỉ mục có inverted index riêng.

**Mapping** là lược đồ của index: mỗi trường có kiểu gì (`text`, `keyword`, `long`, `date`...), có được đánh chỉ mục không, dùng analyzer nào, có lưu doc values không.

Hình dung một thư viện. **Mục lục chủ đề** (inverted index) cho biết sách nào nói về "vũ trụ". **Phiếu thông tin xếp theo cột** (doc values) cho biết năm xuất bản của mọi cuốn, để xếp sách theo năm hay đếm số sách mỗi năm. **Bản thân cuốn sách** (`_source`) để đưa cho người đọc. Một cuốn sách mới vào thư viện được ghi vào cả ba nơi, theo quy tắc trong sổ tay thủ thư (mapping).

### 1.3 Dùng để làm gì

- **Tìm toàn văn** trên trường `text`: tên, mô tả sản phẩm.
- **Lọc chính xác, đếm, sắp xếp** trên `keyword`, số, ngày: thương hiệu, danh mục, giá.
- **Trả kết quả** từ `_source`.
- **Kiểm soát dung lượng và hiệu năng**: tắt cấu trúc không dùng tới.

### 1.4 Khi nào cần quan tâm

Ngay từ ngày đầu: mapping quyết định truy vấn nào làm được và đổi kiểu một trường đã có dữ liệu cần tạo index mới. Để Elasticsearch tự đoán (dynamic mapping) chỉ hợp khi thử nghiệm hoặc với dữ liệu log có cấu trúc ổn định và đã có template.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Elasticsearch nhập môn](elasticsearch-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: inverted index chi tiết; phân tích lúc ghi và lúc tìm; `text` và `keyword`; một document được lưu thành những gì; số, ngày và địa lý; multi-field; dynamic mapping.
- **Mục 4**: xem term bằng `_analyze`, mapping cho `products`, `term` và `match`, dynamic template cho thuộc tính, tiết kiệm dung lượng, kiểu cho mã định danh, đọc mapping hiện tại.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Term** | Đơn vị đã chuẩn hoá trong chỉ mục | `tai`, `sony`, `Sony` (keyword) |
| **Term dictionary** | Danh sách term đã sắp xếp của một trường | `bluetooth, chống, nghe, sony, tai` |
| **Postings list** | Document chứa term, kèm tần suất, vị trí | `tai → [1 (pos 0), 3 (pos 0)]` |
| **`text`** | Trường được phân tích thành nhiều term | `name`, `description` |
| **`keyword`** | Trường được lưu nguyên giá trị như một term | `brand`, `sku` |
| **Doc values** | Lưu trữ dạng cột theo document, dùng sort/aggregation | Cột `price` |
| **`_source`** | JSON gốc, nén, trả về khi tìm | Toàn bộ document |
| **Multi-field** | Một trường nguồn đánh chỉ mục nhiều cách | `name` (text) và `name.keyword` |
| **Normalizer** | Chuẩn hoá cho `keyword` (thường chữ thường, gấp dấu) | `sony` cho "Sony" |
| **Dynamic mapping** | Elasticsearch tự thêm trường mới theo dữ liệu | Chuỗi → `text` + `keyword` |

**Mô hình tư duy:** mỗi trường có thể có **ba bản**: một bản đã băm nhỏ để tra cứu (inverted index), một bản xếp theo cột để sắp xếp và đếm (doc values), và bản gốc nằm trong `_source`. Mapping chọn bản nào được tạo. Một truy vấn chỉ làm được những gì bản tương ứng cho phép: không thể sắp xếp theo một trường không có doc values, không thể tìm toàn văn trên một trường không phân tích.

## 3. Cơ chế hoạt động

Mục này đi theo một document từ JSON tới các cấu trúc trên đĩa, rồi theo một truy vấn đi ngược lại.

### 3.1 Inverted index chi tiết

Với mỗi trường được đánh chỉ mục, Lucene giữ:

1. **Term dictionary**: mọi term khác nhau của trường, **đã sắp xếp**. Sắp xếp cho phép tra nhị phân, duyệt theo tiền tố (prefix), và nén tốt (các term gần nhau chung tiền tố).
2. **Term index**: một chỉ mục nhỏ nằm trong bộ nhớ trỏ vào term dictionary (Lucene dùng FST, bài [Vì sao Elasticsearch nhanh](elasticsearch-why-fast)), để không phải đọc cả từ điển từ đĩa.
3. **Postings** cho mỗi term: danh sách **id document** (số nguyên nội bộ của Lucene, tăng dần), và tuỳ `index_options`:
   - `docs`: chỉ id (đủ cho lọc).
   - `freqs`: thêm số lần xuất hiện (cần cho chấm điểm).
   - `positions`: thêm vị trí (cần cho tìm cụm từ `match_phrase`). Mặc định của `text`.
   - `offsets`: thêm vị trí ký tự (giúp highlight nhanh).
4. **Norms**: một byte mỗi document cho mỗi trường `text`, mã hoá độ dài trường, dùng trong chấm điểm (trường ngắn khớp thì điểm cao hơn).

Hệ quả thực tế: inverted index trả lời cực nhanh "document nào có term X", nhưng **không** trả lời được "document 7 có giá trị gì ở trường này" (phải lật ngược cả chỉ mục). Câu hỏi thứ hai cần cấu trúc khác: doc values (mục 3.4).

### 3.2 Phân tích lúc ghi và lúc tìm

Trường `text` đi qua **analyzer** (mặc định `standard`):

1. Tách từ theo quy tắc Unicode (UAX #29): "Tai nghe Sony WH-1000XM5" → `Tai`, `nghe`, `Sony`, `WH`, `1000XM5`.
2. Chuyển chữ thường: `tai`, `nghe`, `sony`, `wh`, `1000xm5`.

Truy vấn `match` trên trường đó đi qua **cùng analyzer** (trừ khi khai báo `search_analyzer` khác), nên "TAI NGHE" thành `tai`, `nghe` và khớp. Truy vấn `term` **không** phân tích: nó tìm đúng chuỗi bạn đưa vào như một term.

Analyzer `standard` không gấp dấu tiếng Việt: "chống" và "chong" là hai term khác nhau. Cấu hình analyzer cho tiếng Việt, đồng nghĩa và autocomplete ở bài [Analyzer](elasticsearch-analyzers).

Hệ quả thực tế: mọi câu hỏi "vì sao không khớp" đều trả lời bằng cách so **term lúc ghi** với **term lúc tìm**. Công cụ để xem là `_analyze` (mục 4.1).

### 3.3 `text` và `keyword`

| | `text` | `keyword` |
|---|---|---|
| Lưu vào inverted index | Nhiều term sau phân tích | Đúng một term, nguyên giá trị (sau normalizer nếu có) |
| Tìm toàn văn (`match`) | Có | Khớp cả chuỗi |
| Lọc chính xác (`term`) | Gần như vô dụng | Có |
| Sắp xếp, aggregation | Không (không có doc values) | Có (doc values mặc định) |
| Dùng cho | Tên, mô tả, nội dung | Mã, thương hiệu, trạng thái, tag, email |

Hai tham số của `keyword`:

- `ignore_above` (dynamic mapping đặt 256): chuỗi dài hơn không được đánh chỉ mục (vẫn có trong `_source`).
- `normalizer`: chuẩn hoá trước khi lưu term, ví dụ chữ thường và gấp dấu để `brand: "SONY"` khớp `Sony`. Normalizer chỉ được dùng các bộ lọc hoạt động trên từng ký tự, không tách từ.

Hệ quả thực tế: nhiều trường cần **cả hai** cách: tìm toàn văn trên tên sản phẩm nhưng cũng sắp xếp theo tên. Đó là multi-field (mục 3.6).

### 3.4 Một document được lưu thành những gì

Với mapping ở mục 4.2, document SKU-1001 đi vào các cấu trúc sau (mỗi shard là một index Lucene; dữ liệu nằm trong **segment**, bài [Đường ghi](elasticsearch-write-path-nrt)):

| Cấu trúc | Trường | Phục vụ |
|---|---|---|
| Inverted index | `name` (nhiều term), `brand`, `category`, `sku` (một term) | `match`, `term`, `terms`, `prefix` |
| Points (BKD tree) | `price`, `rating`, `created_at` | `range`, lọc số và ngày |
| Doc values (cột) | `brand`, `category`, `price`, `rating`, `created_at`, `in_stock` | Sort, aggregation, script, `fields` |
| Norms | `name` | Chấm điểm theo độ dài |
| Stored fields | `_source`, `_id` | Trả kết quả, reindex, update |

```flow
title: Đánh chỉ mục một document: mỗi trường đi vào cấu trúc phù hợp
actors: Document SKU-1001, Analyzer, Inverted index, Doc values
Document SKU-1001 -> Analyzer: name = "Tai nghe Sony WH-1000XM5 chống ồn" | Trường text đi qua analyzer.
Analyzer --> Document SKU-1001: term tai, nghe, sony, wh, 1000xm5, chống, ồn kèm vị trí 0..6
Document SKU-1001 -> Inverted index: thêm doc vào postings của 7 term trường name | Kèm tần suất và vị trí để chấm điểm và tìm cụm từ.
Document SKU-1001 -> Inverted index: brand = "Sony": một term nguyên vẹn | keyword không tách từ.
Document SKU-1001 -> Doc values: brand = Sony, price = 7990000, rating = 4.7 | Lưu theo cột để sort và aggregation.
Document SKU-1001 -> Doc values: price cũng vào BKD tree cho range | Số không đi qua inverted index dạng term.
Document SKU-1001 -> Document SKU-1001: _source: JSON gốc được nén và lưu | Dùng để trả kết quả, không dùng để tìm.
note Inverted index: tất cả nằm trong bộ đệm, thành segment tìm được sau lần refresh kế tiếp
```

Mỗi cấu trúc tốn chỗ, nên index thường lớn hơn dữ liệu gốc (sự cố 9 GB ở mục 1.1), hoặc nhỏ hơn nếu dữ liệu lặp nhiều và nén tốt. Mapping cho phép tắt từng phần:

- `"index": false`: không tạo inverted index (không tìm, không lọc được theo trường; vẫn sort được nếu còn doc values).
- `"doc_values": false`: không sort, không aggregation; tiết kiệm đĩa cho trường chỉ dùng để lọc.
- `"enabled": false` (cho object): không phân tích gì cả, chỉ nằm trong `_source`.
- `_source` có thể tắt hoặc dùng **synthetic source** (dựng lại `_source` từ doc values, có ở các bản 8.x cho một số loại index, nhất là log) để tiết kiệm đĩa; cái giá là mất khả năng reindex và update từ chính index đó nếu tắt hẳn.

Hệ quả thực tế: lỗi "Text fields are not optimised..." khi sort theo `name` là vì trường `text` **không có doc values** (thay thế cũ là `fielddata`, tắt mặc định vì nạp vào heap rất tốn).

### 3.5 Số, ngày, địa lý và mã định danh

Từ Elasticsearch 5 (Lucene 6), số, ngày, IP, toạ độ được lưu bằng **points** trong cấu trúc **BKD tree** (cây chia không gian theo nhiều chiều), tối ưu cho truy vấn **khoảng**: `price` từ 1 tới 3 triệu, `created_at` trong 7 ngày qua. `date` được lưu dưới dạng số mili giây UTC (hoặc nano giây với `date_nanos`).

Với **mã định danh** như `sku`, `order_id`, `customer_id`: dù trông như số, Elastic khuyến nghị dùng `keyword` nếu bạn chỉ tra chính xác (`term`) mà không bao giờ truy vấn khoảng, vì tra term trong inverted index nhanh hơn tra điểm trong BKD cho trường hợp đó.

Hệ quả thực tế: chọn kiểu theo **cách truy vấn**, không theo hình thức dữ liệu. `price` là `long` (lọc khoảng, sort); `zip_code` là `keyword` (lọc chính xác, có số 0 đầu).

### 3.6 Multi-field

Một trường nguồn có thể được đánh chỉ mục nhiều cách bằng `fields`:

```json
"name": {
  "type": "text",
  "fields": {
    "keyword": { "type": "keyword", "ignore_above": 256 },
    "folded":  { "type": "text", "analyzer": "vi_folded" }
  }
}
```

Document chỉ gửi `name` một lần; Elasticsearch tạo ba bản: `name` (tìm toàn văn), `name.keyword` (sort, aggregation, khớp chính xác), `name.folded` (tìm không dấu). Truy vấn chọn bản phù hợp theo tên trường.

Hệ quả thực tế: multi-field là cách rẻ nhất để phục vụ nhiều kiểu truy vấn trên cùng dữ liệu; mỗi bản thêm vào tốn thêm đĩa và thời gian ghi, nên chỉ thêm bản thật sự được dùng.

### 3.7 Dynamic mapping

Khi một document có trường chưa có trong mapping, hành vi phụ thuộc `dynamic`:

- `true` (mặc định): tự thêm trường. Chuỗi → `text` + `keyword` (`ignore_above: 256`); số nguyên → `long`; số thực → `float`; `true/false` → `boolean`; chuỗi dạng ngày → `date` (nếu khớp định dạng); object → `object`.
- `runtime`: trường mới thành **runtime field**, không đánh chỉ mục, tính lúc truy vấn từ `_source`.
- `false`: bỏ qua trường mới (vẫn nằm trong `_source`, không tìm được).
- `strict`: từ chối document.

Nguy cơ của `true`:

1. **Đoán sai kiểu vĩnh viễn**: document đầu tiên có `"price": "7990000"` làm `price` thành `text`; kiểu đã gán không đổi được.
2. **Mapping explosion**: mỗi khoá mới (thuộc tính sản phẩm, header HTTP trong log) thành một trường; vượt `index.mapping.total_fields.limit` (mặc định 1.000) thì ghi lỗi, và trước đó cluster state phình to làm master chậm (bài [Mô hình hoá dữ liệu](elasticsearch-data-modeling)).
3. **Tốn gấp đôi** cho mỗi chuỗi (`text` + `keyword`) dù chỉ cần một.

**Dynamic template** giữ sự tiện lợi mà có kiểm soát: quy tắc "trường khớp mẫu này thì dùng kiểu này" (mục 4.4).

## 4. Sử dụng trong thực tế

### 4.1 Xem term bằng `_analyze`

```http
POST /_analyze
{ "analyzer": "standard", "text": "Tai nghe Sony WH-1000XM5 chống ồn" }
```

```json
{ "tokens": [
  { "token": "tai",     "position": 0 },
  { "token": "nghe",    "position": 1 },
  { "token": "sony",    "position": 2 },
  { "token": "wh",      "position": 3 },
  { "token": "1000xm5", "position": 4 },
  { "token": "chống",   "position": 5 },
  { "token": "ồn",      "position": 6 } ] }
```

Xem cách một trường cụ thể của index phân tích (dùng đúng analyzer trong mapping):

```http
POST /products/_analyze
{ "field": "name", "text": "TAI NGHE chong on" }
```

Kết quả `tai`, `nghe`, `chong`, `on`: "chong" không khớp "chống" với analyzer `standard`. Đây là bước đầu tiên của mọi cuộc điều tra "tìm không ra".

### 4.2 Mapping cho `products`

```http
PUT /products-v1
{
  "settings": {
    "analysis": {
      "normalizer": {
        "lower_folded": { "type": "custom", "filter": ["lowercase", "asciifolding"] }
      }
    }
  },
  "mappings": {
    "dynamic": "strict",
    "properties": {
      "sku":         { "type": "keyword" },
      "name":        { "type": "text",
                       "fields": { "keyword": { "type": "keyword", "ignore_above": 256 } } },
      "description": { "type": "text" },
      "brand":       { "type": "keyword", "normalizer": "lower_folded" },
      "category":    { "type": "keyword" },
      "price":       { "type": "long" },
      "rating":      { "type": "half_float" },
      "in_stock":    { "type": "boolean" },
      "created_at":  { "type": "date" },
      "image_url":   { "type": "keyword", "index": false, "doc_values": false },
      "attributes":  { "type": "flattened" }
    }
  }
}
```

Từng quyết định:

- `sku` là `keyword`: chỉ tra chính xác.
- `name` có `name.keyword`: tìm toàn văn trên `name`, sắp xếp A-Z trên `name.keyword`.
- `description` chỉ `text`: không ai sắp xếp theo mô tả.
- `brand` có normalizer chữ thường và gấp dấu: lọc "sony", "SONY", "Sony" đều khớp (sự cố ở mục 1.1). Lưu ý: giá trị trả về trong aggregation cũng là dạng đã chuẩn hoá (`sony`), lấy tên hiển thị từ nguồn khác hoặc thêm multi-field không normalizer.
- `rating` là `half_float`: đủ chính xác cho điểm 0–5, nhỏ hơn `float`.
- `image_url` không đánh chỉ mục, không doc values: chỉ để trả về, không tốn chỉ mục.
- `attributes` là `flattened`: các thuộc tính tuỳ ý (màu, kích thước, dung lượng pin) thành **một** trường, không làm nổ mapping (đánh đổi: mọi giá trị được coi như `keyword`).
- Tên index có hậu tố `-v1` và ứng dụng truy cập qua alias `products` (bài [Mô hình hoá dữ liệu](elasticsearch-data-modeling)), để lần đổi mapping sau không gián đoạn.

### 4.3 `term` và `match` trên cùng dữ liệu

```http
GET /products/_search
{ "query": { "term": { "name": "Tai nghe" } } }          # 0 kết quả

GET /products/_search
{ "query": { "match": { "name": "Tai nghe" } } }         # có kết quả

GET /products/_search
{ "query": { "term": { "name.keyword": "Tai nghe Sony WH-1000XM5 chống ồn" } } }   # khớp đúng một
```

Giải thích:

- `term` trên `name` tìm term `Tai nghe` (có chữ hoa và khoảng trắng); chỉ mục chỉ có `tai`, `nghe`: không khớp.
- `match` phân tích truy vấn thành `tai`, `nghe` rồi tìm: khớp.
- `term` trên `name.keyword` tìm nguyên chuỗi đã lưu: khớp đúng tên đầy đủ.

Quy tắc nhớ: `term`/`terms`/`range` cho trường `keyword`, số, ngày, boolean; `match` và các truy vấn full-text cho trường `text`.

### 4.4 Dynamic template cho log ứng dụng

Log của các service ShopNow có nhiều trường tự do trong `labels`. Thay vì để mọi chuỗi thành `text` + `keyword`, dùng template:

```http
PUT /_index_template/app-logs
{
  "index_patterns": ["logs-app-*"],
  "template": {
    "mappings": {
      "dynamic_templates": [
        { "labels_as_keyword": {
            "path_match": "labels.*",
            "mapping": { "type": "keyword", "ignore_above": 512 } } },
        { "strings_as_keyword": {
            "match_mapping_type": "string",
            "mapping": { "type": "keyword", "ignore_above": 1024 } } }
      ],
      "properties": {
        "@timestamp": { "type": "date" },
        "message":    { "type": "text" },
        "level":      { "type": "keyword" },
        "service":    { "type": "keyword" },
        "trace_id":   { "type": "keyword" }
      }
    },
    "settings": { "index.mapping.total_fields.limit": 2000 }
  }
}
```

Điểm quyết định: chỉ `message` là `text` (tìm toàn văn trong log); mọi chuỗi khác là `keyword` (lọc và đếm theo service, level, label), tiết kiệm khoảng một nửa dung lượng so với mặc định. Giới hạn số trường nâng lên có chủ đích, kèm cảnh báo khi gần chạm.

### 4.5 Tiết kiệm dung lượng: đo trước, tắt sau

API phân tích dung lượng theo trường (tốn tài nguyên, chạy trên bản sao hoặc giờ thấp điểm):

```http
POST /products-v1/_disk_usage?run_expensive_tasks=true
```

Kết quả cho từng trường: dung lượng inverted index, doc values, points, norms, stored fields. Ở ShopNow, `description` chiếm 38% (inverted index với positions) và `_source` chiếm 30%. Các thay đổi đã làm ở bản `products-v2`:

- `description` đặt `"index_options": "freqs"`: bỏ positions (không ai tìm cụm từ trong mô tả), giảm ~40% kích thước trường này.
- `"norms": false` cho các trường `text` không cần chấm điểm theo độ dài.
- `"index.codec": "best_compression"` cho stored fields: `_source` nhỏ hơn, đọc kết quả chậm hơn một chút.

Mọi thay đổi trên cần index mới và reindex; đo lại bằng `_disk_usage` sau khi chuyển.

### 4.6 Đọc mapping và trường hiện có

```http
GET /products/_mapping
GET /products/_mapping/field/name*
GET /products/_field_caps?fields=price,brand,name*
```

`_field_caps` cho biết trường nào `searchable`, `aggregatable` trên toàn bộ các index khớp mẫu (hữu ích khi nhiều index phiên bản khác nhau cùng sau một alias); trường có kiểu khác nhau giữa các index là dấu hiệu sắp có lỗi truy vấn. Cùng với `_analyze`, đây là bộ công cụ trả lời mọi câu hỏi "trường này đang được lưu thế nào".

### 4.7 Theo dõi một truy vấn đi qua các cấu trúc

Để gắn các mảnh lại với nhau, theo dõi truy vấn của trang tìm kiếm: tìm "tai nghe" trong `name`, chỉ thương hiệu Sony, sắp xếp theo giá tăng dần.

```http
GET /products/_search
{
  "query": { "bool": {
    "must":   [ { "match": { "name": "tai nghe" } } ],
    "filter": [ { "term":  { "brand": "sony" } } ] } },
  "sort": [ { "price": "asc" } ],
  "size": 10
}
```

```flow
title: Tìm "tai nghe" lọc Sony sắp theo giá: mỗi bước dùng một cấu trúc
actors: search-api, Analyzer, Inverted index, Doc values
search-api -> Analyzer: match name "tai nghe" | Cùng analyzer với lúc ghi trường name.
Analyzer --> search-api: term tai, nghe
search-api -> Inverted index: tra term tai và nghe trong từ điển của name | Tra nhị phân trên từ điển đã sắp xếp, qua term index trong bộ nhớ.
Inverted index --> search-api: postings tai = [1, 3, 9, ...], nghe = [1, 3, 9, ...]
search-api -> Inverted index: term brand = sony (normalizer đã chuẩn hoá lúc ghi) | keyword: đúng một term, không phân tích.
Inverted index --> search-api: postings sony = [1, 2, 9, ...]
search-api -> search-api: giao các danh sách: document 1 và 9 | Chỉ duyệt document khớp, không đọc document khác.
search-api -> Doc values: đọc cột price của document 1 và 9 | Sắp xếp cần giá trị theo document: inverted index không trả lời được.
Doc values --> search-api: 7990000, 2490000
search-api -> search-api: sắp xếp, lấy top 10, rồi đọc _source của chúng để trả về
```

Chú ý những gì **không** xảy ra: không document nào bị đọc toàn bộ để so khớp chuỗi, và `_source` chỉ được đọc cho 10 kết quả cuối cùng. Nếu `price` thiếu doc values (`"doc_values": false`), bước sắp xếp thất bại; nếu `brand` là `text` với analyzer `standard`, bước lọc vẫn chạy nhưng "Sony Music" cũng khớp `sony`. Mỗi lỗi mapping hiện ra ở đúng một bước trong chuỗi này.

Cách kiểm chứng: thêm `"profile": true` vào request để xem thời gian từng thành phần (truy vấn term, giao danh sách, thu thập kết quả, sắp xếp) trên từng shard; bài [Thực thi truy vấn](elasticsearch-search-execution) đọc kết quả profile chi tiết hơn.

## 5. Bẫy thường gặp và sự cố

### 5.1 `term` trên trường `text`

- **Triệu chứng:** bộ lọc danh mục trả 0 kết quả với `{"term": {"category": "Tai nghe"}}`.
- **Nguyên nhân gốc:** `category` do dynamic mapping tạo thành `text`; `term` không phân tích nên tìm `Tai nghe` nguyên chuỗi, chỉ mục chỉ có `tai`, `nghe`.
- **Khắc phục ngay:** dùng `category.keyword` cho lọc.
- **Phòng ngừa:** mapping tường minh; `keyword` cho trường dùng để lọc.

### 5.2 Sắp xếp hoặc đếm trên trường `text`

- **Triệu chứng:** lỗi "Text fields are not optimised for operations that require per-document field data"; ai đó bật `fielddata: true` để "sửa", heap tăng vọt, circuit breaker kêu.
- **Nguyên nhân gốc:** `text` không có doc values; `fielddata` dựng cấu trúc tương tự trong heap từ inverted index.
- **Khắc phục ngay:** tắt `fielddata`, dùng multi-field `keyword`.
- **Phòng ngừa:** khai báo `name.keyword` từ đầu cho trường cần sort.

### 5.3 Dynamic mapping đoán sai kiểu

- **Triệu chứng:** sau khi index mới tạo theo ngày, lọc `price` theo khoảng trả kết quả lạ; một số ngày `price` là `text`.
- **Nguyên nhân gốc:** document đầu tiên của ngày có `price` dạng chuỗi.
- **Khắc phục ngay:** reindex các index sai với mapping đúng.
- **Phòng ngừa:** index template có mapping tường minh; `dynamic: strict` cho dữ liệu nghiệp vụ.

### 5.4 Mapping phình tới giới hạn số trường

- **Triệu chứng:** ghi lỗi `Limit of total fields [1000] has been exceeded`; trước đó vài tuần master chậm, cập nhật mapping mất nhiều giây.
- **Nguyên nhân gốc:** thuộc tính sản phẩm `attributes.<tên tự do>` tự sinh trường mới.
- **Khắc phục ngay:** nâng giới hạn tạm thời; chặn trường mới bằng `dynamic: false` cho `attributes`.
- **Phòng ngừa:** `flattened` hoặc mô hình key-value `nested` cho thuộc tính tự do.

### 5.5 Chuỗi dài bị `ignore_above` bỏ qua

- **Triệu chứng:** tìm chính xác một URL dài trong log không ra, dù thấy trong `_source`.
- **Nguyên nhân gốc:** `keyword` với `ignore_above: 256`; URL dài hơn không được đánh chỉ mục.
- **Khắc phục ngay:** tìm bằng trường `text` tương ứng (nếu có).
- **Phòng ngừa:** đặt `ignore_above` theo dữ liệu thật; cân nhắc trường `wildcard` cho chuỗi dài cần tìm theo mẫu.

:::pitfall Coi `_source` là "dữ liệu được tìm kiếm"
`_source` chỉ để trả kết quả và dựng lại document; truy vấn không đọc `_source` (trừ runtime field và script, rất chậm). Một trường có trong `_source` mà không được đánh chỉ mục thì không tìm được, không lọc được, dù bạn nhìn thấy nó trong kết quả.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cấu hình trường | Tìm toàn văn | Lọc chính xác | Sort/aggregation | Dung lượng |
|---|---|---|---|---|
| `text` | Có | Kém | Không | Inverted index + positions + norms |
| `keyword` | Không | Có | Có | Inverted index + doc values |
| `text` + `.keyword` | Có | Có | Có | Cả hai |
| `keyword`, `index: false` | Không | Không (chậm qua doc values) | Có | Chỉ doc values |
| `keyword`, `doc_values: false` | Không | Có | Không | Chỉ inverted index |
| `flattened` | Hạn chế | Có | Có (giá trị như keyword) | Một trường cho nhiều khoá |
| Runtime field | Có (chậm) | Có (chậm) | Có (chậm) | Không tốn chỉ mục |

| `dynamic` | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| `true` | Tiện | Đoán sai, nổ mapping | Thử nghiệm |
| `strict` | An toàn | Phải cập nhật mapping trước khi thêm trường | Dữ liệu nghiệp vụ |
| `false` | Không lỗi, không nổ | Trường mới không tìm được | Phần dữ liệu tự do chỉ cần lưu |
| `runtime` | Không tốn chỉ mục, thêm trường linh hoạt | Truy vấn chậm | Khám phá dữ liệu, trường hiếm dùng |

## 7. Góc phỏng vấn

:::interview "Inverted index là gì? Phân biệt text và keyword khi lập mapping."
Inverted index ánh xạ mỗi term (đã chuẩn hoá) tới postings list: các document chứa term, kèm tần suất và vị trí; term dictionary được sắp xếp và có term index trong bộ nhớ nên tra rất nhanh, chi phí tỉ lệ với số document khớp. `text` đi qua analyzer, tách thành nhiều term, dùng cho tìm toàn văn với `match`, không có doc values nên không sort hay aggregate. `keyword` lưu nguyên giá trị như một term (có thể qua normalizer), dùng cho lọc `term`, sort, aggregation. `term` trên `text` thường không khớp vì truy vấn không được phân tích. Trường cần cả hai dùng multi-field `name` + `name.keyword`.
:::

:::interview "Dynamic mapping hoạt động thế nào? Vì sao nên khai báo mapping tường minh?"
Với `dynamic: true`, trường mới được thêm theo kiểu đoán: chuỗi thành `text` kèm `keyword` (`ignore_above: 256`), số thành `long`/`float`, chuỗi dạng ngày thành `date`. Rủi ro: document đầu tiên quyết định kiểu vĩnh viễn (giá dạng chuỗi thành `text`), mỗi khoá tự do thành một trường gây mapping explosion vượt giới hạn 1.000 trường và làm cluster state phình, mỗi chuỗi tốn gấp đôi. Mapping tường minh với `dynamic: strict` cho dữ liệu nghiệp vụ; dynamic template để kiểm soát dữ liệu log; `flattened` hoặc `dynamic: false` cho phần tự do.
:::

:::interview "Một document được lưu thành những gì: _source, inverted index, doc values?"
Mỗi trường có thể đi vào nhiều cấu trúc: inverted index (term → document) cho tìm và lọc; points trong BKD tree cho số, ngày, địa lý khi lọc khoảng; doc values lưu theo cột (document → giá trị) cho sort, aggregation, script; norms cho chấm điểm độ dài trường `text`; và stored fields gồm `_source` (JSON gốc nén) để trả kết quả, update và reindex. Mapping bật tắt từng phần (`index: false`, `doc_values: false`, `enabled: false`, synthetic source), đổi dung lượng lấy khả năng truy vấn. Vì có nhiều bản, index có thể lớn hơn dữ liệu gốc; đo bằng `_disk_usage`.
:::

## Key takeaways

- Mỗi trường có thể có ba bản: inverted index để tra, doc values để sort/đếm, `_source` để trả lại; mapping chọn bản nào được tạo.
- `text` được phân tích cho tìm toàn văn; `keyword` lưu nguyên cho lọc, sort, aggregation; dùng multi-field khi cần cả hai.
- "Vì sao không khớp" luôn trả lời bằng cách so term lúc ghi và lúc tìm: dùng `_analyze`.
- Chọn kiểu theo cách truy vấn: mã định danh là `keyword`, giá là số, thuộc tính tự do là `flattened`.
- Khai báo mapping tường minh, `dynamic: strict` cho dữ liệu nghiệp vụ; đổi kiểu trường cần index mới.
