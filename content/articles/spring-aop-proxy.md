---
id: art-spring-aop-proxy
slug: spring-aop-proxy
title: "Spring AOP và proxy: JDK dynamic proxy, CGLIB và bẫy self-invocation"
summary: "Cơ chế proxy đứng sau @Transactional, @Async, @Cacheable trong Spring Boot 3: JDK dynamic proxy vs CGLIB, bẫy self-invocation qua this, 3 cách sửa, thứ tự @Order và test aspect ở hai tầng."
topic: spring
subtopic: "AOP"
level: intermediate
readTimeMin: 19
tags: [spring-aop, proxy, cglib, dynamic-proxy, aspect, self-invocation]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-12, q-spring-13]
relatedArticles: [spring-bean-scope-lifecycle, spring-transactional, spring-boot-autoconfiguration, spring-application-context-internals, spring-validation, spring-cache-abstraction]
---

`@Transactional`, `@Async`, `@Cacheable`, `@PreAuthorize` và `@Retryable` — gần như toàn bộ annotation quan trọng nhất của Spring đều chạy trên **một cơ chế duy nhất: runtime proxy**. Hiểu cơ chế proxy giải thích ngay ba lỗi âm thầm và gây ức chế nhất khi đi làm: gọi method `@Transactional(REQUIRES_NEW)` trong cùng class không mở transaction mới, `@Async` vẫn chạy đồng bộ làm API chậm thêm 800 ms, và method `private`/`final` bị bỏ qua hoàn toàn mà không có lấy một dòng cảnh báo. Bài này mổ xẻ sự khác biệt giữa JDK dynamic proxy và CGLIB, cách gỡ triệt để self-invocation và cách viết aspect an toàn trên Spring Boot 3.

*(Đã biết khái niệm aspect/pointcut/advice? Bạn có thể nhảy thẳng xuống Mục 2–4 để xem sự khác nhau giữa JDK proxy và CGLIB, sơ đồ bẫy self-invocation, `@Order` quanh transaction và cách viết test kiểm chứng proxy.)*

## 1. Bài toán thực tế và bản chất của Spring AOP & proxy

### 1.1 Nỗi đau trong codebase: annotation có đủ nhưng không hề chạy

Hãy nhìn một đoạn code rất phổ biến trong `OrderService` của **ShopNow** — trình biên dịch xanh, unit test giả lập xanh, nhưng lên staging cả ba annotation đều vô hiệu:

```java
// TRƯỚC KHI SỬA: cả 3 annotation dưới đây đều KHÔNG hoạt động và không báo lỗi
@Service
public class OrderService {
    private final OrderRepository orders;

    public OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        Order order = orders.save(Order.from(req));
        this.reserveStock(order);          // LỖI 1: self-invocation -> không mở REQUIRES_NEW
        this.sendConfirmationEmail(order); // LỖI 2: self-invocation -> @Async chạy đồng bộ, chậm 800ms
        return order;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserveStock(Order order) { /* ... */ }

    @Async
    public void sendConfirmationEmail(Order order) { /* ... */ }

    @Transactional
    private void auditInternal(Order order) { /* LỖI 3: method private -> CGLIB bỏ qua */ }
}
```

Không một dòng exception hay warning nào nổ ra lúc chạy, vì về mặt cú pháp Java mọi lời gọi trên đều hoàn toàn hợp lệ. Để biết vì sao chúng im lặng thất bại, bạn phải nhìn rõ lớp proxy bọc ngoài bean.

### 1.2 Bản chất AOP, proxy và mô hình tư duy

Những việc kỹ thuật lặp đi lặp lại ở nhiều method nhưng không thuộc nghiệp vụ lõi — như mở/đóng transaction, đo thời gian, ghi audit log, kiểm tra quyền — gọi là **cross-cutting concern**. **AOP (Aspect-Oriented Programming)** tách chúng thành các module độc lập gọi là **aspect**, trong đó:

- **Join point:** điểm có thể chèn logic; trong **Spring AOP**, join point **chỉ giới hạn ở lời gọi method trên Spring bean** (không chặn truy cập field hay constructor như AspectJ).
- **Pointcut:** biểu thức chọn những join point nào được áp dụng (ví dụ `@annotation(Timed)`).
- **Advice:** đoạn code thực thi tại join point (`@Before`, `@AfterReturning`, `@AfterThrowing`, `@After` kiểu `finally`, và `@Around` mạnh nhất — tự quyết định có gọi `proceed()`, sửa kết quả hay xử lý exception).
- **Advisor:** cặp *(pointcut + advice)* mà Spring dùng nội bộ để ghép vào proxy.

Spring AOP thực hiện **weaving** (gắn aspect) lúc **runtime** bằng cách bọc bean trong một **proxy**:

```text
 OrderController ---> [ Proxy của OrderService ] ---> OrderService (target)
                        1. Mở transaction              placeOrder() {
                        2. Gọi target.placeOrder() ->     this.reserveStock();
                        3. Commit / Rollback           }  ^-- KHÔNG qua proxy!
```

Hãy giữ mô hình tư duy gồm đúng **hai câu hỏi** mỗi khi một annotation "không chạy":
1. **Lời gọi có đi từ bên ngoài vào đúng object proxy do Spring quản lý không?** (hay gọi qua `this`, gọi trong `@PostConstruct`, hay gọi trên object tự `new`?)
2. **Proxy có quyền chặn method đó không?** (method có phải `public` và không `final`/`static` không?)

## 2. Cơ chế tạo proxy: JDK Dynamic Proxy vs CGLIB

### 2.1 Proxy được sinh ra lúc nào và một bean có mấy proxy?

Proxy được tạo ở bước **`BeanPostProcessor.postProcessAfterInitialization`** (xem [Bean scope và vòng đời bean](spring-bean-scope-lifecycle)) — tức **sau** constructor, tiêm phụ thuộc và `@PostConstruct`.

Bộ tạo proxy chính của Spring Boot là **`AnnotationAwareAspectJAutoProxyCreator`**. Nó quét mọi `Advisor` trong container (gồm cả `@Aspect` bạn viết lẫn advisor hạ tầng của `@Transactional`, `@Cacheable`). Nếu bean khớp ít nhất một advisor, Spring tạo **đúng một proxy duy nhất** mang toàn bộ chuỗi advice đã xếp thứ tự, rồi đăng ký proxy đó vào container thay cho bean gốc (`@Async` do post-processor riêng phụ trách, cũng gắn advisor vào proxy sẵn có hoặc tạo proxy mới nếu chưa có).

### 2.2 JDK Dynamic Proxy vs CGLIB và các giới hạn dễ gây bug

Spring hỗ trợ hai kỹ thuật tạo proxy lúc runtime với hành vi khác nhau rõ rệt:

| Tiêu chí | JDK Dynamic Proxy | CGLIB Proxy (mặc định Spring Boot) |
|---|---|---|
| Cơ chế sinh class | Tạo class mới **implement các interface** của bean | Tạo **subclass kế thừa** class của bean và override method |
| Yêu cầu | Bean bắt buộc phải cài đặt ít nhất 1 interface | Class và method muốn chặn **không được `final`** |
| Kiểu của object proxy | Chỉ thuộc kiểu interface (`jdk.proxy2.$Proxy...`) | Thuộc kiểu class cụ thể (`OrderService$$SpringCGLIB$$0`) |
| Tiêm theo class cụ thể | **Lỗi startup** (`expected OrderService but was jdk.proxy`) | Hoạt động bình thường |
| Chặn method `private`/`final`/`static` | Không (chỉ chặn method khai báo trên interface) | **Không** (subclass không thể override) |

Từ **Spring Boot 2.0**, mặc định là **`spring.aop.proxy-target-class=true` (dùng CGLIB)** cho mọi bean để tránh lỗi tiêm theo class cụ thể. Sơ đồ dưới đây chỉ rõ sự khác nhau lúc runtime và hai bẫy ẩn của CGLIB (bỏ qua method `final` và field proxy bị `null` do **Objenesis** khởi tạo proxy không chạy constructor để tránh chạy constructor 2 lần):

