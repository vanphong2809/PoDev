---
id: art-hexagonal-architecture-spring
slug: hexagonal-architecture-spring
title: "Hexagonal Architecture với Spring Boot: port, adapter và dependency rule"
summary: "Áp dụng Hexagonal và Clean Architecture thực dụng trong Spring Boot 3: dependency rule, port inbound/outbound, chỗ đặt @Transactional và JPA entity, unit test không cần Spring và ArchUnit chặn import sai."
topic: solid-clean
subtopic: "Clean/Hexagonal"
level: advanced
readTimeMin: 27
tags: [hexagonal, clean-architecture, ports-adapters, dip, spring-boot, archunit, testing]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-04, q-solid-clean-05, q-solid-clean-22, q-solid-clean-27]
relatedArticles: [layered-architecture-spring, solid-dip-di-ioc, modular-monolith-spring-modulith, ddd-building-blocks, design-patterns-in-spring]
---

Phần lớn dự án Spring Boot khởi đầu gọn gàng với ba tầng controller, service, repository; nhưng sau hai ba năm, luật nghiệp vụ nằm lẫn trong annotation JPA, DTO của web và SDK đối tác. Mỗi lần thêm kênh nhận đơn mới (Kafka, job CSV) hay đổi cổng thanh toán, bạn lại phải mở service cốt lõi ra vá và chạy bộ test mất cả chục phút vì phải dựng DB. Bài này đi thẳng vào cách triển khai **Hexagonal Architecture** (Ports and Adapters) thực dụng trong Spring Boot 3 — biết đặt `@Transactional` và entity JPA ở đâu, viết test chạy trong mili-giây, khoá ranh giới bằng ArchUnit và dừng đúng lúc với phần CRUD.

*(Đã nắm rõ định nghĩa Ports & Adapters? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 3–4 để xem xử lý JPA `@Version`, `@EntityGraph`, test không cần Spring và ArchUnit.)*

## 1. Bài toán thực tế và bản chất của Hexagonal Architecture

### 1.1 Nỗi đau trong codebase layered sau 3 năm

Nhìn lại `OrderService` của **ShopNow** sau ba năm phát triển theo [kiến trúc nhiều tầng](layered-architecture-spring). Ban đầu chỉ có API REST, nhưng giờ đơn hàng còn đổ về từ Kafka (sàn đối tác) và job nhập CSV:

```java
// TRƯỚC KHI TÁCH: nghiệp vụ dính chặt JPA, Kafka, Momo SDK và entity bị ORM ép có setter
@Service
public class OrderService {
    private final SpringDataOrderJpaRepo orders; // phụ thuộc thẳng JPA
    private final MomoSdkClient momo;            // lộ kiểu của SDK bên ngoài
    private final KafkaTemplate<String, String> kafka;

    @Transactional
    public OrderEntity placeOrder(PlaceOrderRequest httpReq) { // dính DTO của tầng web!
        OrderEntity entity = new OrderEntity();                // constructor rỗng cho Hibernate
        entity.setStatus("PAID");                              // setter công khai, không bảo vệ bất biến
        MomoChargeResponse res = momo.charge(httpReq.total()); // giữ DB connection khi chờ HTTP ngoài!
        if (!"00".equals(res.getResultCode())) {
            throw new RuntimeException("Momo error");
        }
        orders.save(entity);
        kafka.send("orders.placed", entity.getId().toString());
        return entity; // trả thẳng JPA entity ra controller -> dễ nổ LazyInitializationException
    }
}
```

Đoạn code trên dẫn tới bốn vấn đề lặp đi lặp lại trên production và trong mỗi PR:

- **Luật nghiệp vụ rò ra mọi kênh vào**: Kafka consumer và job CSV không tạo được `PlaceOrderRequest`, nên dev tiện tay chép lại vài dòng `if` kiểm tra đơn hàng ngay trong consumer và job — sau nửa năm ba kênh áp dụng ba bộ luật lệch nhau.
- **Test nghiệp vụ quá chậm**: muốn kiểm tra một luật tính giảm giá đơn giản cũng phải kéo theo `@SpringBootTest` và PostgreSQL; cả bộ test kéo dài **11 phút** (số liệu minh hoạ).
- **Đổi hạ tầng kéo theo sửa nghiệp vụ**: chuyển từ gửi mail trực tiếp sang dịch vụ thông báo nội bộ buộc phải sửa 6 method trong `OrderService` và sửa theo hàng loạt mock trong test.
- **Entity bị ORM làm méo**: vì Hibernate cần constructor không tham số, field không `final` và setter, một job batch gọi thẳng `entity.setLines(...)` trên đơn đã thanh toán mà không qua bất kỳ kiểm tra nào.

### 1.2 Bản chất, dependency rule và mô hình tư duy

**Hexagonal Architecture** (Alistair Cockburn, khoảng năm 2005) chia ứng dụng thành hai vùng: **bên trong** (core gồm domain và use case) và **bên ngoài** (mọi công nghệ: web, DB, Kafka, HTTP client). Bên trong nói chuyện với bên ngoài chỉ qua **port** (interface viết bằng ngôn ngữ nghiệp vụ do core sở hữu); bên ngoài cắm vào port qua **adapter** (bản cài đặt cho một công nghệ cụ thể). Hình lục giác chỉ là cách vẽ cho dễ nhìn, không mang nghĩa "sáu cạnh".

