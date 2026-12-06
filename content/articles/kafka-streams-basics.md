---
id: art-kafka-streams-basics
slug: kafka-streams-basics
title: "Kafka Streams cơ bản: topology, KStream và KTable, state store và topic nội bộ"
summary: "Kafka Streams xử lý dữ liệu ngay trên Kafka bằng thư viện Java: topology, KStream và KTable, thao tác có và không trạng thái, repartition, state store và changelog, task, TopologyTestDriver."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 30
tags: [kafka, kafka-streams, ktable, state-store, topology, stream-processing]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-49, q-kafka-50]
relatedArticles: [kafka-exactly-once, kafka-storage-retention]
---

Khi cần "đếm số đơn đã thanh toán của mỗi khách" từ luồng sự kiện đơn hàng, cách đầu tiên nhiều người nghĩ tới là một consumer cộng dồn vào database. Nó chạy được, cho tới khi cần xử lý lại dữ liệu cũ, chạy nhiều instance, chịu được instance chết giữa chừng, hay join với luồng sự kiện khác. **Kafka Streams** là thư viện Java (không phải một cluster riêng) để viết những phép xử lý như vậy trực tiếp trên Kafka: lọc, biến đổi, gom nhóm, đếm, join, với trạng thái được lưu cục bộ và sao lưu vào Kafka. Bài này đi qua các khái niệm nền của Kafka Streams, với một ứng dụng đã chạy trên Kafka Streams 4.1.1.

## 1. Tổng quan: Kafka Streams là gì và khi nào dùng

Mục này trả lời: Kafka Streams giải quyết vấn đề gì, nó khác consumer tự viết và các hệ thống xử lý luồng khác ở đâu, và khi nào không nên dùng.

### 1.1 Vấn đề cần giải quyết

Đội loyalty của **ShopNow** cần một số liệu: số đơn đã thanh toán của mỗi khách, cập nhật gần như tức thì, để xếp hạng thành viên. Phiên bản đầu là một consumer Spring:

- **Cộng dồn trong database**: mỗi sự kiện `OrderPaid` chạy `UPDATE counts SET n = n + 1`. Khi consumer bị rebalance giữa lúc xử lý, một số sự kiện bị xử lý hai lần, số liệu bị đếm dư.
- **Tính lại là cả một dự án**: sau khi sửa một lỗi lọc sự kiện, đội muốn tính lại từ đầu; phải viết job riêng, xoá bảng, chạy lại, trong lúc đó số liệu sai.
- **Thứ tự theo khách bị mất**: sự kiện có key là `orderId`, nên các sự kiện của cùng một khách nằm rải trên nhiều partition và nhiều instance; hai instance cùng cập nhật một dòng của khách, gây tranh chấp khoá.
- **Database thành nút cổ chai**: giờ flash sale, mỗi sự kiện là một lời ghi database.
- **Muốn kết hợp với hồ sơ khách** (hạng thành viên hiện tại) thì phải gọi thêm một service cho mỗi sự kiện.

### 1.2 Kafka Streams là gì

**Kafka Streams** là một thư viện Java (artifact `org.apache.kafka:kafka-streams`) để viết ứng dụng đọc từ topic Kafka, xử lý, và ghi kết quả vào topic Kafka. Ứng dụng là một tiến trình Java bình thường (có thể là một Spring Boot app); muốn scale thì chạy thêm instance, không có cluster xử lý riêng nào phải vận hành.

Những gì thư viện lo cho bạn:

| Việc | Kafka Streams làm |
|---|---|
| Đọc, ghi, commit | Dùng consumer và producer bên trong, commit theo chu kỳ |
| Chia việc giữa các instance | Chia theo partition, như consumer group (dùng `application.id` làm `group.id`) |
| Trạng thái (đếm, gom nhóm) | Lưu cục bộ trong **state store** (RocksDB), sao lưu vào **changelog topic** |
| Đổi key để gom nhóm | Tự tạo **repartition topic** |
| Instance chết | Task chuyển sang instance khác, khôi phục state từ changelog |
| Exactly-once | Bật bằng một cấu hình (`exactly_once_v2`) |

Hai trừu tượng chính:

- **KStream**: luồng sự kiện, mỗi record là một sự việc độc lập ("đơn 5001 đã thanh toán").
- **KTable**: bảng trạng thái, mỗi record là **giá trị mới nhất** của một key ("khách c-901 có 2 đơn đã thanh toán").

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một dây chuyền phân loại thư trong bưu cục. Thư (record) chạy trên băng chuyền qua các trạm: trạm loại thư quảng cáo (filter), trạm dán nhãn mới theo tên người nhận thay vì mã bưu kiện (đổi key), trạm chuyển thư sang băng chuyền khác theo người nhận (repartition), và trạm cuối có một **bảng đếm** cho mỗi người nhận (state store). Mỗi khi bảng đếm thay đổi, một bản sao được ghi vào sổ lưu (changelog) để nếu trạm cháy, trạm mới dựng lại bảng đếm từ sổ. Muốn nhanh hơn thì mở thêm dây chuyền song song, mỗi dây chuyền lo một nhóm người nhận.

Phép so sánh đúng ở chỗ: xử lý theo từng bước, có trạng thái cục bộ, có bản sao lưu để khôi phục. Nó thiếu một điểm: trong Kafka Streams, "băng chuyền chuyển tiếp" cũng là một topic Kafka thật, nên đổi key có chi phí đọc ghi thêm.

**Vị trí trong hệ thống.**

