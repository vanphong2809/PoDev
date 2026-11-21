---
id: art-spring-concurrency-models
slug: spring-concurrency-models
title: "Mô hình đồng thời trong Spring: MVC, WebFlux, virtual thread và @Async"
summary: "Spring MVC, WebFlux và MVC chạy trên virtual thread khác nhau ở đâu, chọn mô hình nào cho service chủ yếu chờ I/O, @Async hoạt động ra sao và vì sao exception, SecurityContext, MDC bị mất khi chuyển thread."
topic: spring
subtopic: "Spring MVC"
level: advanced
readTimeMin: 23
tags: [spring-mvc, webflux, virtual-threads, async, executor, context-propagation]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-25, q-spring-26]
relatedArticles: [spring-mvc-rest-basics, spring-boot-production, spring-realtime-sse-websocket, spring-multi-tenancy]
---

Một service Spring Boot phục vụ được bao nhiêu request đồng thời, và chuyện gì xảy ra khi một hệ thống phía sau chậm lại, phụ thuộc vào **mô hình đồng thời** bạn chọn: mỗi request một platform thread (Spring MVC truyền thống), vài thread event loop (WebFlux), hay mỗi request một virtual thread (Spring MVC trên Java 21). Cùng nhóm câu hỏi này là `@Async`: một annotation trông đơn giản nhưng hay làm mất exception, mất thông tin đăng nhập và mất dấu log khi chuyển việc sang thread khác.

## 1. Tổng quan: mô hình đồng thời trong Spring là gì và tại sao cần chọn đúng

Mục này trả lời: các mô hình khác nhau ở cách dùng thread, và vì sao lựa chọn đó quyết định hành vi khi tải tăng.

### 1.1 Vấn đề cần giải quyết

API trang chi tiết sản phẩm của **ShopNow** gọi ba service (giá, tồn kho, đánh giá), mỗi lời gọi khoảng 100 ms. Service chạy Spring MVC trên Tomcat với tối đa 200 thread.

- Ngày flash sale, service đánh giá chậm lên 3 giây. Trong vài chục giây, cả 200 thread Tomcat đều **đang chờ** service đánh giá, mọi API khác (kể cả health check) xếp hàng. CPU chỉ dùng 15%.
- Một nhóm đề xuất viết lại bằng WebFlux, nhóm khác đề xuất bật virtual thread. Không ai chắc cái nào phù hợp.
- Gửi email xác nhận bằng `@Async`. Khi SMTP lỗi, **không có log lỗi nào**; người dùng không nhận email. Log của tác vụ email cũng **mất trace id**, không nối được với request gốc; và một tác vụ `@Async` khác báo "chưa đăng nhập" vì không thấy `SecurityContext`.

### 1.2 Mô hình đồng thời là gì

**Mô hình đồng thời** là cách framework gán việc xử lý request cho thread. Spring có ba lựa chọn chính:

- **Spring MVC trên platform thread** (truyền thống): mỗi request chiếm **một thread của hệ điều hành** từ đầu tới cuối, kể cả lúc chờ I/O. Số request đồng thời bị giới hạn bởi số thread của Tomcat.
- **Spring WebFlux** (reactive): một số ít thread **event loop** (thường bằng số CPU) xử lý mọi request; code không bao giờ được chặn (block), mà mô tả chuỗi xử lý bất đồng bộ bằng `Mono`/`Flux`. Khi chờ I/O, thread đi làm việc khác.
- **Spring MVC trên virtual thread** (Java 21, Spring Boot 3.2+): vẫn là code MVC tuần tự, nhưng mỗi request chạy trên một **virtual thread**; khi chờ I/O, virtual thread nhả thread hệ điều hành bên dưới (xem bài virtual thread bên chủ đề Java).

Hình dung ba cách vận hành tổng đài chăm sóc khách hàng. Cách 1: mỗi cuộc gọi một nhân viên, nhân viên giữ máy suốt kể cả lúc chờ bộ phận khác trả lời; hết nhân viên thì khách xếp hàng. Cách 2: vài nhân viên siêu tốc, đặt khách ở chế độ chờ, ghi chú "khi có kết quả thì gọi lại", phục vụ khách khác; hiệu quả nhưng phải ghi chép theo một quy trình đặc biệt. Cách 3: mỗi khách có một "phiếu hồ sơ" riêng như cách 1, nhưng lúc chờ thì phiếu được cất vào khay và nhân viên làm phiếu khác. Phép so sánh dừng ở chỗ: dù cách nào, nếu bộ phận phía sau (database, service đánh giá) chỉ xử lý được 50 việc cùng lúc, thì đó vẫn là giới hạn.

