---
id: art-elasticsearch-fundamentals
slug: elasticsearch-fundamentals
title: "Elasticsearch nhập môn: document, index, shard, replica và khi nào nên dùng"
summary: "Elasticsearch là search engine phân tán trên Lucene: document, index, mapping, shard, replica, node; một lượt ghi và một lượt tìm đi qua cluster thế nào; vì sao nhanh hơn LIKE; khi nào nên dùng."
topic: elasticsearch
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [elasticsearch, lucene, index, shard, replica, cluster, search-engine]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-07, q-elasticsearch-08, q-elasticsearch-14]
relatedArticles: [elasticsearch-inverted-index-mapping, elasticsearch-crud-search-basics, elasticsearch-why-fast, elasticsearch-shards-sizing, elasticsearch-sync-database]
---

Ô tìm kiếm của một trang thương mại điện tử trông đơn giản: người dùng gõ "tai nghe chong on", hệ thống trả về vài chục sản phẩm phù hợp nhất trong vài chục mili giây, kèm bộ lọc theo thương hiệu và khoảng giá, mỗi bộ lọc có con số đếm. Làm việc đó bằng câu `SELECT ... WHERE name LIKE '%tai nghe%'` trên PostgreSQL thì vừa chậm, vừa không hiểu "chong on" là "chống ồn", vừa không biết sản phẩm nào phù hợp hơn sản phẩm nào. Elasticsearch được sinh ra cho đúng bài toán này. Bài này dựng mô hình tư duy về Elasticsearch: nó lưu gì, chia dữ liệu ra sao, một lượt ghi và một lượt tìm đi qua cluster thế nào, và khi nào nên dùng nó.

## 1. Tổng quan: Elasticsearch là gì và tại sao cần

Mục này trả lời: database quan hệ thiếu gì cho bài toán tìm kiếm, Elasticsearch bù vào bằng cách nào, và cái giá phải trả.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có 2 triệu sản phẩm trong PostgreSQL. Phiên bản tìm kiếm đầu tiên dùng `ILIKE '%' || :q || '%'`:

- Mỗi lượt tìm quét toàn bảng (index B-tree không giúp được khi mẫu bắt đầu bằng `%`): 1,8 giây lúc ít tải, hơn 10 giây lúc cao điểm, và kéo chậm cả các truy vấn đặt hàng dùng chung database.
- Gõ "tai nghe chong on" (không dấu) không ra "Tai nghe chống ồn"; gõ "airpod" không ra "AirPods".
- Kết quả không có thứ tự hợp lý: sản phẩm có chữ "tai nghe" trong mô tả dài đứng trên sản phẩm có đúng tên "Tai nghe".
- Bộ lọc bên trái ("Sony (124)", "Dưới 1 triệu (58)") cần thêm vài câu `GROUP BY` cho mỗi lượt tìm.

### 1.2 Elasticsearch là gì

**Elasticsearch** là một search engine và kho tài liệu phân tán, xây trên thư viện **Apache Lucene**. Bạn gửi cho nó các **document** JSON qua REST API; nó phân tích và lập chỉ mục mọi trường, chia dữ liệu thành nhiều **shard** trải trên nhiều máy, và trả lời truy vấn tìm kiếm, lọc, đếm, xếp hạng trong vài chục mili giây trên hàng trăm triệu document.

Cấu trúc dữ liệu cốt lõi là **inverted index** (chỉ mục ngược): thay vì "document 1 chứa những từ nào", nó lưu "từ *tai* xuất hiện trong những document nào". Hình dung phần **chỉ mục ở cuối một cuốn sách giáo khoa**: tìm chữ "quang hợp" thì tra chỉ mục theo vần, thấy ngay "trang 12, 45, 88", không ai lật từng trang. Database quét `LIKE '%quang hợp%'` chính là lật từng trang.

### 1.3 Dùng để làm gì

- **Tìm kiếm toàn văn**: ô tìm kiếm sản phẩm, bài viết, tài liệu; có xếp hạng theo độ liên quan, chịu được gõ sai, không dấu, đồng nghĩa.
- **Lọc và đếm theo nhiều chiều** (faceted search): thương hiệu, khoảng giá, đánh giá, mỗi lựa chọn có số đếm.
- **Log và observability**: lưu và tìm hàng tỉ dòng log, metric, trace (bộ ELK / Elastic Stack).
- **Phân tích gần thời gian thực**: đếm, tổng, biểu đồ theo thời gian trên dữ liệu lớn.
- **Tìm kiếm ngữ nghĩa**: vector và kết hợp với tìm theo từ khoá (bài [Tìm kiếm sản phẩm](elasticsearch-product-search)).

