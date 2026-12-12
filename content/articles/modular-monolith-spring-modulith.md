---
id: art-modular-monolith-spring-modulith
slug: modular-monolith-spring-modulith
title: "Modular monolith với Spring Modulith: chia module theo nghiệp vụ"
summary: "Thiết kế modular monolith chuẩn production với Spring Modulith: tách module theo khả năng nghiệp vụ, khoá ranh giới bằng verify(), giao tiếp bằng API và Event Publication Registry, tách schema và test theo module."
topic: solid-clean
subtopic: "Kiến trúc"
level: advanced
readTimeMin: 26
tags: [modular-monolith, spring-modulith, architecture, events, microservices, bounded-context]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-23, q-solid-clean-24]
relatedArticles: [hexagonal-architecture-spring, layered-architecture-spring, ddd-strategic-design, ddd-aggregates-domain-events]
---

Khi ứng dụng monolith phình lên vài trăm nghìn dòng với bốn năm đội cùng làm chung, nỗi đau không còn là "tách controller với service thế nào", mà là **service gọi chéo vòng tròn, vá bằng `@Lazy`, và đội này sửa bảng làm gãy tính năng đội kia**. Phản xạ phổ biến là nhảy ngay sang microservices — rồi mất cả năm gánh chi phí mạng, distributed transaction và CI/CD trong khi chưa chắc ranh giới đã cắt đúng. **Modular monolith** cùng **Spring Modulith** cho bạn đường giữa thực dụng: vẫn deploy một đơn vị duy nhất, nhưng chia dọc theo nghiệp vụ, khoá ranh giới tự động trong CI và bảo đảm sự kiện liên module không mất như một transactional outbox dựng sẵn.

*(Đã quen khái niệm modular monolith? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem `ApplicationModules.verify()`, Event Publication Registry, `@ApplicationModuleTest` và tách schema PostgreSQL.)*

## 1. Bài toán thực tế và bản chất của Modular Monolith

### 1.1 Nỗi đau trong monolith layered 4 năm tuổi

Codebase **ShopNow** sau bốn năm được tổ chức theo tầng kỹ thuật: `controller/` (140 class), `service/` (210 class), `repository/` (95 class). Bốn đội (đặt hàng, kho, thanh toán, CSKH) cùng đẩy PR vào một repo và sớm rơi vào vòng xoáy phụ thuộc chéo:

```java
// TRƯỚC KHI CHIA MODULE: gọi vòng tròn, vá bằng @Lazy và chạm thẳng bảng của đội khác
@Service
public class OrderService {
    private final InventoryService inventory; // order -> inventory
    private final PaymentService payment;

    public OrderService(@Lazy InventoryService inventory, PaymentService payment) {
        this.inventory = inventory;
        this.payment = payment;
    }
}

@Service
public class InventoryService {
    private final OrderService orders; // inventory -> order: vòng phụ thuộc!
}

@Service
public class SupportTicketService {
    private final OrderRepository orderRepo; // CSKH chọc thẳng repository của đội đặt hàng!

    public void forceCancel(UUID orderId) {
        orderRepo.updateStatusRaw(orderId, "CANCELLED"); // bỏ qua hoàn tiền & nhả tồn kho
    }
}
```

Hệ quả là mỗi sprint đều có sự cố không ai lường trước:

- **Vòng phụ thuộc bị che bằng `@Lazy`:** `OrderService` gọi `InventoryService`, `InventoryService` lại gọi ngược `OrderService` kiểm tra đơn đang chờ; `PaymentService` gọi cả hai.
- **Không ai thực sự sở hữu dữ liệu:** đội CSKH gọi thẳng `orderRepo.updateStatusRaw(...)`, bỏ qua luật huỷ đơn và làm lệch tồn kho.
- **Sửa một chỗ, test đỏ cả hệ thống:** sửa luật tồn kho trên entity `Product` dùng chung làm đỏ hàng loạt test của đội thanh toán.
- **Bế tắc khi muốn tách microservices:** ban lãnh đạo đề xuất tách sang microservices, nhưng đội ước tính mất **18 tháng** (số liệu minh hoạ) và thừa nhận chưa biết ranh giới cắt ở đâu cho sạch.

### 1.2 Bản chất, 3 quy tắc module và mô hình tư duy

**Modular monolith** là ứng dụng vẫn triển khai thành **một đơn vị duy nhất** (một file JAR, một tiến trình, một pipeline), nhưng bên trong mã nguồn được cắt dọc thành các **module theo khả năng nghiệp vụ** (`order`, `inventory`, `payment`, `notification`). Các khái niệm này khớp trực tiếp với **bounded context** trong [DDD strategic design](ddd-strategic-design).

```text
Layered monolith (cắt ngang)      Modular monolith (cắt dọc)
----------------------------      --------------------------
controller/ Order Inv Pay         order/     inventory/  payment/
service/    Order Inv Pay           API gốc    API gốc     API gốc
repository/ Order Inv Pay           internal/  internal/   internal/
-> Cùng tầng gọi chéo tự do       -> Chỉ qua API/event, cấm vòng
```

