---
id: art-layered-architecture-spring
slug: layered-architecture-spring
title: "Kiến trúc nhiều tầng trong Spring Boot: controller, service, repository"
summary: "Trách nhiệm từng tầng, quy tắc gọi giữa các tầng, một request đi qua controller, service, repository; DTO và mapping, ranh giới transaction, vì sao không trả entity ra controller, giới hạn của layered."
topic: solid-clean
subtopic: "Kiến trúc"
level: intermediate
readTimeMin: 23
tags: [layered-architecture, spring-boot, dto, transaction, open-session-in-view, archunit, mapstruct]
updatedAt: 2026-11-13
relatedQuestions: [q-solid-clean-18, q-solid-clean-19]
relatedArticles: [solid-dip-di-ioc, hexagonal-architecture-spring, modular-monolith-spring-modulith, spring-transactional]
---

Gần như mọi dự án Spring Boot bắt đầu với ba thư mục: `controller`, `service`, `repository`. Kiến trúc nhiều tầng (layered architecture) là cách tổ chức phổ biến nhất, dễ hiểu nhất, và cũng hay bị dùng sai nhất: entity JPA đi thẳng ra JSON, transaction mở từ controller, service gọi chéo nhau thành mạng nhện. Hiểu layered **đúng** là điều kiện để hiểu vì sao Hexagonal và modular monolith ra đời. Phỏng vấn Middle hay hỏi "trách nhiệm từng tầng" và "có nên trả entity ra controller không"; câu trả lời tốt đi kèm lý do kỹ thuật cụ thể, không chỉ là quy ước.

## 1. Tổng quan: kiến trúc nhiều tầng là gì và tại sao cần

Mục này trả lời: không có tầng thì code gặp vấn đề gì, và layered giải quyết tới đâu.

### 1.1 Vấn đề cần giải quyết

Phiên bản đầu của API đơn hàng **ShopNow** viết mọi thứ trong controller: đọc request, kiểm tra dữ liệu, gọi `EntityManager`, tính tiền, gửi email, trả entity `Order` ra JSON. Sau một năm:

- **Logic bị chép**: luồng đặt hàng từ web, từ app và từ API đối tác là ba controller với ba bản sao logic tính tiền.
- **API vô tình đổi theo database**: thêm cột `internal_note` vào bảng `orders` làm nó xuất hiện trong JSON trả cho khách. Đổi tên một field của entity làm ứng dụng di động phiên bản cũ hỏng.
- **Lỗi lazy loading ngẫu nhiên**: JSON trả về có lúc thiếu, có lúc lỗi `LazyInitializationException`, tuỳ việc một quan hệ đã được nạp hay chưa.
- **Transaction không rõ ràng**: không ai biết thao tác nào chạy trong cùng transaction với thao tác nào.

### 1.2 Kiến trúc nhiều tầng là gì

**Kiến trúc nhiều tầng** chia ứng dụng thành các **tầng ngang**, mỗi tầng một loại trách nhiệm, và quy định **tầng trên chỉ gọi tầng dưới**. Với ứng dụng Spring Boot điển hình:

```text
 [ Presentation ]  controller: HTTP, validation đầu vào, DTO request/response
        |
 [ Application / Service ]  điều phối use case, ranh giới transaction, luật nghiệp vụ
        |
 [ Persistence ]  repository: đọc ghi database, entity JPA
        |
     Database
```

Hình dung một nhà hàng: phục vụ (controller) nhận yêu cầu từ khách và trả món; bếp (service) quyết định chế biến thế nào; kho (repository) cất và lấy nguyên liệu. Phục vụ không vào kho lấy đồ, kho không ra bàn khách. Phép so sánh dừng ở chỗ: trong code, "phục vụ vào kho" chỉ là một lời gọi `repository.findById()` từ controller, nên ranh giới phải được giữ bằng quy tắc và công cụ.

### 1.3 Dùng để làm gì

- Tách **giao thức** (HTTP, JSON) khỏi **nghiệp vụ** để cùng một use case phục vụ nhiều kênh.
- Tách **hợp đồng API** (DTO) khỏi **cấu trúc lưu trữ** (entity) để mỗi bên đổi độc lập.
- Đặt **ranh giới transaction** ở một tầng rõ ràng.
- Test từng tầng riêng: controller với `@WebMvcTest`, repository với `@DataJpaTest`, service bằng unit test.

