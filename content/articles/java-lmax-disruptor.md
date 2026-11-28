---
id: art-java-lmax-disruptor
slug: java-lmax-disruptor
title: "LMAX Disruptor: ring buffer, sequence và trao đổi dữ liệu giữa thread độ trễ thấp"
summary: "Disruptor thay hàng đợi có khoá bằng ring buffer cấp phát sẵn và sequence: cơ chế producer/consumer, wait strategy, false sharing, backpressure, cách dựng một engine giữ hàng single-writer và vận hành nó trên production."
topic: java
subtopic: "Concurrency/JMM"
level: advanced
readTimeMin: 43
tags: [disruptor, ring-buffer, low-latency, false-sharing, mechanical-sympathy, single-writer]
updatedAt: 2026-11-28
relatedQuestions: [q-java-46, q-java-47]
relatedArticles: [java-concurrency-toolkit, java-memory-model]
---

Khi nhiều thread cần chuyển hàng triệu message mỗi giây cho nhau, chính hàng đợi ở giữa trở thành nút cổ chai: tranh chấp khoá, cấp phát object cho mỗi phần tử, và các biến dùng chung "đá" nhau khỏi cache của CPU. LMAX Disruptor là thư viện Java mã nguồn mở được sàn giao dịch LMAX xây để giải quyết đúng vấn đề này. Hiểu Disruptor là hiểu cách phần cứng thật sự chạy code đồng thời, và là chủ đề phỏng vấn hay gặp ở các vị trí làm hệ thống độ trễ thấp (thanh toán, khớp lệnh, giữ chỗ).

## 1. Tổng quan: Disruptor là gì và tại sao cần

Mục này trả lời: hàng đợi giữa các thread chậm ở đâu, Disruptor khác hàng đợi thường thế nào, và khi nào nó đáng với độ phức tạp đi kèm.

### 1.1 Vấn đề cần giải quyết

Trong đợt flash sale 11/11, **ShopNow** mở bán 5.000 suất cho một mẫu điện thoại. Mỗi giây có hàng chục nghìn request "giữ hàng" đổ vào cùng một vài SKU. Thiết kế cũ có hai phiên bản, cả hai đều gặp vấn đề:

- **Phiên bản 1: khoá theo SKU.** Mỗi request khoá dòng tồn kho trong database (`SELECT ... FOR UPDATE`). Với một SKU nóng, mọi request xếp hàng chờ cùng một khoá; độ trễ p99 lên tới vài giây, connection pool cạn, các API khác của ShopNow chậm theo.
- **Phiên bản 2: giữ tồn kho trong bộ nhớ, một thread xử lý.** Các thread HTTP đẩy yêu cầu vào một `ArrayBlockingQueue`, một thread duy nhất lấy ra và trừ tồn kho trong `HashMap`. Không còn tranh chấp database, không bao giờ bán vượt. Nhưng khi tải tăng, profiler cho thấy phần lớn thời gian nằm ở **chính hàng đợi**: các thread HTTP tranh nhau khoá của `ArrayBlockingQueue`, thread xử lý bị đánh thức và ngủ liên tục, mỗi yêu cầu tạo một object mới cho GC dọn.

Ý tưởng của phiên bản 2 là đúng (một thread sở hữu trạng thái, không cần khoá dữ liệu nghiệp vụ). Vấn đề còn lại là: **làm sao chuyển dữ liệu giữa các thread mà chi phí chuyển gần như bằng 0**.

### 1.2 Disruptor là gì

**Disruptor** là một thư viện Java cho phép các thread trao đổi sự kiện qua một **ring buffer** (mảng vòng tròn) được **cấp phát sẵn**, dùng các **sequence** (bộ đếm số thứ tự kiểu `long`) để phối hợp thay vì dùng khoá. Nó được LMAX phát triển cho nền tảng giao dịch tài chính và công bố mã nguồn từ năm 2011; phiên bản hiện tại là 4.x (cần Java 11+).

Ba ý tưởng cốt lõi:

1. **Cấp phát một lần.** Mọi "ô" của ring buffer được tạo sẵn lúc khởi động. Producer không tạo object mới mà **ghi đè dữ liệu** vào ô có sẵn. Không có rác cho GC.
2. **Mỗi bên chỉ ghi biến của mình.** Producer tăng con trỏ ghi; mỗi consumer tăng con trỏ đọc **của riêng nó**. Không có biến nào bị nhiều thread cùng ghi (trừ khi có nhiều producer), nên không cần khoá.
3. **Đọc theo lô.** Consumer không hỏi "có phần tử tiếp theo chưa" cho từng phần tử, mà hỏi "đã có tới đâu rồi" và xử lý một mạch tất cả.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới băng chuyền sushi tròn trong nhà hàng. Băng chuyền có số đĩa cố định (ring buffer cấp phát sẵn). Đầu bếp đặt món lên đĩa trống tiếp theo (producer ghi vào ô kế tiếp). Khách ngồi quanh băng chuyền, mỗi người tự nhớ mình đã xem tới đĩa số mấy (sequence của consumer). Không ai phải xin phép ai, và đầu bếp chỉ phải dừng lại khi đĩa trước mặt chưa được người chậm nhất xem qua (băng chuyền đầy).

Phép so sánh đúng ở chỗ số đĩa cố định, mỗi người tự theo dõi vị trí của mình, và người chậm nhất quyết định khi nào đĩa được dùng lại. Nó khác ở một điểm: trong Disruptor, **mọi** consumer đều thấy **mọi** sự kiện (giống mọi khách nhìn thấy mọi đĩa), chứ không phải mỗi sự kiện chỉ cho một người như hàng đợi thường.

**Vị trí trong hệ thống.** Disruptor nằm **bên trong một tiến trình JVM**, giữa các thread:

```text
  Thread HTTP 1 ─┐                          ┌─▶ JournalHandler   (ghi nhật ký)
  Thread HTTP 2 ─┼─▶  Ring buffer (1024 ô) ─┤
  Thread HTTP N ─┘     cấp phát sẵn          └─▶ ReservationHandler (trừ tồn kho)
   (producer)                                       │
                                                    └─▶ ReplyHandler (trả kết quả)
                                                         (consumer, mỗi cái 1 thread)
```

Nó **không** phải message broker: không lưu xuống đĩa, không đi qua mạng, mất hết khi tiến trình dừng.

### 1.3 Dùng để làm gì

- **Engine xử lý tuần tự trong bộ nhớ:** khớp lệnh, giữ chỗ vé, giữ hàng flash sale, nơi một thread sở hữu trạng thái để không cần khoá.
- **Logging bất đồng bộ:** Log4j 2 dùng Disruptor cho Async Logger, để thread nghiệp vụ không phải chờ ghi file.
- **Pipeline nhiều bước có phụ thuộc:** ghi nhật ký và sao chép song song, rồi mới xử lý nghiệp vụ, rồi gửi kết quả.
- **Gom lô cho I/O:** consumer biết khi nào hết lô (`endOfBatch`) để flush file hay gửi một batch lên Kafka thay vì gửi từng message.

Kiến trúc LMAX được Martin Fowler mô tả trong bài "The LMAX Architecture" (2011): một thread nghiệp vụ duy nhất giữ toàn bộ trạng thái trong bộ nhớ, nhận đầu vào qua Disruptor, và theo bài viết đó xử lý khoảng 6 triệu order mỗi giây.

### 1.4 Vì sao chọn Disruptor (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `ArrayBlockingQueue` | Có sẵn trong JDK, đơn giản, có giới hạn | Một khoá cho cả put và take; đánh thức thread qua `Condition`; mỗi phần tử thường là object mới | Mặc định cho producer/consumer thông thường |
| `ConcurrentLinkedQueue` | Không khoá, không chặn | Không giới hạn (dễ tràn bộ nhớ), tạo node mỗi phần tử | Hàng đợi ít tải, không cần backpressure |
| **Disruptor** | Không cấp phát khi chạy, không khoá với một producer, đọc theo lô, nhiều consumer có phụ thuộc | API phức tạp hơn, dễ dùng sai, cần hiểu wait strategy, chỉ trong một JVM | Thông lượng rất cao, độ trễ ổn định, single-writer |
| Kafka/RabbitMQ | Bền vững, qua mạng, nhiều service | Độ trễ mili giây, vận hành cụm | Giao tiếp giữa các service |

