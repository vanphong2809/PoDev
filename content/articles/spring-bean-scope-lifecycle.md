---
id: art-spring-bean-scope-lifecycle
slug: spring-bean-scope-lifecycle
title: "Bean scope và vòng đời bean: singleton, prototype, @PostConstruct và thread-safety"
summary: "Cơ chế bean scope và vòng đời 8 bước trong Spring Boot 3: vì sao singleton không tự thread-safe, bẫy prototype bị đóng băng, lý do @Transactional vô hiệu trong @PostConstruct, @RequestScope và graceful shutdown K8s."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 18
tags: [spring, bean-scope, singleton, prototype, lifecycle, postconstruct, thread-safety]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-04, q-spring-05]
relatedArticles: [spring-ioc-di, spring-aop-proxy, spring-application-context-internals, spring-cache-abstraction]
---

Mọi `@Service` trong Spring mặc định là **singleton** — nghĩa là hàng trăm thread HTTP đang gọi song song vào đúng một instance duy nhất. Chỉ cần một field không `final` giữ dữ liệu tạm của request, bug trộn dữ liệu giữa khách hàng sẽ nổ dưới tải cao mà không một unit test đơn luồng nào bắt được. Hiểu rõ **scope** (có bao nhiêu instance và sống bao lâu) cùng **vòng đời bean** (chính xác thời điểm proxy được tạo ra) giúp bạn tránh cả lỗi thread-safety, lỗi prototype bị đóng băng lẫn bẫy `@Transactional` không chạy trong `@PostConstruct`.

*(Đã nắm định nghĩa singleton/prototype? Bạn có thể nhảy thẳng tới Mục 2–3 để xem thứ tự 8 bước vòng đời qua `BeanPostProcessor`, cách lấy prototype đúng bằng `ObjectProvider`, `@RequestScope` và cấu hình graceful shutdown trên Kubernetes.)*

## 1. Tổng quan: bài toán và bản chất của bean scope và vòng đời

### 1.1 Vấn đề thực tế trên production

Order service của **ShopNow** từng gặp liên tiếp ba sự cố khó hiểu — tất cả đều xanh rờn khi test một luồng trên máy dev nhưng vỡ ngay trên môi trường thật:

- **Khách A thanh toán nhầm giỏ hàng của khách B:** `CheckoutService` lưu giỏ hàng vào field `private Cart currentCart`. Khi có hơn 50 request/giây (số liệu minh hoạ), hai thread ghi đè cùng một field trên heap và trừ sai tiền khách hàng.
- **Báo cáo hôm sau dính dữ liệu hôm trước:** `ReportBuilder` được gắn `@Scope("prototype")` với kỳ vọng mỗi lần chạy tạo bản mới, nhưng vì bị tiêm thẳng vào `ReportService` (singleton), danh sách dòng báo cáo cứ phình mãi qua từng ngày.
- **Dữ liệu warm-up không bao giờ lưu xuống DB:** method nạp dữ liệu ban đầu đặt `@Transactional` nhưng được gọi từ `@PostConstruct`; không có ngoại lệ nào nổ ra, chỉ có database hoàn toàn trống vì transaction chưa từng được mở.

### 1.2 Bean scope và vòng đời là gì, đứng ở đâu trong hệ thống

**Bean scope** quyết định container tạo bao nhiêu instance cho một định nghĩa bean và giữ chúng sống trong bao lâu. **Vòng đời bean (bean lifecycle)** là trình tự cố định container chạy từ lúc gọi constructor, tiêm phụ thuộc, chạy **init callback** (`@PostConstruct`), bọc proxy AOP cho tới khi gọi **destroy callback** (`@PreDestroy`) lúc tắt ứng dụng.

```text
 singleton:  Thread A -+
             Thread B -+--> [ CheckoutService #1 ]  (1 bản dùng chung)
             Thread C -+

 prototype:  getObject() -> [ReportBuilder #1]
             getObject() -> [ReportBuilder #2]

 request:    HTTP Req 1  -> [RequestContext #1]
             HTTP Req 2  -> [RequestContext #2]
```

Trong thực tế, mỗi cơ chế phục vụ đúng một nhóm nhu cầu:

- **`singleton` (mặc định):** mọi `@Service`, `@Repository`, HTTP client, cấu hình — **stateless** (không giữ trạng thái thay đổi theo request) để tạo một lần, ít tốn bộ nhớ và tái sử dụng nhanh.
- **`prototype`:** object **stateful** dùng một lần rồi bỏ nhưng vẫn cần Spring tiêm phụ thuộc (ví dụ `ReportBuilder` có cần `TaxFormatter`).
- **`request` / `session`:** ngữ cảnh gắn với một HTTP request hoặc session (như `tenantId`, cửa hàng đang thao tác) khi truyền qua hàng chục tầng method quá rườm rà.
- **Lifecycle callback:** mở/đóng tài nguyên, xả buffer khi tắt pod êm trên Kubernetes, hoặc warm-up cache đúng thời điểm.

## 2. Kiến trúc và cơ chế hoạt động

Để không bao giờ đoán mò hành vi của bean, bảng dưới tổng hợp đủ 6 scope có sẵn cùng các mốc mặc định quan trọng trong Spring Boot 3.x:

| Scope / Tham số | Quy mô instance / Mặc định | Bị huỷ khi nào | Điểm cần chú ý |
|---|---|---|---|
| `singleton` | **Mặc định** — 1 instance / `ApplicationContext` | Context đóng | Dùng chung mọi thread, bắt buộc stateless hoặc thread-safe |
| `prototype` | Instance mới mỗi lần hỏi container | **Không bao giờ** (container không theo dõi) | Tự đóng tài nguyên; tiêm thẳng vào singleton sẽ bị đóng băng |
| `request` | 1 instance / HTTP request (web only) | HTTP request kết thúc | Cần **scoped proxy** khi tiêm vào singleton |
| `session` | 1 instance / HTTP session (web only) | Session hết hạn | Tránh dùng nếu chạy nhiều pod mà không có session tập trung |
| `application` | 1 instance / `ServletContext` | Ứng dụng web dừng | Gần giống singleton nhưng chia sẻ cấp ServletContext |
| `websocket` | 1 instance / phiên WebSocket | Phiên đóng | Dùng kèm Spring WebSocket / STOMP |
| `spring.main.lazy-initialization` | `false` | — | Bật `true` giảm thời gian startup nhưng đẩy lỗi cấu hình sang request đầu |
| `server.shutdown` | `graceful` (mặc định từ Boot 3.4) | — | Chờ request đang chạy tối đa `timeout-per-shutdown-phase` (mặc định `30s`) |

### 2.1 Vòng đời 8 bước của bean và vị trí proxy ra đời

Khi `ApplicationContext` khởi tạo một bean singleton (xem sâu hơn ở [Bên trong ApplicationContext](spring-application-context-internals)), container luôn đi theo đúng 8 bước:

1. **Instantiate:** gọi constructor (constructor injection diễn ra ngay tại đây).
2. **Populate:** tiêm các phụ thuộc còn lại qua setter, field `@Autowired`, `@Value`.
3. **Aware callbacks:** gọi `BeanNameAware`, `ApplicationContextAware` nếu bean implement.
4. **`BeanPostProcessor.postProcessBeforeInitialization`:** các bộ xử lý tiền khởi tạo chạy (`@PostConstruct` được kích hoạt ngay ở giao đoạn này bởi `CommonAnnotationBeanPostProcessor`).
5. **Init callbacks:** chạy theo thứ tự `@PostConstruct` → `InitializingBean.afterPropertiesSet()` → `initMethod` trong `@Bean`.
6. **`BeanPostProcessor.postProcessAfterInitialization`:** đây là bước Spring **bọc bean bằng proxy** cho `@Transactional`, `@Async`, `@Cacheable` và AOP.
7. **Sẵn sàng (Ready):** bean (hoặc proxy của nó) được lưu vào singleton cache và tiêm cho các bean khác.
8. **Shutdown:** khi context đóng, chạy theo thứ tự `@PreDestroy` → `DisposableBean.destroy()` → `destroyMethod` (ngược thứ tự phụ thuộc: bean phụ thuộc bị huỷ **trước** để trong `@PreDestroy` của `OrderService` vẫn còn dùng được `DataSource`).

Sơ đồ dưới đây cho thấy rõ vì sao gọi method `@Transactional` bên trong `@PostConstruct` bị vô hiệu:

```flow
title: Vòng đời bean qua BeanPostProcessor: vì sao @PostConstruct chưa có proxy
actors: Container, ProductCatalog (gốc), BeanPostProcessor, ProductCatalog (Proxy)
Container -> ProductCatalog (gốc): 1. new ProductCatalog(repo) | Tiêm phụ thuộc qua constructor.
Container -> BeanPostProcessor: 2. postProcessBeforeInitialization
BeanPostProcessor -> ProductCatalog (gốc): 3. gọi @PostConstruct init() | Proxy CHƯA tồn tại!
ProductCatalog (gốc) -x ProductCatalog (gốc): this.loadTransactional() | Gọi thẳng bean gốc -> không mở transaction.
Container -> BeanPostProcessor: 4. postProcessAfterInitialization | AutoProxyCreator kiểm tra @Transactional.
BeanPostProcessor --> ProductCatalog (Proxy): 5. tạo proxy bọc ProductCatalog (gốc)
Container -> Container: 6. lưu Proxy vào singleton cache | Mọi bean khác đều nhận Proxy.
note Container: Khi tắt app (SIGTERM): chạy @PreDestroy -> destroy() -> destroyMethod
```

Với bean **`prototype`**, container vẫn chạy đủ bước 1–7 mỗi lần được hỏi, nhưng **dừng lại và buông tay** — bước 8 (`@PreDestroy`) không bao giờ được container gọi vì container không lưu tham chiếu tới hàng nghìn bản prototype đã tạo.

### 2.2 Vì sao bean singleton không tự thread-safe

Tomcat cấp mỗi HTTP request một thread riêng, nhưng tất cả thread đó cùng gọi vào đúng **một** instance `CheckoutService` nằm trên heap (xem [Thread cơ bản](java-thread-basics)). Biến cục bộ và tham số method nằm trên **stack riêng** của từng thread nên an toàn tuyệt đối; ngược lại, mọi field có thể ghi của bean singleton đều bị đua tranh (race condition).

```flow
title: Race condition trên bean singleton giữ field mutable currentCart
actors: Thread A (khách An), CheckoutService #1, Thread B (khách Bình)
Thread A (khách An) -> CheckoutService #1: checkout(cartAn)
CheckoutService #1 -> CheckoutService #1: this.currentCart = cartAn | Field trên heap đổi thành cartAn.
Thread B (khách Bình) -> CheckoutService #1: checkout(cartBinh)
CheckoutService #1 -> CheckoutService #1: this.currentCart = cartBinh | Ghi đè mất cartAn của Thread A!
Thread A (khách An) -> CheckoutService #1: payment.charge(this.currentCart) | Đọc nhầm cartBinh!
CheckoutService #1 -x Thread A (khách An): Trừ tiền khách An theo giỏ hàng của khách Bình
note CheckoutService #1: Quy tắc: field của singleton chỉ chứa dependency final hoặc cấu trúc thread-safe
```

Hãy giữ câu hỏi kiểm tra trong đầu với mọi field của `@Service`: *"Nếu hai request chạy đồng thời, chúng có cùng đọc và ghi field này không?"* Nếu có, đừng chỉ dè chừng field dữ liệu nghiệp vụ mà hãy soi cả các helper object không thread-safe như `SimpleDateFormat` hay `StringBuilder`.

### 2.3 Prototype trong singleton và cơ chế Scoped Proxy của `@RequestScope`

- **Prototype trong singleton:** khi `ReportService` (singleton) khai báo constructor `ReportService(ReportBuilder builder)`, container chỉ hỏi lấy `ReportBuilder` **đúng một lần** lúc khởi tạo `ReportService`. Từ đó về sau `ReportService` giữ nguyên một bản duy nhất. Prototype có nghĩa là *"mỗi lần container được hỏi sẽ tạo bản mới"*, nên bạn phải tiêm `ObjectProvider<ReportBuilder>` (hoặc dùng `@Lookup`) để hỏi lại container mỗi lần chạy.
- **Scoped proxy cho `@RequestScope` / `@SessionScope`:** lúc khởi động ứng dụng chưa hề có HTTP request nào. Khi bạn dùng `@RequestScope` (tương đương `@Scope(value = "request", proxyMode = ScopedProxyMode.TARGET_CLASS)`), Spring tiêm vào singleton một **scoped proxy** (CGLIB hoặc JDK proxy). Mỗi khi request tới, `DispatcherServlet` gắn request vào `ThreadLocal` qua `RequestContextHolder`; lời gọi vào scoped proxy sẽ tra đúng bean của thread hiện tại (chưa có thì tạo mới và huỷ kèm `@PreDestroy` khi request kết thúc).

