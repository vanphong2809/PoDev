---
id: art-elasticsearch-sync-database
slug: elasticsearch-sync-database
title: "Đồng bộ database sang Elasticsearch: outbox, CDC, external version, reindex"
summary: "Giữ Elasticsearch khớp PostgreSQL: vì sao dual write sai; outbox và CDC qua Kafka; thứ tự và external version; xoá và gc_deletes; dựng lại index khi luồng thay đổi vẫn chạy; đọc ngay sau ghi; đối soát."
topic: elasticsearch
subtopic: "Chuyên gia"
level: expert
readTimeMin: 32
tags: [elasticsearch, data-sync, cdc, outbox, external-versioning, reindex, consistency]
updatedAt: 2026-11-14
relatedQuestions: [q-elasticsearch-06, q-elasticsearch-33]
relatedArticles: [elasticsearch-fundamentals, elasticsearch-crud-search-basics, elasticsearch-write-path-nrt, elasticsearch-data-modeling, elasticsearch-product-search, elasticsearch-operations, kafka-outbox-cdc]
---

Elasticsearch gần như không bao giờ là nguồn sự thật; nó là một bản sao của database được sắp lại cho việc tìm kiếm. Mọi giá trị của nó phụ thuộc vào việc bản sao đó **đúng**: giá trên trang tìm kiếm khớp giá khi thanh toán, sản phẩm đã ngừng bán không còn hiện ra, đơn vừa đặt xuất hiện trong trang quản trị. Đồng bộ nghe như một việc đơn giản ("lưu xong thì gửi sang Elasticsearch"), nhưng là nơi tập trung mọi khó khăn của hệ phân tán: hai hệ thống không có transaction chung, sự kiện tới sai thứ tự, sự kiện bị giao lại, xoá rồi "sống lại", và dựng lại toàn bộ index mà không làm mất thay đổi. Bài này xây luồng đồng bộ PostgreSQL → Kafka → Elasticsearch của ShopNow và giải từng vấn đề đó.

## 1. Tổng quan: đồng bộ database sang Elasticsearch là gì và tại sao khó

Mục này trả lời: những cách đồng bộ phổ biến, đảm bảo nào cần có, và vì sao cách đơn giản nhất lại sai.

### 1.1 Vấn đề cần giải quyết

Những gì xảy ra ở **ShopNow** với cách đồng bộ ban đầu (service lưu PostgreSQL rồi gọi Elasticsearch trong cùng request):

- Elasticsearch quá tải vài phút: lượt lưu sản phẩm của người bán lỗi theo, dù database vẫn khoẻ.
- Đối soát hằng tuần tìm thấy 0,1% sản phẩm có giá trên Elasticsearch khác database.
- Sản phẩm bị người bán xoá thỉnh thoảng "sống lại" trong kết quả tìm kiếm sau vài phút.
- Đổi analyzer cần dựng lại index; trong 2 giờ dựng, các thay đổi giá bị mất.
- Người bán sửa giá xong quay lại danh sách, thấy giá cũ, sửa lại lần nữa.

### 1.2 Đồng bộ là gì

Đồng bộ là cơ chế đưa mọi thay đổi đã **commit** ở database (thêm, sửa, xoá) vào Elasticsearch sao cho:

1. **Không mất**: mọi thay đổi cuối cùng đều tới.
2. **Không ngược**: giá trị cũ không ghi đè giá trị mới.
3. **Không sống lại**: document đã xoá không xuất hiện lại.
4. **Có độ trễ giới hạn và đo được**: ví dụ p99 dưới 5 giây từ commit tới tìm thấy.
5. **Dựng lại được** toàn bộ từ database bất cứ lúc nào.

Đó là **nhất quán cuối cùng** (eventual consistency) có kiểm soát; không có nhất quán mạnh giữa hai hệ thống.

Hình dung một bảng giá điện tử ở cửa hàng được cập nhật từ hệ thống kho. Không thể đổi giá ở kho và trên bảng trong cùng một khoảnh khắc. Điều cần đảm bảo là: mọi lần đổi giá đều tới bảng, một lần đổi giá cũ bị chậm không đè lên giá mới, món đã ngừng bán không hiện lại, và nếu bảng hỏng thì dựng lại được từ sổ kho.

### 1.3 Các cách đồng bộ

| Cách | Mô tả |
|---|---|
| Dual write | Ứng dụng ghi database rồi ghi Elasticsearch |
| Ghi sau commit | Sự kiện ứng dụng `AFTER_COMMIT` rồi ghi Elasticsearch |
| Outbox + relay | Ghi sự kiện vào bảng outbox cùng transaction, relay đẩy sang Kafka, indexer ghi Elasticsearch |
| CDC bảng nghiệp vụ | Debezium đọc WAL của các bảng, indexer dựng document |
| Batch định kỳ | Job quét `updated_at > mốc` mỗi vài phút |

### 1.4 Khi nào dùng cách nào

Batch định kỳ đủ cho dữ liệu không cần mới (danh mục nội bộ, báo cáo), nhưng không bắt được xoá và có độ trễ theo chu kỳ. Hệ thống tìm kiếm khách hàng cần outbox hoặc CDC qua Kafka: bền, có thứ tự theo khoá, dựng lại được. Dual write chỉ chấp nhận được cho dữ liệu mà sai lệch và mất mát không quan trọng. Phần outbox và CDC ở tầng Kafka được giải thích ở bài [Outbox và CDC](kafka-outbox-cdc); bài này tập trung vào phía Elasticsearch.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Mô hình hoá dữ liệu](elasticsearch-data-modeling), [Outbox và CDC](kafka-outbox-cdc).