### 1.4 Vì sao chọn layered (và khi nào không)

| Kiến trúc | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Không chia tầng | Nhanh lúc đầu | Logic chép, API dính database | Prototype vài ngày |
| **Layered** | Dễ hiểu, công cụ và tài liệu sẵn, hợp CRUD | Nghiệp vụ phụ thuộc persistence; service phình to khi lớn | Phần lớn ứng dụng nghiệp vụ vừa |
| Hexagonal / Clean | Nghiệp vụ độc lập hạ tầng | Nhiều interface, mapping | Nghiệp vụ phức tạp, sống lâu |
| Modular monolith | Ranh giới theo nghiệp vụ | Cần kỷ luật module | Nhiều đội, nhiều miền nghiệp vụ |

**Khi nào layered không đủ:** nghiệp vụ phức tạp mà muốn test không cần database (cần DIP, xem [Hexagonal](hexagonal-architecture-spring)); ứng dụng nhiều miền nghiệp vụ mà các service gọi chéo nhau (cần module theo nghiệp vụ, xem [Modular monolith](modular-monolith-spring-modulith)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DIP, DI và IoC](solid-dip-di-ioc); về Spring: [REST API với Spring MVC](spring-mvc-rest-basics), [JPA cơ bản](spring-data-jpa-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: trách nhiệm và quy tắc gọi của từng tầng, một request đi qua các tầng, DTO và mapping, ranh giới transaction và lazy loading (có sơ đồ động), package theo tầng hay theo tính năng.
- **Mục 4**: viết lại API đặt hàng theo layered, mapping bằng MapStruct, projection cho truy vấn đọc, test từng tầng, luật ArchUnit.
- **Mục 5–6**: bẫy và giới hạn của layered.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Tầng (layer)** | Nhóm class cùng một loại trách nhiệm kỹ thuật | Controller, service, repository |
| **Strict layering** | Mỗi tầng chỉ gọi tầng **ngay dưới** | Controller không gọi repository |
| **Relaxed layering** | Tầng trên được gọi mọi tầng dưới | Controller gọi thẳng repository cho truy vấn đơn giản |
| **DTO** | Object chở dữ liệu qua ranh giới, không có hành vi | `PlaceOrderRequest`, `OrderResponse` |
| **Entity** | Class ánh xạ bảng database (JPA) | `OrderEntity` |
| **Projection** | Kiểu chỉ chứa các cột cần cho một truy vấn đọc | `OrderSummaryView` |
| **Open Session in View (OSIV)** | Giữ persistence context mở suốt request, tới khi render xong response | `spring.jpa.open-in-view` |
| **Sinkhole** | Request đi qua các tầng mà mỗi tầng chỉ chuyển tiếp, không làm gì | Service chỉ gọi `repository.findById()` |

**Mô hình tư duy:** mỗi tầng là một **lớp phiên dịch**. Controller dịch HTTP sang lời gọi use case; service dịch use case sang thao tác dữ liệu; repository dịch thao tác dữ liệu sang SQL. Không tầng nào nên biết "ngôn ngữ" của tầng cách nó hai bậc.

## 3. Cơ chế hoạt động

Mục này đi qua trách nhiệm của từng tầng, theo một request đi xuyên qua chúng, rồi đi sâu vào hai điểm hay sai nhất: DTO và ranh giới transaction.

### 3.1 Trách nhiệm và quy tắc gọi

| Tầng | Làm | Không làm | Phụ thuộc vào |
|---|---|---|---|
| Controller | Ánh xạ URL, đọc request, validate định dạng (`@Valid`), gọi một method service, ánh xạ kết quả sang response và mã HTTP | Luật nghiệp vụ, truy cập database, mở transaction | Service, DTO |
| Service | Điều phối use case, luật nghiệp vụ, ranh giới transaction, gọi repository và client ngoài | Biết HTTP (`HttpServletRequest`, mã trạng thái), biết JSON | Repository, entity hoặc domain object |
| Repository | Đọc ghi dữ liệu, truy vấn | Luật nghiệp vụ, gọi service | Entity, database |

Quy tắc gọi:

1. **Chỉ gọi xuống.** Repository không gọi service; service không gọi controller.
2. **Không gọi ngang tuỳ tiện.** Service A gọi service B được, nhưng vòng (A gọi B, B gọi A) là dấu hiệu ranh giới sai.
3. **Strict hay relaxed là lựa chọn của đội.** Strict (controller luôn đi qua service) giữ một chỗ cho transaction và kiểm tra quyền; relaxed cho phép controller đọc thẳng repository với truy vấn chỉ đọc đơn giản, đổi lại có hai đường truy cập dữ liệu. ShopNow chọn strict: mọi truy cập dữ liệu đi qua service.

**Hệ quả thực tế:** khi một class tầng dưới cần biết điều gì đó của tầng trên (repository cần biết người dùng hiện tại), đó là tín hiệu thông tin nên được truyền xuống qua tham số, không phải gọi ngược lên.

### 3.2 Một request đi qua các tầng

Sơ đồ dưới đây theo request `POST /orders` đi xuống và kết quả đi lên, kèm việc mỗi tầng làm:

```flow
title: POST /orders đi qua ba tầng, mỗi tầng một việc
actors: OrderController, PlaceOrderService, OrderRepository, PostgreSQL
OrderController -> OrderController: @Valid PlaceOrderRequest: thiếu địa chỉ thì trả 400 ngay | Kiểm tra định dạng, không cần chạm database.
OrderController -> PlaceOrderService: place(command) | Dịch DTO HTTP sang command của use case.
PlaceOrderService -> PlaceOrderService: mở transaction (proxy @Transactional) | Ranh giới transaction ở tầng service.
PlaceOrderService -> OrderRepository: findProductsByIds(...), kiểm tra tồn kho, tính tiền | Luật nghiệp vụ ở đây.
OrderRepository -> PostgreSQL: SELECT ... ; INSERT INTO orders ...
PostgreSQL --> OrderRepository: ok
PlaceOrderService -> PlaceOrderService: commit, trả OrderResult (không phải entity) | Transaction đóng trước khi ra khỏi service.
PlaceOrderService --> OrderController: OrderResult
OrderController --> OrderController: OrderResult -> OrderResponse, 201 Created + Location | Dịch kết quả sang hợp đồng API.
```

Hai điểm then chốt trong luồng: transaction **mở và đóng trong service**, và cái đi lên khỏi service là **kết quả đã nạp đủ** (DTO hoặc record), không phải entity còn liên kết với persistence context.

**Hệ quả thực tế:** đọc một controller tốt chỉ thấy ba việc: nhận, gọi một method, trả. Controller dài hơn vài chục dòng thường đang làm việc của service.

### 3.3 DTO và mapping: vì sao không trả entity ra controller

Entity và DTO trông giống nhau nhưng phục vụ hai **hợp đồng** khác nhau:

- **Entity** là hợp đồng với **database**: thay đổi khi schema thay đổi, có quan hệ lazy, có field nội bộ (`internalNote`, `version`).
- **DTO response** là hợp đồng với **client** (web, app di động phiên bản cũ, đối tác): phải ổn định, chỉ chứa thứ client được thấy.

Trả entity ra JSON gộp hai hợp đồng làm một, gây năm vấn đề:

1. **Lộ dữ liệu**: cột mới (`internal_note`, `cost_price`) tự xuất hiện trong API.
2. **API dính schema**: đổi tên cột hay tách bảng làm vỡ client.
3. **Lazy loading khi serialize**: Jackson gọi getter của quan hệ lazy sau khi transaction đã đóng (mục 3.4).
4. **Vòng lặp vô hạn**: quan hệ hai chiều (`Order` → `Customer` → `orders`) làm Jackson đệ quy tới tràn stack, trừ khi thêm annotation vá.
5. **Mass assignment ở chiều vào**: nhận entity làm request body cho phép client gửi field không được phép sửa (`status`, `totalAmount`).

Mapping nên đặt ở đâu: phổ biến nhất là **controller ánh xạ request DTO sang command**, **service trả kết quả** (record hoặc DTO của tầng ứng dụng), **controller ánh xạ kết quả sang response DTO**. Service không nhận và không trả DTO của HTTP, để cùng service phục vụ được consumer Kafka hay job.

**Hệ quả thực tế:** chi phí của DTO là code mapping; MapStruct (sinh code lúc biên dịch) hoặc `record` với method tĩnh `from(...)` giữ chi phí đó thấp (mục 4.3).

### 3.4 Ranh giới transaction và lazy loading

Transaction và persistence context của JPA có vòng đời gắn với tầng service. Sơ đồ dưới đây là lỗi kinh điển khi entity rời khỏi service:

```flow
title: Entity rời service, lazy loading nổ khi serialize JSON
actors: OrderController, OrderQueryService, Persistence context, Jackson
OrderController -> OrderQueryService: getOrder(1001)
OrderQueryService -> Persistence context: findById(1001) trong transaction readOnly | Quan hệ customer và lines là LAZY: chưa nạp.
Persistence context --> OrderQueryService: OrderEntity (customer là proxy)
OrderQueryService --> OrderController: trả thẳng OrderEntity | Transaction đóng, persistence context đóng.
OrderController -> Jackson: serialize OrderEntity
Jackson -> Persistence context: getCustomer().getName() | Jackson gọi getter của proxy lazy.
Persistence context -x Jackson: LazyInitializationException: no Session | Không còn session để nạp.
note: Với open-in-view=true thì không lỗi, nhưng mỗi getter là một SELECT và connection bị giữ suốt request
```

Spring Boot mặc định bật **Open Session in View** (`spring.jpa.open-in-view=true`) và in cảnh báo lúc khởi động. Khi bật, persistence context sống tới khi response được render xong, nên lỗi trên biến mất, nhưng: connection database bị giữ trong toàn bộ thời gian xử lý request (kể cả lúc render và gửi response), và mỗi quan hệ lazy được chạm khi serialize sinh thêm truy vấn (N+1), ngoài tầng service nên không ai thấy.

Cách đúng là tắt OSIV và để service trả về dữ liệu **đã nạp đủ** cho nhu cầu của use case: dùng `JOIN FETCH` hoặc `@EntityGraph` khi cần entity, hoặc tốt hơn với truy vấn đọc là **projection** chỉ lấy cột cần (mục 4.4).

**Hệ quả thực tế:** `spring.jpa.open-in-view=false` nên là cấu hình đầu tiên của mọi dự án mới; lỗi lazy loading lộ ra trong test thay vì thành truy vấn ẩn trên production.

### 3.5 Package theo tầng hay theo tính năng

Hai cách sắp xếp cùng một kiến trúc layered:

```text
 Package theo tầng                    Package theo tính năng (vẫn có tầng bên trong)
 controller/                          order/
   OrderController                      OrderController, PlaceOrderService, OrderRepository
   CustomerController                 customer/
 service/                               CustomerController, CustomerService, ...
   OrderService, CustomerService      shipping/
 repository/                            ...
   OrderRepository, ...
```

Theo tầng dễ bắt đầu, nhưng khi có 40 tính năng, mỗi thư mục chứa hàng trăm class không liên quan nhau, và mọi class phải `public` để tầng khác dùng được. Theo tính năng giữ những thứ thay đổi cùng nhau ở cạnh nhau (cohesion cao), cho phép để phần lớn class **package-private**, và là bước đầu tự nhiên tới modular monolith.

**Hệ quả thực tế:** ShopNow chuyển sang package theo tính năng khi số class vượt khoảng 100; tầng vẫn tồn tại nhưng nằm **bên trong** mỗi tính năng.

### 3.6 Kiểm tra dữ liệu ở tầng nào

Một đơn hàng hợp lệ phải qua ba loại kiểm tra, mỗi loại thuộc một tầng:

1. **Định dạng** (controller, Bean Validation): trường bắt buộc có mặt, số lượng là số dương, email đúng dạng. Không cần dữ liệu nào khác; lỗi trả 400 ngay, không chạm database.
2. **Nghiệp vụ** (service hoặc domain object): sản phẩm còn bán, đủ tồn kho, voucher còn hạn và khách đủ điều kiện. Cần dữ liệu từ repository; lỗi trả 409 hoặc 422 với mã lỗi nghiệp vụ.
3. **Toàn vẹn dữ liệu** (database): khoá ngoại, `UNIQUE`, `CHECK (quantity > 0)`. Đây là lớp cuối cùng, chặn cả dữ liệu đi vào từ job, script, hay bug ở tầng trên; vi phạm thành `DataIntegrityViolationException`.

Ba lớp không thay thế nhau: Bean Validation không kiểm tra được tồn kho; service có thể có lỗi; database không trả được thông báo thân thiện cho khách. Điều cần tránh là **lặp** cùng một kiểm tra nghiệp vụ ở controller và service với hai cách viết khác nhau.

**Hệ quả thực tế:** khi một quy tắc phải đúng tuyệt đối (mã đơn không trùng), luôn có ràng buộc database, kể cả khi service đã kiểm tra trước.

## 4. Sử dụng trong thực tế

Mục này viết lại API đặt hàng của ShopNow theo layered đúng cách, rồi thêm mapping, truy vấn đọc, test và luật kiến trúc.

### 4.1 Controller: chỉ nhận, gọi, trả

```java
@RestController
@RequestMapping("/api/orders")
class OrderController {
    private final PlaceOrderService placeOrder;
    private final OrderQueryService queries;
    private final OrderWebMapper mapper;

    OrderController(PlaceOrderService placeOrder, OrderQueryService queries, OrderWebMapper mapper) {
        this.placeOrder = placeOrder; this.queries = queries; this.mapper = mapper;
    }

    @PostMapping
    ResponseEntity<OrderResponse> place(@Valid @RequestBody PlaceOrderRequest request,
                                       @AuthenticationPrincipal ShopUser user) {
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
    String voucherCode) {}
```

Ba điểm quyết định:

- **`customerId` lấy từ người dùng đã xác thực**, không từ request body: client không gửi được đơn thay người khác. Đây là lý do request DTO không bao giờ là entity.
- **Validation định dạng ở controller** (`@NotEmpty`, `@Valid` lồng nhau); validation nghiệp vụ (còn hàng, voucher hợp lệ) ở service.
- **201 Created kèm `Location`**: chi tiết HTTP nằm trọn ở controller.

### 4.2 Service: ranh giới transaction và luật nghiệp vụ

```java
@Service
public class PlaceOrderService {
    private final OrderRepository orders;
    private final ProductRepository products;
    private final DiscountCalculator discounts;

    // constructor injection lược bớt

    @Transactional
    public OrderResult place(PlaceOrderCommand command) {
        Map<Long, ProductEntity> found = products.findAllByIdIn(command.productIds()).stream()
            .collect(Collectors.toMap(ProductEntity::getId, p -> p));
        if (found.size() != command.productIds().size()) throw new UnknownProductException(command.productIds());

        OrderEntity order = OrderEntity.create(command.customerId(), command.shippingAddress());
        command.lines().forEach(l -> order.addLine(found.get(l.productId()), l.quantity()));
        order.applyDiscount(discounts.bestDiscountFor(order));
        orders.save(order);

        return OrderResult.from(order);           // nạp đủ, không còn phụ thuộc persistence context
    }
}
```

Điểm quyết định: `findAllByIdIn` lấy mọi sản phẩm trong **một** truy vấn thay vì gọi `findById` trong vòng lặp (N+1). `OrderResult.from(order)` chạy **trong** transaction nên mọi quan hệ cần thiết được nạp an toàn. Gọi cổng thanh toán ở luồng này cần cân nhắc riêng: không nên giữ transaction database trong lúc chờ API ngoài (xem bài [`@Transactional`](spring-transactional)).

### 4.3 Mapping bằng MapStruct

MapStruct sinh code mapping lúc biên dịch (không dùng reflection lúc chạy), và **báo lỗi biên dịch** khi một field đích không được ánh xạ nếu cấu hình `unmappedTargetPolicy = ERROR`:

```java
@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
interface OrderWebMapper {
    @Mapping(target = "customerId", source = "customerId")
    PlaceOrderCommand toCommand(PlaceOrderRequest request, long customerId);

    OrderResponse toResponse(OrderResult result);
    OrderDetailResponse toDetail(OrderDetailView view);
}
```

Cấu hình `ERROR` biến sự cố "thêm field vào response nhưng quên ánh xạ" (client nhận `null` âm thầm) thành lỗi biên dịch. Với dự án không muốn thêm thư viện, `record` với method tĩnh viết tay là đủ:

```java
public record OrderResponse(long id, String status, long total, String currency) {
    static OrderResponse from(OrderResult r) {
        return new OrderResponse(r.id(), r.status().name(), r.total().amount(), r.total().currency());
    }
}
```

### 4.4 Truy vấn đọc bằng projection

Màn hình "đơn hàng của tôi" chỉ cần mã đơn, ngày, trạng thái, tổng tiền. Nạp entity với mọi quan hệ là lãng phí; projection lấy đúng cột cần, và không có quan hệ lazy nào để nổ:

```java
public interface OrderQueryRepository extends Repository<OrderEntity, Long> {
    @Query("""
        select new vn.shopnow.order.OrderSummaryView(o.id, o.placedAt, o.status, o.totalAmount)
        from OrderEntity o where o.customerId = :customerId order by o.placedAt desc""")
    List<OrderSummaryView> summariesOf(long customerId, Pageable page);
}

public record OrderSummaryView(long id, Instant placedAt, OrderStatus status, long totalAmount) {}
```

```properties
spring.jpa.open-in-view=false
```

Cách kiểm chứng: bật log SQL trong test (`spring.jpa.show-sql=true` hoặc tốt hơn là đếm truy vấn bằng thư viện như datasource-proxy) và khẳng định trang danh sách sinh đúng **một** câu `SELECT`; với OSIV đã tắt, mọi truy cập lazy ngoài service lộ ra thành lỗi trong test thay vì truy vấn ẩn.

### 4.5 Test từng tầng

Mỗi tầng có kiểu test riêng, nhanh và tập trung:

| Tầng | Test | Thay thế |
|---|---|---|
| Controller | `@WebMvcTest(OrderController.class)`: mapping URL, validation, mã HTTP, JSON | Service bằng `@MockitoBean` (Spring Boot 3.4+; trước đó `@MockBean`) |
| Service | Unit test thuần, hoặc `@DataJpaTest` + service khi luật gắn với truy vấn | Repository bằng bản giả, hoặc database thật qua Testcontainers |
| Repository | `@DataJpaTest` với PostgreSQL thật (Testcontainers) | Không thay: đây là nơi kiểm tra SQL thật |
| Toàn bộ | Vài `@SpringBootTest` cho luồng chính | Hạ tầng ngoài bằng WireMock |

Một test controller điển hình kiểm tra hợp đồng HTTP, không kiểm tra nghiệp vụ:

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean PlaceOrderService placeOrder;
    @MockitoBean OrderQueryService queries;
    @MockitoBean OrderWebMapper mapper;

    @Test
    void rejectsOrderWithoutLines() throws Exception {
        mvc.perform(post("/api/orders").contentType(APPLICATION_JSON)
                .content("{\"lines\": [], \"shippingAddress\": {\"street\": \"1 Lê Lợi\"}}"))
           .andExpect(status().isBadRequest());
        verifyNoInteractions(placeOrder);            // validation chặn trước khi tới service
    }
}
```

### 4.6 Giữ quy tắc tầng bằng ArchUnit

ArchUnit có sẵn API cho kiến trúc nhiều tầng:

```java
@ArchTest
static final ArchRule layers = layeredArchitecture().consideringAllDependencies()
    .layer("Controller").definedBy("..order.web..")
    .layer("Service").definedBy("..order.service..")
    .layer("Persistence").definedBy("..order.persistence..")
    .whereLayer("Controller").mayNotBeAccessedByAnyLayer()
    .whereLayer("Service").mayOnlyBeAccessedByLayers("Controller")
    .whereLayer("Persistence").mayOnlyBeAccessedByLayers("Service");
