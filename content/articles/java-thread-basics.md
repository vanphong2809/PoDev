---
id: art-java-thread-basics
slug: java-thread-basics
title: "Thread cơ bản trong Java: tạo thread, vòng đời, race condition và interrupt"
summary: "Thread là gì, start() khác run() thế nào, một thread đi qua những trạng thái nào, vì sao count++ sai khi nhiều thread cùng chạy, và cách dừng thread đúng bằng interrupt."
topic: java
subtopic: "Concurrency/JMM"
level: basic
readTimeMin: 31
tags: [thread, runnable, thread-state, race-condition, synchronized, interrupt, wait-notify]
updatedAt: 2026-11-27
relatedQuestions: [q-java-31, q-java-32]
relatedArticles: [java-exception-handling, java-concurrency-toolkit, java-memory-model]
---

Một service backend luôn làm nhiều việc cùng lúc: chẳng hạn Tomcat xử lý hàng trăm request song song, mặc định mỗi request chạy trên một thread. Trước khi học thread pool, `CompletableFuture`, Java Memory Model hay virtual thread, bạn cần nắm bốn điều nền tảng: thread là gì; nó đi qua những trạng thái nào từ lúc tạo tới lúc kết thúc; vì sao hai thread cùng sửa một biến lại cho kết quả sai; và làm sao yêu cầu một thread dừng lại một cách an toàn.

## 1. Tổng quan: thread là gì và tại sao cần

Mục này trả lời: thread giải quyết vấn đề gì, nó khác tiến trình (process) ra sao, và cái giá của việc chạy nhiều thread.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong lần đầu **ShopNow** thử chạy việc song song:

- Để API đặt hàng không phải chờ gửi email xác nhận (khoảng 800 ms), lập trình viên viết `new Thread(() -> sendEmail(order)).run();`. API **vẫn chậm y như cũ**.
- Bộ đếm "số đơn hôm nay" là field `int ordersToday`, tăng bằng `ordersToday++` từ các thread xử lý request. Cuối ngày con số **thấp hơn** số đơn thật trong database.
- Một thread nền đồng bộ tồn kho chạy vòng lặp `while (true)`. Khi deploy bản mới, service **không chịu tắt** trong 30 giây và bị hệ thống giết cưỡng bức.

### 1.2 Thread là gì

Trước hết cần phân biệt hai khái niệm:

- **Tiến trình** (process) là một chương trình đang chạy, ví dụ một JVM. Mỗi tiến trình có vùng nhớ riêng.
- **Thread** (luồng) là một **dòng thực thi** bên trong tiến trình, tức một chuỗi lệnh được chạy tuần tự. Một tiến trình có thể có nhiều thread chạy cùng lúc.

Các thread trong cùng một tiến trình chia sẻ một phần bộ nhớ, và giữ riêng một phần:

| Vùng nhớ | Chứa gì | Dùng chung hay riêng |
|---|---|---|
| **Heap** | Các object | **Dùng chung** cho mọi thread |
| **Stack** | Biến cục bộ, chuỗi các method đang gọi | **Riêng** cho từng thread |

```text
 Tiến trình Java (JVM)
 +----------------------------------------------------+
 |  Heap (dùng chung): Order, Cart, bộ đếm ...        |
 |                                                    |
 |  Thread main     Thread http-1     Thread email-1  |
 |  [stack riêng]   [stack riêng]     [stack riêng]   |
 +----------------------------------------------------+
```

**Một hình ảnh để dễ nhớ** là bếp của một nhà hàng. Cả căn bếp là tiến trình, mỗi đầu bếp là một thread. Họ dùng chung tủ lạnh và kệ nguyên liệu (heap), còn mỗi người có thớt riêng và món mình đang làm dở (stack). Có nhiều đầu bếp thì nấu được nhiều món cùng lúc, nhưng nếu hai người cùng lấy quả trứng cuối cùng thì sẽ rắc rối.

Phép so sánh này sai ở một điểm: số thread thật sự **đang chạy** tại một thời điểm bị giới hạn bởi số nhân CPU. Các thread còn lại phải chờ tới lượt.

**Hai loại thread trong Java.** Thread truyền thống gọi là **platform thread**, mỗi cái ứng với một thread của hệ điều hành. Từ Java 21 còn có **virtual thread**, nhẹ hơn rất nhiều (có bài riêng ở nấc chuyên gia). Bài này nói về platform thread.

### 1.3 Dùng để làm gì

