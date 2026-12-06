---
id: art-kafka-storage-retention
slug: kafka-storage-retention
title: "Kafka lưu dữ liệu thế nào: segment, retention, log compaction, vì sao nhanh"
summary: "Bên trong một partition: segment, file index, retention theo thời gian và dung lượng, log compaction và tombstone, vì sao Kafka đạt thông lượng cao (ghi tuần tự, page cache, zero-copy), và các sự cố đĩa thường gặp."
topic: kafka
subtopic: "Core"
level: intermediate
readTimeMin: 28
tags: [kafka, segment, retention, log-compaction, tombstone, page-cache, zero-copy]
updatedAt: 2026-11-27
relatedQuestions: [q-kafka-17, q-kafka-18]
relatedArticles: [kafka-fundamentals, kafka-offset-commit, kafka-producer-reliability, kafka-replication-isr, kafka-operations-tuning, kafka-production-incidents, kafka-record-anatomy, kafka-streams-basics]
---

Kafka thường được mô tả bằng một câu "log chỉ ghi thêm", nhưng câu đó không trả lời được những câu hỏi gặp ở production: vì sao topic đặt retention 7 ngày mà dữ liệu 3 tuần trước vẫn còn, vì sao consumer quay lại sau kỳ nghỉ lễ thì mất dữ liệu mà không báo lỗi, vì sao topic compact vẫn giữ nhiều bản của một key, vì sao broker tắt khi đĩa đầy thay vì chỉ từ chối ghi. Bài này mở thư mục dữ liệu của broker ra xem, theo dõi một record từ lúc ghi tới lúc bị xoá, và giải thích vì sao thiết kế đơn giản đó lại nhanh đến vậy.

## 1. Tổng quan: lưu trữ của Kafka là gì và tại sao cần hiểu

Mục này trả lời: dữ liệu nằm ở đâu trên đĩa, sống bao lâu, và những quyết định cấu hình nào phụ thuộc vào việc hiểu điều đó.

### 1.1 Vấn đề cần giải quyết

Các tình huống ở **ShopNow**:

- `analytics` dừng 9 ngày để nâng cấp; chạy lại thì thiếu 2 ngày dữ liệu, log chỉ có một dòng cảnh báo về offset nằm ngoài khoảng.
- Đội pháp chế yêu cầu dữ liệu khách hàng bị xoá sau tối đa 30 ngày; topic `customer-events` ít dữ liệu, kiểm tra thấy record từ 50 ngày trước vẫn còn.
- `catalog-service` cần mỗi pod khởi động có sẵn bảng giá hiện tại của 2 triệu sản phẩm mà không gọi database; đội muốn dùng Kafka làm nguồn.
- Một broker đầy đĩa lúc 3 giờ sáng và tự tắt, kéo theo một loạt partition mất replica.

### 1.2 Lưu trữ của Kafka là gì

Mỗi partition là một **thư mục** trên đĩa của broker. Trong thư mục là chuỗi các **segment**: mỗi segment là một file `.log` chứa record nối tiếp nhau, kèm hai file chỉ mục nhỏ. Chỉ segment cuối cùng (**active segment**) nhận ghi. Khi segment đủ lớn hoặc đủ già, nó được đóng lại và segment mới được mở. Việc dọn dữ liệu theo cấu hình topic làm trên **cả segment**, theo một trong hai chính sách: bỏ nguyên segment quá hạn hoặc vượt dung lượng (`delete`), hoặc viết lại segment, chỉ giữ bản mới nhất mỗi key (`compact`).

Hình dung một cuốn sổ cái đóng thành nhiều tập. Bạn chỉ viết vào tập cuối; viết đầy thì đóng tập, mở tập mới. Mỗi tập có một trang mục lục ở đầu ghi "dòng số 1.000 ở trang 12". Dọn dẹp thì vứt nguyên tập cũ nhất (delete), hoặc chép lại các tập cũ, chỉ giữ dòng mới nhất cho mỗi khách (compact). Không bao giờ sửa hay xoá một dòng riêng lẻ giữa tập.

### 1.3 Dùng để làm gì

- **Định retention theo nghiệp vụ**: sự kiện thanh toán 30 ngày, clickstream 3 ngày, log ứng dụng theo dung lượng.
- **Topic dạng bảng (compacted)**: trạng thái mới nhất theo key (giá sản phẩm, hồ sơ khách, cấu hình), dùng để dựng cache hoặc đồng bộ dữ liệu; chính `__consumer_offsets` là topic compact.
- **Lập kế hoạch dung lượng đĩa**, chọn phần cứng, chọn lưu trữ phân tầng (tiered storage).
- **Điều tra sự cố**: đọc trực tiếp segment, hiểu vì sao dữ liệu còn hay mất.

### 1.4 Khi nào cần đào sâu