```text
 MVC + platform thread:  200 thread, mỗi request giữ 1 thread suốt thời gian chờ
 WebFlux:                ~CPU event loop thread, không được chặn, code Mono/Flux
 MVC + virtual thread:   mỗi request 1 virtual thread, chờ I/O thì nhả carrier
```

### 1.3 Dùng để làm gì

- **Chọn kiến trúc** cho service mới theo đặc điểm tải (chủ yếu chờ I/O hay tính toán).
- **Gọi song song** nhiều service downstream trong một request.
- **Đẩy việc phụ ra nền** (`@Async`): gửi email, ghi log kiểm toán không quan trọng.
- **Giữ ngữ cảnh** (người dùng, trace id) khi việc chạy trên thread khác.

### 1.4 Vì sao chọn mô hình nào (và khi nào không)

| Mô hình | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **MVC + platform thread** | Code tuần tự, dễ debug, hệ sinh thái lớn nhất | Số request chờ bị giới hạn bởi số thread | Tải vừa, phần lớn service CRUD |
| **WebFlux** | Rất ít thread, chịu được rất nhiều kết nối chờ, backpressure, streaming | Code reactive khó viết, khó debug; một chỗ chặn làm hỏng cả event loop; JDBC/JPA là blocking | Gateway, streaming (SSE, WebSocket), rất nhiều kết nối dài |
| **MVC + virtual thread** | Code tuần tự như cũ, chịu được nhiều request chờ I/O | Cần Java 21+; phải giới hạn tải tới downstream; bẫy pinning trên JDK 21–23 | Service chủ yếu chờ I/O (DB, HTTP) |

**Khi nào không cần đổi mô hình:** service đạt SLO với tải hiện tại và thread Tomcat không bị cạn; vấn đề thật thường là thiếu timeout tới downstream, không phải mô hình đồng thời.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [REST API với Spring MVC](spring-mvc-rest-basics), [Concurrency toolkit](java-concurrency-toolkit) và [Virtual thread trong Java 21](java-virtual-threads).

- **Mục 2**: thuật ngữ (event loop, `Mono`/`Flux`, backpressure, `TaskExecutor`, context propagation...).
- **Mục 3**: request được xử lý ra sao trong từng mô hình; `@Async` chạy trên thread nào; vì sao ngữ cảnh bị mất.
- **Mục 4**: bật virtual thread cho ShopNow, giới hạn tải tới downstream, cấu hình `@Async` đúng.
- **Mục 5–6**: các bẫy; cây quyết định chọn mô hình.
- **Mục 7**: metric cần theo dõi.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn được mô hình đồng thời có lý do, bật virtual thread an toàn, và dùng `@Async` không mất lỗi, không mất ngữ cảnh.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Thread-per-request** | Mỗi request được xử lý trọn vẹn trên một thread | Spring MVC |
| **Event loop** | Một thread lặp vô hạn, xử lý sự kiện I/O sẵn sàng, không bao giờ chờ | Thread `reactor-http-nio` của Netty |
| **`Mono` / `Flux`** | Kiểu reactive biểu diễn 0–1 / 0–N giá trị sẽ có | `Mono<Price>` |
| **Backpressure** | Bên nhận báo bên gửi chậm lại khi quá tải | `Flux` với `limitRate` |
| **Blocking call** | Lời gọi giữ thread cho tới khi có kết quả | JDBC, `RestTemplate` |
| **`TaskExecutor`** | Abstraction executor của Spring | `ThreadPoolTaskExecutor` |
| **`@Async`** | Chạy method trên executor khác, người gọi không chờ | Gửi email nền |
| **`TaskDecorator`** | Bọc mỗi tác vụ trước khi giao cho executor, dùng để sao chép ngữ cảnh | Sao chép MDC, `SecurityContext` |
| **Context propagation** | Truyền ngữ cảnh lưu trong `ThreadLocal` sang thread khác | Trace id, người dùng hiện tại |
| **Bulkhead** | Giới hạn số lời gọi đồng thời tới một tài nguyên | Tối đa 50 lời gọi tới service đánh giá |

