---
id: art-elasticsearch-analyzers
slug: elasticsearch-analyzers
title: "Analyzer trong Elasticsearch: tiếng Việt có dấu, đồng nghĩa và autocomplete"
summary: "Văn bản thành term thế nào: char filter, tokenizer, token filter; analyzer lúc ghi và lúc tìm; tiếng Việt có dấu và không dấu; đồng nghĩa với synonym_graph; autocomplete bằng edge_ngram, search_as_you_type, completion."
topic: elasticsearch
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [elasticsearch, analyzer, tokenizer, vietnamese, asciifolding, synonyms, autocomplete]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-03, q-elasticsearch-15]
relatedArticles: [elasticsearch-inverted-index-mapping, elasticsearch-bm25, elasticsearch-query-dsl, elasticsearch-product-search]
---

Inverted index chỉ khớp được những gì giống nhau từng ký tự sau khi chuẩn hoá. Người dùng thì gõ "tai nghe chong on" (không dấu), "iphone15", "tainghe", "AirPod", hoặc chỉ mới gõ "tai ng" đã chờ gợi ý. Cầu nối giữa cách người dùng gõ và cách dữ liệu được lưu là **analyzer**: chuỗi các bước biến văn bản thành term, chạy cả lúc ghi lẫn lúc tìm. Chọn analyzer là quyết định quan trọng nhất cho chất lượng tìm kiếm, và cũng là quyết định khó sửa nhất, vì đổi analyzer lúc ghi nghĩa là đánh chỉ mục lại toàn bộ. Bài này mở analyzer ra từng bước, rồi xây ba thứ ShopNow cần: tìm tiếng Việt có dấu và không dấu, đồng nghĩa, và autocomplete.

## 1. Tổng quan: analyzer là gì và tại sao cần

Mục này trả lời: analyzer quyết định điều gì, khi nào nó chạy, và những bài toán tìm kiếm nào được giải ở tầng này.

### 1.1 Vấn đề cần giải quyết

Phản hồi của người dùng **ShopNow** sau tháng đầu dùng Elasticsearch với analyzer `standard`:

- Gõ không dấu "tai nghe chong on" không ra "Tai nghe chống ồn". Khoảng 35% truy vấn trên mobile là không dấu.
- Gõ "sạc dự phòng" không ra sản phẩm tên "Pin dự phòng"; "laptop" không ra "máy tính xách tay".
- Ô tìm kiếm không có gợi ý khi đang gõ.
- Tên sản phẩm chứa HTML (`<b>Mới</b>`) do hệ thống cũ nhập vào, làm "b" thành một term.

### 1.2 Analyzer là gì

Analyzer là một chuỗi ba loại thành phần, chạy theo thứ tự:

1. **Character filter** (0 hoặc nhiều): sửa chuỗi ký tự trước khi tách, ví dụ bỏ thẻ HTML, thay "&" bằng "và".
2. **Tokenizer** (đúng 1): tách chuỗi thành **token**, ghi lại vị trí (position) và khoảng ký tự (offset) của từng token.
3. **Token filter** (0 hoặc nhiều): biến đổi chuỗi token: chữ thường, bỏ dấu, thêm đồng nghĩa, cắt thành tiền tố, bỏ từ dừng.

Token cuối cùng chính là **term** được ghi vào inverted index (lúc ghi), hoặc được tra trong inverted index (lúc tìm).

Hình dung một dây chuyền sơ chế rau trước khi xếp vào kho: rửa sạch đất (char filter), cắt thành từng khúc (tokenizer), rồi gọt vỏ, phân loại cỡ, dán nhãn (token filter). Người lấy hàng phải sơ chế yêu cầu của mình **theo đúng cách đó** thì mới tìm thấy đúng ngăn. Nếu kho gọt vỏ mà người lấy không gọt, không bao giờ khớp.

### 1.3 Dùng để làm gì

- **Chuẩn hoá**: chữ hoa thường, dấu, ký tự đặc biệt, Unicode.
- **Tách từ** theo ngôn ngữ: khoảng trắng, dấu câu, chữ số, từ ghép.
- **Mở rộng**: đồng nghĩa, viết tắt.
- **Tìm theo tiền tố**: autocomplete.
- **Bỏ nhiễu**: HTML, từ dừng.

### 1.4 Khi nào cần analyzer riêng

Analyzer `standard` (tách theo Unicode, chữ thường) đủ cho văn bản tiếng Anh đơn giản. Cần analyzer riêng khi: dữ liệu tiếng Việt và người dùng gõ không dấu; có từ đồng nghĩa nghiệp vụ; cần autocomplete; dữ liệu bẩn (HTML, ký tự đặc biệt); trường mã sản phẩm có ký tự phân tách (`WH-1000XM5`). Trường `keyword` không có analyzer, chỉ có **normalizer** (một token, chỉ filter theo ký tự).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Inverted index và mapping](elasticsearch-inverted-index-mapping).

