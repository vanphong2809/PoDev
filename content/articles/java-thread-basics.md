---
id: art-java-thread-basics
slug: java-thread-basics
title: "Thread cơ bản trong Java: tạo thread, vòng đời, race condition và interrupt"
summary: "Nền tảng đa luồng Java: phân biệt start() và run(), 6 trạng thái thread trong thread dump, vì sao count++ mất dữ liệu (race condition), sleep/wait/join, dừng thread đúng bằng interrupt và cách viết test lộ bug."
topic: java
subtopic: "Concurrency/JMM"
level: basic
readTimeMin: 21
tags: [thread, runnable, thread-state, race-condition, synchronized, interrupt, wait-notify]
updatedAt: 2026-12-12
relatedQuestions: [q-java-31, q-java-32]
relatedArticles: [java-exception-handling, java-concurrency-toolkit, java-memory-model]
---

Mọi service Spring Boot đều chạy đa luồng ngay từ request đầu tiên — mặc định Tomcat cấp một thread riêng cho mỗi HTTP request đồng thời. Trước khi cấu hình thread pool, viết `CompletableFuture`, đụng Java Memory Model hay bật virtual thread ở Java 21, bạn cần nắm chắc bốn nền tảng: thread khác process thế nào, 6 trạng thái thread trông ra sao trong thread dump, vì sao `count++` bị mất dữ liệu khi chạy song song, và làm sao dừng một thread nền an toàn khi deploy mà không bị Kubernetes giết cưỡng bức.

*(Đã rành `start()`/`run()` và `Thread.State`? Bạn có thể nhảy thẳng sang Mục 2.3–2.5 để xem sơ đồ race condition, cơ chế `interrupt`, cách đọc thread dump treo I/O trong khoá và bài test `CountDownLatch` ở Mục 3.)*

## 1. Tổng quan: bài toán và bản chất của thread

### 1.1 Vấn đề thực tế

Lần đầu đội backend **ShopNow** tách tác vụ chạy song song, cả ba lỗi kinh điển cùng xuất hiện trong một sprint:

- Muốn API đặt hàng trả ngay thay vì đợi gửi email xác nhận (mất 800 ms), dev viết `new Thread(() -> sendEmail(order)).run();` — kết quả API **vẫn chậm đúng 800 ms** như chưa hề tách luồng.
- Bộ đếm số đơn trong ngày dùng field `int ordersToday` tăng bằng `ordersToday++` trên bean singleton; cuối ngày số đếm **luôn thấp hơn** số đơn thật trong database mà không hề có exception.
- Một thread nền đồng bộ tồn kho chạy vòng `while (true)` và nuốt `InterruptedException`; mỗi lần deploy bản mới, pod **treo đủ 30 giây** rồi bị hệ thống gửi `SIGKILL` giết ngang.

### 1.2 Thread là gì, đứng ở đâu trong JVM

Cần phân biệt rõ hai khái niệm ở tầng hệ điều hành:

- **Tiến trình (process)** là một chương trình đang chạy (ví dụ một JVM) với vùng nhớ cô lập hoàn toàn.
- **Thread (luồng)** là một dòng thực thi bên trong tiến trình. Mọi thread trong cùng một JVM **dùng chung Heap** (chứa toàn bộ object) nhưng mỗi thread giữ một **Stack riêng** (chứa biến cục bộ, tham số và chuỗi lời gọi hàm).

```text
 Tiến trình Java (JVM)
 +----------------------------------------------------+
 |  Heap (dùng chung): Order, Cart, ordersToday ...   |
 |                                                    |
 |  Thread main     Thread http-1     Thread email-1  |
 |  [stack riêng]   [stack riêng]     [stack riêng]   |
 +----------------------------------------------------+
```

Mô hình tư duy cốt lõi để nhìn ra bug đa luồng: lỗi chỉ xảy ra khi hội đủ **hai điều kiện** — **(1) có dữ liệu mutable dùng chung trên Heap** và **(2) thứ tự xen kẽ giữa các thread không đoán trước được**. Biến cục bộ nằm trên stack riêng nên luôn an toàn, trừ khi nó giữ tham chiếu trỏ vào một object dùng chung trên Heap.

Java hiện có hai loại thread: **platform thread** (ánh xạ 1:1 với thread hệ điều hành — trọng tâm của bài này) và **virtual thread** (từ Java 21, nhẹ hơn rất nhiều cho tác vụ I/O-bound). Trong backend, thread phục vụ bốn nhu cầu chính: xử lý hàng trăm HTTP request song song, đẩy việc nền (email, audit log), gọi fan-out nhiều nguồn song song, và chia tác vụ CPU nặng lên nhiều nhân.

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 Tạo thread: `start()` khác `run()`, chi phí platform thread và daemon

