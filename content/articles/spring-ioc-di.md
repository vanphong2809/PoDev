---
id: art-spring-ioc-di
slug: spring-ioc-di
title: "IoC và Dependency Injection trong Spring: bean, container và constructor injection"
summary: "Inversion of Control và Dependency Injection giải quyết vấn đề gì, Spring container tạo và nối các bean ra sao, @Component khác @Bean thế nào, và vì sao nên dùng constructor injection."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 20
tags: [spring, ioc, dependency-injection, bean, applicationcontext, constructor-injection]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-01, q-spring-02, q-spring-03]
relatedArticles: [spring-bean-scope-lifecycle, spring-boot-basics, spring-application-context-internals]
---

Mọi ứng dụng Spring đều bắt đầu từ một ý tưởng: object **không tự tạo** những thứ nó cần, mà được **đưa vào** từ bên ngoài. Ý tưởng này (Inversion of Control, Dependency Injection) là lý do code Spring dễ test, dễ thay thế, và là nền cho mọi tính năng phía sau như `@Transactional`, AOP hay auto-configuration. Câu "IoC và DI là gì" gần như luôn mở đầu phần Spring của buổi phỏng vấn.

## 1. Tổng quan: IoC và Dependency Injection là gì và tại sao cần

Mục này trả lời: khi object tự tạo phụ thuộc của nó thì có vấn đề gì, và Spring giải quyết bằng cách nào.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của order service ở **ShopNow** viết theo kiểu mỗi class tự tạo thứ nó cần:

```text
OrderService  --new-->  PaymentClient  --new-->  HttpClient (timeout cứng 5 s)
              --new-->  OrderRepository --new--> DataSource (URL database cứng trong code)
```

Hệ quả:

- **Không test được** `OrderService` mà không gọi cổng thanh toán thật và database thật.
- Đổi cổng thanh toán (từ ngân hàng A sang B) phải **sửa code** `OrderService`.
- Mười service cùng cần `DataSource` thì có **mười connection pool**, database bị mở quá nhiều kết nối.
- Cấu hình (URL, timeout) nằm rải rác trong code, mỗi môi trường phải build lại.

### 1.2 IoC và Dependency Injection là gì

**Dependency** (phụ thuộc) là object mà một class cần để làm việc: `OrderService` cần `PaymentClient` và `OrderRepository`.

**Inversion of Control** (IoC, đảo ngược điều khiển) là nguyên tắc: class **không tự quyết định và tạo** phụ thuộc của mình; một thành phần bên ngoài làm việc đó. **Dependency Injection** (DI) là cách thực hiện IoC phổ biến nhất: phụ thuộc được **truyền vào** class qua constructor (hoặc setter, field).

Trong Spring, thành phần bên ngoài đó là **IoC container** (`ApplicationContext`). Container đọc cấu hình, tạo các object (gọi là **bean**), nối chúng với nhau và quản lý vòng đời của chúng.

Hình dung một nhà hàng. Đầu bếp không tự đi chợ, tự mua dao, tự lắp bếp; quản lý nhà hàng chuẩn bị sẵn và **đưa tới** đúng nguyên liệu, dụng cụ đầu bếp cần. Muốn đổi nhà cung cấp rau, chỉ quản lý phải biết, đầu bếp không đổi cách nấu. Phép so sánh dừng ở chỗ: container của Spring còn tự quyết định **thứ tự** chuẩn bị (bean nào tạo trước) dựa trên ai cần ai.

```text
         ApplicationContext (IoC container)
   +-------------------------------------------+
   |  DataSource  (1 bean, dùng chung)         |
   |      ^                                    |
   |  OrderRepository                          |
   |      ^                                    |
   |  OrderService <-- PaymentClient           |
   |      ^                                    |
   |  OrderController                          |
   +-------------------------------------------+
     container tạo bean và "tiêm" vào nơi cần
```

### 1.3 Dùng để làm gì