**Mô hình tư duy:** thread chỉ là **chỗ chờ**. Mô hình đồng thời quyết định chỗ chờ đắt hay rẻ, nhưng không làm hệ thống phía sau nhanh hơn. Đổi mô hình là dời điểm nghẽn: từ "hết thread Tomcat" sang "hết connection database" hoặc "service đánh giá quá tải". Vì vậy **giới hạn tải** và **timeout** luôn phải đi kèm.

## 3. Cơ chế hoạt động

Mục này mô tả request đi qua từng mô hình, rồi giải thích `@Async`.

### 3.1 Spring MVC trên platform thread

1. Tomcat nhận kết nối, lấy một thread từ pool (`server.tomcat.threads.max`, mặc định 200).
2. Thread chạy qua filter, `DispatcherServlet`, controller, service.
3. Service gọi HTTP tới service đánh giá: thread **chặn** trong lúc chờ.
4. Có kết quả, thread trả response và quay về pool.

Theo Little's Law: 200 thread, mỗi request 0,3 giây thì tối đa khoảng 666 request/giây. Service đánh giá chậm lên 3 giây thì mỗi request giữ thread 3 giây, chỉ còn khoảng 66 request/giây: đó là sự cố ở mục 1.1 (số liệu minh hoạ).

### 3.2 Spring WebFlux

1. Netty có vài thread event loop.
2. Request tới: event loop gọi handler, handler trả về một `Mono` mô tả chuỗi việc cần làm (gọi giá, tồn kho, đánh giá; ghép kết quả).
3. Lời gọi HTTP bằng `WebClient` là non-blocking: event loop đăng ký "khi có dữ liệu thì tiếp tục" rồi đi xử lý request khác.
4. Có dữ liệu, một event loop tiếp tục chuỗi và ghi response.

Điều kiện sống còn: **không được chặn event loop**. Một lời gọi JDBC hay `Thread.sleep` trong handler giữ một trong vài thread event loop, làm chậm mọi request khác cùng lúc. JPA và JDBC là blocking; dùng WebFlux với database quan hệ cần R2DBC hoặc đẩy lời gọi blocking sang scheduler riêng.

Mô hình thực thi của Reactor (thư viện bên dưới WebFlux) khác hẳn code tuần tự, và là nguồn của hầu hết bất ngờ khi chuyển sang WebFlux:

1. **Lắp ráp trước, chạy sau.** `webClient.get()...retrieve().bodyToMono(Price.class).map(...)` chỉ **mô tả** chuỗi xử lý; không có request HTTP nào được gửi cho tới khi có người **subscribe**. Trong WebFlux, framework subscribe vào `Mono` mà handler trả về. Tạo một `Mono` rồi không trả nó về (hoặc không subscribe) nghĩa là việc đó không bao giờ chạy.
2. **Code chạy trên thread phát ra tín hiệu.** Toán tử `map` chạy trên thread vừa nhận dữ liệu, thường là thread event loop của Netty (số lượng mặc định bằng số CPU, tối thiểu 4). `publishOn(scheduler)` chuyển phần **phía sau** sang scheduler khác; `subscribeOn(scheduler)` chọn nơi **bắt đầu** chuỗi.
3. **Việc blocking đi sang `Schedulers.boundedElastic()`**: một pool có giới hạn (mặc định 10 × số CPU thread) dành riêng cho thao tác chặn, kèm hàng đợi có giới hạn.
4. **Backpressure**: bên nhận báo số phần tử nó sẵn sàng nhận (`request(n)`), nên một nguồn nhanh không làm tràn bộ nhớ bên chậm; điều này có ý nghĩa với luồng dữ liệu dài (stream sự kiện), ít ý nghĩa với request-response đơn lẻ.
5. **Ngữ cảnh không nằm trong `ThreadLocal`** vì một request có thể nhảy qua nhiều thread; Reactor có `Context` riêng gắn với chuỗi xử lý, và các thư viện (Spring Security, Micrometer Tracing) đặt ngữ cảnh của chúng vào đó.

Stack trace của lỗi trong chuỗi reactive chủ yếu là các lớp nội bộ của Reactor, ít dấu vết code của bạn; `Hooks.onOperatorDebug()` hoặc toán tử `checkpoint("tên")` thêm thông tin về nơi lắp ráp chuỗi, đổi lại tốn hiệu năng.

