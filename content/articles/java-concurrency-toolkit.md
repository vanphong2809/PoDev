---
id: art-java-concurrency-toolkit
slug: java-concurrency-toolkit
title: "Concurrency toolkit trong Java: thread pool, CompletableFuture và lock"
summary: "Cách ThreadPoolExecutor nhận và từ chối task, vì sao Executors.newCachedThreadPool nguy hiểm, cách ghép CompletableFuture đúng executor, và phòng tránh deadlock với ReentrantLock."
topic: java
subtopic: "Concurrency/JMM"
level: intermediate
readTimeMin: 25
tags: [concurrency, executor, threadpool, completablefuture, deadlock, reentrantlock]
updatedAt: 2026-11-12
relatedQuestions: [q-java-13, q-java-14, q-java-18]
relatedArticles: [java-modern-features, java-memory-model, java-virtual-threads, java-thread-basics]
---

Hầu hết service backend đều chạy song song ở đâu đó: gọi ba service cùng lúc để dựng trang checkout, gửi email nền, xử lý batch. Công cụ của `java.util.concurrent` giúp làm việc này mà không tự tạo `Thread`, nhưng cấu hình sai thread pool hay ghép `CompletableFuture` sai executor là nguyên nhân phổ biến của service treo, hết bộ nhớ hoặc deadlock. Senior cần biết từng tham số làm gì và điều gì xảy ra khi hệ thống quá tải.

## 1. Tổng quan: concurrency toolkit là gì và tại sao cần

Mục này giải thích vì sao không nên tự tạo thread, và bộ công cụ chuẩn của Java gồm những gì.

### 1.1 Vấn đề cần giải quyết

Trang checkout của **ShopNow** cần ba thông tin: giá sau khuyến mãi (pricing service, 120 ms), tồn kho (inventory service, 80 ms) và phí giao hàng (shipping service, 150 ms). Gọi tuần tự mất 350 ms. Gọi song song chỉ mất khoảng 150 ms, bằng lời gọi chậm nhất.

Phiên bản đầu tiên tạo `new Thread()` cho mỗi lời gọi. Ngày flash sale, 3.000 request/giây tạo ra 9.000 thread mỗi giây; service chết với `OutOfMemoryError: unable to create native thread`. Phiên bản thứ hai chuyển sang `Executors.newCachedThreadPool()` và gặp đúng lỗi đó. Phiên bản thứ ba dùng `newFixedThreadPool(50)`: service không chết, nhưng khi shipping service chậm, hàng đợi bên trong phình tới hàng trăm nghìn task, heap đầy và GC chạy liên tục.

Cùng lúc, tính năng chuyển tiền giữa hai ví ShopNow Pay thỉnh thoảng **treo vĩnh viễn** hai request, chỉ khởi động lại mới hết.

### 1.2 Concurrency toolkit là gì

**`java.util.concurrent`** (có từ Java 5) là bộ thư viện chuẩn để chạy việc song song an toàn. Các thành phần chính:

- **Executor / thread pool**: một nhóm thread được tạo sẵn và dùng lại, nhận task từ hàng đợi.
- **Future / CompletableFuture**: đại diện cho kết quả **sẽ có** của một task, cho phép ghép nhiều task với nhau.
- **Lock và synchronizer**: `ReentrantLock`, `Semaphore`, `CountDownLatch` để phối hợp giữa các thread.

Hình dung một bếp nhà hàng: thread pool là đội đầu bếp cố định (không thuê người mới cho mỗi món), hàng đợi là giá treo phiếu order, `CompletableFuture` là phiếu hẹn "món sẽ xong", lock là chiếc chảo duy nhất mà chỉ một người được dùng một lúc. Phép so sánh đúng ở chỗ thuê đầu bếp (tạo thread) đắt và chậm. Nó không thể hiện được việc trong Java, một đầu bếp "đứng chờ" (blocking) vẫn chiếm chỗ.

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

- **Fan-out**: gọi song song nhiều service rồi ghép kết quả (checkout, trang chi tiết sản phẩm).
- **Việc nền**: gửi email, ghi audit log mà không bắt người dùng chờ.
- **Giới hạn tải**: chỉ cho tối đa N tác vụ chạy cùng lúc tới một tài nguyên chậm.
- **Phối hợp**: chờ một nhóm task xong (`CountDownLatch`), bảo vệ dữ liệu chung (`ReentrantLock`).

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

