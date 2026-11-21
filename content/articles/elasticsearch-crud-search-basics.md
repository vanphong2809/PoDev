---
id: art-elasticsearch-crud-search-basics
slug: elasticsearch-crud-search-basics
title: "Elasticsearch hằng ngày: CRUD, bulk, tìm kiếm cơ bản, near real-time và version"
summary: "Làm việc hằng ngày với Elasticsearch: index, get, update, delete, bulk; match, term, bool, sort, from/size; vì sao ghi xong chưa tìm thấy ngay; kiểm soát đồng thời bằng if_seq_no; Spring Data Elasticsearch."
topic: elasticsearch
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [elasticsearch, crud, bulk, near-real-time, refresh, optimistic-concurrency, spring-data-elasticsearch]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-11, q-elasticsearch-12, q-elasticsearch-13]
relatedArticles: [elasticsearch-fundamentals, elasticsearch-inverted-index-mapping, elasticsearch-query-dsl, elasticsearch-write-path-nrt, elasticsearch-search-execution, elasticsearch-sync-database]
---

API của Elasticsearch trông giống một kho key-value có thêm ô tìm kiếm: `PUT` để ghi, `GET` để đọc, `_search` để tìm. Sự giống nhau đó che đi ba khác biệt gây ra phần lớn lỗi của người mới: ghi xong thì đọc theo id thấy ngay nhưng **tìm** thì chưa thấy; "cập nhật một trường" thực chất là **ghi lại cả document**; và một request `_bulk` trả về 200 dù **một nửa** thao tác bên trong thất bại. Bài này đi qua các thao tác hằng ngày với Elasticsearch, từng thao tác làm gì bên dưới, và cách viết code Java không rơi vào những cái bẫy đó.

## 1. Tổng quan: thao tác cơ bản là gì và tại sao cần hiểu kỹ

Mục này trả lời: những API nào dùng hằng ngày, chúng khác thao tác database ở đâu, và khác biệt nào gây lỗi.

### 1.1 Vấn đề cần giải quyết

Các lỗi đội **ShopNow** gặp khi viết `catalog-indexer` (đồng bộ sản phẩm sang Elasticsearch):

- Test "tạo sản phẩm rồi tìm theo tên" lúc qua lúc trượt.
- Hai tiến trình cùng cập nhật một sản phẩm (một cập nhật giá, một cập nhật tồn kho): thỉnh thoảng giá mới bị ghi đè bởi giá cũ.
- Đồng bộ 2 triệu sản phẩm báo "thành công", nhưng tìm thì thiếu khoảng 3.000: request `_bulk` trả 200, bên trong có lỗi mapping.
- Trang kết quả "tìm thấy 10.000 sản phẩm" dù thực tế có 48.000.

### 1.2 Các thao tác cơ bản là gì

- **Document API**: `index` (ghi đè hoặc tạo), `create` (chỉ tạo mới), `get` (đọc theo id), `update` (sửa một phần), `delete` (xoá), `_bulk` (nhiều thao tác trong một request).
- **Search API** (`_search`): truy vấn (query DSL), sắp xếp, phân trang, chọn trường trả về, aggregation.
- **Refresh**: làm cho các thay đổi gần đây **tìm thấy được**.
- **Version và kiểm soát đồng thời**: mỗi document có số thứ tự thay đổi để phát hiện ghi đè.

Hình dung một bảng tin ở sảnh công ty. Nhân viên nộp thông báo vào hộp (ghi); thư ký **mỗi giây** lấy hết thông báo trong hộp ra dán lên bảng (refresh). Người hỏi thư ký "có thông báo số 17 không" (GET theo id) được trả lời ngay, kể cả khi nó còn trong hộp. Người đứng nhìn bảng (search) chỉ thấy những gì đã dán.

### 1.3 Dùng để làm gì

- Đồng bộ dữ liệu từ database (ghi, cập nhật, xoá, bulk).
- Đọc chi tiết theo id (trang sản phẩm có thể đọc từ Elasticsearch nếu đó là bản đọc chính).
- Tìm kiếm, lọc, sắp xếp, phân trang cho trang danh sách.
- Cập nhật bộ đếm (lượt xem, lượt bán) phục vụ xếp hạng.

### 1.4 Khi nào cần cẩn thận

Mọi khi có **nhiều nguồn ghi** cùng một document (cần kiểm soát đồng thời), khi **ghi rồi đọc ngay** bằng search (near real-time), và khi ghi **số lượng lớn** (bulk và xử lý lỗi từng phần). Với dữ liệu nghiệp vụ, Elasticsearch nên là bản sao của database; thứ tự và tính đúng đắn của việc đồng bộ được bàn sâu ở bài [Đồng bộ database](elasticsearch-sync-database).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Inverted index và mapping](elasticsearch-inverted-index-mapping).

