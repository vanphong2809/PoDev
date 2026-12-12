---
id: art-design-patterns-in-spring
slug: design-patterns-in-spring
title: "Design pattern trong JDK và Spring: nhận diện và dùng đúng"
summary: "Nhận diện Decorator, View, Proxy, Template Method callback, Observer và Strategy đứng sau JDK & Spring Boot 3; nắm cam kết, đọc stack trace proxy, gỡ bẫy @EventListener đồng bộ và chọn strategy an toàn lúc chạy."
topic: design-pattern
subtopic: "Patterns trong Spring"
level: intermediate
readTimeMin: 23
tags: [spring, jdk, proxy, template-method, observer, strategy, application-event, jdbc-template]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-05, q-design-pattern-20, q-design-pattern-21, q-design-pattern-27]
relatedArticles: [proxy-pattern, template-method-pattern, observer-pattern, extensible-design-patterns, hexagonal-architecture-spring, design-patterns-introduction]
---

Mỗi ngày viết Java/Spring bạn đều dùng hàng loạt design pattern có sẵn: `BufferedInputStream` là Decorator, `Collections.unmodifiableList` là View, `@Transactional` là Proxy, `JdbcTemplate` là Template Method dạng callback, `ApplicationEventPublisher` là Observer. Điểm khác biệt giữa dùng theo thói quen và dùng ở mức Senior là **nhận ra pattern đứng sau API để đoán đúng cam kết và cái bẫy đi kèm** — thay vì chờ tới khi gửi email lỗi làm rollback đơn hàng hoặc đổi tên class làm sập strategy trên production mới đi debug. Bài này mổ xẻ các pattern cốt lõi trong JDK và Spring Boot 3 qua bốn lỗi thực tế, kèm cách tự viết template và chọn strategy an toàn lúc chạy.

*(Đã thuộc bảng ánh xạ pattern trong JDK/Spring? Bạn có thể nhảy thẳng xuống Mục 3 để xem viết template callback riêng, Mục 4 để gỡ bẫy `@EventListener`, và Mục 5 để chọn Strategy an toàn theo key nghiệp vụ.)*

## 1. Bài toán thực tế và bản chất nhận diện pattern trong JDK & Spring

### 1.1 Nỗi đau trong codebase: bốn sự cố vì quên pattern đứng sau API

Chỉ trong một quý ở **ShopNow**, ba đoạn code nhìn rất "đúng chuẩn Spring" dưới đây đã gây ra ba sự cố production liên tiếp:

```java
// Lỗi 1: tưởng Collections.unmodifiableList là bản sao đóng băng
List<OrderItem> invoiceItems = Collections.unmodifiableList(cart.items());
cart.addItem(mouse); // hoá đơn vừa tạo cũng "tự" mọc thêm 1 dòng mouse!

// Lỗi 2: tưởng @EventListener tự chạy nền nên gửi mail trực tiếp
@Component
class OrderEmailListener {
    @EventListener
    void on(OrderPlaced event) {
        mailClient.sendConfirmation(event.orderId()); // Mail server lỗi -> ROLLBACK luôn đơn hàng!
    }
}

// Lỗi 3: inject Map<String, T> dùng bean name làm key nghiệp vụ
@Service
class ShippingFeeService {
    private final Map<String, ShippingFeePolicy> policies; // key = "expressFeePolicy"
    long fee(Cart cart, String method) {
        // Đổi tên class ExpressFee -> ExpressFeePolicy: NPE ngay trên production!
        return policies.get(method).calculate(cart);
    }
}
```

Cộng thêm sự cố thứ tư: một báo cáo tự viết JDBC thuần quên đóng `ResultSet` trong nhánh `catch`, làm cạn connection pool sau 48 giờ. Cả bốn sự cố không phải lỗi logic nghiệp vụ phức tạp — chúng đều đến từ việc dùng API mà không nhớ **cam kết của pattern đứng sau nó**.

### 1.2 Bản đồ nhanh: pattern nào đứng sau JDK và Spring?

Nhận diện được pattern giúp bạn vừa đọc mã nguồn Spring nhanh hơn (tên class nói thẳng vai trò: `*Adapter`, `*Template`, `*Builder`, `Composite*`, `*Interceptor`), vừa đoán ngay giới hạn kỹ thuật của nó:

| Pattern | Trong JDK | Trong Spring Boot 3 | Hệ quả cần nhớ |
|---|---|---|---|
| **Decorator / View** | `BufferedInputStream`, `Collections.unmodifiableList` | `BeanPostProcessor` bọc bean | View phản ánh list gốc; đóng stream ngoài cùng đóng cả chuỗi |
| **Adapter** | `InputStreamReader`, `Arrays.asList` | `HandlerAdapter`, `RestClientAdapter` | `DispatcherServlet` gọi mọi kiểu handler qua 1 interface |
| **Static Factory / Flyweight** | `List.of()`, `Integer.valueOf()` | `BeanFactory`, `FactoryBean` | `Integer.valueOf` cache -128..127 (đừng so `==`) |
| **Proxy** | `java.lang.reflect.Proxy` | `@Transactional`, `@Cacheable`, `@Async` | Bỏ qua nếu self-invocation hoặc method `final`/`private` |
| **Template Method** | `AbstractList`, `HttpServlet.service()` | `JdbcTemplate`, `TransactionTemplate` | Spring dùng callback thay kế thừa; tự lo đóng tài nguyên |
| **Observer** | `java.util.Observer` (deprecated Java 9) | `ApplicationEventPublisher`, `@EventListener` | Mặc định **đồng bộ**, cùng thread & transaction, mất khi crash |
| **Strategy** | `Comparator` | Inject `List<T>`, `PlatformTransactionManager` | Chọn theo key nghiệp vụ, không dùng bean name |
| **Chain of Responsibility** | — | `SecurityFilterChain`, `HandlerInterceptor`, `ClientHttpRequestInterceptor` | Thứ tự quyết định hành vi; quên gọi tiếp sẽ cắt chuỗi |
| **Builder / Composite** | `HttpClient.newBuilder()`, `Iterable` | `RestClient.builder()`, `CompositeCacheManager` | Nhiều thành phần gom thành 1 interface thống nhất |

Mô hình tư duy tổng thể vòng đời một bean trong Spring container — **Factory + Singleton + Proxy**:

```text
  1. BeanFactory đọc định nghĩa bean           (Factory)
  2. Khởi tạo instance + inject constructor
  3. BeanPostProcessor chạy chuỗi xử lý        (Decorator / Chain)
       -> có @Transactional? trả về PROXY      (Proxy CGLIB/JDK)
  4. Lưu vào container theo scope singleton    (1 instance/Context)
  5. Nơi khác inject -> nhận PROXY, không phải object gốc
```

## 2. View & Decorator trong JDK và đọc Stack Trace Proxy của Spring

### 2.1 View không phải bản sao bất biến (`unmodifiableList` vs `List.copyOf`)

Trong JDK, `Collections.unmodifiableList()`, `Map.keySet()` và `List.subList()` là **view** (lớp bọc nhìn thẳng vào dữ liệu gốc). View chỉ chặn thao tác ghi *đi qua view*, nhưng mọi thay đổi trên list gốc vẫn lập tức hiện ra trên view — thậm chí gây `ConcurrentModificationException` nếu thread khác sửa list gốc khi bạn đang duyệt view.

```java
List<OrderItem> items = new ArrayList<>(List.of(laptop));
List<OrderItem> view = Collections.unmodifiableList(items);
List<OrderItem> snapshot = List.copyOf(items); // Java 10+: bản chụp bất biến thật

items.add(mouse);
// view.size() == 2 (phản ánh list gốc!)
// snapshot.size() == 1 (an toàn để lưu vào hoá đơn)
```

Quy tắc thực dụng: trả view khi chỉ muốn caller đọc dữ liệu sống tạm thời; **luôn dùng `List.copyOf()` / `Map.copyOf()`** khi đối tượng khác cần giữ lại bản chụp dữ liệu.

### 2.2 Đọc Stack Trace Spring để nhìn thấy Proxy, Adapter và Chain

Khi gặp bug kiểu "`@Transactional` không mở transaction" hoặc "request bị 403 không rõ lý do", bạn không cần đoán mò — hãy đọc stack trace từ dưới lên, mỗi nhóm dòng là một pattern đang chạy:

```text
at vn.shopnow.OrderService.placeOrder(line:42)      <- code của bạn
at ..TransactionInterceptor.invoke(..)              <- Proxy @Tx
at ..CglibAopProxy$DynamicAdvisedInterceptor(..)    <- CGLIB Proxy
at vn.shopnow.OrderService$$SpringCGLIB$$0.place(..)<- class sinh
at vn.shopnow.OrderController.create(line:31)
at ..RequestMappingHandlerAdapter.invokeHandler(..) <- Adapter
at ..DispatcherServlet.doDispatch(..)               <- Front Ctrl
at ..FilterChainProxy.doFilter(..)                  <- Security Chain
at ..OncePerRequestFilter.doFilter(..)              <- Template
at ..ApplicationFilterChain.doFilter(..)            <- Servlet Chain
```

Mẹo debug ngay lập tức: nếu gọi `placeOrder()` mà trong stack trace **không có** `TransactionInterceptor` và `$$SpringCGLIB$$`, chắc chắn lời gọi đã bỏ qua proxy (tự gọi `this.placeOrder()` trong cùng class, hoặc method bị đánh `private`/`final`, xem [Spring AOP và proxy](spring-aop-proxy)).

Tương tự ở chiều gọi ra ngoài, `RestClient` trong Spring Boot 3 dùng Chain of Responsibility qua `ClientHttpRequestInterceptor`. Đăng ký bằng `RestClientCustomizer` giúp mọi client tạo từ builder của Spring tự động gắn `X-Correlation-Id` và log lỗi mà không sửa từng client:

```java
public class CorrelationInterceptor implements ClientHttpRequestInterceptor {
    @Override
    public ClientHttpResponse intercept(HttpRequest req, byte[] body,
                                        ClientHttpRequestExecution exec) throws IOException {
        String cid = Optional.ofNullable(MDC.get("traceId"))
            .orElseGet(() -> UUID.randomUUID().toString());
        req.getHeaders().set("X-Correlation-Id", cid);
        ClientHttpResponse res = exec.execute(req, body); // chuyển tiếp mắt xích kế
        if (res.getStatusCode().isError()) {
            log.warn("{} {} -> {} (cid={})", req.getMethod(), req.getURI(), res.getStatusCode(), cid);
        }
        return res;
    }
}

@Bean
RestClientCustomizer partnerDefaults() {
    return builder -> builder.requestInterceptor(new CorrelationInterceptor());
}
```

Lưu ý nhỏ nhưng hay dính: **đừng đọc `res.getBody()` trong interceptor** nếu không bọc response bằng bản có bộ đệm (`BufferingClientHttpRequestFactory`), vì stream body chỉ đọc được một lần duy nhất.

## 3. Template Method dạng callback: `JdbcTemplate`, `TransactionTemplate` và template của bạn

### 3.1 Vì sao Spring dùng Callback thay vì kế thừa cổ điển?

Template Method cổ điển bắt bạn tạo một lớp con cho mỗi câu SQL (`class FindPaidOrdersQuery extends JdbcQuery`) — dự án 200 câu query sẽ mọc ra 200 class gắn chặt vào lớp cha. Spring giữ trọn tinh thần **"khung cố định do framework lo, phần biến đổi do bạn viết"**, nhưng truyền phần biến đổi qua **callback** (`RowMapper`, `TransactionCallback`) — thực chất là kết hợp Template Method với Strategy:

1. **Composition + bean dùng chung:** `JdbcTemplate` và `TransactionTemplate` là bean thread-safe sau khi cấu hình, inject vào mọi repository/service.
2. **Không bùng nổ lớp con + gọn với lambda:** mỗi truy vấn chỉ là một lời gọi method truyền lambda.
3. **An toàn tài nguyên và dịch lỗi thống nhất:** khung nằm trong `try/finally` tự đóng `ResultSet`/`PreparedStatement`/trả connection và dịch `SQLException` thành cây `DataAccessException` (unchecked).

Một mẹo thực chiến với `TransactionTemplate`: khi một method vừa gọi API đối tác bên ngoài vừa ghi DB, dùng `@Transactional` trên cả method sẽ **giữ connection DB suốt thời gian chờ mạng**; hãy dùng `TransactionTemplate.execute(...)` để bó gọn transaction chỉ quanh vài dòng ghi DB, đồng thời tránh luôn bẫy self-invocation của `@Transactional`.

### 3.2 Áp dụng phong cách Spring: viết `ExternalCallTemplate` và Unit Test

Bất cứ khi nào codebase có đoạn khung lặp lại (mở timer, bắt lỗi mạng, dịch exception, đóng khoá phân tán), hãy viết một template callback thay vì lặp `try/catch/finally` ở 15 client:

```java
@Component
public class ExternalCallTemplate {
    private final MeterRegistry registry;

    public ExternalCallTemplate(MeterRegistry registry) {
        this.registry = registry;
    }

    public <T> T execute(String partner, String operation, Supplier<T> call) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return call.get();
        } catch (ResourceAccessException e) {
            outcome = "io_error";
            throw new PartnerUnavailableException(partner, operation, e);
        } finally {
            sample.stop(registry.timer("partner.call",
                "partner", partner, "operation", operation, "outcome", outcome));
        }
    }
}
```

Unit test kiểm chứng ngay template dịch lỗi đúng và ghi metric đầy đủ mà không cần dựng Spring context:

```java
@Test
void translatesNetworkErrorAndRecordsFailureMetric() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    ExternalCallTemplate template = new ExternalCallTemplate(registry);

    assertThatThrownBy(() -> template.execute("ghn", "quote", () -> {
        throw new ResourceAccessException("timeout");
    })).isInstanceOf(PartnerUnavailableException.class);

    Timer timer = registry.find("partner.call").tag("outcome", "io_error").timer();
    assertThat(timer).isNotNull();
    assertThat(timer.count()).isEqualTo(1);
}
```

## 4. Observer trong Spring: gỡ bẫy `@EventListener` đồng bộ

### 4.1 Mặc định của `ApplicationEventPublisher` gây rollback thế nào?

Trong Spring, `publishEvent()` đẩy sự kiện vào `SimpleApplicationEventMulticaster`. Nếu không cấu hình executor riêng, multicaster gọi tuần tự từng `@EventListener` (theo `@Order`) **ngay trong thread của request và trong cùng transaction** với bên phát:

```flow
title: @EventListener mặc định: lỗi gửi mail làm rollback đơn hàng
actors: placeOrder(), Multicaster, EmailListener, LoyaltyListener
placeOrder() -> placeOrder(): mở transaction, lưu đơn hàng
placeOrder() -> Multicaster: publishEvent(OrderPlaced)
Multicaster -> EmailListener: on(event) | Chạy ĐỒNG BỘ ngay trong thread và transaction hiện tại.
EmailListener -x Multicaster: MailException | Server SMTP lỗi.
Multicaster -x placeOrder(): MailException | Lỗi lan ngược về caller.
note LoyaltyListener: không bao giờ được chạy
placeOrder() -> placeOrder(): ROLLBACK | Đơn hàng bị huỷ oan chỉ vì lỗi gửi mail.
```

Ngoài rủi ro rollback, nếu `EmailListener` gọi SMTP mất 5 giây thì API đặt hàng cũng treo thêm 5 giây.

### 4.2 Tách đúng với `@TransactionalEventListener` + `@Async` và chọn mức đảm bảo

Với tác vụ phụ chấp nhận gửi chậm và không được làm hỏng đơn hàng (như email xác nhận), kết hợp `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` với `@Async` chạy trên một thread pool riêng có giới hạn hàng đợi:

```java
@Component
class OrderEmailListener {
    private final MailClient mailClient;

    OrderEmailListener(MailClient mailClient) {
        this.mailClient = mailClient;
    }

    @Async("notificationExecutor") // thread pool riêng, tránh tràn pool mặc định
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced event) {
        mailClient.sendConfirmation(event.orderId()); // lỗi không ảnh hưởng đơn đã commit
    }
}
```

Luồng sau khi sửa tách hẳn thời gian phản hồi và ranh giới lỗi của email khỏi giao dịch đặt hàng:

```flow
title: Sau khi sửa: @TransactionalEventListener(AFTER_COMMIT) + @Async
actors: placeOrder(), Multicaster, Executor, EmailListener
placeOrder() -> placeOrder(): mở transaction, lưu đơn hàng
placeOrder() -> Multicaster: publishEvent(OrderPlaced) | Giữ sự kiện chờ kết quả transaction.
placeOrder() -> placeOrder(): COMMIT | Đơn đã lưu chắc chắn trong DB.
Multicaster -> Executor: giao tác vụ sau commit | Trả 201 ngay cho khách, không chờ mail.
Executor -> EmailListener: on(event)
EmailListener -x Executor: MailException | Rơi vào AsyncUncaughtExceptionHandler, đơn vẫn nguyên vẹn.
```

Chọn đúng cơ chế dựa trên mức độ quan trọng của tác vụ phụ:

| Cơ chế | Thread | Transaction | Khi listener lỗi | Phù hợp cho |
|---|---|---|---|---|
| **Gọi trực tiếp** | Cùng thread | Cùng transaction | Rollback cùng việc chính | Việc bắt buộc thành công cùng đơn (trừ tồn kho) |
| **`@EventListener`** | Cùng thread | Cùng transaction | Lan về caller, có thể rollback | Ghi thêm dữ liệu phụ trong cùng DB/transaction (như ghi Outbox) |
| **`@TransactionalEventListener` + `@Async`** | Thread pool riêng | Ngoài transaction | Tới `AsyncUncaughtExceptionHandler` | Email, thông báo đẩy chấp nhận mất khi pod crash |
| **Transactional Outbox + Kafka** | Process riêng | Ghi outbox cùng transaction | Có retry, DLQ, không mất | Tích hợp sang service khác hoặc nghiệp vụ không được mất |

Nhớ rằng `ApplicationEvent` chỉ sống trong **RAM của một process**: nếu pod bị kill đúng khoảnh khắc sau commit trước khi executor chạy xong, sự kiện đó mất vĩnh viễn. Với tác vụ không được phép mất, luôn chuyển sang **Transactional Outbox** (xem thêm [@Transactional](spring-transactional)).

## 5. Strategy qua Spring DI: chọn thuật toán lúc runtime an toàn

### 5.1 Đừng dùng Bean Name làm key nghiệp vụ

Spring cho phép inject `Map<String, ShippingFeePolicy>`, nhưng key mặc định là **bean name** sinh từ tên class (`expressFeePolicy`). Đổi tên class khi refactor là vỡ map ngầm mà compiler không hề báo.

Cách làm chuẩn sản xuất trong Spring Boot 3 là để mỗi strategy tự khai báo **key nghiệp vụ bằng `enum`**, inject `List<ShippingFeePolicy>`, dựng `Map` bất biến bằng `toUnmodifiableMap` (bắt lỗi trùng key ngay lúc khởi động) và đối chiếu với `EnumSet.allOf(...)` (bắt lỗi thiếu bean ngay lúc khởi động):

