---
id: art-hexagonal-architecture-spring
slug: hexagonal-architecture-spring
title: "Hexagonal Architecture với Spring Boot: port, adapter và dependency rule"
summary: "Hexagonal và Clean Architecture giữ nghiệp vụ độc lập với web, database, broker: dependency rule, port inbound và outbound, adapter, chỗ đặt @Transactional và entity JPA, test không cần Spring, ArchUnit."
topic: solid-clean
subtopic: "Clean/Hexagonal"
level: advanced
readTimeMin: 27
tags: [hexagonal, clean-architecture, ports-adapters, dip, spring-boot, archunit, testing]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-04, q-solid-clean-05, q-solid-clean-22, q-solid-clean-27]
relatedArticles: [layered-architecture-spring, solid-dip-di-ioc, modular-monolith-spring-modulith, ddd-building-blocks, design-patterns-in-spring]
---

Phần lớn dự án Spring Boot bắt đầu với ba tầng controller, service, repository; vài năm sau, luật nghiệp vụ nằm lẫn trong annotation JPA, DTO của web và lời gọi SDK, và mỗi lần đổi hạ tầng là một lần sửa nghiệp vụ. **Hexagonal Architecture** (Ports and Adapters) và **Clean Architecture** giải cùng một vấn đề: đặt nghiệp vụ ở trung tâm, và để mọi công nghệ (web, database, message broker, API đối tác) cắm vào từ bên ngoài qua giao diện do nghiệp vụ định nghĩa. Phỏng vấn Senior hay hỏi "khác layered thế nào", "`@Transactional` và entity JPA đặt ở đâu"; câu trả lời được đánh giá cao nói được cả **cái giá** và **khi nào không nên dùng**.

## 1. Tổng quan: Hexagonal Architecture là gì và tại sao cần

Mục này trả lời: layered dừng ở đâu, và Hexagonal thay đổi điều gì.

### 1.1 Vấn đề cần giải quyết

Module đặt hàng của **ShopNow** theo layered, viết đúng bài bản. Ba năm sau:

- **Nhiều đầu vào**: ngoài API REST, đơn hàng giờ đến từ consumer Kafka (đơn của sàn đối tác) và một job nhập file CSV. Mỗi đầu vào gọi service hơi khác nhau, và luật kiểm tra bị chép vào consumer và job.
- **Nghiệp vụ dính hạ tầng**: `OrderService` import `JpaRepository`, `KafkaTemplate`, SDK Momo. Unit test của luật giảm giá phải khởi động Spring và PostgreSQL; bộ test mất 11 phút.
- **Đổi hạ tầng là sửa nghiệp vụ**: chuyển từ gửi email trực tiếp sang gửi qua dịch vụ thông báo nội bộ buộc sửa sáu method trong `OrderService`.
- **Entity bị méo**: `Order` (entity JPA) phải có constructor rỗng, setter công khai, collection mutable cho Hibernate; bất biến "đơn đã thanh toán không được thêm dòng" chỉ được kiểm tra ở service, và một job batch đã bỏ qua nó.

### 1.2 Hexagonal Architecture là gì

**Hexagonal Architecture** (Alistair Cockburn, khoảng năm 2005) chia ứng dụng thành **bên trong** (nghiệp vụ: domain và use case) và **bên ngoài** (mọi công nghệ). Bên trong giao tiếp với bên ngoài chỉ qua **port**: interface do bên trong định nghĩa. Bên ngoài cắm vào port qua **adapter**: cài đặt cụ thể cho một công nghệ. Hình lục giác chỉ để vẽ cho dễ, không có ý nghĩa "sáu cạnh".

**Clean Architecture** (Robert C. Martin, 2012) và **Onion Architecture** (Jeffrey Palermo, 2008) là các biến thể cùng tư tưởng, vẽ thành các vòng tròn đồng tâm, với một quy tắc chung: **dependency rule** (phụ thuộc mã nguồn chỉ hướng vào trong).

```text
          Adapter vào (driving)                        Adapter ra (driven)
   REST controller  Kafka consumer  CSV job        JPA repo  Momo client  Mail client
          |              |             |                ^          ^           ^
          v              v             v                |          |           |
     [ Port vào: PlaceOrderUseCase ] -> [ DOMAIN ] -> [ Port ra: OrderRepository, PaymentGateway, Notifier ]
                         bên trong: không import Spring, JPA, Kafka, SDK
```

Hình dung một chiếc máy tính xách tay với các cổng USB-C: bo mạch chủ (nghiệp vụ) định nghĩa chuẩn cổng; chuột, màn hình, ổ cứng (công nghệ) cắm vào qua bộ chuyển phù hợp. Đổi màn hình không cần hàn lại bo mạch. Phép so sánh dừng ở chỗ: trong code, "chuẩn cổng" phải được thiết kế theo nhu cầu của nghiệp vụ, không theo hình dạng của thiết bị đầu tiên cắm vào.

### 1.3 Dùng để làm gì

- Một use case phục vụ nhiều kênh vào (REST, Kafka, job, CLI, test) mà không chép logic.
- Đổi hoặc thêm hạ tầng (cổng thanh toán, database, broker) mà không sửa nghiệp vụ.
- Test nghiệp vụ trong mili-giây với adapter giả, không cần Spring hay container.
- Giữ domain model sạch, không bị ORM ép thành túi dữ liệu.

