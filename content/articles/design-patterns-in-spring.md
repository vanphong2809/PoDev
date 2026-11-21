---
id: art-design-patterns-in-spring
slug: design-patterns-in-spring
title: "Design pattern trong JDK và Spring: nhận diện và dùng đúng"
summary: "Nhận ra Decorator, Iterator, static factory trong JDK và Proxy, Template Method, Observer, Strategy trong Spring; hiểu đảm bảo và bẫy đi kèm: view không bất biến, event đồng bộ, chọn strategy lúc chạy."
topic: design-pattern
subtopic: "Patterns trong Spring"
level: intermediate
readTimeMin: 23
tags: [spring, jdk, proxy, template-method, observer, strategy, application-event, jdbc-template]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-05, q-design-pattern-20, q-design-pattern-21, q-design-pattern-27]
relatedArticles: [proxy-pattern, template-method-pattern, observer-pattern, extensible-design-patterns, hexagonal-architecture-spring, design-patterns-introduction]
---

Bạn dùng design pattern mỗi ngày mà có thể không để ý: `BufferedReader` là Decorator, `List.of()` là static factory, `@Transactional` là Proxy, `JdbcTemplate` là Template Method, `ApplicationEventPublisher` là Observer. Nhận ra pattern đứng sau một API giúp bạn đoán đúng nó hoạt động thế nào và **bẫy của nó nằm ở đâu**, thay vì học thuộc từng API. Phỏng vấn Middle và Senior hay hỏi "kể các pattern trong Spring" và "event của Spring đồng bộ hay bất đồng bộ"; câu trả lời tốt đi kèm hệ quả thực tế của từng pattern.

## 1. Tổng quan: nhận diện pattern trong framework là gì và tại sao cần

Mục này trả lời: vì sao biết tên pattern đứng sau một API lại giúp tránh lỗi, và bài này phủ những pattern nào.

### 1.1 Vấn đề cần giải quyết

Bốn lỗi thật ở **ShopNow** trong một quý, cả bốn đều do không nhận ra pattern:

- **"Danh sách bất biến" vẫn bị đổi.** `Cart.items()` trả về `Collections.unmodifiableList(items)`. Một lập trình viên tin rằng giá trị trả về là bản chụp, lưu nó vào hoá đơn; sau đó giỏ hàng thêm sản phẩm và hoá đơn cũng "tự" có thêm dòng.
- **Gửi email lỗi làm hỏng đặt hàng.** Đội dùng `@EventListener` để gửi email sau khi đặt hàng, tin rằng event "tự chạy nền". Khi server email lỗi, exception bay ngược về `placeOrder()`, transaction rollback, khách không đặt được hàng.
- **Rò rỉ connection.** Một báo cáo tự viết JDBC thuần, quên đóng `ResultSet` trong một nhánh lỗi. Sau hai ngày, connection pool cạn và cả service treo.
- **Strategy biến mất sau khi đổi tên class.** Code chọn cách tính phí bằng `Map<String, ShippingFeePolicy>` với key là tên bean. Ai đó đổi tên class `ExpressFee` thành `ExpressFeePolicy`, key đổi theo, và mọi đơn hoả tốc lỗi `NullPointerException` trên production.

### 1.2 Nhận diện pattern là gì

**Nhận diện pattern** là nhìn một API của JDK hay Spring và gọi được tên pattern GoF đứng sau nó. Tên pattern mang theo **cam kết** và **giới hạn**: biết `unmodifiableList` là một lớp bọc (view) thì biết nó không phải bản sao; biết event của Spring là Observer gọi lần lượt thì biết listener chạy cùng thread.

Giống như biết luật giao thông chung: sang một thành phố lạ, bạn chưa từng thấy ngã tư đó nhưng vẫn đoán đúng ý nghĩa của biển báo. Phép so sánh dừng ở chỗ: framework đôi khi "biến tấu" pattern (Template Method dạng callback), nên vẫn phải đọc tài liệu cho chi tiết.