- **Mục 2**: thuật ngữ.
- **Mục 3**: dual write sai thế nào; kiến trúc outbox/CDC qua Kafka; sự kiện mang trạng thái hay chỉ báo; thứ tự và external version; xoá và `gc_deletes`; dữ liệu phi chuẩn hoá từ nhiều bảng; dựng lại index; đọc ngay sau ghi; đo độ trễ và đối soát.
- **Mục 4**: sự kiện outbox, indexer với bulk và external version, xử lý 409 và lỗi, xoá mềm, quy trình dựng lại, đọc ngay sau ghi cho người bán, job đối soát, giám sát.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành.
- **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Nguồn sự thật** | Hệ thống có giá trị đúng | PostgreSQL |
| **Read model** | Bản sao tối ưu cho đọc | Index `products` |
| **Dual write** | Ghi hai hệ thống không có transaction chung | Lưu DB rồi gọi ES |
| **Outbox** | Bảng sự kiện ghi cùng transaction | `outbox_events` |
| **Indexer** | Consumer ghi vào Elasticsearch | `search-indexer` |
| **External version** | Phiên bản do nguồn cung cấp, ES chỉ nhận số lớn hơn | Cột `version` của bảng |
| **`version_type=external`** | Nhận nếu version mới > version hiện có | 409 nếu không |
| **`external_gte`** | Nhận nếu version mới ≥ version hiện có | Cho phép ghi lại cùng phiên bản |
| **`index.gc_deletes`** | Thời gian giữ phiên bản của document đã xoá | 60 giây |
| **Rehydrate** | Đọc trạng thái mới nhất từ nguồn thay vì dùng payload sự kiện | Indexer đọc DB theo id |
| **End-to-end lag** | Commit ở DB tới tìm thấy ở ES | p99 5 giây |
| **Đối soát** | So sánh nguồn và bản sao để phát hiện lệch | Đếm, checksum theo mẫu |

**Mô hình tư duy:** luồng đồng bộ là **một hàng đợi có thứ tự theo khoá** từ database tới Elasticsearch, cộng một **luật chấp nhận** ở đầu Elasticsearch: "chỉ nhận nếu phiên bản mới hơn cái đang có". Hàng đợi bền đảm bảo không mất; luật chấp nhận đảm bảo không ngược, kể cả khi hàng đợi giao lại, giao lặp, hay có hai nguồn ghi (luồng chính và luồng dựng lại) cùng lúc. Gần như mọi sự cố đồng bộ là thiếu một trong hai thứ đó.

## 3. Cơ chế hoạt động

Mục này đi từ lý do dual write sai, qua kiến trúc đúng, tới các trường hợp khó: thứ tự, xoá, dựng lại, đọc ngay sau ghi.

### 3.1 Dual write sai thế nào

Service lưu sản phẩm:

1. `UPDATE products SET price = ...` rồi `COMMIT`.
2. `PUT /products/_doc/SKU-1` với giá mới.

Các kiểu hỏng:

| Sự cố | Kết quả |
|---|---|
| Elasticsearch lỗi hoặc chậm ở bước 2 | Database có giá mới, Elasticsearch giá cũ; hoặc API lỗi theo dù dữ liệu đã lưu |
| Pod chết giữa bước 1 và 2 | Elasticsearch không bao giờ nhận thay đổi |
| Hai request đổi giá cùng sản phẩm gần nhau | Thứ tự commit ở DB và thứ tự ghi ES có thể ngược: giá cũ đè giá mới |
| Ghi ES trước, DB rollback sau | Elasticsearch có giá không tồn tại |
| Cập nhật bằng SQL trực tiếp, job batch | Elasticsearch không biết |

Không có thứ tự nào của hai bước an toàn trong mọi trường hợp, và Elasticsearch trở thành phụ thuộc đồng bộ của đường ghi chính.

### 3.2 Kiến trúc outbox/CDC qua Kafka

```text
PostgreSQL ──(outbox trong cùng transaction, hoặc CDC đọc WAL)──► Kafka topic product-changes
                                  (key = product_id, thứ tự theo commit)
Kafka ──► search-indexer (consumer group, bulk) ──► Elasticsearch alias products
```

1. Thay đổi nghiệp vụ và sự kiện cùng commit (outbox), hoặc CDC đọc thay đổi đã commit từ WAL (bài [Outbox và CDC](kafka-outbox-cdc)).
2. Sự kiện vào Kafka với **key = id sản phẩm**: mọi thay đổi của một sản phẩm cùng partition, theo thứ tự commit.
3. `search-indexer` đọc theo lô, dựng document, ghi `_bulk` vào Elasticsearch **với external version**, commit offset Kafka sau khi bulk thành công.
4. Elasticsearch chậm hay lỗi: lag Kafka tăng, đường ghi chính không bị ảnh hưởng; khi hồi phục, indexer đuổi kịp.

Đảm bảo: Kafka giao **ít nhất một lần** (có thể lặp), thứ tự theo partition **thường** đúng nhưng có thể bị phá bởi retry, phát lại, nhiều nguồn ghi. External version biến mọi lần giao lặp hay giao ngược thành vô hại (mục 3.4).

### 3.3 Sự kiện mang trạng thái hay chỉ báo thay đổi

Hai thiết kế cho nội dung sự kiện:

1. **Mang đủ trạng thái** (state transfer): sự kiện chứa mọi trường cần cho document tìm kiếm, kèm `version`. Indexer không cần gọi database; thứ tự và phiên bản quyết định đúng sai.
2. **Chỉ báo thay đổi** (notify, rồi rehydrate): sự kiện chỉ có `product_id`; indexer đọc trạng thái **hiện tại** từ database (bản sao đọc) rồi ghi. Thứ tự sự kiện gần như không còn quan trọng (luôn đọc bản mới nhất), nhưng mỗi sự kiện là một truy vấn database, và đọc từ bản sao đọc có thể trễ hơn sự kiện.

