---
id: art-elasticsearch-shards-sizing
slug: elasticsearch-shards-sizing
title: "Shard, replica và sizing Elasticsearch: oversharding, data stream, ILM, hot-warm"
summary: "Chọn số shard và replica: chi phí mỗi shard, kích thước nên có, oversharding, split và shrink; cấp phát shard khi node chết; dữ liệu theo thời gian với data stream, rollover, ILM, hot-warm-cold; ước lượng dung lượng."
topic: elasticsearch
subtopic: "Nâng cao"
level: advanced
readTimeMin: 28
tags: [elasticsearch, shards, replicas, sizing, ilm, data-streams, hot-warm]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-04, q-elasticsearch-29]
relatedArticles: [elasticsearch-fundamentals, elasticsearch-write-path-nrt, elasticsearch-search-execution, elasticsearch-data-modeling, elasticsearch-operations]
---

Số primary shard là một trong số ít quyết định trong Elasticsearch không sửa được tại chỗ, và cũng là quyết định bị làm sai thường xuyên nhất. Ít shard quá thì một index lớn không tận dụng được nhiều máy và mỗi shard trở nên khó di chuyển. Nhiều shard quá, kiểu "mỗi ngày một index, mỗi index 5 shard, giữ 2 năm", thì cluster có hàng chục nghìn shard nhỏ, master chậm, mỗi truy vấn chạm hàng trăm shard, và heap bị ăn dần cho chi phí quản lý. Bài này giải thích một shard tốn gì, chọn số shard và replica theo dữ liệu nào, điều gì xảy ra khi node chết, và cách quản lý dữ liệu theo thời gian (log, sự kiện, đơn hàng) bằng data stream và ILM.

## 1. Tổng quan: sizing là gì và tại sao cần

Mục này trả lời: shard và replica ảnh hưởng gì tới hiệu năng, độ sẵn sàng và chi phí, và vì sao dữ liệu theo thời gian cần cách quản lý riêng.

### 1.1 Vấn đề cần giải quyết

Hiện trạng của **ShopNow** sau hai năm:

- Log ứng dụng: mỗi service mỗi ngày một index, 5 shard, 1 replica, giữ 400 ngày: hơn 60.000 shard, đa số vài chục MB. Master mất nhiều giây cho mỗi thay đổi; khởi động lại cluster mất hơn một giờ.
- Index `products` (6 GB) có 12 shard "cho chắc": truy vấn chạm 12 shard, chậm hơn khi dùng 1 shard.
- Index `orders` một khối 900 GB, 5 shard (180 GB mỗi shard): mỗi lần node chết, khôi phục một shard mất hàng giờ.
- Một AZ mất mạng làm một số index đỏ vì primary và replica nằm cùng AZ.

### 1.2 Sizing là gì

Sizing là chọn:

1. **Số primary shard** của mỗi index: quyết định kích thước mỗi shard và song song tối đa.
2. **Số replica**: độ sẵn sàng và thông lượng đọc.
3. **Cách chia dữ liệu theo thời gian**: index theo ngày, tháng, hay theo kích thước (rollover).
4. **Vị trí** của shard: node nào, vùng nào, tầng phần cứng nào (nóng, ấm, lạnh).
5. **Số node, RAM, đĩa** để chứa tất cả với dư địa cho sự cố.

Hình dung một chuỗi kho hàng. Mỗi thùng hàng (shard) cần một chỗ đứng, một nhân viên kiểm kê, một dòng trong sổ quản lý (chi phí cố định), bất kể thùng to hay nhỏ. Thùng quá to thì khó di chuyển khi một kho đóng cửa; quá nhiều thùng nhỏ thì sổ quản lý dày cộp và nhân viên chạy đi chạy lại. Hàng mới vào kho trung tâm gần cửa (hot), hàng cũ chuyển sang kho rẻ hơn ở ngoại ô (warm, cold), hàng quá hạn thì thanh lý (delete).

### 1.3 Dùng để làm gì

- Index tìm kiếm (sản phẩm): ít shard, nhiều replica nếu cần thông lượng đọc.
- Index nghiệp vụ lớn (đơn hàng): shard vừa phải, chia theo thời gian hoặc theo khách thuê.
- Log, metric, sự kiện: data stream, rollover theo kích thước, ILM chuyển tầng và xoá.
- Lập kế hoạch dung lượng và chi phí.

### 1.4 Khi nào cần xem lại

Khi index tăng gấp nhiều lần, khi số shard của cluster vượt vài nghìn mỗi node, khi khôi phục sau sự cố chậm, khi chi phí lưu trữ log tăng nhanh, hoặc khi chuẩn bị triển khai đa vùng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Đường ghi](elasticsearch-write-path-nrt), [Thực thi truy vấn](elasticsearch-search-execution).

