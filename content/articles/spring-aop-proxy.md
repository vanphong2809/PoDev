---
id: art-spring-aop-proxy
slug: spring-aop-proxy
title: "Spring AOP và proxy: JDK dynamic proxy, CGLIB và bẫy self-invocation"
summary: "AOP giải quyết vấn đề gì, Spring tạo proxy quanh bean ra sao (JDK dynamic proxy và CGLIB), aspect/pointcut/advice là gì, và vì sao gọi @Transactional, @Async từ chính class đó không có tác dụng."
topic: spring
subtopic: "AOP"
level: intermediate
readTimeMin: 22
tags: [spring-aop, proxy, cglib, dynamic-proxy, aspect, self-invocation]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-12, q-spring-13]
relatedArticles: [spring-bean-scope-lifecycle, spring-transactional, spring-boot-autoconfiguration, spring-application-context-internals, spring-validation, spring-cache-abstraction]
---

`@Transactional`, `@Async`, `@Cacheable`, `@PreAuthorize`, `@Retryable`: những annotation mạnh nhất của Spring đều hoạt động bằng **một cơ chế duy nhất**, đó là proxy.

Hiểu proxy là hiểu ba điều: vì sao các annotation này có lúc "không chạy", vì sao method `private` hay `final` bị bỏ qua, và vì sao gọi method trong cùng class là bẫy kinh điển nhất của Spring. Đây là kiến thức bắt buộc trước khi học sâu về `@Transactional`.

## 1. Tổng quan: AOP và proxy là gì và tại sao cần

Mục này trả lời ba câu hỏi: AOP giải quyết vấn đề gì, proxy liên quan tới AOP thế nào, và vì sao bạn cần biết điều đang diễn ra phía sau annotation.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** có nhiều việc lặp lại ở mọi method service:

- mở và đóng transaction;
- đo thời gian xử lý;
- ghi audit log "ai đã làm gì";
- kiểm tra quyền.

Nếu viết tay những việc này ở từng method, code nghiệp vụ bị chìm giữa code phụ. Chỉ cần quên ở một chỗ là sai.

Đội chuyển sang dùng annotation, và gặp ba lỗi khó hiểu:

- **Transaction riêng không được mở.** Method `placeOrder()` gọi `this.reserveStock()`, method này có `@Transactional(propagation = REQUIRES_NEW)`. Nhưng log cho thấy **không có transaction riêng** nào được mở.
- **`@Async` vẫn chạy đồng bộ.** `sendConfirmationEmail()` có `@Async`, nhưng vẫn **chạy trên cùng thread**, làm API chậm thêm 800 ms.
- **Method `private` không có transaction.** Một method `private` có `@Transactional` chạy mà **không có transaction**, và không có cảnh báo nào.

### 1.2 AOP và proxy là gì

**Cross-cutting concern** (mối quan tâm cắt ngang) là những việc chung, lặp lại ở rất nhiều method nhưng không thuộc về nghiệp vụ: transaction, log, bảo mật, cache.

**AOP** (Aspect-Oriented Programming) là cách tách các việc đó ra khỏi code nghiệp vụ. Bạn viết mỗi việc **một lần** dưới dạng một **aspect**, rồi khai báo aspect đó áp dụng vào những method nào.

**Spring AOP** thực hiện AOP bằng **proxy**. Thay vì đưa cho bạn bean thật, container đưa một object **đứng thay** bean. Mỗi lời gọi từ bên ngoài đi qua proxy theo ba bước:

1. Proxy chạy phần việc chung ở đầu, ví dụ mở transaction.
2. Proxy gọi method thật của bean.
3. Proxy chạy phần kết thúc, ví dụ commit hoặc rollback.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới thư ký của một giám đốc. Mọi cuộc hẹn từ bên ngoài đều qua thư ký: thư ký ghi sổ, kiểm tra lịch, chuẩn bị tài liệu, rồi mới cho khách vào gặp giám đốc, và ghi biên bản sau đó.