Phần lớn lập trình viên chỉ cần biết retention của topic mình dùng. Cần hiểu sâu khi: bạn sở hữu cấu hình topic, có yêu cầu pháp lý về thời gian lưu hoặc xoá, dùng topic compact làm nguồn trạng thái, vận hành cluster, hoặc phỏng vấn ở mức Middle trở lên (câu "vì sao Kafka nhanh" rất phổ biến).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: cấu trúc thư mục và segment; ghi và cuộn segment; đọc bằng chỉ mục; retention xoá; log compaction và tombstone; vì sao Kafka nhanh; lưu trữ phân tầng.
- **Mục 4**: xem dữ liệu trên đĩa, đặt retention theo topic, topic compact cho giá sản phẩm, dựng cache từ topic compact, ước lượng dung lượng, theo dõi đĩa, lưu trữ phân tầng.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định |
|---|---|---|
| **Segment** | Một file `.log` của partition, kèm chỉ mục | `segment.bytes` 1 GB, `segment.ms` 7 ngày |
| **Active segment** | Segment đang nhận ghi; không bị compact, và retention theo thời gian chỉ xoá khi mọi record trong nó đã quá hạn | — |
| **Base offset** | Offset đầu tiên của segment, cũng là tên file | `00000000000000881203.log` |
| **Offset index** | Chỉ mục thưa offset → vị trí byte | Một mục mỗi ~4 KB (`index.interval.bytes`) |
| **Time index** | Chỉ mục thưa timestamp → offset | Dùng cho tìm theo thời gian |
| **`retention.ms`** | Giữ segment tới khi record mới nhất trong nó cũ hơn mức này | 604.800.000 (7 ngày) |
| **`retention.bytes`** | Giới hạn dung lượng mỗi partition | -1 (không giới hạn) |
| **`cleanup.policy`** | `delete`, `compact`, hoặc `compact,delete` | `delete` |
| **Tombstone** | Record có value null, đánh dấu xoá key trong topic compact | Giữ `delete.retention.ms` (1 ngày) |
| **Log cleaner** | Thread nền thực hiện compaction | `log.cleaner.threads` 1 |
| **Page cache** | Bộ nhớ đệm file của hệ điều hành | Kafka dựa vào nó thay vì cache trong JVM |

**Mô hình tư duy:** Kafka không bao giờ sửa dữ liệu tại chỗ. Mọi thao tác là **nối thêm** (ghi), **đọc tuần tự** (consumer, follower), hoặc **thay cả file** (xoá segment, compaction viết segment mới). Từ đó suy ra cả ưu điểm (nhanh, đơn giản, đọc lại được) lẫn giới hạn (không xoá được một record riêng lẻ; xoá chỉ xảy ra theo segment).

## 3. Cơ chế hoạt động

Mục này đi theo vòng đời của dữ liệu trong một partition: được ghi, được tìm, bị xoá hoặc bị nén; rồi giải thích vì sao cách làm đó nhanh.

### 3.1 Cấu trúc thư mục của một partition

Trên broker, `log.dirs=/var/lib/kafka/data` chứa mỗi partition một thư mục `<topic>-<partition>`:

```text
/var/lib/kafka/data/order-events-3/
  00000000000000000000.log        # segment cũ nhất: record offset 0 .. 880.411
  00000000000000000000.index      # offset index
  00000000000000000000.timeindex  # time index
  00000000000000880412.log        # segment kế tiếp
  00000000000000880412.index
  00000000000000880412.timeindex
  00000000000000880412.snapshot   # trạng thái producer (PID, sequence) cho idempotence
  00000000000001761090.log        # active segment
  ...
  leader-epoch-checkpoint         # lịch sử leader epoch (bài Replication và ISR)
  partition.metadata              # topic id
```

Trong file `.log`, dữ liệu được lưu theo **record batch**: đúng batch mà producer đã gửi (kể cả đã nén), kèm header batch (base offset, số record, CRC, producer id, sequence, timestamp lớn nhất). Broker không giải nén hay sắp xếp lại; nó gán offset và nối nguyên batch.

### 3.2 Ghi và cuộn segment

Khi leader nhận một batch:

1. Kiểm tra batch (CRC, kích thước ≤ `max.message.bytes`, sequence nếu idempotent, có key nếu topic compact).
2. Gán offset cho các record trong batch.
3. Nối batch vào cuối active segment (ghi vào page cache, hệ điều hành tự đẩy xuống đĩa sau).
4. Nếu số byte đã ghi từ mục index gần nhất vượt `index.interval.bytes` (4 KB), thêm một mục vào offset index và time index.
5. **Cuộn segment** khi một trong các điều kiện thoả: active segment vượt `segment.bytes` (1 GB); hoặc tuổi của segment (tính từ record đầu tiên) vượt `segment.ms` (7 ngày); hoặc chỉ mục đầy (`segment.index.bytes` 10 MB). Segment cũ được đóng, chỉ mục được cắt gọn, segment mới mang tên là offset kế tiếp. Các điều kiện này được xét **khi có batch mới** ghi vào, nên với topic không ai ghi, `segment.ms` không tự cuộn segment.

Hệ quả thực tế: topic ít dữ liệu nhưng **vẫn ghi đều** (vài MB mỗi tuần) có thể giữ cùng một active segment tới 7 ngày. Khi segment còn nhận record mới, retention chưa xoá nó, nên các record cũ bên trong vẫn còn dù đã quá `retention.ms`. Đó là lý do dữ liệu sống lâu hơn `retention.ms` (mục 5.3).

### 3.3 Đọc: tìm offset bằng chỉ mục

Consumer hoặc follower gửi `Fetch` với offset bắt đầu. Broker:

1. Tìm segment chứa offset: các segment được giữ trong một cấu trúc sắp xếp theo base offset; lấy segment có base offset lớn nhất ≤ offset cần.
2. Tìm kiếm nhị phân trong offset index của segment đó: được vị trí byte gần nhất trước offset cần.
3. Quét tuần tự từ vị trí đó tới batch chứa offset cần (tối đa ~4 KB).
4. Gửi dữ liệu từ vị trí đó, tối đa `max.partition.fetch.bytes`, nguyên dạng batch (vẫn nén).