Có ba cách khởi chạy công việc trên thread: truyền **`Runnable`** (không trả kết quả, không ném checked exception) vào `new Thread(...)` hoặc builder `Thread.ofPlatform()` (Java 21), kế thừa `Thread` (ít dùng vì mất quyền kế thừa class khác), hoặc chuẩn nhất trong service là gửi `Runnable` / **`Callable`** (có trả kết quả và ném được checked exception) vào `ExecutorService` để nhận `Future`.

| Thao tác | Chuyện gì xảy ra bên trong JVM |
|---|---|
| `new Thread(task)` | Chỉ cấp phát object Java ở trạng thái `NEW`, chưa có OS thread nào |
| `thread.start()` | JVM yêu cầu hệ điều hành tạo thread mới; thread mới tự gọi `task.run()`. Thread gọi `start()` **đi tiếp ngay** |
| `thread.run()` | Chỉ là gọi method bình thường trên **chính thread hiện tại**, không tạo thread mới |

Đó là nguyên nhân của lỗi thứ nhất ở Mục 1.1: gọi `.run()` khiến hàm gửi email chạy thẳng trên thread Tomcat đang phục vụ request. Ngoài ra, một object `Thread` chỉ được gọi `start()` đúng một lần — gọi lần hai ném `IllegalThreadStateException`.

Vì mỗi **platform thread** ánh xạ 1:1 với OS thread, nó đi kèm ba cái giá:
1. **Bộ nhớ stack riêng:** mặc định khoảng **1 MB** trên Linux 64-bit (chỉnh bằng `-Xss`); tạo không giới hạn sẽ dẫn tới `OutOfMemoryError: unable to create native thread` ngay cả khi Heap còn rộng.
2. **Bộ lập lịch OS nắm quyền:** OS có thể tạm dừng bất kỳ thread nào vào bất kỳ thời điểm nào, kể cả giữa phép `count++` (`setPriority` gần như chỉ mang tính gợi ý trên Linux).
3. **Context switch:** mỗi lần CPU đổi thread tốn vài micro giây và làm lạnh CPU cache.

**Daemon thread:** gọi `t.setDaemon(true)` trước khi `start()` đánh dấu đây là thread phụ trợ (như thread GC). Khi toàn bộ thread **non-daemon** đã kết thúc, JVM thoát ngay và cắt ngang mọi daemon thread mà **không chạy khối `finally`**. Vì vậy đừng đánh dấu daemon cho thread đang ghi file hay đẩy sự kiện quan trọng, và ngược lại đừng quên dừng thread non-daemon khi tắt ứng dụng.

### 2.2 Vòng đời 6 trạng thái của `Thread.State`

Khi đọc thread dump trên production, mỗi thread luôn mang đúng một trong 6 trạng thái của enum `Thread.State`:

```text
 NEW --start()--> RUNNABLE --run() xong--> TERMINATED

 Ba trạng thái chờ (từ RUNNABLE ra rồi quay lại RUNNABLE):
  RUNNABLE <-> BLOCKED        (chờ vào synchronized đang bị giữ)
  RUNNABLE <-> WAITING        (wait(), join(), LockSupport.park())
  RUNNABLE <-> TIMED_WAITING  (sleep(ms), wait(ms), join(ms))
```

| Trạng thái | Ý nghĩa thực tế | Hay thấy trong thread dump khi |
|---|---|---|
| `NEW` | Đã `new Thread()`, chưa `start()` | Hiếm khi xuất hiện |
| `RUNNABLE` | Đang chạy trên CPU, chờ CPU, **hoặc đang chờ I/O socket ở tầng OS** | Xử lý request, đứng chờ DB/HTTP trả lời |
| `BLOCKED` | Chờ lấy **monitor** để vào khối `synchronized` | Nhiều thread tranh nhau một khoá |
| `WAITING` | Chờ vô thời hạn (`wait()`, `join()`, `park()`) | Worker rảnh trong pool chờ task mới |
| `TIMED_WAITING` | Chờ có thời hạn (`sleep(ms)`, `wait(ms)`, `join(ms)`) | Vòng lặp polling định kỳ |
| `TERMINATED` | Hàm `run()` đã xong (hoặc văng exception) | Thread đã kết thúc |

Chi tiết dễ nhầm nhất khi debug production: một thread đang đứng treo chờ đọc dữ liệu từ socket mạng vẫn mang trạng thái **`RUNNABLE`** (xem Mục 3.4), và một thread vừa được đánh thức từ `wait()` vẫn có thể chuyển sang **`BLOCKED`** tạm thời để giành lại monitor trước khi quay về `RUNNABLE`.