### 1.4 Khi nào nên dùng và khi nào không

Nên dùng khi cần tìm kiếm văn bản có xếp hạng, lọc và đếm nhiều chiều trên dữ liệu lớn, hoặc tìm trong log. Không nên dùng làm **nơi lưu dữ liệu chính** cho dữ liệu nghiệp vụ: không có transaction nhiều document, không có ràng buộc khoá ngoại hay duy nhất (ngoài `_id`), thay đổi mapping thường phải dựng lại index, và dữ liệu chỉ tìm thấy sau khoảng một giây (near real-time). Mô hình phổ biến: PostgreSQL là nguồn sự thật, Elasticsearch là **bản sao được tối ưu để tìm kiếm**, đồng bộ qua sự kiện (bài [Đồng bộ database sang Elasticsearch](elasticsearch-sync-database)). Với vài chục nghìn dòng và tìm kiếm đơn giản, full-text search của PostgreSQL (`tsvector`, chỉ mục GIN) có thể đủ và tránh thêm một hệ thống.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** kiến thức về index B-tree của database (chủ đề Database).

- **Mục 2**: thuật ngữ và mô hình tư duy.
- **Mục 3**: Lucene và inverted index ở mức trực giác; document, index, mapping; shard và replica; node và vai trò; đường đi của một lượt ghi; đường đi của một lượt tìm; vì sao nhanh hơn `LIKE`.
- **Mục 4**: chạy Elasticsearch bằng Docker, tạo index, ghi và tìm bằng REST, xem shard và trạng thái cluster, so sánh với PostgreSQL, gọi từ Spring Boot.
- **Mục 5–6**: sự cố hay gặp; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ ở ShopNow |
|---|---|---|
| **Document** | Một bản ghi JSON, có `_id` | Một sản phẩm |
| **Index** | Tập document cùng loại, có mapping chung | `products` |
| **Mapping** | Khai báo kiểu và cách phân tích của từng trường | `name`: `text`, `brand`: `keyword` |
| **Shard** | Một phần của index; thực chất là một index Lucene độc lập | `products` có 3 primary shard |
| **Primary shard** | Bản gốc nhận ghi | Shard 0 trên node 2 |
| **Replica shard** | Bản sao của primary, phục vụ đọc và dự phòng | Shard 0 replica trên node 3 |
| **Node** | Một tiến trình Elasticsearch | `es-node-1` |
| **Cluster** | Nhóm node cùng `cluster.name` | `shopnow-search` |
| **Inverted index** | Từ → danh sách document chứa từ đó | "tai" → [1, 7, 42] |
| **Analyzer** | Bộ tách và chuẩn hoá văn bản thành term | "Tai Nghe" → `tai`, `nghe` |
| **Near real-time (NRT)** | Document tìm thấy được sau một lần refresh (mặc định ~1 giây) | Ghi xong 1 giây sau mới tìm ra |

**Mô hình tư duy:** Elasticsearch là **nhiều index Lucene nhỏ (shard) được điều phối như một**. Mỗi shard tự biết cách tìm nhanh trong phần dữ liệu của nó; Elasticsearch lo phần phân tán: chia document vào shard, sao chép shard sang node khác, gửi truy vấn tới mọi shard liên quan và gộp kết quả. Hầu hết câu hỏi về hiệu năng và độ tin cậy quy về hai tầng đó: shard làm việc thế nào (Lucene), và cluster điều phối shard ra sao.

## 3. Cơ chế hoạt động

Mục này đi từ cấu trúc dữ liệu ở trong một shard ra tới cách cluster phối hợp nhiều shard khi ghi và khi tìm.

### 3.1 Lucene và inverted index ở mức trực giác

Ba sản phẩm:

```text
doc 1: "Tai nghe Sony chống ồn"
doc 2: "Loa Sony di động"
doc 3: "Tai nghe Bluetooth giá rẻ"
```

Sau khi analyzer chuẩn hoá (chữ thường, có thể gấp dấu), inverted index của trường `name` trông như sau (rút gọn):

```text
term        postings (document chứa term)
bluetooth   [3]
chống       [1]
loa         [2]
nghe        [1, 3]
sony        [1, 2]
tai         [1, 3]
...
```

Tìm "tai nghe sony":