- **Phục vụ nhiều request cùng lúc:** ở cấu hình mặc định, Tomcat dùng một thread cho mỗi request đang xử lý.
- **Chạy việc nền để người dùng khỏi phải chờ:** gửi email, ghi log kiểm toán.
- **Gọi nhiều nguồn song song:** lấy giá, tồn kho và phí giao hàng cùng một lúc.
- **Tận dụng nhiều nhân CPU:** chia một phép tính lớn thành nhiều phần chạy cùng lúc.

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

**Mô hình tư duy:** phần lớn lỗi đa luồng chỉ xuất hiện khi có đủ hai yếu tố:

1. **Dữ liệu dùng chung có thể thay đổi**;
2. **Thứ tự chạy** giữa các thread **không đoán trước được**.

Biến cục bộ nằm trên stack riêng nên thread khác không thấy được. Thứ cần suy nghĩ là các object trên heap mà nhiều thread cùng truy cập. Lưu ý: nếu một biến cục bộ trỏ tới một object dùng chung, thì bản thân object đó vẫn là dữ liệu dùng chung.

## 3. Cơ chế hoạt động

Mục này đi từ lúc tạo thread tới lúc nó kết thúc, và giải thích hai hiện tượng hay gây lỗi: race condition và interrupt.

### 3.1 `start()` khác `run()` thế nào

Tạo một object `Thread` chưa làm xuất hiện thread mới nào. Hãy phân biệt ba thao tác:

| Thao tác | Điều xảy ra |
|---|---|
| `new Thread(task)` | Chỉ tạo một object Java. Thread ở trạng thái **NEW**, chưa có thread hệ điều hành nào |
| `thread.start()` | JVM yêu cầu hệ điều hành tạo thread mới, và thread mới này gọi `task.run()`. Thread đã gọi `start()` **chạy tiếp ngay**, không chờ |
| `thread.run()` | Chỉ là một lời gọi method bình thường. Code chạy **trên chính thread hiện tại**, không có thread mới |

Dòng cuối là lỗi thứ nhất ở mục 1.1. Vì code gọi `.run()`, email được gửi ngay trên thread đang xử lý request, nên API vẫn phải chờ 800 ms.

Cũng nên biết: một thread chỉ chạy được **một lần**. Gọi `start()` lần thứ hai trên cùng object sẽ ném `IllegalThreadStateException`.

#### Platform thread là thread của hệ điều hành

Mỗi platform thread ứng với đúng một thread của hệ điều hành (gọi là mô hình 1:1). Từ đó có ba hệ quả.

**Hệ quả 1: tạo thread tốn tài nguyên.** Hệ điều hành phải cấp cấu trúc quản lý và một vùng **stack** riêng cho mỗi thread. Kích thước stack mặc định thường là 1 MB trên Linux 64-bit, chỉnh bằng `-Xss`. Vùng này được giữ chỗ trong bộ nhớ ảo, và chỉ chiếm RAM thật khi được dùng tới. Dù vậy, nó vẫn giới hạn số thread mà một tiến trình tạo được: tạo quá nhiều sẽ gặp `OutOfMemoryError: unable to create native thread`, ngay cả khi heap còn trống.

**Hệ quả 2: hệ điều hành quyết định thread nào chạy.** Bộ lập lịch của hệ điều hành chia CPU cho các thread theo từng khoảng thời gian ngắn, và có thể **tạm dừng một thread bất cứ lúc nào**, kể cả đang ở giữa phép `count++` (mục 3.3). Vì vậy code không được giả định thread nào chạy trước. Độ ưu tiên đặt bằng `setPriority` chỉ là gợi ý, trên Linux thường không có tác dụng.

**Hệ quả 3: chuyển qua lại giữa các thread cũng tốn.** Mỗi lần CPU chuyển sang thread khác (gọi là **context switch**) tốn cỡ vài micro giây, và dữ liệu trong cache của CPU không còn phù hợp. Nếu hàng nghìn thread cùng muốn chạy trên vài nhân, một phần đáng kể thời gian bị tiêu vào việc chuyển đổi.

Ba hệ quả này là lý do người ta dùng thread pool (bài Concurrency toolkit) và virtual thread (bài Virtual threads).

#### Daemon thread

Thread được đánh dấu **daemon** bằng `setDaemon(true)` (phải gọi trước `start()`) không giữ cho JVM tiếp tục sống. Khi mọi thread **không phải daemon** đã kết thúc, JVM thoát. Các daemon thread lúc đó bị dừng đột ngột, và khối `finally` của chúng không được chạy.

Thread bạn tạo từ thread `main` mặc định không phải daemon. Từ đó có hai rủi ro ngược nhau:

- Quên dừng một thread nền **không phải daemon** thì tiến trình không thoát được.
- Giao việc quan trọng cho **daemon thread** thì việc có thể bị cắt ngang khi ứng dụng tắt.

