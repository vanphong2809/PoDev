---
id: art-elasticsearch-search-execution
slug: elasticsearch-search-execution
title: "Một search request chạy thế nào: query then fetch, phân trang sâu, routing"
summary: "Search request chạy trên cluster thế nào: coordinating node, chọn bản sao, can_match, query phase và fetch phase, cache; vì sao from+size sâu đắt và cách dùng search_after với point in time; routing, timeout."
topic: elasticsearch
subtopic: "Nâng cao"
level: advanced
readTimeMin: 29
tags: [elasticsearch, query-then-fetch, deep-pagination, search-after, point-in-time, routing, adaptive-replica-selection]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-05, q-elasticsearch-26]
relatedArticles: [elasticsearch-crud-search-basics, elasticsearch-bm25, elasticsearch-query-dsl, elasticsearch-aggregations, elasticsearch-why-fast, elasticsearch-shards-sizing]
---

Bên trong một shard, Lucene có đủ đường tắt để tìm nhanh (bài [Vì sao nhanh](elasticsearch-why-fast)). Nhưng một index thường có nhiều shard trên nhiều node, và một request chạm vào nhiều index qua alias. Phần còn lại của thời gian phản hồi nằm ở tầng phân tán: chọn bản sao nào để hỏi, gộp kết quả từ hàng chục shard, lấy nội dung document, và đối phó với shard chậm hoặc lỗi. Tầng này cũng là nơi giải thích vì sao trang thứ 500 của kết quả tìm kiếm có thể làm sập một node, và vì sao một trang quản trị chỉ cần thêm `routing` là nhanh gấp mười. Bài này theo một search request từ lúc tới cluster tới lúc trả về.

## 1. Tổng quan: thực thi search phân tán là gì và tại sao cần hiểu

Mục này trả lời: một request tìm kiếm phải làm những việc gì ngoài việc tìm trong từng shard, và những việc đó tốn ở đâu.

### 1.1 Vấn đề cần giải quyết

Những vấn đề ở **ShopNow**:

- Một bot thu thập dữ liệu duyệt trang danh sách tới trang 400 (`from=9600`); mỗi request như vậy chiếm vài trăm MB bộ nhớ trên coordinating node, node bị GC dài.
- Xuất toàn bộ 2 triệu sản phẩm ra file bằng `from/size` lỗi "Result window is too large".
- Trang quản trị của người bán chậm (index đơn hàng 12 shard) dù mỗi người bán chỉ có vài nghìn đơn.
- Thỉnh thoảng một request trả về kết quả thiếu mà ứng dụng không hay biết: một shard timeout.
- Người dùng chuyển sang trang 2 thì thấy lại một sản phẩm đã có ở trang 1.

### 1.2 Thực thi search phân tán là gì

Một search request đi qua các bước:

1. **Coordinating node** (node nhận request) xác định index và shard liên quan (qua alias, mẫu tên index, routing).
2. **Lọc shard** (can_match): bỏ những shard chắc chắn không có kết quả (ví dụ index log của tháng không nằm trong khoảng thời gian).
3. **Chọn bản sao**: với mỗi shard còn lại, chọn primary hoặc một replica để hỏi.
4. **Query phase**: mỗi shard tìm cục bộ, trả về **id, điểm (hoặc giá trị sắp xếp)** của top `from + size` và kết quả aggregation trung gian.
5. **Reduce**: coordinating node gộp, giữ top `from + size` toàn cục, cắt lấy `size` kết quả của trang.
6. **Fetch phase**: hỏi lại đúng những shard giữ các document của trang để lấy `_source`, highlight, trường.
7. Trả về client.

Hình dung một tổng đài hỏi giá 10 cửa hàng chi nhánh: tổng đài gọi mọi chi nhánh còn mở cửa (can_match), mỗi chi nhánh báo lại mã của 5 sản phẩm rẻ nhất (query phase); tổng đài so sánh, chọn ra 5 sản phẩm rẻ nhất toàn hệ thống (reduce), rồi gọi lại đúng các chi nhánh có những sản phẩm đó để lấy mô tả chi tiết (fetch). Muốn biết sản phẩm rẻ thứ 5.000 đến 5.005 thì mỗi chi nhánh phải báo 5.005 sản phẩm.

### 1.3 Dùng để làm gì

Hiểu cơ chế này để:

- Thiết kế phân trang cho giao diện, API và xuất dữ liệu.
- Giảm số shard bị hỏi (routing, index theo thời gian).
- Xử lý shard chậm, lỗi, timeout có kiểm soát.
- Dùng cache đúng cách.
- Giữ thứ tự kết quả ổn định giữa các trang.

### 1.4 Khi nào cần đào sâu

Khi index có nhiều shard, khi có phân trang sâu hoặc xuất dữ liệu, khi dữ liệu nhiều người thuê (người bán, khách hàng doanh nghiệp), khi cluster lớn có node không đồng đều, và khi SLO yêu cầu p99 thấp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Vì sao Elasticsearch nhanh](elasticsearch-why-fast).

