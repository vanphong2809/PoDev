---
id: art-layered-architecture-spring
slug: layered-architecture-spring
title: "Kiến trúc nhiều tầng trong Spring Boot: controller, service, repository"
summary: "Thiết kế đúng kiến trúc nhiều tầng trong Spring Boot 3: ranh giới controller–service–repository, tắt OSIV và không trả JPA entity ra API, mapping bằng MapStruct/projection, ArchUnit và giới hạn của layered."
topic: solid-clean
subtopic: "Kiến trúc"
level: intermediate
readTimeMin: 21
tags: [layered-architecture, spring-boot, dto, transaction, open-session-in-view, archunit, mapstruct]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-18, q-solid-clean-19]
relatedArticles: [solid-dip-di-ioc, hexagonal-architecture-spring, modular-monolith-spring-modulith, spring-transactional]
---

Gần như mọi dự án Spring Boot đều khởi đầu bằng ba thư mục quen thuộc: `controller`, `service`, `repository`. **Kiến trúc nhiều tầng (layered architecture)** dễ hiểu và nhanh vào việc nhất, nhưng cũng là thứ hay bị làm hỏng nhất trong thực tế: JPA entity trả thẳng ra JSON, `@Transactional` treo ở controller, và các `@Service` gọi chéo nhau thành mạng nhện. Bài này chỉ rõ ranh giới kỹ thuật của từng tầng trong Spring Boot 3, vì sao phải tắt Open Session in View và không trả entity ra API, kèm code refactor, test và luật ArchUnit để giữ kiến trúc sạch khi team phình to.

*(Đã quen cấu trúc 3 tầng cơ bản? Bạn có thể lướt nhanh Mục 1 rồi tập trung vào Mục 2.2 về test/ArchUnit và Mục 3 về bẫy Open Session in View, MapStruct và tách Query Service.)*

## 1. Bài toán thực tế và bản chất của kiến trúc nhiều tầng

### 1.1 Nỗi đau trong codebase: controller ôm hết và entity rò thẳng ra JSON

Phiên bản đầu của API đơn hàng **ShopNow** được viết nhanh ngay trong controller: vừa kiểm tra đầu vào, vừa tính tiền, vừa giữ transaction và trả thẳng `OrderEntity` ra REST response:

```java
// TRƯỚC KHI TÁCH TẦNG ĐÚNG: mass assignment, lộ schema DB và lỗi lazy loading ngầm
@RestController
@RequestMapping("/api/orders")
class LegacyOrderController {
    private final OrderRepository orders;

    @PostMapping
    @Transactional // bẫy 1: mở transaction ở controller, giữ connection cả lúc serialize JSON
    OrderEntity create(@RequestBody OrderEntity body) { // bẫy 2: client gửi status="PAID" cũng nhận!
        if (body.getLines().isEmpty()) {
            throw new IllegalArgumentException("Đơn trống");
        }
        body.setTotalAmount(calculateTotal(body));      // logic bị chép ở web, mobile, partner API
        return orders.save(body);                       // bẫy 3: trả entity -> lộ cột internal_note!
    }
}
```

Sau một năm vận hành, bốn sự cố bắt đầu nổ liên tiếp:

- **Logic trùng lặp:** web, app mobile và API đối tác có ba controller khác nhau với ba bản sao công thức tính giá.
- **Đổi schema làm vỡ app khách hàng:** thêm cột `internal_note` vào bảng `orders` khiến trường nội bộ lọt ra JSON; đổi tên một field trên entity làm bản mobile cũ crash.
- **Lỗ hổng Mass Assignment:** nhận `@RequestBody OrderEntity` cho phép kẻ tấn công chèn `"status": "PAID"` hoặc `"totalAmount": 0` ngay trong payload tạo đơn.
- **Lazy loading thất thường:** lúc thì bắn `LazyInitializationException`, lúc thì sinh hàng chục câu `SELECT` N+1 âm thầm khi Jackson đọc các quan hệ `@OneToMany` ngoài tầm kiểm soát.

### 1.2 Bản chất và mô hình tư duy

**Kiến trúc nhiều tầng** chia ứng dụng theo **tầng kỹ thuật nằm ngang**, mỗi tầng đảm nhận một vai trò phiên dịch riêng biệt và **chỉ gọi xuống tầng dưới**:

```text
  [ Web / Presentation ]  Controller + DTO: HTTP, @Valid, status
            |
            v
  [ Application/Service ] Use case, @Transactional, luật nghiệp vụ
            |
            v
  [ Persistence ]         Repository + JPA Entity: SQL, ánh xạ bảng
            |
            v
        PostgreSQL
```

**Mô hình tư duy "ba lớp phiên dịch":** Controller dịch HTTP/JSON sang lệnh nghiệp vụ; Service dịch lệnh nghiệp vụ thành thao tác dữ liệu trong một ranh giới transaction rõ ràng; Repository dịch thao tác dữ liệu thành SQL. Không tầng nào được nói "ngôn ngữ" của tầng cách nó hai bậc (Service không biết `HttpServletRequest` hay `ResponseEntity`; Controller không biết SQL hay `@Entity`).

Khi áp dụng layered trong Spring Boot, team cần chốt sớm hai quyết định cấu trúc:

- **Strict layering vs Relaxed layering:** *Strict* bắt mọi request phải đi qua tầng ngay dưới (Controller không bao giờ gọi Repository) để giữ một cổng kiểm tra quyền và transaction duy nhất. *Relaxed* cho phép Controller gọi thẳng một read-only query repository cho màn hình đọc đơn giản. ShopNow chọn **strict** để tránh chia đôi đường truy cập dữ liệu.
- **Package by layer vs Package by feature:** khi vượt khoảng 80–100 class, gom toàn bộ vào `controller/`, `service/`, `repository/` toàn cục khiến mọi class phải khai báo `public` và sửa 1 tính năng phải nhảy 4 thư mục. Hãy tổ chức **package theo tính năng** (`order/`, `customer/`, `shipping/`), giữ các tầng nằm *bên trong* mỗi tính năng để giữ phần lớn class ở mức package-private — đây cũng là bước đệm tự nhiên sang [Modular Monolith](modular-monolith-spring-modulith):

```text
  Package theo tầng (dễ rối)      Package theo tính năng (nên dùng)
  controller/                     order/
    OrderController, ...            web/          OrderController, DTO
  service/                          service/      PlaceOrderService
    OrderService, ...               persistence/  OrderRepository
  repository/                     customer/
    OrderRepository, ...            web/, service/, persistence/
```

## 2. Trách nhiệm từng tầng, luồng request và kiểm tra dữ liệu ba lớp

Mục này đi trọn vòng từ ranh giới trách nhiệm, luồng chạy của một request `POST /api/orders`, cách refactor sạch Controller/Service/Error Handler cho tới kiểm thử từng tầng và khoá luật bằng ArchUnit.

### 2.1 Ranh giới Controller – Service – Repository và đường đi của `POST /orders`

Bảng phân vai rõ ràng giúp bạn nhìn ra ngay một đoạn code đang nằm sai tầng (xem thêm nền tảng tại [REST API với Spring MVC](spring-mvc-rest-basics) và [JPA cơ bản](spring-data-jpa-basics)):

| Tầng | Việc phải làm | Việc KHÔNG được làm | Kiểu dữ liệu làm việc |
|---|---|---|---|
| **Controller (Web)** | Ánh xạ URL/HTTP, validate định dạng (`@Valid`), lấy user đã xác thực, map DTO ↔ command/result, trả HTTP status | Chứa `if` nghiệp vụ, gọi DB, gắn `@Transactional` | Request/Response DTO, `ResponseEntity` |
| **Service (Application)** | Một method = một use case, giữ ranh giới `@Transactional`, thực thi/điều phối luật nghiệp vụ, gọi repo & client ngoài | Import `HttpServletRequest`, trả `ResponseEntity` hay API DTO | Command, Result/View, Domain/Entity |
| **Repository (Persistence)** | Đọc/ghi dữ liệu, truy vấn tối ưu (projection, `JOIN FETCH`) | Chứa luật nghiệp vụ, gọi ngược lên Service | JPA Entity, Projection `record` |

Luồng request `POST /api/orders` đi qua ba tầng với ranh giới transaction đóng gọn trong tầng Service:

```flow
title: POST /api/orders: transaction mở và đóng gọn trong Service
actors: OrderController, PlaceOrderService, OrderRepository, PostgreSQL
OrderController -> OrderController: @Valid kiểm tra định dạng | Thiếu địa chỉ -> trả 400 ngay, không chạm DB.
OrderController -> PlaceOrderService: place(PlaceOrderCommand) | Dịch DTO HTTP sang command nghiệp vụ.
PlaceOrderService -> PlaceOrderService: proxy @Transactional mở tx | Ranh giới giao dịch thuộc use case.
PlaceOrderService -> OrderRepository: findAllByIdIn(...) & save(order) | Kiểm tra tồn kho, tính giảm giá.
OrderRepository -> PostgreSQL: SELECT products ... ; INSERT orders ...
PostgreSQL --> OrderRepository: ok
PlaceOrderService -> PlaceOrderService: commit tx, map OrderResult | Dữ liệu nạp đủ trước khi đóng session.
PlaceOrderService --> OrderController: OrderResult (không phải Entity)
OrderController --> OrderController: map sang OrderResponse, 201 Created | Chi tiết HTTP chỉ nằm ở đây.
```

Đi kèm ba tầng là **ba lớp kiểm tra dữ liệu (validation)** bổ trợ nhau, không thay thế nhau:

1. **Định dạng (Controller — Bean Validation):** trường bắt buộc, số lượng `> 0`, email đúng cú pháp → chặn ngay với `400 Bad Request` trước khi tốn connection DB.
2. **Nghiệp vụ (Service / Domain):** sản phẩm đang mở bán, đủ tồn kho, voucher còn hạn → ném exception nghiệp vụ để trả `409 Conflict` hoặc `422 Unprocessable Entity`.
3. **Toàn vẹn dữ liệu (Database):** `UNIQUE`, `FOREIGN KEY`, `CHECK (quantity > 0)` → chốt chặn cuối cùng chống race condition, bug hoặc script chạy tay.

### 2.2 Refactor Controller, Service, lỗi tập trung và kiểm thử từng tầng

**Controller** sau khi dọn mỏng chỉ còn ba bước: nhận và validate DTO, gọi đúng một method Service, và ánh xạ kết quả sang HTTP response:

```java
@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final PlaceOrderService placeOrder;
    private final OrderQueryService queries;
    private final OrderWebMapper mapper;

    OrderController(PlaceOrderService placeOrder, OrderQueryService queries,
                    OrderWebMapper mapper) {
        this.placeOrder = placeOrder;
        this.queries = queries;
        this.mapper = mapper;
    }

    @PostMapping
    ResponseEntity<OrderResponse> place(@Valid @RequestBody PlaceOrderRequest request,
                                        @AuthenticationPrincipal ShopUser user) {
        // Lấy customerId từ token xác thực, tuyệt đối không tin client gửi trong body
        OrderResult result = placeOrder.place(mapper.toCommand(request, user.customerId()));
        return ResponseEntity.created(URI.create("/api/orders/" + result.id()))
            .body(mapper.toResponse(result));
    }

    @GetMapping("/{id}")
    OrderDetailResponse get(@PathVariable long id, @AuthenticationPrincipal ShopUser user) {
        return mapper.toDetail(queries.getForCustomer(id, user.customerId()));
    }
}

public record PlaceOrderRequest(
    @NotEmpty List<@Valid LineRequest> lines,
    @NotNull @Valid AddressRequest shippingAddress,
    String voucherCode
) {}
```

**Service** giữ ranh giới `@Transactional`, nạp dữ liệu gọn (tránh N+1) và trả `OrderResult` đã hoàn tất trước khi rời transaction:

```java
@Service
public class PlaceOrderService {
    private final OrderRepository orders;
    private final ProductRepository products;
    private final DiscountCalculator discounts;

    public PlaceOrderService(OrderRepository orders, ProductRepository products,
                             DiscountCalculator discounts) {
        this.orders = orders;
        this.products = products;
        this.discounts = discounts;
    }

    @Transactional
    public OrderResult place(PlaceOrderCommand command) {
        Map<Long, ProductEntity> found = products.findAllByIdIn(command.productIds()).stream()
            .collect(Collectors.toMap(ProductEntity::getId, p -> p));
        if (found.size() != command.productIds().size()) {
            throw new UnknownProductException(command.productIds());
        }
        OrderEntity order = OrderEntity.create(command.customerId(), command.shippingAddress());
        command.lines().forEach(l -> order.addLine(found.get(l.productId()), l.quantity()));
        order.applyDiscount(discounts.bestDiscountFor(order));
        orders.save(order);
        return OrderResult.from(order); // nạp đủ dữ liệu ngay trong transaction
    }
}
```