### 1.4 Vì sao chọn Hexagonal (và khi nào không)

| | Layered | **Hexagonal / Clean** |
|---|---|---|
| Hướng phụ thuộc | Nghiệp vụ → persistence | Hạ tầng → nghiệp vụ (DIP) |
| Đầu vào mới (Kafka, job) | Gọi service, dễ chép logic | Adapter mới gọi cùng port vào |
| Đổi hạ tầng | Sửa service | Thay adapter |
| Test nghiệp vụ | Thường cần database | Adapter giả, mili-giây |
| Chi phí | Thấp | Interface, adapter, mapping |

**Khi nào không nên dùng:**

- CRUD thuần, ít quy tắc: layered gọn hơn và đủ tốt.
- Prototype, đội nhỏ, thời hạn gấp: chấp nhận nợ kỹ thuật có chủ đích.
- Use case chỉ là "đọc database trả JSON": dùng projection trực tiếp, không cần domain.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DIP, DI và IoC](solid-dip-di-ioc), [Kiến trúc nhiều tầng](layered-architecture-spring).

- **Mục 2**: thuật ngữ.
- **Mục 3**: dependency rule và các vòng; port vào, port ra, adapter; một request đi qua hexagon (có sơ đồ động); transaction và entity JPA; nhiều đầu vào; so sánh Hexagonal, Onion, Clean.
- **Mục 4**: cấu trúc module, domain, use case, adapter web, JPA, thanh toán, consumer Kafka, test với adapter trong bộ nhớ, ArchUnit.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: vận hành production.
- **Mục 8**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Dependency rule** | Phụ thuộc mã nguồn chỉ hướng vào trong | Domain không import Spring |
| **Port vào (inbound, driving)** | Interface bên ngoài dùng để gọi vào nghiệp vụ | `PlaceOrderUseCase` |
| **Port ra (outbound, driven)** | Interface nghiệp vụ dùng để gọi ra ngoài | `OrderRepository`, `PaymentGateway` |
| **Adapter vào** | Cài đặt phía gọi: nhận đầu vào từ công nghệ, gọi port vào | REST controller, Kafka consumer |
| **Adapter ra** | Cài đặt port ra bằng công nghệ cụ thể | `JpaOrderRepositoryAdapter` |
| **Use case (application service)** | Điều phối một ca sử dụng: tải dữ liệu, gọi domain, lưu, phát sự kiện | `PlaceOrderService` |
| **Domain model** | Entity, value object, luật nghiệp vụ thuần | `Order`, `Money` |
| **Composition root** | Nơi nối adapter vào port lúc khởi động | Các `@Configuration` |

**Mô hình tư duy:** hỏi về mỗi class: "nếu ngày mai bỏ Spring, đổi PostgreSQL sang MongoDB, thay Kafka bằng RabbitMQ, class này có phải sửa không?". Bên trong: không. Bên ngoài: có, và chỉ những class đó.

## 3. Cơ chế hoạt động

Mục này giải thích quy tắc phụ thuộc, các loại port và adapter, theo một request đi qua hexagon, rồi đi vào hai câu hỏi thực tế nhất: transaction và entity JPA đặt ở đâu, và nhiều đầu vào chia sẻ use case thế nào.

### 3.1 Dependency rule và các vòng

Clean Architecture vẽ bốn vòng, từ trong ra ngoài:

1. **Entities** (domain): luật nghiệp vụ cốt lõi, ít thay đổi nhất. `Order`, `Money`, `DiscountPolicy`.
2. **Use cases** (application): luật của ứng dụng, điều phối entity cho một ca sử dụng. `PlaceOrderService`.
3. **Interface adapters**: chuyển đổi dữ liệu giữa định dạng của use case và định dạng của công nghệ. Controller, presenter, repository adapter.
4. **Frameworks and drivers**: Spring, JPA, Kafka client, database, web server.

Quy tắc duy nhất: **mã nguồn ở vòng trong không được biết tên bất cứ thứ gì ở vòng ngoài** (class, function, biến, kiểu dữ liệu). Khi vòng trong cần gọi ra ngoài (lưu đơn hàng), nó định nghĩa interface (port ra) và vòng ngoài cài đặt, đúng như [DIP](solid-dip-di-ioc).

Dữ liệu đi qua ranh giới cũng tuân theo quy tắc: vòng trong không nhận `HttpServletRequest`, `ConsumerRecord`, hay entity JPA; adapter dịch chúng sang command, domain object, hoặc record đơn giản trước khi gọi vào.

Hexagonal chỉ phân biệt hai vùng (bên trong, bên ngoài) và hai loại port; Clean Architecture tách bên trong thành domain và use case. Trong thực tế với Spring Boot, đa số đội dùng ba lớp: **domain**, **application** (use case và port), **adapter**.

**Hệ quả thực tế:** quy tắc kiểm tra được hoàn toàn bằng công cụ: chỉ cần nhìn `import` của package domain và application (mục 4.7).

### 3.2 Port vào, port ra và adapter