**Khi nào không nên dùng Disruptor:**

- **Thông lượng thấp hoặc vừa** (vài nghìn sự kiện mỗi giây). `ArrayBlockingQueue` hoặc một thread pool đã đủ; Disruptor chỉ thêm độ phức tạp.
- **Cần bền vững hoặc chia sẻ giữa các service.** Disruptor mất dữ liệu khi tiến trình chết; nếu cần, phải tự ghi nhật ký (journal) như LMAX, hoặc dùng broker.
- **Handler phải chờ I/O lâu** (gọi HTTP, query database chậm). Một handler chậm làm chậm cả ring buffer; mô hình thread pool + virtual thread hợp hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Concurrency toolkit trong Java](java-concurrency-toolkit) (thread pool, `BlockingQueue`), [Java Memory Model](java-memory-model) (`volatile`, happens-before).

- **Mục 2**: thuật ngữ và mô hình tư duy "một mảng, nhiều con trỏ".
- **Mục 3**: ring buffer và sequence, producer giành ô thế nào (một và nhiều producer), consumer đọc theo lô và phụ thuộc nhau ra sao, wait strategy, false sharing, backpressure.
- **Mục 4**: dựng engine giữ hàng flash sale của ShopNow bằng Disruptor 4.0 trong Spring Boot, trả kết quả cho request HTTP, chia tải nhiều thread.
- **Mục 5–6**: các bẫy khiến Disruptor đứng im, bảng so sánh với các lựa chọn khác.
- **Mục 7**: metric, cấu hình CPU, tắt an toàn.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao Disruptor nhanh hơn `BlockingQueue`, dựng được một pipeline đúng (không đứng im, không bán vượt), và biết theo dõi nó trên production.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ của Disruptor và mô hình tư duy để đọc các mục sau.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Ring buffer** | Mảng cố định, kích thước là luỹ thừa của 2, dùng vòng tròn | 1.024 ô `ReserveEvent` |
| **Sequence** | Bộ đếm `long` chỉ tăng, có đệm chống false sharing | Cursor của producer, vị trí của từng handler |
| **Cursor** | Sequence cao nhất đã được publish | `ringBuffer.getCursor()` |
| **Sequencer** | Thành phần cấp sequence cho producer và kiểm tra còn chỗ | `SingleProducerSequencer`, `MultiProducerSequencer` |
| **Gating sequence** | Sequence của consumer cuối cùng; producer không được vượt quá một vòng so với nó | Vị trí của `ReplyHandler` |
| **Event handler** | Code xử lý sự kiện, chạy trên một thread riêng | `onEvent(event, sequence, endOfBatch)` |
| **Sequence barrier** | Thứ một handler "chờ" trước khi đọc: cursor và sequence của handler đứng trước | `ReservationHandler` chờ `JournalHandler` |
| **Wait strategy** | Cách handler chờ khi chưa có sự kiện mới | Blocking, Sleeping, Yielding, BusySpin |
| **Publish** | Đánh dấu một ô đã ghi xong, consumer được phép đọc | `ringBuffer.publish(seq)` |
| **False sharing** | Hai biến độc lập nằm chung một cache line, thread ghi biến này làm chậm thread đọc biến kia | Hai `long` cạnh nhau trong một object |
| **Single writer principle** | Mỗi dữ liệu chỉ có đúng một thread ghi | Chỉ `ReservationHandler` sửa tồn kho |

**Mô hình tư duy: một mảng, nhiều con trỏ đuổi nhau.**

```text
 sequence:  ... 1021 1022 1023 1024 1025 1026 1027 1028 ...
 ô (seq & 1023):  1021 1022 1023    0    1    2    3    4
                    ▲              ▲              ▲
                    │              │              └ producer cursor (đã ghi tới 1027)
                    │              └ JournalHandler (đã xử lý tới 1024)
                    └ ReplyHandler (chậm nhất, đã xử lý tới 1021)

 Quy tắc: producer < chậm nhất + 1024 (không ghi đè ô chưa ai đọc xong)
          handler sau ≤ handler trước ≤ cursor
```

Mọi thứ trong Disruptor là các con trỏ `long` chỉ tăng, đuổi nhau trên một mảng vòng tròn. Không con trỏ nào được vượt con trỏ phía trước nó, và producer không được vượt quá một vòng so với con trỏ chậm nhất. Toàn bộ "đồng bộ" chỉ là đọc con trỏ của người khác.

## 3. Cơ chế hoạt động

Mục này đi qua sáu cơ chế: ring buffer và cách tính vị trí, producer giành ô, consumer đọc theo lô và phụ thuộc nhau, wait strategy, chống false sharing, và backpressure khi ring buffer đầy.

### 3.1 Ring buffer và sequence

Ring buffer là một mảng `Object[]` có kích thước `N` là **luỹ thừa của 2** (1.024, 65.536...). Lúc khởi động, Disruptor gọi `EventFactory` đúng `N` lần để tạo sẵn mọi object sự kiện. Từ đó về sau, không object sự kiện nào được tạo thêm.

Sequence là số `long` bắt đầu từ -1 và **chỉ tăng**, không bao giờ quay về 0. Vị trí ô của một sequence là:

```text
index = sequence & (N - 1)        // ví dụ N = 1024: 1025 & 1023 = 1
```

Vì `N` là luỹ thừa của 2, phép `&` cho kết quả giống phép `%` nhưng rẻ hơn nhiều (một lệnh CPU). Đó là lý do Disruptor từ chối kích thước không phải luỹ thừa của 2 (ném `IllegalArgumentException`).

Sequence là `long` nên không bao giờ "tràn" trong thực tế: tăng 100 triệu lần mỗi giây cần gần 3.000 năm mới chạm `Long.MAX_VALUE`. Nhờ vậy so sánh "trước/sau" luôn đơn giản là so hai số, không lo vòng lặp.

**Hệ quả thực tế:**

- Object sự kiện là **mutable** và được **dùng lại** vô hạn lần. Handler không được giữ tham chiếu tới object sự kiện sau khi `onEvent` trả về; nó sẽ bị ghi đè ở vòng sau.
- Bộ nhớ của ring buffer cố định: `N` × kích thước một sự kiện. Với 65.536 ô và sự kiện khoảng 64 byte, chỉ khoảng 4 MB (số liệu minh hoạ), cấp phát một lần và nằm luôn ở vùng Old của heap.

### 3.2 Producer giành ô và publish

Ghi một sự kiện gồm hai pha: **giành** (claim) một sequence, rồi **publish** sau khi ghi xong. Với một producer (`ProducerType.SINGLE`), các bước:

1. Producer gọi `next()`. `SingleProducerSequencer` giữ biến `nextValue` (chỉ thread này đọc ghi, không cần `volatile`) và tăng nó lên: được sequence `s`.
2. Kiểm tra **wrap point**: `s - N`. Nếu wrap point lớn hơn sequence của consumer chậm nhất (gating sequence), nghĩa là ô sắp ghi vẫn chưa được ai đọc xong. Producer đọc lại gating sequence; nếu vẫn chưa đủ, nó chờ bằng `LockSupport.parkNanos(1)` và lặp lại. Để đỡ phải đọc biến của thread khác mỗi lần, giá trị gating được **cache** lại và chỉ đọc lại khi cần.
3. Producer lấy object ở ô `s & (N - 1)` bằng `ringBuffer.get(s)` và ghi các field.
4. Producer gọi `publish(s)`: ghi cursor = `s` với ngữ nghĩa giải phóng (release store), bảo đảm mọi field đã ghi ở bước 3 **thấy được** bởi thread nào đọc cursor sau đó. Đây là quan hệ happens-before của Java Memory Model, cài đặt bằng `VarHandle` ở Disruptor 4.
5. Gọi wait strategy để đánh thức các handler đang ngủ (nếu strategy có ngủ).

