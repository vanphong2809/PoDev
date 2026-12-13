---
id: art-spring-ioc-di
slug: spring-ioc-di
title: "IoC và Dependency Injection trong Spring: bean, container và constructor injection"
summary: "Cách dùng IoC/DI chuẩn trong Java 21 và Spring Boot 3: constructor vs field injection, @Component vs @Bean, proxy CGLIB của @Configuration, xử lý nhiều bean cùng kiểu, test bằng ApplicationContextRunner và checklist PR."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 18
tags: [spring, ioc, dependency-injection, bean, applicationcontext, constructor-injection]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-01, q-spring-02, q-spring-03]
relatedArticles: [spring-bean-scope-lifecycle, spring-boot-basics, spring-application-context-internals, spring-application-events]
---

Mọi tính năng bạn dùng hàng ngày trong Spring — từ `@Transactional`, `@Cacheable` cho tới auto-configuration — đều đứng trên một nguyên lý duy nhất: object **không tự `new`** các phụ thuộc của mình mà nhận chúng từ **IoC container**. Thế nhưng mở codebase thực tế ra vẫn dễ gặp `@Autowired` rải đầy trên field, cấu hình URL viết cứng trong class, hoặc lỗi `NoUniqueBeanDefinitionException` khiến cả đội loay hoay gắn `@Primary` bừa bãi. Bài này đi thẳng vào cách viết DI sạch với Java 21 / Spring Boot 3, hiểu container nối bean thế nào và xử lý gọn các lỗi khởi động kinh điển.

