---
id: art-spring-boot-logging
slug: spring-boot-logging
title: "Logging trong Spring Boot: SLF4J, Logback, log level, MDC và log JSON"
summary: "Spring Boot ghi log bằng gì, cấu hình log level theo package, đổi level lúc đang chạy, gắn requestId vào mọi dòng log bằng MDC và ghi log JSON để tra cứu trên production."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 22
tags: [logging, slf4j, logback, mdc, structured-logging, actuator]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-31, q-spring-32]
relatedArticles: [spring-boot-basics, spring-rest-client, spring-boot-production, system-design-observability]
---

Lúc 2 giờ sáng, đơn hàng của khách bị trừ tiền hai lần và thứ duy nhất bạn có trong tay là log. Nếu log thiếu mã request, lẫn giữa hàng trăm request khác, hoặc đang ở mức `INFO` nên không thấy gì, bạn sẽ đoán mò. Bài này giúp bạn ghi log đúng cách trong Spring Boot ngay từ đầu: chọn thư viện, đặt mức log, gắn ngữ cảnh và ghi log ở dạng máy đọc được.

## 1. Tổng quan: logging trong Spring Boot là gì và tại sao cần

Mục này trả lời: log giải quyết vấn đề gì, Spring Boot đã chuẩn bị sẵn những gì, và khi nào log không phải công cụ phù hợp.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy 6 instance sau load balancer, mỗi giây nhận khoảng 300 request (số liệu minh hoạ). Một khách báo: "Tôi bấm đặt hàng lúc 14:05, app báo lỗi nhưng vẫn bị trừ tiền". Đội trực ca mở log và gặp ba vấn đề:

- Log in ra bằng `System.out.println`, không có thời gian, không có tên class, không biết dòng nào thuộc request nào.
- Phần gọi cổng thanh toán chỉ ghi ở mức `DEBUG`, mà production đang để `INFO`. Muốn bật thì phải sửa cấu hình và deploy lại, mất 20 phút.
- 6 instance ghi ra 6 nơi khác nhau, dạng văn bản tự do. Muốn tìm "mọi dòng log của đơn `ORD-1001`" phải `grep` từng máy.

Không có log tốt, mỗi sự cố production trở thành một buổi đoán mò kéo dài hàng giờ.

### 1.2 Logging trong Spring Boot là gì

**Logging** là việc ứng dụng ghi lại các sự kiện đang xảy ra (bắt đầu xử lý đơn, gọi cổng thanh toán, lỗi kết nối) kèm thời gian, mức độ nghiêm trọng và ngữ cảnh, để người vận hành đọc lại sau.

Spring Boot đã chọn sẵn một bộ thư viện: code của bạn gọi **SLF4J** (một lớp API chung), còn **Logback** (thư viện thật sự ghi log) nằm bên dưới. Bạn có cấu hình mặc định hợp lý ngay khi tạo project, không cần viết file XML nào.

Hình dung SLF4J như ổ cắm điện chuẩn trên tường, Logback như nhà máy điện. Thiết bị (code của bạn và các thư viện) chỉ cần cắm vào ổ chuẩn; muốn đổi sang nhà máy khác (Log4j2) thì không phải sửa thiết bị. Phép so sánh dừng ở đây: đổi "nhà máy" vẫn cần đổi dependency và file cấu hình.

```text
  OrderService ──┐
  Hibernate    ──┼──> SLF4J API ──> Logback ──> console (stdout)
  Tomcat       ──┘    (giao diện)   (cài đặt)    └─> file (tuỳ chọn)
                                                    └─> JSON cho Loki/ELK
```

### 1.3 Dùng để làm gì

