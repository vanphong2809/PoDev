---
id: art-spring-ioc-di
slug: spring-ioc-di
title: "IoC và Dependency Injection trong Spring: bean, container và constructor injection"
summary: "Inversion of Control và Dependency Injection giải quyết vấn đề gì, Spring container tạo và nối các bean ra sao, @Component khác @Bean thế nào, và vì sao nên dùng constructor injection."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 25
tags: [spring, ioc, dependency-injection, bean, applicationcontext, constructor-injection]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-01, q-spring-02, q-spring-03]
relatedArticles: [spring-bean-scope-lifecycle, spring-boot-basics, spring-application-context-internals, spring-application-events]
---

Mọi ứng dụng Spring đều xây trên một ý tưởng: object **không tự tạo** những thứ nó cần, mà được **đưa vào** từ bên ngoài. Ý tưởng này có tên là Inversion of Control (IoC) và Dependency Injection (DI).

Nhờ nó, code Spring dễ test và dễ thay thế. Nó cũng là nền cho mọi tính năng phía sau như `@Transactional`, AOP hay auto-configuration. Vì vậy câu hỏi "IoC và DI là gì" gần như luôn mở đầu phần Spring của buổi phỏng vấn.

## 1. Tổng quan: IoC và Dependency Injection là gì và tại sao cần

Mục này trả lời hai câu hỏi: khi object tự tạo phụ thuộc của nó thì có vấn đề gì, và Spring giải quyết vấn đề đó bằng cách nào.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của order service ở **ShopNow** được viết theo kiểu mỗi class tự `new` thứ nó cần:

```text
OrderService  --new-->  PaymentClient  --new-->  HttpClient (timeout cứng 5 s)
              --new-->  OrderRepository --new--> DataSource (URL database cứng trong code)
```

Cách viết này gây ra bốn vấn đề:

- **Không test được riêng `OrderService`.** Muốn chạy thử nó, bạn buộc phải gọi cổng thanh toán thật và database thật, vì chính nó tự tạo các object đó.
- **Đổi cài đặt phải sửa code.** Chuyển cổng thanh toán từ ngân hàng A sang ngân hàng B nghĩa là mở `OrderService` ra sửa, dù logic đặt hàng không đổi gì.
- **Không dùng chung được tài nguyên.** Mười service cùng cần `DataSource` thì mỗi service tự tạo một cái, thành mười connection pool. Database bị mở quá nhiều kết nối.
- **Cấu hình nằm rải rác trong code.** URL và timeout viết cứng trong class, nên mỗi môi trường (dev, staging, production) phải build lại.

### 1.2 IoC và Dependency Injection là gì

**Dependency** (phụ thuộc) là object mà một class cần để làm việc. Ví dụ: `OrderService` cần `PaymentClient` để thu tiền và `OrderRepository` để lưu đơn.

**Inversion of Control** (IoC, đảo ngược điều khiển) là một nguyên tắc: class **không tự quyết định và tự tạo** phụ thuộc của mình. Việc đó được giao cho một thành phần bên ngoài. "Đảo ngược" ở đây nghĩa là quyền điều khiển việc tạo object chuyển từ class sang bên ngoài.

**Dependency Injection** (DI) là cách thực hiện IoC phổ biến nhất. Phụ thuộc được **truyền vào** class, thường qua constructor, đôi khi qua setter hoặc field.

Trong Spring, "thành phần bên ngoài" đó là **IoC container**, cụ thể là `ApplicationContext`. Container làm bốn việc:

1. Đọc cấu hình để biết cần tạo những object nào.
2. Tạo các object đó. Object do container tạo và quản lý được gọi là **bean**.
3. Nối các bean với nhau: đưa bean này vào bean kia.
4. Quản lý vòng đời của chúng, từ lúc tạo tới lúc huỷ.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một nhà hàng. Đầu bếp không tự đi chợ, không tự mua dao, không tự lắp bếp. Quản lý nhà hàng chuẩn bị sẵn và **đưa tới** đúng nguyên liệu, dụng cụ mà đầu bếp cần. Muốn đổi nhà cung cấp rau, chỉ quản lý phải biết; đầu bếp vẫn nấu như cũ.