- **Mục 2**: thuật ngữ.
- **Mục 3**: một shard tốn gì; kích thước shard nên có; số primary cố định, split và shrink; replica; cấp phát shard và nhận biết vùng; khi node chết; dữ liệu theo thời gian, data stream, rollover, ILM, data tier; ước lượng dung lượng.
- **Mục 4**: số shard cho `products`, `orders` theo tháng, log bằng data stream và ILM, nhận biết vùng, sửa oversharding, split khi tăng trưởng, bảng ước lượng, khởi động lại có trì hoãn cấp phát.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định / gợi ý |
|---|---|---|
| **Primary shard** | Phần dữ liệu gốc của index | 1 (từ Elasticsearch 7) |
| **Replica** | Bản sao của primary | 1 |
| **Oversharding** | Quá nhiều shard nhỏ | Shard dưới vài GB hàng loạt |
| **Split / shrink** | Tăng / giảm số primary theo bội số | Index phải chỉ đọc |
| **Allocation** | Master quyết định shard ở node nào | Cân bằng số shard và đĩa |
| **Awareness** | Rải bản sao theo thuộc tính (vùng) | `cluster.routing.allocation.awareness.attributes` |
| **Data stream** | Tên ghi duy nhất trên nhiều index nền theo thời gian | `logs-app-default` |
| **Rollover** | Tạo index nền mới khi đạt điều kiện | 50 GB mỗi primary shard hoặc 30 ngày |
| **ILM** | Chính sách vòng đời: hot, warm, cold, frozen, delete | — |
| **Data tier** | Vai trò node theo tầng phần cứng | `data_hot`, `data_warm`, `data_cold`, `data_frozen` |
| **Delayed allocation** | Chờ trước khi cấp phát lại replica khi node rời | 1 phút |

**Mô hình tư duy:** mỗi shard có **chi phí cố định** (quản lý, bộ nhớ, file, luồng khi truy vấn) và **chi phí theo kích thước** (đĩa, thời gian di chuyển, thời gian khôi phục). Sizing tốt là giữ mỗi shard **đủ lớn** để chi phí cố định không đáng kể, **đủ nhỏ** để di chuyển và khôi phục nhanh, và **đủ nhiều** để dùng hết các node cần cho thông lượng.

## 3. Cơ chế hoạt động

Mục này đi từ chi phí của một shard, qua cách master đặt và di chuyển shard, tới vòng đời của dữ liệu theo thời gian.

### 3.1 Một shard tốn gì

1. **Trên data node**: mỗi shard là một index Lucene với các segment; mỗi segment có file mở, cấu trúc trong bộ nhớ (một phần nhỏ trên heap), và chi phí khi tìm (mỗi truy vấn duyệt từng segment của từng shard). Từ Elasticsearch 8, chi phí heap mỗi shard đã giảm nhiều (term index qua mmap, mapping dùng chung giữa index giống nhau), nên quy tắc cũ "20 shard mỗi GB heap" không còn là giới hạn chính; nhưng chi phí mỗi **trường** trong mỗi shard và chi phí theo số segment vẫn còn.
2. **Trên master**: mỗi shard là một mục trong cluster state; mỗi thay đổi (tạo index, di chuyển shard, đổi mapping) phải phát cluster state mới tới mọi node. Hàng chục nghìn shard làm mỗi thay đổi chậm.
3. **Khi truy vấn**: mỗi shard bị hỏi là một tác vụ trong thread pool `search`, một bộ kết quả trung gian cần gộp. Truy vấn trên 500 shard 10 MB chậm hơn nhiều so với trên 5 shard 1 GB cùng tổng dữ liệu.
4. **Giới hạn bảo vệ**: `cluster.max_shards_per_node` (mặc định 1.000 shard trên mỗi data node không thuộc tầng frozen) chặn tạo thêm index khi vượt.

### 3.2 Kích thước shard nên có

Hướng dẫn chung của Elastic:

- Shard khoảng **10–50 GB** (dữ liệu tìm kiếm thường ở nửa dưới, log ở nửa trên).
- Không quá khoảng **200 triệu document** mỗi shard.
- Số primary của index tìm kiếm nhỏ (dưới vài chục GB): **1**, tăng replica nếu cần thông lượng đọc.

Lý do của cận trên: shard 200 GB mất hàng giờ để khôi phục hoặc di chuyển (giới hạn tốc độ khôi phục mặc định `indices.recovery.max_bytes_per_sec` 40 MB/giây cho node thường), trong suốt thời gian đó cluster thiếu bản sao. Lý do của cận dưới: chi phí cố định ở mục 3.1.

Hệ quả thực tế: số shard là **kết quả của kích thước dữ liệu** chia cho kích thước shard mục tiêu, không phải con số đẹp chọn trước.

### 3.3 Số primary cố định: split, shrink, reindex

Vì document được định tuyến bằng `hash(_routing) % số primary`, đổi số primary làm sai vị trí của mọi document. Ba cách thay đổi:

1. **Split API**: tăng số primary theo **bội số** (2 → 4, 3 → 9). Index nguồn phải chỉ đọc (`index.blocks.write: true`). Elasticsearch tạo index mới, liên kết cứng (hard link) file segment khi có thể, rồi xoá dần document không thuộc shard mới. Số lần split tối đa phụ thuộc `index.number_of_routing_shards` (đặt lúc tạo index).
2. **Shrink API**: giảm số primary về một **ước số** (12 → 6, 3, 2, 1). Một bản của mọi shard nguồn phải nằm trên **cùng một node**, index chỉ đọc. Dùng cho index thời gian đã ngừng ghi (pha warm của ILM).
3. **Reindex** vào index mới với số shard tuỳ ý: linh hoạt nhất, tốn nhất.

Với dữ liệu theo thời gian, cách tự nhiên nhất là **không đổi** shard của index cũ, mà cho **index mới** (sau rollover) số shard khác.

### 3.4 Replica

- **Sẵn sàng**: mất node giữ primary, replica được nâng lên trong vài giây.
- **Thông lượng đọc**: mỗi bản sao phục vụ truy vấn; thêm replica (kèm thêm node) tăng số truy vấn mỗi giây cluster chịu được.
- **Chi phí**: mỗi replica là thêm đĩa bằng primary, thêm CPU khi ghi (phân tích lại), thêm lưu lượng sao chép.
- Đổi được bất cứ lúc nào (`number_of_replicas`); `auto_expand_replicas` (ví dụ `0-all`) tự đặt theo số node, hữu ích cho index nhỏ cần có ở mọi node.

Một replica tăng thông lượng đọc chỉ khi có node để đặt nó và truy vấn bị giới hạn bởi CPU tìm kiếm; nếu nút thắt là một truy vấn nặng trên shard lớn, thêm replica không làm truy vấn đó nhanh hơn.

### 3.5 Cấp phát shard

Master quyết định shard nằm ở node nào:

1. **Quyết định ràng buộc** (deciders): không đặt hai bản của một shard trên cùng node; tôn trọng awareness (vùng); tôn trọng lọc cấp phát (`index.routing.allocation.require/include/exclude`, data tier); không đặt lên node vượt **disk watermark** (low 85%: không nhận shard mới; high 90%: chuyển shard đi; flood stage 95%: index bị đặt chỉ đọc).
2. **Cân bằng**: trong các vị trí hợp lệ, cân bằng số shard theo index và theo node, cùng với dung lượng đĩa (các bản 8.x cân nhắc cả kích thước shard và tải ghi ước lượng khi cân bằng).
3. **Awareness**: với `node.attr.zone` và `cluster.routing.allocation.awareness.attributes: zone`, bản sao của một shard được rải ra các vùng khác nhau. Forced awareness (`...awareness.force.zone.values`) không dồn mọi bản sao vào vùng còn lại khi một vùng mất, tránh làm quá tải và đầy đĩa vùng đó.

### 3.6 Khi node chết

```flow
title: Node chết: replica được nâng lên primary, cluster vàng, replica mới được cấp phát sau thời gian chờ
actors: Master, Node A (chết), Node B, Node C
Node A (chết) -x Master: mất kết nối (crash, mạng) | Node A giữ primary shard 2 và replica shard 0.
Master -> Node B: nâng replica shard 2 trên B lên primary, tăng primary term | Ghi và đọc shard 2 tiếp tục trong vài giây.
Master -> Master: shard 0 và shard 2 thiếu replica: cluster yellow
Master -> Master: chờ index.unassigned.node_left.delayed_timeout (1 phút) trước khi tạo replica mới | Tránh sao chép hàng chục GB nếu A chỉ khởi động lại.
Node A (chết) -> Master: A quay lại trong 40 giây
Master -> Node A (chết): dùng lại bản sao cũ trên đĩa của A làm replica, chỉ đồng bộ phần thay đổi | Peer recovery dựa trên sequence number: nhanh.
Master -> Master: nếu A không quay lại sau 1 phút: cấp phát replica mới lên C
Node B -> Node C: sao chép toàn bộ shard 2 tới C, giới hạn 40 MB/giây | Shard 50 GB mất khoảng 20 phút; shard 200 GB mất gần 1,5 giờ.
Master -> Master: mọi bản sao đủ: cluster green
```

Hệ quả thực tế: thời gian cluster ở trạng thái vàng (thiếu dự phòng) tỉ lệ với **kích thước shard**; shard lớn kéo dài cửa sổ rủi ro nếu một node thứ hai cũng chết.

### 3.7 Dữ liệu theo thời gian: data stream, rollover, ILM

Log, metric, sự kiện có ba tính chất: chỉ thêm mới, truy vấn chủ yếu dữ liệu gần đây, xoá theo tuổi. Cách quản lý:

1. **Data stream**: một tên ghi (`logs-app-default`) trỏ tới chuỗi **index nền** ẩn (`.ds-logs-app-default-2026.11.14-000042`). Ghi luôn vào index nền mới nhất (chỉ cho phép `create`, phù hợp dữ liệu chỉ thêm); đọc trên mọi index nền. Mọi document phải có `@timestamp`.
2. **Rollover**: khi index nền hiện tại đạt điều kiện (ví dụ primary shard 50 GB hoặc 30 ngày), tạo index nền mới. Chia theo **kích thước** thay vì theo ngày giữ shard đồng đều: service ít log không sinh index tí hon mỗi ngày.
3. **ILM** (index lifecycle management): chính sách các pha, mỗi pha có điều kiện tuổi (tính từ lúc rollover) và hành động:
   - **hot**: nhận ghi; rollover.
   - **warm**: chỉ đọc; `shrink`, `forcemerge`, chuyển sang node `data_warm` (đĩa lớn, rẻ hơn).
   - **cold**: ít truy vấn; giảm replica, hoặc `searchable_snapshot` (dữ liệu nằm ở kho snapshot, node giữ bản cục bộ).
   - **frozen**: searchable snapshot dạng chia sẻ, dữ liệu nằm chủ yếu trên kho object, chỉ cache phần được truy vấn: rất rẻ, truy vấn chậm hơn.
   - **delete**: xoá index.
4. **Data tier**: node khai báo `node.roles: [data_hot]`, `[data_warm]`...; index nền mới tự vào tầng hot, ILM chuyển tầng theo pha.

```flow
title: ILM cho log: rollover khi đủ kích thước, chuyển warm, xoá khi hết hạn
actors: Data stream logs-app, Index nền 000041, Node hot, Node warm
Data stream logs-app -> Index nền 000041: ghi log mới (index nền hiện tại trên node hot)
Index nền 000041 -> Index nền 000041: primary shard đạt 50 GB: ILM rollover
Data stream logs-app -> Data stream logs-app: tạo index nền 000042 trên node hot, chuyển ghi sang đó | 000041 thành chỉ đọc theo nghĩa thực tế.
Node hot -> Node warm: 7 ngày sau rollover: pha warm: chuyển 000041 sang node warm | Đĩa lớn, rẻ; truy vấn log cũ chậm hơn chút.
Node warm -> Node warm: force merge về 1 segment mỗi shard, giảm replica còn 1 | Ít segment: tìm nhanh hơn, ít bộ nhớ hơn.
Node warm -> Node warm: 30 ngày: pha cold: chuyển sang searchable snapshot | Dữ liệu chính nằm ở kho snapshot (S3).
Node warm -> Data stream logs-app: 90 ngày: pha delete: xoá index nền 000041
note Data stream logs-app: truy vấn "1 giờ qua" chỉ chạm index nền mới nhất nhờ can_match theo @timestamp
```

### 3.8 Ước lượng dung lượng

```text
Đĩa = dữ liệu thô mỗi ngày × hệ số chỉ mục × (1 + số replica) × số ngày giữ ở tầng đó × 1,15–1,25 (dư cho merge, watermark)
Số primary shard của một index = kích thước index dự kiến / kích thước shard mục tiêu
Số data node ≥ max( tổng đĩa / đĩa dùng được mỗi node (≤ 75–80%),
                    tổng shard / giới hạn hợp lý mỗi node,
                    nhu cầu CPU cho ghi và tìm ở giờ cao điểm )
```

"Hệ số chỉ mục" (dung lượng trên đĩa so với JSON gốc) đo bằng cách nạp một ngày dữ liệu thật vào index với mapping thật: tuỳ mapping, có thể 0,5 (log nén tốt, ít trường đánh chỉ mục) tới 1,5 (nhiều trường text có positions, multi-field).

## 4. Sử dụng trong thực tế

### 4.1 Số shard cho index sản phẩm

`products`: 6 GB, 2 triệu document, 1.500 truy vấn/giây giờ cao điểm, cluster tìm kiếm 3 node (mỗi node một vùng).

```http
PUT /products-v5
{ "settings": { "number_of_shards": 1, "number_of_replicas": 2 } }
```

Điểm quyết định:

- **1 primary**: 6 GB nằm thoải mái trong một shard; thống kê chấm điểm là toàn cục (bài [BM25](elasticsearch-bm25)), mỗi truy vấn chỉ một tác vụ shard.
- **2 replica**: 3 bản sao trên 3 node ở 3 vùng; mỗi node phục vụ một phần ba truy vấn; mất một vùng vẫn còn hai bản.
- Đo: so sánh p95 với 1 shard và 6 shard trên cùng tải bằng Rally. Ở ShopNow, 1 shard nhanh hơn (ít chi phí phân tán, WAND hiệu quả hơn trên một shard lớn), và chỉ chậm hơn ở vài truy vấn aggregation rất nặng.

Biến thể: index tăng tới 50–100 GB thì chuyển sang 2–4 primary (tạo index mới với `number_of_routing_shards` đủ để split về sau).

