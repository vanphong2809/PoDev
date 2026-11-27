---
id: art-spring-concurrency-models
slug: spring-concurrency-models
title: "Mô hình đồng thời trong Spring: MVC, WebFlux, virtual thread và @Async"
summary: "Spring MVC, WebFlux và MVC chạy trên virtual thread khác nhau ở đâu, chọn mô hình nào cho service chủ yếu chờ I/O, @Async hoạt động ra sao và vì sao exception, SecurityContext, MDC bị mất khi chuyển thread."
topic: spring
subtopic: "Spring MVC"
level: advanced
readTimeMin: 27
tags: [spring-mvc, webflux, virtual-threads, async, executor, context-propagation]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-25, q-spring-26]
relatedArticles: [spring-mvc-rest-basics, spring-boot-production, spring-realtime-sse-websocket, spring-multi-tenancy]
---

Một service Spring Boot phục vụ được bao nhiêu request đồng thời? Chuyện gì xảy ra khi một hệ thống phía sau chậm lại? Câu trả lời phụ thuộc vào **mô hình đồng thời** bạn chọn:

- mỗi request một platform thread (Spring MVC truyền thống);
- vài thread event loop dùng chung (WebFlux);
- hay mỗi request một virtual thread (Spring MVC trên Java 21).

Cùng nhóm câu hỏi này là `@Async`. Annotation này trông đơn giản, nhưng khi chuyển việc sang thread khác, nó hay làm mất exception, mất thông tin đăng nhập và mất dấu log.

## 1. Tổng quan: mô hình đồng thời trong Spring là gì và tại sao cần chọn đúng

Mục này trả lời hai câu hỏi: các mô hình khác nhau ở cách dùng thread thế nào, và vì sao lựa chọn đó quyết định hành vi của service khi tải tăng.

### 1.1 Vấn đề cần giải quyết

API trang chi tiết sản phẩm của **ShopNow** gọi ba service (giá, tồn kho, đánh giá), mỗi lời gọi khoảng 100 ms. Service chạy Spring MVC trên Tomcat với tối đa 200 thread.

Đội gặp ba vấn đề:

- **Cạn thread dù CPU rảnh.** Ngày flash sale, service đánh giá chậm lên 3 giây. Chỉ trong vài chục giây, cả 200 thread của Tomcat đều **đang ngồi chờ** service đánh giá. Mọi API khác, kể cả health check, phải xếp hàng. Trong khi đó CPU chỉ dùng 15%.
- **Không biết chọn hướng nào.** Một nhóm đề xuất viết lại bằng WebFlux, nhóm khác đề xuất bật virtual thread. Không ai chắc cái nào phù hợp.
- **`@Async` làm mất thông tin.** Email xác nhận được gửi bằng `@Async`, và gặp ba lỗi:
  - khi SMTP lỗi, **không có log lỗi nào**, người dùng không nhận được email;
  - log của tác vụ email **mất trace id**, nên không nối được với request gốc;
  - một tác vụ `@Async` khác báo "chưa đăng nhập", vì không thấy `SecurityContext`.

### 1.2 Mô hình đồng thời là gì

**Mô hình đồng thời** là cách framework giao việc xử lý request cho các thread. Spring có ba lựa chọn chính.

**Spring MVC trên platform thread** (cách truyền thống). Mỗi request chiếm **một thread của hệ điều hành** từ đầu tới cuối, kể cả lúc chỉ ngồi chờ I/O. Vì vậy số request xử lý đồng thời bị giới hạn bởi số thread của Tomcat.

**Spring WebFlux** (reactive). Chỉ một số ít thread **event loop**, thường bằng số CPU, xử lý mọi request. Code không bao giờ được chặn (block). Thay vào đó, nó mô tả một chuỗi xử lý bất đồng bộ bằng `Mono`/`Flux`. Khi phải chờ I/O, thread không ngồi chờ mà đi làm việc khác.

