---
id: art-elasticsearch-data-modeling
slug: elasticsearch-data-modeling
title: "Mô hình hoá dữ liệu Elasticsearch: phi chuẩn hoá, nested, parent-child, alias"
summary: "Thiết kế document khi không có join: phi chuẩn hoá, mảng object bị làm phẳng, nested và join parent-child, mapping explosion, index template và alias; đổi mapping không gián đoạn bằng reindex và hoán đổi alias."
topic: elasticsearch
subtopic: "Nâng cao"
level: advanced
readTimeMin: 28
tags: [elasticsearch, data-modeling, nested, parent-child, denormalization, reindex, alias]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-27, q-elasticsearch-28, q-elasticsearch-32]
relatedArticles: [elasticsearch-inverted-index-mapping, elasticsearch-query-dsl, elasticsearch-shards-sizing, elasticsearch-product-search, elasticsearch-sync-database, elasticsearch-operations]
---

Người quen database quan hệ thường mang sang Elasticsearch thói quen chuẩn hoá: bảng sản phẩm, bảng biến thể, bảng thương hiệu, nối lại khi truy vấn. Elasticsearch không có join theo nghĩa đó; mỗi truy vấn tìm trong các document độc lập, trên các shard độc lập. Thiết kế document vì thế là quyết định trung tâm: đưa gì vào cùng một document, mảng object được lưu thế nào, khi nào cần `nested` hay parent-child, và làm sao đổi cấu trúc của một index đang phục vụ hàng nghìn truy vấn mỗi giây mà không ai nhận ra. Bài này đi qua các lựa chọn đó với dữ liệu sản phẩm có biến thể của ShopNow.

## 1. Tổng quan: mô hình hoá dữ liệu là gì và tại sao cần

Mục này trả lời: vì sao cách thiết kế document quyết định cả độ đúng lẫn tốc độ, và những công cụ nào có để biểu diễn quan hệ.

### 1.1 Vấn đề cần giải quyết

Dữ liệu sản phẩm của **ShopNow** trong PostgreSQL gồm `products`, `product_variants` (màu, cỡ, giá, tồn kho), `brands`, `categories`, `product_attributes` (thuộc tính tự do do người bán nhập), `reviews`. Những gì đã sai khi đưa lên Elasticsearch:

- Tìm áo "màu đỏ, cỡ L" ra cả sản phẩm chỉ có đỏ cỡ M và xanh cỡ L.
- Mỗi lần đổi tên một thương hiệu, phải cập nhật 40.000 document.
- Thuộc tính tự do làm mapping lên 4.000 trường, ghi bắt đầu lỗi.
- Cần đổi analyzer của `name`: không đổi được tại chỗ, và đội không có quy trình dựng lại index không gián đoạn.

### 1.2 Mô hình hoá dữ liệu trong Elasticsearch là gì

Là quyết định **mỗi document chứa gì** và **quan hệ được biểu diễn thế nào** để truy vấn cần thiết chạy đúng và nhanh. Các công cụ:

1. **Phi chuẩn hoá** (denormalization): chép dữ liệu liên quan vào document (tên thương hiệu, tên danh mục, điểm đánh giá trung bình).
2. **Object và mảng object**: cấu trúc lồng trong document; bị **làm phẳng** khi đánh chỉ mục.
3. **`nested`**: mảng object được đánh chỉ mục như các document ẩn, giữ quan hệ trong từng object.
4. **`join`** (parent-child): document cha và con riêng biệt trên cùng shard, nối lúc truy vấn.
5. **Join phía ứng dụng**: hai truy vấn, ghép trong code.
6. **Index template, alias, reindex**: quản lý cấu trúc và thay đổi cấu trúc theo thời gian.

Hình dung một catalogue in. Thay vì in "sản phẩm 17 thuộc thương hiệu 4, tra trang 300 để biết thương hiệu 4 là gì", người ta in thẳng tên thương hiệu cạnh sản phẩm (phi chuẩn hoá). Mỗi mẫu áo có bảng biến thể in thành từng dòng màu–cỡ–giá riêng (nested), không in "màu: đỏ, xanh; cỡ: M, L" rồi để người đọc tự đoán đỏ đi với cỡ nào (làm phẳng).

### 1.3 Dùng để làm gì

- Biểu diễn sản phẩm có biến thể, đơn hàng có dòng hàng.
- Thuộc tính tự do (thông số kỹ thuật) mà không làm nổ mapping.
- Quan hệ một-nhiều cập nhật thường xuyên (câu hỏi và trả lời của sản phẩm).
- Đổi mapping, analyzer, số shard mà không gián đoạn.

### 1.4 Khi nào nên giữ ở database

Quan hệ nhiều-nhiều phức tạp, dữ liệu cần ràng buộc, truy vấn kiểu báo cáo nối nhiều bảng: để ở database hoặc kho dữ liệu. Elasticsearch nên chứa **mô hình đọc** (read model) đã được thiết kế cho truy vấn tìm kiếm, không phải bản chép của mô hình quan hệ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Inverted index và mapping](elasticsearch-inverted-index-mapping), [Query DSL](elasticsearch-query-dsl).