```

Luật này chặn controller gọi thẳng repository (strict layering) và chặn repository gọi ngược service. Một luật bổ sung hữu ích: không class nào trong package `web` được trả về kiểu có annotation `@Entity`, để entity không bao giờ rò ra API.

Cách kiểm chứng: thêm tạm một dòng `orderRepository.findAll()` vào controller và chạy bộ test; build phải đỏ với thông báo chỉ rõ vi phạm và đường phụ thuộc.

**Biến thể khi điều kiện khác đi:** đội chọn relaxed layering thì đổi dòng `Persistence` thành `mayOnlyBeAccessedByLayers("Service", "Controller")` và giới hạn controller chỉ dùng repository truy vấn (`OrderQueryRepository`); ứng dụng chuyển sang package theo tính năng thì định nghĩa tầng bằng pattern `..web..`, `..service..` trong mỗi tính năng.

### 4.7 Lỗi đi qua các tầng: mỗi tầng một việc

Service ném exception nghiệp vụ, không biết HTTP; một chỗ duy nhất ở tầng web đổi exception thành response. Nhờ vậy cùng `PlaceOrderService` dùng được cho REST, consumer Kafka và job, mỗi nơi tự quyết định cách báo lỗi.

```java
public class OutOfStockException extends RuntimeException {        // tầng service: không có mã HTTP
    private final List<Long> productIds;
    public OutOfStockException(List<Long> productIds) {
        super("Hết hàng: " + productIds); this.productIds = List.copyOf(productIds);
    }
    public List<Long> productIds() { return productIds; }
}

