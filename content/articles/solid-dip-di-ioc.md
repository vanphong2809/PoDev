---
id: art-solid-dip-di-ioc
slug: solid-dip-di-ioc
title: "SOLID phần 3: Dependency Inversion, Dependency Injection và IoC"
summary: "Tách bạch DIP, DI và IoC trong Java/Spring: vì sao dùng Spring vẫn có thể vi phạm DIP, đặt interface ở package nào, tự viết composition root, tránh field injection/circular dependency và test nghiệp vụ trong mili-giây."
topic: solid-clean
subtopic: "SOLID"
level: intermediate
readTimeMin: 22
tags: [solid, dip, dependency-injection, ioc, composition-root, spring, architecture]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-02, q-solid-clean-16, q-solid-clean-17]
relatedArticles: [solid-srp-ocp, design-principles-coupling-cohesion, solid-lsp-isp, layered-architecture-spring, hexagonal-architecture-spring, spring-ioc-di]
---

Trong codebase Spring Boot, rất nhiều lập trình viên dùng `@Service` và constructor injection mỗi ngày rồi mặc nhiên cho rằng mình đã áp dụng **Dependency Inversion (DIP)**. Thực tế, **DIP**, **Dependency Injection (DI)** và **Inversion of Control (IoC)** trả lời ba câu hỏi hoàn toàn khác nhau: *phụ thuộc mã nguồn hướng về đâu*, *ai tạo và tiêm đối tượng*, và *ai điều khiển luồng chạy*. Bài này tháo gỡ sự nhầm lẫn kinh điển đó bằng code thật trong dự án ShopNow, chỉ rõ interface nên đặt ở package nào, cách tự viết composition root không cần Spring, và làm sao kéo thời gian chạy bộ test nghiệp vụ từ 9 phút xuống vài giây.

*(Đã rành cơ chế container Spring? Bạn có thể lướt nhanh Mục 1 để chốt bảng phân biệt chéo DIP/DI/IoC, rồi đi thẳng xuống Mục 2 và Mục 3.2 để xem quy tắc đóng gói port/adapter, ArchUnit và cách xử lý circular dependency.)*

## 1. Bài toán thực tế và bản chất của DIP, DI và IoC

### 1.1 Nỗi đau trong codebase: có Spring, có DI nhưng vẫn dính cứng hạ tầng

Hãy xem một service đặt hàng quen thuộc ở **ShopNow** — dùng Spring Boot, tiêm đầy đủ qua constructor, nhưng mọi kiểu tham số đều là class hạ tầng cụ thể:

```java
// TRƯỚC KHI ÁP DIP: dùng Spring DI nhưng nghiệp vụ import trực tiếp SDK và JPA
package vn.shopnow.order;

import com.momo.sdk.MomoPaymentClient;
import jakarta.mail.internet.MimeMessage;
import vn.shopnow.persistence.JpaOrderRepository;

@Service
public class PlaceOrderService {
    private final JpaOrderRepository orders;
    private final MomoPaymentClient momo;
    private final SmtpMailSender mailSender;

    public PlaceOrderService(JpaOrderRepository orders, MomoPaymentClient momo,
                             SmtpMailSender mailSender) {
        this.orders = orders;
        this.momo = momo;
        this.mailSender = mailSender;
    }

    public OrderId place(PlaceOrderCommand command) {
        OrderEntity order = OrderEntity.from(command);
        momo.createPayment(order.getId().toString(), order.getTotal()); // dính chặt SDK Momo
        orders.save(order);
        mailSender.send(buildMimeMessage(order));
        return OrderId.of(order.getId());
    }
}
```

Đoạn code trên có đủ **DI** và **IoC** của Spring, nhưng gây ra ba cơn đau thực tế:

- **Bộ test chạy 9 phút:** muốn test luật đặt hàng phải khởi động Testcontainers PostgreSQL và giả lập SDK Momo; dev ngại chạy test trước khi push PR.
- **Đổi nhà cung cấp là đục thẳng vào nghiệp vụ:** tích hợp thêm VNPay buộc phải mở `PlaceOrderService` chêm nhánh `if-else` chọn client.
- **Nâng cấp thư viện kéo vỡ cả domain:** đổi phiên bản `com.momo.sdk` hay `jakarta.mail` làm cả package nghiệp vụ `order` phải biên dịch và regression test lại.

### 1.2 Bản chất, mô hình tư duy và bảng phân biệt chéo

