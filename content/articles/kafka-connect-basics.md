---
id: art-kafka-connect-basics
slug: kafka-connect-basics
title: "Kafka Connect cơ bản: worker, connector, task, converter, SMT và xử lý lỗi"
summary: "Kafka Connect đưa dữ liệu vào và ra Kafka không cần viết code: worker và chế độ distributed, connector và task, converter, SMT, topic nội bộ và offset, REST API, xử lý lỗi với errors.tolerance và DLQ."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 28
tags: [kafka, kafka-connect, connector, converter, smt, dead-letter-queue]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-47, q-kafka-48]
relatedArticles: [kafka-outbox-cdc, kafka-fundamentals]
---

Rất nhiều service chỉ làm một việc: đọc dữ liệu từ một hệ thống rồi ghi vào Kafka, hoặc đọc từ Kafka rồi ghi vào một hệ thống khác. Mỗi đội tự viết những service như vậy, mỗi service tự xử lý retry, offset, lỗi định dạng, scale. **Kafka Connect** là framework có sẵn trong Apache Kafka cho đúng việc đó: bạn chỉ khai báo một connector bằng JSON, Connect lo phần chạy, chia việc, lưu tiến độ và xử lý lỗi. Bài này đi qua các thành phần của Connect và cách vận hành nó, với hành vi đã chạy thử trên worker Kafka Connect 4.1.1.

## 1. Tổng quan: Kafka Connect là gì và khi nào dùng

Mục này trả lời: Connect giải quyết vấn đề gì, gồm những thành phần nào, và khi nào nên viết consumer/producer riêng thay vì dùng Connect.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có nhiều đường dữ liệu đi vào và ra Kafka, mỗi đường do một đội viết:

- **Đồng bộ sự kiện đơn hàng sang kho phân tích** bằng một service Java tự viết: đọc `order-events`, ghi vào kho theo lô. Service có lỗi commit offset; mỗi lần deploy, vài nghìn dòng bị ghi trùng.
- **Đưa log của hệ thống thanh toán cũ (ghi ra file) vào Kafka**: một script Python đọc file và gửi, chạy bằng cron. Khi script chết giữa chừng, không ai biết nó đã đọc tới dòng nào.
- **Mỗi service một kiểu xử lý lỗi**: record không đọc được thì có service bỏ qua im lặng, có service dừng hẳn.
- **Không ai biết đường dữ liệu nào đang chạy**: không có chỗ nào liệt kê "từ đâu tới đâu, trạng thái thế nào".
- **Scale bằng tay**: muốn ghi nhanh hơn, phải tự chia partition giữa các instance.

### 1.2 Kafka Connect là gì

**Kafka Connect** là một framework và runtime (có trong bản phân phối Apache Kafka) để **sao chép dữ liệu** giữa Kafka và các hệ thống khác bằng **connector** có sẵn hoặc tự viết. Hai loại connector:

- **Source connector**: đọc từ hệ thống ngoài, ghi vào Kafka (database qua CDC như Debezium, file, hàng đợi khác, API).
- **Sink connector**: đọc từ Kafka, ghi vào hệ thống ngoài (database, kho dữ liệu, Elasticsearch, object storage).

Các thành phần:

| Thành phần | Vai trò |
|---|---|
| **Worker** | Tiến trình JVM chạy Connect; nhiều worker cùng `group.id` thành một cluster Connect |
| **Connector** | Cấu hình và logic chia việc: "đọc bảng orders", "ghi topic X vào S3" |
| **Task** | Đơn vị làm việc thật, chạy trên worker; một connector có thể có nhiều task (`tasks.max`) |
| **Converter** | Đổi byte trong Kafka thành dữ liệu của Connect và ngược lại (JSON, Avro, String, byte) |
| **Transform (SMT)** | Biến đổi đơn giản từng record trên đường đi (thêm trường, đổi tên, lọc, định tuyến) |
| **Topic nội bộ** | Lưu cấu hình, offset và trạng thái của connector (chế độ distributed) |
| **REST API** | Tạo, sửa, dừng, xem trạng thái connector |

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một công ty chuyển phát có sẵn đội xe và quy trình. Bạn không cần mua xe, thuê tài xế hay vẽ tuyến; bạn chỉ điền phiếu: "lấy hàng ở kho A, giao tới kho B, mỗi ngày". Công ty (Connect) có nhiều xe (task) trên nhiều bãi (worker), tự chia chuyến, ghi sổ đã chở tới đâu (offset), và có quy định rõ khi gặp kiện hàng hỏng: dừng cả chuyến hay để kiện đó sang phòng hàng lỗi (DLQ). Phiếu (cấu hình connector) có thể kèm yêu cầu đóng gói lại đơn giản ("dán thêm nhãn nguồn gốc") (SMT).

Phép so sánh đúng ở chỗ: bạn khai báo cái cần làm, framework lo cách làm và độ tin cậy. Nó thiếu một điểm: chất lượng của từng "tuyến" phụ thuộc vào connector cụ thể; một connector viết kém vẫn có thể ghi trùng hay mất dữ liệu.

**Vị trí trong hệ thống.**