**Spring MVC trên virtual thread** (Java 21, Spring Boot 3.2+). Code vẫn là MVC tuần tự như cũ, nhưng mỗi request chạy trên một **virtual thread**. Khi chờ I/O, virtual thread nhả thread hệ điều hành bên dưới cho việc khác (xem bài Virtual thread ở chủ đề Java).

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới ba cách vận hành một tổng đài chăm sóc khách hàng.

- **Cách 1** (MVC truyền thống): mỗi cuộc gọi một nhân viên. Nhân viên giữ máy suốt, kể cả lúc chờ bộ phận khác trả lời. Hết nhân viên thì khách phải xếp hàng.
- **Cách 2** (WebFlux): vài nhân viên siêu tốc. Họ đặt khách ở chế độ chờ, ghi chú "có kết quả thì gọi lại", rồi phục vụ khách khác. Hiệu quả, nhưng phải ghi chép theo một quy trình đặc biệt.
- **Cách 3** (virtual thread): mỗi khách có một "phiếu hồ sơ" riêng như cách 1. Nhưng lúc phải chờ, phiếu được cất vào khay, và nhân viên làm tiếp phiếu khác.

Phép so sánh còn một điểm quan trọng: dù chọn cách nào, nếu bộ phận phía sau (database, service đánh giá) chỉ xử lý được 50 việc cùng lúc, thì đó vẫn là giới hạn của cả hệ thống.

```text
 MVC + platform thread:  200 thread, mỗi request giữ 1 thread suốt thời gian chờ
 WebFlux:                ~CPU event loop thread, không được chặn, code Mono/Flux
 MVC + virtual thread:   mỗi request 1 virtual thread, chờ I/O thì nhả carrier
```

### 1.3 Dùng để làm gì

- **Chọn kiến trúc** cho service mới theo đặc điểm tải: chủ yếu chờ I/O hay chủ yếu tính toán.
- **Gọi song song** nhiều service phía sau (downstream) trong cùng một request.
- **Đẩy việc phụ ra chạy nền** bằng `@Async`, như gửi email hay ghi log kiểm toán không quan trọng.
- **Giữ ngữ cảnh** (người dùng, trace id) khi việc chạy trên thread khác.

### 1.4 Vì sao chọn mô hình nào (và khi nào không)

| Mô hình | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **MVC + platform thread** | Code tuần tự, dễ debug, hệ sinh thái lớn nhất | Số request chờ bị giới hạn bởi số thread | Tải vừa, phần lớn service CRUD |
| **WebFlux** | Rất ít thread, chịu được rất nhiều kết nối chờ, backpressure, streaming | Code reactive khó viết, khó debug; một chỗ chặn làm hỏng cả event loop; JDBC/JPA là blocking | Gateway, streaming (SSE, WebSocket), rất nhiều kết nối dài |
| **MVC + virtual thread** | Code tuần tự như cũ, chịu được nhiều request chờ I/O | Cần Java 21+; phải giới hạn tải tới downstream; bẫy pinning trên JDK 21–23 | Service chủ yếu chờ I/O (DB, HTTP) |

**Khi nào không cần đổi mô hình:** service vẫn đạt SLO với tải hiện tại, và thread của Tomcat không bị cạn. Khi có sự cố, vấn đề thật thường là thiếu timeout tới downstream, chứ không phải do mô hình đồng thời.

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

**Mô hình tư duy:** với service chờ I/O, thread chỉ là **chỗ ngồi chờ**. Mô hình đồng thời quyết định chỗ chờ đó đắt hay rẻ, nhưng không làm hệ thống phía sau nhanh hơn.

Đổi mô hình thực chất là dời điểm nghẽn: từ "hết thread Tomcat" sang "hết connection database", hoặc "service đánh giá bị quá tải". Vì vậy **giới hạn tải** và **timeout** luôn phải đi kèm, dù chọn mô hình nào.

## 3. Cơ chế hoạt động

Mục này mô tả một request đi qua từng mô hình, rồi giải thích `@Async` và `@Scheduled` chạy trên thread nào.