```flow
title: CGLIB Proxy vs JDK Dynamic Proxy: chặn method, giới hạn final và field null
actors: Caller (Controller), OrderService$$CGLIB, OrderService (Target)
Caller (Controller) -> OrderService$$CGLIB: gọi public placeOrder() | Method public non-final -> CGLIB override thành công.
OrderService$$CGLIB -> OrderService$$CGLIB: chạy TransactionInterceptor (mở TX)
OrderService$$CGLIB -> OrderService (Target): gọi target.placeOrder()
OrderService (Target) --> OrderService$$CGLIB: trả về Order
OrderService$$CGLIB -> OrderService$$CGLIB: commit TX
OrderService$$CGLIB --> Caller (Controller): trả về Order
Caller (Controller) -x OrderService$$CGLIB: gọi final/private method hoặc đọc public field | Method final không override được -> mất advice; đọc field trực tiếp trên proxy nhận null!
note OrderService$$CGLIB: Dùng AopUtils.getTargetClass(bean) khi cần class thật thay vì bean.getClass()
```

Bốn lưu ý thực chiến với CGLIB:
- **Class `final`** không tạo được subclass → Spring báo lỗi ngay lúc khởi động.
- **Method `final`, `private`, `static`** không override được → annotation bị bỏ qua im lặng. Nếu dùng **Kotlin** (class và method mặc định `final`), bắt buộc bật plugin `kotlin-spring` (`all-open`).
- **Không đọc field `public` trực tiếp trên bean:** proxy CGLIB khởi tạo qua Objenesis nên mọi field trên object proxy đều là `null` hoặc `0`; luôn giữ field `private` và truy cập qua method.
- **Kiểm tra class thật:** `bean.getClass()` trả về `OrderService$$SpringCGLIB$$0` (hoặc `jdk.proxy...`), nên khi dùng reflection hay log hãy gọi `AopUtils.getTargetClass(bean)`.

## 3. Bẫy self-invocation: từ code lỗi tới 3 cách sửa thực chiến

### 3.1 Vì sao `this.method()` vượt mặt proxy

Khi `OrderController` gọi `orderService.placeOrder(req)`, controller đang giữ tham chiếu tới **proxy**. Proxy mở transaction ngoài rồi uỷ quyền cho `target.placeOrder()`. Nhưng ngay khi vào bên trong thân hàm của bean thật, **`this` chính là `target`**, hoàn toàn không phải proxy:

```flow
title: Bẫy self-invocation: this.reserveStock() đi thẳng vào target, bỏ qua proxy
actors: OrderController, OrderService (Proxy), OrderService (Target)
OrderController -> OrderService (Proxy): placeOrder(req) | Lời gọi từ ngoài đi qua cửa Proxy.
OrderService (Proxy) -> OrderService (Proxy): chạy advice @Transactional (mở TX #1)
OrderService (Proxy) -> OrderService (Target): gọi target.placeOrder(req)
OrderService (Target) -> OrderService (Target): orders.save(order)
OrderService (Target) -x OrderService (Target): this.reserveStock(order) | this = Target! Proxy hoàn toàn không hay biết.
note OrderService (Target): @Transactional(REQUIRES_NEW) và @Async KHÔNG chạy -> chạy chung TX #1 trên cùng thread!
OrderService (Target) --> OrderService (Proxy): trả về order
OrderService (Proxy) -> OrderService (Proxy): commit TX #1
OrderService (Proxy) --> OrderController: trả về order
```

### 3.2 Refactor đúng cách: tách bean (ưu tiên) và `TransactionTemplate`

**Cách 1 — Tách sang bean khác (khuyến khích nhất):** đưa việc giữ tồn kho và gửi email sang hai service riêng. Lời gọi giờ đi từ bean này sang **proxy** của bean kia, đồng thời giúp cấu trúc tách bạch trách nhiệm hơn (đúng tinh thần SRP):

```java
// SAU KHI SỬA (Cách 1): gọi qua bean khác để đi qua proxy
@Service
public class OrderService {
    private final OrderRepository orders;
    private final StockReservationService stock;
    private final NotificationService notifications;

    public OrderService(OrderRepository orders,
                        StockReservationService stock,
                        NotificationService notifications) {
        this.orders = orders;
        this.stock = stock;
        this.notifications = notifications;
    }

    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        Order order = orders.save(Order.from(req));
        stock.reserve(order);                     // đi qua proxy -> mở transaction REQUIRES_NEW
        notifications.sendConfirmationEmail(order); // đi qua proxy -> chạy trên thread @Async
        return order;
    }
}

@Service
public class StockReservationService {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserve(Order order) { /* ... */ }
}

@Service
public class NotificationService {
    @Async
    public void sendConfirmationEmail(Order order) { /* ... */ }
}
```

