---
id: art-java-concurrency-toolkit
slug: java-concurrency-toolkit
title: "Concurrency toolkit trong Java: thread pool, CompletableFuture và lock"
summary: "Cách dùng java.util.concurrent thực chiến trong Spring Boot: thiết kế ThreadPoolExecutor có backpressure, ghép CompletableFuture đúng executor có timeout/fallback, phòng tránh deadlock bằng thứ tự khoá hoặc tryLock và checklist review PR."
topic: java
subtopic: "Concurrency/JMM"
level: intermediate
readTimeMin: 24
tags: [concurrency, executor, threadpool, completablefuture, deadlock, reentrantlock]
updatedAt: 2026-12-12
relatedQuestions: [q-java-13, q-java-14, q-java-18]
relatedArticles: [java-modern-features, java-memory-model, java-virtual-threads, java-thread-basics, java-lmax-disruptor]
---

Gọi ba microservice cùng lúc để dựng trang checkout, chạy tác vụ nền hay khoá hai ví tiền khi chuyển khoản đều là bài toán hàng ngày của backend Java. Bộ `java.util.concurrent` cho sẵn gần như mọi viên gạch bạn cần, nhưng chỉ cần chọn nhầm một factory của `Executors`, quên truyền executor vào `CompletableFuture.supplyAsync`, hay khoá sai thứ tự hai object, service của bạn sẽ âm thầm cạn heap, treo thread pool hoặc deadlock ngay giữa giờ cao điểm. Bài này đi trực diện từ các đoạn code gây sự cố thật sang thiết kế an toàn, có kiểm soát quá tải và kiểm chứng được bằng unit test.

*(Đã rành 4 bước nhận task của `ThreadPoolExecutor`? Bạn có thể lướt nhanh Mục 1–2 để xem sơ đồ backpressure, rồi tập trung vào Mục 3–5 về `CompletableFuture`, `ReentrantLock`/AQS và các bẫy hay gặp trên production.)*

## 1. Bài toán thực tế và bản chất của Concurrency Toolkit

### 1.1 Nỗi đau trong codebase thực tế

Trang checkout của **ShopNow** cần gọi 3 downstream service: **pricing** (120 ms), **inventory** (80 ms) và **shipping** (150 ms). Gọi tuần tự tốn 350 ms; gọi song song chỉ còn ~150 ms. Nhưng khi đưa lên tải flash sale (3.000 request/giây), các đoạn code tưởng rất "gọn" dưới đây liên tiếp làm sập service:

```java
// TRƯỚC: 3 quả bom hẹn giờ rất hay gặp trong codebase Java/Spring
@Service
public class CheckoutAndWalletService {
    // Bom 1: max = Integer.MAX_VALUE -> flash sale sinh hàng nghìn thread -> OOM native thread
    private final ExecutorService pool = Executors.newCachedThreadPool();

    public CheckoutView checkout(Cart cart) {
        // Bom 2: thiếu executor -> chạy trên ForkJoinPool.commonPool(), làm nghẽn cả JVM!
        var priceF = CompletableFuture.supplyAsync(() -> pricingClient.quote(cart));
        var shipF  = CompletableFuture.supplyAsync(() -> shippingClient.fee(cart.address()));
        return priceF.thenCombine(shipF, CheckoutView::of).join(); // không có timeout/fallback
    }

    // Bom 3: khoá theo thứ tự tham số -> A->B và B->A chạy cùng lúc gây deadlock vĩnh viễn
    public void transfer(Wallet from, Wallet to, long amount) {
        synchronized (from) {
            synchronized (to) {
                from.debit(amount);
                to.credit(amount);
            }
        }
    }
}
```

Khi đổi `newCachedThreadPool()` sang `newFixedThreadPool(50)` để chặn nổ thread, đội lại gặp quả bom khác: lúc `shipping` chậm, hàng đợi không giới hạn bên trong `newFixedThreadPool` phình lên hàng trăm nghìn task khiến Heap đầy cứng và GC dừng liên tục.

### 1.2 Bản chất và mô hình tư duy

**`java.util.concurrent`** (từ Java 5) cung cấp ba nhóm công cụ chính: **Executor / Thread Pool** (`ThreadPoolExecutor`, `ForkJoinPool`), **Future / Composition** (`Future`, `CompletableFuture`), và **Lock / Phối hợp** (`ReentrantLock`, `Semaphore`, `CountDownLatch`).

```text
  Request checkout
        |
        v
  CompletableFuture  --- submit --->  ThreadPoolExecutor (có giới hạn)
  (ghép + timeout)                    +-------------------------------+
                                      | Bounded Queue (ArrayBlocking) |
                                      | Worker threads: core .. max   |
                                      +-------------------------------+
                                          |           |           |
                                       pricing    inventory    shipping
```

**Mô hình tư duy quan trọng nhất:** mọi hệ thống song song đều có **giới hạn ở đâu đó**. Một pool "không giới hạn" không xoá được nút cổ chai — nó chỉ đẩy điểm gãy xuống RAM (OOM Heap) hoặc hệ điều hành (`unable to create native thread`). Cấu hình concurrency đúng nghĩa là chủ động quyết định: **(1) giới hạn nằm ở đâu** (bao nhiêu thread, queue dài bao nhiêu) và **(2) hành xử thế nào khi chạm trần** (trả lỗi 503, fallback, hay tạo **backpressure** ép bên gửi chậm lại).