```java
// SAU KHI REFACTOR: key nghiệp vụ bằng enum, fail-fast lúc startup
public interface ShippingFeePolicy {
    ShippingMethod method();
    long calculate(Cart cart);
}

@Service
public class ShippingFeeService {
    private final Map<ShippingMethod, ShippingFeePolicy> policies;

    public ShippingFeeService(List<ShippingFeePolicy> all) {
        this.policies = all.stream().collect(
            Collectors.toUnmodifiableMap(ShippingFeePolicy::method, p -> p));
        EnumSet<ShippingMethod> missing = EnumSet.allOf(ShippingMethod.class);
        missing.removeAll(policies.keySet());
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Thiếu ShippingFeePolicy cho: " + missing);
        }
    }

    public long feeFor(Cart cart, ShippingMethod method) {
        ShippingFeePolicy policy = policies.get(method);
        if (policy == null) {
            throw new UnsupportedShippingException(method); // hoặc fallback có chủ đích + log/metric
        }
        return policy.calculate(cart);
    }
}
```

Hai tình huống mở rộng hay gặp trong dự án lớn:

- **Chọn strategy theo tenant hoặc cấu hình:** ánh xạ `tenantId -> ShippingMethod` qua `@ConfigurationProperties` và **validate toàn bộ mapping lúc khởi động** (hoặc khi nạp lại cấu hình động: cấu hình sai thì giữ bản cũ, không ghi đè).
- **Xử lý key không tồn tại từ dữ liệu ngoài:** trả lỗi nghiệp vụ rõ ràng (HTTP 400); chỉ fallback sang `STANDARD` khi nghiệp vụ yêu cầu rõ ràng và **bắt buộc ghi log cảnh báo + tăng counter metric** để phát hiện cấu hình sai, tuyệt đối không fallback âm thầm.

### 5.2 Unit test nhanh không cần Spring + Context test bắt sót `@Component`

Bạn test logic của `ShippingFeeService` tức thì bằng cách truyền thẳng `List.of(...)` giả mà không tốn giây nào khởi động Spring context, cộng thêm một bài test nhỏ kiểm tra đủ bean khi chạy integration:

```java
class ShippingFeeServiceTest {
    @Test
    void failsFastAtStartupWhenAnyShippingMethodHasNoPolicy() {
        ShippingFeePolicy onlyStandard = stubPolicy(ShippingMethod.STANDARD, 30_000L);

        assertThatThrownBy(() -> new ShippingFeeService(List.of(onlyStandard)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("EXPRESS");
    }

    @Test
    void routesToMatchingPolicyWithoutSpringContext() {
        ShippingFeeService service = new ShippingFeeService(List.of(
            stubPolicy(ShippingMethod.STANDARD, 30_000L),
            stubPolicy(ShippingMethod.EXPRESS, 60_000L)));

        assertThat(service.feeFor(sampleCart(), ShippingMethod.EXPRESS)).isEqualTo(60_000L);
    }
}
```

## 6. Bẫy thường gặp và sự cố

### 6.1 Tưởng `Collections.unmodifiableList` / `subList` là bản sao bất biến

- **Triệu chứng:** Entity hoặc hoá đơn lưu kết quả từ `unmodifiableList()` bỗng thay đổi số lượng phần tử khi object nguồn bị chỉnh sửa, hoặc ném `ConcurrentModificationException`.
- **Nguyên nhân:** Các method trên trả về **view** bọc tham chiếu tới collection gốc, không tạo bản sao mới.
- **Cách phát hiện:** Rà các field hoặc DTO giữ trực tiếp giá trị trả về của `Collections.unmodifiable*` hay `subList()`.
- **Cách sửa:** Dùng `List.copyOf()`, `Set.copyOf()`, `Map.copyOf()` (Java 10+) khi cần bản chụp bất biến độc lập.

### 6.2 Giả định `@EventListener` tự chạy bất đồng bộ

- **Triệu chứng:** API đặt hàng tăng đột biến độ trễ hoặc trả 500 kèm rollback đơn hàng khi dịch vụ gửi mail/loyalty bên ngoài gặp sự cố.
- **Nguyên nhân:** `SimpleApplicationEventMulticaster` gọi listener đồng bộ trong cùng thread và cùng transaction với `publishEvent()`.
- **Cách phát hiện:** Stack trace lỗi đặt hàng đi qua `SimpleApplicationEventMulticaster.invokeListener`; distributed trace cho thấy span gửi mail nằm lồng bên trong transaction đặt hàng.
- **Cách sửa:** Chuyển sang `@TransactionalEventListener(AFTER_COMMIT)` + `@Async("namedExecutor")` cho tác vụ phụ chấp nhận mất; dùng Outbox cho tác vụ bắt buộc không được mất.

### 6.3 Listener `@Async` trả về `void` nuốt exception âm thầm