**Mô hình tư duy:** mọi hệ thống song song đều có **giới hạn ở đâu đó**. Thread pool tốt là nơi bạn **chọn** giới hạn đó và **chọn** điều xảy ra khi chạm giới hạn (chờ, từ chối, làm chậm phía gọi). Pool không giới hạn không loại bỏ giới hạn, nó chỉ đẩy giới hạn sang bộ nhớ hoặc hệ điều hành, nơi bạn không kiểm soát được.

## 3. Cơ chế hoạt động

Mục này mô tả ba cơ chế quan trọng nhất: cách pool nhận task, cách `CompletableFuture` chọn thread chạy callback, và cách deadlock hình thành.

### 3.1 ThreadPoolExecutor nhận một task

Khi gọi `executor.execute(task)`, `ThreadPoolExecutor` đi theo thứ tự cố định:

1. Số thread đang chạy **< core size**: tạo thread mới chạy task (kể cả khi có thread khác đang rảnh).
2. Đã đủ core: **đưa task vào hàng đợi**.
3. Hàng đợi **đầy** và số thread **< max size**: tạo thêm thread.
4. Hàng đợi đầy và đã đủ max: gọi **rejection policy**.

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

Điều nhiều người không ngờ: thread vượt core **chỉ được tạo khi hàng đợi đầy**. Với hàng đợi không giới hạn, bước 3 không bao giờ xảy ra và `maximumPoolSize` vô nghĩa. Thread vượt core rảnh quá `keepAliveTime` sẽ bị huỷ.

Hai factory phổ biến của `Executors` minh hoạ hai thái cực nguy hiểm:

| Factory | Core / Max | Hàng đợi | Rủi ro |
|---|---|---|---|
| `newFixedThreadPool(n)` | n / n | `LinkedBlockingQueue` không giới hạn | Hàng đợi phình, hết heap |
| `newCachedThreadPool()` | 0 / `Integer.MAX_VALUE` | `SynchronousQueue` (không chứa gì) | Mỗi task chờ là một thread mới, hết thread |

Bốn rejection policy có sẵn:

| Policy | Hành vi |
|---|---|
| `AbortPolicy` (mặc định) | Ném `RejectedExecutionException` |
| `CallerRunsPolicy` | Thread gọi `execute` tự chạy task, nên tự bị chậm lại (backpressure) |
| `DiscardPolicy` | Bỏ task im lặng |
| `DiscardOldestPolicy` | Bỏ task cũ nhất trong hàng đợi rồi thử lại |

**Mỗi thread trong pool làm gì.** Thread của pool (gọi là *worker*) chạy một vòng lặp: chạy task đầu tiên được giao lúc tạo, rồi lặp lại "lấy task tiếp theo từ hàng đợi, chạy". Khi hàng đợi rỗng:

- Thread **vượt core** chờ tối đa `keepAliveTime`; không có task thì kết thúc.
- Thread **trong core** chờ vô thời hạn (trạng thái `WAITING` trong thread dump, đúng hình ảnh "pool rảnh" ở bài Thread cơ bản), trừ khi bật `allowCoreThreadTimeOut(true)`.

Task ném exception khi chạy bằng `execute` làm worker đó **chết** và pool tạo worker mới thay thế; với `submit`, task được bọc trong `FutureTask` nên exception được cất vào `Future` và worker sống tiếp (bài Xử lý exception, mục 3.1).

**Ba cách dừng pool:**

| Lệnh | Task mới | Task trong hàng đợi | Task đang chạy |
|---|---|---|---|
| `shutdown()` | Bị từ chối | Vẫn được chạy hết | Chạy tiếp |
| `shutdownNow()` | Bị từ chối | Bị lấy ra, trả về cho người gọi dưới dạng danh sách | Bị `interrupt()` |
| `awaitTermination(t)` | (không đổi trạng thái) | | Chờ tối đa `t` cho tới khi pool dừng hẳn |

Pool không được dừng thì thread của nó (không phải daemon) giữ JVM sống: ứng dụng không thoát được sau khi `main` kết thúc. Mục 4.4 có trình tự dừng chuẩn.

### 3.2 CompletableFuture chạy callback trên thread nào

`CompletableFuture.supplyAsync(supplier)` không có tham số executor sẽ chạy trên **`ForkJoinPool.commonPool()`**, pool dùng chung của JVM với số thread bằng số CPU trừ 1. Các callback như `thenApply` thì phức tạp hơn:

1. **Phiên bản không `Async`** (`thenApply`, `thenCombine`): chạy trên thread **hoàn thành bước trước**. Nếu bước trước đã xong lúc bạn gắn callback, nó chạy ngay trên **thread đang gọi**.
2. **Phiên bản `Async` không chỉ executor** (`thenApplyAsync(fn)`): chạy trên common pool.
3. **Phiên bản `Async` có executor** (`thenApplyAsync(fn, executor)`): chạy trên executor bạn chọn.

Hệ quả: một callback nặng gắn bằng `thenApply` sau lời gọi HTTP sẽ chạy trên thread của client HTTP (ví dụ event loop của Netty) và có thể làm nghẽn nó.

Ba cách ghép hay bị nhầm:

| Phương thức | Đầu vào | Dùng khi | Tương tự Stream |
|---|---|---|---|
| `thenApply(fn)` | `T -> U` | Biến đổi kết quả đồng bộ | `map` |
| `thenCompose(fn)` | `T -> CompletableFuture<U>` | Bước sau cũng bất đồng bộ và **phụ thuộc** kết quả bước trước | `flatMap` |
| `thenCombine(other, fn)` | Hai future độc lập | Ghép hai kết quả chạy song song | `zip` |

Dùng `thenApply` với hàm trả về future sẽ cho `CompletableFuture<CompletableFuture<U>>` lồng nhau, dấu hiệu nên dùng `thenCompose`.

Exception trong một bước được **bọc** trong `CompletionException` và lan qua các bước sau cho tới khi gặp `exceptionally`, `handle` hoặc `whenComplete`. `join()` ném `CompletionException` (unchecked), còn `get()` ném `ExecutionException` (checked).

### 3.3 Deadlock hình thành thế nào

Chuyển tiền giữa hai ví cần khoá cả hai ví để trừ bên này, cộng bên kia nhất quán. Hai request chạy cùng lúc:

```text
 Thread 1: chuyển A -> B          Thread 2: chuyển B -> A
 lock(A)  ok                      lock(B)  ok
 lock(B)  ... chờ Thread 2        lock(A)  ... chờ Thread 1
          (treo mãi mãi)                   (treo mãi mãi)
```

Deadlock cần **đủ bốn điều kiện** cùng lúc (điều kiện Coffman):

1. **Mutual exclusion**: tài nguyên chỉ một thread giữ.
2. **Hold and wait**: giữ một khoá trong khi chờ khoá khác.
3. **No preemption**: không ai giật được khoá đang bị giữ.
4. **Circular wait**: các thread chờ nhau thành vòng.

Phá được **một** điều kiện là hết deadlock. Cách thực tế nhất là phá điều kiện 4 bằng **thứ tự khoá cố định**, hoặc phá điều kiện 3 bằng `tryLock` có timeout.

### 3.4 ReentrantLock, Semaphore, CountDownLatch dùng chung một nền

Phần lớn công cụ đồng bộ trong `java.util.concurrent` được xây trên cùng một khung: **`AbstractQueuedSynchronizer`** (AQS). Ý tưởng (rút gọn):

1. Mỗi công cụ có một số nguyên `state` mang ý nghĩa riêng: với `ReentrantLock` là số lần thread chủ đã khoá (0 là tự do); với `Semaphore` là số giấy phép còn lại; với `CountDownLatch` là số đếm còn lại.
2. Lấy (acquire) là thử đổi `state` bằng **CAS** (so sánh-và-đổi nguyên tử của CPU). Thành công thì đi tiếp ngay, không có lời gọi hệ điều hành nào.
3. Thất bại thì thread được xếp vào một **hàng đợi FIFO** và tự `park` (ngủ, trạng thái `WAITING` trong thread dump với dòng `parking to wait for <...> (a java.util.concurrent.locks.ReentrantLock$NonfairSync)`).
4. Nhả (release) đổi `state` rồi đánh thức thread đứng đầu hàng.

Hệ quả cho người dùng:

- **`ReentrantLock` mặc định không công bằng**: một thread vừa tới có thể "chen ngang" lấy khoá ngay lúc nó được nhả, trước cả thread đang chờ ở đầu hàng. Cách này cho thông lượng cao hơn; `new ReentrantLock(true)` (công bằng) chậm hơn đáng kể và chỉ nên dùng khi thật sự cần tránh một thread chờ mãi.
- **So với `synchronized`**, `ReentrantLock` có thêm: `tryLock` có timeout (mục 4.3), `lockInterruptibly` (chờ khoá mà vẫn phản hồi interrupt), nhiều `Condition` trên cùng một khoá. Đổi lại phải tự `unlock()` trong `finally`; quên là khoá bị giữ vĩnh viễn.
- **Các class `Atomic*`** dùng CAS trực tiếp trong vòng lặp "đọc, tính, thử ghi, thất bại thì làm lại", không có hàng đợi. Khi rất nhiều thread cùng cập nhật một biến, vòng lặp thất bại liên tục; `LongAdder` chia giá trị ra nhiều ô để giảm tranh chấp (bài Collections bên trong, mục 4.3).

### 3.5 ForkJoinPool và work-stealing

`ForkJoinPool` (pool của parallel stream và `CompletableFuture` mặc định) tổ chức khác `ThreadPoolExecutor`:

1. Mỗi worker có **hàng đợi riêng** hai đầu (deque), thay vì một hàng đợi chung mà mọi thread tranh nhau.
2. Task con sinh ra khi chia việc được đẩy vào deque của chính worker đó; worker lấy việc từ **đầu gần** (LIFO), tận dụng dữ liệu còn nóng trong cache.
3. Worker hết việc đi **ăn trộm** từ **đầu xa** (FIFO) của deque worker khác, thường lấy được task lớn chưa chia, nên ít phải trộm lại.

Mô hình này tối ưu cho task **tính toán ngắn, không chặn**. Một task chặn (gọi HTTP, chờ database) giữ nguyên một worker; common pool chỉ có số CPU trừ 1 worker, nên vài task chặn là đủ làm toàn bộ parallel stream và `CompletableFuture` mặc định của JVM đứng chờ. Có cơ chế `ForkJoinPool.ManagedBlocker` để báo pool tạm tạo thêm thread bù, nhưng cách đơn giản và đúng là: **I/O chạy trên executor riêng** (mục 4.1), không chạy trên common pool.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba sự cố ở mục 1.1.

### 4.1 Cấu hình thread pool có giới hạn

Đoạn code dưới đây tạo pool cho các lời gọi downstream của checkout. Để ý hàng đợi **có giới hạn**, tên thread rõ ràng và policy `CallerRunsPolicy`.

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

Khi shipping service chậm, pool chạy tối đa 50 thread và giữ tối đa 500 task chờ. Vượt mức đó, thread Tomcat gọi vào phải tự chạy task, nên nhận request mới chậm lại: tải được đẩy ngược về phía trước thay vì làm đầy heap.

Kích thước khởi điểm thường dùng (công thức gợi ý, cần đo lại trên tải thật):

```text
CPU-bound : số thread ≈ số CPU
I/O-bound : số thread ≈ số CPU × (1 + thời gian chờ / thời gian tính)
            ví dụ 4 CPU, chờ 90 ms, tính 10 ms -> 4 × 10 = 40 thread
```

### 4.2 Trang checkout với CompletableFuture

Đoạn code dưới đây gọi song song ba service, ghép kết quả, đặt timeout và có giá trị dự phòng cho phí giao hàng. Mọi bước đều chỉ rõ executor.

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

Kết quả: thời gian xử lý xấp xỉ lời gọi chậm nhất, không quá khoảng 300 ms. Pricing hoặc inventory lỗi thì cả checkout lỗi (không thể bán khi không biết giá), còn shipping lỗi thì dùng phí mặc định. `orTimeout` không dừng task đang chạy, nó chỉ làm future hoàn thành với `TimeoutException`; client HTTP vẫn cần timeout riêng.

Khi bước sau phụ thuộc kết quả bước trước, dùng `thenCompose`:

```java
CompletableFuture<Receipt> payThenNotify(Order order) {
    return paymentClient.chargeAsync(order)                       // CompletableFuture<Payment>
            .thenCompose(payment -> notifyClient.sendAsync(order, payment))  // trả CompletableFuture<Receipt>
            .whenComplete((r, ex) -> { if (ex != null) log.warn("Thanh toán/thông báo lỗi {}", order.id(), ex); });
}
```

### 4.3 Chuyển tiền không deadlock

Phiên bản deadlock: thứ tự khoá phụ thuộc chiều chuyển.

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

Phiên bản đúng: luôn khoá theo thứ tự id tăng dần, bất kể chiều chuyển. Vòng chờ không thể hình thành.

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