Với nhiều producer (`ProducerType.MULTI`), bước 1 và 4 khác đi:

1. Các producer giành sequence bằng **CAS** (compare-and-swap) trên cursor: mỗi producer nhận một sequence khác nhau, không cần khoá. Giành nhiều ô một lần bằng `next(n)` giảm số lần CAS.
2. Vì các producer ghi xong theo thứ tự bất kỳ (producer giành 1025 có thể xong trước producer giành 1024), cursor **không** còn nghĩa "đã publish tới đây". `MultiProducerSequencer` dùng thêm một mảng `availableBuffer`, mỗi ô ghi **số vòng** của lần publish gần nhất.
3. `publish(s)` ghi số vòng vào `availableBuffer[s & (N-1)]`.
4. Consumer muốn đọc tới `s` phải kiểm tra từng ô từ vị trí của mình tới `s` đã "available" chưa, và chỉ đọc tới ô liên tục cuối cùng đã sẵn sàng.

Sơ đồ dưới đây theo hai thread HTTP của ShopNow cùng publish yêu cầu giữ hàng vào ring buffer kiểu MULTI.

```flow
title: Hai producer giành và publish ô trong ring buffer MULTI
actors: Thread HTTP A, Thread HTTP B, Sequencer, ReservationHandler
Thread HTTP A -> Sequencer: next() | CAS cursor 1023 -> 1024: A giành sequence 1024.
Thread HTTP B -> Sequencer: next() | CAS cursor 1024 -> 1025: B giành 1025, không ai phải chờ khoá.
Thread HTTP B -> Thread HTTP B: ghi orderId, skuId vào ô 1 | 1025 & 1023 = 1.
Thread HTTP B -> Sequencer: publish(1025) | availableBuffer[1] = vòng 1.
ReservationHandler -> Sequencer: có gì mới sau 1023? | Cursor là 1025 nhưng ô 1024 chưa available.
Sequencer --> ReservationHandler: chỉ tới 1023 | Không được đọc nhảy cóc qua ô 1024 đang ghi dở.
Thread HTTP A -> Thread HTTP A: ghi dữ liệu vào ô 0 | A chậm hơn B một chút.
Thread HTTP A -> Sequencer: publish(1024) | availableBuffer[0] = vòng 1.
ReservationHandler -> Sequencer: có gì mới sau 1023?
Sequencer --> ReservationHandler: tới 1025 | Cả 1024 và 1025 đã available: xử lý một lô 2 sự kiện.
```

Sơ đồ cho thấy hai điểm: các producer không bao giờ chờ nhau khi giành ô, và consumer không bao giờ thấy ô ghi dở, kể cả khi producer publish lệch thứ tự.

**Hệ quả thực tế:**

- Sequence đã `next()` thì **bắt buộc** phải `publish()`, kể cả khi ghi dữ liệu bị lỗi. Ô bị giành mà không publish sẽ chặn mọi consumer mãi mãi ở vị trí đó (mục 5.2). Các method `publishEvent(translator, ...)` làm sẵn việc này trong `try/finally`.
- Khai báo `SINGLE` khi thực tế có nhiều thread publish sẽ làm hai thread nhận cùng một sequence và ghi đè lên nhau, không báo lỗi. Chỉ dùng `SINGLE` khi chắc chắn chỉ một thread publish.

### 3.3 Consumer đọc theo lô và phụ thuộc nhau

Mỗi `EventHandler` được chạy bởi một `BatchEventProcessor` trên **một thread riêng**. Vòng lặp của nó (rút gọn):

1. `nextSequence = sequence + 1` (sequence của chính handler này).
2. Gọi `barrier.waitFor(nextSequence)`. Barrier chờ (theo wait strategy) cho tới khi có ít nhất `nextSequence`, rồi trả về **sequence cao nhất đang có**, có thể lớn hơn nhiều, ví dụ `nextSequence + 37`.
3. Gọi `onBatchStart(batchSize, queueDepth)`, rồi lần lượt `onEvent(event, seq, endOfBatch)` cho từng sequence từ `nextSequence` tới giá trị trả về. `endOfBatch` là `true` ở sự kiện cuối lô.
4. Sau khi xử lý xong cả lô, ghi `sequence` của handler bằng giá trị cuối. Từ lúc này, handler phía sau (và producer) mới thấy các ô đó đã được xử lý.
5. Lặp lại.

**Đọc theo lô** là nguồn hiệu năng thứ hai sau "không khoá": khi tải tăng, lô tự lớn lên, chi phí chờ và đồng bộ được chia cho nhiều sự kiện. Đã chạy thử engine ở mục 4 với 1.000 yêu cầu từ 8 thread: `JournalHandler` chỉ flush 370 lần, tức trung bình gần 3 sự kiện mỗi lô ngay cả với tải nhỏ.

**Phụ thuộc giữa handler.** DSL `handleEventsWith(a, b).then(c)` dựng một **đồ thị phụ thuộc**:

- `a` và `b` chờ cursor của producer, chạy **song song** trên hai thread, cùng đọc mọi sự kiện.
- `c` có barrier chờ `min(sequence(a), sequence(b))`: chỉ xử lý sự kiện khi **cả** `a` và `b` đã xong với nó.
- Gating sequence của producer là sequence của `c` (handler cuối), vì ô chỉ được ghi đè khi mọi handler đã xong.

Nhờ vậy, một handler có thể đọc an toàn kết quả mà handler trước ghi vào cùng object sự kiện (ví dụ `ReservationHandler` ghi `result`, `ReplyHandler` đọc), không cần khoá: việc ghi sequence của handler trước tạo quan hệ happens-before với việc đọc của handler sau.

**Xử lý exception.** Nếu `onEvent` ném exception, processor gọi `ExceptionHandler`. Mặc định là `FatalExceptionHandler`: log lỗi rồi **ném lại** `RuntimeException`, làm **thread của handler dừng hẳn**. Đã chạy thử với Disruptor 4.0.0: handler ném lỗi ở sự kiện thứ 3, thread chết, sequence của nó đứng yên, và chỉ sau vài sự kiện nữa ring buffer 8 ô đầy, `tryPublishEvent` bắt đầu trả `false`. Mục 4.2 cài exception handler riêng để tránh chuyện này.

**Hệ quả thực tế:** thiết kế pipeline sao cho mỗi handler làm một việc rõ ràng; handler chậm nhất quyết định thông lượng của cả hệ thống; và không bao giờ để exception handler mặc định trên production.

### 3.4 Wait strategy: chờ bằng cách nào

Khi handler bắt kịp producer, nó phải chờ. Cách chờ quyết định cân bằng giữa **độ trễ** và **CPU**:

| Wait strategy | Cách chờ | Độ trễ | CPU khi rảnh | Hợp khi |
|---|---|---|---|---|
| `BlockingWaitStrategy` (mặc định) | Khoá + `Condition`, ngủ tới khi được đánh thức | Cao nhất trong nhóm (phải đánh thức thread) | Gần 0 | Mặc định, máy dùng chung, tải không đều |
| `LiteBlockingWaitStrategy` | Như Blocking nhưng chỉ đánh thức khi có thread đang ngủ | Như Blocking | Gần 0 | Tối ưu nhỏ cho Blocking |
| `SleepingWaitStrategy` | Quay vòng (mặc định 200 lần), rồi `Thread.yield`, rồi `parkNanos` (mặc định 100 ns) | Trung bình | Thấp | Log bất đồng bộ, cân bằng chung |
| `YieldingWaitStrategy` | Quay vòng 100 lần rồi `Thread.yield` liên tục | Thấp | Cao (gần một core mỗi handler) | Độ trễ thấp, số handler ít hơn số core |
| `BusySpinWaitStrategy` | Quay vòng liên tục, có `Thread.onSpinWait` | Thấp nhất | Một core đầy mỗi handler | Core riêng cho từng handler, độ trễ micro giây |
| `TimeoutBlockingWaitStrategy` | Như Blocking, có thời hạn; hết hạn gọi `onTimeout` | Như Blocking | Gần 0 | Handler cần làm việc định kỳ (flush) khi không có sự kiện |