- **Mục 2**: thuật ngữ.
- **Mục 3**: document API và chuyện xảy ra bên dưới; version, `_seq_no`, `_primary_term`; near real-time và tham số `refresh`; bulk; các truy vấn cơ bản; phân trang và tổng số kết quả.
- **Mục 4**: CRUD bằng REST, cập nhật một phần và bộ đếm, kiểm soát đồng thời trong Java, bulk có xử lý lỗi, tìm kiếm bằng Spring Data, test với Testcontainers.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`_id`** | Định danh document trong index | `SKU-1001` |
| **`_version`** | Số lần document thay đổi (tăng mỗi lần ghi) | 3 |
| **`_seq_no`** | Số thứ tự thao tác trên shard, tăng mỗi lần ghi | 812 |
| **`_primary_term`** | Số "nhiệm kỳ" của primary, tăng khi primary đổi | 2 |
| **Refresh** | Mở segment mới để thay đổi tìm thấy được | Mặc định mỗi 1 giây |
| **Realtime GET** | Đọc theo id luôn thấy bản mới nhất | Không cần chờ refresh |
| **`_bulk`** | Nhiều thao tác trong một request NDJSON | 1.000 sản phẩm một lần |
| **`match`** | Truy vấn toàn văn, phân tích truy vấn | `match: {name: "tai nghe"}` |
| **`term`** | Truy vấn khớp chính xác một term | `term: {brand: "sony"}` |
| **`track_total_hits`** | Đếm chính xác tổng kết quả tới mức nào | Mặc định 10.000 |

**Mô hình tư duy:** mọi lượt ghi vào Elasticsearch là **ghi một bản mới của cả document**, kèm số thứ tự mới; bản cũ bị đánh dấu xoá. Việc tìm kiếm nhìn vào một **ảnh chụp** chỉ mục được làm mới định kỳ; việc đọc theo id nhìn vào **bản mới nhất**. Hai câu này giải thích near real-time, chi phí của update, và cách kiểm soát đồng thời.

## 3. Cơ chế hoạt động

Mục này đi qua từng thao tác: nó làm gì bên trong shard, trả về gì, và khi nào khác với trực giác.

### 3.1 Document API bên dưới

1. **`PUT /products/_doc/SKU-1001`** (index): nếu chưa có, tạo mới; nếu có, **thay toàn bộ** document. Bên dưới: document mới được phân tích và ghi vào bộ đệm của shard, bản cũ (nếu có) được đánh dấu xoá. `_version` và `_seq_no` tăng.
2. **`PUT /products/_create/SKU-1001`** (hoặc `op_type=create`): chỉ tạo; đã tồn tại thì trả **409**. Dùng khi không được ghi đè.
3. **`POST /products/_doc`** không có id: Elasticsearch sinh id ngẫu nhiên. Nhanh hơn một chút (không phải kiểm tra tồn tại), nhưng gửi lại cùng document sẽ tạo **bản trùng**, nên với dữ liệu đồng bộ từ database luôn dùng id nghiệp vụ.
4. **`GET /products/_doc/SKU-1001`**: đọc theo id, **real-time**: nếu document mới ghi chưa được refresh, Elasticsearch vẫn trả bản mới nhất. Mặc định có thể đọc từ primary hoặc replica.
5. **`POST /products/_update/SKU-1001`** với `doc` (một phần) hoặc `script`: Elasticsearch **đọc** document hiện tại từ `_source`, **gộp** thay đổi, rồi **ghi lại toàn bộ** như thao tác index. Không có "sửa một trường tại chỗ" vì segment Lucene bất biến. Nếu thay đổi không làm document khác đi, kết quả là `noop` (không ghi).
6. **`DELETE /products/_doc/SKU-1001`**: đánh dấu xoá; dung lượng chỉ được giải phóng khi segment được merge (bài [Đường ghi](elasticsearch-write-path-nrt)).

Hệ quả thực tế: cập nhật bộ đếm lượt xem mỗi lần có người xem là **ghi lại cả document** mỗi lần, tốn như ghi mới và sinh nhiều bản xoá. Bộ đếm tần suất cao nên gom lại (cộng dồn mỗi phút) trước khi cập nhật.

### 3.2 Version, `_seq_no` và `_primary_term`

Mỗi lượt ghi thành công trả về:

```json
{ "_id": "SKU-1001", "_version": 3, "_seq_no": 812, "_primary_term": 2, "result": "updated" }
```

