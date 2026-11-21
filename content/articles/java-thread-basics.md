---
id: art-java-thread-basics
slug: java-thread-basics
title: "Thread cơ bản trong Java: tạo thread, vòng đời, race condition và interrupt"
summary: "Thread là gì, start() khác run() thế nào, một thread đi qua những trạng thái nào, vì sao count++ sai khi nhiều thread cùng chạy, và cách dừng thread đúng bằng interrupt."
topic: java
subtopic: "Concurrency/JMM"
level: basic
readTimeMin: 23
tags: [thread, runnable, thread-state, race-condition, synchronized, interrupt, wait-notify]
updatedAt: 2026-11-12
relatedQuestions: [q-java-31, q-java-32]
relatedArticles: [java-exception-handling, java-concurrency-toolkit, java-memory-model]
---

Mọi service backend đều chạy nhiều việc cùng lúc: Tomcat xử lý hàng trăm request song song, mỗi request trên một thread. Trước khi học thread pool, `CompletableFuture`, Java Memory Model hay virtual thread, bạn cần nắm nền: thread là gì, nó sống và chết ra sao, vì sao hai thread cùng sửa một biến lại cho kết quả sai, và làm sao dừng một thread một cách lịch sự.

## 1. Tổng quan: thread là gì và tại sao cần

Mục này trả lời: thread giải quyết vấn đề gì, nó khác tiến trình (process) ra sao, và cái giá của việc chạy nhiều thread.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong lần đầu **ShopNow** thử chạy việc song song:

- Để API đặt hàng không phải chờ gửi email xác nhận (khoảng 800 ms), lập trình viên viết `new Thread(() -> sendEmail(order)).run();`. API **vẫn chậm y như cũ**.
- Bộ đếm "số đơn hôm nay" là field `int ordersToday`, tăng bằng `ordersToday++` từ các thread xử lý request. Cuối ngày con số **thấp hơn** số đơn thật trong database.
- Một thread nền đồng bộ tồn kho chạy vòng lặp `while (true)`. Khi deploy bản mới, service **không chịu tắt** trong 30 giây và bị hệ thống giết cưỡng bức.

### 1.2 Thread là gì

**Thread** (luồng) là một dòng thực thi độc lập bên trong một chương trình. Một **tiến trình** (process) Java có nhiều thread chạy song song; các thread **dùng chung bộ nhớ heap** (object) nhưng mỗi thread có **stack riêng** (biến cục bộ, chuỗi lời gọi method).

Hình dung một bếp nhà hàng: tiến trình là cả căn bếp, các thread là các đầu bếp. Họ dùng chung tủ lạnh và kệ nguyên liệu (heap), nhưng mỗi người có thớt và tờ công thức riêng đang làm dở (stack). Nhiều đầu bếp thì nấu được nhiều món cùng lúc, nhưng hai người cùng lấy quả trứng cuối cùng thì có chuyện. Phép so sánh dừng ở chỗ: số "đầu bếp" thật sự làm việc cùng lúc bị giới hạn bởi số nhân CPU; các thread còn lại xếp hàng chờ tới lượt.

```text
 Tiến trình Java (JVM)
 +----------------------------------------------------+
 |  Heap (dùng chung): Order, Cart, bộ đếm ...        |
 |                                                    |
 |  Thread main     Thread http-1     Thread email-1  |
 |  [stack riêng]   [stack riêng]     [stack riêng]   |
 +----------------------------------------------------+
```

Mỗi thread Java truyền thống (**platform thread**) tương ứng với một thread của hệ điều hành. Từ Java 21 còn có **virtual thread** nhẹ hơn nhiều (bài riêng ở nấc chuyên gia).

### 1.3 Dùng để làm gì

- **Phục vụ nhiều request cùng lúc**: Tomcat dùng một thread cho mỗi request.
- **Việc nền không bắt người dùng chờ**: gửi email, ghi log audit.
- **Gọi song song nhiều nguồn**: lấy giá, tồn kho, phí ship cùng lúc.
- **Tận dụng nhiều nhân CPU**: chia một tính toán lớn thành nhiều phần.