### 3.2 Vòng đời và trạng thái của thread

Enum `Thread.State` có 6 trạng thái. Đây cũng là các trạng thái bạn thấy khi đọc thread dump. Đường đi chính của một thread là `NEW`, rồi `RUNNABLE`, rồi `TERMINATED`. Ba trạng thái còn lại là những lúc thread phải **chờ**, sau đó quay về `RUNNABLE`:

```text
 NEW --start()--> RUNNABLE --run() xong--> TERMINATED

 Ba trạng thái chờ (đi ra từ RUNNABLE rồi quay lại):

 RUNNABLE  -->  BLOCKED  -->  RUNNABLE
   đi: chờ vào synchronized đang bị giữ
   về: lấy được khoá

 RUNNABLE  -->  WAITING  -->  RUNNABLE
   đi: wait(), join(), park()
   về: được đánh thức

 RUNNABLE  -->  TIMED_WAITING  -->  RUNNABLE
   đi: sleep(ms), wait(ms), join(ms)
   về: hết giờ hoặc được đánh thức
```

Có một chi tiết sơ đồ không vẽ: thread được đánh thức khỏi `wait()` còn phải lấy lại khoá, nên nó có thể ở `BLOCKED` một lúc trước khi quay về `RUNNABLE`.

| Trạng thái | Ý nghĩa | Hay gặp khi |
|---|---|---|
| `NEW` | Đã tạo object, chưa `start()` | Hiếm thấy trong dump |
| `RUNNABLE` | Đang chạy, hoặc sẵn sàng chạy và chờ CPU. **Cả khi đang chờ I/O ở tầng hệ điều hành** | Xử lý request, đọc socket |
| `BLOCKED` | Chờ để vào khối `synchronized` mà thread khác đang giữ | Nhiều thread tranh một khoá |
| `WAITING` | Chờ không giới hạn thời gian: `wait()`, `join()`, `LockSupport.park()` | Thread rảnh trong pool đang chờ việc |
| `TIMED_WAITING` | Chờ có giới hạn thời gian: `sleep(ms)`, `wait(ms)`, `join(ms)` | Vòng lặp kiểm tra định kỳ |
| `TERMINATED` | `run()` đã kết thúc | Thread đã làm xong |

Hãy nhớ dòng `RUNNABLE`: một thread đang đứng chờ dữ liệu từ mạng vẫn được báo là `RUNNABLE`. Điều này quan trọng khi đọc thread dump (mục 4.7).

### 3.3 Race condition: vì sao `count++` sai

Dòng `ordersToday++` trông như một thao tác, nhưng thực ra gồm **ba bước**:

1. **Đọc** giá trị hiện tại.
2. **Cộng** thêm 1.
3. **Ghi** kết quả trở lại.

Hệ điều hành có thể chuyển sang thread khác ở giữa các bước. Timeline dưới đây cho thấy hai thread xen kẽ nhau:

```text
 Thời gian   Thread A                 Thread B                ordersToday
 t1          đọc: 41                                          41
 t2                                   đọc: 41                 41
 t3          cộng: 42                                         41
 t4                                   cộng: 42                41
 t5          ghi: 42                                          42
 t6                                   ghi: 42                 42   (mất 1 đơn)
```

Có hai đơn được đặt nhưng bộ đếm chỉ tăng một. Thread B đã đọc giá trị cũ trước khi A kịp ghi, nên lần ghi của B đè lên kết quả của A.

Đây là **race condition**: kết quả phụ thuộc vào thứ tự xen kẽ giữa các thread. Lỗi chỉ xảy ra khi các bước xen kẽ đúng như trên, nên test thường không bắt được. Đó là lỗi thứ hai ở mục 1.1.

#### `synchronized` sửa lỗi này thế nào

`synchronized` bảo đảm **loại trừ lẫn nhau** (mutual exclusion): tại một thời điểm, chỉ một thread được chạy đoạn code được bảo vệ. Cơ chế như sau:

- Mỗi object Java có kèm một khoá, gọi là **monitor**.
- Muốn vào khối `synchronized` trên object nào, thread phải lấy được monitor của object đó.
- Thread khác muốn vào lúc này phải chờ, ở trạng thái `BLOCKED`.

Nhờ vậy, ba bước đọc, cộng, ghi trở thành một khối mà không thread nào (cùng dùng khoá đó) chen vào giữa được.

`synchronized` còn bảo đảm thêm một điều: thread vào sau **nhìn thấy** giá trị mà thread trước đã ghi. Bài Java Memory Model giải thích phần này.