Điểm chết người của scoped proxy: nó phụ thuộc hoàn toàn vào `ThreadLocal` của thread xử lý HTTP request. Nếu truyền bean `@RequestScope` sang `@Async`, `CompletableFuture.supplyAsync` hay `@Scheduled`, bạn sẽ nhận ngay `IllegalStateException: No thread-bound request found`.

### 2.4 Tắt ứng dụng theo pha (`SmartLifecycle`) và tín hiệu JVM

Spring Boot đăng ký một JVM shutdown hook. Khi nhận **`SIGTERM`** (tín hiệu chuẩn Kubernetes gửi khi rolling deploy), container chạy tắt theo pha thông qua `SmartLifecycle`:

1. Web server (Tomcat) ngừng nhận request mới và chờ các request đang dở chạy xong (tối đa `spring.lifecycle.timeout-per-shutdown-phase`, mặc định 30 giây).
2. Listener của Kafka/RabbitMQ dừng nhận message mới và xử lý nốt lô đang chạy.
3. Cuối cùng mới chạy bước 8 (`@PreDestroy`) theo thứ tự ngược phụ thuộc.

Nếu pod bị `SIGKILL` (`kill -9`) hoặc `OOMKilled`, JVM chết ngay lập tức và không có `@PreDestroy` nào kịp chạy.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Biến singleton stateful thành stateless (Before → After)

Phiên bản lỗi lưu giỏ hàng vào field:

```java
// TRƯỚC KHI SỬA: lưu dữ liệu request vào field của bean singleton
@Service
public class CheckoutService {
    private final PaymentClient payment;
    private Cart currentCart; // NGUY HIỂM: mọi thread ghi đè lên cùng một ô nhớ

    public CheckoutService(PaymentClient payment) {
        this.payment = payment;
    }

    public Receipt checkout(Cart cart) {
        this.currentCart = cart;
        validateCurrentCart();
        return payment.charge(this.currentCart);
    }
}
```

Phiên bản an toàn đa luồng chỉ giữ dependency `final` và đẩy toàn bộ dữ liệu request qua tham số (nằm trên thread stack):

```java
// SAU KHI SỬA: stateless hoàn toàn, an toàn với mọi số lượng thread đồng thời
@Service
public class CheckoutService {
    private final PaymentClient payment;

    public CheckoutService(PaymentClient payment) {
        this.payment = payment;
    }

    public Receipt checkout(Cart cart) {
        validate(cart);
        return payment.charge(cart);
    }
}
```

Nếu một singleton thực sự cần trạng thái chia sẻ (ví dụ bộ đếm hoặc local cache), hãy dùng kiểu thread-safe như `AtomicLong`, `ConcurrentHashMap`, Caffeine, hoặc `DateTimeFormatter` (bất biến, thay cho `SimpleDateFormat`).

### 3.2 Lấy bản prototype mới mỗi lần bằng `ObjectProvider`

`ReportService` nhận `ObjectProvider<ReportBuilder>` thay vì tiêm trực tiếp `ReportBuilder`:

```java
@Component
@Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
public class ReportBuilder {
    private final List<String> lines = new ArrayList<>();

    public ReportBuilder add(String line) {
        lines.add(line);
        return this;
    }

    public Report build() {
        return new Report(List.copyOf(lines));
    }
}

@Service
public class ReportService {
    private final ObjectProvider<ReportBuilder> builders;

    public ReportService(ObjectProvider<ReportBuilder> builders) {
        this.builders = builders;
    }

    public Report daily(List<Order> orders) {
        ReportBuilder builder = builders.getObject(); // hỏi container -> instance mới tinh
        orders.forEach(o -> builder.add(o.id() + "," + o.total()));
        return builder.build();
    }
}
```

Đừng quên kiểm tra lại: nếu `ReportBuilder` không cần Spring tiêm thêm dependency nào, cứ viết thẳng `new ReportBuilder()` trong `daily()` sẽ đơn giản, nhanh và dễ đọc hơn nhiều.

### 3.3 Warm-up cache ở `ApplicationReadyEvent` thay vì `@PostConstruct`

Đặt logic cần proxy/transaction hoặc gọi DB nặng vào `@EventListener(ApplicationReadyEvent.class)` — thời điểm mọi bean và proxy đã hoàn tất khởi tạo:

```java
@Component
public class ProductCatalog {
    private static final Logger log = LoggerFactory.getLogger(ProductCatalog.class);
    private final ProductRepository repo;
    private volatile Map<String, Product> cache = Map.of();

    public ProductCatalog(ProductRepository repo) {
        this.repo = repo;
    }

    @PostConstruct
    void init() {
        log.info("ProductCatalog đã tiêm đủ dependency (chưa có proxy)");
    }

    @EventListener(ApplicationReadyEvent.class)
    public void warmUp() {
        cache = repo.findAllActive().stream()
                .collect(Collectors.toUnmodifiableMap(Product::sku, p -> p));
    }

    @PreDestroy
    public void shutdown() {
        log.info("Đóng ProductCatalog với {} sản phẩm trong cache", cache.size());
    }
}
```

Field `cache` dùng `volatile` kết hợp `Map` bất biến (`toUnmodifiableMap`): mọi thread đọc đồng thời chỉ thấy map cũ hoặc map mới hoàn chỉnh, không bao giờ đọc phải map đang nạp dở.

### 3.4 Bean `@RequestScope` và kiểm thử scope bằng `ApplicationContextRunner`

`@RequestScope` đã kèm sẵn `proxyMode = TARGET_CLASS`, cho phép tiêm thẳng vào bean singleton như `AuditService`:

```java
@Component
@RequestScope
public class RequestContext {
    private String requestId;
    private Long storeId;

    // getter/setter được OncePerRequestFilter gán ở đầu request
}

@Service
public class AuditService {
    private final RequestContext ctx; // thực chất là scoped proxy CGLIB

    public AuditService(RequestContext ctx) {
        this.ctx = ctx;
    }

    public void record(String action) {
        log.info("[{}] store={} action={}", ctx.getRequestId(), ctx.getStoreId(), action);
    }
}
```

Trước khi gọi sang method `@Async`, bạn phải chép `ctx.getStoreId()` ra biến cục bộ rồi truyền qua tham số. Lưu ý thêm: Spring Security đã giữ thông tin người dùng trong `SecurityContextHolder`, còn `requestId` nên đặt ở MDC / Micrometer Tracing — chỉ dùng `@RequestScope` cho ngữ cảnh nghiệp vụ riêng (như cửa hàng đang chọn của nhà bán).

Đoạn test dưới đây xác nhận `ObjectProvider` thật sự trả về hai instance `ReportBuilder` tách biệt (chạy trong vài chục mili giây):

```java
class ScopeBehaviorTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ReportBuilder.class, ReportService.class);

    @Test
    void prototypeViaObjectProviderReturnsDistinctInstances() {
        runner.run(ctx -> {
            ObjectProvider<ReportBuilder> provider = ctx.getBeanProvider(ReportBuilder.class);
            ReportBuilder first = provider.getObject();
            ReportBuilder second = provider.getObject();

            assertThat(first).isNotSameAs(second);
        });
    }
}
```

### 3.5 Cấu hình Graceful Shutdown đồng bộ giữa Spring Boot và Kubernetes

Để không rớt request 502 khi rolling deploy, đồng bộ hai mốc thời gian giữa ứng dụng và Kubernetes Deployment:

```yaml
# application.yml
server:
  shutdown: graceful                    # mặc định từ Spring Boot 3.4
spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s     # tối đa chờ request đang dở hoàn tất
```

```yaml
# Kubernetes Deployment (trích)
spec:
  terminationGracePeriodSeconds: 45     # phải lớn hơn preStop + timeout-per-shutdown-phase
  containers:
    - name: order-service
      lifecycle:
        preStop:
          exec:
            command: ["sh", "-c", "sleep 10"] # chờ kube-proxy gỡ pod khỏi Service
```

**Cách kiểm chứng:** chạy load test liên tục trong lúc `kubectl rollout restart deployment/order-service`; tỷ lệ lỗi `5xx` phải bằng `0`. Nếu vẫn có `502`, kiểm tra lại `preStop` (traffic mới vẫn dội vào khi Tomcat đã đóng) hoặc `terminationGracePeriodSeconds` quá ngắn khiến pod ăn `SIGKILL`.

## 4. Bẫy thường gặp và sự cố

### 4.1 Field mutable hoặc object không thread-safe trong bean singleton