Một module chỉ thực sự tách biệt khi giữ trọn **ba quy tắc cốt lõi**:

1. **Chỉ truy cập API công khai:** `order` chỉ được dùng `InventoryApi` và các `record` ở package công khai của `inventory`; tuyệt đối cấm import `StockRepository` hay `StockEntity` bên trong `internal/`.
2. **Không có vòng phụ thuộc:** nếu `order` phụ thuộc `inventory`, thì `inventory` không được gọi ngược `order` (kể cả gián tiếp qua module thứ ba). Chiều ngược lại phải đi qua **sự kiện** (`inventory` nghe `OrderCancelled`).
3. **Dữ liệu thuộc sở hữu module:** bảng `stock` chỉ do `inventory` đọc/ghi. Module khác cần thông tin thì gọi API hoặc tự duy trì bản sao cục bộ (read model) cập nhật qua sự kiện — **không JOIN chéo bảng** giữa hai module.

**Mô hình tư duy:** hãy đối xử với mỗi module **như thể nó là một microservice độc lập** (API hẹp, dữ liệu riêng, không gọi vòng), nhưng vẫn tận hưởng lợi thế của một tiến trình duy nhất (gọi hàm trực tiếp không tốn độ trễ mạng, một database, đổi ranh giới chỉ là refactor package).

Với vài kiểu giá trị thật sự phổ quát như `Money`, `CustomerId`, `Sku`, bạn có thể đặt vào một module `shared` rất nhỏ: chỉ chứa value object ổn định, **không phụ thuộc bất kỳ module nghiệp vụ nào**, và tuyệt đối không nhét service hay entity vào đó (nếu `shared` chứa `Product` hay `PricingService`, layered monolith đã quay lại qua cửa sau). Trong Spring Modulith, có thể đánh dấu `@ApplicationModule(type = ApplicationModule.Type.OPEN)` cho `shared` nếu cần mở cả các package con.

## 2. Cấu trúc module và kiểm tra ranh giới tự động với Spring Modulith

Nếu ranh giới module chỉ nằm trên tài liệu wiki, nó sẽ vỡ trong vòng hai tuần khi deadline tới. **Spring Modulith** (dự án chính thức của Spring, phiên bản 1.x cho Spring Boot 3) tận dụng **quy ước package** kết hợp **ArchUnit** bên dưới để biến ranh giới module thành bài test tự động trên CI.

### 2.1 Quy ước package và công bố API công khai

Quy ước của Spring Modulith cực kỳ đơn giản:

- Mỗi **package con trực tiếp** của package chứa class `@SpringBootApplication` là một **application module** (`vn.shopnow.order`, `vn.shopnow.inventory`, `vn.shopnow.payment`).
- Các class/interface/record nằm **ngay ở package gốc của module** là **API công khai** mà module khác được phép import.
- Mọi **package con bên dưới** (`order.internal`, `inventory.persistence`) mặc định là **nội bộ** — module khác import vào sẽ làm build đỏ.
- Nếu muốn mở thêm một package con có chủ đích (ví dụ `order.events` chứa các record sự kiện), gắn `@NamedInterface("events")` trong `package-info.java` của package con đó.

```text
vn.shopnow
├── ShopNowApplication.java
├── order/                  module đặt hàng
│   ├── package-info.java   @ApplicationModule(allowedDependencies)
│   ├── OrderApi.java       API công khai
│   ├── OrderPlaced.java    sự kiện công khai (record)
│   └── internal/           nội bộ: controller, service, entity, repo
├── inventory/              module kho
│   ├── InventoryApi.java, Reservation.java, ReservationLine.java
│   └── internal/           StockEntity, StockRepository, ...
├── notification/           chỉ nghe sự kiện, không lộ API
│   └── internal/
└── shared/                 chỉ kiểu giá trị ổn định: Money, Sku
```

API công khai của `inventory` giữ thật hẹp, chỉ trả `record` bất biến chứ không bao giờ lộ `StockEntity`:

```java
package vn.shopnow.inventory;

public interface InventoryApi {
    Reservation reserve(OrderRef order, List<ReservationLine> lines);
    void release(ReservationId id);
    int available(Sku sku);
}

public record ReservationLine(Sku sku, int quantity) {}
public record Reservation(ReservationId id, Instant expiresAt) {}
```

Để siết chặt thêm chiều phụ thuộc giữa các module, khai báo `allowedDependencies` ngay trong `vn/shopnow/order/package-info.java`:

```java
@ApplicationModule(allowedDependencies = {"inventory", "payment", "shared"})
package vn.shopnow.order;

import org.springframework.modulith.ApplicationModule;
```

Từ thời điểm này, nếu `order` phát sinh phụ thuộc vào bất kỳ module nào ngoài danh sách trên (chẳng hạn `shipping`), build sẽ đỏ ngay lập tức — ép mọi phụ thuộc mới phải được thảo luận rõ khi review PR.

