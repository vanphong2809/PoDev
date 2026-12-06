---
id: art-kafka-consumer-poll-loop
slug: kafka-consumer-poll-loop
title: "Vòng poll của KafkaConsumer: fetch, max.poll.records, thread, pause và dừng sạch"
summary: "KafkaConsumer hoạt động quanh vòng poll: fetch lấy dữ liệu thế nào, max.poll.records, fetch.min.bytes và độ trễ, vì sao consumer không an toàn đa luồng, subscribe và assign, pause/resume, wakeup và close."
topic: kafka
subtopic: "Nền tảng"
level: basic
readTimeMin: 30
tags: [kafka, consumer, poll, kafka-clients, threading, backpressure]
updatedAt: 2026-11-28
relatedQuestions: [q-kafka-41, q-kafka-42]
relatedArticles: [kafka-offset-commit, kafka-consumer-rebalancing]
---

Mọi consumer Kafka, kể cả `@KafkaListener` của Spring, đều xoay quanh một vòng lặp đơn giản: gọi `poll()`, xử lý các record nhận được, lặp lại. Nhưng bên trong `poll()` có nhiều việc hơn vẻ ngoài: nó gửi heartbeat ngầm, tham gia rebalance, commit offset tự động, và lấy dữ liệu theo những quy tắc quyết định độ trễ và thông lượng. Và vì consumer **không an toàn khi dùng từ nhiều thread**, cách bạn tổ chức thread quanh vòng poll quyết định consumer có xử lý đúng, có mất message khi deploy, có dừng được sạch sẽ hay không. Bài này mở vòng poll ra với số liệu đo trên `kafka-clients` 4.1.1.

## 1. Tổng quan: vòng poll là gì và vì sao cần hiểu nó

Mục này trả lời: consumer làm gì trong một lần `poll()`, vì sao cần biết điều đó, và các mô hình thread phổ biến quanh vòng poll.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có vài consumer viết bằng client gốc (`KafkaConsumer`), không qua Spring: một job đồng bộ dữ liệu sang kho phân tích, một công cụ dọn dữ liệu, một service xuất hoá đơn. Đội gặp các vấn đề sau:

- **`ConcurrentModificationException`.** Một kỹ sư cho thread pool gọi `consumer.commitSync()` từ thread xử lý trong khi thread chính đang `poll()`. Consumer ném lỗi "KafkaConsumer is not safe for multi-threaded access".
- **Độ trễ 500 ms không rõ lý do.** Job phân tích đặt `fetch.min.bytes` lớn để "tối ưu thông lượng", rồi một dashboard realtime dùng chung cấu hình đó; mỗi sự kiện tới trễ nửa giây.
- **Xử lý một lô mất quá lâu.** Mỗi lần poll trả 500 record, mỗi record gọi một API mất 1 giây; consumer bị loại khỏi group và rebalance liên tục.
- **Không tắt được consumer.** Lệnh dừng service chờ mãi vì thread chính đang kẹt trong `poll(Duration.ofMinutes(5))`; pod bị `SIGKILL`, offset chưa commit, lần sau xử lý lại.
- **Hàng đợi nội bộ phình to.** Service xuất hoá đơn đẩy record từ `poll()` sang một `ExecutorService` không giới hạn; khi API xuất hoá đơn chậm, hàng đợi lên hàng triệu phần tử và tràn bộ nhớ.
- **Công cụ dọn dữ liệu commit làm lệch offset của service thật** vì dùng nhầm `group.id` của service đó.

### 1.2 Vòng poll là gì

`KafkaConsumer` là client Java chính thức để đọc record. Cách dùng chuẩn:

```java
consumer.subscribe(List.of("order-events"));
while (running) {
    ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
    for (ConsumerRecord<String, String> r : records) {
        handle(r);
    }
    // commit (tự động hoặc thủ công)
}
consumer.close();
```

Một lần `poll(timeout)` làm nhiều việc:

1. **Tham gia group**: lần đầu, tìm group coordinator, gia nhập group, nhận partition được gán (rebalance). Các lần sau, xử lý rebalance nếu có.
2. **Commit tự động**: nếu `enable.auto.commit=true` (mặc định) và đã quá `auto.commit.interval.ms` (5 giây), commit offset của các record đã trả ở lần poll trước.
3. **Lấy dữ liệu**: trả record đã được tải sẵn trong bộ nhớ; nếu chưa có, gửi **fetch request** tới các broker leader và chờ, tối đa `timeout`.
4. **Trả về** tối đa `max.poll.records` record (mặc định 500), có thể từ nhiều partition.

Heartbeat được một thread nền gửi đều đặn, nhưng consumer phải gọi `poll()` lại trong `max.poll.interval.ms` (mặc định 5 phút), nếu không nó bị coi là chết và bị loại khỏi group (bài [Rebalance](kafka-consumer-rebalancing)).

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới một nhân viên kho đi lấy hàng bằng xe đẩy. Mỗi chuyến (một lần `poll()`), anh ta tới các kệ được giao (partition), lấy tối đa một số kiện nhất định (`max.poll.records`), đẩy về bàn và xử lý từng kiện. Trong lúc đi, anh ta báo cho quản lý "tôi vẫn đang làm" (heartbeat) và ghi vào sổ "đã lấy tới kiện số mấy" (commit). Nếu anh ta ngồi ở bàn quá lâu không đi chuyến mới (`max.poll.interval.ms`), quản lý giao kệ của anh cho người khác. Chỉ **một** người được đẩy chiếc xe đó: hai người cùng đẩy thì xe đổ.