| Pattern | Trong JDK | Trong Spring |
|---|---|---|
| Decorator | `BufferedInputStream`, `Collections.unmodifiableList` | `BeanPostProcessor` bọc bean |
| Adapter | `InputStreamReader`, `Arrays.asList` | `HandlerAdapter` của Spring MVC |
| Proxy | `java.lang.reflect.Proxy` | AOP: `@Transactional`, `@Cacheable`, `@Async` |
| Static factory / Factory | `List.of`, `Integer.valueOf` | `BeanFactory`, `FactoryBean` |
| Builder | `StringBuilder`, `HttpClient.newBuilder()` | `RestClient.builder()`, `UriComponentsBuilder` |
| Iterator | `Iterable`, `Iterator` | `Page`/`Slice` của Spring Data |
| Template Method | `AbstractList`, `HttpServlet.service()` | `JdbcTemplate`, `TransactionTemplate` (dạng callback) |
| Strategy | `Comparator` | Inject `List<T>`/`Map<String, T>`, `PlatformTransactionManager` |
| Observer | `java.util.Observer` (deprecated từ Java 9) | `ApplicationEventPublisher`, `@EventListener` |
| Chain of Responsibility | — | `SecurityFilterChain`, `HandlerInterceptor` |
| Composite | — | `CompositeCacheManager`, `CompositePropertySource` |

### 1.3 Dùng để làm gì

- **Debug nhanh**: thấy stack trace có `$$SpringCGLIB$$` là biết đang đi qua proxy; thấy listener chạy trong thread của request là biết event đồng bộ.
- **Đoán đúng hành vi**: view phản ánh thay đổi của dữ liệu gốc; template lo đóng tài nguyên.
- **Dùng lại điểm mở rộng của framework** thay vì tự viết lại: inject `List<T>` thay cho factory tự viết, `TransactionTemplate` thay cho `try/commit/rollback` thủ công.
- **Viết code của bạn theo cùng phong cách**: một template với callback cho lời gọi API ngoài, giống `JdbcTemplate`.

### 1.4 Vì sao dùng pattern có sẵn của framework (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tự cài pattern từ đầu | Kiểm soát hoàn toàn | Lặp lại thứ framework đã có, dễ sai biên | Thư viện không phụ thuộc Spring |
| **Dùng điểm mở rộng của framework** | Ít code, đã kiểm chứng, đồng bộ với hệ sinh thái | Phải hiểu cơ chế ẩn bên dưới | Ứng dụng Spring thông thường |
| Kế thừa class nội bộ của framework | Tuỳ biến sâu | Dễ vỡ khi nâng cấp phiên bản | Gần như không bao giờ |

**Khi nào không nên:**

- Đừng ép code nghiệp vụ vào hình dáng pattern chỉ vì framework làm thế; một service gọi thẳng một method vẫn là thiết kế tốt.
- Đừng dùng event của Spring cho việc **phải** thành công cùng đặt hàng (trừ tồn kho) hoặc cho giao tiếp giữa các service: dùng lời gọi trực tiếp hoặc message broker.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Proxy](proxy-pattern), [Template Method](template-method-pattern), [Observer](observer-pattern), [Strategy](strategy-pattern); về cơ chế Spring: [Spring IoC và DI](spring-ioc-di), [Spring AOP và proxy](spring-aop-proxy).

- **Mục 2**: thuật ngữ (view, callback, multicaster...).
- **Mục 3**: các pattern trong JDK; cách Spring cài Proxy, Template Method, Observer và Strategy.
- **Mục 4**: sửa bốn lỗi của ShopNow; viết template theo kiểu Spring cho code của bạn.
- **Mục 5–6**: bẫy và bảng chọn giữa tự viết và dùng sẵn.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn kể được pattern trong JDK và Spring kèm hệ quả của từng cái, và dùng đúng event, template, strategy của Spring.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom thuật ngữ của JDK và Spring dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **View** | Lớp bọc nhìn vào dữ liệu gốc, không sao chép | `Collections.unmodifiableList(items)` |
| **Callback** | Hàm bạn truyền vào để framework gọi ở bước thích hợp | `RowMapper` trong `JdbcTemplate` |
| **BeanFactory / ApplicationContext** | Container tạo và quản lý bean; một factory lớn | `context.getBean(OrderService.class)` |
| **FactoryBean** | Bean đặc biệt dùng để tạo bean khác | Spring Data tạo repository từ interface |
| **BeanPostProcessor** | Móc để xử lý, hoặc thay bean bằng proxy, sau khi tạo | Nơi Spring AOP tạo proxy |
| **ApplicationEvent** | Sự kiện trong process; từ Spring 4.2 có thể là object bất kỳ | `OrderPlaced` record |
| **ApplicationEventMulticaster** | Thành phần phát sự kiện tới các listener | `SimpleApplicationEventMulticaster` |
| **`@EventListener`** | Đánh dấu method nhận sự kiện | `on(OrderPlaced e)` |
| **`@TransactionalEventListener`** | Listener chạy theo pha của transaction (mặc định sau commit) | Gửi email sau khi đơn đã lưu |
| **Bean name** | Tên của bean trong container; mặc định là tên class viết thường chữ đầu | `expressFeePolicy` |