ShopNow dùng kết hợp: sự kiện mang trạng thái của các trường chính (giá, tồn kho, trạng thái, tên) kèm `version`; khi document cần dữ liệu phi chuẩn hoá từ nhiều bảng (mục 3.6), indexer rehydrate theo lô.

### 3.4 Thứ tự và external version

Thứ tự có thể bị phá dù Kafka giữ thứ tự theo partition:

- Indexer retry một lô lỗi trong khi lô sau đã ghi (nếu xử lý song song nhiều lô).
- Phát lại từ DLT, reset offset để sửa lỗi, dựng lại index song song với luồng chính.
- Hai luồng ghi vào cùng index (luồng chính và job sửa dữ liệu).

Luật chấp nhận của Elasticsearch với `version_type=external`:

1. Mỗi document có `_version`. Lượt ghi mang `version=N`.
2. Document chưa tồn tại: nhận, đặt `_version = N`.
3. Đã tồn tại với `_version = M`: nhận nếu `N > M`; ngược lại trả **409** `version_conflict_engine_exception`, không ghi.
4. Với `external_gte`: nhận nếu `N ≥ M` (ghi lại cùng phiên bản được chấp nhận: hữu ích khi dựng lại hoặc sửa dữ liệu mà không đổi version nguồn).

Nguồn của `N` phải **tăng đơn điệu theo từng thay đổi của cùng thực thể**:

- Cột `version` của bảng (tăng mỗi lần cập nhật, cũng dùng cho optimistic locking của JPA `@Version`): tốt nhất.
- LSN của WAL (với CDC): tăng theo thứ tự commit toàn cục.
- `updated_at` dạng mili giây: tạm được, nhưng hai cập nhật cùng mili giây hoặc đồng hồ lệch giữa các máy có thể sai.

```flow
title: Thay đổi sản phẩm qua Debezium và Kafka tới Elasticsearch; sự kiện cũ tới muộn bị từ chối nhờ external version
actors: PostgreSQL, Kafka product-changes, search-indexer, Elasticsearch
PostgreSQL -> Kafka product-changes: v41: price 7.990.000 (commit 10:00:01) | Key = SKU-1, cùng partition.
PostgreSQL -> Kafka product-changes: v42: price 7.490.000 (commit 10:00:03)
search-indexer -> Kafka product-changes: đọc lô có v41 và v42
search-indexer -> Elasticsearch: bulk: index SKU-1 v41 lỗi timeout, index SKU-1 v42 thành công | Lô bị chia khi gửi lại: v41 vào hàng thử lại.
Elasticsearch --> search-indexer: v42 ghi, _version = 42
search-indexer -> Elasticsearch: thử lại v41 với version_type external
Elasticsearch --> search-indexer: 409: 41 không lớn hơn 42 | Không có external version thì giá cũ 7.990.000 đè lên giá mới.
search-indexer -> search-indexer: coi 409 là thành công (đã có bản mới hơn), commit offset
note Elasticsearch: luật "chỉ nhận phiên bản mới hơn" làm cho giao lặp, giao ngược, phát lại đều vô hại
```

Hệ quả thực tế: với external version, indexer có thể **song song mạnh tay** (nhiều luồng, retry độc lập) mà vẫn đúng; 409 là tín hiệu bình thường, không phải lỗi.

### 3.5 Xoá và `gc_deletes`

Xoá document bằng `DELETE ...?version=N&version_type=external` cũng tuân luật phiên bản. Nhưng có một cái bẫy:

1. Sau khi xoá, Elasticsearch giữ "bia mộ" phiên bản của document đã xoá trong `index.gc_deletes` (mặc định **60 giây**) để từ chối các lượt ghi cũ hơn tới muộn.
2. Sau 60 giây, thông tin đó bị dọn. Một lượt `index` với version cũ hơn (ví dụ v41, bị kẹt trong hàng thử lại hoặc phát lại từ DLT sau 10 phút) tới lúc này: không còn gì để so, Elasticsearch **nhận**, và document **sống lại**.

Đó là nguyên nhân "sản phẩm đã xoá sống lại" ở mục 1.1. Cách xử lý:

- **Xoá mềm** (khuyến nghị): không xoá document mà ghi `status: DELETED` với version mới; truy vấn luôn lọc `status: ACTIVE`; job dọn hằng ngày xoá cứng document đã xoá mềm quá N ngày (lâu hơn mọi khả năng phát lại). Luật phiên bản luôn có dữ liệu để so.
- Tăng `index.gc_deletes` (ví dụ vài giờ) nếu buộc phải xoá cứng: giảm rủi ro, tốn thêm bộ nhớ cho bảng phiên bản; không loại trừ hoàn toàn.

### 3.6 Dữ liệu phi chuẩn hoá từ nhiều bảng

Document `products` chứa tên thương hiệu (bảng `brands`), đường dẫn danh mục (`categories`), điểm đánh giá (`reviews` tổng hợp), các biến thể (`product_variants`). Một thay đổi ở bất kỳ bảng nào cũng phải dẫn tới ghi lại document sản phẩm:

1. **Sự kiện theo bảng con** (`VariantChanged`, `BrandRenamed`) được ánh xạ về id sản phẩm bị ảnh hưởng.
2. Indexer **rehydrate**: với tập id sản phẩm trong lô, đọc từ database (một truy vấn có join, theo lô) để dựng document đầy đủ.
3. **Version** của document tổng hợp: lấy `max` của version các bản ghi thành phần không đủ (hai bảng có dãy version riêng); ShopNow dùng `products.version` được tăng mỗi khi bản thân sản phẩm **hoặc** bảng con thay đổi (trigger hoặc logic ứng dụng cập nhật `products.version` trong cùng transaction), nên document luôn có một version tăng đơn điệu.
4. Thay đổi fan-out lớn (thương hiệu đổi tên ảnh hưởng 40.000 sản phẩm): đưa vào hàng đợi ưu tiên thấp, giới hạn tốc độ, để không làm trễ các thay đổi giá.