- **Triệu chứng:** Dữ liệu khách hàng bị trộn lẫn hoặc ngày tháng bị parse sai ngẫu nhiên, chỉ xảy ra khi có nhiều request đồng thời.
- **Nguyên nhân:** Bean singleton chứa field không `final` (như `currentCart`, `List` tích luỹ) hoặc chứa field `final` nhưng bản thân object không thread-safe (`SimpleDateFormat`, `StringBuilder`).
- **Cách phát hiện:** Review toàn bộ field của `@Service`/`@Controller`/`@Component`; chạy load test đa luồng hoặc bật rule kiểm tra tĩnh (SonarQube / SpotBugs).
- **Cách sửa:** Chuyển dữ liệu request sang tham số method; thay `SimpleDateFormat` bằng `DateTimeFormatter`; dùng `AtomicLong`/`ConcurrentHashMap` nếu bắt buộc chia sẻ state.

### 4.2 Bean prototype bị "đóng băng" trong singleton và rò rỉ tài nguyên

- **Triệu chứng:** Bean gắn `@Scope("prototype")` vẫn lưu lại dữ liệu của lần chạy trước; hoặc tài nguyên mở bên trong bean prototype không bao giờ đóng.
- **Nguyên nhân:** Tiêm thẳng kiểu prototype vào constructor của bean singleton nên chỉ tạo đúng một lần lúc khởi động; đồng thời Spring không quản lý và không gọi `@PreDestroy` cho prototype.
- **Cách phát hiện:** Tìm mọi class `@Scope("prototype")` và kiểm tra điểm tiêm; viết unit test kiểm tra `assertThat(first).isNotSameAs(second)`.
- **Cách sửa:** Tiêm `ObjectProvider<T>` (hoặc `@Lookup`) để gọi `getObject()` mỗi lần dùng, tự đóng tài nguyên (ví dụ `AutoCloseable` với `try-with-resources`), hoặc bỏ annotation bean và dùng `new`.

### 4.3 Gọi `@Transactional` / `@Async` trong `@PostConstruct` hoặc làm việc nặng lúc khởi động

- **Triệu chứng:** Thao tác ghi DB trong `@PostConstruct` không có transaction; hoặc pod mất 60 giây để khởi động và bị Kubernetes liveness/startup probe khởi động lại liên tục.
- **Nguyên nhân:** `@PostConstruct` chạy ở bước 5 **trước** khi proxy được tạo ở bước 6, và chạy tuần tự chặn toàn bộ quá trình khởi động context.
- **Cách phát hiện:** Bật `logging.level.org.springframework.transaction.interceptor=TRACE` thấy không có transaction mở; kiểm tra `/actuator/startup` thấy thời gian khởi tạo bean kéo dài.
- **Cách sửa:** Chuyển việc cần proxy hoặc cần nạp dữ liệu lớn sang `@EventListener(ApplicationReadyEvent.class)` (hoặc nạp lazy theo nhu cầu).

:::pitfall Không nạp 500.000 dòng từ DB trong `@PostConstruct`
`@PostConstruct` chạy nối tiếp ngay trong `refresh()`. Nếu một bean mất 40 giây nạp cache hoặc gọi API đối tác đang chập chờn, toàn bộ pod không thể sẵn sàng và bị Kubernetes kill lặp đi lặp lại trong vòng lặp CrashLoopBackOff. Giữ `@PostConstruct` siêu nhẹ, chỉ kiểm tra invariant cục bộ.
:::

### 4.4 Truy cập bean `@RequestScope` từ thread `@Async` hoặc `@Scheduled`

- **Triệu chứng:** Ném `IllegalStateException: No thread-bound request found` khi job nền hoặc tác vụ bất đồng bộ gọi vào service có tiêm `@RequestScope`.
- **Nguyên nhân:** Scoped proxy tra bean theo `RequestContextHolder` (`ThreadLocal` của thread HTTP); thread pool của `@Async`/`@Scheduled` không có HTTP request gắn kèm.
- **Cách phát hiện:** Stack trace có `RequestContextHolder.currentRequestAttributes()` và tên thread bắt đầu bằng `task-` hoặc `scheduling-`.
- **Cách sửa:** Trích dữ liệu cần thiết từ `RequestContext` ở thread HTTP trước rồi truyền qua tham số vào method `@Async`; tách logic dùng chung cho `@Scheduled` ra khỏi bean phụ thuộc `@RequestScope`.

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh thời điểm khởi tạo và dọn dẹp bean:**