Phép so sánh đúng ở chỗ: lấy hàng và xử lý xen kẽ trên cùng một người, xử lý chậm làm chuyến sau trễ. Nó thiếu một điểm: thực tế xe đẩy có "người chuẩn bị trước" (fetcher tải sẵn dữ liệu cho chuyến sau trong lúc bạn xử lý chuyến này).

**Vị trí trong hệ thống.**

```text
 Thread của bạn (thread duy nhất được chạm vào consumer)
 ┌───────────────────────────────────────────────────────────────────────────┐
 │ while (running):                                                          │
 │   poll(500ms) ── rebalance? ── auto commit? ── record có sẵn trong bộ nhớ? │
 │       │                                          │ không: gửi FetchRequest │
 │       ▼                                          ▼   (fetch.min.bytes,     │
 │   ≤ max.poll.records record                    chờ    fetch.max.wait.ms)   │
 │   xử lý (phải xong trước max.poll.interval.ms)                             │
 └───────────────────────────────────────────────────────────────────────────┘
  Thread nền heartbeat ── group coordinator (session.timeout.ms)
  Broker leader của mỗi partition ── trả dữ liệu theo batch (≤ max.partition.fetch.bytes mỗi partition)
```

### 1.3 Dùng để làm gì

Hiểu vòng poll giúp:

- **Chọn cấu hình fetch** theo nhu cầu độ trễ hoặc thông lượng.
- **Chọn kích thước lô** sao cho xử lý xong trước `max.poll.interval.ms`.
- **Tổ chức thread đúng**: consumer chỉ dùng từ một thread; song song bằng nhiều consumer hoặc bằng worker có kiểm soát.
- **Tạo áp lực ngược** (backpressure) bằng `pause()`/`resume()` thay vì hàng đợi không giới hạn.
- **Dừng consumer sạch sẽ** bằng `wakeup()` và `close()`.
- **Đọc không cần group** cho công cụ và test bằng `assign()`.

### 1.4 Các mô hình thread quanh vòng poll

| Mô hình | Cách làm | Ưu | Nhược |
|---|---|---|---|
| **Một consumer mỗi thread** | N thread, mỗi thread một `KafkaConsumer` cùng `group.id` | Đơn giản, giữ thứ tự theo partition, commit dễ | Song song tối đa bằng số partition |
| **Một consumer, xử lý trong cùng thread** | Vòng poll xử lý tuần tự | Đơn giản nhất | Một partition chậm làm chậm cả consumer |
| **Một consumer, nhiều worker** | Thread poll chuyển record sang worker; theo dõi offset đã xong để commit | Song song nhiều hơn số partition | Phức tạp: thứ tự, commit, backpressure, dừng sạch |

Spring Kafka dùng mô hình thứ nhất: `concurrency = 3` nghĩa là ba listener container, mỗi container một consumer và một thread (bài [Spring Kafka cơ bản](spring-kafka-basics)). Mô hình thứ ba chỉ nên dùng qua thư viện có sẵn (ví dụ Confluent Parallel Consumer) hoặc khi thật sự cần (bài [Bài toán thực tế](kafka-real-world-problems), mục 3.5).

**Khi nào không cần client gốc:** service Spring Boot thông thường dùng `@KafkaListener`, vì listener container đã làm vòng poll, commit, xử lý lỗi và dừng sạch. Client gốc hợp với công cụ, job, thư viện, hoặc khi cần kiểm soát hoàn toàn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kafka nhập môn](kafka-fundamentals), [Offset và commit](kafka-offset-commit).

- **Mục 2**: thuật ngữ và mô hình tư duy "một thread, một vòng lặp".
- **Mục 3**: bên trong `poll()`, fetch và các cấu hình độ trễ, `max.poll.records` và thời gian xử lý, vì sao consumer không an toàn đa luồng, subscribe và assign, pause/resume, wakeup và close.
- **Mục 4**: vòng poll hoàn chỉnh cho job xuất hoá đơn, chọn cấu hình fetch cho hai loại consumer, nhiều consumer theo partition, backpressure bằng pause, công cụ đọc bằng assign, dừng sạch trên Kubernetes.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Bài này không đi sâu vào commit offset (bài [Offset và commit](kafka-offset-commit)) và giao thức rebalance (bài [Rebalance](kafka-consumer-rebalancing)).

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy nền.

| Thuật ngữ | Giải thích | Mặc định (client 4.1.1) |
|---|---|---|
| **poll(timeout)** | Lấy record; chờ tối đa `timeout` nếu chưa có | |
| **max.poll.records** | Số record tối đa một lần poll trả về | 500 |
| **fetch.min.bytes** | Broker chờ tới khi có ít nhất chừng này byte mới trả lời fetch | 1 |
| **fetch.max.wait.ms** | Broker chờ tối đa chừng này nếu chưa đủ `fetch.min.bytes` | 500 |
| **max.partition.fetch.bytes** | Dữ liệu tối đa mỗi partition trong một fetch | 1.048.576 |
| **fetch.max.bytes** | Dữ liệu tối đa một fetch response | 52.428.800 |
| **max.poll.interval.ms** | Khoảng tối đa giữa hai lần poll trước khi bị loại khỏi group | 300.000 |
| **session.timeout.ms** | Không có heartbeat quá chừng này thì bị coi là chết | 45.000 |
| **enable.auto.commit** | Tự commit offset trong `poll()` | `true` |
| **group.protocol** | Giao thức group: `classic` hoặc `consumer` (KIP-848) | `classic` |
| **subscribe / assign** | Để group chia partition / tự chọn partition | |
| **pause / resume** | Ngừng / tiếp tục lấy dữ liệu từ partition mà vẫn giữ partition | |
| **wakeup()** | Hàm duy nhất gọi được từ thread khác: làm `poll()` đang chạy ném `WakeupException` | |