## 2. `ThreadPoolExecutor`: từ pool không giới hạn tới backpressure rõ ràng

### 2.1 Cơ chế nhận task 4 bước và vì sao `Executors.*` nguy hiểm

Khi nhận task qua `execute(Runnable)`, **`ThreadPoolExecutor`** kiểm tra theo đúng thứ tự cố định:

1. Số worker `< corePoolSize` → **tạo thread mới** chạy ngay (kể cả khi đã có worker khác rảnh).
2. Đã đủ `corePoolSize` → **đưa task vào `workQueue`**.
3. `workQueue` **đã đầy** và số worker `< maximumPoolSize` → **tạo thêm thread** tới mức max (thread vượt core rảnh quá `keepAliveTime` sẽ bị huỷ; thread core chờ mãi ở trạng thái `WAITING` trừ khi gọi `allowCoreThreadTimeOut(true)`).
4. `workQueue` đầy và đã đạt `maximumPoolSize` → giao cho **`RejectedExecutionHandler`** (rejection policy).

Điểm cực hay bị hiểu sai: **thread vượt core chỉ sinh ra sau khi hàng đợi đầy**. Nếu bạn dùng `LinkedBlockingQueue` không giới hạn, `maximumPoolSize` trở thành vô nghĩa. Đó là lý do hai factory quen thuộc của `Executors` rất nguy hiểm trên production:

| Factory `Executors` | Core / Max | Work Queue | Rủi ro trên production |
|---|---|---|---|
| `newFixedThreadPool(n)` | `n` / `n` | `LinkedBlockingQueue` (vô hạn) | Downstream chậm → queue phình trăm nghìn task → OOM Heap |
| `newCachedThreadPool()` | `0` / `Integer.MAX_VALUE` | `SynchronousQueue` (0 sức chứa) | Tải tăng → tạo thread không trần → `unable to create native thread` |
| `newSingleThreadExecutor()` | `1` / `1` | `LinkedBlockingQueue` (vô hạn) | Tương tự `newFixedThreadPool`, dồn queue gây hết heap |

Bốn **rejection policy** dựng sẵn của `ThreadPoolExecutor`:
- `AbortPolicy` (mặc định): ném `RejectedExecutionException` (dễ map sang HTTP 503).
- `CallerRunsPolicy`: bắt chính thread gọi `execute()` phải tự chạy task → tạo **backpressure** tự nhiên làm chậm bên gửi (như thread Tomcat ngừng nhận request mới).
- `DiscardPolicy` / `DiscardOldestPolicy`: lặng lẽ bỏ task mới hoặc bỏ task cũ nhất trong queue (chỉ hợp cho metric/log không quan trọng).

Sơ đồ dưới đây theo dõi chính xác tình huống phỏng vấn kinh điển — pool có `core = 10, max = 50, queue = 100` nhận dồn dập 200 task chậm:

```flow
title: ThreadPoolExecutor (core=10, max=50, queue=100) nhận 200 task chậm
actors: Caller (Tomcat), ThreadPoolExecutor, Bounded Queue (100), Rejection Handler
Caller (Tomcat) -> ThreadPoolExecutor: gửi task 1..10 | Số worker < core (10): tạo 10 core thread chạy ngay.
Caller (Tomcat) -> Bounded Queue (100): gửi task 11..110 | Đủ core: xếp 100 task vào queue (chưa tạo thêm thread).
note ThreadPoolExecutor: Queue đã đầy (100/100)! Lúc này mới mở rộng quá core
Caller (Tomcat) -> ThreadPoolExecutor: gửi task 111..150 | Queue đầy và worker < max: tạo thêm 40 thread (tổng 50).
Caller (Tomcat) -> Rejection Handler: gửi task 151..200 | Queue đầy và đạt max (50): kích hoạt rejection policy.
Rejection Handler -x Caller (Tomcat): AbortPolicy -> RejectedExecutionException | Hoặc CallerRunsPolicy ép Tomcat tự chạy (backpressure).
```

### 2.2 Refactor: tự cấu hình pool, Bulkhead, graceful shutdown và unit test

Thay vì dùng `Executors.*`, khai báo tường minh `ThreadPoolExecutor` với `ArrayBlockingQueue` có trần, đặt tên thread rõ ràng và gắn **Micrometer** (`ExecutorServiceMetrics`) để giám sát:

```java
@Bean
ExecutorService downstreamExecutor(MeterRegistry registry) {
    var seq = new AtomicInteger();
    var pool = new ThreadPoolExecutor(
            20,                                      // corePoolSize
            50,                                      // maximumPoolSize (mở khi queue đầy)
            60, TimeUnit.SECONDS,                    // keepAliveTime cho thread vượt core
            new ArrayBlockingQueue<>(500),           // queue có giới hạn
            r -> new Thread(r, "downstream-" + seq.incrementAndGet()),
            new ThreadPoolExecutor.CallerRunsPolicy());
    return ExecutorServiceMetrics.monitor(registry, pool, "downstream");
}
```

Công thức ước lượng kích thước pool khởi điểm (luôn đo và tinh chỉnh lại dưới tải thật):