- **Triệu chứng:** Khách khiếu nại không nhận được email xác nhận suốt nhiều ngày, nhưng dashboard lỗi HTTP vẫn bằng 0 và không có alert nào nổ.
- **Nguyên nhân:** Ngoại lệ ném ra trong method `@Async` kiểu trả về `void` không quay về caller; mặc định Spring chỉ ghi một dòng log ở `SimpleAsyncUncaughtExceptionHandler`.
- **Cách phát hiện:** Đối chiếu số đơn hàng thành công với số email gửi ra; kiểm tra xem project có bean cài đặt `AsyncConfigurer` / `AsyncUncaughtExceptionHandler` chưa.
- **Cách sửa:** Cài `AsyncUncaughtExceptionHandler` tuỳ biến để tăng counter metric và bắn alert; nếu dùng `@TransactionalEventListener(AFTER_COMMIT)` có ghi DB thì phải gắn thêm `@Transactional(propagation = Propagation.REQUIRES_NEW)`.

### 6.4 Dùng bean name làm key Strategy và quên bẫy self-invocation của Proxy

- **Triệu chứng:** Refactor đổi tên class làm API chọn strategy nổ `NullPointerException` trên production; hoặc method gắn `@Transactional` / `@Async` chạy như không có annotation.
- **Nguyên nhân:** `Map<String, T>` gắn key với tên class; lời gọi nội bộ `this.method()` bỏ qua lớp CGLIB/JDK proxy mà Spring tạo ở `BeanPostProcessor`.
- **Cách phát hiện:** Rà constructor inject `Map<String, SomeInterface>`; xem stack trace xem có `$$SpringCGLIB$$` không.
- **Cách sửa:** Dùng enum nghiệp vụ + inject `List<T>` kiểm tra đủ/trùng lúc startup; tách method có annotation proxy sang bean riêng (hoặc dùng `TransactionTemplate`).

:::pitfall Nhầm bean scope `singleton` của Spring với Singleton toàn JVM
Bean `singleton` của Spring là **một instance cho mỗi `ApplicationContext`**, không phải mỗi JVM hay mỗi cluster. Quan trọng hơn: vì mọi thread HTTP dùng chung đúng 1 instance bean, bất kỳ field mutable nào chứa dữ liệu theo request bên trong `@Service`/`@Component` đều là nguồn race condition cực kỳ nguy hiểm dưới tải.
:::

## 7. Trade-off và khi nào không dùng

Bảng chọn nhanh giữa việc tận dụng cơ chế sẵn có của Spring/JDK với việc tự cài pattern:

| Nhu cầu thiết kế | Dùng sẵn của Spring / JDK | Chỉ tự viết khi |
|---|---|---|
| **Instance dùng chung** | Bean scope `singleton` | Viết thư viện thuần Java không phụ thuộc Spring |
| **Chọn thuật toán lúc chạy** | Inject `List<T>` + `Map<Enum, T>` | Cần cơ chế plugin động hoặc luật chọn phức tạp theo nhiều chiều |
| **Transaction, cache, bảo mật** | `@Transactional`, `TransactionTemplate`, `@Cacheable`, `@PreAuthorize` | Không nên tự viết lại hạ tầng này |
| **Khung lặp lại (metric, retry, đóng tài nguyên)** | `JdbcTemplate`, `TransactionTemplate`, Resilience4j | Khung nghiệp vụ đặc thù (như `ExternalCallTemplate`) |
| **Tách tác vụ phụ trong 1 service** | `ApplicationEventPublisher` + `@TransactionalEventListener` | Không cần tự viết event bus trong RAM |

Khi phân vân giữa sự kiện nội bộ của Spring với Message Broker:

| Tiêu chí | `ApplicationEvent` (Spring) | Message Broker (Kafka / RabbitMQ + Outbox) |
|---|---|---|
| **Phạm vi** | Trong một JVM process | Giữa nhiều service / nhiều instance |
| **Độ bền** | Mất ngay nếu process tắt | Lưu bền trên đĩa, retry và replay được |
| **Mặc định** | Đồng bộ, cùng thread và transaction | Bất đồng bộ, tách hẳn transaction |
| **Khi nào chọn** | Tách module trong monolith, việc phụ chấp nhận mất | Tích hợp liên service, việc không được phép mất |

Cây quyết định nhanh khi tận dụng pattern trong Spring Boot:

```text
Tác vụ phụ BẮT BUỘC thành công cùng việc chính (trừ tồn kho)?
  -> Gọi trực tiếp trong cùng @Transactional, KHÔNG dùng event

Tác vụ phụ không được mất (đẩy sang kho hoặc service khác)?
  -> Transactional Outbox + Kafka/RabbitMQ

Tác vụ phụ trong monolith, chấp nhận mất khi pod crash (email)?
  -> @TransactionalEventListener(AFTER_COMMIT) + @Async("pool")

Cần khung xử lý lặp lại có mở/đóng tài nguyên hoặc dịch lỗi?
  -> Template Method dạng callback (TransactionTemplate, tự viết)

Cần chọn 1 trong N implementation lúc runtime?
  -> Inject List<T> + enum key + kiểm tra đủ/trùng lúc khởi động
```

