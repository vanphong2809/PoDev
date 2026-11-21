---
id: art-solid-dip-di-ioc
slug: solid-dip-di-ioc
title: "SOLID phần 3: Dependency Inversion, Dependency Injection và IoC"
summary: "Ba khái niệm hay bị nhầm: DIP là nguyên lý về hướng phụ thuộc, DI là kỹ thuật đưa phụ thuộc vào từ ngoài, IoC là framework gọi code của bạn. Interface thuộc về ai, composition root, Spring làm gì."
topic: solid-clean
subtopic: "SOLID"
level: intermediate
readTimeMin: 23
tags: [solid, dip, dependency-injection, ioc, composition-root, spring, architecture]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-02, q-solid-clean-16, q-solid-clean-17]
relatedArticles: [solid-srp-ocp, design-principles-coupling-cohesion, solid-lsp-isp, layered-architecture-spring, hexagonal-architecture-spring, spring-ioc-di]
---

"Dependency Inversion", "Dependency Injection" và "Inversion of Control" có chung chữ cái đầu, cùng hay xuất hiện cạnh Spring, nên rất hay bị dùng lẫn. Thực ra chúng trả lời ba câu hỏi khác nhau: **phụ thuộc nên hướng về đâu**, **ai đưa phụ thuộc vào**, và **ai điều khiển luồng chạy**. Một codebase có thể dùng Spring (IoC, DI) mà vẫn vi phạm DIP hoàn toàn. Phỏng vấn Middle gần như chắc chắn hỏi câu "ba khái niệm này khác nhau thế nào"; câu trả lời được điểm cao tách bạch được cả ba và cho ví dụ có cái này mà không có cái kia.

## 1. Tổng quan: DIP, DI và IoC là gì và tại sao cần

Mục này trả lời: phụ thuộc sai hướng gây ra vấn đề gì, và ba khái niệm giải quyết những phần nào của vấn đề.

### 1.1 Vấn đề cần giải quyết

`PlaceOrderService` của **ShopNow** dùng Spring, inject đầy đủ bằng constructor, nhưng kiểu của các phụ thuộc là class cụ thể: `MomoPaymentClient` (SDK Momo), `JpaOrderRepository` (extends `JpaRepository`), `SmtpMailSender`. Ba hệ quả:

- **Không test nhanh được.** Unit test của luồng đặt hàng phải dựng database (Testcontainers) và giả lập SDK Momo; bộ test chạy 9 phút, nên lập trình viên ít chạy.
- **Đổi hạ tầng là sửa nghiệp vụ.** Khi thêm cổng VNPay, phải sửa `PlaceOrderService` (thêm `if` chọn client), dù luật đặt hàng không đổi.
- **Phụ thuộc lan ngược.** Package `order` (nghiệp vụ) import `com.momo.sdk`, `jakarta.persistence`, `jakarta.mail`; nâng cấp SDK Momo buộc biên dịch lại và kiểm thử lại toàn bộ module đặt hàng.

Có DI (Spring inject cho bạn), có IoC (Spring quản lý vòng đời), nhưng **thiếu DIP**: nghiệp vụ vẫn phụ thuộc chi tiết hạ tầng.

### 1.2 Ba khái niệm là gì

- **Dependency Inversion Principle (DIP)**, chữ D của SOLID: module cấp cao (nghiệp vụ) không phụ thuộc module cấp thấp (hạ tầng); cả hai phụ thuộc vào **abstraction**. Abstraction không phụ thuộc chi tiết; chi tiết phụ thuộc abstraction. Đây là nguyên lý về **hướng của phụ thuộc mã nguồn**.
- **Dependency Injection (DI)**: kỹ thuật trong đó object **nhận** phụ thuộc từ bên ngoài (qua constructor, setter, field) thay vì tự tạo bằng `new` hay tự đi tìm. Đây là kỹ thuật về **ai tạo và nối** các object.
- **Inversion of Control (IoC)**: nguyên lý rộng trong đó **framework gọi code của bạn** thay vì code của bạn gọi thư viện ("Hollywood principle": đừng gọi chúng tôi, chúng tôi sẽ gọi bạn). DI là một dạng của IoC (quyền tạo và nối object được giao cho bên ngoài); callback, event loop, template method cũng là IoC.