- **Mục 2**: thuật ngữ.
- **Mục 3**: phi chuẩn hoá; object và mảng bị làm phẳng; `nested` bên trong Lucene; `join`; join phía ứng dụng; mapping explosion; template và alias; reindex.
- **Mục 4**: sản phẩm có biến thể, `inner_hits`, thuộc tính tự do, đánh giá và hỏi đáp, template, reindex không gián đoạn, đổi tên thương hiệu, Spring Data.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Phi chuẩn hoá** | Chép dữ liệu liên quan vào document | `brand_name` trong sản phẩm |
| **`object`** | Trường lồng, làm phẳng khi đánh chỉ mục | `variants.color` |
| **`nested`** | Mảng object đánh chỉ mục như document ẩn | Biến thể màu–cỡ |
| **Block join** | Document con và cha liền nhau trong segment | Cơ chế của `nested` |
| **`join` field** | Quan hệ cha–con giữa document riêng | Sản phẩm – câu hỏi |
| **`inner_hits`** | Trả về object con nào đã khớp | Biến thể đỏ cỡ L |
| **Mapping explosion** | Số trường tăng không kiểm soát | 4.000 thuộc tính |
| **`flattened`** | Cả object thành một trường | `attributes` |
| **Index template** | Mẫu settings và mapping áp cho index mới | `products-*` |
| **Alias** | Tên trỏ tới một hoặc nhiều index | `products` → `products-v3` |
| **Reindex** | Chép document từ index này sang index khác | v2 → v3 |

**Mô hình tư duy:** Elasticsearch giỏi nhất khi **một truy vấn trả lời được bằng một document**. Mỗi cách biểu diễn quan hệ là một điểm trên trục giữa **nhanh khi đọc** (phi chuẩn hoá, mọi thứ trong một document) và **rẻ khi ghi** (tách ra, nối lúc đọc). Tìm kiếm thường đọc nhiều hơn ghi rất nhiều, nên mặc định nghiêng về phía phi chuẩn hoá, và chỉ tách khi chi phí ghi trở thành vấn đề.

## 3. Cơ chế hoạt động

Mục này đi từ cách Lucene lưu cấu trúc lồng, qua các cách biểu diễn quan hệ, tới cách thay đổi cấu trúc khi index đang chạy.

### 3.1 Phi chuẩn hoá

Document sản phẩm chứa sẵn những gì truy vấn cần:

```json
{
  "sku": "SKU-1001",
  "name": "Tai nghe Sony WH-1000XM5",
  "brand": { "id": "B-12", "name": "Sony" },
  "category": { "path": ["audio", "audio/headphones"], "name": "Tai nghe" },
  "rating": { "avg": 4.7, "count": 1832 },
  "seller": { "id": "4821", "name": "Sony Official Store", "tier": "mall" }
}
```

Lợi: lọc, tìm, sắp theo tên thương hiệu, danh mục, điểm đánh giá trong một truy vấn, không nối. Hại: khi thương hiệu đổi tên, mọi sản phẩm của nó phải được ghi lại (**update fan-out**), và trong lúc đó dữ liệu không nhất quán.

Cách cân bằng: phi chuẩn hoá những gì **ít thay đổi** và **cần cho truy vấn** (tên thương hiệu, đường dẫn danh mục, cấp người bán); không đưa vào những gì thay đổi liên tục mà truy vấn không cần (số lượng tồn kho chính xác, số lượt xem theo thời gian thực). Với dữ liệu tổng hợp (điểm đánh giá trung bình), cập nhật theo lô định kỳ thay vì mỗi lần có đánh giá mới.

### 3.2 Object và mảng: làm phẳng

Lucene không có khái niệm "object". Trường lồng được đánh chỉ mục dưới tên có dấu chấm, và **mảng object bị gộp thành mảng giá trị theo từng trường**:

```json
{ "sku": "TSHIRT-9", "variants": [ { "color": "đỏ",  "size": "M" },
                                   { "color": "xanh", "size": "L" } ] }
```

được đánh chỉ mục như:

```text
variants.color: [đỏ, xanh]
variants.size:  [M, L]
```

Quan hệ "đỏ đi với M" biến mất. Truy vấn `bool` `filter` `variants.color = đỏ` **và** `variants.size = L` khớp sản phẩm này, dù không tồn tại biến thể đỏ cỡ L.

Hệ quả thực tế: `object` chỉ an toàn khi mỗi document có **một** object (ví dụ `brand`), hoặc khi truy vấn không bao giờ kết hợp nhiều trường của cùng một phần tử mảng.

### 3.3 `nested` bên trong Lucene

Khai báo `variants` là `nested`:

1. Mỗi phần tử mảng được đánh chỉ mục như một **document Lucene ẩn** riêng, chứa trường của phần tử đó.
2. Các document ẩn được ghi **liền trước** document cha trong cùng segment, thành một **khối** (block); document cha đứng cuối khối. Thêm, sửa, xoá bất kỳ phần tử nào đều ghi lại **cả khối**.
3. Truy vấn `nested` chạy truy vấn con trên các document ẩn (mỗi document ẩn có đủ màu **và** cỡ của **một** biến thể, nên điều kiện kết hợp đúng), rồi dùng **bitset của các document cha** để ánh xạ mỗi document ẩn khớp tới cha của nó (document cha kế tiếp trong khối). Đây gọi là block join; bitset cha được cache.
4. Document ẩn không xuất hiện trong kết quả tìm kiếm bình thường; `_source` vẫn là JSON gốc của cha.

Chi phí:

- Số document Lucene tăng: 2 triệu sản phẩm × trung bình 8 biến thể = 18 triệu document Lucene. Ảnh hưởng tới kích thước chỉ mục, bộ nhớ của bitset, thời gian merge.
- Giới hạn bảo vệ: `index.mapping.nested_fields.limit` (50 trường kiểu nested mỗi index), `index.mapping.nested_objects.limit` (10.000 object nested mỗi document).
- Truy vấn `nested` chậm hơn truy vấn thường (thêm bước ánh xạ); aggregation cần `nested` aggregation để vào trong và `reverse_nested` để quay ra.

```flow
title: Mảng object bị làm phẳng nên khớp sai; nested giữ từng biến thể làm document ẩn
actors: Truy vấn đỏ và L, Mapping object, Mapping nested, Kết quả
Truy vấn đỏ và L -> Mapping object: filter variants.color = đỏ AND variants.size = L
Mapping object -> Mapping object: document lưu variants.color [đỏ, xanh], variants.size [M, L] | Quan hệ giữa màu và cỡ đã mất khi làm phẳng.
Mapping object --> Kết quả: khớp TSHIRT-9 | Sai: không có biến thể đỏ cỡ L.
Truy vấn đỏ và L -> Mapping nested: nested path variants: color = đỏ AND size = L
Mapping nested -> Mapping nested: duyệt document ẩn: (đỏ, M) không khớp, (xanh, L) không khớp | Mỗi document ẩn là một biến thể trọn vẹn.
Mapping nested -> Mapping nested: không document ẩn nào khớp: không ánh xạ lên cha
Mapping nested --> Kết quả: không khớp TSHIRT-9 | Đúng.
note Kết quả: cái giá: mỗi biến thể là một document Lucene; sửa một biến thể ghi lại cả khối sản phẩm
```

### 3.4 `join`: parent-child

Trường kiểu `join` khai báo quan hệ, ví dụ `product` là cha của `question`:

1. Document cha và con là **document riêng**, ghi và cập nhật độc lập.
2. Con phải nằm **cùng shard** với cha: ghi con với `routing` = id cha.
3. Truy vấn `has_child` (cha có con khớp), `has_parent` (con có cha khớp), `parent_id` nối lúc truy vấn bằng **global ordinals** của trường join (ánh xạ id cha sang số thứ tự trong shard).
4. Chi phí ở lúc **đọc**: truy vấn join chậm hơn nested nhiều lần, global ordinals của trường join tốn heap và phải dựng lại sau refresh (thường để `eager_global_ordinals`).

Dùng khi: số con mỗi cha lớn hoặc không giới hạn, con cập nhật thường xuyên và độc lập, và truy vấn join hiếm. Một mức quan hệ; nhiều mức lồng làm chậm theo cấp số.

### 3.5 Join phía ứng dụng

Hai truy vấn, ghép trong code:

1. Tìm id người bán thoả điều kiện ("người bán có cửa hàng ở Hà Nội và được xác minh") trong index `sellers`.
2. Tìm sản phẩm với `terms: {seller.id: [...]}`.

Hoặc dùng **terms lookup**: truy vấn `terms` lấy danh sách giá trị từ một trường của document khác (`index`, `id`, `path`), ví dụ danh sách sản phẩm yêu thích của khách. Phù hợp khi tập id nhỏ (vài nghìn); tập lớn hơn làm truy vấn `terms` nặng (`index.max_terms_count`, mặc định 65.536).

### 3.6 Mapping explosion

Mỗi trường mới làm cluster state lớn thêm (master phải phát mapping cho mọi node), và mỗi trường có cấu trúc chỉ mục riêng trên mỗi shard. Giới hạn mặc định:

| Thiết lập | Mặc định |
|---|---|
| `index.mapping.total_fields.limit` | 1.000 |
| `index.mapping.depth.limit` | 20 |
| `index.mapping.nested_fields.limit` | 50 |
| `index.mapping.nested_objects.limit` | 10.000 |
| `index.mapping.field_name_length.limit` | Không giới hạn |

Nguồn gây nổ phổ biến: thuộc tính tự do của người bán (`attributes.pin_dung_luong`, `attributes.Dung lượng pin`...), header HTTP và nhãn trong log, khoá động trong JSON (map theo id). Cách xử lý:

1. **`flattened`**: cả object thành **một** trường; mọi giá trị lá được đánh chỉ mục như `keyword`, truy vấn theo khoá con (`attributes.color: red`) vẫn được. Không có analyzer, không có kiểu số (range so sánh theo chuỗi).
2. **Mảng khoá–giá trị nested**: `attributes: [{key: "pin", value_text: "5000mAh", value_num: 5000}]`: số trường cố định, truy vấn khoá và giá trị cùng nhau đúng nhờ nested, có kiểu số thật.
3. **`dynamic: false`** cho phần không cần tìm: vẫn nằm trong `_source`.
4. **Dynamic template** đưa khoá động vào kiểu hợp lý, kèm giới hạn.

### 3.7 Index template và alias

- **Component template**: khối settings hoặc mapping dùng lại (analyzer tiếng Việt, cấu hình refresh).
- **Index template**: ghép component template, áp cho index có tên khớp mẫu, có độ ưu tiên. Index mới (bằng tay, bằng rollover, bằng data stream) tự nhận cấu hình đúng.
- **Alias**: tên ảo trỏ tới một hoặc nhiều index; có thể kèm `filter` và `routing`; một alias trỏ nhiều index có một index được đánh dấu `is_write_index` để nhận ghi.
- Thao tác `_aliases` với nhiều hành động (`remove` + `add`) là **nguyên tử**: không có thời điểm alias trỏ vào không index nào.

Ứng dụng luôn đọc ghi qua alias (`products`), không qua tên thật (`products-v3`): đổi index bên dưới không cần deploy ứng dụng.

### 3.8 Reindex

`_reindex` đọc document từ index nguồn (dùng scroll hoặc slice nội bộ) và ghi vào index đích theo lô, với mapping của đích:

1. Chạy dưới dạng task (`wait_for_completion=false`), song song bằng `slices`, giới hạn tốc độ bằng `requests_per_second`.
2. Có thể biến đổi bằng `script` hoặc ingest pipeline trong lúc chép.
3. Reindex từ cluster khác (`remote`) khi chuyển cluster hoặc nâng cấp lớn.
4. Chỉ chép được dữ liệu có trong `_source`; trường bị loại khỏi `_source` mất.

Reindex là ảnh chụp tại lúc bắt đầu; những thay đổi sau đó phải được ghi bù (mục 4.6), hoặc nguồn sự thật (database) được dùng để dựng lại (bài [Đồng bộ database](elasticsearch-sync-database)).

```flow
title: Reindex sang index mới rồi hoán đổi alias, ứng dụng không gián đoạn
actors: Đội nền tảng, products-v2 (đang phục vụ), products-v3 (mới), Alias products
Đội nền tảng -> products-v3 (mới): tạo với mapping mới (analyzer mới), refresh -1, replica 0
Đội nền tảng -> products-v3 (mới): _reindex từ products-v2, slices auto | Ứng dụng vẫn đọc ghi qua alias products → v2.
note products-v2 (đang phục vụ): trong lúc reindex, luồng đồng bộ ghi vào cả v2 và v3 (hoặc ghi lại thay đổi để bù)
products-v3 (mới) --> Đội nền tảng: reindex xong 2 triệu document
Đội nền tảng -> products-v3 (mới): bật refresh, replica 1; chạy kiểm tra số lượng và rank eval
Đội nền tảng -> Alias products: _aliases: remove v2, add v3 trong một request | Nguyên tử: không lúc nào alias trống.
Alias products -> products-v3 (mới): mọi truy vấn và lượt ghi mới đi vào v3
Đội nền tảng -> products-v2 (đang phục vụ): giữ 3 ngày để quay lại, rồi xoá
```

## 4. Sử dụng trong thực tế

### 4.1 Sản phẩm có biến thể bằng `nested`

```http
PUT /products-v3
{
  "mappings": {
    "properties": {
      "sku":   { "type": "keyword" },
      "name":  { "type": "text", "analyzer": "vi_index", "search_analyzer": "vi_search" },
      "brand": { "properties": { "id": { "type": "keyword" }, "name": { "type": "keyword" } } },
      "min_price": { "type": "long" },
      "any_in_stock": { "type": "boolean" },
      "variants": {
        "type": "nested",
        "properties": {
          "variant_sku": { "type": "keyword" },
          "color":       { "type": "keyword" },
          "size":        { "type": "keyword" },
          "price":       { "type": "long" },
          "in_stock":    { "type": "boolean" }
        }
      }
    }
  }
}
```

Truy vấn "áo thun, đỏ, cỡ L, còn hàng, dưới 300 nghìn":

```http
GET /products/_search
{
  "query": { "bool": {
    "must":   [ { "match": { "name": "áo thun" } } ],
    "filter": [ { "nested": { "path": "variants", "query": { "bool": { "filter": [
                  { "term":  { "variants.color": "đỏ" } },
                  { "term":  { "variants.size": "L" } },
                  { "term":  { "variants.in_stock": true } },
                  { "range": { "variants.price": { "lte": 300000 } } } ] } } } } ] } }
}
```

Điểm quyết định:

- Mọi điều kiện của **cùng một biến thể** nằm trong **một** truy vấn `nested`: chúng phải đúng trên cùng document ẩn. Tách thành hai `nested` riêng (một cho màu, một cho cỡ) lại cho kết quả sai như object.
- `min_price`, `any_in_stock` ở cấp sản phẩm (tính sẵn lúc ghi): sắp xếp theo giá và lọc "còn hàng" chung không cần vào nested; rẻ hơn nhiều.
- Biến thể có giới hạn tự nhiên (vài chục): nằm xa giới hạn 10.000 object.

### 4.2 Trả về biến thể đã khớp bằng `inner_hits`

Giao diện muốn hiển thị ảnh và giá của đúng biến thể đỏ cỡ L:

```json
{ "nested": { "path": "variants",
    "query": { "bool": { "filter": [ { "term": { "variants.color": "đỏ" } },
                                     { "term": { "variants.size": "L" } } ] } },
    "inner_hits": { "size": 1, "_source": ["variants.variant_sku", "variants.price"],
                    "sort": [ { "variants.price": "asc" } ] } } }
```

Mỗi kết quả có thêm `inner_hits.variants.hits` chứa biến thể khớp rẻ nhất. `inner_hits` chạy thêm một bước fetch cho mỗi kết quả; giới hạn `size` và trường trả về để không làm chậm trang.

### 4.3 Thuộc tính tự do không làm nổ mapping

Thông số kỹ thuật do người bán nhập (pin, RAM, chất liệu, hàng nghìn khoá khác nhau). ShopNow dùng cả hai kiểu, cho hai nhu cầu:

```json
"specs_flat": { "type": "flattened" },
"specs": { "type": "nested", "properties": {
    "key":       { "type": "keyword" },
    "value_kw":  { "type": "keyword" },
    "value_num": { "type": "double" } } }
```

- `specs_flat`: lọc nhanh theo khoá–giá trị chuỗi (`specs_flat.chat_lieu: "cotton"`), một trường duy nhất trong mapping.
- `specs`: lọc khoảng số đúng kiểu (`key = "pin_mah" AND value_num >= 5000`) bằng `nested`, và facet theo khoá bằng `nested` aggregation.

Phía nạp dữ liệu chuẩn hoá khoá (chữ thường, bỏ dấu, gạch dưới: "Dung lượng pin" → `dung_luong_pin`) và ánh xạ đơn vị (`mAh`) thành số; chỉ những khoá được đội danh mục duyệt mới vào `specs` dạng số.

### 4.4 Đánh giá và hỏi đáp

- **Đánh giá**: hàng trăm nghìn mỗi sản phẩm phổ biến, thêm liên tục. Không đưa vào document sản phẩm (mỗi đánh giá mới ghi lại cả sản phẩm và mọi biến thể nested). Index `reviews` riêng cho trang đánh giá; sản phẩm chỉ giữ `rating.avg`, `rating.count`, cập nhật mỗi giờ bằng job tổng hợp.
- **Hỏi đáp**: cần truy vấn "sản phẩm có câu hỏi chưa trả lời" cho trang quản trị người bán. Dùng `join` vì câu hỏi cập nhật độc lập (trả lời, ẩn) và số lượng không giới hạn:

```http
PUT /catalog-qa
{ "mappings": { "properties": {
    "relation": { "type": "join", "relations": { "product": "question" }, "eager_global_ordinals": true },
    "answered": { "type": "boolean" } } } }

PUT /catalog-qa/_doc/Q-77?routing=SKU-1001
{ "relation": { "name": "question", "parent": "SKU-1001" }, "text": "Có chống nước không?", "answered": false }

GET /catalog-qa/_search
{ "query": { "has_child": { "type": "question",
    "query": { "term": { "answered": false } } } } }
```

Truy vấn `has_child` chỉ phục vụ trang quản trị (ít request), nên chi phí join chấp nhận được; trang tìm kiếm của khách không dùng join.

### 4.5 Index template và component template

```http
PUT /_component_template/vi-analysis
{ "template": { "settings": { "analysis": { "analyzer": { "vi_index": { "...": "..." } } } } } }

PUT /_component_template/search-defaults
{ "template": { "settings": { "number_of_shards": 1, "number_of_replicas": 1,
                              "refresh_interval": "1s" } } }

PUT /_index_template/products
{ "index_patterns": ["products-v*"],
  "composed_of": ["vi-analysis", "search-defaults"],
  "priority": 200,
  "template": { "mappings": { "dynamic": "strict", "properties": { "...": "..." } } } }
```

Điểm quyết định: template nằm trong repo, áp bằng pipeline (giống migration database); mọi index `products-vN` tạo ra đều nhất quán; component `vi-analysis` dùng chung cho `products`, `articles`, `sellers`.

### 4.6 Reindex không gián đoạn khi đổi analyzer

Quy trình ShopNow (dữ liệu nguồn ở PostgreSQL, luồng đồng bộ qua Kafka, bài [Đồng bộ database](elasticsearch-sync-database)):