### 1.4 Vì sao dùng thread (và khi nào không tự tạo thread)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Chạy tuần tự | Đơn giản, không lỗi đồng bộ | Chậm khi phải chờ I/O | Việc ngắn, phụ thuộc nhau |
| `new Thread()` tự quản lý | Hiểu rõ cơ chế | Tạo thread đắt, không giới hạn số lượng | Học, công cụ nhỏ |
| Thread pool (`ExecutorService`) | Dùng lại thread, giới hạn tải | Phải cấu hình | Mặc định trong service |
| Virtual thread (Java 21) | Rẻ, code tuần tự | Vẫn cần giới hạn tải tới downstream | Việc chờ I/O nhiều |
| Message queue | Bền vững, không mất khi restart | Thêm hạ tầng | Việc phải chắc chắn hoàn thành |

**Khi nào không nên tự tạo thread:**

- Trong service production: dùng thread pool hoặc virtual thread thay cho `new Thread()` mỗi lần.
- Việc bắt buộc hoàn thành (gửi email xác nhận đơn): thread trong bộ nhớ sẽ mất việc khi service restart; đưa vào message queue.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) và [Exception trong Java](java-exception-handling) (để hiểu `InterruptedException`).

- **Mục 2**: thuật ngữ (Runnable, trạng thái thread, race condition, monitor, interrupt...).
- **Mục 3**: `start()` khác `run()`; vòng đời thread; vì sao `count++` sai; `wait`/`notify`; interrupt hoạt động thế nào.
- **Mục 4**: sửa ba lỗi của ShopNow.
- **Mục 5–6**: các bẫy kinh điển; chọn công cụ phù hợp.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn tạo và dừng thread đúng cách, đọc được trạng thái thread trong thread dump, và giải thích được race condition bằng timeline.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong toàn bộ nhóm bài concurrency.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Process** | Chương trình đang chạy, có vùng nhớ riêng | Một JVM |
| **Thread** | Dòng thực thi trong process, dùng chung heap, stack riêng | `http-nio-8080-exec-3` |
| **Runnable** | Interface mô tả một việc không trả kết quả: `void run()` | `() -> sendEmail(order)` |
| **Callable** | Việc có trả kết quả và ném được checked exception | `() -> priceService.quote(cart)` |
| **Daemon thread** | Thread phụ, JVM không chờ nó khi thoát | Thread GC, thread dọn cache |
| **Race condition** | Kết quả phụ thuộc thứ tự xen kẽ ngẫu nhiên giữa các thread | Hai thread cùng `count++` |
| **Critical section** | Đoạn code chỉ được một thread chạy tại một thời điểm | Khối `synchronized` |
| **Monitor** | Khoá gắn với mỗi object, dùng bởi `synchronized`, `wait`, `notify` | `synchronized (this)` |
| **Interrupt** | Tín hiệu lịch sự yêu cầu một thread dừng việc đang làm | `thread.interrupt()` |
| **Context switch** | Hệ điều hành chuyển CPU từ thread này sang thread khác | Tốn vài micro giây mỗi lần |

**Mô hình tư duy:** mọi vấn đề của đa luồng đến từ **dữ liệu dùng chung có thể thay đổi** cộng với **thứ tự chạy không đoán trước được**. Biến cục bộ (trên stack riêng) luôn an toàn; chỉ object trên heap mà nhiều thread cùng chạm vào mới cần suy nghĩ.

## 3. Cơ chế hoạt động

Mục này đi từ lúc tạo thread tới lúc nó kết thúc, và giải thích hai hiện tượng hay gây lỗi: race condition và interrupt.

### 3.1 `start()` khác `run()` thế nào

`Thread` chỉ là một object Java cho tới khi bạn gọi `start()`:

1. `new Thread(task)`: tạo object, thread ở trạng thái **NEW**. Chưa có thread hệ điều hành nào.
2. `start()`: JVM yêu cầu hệ điều hành tạo thread mới, thread mới gọi `task.run()`. Thread gọi `start()` **đi tiếp ngay**, không chờ.
3. `run()` gọi trực tiếp: chỉ là một lời gọi method bình thường, chạy **trên chính thread hiện tại**, không có thread mới nào.

Đó là lỗi thứ nhất ở mục 1.1: `.run()` khiến email được gửi ngay trên thread của request, API vẫn phải chờ 800 ms. Gọi `start()` hai lần trên cùng object ném `IllegalThreadStateException`: một thread chỉ chạy được một lần.