```text
 Hệ thống nguồn             Cluster Kafka Connect (group.id = shopnow-connect)            Hệ thống đích
 ┌──────────────┐   source  ┌────────────────────────────────────────────────┐   sink   ┌──────────────┐
 │ PostgreSQL    │─────────▶│ Worker 1: [debezium-orders task 0] [s3-sink task 1] │────────▶│ Object storage│
 │ File log      │          │ Worker 2: [file-source task 0]   [s3-sink task 0]  │         │ Elasticsearch │
 └──────────────┘           │ Mỗi record: Connector → Converter → SMT → Kafka    │         └──────────────┘
                            │             Kafka → Converter → SMT → Connector    │
                            └────────────────────────────────────────────────┘
                                   │ REST :8083            │ topic nội bộ
                                   ▼                        ▼
                         tạo/sửa/dừng connector   connect-configs, connect-offsets, connect-status
```

### 1.3 Dùng để làm gì

- **CDC từ database** sang Kafka (Debezium) cho outbox, đồng bộ dữ liệu (bài [Outbox và CDC](kafka-outbox-cdc)).
- **Đổ dữ liệu Kafka vào kho lưu trữ** (S3, kho dữ liệu, Elasticsearch) theo lô.
- **Tích hợp hệ thống cũ** (file, hàng đợi khác) mà không viết service mới.
- **Sao chép giữa các cluster Kafka** (MirrorMaker 2 chạy trên Connect).
- **Chuẩn hoá cách xử lý lỗi, offset, scale, giám sát** cho mọi đường dữ liệu.

### 1.4 Connect hay tự viết consumer/producer

| Tiêu chí | Kafka Connect | Service tự viết |
|---|---|---|
| Có connector sẵn cho hệ thống đích | Chỉ cấu hình | Phải viết |
| Biến đổi dữ liệu phức tạp (join, gọi API, logic nghiệp vụ) | Kém (SMT chỉ cho biến đổi đơn giản) | Tốt |
| Offset, retry, scale, REST quản trị | Có sẵn | Tự làm |
| Vận hành | Thêm một cluster Connect | Như service khác |
| Kiểm soát chi tiết (giao dịch, idempotency phía đích) | Phụ thuộc connector | Toàn quyền |

**Khi nào không dùng Connect:** xử lý có logic nghiệp vụ (tính điểm thưởng, gọi API thanh toán): đó là việc của service hoặc Kafka Streams. Hệ thống đích không có connector tốt và việc tích hợp nhỏ: một consumer Spring có thể đơn giản hơn vận hành cả cluster Connect.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [Offset và commit](kafka-offset-commit).

- **Mục 2**: thuật ngữ và mô hình tư duy "connector là cấu hình, task là công việc".
- **Mục 3**: worker và chế độ standalone/distributed, connector và task, converter, SMT, topic nội bộ và offset, tạo topic tự động, xử lý lỗi.
- **Mục 4**: dựng worker distributed, source connector đọc file log, sink connector với SMT, tạo topic bằng connector, DLQ cho sink, vượt qua record độc bằng API offset, giám sát.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Ví dụ trong bài dùng FileStream connector có sẵn trong Kafka để chạy được không cần cài thêm; với hệ thống thật, thay bằng connector tương ứng (JDBC, Debezium, S3, Elasticsearch) với cùng cơ chế.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Standalone mode** | Một worker, offset lưu file cục bộ, cấu hình qua file | Thử nghiệm, máy đơn |
| **Distributed mode** | Nhiều worker cùng `group.id`, lưu mọi thứ trong topic Kafka, quản trị qua REST | Production |
| **tasks.max** | Số task tối đa connector được chia | Sink đọc topic 12 partition: tối đa 12 task có ích |
| **Converter** | Chuyển đổi byte và dữ liệu Connect | `JsonConverter`, `StringConverter`, `AvroConverter` |
| **schemas.enable** | `JsonConverter` có bọc schema trong mỗi message không | `false` cho JSON thường |
| **SMT** | Single Message Transform: biến đổi từng record | `InsertField`, `ReplaceField`, `Filter`, `RegexRouter` |
| **Source offset** | Vị trí trong hệ thống nguồn (dòng file, LSN của WAL) | `{"position":136}` |
| **Sink offset** | Offset Kafka của consumer group `connect-<tên connector>` | Group `connect-orders-file-sink` |
| **errors.tolerance** | `none` (dừng khi lỗi, mặc định) hoặc `all` (bỏ qua record lỗi) | |
| **Dead letter queue** | Topic nhận record lỗi của **sink** khi `errors.tolerance=all` | `connect.bad.dlq` |
| **plugin.path** | Thư mục hoặc file jar chứa connector | `/opt/kafka/libs/connect-file-4.1.1.jar` |

**Mô hình tư duy: connector là bản mô tả công việc, task là người làm; Connect lưu mọi trạng thái trong Kafka.**