**Clean Architecture** (Robert C. Martin, 2012) và **Onion Architecture** (Jeffrey Palermo, 2008) dùng hình vòng tròn đồng tâm với cách chia tên gọi hơi khác (Entities / Use Cases / Interface Adapters / Frameworks), nhưng cùng chia sẻ đúng một quy tắc cốt lõi là **dependency rule**: *mọi mũi tên phụ thuộc mã nguồn chỉ được trỏ vào trong*. Khi vòng trong cần lưu DB hay gọi cổng thanh toán, nó định nghĩa interface (port ra) và vòng ngoài cài đặt — chính là [Dependency Inversion Principle (DIP)](solid-dip-di-ioc) ở cấp kiến trúc.

```text
   Adapter vào (driving)                   Adapter ra (driven)
 REST   Kafka   CSV job                 JPA repo   Momo   Outbox
  |       |        |                       ^        ^       ^
  v       v        v                       |        |       |
 [Port vào: PlaceOrderUseCase] -> [CORE] -> [Port ra: Repository,
                                 (Domain     PaymentGateway, Events]
                                 + UseCase)
       <-- Core không import Spring Web, JPA, Kafka, SDK -->
```

**Mô hình tư duy nhanh khi review code:** với mỗi class trong `domain` hoặc `application`, tự hỏi *"Nếu ngày mai đổi PostgreSQL sang MongoDB, đổi Momo sang VNPay, hay gọi use case này từ gRPC thay vì REST, file này có phải sửa không?"*. Nếu nằm trong core, câu trả lời phải là **không**.

Trong thực tế Spring Boot, thay vì tranh luận tên gọi giữa Hexagonal, Onion và Clean, đa số đội chốt một bộ từ vựng ba tầng nhất quán trong tên package: **`domain`**, **`application`** (use case + port) và **`adapter`** (`in` và `out`).

## 2. Port, Adapter và cấu trúc package trong Spring Boot 3

Mục này giải quyết hai câu hỏi hay gặp khi bắt tay vào code: thiết kế **inbound port** (port vào) và **outbound port** (port ra) thế nào để nhiều kênh dùng chung một use case, và tổ chức package ra sao để kiểm soát được phụ thuộc.

### 2.1 Phân biệt inbound port và outbound port

Hai loại port cùng do core định nghĩa nhưng ngược chiều gọi và chiều cài đặt:

| Tiêu chí | Inbound port (driving) | Outbound port (driven) |
|---|---|---|
| Ai định nghĩa | Core (`application.port.in`) | Core (`application.port.out`) |
| Ai cài đặt | Core (`PlaceOrderService`) | Hạ tầng (`adapter.out.*`) |
| Ai gọi | Adapter vào (Controller, Kafka, Job) | Use case (`PlaceOrderService`) |
| Bắt buộc là interface? | Tuỳ chọn (nhiều đội gọi thẳng class use case) | **Bắt buộc** (để đảo chiều phụ thuộc) |
| Ví dụ | `PlaceOrderUseCase.place(command)` | `OrderRepository`, `PaymentGateway` |

Để ý điểm tinh tế về inbound port: dù controller gọi thẳng class `PlaceOrderService` không qua interface, dependency rule vẫn đúng vì adapter vào (ngoài) phụ thuộc vào use case (trong). Interface cho inbound port hữu ích khi bạn muốn tách rõ hợp đồng công khai cho nhiều adapter hoặc mock gọn trong `@WebMvcTest`, nhưng không phải luật cứng bắt buộc mọi use case phải nhân đôi file.

Ngược lại, **outbound port bắt buộc là interface** và phải thiết kế gọn theo nhu cầu của nghiệp vụ (ISP): `OrderRepository` chỉ có `save(Order)` và `findById(OrderId)`, tuyệt đối không kế thừa `JpaRepository` hay trả về kiểu của SDK thanh toán.

Sơ đồ dưới đây minh hoạ một request đặt hàng đi từ REST qua hexagon, cho thấy mọi chuyển đổi dữ liệu đều dừng ở hai lớp adapter:

```flow
title: Luồng đặt hàng đi qua Hexagonal Architecture
actors: OrderController (in), PlaceOrderService, Order (domain), JpaOrderAdapter (out)
OrderController (in) -> PlaceOrderService: place(PlaceOrderCommand) | Adapter dịch JSON sang command; use case không biết HTTP.
PlaceOrderService -> PlaceOrderService: mở transaction (@Transactional) | Ranh giới giao dịch thuộc tầng application.
PlaceOrderService -> Order (domain): Order.place(customerId, lines) | Luật nghiệp vụ thuần Java: kiểm tra rỗng, tính tổng.
Order (domain) --> PlaceOrderService: Order hợp lệ (hoặc exception nghiệp vụ)
PlaceOrderService -> JpaOrderAdapter (out): orderRepository.save(order) | Gọi qua outbound port OrderRepository.
JpaOrderAdapter (out) -> JpaOrderAdapter (out): map Order -> OrderJpaEntity, persist | Chỉ adapter persistence biết JPA.
PlaceOrderService --> OrderController (in): OrderId; commit | Controller dịch kết quả sang 201 Created.
note: Domain không gọi ra ngoài; mọi chạm tới công nghệ đều ở hai đầu adapter
```

### 2.2 Cấu trúc package và cài đặt Domain, Use Case, Adapter

Đặt ranh giới rõ trong tên package giúp cả dev mới lẫn ArchUnit đọc ra kiến trúc ngay lập tức:

```text
vn.shopnow.order
├── domain/                    thuần Java (không Spring, JPA, Kafka)
│   ├── Order.java             aggregate root, bảo vệ bất biến
│   ├── OrderLine.java, Money.java, OrderId.java
│   └── OrderPlaced.java       domain event (Java record)
├── application/
│   ├── port/in/               PlaceOrderUseCase, PlaceOrderCommand
│   ├── port/out/              OrderRepository, PaymentGateway,
│   │                          OrderEventsPublisher, OrderQueries
│   └── PlaceOrderService.java điều phối use case
└── adapter/
    ├── in/web/                OrderController, PlaceOrderRequest
    ├── in/kafka/              PartnerOrderConsumer
    ├── out/persistence/       OrderJpaEntity, OrderJpaMapper,
    │                          JpaOrderRepositoryAdapter
    └── out/payment/           MomoPaymentAdapter, OrderAdaptersConfig
```

**Tầng Domain** hoàn toàn thuần Java, không annotation ORM, không setter công khai. Để ý tách riêng `place()` (tạo mới theo luật nghiệp vụ) và `restore()` (khôi phục bản ghi đã hợp lệ từ DB cho adapter):

```java
public final class Order {
    private final OrderId id;
    private final CustomerId customerId;
    private final List<OrderLine> lines;
    private OrderStatus status;

    private Order(OrderId id, CustomerId customerId, List<OrderLine> lines, OrderStatus status) {
        this.id = id;
        this.customerId = customerId;
        this.lines = new ArrayList<>(lines);
        this.status = status;
    }

    public static Order place(CustomerId customerId, List<OrderLine> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new EmptyOrderException();
        }
        return new Order(OrderId.newId(), customerId, lines, OrderStatus.PLACED);
    }

    public static Order restore(OrderId id, CustomerId c, List<OrderLine> lines, OrderStatus s) {
        return new Order(id, c, lines, s); // chỉ dùng cho persistence adapter
    }

    public void markPaid() {
        if (status != OrderStatus.PLACED) {
            throw new IllegalOrderStateException(id, status, "markPaid");
        }
        status = OrderStatus.PAID;
    }

    public Money total() {
        return lines.stream().map(OrderLine::subtotal).reduce(Money.ZERO, Money::plus);
    }

    public List<OrderLine> lines() { return List.copyOf(lines); }
    public OrderId id() { return id; }
    public OrderStatus status() { return status; }
    public CustomerId customerId() { return customerId; }
}
```

**Tầng Application** khai báo port bằng ngôn ngữ nghiệp vụ và điều phối trong `PlaceOrderService`. Lưu ý quan trọng: trong hệ thống production, ta **không** gọi API thanh toán HTTP ở giữa transaction database (sẽ phân tích kỹ ở Mục 3.1). Dưới đây là use case chỉ giữ transaction cho phần ghi DB + ghi outbox:

```java
public interface PlaceOrderUseCase {
    OrderId place(PlaceOrderCommand command);
}

public interface OrderRepository {
    void save(Order order);
    Optional<Order> findById(OrderId id);
}

public interface OrderEventsPublisher {
    void publish(OrderPlaced event);
}

@Service
class PlaceOrderService implements PlaceOrderUseCase {
    private final OrderRepository orders;
    private final OrderEventsPublisher events;

    PlaceOrderService(OrderRepository orders, OrderEventsPublisher events) {
        this.orders = orders;
        this.events = events;
    }

    @Override
    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.place(command.customerId(), command.lines());
        orders.save(order);
        events.publish(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order.id();
    }
}
```

**Nhiều adapter vào cùng gọi một use case**: REST controller dịch JSON sang `PlaceOrderCommand` và dịch exception sang mã HTTP; Kafka consumer dịch message đối tác và phân biệt lỗi nghiệp vụ (đẩy thẳng sang Dead Letter Topic) với lỗi kỹ thuật (để Spring Kafka retry). Logic đặt hàng nằm ở đúng một chỗ:

```java
@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final PlaceOrderUseCase placeOrder;

    OrderController(PlaceOrderUseCase placeOrder) {
        this.placeOrder = placeOrder;
    }

    @PostMapping
    ResponseEntity<Map<String, String>> place(
            @Valid @RequestBody PlaceOrderRequest req,
            @AuthenticationPrincipal ShopUser user) {
        OrderId id = placeOrder.place(req.toCommand(user.customerId()));
        URI location = URI.create("/api/orders/" + id.value());
        return ResponseEntity.created(location).body(Map.of("id", id.value().toString()));
    }
}

@Component
class PartnerOrderConsumer {
    private final PlaceOrderUseCase placeOrder;

    PartnerOrderConsumer(PlaceOrderUseCase placeOrder) {
        this.placeOrder = placeOrder;
    }

    @KafkaListener(topics = "partner.orders", groupId = "order-service")
    void on(PartnerOrderMessage message) {
        try {
            placeOrder.place(message.toCommand());
        } catch (EmptyOrderException | IllegalOrderStateException e) {
            throw new NonRetryableBusinessException(e); // đưa sang DLT, không retry vô ích
        }
    }
}
```

Cuối cùng, **composition root** (lớp `@Configuration` ở tầng ngoài) chịu trách nhiệm chọn adapter theo cấu hình môi trường và bọc decorator đo metric mà core không hề hay biết:

```java
@Configuration
class OrderAdaptersConfig {

    @Bean
    @ConditionalOnProperty(name = "shopnow.payment.provider", havingValue = "momo", matchIfMissing = true)
    PaymentGateway momoPaymentGateway(MomoClient client, MeterRegistry registry) {
        return new MeteredPaymentGateway(new MomoPaymentAdapter(client), registry, "momo");
    }

    @Bean
    @ConditionalOnProperty(name = "shopnow.payment.provider", havingValue = "sandbox")
    PaymentGateway sandboxPaymentGateway() {
        return new AlwaysApprovePaymentGateway(); // môi trường demo, không nhét if(env) vào core
    }

    @Bean
    OrderEventsPublisher orderEventsPublisher(OutboxRepository outbox, ObjectMapper json) {
        return new OutboxOrderEventsPublisher(outbox, json); // ghi outbox cùng transaction
    }
}
```

## 3. `@Transactional`, JPA Entity và đường đọc (Read Model)

Đây là ba câu hỏi khiến nhiều đội áp dụng Hexagonal bị kẹt hoặc tự tạo ra gánh nặng boilerplate không cần thiết.

### 3.1 Đặt `@Transactional` ở đâu và bẫy gọi HTTP bên trong

Ranh giới transaction thuộc về **tầng application (use case)**, vì chính use case quyết định đơn vị công việc nguyên tử (lưu đơn + ghi outbox phải cùng thành công hoặc cùng rollback). Không đặt ở controller (quá rộng, giữ DB connection cả lúc serialize JSON) và không đặt ở từng method repository (quá hẹp, tách rời các thao tác lẽ ra phải nguyên tử).

Đặt `@Transactional` của Spring ngay trên class use case là lựa chọn **thực dụng** được đa số dự án Spring Boot chấp nhận — nó chỉ là một annotation khai báo ở tầng điều phối, không dính tới `domain`. Nếu muốn tầng `application` thuần Java 100%, bạn có thể bọc use case bằng `TransactionTemplate` ở `@Configuration` (composition root) hoặc định nghĩa port `TransactionRunner`, nhưng chi phí code thêm chỉ đáng khi core thực sự cần chạy ngoài Spring.

:::pitfall Giữ transaction mở khi gọi HTTP cổng thanh toán
Nếu `PlaceOrderService.place()` gắn `@Transactional` rồi gọi `paymentGateway.charge(...)` trực tiếp sang Momo/VNPay bên trong, connection của HikariCP bị giữ suốt 2–5 giây chờ mạng. Khi cổng thanh toán chậm, toàn bộ connection pool cạn sạch và kéo sập cả các API đọc. Hãy tách thành hai bước: (1) lưu đơn `PENDING_PAYMENT` trong transaction ngắn, (2) gọi HTTP thanh toán **ngoài** transaction với `idempotencyKey`, (3) mở transaction ngắn thứ hai để `markPaid()` (hoặc xử lý qua webhook/outbox).
:::

### 3.2 Tách JPA Entity hay dùng chung: quyết định theo từng aggregate

Có hai trường phái khi làm việc với Hibernate/JPA:

| Tiêu chí | Dùng chung (`@Entity` trên domain) | Tách riêng (Domain thuần + `OrderJpaEntity`) |
|---|---|---|
| Lượng code | Ít, không cần mapper | Thêm class entity JPA và mapper cho mỗi aggregate |
| Độ sạch của domain | Dính `jakarta.persistence`, constructor rỗng, proxy lazy | Hoàn toàn thuần Java, bảo vệ bất biến tuyệt đối |
| Dirty checking | Hibernate theo dõi tự nhiên | Phải cập nhật đúng entity managed khi lưu |
| Phù hợp khi | Module đơn giản, cấu trúc gần sát bảng DB | Aggregate lõi phức tạp, nhiều bất biến, sống lâu |

**Đừng tách một cách giáo điều cho toàn bộ dự án.** Hãy quyết định theo từng aggregate: ShopNow tách riêng `Order` và `OrderJpaEntity` (vì bất biến đơn hàng rất chặt), nhưng giữ `@Entity` trực tiếp cho các bảng danh mục đơn giản.

Khi đã tách, viết `JpaOrderRepositoryAdapter` cẩn thận ở hai điểm để tránh phá optimistic locking và tránh N+1:

```java
@Entity
@Table(name = "orders")
class OrderJpaEntity {
    @Id
    UUID id;
    UUID customerId;
    @Enumerated(EnumType.STRING)
    OrderStatus status;
    @Version
    long version;
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    List<OrderLineJpaEntity> lines = new ArrayList<>();

    protected OrderJpaEntity() {} // Hibernate cần; domain không bị ảnh hưởng
}

@Component
class JpaOrderRepositoryAdapter implements OrderRepository {
    private final SpringDataOrderJpaRepository jpa;
    private final OrderJpaMapper mapper;

    JpaOrderRepositoryAdapter(SpringDataOrderJpaRepository jpa, OrderJpaMapper mapper) {
        this.jpa = jpa;
        this.mapper = mapper;
    }

    @Override
    public void save(Order order) {
        OrderJpaEntity entity = jpa.findById(order.id().value())
            .orElseGet(() -> mapper.newEntity(order));
        mapper.copyState(order, entity); // giữ entity managed để bảo toàn @Version và dirty checking
        jpa.save(entity);
    }

    @Override
    public Optional<Order> findById(OrderId id) {
        return jpa.findWithLinesById(id.value()).map(mapper::toDomain); // @EntityGraph nạp sẵn lines
    }
}
```