Phép so sánh này còn thiếu một điểm. Container của Spring không chỉ đưa đồ tới; nó còn tự quyết định **thứ tự** chuẩn bị (bean nào tạo trước) dựa trên việc bean nào cần bean nào.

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

Mũi tên `^` đọc là "được đưa vào": `DataSource` được đưa vào `OrderRepository`, `OrderRepository` được đưa vào `OrderService`, và cứ thế.

### 1.3 Dùng để làm gì

- **Test dễ:** trong unit test, truyền một `PaymentClient` giả vào `OrderService` thay cho cổng thanh toán thật.
- **Thay cài đặt mà không sửa code:** đổi cổng thanh toán chỉ bằng cấu hình hoặc bằng một bean khác.
- **Dùng chung tài nguyên:** cả ứng dụng dùng một `DataSource` và một connection pool.
- **Cấu hình theo môi trường:** URL, timeout được đọc từ `application.yml`, không nằm trong code.
- **Làm nền cho tính năng khác:** vì chính container tạo object, nó có thể bọc object bằng **proxy** (object đứng thay) để thêm transaction, cache, bảo mật.

### 1.4 Vì sao chọn DI của Spring (và khi nào không cần)

| Cách lấy phụ thuộc | Ưu điểm | Nhược điểm |
|---|---|---|
| Tự `new` trong class | Đơn giản | Ràng buộc cứng, không test được, không dùng chung |
| Singleton tĩnh (`PaymentClient.getInstance()`) | Dùng chung được | Phụ thuộc bị ẩn, khó thay khi test |
| Service locator (hỏi một registry) | Linh hoạt | Phụ thuộc ẩn trong thân method |
| **DI qua constructor (Spring)** | Phụ thuộc rõ ràng, test dễ, container lo vòng đời | Phải hiểu container; lỗi cấu hình lộ ra lúc khởi động |

**Khi nào không cần container:**

- **Thư viện nhỏ hoặc công cụ dòng lệnh vài class.** Bạn tự truyền phụ thuộc qua constructor là đủ. DI là một cách viết code, không bắt buộc phải có framework.
- **Object chỉ chứa dữ liệu** như DTO, entity, value object. Chúng không phải bean; cứ `new` bình thường.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OOP trong Java](java-oop-fundamentals), phần interface và composition.

- **Mục 2:** thuật ngữ (bean, container, component scan, `@Configuration`...).
- **Mục 3:** container khởi động, tìm bean và nối chúng như thế nào.
- **Mục 4:** viết lại order service bằng constructor injection; dùng `@Component` và `@Bean`; xử lý khi có hai bean cùng kiểu.
- **Mục 5–6:** các lỗi khởi động hay gặp; cách chọn kiểu injection.
- **Mục 7:** cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được IoC/DI bằng ví dụ thật, khai báo bean đúng cách, và đọc hiểu được lỗi khởi động "No qualifying bean".

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong toàn bộ nhóm bài Spring. Bạn chưa cần nhớ hết ngay; mục 3 sẽ gặp lại từng khái niệm trong ngữ cảnh cụ thể.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Bean** | Object do Spring container tạo và quản lý | `OrderService`, `DataSource` |
| **IoC container / `ApplicationContext`** | Thành phần tạo, nối và quản lý bean | Context của order service |
| **Bean definition** | "Công thức" mô tả cách tạo một bean: class nào, scope gì, cần phụ thuộc nào | Đọc từ `@Component` hoặc `@Bean` |
| **Component scan** | Quét package để tìm class có `@Component` và các biến thể | Quét `com.shopnow.order` |
| **Stereotype annotation** | Các biến thể của `@Component` nói rõ vai trò: `@Service`, `@Repository`, `@Controller` | `@Service class OrderService` |
| **`@Configuration` / `@Bean`** | Class cấu hình, và method tự viết code tạo bean | `@Bean HttpClient paymentHttpClient()` |
| **Constructor injection** | Phụ thuộc được truyền qua constructor | `OrderService(PaymentClient c, ...)` |
| **Field injection** | Đặt `@Autowired` trực tiếp lên field | `@Autowired PaymentClient client;` |
| **`@Primary` / `@Qualifier`** | Chọn bean khi có nhiều bean cùng kiểu | `@Qualifier("vnpay")` |