- **Điều tra sự cố**: lần lại từng bước của một đơn hàng bị trừ tiền hai lần.
- **Theo dõi luồng nghiệp vụ**: đơn được tạo, thanh toán thành công, gửi email xác nhận.
- **Kiểm toán (audit)**: ai đổi giá sản phẩm, lúc nào (thường ghi thêm vào bảng riêng).
- **Gỡ lỗi tạm thời**: bật `DEBUG` cho một package trong 10 phút để xem SQL hoặc HTTP request.
- **Nguồn cho hệ thống tập trung**: đẩy log JSON lên ELK, Grafana Loki, CloudWatch để tìm kiếm và cảnh báo.

### 1.4 Vì sao dùng SLF4J + Logback (và khi nào không)

| Cách ghi | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `System.out.println` | Không cần gì | Không có mức log, không tắt được, không có ngữ cảnh | Code thử nghiệm |
| **SLF4J + Logback** (mặc định của Boot) | Có sẵn, cấu hình qua `application.yml`, đủ cho đa số service | Ghi nhiều ở chế độ đồng bộ có thể chậm | Hầu hết ứng dụng Spring Boot |
| SLF4J + Log4j2 | Async logger rất nhanh | Phải loại Logback, thêm starter riêng | Service ghi log cực nhiều |
| `java.util.logging` | Có trong JDK | Cấu hình khó, ít tính năng | Hầu như không dùng trong Spring |

**Khi nào log không phải công cụ đúng:**

- Đếm số đơn mỗi phút, đo độ trễ p99: dùng **metric** (Micrometer), không đếm bằng cách đọc log.
- Theo một request đi qua 5 service: dùng **tracing** (OpenTelemetry, Micrometer Tracing); log chỉ là phần bổ sung.
- Lưu lịch sử thay đổi dữ liệu để đối soát lâu dài: dùng bảng audit trong database, vì log thường chỉ giữ vài ngày tới vài tuần.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) (starter, `application.yml`, profile).

- **Mục 2**: thuật ngữ: logger, level, appender, pattern, MDC.
- **Mục 3**: một lời gọi `log.info(...)` đi qua những bước nào, vì sao level lọc được log.
- **Mục 4**: cấu hình level, log ra file, đổi level lúc chạy, MDC cho requestId, log JSON.
- **Mục 5–6**: các bẫy (log mật khẩu, nối chuỗi, log trùng lặp) và lựa chọn thay thế.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn cấu hình được log cho một service Spring Boot sao cho lúc có sự cố, chỉ cần một mã request là lọc ra toàn bộ câu chuyện.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom những thuật ngữ xuất hiện trong toàn bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Logger** | Đối tượng dùng để ghi log, đặt tên theo class | `LoggerFactory.getLogger(OrderService.class)` |
| **Log level** | Mức nghiêm trọng: `TRACE` < `DEBUG` < `INFO` < `WARN` < `ERROR` | `log.warn("Hết hàng")` |
| **Logger hierarchy** | Logger xếp theo tên package; logger con thừa hưởng level của cha | `com.shopnow` là cha của `com.shopnow.order` |
| **Appender** | Nơi log được ghi ra: console, file, mạng | `ConsoleAppender`, `RollingFileAppender` |
| **Encoder / pattern** | Định dạng một dòng log | `%d %-5level [%thread] %logger - %msg%n` |
| **MDC** (Mapped Diagnostic Context) | Bảng key-value gắn với thread hiện tại, tự in vào mọi dòng log | `requestId=7f3a...` |
| **Structured logging** | Ghi log dạng JSON có trường rõ ràng thay vì câu văn | `{"level":"INFO","orderId":"ORD-1001"}` |
| **Log group** | Nhóm nhiều package để đặt level một lần (tính năng của Boot) | `logging.group.payment=...` |
| **Parameterized logging** | Truyền tham số bằng `{}` thay vì nối chuỗi | `log.info("Đơn {} tạo xong", id)` |

**Mô hình tư duy:** mỗi dòng log phải trả lời được bốn câu: **khi nào** (thời gian), **ở đâu** (service, instance, class), **cái gì** (sự kiện, mức độ), **thuộc request nào** (requestId, traceId, orderId). Level quyết định dòng đó có được ghi không; appender quyết định nó đi đâu; MDC lo phần "thuộc request nào".