```text
 Bạn gửi qua REST:    PUT /connectors/orders-sink/config  {connector.class, topics, tasks.max: 4, ...}
 Connect làm:
   1. Lưu cấu hình vào topic connect-configs (compact)
   2. Connector chia việc thành ≤ 4 task (sink: chia partition của topic; source: tuỳ connector)
   3. Cluster worker cân bằng task giữa các worker (giống rebalance consumer group)
   4. Task chạy: source ghi record + lưu vị trí nguồn vào connect-offsets;
                 sink đọc bằng consumer group connect-orders-sink, commit offset Kafka
   5. Trạng thái RUNNING / FAILED / PAUSED / STOPPED lưu ở connect-status
 Worker chết → task chuyển sang worker khác, tiếp tục từ offset đã lưu
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: worker và chế độ chạy, connector và task, converter, SMT, topic nội bộ và offset, tạo topic, và xử lý lỗi.

### 3.1 Worker: standalone và distributed

Worker là tiến trình chạy `connect-standalone.sh` hoặc `connect-distributed.sh` (trong thư mục `bin` của Kafka).

| | Standalone | Distributed |
|---|---|---|
| Số worker | Một | Một hoặc nhiều, cùng `group.id` |
| Cấu hình connector | File `.properties` khi khởi động | REST API |
| Offset của source | File cục bộ (`offset.storage.file.filename`) | Topic Kafka |
| Chịu lỗi | Worker chết là dừng | Task chuyển sang worker khác |
| Hợp với | Thử nghiệm, connector chạy trên một máy cụ thể (đọc file cục bộ) | Production |

Đã chạy thử worker distributed từ image `apache/kafka:4.1.1`: `GET /` trả `{"version":"4.1.1","commit":"be816b82d25370ce","kafka_cluster_id":"..."}`; `GET /connector-plugins` liệt kê `FileStreamSinkConnector`, `FileStreamSourceConnector` và ba connector của MirrorMaker 2. Từ Kafka 3.2, FileStream connector không còn nằm sẵn trên classpath; phải thêm jar `connect-file` vào `plugin.path`.

Các worker cùng `group.id` phối hợp qua Kafka (giống consumer group): khi thêm hoặc bớt worker, task được chia lại. REST API có thể gọi vào bất kỳ worker nào; yêu cầu thay đổi được chuyển tới worker leader.

**Hệ quả thực tế:** production dùng distributed với ít nhất hai worker; mỗi cluster Connect có `group.id` và bộ topic nội bộ riêng.

### 3.2 Connector và task

Connector không trực tiếp sao chép dữ liệu; nó nhận cấu hình và chia thành tối đa `tasks.max` task:

- **Sink connector** đọc topic bằng một consumer group tên `connect-<tên connector>`; mỗi task là một consumer trong group, nên số task có ích tối đa bằng tổng số partition. Đã thử: sau khi tạo sink `orders-file-sink`, `kafka-consumer-groups --list` có group `connect-orders-file-sink`.
- **Source connector** tự quyết định cách chia: connector JDBC chia theo bảng, Debezium PostgreSQL chỉ có một task (đọc một replication slot), FileStream source chỉ một task.

Trạng thái được xem bằng `GET /connectors/<tên>/status`, có trạng thái của connector và từng task (`RUNNING`, `FAILED`, `PAUSED`, `STOPPED`, `RESTARTING`, `UNASSIGNED`) cùng `worker_id`. Task `FAILED` **không tự khởi động lại**; nó đứng đó tới khi có người gọi restart, kèm `trace` của lỗi.

**Hệ quả thực tế:** `tasks.max` của sink không nên vượt số partition; giám sát trạng thái từng task, không chỉ trạng thái connector.

### 3.3 Converter: byte trong Kafka và dữ liệu của Connect

Bên trong, Connect làm việc với kiểu dữ liệu riêng (struct có schema hoặc map không schema). Converter đổi giữa kiểu đó và byte trong Kafka, cấu hình riêng cho key và value (ở worker làm mặc định, ghi đè được ở connector):

| Converter | Byte trong Kafka | Ghi chú |
|---|---|---|
| `StringConverter` | Chuỗi UTF-8 | Không parse; đơn giản nhất |
| `JsonConverter`, `schemas.enable=false` | JSON thường | Value thành map; không biết kiểu chính xác |
| `JsonConverter`, `schemas.enable=true` | JSON bọc `{"schema":..., "payload":...}` | Mỗi message mang schema, tốn chỗ |
| `AvroConverter` / `ProtobufConverter` (Confluent, Apicurio) | Avro/Protobuf + id schema | Cần schema registry |
| `ByteArrayConverter` | Byte nguyên trạng | Sao chép không đổi |

Converter là nơi lỗi định dạng xuất hiện đầu tiên ở sink: record không phải JSON gửi vào sink dùng `JsonConverter` sẽ lỗi ở giai đoạn `VALUE_CONVERTER` (mục 3.7).

Một nhầm lẫn phổ biến: `JsonConverter` với `schemas.enable=true` (mặc định của converter) đọc JSON thường sẽ lỗi vì thiếu `schema`/`payload`. Đặt `schemas.enable=false` khi dữ liệu là JSON thường.

**Hệ quả thực tế:** converter phải khớp với định dạng dữ liệu thật trong topic; chọn rõ ở cấu hình worker và ghi đè ở connector khi khác.

### 3.4 SMT: biến đổi từng record

SMT (Single Message Transform) chạy sau converter ở sink (trước khi tới connector) và trước converter ở source (sau khi connector tạo record). Mỗi SMT biến đổi **một** record, không có trạng thái, không nhìn record khác. Các SMT có sẵn trong Kafka:

| SMT | Làm gì |
|---|---|
| `InsertField` | Thêm trường tĩnh hoặc metadata (topic, partition, offset, timestamp) |
| `ReplaceField` | Đổi tên, giữ hoặc bỏ trường |
| `MaskField` | Che giá trị trường (dữ liệu nhạy cảm) |
| `Cast`, `TimestampConverter` | Đổi kiểu |
| `ValueToKey`, `ExtractField` | Lấy trường làm key, lấy một trường ra |
| `RegexRouter`, `TimestampRouter` | Đổi tên topic đích |
| `Filter` + predicate | Bỏ record theo điều kiện (ví dụ tombstone, theo header) |
| `HeaderFrom`, `InsertHeader`, `DropHeaders` | Làm việc với header |

Đã thử `InsertField$Value` với `static.field=source`, `static.value=order-service` trên sink đọc JSON thường: mọi record ghi ra file có thêm `source=order-service`, ví dụ `{orderId=5001, status=PLACED, source=order-service}`.

SMT không thay cho xử lý dữ liệu: không gọi API, không join, không gom nhóm. Chuỗi SMT dài và phức tạp là dấu hiệu nên dùng Kafka Streams hoặc một service.

**Hệ quả thực tế:** dùng SMT cho biến đổi nhẹ, không trạng thái (thêm metadata, che dữ liệu, đổi tên topic); logic phức tạp đặt ở chỗ khác.

### 3.5 Topic nội bộ và offset

Ở chế độ distributed, Connect dùng ba topic (tên do cấu hình worker đặt). Đã xem trên worker thử nghiệm:

| Topic | Chứa | Partition (mặc định tạo) | Cấu hình |
|---|---|---|---|
| `connect-configs` | Cấu hình connector và task | 1 | `cleanup.policy=compact` |
| `connect-offsets` | Offset của **source** connector | 25 | `cleanup.policy=compact` |
| `connect-status` | Trạng thái connector và task | 5 | `cleanup.policy=compact` |

`connect-configs` bắt buộc 1 partition (thứ tự cấu hình toàn cục). Cả ba phải `compact`: Connect giữ bản mới nhất theo khoá. Replication factor trên production nên là 3 (cấu hình `*.storage.replication.factor`).

Offset của **source** connector là vị trí trong hệ thống nguồn, ghi dưới dạng cặp khoá/giá trị JSON. Đã xem trong `connect-offsets` của FileStream source: khoá `["orders-file-source",{"filename":"/work/data/orders.jsonl"}]`, giá trị `{"position":136}` (byte thứ 136 của file). Khởi động lại connector rồi thêm dòng mới vào file: mỗi dòng xuất hiện **đúng một lần** trong topic, vì task đọc tiếp từ vị trí đã lưu.

Offset của **sink** connector là offset Kafka bình thường của consumer group `connect-<tên>`, lưu ở `__consumer_offsets`.

Từ Kafka 3.6, REST API có `GET /connectors/<tên>/offsets` để xem và `PATCH`/`DELETE` để sửa hoặc xoá offset (connector phải ở trạng thái `STOPPED`). Đã thử: `GET` offset của source trả `{"offsets":[{"partition":{"filename":"/work/data/orders.jsonl"},"offset":{"position":136}}]}`.

**Hệ quả thực tế:** topic nội bộ là trạng thái của Connect: RF 3, không xoá tay; sửa offset qua REST API khi connector đã dừng.

### 3.6 Tạo topic cho source connector

Source connector ghi vào topic; nếu topic chưa có và broker tắt tự tạo topic, producer của task chờ metadata mãi. Đã thử: source connector ghi vào `connect.orders-raw` chưa tồn tại; log worker lặp lại `UNKNOWN_TOPIC_OR_PARTITION` mỗi giây trong khi trạng thái task vẫn là `RUNNING`. Ngay khi topic được tạo, toàn bộ dòng của file được gửi (không mất dòng nào).

Connect có cơ chế tạo topic riêng (từ Kafka 2.6, bật mặc định ở worker bằng `topic.creation.enable=true`): connector khai báo `topic.creation.default.*`, Connect tạo topic với cấu hình đó trước khi ghi. Đã thử: source connector với `topic.creation.default.partitions=6`, `topic.creation.default.replication.factor=1` tạo `connect.auto-created` với 6 partition. Có thể khai báo nhóm (`topic.creation.groups`) với cấu hình riêng theo mẫu tên topic.

Cơ chế này chỉ áp dụng cho **source** connector; sink đọc topic đã có.

**Hệ quả thực tế:** hoặc tạo topic trước bằng quy trình quản lý topic (bài [Quản lý topic](kafka-topic-management)), hoặc khai báo `topic.creation.default.*` trong connector; không dựa vào tự tạo của broker. Cảnh báo khi task `RUNNING` nhưng không ghi được gì.

### 3.7 Xử lý lỗi: errors.tolerance và DLQ

Lỗi trong Connect xảy ra ở nhiều giai đoạn: converter, SMT, gọi hệ thống ngoài. Framework cấu hình xử lý lỗi cho giai đoạn **converter và SMT** (và lỗi `put` có thể thử lại ở một số connector):

| Cấu hình | Mặc định | Ý nghĩa |
|---|---|---|
| `errors.tolerance` | `none` | `none`: task FAILED ở lỗi đầu tiên; `all`: bỏ qua record lỗi |
| `errors.retry.timeout` | 0 | Thử lại lỗi tạm thời bao lâu trước khi coi là lỗi |
| `errors.log.enable` | `false` | Ghi log record lỗi |
| `errors.deadletterqueue.topic.name` | (trống) | Sink: gửi record lỗi vào topic này |
| `errors.deadletterqueue.context.headers.enable` | `false` | Thêm header mô tả lỗi vào record trong DLQ |

Sơ đồ dưới đây theo hai sink connector cùng đọc `connect.bad`, nơi có một record không phải JSON ở giữa hai record hợp lệ.

```flow
title: Một record không phải JSON: errors.tolerance=none và errors.tolerance=all
actors: Topic connect.bad, Sink bad-strict (none), Sink bad-tolerant (all + DLQ), Topic connect.bad.dlq
Topic connect.bad -> Sink bad-strict (none): lô offset 0-2: 7001, "not json at all", 7002
Sink bad-strict (none) -> Sink bad-strict (none): JsonConverter lỗi ở offset 1 | Task FAILED: "Tolerance exceeded in error handler".
Sink bad-strict (none) -> Sink bad-strict (none): không ghi gì, kể cả 7001 trong cùng lô | Không commit offset; restart sẽ gặp lại record này.
Topic connect.bad -> Sink bad-tolerant (all + DLQ): cùng lô offset 0-2
Sink bad-tolerant (all + DLQ) -> Topic connect.bad.dlq: record offset 1 kèm header __connect.errors.* | stage VALUE_CONVERTER, exception DataException.
Sink bad-tolerant (all + DLQ) -> Sink bad-tolerant (all + DLQ): ghi 7001 và 7002 ra đích, task vẫn RUNNING
note: DLQ chỉ có cho sink; source connector với errors.tolerance=all chỉ bỏ qua và ghi log
```

Đã chạy thử đúng như sơ đồ trên Kafka Connect 4.1.1:

- `bad-strict`: trạng thái task `FAILED`, trace bắt đầu bằng `ConnectException: Tolerance exceeded in error handler`; file đích **rỗng**.
- `bad-tolerant`: task `RUNNING`, file đích có `{orderId=7001, status=PAID}` và `{orderId=7002, status=PAID}`; DLQ có record `not json at all` với các header `__connect.errors.topic: connect.bad`, `__connect.errors.partition: 0`, `__connect.errors.offset: 1`, `__connect.errors.connector.name: bad-tolerant`, `__connect.errors.stage: VALUE_CONVERTER`, `__connect.errors.exception.class.name: org.apache.kafka.connect.errors.DataException`, kèm thông điệp và stack trace.

`errors.tolerance=all` không có DLQ nghĩa là record lỗi **biến mất** (chỉ còn trong log nếu bật `errors.log.enable`). Lỗi xảy ra **bên trong** connector khi ghi vào đích (database từ chối) thường không đi qua cơ chế này; mỗi connector tự xử lý (thử lại, hoặc task FAILED).

**Hệ quả thực tế:** sink production dùng `errors.tolerance=all` **kèm** DLQ có header ngữ cảnh và cảnh báo khi DLQ có record; source cần giám sát log lỗi; theo dõi task FAILED.

## 4. Sử dụng trong thực tế

Mục này sửa năm vấn đề của ShopNow ở mục 1.1. Mọi lệnh đã chạy với worker Kafka Connect 4.1.1 (image `apache/kafka:4.1.1`) và broker cùng phiên bản.

### 4.1 Dựng worker distributed

Bối cảnh: một cluster Connect dùng chung cho các đường dữ liệu của ShopNow.

```properties
# worker.properties
bootstrap.servers=kafka-1:9092,kafka-2:9092,kafka-3:9092
group.id=shopnow-connect                        # mọi worker của cluster này cùng group.id
config.storage.topic=shopnow-connect-configs
offset.storage.topic=shopnow-connect-offsets
status.storage.topic=shopnow-connect-status
config.storage.replication.factor=3
offset.storage.replication.factor=3
status.storage.replication.factor=3
key.converter=org.apache.kafka.connect.storage.StringConverter
value.converter=org.apache.kafka.connect.json.JsonConverter
value.converter.schemas.enable=false
listeners=http://0.0.0.0:8083
plugin.path=/opt/connectors                     # mỗi connector một thư mục con
offset.flush.interval.ms=10000
```

Chạy:

```bash
/opt/kafka/bin/connect-distributed.sh /etc/kafka-connect/worker.properties
```

Kiểm tra:

```bash
curl -s http://connect:8083/                     # phiên bản worker
curl -s http://connect:8083/connector-plugins    # connector cài được
curl -s http://connect:8083/connectors           # connector đang chạy
```

Chạy ít nhất hai worker (hai pod) với cùng cấu hình; đặt REST sau một service nội bộ, **không** mở ra ngoài: REST API của Connect mặc định không có xác thực, ai gọi được là tạo được connector đọc toàn bộ topic.

### 4.2 Source connector đọc file log

Bối cảnh: thay script cron đọc log thanh toán. Ví dụ dùng FileStream source (có sẵn trong Kafka, chỉ dùng cho demo; với log thật, cân nhắc agent thu log chuyên dụng).

```bash
curl -s -X PUT -H 'Content-Type: application/json' \
  http://connect:8083/connectors/payments-legacy-log/config -d '{
    "connector.class": "org.apache.kafka.connect.file.FileStreamSourceConnector",
    "file": "/var/log/payments/legacy.jsonl",
    "topic": "payments.legacy-log.v1",
    "tasks.max": "1",
    "value.converter": "org.apache.kafka.connect.storage.StringConverter"
  }'
