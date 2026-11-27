---
id: art-spring-boot-logging
slug: spring-boot-logging
title: "Logging trong Spring Boot: SLF4J, Logback, log level, MDC và log JSON"
summary: "Spring Boot ghi log bằng gì, cấu hình log level theo package, đổi level lúc đang chạy, gắn requestId vào mọi dòng log bằng MDC và ghi log JSON để tra cứu trên production."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 25
tags: [logging, slf4j, logback, mdc, structured-logging, actuator]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-31, q-spring-32]
relatedArticles: [spring-boot-basics, spring-rest-client, spring-boot-production, system-design-observability]
---

Lúc 2 giờ sáng, một đơn hàng bị trừ tiền hai lần, và thứ duy nhất bạn có trong tay là log. Nếu log thiếu mã request, lẫn giữa hàng trăm request khác, hoặc đang ở mức `INFO` nên không thấy chi tiết, bạn chỉ còn cách đoán mò.

Bài này giúp bạn ghi log đúng cách trong Spring Boot ngay từ đầu: chọn thư viện, đặt mức log, gắn ngữ cảnh vào từng dòng, và ghi log ở dạng máy đọc được.

## 1. Tổng quan: logging trong Spring Boot là gì và tại sao cần

Mục này trả lời ba câu hỏi: log giải quyết vấn đề gì, Spring Boot đã chuẩn bị sẵn những gì, và khi nào log không phải công cụ phù hợp.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy 6 instance sau load balancer, mỗi giây nhận khoảng 300 request (số liệu minh hoạ).

Một khách báo: "Tôi bấm đặt hàng lúc 14:05, app báo lỗi nhưng tôi vẫn bị trừ tiền". Đội trực ca mở log và gặp ba vấn đề:

- **Log không có ngữ cảnh.** Log được in bằng `System.out.println`: không có thời gian, không có tên class, không biết dòng nào thuộc request nào.
- **Log cần thiết bị tắt.** Phần gọi cổng thanh toán chỉ ghi ở mức `DEBUG`, còn production đang để mức `INFO`. Muốn bật lên phải sửa cấu hình và deploy lại, mất 20 phút.
- **Log nằm rải rác.** 6 instance ghi ra 6 nơi khác nhau, dưới dạng văn bản tự do. Muốn tìm "mọi dòng log của đơn `ORD-1001`" phải `grep` trên từng máy.

Không có log tốt, mỗi sự cố production trở thành một buổi đoán mò kéo dài hàng giờ.

### 1.2 Logging trong Spring Boot là gì

**Logging** là việc ứng dụng ghi lại các sự kiện đang xảy ra, như bắt đầu xử lý đơn, gọi cổng thanh toán, lỗi kết nối. Mỗi sự kiện kèm thời gian, mức độ nghiêm trọng và ngữ cảnh, để người vận hành đọc lại sau.

Spring Boot đã chọn sẵn một bộ hai thư viện:

- **SLF4J** là lớp API chung. Code của bạn chỉ gọi SLF4J.
- **Logback** là thư viện thật sự ghi log, nằm bên dưới SLF4J.

Ngay khi tạo project, bạn đã có cấu hình mặc định hợp lý, không cần viết file XML nào.

**Một hình ảnh để dễ nhớ:** SLF4J giống ổ cắm điện chuẩn trên tường, Logback giống nhà máy điện. Thiết bị (code của bạn và các thư viện) chỉ cần cắm vào ổ chuẩn. Muốn đổi sang nhà máy khác (ví dụ Log4j2), bạn không phải sửa thiết bị nào.

Phép so sánh dừng ở đây: đổi "nhà máy" vẫn cần đổi dependency và file cấu hình, chỉ là không phải sửa code.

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

**Mô hình tư duy:** mỗi dòng log phải trả lời được bốn câu hỏi:

1. **Khi nào?** Thời gian.
2. **Ở đâu?** Service, instance, class.
3. **Cái gì?** Sự kiện và mức độ nghiêm trọng.
4. **Thuộc request nào?** requestId, traceId, orderId.

Ba thành phần chia nhau lo việc này: **level** quyết định dòng log có được ghi hay không; **appender** quyết định nó được ghi đi đâu; **MDC** lo phần "thuộc request nào".