**Mô hình tư duy:** Spring là một **Factory** lớn tạo các bean **singleton**, rồi bọc chúng bằng **Proxy** khi cần; phần còn lại của framework cung cấp **Template** để bạn khỏi viết code lặp, **Observer** để tách module, và nhận **Strategy** qua dependency injection.

## 3. Cơ chế hoạt động

Mục này đi từ JDK sang Spring, mỗi pattern kèm điều nó cam kết và điều nó không cam kết.

### 3.1 Pattern trong JDK

- **Decorator trong `java.io`**: `FilterInputStream` là lớp cha của các decorator (`BufferedInputStream`, `DataInputStream`). Mỗi lớp nhận một stream khác qua constructor và thêm một khả năng. Đóng lớp ngoài cùng sẽ đóng cả chuỗi.
- **View trong `Collections`**: `unmodifiableList`, `synchronizedList` bọc list gốc. `unmodifiableList` chặn **sửa qua view**, không chặn sửa list gốc; mọi thay đổi trên list gốc hiện ra qua view. Muốn bản chụp bất biến thật, dùng `List.copyOf()` (Java 10+).
- **Static factory**: `List.of()`, `Map.of()` (Java 9+) trả về collection bất biến; `Integer.valueOf()` trả về object dùng chung cho giá trị -128 tới 127 (Flyweight).
- **Iterator**: mọi `Iterable` dùng được trong `for-each`. Collection không đồng bộ dùng iterator **fail-fast**: sửa collection trong lúc duyệt (không qua `iterator.remove()`) ném `ConcurrentModificationException`.
- **Strategy**: `Comparator` truyền vào `sort()`; `List.sort(Comparator.comparing(Order::total))`.
- **Observer**: `java.util.Observer`/`Observable` đã bị deprecated từ Java 9 vì mô hình quá hạn chế; ngày nay dùng listener tự định nghĩa, `PropertyChangeListener`, hoặc event của framework.

### 3.2 Spring container: Factory, Singleton và Proxy

Một bean đi qua các bước sau khi container khởi động:

```text
 1. BeanFactory đọc định nghĩa bean           (Factory)
 2. Tạo instance, inject phụ thuộc
 3. BeanPostProcessor xử lý bean
      - nếu bean có @Transactional/@Async/...  -> trả về PROXY bọc bean
 4. Lưu vào container, scope singleton        (một instance mỗi container)
 5. Nơi khác inject -> nhận proxy, không phải object gốc
```

Hệ quả cần nhớ: bean singleton dùng chung giữa mọi request nên không giữ trạng thái theo request; mọi annotation dựa trên proxy chỉ có tác dụng khi lời gọi **đi qua proxy**. Chi tiết JDK dynamic proxy, CGLIB và bẫy self-invocation nằm ở bài [Spring AOP và proxy](spring-aop-proxy).

### 3.3 Template Method dạng callback: `JdbcTemplate`, `TransactionTemplate`

Template Method cổ điển bắt bạn kế thừa lớp cha. Spring giữ ý tưởng "khung cố định, phần thay đổi do bạn viết" nhưng nhận phần thay đổi qua **callback**:

```text
 jdbcTemplate.query(sql, rowMapper, params)
   1. lấy connection từ DataSource          (khung, Spring lo)
   2. tạo PreparedStatement, bind params    (khung)
   3. execute, duyệt ResultSet
        mỗi dòng -> rowMapper.mapRow(rs, i) (phần của bạn: callback)
   4. đổi SQLException -> DataAccessException (khung)
   5. đóng ResultSet, Statement, trả connection (khung, kể cả khi lỗi)
```

Vì sao callback tốt hơn kế thừa ở đây:

1. **Một template, nhiều cách dùng**: không cần một lớp con cho mỗi câu truy vấn.
2. **Composition**: `JdbcTemplate` là bean inject được, dùng chung, thread-safe sau khi cấu hình.
3. **Lambda**: callback là interface một method, viết gọn bằng lambda.
4. **Bảo đảm tài nguyên**: bước đóng connection nằm trong khung, bạn không thể quên.

`TransactionTemplate.execute(status -> ...)` áp dụng cùng ý tưởng cho transaction: mở, chạy callback, commit hoặc rollback.

### 3.4 Observer: `ApplicationEventPublisher`