Hai loại port phục vụ hai hướng:

| | Port vào (driving) | Port ra (driven) |
|---|---|---|
| Ai định nghĩa | Bên trong | Bên trong |
| Ai cài đặt | Bên trong (use case) | Bên ngoài (adapter ra) |
| Ai gọi | Bên ngoài (adapter vào) | Bên trong (use case) |
| Ví dụ | `PlaceOrderUseCase.place(command)` | `PaymentGateway.charge(request)` |
| Đặt tên theo | Ca sử dụng (động từ nghiệp vụ) | Nhu cầu của nghiệp vụ, không theo công nghệ |

Port vào có cần là interface không? Lợi ích: adapter vào phụ thuộc vào interface, nên test controller có thể thay use case; và tài liệu hoá rõ các ca sử dụng. Chi phí: một interface cho mỗi use case. Nhiều đội để controller gọi thẳng class use case (không interface) và chỉ dùng interface cho port ra; dependency rule vẫn được giữ vì controller (bên ngoài) phụ thuộc vào trong là hướng hợp lệ.

Port ra **bắt buộc** là interface, vì đó là chỗ duy nhất đảo hướng phụ thuộc. Thiết kế port ra theo **nhu cầu** của nghiệp vụ: `OrderRepository.save(Order)`, `findById(OrderId)`, không phải 30 method kế thừa từ `JpaRepository`; `PaymentGateway.charge(PaymentRequest)`, không phải sao chép SDK.

**Hệ quả thực tế:** port ra nhỏ và theo nhu cầu (ISP) làm adapter giả trong test chỉ vài dòng, và adapter thật dễ thay.

### 3.3 Một request đi qua hexagon

Sơ đồ dưới đây theo request đặt hàng từ REST, qua use case và domain, ra hai port ra. Để ý adapter ở hai đầu, nghiệp vụ ở giữa:

```flow
title: Request đặt hàng đi qua hexagon
actors: OrderController (adapter vào), PlaceOrderService (use case), Order (domain), JpaOrderAdapter (adapter ra)
OrderController (adapter vào) -> PlaceOrderService (use case): place(PlaceOrderCommand) | Adapter dịch JSON sang command của use case; use case không biết HTTP.
PlaceOrderService (use case) -> PlaceOrderService (use case): mở transaction (@Transactional ở tầng application) | Ranh giới transaction do use case quyết định.
PlaceOrderService (use case) -> Order (domain): Order.place(customer, lines, address) | Luật nghiệp vụ: số lượng dương, tổng tiền, trạng thái ban đầu.
Order (domain) --> PlaceOrderService (use case): Order hợp lệ (hoặc exception nghiệp vụ)
PlaceOrderService (use case) -> PlaceOrderService (use case): paymentGateway.charge(...) qua port ra | Port ra là interface của bên trong; adapter Momo nằm ngoài.
PlaceOrderService (use case) -> JpaOrderAdapter (adapter ra): orderRepository.save(order) | Gọi port ra; cài đặt thật là adapter JPA.
JpaOrderAdapter (adapter ra) -> JpaOrderAdapter (adapter ra): Order -> OrderJpaEntity, persist | Chỉ adapter biết JPA.
PlaceOrderService (use case) --> OrderController (adapter vào): OrderId; commit | Adapter dịch kết quả sang 201 Created.
```

Ba điểm cần để ý: (1) không mũi tên nào từ domain đi thẳng ra adapter; domain không gọi gì ra ngoài, use case làm việc đó qua port; (2) chuyển đổi dữ liệu xảy ra ở **hai đầu**, trong adapter; (3) transaction thuộc về use case.

**Hệ quả thực tế:** khi đọc code, mọi chỗ "chạm công nghệ" chỉ nằm ở adapter; review một thay đổi nghiệp vụ không cần hiểu JPA hay Kafka.

### 3.4 `@Transactional` và entity JPA đặt ở đâu

Hai câu hỏi thực tế nhất, có câu trả lời thực dụng:

**Transaction**: đặt ở **use case** (tầng application). Ranh giới transaction là một quyết định của ca sử dụng ("đặt hàng là nguyên tử: đơn và dòng hàng cùng lưu hoặc cùng không"), không của domain và không của adapter. Dùng `@Transactional` của Spring trên class use case là chấp nhận được với đa số đội: nó nằm ở tầng điều phối, không ở domain. Nếu muốn application hoàn toàn không phụ thuộc Spring, có hai cách: khai báo use case làm bean trong `@Configuration` ở tầng ngoài và bọc bằng `TransactionTemplate`; hoặc định nghĩa port `UnitOfWork` do adapter cài bằng Spring. Cái giá là thêm code; lợi ích chỉ đáng khi application được dùng ngoài Spring.

**Entity JPA**: có hai trường phái.

| | Dùng chung (domain object là `@Entity`) | Tách (domain thuần + entity JPA + mapper) |
|---|---|---|
| Code | Ít | Thêm entity JPA và mapper cho mỗi aggregate |
| Domain bị ảnh hưởng | Constructor rỗng, field không `final`, collection mutable, proxy lazy | Không |
| Dependency rule | Domain import `jakarta.persistence` (vi phạm nhẹ) | Giữ trọn |
| Hiệu năng | Dirty checking của Hibernate hoạt động tự nhiên | Mapping mỗi lần lưu; phải xử lý cập nhật cẩn thận |
| Hợp khi | Domain đơn giản, mô hình gần với bảng | Domain phức tạp, bất biến quan trọng, sống lâu |