**Thread của Java là thread của hệ điều hành.** Mỗi `Thread` thông thường (platform thread) ứng với đúng một thread của hệ điều hành (mô hình 1:1). Điều đó kéo theo:

1. **Chi phí tạo:** hệ điều hành cấp cấu trúc quản lý và một vùng **stack** riêng cho thread (mặc định 1 MB trên Linux 64-bit, chỉnh bằng `-Xss`). Vùng này được đặt trước trong bộ nhớ ảo và chỉ thật sự chiếm RAM khi dùng tới, nhưng vẫn giới hạn số thread một tiến trình tạo được. Tạo quá nhiều thread dẫn tới `OutOfMemoryError: unable to create native thread`, dù heap còn trống.
2. **Lập lịch do hệ điều hành:** bộ lập lịch chia CPU cho các thread theo lát thời gian và có thể **dừng một thread bất kỳ lúc nào**, kể cả giữa ba bước của `count++` (mục 3.3). Code không thể giả định thread nào chạy trước. Độ ưu tiên (`setPriority`) chỉ là gợi ý và trên Linux thường bị bỏ qua.
3. **Chuyển ngữ cảnh** giữa các thread tốn vài micro giây và làm nguội cache CPU. Hàng nghìn thread cùng muốn chạy trên vài nhân CPU làm phần lớn thời gian rơi vào chuyển ngữ cảnh. Đây là lý do có thread pool (bài Concurrency toolkit) và virtual thread (bài Virtual threads).

**Thread daemon.** Thread có cờ `setDaemon(true)` (đặt trước `start()`) không giữ JVM sống: khi mọi thread **không** daemon kết thúc, JVM thoát và các thread daemon bị dừng đột ngột, khối `finally` của chúng không chạy. Thread do `main` tạo mặc định không phải daemon, nên một thread nền quên dừng làm tiến trình không bao giờ thoát; ngược lại, công việc quan trọng chạy trên thread daemon có thể bị cắt ngang giữa chừng khi ứng dụng tắt.

### 3.2 Vòng đời và trạng thái của thread

Enum `Thread.State` có 6 trạng thái, chính là những gì bạn thấy trong thread dump:

```text
                 start()
   NEW  ------------------------->  RUNNABLE  <-------------------+
                                    |   |   |                     |
          chờ vào synchronized      |   |   |  sleep(ms), wait(ms)|
          đang bị thread khác giữ   |   |   |  join(ms)           |
                 v                  |   |   v                     |
              BLOCKED --------------+   | TIMED_WAITING ----------+
                                        |  wait(), join(), park() |
                                        v                         |
                                     WAITING ---------------------+
                                        |
                       run() kết thúc   v
                                   TERMINATED
```

| Trạng thái | Ý nghĩa | Hay gặp khi |
|---|---|---|
| `NEW` | Đã tạo, chưa `start()` | Hiếm thấy trong dump |
| `RUNNABLE` | Đang chạy hoặc sẵn sàng chạy (kể cả đang chờ I/O ở tầng hệ điều hành) | Xử lý request, đọc socket |
| `BLOCKED` | Chờ để vào khối `synchronized` mà thread khác đang giữ | Tranh chấp khoá |
| `WAITING` | Chờ vô thời hạn: `wait()`, `join()`, `LockSupport.park()` | Thread pool rảnh chờ việc |
| `TIMED_WAITING` | Chờ có thời hạn: `sleep(ms)`, `wait(ms)`, `join(ms)` | Vòng lặp polling |
| `TERMINATED` | `run()` đã kết thúc | Thread đã xong |

### 3.3 Race condition: vì sao `count++` sai

`ordersToday++` trông như một lệnh, nhưng thực chất là ba bước: **đọc** giá trị, **cộng 1**, **ghi** lại. Khi hai thread xen kẽ:

```text
 Thời gian   Thread A                 Thread B                ordersToday
 t1          đọc: 41                                          41
 t2                                   đọc: 41                 41
 t3          cộng: 42                                         41
 t4                                   cộng: 42                41
 t5          ghi: 42                                          42
 t6                                   ghi: 42                 42   (mất 1 đơn)
```

Hai đơn được đặt, bộ đếm chỉ tăng một. Lỗi không xảy ra mọi lúc, chỉ khi các bước xen kẽ đúng kiểu này, nên test thường không bắt được. Đó là lỗi thứ hai ở mục 1.1.