Tìm theo thời gian (`offsetsForTimes`, reset `--to-datetime`, `seekToTimestamp`) dùng time index để ra offset trước, rồi làm như trên.

Hệ quả thực tế: đọc ở bất kỳ offset nào đều rẻ, vì chỉ mục nhỏ (thường nằm trọn trong bộ nhớ) và phần còn lại là đọc tuần tự. Consumer đọc lại dữ liệu cũ (không còn trong page cache) thì phải đọc từ đĩa, có thể làm chậm broker cho mọi người (mục 3.6).

### 3.4 Retention: xoá theo segment

Một thread nền chạy mỗi `log.retention.check.interval.ms` (5 phút) với chính sách `delete`:

1. Duyệt segment của từng partition từ cũ tới mới; chỉ xoá được một đoạn **liên tục từ đầu log**.
2. **Theo thời gian**: segment có timestamp **lớn nhất** trong nó cũ hơn `retention.ms` thì đủ điều kiện xoá. Timestamp lấy theo `message.timestamp.type` (mặc định `CreateTime`, do producer đặt). Active segment cũng được xét: nếu cả record mới nhất của nó đã quá hạn, broker cuộn sang segment mới rồi xoá segment cũ.
3. **Theo dung lượng**: khi partition vượt `retention.bytes`, broker xoá segment cũ nhất **nếu phần còn lại vẫn không nhỏ hơn ngưỡng**. Vì vậy partition không bị cắt xuống dưới ngưỡng, mà thường giữ từ `retention.bytes` tới khoảng `retention.bytes` + `segment.bytes`. Nếu chỉ có một active segment, dù nó đã vượt ngưỡng nhiều lần, nó vẫn chưa bị xoá theo dung lượng.
4. Segment bị xoá được đổi tên thêm hậu tố `.deleted`, xoá thật sau `file.delete.delay.ms` (1 phút).
5. **Log-start offset** của partition tăng lên base offset của segment cũ nhất còn lại.

Sơ đồ dưới đi qua vòng đời ghi, cuộn và xoá của một partition:

```flow
title: Ghi nối vào active segment, cuộn segment, xoá segment hết hạn
actors: order-service, Active segment, Segment đã đóng, Retention thread
order-service -> Active segment: batch offset 1.761.090 đến 1.761.140 | Nối vào cuối file, ghi vào page cache.
Active segment -> Active segment: thêm mục index mỗi khoảng 4 KB
Active segment -> Active segment: vượt 1 GB: đóng file, mở 00000000000001789002.log | Segment cũ thành segment đã đóng, có thể bị xoá.
Retention thread -> Segment đã đóng: kiểm tra mỗi 5 phút: timestamp lớn nhất của segment 000…000 là 8 ngày trước
Retention thread -> Segment đã đóng: đánh dấu .deleted, xoá file sau 1 phút | Cả segment biến mất, không xoá từng record.
Retention thread -> Retention thread: log-start offset = 880.412 | Record cũ nhất còn đọc được giờ là 880.412.
note Retention thread: consumer có committed offset 500.000 sẽ gặp OffsetOutOfRange và nhảy theo auto.offset.reset
```

Hệ quả thực tế: (a) với retention theo thời gian, dữ liệu sống **ít nhất** `retention.ms` (trừ khi `retention.bytes` cắt trước) và **tối đa** khoảng `retention.ms + segment.ms` cộng thời gian kiểm tra. Mức tối đa xảy ra ở topic ghi thưa mà đều. Nếu topic **ngừng ghi** quá `retention.ms`, cả active segment bị cuộn rồi xoá, partition có thể rỗng (các hành vi ở mục này đã đo trên Kafka 4.1.1); (b) timestamp do producer đặt quyết định việc xoá: một producer có đồng hồ lệch về tương lai giữ segment không bị xoá; lệch về quá khứ làm dữ liệu bị xoá sớm. Kafka 3.6 thêm `log.message.timestamp.before.max.ms` và `log.message.timestamp.after.max.ms` để từ chối record có timestamp quá lệch.

### 3.5 Log compaction và tombstone

Với `cleanup.policy=compact`, mục tiêu là giữ **ít nhất bản mới nhất** của mỗi key:

1. Log được chia làm hai phần: **phần sạch** (đã compact) ở đầu, **phần bẩn** (chưa compact) phía sau, không gồm active segment.
2. Log cleaner chọn partition có tỉ lệ bẩn (`dirty / tổng`) cao nhất vượt `min.cleanable.dirty.ratio` (0,5), và record bẩn đã cũ hơn `min.compaction.lag.ms` (0). Hoặc partition có record bẩn cũ hơn `max.compaction.lag.ms` (mặc định không giới hạn), dùng khi cần đảm bảo compaction chạy trong thời hạn.
3. Cleaner đọc phần bẩn, dựng một bản đồ trong bộ nhớ `key → offset mới nhất`.
4. Cleaner viết lại các segment (cả sạch lẫn bẩn), bỏ mọi record có offset nhỏ hơn offset mới nhất của key đó. **Offset giữ nguyên**: log sau compaction có lỗ hổng offset.
5. **Tombstone** (record có key và value null) nghĩa là "xoá key". Tombstone được giữ thêm `delete.retention.ms` (1 ngày) sau khi phần chứa nó được compact, để consumer đang đọc có cơ hội thấy lệnh xoá; sau đó chính tombstone bị bỏ.
6. Segment mới thay segment cũ một cách nguyên tử.