Đừng tách vì sách bảo thế. Tách khi domain **bị méo** để chiều Hibernate: setter công khai cho mọi field, collection lộ ra ngoài, constructor rỗng làm object có thể ở trạng thái không hợp lệ. ShopNow tách cho `Order` (bất biến phức tạp, sự cố job batch ở mục 1.1) và giữ dùng chung cho các bảng danh mục đơn giản.

**Hệ quả thực tế:** quyết định tách hay không là theo từng aggregate, không phải cho cả hệ thống.

### 3.5 Nhiều đầu vào chia sẻ một use case

Giá trị lớn nhất của port vào lộ ra khi có nhiều kênh. REST, consumer Kafka và job CSV là ba adapter vào khác nhau, cùng gọi `PlaceOrderUseCase`:

1. **REST adapter** dịch JSON và người dùng đã xác thực sang `PlaceOrderCommand`; dịch exception sang mã HTTP.
2. **Kafka adapter** dịch message đơn hàng của sàn đối tác sang cùng command; exception nghiệp vụ thì chuyển message sang hàng đợi lỗi (dead letter topic), exception kỹ thuật thì để thư viện thử lại.
3. **Job adapter** đọc từng dòng CSV, dịch sang command, ghi kết quả từng dòng ra báo cáo.

Luật kiểm tra nằm ở **một** chỗ (domain và use case); mỗi adapter chỉ lo định dạng và cách báo lỗi của kênh mình. Thêm kênh thứ tư (gRPC cho ứng dụng nội bộ) là thêm một adapter.

**Hệ quả thực tế:** khi thấy cùng một kiểm tra nghiệp vụ trong controller và trong consumer, đó là dấu hiệu logic đang rò ra adapter.

### 3.6 Hexagonal, Onion, Clean: giống và khác

| | Hexagonal (Cockburn) | Onion (Palermo) | Clean (Martin) |
|---|---|---|---|
| Hình vẽ | Lục giác, trong và ngoài | Vòng đồng tâm | Vòng đồng tâm |
| Phân lớp bên trong | Không quy định | Domain model, domain services, application services | Entities, use cases |
| Khái niệm nhấn mạnh | Port và adapter, driving và driven | Domain ở tâm | Dependency rule, ranh giới |
| Quy tắc chung | Phụ thuộc hướng vào trong | Như bên trái | Như bên trái |

Ba tên gọi khác nhau về cách vẽ và từ vựng, giống nhau về quy tắc cốt lõi. Trong phỏng vấn, nói rõ quy tắc và cách áp dụng quan trọng hơn phân biệt chi tiết giữa ba tên gọi.

**Hệ quả thực tế:** chọn một bộ từ vựng cho cả đội (ShopNow dùng "domain, application, adapter in/out") và giữ nhất quán trong tên package.

### 3.7 Truy vấn đọc trong Hexagonal: không phải mọi thứ đi qua domain

Use case **ghi** (đặt hàng, huỷ đơn) cần domain để bảo vệ bất biến. Use case **đọc** (danh sách đơn của tôi, báo cáo doanh thu) không thay đổi gì, nên đi qua domain chỉ tốn công: nạp aggregate đầy đủ, ánh xạ sang domain object, rồi lại ánh xạ sang DTO.

Cách làm phổ biến:

1. Định nghĩa **port ra cho truy vấn** ở tầng application, trả về read model (record) thay vì domain object: `OrderQueries.summariesOf(CustomerId, Page)`.
2. Adapter persistence cài port đó bằng projection hoặc SQL tối ưu, không qua entity.
3. Use case đọc (hoặc controller gọi thẳng port truy vấn, nếu đội chấp nhận) không có `@Transactional` ghi, chỉ `readOnly = true`.

Dependency rule vẫn được giữ: application định nghĩa read model và port, adapter cài đặt. Điều được nới là "mọi thứ phải đi qua domain".

**Hệ quả thực tế:** tách đường ghi (qua domain) và đường đọc (qua read model) tránh được phần lớn chi phí mapping của Hexagonal, vốn chủ yếu nằm ở các màn hình đọc.

## 4. Sử dụng trong thực tế

Mục này dựng lại module đặt hàng của ShopNow theo Hexagonal, từ cấu trúc package tới test và luật kiến trúc.

### 4.1 Cấu trúc package

```text
vn.shopnow.order
├── domain/                       thuần Java: không import Spring, JPA, Kafka
│   ├── Order.java                aggregate root, bất biến
│   ├── OrderLine.java, Money.java, OrderId.java, OrderStatus.java
│   └── OrderPlaced.java          domain event (record)
├── application/
│   ├── port/in/PlaceOrderUseCase.java, PlaceOrderCommand.java
│   ├── port/out/OrderRepository.java, PaymentGateway.java, OrderEventsPublisher.java
│   └── PlaceOrderService.java    cài PlaceOrderUseCase, @Transactional
└── adapter/
    ├── in/web/OrderController.java, PlaceOrderRequest.java
    ├── in/kafka/PartnerOrderConsumer.java
    ├── out/persistence/OrderJpaEntity.java, OrderJpaMapper.java, JpaOrderRepositoryAdapter.java
    ├── out/payment/MomoPaymentAdapter.java
    └── out/events/KafkaOrderEventsPublisher.java
```