- **Test dễ**: truyền `PaymentClient` giả vào `OrderService` trong unit test.
- **Thay cài đặt không sửa code**: đổi cổng thanh toán bằng cấu hình hoặc bean khác.
- **Dùng chung tài nguyên**: một `DataSource`, một connection pool cho cả ứng dụng.
- **Cấu hình theo môi trường**: URL, timeout đọc từ `application.yml`, không nằm trong code.
- **Nền cho tính năng khác**: vì container tạo object, nó có thể bọc object bằng proxy để thêm transaction, cache, bảo mật.

### 1.4 Vì sao chọn DI của Spring (và khi nào không cần)

| Cách lấy phụ thuộc | Ưu điểm | Nhược điểm |
|---|---|---|
| Tự `new` trong class | Đơn giản | Ràng buộc cứng, không test được, không dùng chung |
| Singleton tĩnh (`PaymentClient.getInstance()`) | Dùng chung | Phụ thuộc ẩn, khó thay khi test |
| Service locator (hỏi một registry) | Linh hoạt | Phụ thuộc ẩn trong thân method |
| **DI qua constructor (Spring)** | Phụ thuộc rõ ràng, test dễ, container quản lý vòng đời | Cần hiểu container, lỗi cấu hình lộ ra lúc khởi động |

**Khi nào không cần container:**

- Thư viện nhỏ hoặc công cụ dòng lệnh vài class: truyền phụ thuộc bằng tay qua constructor là đủ (DI không bắt buộc phải có framework).
- Object chỉ chứa dữ liệu (DTO, entity, value object): không phải bean, cứ `new` bình thường.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals) (interface, composition).

- **Mục 2**: thuật ngữ (bean, container, component scan, `@Configuration`...).
- **Mục 3**: container khởi động, tìm bean và nối chúng như thế nào.
- **Mục 4**: viết lại order service bằng constructor injection; `@Component` và `@Bean`; hai bean cùng kiểu.
- **Mục 5–6**: các lỗi khởi động hay gặp; chọn kiểu injection.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được IoC/DI bằng ví dụ thật, khai báo bean đúng cách, và đọc được lỗi khởi động "No qualifying bean".

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong toàn bộ nhóm bài Spring.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Bean** | Object do Spring container tạo và quản lý | `OrderService`, `DataSource` |
| **IoC container / `ApplicationContext`** | Thành phần tạo, nối và quản lý bean | Context của order service |
| **Bean definition** | "Công thức" mô tả cách tạo một bean (class, scope, phụ thuộc) | Đọc từ `@Component` hoặc `@Bean` |
| **Component scan** | Quét package tìm class có `@Component` (và các biến thể) | Quét `com.shopnow.order` |
| **Stereotype annotation** | `@Component` và các biến thể nói rõ vai trò: `@Service`, `@Repository`, `@Controller` | `@Service class OrderService` |
| **`@Configuration` / `@Bean`** | Class cấu hình và method tạo bean thủ công | `@Bean HttpClient paymentHttpClient()` |
| **Constructor injection** | Phụ thuộc truyền qua constructor | `OrderService(PaymentClient c, ...)` |
| **Field injection** | `@Autowired` trực tiếp lên field | `@Autowired PaymentClient client;` |
| **`@Primary` / `@Qualifier`** | Chọn bean khi có nhiều bean cùng kiểu | `@Qualifier("vnpay")` |

**Mô hình tư duy:** viết class như thể **không có Spring**: mọi thứ class cần đều nằm trong tham số constructor. Spring chỉ là "người gọi constructor hộ bạn", với đúng các object đã được tạo trước đó. Nếu class của bạn test được bằng cách tự `new` với vài object giả, bạn đang dùng DI đúng.

## 3. Cơ chế hoạt động

Mục này đi theo những gì xảy ra khi order service khởi động, từ lúc chưa có bean nào tới lúc mọi bean đã được nối xong.

### 3.1 Container khởi động