```flow
title: Compaction giữ bản mới nhất theo key, tombstone xoá key
actors: pricing-service, product-prices, Log cleaner, catalog pod mới
pricing-service -> product-prices: SKU-1 = 199.000 (offset 10)
pricing-service -> product-prices: SKU-2 = 89.000 (offset 11)
pricing-service -> product-prices: SKU-1 = 179.000 (offset 12) | Giá mới của SKU-1.
pricing-service -> product-prices: SKU-2 = null (offset 13) | Tombstone: SKU-2 ngừng bán.
Log cleaner -> product-prices: tỉ lệ bẩn vượt 0,5: dựng bản đồ key → offset mới nhất
Log cleaner -> product-prices: viết lại segment: bỏ offset 10 và 11, giữ 12 và tombstone 13 | Offset 12 vẫn là 12: có lỗ hổng offset.
Log cleaner -> product-prices: sau delete.retention.ms (1 ngày), bỏ luôn tombstone 13
catalog pod mới -> product-prices: đọc từ đầu tới cuối khi khởi động
product-prices --> catalog pod mới: SKU-1 = 179.000 | Pod mới dựng được bảng giá hiện tại, không có SKU-2.
note catalog pod mới: pod nào dừng lâu hơn 1 ngày có thể không thấy tombstone và giữ SKU-2 cũ trong cache
```

Những đảm bảo và không đảm bảo:

- Consumer đọc từ đầu luôn thấy **ít nhất** bản mới nhất của mỗi key; có thể thấy thêm bản cũ chưa bị compact (phần bẩn, active segment).
- Thứ tự giữa các record còn lại được giữ.
- Compaction **không** chạy tức thì; không dùng nó để đảm bảo "xoá ngay".
- Topic compact **bắt buộc có key**: broker từ chối record không key.
- `cleanup.policy=compact,delete` kết hợp: compact, đồng thời xoá segment quá `retention.ms`, dùng khi chỉ cần trạng thái của các key còn hoạt động gần đây.

### 3.6 Vì sao Kafka nhanh

Năm lựa chọn thiết kế cộng dồn:

1. **Ghi tuần tự, chỉ nối thêm**: không ghi ngẫu nhiên, không cập nhật tại chỗ, không B-tree. Đĩa (kể cả HDD) ghi tuần tự nhanh hơn ghi ngẫu nhiên hàng trăm lần; SSD cũng hưởng lợi vì ít khuếch đại ghi.
2. **Dựa vào page cache của hệ điều hành** thay vì cache trong heap JVM: dữ liệu vừa ghi nằm trong page cache, consumer đọc gần đầu log (trường hợp phổ biến) được phục vụ từ bộ nhớ. Không có đối tượng Java cho mỗi record, ít áp lực GC; khởi động lại broker không mất cache (cache thuộc hệ điều hành).
3. **Zero-copy**: khi gửi dữ liệu cho consumer qua kết nối không mã hoá, broker dùng `sendfile` (Java `FileChannel.transferTo`): dữ liệu đi thẳng từ page cache ra socket, không chép qua bộ nhớ người dùng. Với TLS, dữ liệu phải được mã hoá trong tiến trình nên không dùng được zero-copy; đây là một phần lý do TLS làm tăng CPU broker đáng kể.
4. **Batching đầu cuối**: producer gom batch, broker lưu nguyên batch, consumer nhận nguyên batch. Một lần gọi mạng, một lần ghi đĩa cho hàng trăm record. Nén theo batch cũng tồn tại đầu cuối: broker không giải nén (khi `compression.type=producer`).
5. **Song song theo partition**: mỗi partition độc lập, rải trên nhiều broker và nhiều đĩa; thêm partition và broker là thêm thông lượng.

Hệ quả thực tế: broker Kafka nên có bộ nhớ dư cho page cache (heap JVM chỉ cần vài GB, phần còn lại để hệ điều hành dùng); consumer đọc lại dữ liệu rất cũ buộc broker đọc đĩa và đẩy dữ liệu nóng ra khỏi page cache, có thể làm chậm consumer khác và producer (mục 5.5).

### 3.7 Lưu trữ phân tầng

Tiered storage (KIP-405) cho phép broker chuyển segment đã đóng lên object storage (S3, GCS) và chỉ giữ phần mới trên đĩa cục bộ. Tính năng xuất hiện dạng thử nghiệm ở Kafka 3.6 và được coi là sẵn sàng production từ 3.9 (cần một plugin `RemoteStorageManager` cho nhà cung cấp lưu trữ cụ thể). Retention khi đó có hai mức: `local.retention.ms` (trên đĩa broker) và `retention.ms` (tổng, gồm cả phần từ xa). Consumer đọc dữ liệu cũ được broker lấy từ object storage, chậm hơn nhưng không giới hạn bởi đĩa broker.

Hệ quả thực tế: giữ dữ liệu nhiều tháng không còn đồng nghĩa mua đĩa lớn cho mọi broker; thời gian thay broker và cân bằng lại cũng ngắn hơn vì ít dữ liệu cục bộ phải sao chép.

## 4. Sử dụng trong thực tế

### 4.1 Xem dữ liệu trên đĩa

Kích thước từng partition trên từng broker:

```bash
kafka-log-dirs.sh --bootstrap-server kafka-1:9092 --describe --topic-list order-events \
  | tail -1 | jq '.brokers[] | {broker, parts: [.logDirs[].partitions[] | {partition, size}]}'
```

Đọc trực tiếp một segment (trên máy broker) để điều tra record hỏng hoặc kiểm tra timestamp:

```bash
kafka-dump-log.sh --files /var/lib/kafka/data/order-events-3/00000000000001761090.log \
  --print-data-log | head -20
```

```text
baseOffset: 1761090 lastOffset: 1761140 count: 51 ... producerId: 4021 ... isTransactional: false
  compresscodec: zstd crc: 1834512271 ... CreateTime: 1763020800123 ...
| offset: 1761090 CreateTime: 1763020800120 keySize: 8 valueSize: 412 ... key: ORD-5501 payload: {...}
```

Dòng `baseOffset ... count: 51` cho thấy batch nguyên vẹn từ producer; `compresscodec: zstd` xác nhận nén đầu cuối; `CreateTime` là timestamp dùng cho retention.

### 4.2 Đặt retention theo topic

Retention là quyết định nghiệp vụ cho từng topic, không để mặc định:

```bash
# Sự kiện thanh toán: 30 ngày để đối soát và phát lại
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter --entity-type topics \
  --entity-name payment-events --add-config retention.ms=2592000000

# Clickstream: giới hạn theo dung lượng mỗi partition (48 partition × 20 GB ≈ 960 GB mỗi bản sao)
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter --entity-type topics \
  --entity-name clickstream --add-config retention.ms=259200000,retention.bytes=21474836480

# Dữ liệu khách hàng: tối đa 30 ngày kể cả topic ít dữ liệu, nên cuộn segment mỗi ngày
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter --entity-type topics \
  --entity-name customer-events --add-config retention.ms=2160000000,segment.ms=86400000
```

Điểm quyết định với `customer-events`: thời gian sống tối đa ≈ `retention.ms` + `segment.ms` + chu kỳ kiểm tra. Để đảm bảo ≤ 30 ngày, đặt `retention.ms` 25 ngày và `segment.ms` 1 ngày (còn dư cho chu kỳ kiểm tra và độ trễ xoá file). Segment nhỏ hơn nghĩa là nhiều file hơn; với topic ít dữ liệu, cái giá không đáng kể.

`retention.bytes` áp dụng **cho mỗi partition**, không phải cả topic, và chưa nhân với RF. Tính dung lượng đĩa phải nhân với số partition và số bản sao.

### 4.3 Topic compact cho giá sản phẩm

`pricing-service` công bố giá hiện tại; `catalog-service` và `cart-service` cần bảng giá đầy đủ khi khởi động.

```java
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.apache.kafka.clients.admin.NewTopic;

@Bean
NewTopic productPrices() {
    return TopicBuilder.name("product-prices")
            .partitions(12).replicas(3)
            .compact()
            .config(TopicConfig.MIN_COMPACTION_LAG_MS_CONFIG, "3600000")      // giữ lịch sử ít nhất 1 giờ
            .config(TopicConfig.MAX_COMPACTION_LAG_MS_CONFIG, "86400000")     // compact trong vòng 1 ngày
            .config(TopicConfig.DELETE_RETENTION_MS_CONFIG, "604800000")      // tombstone sống 7 ngày
            .config(TopicConfig.SEGMENT_MS_CONFIG, "3600000")                 // cuộn mỗi giờ để compact được
            .config(TopicConfig.MIN_IN_SYNC_REPLICAS_CONFIG, "2")
            .build();
}
```

Gửi giá và gửi tombstone khi ngừng bán:

```java
kafkaTemplate.send("product-prices", sku, new PriceUpdated(sku, price, version));
kafkaTemplate.send("product-prices", sku, null);   // tombstone: SKU ngừng bán
```

Điểm quyết định:

- `segment.ms` 1 giờ: active segment không bao giờ được compact; segment cuộn mỗi giờ để dữ liệu sớm đủ điều kiện.
- `max.compaction.lag.ms` 1 ngày: bảo đảm compaction chạy ít nhất mỗi ngày, giới hạn số bản cũ consumer mới phải đọc.
- `delete.retention.ms` 7 ngày: consumer nào dừng tối đa 7 ngày vẫn thấy tombstone; mặc định 1 ngày quá ngắn cho các service có thể tắt qua cuối tuần dài (mục 5.4).
- Value null với `JsonSerializer` được gửi là null thật (không phải chuỗi "null"); consumer phải xử lý value null.

### 4.4 Dựng cache từ topic compact khi khởi động

Mỗi pod `catalog-service` đọc toàn bộ `product-prices` vào bộ nhớ khi khởi động, rồi tiếp tục nhận cập nhật. Mỗi pod cần **mọi** partition, nên không dùng consumer group chia việc; dùng group riêng theo pod hoặc gán partition thủ công:

```java
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;

class PriceCacheLoader {
    private final Map<String, PriceUpdated> cache = new ConcurrentHashMap<>();

    void loadAll(Map<String, Object> baseProps) {
        Map<String, Object> props = new java.util.HashMap<>(baseProps);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);   // không dùng group, không commit
        try (var consumer = new KafkaConsumer<String, PriceUpdated>(props, new StringDeserializer(),
                                                                     new PriceDeserializer())) {
            List<TopicPartition> parts = consumer.partitionsFor("product-prices").stream()
                .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            consumer.assign(parts);
            consumer.seekToBeginning(parts);
            Map<TopicPartition, Long> end = consumer.endOffsets(parts);   // mốc cần đọc tới

            while (parts.stream().anyMatch(tp -> consumer.position(tp) < end.get(tp))) {
                for (var r : consumer.poll(Duration.ofMillis(500))) {
                    if (r.value() == null) cache.remove(r.key());          // tombstone
                    else cache.merge(r.key(), r.value(),
                         (old, neu) -> neu.version() > old.version() ? neu : old);
                }
            }
        }
    }
}
```

