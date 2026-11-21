---
id: art-spring-aop-proxy
slug: spring-aop-proxy
title: "Spring AOP và proxy: JDK dynamic proxy, CGLIB và bẫy self-invocation"
summary: "AOP giải quyết vấn đề gì, Spring tạo proxy quanh bean ra sao (JDK dynamic proxy và CGLIB), aspect/pointcut/advice là gì, và vì sao gọi @Transactional, @Async từ chính class đó không có tác dụng."
topic: spring
subtopic: "AOP"
level: intermediate
readTimeMin: 18
tags: [spring-aop, proxy, cglib, dynamic-proxy, aspect, self-invocation]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-12, q-spring-13]
relatedArticles: [spring-bean-scope-lifecycle, spring-transactional, spring-boot-autoconfiguration, spring-application-context-internals]
---

`@Transactional`, `@Async`, `@Cacheable`, `@PreAuthorize`, `@Retryable`: những annotation mạnh nhất của Spring đều hoạt động bằng **một cơ chế duy nhất**, đó là proxy. Hiểu proxy là hiểu vì sao chúng có lúc "không chạy", vì sao method `private` hay `final` bị bỏ qua, và vì sao gọi method trong cùng class là bẫy kinh điển nhất của Spring. Đây là nấc đệm bắt buộc trước khi học `@Transactional` sâu.

## 1. Tổng quan: AOP và proxy là gì và tại sao cần

Mục này trả lời: AOP giải quyết vấn đề gì, proxy liên quan thế nào, và vì sao lập trình viên cần biết điều đang diễn ra phía sau annotation.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** có nhiều việc lặp lại ở mọi method service: mở và đóng transaction, đo thời gian xử lý, ghi audit log "ai đã làm gì", kiểm tra quyền. Viết tay ở mỗi method thì code nghiệp vụ chìm giữa code phụ, và quên một chỗ là sai.

Khi chuyển sang dùng annotation, đội gặp ba lỗi khó hiểu:

- Method `placeOrder()` gọi `this.reserveStock()` có `@Transactional(propagation = REQUIRES_NEW)`. Log cho thấy **không có transaction riêng** nào được mở.
- `sendConfirmationEmail()` có `@Async` nhưng vẫn **chạy đồng bộ**, làm API chậm 800 ms.
- Một method `private` có `@Transactional` **không có transaction**, và không có cảnh báo nào.

### 1.2 AOP và proxy là gì

**AOP** (Aspect-Oriented Programming) là cách tách các **mối quan tâm cắt ngang** (cross-cutting concern) như transaction, log, bảo mật, cache ra khỏi code nghiệp vụ, viết chúng một lần ở dạng **aspect**, rồi khai báo chúng áp dụng vào đâu.

**Spring AOP** thực hiện điều đó bằng **proxy**: thay vì đưa cho bạn bean thật, container đưa một object **đứng thay** bean. Mọi lời gọi từ bên ngoài đi qua proxy; proxy chạy phần việc chung (mở transaction), gọi method thật, rồi chạy phần kết thúc (commit hoặc rollback).

Hình dung thư ký của một giám đốc. Mọi cuộc hẹn từ bên ngoài đều qua thư ký: thư ký ghi sổ, kiểm tra lịch, chuẩn bị tài liệu, rồi mới cho vào gặp giám đốc, sau đó ghi biên bản. Nhưng khi giám đốc **tự nói với chính mình** "mình sẽ làm việc X", không có thư ký nào chen vào. Phép so sánh đúng ở đúng chỗ đó: lời gọi `this.method()` không đi qua proxy.

```text
 OrderController ----> [ Proxy của OrderService ] ----> OrderService (bean thật)
                        mở transaction                 placeOrder() {
                        gọi method thật  ------------>     this.reserveStock();  <- KHÔNG qua proxy
                        commit / rollback               }
```

### 1.3 Dùng để làm gì

- **Transaction** (`@Transactional`).
- **Chạy bất đồng bộ** (`@Async`).
- **Cache** (`@Cacheable`, `@CacheEvict`).
- **Bảo mật cấp method** (`@PreAuthorize`).
- **Aspect tự viết**: đo thời gian, audit log, retry, giới hạn tần suất.

### 1.4 Vì sao Spring dùng proxy (và các lựa chọn khác)