- **Cập nhật lên entity đang managed (`copyState`)** thay vì `new OrderJpaEntity()` mỗi lần lưu: nếu tạo mới entity rồi gọi `save()`, Hibernate chuyển sang `merge` và rất dễ mất giá trị `@Version` cũ, làm hỏng optimistic locking.
- **Nạp đủ dữ liệu bằng `@EntityGraph`** (hoặc `JOIN FETCH`): vì mapper sẽ duyệt qua `entity.lines` ngay trong adapter, nếu để lazy loading mặc định sẽ gây truy vấn N+1 hoặc `LazyInitializationException` khi thoát transaction. Ngoài ra, đừng bao giờ trả `OrderJpaEntity` trực tiếp ra REST controller vì sẽ làm API dính chặt vào schema DB và lộ trường nhạy cảm.

### 3.3 Đường đọc (Query): không ép đi qua domain

Use case **ghi** (đặt đơn, huỷ đơn) cần đi qua domain để bảo vệ bất biến. Nhưng màn hình **đọc** (danh sách đơn của khách, trang tìm kiếm admin) không sửa trạng thái nào — nếu ép nạp cả `Order` aggregate rồi map sang domain rồi map tiếp sang DTO thì vừa chậm vừa tốn công viết mapper.

Cách làm thực dụng (theo hướng CQRS nhẹ) vẫn giữ nguyên dependency rule:

- Khai báo outbound port đọc ngay trong `application.port.out`, trả thẳng **read model** (`record`): `OrderQueries.summariesOf(CustomerId, Pageable)`.
- Adapter persistence cài port này bằng JPQL constructor projection (`select new ...`) hoặc SQL/jOOQ lấy đúng các cột cần hiển thị, chạy trong `@Transactional(readOnly = true)`.
- Không đi qua `Order` domain object, bỏ hẳn gánh nặng mapping cho 70–80% API đọc trong hệ thống.

## 4. Kiểm thử không cần Spring và bảo vệ ranh giới bằng ArchUnit

Lợi ích rõ ràng nhất của Hexagonal không nằm trên slide kiến trúc, mà nằm ở tốc độ chạy test hằng ngày và khả năng chặn lỗi phụ thuộc tự động trong CI.

### 4.1 Test use case trong mili-giây bằng Fake Adapter

Vì mọi dependency ngoài của `PlaceOrderService` đều là outbound port nhỏ gọn, bạn khởi tạo trực tiếp bằng `new` với các fake in-memory — không Spring context, không DB, không Docker:

```flow
title: Test use case bằng fake adapter không cần Spring
actors: PlaceOrderServiceTest, PlaceOrderService, InMemoryOrderRepo, RecordingEvents
PlaceOrderServiceTest -> PlaceOrderService: place(command) | Khởi tạo bằng new, không Spring proxy.
PlaceOrderService -> PlaceOrderService: Order.place(...) | Chạy luật domain thật.
PlaceOrderService -> InMemoryOrderRepo: save(order) | Lưu vào Map trong RAM.
PlaceOrderService -> RecordingEvents: publish(OrderPlaced) | Ghi sự kiện vào List trong RAM.
PlaceOrderService --> PlaceOrderServiceTest: OrderId
PlaceOrderServiceTest -> InMemoryOrderRepo: findById(id) | Kiểm tra trạng thái sau khi lưu.
InMemoryOrderRepo --> PlaceOrderServiceTest: Order(PLACED) | Toàn bộ test chạy vài mili-giây.
```

```java
class PlaceOrderServiceTest {
    private final InMemoryOrderRepository orders = new InMemoryOrderRepository();
    private final RecordingEventsPublisher events = new RecordingEventsPublisher();
    private final PlaceOrderService service = new PlaceOrderService(orders, events);

    @Test
    void placingValidOrderSavesAggregateAndPublishesEvent() {
        OrderId id = service.place(aCommandWithTwoLines());

        assertThat(orders.findById(id))
            .isPresent()
            .get()
            .extracting(Order::status)
            .isEqualTo(OrderStatus.PLACED);
        assertThat(events.published()).hasSize(1);
    }

    @Test
    void emptyOrderIsRejectedWithoutSaving() {
        assertThatThrownBy(() -> service.place(anEmptyOrderCommand()))
            .isInstanceOf(EmptyOrderException.class);
        assertThat(orders.all()).isEmpty();
        assertThat(events.published()).isEmpty();
    }
}
```

Một vài kinh nghiệm test thực tế:
- **Fake hay Mock?** Dùng **fake in-memory** cho repository (để assert trên trạng thái thực tế thay vì verify từng lời gọi dễ gãy khi refactor); dùng **mock** hoặc spy cho port gây tác dụng phụ (gửi email, bắn event) khi cần xác nhận tương tác.
- **Giữ fake không lệch bản thật:** viết một bộ **contract test** trừu tượng cho `OrderRepository` (xem [LSP và ISP](solid-lsp-isp)) và chạy nó trên cả `InMemoryOrderRepository` lẫn `JpaOrderRepositoryAdapter` (với Testcontainers). Đặt các bản fake dùng chung vào `src/testFixtures` (plugin `java-test-fixtures` của Gradle) để các module dùng chung.
- **Tháp test gọn nhẹ:** hàng trăm unit test domain + use case chạy trong vài giây; `@DataJpaTest` + Testcontainers cho adapter persistence; WireMock cho adapter HTTP; `@WebMvcTest` cho controller; và chỉ cần vài `@SpringBootTest` end-to-end cho các luồng sống còn. Nhờ vậy bộ test 11 phút ở Mục 1.1 rút xuống còn khoảng 2 phút (số liệu minh hoạ).

### 4.2 Khoá ranh giới kiến trúc bằng ArchUnit trong CI