### 4.2 Đơn hàng: index theo tháng và routing

`orders` 900 GB một khối được tách:

```http
PUT /_index_template/orders
{
  "index_patterns": ["orders-*"],
  "template": {
    "settings": { "number_of_shards": 3, "number_of_replicas": 1,
                  "index.routing_partition_size": 1 },
    "mappings": { "_routing": { "required": true } } },
  "priority": 100
}
```

- Mỗi tháng một index (`orders-2026.11`), khoảng 40 GB: 3 shard khoảng 13 GB.
- Alias `orders` trỏ mọi tháng (đọc); alias `orders-write` trỏ tháng hiện tại (ghi). Job đầu tháng tạo index mới và chuyển `orders-write`.
- Routing theo `seller_id` (bài [Thực thi truy vấn](elasticsearch-search-execution)): trang người bán hỏi một shard mỗi tháng.
- Truy vấn "đơn 7 ngày qua" chạm 1–2 index tháng nhờ can_match theo `created_at`.

Vì sao không dùng data stream cho đơn hàng: đơn hàng **có cập nhật** (đổi trạng thái), data stream chỉ cho phép thêm mới qua tên stream (cập nhật phải gửi thẳng tới index nền). Đơn hàng dùng index theo tháng với alias.

### 4.3 Log bằng data stream và ILM

```http
PUT /_ilm/policy/logs-app
{
  "policy": { "phases": {
    "hot":    { "actions": { "rollover": { "max_primary_shard_size": "50gb", "max_age": "1d" } } },
    "warm":   { "min_age": "3d",  "actions": {
                  "forcemerge": { "max_num_segments": 1 },
                  "shrink": { "number_of_shards": 1 },
                  "allocate": { "number_of_replicas": 1 } } },
    "cold":   { "min_age": "30d", "actions": {
                  "searchable_snapshot": { "snapshot_repository": "s3-logs" } } },
    "delete": { "min_age": "90d", "actions": { "delete": {} } } } }
}

PUT /_index_template/logs-app
{
  "index_patterns": ["logs-app-*"],
  "data_stream": {},
  "priority": 200,
  "template": { "settings": {
    "index.lifecycle.name": "logs-app",
    "number_of_shards": 2,
    "index.refresh_interval": "30s" } }
}
```

Từng quyết định:

- Rollover khi primary 50 GB **hoặc** 1 ngày: service log nhiều cuộn theo kích thước; service log ít vẫn cuộn hằng ngày, và pha warm `shrink` về 1 shard để không sinh shard tí hon.
- `number_of_shards: 2` ở pha hot: ghi rải trên 2 node hot; với lưu lượng ghi lớn hơn, tăng theo số node hot.
- Warm sau 3 ngày: phần lớn điều tra sự cố nằm trong 3 ngày gần nhất; dữ liệu cũ hơn chuyển sang node đĩa lớn.
- Cold bằng searchable snapshot sau 30 ngày: bản cục bộ chỉ còn một (snapshot là dự phòng), giảm chi phí đĩa khoảng một nửa.
- Xoá sau 90 ngày theo chính sách lưu trữ của công ty.

Kết quả ở ShopNow: từ hơn 60.000 shard xuống khoảng 2.500, master ổn định, khởi động lại cluster dưới 15 phút. Kiểm chứng: `GET /_data_stream/logs-app-default` liệt kê index nền; `GET /.ds-logs-app-*/_ilm/explain` cho biết mỗi index đang ở pha nào và lỗi nếu có.

### 4.4 Rải bản sao theo vùng

```yaml
# elasticsearch.yml trên mỗi node
node.attr.zone: ap-southeast-1a        # đổi theo vùng của node
cluster.routing.allocation.awareness.attributes: zone
cluster.routing.allocation.awareness.force.zone.values: ap-southeast-1a,ap-southeast-1b,ap-southeast-1c
```

Điểm quyết định: với awareness, primary và replica của một shard không nằm cùng vùng (sửa sự cố ở mục 1.1). Forced awareness: khi vùng 1a mất, Elasticsearch **không** cố tạo lại mọi replica thiếu trong 1b và 1c (vốn có thể không đủ đĩa và CPU); cluster ở trạng thái vàng tới khi 1a quay lại, đổi lại không có làn sóng sao chép làm sập phần còn lại. Master node đặt ở 3 vùng để mất một vùng vẫn còn đa số.

### 4.5 Phát hiện và sửa oversharding

Phát hiện:

```http
GET /_cluster/health?filter_path=active_shards,active_primary_shards,number_of_data_nodes
GET /_cat/shards?v&h=index,shard,prirep,store&s=store:asc
GET /_cat/indices?v&h=index,pri,rep,store.size&s=store.size:asc
```

Dấu hiệu: số shard mỗi data node hàng nghìn; phần lớn shard dưới 1 GB; index theo ngày cho service ít dữ liệu.

Sửa theo thứ tự rủi ro tăng dần:

1. Index **mới**: đổi template (rollover theo kích thước, ít shard hơn) ngay.
2. Index **cũ chỉ đọc**: `shrink` về 1 shard; hoặc reindex nhiều index ngày thành một index tháng.
3. Index **không cần nữa**: xoá theo chính sách lưu trữ (nhiều cluster giữ dữ liệu không ai đọc).
4. Giảm replica của dữ liệu cũ trên tầng cold (snapshot là dự phòng).

```http
PUT /logs-checkout-2025.06.14/_settings
{ "index.blocks.write": true,
  "index.routing.allocation.require._name": "es-warm-1" }

POST /logs-checkout-2025.06.14/_shrink/logs-checkout-2025.06.14-shrunk
{ "settings": { "index.number_of_shards": 1, "index.number_of_replicas": 1,
                "index.routing.allocation.require._name": null, "index.blocks.write": null } }
```

Theo dõi tiến độ bằng `_cat/recovery`; xong thì chuyển alias (nếu có) và xoá index nguồn.

### 4.6 Split khi index tìm kiếm lớn lên

`products-v5` tăng từ 6 GB lên 60 GB sau khi mở thêm ngành hàng. Index đã tạo với `number_of_routing_shards: 8`:

```http
PUT /products-v5/_settings
{ "index.blocks.write": true }

POST /products-v5/_split/products-v6
{ "settings": { "index.number_of_shards": 4, "index.blocks.write": null } }
```

Trong lúc split, index chỉ đọc: luồng đồng bộ tạm giữ thay đổi (consumer Kafka dừng, lag tăng) rồi ghi vào v6 sau khi split xong; hoán đổi alias sang v6. Nếu không chấp nhận được thời gian chỉ đọc, dùng quy trình reindex song song có bước bắt kịp (bài [Mô hình hoá dữ liệu](elasticsearch-data-modeling)).

### 4.7 Bảng ước lượng cho cluster log

Số liệu đo: 400 GB log JSON mỗi ngày; nạp thử một ngày cho hệ số chỉ mục 0,6 (đa số trường `keyword`, `message` là `text`).

```text
Hot (3 ngày, 1 replica):   400 × 0,6 × 2 × 3   = 1.440 GB  × 1,2 dư ≈ 1,7 TB
Warm (27 ngày, 1 replica): 400 × 0,6 × 2 × 27  = 12.960 GB × 1,2   ≈ 15,6 TB
Cold (60 ngày, snapshot):  400 × 0,6 × 1 × 60  = 14.400 GB trên S3; cache cục bộ ~10%

Node hot:  SSD 2 TB dùng 75% → 1,5 TB/node → 2 node (thêm 1 cho dư sự cố = 3)
Node warm: HDD/SSD rẻ 8 TB dùng 75% → 6 TB/node → 3 node
Shard hot mỗi ngày: 400 × 0,6 / 50 GB ≈ 5 primary/ngày (rollover theo kích thước tự lo)
```

Điểm quyết định: tính **cả** trường hợp mất một node hot: 2 node còn lại phải chứa đủ dữ liệu 3 ngày và chịu toàn bộ lưu lượng ghi; đó là lý do làm tròn lên 3 node. Kiểm chứng sau một tuần chạy thật bằng `_cat/allocation` (đĩa mỗi node) và so với bảng.

### 4.8 Khởi động lại có kế hoạch mà không sao chép thừa

Nâng cấp từng node: trước khi tắt node, tắt cấp phát replica để master không bắt đầu sao chép:

```http
PUT /_cluster/settings
{ "persistent": { "cluster.routing.allocation.enable": "primaries" } }
POST /_flush
```

Khởi động lại node, chờ nó vào cluster, rồi bật lại:

```http
PUT /_cluster/settings
{ "persistent": { "cluster.routing.allocation.enable": null } }
GET /_cluster/health?wait_for_status=green&timeout=30m
```

`_flush` trước khi tắt giảm translog phải phát lại; replica trên node khởi động lại được dùng lại và chỉ đồng bộ phần chênh lệch. Đây cũng là lý do `delayed_timeout` mặc định 1 phút: khởi động lại ngắn không gây làn sóng sao chép. Với node mất lâu dự kiến (thay phần cứng), tăng tạm `index.unassigned.node_left.delayed_timeout` hoặc chấp nhận sao chép.

### 4.9 Tách tải tìm kiếm của khách khỏi tải phân tích

Cluster của ShopNow vừa phục vụ trang tìm kiếm (p99 cần dưới 150 ms) vừa chạy dashboard và truy vấn phân tích của đội dữ liệu (nặng, không đều). Sizing không chỉ là số shard mà còn là **shard nào nằm ở node nào**:

```yaml
# Node phục vụ tìm kiếm khách hàng
node.roles: [data_hot, data_content]
node.attr.workload: search
```

```yaml
# Node cho dữ liệu đơn hàng, log và phân tích
node.roles: [data_hot, data_warm]
node.attr.workload: analytics
```