**Mô hình tư duy:** hãy viết class như thể **không có Spring**. Mọi thứ class cần đều nằm trong tham số constructor.

Khi đó, Spring chỉ là "người gọi constructor hộ bạn", với đúng các object đã được tạo trước đó. Phép thử đơn giản: nếu bạn test được class bằng cách tự `new` nó với vài object giả, bạn đang dùng DI đúng.

## 3. Cơ chế hoạt động

Mục này đi theo những gì xảy ra khi order service khởi động: từ lúc chưa có bean nào, tới lúc mọi bean đã được tạo và nối xong.

### 3.1 Container khởi động

Nhìn từ ngoài vào, quá trình khởi động gồm sáu bước:

1. **Đọc định nghĩa bean.** Container quét các package được chỉ định để tìm class có `@Component` (hoặc `@Service`, `@Repository`, `@Controller`, `@Configuration`). Nó cũng đọc các method `@Bean` trong class `@Configuration`. Mỗi thứ tìm được thành một **bean definition**. Ở bước này **chưa có object nào được tạo**.
2. **Xây đồ thị phụ thuộc.** Với mỗi bean, container xem constructor cần những kiểu nào, từ đó biết bean nào cần bean nào.
3. **Tạo bean theo thứ tự phụ thuộc.** `DataSource` được tạo trước, rồi tới `OrderRepository` (cần `DataSource`), rồi `OrderService`... Bean có scope **singleton** (mặc định) được tạo ngay lúc khởi động.
4. **Tiêm phụ thuộc.** Container gọi constructor và truyền vào các bean đã tạo ở bước trước.
5. **Hậu xử lý.** Container chạy các bước khởi tạo, và bọc bean bằng **proxy** nếu cần (cho transaction, AOP). Bài vòng đời bean và bài AOP đi sâu vào bước này.
6. **Context sẵn sàng.** Ứng dụng bắt đầu nhận request.

Vì mọi thứ được nối ngay lúc khởi động, lỗi cấu hình (thiếu bean, hai bean cùng kiểu) làm ứng dụng **không khởi động được**. Nghe có vẻ phiền, nhưng đây là ưu điểm: lỗi lộ ra khi deploy, chứ không phải lúc đang phục vụ khách hàng.

### 3.2 Bên trong bước đọc cấu hình và hậu xử lý

Bước 1 và bước 5 ở trên không do container lõi tự làm. Chúng được thực hiện qua các **điểm mở rộng** (extension point): những chỗ cho phép cắm thêm code vào quá trình khởi động. Chính Spring và Spring Boot dùng các điểm này để thêm tính năng. Rút gọn, có bốn ý cần biết.

**Ai đọc định nghĩa bean.** Một bộ xử lý đặc biệt tên là `ConfigurationClassPostProcessor` phân tích các class `@Configuration`, rồi đi theo các chỉ dẫn `@ComponentScan`, `@Import`, `@Bean`.

Khi quét package, nó đọc thông tin annotation thẳng từ file `.class` mà **không nạp class** vào JVM. Nhờ vậy quét hàng nghìn class vẫn nhanh.

**Bean definition chứa gì.** Nó ghi: class hoặc method dùng để tạo bean, scope, có tạo lười (lazy) không, các phụ thuộc khai báo tường minh (`@DependsOn`), và giá trị tham số constructor. Đây là "bản thiết kế", và nó **vẫn sửa được** trước khi bất kỳ bean nào được tạo.

**BeanFactoryPostProcessor sửa bản thiết kế.** Đây là loại post-processor chạy trên bean definition, trước khi có bean. Ví dụ, nó thay chuỗi `${payment.base-url}` bằng giá trị thật lấy từ cấu hình.

**BeanPostProcessor xử lý từng bean đã tạo.** Các BeanPostProcessor được đăng ký trước, sau đó container mới tạo các bean thường. Mỗi bean thường, ngay sau khi được tạo, đi qua lần lượt mọi BeanPostProcessor.