Quy tắc kiến trúc nằm trên Confluence sẽ bị phá vỡ ngay trong tuần bận rộn đầu tiên. **ArchUnit** đọc bytecode đã biên dịch và chạy các luật phụ thuộc như unit test JUnit bình thường — ai đó vô tình import `OrderJpaEntity` vào `domain` hay gọi thẳng repository từ controller là CI báo đỏ ngay:

```java
@AnalyzeClasses(
    packages = "vn.shopnow.order",
    importOptions = ImportOption.DoNotIncludeTests.class
)
class HexagonalArchitectureTest {

    @ArchTest
    static final ArchRule onionStructure = Architectures.onionArchitecture()
        .domainModels("..domain..")
        .applicationServices("..application..")
        .adapter("web", "..adapter.in.web..")
        .adapter("kafka", "..adapter.in.kafka..")
        .adapter("persistence", "..adapter.out.persistence..")
        .adapter("payment", "..adapter.out.payment..");

    @ArchTest
    static final ArchRule domainHasNoFrameworkDependencies = noClasses()
        .that().resideInAPackage("..domain..")
        .should().dependOnClassesThat()
        .resideInAnyPackage(
            "org.springframework..",
            "jakarta.persistence..",
            "org.apache.kafka..");

    @ArchTest
    static final ArchRule noPackageCycles = SlicesRuleDefinition.slices()
        .matching("vn.shopnow.order.(*)..")
        .should().beFreeOfCycles();
}
```

Khi áp dụng ArchUnit vào **codebase cũ đang có hàng trăm vi phạm**, đừng tắt test hay cố sửa hết một lúc. Hãy bọc luật bằng `FreezingArchRule.freeze(rule)`: ArchUnit sẽ ghi danh sách vi phạm hiện tại vào một file store, **chỉ làm build đỏ khi xuất hiện vi phạm mới**, và tự động thu hẹp danh sách khi bạn dọn dần nợ kỹ thuật qua từng sprint.

**Giới hạn cần biết của ArchUnit:** nó chỉ phân tích phụ thuộc ở mức bytecode biên dịch, nên không phát hiện được gọi chéo qua reflection, qua chuỗi tên bean hay truy vấn chung bảng trong database. Nếu dự án đủ lớn và tách thành **Maven/Gradle multi-module** (`order-domain`, `order-application`, `order-adapters`), chính compiler sẽ chặn phụ thuộc ngược giữa các module ngay lúc gõ code; ArchUnit lúc đó vẫn có giá trị để giữ kỷ luật đặt tên, annotation và kiểm tra bên trong từng module. Với bài toán ranh giới giữa nhiều module nghiệp vụ, Spring Modulith (`ApplicationModules.verify()`) xây ngay trên nền ArchUnit (xem [Modular monolith với Spring Modulith](modular-monolith-spring-modulith)).

## 5. Bẫy thường gặp và over-engineering

### 5.1 Outbound port "giả danh" kế thừa Spring Data hoặc lộ SDK

- **Triệu chứng:** `OrderRepository extends JpaRepository<OrderJpaEntity, UUID>` nằm trong `application.port.out`, hoặc `PaymentGateway` trả về `com.momo.sdk.ChargeResponse`.
- **Nguyên nhân:** Đặt lại tên package cho giống sách Hexagonal nhưng vẫn giữ nguyên interface của thư viện hạ tầng để tiết kiệm vài chục dòng code.
- **Cách phát hiện:** Kiểm tra câu lệnh `import` ở `application.port.out` thấy `org.springframework.data` hoặc package của SDK đối tác; hoặc luật ArchUnit báo vi phạm.
- **Cách sửa:** Tách interface port ra thuần Java chỉ gồm các method use case thực sự gọi; giấu `JpaRepository` và SDK client vào bên trong lớp adapter ở `adapter.out.*`.

### 5.2 Mapper phá `@Version` hoặc gây truy vấn N+1

- **Triệu chứng:** Hai request cập nhật cùng một đơn ghi đè nhau âm thầm dù entity có `@Version`; hoặc tải 1 đơn hàng có 20 dòng sinh ra 21 câu `SELECT`.
- **Nguyên nhân:** Mapper tạo mới `new OrderJpaEntity()` rồi gọi `save()` làm mất version đang managed, hoặc đọc collection `@OneToMany` lazy chưa được nạp sẵn.
- **Cách sửa:** Nạp entity managed trước rồi copy trạng thái lên nó; dùng `@EntityGraph` hoặc `JOIN FETCH` trong adapter persistence; viết `@DataJpaTest` đếm số câu SQL thực thi (qua datasource-proxy).

### 5.3 Logic nghiệp vụ rò rỉ ra adapter vào

- **Triệu chứng:** `OrderController` kiểm tra *"đơn trên 50 triệu cần duyệt thủ công"*, nhưng `PartnerOrderConsumer` không có dòng `if` đó nên đơn đối tác lọt qua không duyệt.
- **Nguyên nhân:** Dev tiện tay viết rule ngay chỗ nhận ticket (controller) thay vì đưa vào `Order` hoặc `PlaceOrderService`.
- **Cách sửa:** Chuyển toàn bộ quy tắc nghiệp vụ vào domain/use case; adapter chỉ làm đúng hai việc: ánh xạ dữ liệu vào/ra và ánh xạ exception sang ngữ nghĩa của kênh (HTTP status, Kafka DLT).