```text
CPU-bound : số thread ≈ số CPU
I/O-bound : số thread ≈ số CPU × (1 + thời gian chờ / thời gian tính)
            VD: 4 CPU, chờ I/O 90 ms, tính 10 ms -> ~40 thread
```

**Chống lây lan sự cố giữa các downstream bằng Bulkhead (`Semaphore`):** nếu `shipping` treo, cả 50 thread của `downstreamExecutor` có thể bị hút sạch vào shipping làm `pricing` (vẫn khoẻ) phải đứng chờ theo. Mẫu **Bulkhead** giới hạn số lời gọi đồng thời cho riêng từng dịch vụ (trên production nên dùng Resilience4j; đoạn dưới minh hoạ cơ chế lõi bằng `Semaphore`):

```java
public final class Bulkhead {
    private final Semaphore permits;

    public Bulkhead(int maxConcurrent) {
        this.permits = new Semaphore(maxConcurrent);
    }

    public <T> T call(Supplier<T> action, Supplier<T> fallback) {
        if (!permits.tryAcquire()) return fallback.get(); // quá tải -> fallback ngay
        try {
            return action.get();
        } finally {
            permits.release(); // luôn trả giấy phép kể cả khi action ném lỗi
        }
    }
}
```

**Tắt pool êm khi deploy (Graceful Shutdown):** phân biệt 3 lệnh `shutdown()` (ngừng nhận mới, chạy nốt queue), `shutdownNow()` (trả danh sách task chưa chạy và `interrupt()` task đang chạy), và `awaitTermination(t)` (chỉ chờ). (Từ Java 19, `ExecutorService` là `AutoCloseable`, nhưng `close()` chờ vô hạn nên ở production vẫn cần timeout khớp với `terminationGracePeriodSeconds` của Kubernetes):

```java
void shutdownGracefully(ExecutorService pool, Duration timeout) {
    pool.shutdown();
    try {
        if (!pool.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            List<Runnable> dropped = pool.shutdownNow();
            log.warn("Pool dừng quá hạn, bỏ {} task chưa chạy", dropped.size());
            if (!pool.awaitTermination(5, TimeUnit.SECONDS)) {
                log.error("Vẫn còn worker chưa thoát: kiểm tra task nuốt interrupt");
            }
        }
    } catch (InterruptedException e) {
        pool.shutdownNow();
        Thread.currentThread().interrupt();
    }
}
```

*(Trong Spring, với `ThreadPoolTaskExecutor`, bật `setWaitForTasksToCompleteOnShutdown(true)` và `setAwaitTerminationSeconds(20)` — nhớ rằng Spring sẽ chờ hết 20 giây chứ không tự gọi `shutdownNow()`.)*

Unit test kiểm chứng trực tiếp hành vi core → queue → max → reject (dùng `AbortPolicy` để dễ assert):

```java
@Test
void rejectsWhenQueueAndMaxPoolAreFull() {
    var gate = new CountDownLatch(1);
    var pool = new ThreadPoolExecutor(1, 2, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.AbortPolicy());
    try {
        // Task 1: core thread; Task 2: vào queue; Task 3: mở rộng lên max (2)
        for (int i = 0; i < 3; i++) pool.execute(() -> awaitUninterruptibly(gate));
        // Task 4: queue đầy + đã đạt max -> phải bị từ chối ngay
        assertThatThrownBy(() -> pool.execute(() -> {}))
                .isInstanceOf(RejectedExecutionException.class);
    } finally {
        gate.countDown();
        pool.shutdownNow();
    }
}
```

## 3. `CompletableFuture`: fan-out checkout, chọn đúng executor và xử lý lỗi

### 3.1 `ForkJoinPool.commonPool()`, cách chọn thread callback và `thenApply` vs `thenCompose`

Gọi `CompletableFuture.supplyAsync(fn)` **không truyền executor** sẽ chạy trên **`ForkJoinPool.commonPool()`** — pool dùng chung toàn JVM (cùng với `parallelStream()`), kích thước mặc định bằng **số CPU trừ 1**. `ForkJoinPool` được tối ưu cho tác vụ CPU chia để trị nhờ **work-stealing** (mỗi worker có deque riêng; hết việc thì lấy trộm việc cũ nhất của worker khác). Nếu bạn ném các lời gọi HTTP blocking vào common pool, chỉ vài request chậm sẽ chiếm sạch worker và làm đóng băng toàn bộ `parallelStream` và `CompletableFuture` mặc định của cả ứng dụng.

Cũng phải để ý **ba biến thể callback**:
- `thenApply(fn)` (không hậu tố `Async`): chạy trên thread vừa hoàn thành bước trước (hoặc ngay trên thread gọi nếu bước trước đã xong). **Cẩn thận:** nếu gắn callback nặng sau một HTTP client Netty bất đồng bộ, bạn sẽ chạy code blocking ngay trên **event loop** của Netty!
- `thenApplyAsync(fn)`: chuyển sang `ForkJoinPool.commonPool()`.
- `thenApplyAsync(fn, executor)`: chạy tường minh trên executor bạn chỉ định.

Ba phép ghép hay bị dùng nhầm nhất:

| Method | Đầu vào lambda | Giống Stream | Dùng khi |
|---|---|---|---|
| `thenApply(fn)` | `T -> U` | `map` | Biến đổi kết quả đồng bộ |
| `thenCompose(fn)` | `T -> CompletableFuture<U>` | `flatMap` | Bước sau cũng bất đồng bộ và **phụ thuộc** kết quả bước trước |
| `thenCombine(other, fn)` | `(T, U) -> R` | `zip` | Ghép 2 future chạy **song song độc lập** |

*(Dấu hiệu dùng nhầm: nếu `thenApply` trả ra `CompletableFuture<CompletableFuture<U>>`, hãy đổi sang `thenCompose`. Khi chờ nhiều future, `CompletableFuture.allOf(...)` trả `CompletableFuture<Void>`, sau đó gọi `join()` lấy kết quả từng future.)*

Về xử lý lỗi: exception được bọc trong **`CompletionException`** khi gọi `join()` (unchecked) và **`ExecutionException`** khi gọi `get()` (checked). Dùng `exceptionally` để trả giá trị thay thế khi lỗi, `handle((val, ex) -> ...)` để xử lý cả thành công lẫn lỗi, và `whenComplete` để ghi log/metric mà không đổi kết quả.

Sơ đồ dưới đây thể hiện luồng checkout fan-out song song trên `downstreamExecutor` với nhánh fallback khi `shipping` gặp sự cố:

```flow
title: CompletableFuture checkout fan-out với timeout và fallback
actors: Request thread, downstreamExecutor, Pricing & Inventory, Shipping
Request thread -> downstreamExecutor: supplyAsync(pricing) + supplyAsync(inventory) | Gửi song song trên executor I/O riêng, kèm orTimeout(300ms).
Request thread -> downstreamExecutor: supplyAsync(shipping) | Kèm completeOnTimeout(DEFAULT, 300ms) + exceptionally.
downstreamExecutor -> Pricing & Inventory: quote(cart) & check(cart) | Hai lời gọi chạy đồng thời.
downstreamExecutor -> Shipping: fee(address)
Pricing & Inventory --> downstreamExecutor: Price (120ms) & Stock (80ms)
Shipping -x downstreamExecutor: lỗi 503 hoặc vượt 300ms | exceptionally / completeOnTimeout chặn lỗi lan ra ngoài.
downstreamExecutor --> Request thread: thenCombine -> CheckoutView (dùng phí mặc định) | Tổng thời gian ~120ms (hoặc trần 300ms), checkout không bị vỡ.
```

### 3.2 Refactor trang checkout, chuỗi `thenCompose` và unit test fallback

Đoạn code dưới đây sửa sạch lỗi ở Mục 1.1: mọi tác vụ I/O truyền tường minh `downstreamExecutor`, đặt timeout từng nhánh, và phân biệt lỗi nghiêm trọng (`pricing`/`inventory` làm hỏng checkout) với lỗi có thể hạ cấp (`shipping` dùng phí mặc định):

```java
CheckoutView checkout(Cart cart) {
    var priceF = CompletableFuture
            .supplyAsync(() -> pricingClient.quote(cart), downstreamExecutor)
            .orTimeout(300, TimeUnit.MILLISECONDS); // Java 9+

    var stockF = CompletableFuture
            .supplyAsync(() -> inventoryClient.check(cart), downstreamExecutor)
            .orTimeout(300, TimeUnit.MILLISECONDS);

    var shippingF = CompletableFuture
            .supplyAsync(() -> shippingClient.fee(cart.address()), downstreamExecutor)
            .completeOnTimeout(ShippingFee.DEFAULT, 300, TimeUnit.MILLISECONDS)
            .exceptionally(ex -> ShippingFee.DEFAULT);

    return priceF
            .thenCombine(stockF, PriceAndStock::new)
            .thenCombine(shippingF, CheckoutView::of)
            .join();
}

// Bước sau phụ thuộc kết quả bước trước -> bắt buộc dùng thenCompose (flatMap)
CompletableFuture<Receipt> payThenNotify(Order order) {
    return paymentClient.chargeAsync(order)
            .thenCompose(payment -> notifyClient.sendAsync(order, payment))
            .whenComplete((r, ex) -> {
                if (ex != null) log.warn("Thanh toán/thông báo lỗi đơn {}", order.id(), ex);
            });
}
```

Ba điểm production phải nhớ kỹ:
- **`orTimeout()` và `cancel(true)` đều KHÔNG ngắt lời gọi HTTP đang chạy:** `orTimeout` chỉ hoàn thành future bằng `TimeoutException`, còn `CompletableFuture.cancel(true)` bỏ qua cờ `mayInterruptIfRunning` (khác với `FutureTask`). Do đó **client HTTP bắt buộc phải có connect/read timeout riêng**, nếu không thread worker vẫn kẹt mãi.
- **`CallerRunsPolicy` làm yếu `orTimeout` lúc quá tải:** khi pool và queue đều đầy, `supplyAsync` bị chạy đồng bộ trên chính thread gọi trước khi kịp gắn `.orTimeout(...)`. Nếu endpoint đòi hỏi SLA thời hạn cứng, dùng `AbortPolicy` và bắt `RejectedExecutionException` để trả 503 ngay.

Unit test ngắn kiểm chứng nhánh fallback khi `shipping` lỗi mà checkout vẫn trả kết quả hợp lệ:

```java
@Test
void checkoutUsesDefaultShippingWhenShippingServiceFails() {
    when(pricingClient.quote(any())).thenReturn(Money.vnd(200_000));
    when(inventoryClient.check(any())).thenReturn(StockStatus.IN_STOCK);
    when(shippingClient.fee(any())).thenThrow(new RuntimeException("503"));

    CheckoutView view = service.checkout(sampleCart());

    assertThat(view.shippingFee()).isEqualTo(ShippingFee.DEFAULT);
    assertThat(view.price()).isEqualTo(Money.vnd(200_000));
}
```

## 4. Deadlock, `ReentrantLock` và nền tảng AQS

### 4.1 Bốn điều kiện Coffman và cơ chế AQS bên dưới `ReentrantLock`

Hàm `transfer(from, to)` ở Mục 1.1 gây **deadlock** khi Thread 1 chuyển A → B (giữ khoá A, chờ B) cùng lúc Thread 2 chuyển B → A (giữ khoá B, chờ A). Deadlock chỉ xuất hiện khi **cả 4 điều kiện Coffman** cùng thoả:

1. **Mutual exclusion:** tài nguyên mỗi lúc chỉ một thread giữ.
2. **Hold and wait:** vừa giữ khoá này vừa chờ khoá kia.
3. **No preemption:** không ai giật được khoá đang bị giữ.
4. **Circular wait:** các thread chờ nhau tạo thành vòng khép kín.

*(Phân biệt nhanh: **livelock** là hai thread liên tục nhường nhau nên trạng thái thay đổi liên tục nhưng không bên nào tiến triển; **starvation** là một thread bị bỏ đói mãi không lấy được khoá vì các thread khác chen ngang.)*

Hiểu **`AbstractQueuedSynchronizer` (AQS)** sẽ giúp bạn hiểu chung cả `ReentrantLock`, `Semaphore` và `CountDownLatch`: mọi công cụ này đều giữ một số nguyên `state` (số lần khoá với `ReentrantLock`, số giấy phép với `Semaphore`, số đếm ngược với `CountDownLatch`), thử đổi `state` bằng **CAS** trước (nhanh, không nhờ OS); thất bại mới xếp vào hàng đợi FIFO và ngủ bằng `LockSupport.park()` (hiện `WAITING` trong thread dump). Mặc định `ReentrantLock` là **non-fair** (thread mới đến có thể chen lấy khoá vừa nhả) để đạt throughput cao hơn; chế độ **`new ReentrantLock(true)` (fair)** giảm starvation nhưng throughput kém hơn rõ rệt do tăng context switch.

### 4.2 Refactor: phá vòng chờ bằng thứ tự khoá cố định hoặc `tryLock(timeout)`

Chỉ cần phá **một** điều kiện Coffman là triệt tiêu deadlock.

**Cách 1 — Khoá theo thứ tự ID cố định (phá Circular Wait):** luôn khoá ví có `id` nhỏ hơn trước bất kể chiều chuyển tiền (nhớ từ chối trước trường hợp `from.id() == to.id()`):

```java
void transferOrdered(Wallet from, Wallet to, long amount) {
    if (from.id() == to.id()) throw new IllegalArgumentException("Cùng một ví");
    Wallet first  = from.id() < to.id() ? from : to;
    Wallet second = from.id() < to.id() ? to : from;

    first.lock().lock();
    try {
        second.lock().lock();
        try {
            from.debit(amount); // nghiệp vụ vẫn theo chiều from -> to
            to.credit(amount);
        } finally {
            second.lock().unlock();
        }
    } finally {
        first.lock().unlock();
    }
}
```

**Cách 2 — `tryLock` có timeout (phá Hold & Wait / No Preemption):** dùng khi không thể sắp xếp thứ tự khoá trước. Không lấy được khoá thứ hai thì **nhả ngay khoá thứ nhất** rồi báo tầng trên retry kèm backoff ngẫu nhiên (tránh livelock):

```java
void transferWithTimeout(Wallet from, Wallet to, long amount) throws InterruptedException {
    if (from.lock().tryLock(100, TimeUnit.MILLISECONDS)) {
        try {
            if (to.lock().tryLock(100, TimeUnit.MILLISECONDS)) {
                try {
                    from.debit(amount);
                    to.credit(amount);
                    return;
                } finally {
                    to.lock().unlock();
                }
            }
        } finally {
            from.lock().unlock();
        }
    }
    throw new TransferBusyException(from.id(), to.id()); // tầng trên retry có jitter
}
```

**Liên hệ với Database thực tế:** khoá Java chỉ có hiệu lực trong một JVM. Khi số dư ví nằm ở PostgreSQL/MySQL, áp dụng đúng nguyên tắc thứ tự cố định ở tầng SQL: `SELECT ... FROM wallets WHERE id IN (?, ?) ORDER BY id FOR UPDATE`. Để phát hiện deadlock trong JVM, chạy `jcmd <pid> Thread.print` (hoặc `jstack <pid>`) sẽ thấy mục `Found one Java-level deadlock`, hoặc tích hợp `ThreadMXBean.findDeadlockedThreads()` vào health check.

## 5. Bẫy thường gặp và lỗi dùng sai

### 5.1 Exception biến mất hoàn toàn trong `submit()`