Khi không thể sắp thứ tự (khoá lấy động), dùng `tryLock` có timeout để phá điều kiện "no preemption": không lấy được khoá thứ hai thì nhả khoá thứ nhất và thử lại sau.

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

Trong hệ thống thật, số dư ví nằm trong database; khi đó áp dụng cùng nguyên tắc với `SELECT ... FOR UPDATE` theo thứ tự id.

### 4.4 Dừng pool êm khi ứng dụng tắt

Khi pod nhận tín hiệu tắt (rolling deploy), task đang chạy nên được hoàn thành trong một khoảng thời gian giới hạn, không bị cắt ngang và cũng không làm việc tắt treo mãi. Trình tự chuẩn (theo tài liệu của `ExecutorService`):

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

Các điểm quyết định:

1. **Tổng thời gian chờ** phải nhỏ hơn thời gian Kubernetes cho pod tắt (`terminationGracePeriodSeconds`, mặc định 30 giây) trừ đi thời gian các bước tắt khác; nếu không, pod bị giết cứng giữa chừng.
2. **Task trong danh sách `dropped`** không bao giờ chạy. Việc bắt buộc phải xảy ra không nên chỉ nằm trong hàng đợi bộ nhớ (dùng outbox hoặc hàng đợi bền).
3. **Task phải phản hồi interrupt** (bài Thread cơ bản, mục 3.5) thì `shutdownNow` mới có tác dụng.
4. Với Spring, `ThreadPoolTaskExecutor` làm sẵn trình tự này khi bean bị huỷ nếu cấu hình `setWaitForTasksToCompleteOnShutdown(true)` và `setAwaitTerminationSeconds(20)`.

### 4.5 Bulkhead: giới hạn số lời gọi đồng thời tới một dịch vụ

Pool dùng chung cho mọi downstream (mục 4.1) có điểm yếu: khi shipping service chậm, 50 thread đều kẹt chờ shipping, và lời gọi tới pricing (vẫn khoẻ) cũng phải xếp hàng. Giới hạn riêng mỗi dịch vụ một số chỗ bằng `Semaphore`:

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

Các điểm quyết định:

1. **`tryAcquire()` không chờ**: khi dịch vụ đã chậm, xếp hàng chờ chỉ làm tình hình tệ hơn; trả kết quả dự phòng ngay. Với lời gọi bắt buộc (pricing), có thể dùng `tryAcquire(50, MILLISECONDS)` rồi báo lỗi.
2. **15 chỗ cho shipping** trong pool 50 thread: shipping chậm tới đâu cũng chỉ chiếm tối đa 15 thread, phần còn lại phục vụ pricing và inventory.
3. **`release()` trong `finally`**: quên trả là mất dần giấy phép tới khi bulkhead đóng vĩnh viễn.
4. Thư viện Resilience4j cung cấp bulkhead, circuit breaker, retry, timeout dựng sẵn kèm metric; tự viết như trên để hiểu cơ chế, dùng thư viện cho production.

### 4.6 Theo dõi pool bằng metric

Pool đầy hàng đợi hay thread kẹt là nguyên nhân phổ biến của độ trễ cao, nhưng không lộ ra trong metric HTTP thông thường. Micrometer bọc executor để xuất số liệu của nó:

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

- **Triệu chứng:** task nền "không chạy", log không có lỗi.
- **Nguyên nhân:** `submit()` bắt exception và lưu trong `Future`. Không ai gọi `get()` thì exception không bao giờ hiện ra. (`execute()` thì để exception lên uncaught exception handler, in ra log.)
- **Cách sửa:** việc fire-and-forget dùng `execute()`, hoặc bọc task bằng try/catch có log; với `CompletableFuture` luôn có `exceptionally`/`whenComplete`.

### 5.2 Common pool bị chiếm bởi I/O

- **Triệu chứng:** mọi `CompletableFuture` và `parallelStream` trong service cùng chậm.
- **Nguyên nhân:** `supplyAsync` không chỉ executor, task chờ HTTP chiếm hết vài thread của common pool.
- **Cách phát hiện:** thread dump thấy `ForkJoinPool.commonPool-worker-*` đều chờ socket.
- **Cách sửa:** luôn truyền executor riêng cho tác vụ I/O.

### 5.3 Pool lồng nhau gây deadlock