`@Autowired` trên field, `@PostConstruct`, `@Transactional`, `@Async` đều được thực hiện bởi các BeanPostProcessor có sẵn.

**Hệ quả thực tế:** phần lớn "phép màu" của Spring không nằm trong container lõi, mà nằm trong các post-processor được đăng ký thêm. Vì vậy khi một annotation "không có tác dụng", câu hỏi đầu tiên nên là: post-processor xử lý annotation đó đã được đăng ký chưa? Ví dụ, `@Async` chỉ chạy khi có `@EnableAsync`.

### 3.3 Container chọn bean nào để tiêm

Giả sử constructor của `OrderService` cần một `PaymentClient`. Container tìm bean theo các bước:

1. Tìm mọi bean có kiểu **gán được** cho `PaymentClient`, kể cả các class cài đặt interface đó.
2. Nếu có **đúng một** bean: dùng bean đó.
3. Nếu **không có** bean nào: báo lỗi `NoSuchBeanDefinitionException` ("No qualifying bean of type...").
4. Nếu có **nhiều** bean, container thử lần lượt:
   - tham số có `@Qualifier("tên")` thì chọn theo tên đó;
   - nếu không, một bean có `@Primary` thì chọn bean đó;
   - nếu không, tên tham số trùng tên một bean thì chọn bean đó;
   - nếu vẫn không chọn được: báo lỗi `NoUniqueBeanDefinitionException`.

Có một trường hợp đặc biệt rất hữu ích. Nếu tham số có kiểu `List<PaymentClient>` hoặc `Map<String, PaymentClient>`, container tiêm **tất cả** bean phù hợp thay vì chọn một. Đây là cách viết mẫu Strategy rất gọn trong Spring (ví dụ ở mục 4.3).

Ngoài ra còn bốn tình huống bạn sẽ gặp khi làm thật.

**Thứ tự phần tử trong `List`.** Thứ tự được quyết định bởi `@Order` hoặc interface `Ordered` trên bean; số nhỏ đứng trước. Nếu không khai báo, thứ tự **không được đảm bảo**. Vì vậy các chuỗi xử lý có thứ tự, như chuỗi bộ lọc hay chuỗi kiểm tra đơn hàng, phải khai báo thứ tự rõ ràng.

**Kiểu generic cũng được dùng để chọn bean.** `Repository<Order>` và `Repository<Customer>` được coi là hai kiểu khác nhau. Spring làm được điều này vì nó đọc thông tin generic ghi trong khai báo class (xem bài Generics).

**Phụ thuộc tuỳ chọn.** Có hai cách khai báo một phụ thuộc "có thì dùng, không có cũng được":

- `Optional<FraudClient>`: nhận `Optional` rỗng khi không có bean.
- `ObjectProvider<FraudClient>`: không lấy bean ngay mà lấy **lúc cần**. Nó cho phép kiểm tra bean có tồn tại không, và với bean prototype thì lấy được bean mới mỗi lần gọi. Ví dụ ở mục 4.5.

**Vòng phụ thuộc.** `OrderService` cần `PaymentService`, mà `PaymentService` lại cần `OrderService`. Với constructor injection, container không thể tạo bên nào trước, nên khởi động thất bại với `BeanCurrentlyInCreationException`.

Từ Spring Boot 2.6, vòng phụ thuộc bị **cấm mặc định**, kể cả khi dùng field injection (thuộc tính `spring.main.allow-circular-references` mặc định là `false`). Lỗi này là một tín hiệu về thiết kế. Cách sửa đúng là tách phần dùng chung ra một bean thứ ba, hoặc đảo chiều phụ thuộc bằng sự kiện.

### 3.4 `@Component` và `@Bean`

Có hai cách chính để khai báo bean. Bảng dưới so sánh chúng:

| | `@Component` (và biến thể) | `@Bean` trong `@Configuration` |
|---|---|---|
| Đặt ở đâu | Trên class của bạn | Trên method trả về object |
| Ai tạo object | Container gọi constructor | Code bạn viết trong method |
| Dùng khi | Class do bạn viết | Class của thư viện (không sửa được để thêm annotation), hoặc cần logic tạo phức tạp |

