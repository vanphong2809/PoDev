---
id: art-spring-concurrency-models
slug: spring-concurrency-models
title: "Mô hình đồng thời trong Spring: MVC, WebFlux, virtual thread và @Async"
summary: "So sánh sâu Spring MVC platform thread, WebFlux và MVC + Virtual Threads (Java 21, Boot 3.2+); cơ chế @Async, truyền MDC/SecurityContext qua TaskDecorator, @Scheduled + ShedLock và vận hành production."
topic: spring
subtopic: "Spring MVC"
level: advanced
readTimeMin: 22
tags: [spring-mvc, webflux, virtual-threads, async, executor, context-propagation]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-25, q-spring-26]
relatedArticles: [spring-mvc-rest-basics, spring-boot-production, spring-realtime-sse-websocket, spring-multi-tenancy]
---

Một dịch vụ đối tác chậm lại 3 giây có thể làm cạn sạch 200 thread Tomcat của Spring MVC dù CPU chỉ mới 15% — nhưng vội vàng viết lại toàn bộ service sang WebFlux hay bật virtual thread mà không gắn bulkhead lại dễ làm sập thẳng database phía sau. Cộng thêm `@Async` với hàng đợi mặc định không giới hạn và bẫy mất `SecurityContext`/MDC khi nhảy thread, bài toán đồng thời trong Spring là nơi phân tách rõ nhất trình độ Senior. Bài này phân tích tận gốc cả bốn cơ chế trên Java 21 / Spring Boot 3.2+ và cách vận hành an toàn ngoài production.

*(Đã nắm tổng quan MVC vs WebFlux? Bạn có thể nhảy thẳng sang Mục 2 để xem sơ đồ luồng Virtual Thread & `@Async` `TaskDecorator`, Mục 3 cho bulkhead/ShedLock/BlockHound và Mục 6 cho metric production.)*

## 1. Tổng quan: bài toán và bản chất của mô hình đồng thời

### 1.1 Vấn đề thực tế trên production

Trang chi tiết sản phẩm của **ShopNow** gọi 3 service nội bộ (giá, tồn kho, đánh giá), bình thường mỗi lời gọi mất 100 ms. Service chạy Spring MVC trên Tomcat mặc định 200 thread. Trong đợt flash sale, đội dính liền ba sự cố:

- **Cạn thread dù CPU rảnh:** Service đánh giá chậm lên 3 giây. Áp dụng **Little's Law** (`Concurrency = Throughput × Latency`): bình thường `200 / 0,3s ≈ 666 req/s`; khi độ trễ nhảy lên 3 giây, thông lượng tối đa tụt xuống còn `200 / 3s ≈ 66 req/s` (số liệu minh hoạ). Chỉ sau vài chục giây, cả 200 thread ngồi chờ socket trong khi CPU mới 15%, kéo cả health check xếp hàng theo.
- **Tranh cãi kiến trúc:** Một nửa đội đòi chuyển sang WebFlux, nửa kia đòi bật `spring.threads.virtual.enabled=true` mà chưa đánh giá ảnh hưởng lên HikariCP.
- **`@Async` mất lỗi và mất ngữ cảnh:** Luồng gửi email xác nhận dùng `@Async` gặp SMTP lỗi nhưng **không có cảnh báo nào**; dòng log mất `traceId` nên không nối được với request gốc; một tác vụ nền khác văng lỗi "chưa đăng nhập" do mất `SecurityContext`.

### 1.2 Ba mô hình đồng thời và bản chất "chỗ ngồi chờ"

**Mô hình đồng thời** quy định cách Spring phân bổ thread cho request:
- **Spring MVC + Platform Thread:** Mỗi request giữ trọn **1 OS thread** (nặng ~1 MB stack) từ lúc vào tới lúc trả response, kể cả lúc chờ DB/HTTP.
- **Spring WebFlux (Reactor / Netty):** Chỉ dùng vài thread **event loop** (mặc định bằng số CPU, tối thiểu 4) chạy non-blocking I/O (`WebClient`, R2DBC) qua chuỗi `Mono`/`Flux`. Tuyệt đối **không được chặn** event loop.
- **Spring MVC + Virtual Thread (Java 21+, Spring Boot 3.2+):** Code giữ nguyên phong cách tuần tự blocking, nhưng mỗi request chạy trên một **virtual thread** siêu nhẹ; khi chạm I/O, JVM tự gỡ nó khỏi OS carrier thread để chạy virtual thread khác.

```text
MVC + Platform Thread : 200 OS thread -> giữ chặt thread suốt lúc chờ I/O
WebFlux (Netty)       : ~CPU event loop -> không chặn, lập trình Mono/Flux
MVC + Virtual Thread  : hàng nghìn virtual thread -> chờ I/O thì nhả carrier
```