*(Lưu ý sản xuất: gửi email sau khi đơn thực sự commit nên kết hợp `@TransactionalEventListener(AFTER_COMMIT)` thay vì gọi trực tiếp `@Async` trong transaction — xem [Sự kiện trong Spring](spring-application-events).)*

**Cách 2 — Dùng `TransactionTemplate` (khi không muốn tách class chỉ để đổi transaction):** kiểm soát ranh giới transaction tường minh bằng code, không phụ thuộc vào proxy hay self-invocation:

```java
// SAU KHI SỬA (Cách 2): TransactionTemplate tường minh, miễn nhiễm với self-invocation
@Service
public class OrderService {
    private final TransactionTemplate requiresNew;

    public OrderService(PlatformTransactionManager txManager) {
        this.requiresNew = new TransactionTemplate(txManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void placeOrder(CreateOrderRequest req) {
        // ... lưu đơn trong transaction chính
        requiresNew.executeWithoutResult(status -> reserveStockInternal(req));
    }
}
```

**Cách 3 — Giải pháp cuối ít khuyến khích:** tự tiêm chính mình qua `@Lazy OrderService self` hoặc bật `@EnableAspectJAutoProxy(exposeProxy = true)` rồi gọi `((OrderService) AopContext.currentProxy()).reserveStock(order)`. Cả hai đều làm code rối và buộc nghiệp vụ phụ thuộc chặt vào hạ tầng proxy. Nếu dự án thật sự cần chặn cả self-invocation và object không phải bean, hãy chuyển sang **AspectJ weaving** (compile-time hoặc load-time).

## 4. Viết aspect sạch, kiểm soát thứ tự `@Order` và kiểm thử

### 4.1 Chọn pointcut rõ ràng và đặt `@Order` quanh `@Transactional`

Spring AOP dùng cú pháp pointcut của AspectJ. Các biểu thức hay gặp nhất:

| Biểu thức Pointcut | Phạm vi áp dụng | Khuyến nghị sử dụng |
|---|---|---|
| `@annotation(com.shopnow.Timed)` | Method mang annotation `@Timed` | **Ưu tiên nhất** — người đọc code thấy rõ ngay chỗ áp dụng |
| `@within(org.springframework.stereotype.Service)` | Mọi method của class gắn `@Service` | Gọn khi muốn phủ cả tầng |
| `execution(public * com.shopnow..service..*(..))` | Mọi method public trong package `service` | Cẩn thận tránh quét nhầm chính class `@Aspect` |
| `within(com.shopnow.order..*)` | Mọi method thuộc package `order` và con | Thường ghép `&&` để khoanh vùng pointcut |
| `bean(*Client)` | Bean có tên kết thúc bằng `Client` | Riêng của Spring AOP |

Khi một method có nhiều advice (ví dụ đo thời gian, retry và `@Transactional`), Spring xếp thành chuỗi lồng nhau theo **`@Order` — số nhỏ chạy ngoài cùng**.

Một bẫy rất hay bỏ sót: `TransactionInterceptor` mặc định có độ ưu tiên **`Ordered.LOWEST_PRECEDENCE`** (trong cùng, sát method thật), và aspect bạn viết nếu không ghi `@Order` cũng có `LOWEST_PRECEDENCE` — thứ tự giữa chúng trở nên bất định. Vì vậy:
- **Aspect đo thời gian hoặc ghi log chậm:** đặt `@Order(Ordered.HIGHEST_PRECEDENCE)` để chạy **ngoài** transaction (đo cả thời gian `COMMIT` DB).
- **Aspect retry (như `@Retryable`):** bắt buộc đứng **ngoài** transaction để mỗi lần thử lại mở một transaction mới thay vì chạy lại trong transaction đã đánh dấu rollback-only.

Ví dụ 1 — Aspect đo metric theo annotation tường minh (cần `spring-boot-starter-aop`):

