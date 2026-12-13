---
id: art-spring-boot-logging
slug: spring-boot-logging
title: "Logging trong Spring Boot: SLF4J, Logback, log level, MDC và log JSON"
summary: "Cách ghi log chuẩn trong Spring Boot 3.x: SLF4J + Logback, cấu hình level theo package/group, đổi level nóng qua /actuator/loggers, truyền requestId bằng MDC xuyên @Async/HTTP và bật log JSON từ Boot 3.4."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 18
tags: [logging, slf4j, logback, mdc, structured-logging, actuator]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-31, q-spring-32]
relatedArticles: [spring-boot-basics, spring-rest-client, spring-boot-production, system-design-observability]
---

Lúc 2 giờ sáng, một khách báo bị trừ tiền hai lần trên `order-service` chạy 6 pod và thứ duy nhất bạn có trong tay là log. Nếu log trộn lẫn hàng trăm request không có `requestId`, đang tắt `DEBUG` muốn bật phải deploy lại 20 phút, hoặc tệ hơn là vừa lộ nguyên token đăng nhập lên Kibana thì buổi trực ca trở thành thảm hoạ. Bài này đi từ những dòng log gây đau trong codebase thật sang cách cấu hình SLF4J, Logback, MDC, Actuator và structured logging JSON gọn gàng trên Spring Boot 3.x.

*(Đã nắm SLF4J + Logback cơ bản? Bạn có thể nhảy thẳng sang Mục 2.2 cho `/actuator/loggers` & `logback-spring.xml`, hoặc Mục 3 cho sơ đồ truyền MDC xuyên `@Async`/HTTP và log JSON của Boot 3.4+.)*

## 1. Bài toán thực tế và bản chất của Logging trong Spring Boot

### 1.1 Nỗi đau trong codebase thực tế

Hãy nhìn một đoạn code rất quen mắt ở các service viết vội — đủ cả 5 lỗi phổ biến khiến đội vận hành **ShopNow** khổ sở mỗi khi điều tra sự cố:

```java
// TRƯỚC KHI SỬA: 5 lỗi kinh điển trong một method đặt hàng
@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    public Order placeOrder(PlaceOrderRequest req) {
        System.out.println("Start order " + req.userId());          // LỖI 1: mất timestamp, level, MDC
        log.info("Request nhận được: {}", req);                     // LỖI 2: toString() của record in luôn số thẻ/token!
        log.debug("Giỏ hàng chi tiết: " + req.items().toString());  // LỖI 3: nối chuỗi tốn CPU dù DEBUG đang tắt
        try {
            return processPayment(req);
        } catch (PaymentDeclinedException e) {
            log.error("Thẻ bị từ chối: " + e.getMessage());         // LỖI 4: lỗi 4xx của khách lại log ERROR -> nổ alert
            throw e;
        } catch (RuntimeException e) {
            log.error("Lỗi thanh toán: {}", e.getMessage());        // LỖI 5: quên truyền biến `e` cuối -> mất stack trace!
            throw e;
        }
    }
}
```

Khi `order-service` chạy 6 pod nhận 300 request/giây (số liệu minh hoạ), năm thói quen trên kéo theo ba rắc rối lớn lúc trực ca: không lọc nổi log của riêng đơn hàng `ORD-1001` giữa 6 pod chạy văn bản tự do; muốn xem log `DEBUG` của cổng thanh toán phải sửa `application.yml` rồi build & deploy lại; và dữ liệu nhạy cảm bị đẩy thẳng vào hệ thống log tập trung nơi nhiều người có quyền đọc.

### 1.2 Bản chất và mô hình tư duy

Mọi starter của Spring Boot (như `spring-boot-starter-web`) đều tự kéo theo **`spring-boot-starter-logging`**, gồm ba mảnh ghép:
- **SLF4J:** lớp giao diện (facade) duy nhất mà code của bạn gọi tới.
- **Logback:** cài đặt mặc định thực sự ghi log (bạn có thể đổi sang Log4j2 qua dependency mà không phải sửa dòng code Java nào).
- **Các cầu nối (bridges):** gom log từ `java.util.logging` (Tomcat) và Commons Logging (Spring/Hibernate) về chung một đường chảy qua SLF4J → Logback.