1. Analyzer tách truy vấn thành `tai`, `nghe`, `sony` (cùng analyzer với lúc ghi).
2. Tra từ điển term, lấy ba danh sách: `[1,3]`, `[1,3]`, `[1,2]`.
3. Gộp danh sách: document 1 khớp cả ba từ, document 3 khớp hai, document 2 khớp một.
4. Chấm điểm (BM25): document 1 cao nhất. Trả về theo điểm.

Không bước nào phải đọc nội dung của document không liên quan. Đó là điểm khác biệt căn bản với quét bảng. Các cấu trúc giúp từng bước nhanh (từ điển nén, postings nén, nhảy cóc khi giao danh sách) được giải thích ở bài [Vì sao Elasticsearch nhanh](elasticsearch-why-fast).

Hệ quả thực tế: tìm kiếm nhanh vì **việc khó được làm lúc ghi** (phân tích văn bản, dựng chỉ mục). Ghi vào Elasticsearch vì thế tốn hơn ghi vào một bảng, và cách văn bản được phân tích lúc ghi quyết định truy vấn nào sẽ khớp.

### 3.2 Document, index và mapping

Một document sản phẩm:

```json
{
  "sku": "SKU-1001",
  "name": "Tai nghe Sony WH-1000XM5 chống ồn",
  "brand": "Sony",
  "category": "audio/headphones",
  "price": 7990000,
  "rating": 4.7,
  "in_stock": true,
  "created_at": "2026-10-02T08:00:00Z"
}
```

**Mapping** cho Elasticsearch biết mỗi trường là gì:

- `name`: `text`, đi qua analyzer, dùng cho tìm toàn văn.
- `brand`, `category`, `sku`: `keyword`, lưu nguyên giá trị, dùng cho lọc chính xác, đếm, sắp xếp.
- `price`, `rating`: số; `created_at`: ngày; `in_stock`: boolean. Dùng cho lọc khoảng, sắp xếp, thống kê.

Không khai báo mapping thì Elasticsearch tự đoán (dynamic mapping): chuỗi thành `text` kèm trường con `keyword`, số thành `long` hoặc `float`. Tiện lúc thử nghiệm, nguy hiểm ở production (bài [Inverted index và mapping](elasticsearch-inverted-index-mapping)).

Hệ quả thực tế: mapping là **quyết định lúc thiết kế**. Đổi kiểu một trường đã có dữ liệu không làm được tại chỗ; phải tạo index mới và đánh chỉ mục lại.

### 3.3 Shard và replica

Một index được chia thành `number_of_shards` primary shard (mặc định 1 từ Elasticsearch 7) và mỗi primary có `number_of_replicas` bản sao (mặc định 1):

1. Mỗi document thuộc đúng **một** primary shard, chọn theo công thức: `shard = hash(_routing) % số primary shard`, trong đó `_routing` mặc định là `_id`.
2. Replica của một shard luôn nằm trên **node khác** với primary của nó.
3. Primary nhận mọi lượt ghi rồi chuyển sang replica; cả primary và replica đều phục vụ đọc.
4. Node giữ primary chết: một replica được nâng làm primary, cluster cấp phát replica mới ở node còn lại.

Vì công thức dùng `% số primary shard`, **số primary shard không đổi được** sau khi tạo index (trừ các API split, shrink hoặc reindex). Số replica đổi được bất kỳ lúc nào.

Hệ quả thực tế: shard là đơn vị **song song** (một truy vấn chạy trên mọi shard cùng lúc) và đơn vị **phân bố** (shard trải trên node). Quá ít shard thì không tận dụng được nhiều máy; quá nhiều shard nhỏ thì tốn tài nguyên cho mỗi shard (bài [Shard và sizing](elasticsearch-shards-sizing)).

### 3.4 Node và vai trò

Mỗi node có một hoặc nhiều vai trò (`node.roles`):

- **master-eligible**: có thể được bầu làm **master**, quản lý trạng thái cluster (index nào tồn tại, shard nào ở node nào, mapping). Production dùng 3 node master riêng để chịu được mất một node.
- **data** (hoặc chia nhỏ `data_hot`, `data_warm`, `data_cold`...): giữ shard, chạy ghi và tìm.
- **ingest**: chạy pipeline biến đổi document trước khi ghi.
- **coordinating** (mọi node đều làm được): nhận request, chuyển tới đúng shard, gộp kết quả. Node không có vai trò nào khác là "coordinating-only".