```flow
title: @EventListener mặc định: đồng bộ, cùng thread, cùng transaction
actors: placeOrder(), Multicaster, EmailListener, LoyaltyListener
placeOrder() -> placeOrder(): mở transaction, lưu đơn
placeOrder() -> Multicaster: publishEvent(OrderPlaced)
Multicaster -> EmailListener: on(event) | Multicaster gọi trực tiếp listener trong thread của request.
EmailListener -x Multicaster: MailException | Server email lỗi; exception không dừng lại ở listener.
Multicaster -x placeOrder(): MailException | Lỗi lan ngược về người phát.
note LoyaltyListener: không được gọi
placeOrder() -> placeOrder(): rollback | Đơn hàng không được lưu chỉ vì email lỗi.
```

1. `publishEvent()` chuyển sự kiện cho multicaster.
2. Mặc định multicaster gọi từng listener **đồng bộ, trong thread của người phát**, theo thứ tự `@Order`. Listener chạy **trong cùng transaction** với người phát.
3. Exception của listener lan về người phát và có thể làm rollback transaction.
4. Muốn bất đồng bộ: thêm `@Async` cho listener (cần `@EnableAsync`); listener khi đó chạy ở thread khác, **ngoài transaction** của người phát, exception không về người phát nữa.
5. Muốn chỉ chạy khi transaction commit thành công: `@TransactionalEventListener` (mặc định pha `AFTER_COMMIT`). Các pha, cách ghi database trong listener và cách bảo đảm không mất sự kiện bằng outbox được phân tích ở bài [@Transactional](spring-transactional).

Event của Spring nằm **trong bộ nhớ của một process**: không lưu bền, mất khi service tắt giữa chừng, không tới được instance khác.

### 3.5 Strategy qua dependency injection

Spring không có class "Strategy", nhưng DI chính là cơ chế cắm strategy:

- Inject `List<ShippingFeePolicy>`: mọi bean cài đặt interface, sắp theo `@Order`.
- Inject `Map<String, ShippingFeePolicy>`: key là **bean name**.
- Inject một bean theo `@Qualifier` hoặc theo cấu hình (`@ConditionalOnProperty`): chọn strategy lúc khởi động.
- Ví dụ trong chính Spring: `PlatformTransactionManager` có nhiều cài đặt (JPA, JDBC, JTA), `@Transactional` không biết cái nào đang dùng.

Dùng bean name làm key là nguồn của lỗi thứ tư ở mục 1.1: key phụ thuộc tên class, một thay đổi không liên quan tới nghiệp vụ.

### 3.6 Chain of Responsibility và Decorator trong vòng đời request

Một request HTTP tới ứng dụng Spring Boot đi qua nhiều chuỗi lồng nhau, mỗi chuỗi là một pattern quen thuộc:

1. **Servlet filter chain** (Chain of Responsibility kiểu bọc): mỗi filter gọi `chain.doFilter()` ở giữa method của mình, chạy được code trước và sau phần còn lại; filter bảo mật dừng chuỗi bằng cách không gọi tiếp (bài Chain of Responsibility, mục filter).
2. **`HandlerInterceptor`** của Spring MVC: chuỗi `preHandle` (trả `false` để dừng), rồi handler, rồi `postHandle` và `afterCompletion` theo thứ tự ngược.
3. **`BeanPostProcessor`** lúc khởi động: mỗi bean đi qua chuỗi post-processor, và mỗi post-processor được phép **trả về một object khác** thay cho bean, tức là bọc nó. Proxy cho `@Transactional`, `@Async`, `@Validated` đều được tạo theo cách này: bean cuối cùng trong container là kết quả của một chuỗi decorator do framework lắp.
4. **`ClientHttpRequestInterceptor`** của `RestClient`: chuỗi bọc quanh mỗi request đi ra, nơi thêm header, ghi log, đo thời gian (mục 4.5).

### 3.7 Adapter, Builder, Facade và Composite trong Spring

| Pattern | Ở đâu trong Spring | Vai trò |
|---|---|---|
| **Adapter** | `HandlerAdapter` (`RequestMappingHandlerAdapter`, `HttpRequestHandlerAdapter`) | `DispatcherServlet` gọi được nhiều kiểu handler khác nhau (method `@RequestMapping`, `HttpRequestHandler`, function endpoint) qua một interface chung |
| **Adapter** | `RestClientAdapter` cho HTTP interface | Nối proxy của interface khai báo với client HTTP cụ thể |
| **Builder** | `RestClient.builder()`, `UriComponentsBuilder`, `MockMvcRequestBuilders`, `ResponseEntity.ok().header(...)` | Dựng object nhiều tuỳ chọn, đọc được |
| **Facade** | `JdbcClient`, `JdbcTemplate`, `RestClient` | Che chi tiết JDBC, HTTP sau API đơn giản |
| **Composite** | `CompositePropertySource`, `CompositeMeterRegistry`, `CompositeHealthContributor` | Nhiều thành phần, client thấy như một |
| **Proxy + Strategy** | Repository của Spring Data | Proxy cài interface repository; mỗi method được giao cho một chiến lược thực thi (query từ tên method, `@Query`, method có sẵn) |

