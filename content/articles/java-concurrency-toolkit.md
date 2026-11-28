---
id: art-java-concurrency-toolkit
slug: java-concurrency-toolkit
title: "Concurrency toolkit trong Java: thread pool, CompletableFuture và lock"
summary: "Cách ThreadPoolExecutor nhận và từ chối task, vì sao Executors.newCachedThreadPool nguy hiểm, cách ghép CompletableFuture đúng executor, và phòng tránh deadlock với ReentrantLock."
topic: java
subtopic: "Concurrency/JMM"
level: intermediate
readTimeMin: 32
tags: [concurrency, executor, threadpool, completablefuture, deadlock, reentrantlock]
updatedAt: 2026-11-27
relatedQuestions: [q-java-13, q-java-14, q-java-18]
relatedArticles: [java-modern-features, java-memory-model, java-virtual-threads, java-thread-basics, java-lmax-disruptor]
---

Hầu hết service backend đều có chỗ chạy song song: gọi ba service cùng lúc để dựng trang checkout, gửi email ở chế độ nền, xử lý dữ liệu theo lô. Bộ công cụ `java.util.concurrent` giúp làm những việc này mà không phải tự tạo `Thread`. Tuy vậy, cấu hình thread pool sai, hoặc chạy `CompletableFuture` trên sai nhóm thread, có thể khiến service bị treo, hết bộ nhớ hoặc deadlock. Ở mức Senior, bạn cần biết mỗi tham số làm gì và hệ thống hành xử thế nào khi quá tải.

## 1. Tổng quan: concurrency toolkit là gì và tại sao cần

Mục này giải thích vì sao không nên tự tạo thread, và bộ công cụ chuẩn của Java gồm những gì.

### 1.1 Vấn đề cần giải quyết

Trang checkout của **ShopNow** cần ba thông tin, lấy từ ba service khác:

| Thông tin | Service | Thời gian trả lời |
|---|---|---|
| Giá sau khuyến mãi | pricing | 120 ms |
| Tồn kho | inventory | 80 ms |
| Phí giao hàng | shipping | 150 ms |

Gọi lần lượt từng service mất 350 ms. Gọi song song chỉ mất khoảng 150 ms, bằng lời gọi chậm nhất. Đội đã thử ba phiên bản, phiên bản nào cũng có vấn đề:

1. **`new Thread()` cho mỗi lời gọi.** Ngày flash sale có 3.000 request/giây, tức khoảng 9.000 thread mới mỗi giây. Service chết với `OutOfMemoryError: unable to create native thread`.
2. **`Executors.newCachedThreadPool()`.** Gặp đúng lỗi trên.
3. **`newFixedThreadPool(50)`.** Số thread đã có giới hạn. Nhưng khi shipping service chậm lại, hàng đợi bên trong phình lên hàng trăm nghìn task, heap đầy dần và GC chạy liên tục.

Còn một sự cố nữa, không liên quan tới checkout: tính năng chuyển tiền giữa hai ví ShopNow Pay thỉnh thoảng khiến hai request **treo vĩnh viễn**, chỉ khởi động lại service mới hết.

### 1.2 Concurrency toolkit là gì

**`java.util.concurrent`** (từ Java 5) là bộ thư viện chuẩn để chạy việc song song một cách an toàn. Nó có ba nhóm công cụ chính:

| Nhóm | Gồm | Dùng để |
|---|---|---|
| **Executor, thread pool** | `ThreadPoolExecutor`, `ForkJoinPool` | Giữ một nhóm thread dùng đi dùng lại, nhận việc (task) từ hàng đợi |
| **Future** | `Future`, `CompletableFuture` | Đại diện cho kết quả **sẽ có** sau này; ghép nhiều việc với nhau |
| **Lock và công cụ phối hợp** | `ReentrantLock`, `Semaphore`, `CountDownLatch` | Giúp các thread phối hợp với nhau |

**Một hình ảnh để dễ nhớ** là bếp nhà hàng:

| Trong bếp | Trong Java |
|---|---|
| Đội đầu bếp cố định, không thuê người mới cho mỗi món | Thread pool |
| Giá treo các phiếu gọi món đang chờ | Hàng đợi task |
| Phiếu hẹn "món sẽ xong" | `CompletableFuture` |
| Chiếc chảo duy nhất, mỗi lúc chỉ một người dùng | Lock |

Phép so sánh đúng ở chỗ thuê thêm đầu bếp (tạo thread) tốn kém và chậm. Nó chưa thể hiện được một điều: trong Java, một thread đang **đứng chờ** (blocking) vẫn chiếm một chỗ trong pool.

```text
  Request checkout
        |
        v
  CompletableFuture  --- submit --->  ThreadPoolExecutor
   (ghép kết quả)                     +-------------------+
                                      | hàng đợi task     |
                                      | thread 1..N       |
                                      +-------------------+
                                         |   |   |
                                    pricing inventory shipping
```

### 1.3 Dùng để làm gì

- **Fan-out:** gọi nhiều service song song rồi ghép kết quả, như ở trang checkout hay trang chi tiết sản phẩm.
- **Việc nền:** gửi email, ghi log kiểm toán mà người dùng không phải chờ.
- **Giới hạn tải:** chỉ cho tối đa N việc cùng lúc truy cập một tài nguyên chậm.
- **Phối hợp giữa các thread:** chờ một nhóm việc xong (`CountDownLatch`), bảo vệ dữ liệu dùng chung (`ReentrantLock`).

### 1.4 Vì sao chọn (và khi nào không)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `new Thread()` mỗi việc | Đơn giản | Không giới hạn, tạo thread đắt | Gần như không bao giờ trong service |
| `ThreadPoolExecutor` tự cấu hình | Kiểm soát số thread, hàng đợi, xử lý quá tải | Phải chọn tham số | Mặc định cho platform thread |
| `CompletableFuture` + executor riêng | Ghép kết quả, xử lý lỗi, timeout | API lớn, dễ chọn nhầm executor | Fan-out bất đồng bộ |
| Virtual thread (Java 21) | Code tuần tự, không lo số thread | Vẫn phải giới hạn tải tới downstream | Tác vụ I/O trên Java 21+ |