```http
PUT /products-v5/_settings
{ "index.routing.allocation.require.workload": "search",
  "index.auto_expand_replicas": "0-all" }

PUT /_index_template/orders
{ "index_patterns": ["orders-*"], "priority": 100,
  "template": { "settings": { "index.routing.allocation.require.workload": "analytics" } } }
```

Điểm quyết định:

- `products` chỉ nằm trên node `search`; `orders` và log chỉ nằm trên node `analytics`. Một aggregation 12 tháng trên đơn hàng không thể chiếm CPU hay page cache của node phục vụ khách.
- `auto_expand_replicas: 0-all` cho `products`: mỗi node `search` có một bản sao; thêm node `search` là tự có thêm replica, tăng thông lượng đọc mà không cần đổi cấu hình. Chỉ hợp với index nhỏ (6 GB); với index lớn, mỗi node thêm vào phải sao chép toàn bộ index.
- Coordinating-only node riêng cho dashboard: việc gộp aggregation lớn cũng không chạm node `search`.
- Đổi lại: hai nhóm node phải được định cỡ riêng, và mất một node `search` làm giảm năng lực tìm kiếm theo tỉ lệ (3 node mất 1 là mất một phần ba), nên nhóm này cần dư địa CPU khoảng 40%.

Kiểm chứng: `GET /_cat/shards/products-v5?v&h=index,shard,prirep,node` chỉ thấy node `search`; trong giờ đội dữ liệu chạy báo cáo, p99 tìm kiếm của khách không đổi (so sánh biểu đồ trước và sau khi tách). Cách tách mạnh hơn là hai cluster riêng với cross-cluster search cho nhu cầu truy vấn chung; ShopNow chưa cần tới mức đó.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hàng chục nghìn shard nhỏ

- **Triệu chứng:** tạo index mới, cập nhật mapping mất nhiều giây; khởi động lại cluster hơn một giờ; heap master cao.
- **Nguyên nhân gốc:** index theo ngày theo service với nhiều shard, giữ lâu; đa số shard vài chục MB.
- **Khắc phục ngay:** xoá dữ liệu quá hạn, shrink index cũ.
- **Phòng ngừa:** data stream rollover theo kích thước, ILM; cảnh báo số shard mỗi node.

### 5.2 Shard quá lớn làm khôi phục chậm

- **Triệu chứng:** một node chết, cluster vàng 3 giờ; trong thời gian đó node thứ hai gặp sự cố làm một shard đỏ.
- **Nguyên nhân gốc:** shard 180 GB; sao chép bị giới hạn tốc độ khôi phục.
- **Khắc phục ngay:** tạm nâng `indices.recovery.max_bytes_per_sec` nếu mạng và đĩa cho phép.
- **Phòng ngừa:** shard 10–50 GB; chia index theo thời gian.

### 5.3 Bản sao cùng một vùng

- **Triệu chứng:** một vùng mất mạng, một số index đỏ dù có replica.
- **Nguyên nhân gốc:** không cấu hình awareness; primary và replica cùng vùng.
- **Khắc phục ngay:** chờ vùng phục hồi.
- **Phòng ngừa:** `node.attr.zone` và awareness; kiểm tra vị trí bản sao định kỳ.

### 5.4 Nhiều primary cho index nhỏ

- **Triệu chứng:** index sản phẩm 6 GB với 12 shard: tìm kiếm chậm hơn và thứ hạng dao động.
- **Nguyên nhân gốc:** chọn số shard "cho tương lai"; mỗi shard 500 MB, thống kê chấm điểm cục bộ lệch.
- **Khắc phục ngay:** shrink về 1 shard hoặc reindex.
- **Phòng ngừa:** chọn theo kích thước hiện tại và tăng trưởng 1–2 năm; dùng split khi cần.

### 5.5 ILM kẹt mà không ai biết

- **Triệu chứng:** đĩa node hot đầy dần; index cũ vẫn ở pha hot.
- **Nguyên nhân gốc:** bước `shrink` lỗi vì không node warm nào đủ chỗ; ILM dừng ở bước lỗi và chờ.
- **Khắc phục ngay:** `GET <index>/_ilm/explain` để xem lỗi, xử lý nguyên nhân, `POST <index>/_ilm/retry`.
- **Phòng ngừa:** cảnh báo khi có index ở trạng thái lỗi ILM; dư địa đĩa tầng warm.

