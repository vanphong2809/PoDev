---
id: art-kafka-record-anatomy
slug: kafka-record-anatomy
title: "Một record Kafka gồm những gì: key, value, header, timestamp và record batch"
summary: "Cấu trúc một record Kafka: key, value, header, timestamp CreateTime và LogAppendTime, record batch và nén, giới hạn kích thước, record không key và value null, cách xem record trên đĩa."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 30
tags: [kafka, record, header, timestamp, record-batch, compression]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-37, q-kafka-38]
relatedArticles: [kafka-fundamentals, kafka-storage-retention]
---

Khi gửi một sự kiện lên Kafka, phần lớn lập trình viên chỉ nghĩ tới "cái JSON". Nhưng thứ thực sự nằm trong log là một **record** có năm phần: key, value, header, timestamp và offset, được gói chung với các record khác thành một **record batch** có nén và checksum. Mỗi phần có ý nghĩa riêng và gây ra một loại sự cố riêng khi dùng sai: key quyết định thứ tự, value `null` có nghĩa là "xoá", timestamp sai làm broker từ chối ghi, record quá lớn làm producer ném lỗi. Bài này mở từng phần của một record ra, với số liệu chạy thật trên Kafka 4.1.1.

## 1. Tổng quan: record là gì và vì sao cần hiểu nó

Mục này trả lời: một record gồm những gì, mỗi phần dùng để làm gì, và những sự cố nào xảy ra khi không hiểu cấu trúc này.

### 1.1 Vấn đề cần giải quyết

`order-service` của **ShopNow** gửi sự kiện đơn hàng lên topic `order-events`. Trong tháng đầu, đội gặp năm vấn đề mà không ai liên hệ chúng với nhau:

- **Sự kiện của cùng một đơn bị đảo thứ tự.** `OrderPaid` của đơn 5001 được xử lý trước `OrderPlaced`. Nguyên nhân: sự kiện gửi **không có key**, rơi vào các partition khác nhau.
- **Consumer không biết sự kiện là loại gì** nếu không parse hết JSON. Mỗi consumer phải đọc toàn bộ value chỉ để biết "đây có phải `OrderCancelled` không", trong khi thông tin này có thể nằm ở header.
- **Báo cáo theo giờ bị lệch.** Job phân tích dùng timestamp của record để gom theo giờ, nhưng một service đặt timestamp bằng giờ địa phương sai múi, và một service khác gửi lại sự kiện cũ với timestamp lúc gửi lại.
- **Ảnh sản phẩm làm producer lỗi.** Một sự kiện nhúng ảnh base64 2 MB, producer ném `RecordTooLargeException`. Code nuốt lỗi, sự kiện mất.
- **Hoá đơn tăng vì dung lượng.** Topic `order-events` ghi 30 GB mỗi ngày với JSON không nén; cùng dữ liệu đó nén zstd chỉ còn khoảng 1/20.

### 1.2 Record là gì

Một **record** (trong tài liệu cũ gọi là message) là đơn vị dữ liệu nhỏ nhất Kafka lưu trong một partition. Nó gồm:

| Phần | Kiểu | Ai đặt | Dùng để |
|---|---|---|---|
| **Key** | byte (có thể `null`) | Producer | Chọn partition, giữ thứ tự theo thực thể, nén log theo khoá |
| **Value** | byte (có thể `null`) | Producer | Nội dung sự kiện; `null` là tombstone (đánh dấu xoá) |
| **Header** | danh sách cặp (chuỗi, byte) | Producer | Metadata: loại sự kiện, trace id, phiên bản schema |
| **Timestamp** | số mili giây epoch | Producer (`CreateTime`) hoặc broker (`LogAppendTime`) | Thời điểm sự kiện, retention theo thời gian, tìm offset theo thời gian |
| **Offset** | số nguyên 64 bit | Broker | Vị trí duy nhất của record trong partition |

Kafka **không hiểu** key và value: với broker, chúng chỉ là mảng byte. Việc biến object Java thành byte (serializer) và ngược lại (deserializer) là việc của client.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một bưu kiện trong kho phân loại. **Key** là mã vùng nhận: mọi bưu kiện cùng mã vùng đi cùng một băng chuyền và giữ thứ tự. **Value** là món hàng bên trong; kho không mở ra xem. **Header** là các nhãn dán bên ngoài ("dễ vỡ", "hàng ưu tiên", mã theo dõi): người nhận đọc nhãn mà không cần mở hộp. **Timestamp** là dấu ngày gửi. **Offset** là số thứ tự kho đóng lên bưu kiện khi nhập kho. Các bưu kiện đi cùng chuyến được xếp chung một **thùng lớn** (record batch) và có thể được hút chân không cho gọn (nén).

Phép so sánh đúng ở chỗ: kho không quan tâm món hàng là gì, chỉ đọc nhãn và mã vùng. Nó thiếu một điểm: bưu kiện "rỗng" (value `null`) trong Kafka có nghĩa riêng là "huỷ mọi bưu kiện trước đó của mã này" khi topic bật log compaction.

**Vị trí trong hệ thống.**