Các giá trị mặc định đọc trực tiếp từ `ConsumerConfig.configDef().defaultValues()` của `kafka-clients` 4.1.1.

**Mô hình tư duy: một thread sở hữu consumer, mọi thứ khác đi qua vòng lặp đó.**

```text
 Thread sở hữu consumer:  poll → xử lý → commit → poll → ...
     ▲ chỉ thread này được gọi poll, commit, seek, pause, resume, close
     │
 Thread khác: chỉ được gọi consumer.wakeup()
     (muốn commit, pause, dừng từ thread khác → gửi yêu cầu vào một hàng đợi,
      thread sở hữu đọc hàng đợi đó ở đầu mỗi vòng lặp)
```

## 3. Cơ chế hoạt động

Mục này đi qua bảy cơ chế, theo thứ tự chúng xuất hiện trong vòng đời một consumer.

### 3.1 Bên trong một lần poll

Khi gọi `poll(Duration.ofMillis(500))`:

1. **Kiểm tra thread**: nếu thread khác đang ở trong một lời gọi consumer, ném `ConcurrentModificationException` (mục 3.4).
2. **Phối hợp với group**: lần đầu tìm coordinator và gia nhập; nếu đang có rebalance, hoàn tất nó (gọi `ConsumerRebalanceListener`).
3. **Auto commit** (nếu bật và tới hạn): commit vị trí của các record đã trả ở lần poll trước.
4. **Trả dữ liệu có sẵn**: consumer có bộ đệm fetch; nếu đã có record tải trước, trả ngay tối đa `max.poll.records`.
5. **Fetch nếu cần**: gửi fetch request tới mỗi broker leader cho các partition được gán, từ **vị trí** (position) hiện tại của từng partition.
6. **Chờ** tới khi có dữ liệu hoặc hết `timeout`; rồi trả về (có thể rỗng).
7. **Tải trước**: sau khi trả record, consumer có thể gửi fetch tiếp cho lần poll sau trong lúc bạn xử lý.

Đã thử: `poll(Duration.ofSeconds(2))` trên topic không có dữ liệu mới trả về rỗng sau **2.002 ms**. Poll rỗng là bình thường, không phải lỗi.

Lần poll đầu tiên thường trả rỗng hoặc chậm hơn vì còn đang gia nhập group; đừng kết luận "topic không có dữ liệu" từ một lần poll.

**Hệ quả thực tế:** `poll()` là nơi mọi việc xảy ra (rebalance, commit, fetch); vòng lặp phải gọi nó đều đặn, với timeout ngắn (vài trăm mili giây) để vòng lặp còn kiểm tra được cờ dừng và việc khác.

### 3.2 Fetch và độ trễ

Broker trả lời một fetch request khi **một trong hai** điều kiện xảy ra: đã có ít nhất `fetch.min.bytes` dữ liệu mới, hoặc đã chờ `fetch.max.wait.ms`. Hai cấu hình này là đòn bẩy giữa độ trễ và hiệu quả:

| Cấu hình | Độ trễ | Số fetch request | Hợp với |
|---|---|---|---|
| `fetch.min.bytes=1` (mặc định) | Thấp nhất: trả ngay khi có 1 byte | Nhiều khi lưu lượng thấp | Xử lý realtime, thông báo |
| `fetch.min.bytes` lớn (ví dụ 100 KB) | Cao tới `fetch.max.wait.ms` khi lưu lượng thấp | Ít, mỗi fetch lớn | Job phân tích, sao chép lượng lớn |

Đo trên Kafka 4.1.1, gửi từng record một rồi đo thời gian từ lúc producer nhận ack tới lúc `poll()` trả record:

- `fetch.min.bytes=1`: **2–6 ms**.
- `fetch.min.bytes=100000`, `fetch.max.wait.ms=500`: **495–510 ms** (một lần 115 ms do fetch đang chờ sẵn từ trước).

Khi lưu lượng cao, `fetch.min.bytes` lớn được đáp ứng nhanh và độ trễ không tăng; chỉ khi lưu lượng thấp, nó mới gây chờ tới `fetch.max.wait.ms`. Đó chính là sự cố "dashboard trễ 500 ms" của ShopNow: cấu hình của job phân tích áp lên consumer cần độ trễ thấp.

Hai giới hạn kích thước: `max.partition.fetch.bytes` (1 MB mỗi partition) và `fetch.max.bytes` (50 MB mỗi response). Một batch lớn hơn giới hạn vẫn được trả nguyên để consumer tiến lên được (giới hạn là mềm), nên chúng không chặn record lớn nhưng quyết định bộ nhớ consumer cần.

**Hệ quả thực tế:** giữ mặc định cho consumer cần độ trễ thấp; tăng `fetch.min.bytes` chỉ cho consumer xử lý lượng lớn và chấp nhận chờ; không dùng chung cấu hình giữa hai loại.

### 3.3 max.poll.records và thời gian xử lý

`max.poll.records` giới hạn số record **mỗi lần poll trả về**, không ảnh hưởng tới lượng dữ liệu fetch (fetch vẫn lấy theo byte, phần thừa nằm trong bộ đệm cho lần poll sau).

Đã thử: 1.200 record trên topic 3 partition, `max.poll.records` mặc định: các lần poll trả **500, 500, 200**. Với `max.poll.records=50`, lần poll đầu trả **50** record, tất cả từ **một** partition (consumer trả hết record có sẵn của một partition trước khi sang partition khác trong cùng lần poll).