```text
 Topic streams.order-events (key = orderId)                     Topic streams.paid-count-by-customer
            │                                                               ▲
            ▼                       Ứng dụng loyalty-paid-counter (2 instance)│
 ┌───────────────────────────────────────────────────────────────────────────┐
 │ Sub-topology 0: source → filter(PAID) → selectKey(customerId) → sink ─┐   │
 │                                                                       ▼   │
 │                         topic nội bộ ...-repartition (key = customerId)    │
 │                                                                       │   │
 │ Sub-topology 1: source ← ─────────────────────────────────────────────┘   │
 │                 → count() [state store RocksDB] → toStream → sink ────────┘
 │                         │ mỗi thay đổi                                    │
 └─────────────────────────┼─────────────────────────────────────────────────┘
                           ▼
                 topic nội bộ ...-changelog (compact): sao lưu state store
```

### 1.3 Dùng để làm gì

- **Lọc, biến đổi, định tuyến** sự kiện giữa các topic.
- **Gom nhóm và tổng hợp**: đếm, tổng, giá trị mới nhất theo key.
- **Tổng hợp theo cửa sổ thời gian**: số đơn mỗi 5 phút, doanh thu mỗi giờ.
- **Join**: luồng sự kiện với bảng (đơn hàng với hồ sơ khách), hai luồng với nhau trong một cửa sổ.
- **Dựng read model** sẵn trong Kafka để service khác đọc.
- **Tính lại từ đầu** bằng cách chạy lại ứng dụng trên dữ liệu còn trong topic.

### 1.4 Kafka Streams, consumer tự viết hay hệ thống xử lý luồng riêng

| Tiêu chí | Consumer tự viết | Kafka Streams | Flink / Spark Streaming |
|---|---|---|---|
| Triển khai | Service | Thư viện trong service | Cluster riêng |
| Trạng thái | Tự lo (database) | State store cục bộ + changelog | Có, quản lý bởi cluster |
| Đổi key, gom nhóm, join | Tự viết | Có sẵn | Có sẵn |
| Nguồn và đích | Bất kỳ | Kafka tới Kafka | Nhiều loại |
| Ngôn ngữ | Bất kỳ | Java/Kotlin/Scala (JVM) | Java, Scala, Python, SQL |
| Vận hành | Thấp | Thấp (như service) | Cao |

**Khi nào không dùng Kafka Streams:** việc chỉ là "đọc một sự kiện, gọi một API" (consumer thường đơn giản hơn); dữ liệu nguồn hoặc đích không phải Kafka; cần xử lý rất lớn với trạng thái hàng terabyte và nhiều loại nguồn (Flink hợp hơn); đội không dùng JVM.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [Lưu trữ và retention](kafka-storage-retention) (topic compact).

- **Mục 2**: thuật ngữ và mô hình tư duy "bảng và luồng là hai cách nhìn một dữ liệu".
- **Mục 3**: topology và sub-topology, thao tác không trạng thái, thao tác có trạng thái và repartition, state store và changelog, task và cách scale, commit và cache, đảm bảo xử lý.
- **Mục 4**: ứng dụng đếm đơn đã thanh toán của ShopNow, chạy và quan sát topic nội bộ, đọc state store bằng interactive query, join với hồ sơ khách, test bằng `TopologyTestDriver`, cấu hình production.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Topology** | Đồ thị các bước xử lý, từ source tới sink | filter → selectKey → count |
| **Sub-topology** | Phần topology nối liền nhau, tách ra ở repartition topic | Sub-topology 0 và 1 |
| **KStream** | Luồng record, mỗi record độc lập | Sự kiện đơn hàng |
| **KTable** | Bảng: record mới thay giá trị cũ của cùng key | Số đơn theo khách |
| **GlobalKTable** | Bảng được nạp **toàn bộ** vào mọi instance | Danh mục hạng thành viên |
| **State store** | Kho key-value cục bộ (mặc định RocksDB) cho thao tác có trạng thái | `paid-orders-per-customer` |
| **Changelog topic** | Topic compact sao lưu state store | `<app>-<store>-changelog` |
| **Repartition topic** | Topic trung gian khi đổi key trước khi gom nhóm/join | `<app>-<tên>-repartition` |
| **Task** | Đơn vị song song: một sub-topology cho một partition | `0_2` = sub-topology 0, partition 2 |
| **application.id** | Tên ứng dụng: làm `group.id`, tiền tố topic nội bộ, tên thư mục state | `loyalty-paid-counter` |
| **Serde** | Cặp serializer/deserializer | `Serdes.String()` |
| **Interactive query** | Đọc state store trực tiếp từ ứng dụng | `streams.store(...)` |

**Mô hình tư duy: luồng và bảng là hai cách nhìn cùng một dữ liệu.**

```text
 Luồng (KStream) "c-901 đã thanh toán đơn 5001", "c-901 đã thanh toán đơn 5002", "c-777 ... 5003"
        │ gom nhóm theo khách, đếm
        ▼
 Bảng (KTable)   c-901 → 1     rồi   c-901 → 2,   c-777 → 1
        │ mỗi lần bảng thay đổi là một sự kiện cập nhật
        ▼
 Luồng cập nhật  (c-901, 1), (c-901, 2), (c-777, 1)     ← toStream()

 - Luồng → bảng: tổng hợp (count, reduce, aggregate)
 - Bảng → luồng: changelog của bảng (toStream), cũng chính là thứ được ghi vào changelog topic
 - Topic compact của Kafka là cách lưu một bảng: giữ giá trị mới nhất theo key
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế: topology, thao tác không trạng thái, thao tác có trạng thái và repartition, state store và changelog, task và scale, commit và cache, và đảm bảo xử lý.

### 3.1 Topology và sub-topology

Ứng dụng Streams được mô tả bằng DSL (`StreamsBuilder`), từ đó thư viện dựng **topology**. `topology.describe()` in ra cấu trúc. Với ứng dụng đếm đơn của ShopNow (mục 4.1), kết quả thật trên Kafka Streams 4.1.1 là:

```text
Sub-topology: 0
  Source: KSTREAM-SOURCE-0000000000 (topics: [streams.order-events])
  Processor: KSTREAM-FILTER-0000000001
  Processor: KSTREAM-KEY-SELECT-0000000002
  Processor: paid-orders-per-customer-repartition-filter
  Sink: paid-orders-per-customer-repartition-sink (topic: paid-orders-per-customer-repartition)
