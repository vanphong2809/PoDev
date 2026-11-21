---
id: art-elasticsearch-operations
slug: elasticsearch-operations
title: "Vận hành Elasticsearch: cluster đỏ vàng, heap, circuit breaker, snapshot, sự cố"
summary: "Vận hành cluster Elasticsearch: xanh vàng đỏ và allocation explain, master và quorum, heap và circuit breaker, disk watermark, thread pool, hot threads, snapshot, nâng cấp; các sự cố production thường gặp."
topic: elasticsearch
subtopic: "Chuyên gia"
level: expert
readTimeMin: 32
tags: [elasticsearch, operations, cluster-health, circuit-breaker, disk-watermark, snapshot, incidents]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-34, q-elasticsearch-35, q-elasticsearch-36]
relatedArticles: [elasticsearch-write-path-nrt, elasticsearch-shards-sizing, elasticsearch-data-modeling, elasticsearch-sync-database]
---

Một cluster Elasticsearch có thể chạy êm trong nhiều tháng rồi chuyển sang **đỏ** vào lúc 2 giờ sáng. Màu đó chỉ nói "có primary shard không dùng được"; nó không nói vì sao, có mất dữ liệu không, và nên làm gì trước. Kỹ năng vận hành là đi từ triệu chứng (màu, lỗi 429, node rời cluster, index bị khoá chỉ đọc) tới nguyên nhân bằng đúng API, và biết thao tác nào an toàn, thao tác nào đánh đổi dữ liệu lấy sẵn sàng. Bài này đi qua các cơ chế bảo vệ của Elasticsearch (quorum master, circuit breaker, disk watermark, thread pool), cách đọc chúng khi chúng kích hoạt, snapshot và nâng cấp, rồi tổng hợp những sự cố production hay gặp nhất cùng cách phòng tránh.

## 1. Tổng quan: vận hành Elasticsearch là gì và tại sao cần

Mục này trả lời: đội vận hành chịu trách nhiệm về những gì, cluster tự bảo vệ bằng cơ chế nào, và vì sao hiểu các cơ chế đó quyết định thời gian khắc phục.

### 1.1 Vấn đề cần giải quyết

Một năm vận hành Elasticsearch ở **ShopNow**:

- Cluster log chuyển đỏ sau khi một node chết; kỹ sư trực khởi động lại lần lượt mọi node "cho chắc", cluster mất 2 giờ mới ổn định.
- Một dashboard với aggregation 12 tháng làm ba data node lần lượt `OutOfMemoryError` và rời cluster.
- Đĩa một node đầy 95%: index `products` bị khoá chỉ đọc, đồng bộ sản phẩm dừng 40 phút trước khi có người nhận ra.
- Master mất nhiều giây cho mỗi thay đổi; có lúc cluster không có master trong 30 giây.
- Nâng cấp từ 7.17 lên 8.x bị lùi lại hai lần vì cấu hình và client không tương thích.

### 1.2 Vận hành Elasticsearch là gì

Giữ cluster trong ba trạng thái tốt: **sẵn sàng** (mọi shard có bản sao hoạt động, master ổn định), **nhanh** (độ trễ trong SLO, không từ chối request), **an toàn** (có bản sao lưu khôi phục được, bảo mật bật), và thay đổi cluster (thêm node, nâng cấp, đổi cấu hình) mà không làm mất ba điều đó.

Elasticsearch có nhiều **cơ chế tự bảo vệ**: master chỉ được bầu khi có đa số; circuit breaker từ chối request trước khi heap cạn; disk watermark ngừng cấp phát và khoá ghi trước khi đĩa đầy; thread pool từ chối khi hàng đợi đầy. Mỗi cơ chế khi kích hoạt tạo ra một triệu chứng nhìn thấy được. Vận hành tốt là đọc đúng triệu chứng thay vì tắt cơ chế bảo vệ.

Hình dung hệ thống điện của một toà nhà. Cầu dao (circuit breaker) nhảy khi quá tải để không cháy dây; đèn báo vàng, đỏ trên tủ điện (cluster health) cho biết mạch nào có vấn đề; máy phát dự phòng và hồ sơ đấu nối (snapshot) để khôi phục. Thợ điện giỏi không dán băng keo giữ cầu dao lại, mà tìm thiết bị nào gây quá tải.

### 1.3 Dùng để làm gì

- Chẩn đoán cluster đỏ, vàng; shard không được cấp phát.
- Xử lý quá tải bộ nhớ, đĩa, CPU.
- Tìm và dừng truy vấn nặng.
- Sao lưu, khôi phục, diễn tập thảm hoạ.
- Nâng cấp phiên bản không gián đoạn.

### 1.4 Khi nào cần đội vận hành riêng

Cluster vài node phục vụ một ứng dụng: đội phát triển tự vận hành với các runbook trong bài là đủ. Nhiều cluster, dữ liệu log hàng TB mỗi ngày, SLO chặt: cần người chuyên trách, hoặc dùng dịch vụ quản lý (Elastic Cloud, Amazon OpenSearch Service) để giảm phần vận hành node, nhưng phần mapping, shard, truy vấn và đồng bộ vẫn là việc của đội.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Shard và sizing](elasticsearch-shards-sizing), [Đường ghi](elasticsearch-write-path-nrt).