**Mô hình tư duy cốt lõi:** Với service chờ I/O, thread chỉ là **chỗ ngồi chờ**. Đổi sang WebFlux hay virtual thread giúp chỗ ngồi rẻ hơn, **không làm database hay service đánh giá nhanh lên**. Nó thực chất là **dời điểm nghẽn** từ "cạn thread Tomcat" xuống "cạn connection pool HikariCP" hoặc "đánh sập downstream". Vì vậy timeout cứng và **bulkhead** (giới hạn số lời gọi đồng thời tới một phụ thuộc) luôn là điều kiện tiên quyết.

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 MVC Platform Thread vs MVC Virtual Thread: điểm nghẽn dời đi đâu

Khi bật `spring.threads.virtual.enabled=true` trên Spring Boot 3.2+ (Java 21+), Tomcat không lấy thread từ pool 200 nữa mà tạo một virtual thread mới cho mỗi request. Đồng thời Boot cũng chuyển executor mặc định của `@Async` (`SimpleAsyncTaskExecutor`) và `@Scheduled` sang virtual thread. Sơ đồ dưới đây cho thấy vì sao virtual thread giải thoát CPU/Tomcat nhưng lại đẩy áp lực thẳng xuống HikariCP và downstream:

```flow
title: So sánh chờ I/O: Platform Thread vs Virtual Thread (Java 21+)
actors: Client (500 req/s), Tomcat / JVM, ReviewService (3s), HikariCP (10 conn)
note: Mô hình cũ: MVC + Platform Thread (max 200)
Client (500 req/s) -> Tomcat / JVM: 200 request chiếm sạch 200 OS thread
Tomcat / JVM -> ReviewService (3s): 200 thread đứng chờ socket 3s | Request thứ 201+ (kể cả API không gọi Review) phải xếp hàng.
note: Mô hình mới: MVC + Virtual Thread (không giới hạn thread)
Client (500 req/s) -> Tomcat / JVM: tạo 500 virtual thread, chạm I/O thì nhả carrier
Tomcat / JVM -> ReviewService (3s): dội cùng lúc 1.500 lời gọi tới ReviewService! | Nếu không có Bulkhead, ReviewService sập.
Tomcat / JVM -x HikariCP (10 conn): hàng trăm virtual thread tranh 10 DB connection | hikaricp.connections.pending tăng dựng đứng -> timeout!
```

Một lưu ý quan trọng theo phiên bản JVM: trên **JDK 21–23**, nếu virtual thread thực hiện blocking I/O bên trong khối `synchronized` sẽ xảy ra **pinning** (ghim chặt OS carrier thread không nhả được, giảm mạnh khả năng mở rộng — hãy đổi sang `ReentrantLock` cho các vùng có I/O). Từ **JDK 24** (JEP 491), phần lớn tình huống pinning với `synchronized` đã được JVM xử lý.

### 2.2 Spring WebFlux và 5 điểm khác biệt sống còn của Reactor

WebFlux chạy trên Netty và thư viện **Project Reactor**. Rất nhiều đội chuyển sang WebFlux bị chậm hơn cả MVC vì mang tư duy tuần tự áp vào 5 quy tắc khác hẳn sau:

1. **Lắp ráp trước, chạy sau (lazy):** Viết `webClient.get()...bodyToMono(Price.class).map(...)` chỉ dựng bản thiết kế; không một byte HTTP nào được gửi cho tới khi có ai đó **subscribe** (WebFlux tự subscribe vào `Mono`/`Flux` trả về từ controller; nếu bạn tạo `Mono` nhưng quên trả ra hay nối vào chuỗi, nó không bao giờ chạy).
2. **Thread đi theo tín hiệu:** Toán tử chạy trên thread vừa phát tín hiệu (thường là event loop `reactor-http-nio`). Dùng `publishOn(scheduler)` để đổi thread cho phần *phía sau* chuỗi, và `subscribeOn(scheduler)` để chọn thread nơi *bắt đầu* chuỗi.
3. **Cô lập blocking sang `Schedulers.boundedElastic()`:** JDBC, JPA, `RestTemplate`, `RestClient` và `.block()` đều là blocking — gọi trực tiếp trên event loop sẽ làm đứng toàn bộ request dùng chung thread đó. Phải đẩy sang `boundedElastic` (pool giới hạn mặc định `10 × số CPU` thread) và gắn **BlockHound** trong test để bắt lỗi tự động.
4. **Backpressure:** Bên nhận báo tốc độ chịu tải qua `request(n)` để bên gửi chậm lại, tránh tràn RAM. Cơ chế này cực giá trị với streaming dài (SSE, Kafka stream), nhưng ít ý nghĩa cho REST request-response đơn lẻ.
5. **Không dùng `ThreadLocal`:** Một request nhảy qua nhiều thread nên `ThreadLocal` vô dụng; Reactor dùng `Context` bất biến gắn theo chuỗi đăng ký (Spring Security và Micrometer Tracing tích hợp sẵn vào đây). Stack trace lỗi reactive chủ yếu chứa frame nội bộ của Reactor — cần toán tử `checkpoint("tên")` hoặc `Hooks.onOperatorDebug()` (tốn CPU) để lần ra điểm lỗi.