## 3. Cơ chế hoạt động

Mục này giải thích điều gì xảy ra từ lúc bạn gọi `log.info(...)` tới lúc một dòng chữ xuất hiện trên console, và vì sao cấu hình level có hiệu lực.

### 3.1 Spring Boot khởi tạo hệ thống log

1. `spring-boot-starter-web` (và mọi starter) kéo theo `spring-boot-starter-logging`, gồm Logback, SLF4J và các cầu nối (bridge) cho `java.util.logging`, Commons Logging. Nhờ cầu nối, log của Tomcat hay Hibernate cũng đi chung một đường.
2. Rất sớm khi khởi động, trước cả khi tạo bean, `LoggingApplicationListener` đọc các thuộc tính `logging.*` từ `application.yml`, biến môi trường, tham số dòng lệnh.
3. Nếu có file `logback-spring.xml` trong classpath, Boot dùng nó; nếu không, Boot dùng cấu hình mặc định: in ra console, mức `INFO` cho logger gốc.
4. Boot áp dụng các `logging.level.*` và `logging.group.*` bạn khai báo.

Hệ quả thực tế: log trong constructor của bean hay trong `@PostConstruct` đã được định dạng đúng, vì hệ thống log sẵn sàng trước khi container tạo bean.

### 3.2 Một lời gọi log đi qua những bước nào

```text
log.debug("Gọi cổng thanh toán cho đơn {}", orderId)
   │
   1. Logger "com.shopnow.payment.PaymentClient" có level hiệu lực là gì?
   │     (không đặt riêng -> lấy của cha "com.shopnow.payment" -> ... -> ROOT)
   2. DEBUG < INFO? -> bỏ qua ngay, KHÔNG dựng chuỗi, KHÔNG ghi
   │     (nếu đủ mức thì đi tiếp)
   3. Tạo LoggingEvent: thời gian, thread, logger, message, tham số, MDC
   4. Gửi tới các appender gắn với logger và logger cha
   5. Encoder định dạng (pattern hoặc JSON) -> ghi ra console/file
```

Các bước giải thích:

1. **Tìm level hiệu lực.** Logger mang tên đầy đủ của class. Nếu bạn không đặt level riêng cho nó, Logback leo lên package cha tới khi gặp level được đặt; cuối cùng là `ROOT`.
2. **So level.** Dòng log có mức thấp hơn level hiệu lực bị bỏ qua. Đây là thao tác rất rẻ, nên để `log.debug` trong code production không tốn kém, **miễn là** bạn dùng `{}` thay vì nối chuỗi (xem mục 5.2).
3. **Tạo sự kiện.** Lúc này Logback chụp lại MDC của thread hiện tại.
4. **Appender.** Mặc định, sự kiện đi tới appender của logger đó và của tất cả logger cha (gọi là **additivity**). Đây là nguồn gốc của lỗi "một dòng log in ra hai lần" khi tự cấu hình XML sai.
5. **Định dạng và ghi.** Mặc định ghi đồng bộ: thread xử lý request phải chờ ghi xong.

### 3.3 MDC gắn ngữ cảnh vào mọi dòng log

**MDC** là một `Map<String,String>` lưu trong `ThreadLocal`. Bạn đặt `requestId` một lần ở đầu request; mọi dòng log sau đó trên **cùng thread** đều tự có `requestId`, kể cả log từ thư viện bạn không sửa được.

```text
 Request A (thread exec-1)              Request B (thread exec-2)
 MDC.put(requestId, "a1")               MDC.put(requestId, "b7")
 log "Tạo đơn"     -> [a1] Tạo đơn       log "Tạo đơn"     -> [b7] Tạo đơn
 log "Gọi payment" -> [a1] Gọi payment   log "Hết hàng"    -> [b7] Hết hàng
 MDC.clear()                            MDC.clear()
```