### 3.3 Spring MVC trên virtual thread

Từ Spring Boot 3.2 (Java 21), đặt `spring.threads.virtual.enabled=true`:

1. Tomcat xử lý mỗi request trên một **virtual thread** mới thay vì thread trong pool.
2. Code controller, service, JDBC giữ nguyên, vẫn là code tuần tự, blocking.
3. Khi virtual thread chờ I/O, JVM gỡ nó khỏi carrier thread; carrier chạy virtual thread khác.
4. Cùng cấu hình này, Spring Boot cũng dùng virtual thread cho executor mặc định của `@Async`, `@Scheduled`.

Số request đồng thời không còn bị giới hạn bởi 200 thread. Điểm nghẽn dời sang **connection pool** (HikariCP mặc định 10 connection) và **service phía sau**. Nếu 5.000 request cùng chờ service đánh giá, service đó nhận 5.000 lời gọi đồng thời.

### 3.4 `@Async` chạy trên thread nào

Khi `@EnableAsync` được bật và method có `@Async`:

1. Lời gọi đi qua **proxy** (nên self-invocation không có tác dụng, xem bài AOP).
2. Proxy đóng gói lời gọi thành một tác vụ và giao cho một `TaskExecutor`, rồi trả về ngay.
3. Executor chạy tác vụ trên một thread khác.

Executor nào được dùng:

- Spring Boot tự cấu hình bean `applicationTaskExecutor` là `ThreadPoolTaskExecutor` với 8 core thread và **hàng đợi không giới hạn** (`spring.task.execution.pool.*`); khi bật virtual thread thì dùng `SimpleAsyncTaskExecutor` chạy virtual thread.
- Có thể chỉ định executor riêng: `@Async("emailExecutor")`.

Kiểu trả về quyết định exception đi đâu:

- `void`: exception được giao cho `AsyncUncaughtExceptionHandler`; mặc định chỉ log ở mức error. Nếu log không được cấu hình đúng, lỗi gần như vô hình với người gọi.
- `CompletableFuture<T>`: exception nằm trong future; người gọi phải xử lý, nếu không nó bị mất.

### 3.5 Vì sao ngữ cảnh bị mất

Nhiều thông tin được Spring và các thư viện lưu trong **`ThreadLocal`** của thread đang xử lý request:

- `SecurityContextHolder` (người dùng hiện tại).
- MDC của logging (trace id, request id).
- Transaction hiện tại, `RequestContextHolder` (request scope).

Tác vụ `@Async` chạy trên thread khác, nơi các `ThreadLocal` này trống. Đó là lý do tác vụ email mất trace id và tác vụ khác thấy "chưa đăng nhập". Phải **sao chép** ngữ cảnh lúc giao việc (`TaskDecorator`) hoặc dùng thư viện truyền ngữ cảnh (Micrometer Context Propagation).

### 3.6 `@Scheduled` chạy trên thread nào

Các job định kỳ cũng có mô hình thread riêng, và mặc định của nó hay gây bất ngờ:

1. `@EnableScheduling` đăng ký bộ lập lịch; Spring Boot cấu hình một `ThreadPoolTaskScheduler` với **một thread** (`spring.task.scheduling.pool.size=1`). Mọi method `@Scheduled` trong ứng dụng **dùng chung** thread đó: job đối soát chạy 10 phút làm mọi job khác (gửi email nhắc giỏ hàng, dọn session) trễ 10 phút. Bật virtual thread thì mỗi lần chạy dùng một virtual thread mới, không còn chờ nhau.
2. `fixedRate = 60_000`: lên lịch theo **thời điểm bắt đầu**, mỗi 60 giây. Nếu một lần chạy lâu hơn 60 giây, lần sau không chạy chồng lên (cùng một method không chạy song song với chính nó trên bộ lập lịch mặc định) mà chạy **ngay khi** lần trước xong.
3. `fixedDelay = 60_000`: chờ 60 giây **sau khi** lần trước kết thúc. An toàn hơn cho job có thời gian chạy dao động.
4. `cron = "0 0 2 * * *"`: theo lịch, mặc định theo múi giờ của JVM; đặt `zone = "Asia/Ho_Chi_Minh"` để không lệch khi máy chủ chạy UTC.
5. **Mỗi instance tự chạy job của mình.** Với 6 pod, job "gửi báo cáo doanh thu lúc 2 giờ" chạy **6 lần**. Bộ lập lịch của Spring không biết gì về các instance khác (mục 4.4).