- **Mục 2**: thuật ngữ.
- **Mục 3**: trạng thái cluster và cấp phát; master và quorum; heap, page cache, GC; circuit breaker; disk watermark; thread pool và từ chối; công cụ chẩn đoán; snapshot; nâng cấp.
- **Mục 4**: runbook cluster đỏ, khôi phục primary mất, circuit breaker, đĩa đầy, truy vấn nặng, snapshot và diễn tập khôi phục, nâng cấp cuốn chiếu, tuning ghi và tìm.
- **Mục 5**: các sự cố production thường gặp.
- **Mục 6**: trade-off.
- **Mục 7**: vận hành production.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Green / yellow / red** | Đủ bản sao / thiếu replica / thiếu primary | — |
| **Cluster state** | Metadata: index, mapping, vị trí shard | Master quản lý |
| **Voting configuration** | Tập node master-eligible có quyền bầu | Elasticsearch tự quản lý từ 7.0 |
| **Allocation explain** | API giải thích vì sao shard chưa cấp phát | `_cluster/allocation/explain` |
| **Circuit breaker** | Ước lượng bộ nhớ, từ chối request vượt ngưỡng | parent 95% (theo bộ nhớ thực) |
| **Disk watermark** | Ngưỡng đĩa: low, high, flood stage | 85%, 90%, 95% |
| **`read_only_allow_delete`** | Khoá ghi khi chạm flood stage | Tự gỡ khi xuống dưới high (từ 7.4) |
| **Thread pool** | Nhóm luồng theo loại việc, có hàng đợi | `search`, `write`, `get`... |
| **Hot threads** | Chụp các luồng tốn CPU nhất | `_nodes/hot_threads` |
| **Snapshot** | Sao lưu gia tăng theo segment lên kho | Repository S3, GCS, FS |
| **SLM** | Lịch chụp và dọn snapshot tự động | — |
| **Rolling upgrade** | Nâng từng node | Trong cùng major, hoặc từ minor cuối của major trước |

**Mô hình tư duy:** mọi sự cố vận hành Elasticsearch quy về một trong bốn tài nguyên cạn kiệt (**heap**, **đĩa**, **CPU/thread**, **quorum master**) hoặc một bản sao dữ liệu không còn (**shard mất**). Mỗi tài nguyên có một cơ chế bảo vệ và một API để đọc. Câu hỏi đầu tiên khi có sự cố: tài nguyên nào, trên node nào, do ai tiêu thụ.

## 3. Cơ chế hoạt động

Mục này đi qua từng cơ chế: nó theo dõi gì, kích hoạt khi nào, và khi kích hoạt thì người vận hành thấy gì.

### 3.1 Trạng thái cluster và cấp phát shard

`GET /_cluster/health` trả màu theo **shard tệ nhất**:

- **green**: mọi primary và replica đã cấp phát.
- **yellow**: mọi primary có, ít nhất một replica chưa cấp phát. Dữ liệu đọc ghi được; giảm dự phòng.
- **red**: ít nhất một primary chưa cấp phát. Một phần dữ liệu không đọc được; ghi vào shard đó lỗi; tìm kiếm trên index trả kết quả một phần.

Shard chưa cấp phát (UNASSIGNED) có lý do, `_cluster/allocation/explain` đọc được:

| Lý do | Nghĩa | Hướng xử lý |
|---|---|---|
| `NODE_LEFT` | Node giữ bản sao rời cluster | Chờ node quay lại (delayed allocation) hoặc cấp phát nơi khác |
| `ALLOCATION_FAILED` | Thử cấp phát lỗi nhiều lần (mặc định 5) | Đọc lỗi gốc, sửa, `_cluster/reroute?retry_failed=true` |
| Disk watermark | Không node nào đủ đĩa | Giải phóng đĩa, thêm node |
| Awareness, filter | Ràng buộc vị trí không thoả | Sửa cấu hình, thêm node đúng vùng |
| `no_valid_shard_copy` | Không còn bản sao hợp lệ nào cho primary | Chờ node chứa bản sao, khôi phục snapshot, hoặc chấp nhận mất dữ liệu |
| Số shard mỗi node vượt giới hạn | `cluster.max_shards_per_node` | Giảm shard, thêm node |

### 3.2 Master, quorum và cluster state

1. Node có vai trò `master` là ứng viên; một node được bầu làm master qua biểu quyết đa số trong **voting configuration**.
2. Từ Elasticsearch 7, cluster tự quản lý voting configuration (không còn cấu hình `minimum_master_nodes` thủ công), loại bỏ tình trạng hai master (split brain) do cấu hình sai.
3. Cần **ít nhất 3** node master-eligible để chịu được mất một node; số chẵn không thêm khả năng chịu lỗi.
4. Master phát mọi thay đổi cluster state (tạo index, đổi mapping, di chuyển shard) tới mọi node và chờ xác nhận. Cluster state lớn (hàng chục nghìn shard, mapping hàng nghìn trường) làm mỗi lần phát chậm; master quá tải thì mọi thay đổi xếp hàng (`_cluster/pending_tasks`).
5. Mất đa số master: không có master; đọc vẫn có thể phục vụ trên dữ liệu đã có (tuỳ thiết lập), nhưng không tạo index, không cấp phát lại shard, ghi có thể bị chặn.

Hệ quả thực tế: master riêng (không giữ dữ liệu, không nhận truy vấn) cho cluster lớn hơn vài node; ba master ở ba vùng; giữ cluster state nhỏ (ít shard, mapping có kiểm soát).

### 3.3 Heap, page cache và GC

- **Heap JVM** chứa: cấu trúc tạm của truy vấn và aggregation, bộ đệm chỉ mục, node query cache, request cache, fielddata (nếu dùng), metadata segment và cluster state.
- **Page cache** (ngoài heap) chứa file segment (bài [Vì sao nhanh](elasticsearch-why-fast)).
- Quy tắc: heap **không quá 50% RAM** và **dưới ngưỡng compressed oops** (khoảng 31 GB; kiểm tra log khởi động có dòng `compressed ordinary object pointers [true]`). Elasticsearch 8 tự đặt heap theo vai trò node và RAM nếu không cấu hình.
- GC mặc định G1; dấu hiệu heap quá tải: GC chạy liên tục, thời gian dừng dài, `heap_used_percent` cao sau mỗi lần GC (không giảm về mức nền), node rời cluster vì không trả lời kịp (dừng GC dài hơn timeout của master).

