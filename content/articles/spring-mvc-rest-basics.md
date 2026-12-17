---
id: art-spring-mvc-rest-basics
slug: spring-mvc-rest-basics
title: "Xây REST API với Spring MVC: DispatcherServlet, validation và xử lý lỗi"
summary: "Đường đi của HTTP request qua Filter và DispatcherServlet, viết controller REST chuẩn mã HTTP với DTO và @Valid, xử lý lỗi ProblemDetail, chống tạo đơn trùng bằng Idempotency-Key và test bằng @WebMvcTest."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 18
tags: [spring-mvc, rest, dispatcherservlet, validation, dto, controlleradvice]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-08, q-spring-09]
relatedArticles: [spring-boot-basics, spring-boot-testing, spring-concurrency-models, spring-rest-client, spring-realtime-sse-websocket, spring-validation, spring-file-upload-download]
---

Viết một endpoint Spring Boot trả về JSON chỉ tốn năm phút, nhưng giữ cho API đó sạch sẽ dưới tải thật và dễ tích hợp với mobile hay đối tác lại là chuyện khác. Chỉ cần thiếu `@Valid`, trả thẳng entity JPA hay nuốt exception rồi trả HTTP 200 là hệ thống sớm muộn cũng dính bug dữ liệu hoặc lộ thông tin nhạy cảm. Bài này đi thẳng vào luồng chạy bên trong `DispatcherServlet`, cách thiết kế controller/DTO/error handler chuẩn Spring Boot 3.x và các điểm hay bị xoáy nhất khi review PR lẫn phỏng vấn.

*(Đã quen cấu trúc cơ bản của Spring MVC? Bạn có thể nhảy thẳng sang Mục 2 để xem sơ đồ luồng `DispatcherServlet` & giới hạn Tomcat, hoặc Mục 3 cho phần `ProblemDetail`, `Idempotency-Key` và `@WebMvcTest`.)*

## 1. Tổng quan: bài toán và bản chất của Spring MVC

### 1.1 Vấn đề thực tế trên production

API đặt hàng đời đầu của **ShopNow** chạy được trên local, nhưng vừa mở cho app mobile và đối tác là phát sinh liên tiếp bốn sự cố:

- **Dữ liệu bẩn chui thẳng xuống DB:** Client gửi `quantity: -5` vẫn tạo đơn thành công; hàm trừ kho `stock - (-5)` vô tình **cộng thêm** tồn kho.
- **Trả HTTP 200 cho lỗi nghiệp vụ:** Đơn hết hàng vẫn trả `200 OK` kèm body `{"success": false}`. App mobile kiểm tra mã 200 trước nên báo khách "Đặt hàng thành công", còn dashboard giám sát ghi nhận tỷ lệ lỗi 0%.
- **Format lỗi mỗi nơi một kiểu:** Endpoint này trả chuỗi plain text, endpoint kia trả JSON tự chế, gặp sai URL hay sai JSON lại văng nguyên trang HTML mặc định của Tomcat.
- **Lộ dữ liệu và sập JSON:** `GET /customers/{id}` trả thẳng JPA `@Entity Customer`, lộ luôn cột `passwordHash`; thậm chí có request nổ `StackOverflowError` do quan hệ hai chiều `Customer ↔ Order` lặp vô hạn khi serialize.

### 1.2 Spring MVC là gì và đứng ở đâu trong hệ thống

**Spring MVC** là web framework chạy trên nền **Servlet API** (bên trong Tomcat hoặc Jetty nhúng của Spring Boot). Mọi request HTTP đi vào ứng dụng đều hội tụ về một servlet trung tâm duy nhất là **`DispatcherServlet`** — thành phần nhận request, nhờ **`HandlerMapping`** tìm đúng method controller, nhờ **`HttpMessageConverter`** chuyển đổi JSON ↔ Java object, chạy **Bean Validation** (`jakarta.validation`) và cuối cùng giao lỗi (nếu có) cho `@RestControllerAdvice`.

Trong kiến trúc backend, hãy giữ một **mô hình tư duy cố định**: controller chỉ là **cửa ngõ biên dịch giao thức HTTP**. Nó nhận DTO đã kiểm tra, gọi service xử lý nghiệp vụ và chọn mã HTTP/header phù hợp — tuyệt đối không chứa logic tính giá, trừ kho hay `@Transactional`.