Hình dung một nhà hàng: **DIP** là việc bếp trưởng ghi trong công thức "dầu ăn thực vật", không ghi "dầu hãng X chai 1 lít", nên đổi nhà cung cấp không đổi công thức. **DI** là việc phụ bếp mang nguyên liệu tới đặt sẵn ở bàn, đầu bếp không tự đi chợ. **IoC** là việc nhà hàng (framework) quyết định khi nào có món được gọi và bảo đầu bếp nấu, đầu bếp không tự đứng ra mời khách. Phép so sánh dừng ở chỗ: trong code, "công thức" (interface) phải do bên dùng (bếp) viết, không phải nhà cung cấp viết.

```text
 Không có DIP:   OrderService ---------------> MomoPaymentClient (SDK)
 Có DIP:         OrderService ---> PaymentGateway <--- MomoGatewayAdapter ---> SDK
                 (nghiệp vụ)       (interface của nghiệp vụ)  (hạ tầng)
 Mũi tên là phụ thuộc mã nguồn. Lúc chạy, lời gọi vẫn đi từ trái sang phải.
```

### 1.3 Dùng để làm gì

- **DIP**: giữ nghiệp vụ độc lập với database, SDK, framework; nền của Hexagonal và Clean Architecture.
- **DI**: thay phụ thuộc thật bằng bản giả khi test; cấu hình hệ thống ở một chỗ.
- **IoC**: để framework lo vòng đời, transaction, luồng request, chỉ viết phần nghiệp vụ.

### 1.4 Vì sao áp dụng (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tự `new` phụ thuộc bên trong class | Đơn giản | Không thay được khi test, phụ thuộc cứng | Object giá trị (`Money`, `LocalDate`) |
| DI với kiểu cụ thể | Test được bằng mock class | Nghiệp vụ vẫn biết chi tiết hạ tầng | Ứng dụng nhỏ, hạ tầng ổn định |
| **DI + DIP (phụ thuộc vào interface của nghiệp vụ)** | Nghiệp vụ độc lập, test nhanh, đổi hạ tầng không đụng nghiệp vụ | Thêm interface và adapter | Nghiệp vụ phức tạp, sống lâu, nhiều hạ tầng |