### 3.7 So sánh ba mô hình

| Tiêu chí | MVC + platform thread | MVC + virtual thread | WebFlux |
|---|---|---|---|
| Giới hạn số request đồng thời | Số thread của pool (200) | Gần như không, chuyển xuống tài nguyên phía sau | Gần như không |
| Phong cách code | Tuần tự, blocking | Tuần tự, blocking | Chuỗi toán tử reactive |
| JDBC, JPA | Dùng thẳng | Dùng thẳng | Cần R2DBC hoặc đẩy sang `boundedElastic` |
| `ThreadLocal`, MDC, `@Transactional` | Hoạt động như thường | Hoạt động (cẩn thận với `ThreadLocal` nặng) | Cần cơ chế `Context` riêng |
| Debug, stack trace | Dễ | Dễ | Khó hơn |
| Hợp với | Đa số service | Service chờ I/O nhiều, muốn giữ code cũ | Streaming, gateway, số kết nối rất lớn, đội đã quen reactive |

Với Java 21+, câu hỏi thường không còn là "MVC hay WebFlux để chịu tải I/O" mà là "có cần streaming và backpressure không": nếu không, MVC trên virtual thread cho cùng khả năng chịu tải với code đơn giản hơn.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây xử lý ba vấn đề của ShopNow.

### 4.1 Bật virtual thread kèm giới hạn tải

Trước hết, đặt timeout cho mọi lời gọi ra ngoài: đây là sửa lỗi quan trọng nhất, độc lập với mô hình. Sau đó bật virtual thread:

```yaml
spring:
  threads:
    virtual:
      enabled: true                       # Spring Boot 3.2+, Java 21+
  datasource:
    hikari:
      maximum-pool-size: 30
      connection-timeout: 2000            # chờ connection tối đa 2 s rồi báo lỗi
```

Vì số request đồng thời không còn bị giới hạn bởi thread, thêm **bulkhead** cho service đánh giá để nó không bị dội:

```java
@Component
public class ReviewClient {
    private final RestClient http;
    private final Semaphore permits = new Semaphore(50);      // tối đa 50 lời gọi cùng lúc

    public ReviewClient(RestClient.Builder builder) {
        var factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofMillis(800));
        this.http = builder.baseUrl("http://review-service").requestFactory(factory).build();
    }

    public List<Review> top(String sku) {
        if (!permits.tryAcquire()) return List.of();            // quá tải: trả rỗng thay vì chờ
        try {
            return http.get().uri("/reviews/{sku}?limit=5", sku).retrieve()
                       .body(new ParameterizedTypeReference<>() {});
        } catch (RestClientException e) {
            return List.of();                                    // đánh giá không bắt buộc: degrade
        } finally {
            permits.release();
        }
    }
}
```

Service đánh giá chậm giờ chỉ làm mất phần đánh giá trên trang, không kéo sập cả service. Trong thực tế có thể dùng Resilience4j (`Bulkhead`, `TimeLimiter`, `CircuitBreaker`) thay cho `Semaphore` tự viết.

### 4.2 Gọi song song trong một request

Ba lời gọi 100 ms chạy song song trên virtual thread, tổng thời gian khoảng 100 ms thay vì 300 ms:

```java
@Service
public class ProductPageService {
    private final ExecutorService vexec = Executors.newVirtualThreadPerTaskExecutor();

    public ProductPage load(String sku) {
        var price   = CompletableFuture.supplyAsync(() -> pricing.price(sku), vexec);
        var stock   = CompletableFuture.supplyAsync(() -> inventory.stock(sku), vexec);
        var reviews = CompletableFuture.supplyAsync(() -> reviewClient.top(sku), vexec);
        return new ProductPage(price.join(), stock.join(), reviews.join());
    }
}
```

Lưu ý: ba lời gọi này chạy trên thread khác, nên không thấy transaction hay `SecurityContext` của request (mục 3.5).

### 4.3 `@Async` có executor riêng, xử lý lỗi và truyền ngữ cảnh