### 2.2 Chặn vi phạm ranh giới ngay trong CI bằng `verify()`

Sơ đồ sau cho thấy vòng đời một PR vi phạm ranh giới bị chặn tự động trước khi đến tay reviewer:

```flow
title: PR truy cập nội bộ module khác bị Spring Modulith chặn trên CI
actors: Dev, CI Pipeline, ModularityTest, Reviewer
Dev -> CI Pipeline: mở PR: báo cáo huỷ đơn import StockRepository | Muốn lấy nhanh tồn kho từ package inventory.internal.
CI Pipeline -> ModularityTest: chạy ApplicationModules.verify()
ModularityTest -x CI Pipeline: FAIL: order -> inventory.internal.StockRepository | Vi phạm truy cập kiểu nội bộ.
CI Pipeline --> Dev: build đỏ kèm chuỗi phụ thuộc vi phạm
Dev -> Dev: đổi sang gọi InventoryApi.available(sku) | Dùng API công khai của module inventory.
Dev -> CI Pipeline: push commit mới
CI Pipeline -> ModularityTest: chạy lại verify()
ModularityTest --> CI Pipeline: PASS
CI Pipeline --> Reviewer: PR xanh, sẵn sàng review | Reviewer tập trung vào nghiệp vụ, máy đã lo ranh giới.
```

Chỉ cần đúng một class JUnit test trong project là đủ kích hoạt toàn bộ cơ chế kiểm tra và tự sinh sơ đồ kiến trúc C4/PlantUML (vào `target/spring-modulith-docs`):

```java
class ModularityTest {
    static final ApplicationModules modules = ApplicationModules.of(ShopNowApplication.class);

    @Test
    void verifiesModularStructure() {
        modules.verify(); // fail nếu có vòng phụ thuộc, chạm internal/, hoặc ngoài allowedDependencies
    }

    @Test
    void writesDocumentation() {
        new Documenter(modules)
            .writeModulesAsPlantUml()
            .writeIndividualModulesAsPlantUml();
    }
}
```

## 3. Giao tiếp giữa module: API đồng bộ hay Event Publication Registry

Tách package sạch xong, câu hỏi thực tế nhất là: *`order` nói chuyện với `inventory` và `notification` thế nào để vừa giữ được nhất quán, vừa không tạo vòng phụ thuộc và không bị mất sự kiện khi server restart?*

### 3.1 Chọn gọi API đồng bộ hay phát sự kiện

| Tiêu chí | Gọi API đồng bộ (`InventoryApi`) | Phát sự kiện (`OrderPlaced`) |
|---|---|---|
| Khi nào dùng | Cần **kết quả ngay** để quyết định (còn hàng không, giá bao nhiêu) | Thông báo **điều đã xảy ra**, bên phát không quan tâm ai xử lý |
| Chiều phụ thuộc | Bên gọi phụ thuộc bên được gọi | Bên nghe phụ thuộc sự kiện của bên phát |
| Nhất quán | Có thể chung transaction nếu cùng DB | Nhất quán cuối cùng (eventual consistency) |
| Khi có lỗi | Lỗi ném thẳng về bên gọi | Bên phát vẫn thành công; bên nghe retry độc lập |
| Ví dụ ShopNow | `order` gọi `inventory.reserve(...)` | `order` phát `OrderPlaced`; `notification`, `loyalty` nghe |

**Quy tắc thực chiến:** gọi API đồng bộ theo đúng chiều phụ thuộc đã chốt cho các thao tác cần kết quả tức thời; dùng sự kiện cho mọi phản ứng phụ và mọi tương tác đi ngược chiều phụ thuộc (ví dụ `inventory` nghe `OrderCancelled` để nhả hàng, thay vì `order` gọi lại hay `inventory` gọi ngược `order`).

### 3.2 Vì sao event trong RAM mất dữ liệu và cơ chế Event Publication Registry

Nếu bạn chỉ dùng `ApplicationEventPublisher` mặc định của Spring với `@TransactionalEventListener(AFTER_COMMIT)` và `@Async`, sự kiện chỉ sống trong bộ nhớ JVM. Ngay sau khi transaction `orders` commit xong, nếu listener gặp lỗi DB tạm thời hoặc pod bị Kubernetes kill để deploy bản mới, **sự kiện biến mất vĩnh viễn** — khách đã đặt đơn nhưng không bao giờ được cộng điểm hay gửi email.

**Event Publication Registry** của Spring Modulith (kích hoạt khi thêm `spring-modulith-starter-jpa` hoặc `spring-modulith-starter-jdbc`) giải quyết triệt để vấn đề này như một **transactional outbox dựng sẵn**:

```flow
title: Event Publication Registry bảo đảm không mất sự kiện giữa module
actors: Module order, Registry (event_publication), Module loyalty (listener), Database
Module order -> Database: INSERT orders (trong transaction) | Thay đổi nghiệp vụ của order.
Module order -> Registry (event_publication): publishEvent(OrderPlaced) -> INSERT bản ghi | Ghi trong CÙNG transaction với orders.
Module order -> Database: COMMIT | Cả đơn hàng và bản ghi sự kiện cùng commit.
Registry (event_publication) -> Module loyalty (listener): kích hoạt sau commit (async, tx mới) | Qua @ApplicationModuleListener.
Module loyalty (listener) -x Registry (event_publication): lỗi kết nối DB tạm thời | Bản ghi giữ nguyên completion_date = NULL.
Registry (event_publication) -> Module loyalty (listener): phát lại sự kiện chưa hoàn tất | Qua IncompleteEventPublications hoặc khi restart.
Module loyalty (listener) --> Registry (event_publication): xử lý xong -> cập nhật completion_date | Listener phải idempotent vì có thể chạy >= 1 lần.
```

Điểm gọn nhất của Spring Modulith là annotation **`@ApplicationModuleListener`**: nó gộp sẵn ba thứ dev Spring hay cấu hình thiếu là `@Async`, `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` và `@Transactional(propagation = Propagation.REQUIRES_NEW)`.

Cài đặt thực tế ở phía phát (`order`) và phía nghe (`loyalty` / `notification`):

```java
// Module order: gọi đồng bộ giữ hàng, rồi phát sự kiện trong cùng transaction
@Service
class PlaceOrderService implements OrderApi {
    private final OrderRepository orders;
    private final InventoryApi inventory;
    private final ApplicationEventPublisher events;

    PlaceOrderService(OrderRepository orders, InventoryApi inventory,
                      ApplicationEventPublisher events) {
        this.orders = orders;
        this.inventory = inventory;
        this.events = events;
    }

    @Override
    @Transactional
    public OrderId place(PlaceOrderCommand command) {
        Reservation res = inventory.reserve(OrderRef.of(command.id()), command.reservationLines());
        Order order = Order.place(command, res.id());
        orders.save(order);
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order.id();
    }
}
```

```java
// Module loyalty: listener chạy async trong tx riêng và bắt buộc phải idempotent
@Component
class LoyaltyListener {
    private final LoyaltyPoints points;

    LoyaltyListener(LoyaltyPoints points) {
        this.points = points;
    }

    @ApplicationModuleListener
    void on(OrderPlaced event) {
        if (points.alreadyAwarded(event.orderId())) {
            return; // chặn cộng điểm trùng khi registry phát lại sự kiện
        }
        points.award(event.customerId(), event.orderId(), event.total());
    }
}
```

Để sự kiện chưa hoàn tất tự động được phát lại khi pod khởi động lại hoặc định kỳ sau một ngưỡng thời gian (tránh chạy trùng với sự kiện đang xử lý bình thường), bật cấu hình YAML và thêm job resubmitter gọn nhẹ:

```yaml
spring:
  modulith:
    events:
      republish-outstanding-events-on-restart: true
      completion-mode: UPDATE # hoặc DELETE / ARCHIVE tuỳ nhu cầu audit
```

```java
@Component
class OutstandingEventsResubmitter {
    private final IncompleteEventPublications incomplete;

    OutstandingEventsResubmitter(IncompleteEventPublications incomplete) {
        this.incomplete = incomplete;
    }

    @Scheduled(fixedDelay = 60_000)
    void resubmitStaleEvents() {
        incomplete.resubmitIncompletePublicationsOlderThan(Duration.ofMinutes(5));
    }
}
```

**Đẩy sự kiện ra ngoài tiến trình (Kafka / RabbitMQ):** khi hệ thống kế toán bên ngoài cũng cần nghe `PaymentCompleted`, thêm `spring-modulith-events-kafka` và gắn `@Externalized`. Sự kiện vẫn đi qua bảng `event_publication` trong cùng transaction DB rồi mới được relay sang Kafka (outbox hoàn chỉnh không cần tự viết bảng riêng):

```java
@Externalized("accounting.payment-completed::#{#this.orderId().value()}")
public record PaymentCompleted(OrderId orderId, Money amount, Instant paidAt) {}
```

### 3.3 Kiểm thử độc lập từng module bằng `@ApplicationModuleTest`

Thay vì khởi động toàn bộ ứng dụng nặng nề với `@SpringBootTest`, **`@ApplicationModuleTest`** chỉ bootstrap đúng các bean thuộc module đang test (có thể cấu hình `BootstrapMode` nếu cần kèm module phụ thuộc trực tiếp), đồng thời cung cấp đối tượng `Scenario` để test sự kiện bất đồng bộ gọn gàng không cần `Thread.sleep`:

```java
@ApplicationModuleTest
class OrderModuleTests {
    @MockitoBean
    private InventoryApi inventory; // giả lập module khác qua API công khai

    @Autowired
    private OrderApi orderApi;

    @Test
    void placingOrderPublishesOrderPlacedEvent(Scenario scenario) {
        Reservation stub = new Reservation(ReservationId.random(), Instant.now().plusSeconds(900));
        when(inventory.reserve(any(), any())).thenReturn(stub);

        scenario.stimulate(() -> orderApi.place(aSampleCommand()))
            .andWaitForEventOfType(OrderPlaced.class)
            .toArriveAndVerify(event ->
                assertThat(event.total()).isEqualTo(Money.vnd(450_000)));
    }
}
```

## 4. Dữ liệu thuộc module, tách schema và lộ trình chuyển từ layered

Ranh giới mã Java sạch nhưng mọi module vẫn JOIN bảng của nhau trong SQL thì khi đổi cột bảng `stock`, module `order` vẫn sập. Chung một PostgreSQL instance **không** đồng nghĩa với chung dữ liệu.

### 4.1 Bốn mức cô lập dữ liệu và migration tách schema

| Mức độ | Cách thực hiện | Độ bảo vệ & đánh đổi |
|---|---|---|
| **1. Quy ước tên bảng** | Tiền tố `inv_stock`, `ord_orders` + review PR | Yếu, dễ bị bỏ qua khi gấp |
| **2. Khoá trong code** | Entity/Repository đặt trong `internal/`, chặn bằng `verify()` | Trung bình; chưa chặn được native SQL JOIN chéo |
| **3. Schema riêng** | Mỗi module một schema PostgreSQL (`inventory.stock`) | **Khá (điểm ngọt cho đa số dự án)**; dễ tách DB sau này |
| **4. User DB riêng** | Mỗi module một `DataSource` chỉ có quyền trên schema của nó | Mạnh nhất; đổi lại mất transaction cục bộ chung DB |

Khi ranh giới Java đã ổn định, tách bảng sang schema riêng trong PostgreSQL bằng Flyway cực kỳ an toàn vì `ALTER TABLE ... SET SCHEMA` chỉ sửa metadata (không copy dữ liệu, chỉ giữ lock rất ngắn):

```sql
-- V42__inventory_schema.sql
CREATE SCHEMA IF NOT EXISTS inventory;
ALTER TABLE public.stock       SET SCHEMA inventory;
ALTER TABLE public.reservation SET SCHEMA inventory;
-- Bỏ khoá ngoại chéo sang bảng orders; giữ order_id dạng giá trị
ALTER TABLE inventory.reservation
    DROP CONSTRAINT IF EXISTS reservation_order_id_fkey;
```

```java
@Entity
@Table(schema = "inventory", name = "stock")
class StockEntity {
    // nằm trong vn.shopnow.inventory.internal
}
```

Để kiểm chứng không còn khoá ngoại chéo schema, chạy truy vấn trên `information_schema.table_constraints` và `constraint_column_usage` kiểm tra các FK nối hai schema khác nhau phải trả về rỗng. Với màn hình báo cáo cần ghép dữ liệu nhiều module, đọc từ **read model** riêng cập nhật qua sự kiện thay vì viết câu SQL JOIN chéo trực tiếp.

### 4.2 Lộ trình chuyển dần từ layered và khi nào tách microservice

Bạn không bao giờ cần đập đi viết lại từ đầu. Chuyển monolith layered sang modular monolith đi qua 5 bước deploy được sau mỗi PR:

1. **Đo hiện trạng:** chạy `ApplicationModules` hoặc ma trận phụ thuộc IDE để chỉ mặt các vòng phụ thuộc và chỗ chọc thẳng repository của đội khác.
2. **Tách module ít phụ thuộc vào nhất trước** (thường là `notification`): gom toàn bộ class vào `vn.shopnow.notification.internal`, đổi lời gọi trực tiếp từ `OrderService` sang phát sự kiện `OrderPlaced`.
3. **Định nghĩa API công khai từng module lớn** (`inventory`, `payment`): đẩy entity và repository vào `internal/`, thay mọi chỗ gọi thẳng `StockRepository` sang `InventoryApi`, cắt vòng phụ thuộc bằng sự kiện.
4. **Bật `verify()` trong CI càng sớm càng tốt** để chặn vi phạm mới phát sinh.
5. **Tách schema PostgreSQL** sau khi ranh giới code đã lắng xuống.

**Khi nào nên tách một module thành microservice riêng?** Chỉ khi xuất hiện lý do vận hành rõ ràng: một module có kiểu tải/scaling khác hẳn phần còn lại (như dịch vụ tìm kiếm, xử lý ảnh, hoặc giữ tồn kho flash sale), cần công nghệ/runtime khác, hoặc nhiều đội lớn bị nghẽn chu kỳ deploy lẫn nhau. Lúc đó, vì API công khai, sự kiện `@Externalized` và schema riêng đã có sẵn, việc tách chỉ là đổi triển khai interface từ gọi cục bộ sang HTTP/gRPC client và chuyển schema sang DB riêng.