- **Mục 2**: thuật ngữ.
- **Mục 3**: coordinating node và lọc shard; chọn bản sao; query phase; reduce; fetch phase; phân trang sâu; `search_after` và point in time; cache; timeout và kết quả một phần; routing.
- **Mục 4**: đọc thông tin shard, "xem thêm" bằng `search_after`, xuất dữ liệu bằng PIT, giới hạn phân trang, routing cho người bán, xử lý kết quả một phần, giữ thứ tự ổn định, gắn nguồn truy vấn.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Coordinating node** | Node nhận request, điều phối và gộp | Mọi node |
| **can_match** | Pha lọc trước, bỏ shard không thể khớp | Tự động khi đủ điều kiện |
| **Adaptive replica selection** | Chọn bản sao theo độ bận của node | Bật |
| **Query phase** | Mỗi shard tìm top `from + size` | — |
| **Fetch phase** | Lấy nội dung các document của trang | — |
| **`max_result_window`** | Giới hạn `from + size` | 10.000 |
| **`search_after`** | Phân trang theo giá trị sắp xếp của kết quả cuối | — |
| **Point in time (PIT)** | Ảnh chụp dữ liệu giữ cố định cho nhiều request | `keep_alive` do client đặt |
| **Scroll** | Cơ chế duyệt cũ, giữ ngữ cảnh tìm kiếm | Không khuyến nghị cho phân trang |
| **`preference`** | Gợi ý chọn bản sao | — |
| **Routing** | Giá trị quyết định shard của document | `_id` |
| **`allow_partial_search_results`** | Trả về khi có shard lỗi | `true` |

**Mô hình tư duy:** chi phí của một search request ≈ **số shard bị hỏi × công việc mỗi shard** + **lượng dữ liệu gom về coordinating node**. Công việc mỗi shard do cấu trúc Lucene quyết định; hai thành phần còn lại do thiết kế phân trang, routing và số shard quyết định. Phân trang sâu đắt vì nó làm phình thành phần thứ hai; routing nhanh vì nó thu nhỏ thành phần thứ nhất.

## 3. Cơ chế hoạt động

Mục này theo request qua từng pha, rồi đi sâu vào phân trang, cache, lỗi và routing.

### 3.1 Coordinating node và lọc shard

1. Request tới một node bất kỳ (thường qua load balancer hoặc client có danh sách node). Node đó là coordinating node cho request này.
2. Phân giải tên: alias, mẫu `logs-app-*`, data stream thành danh sách index cụ thể, rồi thành danh sách shard. Nếu request có `routing`, chỉ giữ shard tương ứng.
3. **can_match**: trước khi chạy truy vấn thật, coordinating node có thể hỏi nhanh mỗi shard "có thể có kết quả không", dựa trên metadata rẻ (ví dụ khoảng min/max của trường thời gian trong shard so với `range` của truy vấn). Elasticsearch chạy pha này khi số shard lớn (mặc định từ 128 shard trở lên, `pre_filter_shard_size`), hoặc khi có index chỉ đọc, hoặc khi truy vấn có sắp xếp cho phép bỏ qua. Shard trả lời "không" bị bỏ khỏi query phase.

Hệ quả thực tế: dữ liệu theo thời gian chia thành index theo ngày/tháng (hoặc data stream) cho phép truy vấn "24 giờ qua" chỉ chạm vài shard dù tổng có hàng nghìn.

### 3.2 Chọn bản sao: adaptive replica selection

Mỗi shard có primary và replica; bản nào cũng trả lời được. Mặc định (từ Elasticsearch 7) dùng **adaptive replica selection** (ARS):

1. Mỗi node theo dõi, cho từng node khác: thời gian phản hồi gần đây, thời gian phục vụ ở phía node kia, độ dài hàng đợi search của nó.
2. Với mỗi shard, chọn bản sao trên node có điểm xếp hạng tốt nhất (nhanh, ít hàng đợi).
3. Node đang GC, đang merge nặng, hay ở máy yếu hơn tự nhận ít request hơn.

`preference` ghi đè: `_local` (ưu tiên bản sao trên chính node), `_only_nodes:...`, hoặc một chuỗi tuỳ ý (id phiên người dùng) để cùng chuỗi luôn đi tới cùng bản sao (giữ thứ tự ổn định, bài [BM25](elasticsearch-bm25)).

### 3.3 Query phase

Mỗi shard được hỏi:

1. Chạy truy vấn trên mọi segment của nó (Lucene), dùng một **hàng đợi ưu tiên** kích thước `from + size` để giữ top theo điểm hoặc theo giá trị sắp xếp.
2. Tính aggregation trên tập khớp.
3. Trả về: với mỗi kết quả trong top `from + size`: id nội bộ (shard, document), điểm, giá trị sắp xếp; cộng kết quả aggregation trung gian, tổng số kết quả (theo `track_total_hits`).

Không có `_source` nào được đọc ở pha này.

### 3.4 Reduce

Coordinating node nhận danh sách từ N shard:

1. **Gộp có thứ tự** N danh sách đã sắp (mỗi danh sách `from + size` phần tử), giữ top `from + size` toàn cục.
2. Bỏ `from` phần tử đầu, giữ `size` phần tử của trang.
3. Gộp aggregation (bài [Aggregation](elasticsearch-aggregations)).