### 3.4 Circuit breaker

Trước khi cấp phát cấu trúc lớn, Elasticsearch **ước lượng** bộ nhớ cần và cộng vào các breaker; vượt ngưỡng thì từ chối ngay với `CircuitBreakingException` (HTTP 429) thay vì để node hết bộ nhớ:

| Breaker | Theo dõi | Ngưỡng mặc định |
|---|---|---|
| **parent** | Tổng heap đang dùng thực tế (real memory) | 95% heap |
| **request** | Cấu trúc theo request (aggregation, bucket) | 60% heap |
| **fielddata** | Fielddata nạp vào heap | 40% heap |
| **in_flight_requests** | Kích thước request đang truyền | 100% heap |
| **accounting** | Bộ nhớ giữ lâu dài (metadata segment) | 100% heap |

```flow
title: Dashboard aggregation lớn: circuit breaker chặn trước khi node hết bộ nhớ
actors: Dashboard, Coordinating node, Data node 2, Request breaker
Dashboard -> Coordinating node: terms customer_id size 100000 lồng date_histogram 365 ngày
Coordinating node -> Data node 2: chạy aggregation trên shard
Data node 2 -> Request breaker: ước lượng: thêm 3,1 GB cho bucket | Breaker cộng dồn mọi request đang chạy.
Request breaker -> Request breaker: tổng ước lượng 11,8 GB > 60% của 18 GB heap
Request breaker --> Data node 2: từ chối: CircuitBreakingException [request] Data too large
Data node 2 --> Coordinating node: shard thất bại, giải phóng cấu trúc đã cấp
Coordinating node --> Dashboard: 429 hoặc kết quả một phần với _shards.failed | Node vẫn sống, các truy vấn khác tiếp tục.
note Request breaker: tắt hoặc nâng breaker để "hết lỗi" là đổi một request lỗi lấy một node chết vì OutOfMemoryError
```

Hệ quả thực tế: breaker kích hoạt là **tín hiệu tốt** (bảo vệ đã hoạt động) về một **vấn đề xấu** (có request quá nặng hoặc heap quá nhỏ). `GET /_nodes/stats/breaker` cho biết breaker nào, bao nhiêu lần (`tripped`).

### 3.5 Disk watermark

Master theo dõi đĩa của từng data node:

1. **Low** (85%): không cấp phát **shard mới** lên node (trừ primary của index mới tạo).
2. **High** (90%): **chuyển shard đi** khỏi node tới khi xuống dưới ngưỡng.
3. **Flood stage** (95%): đặt `index.blocks.read_only_allow_delete` cho **mọi index có shard trên node đó**: ghi bị từ chối (cho phép xoá để giải phóng). Từ 7.4, khối này được tự gỡ khi đĩa xuống dưới high.

Ngưỡng có thể đặt theo phần trăm hoặc dung lượng tuyệt đối còn trống (hợp với đĩa rất lớn, nơi 5% là hàng trăm GB). Các bản mới cho phép cấu hình thêm dung lượng trống tối đa phải giữ (`max_headroom`) để không lãng phí trên đĩa lớn.

```flow
title: Đĩa vượt watermark: shard bị chuyển đi, index bị khoá ghi, gỡ khoá
actors: Data node 4, Master, Index products, search-indexer
Data node 4 -> Master: đĩa 86%: vượt low | Master không đặt shard mới lên node 4.
Data node 4 -> Master: đĩa 91%: vượt high
Master -> Master: chuyển một số shard từ node 4 sang node khác | Tốn băng thông, có thể không kịp nếu ghi nhanh.
Data node 4 -> Master: đĩa 95%: flood stage
Master -> Index products: đặt read_only_allow_delete cho mọi index có shard trên node 4 | Kể cả products, dù products rất nhỏ.
search-indexer -> Index products: bulk ghi: 429 cluster_block_exception (index read-only) | Đồng bộ sản phẩm dừng.
Master -> Master: kỹ sư giảm retention log, xoá index log cũ: đĩa node 4 về 82%
Master -> Index products: đĩa dưới high: tự gỡ khối read-only (7.4+)
search-indexer -> Index products: ghi lại các lô đã lỗi, đuổi kịp lag
```

### 3.6 Thread pool và từ chối

Mỗi loại việc có thread pool riêng với số luồng và hàng đợi giới hạn: `search` (số luồng ≈ 1,5 × nhân + 1, hàng đợi 1.000), `write` (bằng số nhân, hàng đợi 10.000), `get`, `management`, `snapshot`... Hàng đợi đầy: request bị **từ chối** (429). Thêm vào đó là indexing pressure cho ghi (bài [Đường ghi](elasticsearch-write-path-nrt)).

Từ chối là tín hiệu quá tải; tăng kích thước hàng đợi chỉ làm request chờ lâu hơn và tốn bộ nhớ hơn. `GET /_cat/thread_pool/search,write?v&h=node_name,name,active,queue,rejected` cho biết node nào đang nghẽn.

### 3.7 Công cụ chẩn đoán

| Câu hỏi | API |
|---|---|
| Cluster có sao không? | `_cluster/health`, `_cat/nodes`, `_cat/indices?health=red` |
| Shard nào chưa cấp phát và vì sao? | `_cat/shards?h=index,shard,prirep,state,unassigned.reason`, `_cluster/allocation/explain` |
| Node nào thiếu tài nguyên? | `_nodes/stats` (jvm, os, fs, breaker, thread_pool, indexing_pressure) |
| Luồng nào đang ăn CPU? | `_nodes/hot_threads` |
| Request nào đang chạy lâu? | `_tasks?actions=*search*&detailed`, huỷ bằng `_tasks/<id>/_cancel` |
| Master có bận không? | `_cluster/pending_tasks` |
| Truy vấn nào chậm? | Slow log, `X-Opaque-Id` |
| Cấu hình nào sắp bị bỏ? | Deprecation log, Upgrade Assistant |