```text
OrderService --+
Hibernate    --+--> SLF4J API --> Logback --> Console (stdout / JSON)
Tomcat       --+    (facade)      (engine)     +-> Rolling file (VM)
```

Hệ thống log được `LoggingApplicationListener` khởi tạo **rất sớm**, trước cả khi Spring tạo bean, nên log ngay trong constructor hay `@PostConstruct` đã tuân thủ đúng cấu hình. Mỗi dòng log tốt cần trả lời nhanh 4 câu hỏi: **khi nào** (timestamp), **ở đâu** (service, instance, class), **chuyện gì** (level + thông điệp) và **thuộc request nào** (`requestId` / `traceId` từ **MDC**).

## 2. Ghi log đúng chuẩn, kiểm soát Level và đổi Level không cần Deploy

### 2.1 Cách Logback lọc level, kế thừa cây package và `additivity`

Mỗi logger mang tên đầy đủ của class (`com.shopnow.payment.PaymentClient`). Khi bạn gọi `log.debug(...)`:
1. Logback tìm **level hiệu lực** bằng cách leo ngược lên package cha (`com.shopnow.payment` → `com.shopnow` → `ROOT`).
2. So sánh theo thứ tự `TRACE < DEBUG < INFO < WARN < ERROR`. Thấp hơn ngưỡng thì **bỏ qua tức thì** mà không dựng chuỗi hay chụp MDC — miễn là bạn dùng placeholder `{}` thay vì nối chuỗi `+`.
3. Đủ mức thì tạo `LoggingEvent` (kèm bản chụp **MDC** của thread hiện tại), đẩy tới **appender** (console, file) của logger đó **và** mọi logger cha (cơ chế **additivity**), rồi **encoder** định dạng thành văn bản hoặc JSON.

Viết lại `OrderService` sạch lỗi: dùng `{}`, phân tách rõ `WARN` (lỗi nghiệp vụ dự kiến) với `ERROR` (lỗi hệ thống kèm biến `e` ở tham số cuối để in stack trace), và dùng SLF4J 2.x fluent API khi tham số tốn công tính toán:

```java
@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private final PaymentClient paymentClient;

    public OrderService(PaymentClient paymentClient) {
        this.paymentClient = paymentClient;
    }

    public Order placeOrder(PlaceOrderRequest req) {
        log.info("Bắt đầu đặt hàng, userId={}, itemCount={}", req.userId(), req.items().size());
        log.atDebug() // SLF4J 2.x: lambda chỉ chạy khi DEBUG thực sự bật
           .addArgument(() -> summarizeItems(req.items()))
           .log("Chi tiết giỏ hàng: {}");

        Order order = Order.create(req);
        try {
            paymentClient.charge(order.id(), order.total());
            log.info("Thanh toán thành công, orderId={}", order.id());
        } catch (PaymentDeclinedException e) {
            log.warn("Thẻ bị từ chối, orderId={}, reason={}", order.id(), e.reason());
            throw e;
        } catch (RuntimeException e) {
            log.error("Lỗi hệ thống khi thanh toán, orderId={}", order.id(), e);
            throw e;
        }
        return order;
    }
}
```

### 2.2 Đặt level theo package/group, rolling file và đổi level nóng qua Actuator

Cấu hình `logging.level.*` theo cây package và gom nhiều package liên quan bằng `logging.group.*` (Spring Boot có sẵn hai nhóm `web` và `sql`; tuyệt đối không để `sql: DEBUG` lâu dài trên production vì mỗi câu SQL thành một dòng log vừa đầy đĩa vừa dễ lộ dữ liệu):