1. Ghi nhận mốc thời gian `T0`.
2. Tạo `products-v4` theo template mới; tắt refresh, bỏ replica.
3. Dựng dữ liệu: `_reindex` từ `products-v3` (nhanh, khi chỉ đổi analyzer và mọi thứ có trong `_source`), hoặc nạp lại từ database (khi đổi cấu trúc document).
4. **Bắt kịp**: luồng đồng bộ có một consumer group thứ hai ghi vào `products-v4`, bắt đầu đọc từ offset ứng với `T0` trừ vài phút; dùng external version (version của database) nên ghi trùng hay đến muộn đều vô hại.
5. Bật refresh, replica; kiểm tra `docs.count` khớp, chạy `_rank_eval` so với v3.
6. Hoán đổi alias nguyên tử:

```http
POST /_aliases
{ "actions": [
    { "remove": { "index": "products-v3", "alias": "products" } },
    { "add":    { "index": "products-v4", "alias": "products", "is_write_index": true } } ] }
```

7. Dừng consumer ghi v3 sau vài ngày, xoá v3.

Điểm quyết định: bước 4 là phần hay bị bỏ quên; thiếu nó, các thay đổi trong lúc reindex (có thể kéo dài hàng giờ) bị mất khi hoán đổi alias. Quay lại chỉ là hoán đổi alias ngược lại, miễn v3 vẫn được ghi.

### 4.7 Thương hiệu đổi tên: fan-out có kiểm soát

Sự kiện `BrandRenamed {id: "B-12", name: "Sony Việt Nam"}` cần cập nhật 40.000 sản phẩm:

```http
POST /products/_update_by_query?conflicts=proceed&wait_for_completion=false&slices=auto&requests_per_second=2000
{
  "query":  { "term": { "brand.id": "B-12" } },
  "script": { "source": "ctx._source.brand.name = params.n", "params": { "n": "Sony Việt Nam" } }
}
```

Điểm quyết định: lọc theo `brand.id` (khoá ổn định), không theo tên; `requests_per_second` giới hạn tốc độ để không ảnh hưởng tìm kiếm; `conflicts=proceed` và luồng đồng bộ chính (đọc từ database) sẽ ghi đè đúng giá trị với những document xung đột. Đồng thời database là nơi đổi tên trước, nên mọi lần đồng bộ sau đều mang tên mới. Nếu đổi tên xảy ra thường xuyên với số lượng lớn, đó là dấu hiệu trường đó không nên được phi chuẩn hoá (chỉ giữ `brand.id`, giao diện tra tên từ cache).

### 4.8 Ánh xạ trong Spring Data Elasticsearch

```java
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

@Document(indexName = "products", createIndex = false)
public record ProductSearchDoc(
        @Id String sku,
        @Field(type = FieldType.Text) String name,
        @Field(type = FieldType.Object) BrandRef brand,
        @Field(name = "min_price", type = FieldType.Long) long minPrice,
        @Field(type = FieldType.Nested) List<Variant> variants) {

    public record BrandRef(@Field(type = FieldType.Keyword) String id,
                           @Field(type = FieldType.Keyword) String name) {}

    public record Variant(@Field(name = "variant_sku", type = FieldType.Keyword) String variantSku,
                          @Field(type = FieldType.Keyword) String color,
                          @Field(type = FieldType.Keyword) String size,
                          @Field(type = FieldType.Long) long price,
                          @Field(name = "in_stock", type = FieldType.Boolean) boolean inStock) {}
}
```

`createIndex = false`: mapping thật do template quản lý; annotation chỉ để Spring ánh xạ dữ liệu. Một test so sánh mapping suy ra từ class với mapping thật (`_mapping`) bắt sớm việc hai bên lệch nhau.

### 4.9 Thử trường mới bằng runtime field trước khi reindex

Đội sản phẩm muốn lọc "sản phẩm giảm giá trên 30%" và sắp theo mức giảm. Tính sẵn `discount_pct` lúc ghi là cách đúng về lâu dài, nhưng cần đổi mapping và reindex. Để thử ý tưởng trong một tuần, ShopNow dùng **runtime field**: trường được tính lúc truy vấn bằng script Painless, không đánh chỉ mục.

```http
PUT /products/_mapping
{
  "runtime": {
    "discount_pct": {
      "type": "double",
      "script": {
        "source": "if (doc['list_price'].size() == 0 || doc['list_price'].value == 0) { return; } double d = 1.0 - (double) doc['min_price'].value / doc['list_price'].value; emit(Math.round(d * 1000) / 10.0);"
      }
    }
  }
}

GET /products/_search
{
  "query": { "bool": {
    "must":   [ { "match": { "name": "tai nghe" } } ],
    "filter": [ { "range": { "discount_pct": { "gte": 30 } } } ] } },
  "sort": [ { "discount_pct": "desc" } ],
  "fields": ["discount_pct"],
  "size": 24
}
```

Cơ chế: với mỗi document **đã qua các điều kiện khác**, script đọc doc values của `list_price` và `min_price`, tính, rồi áp `range` và sắp xếp. Không có BKD tree hay doc values cho `discount_pct`, nên mọi thứ đi qua script.

Điểm quyết định:

- Script đọc `doc[...]` (doc values) chứ không đọc `params._source`: nhanh hơn nhiều; đó là lý do `list_price`, `min_price` phải là trường số có doc values.
- Điều kiện `match` và các filter đánh chỉ mục thu hẹp tập trước; runtime field chỉ chạy trên phần còn lại. Đặt runtime field là điều kiện duy nhất trên toàn index sẽ chạy script cho 2 triệu document.
- Đo bằng profile: truy vấn có runtime field ở ShopNow chậm hơn khoảng 3 lần so với trường đánh chỉ mục; chấp nhận được cho thử nghiệm với một phần lưu lượng.
- Khi tính năng được giữ lại, thêm `discount_pct` thật vào template (tính trong luồng đồng bộ), dựng `products-vN+1` theo mục 4.6, rồi xoá runtime field. Runtime field cũng định nghĩa được ngay trong request (`runtime_mappings`) khi chỉ một truy vấn cần nó.

Kiểm chứng: so kết quả của runtime field với cột tính trong database cho một mẫu sản phẩm; theo dõi p95 của truy vấn dùng nó trong thời gian thử nghiệm.

## 5. Bẫy thường gặp và sự cố

### 5.1 Mảng object làm khớp sai

- **Triệu chứng:** lọc "đỏ, cỡ L" ra sản phẩm không có biến thể đó; khách đặt rồi bị huỷ vì không có hàng.
- **Nguyên nhân gốc:** `variants` là `object`; mảng bị làm phẳng.
- **Khắc phục ngay:** chuyển sang `nested` (index mới, reindex).
- **Phòng ngừa:** review mapping: mọi mảng object có truy vấn kết hợp nhiều trường phải là `nested`.

### 5.2 Nested quá lớn làm ghi chậm

- **Triệu chứng:** cập nhật tồn kho của một biến thể mất 200 ms; merge chạy liên tục; một số sản phẩm có 3.000 biến thể.
- **Nguyên nhân gốc:** mọi thay đổi ghi lại cả khối (sản phẩm và mọi biến thể); tồn kho cập nhật dày.
- **Khắc phục ngay:** gom cập nhật tồn kho, chỉ đồng bộ `in_stock`.
- **Phòng ngừa:** dữ liệu biến động nhanh không nằm trong nested; sản phẩm quá nhiều biến thể tách thành document theo biến thể.

### 5.3 Mapping explosion từ thuộc tính tự do

- **Triệu chứng:** `Limit of total fields [1000] has been exceeded`; master chậm khi cập nhật mapping.
- **Nguyên nhân gốc:** `attributes` dạng object động.
- **Khắc phục ngay:** `dynamic: false` cho `attributes`.
- **Phòng ngừa:** `flattened` hoặc khoá–giá trị nested.

### 5.4 Hoán đổi alias làm mất thay đổi

- **Triệu chứng:** sau khi chuyển sang `products-v4`, giá của khoảng 3.000 sản phẩm là giá cũ.
- **Nguyên nhân gốc:** reindex chạy 2 giờ; thay đổi trong thời gian đó chỉ ghi vào v3.
- **Khắc phục ngay:** chạy bù đồng bộ từ database cho khoảng thời gian reindex.
- **Phòng ngừa:** bước bắt kịp với external version (mục 4.6); kiểm tra mẫu ngẫu nhiên so với database trước khi hoán đổi.

### 5.5 Ứng dụng dùng tên index thật

- **Triệu chứng:** sau khi hoán đổi alias, một service vẫn ghi vào `products-v3` cũ.
- **Nguyên nhân gốc:** service đó cấu hình tên index thật.
- **Khắc phục ngay:** đổi cấu hình, chạy bù.
- **Phòng ngừa:** chỉ cấp quyền ghi qua alias; tìm mọi chỗ dùng tên có hậu tố phiên bản.

:::pitfall Dùng parent-child cho tìm kiếm chính
`has_child`/`has_parent` nối lúc truy vấn bằng global ordinals: chậm hơn nested và phi chuẩn hoá nhiều lần, tốn heap, và chậm dần khi số cha con tăng. Trang tìm kiếm của khách nên chạy trên document phi chuẩn hoá; join chỉ cho truy vấn nội bộ ít tần suất, khi chi phí ghi của nested không chấp nhận được.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách biểu diễn | Đúng với điều kiện nhiều trường | Tốc độ đọc | Chi phí ghi | Dùng khi |
|---|---|---|---|---|
| Phi chuẩn hoá (giá trị đơn) | Có | Nhanh nhất | Fan-out khi dữ liệu nguồn đổi | Thuộc tính ít đổi |
| `object` mảng | Không | Nhanh | Thấp | Mảng không truy vấn kết hợp |
| `nested` | Có | Chậm hơn vừa phải | Ghi lại cả khối | Mảng nhỏ, ít đổi |
| `join` | Có | Chậm | Thấp, độc lập | Nhiều con, đổi thường xuyên, truy vấn hiếm |
| Join phía ứng dụng | Có | Hai truy vấn | Thấp | Tập id nhỏ |
| Index riêng | Có | Theo truy vấn | Độc lập | Dữ liệu dùng ở màn hình khác |