### 3.8 Snapshot

1. Đăng ký **repository** (S3, GCS, Azure, hệ thống file dùng chung).
2. Snapshot **gia tăng theo segment**: segment đã có trong repository từ lần trước không được chép lại (segment bất biến), nên snapshot hằng giờ của index lớn rẻ.
3. Snapshot nhất quán theo từng shard tại thời điểm chụp shard đó; không phải ảnh chụp tức thời toàn cluster.
4. **SLM** (snapshot lifecycle management): lịch chụp, giữ bao nhiêu, xoá cũ.
5. **Khôi phục**: theo index, có thể đổi tên; index đích phải đóng hoặc không tồn tại. Khôi phục sang cluster khác dùng chung repository (diễn tập thảm hoạ).
6. Tương thích: snapshot đọc được bởi cùng major hoặc major kế tiếp (index tạo ở 7.x khôi phục được vào 8.x; dữ liệu từ 6.x thì không, phải reindex).

Hệ quả thực tế: snapshot không phải bản sao thứ hai của replica; nó bảo vệ khỏi **lỗi logic** (xoá nhầm index, mapping hỏng, dữ liệu bị ghi đè) mà replica sao chép theo ngay lập tức.

### 3.9 Nâng cấp

- **Rolling upgrade** (từng node): trong cùng major, hoặc từ **minor cuối của major trước** sang major mới (ví dụ 7.17 → 8.x, 8.19 → 9.x). Không nhảy cóc major.
- Trước khi nâng: xử lý deprecation (Upgrade Assistant trong Kibana, `_migration/deprecations`), index tạo từ major cũ hơn phải reindex, kiểm tra plugin, kiểm tra client (Java API Client có chế độ tương thích header cho phép client cũ nói chuyện với server mới trong giai đoạn chuyển).
- Thứ tự: node không phải master trước, master sau cùng (hoặc theo hướng dẫn của phiên bản); data tier lạnh trước, nóng sau theo khuyến nghị cho cluster có tier.
- Mỗi node: tắt cấp phát replica, flush, dừng, nâng, khởi động, bật cấp phát, chờ green (bài [Shard và sizing](elasticsearch-shards-sizing) mục 4.8).

### 3.10 Bảo mật như một phần của vận hành

Từ Elasticsearch 8, bảo mật bật mặc định khi cài mới: TLS cho lớp giao tiếp giữa node và lớp HTTP, người dùng `elastic` có mật khẩu sinh tự động, token đăng ký node. Các cơ chế cần vận hành:

1. **Chứng chỉ**: TLS giữa node dùng chứng chỉ do CA nội bộ cấp; hết hạn là node không nói chuyện được với nhau, cluster tách rời. Lịch xoay chứng chỉ và cảnh báo trước hạn 30 ngày là việc vận hành, không phải việc làm một lần.
2. **Người dùng, vai trò, API key**: mỗi service một danh tính với quyền tối thiểu (indexer: ghi `products-write`; search-api: đọc `products`; Kibana dashboard: đọc `orders-*`). API key có hạn, xoay định kỳ; không dùng `elastic` trong ứng dụng.
3. **Audit log**: ghi lại thao tác quản trị (xoá index, đổi cấu hình, đổi quyền), có trong các gói trả phí; bật cho cluster chứa dữ liệu khách hàng.
4. **Mạng**: cổng 9200/9300 chỉ trong mạng nội bộ; Kibana sau cổng xác thực của công ty.

Hệ quả thực tế: phần lớn sự cố "mất dữ liệu bí ẩn" ở các cluster Elasticsearch công khai trên Internet đến từ việc tắt bảo mật và mở cổng; và phần lớn sự cố "cluster tự dưng tách" ở cluster bảo mật đến từ chứng chỉ hết hạn.

## 4. Sử dụng trong thực tế

### 4.1 Runbook: cluster chuyển đỏ

```http
GET /_cluster/health?filter_path=status,number_of_nodes,unassigned_shards,active_shards_percent_as_number
GET /_cat/nodes?v&h=name,node.role,heap.percent,ram.percent,cpu,disk.used_percent
GET /_cat/indices?v&health=red
GET /_cat/shards?v&h=index,shard,prirep,state,node,unassigned.reason&s=state
GET /_cluster/allocation/explain
{ "index": "logs-app-2026.11.14", "shard": 3, "primary": true }
```

```flow
title: Cluster đỏ: tìm shard chưa cấp phát, đọc lý do, xử lý theo lý do
actors: Kỹ sư trực, Cluster health, Allocation explain, Hành động
Cluster health --> Kỹ sư trực: red, 3 primary unassigned, số node 8/9 | Một node đã rời cluster.
Kỹ sư trực -> Cluster health: _cat/indices?health=red: index logs-app-2026.11.14
Kỹ sư trực -> Allocation explain: index, shard 3, primary true
Allocation explain --> Kỹ sư trực: no_valid_shard_copy: bản sao duy nhất ở node es-data-7 (đã rời) | Index log đặt 0 replica để tiết kiệm.
Kỹ sư trực -> Hành động: ưu tiên 1: đưa es-data-7 quay lại (đĩa còn nguyên) | Dữ liệu không mất, shard tự cấp phát lại.
Hành động --> Kỹ sư trực: es-data-7 không khởi động được (hỏng phần cứng)
Kỹ sư trực -> Hành động: ưu tiên 2: khôi phục index từ snapshot gần nhất (1 giờ trước) | Mất tối đa 1 giờ log của shard này.
Kỹ sư trực -> Hành động: ưu tiên 3 (chỉ khi không có snapshot): allocate_empty_primary, chấp nhận mất shard
note Kỹ sư trực: không khởi động lại hàng loạt node; mỗi lần khởi động lại làm thêm shard chưa cấp phát
```