:::pitfall Thêm replica để làm một truy vấn chậm nhanh hơn
Replica tăng **số** truy vấn cluster phục vụ được cùng lúc, không làm **một** truy vấn nhanh hơn: truy vấn đó vẫn chạy trên một bản của mỗi shard. Truy vấn chậm vì shard quá lớn, vì truy vấn nặng hay vì thiếu page cache cần sửa ở đúng chỗ đó; replica còn làm ghi tốn thêm.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu điểm | Nhược điểm |
|---|---|---|
| Ít shard lớn | Ít chi phí cố định, thống kê toàn cục | Khôi phục chậm, ít song song ghi |
| Nhiều shard nhỏ | Song song, di chuyển nhanh | Chi phí cố định, truy vấn chạm nhiều shard |
| Index theo ngày | Đơn giản | Shard tí hon với dữ liệu ít |
| Rollover theo kích thước | Shard đồng đều | Cần ILM, data stream |
| Nhiều replica | Sẵn sàng, thông lượng đọc | Đĩa và chi phí ghi |
| Searchable snapshot (cold, frozen) | Rẻ | Truy vấn chậm hơn, cần kho snapshot |

| Loại dữ liệu | Cách tổ chức | Shard gợi ý |
|---|---|---|
| Sản phẩm, nội dung tìm kiếm (< 50 GB) | Một index, alias, reindex khi đổi | 1 primary, replica theo tải đọc |
| Đơn hàng (cập nhật) | Index theo tháng, alias đọc và ghi, routing | Shard 10–50 GB |
| Log, metric (chỉ thêm) | Data stream, rollover, ILM | 50 GB mỗi primary, shrink ở warm |

## 7. Vận hành production

- **Chỉ số theo dõi**: số shard mỗi node, phân bố kích thước shard (nhỏ nhất, lớn nhất), đĩa mỗi node so với watermark, số index lỗi ILM, thời gian cluster không green.
- **Template trong repo**: số shard, replica, ILM của mọi loại index được review; không tạo index thủ công ở production.
- **Awareness và master đa vùng**: 3 master ở 3 vùng; data node rải đều; forced awareness.
- **Dư địa**: đĩa dưới 75% ở trạng thái bình thường để chịu được mất một node mà không chạm watermark high.
- **Khởi động lại có kế hoạch**: tắt cấp phát replica, flush, khởi động lại, bật lại, chờ green; tự động hoá qua operator (ECK) hoặc script theo điều kiện.
- **Xem lại hằng quý**: tăng trưởng dữ liệu, shard nào sắp vượt 50 GB, index nào không còn ai truy vấn (theo `X-Opaque-Id` và thống kê search của index).

## 8. Góc phỏng vấn

:::interview "Chọn số shard và replica cho một index thế nào? Oversharding là gì?"
Số primary = kích thước dữ liệu dự kiến (gồm tăng trưởng 1–2 năm) chia cho kích thước shard mục tiêu khoảng 10–50 GB (dưới khoảng 200 triệu document); index tìm kiếm nhỏ dùng 1 primary để thống kê chấm điểm toàn cục và ít chi phí phân tán. Số primary không đổi tại chỗ (routing theo `hash % số primary`): dùng split theo bội số, shrink theo ước số, hoặc reindex. Replica cho sẵn sàng và thông lượng đọc, đổi được bất cứ lúc nào, tốn đĩa và CPU ghi, rải theo vùng bằng awareness. Oversharding là quá nhiều shard nhỏ: mỗi shard có chi phí cố định (cluster state, file, luồng khi truy vấn), nên hàng chục nghìn shard làm master chậm, truy vấn chạm quá nhiều shard, khởi động lại lâu; sửa bằng rollover theo kích thước, shrink, gộp index, xoá dữ liệu quá hạn.
:::

:::interview "Lưu log theo thời gian: data stream, rollover, ILM, hot-warm-cold."
Data stream là một tên ghi trỏ tới chuỗi index nền theo thời gian, chỉ cho thêm mới, mỗi document có `@timestamp`. Rollover tạo index nền mới khi index hiện tại đạt điều kiện (ví dụ primary 50 GB hoặc 1 ngày), giữ shard đồng đều thay vì index theo ngày. ILM áp chính sách theo pha: hot nhận ghi và rollover; warm chỉ đọc, shrink, force merge, chuyển sang node `data_warm` rẻ hơn; cold và frozen dùng searchable snapshot trên kho object; delete theo tuổi. Truy vấn gần đây chỉ chạm index mới nhờ can_match theo thời gian. Cần theo dõi index kẹt ở bước ILM lỗi và dư địa đĩa của từng tầng.
:::

## Key takeaways

- Mỗi shard có chi phí cố định; giữ shard 10–50 GB, index tìm kiếm nhỏ dùng 1 primary.
- Số primary cố định; tăng bằng split, giảm bằng shrink, hoặc reindex; dữ liệu thời gian đổi shard ở index mới sau rollover.
- Replica cho sẵn sàng và thông lượng đọc, không làm một truy vấn nhanh hơn; rải theo vùng bằng awareness.
- Thời gian thiếu dự phòng sau khi node chết tỉ lệ với kích thước shard; delayed allocation tránh sao chép thừa khi khởi động lại.
- Log và sự kiện: data stream, rollover theo kích thước, ILM hot-warm-cold-delete, searchable snapshot cho dữ liệu cũ.