```yaml
logging:
  level:
    root: INFO
    com.shopnow: INFO
    org.springframework.web: WARN
  group:
    payment: com.shopnow.payment, org.apache.hc.client5.http
  file:
    name: /var/log/shopnow/order-service.log   # Chỉ dùng trên VM; trên K8s ghi stdout
  logback:
    rollingpolicy:
      max-file-size: 50MB                      # Mặc định 10MB
      max-history: 14                          # Mặc định 7 ngày
      total-size-cap: 2GB                      # Chốt chặn không cho log làm đầy ổ cứng
management:
  server:
    port: 8081                                 # Tách cổng quản trị nội bộ, không mở ra Internet
  endpoints:
    web:
      exposure:
        include: health, info, loggers
```

Khi chạy container (Docker/Kubernetes), bạn cũng có thể ghi đè qua biến môi trường theo quy tắc relaxed binding (`LOGGING_LEVEL_COM_SHOPNOW_PAYMENT=DEBUG`).

Khi cần bật `DEBUG` tạm thời trong 10 phút trên production mà **không cần deploy lại**, gọi endpoint `/actuator/loggers`:

```bash
# 1. Xem level hiện tại của nhóm hoặc package
curl -s http://localhost:8081/actuator/loggers/payment

# 2. Bật DEBUG ngay lập tức trong khi điều tra
curl -s -X POST http://localhost:8081/actuator/loggers/payment \
     -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}'

# 3. Trả về thừa hưởng từ cha (null) ngay khi xong việc
curl -s -X POST http://localhost:8081/actuator/loggers/payment \
     -H 'Content-Type: application/json' -d '{"configuredLevel":null}'
```

Ba điều bắt buộc nhớ với `/actuator/loggers`:
- Thay đổi chỉ có hiệu lực trên **đúng instance nhận request** (chạy 6 pod phải gọi trên cả 6 pod hoặc qua công cụ quản trị) và sẽ **mất khi pod restart**.
- Endpoint này thay đổi được hành vi runtime nên **bắt buộc bảo vệ** (chỉ mở trên `management.server.port` nội bộ + xác thực), không bao giờ phơi ra Internet.
- Khi cần tuỳ biến sâu như `AsyncAppender` hoặc chia appender theo môi trường, hãy đặt tên file là **`logback-spring.xml`** (không dùng `logback.xml` — vì Logback sẽ nạp `logback.xml` trước khi Spring Boot kịp khởi tạo, làm thẻ `<springProfile>` và các thuộc tính `logging.*` bị bỏ qua). Khi dùng `AsyncAppender` với `neverBlock=true`, hãy nhớ đánh đổi: hàng đợi đầy sẽ bỏ bớt log và pod bị kill đột ngột sẽ mất phần log còn kẹt trong RAM.

## 3. MDC, Truyền ngữ cảnh xuyên `@Async`/HTTP và Log JSON

### 3.1 Cách MDC hoạt động và đường truyền `requestId` xuyên ranh giới

**MDC (Mapped Diagnostic Context)** bản chất là một `Map<String, String>` nằm trong **`ThreadLocal`** của thread hiện tại. Khi đặt `MDC.put("requestId", id)` một lần ở đầu request, mọi dòng log trên thread đó — kể cả log bên trong Spring hay Hibernate — đều tự mang `requestId`.

Nhưng chính vì nằm trong `ThreadLocal`, MDC có **hai điểm đứt gãy** kinh điển bạn phải chủ động nối lại:
1. **Nhảy thread nội bộ (`@Async`, `CompletableFuture`):** Thread worker mới có `ThreadLocal` trống → phải sao chép và dọn MDC bằng **`TaskDecorator`**.
2. **Nhảy qua mạng sang service khác (HTTP `RestClient`):** Service kia chạy trên JVM khác → phải gắn `X-Request-Id` vào header đi ra qua **`RestClientCustomizer`** (hoặc dùng Micrometer Tracing để tự truyền header W3C `traceparent` và tự nạp `traceId`/`spanId` vào MDC — từ Spring Boot 3.2, pattern log mặc định đã in sẵn `traceId` và `spanId`).