| Cách áp dụng cross-cutting concern | Ưu điểm | Nhược điểm |
|---|---|---|
| Viết tay trong từng method | Rõ ràng | Lặp code, dễ quên |
| Decorator tự viết | Không cần framework | Phải viết lớp bọc cho từng interface |
| **Spring AOP (proxy lúc chạy)** | Không cần công cụ build đặc biệt, khai báo bằng annotation | Chỉ áp dụng cho lời gọi đi qua proxy, chỉ cho bean, chỉ cho method |
| AspectJ (dệt vào bytecode lúc build/nạp class) | Áp dụng được cả lời gọi nội bộ, field, constructor | Cần cấu hình build/agent, phức tạp hơn |

**Khi nào không nên tự viết aspect:** logic chỉ áp dụng cho một hai chỗ (gọi thẳng cho rõ ràng), hoặc logic nghiệp vụ quan trọng (đặt ẩn trong aspect khiến người đọc code không thấy).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) và [OOP trong Java](java-oop-fundamentals) (interface, kế thừa).

- **Mục 2**: thuật ngữ (aspect, advice, pointcut, join point, proxy...).
- **Mục 3**: Spring tạo proxy khi nào và loại nào; vì sao self-invocation, `private`, `final` bị bỏ qua.
- **Mục 4**: viết một aspect đo thời gian; sửa ba lỗi của ShopNow.
- **Mục 5–6**: các bẫy; chọn Spring AOP hay AspectJ.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn đoán được khi nào một annotation dựa trên proxy có tác dụng, và sửa được lỗi self-invocation theo nhiều cách.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa thuật ngữ AOP và proxy.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Cross-cutting concern** | Việc chung lặp lại ở nhiều nơi, không thuộc nghiệp vụ | Transaction, log, bảo mật |
| **Aspect** | Module chứa một cross-cutting concern | `TimingAspect` |
| **Join point** | Điểm có thể chen vào; với Spring AOP chỉ là **lần gọi method** | Gọi `OrderService.placeOrder()` |
| **Pointcut** | Biểu thức chọn join point nào được áp dụng | `@annotation(Timed)` |
| **Advice** | Đoạn code chạy tại join point: before, after, around... | Đo thời gian quanh method |
| **Proxy** | Object đứng thay bean, chạy advice rồi gọi bean thật | Proxy của `OrderService` |
| **JDK dynamic proxy** | Proxy tạo lúc chạy, cài đặt **interface** của bean | Bean implement `PaymentClient` |
| **CGLIB proxy** | Proxy tạo lúc chạy bằng cách **sinh class con** của bean | Bean không có interface |
| **Self-invocation** | Method của bean gọi method khác của chính nó qua `this` | `this.reserveStock()` |
| **Weaving** | Quá trình gắn aspect vào code (lúc chạy với Spring AOP, lúc build/nạp class với AspectJ) | |

**Mô hình tư duy:** annotation dựa trên proxy chỉ có tác dụng khi lời gọi **đi qua cửa của proxy**. Hỏi hai câu: (1) object nhận lời gọi có phải proxy không (bean do container quản lý, được tiêm vào)? (2) proxy có **chặn được** method này không (public, không `final`, không gọi qua `this`)?

## 3. Cơ chế hoạt động

Mục này giải thích Spring tạo proxy lúc nào, loại nào, và vì sao ba lỗi ở mục 1.1 xảy ra.

### 3.1 Proxy được tạo khi nào

Như bài vòng đời bean đã nói, proxy được tạo ở bước `BeanPostProcessor` **sau khởi tạo**:

1. Container tạo bean `OrderService` thật, tiêm phụ thuộc, chạy `@PostConstruct`.
2. Bộ tạo proxy (một `BeanPostProcessor`) xem bean này có method nào khớp với aspect nào không (có `@Transactional`, `@Async`, khớp pointcut của aspect tự viết...).
3. Có: tạo proxy bọc bean thật, và **đăng ký proxy** làm bean trong container.
4. Mọi nơi được tiêm `OrderService` (controller, bean khác) nhận **proxy**, không nhận bean thật.

Chi tiết hơn về bước 2 và 3 (rút gọn):