Đoạn cấu hình dưới đây tạo executor riêng cho email: có giới hạn, có tên thread, có xử lý lỗi, và sao chép MDC cùng `SecurityContext` sang thread chạy tác vụ.

```java
@Configuration
@EnableAsync
public class AsyncConfig implements AsyncConfigurer {

    @Bean("emailExecutor")
    ThreadPoolTaskExecutor emailExecutor() {
        var ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(4);
        ex.setMaxPoolSize(8);
        ex.setQueueCapacity(500);                                   // có giới hạn
        ex.setThreadNamePrefix("email-");
        ex.setTaskDecorator(task -> {
            Map<String, String> mdc = MDC.getCopyOfContextMap();    // chụp ngữ cảnh ở thread gọi
            SecurityContext sec = SecurityContextHolder.getContext();
            return () -> {
                if (mdc != null) MDC.setContextMap(mdc);
                SecurityContextHolder.setContext(sec);
                try { task.run(); }
                finally { MDC.clear(); SecurityContextHolder.clearContext(); }   // dọn: thread được dùng lại
            };
        });
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(20);
        return ex;
    }

    @Override
    public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
        return (ex, method, params) -> log.error("Tác vụ @Async lỗi: {}", method.getName(), ex);
    }
}

@Service
public class NotificationService {
    @Async("emailExecutor")
    public void sendConfirmation(Long orderId) { ... }
}
```

Với Spring Security có sẵn `DelegatingSecurityContextAsyncTaskExecutor`; với Micrometer Tracing (Boot 3), có thể dùng `ContextPropagatingTaskDecorator` để truyền trace context. Việc **bắt buộc** phải thành công (email xác nhận đơn) nên đi qua message queue hoặc outbox, vì tác vụ trong hàng đợi bộ nhớ mất khi service restart.

### 4.4 Job định kỳ không chờ nhau và không chạy trùng trên nhiều pod

Hai vấn đề ở mục 3.6 được sửa bằng cấu hình pool và một khoá dùng chung qua database:

```yaml
spring:
  task:
    scheduling:
      pool:
        size: 4                          # các job không còn xếp hàng sau nhau
      thread-name-prefix: sched-
```

```java
@Configuration
@EnableScheduling
@EnableSchedulerLock(defaultLockAtMostFor = "PT30M")
public class SchedulingConfig {

    @Bean
    LockProvider lockProvider(DataSource dataSource) {
        return new JdbcTemplateLockProvider(JdbcTemplateLockProvider.Configuration.builder()
                .withJdbcTemplate(new JdbcTemplate(dataSource))
                .usingDbTime()                               // dùng giờ của database, tránh lệch đồng hồ giữa các pod
                .build());
    }
}

@Component
public class RevenueReportJob {

    @Scheduled(cron = "0 0 2 * * *", zone = "Asia/Ho_Chi_Minh")
    @SchedulerLock(name = "revenue-report", lockAtMostFor = "PT20M", lockAtLeastFor = "PT1M")
    public void sendDailyReport() {
        reportService.sendYesterday();                       // chỉ một pod chạy tại một thời điểm
    }
}
```

Các điểm quyết định (thư viện ShedLock):

1. **Khoá nằm trong bảng `shedlock`** của database dùng chung: pod nào ghi được dòng khoá trước thì chạy, các pod khác bỏ qua lần này. Đây là khoá **bỏ qua**, không phải khoá **chờ**.
2. **`lockAtMostFor`**: pod đang chạy job bị giết giữa chừng thì khoá tự hết hạn sau 20 phút, job không bị kẹt vĩnh viễn. Đặt lớn hơn thời gian chạy bình thường dài nhất, nếu không pod khác có thể chạy chồng khi job vẫn đang chạy.
3. **`lockAtLeastFor`**: giữ khoá tối thiểu 1 phút, để các pod có đồng hồ lệch vài giây không chạy lại cùng một lần lịch.
4. **Job phải idempotent**: khoá giảm khả năng chạy trùng chứ không loại bỏ hoàn toàn (ví dụ job vượt `lockAtMostFor`). Báo cáo nên ghi lại "đã gửi cho ngày X" và bỏ qua nếu đã gửi.

Với job nặng hoặc cần lịch phức tạp, tách sang một deployment chỉ có một instance (hoặc Kubernetes CronJob) đơn giản hơn khoá phân tán.