Các bước khi handler dùng `SleepingWaitStrategy` chờ sequence `s`:

1. Đọc sequence có sẵn; nếu `>= s` thì trả về ngay.
2. Nếu chưa, giảm bộ đếm và quay vòng (chỉ đọc lại biến, không nhường CPU).
3. Hết 100 lần quay đầu, mỗi vòng tiếp theo gọi `Thread.yield()` để nhường CPU cho thread khác.
4. Hết bộ đếm (200), mỗi vòng ngủ `parkNanos(100)`; thời gian ngủ thực tế thường lâu hơn nhiều do bộ lập lịch của hệ điều hành (thường vài chục micro giây trên Linux, tuỳ cấu hình).
5. Có sự kiện mới thì đặt lại bộ đếm.

`YieldingWaitStrategy` và `BusySpinWaitStrategy` **giữ CPU ngay cả khi không có việc**. Chạy chúng trong container giới hạn 2 CPU với 3 handler sẽ làm các thread tranh nhau CPU, độ trễ còn tệ hơn Blocking, và hệ thống bị CPU throttling.

**Hệ quả thực tế:** bắt đầu với `BlockingWaitStrategy` hoặc `SleepingWaitStrategy`; chỉ chuyển sang Yielding/BusySpin khi đo được độ trễ là vấn đề **và** có đủ core dành riêng cho mỗi handler.

### 3.5 Mechanical sympathy: false sharing và cấp phát

**Mechanical sympathy** (thấu hiểu phần cứng) là cách thiết kế phần mềm theo cách phần cứng thật sự hoạt động. Disruptor áp dụng ba điểm.

**1. Chống false sharing.** CPU không đọc bộ nhớ từng byte mà theo **cache line**, thường 64 byte trên x86. Khi một core ghi vào một cache line, bản sao của cache line đó ở các core khác bị đánh dấu không hợp lệ (giao thức cache coherence). Các bước dẫn tới false sharing:

1. Cursor của producer và sequence của handler là hai biến `long` độc lập, nhưng tình cờ nằm cạnh nhau, chung một cache line.
2. Producer (core 1) ghi cursor: cache line bị vô hiệu ở core 2.
3. Handler (core 2) chỉ muốn đọc hoặc ghi sequence của nó, nhưng phải nạp lại cả cache line từ core 1 hoặc bộ nhớ.
4. Hai thread không hề dùng chung dữ liệu, nhưng vẫn "đá" cache line qua lại hàng triệu lần mỗi giây.

Class `Sequence` của Disruptor **đệm** (padding) 56 byte trước và sau giá trị `long` thật bằng các field vô dụng, xếp qua nhiều lớp kế thừa để JVM không sắp xếp lại. Mỗi sequence vì thế chiếm riêng cache line của nó. JDK có annotation `@jdk.internal.vm.annotation.Contended` làm việc tương tự cho class nội bộ (như các field trong `ConcurrentHashMap`, `LongAdder`), nhưng ứng dụng chỉ dùng được khi bật `-XX:-RestrictContended`, nên thư viện tự đệm.

**2. Không cấp phát khi chạy.** Vì ô được tạo sẵn và dùng lại, đường đi nóng của Disruptor không tạo object. Ít object mới nghĩa là ít minor GC và ít pause. Object sự kiện sống lâu nên nằm ở vùng Old và không làm GC tốn thêm công sao chép.

**3. Truy cập tuần tự.** Ring buffer là một mảng, producer và consumer đi tuần tự qua nó. CPU dự đoán và nạp trước (prefetch) dữ liệu khi truy cập tuần tự, khác với danh sách liên kết nhảy lung tung trong bộ nhớ như `LinkedBlockingQueue`.

Lưu ý: mảng `Object[]` chỉ chứa **tham chiếu**; bản thân các object sự kiện được cấp phát lúc khởi động nên thường nằm gần nhau, nhưng JVM không cam kết điều đó.

**Hệ quả thực tế:** khi tự viết code đồng thời hiệu năng cao (bộ đếm dùng chung theo thread, mảng trạng thái theo worker), các biến được các thread khác nhau ghi liên tục nên tách ra cache line riêng; `LongAdder` của JDK đã làm sẵn điều này cho bộ đếm.

### 3.6 Backpressure: khi ring buffer đầy

Ring buffer có kích thước cố định, nên khi consumer chậm hơn producer, nó sẽ đầy. Disruptor cho producer hai lựa chọn:

| API | Khi ring buffer đầy |
|---|---|
| `next()`, `publishEvent(...)` | **Chặn** producer (quay vòng với `parkNanos(1)`) cho tới khi có chỗ |
| `tryNext()` | Ném `InsufficientCapacityException` ngay |
| `tryPublishEvent(...)` | Trả `false` ngay |
| `remainingCapacity()` | Cho biết còn bao nhiêu ô trống (ước lượng tại thời điểm gọi) |

Với producer là thread HTTP, chặn nghĩa là request treo, thread của Tomcat bị giữ, và khi hết thread thì cả service ngừng nhận request. Với ShopNow, lựa chọn đúng là `tryPublishEvent`: ring buffer đầy thì trả ngay HTTP 503 "hệ thống đang bận, thử lại sau", giữ cho service vẫn sống.

**Chọn kích thước ring buffer** theo hai yếu tố:

- **Đủ lớn để hấp thụ đợt tăng ngắn.** Nếu handler xử lý 500.000 sự kiện mỗi giây và đợt tải vượt kéo dài 50 ms, cần khoảng 25.000 ô; chọn 32.768 (số liệu minh hoạ).
- **Không quá lớn.** Ring buffer càng lớn, sự kiện có thể chờ càng lâu trước khi được xử lý: 1 triệu ô với 500.000 sự kiện mỗi giây là tới 2 giây chờ, vượt timeout của client. Giới hạn bằng thời gian chờ chấp nhận được nhân với thông lượng.

**Hệ quả thực tế:** quyết định chính sách khi đầy (chặn, từ chối, hay bỏ qua) **trước khi** chọn kích thước, và đo `remainingCapacity` trên production.

## 4. Sử dụng trong thực tế

Mục này dựng engine giữ hàng flash sale của ShopNow bằng Disruptor 4.0.0 trên Java 21 và Spring Boot 3.x. Các đoạn code ghép lại đã được biên dịch và chạy thử với 1.000 yêu cầu từ 8 thread trên 100 suất: kết quả đúng 100 `RESERVED`, 900 `OUT_OF_STOCK`, không bán vượt.

Dependency Maven:

```xml
<dependency>
  <groupId>com.lmax</groupId>
  <artifactId>disruptor</artifactId>
  <version>4.0.0</version>
</dependency>
```

### 4.1 Sự kiện và pipeline

Bối cảnh: mỗi yêu cầu giữ hàng đi qua ba bước theo thứ tự: ghi nhật ký (để dựng lại trạng thái nếu service khởi động lại), trừ tồn kho, trả kết quả cho request HTTP đang chờ.

Object sự kiện là mutable, có method `clear()` để xoá tham chiếu sau khi dùng. Để ý field `reply`: request HTTP chờ trên `CompletableFuture` này.

```java
import java.util.concurrent.CompletableFuture;

public final class ReserveEvent {
    long orderId;
    long skuId;
    int quantity;
    CompletableFuture<ReserveResult> reply;   // request HTTP đang chờ kết quả
    ReserveResult result;                      // ReservationHandler ghi, ReplyHandler đọc

    void clear() {                             // bỏ tham chiếu để không giữ object cũ trong ring
        orderId = 0; skuId = 0; quantity = 0;
        reply = null; result = null;
    }
}

public enum ReserveResult { RESERVED, OUT_OF_STOCK, REJECTED_BUSY }
```