```text
 Producer (order-service)                       Broker: partition order-events-1
 ┌─────────────────────────────┐               ┌────────────────────────────────────────────┐
 │ ProducerRecord               │  serialize    │ Record batch (baseOffset 120, 6 record,     │
 │  key   "5001"                │  partition    │   nén zstd, CRC, producerId, sequence)      │
 │  value OrderPlaced{...}      │ ───────────▶  │   offset 120 key 5001 ts ... headers [...]  │
 │  headers eventType, trace    │  gom batch    │   offset 121 key 5007 ...                   │
 │  timestamp (tuỳ chọn)        │  nén          │   ...                                       │
 └─────────────────────────────┘               └────────────────────────────────────────────┘
                                                        │ consumer fetch theo batch, giải nén
                                                        ▼
                                               ConsumerRecord: topic, partition, offset,
                                               key, value, headers, timestamp, timestampType
```

### 1.3 Dùng để làm gì

Hiểu cấu trúc record giúp:

- **Chọn key đúng** để giữ thứ tự theo đơn, theo khách, theo sản phẩm.
- **Đặt metadata vào header** (loại sự kiện, trace, phiên bản) thay vì nhồi vào value.
- **Chọn nguồn timestamp** phù hợp: thời điểm sự việc xảy ra hay thời điểm vào Kafka.
- **Giữ record trong giới hạn kích thước** và biết khi nào cần đổi cách gửi (claim check).
- **Tiết kiệm dung lượng và băng thông** bằng nén theo batch.
- **Đọc được log trên đĩa** khi điều tra sự cố.

### 1.4 Vì sao không chỉ "gửi JSON"

| Cách nghĩ | Hậu quả | Cách đúng |
|---|---|---|
| Không cần key | Sự kiện của một đơn rải nhiều partition, mất thứ tự | Key = id thực thể cần giữ thứ tự |
| Mọi thứ trong value | Consumer phải parse hết để lọc; khó định tuyến | Loại sự kiện, trace, phiên bản trong header |
| Timestamp không quan trọng | Retention, báo cáo, tìm theo thời gian sai | Chọn `CreateTime` hoặc `LogAppendTime` có chủ đích |
| Gửi gì cũng được | `RecordTooLargeException`, broker chậm | Giữ record nhỏ (vài KB), file lớn để ở object storage |
| Nén là tối ưu sớm | Đĩa và mạng tốn gấp nhiều lần | Bật nén ở producer (lz4 hoặc zstd) |

**Khi nào không cần quan tâm sâu:** prototype, topic nội bộ lưu lượng thấp không cần thứ tự. Ngay cả khi đó, value `null` và giới hạn kích thước vẫn có thể gây lỗi, nên vẫn cần biết.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals) (topic, partition, offset, consumer group).

- **Mục 2**: thuật ngữ và mô hình tư duy "broker chỉ thấy byte".
- **Mục 3**: key và partition, value và tombstone, header, hai loại timestamp, record batch và nén, giới hạn kích thước, một record đi từ producer tới consumer.
- **Mục 4**: sự kiện đơn hàng của ShopNow với key, header và timestamp đúng; đọc metadata ở consumer; đo hiệu quả nén; xem record trên đĩa bằng `kafka-dump-log`; xử lý record quá lớn; xem header bằng console consumer.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn thiết kế được một record có key, header và timestamp hợp lý, ước lượng được kích thước của nó, và đọc được nó trên đĩa khi có sự cố.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **ProducerRecord** | Object producer tạo để gửi: topic, partition (tuỳ chọn), timestamp (tuỳ chọn), key, value, header | `new ProducerRecord<>("order-events", "5001", json)` |
| **ConsumerRecord** | Object consumer nhận: thêm partition, offset, loại timestamp, kích thước đã serialize | `rec.offset()`, `rec.timestampType()` |
| **Serializer / Deserializer** | Đổi object thành byte và ngược lại | `StringSerializer`, `JsonSerializer` |
| **Tombstone** | Record có value `null`, báo "khoá này đã bị xoá" | Key `5003`, value `null` |
| **CreateTime** | Timestamp do producer đặt (mặc định là lúc gọi `send()`) | Thời điểm đơn được tạo |
| **LogAppendTime** | Timestamp do broker ghi đè bằng thời điểm ghi vào log | Thời điểm sự kiện vào Kafka |
| **Record batch** | Nhóm record cùng partition gửi một lần, có header chung, nén chung | 6 record trong một batch 145 byte |
| **Magic** | Phiên bản định dạng record; Kafka hiện dùng magic 2 | `magic: 2` trong `kafka-dump-log` |
| **max.request.size** | Giới hạn kích thước request của producer (mặc định 1 MB) | `1048576` |
| **max.message.bytes** | Giới hạn kích thước batch mà topic chấp nhận (mặc định khoảng 1 MB) | `1048588` |

**Mô hình tư duy: broker chỉ thấy byte, mọi ý nghĩa nằm ở client.**