Với rất nhiều shard, Elasticsearch gộp **từng đợt** khi kết quả về (`batched_reduce_size`, mặc định 512 shard mỗi đợt) để không giữ mọi kết quả trung gian trong bộ nhớ cùng lúc.

### 3.5 Fetch phase

1. Với `size` document của trang, coordinating node nhóm theo shard và gửi yêu cầu fetch tới đúng **bản sao đã trả lời ở query phase** (để id nội bộ còn đúng).
2. Mỗi shard đọc stored fields (`_source` nén), tính highlight, lấy `fields`/`docvalue_fields`, `inner_hits`.
3. Coordinating node ghép và trả về.

```flow
title: Query then fetch trên 3 shard, chọn bản sao theo độ bận
actors: Coordinating node, Shard 0 (replica trên node 3), Shard 1 (primary trên node 1), Shard 2 (replica trên node 2)
Coordinating node -> Coordinating node: phân giải alias products → 3 shard; ARS chọn bản sao ít bận nhất cho mỗi shard | Node 2 đang merge nên shard 1 dùng primary trên node 1.
Coordinating node -> Shard 0 (replica trên node 3): query phase: top 24 (from 0, size 24)
Coordinating node -> Shard 1 (primary trên node 1): query phase: top 24
Coordinating node -> Shard 2 (replica trên node 2): query phase: top 24
Shard 0 (replica trên node 3) --> Coordinating node: 24 cặp (id, điểm) + aggregation trung gian | Không đọc _source.
Shard 1 (primary trên node 1) --> Coordinating node: 24 cặp (id, điểm) + aggregation trung gian
Shard 2 (replica trên node 2) --> Coordinating node: 24 cặp (id, điểm) + aggregation trung gian
Coordinating node -> Coordinating node: gộp 72 ứng viên, giữ top 24; gộp aggregation
Coordinating node -> Shard 0 (replica trên node 3): fetch 9 document | Hỏi đúng bản sao đã trả lời query phase.
Coordinating node -> Shard 1 (primary trên node 1): fetch 15 document
Shard 0 (replica trên node 3) --> Coordinating node: _source và highlight
Coordinating node --> Coordinating node: ghép 24 kết quả theo thứ tự và trả về client
```

Hệ quả thực tế: thời gian request ≈ shard chậm nhất ở query phase + shard chậm nhất ở fetch phase. Một node yếu hoặc một shard quá lớn kéo cả request; ARS giảm, không xoá được ảnh hưởng đó.

### 3.6 Phân trang sâu

Với `from = 9.600`, `size = 24` trên 6 shard:

1. Mỗi shard phải giữ top **9.624** trong hàng đợi và gửi về 9.624 cặp (id, điểm/sort).
2. Coordinating node nhận **57.744** phần tử, gộp, bỏ 9.600 phần tử đầu, giữ 24.
3. Bộ nhớ và CPU tỉ lệ với `số shard × (from + size)`; với nhiều request như vậy cùng lúc (bot), coordinating node hết bộ nhớ.

Vì thế `index.max_result_window` (10.000) chặn `from + size` lớn hơn. Nâng giới hạn này lên là cách sai.

### 3.7 `search_after` và point in time

**`search_after`** phân trang theo **vị trí** thay vì theo **số thứ tự**:

1. Sắp xếp theo một bộ tiêu chí **duy nhất toàn phần** (ví dụ `_score`, rồi `sku`), để không có hai kết quả bằng nhau.
2. Trang đầu: không có `search_after`.
3. Trang sau: gửi `search_after` = giá trị sắp xếp của kết quả cuối trang trước.
4. Mỗi shard chỉ cần tìm top `size` **sau** vị trí đó: hàng đợi luôn kích thước `size`, không phụ thuộc trang thứ mấy.

Vấn đề còn lại: giữa hai request, dữ liệu có thể thay đổi (refresh, document mới), làm kết quả lặp hoặc sót. **Point in time** (PIT) giữ một ảnh chụp:

1. `POST /products/_pit?keep_alive=2m` trả về `id` của PIT.
2. Các request search dùng `pit: {id, keep_alive}` thay cho tên index; chúng nhìn cùng tập segment như lúc mở PIT, bất kể refresh sau đó.
3. Với PIT, Elasticsearch tự thêm tiêu chí phụ ẩn `_shard_doc` để thứ tự toàn phần, nên `search_after` an toàn.
4. Đóng PIT khi xong (`DELETE /_pit`); PIT mở giữ segment cũ không bị xoá sau merge, tốn đĩa và file handle.

