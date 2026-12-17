---
id: art-java-lmax-disruptor
slug: java-lmax-disruptor
title: "LMAX Disruptor: ring buffer, sequence và trao đổi dữ liệu giữa thread độ trễ thấp"
summary: "Cách LMAX Disruptor 4.x thay hàng đợi có khoá bằng ring buffer cấp phát sẵn và sequence: cơ chế SINGLE/MULTI producer, batching, wait strategy, chống false sharing, engine giữ hàng single-writer và chẩn đoán khi treo production."
topic: java
subtopic: "Concurrency/JMM"
level: advanced
readTimeMin: 27
tags: [disruptor, ring-buffer, low-latency, false-sharing, mechanical-sympathy, single-writer]
updatedAt: 2026-12-12
relatedQuestions: [q-java-46, q-java-47]
relatedArticles: [java-concurrency-toolkit, java-memory-model]
---

Khi hệ thống phải đẩy hàng trăm nghìn đến hàng triệu sự kiện mỗi giây giữa các thread trong cùng một JVM, chính chiếc `BlockingQueue` ở giữa lại trở thành nút cổ chai: các thread tranh nhau một khoá `ReentrantLock`, liên tục cấp phát object mới cho GC dọn và đá nhau khỏi CPU cache line. **LMAX Disruptor** được sàn giao dịch tài chính LMAX xây dựng để giải quyết đúng điểm nghẽn này bằng ring buffer cấp phát sẵn và các con trỏ sequence không khoá. Nắm được Disruptor giúp bạn hiểu sâu concurrency tới tầng phần cứng và dựng được các engine độ trễ thấp (khớp lệnh, giữ vé, flash sale) an toàn trên production.

*(Đã biết ring buffer và khái niệm sequence? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng tới Mục 2–3 để xem sơ đồ MULTI producer, pipeline Disruptor 4.0 trong Spring Boot 3, sharding thay `WorkerPool` và vận hành production ở Mục 6.)*

## 1. Tổng quan: bài toán và bản chất của LMAX Disruptor

### 1.1 Vấn đề thực tế

Đợt flash sale 11/11 của **ShopNow** mở bán 5.000 suất điện thoại với hàng chục nghìn request/giây dồn vào đúng vài SKU nóng. Cả hai thiết kế truyền thống đều gãy dưới tải:

- **Khoá dòng database (`SELECT ... FOR UPDATE`):** mọi request cùng SKU xếp hàng sau một row lock trong PostgreSQL; p99 vọt lên hàng giây, connection pool cạn sạch và kéo chết cả các API khác.
- **Single-writer trong RAM qua `ArrayBlockingQueue`:** giữ tồn kho trong `HashMap` do đúng một thread xử lý để loại bỏ lock database và chống bán vượt. Nhưng khi tải tăng mạnh, profiler chỉ ra nút thắt rơi ngay vào chiếc hàng đợi: hàng trăm thread HTTP tranh nhau một `ReentrantLock` duy nhất của `ArrayBlockingQueue`, worker bị đánh thức–ngủ liên tục, và mỗi request tạo thêm object mới làm tăng áp lực Minor GC.

Mô hình một thread sở hữu trạng thái (**Single Writer Principle**) hoàn toàn đúng — bài toán còn lại là làm sao **chuyền sự kiện giữa các thread với chi phí gần bằng 0**.

### 1.2 Disruptor là gì và đứng ở đâu trong hệ thống

**LMAX Disruptor** (mã nguồn mở từ 2011; phiên bản hiện tại **4.x** yêu cầu Java 11+) là thư viện Java truyền sự kiện giữa các thread **bên trong một JVM** qua một **ring buffer** (mảng vòng tròn cấp phát sẵn) và phối hợp bằng các **sequence** (`long` chỉ tăng) thay cho khoá. Trong bài *"The LMAX Architecture"* (2011) của Martin Fowler, kiến trúc một thread nghiệp vụ nhận đầu vào qua Disruptor đạt thông lượng khoảng 6 triệu order/giây.

Ba ý tưởng cốt lõi của Disruptor:
1. **Cấp phát một lần lúc khởi động:** mọi ô sự kiện được tạo sẵn qua `EventFactory`; producer chỉ ghi đè vào ô có sẵn nên đường nóng không sinh rác GC.
2. **Mỗi bên chỉ ghi con trỏ của mình:** producer ghi cursor, mỗi consumer tự ghi sequence của riêng nó (không dùng chung khoá như hàng đợi).
3. **Đọc theo lô (batching) và multicast:** consumer lấy trọn mọi sự kiện đã sẵn sàng trong một lần chờ (có cờ `endOfBatch` để gom I/O), và **mọi** consumer đều thấy **mọi** sự kiện theo đồ thị phụ thuộc.

```text
  Thread HTTP 1 -+                      +-> JournalHandler (ghi log)
  Thread HTTP 2 -+-> RingBuffer (32768) |
  Thread HTTP N -+    cấp phát sẵn      +-> ReservationHandler (trừ kho)
   (producer)                                  |
                                               +-> ReplyHandler (trả HTTP)
                                                   (mỗi handler = 1 thread)
```

Cần tách bạch rõ: Disruptor **không phải message broker** — không ghi đĩa tự động, không qua mạng và mất sạch dữ liệu trong RAM nếu tiến trình chết (nên kiến trúc LMAX luôn kèm bước ghi **journal** để replay khi khởi động lại).

## 2. Kiến trúc và cơ chế hoạt động

Mô hình tư duy xuyên suốt của Disruptor là **một mảng vòng cố định, nhiều con trỏ `long` đuổi nhau** — không con trỏ nào vượt con trỏ trước nó, và producer không được vượt quá 1 vòng so với consumer chậm nhất:

```text
 sequence:       ... 1021 1022 1023 1024 1025 1026 1027 ...
 ô (seq & 1023):     1021 1022 1023    0    1    2    3
                       ^              ^              ^
                       |              |              +- producer cursor (1027)
                       |              +- JournalHandler (1024)
                       +- ReplyHandler / gating sequence (chậm nhất: 1021)
 Quy tắc: producer < gating + N  |  handler sau <= handler trước <= cursor
```

| Thành phần | Vai trò cốt lõi |
|---|---|
| **Ring buffer** | Mảng `Object[]` kích thước `N` **bắt buộc là luỹ thừa của 2**, cấp phát sẵn lúc startup |
| **`Sequence`** | Bộ đếm `long` bắt đầu từ `-1`, chỉ tăng, có padding 56 byte hai bên chống false sharing |
| **Cursor** | Sequence cao nhất đã được producer giành/publish |
| **`Sequencer`** | `SingleProducerSequencer` (không CAS) hoặc `MultiProducerSequencer` (CAS + `availableBuffer`) |
| **Gating sequence** | Sequence của consumer cuối cùng; producer bị chặn nếu sắp ghi đè lên nó |
| **`SequenceBarrier`** | Rào chắn mỗi handler chờ trước khi đọc (theo dõi cursor và sequence của handler đứng trước) |
| **`WaitStrategy`** | Chính sách chờ của consumer khi chưa có sự kiện mới (đổi CPU lấy độ trễ) |

### 2.1 Ring buffer, phép `& (N - 1)` và quy tắc dùng lại sự kiện

Vì kích thước `N` luôn là **luỹ thừa của 2** (nếu không Disruptor ném `IllegalArgumentException`), vị trí ô trong mảng chỉ tốn một lệnh CPU bitmask: `index = sequence & (N - 1)` thay vì phép chia `%`. Kiểu `long` tăng 100 triệu lần/giây phải mất gần 3.000 năm mới tràn nên không bao giờ cần quay vòng sequence.

Điểm bắt buộc phải nhớ: object sự kiện là **mutable** và được **tái sử dụng vô hạn**. Với 65.536 ô × ~64 byte, toàn bộ ring chỉ chiếm khoảng 4 MB (số liệu minh hoạ) và nằm ổn định ở Old Gen. Handler **tuyệt đối không** lưu tham chiếu tới object sự kiện sau khi `onEvent()` trả về vì vòng sau producer sẽ ghi đè lên chính object đó.

### 2.2 Producer giành ô và publish (`SINGLE` vs `MULTI`)

Ghi sự kiện luôn gồm hai pha — **claim** (giành sequence) và **publish** (báo đã ghi xong):

- **`ProducerType.SINGLE`:** chỉ đúng một thread ghi nên biến `nextValue` không cần `volatile` hay CAS. Producer kiểm tra wrap point (`s - N`) với giá trị gating sequence được cache (chỉ đọc lại khi sắp chạm vòng, đầy thì `LockSupport.parkNanos(1)`), ghi field vào ô `s & (N - 1)`, rồi gọi `publish(s)` thực hiện release-store (qua `VarHandle` ở Disruptor 4) tạo quan hệ **happens-before** trong JMM để consumer thấy đủ dữ liệu.
- **`ProducerType.MULTI`:** nhiều thread giành sequence đồng thời bằng **CAS** trên cursor (không khoá). Vì thread giành `1025` có thể ghi xong trước thread giành `1024`, Disruptor dùng thêm mảng **`availableBuffer`** lưu số vòng (`sequence >>> indexShift`) cho từng ô. Consumer chỉ được đọc tới sequence liên tục cao nhất đã đánh dấu available — không bao giờ đọc nhảy cóc qua ô ghi dở.

Sơ đồ dưới đây theo dõi hai thread HTTP publish lệch thứ tự trên `MultiProducerSequencer`:

```flow
title: Hai producer giành và publish lệch thứ tự trên MULTI Sequencer
actors: Thread HTTP A, Thread HTTP B, MultiSequencer, ReservationHandler
Thread HTTP A -> MultiSequencer: next() | CAS cursor 1023 -> 1024 (A giành 1024).
Thread HTTP B -> MultiSequencer: next() | CAS cursor 1024 -> 1025 (B giành 1025, không chờ khoá).
Thread HTTP B -> Thread HTTP B: ghi orderId, skuId vào ô 1 | 1025 & 1023 = 1.
Thread HTTP B -> MultiSequencer: publish(1025) | Đánh dấu availableBuffer[1] = vòng 1.
ReservationHandler -> MultiSequencer: có sự kiện mới sau 1023? | Cursor đã là 1025 nhưng ô 1024 chưa xong.
MultiSequencer --> ReservationHandler: chỉ mới tới 1023 | Không được đọc nhảy cóc qua ô 1024 đang ghi dở.
Thread HTTP A -> Thread HTTP A: ghi dữ liệu vào ô 0 | A xong chậm hơn B một nhịp.
Thread HTTP A -> MultiSequencer: publish(1024) | Đánh dấu availableBuffer[0] = vòng 1.
ReservationHandler -> MultiSequencer: có sự kiện mới sau 1023?
MultiSequencer --> ReservationHandler: tới 1025 | Cả 1024 và 1025 đều available -> xử lý gọn lô 2 sự kiện.
```

Mọi sequence đã `next()` **bắt buộc** phải gọi `publish()` kể cả khi lỗi, nếu không ô đó mãi không available và làm đóng băng toàn bộ consumer phía sau. Do đó luôn ưu tiên `publishEvent` / `tryPublishEvent` (có `finally` tự publish).

### 2.3 Consumer batching, đồ thị phụ thuộc và bẫy `FatalExceptionHandler`