| Vị trí | Thời điểm chạy | Đã có proxy chưa? | Phù hợp cho |
|---|---|---|---|
| **Constructor** | Bước 1 (tạo object) | Chưa | Gán dependency `final`, validate tham số đầu vào |
| **`@PostConstruct`** | Bước 5 (sau tiêm phụ thuộc) | **Chưa** | Chuẩn bị nhẹ trong bộ nhớ, không cần `@Transactional` |
| **`ApplicationReadyEvent`** | Sau khi toàn bộ app sẵn sàng | **Có** | Warm-up cache từ DB, gọi hệ thống ngoài, thao tác cần transaction |
| **`@PreDestroy`** | Khi context đóng (`SIGTERM`) | — | Đóng kết nối, xả buffer (không chạy với prototype hoặc `SIGKILL`) |

**Khi nào KHÔNG nên dùng scope đặc biệt (`prototype`, `request`, `session`):**

- **Object không cần Spring tiêm dependency:** đừng biến `Cart`, `ReportData`, `OrderBuilder` thành `@Scope("prototype")` làm tăng độ phức tạp và tốn chi phí qua container; cứ dùng `new` bình thường.
- **Ứng dụng chạy nhiều pod sau load balancer:** tránh dùng `@SessionScope` lưu trạng thái trong RAM từng pod trừ khi đã có Spring Session (Redis), vì request tiếp theo rơi sang pod khác sẽ mất dữ liệu.
- **Dữ liệu chỉ cần ở 1–2 method:** truyền thẳng qua tham số dễ đọc, dễ test và tránh rủi ro `No thread-bound request found` khi gọi từ `@Async` hơn `@RequestScope`.

```text
Bean có giữ dữ liệu thay đổi theo request không?
  ├─ Không -> singleton (mặc định, giữ stateless)
  └─ Có
      ├─ Truyền được qua tham số method?      -> singleton + tham số
      ├─ Không cần Spring tiêm dependency?    -> tạo object thường bằng new
      ├─ Gắn với HTTP request (nhiều tầng)?   -> @RequestScope (scoped proxy)
      └─ Stateful + cần DI từ container?      -> prototype + ObjectProvider
```

## 6. Checklist áp dụng và Review PR

- **Mọi field trong `@Service`, `@Controller`, `@Component` có phải `private final` không?** Bất kỳ field không `final` nào trên singleton đều phải kiểm tra kỹ về thread-safety.
- **Có dùng object không thread-safe (`SimpleDateFormat`, `StringBuilder`, `ArrayList`) làm field singleton không?** Thay ngay bằng `DateTimeFormatter` hoặc biến cục bộ trong method.
- **Bean `@Scope("prototype")` có đang bị tiêm trực tiếp vào bean singleton không?** Phải đi qua `ObjectProvider<T>` / `@Lookup`, và kiểm tra xem có tài nguyên nào cần tự đóng không.
- **`@PostConstruct` có gọi method `@Transactional` / `@Async` hay truy vấn DB nặng không?** Dời sang `@EventListener(ApplicationReadyEvent.class)`.
- **Bean `@RequestScope` có bị gọi từ luồng `@Async` hoặc `@Scheduled` không?** Phải trích giá trị ra tham số trước khi đổi thread.
- **Dịch vụ trên Kubernetes đã đồng bộ `server.shutdown=graceful`, `timeout-per-shutdown-phase`, `preStop` và `terminationGracePeriodSeconds` chưa?**

## 7. Góc phỏng vấn

:::interview "Bean scope có những loại nào? Bean singleton có thread-safe không?"
- **Các scope chính:** `singleton` (mặc định, một instance cho cả `ApplicationContext`), `prototype` (tạo instance mới mỗi lần container được hỏi), `request` và `session` (theo vòng đời HTTP request/session, chỉ có trong ứng dụng web), ngoài ra còn `application` và `websocket`.
- **Singleton KHÔNG tự thread-safe:** Spring chỉ đảm bảo có duy nhất một instance trong container, và mọi thread xử lý HTTP request đều gọi song song vào chính instance đó.
- **Cách viết singleton an toàn:** giữ bean **stateless** — mọi field đều `final` (chỉ chứa dependency), dữ liệu của request đi qua tham số method (nằm trên stack riêng từng thread). Nếu bắt buộc chia sẻ state thì dùng `AtomicLong`, `ConcurrentHashMap` hoặc Caffeine, và tránh `SimpleDateFormat`/`StringBuilder` làm field.