### 4.5 Gọi code blocking từ WebFlux đúng cách

Gateway của ShopNow viết bằng WebFlux nhưng cần đọc cấu hình khuyến mãi từ một repository JPA có sẵn. Gọi thẳng repository trong handler sẽ chặn event loop (mục 3.2). Đẩy nó sang scheduler dành cho việc blocking:

```java
@RestController
public class PromoController {

    private final PromotionRepository promotions;            // JPA, blocking

    public PromoController(PromotionRepository promotions) { this.promotions = promotions; }

    @GetMapping("/promotions/{code}")
    public Mono<PromotionDto> get(@PathVariable String code) {
        return Mono.fromCallable(() -> promotions.findActiveByCode(code))   // chưa chạy gì
                   .subscribeOn(Schedulers.boundedElastic())                // chạy trên pool cho việc blocking
                   .flatMap(Mono::justOrEmpty)                              // Optional -> Mono
                   .map(PromotionDto::from)
                   .timeout(Duration.ofMillis(500));                        // không chờ database quá 500 ms
    }
}
```

Các điểm quyết định:

1. **`fromCallable` + `subscribeOn(boundedElastic())`**: lời gọi JPA chạy trên thread của `boundedElastic`, event loop được trả lại ngay.
2. **`boundedElastic` có giới hạn**: hàng trăm request cùng chờ database sẽ xếp hàng trong pool này, không làm cạn event loop; nhưng đây chỉ là cách chuyển tiếp. Nếu phần lớn handler đều cần JPA, WebFlux không mang lại lợi ích, và MVC trên virtual thread (mục 3.3) hợp hơn.
3. **`@Transactional` không hoạt động** xuyên qua chuỗi reactive với JPA; mỗi lời gọi repository có transaction riêng của nó.

Phát hiện việc blocking lọt vào event loop bằng thư viện **BlockHound** trong test: gọi `BlockHound.install()` khi khởi động bộ test, và mọi lời gọi chặn (đọc socket blocking, `Thread.sleep`, JDBC) trên thread non-blocking sẽ ném lỗi ngay, chỉ ra chính xác dòng code vi phạm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra dưới tải hoặc khi có lỗi.

### 5.1 Chặn event loop trong WebFlux

- **Triệu chứng:** WebFlux chậm hơn cả MVC; mọi request cùng chậm khi một request chậm.
- **Nguyên nhân:** gọi JDBC, `RestTemplate`, `block()` bên trong handler reactive.
- **Cách phát hiện:** BlockHound trong test; thread dump thấy `reactor-http-nio` chờ socket JDBC.
- **Cách sửa:** dùng driver/thư viện non-blocking, hoặc `subscribeOn(Schedulers.boundedElastic())` cho phần blocking không tránh được.

### 5.2 Bật virtual thread mà không giới hạn tải

- **Triệu chứng:** sau khi bật, lỗi `Connection is not available` hoặc service downstream sập.
- **Nguyên nhân:** giới hạn 200 thread trước đây vô tình đóng vai trò bảo vệ; nay mọi request đều đi tiếp tới database và downstream.
- **Cách sửa:** bulkhead/`Semaphore` cho từng downstream, timeout chờ connection ngắn, đo lại kích thước pool.

### 5.3 `@Async` không chạy bất đồng bộ

- **Triệu chứng:** method vẫn chạy trên thread của request.
- **Nguyên nhân:** thiếu `@EnableAsync`, self-invocation, method không public.
- **Cách sửa:** bật `@EnableAsync`, gọi qua bean khác.

### 5.4 Hàng đợi `@Async` không giới hạn

- **Triệu chứng:** bộ nhớ tăng dần khi downstream của tác vụ nền chậm; mất toàn bộ tác vụ chưa chạy khi restart.
- **Nguyên nhân:** executor mặc định có hàng đợi không giới hạn.
- **Cách sửa:** executor riêng có `queueCapacity`; việc quan trọng dùng message queue.

:::pitfall Lỗi trong @Async void biến mất
Method `@Async` trả `void` ném exception: người gọi không biết, và nếu `AsyncUncaughtExceptionHandler` chỉ log ở logger không ai theo dõi, lỗi coi như vô hình. Hoặc trả `CompletableFuture` và xử lý kết quả, hoặc cấu hình handler ghi log có cảnh báo và metric đếm lỗi.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Cây quyết định chọn mô hình:**