### 2.3 Race condition: vì sao `count++` sai và cách `synchronized` bảo vệ

Biểu thức `ordersToday++` nhìn tưởng một lệnh nhưng ở mức bytecode là **ba bước tách biệt**: đọc giá trị từ bộ nhớ → cộng 1 → ghi ngược lại. **Race condition** xảy ra khi hai thread xen kẽ ngay giữa ba bước đó, làm mất lượt cập nhật:

```flow
title: Race condition khi 2 thread cùng chạy ordersToday++
actors: Thread A, Heap (ordersToday), Thread B
note Heap (ordersToday): Giá trị ban đầu ordersToday = 41
Thread A -> Heap (ordersToday): đọc giá trị hiện tại | A nhận 41 về thanh ghi riêng.
Thread B -> Heap (ordersToday): đọc giá trị hiện tại | OS chuyển ngữ cảnh trước khi A kịp ghi; B cũng nhận 41.
Thread A -> Thread A: cộng 41 + 1 = 42
Thread B -> Thread B: cộng 41 + 1 = 42
Thread A -> Heap (ordersToday): ghi 42
Thread B -x Heap (ordersToday): ghi đè 42 | Hai đơn hàng nhưng bộ đếm chỉ tăng 1 (mất cập nhật).
```

Từ khoá **`synchronized`** biến đoạn code nhạy cảm thành **critical section** (vùng găng chỉ một thread được vào tại một thời điểm) nhờ **monitor** — chiếc khoá ngầm gắn trên mọi object Java. Thread muốn vào khối `synchronized` phải giành được monitor; thread đến sau chuyển sang `BLOCKED` chờ đến lượt. Ngoài loại trừ tương hỗ, `synchronized` còn đảm bảo **visibility** (thread vào sau luôn thấy giá trị mới nhất thread trước đã ghi — xem chi tiết ở [Java Memory Model](java-memory-model)).

Bốn quy tắc sống còn của `synchronized`:
1. **Khoá instance khác khoá class:** method `synchronized` thường khoá trên `this`; method `static synchronized` khoá trên object `Class` (ví dụ `OrderStats.class`). Hai khoá này **không chặn nhau**.
2. **Đọc và ghi phải dùng cùng một khoá:** chỉ khoá hàm ghi mà bỏ khoá hàm đọc vẫn mất bảo đảm visibility.
3. **Tính tái nhập (reentrant):** thread đang giữ monitor của `this` có thể gọi tiếp method `synchronized` khác trên cùng `this` mà không tự chặn mình.
4. **Tự nhả khi có exception:** rời khối `synchronized` bằng mọi đường (kể cả ném lỗi) đều tự động nhả monitor. Về chi phí trên HotSpot, khoá không có tranh chấp rất rẻ (biased locking đã bị tắt từ JDK 15 và gỡ bỏ ở các bản sau); cái giá thật sự nằm ở **tranh chấp (contention)** khi nhiều thread phải ngủ chờ nhau.

### 2.4 Phân biệt `sleep()`, `wait()`/`notify()` và `join()`

Cả ba đều làm thread tạm dừng, nhưng khác biệt lớn nhất nằm ở **có nhả monitor đang giữ hay không**:

| Method | Mục đích | Nhả monitor đang giữ? | Điều kiện gọi |
|---|---|---|---|
| `Thread.sleep(ms)` | Tạm dừng một khoảng thời gian (`TIMED_WAITING`) | **Không** | Gọi ở bất kỳ đâu (method `static`) |
| `obj.wait()` | Chờ điều kiện trên `obj` (`WAITING` / `TIMED_WAITING`) | **Có** (nhả monitor của `obj`) | Bắt buộc trong `synchronized (obj)` |
| `obj.notify()` / `notifyAll()` | Đánh thức 1 hoặc toàn bộ thread đang `wait` trên `obj` | Chỉ nhả khi thoát khỏi khối `synchronized` | Bắt buộc trong `synchronized (obj)` |
| `t.join()` | Chờ thread `t` chạy xong | Không nhả các khoá bạn đang giữ | Gọi ở bất kỳ đâu |

Gọi `wait`/`notify` ngoài khối `synchronized` trên đúng object đó sẽ ném `IllegalMonitorStateException`. Đặc biệt, **`wait()` bắt buộc nằm trong vòng `while (!condition)`** chứ không bao giờ dùng `if`: thread có thể tự thức dậy không ai gọi (**spurious wakeup**), hoặc một thread khác đã nhanh chân giành monitor trước và lấy mất dữ liệu làm điều kiện sai trở lại.

### 2.5 Cơ chế `interrupt`: dừng thread theo kiểu hợp tác