```

`PUT .../config` tạo connector nếu chưa có và cập nhật nếu đã có: idempotent, hợp với việc quản lý connector bằng file cấu hình trong git và một script áp dụng.

Kết quả thử nghiệm: bốn dòng của file xuất hiện trong topic, mỗi dòng một lần, kể cả khi connector được restart giữa lúc thêm dòng; offset nguồn `{"position":136}` nằm trong topic offset. Đây chính là thứ script cron thiếu: một nơi bền vững ghi "đã đọc tới đâu".

### 4.3 Sink connector với SMT

Bối cảnh: đổ sự kiện đơn hàng vào hệ thống đích, thêm trường nguồn gốc.

```bash
curl -s -X PUT -H 'Content-Type: application/json' \
  http://connect:8083/connectors/orders-file-sink/config -d '{
    "connector.class": "org.apache.kafka.connect.file.FileStreamSinkConnector",
    "topics": "connect.orders-raw",
    "file": "/work/data/out.txt",
    "tasks.max": "1",
    "value.converter": "org.apache.kafka.connect.json.JsonConverter",
    "value.converter.schemas.enable": "false",
    "transforms": "addSource",
    "transforms.addSource.type": "org.apache.kafka.connect.transforms.InsertField$Value",
    "transforms.addSource.static.field": "source",
    "transforms.addSource.static.value": "order-service"
  }'