Mỗi `EventHandler` chạy trên một thread riêng bên trong `BatchEventProcessor`: gọi `barrier.waitFor(nextSequence)` để nhận sequence cao nhất hiện có (ví dụ 38 sự kiện cùng lúc), chạy `onBatchStart(batchSize, queueDepth)`, lặp `onEvent(e, seq, endOfBatch)` (cờ `endOfBatch = true` ở phần tử cuối để gom flush I/O), rồi mới cập nhật sequence của mình một lần ở cuối lô.

DSL `disruptor.handleEventsWith(a, b).then(c)` tạo đồ thị phụ thuộc: `a` và `b` đọc song song mọi sự kiện; barrier của `c` chờ `min(seq(a), seq(b))`, đảm bảo `c` thấy an toàn mọi dữ liệu mà `a`/`b` ghi vào object sự kiện nhờ happens-before của sequence; và producer lấy sequence của `c` làm gating sequence.

**Cảnh báo cực quan trọng về Exception:** mặc định Disruptor cài **`FatalExceptionHandler`** — khi `onEvent()` ném bất kỳ unchecked exception nào, nó log một dòng rồi ném lại `RuntimeException`, **giết chết luôn thread của handler**. Sequence của handler đó đứng im, ring nhanh chóng đầy và cả hệ thống đóng băng. Bắt buộc phải cài `ExceptionHandler` riêng trước khi lên production.

### 2.4 Wait Strategy, Mechanical Sympathy và Backpressure

**Chọn `WaitStrategy`** là bài toán đánh đổi trực tiếp giữa độ trễ và mức đốt CPU khi rảnh:

| `WaitStrategy` | Cơ chế chờ | Độ trễ | CPU khi rảnh | Khi nào dùng |
|---|---|---|---|---|
| `BlockingWaitStrategy` (**mặc định**) | Lock + `Condition` ngủ chờ đánh thức | Cao nhất nhóm | Gần 0% | Mặc định, container K8s dùng chung CPU |
| `LiteBlockingWaitStrategy` | Tối ưu bỏ tín hiệu đánh thức thừa | Như Blocking | Gần 0% | Thay nhẹ cho Blocking |
| `SleepingWaitStrategy` | Spin 200 vòng → `Thread.yield()` → `parkNanos(100)` | Trung bình | Thấp | Log bất đồng bộ, cân bằng tốt trên cloud |
| `YieldingWaitStrategy` | Spin 100 vòng → `Thread.yield()` liên tục | Thấp | ~1 core / handler | Độ trễ thấp, số handler < số core riêng |
| `BusySpinWaitStrategy` | Spin liên tục (`Thread.onSpinWait()`) | Thấp nhất (µs) | 100% 1 core / handler | Máy bare-metal cô lập core riêng cho từng handler |
| `TimeoutBlockingWaitStrategy` | Blocking có hạn, hết giờ gọi `onTimeout()` | Như Blocking | Gần 0% | Handler cần tự flush định kỳ lúc vắng tải |

*(Đặt `Yielding` hoặc `BusySpin` trong container Kubernetes giới hạn 2 CPU với 3 handler sẽ gây CPU throttling nặng, độ trễ thậm chí tệ hơn `BlockingWaitStrategy`.)*

**Ba yếu tố Mechanical Sympathy (thấu hiểu phần cứng):**
1. **Chống false sharing:** trên x86 một cache line dài 64 byte; nếu cursor của producer và sequence của consumer nằm chung cache line, hai core liên tục vô hiệu cache của nhau. Class `Sequence` của Disruptor tự chèn **56 byte padding ở cả hai phía** qua phân cấp kế thừa (do `@jdk.internal.vm.annotation.Contended` cần cờ `-XX:-RestrictContended` với code ứng dụng).
2. **Zero allocation trên đường nóng:** tái sử dụng ô sự kiện, tránh Minor GC pause.
3. **Truy cập mảng tuần tự:** giúp CPU hardware prefetcher nạp trước bộ nhớ hiệu quả, khác hẳn nhảy con trỏ rải rác trên heap của `LinkedBlockingQueue`.

**Backpressure khi ring buffer đầy:** `next()` / `publishEvent()` sẽ **chặn** thread producer (treo thread Tomcat); với HTTP producer phải dùng **`tryPublishEvent()`** (trả `false` ngay khi đầy) để trả HTTP 503 + `Retry-After`. Kích thước ring nên đủ hấp thụ đỉnh tải ngắn nhưng không quá to làm tăng thời gian chờ tối đa (ví dụ thông lượng 500.000 sự kiện/giây, đỉnh tải 50 ms → ~25.000 ô → chọn **`32_768`**; nếu chọn 1 triệu ô thì lúc nghẽn thời gian chờ lên tới 2 giây, vượt timeout client).

## 3. Triển khai thực tế và kiểm thử

Mục này dựng engine giữ hàng flash sale cho ShopNow bằng **Disruptor 4.0.0** trên Java 21 và Spring Boot 3.x (`com.lmax:disruptor:4.0.0`).

### 3.1 `ReserveEvent` và 3 handler Single-Writer (`Journal → Reservation → Reply`)

Object sự kiện phải có hàm `clear()` để giải phóng tham chiếu `CompletableFuture`, tránh ring buffer 32.768 ô giữ lại hàng chục nghìn future cũ trên heap:

```java
public final class ReserveEvent {
    long orderId;
    long skuId;
    int quantity;
    CompletableFuture<ReserveResult> reply;
    ReserveResult result; // JournalHandler (nếu lỗi) hoặc ReservationHandler ghi

    void clear() {
        orderId = 0;
        skuId = 0;
        quantity = 0;
        reply = null;
        result = null;
    }
}

public enum ReserveResult { RESERVED, OUT_OF_STOCK, REJECTED_BUSY }
```