@RestControllerAdvice(basePackages = "vn.shopnow.order.web")
class OrderApiErrors {                                               // tầng web: dịch sang HTTP
    @ExceptionHandler(OutOfStockException.class)
    ProblemDetail outOfStock(OutOfStockException e) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "Một số sản phẩm đã hết hàng");
        p.setProperty("code", "OUT_OF_STOCK");
        p.setProperty("productIds", e.productIds());
        return p;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        ProblemDetail p = ProblemDetail.forStatus(HttpStatus.BAD_REQUEST);
        p.setProperty("errors", e.getBindingResult().getFieldErrors().stream()
            .map(f -> Map.of("field", f.getField(), "message", String.valueOf(f.getDefaultMessage()))).toList());
        return p;
    }
}
```

Ba điểm quyết định:

- **`code` ổn định** (`OUT_OF_STOCK`) trong response để client xử lý theo mã, không theo câu chữ có thể đổi.
- **`basePackages`** giới hạn advice cho API đơn hàng; nếu ứng dụng có nhiều API với định dạng lỗi khác nhau, mỗi API một advice.
- **Consumer Kafka** gọi cùng service sẽ bắt `OutOfStockException` và chuyển message sang hàng đợi lỗi (dead letter) thay vì trả 409; logic nghiệp vụ không đổi.

Cách kiểm chứng: test `@WebMvcTest` với service giả ném `OutOfStockException`, khẳng định mã 409, `code` và danh sách sản phẩm trong JSON.

### 4.8 Khi truy vấn đọc lấn át: tách query service

Sau một thời gian, `OrderService` của ShopNow có 6 method ghi và 23 method đọc phục vụ màn hình, báo cáo, xuất file. Các method đọc kéo theo nhiều phụ thuộc (repository truy vấn, bộ định dạng), làm class phình to và mọi thay đổi màn hình đều chạm vào class chứa luật đặt hàng.

Cách tách thực dụng trong khuôn khổ layered:

1. **Command service** (`PlaceOrderService`, `CancelOrderService`): ghi dữ liệu, có `@Transactional`, chứa luật nghiệp vụ, làm việc với entity.
2. **Query service** (`OrderQueryService`): chỉ đọc, `@Transactional(readOnly = true)`, trả projection, không đụng entity để sửa.
3. **Repository tách tương ứng**: `OrderRepository` (ghi) và `OrderQueryRepository` (chỉ đọc, kế thừa `Repository<T, ID>` với các truy vấn projection), như cách tách interface ở bài [LSP và ISP](solid-lsp-isp).

Hai phía thay đổi vì lý do khác nhau (luật nghiệp vụ và nhu cầu hiển thị), nên tách chúng là áp dụng SRP. Query service còn mở đường cho việc định tuyến truy vấn đọc sang replica sau này mà không ảnh hưởng phía ghi.

**Biến thể:** khi màn hình cần dữ liệu tổng hợp từ nhiều module, query service có thể đọc từ một bảng hoặc view được dựng sẵn cho việc đọc thay vì join nhiều bảng lúc chạy; đây là bước tiến tới CQRS đầy đủ, chỉ đáng làm khi truy vấn đọc thật sự là điểm nghẽn.

## 5. Bẫy thường gặp và sự cố

### 5.1 Service chỉ chuyển tiếp (sinkhole)

- **Triệu chứng:** đa số method service chỉ gọi đúng một method repository và trả về.
- **Nguyên nhân:** strict layering áp cho cả truy vấn đọc đơn giản.
- **Cách phát hiện:** đếm tỉ lệ method service chỉ có một dòng gọi repository.
- **Cách sửa:** chấp nhận ở mức hợp lý (một chỗ cho kiểm tra quyền, transaction); nếu tỉ lệ rất cao, cân nhắc relaxed layering cho truy vấn đọc, hoặc tách truy vấn đọc thành query service riêng.

### 5.2 Service gọi chéo nhau thành vòng

- **Triệu chứng:** `OrderService` gọi `CustomerService`, `CustomerService` gọi `OrderService`; Spring báo lỗi vòng phụ thuộc lúc khởi động (mặc định từ Spring Boot 2.6).
- **Nguyên nhân:** các tầng ngang không nói gì về ranh giới **nghiệp vụ**; service của mọi miền cùng nằm một tầng và gọi nhau tự do.
- **Cách sửa:** tách logic dùng chung ra service thứ ba, hoặc dùng sự kiện; về lâu dài, tổ chức theo module nghiệp vụ.

### 5.3 Transaction mở ở controller

- **Triệu chứng:** `@Transactional` trên method controller, gọi nhiều service và API ngoài trong một transaction dài.
- **Nguyên nhân:** muốn "gom" nhiều thao tác cho tiện.
- **Cách sửa:** một use case một method service có transaction; controller không có `@Transactional`.

:::pitfall Entity làm request body
Nhận `@RequestBody OrderEntity` cho phép client gửi `status: "PAID"` hay `totalAmount: 1000` và được lưu thẳng nếu code gọi `save()`. Request luôn là DTO chỉ chứa field client được phép gửi.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Layered | Hexagonal | Modular monolith |
|---|---|---|---|
| Chia theo | Loại trách nhiệm kỹ thuật | Trong/ngoài (nghiệp vụ/hạ tầng) | Miền nghiệp vụ |
| Nghiệp vụ phụ thuộc database | Có | Không (DIP) | Tuỳ kiến trúc bên trong module |
| Độ phức tạp | Thấp | Trung bình | Trung bình |
| Rủi ro khi lớn | Service phình, gọi chéo | Mapping nhiều | Ranh giới module sai |

```text
Ứng dụng nghiệp vụ vừa, nhiều CRUD?                     -> layered, package theo tính năng
Nghiệp vụ phức tạp, muốn test không cần database?        -> Hexagonal (port/adapter)
Nhiều miền nghiệp vụ, nhiều đội, service gọi chéo?       -> modular monolith
Luôn luôn                                                -> DTO ở biên API, transaction ở service, OSIV tắt
```

## 7. Góc phỏng vấn

:::interview "Kiến trúc nhiều tầng: trách nhiệm từng tầng, tầng nào được gọi tầng nào, DTO đặt ở đâu?"
Controller: HTTP, validation định dạng, ánh xạ DTO, mã trạng thái. Service: điều phối use case, luật nghiệp vụ, ranh giới transaction. Repository: đọc ghi dữ liệu. Chỉ gọi xuống, không vòng; strict hay relaxed là lựa chọn của đội. DTO request/response thuộc tầng web; controller ánh xạ sang command, service trả kết quả không phải entity, controller ánh xạ sang response. Điểm cộng: nêu package theo tính năng và luật ArchUnit. Bị trừ điểm: "service gọi repository" mà không nói được vì sao transaction ở service.
:::

:::interview "Có nên trả entity JPA ra controller không? Mapping ở tầng nào?"
Không. Entity là hợp đồng với database, DTO là hợp đồng với client; gộp làm một gây lộ dữ liệu, API vỡ khi đổi schema, `LazyInitializationException` hoặc N+1 ẩn khi serialize, vòng lặp quan hệ hai chiều, và mass assignment nếu nhận entity làm request. Tắt Open Session in View, service trả kết quả đã nạp đủ hoặc projection, controller ánh xạ sang response DTO (MapStruct với `unmappedTargetPolicy = ERROR` hoặc `record.from`).
:::

## Key takeaways

- Layered chia theo trách nhiệm kỹ thuật: controller lo HTTP, service lo use case và transaction, repository lo dữ liệu; chỉ gọi xuống.
- Entity là hợp đồng với database, DTO là hợp đồng với client; không trả entity ra API, không nhận entity làm request.
- Transaction mở và đóng trong service; tắt Open Session in View và trả về dữ liệu đã nạp đủ hoặc projection.
- Package theo tính năng với tầng bên trong giữ cohesion cao khi ứng dụng lớn dần.
- Layered không giữ nghiệp vụ độc lập với database và không nói gì về ranh giới nghiệp vụ; đó là việc của Hexagonal và modular monolith.