```

Kết quả:

```text
{orderId=5001, status=PLACED, source=order-service}
{orderId=5002, status=PLACED, source=order-service}
{orderId=5003, status=PAID, source=order-service}
{orderId=5004, status=PAID, source=order-service}
```

Với sink thật (JDBC, S3, Elasticsearch), cùng cấu trúc cấu hình, thêm các thuộc tính riêng của connector (chuỗi kết nối, kích thước lô, chế độ upsert). Ghi chú cho sự cố "ghi trùng" của ShopNow: sink chỉ chống trùng khi ghi **idempotent** ở phía đích (upsert theo khoá, tên file theo partition và offset), vì Connect giao record theo at-least-once; khi chọn connector, kiểm tra nó hỗ trợ chế độ nào.

### 4.4 Tạo topic từ connector

Bối cảnh: source connector cho môi trường mới, topic chưa có.

```json
{
  "connector.class": "org.apache.kafka.connect.file.FileStreamSourceConnector",
  "file": "/work/data/orders.jsonl",
  "topic": "connect.auto-created",
  "tasks.max": "1",
  "topic.creation.default.replication.factor": "3",
  "topic.creation.default.partitions": "6",
  "topic.creation.default.cleanup.policy": "delete",
  "topic.creation.default.retention.ms": "604800000"
}
```

Kết quả thử nghiệm (với RF 1 trên cluster một node): topic `connect.auto-created` được tạo với 6 partition, `cleanup.policy=delete`. Nếu công ty quản lý topic tập trung (bài [Quản lý topic](kafka-topic-management)), bỏ phần này, tạo topic trước, và cấp cho Connect quyền ghi chứ không quyền tạo.

### 4.5 DLQ cho sink connector

Bối cảnh: sửa sự cố "mỗi service một kiểu xử lý lỗi". Quy ước của ShopNow cho mọi sink:

```json
{
  "errors.tolerance": "all",
  "errors.deadletterqueue.topic.name": "connect.<tên connector>.dlq",
  "errors.deadletterqueue.topic.replication.factor": "3",
  "errors.deadletterqueue.context.headers.enable": "true",
  "errors.log.enable": "true",
  "errors.log.include.messages": "false",
  "errors.retry.timeout": "300000",
  "errors.retry.delay.max.ms": "60000"
}
```

Các quyết định:

- **`all` kèm DLQ**: một record hỏng không làm dừng cả đường dữ liệu, nhưng cũng không biến mất.
- **Header ngữ cảnh** (`__connect.errors.*`): biết record đến từ topic, partition, offset nào, lỗi ở giai đoạn nào, ngoại lệ gì. Đã thấy trong thử nghiệm ở mục 3.7.
- **`errors.log.include.messages=false`**: không in nội dung record (có thể chứa dữ liệu cá nhân) vào log.
- **`errors.retry.timeout` 5 phút**: lỗi tạm thời được thử lại trước khi coi là lỗi.
- **Cảnh báo** khi DLQ có record mới; xử lý DLQ theo quy trình (bài [Dead letter queue](system-design-dead-letter-queue)).

### 4.6 Vượt qua record độc ở connector đang FAILED

Bối cảnh: một sink cũ chạy với `errors.tolerance=none`, task `FAILED` vì một record không đọc được. Restart chỉ gặp lại đúng record đó.

Có hai cách:

**Cách 1 (ưu tiên):** đổi cấu hình sang `errors.tolerance=all` kèm DLQ (mục 4.5) rồi restart: record độc vào DLQ, các record khác được ghi.

**Cách 2:** sửa offset qua REST API (Kafka 3.6 trở lên). Connector phải dừng trước:

```bash
C=http://connect:8083
curl -s -X PUT $C/connectors/bad-strict/stop
curl -s $C/connectors/bad-strict/offsets
curl -s -X PATCH -H 'Content-Type: application/json' $C/connectors/bad-strict/offsets -d '{
  "offsets": [{ "partition": {"kafka_topic": "connect.bad", "kafka_partition": 0},
                "offset":    {"kafka_offset": 2} }]
}'
curl -s -X PUT $C/connectors/bad-strict/resume
```

Kết quả thử nghiệm đáng chú ý: `GET .../offsets` trước khi sửa trả `{"offsets":[]}` vì task lỗi ngay ở lô đầu tiên, **chưa commit offset nào**. Đặt offset thành 2 (sau record độc ở offset 1) làm connector chạy lại và ghi `7002`, nhưng record hợp lệ `7001` ở offset 0 cũng bị **bỏ qua** vì nó nằm trong cùng lô chưa commit. Trước khi `PATCH`, phải biết offset đã commit của từng partition (`GET .../offsets` hoặc `kafka-consumer-groups --describe --group connect-<tên>`), và mọi record giữa offset đó và record độc sẽ bị bỏ qua nếu đặt offset vượt quá chúng. Cách 1 không có vấn đề này.

### 4.7 Giám sát Connect

Bối cảnh: sửa sự cố "không ai biết đường dữ liệu nào đang chạy".

Danh sách và trạng thái mọi connector:

```bash
curl -s 'http://connect:8083/connectors?expand=status' | jq -r \
  'to_entries[] | "\(.key)\t\(.value.status.type)\t\(.value.status.connector.state)\t\([.value.status.tasks[].state] | join(","))"'