## 3. Cơ chế hoạt động

Mục này giải thích điều gì xảy ra từ lúc bạn gọi `log.info(...)` tới lúc một dòng chữ xuất hiện trên console, và vì sao cấu hình level lại có hiệu lực.

### 3.1 Spring Boot khởi tạo hệ thống log

Quá trình khởi tạo gồm bốn bước:

1. **Kéo thư viện vào.** `spring-boot-starter-web` (và mọi starter khác) kéo theo `spring-boot-starter-logging`. Starter này gồm Logback, SLF4J, và các **cầu nối** (bridge) cho `java.util.logging` và Commons Logging. Nhờ có cầu nối, log của Tomcat hay Hibernate, vốn dùng thư viện log khác, cũng đi chung một đường với log của bạn.
2. **Đọc cấu hình rất sớm.** Ngay đầu quá trình khởi động, trước cả khi tạo bean, `LoggingApplicationListener` đọc các thuộc tính `logging.*` từ `application.yml`, biến môi trường và tham số dòng lệnh.
3. **Chọn file cấu hình.** Nếu classpath có file `logback-spring.xml`, Boot dùng nó. Nếu không, Boot dùng cấu hình mặc định: in ra console, mức `INFO` cho logger gốc.
4. **Áp dụng level.** Boot áp dụng các `logging.level.*` và `logging.group.*` bạn khai báo.

Hệ quả thực tế: log viết trong constructor của bean hay trong `@PostConstruct` đã được định dạng đúng. Lý do là hệ thống log sẵn sàng trước khi container bắt đầu tạo bean.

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

1. **Tìm level hiệu lực.** Logger mang tên đầy đủ của class, ví dụ `com.shopnow.payment.PaymentClient`. Nếu bạn không đặt level riêng cho nó, Logback leo dần lên package cha cho tới khi gặp một level được đặt. Nếu không có package nào được đặt, nó dùng level của `ROOT`.
2. **So sánh level.** Dòng log có mức thấp hơn level hiệu lực bị bỏ qua ngay. Phép so sánh này rất rẻ. Vì vậy để `log.debug` trong code production gần như không tốn gì, **miễn là** bạn dùng `{}` thay vì nối chuỗi (xem mục 5.2).
3. **Tạo sự kiện log.** Ở bước này, Logback chụp lại MDC của thread hiện tại và đóng gói cùng message.
4. **Gửi tới appender.** Mặc định, sự kiện đi tới appender của chính logger đó **và** của tất cả logger cha. Cơ chế này gọi là **additivity**. Nó là nguồn gốc của lỗi "một dòng log in ra hai lần" khi tự viết cấu hình XML sai.
5. **Định dạng và ghi.** Mặc định việc ghi là đồng bộ: thread đang xử lý request phải chờ ghi xong mới chạy tiếp.

### 3.3 MDC gắn ngữ cảnh vào mọi dòng log

**MDC** về bản chất là một `Map<String,String>` lưu trong `ThreadLocal`, tức mỗi thread có một bản riêng.

Bạn đặt `requestId` vào MDC một lần ở đầu request. Sau đó, mọi dòng log trên **cùng thread** đều tự mang `requestId`, kể cả log từ thư viện mà bạn không sửa được code.

```text
 Request A (thread exec-1)              Request B (thread exec-2)
 MDC.put(requestId, "a1")               MDC.put(requestId, "b7")
 log "Tạo đơn"     -> [a1] Tạo đơn       log "Tạo đơn"     -> [b7] Tạo đơn
 log "Gọi payment" -> [a1] Gọi payment   log "Hết hàng"    -> [b7] Hết hàng
 MDC.clear()                            MDC.clear()
```

Vì MDC gắn với thread, có hai hệ quả quan trọng:

- **Phải dọn MDC sau mỗi request.** Thread của Tomcat được **tái sử dụng** cho request khác. Quên `MDC.clear()` thì request sau mang `requestId` của request trước. Log sai như vậy còn tệ hơn là không có log.
- **MDC không tự đi theo sang thread khác.** Khi việc chuyển sang `@Async`, `CompletableFuture` hay một thread pool, MDC ở lại thread cũ. Bạn phải tự chép MDC sang, thường bằng `TaskDecorator` (xem [mô hình đồng thời trong Spring](spring-concurrency-models)).