Điểm quyết định:

- `assign` thay vì `subscribe`: không có group, không rebalance, mỗi pod đọc đủ mọi partition.
- Đọc tới `endOffsets` lấy **lúc bắt đầu**: xác định rõ "đã nạp xong", sau đó mới báo sẵn sàng (readiness probe).
- Gộp theo `version`: bản cũ chưa bị compact có thể xuất hiện sau bản mới hơn từ góc nhìn của cache nếu producer gửi lặp; giữ bản có phiên bản cao hơn.
- Phần cập nhật liên tục sau đó dùng một `@KafkaListener` với `groupId` riêng cho mỗi pod (ví dụ `catalog-${POD_NAME}`) và `auto-offset-reset: latest`, bắt đầu đúng từ `end` đã nạp (seek) để không hở.

Kafka Streams có `GlobalKTable` làm đúng việc này với kho trạng thái cục bộ; tự viết như trên hợp với bảng vài triệu dòng nằm vừa bộ nhớ.

### 4.5 Ước lượng dung lượng đĩa

```text
dung lượng mỗi broker ≈ (tốc độ ghi sau nén × retention × RF) / số broker × hệ số dư

order-events: 2.000 sự kiện/giây × 500 byte × hệ số nén 0,25 = 250 KB/giây
              × 14 ngày (1.209.600 giây) ≈ 302 GB, × RF 3 ≈ 907 GB, / 3 broker ≈ 302 GB mỗi broker
hệ số dư 1,5–2 (đột biến, segment chưa xoá, cân bằng lại) → dự trù ~600 GB cho topic này mỗi broker
```

Điểm quyết định: tính theo dữ liệu **sau nén** (đo bằng `kafka-log-dirs.sh` trên topic thật, không đoán); cộng phần dư vì xoá theo segment và vì khi một broker chết, phần dữ liệu cần sao chép lại dồn lên các broker còn lại. Đặt cảnh báo đĩa ở 70% và 85%, không đợi 95%.

### 4.6 Theo dõi đĩa và hành vi retention

Metric và kiểm tra hằng ngày:

| Cần theo dõi | Nguồn | Ngưỡng |
|---|---|---|
| Phần trăm đĩa dùng mỗi `log.dirs` | node exporter | 70% cảnh báo, 85% trang trực |
| Kích thước theo topic và partition | `kafka.log:type=Log,name=Size` | Tăng bất thường so với tuần trước |
| Log-start offset tăng đều | `kafka.log:type=Log,name=LogStartOffset` | Không tăng trong nhiều ngày ở topic `delete`: retention không chạy |
| Lag theo thời gian của consumer | exporter lag | Gần `retention.ms`: sắp mất dữ liệu |
| Log cleaner | `kafka.log:type=LogCleaner,name=max-dirty-percent`, `time-since-last-run-ms` | Cleaner chết hoặc tụt xa |

Log cleaner là một thread; nếu nó gặp lỗi (ví dụ bộ nhớ dedupe không đủ), nó dừng và topic compact phình mãi mà không có lỗi nào ở client. Theo dõi `time-since-last-run-ms` là cách duy nhất biết sớm.

### 4.7 Bật lưu trữ phân tầng cho topic lịch sử

Với cluster Kafka 3.9+ đã cài plugin lưu trữ từ xa và bật `remote.log.storage.system.enable=true` ở broker:

```bash
kafka-configs.sh --bootstrap-server kafka-1:9092 --alter --entity-type topics \
  --entity-name order-events \
  --add-config remote.storage.enable=true,local.retention.ms=172800000,retention.ms=31536000000
```

Đơn hàng được giữ 1 năm, trong đó chỉ 2 ngày gần nhất trên đĩa broker. Đội dữ liệu phát lại một năm sự kiện để dựng lại kho dữ liệu mà không cần nhân đôi đĩa cluster. Kiểm chứng: metric `RemoteCopyBytesPerSec` tăng; `kafka-log-dirs.sh` cho thấy kích thước cục bộ giảm về mức 2 ngày.

### 4.8 Cắt bỏ phần đầu log bị nhiễm dữ liệu sai

Một bản deploy lỗi của `pricing-service` ghi 40.000 bản giá sai (giá 0 đồng) vào topic `price-change-events` (chính sách `delete`) trong 6 phút. Bản sửa đã ghi lại giá đúng sau đó, nhưng mọi consumer mới hoặc đọc lại từ đầu sẽ đi qua các bản sai, và một số consumer gửi thông báo "giảm giá sốc" cho khách theo dõi sản phẩm. Đội quyết định cắt bỏ mọi record trước thời điểm bản sửa bắt đầu ghi.

Kafka cho phép dời log-start offset lên một offset cụ thể bằng `kafka-delete-records.sh`; mọi record trước offset đó không còn đọc được (segment được xoá khi nằm trọn phía trước):