## 8. Checklist khi Review PR

Dùng 5 câu kiểm tra này khi review bất kỳ PR Spring Boot nào:

- **Có chỗ nào lưu kết quả `Collections.unmodifiableList` / `subList` vào entity hoặc cache không?** Yêu cầu đổi sang `List.copyOf()` để tránh rò rỉ tham chiếu mutable.
- **Có `@EventListener` nào đang gọi HTTP, gửi email hoặc làm việc chậm không?** Nếu có, kiểm tra nó có nằm trong `@Transactional` không và chuyển sang `@TransactionalEventListener(AFTER_COMMIT)` + `@Async` (kèm tên executor cụ thể, không dùng pool mặc định).
- **Method `@Async` có xử lý lỗi tập trung chưa?** Xác nhận đã cấu hình `AsyncUncaughtExceptionHandler` có metric/alert thay vì để lỗi chìm trong log.
- **Có constructor nào inject `Map<String, MyStrategy>` dựa theo bean name không?** Yêu cầu chuyển sang `List<MyStrategy>` với enum key nghiệp vụ và validate đủ/trùng lúc khởi động.
- **Có lời gọi `this.someAnnotatedMethod()` trong cùng class không?** Nhắc ngay về bẫy proxy AOP của Spring (`@Transactional`, `@Cacheable`, `@Async` sẽ không chạy).

## 9. Góc phỏng vấn

Phỏng vấn Middle/Senior Java rất hay dùng các câu hỏi về pattern trong JDK/Spring để phân biệt người chỉ đọc thuộc lòng danh sách với người thật sự hiểu cơ chế bên dưới để debug production.

:::interview "Kể các design pattern bạn thường thấy trong JDK và Spring, kèm hệ quả thực tế của từng cái."
**Trả lời mẫu:**
Trình bày theo nhóm, mỗi ví dụ gắn chặt với **một hệ quả kỹ thuật**:
- **Creational:** `List.of()` / `Integer.valueOf()` là static factory (và Flyweight cache `-128..127` nên không so `Integer` bằng `==`); `HttpClient.newBuilder()` và `RestClient.builder()` là Builder; Spring `BeanFactory` / `FactoryBean` là Factory quản lý bean scope `singleton` (một instance mỗi `ApplicationContext`, phải stateless vì dùng chung nhiều thread).
- **Structural:** `BufferedInputStream` là Decorator (đóng lớp ngoài đóng cả chuỗi); `Collections.unmodifiableList` là View (không phải bản chụp như `List.copyOf`); `InputStreamReader` và Spring MVC `HandlerAdapter` là Adapter; Spring AOP (`@Transactional`, `@Cacheable`) là Proxy (sinh qua `BeanPostProcessor`, bỏ qua nếu self-invocation hoặc method `final`).
- **Behavioral:** `Comparator` và Spring DI `List<T>` là Strategy; `JdbcTemplate` / `TransactionTemplate` là Template Method dạng callback; `ApplicationEventPublisher` là Observer (mặc định đồng bộ); `SecurityFilterChain` và `ClientHttpRequestInterceptor` là Chain of Responsibility.

**Follow-up hay gặp:**
- *"Spring tạo Proxy cho bean ở giai đoạn nào của vòng đời bean?"* → Trong `BeanPostProcessor` (cụ thể là `postProcessAfterInitialization`, hoặc `getEarlyBeanReference` khi xử lý circular reference) sau khi bean đã được khởi tạo và inject xong phụ thuộc.
- *"`Collections.unmodifiableList` khác `List.copyOf` thế nào, và vì sao `java.util.Observer` bị deprecated?"* → `unmodifiableList` chỉ tạo view chặn sửa qua view nhưng vẫn phản ánh mọi thay đổi trên list gốc; `List.copyOf` tạo bản chụp bất biến độc lập (và không chứa `null`). `java.util.Observer`/`Observable` bị deprecated từ Java 9 vì `Observable` là class (chiếm mất quyền kế thừa đơn), không thread-safe toàn diện và không hỗ trợ generic payload giàu thông tin.

**Bị trừ điểm:** chỉ đọc tên pattern như thuộc bài mà không giải thích cơ chế; gọi `Collections.unmodifiableList` là bản sao bất biến.
:::

:::interview "Observer trong Spring (`ApplicationEvent`) chạy đồng bộ hay bất đồng bộ? Listener lỗi thì ảnh hưởng bên phát thế nào?"
**Trả lời mẫu:**
Mặc định `ApplicationEventPublisher` chạy **đồng bộ** qua `SimpleApplicationEventMulticaster`: listener chạy tuần tự trong **cùng thread** và **cùng transaction** với bên phát. Do đó listener chậm làm chậm API chính, còn listener ném exception sẽ lan ngược về caller và có thể làm rollback toàn bộ transaction đặt hàng.