```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Timed {
    String value();
}

@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TimingAspect {
    private final MeterRegistry metrics;

    public TimingAspect(MeterRegistry metrics) {
        this.metrics = metrics;
    }

    @Around("@annotation(timed)")
    public Object time(ProceedingJoinPoint pjp, Timed timed) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();
        } finally {
            metrics.timer(timed.value())
                    .record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }
}
```

Ví dụ 2 — Aspect cảnh báo method chậm > 500 ms cho tầng service (chỉ in tên class tham số để tránh lộ dữ liệu cá nhân PII ra log, và không nuốt exception):

```java
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SlowCallAspect {
    private static final Logger log = LoggerFactory.getLogger(SlowCallAspect.class);

    @Around("execution(public * com.shopnow..service..*(..))")
    public Object logIfSlow(ProceedingJoinPoint pjp) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (ms > 500) {
                log.warn("Chậm {} ms: {}({})", ms, pjp.getSignature().toShortString(),
                        summarizeTypes(pjp.getArgs()));
            }
        }
    }

    private static String summarizeTypes(Object[] args) {
        return Arrays.stream(args)
                .map(a -> a == null ? "null" : a.getClass().getSimpleName())
                .collect(Collectors.joining(", "));
    }
}
```

### 4.2 Kiểm thử aspect ở hai tầng: `AspectJProxyFactory` và `@SpringBootTest`

Unit test thông thường gọi thẳng `new OrderService(...)` sẽ không có proxy. Hãy kiểm thử ở hai tầng:

```java
// Tầng 1: Unit test cực nhanh logic của aspect bằng AspectJProxyFactory (không cần Spring)
@Test
void recordsTimerMetricForTimedMethod() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    AspectJProxyFactory factory = new AspectJProxyFactory(new FakeOrderService());
    factory.addAspect(new TimingAspect(registry));
    FakeOrderService proxy = factory.getProxy();

    proxy.placeOrder(sampleRequest());

    assertThat(registry.get("order.place").timer().count()).isEqualTo(1);
}

// Tầng 2: Integration test xác nhận bean thật sự được bọc CGLIB proxy (bắt lỗi final/private)
@SpringBootTest
class OrderServiceProxyIT {
    @Autowired
    OrderService orderService;

    @Test
    void orderServiceIsWrappedInCglibProxy() {
        assertThat(AopUtils.isAopProxy(orderService)).isTrue();
        assertThat(AopUtils.isCglibProxy(orderService)).isTrue();
    }
}
```

Tầng 2 giúp phát hiện ngay trong CI nếu ai đó vô tình đổi method thành `final`/`private` hoặc tạo bean quá sớm làm mất proxy. Với `@Async`, viết thêm test so sánh tên thread trong method với tên thread gọi test để chắc chắn nó không chạy đồng bộ.

## 5. Bẫy thường gặp và over-engineering

### 5.1 Self-invocation làm mất `@Transactional`, `@Async`, `@Cacheable` im lặng

- **Triệu chứng:** `REQUIRES_NEW` không mở transaction mới, `@Async` chạy cùng thread HTTP làm chậm API, `@Cacheable` luôn gọi thẳng DB dù đã có cache.
- **Nguyên nhân:** Gọi method qua `this.method()` bên trong cùng bean nên bỏ qua hoàn toàn lớp proxy.
- **Cách phát hiện:** Bật `logging.level.org.springframework.transaction.interceptor=TRACE` thấy không có dòng `Suspending current transaction, creating new transaction`; log `Thread.currentThread().getName()` thấy vẫn là `http-nio-8080-exec-*`.
- **Cách sửa:** Tách method sang bean khác, dùng `TransactionTemplate`, hoặc cấu hình AspectJ weaving nếu thật sự cần.

### 5.2 Đặt annotation proxy lên method `private`, `final`, `static` hoặc dùng Kotlin quên plugin

- **Triệu chứng:** Kể cả khi gọi từ controller bên ngoài, `@Transactional` hay `@Timed` vẫn không hề chạy; với class `final`, ứng dụng vỡ ngay lúc startup.
- **Nguyên nhân:** CGLIB tạo class con để override method nên không thể override `private`, `final`, `static`. Trong Kotlin, mọi class và method mặc định là `final`.
- **Cách phát hiện:** Cảnh báo kiểm tra tĩnh của IDE (IntelliJ báo vàng trên `@Transactional private`), hoặc integration test kiểm tra `AopUtils.isAopProxy`.
- **Cách sửa:** Luôn đặt annotation dựa trên proxy trên method `public` không `final`; với Kotlin luôn thêm plugin `org.jetbrains.kotlin.plugin.spring`.