**`synchronized`** sửa lỗi này bằng **loại trừ tương hỗ**: mỗi object có một **monitor**; thread phải giữ monitor mới vào được khối `synchronized` trên object đó. Thread khác muốn vào phải chờ ở trạng thái `BLOCKED`. Ba bước đọc-cộng-ghi trở thành một khối không bị xen vào. (`synchronized` còn đảm bảo thread sau **thấy được** giá trị thread trước đã ghi; bài Java Memory Model giải thích phần này.)

Các chi tiết của `synchronized` quyết định nó có đúng hay không:

1. **Khoá theo object nào.** Method `synchronized` của instance khoá trên `this`; method `static synchronized` khoá trên object `Class` (`OrderStats.class`). Hai loại này **không loại trừ nhau**: một thread trong method `static synchronized` và một thread trong method `synchronized` thường của cùng class chạy song song được. Nếu cả hai cùng sửa một field `static`, race condition vẫn còn.
2. **Mọi lối vào đều phải khoá cùng object.** Bảo vệ `ordersToday` bằng `synchronized (this)` ở chỗ ghi nhưng đọc không khoá (hoặc khoá object khác) thì vẫn sai; khoá chỉ có tác dụng giữa các đoạn code cùng khoá trên một object.
3. **Tái nhập (reentrant).** Thread đang giữ monitor gọi tiếp một method `synchronized` khác trên cùng object thì vào được ngay; JVM đếm số lần vào và chỉ nhả khi ra hết.
4. **Nhả khoá khi có exception.** Ra khỏi khối `synchronized` theo bất kỳ cách nào (kể cả ném exception) đều nhả monitor; compiler sinh sẵn đoạn nhả khoá trong bảng exception.

Bên trong HotSpot (rút gọn): khi không có tranh chấp, việc lấy monitor chỉ là một phép so sánh-và-đổi nguyên tử trên header của object, rất rẻ. Khi có thread khác đang giữ, JVM thử quay vòng chờ (spin) một chút, rồi chuyển sang một cấu trúc monitor đầy đủ và cho thread chờ **ngủ** qua hệ điều hành. Vì vậy chi phí của `synchronized` gần như chỉ nằm ở **tranh chấp**, không phải ở bản thân từ khoá. (Cơ chế "biased locking" cũ bị bỏ từ JDK 18.)

### 3.4 `sleep`, `wait`, `join`

| Method | Dùng để | Nhả monitor đang giữ? | Gọi ở đâu |
|---|---|---|---|
| `Thread.sleep(ms)` | Tạm dừng thread hiện tại một khoảng | **Không** | Bất kỳ đâu |
| `obj.wait()` | Chờ tới khi thread khác `notify` trên cùng object | **Có** | Bên trong `synchronized (obj)` |
| `obj.notify()` / `notifyAll()` | Đánh thức một / mọi thread đang `wait` trên object | (vẫn giữ tới khi ra khỏi khối) | Bên trong `synchronized (obj)` |
| `t.join()` | Chờ thread `t` kết thúc | Không liên quan | Bất kỳ đâu |

`wait()` phải được gọi trong vòng `while` kiểm tra điều kiện, vì thread có thể **thức dậy mà không có ai `notify`** (spurious wakeup) hoặc điều kiện đã bị thread khác thay đổi trước khi nó chạy lại. Gọi `wait`/`notify` ngoài `synchronized` ném `IllegalMonitorStateException`.

### 3.5 Interrupt: yêu cầu dừng một cách lịch sự

Java **không có cách an toàn để giết một thread từ bên ngoài** (`Thread.stop()` bị deprecated từ lâu vì có thể để dữ liệu ở trạng thái hỏng, và từ JDK 20 luôn ném `UnsupportedOperationException`). Thay vào đó là cơ chế **hợp tác**:

1. Thread A gọi `worker.interrupt()`: JVM đặt **cờ interrupt** của `worker` thành `true`.
2. Nếu `worker` đang bị chặn trong `sleep`, `wait`, `join` (hoặc nhiều method blocking của `java.util.concurrent`), method đó **thức dậy ngay** và ném `InterruptedException`, đồng thời **xoá cờ**.
3. Nếu `worker` đang chạy code bình thường, không có gì xảy ra; `worker` phải tự kiểm tra `Thread.currentThread().isInterrupted()`.
4. `worker` quyết định dọn dẹp và thoát.