Hai hệ quả quan trọng:

- Thread của Tomcat được **tái sử dụng**. Quên `MDC.clear()` thì request sau mang `requestId` của request trước, làm log sai lệch tệ hơn là không có.
- MDC **không tự đi theo** sang thread khác (`@Async`, `CompletableFuture`, thread pool). Bạn phải chép MDC sang, thường bằng `TaskDecorator` (xem [mô hình đồng thời trong Spring](spring-concurrency-models)).

Nếu project có Micrometer Tracing (Spring Boot 3.x), Boot tự đặt `traceId` và `spanId` vào MDC cho mỗi request; từ Boot 3.2, pattern mặc định còn in sẵn hai giá trị này. Khi đó bạn thường chỉ cần thêm các khoá nghiệp vụ như `orderId`, `userId`.

### 3.4 Log văn bản và log có cấu trúc

Log văn bản dễ đọc bằng mắt nhưng khó cho máy. Muốn tìm "mọi lỗi của đơn `ORD-1001` trong 1 giờ" trên hệ thống tập trung, công cụ phải đoán `ORD-1001` nằm ở đâu trong câu. Với log JSON, `orderId` là một trường, lọc chính xác và nhanh.

Từ **Spring Boot 3.4**, Boot hỗ trợ sẵn log JSON theo ba định dạng phổ biến: `ecs` (Elastic Common Schema), `logstash` và `gelf` (Graylog), chỉ cần một thuộc tính. Trước 3.4, bạn phải thêm thư viện như `logstash-logback-encoder` và viết `logback-spring.xml`.

## 4. Sử dụng trong thực tế

Mục này đi qua cấu hình cho order service của ShopNow theo thứ tự bạn thường làm khi dựng một service mới.

### 4.1 Ghi log đúng cách trong code

Đoạn code dưới đây cho thấy cách khai báo logger và chọn level cho từng loại sự kiện. Để ý cách truyền tham số bằng `{}` và cách truyền exception ở tham số cuối.

```java
@Service
public class OrderService {
    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private final PaymentClient paymentClient;

    public OrderService(PaymentClient paymentClient) { this.paymentClient = paymentClient; }

    public Order placeOrder(PlaceOrderRequest req) {
        log.info("Bắt đầu đặt hàng, userId={}, số sản phẩm={}", req.userId(), req.items().size());
        Order order = Order.create(req);
        try {
            paymentClient.charge(order.id(), order.total());
            log.info("Thanh toán thành công, orderId={}", order.id());
        } catch (PaymentDeclinedException e) {
            // Lỗi nghiệp vụ dự kiến: WARN, không cần stack trace
            log.warn("Thẻ bị từ chối, orderId={}, lý do={}", order.id(), e.reason());
            throw e;
        } catch (RuntimeException e) {
            // Lỗi không lường trước: ERROR kèm exception ở tham số cuối để in stack trace
            log.error("Lỗi khi thanh toán, orderId={}", order.id(), e);
            throw e;
        }
        return order;
    }
}
```

Quy ước ngắn gọn cho level: `ERROR` khi cần người can thiệp; `WARN` khi có bất thường nhưng hệ thống tự xử lý được; `INFO` cho mốc nghiệp vụ quan trọng; `DEBUG` cho chi tiết kỹ thuật chỉ bật khi điều tra. Nếu dùng Lombok, `@Slf4j` sinh sẵn field `log` tương đương.

### 4.2 Đặt level theo package và theo nhóm

Cấu hình dưới đây đặt level mặc định, bật chi tiết cho riêng phần thanh toán và gom các package liên quan tới SQL thành một nhóm. Để ý `logging.group`.