Nhận ra các pattern này giúp đọc mã nguồn Spring nhanh hơn: tên class thường nói thẳng vai trò (`...Adapter`, `...Template`, `...Builder`, `Composite...`, `...Interceptor`), và khi biết vai trò thì biết luôn cách mở rộng: cài thêm một `HandlerInterceptor` thay vì sửa controller, đăng ký thêm một `HealthIndicator` thay vì sửa endpoint health.

## 4. Sử dụng trong thực tế

Mục này sửa bốn lỗi của ShopNow, rồi áp dụng phong cách template của Spring cho code của bạn.

### 4.1 View và bản chụp

Đoạn dưới cho thấy khác biệt giữa view và bản chụp. Để ý dòng cuối: view thấy phần tử mới.

```java
List<OrderItem> items = new ArrayList<>(List.of(laptop));
List<OrderItem> view = Collections.unmodifiableList(items);
List<OrderItem> snapshot = List.copyOf(items);

items.add(mouse);                       // sửa list gốc
view.size();      // 2: view phản ánh thay đổi của list gốc
snapshot.size();  // 1: bản chụp không đổi
view.add(mouse);  // UnsupportedOperationException: chỉ chặn sửa QUA view
```

Hoá đơn lưu `List.copyOf(cart.items())`, không lưu view. Quy tắc chung: trả view khi muốn bên ngoài **đọc** dữ liệu sống, trả bản chụp khi bên ngoài **giữ lại** dữ liệu.

### 4.2 Template của Spring và template của bạn

Báo cáo viết lại bằng `JdbcTemplate`. Để ý bạn chỉ viết câu SQL và cách đổi một dòng thành object.

```java
public List<DailyRevenue> revenueBetween(LocalDate from, LocalDate to) {
    return jdbcTemplate.query("""
            select placed_date, sum(total) as revenue
            from orders where placed_date between ? and ? and status = 'DELIVERED'
            group by placed_date order by placed_date
            """,
        (rs, rowNum) -> new DailyRevenue(rs.getObject("placed_date", LocalDate.class),
                                         rs.getLong("revenue")),
        from, to);
}
```

Không còn `close()` nào để quên. Cùng ý tưởng, ShopNow viết một template cho mọi lời gọi API bên ngoài: khung lo đo thời gian, gắn tên đối tác và đổi lỗi kỹ thuật thành exception thống nhất; callback chỉ chứa lời gọi thật.

```java
@Component
public class ExternalCallTemplate {
    private final MeterRegistry registry;
    public ExternalCallTemplate(MeterRegistry registry) { this.registry = registry; }

    public <T> T execute(String partner, String operation, Supplier<T> call) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return call.get();                                   // phần của người dùng
        } catch (ResourceAccessException e) {                    // lỗi mạng của RestClient
            outcome = "io_error";
            throw new PartnerUnavailableException(partner, operation, e);
        } finally {
            sample.stop(registry.timer("partner.call", "partner", partner,
                                       "operation", operation, "outcome", outcome));
        }
    }
}

// Nơi dùng:
Quote q = externalCalls.execute("ghn", "quote", () -> ghnClient.quote(from, to, weight));
```

Mọi đối tác có metric cùng tên, cùng tag; thêm đối tác mới không phải nhớ viết đoạn đo thời gian. Đây là Template Method dạng callback, đúng phong cách `JdbcTemplate`.

### 4.3 Event: tách việc phụ mà không làm hỏng đặt hàng

Phiên bản sai: listener đồng bộ gọi server email. Lỗi email làm rollback đơn hàng.

```java
@Component
class OrderEmailListener {
    @EventListener                                  // SAI cho việc này: đồng bộ, cùng transaction
    void on(OrderPlaced e) { mailClient.sendConfirmation(e.orderId()); }
}
```

Phiên bản đúng: chỉ gửi sau khi đơn đã commit, chạy ở thread khác để không làm chậm request.

```java
@Component
class OrderEmailListener {
    @Async("notificationExecutor")                  // executor riêng, có giới hạn
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced e) {
        mailClient.sendConfirmation(e.orderId());   // lỗi ở đây không ảnh hưởng đơn hàng
    }
}
```

