---
id: art-elasticsearch-write-path-nrt
slug: elasticsearch-write-path-nrt
title: "Đường ghi của Elasticsearch: refresh, translog, flush, merge và near real-time"
summary: "Một lượt ghi đi qua primary và replica thế nào; bộ đệm, refresh tạo segment, translog và độ bền, flush, merge; vì sao gần thời gian thực, vì sao update và delete tốn kém; tuning bulk và refresh_interval."
topic: elasticsearch
subtopic: "Core"
level: intermediate
readTimeMin: 26
tags: [elasticsearch, write-path, refresh, translog, flush, merge, segments]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-21, q-elasticsearch-22, q-elasticsearch-23]
relatedArticles: [elasticsearch-crud-search-basics, elasticsearch-inverted-index-mapping, elasticsearch-why-fast, elasticsearch-shards-sizing, elasticsearch-operations, elasticsearch-sync-database]
---

Lucene, thư viện bên dưới Elasticsearch, có một quy tắc nền tảng: **segment đã ghi thì không bao giờ sửa**. Mọi tính chất của đường ghi trong Elasticsearch đều suy ra từ quy tắc đó: document mới phải chờ một segment mới được mở mới tìm thấy (near real-time); cập nhật một trường là ghi lại cả document và đánh dấu bản cũ là xoá; dung lượng của document đã xoá chỉ được lấy lại khi các segment được trộn (merge); và để không mất dữ liệu nằm trong bộ nhớ chưa thành segment trên đĩa, Elasticsearch giữ thêm một nhật ký (translog). Bài này đi theo một lượt ghi từ request tới đĩa, giải thích từng thành phần và các nút điều chỉnh của chúng.

## 1. Tổng quan: đường ghi là gì và tại sao cần hiểu

Mục này trả lời: dữ liệu đi qua những chặng nào trước khi tìm thấy được và trước khi an toàn trên đĩa, và vì sao hai mốc đó khác nhau.

### 1.1 Vấn đề cần giải quyết

Câu hỏi đội **ShopNow** gặp khi vận hành index sản phẩm và log:

- Nạp lần đầu 2 triệu sản phẩm mất 3 giờ; đội dữ liệu cần dựng lại index trong dưới 30 phút.
- Cập nhật tồn kho liên tục (vài nghìn lượt/giây lúc flash sale) làm CPU tăng và index phình, dù số sản phẩm không đổi.
- Một node mất điện: dữ liệu ghi trong giây cuối có mất không?
- Cluster log trả về 429 "rejected execution" vào giờ cao điểm.
- Index log cũ có hàng nghìn segment nhỏ, tìm kiếm chậm.

### 1.2 Đường ghi là gì

Một lượt ghi đi qua các chặng:

1. **Định tuyến**: coordinating node tìm primary shard của document.
2. **Primary**: kiểm tra, phân tích document, ghi vào **bộ đệm chỉ mục** (indexing buffer trong bộ nhớ) và **translog** (nhật ký trên đĩa).
3. **Replica**: primary chuyển cùng thao tác sang các replica đang đồng bộ, chúng làm tương tự.
4. **Xác nhận**: khi mọi bản sao đang đồng bộ đã ghi, trả về cho client. Tới đây dữ liệu **bền** (nhờ translog) nhưng **chưa tìm thấy**.
5. **Refresh** (mặc định mỗi 1 giây): bộ đệm được viết thành một **segment** mới và mở cho tìm kiếm. Giờ mới **tìm thấy**.
6. **Flush** (theo kích thước translog hoặc định kỳ): Lucene commit, đồng bộ các segment xuống đĩa, translog cũ được dọn.
7. **Merge** (nền, liên tục): trộn segment nhỏ thành segment lớn, bỏ hẳn document đã xoá.

Hình dung một quán cà phê đông khách. Thu ngân ghi từng order vào sổ tay (translog) và đọc cho pha chế (bộ đệm). Mỗi phút, pha chế ra một khay đồ uống (refresh tạo segment) đặt lên quầy, khách mới lấy được (tìm thấy). Cuối ca, quản lý kiểm đếm và chốt sổ (flush), sổ tay cũ được bỏ. Thỉnh thoảng nhân viên gom các khay lẻ thành khay lớn và bỏ đồ uống bị huỷ (merge). Nếu mất điện giữa chừng, đọc lại sổ tay để làm lại các order chưa ra khay.

### 1.3 Dùng để làm gì

Hiểu đường ghi để:

- Chọn `refresh_interval` theo nhu cầu: sản phẩm (vài giây), log (30 giây), nạp lần đầu (tắt).
- Chọn độ bền translog: mỗi request hay định kỳ.
- Tuning thông lượng ghi: bulk, số replica lúc nạp, số shard.
- Hiểu chi phí update, delete và theo dõi merge.
- Giải thích near real-time và đọc ngay sau ghi.