Nếu project có Micrometer Tracing (Spring Boot 3.x), Boot tự đặt `traceId` và `spanId` vào MDC cho mỗi request. Từ Boot 3.2, pattern log mặc định còn in sẵn hai giá trị này. Khi đó bạn thường chỉ cần thêm các khoá nghiệp vụ như `orderId`, `userId`.

### 3.4 Log văn bản và log có cấu trúc

Log văn bản dễ đọc bằng mắt, nhưng khó cho máy xử lý. Giả sử bạn muốn tìm "mọi lỗi của đơn `ORD-1001` trong 1 giờ qua" trên hệ thống log tập trung. Với log văn bản, công cụ phải đoán `ORD-1001` nằm ở đâu trong câu.

Với log JSON (còn gọi là **log có cấu trúc**), `orderId` là một trường riêng. Việc lọc vì thế chính xác và nhanh hơn nhiều.

Từ **Spring Boot 3.4**, Boot hỗ trợ sẵn log JSON theo ba định dạng phổ biến, chỉ cần một thuộc tính:

- `ecs` (Elastic Common Schema);
- `logstash`;
- `gelf` (dùng cho Graylog).

Trước bản 3.4, bạn phải thêm thư viện như `logstash-logback-encoder` và tự viết `logback-spring.xml`.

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

Quy ước chọn level:

| Level | Dùng khi | Ví dụ |
|---|---|---|
| `ERROR` | Cần người can thiệp | Lỗi không lường trước khi gọi thanh toán |
| `WARN` | Có bất thường, nhưng hệ thống tự xử lý được | Thẻ bị từ chối |
| `INFO` | Mốc nghiệp vụ quan trọng | Bắt đầu đặt hàng, thanh toán thành công |
| `DEBUG` | Chi tiết kỹ thuật, chỉ bật khi điều tra | Nội dung request gửi cổng thanh toán |

Nếu dùng Lombok, annotation `@Slf4j` sinh sẵn một field `log` tương đương với dòng khai báo logger ở trên.

### 4.2 Đặt level theo package và theo nhóm

Cấu hình dưới đây làm ba việc: đặt level mặc định, bật chi tiết cho riêng phần thanh toán, và khai báo một nhóm package. Để ý khối `logging.group`.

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

Nhóm `payment` gom package của bạn và package của thư viện HTTP client. Sau khi khai báo, chỉ cần `logging.level.payment: DEBUG` là bật cùng lúc cả hai.

Boot có sẵn hai nhóm:

- `web`: Spring MVC và các codec.
- `sql`: JDBC và SQL của Hibernate.

Tránh để `sql: DEBUG` trên production. Mỗi câu SQL thành một dòng log, vừa dễ làm đầy ổ đĩa, vừa dễ lộ dữ liệu.

Level cũng đặt được bằng biến môi trường, tiện khi chạy container: `LOGGING_LEVEL_COM_SHOPNOW_PAYMENT=DEBUG`.

### 4.3 Ghi ra file và xoay vòng

Mặc định Boot chỉ in log ra console. Điều này phù hợp với container, vì Docker và Kubernetes tự gom stdout. Khi chạy trên máy ảo (VM), bạn có thể ghi thêm ra file với cấu hình sau:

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

Cách hoạt động: khi file đạt 50 MB, Logback đổi tên nó (thêm ngày và số thứ tự), rồi mở một file mới. Khi vượt giới hạn số file hoặc tổng dung lượng, file cũ nhất bị xoá.

Đừng bỏ `total-size-cap`. Thiếu nó, một đợt log lỗi dồn dập vẫn có thể làm đầy ổ đĩa và kéo sập cả máy.

### 4.4 Đổi level lúc đang chạy bằng Actuator

Đây là lời giải cho vấn đề "phải deploy lại mới bật được DEBUG" ở mục 1.1. Endpoint `loggers` của Actuator cho phép xem và đổi level ngay lúc ứng dụng đang chạy.