Các biến thể `@Service`, `@Repository`, `@Controller` về cơ bản là `@Component`, chỉ nói rõ hơn vai trò của class. Hai biến thể có thêm hành vi riêng:

- `@Repository`: Spring dịch exception của tầng dữ liệu (ví dụ exception của JPA) sang cây `DataAccessException` thống nhất.
- `@Controller`: Spring MVC nhận class này là nơi xử lý request.

#### Proxy của class `@Configuration`

Một chi tiết hay bị hỏi: trong class `@Configuration`, nếu method `@Bean` này gọi method `@Bean` khác, bạn vẫn nhận về **cùng một** bean singleton, không phải object mới.

Lý do là class `@Configuration` được bọc bằng proxy. Lúc khởi động, thư viện CGLIB sinh ra một class con của class cấu hình. Class con này override mọi method `@Bean`: trước khi chạy code của bạn, nó hỏi container "bean này đã có chưa", có rồi thì trả luôn bean cũ.

Cơ chế này kéo theo ba hệ quả:

- **Class `@Configuration` và method `@Bean` không được `final`**, vì CGLIB cần kế thừa class và override method.
- **`@Configuration(proxyBeanMethods = false)` tắt proxy này**, gọi là chế độ "lite". Khởi động nhanh hơn và dùng được với native image. Đổi lại, gọi trực tiếp một method `@Bean` khác sẽ tạo **object mới** mỗi lần. Ở chế độ lite, cách viết đúng là nhận bean qua tham số của method `@Bean` (như `paymentClient(HttpClient paymentHttpClient, ...)` ở mục 4.2), thay vì gọi method. Các auto-configuration của Spring Boot đều dùng chế độ lite.
- **Method `@Bean` trong class chỉ có `@Component`** (không phải `@Configuration`) luôn chạy ở chế độ lite.

### 3.5 Giá trị cấu hình đi từ đâu tới bean

`@Value("${payment.base-url}")` và `@ConfigurationProperties` đều lấy giá trị từ **`Environment`**. `Environment` là một danh sách các nguồn cấu hình, xếp theo độ ưu tiên.

Với Spring Boot, thứ tự từ cao xuống thấp (rút gọn) là:

1. Tham số dòng lệnh (`--payment.base-url=...`).
2. Biến môi trường của hệ điều hành.
3. File `application-{profile}.yml`.
4. File `application.yml`.
5. Giá trị mặc định trong code.

Với cùng một khoá, nguồn cao hơn ghi đè nguồn thấp hơn.

Biến môi trường được ánh xạ theo quy tắc **relaxed binding**: viết hoa, dùng gạch dưới thay dấu chấm, bỏ gạch ngang. Ví dụ `PAYMENT_BASE_URL` khớp với `payment.base-url`. Đây là cách mỗi môi trường Kubernetes đổi cấu hình mà không cần sửa file.

Hai cách đưa cấu hình vào bean khác nhau ở phạm vi và mức kiểm tra:

| | `@Value` | `@ConfigurationProperties` |
|---|---|---|
| Đơn vị | Một giá trị | Cả nhóm giá trị có chung tiền tố |
| Chuyển kiểu | Có (chuỗi sang `Duration`, `int`...) | Có, kể cả object lồng nhau và danh sách |
| Relaxed binding | Hạn chế | Đầy đủ |
| Kiểm tra hợp lệ | Không | Có, với `@Validated` và Bean Validation |
| Hợp với | Một hai giá trị lẻ | Cấu hình của cả một tích hợp (cổng thanh toán, client) |

Nếu một giá trị bị thiếu và không có mặc định, ứng dụng dừng ngay lúc khởi động với lỗi `Could not resolve placeholder`. Điều này đúng với tinh thần ở mục 3.1: lỗi cấu hình phải lộ ra lúc khởi động.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây viết lại order service của ShopNow theo DI, đi từ trường hợp đơn giản nhất tới các tình huống hay gặp khi làm thật.