Nhưng khi giám đốc **tự nói với chính mình** "mình sẽ làm việc X", không có thư ký nào chen vào được. Phép so sánh này đúng ở chính điểm quan trọng nhất: lời gọi `this.method()` không đi qua proxy.

```text
 OrderController ----> [ Proxy của OrderService ] ----> OrderService (bean thật)
                        mở transaction                 placeOrder() {
                        gọi method thật  ------------>     this.reserveStock();  <- KHÔNG qua proxy
                        commit / rollback               }
```

### 1.3 Dùng để làm gì

- **Transaction:** `@Transactional`.
- **Chạy bất đồng bộ:** `@Async`.
- **Cache:** `@Cacheable`, `@CacheEvict`.
- **Bảo mật cấp method:** `@PreAuthorize`.
- **Aspect tự viết:** đo thời gian, audit log, retry, giới hạn tần suất.

### 1.4 Vì sao Spring dùng proxy (và các lựa chọn khác)

| Cách áp dụng cross-cutting concern | Ưu điểm | Nhược điểm |
|---|---|---|
| Viết tay trong từng method | Rõ ràng | Lặp code, dễ quên |
| Decorator tự viết | Không cần framework | Phải viết lớp bọc cho từng interface |
| **Spring AOP (proxy lúc chạy)** | Không cần công cụ build đặc biệt, khai báo bằng annotation | Chỉ áp dụng cho lời gọi đi qua proxy, chỉ cho bean, chỉ cho method |
| AspectJ (dệt vào bytecode lúc build/nạp class) | Áp dụng được cả lời gọi nội bộ, field, constructor | Cần cấu hình build/agent, phức tạp hơn |

**Khi nào không nên tự viết aspect:**

- Logic chỉ áp dụng cho một hai chỗ. Gọi thẳng trong code rõ ràng hơn.
- Logic nghiệp vụ quan trọng. Đặt nó ẩn trong aspect khiến người đọc code không thấy nó tồn tại.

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

**Mô hình tư duy:** annotation dựa trên proxy chỉ có tác dụng khi lời gọi **đi qua cửa của proxy**. Mỗi khi một annotation "không chạy", hãy hỏi hai câu:

1. **Object nhận lời gọi có phải proxy không?** Nó phải là bean do container quản lý, và được tiêm vào chỗ gọi.
2. **Proxy có chặn được method này không?** Method phải public, không `final`, và không được gọi qua `this`.

## 3. Cơ chế hoạt động

Mục này giải thích Spring tạo proxy lúc nào, loại nào, và vì sao ba lỗi ở mục 1.1 xảy ra.

### 3.1 Proxy được tạo khi nào

Như bài vòng đời bean đã nói, proxy được tạo ở bước `BeanPostProcessor` **sau khởi tạo**. Cụ thể:

1. Container tạo bean `OrderService` thật, tiêm phụ thuộc, chạy `@PostConstruct`.
2. Bộ tạo proxy (bản thân nó là một `BeanPostProcessor`) xem bean này có method nào cần chặn không: có `@Transactional`, có `@Async`, hay khớp pointcut của một aspect tự viết.
3. Nếu có, nó tạo proxy bọc bean thật, và **đăng ký proxy** làm bean trong container thay cho bean thật.
4. Mọi nơi được tiêm `OrderService` (controller, bean khác) đều nhận **proxy**, không nhận bean thật.

#### Bên trong bước 2 và 3

**Ai tạo proxy.** Bộ tạo proxy chính là `AnnotationAwareAspectJAutoProxyCreator`, được Spring Boot đăng ký tự động. Nó gom mọi **advisor** có trong container.

Một advisor là một cặp gồm *pointcut* (method nào bị chặn) và *advice* (làm gì khi chặn). Advisor đến từ hai nguồn:

- các class `@Aspect` do bạn viết;
- các advisor hạ tầng của Spring, ví dụ advisor transaction cho `@Transactional`, advisor cache cho `@Cacheable`.