- Bộ tạo proxy chính là `AnnotationAwareAspectJAutoProxyCreator`, được Spring Boot đăng ký tự động. Nó gom mọi **advisor** trong container. Một advisor là cặp *pointcut* (method nào bị chặn) và *advice* (làm gì khi chặn). Advisor đến từ hai nguồn: các class `@Aspect` bạn viết, và các advisor hạ tầng của Spring (transaction cho `@Transactional`, cache cho `@Cacheable`...).
- Với mỗi bean, nó lọc ra các advisor áp dụng được. Có ít nhất một thì tạo **một** proxy duy nhất mang **chuỗi** các advice theo thứ tự; bean có cả `@Transactional` lẫn `@Timed` vẫn chỉ có một lớp proxy.
- Một số tính năng dùng post-processor riêng nhưng cùng ý tưởng (ví dụ `@Async` thêm advisor của mình vào proxy đã có, hoặc tạo proxy mới nếu chưa có).
- Lúc chạy, mỗi lời gọi trên proxy dựng một đối tượng "lời gọi" và đi lần lượt qua từng advice; advice gọi `proceed()` để chuyển cho advice kế tiếp, advice cuối gọi method thật. Chi phí mỗi lời gọi rất nhỏ, chỉ đáng kể khi method bị gọi hàng triệu lần trong vòng lặp nóng.

### 3.2 JDK dynamic proxy và CGLIB

| | JDK dynamic proxy | CGLIB |
|---|---|---|
| Cách tạo | Class mới cài đặt các interface của bean | Class con của class bean |
| Yêu cầu | Bean phải có interface | Class và method không được `final` |
| Kiểu của proxy | Chỉ là kiểu interface | Là kiểu class của bean |
| Tiêm theo class cụ thể | Lỗi (proxy không phải class đó) | Được |

Spring Boot mặc định dùng **CGLIB** cho mọi bean (`spring.aop.proxy-target-class=true` từ Boot 2.0), để tiêm theo class cụ thể vẫn chạy.

Với CGLIB, proxy là class con **override** các method của bean: method override gọi advice rồi gọi `super`. Hệ quả:

- Method `final` không override được → proxy không chặn được → annotation bị bỏ qua.
- Class `final` không tạo class con được → không tạo được proxy (Spring báo lỗi lúc khởi động).
- Method `private` không override được → bị bỏ qua. Method `static` cũng vậy.
- Nên đặt annotation dựa trên proxy trên method **public**.

Một chi tiết ít người biết của proxy CGLIB: Spring tạo object proxy **không qua constructor** (dùng thư viện Objenesis), để constructor của bạn không bị chạy hai lần. Vì vậy mọi **field** của object proxy đều là `null` hoặc 0; chỉ bean thật bên trong mới có giá trị. Code bên ngoài đọc trực tiếp một field `public` của bean (`orderService.config`) sẽ đọc field của **proxy** và nhận `null`. Đây là thêm một lý do để field luôn `private` và truy cập qua method.

### 3.3 Vì sao self-invocation không đi qua proxy

Theo dõi lời gọi `orderController → orderService.placeOrder()`:

1. `orderController` giữ tham chiếu tới **proxy**. Gọi `placeOrder()` trên proxy.
2. Proxy chạy advice cho `placeOrder()` (nếu có), rồi gọi `placeOrder()` trên **bean thật**.
3. Trong bean thật, `this` là **bean thật**, không phải proxy.
4. `this.reserveStock()` gọi thẳng method của bean thật. Proxy không biết lời gọi này tồn tại, advice của `reserveStock()` (transaction mới, `@Async`) **không chạy**.

```text
 controller --> proxy.placeOrder()  [advice của placeOrder chạy]
                   |
                   v
               target.placeOrder()
                   |  this.reserveStock()   <- this = target, không qua proxy
                   v
               target.reserveStock()        [advice của reserveStock KHÔNG chạy]
```

Đây là lỗi `REQUIRES_NEW` và `@Async` ở mục 1.1. Không có cảnh báo nào, vì về mặt Java mọi thứ đều hợp lệ.

### 3.4 Thứ tự nhiều advice

Một method có thể có nhiều advice cùng lúc (transaction, cache, aspect đo thời gian). Spring xếp chúng thành chuỗi theo `@Order` (số nhỏ chạy ngoài cùng). Thứ tự quan trọng: aspect đo thời gian đặt **ngoài** transaction thì đo cả thời gian commit; đặt **trong** thì không.

Advisor transaction của Spring mặc định có độ ưu tiên thấp nhất (`Ordered.LOWEST_PRECEDENCE`), tức nằm **trong cùng**, gần method thật nhất; aspect tự viết không khai báo `@Order` cũng có độ ưu tiên thấp nhất, và thứ tự giữa hai bên khi đó không được đảm bảo. Muốn chắc chắn, đặt `@Order` cho aspect của bạn, hoặc đổi thứ tự của transaction bằng `@EnableTransactionManagement(order = ...)`.