- **Dependency Inversion Principle (DIP)** — chữ D trong SOLID: **module cấp cao** (nghiệp vụ, chính sách như `PlaceOrderService`) không phụ thuộc **module cấp thấp** (chi tiết hạ tầng như SDK Momo, JPA, SMTP); cả hai cùng phụ thuộc vào **abstraction** (interface) do **bên dùng định nghĩa**. Đây là nguyên lý về **hướng phụ thuộc mã nguồn**.
- **Dependency Injection (DI)**: kỹ thuật đưa phụ thuộc từ bên ngoài vào object (qua constructor, setter hoặc method) thay vì để object tự `new` hay tự đi tìm. Mọi thao tác tạo và nối object tập trung tại một chỗ duy nhất ở rìa ứng dụng gọi là **composition root**.
- **Inversion of Control (IoC)**: nguyên lý rộng hơn (*"Hollywood principle: đừng gọi chúng tôi, chúng tôi sẽ gọi bạn"*), trong đó **framework điều khiển luồng chạy** và gọi ngược vào code của bạn (Spring MVC gọi controller, `JdbcTemplate` gọi `RowMapper`, Spring container quản lý vòng đời bean). DI chỉ là một biểu hiện của IoC.

**Mô hình tư duy cốt lõi:** tách bạch hai đồ thị. **Đồ thị lời gọi lúc chạy** luôn đi từ nghiệp vụ xuống hạ tầng; còn **đồ thị phụ thuộc lúc biên dịch (`import`)** là thứ DIP đảo ngược tại ranh giới hạ tầng:

```text
  KHÔNG DIP: PlaceOrderService ------------------> MomoClient (SDK)
  CÓ DIP:    PlaceOrderService -> PaymentPort <-- MomoAdapter -> SDK
               (nghiệp vụ)      (port của core)    (hạ tầng)
  ------------------------------------------------------------------
  Mũi tên = phụ thuộc mã nguồn (import). Lúc chạy, lời gọi đi ->.
```

Vì ba khái niệm độc lập nhau, bạn hoàn toàn có thể có cái này mà thiếu cái kia:

| Tình huống trong dự án Java | DIP | DI | IoC |
|---|---|---|---|
| `PlaceOrderService` nhận `JpaOrderRepository` cụ thể qua constructor, Spring inject | **Không** | Có | Có |
| `PlaceOrderService` nhận interface `OrderRepository` của nghiệp vụ, nối tay trong `main()` | Có | Có | **Không** (không framework) |
| Nghiệp vụ gọi `ServiceLocator.get(OrderRepository.class)` | Có | **Không** (tự đi tìm) | Một phần |
| Nghiệp vụ tự `new MomoPaymentClient(...)` | Không | Không | Không |
| Interface `PaymentPort` đặt chung package `infrastructure.momo` | **Không** (core vẫn import hạ tầng) | Có | Có |

Chỉ nhìn xem code có `@Autowired` hay không thì không kết luận được gì về DIP; muốn biết dự án có DIP hay không, hãy mở phần `import` ở đầu các file trong package nghiệp vụ.

## 2. Dependency Inversion (DIP): đảo hướng phụ thuộc và quyền sở hữu interface

DIP là nền móng trực tiếp của [Hexagonal Architecture](hexagonal-architecture-spring) và giúp mở rộng an toàn theo [SOLID phần 1 và 2](solid-lsp-isp). Phần khó nhất không phải tạo ra một từ khoá `interface`, mà là đặt nó đúng chỗ và viết đúng ngôn ngữ.

### 2.1 Hai chiều đồ thị và quy tắc "interface thuộc về bên dùng"

Một **port** (interface ranh giới) chỉ thực sự đảo ngược được phụ thuộc khi đáp ứng hai điều kiện:

1. **Nằm trong package/module của bên dùng (nghiệp vụ):** `PaymentPort` nằm ở `vn.shopnow.order.application`, không nằm ở `vn.shopnow.payment.momo`. Khi đó `MomoGatewayAdapter` ở tầng hạ tầng phải `import` interface từ tầng nghiệp vụ — mũi tên phụ thuộc mã nguồn chỉ ngược vào trong.
2. **Nói ngôn ngữ nghiệp vụ, không rò rỉ kiểu của SDK:** method là `PaymentResult charge(OrderId orderId, Money amount)`, tuyệt đối không chứa `com.momo.sdk.CreatePaymentResponse` hay `@Entity`.