### 2.3 Cơ chế `@Async`, mất `ThreadLocal` và mặc định nguy hiểm của `@Scheduled`

Khi bật `@EnableAsync`, Spring bọc bean có `@Async` bằng **AOP proxy**. Lời gọi từ bean bên ngoài được proxy đóng gói thành tác vụ giao cho `TaskExecutor` rồi trả về ngay. Ba điểm rất hay dính bug:

- **Executor mặc định có hàng đợi vô hạn:** Spring Boot tạo sẵn bean `applicationTaskExecutor` (`ThreadPoolTaskExecutor` với 8 core thread nhưng `queueCapacity = Integer.MAX_VALUE`). Khi downstream chậm, tác vụ dồn mãi vào RAM cho tới khi OOM, và mất trắng toàn bộ khi restart pod. (Khi bật virtual thread, Boot dùng `SimpleAsyncTaskExecutor` chạy mỗi tác vụ trên 1 virtual thread).
- **Exception phụ thuộc kiểu trả về:** Method `@Async void` ném exception chỉ gửi tới `AsyncUncaughtExceptionHandler` (mặc định log error đơn lẻ, người gọi hoàn toàn không hay biết). Method trả `CompletableFuture<T>` giữ exception bên trong future cho caller xử lý.
- **Mất ngữ cảnh `ThreadLocal` và ranh giới transaction:** `SecurityContextHolder`, **MDC** (`traceId`, `requestId`), `RequestContextHolder` và trạng thái transaction đều nằm trong `ThreadLocal` của thread gốc. Thread worker của `@Async` không nhìn thấy gì — thậm chí nếu `@Async` được gọi *bên trong* `@Transactional`, thread worker có thể chạy **trước khi** transaction gốc kịp commit dữ liệu! Cách truyền ngữ cảnh đúng là dùng **`TaskDecorator`** (hoặc `ContextPropagatingTaskDecorator` có sẵn từ Spring 6.1 kết hợp Micrometer Context Propagation, `DelegatingSecurityContextAsyncTaskExecutor` của Spring Security):

```flow
title: Luồng @Async qua Proxy, TaskDecorator truyền ngữ cảnh và xử lý lỗi
actors: OrderService (HTTP Thread), Async Proxy, TaskDecorator, EmailWorker Thread
OrderService (HTTP Thread) -> Async Proxy: sendConfirmation(orderId) | Chạy sau commit qua @TransactionalEventListener.
Async Proxy -> TaskDecorator: decorate(runnable) | Chạy trên HTTP Thread: chụp MDC và SecurityContext!
TaskDecorator --> Async Proxy: wrappedRunnable
Async Proxy -> EmailWorker Thread: submit vào emailExecutor (queue <= 500)
Async Proxy --> OrderService (HTTP Thread): trả về ngay (không chờ SMTP)
EmailWorker Thread -> EmailWorker Thread: nạp MDC & SecurityContext -> chạy gửi email
EmailWorker Thread -> EmailWorker Thread: finally: MDC.clear() & SecurityContextHolder.clearContext() | Bắt buộc dọn vì thread pool được tái sử dụng.
EmailWorker Thread -x EmailWorker Thread: nếu SMTP lỗi (void) -> AsyncUncaughtExceptionHandler | Ghi log + tăng metric lỗi, không im lặng nuốt.
```

Về **`@Scheduled` (`@EnableScheduling`)**, Spring Boot mặc định cấu hình `ThreadPoolTaskScheduler` chỉ có **1 thread duy nhất** (`spring.task.scheduling.pool.size=1`) dùng chung cho mọi job — một job đối soát chạy 10 phút sẽ làm tắc toàn bộ job khác (trừ khi bật virtual thread). Cần phân biệt `fixedRate` (đếm từ lúc bắt đầu, không chạy chồng lên chính nó trên scheduler mặc định), `fixedDelay` (đếm sau khi lần trước kết thúc), luôn gắn `zone = "Asia/Ho_Chi_Minh"` cho `cron`, và nhớ rằng chạy 6 pod nghĩa là mỗi cron job sẽ chạy **6 lần** nếu không có khoá phân tán.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Bật Virtual Thread kèm Timeout, Bulkhead và gọi song song

Không bao giờ bật virtual thread một mình; luôn đi kèm timeout chặt trên HikariCP và bulkhead (ví dụ `Semaphore` hoặc Resilience4j `Bulkhead`) cho từng downstream:

```yaml
spring:
  threads:
    virtual:
      enabled: true               # Java 21+, Spring Boot 3.2+
  datasource:
    hikari:
      maximum-pool-size: 30
      connection-timeout: 2000    # Fail-fast sau 2s thay vì treo 30s mặc định
```

Bảo vệ service đánh giá không bắt buộc bằng `Semaphore(50)` + read timeout 800 ms (quá tải thì degrade trả rỗng ngay lập tức):

```java
@Component
public class ReviewClient {
    private final RestClient http;
    private final Semaphore permits = new Semaphore(50); // Tối đa 50 lời gọi đồng thời

    public ReviewClient(RestClient.Builder builder) {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofMillis(800));
        this.http = builder.baseUrl("http://review-service").requestFactory(factory).build();
    }

    public List<Review> top(String sku) {
        if (!permits.tryAcquire()) {
            return List.of(); // Quá tải: degrade tức thì, không chờ
        }
        try {
            return http.get()
                    .uri("/reviews/{sku}?limit=5", sku)
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
        } catch (RestClientException e) {
            return List.of();
        } finally {
            permits.release();
        }
    }
}
```

Khi cần gọi song song 3 service (giá, tồn kho, đánh giá — mỗi cái 100 ms) để rút tổng độ trễ từ 300 ms xuống ~100 ms trong Spring MVC, dùng `Executors.newVirtualThreadPerTaskExecutor()` (nhớ truyền dữ liệu người dùng tường minh qua tham số thay vì trông chờ `ThreadLocal`):

```java
public ProductPage load(String sku, Long userId) {
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
        var price = executor.submit(() -> pricing.price(sku, userId));
        var stock = executor.submit(() -> inventory.stock(sku));
        var reviews = executor.submit(() -> reviewClient.top(sku));
        return new ProductPage(price.get(), stock.get(), reviews.get());
    } catch (Exception e) {
        throw new ProductLoadException("Không tải được trang sản phẩm " + sku, e);
    }
}
```

### 3.2 Cấu hình `@Async` an toàn: executor hữu hạn, `TaskDecorator` và xử lý lỗi

Tạo executor riêng có giới hạn hàng đợi, tiền tố tên thread, graceful shutdown, sao chép + dọn sạch `MDC`/`SecurityContext` và ghi log/metric khi `void` ném lỗi:

```java
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    @Bean("emailExecutor")
    ThreadPoolTaskExecutor emailExecutor() {
        var ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(4);
        ex.setMaxPoolSize(8);
        ex.setQueueCapacity(500);
        ex.setThreadNamePrefix("email-");
        ex.setTaskDecorator(contextCopyingDecorator());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(20);
        return ex;
    }

    static TaskDecorator contextCopyingDecorator() {
        return task -> {
            Map<String, String> mdc = MDC.getCopyOfContextMap();
            SecurityContext sec = SecurityContextHolder.getContext();
            return () -> {
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                SecurityContextHolder.setContext(sec);
                try {
                    task.run();
                } finally {
                    MDC.clear();
                    SecurityContextHolder.clearContext();
                }
            };
        };
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (ex, method, params) ->
                log.error("Tác vụ @Async {} thất bại", method.getName(), ex);
    }
}
```

### 3.3 Chống chạy trùng `@Scheduled` trên nhiều pod bằng ShedLock

Tăng `spring.task.scheduling.pool.size: 4` để các job không chặn nhau, và gắn **ShedLock** (`usingDbTime()` tránh lệch đồng hồ giữa các pod) để mỗi chu kỳ chỉ 1 pod thực thi:

```java
@Bean
LockProvider lockProvider(DataSource dataSource) {
    return new JdbcTemplateLockProvider(
            JdbcTemplateLockProvider.Configuration.builder()
                    .withJdbcTemplate(new JdbcTemplate(dataSource))
                    .usingDbTime()
                    .build());
}

@Component
public class RevenueReportJob {
    @Scheduled(cron = "0 0 2 * * *", zone = "Asia/Ho_Chi_Minh")
    @SchedulerLock(name = "revenue-report", lockAtMostFor = "PT20M", lockAtLeastFor = "PT1M")
    public void sendDailyReport() {
        reportService.sendYesterday(); // Vẫn thiết kế idempotent phòng job chạy quá 20 phút
    }
}
```

Đặt `lockAtMostFor` lớn hơn thời gian chạy xấu nhất để pod chết giữa chừng không khoá job vĩnh viễn, và `lockAtLeastFor` để pod lệch đồng hồ vài giây không chạy lặp. Với job nặng hoặc tách biệt hẳn, dùng **Kubernetes CronJob** còn gọn hơn khoá phân tán.

### 3.4 Gọi JPA blocking từ WebFlux và kiểm chứng bằng JUnit + BlockHound

Nếu gateway WebFlux buộc phải gọi một repository JPA cũ, bọc trong `Mono.fromCallable` và đẩy sang `Schedulers.boundedElastic()` (nhớ `@Transactional` không lan xuyên qua chuỗi reactive):