Ràng buộc quan trọng: xử lý một lô phải xong trước `max.poll.interval.ms`:

```text
 max.poll.records × thời gian xử lý mỗi record (trường hợp xấu)  <  max.poll.interval.ms (có dư)
 Ví dụ xuất hoá đơn: 500 × 1 s = 500 s  >  300 s   → bị loại khỏi group, rebalance, xử lý lại
 Sửa:                 50 × 1 s =  50 s  <  300 s   → an toàn
```

Đây là sự cố "rebalance liên tục" của ShopNow. Giảm `max.poll.records` gần như luôn là cách sửa đầu tiên, rẻ hơn tăng `max.poll.interval.ms` (tăng thì consumer chết thật cũng lâu bị phát hiện hơn).

**Hệ quả thực tế:** chọn `max.poll.records` từ thời gian xử lý xấu nhất mỗi record; đo thời gian xử lý một lô và cảnh báo khi nó tiến gần `max.poll.interval.ms`.

### 3.4 Vì sao consumer không an toàn đa luồng

`KafkaConsumer` giữ nhiều trạng thái không đồng bộ hoá: vị trí từng partition, bộ đệm fetch, trạng thái group, kết nối. Thay vì khoá (làm chậm mọi lời gọi), nó **phát hiện** truy cập đồng thời và ném lỗi.

Đã thử: một thread đang trong `poll(Duration.ofSeconds(3))`, thread chính gọi `poll()` cùng consumer: ném `ConcurrentModificationException: KafkaConsumer is not safe for multi-threaded access. currentThread(name: main, id: 1) otherThread(id: 33)`.

Quy tắc: **mọi** phương thức của consumer (poll, commit, seek, pause, resume, close, assignment) chỉ gọi từ thread sở hữu nó. Ngoại lệ duy nhất là `wakeup()`.

Hệ quả cho mô hình "một consumer, nhiều worker": worker **không được** tự commit. Worker báo "đã xử lý xong offset X của partition P" qua một cấu trúc an toàn đa luồng (ví dụ `ConcurrentHashMap` hoặc hàng đợi); thread poll đọc nó và commit. Đó là sự cố `ConcurrentModificationException` của ShopNow.

**Hệ quả thực tế:** một consumer, một thread; giao tiếp với thread khác qua hàng đợi do thread sở hữu đọc.

### 3.5 subscribe và assign

Có hai cách nói cho consumer biết đọc partition nào:

| | `subscribe(topics)` | `assign(partitions)` |
|---|---|---|
| Ai chọn partition | Group coordinator (rebalance) | Bạn |
| Cần `group.id` | Có | Không (trừ khi commit) |
| Tự cân bằng khi thêm/bớt consumer | Có | Không |
| Commit offset | Theo group | Theo group nếu có `group.id`; không có thì không commit được |
| Hợp với | Service xử lý | Công cụ, test, job đọc partition cụ thể, sao chép có kiểm soát |

Đã thử: consumer không có `group.id`, `assign` partition 0 và `seekToBeginning`: đọc được 320 record. Gọi `commitSync()` thì lỗi `InvalidGroupIdException: To use the group management or offset commit APIs, you must provide a valid group.id`.

Cách này hợp với công cụ dọn dữ liệu của ShopNow: đọc mà không cần group, nên không thể vô tình làm lệch offset của service khác. Ngược lại, dùng `subscribe` với `group.id` của một service thật làm công cụ **gia nhập** group đó: service mất bớt partition (rebalance) và offset bị công cụ commit đè.

**Hệ quả thực tế:** service dùng `subscribe`; công cụ và test dùng `assign` không có `group.id` (hoặc `group.id` riêng, có tên rõ ràng).

### 3.6 pause và resume: áp lực ngược

`pause(partitions)` làm consumer **ngừng lấy dữ liệu** từ các partition đó nhưng **vẫn giữ** chúng (không rebalance) và vẫn tiếp tục poll (heartbeat, rebalance vẫn chạy). `resume(partitions)` lấy lại.

Đã thử: pause cả ba partition, gửi 10 record mới, poll liên tục 3 giây: nhận **0** record, `paused()` có 3 partition, consumer vẫn được gán 3 partition. Sau `resume`, nhận đủ **10** record.

Đây là cách đúng để tạo áp lực ngược khi xử lý chậm hơn tốc độ nhận:

1. Vòng poll chuyển record sang worker qua hàng đợi **có giới hạn**.
2. Khi hàng đợi gần đầy, `pause()` các partition; vẫn gọi `poll()` đều để không bị loại khỏi group (poll trả rỗng vì đang pause).
3. Khi hàng đợi vơi, `resume()`.

So với hàng đợi không giới hạn (sự cố tràn bộ nhớ của ShopNow), cách này giữ bộ nhớ ổn định, và dữ liệu chưa xử lý nằm an toàn trong Kafka thay vì trong RAM.

Lưu ý: sau rebalance, partition mới được gán không ở trạng thái pause; cần pause lại trong `onPartitionsAssigned` nếu đang trong giai đoạn quá tải.

**Hệ quả thực tế:** khi phụ thuộc chậm hoặc quá tải, pause partition thay vì ngừng gọi poll (bị loại khỏi group) hoặc dồn vào bộ nhớ.

### 3.7 wakeup và close: dừng sạch

Dừng một consumer đúng cách cần ba bước:

1. **Từ thread khác** (shutdown hook, lệnh dừng), đặt cờ dừng và gọi `consumer.wakeup()`.
2. **Thread poll** đang chặn trong `poll()` nhận `WakeupException` ngay; nếu không ở trong poll, lần poll kế tiếp ném. Đã thử: `wakeup()` gọi sau 500 ms làm `poll(Duration.ofSeconds(10))` thoát sau **507 ms**.
3. **Trong `finally`**, thread poll commit offset của những gì đã xử lý xong (nếu commit thủ công), rồi `consumer.close()`. `close()` (mặc định chờ tối đa 30 giây) commit nốt nếu auto commit bật và **rời group** chủ động, nên các consumer còn lại được chia lại partition ngay thay vì chờ `session.timeout.ms` (45 giây).

Không gọi `close()`, group phải chờ hết session timeout mới biết consumer đã đi, các partition của nó đứng yên trong thời gian đó.

Sơ đồ dưới đây theo vòng đời một consumer của job xuất hoá đơn, từ lúc khởi động tới lúc Kubernetes yêu cầu dừng.

```flow
title: Vòng đời một consumer: gia nhập, poll, áp lực ngược và dừng sạch
actors: Thread poll, KafkaConsumer, Group coordinator, Shutdown hook
Thread poll -> KafkaConsumer: subscribe(invoice-requests); poll(500 ms)
KafkaConsumer -> Group coordinator: JoinGroup / SyncGroup | Lần poll đầu: gia nhập group, nhận partition 0, 1.
KafkaConsumer --> Thread poll: tối đa 50 record (max.poll.records) | Xử lý xong trước max.poll.interval.ms.
Thread poll -> KafkaConsumer: hàng đợi worker gần đầy: pause(0, 1) | Vẫn poll đều để giữ thành viên group; poll trả rỗng.
Thread poll -> KafkaConsumer: hàng đợi vơi: resume(0, 1); commitSync(offset đã xử lý)
Shutdown hook -> KafkaConsumer: running = false; wakeup() | Lời gọi duy nhất được phép từ thread khác.
KafkaConsumer -x Thread poll: WakeupException trong poll() | Thoát ngay, không chờ hết timeout.
Thread poll -> KafkaConsumer: finally: commitSync(offset đã xử lý); close()
KafkaConsumer -> Group coordinator: LeaveGroup | Group chia lại partition ngay, không chờ session.timeout.ms.
note: Mọi lời gọi ngoài wakeup() đều nằm trên Thread poll
```

**Hệ quả thực tế:** dừng bằng `wakeup()` + `close()` trong `finally`; cho tiến trình đủ thời gian (grace period) để commit và rời group.

## 4. Sử dụng trong thực tế

Mục này sửa sáu vấn đề của ShopNow ở mục 1.1. Code dùng Java 21 và `kafka-clients` 4.1.1; các số liệu đo trên broker Kafka 4.1.1 một node.

### 4.1 Vòng poll hoàn chỉnh cho job xuất hoá đơn

Bối cảnh: job đọc `invoice-requests`, gọi API xuất hoá đơn (khoảng 1 giây mỗi yêu cầu, tệ nhất 3 giây), commit sau khi xử lý xong. Một consumer, xử lý tuần tự trong cùng thread.

```java
public final class InvoiceConsumer implements Runnable {
    private final KafkaConsumer<String, String> consumer;
    private final InvoiceApi api;
    private volatile boolean running = true;

    public InvoiceConsumer(String bootstrap, InvoiceApi api) {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "invoice-exporter");
        p.put(ConsumerConfig.CLIENT_ID_CONFIG, "invoice-exporter-" + hostname());
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);           // commit sau khi xử lý xong
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 50);                // 50 × 3 s = 150 s < 300 s
        this.consumer = new KafkaConsumer<>(p);
        this.api = api;
    }

    @Override
    public void run() {
        try {
            consumer.subscribe(List.of("invoice-requests"));
            while (running) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> r : records) {
                    if (!running) break;                                  // dừng giữa lô: phần chưa xử lý sẽ được đọc lại
                    api.export(r.key(), r.value());                       // idempotent theo mã đơn
                    pending.put(new TopicPartition(r.topic(), r.partition()),
                                new OffsetAndMetadata(r.offset() + 1));  // offset KẾ TIẾP cần đọc
                }
                if (!pending.isEmpty()) { consumer.commitSync(pending); pending.clear(); }
            }
        } catch (WakeupException e) {
            if (running) throw e;                                         // wakeup không do mình gọi: lỗi thật
        } finally {
            try { if (!pending.isEmpty()) consumer.commitSync(pending); }
            finally { consumer.close(Duration.ofSeconds(10)); }           // rời group chủ động
        }
    }

    public void shutdown() {                                              // gọi từ thread khác
        running = false;
        consumer.wakeup();
    }

    private final Map<TopicPartition, OffsetAndMetadata> pending = new HashMap<>();
}
```

Các điểm then chốt:

- **`max.poll.records=50`** tính từ thời gian xấu nhất 3 giây: 150 giây, dư so với 300 giây.
- **Commit offset + 1**: offset commit là vị trí của record **tiếp theo** cần đọc, không phải record vừa xử lý.
- **Dừng giữa lô** an toàn: phần chưa xử lý chưa được commit, sẽ được đọc lại; API xuất hoá đơn phải idempotent theo mã đơn (Kafka là at-least-once).
- **`shutdown()` chỉ gọi `wakeup()`**, mọi việc khác nằm trên thread poll.

### 4.2 Cấu hình fetch cho hai loại consumer

Bối cảnh: sửa sự cố "dashboard trễ 500 ms". Tách cấu hình theo mục đích:

```java
// Consumer realtime (dashboard, thông báo): ưu tiên độ trễ
Map<String, Object> lowLatency = Map.of(
        ConsumerConfig.FETCH_MIN_BYTES_CONFIG, 1,              // mặc định: trả ngay khi có dữ liệu
        ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, 500,
        ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 200);

// Consumer sao chép sang kho phân tích: ưu tiên thông lượng, chấp nhận trễ tới 1 giây
Map<String, Object> bulk = Map.of(
        ConsumerConfig.FETCH_MIN_BYTES_CONFIG, 512 * 1024,     // chờ gom ít nhất 512 KB
        ConsumerConfig.FETCH_MAX_WAIT_MS_CONFIG, 1_000,        // hoặc tối đa 1 giây
        ConsumerConfig.MAX_PARTITION_FETCH_BYTES_CONFIG, 4 * 1024 * 1024,
        ConsumerConfig.MAX_POLL_RECORDS_CONFIG, 2_000);        // ghi theo lô lớn vào kho
```

Kiểm chứng bằng cách đo độ trễ đầu cuối: thời gian từ `timestamp` của record (hoặc từ lúc producer nhận ack) tới lúc xử lý. Với số liệu ở mục 3.2, consumer realtime trễ vài mili giây; consumer bulk trễ tới `fetch.max.wait.ms` khi lưu lượng thấp, gần như không trễ khi lưu lượng cao. Consumer bulk cần bộ nhớ lớn hơn: tối đa khoảng `max.partition.fetch.bytes` × số partition được gán, giới hạn bởi `fetch.max.bytes`.

### 4.3 Song song bằng nhiều consumer

Bối cảnh: job xuất hoá đơn cần nhanh hơn; topic `invoice-requests` có 6 partition.

```java
int consumers = 6;                                           // không quá số partition
ExecutorService pool = Executors.newFixedThreadPool(consumers,
        Thread.ofPlatform().name("invoice-consumer-", 0).factory());
List<InvoiceConsumer> workers = new ArrayList<>();
for (int i = 0; i < consumers; i++) {
    var c = new InvoiceConsumer(bootstrap, api);             // mỗi thread một KafkaConsumer, cùng group.id
    workers.add(c);
    pool.submit(c);
}
Runtime.getRuntime().addShutdownHook(new Thread(() -> {
    workers.forEach(InvoiceConsumer::shutdown);              // wakeup từng consumer
    pool.shutdown();
    try { pool.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
}));
```

Sáu consumer cùng `group.id` chia sáu partition, mỗi consumer một partition. Consumer thứ bảy sẽ không có partition nào (đứng không). Muốn song song hơn nữa: tăng partition (cân nhắc thứ tự theo key, bài [Partition và thứ tự](kafka-partitioning-ordering)) hoặc xử lý song song trong consumer theo key với thư viện chuyên dụng.

Thứ tự được giữ **trong mỗi partition** vì mỗi partition chỉ có một consumer xử lý tuần tự.

### 4.4 Áp lực ngược bằng pause khi phụ thuộc chậm

Bối cảnh: sửa sự cố "hàng đợi nội bộ phình to". Service xuất hoá đơn cần 8 worker gọi API song song (API cho phép 8 request đồng thời), nhưng không được dồn record vào bộ nhớ vô hạn. Đây là dạng đơn giản của mô hình "một consumer, nhiều worker", dùng cho topic mà thứ tự giữa các yêu cầu không quan trọng.

```java
BlockingQueue<ConsumerRecord<String, String>> queue = new ArrayBlockingQueue<>(200);   // có giới hạn
Map<TopicPartition, Long> doneUpTo = new ConcurrentHashMap<>();   // worker ghi, thread poll đọc

while (running) {
    ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(200));
    for (var r : records) queue.put(r);                              // đã pause khi gần đầy nên put không chặn lâu

    Set<TopicPartition> assigned = consumer.assignment();
    if (queue.remainingCapacity() < 50 && consumer.paused().isEmpty()) {
        consumer.pause(assigned);                                    // ngừng lấy, vẫn poll để giữ thành viên
        metrics.counter("invoice_consumer_paused").increment();
    } else if (queue.size() < 50 && !consumer.paused().isEmpty()) {
        consumer.resume(consumer.paused());
    }
    commitContiguousDone(doneUpTo);                                  // chỉ thread poll commit
}
```

Ba điều làm cho mô hình này đúng:

1. **Hàng đợi có giới hạn** (200) cộng với pause: bộ nhớ không tăng vô hạn; record chưa xử lý nằm trong Kafka.
2. **Thread poll vẫn poll đều** khi đang pause, nên không vượt `max.poll.interval.ms`.
3. **Commit chỉ những offset đã xong liên tục** (`commitContiguousDone`): nếu offset 10, 11, 13 đã xong mà 12 chưa, chỉ commit tới 12 (offset kế tiếp cần đọc). Đây là phần khó nhất của mô hình nhiều worker; nếu commit sai, deploy làm mất record (bài [Offset và commit](kafka-offset-commit), mục 5.2).

Nếu cần thứ tự theo key, dùng thư viện xử lý song song theo key thay vì tự viết.

### 4.5 Công cụ đọc bằng assign, không đụng group của service

Bối cảnh: sửa sự cố "công cụ làm lệch offset của service thật". Công cụ tìm các yêu cầu xuất hoá đơn của một khách trong 24 giờ qua.