Quy tắc của runbook ShopNow:

1. Đọc trước, hành động sau: màu, node nào thiếu, shard nào, lý do.
2. Nếu lý do là node rời: tìm cách đưa **chính node đó** quay lại (dữ liệu trên đĩa nó).
3. Nếu là disk watermark, awareness, giới hạn shard: sửa nguyên nhân, shard tự cấp phát.
4. Nếu `ALLOCATION_FAILED`: đọc lỗi trong explain (thường là đĩa đầy tạm thời, file hỏng), sửa, `POST /_cluster/reroute?retry_failed=true`.
5. Chỉ khi không còn bản sao nào: khôi phục snapshot; lựa chọn cuối cùng là `allocate_stale_primary` (dùng bản sao cũ, mất phần ghi sau đó) hoặc `allocate_empty_primary` (shard rỗng). Cả hai cần `accept_data_loss: true` và phải được ghi nhận.

### 4.2 Khôi phục index từ snapshot

```http
POST /logs-app-2026.11.14/_close
POST /_snapshot/s3-logs/hourly-2026.11.14-02.00/_restore
{
  "indices": "logs-app-2026.11.14",
  "include_global_state": false,
  "index_settings": { "index.number_of_replicas": 0 }
}
GET /_cat/recovery/logs-app-2026.11.14?v&active_only=true
```

Điểm quyết định:

- `include_global_state: false`: chỉ khôi phục index, không ghi đè template, ILM, cấu hình cluster hiện tại.
- Replica 0 trong lúc khôi phục cho nhanh, bật lại sau.
- Với data stream, khôi phục index nền rồi thêm lại vào stream (`_data_stream/_modify`).
- Ghi nhận khoảng thời gian dữ liệu bị mất (giữa snapshot và sự cố); với log, chấp nhận được; với dữ liệu nghiệp vụ, dựng lại từ nguồn (bài [Đồng bộ database](elasticsearch-sync-database)).

### 4.3 Circuit breaker kêu và node hết bộ nhớ

Điều tra:

```http
GET /_nodes/stats/breaker?filter_path=nodes.*.name,nodes.*.breakers.*.tripped,nodes.*.breakers.*.estimated_size
GET /_nodes/stats/jvm?filter_path=nodes.*.name,nodes.*.jvm.mem.heap_used_percent,nodes.*.jvm.gc
GET /_tasks?actions=*search*&detailed&group_by=parents
```

Kết quả ở sự cố dashboard (mục 1.1): `request` breaker `tripped` tăng trên ba node trong cùng phút; task đang chạy có `X-Opaque-Id: kibana:finance-yearly`, aggregation `terms` `size: 100000` lồng `date_histogram`.

Xử lý:

1. Huỷ task: `POST /_tasks/<task_id>/_cancel`.
2. Sửa truy vấn: `composite` phân trang thay vì `terms` khổng lồ; transform tính trước cho báo cáo năm (bài [Aggregation](elasticsearch-aggregations)).
3. Giới hạn: `search.max_buckets` giữ mặc định; dashboard nội bộ chạy qua coordinating-only node.
4. Nếu node đã `OutOfMemoryError` thay vì breaker chặn: ước lượng của breaker thấp hơn thực tế cho loại cấu trúc đó, hoặc heap quá nhỏ cho tải; xem heap dump (cấu hình `-XX:+HeapDumpOnOutOfMemoryError` mặc định), báo lỗi nếu cần, và giảm tải.

### 4.4 Đĩa đầy và index bị khoá

```http
GET /_cat/allocation?v&s=disk.percent:desc
GET /_cluster/settings?include_defaults=true&filter_path=*.cluster.routing.allocation.disk*
```

Xử lý theo thứ tự:

1. Giải phóng nhanh: giảm retention hoặc xoá index log cũ nhất theo chính sách; xoá snapshot cục bộ thừa; xoá index tạm (`*-reindex-tmp`).
2. Giảm replica của dữ liệu không quan trọng tạm thời.
3. Thêm node hoặc mở rộng đĩa.
4. Kiểm tra khối đã tự gỡ (7.4+); với phiên bản cũ hoặc nếu cần ngay:

```http
PUT /products/_settings
{ "index.blocks.read_only_allow_delete": null }
```

5. Đuổi kịp: luồng đồng bộ ghi lại các lô bị từ chối (bài [Đồng bộ database](elasticsearch-sync-database)).

Phòng ngừa đã áp dụng ở ShopNow: cảnh báo ở 75% (trước low), ILM có `max_primary_shard_size` và xoá theo tuổi, index tìm kiếm khách hàng nằm trên node riêng không chia đĩa với log (bài [Shard và sizing](elasticsearch-shards-sizing) mục 4.9), nên log đầy đĩa không còn khoá được `products`.

### 4.5 Tìm và dừng truy vấn nặng

```http
GET /_nodes/hot_threads?threads=5&interval=500ms
GET /_tasks?actions=*search*&detailed=true
POST /_tasks/oTUltX4IQMOUUVeiohTt8A:12345/_cancel
```

Hot threads cho biết luồng nào tốn CPU và đang làm gì (stack trace rút gọn): `TermsAggregator`, `WildcardQuery`, `ScriptScoreQuery`, merge (`Lucene Merge Thread`). Task API cho biết request nào, chạy bao lâu, `X-Opaque-Id` nào. Hai cái kết hợp trả lời "ai đang ăn cluster". Phòng ngừa lâu dài: `search.allow_expensive_queries: false` trên cluster phục vụ khách, timeout mặc định ở client, `X-Opaque-Id` bắt buộc cho mọi service.

### 4.6 Snapshot định kỳ và diễn tập khôi phục