**Follow-up hay gặp:**
- *"Tiêm bean prototype vào bean singleton thì chuyện gì xảy ra?"* → Việc tiêm chỉ diễn ra một lần lúc tạo singleton nên bean prototype bị "đóng băng" thành một bản duy nhất. Phải tiêm `ObjectProvider<T>` (gọi `getObject()` mỗi lần) hoặc dùng `@Lookup`. Ngoài ra container không gọi `@PreDestroy` cho prototype nên bạn phải tự dọn tài nguyên.
- *"Bean `@RequestScope` tiêm vào singleton hoạt động nhờ đâu, và có bẫy gì?"* → Nhờ **scoped proxy** (`proxyMode = TARGET_CLASS`): proxy tra instance của request hiện tại qua `RequestContextHolder` (`ThreadLocal`). Bẫy lớn nhất là gọi từ `@Async` hoặc `@Scheduled` sẽ ném `IllegalStateException: No thread-bound request found`.

**Bị trừ điểm:** trả lời "bean singleton của Spring là thread-safe", hoặc nhầm prototype tự tạo mới ở mỗi lời gọi method khi đã tiêm thẳng vào singleton.
:::

:::interview "Vòng đời một bean trong Spring diễn ra theo thứ tự nào? Vì sao `@Transactional` không có tác dụng trong `@PostConstruct`?"
Thứ tự 8 bước của bean singleton:

1. Gọi constructor (constructor injection).
2. Tiêm phụ thuộc còn lại (setter, field `@Autowired`, `@Value`).
3. Aware callbacks (`BeanNameAware`, `ApplicationContextAware`...).
4. `BeanPostProcessor.postProcessBeforeInitialization`.
5. Init callbacks: `@PostConstruct` → `InitializingBean.afterPropertiesSet()` → `initMethod`.
6. `BeanPostProcessor.postProcessAfterInitialization`: **đây là lúc bọc proxy** cho `@Transactional`, `@Async`, `@Cacheable`, AOP.
7. Bean (hoặc proxy) sẵn sàng và được tiêm vào nơi khác.
8. Khi context đóng (`SIGTERM`): `@PreDestroy` → `DisposableBean.destroy()` → `destroyMethod` (không chạy cho bean `prototype`).

**Vì sao `@Transactional` vô hiệu trong `@PostConstruct`:** `@PostConstruct` chạy ở bước 5, **trước** khi proxy được tạo ở bước 6. Bên trong `@PostConstruct`, `this` là bean gốc chưa bọc proxy nên không có interceptor nào mở transaction.

**Follow-up hay gặp:**
- *"Vậy việc cần transaction hoặc nạp cache từ DB lúc khởi động nên đặt ở đâu?"* → Đặt trong `@EventListener(ApplicationReadyEvent.class)` (khi mọi bean và proxy đã sẵn sàng, web server đã lên) hoặc tách ra gọi qua một bean khác đã có proxy; giữ `@PostConstruct` nhẹ để Kubernetes không giết pod vì quá thời gian startup probe.
- *"`BeanPostProcessor` dùng để làm gì? Cho ví dụ."* → Can thiệp vào từng bean trước và sau pha khởi tạo, và có thể thay bean gốc bằng proxy. Ví dụ thực tế: `CommonAnnotationBeanPostProcessor` chạy `@PostConstruct`, `AnnotationAwareAspectJAutoProxyCreator` tạo proxy AOP/`@Transactional`.

**Bị trừ điểm:** không biết proxy được tạo **sau** init callback, hoặc khuyên nạp toàn bộ cache từ DB ngay trong `@PostConstruct`.
:::

## Key takeaways

- Bean `singleton` là mặc định và dùng chung cho mọi thread nên không tự thread-safe; hãy giữ bean stateless với field `final` và dữ liệu qua tham số.
- Tiêm bean `prototype` trực tiếp vào singleton chỉ tạo đúng 1 bản lúc khởi động; dùng `ObjectProvider.getObject()` hoặc `new` nếu không cần DI.
- Proxy cho `@Transactional`/`@Async` được tạo ở `BeanPostProcessor` **sau** `@PostConstruct`; việc cần proxy hoặc nạp DB nặng hãy đặt ở `ApplicationReadyEvent`.
- Bean `@RequestScope` hoạt động nhờ scoped proxy gắn `ThreadLocal`, nên phải trích dữ liệu ra tham số trước khi chuyển sang `@Async` hay `@Scheduled`.
- Container không gọi `@PreDestroy` cho bean prototype; trên Kubernetes cần đồng bộ `server.shutdown=graceful`, `preStop` và `terminationGracePeriodSeconds`.