```flow
title: Phân trang sâu: from=9990 buộc mỗi shard trả 10.000; search_after với PIT chỉ cần 10
actors: export-job, Coordinating node, Mỗi shard (6 shard), Bộ nhớ coordinating
export-job -> Coordinating node: from 9990, size 10
Coordinating node -> Mỗi shard (6 shard): giữ top 10.000 trong hàng đợi
Mỗi shard (6 shard) --> Bộ nhớ coordinating: 6 × 10.000 cặp (id, sort) | Gộp 60.000 phần tử để lấy 10.
Bộ nhớ coordinating --> export-job: 10 kết quả, tốn nhiều bộ nhớ và CPU | from + size > 10.000 thì bị từ chối.
export-job -> Coordinating node: mở PIT keep_alive 2m, sort [_score, sku]
Coordinating node -> Mỗi shard (6 shard): search_after [7.42, "SKU-88120"], size 10
Mỗi shard (6 shard) --> Bộ nhớ coordinating: 6 × 10 cặp | Chỉ những kết quả sau vị trí đã cho.
Bộ nhớ coordinating --> export-job: 10 kết quả, chi phí như trang đầu tiên
note export-job: PIT giữ ảnh chụp cố định: không lặp, không sót khi dữ liệu thay đổi giữa các trang
```

**Scroll** là cơ chế cũ cho cùng mục đích (giữ ngữ cảnh tìm kiếm trên mỗi shard). Elastic khuyến nghị PIT với `search_after` cho duyệt sâu và xuất dữ liệu; scroll vẫn hoạt động nhưng giữ tài nguyên theo từng request scroll và không phù hợp cho phân trang người dùng.

Hạn chế của `search_after`: không nhảy thẳng tới trang 37, chỉ "trang tiếp". Giao diện cho khách thường chỉ cần "xem thêm" hoặc giới hạn số trang (mục 4.4).

### 3.8 Cache trên đường đi

| Cache | Lưu gì | Khi nào dùng | Vô hiệu khi |
|---|---|---|---|
| Node query cache | Bitset của filter theo segment | Filter lặp lại, segment đủ lớn | Segment bị merge |
| Shard request cache | Kết quả của shard cho cả request | Mặc định với `size: 0` | Refresh có thay đổi |
| Page cache (hệ điều hành) | File segment | Mọi lần đọc | Bị đẩy ra khi thiếu RAM |

Shard request cache dùng **toàn bộ JSON request** làm khoá: hai request khác thứ tự trường hoặc có `now` chưa làm tròn là hai khoá khác nhau. Có thể bật cho request có `size > 0` bằng `request_cache=true`, nhưng chỉ có ý nghĩa với dữ liệu ít refresh.

### 3.9 Timeout, lỗi shard và kết quả một phần

- `timeout` trong request: mỗi shard dừng thu thập kết quả sau khoảng thời gian đó (theo cách "cố gắng hết sức": kiểm tra định kỳ, không ngắt ngay giữa một thao tác), trả về những gì đã có; phản hồi có `timed_out: true`.
- Shard lỗi hoặc không có bản sao nào sẵn sàng: với `allow_partial_search_results: true` (mặc định), request vẫn trả về 200 kèm `_shards.failed > 0` và `_shards.failures`.
- Client đóng kết nối HTTP: Elasticsearch 8 huỷ task tìm kiếm tương ứng, giải phóng tài nguyên (không còn chạy "mồ côi" như trước).
- Thread pool `search` có hàng đợi giới hạn (mặc định 1.000); đầy thì từ chối với 429.

Hệ quả thực tế: kết quả "thiếu" ở mục 1.1 là kết quả một phần không được kiểm tra. API phải đọc `_shards.failed` và `timed_out`.

### 3.10 Routing để giảm số shard bị hỏi

Mặc định document vào shard theo `hash(_id)`; truy vấn phải hỏi mọi shard. Nếu ghi với `routing=<giá trị>` (ví dụ `seller_id`), mọi document của người bán đó vào **cùng một shard**, và truy vấn với cùng `routing` chỉ hỏi **một shard**:

1. Ít shard bị hỏi: ít luồng, ít mạng, p99 thấp hơn (shard chậm nhất là chính nó).
2. Thống kê chấm điểm và `terms` aggregation trong phạm vi người bán chính xác (một shard).
3. Rủi ro: người bán lớn làm shard lệch kích thước (hot shard). `index.routing_partition_size` cho phép rải mỗi giá trị routing ra một nhóm nhỏ shard thay vì một.
4. Phải dùng routing **nhất quán** ở mọi thao tác ghi, đọc theo id, xoá; quên routing khi GET theo id là không tìm thấy document (nó nằm ở shard khác). `_routing: {required: true}` trong mapping buộc mọi thao tác phải có.

## 4. Sử dụng trong thực tế

### 4.1 Đọc thông tin shard trong phản hồi

```json
{
  "took": 23,
  "timed_out": false,
  "_shards": { "total": 6, "successful": 6, "skipped": 0, "failed": 0 },
  "hits": { "total": { "value": 10000, "relation": "gte" }, "max_score": 9.8, "hits": [ ... ] }
}
```

- `took`: mili giây tính ở phía Elasticsearch (không gồm mạng tới client); so với thời gian đo ở ứng dụng để biết phần tốn ngoài Elasticsearch.
- `_shards.skipped`: số shard bị can_match loại; với index theo thời gian, con số này lớn là tốt.
- `_shards.failed`: khác 0 là kết quả **không đầy đủ**.

Với truy vấn chậm, thêm `"profile": true` để thấy thời gian từng shard ở query phase và fetch phase; shard nào luôn chậm hơn các shard khác là dấu hiệu shard quá lớn hoặc node có vấn đề.