Trước tiên, mở endpoint này trong cấu hình:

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

Ba điều cần nhớ khi dùng endpoint này:

- **Chỉ áp dụng cho instance nhận request.** Với 6 instance, bạn phải gọi cả 6, hoặc dùng công cụ quản trị gọi hộ.
- **Mất khi restart.** Level quay về giá trị trong cấu hình.
- **Phải được bảo vệ.** Endpoint này đổi được hành vi của ứng dụng, nên phải đặt sau xác thực hoặc ở cổng quản trị riêng, không mở ra Internet.

### 4.5 Gắn requestId vào mọi dòng log bằng MDC

Filter dưới đây đặt `requestId` vào MDC ở đầu mỗi request và dọn sạch ở cuối. Để ý hai chỗ: khối `finally`, và việc trả `requestId` về cho client qua header.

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

Tiếp theo, đưa giá trị trong MDC vào định dạng của dòng log. Cú pháp `%X{requestId:-}` lấy khoá `requestId` từ MDC; nếu không có thì để trống.

```yaml
logging:
  pattern:
    level: "%5p [%X{requestId:-}]"
```

Giờ mọi dòng log của một request đều mang cùng một mã. Luồng điều tra trở nên đơn giản:

1. Màn hình lỗi của app hiển thị `X-Request-Id`, khách gửi kèm mã này khi báo lỗi.
2. Đội trực ca lọc log theo mã đó.
3. Toàn bộ diễn biến của request hiện ra, từ lúc vào tới lúc lỗi.

Trong service, bạn có thể thêm `MDC.put("orderId", ...)` khi đã biết mã đơn. Nhớ gỡ nó ra ở cuối, giống `requestId`.

### 4.6 Log JSON cho hệ thống tập trung (Spring Boot 3.4+)

Với Boot 3.4 trở lên, chỉ một thuộc tính là đủ để console in log dạng JSON. Đoạn cấu hình dưới đây chọn định dạng ECS, và khai báo tên service để nó xuất hiện trong mỗi dòng log:

```yaml
spring:
  application:
    name: order-service
logging:
  structured:
    format:
      console: ecs        # hoặc logstash, gelf
```

Mỗi dòng log thành một object JSON, gồm các trường: thời gian, level, logger, message, tên service, cùng toàn bộ khoá trong MDC (`requestId`, `traceId`...). Trên Loki hay Kibana, câu tìm kiếm `orderId = "ORD-1001"` chính xác và nhanh hơn nhiều so với tìm một chuỗi tự do.

**Mẹo thường dùng:** để log dạng chữ khi chạy local cho dễ đọc. Trên môi trường thật, bật JSON qua profile, hoặc qua biến môi trường `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs`.

### 4.7 Cấu hình khác nhau theo profile với `logback-spring.xml`

Có những việc `application.yml` không làm được, như thêm appender gửi log qua mạng, hay dùng async appender. Khi đó bạn viết file `logback-spring.xml`.

Hậu tố `-spring` trong tên file là quan trọng. Nó giúp Boot nạp file sau khi đã chuẩn bị xong cấu hình, và cho phép bạn dùng thẻ `<springProfile>` để chia cấu hình theo profile.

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

`AsyncAppender` đẩy việc ghi log sang một thread riêng, nên thread xử lý request không phải chờ ổ đĩa. Đổi lại, bạn chấp nhận hai rủi ro:

- Khi hàng đợi đầy và `neverBlock=true`, một số dòng log bị bỏ.
- Log còn nằm trong hàng đợi có thể mất nếu tiến trình bị kill đột ngột.

Vì vậy chỉ bật async khi đo được rằng việc ghi log đang làm chậm request.

**Lưu ý về ví dụ trên:** file `base.xml` được include đã gắn sẵn appender `CONSOLE` vào root, rồi ví dụ lại gắn thêm `ASYNC` (vốn cũng ghi ra `CONSOLE`). Kết quả là mỗi dòng log ra console hai lần. Trên dự án thật, hãy tự khai báo appender thay vì include `base.xml`.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây gặp rất thường xuyên ở các service mới. Mỗi bẫy được trình bày theo thứ tự: triệu chứng, nguyên nhân, cách phát hiện, cách sửa.