:::pitfall Dùng Hexagonal cho mọi module CRUD
Một màn hình CRUD bảng danh mục (tạo, sửa, xoá, liệt kê) mà đi qua đủ `InboundPort → UseCase → Domain → OutboundPort → JpaAdapter → JpaEntity → Mapper` sẽ sinh ra 6–7 file chỉ để chuyển tiếp dữ liệu không có luật nào. Trong cùng một ứng dụng, hãy áp Hexagonal cho module nghiệp vụ lõi và giữ layered gọn nhẹ cho các module CRUD.
:::

## 6. Trade-off và khi nào không dùng

Hexagonal không làm code ngắn hơn — nó đổi thêm lớp gián tiếp và mapper để lấy **tốc độ kiểm thử**, **khả năng thay hạ tầng** và **bảo vệ nghiệp vụ khỏi mục ruỗng theo thời gian**.

| Khía cạnh | Không áp dụng (Layered thuần) | Áp dụng vừa đủ (Mục tiêu) | Áp dụng quá đà (Over-engineering) |
|---|---|---|---|
| **Cấu trúc** | Controller → Service → JpaRepository | Hexagonal cho lõi nghiệp vụ, layered/projection cho CRUD và màn hình đọc | Bắt mọi bảng cấu hình đều phải tách đủ 7 lớp và mapper |
| **Entity & JPA** | `@Entity` đi thẳng từ DB lên Controller | Tách domain thuần cho aggregate quan trọng; tách DTO ở web | Tách sạch mọi entity kèm 4 tầng DTO dù nghiệp vụ chỉ là CRUD |
| **Inbound port** | Không tách kênh vào | Interface hoặc class use case nhận command thuần | Tạo interface 1–1 cho cả 50 hàm query đơn giản |
| **Chi phí bảo trì** | Thấp ban đầu, tăng vọt khi nhiều kênh vào | Cao hơn chút ở đầu dự án, phẳng dần về sau | Dev tốn phần lớn thời gian viết mapper chuyển field qua lại |

Cây quyết định nhanh trước khi chọn Hexagonal cho một module:

```text
Nghiệp vụ phức tạp, sống lâu, nhiều kênh?  -> Hexagonal
Aggregate bị Hibernate ép mất bất biến?    -> Tách JPA entity riêng
Màn hình chỉ đọc / báo cáo / tìm kiếm?     -> Port query + projection
CRUD đơn giản hoặc prototype ngắn hạn?     -> Layered đơn giản
Nhiều miền nghiệp vụ, nhiều team làm?      -> Modular monolith +
                                              Hexagonal ở phần lõi
```

## 7. Vận hành production

Ranh giới kiến trúc chỉ thực sự hữu ích cho đội vận hành khi chúng hiển thị rõ trong log, metric và trace lúc chạy:

- **Metric tách theo port và kênh vào:** gắn tag `adapter` và `outcome` cho mỗi outbound adapter (`adapter.call{adapter="momo", outcome="success|declined|error"}`), và tag `channel` cho inbound adapter (`usecase.invocation{usecase="place_order", channel="rest|kafka|csv"}`). Khi p99 đặt hàng vọt lên, nhìn dashboard là biết ngay chậm do Momo, do DB hay chỉ xảy ra ở luồng Kafka.
- **Tracing theo ngôn ngữ nghiệp vụ:** Spring Boot 3 với Micrometer Tracing đã tự tạo span cho HTTP và JDBC; gắn thêm `@Observed(name = "order.place")` trên method use case để đọc trace thấy ngay nghiệp vụ nào đang chạy thay vì chỉ nhìn một rừng câu SQL.
- **Kiểm soát chi phí mapping và SQL:** theo dõi `pg_stat_statements` trên PostgreSQL và đếm số câu query trên mỗi use case trong test adapter để chặn sớm lỗi N+1 do mapper gây ra.
- **Thay thế hạ tầng không rủi ro:** khi đổi cổng thanh toán hoặc nhà cung cấp gửi mail, đặt adapter định tuyến hoặc `@ConditionalOnProperty` ngay tại composition root để chạy song song (canary / feature flag) và rollback tức thời mà không chạm một dòng nào trong core.
- **Chạy ArchUnit trên mọi PR:** không tắt test kiến trúc trong pipeline; nếu đang dùng `FreezingArchRule`, theo dõi số vi phạm bị đóng băng giảm dần theo từng quý.

## 8. Checklist khi Review PR

Trước khi approve một PR trong codebase dùng Hexagonal, rà nhanh 6 điểm sau:

- **Package `domain` có dính import framework không?** Tuyệt đối không thấy `org.springframework.*`, `jakarta.persistence.*`, `com.fasterxml.jackson.*` hay SDK bên ngoài.
- **Outbound port có bị lộ kiểu hạ tầng không?** Tham số và giá trị trả về phải là kiểu domain/value object, không phải `*JpaEntity` hay `*SdkResponse`.
- **Có lời gọi HTTP/RPC bên ngoài nào nằm trong `@Transactional` không?** Nếu có, yêu cầu tách bước gọi mạng ra ngoài transaction để bảo vệ HikariCP pool.
- **Adapter persistence có làm mất `@Version` hoặc gây N+1 không?** Kiểm tra `save()` có cập nhật entity managed hay `new` lại, và `findById()` đã dùng `@EntityGraph`/`JOIN FETCH` chưa.
- **Có luật `if` nghiệp vụ nào bị viết trong Controller hoặc Kafka Consumer không?** Đẩy về domain/use case; adapter chỉ làm nhiệm vụ dịch dữ liệu và phân loại lỗi.
- **API đọc có đang nạp thừa cả aggregate không?** Đề xuất chuyển sang port truy vấn trả về record projection.

