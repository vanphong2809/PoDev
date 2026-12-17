---
id: art-java-virtual-threads
slug: java-virtual-threads
title: "Virtual thread trong Java 21: cơ chế, pinning và vận hành production"
summary: "Cơ chế mount/unmount của virtual thread Java 21, pinning synchronized vs JEP 491 (Java 24), cấu hình Spring Boot 3.2+, bảo vệ connection pool/downstream bằng Semaphore, kiểm thử JFR và checklist production."
topic: java
subtopic: "Concurrency/JMM"
level: expert
readTimeMin: 24
tags: [virtual-threads, loom, concurrency, pinning, spring-boot, jfr]
updatedAt: 2026-12-12
relatedQuestions: [q-java-06, q-java-25]
relatedArticles: [jvm-gc-g1-vs-zgc, java-concurrency-toolkit]
---

Một API đặt hàng tốn 100 ms nhưng hết 90 ms chỉ để ngồi chờ database và HTTP downstream trả lời. Với mô hình 200 thread Tomcat truyền thống, server chạm trần 2.000 request/giây trong khi CPU mới dùng 20%. **Virtual thread** (chính thức từ Java 21, JEP 444) gỡ bỏ trần số thread đó mà không ép team viết lại codebase sang reactive, nhưng nó **không làm CPU chạy nhanh hơn** — và bật vội mà không xử lý pinning hay giới hạn downstream rất dễ làm treo cả pod hoặc đánh sập database.

*(Đã nắm khái niệm cơ bản? Bạn có thể nhảy thẳng sang Mục 2.2–2.4 để xem cơ chế mount/unmount và pinning JDK 21 vs JDK 24, hoặc Mục 3–4 để xem cấu hình Spring Boot, Semaphore, test JFR và các sự cố thật.)*

## 1. Tổng quan: bài toán và bản chất của virtual thread

### 1.1 Vấn đề thực tế trên production

Xét API đặt hàng của **ShopNow** viết bằng Spring Boot MVC. Mỗi request thực hiện ba thao tác tuần tự: gọi `inventory-service` kiểm tra kho, gọi `payment-service` trừ tiền, rồi ghi đơn vào PostgreSQL. Tổng thời gian xử lý khoảng **100 ms**, nhưng CPU chỉ làm việc 10 ms; **90 ms còn lại là chờ I/O**.