- `_seq_no`: primary shard gán cho mỗi thao tác một số tăng dần trong shard. Replica áp dụng thao tác theo số này.
- `_primary_term`: tăng mỗi khi primary của shard đổi (node chết, replica được nâng lên). Cặp (`_primary_term`, `_seq_no`) xác định duy nhất một phiên bản của document, kể cả qua sự cố.
- `_version`: bộ đếm đơn giản theo document (dùng cho hiển thị, và cho external versioning).

**Kiểm soát đồng thời lạc quan** (optimistic concurrency): đọc document kèm `_seq_no` và `_primary_term`, rồi ghi với điều kiện:

```http
PUT /products/_doc/SKU-1001?if_seq_no=812&if_primary_term=2
```

Nếu đã có ai ghi sau đó (số khác), Elasticsearch trả **409** `version_conflict_engine_exception`; ứng dụng đọc lại, tính lại, thử lại.

```flow
title: Hai tiến trình cùng cập nhật một sản phẩm: một bên bị từ chối vì seq_no cũ
actors: price-updater, stock-updater, Primary shard, Elasticsearch response
price-updater -> Primary shard: GET SKU-1001 | Nhận price 7990000, _seq_no 812, _primary_term 2.
stock-updater -> Primary shard: GET SKU-1001 | Cũng nhận _seq_no 812.
price-updater -> Primary shard: PUT với price 7490000, if_seq_no=812, if_primary_term=2
Primary shard --> price-updater: thành công, _seq_no 813
stock-updater -> Primary shard: PUT với in_stock false (và price cũ 7990000), if_seq_no=812
Primary shard -> Elasticsearch response: seq_no hiện tại 813 khác 812: xung đột
Elasticsearch response --> stock-updater: 409 version_conflict_engine_exception | Không có điều kiện thì giá mới đã bị ghi đè bằng giá cũ.
stock-updater -> Primary shard: GET lại: price 7490000, _seq_no 813
stock-updater -> Primary shard: PUT với in_stock false, giữ price 7490000, if_seq_no=813
Primary shard --> stock-updater: thành công, _seq_no 814 | Cả hai thay đổi đều được giữ.
```

Với `_update` dùng `doc` hoặc `script`, Elasticsearch tự đọc-gộp-ghi trên shard và có tham số `retry_on_conflict` để tự thử lại khi xung đột, nên cập nhật một phần thường không cần tự làm vòng lặp trên.

**External versioning** (`version_type=external`): ứng dụng tự đưa số phiên bản (ví dụ cột `version` trong database); Elasticsearch chỉ nhận nếu số mới **lớn hơn** số đang có. Đây là công cụ chính để chống sự kiện cũ tới muộn khi đồng bộ (bài [Đồng bộ database](elasticsearch-sync-database)).

### 3.3 Near real-time và tham số `refresh`

Document mới ghi nằm trong bộ đệm của shard; nó chỉ **tìm thấy được** khi shard **refresh**: biến bộ đệm thành một segment Lucene mới và mở nó cho tìm kiếm.

1. Mặc định `index.refresh_interval` là 1 giây. Với index không có ai tìm kiếm trong 30 giây (`index.search.idle.after`), Elasticsearch tạm bỏ refresh định kỳ cho tới khi có truy vấn tiếp theo (truy vấn đó sẽ chờ một lần refresh), để tiết kiệm tài nguyên khi chỉ ghi.
2. Realtime GET không cần refresh.
3. Tham số `refresh` trên request ghi:
   - không đặt hoặc `false` (mặc định): trả về ngay; tìm thấy sau lần refresh định kỳ kế tiếp.
   - `true`: refresh shard liên quan ngay sau khi ghi. Mỗi lượt ghi tạo một segment nhỏ: tốn kém, chỉ dùng cho test hoặc thao tác thủ công hiếm.
   - `wait_for`: trả về khi một lần refresh (định kỳ) đã làm thay đổi tìm thấy được. Không tạo refresh thêm; request chờ tối đa khoảng `refresh_interval`.

```flow
title: Ghi xong tìm chưa thấy: GET theo id thấy ngay, search chỉ thấy sau refresh
actors: admin-ui, Elasticsearch, Bộ đệm shard, Segment đã mở
admin-ui -> Elasticsearch: PUT /products/_doc/SKU-2001 (sản phẩm mới)
Elasticsearch -> Bộ đệm shard: ghi vào bộ đệm và translog
Elasticsearch --> admin-ui: 201 created | Thành công và bền vững nhờ translog, nhưng chưa tìm được.
admin-ui -> Elasticsearch: GET /products/_doc/SKU-2001
Elasticsearch --> admin-ui: tìm thấy | Realtime GET đọc bản mới nhất, không cần refresh.
admin-ui -> Elasticsearch: _search name "máy lọc không khí"
Elasticsearch -> Segment đã mở: tìm trong các segment đã refresh
Segment đã mở --> admin-ui: 0 kết quả có SKU-2001 | Người quản trị tưởng ghi lỗi.
Bộ đệm shard -> Segment đã mở: refresh định kỳ (khoảng 1 giây): tạo segment mới, mở cho tìm kiếm
admin-ui -> Elasticsearch: _search lại
Elasticsearch --> admin-ui: có SKU-2001
```