```java
@GetMapping("/promotions/{code}")
public Mono<PromotionDto> get(@PathVariable String code) {
    return Mono.fromCallable(() -> promotions.findActiveByCode(code))
               .subscribeOn(Schedulers.boundedElastic())
               .flatMap(Mono::justOrEmpty)
               .map(PromotionDto::from)
               .timeout(Duration.ofMillis(500));
}
```

Với dự án WebFlux, gọi `BlockHound.install()` trong bộ test để chặn đứng mọi lời gọi blocking lọt vào event loop ngay từ CI. Còn với `TaskDecorator`, viết một unit test ngắn khoá chắc cả hai chiều: **truyền được MDC sang worker** và **dọn sạch MDC sau khi xong**:

```java
@Test
void taskDecoratorPropagatesAndClearsMdcOnWorkerThread() throws Exception {
    MDC.put("requestId", "req-99");
    AtomicReference<String> seenInWorker = new AtomicReference<>();
    AtomicReference<String> afterTask = new AtomicReference<>();
    var pool = Executors.newSingleThreadExecutor();
    try {
        Runnable wrapped = AsyncConfig.contextCopyingDecorator()
                .decorate(() -> seenInWorker.set(MDC.get("requestId")));
        pool.submit(wrapped).get();
        pool.submit(() -> afterTask.set(MDC.get("requestId"))).get();
    } finally {
        MDC.clear();
        pool.shutdown();
    }
    assertThat(seenInWorker.get()).isEqualTo("req-99");
    assertThat(afterTask.get()).isNull(); // Thread pool sạch sẽ cho tác vụ kế tiếp
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Chặn event loop trong WebFlux

- **Triệu chứng:** Service WebFlux chậm hơn cả MVC dù tải thấp; một truy vấn DB chậm kéo toàn bộ endpoint khác tăng độ trễ đồng loạt.
- **Nguyên nhân:** Gọi JDBC, JPA, `RestTemplate`, `RestClient` hoặc `.block()` trực tiếp trên thread event loop `reactor-http-nio`.
- **Cách phát hiện:** Cài `BlockHound.install()` trong test tích hợp; hoặc chụp thread dump thấy thread `reactor-http-nio` kẹt ở `SocketInputStream.read`.
- **Cách sửa:** Chuyển sang `WebClient` / R2DBC; phần blocking bắt buộc phải bọc `subscribeOn(Schedulers.boundedElastic())`, hoặc đổi hẳn sang MVC + Virtual Thread nếu hệ thống chủ yếu dùng JPA.

### 4.2 Bật Virtual Thread mà quên Bulkhead và giới hạn Connection Pool

- **Triệu chứng:** Vừa bật `spring.threads.virtual.enabled=true`, ứng dụng lập tức bắn lỗi `HikariPool - Connection is not available` và làm sập service đối tác phía sau.
- **Nguyên nhân:** Trần 200 thread Tomcat trước đây vô tình làm van tiết lưu. Bỏ trần thread khiến toàn bộ tải đổ thẳng xuống 10 connection HikariCP và downstream không chịu nổi.
- **Cách phát hiện:** Metric `hikaricp.connections.pending` dựng đứng và số lời gọi đồng thời tới downstream tăng đột biến ngay sau deploy.
- **Cách sửa:** Bọc từng downstream bằng bulkhead (`Semaphore`/Resilience4j), đặt `connection-timeout` ngắn (1–3s) và tính lại kích thước pool dựa trên tải thực tế của DB.

### 4.3 `@Async` lặng lẽ chạy đồng bộ hoặc chạy trước khi transaction commit

- **Triệu chứng:** Request vẫn chậm bằng thời gian gửi email; hoặc tác vụ `@Async` truy vấn `orderRepo.findById(orderId)` báo không tìm thấy đơn vừa lưu.
- **Nguyên nhân:** Thiếu `@EnableAsync`, gọi qua `this.` (self-invocation bỏ qua AOP proxy), method không `public`; hoặc gọi `@Async` bên trong `@Transactional` nên thread worker chạy trước lúc transaction gốc commit.
- **Cách phát hiện:** In tên thread trong method `@Async` — thấy `http-nio-...` thay vì `email-...` nghĩa là chạy đồng bộ; log thấy `OrderNotFoundException` rải rác ngay sau lúc tạo đơn.
- **Cách sửa:** Bật `@EnableAsync`, tách method sang bean khác, và kích hoạt tác vụ phụ sau khi commit bằng `@TransactionalEventListener(phase = AFTER_COMMIT)`.

### 4.4 Hàng đợi `@Async` vô hạn và mất việc khi restart pod

- **Triệu chứng:** RAM tăng đều khi SMTP chậm; sau mỗi đợt rolling deploy, hàng trăm email xác nhận đơn biến mất không dấu vết.
- **Nguyên nhân:** Dùng `applicationTaskExecutor` mặc định (`queueCapacity = Integer.MAX_VALUE`) cho việc quan trọng; tác vụ nằm trong RAM sẽ mất sạch khi JVM dừng.
- **Cách phát hiện:** Metric `executor.queued` tăng liên tục không giảm; đối chiếu số đơn thành công với số email thực gửi sau lúc deploy.
- **Cách sửa:** Khai báo executor riêng có `queueCapacity` hữu hạn + `setWaitForTasksToCompleteOnShutdown(true)`. Với việc bắt buộc không được mất (email đơn hàng, đồng bộ tồn kho), dùng **message queue** hoặc **Transactional Outbox**.

:::pitfall Lỗi trong method `@Async void` gần như vô hình
Khi method `@Async` trả `void` ném exception, thread caller đã trả response xong nên không hề hay biết. Nếu không cài `AsyncUncaughtExceptionHandler` có log chuẩn kèm tăng counter metric alert, lỗi có thể âm thầm kéo dài nhiều ngày. Với luồng cần xử lý kết quả hoặc lỗi, hãy trả về `CompletableFuture<T>` hoặc dùng message queue có DLQ.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh ba mô hình đồng thời trong Spring Boot 3.2+ (Java 21+):**

| Tiêu chí | MVC + Platform Thread | MVC + Virtual Thread | WebFlux |
|---|---|---|---|
| Trần request chờ I/O | Số thread Tomcat (200) | Gần như không (dời xuống DB/downstream) | Gần như không |
| Phong cách code & debug | Tuần tự, stack trace rõ | Tuần tự, stack trace rõ | Reactive `Mono`/`Flux`, stack trace khó đọc |
| JDBC / JPA / `@Transactional` | Dùng trực tiếp | Dùng trực tiếp | Cần R2DBC hoặc `boundedElastic` |
| `ThreadLocal` / MDC | Hoạt động bình thường | Hoạt động (tránh cache object nặng trong `ThreadLocal`) | Không dùng được (dùng Reactor `Context`) |
| Backpressure & Streaming | Hạn chế | Hạn chế | Mạnh nhất |
| Phù hợp nhất | CRUD tải vừa, JDK < 21 | **Mặc định khuyên dùng** cho CRUD chờ I/O trên Java 21+ | API Gateway, SSE/WebSocket tải cực lớn |

**So sánh cơ chế chạy tác vụ nền:**

| Cơ chế | Mất khi restart? | Tự retry? | Phù hợp khi |
|---|---|---|---|
| `@Async` / `@TransactionalEventListener` + `@Async` | Có | Tự viết | Tác vụ phụ chấp nhận mất (ghi audit nhẹ, bắn metric) |
| **Message Queue / Transactional Outbox** | **Không** | **Có (kèm DLQ)** | Email xác nhận, thanh toán, đồng bộ kho |
| **K8s CronJob / Quartz / JobRunr** | **Không** | **Có** | Job định kỳ nặng, cần lịch sử thực thi |

**Khi nào KHÔNG nên đổi mô hình đồng thời:**
- **Service CPU-bound** (mã hoá video, nén ảnh, tính toán toán học nặng): cả WebFlux lẫn virtual thread đều **không giúp tăng tốc** vì CPU mới là nút thắt — cần tối ưu thuật toán hoặc thêm core CPU.
- **Service MVC hiện tại vẫn đạt SLO và `tomcat.threads.busy` còn dư nhiều:** Đừng viết lại sang WebFlux theo phong trào; nếu gặp treo khi downstream chậm, 90% trường hợp sửa bằng timeout + bulkhead đã đủ.

```text
Service chủ yếu tính toán nặng (CPU-bound)?
  ├─ Có    -> MVC + Platform Thread (thêm CPU / tối ưu thuật toán)
  └─ Không -> Cần streaming, backpressure, gateway kết nối dài cực lớn?
               ├─ Có    -> Spring WebFlux (+ BlockHound trong CI)
               └─ Không -> Đang chạy Java 21+ & Spring Boot 3.2+?
                            ├─ Có    -> MVC + Virtual Thread + Bulkhead + Timeout
                            └─ Không -> MVC + Platform Thread + Timeout chặt