```text
 Broker biết:                                Broker KHÔNG biết:
   - record thuộc partition nào, offset nào     - value là JSON, Avro hay Protobuf
   - key (byte) để nén log theo khoá            - key "5001" là id đơn hàng
   - timestamp để xoá theo thời gian            - header "eventType" nghĩa là gì
   - kích thước batch để kiểm tra giới hạn      - sự kiện có hợp lệ về nghiệp vụ không

 Hệ quả:
   1. Producer và consumer phải thống nhất cách serialize (hợp đồng nằm ngoài Kafka)
   2. Broker không lọc theo nội dung: consumer nhận mọi record của partition rồi tự lọc
   3. Ba thứ broker có dùng (key, timestamp, kích thước) phải được producer đặt đúng
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy phần: key, value và tombstone, header, timestamp, record batch và nén, giới hạn kích thước, và đường đi của một record.

### 3.1 Key: chọn partition và giữ thứ tự

Khi producer không chỉ định partition, **partitioner** quyết định:

1. **Có key**: partition = `murmur2(key) % số partition`. Cùng key luôn vào cùng partition (khi số partition không đổi), nên các record cùng key **giữ thứ tự ghi**.
2. **Không có key** (`null`): từ Kafka 3.3, partitioner mặc định dùng cách **sticky** thích ứng: dồn các record vào một partition tới khi batch đầy hoặc được gửi, rồi chuyển sang partition khác. Cách này cho batch lớn hơn so với chia vòng tròn từng record.

Đã chạy thử trên Kafka 4.1.1 với topic 3 partition: ba record key `5001` đều vào partition 0 (offset 0, 1, 2); sáu record không key gửi liên tiếp đều vào **cùng** partition 2, trong **một** batch. Với lưu lượng đều, record không key dàn ra mọi partition theo thời gian, nhưng **không có thứ tự** nào giữa các record.

Key còn có hai vai trò khác:

- **Log compaction** (`cleanup.policy=compact`): broker giữ record mới nhất cho mỗi key. Topic compact bắt buộc mọi record có key.
- **Phân tán tải**: key quá lệch (một khách chiếm 30% sự kiện) tạo hot partition (bài [Partition và thứ tự](kafka-partitioning-ordering)).

**Hệ quả thực tế:** key là id của thực thể cần giữ thứ tự (đơn hàng, khách hàng). Gửi không key chỉ khi các record hoàn toàn độc lập (log truy cập, clickstream).

### 3.2 Value và tombstone

Value là nội dung sự kiện dưới dạng byte. Ba điểm cần biết:

1. **Value có thể `null`.** Record như vậy gọi là **tombstone**. Trên topic compact, nó báo "xoá khoá này": sau khi compaction chạy, mọi record cũ của khoá bị loại, và chính tombstone cũng bị xoá sau `delete.retention.ms`. Trên topic thường (`delete`), tombstone chỉ là một record có value rỗng, consumer phải tự xử lý.
2. **Value rỗng khác value `null`.** Chuỗi rỗng `""` là 0 byte nhưng không phải tombstone. Kafka phân biệt bằng độ dài: `valueSize: -1` nghĩa là `null`.
3. **Consumer phải chịu được value `null`.** Deserializer JSON nhận `null` thường trả `null`; code listener gọi `event.status()` sẽ ném `NullPointerException`. Đã thử: record key `5003` value `null` được consumer nhận với `value=null`, và `kafka-dump-log` hiện `valueSize: -1`.

**Hệ quả thực tế:** quy ước rõ topic nào được phép có tombstone; consumer kiểm tra `value == null` trước khi deserialize hoặc xử lý.

### 3.3 Header: metadata đi cùng record

Header là danh sách cặp `(key: String, value: byte[])` gắn với mỗi record (có từ Kafka 0.11). Header không ảnh hưởng tới partition hay compaction; nó dành cho metadata mà consumer và hạ tầng cần đọc **không phải parse value**:

| Header thường dùng | Ví dụ | Ai đọc |
|---|---|---|
| Loại sự kiện | `eventType: OrderPaid` | Consumer quyết định xử lý hay bỏ qua |
| Trace context | `traceparent: 00-4bf9...-01` | Thư viện tracing nối span producer và consumer |
| Phiên bản schema | `schemaVersion: 2` | Deserializer chọn cách đọc |
| Kiểu Java (Spring Kafka) | `__TypeId__: vn.shopnow.OrderPaid` | `JsonDeserializer` chọn class |
| Nguồn, correlation id | `source: order-service`, `correlationId: ck-881` | Điều tra, lần theo luồng |
| Thông tin lỗi (DLT) | `kafka_dlt-exception-fqcn` | Người điều tra dead letter topic |

Một header có thể lặp lại cùng key (danh sách, không phải map); `headers.lastHeader("eventType")` lấy giá trị cuối. Header tốn byte trong mỗi record, nên giữ ngắn.

**Hệ quả thực tế:** loại sự kiện, trace và phiên bản đặt ở header; dữ liệu nghiệp vụ đặt ở value. Không đặt dữ liệu nhạy cảm vào header vì nhiều công cụ in header ra log.

### 3.4 Timestamp: CreateTime và LogAppendTime

Mỗi record có một timestamp và một **loại timestamp**, quyết định bởi cấu hình topic `message.timestamp.type`:

| Loại | Giá trị | Khi nào dùng |
|---|---|---|
| `CreateTime` (mặc định) | Producer đặt; nếu không đặt, client dùng giờ lúc gọi `send()` | Timestamp mang nghĩa "sự việc xảy ra lúc nào" |
| `LogAppendTime` | Broker ghi đè bằng giờ của broker khi ghi vào log | Muốn timestamp tăng đều, không tin đồng hồ producer |

Đã thử trên topic `LogAppendTime`: producer gửi timestamp `1` (năm 1970), record trên log và metadata trả về đều mang giờ của broker, loại `LogAppendTime`. Trên topic `CreateTime`, record gửi với timestamp tường minh `1700000000000` giữ nguyên giá trị đó.

Timestamp được broker dùng cho ba việc:

1. **Retention theo thời gian** (`retention.ms`): segment bị xoá khi timestamp **lớn nhất** trong segment đã quá hạn.
2. **Tìm offset theo thời gian** (`offsetsForTimes`, `kafka-consumer-groups --reset-offsets --to-datetime`).
3. **Kiểm tra giá trị hợp lệ**: với `CreateTime`, broker từ chối record có timestamp quá xa trong tương lai theo `message.timestamp.after.max.ms` (mặc định 1 giờ ở Kafka 4.1). Đã thử gửi timestamp `now + 2 giờ`: producer nhận `InvalidTimestampException`. Giới hạn về quá khứ (`message.timestamp.before.max.ms`) mặc định không giới hạn.

Một record với timestamp quá xa trong tương lai mà được chấp nhận (ví dụ giới hạn đã bị nới) sẽ giữ cả segment không bị xoá cho tới khi qua mốc đó.

**Hệ quả thực tế:** với `CreateTime`, đặt timestamp bằng thời điểm sự việc (UTC epoch millis, lấy từ transaction nghiệp vụ); khi gửi lại sự kiện cũ, giữ timestamp gốc. Dùng `LogAppendTime` cho topic mà producer không đáng tin về đồng hồ.

### 3.5 Record batch và nén

Producer không gửi từng record. Nó gom các record **cùng partition** thành **record batch**: một khối có header chung (offset gốc, số record, producer id, sequence, timestamp, loại nén, CRC) rồi các record bên trong lưu chênh lệch offset và timestamp so với gốc, nên mỗi record chỉ tốn vài byte metadata.

Đã xem bằng `kafka-dump-log` trên Kafka 4.1.1: sáu record không key (value 7 byte mỗi record) nằm trong một batch `baseOffset: 0 lastOffset: 5 count: 6 ... size: 145 magic: 2 compresscodec: none`. Tức là khoảng 24 byte cho mỗi record cộng phần đầu batch. Record tombstone gửi riêng sau đó nằm trong batch thứ hai.

**Nén** được áp dụng cho **cả batch**, không phải từng record: batch càng lớn, nén càng hiệu quả (các sự kiện JSON giống nhau về cấu trúc). Broker lưu batch nén nguyên trạng (khi `compression.type` của topic là `producer`, mặc định), consumer giải nén.

Đo trên 1.000 sự kiện đơn hàng JSON (khoảng 213 byte mỗi sự kiện), `linger.ms=20`:

| `compression.type` | Kích thước file log | So với không nén |
|---|---|---|
| `none` | 227.028 byte | 1× |
| `lz4` | 21.380 byte | khoảng 1/10,6 |
| `zstd` | 10.174 byte | khoảng 1/22 |

Số liệu này là trường hợp thuận lợi (JSON lặp cấu trúc); dữ liệu đã nén sẵn (ảnh, file zip) gần như không nhỏ đi.

**Hệ quả thực tế:** bật nén ở producer (`lz4` cân bằng CPU, `zstd` nén tốt nhất), để `linger.ms` vài mili giây cho batch đủ lớn. Từ Kafka 4.0, `linger.ms` mặc định là 5 (trước đó là 0).

### 3.6 Giới hạn kích thước

Một record đi qua nhiều lớp giới hạn:

| Cấu hình | Ở đâu | Mặc định | Vượt thì |
|---|---|---|---|
| `max.request.size` | Producer | 1.048.576 byte | `RecordTooLargeException` ngay ở producer |
| `batch.size` | Producer | 16.384 byte | Record lớn hơn vẫn gửi được, đi một mình trong batch |
| `message.max.bytes` / `max.message.bytes` | Broker / topic | 1.048.588 byte | Broker từ chối batch |
| `max.partition.fetch.bytes`, `fetch.max.bytes` | Consumer | 1 MB / 50 MB | Consumer vẫn nhận batch lớn để tiến lên, nhưng tốn bộ nhớ |

Đã thử gửi value 2.000.000 byte: producer ném `RecordTooLargeException` với thông điệp "The message is 2000091 bytes when serialized which is larger than 1048576, which is the value of the max.request.size configuration." Lỗi nằm trong future của `send()`; code không gọi `get()` hoặc không có callback sẽ không bao giờ thấy nó.

Nâng giới hạn cho cả cluster là lựa chọn tồi: record lớn chiếm bộ nhớ broker và consumer, làm chậm replication và các consumer khác trên cùng partition. Cách đúng cho dữ liệu lớn là **claim check**: lưu file vào object storage, record chỉ mang đường dẫn (bài [Bài toán thực tế](kafka-real-world-problems)).

**Hệ quả thực tế:** giữ record ở mức vài KB; luôn xử lý lỗi của `send()`; dữ liệu lớn đi đường khác.

### 3.7 Đường đi của một record

Sơ đồ dưới đây theo sự kiện `OrderPaid` của đơn 5001 từ lúc `order-service` tạo record tới lúc `notification-service` đọc được metadata của nó.

```flow
title: Một record OrderPaid đi từ producer tới consumer
actors: order-service (producer), Broker (partition 0), notification-service (consumer)
order-service (producer) -> order-service (producer): tạo ProducerRecord: key 5001, value JSON, header eventType, traceparent | Timestamp để trống: client dùng giờ lúc gọi send().
order-service (producer) -> order-service (producer): serialize key, value; murmur2("5001") % 3 = 0 | Partitioner chọn partition 0.
order-service (producer) -> order-service (producer): xếp vào batch của partition 0, nén zstd khi batch được gửi | Chờ tối đa linger.ms = 5 ms hoặc tới khi batch đầy.
order-service (producer) -> Broker (partition 0): ProduceRequest chứa batch
Broker (partition 0) -> Broker (partition 0): kiểm tra CRC, kích thước, timestamp; gán offset 3 | Với topic LogAppendTime, broker ghi đè timestamp ở đây.
Broker (partition 0) --> order-service (producer): RecordMetadata: partition 0, offset 3, timestamp | Callback của send() chạy trên thread mạng của producer.
notification-service (consumer) -> Broker (partition 0): FetchRequest từ offset 3
Broker (partition 0) --> notification-service (consumer): batch nén nguyên trạng | Broker không giải nén khi trả cho consumer.
notification-service (consumer) -> notification-service (consumer): giải nén, deserialize, đọc header eventType = OrderPaid | Có thể bỏ qua sự kiện không quan tâm mà không parse value.
note: Offset và loại timestamp chỉ có ở phía consumer; producer chỉ biết chúng qua RecordMetadata
```

Hai điểm từ sơ đồ: thứ tự trong partition được quyết định khi broker gán offset, nên hai record cùng key gửi từ hai producer khác nhau vẫn có thể đảo thứ tự so với "giờ thật"; và callback chạy trên thread mạng của producer, nên công việc nặng trong callback làm chậm mọi lần gửi khác (đã thấy trong thử nghiệm: tên thread là `kafka-producer-network-thread | producer-1`).

## 4. Sử dụng trong thực tế

Mục này sửa năm vấn đề của ShopNow ở mục 1.1. Code dùng Java 21 và `kafka-clients` 4.1.1 (client gốc, để thấy rõ từng phần của record); các kết quả đã chạy trên broker Kafka 4.1.1 một node.

### 4.1 Sự kiện đơn hàng với key, header và timestamp đúng

Bối cảnh: sửa sự cố đảo thứ tự, consumer không biết loại sự kiện, và timestamp sai.

```java
import org.apache.kafka.clients.producer.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