## 5. Bẫy thường gặp và over-engineering

### 5.1 Chia module theo thực thể thay vì khả năng nghiệp vụ

- **Triệu chứng:** Tạo module `product` rồi cả `catalog`, `pricing`, `inventory`, `order` đều phụ thuộc vào nó; mọi ticket liên quan sản phẩm đều đụng cùng một module.
- **Nguyên nhân:** Lấy danh sách bảng trong database để đặt tên module thay vì chia theo năng lực nghiệp vụ.
- **Cách phát hiện:** Đồ thị từ `Documenter` có một module nằm giữa nhận mũi tên từ gần như mọi module khác.
- **Cách sửa:** Tách theo khả năng nghiệp vụ (`catalog`, `pricing`, `inventory`); mỗi module chỉ giữ góc nhìn "sản phẩm" với các field mình cần, liên kết qua `Sku`.

### 5.2 API công khai quá béo hoặc trả về JPA Entity

- **Triệu chứng:** `OrderApi` có 35 method và trả thẳng `OrderEntity`; sửa một cột DB nội bộ của `order` làm đỏ biên dịch ở 4 module khác.
- **Nguyên nhân:** Đặt hết class ở package gốc của module "cho tiện", không tách `internal/` và không map sang `record` công khai.
- **Cách phát hiện:** Rà các class ở package gốc của module thấy annotation `@Entity`, `@Repository` hoặc interface dài quá nhiều method.
- **Cách sửa:** Đẩy toàn bộ `@Entity`, `@Repository`, implementation service vào `internal/`; API công khai chỉ nhận/trả Java `record` và chỉ phơi bày đúng method module khác cần.

### 5.3 Dùng `@EventListener` đồng bộ hoặc viết listener không idempotent

- **Triệu chứng:** Dùng `@EventListener` thường khiến lỗi gửi mail làm rollback cả giao dịch đặt hàng; hoặc sau khi bật registry phát lại, khách nhận 2 email và bị cộng điểm thưởng 2 lần.
- **Nguyên nhân:** `@EventListener` chạy đồng bộ trong cùng transaction của người phát; còn `@ApplicationModuleListener` + registry bảo đảm giao hàng **ít nhất một lần (at-least-once)** nhưng listener lại giả định chỉ chạy đúng một lần.
- **Cách phát hiện:** Tìm `@EventListener` ở ranh giới giữa hai module trong code; viết test gọi listener 2 lần cùng một `orderId` kiểm tra dữ liệu có bị nhân đôi không.
- **Cách sửa:** Luôn dùng `@ApplicationModuleListener` cho sự kiện liên module và chặn xử lý trùng bằng khoá duy nhất (`orderId` / `eventId`) lưu trong cùng transaction với tác vụ nghiệp vụ.

:::pitfall Viết SQL JOIN chéo module "chỉ để làm báo cáo nhanh"
`ApplicationModules.verify()` chỉ quét bytecode Java nên **không bắt được** câu native SQL hoặc `@Query` trong module `order` tự ý `JOIN inventory.stock`. Khi đội kho đổi tên cột, báo cáo sập trên production mà CI không báo gì. Hãy dựng read model riêng cập nhật qua sự kiện, hoặc nếu chấp nhận đọc chéo có kiểm soát thì gom vào một module `reporting` riêng biệt có tài liệu hoá rõ.
:::

## 6. Trade-off và khi nào không dùng

Modular monolith không phải "microservices chưa kịp tách" — nó là một kiến trúc đích hợp lý cho rất nhiều hệ thống quy mô vừa và lớn trong nhiều năm liền.

| Khía cạnh | Layered Monolith | **Modular Monolith (Mục tiêu)** | Microservices |
|---|---|---|---|
| **Đơn vị triển khai** | 1 artifact | 1 artifact | Nhiều service độc lập |
| **Ranh giới nghiệp vụ** | Mờ, dễ gọi chéo | Cắt dọc theo nghiệp vụ, CI kiểm tra tự động | Tách cứng qua ranh giới mạng |
| **Giao tiếp** | Gọi method tự do | API công khai cục bộ hoặc Event Registry | HTTP/gRPC, Kafka/RabbitMQ |
| **Nhất quán dữ liệu** | Transaction cục bộ | Transaction cục bộ hoặc eventual consistency | Eventual consistency, Saga |
| **Scale & Deploy riêng** | Không | Không | Có (độc lập từng service) |
| **Chi phí vận hành** | Thấp | Thấp (thêm bảng registry + monitor) | Cao (mạng, tracing, K8s, nhiều CI/CD) |

Cây quyết định nhanh khi chọn kiến trúc cho dự án mới hoặc refactor:

```text
1 đội nhỏ, 1 miền nghiệp vụ gọn?      -> Layered theo feature
Nhiều đội, nhiều miền, vận hành gọn?  -> Modular Monolith (Modulith)
Chưa chắc ranh giới microservice?     -> Modular Monolith trước
1 phần tải khác hẳn / deploy riêng?   -> Tách riêng thành service
Cần kết quả ngay, đúng chiều?         -> Gọi API công khai của module
Báo việc đã xảy ra / đi ngược chiều?  -> @ApplicationModuleListener
```