- **Triệu chứng:** Tác vụ nền đột nhiên không chạy xong nhưng log ứng dụng hoàn toàn không ghi nhận lỗi nào.
- **Nguyên nhân:** `executor.submit()` bọc task trong `FutureTask` và cất exception bên trong `Future`; nếu không ai gọi `future.get()`, lỗi bị nuốt sạch (khác với `execute()`, nơi exception đi ra `UncaughtExceptionHandler` và worker chết được thay mới).
- **Cách phát hiện:** Rà code tìm mọi lời gọi `executor.submit(...)` bỏ qua giá trị trả về, hoặc chuỗi `CompletableFuture` thiếu `whenComplete`/`exceptionally`.
- **Cách sửa:** Với fire-and-forget, dùng `execute()` kèm `try/catch` log lỗi, hoặc gắn `whenComplete` vào cuối mọi `CompletableFuture`.

### 5.2 Common pool bị nghẽn vì tác vụ I/O

- **Triệu chứng:** Nhiều chức năng không liên quan dùng `CompletableFuture` và `parallelStream()` đồng loạt chậm lại.
- **Nguyên nhân:** Gọi `supplyAsync(fn)` không truyền executor cho tác vụ gọi HTTP/DB; chỉ cần số lời gọi chậm bằng `CPU - 1` là common pool cạn kiệt.
- **Cách phát hiện:** Chụp thread dump thấy các thread `ForkJoinPool.commonPool-worker-*` đứng chờ đọc socket (`SocketInputStream.read`).
- **Cách sửa:** Luôn truyền tường minh `Executor` riêng cho mọi lời gọi `supplyAsync`/`thenApplyAsync` có đụng I/O.

### 5.3 Thread starvation deadlock vì nộp task con vào chính pool hiện tại

- **Triệu chứng:** Toàn bộ thread pool treo cứng mãi mãi, mọi worker đều ở trạng thái `WAITING` tại `Future.get()` hoặc `CompletableFuture.join()`.
- **Nguyên nhân:** Task cha đang chạy trên `poolA` nộp task con vào **chính `poolA`** rồi chặn chờ kết quả; khi tất cả worker của `poolA` đều đang chờ task con nằm trong queue, không còn worker nào rảnh để chạy task con.
- **Cách phát hiện:** Thread dump cho thấy 100% worker của cùng một pool đang dừng ở `get()`/`join()` trong khi `executor.queued > 0`.
- **Cách sửa:** Tách pool riêng cho tác vụ con, hoặc ghép non-blocking bằng `thenCompose` thay vì gọi `get()`/`join()` bên trong worker.

### 5.4 Quên `unlock()` hoặc giữ khoá trong lúc gọi I/O / callback

- **Triệu chứng:** Sau một exception, hàng loạt thread khác đứng chờ khoá vĩnh viễn; hoặc độ trễ tăng dựng đứng mỗi khi downstream chậm.
- **Nguyên nhân:** Không đặt `lock.unlock()` trong `finally`, hoặc gọi HTTP/DB/listener bên ngoài trong vùng giữ khoá (làm thời gian giữ khoá kéo dài không kiểm soát và dễ tạo vòng chờ ẩn).
- **Cách phát hiện:** Thread dump chỉ rõ thread nào đang giữ lock và đang dừng ở dòng code gọi mạng; static analysis (SonarQube/SpotBugs) bắt lỗi thiếu `unlock()` trong `finally`.
- **Cách sửa:** Tuân thủ cứng mẫu `lock(); try { ... } finally { unlock(); }`, giữ critical section cực ngắn trong bộ nhớ và tuyệt đối không gọi I/O khi giữ khoá.

:::pitfall Rò rỉ `ThreadLocal` / MDC giữa các request trong Thread Pool
Worker trong thread pool được tái sử dụng liên tục cho hàng nghìn task. Nếu task trước ghi `userId`, `tenantId` hay log MDC vào `ThreadLocal` mà quên dọn, task của người dùng tiếp theo chạy trên cùng worker sẽ đọc nhầm dữ liệu đó. Luôn gọi `ThreadLocal.remove()` trong `finally`, hoặc cấu hình **`TaskDecorator`** của Spring trên `ThreadPoolTaskExecutor` để tự sao chép và dọn ngữ cảnh cho mỗi task.
:::

## 6. Trade-off và khi nào không dùng

**So sánh `synchronized` và `ReentrantLock`:**

| Tiêu chí | `synchronized` | `ReentrantLock` |
|---|---|---|
| Cú pháp & an toàn | Gọn, JVM tự nhả khoá khi lỗi | Phải tự `unlock()` trong `finally` |
| Chờ có timeout (`tryLock`) | Không | **Có** |
| Chờ phản ứng với `interrupt` | Không (`BLOCKED` phớt lờ interrupt) | **Có** (`lockInterruptibly`) |
| Chế độ công bằng (`fair`) | Không | Tuỳ chọn (nhưng throughput thấp hơn) |
| Nhiều điều kiện chờ | Chỉ 1 (`wait`/`notify`) | Nhiều `Condition` tách biệt |
| Virtual thread JDK 21–23 | Có thể gây **pinning** khi block I/O bên trong | Không pinning *(JDK 24 JEP 491 đã gỡ phần lớn pinning cho `synchronized`)* |

