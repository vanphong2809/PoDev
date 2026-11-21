---
id: art-elasticsearch-query-dsl
slug: elasticsearch-query-dsl
title: "Query DSL của Elasticsearch: bool, query và filter context, truy vấn đắt tiền"
summary: "Viết truy vấn đúng và nhanh: full-text và term-level, query context và filter context (cache bitset), bool với must, should, filter, must_not, minimum_should_match, multi_match, fuzzy, wildcard và các truy vấn đắt tiền."
topic: elasticsearch
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [elasticsearch, query-dsl, bool-query, filter-context, fuzzy, wildcard, multi-match]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-17, q-elasticsearch-18]
relatedArticles: [elasticsearch-crud-search-basics, elasticsearch-bm25, elasticsearch-aggregations, elasticsearch-why-fast, elasticsearch-search-execution, elasticsearch-data-modeling, elasticsearch-analyzers]
---

Query DSL của Elasticsearch có hàng chục loại truy vấn, và gần như mọi yêu cầu đều viết được theo vài cách. Các cách đó cho cùng kết quả nhưng chênh nhau hàng chục lần về tốc độ: một điều kiện "còn hàng" đặt trong `must` thì được chấm điểm cho từng document, đặt trong `filter` thì được tính một lần thành bitset và dùng lại cho hàng nghìn request sau; một ô tìm theo mã sản phẩm viết bằng `wildcard` `*1000*` duyệt toàn bộ từ điển term mỗi lần gõ. Bài này đi qua các nhóm truy vấn, cách `bool` kết hợp chúng bên trong Lucene, và những truy vấn đắt tiền cần tránh hoặc thay thế.

## 1. Tổng quan: Query DSL là gì và tại sao cần hiểu kỹ

Mục này trả lời: Query DSL gồm những gì, khác nhau ở đâu giữa tìm và lọc, và vì sao cách viết ảnh hưởng tốc độ.

### 1.1 Vấn đề cần giải quyết

Trang danh sách sản phẩm của **ShopNow** có ô tìm kiếm và bộ lọc: danh mục, thương hiệu (chọn nhiều), khoảng giá, đánh giá từ 4 sao, chỉ còn hàng. Phiên bản đầu:

- Mọi điều kiện nằm trong `must`, nên lọc giá cũng ảnh hưởng điểm; p95 là 180 ms.
- Ô "tìm theo mã" ở trang quản trị dùng `wildcard: "*1000*"`; khi nhiều nhân viên cùng tìm, CPU cluster lên 90%.
- Người dùng gõ "tai nghe khong day sony chinh hang gia re" (8 từ) không ra kết quả nào vì truy vấn yêu cầu đủ mọi từ.
- Gõ ký tự đặc biệt `(` vào ô tìm làm API trả lỗi 400 do dùng `query_string`.

### 1.2 Query DSL là gì

**Query DSL** là ngôn ngữ truy vấn dạng JSON của Elasticsearch, gồm:

- **Truy vấn lá** (leaf): tìm trên một trường: `match`, `term`, `range`...
- **Truy vấn ghép** (compound): kết hợp truy vấn khác: `bool`, `dis_max`, `function_score`, `constant_score`, `boosting`.

Mỗi truy vấn chạy trong một trong hai **ngữ cảnh**:

- **Query context**: "document này **khớp tới mức nào**?" Tính `_score`.
- **Filter context**: "document này **có khớp không**?" Chỉ có/không, không tính điểm, kết quả có thể được cache.

Hình dung tuyển nhân sự. Bộ lọc hồ sơ (filter) loại người không có bằng lái, không ở Hà Nội: câu trả lời có/không, và danh sách người ở Hà Nội dùng lại được cho nhiều vị trí. Phỏng vấn (query) chấm điểm mức phù hợp của những người còn lại. Không ai phỏng vấn để biết người ta có ở Hà Nội không.

### 1.3 Dùng để làm gì

- Ô tìm kiếm toàn văn (query context).
- Bộ lọc danh mục, thương hiệu, giá, trạng thái, quyền truy cập (filter context).
- Kết hợp: phần tìm chấm điểm, phần lọc thu hẹp.
- Tìm chịu lỗi gõ (`fuzzy`), theo tiền tố, theo mẫu.

### 1.4 Khi nào cần cẩn thận