**Một bean, một proxy.** Với mỗi bean, bộ tạo proxy lọc ra các advisor áp dụng được. Nếu có ít nhất một, nó tạo **một** proxy duy nhất mang **chuỗi** các advice xếp theo thứ tự. Bean có cả `@Transactional` lẫn `@Timed` vẫn chỉ có một lớp proxy, không phải hai lớp lồng nhau.

**Một số tính năng có post-processor riêng**, nhưng cùng ý tưởng. Ví dụ `@Async` thêm advisor của nó vào proxy đã có, hoặc tạo proxy mới nếu bean chưa có proxy.

**Lúc chạy.** Mỗi lời gọi trên proxy dựng một đối tượng đại diện cho "lời gọi" này, rồi cho nó đi lần lượt qua từng advice. Mỗi advice gọi `proceed()` để chuyển sang advice kế tiếp; advice cuối cùng gọi method thật.

Chi phí của mỗi lần đi qua proxy rất nhỏ. Nó chỉ đáng kể khi method bị gọi hàng triệu lần trong một vòng lặp nóng.

### 3.2 JDK dynamic proxy và CGLIB

| | JDK dynamic proxy | CGLIB |
|---|---|---|
| Cách tạo | Class mới cài đặt các interface của bean | Class con của class bean |
| Yêu cầu | Bean phải có interface | Class và method không được `final` |
| Kiểu của proxy | Chỉ là kiểu interface | Là kiểu class của bean |
| Tiêm theo class cụ thể | Lỗi (proxy không phải class đó) | Được |

Spring Boot mặc định dùng **CGLIB** cho mọi bean (`spring.aop.proxy-target-class=true` từ Boot 2.0). Lý do: với CGLIB, code tiêm bean theo class cụ thể (ví dụ `OrderService` thay vì một interface) vẫn chạy được.

#### Giới hạn của CGLIB

Với CGLIB, proxy là một class con **override** các method của bean. Method override chạy advice, rồi gọi `super` để vào method thật. Cơ chế này kéo theo bốn hệ quả:

- **Method `final`** không override được, nên proxy không chặn được, và annotation bị bỏ qua.
- **Class `final`** không tạo được class con, nên không tạo được proxy. Spring báo lỗi ngay lúc khởi động.
- **Method `private`** cũng không override được, nên bị bỏ qua. Method `static` cũng vậy.
- Vì vậy, hãy đặt annotation dựa trên proxy trên method **public**.

#### Field của proxy luôn rỗng

Một chi tiết ít người biết: Spring tạo object proxy CGLIB **không qua constructor** (nhờ thư viện Objenesis), để constructor của bạn không bị chạy hai lần.

Hệ quả là mọi **field** của object proxy đều là `null` hoặc 0. Chỉ bean thật nằm bên trong mới có giá trị.

Giả sử code bên ngoài đọc trực tiếp một field `public` của bean, kiểu `orderService.config`. Nó đang đọc field của **proxy**, nên nhận về `null`. Đây là thêm một lý do để field luôn `private` và chỉ truy cập qua method.

### 3.3 Vì sao self-invocation không đi qua proxy

Theo dõi lời gọi `orderController → orderService.placeOrder()`:

1. `orderController` giữ tham chiếu tới **proxy**, và gọi `placeOrder()` trên proxy.
2. Proxy chạy advice của `placeOrder()` (nếu có), rồi gọi `placeOrder()` trên **bean thật**.
3. Bên trong bean thật, `this` là chính **bean thật**, không phải proxy.
4. `this.reserveStock()` vì thế gọi thẳng method của bean thật. Proxy hoàn toàn không biết lời gọi này tồn tại, nên advice của `reserveStock()` (transaction mới, `@Async`) **không chạy**.

```text
 controller --> proxy.placeOrder()  [advice của placeOrder chạy]
                   |
                   v
               target.placeOrder()
                   |  this.reserveStock()   <- this = target, không qua proxy
                   v
               target.reserveStock()        [advice của reserveStock KHÔNG chạy]
```

Đây chính là lỗi `REQUIRES_NEW` và lỗi `@Async` ở mục 1.1. Không có cảnh báo nào, vì về mặt ngôn ngữ Java, mọi thứ đều hợp lệ.