Thread nền đồng bộ tồn kho ở mục 1.1 chạy `while (true)` và bắt `InterruptedException` rồi bỏ qua, nên không bao giờ dừng.

Những điểm của cơ chế interrupt hay bị hiểu sai:

- **Hai cách đọc cờ khác nhau.** `Thread.currentThread().isInterrupted()` chỉ đọc cờ. `Thread.interrupted()` (static) đọc **và xoá** cờ. Dùng nhầm cái thứ hai trong điều kiện vòng lặp làm mất tín hiệu ở lần kiểm tra sau.
- **Không phải mọi thao tác chặn đều phản hồi interrupt.** Đọc socket qua `InputStream` cổ điển (`java.io`) và chờ vào khối `synchronized` (trạng thái `BLOCKED`) **không** bị interrupt đánh thức. Thread đang treo vì máy chủ ở đầu kia không trả lời sẽ treo tiếp. Với I/O mạng, cách dừng thực tế là đặt **timeout** (connect timeout, read timeout) và/hoặc đóng socket từ thread khác. Kênh NIO (`InterruptibleChannel`) thì phản hồi, bằng cách **đóng kênh** và ném `ClosedByInterruptException`.
- **Thread pool dùng interrupt để dừng.** `executor.shutdownNow()` gọi `interrupt()` lên mọi thread đang chạy task; task nuốt `InterruptedException` làm ứng dụng không tắt được êm, đúng triệu chứng ở mục 1.1.
- **Quy tắc khi bắt `InterruptedException`:** hoặc ném tiếp (khai báo `throws InterruptedException`), hoặc khôi phục cờ bằng `Thread.currentThread().interrupt()` để code phía trên vẫn biết có yêu cầu dừng. Không có lựa chọn thứ ba là "bỏ qua".

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi của ShopNow.

### 4.1 Tạo và khởi động thread đúng cách

Đoạn code dưới đây tạo thread có tên rõ ràng (để đọc được trong thread dump) và gọi `start()`:

```java
Thread emailThread = new Thread(() -> emailService.sendConfirmation(order), "email-" + order.id());
emailThread.start();                         // chạy trên thread mới, API trả về ngay

// Java 21: builder rõ ràng hơn
Thread t = Thread.ofPlatform().name("email-", 1).start(() -> emailService.sendConfirmation(order));
```

Trong service thật, tạo thread mới cho mỗi email là lãng phí và không giới hạn. Bài Concurrency toolkit dùng thread pool cho việc này; bài này dùng `Thread` trực tiếp để thấy rõ cơ chế.

### 4.2 Bộ đếm đúng khi nhiều thread cùng tăng

Phiên bản lỗi:

```java
private int ordersToday = 0;
public void onOrderPlaced() { ordersToday++; }          // race condition
```

Phiên bản dùng `synchronized`: đọc và ghi đều trên cùng monitor `this`.

```java
private int ordersToday = 0;
public synchronized void onOrderPlaced() { ordersToday++; }
public synchronized int ordersToday() { return ordersToday; }   // đọc cũng phải đồng bộ
```

Với bộ đếm đơn giản, `AtomicInteger` gọn và nhanh hơn: `counter.incrementAndGet()`. Bài Java Memory Model so sánh chi tiết `synchronized`, `volatile` và `Atomic`.

### 4.3 Chờ thread khác xong bằng `join`

Job cuối ngày chạy ba báo cáo song song rồi gộp kết quả. `join()` chờ từng thread kết thúc:

```java
Thread revenue  = new Thread(() -> report.buildRevenue(),  "report-revenue");
Thread stock    = new Thread(() -> report.buildStock(),    "report-stock");
Thread refunds  = new Thread(() -> report.buildRefunds(),  "report-refunds");
revenue.start(); stock.start(); refunds.start();

revenue.join(); stock.join(); refunds.join();          // chờ cả ba xong
report.merge();
```

Mọi thay đổi mà thread con thực hiện trước khi kết thúc đều thấy được sau khi `join()` trả về.

### 4.4 Dừng thread nền bằng interrupt

Phiên bản lỗi nuốt tín hiệu dừng:

```java
while (true) {
    syncInventory();
    try { Thread.sleep(5_000); } catch (InterruptedException e) { /* bỏ qua */ }
}
```