### 4.2 "Xem thêm" trên mobile bằng `search_after`

Ứng dụng mobile hiển thị danh sách cuộn vô hạn:

```http
GET /products/_search
{
  "size": 20,
  "query": { "bool": { "must": [ { "match": { "name": "tai nghe" } } ],
                       "filter": [ { "term": { "in_stock": true } } ] } },
  "sort": [ { "_score": "desc" }, { "sku": "asc" } ],
  "search_after": [ 7.4213, "SKU-88120" ]
}
```

Phía API trả về cho client một **con trỏ** mờ (base64 của `[_score, sku]` của kết quả cuối), client gửi lại ở lần "xem thêm":

```java
import java.util.Base64;
import java.util.List;

record Cursor(double score, String sku) {
    String encode() {
        return Base64.getUrlEncoder().encodeToString((score + "|" + sku).getBytes());
    }
    static Cursor decode(String token) {
        String[] p = new String(Base64.getUrlDecoder().decode(token)).split("\\|", 2);
        return new Cursor(Double.parseDouble(p[0]), p[1]);
    }
    List<Object> searchAfter() { return List.of(score, sku); }
}
```

Điểm quyết định:

- Tiêu chí phụ `sku` bảo đảm thứ tự toàn phần; thiếu nó, các sản phẩm cùng điểm có thể bị lặp hoặc sót giữa hai lần.
- Không dùng PIT cho người dùng cuối: hàng triệu phiên mở PIT là hàng triệu ảnh chụp giữ segment. Chấp nhận khả năng nhỏ một sản phẩm bị lặp khi dữ liệu thay đổi giữa hai lần cuộn; client loại trùng theo `sku`.
- Con trỏ mờ: client không tự dựng giá trị, API có thể đổi tiêu chí sắp xếp mà không phá client.

### 4.3 Xuất toàn bộ sản phẩm bằng PIT

Job xuất 2 triệu sản phẩm cho đối tác:

```java
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.Time;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import java.util.List;

void exportAll(ExportWriter out) throws IOException {
    String pitId = es.openPointInTime(p -> p.index("products").keepAlive(Time.of(t -> t.time("2m")))).id();
    try {
        List<FieldValue> after = null;
        while (true) {
            final String pid = pitId;
            final List<FieldValue> sa = after;
            SearchResponse<ProductDoc> resp = es.search(s -> {
                s.size(2000)
                 .pit(p -> p.id(pid).keepAlive(Time.of(t -> t.time("2m"))))
                 .sort(so -> so.field(f -> f.field("sku").order(SortOrder.Asc)))
                 .query(q -> q.term(t -> t.field("status").value("ACTIVE")));
                if (sa != null) s.searchAfter(sa);
                return s;
            }, ProductDoc.class);
            List<Hit<ProductDoc>> hits = resp.hits().hits();
            if (hits.isEmpty()) break;
            hits.forEach(h -> out.write(h.source()));
            after = hits.get(hits.size() - 1).sort();
            if (resp.pitId() != null) pitId = resp.pitId();              // PIT id có thể đổi
        }
    } finally {
        final String pid = pitId;
        es.closePointInTime(c -> c.id(pid));                             // giải phóng ảnh chụp
    }
}
```

Điểm quyết định:

- Sắp theo `sku` (không theo điểm): xuất không cần độ liên quan; sắp theo trường có doc values rẻ hơn.
- `keep_alive: 2m` được gia hạn ở **mỗi** request: chỉ cần đủ cho một trang, không phải cả job.
- `finally` đóng PIT: job lỗi giữa chừng không để lại ảnh chụp giữ segment tới hết hạn.
- Ảnh chụp nhất quán: sản phẩm cập nhật trong lúc xuất không bị lặp hay sót; file xuất phản ánh dữ liệu tại thời điểm mở PIT.

### 4.4 Giới hạn phân trang ở giao diện web

Trang web cần số trang (1, 2, 3...). ShopNow giới hạn ở 50 trang × 24 sản phẩm (`from + size ≤ 1.200`), hiển thị "Hiển thị 1.200 kết quả đầu tiên, hãy thêm bộ lọc để thu hẹp" khi người dùng tới trang cuối. Kết hợp:

- API từ chối `page > 50` với 400 thay vì chuyển lỗi của Elasticsearch.
- Rate limit cho các IP duyệt trang tuần tự số lượng lớn (dấu hiệu bot), bài [Rate limiter](distributed-rate-limiter).
- Đối tác cần toàn bộ dữ liệu được cấp API xuất riêng (mục 4.3), không thu thập qua trang tìm kiếm.

Dữ liệu từ log tìm kiếm: hơn 99% phiên không vượt trang 5; giới hạn 50 trang không ảnh hưởng người dùng thật.

### 4.5 Routing cho trang quản trị người bán

Index `orders` có 12 shard; mỗi truy vấn của người bán hỏi cả 12. Chuyển sang routing theo `seller_id`:

```http
PUT /orders-v2
{
  "settings": { "number_of_shards": 12, "index.routing_partition_size": 2 },
  "mappings": { "_routing": { "required": true },
                "properties": { "seller_id": { "type": "keyword" } } }
}

PUT /orders-v2/_doc/ORD-901?routing=4821
{ "order_id": "ORD-901", "seller_id": "4821", "total": 450000, "created_at": "2026-11-14T02:00:00Z" }

GET /orders-v2/_search?routing=4821
{ "query": { "bool": { "filter": [ { "term": { "seller_id": "4821" } } ] } },
  "sort": [ { "created_at": "desc" } ], "size": 50 }
```

Điểm quyết định:

- `routing_partition_size: 2`: mỗi người bán rải trên 2 shard (thay vì 1), giảm lệch kích thước do người bán lớn; truy vấn hỏi 2 shard thay vì 12.
- Vẫn giữ filter `seller_id`: routing chỉ chọn shard, không lọc document; shard đó chứa đơn của nhiều người bán khác.
- `_routing.required`: thiếu routing khi ghi, đọc, xoá là lỗi ngay thay vì document "biến mất".

Kết quả ở ShopNow: p95 trang đơn hàng người bán từ 140 ms xuống 25 ms; tải CPU của cluster cho tác vụ này giảm khoảng 5 lần.

### 4.6 Xử lý kết quả một phần ở API

```java
SearchResponse<ProductDoc> resp = es.search(s -> s.index("products")
        .timeout("800ms")
        .allowPartialSearchResults(true)
        .query(query).size(24), ProductDoc.class);

boolean partial = resp.timedOut() || resp.shards().failed().intValue() > 0;
if (partial) {
    meters.counter("search.partial", "reason", resp.timedOut() ? "timeout" : "shard_failure").increment();
    log.warn("Kết quả một phần: failed={} timedOut={}", resp.shards().failed(), resp.timedOut());
}
return SearchPage.of(resp, partial);   // giao diện có thể hiển thị "một số kết quả có thể chưa đầy đủ"
```

Điểm quyết định: với trang tìm kiếm của khách, trả về kết quả một phần nhanh tốt hơn lỗi; nhưng phải **đếm và cảnh báo** (một shard lỗi kéo dài là sự cố). Với API nội bộ cần đầy đủ (đối soát, xuất dữ liệu), đặt `allow_partial_search_results=false` để lỗi rõ ràng.

### 4.7 Gắn nguồn truy vấn và đọc slow log

Mỗi service gửi header `X-Opaque-Id` (ví dụ `search-api:listing`, `admin:seller-orders`):

```http
PUT /products/_settings
{ "index.search.slowlog.threshold.query.warn": "500ms",
  "index.search.slowlog.threshold.query.info": "200ms",
  "index.search.slowlog.threshold.fetch.warn": "200ms" }
```

Slow log ghi theo **shard**, tách query phase và fetch phase, kèm `X-Opaque-Id` và nội dung truy vấn. Fetch chậm thường do `_source` lớn hoặc highlight trên trường dài; query chậm thì quay về profile. `GET /_tasks?actions=*search*&detailed` liệt kê các search đang chạy kèm `X-Opaque-Id` để tìm và huỷ request đang làm nặng cluster.

### 4.8 Shard request cache cho dashboard

Dashboard "đơn theo trạng thái trong hôm nay" được 200 nhân viên mở và tự làm mới mỗi 30 giây. Mỗi lần là một aggregation trên index `orders` 12 shard. Request được viết để trúng **shard request cache**:

```http
GET /orders/_search?request_cache=true
{
  "size": 0,
  "query": { "range": { "created_at": { "gte": "now/d", "time_zone": "Asia/Ho_Chi_Minh" } } },
  "aggs": { "by_status": { "terms": { "field": "status" } } }
}
```

Cơ chế:

1. Khoá cache là toàn bộ request (sau khi chuẩn hoá) cộng shard; giá trị là kết quả của shard đó.
2. `size: 0` đủ điều kiện cache mặc định; `request_cache=true` chỉ để ghi rõ ý định.
3. `now/d` làm tròn về đầu ngày: mọi request trong ngày có cùng khoá. Với `now` chưa làm tròn, kết quả phụ thuộc từng thời điểm nên cache gần như vô dụng (Elasticsearch cũng có thể bỏ qua cache cho request như vậy).
4. Shard **refresh có thay đổi** làm mục cache của shard đó vô hiệu; shard không thay đổi (đơn của các tháng cũ nếu index theo tháng) giữ cache mãi.

Điểm quyết định: `orders` refresh mỗi giây khi có đơn mới, nên cache của index đang ghi sống rất ngắn; ShopNow đặt `refresh_interval: 10s` cho index đơn hàng (dashboard trễ tối đa 10 giây là chấp nhận được), và tách đơn theo tháng (`orders-2026.11`), để truy vấn "30 ngày qua" dùng lại cache của các index tháng cũ không còn thay đổi. Theo dõi hiệu quả qua `GET /_nodes/stats/indices/request_cache`: `hit_count`, `miss_count`, `evictions`; kích thước mặc định 1% heap.

### 4.9 Truy vấn dài: async search