*(Ngoại lệ hợp lý: các chuẩn thư viện dùng chung cho nhiều ứng dụng độc lập như `javax.sql.DataSource` hay JDBC SPI được đặt ở một module chuẩn riêng để cả bên gọi lẫn driver DB cùng phụ thuộc.)*

Sơ đồ dưới đây thể hiện rõ hai chiều ngược nhau giữa runtime và compile-time:

```flow
title: Lúc chạy gọi xuống hạ tầng, lúc biên dịch phụ thuộc hướng vào core
actors: PlaceOrderService, PaymentPort (core), MomoAdapter (infra), SDK Momo
PlaceOrderService -> PaymentPort (core): charge(orderId, total) | Core chỉ biết interface do mình sở hữu.
PaymentPort (core) -> MomoAdapter (infra): charge(...) | Đa hình: adapter được nối ở composition root.
MomoAdapter (infra) -> SDK Momo: createPayment(momoReq) | Chỉ adapter import và dịch kiểu cho SDK.
SDK Momo --> MomoAdapter (infra): resultCode = 0
MomoAdapter (infra) --> PlaceOrderService: PaymentResult.Success | Trả về kiểu của core.
note: Import mã nguồn: MomoAdapter -> PaymentPort <- PlaceOrderService (core không import Momo)
```

Cấu trúc package sau khi đảo hướng (chiều phụ thuộc của các package ngoài luôn chĩa về `vn.shopnow.order`):

```text
vn.shopnow.order
├── domain/        Order, OrderId, Money
└── application/   PlaceOrderService, PaymentPort, OrderRepository
vn.shopnow.payment.momo
└── MomoAdapter          implements order.application.PaymentPort
vn.shopnow.persistence
└── JpaOrderRepoAdapter  implements order.application.OrderRepository
```

### 2.2 Refactor `PlaceOrderService`, khóa bằng ArchUnit và unit test mili-giây

**Sau khi áp dụng DIP**, `PlaceOrderService` trở thành một class Java thuần — không import Spring Web, không JPA, không SDK Momo:

```java
package vn.shopnow.order.application;

public interface PaymentPort {
    PaymentResult charge(OrderId orderId, Money amount);
}

public interface OrderRepository {
    void save(Order order);
    Optional<Order> findById(OrderId id);
}

public class PlaceOrderService {
    private final OrderRepository orders;
    private final PaymentPort payments;
    private final Notifier notifier;

    public PlaceOrderService(OrderRepository orders, PaymentPort payments, Notifier notifier) {
        this.orders = orders;
        this.payments = payments;
        this.notifier = notifier;
    }

    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.from(command);
        PaymentResult paid = payments.charge(order.id(), order.total());
        if (!(paid instanceof PaymentResult.Success)) {
            throw new PaymentDeclinedException(order.id());
        }
        orders.save(order);
        notifier.orderPlaced(order);
        return order.id();
    }
}
```

Để đồng đội không vô tình phá vỡ hướng phụ thuộc trong các PR sau, hãy khóa cứng bằng một bài test ArchUnit chạy ngay trong CI (và nếu codebase cũ đang vi phạm nhiều, bọc bằng `FreezingArchRule.freeze(...)` để chỉ chặn vi phạm mới rồi dọn dần từng ranh giới):

```java
@AnalyzeClasses(packages = "vn.shopnow")
class DipArchitectureTest {
    @ArchTest
    static final ArchRule orderCoreHasNoInfraDependencies = noClasses()
        .that().resideInAPackage("vn.shopnow.order..")
        .should().dependOnClassesThat().resideInAnyPackage(
            "com.momo..", "jakarta.persistence..", "jakarta.mail..",
            "vn.shopnow.payment..", "vn.shopnow.persistence..");
}
```

Nếu dự án tách theo **multi-module Maven/Gradle**, module `order-core` thậm chí không khai báo dependency vào module `infra-momo` hay `infra-jpa`, nên compiler chặn phụ thuộc ngược còn chặt hơn cả ArchUnit. Bạn cũng có thể kiểm chứng nhanh bằng lệnh `jdeps -verbose:package target/classes`.

Phần thưởng rõ nhất nằm ở tốc độ và độ sạch của **unit test**: dựng trực tiếp `PlaceOrderService` bằng `new` với các bản cài đặt in-memory giả (chạy chung contract test với adapter thật như ở [LSP và ISP](solid-lsp-isp)), toàn bộ bộ test nghiệp vụ chạy trong vài mili-giây thay vì 9 phút:

```java
class PlaceOrderServiceTest {
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository();
    private final FakePaymentPort payments = new FakePaymentPort();
    private final RecordingNotifier notifier = new RecordingNotifier();
    private final PlaceOrderService service = new PlaceOrderService(orders, payments, notifier);

    @Test
    void declinedPaymentDoesNotSaveOrderOrNotify() {
        payments.declineNext();

        assertThatThrownBy(() -> service.place(sampleCommand()))
            .isInstanceOf(PaymentDeclinedException.class);

        assertThat(orders.all()).isEmpty();
        assertThat(notifier.sent()).isEmpty();
    }
}
```

## 3. Dependency Injection (DI) và IoC: từ composition root viết tay tới Spring

Hiểu rõ cách tự nối object bằng tay sẽ giúp bạn thấy Spring thực sự làm gì sau hậu trường thay vì xem `@Autowired` như phép màu.

### 3.1 Composition root viết tay và những gì Spring làm thay bạn

Không cần bất kỳ framework nào, bạn vẫn làm được trọn vẹn DI + DIP trong một CLI tool hay AWS Lambda cần thời gian khởi động nhanh (cold start thấp) chỉ với một **composition root** duy nhất tại `main()`:

```java
public final class ImportOrdersApp {
    public static void main(String[] args) {
        AppConfig config = AppConfig.fromEnv();

        // 1. Tạo hạ tầng và adapter một lần duy nhất ở rìa ứng dụng
        DataSource ds = HikariFactory.create(config.dbUrl(), config.dbUser(), config.dbPass());
        OrderRepository orders = new JdbcOrderRepoAdapter(ds);
        PaymentPort payments = new MomoAdapter(new MomoClient(config.momoUrl(), config.momoKey()));
        Notifier notifier = isSilent(args) ? Notifier.NONE : new SmtpNotifier(config.smtp());

        // 2. Nối vào nghiệp vụ qua constructor (DI thủ công)
        PlaceOrderService placeOrder = new PlaceOrderService(orders, payments, notifier);

        // 3. Chạy ứng dụng
        new CsvOrderImporter(placeOrder).run(Path.of(args[0]));
    }
}
```

Toàn bộ `new` hạ tầng gom về một file duy nhất; `PlaceOrderService` không hề biết sự tồn tại của HikariCP hay tham số `--silent`. Khi ứng dụng lớn lên hàng trăm class, bạn cần đến IoC container như Spring (chi tiết nội bộ ở [Spring IoC và DI](spring-ioc-di)) để tự động hoá 6 việc nặng nhọc:

1. **Quét và dựng đồ thị phụ thuộc** từ `@ComponentScan`, `@Bean` và tham số constructor.
2. **Phát hiện vòng phụ thuộc sớm:** từ **Spring Boot 2.6+**, circular dependency mặc định bị cấm lúc startup.
3. **Quản lý vòng đời và scope:** singleton, prototype, request/session, gọi callback `@PostConstruct` và dọn dẹp tài nguyên (`@PreDestroy`, đóng connection pool).
4. **Bọc AOP proxy:** thêm `@Transactional`, `@Cacheable`, `@Async`, `@PreAuthorize` mà không làm bẩn logic nghiệp vụ.
5. **Chọn cài đặt động:** qua `@Profile`, `@ConditionalOnProperty`, `@Primary`, `@Qualifier`, hoặc gom toàn bộ implementation vào `List<T>` / `Map<String, T>`.
6. **Externalized configuration:** bind cấu hình YAML/env có type-safe vào `@ConfigurationProperties`.

Sơ đồ dưới đây cho thấy Spring vừa đóng vai composition root (DI), vừa nắm quyền điều khiển luồng khi hệ thống chạy (IoC):

```flow
title: Spring làm composition root và nắm quyền điều khiển luồng (IoC)
actors: Spring Container, MomoAdapter, PlaceOrderService, Spring MVC
Spring Container -> Spring Container: quét @Component/@Configuration, dựng BeanDefinition
Spring Container -> MomoAdapter: khởi tạo bean adapter | Tạo theo thứ tự đồ thị phụ thuộc.
Spring Container -> PlaceOrderService: new PlaceOrderService(momoAdapter, ...) | DI qua constructor.
Spring Container -> PlaceOrderService: bọc proxy @Transactional | AOP qua BeanPostProcessor.
Spring Container -> Spring MVC: sẵn sàng nhận HTTP request
Spring MVC -> PlaceOrderService: gọi qua controller khi có request | IoC: framework gọi code của bạn.
```