Java không hỗ trợ ép giết một thread từ bên ngoài vì dừng ngang giữa chừng dễ để lại dữ liệu nửa vời — `Thread.stop()` đã bị deprecated từ lâu và từ **JDK 20** ném luôn `UnsupportedOperationException`. Thay vào đó, Java dùng cơ chế **hợp tác (cooperative cancellation)** qua `interrupt()`, và `ExecutorService.shutdownNow()` cũng dừng các task đang chạy bằng đúng cơ chế này.

Sơ đồ dưới đây minh hoạ hai tình huống khi hệ thống gọi `worker.interrupt()` lúc shutdown:

```flow
title: Dừng worker thread bằng interrupt() (đang ngủ vs đang chạy)
actors: Shutdown thread, Worker thread, Cờ interrupt
note: Trường hợp 1: Worker đang ngủ trong Thread.sleep(5000)
Shutdown thread -> Worker thread: worker.interrupt() | Gửi tín hiệu yêu cầu dừng.
Worker thread -> Cờ interrupt: JVM ném InterruptedException và XOÁ cờ | Cờ bị đặt lại false.
Worker thread -> Cờ interrupt: Thread.currentThread().interrupt() | Bắt buộc khôi phục cờ cho tầng trên rồi break.
Worker thread --> Shutdown thread: thoát vòng lặp, kết thúc sạch | join(10_000) trả về ngay.
note: Trường hợp 2: Worker đang chạy syncInventory()
Shutdown thread -> Cờ interrupt: worker.interrupt() đặt cờ = true | Không ngắt ngang giữa hàm sync.
Worker thread -> Cờ interrupt: kiểm tra !isInterrupted() ở đầu vòng lặp | Thấy true -> dọn dẹp và dừng.
```

Ba điểm cực dễ dính bug với `interrupt`:
1. **`isInterrupted()` khác `Thread.interrupted()`:** `Thread.currentThread().isInterrupted()` chỉ **đọc** cờ; còn method `static` `Thread.interrupted()` vừa đọc vừa **xoá cờ về `false`** — gọi nhầm trong vòng lặp sẽ làm mất tín hiệu dừng ở lần kiểm tra tiếp theo.
2. **Xử lý `InterruptedException` chỉ có 2 cách đúng:** ném tiếp (`throws InterruptedException`) cho nơi gọi, hoặc gọi `Thread.currentThread().interrupt()` để khôi phục cờ rồi thoát gọn. Tuyệt đối không viết `catch (InterruptedException e) {}`.
3. **Không phải mọi thao tác blocking đều phản ứng với `interrupt()`:** chờ vào khối `synchronized` (`BLOCKED`) và đọc socket bằng `java.io.InputStream` truyền thống trên platform thread **không** thức dậy khi bị interrupt — với mạng bắt buộc đặt connect/read timeout (hoặc đóng socket từ ngoài); riêng kênh NIO (`InterruptibleChannel`) sẽ đóng kênh và ném `ClosedByInterruptException`.

## 3. Triển khai thực tế và kiểm thử

Mục này sửa gọn ba lỗi của ShopNow ở Mục 1.1 bằng Java 21, kèm cách đọc thread dump thực tế và viết test làm lộ race condition.

### 3.1 Tạo thread có tên, bắt uncaught exception và sửa bộ đếm an toàn

Luôn đặt tên theo chức năng để đọc được thread dump và gắn `UncaughtExceptionHandler` qua `ThreadFactory` để lỗi không rơi mất vào `System.err`:

```java
public final class NamedThreadFactory implements ThreadFactory {
    private static final Logger log = LoggerFactory.getLogger(NamedThreadFactory.class);
    private final String prefix;
    private final AtomicInteger seq = new AtomicInteger();

    public NamedThreadFactory(String prefix) {
        this.prefix = prefix;
    }

    @Override
    public Thread newThread(Runnable task) {
        // Java 21 có sẵn: Thread.ofPlatform().name(prefix + "-", 1).daemon(false)...
        Thread t = new Thread(task, prefix + "-" + seq.incrementAndGet());
        t.setDaemon(false);
        t.setUncaughtExceptionHandler((thread, e) ->
                log.error("Thread {} dừng do lỗi không được bắt", thread.getName(), e));
        return t;
    }
}

// Sửa lỗi 1: gọi start(), không bao giờ gọi run()
Thread emailThread = new NamedThreadFactory("order-email")
        .newThread(() -> emailService.sendConfirmation(order));
emailThread.start();
```

*(Lưu ý: khi dùng `ThreadFactory` với thread pool, `UncaughtExceptionHandler` chỉ chạy cho task gửi bằng `execute()`; task gửi bằng `submit()` cất exception bên trong `Future`.)*