```

## 6. Vận hành production

### 6.1 Metric bắt buộc theo dõi và đặt cảnh báo

Spring Boot tự đăng ký các metric Micrometer cho Tomcat, HikariCP và mọi `TaskExecutor` khai báo dạng `@Bean`:

| Thành phần | Metric Micrometer / JFR | Tín hiệu cảnh báo sớm |
|---|---|---|
| Tomcat (Platform) | `tomcat.threads.busy` / `tomcat.threads.config.max` | Busy vượt 80% kéo dài → sắp cạn thread, request xếp hàng |
| HikariCP | `hikaricp.connections.pending`, `.timeout` | `pending > 0` kéo dài (đặc biệt ngay sau khi bật virtual thread) |
| `@Async` Executor | `executor.active`, `executor.queued`, `executor.completed` | `executor.queued` tăng đều không tụt → downstream nền đang tắc |
| Downstream HTTP | `http.client.requests` (p99, 5xx) + bulkhead rejected | Độ trễ đối tác tăng hoặc bulkhead bắt đầu từ chối |
| Virtual Thread (JDK 21–23) | Sự kiện JFR `jdk.VirtualThreadPinned` | Xuất hiện pinning kéo dài > 20 ms trên các luồng nóng |

### 6.2 Công cụ chẩn đoán và checklist triển khai

- **Chẩn đoán pinning trên JDK 21–23:** Chạy staging/load test với cờ `-Djdk.tracePinnedThreads=short` hoặc ghi Java Flight Recorder (`jcmd <pid> JFR.start`) lọc sự kiện `jdk.VirtualThreadPinned` để tìm các thư viện cũ hoặc khối `synchronized` có chứa I/O.
- **Chẩn đoán nghẽn sau khi bật virtual thread:** Luôn đối chiếu song song 3 biểu đồ: `http.server.requests` p99, `hikaricp.connections.pending` và latency downstream. Nếu p99 tăng mà CPU thấp và `pending` cao, hãy kiểm tra transaction quá dài hoặc thiếu timeout HTTP bên trong `@Transactional` (xem [Vận hành Spring Boot production](spring-boot-production)).
- **Graceful shutdown đồng bộ:** Bật `server.shutdown=graceful` (mặc định từ Boot 3.4), cấu hình `setWaitForTasksToCompleteOnShutdown(true)` + `setAwaitTerminationSeconds(20)` cho mọi `ThreadPoolTaskExecutor`, và đảm bảo `terminationGracePeriodSeconds` của Kubernetes lớn hơn tổng thời gian tắt của Spring.

## 7. Checklist áp dụng và Review PR

- **Trước khi bật virtual thread, mọi HTTP client và DB query đã có timeout + bulkhead chưa?** Kiểm tra `hikaricp.connection-timeout` (1–3s) và giới hạn gọi đồng thời tới downstream.
- **Mọi method `@Async` có dùng executor riêng có `queueCapacity` hữu hạn không?** Chặn việc thả nổi trên `applicationTaskExecutor` hàng đợi vô hạn.
- **Executor của `@Async` đã gắn `TaskDecorator` truyền và dọn sạch MDC / `SecurityContext` trong `finally` chưa?**
- **Method `@Async` có đang bị gọi nội bộ qua `this.` hay gọi giữa transaction chưa commit không?** Với luồng cần dữ liệu đã lưu, kiểm tra đã dùng `@TransactionalEventListener(AFTER_COMMIT)` chưa.
- **Tác vụ nền bắt buộc thành công có đang lạm dụng `@Async` in-memory không?** Đề nghị chuyển sang Outbox / message queue.
- **Job `@Scheduled` chạy trên nhiều pod đã có ShedLock (hoặc tách sang K8s CronJob) và cấu hình `zone` tường minh chưa?**

## 8. Góc phỏng vấn

:::interview "Spring MVC, WebFlux hay MVC + Virtual Thread: bạn chọn mô hình nào cho service chủ yếu chờ I/O?"
So sánh bản chất tài nguyên và điểm nghẽn:

1. **MVC + Platform Thread:** Mỗi request giữ 1 OS thread suốt lúc chờ I/O; giới hạn ở 200 thread Tomcat nên dễ cạn thread khi downstream chậm dù CPU rảnh (theo Little's Law).
2. **WebFlux:** Dùng vài thread event loop non-blocking, mạnh về streaming và backpressure, nhưng đòi hỏi toàn bộ stack non-blocking (`WebClient`, R2DBC), khó debug, chỉ một lời gọi blocking (JDBC, `.block()`) cũng làm đứng cả event loop.
3. **MVC + Virtual Thread (Java 21+, Boot 3.2+):** Bật `spring.threads.virtual.enabled=true` giữ nguyên code tuần tự, JDBC/JPA và stack trace dễ đọc mà vẫn chịu được hàng nghìn request chờ I/O nhờ JVM gỡ virtual thread khỏi carrier khi block.

**Kết luận thực chiến:** Với đa số service CRUD chờ DB/HTTP trên Java 21+, chọn **MVC + Virtual Thread**; chỉ chọn WebFlux khi cần streaming, backpressure hoặc làm gateway chịu hàng chục nghìn kết nối dài. Dù chọn mô hình nào, việc đầu tiên luôn là đặt **timeout cứng** và **bulkhead**.

**Follow-up hay gặp:**
- *"Bật virtual thread xong thì điểm nghẽn thường dời đi đâu đầu tiên?"* → Dời xuống **connection pool database** (`hikaricp.connections.pending` tăng vọt) và **service downstream** (bị dội hàng nghìn lời gọi đồng thời). Cần gắn bulkhead (`Semaphore`/Resilience4j) và rà lại pool size + `connection-timeout`.
- *"Vì sao không được gọi JPA/JDBC trực tiếp trong handler WebFlux? Nếu buộc phải gọi thì sao?"* → Vì JDBC là blocking, sẽ giữ chặt 1 trong số ít thread event loop của Netty, làm chậm mọi request khác dùng chung thread đó. Nếu buộc phải gọi tạm thời, phải bọc `Mono.fromCallable(...)` kết hợp `.subscribeOn(Schedulers.boundedElastic())` và dùng **BlockHound** trong test để phát hiện blocking lọt lưới.

**Bị trừ điểm:** nói "WebFlux luôn nhanh hơn MVC", hoặc bật virtual thread mà không nhắc tới giới hạn tải xuống DB/downstream và pinning trên JDK 21–23.
:::

:::interview "`@Async` hoạt động thế nào? Phân tích các bẫy về executor mặc định, exception và mất ngữ cảnh."
- **Cơ chế:** `@EnableAsync` tạo **AOP proxy**; lời gọi từ bean ngoài được đóng gói nộp cho `TaskExecutor` và trả về ngay. Self-invocation (`this.`), method `private` hoặc quên `@EnableAsync` khiến method chạy đồng bộ bình thường.
- **Bốn bẫy kinh điển:**
  1. **Hàng đợi không giới hạn:** `applicationTaskExecutor` mặc định có 8 core thread nhưng queue vô hạn → dễ OOM khi downstream chậm và mất sạch tác vụ khi restart. Cần khai báo executor riêng có `queueCapacity` + graceful shutdown.
  2. **Mất exception:** Method `void` chỉ đẩy lỗi tới `AsyncUncaughtExceptionHandler` (dễ bỏ sót); cần trả `CompletableFuture<T>` hoặc cấu hình handler log + cảnh báo metric.
  3. **Mất `ThreadLocal`:** `SecurityContext`, MDC (`traceId`/`requestId`) và transaction không tự sang thread mới → phải sao chép bằng `TaskDecorator` (hoặc `ContextPropagatingTaskDecorator` Spring 6.1+) và nhớ dọn trong `finally`.
  4. **Không bền vững:** Tác vụ bắt buộc không được mất (email đơn hàng, sự kiện nghiệp vụ) phải dùng **message queue** hoặc **Transactional Outbox**.

**Follow-up hay gặp:**
- *"Tác vụ `@Async` gọi bên trong `@Transactional` có đọc được bản ghi vừa `save()` không?"* → Không chắc chắn (thường là không thấy), vì tác vụ chạy trên thread khác không chung transaction và có thể chạy **trước khi** transaction gốc commit. Phải gắn `@TransactionalEventListener(phase = AFTER_COMMIT)` để chỉ kích hoạt `@Async` sau khi DB đã commit.
- *"Làm sao truyền `traceId` và `SecurityContext` sang `@Async` mà không tự viết boilerplate?"* → Dùng `ContextPropagatingTaskDecorator` (Spring 6.1 + Micrometer Context Propagation) cho trace/MDC và `DelegatingSecurityContextAsyncTaskExecutor` của Spring Security.

**Bị trừ điểm:** dùng executor mặc định cho tác vụ quan trọng, quên dọn `ThreadLocal` trong `finally`, hoặc coi `@Async` là cơ chế đảm bảo không mất việc.
:::

## Key takeaways

- Mô hình đồng thời chỉ làm "chỗ ngồi chờ I/O" rẻ hơn chứ không làm DB hay downstream nhanh hơn; timeout cứng và bulkhead luôn là bước đầu tiên.
- Với đa số service CRUD chờ I/O trên Java 21+ / Boot 3.2+, MVC + Virtual Thread đơn giản và dễ vận hành hơn WebFlux; giữ WebFlux cho streaming/gateway.
- Bật virtual thread làm điểm nghẽn dời sang HikariCP và downstream: luôn theo dõi `hikaricp.connections.pending` và tránh block trong `synchronized` (JDK 21–23).
- `@Async` cần executor riêng có `queueCapacity` hữu hạn, `AsyncUncaughtExceptionHandler` có cảnh báo, và `TaskDecorator` truyền/dọn MDC + `SecurityContext`.
- Kết hợp `@TransactionalEventListener(AFTER_COMMIT)` khi tác vụ `@Async` cần dữ liệu đã commit; việc bắt buộc không được mất phải dùng Outbox hoặc message queue.
- `@Scheduled` mặc định chỉ có 1 thread và chạy lặp trên mọi pod: tăng pool size, đặt `zone` rõ ràng và dùng ShedLock hoặc K8s CronJob.