### 4.1 Constructor injection

Đoạn code dưới đây khai báo `OrderService` là bean và nhận phụ thuộc qua constructor. Để ý hai điểm: các field là `final`, và constructor không có `@Autowired`. Từ Spring 4.3, nếu class chỉ có một constructor, Spring tự dùng constructor đó.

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

Trong unit test, bạn không cần Spring. Chỉ cần tự `new` với các object giả:

```java
var fakePayment = new FakePaymentClient();
var service = new OrderService(new InMemoryOrderRepository(), fakePayment);
service.placeOrder(cart);
assertThat(fakePayment.charged()).isTrue();
```

Test này chạy trong vài mili giây và không gọi cổng thanh toán thật. Đây là phép thử tốt nhất cho DI: class test được mà không cần khởi động container.

### 4.2 `@Bean` cho class của thư viện

`HttpClient` của JDK không có `@Component`, và bạn không sửa được code của nó để thêm vào. Nó cũng cần được cấu hình timeout. Đoạn code dưới đây tạo nó bằng `@Bean`, lấy giá trị từ cấu hình:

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

Để ý method thứ hai nhận `HttpClient` qua tham số, chứ không gọi `paymentHttpClient()`. Đây là cách viết an toàn ở cả chế độ proxy lẫn chế độ lite (mục 3.4).

Kết quả: timeout và URL giờ nằm trong `application.yml`. Mỗi môi trường đặt một giá trị riêng mà không cần build lại.

### 4.3 Nhiều bean cùng kiểu

ShopNow tích hợp hai cổng thanh toán, cả hai đều cài đặt `PaymentClient`. Đoạn code dưới đây cho thấy ba cách chọn bean ở nơi cần dùng:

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

Mỗi cách hợp với một tình huống:

- **Cách 1** hợp khi phần lớn nơi dùng đều cần cùng một cổng mặc định.
- **Cách 2** hợp khi một service cụ thể chỉ làm việc với một cổng, ví dụ đối soát riêng với VNPay.
- **Cách 3** hợp khi cổng thanh toán được chọn theo dữ liệu của từng đơn. Thêm cổng mới chỉ cần thêm một class `@Component`, không sửa `PaymentRouter`.

### 4.4 Gom cấu hình cổng thanh toán bằng `@ConfigurationProperties`

Các `@Value` rải rác ở mục 4.2 có thể gom lại thành một record. Record này được kiểm tra hợp lệ ngay lúc khởi động:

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

File cấu hình tương ứng:

```yaml
payment:
  base-url: https://sandbox.vnpay.example/api
  connect-timeout: 1s
  merchant-id: ${PAYMENT_MERCHANT_ID}      # lấy từ biến môi trường, không ghi vào file
```

Cách viết này có bốn điểm đáng chú ý:

1. **Record được gán giá trị qua constructor.** Spring Boot 3 tự nhận ra điều này. Kết quả là cấu hình không đổi được sau khi khởi động.
2. **`@Validated` kết hợp ràng buộc Bean Validation** (`@NotNull`, `@NotBlank`). Nếu thiếu `merchant-id`, ứng dụng không khởi động, kèm thông báo chỉ rõ thuộc tính nào sai. Bạn không phải đợi tới lúc thanh toán đơn đầu tiên mới phát hiện.
3. **`Duration` nhận giá trị dạng `1s`, `500ms`, `2m`.** Không còn nhầm đơn vị giữa giây và mili giây.
4. **Giá trị bí mật** (`merchant-id`, khoá API) đi từ biến môi trường hoặc kho bí mật. Chúng không nằm trong file cấu hình được commit vào git.

### 4.5 Phụ thuộc tuỳ chọn và chọn cài đặt theo cấu hình

Dịch vụ kiểm tra gian lận chỉ có ở production; ở staging không có bean `FraudClient`. Thay vì viết `if (env == "prod")` trong code nghiệp vụ, hãy để container quyết định có tạo bean hay không:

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

Đoạn code hoạt động như sau:

- `@ConditionalOnProperty` chỉ tạo bean `FraudClient` khi `fraud.enabled=true`. Đây cũng là loại điều kiện mà auto-configuration của Spring Boot dùng (xem bài Auto-configuration).
- `CheckoutService` nhận `ObjectProvider` thay vì `FraudClient`. Khi gọi `ifAvailable`, nếu có bean thì chạy, không có thì bỏ qua.

Nhờ vậy, code nghiệp vụ không cần biết nó đang chạy ở môi trường nào.

:::pitfall Đừng dùng phụ thuộc tuỳ chọn cho tính năng bắt buộc
Nếu kiểm tra gian lận là **bắt buộc** ở production, đừng khai báo nó là tuỳ chọn. Thiếu bean phải làm ứng dụng không khởi động được, chứ không được âm thầm bỏ qua bước kiểm tra.
:::

### 4.6 Test cấu hình bean mà không khởi động cả ứng dụng

`@SpringBootTest` khởi động toàn bộ context: chậm, và kéo theo cả database. Nếu bạn chỉ muốn kiểm tra phần nối bean của `PaymentClientConfig`, Spring Boot có công cụ nhẹ hơn là `ApplicationContextRunner`. Nó tạo một context nhỏ chỉ chứa cấu hình được chỉ định, chạy trong vài chục mili giây.

Đoạn test dưới đây kiểm tra hai hành vi của mục 4.4:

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

Test thứ nhất khẳng định có đủ cấu hình thì có bean. Test thứ hai khẳng định thiếu cấu hình thì khởi động thất bại.

Cùng kỹ thuật này dùng được để test `@ConditionalOnProperty` ở mục 4.5. Bạn chạy hai lần, một lần bật và một lần tắt `fraud.enabled`, rồi khẳng định `hasSingleBean(FraudClient.class)` hoặc `doesNotHaveBean(FraudClient.class)`.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây thường xuất hiện ngay lúc khởi động. Thông báo lỗi của Spring khá rõ nếu bạn biết đọc.

### 5.1 "No qualifying bean of type ... available"

- **Triệu chứng:** ứng dụng không khởi động, log báo thiếu bean của một kiểu nào đó.
- **Nguyên nhân:** có ba khả năng hay gặp:
  - class quên annotation (`@Service`, `@Component`...);
  - class nằm ngoài vùng được quét. Mặc định Spring Boot chỉ quét package chứa class `@SpringBootApplication` và các package con của nó;
  - bean bị tắt bởi một điều kiện (`@ConditionalOn...`) hoặc một profile không được bật.
- **Cách phát hiện:** đọc phần "Description" và "Action" trong log lỗi; Spring Boot ghi rõ tham số nào của constructor nào đang thiếu bean.
- **Cách sửa:** thêm annotation, chuyển class vào đúng package, hoặc khai báo bằng `@Bean`.

### 5.2 "expected single matching bean but found 2"

- **Triệu chứng:** khởi động thất bại với `NoUniqueBeanDefinitionException`.
- **Nguyên nhân:** có nhiều bean cùng kiểu, và nơi tiêm không nói rõ cần bean nào.
- **Cách phát hiện:** log liệt kê tên các bean ứng viên, ví dụ `vnpay, momo`.
- **Cách sửa:** chọn một trong ba cách ở mục 4.3: `@Qualifier` ở nơi tiêm, `@Primary` cho bean mặc định, hoặc nhận cả `List`/`Map`.

### 5.3 Phụ thuộc vòng tròn

- **Triệu chứng:** log báo "The dependencies of some of the beans in the application context form a cycle".
- **Nguyên nhân:** `OrderService` cần `InventoryService`, và `InventoryService` lại cần `OrderService`. Từ Spring Boot 2.6, vòng phụ thuộc bị cấm mặc định.
- **Cách phát hiện:** Spring Boot vẽ luôn vòng phụ thuộc trong log, dạng các bean nối nhau bằng mũi tên.
- **Cách sửa:** coi đây là dấu hiệu thiết kế cần chỉnh. Tách phần dùng chung ra một bean thứ ba, hoặc dùng sự kiện (`ApplicationEvent`) để một bên không cần biết bên kia. Không nên bật lại `spring.main.allow-circular-references` để "chữa cháy".