```flow
title: Truyền requestId (MDC) xuyên Filter, @Async và gọi HTTP sang PaymentService
actors: Client, RequestIdFilter/Service, AsyncWorker (@Async), PaymentService (HTTP)
Client -> RequestIdFilter/Service: POST /orders (X-Request-Id: req-7f3a)
RequestIdFilter/Service -> RequestIdFilter/Service: validate regex -> MDC.put("requestId", "req-7f3a") | Đồng thời gắn lại header X-Request-Id cho response.
RequestIdFilter/Service -> PaymentService (HTTP): RestClientCustomizer đọc MDC -> gửi header X-Request-Id: req-7f3a
PaymentService (HTTP) -> PaymentService (HTTP): RequestIdFilter nhận req-7f3a -> log cùng requestId
PaymentService (HTTP) --> RequestIdFilter/Service: 200 OK
RequestIdFilter/Service -> AsyncWorker (@Async): TaskDecorator chụp bản sao MDC từ HTTP thread | Giao cho emailExecutor kèm MDC đã chụp.
AsyncWorker (@Async) -> AsyncWorker (@Async): nạp MDC -> log gửi email [req-7f3a] -> finally: MDC.clear()
RequestIdFilter/Service -> RequestIdFilter/Service: finally: MDC.remove("requestId") | BẮT BUỘC dọn vì thread Tomcat sẽ phục vụ request khác!
RequestIdFilter/Service --> Client: 201 Created (header X-Request-Id: req-7f3a)
```

### 3.2 Cài đặt `RequestIdFilter`, bật Log JSON (Boot 3.4+) và Unit Test

Filter chạy ở mức ưu tiên cao nhất (`HIGHEST_PRECEDENCE`) để mọi log phía sau — kể cả log từ Spring Security — đều có `requestId`. Luôn kiểm tra định dạng header đầu vào bằng regex (chống log injection nếu kẻ tấn công nhét ký tự xuống dòng vào header), trả lại `X-Request-Id` trong response và **luôn xoá trong `finally`**:

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
    private static final String HEADER = "X-Request-Id";
    private static final String MDC_KEY = "requestId";

    @Override
    protected void doFilterInternal(
            HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String requestId = Optional.ofNullable(req.getHeader(HEADER))
                .filter(id -> id.matches("[A-Za-z0-9-]{8,64}"))
                .orElseGet(() -> UUID.randomUUID().toString());

        MDC.put(MDC_KEY, requestId);
        res.setHeader(HEADER, requestId); // Hiển thị trên màn hình lỗi để khách gửi cho CSKH
        try {
            chain.doFilter(req, res);
        } finally {
            MDC.remove(MDC_KEY);          // Tránh rò rỉ sang request kế tiếp dùng lại thread này
        }
    }
}
```

Gắn `requestId` vào log chữ khi chạy local và bật **Log JSON có cấu trúc** cho staging/production. Từ **Spring Boot 3.4+**, bạn không còn phải cài thêm `logstash-logback-encoder` hay viết XML dài dòng — chỉ cần đúng một thuộc tính (hỗ trợ sẵn `ecs`, `logstash`, `gelf`):

```yaml
spring:
  application:
    name: order-service
logging:
  pattern:
    level: "%5p [%X{requestId:-}]"   # Dùng khi chạy local dạng văn bản dễ đọc
---
spring:
  config:
    activate:
      on-profile: prod
logging:
  structured:
    format:
      console: ecs                   # Spring Boot 3.4+: xuất JSON ECS kèm toàn bộ khoá MDC