### 5.3 Tự `new` object thay vì tiêm bean hoặc gọi trong `@PostConstruct`

- **Triệu chứng:** Annotation không chạy trên một helper/service vừa tạo bằng `new`, hoặc không chạy khi gọi trong `@PostConstruct`.
- **Nguyên nhân:** Object tự `new` nằm ngoài IoC container nên không có proxy; còn `@PostConstruct` chạy trước bước `postProcessAfterInitialization` (lúc proxy chưa được tạo).
- **Cách phát hiện:** Tìm từ khoá `new ...Service(` trong codebase hoặc trace cuộc gọi từ `@PostConstruct`.
- **Cách sửa:** Đăng ký class làm bean và tiêm qua constructor; chuyển logic khởi tạo cần proxy sang `@EventListener(ApplicationReadyEvent.class)`.

### 5.4 Quên `@Order` khi ghép Retry/Timing với `@Transactional`, hoặc giấu nghiệp vụ vào Aspect

- **Triệu chứng:** Retry thất bại lặp lại với lỗi `Transaction rolled back` ngay trong lần thử thứ 2; hoặc dev mới đọc `placeOrder()` không hiểu vì sao giá đơn hàng tự thay đổi vì có một `@Aspect` ngầm sửa tham số.
- **Nguyên nhân:** Thiếu `@Order` làm aspect chạy bên trong transaction; hoặc lạm dụng AOP cho logic nghiệp vụ thay vì cross-cutting concern.
- **Cách phát hiện:** Kiểm tra thứ tự stack trace của `ReflectiveMethodInvocation` khi debug, và rà toàn bộ class `@Aspect` trong repo.
- **Cách sửa:** Gắn `@Order(Ordered.HIGHEST_PRECEDENCE)` (hoặc giá trị nhỏ hơn `Ordered.LOWEST_PRECEDENCE`) cho Retry/Timing; chỉ dùng AOP cho cross-cutting concern (metric, audit, auth, logging), đưa mọi logic nghiệp vụ về code tường minh.

:::pitfall Dùng `bean.getClass()` hoặc ép kiểu trực tiếp trên proxy
Khi `proxy-target-class=false` (JDK dynamic proxy), tiêm theo class cụ thể sẽ lỗi vì proxy có kiểu `jdk.proxy2.$Proxy...`. Khi dùng CGLIB, `bean.getClass()` trả về `OrderService$$SpringCGLIB$$0`. Bất cứ chỗ nào cần so sánh class, đọc annotation hay ghi tên class bằng reflection đều phải dùng `AopUtils.getTargetClass(bean)`.
:::

## 6. Trade-off và khi nào không dùng

**So sánh Spring AOP (proxy) với AspectJ và Decorator tường minh:**

| Tiêu chí | Decorator / Gọi trực tiếp | Spring AOP (Runtime Proxy) | AspectJ (Compile/Load-time Weaving) |
|---|---|---|---|
| Chặn self-invocation (`this.x()`) | Có (viết thẳng trong code) | **Không** | **Có** |
| Chặn `private`/`final`, field, constructor, `new` | Có | **Không** | **Có** |
| Chi phí cấu hình & build | Bằng 0 | Thấp (chỉ cần starter) | Cao (cần AspectJ compiler `ajc` hoặc JVM agent `-javaagent`) |
| Độ dễ đọc & debug | Rõ ràng nhất | Tốt nếu dùng annotation tường minh | Khó lần theo luồng vì bytecode đã bị sửa |
| Phù hợp khi | Chỉ 1–2 chỗ hoặc logic nghiệp vụ | **Đa số ứng dụng Spring** (TX, cache, metric, audit) | Yêu cầu bắt buộc chặn self-invocation hoặc domain object không phải bean |

**Khi nào KHÔNG nên tự viết `@Aspect`:**