Để tách biệt: dùng `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` để chỉ chạy sau khi transaction gốc đã commit thành công, và kết hợp `@Async("customExecutor")` để đẩy sang thread pool riêng. Tuy nhiên event của Spring chỉ nằm trong RAM của một process nên sẽ mất nếu pod tắt đột ngột; với nghiệp vụ không được phép mất phải dùng **Transactional Outbox** + message broker.

**Follow-up hay gặp:**
- *"Lỗi ném ra trong `@Async` listener đi đâu? Làm sao không bỏ sót lỗi?"* → Nếu method trả `void`, exception không về caller mà đi tới `AsyncUncaughtExceptionHandler` (mặc định chỉ log). Trên production cần tự cài `AsyncUncaughtExceptionHandler` để ghi metric, bắn alert, và lưu trạng thái xử lý cho các việc cần chạy lại.
- *"Nếu `@TransactionalEventListener(AFTER_COMMIT)` cần ghi vào database thì có bẫy gì?"* → Lúc pha `AFTER_COMMIT` chạy, transaction gốc đã đóng; nếu không gắn thêm `@Transactional(propagation = Propagation.REQUIRES_NEW)` thì lệnh ghi DB có thể không được commit.

**Bị trừ điểm:** khẳng định event Spring mặc định chạy bất đồng bộ; đưa nghiệp vụ bắt buộc thành công cùng đơn hàng (như trừ tồn kho) vào listener.
:::

:::interview "Vì sao `JdbcTemplate`/`TransactionTemplate` dùng callback thay vì kế thừa cổ điển? Và làm sao chọn Strategy lúc runtime an toàn trong Spring?"
**Trả lời mẫu:**
**Về Template callback:** thay vì bắt tạo hàng trăm lớp con cho mỗi câu SQL như Template Method cổ điển, Spring giữ khung cố định (lấy connection, bind tham số, dịch `SQLException` sang `DataAccessException`, đóng tài nguyên trong `finally`) và nhận phần thay đổi qua callback (`RowMapper`, `TransactionCallback`). Cách này dùng composition nên template là bean thread-safe inject được khắp nơi, gọn gàng với lambda và không bùng nổ lớp con.

**Về chọn Strategy trong Spring:** tuyệt đối không dùng `Map<String, Strategy>` theo bean name vì phụ thuộc tên class. Hãy cho mỗi strategy trả về một **enum key nghiệp vụ**, inject `List<Strategy>`, gom bằng `Collectors.toUnmodifiableMap` (bắt trùng key lúc startup) và kiểm tra đủ mọi giá trị enum bằng `EnumSet.allOf` (bắt thiếu bean lúc startup). Key ngoài không hợp lệ thì ném exception 400 rõ ràng hoặc fallback có chủ đích kèm log và metric.

**Follow-up hay gặp:**
- *"`TransactionTemplate` hợp hơn `@Transactional` trong tình huống nào?"* → Khi muốn giới hạn phạm vi transaction thật hẹp (ví dụ tránh giữ connection DB trong lúc gọi HTTP đối tác bên ngoài) hoặc khi gọi trong cùng class để tránh bẫy self-invocation của proxy.
- *"Nếu mỗi tenant cần một Strategy cấu hình API key riêng thì tạo bean và chọn thế nào?"* → Cấu hình danh sách tenant qua `@ConfigurationProperties`, khởi tạo map `tenantId -> Strategy` (hoặc nhà máy tạo client theo cấu hình tenant có cache) lúc startup và validate đủ key cấu hình trước khi nhận traffic.

**Bị trừ điểm:** nói `JdbcTemplate` không liên quan tới Template Method; dùng bean name làm key nghiệp vụ và để lỗi thiếu strategy chỉ lộ khi khách gọi trên production.
:::

## Key takeaways

- Nhận ra pattern đứng sau API JDK/Spring giúp đoán đúng cam kết và bẫy: `unmodifiableList` là view sống, muốn bản chụp bất biến phải dùng `List.copyOf`.
- Spring kết hợp Factory, Singleton (mỗi `ApplicationContext`) và Proxy; nhìn stack trace tìm `$$SpringCGLIB$$` khi debug annotation không chạy.
- `JdbcTemplate` và `TransactionTemplate` là Template Method dạng callback — tận dụng phong cách này cho các khung lặp lại như `ExternalCallTemplate`.
- `ApplicationEvent` mặc định đồng bộ, cùng thread/transaction và mất khi pod tắt; tách việc phụ bằng `@TransactionalEventListener` + `@Async` hoặc Outbox.
- Chọn Strategy trong Spring bằng `List<T>` và enum key nghiệp vụ, kiểm tra đủ và không trùng ngay trong constructor lúc khởi động thay vì dùng bean name.