### 3.7 Dựng lại index trong khi luồng thay đổi vẫn chạy

Khi đổi mapping, analyzer, hay sửa lỗi dữ liệu diện rộng, cần dựng `products-v(n+1)` từ database mà không mất thay đổi:

1. Ghi nhận **vị trí bắt đầu** của luồng thay đổi: offset Kafka hiện tại của `product-changes` (hoặc LSN), gọi là `P0`.
2. Tạo index mới (refresh tắt, replica 0).
3. **Snapshot**: đọc toàn bộ sản phẩm từ database (truy vấn theo khoá chính, phân trang theo khoá, trên bản sao đọc), ghi bulk với external version = version hiện tại của từng dòng.
4. Khởi động consumer group **thứ hai** (`search-indexer-rebuild`) đọc `product-changes` từ `P0`, ghi vào index mới với external version.
5. Những thay đổi xảy ra trong lúc snapshot được ghi **hai lần** (một lần trong snapshot nếu snapshot đọc sau khi thay đổi commit, một lần từ luồng): external version làm việc đó vô hại, bất kể thứ tự.
6. Khi lag của consumer rebuild về gần 0: bật refresh, replica; đối soát; hoán đổi alias.
7. Chuyển consumer chính sang index mới (hoặc consumer rebuild trở thành chính), dừng ghi index cũ sau vài ngày.

```flow
title: Dựng lại index mới trong khi luồng thay đổi vẫn chạy, rồi hoán đổi alias
actors: Kafka product-changes, Snapshot job, products-v9 (mới), Alias products
Snapshot job -> Kafka product-changes: ghi nhận offset hiện tại P0 cho mọi partition
Snapshot job -> products-v9 (mới): tạo index, refresh -1, replica 0
Snapshot job -> products-v9 (mới): đọc PostgreSQL theo khoá, bulk 2 triệu sản phẩm với external version | Mất khoảng 25 phút.
Kafka product-changes -> products-v9 (mới): consumer rebuild đọc từ P0, ghi với external version | Thay đổi trong lúc snapshot không bị mất.
products-v9 (mới) -> products-v9 (mới): thay đổi vừa có trong snapshot vừa có trong luồng: bản cũ hơn bị 409 | Thứ tự hai nguồn không quan trọng.
Snapshot job -> products-v9 (mới): lag consumer rebuild gần 0: bật refresh, replica, đối soát với DB
Snapshot job -> Alias products: hoán đổi alias sang v9 trong một request | Nguyên tử.
Alias products -> products-v9 (mới): truy vấn và luồng chính từ đây dùng v9; v8 giữ vài ngày để quay lại
```

### 3.8 Đọc ngay sau khi ghi

Người bán sửa giá rồi quay lại danh sách (đọc từ Elasticsearch): độ trễ đồng bộ (vài trăm mili giây tới vài giây) làm họ thấy giá cũ. Các lựa chọn:

1. **Đọc trang chi tiết và danh sách quản trị từ database** cho chính người bán đó; Elasticsearch phục vụ tìm kiếm của khách. Đơn giản nhất nếu danh sách quản trị không cần tìm toàn văn.
2. **Hợp nhất ở client**: sau khi lưu, giao diện giữ bản vừa sửa và hiển thị đè lên kết quả tìm kiếm cho tới khi kết quả có version ≥ version vừa lưu.
3. **Chờ có giới hạn**: API lưu trả về `version`; trang danh sách gửi kèm `min_version` của sản phẩm vừa sửa; search-api thấy document có version thấp hơn thì chờ ngắn (poll vài lần, tối đa 2 giây) hoặc đánh dấu "đang cập nhật".
4. **Không** ghi đồng bộ sang Elasticsearch trong request lưu (quay lại dual write), và không dùng `refresh=wait_for` ở indexer cho mọi thay đổi (giảm thông lượng).

### 3.9 Đo độ trễ và đối soát

- **Độ trễ đầu cuối**: sự kiện mang `committed_at`; indexer ghi kèm `indexed_at`; metric `indexed_at − committed_at` (cộng thời gian refresh) theo phân vị. Thành phần: relay/CDC, lag Kafka, thời gian bulk, refresh.
- **Lag Kafka** của consumer group indexer theo thời gian (bài [Vận hành Kafka](kafka-operations-tuning)).
- **Lỗi**: item lỗi trong bulk theo loại (409 là bình thường; 400 là dữ liệu sai; 429 là quá tải), DLT.
- **Đối soát**: so số lượng theo trạng thái và danh mục; so checksum của các trường quan trọng trên mẫu ngẫu nhiên; tìm document có version thấp hơn database. Đối soát là cách duy nhất phát hiện lệch do lỗi chưa biết.

## 4. Sử dụng trong thực tế

### 4.1 Sự kiện thay đổi sản phẩm

Outbox ghi trong transaction lưu sản phẩm (bài [Outbox và CDC](kafka-outbox-cdc)); payload:

```json
{
  "eventId": "7f1c0c1e-...",
  "type": "ProductChanged",
  "productId": "SKU-1001",
  "version": 42,
  "committedAt": "2026-11-14T03:00:03.120Z",
  "state": {
    "status": "ACTIVE",
    "name": "Tai nghe Sony WH-1000XM5",
    "brandId": "B-12",
    "categoryId": "C-301",
    "minPrice": 7490000,
    "anyInStock": true
  },
  "needsRehydrate": false
}
```

Điểm quyết định:

- `version` là `products.version`, tăng trong cùng transaction với mọi thay đổi ảnh hưởng document tìm kiếm (kể cả thay đổi biến thể).
- `state` mang các trường hay đổi; `needsRehydrate: true` khi thay đổi đến từ bảng con mà payload không đủ (indexer sẽ đọc database).
- Key Kafka = `productId`; topic 12 partition; indexer chạy 12 consumer.

### 4.2 Indexer: bulk với external version

```java
import co.elastic.clients.elasticsearch._types.VersionType;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class SearchIndexer {
    private final ElasticsearchClient es;
    private final ProductDocumentBuilder builder;     // dựng document, rehydrate theo lô khi cần
    private final IndexerMetrics metrics;

    SearchIndexer(ElasticsearchClient es, ProductDocumentBuilder builder, IndexerMetrics metrics) {
        this.es = es; this.builder = builder; this.metrics = metrics;
    }

    @KafkaListener(topics = "product-changes", groupId = "search-indexer", batch = "true")
    void onBatch(List<ConsumerRecord<String, ProductChanged>> records) throws IOException {
        Map<String, ProductChanged> latest = Deduplicate.latestByProduct(records);   // trong lô, giữ version lớn nhất
        List<ProductSearchDoc> docs = builder.build(latest.values());

        BulkRequest.Builder br = new BulkRequest.Builder();
        for (ProductSearchDoc d : docs) {
            br.operations(op -> op.index(i -> i.index("products-write").id(d.sku())
                    .version(d.version()).versionType(VersionType.External)
                    .document(d)));
        }
        BulkResponse resp = es.bulk(br.build());
        handle(resp, latest);                                // ném ngoại lệ nếu còn lỗi cần thử lại
        metrics.recordLag(latest.values());                  // indexed_at − committedAt
    }
}
```

Điểm quyết định:

- **Gộp trong lô** theo sản phẩm, chỉ giữ version lớn nhất: sản phẩm bị sửa 5 lần trong một lô chỉ ghi một lần.
- Ghi qua alias `products-write` (trỏ index hiện hành); dựng lại index chỉ là đổi alias.
- Listener dạng batch: một `_bulk` mỗi lô `poll`; offset commit sau khi `handle` không ném ngoại lệ.
- Xoá mềm cũng đi qua cùng đường: document với `status: DELETED` và version mới.

### 4.3 Xử lý kết quả bulk

```java
void handle(BulkResponse resp, Map<String, ProductChanged> batch) {
    if (!resp.errors()) return;
    List<String> retry = new java.util.ArrayList<>();
    for (BulkResponseItem item : resp.items()) {
        if (item.error() == null) continue;
        switch (item.status()) {
            case 409 -> metrics.staleSkipped();                     // đã có bản mới hơn: bình thường
            case 429, 503 -> retry.add(item.id());                  // quá tải tạm thời
            case 400 -> deadLetters.publish(batch.get(item.id()),   // dữ liệu không hợp mapping
                                            item.error().type() + ": " + item.error().reason());
            default -> retry.add(item.id());
        }
    }
    if (!retry.isEmpty()) throw new RetryableIndexingException(retry);   // error handler Kafka thử lại có backoff
}
```

Điểm quyết định: 409 được đếm nhưng không là lỗi; 400 đi DLT kèm lý do (không thử lại vô ích, không chặn partition); 429/503 ném lỗi để error handler của Spring Kafka thử lại cả lô với backoff (lô gửi lại chỉ còn các id lỗi nếu tách được, hoặc cả lô: external version làm phần đã ghi thành 409 vô hại). Tỉ lệ 409 tăng đột biến sau khi phát lại hay dựng lại là bình thường; tăng âm ỉ là dấu hiệu có nguồn ghi thứ hai cạnh tranh.

### 4.4 Xoá mềm và dọn dẹp

```java
// Khi sản phẩm bị xoá ở database: sự kiện ProductDeleted với version mới
ProductSearchDoc tombstone = ProductSearchDoc.deleted(event.productId(), event.version());   // status = DELETED
```

Mọi truy vấn của khách có `filter: {term: {status: "ACTIVE"}}` (đặt trong search template, bài [Tìm kiếm sản phẩm](elasticsearch-product-search)). Job dọn hằng ngày:

```http
POST /products/_delete_by_query?conflicts=proceed&requests_per_second=500
{ "query": { "bool": { "filter": [
    { "term":  { "status": "DELETED" } },
    { "range": { "deleted_at": { "lte": "now-7d/d" } } } ] } } }
```

Điểm quyết định: 7 ngày dài hơn retention của DLT và cửa sổ phát lại tối đa của Kafka mà đội cho phép; sau 7 ngày, một sự kiện cũ hơn tới muộn (gần như không thể) mới có cơ hội làm sống lại document. Đối soát (mục 4.7) bắt nốt trường hợp đó.

### 4.5 Quy trình dựng lại

Script dựng lại của ShopNow (rút gọn), chạy như một job có tham số:

```java
void rebuild(String newIndex) throws Exception {
    Map<TopicPartition, Long> p0 = kafkaAdmin.currentEndOffsets("product-changes");        // bước 1
    indexAdmin.createFromTemplate(newIndex, Map.of("refresh_interval", "-1", "number_of_replicas", 0));
    rebuildConsumer.start("search-indexer-rebuild", p0, newIndex);                          // bước 4, chạy song song

    try (var cursor = productReadRepo.streamAllOrderedById(5_000)) {                        // bước 3, bản sao đọc
        cursor.forEachBatch(batch -> bulkWithExternalVersion(newIndex, builder.build(batch)));
    }
    awaitLagBelow("search-indexer-rebuild", Duration.ofSeconds(5));
    indexAdmin.update(newIndex, Map.of("refresh_interval", "1s", "number_of_replicas", 1));
    awaitGreen(newIndex);
    reconcile(newIndex);                                                                    // đếm và mẫu checksum
    aliasAdmin.swap("products", newIndex);                                                  // đọc
    aliasAdmin.swap("products-write", newIndex);                                            // ghi
}
```