Sửa lỗi 2 — bộ đếm số đơn trong ngày (cả đọc và ghi cùng khoá trên `this`, hoặc gọn hơn là `AtomicInteger` cho một biến đếm đơn lẻ):

```java
public final class OrderStats {
    private int ordersToday;

    // Dùng synchronized trên cùng monitor cho cả ghi lẫn đọc
    public synchronized void onOrderPlaced() {
        ordersToday++;
    }

    public synchronized int ordersToday() {
        return ordersToday;
    }
}
```

Với job cuối ngày cần chạy 3 báo cáo song song rồi mới gộp, nhớ **`start()` cả ba trước rồi mới `join()`**:

```java
Thread revenue = new Thread(report::buildRevenue, "report-revenue");
Thread stock   = new Thread(report::buildStock,   "report-stock");
Thread refunds = new Thread(report::buildRefunds, "report-refunds");
revenue.start();
stock.start();
refunds.start();

revenue.join();
stock.join();
refunds.join(); // khi join() trả về, mọi ghi của 3 thread đều thấy được
report.merge();
```

*(Nhớ rằng nếu một thread con chết vì exception, `join()` vẫn trả về bình thường — bạn phải tự bắt và lưu lỗi từ từng thread.)*

### 3.2 Dừng thread nền sạch bằng `interrupt` (Before → After) và `wait`/`notify`

Sửa lỗi 3 ở Mục 1.1: bỏ kiểu nuốt `InterruptedException` và kiểm tra cờ ở đầu vòng lặp:

```java
// TRƯỚC (SAI): nuốt InterruptedException khiến pod treo khi deploy
// while (true) {
//     syncInventory();
//     try { Thread.sleep(5_000); } catch (InterruptedException e) {}
// }

// SAU (ĐÚNG): kiểm tra cờ + khôi phục cờ và thoát ngay khi bị interrupt
public void runSyncLoop() {
    while (!Thread.currentThread().isInterrupted()) {
        syncInventory(); // các lời gọi HTTP/DB bên trong phải có timeout ngắn
        try {
            Thread.sleep(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // khôi phục cờ đã bị sleep() xoá
            break;
        }
    }
    log.info("Đã dừng vòng đồng bộ tồn kho an toàn");
}

// Khi shutdown:
// syncThread.interrupt();
// syncThread.join(10_000);
```

Với bài toán producer–consumer kinh điển, nếu buộc phải dùng `wait`/`notify` thì luôn viết trong `while`:

```java
private final Queue<Order> pending = new ArrayDeque<>();

public synchronized void submit(Order order) {
    pending.add(order);
    notifyAll();
}

public synchronized Order take() throws InterruptedException {
    while (pending.isEmpty()) { // bắt buộc while, không dùng if
        wait();                 // nhả monitor của this trong lúc chờ
    }
    return pending.poll();
}
```

Trong codebase thật, hãy thay toàn bộ đoạn trên bằng **`BlockingQueue`** (`ArrayBlockingQueue` có giới hạn kích thước) — vừa gọn, ít lỗi, vừa có backpressure sẵn.

### 3.3 Viết JUnit test dùng `CountDownLatch` để làm lộ race condition

Unit test chạy đơn luồng sẽ luôn qua dù có race condition. Dùng `CountDownLatch` làm vạch xuất phát để 8 thread lao vào cùng một thời điểm:

```java
@Test
void counterIsExactUnderContention() throws Exception {
    OrderStats stats = new OrderStats();
    int threads = 8;
    int perThread = 100_000;
    CountDownLatch startGate = new CountDownLatch(1);
    List<Thread> workers = new ArrayList<>();

    for (int i = 0; i < threads; i++) {
        Thread t = new Thread(() -> {
            awaitUninterruptibly(startGate); // chờ mở cổng đồng loạt
            for (int j = 0; j < perThread; j++) stats.onOrderPlaced();
        });
        t.start();
        workers.add(t);
    }
    startGate.countDown();
    for (Thread t : workers) t.join();

    assertThat(stats.ordersToday()).isEqualTo(threads * perThread);
}
```

Bỏ từ khoá `synchronized` ở `OrderStats` rồi chạy lại test này: kết quả gần như chắc chắn hụt vài chục nghìn đơn. Tuy nhiên, nhớ rằng stress test qua chỉ là lớp phòng thủ rẻ chứ không chứng minh tuyệt đối hết bug; với thư viện đồng bộ tầng thấp cần dùng **jcstress** của OpenJDK.

### 3.4 Chẩn đoán service bị treo bằng Thread Dump

Khi API đặt hàng treo cứng nhưng CPU gần 0%, chụp 2–3 thread dump cách nhau vài giây bằng `jcmd <pid> Thread.print > threads.txt` (hoặc `jstack <pid>`):