Sub-topology: 1
  Source: paid-orders-per-customer-repartition-source (topics: [paid-orders-per-customer-repartition])
  Processor: KSTREAM-AGGREGATE-0000000003 (stores: [paid-orders-per-customer])
  Processor: KTABLE-TOSTREAM-0000000007
  Sink: KSTREAM-SINK-0000000008 (topic: streams.paid-count-by-customer)
```

Topology bị chia làm **hai sub-topology** ở chỗ đổi key: dữ liệu đi qua một topic trung gian. Tên các node mặc định có số thứ tự (`KSTREAM-FILTER-0000000001`); thêm một bước vào giữa topology sẽ làm số thứ tự của các node sau thay đổi, kéo theo tên topic nội bộ và store nếu chúng không được đặt tên tường minh (mục 5.4).

**Hệ quả thực tế:** đọc `describe()` để biết ứng dụng tạo topic nội bộ nào; đặt tên tường minh cho mọi bước có trạng thái.

### 3.2 Thao tác không trạng thái

Mỗi record được xử lý độc lập, không cần nhớ gì:

| Thao tác | Làm gì | Đổi key? |
|---|---|---|
| `filter`, `filterNot` | Giữ hoặc bỏ record | Không |
| `mapValues`, `flatMapValues` | Đổi value | Không |
| `map`, `flatMap`, `selectKey` | Đổi key (và value) | **Có** |
| `peek` | Nhìn (log, metric) mà không đổi | Không |
| `split().branch(...)` | Chia thành nhiều luồng theo điều kiện | Không |
| `merge` | Gộp hai luồng | Không |
| `to` | Ghi ra topic | |

Phân biệt `mapValues` và `map` quan trọng: `mapValues` giữ key nên không cần repartition; `map`/`selectKey` đánh dấu luồng là "key đã đổi", và bước có trạng thái kế tiếp sẽ phải repartition. Dùng `map` khi chỉ cần đổi value là tốn thêm một topic không cần thiết.

**Hệ quả thực tế:** ưu tiên `mapValues` khi không đổi key; mọi thao tác không trạng thái đều rẻ và không cần topic nội bộ.

### 3.3 Thao tác có trạng thái và repartition

Gom nhóm (`groupByKey`, `groupBy`) rồi tổng hợp (`count`, `reduce`, `aggregate`), join, và tổng hợp theo cửa sổ đều cần **mọi record cùng key nằm ở cùng một task**. Kafka đảm bảo điều đó chỉ khi key của record trùng với key dùng để chia partition.

Trong ví dụ của ShopNow, sự kiện có key là `orderId`, nhưng cần đếm theo `customerId`. Sau `selectKey(customerId)`, hai sự kiện của khách c-901 có thể nằm ở hai partition khác nhau của topic gốc. Streams giải quyết bằng **repartition**: ghi các record (với key mới) vào một topic trung gian, để Kafka chia lại theo key mới; sub-topology thứ hai đọc topic đó và đếm.

Đã chạy thử: Streams tự tạo `loyalty-paid-counter-paid-orders-per-customer-repartition` (3 partition, bằng topic nguồn) với cấu hình `cleanup.policy=delete`, `retention.ms=-1`, `segment.bytes=52428800`. Retention vô hạn nhưng Streams **tự xoá** phần dữ liệu đã xử lý xong (gọi API xoá record tới offset đã commit), nên topic không phình mãi. Streams tạo topic nội bộ bằng admin client, kể cả khi broker tắt tự tạo topic.

Cái giá của repartition: mỗi record được ghi và đọc thêm một lần qua Kafka, thêm độ trễ và dung lượng. Nếu topic nguồn đã có key đúng (sự kiện của loyalty có key là `customerId` ngay từ producer), `groupByKey` không cần repartition.

**Hệ quả thực tế:** chọn key của topic nguồn theo cách nó sẽ được gom nhóm nếu có thể; khi phải đổi key, chấp nhận repartition và đặt tên cho nó.

### 3.4 State store và changelog

Thao tác có trạng thái lưu kết quả trong **state store**, mặc định là RocksDB trên đĩa cục bộ (thư mục `state.dir`, trong đó mỗi task một thư mục con). Đã xem thư mục state của ứng dụng thử nghiệm: `0_0`, `0_1`, `0_2`, `1_0`, `1_1`, `1_2` (một thư mục mỗi task) và file `kafka-streams-process-metadata`.

Mỗi thay đổi của store được ghi vào **changelog topic** (compact). Đã thấy: `loyalty-paid-counter-paid-orders-per-customer-changelog`, 3 partition, `cleanup.policy=compact`. Khi một task chuyển sang instance khác (instance chết, scale thêm), instance mới **khôi phục** store bằng cách đọc changelog từ đầu tới cuối trước khi xử lý tiếp. Với store lớn, khôi phục có thể mất nhiều phút; **standby replica** (`num.standby.replicas`) giữ sẵn bản sao trên instance khác để chuyển nhanh.

State store đọc được từ bên ngoài topology bằng **interactive query**: đã thử đọc store `paid-orders-per-customer` của ứng dụng đang chạy, được `c-901=2`, `c-777=1` sau khoảng 4 giây kể từ lúc gửi sự kiện (gồm thời gian khởi động và rebalance). Mỗi instance chỉ có phần store của các task nó giữ; muốn đọc key bất kỳ phải biết instance nào giữ key đó (`queryMetadataForKey`) và gọi sang instance đó.

**Hệ quả thực tế:** state nằm cục bộ nên nhanh, nhưng phải có đĩa (và thời gian khôi phục); trên Kubernetes, dùng volume bền (StatefulSet) để tránh khôi phục lại toàn bộ mỗi lần pod khởi động lại.

### 3.5 Task và cách scale

Streams chia topology thành **task**: mỗi task là một sub-topology cho một partition. Với topic 3 partition và 2 sub-topology, ứng dụng có **6 task** (`0_0` tới `1_2`). Task được chia cho các **stream thread** của mọi instance cùng `application.id` (dùng cơ chế consumer group: đã thấy group `loyalty-paid-counter` trong `kafka-consumer-groups --list`).

| Muốn | Cách |
|---|---|
| Song song hơn trong một instance | `num.stream.threads` (mặc định 1) |
| Song song hơn giữa các máy | Chạy thêm instance cùng `application.id` |
| Giới hạn trên | Số task = số sub-topology × số partition của topic nguồn |

Instance thứ ba với 6 task vẫn có việc; instance thứ bảy (khi mỗi instance một thread) sẽ đứng không. Muốn song song hơn nữa phải tăng partition của topic nguồn (và topic repartition theo đó), với mọi hệ quả về thứ tự theo key.

**Hệ quả thực tế:** chọn số partition của topic nguồn theo mức song song cần cho Streams; scale bằng thêm instance tới số task.

### 3.6 Commit và cache

Mặc định (đọc từ `StreamsConfig` 4.1.1):

| Cấu hình | Mặc định | Ý nghĩa |
|---|---|---|
| `processing.guarantee` | `at_least_once` | Mức đảm bảo |
| `commit.interval.ms` | 30.000 (100 khi bật exactly-once) | Chu kỳ commit offset, flush store |
| `num.stream.threads` | 1 | Số thread xử lý mỗi instance |
| `statestore.cache.max.bytes` | 10.485.760 (10 MB) | Cache gộp cập nhật trước khi ghi xuống store và gửi đi |

**Cache** gộp nhiều cập nhật của cùng key trong khoảng giữa hai lần commit: thay vì gửi (c-901, 1) rồi (c-901, 2), nó chỉ gửi (c-901, 2) khi flush. Đã thấy rõ điều này: với `TopologyTestDriver` (xử lý và đẩy kết quả sau từng record), output là `(c-901, 1), (c-901, 2), (c-777, 1)`; với ứng dụng chạy thật trên broker, output topic chỉ có `c-901 2` và `c-777 1`.

Điều này quan trọng cho người đọc output: **một KTable gửi đi bản cập nhật, không phải mọi sự kiện**; consumer phía sau phải coi mỗi record là "giá trị mới nhất của key", không phải "một lần thanh toán". Muốn thấy mọi cập nhật (ví dụ để debug), đặt `statestore.cache.max.bytes=0`; muốn ít cập nhật hơn (giảm tải cho downstream), tăng cache hoặc `commit.interval.ms`, hoặc dùng `suppress()` để chỉ gửi kết quả cuối của một cửa sổ.

**Hệ quả thực tế:** downstream của KTable xử lý theo kiểu "upsert theo key"; độ trễ của kết quả phụ thuộc vào `commit.interval.ms` và cache.

### 3.7 Đảm bảo xử lý

Với `at_least_once` (mặc định), khi một instance chết giữa hai lần commit, các record từ lần commit trước được xử lý lại: số đếm trong store có thể bị **cộng hai lần** cho các record đó, và output có thể có bản cập nhật lặp.

Với `processing.guarantee=exactly_once_v2`, Streams dùng transaction của Kafka: việc ghi output, ghi changelog và commit offset nằm trong **một transaction**; khi instance chết, transaction bị huỷ và store được khôi phục về đúng trạng thái đã commit. Cái giá: `commit.interval.ms` mặc định giảm còn 100 ms (nhiều transaction hơn), độ trễ cao hơn một chút, và consumer downstream phải đọc với `isolation.level=read_committed` để không thấy dữ liệu của transaction bị huỷ. Chi tiết cơ chế nằm trong bài [Exactly-once](kafka-exactly-once).

Exactly-once của Streams chỉ bao **trong Kafka** (đọc Kafka, ghi Kafka). Nếu topology gọi API ngoài (gửi email trong `peek`), tác động đó vẫn có thể xảy ra hai lần.

Sơ đồ dưới đây theo một sự kiện `OrderPaid` đi qua ứng dụng đếm đơn và cách nó được khôi phục khi instance chết.

```flow
title: Một OrderPaid đi qua hai sub-topology, state store và changelog
actors: streams.order-events, Instance A (task 0_1 và 1_2), Repartition và changelog topic, Instance B
streams.order-events -> Instance A (task 0_1 và 1_2): 5002 → c-901,PAID (partition 1) | Task 0_1: filter giữ PAID, selectKey đổi key thành c-901.
Instance A (task 0_1 và 1_2) -> Repartition và changelog topic: ghi (c-901, ...) vào repartition | Kafka chia theo key mới: c-901 vào partition 2.
Repartition và changelog topic -> Instance A (task 0_1 và 1_2): task 1_2 đọc (c-901, ...)
Instance A (task 0_1 và 1_2) -> Instance A (task 0_1 và 1_2): count trong RocksDB: c-901 từ 1 thành 2 | Cache gộp cập nhật tới lần commit kế tiếp.
Instance A (task 0_1 và 1_2) -> Repartition và changelog topic: commit: ghi changelog (c-901, 2), output (c-901, 2), commit offset
Instance A (task 0_1 và 1_2) -x Instance A (task 0_1 và 1_2): instance chết
Repartition và changelog topic -> Instance B: rebalance: B nhận task 1_2, đọc changelog partition 2 để dựng lại store | Khôi phục xong mới xử lý tiếp.
Instance B -> Instance B: tiếp tục từ offset đã commit của repartition topic
note: at_least_once: record sau lần commit cuối được xử lý lại; exactly_once_v2: changelog, output và offset commit cùng transaction
```

**Hệ quả thực tế:** chọn `exactly_once_v2` khi số liệu tổng hợp phải chính xác (tiền, điểm); `at_least_once` khi lệch nhỏ chấp nhận được và cần độ trễ thấp.

## 4. Sử dụng trong thực tế

Mục này sửa năm vấn đề của ShopNow ở mục 1.1. Code dùng Java 21 và Kafka Streams 4.1.1; ứng dụng đã chạy trên broker Kafka 4.1.1 một node.

### 4.1 Ứng dụng đếm đơn đã thanh toán theo khách

Bối cảnh: thay consumer cộng dồn trong database. Sự kiện trong `streams.order-events` có key `orderId`, value dạng `customerId,status,amountVnd` (giữ đơn giản cho ví dụ; thực tế dùng JSON hoặc Avro với serde tương ứng).

```java
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.*;
import org.apache.kafka.streams.kstream.*;