### 3.1 Spring MVC trên platform thread

1. Tomcat nhận kết nối, lấy một thread từ pool (`server.tomcat.threads.max`, mặc định 200).
2. Thread chạy qua filter, `DispatcherServlet`, controller, service.
3. Service gọi HTTP tới service đánh giá: thread **chặn** trong lúc chờ.
4. Có kết quả, thread trả response và quay về pool.

Áp dụng Little's Law (số request đồng thời = thông lượng × thời gian xử lý) để thấy giới hạn:

- 200 thread, mỗi request mất 0,3 giây: tối đa khoảng 666 request/giây.
- Service đánh giá chậm lên 3 giây, mỗi request giữ thread 3 giây: chỉ còn khoảng 66 request/giây.

Đó chính là sự cố ở mục 1.1 (số liệu minh hoạ).

### 3.2 Spring WebFlux

1. Netty (server bên dưới WebFlux) có vài thread event loop.
2. Khi request tới, event loop gọi handler. Handler trả về một `Mono` **mô tả** chuỗi việc cần làm: gọi giá, gọi tồn kho, gọi đánh giá, rồi ghép kết quả.
3. Lời gọi HTTP bằng `WebClient` là non-blocking. Event loop chỉ đăng ký "khi có dữ liệu thì làm tiếp", rồi đi xử lý request khác.
4. Khi dữ liệu về, một event loop tiếp tục chuỗi xử lý và ghi response.

**Điều kiện sống còn: không được chặn event loop.** Một lời gọi JDBC hay `Thread.sleep` trong handler giữ chặt một trong vài thread event loop ít ỏi. Mọi request khác dùng chung thread đó đều chậm theo.

JPA và JDBC đều là blocking. Muốn dùng WebFlux với database quan hệ, bạn cần driver R2DBC, hoặc đẩy lời gọi blocking sang một scheduler riêng (mục 4.5).

#### Năm điểm khác biệt của Reactor

Reactor là thư viện bên dưới WebFlux. Mô hình thực thi của nó khác hẳn code tuần tự, và là nguồn của hầu hết bất ngờ khi chuyển sang WebFlux.

**1. Lắp ráp trước, chạy sau.** Câu `webClient.get()...retrieve().bodyToMono(Price.class).map(...)` chỉ **mô tả** chuỗi xử lý. Không request HTTP nào được gửi cho tới khi có ai đó **subscribe**.

Trong WebFlux, framework tự subscribe vào `Mono` mà handler trả về. Nếu bạn tạo một `Mono` mà không trả nó về (và không subscribe), việc đó không bao giờ chạy.

**2. Code chạy trên thread phát ra tín hiệu.** Toán tử `map` chạy trên thread vừa nhận được dữ liệu, thường là thread event loop của Netty. Số thread này mặc định bằng số CPU, tối thiểu 4.

Có hai toán tử để đổi thread:

- `publishOn(scheduler)` chuyển phần **phía sau** của chuỗi sang scheduler khác;
- `subscribeOn(scheduler)` chọn nơi **bắt đầu** chuỗi.

**3. Việc blocking đi sang `Schedulers.boundedElastic()`.** Đây là một pool có giới hạn (mặc định 10 × số CPU thread), kèm hàng đợi có giới hạn, dành riêng cho thao tác chặn.

**4. Backpressure.** Bên nhận báo cho bên gửi biết nó sẵn sàng nhận bao nhiêu phần tử (`request(n)`). Nhờ vậy, một nguồn nhanh không làm tràn bộ nhớ của bên chậm. Cơ chế này có ý nghĩa với luồng dữ liệu dài (stream sự kiện), ít ý nghĩa với request-response đơn lẻ.

**5. Ngữ cảnh không nằm trong `ThreadLocal`.** Một request có thể nhảy qua nhiều thread, nên `ThreadLocal` không dùng được. Reactor có `Context` riêng gắn với chuỗi xử lý; các thư viện như Spring Security, Micrometer Tracing đặt ngữ cảnh của chúng vào đó.