Điểm quyết định:

- Consumer rebuild **bắt đầu trước** snapshot (đọc từ `P0`), để không có khoảng hở.
- Snapshot đọc theo khoá chính tăng dần, lô 5.000, trên bản sao đọc: không tải database chính; mỗi dòng mang version của nó.
- Sau khi hoán đổi `products-write`, consumer chính (`search-indexer`) ghi vào index mới; consumer rebuild dừng khi lag của consumer chính về 0. Trong khoảng ngắn cả hai ghi cùng index: external version giữ đúng.
- Quay lại: hoán đổi alias về index cũ; index cũ vẫn được consumer chính ghi cho tới lúc hoán đổi `products-write`, nên sau khi quay lại cần chạy bù từ thời điểm hoán đổi (giữ offset ghi nhận lúc đó).

### 4.6 Đọc ngay sau ghi cho người bán

Trang "Sản phẩm của tôi" của người bán dùng Elasticsearch để tìm và lọc. Cách ShopNow làm:

1. API lưu sản phẩm trả về `{ sku, version }`.
2. Giao diện giữ danh sách `recentlySaved` (sku → version, sản phẩm đầy đủ) trong 30 giây.
3. Khi tải danh sách, gửi `recent=SKU-1:42` cho search-api; search-api lấy kết quả từ Elasticsearch, với sku nằm trong `recent` mà document có `_version` < 42, thay bằng bản từ database (đọc theo id, rẻ) và đánh dấu "đang cập nhật tìm kiếm".
4. Sau 30 giây hoặc khi thấy version đủ, giao diện xoá khỏi `recentlySaved`.

Điểm quyết định: không làm chậm đường lưu, không ép refresh; chỉ những sản phẩm chính người đó vừa sửa được hợp nhất, phần còn lại là kết quả tìm kiếm bình thường. Lấy `_version` trong kết quả bằng `"version": true` trong request search.

### 4.7 Job đối soát

Chạy mỗi đêm và sau mỗi lần dựng lại:

1. **Đếm**: `SELECT status, count(*) FROM products GROUP BY status` so với aggregation `terms` theo `status` trên Elasticsearch (index một shard hoặc `composite` để chính xác).
2. **Phiên bản**: lấy mẫu ngẫu nhiên 10.000 sản phẩm từ database (id, version); `_mget` từ Elasticsearch với `stored_fields` tối thiểu và `version: true`; liệt kê sản phẩm có version ES < version DB quá 10 phút (không phải độ trễ bình thường).
3. **Giá trị**: trên cùng mẫu, so `min_price`, `status`, `any_in_stock`.
4. **Thừa**: sản phẩm `ACTIVE` trên Elasticsearch mà database không có hoặc đã xoá (dò bằng `composite` trên `sku` theo trang, đối chiếu tập id).
5. Kết quả: metric số lệch theo loại; lệch được đưa vào hàng sửa (gửi lại sự kiện `needsRehydrate` cho id đó).

Từ khi chạy đối soát, tỉ lệ lệch 0,1% ở mục 1.1 được phát hiện và sửa trong ngày; nguyên nhân gốc tìm ra là một job SQL thủ công cập nhật giá mà không tăng `version` (đã được chặn bằng trigger).

### 4.8 Giám sát luồng đồng bộ

| Chỉ số | Nguồn | Cảnh báo |
|---|---|---|
| Độ trễ đầu cuối p99 | `indexed_at − committedAt` | > 10 giây trong 5 phút |
| Lag consumer `search-indexer` theo thời gian | Exporter lag Kafka | > 30 giây |
| Item lỗi 400 | Indexer | > 0 (phiếu xử lý) |
| 429 từ Elasticsearch | Indexer | Tăng kéo dài |
| Tỉ lệ 409 | Indexer | Tăng âm ỉ ngoài giờ dựng lại |
| Số lệch đối soát | Job đêm | > 0 với giá và trạng thái |
| Relay outbox / CDC | Bài Outbox và CDC | WAL bị giữ, task lỗi |

### 4.9 Rehydrate theo lô bằng một truy vấn

Khi lô có sự kiện `needsRehydrate` (thay đổi biến thể, đổi danh mục, cập nhật điểm đánh giá), indexer dựng document đầy đủ bằng **một** truy vấn cho cả lô thay vì một truy vấn mỗi sản phẩm:

```sql
SELECT p.sku, p.version, p.status, p.name, p.list_price,
       b.id AS brand_id, b.name AS brand_name,
       c.path AS category_path, c.name AS category_name,
       r.avg_rating, r.rating_count,
       COALESCE(json_agg(json_build_object(
           'variant_sku', v.sku, 'color', v.color, 'size', v.size,
           'price', v.price, 'in_stock', v.stock > 0) ORDER BY v.sku)
         FILTER (WHERE v.sku IS NOT NULL), '[]') AS variants
  FROM products p
  JOIN brands b      ON b.id = p.brand_id
  JOIN categories c  ON c.id = p.category_id
  LEFT JOIN review_summary r ON r.product_sku = p.sku
  LEFT JOIN product_variants v ON v.product_sku = p.sku AND v.deleted = false
 WHERE p.sku = ANY(:skus)
 GROUP BY p.sku, b.id, c.id, r.product_sku;
```

Điểm quyết định:

- Đọc trên **bản sao đọc** để không tải database chính. Rủi ro: bản sao trễ hơn sự kiện vài trăm mili giây, đọc ra version **thấp hơn** version trong sự kiện. Indexer so `p.version` với `version` của sự kiện; thấp hơn thì đợi ngắn và đọc lại (hoặc đọc từ primary cho riêng sản phẩm đó). Không ghi document với version thấp hơn sự kiện đã thấy.
- Version ghi vào Elasticsearch là `p.version` đọc được (không phải version của sự kiện): document phản ánh đúng trạng thái đã đọc, và external version vẫn chặn được ghi ngược.
- Lô 500 sku cho một truy vấn khoảng 30–60 ms trên dữ liệu ShopNow; chỉ mục trên các khoá ngoại là bắt buộc.

### 4.10 Ưu tiên thay đổi quan trọng hơn fan-out

Đổi tên một thương hiệu sinh 40.000 sự kiện `needsRehydrate` cùng lúc. Nếu chúng nằm chung topic với thay đổi giá, một đợt đổi giá trong flash sale phải xếp hàng sau 40.000 lần rehydrate, độ trễ giá lên vài phút. ShopNow tách:

| Topic | Nội dung | Consumer | Ưu tiên |
|---|---|---|---|
| `product-changes` | Thay đổi của chính sản phẩm (giá, tồn kho, trạng thái, tên) | `search-indexer`, 12 consumer | Cao: SLO 5 giây |
| `product-reindex-requests` | Yêu cầu dựng lại do bảng liên quan đổi (thương hiệu, danh mục, đánh giá) | `search-reindexer`, 4 consumer, giới hạn 500 sản phẩm/giây | Thấp: SLO 30 phút |

Cả hai ghi cùng index với external version: một sản phẩm vừa đổi giá (v43) rồi được rehydrate muộn từ hàng ưu tiên thấp sẽ đọc lại database (v43 hoặc mới hơn), không bao giờ ghi ngược. Dịch vụ phát `product-reindex-requests` khử trùng theo sku trong cửa sổ vài giây (một sản phẩm bị ảnh hưởng bởi ba thay đổi liền nhau chỉ cần dựng lại một lần).

Kiểm chứng: chạy thử đổi tên thương hiệu lớn trên staging trong lúc phát tải đổi giá đều; độ trễ p99 của `product-changes` không đổi, lag của `search-reindexer` tăng rồi giảm dần trong khoảng 80 giây. Cách làm này cũng là đường lùi khi Elasticsearch quá tải: tạm dừng `search-reindexer` trước, giữ nguyên luồng giá.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dual write làm Elasticsearch thành phụ thuộc đồng bộ

- **Triệu chứng:** Elasticsearch chậm, API lưu sản phẩm lỗi 5xx; người bán không lưu được.
- **Nguyên nhân gốc:** ghi Elasticsearch trong request lưu.
- **Khắc phục ngay:** bọc lời gọi ES bằng timeout và bỏ qua lỗi (tạm), ghi vào hàng sửa.
- **Phòng ngừa:** outbox hoặc CDC qua Kafka; đường ghi chính chỉ phụ thuộc database.

### 5.2 Giá cũ đè giá mới

- **Triệu chứng:** đối soát thấy giá trên ES khác database cho sản phẩm vừa đổi giá nhiều lần liên tiếp.
- **Nguyên nhân gốc:** indexer retry lô cũ sau khi lô mới đã ghi; không dùng external version.
- **Khắc phục ngay:** rehydrate các sản phẩm lệch.
- **Phòng ngừa:** `version_type=external` với version tăng đơn điệu từ database.

### 5.3 Sản phẩm đã xoá sống lại

- **Triệu chứng:** sản phẩm người bán đã xoá xuất hiện lại trong tìm kiếm vài phút sau.
- **Nguyên nhân gốc:** xoá cứng; sau `gc_deletes` (60 giây), một lượt index cũ hơn từ hàng thử lại được nhận.
- **Khắc phục ngay:** xoá lại với version mới.
- **Phòng ngừa:** xoá mềm với version, dọn sau N ngày; đối soát tìm document thừa.

### 5.4 Mất thay đổi khi dựng lại

- **Triệu chứng:** sau khi hoán đổi alias sang index mới, khoảng 3.000 sản phẩm có giá cũ.
- **Nguyên nhân gốc:** snapshot từ database rồi hoán đổi, không có luồng bắt kịp từ trước khi snapshot bắt đầu.
- **Khắc phục ngay:** chạy consumer từ offset trước thời điểm dựng (nếu còn trong retention) với external version.
- **Phòng ngừa:** ghi nhận `P0` trước, consumer rebuild chạy song song, đối soát trước khi hoán đổi.

### 5.5 Thay đổi bằng SQL thủ công không tới Elasticsearch

- **Triệu chứng:** đội vận hành sửa giá hàng loạt bằng SQL; trang tìm kiếm vẫn giá cũ nhiều ngày.
- **Nguyên nhân gốc:** outbox chỉ được ghi bởi ứng dụng; SQL trực tiếp không sinh sự kiện, và không tăng `version`.
- **Khắc phục ngay:** phát sự kiện `needsRehydrate` cho các id bị ảnh hưởng.
- **Phòng ngừa:** CDC trên bảng (bắt mọi thay đổi), hoặc trigger tăng `version` và ghi outbox; quy trình sửa dữ liệu qua công cụ có phát sự kiện; đối soát.