Luồng sau khi sửa:

```flow
title: Sau khi sửa: @TransactionalEventListener kết hợp @Async
actors: placeOrder(), Multicaster, notificationExecutor, EmailListener
placeOrder() -> placeOrder(): mở transaction, lưu đơn
placeOrder() -> Multicaster: publishEvent(OrderPlaced) | Sự kiện được giữ lại, chưa giao cho listener.
placeOrder() -> placeOrder(): commit | Đơn hàng đã được lưu chắc chắn.
Multicaster -> notificationExecutor: giao việc sau commit | Listener chạy ở thread khác, request không phải chờ.
note placeOrder(): trả 201 cho khách
notificationExecutor -> EmailListener: on(event)
EmailListener -x notificationExecutor: MailException | Lỗi email không còn ảnh hưởng đơn hàng; cần log và metric để biết.
```

Đơn hàng được lưu dù server email lỗi; email chỉ gửi cho đơn thật sự đã commit. Cái giá: nếu service tắt ngay sau commit, email có thể không bao giờ được gửi. Với email xác nhận thì chấp nhận được; với việc không được mất (đẩy đơn sang kho), dùng outbox.

Việc **phải** thành công cùng đơn hàng (trừ tồn kho) vẫn gọi trực tiếp trong `placeOrder()`, không đưa vào event.

### 4.4 Chọn strategy lúc chạy, không phụ thuộc tên bean

Thay vì `Map<String, T>` theo bean name, mỗi strategy tự khai báo key nghiệp vụ, và có strategy mặc định rõ ràng. Để ý constructor kiểm tra ngay khi khởi động.

```java
public interface ShippingFeePolicy {
    ShippingMethod method();                 // enum nghiệp vụ, không phải tên class
    long calculate(Cart cart);
}

@Service
public class ShippingFeeService {
    private final Map<ShippingMethod, ShippingFeePolicy> policies;

    public ShippingFeeService(List<ShippingFeePolicy> all) {
        this.policies = all.stream()          // trùng key -> IllegalStateException lúc khởi động
            .collect(Collectors.toUnmodifiableMap(ShippingFeePolicy::method, p -> p));
        EnumSet<ShippingMethod> missing = EnumSet.allOf(ShippingMethod.class);
        missing.removeAll(policies.keySet());
        if (!missing.isEmpty()) throw new IllegalStateException("Thiếu policy cho " + missing);
    }

    public long feeFor(Cart cart, ShippingMethod method) {
        return policies.get(method).calculate(cart);   // đã kiểm tra đủ lúc khởi động
    }
}
```

Đổi tên class không còn ảnh hưởng. Thiếu policy cho một phương thức giao hàng làm ứng dụng **không khởi động được** thay vì lỗi trên production. Khi strategy phụ thuộc tenant hoặc cấu hình, giữ cùng cấu trúc: key là giá trị nghiệp vụ đọc từ cấu hình, kiểm tra hợp lệ lúc khởi động. Test `ShippingFeeService` bằng cách truyền thẳng một `List` gồm vài policy giả, không cần Spring.

### 4.5 Chuỗi interceptor cho mọi lời gọi ra ngoài

Mọi request ShopNow gửi tới đối tác phải mang mã tương quan (để tra log hai bên) và được ghi lại khi lỗi. Thay vì sửa từng client, thêm một mắt xích vào chuỗi interceptor của `RestClient`:

```java
public class CorrelationInterceptor implements ClientHttpRequestInterceptor {
    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body,
                                        ClientHttpRequestExecution execution) throws IOException {
        String correlationId = Optional.ofNullable(MDC.get("traceId")).orElse(UUID.randomUUID().toString());
        request.getHeaders().set("X-Correlation-Id", correlationId);       // phần "trước"
        ClientHttpResponse response = execution.execute(request, body);    // chuyển cho mắt xích kế tiếp
        if (response.getStatusCode().isError()) {                          // phần "sau"
            log.warn("{} {} -> {} (correlation {})", request.getMethod(), request.getURI(),
                     response.getStatusCode(), correlationId);
        }
        return response;
    }
}

@Bean
RestClientCustomizer partnerDefaults() {
    return builder -> builder.requestInterceptor(new CorrelationInterceptor());   // áp cho mọi RestClient tạo từ builder
}
```

Các điểm quyết định:

1. **`execution.execute(...)` là lời gọi "chuyển tiếp"** của chuỗi; không gọi nó là dừng request (dùng được cho circuit breaker trả lỗi ngay).
2. **Gắn qua `RestClientCustomizer`** (bài Auto-configuration, mục tuỳ biến) để mọi `RestClient` dựng từ builder của Spring Boot đều có interceptor, kể cả client tạo sau này.
3. **Không đọc body response trong interceptor** khi không cần: body là luồng đọc một lần; đọc ở đây thì code phía sau không đọc được nữa, trừ khi bọc response bằng bản có bộ đệm.

### 4.6 Đọc stack trace để thấy các pattern

Một exception ném ra trong `OrderService.placeOrder` cho stack trace (rút gọn, đọc từ dưới lên). Mỗi nhóm dòng là một pattern ở các mục trên:

```text
at com.shopnow.order.OrderService.placeOrder(OrderService.java:42)                       <- code của bạn
at ...TransactionInterceptor.invoke(TransactionInterceptor.java:119)                     <- Proxy (@Transactional)
at ...CglibAopProxy$DynamicAdvisedInterceptor.intercept(CglibAopProxy.java:720)          <- Proxy lớp con CGLIB
at com.shopnow.order.OrderService$$SpringCGLIB$$0.placeOrder(<generated>)                <- class proxy sinh lúc chạy
at com.shopnow.order.OrderController.create(OrderController.java:31)
at ...RequestMappingHandlerAdapter.invokeHandlerMethod(...)                              <- Adapter
at ...DispatcherServlet.doDispatch(DispatcherServlet.java:1089)                          <- Front controller
at ...FilterChainProxy.doFilter(FilterChainProxy.java:...)                               <- Chain (Spring Security)
at ...OncePerRequestFilter.doFilter(OncePerRequestFilter.java:116)                       <- Template Method
at ...ApplicationFilterChain.doFilter(ApplicationFilterChain.java:...)                   <- Chain (servlet filter)
```

Cách dùng thực tế: khi `@Transactional` "không có tác dụng", tìm trong stack trace của method đó hai dòng `TransactionInterceptor` và `$$SpringCGLIB$$`; không có nghĩa là lời gọi không đi qua proxy (self-invocation hoặc method `private`, bài AOP và proxy). Khi một request bị từ chối mà không rõ vì sao, các dòng `FilterChainProxy` và tên filter phía trên nó cho biết filter nào đã dừng chuỗi.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đến từ việc không biết pattern đứng sau API cam kết điều gì.

### 5.1 Tưởng view là bản sao

- **Triệu chứng:** dữ liệu đã "đóng băng" vẫn thay đổi; hoặc `ConcurrentModificationException` khi thread khác sửa list gốc trong lúc duyệt view.
- **Nguyên nhân:** `Collections.unmodifiableList`, `Map.keySet()`, `subList()` đều là view của dữ liệu gốc.
- **Cách phát hiện:** tìm các nơi lưu giá trị trả về của các method trên vào field hoặc entity.
- **Cách sửa:** dùng `List.copyOf()`, `Map.copyOf()` khi cần giữ lại.

### 5.2 Listener đồng bộ làm hỏng người phát

- **Triệu chứng:** API đặt hàng chậm hoặc lỗi, log cho thấy lỗi nằm trong listener gửi email hay cộng điểm.
- **Nguyên nhân:** `@EventListener` mặc định chạy cùng thread và cùng transaction với `publishEvent()`.
- **Cách phát hiện:** stack trace của lỗi đặt hàng có `SimpleApplicationEventMulticaster.invokeListener`; trace của request có span của listener.
- **Cách sửa:** `@TransactionalEventListener` cho việc chỉ nên làm sau commit; `@Async` với executor riêng cho việc chậm; outbox cho việc không được mất.

### 5.3 Listener bất đồng bộ nuốt lỗi

- **Triệu chứng:** email không được gửi, không có cảnh báo nào.
- **Nguyên nhân:** exception trong method `@Async` trả về `void` không về người gọi; mặc định chỉ được `AsyncUncaughtExceptionHandler` ghi log.
- **Cách phát hiện:** đối chiếu số đơn và số email gửi đi.
- **Cách sửa:** cài `AsyncUncaughtExceptionHandler` riêng có metric và cảnh báo; với việc quan trọng, lưu trạng thái "đã gửi" để có thể chạy lại.

### 5.4 Strategy theo bean name

- **Triệu chứng:** `NullPointerException` hoặc "không hỗ trợ phương thức" ngay sau một lần refactor tưởng vô hại.
- **Nguyên nhân:** key của `Map<String, T>` là bean name, mà bean name sinh từ tên class.
- **Cách sửa:** key nghiệp vụ do strategy tự khai báo, kiểm tra đủ và không trùng lúc khởi động như mục 4.4.