Hệ quả thực tế: giao diện "tạo xong chuyển sang trang danh sách" nên dùng `refresh=wait_for` cho riêng thao tác đó, hoặc hiển thị bản vừa tạo từ phản hồi thay vì tìm lại. Không đặt `refresh=true` cho luồng đồng bộ hàng loạt.

### 3.4 `_bulk`: nhiều thao tác, nhiều kết quả

`_bulk` nhận NDJSON: mỗi thao tác là một dòng hành động (`index`, `create`, `update`, `delete`) và (trừ `delete`) một dòng dữ liệu. Coordinating node nhóm thao tác theo shard, gửi song song tới các primary.

Điểm quan trọng nhất: **HTTP 200 không có nghĩa mọi thao tác thành công**. Phản hồi có `"errors": true|false` và một mảng `items` với kết quả từng thao tác (status 201, 200, 409, 400...). Thao tác lỗi (sai mapping, xung đột version, index bị khoá) không làm hỏng thao tác khác. Ứng dụng phải duyệt `items` khi `errors` là `true`.

Kích thước lô hợp lý thường là vài MB tới khoảng 10–15 MB mỗi request (vài trăm tới vài nghìn document tuỳ kích thước), đo để chọn; lô quá lớn tốn bộ nhớ coordinating node, lô quá nhỏ tốn vòng mạng. HTTP 429 (`es_rejected_execution_exception`) nghĩa là hàng đợi ghi của node đầy: lùi lại và thử lại sau.

### 3.5 Các truy vấn cơ bản

| Truy vấn | Làm gì | Trường phù hợp |
|---|---|---|
| `match` | Phân tích truy vấn, tìm term, chấm điểm | `text` |
| `match_phrase` | Các từ đúng thứ tự, liền nhau | `text` có positions |
| `multi_match` | `match` trên nhiều trường | `name`, `description` |
| `term`, `terms` | Khớp chính xác một hoặc nhiều giá trị | `keyword`, số, boolean |
| `range` | Khoảng | số, ngày |
| `exists` | Có giá trị | mọi trường được đánh chỉ mục |
| `bool` | Kết hợp: `must`, `should`, `filter`, `must_not` | — |

Quy tắc đầu tiên: `match` cho `text`, `term` cho `keyword`. Điều kiện chỉ để lọc (không ảnh hưởng thứ hạng) đặt trong `filter` để được cache và không chấm điểm (bài [Query DSL](elasticsearch-query-dsl)).

### 3.6 Sắp xếp, phân trang và tổng số kết quả

- Mặc định sắp theo `_score` giảm dần. Sắp theo trường cần doc values (`price`, `created_at`, `name.keyword`).
- `from` + `size`: trang 3 cỡ 20 là `from: 40, size: 20`. Giới hạn `from + size ≤ index.max_result_window` (mặc định 10.000), vì mỗi shard phải trả `from + size` ứng viên cho coordinating node; trang sâu hơn dùng `search_after` (bài [Thực thi truy vấn](elasticsearch-search-execution)).
- `hits.total`: mặc định chỉ đếm chính xác tới 10.000 (`track_total_hits: 10000`), vượt thì trả `{"value": 10000, "relation": "gte"}`. Đếm chính xác vô hạn (`track_total_hits: true`) làm mất tối ưu bỏ qua tài liệu không thể vào top (bài [Vì sao nhanh](elasticsearch-why-fast)) và chậm hơn trên tập lớn.
- `_source` có thể lọc (`"_source": ["sku","name","price"]`) để giảm dữ liệu trả về.

Hệ quả thực tế: dòng "tìm thấy 10.000 sản phẩm" ở mục 1.1 là `relation: gte`; giao diện nên hiển thị "hơn 10.000" thay vì con số giả chính xác.

## 4. Sử dụng trong thực tế

### 4.1 CRUD bằng REST