**Khi nào KHÔNG nên tự dựng `ThreadPoolExecutor` / `CompletableFuture`:**
- **Dịch vụ chạy Java 21+ chủ yếu I/O-bound:** **Virtual Thread** (`newVirtualThreadPerTaskExecutor`) cho code đồng bộ dễ đọc, stack trace sạch hơn hẳn chuỗi `CompletableFuture` dài — nhưng vẫn bắt buộc giới hạn đồng thời xuống downstream bằng `Semaphore` / Bulkhead (xem [Virtual Threads](java-virtual-threads)).
- **Tác vụ nền trong Spring không cần tùy biến phức tạp:** dùng `@Async` gắn với bean `ThreadPoolTaskExecutor` đã cấu hình sẵn để Spring quản lý vòng đời và `TaskDecorator`.
- **Công việc bắt buộc hoàn thành không được mất khi pod restart** (gửi email đơn hàng, đồng bộ kế toán): đưa vào **Kafka/RabbitMQ** hoặc Transactional Outbox thay vì queue trong RAM.

```text
Cần xử lý song song trong dự án Java/Spring?
├─ Không được mất khi restart pod       -> Message Queue (Kafka/RabbitMQ)
├─ Java 21+, I/O-bound, muốn code gọn   -> Virtual Thread + Semaphore
├─ Cần fan-out / ghép async có fallback -> CompletableFuture + pool riêng
├─ CPU-bound hoặc cần bounded queue     -> ThreadPoolExecutor tự cấu hình
├─ Cần trả 503 nhanh khi quá tải        -> AbortPolicy + bắt RejectedException
└─ Muốn ép bên gửi chậm lại             -> CallerRunsPolicy (cẩn thận SLA)
```

## 7. Checklist khi Review PR

- **Có chỗ nào gọi `Executors.newCachedThreadPool()`, `newFixedThreadPool()` hay `newSingleThreadExecutor()` không?** Yêu cầu thay bằng `ThreadPoolExecutor` có bounded queue, đặt tên thread và rejection policy rõ ràng.
- **Mọi `CompletableFuture.supplyAsync` / `*Async` có đụng I/O đã truyền tường minh executor riêng chưa?** Tuyệt đối không để I/O chạy trên `ForkJoinPool.commonPool()`.
- **Pool mới tạo đã có Micrometer metrics (`executor.queued`, `executor.active`, `executor.pool.size`, đếm rejected), graceful shutdown và `TaskDecorator` dọn `ThreadLocal`/MDC chưa?**
- **Có lời gọi `orTimeout()` nào mà thiếu timeout ở tầng HTTP client, hoặc dùng `submit()` mà bỏ qua `Future` không?**
- **Mọi `ReentrantLock.lock()` đã đặt `unlock()` trong `finally`, và khoá từ 2 tài nguyên trở lên đã đảm bảo thứ tự cố định hoặc `tryLock(timeout)` chưa?**

## 8. Góc phỏng vấn

:::interview "Giải thích các tham số của `ThreadPoolExecutor`. Vì sao không nên dùng `Executors.newCachedThreadPool()` và `newFixedThreadPool()`?"
`ThreadPoolExecutor` xử lý task theo đúng 4 bước: **(1)** dưới `corePoolSize` → tạo thread mới; **(2)** đủ core → đưa vào `workQueue`; **(3)** queue **đầy** và dưới `maximumPoolSize` → tạo thêm thread tới max; **(4)** đạt max → gọi `RejectedExecutionHandler` (`AbortPolicy`, `CallerRunsPolicy`, `DiscardPolicy`, `DiscardOldestPolicy`).

Hai factory dựng sẵn nguy hiểm vì đều thiếu trần ở một đầu: `newCachedThreadPool()` có max `Integer.MAX_VALUE` và `SynchronousQueue` nên tải tăng sẽ tạo thread vô hạn dẫn tới `OutOfMemoryError: unable to create native thread`; ngược lại `newFixedThreadPool(n)` dùng `LinkedBlockingQueue` vô hạn khiến task dồn lại gây OOM Heap. Trên production luôn tự cấu hình `ThreadPoolExecutor` với `ArrayBlockingQueue` có giới hạn, tên thread rõ ràng và policy phù hợp.

**Follow-up hay gặp:**
- *"Pool có `core = 10, max = 50, queue = 100`. Đẩy vào 200 task chậm cùng lúc thì chuyện gì xảy ra?"* → 10 task đầu chạy trên 10 core thread; 100 task tiếp theo xếp đầy queue; 40 task tiếp tạo thêm 40 thread lên đủ max 50; 50 task cuối cùng bị đẩy sang rejection policy.
- *"`submit()` khác `execute()` thế nào khi task ném runtime exception?"* → `execute()` để exception thoát ra `UncaughtExceptionHandler` (và thay worker chết); `submit()` nuốt exception vào bên trong `Future` và chỉ ném ra khi có ai gọi `future.get()` (bọc trong `ExecutionException`).

**Bị trừ điểm:** nói thread vượt core được tạo ngay khi core thread đều bận; hoặc đặt `maximumPoolSize` lớn nhưng vẫn dùng queue không giới hạn.
:::