Trong dự án Spring Boot, bạn có hai cách nối `PlaceOrderService` mà đều giữ được DIP:

- **Thuần khiết (không để Spring lọt vào core):** giữ `PlaceOrderService` không có annotation, khai báo `@Bean` trong một class `@Configuration` ở tầng ngoài cùng.
- **Thực dụng (phổ biến nhất):** gắn `@Service` lên tầng application/use case, nhưng giữ quy tắc cứng là package `domain` không import Spring.

Khi có nhiều cổng thanh toán cùng cài `PaymentPort`, dùng một `@Bean @Primary` điều phối (`RoutingPaymentPort`) để tầng nghiệp vụ vẫn chỉ nhìn thấy một cổng duy nhất:

```java
@Configuration
class OrderWiringConfig {
    @Bean
    PlaceOrderService placeOrderService(OrderRepository orders, PaymentPort payments,
                                        Notifier notifier) {
        return new PlaceOrderService(orders, payments, notifier);
    }

    @Bean
    @Primary
    PaymentPort routingPaymentPort(List<ProviderPaymentGateway> providers) {
        return new RoutingPaymentPort(providers);
    }
}
```

### 3.2 Constructor injection vs field injection, scope và circular dependency

Trong bốn hình thức DI (**constructor**, **setter**, **field**, **method**), tài liệu Spring khuyến nghị **constructor injection** làm mặc định cho mọi phụ thuộc bắt buộc (từ Spring 4.3+, class có 1 constructor không cần viết `@Autowired`):

```java
// TRÁNH: Field injection — giấu phụ thuộc, không final, không new được trong unit test
@Service
class OrderQueryService {
    @Autowired
    private OrderRepository orders;
    @Autowired
    private PriceFormatter formatter;
}

// NÊN DÙNG: Constructor injection — bất biến, lộ rõ phụ thuộc, test thuần bằng new
@Service
class OrderQueryService {
    private final OrderRepository orders;
    private final PriceFormatter formatter;

    OrderQueryService(OrderRepository orders, PriceFormatter formatter) {
        this.orders = orders;
        this.formatter = formatter;
    }
}
```

Ba lưu ý production liên quan trực tiếp tới DI trong Spring:

- **Constructor quá dài là tín hiệu tốt, không phải lỗi của DI:** một constructor nhận 9 bean đang phơi bày rõ class vi phạm SRP; field injection chỉ che giấu vấn đề đó đi.
- **Quy tắc vòng đời scope:** tuyệt đối không inject trực tiếp bean sống ngắn (`prototype`, `request`) vào bean `singleton` rồi giữ làm field thường — bean `prototype` chỉ được tạo **đúng một lần** lúc khởi tạo singleton. Muốn lấy instance mới mỗi lần dùng, inject `ObjectProvider<T>` rồi gọi `provider.getObject()`.
- **Gỡ circular dependency tận gốc:** khi `OrderService` cần `CustomerService` và ngược lại, đừng bật `spring.main.allow-circular-references=true` hay rắc `@Lazy` làm giải pháp lâu dài. Hãy rút phần logic dùng chung ra service thứ ba, đảo phụ thuộc bằng một interface hẹp, hoặc tách luồng phụ sang `ApplicationEventPublisher`.

:::tip Lộ trình áp DIP dần cho legacy codebase
Đừng đòi refactor toàn bộ dự án một lần. Chọn đúng **một ranh giới đau nhất** (ví dụ cổng thanh toán sắp thêm đối tác thứ hai), tạo interface ở package nghiệp vụ, bọc class SDK cũ trong một Adapter mới, đổi kiểu inject ở service, rồi gắn ArchUnit + `FreezingArchRule` trong cùng một PR nhỏ.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Ngộ nhận "dùng Spring tức là đã có DIP"