## 7. Vận hành production

Đưa Spring Modulith lên production cần chú ý 5 điểm vận hành cụ thể sau:

- **Cảnh báo bảng `event_publication`:** hai metric sống còn là **số lượng sự kiện chưa hoàn tất** (`completion_date IS NULL`) và **tuổi của bản ghi cũ nhất**. Nếu số lượng tăng đều hoặc có bản ghi treo quá 15 phút, một listener đang liên tục ném lỗi (poison pill) hoặc mất kết nối tới hệ thống ngoài.
- **Dọn dẹp bảng registry định kỳ:** với `completion-mode: UPDATE`, bảng `event_publication` sẽ phình ra hàng triệu dòng sau vài tháng, làm chậm câu query quét sự kiện chưa hoàn tất. Cấu hình `DELETE` / `ARCHIVE` (hỗ trợ từ Spring Modulith 1.3+) hoặc chạy job định kỳ gọi `CompletedEventPublications.deletePublicationsOlderThan(Duration.ofDays(7))`.
- **Observability theo từng module:** thêm `spring-modulith-observability` để Micrometer Tracing tự gắn span cho mọi lời gọi vượt ranh giới module. Trên Grafana/Tempo, bạn nhìn thấy ngay request chậm ở `order` hay ở `inventory` mà không phải đọc từng câu SQL.
- **Chịu được sự kiện đến sai thứ tự:** vì `@ApplicationModuleListener` chạy bất đồng bộ trên nhiều thread, `OrderCancelled` có thể chạy trước `OrderPlaced` ở listener nếu có retry. Hãy thiết kế listener kiểm tra trạng thái/version hoặc dùng `upsert` an toàn thay vì giả định thứ tự tuyệt đối.
- **Theo dõi tín hiệu tách microservice:** đo CPU/RAM và tốc độ release theo từng module. Khi thấy một module chiếm 80% tài nguyên với pattern tải khác hẳn (hoặc làm tắc nghẽn lịch deploy của 3 đội khác), đó mới là lúc tách riêng module đó thành service.

## 8. Checklist khi Review PR

Dùng nhanh 5 dấu hiệu này khi review PR trong codebase Spring Modulith:

- **File mới có đặt đúng package không?** Chỉ interface API, command/DTO `record` và event mới nằm ở package gốc của module; mọi `@Entity`, `@Repository`, `@Service` cài đặt phải nằm trong `internal/`.
- **Payload của event có mang đủ dữ liệu không?** Kiểm tra listener có phải gọi ngược lại API của module phát để lấy thêm field không — làm vậy sẽ tạo vòng phụ thuộc ngay lập tức.
- **Event listener liên module có dùng `@ApplicationModuleListener` và idempotent chưa?** Chặn ngay nếu thấy `@EventListener` đồng bộ hoặc thiếu kiểm tra chống xử lý trùng.
- **Có thêm phụ thuộc mới vào `package-info.java` (`allowedDependencies`) hoặc bỏ field vào `shared` không?** Phải hỏi kỹ lý do nghiệp vụ trước khi approve mở rộng đồ thị phụ thuộc.
- **Migration SQL có tạo khoá ngoại chéo schema hoặc query có JOIN bảng của module khác không?** Yêu cầu bỏ FK chéo và đọc qua API/read model thay vì JOIN trực tiếp.

## 9. Góc phỏng vấn

:::interview "Modular monolith là gì? So với layered monolith và microservices; Spring Modulith kiểm tra ranh giới module ra sao?"
**Trả lời mẫu:**
- **Modular monolith** vẫn là một đơn vị deploy duy nhất, nhưng mã nguồn được chia dọc theo **khả năng nghiệp vụ** (`order`, `inventory`, `payment`), mỗi module có API công khai hẹp, phần nội bộ bị giấu, dữ liệu riêng và không có vòng phụ thuộc.
- **So sánh:** Khác layered monolith (chia ngang theo tầng kỹ thuật, service gọi chéo tự do, dễ nổ vòng phụ thuộc) ở ranh giới nghiệp vụ rõ ràng và được máy kiểm tra. Khác microservices ở chỗ giữ được gọi hàm cục bộ, transaction cục bộ và vận hành đơn giản — đổi lại không scale hay deploy độc lập từng phần.
- **Spring Modulith:** coi mỗi package con trực tiếp dưới `@SpringBootApplication` là một module; các kiểu ở package gốc module là API công khai, các package con (`internal`) là nội bộ (mở thêm có chủ đích bằng `@NamedInterface`, siết phụ thuộc bằng `@ApplicationModule(allowedDependencies=...)`). Gọi `ApplicationModules.of(App.class).verify()` trong unit test sẽ dùng ArchUnit làm đỏ CI ngay khi có vòng phụ thuộc hoặc truy cập vào `internal/`.