```text
Client --HTTP--> Tomcat (thread pool) --> Servlet Filter (Security)
                                                  |
                                          DispatcherServlet
                                                  |
                  HandlerMapping + HandlerInterceptor + HandlerAdapter
                  (Jackson JSON <-> DTO, @Valid, gọi Controller)
                                                  |
                                     Service / Repository
```

Spring MVC được dùng phổ biến nhất cho bốn bài toán:
- Xây dựng REST API JSON cho web, app mobile và giao tiếp nội bộ giữa các service.
- Chuẩn hoá kiểm tra đầu vào ở ngay lớp cửa bằng annotation khai báo.
- Gom xử lý ngoại lệ về một đầu mối theo chuẩn **RFC 9457 (`ProblemDetail`)**.
- Chen xử lý cắt ngang (xác thực, logging, CORS, đo thời gian theo endpoint) đúng tầng qua **Servlet Filter** và **`HandlerInterceptor`**.

## 2. Kiến trúc và cơ chế hoạt động

### 2.1 Đường đi của một HTTP request qua `DispatcherServlet`

Khi app ShopNow gửi `POST /orders`, request đi qua 10 bước tuần tự trên **cùng một thread của Tomcat**. Sơ đồ dưới đây thể hiện cả nhánh xử lý thành công lẫn nhánh bị chặn khi dữ liệu đầu vào sai:

```flow
title: Luồng xử lý POST /orders qua Filter và DispatcherServlet
actors: Client, Filter/Security, DispatcherServlet, Controller/Advice
Client -> Filter/Security: POST /orders (JSON + Bearer token) | Tomcat lấy 1 thread từ pool (mặc định tối đa 200).
Filter/Security -> DispatcherServlet: xác thực hợp lệ, đi tiếp | Nếu token sai, Filter chặn ngay và trả 401.
DispatcherServlet -> DispatcherServlet: HandlerMapping tìm OrderController.create() | Không khớp URL -> 404; sai HTTP method -> 405.
DispatcherServlet -> DispatcherServlet: Interceptor.preHandle -> Jackson đọc DTO -> @Valid | Sai JSON -> 400; sai @Valid -> MethodArgumentNotValidException.
DispatcherServlet -> Controller/Advice: gọi OrderController.create(req) | Chỉ chạy khi DTO đã hợp lệ.
Controller/Advice -> Controller/Advice: gọi OrderService.placeOrder()
Controller/Advice --> DispatcherServlet: ResponseEntity 201 + OrderResponse
DispatcherServlet --> Client: Jackson ghi JSON + header Location | Chạy afterCompletion, qua Filter rồi trả thread về pool.
note: Nhánh lỗi: request gửi quantity = -5
DispatcherServlet -x Controller/Advice: chuyển MethodArgumentNotValidException | HandlerExceptionResolver tìm @ExceptionHandler khớp.
Controller/Advice --> Client: 400 Bad Request + ProblemDetail (errors[]) | Controller không bao giờ được gọi.
```

Các chi tiết nội bộ phía sau sơ đồ giúp bạn giải thích đúng nguyên nhân của hầu hết mã lỗi 4xx:

1. **Tìm handler (`RequestMappingHandlerMapping`):** Lúc khởi động, Spring quét toàn bộ `@RequestMapping` (gồm `@GetMapping`, `@PostMapping`...) và dựng bảng tra gồm URL, HTTP method, `consumes`, `produces`. Hai method khai báo trùng nhau làm ứng dụng fail ngay lúc startup với `Ambiguous mapping`. Nếu nhiều mẫu cùng khớp, mẫu cụ thể hơn thắng (`/orders/export` thắng `/orders/{id}`). Lưu ý nâng cấp: từ **Spring Framework 6**, `/orders/` (có dấu `/` cuối) **không còn** tự động khớp với `/orders`.
2. **Chuyển đổi body (`HttpMessageConverter`):** Spring dựa vào header `Content-Type` để chọn converter đọc body (gửi `text/plain` vào endpoint chỉ nhận JSON sẽ nhận **415 Unsupported Media Type**), và dựa vào `Accept` để ghi response (không có định dạng chung nhận **406 Not Acceptable**). Với JSON, Boot cấu hình sẵn bean `ObjectMapper` có hai mặc định quan trọng: bỏ qua field lạ client gửi thừa (`FAIL_ON_UNKNOWN_PROPERTIES=false`) và xuất ngày giờ dạng chuỗi ISO-8601 thay vì timestamp số.
3. **`@RestController` và `HandlerAdapter`:** `@RestController` thực chất là `@Controller` ghép thêm `@ResponseBody`, báo cho `HandlerAdapter` ghi thẳng giá trị trả về vào response body qua `HttpMessageConverter` thay vì tìm file view HTML.
4. **Filter và `HandlerInterceptor`:** **Filter** thuộc đặc tả Servlet, chạy *trước* `DispatcherServlet` nên chặn được mọi request (kể cả file tĩnh hay URL 404) — đây là nơi **Spring Security** hoạt động — nhưng không biết method controller nào sẽ chạy. **`HandlerInterceptor`** thuộc Spring MVC, chạy sau khi `HandlerMapping` tìm ra handler (`preHandle`, `postHandle`, `afterCompletion`), nên biết chính xác method/annotation nào đang phục vụ.