Ranh giới nằm trong tên package, nên luật ArchUnit (mục 4.7) viết được bằng pattern.

### 4.2 Domain: luật nghiệp vụ không phụ thuộc gì

```java
public final class Order {
    private final OrderId id;
    private final CustomerId customerId;
    private final List<OrderLine> lines;
    private OrderStatus status;

    private Order(OrderId id, CustomerId customerId, List<OrderLine> lines, OrderStatus status) {
        this.id = id; this.customerId = customerId; this.lines = new ArrayList<>(lines); this.status = status;
    }

    public static Order place(CustomerId customerId, List<OrderLine> lines) {
        if (lines.isEmpty()) throw new EmptyOrderException();
        return new Order(OrderId.newId(), customerId, lines, OrderStatus.PLACED);
    }

    public static Order restore(OrderId id, CustomerId c, List<OrderLine> lines, OrderStatus s) {
        return new Order(id, c, lines, s);            // dùng bởi adapter khi nạp từ database
    }

    public void markPaid() {
        if (status != OrderStatus.PLACED) throw new IllegalOrderStateException(id, status, "markPaid");
        status = OrderStatus.PAID;
    }

    public Money total() { return lines.stream().map(OrderLine::subtotal).reduce(Money.ZERO, Money::plus); }
    public List<OrderLine> lines() { return List.copyOf(lines); }   // không lộ danh sách mutable
    public OrderId id() { return id; }
    public OrderStatus status() { return status; }
    public CustomerId customerId() { return customerId; }
}
```

Hai factory method có ý nghĩa khác nhau: `place()` là **tạo mới theo luật** (kiểm tra, trạng thái ban đầu); `restore()` là **khôi phục từ lưu trữ** (dữ liệu đã hợp lệ khi được lưu), dùng riêng cho adapter. Không có setter; mọi thay đổi trạng thái qua method có kiểm tra.

### 4.3 Use case và port

```java
public interface PlaceOrderUseCase { OrderId place(PlaceOrderCommand command); }

public interface OrderRepository {                    // port ra: theo nhu cầu, không kế thừa JpaRepository
    void save(Order order);
    Optional<Order> findById(OrderId id);
}

public interface PaymentGateway { PaymentResult charge(OrderId orderId, Money amount, String idempotencyKey); }
public interface OrderEventsPublisher { void publish(OrderPlaced event); }

@Service
class PlaceOrderService implements PlaceOrderUseCase {
    private final OrderRepository orders;
    private final PaymentGateway payments;
    private final OrderEventsPublisher events;

    PlaceOrderService(OrderRepository orders, PaymentGateway payments, OrderEventsPublisher events) {
        this.orders = orders; this.payments = payments; this.events = events;
    }

    @Override
    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Order order = Order.place(command.customerId(), command.lines());
        PaymentResult paid = payments.charge(order.id(), order.total(), "order-" + order.id());
        if (!(paid instanceof PaymentResult.Success)) throw new PaymentDeclinedException(order.id());
        order.markPaid();
        orders.save(order);
        events.publish(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order.id();
    }
}
```

Điểm quyết định: gọi cổng thanh toán **trong** transaction database là đơn giản hoá cho ví dụ (rút gọn); trong ShopNow thật, thanh toán được tách thành bước riêng để không giữ connection database trong lúc chờ API ngoài (xem bài [`@Transactional`](spring-transactional)). Port `OrderEventsPublisher` được adapter cài bằng outbox để sự kiện không bị mất khi commit thành công mà gửi Kafka thất bại.

### 4.4 Adapter ra: JPA với mapper

Entity JPA chỉ là hình dạng lưu trữ, nằm trong package adapter:

```java
@Entity @Table(name = "orders")
class OrderJpaEntity {
    @Id UUID id;
    UUID customerId;
    @Enumerated(EnumType.STRING) OrderStatus status;
    @Version long version;
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    List<OrderLineJpaEntity> lines = new ArrayList<>();
    protected OrderJpaEntity() {}                     // Hibernate cần; không ảnh hưởng domain
}

@Component
class JpaOrderRepositoryAdapter implements OrderRepository {
    private final SpringDataOrderJpaRepository jpa;   // interface Spring Data, nội bộ của adapter
    private final OrderJpaMapper mapper;

    JpaOrderRepositoryAdapter(SpringDataOrderJpaRepository jpa, OrderJpaMapper mapper) {
        this.jpa = jpa; this.mapper = mapper;
    }

    @Override public void save(Order order) {
        OrderJpaEntity entity = jpa.findById(order.id().value())
            .orElseGet(() -> mapper.newEntity(order));
        mapper.copyState(order, entity);              // cập nhật entity đang được quản lý: dirty checking vẫn chạy
        jpa.save(entity);
    }

    @Override public Optional<Order> findById(OrderId id) {
        return jpa.findWithLinesById(id.value()).map(mapper::toDomain);   // @EntityGraph nạp sẵn lines
    }
}
```