:::pitfall Dùng `updated_at` từ đồng hồ của nhiều máy làm external version
Hai instance ứng dụng có đồng hồ lệch 300 ms: cập nhật sau (trên máy chậm) có `updated_at` nhỏ hơn cập nhật trước, và bị Elasticsearch từ chối như "cũ". Version phải đến từ một nguồn đơn điệu duy nhất cho mỗi thực thể: cột version tăng trong transaction, hoặc LSN của database.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách đồng bộ | Không mất | Không ngược | Xoá | Độ trễ | Vận hành |
|---|---|---|---|---|---|
| Dual write | Không | Không | Có | Thấp | Đơn giản, ràng buộc ES vào đường ghi |
| Ghi sau commit | Không | Không | Có | Thấp | Đơn giản |
| Batch theo `updated_at` | Gần như (trừ xoá, đồng hồ) | Có nếu ghi đè toàn bộ | Không bắt được | Chu kỳ batch | Đơn giản |
| Outbox → Kafka → indexer + external version | Có | Có | Xoá mềm | Giây | Trung bình |
| CDC → Kafka → indexer + external version | Có, kể cả SQL trực tiếp | Có | Có (sự kiện xoá) | Giây | Cao hơn (Connect, slot) |
| Logstash JDBC / connector có sẵn | Tuỳ cấu hình | Tuỳ | Hạn chế | Chu kỳ | Thấp, kém linh hoạt |

| Nội dung sự kiện | Ưu điểm | Nhược điểm |
|---|---|---|
| Đủ trạng thái | Indexer không phụ thuộc database | Cần version, sự kiện lớn hơn |
| Chỉ báo (rehydrate) | Luôn bản mới nhất, thứ tự ít quan trọng | Tải database, bản sao đọc có thể trễ |
| Kết hợp | Cân bằng | Phức tạp hơn |

## 7. Vận hành production

- **SLO đồng bộ**: độ trễ đầu cuối p99 (ShopNow: 5 giây cho giá và trạng thái), tỉ lệ lệch đối soát bằng 0 cho giá và trạng thái.
- **Runbook**:
  - Elasticsearch quá tải: indexer tự lùi (429), lag tăng; ưu tiên thay đổi giá và trạng thái (topic hoặc hàng đợi ưu tiên) hơn fan-out.
  - Indexer lỗi dữ liệu: DLT có lý do; sửa mapping hoặc dữ liệu nguồn, phát lại DLT.
  - Lệch phát hiện qua đối soát: rehydrate theo id; tìm nguyên nhân gốc (nguồn ghi không phát sự kiện).
  - Dựng lại: job có tham số, có bước bắt kịp, đối soát, hoán đổi alias, quay lại.
- **Phiên bản**: mọi đường thay đổi dữ liệu ở database tăng `version` (trigger là chốt chặn cuối); review bất kỳ đường ghi mới nào vào bảng nguồn.
- **Retention Kafka** của topic thay đổi dài hơn thời gian dựng lại tối đa cộng thời gian điều tra (ShopNow: 7 ngày), để luôn phát lại được.
- **Snapshot Elasticsearch** định kỳ cho khôi phục nhanh, nhưng nguồn khôi phục chuẩn vẫn là dựng lại từ database.

## 8. Góc phỏng vấn

:::interview "Đồng bộ dữ liệu từ database sang Elasticsearch: dual write, CDC hay outbox?"
Dual write (lưu DB rồi gọi ES) sai vì không có transaction chung: pod chết giữa chừng thì mất thay đổi, ES lỗi thì hoặc lệch hoặc làm hỏng đường ghi chính, hai request gần nhau có thể ghi ES sai thứ tự, SQL trực tiếp bị bỏ sót. Cách đúng: thay đổi đã commit đi qua hàng đợi bền có thứ tự theo khoá (Kafka, key = id thực thể), từ outbox ghi cùng transaction hoặc CDC đọc WAL bằng Debezium (bắt cả SQL trực tiếp); indexer đọc theo lô, gộp theo id, ghi `_bulk` với `version_type=external` dùng version tăng đơn điệu từ database, coi 409 là bình thường, lỗi dữ liệu vào DLT, commit offset sau khi bulk thành công. Xoá bằng xoá mềm có version vì `gc_deletes` chỉ giữ phiên bản đã xoá 60 giây. Kèm đo độ trễ đầu cuối và đối soát định kỳ.
:::

:::interview "Đảm bảo thứ tự và nhất quán khi đồng bộ sang Elasticsearch; dựng lại index không gián đoạn."
Thứ tự theo partition của Kafka không đủ vì retry, phát lại, nhiều nguồn ghi có thể đưa bản cũ tới sau; external version biến mọi lần giao lặp hay ngược thành vô hại: Elasticsearch chỉ nhận version lớn hơn. Version phải đơn điệu cho mỗi thực thể (cột version tăng trong transaction, kể cả khi bảng con đổi, hoặc LSN), không dùng `updated_at` từ nhiều đồng hồ. Dựng lại: ghi nhận offset P0, tạo index mới, consumer rebuild đọc từ P0 ghi vào index mới, đồng thời snapshot toàn bộ từ bản sao đọc với version từng dòng; trùng lặp giữa hai nguồn được version giải quyết; lag về 0 thì bật refresh và replica, đối soát, hoán đổi alias đọc và ghi nguyên tử, giữ index cũ để quay lại. Đọc ngay sau ghi xử lý bằng hợp nhất với bản từ database cho thực thể vừa sửa.
:::

## Key takeaways

- Elasticsearch là bản sao; nguồn sự thật là database, và index phải dựng lại được từ đó bất cứ lúc nào.
- Đồng bộ đúng = hàng đợi bền có thứ tự theo khoá (outbox hoặc CDC qua Kafka) + luật "chỉ nhận version mới hơn" (`version_type=external`).
- Version phải đơn điệu cho mỗi thực thể; 409 là bình thường; lỗi dữ liệu vào DLT.
- Xoá mềm có version, vì phiên bản của document xoá cứng chỉ được giữ 60 giây (`gc_deletes`).
- Dựng lại: ghi nhận offset trước, consumer bắt kịp song song với snapshot, đối soát, hoán đổi alias; luôn đo độ trễ đầu cuối và đối soát định kỳ.