```

Những gì cần cảnh báo:

| Tín hiệu | Nguồn | Ý nghĩa |
|---|---|---|
| Task `FAILED` | REST status hoặc JMX `connector-task-metrics` | Đường dữ liệu đứng |
| Lag của group `connect-<tên>` | Như consumer group thường | Sink không theo kịp |
| `source-record-poll-rate` bằng 0 lâu | JMX của task source | Source không đọc được gì (có thể đang kẹt chờ metadata) |
| Số record trong DLQ | Topic `*.dlq` | Record lỗi cần xử lý |
| `deadletterqueue-produce-requests`, `total-record-errors` | JMX `task-error-metrics` | Tỉ lệ lỗi |

Mục "source kẹt chờ metadata" quan trọng vì trạng thái vẫn là `RUNNING` (mục 3.6): chỉ metric thông lượng mới cho thấy vấn đề.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc coi Connect là "cấu hình xong là xong".

### 5.1 Task FAILED mà không ai biết

- **Triệu chứng:** dữ liệu ngừng chảy vào đích; connector vẫn có trong danh sách; trạng thái connector có thể vẫn `RUNNING` trong khi task `FAILED`.
- **Nguyên nhân:** `errors.tolerance=none` (mặc định) và một record lỗi; task FAILED không tự khởi động lại (mục 3.2, 3.7).
- **Cách phát hiện:** `GET /connectors/<tên>/status` từng task; lag của group sink tăng đều.
- **Cách sửa:** cảnh báo theo trạng thái task; `errors.tolerance=all` kèm DLQ cho sink.

### 5.2 errors.tolerance=all không có DLQ

- **Triệu chứng:** đích thiếu dữ liệu nhưng không có lỗi nào; số record ở đích ít hơn ở topic.
- **Nguyên nhân:** record lỗi bị bỏ qua im lặng (mục 3.7).
- **Cách phát hiện:** metric `total-records-skipped`; so số record giữa nguồn và đích.
- **Cách sửa:** luôn đặt `errors.deadletterqueue.topic.name` cho sink; với source, bật log lỗi và theo dõi metric lỗi.

### 5.3 Converter không khớp dữ liệu

- **Triệu chứng:** mọi record lỗi ngay từ đầu với `DataException` ở giai đoạn `VALUE_CONVERTER`.
- **Nguyên nhân:** `JsonConverter` với `schemas.enable=true` đọc JSON thường; `AvroConverter` đọc JSON; hoặc ngược lại (mục 3.3).
- **Cách phát hiện:** header `__connect.errors.stage` trong DLQ; trace của task.
- **Cách sửa:** đặt converter của connector khớp định dạng thật của topic.

### 5.4 Source ghi vào topic chưa tồn tại

- **Triệu chứng:** connector `RUNNING` nhưng không có dữ liệu trong topic; log worker lặp lại `UNKNOWN_TOPIC_OR_PARTITION`.
- **Nguyên nhân:** broker tắt tự tạo topic, connector không khai báo `topic.creation.default.*` (mục 3.6).
- **Cách phát hiện:** metric `source-record-write-rate` bằng 0; log worker.
- **Cách sửa:** tạo topic trước hoặc khai báo tạo topic trong connector.

### 5.5 REST API của Connect mở ra ngoài

- **Triệu chứng:** xuất hiện connector lạ đọc topic nhạy cảm và ghi ra nơi khác; hoặc connector bị xoá.
- **Nguyên nhân:** REST mặc định không xác thực; ai gọi được là có toàn quyền (mục 4.1).
- **Cách phát hiện:** danh sách connector có tên lạ; log REST của worker.
- **Cách sửa:** chỉ mở trong mạng nội bộ; thêm xác thực (extension REST hoặc proxy); quản lý connector bằng file cấu hình trong git áp dụng qua CI.

:::pitfall Bỏ qua record độc bằng cách đặt offset
Đặt offset của sink connector vượt qua record độc cũng bỏ qua mọi record hợp lệ chưa commit nằm trước nó: trong thử nghiệm, connector chưa commit gì vì lỗi ngay lô đầu, nên đặt offset 2 làm mất luôn record hợp lệ ở offset 0. Kiểm tra offset đã commit trước khi sửa; ưu tiên chuyển sang `errors.tolerance=all` kèm DLQ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng Connect.

**Chế độ chạy:**

| | Standalone | Distributed |
|---|---|---|
| Chịu lỗi | Không | Có |
| Quản trị | File | REST |
| Offset source | File cục bộ | Topic Kafka |
| Hợp với | Demo, connector gắn với một máy | Production |

**Xử lý lỗi:**

| Cấu hình | Record lỗi | Đường dữ liệu | Hợp khi |
|---|---|---|---|
| `none` (mặc định) | Dừng task | Đứng tới khi có người xử lý | Dữ liệu mà bỏ sót một record là không chấp nhận được và cần người xem ngay |
| `all` không DLQ | Mất im lặng | Chạy tiếp | Gần như không bao giờ |
| `all` + DLQ (sink) | Vào DLQ có header | Chạy tiếp | Mặc định cho sink |

**Connect, Kafka Streams hay service:**

| Việc | Công cụ |
|---|---|
| Sao chép giữa Kafka và hệ thống có connector | Connect |
| Biến đổi nhẹ trên đường đi | SMT trong Connect |
| Biến đổi có trạng thái, join, gom nhóm giữa các topic | Kafka Streams |
| Logic nghiệp vụ, gọi API | Service với consumer/producer |

**Cây quyết định nhanh:**

```text
Cần đưa dữ liệu vào/ra Kafka?
├─ Có connector tin cậy cho hệ thống kia?   không → service tự viết (hoặc viết connector)
├─ Có logic nghiệp vụ / join / gọi API?     có    → service hoặc Kafka Streams; Connect chỉ để sao chép
└─ Dùng Connect
     ├─ distributed, ≥ 2 worker, topic nội bộ RF 3, REST chỉ trong mạng nội bộ
     ├─ converter khớp định dạng thật; schemas.enable=false cho JSON thường
     ├─ sink: tasks.max ≤ số partition; errors.tolerance=all + DLQ có header; ghi idempotent ở đích
     ├─ source: topic tạo trước hoặc topic.creation.default.*; theo dõi poll/write rate
     └─ cảnh báo: task FAILED, lag group connect-<tên>, DLQ có record