**Khi nào không nên tự dùng toolkit:**

- Trong Spring, việc nền đơn giản có thể dùng `@Async` với một `TaskExecutor` được cấu hình, thay vì tự quản lý vòng đời executor.
- Tác vụ cần bền vững (không mất khi service restart) như gửi email xác nhận đơn: đưa vào message queue (Kafka, RabbitMQ), đừng giữ trong hàng đợi bộ nhớ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Thread cơ bản](java-thread-basics).

- **Mục 2**: thuật ngữ (core size, rejection policy, completion stage...).
- **Mục 3**: `ThreadPoolExecutor` quyết định tạo thread, xếp hàng hay từ chối; `CompletableFuture` chạy callback trên thread nào; deadlock hình thành ra sao.
- **Mục 4**: cấu hình pool, viết trang checkout, chuyển tiền không deadlock.
- **Mục 5–8**: bẫy, lựa chọn, vận hành và phỏng vấn.

Đọc xong, bạn cấu hình được thread pool có giới hạn và hành vi quá tải rõ ràng, ghép `CompletableFuture` có timeout, và viết code khoá không deadlock.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong cơ chế và code.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Core pool size** | Số thread pool giữ thường trực | 20 |
| **Maximum pool size** | Số thread tối đa khi hàng đợi đầy | 50 |
| **Work queue** | Hàng đợi chứa task chờ thread rảnh | `ArrayBlockingQueue(500)` |
| **Bounded / unbounded queue** | Hàng đợi có / không có giới hạn kích thước | `LinkedBlockingQueue()` mặc định gần như vô hạn |
| **Rejection policy** | Cách xử lý task khi pool và hàng đợi đều đầy | `CallerRunsPolicy` |
| **Future** | Kết quả của task chạy bất đồng bộ; `get()` chờ tới khi có | `Future<Price>` |
| **CompletableFuture** | Future có thể ghép chuỗi, kết hợp, xử lý lỗi | `pricing.thenCombine(stock, ...)` |
| **Reentrant** | Thread đang giữ khoá có thể lấy lại khoá đó lần nữa | `synchronized`, `ReentrantLock` |
| **Deadlock** | Hai hay nhiều thread chờ nhau giữ khoá, không ai đi tiếp được | Chuyển tiền A→B và B→A cùng lúc |
| **Backpressure** | Cơ chế làm chậm phía gửi khi phía nhận quá tải | `CallerRunsPolicy` bắt thread gọi tự chạy task |

**Mô hình tư duy:** hệ thống song song nào cũng có **giới hạn ở đâu đó**. Với một thread pool cấu hình tốt, bạn quyết định được hai điều:

1. Giới hạn nằm ở đâu (bao nhiêu thread, hàng đợi dài tối đa bao nhiêu).
2. Chuyện gì xảy ra khi chạm giới hạn: cho chờ, từ chối, hay làm bên gửi chậm lại.

Một pool "không giới hạn" không làm giới hạn biến mất. Nó chỉ đẩy giới hạn xuống bộ nhớ hoặc hệ điều hành, nơi bạn không kiểm soát được hậu quả.

## 3. Cơ chế hoạt động

Mục này mô tả ba cơ chế quan trọng nhất: cách pool nhận task, cách `CompletableFuture` chọn thread chạy callback, và cách deadlock hình thành.

### 3.1 ThreadPoolExecutor nhận một task

Khi bạn gọi `executor.execute(task)`, `ThreadPoolExecutor` xét lần lượt theo một thứ tự cố định:

1. Số thread hiện có **ít hơn core size:** tạo thread mới để chạy task, kể cả khi có thread khác đang rảnh.
2. Đã đủ số core: **đưa task vào hàng đợi**.
3. Hàng đợi **đã đầy** và số thread **ít hơn max size:** tạo thêm thread, và thread mới này chạy ngay task vừa gửi tới.
4. Hàng đợi đầy và số thread đã đạt max: chuyển task cho **rejection policy** (cách xử lý khi quá tải).

```text
 task --> [thread < core?] --có--> tạo thread
              | không
              v
         [queue còn chỗ?] --có--> xếp hàng
              | không
              v
         [thread < max?]  --có--> tạo thêm thread
              | không
              v
         rejection policy
```

**Điểm nhiều người không ngờ:** các thread vượt quá core **chỉ được tạo khi hàng đợi đã đầy**, không phải khi các thread core đều bận. Vì vậy, nếu hàng đợi không có giới hạn thì bước 3 không bao giờ xảy ra, và `maximumPoolSize` không có tác dụng gì. Thread vượt core rảnh quá thời gian `keepAliveTime` sẽ bị huỷ.

#### Hai pool dựng sẵn cần tránh trong service

Class `Executors` có sẵn các method tạo pool. Hai method phổ biến đại diện cho hai kiểu "không giới hạn":

| Method | Core / Max | Hàng đợi | Rủi ro |
|---|---|---|---|
| `newFixedThreadPool(n)` | n / n | `LinkedBlockingQueue` không giới hạn | Hàng đợi phình ra, hết heap |
| `newCachedThreadPool()` | 0 / `Integer.MAX_VALUE` | `SynchronousQueue` (không chứa task nào) | Khi không có thread rảnh thì mỗi task tạo một thread mới, dẫn tới quá nhiều thread |

#### Bốn rejection policy có sẵn