Thứ tự còn quyết định **ai thấy exception gì**: aspect retry đặt **ngoài** transaction thì mỗi lần thử là một transaction mới (đúng); đặt **trong** thì retry chạy lại bên trong transaction đã hỏng sau lỗi (sai, bài Khoá trong database, mục retry).

### 3.5 Spring AOP chặn được gì, và khi nào cần AspectJ thật

Spring AOP chỉ hiểu **một loại điểm chặn**: lời gọi method public (hoặc protected, với CGLIB) **đi qua proxy** trên một **bean** Spring. Pointcut được viết bằng cú pháp của AspectJ, các dạng hay dùng:

| Biểu thức | Chặn |
|---|---|
| `execution(public * com.shopnow..service..*(..))` | Mọi method public trong các package `service` |
| `within(com.shopnow.order..*)` | Mọi method của các class trong package `order` và con |
| `@annotation(com.shopnow.Timed)` | Method có annotation `@Timed` |
| `@within(org.springframework.stereotype.Service)` | Mọi method của class có `@Service` |
| `bean(*Client)` | Mọi bean có tên kết thúc bằng `Client` (riêng của Spring AOP) |

Những gì Spring AOP **không** chặn được: lời gọi nội bộ (`this.method()`), method `private`, `final`, `static`, constructor, truy cập field, object không phải bean (tạo bằng `new`). **AspectJ thật** chặn được tất cả những thứ đó vì nó sửa bytecode trực tiếp, lúc biên dịch (compile-time weaving) hoặc lúc nạp class (load-time weaving, cần agent JVM). Đổi lại là thêm bước build hoặc agent, và hành vi khó đoán hơn với người đọc code. Phần lớn ứng dụng Spring không cần AspectJ thật; khi gặp giới hạn self-invocation, tách bean (mục 4.2) đơn giản hơn nhiều.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây viết một aspect thật và sửa ba lỗi của ShopNow.

### 4.1 Viết aspect đo thời gian

Đoạn code dưới đây tạo annotation `@Timed` và một aspect `@Around` ghi metric cho mọi method có annotation đó. Cần starter `spring-boot-starter-aop`.

```java
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Timed { String value(); }

@Aspect
@Component
public class TimingAspect {
    private final MeterRegistry metrics;

    public TimingAspect(MeterRegistry metrics) { this.metrics = metrics; }

    @Around("@annotation(timed)")                         // pointcut: method có @Timed
    public Object time(ProceedingJoinPoint pjp, Timed timed) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();                         // gọi method thật (hoặc advice kế tiếp)
        } finally {
            metrics.timer(timed.value()).record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
        }
    }
}

@Service
public class OrderService {
    @Timed("order.place")
    public Order placeOrder(CreateOrderRequest req) { ... }
}
```

`@Around` là loại advice mạnh nhất: chạy trước, quyết định có gọi `proceed()` hay không, chạy sau, bắt được exception. Các loại khác (`@Before`, `@AfterReturning`, `@AfterThrowing`, `@After`) dùng khi chỉ cần một thời điểm.

### 4.2 Sửa self-invocation: tách sang bean khác

Cách rõ ràng nhất là đưa method cần proxy sang một bean khác, để lời gọi đi qua proxy của bean đó:

```java
@Service
public class OrderService {
    private final StockReservationService stock;              // bean khác -> được tiêm proxy

    public OrderService(StockReservationService stock) { this.stock = stock; }

    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        Order order = orders.save(Order.from(req));
        stock.reserve(order);                                 // đi qua proxy: REQUIRES_NEW có tác dụng
        return order;
    }
}

@Service
public class StockReservationService {
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void reserve(Order order) { ... }
}

@Service
public class NotificationService {
    @Async
    public void sendConfirmationEmail(Order order) { ... }   // gọi từ bean khác thì chạy bất đồng bộ
}
```

Việc tách thường còn làm thiết kế rõ hơn: giữ chỗ tồn kho và gửi email là trách nhiệm riêng.

### 4.3 Các cách khác khi không muốn tách class

Đoạn code dưới đây dùng `TransactionTemplate`: quản lý transaction bằng code, không phụ thuộc proxy.