:::pitfall Field injection che giấu thiết kế xấu
`@Autowired` trên field cho phép thêm phụ thuộc thứ mười mà không thấy "đau": constructor không dài ra, class vẫn biên dịch bình thường.

Hậu quả là class dần làm quá nhiều việc. Test phải dựng cả Spring context, hoặc dùng reflection để gán field. Constructor injection làm số phụ thuộc hiện rõ, cho phép field `final`, và test chỉ cần `new`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn kiểu injection và cách khai báo bean cho từng tình huống.

**Ba kiểu injection:**

| Kiểu | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| **Constructor** | Phụ thuộc rõ ràng, field `final`, test không cần Spring, phát hiện vòng phụ thuộc sớm | Constructor dài nếu nhiều phụ thuộc (đó cũng là tín hiệu nên tách class) | Mặc định |
| Setter | Hợp với phụ thuộc tuỳ chọn, đổi được sau khi tạo | Object có thể ở trạng thái thiếu phụ thuộc | Phụ thuộc thật sự tuỳ chọn |
| Field | Ngắn | Ẩn phụ thuộc, không `final` được, khó test | Chỉ trong class test (`@Autowired` vào test) |

**`@Component` hay `@Bean`:**

- Class do bạn viết và chỉ có một cách tạo: dùng `@Component`.
- Class của thư viện, hoặc cần nhiều biến thể cấu hình (ví dụ hai `HttpClient` với timeout khác nhau): dùng `@Bean`.

## 7. Góc phỏng vấn

Câu hỏi IoC/DI kiểm tra xem bạn hiểu **vì sao**, chứ không chỉ thuộc tên annotation.

:::interview "IoC và DI là gì? Vì sao dùng constructor injection?"
Câu trả lời tốt đi theo ba bước:

1. **Định nghĩa.** IoC là nguyên tắc: class không tự tạo phụ thuộc, việc đó giao cho bên ngoài. DI là cách thực hiện IoC bằng cách truyền phụ thuộc vào qua constructor, setter hoặc field. Trong Spring, `ApplicationContext` tạo bean, nối chúng và quản lý vòng đời.
2. **Lợi ích cụ thể.** Test bằng phụ thuộc giả, đổi cài đặt bằng cấu hình, dùng chung tài nguyên như connection pool. DI cũng là nền cho proxy, ví dụ `@Transactional`.
3. **Vì sao constructor injection.** Phụ thuộc hiện rõ trong chữ ký constructor, field `final`, test không cần Spring, và vòng phụ thuộc bị phát hiện ngay lúc khởi động.

Bị trừ điểm: chỉ nói "Spring tự `@Autowired` cho mình" mà không giải thích được lợi ích.
:::

:::interview "@Component khác @Bean thế nào? @Service, @Repository khác nhau gì?"
- `@Component` đặt trên class; container gọi constructor để tạo bean.
- `@Bean` đặt trên method trong class `@Configuration`; code của bạn tự tạo object. Dùng cho class của thư viện hoặc khi logic tạo phức tạp.
- `@Service`, `@Repository`, `@Controller` là các biến thể của `@Component`. `@Repository` có thêm việc dịch exception dữ liệu sang `DataAccessException`. `@Controller` được Spring MVC nhận làm nơi xử lý request.

Điểm cộng: nhắc tới proxy CGLIB của `@Configuration`, thứ giữ bean là singleton khi các method `@Bean` gọi nhau.
:::

## Key takeaways

- IoC: class không tự tạo phụ thuộc; DI: phụ thuộc được truyền vào; Spring container tạo và nối các bean.
- Mặc định dùng constructor injection: phụ thuộc rõ, field `final`, unit test chỉ cần `new`.
- `@Component` cho class của bạn; `@Bean` cho class thư viện hoặc cần logic tạo riêng.
- Nhiều bean cùng kiểu: `@Primary`, `@Qualifier`, hoặc tiêm `List`/`Map` cho mẫu Strategy.
- Lỗi cấu hình bean lộ ra lúc khởi động; vòng phụ thuộc là dấu hiệu cần tách thiết kế.