### 3.4 Thứ tự nhiều advice

Một method có thể có nhiều advice cùng lúc: transaction, cache, aspect đo thời gian. Spring xếp chúng thành một chuỗi theo `@Order`: số nhỏ hơn chạy **ngoài** cùng.

Thứ tự này ảnh hưởng tới kết quả. Ví dụ với aspect đo thời gian:

- đặt **ngoài** transaction: thời gian đo được gồm cả thời gian commit;
- đặt **trong** transaction: thời gian commit không được tính.

**Thứ tự mặc định có thể không như bạn nghĩ.** Advisor transaction của Spring mặc định có độ ưu tiên thấp nhất (`Ordered.LOWEST_PRECEDENCE`), tức nằm **trong cùng**, sát method thật. Nhưng aspect tự viết không khai báo `@Order` cũng có độ ưu tiên thấp nhất. Khi hai bên bằng nhau, thứ tự giữa chúng không được đảm bảo.

Muốn chắc chắn, hãy đặt `@Order` cho aspect của bạn, hoặc đổi thứ tự của transaction bằng `@EnableTransactionManagement(order = ...)`.

**Thứ tự còn quyết định ai thấy exception gì.** Lấy ví dụ aspect retry:

- đặt **ngoài** transaction: mỗi lần thử lại chạy trong một transaction mới. Đây là cách đúng.
- đặt **trong** transaction: lần thử lại chạy bên trong chính transaction đã hỏng sau lỗi đầu tiên. Đây là cách sai (xem bài Khoá trong database, mục retry).

### 3.5 Spring AOP chặn được gì, và khi nào cần AspectJ thật

Spring AOP chỉ hiểu **một loại điểm chặn**: lời gọi method public (hoặc protected, khi dùng CGLIB) **đi qua proxy** của một **bean** Spring.

Pointcut được viết bằng cú pháp của AspectJ. Các dạng hay dùng:

| Biểu thức | Chặn |
|---|---|
| `execution(public * com.shopnow..service..*(..))` | Mọi method public trong các package `service` |
| `within(com.shopnow.order..*)` | Mọi method của các class trong package `order` và con |
| `@annotation(com.shopnow.Timed)` | Method có annotation `@Timed` |
| `@within(org.springframework.stereotype.Service)` | Mọi method của class có `@Service` |
| `bean(*Client)` | Mọi bean có tên kết thúc bằng `Client` (riêng của Spring AOP) |

**Những gì Spring AOP không chặn được:**

- lời gọi nội bộ qua `this.method()`;
- method `private`, `final`, `static`;
- constructor và truy cập field;
- object không phải bean, tức object tạo bằng `new`.

**AspectJ thật** chặn được tất cả những thứ trên, vì nó sửa thẳng bytecode. Việc sửa diễn ra lúc biên dịch (compile-time weaving), hoặc lúc nạp class (load-time weaving, cần một agent cho JVM).

Đổi lại, bạn phải thêm bước build hoặc agent, và hành vi của code khó đoán hơn với người đọc. Phần lớn ứng dụng Spring không cần AspectJ thật. Khi gặp giới hạn self-invocation, tách bean (mục 4.2) đơn giản hơn nhiều.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây viết một aspect thật và sửa ba lỗi của ShopNow.

### 4.1 Viết aspect đo thời gian

Đoạn code dưới đây tạo annotation `@Timed`, và một aspect `@Around` ghi metric thời gian cho mọi method có annotation đó. Project cần có starter `spring-boot-starter-aop`.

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

Cách đọc: pointcut `@annotation(timed)` chọn mọi method có `@Timed`, đồng thời đưa chính annotation đó vào tham số `timed` để lấy tên metric. `pjp.proceed()` là chỗ method thật được gọi.

`@Around` là loại advice mạnh nhất. Nó chạy được code trước method, tự quyết định có gọi `proceed()` hay không, chạy được code sau method, và bắt được exception.

Các loại advice khác dùng khi bạn chỉ cần một thời điểm: `@Before` (trước method), `@AfterReturning` (sau khi trả về bình thường), `@AfterThrowing` (khi ném exception), `@After` (sau cùng, trong mọi trường hợp).