```http
PUT /_snapshot/s3-backups
{ "type": "s3", "settings": { "bucket": "shopnow-es-snapshots", "base_path": "search-prod" } }

PUT /_slm/policy/hourly-search
{
  "schedule": "0 0 * * * ?",
  "name": "<hourly-search-{now/H}>",
  "repository": "s3-backups",
  "config": { "indices": ["products-*", "orders-*"], "include_global_state": true },
  "retention": { "expire_after": "7d", "min_count": 24, "max_count": 200 }
}
```

Điểm quyết định:

- Hằng giờ cho index nghiệp vụ, giữ 7 ngày: đủ quay lại trước một lần xoá nhầm phát hiện muộn.
- `include_global_state: true` ở snapshot (để có template, ILM khi cần dựng lại cluster), nhưng khi khôi phục từng index thì để `false`.
- Thông tin xác thực S3 nằm trong keystore của Elasticsearch, không trong cấu hình repository.

**Diễn tập hằng quý**: khôi phục snapshot mới nhất sang cluster staging, đo thời gian, kiểm tra số document với nguồn. Snapshot chưa từng được khôi phục thử là snapshot chưa chắc dùng được.

### 4.7 Nâng cấp cuốn chiếu lên major mới

Quy trình nâng 8.19 → 9.x của ShopNow (rút gọn):

1. Ở 8.19: chạy Upgrade Assistant, sửa mọi deprecation critical (cấu hình bị bỏ, index tạo từ 7.x phải reindex hoặc đánh dấu chỉ đọc theo hướng dẫn của phiên bản).
2. Snapshot toàn bộ; dựng cluster staging từ snapshot, nâng staging trước, chạy bộ test tích hợp và Rally.
3. Nâng thư viện client trong các service lên bản hỗ trợ cả hai phía (hoặc bật chế độ tương thích), deploy trước.
4. Production, từng node data (tier lạnh trước, nóng sau), rồi master: tắt cấp phát replica, flush, dừng, cài phiên bản mới, khởi động, bật cấp phát, chờ green.
5. Theo dõi: p99 tìm kiếm, tỉ lệ lỗi, deprecation log trên phiên bản mới.

Mỗi bước có điểm dừng; trong lúc cluster có node hai phiên bản, không tạo index mới quan trọng (shard mới chỉ cấp phát được lên node phiên bản mới).

### 4.8 Tuning ghi và tìm ở cấp cluster

| Mục tiêu | Thay đổi | Bài liên quan |
|---|---|---|
| Ghi nhanh hơn | Bulk 5–15 MB, `refresh_interval` 30s cho log, translog async cho log, ít replica lúc nạp | Đường ghi |
| Ghi ổn định | Gom cập nhật cùng document, giới hạn đồng thời của client, lùi khi 429 | Đường ghi |
| Tìm nhanh hơn | Filter context, `rank_feature`, tránh đếm tổng chính xác, ít shard hơn, đủ page cache | Vì sao nhanh, Query DSL |
| Tìm ổn định | Tách node tìm kiếm khách và phân tích, coordinating-only node, timeout | Shard và sizing |
| Bộ nhớ | Heap ≤ 50% RAM, dưới ~31 GB; không fielddata trên `text`; giới hạn aggregation | Aggregation |
| Đĩa | ILM, rollover, `best_compression` cho dữ liệu cũ, force merge index chỉ đọc | Shard và sizing |

Mỗi thay đổi đo bằng cùng bộ chỉ số trước và sau; không đổi nhiều thứ cùng lúc.

### 4.9 Cảnh báo cho cluster bằng Prometheus

ShopNow thu metric bằng exporter Elasticsearch cho Prometheus (một tiến trình gọi `_cluster/health`, `_nodes/stats`, `_cat/indices` định kỳ). Quy tắc chính (tên metric theo exporter phổ biến, rút gọn):

```yaml
groups:
  - name: elasticsearch
    rules:
      - alert: EsClusterRed
        expr: elasticsearch_cluster_health_status{color="red"} == 1
        for: 1m
        labels: { severity: page }
      - alert: EsClusterYellowLong
        expr: elasticsearch_cluster_health_status{color="yellow"} == 1
        for: 30m
        labels: { severity: ticket }
      - alert: EsDiskHigh
        expr: 1 - (elasticsearch_filesystem_data_available_bytes / elasticsearch_filesystem_data_size_bytes) > 0.75
        for: 10m
        labels: { severity: ticket }
      - alert: EsHeapPressure
        expr: elasticsearch_jvm_memory_used_bytes{area="heap"} / elasticsearch_jvm_memory_max_bytes{area="heap"} > 0.85
        for: 15m
        labels: { severity: ticket }
      - alert: EsSearchRejections
        expr: rate(elasticsearch_thread_pool_rejected_count{type="search"}[5m]) > 0
        for: 5m
        labels: { severity: page }
      - alert: EsBreakerTripped
        expr: increase(elasticsearch_breakers_tripped[15m]) > 0
        labels: { severity: ticket }
```

Điểm quyết định:

- **Red** trang trực sau 1 phút; **yellow** chỉ là phiếu sau 30 phút (khởi động lại có kế hoạch tạo yellow ngắn hằng tuần).
- Đĩa cảnh báo ở **75%**, trước watermark low 85%: còn thời gian xử lý trước khi Elasticsearch tự hành động.
- Heap 85% kéo dài 15 phút: heap dao động lên xuống là bình thường; cao và **không giảm** sau GC mới đáng lo.
- Từ chối ở thread pool search là triệu chứng người dùng cảm nhận được: trang trực.
- Kèm cảnh báo **mất metric** (exporter không trả lời): cluster sập cũng làm exporter câm.

Elastic có tính năng giám sát riêng (Stack Monitoring, gửi metric sang một cluster giám sát tách biệt); dù dùng cách nào, cluster giám sát phải **khác** cluster được giám sát.

### 4.10 Diễn tập sự cố