#### Bốn chi tiết quyết định `synchronized` có đúng không

**1. Khoá nằm trên object nào.**

| Khai báo | Khoá trên |
|---|---|
| Method `synchronized` thường | `this` (object hiện tại) |
| Method `static synchronized` | Object `Class`, ví dụ `OrderStats.class` |

Đây là **hai khoá khác nhau**, nên chúng không chặn lẫn nhau. Một thread trong method `static synchronized` và một thread trong method `synchronized` thường của cùng class vẫn chạy song song được. Nếu cả hai cùng sửa một field `static`, race condition vẫn còn.

**2. Mọi lối truy cập phải dùng cùng một khoá.** Giả sử chỗ ghi `ordersToday` dùng `synchronized (this)`, còn chỗ đọc không khoá hoặc khoá một object khác. Như vậy vẫn sai. Khoá chỉ có tác dụng giữa những đoạn code **cùng khoá trên một object**.

**3. Khoá có tính tái nhập (reentrant).** Thread đang giữ monitor của một object có thể gọi tiếp một method `synchronized` khác trên chính object đó mà không bị tự chặn. JVM đếm số lần thread đã vào, và chỉ nhả khoá khi thread ra hết.

**4. Exception không làm kẹt khoá.** Thread rời khối `synchronized` theo bất kỳ cách nào, kể cả do ném exception, thì monitor đều được nhả.

#### `synchronized` tốn bao nhiêu (HotSpot, mô tả rút gọn)

- **Không có tranh chấp:** lấy monitor chỉ cần một thao tác so-sánh-rồi-đổi nguyên tử trên header của object, rất rẻ.
- **Có thread khác đang giữ:** JVM có thể cho thread chờ quay vòng thử lại một lúc, sau đó chuyển sang cơ chế monitor đầy đủ và cho thread **ngủ** nhờ hệ điều hành.

Vì vậy chi phí đáng kể của `synchronized` nằm ở **tranh chấp**, không phải ở bản thân từ khoá. (Cơ chế "biased locking" trong các bản Java cũ đã bị tắt từ JDK 15 và sau đó bị gỡ bỏ.)

### 3.4 `sleep`, `wait`, `join`

Cả ba method đều làm một thread phải chờ, nhưng mục đích khác nhau. Điểm khác biệt quan trọng nhất là **có nhả monitor trong lúc chờ hay không**:

| Method | Dùng để | Nhả monitor đang giữ? | Gọi ở đâu |
|---|---|---|---|
| `Thread.sleep(ms)` | Cho thread hiện tại tạm ngừng một khoảng thời gian | **Không** | Bất kỳ đâu |
| `obj.wait()` | Chờ tới khi thread khác gọi `notify` trên cùng object | **Có**, riêng monitor của `obj` | Bên trong `synchronized (obj)` |
| `obj.notify()`, `notifyAll()` | Đánh thức một thread, hoặc mọi thread, đang `wait` trên object | Chưa nhả; chỉ nhả khi ra khỏi khối | Bên trong `synchronized (obj)` |
| `t.join()` | Chờ thread `t` kết thúc | Không nhả các khoá bạn đang giữ | Bất kỳ đâu |

Gọi `wait` hoặc `notify` mà không nằm trong `synchronized` trên đúng object đó sẽ ném `IllegalMonitorStateException`.

**Vì sao `wait()` phải đặt trong vòng `while`.** Khi `wait()` trả về, không có gì bảo đảm điều kiện bạn chờ đã đúng. Có hai khả năng:

- Thread **thức dậy mà không ai gọi `notify`** (gọi là spurious wakeup, Java cho phép điều này).
- Điều kiện từng đúng, nhưng một thread khác đã chạy trước và làm nó sai trở lại, ví dụ lấy mất phần tử cuối trong hàng đợi.

Vì vậy phải kiểm tra lại điều kiện mỗi lần thức dậy, và vòng `while` làm đúng việc đó.

### 3.5 Interrupt: yêu cầu dừng một cách lịch sự

Java **không cung cấp cách an toàn để ép một thread dừng từ bên ngoài**. Method `Thread.stop()` đã bị deprecated từ lâu, vì dừng đột ngột có thể bỏ dữ liệu ở trạng thái hỏng; từ JDK 20, gọi nó chỉ nhận `UnsupportedOperationException`.

Thay vào đó Java dùng cơ chế **hợp tác**: một bên **yêu cầu** dừng, còn thread được yêu cầu tự quyết định dừng lúc nào, dừng ra sao.

#### Các bước hoạt động