Hệ quả thực tế: cluster nhỏ (3 node) cho mọi node kiêm mọi vai trò; cluster lớn tách master riêng để công việc nặng ở data node không làm master chậm trả lời và gây mất ổn định.

### 3.5 Đường đi của một lượt ghi

```flow
title: Ghi một document: coordinating node định tuyến tới primary, sao chép sang replica
actors: catalog-service, Coordinating node, Primary shard 1 (node 2), Replica shard 1 (node 3)
catalog-service -> Coordinating node: PUT /products/_doc/SKU-1001 {name, brand, price...} | Có thể gửi tới bất kỳ node nào.
Coordinating node -> Coordinating node: shard = hash("SKU-1001") % 3 = 1 | Tra bảng định tuyến trong cluster state: primary shard 1 ở node 2.
Coordinating node -> Primary shard 1 (node 2): chuyển request ghi
Primary shard 1 (node 2) -> Primary shard 1 (node 2): kiểm tra mapping, phân tích văn bản, ghi vào bộ đệm và translog | Chưa tìm thấy được: phải chờ refresh.
Primary shard 1 (node 2) -> Replica shard 1 (node 3): chuyển cùng thao tác ghi
Replica shard 1 (node 3) -> Replica shard 1 (node 3): phân tích và ghi tương tự, ghi translog
Replica shard 1 (node 3) --> Primary shard 1 (node 2): đã ghi
Primary shard 1 (node 2) --> Coordinating node: thành công, _seq_no 812, _version 3
Coordinating node --> catalog-service: 200 result: updated
note Primary shard 1 (node 2): khoảng 1 giây sau, refresh biến bộ đệm thành segment mới: lúc này mới tìm thấy
```

Ba điều cần nhớ: (a) ghi luôn đi qua **primary** trước rồi mới tới replica; (b) lượt ghi được xác nhận khi đã an toàn trong **translog** của các bản sao đang hoạt động, nhưng **chưa tìm thấy được** cho tới lần refresh kế tiếp; (c) mỗi bản sao tự phân tích văn bản, nên ghi tốn CPU ở mọi node giữ bản sao. Chi tiết ở bài [Đường ghi và near real-time](elasticsearch-write-path-nrt).

### 3.6 Đường đi của một lượt tìm

Một truy vấn không biết trước document khớp nằm ở shard nào, nên nó được gửi tới **mọi shard** của index (mỗi shard chọn một bản: primary hoặc replica), mỗi shard trả top kết quả của mình, rồi coordinating node gộp lại.

```flow
title: Tìm kiếm: gửi tới mọi shard, mỗi shard trả top của mình, coordinating node gộp
actors: search-api, Coordinating node, Shard 0, Shard 1
search-api -> Coordinating node: GET /products/_search "tai nghe sony", size 10
Coordinating node -> Shard 0: query phase: tìm top 10 trong shard này | Chọn primary hoặc replica theo độ bận của node (adaptive replica selection).
Coordinating node -> Shard 1: query phase: tìm top 10 trong shard này | Các shard chạy song song.
Shard 0 --> Coordinating node: 10 cặp (id, điểm) tốt nhất của shard 0 | Chỉ id và điểm, chưa có nội dung.
Shard 1 --> Coordinating node: 10 cặp (id, điểm) tốt nhất của shard 1
Coordinating node -> Coordinating node: gộp 20 ứng viên, giữ top 10 toàn cục
Coordinating node -> Shard 0: fetch phase: lấy _source của 6 document thuộc shard 0
Coordinating node -> Shard 1: fetch phase: lấy _source của 4 document thuộc shard 1
Coordinating node --> search-api: 10 kết quả kèm điểm và nội dung
```

Mô hình này gọi là **query then fetch**. Hai hệ quả: thời gian một truy vấn bằng thời gian của **shard chậm nhất**; và lấy trang thứ 1.000 (`from=9990`) buộc mỗi shard trả về 10.000 ứng viên cho coordinating node gộp, nên phân trang sâu rất tốn (bài [Thực thi truy vấn và phân trang sâu](elasticsearch-search-execution)).

### 3.7 Vì sao nhanh hơn `LIKE` trên database