**Khi nào không nên:** interface cho mọi class nội bộ không có biến thể và không phải ranh giới hạ tầng; đó là over-engineering (xem [Refactor bằng pattern](refactoring-to-patterns)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [SOLID phần 2: LSP và ISP](solid-lsp-isp); về cơ chế container: [Spring IoC và DI](spring-ioc-di).

- **Mục 2**: thuật ngữ.
- **Mục 3**: DIP và quyền sở hữu interface; các dạng DI và composition root; IoC và container; bảng phân biệt có ví dụ chéo (có sơ đồ động).
- **Mục 4**: áp DIP cho `PlaceOrderService`; composition root viết tay không dùng Spring; cùng đồ thị với Spring; test bằng adapter giả.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **High-level module** | Module chứa chính sách, luật nghiệp vụ | `PlaceOrderService` |
| **Low-level module** | Module chứa chi tiết kỹ thuật | Client SDK Momo, JPA repository |
| **Abstraction** | Interface hoặc lớp trừu tượng mô tả "cần gì" | `PaymentGateway` |
| **Phụ thuộc mã nguồn** | `import`, kế thừa, dùng kiểu: thứ compiler thấy | `order` import `PaymentGateway` |
| **Luồng điều khiển** | Thứ tự lời gọi lúc chạy | `PlaceOrderService` gọi xuống adapter |
| **Composition root** | Một nơi duy nhất tạo và nối mọi object khi khởi động | `main()` hoặc các `@Configuration` |
| **IoC container** | Thư viện làm composition root thay bạn | `ApplicationContext` của Spring |
| **Port / adapter** | Interface do nghiệp vụ định nghĩa / cài đặt bằng công nghệ cụ thể | `PaymentGateway` / `MomoGatewayAdapter` |

**Mô hình tư duy:** tách hai đồ thị. **Đồ thị lời gọi** (lúc chạy) luôn đi từ nghiệp vụ xuống hạ tầng. **Đồ thị phụ thuộc mã nguồn** (lúc biên dịch) là thứ DIP muốn **đảo ngược** ở ranh giới hạ tầng: hạ tầng phụ thuộc vào nghiệp vụ, không ngược lại.

## 3. Cơ chế hoạt động

Mục này giải thích từng khái niệm theo cách nó vận hành trong code, rồi đặt ba khái niệm cạnh nhau.

### 3.1 DIP: đảo hướng phụ thuộc mã nguồn

Robert C. Martin phát biểu DIP thành hai ý: (a) module cấp cao không phụ thuộc module cấp thấp, cả hai phụ thuộc abstraction; (b) abstraction không phụ thuộc chi tiết, chi tiết phụ thuộc abstraction. Cách đảo hướng, từng bước:

1. **Xác định ranh giới**: chỗ nghiệp vụ chạm tới hạ tầng (thanh toán, lưu trữ, gửi email, gọi API ngoài).
2. **Định nghĩa interface theo nhu cầu của nghiệp vụ**, bằng ngôn ngữ nghiệp vụ: `PaymentGateway.charge(PaymentRequest)`, không phải `MomoClient.createPayment(MomoPaymentRequest)`.
3. **Đặt interface trong package của nghiệp vụ** (bên dùng). Đây là phần "đảo": interface thuộc về bên cấp cao.
4. **Viết adapter ở package hạ tầng**, cài đặt interface và gọi SDK. Adapter `import` interface của nghiệp vụ, tức là hạ tầng phụ thuộc vào nghiệp vụ.
5. **Nối lúc khởi động** (DI): đưa adapter vào chỗ nghiệp vụ cần interface.

Sơ đồ dưới đây cho thấy lời gọi lúc chạy vẫn đi từ nghiệp vụ xuống hạ tầng, trong khi phụ thuộc biên dịch hướng vào trong:

```flow
title: Lúc chạy gọi xuống, lúc biên dịch phụ thuộc hướng vào nghiệp vụ
actors: PlaceOrderService (nghiệp vụ), PaymentGateway (interface của nghiệp vụ), MomoGatewayAdapter (hạ tầng), SDK Momo
PlaceOrderService (nghiệp vụ) -> PaymentGateway (interface của nghiệp vụ): charge(PaymentRequest) | Nghiệp vụ chỉ biết interface do chính nó định nghĩa.
PaymentGateway (interface của nghiệp vụ) -> MomoGatewayAdapter (hạ tầng): charge(...) | Đa hình: cài đặt thật là adapter, được nối lúc khởi động.
MomoGatewayAdapter (hạ tầng) -> SDK Momo: createPayment(MomoPaymentRequest) | Chỉ adapter biết SDK.
SDK Momo --> MomoGatewayAdapter (hạ tầng): resultCode = 0
MomoGatewayAdapter (hạ tầng) --> PlaceOrderService (nghiệp vụ): PaymentResult.Success | Dịch về kiểu của nghiệp vụ.
note: Phụ thuộc mã nguồn: adapter import PaymentGateway; package nghiệp vụ không import gì của Momo
```

Vì sao gọi là "đảo ngược": trong thiết kế truyền thống, nghiệp vụ phụ thuộc thư viện hạ tầng (mũi tên phụ thuộc cùng chiều với lời gọi). DIP làm mũi tên phụ thuộc ở ranh giới **ngược chiều** với lời gọi.

**Hệ quả thực tế:** câu hỏi "interface đặt ở đâu?" có câu trả lời rõ: ở package của **bên dùng**. Nếu `PaymentGateway` nằm trong package `payment.momo`, nghiệp vụ vẫn phải import package Momo, và DIP không đạt dù có interface.

### 3.2 DI: các dạng tiêm phụ thuộc

DI trả lời "ai tạo phụ thuộc và đưa vào". Bốn dạng:

| Dạng | Cách | Ưu điểm | Nhược điểm |
|---|---|---|---|
| **Constructor injection** | Phụ thuộc là tham số constructor, field `final` | Object luôn đầy đủ sau khi tạo, bất biến, phụ thuộc lộ rõ, test bằng `new` | Constructor dài khi có nhiều phụ thuộc (đó cũng là tín hiệu vi phạm SRP) |
| **Setter injection** | Gọi setter sau khi tạo | Phụ thuộc tuỳ chọn, thay được sau | Object có thể ở trạng thái thiếu phụ thuộc |
| **Field injection** | Framework gán thẳng vào field (`@Autowired` trên field) | Ngắn | Không tạo được object đúng trong test nếu không có framework; phụ thuộc bị giấu; không `final` |
| **Method injection** | Truyền phụ thuộc vào từng lời gọi | Phụ thuộc theo từng lời gọi | Chỉ hợp với phụ thuộc thay đổi theo lời gọi |

Tài liệu Spring khuyên dùng constructor injection cho phụ thuộc bắt buộc; từ Spring 4.3, class chỉ có một constructor không cần `@Autowired`.

Ngoài "đưa vào thế nào", DI còn có câu hỏi "**tạo ở đâu**". Câu trả lời là **composition root**: một chỗ duy nhất gần điểm khởi động của ứng dụng, nơi mọi object được tạo và nối với nhau. Code nghiệp vụ không bao giờ tự `new` phụ thuộc hạ tầng hay tự đi tìm nó (service locator). Composition root có thể viết tay (mục 4.2) hoặc do container đảm nhận.

**Hệ quả thực tế:** constructor có 8 tham số không phải lỗi của DI; đó là DI đang **cho bạn thấy** class có quá nhiều trách nhiệm.

### 3.3 IoC: framework gọi code của bạn

Trong code thư viện thông thường, code của bạn điều khiển luồng và gọi thư viện. Với IoC, framework điều khiển luồng và gọi code của bạn ở các điểm đã định. Các dạng IoC quen thuộc:

1. **Callback và Template Method**: `JdbcTemplate` gọi `RowMapper` của bạn cho mỗi dòng.
2. **Sự kiện**: framework gọi `@EventListener` khi có sự kiện.
3. **Web framework**: Spring MVC nhận request và gọi method controller của bạn.
4. **Container DI**: container tạo object của bạn, quyết định vòng đời, và nối phụ thuộc.

Container của Spring làm composition root thay bạn qua các bước (rút gọn; chi tiết ở bài [Spring IoC và DI](spring-ioc-di)):

```flow
title: Container làm composition root: tạo, nối, bọc, rồi giao quyền điều khiển cho framework
actors: Spring container, MomoGatewayAdapter, PlaceOrderService, Spring MVC
Spring container -> Spring container: quét package, đọc @Configuration, tạo BeanDefinition | Biết cần tạo những gì và phụ thuộc ra sao.
Spring container -> MomoGatewayAdapter: tạo bean (không phụ thuộc bean nào khác trong ví dụ) | Thứ tự tạo theo đồ thị phụ thuộc.
Spring container -> PlaceOrderService: new PlaceOrderService(paymentGateway, ...) | DI: inject adapter qua constructor, nơi cần interface.
Spring container -> PlaceOrderService: bọc proxy cho @Transactional | BeanPostProcessor: thêm hành vi mà class không tự viết.
Spring container -> Spring MVC: sẵn sàng nhận request | Từ đây framework điều khiển luồng.
Spring MVC -> PlaceOrderService: placeOrder(...) qua controller | IoC: framework gọi code của bạn khi có request.
```

**Hệ quả thực tế:** IoC là lý do code Spring "không có `main()` thật": luồng do framework điều khiển. Hiểu các điểm framework gọi vào (controller, listener, scheduled, proxy) là hiểu code của bạn chạy khi nào.

### 3.4 Phân biệt bằng ví dụ chéo

Ba khái niệm độc lập với nhau; bảng dưới cho thấy có thể có cái này mà không có cái kia:

| Tình huống | DIP | DI | IoC |
|---|---|---|---|
| `PlaceOrderService` nhận `JpaOrderRepository` (class cụ thể) qua constructor, Spring inject | **Không** | Có | Có |
| `PlaceOrderService` nhận `OrderRepository` (interface của nghiệp vụ) qua constructor, nối bằng `main()` tự viết | Có | Có | **Không** (không framework) |
| `PlaceOrderService` tự gọi `ServiceLocator.get(OrderRepository.class)` | Có (phụ thuộc interface) | **Không** (tự đi tìm) | Một phần |
| `PlaceOrderService` tự `new MomoPaymentClient(...)` | Không | Không | Không |
| Interface `OrderRepository` đặt trong package `persistence.jpa` | **Không** (nghiệp vụ import package hạ tầng) | Có thể | Có thể |

Tóm gọn: **DIP** là về **hướng mũi tên** giữa các module; **DI** là về **cách object nhận phụ thuộc**; **IoC** là về **ai điều khiển luồng**. Spring cho bạn DI và IoC miễn phí; DIP là quyết định thiết kế của bạn.

**Hệ quả thực tế:** "dùng Spring nên đã tuân thủ DIP" là ngộ nhận phổ biến nhất. Kiểm tra DIP bằng cách nhìn `import` của package nghiệp vụ, không bằng cách nhìn có `@Autowired` hay không.

### 3.5 Vòng đời và scope khi tiêm phụ thuộc

DI không chỉ là "đưa object vào", mà còn là quyết định **object sống bao lâu** và **ai dùng chung**:

1. **Singleton** (mặc định của Spring): một instance cho cả container, dùng chung giữa mọi thread. Phù hợp với service và adapter **không trạng thái**; field chỉ là phụ thuộc `final`.
2. **Prototype**: mỗi lần lấy một instance mới. Inject một bean prototype vào bean singleton chỉ tạo **một lần** lúc tạo singleton; muốn instance mới mỗi lần dùng, inject `ObjectProvider<T>` và gọi `getObject()`.
3. **Request, session** (ứng dụng web): một instance mỗi request hoặc phiên; Spring inject một proxy để singleton dùng được.
4. **Tài nguyên có vòng đời** (connection pool, client HTTP): composition root tạo và cũng phải đóng chúng khi tắt (`@PreDestroy`, `close()`).

Quy tắc hướng: object sống lâu không được giữ tham chiếu trực tiếp tới object sống ngắn hơn nó (singleton giữ object theo request là lỗi dữ liệu lẫn giữa người dùng).

**Hệ quả thực tế:** khi viết composition root bằng tay, bạn phải tự quyết định từng vòng đời; đây là một trong những lý do container đáng giá khi ứng dụng lớn.

## 4. Sử dụng trong thực tế

Mục này áp DIP cho luồng đặt hàng, viết composition root bằng tay để thấy rõ DI không cần framework, nối cùng đồ thị bằng Spring, và tận dụng kết quả để test nhanh.

### 4.1 Áp DIP cho `PlaceOrderService`

Cấu trúc package sau khi đảo hướng. Để ý interface nằm ở `order.application`, cạnh nơi dùng:

```text
vn.shopnow.order
├── domain/            Order, OrderLine, Money
├── application/       PlaceOrderService, PaymentGateway (interface), OrderRepository (interface), Notifier (interface)
vn.shopnow.payment.momo
└── MomoGatewayAdapter          implements order.application.PaymentGateway
vn.shopnow.persistence
└── JpaOrderRepositoryAdapter   implements order.application.OrderRepository
vn.shopnow.notification
└── SmtpNotifier                implements order.application.Notifier
```

Service nghiệp vụ chỉ biết interface của chính nó:

```java
package vn.shopnow.order.application;

public interface PaymentGateway { PaymentResult charge(PaymentRequest request); }
public interface OrderRepository { void save(Order order); Optional<Order> findById(OrderId id); }

public class PlaceOrderService {
    private final OrderRepository orders;
    private final PaymentGateway payments;
    private final Notifier notifier;

    public PlaceOrderService(OrderRepository orders, PaymentGateway payments, Notifier notifier) {
        this.orders = orders; this.payments = payments; this.notifier = notifier;
    }

    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.from(command);
        PaymentResult paid = payments.charge(PaymentRequest.of(order.id(), order.total()));
        if (!(paid instanceof PaymentResult.Success)) throw new PaymentDeclinedException(order.id());
        orders.save(order);
        notifier.orderPlaced(order);
        return order.id();
    }
}
```

Để ý class này **không có annotation Spring nào**. Nó là Java thuần; việc nối do composition root lo (mục 4.2, 4.3). Luật ArchUnit giữ hướng phụ thuộc:

```java
@ArchTest
static final ArchRule applicationIsFreeOfInfrastructure = noClasses()
    .that().resideInAPackage("vn.shopnow.order..")
    .should().dependOnClassesThat().resideInAnyPackage(
        "com.momo..", "jakarta.persistence..", "jakarta.mail..", "vn.shopnow.payment..", "vn.shopnow.persistence..");
```

Cách kiểm chứng: chạy `jdeps -verbose:package` trên `target/classes` và xác nhận package `vn.shopnow.order` không còn phụ thuộc ra ngoài ngoài JDK. Thêm VNPay giờ chỉ là thêm `VnpayGatewayAdapter` và chọn adapter ở composition root; `PlaceOrderService` không đổi.

### 4.2 Composition root viết tay, không framework

Để thấy DI không phụ thuộc Spring, đây là toàn bộ việc nối cho một công cụ dòng lệnh nhập đơn hàng hàng loạt (rút gọn):

```java
public final class ImportOrdersApp {
    public static void main(String[] args) {
        // 1) Cấu hình từ môi trường
        var config = AppConfig.fromEnv();

        // 2) Tạo hạ tầng (chi tiết) một lần, tại đây
        DataSource dataSource = HikariFactory.create(config.dbUrl(), config.dbUser(), config.dbPassword());
        OrderRepository orders = new JdbcOrderRepositoryAdapter(dataSource);
        PaymentGateway payments = new MomoGatewayAdapter(new MomoClient(config.momoEndpoint(), config.momoKey()));
        Notifier notifier = args.length > 1 && args[1].equals("--silent") ? Notifier.NONE : new SmtpNotifier(config.smtp());

        // 3) Tạo nghiệp vụ, đưa phụ thuộc vào qua constructor
        PlaceOrderService placeOrder = new PlaceOrderService(orders, payments, notifier);

        // 4) Giao việc
        new CsvOrderImporter(placeOrder).run(Path.of(args[0]));
    }
}
```

Bốn điểm quyết định:

- **Mọi `new` của hạ tầng nằm ở đây**, không nằm trong `PlaceOrderService`. Đọc một file là biết ứng dụng được ghép từ những gì.
- **Chọn cài đặt theo điều kiện** (`--silent` dùng `Notifier.NONE`, một Null Object) ở composition root, không rải `if` trong nghiệp vụ.
- **Thứ tự tạo theo đồ thị phụ thuộc**: hạ tầng trước, nghiệp vụ sau. Container làm đúng việc này tự động khi đồ thị lớn.
- **Vòng đời**: `dataSource` được tạo một lần và dùng chung; với ứng dụng dài hạn, composition root cũng là nơi đóng tài nguyên khi tắt.

Viết tay hợp với công cụ nhỏ, hàm serverless, hoặc thư viện không muốn kéo theo Spring. Khi đồ thị có hàng trăm object, cần proxy (transaction), scope theo request, cấu hình theo môi trường, container trở nên đáng giá.

### 4.3 Cùng đồ thị với Spring

Có hai cách để Spring làm composition root. Cách thứ nhất giữ class nghiệp vụ thuần Java, khai báo bean trong `@Configuration` ở tầng ngoài cùng:

```java
@Configuration
class OrderWiring {
    @Bean
    PlaceOrderService placeOrderService(OrderRepository orders, PaymentGateway payments, Notifier notifier) {
        return new PlaceOrderService(orders, payments, notifier);
    }
}

@Component
class MomoGatewayAdapter implements PaymentGateway { /* ... */ }
```

Cách thứ hai thực dụng hơn và phổ biến hơn: đặt `@Service` lên `PlaceOrderService` (một annotation framework trong tầng ứng dụng, đa số đội chấp nhận được), giữ quy tắc cứng là **domain** không import Spring. Cả hai đều giữ DIP, vì hướng phụ thuộc giữa nghiệp vụ và hạ tầng không đổi.

Khi có nhiều cài đặt cho một interface:

```java
@Configuration
class PaymentWiring {
    @Bean @Primary
    PaymentGateway routingPaymentGateway(List<ProviderGateway> providers) {   // chọn theo cấu hình đơn
        return new RoutingPaymentGateway(providers);
    }
}
```

`RoutingPaymentGateway` là một cài đặt `PaymentGateway` chọn cổng theo yêu cầu (Strategy), nên nghiệp vụ vẫn chỉ thấy một `PaymentGateway`. Với phụ thuộc tuỳ chọn hoặc cần tạo lười, inject `ObjectProvider<T>` thay vì gọi `applicationContext.getBean()` trong nghiệp vụ.

Cách kiểm chứng: test khởi động context (`@SpringBootTest` với các adapter thay bằng bean giả) khẳng định `PlaceOrderService` nhận đúng `RoutingPaymentGateway`; lỗi thiếu bean hay trùng bean lộ ra khi khởi động, không phải lúc chạy.

### 4.4 Field injection và vì sao tránh

So sánh hai phiên bản của cùng một class:

```java
@Service
class OrderQueryService {
    @Autowired private OrderRepository orders;        // field injection
    @Autowired private PriceFormatter formatter;
}

@Service
class OrderQueryService {
    private final OrderRepository orders;             // constructor injection
    private final PriceFormatter formatter;
    OrderQueryService(OrderRepository orders, PriceFormatter formatter) {
        this.orders = orders; this.formatter = formatter;
    }
}
```

Phiên bản đầu không thể tạo đúng trong unit test bằng `new` (field là `null`), cần reflection hoặc khởi động Spring; field không `final` nên có thể bị gán lại; và phụ thuộc chỉ thấy được khi đọc toàn bộ class. Với Lombok, `@RequiredArgsConstructor` sinh constructor cho mọi field `final`, nên constructor injection không dài hơn field injection.

### 4.5 Phần thưởng: test nghiệp vụ không cần hạ tầng

Nhờ DIP, test luồng đặt hàng dùng adapter giả trong bộ nhớ, chạy trong mili-giây:

```java
class PlaceOrderServiceTest {
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository();
    private final FakePaymentGateway payments = new FakePaymentGateway();
    private final RecordingNotifier notifier = new RecordingNotifier();
    private final PlaceOrderService service = new PlaceOrderService(orders, payments, notifier);

    @Test
    void declinedPaymentDoesNotSaveOrNotify() {
        payments.declineNext();
        assertThatThrownBy(() -> service.place(aCommand())).isInstanceOf(PaymentDeclinedException.class);
        assertThat(orders.all()).isEmpty();
        assertThat(notifier.sent()).isEmpty();
    }
}
```

Adapter giả (`InMemoryOrderRepository`, `FakePaymentGateway`) là cài đặt thật của interface, đơn giản, nên test đọc như mô tả nghiệp vụ và không phụ thuộc thư viện mock. Chúng nên chạy qua cùng **contract test** với adapter thật (xem [LSP và ISP](solid-lsp-isp)) để bảo đảm bản giả hành xử đúng hợp đồng. Bộ test 9 phút ở mục 1.1 được tách thành: test nghiệp vụ dùng bản giả (vài giây), test adapter với Testcontainers và WireMock (chạy riêng), vài test đầu cuối.

### 4.6 Chuyển dần một codebase có sẵn sang DIP

Không cần đảo hướng toàn bộ codebase trong một lần. ShopNow làm theo từng ranh giới, theo thứ tự đau nhất trước:

1. **Chọn một ranh giới** có lý do cụ thể: thanh toán (sắp thêm VNPay) hoặc gửi thông báo (test chậm vì SMTP).
2. **Viết interface ở package nghiệp vụ** với chữ ký theo nhu cầu hiện tại của nơi dùng, không thêm method "phòng khi cần".
3. **Biến class cũ thành adapter**: `MomoPaymentClient` được bọc bởi `MomoGatewayAdapter implements PaymentGateway`; class cũ giữ nguyên, chỉ không còn được nghiệp vụ dùng trực tiếp.
4. **Đổi kiểu phụ thuộc trong nghiệp vụ** từ class cụ thể sang interface; container vẫn inject đúng bean vì adapter là bean duy nhất cài interface đó.
5. **Thêm luật ArchUnit cho package vừa làm**, dùng cơ chế "freeze" để không chặn các vi phạm cũ ở package chưa làm.
6. **Lặp lại** cho ranh giới tiếp theo khi có lý do.

Mỗi bước là một pull request nhỏ, không đổi hành vi, có test bảo vệ; reviewer chỉ cần kiểm tra hai điều: chữ ký interface nói ngôn ngữ nghiệp vụ, và không còn `import` hạ tầng trong package vừa chuyển. Cách kiểm chứng tiến độ: số vi phạm bị "freeze" trong ArchUnit giảm dần theo thời gian; khi về 0, bỏ cơ chế freeze để luật trở thành cứng.

**Biến thể khi điều kiện khác đi:** codebase nhiều module Maven/Gradle thì đặt interface trong module nghiệp vụ và adapter trong module hạ tầng; build tool khi đó **chặn** phụ thuộc ngược ở mức module (module nghiệp vụ không khai báo phụ thuộc vào module hạ tầng), chắc chắn hơn luật ArchUnit.

## 5. Bẫy thường gặp và sự cố

### 5.1 "Có Spring nên đã có DIP"

- **Triệu chứng:** service inject class cụ thể (`JpaOrderRepository`, `MomoPaymentClient`); package nghiệp vụ import SDK và JPA.
- **Nguyên nhân:** nhầm DI (container inject) với DIP (hướng phụ thuộc).
- **Cách phát hiện:** nhìn `import` của package nghiệp vụ; luật ArchUnit ở mục 4.1.
- **Cách sửa:** interface theo nhu cầu nghiệp vụ, đặt ở package nghiệp vụ, adapter ở ngoài.

### 5.2 Interface nằm sai package

- **Triệu chứng:** có interface `PaymentGateway`, nhưng nó nằm trong `payment.momo` cùng adapter; nghiệp vụ vẫn import package Momo.
- **Nguyên nhân:** tạo interface "cho có" từ phía cài đặt.
- **Cách sửa:** chuyển interface về package của bên dùng; đổi chữ ký theo ngôn ngữ nghiệp vụ.

### 5.3 Service Locator trong nghiệp vụ

- **Triệu chứng:** `applicationContext.getBean(PaymentGateway.class)` giữa method; test phải dựng context.
- **Nguyên nhân:** tự đi tìm phụ thuộc thay vì nhận vào.
- **Cách sửa:** constructor injection; cần tạo lười thì `ObjectProvider<T>`.

:::pitfall Interface sao chép SDK
`PaymentGateway` có method `createPayment(String partnerCode, String requestType, String extraData)` giống hệt SDK Momo là DIP trên danh nghĩa: nghiệp vụ vẫn phụ thuộc vào **hình dạng** của chi tiết. Abstraction phải nói ngôn ngữ của bên dùng; adapter lo việc dịch.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | DIP | DI | IoC |
|---|---|---|---|
| Là gì | Nguyên lý về hướng phụ thuộc | Kỹ thuật đưa phụ thuộc vào | Nguyên lý framework điều khiển luồng |
| Câu hỏi | Ai phụ thuộc vào ai? | Ai tạo và nối object? | Ai gọi ai? |
| Công cụ | Interface ở package của bên dùng, ArchUnit | Constructor, composition root, container | Framework, callback, sự kiện |
| Không có thì | Nghiệp vụ dính hạ tầng | Object tự tạo phụ thuộc, khó test | Tự viết vòng đời, luồng request |

```text
Nghiệp vụ chạm hạ tầng (database, SDK, email)?     -> DIP: port của nghiệp vụ, adapter bên ngoài
Class cần phụ thuộc?                                -> DI qua constructor
Ứng dụng nhỏ, công cụ, hàm serverless?              -> composition root viết tay có thể đủ
Ứng dụng nhiều module, cần proxy, transaction?      -> IoC container (Spring)
Class nội bộ không có biến thể, không chạm hạ tầng? -> dùng class trực tiếp, không cần interface
```

## 7. Góc phỏng vấn

:::interview "Dependency Inversion, Dependency Injection và IoC khác nhau thế nào?"
DIP là nguyên lý về hướng phụ thuộc mã nguồn: nghiệp vụ và hạ tầng cùng phụ thuộc abstraction, abstraction do bên dùng định nghĩa. DI là kỹ thuật object nhận phụ thuộc từ ngoài (ưu tiên constructor), nối ở composition root. IoC là nguyên lý framework gọi code của bạn; DI là một dạng IoC. Ví dụ chéo: Spring inject `JpaOrderRepository` cụ thể là có DI, có IoC, không có DIP; `main()` tự nối interface là có DIP, có DI, không có IoC container. Bị trừ điểm: coi ba khái niệm là một.
:::

:::interview "Theo DIP, interface nên đặt ở package của bên dùng hay bên cài đặt? Vì sao?"
Ở package của bên dùng (nghiệp vụ). Như vậy hạ tầng import interface của nghiệp vụ, phụ thuộc hướng vào trong; nghiệp vụ không import gì của hạ tầng, đổi SDK hay database không biên dịch lại nghiệp vụ. Interface đặt ở package cài đặt thì nghiệp vụ vẫn phụ thuộc package hạ tầng, DIP không đạt. Interface cũng phải nói ngôn ngữ của bên dùng, không sao chép SDK.
:::

## Key takeaways

- DIP là về hướng phụ thuộc mã nguồn, DI là về cách nhận phụ thuộc, IoC là về ai điều khiển luồng; ba khái niệm độc lập.
- Interface (port) thuộc về package của bên dùng và nói ngôn ngữ nghiệp vụ; adapter hạ tầng import nó.
- Lời gọi lúc chạy đi từ nghiệp vụ xuống hạ tầng; DIP đảo hướng phụ thuộc biên dịch ở ranh giới.
- Ưu tiên constructor injection và một composition root; Spring là composition root tự động, không thay được quyết định DIP.
- Có Spring không có nghĩa là có DIP: kiểm tra import của package nghiệp vụ.