```yaml
logging:
  level:
    root: INFO
    com.shopnow: INFO
    com.shopnow.payment: DEBUG      # chỉ package thanh toán
    org.springframework.web: WARN   # bớt log ồn của framework
    sql: DEBUG                      # nhóm có sẵn của Boot: in SQL của Hibernate/JDBC
  group:
    payment: com.shopnow.payment, org.apache.hc.client5.http
```

Sau khi khai báo, `logging.level.payment: DEBUG` bật cùng lúc package của bạn và thư viện HTTP client. Boot có sẵn hai nhóm: `web` (Spring MVC, codec) và `sql` (JDBC, Hibernate SQL). Tránh để `sql: DEBUG` trên production: mỗi câu SQL thành một dòng log, dễ làm đầy ổ đĩa và lộ dữ liệu.

Level cũng đặt được bằng biến môi trường, tiện khi chạy container: `LOGGING_LEVEL_COM_SHOPNOW_PAYMENT=DEBUG`.

### 4.3 Ghi ra file và xoay vòng

Mặc định Boot chỉ in ra console, phù hợp với container (Docker, Kubernetes gom stdout). Khi chạy trên VM, bạn có thể ghi thêm ra file với cấu hình sau.

```yaml
logging:
  file:
    name: /var/log/shopnow/order-service.log
  logback:
    rollingpolicy:
      max-file-size: 50MB       # mặc định 10MB
      max-history: 14           # giữ 14 file cũ, mặc định 7
      total-size-cap: 2GB       # chặn tổng dung lượng
```

Kết quả: khi file đạt 50 MB, Logback đổi tên nó (kèm ngày và số thứ tự) rồi mở file mới; quá giới hạn thì xoá file cũ nhất. Thiếu `total-size-cap`, một đợt log lỗi dồn dập vẫn có thể làm đầy ổ đĩa và kéo sập cả máy.

### 4.4 Đổi level lúc đang chạy bằng Actuator

Đây là lời giải cho vấn đề "phải deploy lại mới bật được DEBUG". Endpoint `loggers` của Actuator cho phép xem và đổi level mà không khởi động lại.

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health, info, loggers
```

```bash
# Xem level hiện tại
curl -s localhost:8081/actuator/loggers/com.shopnow.payment
# Bật DEBUG trong lúc điều tra
curl -s -X POST localhost:8081/actuator/loggers/com.shopnow.payment \
     -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}'
# Trả về như cũ (null = thừa hưởng từ cha)
curl -s -X POST localhost:8081/actuator/loggers/com.shopnow.payment \
     -H 'Content-Type: application/json' -d '{"configuredLevel":null}'
```

Thay đổi chỉ áp dụng cho **instance nhận request** và mất khi restart. Với 6 instance, bạn phải gọi cả 6 (hoặc dùng công cụ quản trị). Endpoint này đổi được hành vi ứng dụng, nên phải đặt sau xác thực hoặc cổng quản trị riêng, không mở ra Internet.

### 4.5 Gắn requestId vào mọi dòng log bằng MDC

Filter dưới đây đặt `requestId` vào MDC ở đầu mỗi request và dọn sạch ở cuối. Để ý khối `finally` và việc trả `requestId` về cho client qua header.

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestIdFilter extends OncePerRequestFilter {
    private static final String HEADER = "X-Request-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res,
                                    FilterChain chain) throws ServletException, IOException {
        String requestId = Optional.ofNullable(req.getHeader(HEADER))
                .filter(id -> id.matches("[A-Za-z0-9-]{8,64}"))   // không tin header tuỳ ý
                .orElseGet(() -> UUID.randomUUID().toString());
        MDC.put("requestId", requestId);
        res.setHeader(HEADER, requestId);    // khách báo lỗi kèm mã này
        try {
            chain.doFilter(req, res);
        } finally {
            MDC.remove("requestId");         // thread sẽ được dùng lại cho request khác
        }
    }
}
```

Tiếp theo, đưa giá trị MDC vào định dạng dòng log. `%X{requestId}` lấy khoá `requestId` từ MDC; nếu không có thì để trống.