Phiên bản đúng: kiểm tra cờ ở mỗi vòng, và khi bị đánh thức khỏi `sleep` thì khôi phục cờ rồi thoát.

```java
public void run() {
    while (!Thread.currentThread().isInterrupted()) {
        syncInventory();
        try {
            Thread.sleep(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();     // khôi phục cờ đã bị xoá
            break;                                  // thoát vòng lặp, kết thúc thread
        }
    }
    log.info("Đã dừng đồng bộ tồn kho");
}

// Khi shutdown:
syncThread.interrupt();
syncThread.join(10_000);                           // chờ tối đa 10 giây
```

Service giờ dừng trong vài mili giây thay vì bị giết sau 30 giây.

### 4.5 Chờ điều kiện: `wait`/`notify` và cách hiện đại hơn

Hàng đợi đơn chờ xử lý giữa thread nhận đơn (producer) và thread xử lý (consumer). Cách kinh điển dùng `wait`/`notify`; để ý vòng `while`:

```java
private final Queue<Order> pending = new ArrayDeque<>();

public synchronized void submit(Order o) {
    pending.add(o);
    notifyAll();                                    // đánh thức thread đang chờ
}

public synchronized Order take() throws InterruptedException {
    while (pending.isEmpty()) {                     // while, không phải if
        wait();                                     // nhả monitor trong lúc chờ
    }
    return pending.poll();
}
```

Trong code thật, dùng `BlockingQueue` của `java.util.concurrent` (`queue.put(o)`, `queue.take()`) để có cùng hành vi mà không phải tự viết, và ít lỗi hơn.

### 4.6 Đặt tên thread và bắt exception không ai xử lý

Thread không tên xuất hiện trong log và thread dump là `Thread-17`, không cho biết nó làm gì. Exception không bắt trong thread chỉ in ra `System.err`, thường không đi vào hệ thống log. Một `ThreadFactory` dùng chung xử lý cả hai:

```java
public final class NamedThreadFactory implements ThreadFactory {
    private static final Logger log = LoggerFactory.getLogger(NamedThreadFactory.class);
    private final String prefix;
    private final AtomicInteger seq = new AtomicInteger();

    public NamedThreadFactory(String prefix) { this.prefix = prefix; }

    @Override
    public Thread newThread(Runnable task) {
        Thread t = new Thread(task, prefix + "-" + seq.incrementAndGet());
        t.setDaemon(false);                                     // công việc cần chạy xong trước khi tắt
        t.setUncaughtExceptionHandler((thread, e) ->
                log.error("Thread {} kết thúc vì exception không được xử lý", thread.getName(), e));
        return t;
    }
}

Thread sync = new NamedThreadFactory("inventory-sync").newThread(inventorySyncTask);
sync.start();
```

Các điểm quyết định:

1. **Tên có tiền tố theo chức năng** (`inventory-sync-1`, `email-3`) để lọc log và đọc thread dump (mục 4.7). Java 21 có sẵn `Thread.ofPlatform().name("inventory-sync-", 1).factory()` sinh tên đánh số tương tự.
2. **Handler ghi log qua SLF4J** thay vì `System.err`, kèm đủ stack trace. Có thể đặt một handler mặc định cho mọi thread bằng `Thread.setDefaultUncaughtExceptionHandler(...)` ngay khi ứng dụng khởi động.
3. **Daemon hay không là quyết định có chủ đích**: thread đồng bộ tồn kho cần được dừng êm bằng interrupt (mục 4.4), nên không đặt daemon; thread chỉ thu thập số liệu, mất cũng không sao, có thể là daemon.
4. Truyền factory này cho thread pool (`Executors.newFixedThreadPool(4, new NamedThreadFactory("report"))`) để mọi thread của pool có cùng hành vi.

### 4.7 Đọc thread dump khi service bị treo

API đặt hàng của ShopNow treo, CPU gần 0%. Lấy thread dump của tiến trình đang chạy:

```bash
jcmd <pid> Thread.print > threads.txt      # hoặc: jstack <pid>
```

Đoạn liên quan trong dump:

```text
"http-nio-8080-exec-12" #61 daemon prio=5 ... waiting for monitor entry
   java.lang.Thread.State: BLOCKED (on object monitor)
        at com.shopnow.stats.OrderStats.onOrderPlaced(OrderStats.java:21)
        - waiting to lock <0x00000007105a2b40> (a com.shopnow.stats.OrderStats)
        at com.shopnow.order.OrderService.placeOrder(OrderService.java:88)

"stats-flush-1" #45 prio=5 ... runnable
   java.lang.Thread.State: RUNNABLE
        at java.net.SocketInputStream.read(...)
        at com.shopnow.stats.MetricsClient.push(MetricsClient.java:40)
        at com.shopnow.stats.OrderStats.flush(OrderStats.java:35)
        - locked <0x00000007105a2b40> (a com.shopnow.stats.OrderStats)
```

Cách đọc:

1. Các thread request (`http-nio-8080-exec-*`) ở trạng thái `BLOCKED`, **chờ khoá** object có địa chỉ `0x00000007105a2b40`.
2. Tìm thread có dòng `- locked <0x00000007105a2b40>`: đó là `stats-flush-1`, đang **giữ** khoá đó.
3. `stats-flush-1` ở trạng thái `RUNNABLE` nhưng thật ra đang chờ đọc socket (mục 3.2: chờ I/O vẫn được báo là `RUNNABLE`). Nó gọi dịch vụ metrics bên ngoài **trong khi giữ khoá**, và dịch vụ đó không trả lời.

Nguyên nhân gốc: làm I/O bên trong khối `synchronized`. Cách sửa: trong khối khoá chỉ chép số liệu ra một bản riêng, nhả khoá, rồi mới gửi đi; đồng thời đặt read timeout cho client metrics. Lấy hai hoặc ba dump cách nhau vài giây để phân biệt thread **kẹt** (cùng vị trí ở mọi dump) với thread chỉ tình cờ đang chờ lúc lấy dump.

### 4.8 Test code đa luồng: làm lộ race condition

Test gọi `onOrderPlaced()` tuần tự 1.000 lần luôn qua, dù có race condition. Muốn làm lộ lỗi, phải cho nhiều thread **cùng bắt đầu** và lặp đủ nhiều:

```java
@Test
void counterIsExactUnderContention() throws Exception {
    OrderStats stats = new OrderStats();
    int threads = 8, perThread = 100_000;
    CountDownLatch startGate = new CountDownLatch(1);
    List<Thread> workers = new ArrayList<>();

    for (int i = 0; i < threads; i++) {
        Thread t = new Thread(() -> {
            awaitQuietly(startGate);                     // mọi thread chờ ở vạch xuất phát
            for (int j = 0; j < perThread; j++) stats.onOrderPlaced();
        });
        t.start();
        workers.add(t);
    }
    startGate.countDown();                               // thả cùng lúc để tối đa hoá xen kẽ
    for (Thread t : workers) t.join();

    assertThat(stats.ordersToday()).isEqualTo(threads * perThread);
}
```

Với phiên bản lỗi ở mục 4.2, test này thường hỏng với con số thiếu vài nghìn; với phiên bản `synchronized` hoặc `AtomicInteger` thì luôn qua. Test này **không chứng minh** code đúng (race condition có thể hiếm hơn mức test bắt được), nhưng là lưới an toàn rẻ. Muốn kiểm tra có hệ thống hơn, công cụ **jcstress** của OpenJDK chạy hàng triệu lần xen kẽ và liệt kê mọi kết quả quan sát được.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không báo lỗi biên dịch.

### 5.1 Gọi `run()` thay vì `start()`

- **Triệu chứng:** "chạy nền" nhưng request vẫn chờ.
- **Nguyên nhân:** `run()` chỉ là lời gọi method thường trên thread hiện tại.
- **Cách phát hiện:** thread dump hoặc log tên thread: việc nền chạy trên thread `http-nio-...`.
- **Cách sửa:** gọi `start()`, hoặc tốt hơn là `executor.submit(task)`.

### 5.2 `wait()` trong `if`

- **Triệu chứng:** thỉnh thoảng `take()` trả `null` hoặc `NoSuchElementException`.
- **Nguyên nhân:** thread thức dậy (spurious wakeup hoặc thread khác lấy mất phần tử) mà không kiểm tra lại điều kiện.
- **Cách sửa:** luôn `while (!condition) wait();`.

### 5.3 Nuốt `InterruptedException`

- **Triệu chứng:** service không tắt được, thread pool không shutdown.
- **Nguyên nhân:** `catch (InterruptedException e) {}` xoá tín hiệu dừng.
- **Cách sửa:** hoặc ném tiếp, hoặc gọi `Thread.currentThread().interrupt()` rồi thoát.