public final class OrderEventPublisher {
    private final Producer<String, String> producer;

    public OrderEventPublisher(Producer<String, String> producer) { this.producer = producer; }

    public void publish(String eventType, long orderId, Instant occurredAt, String json, String traceparent) {
        var record = new ProducerRecord<>(
                "order-events",
                null,                                   // partition: để partitioner chọn theo key
                occurredAt.toEpochMilli(),              // CreateTime = lúc sự việc xảy ra, UTC
                String.valueOf(orderId),                // key: mọi sự kiện của một đơn cùng partition
                json);
        record.headers()
              .add("eventType", eventType.getBytes(StandardCharsets.UTF_8))
              .add("schemaVersion", "1".getBytes(StandardCharsets.UTF_8))
              .add("source", "order-service".getBytes(StandardCharsets.UTF_8));
        if (traceparent != null)
            record.headers().add("traceparent", traceparent.getBytes(StandardCharsets.UTF_8));

        producer.send(record, (meta, ex) -> {
            if (ex != null) {
                failures.record(eventType, orderId, ex);          // nhẹ: ghi lại để thử lại, không chặn thread mạng
            }
        });
    }
}
```

Các quyết định:

- **Key là id đơn hàng** dạng chuỗi. Mọi sự kiện của đơn 5001 vào cùng partition và giữ thứ tự ghi.
- **Timestamp là `occurredAt`** lấy từ bản ghi đơn hàng (thời điểm commit transaction nghiệp vụ), không phải lúc gửi. Khi outbox gửi lại sau sự cố, timestamp vẫn đúng.
- **Header mang `eventType` và `schemaVersion`**, value chỉ chứa dữ liệu nghiệp vụ.
- **Callback nhẹ**: chỉ ghi nhận lỗi; việc thử lại và cảnh báo làm ở chỗ khác.

### 4.2 Đọc metadata ở consumer

Bối cảnh: `notification-service` chỉ quan tâm `OrderPaid` và `OrderShipped`. Nó lọc bằng header trước khi parse value, và xử lý tombstone.

```java
for (ConsumerRecord<String, String> rec : consumer.poll(Duration.ofMillis(500))) {
    Header typeHeader = rec.headers().lastHeader("eventType");
    String type = typeHeader == null ? "UNKNOWN" : new String(typeHeader.value(), StandardCharsets.UTF_8);

    if (rec.value() == null) {                               // tombstone: không có gì để thông báo
        log.debug("tombstone key={} offset={}", rec.key(), rec.offset());
        continue;
    }
    if (!type.equals("OrderPaid") && !type.equals("OrderShipped")) continue;   // không parse value

    var event = json.readValue(rec.value(), OrderEvent.class);
    log.info("type={} order={} partition={} offset={} occurredAt={} ({})",
            type, rec.key(), rec.partition(), rec.offset(),
            Instant.ofEpochMilli(rec.timestamp()), rec.timestampType());
    notifier.handle(type, event);
}
```

Kết quả chạy thử với record có header (rút gọn):

```text
rec-demo-0@3 key=5002 value={"status":"PAID"} ts=1700000000000 CreateTime headers=eventType=OrderPaid;traceparent=00-abc-def-01;
rec-lat-0@0  key=k    value=v                 ts=1795880058203 LogAppendTime headers=
rec-demo-2@6 key=5003 value=null              ts=1795880058185 CreateTime headers=
```

Dòng thứ hai cho thấy topic `LogAppendTime` thay timestamp `1` producer gửi bằng giờ của broker. Dòng thứ ba là tombstone.

Lọc bằng header tiết kiệm CPU của consumer, nhưng **không** giảm lượng dữ liệu tải về: broker vẫn trả mọi record của partition. Nếu một consumer chỉ cần 1% sự kiện của topic, cân nhắc tách topic.

### 4.3 Bật nén và đo hiệu quả

Bối cảnh: sửa sự cố dung lượng 30 GB mỗi ngày.

```java
Properties props = new Properties();
props.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "kafka-1:9092,kafka-2:9092");
props.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
props.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "zstd");   // hoặc lz4 nếu CPU producer eo hẹp
props.put(ProducerConfig.LINGER_MS_CONFIG, 20);              // chờ thêm để batch lớn hơn, nén tốt hơn
props.put(ProducerConfig.BATCH_SIZE_CONFIG, 64 * 1024);      // batch tối đa 64 KB mỗi partition
```

Cách đo trên môi trường thử: gửi cùng 1.000 sự kiện vào ba topic một partition với ba loại nén, rồi xem kích thước file log:

```bash
docker exec kt-kafka bash -c 'du -b /tmp/kafka-logs/size-*/00000000000000000000.log'
# 21380   /tmp/kafka-logs/size-lz4-0/00000000000000000000.log
# 227028  /tmp/kafka-logs/size-none-0/00000000000000000000.log
# 10174   /tmp/kafka-logs/size-zstd-0/00000000000000000000.log
```

Với ShopNow, 30 GB mỗi ngày JSON không nén có thể còn vài GB với zstd, giảm cả đĩa broker (nhân với replication factor 3), băng thông giữa các AZ và băng thông tới consumer. Cái giá là CPU ở producer (nén) và consumer (giải nén); broker không phải nén lại nếu topic để `compression.type=producer`.

Đặt `compression.type` khác `producer` ở **topic** (ví dụ topic đặt `zstd` trong khi producer gửi `lz4`) buộc broker giải nén và nén lại mọi batch, tốn CPU broker. Để mặc định `producer` trừ khi có lý do.

### 4.4 Xem record trên đĩa bằng kafka-dump-log

Bối cảnh: khi điều tra "sự kiện có thật sự được ghi không, với timestamp nào", đọc trực tiếp segment trên broker.

```bash
/opt/kafka/bin/kafka-dump-log.sh --print-data-log \
  --files /tmp/kafka-logs/rec-demo-2/00000000000000000000.log