## 9. Góc phỏng vấn

:::interview "Hexagonal / Clean Architecture khác layered architecture thế nào? Port inbound và outbound khác nhau ra sao?"
**Trả lời mẫu:**
- **Khác biệt cốt lõi ở chiều phụ thuộc:** Layered truyền thống đi theo chiều dọc `Controller → Service → Repository → DB`, nên nghiệp vụ bị kéo chặt vào JPA và cấu trúc bảng. Hexagonal/Clean đảo ngược theo **dependency rule**: `domain` và `application` (use case) nằm ở trung tâm, không import Spring, JPA hay SDK; mọi công nghệ ở ngoài cắm vào qua **port** và **adapter**.
- **Inbound port (driving)** là giao diện use case để bên ngoài gọi vào (`PlaceOrderUseCase`), do core cài đặt; adapter là REST controller, Kafka consumer, batch job. **Outbound port (driven)** là thứ core cần (`OrderRepository`, `PaymentGateway`), do adapter hạ tầng cài đặt.
- **Giá trị thực tế:** nhiều kênh dùng chung một use case không chép logic; đổi cổng thanh toán chỉ thay adapter; unit test use case khởi tạo bằng `new` với fake in-memory chạy trong mili-giây không cần Spring context.

**Follow-up hay gặp:**
- *"Xử lý mapping Domain ↔ JPA Entity ↔ DTO thế nào để không quá rườm rà?"* → Chỉ tách Domain khỏi JPA Entity cho những aggregate có bất biến phức tạp; toàn bộ màn hình đọc đi qua port query trả thẳng record projection (bỏ qua domain); dùng MapStruct cho các DTO nhiều field ở tầng web.
- *"Có nhất thiết phải tạo interface cho mọi inbound port không?"* → Không bắt buộc. Controller (bên ngoài) gọi thẳng class `PlaceOrderService` (bên trong) vẫn giữ đúng dependency rule; chỉ tạo interface khi muốn hợp đồng rõ cho nhiều kênh hoặc dễ stub ở `@WebMvcTest`.

**Bị trừ điểm:** chỉ vẽ hình lục giác mà không nói được dependency rule; nhầm port với adapter; hoặc khuyên áp dụng Hexagonal cho cả các service CRUD mỏng.
:::

:::interview "Trong Clean Architecture, `@Transactional` và JPA entity nên đặt ở đâu? Làm sao bảo vệ ranh giới kiến trúc trong team?"
**Trả lời mẫu:**
- **`@Transactional` đặt ở tầng application (use case)**, vì use case là đơn vị công việc nguyên tử — không đặt ở controller (giữ connection cả lúc serialize JSON) và không đặt ở repository (quá hẹp). Dùng annotation Spring ở tầng application là đánh đổi thực dụng; tuyệt đối không giữ transaction mở trong lúc gọi HTTP đối tác.
- **JPA Entity thuộc adapter persistence** nếu chọn tách thuần (domain thuần Java, adapter copy trạng thái lên entity managed để giữ `@Version` và nạp sẵn quan hệ bằng `@EntityGraph`). Với phần CRUD đơn giản, chấp nhận dùng chung `@Entity` có chủ đích, nhưng vẫn không bao giờ trả entity ra REST controller.
- **Bảo vệ ranh giới bằng ArchUnit** chạy như JUnit test trong CI (`onionArchitecture()`, chặn `..domain..` phụ thuộc Spring/JPA, chặn vòng phụ thuộc `slices().beFreeOfCycles()`).

**Follow-up hay gặp:**
- *"Codebase cũ đang vi phạm tùm lum, đưa ArchUnit vào thì build đỏ hết, bạn xử lý sao?"* → Bọc các luật bằng `FreezingArchRule.freeze(rule)` để đóng băng các vi phạm hiện hữu; CI sẽ chỉ chặn **vi phạm mới**, rồi team dọn dần danh sách cũ theo từng sprint.
- *"Multi-module Maven/Gradle có thay được ArchUnit không?"* → Multi-module mạnh hơn ở cấp ranh giới giữa các module vì compiler chặn ngay lúc compile, nhưng ArchUnit vẫn cần để kiểm tra kỷ luật bên trong module (đặt tên, vị trí annotation, không có vòng giữa các package con).

**Bị trừ điểm:** đặt `@Transactional` ở controller; để entity JPA rò ra REST API; hoặc nói giữ kiến trúc chỉ bằng "code review bằng mắt".
:::

## Key takeaways

- Dependency rule: mọi phụ thuộc mã nguồn chỉ hướng vào trong; `domain` và `application` không import Spring Web, JPA, Kafka hay SDK đối tác.
- Inbound port là use case để nhiều kênh (REST, Kafka, job) gọi chung; outbound port là interface nghiệp vụ do core sở hữu để adapter hạ tầng cài đặt.
- Đặt `@Transactional` ở use case và không gọi HTTP bên ngoài trong transaction; chỉ tách JPA entity khỏi domain cho aggregate có bất biến phức tạp.
- Màn hình đọc nên đi qua port query trả về record projection thay vì nạp cả aggregate; test use case bằng fake in-memory chạy trong vài mili-giây.
- Khoá ranh giới tự động trong CI bằng ArchUnit (dùng `FreezingArchRule` cho legacy code) và tránh over-engineer Hexagonal cho phần CRUD thuần.