1. Thread A gọi `worker.interrupt()`. Đây là lời yêu cầu dừng.
2. Chuyện tiếp theo tuỳ vào việc `worker` đang làm gì:

| `worker` đang | Điều xảy ra |
|---|---|
| Chờ trong `sleep`, `wait`, `join`, hoặc nhiều method chờ của `java.util.concurrent` | Method đó **kết thúc ngay** bằng `InterruptedException`, và **cờ interrupt bị xoá** |
| Chạy code bình thường | Chỉ **cờ interrupt** được bật thành `true`; `worker` phải tự kiểm tra bằng `Thread.currentThread().isInterrupted()` |

3. `worker` dọn dẹp rồi kết thúc.

Thread đồng bộ tồn kho ở mục 1.1 chạy `while (true)`, bắt `InterruptedException` rồi bỏ qua. Vì lời yêu cầu dừng bị vứt đi, nó không bao giờ dừng.

#### Bốn điểm hay bị hiểu sai

**1. Có hai cách đọc cờ, và chúng khác nhau.**

| Method | Đọc cờ | Xoá cờ |
|---|---|---|
| `Thread.currentThread().isInterrupted()` | Có | Không |
| `Thread.interrupted()` (method `static`) | Có | **Có** |

Nếu dùng nhầm method thứ hai trong điều kiện của vòng lặp, lần kiểm tra sau sẽ không còn thấy tín hiệu nữa.

**2. Không phải việc chờ nào cũng phản ứng với interrupt.** Hai trường hợp sau **không** được đánh thức: đọc socket bằng `InputStream` kiểu cũ (`java.io`) trên platform thread, và chờ vào khối `synchronized` (trạng thái `BLOCKED`). Một thread đang treo vì máy chủ bên kia không trả lời sẽ tiếp tục treo. Với I/O mạng, cách thực tế là đặt **timeout** (thời gian chờ tối đa khi kết nối và khi đọc), và nếu cần thì đóng socket từ thread khác. Các kênh NIO (`InterruptibleChannel`) thì có phản ứng: kênh bị **đóng** và ném `ClosedByInterruptException`.

**3. Thread pool dùng interrupt để dừng.** `executor.shutdownNow()` gọi `interrupt()` lên các thread đang chạy task. Nếu task nuốt `InterruptedException`, ứng dụng không tắt êm được, đúng như triệu chứng ở mục 1.1.

**4. Khi bắt `InterruptedException`, chỉ có hai cách xử lý đúng thông thường:**

- ném tiếp cho nơi gọi (khai báo `throws InterruptedException`); hoặc
- gọi `Thread.currentThread().interrupt()` để bật lại cờ, cho code phía trên biết đã có yêu cầu dừng.

Bỏ qua exception không phải là một lựa chọn, trừ khi chính đoạn code đó là nơi quyết định kết thúc thread.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi của ShopNow.

### 4.1 Tạo và khởi động thread đúng cách

Đoạn code dưới đây sửa lỗi thứ nhất. Nó đặt tên rõ ràng cho thread (để nhận ra trong thread dump) và gọi `start()`:

```java
Thread emailThread = new Thread(() -> emailService.sendConfirmation(order), "email-" + order.id());
emailThread.start();                         // chạy trên thread mới, API trả về ngay

// Java 21: builder rõ ràng hơn
Thread t = Thread.ofPlatform().name("email-", 1).start(() -> emailService.sendConfirmation(order));
```

Hai cách viết trên là hai lựa chọn thay thế nhau; chỉ chạy một, nếu không email sẽ được gửi hai lần. Trong cách thứ hai, `name("email-", 1)` đặt tên bằng tiền tố kèm số thứ tự bắt đầu từ 1.

Trong service thật, tạo một thread mới cho mỗi email vừa lãng phí vừa không giới hạn được số lượng; bài Concurrency toolkit dùng thread pool cho việc này. Ở đây dùng `Thread` trực tiếp để thấy rõ cơ chế.

### 4.2 Bộ đếm đúng khi nhiều thread cùng tăng

Phiên bản lỗi:

```java
private int ordersToday = 0;
public void onOrderPlaced() { ordersToday++; }          // race condition
```

Đây là lỗi thứ hai. Cách sửa dùng `synchronized`: cả method **ghi** lẫn method **đọc** đều khoá trên cùng monitor là `this`.

```java
private int ordersToday = 0;
public synchronized void onOrderPlaced() { ordersToday++; }
public synchronized int ordersToday() { return ordersToday; }   // đọc cũng phải đồng bộ
```