- **Triệu chứng:** Toàn bộ dự án dùng `@Service`, constructor injection, nhưng service inject thẳng `JpaOrderRepository`, `KafkaTemplate`, `MomoPaymentClient`; package nghiệp vụ import ngập thư viện hạ tầng.
- **Nguyên nhân:** Đánh đồng DI/IoC (cơ chế tiêm bean của Spring) với DIP (nguyên lý hướng phụ thuộc mã nguồn).
- **Cách phát hiện:** Kiểm tra danh sách `import` trong package `order`/`domain` hoặc chạy `jdeps` / ArchUnit.
- **Cách sửa:** Chỉ ra ranh giới hạ tầng quan trọng, định nghĩa port ở package nghiệp vụ và đưa class dùng SDK/JPA ra adapter.

### 4.2 Interface nằm sai package và sao chép chữ ký SDK

- **Triệu chứng:** Dự án có `interface MomoPaymentService` nằm ngay trong package `infrastructure.momo`, nhận tham số `MomoRawRequest` giống hệt thư viện gốc.
- **Nguyên nhân:** Tạo interface theo thói quen từ phía cài đặt thay vì xuất phát từ nhu cầu của bên gọi.
- **Cách phát hiện:** Package nghiệp vụ vẫn phải `import vn.shopnow.infrastructure.momo.*` hoặc tham số interface chứa kiểu của bên thứ ba.
- **Cách sửa:** Chuyển interface về package nghiệp vụ, đổi tên và kiểu dữ liệu sang ngôn ngữ domain (`PaymentPort.charge(OrderId, Money)`).

### 4.3 Lạm dụng Service Locator (`applicationContext.getBean`) trong nghiệp vụ

- **Triệu chứng:** Giữa hàm nghiệp vụ gọi `applicationContext.getBean(PaymentPort.class)` hoặc `BeanContext.get(...)` để tự lấy dependency.
- **Nguyên nhân:** Lười truyền qua constructor hoặc cố né lỗi circular dependency / prototype scope.
- **Cách phát hiện:** Tìm `ApplicationContext` bị inject vào các class `@Service` nghiệp vụ.
- **Cách sửa:** Đổi sang constructor injection; nếu cần chọn động theo key dùng `Map<String, Strategy>`, nếu cần khởi tạo lười dùng `ObjectProvider<T>`.

### 4.4 Tạo interface cho mọi class nội bộ (over-engineering)

- **Triệu chứng:** Một class tính toán thuần Java không chạm hạ tầng và chỉ có duy nhất 1 cài đặt như `VatCalculator` cũng bị bọc thành `VatCalculator` + `VatCalculatorImpl` vì "cho đúng DIP".
- **Nguyên nhân:** Áp dụng DIP máy móc cho mọi class thay vì tại ranh giới hạ tầng hoặc điểm mở rộng có biến thể thật.
- **Cách phát hiện:** Interface nội bộ chỉ có 1 implementation, nằm cùng package với implementation đó và không đụng I/O (DB, HTTP, file, clock).
- **Cách sửa:** Xoá interface thừa, inject trực tiếp class cụ thể đó (xem thêm [Refactor bằng pattern](refactoring-to-patterns)).

:::pitfall Interface sao chép SDK là "DIP trên danh nghĩa"
Nếu `PaymentPort` khai báo `createPayment(String partnerCode, String requestType, String extraData)` y hệt tài liệu Momo, nghiệp vụ vẫn đang bị trói vào chi tiết kỹ thuật của Momo. Port phải được thiết kế theo những gì nghiệp vụ cần, còn việc dịch sang định dạng đối tác là việc riêng của Adapter.
:::

## 5. Trade-off và khi nào không dùng

Không phải ứng dụng nào cũng cần IoC container nặng, và không phải ranh giới nào cũng đáng trả chi phí tách port + adapter + mapping. Bảng dưới tóm tắt ranh giới áp dụng của từng khái niệm:

| Khái niệm | Mức vừa đủ (mục tiêu) | Khi nào KHÔNG cần / dùng giải pháp nhẹ hơn |
|---|---|---|
| **DIP** | Áp tại ranh giới hạ tầng (DB, payment, mail, API ngoài) cho nghiệp vụ sống lâu | Ứng dụng CRUD đơn giản (xem [Layered architecture](layered-architecture-spring)) hoặc class nội bộ thuần logic không biến thể |
| **DI** | Constructor injection + 1 composition root duy nhất | Value object bất biến (`Money`, `LocalDate`, `Address`) cứ `new` bình thường |
| **IoC Container (Spring)** | Ứng dụng nhiều module cần transaction proxy, web, config, lifecycle | CLI nhỏ, thư viện Java, AWS Lambda nhạy cold start → dùng composition root viết tay hoặc compile-time DI (Dagger, Micronaut) |