### 5.1 Ghi mật khẩu, token, số thẻ vào log

- **Triệu chứng:** đội bảo mật phát hiện token đăng nhập hoặc số thẻ trong hệ thống log tập trung, nơi nhiều người có quyền đọc.
- **Nguyên nhân:** hai nguồn hay gặp:
  - `log.info("Request: {}", request)`, trong đó `toString()` mặc định của record in ra **mọi** field;
  - bật `DEBUG` cho HTTP client, khiến nó in nguyên header `Authorization`.
- **Cách phát hiện:** tìm trong log các mẫu như `Bearer `, `password`, hay 16 chữ số liên tiếp; review code có dạng `log.*(..., request)`.
- **Cách sửa:**
  - chỉ log các field cần thiết (id, số lượng);
  - ghi đè `toString()` để che các field nhạy cảm;
  - không bật `DEBUG` cho HTTP client trên production;
  - nếu cần, thêm bước che dữ liệu (masking) trong encoder.

:::pitfall Log là nơi rò rỉ dữ liệu phổ biến
Log thường được giữ lâu, được sao chép sang nhiều hệ thống, và ít được kiểm soát quyền đọc chặt như database.

Vì vậy, dữ liệu cá nhân hay bí mật đã lọt vào log thì nên coi như đã bị lộ.
:::

### 5.2 Nối chuỗi trong lời gọi log

- **Triệu chứng:** CPU và bộ nhớ tăng dù production đang để mức `INFO`. Profiler thấy nhiều thời gian nằm trong `toString()` và `StringBuilder`.
- **Nguyên nhân:** với `log.debug("Giỏ hàng: " + cart)`, Java dựng xong chuỗi **trước khi** gọi hàm `debug`. Vì vậy công dựng chuỗi vẫn bị tốn, kể cả khi `DEBUG` đang tắt và dòng log bị bỏ đi.
- **Cách phát hiện:** tìm mẫu `log\.\w+\(".*" \+` trong code; hoặc bật quy tắc tương ứng của SonarQube, PMD.
- **Cách sửa:** viết `log.debug("Giỏ hàng: {}", cart)`. Với `{}`, chuỗi chỉ được dựng khi dòng log thật sự được ghi.

  Nếu bản thân tham số tốn kém để tính, có hai cách: bọc trong `if (log.isDebugEnabled())`, hoặc dùng API fluent của SLF4J 2.x: `log.atDebug().addArgument(() -> expensive()).log(...)`.

### 5.3 requestId của request trước dính sang request sau

- **Triệu chứng:** log của một request mang `requestId` của request khác, khiến việc điều tra đi sai hướng.
- **Nguyên nhân:** gọi `MDC.put(...)` mà không xoá trong `finally`. Thread được trả về pool mà vẫn mang MDC cũ.
- **Cách phát hiện:** cùng một `requestId` xuất hiện ở các request cách nhau nhiều phút, với đường dẫn khác nhau.
- **Cách sửa:** luôn xoá trong `finally` như mục 4.5. Khi chuyển việc sang thread khác, chép MDC bằng `TaskDecorator`, và dọn sau khi việc chạy xong.

### 5.4 Log in hai lần hoặc không in gì

- **Triệu chứng:** mỗi dòng log xuất hiện hai lần; hoặc sau khi thêm `logback-spring.xml`, log của một package biến mất.
- **Nguyên nhân:** mỗi triệu chứng có một nguyên nhân riêng:
  - **In hai lần:** gắn appender cho cả logger con lẫn `ROOT`. Do additivity, sự kiện đi qua cả hai appender.
  - **Mất log:** đặt tên file là `logback.xml` thay vì `logback-spring.xml`. Logback tự nạp file này trước khi Boot kịp can thiệp, nên thẻ `<springProfile>` và các thuộc tính `logging.*` bị bỏ qua.
- **Cách phát hiện:** chạy với `-Dlogback.debug=true` để Logback in ra cấu hình mà nó thật sự đã nạp.
- **Cách sửa:** đặt `additivity="false"` cho logger có appender riêng, hoặc chỉ gắn appender ở `ROOT`; đổi tên file thành `logback-spring.xml`.