**Về debug:** stack trace của lỗi trong chuỗi reactive chủ yếu là các lớp nội bộ của Reactor, rất ít dấu vết code của bạn. `Hooks.onOperatorDebug()` hoặc toán tử `checkpoint("tên")` bổ sung thông tin về nơi chuỗi được lắp ráp, đổi lại tốn hiệu năng.

### 3.3 Spring MVC trên virtual thread

Từ Spring Boot 3.2 (Java 21), đặt `spring.threads.virtual.enabled=true`:

1. Tomcat xử lý mỗi request trên một **virtual thread** mới, thay vì lấy thread từ pool.
2. Code controller, service, JDBC giữ nguyên: vẫn là code tuần tự, blocking.
3. Khi virtual thread phải chờ I/O, JVM gỡ nó khỏi **carrier thread** (thread hệ điều hành bên dưới). Carrier đó được dùng để chạy virtual thread khác.
4. Cùng cấu hình này, Spring Boot cũng dùng virtual thread cho executor mặc định của `@Async` và `@Scheduled`.

**Hệ quả:** số request đồng thời không còn bị giới hạn bởi 200 thread. Điểm nghẽn dời sang hai nơi:

- **connection pool** (HikariCP mặc định chỉ có 10 connection);
- **các service phía sau**. Nếu 5.000 request cùng chờ service đánh giá, service đó nhận 5.000 lời gọi đồng thời.

### 3.4 `@Async` chạy trên thread nào

Khi `@EnableAsync` được bật và method có `@Async`:

1. Lời gọi đi qua **proxy**. Vì vậy self-invocation không có tác dụng (xem bài AOP).
2. Proxy đóng gói lời gọi thành một tác vụ, giao cho một `TaskExecutor`, rồi trả về ngay cho người gọi.
3. Executor chạy tác vụ đó trên một thread khác.

**Executor nào được dùng:**

- Mặc định, Spring Boot cấu hình bean `applicationTaskExecutor`. Đó là một `ThreadPoolTaskExecutor` với 8 core thread và **hàng đợi không giới hạn** (cấu hình qua `spring.task.execution.pool.*`).
- Khi bật virtual thread, Boot dùng `SimpleAsyncTaskExecutor` chạy mỗi tác vụ trên một virtual thread.
- Bạn có thể chỉ định executor riêng: `@Async("emailExecutor")`.

**Kiểu trả về quyết định exception đi đâu:**

- **`void`:** exception được giao cho `AsyncUncaughtExceptionHandler`, mặc định chỉ ghi log ở mức error. Nếu log không được theo dõi, lỗi gần như vô hình với người gọi.
- **`CompletableFuture<T>`:** exception nằm trong future. Người gọi phải tự xử lý; nếu không, nó bị mất.

### 3.5 Vì sao ngữ cảnh bị mất

Nhiều thông tin được Spring và các thư viện lưu trong **`ThreadLocal`** của thread đang xử lý request:

- `SecurityContextHolder` (người dùng hiện tại).
- MDC của logging (trace id, request id).
- Transaction hiện tại, `RequestContextHolder` (request scope).

Tác vụ `@Async` chạy trên một thread khác, nơi các `ThreadLocal` này đều trống. Đó là lý do tác vụ email mất trace id, và một tác vụ khác thấy "chưa đăng nhập".

Có hai cách xử lý:

- **sao chép** ngữ cảnh ngay lúc giao việc, bằng `TaskDecorator` (mục 4.3);
- hoặc dùng thư viện truyền ngữ cảnh, như Micrometer Context Propagation.

### 3.6 `@Scheduled` chạy trên thread nào

Các job định kỳ cũng có mô hình thread riêng, và các giá trị mặc định của nó hay gây bất ngờ. Có năm điều cần biết.