- **Mục 2**: thuật ngữ.
- **Mục 3**: ba tầng của analyzer; analyzer lúc ghi và lúc tìm; tiếng Việt; đồng nghĩa và token graph; autocomplete; kết hợp nhiều cách phân tích bằng multi-field.
- **Mục 4**: thử nghiệm bằng `_analyze`, analyzer tiếng Việt của ShopNow, truy vấn kết hợp có dấu và không dấu, đồng nghĩa cập nhật được, autocomplete, test analyzer, quy trình đổi analyzer.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Token** | Đơn vị sau khi tách, kèm position và offset | `chống` (pos 2, offset 9–14) |
| **Character filter** | Biến đổi chuỗi trước khi tách | `html_strip` |
| **Tokenizer** | Tách chuỗi thành token | `standard`, `icu_tokenizer`, `edge_ngram` |
| **Token filter** | Biến đổi luồng token | `lowercase`, `asciifolding`, `synonym_graph` |
| **Index analyzer** | Analyzer chạy lúc ghi | `analyzer` trong mapping |
| **Search analyzer** | Analyzer chạy lúc tìm | `search_analyzer` |
| **Folding** | Bỏ dấu, quy về dạng cơ bản | `chống` → `chong`, `đ` → `d` |
| **Token graph** | Token có độ dài vị trí > 1 (đồng nghĩa nhiều từ) | `máy tính xách tay` ≡ `laptop` |
| **Edge n-gram** | Các tiền tố của token | `tai` → `t`, `ta`, `tai` |
| **Normalizer** | "Analyzer" một token cho `keyword` | `lowercase` + `asciifolding` |

**Mô hình tư duy:** analyzer là **hợp đồng giữa lúc ghi và lúc tìm**. Ghi bằng cách nào thì tìm phải sinh ra term theo cách tương thích. Phần lớn lỗi "tìm không ra" là hai phía lệch nhau; phần lớn lỗi "ra quá nhiều, xếp hạng tệ" là phân tích quá mạnh tay (gấp dấu mọi thứ, n-gram khắp nơi) làm mất phân biệt.

## 3. Cơ chế hoạt động

Mục này đi qua từng tầng của analyzer, rồi áp vào ba bài toán: tiếng Việt, đồng nghĩa, autocomplete.

### 3.1 Ba tầng của một analyzer

Lấy chuỗi `"<b>Mới</b> Tai Nghe Chống Ồn WH-1000XM5"` qua analyzer tự định nghĩa:

1. **`html_strip`** (char filter): bỏ thẻ, còn `" Mới  Tai Nghe Chống Ồn WH-1000XM5"`. Offset được điều chỉnh để highlight vẫn trỏ đúng vị trí trong chuỗi gốc.
2. **`standard`** (tokenizer): tách theo quy tắc ranh giới từ của Unicode (UAX #29): `Mới`, `Tai`, `Nghe`, `Chống`, `Ồn`, `WH`, `1000XM5`. Gạch nối tách token; chữ số dính chữ cái giữ nguyên.
3. **`lowercase`**: `mới`, `tai`, `nghe`, `chống`, `ồn`, `wh`, `1000xm5`.
4. **`asciifolding`** với `preserve_original: true`: thêm bản không dấu **ở cùng vị trí**: `mới`/`moi`, `chống`/`chong`, `ồn`/`on`. Token đã không dấu thì giữ một bản.

Mỗi token mang:

- **position**: thứ tự, dùng cho tìm cụm từ (`match_phrase` yêu cầu vị trí liền nhau).
- **offset**: vị trí ký tự trong chuỗi gốc, dùng cho highlight.
- **positionLength**: số vị trí token chiếm (lớn hơn 1 với đồng nghĩa nhiều từ, mục 3.4).

```flow
title: Chuỗi "Tai Nghe Chống Ồn" đi qua char filter, tokenizer và các token filter
actors: Chuỗi gốc, html_strip, standard tokenizer, Token filters
Chuỗi gốc -> html_strip: "<b>Mới</b> Tai Nghe Chống Ồn" | Dữ liệu nhập từ hệ thống cũ có HTML.
html_strip --> standard tokenizer: " Mới  Tai Nghe Chống Ồn" | Bỏ thẻ, giữ ánh xạ offset về chuỗi gốc.
standard tokenizer -> standard tokenizer: tách theo ranh giới từ Unicode
standard tokenizer --> Token filters: Mới(0) Tai(1) Nghe(2) Chống(3) Ồn(4) | Số trong ngoặc là position.
Token filters -> Token filters: lowercase: mới tai nghe chống ồn
Token filters -> Token filters: asciifolding preserve_original: thêm moi, chong, on cùng vị trí | Hai bản cùng position: có dấu và không dấu.
Token filters --> Chuỗi gốc: term cuối: mới, moi, tai, nghe, chống, chong, ồn, on | Đây là những gì được ghi vào inverted index.
note Token filters: thứ tự filter quan trọng: asciifolding trước lowercase vẫn đúng ở đây, nhưng synonym phải đặt sau khi đã chuẩn hoá
```

Hệ quả thực tế: **thứ tự** filter là một phần của thiết kế. Filter đồng nghĩa đặt trước `lowercase` thì từ điển đồng nghĩa phải viết đúng chữ hoa; đặt trước `asciifolding` thì phải liệt kê cả dạng có dấu và không dấu.

### 3.2 Analyzer lúc ghi và lúc tìm

Một trường `text` có thể khai báo:

- `analyzer`: dùng lúc ghi, và lúc tìm nếu không có gì khác.
- `search_analyzer`: dùng lúc tìm.
- `search_quote_analyzer`: dùng cho cụm từ trong ngoặc kép của `query_string`.

Khi tìm, Elasticsearch chọn analyzer theo thứ tự ưu tiên: tham số `analyzer` trong chính truy vấn → `search_analyzer` của trường → `analyzer` của trường → analyzer mặc định của index.

Lý do tách hai analyzer:

- **Autocomplete**: lúc ghi tạo mọi tiền tố (edge n-gram), lúc tìm **không** tạo tiền tố cho truy vấn. Nếu truy vấn "tai" cũng bị cắt thành `t`, `ta`, `tai`, nó khớp mọi document có chữ bắt đầu bằng "t".
- **Đồng nghĩa lúc tìm**: lúc ghi giữ nguyên, lúc tìm mở rộng; đổi từ điển không cần đánh chỉ mục lại.

Hệ quả thực tế: lệch analyzer giữa hai phía là lỗi im lặng; kiểm tra bằng `_analyze` với cả hai (mục 4.1).

### 3.3 Tiếng Việt: âm tiết, dấu và từ ghép

Ba đặc điểm của tiếng Việt quyết định cách phân tích:

1. **Âm tiết cách nhau bằng khoảng trắng**: "tai nghe chống ồn" là bốn âm tiết. Tokenizer `standard` hoặc `icu_tokenizer` tách theo âm tiết là đủ cho tìm kiếm cơ bản; không cần tách từ như tiếng Trung, Nhật.
2. **Dấu**: người dùng mobile thường gõ không dấu. `asciifolding` (có sẵn) và `icu_folding` (plugin `analysis-icu`) quy `ố`, `ồ`, `ơ` về `o`, và `đ` về `d`. Nhưng gấp dấu hoàn toàn làm mất phân biệt: "bàn" (cái bàn) và "bán" (bán hàng) cùng thành `ban`; "mát" và "mất" cùng thành `mat`.
3. **Từ ghép nhiều âm tiết**: "điện thoại", "máy tính". Tìm theo âm tiết làm "máy lọc nước" khớp cả "máy tính" và "nước hoa" (khớp từng âm tiết riêng). Có hai cách cải thiện:
   - Tìm theo cụm (`match_phrase`, hoặc `shingle` tạo cặp âm tiết `điện thoại` thành một term) và cho điểm cao hơn khi khớp cụm.
   - Plugin tách từ tiếng Việt (ví dụ dựa trên bộ tách từ của Cốc Cốc) tạo token theo từ thay vì âm tiết; cần cài plugin vào mọi node và theo dõi khả năng tương thích phiên bản.

Cách ShopNow chọn (mục 4.2): đánh chỉ mục **hai bản**: `name` giữ dấu, `name.folded` gấp dấu; truy vấn tìm trên cả hai và **cộng điểm cho bản có dấu**. Người gõ có dấu "bàn" nhận "bàn" lên trước "bán"; người gõ không dấu "ban" vẫn thấy cả hai.

### 3.4 Đồng nghĩa và token graph

Filter `synonym` và `synonym_graph` đọc quy tắc dạng:

```text
laptop, máy tính xách tay, notebook          # tương đương: mỗi từ mở rộng thành tất cả
sạc dự phòng, pin dự phòng
tv => tivi, ti vi                            # một chiều: "tv" thành "tivi", "ti vi"
```

Đồng nghĩa **nhiều từ** là chỗ khó: "laptop" (1 vị trí) tương đương "máy tính xách tay" (4 vị trí). Filter `synonym` cũ xếp chúng vào các vị trí phẳng, làm hỏng `match_phrase` và khớp sai. `synonym_graph` sinh **token graph**: token `laptop` có `positionLength = 4`, song song với chuỗi bốn âm tiết; query parser hiểu đồ thị và sinh truy vấn đúng ("laptop" HOẶC cụm "máy tính xách tay").

Index time hay search time?

| | Index time | Search time |
|---|---|---|
| Đổi từ điển | Phải đánh chỉ mục lại | Tải lại analyzer, không reindex |
| Kích thước index | Lớn hơn (thêm term) | Không đổi |
| Đồ thị đồng nghĩa nhiều từ | Không được hỗ trợ đúng (chỉ `synonym_graph` lúc tìm mới đúng) | Đúng với `synonym_graph` |
| IDF | Bị bóp méo (term đồng nghĩa chung tần suất) | Mỗi term giữ IDF riêng |

Thực tế khuyến nghị: **đồng nghĩa lúc tìm**, với `synonym_graph`, đánh dấu `"updateable": true` để tải lại bằng `_reload_search_analyzers`, hoặc dùng **Synonyms API** (Elasticsearch 8.10+) lưu bộ đồng nghĩa trong cluster và tự tải lại khi cập nhật.

### 3.5 Autocomplete

Ba cách, khác nhau ở chỗ công việc nằm ở lúc ghi hay lúc tìm:

1. **`edge_ngram` lúc ghi**: tokenizer hoặc filter `edge_ngram` (`min_gram: 1`, `max_gram: 15`) biến `tai` thành `t`, `ta`, `tai`; lúc tìm dùng analyzer thường. Tìm tiền tố thành tra term chính xác: rất nhanh. Cái giá: index lớn hơn nhiều (mỗi từ thành nhiều term), và cần hai analyzer.
2. **Kiểu trường `search_as_you_type`**: Elasticsearch tự tạo các trường con (`._2gram`, `._3gram` dạng shingle, `._index_prefix` dạng edge n-gram); truy vấn `multi_match` kiểu `bool_prefix` trên chúng. Ít cấu hình hơn, hỗ trợ khớp cụm từ đang gõ dở ("tai ng").
3. **Completion suggester** (kiểu trường `completion`): một FST riêng **trong bộ nhớ**, chỉ tra tiền tố từ đầu chuỗi gợi ý, cực nhanh, có trọng số (`weight`) và ngữ cảnh lọc đơn giản (`contexts`), nhưng không tìm được ở giữa chuỗi ("nghe" không gợi ý "tai nghe") và không lọc theo điều kiện tuỳ ý.

Cách **không** nên dùng ở tải cao: truy vấn `prefix` hoặc `wildcard` trên trường thường. Tìm tiền tố ngắn ("t") phải duyệt mọi term bắt đầu bằng "t" trong từ điển và gộp postings của tất cả; chậm và tốn bộ nhớ trên dữ liệu lớn (trường hợp có thể bật `index_prefixes` trên trường `text` để tăng tốc).

```flow
title: Người dùng gõ "tai nghe chong on": analyzer lúc tìm khớp với term đã gấp dấu
actors: search-api, Analyzer name.folded, Inverted index name.folded, Inverted index name
search-api -> Analyzer name.folded: "tai nghe chong on"
Analyzer name.folded --> search-api: tai, nghe, chong, on | Không dấu sẵn: folding không đổi gì.
search-api -> Inverted index name.folded: tra tai, nghe, chong, on | Lúc ghi, "chống ồn" đã được lưu thành chong, on.
Inverted index name.folded --> search-api: khớp "Tai nghe chống ồn", "Tai nghe chống ồn Sony"... | Cũng khớp "tai nghe chồng" nếu có: gấp dấu làm mất phân biệt.
search-api -> Inverted index name: cùng truy vấn trên trường giữ dấu
Inverted index name --> search-api: chỉ khớp tai, nghe (chong không có dấu nên không khớp chống) | Trường giữ dấu cho điểm phụ khi người dùng gõ đúng dấu.
search-api -> search-api: cộng điểm hai trường: bản có dấu được boost cao hơn
note search-api: người gõ đúng dấu "chống ồn" sẽ khớp cả hai trường và lên đầu
```

### 3.6 Từ dừng, stemming và mã sản phẩm

- **Từ dừng** (`stop`): bỏ các từ quá phổ biến. Với BM25, từ phổ biến đã có IDF thấp nên bỏ từ dừng ít quan trọng hơn trước; bỏ sai từ ("không" trong "không dây") làm hỏng nghĩa. ShopNow không dùng từ dừng cho tên sản phẩm.
- **Stemming** (`stemmer`, `kstem`): đưa từ tiếng Anh về gốc ("headphones" → "headphon"). Hữu ích cho phần tên tiếng Anh; dùng trên trường con riêng để không làm sai tiếng Việt.
- **Mã sản phẩm**: `WH-1000XM5` bị `standard` tách thành `wh`, `1000xm5`; người dùng gõ "wh1000xm5" không khớp. Filter `word_delimiter_graph` với `catenate_all: true` sinh thêm `wh1000xm5`; hoặc trường `keyword` riêng có normalizer bỏ ký tự phân tách.

## 4. Sử dụng trong thực tế

### 4.1 Thử nghiệm bằng `_analyze`

Thử analyzer ghép tại chỗ trước khi đưa vào index:

```http
POST /_analyze
{
  "char_filter": ["html_strip"],
  "tokenizer": "standard",
  "filter": ["lowercase", { "type": "asciifolding", "preserve_original": true }],
  "text": "<b>Mới</b> Tai Nghe Chống Ồn Đen"
}
```

Kết quả gồm `đen` và `den` cùng position: xác nhận `đ` được gấp thành `d`. Thử thêm các chuỗi khó: "Pin sạc dự phòng 20.000mAh", "Galaxy S24+", "WH-1000XM5", "Nồi chiên không dầu 5L". Ghi lại kết quả mong đợi thành test (mục 4.6).

### 4.2 Analyzer tiếng Việt của ShopNow

```http
PUT /products-v2
{
  "settings": {
    "analysis": {
      "char_filter": {
        "vi_symbols": { "type": "mapping", "mappings": ["& => và", "+ => plus"] }
      },
      "filter": {
        "vi_fold":      { "type": "asciifolding", "preserve_original": false },
        "sku_parts":    { "type": "word_delimiter_graph", "catenate_all": true, "preserve_original": true },
        "vi_synonyms":  { "type": "synonym_graph", "synonyms_set": "shopnow-synonyms", "updateable": true },
        "prefix_1_15":  { "type": "edge_ngram", "min_gram": 1, "max_gram": 15 }
      },
      "analyzer": {
        "vi_index":        { "type": "custom", "char_filter": ["html_strip", "vi_symbols"],
                             "tokenizer": "standard", "filter": ["lowercase", "sku_parts"] },
        "vi_search":       { "type": "custom", "char_filter": ["vi_symbols"],
                             "tokenizer": "standard", "filter": ["lowercase", "vi_synonyms"] },
        "vi_folded_index": { "type": "custom", "char_filter": ["html_strip", "vi_symbols"],
                             "tokenizer": "standard", "filter": ["lowercase", "vi_fold", "sku_parts"] },
        "vi_folded_search":{ "type": "custom", "char_filter": ["vi_symbols"],
                             "tokenizer": "standard", "filter": ["lowercase", "vi_fold", "vi_synonyms"] },
        "vi_prefix_index": { "type": "custom", "tokenizer": "standard",
                             "filter": ["lowercase", "vi_fold", "prefix_1_15"] }
      }
    }
  },
  "mappings": {
    "properties": {
      "name": {
        "type": "text", "analyzer": "vi_index", "search_analyzer": "vi_search",
        "fields": {
          "folded":  { "type": "text", "analyzer": "vi_folded_index", "search_analyzer": "vi_folded_search" },
          "prefix":  { "type": "text", "analyzer": "vi_prefix_index", "search_analyzer": "vi_folded_index" },
          "keyword": { "type": "keyword", "ignore_above": 256 }
        }
      }
    }
  }
}
```

Từng quyết định:

- `name` giữ dấu, `name.folded` bỏ dấu: phục vụ chiến lược cộng điểm ở mục 3.3.
- Đồng nghĩa **chỉ ở search analyzer**, qua bộ `shopnow-synonyms` của Synonyms API: đội nội dung cập nhật từ điển mà không cần reindex.
- `word_delimiter_graph` với `catenate_all`: `wh-1000xm5` sinh thêm `wh1000xm5`, người gõ liền vẫn khớp; chỉ ở index analyzer để truy vấn không bị biến đổi thêm.
- `name.prefix` dùng edge n-gram lúc ghi và analyzer **không** n-gram lúc tìm (`vi_folded_index` cũng có `sku_parts` nhưng không có `prefix_1_15`).
- `max_gram: 15`: đủ cho tiền tố dài nhất người ta gõ trước khi chọn gợi ý; lớn hơn chỉ tốn chỗ.

Đồng nghĩa khai báo bằng API trước khi tạo index:

```http
PUT /_synonyms/shopnow-synonyms
{
  "synonyms_set": [
    { "id": "laptop", "synonyms": "laptop, máy tính xách tay, notebook" },
    { "id": "powerbank", "synonyms": "sạc dự phòng, pin dự phòng, powerbank" },
    { "id": "tv", "synonyms": "tv => tivi, ti vi, television" }
  ]
}
```

### 4.3 Truy vấn kết hợp có dấu và không dấu

```http
GET /products/_search
{
  "query": {
    "multi_match": {
      "query": "tai nghe chong on",
      "type": "most_fields",
      "fields": ["name^3", "name.folded^1"],
      "operator": "and"
    }
  }
}
```

Điểm quyết định:

- `most_fields`: cộng điểm của mọi trường khớp; document khớp cả bản có dấu và không dấu được cộng hai lần.
- `name^3`: khớp đúng dấu quan trọng gấp ba; người gõ "bàn" thấy "bàn" trên "bán".
- `operator: and` trên mỗi trường: mọi âm tiết phải có mặt (trên `name.folded` luôn thoả với truy vấn không dấu), tránh kết quả chỉ khớp "tai". Kết hợp với `minimum_should_match` nếu muốn mềm hơn (bài [Query DSL](elasticsearch-query-dsl)).

Kiểm chứng bằng bộ truy vấn chuẩn: 50 cặp (truy vấn, sản phẩm mong đợi trong top 3) của đội nội dung, chạy qua `_rank_eval` trước và sau thay đổi (bài [BM25 và relevance](elasticsearch-bm25)).

### 4.4 Cập nhật đồng nghĩa không cần reindex

Đội nội dung thêm quy tắc "airpod, airpods, tai nghe apple":

```http
PUT /_synonyms/shopnow-synonyms/airpods
{ "synonyms": "airpod, airpods, tai nghe apple" }
```

Với Synonyms API, các search analyzer dùng bộ này được tải lại tự động. Với file đồng nghĩa trên đĩa (cách cũ), phải cập nhật file trên **mọi node** rồi gọi:

```http
POST /products/_reload_search_analyzers
```

Kiểm chứng: `POST /products/_analyze {"field": "name", "text": "airpod"}` dùng analyzer lúc ghi nên không thấy đồng nghĩa; dùng `"analyzer": "vi_search"` mới thấy `airpod`, `airpods`, cụm `tai nghe apple`. Kết quả tìm "airpod" bao gồm sản phẩm tên "Tai nghe Apple AirPods Pro".

Lưu ý: chỉ analyzer dùng **lúc tìm** mới cập nhật được kiểu này (`updateable: true` không dùng được cho index analyzer).

### 4.5 Autocomplete cho ô tìm kiếm

Truy vấn gợi ý khi người dùng đã gõ "tai ng" (dùng `name.prefix` ở mục 4.2, lọc còn hàng, ưu tiên bán chạy):

```http
GET /products/_search
{
  "size": 8,
  "_source": ["name", "sku"],
  "query": {
    "function_score": {
      "query": { "bool": {
        "must":   [ { "match": { "name.prefix": { "query": "tai ng", "operator": "and" } } } ],
        "filter": [ { "term": { "in_stock": true } } ] } },
      "field_value_factor": { "field": "sold_7d", "modifier": "log1p", "missing": 0 }
    }
  }
}
```

Điểm quyết định:

- `operator: and`: "tai" và "ng" đều phải là tiền tố của một từ trong tên.
- Lọc `in_stock` trực tiếp trong truy vấn: completion suggester không làm được điều này dễ dàng.
- `log1p` của lượt bán 7 ngày: sản phẩm bán chạy lên trước nhưng không áp đảo hoàn toàn độ liên quan.

Biến thể: dùng kiểu `search_as_you_type` thay cho edge n-gram tự cấu hình, truy vấn `multi_match` với `type: bool_prefix` trên `name`, `name._2gram`, `name._3gram`. Với gợi ý cụm từ tìm kiếm phổ biến (không phải sản phẩm), ShopNow dùng một index riêng nhỏ chứa các truy vấn hay gặp với trường `completion` và `weight` theo tần suất. Đo: p99 của request gợi ý dưới 30 ms; mỗi phím gõ là một request, nên client nên chờ 100–150 ms sau phím cuối (debounce) trước khi gửi.

### 4.6 Test analyzer như test code

Analyzer là code; thay đổi nó cần test hồi quy:

```java
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.indices.analyze.AnalyzeToken;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.assertThat;

class VietnameseAnalyzerIT extends ElasticsearchTestBase {   // tạo index products-v2 từ file JSON thật

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Tai Nghe Chống Ồn | tai,nghe,chong,on",
        "Đèn LED         | den,led",
        "WH-1000XM5      | wh,1000xm5,wh1000xm5"
    })
    void foldedIndexAnalyzer(String input, String expected) throws Exception {
        var resp = es().indices().analyze(a -> a.index("products-v2").analyzer("vi_folded_index").text(input));
        assertThat(resp.tokens().stream().map(AnalyzeToken::token))
            .containsAll(java.util.List.of(expected.split(",")));
    }
}
```

Điểm quyết định: test chạy trên Elasticsearch thật (Testcontainers) với **file settings dùng ở production**, không định nghĩa lại analyzer trong test. Mỗi lần người dùng báo "tìm không ra", thêm một dòng vào bộ test sau khi sửa.

### 4.7 Đổi analyzer của trường đã có dữ liệu

Analyzer lúc ghi quyết định term đã nằm trong chỉ mục; đổi nó không làm thay đổi dữ liệu cũ. Quy trình:

1. Tạo `products-v3` với analyzer mới.
2. `_reindex` từ `products-v2` (hoặc nạp lại từ database), trong khi luồng đồng bộ ghi vào cả hai hoặc ghi bù sau (bài [Đồng bộ database](elasticsearch-sync-database)).
3. So sánh chất lượng bằng `_rank_eval` trên cả hai index.
4. Hoán đổi alias `products` sang `products-v3` (nguyên tử), giữ v2 vài ngày để quay lại.

Chỉ `search_analyzer` (và bộ đồng nghĩa updateable) đổi được tại chỗ bằng cập nhật mapping, vì nó không ảnh hưởng dữ liệu đã lưu.

### 4.8 Ưu tiên khớp từ ghép bằng shingle

Truy vấn "máy lọc nước" khớp từng âm tiết, nên "Máy tính bảng chống nước" (có "máy" và "nước") có thể đứng gần "Máy lọc nước RO Karofi". Thêm một trường con tạo **shingle** (cặp âm tiết liền nhau) để cộng điểm khi khớp đúng cụm:

```http
PUT /products-v2/_mapping
{
  "properties": {
    "name": { "type": "text", "analyzer": "vi_index", "search_analyzer": "vi_search",
      "fields": {
        "pairs": { "type": "text", "analyzer": "vi_pairs" }
      } }
  }
}
```

với analyzer (khai báo trong settings khi tạo index, vì thêm analyzer mới vào index đang mở cần đóng index):

```json
"vi_pairs": { "type": "custom", "tokenizer": "standard",
              "filter": ["lowercase", "vi_fold",
                         { "type": "shingle", "min_shingle_size": 2, "max_shingle_size": 2,
                           "output_unigrams": false } ] }
```

"Máy lọc nước RO" thành các term `may loc`, `loc nuoc`, `nuoc ro`. Truy vấn thêm một mệnh đề `should`:

```json
{ "match": { "name.pairs": { "query": "may loc nuoc", "boost": 2 } } }
```

"Máy lọc nước" khớp hai cặp (`may loc`, `loc nuoc`), "Máy tính bảng chống nước" khớp không cặp nào; khoảng cách điểm đủ để đẩy sản phẩm đúng lên. Cách này rẻ hơn `match_phrase` trên tập lớn (tra term thay vì kiểm tra vị trí) và vẫn chịu được khi người dùng gõ thêm từ khác giữa cụm.

Điểm quyết định: thêm trường con vào mapping thì document **cũ** chưa có dữ liệu cho trường đó cho tới khi được ghi lại; chạy `_update_by_query` không script (ghi lại nguyên document) hoặc reindex để lấp đầy. Đo lại bằng bộ truy vấn chuẩn: ở ShopNow, chỉ số NDCG@10 của nhóm truy vấn nhiều âm tiết tăng rõ, nhóm truy vấn một từ không đổi.

## 5. Bẫy thường gặp và sự cố

### 5.1 Edge n-gram cả lúc tìm

- **Triệu chứng:** gõ "tai" trả về "Tivi", "Tủ lạnh", "Túi xách" ở đầu.
- **Nguyên nhân gốc:** trường autocomplete dùng cùng analyzer edge n-gram cho truy vấn; "tai" thành `t`, `ta`, `tai`, khớp mọi từ bắt đầu bằng "t".
- **Khắc phục ngay:** đặt `search_analyzer` không có n-gram.
- **Phòng ngừa:** test `_analyze` với cả analyzer ghi và tìm; review mapping có n-gram.

### 5.2 Gấp dấu làm xếp hạng tệ

- **Triệu chứng:** tìm "bàn làm việc" ra "Bán chạy: làm việc tại nhà" ở đầu.
- **Nguyên nhân gốc:** chỉ có trường gấp dấu; "bàn" và "bán" thành cùng một term.
- **Khắc phục ngay:** thêm trường giữ dấu và boost.
- **Phòng ngừa:** chiến lược hai trường (mục 3.3); bộ truy vấn chuẩn có các cặp dễ nhầm.

### 5.3 Đồng nghĩa lúc ghi, không sửa được

- **Triệu chứng:** đội nội dung xoá quy tắc sai "pin => sạc" nhưng kết quả vẫn sai.
- **Nguyên nhân gốc:** đồng nghĩa ở index analyzer; term đã ghi vào chỉ mục.
- **Khắc phục ngay:** reindex toàn bộ.
- **Phòng ngừa:** đồng nghĩa lúc tìm, `synonym_graph`, Synonyms API.

### 5.4 Đồng nghĩa nhiều từ bằng filter `synonym` phẳng

- **Triệu chứng:** tìm cụm "máy tính xách tay" (trong ngoặc kép) ra cả "máy lọc tính năng xách tay".
- **Nguyên nhân gốc:** filter `synonym` không giữ cấu trúc đồ thị; vị trí token bị xếp sai.
- **Khắc phục ngay:** đổi sang `synonym_graph` ở search analyzer.
- **Phòng ngừa:** chỉ dùng `synonym_graph` cho đồng nghĩa nhiều từ.

### 5.5 Plugin analyzer không có trên node mới

- **Triệu chứng:** sau khi thêm node, shard của `products` không được cấp phát lên node đó; tạo index lỗi "unknown tokenizer type [icu_tokenizer]".
- **Nguyên nhân gốc:** plugin `analysis-icu` chỉ cài trên node cũ.
- **Khắc phục ngay:** cài plugin, khởi động lại node mới.
- **Phòng ngừa:** image Docker của Elasticsearch có sẵn plugin; nâng phiên bản Elasticsearch kéo theo nâng plugin.

:::pitfall Sửa analyzer rồi chỉ kiểm tra vài truy vấn bằng tay
Analyzer ảnh hưởng mọi truy vấn; sửa cho "airpod" có thể làm hỏng "air fryer". Mỗi thay đổi analyzer cần chạy bộ truy vấn chuẩn (rank eval) và bộ test `_analyze`, so với trước khi đổi, rồi mới hoán đổi alias.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách autocomplete | Tốc độ | Kích thước index | Tìm giữa chuỗi | Lọc tuỳ ý | Dùng khi |
|---|---|---|---|---|---|
| `prefix` query | Chậm với tiền tố ngắn | Không tăng | Theo từ | Có | Dữ liệu nhỏ |
| `edge_ngram` lúc ghi | Rất nhanh | Tăng nhiều | Theo từ | Có | Gợi ý sản phẩm có lọc |
| `search_as_you_type` | Nhanh | Tăng | Theo từ, cụm đang gõ | Có | Ít cấu hình |
| Completion suggester | Nhanh nhất (FST trong RAM) | Bộ nhớ heap | Chỉ đầu chuỗi | Hạn chế (contexts) | Gợi ý cụm tìm kiếm phổ biến |

| Tiếng Việt | Ưu điểm | Nhược điểm |
|---|---|---|
| Chỉ giữ dấu | Chính xác | Người gõ không dấu không tìm ra |
| Chỉ gấp dấu | Luôn tìm ra | Nhầm từ khác nghĩa, xếp hạng tệ |
| Hai trường, boost bản có dấu | Cân bằng | Gấp đôi chỉ mục cho trường |
| Plugin tách từ | Hiểu từ ghép | Thêm phụ thuộc, nâng cấp khó |

## 7. Góc phỏng vấn

:::interview "Analyzer gồm những thành phần nào? Cấu hình cho tìm kiếm tiếng Việt và autocomplete."
Analyzer gồm 0..n character filter (sửa chuỗi, như `html_strip`), đúng một tokenizer (tách token kèm position, offset), 0..n token filter (`lowercase`, `asciifolding`, `synonym_graph`, `edge_ngram`); chạy lúc ghi để tạo term và lúc tìm (có thể dùng `search_analyzer` khác) để tạo term truy vấn. Tiếng Việt: âm tiết cách nhau khoảng trắng nên `standard`/`icu_tokenizer` dùng được; người dùng gõ không dấu nên thêm multi-field gấp dấu (`asciifolding` hoặc `icu_folding`, `đ` thành `d`) và boost trường giữ dấu để "bàn" không lẫn "bán"; từ ghép cải thiện bằng khớp cụm hoặc plugin tách từ. Autocomplete: edge n-gram lúc ghi với search analyzer không n-gram, hoặc `search_as_you_type`, hoặc completion suggester cho gợi ý cụm phổ biến; tránh `prefix` query ở tải cao.
:::

:::interview "Đồng nghĩa nên áp dụng lúc index hay lúc search? synonym_graph giải quyết gì?"
Lúc search là lựa chọn mặc định: đổi từ điển không cần reindex (`updateable: true` và `_reload_search_analyzers`, hoặc Synonyms API từ 8.10 tự tải lại), index không phình, IDF của từng từ giữ đúng. Lúc index thì truy vấn rẻ hơn một chút nhưng mọi thay đổi cần reindex và IDF bị bóp méo. Đồng nghĩa nhiều từ ("laptop" tương đương "máy tính xách tay") cần `synonym_graph`: nó tạo token graph với `positionLength` lớn hơn 1 để query parser sinh truy vấn đúng (từ đơn HOẶC cụm), còn `synonym` phẳng làm sai vị trí, hỏng tìm cụm từ. Đặt filter đồng nghĩa sau các bước chuẩn hoá.
:::

## Key takeaways

- Analyzer là hợp đồng giữa lúc ghi và lúc tìm: char filter, một tokenizer, các token filter; thứ tự filter là một phần thiết kế.
- Tiếng Việt: tách theo âm tiết, thêm trường gấp dấu cho người gõ không dấu, boost trường giữ dấu để không nhầm nghĩa.
- Đồng nghĩa đặt ở search analyzer với `synonym_graph`, cập nhật qua Synonyms API mà không reindex.
- Autocomplete: edge n-gram lúc ghi và analyzer thường lúc tìm, hoặc `search_as_you_type`, hoặc completion suggester; tránh `prefix` query ở tải cao.
- Đổi analyzer lúc ghi cần index mới và reindex; luôn kiểm bằng `_analyze`, test hồi quy và rank eval.