| Khía cạnh | PostgreSQL `ILIKE '%tai nghe%'` | Elasticsearch `match: "tai nghe"` |
|---|---|---|
| Cách tìm | Quét mọi dòng, so khớp chuỗi | Tra term trong từ điển, đọc danh sách document |
| Chi phí | Tỉ lệ với số dòng của bảng | Tỉ lệ với số document **khớp** (và kích thước từ điển rất nhỏ) |
| Hiểu ngôn ngữ | Không: "chong on" không khớp "chống ồn" | Có: analyzer gấp dấu, tách từ, đồng nghĩa |
| Xếp hạng | Không | BM25 theo tần suất và độ hiếm của từ |
| Song song | Một truy vấn chủ yếu trên một máy | Mọi shard trên nhiều máy cùng lúc |
| Đếm theo nhóm | `GROUP BY` thêm từng câu | Aggregation trong cùng request, chạy trên dữ liệu dạng cột |

Công bằng mà nói, PostgreSQL có full-text search (`tsvector`, chỉ mục GIN, cũng là inverted index) và `pg_trgm` cho `LIKE`. Với dữ liệu vừa phải và yêu cầu đơn giản, đó là lựa chọn tốt. Elasticsearch vượt trội khi cần analyzer phức tạp, xếp hạng tinh chỉnh, aggregation nhiều chiều và mở rộng ra nhiều máy.

## 4. Sử dụng trong thực tế

Các ví dụ chạy với Elasticsearch 8.x trên máy phát triển. Mục tiêu: quan sát những cơ chế ở mục 3.

### 4.1 Chạy Elasticsearch và Kibana bằng Docker

```yaml
# docker-compose.yml (chỉ cho máy phát triển)
services:
  elasticsearch:
    image: docker.elastic.co/elasticsearch/elasticsearch:8.15.3
    environment:
      - discovery.type=single-node
      - xpack.security.enabled=false
      - ES_JAVA_OPTS=-Xms1g -Xmx1g
    ports: ["9200:9200"]
  kibana:
    image: docker.elastic.co/kibana/kibana:8.15.3
    environment:
      - ELASTICSEARCH_HOSTS=http://elasticsearch:9200
    ports: ["5601:5601"]
```

Điểm quyết định:

- `discovery.type=single-node`: một node tự làm master, không tìm node khác.
- `xpack.security.enabled=false`: tắt TLS và đăng nhập **chỉ cho máy phát triển**; production luôn bật bảo mật (mặc định từ Elasticsearch 8).
- `-Xms1g -Xmx1g`: heap cố định 1 GB; phần RAM còn lại để hệ điều hành làm page cache cho file của Lucene.

Kiểm chứng: `curl localhost:9200` trả về tên cluster và phiên bản; Kibana Dev Tools ở `http://localhost:5601/app/dev_tools#/console` cho phép gõ request dạng ngắn gọn như các ví dụ dưới.

### 4.2 Tạo index với mapping và shard

```http
PUT /products
{
  "settings": { "number_of_shards": 3, "number_of_replicas": 1 },
  "mappings": {
    "dynamic": "strict",
    "properties": {
      "sku":        { "type": "keyword" },
      "name":       { "type": "text" },
      "brand":      { "type": "keyword" },
      "category":   { "type": "keyword" },
      "price":      { "type": "long" },
      "rating":     { "type": "float" },
      "in_stock":   { "type": "boolean" },
      "created_at": { "type": "date" }
    }
  }
}
```

Điểm quyết định:

- `number_of_shards: 3`: đủ để thử nghiệm phân tán; production chọn theo kích thước dữ liệu (một index 2 triệu sản phẩm, vài GB, thường chỉ cần 1–3 shard).
- `dynamic: strict`: document có trường lạ bị từ chối thay vì Elasticsearch tự thêm trường; lỗi gõ sai tên trường lộ ra ngay.
- `price` dạng `long` theo đơn vị đồng: tránh sai số số thực cho tiền.

Trên máy một node, replica không có chỗ để đặt (phải khác node với primary), nên cluster sẽ ở trạng thái **yellow**. Đó là bình thường ở môi trường phát triển (mục 4.4).

### 4.3 Ghi và tìm bằng REST

Ghi nhiều document một lần bằng `_bulk` (mỗi thao tác hai dòng NDJSON):