Khi truy vấn chạy nhiều lần mỗi giây (trang danh sách, autocomplete), khi tập dữ liệu lớn, khi truy vấn nhận văn bản tự do từ người dùng (cú pháp, độ dài), và khi dùng truy vấn quét từ điển term (`wildcard`, `regexp`, `prefix` ngắn, `fuzzy` mở rộng lớn).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [BM25 và relevance](elasticsearch-bm25), [CRUD và tìm kiếm cơ bản](elasticsearch-crud-search-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: full-text và term-level; query và filter context, cache; `bool` bên trong Lucene; `minimum_should_match`; `multi_match`; `fuzzy`; truy vấn đắt tiền.
- **Mục 4**: truy vấn trang danh sách, truy vấn dài, ô tìm an toàn, chịu lỗi gõ, tìm theo mã, highlight, dựng truy vấn động trong Java, đo bằng profile.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Full-text query** | Phân tích chuỗi truy vấn trước khi tìm | `match`, `multi_match` |
| **Term-level query** | Không phân tích, khớp term chính xác | `term`, `range`, `prefix` |
| **Query context** | Tính điểm | `bool.must`, `bool.should` |
| **Filter context** | Không tính điểm, có thể cache | `bool.filter`, `bool.must_not` |
| **Node query cache** | Cache bitset kết quả filter theo segment | `in_stock: true` |
| **Bitset** | Mảng bit: document nào khớp | 1 bit mỗi document |
| **`minimum_should_match`** | Số mệnh đề `should` tối thiểu phải khớp | `"75%"` |
| **Fuzziness** | Số phép sửa (Levenshtein) cho phép | `AUTO` |
| **Expensive query** | Truy vấn phải duyệt nhiều term hoặc document | `wildcard: "*abc"` |
| **Lead iterator** | Mệnh đề rẻ nhất dẫn đường khi giao | Filter hiếm nhất |

**Mô hình tư duy:** mọi truy vấn lá cuối cùng là **một con trỏ duyệt danh sách id document tăng dần** (từ postings, từ BKD tree, từ bitset). Truy vấn ghép là cách **kết hợp các con trỏ** đó: giao (AND), hợp (OR), loại trừ (NOT). Truy vấn nhanh khi các con trỏ ngắn và giao nhau sớm; chậm khi phải sinh ra con trỏ từ hàng triệu term (wildcard) hoặc tính điểm cho hàng triệu document.

## 3. Cơ chế hoạt động

Mục này đi từ truy vấn lá, qua ngữ cảnh và cache, tới cách `bool` thực thi và những truy vấn tốn kém.

### 3.1 Full-text và term-level

| Nhóm | Truy vấn | Phân tích chuỗi | Dùng cho |
|---|---|---|---|
| Full-text | `match` | Có | Tìm từ trong `text` |
| | `match_phrase` | Có | Cụm từ đúng thứ tự (cần positions) |
| | `match_bool_prefix` | Có | Từ cuối là tiền tố (gõ dở) |
| | `multi_match` | Có | Nhiều trường |
| | `simple_query_string` | Có | Cú pháp người dùng, không lỗi |
| | `query_string` | Có | Cú pháp Lucene đầy đủ (lỗi nếu sai cú pháp) |
| Term-level | `term`, `terms` | Không | Giá trị chính xác |
| | `range` | Không | Số, ngày, chuỗi theo thứ tự |
| | `exists` | Không | Có giá trị |
| | `ids` | Không | Theo `_id` |
| | `prefix`, `wildcard`, `regexp` | Không | Mẫu trên term |
| | `fuzzy` | Không | Term gần giống |

`match` với `fuzziness` là full-text kèm chịu lỗi; truy vấn `fuzzy` riêng là term-level (không phân tích, thường dùng cho `keyword`).

### 3.2 Query context, filter context và cache

Mệnh đề trong filter context (`bool.filter`, `bool.must_not`, `constant_score.filter`, filter của aggregation) không tính điểm. Lợi ích:

1. **Không chấm điểm**: không đọc tần suất, norms; chỉ cần biết có/không.
2. **Cache bitset**: **node query cache** giữ kết quả filter dưới dạng bitset cho từng **segment**:
   - Chỉ cache cho segment đủ lớn (segment rất nhỏ tính lại còn rẻ hơn tra cache).
   - Chỉ cache filter được dùng **nhiều lần** gần đây (Lucene theo dõi tần suất), để không làm bẩn cache bằng filter dùng một lần (như `range` theo `now` chính xác tới mili giây).
   - Mặc định 10% heap, LRU, dùng chung cho mọi shard trên node.
   - Segment bất biến nên bitset đúng mãi tới khi segment bị merge; segment mới sau refresh được tính riêng.
3. **Bitset nén** (Lucene dùng dạng roaring: chọn mảng thưa hoặc bitmap dày theo mật độ từng khối) để giao với postings rất nhanh.

Hệ quả thực tế: điều kiện "còn hàng", "danh mục X", "giá dưới 1 triệu" lặp lại ở hàng nghìn request: đặt vào `filter` để lần thứ hai trở đi gần như miễn phí. Với `range` theo thời gian, làm tròn `now` (`now/m`, `now/d`) để các request trong cùng phút dùng lại được cache.

### 3.3 `bool` bên trong Lucene

`bool` có bốn mệnh đề:

| Mệnh đề | Nghĩa | Tính điểm | Context |
|---|---|---|---|
| `must` | Phải khớp | Có | Query |
| `should` | Nên khớp; cộng điểm | Có | Query |
| `filter` | Phải khớp | Không | Filter |
| `must_not` | Không được khớp | Không | Filter |

Quy tắc của `should`: nếu `bool` **không có** `must` hay `filter`, ít nhất một `should` phải khớp; nếu **có**, `should` chỉ cộng điểm (trừ khi đặt `minimum_should_match`).

Lucene thực thi phần giao (`must` + `filter`) như sau:

1. Mỗi mệnh đề là một iterator trên id document tăng dần, có **chi phí ước lượng** (số document có thể khớp).
2. Chọn iterator **rẻ nhất** làm dẫn đường (lead).
3. Lấy document kế tiếp từ lead; yêu cầu các iterator khác **nhảy tới** (`advance`) id đó hoặc lớn hơn. Nhờ skip list trong postings, nhảy không phải duyệt từng phần tử (bài [Vì sao nhanh](elasticsearch-why-fast)).
4. Mọi iterator cùng đứng ở id đó: khớp, tính điểm phần `must`/`should`. Ngược lại, lead nhảy tới id lớn nhất vừa gặp và lặp lại.
5. `must_not` được kiểm tra loại trừ; `should` được duyệt song song để cộng điểm.

```flow
title: Truy vấn bool: filter dùng bitset từ cache, must chấm điểm, hai phần giao nhau
actors: search-api, Node query cache, Postings name, Scorer
search-api -> Node query cache: filter in_stock = true và category = audio/headphones
Node query cache --> search-api: bitset đã cache cho segment này: 12.000 document | Lần đầu tính từ postings và lưu lại; lần sau dùng ngay.
search-api -> Postings name: must match "tai nghe sony": postings tai, nghe, sony
Postings name --> search-api: iterator theo id tăng dần, ước lượng 40.000 document
search-api -> search-api: chọn bitset filter (12.000) làm dẫn đường vì rẻ hơn
search-api -> Postings name: advance tới id 812 (document kế tiếp của filter) | Skip list cho phép nhảy, không đọc từng id.
Postings name --> search-api: có id 812 trong postings của tai và nghe
search-api -> Scorer: chấm BM25 cho 812 (chỉ phần must) | Filter không đóng góp điểm.
search-api -> search-api: lặp lại tới hết bitset, giữ top 10 theo điểm
note Scorer: chỉ document thoả filter mới được chấm điểm: filter càng chặt, truy vấn càng rẻ
```

Hệ quả thực tế: thứ tự bạn viết mệnh đề trong JSON không quan trọng; Lucene tự chọn. Điều quan trọng là **đặt đúng ngữ cảnh**: điều kiện cứng vào `filter`, phần cần xếp hạng vào `must`/`should`.

### 3.4 `minimum_should_match`

Truy vấn `match` với `operator: or` (mặc định) cho chuỗi 8 từ khớp document có **bất kỳ** từ nào: quá rộng. Với `operator: and`: phải có **đủ** 8 từ: quá hẹp (sự cố ở mục 1.1). `minimum_should_match` cân bằng:

- `"3"`: ít nhất 3 từ.
- `"75%"`: ít nhất 75% số từ, làm tròn xuống.
- `"2<75%"`: tối đa 2 từ thì phải khớp hết; nhiều hơn thì 75%.
- `"3<-1 5<80%"`: tối đa 3 từ phải khớp hết, 4–5 từ được thiếu 1, trên 5 từ cần 80%.

Hệ quả thực tế: truy vấn ngắn (1–2 từ) cần chính xác, truy vấn dài cần khoan dung. Biểu thức điều kiện cho phép cả hai trong một cấu hình.

### 3.5 `multi_match`

Các kiểu (chi tiết chấm điểm ở bài [BM25](elasticsearch-bm25)):

| Kiểu | Cách kết hợp | Dùng khi |
|---|---|---|
| `best_fields` | Điểm trường tốt nhất (+ `tie_breaker`) | Từ nên cùng nằm một trường |
| `most_fields` | Cộng điểm mọi trường | Cùng nội dung nhiều cách phân tích |
| `cross_fields` | Coi các trường như một | Thông tin trải nhiều trường |
| `phrase`, `phrase_prefix` | `match_phrase` trên mỗi trường | Cụm từ |
| `bool_prefix` | `match_bool_prefix` trên mỗi trường | `search_as_you_type` |

### 3.6 `fuzzy`: chịu lỗi gõ

`match` với `"fuzziness": "AUTO"`:

1. Mỗi term truy vấn được mở rộng thành các term trong từ điển có **khoảng cách Levenshtein** (số phép chèn, xoá, thay, đổi chỗ hai ký tự kề) nhỏ hơn hoặc bằng ngưỡng.
2. `AUTO` nghĩa là: term dài 0–2 ký tự phải khớp đúng; 3–5 ký tự cho phép 1 lỗi; trên 5 ký tự cho phép 2 lỗi. Tối đa 2.
3. Lucene dựng một **automaton Levenshtein** từ term và duyệt từ điển term (đã sắp xếp, dạng FST) cùng automaton, nên không phải so từng term; nhưng vẫn tốn hơn nhiều so với tra một term.
4. `prefix_length` (số ký tự đầu phải đúng, mặc định 0) và `max_expansions` (số term mở rộng tối đa, mặc định 50) giới hạn chi phí.

"sonny" khớp "sony" (1 lỗi), "samsong" khớp "samsung" (1 lỗi). Nhưng "iphone" với 2 lỗi cũng có thể khớp "phone", "ipone"... nên đặt `prefix_length: 1` và kết hợp với khớp chính xác có điểm cao hơn.

### 3.7 Truy vấn đắt tiền

| Truy vấn | Vì sao đắt | Thay thế |
|---|---|---|
| `wildcard: "*abc*"` | Ký tự đại diện ở đầu: duyệt toàn bộ từ điển term | Trường `wildcard`, n-gram, `keyword` có normalizer |
| `regexp` | Duyệt từ điển theo automaton, có thể rất lớn | Cấu trúc dữ liệu tốt hơn từ lúc ghi |
| `prefix` ngắn ("a") | Mở rộng thành hàng chục nghìn term | `index_prefixes`, edge n-gram |
| `fuzzy` không giới hạn | Nhiều term mở rộng | `prefix_length`, `max_expansions` |
| `script` query | Chạy script cho mỗi document | Trường tính sẵn lúc ghi |
| `range` trên `text`/`keyword` | So sánh chuỗi | Kiểu số, ngày |
| Truy vấn trên runtime field | Tính lúc truy vấn từ `_source` | Đánh chỉ mục trường |

Cấu hình `search.allow_expensive_queries: false` chặn hẳn các truy vấn loại này ở cấp cluster (hợp với cluster phục vụ người dùng cuối). Kiểu trường `wildcard` (Elasticsearch 7.9+) tối ưu cho tìm theo mẫu trên chuỗi dài, nhiều giá trị khác nhau (log, URL, mã): nó đánh chỉ mục n-gram ẩn bên dưới.

```flow
title: Wildcard ký tự đại diện ở đầu duyệt cả từ điển term
actors: admin-ui, Term dictionary sku, Postings sku, Kết quả
admin-ui -> Term dictionary sku: wildcard "*1000*" | Nhân viên tìm mọi mã chứa 1000.
Term dictionary sku -> Term dictionary sku: không có tiền tố cố định: không nhảy được tới đâu, duyệt từ term đầu tiên | Từ điển sắp theo thứ tự từ trái sang, chỉ giúp được khi biết phần đầu.
Term dictionary sku -> Term dictionary sku: kiểm tra 2.000.000 term của mọi segment
Term dictionary sku --> Postings sku: 1.800 term khớp mẫu
Postings sku -> Postings sku: gộp postings của 1.800 term thành một tập
Postings sku --> Kết quả: 2.100 document, mất 900 ms | Lặp lại cho mỗi phím gõ, mỗi nhân viên.
note Kết quả: trường wildcard hoặc n-gram biến việc này thành tra vài term: dưới 20 ms
```

## 4. Sử dụng trong thực tế

### 4.1 Truy vấn trang danh sách sản phẩm

```http
GET /products/_search
{
  "query": {
    "bool": {
      "must": [
        { "multi_match": { "query": "tai nghe sony", "type": "most_fields",
                           "fields": ["name^3", "name.folded"],
                           "minimum_should_match": "2<75%" } }
      ],
      "filter": [
        { "term":  { "category": "audio/headphones" } },
        { "terms": { "brand": ["sony", "jbl"] } },
        { "range": { "price": { "gte": 1000000, "lte": 10000000 } } },
        { "range": { "rating": { "gte": 4 } } },
        { "term":  { "in_stock": true } }
      ],
      "must_not": [ { "term": { "status": "hidden" } } ]
    }
  },
  "sort": ["_score", { "sku": "asc" }],
  "size": 24
}
```

Từng quyết định:

- Chỉ phần văn bản ở `must`; mọi bộ lọc người dùng chọn ở `filter`: không ảnh hưởng điểm, được cache. Ở ShopNow, chuyển từ "mọi thứ trong `must`" sang cấu trúc này giảm p95 từ 180 ms xuống 35 ms.
- `terms` cho thương hiệu chọn nhiều: một mệnh đề, khớp bất kỳ giá trị nào.
- `must_not` cho sản phẩm ẩn: chạy trong filter context.
- `minimum_should_match: "2<75%"`: truy vấn 1–2 từ phải khớp hết, dài hơn cho phép thiếu.

Biến thể: khi không có văn bản (người dùng chỉ duyệt danh mục), bỏ `must`, sắp theo `sold_30d` hoặc `created_at`; toàn bộ truy vấn chạy trong filter context, không tính điểm.

### 4.2 Truy vấn dài của người dùng

Truy vấn "tai nghe khong day sony chinh hang gia re" chứa những từ không mô tả sản phẩm ("chính hãng", "giá rẻ"). Cách xử lý của ShopNow:

```json
{ "match": { "name.folded": {
    "query": "tai nghe khong day sony chinh hang gia re",
    "minimum_should_match": "3<-1 5<60%" } } }
```

Với 8 từ, cần ít nhất 60% (4 từ): "tai nghe không dây sony" đủ để khớp. Thêm `should` với `match_phrase` để thưởng sản phẩm khớp đúng cụm "tai nghe không dây". Song song, đội tìm kiếm thu thập các cụm "chính hãng", "giá rẻ", "freeship" để loại khỏi truy vấn trước khi gửi (hoặc ánh xạ "giá rẻ" thành sắp xếp theo giá): xử lý ý định người dùng tốt hơn ép công thức khớp.

### 4.3 Ô tìm kiếm an toàn với `simple_query_string`

Nhân viên ở trang quản trị muốn cú pháp nâng cao ("sony -refurbished", "\"chống ồn\""). `query_string` ném lỗi 400 khi cú pháp sai (`(` không đóng), và cho phép truy vấn đắt (`*abc`):

```json
{ "simple_query_string": {
    "query": "sony -refurbished \"chống ồn\"",
    "fields": ["name^3", "description"],
    "default_operator": "and",
    "flags": "AND|OR|NOT|PHRASE|WHITESPACE|PRECEDENCE",
    "analyze_wildcard": false } }
```

Điểm quyết định: `simple_query_string` **bỏ qua** phần cú pháp sai thay vì lỗi; `flags` chỉ bật toán tử cần thiết (không bật `PREFIX`, `FUZZY` để tránh truy vấn đắt từ ô nhập tự do); `default_operator: and` cho trang quản trị (nhân viên muốn chính xác). Với khách hàng, dùng `match`/`multi_match`: không có cú pháp đặc biệt nào để người dùng vô tình kích hoạt.

### 4.4 Chịu lỗi gõ mà không làm loãng kết quả

```json
{ "bool": {
    "should": [
      { "match": { "name": { "query": "samsong galaxi", "operator": "and", "boost": 3 } } },
      { "match": { "name.folded": { "query": "samsong galaxi", "operator": "and",
                                    "fuzziness": "AUTO", "prefix_length": 1, "max_expansions": 20 } } }
    ],
    "minimum_should_match": 1 } }
```

Điểm quyết định:

- Mệnh đề chính xác có `boost: 3`: nếu người dùng gõ đúng, kết quả khớp đúng luôn đứng trên kết quả khớp gần đúng.
- `prefix_length: 1`: ký tự đầu phải đúng; vừa giảm số term mở rộng, vừa bớt khớp vô lý (thực tế người dùng hiếm khi gõ sai chữ đầu).
- `max_expansions: 20`: giới hạn chi phí trên từ điển lớn.

Kiểm chứng: bộ truy vấn sai chính tả thật lấy từ log ("samsong", "ipone", "xaomi"); đo tỉ lệ có kết quả và vị trí sản phẩm đúng. Gợi ý "Có phải bạn muốn tìm: samsung galaxy" dùng `term suggester` hoặc `phrase suggester` (bài [Tìm kiếm sản phẩm](elasticsearch-product-search)).

### 4.5 Tìm theo mã: thay `wildcard` trên `keyword`

Trang quản trị cần tìm mã sản phẩm hoặc mã đơn chứa một chuỗi con. Thay `wildcard` trên `keyword` (sự cố CPU ở mục 1.1) bằng kiểu trường `wildcard`:

```http
PUT /products-v3/_mapping
{ "properties": { "sku_search": { "type": "wildcard" } } }

GET /products/_search
{ "query": { "wildcard": { "sku_search": { "value": "*1000*" } } } }
```

Trường `wildcard` đánh chỉ mục n-gram (3 ký tự) của giá trị; truy vấn `*1000*` được biến thành tra các n-gram `100`, `000` rồi kiểm tra chính xác trên tập ứng viên nhỏ. Kết quả ở ShopNow: từ ~900 ms xuống dưới 20 ms. Biến thể khi chuỗi ngắn và tập giá trị vừa phải: trường `text` với tokenizer `ngram` (min 3, max 3) và truy vấn `match_phrase`.

### 4.6 Highlight đoạn khớp

```json
"highlight": {
  "fields": { "name": {}, "description": { "fragment_size": 120, "number_of_fragments": 1 } },
  "pre_tags": ["<em>"], "post_tags": ["</em>"]
}
```

Highlighter mặc định (`unified`) dùng offset từ postings nếu trường có `index_options: offsets`, hoặc phân tích lại văn bản từ `_source` nếu không. Với mô tả dài và nhiều kết quả, bật `offsets` cho `description` làm highlight nhanh hơn rõ rệt (đổi lại tăng kích thước index). Phía giao diện phải escape mọi nội dung khác trước khi chèn thẻ `<em>` (nội dung sản phẩm có thể chứa HTML do người bán nhập).

### 4.7 Dựng truy vấn động trong Java

Bộ lọc thay đổi theo lựa chọn người dùng; dựng `bool` từ các phần có mặt:

```java
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.json.JsonData;
import java.util.List;

Query buildListingQuery(ProductFilter f) {
    BoolQuery.Builder b = new BoolQuery.Builder();
    if (f.text() != null && !f.text().isBlank()) {
        b.must(m -> m.multiMatch(mm -> mm.query(f.text())
                .fields("name^3", "name.folded").minimumShouldMatch("2<75%")));
    }
    if (f.category() != null) b.filter(q -> q.term(t -> t.field("category").value(f.category())));
    if (!f.brands().isEmpty()) {
        List<FieldValue> brands = f.brands().stream().map(FieldValue::of).toList();
        b.filter(q -> q.terms(t -> t.field("brand").terms(v -> v.value(brands))));
    }
    if (f.minPrice() != null || f.maxPrice() != null) {
        b.filter(q -> q.range(r -> r.number(n -> {
            n.field("price");
            if (f.minPrice() != null) n.gte(f.minPrice().doubleValue());
            if (f.maxPrice() != null) n.lte(f.maxPrice().doubleValue());
            return n;
        })));
    }
    if (f.inStockOnly()) b.filter(q -> q.term(t -> t.field("in_stock").value(true)));
    b.mustNot(q -> q.term(t -> t.field("status").value("hidden")));
    return Query.of(q -> q.bool(b.build()));
}
```

Điểm quyết định: không bao giờ ghép chuỗi JSON từ input người dùng (vừa dễ lỗi, vừa là lỗ hổng tiêm truy vấn); builder có kiểu đảm bảo cấu trúc đúng. Danh sách thương hiệu giới hạn số phần tử ở tầng API (ví dụ tối đa 20). Cú pháp `range` số có khác nhau giữa các phiên bản Java client (8.15+ dùng `range(r -> r.number(...))`); kiểm tra theo phiên bản bạn dùng.

### 4.8 Đo bằng profile API

```http
GET /products/_search
{ "profile": true, "query": { ... } }
```

Kết quả cho mỗi shard: cây truy vấn đã viết lại (ví dụ `match` thành `BooleanQuery` của các `TermQuery`), thời gian từng nút chia theo `create_weight`, `build_scorer`, `next_doc`, `advance`, `score`, và thời gian collector. Cách đọc nhanh: nút nào chiếm phần lớn thời gian; `score` lớn là đang chấm điểm thứ không cần (chuyển sang filter); `build_scorer` lớn với `wildcard`/`fuzzy` là đang mở rộng nhiều term. Kibana có giao diện Search Profiler hiển thị trực quan. Profile thêm chi phí; chỉ bật khi điều tra.

### 4.9 Lọc theo quyền: filtered alias cho người bán

Trang quản lý sản phẩm của người bán chỉ được thấy sản phẩm của chính người bán đó. Đặt điều kiện `seller_id` trong code ở mọi truy vấn là cách dễ quên nhất (một lần quên là lộ dữ liệu của người bán khác). ShopNow dùng hai lớp:

```http
POST /_aliases
{ "actions": [ { "add": {
    "index": "products-v3", "alias": "products-seller-4821",
    "filter": { "term": { "seller_id": "4821" } },
    "routing": "4821" } } ] }
```

- **Filtered alias**: mọi truy vấn qua alias tự được thêm filter `seller_id`, chạy trong filter context nên được cache như mọi filter khác. Phù hợp khi số người bán vừa phải; với hàng chục nghìn người bán, mỗi alias là một mục trong cluster state, nên thay bằng lớp thứ hai.
- **Filter bắt buộc ở tầng truy cập dữ liệu**: lớp repository dựng `bool` luôn có `filter` `seller_id` lấy từ danh tính đã xác thực (không lấy từ tham số request), và test kiểm tra mọi phương thức truy vấn đều có filter đó.

Điểm quyết định: `routing: "4821"` trên alias chỉ đúng nếu document cũng được ghi với routing theo `seller_id` (khi đó truy vấn chỉ chạm một shard, nhanh hơn rõ với index nhiều shard); nếu index không dùng routing, bỏ dòng này đi. Elasticsearch có thêm document-level security trong các gói trả phí (vai trò có truy vấn giới hạn document); cơ chế bên dưới cũng là một filter được gắn vào mọi truy vấn.

Cách kiểm chứng: test tích hợp tạo sản phẩm của hai người bán, gọi mọi API tìm kiếm của người bán A, khẳng định không trả về sản phẩm nào của B, kể cả khi tham số request cố tình truyền `seller_id` của B.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bộ lọc đặt trong `must`

- **Triệu chứng:** trang danh sách chậm, điểm thay đổi khi người dùng chọn bộ lọc, sản phẩm khớp nhiều điều kiện "được cộng điểm".
- **Nguyên nhân gốc:** `term`, `range` trong `must`: được chấm điểm, không cache.
- **Khắc phục ngay:** chuyển sang `filter`.
- **Phòng ngừa:** quy ước code: chỉ văn bản người dùng gõ nằm trong query context; review truy vấn bằng profile.

### 5.2 `wildcard` đầu chuỗi làm cluster quá tải

- **Triệu chứng:** CPU 90% khi nhân viên tìm mã; truy vấn tìm kiếm của khách chậm theo.
- **Nguyên nhân gốc:** `wildcard: "*xyz*"` trên `keyword` duyệt toàn bộ từ điển.
- **Khắc phục ngay:** giới hạn tốc độ ô tìm của trang quản trị; `search.allow_expensive_queries: false` trên cluster phục vụ khách.
- **Phòng ngừa:** trường `wildcard` hoặc n-gram cho nhu cầu chuỗi con; tách cluster hoặc index cho công cụ nội bộ.

### 5.3 `operator: and` với truy vấn dài

- **Triệu chứng:** tỉ lệ "không có kết quả" 18%, tập trung ở truy vấn trên 5 từ.
- **Nguyên nhân gốc:** yêu cầu đủ mọi từ, kể cả "chính hãng", "giá rẻ".
- **Khắc phục ngay:** `minimum_should_match` theo độ dài.
- **Phòng ngừa:** theo dõi tỉ lệ không kết quả theo độ dài truy vấn.

### 5.4 `query_string` nhận văn bản tự do

- **Triệu chứng:** lỗi 400 khi người dùng gõ `(`, `:`, `/`; có người gõ `*` làm truy vấn rất chậm.
- **Nguyên nhân gốc:** `query_string` hiểu cú pháp Lucene đầy đủ và ném lỗi khi sai.
- **Khắc phục ngay:** chuyển sang `simple_query_string` hoặc `match`.
- **Phòng ngừa:** không đưa cú pháp truy vấn ra cho khách hàng.

### 5.5 Filter theo `now` không dùng được cache

- **Triệu chứng:** dashboard "đơn trong 15 phút qua" chậm dù dữ liệu nhỏ; cache hit rate gần 0.
- **Nguyên nhân gốc:** `range: {gte: "now-15m"}` khác nhau ở mỗi mili giây, mỗi request là một filter mới.
- **Khắc phục ngay:** làm tròn `now-15m/m`.
- **Phòng ngừa:** quy ước làm tròn thời gian trong mọi filter lặp lại.

:::pitfall Dùng `fuzziness` mà không có mệnh đề khớp chính xác
Chỉ có truy vấn fuzzy thì kết quả gần đúng và đúng chính xác có điểm ngang nhau, có khi kết quả gần đúng còn cao hơn (term hiếm hơn). Người gõ đúng "iphone" thấy "iphone" lẫn với "phone" và "ipone". Luôn kèm mệnh đề chính xác có boost cao hơn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách viết điều kiện | Điểm | Cache | Tốc độ |
|---|---|---|---|
| `bool.must` | Có | Không | Chậm hơn |
| `bool.filter` | Không | Có (theo segment) | Nhanh |
| `constant_score.filter` | Điểm cố định | Có | Nhanh |
| `post_filter` | Không | Không | Chạy sau aggregation (bài [Aggregation](elasticsearch-aggregations)) |

| Nhu cầu | Cách nên dùng | Tránh |
|---|---|---|
| Ô tìm của khách | `match`/`multi_match` + `minimum_should_match` | `query_string` |
| Gõ sai chính tả | `fuzziness: AUTO` + mệnh đề chính xác | Chỉ fuzzy |
| Tiền tố khi gõ | Edge n-gram, `search_as_you_type` | `prefix` ngắn |
| Chuỗi con trong mã | Trường `wildcard`, n-gram | `wildcard` đầu chuỗi trên `keyword` |
| Lọc theo thời gian | `range` với `now` làm tròn | `now` chính xác |

## 7. Góc phỏng vấn

:::interview "Query context và filter context khác nhau thế nào? Vì sao filter nhanh hơn?"
Query context trả lời "khớp tới mức nào" và tính `_score` (BM25); filter context trả lời có/không, không tính điểm. Filter nhanh hơn vì không đọc tần suất và norms để chấm điểm, và kết quả được cache trong node query cache dưới dạng bitset cho từng segment (chỉ segment đủ lớn, filter dùng lặp lại), segment bất biến nên bitset đúng tới khi merge; lần sau giao bitset với postings gần như miễn phí. Mệnh đề trong `bool.filter`, `must_not`, `constant_score` chạy trong filter context. Quy tắc: văn bản người dùng gõ vào `must`/`should`, mọi điều kiện cứng vào `filter`, làm tròn `now` để filter thời gian dùng được cache.
:::

:::interview "bool query: must, should, filter, must_not; minimum_should_match; các kiểu multi_match."
`must` phải khớp và tính điểm; `should` cộng điểm, và bắt buộc ít nhất một khi không có `must`/`filter`; `filter` phải khớp, không điểm, cache được; `must_not` loại trừ, chạy như filter. Lucene giao các mệnh đề bằng iterator id tăng dần, chọn mệnh đề rẻ nhất dẫn đường và nhảy các mệnh đề khác bằng skip list. `minimum_should_match` đặt số hoặc phần trăm mệnh đề `should` (hoặc term của `match`) phải khớp, có biểu thức điều kiện như `2<75%` để truy vấn ngắn chính xác, truy vấn dài khoan dung. `multi_match`: `best_fields` lấy trường tốt nhất, `most_fields` cộng điểm các trường, `cross_fields` coi các trường như một khi thông tin trải nhiều trường, `phrase`/`bool_prefix` cho cụm từ và gõ dở.
:::

## Key takeaways

- Truy vấn lá là iterator trên id document; `bool` kết hợp iterator bằng giao, hợp, loại trừ, dẫn đường bằng mệnh đề rẻ nhất.
- Văn bản người dùng gõ vào query context; mọi điều kiện cứng vào `filter` để không chấm điểm và được cache theo segment.
- `minimum_should_match` theo độ dài truy vấn cân bằng giữa không kết quả và kết quả loãng.
- Fuzzy luôn đi kèm mệnh đề chính xác có boost cao hơn, giới hạn bằng `prefix_length` và `max_expansions`.
- Tránh `wildcard` đầu chuỗi, `regexp`, `prefix` ngắn, `query_string` cho người dùng; thay bằng cấu trúc đánh chỉ mục phù hợp và đo bằng profile API.