```http
PUT /products/_doc/SKU-2001
{ "sku": "SKU-2001", "name": "Máy lọc không khí Xiaomi 4 Lite", "brand": "Xiaomi",
  "category": "home/air-purifier", "price": 2990000, "in_stock": true,
  "created_at": "2026-11-14T03:00:00Z" }

GET /products/_doc/SKU-2001
GET /products/_doc/SKU-2001?_source_includes=name,price

POST /products/_update/SKU-2001
{ "doc": { "price": 2790000 } }

DELETE /products/_doc/SKU-2001
```

Phản hồi của lệnh update chứa `"result": "updated"` hoặc `"noop"` (gửi lại cùng giá). `noop` đáng chú ý: luồng đồng bộ gửi lại dữ liệu không đổi sẽ không tạo lượt ghi thật, nhờ `detect_noop` mặc định bật.

### 4.2 Cập nhật một phần, upsert và bộ đếm

`ranking-service` cộng dồn lượt bán mỗi phút vào trường `sold_7d`:

```http
POST /products/_update/SKU-1001?retry_on_conflict=3
{
  "script": {
    "source": "ctx._source.sold_7d = (ctx._source.sold_7d == null ? 0 : ctx._source.sold_7d) + params.n",
    "params": { "n": 37 }
  },
  "upsert": { "sku": "SKU-1001", "sold_7d": 37 }
}
```

Điểm quyết định:

- `script` với `params`: Elasticsearch biên dịch script một lần và cache; đổi giá trị bằng `params`, không ghép chuỗi vào `source` (mỗi chuỗi mới là một lần biên dịch, có giới hạn tốc độ biên dịch).
- `retry_on_conflict=3`: nếu một tiến trình khác ghi xen vào giữa lúc đọc và ghi, Elasticsearch tự đọc lại và chạy lại script.
- `upsert`: document chưa tồn tại thì tạo với giá trị ban đầu.
- Cộng dồn mỗi phút thay vì mỗi lượt bán: 37 lần ghi thành một, giảm số bản xoá chờ merge.

### 4.3 Kiểm soát đồng thời trong Java

Spring Data Elasticsearch ánh xạ `_seq_no` và `_primary_term` qua `@SeqNoPrimaryTerm`; khi lưu entity có thông tin này, nó tự gửi `if_seq_no`/`if_primary_term`:

```java
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;
import org.springframework.data.elasticsearch.core.ElasticsearchOperations;
import org.springframework.data.elasticsearch.core.query.SeqNoPrimaryTerm;
import org.springframework.stereotype.Service;

@Document(indexName = "products", createIndex = false)
class ProductDoc {
    @Id String sku;
    @Field(type = FieldType.Text) String name;
    @Field(type = FieldType.Long) long price;
    @Field(name = "in_stock", type = FieldType.Boolean) boolean inStock;
    @org.springframework.data.elasticsearch.annotations.SeqNoPrimaryTerm
    SeqNoPrimaryTerm seqNoPrimaryTerm;

    ProductDoc() {}
    ProductDoc(String sku, String name, long price, boolean inStock) {
        this.sku = sku; this.name = name; this.price = price; this.inStock = inStock;
    }
}

@Service
class StockUpdater {
    private final ElasticsearchOperations ops;

    StockUpdater(ElasticsearchOperations ops) { this.ops = ops; }

    void markOutOfStock(String sku) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            ProductDoc doc = ops.get(sku, ProductDoc.class);      // có seqNoPrimaryTerm
            if (doc == null || !doc.inStock) return;
            doc.inStock = false;
            try {
                ops.save(doc);                                     // gửi if_seq_no, if_primary_term
                return;
            } catch (OptimisticLockingFailureException conflict) {
                // ai đó vừa ghi: đọc lại và thử lại
            }
        }
        throw new IllegalStateException("Không cập nhật được " + sku + " sau 3 lần");
    }
}
```

Điểm quyết định: vòng thử lại có giới hạn; trường hợp đơn giản như trên có thể thay bằng `_update` một phần (Elasticsearch tự gộp), nhưng mẫu đọc-sửa-ghi có điều kiện là bắt buộc khi giá trị mới **phụ thuộc** giá trị cũ theo cách script không làm được. Nếu nguồn sự thật là database có cột version, dùng external version thay vì `_seq_no`.

### 4.4 Bulk có xử lý lỗi từng phần

Với Elasticsearch Java API Client:

```java
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import java.io.IOException;
import java.util.List;

class ProductBulkIndexer {
    private final ElasticsearchClient es;
    private final FailedIndexStore failed;

    ProductBulkIndexer(ElasticsearchClient es, FailedIndexStore failed) { this.es = es; this.failed = failed; }

    void indexBatch(List<ProductDoc> batch) throws IOException {
        BulkRequest.Builder br = new BulkRequest.Builder();
        for (ProductDoc p : batch) {
            br.operations(op -> op.index(idx -> idx.index("products").id(p.sku).document(p)));
        }
        BulkResponse resp = es.bulk(br.build());
        if (!resp.errors()) return;
        for (BulkResponseItem item : resp.items()) {
            if (item.error() == null) continue;
            if (item.status() == 429) {
                failed.retryLater(item.id());                         // node quá tải: thử lại có backoff
            } else {
                failed.record(item.id(), item.status(), item.error().type(), item.error().reason());
            }
        }
    }
}
```

Điểm quyết định:

- Kiểm tra `resp.errors()` rồi duyệt từng `item`: bỏ bước này là nguồn gốc của 3.000 sản phẩm "biến mất" ở mục 1.1.
- Phân loại: 429 là tạm thời (thử lại sau), 400 (`mapper_parsing_exception`, `document_parsing_exception`) là dữ liệu sai (ghi lại để sửa), 409 với external version là sự kiện cũ (bỏ qua có chủ đích).
- Kích thước lô: ShopNow đo được 1.000 sản phẩm (~5 MB) mỗi request cho thông lượng tốt nhất trên cluster 3 node. Khi nạp toàn bộ lần đầu, đặt tạm `refresh_interval: -1` và `number_of_replicas: 0` (bài [Đường ghi](elasticsearch-write-path-nrt)).

Thư viện có sẵn `BulkIngester` trong Java API Client gom thao tác theo số lượng, kích thước và thời gian, kèm listener cho từng lô; dùng nó cho luồng đồng bộ liên tục thay vì tự gom.

### 4.5 Tìm kiếm bằng Spring Data

```java
import co.elastic.clients.elasticsearch._types.SortOrder;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.elasticsearch.client.elc.NativeQuery;
import org.springframework.data.elasticsearch.core.SearchHits;

SearchHits<ProductDoc> search(String text, String brand, int page) {
    NativeQuery query = NativeQuery.builder()
        .withQuery(q -> q.bool(b -> b
            .must(m -> m.match(mt -> mt.field("name").query(text)))
            .filter(f -> f.term(t -> t.field("brand").value(brand)))
            .filter(f -> f.term(t -> t.field("in_stock").value(true)))))
        .withSort(s -> s.score(sc -> sc.order(SortOrder.Desc)))
        .withSort(s -> s.field(fs -> fs.field("price").order(SortOrder.Asc)))
        .withPageable(PageRequest.of(page, 20))
        .withTrackTotalHits(true)
        .build();
    return ops.search(query, ProductDoc.class);
}
```

Điểm quyết định: `must` cho phần ảnh hưởng thứ hạng, `filter` cho điều kiện cứng; sắp theo điểm rồi theo giá để kết quả cùng điểm có thứ tự ổn định (phân trang không nhảy kết quả giữa các trang). `withTrackTotalHits(true)` ở đây vì trang quản trị cần con số chính xác và tập dữ liệu vừa phải; trang tìm kiếm cho khách giữ mặc định.

### 4.6 Test với Testcontainers

```java
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.elasticsearch.ElasticsearchContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
class ProductSearchIT {
    @Container @ServiceConnection
    static ElasticsearchContainer es = new ElasticsearchContainer("docker.elastic.co/elasticsearch/elasticsearch:8.15.3")
            .withEnv("xpack.security.enabled", "false");

    @Autowired ElasticsearchOperations ops;
    @Autowired ProductSearchService service;

    @Test
    void findsNewlyIndexedProduct() {
        ops.save(new ProductDoc("SKU-1", "Tai nghe Sony", 7990000, true));
        ops.indexOps(ProductDoc.class).refresh();                  // làm cho document tìm thấy được
        assertThat(service.search("tai nghe", "sony", 0).getTotalHits()).isEqualTo(1);
    }
}
```

Điểm quyết định: gọi `refresh()` tường minh sau khi ghi là cách xác định để test không chập chờn (sự cố đầu tiên ở mục 1.1); không dùng `Thread.sleep`. Test phải tạo index với **mapping thật** (từ file JSON dùng ở production) trước khi chạy, để test kiểm tra đúng hành vi analyzer và kiểu trường.

### 4.7 Sửa hàng loạt bằng `_update_by_query` và `_delete_by_query`

Đội nghiệp vụ đổi tên danh mục `audio/headphones` thành `audio/earphones-headphones`; khoảng 40.000 sản phẩm bị ảnh hưởng. Trong lúc chờ luồng đồng bộ từ database xử lý xong, có thể sửa trực tiếp trên index:

```http
POST /products/_update_by_query?conflicts=proceed&wait_for_completion=false&slices=auto
{
  "query":  { "term": { "category": "audio/headphones" } },
  "script": { "source": "ctx._source.category = params.c", "params": { "c": "audio/earphones-headphones" } }
}
```

Phản hồi là một `task` id; theo dõi bằng `GET /_tasks/<task_id>`, huỷ bằng `POST /_tasks/<task_id>/_cancel`.

Điểm quyết định:

- `wait_for_completion=false`: chạy nền, không giữ kết nối HTTP hàng phút.
- `conflicts=proceed`: document bị ghi xen (luồng đồng bộ đang chạy) thì bỏ qua thay vì dừng cả tác vụ; số bị bỏ qua có trong kết quả task, cần chạy lại hoặc để luồng đồng bộ ghi đè.
- `slices=auto`: chia việc theo shard để chạy song song.
- Bên dưới vẫn là đọc và ghi lại từng document (kèm kiểm tra `_seq_no`), nên tác vụ trên vài chục nghìn document tốn như ghi lại chừng đó document; chạy ngoài giờ cao điểm, có thể giới hạn tốc độ bằng `requests_per_second`.

`_delete_by_query` làm tương tự cho xoá, ví dụ xoá sản phẩm thử nghiệm (`term: {category: "test"}`). Cả hai là công cụ sửa chữa; nguồn sự thật vẫn là database, nên thay đổi phải được làm ở database trước để lần đồng bộ sau không ghi đè lại giá trị cũ.

## 5. Bẫy thường gặp và sự cố

### 5.1 Bulk trả 200 nhưng mất dữ liệu

- **Triệu chứng:** đồng bộ báo thành công, đối soát thiếu 3.000 sản phẩm.
- **Nguyên nhân gốc:** code chỉ kiểm tra HTTP status của `_bulk`; các item lỗi `document_parsing_exception` (giá là chuỗi rỗng) bị bỏ qua.
- **Khắc phục ngay:** chạy lại các id lỗi sau khi sửa dữ liệu.
- **Phòng ngừa:** luôn duyệt `items` khi `errors: true`; metric số item lỗi theo loại; đối soát số lượng database và Elasticsearch.

### 5.2 Ghi đè mất cập nhật khi nhiều nguồn ghi

- **Triệu chứng:** giá giảm vừa cập nhật biến mất sau vài giây.
- **Nguyên nhân gốc:** `stock-updater` đọc document, đổi `in_stock`, ghi lại toàn bộ (kèm giá cũ) mà không có điều kiện.
- **Khắc phục ngay:** đồng bộ lại giá từ database.
- **Phòng ngừa:** cập nhật một phần bằng `_update` với `doc`; khi phải ghi cả document, dùng `if_seq_no`/`if_primary_term` hoặc external version.

### 5.3 `refresh=true` trên mọi lượt ghi

- **Triệu chứng:** sau khi thêm `refresh=true` để "sửa" lỗi test, thông lượng ghi production giảm 10 lần, CPU tăng vì merge liên tục.
- **Nguyên nhân gốc:** mỗi lượt ghi tạo một segment nhỏ; merge chạy không nghỉ.
- **Khắc phục ngay:** bỏ `refresh=true`.
- **Phòng ngừa:** `refresh` tường minh chỉ trong test; giao diện cần đọc ngay sau ghi dùng `wait_for` cho riêng thao tác đó.

### 5.4 Document trùng do id tự sinh

- **Triệu chứng:** một sản phẩm xuất hiện hai lần trong kết quả.
- **Nguyên nhân gốc:** `POST /products/_doc` không id; luồng đồng bộ retry sau timeout tạo bản thứ hai.
- **Khắc phục ngay:** xoá bản trùng bằng `_delete_by_query` theo `sku` (giữ một bản).
- **Phòng ngừa:** luôn dùng id nghiệp vụ cho dữ liệu đồng bộ; retry trở thành ghi đè vô hại.

### 5.5 Hiển thị tổng số kết quả sai

- **Triệu chứng:** mọi truy vấn rộng đều báo "10.000 kết quả".
- **Nguyên nhân gốc:** `hits.total.relation` là `gte` do `track_total_hits` mặc định.
- **Khắc phục ngay:** giao diện hiển thị "hơn 10.000" khi `relation = gte`.
- **Phòng ngừa:** chỉ bật đếm chính xác khi thật cần và đo chi phí.