1. **Đọc định nghĩa bean**: container quét các package được chỉ định, tìm class có `@Component` (hoặc `@Service`, `@Repository`, `@Controller`, `@Configuration`), đồng thời đọc các method `@Bean` trong class `@Configuration`. Mỗi thứ tìm được thành một **bean definition**: chưa có object nào được tạo.
2. **Xây đồ thị phụ thuộc**: với mỗi bean, container xem constructor cần những kiểu nào.
3. **Tạo bean theo thứ tự phụ thuộc**: `DataSource` trước, rồi `OrderRepository` (cần `DataSource`), rồi `OrderService`... Bean **singleton** (mặc định) được tạo ngay lúc khởi động.
4. **Tiêm phụ thuộc**: gọi constructor với các bean đã tạo.
5. **Hậu xử lý**: chạy các bước khởi tạo, và bọc bean bằng **proxy** nếu cần (transaction, AOP). Bài vòng đời bean và bài AOP đi sâu bước này.
6. Context sẵn sàng; ứng dụng bắt đầu nhận request.

Vì mọi thứ được nối lúc khởi động, lỗi cấu hình (thiếu bean, hai bean cùng kiểu) làm ứng dụng **không khởi động được**, thay vì lỗi lúc đang phục vụ người dùng. Đây là một ưu điểm.

Nhìn gần hơn vào bước 1 và 5, container thực hiện chúng qua các "điểm mở rộng" mà chính Spring và Spring Boot dùng để cắm tính năng vào (rút gọn):

1. **Đọc định nghĩa bean** do một bộ xử lý đặc biệt (`ConfigurationClassPostProcessor`) làm: nó phân tích các class `@Configuration`, đi theo `@ComponentScan`, `@Import`, `@Bean`. Việc quét package đọc thông tin annotation thẳng từ file `.class` mà **không nạp class** vào JVM, nên quét hàng nghìn class vẫn nhanh.
2. **Bean definition** chứa: class hoặc method tạo bean, scope, có lazy không, phụ thuộc tường minh (`@DependsOn`), giá trị tham số constructor. Đây là "bản thiết kế"; có thể bị sửa trước khi bất kỳ bean nào được tạo.
3. **BeanFactoryPostProcessor** được chạy để sửa các bản thiết kế, ví dụ thay chuỗi `${payment.base-url}` bằng giá trị thật từ cấu hình.
4. **BeanPostProcessor** được đăng ký trước, rồi mới tạo các bean thường; mỗi bean thường sau khi tạo đi qua mọi BeanPostProcessor. `@Autowired` trên field, `@PostConstruct`, `@Transactional`, `@Async` đều được thực hiện bởi các BeanPostProcessor có sẵn.

Hệ quả thực tế: hầu hết "phép màu" của Spring không nằm trong container lõi mà trong các post-processor được đăng ký thêm. Khi một annotation "không có tác dụng", câu hỏi đầu tiên là: post-processor xử lý annotation đó có được đăng ký không (ví dụ `@Async` cần `@EnableAsync`)?

### 3.2 Container chọn bean nào để tiêm

Khi constructor của `OrderService` cần một `PaymentClient`, container tìm theo thứ tự:

1. Tìm mọi bean có kiểu **gán được** cho `PaymentClient` (kể cả class cài đặt interface đó).
2. Đúng một bean: dùng bean đó.
3. Không có bean nào: lỗi `NoSuchBeanDefinitionException` ("No qualifying bean of type...").
4. Nhiều bean: nếu tham số có `@Qualifier("tên")` thì chọn theo tên; nếu một bean có `@Primary` thì chọn bean đó; nếu tên tham số trùng tên bean thì chọn theo tên; còn lại lỗi `NoUniqueBeanDefinitionException`.

Nếu tham số có kiểu `List<PaymentClient>` hoặc `Map<String, PaymentClient>`, container tiêm **tất cả** bean phù hợp: đây là cách viết mẫu Strategy rất gọn trong Spring.

Các trường hợp đặc biệt của việc chọn bean:

- **Thứ tự trong `List`** theo `@Order` hoặc interface `Ordered` trên bean (số nhỏ đứng trước); không khai báo thì thứ tự không được đảm bảo. Chuỗi bộ lọc hay chuỗi kiểm tra đơn hàng phải khai báo thứ tự rõ ràng.
- **Kiểu generic tham gia việc chọn** (`Repository<Order>` khác `Repository<Customer>`), vì Spring đọc thông tin generic trong khai báo class (bài Generics).
- **Phụ thuộc tuỳ chọn**: `Optional<FraudClient>` nhận rỗng khi không có bean; `ObjectProvider<FraudClient>` cho phép lấy bean **lúc cần** (lười), kiểm tra có hay không, hoặc lấy bean mới mỗi lần với bean prototype (mục 4.5).
- **Vòng phụ thuộc**: `OrderService` cần `PaymentService`, `PaymentService` lại cần `OrderService`. Với constructor injection, container không thể tạo bên nào trước, khởi động thất bại với `BeanCurrentlyInCreationException`. Từ Spring Boot 2.6, vòng phụ thuộc bị **cấm mặc định** kể cả với field injection (`spring.main.allow-circular-references=false`). Lỗi này là tín hiệu thiết kế: tách phần dùng chung ra bean thứ ba, hoặc đảo chiều phụ thuộc bằng sự kiện.

### 3.3 `@Component` và `@Bean`

| | `@Component` (và biến thể) | `@Bean` trong `@Configuration` |
|---|---|---|
| Đặt ở đâu | Trên class của bạn | Trên method trả về object |
| Ai tạo object | Container gọi constructor | Code trong method của bạn |
| Dùng khi | Class do bạn viết | Class của thư viện (không sửa được để thêm annotation), cần logic tạo phức tạp |

Các biến thể `@Service`, `@Repository`, `@Controller` về cơ bản là `@Component` với ý nghĩa vai trò rõ hơn. Có khác biệt nhỏ: `@Repository` được Spring dịch exception của tầng dữ liệu (ví dụ của JPA) sang cây `DataAccessException` thống nhất; `@Controller` được Spring MVC nhận là nơi xử lý request.

Một chi tiết hay bị hỏi: trong class `@Configuration`, nếu method `@Bean` này gọi method `@Bean` khác, Spring vẫn trả về **cùng một** bean singleton, vì class `@Configuration` được bọc bằng proxy để chặn lời gọi đó.

Proxy đó do CGLIB sinh ra lúc khởi động: một class con của class cấu hình, override mọi method `@Bean` để trước tiên hỏi container "bean này đã có chưa". Hệ quả:

- Class `@Configuration` và method `@Bean` **không được `final`** (CGLIB cần kế thừa và override).
- `@Configuration(proxyBeanMethods = false)` tắt proxy này (chế độ "lite"): khởi động nhanh hơn và dùng được với ảnh native, nhưng gọi trực tiếp method `@Bean` khác sẽ tạo **object mới** mỗi lần. Cách viết đúng ở chế độ này là nhận bean qua tham số của method `@Bean` (như `paymentClient(HttpClient paymentHttpClient, ...)` ở mục 4.2), không gọi method. Các auto-configuration của Spring Boot đều dùng chế độ lite.
- Method `@Bean` trong class chỉ có `@Component` (không phải `@Configuration`) luôn ở chế độ lite.

### 3.4 Giá trị cấu hình đi từ đâu tới bean

`@Value("${payment.base-url}")` và `@ConfigurationProperties` lấy giá trị từ **`Environment`**: một danh sách các nguồn cấu hình xếp theo độ ưu tiên. Với Spring Boot, thứ tự từ cao xuống thấp (rút gọn): tham số dòng lệnh, biến môi trường hệ điều hành, file `application-{profile}.yml`, file `application.yml`, giá trị mặc định trong code. Nguồn cao hơn ghi đè nguồn thấp hơn với cùng một khoá.

Biến môi trường được ánh xạ theo **relaxed binding**: `PAYMENT_BASE_URL` khớp với `payment.base-url` (chữ hoa, gạch dưới thay dấu chấm, bỏ gạch ngang). Đó là cách mỗi môi trường Kubernetes đổi cấu hình mà không cần sửa file.

Hai cách đưa cấu hình vào bean khác nhau ở thời điểm và mức kiểm tra:

| | `@Value` | `@ConfigurationProperties` |
|---|---|---|
| Đơn vị | Một giá trị | Cả nhóm có tiền tố chung |
| Chuyển kiểu | Có (chuỗi sang `Duration`, `int`...) | Có, kể cả object lồng nhau và danh sách |
| Relaxed binding | Hạn chế | Đầy đủ |
| Kiểm tra hợp lệ | Không | Có, với `@Validated` và Bean Validation |
| Hợp với | Một hai giá trị lẻ | Cấu hình của một tích hợp (cổng thanh toán, client) |

Giá trị thiếu và không có mặc định làm khởi động thất bại ngay (`Could not resolve placeholder`), đúng tinh thần "lỗi cấu hình phải lộ lúc khởi động" ở mục 3.1.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây viết lại order service của ShopNow theo DI.

### 4.1 Constructor injection

Đoạn code dưới đây khai báo `OrderService` là bean và nhận phụ thuộc qua constructor. Để ý: field `final`, không có `@Autowired` (class chỉ có một constructor thì Spring tự dùng nó, từ Spring 4.3).

```java
@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payment;

    public OrderService(OrderRepository orders, PaymentClient payment) {   // Spring gọi constructor này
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

Unit test không cần Spring, chỉ cần tự `new`:

```java
var fakePayment = new FakePaymentClient();
var service = new OrderService(new InMemoryOrderRepository(), fakePayment);
service.placeOrder(cart);
assertThat(fakePayment.charged()).isTrue();
```

Đây là phép thử tốt nhất cho DI: class test được mà không cần khởi động container.

### 4.2 `@Bean` cho class của thư viện

`HttpClient` của JDK không có `@Component` và cần cấu hình timeout. Đoạn code dưới đây tạo nó bằng `@Bean`, lấy giá trị từ cấu hình:

```java
@Configuration
public class PaymentClientConfig {

    @Bean
    HttpClient paymentHttpClient(@Value("${payment.connect-timeout:2s}") Duration timeout) {
        return HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Bean
    PaymentClient paymentClient(HttpClient paymentHttpClient, @Value("${payment.base-url}") String baseUrl) {
        return new VnpayPaymentClient(paymentHttpClient, baseUrl);
    }
}
```

Timeout và URL giờ nằm trong `application.yml`, mỗi môi trường một giá trị, không cần build lại.

### 4.3 Nhiều bean cùng kiểu

ShopNow có hai cổng thanh toán. Đoạn code dưới đây cho thấy ba cách chọn bean:

```java
@Component("vnpay") class VnpayPaymentClient implements PaymentClient { ... }
@Component("momo")  @Primary class MomoPaymentClient implements PaymentClient { ... }

// 1. Không chỉ định: nhận bean @Primary (momo)
public RefundService(PaymentClient client) { ... }

// 2. Chỉ định rõ bằng @Qualifier
public ReconciliationService(@Qualifier("vnpay") PaymentClient client) { ... }

// 3. Nhận tất cả và chọn lúc chạy (Strategy)
public PaymentRouter(Map<String, PaymentClient> clients) {   // key = tên bean
    this.clients = clients;
}
```

Cách 3 hợp khi cổng thanh toán được chọn theo dữ liệu của từng đơn; thêm cổng mới chỉ cần thêm một class `@Component`.

### 4.4 Gom cấu hình cổng thanh toán bằng `@ConfigurationProperties`

Các `@Value` rải rác ở mục 4.2 chuyển thành một record được kiểm tra hợp lệ lúc khởi động:

```java
@ConfigurationProperties(prefix = "payment")
@Validated
public record PaymentProperties(
        @NotNull URI baseUrl,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @NotBlank String merchantId) {}

@Configuration
@EnableConfigurationProperties(PaymentProperties.class)
public class PaymentClientConfig {

    @Bean
    PaymentClient paymentClient(PaymentProperties props) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(props.connectTimeout()).build();
        return new VnpayPaymentClient(http, props.baseUrl(), props.readTimeout(), props.merchantId());
    }
}
```

```yaml
payment:
  base-url: https://sandbox.vnpay.example/api
  connect-timeout: 1s
  merchant-id: ${PAYMENT_MERCHANT_ID}      # lấy từ biến môi trường, không ghi vào file