```java
Properties p = new Properties();
p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
p.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
// KHÔNG đặt group.id: công cụ không thể commit, không gia nhập group nào

try (var c = new KafkaConsumer<String, String>(p)) {
    List<TopicPartition> parts = c.partitionsFor("invoice-requests").stream()
            .map(i -> new TopicPartition(i.topic(), i.partition())).toList();
    c.assign(parts);

    long since = Instant.now().minus(Duration.ofHours(24)).toEpochMilli();
    Map<TopicPartition, OffsetAndTimestamp> start =
            c.offsetsForTimes(parts.stream().collect(Collectors.toMap(tp -> tp, tp -> since)));
    Map<TopicPartition, Long> end = c.endOffsets(parts);              // đọc tới đây rồi dừng
    start.forEach((tp, ot) -> { if (ot != null) c.seek(tp, ot.offset()); else c.seek(tp, end.get(tp)); });

    while (parts.stream().anyMatch(tp -> c.position(tp) < end.get(tp))) {
        for (var r : c.poll(Duration.ofMillis(500)))
            if ("customer-901".equals(r.key())) System.out.println(r.offset() + " " + r.value());
    }
}
```

Công cụ dùng `offsetsForTimes` để bắt đầu từ 24 giờ trước (dựa trên timestamp của record) và `endOffsets` để biết khi nào dừng: một consumer đọc "tới hết" phải có điểm dừng rõ ràng, vì topic không bao giờ "hết" theo nghĩa thông thường.

### 4.6 Dừng sạch trên Kubernetes

Bối cảnh: sửa sự cố "không tắt được consumer".

Với vòng poll ở mục 4.1, chuỗi dừng là: Kubernetes gửi `SIGTERM` → JVM chạy shutdown hook → `shutdown()` gọi `wakeup()` → thread poll nhận `WakeupException`, commit, `close()` rời group → tiến trình thoát.

Các điều kiện để chuỗi này kịp:

```yaml
# Deployment
spec:
  template:
    spec:
      terminationGracePeriodSeconds: 60     # > thời gian xử lý record đang dở + commit + close
```

- `poll()` timeout ngắn (500 ms) và kiểm tra cờ `running` trong vòng xử lý lô, để không phải chờ xử lý hết 50 record.
- Thời gian xử lý một record đang dở (tối đa 3 giây ở ví dụ) cộng với `close(10 s)` nhỏ hơn grace period.
- Log một dòng khi đã rời group, để kiểm tra trong lúc deploy rằng consumer dừng sạch thay vì bị `SIGKILL`.

Kiểm chứng: deploy lại khi đang có lưu lượng và theo dõi log của các consumer còn lại; nếu thấy rebalance xảy ra ngay khi pod cũ dừng (thay vì sau 45 giây), consumer đã rời group chủ động.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đến từ việc không tôn trọng quy tắc "một thread, một vòng lặp, poll đều đặn".

### 5.1 Dùng consumer từ nhiều thread

- **Triệu chứng:** `ConcurrentModificationException: KafkaConsumer is not safe for multi-threaded access`.
- **Nguyên nhân:** worker gọi `commitSync()`, `seek()` hoặc `poll()` trên consumer của thread khác (mục 3.4).
- **Cách phát hiện:** stack trace chỉ tên hai thread trong thông điệp lỗi.
- **Cách sửa:** chỉ thread sở hữu gọi consumer; worker báo kết quả qua cấu trúc an toàn đa luồng, thread poll commit.

### 5.2 Lô xử lý quá lâu, rebalance liên tục

- **Triệu chứng:** log "consumer poll timeout has expired" hoặc "leaving group"; lag tăng; cùng record bị xử lý lại.
- **Nguyên nhân:** `max.poll.records` × thời gian xử lý > `max.poll.interval.ms` (mục 3.3).
- **Cách phát hiện:** đo thời gian xử lý mỗi lô; metric `last-poll-seconds-ago` của consumer.
- **Cách sửa:** giảm `max.poll.records`; nếu vẫn không đủ, chuyển xử lý chậm sang worker với pause/resume.

### 5.3 fetch.min.bytes lớn cho consumer realtime

- **Triệu chứng:** độ trễ đều đặn khoảng `fetch.max.wait.ms` khi lưu lượng thấp, biến mất khi lưu lượng cao.
- **Nguyên nhân:** broker chờ đủ `fetch.min.bytes` hoặc hết `fetch.max.wait.ms` (mục 3.2; đo được khoảng 500 ms).
- **Cách phát hiện:** so cấu hình fetch giữa các consumer; đo độ trễ theo lưu lượng.
- **Cách sửa:** cấu hình fetch theo mục đích của từng consumer; mặc định `fetch.min.bytes=1` cho realtime.

### 5.4 Không dừng được consumer

- **Triệu chứng:** service không tắt khi deploy, bị `SIGKILL`; record bị xử lý lại; group chờ 45 giây mới chia lại partition.
- **Nguyên nhân:** không gọi `wakeup()`, poll timeout dài, không `close()` (mục 3.7).
- **Cách phát hiện:** log không có dòng "rời group"; rebalance xảy ra sau session timeout thay vì ngay.
- **Cách sửa:** shutdown hook gọi `wakeup()`; `close()` trong `finally`; grace period đủ dài.

### 5.5 Hàng đợi nội bộ không giới hạn

- **Triệu chứng:** bộ nhớ consumer tăng đều khi phụ thuộc chậm, rồi `OutOfMemoryError`; deploy làm mất các record trong hàng đợi.
- **Nguyên nhân:** record được chuyển từ poll sang executor không giới hạn; offset đã commit trong khi record chưa xử lý (mục 3.6).
- **Cách phát hiện:** kích thước hàng đợi của executor; lag Kafka thấp bất thường trong khi việc thực tế tồn đọng.
- **Cách sửa:** hàng đợi có giới hạn, pause/resume, commit chỉ offset đã xong.