Đội phân tích chạy truy vấn trên 12 tháng log (hàng nghìn shard) mất vài phút; giữ kết nối HTTP mở lâu vậy dễ bị cắt bởi proxy, và client không biết tiến độ. **Async search** tách việc gửi và việc lấy kết quả:

```http
POST /logs-app-*/_async_search?wait_for_completion_timeout=2s&keep_on_completion=true&keep_alive=1h
{
  "size": 0,
  "query": { "range": { "@timestamp": { "gte": "now-365d/d" } } },
  "aggs": { "errors_per_service": { "terms": { "field": "service", "size": 50 } } }
}
```

Phản hồi trong 2 giây: nếu chưa xong, trả `id` cùng `is_running: true` và **kết quả một phần** đã gộp từ những shard xong trước. Client hỏi lại bằng `GET /_async_search/<id>` cho tới khi `is_running: false`; kết quả được giữ tới `keep_alive` rồi tự xoá, hoặc xoá chủ động bằng `DELETE`.

Điểm quyết định:

- Kết quả một phần cập nhật dần cho phép giao diện hiển thị tiến độ (shard đã xong / tổng) và số liệu tạm.
- Kết quả cuối được lưu vào index hệ thống `.async-search`; truy vấn lớn với aggregation lớn tốn chỗ ở đó, nên `keep_alive` vừa đủ.
- Cùng với can_match (bỏ shard ngoài khoảng thời gian) và một nhóm node riêng cho dữ liệu cũ (bài [Shard và sizing](elasticsearch-shards-sizing)), truy vấn phân tích dài không làm chậm tìm kiếm của khách.

Kiểm chứng: `GET /_async_search/status/<id>` cho biết số shard đã hoàn tất, số lỗi; so sánh tổng thời gian với cách gọi đồng bộ trên staging để chắc chắn không có shard nào bị bỏ qua ngoài dự kiến.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bot phân trang sâu làm coordinating node hết bộ nhớ

- **Triệu chứng:** heap coordinating node dao động mạnh, GC dài, một số request tìm kiếm lỗi; log có nhiều request `from` vài nghìn.
- **Nguyên nhân gốc:** mỗi request trang sâu gom `số shard × (from + size)` phần tử.
- **Khắc phục ngay:** chặn `page` lớn ở API, rate limit nguồn.
- **Phòng ngừa:** giới hạn số trang, `search_after` cho cuộn, API xuất riêng.

### 5.2 Tăng `max_result_window` để "sửa lỗi"

- **Triệu chứng:** sau khi tăng lên 1.000.000 để xuất dữ liệu bằng `from/size`, job xuất làm node sập.
- **Nguyên nhân gốc:** giới hạn là cơ chế bảo vệ; trang cuối buộc gom 1 triệu phần tử mỗi shard.
- **Khắc phục ngay:** đưa giới hạn về 10.000.
- **Phòng ngừa:** PIT + `search_after` cho mọi tác vụ duyệt hết.

### 5.3 Lặp và sót giữa các trang

- **Triệu chứng:** sản phẩm xuất hiện ở cả trang 1 và trang 2; tổng sản phẩm qua các trang không khớp.
- **Nguyên nhân gốc:** sắp xếp không duy nhất (nhiều sản phẩm cùng điểm), request đi tới bản sao khác nhau, dữ liệu thay đổi giữa hai lần.
- **Khắc phục ngay:** thêm tiêu chí phụ duy nhất, `preference` theo phiên.
- **Phòng ngừa:** con trỏ `search_after`; PIT cho tác vụ cần nhất quán.

### 5.4 Kết quả một phần không ai biết

- **Triệu chứng:** đối soát "số sản phẩm theo danh mục" thỉnh thoảng thiếu khoảng 1/6.
- **Nguyên nhân gốc:** một shard timeout; API không đọc `_shards.failed`.
- **Khắc phục ngay:** chạy lại.
- **Phòng ngừa:** `allow_partial_search_results=false` cho tác vụ cần đầy đủ; metric kết quả một phần cho mọi API.

### 5.5 PIT bị bỏ quên

- **Triệu chứng:** dung lượng đĩa tăng dù dữ liệu không đổi; số file mở tăng.
- **Nguyên nhân gốc:** job mở PIT với `keep_alive: 1h` và lỗi giữa chừng không đóng; segment cũ sau merge bị giữ lại.
- **Khắc phục ngay:** `DELETE /_pit` với `_all` không có; đóng từng PIT đã biết, hoặc chờ hết hạn.
- **Phòng ngừa:** `keep_alive` ngắn gia hạn mỗi trang, đóng trong `finally`; theo dõi `open_contexts` trong `_nodes/stats/indices/search`.

### 5.6 Routing không nhất quán

- **Triệu chứng:** `GET /orders-v2/_doc/ORD-901` trả không tìm thấy dù đơn có trong kết quả tìm kiếm.
- **Nguyên nhân gốc:** GET không truyền `routing`; tính shard theo `_id` ra shard khác.
- **Khắc phục ngay:** truyền routing.
- **Phòng ngừa:** `_routing.required: true`; lớp truy cập dữ liệu tự thêm routing.