```

Khi bật JSON, mọi khoá trong MDC (`requestId`, `traceId`, `orderId`) tự trở thành trường JSON độc lập; trên Grafana Loki hay Kibana bạn chỉ cần lọc `requestId="req-7f3a"` là gom đủ toàn bộ dấu vết trên cả 6 pod trong tích tắc. Với Spring Boot 3.0–3.3, bạn đạt kết quả tương tự bằng dependency `logstash-logback-encoder` cấu hình trong `logback-spring.xml`.

Viết unit test nhỏ cho `RequestIdFilter` để đảm bảo kể cả khi controller ném `RuntimeException`, MDC vẫn được dọn sạch hoàn toàn:

```java
class RequestIdFilterTest {
    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void alwaysClearsMdcEvenWhenDownstreamThrowsException() {
        var req = new MockHttpServletRequest();
        req.addHeader("X-Request-Id", "req-12345678");
        var res = new MockHttpServletResponse();

        assertThatThrownBy(() -> filter.doFilter(req, res, (r, s) -> {
            assertThat(MDC.get("requestId")).isEqualTo("req-12345678");
            throw new IllegalStateException("Lỗi giả lập");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(res.getHeader("X-Request-Id")).isEqualTo("req-12345678");
        assertThat(MDC.get("requestId")).isNull(); // Khoá chặn rò rỉ MDC sang request sau
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Lộ mật khẩu, JWT token hoặc dữ liệu cá nhân vào log

- **Triệu chứng:** Đội bảo mật phát hiện `Bearer eyJ...`, mật khẩu hoặc 16 chữ số thẻ ngân hàng nằm trần trên Kibana/CloudWatch.
- **Nguyên nhân:** Ghi thẳng `log.info("Request: {}", req)` nơi `record.toString()` in ra toàn bộ field; hoặc bật `DEBUG` cho HTTP client trên production làm in nguyên header `Authorization`.
- **Cách phát hiện:** Quét log theo regex `Bearer `, `password`, chuỗi 16 chữ số; kiểm tra các lệnh `log.*(..., req)` khi review PR.
- **Cách sửa:** Chỉ log ID/số lượng cần thiết, ghi đè `toString()` để che (mask) field nhạy cảm, không bật `DEBUG` cho HTTP client trên production và không đưa bí mật/PII vào MDC.

:::pitfall Dữ liệu nhạy cảm đã lọt vào log là coi như đã lộ
Log được sao chép qua nhiều lớp (stdout → collector → Elasticsearch/S3), lưu trữ nhiều tuần và có quyền đọc rộng hơn nhiều so với bảng database sản xuất. Một khi token hay số thẻ đã in ra log, hãy coi như dữ liệu đó đã bị lộ và phải xoay vòng khoá ngay.
:::

### 4.2 Nối chuỗi bằng `+` trong lời gọi `log.debug(...)`

- **Triệu chứng:** CPU và GC allocation tăng rõ rệt dưới tải cao dù production đang để `INFO`; profiler chỉ ra nhiều thời gian nằm trong `StringBuilder` và `toString()`.
- **Nguyên nhân:** Với `log.debug("Cart: " + cart)`, JVM phải dựng xong toàn bộ chuỗi đối số **trước khi** gọi vào hàm `debug()`, nên chi phí vẫn mất dù `DEBUG` đang tắt.
- **Cách phát hiện:** Bật rule SonarQube/PMD hoặc tìm mẫu `log\.\w+\(".*" \+` trong codebase.
- **Cách sửa:** Luôn dùng placeholder `log.debug("Cart: {}", cart)`; nếu bản thân đối số tốn CPU để tính, bọc trong `log.atDebug().addArgument(() -> compute()).log(...)` (SLF4J 2.x) hoặc `if (log.isDebugEnabled())`.

### 4.3 `requestId` của request trước dính sang request sau (hoặc biến mất trong `@Async`)

- **Triệu chứng:** Điều tra một đơn lỗi thấy các dòng log có cùng `requestId` nhưng lại thuộc hai khách hàng khác nhau cách nhau vài phút; hoặc toàn bộ log trong tác vụ gửi email không có `requestId`.
- **Nguyên nhân:** Gọi `MDC.put(...)` nhưng quên `MDC.remove(...)` trong khối `finally` khi thread Tomcat quay về pool; hoặc nhảy sang thread `@Async` mà không có `TaskDecorator`.
- **Cách phát hiện:** Tìm một `requestId` xuất hiện trên nhiều `userId`/endpoint không liên quan; kiểm tra log từ thread `email-*` thấy dấu `[]` trống.
- **Cách sửa:** Bắt buộc dọn MDC trong `finally` (khoá bằng unit test như Mục 3.2) và cấu hình `TaskDecorator` cho mọi `TaskExecutor` (xem [Mô hình đồng thời trong Spring](spring-concurrency-models)).

### 4.4 Log in lặp hai lần hoặc cấu hình trong file XML bị bỏ qua

- **Triệu chứng:** Mọi dòng log trên console bị nhân đôi; hoặc thêm `<springProfile name="prod">` nhưng không thấy có tác dụng.
- **Nguyên nhân:** Gắn appender cho cả logger con lẫn `ROOT` mà không tắt `additivity="false"` nên sự kiện chảy qua cả hai; hoặc đặt nhầm tên file là `logback.xml` thay vì `logback-spring.xml`.
- **Cách phát hiện:** Khởi động với `-Dlogback.debug=true` để xem Logback đã nạp file cấu hình và gắn appender nào.
- **Cách sửa:** Đổi tên thành `logback-spring.xml`; chỉ gắn appender ở `ROOT` hoặc đặt `additivity="false"` cho logger có appender riêng (không include `base.xml` rồi gắn trùng thêm `ASYNC` trỏ về `CONSOLE`).

### 4.5 Ghi `log.error` cho lỗi 4xx của người dùng

- **Triệu chứng:** Cảnh báo tỷ lệ `ERROR` kêu suốt ngày đêm vì khách nhập sai mật khẩu hay validation fail; đội trực ca chai lì cảnh báo và bỏ sót lỗi 5xx thật.
- **Nguyên nhân:** Bắt mọi exception và ghi `log.error(..., e)` không phân biệt lỗi đầu vào client (4xx) với lỗi hệ thống (5xx).
- **Cách phát hiện:** Thống kê top 10 thông điệp ở mức `ERROR` trong 24 giờ qua trên Loki/Kibana.
- **Cách sửa:** Ghi `INFO` hoặc `WARN` (không stack trace) cho lỗi 4xx / nghiệp vụ dự kiến; chỉ ghi `ERROR` kèm stack trace khi hệ thống thực sự gặp lỗi cần kỹ sư can thiệp, gom quy tắc này tập trung tại `@RestControllerAdvice`.

## 5. Trade-off và khi nào không dùng

**Các quyết định cấu hình log thực tế:**

| Quyết định | Phương án A | Phương án B | Khuyến nghị |
|---|---|---|---|
| Định dạng | Văn bản (dễ đọc bằng mắt) | JSON (`ecs`/`logstash`) | Local dùng văn bản; staging/prod bật JSON qua profile/env |
| Đích ghi | `stdout` (console) | File xoay vòng trên đĩa | Container/K8s ghi `stdout`; VM ghi file nhớ đặt `total-size-cap` |
| Cơ chế ghi | Đồng bộ (không mất log) | `AsyncAppender` (nhanh, rủi ro mất log) | Giữ đồng bộ; chỉ bật async khi profiler đo được I/O log gây chậm |
| Thư viện nền | Logback (mặc định Boot) | Log4j2 (async cực nhanh) | Giữ Logback cho 95% dự án trừ khi throughput log cực lớn |

**Phân biệt ranh giới Log — Metric — Trace — Audit (đừng dùng log thay tất cả):**

| Câu hỏi cần trả lời | Công cụ đúng |
|---|---|
| Mỗi phút có bao nhiêu đơn lỗi, độ trễ p99 là bao nhiêu? | **Metric** (Micrometer / Prometheus) — đừng đếm bằng log |
| Request đi qua 5 microservice đang chậm ở khâu nào? | **Distributed Tracing** (Micrometer Tracing / OpenTelemetry) |
| Đơn `ORD-1001` chạy qua những bước nào và văng lỗi gì? | **Log JSON** có `requestId` / `traceId` |
| Ai sửa giá sản phẩm cách đây 6 tháng để kiểm toán? | **Bảng Audit trong DB** (log thường chỉ lưu 7–30 ngày) |

```text
Cần đo số lượng, tỉ lệ lỗi, p99?              -> Metric (Micrometer)
Cần vẽ timeline request xuyên nhiều service?  -> Distributed Tracing
Cần lưu vết pháp lý / đối soát lâu dài?       -> Bảng Audit trong DB
Cần chi tiết từng bước để debug sự cố?        -> SLF4J + MDC + Log JSON
  ├─ Đang chạy local?                         -> Text pattern dễ đọc
  └─ Lên staging / production?                -> JSON (Boot 3.4: ecs/logstash)
```

## 6. Checklist khi Review PR

- **Có sót `System.out.println`, `e.printStackTrace()` hay nối chuỗi `+` trong `log.debug`/`log.info` không?**
- **Có dòng `log.*(..., request)` nào vô tình in nguyên DTO chứa mật khẩu, token hay dữ liệu cá nhân (PII) không?**
- **Khi ghi `log.error`, biến `Exception` đã đặt ở tham số cuối cùng (không dùng `{}` cho exception) để giữ stack trace chưa?**
- **Lỗi validation 400 hay lỗi nghiệp vụ 4xx có bị ghi nhầm thành `log.error` gây nhiễu cảnh báo không?**
- **Mọi nơi gọi `MDC.put(...)` đã nằm trong `try / finally { MDC.remove(...); }` chưa?** Và tác vụ `@Async` có `TaskDecorator` truyền MDC chưa?
- **Có đặt `log.info` bên trong vòng lặp lớn (như duyệt 10.000 dòng sản phẩm) gây phình hóa đơn lưu trữ log không?**

## 7. Góc phỏng vấn

:::interview "Spring Boot ghi log bằng gì? Làm sao bật `DEBUG` cho một package trên production mà không deploy lại?"
- **Kiến trúc:** Code gọi giao diện **SLF4J**; **Logback** là cài đặt mặc định do `spring-boot-starter-logging` kéo theo, đi kèm các cầu nối (bridge) gom log của Tomcat và Hibernate về một luồng duy nhất.
- **Phân cấp level:** Cấu hình theo tên package qua `logging.level.<package>` (logger con thừa hưởng level của package cha cho tới `ROOT`), và gom nhiều package bằng `logging.group.<tên>` (có sẵn `web`, `sql`).
- **Đổi level lúc đang chạy:** Mở endpoint `loggers` của Actuator (đặt trên cổng quản trị nội bộ có xác thực) rồi gửi `POST /actuator/loggers/<package>` với `{"configuredLevel":"DEBUG"}`; điều tra xong gửi `null` để trả về thừa hưởng. Nhớ rằng thay đổi chỉ tác dụng trên đúng pod được gọi và mất khi restart.

**Follow-up hay gặp:**
- *"Vì sao `log.debug("User: " + user)` vẫn tốn CPU dù production đang để mức `INFO`?"* → Vì Java phải đánh giá xong biểu thức nối chuỗi đối số trước khi truyền vào hàm `debug()`; dùng `{}` (hoặc SLF4J 2.x `log.atDebug().addArgument(() -> ...)`) mới tránh được chi phí này khi `DEBUG` tắt.
- *"Vì sao phải đặt tên file cấu hình là `logback-spring.xml` thay vì `logback.xml`?"* → Logback tự nạp `logback.xml` quá sớm trước khi Spring Boot chuẩn bị `Environment`, khiến thẻ `<springProfile>` và các property `logging.*` không hoạt động.
- *"Bật `logging.level.sql=DEBUG` trên production có rủi ro gì?"* → Sinh lượng log khổng lồ (mỗi truy vấn 1+ dòng) gây tăng chi phí lưu trữ/đầy đĩa, làm chậm I/O và dễ lộ tham số nhạy cảm trong câu SQL.

**Bị trừ điểm:** nói phải sửa `application.yml` rồi deploy lại để bật `DEBUG`, hoặc mở `/actuator/loggers` công khai ra Internet không xác thực.
:::

:::interview "MDC là gì? Làm sao lọc đủ toàn bộ log của một request khi chạy 6 instance Spring Boot?"
- **MDC (Mapped Diagnostic Context)** là bảng key-value lưu trong `ThreadLocal` của từng thread, được Logback tự động đính vào mọi dòng log sinh ra trên thread đó.
- **Triển khai 4 bước cho 6 instance:**
  1. Viết `OncePerRequestFilter` với `@Order(HIGHEST_PRECEDENCE)`: đọc `X-Request-Id` (đã validate regex, tránh log injection) hoặc sinh UUID mới → `MDC.put("requestId", id)` → trả lại `X-Request-Id` qua response header → **bắt buộc `MDC.remove("requestId")` trong `finally`**.
  2. Nếu dùng Micrometer Tracing (Boot 3.2+), Boot tự đặt `traceId`/`spanId` vào MDC và in sẵn.
  3. Truyền ngữ cảnh qua ranh giới: dùng `TaskDecorator` chép + dọn MDC khi chạy `@Async`, và dùng `RestClientCustomizer` gắn `X-Request-Id` sang service kế tiếp.
  4. Bật **Structured Logging JSON** (từ Boot 3.4 chỉ cần `logging.structured.format.console: ecs|logstash|gelf`) đẩy từ stdout của cả 6 pod về Loki/ELK rồi lọc chính xác theo trường `requestId`.

**Follow-up hay gặp:**
- *"Quên xoá MDC trong `finally` thì chuyện gì xảy ra?"* → Thread của Tomcat được tái sử dụng trong pool, nên request sau sẽ dính nhầm `requestId` của request trước, khiến log bị trộn chéo và dẫn việc điều tra sai hoàn toàn.
- *"Làm sao đảm bảo `requestId` không bị mất khi `OrderService` gọi `PaymentService` qua HTTP hoặc gọi `@Async` gửi email?"* → Với HTTP, cấu hình `RestClientCustomizer` đọc `MDC.get("requestId")` gắn vào header `X-Request-Id` đi ra; với `@Async`, cấu hình `TaskDecorator` chụp bản sao `MDC.getCopyOfContextMap()` ở thread gọi, nạp vào thread worker và `MDC.clear()` trong `finally`.

**Bị trừ điểm:** quên bước `finally` xoá MDC, nghĩ MDC tự đi theo sang `@Async`, hoặc trả lời SSH vào từng pod để `grep`.
:::

## Key takeaways

- Code luôn gọi SLF4J (Boot dùng Logback mặc định); đặt level theo `logging.level.*` hoặc `logging.group.*` và dùng `logback-spring.xml` khi cần `<springProfile>`.
- Dùng placeholder `{}` (hoặc SLF4J 2.x fluent lambda) thay vì nối chuỗi `+`, đặt exception ở tham số cuối và chỉ log `ERROR` cho lỗi hệ thống 5xx.
- Đổi level nóng không cần deploy bằng `/actuator/loggers` (chỉ áp dụng cho pod nhận request, mất khi restart và bắt buộc bảo vệ ở cổng nội bộ).
- MDC lưu trong `ThreadLocal`: luôn đặt `requestId` ở filter đầu tiên, trả về client qua header, xoá trong `finally` và sao chép qua `TaskDecorator` / HTTP header.
- Bật log JSON tích hợp sẵn từ Spring Boot 3.4 (`logging.structured.format.console: ecs`) trên production để lọc chính xác xuyên nhiều pod.
- Tuyệt đối không log mật khẩu, token hay PII (`record.toString()` và HTTP `DEBUG` là hai nguồn rò rỉ hay gặp nhất).