### 5.4 Tạo thread không giới hạn

- **Triệu chứng:** `OutOfMemoryError: unable to create native thread` khi tải tăng.
- **Nguyên nhân:** `new Thread()` cho mỗi request; mỗi platform thread tốn bộ nhớ stack (mặc định tới 1 MB) và một thread hệ điều hành.
- **Cách sửa:** thread pool có giới hạn, hoặc virtual thread (Java 21) kèm giới hạn tải.

:::pitfall Daemon thread làm mất việc
JVM thoát mà không chờ daemon thread. Đặt `setDaemon(true)` cho thread ghi dữ liệu (ghi file, gửi event) nghĩa là việc đang dở có thể bị cắt ngang khi ứng dụng tắt. Chỉ dùng daemon cho việc có thể bỏ dở an toàn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn công cụ theo nhu cầu:**

| Nhu cầu | Dùng | Tránh |
|---|---|---|
| Chạy việc nền trong service | `ExecutorService` / `@Async` | `new Thread()` mỗi lần |
| Chờ một nhóm việc xong | `CountDownLatch`, `CompletableFuture.allOf` | Vòng lặp `sleep` kiểm tra |
| Hàng đợi giữa producer và consumer | `BlockingQueue` | Tự viết `wait`/`notify` |
| Bộ đếm dùng chung | `AtomicInteger` / `LongAdder` | `int` không đồng bộ |
| Bảo vệ nhiều biến cùng lúc | `synchronized` / `ReentrantLock` | Nhiều biến atomic riêng lẻ |
| Dừng việc dài | `interrupt()` + kiểm tra cờ | `Thread.stop()`, biến boolean không `volatile` |

**`sleep` để chờ hay chặn (block) để chờ:** vòng lặp `while (!done) Thread.sleep(100);` vừa tốn CPU vừa chậm phản ứng tới 100 ms. Các cơ chế chặn (`join`, `take`, `await`) đánh thức thread đúng lúc có việc.

## 7. Góc phỏng vấn

Câu Junior hỏi cách tạo thread và vòng đời; câu Middle hỏi phân biệt `sleep`/`wait` và cách dừng thread.

:::interview "start() khác run() thế nào? Thread có những trạng thái nào?"
`start()` yêu cầu JVM tạo thread hệ điều hành mới rồi gọi `run()` trên thread đó, thread gọi đi tiếp ngay; gọi `run()` trực tiếp chỉ là lời gọi method trên thread hiện tại. Sáu trạng thái: NEW, RUNNABLE, BLOCKED (chờ monitor), WAITING (chờ vô hạn), TIMED_WAITING (chờ có hạn), TERMINATED. Điểm cộng: liên hệ với cách đọc thread dump, nói thread chờ I/O vẫn hiện `RUNNABLE`.
:::

:::interview "sleep(), wait(), join() khác nhau thế nào? Dừng thread đúng cách ra sao?"
`sleep` tạm dừng, không nhả monitor; `wait` phải gọi trong `synchronized`, nhả monitor, chờ `notify`, luôn đặt trong `while`; `join` chờ thread khác kết thúc. Dừng thread bằng `interrupt()`: cơ chế hợp tác, method blocking ném `InterruptedException` và xoá cờ; code phải kiểm tra cờ và khôi phục cờ khi bắt exception. Bị trừ điểm: đề xuất `Thread.stop()` hoặc nuốt `InterruptedException`.
:::

## Key takeaways

- Thread dùng chung heap nhưng có stack riêng; chỉ dữ liệu dùng chung trên heap mới gây lỗi đa luồng.
- `start()` tạo thread mới; `run()` gọi trực tiếp chỉ chạy trên thread hiện tại.
- Thread có 6 trạng thái; BLOCKED là chờ monitor, WAITING/TIMED_WAITING là chờ có chủ đích.
- `count++` gồm đọc-cộng-ghi nên mất cập nhật khi xen kẽ; dùng `synchronized` hoặc `AtomicInteger`.
- `wait()` luôn trong `while`, trong `synchronized`; ưu tiên `BlockingQueue`.
- Dừng thread bằng `interrupt()`; không nuốt `InterruptedException`, khôi phục cờ rồi thoát.