Hai điểm quyết định:

- **`copyState` lên entity đang được quản lý** thay vì tạo entity mới mỗi lần: giữ `@Version` cho optimistic locking và để Hibernate chỉ sinh câu `UPDATE` cho cột thay đổi. Tạo entity mới rồi `save()` sẽ thành `merge` với chi phí và rủi ro mất `version`.
- **`findWithLinesById` dùng `@EntityGraph`** để nạp dòng hàng trong một truy vấn: mapper chạm vào mọi quan hệ, nên quan hệ lazy chưa nạp sẽ thành N+1 hoặc `LazyInitializationException`.

### 4.5 Adapter vào: REST và Kafka gọi cùng use case

```java
@RestController @RequestMapping("/api/orders")
class OrderController {
    private final PlaceOrderUseCase placeOrder;
    OrderController(PlaceOrderUseCase placeOrder) { this.placeOrder = placeOrder; }

    @PostMapping
    ResponseEntity<Map<String, String>> place(@Valid @RequestBody PlaceOrderRequest req, @AuthenticationPrincipal ShopUser user) {
        OrderId id = placeOrder.place(req.toCommand(user.customerId()));
        return ResponseEntity.created(URI.create("/api/orders/" + id.value())).body(Map.of("id", id.value().toString()));
    }
}

@Component
class PartnerOrderConsumer {
    private final PlaceOrderUseCase placeOrder;
    PartnerOrderConsumer(PlaceOrderUseCase placeOrder) { this.placeOrder = placeOrder; }

    @KafkaListener(topics = "partner.orders", groupId = "order-service")
    void on(PartnerOrderMessage message) {
        try {
            placeOrder.place(message.toCommand());
        } catch (EmptyOrderException | PaymentDeclinedException e) {
            throw new NonRetryableBusinessException(e);   // cấu hình error handler: không thử lại, đưa vào DLT
        }
    }
}
```

Điểm quyết định: consumer phân biệt lỗi nghiệp vụ (không thử lại vì thử lại cũng sai) với lỗi kỹ thuật (để `DefaultErrorHandler` của Spring Kafka thử lại theo backoff). Phân biệt này là việc của adapter, vì chỉ adapter biết ngữ nghĩa thử lại của kênh.

### 4.6 Test use case với adapter trong bộ nhớ

Phần thưởng lớn nhất: test luật đặt hàng không cần Spring, không cần database.

```flow
title: Test use case: adapter giả cắm vào port ra
actors: PlaceOrderServiceTest, PlaceOrderService, FakePaymentGateway, InMemoryOrderRepository
PlaceOrderServiceTest -> FakePaymentGateway: declineNext() | Chuẩn bị tình huống: thẻ bị từ chối.
PlaceOrderServiceTest -> PlaceOrderService: place(command) | Use case thật, không Spring, không proxy.
PlaceOrderService -> FakePaymentGateway: charge(...)
FakePaymentGateway --> PlaceOrderService: Declined
PlaceOrderService -x PlaceOrderServiceTest: PaymentDeclinedException
PlaceOrderServiceTest -> InMemoryOrderRepository: all() | Khẳng định không có đơn nào được lưu.
InMemoryOrderRepository --> PlaceOrderServiceTest: rỗng | Cả bài test chạy trong vài mili-giây.
```

```java
class PlaceOrderServiceTest {
    InMemoryOrderRepository orders = new InMemoryOrderRepository();
    FakePaymentGateway payments = new FakePaymentGateway();
    RecordingEventsPublisher events = new RecordingEventsPublisher();
    PlaceOrderService service = new PlaceOrderService(orders, payments, events);

    @Test
    void declinedPaymentSavesNothingAndPublishesNothing() {
        payments.declineNext();
        assertThatThrownBy(() -> service.place(aCommandWithTwoLines())).isInstanceOf(PaymentDeclinedException.class);
        assertThat(orders.all()).isEmpty();
        assertThat(events.published()).isEmpty();
    }
}
```

`@Transactional` không có tác dụng ở đây (không có proxy Spring), và đó là điều đúng: test này kiểm tra **luật nghiệp vụ**, còn transaction được kiểm tra ở test tích hợp của adapter JPA. Adapter giả phải qua cùng contract test với adapter thật (xem [LSP và ISP](solid-lsp-isp)), để bản giả không "dễ dãi" hơn bản thật.

Một quy ước giúp adapter giả không lệch khỏi bản thật: đặt chúng trong source set test dùng chung (`src/testFixtures` với plugin `java-test-fixtures` của Gradle, hoặc một module `test-support`), để mọi module dùng cùng một bản giả và cùng một contract test, thay vì mỗi nơi tự viết một bản giả "đủ dùng".

Phân tầng test của ShopNow sau khi chuyển: test domain và use case (khoảng 600 test, 4 giây), test adapter JPA với Testcontainers và adapter thanh toán với WireMock (khoảng 80 test, 90 giây), vài `@SpringBootTest` đầu cuối. Bộ test 11 phút còn khoảng 2 phút (số liệu minh hoạ).