```

Kết quả (rút gọn):

```text
baseOffset: 0 lastOffset: 5 count: 6 baseSequence: 0 lastSequence: 5 producerId: 0 producerEpoch: 0
  partitionLeaderEpoch: 0 isTransactional: false isControl: false position: 0
  CreateTime: 1795880058055 size: 145 magic: 2 compresscodec: none crc: 3592495098 isvalid: true
| offset: 0 CreateTime: 1795880058054 keySize: -1 valueSize: 7 sequence: 0 headerKeys: [] payload: nokey#0
| offset: 1 CreateTime: 1795880058055 keySize: -1 valueSize: 7 sequence: 1 headerKeys: [] payload: nokey#1
...
baseOffset: 6 lastOffset: 6 count: 1 ... size: 72 magic: 2 compresscodec: none
| offset: 6 CreateTime: 1795880058185 keySize: 4 valueSize: -1 sequence: 6 headerKeys: [] key: 5003
```

Cách đọc:

- Mỗi dòng `baseOffset` là một **batch**; dòng `|` là record bên trong.
- `producerId` và `sequence` đến từ idempotent producer (bật mặc định): broker dùng chúng để loại bản trùng do retry.
- `keySize: -1` là key `null`; `valueSize: -1` là tombstone.
- `isTransactional`, `isControl` cho biết batch thuộc transaction hay là marker commit/abort (bài [Exactly-once](kafka-exactly-once)).
- `isvalid: true` là CRC khớp; `false` là dữ liệu hỏng trên đĩa.

Công cụ này đọc file trực tiếp, nên chỉ chạy trên máy broker (hoặc bản sao của segment), không qua mạng.

### 4.5 Xử lý record quá lớn

Bối cảnh: sửa sự cố ảnh base64 2 MB làm mất sự kiện.

Bước 1, không bao giờ bỏ qua kết quả `send()`. Với lỗi kích thước, thử lại vô ích; phải ghi lại và cảnh báo:

```java
producer.send(record, (meta, ex) -> {
    if (ex instanceof RecordTooLargeException) {
        metrics.counter("kafka_record_too_large", "topic", record.topic()).increment();
        deadLetters.saveLocally(record, ex);       // không mất: lưu để xử lý tay
    } else if (ex != null) {
        retryQueue.offer(record);
    }
});
```

Bước 2, sửa thiết kế: sự kiện `ProductImageUpdated` chỉ mang đường dẫn ảnh trên object storage (`s3://shopnow-media/p/1001/9f2c.webp`) và kích thước, không mang byte ảnh. Record còn khoảng 300 byte.