```http
POST /_bulk
{ "index": { "_index": "products", "_id": "SKU-1001" } }
{ "sku": "SKU-1001", "name": "Tai nghe Sony WH-1000XM5 chống ồn", "brand": "Sony", "category": "audio/headphones", "price": 7990000, "rating": 4.7, "in_stock": true, "created_at": "2026-10-02T08:00:00Z" }
{ "index": { "_index": "products", "_id": "SKU-1002" } }
{ "sku": "SKU-1002", "name": "Loa Sony SRS-XB13 di động", "brand": "Sony", "category": "audio/speakers", "price": 990000, "rating": 4.5, "in_stock": true, "created_at": "2026-09-15T08:00:00Z" }
{ "index": { "_index": "products", "_id": "SKU-1003" } }
{ "sku": "SKU-1003", "name": "Tai nghe Bluetooth giá rẻ", "brand": "Soundmax", "category": "audio/headphones", "price": 290000, "rating": 4.1, "in_stock": false, "created_at": "2026-08-01T08:00:00Z" }
```

Tìm toàn văn, lọc còn hàng và dưới 10 triệu, kèm đếm theo thương hiệu:

```http
GET /products/_search
{
  "query": {
    "bool": {
      "must":   [ { "match": { "name": "tai nghe sony" } } ],
      "filter": [ { "term": { "in_stock": true } },
                  { "range": { "price": { "lte": 10000000 } } } ]
    }
  },
  "aggs": { "by_brand": { "terms": { "field": "brand" } } },
  "size": 10
}
```

Kết quả: SKU-1001 điểm cao nhất (khớp cả ba từ); SKU-1003 bị loại vì hết hàng; `by_brand` đếm thương hiệu trong tập kết quả đã lọc. Một request làm được việc của câu tìm, câu lọc và câu `GROUP BY` bên database. Phần `must` chấm điểm, phần `filter` chỉ lọc (không chấm điểm, được cache), phân biệt này là nền tảng của bài [Query DSL](elasticsearch-query-dsl).

Biến thể: ghi một document rồi **ngay lập tức** tìm thì có thể chưa thấy (chưa refresh); `GET /products/_doc/SKU-1001` thì thấy ngay. Thử điều này để cảm nhận near real-time.

### 4.4 Xem shard và trạng thái cluster

```http
GET /_cluster/health
GET /_cat/nodes?v
GET /_cat/indices/products?v
GET /_cat/shards/products?v
```

```text
index    shard prirep state      docs store ip         node
products 0     p      STARTED       1 5.1kb 172.18.0.2 es01
products 0     r      UNASSIGNED
products 1     p      STARTED       1 5.0kb 172.18.0.2 es01
...
```

Đọc:

- `prirep`: `p` là primary, `r` là replica.
- Replica `UNASSIGNED` vì chỉ có một node: cluster **yellow** (mọi primary có, thiếu replica).
- **green**: mọi primary và replica đều được cấp phát; **red**: có primary chưa cấp phát, nghĩa là một phần dữ liệu không đọc ghi được.

Trên máy phát triển một node, đặt `"number_of_replicas": 0` để về green. Ở production, trạng thái đỏ hoặc vàng kéo dài là sự cố cần điều tra (bài [Vận hành Elasticsearch](elasticsearch-operations)).

### 4.5 So sánh với PostgreSQL trên cùng dữ liệu

ShopNow nạp 2 triệu sản phẩm vào cả hai hệ thống và đo trên cùng máy (số liệu minh hoạ, rút gọn):

| Truy vấn | PostgreSQL | Elasticsearch |
|---|---|---|
| `ILIKE '%tai nghe%'` / `match: tai nghe` | ~1,8 giây (quét bảng) | ~15 ms |
| Kèm đếm theo 3 chiều (thương hiệu, danh mục, khoảng giá) | ~4 giây (3 truy vấn thêm) | ~30 ms (một request) |
| Tìm không dấu "tai nghe chong on" | Không ra | Ra, nếu analyzer có gấp dấu |
| Đọc một sản phẩm theo khoá | ~0,3 ms | ~2 ms |

Hàng cuối quan trọng không kém: tra theo khoá chính, PostgreSQL nhanh hơn và có transaction. Elasticsearch không thay database; nó thay **cách tìm**. Cách kiểm chứng trên máy bạn: bật `\timing` trong `psql`, và đọc trường `took` (mili giây) trong phản hồi của Elasticsearch.

### 4.6 Gọi từ Spring Boot

Spring Data Elasticsearch 5 (Spring Boot 3) dùng Elasticsearch Java API Client bên dưới:

```yaml
spring:
  elasticsearch:
    uris: http://localhost:9200
```