Mỗi quý, đội nền tảng chạy trên staging (cùng phiên bản, cùng cấu hình, dữ liệu từ snapshot production):

| Kịch bản | Cách tạo | Kỳ vọng và đo |
|---|---|---|
| Mất một data node | `kill -9` node giữ nhiều primary | Replica lên primary trong vài giây, yellow, green lại sau delayed allocation hoặc khi node quay về; p99 tìm kiếm tăng ít |
| Mất master đang hoạt động | Dừng master active | Master mới trong vài giây; không mất ghi |
| Đĩa chạm flood stage | Tạo file lớn trên ổ dữ liệu | Cảnh báo 75% kêu trước; khối read-only áp và tự gỡ khi xoá file |
| Truy vấn nặng | Gửi aggregation khổng lồ | Breaker chặn, node không chết; runbook tìm và huỷ task trong 5 phút |
| Khôi phục index | Xoá `products` trên staging | Khôi phục từ snapshot; đo thời gian và đối soát số document |
| Indexer dừng 30 phút | Tắt consumer | Lag tăng; khởi động lại thì đuổi kịp; không mất thay đổi |

Mỗi lần diễn tập ghi lại thời gian phát hiện, thời gian khắc phục, chỗ runbook sai hoặc thiếu; runbook được sửa ngay sau buổi diễn tập. Hai kết quả thực tế ở ShopNow: lần đầu diễn tập khôi phục phát hiện quyền S3 của cluster staging không đọc được repository production (đã sửa trước khi cần thật), và runbook cluster đỏ được viết lại để bỏ bước "khởi động lại node" ở đầu.

## 5. Bẫy thường gặp và sự cố

Các sự cố production hay gặp nhất, dạng ngắn:

### 5.1 Khởi động lại hàng loạt khi cluster đỏ

- **Triệu chứng:** từ 3 shard chưa cấp phát thành 400 sau khi khởi động lại "cho chắc" từng node; cluster mất 2 giờ để ổn định.
- **Nguyên nhân gốc:** mỗi node khởi động lại làm mọi shard của nó tạm chưa cấp phát và kích hoạt khôi phục.
- **Khắc phục ngay:** dừng khởi động lại, đọc allocation explain.
- **Phòng ngừa:** runbook bắt đầu bằng đọc trạng thái; khởi động lại chỉ node có lý do.

### 5.2 Index không có replica mất dữ liệu

- **Triệu chứng:** cluster đỏ vĩnh viễn sau khi một node hỏng phần cứng; index log ngày hôm đó mất một shard.
- **Nguyên nhân gốc:** `number_of_replicas: 0` để tiết kiệm đĩa; không có snapshot gần.
- **Khắc phục ngay:** khôi phục snapshot nếu có; nếu không, `allocate_empty_primary` và ghi nhận mất dữ liệu.
- **Phòng ngừa:** replica 1 cho mọi index ở pha hot; dữ liệu cũ dùng searchable snapshot thay vì bỏ replica.

### 5.3 Aggregation khổng lồ làm sập node

- **Triệu chứng:** ba data node lần lượt rời cluster với `OutOfMemoryError`.
- **Nguyên nhân gốc:** dashboard `terms` 100.000 bucket lồng nhau; breaker nâng lên 90% "vì hay bị lỗi".
- **Khắc phục ngay:** khôi phục ngưỡng breaker, huỷ task, sửa dashboard.
- **Phòng ngừa:** không nâng breaker; `composite` và transform cho báo cáo lớn; giới hạn ở tầng API.

### 5.4 Đĩa log khoá index tìm kiếm

- **Triệu chứng:** đồng bộ sản phẩm lỗi `cluster_block_exception` 40 phút.
- **Nguyên nhân gốc:** log và sản phẩm chia node; log làm đĩa chạm flood stage, khối áp cho mọi index có shard trên node.
- **Khắc phục ngay:** giải phóng đĩa, gỡ khối.
- **Phòng ngừa:** tách node theo loại tải; cảnh báo đĩa sớm; ILM có xoá.

### 5.5 Heap 48 GB

- **Triệu chứng:** GC dừng nhiều giây, node rời cluster ngẫu nhiên, tìm kiếm chậm hơn trước khi "nâng cấp" heap.
- **Nguyên nhân gốc:** heap vượt ngưỡng compressed oops, page cache bị thu hẹp.
- **Khắc phục ngay:** đưa heap về khoảng 30 GB.
- **Phòng ngừa:** để Elasticsearch tự đặt heap hoặc theo quy tắc 50% và dưới ~31 GB.

### 5.6 Master quá tải vì cluster state lớn

- **Triệu chứng:** tạo index mất 20 giây, `pending_tasks` dài, có lúc không có master.
- **Nguyên nhân gốc:** 60.000 shard, mapping log hàng nghìn trường; master kiêm data node.
- **Khắc phục ngay:** xoá dữ liệu quá hạn, đóng index không dùng.
- **Phòng ngừa:** master riêng, giảm shard (rollover theo kích thước, shrink), kiểm soát mapping.

:::pitfall Dùng `allocate_stale_primary` như nút "sửa đỏ"
Lệnh này lấy một bản sao **cũ** làm primary: mọi lượt ghi sau thời điểm bản sao đó tụt lại bị mất vĩnh viễn, và khi bản sao mới hơn quay lại, nó bị ghi đè. Chỉ dùng khi chắc chắn bản sao tốt hơn không bao giờ quay lại, không có snapshot phù hợp, và quyết định mất dữ liệu đã được chấp nhận và ghi lại.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn A | Lựa chọn B | Chọn khi |
|---|---|---|---|
| Primary mất | Chờ node quay lại | Khôi phục snapshot | B khi node hỏng hẳn và mất dữ liệu sau snapshot chấp nhận được |
| Primary mất, không snapshot | `allocate_stale_primary` (mất phần mới) | `allocate_empty_primary` (mất cả shard) | A nếu có bản sao cũ; luôn ghi nhận |
| Quá tải bộ nhớ | Nâng breaker | Giảm tải, sửa truy vấn | Luôn B |
| Đĩa đầy | Nâng watermark | Giải phóng, thêm đĩa | B; nâng watermark chỉ để mua vài phút |
| Hàng đợi đầy | Tăng queue | Giảm tải, thêm node | B |
| Tự vận hành | Linh hoạt, rẻ ở quy mô lớn | Dịch vụ quản lý: ít việc vận hành node | Theo năng lực đội và quy mô |