Pipeline 3 bước: `JournalHandler` ghi log theo lô nhờ `endOfBatch`, `ReservationHandler` dùng `HashMap` thường (Single Writer — không cần khoá), và `ReplyHandler` dọn ô rồi mới hoàn thành future:

```java
final class JournalHandler implements EventHandler<ReserveEvent> {
    private final BufferedWriter out;

    JournalHandler(BufferedWriter out) { this.out = out; }

    @Override
    public void onEvent(ReserveEvent e, long seq, boolean endOfBatch) {
        try {
            out.write(seq + "," + e.orderId + "," + e.skuId + "," + e.quantity);
            out.newLine();
            if (endOfBatch) out.flush(); // 1 lần flush cho cả lô sự kiện
        } catch (IOException ex) {
            e.result = ReserveResult.REJECTED_BUSY; // đánh dấu lỗi để bước sau bỏ qua
            throw new UncheckedIOException(ex);
        }
    }
}

final class ReservationHandler implements EventHandler<ReserveEvent> {
    private final Map<Long, Integer> stock = new HashMap<>(); // chỉ 1 thread chạm vào

    ReservationHandler(Map<Long, Integer> initial) { stock.putAll(initial); }

    @Override
    public void onEvent(ReserveEvent e, long seq, boolean endOfBatch) {
        if (e.result != null) return; // đã bị lỗi ở bước journal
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
    public void onEvent(ReserveEvent e, long seq, boolean endOfBatch) {
        var reply = e.reply;
        var result = e.result;
        e.clear();              // dọn sạch ô TRƯỚC khi báo xong cho thread HTTP
        reply.complete(result);
    }
}
```

Lưu ý quyết định nghiệp vụ ở `JournalHandler`: khi ghi nhật ký lỗi, nó gán `e.result = REJECTED_BUSY` để `ReservationHandler` không trừ tồn kho cho sự kiện chưa được ghi nhận. Ngoài ra `BufferedWriter.flush()` chỉ đẩy tới OS page cache; nếu cần bền vững tuyệt đối qua mất điện, dùng `FileChannel.force(false)` hoặc ghi journal sang Kafka `acks=all`. Khi khởi động lại, trạng thái `stock` được dựng lại tất định bằng cách **replay** toàn bộ file journal từ trạng thái ban đầu (dùng chung đúng hàm logic trừ kho với `ReservationHandler`).

### 3.2 Dựng `ReservationEngine` trong Spring Boot 3 và publish không chặn

Tích hợp `SmartLifecycle` để Spring khởi động và tắt Disruptor sạch sẽ, kèm `ReplyingExceptionHandler` thay cho `FatalExceptionHandler` mặc định:

```java
public class ReservationEngine implements SmartLifecycle {
    private final Disruptor<ReserveEvent> disruptor;
    private RingBuffer<ReserveEvent> ringBuffer;
    private volatile boolean running;

    public ReservationEngine(JournalHandler journal, ReservationHandler reservation) {
        AtomicInteger n = new AtomicInteger();
        ThreadFactory threads = r -> new Thread(r, "reserve-engine-" + n.incrementAndGet());
        disruptor = new Disruptor<>(ReserveEvent::new, 32_768, threads,
                ProducerType.MULTI, new SleepingWaitStrategy());
        disruptor.setDefaultExceptionHandler(new ReplyingExceptionHandler());
        disruptor.handleEventsWith(journal).then(reservation).then(new ReplyHandler());
    }

    @Override public void start() { ringBuffer = disruptor.start(); running = true; }

    @Override public void stop() {
        running = false;
        try {
            disruptor.shutdown(5, TimeUnit.SECONDS); // chờ chạy hết sự kiện đã publish
        } catch (TimeoutException e) {
            disruptor.halt();
        }
    }

    @Override public boolean isRunning() { return running; }

    public CompletableFuture<ReserveResult> reserve(long orderId, long skuId, int qty) {
        var reply = new CompletableFuture<ReserveResult>();
        boolean ok = ringBuffer.tryPublishEvent((e, seq, id, r) -> {
            e.orderId = id;
            e.skuId = skuId;
            e.quantity = qty;
            e.reply = r;
        }, orderId, reply);
        if (!ok) return CompletableFuture.completedFuture(ReserveResult.REJECTED_BUSY);
        return reply.orTimeout(500, TimeUnit.MILLISECONDS);
    }
}
```

`ReplyingExceptionHandler` log lỗi, hoàn thành `reply.completeExceptionally(ex)` (nếu chưa xong) và **không ném lại** để thread handler tiếp tục chạy:

```java
final class ReplyingExceptionHandler implements ExceptionHandler<ReserveEvent> {
    private static final Logger log = LoggerFactory.getLogger(ReplyingExceptionHandler.class);

    @Override
    public void handleEventException(Throwable ex, long seq, ReserveEvent e) {
        log.error("Lỗi xử lý seq={} order={}", seq, e.orderId, ex);
        if (e.reply != null && !e.reply.isDone()) {
            e.reply.completeExceptionally(ex);
        }
        e.clear();
    }

    @Override public void handleOnStartException(Throwable ex) { log.error("Lỗi start", ex); }
    @Override public void handleOnShutdownException(Throwable ex) { log.error("Lỗi stop", ex); }
}
```

Controller Spring MVC trả thẳng `CompletableFuture<ResponseEntity<...>>` (map `RESERVED` → 201, `OUT_OF_STOCK` → 409, `REJECTED_BUSY` → 503 + `Retry-After`, timeout → 504) nên thread Tomcat được giải phóng ngay sau `tryPublishEvent`. Sơ đồ dưới đây mô tả trọn vòng đời một request và nhánh backpressure khi ring đầy:

```flow
title: Luồng yêu cầu giữ hàng qua Disruptor và nhánh trả 503 khi ring đầy
actors: Thread HTTP, RingBuffer, Journal & Reservation, ReplyHandler
Thread HTTP -> RingBuffer: tryPublishEvent(orderId=42, sku=7, reply) | Không chặn Tomcat; trả CompletableFuture cho Spring MVC.
RingBuffer --> Thread HTTP: true
RingBuffer -> Journal & Reservation: lô sự kiện tới seq 1025 | JournalHandler ghi cả lô, flush 1 lần khi endOfBatch.
Journal & Reservation -> Journal & Reservation: stock[7] = 37 - 1 | ReservationHandler single-writer, không cần khoá.
Journal & Reservation -> ReplyHandler: e.result = RESERVED | Happens-before qua sequence giữa 2 handler.
ReplyHandler -> ReplyHandler: copy reply/result rồi e.clear() | Dọn sạch ô trước khi producer dùng lại ở vòng sau.
ReplyHandler --> Thread HTTP: reply.complete(RESERVED) | Spring MVC trả HTTP 201 trên thread async.
note: Nhánh đầy: cả 32.768 ô chưa được dọn kịp
Thread HTTP -> RingBuffer: tryPublishEvent(...)
RingBuffer -x Thread HTTP: false -> HTTP 503 Retry-After | Từ chối tức thời, giữ Tomcat khoẻ mạnh.
```

### 3.3 Chia tải nhiều thread trong Disruptor 4.0 (thay `WorkerPool`) và JUnit test

**Disruptor 4.0 đã xoá bỏ `WorkerPool` và `WorkHandler`** của bản 3.x. Cách chuẩn để mở rộng lên nhiều core mà vẫn giữ nguyên **Single Writer Principle** là tạo `N` `ShardedReservationHandler` chạy song song — mọi handler đọc cùng ring buffer nhưng mỗi handler chỉ xử lý đúng các SKU thuộc shard của mình (`Math.floorMod(Long.hashCode(skuId), shardCount) == shard`, **không** chia theo `sequence % n` vì sẽ làm 2 thread sửa chung 1 SKU):

```java
final class ShardedReservationHandler implements EventHandler<ReserveEvent> {
    private final int shard;
    private final int shardCount;
    private final Map<Long, Integer> stock = new HashMap<>();

    ShardedReservationHandler(int shard, int shardCount, Map<Long, Integer> initial) {
        this.shard = shard;
        this.shardCount = shardCount;
        initial.forEach((sku, qty) -> { if (owns(sku)) stock.put(sku, qty); });
    }

    private boolean owns(long skuId) {
        return Math.floorMod(Long.hashCode(skuId), shardCount) == shard;
    }

    @Override
    public void onEvent(ReserveEvent e, long seq, boolean endOfBatch) {
        if (!owns(e.skuId) || e.result != null) return; // bỏ qua rất rẻ
        int left = stock.getOrDefault(e.skuId, 0);
        e.result = left >= e.quantity ? ReserveResult.RESERVED : ReserveResult.OUT_OF_STOCK;
        if (e.result == ReserveResult.RESERVED) stock.put(e.skuId, left - e.quantity);
    }
}
// Gắn vào pipeline: disruptor.handleEventsWith(journal).then(shards).then(new ReplyHandler());
```

Viết unit test đa luồng kiểm chứng đồng thời không bán vượt suất (và viết thêm một test với ring 8 ô + handler ngủ 50 ms để khẳng định `tryPublishEvent` trả `REJECTED_BUSY` thay vì treo):

```java
@Test
void neverOversellsUnderConcurrentLoad() throws Exception {
    var reserved = new AtomicInteger();
    var tasks = new ArrayList<CompletableFuture<ReserveResult>>();
    for (int i = 0; i < 1_000; i++) {
        tasks.add(engine.reserve(i, 7L, 1)); // kho ban đầu SKU 7 = 100 suất
    }
    for (var f : tasks) {
        if (f.get(5, TimeUnit.SECONDS) == ReserveResult.RESERVED) reserved.incrementAndGet();
    }
    assertThat(reserved.get()).isEqualTo(100);
}
```

## 4. Bẫy thường gặp và sự cố

Hầu hết sự cố với Disruptor có chung một triệu chứng đáng sợ: **pipeline đứng im hoàn toàn nhưng producer không thấy exception rõ ràng**.

### 4.1 Handler chết vì `FatalExceptionHandler` mặc định

- **Triệu chứng:** Sau một sự kiện lỗi dữ liệu duy nhất, toàn bộ request mới đều timeout hoặc trả 503; `remainingCapacity` tụt về 0 và đứng cứng.
- **Nguyên nhân:** `FatalExceptionHandler` ném lại exception khiến thread `BatchEventProcessor` kết thúc; gating sequence đóng băng và ring buffer đầy ngay sau đó.
- **Cách phát hiện:** Thread dump không còn thấy thread `reserve-engine-N`; metric `handler_lag` tăng mãi; log xuất hiện một dòng `Exception processing` duy nhất trước khi im lặng.
- **Cách sửa:** Bắt buộc cấu hình `setDefaultExceptionHandler(...)` (hoặc `handleExceptionsFor(...)`) log lỗi, trả lỗi về future và tiếp tục; xử lý lỗi nghiệp vụ như kết quả bình thường thay vì ném exception.

### 4.2 Tự gọi `next()` nhưng quên `publish()` khi gặp lỗi