```bash
# 1. Lấy offset tại thời điểm bản sửa bắt đầu ghi, cho từng partition
kafka-get-offsets.sh --bootstrap-server kafka-1:9092 --topic price-change-events --time 1763025000000

# 2. Chuẩn bị file JSON: mỗi partition một offset
cat > delete.json <<'JSON'
{"version":1,"partitions":[
  {"topic":"price-change-events","partition":0,"offset":120455},
  {"topic":"price-change-events","partition":1,"offset":118902}
]}
JSON

# 3. Thực thi (không có dry-run: kiểm tra file thật kỹ)
kafka-delete-records.sh --bootstrap-server kafka-1:9092 --offset-json-file delete.json
```

Điểm quyết định:

- Lệnh xoá **mọi** record trước offset, không chọn được record riêng lẻ; chỉ dùng khi phần bị cắt không còn giá trị (ở đây chỉ là lịch sử thay đổi giá trước sự cố, đã có bản đầy đủ trong database).
- Không có dry-run và không hoàn tác được; ShopNow bắt buộc người thứ hai duyệt file JSON, giống quy trình reset offset.
- Consumer group có committed offset nhỏ hơn mốc mới sẽ gặp offset ngoài khoảng và nhảy theo `auto.offset.reset`; với `earliest`, chúng bắt đầu đúng ở mốc mới, đó là hành vi mong muốn.
- Không dùng được cho topic compact theo cách "xoá một key": khi đó gửi tombstone.

Kiểm chứng: `kafka-get-offsets.sh --time -2` (earliest) trả về đúng các offset đã đặt; đọc thử từ đầu topic không còn thấy bản giá 0 đồng.

## 5. Bẫy thường gặp và sự cố

### 5.1 Consumer dừng lâu hơn retention

- **Triệu chứng:** `analytics` chạy lại sau 9 ngày, báo cáo thiếu dữ liệu; log consumer có `Fetch position FetchPosition{offset=...} is out of range for partition ..., resetting offset`.
- **Nguyên nhân gốc:** retention 7 ngày đã xoá segment chứa committed offset; consumer nhảy theo `auto.offset.reset`.
- **Khắc phục ngay:** nạp bù từ nguồn khác; dữ liệu trong Kafka không còn.
- **Phòng ngừa:** retention dài hơn thời gian dừng tối đa có thể (bảo trì, nghỉ lễ); cảnh báo lag theo thời gian ở mức 50% retention; `auto.offset.reset=none` cho consumer không được phép bỏ sót.

### 5.2 Gửi record không key vào topic compact

- **Triệu chứng:** sau khi một đoạn code mới gửi sự kiện "làm mới toàn bộ giá", producer báo lỗi `InvalidRecordException: Compacted topic cannot accept message without key` (hoặc lỗi tương đương tuỳ phiên bản), và nếu không xử lý future thì sự kiện biến mất.
- **Nguyên nhân gốc:** topic compact bắt buộc key; broker từ chối cả batch.
- **Khắc phục ngay:** gửi với key, hoặc chuyển sự kiện loại này sang topic `delete` riêng.
- **Phòng ngừa:** wrapper bắt buộc key; xử lý lỗi trả về từ `send`.

### 5.3 Dữ liệu sống lâu hơn retention, vi phạm yêu cầu xoá

- **Triệu chứng:** kiểm tra định kỳ thấy record 50 ngày tuổi trong topic đặt retention 30 ngày.
- **Nguyên nhân gốc:** topic ghi thưa mà đều, active segment chưa đạt 1 GB và `segment.ms` mặc định 7 ngày, record mới liên tục khiến cả segment chưa đủ cũ; hoặc producer có đồng hồ lệch về tương lai làm timestamp lớn nhất của segment trẻ mãi.
- **Khắc phục ngay:** giảm `segment.ms` để segment cuộn ở lần ghi kế tiếp; kiểm tra timestamp bằng `kafka-dump-log.sh`. Cách này không giúp với segment chứa timestamp tương lai, vì nó vẫn bị coi là còn mới; khi đó cân nhắc cắt đầu log (mục 4.8).
- **Phòng ngừa:** với yêu cầu pháp lý, tính thời gian sống tối đa = `retention.ms` + `segment.ms` + chu kỳ; giới hạn timestamp lệch bằng `log.message.timestamp.after.max.ms`; không đưa dữ liệu cá nhân thô vào event nếu không cần (mã hoá theo khoá từng khách, xoá khoá là "xoá" dữ liệu).

### 5.4 Tombstone bị bỏ trước khi consumer thấy, dữ liệu đã xoá sống lại

- **Triệu chứng:** sản phẩm ngừng bán vẫn hiện giá trong `cart-service` của một vùng triển khai vừa bật lại sau 3 ngày bảo trì.
- **Nguyên nhân gốc:** `delete.retention.ms` mặc định 1 ngày; consumer dừng 3 ngày, khi chạy lại tombstone đã bị compact mất, cache cục bộ (lưu trên đĩa của pod) giữ giá cũ mãi.
- **Khắc phục ngay:** xoá cache cục bộ, nạp lại từ đầu topic.
- **Phòng ngừa:** `delete.retention.ms` dài hơn thời gian dừng tối đa của consumer; consumer dừng quá ngưỡng đó phải nạp lại toàn bộ thay vì đọc tiếp.

### 5.5 Đĩa broker đầy