Bước 3, kiểm tra kích thước trong test của producer: serialize các sự kiện mẫu lớn nhất (đơn hàng 200 dòng) và khẳng định nhỏ hơn một ngưỡng (ví dụ 100 KB), để phát hiện sớm khi ai đó thêm trường lớn.

### 4.6 Xem header và timestamp bằng console consumer

Bối cảnh: kiểm tra nhanh trên môi trường dev mà không viết code.

```bash
/opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 \
  --topic order-events --from-beginning --max-messages 5 \
  --property print.key=true --property print.headers=true \
  --property print.timestamp=true --property print.partition=true --property print.offset=true
```

Đã chạy thử trên Kafka 4.1.1, consumer in ra một dòng dạng `CreateTime:1795880268414  Partition:0  Offset:5  eventType:OrderPaid  5001  {"orderId":5001,"status":"PAID"}`.

Gửi thử một record có key và header bằng console producer:

```bash
/opt/kafka/bin/kafka-console-producer.sh --bootstrap-server localhost:9092 --topic order-events \
  --property parse.key=true --property key.separator='|' --property parse.headers=true
# Gõ một dòng: eventType:OrderPaid<TAB>5001|{"orderId":5001,"status":"PAID"}
# (header và phần key|value cách nhau bằng tab, giá trị mặc định của headers.delimiter)
```