Với một bộ đếm đơn giản, `AtomicInteger` gọn hơn và thường nhanh hơn: chỉ cần `counter.incrementAndGet()`, thao tác này thực hiện cả ba bước một cách nguyên tử. Bài Java Memory Model so sánh kỹ `synchronized`, `volatile` và các class `Atomic`.

Cả hai cách chỉ đúng trong **một** tiến trình. Nếu service chạy nhiều bản, mỗi bản có bộ đếm riêng; số liệu chung phải lấy từ nơi dùng chung như database.

### 4.3 Chờ thread khác xong bằng `join`

Một job cuối ngày cần chạy ba báo cáo song song, sau đó gộp kết quả. Chỉ được gộp khi cả ba đã xong, và `join()` dùng để chờ điều đó:

```java
Thread revenue  = new Thread(() -> report.buildRevenue(),  "report-revenue");
Thread stock    = new Thread(() -> report.buildStock(),    "report-stock");
Thread refunds  = new Thread(() -> report.buildRefunds(),  "report-refunds");
revenue.start(); stock.start(); refunds.start();

revenue.join(); stock.join(); refunds.join();          // chờ cả ba xong
report.merge();
```

Thứ tự rất quan trọng: **khởi động cả ba trước**, rồi mới `join` từng thread. Nếu `start` rồi `join` ngay từng cái, ba báo cáo sẽ chạy lần lượt chứ không song song.

Khi `join()` trả về, mọi thay đổi mà thread kia đã ghi trước khi kết thúc đều được thread đang chờ nhìn thấy. Lưu ý thêm: nếu một thread kết thúc vì exception, `join()` vẫn trả về bình thường và không báo gì, nên bạn phải tự ghi nhận lỗi của từng thread.

### 4.4 Dừng thread nền bằng interrupt

Đây là lỗi thứ ba. Phiên bản lỗi vứt bỏ lời yêu cầu dừng:

```java
while (true) {
    syncInventory();
    try { Thread.sleep(5_000); } catch (InterruptedException e) { /* bỏ qua */ }
}
```

Phiên bản đúng làm hai việc: kiểm tra cờ interrupt ở đầu mỗi vòng; và nếu bị đánh thức khi đang `sleep` thì bật lại cờ rồi thoát khỏi vòng lặp.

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

Hai điều kiện trong code bao quát hai tình huống:

- Nếu yêu cầu dừng đến lúc thread **đang ngủ**, `sleep` ném `InterruptedException` ngay.
- Nếu yêu cầu đến lúc thread **đang chạy** `syncInventory()`, điều kiện của `while` nhận ra ở vòng kế tiếp.

Nhờ vậy, khi thread đang ngủ thì service dừng gần như ngay lập tức, thay vì bị giết sau 30 giây. Nếu đang đồng bộ dở, thời gian dừng phụ thuộc vào việc `syncInventory()` mất bao lâu, nên các lời gọi mạng bên trong nó cần có timeout.

### 4.5 Chờ điều kiện: `wait`/`notify` và cách hiện đại hơn

Xét một hàng đợi đơn chờ xử lý. Thread nhận đơn đưa đơn vào (gọi là **producer**), thread xử lý lấy đơn ra (gọi là **consumer**). Khi hàng đợi rỗng, consumer phải chờ. Đoạn code dưới đây dùng cách kinh điển với `wait` và `notify`, hãy để ý vòng `while`:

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

Luồng chạy như sau:

1. Consumer gọi `take()` khi hàng đợi rỗng, nên gọi `wait()`. Nó **nhả monitor** để producer vào được `submit()`.
2. Producer thêm đơn rồi gọi `notifyAll()` để đánh thức những thread đang chờ.
3. Consumer thức dậy, lấy lại monitor, và **kiểm tra lại** `pending.isEmpty()` rồi mới lấy đơn ra.

Trong code thật, hãy dùng `BlockingQueue` của `java.util.concurrent`, với `queue.put(o)` và `queue.take()`. Bạn có cùng hành vi mà không phải tự viết, nên ít lỗi hơn. Nó còn cho phép **giới hạn kích thước** hàng đợi, để producer phải chờ khi consumer xử lý không kịp; ví dụ trên không có giới hạn này.

### 4.6 Đặt tên thread và bắt exception không ai xử lý

Khi tự tạo thread, bạn thường gặp hai phiền toái:

- Thread không đặt tên hiện trong log và thread dump là `Thread-17`, không cho biết nó làm việc gì.
- Exception không được bắt chỉ in ra `System.err`, và có thể không đi vào hệ thống log.

**`ThreadFactory`** là interface mô tả cách tạo thread. Viết một factory dùng chung giải quyết được cả hai:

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

Bốn quyết định trong thiết kế này:

**1. Tên bắt đầu bằng tiền tố theo chức năng** (`inventory-sync-1`, `email-3`), giúp lọc log và đọc thread dump (mục 4.7). Java 21 có sẵn `Thread.ofPlatform().name("inventory-sync-", 1).factory()` để tạo tên đánh số như vậy.

**2. Handler ghi log qua SLF4J** thay vì `System.err`, kèm đầy đủ stack trace. Bạn cũng có thể đặt một handler mặc định cho mọi thread bằng `Thread.setDefaultUncaughtExceptionHandler(...)` ngay khi ứng dụng khởi động.

**3. Chọn daemon hay không phải có chủ đích.** Thread đồng bộ tồn kho cần được dừng êm bằng interrupt (mục 4.4) nên không đặt là daemon. Một thread chỉ thu thập số liệu, mất cũng không sao, thì có thể là daemon.

**4. Dùng cho thread pool**, ví dụ `Executors.newFixedThreadPool(4, new NamedThreadFactory("report"))`, để mọi thread trong pool được đặt tên theo cùng một kiểu. Lưu ý handler chỉ nhận được exception của task nộp bằng `execute()`. Với `submit()`, exception được cất trong `Future` nên handler không được gọi.

### 4.7 Đọc thread dump khi service bị treo

**Thread dump** là bản chụp tại một thời điểm, cho biết mỗi thread đang ở trạng thái nào và đang chạy tới dòng code nào. Tình huống: API đặt hàng của ShopNow bị treo, CPU gần 0%. Bước đầu tiên là lấy thread dump của tiến trình đang chạy:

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

**Nguyên nhân gốc:** code thực hiện I/O trong khi đang giữ khoá `synchronized`.

**Cách sửa gồm hai phần:**

1. Trong khối khoá chỉ chép số liệu ra một bản riêng. Nhả khoá xong mới gửi bản đó đi.
2. Đặt read timeout cho client gửi metrics.

**Mẹo khi chẩn đoán:** lấy hai, ba dump cách nhau vài giây. Thread **bị kẹt** sẽ ở cùng một chỗ trong mọi dump, còn thread chỉ tình cờ đang chờ lúc chụp thì sẽ khác đi.

### 4.8 Test code đa luồng: làm lộ race condition

Một test gọi `onOrderPlaced()` lần lượt 1.000 lần trên một thread sẽ luôn qua, dù code có race condition. Muốn lỗi lộ ra, nhiều thread phải **cùng bắt đầu** và mỗi thread lặp đủ nhiều lần. Để các thread xuất phát cùng lúc, đoạn code dưới đây dùng `CountDownLatch`, hoạt động như một cái cổng: các thread đứng chờ cho tới khi `countDown()` mở cổng. (`awaitQuietly` là method phụ bạn tự viết, gọi `startGate.await()` và xử lý `InterruptedException`.)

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

Với phiên bản lỗi ở mục 4.2, test này thường thất bại vì số đếm bị thiếu. Với phiên bản dùng `synchronized` hoặc `AtomicInteger`, nó luôn qua.

Cần hiểu đúng giới hạn: test qua **không chứng minh** code đúng, vì một race condition có thể hiếm tới mức test không bắt được. Nó là một lớp bảo vệ rẻ. Muốn kiểm tra kỹ hơn, dùng **jcstress** của OpenJDK, công cụ chạy rất nhiều lần các cách xen kẽ và liệt kê những kết quả quan sát được.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều không báo lỗi biên dịch.

### 5.1 Gọi `run()` thay vì `start()`

- **Triệu chứng:** việc tưởng "chạy nền" nhưng request vẫn phải chờ nó.
- **Nguyên nhân:** `run()` chỉ là một lời gọi method bình thường trên thread hiện tại.
- **Cách phát hiện:** in tên thread trong log, hoặc xem thread dump: việc nền đang chạy trên thread `http-nio-...` của request.
- **Cách sửa:** gọi `start()`; tốt hơn nữa là giao cho một thread pool bằng `executor.execute(task)` và xử lý lỗi ngay trong task.

### 5.2 `wait()` trong `if`

- **Triệu chứng:** thỉnh thoảng `take()` trả về `null` hoặc ném `NoSuchElementException`.
- **Nguyên nhân:** thread thức dậy rồi đi tiếp mà không kiểm tra lại điều kiện, trong khi có thể nó tự thức dậy (spurious wakeup), hoặc thread khác đã lấy mất phần tử.
- **Cách phát hiện:** tìm trong code các chỗ gọi `wait()` mà không nằm trong vòng `while`.
- **Cách sửa:** luôn viết `while (!condition) wait();`.