- **Chỉ áp dụng ở 1–2 method:** viết lời gọi hàm trực tiếp hoặc dùng Decorator rõ ràng hơn nhiều so với dựng thêm một aspect.
- **Chứa quy tắc nghiệp vụ cốt lõi** (như áp mã giảm giá, trừ tồn kho, kiểm tra điều kiện huỷ đơn): giấu nghiệp vụ vào aspect làm luồng đọc code bị đứt gãy và cực khó bảo trì.

```text
Logic là nghiệp vụ cốt lõi hoặc chỉ dùng ở 1–2 chỗ? -> Gọi trực tiếp / Decorator
Cross-cutting concern dùng chung nhiều bean (metric, audit, log)?
  ├─ Gọi từ bean ngoài, method public?              -> Spring AOP (@Aspect + @annotation)
  ├─ Gặp self-invocation cho @Transactional/@Async? -> Tách bean hoặc TransactionTemplate
  └─ Bắt buộc chặn self-invocation / object new?    -> AspectJ weaving (CTW / LTW)
```

## 7. Checklist khi Review PR

- **Có method nào gắn `@Transactional`, `@Async`, `@Cacheable`, `@Retryable` được gọi qua `this.` trong cùng class không?** Nếu có, yêu cầu tách bean hoặc dùng `TransactionTemplate`.
- **Có đặt annotation dựa trên proxy lên method `private`, `final`, `static` hoặc class `final` không?** Chặn ngay vì proxy CGLIB sẽ bỏ qua im lặng.
- **Class `@Aspect` mới có khai báo `@Order` rõ ràng khi tương tác với `@Transactional` không?** Đặc biệt với retry và đo thời gian.
- **Pointcut của aspect có quá rộng (dễ chặn nhầm chính nó hoặc bean nội bộ) không?** Ưu tiên pointcut theo `@annotation(...)` tường minh.
- **Advice `@Around` có lỡ nuốt exception, quên `return pjp.proceed()`, hoặc in thẳng `pjp.getArgs()` làm lộ dữ liệu nhạy cảm ra log không?**
- **Có test `AspectJProxyFactory` hoặc `AopUtils.isAopProxy(...)` để khoá chặn regression không?**

## 8. Góc phỏng vấn

:::interview "Spring AOP hoạt động thế nào? Aspect, pointcut, advice là gì; JDK dynamic proxy khác CGLIB ra sao?"
- **Cơ chế:** Spring AOP dựa trên **runtime proxy** tạo ở bước `BeanPostProcessor.postProcessAfterInitialization` (do `AnnotationAwareAspectJAutoProxyCreator` đảm nhiệm). Container tiêm proxy thay cho bean thật; **join point** trong Spring AOP chỉ là lời gọi method trên bean.
- **Khái niệm cốt lõi:** **Aspect** là module chứa cross-cutting concern; **Pointcut** là biểu thức chọn method áp dụng (như `@annotation(Timed)`, `execution(...)`); **Advice** là logic thực thi (`@Before`, `@AfterReturning`, `@AfterThrowing`, `@After`, `@Around`). Thứ tự nhiều advice kiểm soát bằng `@Order` (số nhỏ chạy ngoài cùng).
- **JDK dynamic proxy vs CGLIB:**
  - **JDK dynamic proxy** tạo class mới implement interface của bean; chỉ chặn method thuộc interface, và tiêm theo class cụ thể sẽ lỗi.
  - **CGLIB** sinh class con kế thừa bean và override method; là **mặc định của Spring Boot** (`spring.aop.proxy-target-class=true` từ Boot 2.0), cho phép tiêm theo class cụ thể nhưng không proxy được class `final` và bỏ qua method `final`, `private`, `static`. Class proxy có dạng `OrderService$$SpringCGLIB$$0`, nên dùng `AopUtils.getTargetClass()` khi cần class gốc.

**Follow-up hay gặp:**
- *"Proxy được tạo ở bước nào trong vòng đời bean và hệ quả là gì?"* → Tạo ở `BeanPostProcessor.postProcessAfterInitialization`, tức **sau** `@PostConstruct`. Hệ quả là gọi method `@Transactional` bên trong `@PostConstruct` không có transaction, và bean bị tạo sớm trước khi BPP đăng ký sẽ mất proxy.
- *"Khi nào phải dùng AspectJ thật thay vì Spring AOP?"* → Khi bắt buộc phải chặn lời gọi nội bộ (`this.x()`), chặn method `private`/`final`, constructor, truy cập field, hoặc áp dụng aspect lên domain object tạo bằng `new` không phải Spring bean (đổi lại phải thêm bước compile-time hoặc load-time weaving).