public final class PaidOrdersTopology {

    public static Topology build() {
        StreamsBuilder b = new StreamsBuilder();
        KStream<String, String> orders =
                b.stream("streams.order-events", Consumed.with(Serdes.String(), Serdes.String()));

        orders.filter((orderId, v) -> v.split(",")[1].equals("PAID"))
              .selectKey((orderId, v) -> v.split(",")[0])               // đổi key sang customerId → repartition
              .groupByKey(Grouped.with("paid-by-customer", Serdes.String(), Serdes.String()))
              .count(Materialized.as("paid-orders-per-customer"))       // tên store → tên changelog
              .toStream()
              .to("streams.paid-count-by-customer", Produced.with(Serdes.String(), Serdes.Long()));
        return b.build();
    }
}
```

Khởi động:

```java
Properties p = new Properties();
p.put(StreamsConfig.APPLICATION_ID_CONFIG, "loyalty-paid-counter");     // group.id, tiền tố topic nội bộ
p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "kafka-1:9092,kafka-2:9092");
p.put(StreamsConfig.STATE_DIR_CONFIG, "/var/lib/loyalty-streams");      // đĩa bền
p.put(StreamsConfig.REPLICATION_FACTOR_CONFIG, 3);                       // RF cho topic nội bộ
p.put(StreamsConfig.PROCESSING_GUARANTEE_CONFIG, StreamsConfig.EXACTLY_ONCE_V2);   // điểm thưởng: phải chính xác
p.put(StreamsConfig.consumerPrefix(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG), "earliest");