```java
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.repository.ElasticsearchRepository;
import java.util.List;

@Document(indexName = "products", createIndex = false)   // mapping do script quản lý (mục 4.2)
public record ProductDoc(
        @Id String sku,
        @Field(type = FieldType.Text) String name,
        @Field(type = FieldType.Keyword) String brand,
        @Field(type = FieldType.Long) long price,
        @Field(type = FieldType.Boolean) boolean inStock) {}

interface ProductSearchRepository extends ElasticsearchRepository<ProductDoc, String> {
    List<ProductDoc> findByNameAndInStockTrue(String name);   // sinh truy vấn match + term
}
```

Điểm quyết định: `createIndex = false` để ứng dụng không tự tạo index với mapping đoán từ class; mapping, số shard, analyzer được quản lý tường minh. Tên trường Java `inStock` cần khớp tên trường trong index (`in_stock`), dùng `@Field(name = "in_stock")` khi khác nhau. Truy vấn phức tạp (bool, aggregation) viết bằng `ElasticsearchOperations` và `NativeQuery` ở bài [CRUD và tìm kiếm cơ bản](elasticsearch-crud-search-basics).

## 5. Bẫy thường gặp và sự cố

### 5.1 Dùng Elasticsearch làm nơi lưu dữ liệu chính

- **Triệu chứng:** sau một lần sửa mapping (xoá và tạo lại index), đội phát hiện không còn nguồn nào để nạp lại dữ liệu đánh giá sản phẩm.
- **Nguyên nhân gốc:** dữ liệu đánh giá chỉ được ghi vào Elasticsearch.
- **Khắc phục ngay:** khôi phục từ snapshot gần nhất (nếu có).
- **Phòng ngừa:** database là nguồn sự thật; Elasticsearch luôn dựng lại được từ nguồn; snapshot định kỳ.

### 5.2 Ghi xong tìm ngay không thấy, test chập chờn

- **Triệu chứng:** test tích hợp "tạo sản phẩm rồi tìm" lúc qua lúc trượt.
- **Nguyên nhân gốc:** near real-time: document chỉ tìm thấy sau refresh (~1 giây).
- **Khắc phục ngay:** trong test, gọi `POST /products/_refresh` sau khi ghi, hoặc ghi với `?refresh=wait_for`.
- **Phòng ngừa:** không dùng `refresh=true` cho mỗi lượt ghi ở production (tạo rất nhiều segment nhỏ); thiết kế giao diện chấp nhận độ trễ ~1 giây (bài [CRUD và tìm kiếm cơ bản](elasticsearch-crud-search-basics)).

### 5.3 Để dynamic mapping đoán kiểu

- **Triệu chứng:** lọc theo `brand` ra kết quả lạ; một ngày việc ghi bắt đầu lỗi `mapper_parsing_exception`.
- **Nguyên nhân gốc:** document đầu tiên có `"price": "7990000"` (chuỗi) làm `price` thành `text`; về sau trường mới tự sinh tới hàng nghìn.
- **Khắc phục ngay:** tạo index mới với mapping đúng, đánh chỉ mục lại.
- **Phòng ngừa:** mapping tường minh, `dynamic: strict` (bài [Inverted index và mapping](elasticsearch-inverted-index-mapping)).

### 5.4 Cluster vàng ở production vì một node

- **Triệu chứng:** cluster một node ở staging "chạy tốt" nhiều tháng ở trạng thái yellow; một lần đĩa hỏng làm mất toàn bộ dữ liệu.
- **Nguyên nhân gốc:** replica không được cấp phát vì chỉ có một node; không có bản sao nào.
- **Khắc phục ngay:** nạp lại từ database.
- **Phòng ngừa:** production tối thiểu 3 node; cảnh báo khi cluster không green quá vài phút.

### 5.5 Mở cổng 9200 ra Internet

- **Triệu chứng:** dữ liệu biến mất, có index lạ đòi tiền chuộc.
- **Nguyên nhân gốc:** chạy với `xpack.security.enabled=false` và cổng 9200 công khai.
- **Khắc phục ngay:** đóng cổng, khôi phục từ snapshot, điều tra dữ liệu bị lộ.
- **Phòng ngừa:** bảo mật bật mặc định từ Elasticsearch 8 (TLS, người dùng, vai trò); chỉ truy cập qua mạng nội bộ; user ứng dụng chỉ có quyền trên index cần thiết.