**Bị trừ điểm:** nói Spring AOP sửa bytecode lúc biên dịch (nhầm với AspectJ), hoặc đặt `@Transactional` lên method `private`/`final`.
:::

:::interview "Vì sao gọi method `@Transactional`, `@Async`, `@Cacheable` từ chính class đó không có tác dụng? Bạn sửa và phát hiện lỗi này thế nào?"
- **Nguyên nhân:** Các annotation này hoạt động nhờ **proxy**. Khi bên ngoài gọi `proxy.placeOrder()`, proxy chạy advice rồi gọi `target.placeOrder()`. Bên trong bean thật, `this` là **bean gốc** chứ không phải proxy, nên `this.reserveStock()` đi thẳng vào method thật — proxy hoàn toàn không biết nên không mở `REQUIRES_NEW`, không chuyển thread `@Async` và không tra cache. Không có lỗi biên dịch hay cảnh báo runtime nào.
- **Các cách sửa (theo thứ tự ưu tiên):**
  1. **Tách sang bean khác** (ví dụ `StockReservationService.reserve()`) — rõ ràng nhất, lời gọi đi qua proxy của bean kia và thường làm thiết kế sạch hơn.
  2. **`TransactionTemplate`** cho bài toán transaction — kiểm soát tường minh bằng code, miễn nhiễm proxy.
  3. Tự tiêm qua `@Lazy` hoặc `AopContext.currentProxy()` (ít khuyến khích vì rối và lệ thuộc cơ chế proxy), hoặc chuyển sang AspectJ weaving.
- **Cách phát hiện:** bật `logging.level.org.springframework.transaction.interceptor=TRACE` thấy không có transaction mới mở; log tên thread thấy `@Async` chạy cùng thread HTTP; viết test kiểm chứng transaction/thread.

**Follow-up hay gặp:**
- *"Khi nào nên dùng `TransactionTemplate` thay cho `@Transactional`?"* → Khi cần khoanh vùng transaction rất hẹp (chỉ 3–5 dòng ghi DB, tránh giữ connection qua đoạn gọi HTTP bên ngoài), khi muốn tránh self-invocation mà tách class lại quá vụn, hoặc khi cần xử lý rollback/retry linh hoạt theo từng nhánh logic.
- *"Vì sao không nên bật lại `spring.main.allow-circular-references=true` để tự tiêm chính mình sửa self-invocation?"* → Bật cờ đó mở cửa cho vòng phụ thuộc trên toàn ứng dụng và che giấu thiết kế lỗi; ngay cả khi buộc phải tự tiêm tạm thời thì gắn `@Lazy` ở đúng một điểm tiêm chứ không bật cờ toàn cục.

**Bị trừ điểm:** chỉ nói "vì method phải là `public`" mà không giải thích cơ chế `this` vượt mặt proxy, hoặc đề xuất bật `allow-circular-references=true` để sửa.
:::

## Key takeaways

- `@Transactional`, `@Async`, `@Cacheable` và `@Aspect` trong Spring đều chạy nhờ runtime proxy sinh ra ở `BeanPostProcessor` sau `@PostConstruct`.
- Spring Boot mặc định dùng **CGLIB** (sinh subclass) thay vì JDK dynamic proxy (theo interface), nên không proxy được class `final` và bỏ qua `private`/`final`/`static`.
- Lời gọi nội bộ `this.method()` đi thẳng vào bean gốc không qua proxy (self-invocation); cách sửa sạch nhất là tách sang bean khác hoặc dùng `TransactionTemplate`.
- Khi ghép nhiều advice quanh `@Transactional`, luôn đặt `@Order` (số nhỏ chạy ngoài cùng) để Retry và Timing bao ngoài transaction.
- Chỉ dùng AOP cho cross-cutting concern với pointcut tường minh (`@annotation`), kiểm thử bằng `AspectJProxyFactory` + `AopUtils.isAopProxy`, và dùng `AopUtils.getTargetClass()` khi cần class thật.