Không có constructor tham số, không field `final`: Disruptor tạo sẵn 1 lần, ghi đè nhiều lần. `clear()` quan trọng vì nếu `reply` không được xoá, ring buffer 32.768 ô sẽ giữ 32.768 future cũ (và mọi thứ chúng tham chiếu tới) cho tới khi ô được ghi đè.

Ba handler, mỗi cái một việc:

```java
import com.lmax.disruptor.EventHandler;
import java.util.HashMap;
import java.util.Map;

final class ReservationHandler implements EventHandler<ReserveEvent> {
    private final Map<Long, Integer> stock = new HashMap<>();   // chỉ thread này đọc ghi: không cần khoá

    ReservationHandler(Map<Long, Integer> initialStock) { stock.putAll(initialStock); }

    @Override
    public void onEvent(ReserveEvent e, long sequence, boolean endOfBatch) {
        int left = stock.getOrDefault(e.skuId, 0);
        if (left >= e.quantity) {
            stock.put(e.skuId, left - e.quantity);
            e.result = ReserveResult.RESERVED;
        } else {
            e.result = ReserveResult.OUT_OF_STOCK;
        }
    }
}

final class ReplyHandler implements EventHandler<ReserveEvent> {
    @Override
    public void onEvent(ReserveEvent e, long sequence, boolean endOfBatch) {
        var reply = e.reply;
        var result = e.result;
        e.clear();                     // handler cuối cùng dọn ô
        reply.complete(result);        // hoàn thành SAU khi dọn: thread HTTP không đọc event nữa
    }
}
```

`ReservationHandler` dùng `HashMap` thường. Đây là **single writer principle**: chỉ thread của handler này chạm vào `stock`, nên không cần `ConcurrentHashMap` hay khoá, và không bao giờ có race condition giữa hai yêu cầu cùng SKU. Mọi yêu cầu được xử lý tuần tự theo đúng thứ tự sequence.

`ReplyHandler` chép `reply` và `result` ra biến cục bộ, dọn ô, rồi mới `complete`. Thứ tự này bảo đảm thread HTTP nhận kết quả qua future, không đọc thẳng vào object sự kiện (đã có thể bị ghi đè).

`JournalHandler` dùng `endOfBatch` để ghi theo lô (rút gọn: ghi ra file nhật ký, một dòng một sự kiện):

```java
import com.lmax.disruptor.EventHandler;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;

final class JournalHandler implements EventHandler<ReserveEvent> {
    private final BufferedWriter out;

    JournalHandler(BufferedWriter out) { this.out = out; }

    @Override
    public void onEvent(ReserveEvent e, long sequence, boolean endOfBatch) {
        try {
            out.write(sequence + "," + e.orderId + "," + e.skuId + "," + e.quantity);
            out.newLine();
            if (endOfBatch) out.flush();           // một lần flush cho cả lô
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }
}
```

Một lần `flush` cho mỗi lô thay vì mỗi sự kiện: khi tải cao, lô lớn lên và chi phí I/O mỗi sự kiện giảm theo. Đây là cách Disruptor biến tải cao thành lợi thế.

### 4.2 Dựng Disruptor trong Spring Boot

Bối cảnh: engine là một bean, khởi động cùng ứng dụng và tắt an toàn khi ứng dụng dừng. Để ý bốn tham số: kích thước, `ThreadFactory`, `ProducerType` và wait strategy, cùng exception handler.

```java
import com.lmax.disruptor.*;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.context.SmartLifecycle;

public class ReservationEngine implements SmartLifecycle {
    private final Disruptor<ReserveEvent> disruptor;
    private RingBuffer<ReserveEvent> ringBuffer;
    private volatile boolean running;

    public ReservationEngine(JournalHandler journal, ReservationHandler reservation) {
        AtomicInteger n = new AtomicInteger();
        ThreadFactory threads = r -> {
            Thread t = new Thread(r, "reserve-engine-" + n.incrementAndGet());   // tên dễ tìm trong thread dump
            t.setDaemon(true);
            return t;
        };
        disruptor = new Disruptor<>(ReserveEvent::new, 32_768, threads,
                ProducerType.MULTI,                 // nhiều thread HTTP cùng publish
                new SleepingWaitStrategy());        // cân bằng độ trễ và CPU trên máy dùng chung
        disruptor.setDefaultExceptionHandler(new ReplyingExceptionHandler());
        disruptor.handleEventsWith(journal).then(reservation).then(new ReplyHandler());
    }

    @Override public void start() { ringBuffer = disruptor.start(); running = true; }

    @Override public void stop() {
        running = false;
        try {
            disruptor.shutdown(5, TimeUnit.SECONDS);   // chờ xử lý hết sự kiện đã publish
        } catch (TimeoutException e) {
            disruptor.halt();                          // hết giờ: dừng cứng
        }
    }

    @Override public boolean isRunning() { return running; }

    RingBuffer<ReserveEvent> ringBuffer() { return ringBuffer; }
}
```

Các quyết định:

- **32.768 ô**: theo cách tính ở mục 3.6, đủ cho đợt tăng ngắn, đủ nhỏ để thời gian chờ trong ring không vượt timeout của client.
- **`MULTI`**: producer là các thread của Tomcat. Dùng `SINGLE` ở đây là lỗi nghiêm trọng (mục 3.2).
- **`SleepingWaitStrategy`**: service chạy trên Kubernetes cùng các container khác; Yielding/BusySpin sẽ đốt CPU suốt ngày kể cả khi không có flash sale.
- **`SmartLifecycle`**: Spring gọi `stop()` khi tắt ứng dụng, trước khi huỷ các bean khác. `shutdown(timeout)` chờ mọi handler xử lý hết sự kiện đã publish rồi mới dừng thread.
- **Tên thread** giúp nhận ra handler trong thread dump và trong profiler.

Constructor 3 tham số `new Disruptor<>(factory, size, threadFactory)` mặc định dùng `MULTI` và `BlockingWaitStrategy` (đã kiểm tra bằng `toString()` của ring buffer trong 4.0.0). Ghi tường minh cả hai để người đọc code không phải đoán.

Exception handler riêng thay cho `FatalExceptionHandler`: log lỗi, trả lỗi cho request đang chờ, dọn ô, và **để handler tiếp tục chạy**.

```java
import com.lmax.disruptor.ExceptionHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class ReplyingExceptionHandler implements ExceptionHandler<ReserveEvent> {
    private static final Logger log = LoggerFactory.getLogger(ReplyingExceptionHandler.class);

    @Override
    public void handleEventException(Throwable ex, long sequence, ReserveEvent e) {
        log.error("Lỗi xử lý seq={} order={}", sequence, e.orderId, ex);
        if (e.reply != null) e.reply.completeExceptionally(ex);   // request nhận lỗi, không treo
        e.clear();
    }

    @Override public void handleOnStartException(Throwable ex) { log.error("Lỗi khởi động handler", ex); }
    @Override public void handleOnShutdownException(Throwable ex) { log.error("Lỗi tắt handler", ex); }
}
```

Một quyết định cần cân nhắc: nếu `JournalHandler` lỗi ghi file, sự kiện vẫn đi tiếp sang `ReservationHandler` (vì handler lỗi đã "xử lý xong" theo nghĩa sequence). Với ShopNow, giữ hàng mà không có nhật ký nghĩa là mất dữ liệu nếu service khởi động lại. Một cách là để `JournalHandler` đánh dấu `e.result = REJECTED_BUSY` khi ghi lỗi, và `ReservationHandler` bỏ qua sự kiện đã có kết quả. Đây là quyết định nghiệp vụ, phải được ghi rõ trong code.

### 4.3 Publish từ controller và trả 503 khi đầy

Bối cảnh: thread HTTP publish yêu cầu và chờ kết quả với timeout, ring đầy thì từ chối ngay.