### 1.4 Khi nào cần chỉnh

Mặc định (refresh 1 giây, translog fsync mỗi request, merge tự động) hợp với phần lớn index cập nhật vừa phải. Cần chỉnh khi: nạp số lượng lớn, index log ghi liên tục với thông lượng cao, cập nhật cùng document dày đặc, hoặc khi cluster báo 429.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [CRUD và tìm kiếm cơ bản](elasticsearch-crud-search-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: mô hình sao chép primary và replica; bộ đệm chỉ mục; refresh; translog; flush; merge; update và delete; áp lực ghi và 429.
- **Mục 4**: xem segment, nạp lần đầu nhanh, đọc ngay sau ghi, translog bất đồng bộ cho log, theo dõi merge và document đã xoá, bulk có lùi khi 429, đo thông lượng ghi.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Segment** | Một index Lucene con, bất biến | — |
| **Indexing buffer** | Bộ nhớ giữ document chưa thành segment | 10% heap, chia cho các shard đang ghi |
| **Refresh** | Viết bộ đệm thành segment mới, mở cho tìm kiếm | `refresh_interval: 1s` |
| **Search idle** | Shard không có truy vấn thì bỏ refresh định kỳ | Sau 30 giây |
| **Translog** | Nhật ký thao tác để khôi phục | fsync mỗi request |
| **Flush** | Lucene commit + dọn translog | Theo kích thước translog, định kỳ |
| **Merge** | Trộn segment, loại document đã xoá | `TieredMergePolicy` |
| **In-sync copies** | Các bản sao được coi là đồng bộ | Primary giữ danh sách |
| **`wait_for_active_shards`** | Số bản sao phải hoạt động trước khi ghi | 1 (chỉ primary) |
| **Indexing pressure** | Giới hạn bộ nhớ cho thao tác ghi đang xử lý | 10% heap |

**Mô hình tư duy:** đường ghi tách **hai mốc** mà database thường gộp làm một: **bền** (dữ liệu sống sót qua sự cố: nhờ translog, lúc xác nhận) và **thấy được** (tìm kiếm trả về: nhờ refresh, khoảng một giây sau). Thêm mốc thứ ba ít ai để ý: **gọn** (document đã xoá thật sự biến mất: nhờ merge, có thể nhiều giờ sau).

## 3. Cơ chế hoạt động

Mục này đi theo một thao tác ghi qua từng thành phần, rồi xem điều gì xảy ra với update, delete và khi node quá tải.

### 3.1 Mô hình sao chép primary và replica

Elasticsearch dùng mô hình **primary-backup**:

1. Coordinating node tính shard (`hash(_routing) % số primary`), chuyển request tới node giữ primary.
2. Primary **kiểm tra** (mapping, kích thước), **thực thi cục bộ**: phân tích, gán `_seq_no`, ghi vào Lucene (bộ đệm) và translog.
3. Primary **chuyển song song** thao tác (kèm `_seq_no` đã gán) tới mọi replica trong danh sách **in-sync**.
4. Replica áp dụng thao tác (phân tích lại, ghi bộ đệm, translog) rồi trả lời.
5. Khi mọi bản sao in-sync đã trả lời, primary xác nhận với coordinating node.
6. Nếu một replica lỗi hoặc không trả lời, primary yêu cầu master **loại** replica đó khỏi danh sách in-sync (nó sẽ được khôi phục và đồng bộ lại sau), rồi mới xác nhận. Lượt ghi không bị kẹt vì một replica hỏng.

`wait_for_active_shards` (mặc định 1) chỉ kiểm tra **trước khi bắt đầu** ghi có đủ bản sao hoạt động hay không; nó không thay đổi việc chờ mọi bản sao in-sync ở bước 5.

Hệ quả thực tế: thông lượng ghi bị chia cho **mọi bản sao**: mỗi replica phân tích lại document. Một index 1 replica tốn gấp đôi CPU ghi so với 0 replica. Đó là lý do nạp lần đầu thường tắt replica (mục 4.2).

### 3.2 Bộ đệm chỉ mục

Document sau khi phân tích nằm trong bộ đệm của `IndexWriter` (Lucene), chưa phải segment, chưa tìm được. `indices.memory.index_buffer_size` (mặc định 10% heap) là tổng bộ đệm cho các shard **đang ghi** trên node, chia đều; shard lâu không ghi trả lại phần của mình. Khi bộ đệm của shard đầy, Lucene viết nó thành segment (kể cả chưa tới lịch refresh), nhưng segment đó chưa được mở cho tìm kiếm tới lần refresh.

### 3.3 Refresh

Mỗi `refresh_interval` (1 giây):

1. Viết bộ đệm thành một segment mới (vào **page cache** của hệ điều hành, chưa fsync).
2. Mở một **searcher** mới bao gồm segment này; truy vấn sau đó thấy document mới.
3. Chạy các việc gắn với refresh: dựng global ordinals nếu `eager_global_ordinals`, cảnh báo cache trên segment mới.

Đặc điểm:

- Chỉ shard **có thay đổi** mới tạo segment mới.
- **Search idle**: nếu không đặt `refresh_interval` tường minh, shard không có truy vấn trong 30 giây sẽ ngừng refresh định kỳ; truy vấn tiếp theo kích hoạt một lần refresh và chờ nó. Index chỉ ghi (log ban đêm) vì thế tiết kiệm được nhiều.
- Mỗi refresh tạo segment nhỏ; nhiều segment nhỏ làm tìm kiếm chậm (mỗi truy vấn duyệt từng segment) và tạo việc cho merge.

```flow
title: Một lệnh index: ghi bộ đệm và translog, sao chép replica, trả về; refresh sau đó làm document tìm thấy được
actors: Coordinating node, Primary shard, Replica shard, Searcher
Coordinating node -> Primary shard: index SKU-1001 (đã định tuyến tới shard 1)
Primary shard -> Primary shard: phân tích, gán _seq_no 813, ghi vào bộ đệm IndexWriter | Chưa phải segment, chưa tìm được.
Primary shard -> Primary shard: ghi thao tác vào translog, fsync | Độ bền mặc định: fsync trước khi xác nhận.
Primary shard -> Replica shard: chuyển thao tác kèm _seq_no 813
Replica shard -> Replica shard: phân tích lại, ghi bộ đệm và translog, fsync
Replica shard --> Primary shard: xong
Primary shard --> Coordinating node: thành công | Bền: sống sót nếu node chết ngay sau đây.
Primary shard -> Searcher: refresh (khoảng 1 giây sau): bộ đệm thành segment mới, mở searcher mới
Searcher --> Coordinating node: truy vấn từ đây thấy SKU-1001 | Replica refresh độc lập: có thể thấy sớm hoặc muộn hơn một chút.
```

### 3.4 Translog và độ bền

Segment sau refresh chỉ nằm trong page cache, chưa fsync; bộ đệm còn hoàn toàn trong RAM. Nếu node mất điện, chúng mất. **Translog** đảm bảo không mất:

1. Mỗi thao tác được ghi nối vào translog của shard.
2. `index.translog.durability: request` (mặc định): fsync translog **trước khi** xác nhận request, trên primary và mọi replica. Lượt ghi đã xác nhận không mất kể cả khi mọi node mất điện cùng lúc.
3. `async`: fsync mỗi `index.translog.sync_interval` (mặc định 5 giây). Ghi nhanh hơn với nhiều request nhỏ, nhưng có thể mất tới 5 giây dữ liệu đã xác nhận nếu node chết.
4. Khi shard khởi động lại sau sự cố, Lucene mở lại từ commit gần nhất, rồi **phát lại translog** từ sau commit đó để khôi phục mọi thao tác.

Replica tụt hậu cũng dùng translog (và lịch sử thao tác giữ lại theo `_seq_no`) để bắt kịp từ primary mà không phải sao chép lại toàn bộ segment (peer recovery dựa trên sequence number).

```flow
title: Node chết trước flush: khôi phục từ translog và từ primary
actors: Node 2 (giữ primary), Master, Node 3 (giữ replica), Node 2 khởi động lại
Node 2 (giữ primary) -> Node 2 (giữ primary): 50.000 thao tác từ lần flush gần nhất: segment trong page cache, translog đã fsync
Node 2 (giữ primary) -x Master: mất điện
Master -> Node 3 (giữ replica): nâng replica shard 1 lên primary, tăng primary term | Replica có đủ thao tác đã xác nhận vì đã nhận và fsync translog.
Node 3 (giữ replica) -> Node 3 (giữ replica): tiếp tục nhận ghi, cluster yellow
Node 2 khởi động lại -> Node 2 khởi động lại: mở commit Lucene gần nhất, phát lại translog: khôi phục thao tác sau commit
Node 2 khởi động lại -> Node 3 (giữ replica): peer recovery: xin các thao tác có _seq_no lớn hơn mốc đã có
Node 3 (giữ replica) --> Node 2 khởi động lại: thao tác còn thiếu (chỉ phần chênh lệch)
Node 2 khởi động lại -> Master: bản sao đã bắt kịp, vào lại danh sách in-sync | Cluster trở lại green.
note Node 2 (giữ primary): với translog async, tới 5 giây thao tác cuối có thể chỉ nằm trong RAM và mất nếu cả hai bản sao cùng chết
```

### 3.5 Flush

Translog lớn dần; phát lại translog dài làm khởi động lại chậm. **Flush**:

1. Thực hiện **Lucene commit**: fsync mọi segment xuống đĩa, ghi điểm commit.
2. Bắt đầu thế hệ translog mới; phần translog cũ trước commit không còn cần cho khôi phục và được dọn (có thể giữ một phần để phục vụ peer recovery).

Elasticsearch tự flush khi translog vượt `index.translog.flush_threshold_size` hoặc theo thời gian, và khi shard không hoạt động. Người dùng hầu như không cần gọi flush thủ công, trừ trước khi tắt node có kế hoạch (giảm thời gian khôi phục).

Lưu ý tên gọi: "refresh" làm dữ liệu **thấy được**; "flush" làm dữ liệu **an toàn trong segment** và dọn translog. Hai việc độc lập.

### 3.6 Merge

Mỗi refresh thêm segment; số segment tăng nhanh. **Merge** chạy nền:

1. `TieredMergePolicy` chọn các segment có kích thước tương đương để trộn thành một segment lớn hơn (theo từng "tầng" kích thước), tới giới hạn khoảng 5 GB mỗi segment.
2. Khi trộn, document đã đánh dấu xoá **không được chép sang**: đây là lúc dung lượng thật sự được lấy lại.
3. Merge tốn I/O và CPU; Elasticsearch tự giới hạn tốc độ merge để không chiếm hết tài nguyên của tìm kiếm và ghi, và tăng tốc khi merge tụt hậu.
4. Segment cũ chỉ bị xoá khi không còn searcher nào dùng chúng.

**Force merge** (`_forcemerge?max_num_segments=1`) trộn mọi thứ về ít segment: tìm kiếm nhanh hơn, ít bộ nhớ hơn, **nhưng chỉ dành cho index không còn ghi** (index log của ngày hôm qua). Force merge index đang ghi tạo ra segment khổng lồ mà merge tự động sẽ không đụng tới nữa, document xoá trong đó tích tụ mãi.

### 3.7 Update và delete

Vì segment bất biến:

- **Delete**: không xoá được dữ liệu khỏi segment; Lucene đánh dấu document trong một bitset "còn sống" (file `.liv`) của segment. Document đã xoá vẫn chiếm chỗ, vẫn được tính vào thống kê chấm điểm, cho tới khi segment được merge.
- **Update**: đọc `_source` hiện tại (nếu document chưa refresh, đọc từ thao tác mới nhất), gộp thay đổi, **đánh dấu bản cũ là xoá** và **ghi bản mới** như document mới (phân tích lại toàn bộ). Chi phí của update gần bằng một lượt ghi mới cộng một lượt đọc.
- **Version map**: Elasticsearch giữ trong bộ nhớ ánh xạ `_id` → phiên bản mới nhất của các document vừa thay đổi chưa refresh, để kiểm tra version, phát hiện trùng `_id`, và phục vụ realtime GET.

Hệ quả thực tế: index có tỉ lệ cập nhật cao (tồn kho, giá) có nhiều document đã xoá (`docs.deleted`), merge chạy nhiều, CPU cao hơn index chỉ thêm mới. Gộp cập nhật (mỗi sản phẩm tối đa một lần mỗi vài giây) và bỏ ghi khi không đổi (`detect_noop`) giảm đáng kể việc này.

### 3.8 Áp lực ghi và 429

Elasticsearch bảo vệ node khỏi bị ghi quá tải bằng hai cơ chế:

1. **Thread pool `write`**: số thread bằng số nhân CPU, hàng đợi có giới hạn; đầy thì từ chối với `es_rejected_execution_exception` (HTTP 429).
2. **Indexing pressure**: tổng kích thước byte của các thao tác ghi đang xử lý (ở coordinating, primary, replica) không được vượt `indexing_pressure.memory.limit` (mặc định 10% heap); vượt thì từ chối bằng 429.

429 là tín hiệu **lùi lại**: client nên chờ (có tăng dần) rồi gửi lại phần bị từ chối, không phải gửi lại ngay với nhiều luồng hơn.

## 4. Sử dụng trong thực tế

### 4.1 Xem segment và trạng thái ghi

```http
GET /_cat/segments/products?v&h=index,shard,prirep,segment,docs.count,docs.deleted,size,committed,searchable
GET /products/_stats/indexing,refresh,flush,merge,translog
```

```text
index    shard prirep segment docs.count docs.deleted size   committed searchable
products 0     p      _1a     1820044    96011        1.9gb  true      true
products 0     p      _2f       41023      2210       44mb   true      true
products 0     p      _2g         812         0       1.1mb  false     true
```

Đọc: `_2g` là segment mới (chưa commit, đã tìm được: tạo bởi refresh, chưa flush); `_1a` lớn có 96.011 document đã xoá (5%), sẽ được dọn khi nó tham gia merge. `_stats` cho biết số lần refresh, thời gian refresh trung bình, kích thước translog, số merge đang chạy và tổng thời gian merge.

### 4.2 Nạp lần đầu nhanh

Dựng lại `products-v3` từ database, 2 triệu sản phẩm:

```http
PUT /products-v3/_settings
{ "index": { "refresh_interval": "-1", "number_of_replicas": 0,
             "translog.durability": "async" } }
```

Rồi nạp bằng `_bulk` từ nhiều luồng song song (ShopNow dùng 4 luồng, lô 1.000 document ~5 MB). Xong thì:

```http
PUT /products-v3/_settings
{ "index": { "refresh_interval": "1s", "number_of_replicas": 1,
             "translog.durability": "request" } }
POST /products-v3/_refresh
```

Từng quyết định:

- `refresh_interval: -1`: không tạo segment nhỏ mỗi giây; Lucene chỉ viết segment khi bộ đệm đầy, segment to hơn, merge ít hơn.
- `number_of_replicas: 0`: mỗi document chỉ phân tích một lần. Bật lại replica sau đó: replica được dựng bằng **sao chép file segment** từ primary (rẻ hơn nhiều so với phân tích lại).
- `translog.durability: async`: nạp lại được từ database nếu có sự cố, nên chấp nhận rủi ro mất vài giây.
- Index mới chưa phục vụ người dùng (alias vẫn trỏ v2) nên trạng thái "không tìm được, không có replica" vô hại.

Kết quả ở ShopNow: từ 3 giờ xuống 22 phút. Kiểm chứng: `_cat/indices/products-v3` có `docs.count` bằng số sản phẩm trong database trước khi hoán đổi alias.

### 4.3 Đọc ngay sau khi ghi ở trang quản trị

Người bán sửa giá rồi quay về danh sách sản phẩm (danh sách lấy từ Elasticsearch). Chỉ thao tác này cần thấy ngay:

```java
import co.elastic.clients.elasticsearch._types.Refresh;

void updatePriceFromAdmin(String sku, long newPrice) throws IOException {
    es.update(u -> u.index("products").id(sku)
            .doc(Map.of("price", newPrice))
            .refresh(Refresh.WaitFor),                // chờ lần refresh kế tiếp, không ép refresh
        ProductDoc.class);
}
```

Điểm quyết định: `WaitFor` làm request chậm thêm tối đa khoảng `refresh_interval` nhưng không tạo segment thêm; `Refresh.True` sẽ ép refresh ngay, mỗi thao tác thêm một segment. Luồng đồng bộ hàng loạt từ database **không** dùng `wait_for` (giữ request lâu, hàng đợi ghi đầy). Nếu `refresh_interval` là `-1`, `wait_for` chờ mãi tới khi có refresh: không dùng chung hai thứ.

### 4.4 Index log: refresh thưa, translog bất đồng bộ

Log ứng dụng ShopNow ghi 30.000 dòng/giây vào data stream `logs-app-default`:

```http
PUT /_index_template/logs-app
{
  "index_patterns": ["logs-app-*"],
  "data_stream": {},
  "template": { "settings": {
    "index.refresh_interval": "30s",
    "index.translog.durability": "async",
    "index.translog.sync_interval": "5s",
    "index.number_of_replicas": 1 } }
}
```

Điểm quyết định:

- `refresh_interval: 30s`: log thấy được sau tối đa 30 giây, đủ cho điều tra; số segment giảm 30 lần so với mặc định, CPU ghi giảm rõ.
- `async` 5 giây: mất tối đa 5 giây log nếu một node chết **và** replica cũng chết; chấp nhận được với log, không chấp nhận với đơn hàng.
- Giữ 1 replica: log vẫn tìm được khi một node chết.

Kiểm chứng: `_stats/indexing` cho `index_total` mỗi giây và `index_time_in_millis`; so trước và sau, cùng CPU của data node.

### 4.5 Theo dõi document đã xoá và merge

Index `products` cập nhật tồn kho liên tục. Kiểm tra tỉ lệ đã xoá:

```http
GET /_cat/indices/products?v&h=index,docs.count,docs.deleted,store.size
```

Tỉ lệ `docs.deleted / (docs.count + docs.deleted)` khoảng 10–30% là bình thường với index cập nhật nhiều; merge sẽ giữ nó ở mức ổn định. Đáng lo khi tỉ lệ tăng mãi (merge không theo kịp: xem `_stats/merge` có `current` cao liên tục và `total_throttled_time` lớn).

Giảm áp lực từ phía ứng dụng: `inventory-sync` gom cập nhật tồn kho theo SKU trong cửa sổ 2 giây (chỉ ghi giá trị cuối), và chỉ ghi khi trạng thái `in_stock` thay đổi (số lượng chính xác lấy từ dịch vụ tồn kho khi người dùng mở trang sản phẩm). Lượt ghi giảm từ 3.000 xuống khoảng 200 mỗi giây trong flash sale.

### 4.6 Bulk có lùi khi 429

```java
import co.elastic.clients.elasticsearch._helpers.bulk.BulkIngester;
import co.elastic.clients.elasticsearch._helpers.bulk.BulkListener;
import java.util.concurrent.TimeUnit;

BulkIngester<String> ingester = BulkIngester.of(b -> b
    .client(es)
    .maxOperations(1000)                       // tối đa 1.000 thao tác mỗi lô
    .maxSize(5 * 1024 * 1024)                  // hoặc 5 MB
    .maxConcurrentRequests(2)                  // tối đa 2 lô đang gửi
    .flushInterval(1, TimeUnit.SECONDS)        // gửi lô dở sau 1 giây
    .listener(new BulkListener<String>() {
        @Override public void beforeBulk(long id, BulkRequest req, List<String> ctx) {}
        @Override public void afterBulk(long id, BulkRequest req, List<String> ctx, BulkResponse resp) {
            resp.items().stream().filter(i -> i.error() != null).forEach(i -> {
                if (i.status() == 429) retryQueue.add(i.id());            // lùi và gửi lại sau
                else deadLetters.record(i.id(), i.error().reason());
            });
        }
        @Override public void afterBulk(long id, BulkRequest req, List<String> ctx, Throwable failure) {
            retryQueue.addAll(ctx);                                        // lỗi cả lô: thử lại cả lô
        }
    }));
```

Điểm quyết định: `maxConcurrentRequests(2)` giới hạn áp lực lên cluster thay vì mở thêm luồng khi chậm; `retryQueue` gửi lại với độ trễ tăng dần (ví dụ 1, 2, 4, 8 giây). Khi 429 xuất hiện thường xuyên, nút thắt là cluster (CPU data node, số shard nhận ghi), không phải client: thêm luồng chỉ làm tệ hơn.

### 4.7 Đo và so sánh thông lượng ghi

```http
GET /_nodes/stats/indices/indexing,thread_pool?filter_path=nodes.*.indices.indexing,nodes.*.thread_pool.write
```

Các số cần nhìn:

| Chỉ số | Ý nghĩa |
|---|---|
| `indexing.index_total` (đạo hàm theo thời gian) | Thao tác ghi mỗi giây |
| `indexing.index_time_in_millis / index_total` | Thời gian trung bình mỗi document (phân tích, ghi) |
| `thread_pool.write.queue`, `rejected` | Hàng đợi và số lần từ chối |
| `indexing_pressure` (`_nodes/stats/indexing_pressure`) | Bộ nhớ ghi đang dùng, số lần từ chối do áp lực |
| `refresh.total_time_in_millis` | Thời gian dành cho refresh |
| `merges.total_throttled_time_in_millis` | Merge bị hãm: merge tụt hậu |

Thử nghiệm từng thay đổi (kích thước lô, `refresh_interval`, số replica) với cùng tập dữ liệu và ghi lại bảng kết quả; công cụ đo chính thức của Elastic là **Rally** với các bộ dữ liệu mẫu.

### 4.8 Sắp xếp segment ngay lúc ghi: index sorting

Trang "đơn hàng gần đây" của người quản trị luôn hỏi cùng một kiểu: lọc theo trạng thái, sắp theo `created_at` giảm dần, lấy 50 đơn đầu, trên index `orders` 60 triệu document. Mặc định, Lucene lưu document trong segment theo thứ tự được ghi, nên để lấy top 50 mới nhất, mỗi segment phải duyệt mọi document khớp bộ lọc rồi giữ 50 cái lớn nhất.

**Index sorting** yêu cầu Lucene sắp document trong mỗi segment theo một hoặc vài trường **ngay khi viết segment** (lúc refresh và lúc merge):

```http
PUT /orders-v2
{
  "settings": {
    "index": { "sort.field": ["created_at"], "sort.order": ["desc"] }
  },
  "mappings": { "properties": {
    "created_at": { "type": "date" },
    "status":     { "type": "keyword" },
    "customer_id":{ "type": "keyword" } } }
}
```

Truy vấn sắp theo đúng thứ tự đó có thể **dừng sớm**: khi mỗi segment đã thu được 50 document khớp đầu tiên, các document sau chắc chắn cũ hơn, không cần duyệt nữa:

```http
GET /orders/_search
{
  "size": 50,
  "query": { "bool": { "filter": [ { "term": { "status": "PAID" } } ] } },
  "sort": [ { "created_at": "desc" } ],
  "track_total_hits": false
}
```

Điểm quyết định:

- `track_total_hits: false`: không yêu cầu đếm tổng, cho phép dừng sớm thật sự; nếu cần tổng, chỉ đếm xấp xỉ hoặc đếm riêng.
- Sắp xếp ở lúc ghi làm **refresh và merge tốn hơn** (phải sắp document), thông lượng ghi giảm đáng kể tuỳ dữ liệu; chỉ đáng khi truy vấn theo thứ tự đó chiếm phần lớn tải.
- Index sorting cũng giúp nén tốt hơn khi sắp theo trường có nhiều giá trị lặp (ví dụ `customer_id` trước, ngày sau), và giúp các truy vấn lọc theo trường đầu của thứ tự sắp.
- Chỉ cấu hình được lúc tạo index; với index đang chạy phải reindex.

Kiểm chứng: so `took` và profile của truy vấn trên `orders` và `orders-v2`: ở ShopNow, p95 của trang đơn gần đây giảm từ 120 ms xuống dưới 10 ms; đồng thời đo `index_time_in_millis` để biết cái giá phía ghi trước khi đưa vào production. Với log (data stream), Elasticsearch đã dùng sắp xếp theo thời gian cho một số loại index dành riêng cho log và chuỗi thời gian ở các bản 8.x gần đây.

## 5. Bẫy thường gặp và sự cố

### 5.1 Force merge index đang ghi

- **Triệu chứng:** sau khi chạy force merge hằng đêm cho `products` "để tìm nhanh hơn", vài tuần sau index phình gấp đôi, tỉ lệ document xoá 45%.
- **Nguyên nhân gốc:** force merge tạo segment rất lớn (vượt kích thước tối đa merge tự động); document cập nhật về sau đánh dấu xoá trong segment đó, không bao giờ được merge dọn.
- **Khắc phục ngay:** reindex sang index mới.
- **Phòng ngừa:** chỉ force merge index chỉ đọc (log ngày cũ, qua ILM ở pha warm).

### 5.2 Quên bật lại refresh và replica sau khi nạp

- **Triệu chứng:** sau khi hoán đổi alias sang index mới, sản phẩm mới không bao giờ xuất hiện trong tìm kiếm; một node chết làm cluster đỏ.
- **Nguyên nhân gốc:** `refresh_interval: -1` và `number_of_replicas: 0` còn nguyên từ lúc nạp.
- **Khắc phục ngay:** khôi phục cấu hình, refresh.
- **Phòng ngừa:** script dựng index có bước khôi phục cấu hình và kiểm tra trước khi hoán đổi alias.

### 5.3 Cập nhật dồn dập cùng document

- **Triệu chứng:** flash sale làm CPU data node 95%, tìm kiếm chậm, dù số sản phẩm không đổi.
- **Nguyên nhân gốc:** mỗi thay đổi tồn kho là một update; sản phẩm nóng bị cập nhật hàng chục lần mỗi giây, mỗi lần phân tích lại và tạo document xoá.
- **Khắc phục ngay:** tạm ngừng đồng bộ số lượng chi tiết, chỉ đồng bộ trạng thái còn/hết.
- **Phòng ngừa:** gom cập nhật theo cửa sổ thời gian; tách dữ liệu biến động nhanh khỏi document tìm kiếm.

### 5.4 Client tăng luồng khi gặp 429

- **Triệu chứng:** gặp 429, luồng đồng bộ thử lại ngay với gấp đôi số luồng; cluster càng quá tải, tìm kiếm của khách bị ảnh hưởng.
- **Nguyên nhân gốc:** retry không lùi, không giới hạn đồng thời.
- **Khắc phục ngay:** tạm dừng đồng bộ.
- **Phòng ngừa:** giới hạn số request đồng thời, lùi theo cấp số nhân khi 429.

### 5.5 `refresh=true` trong luồng đồng bộ

- **Triệu chứng:** sau một bản sửa "để dữ liệu tìm thấy ngay", số segment mỗi shard lên hàng trăm, merge chạy liên tục.
- **Nguyên nhân gốc:** mỗi lượt ghi ép refresh, mỗi lần một segment.
- **Khắc phục ngay:** bỏ tham số.
- **Phòng ngừa:** chỉ `wait_for` cho thao tác người dùng cần thấy ngay; test bằng `_refresh` tường minh.

:::pitfall Nhầm refresh với flush
"Dữ liệu chưa an toàn vì chưa flush" và "đã refresh nên đã bền" đều sai. Refresh làm dữ liệu thấy được (segment trong page cache, chưa fsync); độ bền đến từ translog được fsync lúc xác nhận. Flush là commit Lucene và dọn translog, không liên quan đến việc thấy được.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tham số | Giá trị nhỏ / an toàn | Giá trị lớn / nhanh |
|---|---|---|
| `refresh_interval` | 1s: thấy dữ liệu nhanh, nhiều segment | 30s hoặc -1: ghi nhanh, thấy chậm |
| `translog.durability` | `request`: không mất dữ liệu đã xác nhận | `async`: ghi nhanh, có thể mất vài giây |
| `number_of_replicas` lúc nạp | 1: sẵn sàng | 0: nhanh gấp đôi, không có dự phòng |
| Kích thước lô bulk | Nhỏ: ít bộ nhớ, nhiều vòng mạng | Lớn: ít vòng mạng, tốn bộ nhớ, dễ 429 |

| Loại index | `refresh_interval` | Độ bền translog | Force merge |
|---|---|---|---|
| Sản phẩm (tìm kiếm khách) | 1–5s | `request` | Không |
| Đơn hàng cho dashboard | 5–30s | `request` | Không |
| Log, metric | 30s | `async` | Có, khi chuyển sang chỉ đọc |
| Index đang dựng lại | -1 | `async` | Tuỳ, trước khi đưa vào phục vụ nếu không còn ghi |

## 7. Góc phỏng vấn

:::interview "Đường ghi của Elasticsearch: refresh, translog, flush, merge là gì?"
Lượt ghi đi tới primary: phân tích, gán `_seq_no`, ghi vào bộ đệm của Lucene và translog, chuyển sang các replica in-sync, chờ chúng xong rồi xác nhận. Translog được fsync trước khi xác nhận (mặc định `request`) nên dữ liệu bền; khi khởi động lại, Lucene mở commit gần nhất và phát lại translog. Refresh (mặc định 1 giây) viết bộ đệm thành segment mới trong page cache và mở cho tìm kiếm: lúc này mới thấy được, nên gọi là near real-time. Flush là Lucene commit: fsync segment, dọn translog. Merge chạy nền, trộn segment nhỏ thành lớn và loại hẳn document đã xoá.
:::

:::interview "Vì sao update và delete trong Elasticsearch tốn kém? Ghi số lượng lớn thế nào cho nhanh?"
Segment Lucene bất biến: delete chỉ đánh dấu document trong bitset còn sống, dung lượng và thống kê chỉ được dọn khi merge; update là đọc `_source`, gộp, đánh dấu bản cũ xoá và ghi bản mới (phân tích lại toàn bộ), tốn gần như ghi mới cộng một lần đọc, và tạo việc cho merge. Ghi số lượng lớn: `_bulk` lô vài MB, vài luồng song song có giới hạn, lùi khi 429; lúc nạp lần đầu đặt `refresh_interval: -1`, `number_of_replicas: 0`, translog `async`, xong bật lại (replica dựng bằng sao chép segment); id nghiệp vụ để retry an toàn; gom cập nhật dồn dập cùng document và bỏ ghi không đổi.
:::

:::interview "refresh_interval, refresh=wait_for dùng khi nào? Đọc ngay sau khi ghi thế nào?"
`refresh_interval` quyết định độ trễ thấy dữ liệu và chi phí ghi: 1 giây cho tìm kiếm sản phẩm, 30 giây cho log, -1 khi nạp hàng loạt; shard không có truy vấn trong 30 giây tự bỏ refresh định kỳ. Muốn thấy ngay kết quả của một thao tác người dùng: GET theo id luôn real-time; với search, ghi với `refresh=wait_for` để request trả về sau lần refresh kế tiếp mà không tạo segment thêm, hoặc dùng dữ liệu từ phản hồi ghi để hiển thị. `refresh=true` ép refresh mỗi lượt ghi, chỉ dùng trong test. Không dùng `wait_for` cho luồng đồng bộ hàng loạt, và không kết hợp với `refresh_interval: -1`.
:::

## Key takeaways

- Segment bất biến là gốc của mọi thứ: near real-time, update đắt, delete chỉ là đánh dấu, merge để dọn.
- Hai mốc khác nhau: bền khi translog được fsync lúc xác nhận; thấy được sau refresh (~1 giây).
- Ghi đi qua primary rồi mọi replica in-sync; mỗi bản sao phân tích lại, nên replica nhân chi phí ghi.
- Nạp lớn: tắt refresh, bỏ replica, translog async, rồi khôi phục; force merge chỉ cho index chỉ đọc.
- 429 nghĩa là lùi lại; gom cập nhật cùng document thay vì ghi dồn dập.