KafkaStreams streams = new KafkaStreams(PaidOrdersTopology.build(), p);
streams.setUncaughtExceptionHandler(ex ->
        StreamsUncaughtExceptionHandler.StreamThreadExceptionResponse.REPLACE_THREAD);
Runtime.getRuntime().addShutdownHook(new Thread(() -> streams.close(Duration.ofSeconds(30))));
streams.start();
```

So với phiên bản consumer + database:

- **Không đếm dư** khi rebalance: với `exactly_once_v2`, store, changelog và offset đi cùng transaction.
- **Mọi sự kiện của một khách vào cùng task** nhờ repartition: không còn tranh chấp giữa các instance.
- **Không ghi database cho mỗi sự kiện**: đếm trong RocksDB cục bộ; downstream đọc topic output.

Với ứng dụng thử nghiệm (không đặt tên `Grouped`), topic repartition có tên `loyalty-paid-counter-paid-orders-per-customer-repartition` (Streams lấy tên store); với `Grouped.with("paid-by-customer", ...)` như trên, tên là `loyalty-paid-counter-paid-by-customer-repartition`.

### 4.2 Chạy và quan sát topic nội bộ

Bối cảnh: sau khi deploy, kiểm tra ứng dụng đã tạo gì trên cluster.

```bash
kafka-topics.sh --bootstrap-server kafka:9092 --list | grep loyalty-paid-counter
kafka-topics.sh --bootstrap-server kafka:9092 --describe \
  --topic loyalty-paid-counter-paid-orders-per-customer-changelog
kafka-consumer-groups.sh --bootstrap-server kafka:9092 --describe --group loyalty-paid-counter
```

Kết quả thử nghiệm:

```text
loyalty-paid-counter-paid-orders-per-customer-changelog    PartitionCount: 3  cleanup.policy=compact
loyalty-paid-counter-paid-orders-per-customer-repartition  PartitionCount: 3  cleanup.policy=delete, retention.ms=-1
```

Và output topic (đọc bằng `LongDeserializer` vì value là `Long`):

```bash
kafka-console-consumer.sh --bootstrap-server kafka:9092 --topic streams.paid-count-by-customer \
  --from-beginning --property print.key=true \
  --value-deserializer org.apache.kafka.common.serialization.LongDeserializer