- **Triệu chứng:** Pipeline đóng băng tại đúng một sequence; cursor tiếp tục tăng tới khi đầy ring nhưng mọi handler không nhúc nhích.
- **Nguyên nhân:** Code gọi tay `long seq = rb.next()` rồi ném exception trước `rb.publish(seq)`. Trên `MultiProducerSequencer`, ô đó không bao giờ được đánh dấu available nên mọi consumer đứng chờ vĩnh viễn ở đó.
- **Cách phát hiện:** `cursor` tăng nhưng sequence của handler đầu tiên đứng yên; thread dump thấy handler đứng mãi ở `SequenceBarrier.waitFor`.
- **Cách sửa:** Luôn dùng `tryPublishEvent` / `publishEvent` với translator; nếu buộc dùng `next()`, bắt buộc đặt `rb.publish(seq)` trong `finally`.

### 4.3 Giữ tham chiếu tới object sự kiện sau khi rời `onEvent()`

- **Triệu chứng:** Dữ liệu tự biến đổi kỳ lạ dưới tải cao: đơn hàng A nhận kết quả hoặc SKU của đơn hàng B.
- **Nguyên nhân:** Handler lưu trực tiếp `ReserveEvent` vào một `List` gom batch hoặc đẩy sang `ExecutorService` khác; khi ring buffer quay hết một vòng, producer ghi đè lên đúng object đó.
- **Cách phát hiện:** Review tìm chỗ truyền tham số `event` ra khỏi phạm vi `onEvent()`; tái hiện nhanh bằng test tải lớn với ring nhỏ (64 ô).
- **Cách sửa:** Copy các field cần thiết sang Java `record` bất biến trước khi rời `onEvent()`.

### 4.4 Gọi I/O chậm đồng bộ bên trong `EventHandler`

- **Triệu chứng:** Thông lượng toàn hệ thống tụt thê thảm xuống bằng tốc độ một lời gọi HTTP/SQL; p99 tăng vọt mỗi khi downstream chập chờn.
- **Nguyên nhân:** Một handler (thường là handler gửi thông báo thêm sau) gọi HTTP hoặc DB blocking trong `onEvent()`; vì mọi handler sau và producer phụ thuộc vào handler chậm nhất, một lời gọi 200 ms kéo đứng cả ring buffer.
- **Cách phát hiện:** Chạy JFR hoặc async-profiler thấy thread `reserve-engine-*` dành phần lớn thời gian chờ socket; metric `handler_lag` tăng cao ở đúng handler đó.
- **Cách sửa:** Handler chỉ xử lý logic trong bộ nhớ (hoặc gom ghi tuần tự bằng `endOfBatch`); mọi lời gọi HTTP/DB ra ngoài phải tách sang thread pool riêng hoặc message queue sau Disruptor.

:::pitfall Khai báo `ProducerType.SINGLE` khi thực tế có nhiều thread publish
Chọn `SINGLE` để "tối ưu thêm chút hiệu năng" trong khi nhiều thread Tomcat cùng gọi `tryPublishEvent` sẽ khiến hai thread nhận trùng cùng một sequence và ghi đè lẫn nhau **không hề báo lỗi**. Chỉ dùng `SINGLE` khi kiến trúc cam kết tuyệt đối chỉ có đúng 1 thread publish (ví dụ 1 Kafka consumer thread đẩy sự kiện vào Disruptor).
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | `ArrayBlockingQueue` | `LinkedBlockingQueue` | **LMAX Disruptor 4** | **Kafka** |
|---|---|---|---|---|
| **Phạm vi & độ bền** | Trong 1 JVM, mất khi tắt | Trong 1 JVM, mất khi tắt | Trong 1 JVM (tự làm journal) | Cụm nhiều máy, bền vững đĩa |
| **Cấp phát đường nóng** | Object do bạn tạo | Object + Node mỗi phần tử | **0** (tái sử dụng ô cấp sẵn) | Qua mạng / batch byte |
| **Đồng bộ** | 1 `ReentrantLock` chung | 2 lock (`put`, `take`) | Không khoá (`SINGLE`) / CAS (`MULTI`) | Log phân tán theo partition |
| **Nhiều consumer** | Competing (1 msg → 1 worker) | Competing | **Multicast** + đồ thị phụ thuộc | Consumer group / fan-out |
| **Độ trễ điển hình** | Chục µs – ms (tăng khi contention) | Chục µs – ms | **Micro giây** ổn định | Mili giây |
| **Độ phức tạp** | Thấp | Thấp | Cao | Vận hành cụm phân tán |

*(Hai công nghệ Disruptor và Kafka thường ghép cặp rất đẹp: 1 thread Kafka consumer đóng vai `SINGLE` producer nạp sự kiện vào Disruptor để xử lý in-memory tốc độ cực cao.)*

**Khi nào KHÔNG nên dùng Disruptor:**
- **Thông lượng thấp hoặc vừa** (vài nghìn sự kiện/giây): `ArrayBlockingQueue` hoặc `ThreadPoolExecutor` / Virtual Thread đã dư sức và dễ bảo trì hơn gấp nhiều lần.
- **Handler phải làm nhiều I/O blocking** (gọi API ngoài, query DB phức tạp): Disruptor sẽ bị handler chậm kéo sập toàn bộ pipeline.
- **Cần chia sẻ trạng thái / bền vững giữa nhiều microservice hoặc nhiều pod scale ngang:** dùng Kafka / RabbitMQ hoặc database thay vì tự dựng replication cho bộ nhớ.

Cây quyết định nhanh trước khi đưa Disruptor vào dự án:

```text
Cần truyền dữ liệu tốc độ cao giữa các thread?
├─ Qua nhiều service / cần độ bền cao   -> Kafka / RabbitMQ
├─ Trong 1 JVM, < vài chục nghìn msg/s  -> BlockingQueue / ThreadPool
├─ Xử lý chủ yếu gọi HTTP / SQL chậm    -> ThreadPool / Virtual Thread
└─ Hàng trăm nghìn+ msg/s, in-memory,
   cần p99 cực ổn định & single writer  -> LMAX Disruptor
      ├─ Đúng 1 thread publish?         -> SINGLE (ngược lại: MULTI)
      ├─ Container K8s dùng chung CPU?  -> Blocking / SleepingWait
      └─ Luôn cài ExceptionHandler + tryPublishEvent + metric lag
```

## 6. Vận hành production

Vì triệu chứng phổ biến nhất của Disruptor là **đứng im không báo lỗi**, hệ thống giám sát bắt buộc phải bám sát hai chỉ số sống còn: **số ô trống (`remainingCapacity`)** và **độ trễ từng handler (`cursor - sequence`)**.

```java
void registerDisruptorMetrics(MeterRegistry registry,
                              Disruptor<ReserveEvent> disruptor,
                              ReservationHandler reservation) {
    RingBuffer<ReserveEvent> rb = disruptor.getRingBuffer();
    Gauge.builder("reserve_engine.remaining_capacity", rb, RingBuffer::remainingCapacity)
         .register(registry);
    Gauge.builder("reserve_engine.handler_lag", disruptor,
            d -> rb.getCursor() - d.getSequenceValueFor(reservation))
         .tag("handler", "reservation")
         .register(registry);
}
```

| Metric | Ngưỡng cảnh báo | Ý nghĩa vận hành |
|---|---|---|
| `reserve_engine.remaining_capacity` | Gần 0 kéo dài > 5 giây | Consumer quá chậm hoặc đã chết, sắp trả 503 hàng loạt |
| `reserve_engine.handler_lag` (theo từng handler) | Tăng đơn điệu không giảm | Chỉ đích danh handler nào đang bị nghẽn hoặc chết thread |
| Counter `tryPublishEvent == false` | > 0 | Hệ thống chạm trần backpressure, cần scale hoặc rate-limit tầng trên |
| `onBatchStart(batchSize)` | Liên tục tiệm cận kích thước ring | Engine đang chạy sát giới hạn thông lượng |

**Quy trình 4 bước chẩn đoán khi engine đứng im:**
1. Chụp thread dump (`jcmd <pid> Thread.print`): kiểm tra đủ số thread `reserve-engine-N` còn sống không; thread nằm ở `waitFor` là đang chờ đầu vào/handler trước, nằm trong code nghiệp vụ là đang bị chậm hoặc kẹt I/O.
2. So `ringBuffer.getCursor()` với `sequence` từng handler: handler đứng yên chính là thủ phạm.
3. Tra log tìm dòng lỗi đầu tiên từ `ExceptionHandler`.
4. Ghi JFR 60 giây (`jcmd <pid> JFR.start duration=60s filename=engine.jfr`) kiểm tra contention, I/O hoặc GC pause.

**Kiến trúc triển khai và tắt an toàn:**
- Bật `server.shutdown=graceful` của Spring Boot kết hợp `SmartLifecycle`: ngừng nhận request mới ở readiness probe trước → `disruptor.shutdown(timeout)` xử lý nốt sự kiện đã nhận → đóng file journal.
- **Ràng buộc đa instance:** vì `stock` nằm trong RAM của từng instance, **mỗi SKU chỉ được đúng một instance phụ trách** (định tuyến theo SKU ở load balancer / API gateway, hoặc chạy mô hình active–standby). Để hai instance cùng giữ tồn kho một SKU sẽ bán vượt ngay lập tức.
- **CPU & Heap:** nếu dùng `Yielding`/`BusySpin`, CPU limit của container bắt buộc lớn hơn tổng số thread handler cộng phần cho HTTP/GC (trên bare-metal có thể ghim core với Thread Affinity); luôn cộng kích thước ring + state vào ngân sách `-Xmx`.

## 7. Checklist khi Review PR và Production

- **Đã cài `setDefaultExceptionHandler` riêng thay cho `FatalExceptionHandler` mặc định và có test sự kiện lỗi chưa?**
- **Producer HTTP có dùng `tryPublishEvent` (trả 503 khi đầy) thay cho `next()`/`publishEvent()` chặn thread không?**
- **`ProducerType` (`SINGLE` vs `MULTI`) có khớp tuyệt đối với số thread publish thực tế không?**
- **`WaitStrategy` có phù hợp với CPU limit của container không** (cấm `Yielding`/`BusySpin` trên pod chia sẻ CPU hạn chế)?
- **Handler có `clear()` mọi tham chiếu object ở cuối pipeline, không lưu giữ tham chiếu sự kiện qua `onEvent()`, và không gọi I/O chặn bên ngoài không?**
- **Đã có đủ metric `remainingCapacity`, `handler_lag` cho từng handler, và đã test diễn tập replay journal khi restart giữa tải chưa?**

## 8. Góc phỏng vấn

:::interview "LMAX Disruptor là gì? Vì sao nó nhanh hơn `ArrayBlockingQueue` khi truyền dữ liệu giữa các thread?"
**Disruptor** là thư viện truyền sự kiện độ trễ thấp trong một JVM bằng **ring buffer** cấp phát sẵn (kích thước luỹ thừa của 2) và điều phối bằng các **sequence `long`** thay vì khoá. Nó vượt trội `ArrayBlockingQueue` nhờ 4 cơ chế đồng bộ với phần cứng:
1. **Zero allocation trên đường nóng:** tạo sẵn mọi ô sự kiện lúc khởi động rồi ghi đè tái sử dụng, triệt tiêu áp lực Minor GC.
2. **Không khoá (lock-free):** thay vì 1 `ReentrantLock` + `Condition` chung cho cả `put` và `take` như `ArrayBlockingQueue`, mỗi bên chỉ cập nhật sequence của riêng mình (`SINGLE` không cần CAS; `MULTI` dùng CAS + `availableBuffer`).
3. **Chống false sharing & thân thiện cache:** mỗi `Sequence` đệm 56 byte hai bên để chiếm trọn một cache line 64 byte; truy cập mảng tuần tự giúp CPU prefetch tốt.
4. **Đọc theo lô (batching):** consumer nhận toàn bộ sự kiện sẵn có trong một lượt `waitFor`, chia nhỏ chi phí đồng bộ và dùng `endOfBatch` để gom flush I/O.