## 7. Vận hành production

- **Cảnh báo trang trực**: cluster red; không có master; đĩa > 85%; node rời cluster; tỉ lệ lỗi tìm kiếm hoặc 429 tăng; độ trễ p99 vượt SLO; SLM thất bại.
- **Cảnh báo phiếu xử lý**: yellow kéo dài > 30 phút; đĩa > 75%; breaker `tripped` tăng; số shard mỗi node > 80% giới hạn; ILM lỗi; deprecation mới xuất hiện.
- **Bảng điều khiển**: heap và GC, CPU, đĩa, thread pool (queue, rejected), độ trễ tìm và ghi theo index, cache hit, số segment, merge, kích thước cluster state.
- **Runbook** cho mỗi cảnh báo trang trực, bắt đầu bằng lệnh chẩn đoán đã chuẩn bị.
- **Snapshot**: SLM hằng giờ cho dữ liệu nghiệp vụ, hằng ngày cho log; diễn tập khôi phục hằng quý.
- **Bảo mật**: TLS giữa node và với client, người dùng và vai trò theo service, API key có hạn, audit log cho thao tác quản trị; không mở cổng ra Internet.
- **Quản lý thay đổi**: template, ILM, cấu hình cluster trong repo; nâng cấp qua staging dựng từ snapshot production.

## 8. Góc phỏng vấn

:::interview "Cluster Elasticsearch chuyển đỏ hoặc vàng: điều tra và xử lý thế nào?"
Vàng là thiếu replica (dữ liệu vẫn đầy đủ), đỏ là thiếu primary (một phần dữ liệu không đọc ghi được). Đọc trước khi làm: `_cluster/health`, `_cat/nodes` để biết node nào mất, `_cat/shards` lọc UNASSIGNED kèm `unassigned.reason`, rồi `_cluster/allocation/explain` cho shard cụ thể. Xử lý theo lý do: node rời thì đưa chính node đó quay lại (delayed allocation 1 phút tránh sao chép thừa); disk watermark thì giải phóng đĩa; awareness, filter, giới hạn shard thì sửa cấu hình; allocation failed thì sửa lỗi gốc và `reroute?retry_failed`; không còn bản sao hợp lệ thì khôi phục snapshot, và chỉ cuối cùng mới `allocate_stale_primary`/`allocate_empty_primary` với `accept_data_loss` được ghi nhận. Không khởi động lại hàng loạt node.
:::

:::interview "Tuning indexing và search; heap, page cache, circuit breaker."
Heap không quá 50% RAM và dưới ngưỡng compressed oops khoảng 31 GB, phần còn lại cho page cache vì Lucene đọc segment qua mmap; heap lớn làm GC dừng lâu và lấy mất page cache. Circuit breaker ước lượng bộ nhớ (parent 95% theo bộ nhớ thực, request 60%, fielddata 40%) và từ chối request trước khi node hết bộ nhớ; khi nó kêu thì tìm request nặng qua task API, sửa truy vấn (composite, transform), không nâng ngưỡng. Indexing: bulk vài MB, `refresh_interval` dài cho log, ít replica khi nạp, lùi khi 429, gom cập nhật. Search: filter context, `rank_feature`, không đếm tổng chính xác, ít shard hơn, tách node tìm kiếm khách khỏi phân tích, slow log, profile, hot threads để tìm điểm nóng.
:::

:::interview "Kể một sự cố Elasticsearch trên production và cách phòng tránh."
Ví dụ: log và index sản phẩm chia cùng data node; một đợt log tăng làm đĩa node chạm flood stage 95%, Elasticsearch đặt `read_only_allow_delete` cho mọi index có shard trên node đó, kể cả `products`, nên luồng đồng bộ sản phẩm bị từ chối 40 phút và giá trên trang tìm kiếm cũ đi; phát hiện muộn vì cảnh báo đĩa đặt ở 90%. Khắc phục: giảm retention log, khối tự gỡ khi đĩa xuống dưới high, indexer đuổi kịp nhờ Kafka giữ thay đổi. Phòng ngừa: tách node theo loại tải, ILM rollover theo kích thước và xoá theo tuổi, cảnh báo đĩa 75%, cảnh báo 429 ở indexer. Điểm cộng: nêu các sự cố khác như oversharding làm master quá tải, aggregation khổng lồ làm sập node, index không replica mất dữ liệu.
:::

## Key takeaways

- Mọi sự cố quy về bốn tài nguyên (heap, đĩa, CPU/thread, quorum master) hoặc một bản sao dữ liệu mất; mỗi thứ có cơ chế bảo vệ và API để đọc.
- Cluster đỏ: đọc allocation explain trước, đưa node cũ quay lại, khôi phục snapshot; mất dữ liệu có chủ đích là lựa chọn cuối.
- Không tắt cơ chế bảo vệ: breaker, watermark, hàng đợi kêu là để chỉ ra request hoặc tải cần sửa.
- Heap ≤ 50% RAM và dưới ~31 GB; master riêng ba vùng; tách tải tìm kiếm khách khỏi log và phân tích.
- Snapshot gia tăng theo lịch và diễn tập khôi phục; nâng cấp qua staging, cuốn chiếu theo điều kiện.