```java
@Service
public class OrderService {
    private final TransactionTemplate requiresNew;

    public OrderService(PlatformTransactionManager tm) {
        this.requiresNew = new TransactionTemplate(tm);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void placeOrder(...) {
        requiresNew.executeWithoutResult(status -> reserveStockInternal(order));  // transaction riêng, rõ ràng
    }
}
```

Hai cách còn lại (ít khuyến khích hơn): tiêm chính bean của mình bằng `@Lazy` để gọi qua proxy, hoặc bật `exposeProxy` và dùng `AopContext.currentProxy()`. Cả hai làm code khó đọc và phụ thuộc chặt vào cơ chế proxy.

### 4.4 Aspect ghi log method chậm cho cả tầng service

Đội vận hành muốn biết method nghiệp vụ nào chạy chậm hơn 500 ms, kèm tham số, mà không sửa từng method. Một aspect dựa trên pointcut theo package:

```java
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)                         // ngoài cùng: đo cả thời gian commit
public class SlowCallAspect {
    private static final Logger log = LoggerFactory.getLogger(SlowCallAspect.class);
    private static final long THRESHOLD_MS = 500;

    @Around("execution(public * com.shopnow..service..*(..))")
    public Object logIfSlow(ProceedingJoinPoint pjp) throws Throwable {
        long start = System.nanoTime();
        try {
            return pjp.proceed();
        } finally {
            long ms = (System.nanoTime() - start) / 1_000_000;
            if (ms > THRESHOLD_MS) {
                log.warn("Chậm {} ms: {}({})", ms, pjp.getSignature().toShortString(),
                        summarize(pjp.getArgs()));        // không in nguyên object có dữ liệu cá nhân
            }
        }
    }

    private static String summarize(Object[] args) {
        return Arrays.stream(args)
                .map(a -> a == null ? "null" : a.getClass().getSimpleName())
                .collect(Collectors.joining(", "));
    }
}
```

Các điểm quyết định:

1. **Pointcut theo package** thay vì annotation: áp dụng cho mọi service hiện có và sau này mà không cần ai nhớ thêm annotation. Đổi lại phải cẩn thận để pointcut không chặn nhầm (ví dụ chính package chứa aspect).
2. **`@Order(HIGHEST_PRECEDENCE)`** đặt aspect ngoài transaction (mục 3.4), nên thời gian đo gồm cả commit, đúng với thời gian người dùng chờ.
3. **Chỉ ghi tên kiểu tham số**: in nguyên `CreateOrderRequest` có thể làm lộ địa chỉ, số điện thoại vào log.
4. **Không bắt rồi nuốt exception**: `finally` ghi log rồi để exception đi tiếp như bình thường.
5. Với method được gọi từ chính class của nó, aspect **không** chạy (mục 3.3); log chậm chỉ phản ánh lời gọi từ bên ngoài bean.

### 4.5 Test aspect

Hai mức test cho aspect:

```java
// 1. Unit test: dựng proxy bằng tay, không cần Spring context
@Test
void recordsTimerForTimedMethod() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    AspectJProxyFactory factory = new AspectJProxyFactory(new FakeOrderService());
    factory.addAspect(new TimingAspect(registry));
    FakeOrderService proxy = factory.getProxy();

    proxy.placeOrder(sampleRequest());

    assertThat(registry.get("order.place").timer().count()).isEqualTo(1);
}

// 2. Integration test: khẳng định bean thật sự là proxy và annotation có tác dụng
@SpringBootTest
class OrderServiceProxyTest {
    @Autowired OrderService orderService;

    @Test
    void orderServiceIsProxied() {
        assertThat(AopUtils.isAopProxy(orderService)).isTrue();
        assertThat(AopUtils.isCglibProxy(orderService)).isTrue();
    }
}
```

Test thứ hai bắt được các lỗi ở mục 3.2 mà không test nghiệp vụ nào bắt được: ai đó thêm `final` vào class hoặc method, hay chuyển annotation sang method `private`, khiến proxy không còn chặn được. Với `@Async`, test tương tự khẳng định method chạy trên thread khác (so sánh tên thread trong method với thread của test).

## 5. Bẫy thường gặp và sự cố

Mọi bẫy dưới đây đều có chung triệu chứng: annotation "không chạy" mà không có lỗi nào.

### 5.1 Self-invocation

- **Triệu chứng:** `@Transactional`, `@Async`, `@Cacheable` không có tác dụng khi gọi từ method khác trong cùng class.
- **Nguyên nhân:** lời gọi qua `this` không đi qua proxy.
- **Cách phát hiện:** log transaction (`logging.level.org.springframework.transaction=debug`) không thấy transaction mới; log tên thread cho thấy `@Async` chạy cùng thread.
- **Cách sửa:** tách bean, `TransactionTemplate`, hoặc AspectJ.