| Cách thay đổi mapping | Không gián đoạn | Công sức |
|---|---|---|
| Thêm trường mới | Có (trường mới cho document mới) | Thấp |
| Đổi `search_analyzer`, đồng nghĩa updateable | Có | Thấp |
| Runtime field tạm thời | Có | Thấp; chậm khi truy vấn |
| Index mới + reindex + alias | Có, nếu có bước bắt kịp | Trung bình |
| Đổi tại chỗ kiểu trường | Không làm được | — |

## 7. Vận hành production

- **Mọi truy cập qua alias**; tên index có phiên bản; quyền ghi chỉ cấp cho alias.
- **Template trong repo**, áp bằng pipeline; review mapping như review schema database.
- **Giới hạn mapping** giữ mặc định hoặc nâng có chủ đích kèm cảnh báo khi số trường vượt 80% giới hạn (`GET /_cluster/stats` và `_mapping`).
- **Theo dõi document Lucene** (`docs.count` trong `_cat/indices` gồm cả document nested ẩn ở cấp segment, qua `_cat/segments`): tăng đột biến là dấu hiệu nested phình.
- **Quy trình reindex** viết thành runbook có bước bắt kịp, kiểm tra số lượng và chất lượng, hoán đổi alias, giữ bản cũ để quay lại.
- **Fan-out**: theo dõi số task `update_by_query` đang chạy và tốc độ; đổi dữ liệu phi chuẩn hoá hàng loạt chạy ngoài giờ cao điểm.

## 8. Góc phỏng vấn

:::interview "object, nested và parent-child khác nhau thế nào? Vấn đề mảng bị làm phẳng."
Lucene không có object: trường lồng được đánh chỉ mục với tên có dấu chấm, và mảng object bị gộp thành mảng giá trị theo từng trường, nên mất quan hệ giữa các trường của cùng phần tử ("đỏ, cỡ L" khớp sản phẩm có đỏ cỡ M và xanh cỡ L). `nested` đánh chỉ mục mỗi phần tử như một document Lucene ẩn nằm cùng khối với cha, truy vấn `nested` khớp trên từng phần tử rồi ánh xạ lên cha qua bitset; đúng nhưng tăng số document, mỗi thay đổi ghi lại cả khối, có giới hạn số object. `join` parent-child lưu cha và con là document riêng cùng shard (routing theo cha), cập nhật độc lập, nối lúc truy vấn bằng global ordinals: ghi rẻ, đọc chậm. Mặc định ưu tiên phi chuẩn hoá, nested cho mảng nhỏ ít đổi, join khi con nhiều và đổi thường.
:::

:::interview "Đổi mapping của index đang chạy mà không gián đoạn thế nào?"
Kiểu trường và analyzer lúc ghi không đổi tại chỗ được (chỉ thêm trường, đổi `search_analyzer`, đồng nghĩa updateable). Quy trình: ứng dụng luôn đọc ghi qua alias; tạo index mới phiên bản kế tiếp theo template mới (tắt refresh, bỏ replica khi nạp); dựng dữ liệu bằng `_reindex` hoặc nạp lại từ nguồn sự thật; bắt kịp các thay đổi xảy ra trong lúc dựng (consumer thứ hai đọc từ mốc trước khi bắt đầu, external version để ghi trùng vô hại); bật refresh và replica, kiểm tra số lượng và chất lượng; hoán đổi alias bằng một request `_aliases` nguyên tử; giữ index cũ vài ngày để quay lại.
:::

:::interview "Mapping explosion là gì? Phòng tránh ra sao?"
Số trường trong mapping tăng không kiểm soát do dynamic mapping với khoá động (thuộc tính tự do, nhãn log, map theo id). Hậu quả: cluster state phình, master chậm phát mapping, mỗi trường tốn cấu trúc chỉ mục trên mỗi shard, và khi vượt `index.mapping.total_fields.limit` (1.000) thì ghi lỗi. Phòng tránh: mapping tường minh, `dynamic: strict` hoặc `false` cho phần tự do; `flattened` để cả object thành một trường; mô hình khoá–giá trị nested khi cần kiểu số; dynamic template cho log; chuẩn hoá khoá ở phía nạp; cảnh báo khi số trường gần giới hạn thay vì nâng giới hạn tuỳ ý.
:::

## Key takeaways

- Thiết kế để một truy vấn trả lời bằng một document: phi chuẩn hoá thứ ít đổi và cần cho truy vấn.
- Mảng object bị làm phẳng; dùng `nested` khi truy vấn kết hợp nhiều trường của cùng phần tử, nhớ chi phí ghi lại cả khối.
- `join` cho quan hệ nhiều con, đổi thường xuyên, truy vấn hiếm; không cho tìm kiếm chính.
- Chặn mapping explosion bằng `flattened`, khoá–giá trị nested, `dynamic: false`.
- Đọc ghi qua alias; đổi mapping bằng index mới, reindex, bước bắt kịp và hoán đổi alias nguyên tử.