```java
import com.lmax.disruptor.RingBuffer;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public CompletableFuture<ReserveResult> reserve(long orderId, long skuId, int quantity) {
    RingBuffer<ReserveEvent> rb = engine.ringBuffer();
    CompletableFuture<ReserveResult> reply = new CompletableFuture<>();
    boolean accepted = rb.tryPublishEvent((e, seq, id, req) -> {     // translator: ghi vào ô có sẵn
        e.orderId = id;
        e.skuId = req.skuId();
        e.quantity = req.quantity();
        e.reply = reply;
    }, orderId, new SkuQty(skuId, quantity));
    if (!accepted) {
        return CompletableFuture.completedFuture(ReserveResult.REJECTED_BUSY);  // ring đầy: không chặn thread HTTP
    }
    return reply.orTimeout(500, TimeUnit.MILLISECONDS);
}

record SkuQty(long skuId, int quantity) {}
```

`tryPublishEvent` với `EventTranslatorTwoArg` làm trọn hai pha: giành ô (không chặn), gọi lambda ghi dữ liệu, và publish trong `finally`. Lambda nhận tham số qua `id`, `req` thay vì bắt biến bên ngoài; viết như vậy lambda không phải tạo object mới cho mỗi lần gọi nếu nó không bắt gì. Ở đây lambda vẫn bắt `reply`, nên vẫn có một object nhỏ mỗi lần; với tải của ShopNow chấp nhận được, còn nếu cần triệt để thì truyền `reply` qua `EventTranslatorThreeArg`.

Controller đổi kết quả thành HTTP: `RESERVED` → 201, `OUT_OF_STOCK` → 409, `REJECTED_BUSY` → 503 kèm header `Retry-After`, timeout → 504. Spring MVC hỗ trợ trả thẳng `CompletableFuture` từ controller, nên thread Tomcat không bị giữ trong lúc chờ.

Sơ đồ dưới đây theo trọn một yêu cầu giữ hàng, từ thread HTTP qua ba handler và quay lại, kèm nhánh ring buffer đầy.

```flow
title: Một yêu cầu giữ hàng đi qua engine
actors: Thread HTTP, Ring buffer, Handler (journal → reservation), ReplyHandler
Thread HTTP -> Ring buffer: tryPublishEvent(orderId=42, sku=7, reply) | Giành ô, ghi dữ liệu, publish; không chặn thread.
Ring buffer --> Thread HTTP: true | Thread HTTP trả CompletableFuture cho Spring MVC rồi được giải phóng.
Ring buffer -> Handler (journal → reservation): lô sự kiện tới seq 1025 | JournalHandler ghi cả lô, flush khi endOfBatch.
Handler (journal → reservation) -> Handler (journal → reservation): stock[7] = 37 - 1 | ReservationHandler chạy sau journal; single writer nên không cần khoá.
Handler (journal → reservation) -> ReplyHandler: e.result = RESERVED | Ghi vào cùng object sự kiện; ReplyHandler chỉ đọc khi reservation đã xong ô này.
ReplyHandler -> ReplyHandler: chép reply, result rồi clear() ô | Ô sạch trước khi producer dùng lại ở vòng sau.
ReplyHandler --> Thread HTTP: reply.complete(RESERVED) | Spring MVC trả 201 trên một thread khác.
note: Nhánh đầy: ReplyHandler chậm, cả 32.768 ô chưa được dọn
Thread HTTP -> Ring buffer: tryPublishEvent(...)
Ring buffer -x Thread HTTP: false → 503 Retry-After | Từ chối ngay thay vì treo thread Tomcat.
```

Sơ đồ cho thấy thread HTTP chỉ chạm vào ring buffer hai lần (publish và nhận kết quả qua future), không bao giờ đọc thẳng object sự kiện; mọi việc trên trạng thái tồn kho diễn ra trên một thread duy nhất.

**Cách kiểm chứng:**

- Test tải bằng nhiều thread, như bản đã chạy thử: tổng `RESERVED` không bao giờ vượt số suất.
- Test cố ý làm chậm `ReservationHandler` (ví dụ `Thread.sleep` trong test) với ring nhỏ (8 ô): khẳng định có yêu cầu nhận `REJECTED_BUSY` thay vì treo.

### 4.4 Khôi phục trạng thái từ nhật ký

Bối cảnh: tồn kho nằm trong bộ nhớ của `ReservationHandler`. Khi service khởi động lại giữa đợt sale, trạng thái phải được dựng lại chính xác.

Nguyên tắc giống kiến trúc LMAX: **trạng thái = trạng thái ban đầu + phát lại mọi sự kiện đã ghi nhật ký**. Vì `ReservationHandler` xử lý tuần tự và tất định (cùng đầu vào, cùng thứ tự cho cùng kết quả), phát lại nhật ký cho đúng trạng thái cũ.

```java
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

static Map<Long, Integer> replay(Map<Long, Integer> initialStock, Path journal) throws IOException {
    Map<Long, Integer> stock = new HashMap<>(initialStock);
    if (!Files.exists(journal)) return stock;
    try (BufferedReader r = Files.newBufferedReader(journal, StandardCharsets.UTF_8)) {
        String line;
        while ((line = r.readLine()) != null) {
            String[] f = line.split(",");                    // seq,orderId,skuId,quantity
            long sku = Long.parseLong(f[2]);
            int qty = Integer.parseInt(f[3]);
            int left = stock.getOrDefault(sku, 0);
            if (left >= qty) stock.put(sku, left - qty);     // đúng quy tắc như ReservationHandler
        }
    }
    return stock;
}
```

Hàm này phải dùng **đúng** quy tắc của `ReservationHandler`; cách tốt nhất là tách quy tắc ra một class dùng chung cho cả hai, để không bao giờ lệch nhau. Kết quả `replay` được truyền vào constructor của `ReservationHandler` trước khi `start()`.

Lưu ý giới hạn: `BufferedWriter.flush()` chỉ đẩy dữ liệu xuống hệ điều hành, chưa chắc nằm trên đĩa. Nếu cần sống sót qua mất điện, phải `FileChannel.force` (đắt hơn nhiều), hoặc ghi nhật ký lên Kafka với `acks=all`. Với ShopNow, kết quả giữ hàng cuối cùng vẫn được ghi vào database ở bước tạo đơn, nên nhật ký chỉ cần sống sót qua lần khởi động lại thông thường.

### 4.5 Chia tải theo SKU với nhiều handler

Bối cảnh: một thread `ReservationHandler` xử lý được tải hiện tại, nhưng đội muốn dự phòng khi có nhiều SKU nóng cùng lúc.

Disruptor 4.0 đã **bỏ** `WorkerPool` và `WorkHandler` của bản 3.x (cơ chế "mỗi sự kiện chỉ cho một worker"). Cách khuyến nghị là cho nhiều handler cùng đọc mọi sự kiện, mỗi handler **chỉ xử lý phần của mình** theo một khoá chia tải:

```java
final class ShardedReservationHandler implements EventHandler<ReserveEvent> {
    private final int shard;
    private final int shardCount;
    private final Map<Long, Integer> stock = new HashMap<>();   // chỉ chứa SKU của shard này

    ShardedReservationHandler(int shard, int shardCount, Map<Long, Integer> initial) {
        this.shard = shard;
        this.shardCount = shardCount;
        initial.forEach((sku, qty) -> { if (owns(sku)) stock.put(sku, qty); });
    }

    private boolean owns(long skuId) { return Math.floorMod(Long.hashCode(skuId), shardCount) == shard; }

    @Override
    public void onEvent(ReserveEvent e, long sequence, boolean endOfBatch) {
        if (!owns(e.skuId)) return;                  // không phải SKU của mình: bỏ qua, rất rẻ
        int left = stock.getOrDefault(e.skuId, 0);
        e.result = left >= e.quantity ? ReserveResult.RESERVED : ReserveResult.OUT_OF_STOCK;
        if (e.result == ReserveResult.RESERVED) stock.put(e.skuId, left - e.quantity);
    }
}
```