**Follow-up hay gặp:**
- *"Vì sao kích thước ring buffer bắt buộc phải là luỹ thừa của 2?"* → Để ánh xạ sequence sang vị trí mảng bằng một lệnh bitmask `sequence & (N - 1)` thay vì phép chia lấy dư `%` tốn chu kỳ CPU hơn nhiều.
- *"Single Writer Principle là gì và chọn `WaitStrategy` thế nào trong container 2 CPU?"* → Single Writer nghĩa là mỗi dữ liệu trạng thái chỉ có đúng một thread được ghi, nên không cần khoá dữ liệu nghiệp vụ và tránh hoàn toàn cache-line contention. Trong container giới hạn 2 CPU, phải chọn `BlockingWaitStrategy` hoặc `SleepingWaitStrategy`; dùng `Yielding`/`BusySpin` sẽ đốt hết CFS quota gây CPU throttling và làm tăng mạnh độ trễ.

**Bị trừ điểm:** chỉ trả lời "vì nó dùng mảng thay vì linked list" mà bỏ qua khoá, zero-allocation và false sharing; hoặc nhầm Disruptor là message broker có lưu đĩa bền vững.
:::

:::interview "Disruptor chạy trên production bị 'đứng im': nguyên nhân do đâu, bạn theo dõi và phòng tránh thế nào?"
Bốn nguyên nhân hàng đầu khiến Disruptor treo cứng:
1. **Handler chết vì `FatalExceptionHandler` mặc định:** chỉ một exception làm dừng thread `BatchEventProcessor`, sequence đóng băng và kéo đầy ring → phòng bằng `setDefaultExceptionHandler` riêng log lỗi, báo lỗi future và cho handler chạy tiếp.
2. **Producer gọi `next()` mà gặp lỗi không gọi `publish()`:** trên `MULTI` sequencer, ô đó mãi không available và chặn mọi consumer tại đúng sequence đó → luôn dùng `tryPublishEvent`/`publishEvent` (có `finally`).
3. **Handler gọi I/O chậm đồng bộ:** kéo thông lượng cả pipeline tụt theo handler chậm nhất → giữ handler trong RAM, I/O đĩa gom theo `endOfBatch`, I/O mạng tách ra pool riêng sau Disruptor.
4. **Ring đầy mà producer dùng `next()` chặn:** treo toàn bộ thread Tomcat → dùng `tryPublishEvent` trả `false` rồi trả HTTP 503 + `Retry-After`.

**Theo dõi & chẩn đoán:** đặt cảnh báo trên metric `remainingCapacity()` và `handler_lag` (`cursor - getSequenceValueFor(handler)`), kết hợp `jcmd <pid> Thread.print` kiểm tra thread handler còn sống hay kẹt ở đâu.

**Follow-up hay gặp:**
- *"Nếu `JournalHandler` ghi lỗi thì sự kiện có nên đi tiếp sang `ReservationHandler` không?"* → Nếu nghiệp vụ yêu cầu không mất trạng thái khi restart, phải đánh dấu `e.result = REJECTED_BUSY` ngay trong `JournalHandler` (hoặc exception handler) để `ReservationHandler` bỏ qua sự kiện đó và không trừ kho.
- *"Disruptor 4.0 đã bỏ `WorkerPool`, làm sao chia tải nhiều thread mà vẫn giữ Single Writer?"* → Tạo nhiều `EventHandler` chạy song song, chia dữ liệu theo khoá nghiệp vụ (`Math.floorMod(Long.hashCode(skuId), shardCount) == shard`) thay vì chia theo `sequence % n`; mỗi shard chỉ sở hữu và ghi đúng tập SKU của mình.

**Bị trừ điểm:** nói "Disruptor không có khoá nên không thể bị kẹt", hoặc dùng `next()` chặn trên thread HTTP mà không đặt chính sách backpressure.
:::

## Key takeaways

- Disruptor dùng ring buffer cấp phát sẵn (kích thước luỹ thừa của 2) và sequence `long` được padding 56 byte chống false sharing để truyền sự kiện độ trễ micro giây.
- Single Writer Principle cho phép một thread nghiệp vụ sở hữu trạng thái in-memory (`HashMap` thường) không cần khoá, kèm journal để replay khi khởi động lại.
- `SINGLE` producer không cần CAS; `MULTI` producer dùng CAS và `availableBuffer` để consumer không bao giờ đọc nhảy cóc qua ô ghi dở.
- Luôn thay `FatalExceptionHandler` mặc định bằng exception handler riêng, dùng `tryPublishEvent` trả 503 khi đầy, và không giữ tham chiếu event sau `onEvent()`.
- `WaitStrategy` đổi CPU lấy độ trễ: dùng `Blocking`/`Sleeping` trên container dùng chung; chỉ dùng `Yielding`/`BusySpin` khi có core riêng cho từng handler.
- Giám sát `remainingCapacity` và `handler_lag` từng handler; ở Disruptor 4.0 (bỏ `WorkerPool`), chia tải song song bằng sharding theo khoá nghiệp vụ (`skuId`).