```yaml
logging:
  pattern:
    level: "%5p [%X{requestId:-}]"
```

Giờ mọi dòng log của một request đều mang cùng một mã. Khi khách báo lỗi, màn hình lỗi hiển thị `X-Request-Id`, đội trực ca lọc theo mã đó và thấy toàn bộ diễn biến. Trong service, bạn có thể thêm `MDC.put("orderId", ...)` khi đã biết mã đơn, nhớ gỡ ở cuối.

### 4.6 Log JSON cho hệ thống tập trung (Spring Boot 3.4+)

Với Boot 3.4 trở lên, một thuộc tính là đủ để console in JSON. Đoạn cấu hình dưới đây chọn định dạng ECS và thêm tên service.

```yaml
spring:
  application:
    name: order-service
logging:
  structured:
    format:
      console: ecs        # hoặc logstash, gelf
```

Mỗi dòng log thành một object JSON có các trường thời gian, level, logger, message, tên service, cùng toàn bộ khoá MDC (`requestId`, `traceId`). Trên Loki hay Kibana, câu tìm kiếm `orderId = "ORD-1001"` chính xác hơn và nhanh hơn nhiều so với tìm chuỗi tự do.

Một mẹo thường dùng: để log dạng chữ khi chạy local cho dễ đọc, bật JSON qua profile hoặc biến môi trường `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` khi chạy trên môi trường thật.

### 4.7 Cấu hình khác nhau theo profile với `logback-spring.xml`

Khi cần thứ mà `application.yml` không làm được (thêm appender gửi qua mạng, async appender), bạn viết `logback-spring.xml`. Tên có hậu tố `-spring` để Boot nạp nó và cho phép dùng thẻ `<springProfile>`.

```xml
<configuration>
  <include resource="org/springframework/boot/logging/logback/base.xml"/>
  <springProfile name="prod">
    <appender name="ASYNC" class="ch.qos.logback.classic.AsyncAppender">
      <queueSize>8192</queueSize>
      <neverBlock>true</neverBlock>  <!-- hàng đợi đầy thì bỏ log, không chặn request -->
      <appender-ref ref="CONSOLE"/>
    </appender>
    <root level="INFO"><appender-ref ref="ASYNC"/></root>
  </springProfile>
</configuration>
```

`AsyncAppender` đẩy việc ghi sang một thread riêng nên request không phải chờ ổ đĩa. Đổi lại, khi hàng đợi đầy với `neverBlock=true` thì một số dòng log bị bỏ, và log còn trong hàng đợi có thể mất nếu tiến trình bị kill đột ngột. Chỉ bật khi đo được là ghi log đang làm chậm request. Lưu ý: ví dụ trên gắn cả `CONSOLE` (từ `base.xml`) lẫn `ASYNC` vào root; trên dự án thật bạn tự khai báo appender thay vì include để tránh ghi hai lần.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây gặp rất thường xuyên ở các service mới; mỗi bẫy có đủ triệu chứng, nguyên nhân, cách phát hiện và cách sửa.

### 5.1 Ghi mật khẩu, token, số thẻ vào log

- **Triệu chứng:** đội bảo mật phát hiện token đăng nhập hoặc số thẻ trong hệ thống log tập trung, nơi nhiều người có quyền đọc.
- **Nguyên nhân:** `log.info("Request: {}", request)` với `toString()` của record in mọi field; bật `DEBUG` cho HTTP client in nguyên header `Authorization`.
- **Cách phát hiện:** tìm các mẫu như `Bearer `, `password`, 16 chữ số liên tiếp trong log; review code có `log.*(..., request)`.
- **Cách sửa:** chỉ log field cần thiết (id, số lượng); ghi đè `toString()` để che field nhạy cảm; không bật `DEBUG` cho HTTP client trên production; nếu cần, thêm bước che dữ liệu (masking) trong encoder.