:::pitfall Annotation dựa trên proxy không chạy khi tự gọi
`@Transactional`, `@Async`, `@Cacheable` và cả `@TransactionalEventListener` dựa trên proxy hoặc hạ tầng của container. Gọi method từ chính class đó (`this.sendEmail()`) bỏ qua proxy, nên annotation im lặng không có tác dụng. Chi tiết và cách sửa ở bài Spring AOP và proxy.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng dưới gợi ý khi nào dùng sẵn của Spring, khi nào tự viết pattern.

| Nhu cầu | Dùng sẵn trong Spring/JDK | Tự viết khi |
|---|---|---|
| Một instance dùng chung | Bean singleton | Thư viện không dùng Spring |
| Chọn cài đặt lúc chạy | Inject `List<T>`, key nghiệp vụ | Logic chọn phức tạp (theo tenant, có fallback) |
| Thêm transaction, cache, bảo mật | `@Transactional`, `@Cacheable`, `@PreAuthorize` | Không; dùng của framework |
| Thêm log, metric, retry cho vài client | Resilience4j, Micrometer | Cần hành vi rất riêng: Decorator tự viết |
| Khung xử lý lặp lại | `JdbcTemplate`, `TransactionTemplate` | Lời gọi API ngoài: template callback của bạn |
| Tách việc phụ trong một service | `ApplicationEventPublisher` | Không cần tự viết event bus |

**Event của Spring so với message broker:**

| | `ApplicationEvent` | Message broker (Kafka, RabbitMQ) |
|---|---|---|
| Phạm vi | Trong một process | Giữa các service, nhiều instance |
| Độ bền | Mất khi process tắt | Lưu bền, có thể đọc lại |
| Mặc định | Đồng bộ, cùng transaction | Bất đồng bộ |
| Hợp khi | Tách module trong monolith, việc phụ chấp nhận mất | Tích hợp giữa service, việc không được mất |

## 7. Góc phỏng vấn

Câu "kể pattern trong Spring" dễ trả lời bằng danh sách; được điểm cao là khi mỗi pattern đi kèm một hệ quả.

:::interview "Kể các design pattern bạn thấy trong JDK và Spring."
JDK: Decorator (`BufferedInputStream`), Adapter (`InputStreamReader`, `Arrays.asList`), static factory và Flyweight (`List.of`, `Integer.valueOf`), Iterator, Strategy (`Comparator`). Spring: Factory và Singleton (container, bean scope singleton theo container), Proxy (AOP cho `@Transactional`, `@Cacheable`), Template Method dạng callback (`JdbcTemplate`, `TransactionTemplate`), Observer (`ApplicationEventPublisher`), Strategy qua DI, Chain of Responsibility (`SecurityFilterChain`), Builder (`RestClient.builder()`). Điểm cộng: nêu hệ quả, ví dụ proxy không chạy khi tự gọi, `unmodifiableList` là view. Bị trừ điểm: chỉ đọc tên mà không giải thích được cái nào.
:::

:::interview "Event của Spring đồng bộ hay bất đồng bộ? Listener lỗi thì sao?"
Mặc định đồng bộ: multicaster gọi lần lượt listener trong thread của người phát, cùng transaction; listener ném exception thì lỗi lan về người phát và có thể rollback. Bất đồng bộ cần `@Async` (chạy ngoài transaction, lỗi chỉ tới `AsyncUncaughtExceptionHandler`). Chỉ chạy sau commit dùng `@TransactionalEventListener(AFTER_COMMIT)`. Event nằm trong bộ nhớ, mất khi service tắt; việc không được mất thì dùng outbox và message broker. Bị trừ điểm: nói event "tự chạy nền".
:::

## Key takeaways

- Tên pattern mang theo cam kết và giới hạn của API; nhận ra pattern giúp đoán đúng hành vi và bẫy.
- `Collections.unmodifiableList` là view của list gốc; cần giữ lại dữ liệu thì dùng `List.copyOf`.
- Spring là Factory tạo bean singleton rồi bọc Proxy; annotation dựa trên proxy chỉ chạy khi lời gọi đi qua proxy.
- `JdbcTemplate` là Template Method dạng callback: khung lo tài nguyên và lỗi, bạn chỉ viết phần thay đổi.
- Event của Spring mặc định đồng bộ, cùng thread và transaction, nằm trong bộ nhớ; việc không được mất dùng outbox.
- Chọn strategy theo key nghiệp vụ và kiểm tra đủ lúc khởi động, không theo bean name.