### 5.3 Nuốt `InterruptedException`

- **Triệu chứng:** service không tắt được, thread pool không shutdown xong.
- **Nguyên nhân:** khối `catch (InterruptedException e) {}` làm mất lời yêu cầu dừng.
- **Cách phát hiện:** khi service treo lúc tắt, lấy thread dump để xem thread nào còn chạy; tìm trong code các khối `catch` rỗng.
- **Cách sửa:** ném tiếp exception, hoặc gọi `Thread.currentThread().interrupt()` rồi thoát khỏi công việc.

### 5.4 Tạo thread không giới hạn

- **Triệu chứng:** gặp `OutOfMemoryError: unable to create native thread` khi lượng truy cập tăng.
- **Nguyên nhân:** mỗi request lại `new Thread()`. Mỗi platform thread chiếm một thread của hệ điều hành và một vùng stack (mặc định thường tới 1 MB).
- **Cách phát hiện:** theo dõi số thread đang sống của JVM (metric hoặc thread dump); số này tăng theo lượng truy cập mà không có trần.
- **Cách sửa:** dùng thread pool có giới hạn; hoặc virtual thread (Java 21), kèm cơ chế giới hạn tải tới các hệ thống phía sau.

:::pitfall Daemon thread làm mất việc
JVM thoát mà không chờ daemon thread. Nếu gọi `setDaemon(true)` cho một thread đang ghi dữ liệu (ghi file, gửi sự kiện), việc đang làm dở có thể bị cắt ngang khi ứng dụng tắt.

Chỉ dùng daemon thread cho những việc bỏ dở cũng không gây hại.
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

**Một câu hỏi hay gặp: chờ bằng cách nào?** Cách kém là kiểm tra lặp đi lặp lại, ví dụ `while (!done) Thread.sleep(100);`. Cách này có hai nhược điểm: thread cứ thức dậy vô ích, và có thể phản ứng chậm tới 100 ms sau khi việc đã xong.

Cách tốt là dùng cơ chế chờ được đánh thức đúng lúc, như `join`, `take` hoặc `await`. Thread ngủ cho tới khi sự kiện nó chờ thật sự xảy ra.

## 7. Góc phỏng vấn

Câu Junior hỏi cách tạo thread và vòng đời; câu Middle hỏi phân biệt `sleep`/`wait` và cách dừng thread.

:::interview "start() khác run() thế nào? Thread có những trạng thái nào?"
**`start()` và `run()`:**

- `start()` yêu cầu JVM tạo thread mới, rồi `run()` chạy trên thread đó. Thread gọi `start()` đi tiếp ngay.
- Gọi `run()` trực tiếp chỉ là gọi method trên thread hiện tại.

**Sáu trạng thái:** `NEW`, `RUNNABLE`, `BLOCKED` (chờ monitor), `WAITING` (chờ không giới hạn), `TIMED_WAITING` (chờ có giới hạn), `TERMINATED`.

**Điểm cộng:** liên hệ với việc đọc thread dump, và nhắc rằng thread đang chờ I/O vẫn hiện là `RUNNABLE`.
:::

:::interview "sleep(), wait(), join() khác nhau thế nào? Dừng thread đúng cách ra sao?"
**Ba method chờ:**

- `sleep`: tạm ngừng, **không** nhả monitor.
- `wait`: phải gọi trong `synchronized`, **có** nhả monitor, chờ `notify`, luôn đặt trong `while`.
- `join`: chờ thread khác kết thúc.

**Dừng thread:** dùng `interrupt()`, một cơ chế hợp tác. Method đang chờ ném `InterruptedException` và xoá cờ. Vì vậy code phải kiểm tra cờ, và bật lại cờ khi bắt exception.

**Câu trả lời bị trừ điểm:** đề xuất dùng `Thread.stop()`, hoặc nuốt `InterruptedException`.
:::

## Key takeaways

- Thread dùng chung heap nhưng có stack riêng; chỉ dữ liệu dùng chung trên heap mới gây lỗi đa luồng.
- `start()` tạo thread mới; `run()` gọi trực tiếp chỉ chạy trên thread hiện tại.
- Thread có 6 trạng thái; BLOCKED là chờ monitor, WAITING/TIMED_WAITING là chờ có chủ đích.
- `count++` gồm đọc-cộng-ghi nên mất cập nhật khi xen kẽ; dùng `synchronized` hoặc `AtomicInteger`.
- `wait()` luôn trong `while`, trong `synchronized`; ưu tiên `BlockingQueue`.
- Dừng thread bằng `interrupt()`; không nuốt `InterruptedException`, khôi phục cờ rồi thoát.