:::pitfall Log là nơi rò rỉ dữ liệu phổ biến
Log thường được giữ lâu, sao chép sang nhiều hệ thống và ít được kiểm soát quyền đọc như database. Dữ liệu cá nhân và bí mật lọt vào log coi như đã lộ.
:::

### 5.2 Nối chuỗi trong lời gọi log

- **Triệu chứng:** CPU và bộ nhớ tăng dù production để `INFO`, profiler thấy nhiều thời gian trong `toString()` và `StringBuilder`.
- **Nguyên nhân:** `log.debug("Giỏ hàng: " + cart)` dựng chuỗi **trước khi** gọi hàm, nên vẫn tốn công kể cả khi `DEBUG` bị tắt.
- **Cách phát hiện:** tìm mẫu `log\.\w+\(".*" \+` trong code; bật quy tắc tương ứng của SonarQube hoặc PMD.
- **Cách sửa:** dùng `log.debug("Giỏ hàng: {}", cart)`. Nếu tham số tốn kém để tính, bọc trong `if (log.isDebugEnabled())` hoặc dùng API fluent `log.atDebug().addArgument(() -> expensive()).log(...)` của SLF4J 2.x.

### 5.3 requestId của request trước dính sang request sau

- **Triệu chứng:** log của một request mang `requestId` của request khác, điều tra đi sai hướng.
- **Nguyên nhân:** đặt `MDC.put(...)` mà không xoá trong `finally`; thread được trả về pool với MDC cũ.
- **Cách phát hiện:** cùng một `requestId` xuất hiện ở các request cách nhau nhiều phút, với đường dẫn khác nhau.
- **Cách sửa:** luôn xoá trong `finally` như mục 4.5; khi chuyển việc sang thread khác, chép MDC bằng `TaskDecorator` và dọn sau khi chạy xong.

### 5.4 Log in hai lần hoặc không in gì

- **Triệu chứng:** mỗi dòng log xuất hiện hai lần; hoặc sau khi thêm `logback-spring.xml`, log của một package biến mất.
- **Nguyên nhân:** gắn appender cho cả logger con lẫn `ROOT` (additivity khiến sự kiện đi qua cả hai); hoặc đặt tên file `logback.xml` thay vì `logback-spring.xml` khiến Logback nạp nó trước Boot, bỏ qua `<springProfile>` và các thuộc tính `logging.*`.
- **Cách phát hiện:** chạy với `-Dlogback.debug=true` để Logback in ra cấu hình nó thật sự nạp.
- **Cách sửa:** đặt `additivity="false"` cho logger có appender riêng, hoặc chỉ gắn appender ở `ROOT`; dùng tên `logback-spring.xml`.

### 5.5 Log ERROR cho lỗi của người dùng

- **Triệu chứng:** cảnh báo "tỉ lệ ERROR cao" kêu liên tục, đội trực ca bỏ qua, rồi bỏ lỡ lỗi thật.
- **Nguyên nhân:** mọi exception, kể cả lỗi validation 400 hay "sai mật khẩu", đều được log `ERROR` kèm stack trace.
- **Cách phát hiện:** thống kê top message ở mức `ERROR`; phần lớn là lỗi 4xx.
- **Cách sửa:** lỗi do client (4xx) ghi `INFO` hoặc `WARN`, không kèm stack trace; chỉ lỗi phía server cần người xử lý mới là `ERROR`. Xử lý tập trung trong `@RestControllerAdvice` để quy tắc nhất quán.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn quyết định ghi bao nhiêu, ở định dạng nào, và chỗ nào nên dùng công cụ khác thay cho log.