# c-901   2
# c-777   1
```

Trạng thái của ứng dụng đi qua `CREATED → REBALANCING → RUNNING`, và khi đóng là `PENDING_SHUTDOWN → NOT_RUNNING` (đã in bằng `setStateListener`). Readiness probe của ứng dụng Streams nên dựa vào trạng thái `RUNNING`.

Nếu cluster dùng ACL, ứng dụng cần quyền tạo và ghi các topic có tiền tố `loyalty-paid-counter-`, quyền đọc topic nguồn, quyền ghi topic output, và quyền trên group `loyalty-paid-counter` (bài [Bảo mật Kafka cơ bản](kafka-security-basics)).

### 4.3 Đọc state store bằng interactive query

Bối cảnh: API hạng thành viên cần số đơn của một khách ngay lập tức, không muốn đọc lại cả topic output.

```java
ReadOnlyKeyValueStore<String, Long> store = streams.store(
        StoreQueryParameters.fromNameAndType("paid-orders-per-customer",
                QueryableStoreTypes.keyValueStore()));
Long count = store.get("c-901");     // 2 trong thử nghiệm
```

Với nhiều instance, mỗi instance chỉ giữ một phần:

```java
KeyQueryMetadata meta = streams.queryMetadataForKey(
        "paid-orders-per-customer", "c-901", Serdes.String().serializer());
HostInfo owner = meta.activeHost();                        // instance đang giữ key này
// nếu owner là chính mình: đọc store; nếu không: gọi HTTP sang owner (cấu hình application.server)
```

Mỗi instance khai báo địa chỉ của nó bằng `application.server=host:port` để các instance biết nhau. Trong lúc rebalance hoặc khôi phục, store có thể tạm thời không đọc được (ném `InvalidStateStoreException`); API cần thử lại hoặc trả lỗi tạm thời.

Interactive query hợp với tra cứu theo key; nếu cần truy vấn phức tạp (lọc, sắp xếp nhiều điều kiện), ghi output vào database bằng sink connector (bài [Kafka Connect](kafka-connect-basics)) rồi truy vấn ở đó.

### 4.4 Join với hồ sơ khách

Bối cảnh: sửa vấn đề "gọi service hồ sơ khách cho mỗi sự kiện". Hồ sơ khách (hạng hiện tại) có trong topic compact `customers.profiles.v1`, key là `customerId`.

```java
KTable<String, String> profiles = b.table("customers.profiles.v1",
        Consumed.with(Serdes.String(), Serdes.String()),
        Materialized.as("customer-profiles"));

orders.filter((orderId, v) -> v.split(",")[1].equals("PAID"))
      .selectKey((orderId, v) -> v.split(",")[0])               // key = customerId để join với bảng
      .join(profiles,
            (order, profile) -> order + "," + tierOf(profile),  // gắn hạng thành viên vào sự kiện
            Joined.with(Serdes.String(), Serdes.String(), Serdes.String(), "paid-join-profile"))
      .to("loyalty.paid-orders-enriched.v1");