**1. Mặc định chỉ có một thread cho mọi job.** `@EnableScheduling` đăng ký bộ lập lịch. Spring Boot cấu hình nó là một `ThreadPoolTaskScheduler` với **một thread** (`spring.task.scheduling.pool.size=1`).

Mọi method `@Scheduled` trong ứng dụng **dùng chung** thread đó. Một job đối soát chạy 10 phút sẽ làm mọi job khác (gửi email nhắc giỏ hàng, dọn session) trễ theo 10 phút.

Nếu bật virtual thread, mỗi lần chạy dùng một virtual thread mới, nên các job không còn chờ nhau.

**2. `fixedRate = 60_000`** lên lịch theo **thời điểm bắt đầu**, mỗi 60 giây. Nếu một lần chạy kéo dài hơn 60 giây, lần sau không chạy chồng lên (cùng một method không chạy song song với chính nó trên bộ lập lịch mặc định). Thay vào đó, nó chạy **ngay khi** lần trước xong.

**3. `fixedDelay = 60_000`** chờ 60 giây **sau khi** lần trước kết thúc. Cách này an toàn hơn cho job có thời gian chạy dao động.

**4. `cron = "0 0 2 * * *"`** chạy theo lịch, mặc định theo múi giờ của JVM. Đặt thêm `zone = "Asia/Ho_Chi_Minh"` để không bị lệch giờ khi máy chủ chạy UTC.

**5. Mỗi instance tự chạy job của mình.** Với 6 pod, job "gửi báo cáo doanh thu lúc 2 giờ" chạy **6 lần**. Bộ lập lịch của Spring không biết gì về các instance khác. Cách xử lý ở mục 4.4.

### 3.7 So sánh ba mô hình

| Tiêu chí | MVC + platform thread | MVC + virtual thread | WebFlux |
|---|---|---|---|
| Giới hạn số request đồng thời | Số thread của pool (200) | Gần như không, chuyển xuống tài nguyên phía sau | Gần như không |
| Phong cách code | Tuần tự, blocking | Tuần tự, blocking | Chuỗi toán tử reactive |
| JDBC, JPA | Dùng thẳng | Dùng thẳng | Cần R2DBC hoặc đẩy sang `boundedElastic` |
| `ThreadLocal`, MDC, `@Transactional` | Hoạt động như thường | Hoạt động (cẩn thận với `ThreadLocal` nặng) | Cần cơ chế `Context` riêng |
| Debug, stack trace | Dễ | Dễ | Khó hơn |
| Hợp với | Đa số service | Service chờ I/O nhiều, muốn giữ code cũ | Streaming, gateway, số kết nối rất lớn, đội đã quen reactive |

Với Java 21+, câu hỏi thường không còn là "MVC hay WebFlux để chịu tải I/O". Câu hỏi đúng là: "có cần streaming và backpressure không?". Nếu không cần, MVC trên virtual thread cho khả năng chịu tải tương đương, với code đơn giản hơn nhiều.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây xử lý ba vấn đề của ShopNow, rồi đi qua job định kỳ và cách gọi code blocking từ WebFlux.

### 4.1 Bật virtual thread kèm giới hạn tải

Việc đầu tiên là đặt timeout cho mọi lời gọi ra ngoài. Đây là cách sửa quan trọng nhất, và không phụ thuộc vào mô hình đồng thời.

Sau đó mới bật virtual thread:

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

Khi số request đồng thời không còn bị giới hạn bởi số thread, service đánh giá có thể bị dội hàng nghìn lời gọi. Vì vậy cần thêm **bulkhead**: giới hạn số lời gọi đồng thời tới nó.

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

Cách đoạn code hoạt động:

- `Semaphore(50)` cho phép tối đa 50 lời gọi cùng lúc. Lời gọi thứ 51 không chờ, mà trả về danh sách rỗng ngay.
- Read timeout 800 ms bảo đảm không lời gọi nào treo lâu.
- Lỗi khi gọi cũng trả về danh sách rỗng, vì đánh giá không phải phần bắt buộc của trang.