```text
"http-nio-8080-exec-12" ... waiting for monitor entry
   java.lang.Thread.State: BLOCKED (on object monitor)
        at com.shopnow.stats.OrderStats.onOrderPlaced(OrderStats.java:21)
        - waiting to lock <0x00000007105a2b40> (a OrderStats)

"stats-flush-1" ... runnable
   java.lang.Thread.State: RUNNABLE
        at java.net.SocketInputStream.read(...)
        at com.shopnow.stats.MetricsClient.push(MetricsClient.java:40)
        at com.shopnow.stats.OrderStats.flush(OrderStats.java:35)
        - locked <0x00000007105a2b40> (a OrderStats)
```

Cách đọc nhanh: hàng loạt thread HTTP đang `BLOCKED` chờ monitor `0x00000007105a2b40`; tìm dòng `- locked <0x00000007105a2b40>` thấy ngay thủ phạm là `stats-flush-1` đang `RUNNABLE` nhưng thực chất đứng chờ `SocketInputStream.read()` vì gọi HTTP trong lúc giữ khoá `synchronized`. Cách sửa: trong khối khoá chỉ copy snapshot số liệu ra biến cục bộ, nhả khoá xong mới gọi mạng (và luôn đặt read timeout).

## 4. Bẫy thường gặp và sự cố

### 4.1 Gọi `run()` thay vì `start()`

- **Triệu chứng:** Tác vụ "chạy nền" vẫn làm tăng đúng độ trễ của HTTP request.
- **Nguyên nhân:** `thread.run()` chỉ gọi method trực tiếp trên thread hiện tại, không tạo thread mới.
- **Cách phát hiện:** In `%thread` trong log hoặc xem thread dump thấy hàm gửi email đang chạy trên `http-nio-8080-exec-*`.
- **Cách sửa:** Gọi `start()`, hoặc chuẩn hơn trong Spring Boot là đẩy sang thread pool (`ExecutorService` / `@Async`).

### 4.2 Đặt `wait()` trong `if` thay vì `while`

- **Triệu chứng:** Hàng đợi thỉnh thoảng trả `null` hoặc ném `NoSuchElementException` dưới tải cao.
- **Nguyên nhân:** Thread có thể gặp spurious wakeup, hoặc thread khác đã giành monitor trước và lấy mất phần tử vừa được thêm.
- **Cách phát hiện:** Grep mọi lời gọi `.wait(` trong codebase không nằm trực tiếp bên trong vòng `while`.
- **Cách sửa:** Luôn viết `while (!condition) wait();` — hoặc tốt hơn nữa thay hẳn bằng `BlockingQueue`.

### 4.3 Nuốt `InterruptedException` hoặc gọi nhầm `Thread.interrupted()`

- **Triệu chứng:** Ứng dụng treo mỗi lần deploy cuốn chiếu; `executor.shutdownNow()` chờ hết timeout vẫn không dừng được worker.
- **Nguyên nhân:** `catch (InterruptedException e) {}` xoá sạch tín hiệu dừng (vì `InterruptedException` đã tự reset cờ về `false`), hoặc gọi method `static` `Thread.interrupted()` làm mất cờ ở lần kiểm tra sau.
- **Cách phát hiện:** Chụp thread dump trong lúc shutdown để xem thread nền nào vẫn chạy; cấu hình SonarQube / SpotBugs bắt khối `catch (InterruptedException)` rỗng.
- **Cách sửa:** Ném tiếp `InterruptedException` hoặc gọi `Thread.currentThread().interrupt()` rồi thoát vòng lặp; đọc cờ bằng `Thread.currentThread().isInterrupted()`.

### 4.4 Tạo `new Thread()` không giới hạn cho từng request

- **Triệu chứng:** Khi lưu lượng tăng đột biến, service sập với `OutOfMemoryError: unable to create native thread` dù Heap còn trống.
- **Nguyên nhân:** Mỗi platform thread chiếm một OS thread và vùng stack mặc định ~1 MB, chạm giới hạn `pids.max` / `ulimit -u` hoặc RAM ngoài heap.
- **Cách phát hiện:** Theo dõi metric `jvm.threads.live` tăng dựng đứng theo RPS không có trần.
- **Cách sửa:** Dùng `ThreadPoolExecutor` có giới hạn thread và queue (xem [Concurrency toolkit](java-concurrency-toolkit)), hoặc dùng virtual thread (Java 21) kèm `Semaphore` giới hạn downstream.