Cây quyết định nhanh khi thiết kế phụ thuộc:

```text
Nghiệp vụ chạm hạ tầng (DB, SDK, mail)?   -> DIP (port ở core)
Class cần phụ thuộc (service, repo)?      -> DI qua constructor
Cần bean mới mỗi lần gọi (prototype)?     -> ObjectProvider<T>
App nhỏ, CLI hoặc Lambda nhạy cold start? -> DI thủ công ở main()
Class nội bộ thuần logic, không chạm I/O? -> dùng class trực tiếp
```

## 6. Checklist khi Review PR

Năm câu hỏi kiểm tra nhanh mỗi khi bạn review PR liên quan đến DI và kiến trúc package:

- **Có `@Autowired` đặt trên field không?** Nếu có trong code mới, yêu cầu chuyển sang constructor injection với field `private final`.
- **Package nghiệp vụ (`order`, `domain`) có `import` SDK bên thứ ba hay `jakarta.persistence` không?** Nếu dự án theo DIP/Hexagonal, đây là vi phạm hướng phụ thuộc cần chặn ngay.
- **Interface port mới tạo đang nằm ở package nào?** Nếu đặt cạnh adapter ở package `infrastructure`, yêu cầu chuyển về package của bên dùng và kiểm tra lại chữ ký theo ngôn ngữ nghiệp vụ.
- **PR có thêm `@Lazy` hoặc bật `allow-circular-references` để "né" lỗi khởi động không?** Yêu cầu chỉ ra vòng phụ thuộc và gỡ ở mức thiết kế thay vì che giấu.
- **PR có inject `ApplicationContext` vào service để gọi `getBean()` không?** Yêu cầu thay bằng `Map<K, T>` (Strategy) hoặc `ObjectProvider<T>`.

## 7. Góc phỏng vấn

:::interview "Dependency Inversion (DIP), Dependency Injection (DI) và IoC khác nhau thế nào?"
Ba khái niệm độc lập, trả lời ba câu hỏi khác nhau:

- **DIP (nguyên lý thiết kế):** module cấp cao và cấp thấp cùng phụ thuộc vào abstraction do **bên dùng sở hữu** — đảo hướng phụ thuộc mã nguồn ngược với luồng gọi lúc chạy.
- **DI (kỹ thuật):** object nhận phụ thuộc từ bên ngoài (ưu tiên constructor injection) và được nối tập trung ở một **composition root**, thay vì tự `new` hay tự tìm.
- **IoC (nguyên lý điều khiển luồng):** framework gọi code của bạn (*Hollywood principle*); Spring container tạo bean, quản lý vòng đời, bọc proxy và điều phối request. DI là một cách hiện thực IoC giúp dễ đạt DIP.
- **Ví dụ chéo chứng minh chúng khác nhau:** `PlaceOrderService` nhận `JpaOrderRepository` cụ thể qua Spring constructor injection là **có DI + IoC nhưng không có DIP**; ngược lại nối tay `PaymentPort` bằng `main()` là **có DIP + DI nhưng không có IoC container**.

**Follow-up hay gặp:**
- *"Vì sao nên ưu tiên constructor injection hơn field injection?"* → Bảo đảm object luôn hợp lệ và bất biến (`final`) sau khi khởi tạo, lộ rõ số lượng dependency (nhìn ra vi phạm SRP sớm), bắt circular dependency ngay lúc startup và viết unit test bằng `new` không cần Spring hay reflection.
- *"Xử lý circular dependency trong Spring Boot thế nào?"* → Từ Spring Boot 2.6+ vòng phụ thuộc bị cấm mặc định; sửa tận gốc bằng cách tách phần chung sang service thứ ba, dùng interface đảo hướng hoặc chuyển tương tác sang domain/application event thay vì vá bằng `@Lazy`.

**Bị trừ điểm:** đánh đồng DI với DIP, hoặc tiêm class cụ thể bằng `@Autowired` rồi khẳng định đó là DIP.
:::

:::interview "Theo DIP, interface nên đặt ở package của bên dùng hay bên cài đặt? Vì sao?"
Đặt ở package của **bên dùng** (tầng nghiệp vụ / core), đặt tên và chữ ký theo nhu cầu nghiệp vụ (`PaymentPort.charge(OrderId, Money)` thay vì `StripeClient`).