Kết quả: service đánh giá chậm giờ chỉ làm mất phần đánh giá trên trang, không kéo sập cả service. Trong thực tế, bạn có thể dùng Resilience4j (`Bulkhead`, `TimeLimiter`, `CircuitBreaker`) thay cho `Semaphore` tự viết.

### 4.2 Gọi song song trong một request

Ba lời gọi, mỗi lời gọi 100 ms, chạy song song trên virtual thread. Tổng thời gian khoảng 100 ms thay vì 300 ms:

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

Lưu ý: ba lời gọi này chạy trên thread khác, nên không thấy transaction hay `SecurityContext` của request (mục 3.5). Nếu chúng cần thông tin người dùng, hãy truyền qua tham số.

### 4.3 `@Async` có executor riêng, xử lý lỗi và truyền ngữ cảnh

Đoạn cấu hình dưới đây tạo một executor riêng cho việc gửi email, với bốn đặc điểm:

- có giới hạn số thread và kích thước hàng đợi;
- có tiền tố tên thread, dễ nhận ra trong log và thread dump;
- có xử lý lỗi cho method `void`;
- sao chép MDC và `SecurityContext` sang thread chạy tác vụ.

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

Phần quan trọng nhất là `TaskDecorator`. Nó chạy trên thread **gọi** để chụp ngữ cảnh, rồi bọc tác vụ để khôi phục ngữ cảnh đó trên thread **chạy**. Khối `finally` dọn sạch sau khi chạy, vì thread trong pool sẽ được dùng lại.

Bạn không nhất thiết phải tự viết:

- Spring Security có sẵn `DelegatingSecurityContextAsyncTaskExecutor`.
- Với Micrometer Tracing (Boot 3), có thể dùng `ContextPropagatingTaskDecorator` để truyền trace context.

Một lưu ý cuối: việc **bắt buộc** phải thành công (như email xác nhận đơn) nên đi qua message queue hoặc outbox. Tác vụ nằm trong hàng đợi bộ nhớ sẽ mất khi service restart.

### 4.4 Job định kỳ không chờ nhau và không chạy trùng trên nhiều pod

Hai vấn đề ở mục 3.6 được sửa theo hai bước. Bước 1, tăng số thread của bộ lập lịch để các job không chờ nhau:

```yaml
spring:
  task:
    scheduling:
      pool:
        size: 4                          # các job không còn xếp hàng sau nhau
      thread-name-prefix: sched-
```

Bước 2, dùng một khoá dùng chung qua database để mỗi lần lịch chỉ một pod chạy:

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

1. **Khoá nằm trong bảng `shedlock`** của database dùng chung. Pod nào ghi được dòng khoá trước thì chạy job; các pod khác bỏ qua lần này. Đây là khoá kiểu **bỏ qua**, không phải khoá kiểu **chờ**.
2. **`lockAtMostFor`:** nếu pod đang chạy job bị giết giữa chừng, khoá tự hết hạn sau 20 phút, nên job không bị kẹt vĩnh viễn. Giá trị này phải lớn hơn thời gian chạy bình thường dài nhất; nếu không, pod khác có thể chạy chồng lên trong lúc job vẫn đang chạy.
3. **`lockAtLeastFor`:** giữ khoá tối thiểu 1 phút. Nhờ vậy, các pod có đồng hồ lệch nhau vài giây không chạy lại cùng một lần lịch.
4. **Job vẫn phải idempotent.** Khoá chỉ giảm khả năng chạy trùng, không loại bỏ hoàn toàn (ví dụ khi job chạy vượt `lockAtMostFor`). Job báo cáo nên ghi lại "đã gửi cho ngày X", và bỏ qua nếu đã gửi rồi.

Với job nặng hoặc cần lịch phức tạp, có cách đơn giản hơn khoá phân tán: tách job sang một deployment chỉ có một instance, hoặc dùng Kubernetes CronJob.

### 4.5 Gọi code blocking từ WebFlux đúng cách