### 2.2 Ý nghĩa mã HTTP, phương thức và bài toán `POST` tạo đơn trùng

Client, load balancer và hệ thống giám sát đều ra quyết định tự động dựa trên mã trạng thái và HTTP method:

- **Mã HTTP chuẩn:** `200 OK` (đọc/cập nhật có body), `201 Created` kèm header `Location` (tạo mới), `204 No Content` (xoá/cập nhật không body), `400 Bad Request` (sai cú pháp hoặc validation), `401`/`403` (chưa đăng nhập / thiếu quyền), `404 Not Found`, `409 Conflict` hoặc `422 Unprocessable Entity` (xung đột trạng thái nghiệp vụ như hết hàng), `500` (lỗi hệ thống không lường trước).
- **An toàn (safe) và Idempotent:** `GET` vừa an toàn (không đổi dữ liệu) vừa **idempotent** (gọi 1 lần hay nhiều lần trạng thái cuối như nhau); `PUT` và `DELETE` idempotent nhưng không an toàn; `PATCH` không bắt buộc idempotent; còn **`POST` không an toàn và không idempotent**.

Vì `POST` không idempotent, khi mạng chập chờn làm client không nhận được response rồi bấm "Đặt hàng" lần hai, server sẽ tạo hai đơn hàng. Cách giải quyết chuẩn là bắt client gửi header **`Idempotency-Key`** (UUID sinh cho từng lần bấm nút) và server khoá duy nhất theo cặp `(key, customer_id)`.

### 2.3 Giới hạn xử lý đồng thời của Tomcat nhúng

Thread của Tomcat bị **giữ suốt vòng đời request**, kể cả khi service chỉ đang ngồi chờ database hay cổng thanh toán trả lời. Dưới đây là các tham số mặc định của Tomcat trong Spring Boot 3.x:

| Tham số cấu hình | Mặc định | Ý nghĩa vận hành |
|---|---|---|
| `server.tomcat.threads.max` | `200` | Số request được xử lý song song tối đa |
| `server.tomcat.max-connections` | `8192` | Số kết nối TCP mở đồng thời (gồm cả keep-alive) |
| `server.tomcat.accept-count` | `100` | Hàng đợi OS khi đã chạm trần `max-connections` |
| `server.tomcat.connection-timeout` | `60s` (Tomcat mặc định) | Thời gian tối đa chờ đọc dữ liệu request |

Nếu cổng thanh toán bị treo 10 giây và có 200 request đặt hàng đang chờ, toàn bộ thread pool sẽ bị chiếm sạch — kéo mọi endpoint khác (kể cả health check hay xem lịch sử đơn) phải xếp hàng chờ theo. Vì vậy mọi lời gọi ra ngoài trên thread MVC bắt buộc phải có timeout cứng, kết hợp bulkhead hoặc chuyển sang virtual thread (xem [Mô hình đồng thời trong Spring](spring-concurrency-models)).

## 3. Triển khai thực tế và kiểm thử

Các đoạn code dưới đây viết lại API đặt hàng ShopNow trên Java 21 / Spring Boot 3.4+, khắc phục triệt để bốn sự cố ở Mục 1.1.

### 3.1 Tách DTO bằng Java `record` và chặn dữ liệu sai với `@Valid`

Tạo request/response bằng `record` riêng tách biệt hoàn toàn khỏi `@Entity`. Nhớ thêm dependency `spring-boot-starter-validation` để Hibernate Validator chạy:

```java
public record CreateOrderRequest(
        @NotNull Long customerId,
        @NotEmpty @Size(max = 50) List<@Valid Line> lines,
        @Size(max = 20) String voucherCode) {

    public record Line(
            @NotBlank String sku,
            @Min(1) @Max(99) int quantity) {}
}

public record OrderResponse(String id, String status, long totalVnd, Instant createdAt) {
    static OrderResponse from(Order o) {
        return new OrderResponse(
                o.id().value(), o.status().name(), o.totalVnd(), o.createdAt());
    }
}
```

Đặt `@Valid` ngay trên kiểu phần tử `List<@Valid Line>` là điểm rất hay bị quên: nếu thiếu, Spring chỉ kiểm tra list không rỗng mà bỏ qua toàn bộ ràng buộc `sku` và `quantity` bên trong từng dòng. Với tham số đơn như `@PathVariable` hay `@RequestParam` (ví dụ `@Min(1) int page`), từ **Spring Framework 6.1** (Boot 3.2+), bạn chỉ cần đặt annotation trực tiếp lên tham số mà không cần gắn `@Validated` lên class controller như các bản cũ (xem chi tiết ở [Validation trong Spring](spring-validation)).

### 3.2 Controller mỏng, mã HTTP chuẩn và `Idempotency-Key`

Controller chỉ nhận dữ liệu, gọi service và trả mã HTTP chuẩn (`201 Created` + header `Location`). Ngoại lệ nghiệp vụ để service ném ra cho lớp advice xử lý:

```java
@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderService orders;

    public OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> create(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 64) String key,
            @Valid @RequestBody CreateOrderRequest req) {
        Order order = orders.placeOrderOnce(key, req);
        URI location = URI.create("/orders/" + order.id().value());
        return ResponseEntity.created(location).body(OrderResponse.from(order));
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable String id) {
        return OrderResponse.from(orders.findById(id));
    }

    @GetMapping
    public List<OrderResponse> list(
            @RequestParam Long customerId,
            @RequestParam(defaultValue = "0") @Min(0) int page) {
        return orders.findByCustomer(customerId, page).stream()
                .map(OrderResponse::from)
                .toList();
    }
}
```

Ở tầng service, xử lý chống tạo đơn trùng dựa trên ràng buộc duy nhất ở database:

```java
@Transactional
public Order placeOrderOnce(String key, CreateOrderRequest req) {
    String hash = hashRequest(req);
    Optional<IdempotencyRecord> existing = idempotencyRepo.findByKeyAndCustomerId(key, req.customerId());
    if (existing.isPresent()) {
        if (!existing.get().requestHash().equals(hash)) {
            throw new IdempotencyPayloadMismatchException("Trùng khóa nhưng khác nội dung");
        }
        return orderRepo.findById(existing.get().orderId()).orElseThrow();
    }
    Order order = placeOrder(req);
    // Bảng idempotency_records có ràng buộc UNIQUE (key, customer_id)
    idempotencyRepo.save(new IdempotencyRecord(key, req.customerId(), hash, order.id()));
    return order;
}
```

Ba lưu ý quan trọng cho `Idempotency-Key` trên production:
- **Chống race condition đồng thời:** Hai request giống hệt nhau tới cùng mili giây đều có thể đi qua `findByKeyAndCustomerId` trả về rỗng. Ràng buộc `UNIQUE (key, customer_id)` ở database mới là chốt chặn thật sự; lớp gọi bên ngoài transaction sẽ bắt `DataIntegrityViolationException` rồi mở transaction mới đọc lại đơn đã tạo để trả về.
- **Chống sửa payload và đoán khoá:** Gắn khoá với `customerId` để khách A không lấy trộm kết quả của khách B; lưu thêm hash của body để trả `422` nếu client gửi lại cùng khoá nhưng đổi giỏ hàng.
- **Dọn dữ liệu định kỳ:** Chỉ cần giữ bản ghi idempotency trong cửa sổ retry thực tế (ví dụ 24 giờ) rồi dọn bằng job.

### 3.3 Xử lý lỗi tập trung theo chuẩn `ProblemDetail`

Gom mọi lỗi vào một `@RestControllerAdvice` trả về **`ProblemDetail`** (chuẩn RFC 9457 tích hợp sẵn từ Spring 6). Đồng thời bật `spring.mvc.problemdetails.enabled=true` trong `application.yml` để các lỗi mặc định của Spring MVC (`404`, `405`, `415`) cũng có cùng cấu trúc JSON:

```java
@RestControllerAdvice
public class ApiErrors {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ");
        var errors = e.getBindingResult().getFieldErrors().stream()
                .map(f -> Map.of("field", f.getField(), "message", f.getDefaultMessage()))
                .toList();
        pd.setProperty("errors", errors);
        return pd;
    }

    @ExceptionHandler(OrderNotFoundException.class)
    ProblemDetail notFound(OrderNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(OutOfStockException.class)
    ProblemDetail outOfStock(OutOfStockException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected(Exception e) {
        log.error("Lỗi không xác định khi xử lý API", e);
        return ProblemDetail.forStatusAndDetail(
                HttpStatus.INTERNAL_SERVER_ERROR, "Hệ thống đang gặp sự cố, vui lòng thử lại");
    }
}
```

Khi request gửi `quantity: -5`, client nhận `400 Bad Request` nhất quán kèm danh sách trường sai (`lines[0].quantity`). Với lỗi `500`, log stack trace đúng một lần ở đây và chỉ trả thông báo chung cho client để không lộ tên bảng SQL hay stack trace nội bộ. Lưu ý nhỏ khi bật `spring.mvc.problemdetails.enabled=true` trên Boot 3.4+: nếu muốn ghi đè format của `MethodArgumentNotValidException` mà không bị handler mặc định của Boot chặn trước, hãy cho `ApiErrors` kế thừa `ResponseEntityExceptionHandler` và override `handleMethodArgumentNotValid`.

### 3.4 Kiểm chứng nhanh tầng web bằng `@WebMvcTest`