```java
var shards = new ShardedReservationHandler[4];
for (int i = 0; i < shards.length; i++) shards[i] = new ShardedReservationHandler(i, shards.length, initialStock);
disruptor.handleEventsWith(journal).then(shards).then(new ReplyHandler());
```

Mỗi SKU luôn thuộc đúng một shard, nên single writer principle vẫn giữ: mỗi `Map` chỉ có một thread ghi, và mọi yêu cầu cho cùng SKU vẫn được xử lý theo thứ tự. Chia theo SKU (không chia theo `sequence % n`) là bắt buộc ở đây, vì chia theo sequence sẽ cho hai thread cùng sửa một SKU.

Giới hạn: một SKU siêu nóng vẫn chỉ được một thread xử lý, nên thông lượng của SKU đó không tăng khi thêm shard. Đó là đánh đổi cố hữu của mô hình single writer; bù lại, không bao giờ cần khoá.

## 5. Bẫy thường gặp và sự cố

Phần lớn sự cố với Disruptor có cùng một triệu chứng: **hệ thống đứng im, không exception ở phía producer**. Mỗi bẫy dưới đây là một nguyên nhân.

### 5.1 Handler chết vì exception handler mặc định

- **Triệu chứng:** sau một lỗi dữ liệu duy nhất, mọi yêu cầu bắt đầu timeout; `remainingCapacity` về 0 và đứng yên; log có một dòng "Exception processing" rồi im lặng.
- **Nguyên nhân:** `FatalExceptionHandler` mặc định ném lại exception, thread của handler kết thúc; sequence của nó không tăng nữa nên producer không còn chỗ ghi (mục 3.3, đã chạy thử).
- **Cách phát hiện:** thread dump không còn thread `reserve-engine-N` tương ứng; metric độ trễ của handler (cursor trừ sequence của handler) tăng mãi; log "Exception in thread".
- **Cách sửa:** luôn `setDefaultExceptionHandler` (hoặc `handleExceptionsFor(handler).with(...)`) bằng handler log lỗi, báo lỗi cho phía chờ và tiếp tục (mục 4.2). Viết `onEvent` sao cho lỗi dữ liệu được xử lý như kết quả nghiệp vụ, không phải exception.

### 5.2 `next()` mà không `publish()`

- **Triệu chứng:** pipeline dừng ở một sequence cụ thể; producer vẫn publish được các ô sau nhưng không handler nào xử lý tiếp.
- **Nguyên nhân:** code tự gọi `next()`, ghi dữ liệu, gặp exception trước khi gọi `publish(seq)`. Với `MULTI`, ô đó không bao giờ "available", mọi consumer chờ mãi ở đó (mục 3.2).
- **Cách phát hiện:** cursor tăng nhưng sequence của handler đầu tiên đứng yên; thread dump thấy handler chờ trong `waitFor`.
- **Cách sửa:** dùng `publishEvent`/`tryPublishEvent` với translator; nếu buộc phải dùng `next()`, đặt `publish(seq)` trong `finally`.

### 5.3 Giữ tham chiếu tới object sự kiện

- **Triệu chứng:** dữ liệu "tự thay đổi": một đơn hàng được xác nhận với SKU của đơn khác; lỗi chỉ xuất hiện khi tải cao.
- **Nguyên nhân:** handler lưu object sự kiện vào danh sách để xử lý sau, hoặc gửi nó sang thread khác. Sau một vòng, ô đó bị producer ghi đè (mục 3.1).
- **Cách phát hiện:** review code tìm chỗ object sự kiện được lưu vào collection, field, hoặc truyền vào `executor.submit`.
- **Cách sửa:** chép dữ liệu cần thiết sang object bất biến (record) trước khi rời `onEvent`; giao tiếp kết quả qua future hoặc ring buffer đầu ra.

### 5.4 Handler gọi I/O chậm hoặc chặn

- **Triệu chứng:** thông lượng của cả pipeline tụt xuống bằng tốc độ của một lời gọi HTTP hay một câu SQL; độ trễ p99 nhảy vọt khi dịch vụ bên ngoài chậm.
- **Nguyên nhân:** một handler (thường là handler "gửi thông báo" thêm vào sau) gọi I/O đồng bộ trong `onEvent`. Vì mọi handler phía sau và producer chờ handler chậm nhất, một lời gọi 200 ms chặn cả hệ thống.
- **Cách phát hiện:** profiler hoặc JFR cho thấy thread handler phần lớn thời gian ở trạng thái chờ socket; metric độ trễ theo từng handler.
- **Cách sửa:** handler chỉ làm việc trong bộ nhớ; I/O cần thiết (nhật ký) làm theo lô với `endOfBatch`; I/O với hệ thống ngoài chuyển sang hàng đợi hoặc thread pool riêng sau Disruptor.

:::pitfall `ProducerType.SINGLE` với nhiều producer
Khai báo `SINGLE` vì "nhanh hơn" trong khi các thread HTTP cùng publish sẽ khiến hai thread nhận cùng sequence và ghi đè dữ liệu của nhau. Không có exception, chỉ có dữ liệu sai rất khó tái hiện. Chỉ dùng `SINGLE` khi đúng một thread được thiết kế để publish, ví dụ một thread đọc từ socket hoặc từ Kafka consumer.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này đặt Disruptor cạnh các lựa chọn khác để thấy khi nào độ phức tạp của nó là xứng đáng.

**So sánh các cách chuyển dữ liệu giữa thread:**

| Tiêu chí | `ArrayBlockingQueue` | `LinkedBlockingQueue` | Disruptor |
|---|---|---|---|
| Cấp phát mỗi phần tử | Object do bạn tạo | Object + node | Không (ghi vào ô có sẵn) |
| Đồng bộ | Một `ReentrantLock` | Hai khoá (put, take) | CAS (MULTI) hoặc không khoá (SINGLE) |
| Có giới hạn | Có | Tuỳ chọn | Có (luỹ thừa của 2) |
| Nhiều consumer | Mỗi phần tử cho **một** consumer | Như bên trái | Mỗi sự kiện cho **mọi** handler, có đồ thị phụ thuộc |
| Đọc theo lô | `drainTo` (tự viết) | `drainTo` | Có sẵn, có `endOfBatch` |
| Độ phức tạp | Thấp | Thấp | Cao |

**Disruptor hay message broker:**

| Tiêu chí | Disruptor | Kafka |
|---|---|---|
| Phạm vi | Trong một JVM | Giữa các service, nhiều máy |
| Độ bền | Không (tự làm journal) | Có (ghi đĩa, replication) |
| Độ trễ điển hình | Micro giây | Mili giây |
| Mở rộng | Thêm handler/shard trong một máy | Thêm partition, consumer |

Hai thứ thường đi cùng nhau: Kafka đưa sự kiện vào service, một thread Kafka consumer publish vào Disruptor (`SINGLE` producer), engine xử lý trong bộ nhớ.

**Cây quyết định nhanh:**

```text
Cần chuyển dữ liệu giữa các thread trong một JVM?
├─ Vài nghìn sự kiện/giây, xử lý có I/O        → ExecutorService / BlockingQueue
├─ Cần bền vững hoặc qua nhiều service          → Kafka/RabbitMQ (+ Disruptor bên trong nếu cần)
└─ Hàng trăm nghìn+ sự kiện/giây, xử lý trong bộ nhớ,
   cần độ trễ ổn định, muốn single writer       → Disruptor
       ├─ Một thread publish?   → SINGLE, ngược lại MULTI
       ├─ Máy dùng chung?       → Blocking/Sleeping; core riêng → Yielding/BusySpin
       └─ Exception handler riêng, tryPublishEvent, metric độ trễ handler
```

## 7. Vận hành production

Mục này nêu những gì cần theo dõi, cấu hình và kiểm tra để engine Disruptor chạy ổn định, vì khi Disruptor có vấn đề, triệu chứng thường là "đứng im" chứ không phải lỗi rõ ràng.