### 5.5 Log ERROR cho lỗi của người dùng

- **Triệu chứng:** cảnh báo "tỉ lệ ERROR cao" kêu liên tục. Đội trực ca quen dần và bỏ qua, rồi bỏ lỡ một lỗi thật.
- **Nguyên nhân:** mọi exception, kể cả lỗi validation 400 hay "sai mật khẩu", đều được log ở mức `ERROR` kèm stack trace.
- **Cách phát hiện:** thống kê các message xuất hiện nhiều nhất ở mức `ERROR`; nếu phần lớn là lỗi 4xx thì đúng là bẫy này.
- **Cách sửa:**
  - lỗi do client (4xx) ghi ở mức `INFO` hoặc `WARN`, không kèm stack trace;
  - chỉ lỗi phía server cần người xử lý mới là `ERROR`;
  - xử lý tập trung trong `@RestControllerAdvice` để quy tắc được áp dụng nhất quán.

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

**Chi phí của log là có thật.** Hệ thống log tập trung thường tính tiền theo dung lượng nhận vào. Một dòng `INFO` đặt trong vòng lặp xử lý 10.000 sản phẩm có thể sinh ra hàng GB log mỗi ngày.

Hãy ghi log có chủ đích, đừng ghi "cho chắc".

## 7. Góc phỏng vấn

Câu hỏi về logging thường xuất hiện ở vòng Junior và Middle. Nó cũng hay được dùng làm câu mở đầu để hỏi tiếp về vận hành production.

:::interview "Spring Boot ghi log bằng gì? Làm sao bật DEBUG cho một package trên production mà không deploy lại?"
**Câu trả lời tốt:**

- Code gọi SLF4J; Logback là cài đặt mặc định, do `spring-boot-starter-logging` kéo theo.
- Level đặt theo tên package qua `logging.level.<package>`; logger con thừa hưởng level của cha.
- Trên production, tôi dùng endpoint `/actuator/loggers` để đổi level của một package ngay lúc đang chạy.
- Thay đổi chỉ áp dụng cho instance được gọi và mất khi restart, nên phải gọi trên mọi instance và nhớ trả về như cũ. Endpoint này phải được bảo vệ.

**Câu trả lời bị trừ điểm:** "Sửa `application.yml` rồi deploy lại", hoặc dùng `System.out.println`.
:::

:::interview "Làm sao lọc được toàn bộ log của một request khi có 6 instance chạy song song?"
**Câu trả lời tốt:**

1. Gắn một mã duy nhất cho mỗi request (requestId, hoặc traceId từ Micrometer Tracing) vào **MDC**, trong một filter.
2. Đưa mã đó vào pattern log hoặc log JSON.
3. Xoá MDC trong `finally` vì thread được tái sử dụng; chép MDC khi chuyển việc sang thread khác.
4. Đẩy log của mọi instance về một hệ thống tập trung dưới dạng JSON, rồi lọc theo trường `requestId`.
5. Trả mã này cho client qua header, để khách gửi kèm khi báo lỗi.

**Câu trả lời bị trừ điểm:** "SSH vào từng máy rồi grep theo thời gian".
:::

## Key takeaways

- Code gọi SLF4J, Spring Boot dùng Logback bên dưới; đặt level theo package bằng `logging.level.*` hoặc nhóm bằng `logging.group.*`.
- Dùng `{}` thay vì nối chuỗi để log bị tắt gần như không tốn gì; truyền exception ở tham số cuối để có stack trace.
- `/actuator/loggers` đổi level lúc đang chạy, chỉ trên instance được gọi và mất khi restart; phải bảo vệ endpoint này.
- MDC gắn requestId vào mọi dòng log của thread; luôn xoá trong `finally` và chép sang thread khác khi chạy bất đồng bộ.
- Từ Spring Boot 3.4, `logging.structured.format.console` bật log JSON (ecs, logstash, gelf) cho hệ thống log tập trung.
- Không ghi mật khẩu, token, dữ liệu cá nhân vào log; lỗi 4xx không phải `ERROR`.