:::pitfall Công cụ dùng group.id của service thật
Một script debug dùng `subscribe` với `group.id=invoice-exporter` gia nhập group của service: service mất bớt partition, và script commit offset đè lên offset của service, có thể làm service bỏ qua record. Công cụ dùng `assign` không có `group.id`, hoặc `group.id` riêng có tên rõ (`tool-debug-<người>-<ngày>`).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi viết vòng poll.

**Mô hình thread:**

| Mô hình | Song song | Thứ tự | Độ phức tạp | Hợp khi |
|---|---|---|---|---|
| Một consumer mỗi thread | ≤ số partition | Theo partition | Thấp | Mặc định |
| Một consumer + worker + pause | Tuỳ số worker | Mất (trừ khi chia theo key) | Cao | Phụ thuộc chậm, thứ tự không quan trọng |
| Thư viện song song theo key | Cao | Theo key | Trung bình | Cần cả song song và thứ tự theo key |

**Cấu hình fetch:**

| | Realtime | Bulk |
|---|---|---|
| `fetch.min.bytes` | 1 | Hàng trăm KB |
| `fetch.max.wait.ms` | 500 (ít quan trọng) | Theo độ trễ chấp nhận |
| `max.poll.records` | Theo thời gian xử lý | Lớn, ghi theo lô |

**subscribe hay assign:**

| | subscribe | assign |
|---|---|---|
| Dùng cho | Service | Công cụ, test, đọc partition cụ thể |
| Tự cân bằng | Có | Không |
| Rủi ro | Công cụ gia nhập nhầm group | Phải tự quản lý partition và vị trí |

**Cây quyết định nhanh:**

```text
Viết consumer bằng client gốc?
├─ Service Spring Boot thông thường        → dùng @KafkaListener thay vì tự viết vòng poll
├─ Công cụ/test đọc dữ liệu                 → assign, không group.id, có điểm dừng (endOffsets)
└─ Service/job tự viết
     ├─ max.poll.records từ thời gian xử lý xấu nhất (< max.poll.interval.ms có dư)
     ├─ fetch theo mục đích: realtime mặc định, bulk tăng fetch.min.bytes
     ├─ song song: nhiều consumer ≤ số partition; cần hơn → worker + hàng đợi có giới hạn + pause
     ├─ chỉ thread poll chạm vào consumer; thread khác chỉ gọi wakeup()
     └─ dừng: wakeup → commit → close trong finally; grace period đủ dài
```

## 7. Góc phỏng vấn

Câu hỏi về vòng poll thường xuất hiện dưới dạng "consumer có thread-safe không" hoặc "xử lý chậm thì sao". Người phỏng vấn muốn thấy bạn biết `poll()` làm nhiều hơn lấy dữ liệu.

:::interview "KafkaConsumer có thread-safe không? Muốn xử lý song song thì làm thế nào?"
**Cấu trúc câu trả lời:**

1. Không: mọi lời gọi phải từ một thread; truy cập đồng thời ném `ConcurrentModificationException`; chỉ `wakeup()` gọi được từ thread khác.
2. Cách phổ biến: nhiều consumer cùng `group.id`, mỗi consumer một thread, tối đa bằng số partition; thứ tự giữ theo partition.
3. Cần song song hơn: thread poll chuyển record sang worker qua hàng đợi có giới hạn, `pause()`/`resume()` partition khi hàng đợi đầy, chỉ thread poll commit và chỉ commit offset đã xử lý liên tục.
4. Cần thứ tự theo key: chia worker theo key hoặc dùng thư viện xử lý song song theo key.

**Điểm cộng:** `max.poll.records` × thời gian xử lý < `max.poll.interval.ms`; dừng sạch bằng `wakeup()` + `close()`; Spring Kafka `concurrency` là nhiều consumer.

**Câu trả lời bị trừ điểm:** "đưa record vào thread pool rồi để auto commit".
:::

:::interview "Consumer xử lý mỗi record mất 2 giây và bị rebalance liên tục. Bạn làm gì?"
**Trả lời:** với mặc định 500 record mỗi lần poll, một lô mất 1.000 giây, vượt `max.poll.interval.ms` 300 giây, nên consumer bị loại khỏi group, lô bị xử lý lại, vòng lặp tiếp diễn. Sửa đầu tiên là giảm `max.poll.records` (ví dụ 50: 100 giây). Nếu thông lượng không đủ, tăng số consumer tới số partition, hoặc chuyển xử lý sang worker song song với hàng đợi có giới hạn và pause partition khi đầy, vẫn poll đều để giữ thành viên. Tăng `max.poll.interval.ms` là lựa chọn sau cùng vì làm chậm phát hiện consumer chết thật.

**Câu trả lời bị trừ điểm:** "tăng `session.timeout.ms`" (không liên quan tới thời gian giữa hai lần poll).
:::

## Key takeaways

- `poll()` làm cả rebalance, auto commit và fetch; gọi đều đặn với timeout ngắn, xử lý lô xong trước `max.poll.interval.ms`.
- `fetch.min.bytes` lớn tăng hiệu quả nhưng làm consumer chờ tới `fetch.max.wait.ms` khi lưu lượng thấp; cấu hình theo mục đích.
- Consumer không an toàn đa luồng: một thread sở hữu, thread khác chỉ gọi `wakeup()`; song song bằng nhiều consumer.
- Dùng `pause()`/`resume()` và hàng đợi có giới hạn làm áp lực ngược, không dồn record vào bộ nhớ vô hạn.
- Dừng sạch bằng `wakeup()`, commit và `close()` trong finally; công cụ đọc bằng `assign` không có `group.id`.