```

KStream–KTable join tra bảng **cục bộ** (store `customer-profiles`, dựng từ topic compact) cho mỗi sự kiện: không có lời gọi mạng tới service khác. Vì `selectKey` đứng trước join, Streams vẫn tạo một repartition topic cho phía luồng; đã kiểm tra bằng `describe()`: topology có thêm `paid-join-profile-repartition` (tên lấy từ `Joined`), bên cạnh `paid-by-customer-repartition` của phép đếm. Điều kiện: hai bên được chia partition giống nhau (cùng key, cùng số partition); nếu không, Streams báo lỗi khi khởi động hoặc cần repartition. Nếu bảng nhỏ và không cùng số partition, dùng `GlobalKTable` (mỗi instance nạp toàn bộ bảng).

Join trả kết quả theo **giá trị bảng tại thời điểm sự kiện được xử lý**: khi xử lý lại dữ liệu cũ, hạng thành viên là hạng hiện tại của bảng, không phải hạng lúc sự kiện xảy ra.

### 4.5 Test bằng TopologyTestDriver

Bối cảnh: test topology không cần broker, chạy trong mili giây.

```java
@Test
void countsPaidOrdersPerCustomer() {
    Properties p = new Properties();
    p.put(StreamsConfig.APPLICATION_ID_CONFIG, "test");
    p.put(StreamsConfig.BOOTSTRAP_SERVERS_CONFIG, "dummy:1234");          // không kết nối thật

    try (var driver = new TopologyTestDriver(PaidOrdersTopology.build(), p)) {
        var in = driver.createInputTopic("streams.order-events", new StringSerializer(), new StringSerializer());
        var out = driver.createOutputTopic("streams.paid-count-by-customer", new StringDeserializer(), new LongDeserializer());

        in.pipeInput("5001", "c-901,PLACED,450000");                          // bị lọc
        in.pipeInput("5001", "c-901,PAID,450000");
        in.pipeInput("5002", "c-901,PAID,120000");
        in.pipeInput("5003", "c-777,PAID,99000");

        assertThat(out.readKeyValuesToList()).containsExactly(
                KeyValue.pair("c-901", 1L), KeyValue.pair("c-901", 2L), KeyValue.pair("c-777", 1L));
        assertThat(driver.<String, Long>getKeyValueStore("paid-orders-per-customer").get("c-901")).isEqualTo(2L);
    }
}
```

Kết quả chạy thật đúng như khẳng định trên: output `[KeyValue(c-901, 1), KeyValue(c-901, 2), KeyValue(c-777, 1)]`, store `c-901=2`. `TopologyTestDriver` (artifact `kafka-streams-test-utils`) chạy topology đồng bộ, không có cache gộp và không có repartition thật, nên output có **mọi** bản cập nhật. Đó là khác biệt so với chạy trên broker (mục 3.6): test khẳng định logic, còn số lượng bản cập nhật ở output không nên là điều khẳng định trong test tích hợp.

Thời gian trong test được điều khiển: `pipeInput` nhận timestamp, `driver.advanceWallClockTime()` cho punctuation; nhờ vậy test được cả logic theo cửa sổ thời gian mà không phải chờ thật.

### 4.6 Cấu hình cho production

Bối cảnh: đưa ứng dụng lên production với 3 instance trên Kubernetes.

```properties
application.id=loyalty-paid-counter
bootstrap.servers=kafka-1:9092,kafka-2:9092,kafka-3:9092
processing.guarantee=exactly_once_v2
replication.factor=3                       # topic nội bộ (changelog, repartition)
num.stream.threads=2
num.standby.replicas=1                     # bản sao store sẵn sàng trên instance khác
state.dir=/var/lib/loyalty-streams         # volume bền của StatefulSet
application.server=${POD_IP}:8080          # cho interactive query giữa các instance
statestore.cache.max.bytes=52428800
```

Các điểm cần chú ý:

- **StatefulSet với volume bền**: pod khởi động lại giữ được RocksDB, chỉ cần đọc phần changelog mới; với `emptyDir`, mỗi lần khởi động lại là khôi phục toàn bộ.
- **Standby replica**: khi một pod chết, task chuyển sang pod đã có bản sao, gần như không phải khôi phục.
- **Đổi `application.id` là tạo một ứng dụng mới**: group mới, topic nội bộ mới, đọc lại từ đầu (theo `auto.offset.reset`). Đây cũng là cách tính lại từ đầu có kiểm soát (sự cố "tính lại là cả một dự án"): chạy song song bản mới với `application.id` mới và output topic mới, so sánh, rồi chuyển downstream sang.
- **Công cụ reset**: `kafka-streams-application-reset.sh` đặt lại offset của topic nguồn và xoá topic nội bộ của một `application.id` (ứng dụng phải dừng), kèm xoá thư mục state cục bộ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đến từ việc coi Streams là "consumer có thêm vài hàm tiện".

### 5.1 Đổi key không cần thiết

- **Triệu chứng:** ứng dụng tạo nhiều topic repartition; độ trễ và dung lượng gấp đôi.
- **Nguyên nhân:** dùng `map` khi chỉ đổi value; hoặc topic nguồn có key khác key gom nhóm (mục 3.2, 3.3).
- **Cách phát hiện:** `topology.describe()` có nhiều `-repartition`; topic nội bộ lạ trên cluster.
- **Cách sửa:** `mapValues` thay cho `map` khi không đổi key; chọn key của topic nguồn theo nhu cầu gom nhóm.

### 5.2 Coi output của KTable là luồng sự kiện

- **Triệu chứng:** downstream đếm số record trong output để ra "số lần thanh toán" và ra số sai; số bản cập nhật thay đổi theo cache và chu kỳ commit.
- **Nguyên nhân:** output của KTable là các bản cập nhật giá trị mới nhất, bị cache gộp (mục 3.6).
- **Cách phát hiện:** so số record output với số sự kiện nguồn.
- **Cách sửa:** downstream upsert theo key; muốn luồng sự kiện thì xử lý trên KStream, không phải KTable.

### 5.3 Khôi phục state rất lâu sau mỗi lần deploy

- **Triệu chứng:** mỗi lần deploy, ứng dụng ở `REBALANCING` nhiều phút; lag tăng vọt.
- **Nguyên nhân:** state dir không bền (`emptyDir`, container mới), phải đọc lại toàn bộ changelog; không có standby replica (mục 3.4).
- **Cách phát hiện:** metric `restore-rate` và thời gian ở trạng thái `REBALANCING`; log "Restoration in progress".
- **Cách sửa:** volume bền; `num.standby.replicas=1`; deploy cuốn chiếu từng pod.

### 5.4 Thêm một bước làm mất state

- **Triệu chứng:** sau khi thêm một `filter` vào giữa topology, số đếm bắt đầu lại từ 0; topic nội bộ mới xuất hiện, topic cũ bị bỏ.
- **Nguyên nhân:** tên store và topic nội bộ mặc định chứa số thứ tự node; thêm node làm đổi số (mục 3.1).
- **Cách phát hiện:** so `describe()` trước và sau thay đổi; topic nội bộ cũ không còn được đọc.
- **Cách sửa:** đặt tên tường minh cho mọi store (`Materialized.as`), repartition (`Grouped.with(name, ...)`), join (`Joined.with(..., name)`).

### 5.5 Tác động ra ngoài trong topology

- **Triệu chứng:** email hoặc lời gọi API bị lặp sau rebalance, kể cả khi đã bật exactly-once.
- **Nguyên nhân:** exactly-once chỉ bao đọc/ghi Kafka; `peek` hoặc `foreach` gọi API ngoài bị chạy lại (mục 3.7).
- **Cách phát hiện:** log gọi API trùng ở thời điểm rebalance.
- **Cách sửa:** topology chỉ ghi Kafka; tác động ra ngoài do một consumer riêng có idempotency xử lý.

:::pitfall Đổi application.id để sửa lỗi
Đổi `application.id` làm ứng dụng bắt đầu như mới: group mới, topic nội bộ mới, và nếu `auto.offset.reset` là `latest` (mặc định của consumer) thì bỏ qua toàn bộ dữ liệu cũ, mất hết số đếm. Đổi `application.id` chỉ khi chủ đích tính lại, với `earliest`, output topic mới, và kế hoạch chuyển downstream.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi dùng Kafka Streams.

**Thao tác:**

| Loại | Ví dụ | Topic nội bộ | Cần state |
|---|---|---|---|
| Không trạng thái, giữ key | `filter`, `mapValues` | Không | Không |
| Không trạng thái, đổi key | `map`, `selectKey` | Repartition nếu có bước có trạng thái sau | Không |
| Có trạng thái | `count`, `aggregate`, `join`, cửa sổ | Changelog (+ repartition nếu key đổi) | Có |

**Đảm bảo xử lý:**

| | `at_least_once` | `exactly_once_v2` |
|---|---|---|
| Số liệu khi instance chết | Có thể đếm dư | Chính xác (trong Kafka) |
| Commit mặc định | 30 giây | 100 ms |
| Downstream | Đọc bình thường | `read_committed` |
| Hợp khi | Thống kê chấp nhận lệch nhỏ | Tiền, điểm, tồn kho |

**KTable hay GlobalKTable cho join:**

| | KTable | GlobalKTable |
|---|---|---|
| Dữ liệu trên mỗi instance | Một phần (theo partition) | Toàn bộ |
| Yêu cầu partition | Cùng key và cùng số partition với luồng | Không |
| Hợp với | Bảng lớn | Bảng nhỏ (danh mục, cấu hình) |

**Cây quyết định nhanh:**

```text
Cần xử lý dữ liệu từ Kafka?
├─ Đọc rồi gọi API / ghi hệ thống ngoài            → consumer thường (hoặc Connect sink)
├─ Kafka tới Kafka: lọc, biến đổi                   → Streams, thao tác không trạng thái
├─ Đếm, tổng, giá trị mới nhất, join, cửa sổ        → Streams có trạng thái
│    ├─ key nguồn khác key gom nhóm → repartition (đặt tên)
│    ├─ đặt tên mọi store/repartition/join
│    ├─ số liệu phải chính xác → exactly_once_v2
│    └─ production: volume bền, standby replica, RF 3 cho topic nội bộ
└─ Nguồn/đích đa dạng, state rất lớn, không JVM      → Flink hoặc hệ thống xử lý luồng khác
```

## 7. Góc phỏng vấn

Câu hỏi về Kafka Streams thường xuất hiện khi bàn về "tính số liệu realtime" hoặc "KStream và KTable khác gì". Người phỏng vấn muốn thấy bạn hiểu state nằm ở đâu và vì sao có topic nội bộ.

:::interview "KStream và KTable khác nhau thế nào? Kafka Streams lưu trạng thái ở đâu?"
**Cấu trúc câu trả lời:**

1. KStream là luồng sự kiện độc lập; KTable là bảng, record mới thay giá trị cũ của cùng key. Luồng gom nhóm thành bảng; thay đổi của bảng là một luồng (changelog).
2. Trạng thái nằm trong state store cục bộ (RocksDB) của từng task, sao lưu vào changelog topic compact; instance chết thì task chuyển đi và store được dựng lại từ changelog.
3. Đổi key trước khi gom nhóm tạo repartition topic để mọi record cùng key về một task.
4. Scale theo task: số sub-topology × số partition; thêm instance cùng `application.id`.
5. Mặc định at-least-once; `exactly_once_v2` dùng transaction cho output, changelog và offset.

**Điểm cộng:** cache gộp cập nhật nên output KTable không phải mọi sự kiện; standby replica và volume bền để khôi phục nhanh; đặt tên store để thay đổi topology không mất state; `TopologyTestDriver`.

**Câu trả lời bị trừ điểm:** "Kafka Streams là cluster riêng như Spark".
:::

:::interview "Cần đếm số đơn đã thanh toán theo khách, nhưng sự kiện có key là orderId. Kafka Streams làm gì?"
**Trả lời:** sau `filter` giữ `PAID`, dùng `selectKey` đổi key sang `customerId` rồi `groupByKey().count()`. Vì key đã đổi, các sự kiện của một khách có thể nằm ở nhiều partition, nên Streams tự ghi chúng vào một repartition topic để Kafka chia lại theo `customerId`, rồi một sub-topology khác đọc và đếm trong state store, sao lưu vào changelog. Topology vì thế có hai sub-topology, và mỗi record được ghi đọc thêm một lần. Nếu có thể, cho producer gửi với key là `customerId` để bỏ bước repartition; và đặt tên cho repartition và store để thay đổi topology sau này không làm mất state.

**Câu trả lời bị trừ điểm:** "count theo customerId trực tiếp trên stream gốc".
:::

## Key takeaways

- Kafka Streams là thư viện Java xử lý Kafka tới Kafka; scale bằng chạy thêm instance cùng `application.id`, tối đa bằng số task.
- KStream là luồng sự kiện, KTable là giá trị mới nhất theo key; output của KTable là bản cập nhật bị cache gộp, không phải mọi sự kiện.
- Đổi key trước khi gom nhóm tạo repartition topic; trạng thái nằm trong RocksDB cục bộ và được sao lưu vào changelog topic compact.
- Đặt tên mọi store, repartition và join để thay đổi topology không làm mất state.
- Mặc định at-least-once; dùng `exactly_once_v2` cho số liệu phải chính xác, và giữ tác động ra ngoài khỏi topology.
- Production cần volume bền, standby replica và RF 3 cho topic nội bộ; test logic bằng TopologyTestDriver.