- **Lý do:** khi đặt ở bên dùng, adapter ở tầng hạ tầng phải `import` ngược vào core — lúc đó core biên dịch và test hoàn toàn độc lập với hạ tầng, nâng cấp SDK hay đổi nhà cung cấp không chạm vào module nghiệp vụ. Nếu đặt interface cạnh cài đặt (`infrastructure.stripe`), core vẫn phải import package hạ tầng và interface thường bị rò rỉ kiểu của SDK.
- **Kiểm chứng tự động:** dùng ArchUnit cấm `..order..` phụ thuộc `..infrastructure..`, hoặc tách module Maven/Gradle để compiler chặn. *(Ngoại lệ: chuẩn dùng chung đa ứng dụng như `javax.sql.DataSource` nằm ở module SPI riêng.)*

**Follow-up hay gặp:**
- *"Interface chỉ có 1 cài đặt duy nhất có cần tạo theo DIP không?"* → Có, nếu nó nằm ở **ranh giới hạ tầng** (DB, cổng thanh toán, đồng hồ hệ thống) để bảo vệ domain và test nhanh bằng fake/in-memory; không cần nếu chỉ là class logic thuần nội bộ không biến thể.
- *"Port trong Hexagonal Architecture liên quan gì tới DIP?"* → Outbound port chính là interface thuộc core được áp dụng theo DIP, còn adapter hạ tầng cài đặt port đó để đảo hướng phụ thuộc hướng vào trung tâm.

**Bị trừ điểm:** tạo cặp `XxxService` / `XxxServiceImpl` đặt cạnh nhau ở package cài đặt rồi gọi đó là DIP.
:::

:::interview "Không dùng Spring, bạn tự làm Dependency Injection (composition root) thế nào? Spring làm gì thay bạn?"
Không cần framework, mọi class nghiệp vụ vẫn nhận phụ thuộc qua constructor; một chỗ duy nhất ở rìa ứng dụng là **`main()` (composition root)** sẽ tạo lần lượt hạ tầng (`DataSource`, HTTP client), bọc thành adapter, tiêm vào service và cuối cùng đưa vào controller/CLI. Chỉ `main()` biết class cụ thể; toàn bộ phần còn lại chỉ biết interface.

- **Spring làm thay bạn:** tự động quét bean (`@ComponentScan`/`@Bean`), giải đồ thị thứ tự khởi tạo và chặn vòng phụ thuộc, quản lý scope (`singleton`, `prototype`, `request`) và callback vòng đời (`@PostConstruct`/`@PreDestroy`), bọc AOP proxy cho `@Transactional`/security/cache, chọn cài đặt theo `@Profile`/`@ConditionalOnProperty`/`@Primary` và bind `@ConfigurationProperties`.
- **Khi DI thủ công đủ:** CLI tool, thư viện nhỏ hoặc AWS Lambda nhạy thời gian cold start (hoặc dùng compile-time DI như Dagger/Micronaut).

**Follow-up hay gặp:**
- *"Service Locator khác DI thế nào?"* → Với DI, phụ thuộc được đẩy vào rõ ràng qua constructor nên nhìn chữ ký là biết class cần gì; còn Service Locator (`context.getBean(...)`) bắt class tự đi kéo phụ thuộc ngầm bên trong thân hàm, che giấu dependency và buộc test phải dựng container/locator giả.

**Bị trừ điểm:** nghĩ rằng muốn làm DI thì bắt buộc phải dùng Spring và `@Autowired`.
:::

## Key takeaways

- DIP là hướng phụ thuộc mã nguồn, DI là kỹ thuật tiêm phụ thuộc từ ngoài, IoC là framework điều khiển luồng — ba khái niệm độc lập nhau.
- Dùng Spring có sẵn DI và IoC nhưng không tự có DIP; hãy kiểm tra `import` trong package nghiệp vụ thay vì đếm `@Autowired`.
- Interface (port) theo DIP phải đặt ở package của bên dùng và nói ngôn ngữ nghiệp vụ; adapter hạ tầng mới là bên `import` ngược vào.
- Ưu tiên constructor injection với field `final` và gom việc nối object vào một composition root; tránh field injection và Service Locator.
- Chỉ áp DIP tại ranh giới hạ tầng hoặc điểm mở rộng có biến thể thật; đừng tạo interface `*Impl` máy móc cho mọi class logic nội bộ.