**Follow-up hay gặp:**
- *"Dữ liệu giữa các module có nhất thiết phải tách database riêng không?"* → Không cần tách DB instance ngay vì sẽ mất lợi thế vận hành gọn; điểm ngọt là dùng chung PostgreSQL nhưng **tách schema riêng** cho từng module (`inventory.stock`), bỏ khoá ngoại chéo và cấm JOIN giữa hai schema. Khi nào cần tách microservice thì chỉ việc dời schema đó sang DB riêng.
- *"Khi nào bạn quyết định tách một module ra thành microservice?"* → Khi có bằng chứng vận hành rõ: module đó có tải khác biệt mạnh cần scale độc lập, có đội riêng bị chặn chu kỳ phát hành, hoặc đòi hỏi công nghệ/cô lập lỗi khác hẳn phần còn lại — không bao giờ tách chỉ để "cho hiện đại".

**Bị trừ điểm:** coi modular monolith chỉ là "microservices làm dở", hoặc chia module theo tầng kỹ thuật (`controllers`, `services`) hay theo bảng DB (`product` module ôm hết mọi thứ).
:::

:::interview "Các module giao tiếp bằng gọi API hay event? Event Publication Registry của Spring Modulith giải quyết vấn đề gì?"
**Trả lời mẫu:**
- **Gọi API đồng bộ** khi bên gọi cần kết quả ngay để quyết định tiếp theo và đi đúng chiều phụ thuộc (`order` gọi `inventory.reserve()`). **Phát event** khi bên phát chỉ báo điều đã xảy ra (`OrderPlaced`) cho các phản ứng phụ (`notification`, `loyalty`) hoặc cho chiều ngược lại (`inventory` nghe `OrderCancelled` để nhả hàng) nhằm tránh vòng phụ thuộc.
- **Vấn đề của event mặc định trong Spring:** sống trong RAM nên nếu listener lỗi hoặc app tắt sau commit, sự kiện bị mất.
- **Event Publication Registry** lưu một bản ghi vào bảng `event_publication` cho mỗi cặp sự kiện–listener **trong cùng transaction DB** với nghiệp vụ chính. Listener gắn `@ApplicationModuleListener` (gộp `@TransactionalEventListener(AFTER_COMMIT)` + `@Async` + `@Transactional(REQUIRES_NEW)`) chạy xong mới đánh dấu `completion_date`. Các sự kiện chưa hoàn tất được phát lại khi restart (`republish-outstanding-events-on-restart=true`) hoặc qua job gọi `IncompleteEventPublications`.

**Follow-up hay gặp:**
- *"Vì sao listener bắt buộc phải idempotent?"* → Vì registry bảo đảm **at-least-once delivery**: nếu listener đã ghi DB thành công nhưng app crash ngay trước khi registry kịp cập nhật `completion_date`, sự kiện sẽ được phát lại. Listener phải kiểm tra mã sự kiện/đơn hàng đã xử lý chưa trong cùng transaction để tránh cộng điểm hay gửi email hai lần.
- *"Event Publication Registry khác gì với mẫu Transactional Outbox tự viết?"* → Bản chất cùng một ý tưởng transactional outbox. Registry của Spring Modulith làm sẵn cơ chế ghi bảng, tracking theo từng listener nội bộ, retry và thậm chí hỗ trợ `@Externalized` đẩy thẳng sang Kafka mà không cần tự viết poller hay dựng Debezium cho giai đoạn đầu. Tuy nhiên khi throughput cực lớn (hàng chục nghìn event/giây) cần tách tải DB, outbox kết hợp CDC (Debezium) vẫn tối ưu hơn.

**Bị trừ điểm:** dùng `@EventListener` đồng bộ rồi cho rằng đã tách rời module; hoặc không biết cách xử lý và dọn dẹp các sự kiện chưa hoàn tất/đã hoàn tất trong bảng registry.
:::

## Key takeaways

- Modular monolith giữ một đơn vị triển khai nhưng cắt dọc codebase theo khả năng nghiệp vụ, với API hẹp, dữ liệu riêng và không vòng phụ thuộc.
- Spring Modulith biến quy ước package (gốc = API, con = `internal`) thành kiểm tra CI qua `ApplicationModules.verify()` và test bằng `@ApplicationModuleTest`.
- Gọi API đồng bộ khi cần kết quả ngay theo đúng chiều phụ thuộc; dùng `@ApplicationModuleListener` cho phản ứng phụ và tương tác đi ngược chiều.
- Event Publication Registry chống mất sự kiện như transactional outbox; vì giao ít nhất một lần, listener phải idempotent và cần giám sát/dọn bảng registry.
- Cô lập dữ liệu bằng schema PostgreSQL riêng, bỏ khoá ngoại và cấm JOIN chéo module — đó là bước đệm rẻ nhất nếu sau này cần tách thành microservice.