*(Đã nắm định nghĩa IoC/DI? Bạn có thể lướt nhanh Mục 1 và đi thẳng xuống Mục 2–4 để xem so sánh `@Configuration` full/lite mode, chọn bean bằng `Map`/`ObjectProvider`, test với `ApplicationContextRunner` và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của IoC/DI

### 1.1 Nỗi đau trong codebase khi class tự `new` phụ thuộc

Hãy nhìn phiên bản đầu của `OrderService` ở **ShopNow** — kiểu code rất dễ gặp khi chưa áp dụng Dependency Injection:

```java
// TRƯỚC KHI DÙNG DI: tự new phụ thuộc và viết cứng cấu hình ngay trong service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payment;

    public OrderService() {
        DataSource ds = new HikariDataSource(hardcodedDbConfig());
        this.orders = new OrderRepository(ds);
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.payment = new VnpayPaymentClient(http, "https://api.vnpay.vn");
    }

    public Order placeOrder(Cart cart) {
        Order order = orders.save(Order.from(cart));
        payment.charge(order.id(), order.total());
        return order;
    }
}
```

Đoạn code trên đẩy đội phát triển vào bốn rắc rối ngay từ tuần đầu tiên:

- **Không viết được unit test cô lập:** muốn test `placeOrder()`, bạn bắt buộc phải có PostgreSQL thật và gọi sang cổng VNPay thật vì constructor đã tự `new` toàn bộ.
- **Đổi cổng thanh toán phải sửa logic đặt hàng:** chuyển từ VNPay sang MoMo nghĩa là phải mở `OrderService` ra sửa dù nghiệp vụ tạo đơn không đổi một dòng nào.
- **Nhân bản tài nguyên tốn kém:** mười service cùng tự tạo `DataSource` thành mười connection pool độc lập, làm cạn `max_connections` của database.
- **Cấu hình chết cứng theo môi trường:** URL và timeout nằm trong mã nguồn nên mỗi môi trường dev, staging, production phải đổi code rồi build lại.

### 1.2 Bản chất IoC, DI và mô hình tư duy với `ApplicationContext`

**Dependency** (phụ thuộc) là object mà một class cần để hoàn thành việc của nó (như `OrderService` cần `OrderRepository` và `PaymentClient`). **Inversion of Control (IoC)** đảo ngược quyền tạo phụ thuộc: thay vì `OrderService` tự quyết định và khởi tạo, quyền đó được giao cho bên ngoài. **Dependency Injection (DI)** là kỹ thuật phổ biến nhất để thực hiện IoC bằng cách truyền phụ thuộc vào qua constructor, setter hoặc field.

Trong Spring, "bên ngoài" đó là **IoC container**, đại diện là `ApplicationContext`. Mọi object do container khởi tạo, kết nối và quản lý vòng đời được gọi là **bean**.

```text
         ApplicationContext (IoC container)
   +-------------------------------------------+
   |  DataSource  (1 bean singleton dùng chung)|
   |      ^                                    |
   |  OrderRepository                          |
   |      ^                                    |
   |  OrderService <-- PaymentClient           |
   |      ^                                    |
   |  OrderController                          |
   +-------------------------------------------+
     Container tạo bean theo thứ tự và tiêm vào
```

Một mô hình tư duy thực dụng giúp bạn dùng Spring chuẩn ngay từ đầu: **hãy viết class như thể không có Spring**. Mọi thứ class cần đều khai báo minh bạch trong tham số constructor. Khi đó, Spring chỉ là "người gọi constructor hộ bạn" với đúng các bean đã tạo sẵn; và vì chính container tạo object, nó có thể bọc **proxy** (object đứng thay) để gắn thêm `@Transactional`, `@Async`, `@Cacheable` mà không sửa một dòng nghiệp vụ nào.

Sơ đồ dưới đây tóm tắt cách `ApplicationContext` khởi động, đọc công thức tạo bean (**BeanDefinition** — mô tả class, scope, phụ thuộc trước khi tạo object thật), nối đồ thị và bọc proxy:

```flow
title: ApplicationContext khởi động và nối đồ thị bean
actors: ApplicationContext, ConfigPostProcessor, BeanFactory, BeanPostProcessor
ApplicationContext -> ConfigPostProcessor: quét @ComponentScan và @Configuration | Đọc bytecode .class, chưa nạp class vào JVM nên quét rất nhanh.
ConfigPostProcessor --> ApplicationContext: đăng ký toàn bộ BeanDefinition | Mới là bản thiết kế, chưa có instance nào.
ApplicationContext -> BeanFactory: chạy BeanFactoryPostProcessor | Thay placeholder ${payment.base-url} từ Environment.
ApplicationContext -> BeanFactory: tạo singleton theo đồ thị phụ thuộc | Tạo DataSource -> OrderRepository -> OrderService.
BeanFactory -> BeanPostProcessor: hậu xử lý từng bean vừa tạo | Chạy @PostConstruct rồi bọc proxy (@Transactional, AOP).
BeanPostProcessor --> BeanFactory: trả bean hoặc proxy hoàn chỉnh
ApplicationContext --> ApplicationContext: sẵn sàng nhận request | Lỗi thiếu bean hoặc trùng bean nổ ngay lúc startup.
```

Lưu ý phần lớn "phép màu" của Spring không nằm trong nhân container mà nằm ở các **post-processor** (`BeanFactoryPostProcessor` sửa bản thiết kế, `BeanPostProcessor` xử lý từng bean sau khi tạo). Vì vậy khi một annotation như `@Async` không chạy, câu hỏi đầu tiên luôn là: post-processor xử lý nó đã được đăng ký chưa (ví dụ có `@EnableAsync` chưa)? Xem thêm [Bên trong ApplicationContext](spring-application-context-internals) để đào sâu cơ chế này.

## 2. Constructor injection thay vì field injection: từ code khó test tới thiết kế gọn

Mục này đi trọn vòng từ kiểu viết `@Autowired` trên field rất hay gặp trong legacy codebase sang constructor injection chuẩn Java 21 / Spring Boot 3 kèm unit test thuần.

### 2.1 Code xấu với field injection và lý do nó âm thầm phá codebase

Thoạt nhìn, đặt `@Autowired` lên field có vẻ ngắn gọn vì không phải viết constructor:

```java
// TRƯỚC KHI SỬA: field injection ẩn phụ thuộc, không final, khó viết unit test
@Service
public class OrderService {
    @Autowired
    private OrderRepository orders;
    @Autowired
    private PaymentClient payment;
    @Autowired
    private InventoryClient inventory;
    @Autowired
    private LoyaltyClient loyalty;
    // Dễ dàng chèn thêm field thứ 7, thứ 8 mà chẳng thấy "đau"

    public Order placeOrder(Cart cart) {
        Order order = orders.save(Order.from(cart));
        payment.charge(order.id(), order.total());
        return order;
    }
}
```

Cách viết này tạo ra bốn hệ lụy trực tiếp trong công việc hàng ngày:

- **Che giấu phụ thuộc và mùi God Service:** thêm dependency thứ 8 chỉ tốn 2 dòng, constructor không dài ra nên không ai giật mình dừng lại tách class.
- **Không thể đánh dấu `final`:** object có thể bị tạo ra ở trạng thái thiếu phụ thuộc (null) và không bất biến về cấu trúc.
- **Unit test bị ép khởi động Spring hoặc dùng reflection:** bạn không thể chỉ gọi `new OrderService(...)` mà phải dựng `@SpringBootTest` (chậm vài giây) hoặc lôi `ReflectionTestUtils` ra gán field.
- **Che giấu vòng phụ thuộc (circular dependency):** khi A gọi B và B gọi A, field injection từng khiến Spring lặng lẽ giải vòng bằng cache tham chiếu sớm cho tới khi nâng lên **Spring Boot 2.6+** (mặc định cấm vòng qua `spring.main.allow-circular-references=false`) mới bùng lỗi.

### 2.2 Refactor sang constructor injection và kiểm thử không cần Spring

Từ **Spring 4.3**, nếu một class chỉ có đúng một constructor, bạn không cần gắn `@Autowired` — container tự dùng constructor đó để tiêm bean. Khi chuyển sang constructor injection:

```java
// SAU KHI SỬA: phụ thuộc minh bạch, bất biến (final), test được ngay bằng new
@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payment;

    public OrderService(OrderRepository orders, PaymentClient payment) {
        this.orders = orders;
        this.payment = payment;
    }

    public Order placeOrder(Cart cart) {
        Order order = orders.save(Order.from(cart));
        payment.charge(order.id(), order.total());
        return order;
    }
}
```

Phần thưởng rõ nhất nằm ở bài unit test: không cần khởi động Spring context, chạy xong trong vài mili giây:

```java
@Test
void placeOrderChargesTotalAndSavesOrder() {
    var repo = new InMemoryOrderRepository();
    var fakePayment = new FakePaymentClient();
    var service = new OrderService(repo, fakePayment);

    Order saved = service.placeOrder(sampleCartWithTotal(250_000));

    assertThat(repo.findById(saved.id())).isPresent();
    assertThat(fakePayment.lastChargedAmount()).isEqualTo(250_000);
}
```

Nếu bạn có thể tự `new` service trong test với vài fake/mock gọn gàng như trên, bạn đang áp dụng DI đúng bản chất. Và ngược lại, nếu constructor kéo dài tới 7–8 tham số, đừng tìm cách giấu nó bằng field injection hay Lombok bừa bãi — hãy xem đó là tín hiệu cần tách trách nhiệm (xem [SOLID phần 1: SRP và OCP](solid-srp-ocp)).

## 3. Khai báo bean đúng cách: `@Component`, stereotype và `@Bean`

Để container biết cần tạo những bean nào, Spring cung cấp hai cơ chế chính: quét class bằng **stereotype annotation** và khai báo tường minh bằng method `@Bean`.

### 3.1 Phân biệt `@Component`, `@Service`, `@Repository`, `@Controller` và `@Bean`

`@Service`, `@Repository` và `@Controller` đều gắn meta-annotation `@Component`, nên **component scan** (quét package tìm bean) nhận diện chúng như nhau. Tuy nhiên không phải tất cả chỉ khác tên gọi:

- **`@Component`:** bean đa dụng khi không thuộc tầng cụ thể.
- **`@Service`:** thuần ngữ nghĩa đánh dấu tầng nghiệp vụ; **không** tự thêm transaction hay hành vi đặc biệt nào.
- **`@Repository`:** đánh dấu tầng dữ liệu; Spring tự bật **exception translation** (dịch ngoại lệ đặc thù của JDBC/JPA như `SQLException`, `PersistenceException` sang cây `DataAccessException` unchecked thống nhất).
- **`@Controller` / `@RestController`:** đánh dấu handler nhận HTTP request của Spring MVC (`@RestController` = `@Controller` + `@ResponseBody`).

| Tiêu chí | `@Component` và các biến thể | `@Bean` trong `@Configuration` |
|---|---|---|
| Vị trí đặt | Trên class do bạn viết | Trên method trả về object |
| Ai gọi constructor | Spring container tự gọi | Code của bạn bên trong method |
| Khi nào dùng | Class nội bộ chỉ có một cách tạo | Class thư viện (`HttpClient`, `ObjectMapper`), hoặc cần nhiều biến thể / logic cấu hình phức tạp |

### 3.2 Proxy CGLIB của `@Configuration`: full mode vs lite mode

Một chi tiết rất hay bị hỏi trong phỏng vấn và dễ gây bug tạo trùng connection pool: trong class `@Configuration` (chế độ **full mode** mặc định), nếu method `@Bean` thứ hai gọi trực tiếp method `@Bean` thứ nhất, bạn vẫn nhận đúng **cùng một bean singleton**.

Spring làm được điều đó bằng cách sinh một lớp con bằng **CGLIB** bọc class `@Configuration` lúc khởi động. Lớp con override mọi method `@Bean` để kiểm tra container trước khi chạy thân method của bạn:

```flow
title: @Configuration full mode (CGLIB) giữ nguyên singleton khi @Bean gọi nhau
actors: Spring container, ClientConfig$$CGLIB, ClientConfig (gốc)
Spring container -> ClientConfig$$CGLIB: gọi paymentClient()
ClientConfig$$CGLIB -> ClientConfig (gốc): chạy thân paymentClient()
ClientConfig (gốc) -> ClientConfig$$CGLIB: gọi paymentHttpClient() | Lời gọi đi qua override của proxy CGLIB.
ClientConfig$$CGLIB -> Spring container: bean paymentHttpClient đã tồn tại chưa?
Spring container --> ClientConfig$$CGLIB: đã có instance #1 trong singleton cache
ClientConfig$$CGLIB --> ClientConfig (gốc): trả instance #1 (không chạy new lần 2)
ClientConfig (gốc) --> Spring container: trả VnpayPaymentClient dùng chung HttpClient #1
note: Ở lite mode (proxyBeanMethods = false hoặc @Component), lời gọi trực tiếp sẽ tạo HttpClient #2
```

Cơ chế này dẫn tới ba nguyên tắc quan trọng:

1. **Class `@Configuration` và method `@Bean` không được `final`** ở full mode vì CGLIB cần kế thừa để override.
2. **`@Configuration(proxyBeanMethods = false)` (lite mode)** tắt proxy CGLIB để khởi động nhanh hơn và tương thích tốt với native image (mọi auto-configuration của Spring Boot đều dùng chế độ này). Tương tự, method `@Bean` đặt trong class `@Component` thường cũng chạy ở lite mode.
3. **Cách viết an toàn cho cả hai chế độ:** luôn nhận bean phụ thuộc qua **tham số của method `@Bean`** thay vì gọi trực tiếp method `@Bean` khác.

### 3.3 Cấu hình bean thư viện với `@ConfigurationProperties` và kiểm thử nhanh

`HttpClient` thuộc JDK nên bạn không thể gắn `@Component` lên nó. Thay vì rải nhiều `@Value("${...}")` khó kiểm soát, hãy gom toàn bộ cấu hình của cổng thanh toán thành một Java 21 `record` gắn `@ConfigurationProperties` và `@Validated`.

Các giá trị được Spring lấy từ **`Environment`** theo thứ tự ưu tiên từ cao xuống thấp: tham số dòng lệnh (`--payment.base-url=...`) → biến môi trường (áp dụng **relaxed binding**: `PAYMENT_BASE_URL` tự khớp `payment.base-url`) → `application-{profile}.yml` → `application.yml` → giá trị mặc định trong code.

```java
@ConfigurationProperties(prefix = "payment")
@Validated
public record PaymentProperties(
        @NotNull URI baseUrl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @NotBlank String merchantId
) {}

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentClientConfig {

    @Bean
    HttpClient paymentHttpClient(PaymentProperties props) {
        return HttpClient.newBuilder()
                .connectTimeout(props.connectTimeout())
                .build();
    }

    @Bean
    PaymentClient paymentClient(HttpClient paymentHttpClient, PaymentProperties props) {
        return new VnpayPaymentClient(
                paymentHttpClient, props.baseUrl(), props.readTimeout(), props.merchantId());
    }
}
```

File `application.yml` tương ứng để trống hoặc đọc bí mật từ biến môi trường:

```yaml
payment:
  base-url: https://sandbox.vnpay.example/api
  connect-timeout: 1s
  merchant-id: ${PAYMENT_MERCHANT_ID}
```

Ba lợi ích lớn của cách viết trên: `record` bất biến sau startup, `Duration` đọc trực tiếp `1s`/`500ms` tránh nhầm đơn vị, và thiếu `merchant-id` khiến ứng dụng fail-fast ngay lúc khởi động thay vì chờ tới đơn hàng đầu tiên.

Để kiểm chứng cấu hình wiring mà không phải khởi động cả `@SpringBootTest` nặng nề, dùng **`ApplicationContextRunner`** (chạy trong vài chục mili giây):

```java
class PaymentClientConfigTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PaymentClientConfig.class);

    @Test
    void createsPaymentClientWhenPropertiesValid() {
        runner.withPropertyValues(
                        "payment.base-url=https://sandbox.example",
                        "payment.merchant-id=SHOPNOW")
                .run(ctx -> assertThat(ctx).hasSingleBean(PaymentClient.class));
    }

    @Test
    void failsFastWhenMerchantIdMissing() {
        runner.withPropertyValues("payment.base-url=https://sandbox.example")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
```

## 4. Chọn bean khi có nhiều cài đặt và phụ thuộc tuỳ chọn

Trong dự án thật, rất hiếm khi một interface chỉ mãi có một implementation. ShopNow tích hợp cả VNPay lẫn MoMo cùng cài đặt `PaymentClient`, và có thêm `FraudClient` chỉ bật ở môi trường production.

### 4.1 Thứ tự phân giải bean và mẫu Strategy với `Map`/`List`

Khi constructor yêu cầu một `PaymentClient`, Spring lọc mọi bean có kiểu gán được (kể cả phân biệt tham số generic như `Repository<Order>` với `Repository<Customer>`):

1. **0 bean khớp:** ném `NoSuchBeanDefinitionException` ngay lúc khởi động.
2. **Đúng 1 bean khớp:** tiêm luôn.
3. **Nhiều bean khớp:** kiểm tra lần lượt **`@Qualifier("tên")`** ở điểm tiêm → bean gắn **`@Primary`** → tên tham số trùng tên bean. Nếu vẫn không xác định được duy nhất 1 ứng viên, ném **`NoUniqueBeanDefinitionException`**.

Khi cần dùng **tất cả** implementation để chọn động lúc chạy (Strategy pattern), hãy tiêm `List<PaymentClient>` (thứ tự kiểm soát bằng `@Order`, số nhỏ đứng trước) hoặc `Map<String, PaymentClient>` (key là tên bean):

```java
@Component("vnpay")
class VnpayPaymentClient implements PaymentClient { /* ... */ }

@Component("momo")
@Primary
class MomoPaymentClient implements PaymentClient { /* ... */ }

// 1. Dùng bean mặc định (@Primary -> momo)
public RefundService(PaymentClient client) { /* ... */ }

// 2. Chọn đích danh bằng @Qualifier (tránh dựa vào tên tham số dễ vỡ khi refactor)
public ReconciliationJob(@Qualifier("vnpay") PaymentClient client) { /* ... */ }

// 3. Strategy pattern: nhận mọi cổng thanh toán và chọn theo đơn lúc runtime
@Service
public class PaymentRouter {
    private final Map<String, PaymentClient> clients;

    public PaymentRouter(Map<String, PaymentClient> clients) {
        this.clients = Map.copyOf(clients);
    }

    public PaymentClient forMethod(String method) {
        PaymentClient client = clients.get(method);
        if (client == null) {
            throw new IllegalArgumentException("Không hỗ trợ cổng: " + method);
        }
        return client;
    }
}
```

Thêm cổng ZaloPay vào `PaymentRouter` chỉ cần tạo thêm một `@Component("zalopay")`, không phải sửa dòng nào trong `PaymentRouter`. Bạn cũng có thể tạo custom qualifier annotation (ví dụ `@Vnpay`) để tránh gõ sai chuỗi `"vnpay"`.

### 4.2 Phụ thuộc tuỳ chọn với `Optional<T>` và `ObjectProvider<T>`

Dịch vụ kiểm tra gian lận chỉ bật khi `fraud.enabled=true`. Thay vì nhúng `if ("prod".equals(env))` vào code nghiệp vụ, hãy điều kiện hoá việc tạo bean và dùng **`ObjectProvider<T>`** (lấy bean lười lúc cần, hỗ trợ kiểm tra tồn tại và lấy bản mới với prototype) hoặc `Optional<T>`:

```java
@Configuration(proxyBeanMethods = false)
public class FraudConfig {

    @Bean
    @ConditionalOnProperty(name = "fraud.enabled", havingValue = "true")
    FraudClient fraudClient(FraudProperties props) {
        return new HttpFraudClient(props);
    }
}

@Service
public class CheckoutService {
    private final ObjectProvider<FraudClient> fraud;

    public CheckoutService(ObjectProvider<FraudClient> fraud) {
        this.fraud = fraud;
    }

    public void checkout(Order order) {
        fraud.ifAvailable(client -> client.assess(order)); // có bean thì chạy, không thì bỏ qua
    }
}
```

:::pitfall Đừng dùng `ObjectProvider` / `Optional` cho phụ thuộc bắt buộc
Nếu kiểm tra gian lận là yêu cầu bắt buộc ở production, tuyệt đối không để nó là tuỳ chọn. Khi cấu hình sai khiến bean không được tạo, ứng dụng phải fail-fast lúc khởi động thay vì âm thầm bỏ qua bước chống gian lận cho hàng nghìn đơn hàng.
:::

## 5. Bẫy thường gặp và over-engineering

### 5.1 `NoSuchBeanDefinitionException`: "No qualifying bean of type ... available"

- **Triệu chứng:** Ứng dụng dừng ngay lúc khởi động, báo không tìm thấy bean để tiêm vào constructor.
- **Nguyên nhân:** Class quên stereotype annotation (`@Service`/`@Component`); class nằm ngoài package chứa class `@SpringBootApplication` (mặc định chỉ quét package đó và package con); hoặc bean bị tắt bởi `@Profile` / `@ConditionalOn...`.
- **Cách phát hiện:** Đọc hai mục `Description` và `Action` của `FailureAnalyzer` ở cuối log khởi động, hoặc chạy kèm `--debug` xem conditions report.
- **Cách sửa:** Gắn đúng stereotype, dời class `@SpringBootApplication` lên package gốc (`com.shopnow.order`), hoặc khai báo tường minh bằng `@Bean`.

### 5.2 `NoUniqueBeanDefinitionException`: "expected single matching bean but found 2"

- **Triệu chứng:** Khởi động lỗi ngay khi vừa thêm implementation thứ hai cho một interface (ví dụ thêm `VnpayPaymentClient` bên cạnh `MomoPaymentClient`).
- **Nguyên nhân:** Có nhiều bean cùng kiểu mà nơi tiêm không chỉ rõ cần bean nào, hoặc hai bean cùng bị gắn `@Primary` để "chữa cháy".
- **Cách phát hiện:** Log liệt kê đích danh các bean ứng viên (`vnpay, momo`) và constructor đang gây xung đột.
- **Cách sửa:** Chỉ đặt `@Primary` cho đúng 1 bean mặc định toàn cục; nơi cần bản cụ thể gắn `@Qualifier`; nếu chọn theo dữ liệu runtime thì chuyển sang tiêm `Map<String, T>` hoặc `List<T>`.

### 5.3 Phụ thuộc vòng tròn (Circular Dependency)

- **Triệu chứng:** Log startup vẽ sơ đồ vòng lặp `"The dependencies of some of the beans in the application context form a cycle"`.
- **Nguyên nhân:** `OrderService` cần `PaymentService`, và `PaymentService` lại gọi ngược `OrderService`. Constructor injection không thể tạo bên nào trước, và từ Spring Boot 2.6 vòng phụ thuộc bị cấm mặc định ngay cả với field injection.
- **Cách phát hiện:** Nhìn trực tiếp biểu đồ mũi tên Spring Boot in ra khi startup, hoặc chạy test kiến trúc (ArchUnit / Spring Modulith) trong CI.
- **Cách sửa:** Sửa thiết kế bằng cách tách phần dùng chung ra bean thứ ba hoặc đảo chiều bằng [Sự kiện trong Spring](spring-application-events) (`PaymentCompleted`). Không bật `spring.main.allow-circular-references=true` để che giấu nợ thiết kế.

### 5.4 Lạm dụng field injection hoặc biến mọi DTO/value object thành bean

- **Triệu chứng:** Class `@Service` có 8–10 field `@Autowired` phải dùng `@SpringBootTest` mới test được; hoặc lập trình viên gắn `@Component` lên `Cart`, `OrderDto`, `Money` rồi tiêm khắp nơi.
- **Nguyên nhân:** Ngại viết constructor, hoặc hiểu nhầm "mọi object trong ứng dụng Spring đều phải là bean".
- **Cách phát hiện:** Rà các field `@Autowired` trong `src/main/java` và tìm các class chỉ chứa dữ liệu lại mang annotation stereotype.
- **Cách sửa:** Chuyển toàn bộ production code sang constructor injection (chỉ cho phép field `@Autowired` trong class test); gỡ `@Component` khỏi DTO/entity/value object và cứ `new` bình thường.

:::pitfall Dựa vào tên tham số constructor để chọn bean
Khi có hai bean `vnpay` và `momo` không có `@Primary`, viết `public Job(PaymentClient vnpay)` vẫn chạy được nhờ luật khớp tên tham số. Nhưng chỉ cần đồng nghiệp bấm Rename biến thành `client` trong IDE, ứng dụng sẽ vỡ ngay ở lần khởi động sau. Luôn dùng `@Qualifier` tường minh thay vì dựa vào tên biến.
:::

## 6. Trade-off và khi nào không dùng

**So sánh ba kiểu injection trong Spring:**

| Kiểu injection | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| **Constructor** | Phụ thuộc rõ ràng, field `final`, test bằng `new`, lộ vòng phụ thuộc ngay | Constructor dài nếu class ôm quá nhiều việc (tín hiệu tốt để tách) | **Mặc định cho mọi code production** |
| **Setter** | Thay đổi được sau khi tạo, hợp phụ thuộc tuỳ chọn | Object có thể bị dùng khi chưa đủ phụ thuộc | Hiếm gặp; đa số trường hợp `ObjectProvider` gọn hơn |
| **Field (`@Autowired`)** | Viết ngắn | Ẩn phụ thuộc, không `final`, test buộc cần Spring/reflection | Chỉ dùng trong class test (`@WebMvcTest`, `@SpringBootTest`) |

**Khi nào KHÔNG cần IoC container:**

- **Thư viện Java nhỏ hoặc công cụ CLI chỉ có vài class:** bạn vẫn áp dụng DI bằng cách truyền phụ thuộc qua constructor trong hàm `main()` (manual DI), không cần kéo cả Spring Framework vào làm phình artifact và chậm khởi động.
- **Object thuần dữ liệu (DTO, Entity, Value Object, Command, Event):** chúng mang trạng thái thay đổi theo từng request, không phải bean singleton; hãy tạo bằng `new` hoặc factory method tĩnh.

```text
Object chỉ chứa dữ liệu (DTO, Entity, Cart)?   -> new bình thường
Thư viện / CLI nhỏ vài class?                  -> manual constructor DI
Class của bạn viết, 1 cách tạo trong Spring?   -> @Component / @Service
Class thư viện hoặc cần nhiều biến thể?        -> @Bean trong @Configuration
Có nhiều bean cùng kiểu?
  ├─ 1 bản mặc định đa số nơi dùng             -> @Primary
  ├─ 1 nơi cần bản đích danh                   -> @Qualifier
  └─ Chọn theo dữ liệu lúc chạy                -> Map<String, T> / List<T>
```

## 7. Checklist khi Review PR

Dùng nhanh 6 câu kiểm tra này mỗi khi review PR trên codebase Spring Boot:

- **Có `@Autowired` trên field trong `src/main/java` không?** Đề nghị đổi sang constructor injection với field `private final` (chỉ chấp nhận field injection trong `src/test/java`).
- **Constructor có vượt quá 6–7 tham số không?** Nếu có, kiểm tra xem class có đang gánh nhiều trách nhiệm (vi phạm SRP) hay cần gom phụ thuộc không.
- **Class `@Configuration` có method `@Bean` gọi trực tiếp method `@Bean` khác không?** Khuyên nhận bean qua tham số method để an toàn ở cả full mode lẫn `proxyBeanMethods = false`.
- **Có dùng `@Value` rải rác cho cùng một nhóm cấu hình không?** Chuyển sang `@ConfigurationProperties` dạng Java `record` kèm `@Validated` để fail-fast lúc startup.
- **Có dựa vào tên biến để phân biệt nhiều bean cùng kiểu hay gắn `@Primary` cho mọi bean không?** Yêu cầu chỉ định `@Qualifier` tường minh hoặc tiêm `Map<String, T>`.
- **Có bật `spring.main.allow-circular-references=true` trong YAML để qua lỗi startup không?** Chặn ngay và đề xuất tách bean hoặc dùng event để gỡ vòng phụ thuộc.

## 8. Góc phỏng vấn

:::interview "IoC và Dependency Injection là gì? Vì sao Spring khuyên dùng constructor injection thay vì field injection?"
Trả lời gọn theo ba ý:

1. **Bản chất:** **IoC** là nguyên tắc class không tự tạo phụ thuộc mà giao quyền đó cho bên ngoài; **DI** là cách thực hiện IoC bằng việc truyền phụ thuộc vào qua constructor, setter hoặc field. Trong Spring, `ApplicationContext` tạo các bean, nối đồ thị phụ thuộc, quản lý vòng đời và bọc proxy cho `@Transactional`, `@Async`, AOP.
2. **Lợi ích thực tế:** cô lập unit test bằng fake/mock, thay cài đặt qua cấu hình mà không sửa code nghiệp vụ, dùng chung tài nguyên như `DataSource`.
3. **Vì sao constructor injection thắng field injection:** phụ thuộc hiển thị minh bạch trong chữ ký, field được đánh dấu `final` (bất biến), unit test chỉ cần `new` không cần dựng Spring context, constructor dài cảnh báo sớm thiết kế phình to, và lỗi vòng phụ thuộc lộ ngay lúc khởi động. Từ Spring 4.3, class có 1 constructor không cần `@Autowired`.

**Follow-up hay gặp:**
- *"DI có bắt buộc phải dùng Spring hay framework không?"* → Không. DI là kỹ thuật thiết kế; với ứng dụng/thư viện nhỏ, bạn tự truyền phụ thuộc qua constructor trong hàm `main` là đã làm DI rồi.
- *"Vòng phụ thuộc giữa hai bean xử lý thế nào? Vì sao Spring Boot 2.6+ cấm mặc định?"* → Constructor injection không giải được vòng vì cả hai đều chờ nhau tạo xong; Boot 2.6+ đặt `allow-circular-references=false` vì vòng phụ thuộc là mùi thiết kế gắn chặt. Cách sửa đúng là tách phần dùng chung ra bean thứ ba hoặc phát sự kiện (`ApplicationEvent`), chỉ dùng `@Lazy` làm giải pháp tạm.
- *"Container tạo bean singleton khi nào?"* → Mặc định ngay trong lúc `ApplicationContext.refresh()` khởi động (eager), trừ khi gắn `@Lazy` hoặc bật `spring.main.lazy-initialization=true`.

**Bị trừ điểm:** chỉ nói "Spring tự `@Autowired` đỡ phải `new`" mà không nêu được lợi ích testability/decoupling, hoặc vẫn bênh vực field injection cho production code.
:::

:::interview "`@Component`, `@Service`, `@Repository`, `@Controller` khác nhau thế nào? `@Bean` khác `@Component` ra sao? Nhiều bean cùng kiểu xử lý thế nào?"
- **Stereotypes:** `@Service`, `@Repository`, `@Controller` đều là biến thể của `@Component` để component scan tạo bean. Khác biệt hành vi thực tế: `@Service` thuần ngữ nghĩa; `@Repository` được Spring áp dụng **exception translation** sang `DataAccessException`; `@Controller` được Spring MVC đăng ký làm request handler (`@RestController` = `@Controller` + `@ResponseBody`).
- **`@Component` vs `@Bean`:** `@Component` đặt trên class của bạn để container tự gọi constructor; `@Bean` đặt trên method trong `@Configuration` để code của bạn tự tạo object — dùng cho class thư viện (`HttpClient`, `ObjectMapper`) hoặc khi cần nhiều biến thể cấu hình. Trong `@Configuration` full mode, proxy CGLIB đảm bảo gọi method `@Bean` khác vẫn trả về cùng 1 singleton; lite mode (`proxyBeanMethods = false` hoặc trong `@Component`) thì không.
- **Nhiều bean cùng kiểu:** Spring chọn theo thứ tự `@Qualifier` → `@Primary` → tên tham số trùng tên bean; không chọn được thì ném `NoUniqueBeanDefinitionException` lúc khởi động. Khi cần chọn động lúc chạy (Strategy), tiêm `Map<String, T>` hoặc `List<T>` (kèm `@Order`).

**Follow-up hay gặp:**
- *"`ObjectProvider<T>` dùng khi nào?"* → Khi phụ thuộc có thể vắng mặt (`ifAvailable`), cần khởi tạo lười, hoặc cần hỏi container tạo bản mới mỗi lần gọi đối với bean scope `prototype`.
- *"Làm sao cài mẫu Strategy gọn trong Spring mà tuân thủ OCP?"* → Inject `Map<String, PaymentClient>` (hoặc `List<DiscountRule>`); khi thêm cổng thanh toán mới chỉ cần thêm một `@Component` mới mà không phải sửa lớp router.

**Bị trừ điểm:** nói `@Service` tự động có `@Transactional`, không biết khi nào phải dùng `@Bean`, hoặc tưởng `NoUniqueBeanDefinitionException` chỉ nổ lúc runtime.
:::

## Key takeaways

- IoC chuyển quyền tạo phụ thuộc ra ngoài cho `ApplicationContext`; nhờ đó code dễ test bằng `new`, dùng chung tài nguyên và hỗ trợ proxy AOP.
- Luôn ưu tiên constructor injection trong code production: field `final`, phụ thuộc minh bạch, không cần `@Autowired` khi chỉ có một constructor.
- `@Component` dùng cho class của bạn; `@Bean` dùng cho class thư viện hoặc cấu hình phức tạp; nhận phụ thuộc qua tham số method để an toàn ở cả lite mode.
- `@Repository` có thêm exception translation sang `DataAccessException`, `@Controller` làm MVC handler, còn `@Service` chỉ mang ngữ nghĩa tầng nghiệp vụ.
- Giải quyết nhiều bean cùng kiểu bằng `@Qualifier`, `@Primary` hoặc tiêm `Map`/`List` (Strategy); gom cấu hình bằng `@ConfigurationProperties` record có `@Validated`.