| Policy | Khi quá tải thì |
|---|---|
| `AbortPolicy` (mặc định) | Ném `RejectedExecutionException` |
| `CallerRunsPolicy` | Thread đã gọi `execute` phải tự chạy task, nên nó chậm lại. Tác dụng ép bên gửi chậm lại này gọi là **backpressure** |
| `DiscardPolicy` | Bỏ task mà không báo gì |
| `DiscardOldestPolicy` | Bỏ task đứng đầu hàng đợi (cũ nhất), rồi thử gửi lại task mới |

#### Mỗi thread trong pool làm gì

Thread của pool gọi là **worker**. Mỗi worker chạy một vòng lặp: chạy task được giao lúc mới tạo, sau đó liên tục lấy task tiếp theo trong hàng đợi để chạy. Khi hàng đợi trống, cách chờ khác nhau:

| Loại worker | Khi không có việc |
|---|---|
| Vượt core | Chờ tối đa `keepAliveTime`; vẫn không có task thì kết thúc |
| Trong core | Chờ không giới hạn (thread dump hiện `WAITING`), trừ khi bật `allowCoreThreadTimeOut(true)` |

Exception bên trong task có hậu quả khác nhau tuỳ cách gửi task:

- Gửi bằng `execute`: exception làm worker đó **kết thúc**, pool tạo worker mới thay vào.
- Gửi bằng `submit`: task được bọc trong `FutureTask`, exception được cất vào `Future`, worker vẫn chạy tiếp (bài Xử lý exception, mục 3.1).

#### Ba lệnh liên quan tới dừng pool

| Lệnh | Task mới | Task đang chờ trong hàng đợi | Task đang chạy |
|---|---|---|---|
| `shutdown()` | Bị từ chối | Vẫn được chạy hết | Chạy tiếp |
| `shutdownNow()` | Bị từ chối | Bị lấy ra và trả về thành một danh sách | Bị `interrupt()` |
| `awaitTermination(t)` | Không đổi gì, chỉ **chờ** | | Chờ tối đa thời gian `t` cho tới khi pool dừng hẳn |

Nếu không dừng pool, các thread của nó (mặc định không phải daemon) giữ JVM tiếp tục sống, nên chương trình không thoát dù `main` đã xong. Trình tự dừng chuẩn ở mục 4.4.

### 3.2 CompletableFuture chạy callback trên thread nào

Câu hỏi "đoạn code này chạy trên thread nào" rất quan trọng, vì chọn sai có thể làm nghẽn cả service.

#### Việc đầu tiên

`CompletableFuture.supplyAsync(supplier)` không truyền executor sẽ chạy trên **`ForkJoinPool.commonPool()`**. Đây là pool dùng chung cho cả JVM, số thread mặc định bằng số CPU trừ 1.

#### Các bước nối tiếp (callback)

Mỗi method nối tiếp như `thenApply` có ba biến thể:

| Biến thể | Ví dụ | Callback chạy ở đâu |
|---|---|---|
| Không có `Async` | `thenApply(fn)`, `thenCombine(...)` | Trên thread **vừa hoàn thành bước trước**. Nếu bước trước đã xong lúc bạn gắn callback, nó chạy ngay trên **thread đang gắn** |
| `Async`, không truyền executor | `thenApplyAsync(fn)` | Trên common pool |
| `Async`, có truyền executor | `thenApplyAsync(fn, executor)` | Trên executor bạn chọn |

Hệ quả từ dòng đầu: nếu gắn một callback nặng bằng `thenApply` sau một lời gọi HTTP bất đồng bộ, callback có thể chạy trên thread của thư viện HTTP (ví dụ **event loop** của Netty, một thread nhỏ chuyên phục vụ nhiều kết nối). Callback chậm sẽ làm nghẽn thread đó.

#### Ba cách ghép hay bị nhầm

| Method | Hàm bạn đưa vào | Dùng khi | Giống thao tác nào của Stream |
|---|---|---|---|
| `thenApply(fn)` | `T -> U` | Biến đổi kết quả, làm ngay tại chỗ | `map` |
| `thenCompose(fn)` | `T -> CompletableFuture<U>` | Bước sau cũng bất đồng bộ và **cần** kết quả của bước trước | `flatMap` |
| `thenCombine(other, fn)` | Nhận kết quả của hai future độc lập | Ghép hai việc chạy song song | Gần giống `zip` ở thư viện khác |

Dấu hiệu dùng nhầm: nếu hàm đưa vào `thenApply` lại trả về một future, bạn nhận kiểu lồng nhau `CompletableFuture<CompletableFuture<U>>`. Khi đó hãy đổi sang `thenCompose`.

#### Exception đi qua chuỗi thế nào

Exception ở một bước làm các bước phụ thuộc phía sau bị bỏ qua, cho tới khi gặp `exceptionally`, `handle` hoặc `whenComplete`. Trên đường đi, nó thường được **bọc** trong `CompletionException`. Hai method lấy kết quả ném hai kiểu khác nhau:

| Method | Ném ra khi lỗi |
|---|---|
| `join()` | `CompletionException` (unchecked) |
| `get()` | `ExecutionException` (checked) |

### 3.3 Deadlock hình thành thế nào

**Deadlock** là tình trạng các thread chờ lẫn nhau nên không thread nào đi tiếp được. Đây là sự cố chuyển tiền ở mục 1.1.

Để chuyển tiền giữa hai ví một cách nhất quán, code phải khoá **cả hai ví** rồi mới trừ bên này, cộng bên kia. Giả sử có hai request chạy cùng lúc, chuyển ngược chiều nhau:

```text
 Thread 1: chuyển A -> B          Thread 2: chuyển B -> A
 lock(A)  ok                      lock(B)  ok
 lock(B)  ... chờ Thread 2        lock(A)  ... chờ Thread 1
          (treo mãi mãi)                   (treo mãi mãi)
```

Thread 1 giữ A và chờ B. Thread 2 giữ B và chờ A. Cả hai đều không nhả khoá mình đang giữ.