:::pitfall Giao việc ghi dữ liệu quan trọng cho daemon thread
JVM thoát ngay khi mọi thread non-daemon kết thúc mà không chờ daemon thread và không chạy `finally` của chúng. Chỉ dùng `setDaemon(true)` cho các thread phụ trợ như thu thập metric hoặc dọn cache tạm — tuyệt đối không dùng cho thread đang ghi file, flush DB hay đẩy event.
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Cách chạy song song | Ưu điểm | Hạn chế | Khi nào nên chọn |
|---|---|---|---|
| **Chạy tuần tự** | Đơn giản, không lỗi đồng bộ | Chậm khi phải chờ nhiều I/O | Tác vụ nhanh, có phụ thuộc nối tiếp |
| **`new Thread()` thủ công** | Thấy rõ vòng đời cơ bản | Tốn tạo/huỷ thread, không có trần | Chỉ dùng học tập hoặc CLI nhỏ 1–2 thread |
| **`ExecutorService` (Thread Pool)** | Tái sử dụng thread, kiểm soát trần tải | Phải cấu hình core/max/queue/reject | **Mặc định** cho service dùng platform thread |
| **Virtual Thread (Java 21)** | Nhẹ, code đồng bộ dễ đọc | Cần giới hạn downstream (`Semaphore`) | Dịch vụ I/O-bound độ đồng thời cao |
| **Message Queue (Kafka/RabbitMQ)** | Bền vững, không mất việc khi restart | Thêm hạ tầng vận hành | Tác vụ bắt buộc hoàn thành (gửi email đơn hàng) |

**Khi nào KHÔNG nên tự viết `new Thread()` hay `wait()`/`notify()`:**
- Trong service Spring Boot production: không bao giờ `new Thread()` theo request; dùng `ThreadPoolExecutor` / `@Async` hoặc virtual thread.
- Không tự cài đặt hàng đợi producer–consumer bằng `wait`/`notify` hay vòng `while (!done) Thread.sleep(100)` (polling vừa đốt CPU vừa phản ứng trễ); dùng `BlockingQueue`, `CountDownLatch`, `CompletableFuture`.
- Tác vụ không được phép mất khi pod restart (email xác nhận đơn, đồng bộ hoá đơn): đẩy sang message queue bền vững thay vì giữ trên thread trong RAM.

```text
Cần làm việc song song trong Java?
├─ Bắt buộc không mất khi pod tắt   -> Message Queue (Kafka/RabbitMQ)
├─ Hàng đợi producer - consumer     -> BlockingQueue (tránh wait/notify)
├─ Chờ nhóm tác vụ hoàn thành       -> CountDownLatch / CompletableFuture
├─ Bộ đếm đơn lẻ dùng chung         -> AtomicInteger / LongAdder
├─ Nhiều field phải nhất quán chung -> synchronized / ReentrantLock
└─ Chạy tác vụ nền / fan-out        -> ExecutorService hoặc Virtual Thread
```

## 6. Checklist khi Review PR

- **Có chỗ nào gọi `new Thread(...).run()` hay `new Thread()` trong controller/service không?** Phải đổi sang `ExecutorService` có đặt tên thread rõ ràng (hoặc virtual thread).
- **Mọi khối `catch (InterruptedException)` có giữ tín hiệu dừng không?** Bắt buộc ném tiếp hoặc gọi `Thread.currentThread().interrupt()` trước khi thoát.
- **Có lời gọi HTTP, DB hay I/O nào nằm bên trong khối `synchronized` không?** Nếu có, tách phần copy dữ liệu ra ngoài khoá ngay để tránh chặn hàng loạt thread HTTP.
- **Khối `synchronized` trên method đọc và method ghi có khoá đúng cùng một object monitor không?** Cảnh giác nhầm giữa `synchronized` (khoá `this`) và `static synchronized` (khoá `Class`).
- **Thread nền mới tạo có chiến lược tắt sạch (graceful shutdown) và chọn `daemon` có chủ đích không?**

## 7. Góc phỏng vấn

:::interview "Tạo thread có những cách nào? `start()` khác `run()` thế nào và một thread đi qua những trạng thái nào?"
Có thể tạo thread bằng `new Thread(Runnable)`, kế thừa `Thread` (ít dùng), `Thread.ofPlatform()`/`Thread.ofVirtual()` (Java 21), hoặc chuẩn nhất trong service là gửi `Runnable`/`Callable` vào `ExecutorService`.

- **`start()`** yêu cầu JVM cấp OS thread mới rồi chạy `run()` bất đồng bộ trên thread đó (gọi lần hai ném `IllegalThreadStateException`); còn gọi **`run()`** trực tiếp chỉ là gọi method bình thường trên chính thread hiện tại.
- **6 trạng thái (`Thread.State`):** `NEW`, `RUNNABLE` (đang chạy hoặc chờ CPU, kể cả đang chờ OS I/O socket), `BLOCKED` (chờ monitor `synchronized`), `WAITING` (`wait()`, `join()`, `park()`), `TIMED_WAITING` (`sleep(ms)`, `wait(ms)`, `join(ms)`), `TERMINATED`.