### 4.2 Sửa self-invocation: tách sang bean khác

Cách rõ ràng nhất là chuyển method cần proxy sang một bean khác. Khi đó lời gọi đi qua proxy của bean kia, và annotation có tác dụng:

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

Giờ `stock.reserve(order)` là lời gọi tới một bean khác, đi qua proxy, nên `REQUIRES_NEW` mở transaction riêng. Tương tự, `sendConfirmationEmail` được gọi từ bean khác nên chạy bất đồng bộ.

Việc tách này thường còn làm thiết kế rõ hơn, vì giữ chỗ tồn kho và gửi email vốn là những trách nhiệm riêng.

### 4.3 Các cách khác khi không muốn tách class

Với transaction, có thể dùng `TransactionTemplate`: quản lý transaction bằng code, hoàn toàn không phụ thuộc proxy.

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

Còn hai cách nữa, ít được khuyến khích hơn:

- Tiêm chính bean của mình vào bản thân nó bằng `@Lazy`, rồi gọi qua tham chiếu đó (tức gọi qua proxy).
- Bật `exposeProxy`, rồi lấy proxy hiện tại bằng `AopContext.currentProxy()`.

Cả hai cách đều làm code khó đọc, và khiến code phụ thuộc chặt vào cơ chế proxy.

### 4.4 Aspect ghi log method chậm cho cả tầng service

Đội vận hành muốn biết method nghiệp vụ nào chạy chậm hơn 500 ms, kèm thông tin tham số, mà không phải sửa từng method. Một aspect với pointcut theo package làm được việc này:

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

1. **Pointcut theo package, thay vì theo annotation.** Aspect áp dụng cho mọi service hiện có và sau này, không cần ai nhớ thêm annotation. Đổi lại, phải cẩn thận để pointcut không chặn nhầm, ví dụ chặn cả package chứa chính aspect.
2. **`@Order(HIGHEST_PRECEDENCE)`** đặt aspect ở ngoài transaction (mục 3.4). Thời gian đo được vì thế gồm cả commit, đúng với thời gian người dùng phải chờ.
3. **Chỉ ghi tên kiểu của tham số.** In nguyên `CreateOrderRequest` có thể làm lộ địa chỉ, số điện thoại vào log.
4. **Không bắt rồi nuốt exception.** Khối `finally` ghi log rồi để exception đi tiếp như bình thường.
5. **Lời gọi nội bộ không được đo.** Với method được gọi từ chính class của nó, aspect **không** chạy (mục 3.3). Log chậm chỉ phản ánh các lời gọi từ bên ngoài bean.

### 4.5 Test aspect

Aspect nên được test ở hai mức: unit test kiểm tra logic của aspect, và integration test kiểm tra bean thật sự được bọc proxy.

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

Test thứ nhất dựng proxy bằng `AspectJProxyFactory`, nên chạy rất nhanh và kiểm tra được đúng logic ghi metric.

Test thứ hai bắt được những lỗi ở mục 3.2 mà không test nghiệp vụ nào bắt được. Ví dụ: ai đó thêm `final` vào class hoặc method, hay chuyển annotation sang method `private`, khiến proxy không còn chặn được.

Với `@Async`, viết test tương tự để khẳng định method chạy trên thread khác, bằng cách so sánh tên thread bên trong method với thread của test.

## 5. Bẫy thường gặp và sự cố

Mọi bẫy dưới đây đều có chung triệu chứng: annotation "không chạy" mà không có lỗi nào.

### 5.1 Self-invocation

- **Triệu chứng:** `@Transactional`, `@Async`, `@Cacheable` không có tác dụng khi gọi từ method khác trong cùng class.
- **Nguyên nhân:** lời gọi qua `this` không đi qua proxy.
- **Cách phát hiện:** bật log transaction (`logging.level.org.springframework.transaction=debug`) và thấy không có transaction mới được mở; log tên thread cho thấy method `@Async` chạy cùng thread với nơi gọi.
- **Cách sửa:** tách method sang bean khác; dùng `TransactionTemplate`; hoặc chuyển sang AspectJ.