Deadlock chỉ xảy ra khi **cả bốn điều kiện** sau cùng đúng (gọi là điều kiện Coffman):

| Điều kiện | Nghĩa là | Trong ví dụ |
|---|---|---|
| 1. **Mutual exclusion** | Tài nguyên mỗi lúc chỉ một thread giữ | Khoá của ví |
| 2. **Hold and wait** | Vừa giữ một khoá vừa chờ khoá khác | Giữ A, chờ B |
| 3. **No preemption** | Không ai lấy lại được khoá đang bị giữ | Không ai buộc Thread 1 nhả A |
| 4. **Circular wait** | Các thread chờ nhau thành một vòng | 1 chờ 2, 2 chờ 1 |

Chỉ cần phá **một** điều kiện là không còn deadlock. Hai cách thực tế nhất:

- phá điều kiện 4: mọi thread khoá theo **cùng một thứ tự cố định**;
- phá điều kiện 3 (hoặc 2): dùng `tryLock` có thời gian chờ tối đa, không lấy được thì tự nhả khoá đang giữ.

### 3.4 ReentrantLock, Semaphore, CountDownLatch dùng chung một nền

Nhiều công cụ phối hợp trong `java.util.concurrent` được xây trên cùng một khung có tên **`AbstractQueuedSynchronizer`** (viết tắt AQS). Hiểu khung này, bạn hiểu được cả nhóm công cụ.

#### Cách AQS hoạt động (rút gọn)

1. Mỗi công cụ có một số nguyên `state`, mang ý nghĩa riêng:

| Công cụ | `state` là |
|---|---|
| `ReentrantLock` | Số lần thread đang giữ đã khoá (0 nghĩa là khoá đang rảnh) |
| `Semaphore` | Số giấy phép còn lại |
| `CountDownLatch` | Số đếm còn lại |

2. Muốn lấy khoá hoặc giấy phép, thread thử đổi `state` bằng **CAS** (thao tác so-sánh-rồi-đổi nguyên tử của CPU). Thành công thì đi tiếp ngay, không cần nhờ tới hệ điều hành.
3. Thất bại thì thread vào một **hàng đợi** theo thứ tự tới trước, rồi tự ngủ (`park`). Trong thread dump, nó hiện là `WAITING` kèm dòng `parking to wait for <...> (a java.util.concurrent.locks.ReentrantLock$NonfairSync)`.
4. Khi nhả, công cụ cập nhật `state` rồi đánh thức thread đứng đầu hàng đợi.

#### Điều này ảnh hưởng gì tới người dùng

**`ReentrantLock` mặc định là không công bằng.** Một thread vừa tới có thể "chen ngang" và lấy được khoá đúng lúc khoá vừa nhả, trước cả thread đã chờ lâu ở đầu hàng. Đổi lại, hệ thống xử lý được nhiều việc hơn. Chế độ công bằng, `new ReentrantLock(true)`, chậm hơn đáng kể; chỉ dùng khi thật sự cần bảo đảm không thread nào phải chờ quá lâu.

**So với `synchronized`, `ReentrantLock` có thêm:**

- `tryLock` có thời gian chờ tối đa (mục 4.3);
- `lockInterruptibly`: đang chờ khoá mà vẫn phản ứng được với interrupt;
- nhiều `Condition` (nhiều "phòng chờ" riêng) trên cùng một khoá.

Cái giá là bạn phải tự gọi `unlock()` trong `finally`. Quên gọi thì khoá bị giữ mãi.

**Các class `Atomic*`** không dùng hàng đợi. Chúng dùng CAS trong một vòng lặp: đọc giá trị, tính giá trị mới, thử ghi, thất bại thì làm lại. Khi rất nhiều thread cùng cập nhật một biến, việc thử ghi thất bại liên tục. Với bộ đếm, `LongAdder` giảm tranh chấp bằng cách chia giá trị ra nhiều ô (bài Collections bên trong, mục 4.3).

### 3.5 ForkJoinPool và work-stealing

`ForkJoinPool` là pool mà parallel stream và `CompletableFuture` dùng mặc định. Nó tổ chức công việc khác `ThreadPoolExecutor`:

1. Thay vì một hàng đợi chung cho mọi thread tranh nhau, **mỗi worker có một hàng đợi riêng** lấy được ở cả hai đầu (deque).
2. Khi một việc lớn được chia nhỏ, các phần con được đưa vào deque của chính worker đó. Worker lấy việc ở **đầu mới nhất**, nên dữ liệu thường còn nằm sẵn trong cache của CPU.
3. Worker hết việc sẽ đi **lấy trộm** việc ở **đầu cũ nhất** trong deque của worker khác. Cách này gọi là **work-stealing**. Việc ở đầu cũ thường là phần lớn chưa được chia, nên không phải trộm nhiều lần.

Mô hình này được tối ưu cho các việc **tính toán ngắn, không phải chờ**.

**Vì sao không chạy I/O trên common pool.** Một việc phải chờ (gọi HTTP, chờ database) chiếm giữ nguyên một worker trong suốt thời gian chờ. Common pool lại chỉ có số worker bằng số CPU trừ 1. Vì vậy chỉ vài việc đang chờ cũng đủ làm chậm mọi parallel stream và `CompletableFuture` mặc định trong cả JVM.

JDK có cơ chế `ForkJoinPool.ManagedBlocker` để báo cho pool tạm tạo thêm thread bù vào. Nhưng cách đơn giản và đúng là **chạy I/O trên một executor riêng** (mục 4.1), không dùng common pool.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba sự cố ở mục 1.1.

### 4.1 Cấu hình thread pool có giới hạn

Đoạn code dưới đây tạo một pool dành cho các lời gọi từ checkout tới các service phía sau (gọi là **downstream**). Hãy để ý ba thứ: hàng đợi **có giới hạn**, tên thread dễ nhận ra, và policy `CallerRunsPolicy`.