*(Lưu ý production: nếu luồng có gọi HTTP ra cổng thanh toán ngoài, không đặt cuộc gọi mạng đó bên trong `@Transactional` vì sẽ giữ connection DB quá lâu — xem chi tiết tại [`@Transactional`](spring-transactional)).*

Để cùng `PlaceOrderService` phục vụ được cả REST, Kafka consumer và batch job, Service chỉ ném **exception nghiệp vụ không dính HTTP** (`OutOfStockException`), còn tầng Web có một `@RestControllerAdvice` dịch sang RFC 9457 `ProblemDetail` kèm mã lỗi `code` ổn định cho frontend:

```java
@RestControllerAdvice(basePackages = "vn.shopnow.order.web")
class OrderApiErrors {
    @ExceptionHandler(OutOfStockException.class)
    ProblemDetail outOfStock(OutOfStockException e) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(
            HttpStatus.CONFLICT, "Một số sản phẩm đã hết hàng");
        problem.setProperty("code", "OUT_OF_STOCK");
        problem.setProperty("productIds", e.productIds());
        return problem;
    }
}
```

Lợi ích rõ ràng nhất của việc tách tầng chuẩn là **test độc lập theo từng lát cắt (slice test)**: `@WebMvcTest` cho controller (từ **Spring Boot 3.4+** dùng `@MockitoBean` thay cho `@MockBean`), unit test hoặc Testcontainers cho service, và `@DataJpaTest` cho repository:

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean PlaceOrderService placeOrder;
    @MockitoBean OrderQueryService queries;
    @MockitoBean OrderWebMapper mapper;

    @Test
    void rejectsEmptyOrderLinesBeforeReachingService() throws Exception {
        mvc.perform(post("/api/orders").contentType(APPLICATION_JSON)
                .content("{\"lines\": [], \"shippingAddress\": {\"street\": \"1 Lê Lợi\"}}"))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(placeOrder);
    }
}
```

Và cuối cùng, khóa cứng quy tắc gọi giữa các tầng trong CI bằng **ArchUnit** (thêm luật cấm package `web` trả về class gắn `@Entity` để không ai vô tình lộ entity ra API):

```java
@AnalyzeClasses(packages = "vn.shopnow")
class LayeredArchitectureTest {
    @ArchTest
    static final ArchRule strictLayers = layeredArchitecture().consideringAllDependencies()
        .layer("Web").definedBy("..order.web..")
        .layer("Service").definedBy("..order.service..")
        .layer("Persistence").definedBy("..order.persistence..")
        .whereLayer("Web").mayNotBeAccessedByAnyLayer()
        .whereLayer("Service").mayOnlyBeAccessedByLayers("Web")
        .whereLayer("Persistence").mayOnlyBeAccessedByLayers("Service");
}
```

## 3. DTO, Entity và bẫy Open Session in View (OSIV)

Đây là cặp câu hỏi xuất hiện thường xuyên nhất trong phỏng vấn Middle/Senior Spring Boot và cũng là nguồn gây sự cố hiệu năng âm thầm phổ biến nhất trên production.

### 3.1 Năm lý do không trả JPA entity ra API và sự cố Lazy Loading

JPA **Entity** là hợp đồng với **database** (đổi theo schema, mang proxy lazy, chứa cột nội bộ như `passwordHash`, `internalNote`, `version`), còn **Response DTO** là hợp đồng với **client** (cần ổn định ngược với app cũ). Gộp hai thứ làm một gây ra năm hậu quả trực tiếp:

1. **Lộ dữ liệu nhạy cảm/nội bộ:** bất kỳ cột mới nào thêm vào entity tự động xuất hiện trong JSON.
2. **Breaking change không báo trước:** đổi tên field hay tách bảng trong DB làm gãy client bên ngoài.
3. **`LazyInitializationException` hoặc N+1 ẩn khi Jackson serialize:** xem sơ đồ bên dưới.
4. **Vòng lặp JSON vô hạn:** quan hệ hai chiều `Order ↔ Customer` làm Jackson đệ quy tràn stack, buộc bạn phải dán `@JsonIgnore` / `@JsonManagedReference` làm bẩn entity.
5. **Mass Assignment ở chiều vào:** nhận entity làm `@RequestBody` cho phép client ghi đè cột nhạy cảm (`role=ADMIN`, `status=PAID`).

Sơ đồ dưới đây cho thấy điều gì xảy ra ngay khi một `OrderEntity` mang quan hệ `LAZY` rời khỏi tầng Service:

```flow
title: Trả JPA Entity ra Controller: LazyInitializationException hoặc N+1 ẩn
actors: OrderController, OrderQueryService, PersistenceContext, Jackson
OrderController -> OrderQueryService: getOrder(1001)
OrderQueryService -> PersistenceContext: findById(1001) trong @Transactional(readOnly=true) | customer là LAZY.
PersistenceContext --> OrderQueryService: OrderEntity (customer là proxy rỗng)
OrderQueryService --> OrderController: trả thẳng OrderEntity | Transaction đóng, Session kết thúc!
OrderController -> Jackson: serialize OrderEntity thành JSON
Jackson -> PersistenceContext: gọi getCustomer().getName() trên proxy
PersistenceContext -x Jackson: LazyInitializationException: no Session | Không còn session để query.
note: Bật open-in-view=true sẽ che lỗi này nhưng giữ DB connection suốt request và sinh N+1 ngoài service
```

Mặc định trong Spring Boot, **`spring.jpa.open-in-view=true`** (OSIV — Open Session in View) được bật sẵn kèm dòng cảnh báo lúc khởi động. OSIV giữ Hibernate `EntityManager` và kết nối DB mở cho đến tận khi tầng Web serialize và gửi xong HTTP response. Hệ quả là lỗi `LazyInitializationException` biến mất, nhưng **connection pool nhanh chóng cạn kiệt dưới tải cao** và hàng loạt câu `SELECT` N+1 chạy lén lúc serialize JSON mà không ai thấy trong tầng Service.

Vì vậy, cấu hình đầu tiên cần đặt trong mọi dự án Spring Boot mới là tắt OSIV:

```properties
spring.jpa.open-in-view=false
```

### 3.2 MapStruct, Projection `record` và tách Query Service

Tắt OSIV và dùng DTO không hề làm code rườm rà nếu bạn chọn đúng công cụ cho từng chiều:

- **Mapping DTO ↔ Command/Result bằng MapStruct:** MapStruct sinh code Java thuần lúc biên dịch (không reflection lúc runtime). Luôn bật `unmappedTargetPolicy = ReportingPolicy.ERROR` để mỗi lần ai đó thêm field mới vào response mà quên map, compiler báo lỗi ngay thay vì trả `null` âm thầm ra production:

```java
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
interface OrderWebMapper {
    @Mapping(target = "customerId", source = "customerId")
    PlaceOrderCommand toCommand(PlaceOrderRequest request, long customerId);