**Metric cần có** (đăng ký bằng Micrometer, lấy mẫu định kỳ):

| Metric | Cách lấy | Ý nghĩa và ngưỡng cảnh báo |
|---|---|---|
| Ô còn trống | `ringBuffer.remainingCapacity()` | Gần 0 kéo dài: handler không theo kịp hoặc đã chết |
| Độ trễ của từng handler | `ringBuffer.getCursor() - disruptor.getSequenceValueFor(handler)` | Tăng mãi không giảm: handler chết hoặc bị chặn |
| Tỉ lệ từ chối | Đếm `tryPublishEvent` trả `false` | Tăng: cần tăng thông lượng hoặc giới hạn ở tầng trên |
| Kích thước lô | Ghi trong `onBatchStart(batchSize, queueDepth)` | Lô lớn liên tục: hệ thống đang chạy gần giới hạn |
| Thời gian xử lý mỗi sự kiện | Đo trong handler theo lô, không theo sự kiện | Tìm handler chậm nhất |

```java
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

void registerMetrics(MeterRegistry registry, Disruptor<ReserveEvent> d, ReservationHandler reservation) {
    RingBuffer<ReserveEvent> rb = d.getRingBuffer();
    Gauge.builder("reserve_engine.remaining_capacity", rb, RingBuffer::remainingCapacity).register(registry);
    Gauge.builder("reserve_engine.handler_lag", d,
            x -> rb.getCursor() - x.getSequenceValueFor(reservation))
         .tag("handler", "reservation").register(registry);
}
```

**Cấu hình môi trường:**

- **CPU:** với `BlockingWaitStrategy`/`SleepingWaitStrategy`, CPU request của container theo tải thực. Với `YieldingWaitStrategy`/`BusySpinWaitStrategy`, mỗi handler chiếm gần trọn một core: CPU limit phải lớn hơn tổng số handler cộng phần cho thread HTTP, nếu không sẽ bị throttling. Trên máy chủ riêng, có thể ghim thread vào core (thư viện như Java-Thread-Affinity của OpenHFT) và cô lập core khỏi bộ lập lịch.
- **GC:** đường đi nóng không cấp phát, nhưng code xung quanh (controller, JSON) vẫn tạo rác. Kiểm tra GC log để chắc pause GC không phải nguồn độ trễ lớn nhất.
- **Heap:** cộng kích thước ring buffer (số ô × kích thước sự kiện) và trạng thái trong bộ nhớ (`stock`) vào tính toán `-Xmx`.

**Chẩn đoán khi "đứng im":**

1. Thread dump (`jcmd <pid> Thread.print`): các thread `reserve-engine-N` còn sống không, đang ở đâu? Thread nằm ở `waitFor` nghĩa là đang chờ đầu vào hoặc chờ handler trước; nằm trong code nghiệp vụ nghĩa là đang chậm hoặc kẹt.
2. So cursor với sequence từng handler: handler nào đứng yên là thủ phạm.
3. Tìm trong log dòng lỗi đầu tiên của exception handler.
4. JFR (`jcmd <pid> JFR.start duration=60s filename=engine.jfr`): xem thread handler tốn thời gian ở đâu, có bị chờ khoá hay I/O không.

**Tắt an toàn và triển khai:**

- Ngừng nhận request mới **trước** (readiness probe báo không sẵn sàng), rồi `disruptor.shutdown(timeout)` để xử lý hết sự kiện đã nhận, rồi đóng file nhật ký. `SmartLifecycle` của mục 4.2 làm theo thứ tự này nếu cấu hình graceful shutdown của Spring Boot (`server.shutdown=graceful`).
- Mỗi instance giữ trạng thái riêng trong bộ nhớ, nên với engine single writer, **mỗi SKU chỉ được một instance phụ trách** (định tuyến theo SKU ở load balancer hoặc chạy một instance chủ động và một dự phòng). Hai instance cùng giữ hàng cho một SKU sẽ bán vượt.

**Checklist trước khi lên production:**

- [ ] Exception handler riêng cho mọi handler, đã test với sự kiện lỗi.
- [ ] Producer dùng `tryPublishEvent` hoặc có timeout; chính sách khi đầy đã được nghiệp vụ duyệt.
- [ ] `ProducerType` đúng với số thread publish thực tế.
- [ ] Wait strategy phù hợp CPU limit; đã đo CPU khi rảnh.
- [ ] Metric ô còn trống và độ trễ từng handler, có cảnh báo.
- [ ] Nhật ký và quy trình phát lại đã được test bằng cách khởi động lại giữa lúc có tải.
- [ ] Không handler nào gọi I/O chặn với hệ thống ngoài.

## 8. Góc phỏng vấn

Câu hỏi về Disruptor thường dùng để kiểm tra hiểu biết về concurrency ở mức phần cứng: vì sao khoá chậm, false sharing là gì, và làm sao phối hợp thread mà không khoá.

:::interview "Vì sao Disruptor nhanh hơn ArrayBlockingQueue?"
**Trả lời theo bốn ý:**

1. **Không cấp phát:** ring buffer tạo sẵn mọi ô, producer ghi đè vào ô có sẵn, đường nóng không tạo rác cho GC.
2. **Không khoá:** producer và mỗi consumer chỉ ghi sequence của riêng mình; với một producer, giành ô không cần CAS; với nhiều producer, dùng CAS thay cho khoá. `ArrayBlockingQueue` dùng một `ReentrantLock` cho cả put và take.
3. **Chống false sharing:** sequence được đệm để nằm riêng cache line, các core không vô hiệu cache của nhau.
4. **Đọc theo lô:** consumer lấy mọi sự kiện đã có trong một lần chờ, chi phí đồng bộ chia cho cả lô; `endOfBatch` cho phép gom I/O.

**Điểm cộng:** nêu wait strategy là đánh đổi độ trễ lấy CPU; giải thích quan hệ happens-before qua việc ghi/đọc sequence; nhắc kiến trúc LMAX với một thread nghiệp vụ single writer.

**Câu trả lời bị trừ điểm:** "vì nó dùng mảng thay vì danh sách liên kết", chỉ nói một ý và bỏ qua khoá, cấp phát, cache.
:::

:::interview "Dùng Disruptor trong một service thật, những gì có thể làm nó đứng im và bạn phòng tránh thế nào?"
**Trả lời theo nguyên nhân:**

- Handler ném exception với `FatalExceptionHandler` mặc định: thread handler chết, ring đầy. Cài exception handler riêng.
- Producer gọi `next()` mà không `publish()` khi lỗi: consumer kẹt ở ô đó. Dùng `publishEvent` hoặc `publish` trong `finally`.
- Handler gọi I/O chậm: cả pipeline chậm theo handler chậm nhất. Giữ handler trong bộ nhớ, I/O theo lô.
- Ring đầy với `next()` chặn thread HTTP: dùng `tryPublishEvent`, trả 503.

**Cách theo dõi:** metric `remainingCapacity`, độ trễ từng handler (cursor trừ sequence handler), thread dump tìm thread handler.

**Câu trả lời bị trừ điểm:** "Disruptor không khoá nên không bao giờ bị kẹt".
:::

## Key takeaways

- Disruptor là ring buffer cấp phát sẵn, kích thước luỹ thừa của 2, phối hợp thread bằng sequence `long` thay vì khoá.
- Mỗi handler chạy một thread, đọc theo lô, phụ thuộc nhau qua barrier; handler chậm nhất quyết định thông lượng.
- Single writer: một thread sở hữu trạng thái nghiệp vụ nên không cần khoá và không bao giờ bán vượt.
- Exception handler mặc định giết thread handler; luôn cài handler riêng, dùng `tryPublishEvent` và trả 503 khi đầy.
- Wait strategy đổi độ trễ lấy CPU; Yielding/BusySpin chỉ dùng khi có core riêng cho từng handler.
- Theo dõi ô còn trống và độ trễ từng handler; trạng thái trong bộ nhớ cần journal và phát lại khi khởi động.