### 5.2 Annotation trên method `private`, `final`, `static`

- **Triệu chứng:** như trên, kể cả khi gọi từ bean khác.
- **Nguyên nhân:** CGLIB không override được các method này.
- **Cách sửa:** đặt annotation trên method public, không `final`. Lưu ý Kotlin: class và method mặc định `final` (dùng plugin `kotlin-spring` để mở).

### 5.3 Object không phải bean

- **Triệu chứng:** annotation không có tác dụng trên object tạo bằng `new`.
- **Nguyên nhân:** chỉ bean do container quản lý mới được bọc proxy.
- **Cách sửa:** để container tạo và tiêm object đó.

:::pitfall So sánh hoặc ép kiểu bean với class cụ thể
Khi dùng JDK dynamic proxy (bean có interface và tắt `proxy-target-class`), proxy chỉ là kiểu interface: tiêm theo class cụ thể báo lỗi "is expected to be of type ... but was actually of type jdk.proxy". Với CGLIB, `bean.getClass()` trả class con kiểu `OrderService$$SpringCGLIB$$0`. Code dựa trên `getClass()` (so sánh, log, reflection) cần dùng `AopUtils.getTargetClass()`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Spring AOP hay AspectJ:**

| Tiêu chí | Spring AOP (proxy) | AspectJ (dệt bytecode) |
|---|---|---|
| Lời gọi nội bộ (`this.x()`) | Không chặn được | Chặn được |
| Method `private`/`final`, constructor, field | Không | Có |
| Đối tượng không phải bean | Không | Có |
| Cấu hình | Chỉ cần starter | Cần compiler hoặc agent lúc nạp class |
| Hiệu năng | Thêm một lớp gọi qua proxy | Gần như không thêm chi phí |
| Hợp khi | Đa số ứng dụng Spring | Cần chặn mọi lời gọi, kể cả nội bộ |

**Có nên tự viết aspect:**

| Nên | Không nên |
|---|---|
| Đo thời gian, audit log, metric | Logic nghiệp vụ (tính giá, kiểm tra tồn kho) |
| Logic áp dụng cho nhiều bean theo cùng quy tắc | Chỉ một hai chỗ dùng |
| Có annotation rõ ràng đánh dấu nơi áp dụng | Pointcut rộng kiểu "mọi method trong package" khó đoán |

## 7. Góc phỏng vấn

Câu AOP thường đi kèm với câu "vì sao `@Transactional` không chạy".

:::interview "Spring AOP hoạt động thế nào? JDK dynamic proxy khác CGLIB ra sao?"
Spring AOP dựa trên proxy tạo lúc chạy, ở bước `BeanPostProcessor` sau khởi tạo; container tiêm proxy thay cho bean thật. Join point chỉ là lần gọi method. JDK dynamic proxy cài đặt interface, chỉ chặn method của interface; CGLIB sinh class con, chặn được method của class nhưng không với `final`/`private`/`static`. Boot mặc định dùng CGLIB. Điểm cộng: giải thích aspect, pointcut, advice và thứ tự advice với `@Order`.
:::

:::interview "Vì sao gọi method @Transactional từ chính class đó không có tác dụng?"
Lời gọi `this.method()` đi thẳng vào bean thật, không qua proxy, nên advice transaction không chạy; tương tự với `@Async`, `@Cacheable`. Cách sửa: tách method sang bean khác (rõ ràng nhất), dùng `TransactionTemplate`, tự tiêm qua `@Lazy`, `AopContext.currentProxy()`, hoặc AspectJ. Bị trừ điểm: chỉ nói "phải là method public" mà không nêu được cơ chế proxy.
:::

## Key takeaways

- `@Transactional`, `@Async`, `@Cacheable` hoạt động nhờ proxy bọc bean; container tiêm proxy thay bean thật.
- Proxy được tạo sau `@PostConstruct`, ở bước `BeanPostProcessor` sau khởi tạo.
- JDK dynamic proxy cài đặt interface; CGLIB sinh class con và là mặc định của Spring Boot.
- CGLIB không chặn được method `private`, `final`, `static`; đặt annotation trên method public.
- Gọi `this.method()` không qua proxy; tách sang bean khác hoặc dùng `TransactionTemplate`.