:::pitfall Nghĩ rằng thêm node là thêm tốc độ cho mọi index
Một index 1 shard chỉ chạy trên một node (cộng replica), dù cluster có 10 node. Song song của một truy vấn bị giới hạn bởi số shard của index, và số primary shard được quyết định lúc tạo index.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | PostgreSQL | PostgreSQL full-text (`tsvector` + GIN) | Elasticsearch |
|---|---|---|---|
| Nguồn sự thật, transaction | Có | Có | Không |
| Tìm toàn văn có xếp hạng | Không | Có, cơ bản | Có, tinh chỉnh sâu |
| Analyzer, đồng nghĩa, gõ sai | Không | Hạn chế | Phong phú |
| Facet, aggregation nhiều chiều | Nhiều truy vấn | Nhiều truy vấn | Một request |
| Mở rộng ngang | Khó | Khó | Tự nhiên (shard) |
| Độ trễ thấy dữ liệu mới | Ngay | Ngay | ~1 giây |
| Vận hành | Đã có | Đã có | Thêm một cluster, đồng bộ dữ liệu |

Không dùng Elasticsearch khi: dữ liệu nhỏ và tìm kiếm đơn giản (full-text của PostgreSQL đủ); cần nhất quán mạnh và transaction; truy vấn chủ yếu là tra theo khoá và join. **OpenSearch** là nhánh tách từ Elasticsearch 7.10 (giấy phép Apache 2.0); khái niệm trong bài áp dụng cho cả hai, API của các tính năng mới (vector, retriever) có khác biệt.

## 7. Góc phỏng vấn

:::interview "Elasticsearch là gì, khác database quan hệ ở đâu? Khi nào nên dùng?"
Elasticsearch là search engine phân tán trên Lucene: lưu document JSON, phân tích văn bản lúc ghi và dựng inverted index (từ → danh sách document), chia index thành shard trải trên nhiều node, truy vấn chạy song song trên mọi shard rồi gộp. Khác database: không quét dòng mà tra từ điển term, có analyzer (gấp dấu, đồng nghĩa), xếp hạng BM25, aggregation nhiều chiều trong một request; nhưng không có transaction nhiều document, không ràng buộc, dữ liệu thấy được sau refresh (~1 giây), đổi mapping phải reindex. Dùng cho tìm kiếm toàn văn, faceted search, log, phân tích; database vẫn là nguồn sự thật và Elasticsearch là bản sao đồng bộ qua sự kiện.
:::

:::interview "Cluster, node, index, shard, replica là gì và liên quan nhau thế nào?"
Cluster là nhóm node; node là một tiến trình với các vai trò master, data, ingest, coordinating. Index là tập document cùng mapping, chia thành primary shard; mỗi shard là một index Lucene độc lập. Document vào shard theo `hash(_routing) % số primary shard`, nên số primary không đổi được sau khi tạo (trừ split, shrink, reindex). Mỗi primary có replica trên node khác, dùng cho dự phòng và phục vụ đọc; số replica đổi được. Ghi đi qua primary rồi replica; tìm gửi tới một bản của mỗi shard rồi gộp. Green là đủ primary và replica, yellow thiếu replica, red thiếu primary.
:::

:::interview "Có nên dùng Elasticsearch làm nơi lưu dữ liệu chính không? Vì sao?"
Thường là không cho dữ liệu nghiệp vụ: không có transaction nhiều document, không có ràng buộc duy nhất hay khoá ngoại, near real-time, đổi mapping phải tạo index mới và nạp lại, nên cần một nguồn để nạp lại. Mẫu chuẩn là database làm nguồn sự thật, Elasticsearch là bản sao tối ưu cho tìm kiếm, đồng bộ qua outbox/CDC, luôn dựng lại được từ nguồn, kèm snapshot. Ngoại lệ hợp lý: log, metric, sự kiện chỉ để tìm và phân tích, nơi Elasticsearch chính là kho đích và mất một ít dữ liệu là chấp nhận được.
:::

## Key takeaways

- Elasticsearch là nhiều index Lucene (shard) được điều phối như một; inverted index biến tìm kiếm thành tra từ điển thay vì quét dòng.
- Việc khó được làm lúc ghi (phân tích, dựng chỉ mục), nên tìm nhanh và ghi tốn hơn database.
- Document vào shard theo `hash(_routing) % số primary shard`; số primary cố định, số replica đổi được.
- Ghi đi qua primary rồi replica; tìm theo mô hình query then fetch trên mọi shard.
- Dữ liệu tìm thấy sau refresh (~1 giây); database vẫn là nguồn sự thật, Elasticsearch là bản sao để tìm kiếm.