:::pitfall Gọi update theo từng trường cho mỗi sự kiện nhỏ
Mỗi `_update` là đọc `_source`, gộp và ghi lại cả document. Cập nhật lượt xem, lượt thích theo từng sự kiện tạo hàng nghìn lượt ghi lại mỗi giây cho các sản phẩm nóng, làm bùng nổ số bản xoá và merge. Gom theo khoảng thời gian, hoặc tách số liệu biến động nhanh ra khỏi document tìm kiếm.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Thao tác | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| `index` (PUT có id) | Đơn giản, idempotent | Ghi đè toàn bộ | Đồng bộ trạng thái đầy đủ từ nguồn |
| `create` | Không ghi đè | 409 nếu tồn tại | Sự kiện chỉ ghi một lần (log có id) |
| `_update` `doc` | Gửi ít dữ liệu, tự gộp | Vẫn ghi lại cả document | Cập nhật vài trường |
| `_update` `script` | Phép toán trên giá trị cũ | Chi phí script | Bộ đếm, cộng dồn |
| `_bulk` | Thông lượng cao | Phải xử lý lỗi từng item | Mọi luồng ghi số lượng lớn |

| `refresh` | Độ trễ thấy dữ liệu | Chi phí | Dùng khi |
|---|---|---|---|
| mặc định | ≤ ~1 giây | Thấp | Gần như mọi lúc |
| `wait_for` | Request chờ tới lần refresh kế tiếp | Request chậm hơn, không thêm segment | Giao diện cần thấy ngay kết quả của chính thao tác |
| `true` | Ngay | Một segment mỗi lượt ghi | Test, thao tác thủ công hiếm |

## 7. Góc phỏng vấn

:::interview "match và term query khác nhau thế nào? Vì sao term trên trường text không ra kết quả?"
`match` là truy vấn toàn văn: phân tích chuỗi truy vấn bằng analyzer của trường thành các term, tìm document chứa chúng và chấm điểm. `term` không phân tích: tìm đúng chuỗi như một term trong inverted index. Trường `text` đã được phân tích lúc ghi ("Tai nghe Sony" thành `tai`, `nghe`, `sony`), nên `term: "Tai nghe"` tìm một term không tồn tại. Quy tắc: `match` cho `text`, `term`/`terms`/`range` cho `keyword`, số, ngày, boolean; cần khớp chính xác trên chuỗi thì dùng multi-field `.keyword`. Điều kiện lọc đặt trong `filter` của `bool` để không chấm điểm và được cache.
:::

:::interview "Cập nhật document hoạt động thế nào? Kiểm soát đồng thời bằng if_seq_no và if_primary_term ra sao?"
Segment Lucene bất biến nên mọi cập nhật là đọc `_source`, gộp thay đổi, ghi lại cả document như bản mới và đánh dấu bản cũ là xoá; dung lượng giải phóng khi merge. Mỗi lượt ghi nhận `_seq_no` tăng dần trong shard và `_primary_term` tăng khi primary đổi; cặp này định danh một phiên bản. Kiểm soát đồng thời lạc quan: đọc kèm hai số, ghi với `if_seq_no` và `if_primary_term`; có người ghi xen thì nhận 409 và thử lại. `_update` có `retry_on_conflict` tự làm việc đó. Khi nguồn sự thật là database, dùng `version_type=external` với version của database để chặn dữ liệu cũ ghi đè dữ liệu mới.
:::

:::interview "Near real-time là gì? Vì sao index xong tìm chưa thấy ngay?"
Ghi vào shard đi vào bộ đệm và translog (đã bền), nhưng tìm kiếm chỉ nhìn các segment đã mở; refresh biến bộ đệm thành segment mới, mặc định mỗi 1 giây (index không có truy vấn trong 30 giây thì tạm bỏ refresh định kỳ). Vì vậy search thấy dữ liệu sau tối đa khoảng một giây, còn GET theo id là real-time. Muốn thấy ngay: `refresh=wait_for` cho thao tác cần, hoặc hiển thị từ phản hồi ghi; `refresh=true` mỗi lượt ghi tạo segment nhỏ liên tục, rất tốn, chỉ dùng trong test. Ngược lại, nạp lượng lớn thì tăng hoặc tắt `refresh_interval` để ghi nhanh hơn.
:::

## Key takeaways

- Mọi lượt ghi là ghi một bản mới của cả document; update chỉ tiện hơn, không rẻ hơn ghi.
- Search thấy dữ liệu sau refresh (~1 giây); GET theo id là real-time; `refresh=true` chỉ cho test.
- Dùng id nghiệp vụ; kiểm soát đồng thời bằng `if_seq_no`/`if_primary_term` hoặc external version.
- `_bulk` trả 200 vẫn có thể lỗi từng phần: luôn duyệt `items`.
- `match` cho `text`, `term` cho `keyword`; `hits.total` mặc định chỉ chính xác tới 10.000.