- **Triệu chứng:** pool treo vĩnh viễn, mọi thread ở trạng thái `WAITING` trên `Future.get`.
- **Nguyên nhân:** task trong pool submit task con vào **cùng pool** rồi chờ kết quả. Khi mọi thread đều chờ task con, không còn thread nào chạy task con.
- **Cách sửa:** dùng pool riêng cho task con, hoặc ghép bất đồng bộ (`thenCompose`) thay vì `get()` bên trong task.

### 5.4 Quên `unlock` hoặc gọi code lạ khi giữ khoá

- **Triệu chứng:** các thread khác chờ khoá mãi mãi sau một exception.
- **Nguyên nhân:** `lock()` không đi kèm `unlock()` trong `finally`; hoặc trong lúc giữ khoá lại gọi HTTP, callback, listener (thời gian giữ khoá không kiểm soát, dễ tạo vòng khoá).
- **Cách sửa:** luôn `lock(); try { ... } finally { unlock(); }`; giữ khoá ngắn nhất có thể, không gọi I/O bên trong.

:::pitfall ThreadLocal trong thread pool
Thread của pool được dùng lại. Giá trị `ThreadLocal` (user id, tenant, MDC log) đặt ở task trước vẫn còn khi task sau chạy, gây lộ dữ liệu giữa người dùng. Luôn xoá trong `finally`, hoặc dùng `TaskDecorator` của Spring để sao chép và dọn ngữ cảnh.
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

Thread pool cần được quan sát như một thành phần hạ tầng.

- **Metric**: số thread đang chạy (`getActiveCount`), độ dài hàng đợi (`getQueue().size()`), số task bị từ chối. Micrometer có `ExecutorServiceMetrics` để đăng ký executor và xuất `executor.active`, `executor.queued`, `executor.pool.size`.
- **Đặt tên thread** theo chức năng (`downstream-12`) để thread dump đọc được.
- **Phát hiện deadlock**: `jstack <pid>` in mục `Found one Java-level deadlock` cùng các thread và khoá liên quan; trong code có thể dùng `ThreadMXBean.findDeadlockedThreads()` cho health check.
- **Tắt pool đúng cách**: `shutdown()`, chờ `awaitTermination` có giới hạn, rồi `shutdownNow()`. Từ Java 19, `ExecutorService` là `AutoCloseable`, dùng được với try-with-resources.

## 8. Góc phỏng vấn

Người phỏng vấn thường cho một tình huống quá tải và hỏi pool sẽ hành xử thế nào, rồi hỏi tiếp về `CompletableFuture` và deadlock.

:::interview "Giải thích các tham số của ThreadPoolExecutor. Vì sao không nên dùng Executors.newCachedThreadPool?"
Nêu thứ tự: dưới core thì tạo thread, đủ core thì xếp hàng, hàng đợi đầy thì tạo tới max, quá max thì rejection policy. Chỉ ra max vô nghĩa với hàng đợi không giới hạn. `newFixedThreadPool` có hàng đợi không giới hạn nên hết heap; `newCachedThreadPool` có max vô hạn nên hết thread. Kết luận: tự cấu hình pool với hàng đợi có giới hạn và policy rõ ràng. Bị trừ điểm: nói thread vượt core được tạo ngay khi các thread core bận.
:::

:::interview "Làm sao phòng tránh deadlock?"
Nêu bốn điều kiện Coffman, rồi cách phá: thứ tự khoá cố định (theo id), `tryLock` có timeout, giữ khoá ngắn và không gọi code lạ khi giữ khoá. Cách phát hiện: thread dump. Điểm cộng: liên hệ tới deadlock trong database và khoá theo thứ tự id với `SELECT ... FOR UPDATE`.
:::

## Key takeaways

- `ThreadPoolExecutor`: dưới core tạo thread, rồi xếp hàng, hàng đợi đầy mới tạo tới max, sau đó từ chối.
- Tránh `newFixedThreadPool` và `newCachedThreadPool` trong service; dùng hàng đợi có giới hạn và policy rõ ràng.
- `CompletableFuture` không chỉ executor sẽ chạy trên common pool; luôn truyền executor riêng cho I/O.
- `thenApply` biến đổi kết quả, `thenCompose` nối bước bất đồng bộ phụ thuộc, `thenCombine` ghép hai việc song song.
- Phòng deadlock bằng thứ tự khoá cố định hoặc `tryLock` có timeout; luôn `unlock` trong `finally`.