```

Các điểm quyết định:

1. **Record được gán qua constructor** (Spring Boot 3 tự nhận ra), nên cấu hình là bất biến sau khi khởi động.
2. **`@Validated`** kèm ràng buộc Bean Validation: thiếu `merchant-id` thì ứng dụng không khởi động, với thông báo chỉ rõ thuộc tính nào sai, thay vì lỗi lúc thanh toán đơn đầu tiên.
3. **`Duration` nhận giá trị dạng `1s`, `500ms`, `2m`**: không còn nhầm đơn vị giữa giây và mili giây.
4. **Bí mật** (`merchant-id`, khoá API) đi từ biến môi trường hoặc kho bí mật, không nằm trong file cấu hình trong git.

### 4.5 Phụ thuộc tuỳ chọn và chọn cài đặt theo cấu hình

Dịch vụ kiểm tra gian lận chỉ có ở môi trường production; ở staging không có bean `FraudClient`. Thay vì `if (env == "prod")` trong code, để container quyết định:

```java
@Configuration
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
        fraud.ifAvailable(client -> client.assess(order));   // không có bean thì bỏ qua
        // ... phần còn lại
    }
}
```

`@ConditionalOnProperty` là một trong các điều kiện mà auto-configuration của Spring Boot dùng (bài Auto-configuration); áp dụng nó cho bean của chính bạn giữ code nghiệp vụ không biết gì về môi trường. Khi một tính năng **bắt buộc** ở production, đừng dùng phụ thuộc tuỳ chọn: thiếu bean phải làm ứng dụng không khởi động, không được âm thầm bỏ qua.

### 4.6 Test cấu hình bean mà không khởi động cả ứng dụng

`@SpringBootTest` khởi động toàn bộ context, chậm và kéo theo database. Để kiểm tra riêng phần nối bean của `PaymentClientConfig`, Spring Boot có `ApplicationContextRunner`: tạo một context nhỏ chỉ với cấu hình được chỉ định, chạy trong vài chục mili giây.

```java
class PaymentClientConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PaymentClientConfig.class);

    @Test
    void createsClientWhenConfigured() {
        runner.withPropertyValues("payment.base-url=https://sandbox.example", "payment.merchant-id=SHOPNOW")
              .run(ctx -> assertThat(ctx).hasSingleBean(PaymentClient.class));
    }

    @Test
    void failsFastWithoutMerchantId() {
        runner.withPropertyValues("payment.base-url=https://sandbox.example")
              .run(ctx -> assertThat(ctx).hasFailed());                 // validation chặn lúc khởi động
    }
}
```

Hai test này khẳng định đúng hai hành vi quan trọng của mục 4.4: có cấu hình thì có bean, thiếu cấu hình thì khởi động thất bại. Cùng kỹ thuật dùng để test `@ConditionalOnProperty` ở mục 4.5: bật và tắt `fraud.enabled`, khẳng định `hasSingleBean` hoặc `doesNotHaveBean(FraudClient.class)`.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây thường xuất hiện ngay lúc khởi động, kèm thông báo khá rõ nếu biết đọc.

### 5.1 "No qualifying bean of type ... available"

- **Triệu chứng:** ứng dụng không khởi động, báo thiếu bean.
- **Nguyên nhân:** class không có annotation; class nằm ngoài package được quét (package của class `@SpringBootApplication` và các package con); hoặc bean bị tắt bởi điều kiện/profile.
- **Cách sửa:** thêm annotation, chuyển class vào đúng package, hoặc khai báo `@Bean`.

### 5.2 "expected single matching bean but found 2"

- **Triệu chứng:** `NoUniqueBeanDefinitionException` lúc khởi động.
- **Nguyên nhân:** có nhiều bean cùng kiểu mà nơi tiêm không chỉ định.
- **Cách sửa:** `@Qualifier` ở nơi tiêm, `@Primary` cho bean mặc định, hoặc nhận `List`/`Map`.

### 5.3 Phụ thuộc vòng tròn

- **Triệu chứng:** "The dependencies of some of the beans in the application context form a cycle".
- **Nguyên nhân:** `OrderService` cần `InventoryService`, `InventoryService` lại cần `OrderService`. Từ Spring Boot 2.6, vòng phụ thuộc bị cấm mặc định.
- **Cách sửa:** đây là dấu hiệu thiết kế: tách phần dùng chung ra bean thứ ba, hoặc dùng sự kiện (`ApplicationEvent`) để một bên không cần biết bên kia. Không nên bật lại `spring.main.allow-circular-references` để "chữa cháy".

:::pitfall Field injection che giấu thiết kế xấu
`@Autowired` trên field cho phép thêm phụ thuộc thứ mười mà không thấy "đau": constructor không dài ra, class vẫn biên dịch. Kết quả là class làm quá nhiều việc, test phải dựng cả Spring context hoặc dùng reflection để gán field. Constructor injection làm số phụ thuộc hiện rõ, field `final` và test chỉ cần `new`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Ba kiểu injection:**

| Kiểu | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| **Constructor** | Phụ thuộc rõ ràng, field `final`, test không cần Spring, phát hiện vòng phụ thuộc sớm | Constructor dài nếu nhiều phụ thuộc (đó cũng là tín hiệu nên tách class) | Mặc định |
| Setter | Phụ thuộc tuỳ chọn, đổi được sau khi tạo | Object có thể ở trạng thái thiếu phụ thuộc | Phụ thuộc thật sự tuỳ chọn |
| Field | Ngắn | Ẩn phụ thuộc, không `final`, khó test | Chỉ trong test (`@Autowired` vào class test) |

**`@Component` hay `@Bean`:** class do bạn viết và chỉ có một cách tạo thì `@Component`; class của thư viện hoặc cần nhiều biến thể cấu hình thì `@Bean`.

## 7. Góc phỏng vấn

Câu hỏi IoC/DI kiểm tra bạn hiểu **vì sao**, không chỉ thuộc annotation.

:::interview "IoC và DI là gì? Vì sao dùng constructor injection?"
Trả lời: IoC là class không tự tạo phụ thuộc, việc đó giao cho bên ngoài; DI là cách thực hiện bằng cách truyền phụ thuộc vào (constructor, setter, field); trong Spring, `ApplicationContext` tạo bean, nối chúng và quản lý vòng đời. Lợi ích cụ thể: test thay phụ thuộc giả, đổi cài đặt bằng cấu hình, dùng chung tài nguyên, và là nền cho proxy (`@Transactional`). Constructor injection: phụ thuộc rõ, field `final`, test không cần Spring, phát hiện vòng phụ thuộc lúc khởi động. Bị trừ điểm: chỉ nói "Spring tự `@Autowired` cho mình".
:::

:::interview "@Component khác @Bean thế nào? @Service, @Repository khác nhau gì?"
`@Component` đặt trên class, container gọi constructor; `@Bean` đặt trên method trong `@Configuration`, code của bạn tạo object, dùng cho class thư viện hoặc logic tạo phức tạp. `@Service`, `@Repository`, `@Controller` là biến thể của `@Component`; `@Repository` thêm việc dịch exception dữ liệu sang `DataAccessException`, `@Controller` được MVC nhận làm handler. Điểm cộng: nhắc proxy của `@Configuration` giữ singleton khi method `@Bean` gọi nhau.
:::

## Key takeaways

- IoC: class không tự tạo phụ thuộc; DI: phụ thuộc được truyền vào; Spring container tạo và nối các bean.
- Mặc định dùng constructor injection: phụ thuộc rõ, field `final`, unit test chỉ cần `new`.
- `@Component` cho class của bạn; `@Bean` cho class thư viện hoặc cần logic tạo riêng.
- Nhiều bean cùng kiểu: `@Primary`, `@Qualifier`, hoặc tiêm `List`/`Map` cho mẫu Strategy.
- Lỗi cấu hình bean lộ ra lúc khởi động; vòng phụ thuộc là dấu hiệu cần tách thiết kế.