### 5.2 Annotation trên method `private`, `final`, `static`

- **Triệu chứng:** annotation không có tác dụng, kể cả khi được gọi từ bean khác.
- **Nguyên nhân:** CGLIB không override được các method này, nên proxy không chặn được.
- **Cách phát hiện:** test `AopUtils.isAopProxy` như mục 4.5; một số IDE (IntelliJ) cũng cảnh báo annotation `@Transactional` trên method `private`.
- **Cách sửa:** đặt annotation trên method public, không `final`. Lưu ý với Kotlin: class và method mặc định là `final`, cần plugin `kotlin-spring` để tự mở chúng.

### 5.3 Object không phải bean

- **Triệu chứng:** annotation không có tác dụng trên object tạo bằng `new`.
- **Nguyên nhân:** chỉ bean do container quản lý mới được bọc proxy. Object tạo bằng `new` là object thường.
- **Cách phát hiện:** tìm chỗ `new` một class có `@Service`/`@Component`, hoặc có method mang annotation dựa trên proxy.
- **Cách sửa:** để container tạo object đó và tiêm vào nơi cần dùng.

:::pitfall So sánh hoặc ép kiểu bean với class cụ thể
Mỗi loại proxy gây ra một kiểu bất ngờ riêng:

- **Với JDK dynamic proxy** (bean có interface và `proxy-target-class` bị tắt), proxy chỉ là kiểu interface. Tiêm theo class cụ thể sẽ báo lỗi "is expected to be of type ... but was actually of type jdk.proxy".
- **Với CGLIB**, `bean.getClass()` trả về class con, dạng `OrderService$$SpringCGLIB$$0`.

Code nào dựa vào `getClass()` (để so sánh, ghi log, hay dùng reflection) nên dùng `AopUtils.getTargetClass()` để lấy class thật.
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

Câu hỏi về AOP thường đi kèm với câu "vì sao `@Transactional` không chạy".

:::interview "Spring AOP hoạt động thế nào? JDK dynamic proxy khác CGLIB ra sao?"
- **Cơ chế:** Spring AOP dựa trên proxy tạo lúc chạy, ở bước `BeanPostProcessor` sau khởi tạo. Container tiêm proxy thay cho bean thật. Join point chỉ là lần gọi method.
- **JDK dynamic proxy** cài đặt interface của bean, nên chỉ chặn được method của interface.
- **CGLIB** sinh class con của bean, chặn được method của class, nhưng không chặn được method `final`, `private`, `static`.
- Spring Boot mặc định dùng CGLIB.

Điểm cộng: giải thích được aspect, pointcut, advice, và thứ tự advice với `@Order`.
:::

:::interview "Vì sao gọi method @Transactional từ chính class đó không có tác dụng?"
- **Nguyên nhân:** lời gọi `this.method()` đi thẳng vào bean thật, không qua proxy, nên advice transaction không chạy. Điều tương tự xảy ra với `@Async`, `@Cacheable`.
- **Cách sửa, từ nên dùng tới ít nên dùng:** tách method sang bean khác (rõ ràng nhất); dùng `TransactionTemplate`; tự tiêm chính mình qua `@Lazy`; dùng `AopContext.currentProxy()`; hoặc chuyển sang AspectJ.

Bị trừ điểm: chỉ nói "phải là method public" mà không giải thích được cơ chế proxy.
:::

## Key takeaways

- `@Transactional`, `@Async`, `@Cacheable` hoạt động nhờ proxy bọc bean; container tiêm proxy thay bean thật.
- Proxy được tạo sau `@PostConstruct`, ở bước `BeanPostProcessor` sau khởi tạo.
- JDK dynamic proxy cài đặt interface; CGLIB sinh class con và là mặc định của Spring Boot.
- CGLIB không chặn được method `private`, `final`, `static`; đặt annotation trên method public.
- Gọi `this.method()` không qua proxy; tách sang bean khác hoặc dùng `TransactionTemplate`.