Với value nhị phân (Avro, Protobuf), console consumer in ra byte khó đọc; dùng công cụ đi kèm schema registry hoặc giao diện quản trị Kafka có hỗ trợ deserializer tương ứng.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc coi record là "một cái JSON" thay vì một cấu trúc có nhiều phần.

### 5.1 Gửi không key, sự kiện của một đơn bị đảo thứ tự

- **Triệu chứng:** consumer thấy `OrderPaid` trước `OrderPlaced` của cùng đơn; trạng thái đơn trong service khác bị sai.
- **Nguyên nhân:** record không key được partitioner sticky rải vào các partition khác nhau theo batch; không có thứ tự giữa các partition (mục 3.1).
- **Cách phát hiện:** `print.key=true` trên console consumer cho thấy key `null`; cùng đơn nằm ở nhiều partition.
- **Cách sửa:** key = id đơn hàng; với dữ liệu đã ghi, consumer kiểm tra phiên bản hoặc trạng thái trước khi áp dụng.

### 5.2 Consumer chết vì tombstone

- **Triệu chứng:** `NullPointerException` trong listener ngay sau khi một service khác bắt đầu gửi "xoá"; partition bị chặn nếu lỗi được thử lại mãi.
- **Nguyên nhân:** value `null` được deserialize thành `null`; code giả định luôn có object (mục 3.2).
- **Cách phát hiện:** `kafka-dump-log` hoặc console consumer thấy `valueSize: -1` / `null` tại offset lỗi.
- **Cách sửa:** kiểm tra `value == null` trước khi xử lý; ghi quy ước topic nào có tombstone vào tài liệu sự kiện.

### 5.3 Timestamp tương lai bị từ chối hoặc giữ segment mãi

- **Triệu chứng:** producer nhận `InvalidTimestampException`; hoặc topic không bao giờ giảm dung lượng dù đã quá retention.
- **Nguyên nhân:** producer đặt timestamp sai (giờ địa phương coi như UTC, đơn vị giây thay vì mili giây, đồng hồ máy lệch); record tương lai được chấp nhận làm segment không hết hạn (mục 3.4).
- **Cách phát hiện:** so `print.timestamp` với giờ hiện tại; `kafka-dump-log` xem `CreateTime` lớn nhất của segment cũ.
- **Cách sửa:** luôn dùng `Instant.toEpochMilli()`; giữ `message.timestamp.after.max.ms` ở mức hợp lý; dùng `LogAppendTime` nếu không tin producer.

### 5.4 RecordTooLargeException bị nuốt

- **Triệu chứng:** một số sự kiện không bao giờ tới consumer; không có lỗi ở log của API.
- **Nguyên nhân:** `send()` không có callback và không gọi `get()`; lỗi kích thước nằm trong future bị bỏ (mục 3.6).
- **Cách phát hiện:** metric `record-error-rate` của producer; tìm `RecordTooLargeException` trong log nếu có callback.
- **Cách sửa:** luôn xử lý kết quả `send()`; claim check cho dữ liệu lớn; test kích thước sự kiện.

### 5.5 Nén lại ở broker tốn CPU

- **Triệu chứng:** CPU broker cao bất thường dù lưu lượng không đổi, sau khi ai đó đặt `compression.type` cho topic.
- **Nguyên nhân:** loại nén của topic khác loại nén producer gửi; broker phải giải nén và nén lại từng batch (mục 4.3).
- **Cách phát hiện:** `kafka-configs --describe` cho topic; so với cấu hình producer.
- **Cách sửa:** để `compression.type=producer` ở topic; chọn nén ở producer.