:::pitfall Dùng scroll cho phân trang của người dùng
Scroll giữ ngữ cảnh tìm kiếm (ảnh chụp segment, trạng thái) trên mọi shard cho mỗi phiên; hàng nghìn người dùng mỗi người một scroll là hàng nghìn ngữ cảnh mở, giữ tài nguyên tới khi hết hạn. Scroll và PIT dành cho tác vụ hậu kỳ số lượng ít; người dùng cuối dùng `from/size` có giới hạn hoặc `search_after` không PIT.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách phân trang | Nhảy tới trang N | Chi phí trang sâu | Nhất quán khi dữ liệu đổi | Dùng khi |
|---|---|---|---|---|
| `from` + `size` | Có | Tăng theo `from` × số shard | Không | Vài chục trang đầu |
| `search_after` | Không | Như trang đầu | Không (có thể lặp/sót) | Cuộn vô hạn |
| `search_after` + PIT | Không | Như trang đầu | Có | Xuất dữ liệu, tác vụ nội bộ |
| Scroll | Không | Như trang đầu | Có | Hệ thống cũ; ưu tiên PIT |

| Kỹ thuật giảm fan-out | Lợi ích | Cái giá |
|---|---|---|
| Routing | Hỏi 1–vài shard | Lệch kích thước shard, phải nhất quán |
| Index theo thời gian + can_match | Bỏ shard ngoài khoảng | Quản lý nhiều index (ILM, data stream) |
| Ít shard hơn | Ít chi phí cố định | Song song ít hơn mỗi truy vấn |
| Index riêng cho tenant lớn | Cô lập | Nhiều index, cluster state lớn |

## 7. Vận hành production

- **Coordinating-only node** cho cluster lớn hoặc có nhiều aggregation nặng: việc gộp không tranh tài nguyên với data node.
- **Giám sát**: `took` p95/p99 theo `X-Opaque-Id`, `_shards.failed` và `timed_out` theo API, `thread_pool.search.rejected`, `search.open_contexts` (PIT, scroll).
- **Giới hạn cứng**: `max_result_window` giữ mặc định; `search.max_buckets`; `indices.query.bool.max_clause_count` (tự tính theo heap ở bản 8); timeout mặc định ở tầng API.
- **Phòng bot**: giới hạn trang, rate limit, API xuất riêng có xác thực.
- **Shard đồng đều**: shard lệch kích thước (do routing) làm p99 theo shard lớn nhất; theo dõi `_cat/shards` theo kích thước.
- **Huỷ request**: client đặt timeout hợp lý; đóng kết nối là huỷ task phía Elasticsearch, tránh tải mồ côi.

## 8. Góc phỏng vấn

:::interview "Phân trang sâu trong Elasticsearch: vì sao from + size có vấn đề và giải pháp?"
Mỗi shard phải giữ top `from + size` trong hàng đợi và gửi về coordinating node, nơi gộp `số shard × (from + size)` phần tử rồi bỏ `from` phần tử đầu; bộ nhớ và CPU tăng tuyến tính theo độ sâu, nên `max_result_window` mặc định chặn ở 10.000. Giải pháp: `search_after` phân trang theo giá trị sắp xếp của kết quả cuối với tiêu chí sắp xếp duy nhất toàn phần, chi phí mỗi trang như trang đầu; kèm point in time để có ảnh chụp nhất quán cho xuất dữ liệu (đóng PIT khi xong, `keep_alive` ngắn gia hạn mỗi trang). Scroll là cơ chế cũ, không dùng cho người dùng cuối. Giao diện giới hạn số trang hoặc dùng "xem thêm"; không nâng `max_result_window`.
:::

:::interview "Một search request được thực thi thế nào trên nhiều shard (query then fetch)?"
Coordinating node phân giải alias và index thành danh sách shard (chỉ shard theo routing nếu có), có thể chạy pha can_match bỏ shard không thể khớp, rồi với mỗi shard chọn một bản sao bằng adaptive replica selection. Query phase: mỗi shard chạy truy vấn, giữ top `from + size` (id, điểm hoặc giá trị sort) và aggregation trung gian, không đọc `_source`. Reduce: coordinating node gộp, chọn top toàn cục, gộp aggregation. Fetch phase: hỏi lại đúng bản sao giữ các document của trang để lấy `_source`, highlight. Thời gian bị chi phối bởi shard chậm nhất; shard lỗi hoặc timeout cho kết quả một phần (`_shards.failed`, `timed_out`) mà ứng dụng phải kiểm tra. Routing giảm số shard bị hỏi.
:::

## Key takeaways

- Chi phí search ≈ số shard bị hỏi × việc mỗi shard + dữ liệu gom về coordinating node.
- Query phase chỉ trả id và điểm; fetch phase lấy nội dung cho đúng trang; thời gian theo shard chậm nhất.
- `from + size` sâu đắt theo `số shard × độ sâu`; dùng `search_after` cho cuộn, thêm PIT cho xuất dữ liệu nhất quán.
- Routing và index theo thời gian giảm số shard bị hỏi; routing phải nhất quán và có thể gây lệch shard.
- Luôn kiểm tra `_shards.failed` và `timed_out`; đóng PIT; gắn `X-Opaque-Id` để truy nguồn truy vấn chậm.