- **Triệu chứng:** broker log `No space left on device`, đánh dấu thư mục log offline và tự tắt (nếu đó là thư mục log duy nhất); các partition có leader ở đó chuyển leader, ISR co lại, có partition rơi xuống dưới `min.insync.replicas` và ngừng nhận ghi.
- **Nguyên nhân gốc:** một topic mới ghi nhiều hơn dự kiến với retention mặc định; hoặc một consumer đọc lại dữ liệu cũ không liên quan; hoặc tăng RF làm nhân đôi dữ liệu.
- **Khắc phục ngay:** giảm `retention.ms` của topic lớn nhất để giải phóng (segment xoá trong vài phút), mở rộng ổ đĩa, khởi động lại broker; không xoá file segment bằng tay khi broker đang chạy.
- **Phòng ngừa:** cảnh báo 70%/85%; `retention.bytes` cho topic có tải khó dự đoán; quota cho producer; dự trù dung lượng theo mục 4.5.

:::pitfall Dùng log compaction như một lệnh xoá ngay lập tức
Gửi tombstone không xoá dữ liệu ngay: các bản cũ còn trong phần bẩn và active segment cho tới khi cleaner chạy, và có thể còn nhiều ngày nếu tỉ lệ bẩn chưa đạt ngưỡng. Yêu cầu "xoá trong 24 giờ" cần `max.compaction.lag.ms` và `segment.ms` được đặt có chủ đích, kèm kiểm tra định kỳ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Chính sách | Giữ gì | Dùng khi | Lưu ý |
|---|---|---|---|
| `delete` | Mọi record trong cửa sổ thời gian/dung lượng | Luồng sự kiện, log | Consumer dừng quá lâu mất dữ liệu |
| `compact` | Ít nhất bản mới nhất mỗi key | Trạng thái hiện tại, cache, changelog | Bắt buộc key; không xoá tức thì |
| `compact,delete` | Bản mới nhất của key còn hoạt động trong cửa sổ | Trạng thái chỉ cần cho key gần đây | Key không cập nhật sẽ biến mất |

| Tham số | Lớn hơn | Nhỏ hơn |
|---|---|---|
| `segment.bytes` / `segment.ms` | Ít file, xoá và compact thô hơn | Nhiều file, xoá và compact kịp thời hơn |
| `retention.ms` | An toàn khi consumer dừng, tốn đĩa | Tiết kiệm đĩa, rủi ro mất dữ liệu |
| `delete.retention.ms` | Consumer dừng lâu vẫn thấy lệnh xoá | Topic gọn hơn |

Kafka không phải database: không có truy vấn theo trường, không xoá một record theo yêu cầu (trừ cách cắt log bằng `kafka-delete-records.sh` theo offset, xoá **mọi** record trước offset đó). Dữ liệu cần truy vấn hay xoá có chọn lọc nên nằm ở database, Kafka chỉ mang sự kiện.

## 7. Góc phỏng vấn

:::interview "Vì sao Kafka đạt thông lượng cao?"
Năm yếu tố: ghi tuần tự chỉ nối thêm vào segment, không cập nhật tại chỗ; dựa vào page cache của hệ điều hành thay vì cache trong heap JVM, nên consumer đọc gần đầu log được phục vụ từ bộ nhớ và ít áp lực GC; zero-copy bằng `sendfile` từ page cache ra socket (không áp dụng khi TLS); batching đầu cuối, broker lưu nguyên batch đã nén của producer và gửi nguyên batch cho consumer; song song theo partition rải trên nhiều broker và đĩa. Điểm cộng: chỉ mục thưa nên tìm offset rẻ; đọc lại dữ liệu cũ buộc đọc đĩa và có thể làm chậm cả broker.
:::

:::interview "Retention và log compaction khác nhau thế nào? Tombstone là gì?"
Retention (`cleanup.policy=delete`) xoá nguyên segment: theo thời gian khi record mới nhất trong segment cũ hơn `retention.ms`, theo dung lượng khi bỏ segment cũ nhất mà partition vẫn còn ít nhất `retention.bytes`; dữ liệu bị xoá bất kể đã đọc hay chưa. Compaction (`compact`) giữ ít nhất bản mới nhất của mỗi key bằng cách viết lại segment, offset giữ nguyên, dùng cho dữ liệu dạng trạng thái hiện tại, bắt buộc có key. Tombstone là record có value null, nghĩa là xoá key; nó được giữ thêm `delete.retention.ms` để consumer kịp thấy rồi mới bị bỏ. Điểm cộng: active segment không bị compact; retention theo thời gian chỉ cuộn rồi xoá nó khi cả segment đã quá hạn, nên topic ghi thưa mà đều giữ record lâu hơn retention; consumer dừng quá `delete.retention.ms` có thể bỏ lỡ lệnh xoá.
:::

## Key takeaways

- Partition là chuỗi segment; chỉ active segment nhận ghi và nó không bị compact; retention xoá theo nguyên segment.
- Topic ghi thưa mà đều có thể giữ record tới khoảng `retention.ms` + `segment.ms`; timestamp lệch về tương lai còn giữ lâu hơn.
- Topic compact giữ bản mới nhất theo key, bắt buộc key, không xoá tức thì; tombstone chỉ sống `delete.retention.ms`.
- Kafka nhanh nhờ ghi tuần tự, page cache, zero-copy, batching đầu cuối và song song theo partition.
- Đặt retention theo nghiệp vụ cho từng topic, dự trù đĩa theo dữ liệu sau nén nhân RF, cảnh báo đĩa sớm.