### 4.7 Giữ kiến trúc bằng ArchUnit

ArchUnit có sẵn mô tả kiến trúc dạng vòng:

```java
@AnalyzeClasses(packages = "vn.shopnow.order")
class HexagonalArchitectureTest {
    @ArchTest
    static final ArchRule onion = Architectures.onionArchitecture()
        .domainModels("..domain..")
        .applicationServices("..application..")
        .adapter("web", "..adapter.in.web..")
        .adapter("kafka", "..adapter.in.kafka..")
        .adapter("persistence", "..adapter.out.persistence..")
        .adapter("payment", "..adapter.out.payment..");

    @ArchTest
    static final ArchRule domainIsFrameworkFree = noClasses().that().resideInAPackage("..domain..")
        .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..", "org.apache.kafka..");
}
```

`onionArchitecture()` kiểm tra domain không phụ thuộc application và adapter, application không phụ thuộc adapter, và **các adapter không phụ thuộc nhau** (adapter web không gọi thẳng adapter persistence). Cách kiểm chứng: thêm tạm một `import` từ controller sang `JpaOrderRepositoryAdapter` và chạy test; build đỏ với đường phụ thuộc vi phạm.

### 4.8 Composition root: nối và chọn adapter

Vì port ra là interface, việc chọn adapter nào được nối vào là quyết định của composition root, không của nghiệp vụ. ShopNow dùng một lớp cấu hình ở tầng ngoài cùng cho các lựa chọn phụ thuộc môi trường:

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
        return new AlwaysApprovePaymentGateway();          // môi trường demo cho đội bán hàng
    }

    @Bean
    OrderEventsPublisher orderEventsPublisher(OutboxRepository outbox, ObjectMapper json) {
        return new OutboxOrderEventsPublisher(outbox, json); // ghi outbox cùng transaction, relay gửi Kafka sau
    }
}
```

Ba điểm quyết định:

- **Decorator đo metric bọc adapter ở composition root** (`MeteredPaymentGateway`): adapter Momo không phải tự viết code đo, và nghiệp vụ không biết có lớp bọc.
- **Adapter "sandbox" cho môi trường demo** chỉ là một cài đặt khác của cùng port; không có `if (env == demo)` nào trong use case.
- **Publisher sự kiện dùng outbox**: port `OrderEventsPublisher` hứa "sự kiện được gửi nếu transaction commit"; adapter thực hiện lời hứa đó bằng cách ghi bảng outbox trong cùng transaction thay vì gửi Kafka trực tiếp.

Cách kiểm chứng: test khởi động context với `shopnow.payment.provider=sandbox` khẳng định bean `PaymentGateway` là `AlwaysApprovePaymentGateway`; test mặc định khẳng định là `MeteredPaymentGateway`. Thiếu hoặc trùng bean cho một port làm ứng dụng không khởi động được, nên lỗi cấu hình lộ ra ngay khi deploy thay vì khi có đơn đầu tiên.

**Biến thể khi điều kiện khác đi:** codebase nhiều module build thì đặt domain và application trong module không phụ thuộc Spring Boot, adapter và composition root trong module ứng dụng; build tool chặn phụ thuộc ngược ở mức module, chắc chắn hơn luật ArchUnit, và module nghiệp vụ biên dịch nhanh vì không kéo theo framework.

## 5. Bẫy thường gặp và sự cố

### 5.1 Port ra sao chép công nghệ

- **Triệu chứng:** `OrderRepository extends JpaRepository<OrderJpaEntity, UUID>` nằm trong `application.port.out`.
- **Nguyên nhân:** gọi interface Spring Data là "port".
- **Cách phát hiện:** package application import `org.springframework.data`.
- **Cách sửa:** port ra là interface riêng với method theo nhu cầu; Spring Data là chi tiết bên trong adapter.

### 5.2 Mapping phá optimistic locking hoặc sinh N+1

- **Triệu chứng:** cập nhật đồng thời ghi đè nhau dù có `@Version`; hoặc lưu một đơn sinh hàng chục câu SQL.
- **Nguyên nhân:** mapper tạo entity mới mỗi lần lưu (mất `version`), hoặc chạm quan hệ lazy chưa nạp.
- **Cách sửa:** cập nhật entity đang được quản lý; nạp đủ quan hệ bằng `@EntityGraph`; test adapter đếm số câu SQL.

### 5.3 Logic rò ra adapter

- **Triệu chứng:** controller kiểm tra "đơn trên 50 triệu cần duyệt", consumer Kafka không kiểm tra.
- **Nguyên nhân:** viết luật ở chỗ tiện nhất lúc đó.
- **Cách sửa:** luật về domain hoặc use case; adapter chỉ dịch định dạng và báo lỗi.

:::pitfall Hexagonal cho ứng dụng CRUD
Bảng danh mục chỉ có thêm, sửa, xoá, đọc mà đi qua port vào, use case, domain object, port ra, adapter, entity, mapper là năm lớp gián tiếp cho không chút nghiệp vụ nào. Áp Hexagonal cho phần có nghiệp vụ; phần CRUD có thể là layered đơn giản trong cùng ứng dụng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Chi phí | Lợi ích |
|---|---|
| Interface cho mỗi port ra, có thể cho port vào | Đổi hạ tầng không sửa nghiệp vụ |
| Mapper domain ↔ entity (nếu tách) | Domain giữ bất biến, không bị ORM ép |
| Nhiều package, nhiều class | Test nghiệp vụ trong mili-giây |
| Đội cần hiểu và giữ quy tắc | Nhiều kênh vào dùng chung một use case |

```text
Nghiệp vụ phức tạp, sống lâu, nhiều kênh vào/ra?            -> Hexagonal
Domain bị ORM ép (setter, constructor rỗng, bất biến yếu)?   -> tách entity JPA cho aggregate đó
CRUD thuần?                                                  -> layered
Ứng dụng có cả hai loại phần?                                -> Hexagonal cho phần nghiệp vụ, layered cho CRUD
Nhiều miền nghiệp vụ, nhiều đội?                             -> modular monolith, Hexagonal bên trong module
```

## 7. Vận hành production

Kiến trúc tốt làm vận hành dễ hơn chỉ khi ranh giới của nó thấy được lúc chạy.

- **Metric theo port và adapter**: mỗi adapter ra ghi thời gian và kết quả gọi (`adapter.call{adapter="momo", outcome="success|declined|error"}`); mỗi adapter vào ghi thời gian xử lý theo kênh (`usecase.invocation{usecase="place_order", channel="rest|kafka|csv"}`). Khi luồng đặt hàng chậm, biết ngay chậm ở hạ tầng nào.
- **Tracing**: với Micrometer Tracing (Spring Boot 3), mỗi lời gọi HTTP và JDBC đã có span; thêm span cho use case (`@Observed` trên method use case) để trace đọc được theo ngôn ngữ nghiệp vụ, không chỉ theo SQL.
- **Chi phí mapping**: theo dõi số câu SQL trên mỗi use case (datasource-proxy trong test, `pg_stat_statements` trên database). Mapper chạm quan hệ lazy là nguồn N+1 hay gặp nhất của kiến trúc này.
- **Thay adapter an toàn**: khi chuyển cổng thanh toán hay hệ thống gửi thông báo, chạy adapter mới song song sau một feature flag ở composition root (ví dụ `@ConditionalOnProperty` hoặc một adapter định tuyến), so kết quả, rồi chuyển dần. Nghiệp vụ không biết có hai adapter.
- **Kiểm tra kiến trúc liên tục**: luật ArchUnit chạy trong mỗi build; số vi phạm bị "freeze" (nếu có) được theo dõi và giảm dần.
- **Checklist khi thêm kênh vào**: adapter mới gọi port vào có sẵn; ánh xạ lỗi nghiệp vụ và kỹ thuật theo ngữ nghĩa của kênh; metric `channel` mới; không thêm luật nghiệp vụ vào adapter.

## 8. Góc phỏng vấn

:::interview "Hexagonal / Clean Architecture khác layered architecture thế nào? Khi nào đáng áp dụng?"
Layered: service phụ thuộc repository và thường cả kiểu của persistence, nên nghiệp vụ phụ thuộc hạ tầng. Hexagonal: bên trong định nghĩa port (interface), bên ngoài cài adapter; phụ thuộc mã nguồn hướng vào trong (DIP). Kết quả: nhiều kênh vào dùng chung use case, đổi hạ tầng không sửa nghiệp vụ, test nghiệp vụ không cần database. Đáng áp dụng khi nghiệp vụ phức tạp, sống lâu, nhiều kênh vào ra; không đáng cho CRUD hay prototype. Bị trừ điểm: chỉ vẽ lục giác mà không nói dependency rule và cái giá.
:::

:::interview "Trong Clean Architecture, @Transactional và JPA entity nên đặt ở đâu?"
`@Transactional` ở use case (tầng application): ranh giới transaction là quyết định của ca sử dụng; dùng annotation Spring ở đây là thực dụng, muốn thuần thì dùng `TransactionTemplate` hoặc port `UnitOfWork`. Entity JPA: ở adapter persistence nếu tách domain khỏi ORM (domain thuần, mapper cập nhật entity đang được quản lý để giữ `@Version`, nạp đủ quan hệ); dùng chung domain và entity khi domain đơn giản. Quyết định theo từng aggregate. Bị trừ điểm: đặt transaction ở controller hoặc trả entity ra adapter vào.
:::

## Key takeaways

- Dependency rule: phụ thuộc mã nguồn chỉ hướng vào trong; domain và use case không biết Spring, JPA, Kafka hay SDK.
- Port vào là ca sử dụng, port ra là nhu cầu của nghiệp vụ; adapter ở hai đầu dịch dữ liệu và lỗi theo công nghệ của mình.
- @Transactional đặt ở use case; tách entity JPA khỏi domain khi domain bị ORM ép, mapper giữ @Version và tránh N+1.
- Nhiều kênh vào dùng chung một use case; luật nghiệp vụ không được rò ra adapter.
- Giữ kiến trúc bằng ArchUnit; không áp Hexagonal cho phần CRUD thuần.