```java
@Bean(destroyMethod = "shutdown")
ThreadPoolExecutor downstreamExecutor() {
    var counter = new AtomicInteger();
    return new ThreadPoolExecutor(
            20,                                   // core
            50,                                   // max, dùng khi hàng đợi đầy
            60, TimeUnit.SECONDS,                 // thread vượt core rảnh 60 s thì huỷ
            new ArrayBlockingQueue<>(500),        // hàng đợi có giới hạn
            r -> new Thread(r, "downstream-" + counter.incrementAndGet()),
            new ThreadPoolExecutor.CallerRunsPolicy());   // quá tải: thread gọi tự chạy
}
```

Hãy xem điều gì xảy ra khi shipping service chậm lại:

1. 20 thread core bận hết, task mới vào hàng đợi.
2. Hàng đợi đủ 500 task, pool mới tạo thêm thread, tối đa tới 50.
3. Vẫn quá tải thì thread của Tomcat (bên gửi) phải tự chạy task. Khi đang bận chạy, nó không nhận thêm request mới.

Nhờ vậy, tải bị đẩy ngược về phía trước, thay vì dồn lại làm đầy heap. Lưu ý rằng 500 task chờ cũng là 500 lời gọi bị trễ; với API cần trả lời nhanh, hàng đợi ngắn hơn có thể hợp hơn.

Để chọn số thread ban đầu, người ta hay dùng công thức gợi ý dưới đây. Con số tính ra chỉ là điểm xuất phát, cần đo lại với tải thật:

```text
CPU-bound : số thread ≈ số CPU
I/O-bound : số thread ≈ số CPU × (1 + thời gian chờ / thời gian tính)
            ví dụ 4 CPU, chờ 90 ms, tính 10 ms -> 4 × 10 = 40 thread
```

### 4.2 Trang checkout với CompletableFuture

Đây là lời giải cho trang checkout. Đoạn code làm bốn việc: gọi ba service song song; ghép kết quả; đặt thời gian chờ tối đa cho từng lời gọi; và dùng phí giao hàng mặc định khi shipping gặp sự cố. Mọi `supplyAsync` đều truyền executor riêng.

```java
CheckoutView checkout(Cart cart) {
    var priceF = CompletableFuture
            .supplyAsync(() -> pricingClient.quote(cart), downstreamExecutor)
            .orTimeout(300, TimeUnit.MILLISECONDS);               // Java 9+

    var stockF = CompletableFuture
            .supplyAsync(() -> inventoryClient.check(cart), downstreamExecutor)
            .orTimeout(300, TimeUnit.MILLISECONDS);

    var shippingF = CompletableFuture
            .supplyAsync(() -> shippingClient.fee(cart.address()), downstreamExecutor)
            .completeOnTimeout(ShippingFee.DEFAULT, 300, TimeUnit.MILLISECONDS)
            .exceptionally(ex -> ShippingFee.DEFAULT);           // lỗi thì dùng phí mặc định

    return priceF
            .thenCombine(stockF, PriceAndStock::new)
            .thenCombine(shippingF, CheckoutView::of)
            .join();                                             // ném CompletionException nếu lỗi
}
```

**Khi pool còn chỗ**, thời gian xử lý xấp xỉ bằng lời gọi chậm nhất, và bị chặn ở khoảng 300 ms.

Ba service được đối xử khác nhau khi lỗi, theo ý nghĩa nghiệp vụ:

| Service lỗi | Kết quả |
|---|---|
| pricing hoặc inventory | Cả checkout báo lỗi, vì không thể bán khi chưa biết giá hay còn hàng không |
| shipping | Dùng phí mặc định, checkout vẫn tiếp tục |

Có hai điều dễ hiểu sai:

- **`orTimeout` không dừng task đang chạy.** Nó chỉ làm future kết thúc bằng `TimeoutException`, còn thread vẫn tiếp tục chờ. Vì vậy client HTTP vẫn phải có timeout riêng.
- **`CallerRunsPolicy` làm yếu timeout khi quá tải.** Lúc pool và hàng đợi đầy, `supplyAsync` chạy task ngay trên thread đang gọi. Task chạy xong thì dòng `orTimeout` mới được thực hiện, nên giới hạn 300 ms không còn tác dụng. Với đường xử lý cần giữ đúng thời hạn, cân nhắc `AbortPolicy` và xử lý `RejectedExecutionException`.

Ví dụ trên ghép các việc **độc lập** với nhau. Khi bước sau **cần kết quả** của bước trước, ví dụ phải thanh toán xong rồi mới gửi thông báo, dùng `thenCompose`:

```java
CompletableFuture<Receipt> payThenNotify(Order order) {
    return paymentClient.chargeAsync(order)                       // CompletableFuture<Payment>
            .thenCompose(payment -> notifyClient.sendAsync(order, payment))  // trả CompletableFuture<Receipt>
            .whenComplete((r, ex) -> { if (ex != null) log.warn("Thanh toán/thông báo lỗi {}", order.id(), ex); });
}
```

### 4.3 Chuyển tiền không deadlock

Đoạn này sửa sự cố chuyển tiền. Phiên bản gây deadlock khoá `from` trước rồi tới `to`, nên **thứ tự khoá phụ thuộc vào chiều chuyển tiền**:

```java
void transfer(Wallet from, Wallet to, long amount) {
    synchronized (from) {
        synchronized (to) {                 // A->B khoá A rồi B; B->A khoá B rồi A
            from.debit(amount);
            to.credit(amount);
        }
    }
}
```

**Cách 1: khoá theo thứ tự cố định.** Phiên bản dưới luôn khoá ví có id nhỏ trước, bất kể tiền chuyển theo chiều nào. Khi mọi thread khoá cùng một thứ tự, không thể hình thành vòng chờ.