```text
Service chủ yếu tính toán (CPU-bound)?
  có    -> MVC + platform thread (mô hình khác không giúp gì)
  không -> Cần streaming / rất nhiều kết nối dài (SSE, WebSocket, gateway)?
             có    -> WebFlux
             không -> Có Java 21+ và Spring Boot 3.2+?
                        có    -> MVC + virtual thread, kèm bulkhead và timeout
                        không -> MVC + platform thread, tăng pool có đo lường, timeout chặt
```

**Chạy việc nền:**

| Cách | Mất khi restart? | Thử lại | Hợp khi |
|---|---|---|---|
| `@Async` + executor | Có | Tự viết | Việc phụ, chấp nhận mất (ghi metric, log) |
| `@TransactionalEventListener` + `@Async` | Có | Tự viết | Việc sau commit, không quan trọng |
| Message queue / outbox | Không | Có | Email xác nhận, sự kiện nghiệp vụ |
| Job scheduler bền vững (Quartz, JobRunr) | Không | Có | Việc định kỳ, có lịch sử chạy |

## 7. Vận hành production

Các metric giúp biết mô hình hiện tại có đang là điểm nghẽn hay không:

- **Tomcat (platform thread)**: `tomcat.threads.busy` so với `tomcat.threads.config.max`; busy chạm max là request đang xếp hàng.
- **Connection pool**: `hikaricp.connections.pending` > 0 kéo dài, đặc biệt sau khi bật virtual thread.
- **Executor của `@Async`**: Spring Boot đăng ký metric `executor.active`, `executor.queued`, `executor.completed` cho các executor là bean.
- **Downstream**: latency và tỉ lệ lỗi theo từng client (`http.client.requests`), số lần bulkhead từ chối.
- **Virtual thread trên JDK 21–23**: sự kiện JFR `jdk.VirtualThreadPinned` để phát hiện pinning.

## 8. Góc phỏng vấn

Câu hỏi này kiểm tra bạn có hiểu điểm nghẽn thật nằm ở đâu, thay vì chạy theo công nghệ.

:::interview "Spring MVC, WebFlux hay MVC + virtual thread cho service chủ yếu chờ I/O?"
Trả lời có cấu trúc: (1) MVC truyền thống giữ một platform thread mỗi request, bị giới hạn bởi số thread Tomcat; (2) WebFlux dùng vài event loop, không được chặn, hợp streaming và rất nhiều kết nối, nhưng code reactive khó và JDBC/JPA là blocking; (3) MVC + virtual thread (Boot 3.2+, Java 21) giữ code tuần tự mà chịu được nhiều request chờ I/O. Kết luận: đa số service CRUD dùng MVC + virtual thread; dù chọn gì cũng phải có timeout, bulkhead và chú ý connection pool vì điểm nghẽn dời xuống downstream. Bị trừ điểm: "WebFlux luôn nhanh hơn".
:::

:::interview "@Async hoạt động thế nào và có những bẫy gì?"
`@EnableAsync` + proxy: lời gọi được đóng gói thành tác vụ giao cho `TaskExecutor`, người gọi trả về ngay. Bẫy: self-invocation; executor mặc định của Boot có hàng đợi không giới hạn; exception của method `void` chỉ tới `AsyncUncaughtExceptionHandler`; `ThreadLocal` (SecurityContext, MDC, transaction) không sang thread mới, cần `TaskDecorator`; tác vụ mất khi restart. Điểm cộng: dùng message queue/outbox cho việc bắt buộc thành công.
:::

## Key takeaways

- MVC truyền thống giữ một platform thread mỗi request; thread cạn khi downstream chậm.
- WebFlux dùng vài event loop và không được chặn; hợp streaming, khó viết, JDBC/JPA là blocking.
- MVC + virtual thread (Boot 3.2+) giữ code tuần tự; điểm nghẽn dời xuống database và downstream.
- Mô hình nào cũng cần timeout và bulkhead cho từng downstream.
- `@Async` cần executor riêng có giới hạn, xử lý exception, và `TaskDecorator` để truyền MDC, `SecurityContext`.
- Việc nền bắt buộc phải thành công nên đi qua message queue hoặc outbox, không chỉ `@Async`.