Bạn không cần dựng database hay toàn bộ ứng dụng để test controller, validation và advice. `@WebMvcTest` chỉ nạp đúng lát cắt web (controller, Jackson, validation, `@RestControllerAdvice`) và chạy xong trong khoảng một giây:

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean OrderService orders; // Spring Boot 3.4+ / Framework 6.2+, thay cho @MockBean

    @Test
    void createReturns201WithLocation() throws Exception {
        when(orders.placeOrderOnce(eq("key-1"), any())).thenReturn(sampleOrder("ORD-5001"));

        mvc.perform(post("/orders")
                .header("Idempotency-Key", "key-1")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"customerId": 42, "lines": [{"sku": "PHONE-X", "quantity": 1}]}
                    """))
           .andExpect(status().isCreated())
           .andExpect(header().string("Location", "/orders/ORD-5001"))
           .andExpect(jsonPath("$.id").value("ORD-5001"));
    }

    @Test
    void negativeQuantityReturns400AndNeverCallsService() throws Exception {
        mvc.perform(post("/orders")
                .header("Idempotency-Key", "key-2")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"customerId": 42, "lines": [{"sku": "PHONE-X", "quantity": -5}]}
                    """))
           .andExpect(status().isBadRequest())
           .andExpect(jsonPath("$.errors[0].field").value("lines[0].quantity"));

        verifyNoInteractions(orders); // Dữ liệu sai bị chặn trước khi tới service
    }
}
```

`verifyNoInteractions(orders)` là dòng kiểm chứng đắt giá nhất: nếu ai đó vô tình xoá `@Valid` trên controller hoặc trên `List<@Valid Line>`, test lập tức báo đỏ trong CI.

## 4. Bẫy thường gặp và sự cố

### 4.1 Trả thẳng JPA `@Entity` ra REST API

- **Triệu chứng:** API lộ cột nhạy cảm (`passwordHash`, `internalNote`); thỉnh thoảng văng `StackOverflowError` khi Jackson serialize quan hệ hai chiều, hoặc nổ `LazyInitializationException` khi tắt OSIV; đổi tên cột DB làm gãy app mobile cũ.
- **Nguyên nhân:** Jackson tự động gọi mọi getter của entity khi chuyển sang JSON, vô tình kéo theo cả quan hệ LAZY và làm hợp đồng API dính chặt vào schema database.
- **Cách phát hiện:** Rà các method trong `@RestController` có kiểu trả về là class `@Entity`, hoặc `List`/`Page` chứa entity.
- **Cách sửa:** Tách hẳn DTO `record` riêng cho request và response; chuyển đổi entity sang DTO ngay trong tầng service (trong phạm vi transaction).

### 4.2 Quên `@Valid` khiến annotation kiểm tra trở thành đồ trang trí

- **Triệu chứng:** Các annotation `@NotBlank`, `@Min(1)` viết đầy đủ trên DTO nhưng gửi `quantity: -5` vẫn lọt vào database và trả 201.
- **Nguyên nhân:** Thiếu `@Valid` trước `@RequestBody`, thiếu `@Valid` trên kiểu phần tử của collection lồng nhau (`List<@Valid Line>`), hoặc thiếu dependency `spring-boot-starter-validation` trong `pom.xml`/`build.gradle`.
- **Cách phát hiện:** Viết test `@WebMvcTest` gửi dữ liệu vi phạm từng ràng buộc quan trọng và khẳng định nhận 400 cùng `verifyNoInteractions(service)`.
- **Cách sửa:** Bổ sung starter validation, đặt `@Valid` đủ ở tham số controller lẫn field/phần tử lồng nhau.

### 4.3 Bắt exception trong controller rồi trả HTTP 200 kèm `success: false`

- **Triệu chứng:** App mobile hiển thị nhầm thông báo thành công; API gateway cache nhầm response lỗi; biểu đồ tỷ lệ lỗi 4xx/5xx trên Prometheus/Grafana luôn phẳng lì ở mức 0% trong khi khách hàng gọi khiếu nại.
- **Nguyên nhân:** Viết khối `try-catch` trong từng method controller rồi gói lỗi thành JSON trả kèm mã `200 OK`.
- **Cách phát hiện:** Tìm `try {` hoặc trường `"success": false` trong package `controller`.
- **Cách sửa:** Xoá `try-catch` ở controller, để service ném exception nghiệp vụ có nghĩa và ánh xạ tập trung sang mã HTTP đúng (`400`, `404`, `409`, `422`) trong `@RestControllerAdvice`.

### 4.4 Chạy lời gọi I/O chậm không timeout trên thread của Tomcat

- **Triệu chứng:** Khi cổng thanh toán hoặc service vận chuyển phản hồi chậm 10 giây, toàn bộ các API không liên quan (xem đơn, trang chủ, thậm chí `/actuator/health`) đều đứng hình theo.
- **Nguyên nhân:** Spring MVC giữ một trong 200 thread của Tomcat suốt thời gian chờ I/O; đủ 200 request kẹt chờ là không còn thread phục vụ request mới.
- **Cách phát hiện:** Theo dõi metric `tomcat.threads.busy` chạm sát `tomcat.threads.config.max` đúng lúc p99 latency của mọi endpoint tăng dựng đứng.
- **Cách sửa:** Đặt connect/read timeout cứng cho mọi HTTP client (xem [Gọi API bên ngoài với RestClient](spring-rest-client)), tách tác vụ dài ra xử lý nền, hoặc cân nhắc bật virtual thread kèm bulkhead.

:::pitfall Đừng nhồi nghiệp vụ và `@Transactional` vào Controller
Đặt logic tính giá, trừ tồn kho và `@Transactional` ngay trên method controller kéo theo ba hệ quả khó gỡ: không tái sử dụng được logic đó từ Kafka consumer hay batch job, không thể viết unit test thuần nếu không dựng cả tầng MVC, và transaction database bị kéo dài qua cả bước serialize JSON response. Controller chỉ nên dài 5–10 dòng làm nhiệm vụ chuyển đổi và điều phối.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**Chọn web stack trong hệ sinh thái Spring:**

| Lựa chọn | Ưu điểm | Nhược điểm | Phù hợp khi |
|---|---|---|---|
| **Spring MVC (platform thread)** | Code tuần tự dễ đọc, dễ debug, hệ sinh thái đầy đủ nhất | Giới hạn bởi số thread Tomcat (200) khi I/O chậm | Đa số dịch vụ CRUD, tải vừa |
| **Spring MVC + Virtual Threads** (Java 21+, Boot 3.2+) | Giữ nguyên code tuần tự, chịu được hàng nghìn request chờ I/O | Phải siết timeout, bulkhead để không làm sập DB/downstream | Service chủ yếu chờ DB/HTTP cần tăng chịu tải |
| **Spring WebFlux** | Vài thread event loop, hỗ trợ backpressure & streaming tốt | Code reactive khó debug; JDBC/JPA là blocking | API Gateway, streaming, số kết nối dài rất lớn |

**Chọn đúng vị trí chen logic cắt ngang:**

| Thành phần | Vị trí chạy | Biết method controller? | Dùng cho |
|---|---|---|---|
| Servlet `Filter` | Trước `DispatcherServlet` | Không | Spring Security, CORS, gắn `requestId` vào MDC, nén |
| `HandlerInterceptor` | Quanh method controller | Có | Đo thời gian theo endpoint, kiểm tra annotation riêng |
| `@RestControllerAdvice` | Khi phát sinh exception | Có | Chuyển exception thành `ProblemDetail` thống nhất |
| Spring AOP (`@Aspect`) | Quanh method bean bất kỳ | Có | Audit, đo metric, retry ở tầng service |

**Chọn kiểu trả về:** Trả thẳng DTO (`OrderResponse`) khi endpoint luôn trả `200 OK`; dùng `ResponseEntity<T>` khi cần mã khác (`201`, `204`) hoặc cần gắn header (`Location`, `Cache-Control`, `ETag`).

**Khi nào KHÔNG nên dùng REST/Spring MVC:**
- Giao tiếp nội bộ giữa các microservice có lưu lượng cực lớn, cần schema nhị phân chặt chẽ và streaming hai chiều: **gRPC** tối ưu hơn JSON qua HTTP/1.1.
- Tác vụ không cần trả kết quả ngay cho người dùng và cần chịu lỗi khi bên nhận đang bảo trì (gửi email, đồng bộ kho, xuất hoá đơn): dùng **message queue** (Kafka/RabbitMQ) thay vì gọi REST đồng bộ.

```text
Cần API HTTP cho web / mobile / đối tác?
  ├─ Không -> Cần tốc độ nội bộ + schema chặt? -> gRPC
  │        -> Không cần kết quả ngay?          -> Message queue
  └─ Có    -> Cần streaming / kết nối dài cực lớn? -> WebFlux
           -> Chủ yếu chờ DB/HTTP (Java 21+)?      -> MVC + Virtual Thread
           -> CRUD thông thường?                   -> Spring MVC chuẩn
```

## 6. Checklist khi Review PR

- **Controller có trả thẳng `@Entity` không?** Mọi input/output API phải đi qua DTO `record` riêng.
- **Mọi `@RequestBody` và collection lồng nhau đã có `@Valid` chưa?** Kiểm tra kỹ `List<@Valid Item>` và test gửi dữ liệu sai.
- **Mã HTTP có phản ánh đúng ngữ nghĩa không?** Chặn ngay kiểu trả `200 OK` kèm `{"success": false}` hoặc tạo mới không trả `201` + `Location`.
- **Các endpoint `POST` tạo giao dịch quan trọng đã tính tới trùng lặp chưa?** Xem có `Idempotency-Key` + ràng buộc `UNIQUE` ở DB chưa.
- **Logic cắt ngang có đặt đúng tầng không?** Xác thực/MDC nằm ở Filter, mapping lỗi nằm ở `@RestControllerAdvice`, tuyệt đối không viết nghiệp vụ hay `@Transactional` trong controller.

## 7. Góc phỏng vấn

:::interview "Một request HTTP đi qua Spring MVC như thế nào? Phân biệt Filter và HandlerInterceptor?"
Trình bày lần lượt theo vòng đời request để chứng minh bạn nắm kiến trúc:

1. **Tomcat** lấy một thread từ pool (`server.tomcat.threads.max`, mặc định 200).
2. **Servlet Filter chain** chạy trước (logging, CORS, **Spring Security** xác thực — có thể chặn trả `401` ngay).
3. **`DispatcherServlet`** nhận request, nhờ **`HandlerMapping`** tìm method controller khớp URL + HTTP method (không khớp URL → `404`, sai method → `405`).
4. **`HandlerInterceptor.preHandle()`** chạy nếu có.
5. **`HandlerAdapter`** giải quyết tham số (`@PathVariable`, `@RequestParam`), dùng **`HttpMessageConverter`** (Jackson) parse JSON body (sai JSON → `400`, sai `Content-Type` → `415`) và chạy **`@Valid`** (vi phạm → `MethodArgumentNotValidException`).
6. Gọi method controller → service; kết quả được converter ghi ra JSON theo header `Accept`.
7. Mọi exception đi qua `HandlerExceptionResolver` tới `@ExceptionHandler` trong `@RestControllerAdvice`.
8. Chạy `afterCompletion`, đi ngược qua Filter rồi trả thread về pool.

**Filter vs Interceptor:** Filter thuộc Servlet API, chạy ngoài Spring MVC nên thấy mọi request (kể cả 404/file tĩnh) nhưng không biết controller nào xử lý; Interceptor thuộc Spring MVC, chỉ chạy khi đã tìm thấy handler nên đọc được metadata/annotation của method controller.

**Follow-up hay gặp:**
- *"Vì sao một downstream chậm lại làm chết cả các API không liên quan trên Spring MVC?"* → Vì thread Tomcat bị giữ trọn suốt thời gian chờ I/O. Đủ 200 request chờ là cạn pool, các endpoint khác (kể cả health check) phải xếp hàng. Cần đặt timeout cứng, bulkhead hoặc bật virtual thread.
- *"Từ Spring 6 có thay đổi nhỏ nào về URL matching hay làm gãy client cũ?"* → Trailing slash matching bị tắt mặc định: `/orders/` không còn tự khớp với `/orders`.

**Bị trừ điểm:** chỉ trả lời chung chung "request vào controller rồi trả JSON", hoặc không biết Spring Security chạy ở tầng Servlet Filter.
:::

:::interview "`@RestController` khác `@Controller` thế nào? Bạn validate request và trả lỗi 400 nhất quán ra sao?"
- **`@RestController`** = `@Controller` + `@ResponseBody`: kết quả method được `HttpMessageConverter` ghi thẳng thành JSON vào response body thay vì coi là tên view.
- **Validation:** dùng DTO `record` riêng với annotation `jakarta.validation` (cần `spring-boot-starter-validation`), đặt `@Valid` trên `@RequestBody` và trên kiểu phần tử lồng nhau (`List<@Valid Line>`). Với `@PathVariable`/`@RequestParam`, từ Spring 6.1+ chỉ cần đặt ràng buộc trực tiếp (`@Min(1) int page`); bản cũ cần `@Validated` trên class controller.
- **Xử lý lỗi tập trung:** dùng `@RestControllerAdvice` + `@ExceptionHandler` ánh xạ `MethodArgumentNotValidException` sang `400 Bad Request` dạng `ProblemDetail` (RFC 9457) kèm `errors[{field, message}]`; ánh xạ exception nghiệp vụ sang `404`/`409`; lỗi hệ thống trả `500` với thông báo chung và log một lần.

**Follow-up hay gặp:**
- *"Vì sao không bao giờ nên trả thẳng JPA `@Entity` ra API?"* → Bốn rủi ro: lộ trường nhạy cảm (`passwordHash`), lặp JSON vô hạn với quan hệ hai chiều, `LazyInitializationException` khi tắt OSIV, và gắn chặt hợp đồng API với schema DB.
- *"Khách bấm đặt hàng 2 lần lúc mạng lag thì xử lý sao?"* → `POST` không idempotent nên dùng header `Idempotency-Key` kết hợp `UNIQUE (key, customer_id)` ở DB và kiểm tra hash payload (khác payload trả `422`).

**Bị trừ điểm:** quên `@Valid`, trả `200 OK` với `{"success": false}` cho lỗi, hoặc dùng entity làm DTO.
:::

## Key takeaways

- Mọi request đi qua Tomcat thread, Servlet Filter (Security), `DispatcherServlet`, `HandlerMapping`, Interceptor, Jackson/`@Valid`, Controller rồi trả JSON.
- Controller chỉ là cửa ngõ nhận DTO, gọi service và chọn mã HTTP; tuyệt đối không đặt nghiệp vụ, `@Transactional` hay trả thẳng `@Entity`.
- Luôn dùng `@Valid` (kể cả `List<@Valid Item>`), xử lý lỗi tập trung bằng `@RestControllerAdvice` theo chuẩn `ProblemDetail` và trả đúng mã HTTP (`201`, `400`, `404`, `409`).
- `POST` không idempotent: chống tạo đơn trùng bằng `Idempotency-Key` + ràng buộc `UNIQUE(key, customer_id)` trong database.
- Thread Tomcat (mặc định 200) bị giữ suốt request nên mọi lời gọi ra ngoài phải có timeout; luôn viết `@WebMvcTest` kiểm chứng validation và mã lỗi.