Gateway của ShopNow viết bằng WebFlux, nhưng cần đọc cấu hình khuyến mãi từ một repository JPA có sẵn. Gọi thẳng repository trong handler sẽ chặn event loop (mục 3.2).

Cách xử lý là đẩy lời gọi đó sang scheduler dành riêng cho việc blocking:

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

1. **`fromCallable` + `subscribeOn(boundedElastic())`:** lời gọi JPA chạy trên một thread của `boundedElastic`, còn event loop được trả lại ngay.
2. **`boundedElastic` có giới hạn.** Hàng trăm request cùng chờ database sẽ xếp hàng trong pool này, không làm cạn event loop. Nhưng đây chỉ nên là giải pháp chuyển tiếp. Nếu phần lớn handler đều cần JPA, WebFlux không mang lại lợi ích gì, và MVC trên virtual thread (mục 3.3) hợp hơn.
3. **`@Transactional` không hoạt động xuyên qua chuỗi reactive** khi dùng JPA. Mỗi lời gọi repository có transaction riêng của nó.

**Phát hiện blocking lọt vào event loop** bằng thư viện **BlockHound** trong test. Gọi `BlockHound.install()` khi khởi động bộ test. Từ đó, mọi lời gọi chặn (đọc socket blocking, `Thread.sleep`, JDBC) trên thread non-blocking sẽ ném lỗi ngay, chỉ ra chính xác dòng code vi phạm.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra khi tải cao hoặc khi có lỗi.

### 5.1 Chặn event loop trong WebFlux

- **Triệu chứng:** WebFlux chậm hơn cả MVC; chỉ cần một request chậm là mọi request cùng chậm.
- **Nguyên nhân:** gọi JDBC, `RestTemplate`, hoặc `block()` bên trong handler reactive.
- **Cách phát hiện:** BlockHound trong test; thread dump thấy thread `reactor-http-nio` đang chờ socket JDBC.
- **Cách sửa:** dùng driver hoặc thư viện non-blocking; với phần blocking không tránh được, dùng `subscribeOn(Schedulers.boundedElastic())`.

### 5.2 Bật virtual thread mà không giới hạn tải

- **Triệu chứng:** sau khi bật virtual thread, xuất hiện lỗi `Connection is not available`, hoặc service downstream bị sập.
- **Nguyên nhân:** giới hạn 200 thread trước đây vô tình đóng vai trò bảo vệ. Giờ mọi request đều đi tiếp, dồn xuống database và downstream.
- **Cách phát hiện:** metric `hikaricp.connections.pending` tăng vọt ngay sau khi bật; số lời gọi đồng thời tới downstream cao hơn hẳn trước.
- **Cách sửa:** đặt bulkhead (`Semaphore`) cho từng downstream; đặt timeout chờ connection ngắn; đo lại kích thước connection pool.

### 5.3 `@Async` không chạy bất đồng bộ

- **Triệu chứng:** method có `@Async` vẫn chạy trên thread của request.
- **Nguyên nhân:** thiếu `@EnableAsync`; self-invocation; hoặc method không public.
- **Cách phát hiện:** ghi tên thread trong method; nếu là `http-nio-...` thay vì tên của executor thì `@Async` không có tác dụng.
- **Cách sửa:** bật `@EnableAsync`; gọi method qua một bean khác.

### 5.4 Hàng đợi `@Async` không giới hạn

- **Triệu chứng:** bộ nhớ tăng dần khi downstream của tác vụ nền chậm; khi restart, mất toàn bộ tác vụ chưa kịp chạy.
- **Nguyên nhân:** executor mặc định có hàng đợi không giới hạn, nên tác vụ cứ dồn lại trong bộ nhớ.
- **Cách phát hiện:** metric `executor.queued` tăng liên tục mà không giảm.
- **Cách sửa:** dùng executor riêng có `queueCapacity`; việc quan trọng thì dùng message queue.