Theo **định luật Little (Little's Law)**, mức đồng thời cần thiết bằng thông lượng nhân thời gian xử lý:

```text
Concurrency = Throughput x Latency
=> Throughput tối đa = Số thread / Thời gian xử lý
   200 Tomcat thread / 0,1 giây = 2.000 request/giây
```

Đến đợt flash sale, lưu lượng vọt lên **5.000 request/giây** (số liệu minh hoạ). Để chịu được mức này ở latency 100 ms, server cần xử lý **500 request đồng thời**. Vì cả 200 platform thread đều đang ôm socket ngồi chờ, request mới xếp hàng dài, latency nhảy từ 100 ms lên vài giây, client timeout rồi retry dồn tải ngược lại — trong khi CPU pod vẫn nhàn rỗi ở mức 20%.

Tăng Tomcat lên 5.000 **platform thread** (thread Java ánh xạ 1:1 với thread hệ điều hành) không phải lối thoát: mỗi platform thread giữ trước khoảng 1 MB stack, tốn chi phí khởi tạo ở kernel và chi phí context-switch lớn khi hàng nghìn thread cùng tranh lịch.

### 1.2 Virtual thread là gì và đứng ở đâu trong hệ thống

**Virtual thread** là thread siêu nhẹ do **JVM quản lý và lập lịch**, chạy trên một nhóm nhỏ **carrier thread** (chính là các platform thread của hệ điều hành). Điểm ăn tiền xảy ra mỗi khi code gặp **blocking I/O** (đọc socket, chờ truy vấn DB, chờ `Lock`/`Semaphore`): thay vì để thread hệ điều hành đứng im chờ, JVM tạm gỡ virtual thread ra, cất trạng thái stack của nó lên heap và giao carrier đó chạy một virtual thread khác ngay lập tức.

```text
  Code nghiệp vụ (Controller, Service, Repository) - viết tuần tự
                             |
  Hàng chục nghìn Virtual Thread (object trên heap, JVM quản lý)
                             |
  JDK Scheduler (ForkJoinPool riêng: mount / unmount khi chờ I/O)
                             |
  Vài Carrier Thread (platform thread, mặc định = số nhân CPU)
                             |
                            CPU
```

Bốn bài toán virtual thread phát huy đúng sức mạnh:

- **Service REST/gRPC nặng I/O:** gọi PostgreSQL, Redis và nhiều microservice khác; cần chịu tải đồng thời cao mà vẫn giữ code đồng bộ, stack trace rõ ràng.
- **Fan-out gọi song song nhiều nguồn:** ví dụ tính giá 30 sản phẩm trong giỏ hàng hoặc bắn **10.000 API thông báo/phút** sang đối tác, mỗi lời gọi một virtual thread.
- **Consumer Kafka/RabbitMQ có I/O:** xử lý đồng thời nhiều message cần gọi HTTP/DB mà không phải dựng chuỗi `CompletableFuture` lồng nhau khó đọc.
- **Batch job gọi API ngoài:** thay thế code bất đồng bộ rối rắm bằng luồng đọc từ trên xuống dưới.

## 2. Kiến trúc và cơ chế hoạt động

Muốn dùng virtual thread an toàn trên production (nhất là Java 21 LTS), bạn cần nắm chắc cách JVM lập lịch và trả lời được câu hỏi: *thao tác chờ nào nhả được carrier, thao tác nào giữ chết carrier?*

| Tham số / Khái niệm | Vai trò | Mặc định (JDK 21+) |
|---|---|---|
| **Carrier thread** | Platform thread đang trực tiếp chạy một virtual thread | Bằng `availableProcessors()` (tôn trọng CPU limit container) |
| **Scheduler** | `ForkJoinPool` riêng chạy chế độ FIFO work-stealing (không dùng `commonPool`) | Quản lý nội bộ JDK |
| `jdk.virtualThreadScheduler.parallelism` | Số lượng carrier thread chạy đồng thời | Số CPU JVM nhìn thấy |
| `jdk.virtualThreadScheduler.maxPoolSize` | Trần số carrier khi scheduler tạo thêm để bù (compensation) | `max(parallelism, 256)` |
| **Continuation** | Cấu trúc lưu trạng thái thực thi (stack frame) trên heap để tạm dừng/chạy tiếp | Tự động cấp phát theo độ sâu thực tế |
| **Pinning** | Virtual thread chờ nhưng không gỡ ra được khỏi carrier | Xảy ra với `synchronized` (JDK 21–23) và JNI |

### 2.1 Scheduler, carrier thread và continuation

Nên đọc trước [Concurrency toolkit](java-concurrency-toolkit) và [Java Memory Model](java-memory-model) nếu bạn muốn xem sâu về `ForkJoinPool` và monitor. Ở góc độ code Java, virtual thread vẫn là một thể hiện của `java.lang.Thread`: gọi `Thread.currentThread()` trả về chính virtual thread, không phải carrier.

Khác với platform thread, stack của virtual thread không cố định 1 MB ngoài heap mà được lưu thành các khối frame (**continuation**) trên Java heap, chỉ tốn vài trăm byte đến vài KB khi đang chờ. Vì tạo mới chỉ là cấp phát vài object nhỏ, một JVM đủ heap có thể giữ hàng trăm nghìn đến hàng triệu virtual thread đang chờ đồng thời.

Hai đặc tính vận hành dễ quên:
- **Mọi virtual thread đều là daemon thread** và có độ ưu tiên cố định (`NORM_PRIORITY`); gọi `setDaemon(false)` hay `setPriority()` không có tác dụng (ném `IllegalArgumentException` với `setDaemon(false)`).
- **Trong Kubernetes, số carrier theo `limits.cpu`:** một pod đặt `limits.cpu: 2` chỉ có đúng **2 carrier thread**. Con số nhỏ này khiến rủi ro pinning (Mục 2.4) nghiêm trọng hơn nhiều so với máy dev 12 nhân.

### 2.2 Vòng đời mount và unmount khi chờ I/O

**Mount** là gắn virtual thread lên một carrier để thực thi; **unmount** là gỡ nó ra khi gặp thao tác chặn. Sơ đồ dưới đây theo dõi virtual thread `VT-7` xử lý đơn hàng ShopNow khi gọi HTTP sang payment service (mất 60 ms):

```flow
title: Vòng đời mount/unmount của virtual thread khi chờ socket I/O
actors: VT-7 (Heap), Carrier-2, Poller (epoll), Carrier-4
Carrier-2 -> VT-7 (Heap): mount VT-7 lên stack | VT-7 bắt đầu chạy xử lý đặt hàng.
VT-7 (Heap) -> Poller (epoll): đọc socket non-blocking, chưa có dữ liệu | JDK đăng ký socket chờ sự kiện đọc.
VT-7 (Heap) -> Carrier-2: park và unmount (chép frame lên heap) | Continuation lưu đúng vị trí đang chạy.
Carrier-2 -> Carrier-2: lấy VT-12 từ hàng đợi chạy ngay | Carrier-2 không hề bị chặn trong 60 ms.
note: 60 ms sau, payment service trả response về socket
Poller (epoll) -> VT-7 (Heap): đánh thức (unpark) và đẩy vào hàng đợi scheduler
Carrier-4 -> VT-7 (Heap): mount lại VT-7 (chép lười vài frame đầu) | Chạy tiếp ngay sau dòng đọc socket.
VT-7 (Heap) --> Carrier-4: đọc response và xử lý tiếp | Code không cần biết đã đổi sang Carrier-4.
```

Hai cơ chế giúp quá trình này nhanh và tiết kiệm:
1. **Chép dần (lazy copying):** khi mount lại trên `Carrier-4`, JVM chỉ kéo vài stack frame trên cùng vào stack của carrier; các frame sâu hơn chỉ được nạp khi hàm thực sự return về tới đó, tránh chép cả trăm tầng call stack mỗi lần đánh thức.
2. **Stack nằm trên heap:** 100.000 virtual thread đang chờ tương ứng 100.000 cụm frame sống trên heap — GC vẫn phải quét và quản lý chúng (xem thêm [G1 vs ZGC](jvm-gc-g1-vs-zgc)).

### 2.3 Thao tác nào unmount được, thao tác nào gây pinning

Bảng dưới đây áp dụng cho **JDK 21–23** và quyết định trực tiếp service của bạn có bị nghẽn khi bật virtual thread hay không:

| Thao tác chờ | Hành vi với carrier (JDK 21–23) | Mức độ an toàn |
|---|---|---|
| `ReentrantLock`, `Semaphore`, `BlockingQueue`, `LockSupport.park` | **Unmount** ngay | An toàn |
| `Thread.sleep()`, `Future.get()`, `CompletableFuture.get()` | **Unmount** ngay | An toàn |
| Socket I/O, JDK `HttpClient`, JDBC driver thuần Java | **Unmount** qua poller | An toàn |
| File I/O (`Files.read*`, `FileInputStream`) | Giữ carrier, scheduler **tạo thêm carrier tạm** để bù | Chấp nhận được |
| `Object.wait()` | Giữ carrier, có bù (JDK 21–23); unmount ở JDK 24+ | Cẩn trọng trên JDK 21 |
| Chờ I/O / khóa bên trong khối `synchronized` | **Pinning** (ghim chặt, KHÔNG bù) | Nguy hiểm trên JDK 21–23 |
| Chờ bên trong hàm native (JNI / Foreign Function) | **Pinning** (ghim chặt, KHÔNG bù) | Nguy hiểm mọi phiên bản |

### 2.4 Pinning do `synchronized`: Java 21–23 vs JEP 491 (Java 24+)

Trên HotSpot từ JDK 21 tới JDK 23, **monitor** (khóa nội tại của `synchronized`) gắn quyền sở hữu vào **thread hệ điều hành** (carrier) thay vì virtual thread. Nếu JVM cho phép virtual thread đang giữ monitor unmount rồi mount lại trên carrier khác, cơ chế theo dõi chủ sở hữu khóa sẽ bị sai lệch. Vì vậy JVM chọn phương án an toàn: **cấm unmount**, ghim luôn virtual thread vào carrier suốt thời gian chờ.

Từ **Java 24 (JEP 491 — Synchronize Virtual Threads without Pinning)** và bản LTS **Java 25**, HotSpot đã gắn monitor trực tiếp vào virtual thread: cả khối `synchronized` lẫn `Object.wait()` đều unmount bình thường. Pinning chỉ còn xảy ra khi chờ trong frame native (JNI) hoặc một số điểm hẹp lúc khởi tạo class.

Sơ đồ dưới đây cho thấy sự khác biệt trực diện trên một pod có 2 CPU (2 carrier) khi cả hai luồng đều gọi HTTP trong `synchronized`:

```flow
title: Pinning synchronized trên Java 21 vs Unmount sạch trên Java 24+ (JEP 491)
actors: VT-1 & VT-2, Carrier-1 & Carrier-2, Scheduler, VT-3 (Request mới)
note: Trường hợp 1 — Java 21–23 (chưa có JEP 491)
VT-1 & VT-2 -> Carrier-1 & Carrier-2: vào synchronized rồi gọi HTTP (100 ms) | Bị ghim chặt, không thể unmount.
VT-3 (Request mới) -> Scheduler: chờ carrier rảnh để chạy
Scheduler -x VT-3 (Request mới): đứng chờ toàn bộ 100 ms | Hết sạch carrier dù CPU đang 0%!
note: Trường hợp 2 — Java 24+ (JEP 491) hoặc đổi sang ReentrantLock ở Java 21
VT-1 & VT-2 -> Carrier-1 & Carrier-2: giữ monitor gắn với VT, gặp I/O -> unmount | Nhả ngay cả 2 carrier.
Carrier-1 & Carrier-2 -> VT-3 (Request mới): mount và xử lý VT-3 ngay lập tức | Không còn starvation carrier.
```

Dù lên Java 24+ hết pinning do `synchronized`, giữ bất kỳ khóa nào (kể cả `ReentrantLock`) trong lúc gọi mạng vẫn là thiết kế xấu vì nó tuần tự hóa mọi request đi qua khóa đó.

### 2.5 Bốn giới hạn của virtual thread và đọc thread dump JSON

Virtual thread **không** làm bốn việc sau:
1. **Không làm một request đơn lẻ chạy nhanh hơn:** tổng thời gian vẫn là thời gian CPU cộng thời gian chờ I/O.
2. **Không tăng tốc tác vụ CPU-bound:** tính toán mã hóa, nén ảnh, parse JSON nặng vẫn bị chặn bởi số nhân CPU thật.
3. **Không chia lát thời gian (non-preemptive cho CPU loop):** scheduler hiện tại không tự ngắt một virtual thread đang chạy vòng lặp tính toán dài. Trên pod 2 CPU, chỉ cần 2 virtual thread chạy vòng lặp CPU nặng không có điểm chặn là toàn bộ các virtual thread khác đứng chờ. Hãy tách tác vụ CPU-bound sang một `ExecutorService` dùng platform thread riêng có giới hạn.
4. **Không mở rộng sức chịu tải của downstream:** HikariCP có 20 kết nối thì vẫn chỉ chạy 20 truy vấn đồng thời; virtual thread chỉ dời hàng đợi từ cổng Tomcat xuống thẳng connection pool.

Ngoài ra, `jstack` và `jcmd <pid> Thread.print` truyền thống **không hiển thị** các virtual thread đang unmounted (chiếm phần lớn trong hệ thống). Từ JDK 21, dùng lệnh dump dạng JSON theo cấu trúc phân cấp của executor/scope:

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

Khi file có hàng chục nghìn virtual thread, đừng đọc tay; hãy dùng `jq` nhóm và đếm các stack trace giống nhau. Thấy 8.000 virtual thread cùng dừng ở `HikariPool.getConnection` là bạn khóa ngay nút cổ chai trong vài giây.

## 3. Triển khai thực tế và kiểm thử

Mục này đi thẳng vào cách bật và viết code virtual thread an toàn cho **ShopNow** trên Java 21 và Spring Boot 3.2+.

### 3.1 Tạo virtual thread đúng cách và gọi song song (Fan-out)

Nguyên tắc vàng: **không bao giờ pool virtual thread**. Pool sinh ra để tái sử dụng tài nguyên đắt tiền (platform thread); virtual thread cực rẻ nên mỗi tác vụ cứ tạo một cái mới bằng `Executors.newVirtualThreadPerTaskExecutor()`.

Đoạn code dưới đây tính giá 30 sản phẩm trong giỏ hàng song song thay vì gọi tuần tự (giảm thời gian từ ~1,2 giây xuống ~40 ms nếu `pricing-service` chịu được tải):

```java
public List<PricedItem> priceCart(List<CartItem> items) throws Exception {
    try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<PricedItem>> futures = items.stream()
                .map(item -> exec.submit(() -> pricingClient.price(item)))
                .toList();

        List<PricedItem> result = new ArrayList<>(items.size());
        for (Future<PricedItem> future : futures) {
            result.add(future.get()); // chờ ở đây unmount carrier, không giữ OS thread
        }
        return result;
    } // close() tự chờ toàn bộ task con kết thúc
}
```

Đặt tên cho virtual thread khi tạo trực tiếp qua `Thread.ofVirtual().name("order-", 0).start(...)` hoặc dùng `Thread.ofVirtual().name("kafka-handler-", 0).factory()` để log và thread dump dễ truy vết (mặc định virtual thread không có tên).

### 3.2 Bật trong Spring Boot 3.2+ và cấu hình lại HikariCP

Trên Spring Boot 3.2+ và Java 21+, một dòng cấu hình bật virtual thread cho Tomcat/Jetty, `@Async`, `@Scheduled` và các listener messaging tương thích — không cần sửa controller hay service. Điểm bắt buộc đi kèm là **chỉnh lại HikariCP** để thất bại nhanh khi quá tải:

```yaml
spring:
  threads:
    virtual:
      enabled: true
  main:
    keep-alive: true # bắt buộc với worker app không có web server vì VT là daemon
  datasource:
    hikari:
      maximum-pool-size: 20     # tính theo sức chịu DB, KHÔNG tăng theo số virtual thread
      connection-timeout: 500   # fail-fast 500 ms (trả 503) thay vì treo 30 giây mặc định
```

Ba điểm cần chốt khi review cấu hình này:
- **`spring.main.keep-alive: true`** dành cho ứng dụng không chạy Tomcat/Jetty (ví dụ worker chỉ có `@Scheduled` hoặc consumer nền). Vì virtual thread luôn là daemon, thiếu cờ này JVM sẽ thoát ngay sau khi Spring khởi động xong.
- **Không tăng `maximum-pool-size`** lên hàng trăm chỉ vì có hàng nghìn virtual thread — mở quá nhiều kết nối chỉ làm PostgreSQL context-switch và sập nhanh hơn.
- **Rút ngắn `connection-timeout`** theo ngân sách SLA (ví dụ 500 ms) để quá tải trả HTTP 503 gọn gàng thay vì giữ hàng nghìn request treo suốt 30 giây.

### 3.3 Giới hạn tải downstream bằng Semaphore và bài toán 10.000 API/phút

Xét bài toán kinh điển: gửi **10.000 lời gọi API đối tác mỗi phút** (≈ 167 req/giây). Nếu mỗi lời gọi mất 300 ms, theo Little's Law bạn cần ~50 lời gọi đồng thời lúc bình thường; khi đối tác chậm lên 2 giây, mức đồng thời vọt lên > 330. Nếu không có van chặn, virtual thread có thể xả hàng nghìn request đồng thời khiến đối tác trả `429 Too Many Requests` hoặc sập hẳn.

Giải pháp là dùng **`Semaphore` làm bulkhead** kết hợp **timeout cứng ở tầng HTTP client** (lưu ý `CompletableFuture.orTimeout()` chỉ báo timeout chứ không tự hủy lời gọi socket đang chạy nếu không đặt timeout ở client):

```java
@Component
public class PartnerNotificationClient {
    private final Semaphore permits = new Semaphore(200); // trần theo quota đối tác
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    public int send(Notification payload) {
        if (!acquirePermit()) {
            throw new ServiceUnavailableException("Đối tác đang quá tải");
        }
        try {
            HttpRequest req = HttpRequest.newBuilder(payload.uri())
                    .timeout(Duration.ofSeconds(3)) // read timeout bắt buộc
                    .POST(HttpRequest.BodyPublishers.ofString(payload.json()))
                    .build();
            return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new PartnerCallException("Gọi đối tác thất bại", e);
        } finally {
            permits.release();
        }
    }

    private boolean acquirePermit() {
        try {
            return permits.tryAcquire(200, TimeUnit.MILLISECONDS); // unmount khi chờ
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
```

Khi đối tác trả `429` hoặc lỗi tạm thời (5xx/timeout) cho thao tác **idempotent**, chỉ retry có **exponential backoff + jitter** và tôn trọng header `Retry-After`, kèm circuit breaker nếu tỷ lệ lỗi tăng cao. Nếu cần đảm bảo không mất thông báo khi pod restart, đẩy từng mục vào Kafka/SQS và để consumer giới hạn tốc độ xử lý.

### 3.4 Truyền ngữ cảnh bằng `ScopedValue` và `StructuredTaskScope`

Với `ThreadLocal`, bạn phải nhớ `remove()` trong `finally` và dễ tốn RAM nếu nhét object lớn vào hàng trăm nghìn virtual thread. **`ScopedValue`** (preview từ Java 21 JEP 446, chính thức ở Java 25 JEP 506) là phiên bản bất biến và tự hết hiệu lực khi rời khối lệnh:

```java
// Java 21: --enable-preview (JEP 446 & JEP 453); Java 25: ScopedValue chính thức (JEP 506)
static final ScopedValue<RequestContext> CTX = ScopedValue.newInstance();

OrderDetail loadDetail(long orderId, RequestContext ctx) throws Exception {
    return ScopedValue.where(CTX, ctx).call(() -> {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            Subtask<Customer> customer = scope.fork(() -> customerClient.find(orderId));
            Subtask<Shipping> shipping = scope.fork(() -> shippingClient.track(orderId));
            scope.join().throwIfFailed(); // 1 nhánh lỗi -> hủy ngay nhánh còn lại
            return new OrderDetail(customer.get(), shipping.get());
        }
    });
}
```

Điểm lợi lớn của **Structured Concurrency (`StructuredTaskScope`)** so với `ExecutorService` thường:
- Khi `customerClient` lỗi, `shippingClient` tự động nhận interrupt để hủy sớm thay vì chạy thừa tốn tài nguyên.
- `ScopedValue` được **tự động kế thừa** xuống mọi `fork()` trong scope (lưu ý: task gửi vào `ExecutorService` thông thường *không* tự kế thừa `ScopedValue`).
- **Lưu ý phiên bản:** API `StructuredTaskScope` vẫn thay đổi qua các bản preview (ví dụ Java 25 chuyển sang `StructuredTaskScope.open()`), nên chỉ dùng ở production khi team chấp nhận cập nhật code khi nâng JDK.

### 3.5 Kiểm thử tự động phát hiện pinning bằng JFR trong CI

Đừng chờ lên production mới biết code hoặc thư viện gây pinning trên Java 21. Bạn có thể chạy một bài JUnit kết hợp `jdk.jfr.consumer.RecordingStream` để tự động fail build nếu đường chạy chính phát sinh sự kiện `jdk.VirtualThreadPinned`:

```java
@Test
void paymentTokenRefreshDoesNotPinCarrierThread() throws Exception {
    AtomicInteger pinnedEvents = new AtomicInteger();

    try (var rs = new RecordingStream()) {
        rs.enable("jdk.VirtualThreadPinned").withThreshold(Duration.ofMillis(10));
        rs.onEvent("jdk.VirtualThreadPinned", e -> pinnedEvents.incrementAndGet());
        rs.startAsync();

        try (var exec = Executors.newVirtualThreadPerTaskExecutor()) {
            exec.submit(() -> tokenService.paymentToken()).get();
        }
    }
    assertThat(pinnedEvents.get()).isZero();
}
```

Trên service đang chạy thật, ghi JFR 2 phút rồi kiểm tra bằng CLI:

```bash
jcmd <pid> JFR.start name=pin duration=120s filename=/tmp/pin.jfr settings=profile
jfr print --events jdk.VirtualThreadPinned /tmp/pin.jfr | head -40
```

Đọc stack trace trong output: tìm frame thấp nhất thuộc package của ứng dụng (ví dụ `TaxClient.cachedQuote`) gọi vào I/O (`NioSocketImpl.read`) trong khi đang giữ `synchronized`. Xuất `--json`, gom nhóm và đếm theo method để ưu tiên sửa chỗ bị ghim nhiều nhất trước.

## 4. Bẫy thường gặp và sự cố

### 4.1 Pinning do `synchronized` bao quanh I/O trên JDK 21–23

- **Triệu chứng:** Bật virtual thread xong, throughput không tăng thậm chí tụt mạnh; p99 tăng dựng đứng dù CPU pod rất thấp.
- **Nguyên nhân:** Code ứng dụng hoặc thư viện cũ (JDBC driver, cache client) gọi HTTP/DB bên trong khối `synchronized`, ghim chặt carrier suốt thời gian chờ mạng. Pod 2 CPU chỉ xử lý được đúng 2 lời gọi đồng thời.
- **Cách phát hiện:** Bắt sự kiện JFR `jdk.VirtualThreadPinned` (mặc định ≥ 20 ms) hoặc chạy test với `-Djdk.tracePinnedThreads=full` (lưu ý cờ này đã bị gỡ từ JDK 24).
- **Cách sửa:** Đổi sang `ReentrantLock` cho khối có I/O, tốt hơn nữa là **nhả khóa trước khi gọi mạng**; nâng cấp thư viện; hoặc nâng lên JDK 24+ (JEP 491).

```java
// TRƯỚC (SAI trên JDK 21): giữ monitor suốt 50–200 ms gọi HTTP -> ghim carrier
public synchronized String paymentToken() {
    if (token.isExpired()) {
        token = authClient.fetchToken();
    }
    return token.value();
}

// SAU (ĐÚNG): ReentrantLock cho phép unmount khi chờ khóa hoặc I/O
private final ReentrantLock lock = new ReentrantLock();

public String paymentToken() {
    lock.lock();
    try {
        if (token.isExpired()) {
            token = authClient.fetchToken();
        }
        return token.value();
    } finally {
        lock.unlock();
    }
}
```

Khối `synchronized` chỉ tính toán cực ngắn trong RAM (tăng biến đếm, đọc `Map`) không gây hại đáng kể; chỉ những đoạn có thao tác chặn hoặc tranh chấp khóa dài mới cần thay.

### 4.2 Deadlock toàn bộ service khi mọi carrier bị ghim

- **Triệu chứng:** Service ngừng xử lý hoàn toàn mọi request, CPU tụt về 0%, nhưng tiến trình JVM vẫn sống và TCP health check vẫn qua.
- **Nguyên nhân:** Kịch bản nổi tiếng được Netflix chia sẻ năm 2024. Trên pod 4 CPU (4 carrier): `VT-B` đang đứng đầu hàng đợi chờ khóa `L` ở trạng thái unmounted. Bốn virtual thread `VT-C, D, E, F` đều đang nằm trong khối `synchronized` (bị ghim vào cả 4 carrier) và cùng chờ khóa `L` phía sau `VT-B`. Khi chủ cũ nhả `L`, `VT-B` được đánh thức nhưng **không còn carrier nào trống để mount**, trong khi `C, D, E, F` không lấy được `L` vì đứng sau `VT-B` → kẹt cứng vĩnh viễn.
- **Cách phát hiện:** Lấy `jcmd <pid> Thread.dump_to_file -format=json`, thấy toàn bộ `ForkJoinPool-1-worker-N` bị chiếm bởi các virtual thread đang nằm trong `synchronized` và cùng chờ một khóa.
- **Cách sửa:** Triệt tiêu `synchronized` quanh thao tác chặn trên JDK 21–23 hoặc lên JDK 24+. Luôn load test trên cấu hình CPU giống production (pod ít CPU càng dễ dính deadlock này).

### 4.3 Nút cổ chai dời xuống HikariCP và đánh sập database

- **Triệu chứng:** Sau khi bật virtual thread, p99 tăng vọt, log ngập lỗi `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
- **Nguyên nhân:** Trước đây 200 thread Tomcat vô tình làm van giảm áp. Bỏ van này đi, 3.000 virtual thread cùng ùa xuống tranh 20 kết nối HikariCP và xếp hàng chờ tới 30 giây mặc định.
- **Cách phát hiện:** Metric `hikaricp_connections_pending` nhảy vọt và `hikaricp_connections_acquire_seconds` áp sát ngưỡng timeout.
- **Cách sửa:** Giữ nguyên `maximum-pool-size` theo sức chịu của DB, hạ `connection-timeout` (ví dụ 500 ms) để trả 503 nhanh, đặt `Semaphore`/rate limiter ở cổng vào cho luồng nặng.

### 4.4 Dùng `ThreadLocal` để cache object nặng

- **Triệu chứng:** Heap tăng tuyến tính theo lưu lượng request, GC chạy liên tục, tiến tới `OutOfMemoryError: Java heap space`.
- **Nguyên nhân:** Code cũ cất buffer 64 KB hoặc `SimpleDateFormat` vào `ThreadLocal` để tái sử dụng trên 200 thread cố định. Sang virtual thread, mỗi request là một thread mới: 100.000 request đồng thời đẻ ra 100.000 buffer (~6,4 GB) mà chẳng bao giờ tái sử dụng.
- **Cách phát hiện:** Mở heap dump bằng Eclipse MAT, thấy hàng chục nghìn object bị giữ bởi `ThreadLocal$ThreadLocalMap`.
- **Cách sửa:** Thay bằng đối tượng bất biến thread-safe dùng chung (`DateTimeFormatter`), dùng object pool riêng cho tài nguyên thật sự đắt, và chuyển dữ liệu ngữ cảnh sang `ScopedValue`.

### 4.5 Pool hóa virtual thread

- **Triệu chứng:** Bật virtual thread nhưng throughput đứng im như cũ.
- **Nguyên nhân:** Viết `Executors.newFixedThreadPool(100, Thread.ofVirtual().factory())` — tự bóp mức đồng thời về đúng 100 như pool cũ.
- **Cách phát hiện:** Review code tạo executor hoặc xem `threads.json` thấy số lượng bị kẹt cứng ở 100.
- **Cách sửa:** Dùng `Executors.newVirtualThreadPerTaskExecutor()`; khi cần giới hạn mức đồng thời tới một tài nguyên cụ thể, dùng `Semaphore` thay vì pool thread.

:::pitfall Đừng nghĩ bật virtual thread là tự động hết lỗi quá tải đối tác
Virtual thread chỉ bỏ giới hạn ở phía JVM của bạn. Nếu không có `Semaphore`, rate limiter và HTTP timeout, một đợt flash sale sẽ nhân số lời gọi song song sang payment gateway hay DB lên hàng chục lần chỉ trong vài giây và biến sự cố cục bộ thành sập dây chuyền.
:::

## 5. Trade-off, so sánh và khi nào không dùng

Virtual thread không đạt throughput cao hơn reactive (WebFlux/Netty) trong các bài toán I/O thuần; giá trị thật của nó là đạt mức mở rộng tương đương trong khi **giữ nguyên sự đơn giản của code blocking**, stack trace, debugger và hệ sinh thái Spring MVC/JPA.

| Tiêu chí | Platform Thread Pool | Reactive (WebFlux / Netty) | Virtual Thread (Java 21+) |
|---|---|---|---|
| **Chi phí mỗi luồng** | ~1 MB stack OS, giới hạn vài nghìn | Rất thấp (event loop) | Vài trăm byte–KB trên heap, tới hàng triệu |
| **Cách viết & debug** | Tuần tự, stack trace rõ | Chuỗi operator, khó debug | Tuần tự như cũ, stack trace đầy đủ |
| **MDC / `ThreadLocal` / `@Transactional`** | Hoạt động bình thường | Phải dùng Reactor `Context` / R2DBC | Hoạt động bình thường (tránh cache nặng) |
| **Backpressure tự nhiên** | Có (giới hạn kích thước pool) | Có sẵn trong Reactive Streams | Không có sẵn — phải tự đặt `Semaphore`/limit |
| **Rủi ro đặc thù** | Cạn thread khi I/O chậm | Block nhầm event loop làm đứng app | Pinning (JDK 21–23), tràn connection pool |

**Khi nào KHÔNG nên dùng (hoặc chưa nên chuyển):**
- **Tác vụ CPU-bound** (nén file, xử lý ảnh, tính toán toán học): không có thời gian chờ I/O, còn có nguy cơ một vòng lặp CPU dài chiếm cứng carrier. Hãy giữ fixed platform thread pool bằng số nhân CPU.
- **Hệ thống WebFlux đang chạy ổn định và team đã thạo:** chuyển sang virtual thread không mang lại throughput vượt trội mà tốn công đập đi viết lại.
- **Codebase Java 21 phụ thuộc nhiều thư viện cũ có `synchronized` quanh I/O hoặc gọi nặng JNI:** cần kiểm tra bằng JFR, nâng thư viện hoặc lên Java 25 LTS trước khi bật.

```text
Service chủ yếu chờ I/O (DB, HTTP, Kafka)?
├─ Không -> giữ Fixed Platform Thread Pool (≈ số CPU)
└─ Có
   ├─ Đang chạy WebFlux ổn + team thạo? -> giữ nguyên, không cần đổi
   ├─ JDK 21-23 có synchronized quanh I/O? -> sửa sang ReentrantLock / lên JDK 24+
   └─ Đã có Semaphore + HTTP timeout + HikariCP fail-fast?
      ├─ Chưa -> đặt giới hạn downstream trước
      └─ Rồi  -> bật virtual thread, canary rollout & đo JFR
```

## 6. Vận hành production

Khi chuyển sang virtual thread, chỉ số "số thread bận của Tomcat" trở nên vô nghĩa vì thread được tạo theo từng request. Bạn phải đổi cả dashboard lẫn quy trình chẩn đoán.

### 6.1 Công cụ chẩn đoán trên production

- **Giám sát pinning bằng JFR (overhead thấp):** ghi `profile` trong 2–5 phút dưới tải thật và lọc `jdk.VirtualThreadPinned` (mặc định bắt mọi sự kiện ≥ 20 ms). Không bật `-Djdk.tracePinnedThreads` lâu dài trên production vì log stack trace đồng bộ có thể làm chậm app (và cờ này đã bị xóa từ JDK 24).
- **Lấy thread dump đầy đủ:** cập nhật runbook từ `jstack` sang `jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json` để thấy cả virtual thread đang unmounted, kèm câu lệnh `jq` thống kê theo stack trace.

### 6.2 Metric cần theo dõi và cảnh báo

| Metric | Ý nghĩa | Ngưỡng cần chú ý |
|---|---|---|
| Số request đang xử lý (in-flight HTTP) | Thay thế chỉ số Tomcat active threads | Tăng dựng đứng khi throughput đi ngang |
| `hikaricp_connections_pending` | Số virtual thread xếp hàng chờ kết nối DB | > 0 kéo dài liên tục |
| `hikaricp_connections_acquire_seconds` (p99) | Độ trễ chờ lấy kết nối DB | Tiến sát `connection-timeout` |
| Số event `jdk.VirtualThreadPinned` (JFR stream) | Tần suất ghim carrier trên JDK 21–23 | Bất kỳ event dài nào trên hot path |
| Số permit còn lại của `Semaphore` | Mức bão hòa của từng downstream | Thường xuyên chạm 0 kèm 503 tăng |
| Heap sau GC (`jvm.gc.live.data.size`) | Phình RAM do `ThreadLocal` hoặc stack VT | Tăng không giảm theo thời gian |

### 6.3 Chiến lược rollout an toàn

Vì `spring.threads.virtual.enabled` chỉ là một cờ cấu hình, luôn triển khai theo kiểu **canary**: bật trên 1–2 pod production (có cùng `limits.cpu` với các pod còn lại), chạy song song trong giờ cao điểm để đối chiếu throughput, p99, CPU, `hikaricp_connections_pending` và JFR pinning trước khi mở rộng ra toàn cụm.

## 7. Checklist khi Review PR và Rollout

- **Đã rà `synchronized` quanh I/O chưa (nếu chạy JDK 21–23)?** Kiểm tra cả code ứng dụng lẫn phiên bản JDBC driver, Redis/HTTP client, logging appender; ưu tiên lên JDK 25 LTS nếu có kế hoạch nâng cấp.
- **Có chỗ nào tạo pool virtual thread không?** Cấm `newFixedThreadPool(..., Thread.ofVirtual().factory())`; dùng `newVirtualThreadPerTaskExecutor()` + `Semaphore` khi cần giới hạn đồng thời.
- **Mọi lời gọi HTTP và DB đều có giới hạn & timeout cứng chưa?** Kiểm tra `Semaphore`/rate limiter theo quota downstream, connect/read timeout trên HTTP client, và `hikari.connection-timeout` đã giảm để fail-fast.
- **Có `ThreadLocal` nào đang cache object nặng không?** Xóa cache per-thread nặng, đảm bảo luôn `remove()` hoặc lên lộ trình chuyển ngữ cảnh sang `ScopedValue`.
- **Ứng dụng không có web server đã bật `spring.main.keep-alive=true` chưa?** Tránh worker tự thoát ngay lúc startup vì mọi virtual thread đều là daemon.
- **Runbook sự cố đã đổi sang `jcmd Thread.dump_to_file -format=json` chưa?** Đảm bảo đội trực không chụp `jstack` rồi hoang mang vì "không thấy thread nào".

## 8. Góc phỏng vấn

:::interview "Virtual thread (Java 21) khác platform thread thế nào? Pinning là gì và bạn xử lý ra sao?"
**Virtual thread** (JEP 444) là thread siêu nhẹ do JVM lập lịch trên một nhóm nhỏ **carrier thread** (platform thread của OS, mặc định bằng số CPU) qua một `ForkJoinPool` riêng. Stack của nó lưu dạng continuation trên heap (vài trăm byte–KB lúc rỗi), cho phép mở hàng trăm nghìn luồng chờ I/O đồng thời với code tuần tự quen thuộc. Khi gặp blocking I/O hoặc khóa `java.util.concurrent`, JVM **unmount** virtual thread để carrier phục vụ việc khác.

**Pinning** là hiện tượng virtual thread bị ghim chặt vào carrier khi đang chờ, làm mất luôn một carrier suốt thời gian chờ đó:
1. **Nguyên nhân (JDK 21–23):** chờ bên trong khối `synchronized` (do monitor gắn với carrier OS thread) hoặc đang ở trong frame native (JNI).
2. **Phát hiện:** sự kiện JFR `jdk.VirtualThreadPinned` (chạy an toàn trên production); ở môi trường test JDK 21–23 có `-Djdk.tracePinnedThreads=full` (đã bỏ từ JDK 24).
3. **Xử lý:** thay `synchronized` quanh I/O bằng `ReentrantLock` (tốt nhất là nhả khóa trước khi gọi mạng), nâng cấp thư viện, hoặc lên **JDK 24+ (JEP 491)** nơi monitor đã gắn vào virtual thread nên `synchronized` không còn gây pinning.

**Follow-up hay gặp:**
- *"Pinning chỉ làm chậm thôi hay còn hậu quả nặng hơn?"* → Có thể gây **deadlock treo cứng toàn bộ service** dù CPU 0%: khi mọi carrier đều bị ghim bởi các virtual thread đang chờ một khóa đứng sau một virtual thread đang unmounted, không còn carrier nào để đánh thức thread đứng đầu hàng đợi.
- *"Tại sao không nên pool virtual thread?"* → Pool dùng để tái sử dụng tài nguyên tạo đắt tiền; virtual thread rất rẻ nên tạo mới mỗi task. Nếu mục đích là giới hạn đồng thời tới DB/API, hãy dùng `Semaphore`.

**Bị trừ điểm:** nói "virtual thread chạy nhanh hơn platform thread cho CPU-bound", khuyên tạo pool virtual thread, hoặc không biết JEP 491 (Java 24) đã giải quyết pinning của `synchronized`.
:::

:::interview "Cần gọi song song 10.000 API đối tác mỗi phút: chọn virtual thread, thread pool hay reactive? Bạn thiết kế giới hạn tải thế nào?"
Đây là bài toán **I/O-bound**: 10.000 lời gọi/phút ≈ 167 req/giây. Nếu mỗi lời gọi mất 300 ms, theo **Little's Law** cần ~50 lời gọi đồng thời lúc ổn định; khi đối tác chậm lên 2 giây, mức đồng thời vọt quá 330.
- **Virtual thread (Java 21+)** là lựa chọn cân bằng nhất: dùng `newVirtualThreadPerTaskExecutor()`, viết code đồng bộ dễ bảo trì, không sợ cạn pool khi đối tác chậm. (Reactive cho throughput tương đương nhưng tốn chi phí học và debug; platform thread pool tốn RAM stack và dễ cạn khi latency tăng.)
- **Phần quyết định nằm ở bảo vệ đối tác:** giới hạn đồng thời bằng `Semaphore` có `tryAcquire(timeout)` (hoặc rate limiter theo quota đối tác), đặt **connect/read timeout cứng trên `HttpClient`** (không chỉ dựa vào `orTimeout`), retry chỉ cho lỗi tạm thời & thao tác idempotent với backoff + jitter, và thêm circuit breaker. Nếu cần đảm bảo không mất dữ liệu khi pod restart, đưa từng lời gọi vào queue (Kafka/SQS).

**Follow-up hay gặp:**
- *"Bật virtual thread cho Spring Boot API thì cần chỉnh gì ở database?"* → **Không** tăng `maximum-pool-size` theo số virtual thread; giữ theo khả năng DB, hạ `connection-timeout` để fail-fast thay vì treo 30 giây, và chuyển sang theo dõi `hikaricp_connections_pending`.
- *"Khi đối tác trả HTTP 429 thì xử lý ra sao?"* → Tôn trọng header `Retry-After`, dùng exponential backoff + jitter (hoặc giảm permit động), tuyệt đối không retry ngay lập tức gây bão tải.

**Bị trừ điểm:** nghĩ bật virtual thread là tự giải quyết được quá tải đối tác, quên đặt timeout ở HTTP client, hoặc nói tăng HikariCP pool lên khớp với số virtual thread.
:::

## Key takeaways

- Virtual thread làm việc chờ I/O trở nên rẻ chứ không làm tác vụ CPU-bound chạy nhanh hơn; không tự ngắt vòng lặp CPU dài.
- Khi chờ I/O, JVM chép stack frame lên heap và unmount virtual thread để nhả carrier chạy việc khác trong khi code vẫn tuần tự.
- Trên JDK 21–23, chờ trong `synchronized` hoặc JNI gây pinning và có thể dẫn tới deadlock toàn pod; JEP 491 (JDK 24) gỡ pinning của `synchronized`.
- Bỏ giới hạn Tomcat làm nút thắt dời xuống HikariCP và downstream: luôn đặt `Semaphore` có timeout, HTTP timeout cứng và giảm `connection-timeout`.
- Không pool virtual thread, không cache object nặng trong `ThreadLocal`; dùng `ScopedValue` truyền ngữ cảnh và `StructuredTaskScope` để hủy sớm.
- Chẩn đoán production bằng JFR `jdk.VirtualThreadPinned` và `jcmd Thread.dump_to_file -format=json`; rollout canary trên cấu hình CPU thật.