:::pitfall Đổi số partition làm đổi vị trí của key
`murmur2(key) % số partition` thay đổi khi tăng số partition: sự kiện mới của đơn 5001 có thể vào partition khác sự kiện cũ, và trong lúc chuyển, consumer có thể xử lý sự kiện mới trước sự kiện cũ còn tồn ở partition cũ. Chọn số partition đủ dư từ đầu cho topic cần thứ tự theo key.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi thiết kế record.

**Key:**

| Lựa chọn | Thứ tự | Phân tán tải | Hợp khi |
|---|---|---|---|
| Id thực thể (đơn, khách) | Giữ theo thực thể | Tốt nếu id phân bố đều | Sự kiện nghiệp vụ |
| `null` | Không | Tốt (sticky theo batch) | Log, clickstream, sự kiện độc lập |
| Hằng số hoặc ít giá trị | Toàn cục trong một partition | Rất tệ (hot partition) | Gần như không bao giờ |

**Metadata ở header hay trong value:**

| | Header | Value |
|---|---|---|
| Đọc mà không parse | Có | Không |
| Có trong schema của sự kiện | Không (trừ khi tự quy ước) | Có |
| Hợp với | Loại sự kiện, trace, phiên bản, nguồn | Dữ liệu nghiệp vụ |

**Timestamp:**

| | `CreateTime` | `LogAppendTime` |
|---|---|---|
| Ý nghĩa | Lúc sự việc xảy ra (nếu producer đặt đúng) | Lúc vào Kafka |
| Tin đồng hồ producer | Có | Không |
| Gửi lại sự kiện cũ | Giữ thời điểm gốc | Thành thời điểm gửi lại |

**Nén:**

| Loại | Tỉ lệ | CPU | Ghi chú |
|---|---|---|---|
| `none` | 1× | Không | Chỉ khi dữ liệu đã nén sẵn |
| `lz4` | Khá | Thấp | Mặc định tốt cho đa số |
| `zstd` | Tốt nhất | Trung bình | Lưu lượng lớn, chi phí đĩa và mạng cao |

**Cây quyết định nhanh:**

```text
Thiết kế một record mới?
├─ Cần thứ tự theo thực thể?     → key = id thực thể; không → key null
├─ Có thể bị "xoá" về sau?        → quy ước tombstone (value null), consumer kiểm tra null
├─ Consumer cần lọc/định tuyến?   → loại sự kiện, phiên bản trong header
├─ Timestamp mang nghĩa sự việc?  → CreateTime = thời điểm nghiệp vụ (UTC millis); không tin producer → LogAppendTime
├─ Kích thước > vài chục KB?      → claim check: object storage + đường dẫn
└─ Lưu lượng đáng kể?             → nén lz4/zstd ở producer, linger.ms vài ms
```

## 7. Góc phỏng vấn

Câu hỏi về cấu trúc record thường xuất hiện như phần mở đầu của câu "Kafka giữ thứ tự thế nào" hoặc "message lớn thì sao". Người phỏng vấn muốn thấy bạn biết record có nhiều hơn value.

:::interview "Một message Kafka gồm những gì? Key dùng để làm gì, và gửi không key thì sao?"
**Cấu trúc câu trả lời:**

1. Record có key, value, header, timestamp và offset; broker coi key và value là byte, serializer ở client.
2. Key chọn partition bằng `murmur2(key) % số partition`: cùng key cùng partition, giữ thứ tự; key cũng dùng cho log compaction.
3. Không key: partitioner sticky dồn theo batch rồi chuyển partition; không có thứ tự giữa các record.
4. Header cho metadata (loại sự kiện, trace); value `null` là tombstone.
5. Timestamp `CreateTime` hoặc `LogAppendTime`, dùng cho retention và tìm theo thời gian.

**Điểm cộng:** record được gom thành batch nén chung; giới hạn kích thước mặc định khoảng 1 MB và claim check; tăng partition làm đổi vị trí của key.

**Câu trả lời bị trừ điểm:** "message là JSON, key không bắt buộc nên bỏ qua".
:::

:::interview "Muốn gửi ảnh 2 MB qua Kafka thì sao?"
**Trả lời:** producer mặc định từ chối với `RecordTooLargeException` vì `max.request.size` là 1 MB, và broker cũng giới hạn khoảng 1 MB mỗi batch. Nâng giới hạn cho cả cluster làm tốn bộ nhớ broker và consumer, làm chậm replication. Cách đúng là claim check: lưu ảnh vào object storage, record chỉ mang đường dẫn và metadata. Và luôn xử lý lỗi trong callback của `send()`, nếu không lỗi này mất im lặng.

**Câu trả lời bị trừ điểm:** "tăng `message.max.bytes` lên 10 MB".
:::

## Key takeaways

- Record gồm key, value, header, timestamp, offset; broker chỉ thấy byte, hợp đồng dữ liệu nằm ở serializer của client.
- Key chọn partition và giữ thứ tự theo thực thể; không key thì sticky theo batch, không có thứ tự.
- Value `null` là tombstone; consumer phải kiểm tra null trước khi xử lý.
- Đặt loại sự kiện, trace, phiên bản ở header; timestamp bằng thời điểm nghiệp vụ, hoặc LogAppendTime nếu không tin producer.
- Record đi theo batch nén chung; bật lz4 hoặc zstd ở producer, giữ record ở mức vài KB, dữ liệu lớn dùng claim check.