:::interview "`CompletableFuture`: phân biệt `thenApply`, `thenCompose`, `thenCombine`, cách xử lý exception và chọn executor?"
- **`thenApply` (`map`)** biến đổi kết quả bằng hàm đồng bộ `T -> U`; **`thenCompose` (`flatMap`)** nối bước bất đồng bộ phụ thuộc kết quả trước (`T -> CompletableFuture<U>`); **`thenCombine`** ghép 2 future chạy song song độc lập.
- **Executor:** không truyền executor thì `supplyAsync` và `*Async` chạy trên `ForkJoinPool.commonPool()` (kích thước `CPU - 1`, dùng chung với `parallelStream`), dễ bị tắc bởi I/O blocking; callback không có `Async` chạy trên thread hoàn thành bước trước (nguy hiểm nếu đó là event loop Netty). Với I/O phải luôn truyền executor riêng.
- **Lỗi & timeout:** `join()` ném `CompletionException` (unchecked), `get()` ném `ExecutionException` (checked); xử lý bằng `exceptionally`, `handle`, `whenComplete`; timeout dùng `orTimeout` / `completeOnTimeout` (Java 9+).

**Follow-up hay gặp:**
- *"`orTimeout()` hoặc `cancel(true)` trên `CompletableFuture` có huỷ/ngắt lời gọi HTTP đang chạy không?"* → **Không.** `orTimeout()` chỉ hoàn thành future với `TimeoutException`, còn `CompletableFuture.cancel(true)` bỏ qua cờ interrupt; worker vẫn chạy tiếp tới khi client HTTP tự timeout.
- *"Trên Java 21, khi nào nên thay `CompletableFuture` bằng Virtual Thread?"* → Với luồng I/O phức tạp nhiều nhánh điều kiện cần code tuần tự dễ đọc và stack trace sạch, virtual thread gọn hơn nhiều; tuy nhiên vẫn cần `Semaphore`/bulkhead để giới hạn tải xuống downstream.

**Bị trừ điểm:** chạy I/O trên common pool, quên xử lý exception ở cuối chuỗi, hoặc gọi `join()` bên trong task của cùng một thread pool gây thread starvation deadlock.
:::

:::interview "Deadlock xảy ra khi nào, phát hiện và phòng tránh ra sao? `ReentrantLock` hơn `synchronized` ở điểm gì?"
Deadlock xảy ra khi hội đủ **4 điều kiện Coffman**: mutual exclusion, hold and wait, no preemption, và circular wait (ví dụ chuyển tiền A→B và B→A khoá theo thứ tự tham số). Phá 1 điều kiện là hết: phổ biến nhất là **khoá theo thứ tự toàn cục cố định** (theo `id` nhỏ trước — phá circular wait), dùng **`tryLock(timeout)`** nhả khoá cũ khi chờ quá hạn kèm retry backoff, và giữ khoá ngắn không gọi I/O. Phát hiện qua `jcmd <pid> Thread.print` (`Found one Java-level deadlock`) hoặc `ThreadMXBean.findDeadlockedThreads()`.

`ReentrantLock` (xây trên AQS) có hiệu năng tương đương `synchronized` nhưng bổ sung `tryLock(timeout)`, `lockInterruptibly()`, tuỳ chọn `fair`, nhiều `Condition`, và không gây pinning virtual thread trên JDK 21–23 (đổi lại bắt buộc `unlock()` trong `finally`).

**Follow-up hay gặp:**
- *"Deadlock trong database xử lý giống hay khác trong Java?"* → Cùng nguyên lý thứ tự khoá: với chuyển khoản nhiều instance, khoá dòng bằng `SELECT ... FOR UPDATE ORDER BY id` theo thứ tự ID cố định; DB cũng có deadlock detector tự rollback một transaction để bạn retry idempotent.
- *"Tại sao ít khi bật chế độ `fair` của `ReentrantLock`?"* → Fair lock ép thread mới luôn xếp cuối hàng đợi AQS và phải park/unpark nhiều hơn, làm giảm throughput đáng kể so với non-fair lock mặc định.

**Bị trừ điểm:** quên `unlock()` trong `finally`, khoá theo thứ tự tham số `(from, to)` thay vì thứ tự ID toàn cục, hoặc chỉ trả lời chung chung "tránh dùng khoá".
:::

## Key takeaways

- `ThreadPoolExecutor` nhận task theo đúng thứ tự: dưới `core` tạo thread → đầy `core` xếp vào `queue` → `queue` đầy mới mở rộng tới `max` → gọi rejection policy.
- Không dùng `newCachedThreadPool` (nổ thread) hay `newFixedThreadPool` (nổ heap) trong service; luôn dùng bounded queue, tên thread rõ và metric Micrometer.
- Mọi tác vụ I/O dùng `CompletableFuture` phải truyền executor riêng thay vì `ForkJoinPool.commonPool()`; luôn đặt timeout ở chính HTTP client.
- `thenApply` để biến đổi đồng bộ, `thenCompose` để nối bước bất đồng bộ phụ thuộc, `thenCombine` để ghép hai nhánh song song.
- Phòng deadlock bằng thứ tự khoá cố định (kể cả `SELECT ... FOR UPDATE ORDER BY id`) hoặc `tryLock(timeout)` kèm `unlock()` trong `finally`.
- Luôn dọn `ThreadLocal`/MDC qua `TaskDecorator` hoặc `finally` vì thread trong pool được tái sử dụng giữa các request.