```java
void transfer(Wallet from, Wallet to, long amount) {
    Wallet first  = from.id() < to.id() ? from : to;
    Wallet second = from.id() < to.id() ? to : from;
    first.lock().lock();
    try {
        second.lock().lock();
        try {
            from.debit(amount);
            to.credit(amount);
        } finally { second.lock().unlock(); }
    } finally { first.lock().unlock(); }
}
```

Chú ý: thứ tự **khoá** đi theo id (`first`, `second`), còn thao tác **tiền** vẫn theo chiều chuyển (`from`, `to`). Code này giả định hai ví khác nhau; trường hợp chuyển cho chính mình nên bị từ chối từ trước.

**Cách 2: `tryLock` có thời gian chờ.** Dùng khi không sắp được thứ tự, ví dụ các khoá được lấy dần theo dữ liệu. Nếu không lấy được khoá thứ hai, thread **nhả luôn khoá thứ nhất** và để thử lại sau. Nhờ vậy nó không giữ một khoá mà chờ mãi khoá kia. (`tryLock` có thời gian chờ ném `InterruptedException`, nên method chứa đoạn này phải khai báo hoặc xử lý.)

```java
if (first.lock().tryLock(100, TimeUnit.MILLISECONDS)) {
    try {
        if (second.lock().tryLock(100, TimeUnit.MILLISECONDS)) {
            try { from.debit(amount); to.credit(amount); return; }
            finally { second.lock().unlock(); }
        }
    } finally { first.lock().unlock(); }
}
throw new TransferBusyException(from.id(), to.id());   // để tầng trên retry có backoff
```

Khi nhận `TransferBusyException`, tầng trên nên thử lại sau một khoảng chờ tăng dần và hơi ngẫu nhiên (backoff), để hai bên không va nhau lần nữa.

**Trong hệ thống thật**, số dư ví nằm trong database, và khoá trong Java chỉ có tác dụng trong một tiến trình. Khi đó áp dụng cùng nguyên tắc cho khoá dòng của database: dùng `SELECT ... FOR UPDATE` theo thứ tự id.

### 4.4 Dừng pool êm khi ứng dụng tắt

Khi triển khai bản mới, pod cũ nhận tín hiệu yêu cầu tắt. Lúc đó cần đạt hai điều: task đang chạy có cơ hội làm xong, không bị cắt ngang; và việc tắt không bị treo mãi. Trình tự dưới đây dựa theo ví dụ trong tài liệu của `ExecutorService`: trước hết dừng nhẹ nhàng, chờ có giới hạn, và chỉ khi hết thời gian mới dừng mạnh tay.

```java
void shutdownGracefully(ExecutorService pool, Duration timeout) {
    pool.shutdown();                                         // không nhận task mới, chạy hết hàng đợi
    try {
        if (!pool.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            List<Runnable> dropped = pool.shutdownNow();     // interrupt task đang chạy
            log.warn("Pool không dừng kịp, bỏ {} task chưa chạy", dropped.size());
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                log.error("Pool vẫn còn thread sau shutdownNow: có task không phản hồi interrupt");
            }
        }
    } catch (InterruptedException e) {
        pool.shutdownNow();
        Thread.currentThread().interrupt();                  // giữ tín hiệu cho code phía trên
    }
}
```

Bốn điểm quyết định:

**1. Tổng thời gian chờ phải đủ ngắn.** Kubernetes chỉ cho pod một khoảng thời gian để tắt (`terminationGracePeriodSeconds`, mặc định 30 giây). Thời gian chờ pool cộng với các bước tắt khác phải nằm trong khoảng đó, nếu không pod bị giết giữa chừng.

**2. Task trong danh sách `dropped` sẽ không bao giờ chạy.** Việc bắt buộc phải xảy ra không nên chỉ nằm trong hàng đợi trong bộ nhớ; hãy dùng mẫu outbox hoặc một hàng đợi bền.

**3. Task phải phản ứng với interrupt** thì `shutdownNow` mới có tác dụng (bài Thread cơ bản, mục 3.5).

**4. Với Spring,** cấu hình `ThreadPoolTaskExecutor` bằng `setWaitForTasksToCompleteOnShutdown(true)` và `setAwaitTerminationSeconds(20)`. Khi bean bị huỷ, nó gọi `shutdown()` rồi chờ tối đa 20 giây. Nó **không** tự gọi `shutdownNow()` khi hết thời gian chờ như đoạn code ở trên.

### 4.5 Bulkhead: giới hạn số lời gọi đồng thời tới một dịch vụ

Pool dùng chung ở mục 4.1 có một điểm yếu. Khi shipping service chậm, cả 50 thread có thể đều kẹt chờ shipping. Lúc đó lời gọi tới pricing, dù pricing vẫn khoẻ, cũng phải xếp hàng chờ.

Mẫu **bulkhead** (vách ngăn, như các khoang kín của tàu thuỷ) giải quyết bằng cách giới hạn riêng số lời gọi đồng thời cho mỗi dịch vụ. Cài đặt đơn giản bằng `Semaphore`, một bộ đếm giấy phép:

```java
public final class Bulkhead {
    private final Semaphore permits;
    private final String name;

    public Bulkhead(String name, int maxConcurrent) {
        this.name = name;
        this.permits = new Semaphore(maxConcurrent);
    }

    public <T> T call(Supplier<T> action, Supplier<T> fallback) {
        if (!permits.tryAcquire()) {                       // không chờ: hết chỗ thì dùng dự phòng ngay
            return fallback.get();
        }
        try {
            return action.get();
        } finally {
            permits.release();                            // luôn trả giấy phép, kể cả khi lỗi
        }
    }
}

Bulkhead shippingBulkhead = new Bulkhead("shipping", 15);
ShippingFee fee = shippingBulkhead.call(() -> shippingClient.fee(address), () -> ShippingFee.DEFAULT);
```

Bốn điểm quyết định:

**1. `tryAcquire()` không chờ.** Khi dịch vụ đã chậm, xếp hàng chờ chỉ làm tình hình tệ hơn, nên trả kết quả dự phòng ngay. Với lời gọi không có phương án dự phòng, như pricing, có thể chờ một chút bằng `tryAcquire(50, MILLISECONDS)` rồi báo lỗi.

**2. Chọn số chỗ để chừa phần cho dịch vụ khác.** Shipping được 15 chỗ. Dù shipping chậm tới đâu, tối đa chỉ 15 lời gọi cùng đang chờ nó. Cần nhớ bulkhead giới hạn số lời gọi **đang chạy**; nó không chia sẵn thread trong pool, và task vẫn phải được pool nhận trước.

**3. Luôn `release()` trong `finally`.** Nếu quên trả, giấy phép mất dần cho tới khi không còn chỗ nào nữa.

**4. Trên production, dùng thư viện.** Resilience4j có sẵn bulkhead, circuit breaker, retry, timeout kèm metric. Đoạn code tự viết ở trên dùng để hiểu cơ chế.

### 4.6 Theo dõi pool bằng metric

Hàng đợi đầy hoặc thread bị kẹt thường làm API chậm đi, nhưng các số đo HTTP thông thường không chỉ ra được nguyên nhân đó. Thư viện đo lường **Micrometer** có thể bọc quanh executor để xuất số liệu của nó:

```java
@Bean(destroyMethod = "shutdown")
ExecutorService downstreamExecutor(MeterRegistry registry) {
    ThreadPoolExecutor pool = /* cấu hình như mục 4.1 */;
    return ExecutorServiceMetrics.monitor(registry, pool, "downstream");
}
```

Các metric cần đặt cảnh báo:

| Metric | Ý nghĩa | Cảnh báo khi |
|---|---|---|
| `executor.queued` | Số task đang chờ trong hàng đợi | Tăng đều, gần sức chứa (500) |
| `executor.active` | Số thread đang chạy task | Bằng max (50) kéo dài |
| `executor.pool.size` | Số thread hiện có | Dao động mạnh: `keepAliveTime` quá ngắn |
| `executor` (timer) | Thời gian chạy mỗi task | p99 tăng: downstream chậm |
| `executor.idle` (timer) | Thời gian task chờ trong hàng đợi | p99 lớn: pool thiếu thread |

Đặt các metric này cạnh độ trễ của API checkout trên cùng một dashboard: khi checkout chậm mà `executor.queued` tăng vọt, nguyên nhân nằm ở pool và downstream, không phải ở database hay CPU của service.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm service treo hoặc mất dữ liệu mà không có lỗi rõ ràng.

### 5.1 Exception biến mất trong `submit`

- **Triệu chứng:** một task nền "không chạy", mà log không có lỗi nào.
- **Nguyên nhân:** `submit()` bắt exception và cất vào `Future`. Nếu không ai gọi `get()`, exception không bao giờ lộ ra. (Còn với `execute()`, exception đi tới uncaught exception handler và được in ra.)
- **Cách phát hiện:** tìm các lời gọi `submit` mà kết quả `Future` trả về bị bỏ đi.
- **Cách sửa:** với việc gửi đi rồi không cần kết quả, dùng `execute()`, hoặc bọc task trong `try`/`catch` có ghi log. Với `CompletableFuture`, luôn gắn `exceptionally` hoặc `whenComplete`.

### 5.2 Common pool bị chiếm bởi I/O

- **Triệu chứng:** mọi `CompletableFuture` và `parallelStream` trong service cùng chậm lại.
- **Nguyên nhân:** gọi `supplyAsync` không truyền executor cho việc gọi HTTP. Vài task đang chờ đã chiếm hết số thread ít ỏi của common pool.
- **Cách phát hiện:** trong thread dump, các thread `ForkJoinPool.commonPool-worker-*` đều đang chờ đọc socket.
- **Cách sửa:** việc có I/O luôn chạy trên executor riêng, truyền vào một cách tường minh.

### 5.3 Pool lồng nhau gây deadlock

- **Triệu chứng:** pool treo vĩnh viễn, mọi thread của nó ở trạng thái `WAITING` trong `Future.get`.
- **Nguyên nhân:** một task trong pool gửi task con vào **chính pool đó**, rồi đứng chờ kết quả. Khi mọi thread đều đang chờ như vậy, không còn thread nào để chạy các task con, nên không ai xong được.
- **Cách phát hiện:** thread dump cho thấy mọi worker đều dừng ở lời gọi `get()` hoặc `join()`.
- **Cách sửa:** dùng một pool riêng cho task con; hoặc ghép bất đồng bộ bằng `thenCompose` thay vì gọi `get()` bên trong task.

### 5.4 Quên `unlock` hoặc gọi code lạ khi giữ khoá

- **Triệu chứng:** sau một exception, các thread khác chờ khoá mãi mãi; hoặc nhiều thread chờ lâu ở cùng một khoá.
- **Nguyên nhân:** có hai khả năng. Một là `lock()` không đi kèm `unlock()` trong `finally`. Hai là trong lúc giữ khoá, code gọi HTTP, callback hay listener của nơi khác. Khi đó bạn không biết sẽ giữ khoá bao lâu, và dễ tạo thành vòng chờ.
- **Cách phát hiện:** thread dump cho thấy thread nào đang giữ khoá và đang làm gì.
- **Cách sửa:** luôn viết theo dạng `lock(); try { ... } finally { unlock(); }`. Giữ khoá càng ngắn càng tốt, và không gọi I/O trong khi giữ khoá.

:::pitfall ThreadLocal trong thread pool
Thread trong pool được dùng lại cho nhiều task. Giá trị **`ThreadLocal`** (biến riêng của từng thread, thường chứa user id, tenant, ngữ cảnh log MDC) do task trước đặt vẫn còn khi task sau chạy. Hậu quả là dữ liệu của người dùng này có thể lộ sang người dùng khác.