```

## 7. Góc phỏng vấn

Câu hỏi về Kafka Connect thường xuất hiện khi bàn về CDC hoặc đổ dữ liệu vào kho. Người phỏng vấn muốn thấy bạn hiểu Connect lưu tiến độ ở đâu và xử lý lỗi thế nào.

:::interview "Kafka Connect là gì? Khi nào bạn dùng nó thay vì viết consumer?"
**Cấu trúc câu trả lời:**

1. Framework có trong Kafka để sao chép dữ liệu vào (source) và ra (sink) Kafka bằng connector khai báo qua cấu hình.
2. Thành phần: worker (distributed, cùng `group.id`), connector chia việc thành task, converter cho định dạng, SMT cho biến đổi nhẹ.
3. Trạng thái nằm trong Kafka: `connect-configs`, `connect-offsets` (offset nguồn), `connect-status`; offset sink là consumer group `connect-<tên>`.
4. Dùng khi có connector tin cậy và việc chỉ là sao chép (CDC, đổ vào kho, Elasticsearch); không dùng khi có logic nghiệp vụ.
5. Xử lý lỗi: mặc định `errors.tolerance=none` làm task FAILED; sink production dùng `all` kèm DLQ có header ngữ cảnh.

**Điểm cộng:** Connect giao at-least-once nên đích cần ghi idempotent; source tạo topic bằng `topic.creation.default.*`; REST API không xác thực mặc định; API offset từ Kafka 3.6.

**Câu trả lời bị trừ điểm:** "Connect đảm bảo exactly-once nên không cần lo trùng" (chỉ đúng với một số source connector khi bật hỗ trợ exactly-once, không phải mặc định cho sink).
:::

:::interview "Sink connector của bạn dừng vì một record không đọc được. Bạn xử lý thế nào?"
**Trả lời:** task với `errors.tolerance=none` chuyển sang FAILED và không tự khởi động lại; restart sẽ gặp lại đúng record đó. Cách đúng là đổi cấu hình sang `errors.tolerance=all` kèm `errors.deadletterqueue.topic.name` và header ngữ cảnh rồi restart: record độc vào DLQ với thông tin topic, partition, offset, giai đoạn lỗi; các record khác được ghi. Sau đó xử lý DLQ (sửa dữ liệu, phát lại). Sửa offset qua REST API để bỏ qua record là phương án cuối, vì nó bỏ qua cả mọi record chưa commit nằm trước record độc; phải kiểm tra offset đã commit trước.

**Câu trả lời bị trừ điểm:** "xoá connector rồi tạo lại".
:::

## Key takeaways

- Kafka Connect sao chép dữ liệu vào/ra Kafka bằng connector khai báo; worker distributed lưu cấu hình, offset nguồn và trạng thái trong ba topic compact.
- Connector chia việc thành task; sink là consumer group `connect-<tên>`, `tasks.max` có ích tối đa bằng số partition.
- Converter phải khớp định dạng thật trong topic; SMT chỉ cho biến đổi nhẹ, không trạng thái.
- Mặc định `errors.tolerance=none` làm task FAILED và đứng im; sink production dùng `all` kèm DLQ có header ngữ cảnh.
- Source ghi vào topic chưa có thì kẹt mà vẫn RUNNING: tạo topic trước hoặc dùng `topic.creation.default.*`.
- REST API không có xác thực mặc định: chỉ mở trong mạng nội bộ, quản lý connector bằng cấu hình trong git.