| Quyết định | Lựa chọn A | Lựa chọn B | Gợi ý |
|---|---|---|---|
| Định dạng | Văn bản (dễ đọc) | JSON (máy lọc được) | Local: văn bản; môi trường thật: JSON |
| Cách ghi | Đồng bộ (không mất log) | Async (nhanh, có thể mất log) | Đồng bộ, đổi sang async khi đo thấy chậm |
| Nơi ghi | Console (stdout) | File trên máy | Container: console; VM: file có xoay vòng |
| Lượng log | Nhiều `INFO` (đủ chi tiết) | Ít (rẻ, dễ đọc) | `INFO` cho mốc nghiệp vụ, `DEBUG` bật khi cần |
| Thư viện | Logback (mặc định) | Log4j2 | Giữ Logback trừ khi có lý do đo được |

**Log, metric hay trace?**

| Câu hỏi | Công cụ |
|---|---|
| Có bao nhiêu đơn lỗi mỗi phút, p99 là bao nhiêu? | Metric (Micrometer) |
| Request này chậm ở service nào? | Trace (Micrometer Tracing, OpenTelemetry) |
| Đơn `ORD-1001` đã đi qua những bước nào, lỗi gì? | Log có `requestId`/`traceId` |
| Ai đổi giá sản phẩm 3 tháng trước? | Bảng audit trong database |

Tốn kém của log là có thật: hệ thống tập trung thường tính tiền theo dung lượng nhận vào. Một dòng `INFO` ở vòng lặp xử lý 10.000 sản phẩm mỗi lần có thể sinh hàng GB mỗi ngày. Ghi log có chủ đích, không ghi "cho chắc".

## 7. Góc phỏng vấn

Các câu hỏi về logging thường xuất hiện ở vòng Junior và Middle, và là câu mở đầu để hỏi tiếp về vận hành production.

:::interview "Spring Boot ghi log bằng gì? Làm sao bật DEBUG cho một package trên production mà không deploy lại?"
**Câu trả lời tốt:** Code gọi SLF4J, Logback là cài đặt mặc định do `spring-boot-starter-logging` kéo theo. Level đặt theo tên package qua `logging.level.<package>`, logger con thừa hưởng level của cha. Trên production, tôi dùng endpoint `/actuator/loggers` để đổi level của một package lúc đang chạy; thay đổi chỉ áp dụng cho instance đó và mất khi restart, nên phải gọi trên mọi instance và nhớ trả về như cũ. Endpoint này phải được bảo vệ.

**Câu trả lời bị trừ điểm:** "Sửa `application.yml` rồi deploy lại", hoặc dùng `System.out.println`.
:::

:::interview "Làm sao lọc được toàn bộ log của một request khi có 6 instance chạy song song?"
**Câu trả lời tốt:** Gắn một mã duy nhất cho mỗi request (requestId hoặc traceId từ Micrometer Tracing) vào **MDC** ở một filter, đưa nó vào pattern hoặc log JSON, xoá trong `finally` vì thread được tái sử dụng, và chép MDC khi chuyển sang thread khác. Log của mọi instance đẩy về một hệ thống tập trung dạng JSON, lọc theo trường `requestId`. Trả mã này cho client qua header để khách báo lỗi kèm mã.

**Câu trả lời bị trừ điểm:** "SSH vào từng máy rồi grep theo thời gian".
:::

## Key takeaways

- Code gọi SLF4J, Spring Boot dùng Logback bên dưới; đặt level theo package bằng `logging.level.*` hoặc nhóm bằng `logging.group.*`.
- Dùng `{}` thay vì nối chuỗi để log bị tắt gần như không tốn gì; truyền exception ở tham số cuối để có stack trace.
- `/actuator/loggers` đổi level lúc đang chạy, chỉ trên instance được gọi và mất khi restart; phải bảo vệ endpoint này.
- MDC gắn requestId vào mọi dòng log của thread; luôn xoá trong `finally` và chép sang thread khác khi chạy bất đồng bộ.
- Từ Spring Boot 3.4, `logging.structured.format.console` bật log JSON (ecs, logstash, gelf) cho hệ thống log tập trung.
- Không ghi mật khẩu, token, dữ liệu cá nhân vào log; lỗi 4xx không phải `ERROR`.