Luôn xoá giá trị trong `finally`, hoặc dùng `TaskDecorator` của Spring để sao chép ngữ cảnh sang task rồi dọn đi sau khi chạy xong.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn rejection policy:**

| Tình huống | Policy |
|---|---|
| Request người dùng, muốn hệ thống tự chậm lại thay vì mất việc | `CallerRunsPolicy` |
| Muốn lỗi rõ ràng để trả HTTP 503 | `AbortPolicy` + bắt `RejectedExecutionException` |
| Dữ liệu không quan trọng (metric phụ, log debug) | `DiscardPolicy` / `DiscardOldestPolicy` |

**`synchronized` hay `ReentrantLock`:**

| | `synchronized` | `ReentrantLock` |
|---|---|---|
| Cú pháp | Gọn, tự nhả khoá | Phải `unlock` trong `finally` |
| Chờ có timeout (`tryLock`) | Không | Có |
| Chờ có thể bị ngắt | Không | `lockInterruptibly` |
| Công bằng (fair) | Không | Tuỳ chọn |
| Nhiều điều kiện chờ | Một (`wait`/`notify`) | Nhiều `Condition` |
| Virtual thread JDK 21–23 | Có thể gây pinning khi block bên trong | Không pinning |

Hiệu năng hai loại tương đương trong đa số trường hợp; chọn `ReentrantLock` khi cần các tính năng ở bảng trên.

**Thread pool hay virtual thread:** với Java 21+ và tác vụ chủ yếu chờ I/O, virtual thread cho code đơn giản hơn; thread pool vẫn hợp cho tác vụ CPU-bound và khi cần hàng đợi có giới hạn. Dù chọn gì, vẫn phải giới hạn số lời gọi đồng thời tới downstream (ví dụ bằng `Semaphore`).

## 7. Vận hành production

Hãy theo dõi thread pool giống như theo dõi một thành phần hạ tầng.

**Số liệu cần theo dõi:**

| Số liệu | Lấy trực tiếp bằng | Tên metric của Micrometer |
|---|---|---|
| Số thread đang chạy task | `getActiveCount()` | `executor.active` |
| Độ dài hàng đợi | `getQueue().size()` | `executor.queued` |
| Số thread hiện có | `getPoolSize()` | `executor.pool.size` |
| Số task bị từ chối | Tự đếm trong rejection handler | Tự đăng ký một counter |

`ExecutorServiceMetrics` của Micrometer (mục 4.6) đăng ký executor và xuất các metric ở cột cuối.

**Đặt tên thread theo chức năng** (`downstream-12`), để đọc thread dump là biết thread thuộc phần nào.

**Phát hiện deadlock:**

- `jstack <pid>` in ra mục `Found one Java-level deadlock`, kèm các thread và khoá liên quan.
- Trong code, `ThreadMXBean.findDeadlockedThreads()` có thể dùng làm kiểm tra sức khoẻ của service.

**Tắt pool đúng cách:** gọi `shutdown()`, chờ bằng `awaitTermination` có giới hạn, hết thời gian mới gọi `shutdownNow()` (mục 4.4). Từ Java 19, `ExecutorService` là `AutoCloseable` nên dùng được với try-with-resources. Lưu ý `close()` chờ cho tới khi mọi task xong, không có thời hạn.

## 8. Góc phỏng vấn

Người phỏng vấn thường cho một tình huống quá tải và hỏi pool sẽ hành xử thế nào, rồi hỏi tiếp về `CompletableFuture` và deadlock.

:::interview "Giải thích các tham số của ThreadPoolExecutor. Vì sao không nên dùng Executors.newCachedThreadPool?"
**Thứ tự nhận task:**

1. Chưa đủ core thì tạo thread.
2. Đủ core thì xếp vào hàng đợi.
3. Hàng đợi đầy thì tạo thêm thread, tối đa tới max.
4. Đã đạt max thì áp dụng rejection policy.

**Hệ quả cần chỉ ra:** với hàng đợi không giới hạn, `maximumPoolSize` không có tác dụng.

**Hai pool cần tránh:** `newFixedThreadPool` có hàng đợi không giới hạn nên có thể hết heap; `newCachedThreadPool` có max gần như vô hạn nên có thể tạo quá nhiều thread.

**Kết luận:** tự cấu hình pool với hàng đợi có giới hạn và rejection policy rõ ràng.

**Câu trả lời bị trừ điểm:** nói thread vượt core được tạo ngay khi các thread core đang bận.
:::

:::interview "Làm sao phòng tránh deadlock?"
**Nêu bốn điều kiện Coffman**, rồi các cách phá:

- khoá theo thứ tự cố định, ví dụ theo id;
- dùng `tryLock` có thời gian chờ tối đa;
- giữ khoá thật ngắn, không gọi code của nơi khác khi đang giữ khoá.

**Cách phát hiện:** đọc thread dump.

**Điểm cộng:** liên hệ với deadlock trong database, và cách khoá dòng theo thứ tự id bằng `SELECT ... FOR UPDATE`.
:::

## Key takeaways

- `ThreadPoolExecutor`: dưới core tạo thread, rồi xếp hàng, hàng đợi đầy mới tạo tới max, sau đó từ chối.
- Tránh `newFixedThreadPool` và `newCachedThreadPool` trong service; dùng hàng đợi có giới hạn và policy rõ ràng.
- `CompletableFuture` không chỉ executor sẽ chạy trên common pool; luôn truyền executor riêng cho I/O.
- `thenApply` biến đổi kết quả, `thenCompose` nối bước bất đồng bộ phụ thuộc, `thenCombine` ghép hai việc song song.
- Phòng deadlock bằng thứ tự khoá cố định hoặc `tryLock` có timeout; luôn `unlock` trong `finally`.