**Follow-up hay gặp:**
- *"Trong thread dump, một thread đang đứng chờ response từ PostgreSQL/HTTP hiện trạng thái gì?"* → Hiện **`RUNNABLE`** (không phải `WAITING` hay `BLOCKED`), vì ở góc nhìn JVM thread đó đang thực thi lời gọi native socket ở tầng OS.
- *"Daemon thread là gì và khi nào không được dùng?"* → Daemon thread không ngăn JVM thoát; khi mọi non-daemon thread kết thúc, JVM dừng đột ngột daemon thread mà không chạy `finally`. Không dùng cho tác vụ ghi dữ liệu hoặc cần hoàn tất sạch khi shutdown.

**Bị trừ điểm:** nhầm `BLOCKED` với `WAITING`, hoặc nghĩ gọi `run()` sẽ tạo thread mới.
:::

:::interview "`sleep()`, `wait()`, `join()` khác nhau thế nào? Dừng một thread đang chạy đúng cách ra sao?"
- **`Thread.sleep(ms)`:** tạm dừng thread hiện tại (`TIMED_WAITING`), **không nhả** monitor đang giữ.
- **`obj.wait()`:** phải gọi bên trong `synchronized (obj)` (nếu không ném `IllegalMonitorStateException`), **nhả monitor của `obj`**, chờ `notify`/`notifyAll` và luôn đặt trong vòng **`while`** để chống spurious wakeup và điều kiện bị thread khác thay đổi.
- **`t.join()`:** chờ thread `t` kết thúc; khi trả về, mọi ghi bộ nhớ của `t` được đảm bảo thấy được (happens-before).

**Dừng thread:** Java dùng cơ chế hợp tác **`interrupt()`** (tuyệt đối không dùng `Thread.stop()` — ném `UnsupportedOperationException` từ JDK 20). Nếu thread đang ngủ/chờ (`sleep`, `wait`, `join`, `BlockingQueue`), method ném `InterruptedException` và xoá cờ; nếu đang chạy code thường, phải tự kiểm tra `Thread.currentThread().isInterrupted()`. Khi bắt `InterruptedException` mà không ném tiếp, bắt buộc gọi `Thread.currentThread().interrupt()` để khôi phục cờ cho tầng trên rồi thoát.

**Follow-up hay gặp:**
- *"Thread đang treo đọc socket bằng `java.io.InputStream` cũ có dừng được bằng `interrupt()` không?"* → Không, `java.io` socket blocking truyền thống (và chờ monitor `BLOCKED`) không phản ứng với `interrupt()`; phải cấu hình connect/read timeout ở client HTTP/DB hoặc đóng socket từ bên ngoài (riêng NIO `InterruptibleChannel` có phản ứng bằng `ClosedByInterruptException`).
- *"`ExecutorService.shutdown()` khác `shutdownNow()` ở điểm nào?"* → `shutdown()` từ chối task mới nhưng cho chạy hết hàng đợi và task đang chạy; `shutdownNow()` trả lại danh sách task chưa chạy và gọi `interrupt()` lên toàn bộ worker đang chạy — nếu task nuốt `InterruptedException` thì pool vẫn không tắt được.

**Bị trừ điểm:** nói `sleep()` nhả khoá đang giữ, đặt `wait()` trong `if`, đề xuất `Thread.stop()`, hoặc nuốt `InterruptedException` trong khối `catch` rỗng.
:::

## Key takeaways

- Các thread trong JVM dùng chung Heap nhưng có Stack riêng; race condition chỉ phát sinh khi nhiều thread cùng sửa dữ liệu mutable trên Heap.
- `start()` tạo thread mới và chạy bất đồng bộ; gọi `run()` trực tiếp chỉ chạy đồng bộ trên thread hiện tại.
- Thread có 6 trạng thái (`NEW`, `RUNNABLE`, `BLOCKED`, `WAITING`, `TIMED_WAITING`, `TERMINATED`); thread chờ socket I/O vẫn hiện `RUNNABLE`.
- `count++` là chuỗi đọc-cộng-ghi nên mất cập nhật khi chạy song song; dùng `synchronized` (cùng monitor cho cả đọc và ghi) hoặc `AtomicInteger`.
- `sleep()` không nhả monitor, còn `wait()` nhả monitor và luôn phải đặt trong `while` bên trong `synchronized`; code thực tế nên dùng `BlockingQueue`.
- Dừng thread bằng cơ chế hợp tác `interrupt()`: kiểm tra `isInterrupted()`, không bao giờ nuốt `InterruptedException`, khôi phục cờ rồi thoát gọn.