    OrderResponse toResponse(OrderResult result);
    OrderDetailResponse toDetail(OrderDetailView view);
}
```

Với những dự án nhỏ không muốn thêm thư viện, viết một factory method tĩnh trên Java 21 `record` (`OrderResponse.from(OrderResult)`) cũng rất gọn và an toàn.

- **Truy vấn đọc dùng JPQL Projection `record`:** màn hình danh sách đơn hàng chỉ cần 4 cột — đừng nạp cả cây entity rồi map sang DTO. Tạo repository chỉ đọc (áp dụng ISP từ [LSP và ISP](solid-lsp-isp)) trả thẳng `record`:

```java
public record OrderSummaryView(long id, Instant placedAt, OrderStatus status, long totalAmount) {}

public interface OrderQueryRepository extends Repository<OrderEntity, Long> {
    @Query("""
        select new vn.shopnow.order.OrderSummaryView(o.id, o.placedAt, o.status, o.totalAmount)
        from OrderEntity o
        where o.customerId = :customerId
        order by o.placedAt desc
        """)
    List<OrderSummaryView> summariesOf(long customerId, Pageable page);
}
```

- **Tách Query Service khi truy vấn đọc lấn át:** khi `OrderService` có 6 method ghi nhưng tới 25 method đọc báo cáo/màn hình, hãy tách thành **Command Service** (`PlaceOrderService`, `@Transactional`) và **Query Service** (`OrderQueryService`, `@Transactional(readOnly = true)`, dùng `OrderQueryRepository` trả projection). Cách tách nhẹ kiểu CQRS này vừa giữ SRP vừa mở đường chuyển luồng đọc sang DB replica sau này.

:::tip Kiểm chứng SQL thật không để lọt N+1
Trong `@DataJpaTest`, bật `datasource-proxy` (hoặc assert số lượng query qua `Statistics` của Hibernate) để khẳng định màn hình danh sách chỉ phát sinh đúng **1 câu `SELECT`**. Khi OSIV đã tắt, bất kỳ thao tác chạm vào quan hệ lazy nào ngoài transaction sẽ nổ fail ngay trên CI thay vì lén chạy N+1 trên production.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Service chỉ chuyển tiếp (Architecture Sinkhole)

- **Triệu chứng:** Hơn 70–80% method trong `OrderService` chỉ có đúng một dòng `return orderRepository.findById(id);` không có bất kỳ logic, kiểm tra quyền hay mapping nào.
- **Nguyên nhân:** Áp dụng strict layering cứng nhắc cho cả những màn hình tra cứu đơn giản hoặc ứng dụng thuần CRUD.
- **Cách phát hiện:** Rà các method trong tầng service chỉ làm nhiệm vụ pass-through sang repository.
- **Cách sửa:** Giữ pass-through nếu service đang đóng vai trò ranh giới `@Transactional(readOnly = true)` và kiểm tra phân quyền; nếu ứng dụng lớn với nhiều màn hình đọc thuần, tách `OrderQueryService` chuyên đọc projection (hoặc cân nhắc relaxed layering có kiểm soát chỉ cho read-only query repository).

### 4.2 Service gọi chéo nhau thành vòng (Spaghetti Service Layer)

- **Triệu chứng:** `OrderService` gọi `CustomerService`, `CustomerService` gọi `OrderService`; Spring Boot 2.6+ chặn startup với lỗi circular dependency.
- **Nguyên nhân:** Kiến trúc nhiều tầng chỉ vẽ ranh giới **ngang** (kỹ thuật), không vẽ ranh giới **dọc** (miền nghiệp vụ), nên các service cùng tầng tự do gọi chéo nhau.
- **Cách phát hiện:** Đồ thị phụ thuộc giữa các `@Service` rối chằng chịt hoặc ArchUnit báo cycle giữa các package nghiệp vụ.
- **Cách sửa:** Rút logic dùng chung ra service thứ ba, dùng sự kiện (`ApplicationEventPublisher`), và về dài hạn chuyển sang tổ chức ranh giới dọc kiểu [Modular Monolith](modular-monolith-spring-modulith).

### 4.3 Đặt `@Transactional` trên Controller hoặc gọi API ngoài trong transaction

- **Triệu chứng:** Connection pool PostgreSQL thường xuyên báo `HikariPool - Connection is not available` khi lưu lượng tăng, dù câu SQL rất nhanh.
- **Nguyên nhân:** Mở `@Transactional` ở controller hoặc gọi HTTP ra đối tác thanh toán/vận chuyển mất 2–5 giây ngay trong lúc đang giữ một DB connection.
- **Cách phát hiện:** Tìm `@Transactional` trong package `..web..` hoặc theo dõi metric `hikaricp.connections.usage` cùng trace OpenTelemetry.
- **Cách sửa:** Đặt `@Transactional` tại đúng method use case trong Service; tách lời gọi HTTP ngoài ra khỏi transaction (hoặc dùng mẫu Outbox / trạng thái trung gian `PENDING_PAYMENT`).

:::pitfall Nhận `@RequestBody OrderEntity` gây lỗ hổng Mass Assignment
Không chỉ chiều trả ra, chiều nhận vào dùng trực tiếp `@RequestBody OrderEntity` hoặc `@RequestBody UserEntity` cực kỳ nguy hiểm: chỉ cần client tự thêm `"role": "ADMIN"` hay `"discount": 999999` vào JSON, Jackson sẽ bind thẳng vào entity và `repository.save()` lưu luôn xuống DB. Request body luôn phải là một DTO `record` chỉ khai báo đúng các trường client được phép gửi.
:::

## 5. Trade-off và khi nào không dùng

Kiến trúc nhiều tầng là lựa chọn thực dụng số một cho phần lớn dự án Spring Boot khởi đầu, nhưng nó có hai giới hạn cấu trúc rõ rệt: **tầng nghiệp vụ vẫn phụ thuộc xuống persistence** (không có DIP hoàn toàn như [DIP, DI và IoC](solid-dip-di-ioc)) và **không ngăn service gọi chéo giữa các miền nghiệp vụ**.

| Tiêu chí | Layered Architecture | Hexagonal / Clean | Modular Monolith |
|---|---|---|---|
| **Trục phân chia** | Tầng kỹ thuật ngang (Web / Service / Persistence) | Trong / ngoài (Domain Core vs Adapter) | Miền nghiệp vụ dọc (Order, Payment, Inventory) |
| **Nghiệp vụ phụ thuộc JPA/DB?** | Có | Không (đảo phụ thuộc bằng Port/Adapter) | Tuỳ thiết kế bên trong từng module |
| **Chi phí boilerplate** | Thấp | Trung bình – Cao (nhiều mapper & port) | Trung bình |
| **Phù hợp nhất khi** | Ứng dụng vừa, nhiều CRUD, cần giao hàng nhanh | Domain phức tạp, sống lâu, cần test thuần không DB | Nhiều miền nghiệp vụ, nhiều team làm chung một repo |

**Khi nào KHÔNG cần nâng lên Hexagonal (giữ Layered là đủ):**
- Dịch vụ CRUD hoặc back-office nội bộ có luật nghiệp vụ mỏng — ép tách Domain Model thuần khỏi JPA Entity chỉ đẻ thêm code mapping vô ích. *(Tuy nhiên kể cả với CRUD nhỏ, vẫn nên dùng DTO ở biên API và tắt OSIV.)*

```text
Ứng dụng vừa, chủ yếu CRUD?            -> Layered + package by feature
Domain phức tạp, test không cần DB?    -> Hexagonal (Port/Adapter)
Nhiều miền, service gọi chéo giữa đội? -> Modular Monolith
Mọi app Spring Boot JPA              -> DTO, tx ở Service, OSIV=false
```

## 6. Checklist khi Review PR

Năm dấu hiệu bạn có thể kiểm tra ngay trên mọi PR Spring Boot theo kiến trúc nhiều tầng:

- **Controller có trả về hoặc nhận `@Entity` làm `@RequestBody` không?** Chặn ngay; yêu cầu dùng Request/Response DTO `record` và chỉ lấy `userId`/`customerId` từ security context.
- **`@Transactional` có đang nằm trên Controller hoặc kéo dài qua lời gọi HTTP/email không?** Yêu cầu chuyển ranh giới transaction về đúng method use case trong Service và đẩy tác vụ mạng ra ngoài.
- **Service có đang import `HttpServletRequest`, `ResponseEntity` hoặc DTO của tầng `web` không?** Nếu có, đề nghị tách sang `Command` / `Result` để Service tái dùng được cho job hoặc Kafka consumer.
- **Cấu hình `spring.jpa.open-in-view=false` đã bật chưa, và truy vấn màn hình danh sách có dùng projection chưa?** Tránh nạp cả entity kèm quan hệ lazy chỉ để hiển thị 4 cột.
- **PR có gọi ngược từ tầng dưới lên tầng trên, hay tạo vòng phụ thuộc giữa hai Service không?** Kiểm chứng bằng bộ test ArchUnit `layeredArchitecture()` trong CI.

## 7. Góc phỏng vấn

:::interview "Kiến trúc nhiều tầng trong Spring Boot gồm những tầng nào? Trách nhiệm, quy tắc gọi và vị trí đặt DTO ra sao?"
Ba tầng cốt lõi là **Web (Controller)**, **Application (Service)** và **Persistence (Repository)**, tuân theo nguyên tắc **chỉ gọi từ trên xuống, không gọi ngược, không vòng phụ thuộc**:

- **Controller:** ánh xạ HTTP, validate định dạng (`@Valid`), lấy danh tính từ security context, map Request/Response DTO và trả mã HTTP (`201`, `400`, `409`). Không chứa luật nghiệp vụ hay `@Transactional`.
- **Service:** một method một use case, giữ ranh giới `@Transactional`, thực thi luật nghiệp vụ và điều phối repository/client ngoài. Không biết HTTP hay `ResponseEntity` để cùng phục vụ REST, Kafka consumer và batch job.
- **Repository:** truy cập dữ liệu và truy vấn tối ưu (projection, `JOIN FETCH`), không chứa logic nghiệp vụ.
- **Vị trí DTO:** Request/Response DTO nằm ở tầng Web; Controller map sang `Command`, Service trả `Result`/`View` (không phải entity), Controller map sang Response DTO. Bảo vệ ranh giới bằng **ArchUnit `layeredArchitecture()`**.

**Follow-up hay gặp:**
- *"Package by layer và package by feature khác nhau thế nào?"* → Package by layer gom toàn bộ `controller/`, `service/`, `repository/` chung một chỗ nên mọi class phải `public` và khó scale khi có hàng chục tính năng. Package by feature gom theo miền (`order/`, `customer/`) với các tầng bên trong, giúp giữ cohesion cao, để được package-private và dễ tiến lên Modular Monolith.
- *"Validation nên đặt ở tầng nào?"* → Phân thành 3 lớp không thay thế nhau: Bean Validation ở Controller cho định dạng (trả 400 nhanh không chạm DB), luật nghiệp vụ ở Service/Domain (trả 409/422), và ràng buộc toàn vẹn (`UNIQUE`, `CHECK`, FK) ở Database để chặn mọi đường ghi lỗi.

**Bị trừ điểm:** để Service nhận/trả thẳng `ResponseEntity` hay API DTO, cho Controller gọi thẳng Repository tuỳ tiện mà không có quy ước, hoặc không giải thích được vì sao transaction phải nằm ở tầng Service.
:::

:::interview "Có nên trả JPA Entity trực tiếp ra Controller không? Mapping Entity sang DTO nên đặt ở tầng nào?"
**Không nên.** Entity là hợp đồng với database còn DTO là hợp đồng với client; trả entity ra API gây năm rủi ro nghiêm trọng: (1) **coupling schema với API** khiến đổi cột thành breaking change, (2) **lộ dữ liệu nhạy cảm** (`passwordHash`, `internalNote`), (3) **`LazyInitializationException` hoặc truy vấn N+1 ẩn** khi Jackson serialize quan hệ lazy, (4) **vòng lặp JSON hai chiều** phải vá bằng `@JsonIgnore`, và (5) **mass assignment** nếu nhận entity làm `@RequestBody`.

- **Mapping ở đâu:** với luồng đọc danh sách, dùng **projection `record`** (`select new ...`) ngay từ query để không phải nạp entity; với luồng ghi/chi tiết phức tạp, map Entity → `OrderResult` **bên trong transaction ở Service** (kết hợp `JOIN FETCH`/`@EntityGraph` nếu cần), rồi Controller map `OrderResult` → `OrderResponse` cho hợp đồng API.

**Follow-up hay gặp:**
- *"Open Session in View (OSIV) là gì và có nên tắt không?"* → OSIV (`spring.jpa.open-in-view=true` mặc định trong Spring Boot) giữ Hibernate Session và DB connection mở tới tận lúc render xong HTTP response. Nên **tắt (`false`)** ở mọi dự án production để tránh giữ connection quá lâu gây cạn pool và để lỗi truy cập lazy ngoài transaction lộ ra sớm trong test thay vì thành N+1 ẩn.
- *"Nên dùng MapStruct hay viết mapper tay?"* → MapStruct sinh code lúc biên dịch (hiệu năng như viết tay) và bật `unmappedTargetPolicy = ReportingPolicy.ERROR` giúp compiler bắt ngay lỗi quên map field mới — rất hợp với DTO nhiều trường. Với DTO ít trường hoặc muốn tối giản dependency, factory method tĩnh `record.from(...)` viết tay vẫn rõ ràng và đủ dùng.

**Bị trừ điểm:** thấy vòng lặp JSON liền dán `@JsonIgnore` lên Entity rồi tiếp tục trả thẳng Entity ra REST; hoặc giữ OSIV bật để "hết lỗi `LazyInitializationException`".
:::

## Key takeaways

- Kiến trúc nhiều tầng tách rõ HTTP (Controller), use case và ranh giới transaction (Service), và truy cập dữ liệu (Repository); chỉ gọi từ trên xuống.
- Entity là hợp đồng với database, DTO là hợp đồng với client — không trả Entity ra JSON và tuyệt đối không nhận Entity làm `@RequestBody`.
- Tắt `spring.jpa.open-in-view=false` ngay từ đầu; nạp đủ dữ liệu trong Service hoặc dùng JPQL projection `record` để tránh N+1 và cạn connection pool.
- Tổ chức package theo tính năng (với các tầng nằm bên trong) và khóa ranh giới bằng ArchUnit `layeredArchitecture()` trong CI.
- Layered hợp với ứng dụng nghiệp vụ vừa và CRUD; khi domain phức tạp hoặc nhiều team gọi chéo service, hãy nâng cấp sang Hexagonal hoặc Modular Monolith.