:::pitfall Lỗi trong @Async void biến mất
Khi method `@Async` trả `void` ném exception, người gọi không hề biết. Nếu `AsyncUncaughtExceptionHandler` chỉ ghi log vào một logger không ai theo dõi, lỗi coi như vô hình.

Có hai cách: trả về `CompletableFuture` và xử lý kết quả; hoặc cấu hình handler ghi log có cảnh báo, kèm metric đếm lỗi.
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

Các metric dưới đây cho biết mô hình hiện tại có đang là điểm nghẽn hay không.

| Thành phần | Metric | Dấu hiệu có vấn đề |
|---|---|---|
| Tomcat (platform thread) | `tomcat.threads.busy` so với `tomcat.threads.config.max` | Busy chạm max: request đang xếp hàng |
| Connection pool | `hikaricp.connections.pending` | Lớn hơn 0 kéo dài, nhất là sau khi bật virtual thread |
| Executor của `@Async` | `executor.active`, `executor.queued`, `executor.completed` | Hàng đợi tăng mãi không giảm |
| Downstream | `http.client.requests` theo từng client; số lần bulkhead từ chối | Latency hoặc tỉ lệ lỗi tăng |
| Virtual thread (JDK 21–23) | Sự kiện JFR `jdk.VirtualThreadPinned` | Có pinning kéo dài |

Spring Boot tự đăng ký metric `executor.*` cho các executor được khai báo là bean.

## 8. Góc phỏng vấn

Câu hỏi về chủ đề này kiểm tra xem bạn có hiểu điểm nghẽn thật nằm ở đâu, hay chỉ chạy theo công nghệ.

:::interview "Spring MVC, WebFlux hay MVC + virtual thread cho service chủ yếu chờ I/O?"
Trả lời theo cấu trúc:

1. **MVC truyền thống** giữ một platform thread cho mỗi request, nên bị giới hạn bởi số thread của Tomcat.
2. **WebFlux** dùng vài event loop và không được chặn. Hợp với streaming và số kết nối rất lớn, nhưng code reactive khó viết, và JDBC/JPA là blocking.
3. **MVC + virtual thread** (Boot 3.2+, Java 21) giữ code tuần tự, mà vẫn chịu được nhiều request chờ I/O.

Kết luận: đa số service CRUD nên dùng MVC + virtual thread. Dù chọn gì cũng phải có timeout, bulkhead, và chú ý connection pool, vì điểm nghẽn chỉ dời xuống downstream.

Bị trừ điểm: "WebFlux luôn nhanh hơn".
:::

:::interview "@Async hoạt động thế nào và có những bẫy gì?"
**Cơ chế:** `@EnableAsync` bật proxy. Lời gọi được đóng gói thành một tác vụ, giao cho `TaskExecutor`, và người gọi nhận kết quả trả về ngay.

**Các bẫy:**

- self-invocation làm `@Async` mất tác dụng;
- executor mặc định của Boot có hàng đợi không giới hạn;
- exception của method `void` chỉ đi tới `AsyncUncaughtExceptionHandler`;
- `ThreadLocal` (SecurityContext, MDC, transaction) không sang thread mới, cần `TaskDecorator`;
- tác vụ chưa chạy bị mất khi restart.

Điểm cộng: dùng message queue hoặc outbox cho việc bắt buộc phải thành công.
:::

## Key takeaways

- MVC truyền thống giữ một platform thread mỗi request; thread cạn khi downstream chậm.
- WebFlux dùng vài event loop và không được chặn; hợp streaming, khó viết, JDBC/JPA là blocking.
- MVC + virtual thread (Boot 3.2+) giữ code tuần tự; điểm nghẽn dời xuống database và downstream.
- Mô hình nào cũng cần timeout và bulkhead cho từng downstream.
- `@Async` cần executor riêng có giới hạn, xử lý exception, và `TaskDecorator` để truyền MDC, `SecurityContext`.
- Việc nền bắt buộc phải thành công nên đi qua message queue hoặc outbox, không chỉ `@Async`.
