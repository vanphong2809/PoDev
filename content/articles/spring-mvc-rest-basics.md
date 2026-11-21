---
id: art-spring-mvc-rest-basics
slug: spring-mvc-rest-basics
title: "Xây REST API với Spring MVC: DispatcherServlet, validation và xử lý lỗi"
summary: "Một request HTTP đi qua Spring MVC như thế nào, cách viết controller REST đúng mã HTTP, validate dữ liệu đầu vào bằng @Valid, trả DTO thay vì entity và xử lý lỗi tập trung."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 19
tags: [spring-mvc, rest, dispatcherservlet, validation, dto, controlleradvice]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-08, q-spring-09]
relatedArticles: [spring-boot-basics, spring-boot-testing, spring-concurrency-models, spring-rest-client, spring-realtime-sse-websocket]
---

Phần lớn service backend Java là REST API viết bằng Spring MVC. Viết một endpoint trả JSON thì dễ; viết đúng mã HTTP, chặn dữ liệu sai ngay từ cửa, trả lỗi nhất quán và không lộ cấu trúc database ra ngoài mới là việc phân biệt API chất lượng. Câu "một request đi qua Spring MVC thế nào" cũng là câu phỏng vấn kinh điển, vì nó cho thấy bạn hiểu chỗ nào có thể chen vào xử lý.

## 1. Tổng quan: Spring MVC là gì và tại sao cần

Mục này trả lời: Spring MVC làm gì cho bạn khi xây REST API, và những vấn đề nó giúp tránh.

### 1.1 Vấn đề cần giải quyết

API đặt hàng đầu tiên của **ShopNow** có bốn vấn đề do khách hàng và đội mobile báo:

- Gửi `quantity: -5` vẫn tạo đơn thành công; tồn kho bị **cộng thêm** thay vì trừ.
- Lỗi "hết hàng" trả về **HTTP 200** với body `{"success": false}`; app mobile hiển thị "Đặt hàng thành công".
- Mỗi endpoint trả lỗi một kiểu: chỗ thì chuỗi, chỗ thì JSON, chỗ thì nguyên trang HTML lỗi của Tomcat.
- API `GET /customers/{id}` trả thẳng entity `Customer`, **lộ cả trường `passwordHash`**, và có lúc lỗi vì JSON lặp vô hạn giữa `Customer` và `Order`.

### 1.2 Spring MVC là gì

**Spring MVC** là web framework của Spring, chạy trên Servlet API (Tomcat, Jetty). Nó nhận request HTTP, tìm đúng method Java để xử lý, chuyển dữ liệu từ request (URL, query, JSON body) thành tham số có kiểu, gọi method, rồi chuyển kết quả thành response (thường là JSON). Trung tâm của nó là một servlet duy nhất: **`DispatcherServlet`**.

Hình dung lễ tân của một toà nhà văn phòng. Mọi khách đều qua cửa chính (`DispatcherServlet`). Lễ tân xem khách cần gặp ai (mapping URL tới controller), kiểm tra giấy tờ (validation), dịch giấy tờ sang dạng phòng ban hiểu (chuyển JSON thành object), đưa khách lên đúng phòng, và khi có sự cố thì một bộ phận chuyên trách xử lý khiếu nại (`@ControllerAdvice`). Phép so sánh dừng ở chỗ: lễ tân này phục vụ hàng trăm khách cùng lúc, mỗi khách trên một thread riêng.

```text
 Client --HTTP--> Tomcat --> Filter chain --> DispatcherServlet
                                                  |
                         HandlerMapping: URL + method -> OrderController.create()
                                                  |
                      Chuyển JSON -> CreateOrderRequest, kiểm tra @Valid
                                                  |
                                       OrderController.create()
                                                  |
                         Chuyển kết quả -> JSON, mã HTTP --> Client
```

### 1.3 Dùng để làm gì

- **REST API** cho web, mobile, service khác.
- **Kiểm tra dữ liệu đầu vào** tập trung bằng annotation.
- **Xử lý lỗi một chỗ**, trả lỗi theo định dạng thống nhất.
- **Chen xử lý chung** (log, đo thời gian, xác thực) qua filter và interceptor.

### 1.4 Vì sao chọn Spring MVC (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **Spring MVC** | Code tuần tự dễ hiểu, hệ sinh thái lớn, dễ debug | Mỗi request giữ một thread trong lúc chờ | Đa số API CRUD, nghiệp vụ |
| Spring WebFlux | Ít thread, chịu được rất nhiều kết nối chờ | Code reactive khó viết và debug | Streaming, rất nhiều kết nối đồng thời |
| Spring MVC + virtual thread (Java 21) | Code tuần tự, chịu nhiều request chờ I/O | Cần chú ý giới hạn tải tới database | Service chủ yếu chờ I/O |

**Khi nào không cần REST controller:** giao tiếp giữa service nội bộ cần hiệu năng cao và hợp đồng chặt (gRPC), hoặc xử lý bất đồng bộ qua message queue thay vì gọi HTTP.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) và [Exception trong Java](java-exception-handling).

- **Mục 2**: thuật ngữ (`DispatcherServlet`, `HttpMessageConverter`, DTO, filter, interceptor...).
- **Mục 3**: từng bước một request đi qua Spring MVC.
- **Mục 4**: viết API đặt hàng có validation, mã HTTP đúng, DTO, xử lý lỗi tập trung.
- **Mục 5–6**: các bẫy hay gặp; chọn mã HTTP, filter hay interceptor.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được endpoint REST đúng chuẩn, giải thích được luồng xử lý của Spring MVC, và biết nên chen logic chung vào chỗ nào.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thành phần xuất hiện trong luồng xử lý request.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`DispatcherServlet`** | Servlet trung tâm nhận mọi request và điều phối | Boot tự đăng ký tại `/` |
| **`HandlerMapping`** | Tìm method xử lý theo URL và HTTP method | `POST /orders` → `create()` |
| **`HandlerAdapter`** | Gọi method xử lý, chuẩn bị tham số | Adapter cho `@RequestMapping` |
| **`HttpMessageConverter`** | Chuyển body request/response giữa JSON và object | Jackson converter |
| **`@RestController`** | `@Controller` + `@ResponseBody`: kết quả method ghi thẳng vào body | `OrderController` |
| **`@PathVariable` / `@RequestParam` / `@RequestBody`** | Lấy dữ liệu từ đường dẫn / query string / body | `/orders/{id}`, `?page=0`, JSON |
| **DTO** | Object chỉ dùng để chở dữ liệu qua API | `CreateOrderRequest`, `OrderResponse` |
| **Bean Validation** | Chuẩn annotation kiểm tra dữ liệu (`jakarta.validation`) | `@NotNull`, `@Min(1)` |
| **Filter** | Thành phần Servlet chạy trước `DispatcherServlet` | Ghi log, xác thực |
| **`HandlerInterceptor`** | Thành phần Spring MVC chạy quanh method controller | Đo thời gian theo endpoint |

**Mô hình tư duy:** controller là **cửa ngõ**, không phải nơi chứa nghiệp vụ. Nhiệm vụ của nó: nhận dữ liệu đã được chuyển đổi và kiểm tra, gọi service, chọn mã HTTP và hình dạng response. Mọi thứ khác (nghiệp vụ, transaction) nằm ở service.

## 3. Cơ chế hoạt động

Mục này đi theo request `POST /orders` của app ShopNow từ lúc tới server tới lúc trả về.

### 3.1 Đường đi của một request

1. **Tomcat** nhận kết nối, lấy một thread trong pool (mặc định tối đa 200 thread) để xử lý request.
2. **Filter chain** chạy theo thứ tự: ví dụ filter ghi log, filter bảo mật (Spring Security kiểm tra token ở đây). Filter có thể chặn request ngay (trả 401).
3. **`DispatcherServlet`** nhận request.
4. **`HandlerMapping`** tìm method khớp `POST` + `/orders` → `OrderController.create()`. Không khớp thì 404; khớp URL nhưng sai method thì 405.
5. **Interceptor** (`preHandle`) chạy nếu có.
6. **Chuẩn bị tham số**: `@PathVariable`, `@RequestParam` lấy từ URL; `@RequestBody` được `HttpMessageConverter` (Jackson) đọc JSON thành `CreateOrderRequest`. JSON sai cú pháp thì 400.
7. **Validation**: tham số có `@Valid` được kiểm tra theo annotation trên DTO. Vi phạm thì ném `MethodArgumentNotValidException`.
8. **Gọi method controller**, controller gọi service.
9. **Xử lý kết quả**: object trả về được Jackson chuyển thành JSON theo header `Accept`; mã HTTP lấy từ `ResponseEntity` hoặc mặc định 200.
10. **Exception** ở bất kỳ bước 6–9 được chuyển cho `HandlerExceptionResolver`, tức các method `@ExceptionHandler` trong `@RestControllerAdvice`, để chọn response lỗi.
11. Response đi ngược qua interceptor (`afterCompletion`), filter, về client. Thread trả về pool.

```text
 Tomcat thread
   Filter (log) -> Filter (security) -> DispatcherServlet
        -> HandlerMapping -> Interceptor.preHandle
        -> Jackson đọc body -> @Valid -> Controller -> Service
        <- Jackson ghi JSON <- ResponseEntity
   exception ở đâu cũng được -> @RestControllerAdvice -> JSON lỗi
```

Bước 1 và bước 11 cho thấy một điều quan trọng: thread của Tomcat bị **giữ suốt** thời gian xử lý, kể cả khi service đang chờ database hay cổng thanh toán.

Hai bước 4 và 6, 9 có cơ chế riêng đáng biết:

**Bước 4, tìm method khớp.** Lúc khởi động, Spring quét mọi method có `@RequestMapping` (và các biến thể `@GetMapping`, `@PostMapping`...) và dựng một bảng tra: đường dẫn, phương thức HTTP, cùng các điều kiện phụ như `consumes` (kiểu nội dung gửi lên), `produces` (kiểu trả về), `params`, `headers`. Hai method khai báo trùng hoàn toàn bị phát hiện ngay lúc khởi động (`Ambiguous mapping`). Khi request tới, nếu nhiều mẫu cùng khớp, mẫu **cụ thể hơn** thắng: `/orders/export` thắng `/orders/{id}`. Từ Spring 6, `/orders/` (có gạch chéo cuối) **không** còn tự khớp với `/orders`.

**Bước 6 và 9, chuyển đổi nội dung.** Spring chọn `HttpMessageConverter` theo header của request:

1. Đọc body: theo `Content-Type`. Gửi `text/plain` tới endpoint chỉ nhận JSON thì trả **415 Unsupported Media Type**.
2. Ghi kết quả: theo `Accept` của client giao với những gì endpoint tạo được. Không có điểm chung thì trả **406 Not Acceptable**.
3. Với JSON, converter dùng bean `ObjectMapper` do Spring Boot cấu hình. Hai mặc định của Boot khác với Jackson thuần: **bỏ qua trường lạ** trong JSON gửi lên (không lỗi khi client gửi thêm trường), và ghi thời gian dạng chuỗi ISO-8601 thay vì số. Điều chỉnh bằng các thuộc tính `spring.jackson.*`.

Thứ tự filter và interceptor cũng quan trọng: filter (bước 2) chạy **ngoài** Spring MVC nên thấy mọi request kể cả request tới tài nguyên tĩnh và lỗi 404; interceptor (bước 5) chỉ chạy cho request đã tìm được handler, và biết handler đó là method nào.

### 3.2 Mã HTTP mang ý nghĩa

Client (app mobile, service khác, load balancer, công cụ giám sát) dựa vào mã HTTP để quyết định hành vi: thử lại hay không, hiển thị gì, tính tỉ lệ lỗi thế nào. Trả 200 cho mọi thứ khiến tất cả những hệ thống đó hiểu sai.

| Tình huống | Mã |
|---|---|
| Đọc thành công | 200 OK |
| Tạo mới thành công | 201 Created (kèm header `Location`) |
| Thành công, không có body | 204 No Content |
| Dữ liệu gửi lên sai định dạng/không hợp lệ | 400 Bad Request |
| Chưa xác thực / không có quyền | 401 / 403 |
| Không tìm thấy | 404 Not Found |
| Xung đột trạng thái nghiệp vụ (hết hàng, đơn đã huỷ) | 409 Conflict (hoặc 422) |
| Lỗi phía server | 500 |

Phương thức HTTP cũng mang ý nghĩa mà hạ tầng dựa vào, đặc biệt khi **thử lại**:

| Phương thức | Dùng cho | An toàn (không đổi dữ liệu) | Idempotent (gọi lại nhiều lần cùng kết quả) |
|---|---|---|---|
| `GET` | Đọc | Có | Có |
| `PUT` | Thay toàn bộ tài nguyên ở một địa chỉ đã biết | Không | Có |
| `PATCH` | Sửa một phần | Không | Không bắt buộc |
| `DELETE` | Xoá | Không | Có |
| `POST` | Tạo mới, hoặc hành động không thuộc loại trên | Không | **Không** |

Load balancer, API gateway và thư viện HTTP client có thể tự **gửi lại** request khi mất kết nối giữa chừng, thường chỉ với phương thức idempotent. `POST /orders` không idempotent: client không nhận được response (mạng chập chờn) rồi bấm "Đặt hàng" lần nữa sẽ tạo **hai** đơn. Cách xử lý chuẩn là **khoá idempotency**: client sinh một mã duy nhất cho mỗi lần đặt hàng và gửi trong header; server nhận cùng mã lần thứ hai thì trả lại kết quả lần đầu thay vì tạo đơn mới (mục 4.4).

### 3.3 Tomcat xử lý bao nhiêu request cùng lúc

Bước 1 của mục 3.1 có các giới hạn cụ thể (mặc định của Tomcat nhúng trong Spring Boot):

| Thuộc tính | Mặc định | Ý nghĩa |
|---|---|---|
| `server.tomcat.threads.max` | 200 | Số request **xử lý** đồng thời |
| `server.tomcat.max-connections` | 8.192 | Số kết nối **mở** đồng thời (có thể đang rảnh, giữ keep-alive) |
| `server.tomcat.accept-count` | 100 | Hàng đợi kết nối của hệ điều hành khi đã đạt `max-connections` |
| `server.tomcat.connection-timeout` | 20 giây (mặc định của Tomcat) | Chờ dữ liệu request tối đa bao lâu |

Khi cả 200 thread bận (ví dụ cổng thanh toán chậm 10 giây), request mới vẫn được nhận kết nối nhưng **chờ** tới khi có thread rảnh; độ trễ tăng cho mọi endpoint, kể cả endpoint không liên quan tới thanh toán. Đây là lý do cần timeout ở mọi lời gọi ra ngoài và bulkhead cho dịch vụ chậm (bài Concurrency toolkit), hoặc dùng virtual thread để bỏ giới hạn số thread (bài Virtual threads).

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây viết lại API đặt hàng của ShopNow.

### 4.1 DTO có validation

Request và response là **record riêng**, không dùng entity. Để ý các annotation kiểm tra trên request:

```java
public record CreateOrderRequest(
        @NotNull Long customerId,
        @NotEmpty @Size(max = 50) List<@Valid Line> lines,
        @Size(max = 20) String voucherCode) {

    public record Line(@NotBlank String sku, @Min(1) @Max(99) int quantity) {}
}

public record OrderResponse(String id, String status, long totalVnd, Instant createdAt) {
    static OrderResponse from(Order o) {
        return new OrderResponse(o.id().value(), o.status().name(), o.totalVnd(), o.createdAt());
    }
}
```

`quantity: -5` giờ bị chặn ngay ở cửa với lỗi 400. `OrderResponse` chỉ chứa những gì client cần; thêm cột mới vào bảng `orders` không làm thay đổi API.

### 4.2 Controller với mã HTTP đúng

Đoạn code dưới đây trả 201 kèm `Location` khi tạo đơn, và để service ném exception khi không tìm thấy:

```java
@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderService orders;

    public OrderController(OrderService orders) { this.orders = orders; }

    @PostMapping
    public ResponseEntity<OrderResponse> create(@Valid @RequestBody CreateOrderRequest req) {
        Order order = orders.placeOrder(req);
        URI location = URI.create("/orders/" + order.id().value());
        return ResponseEntity.created(location).body(OrderResponse.from(order));   // 201
    }

    @GetMapping("/{id}")
    public OrderResponse get(@PathVariable String id) {
        return OrderResponse.from(orders.findById(id));    // service ném OrderNotFoundException -> 404
    }

    @GetMapping
    public List<OrderResponse> list(@RequestParam Long customerId,
                                    @RequestParam(defaultValue = "0") int page) {
        return orders.findByCustomer(customerId, page).stream().map(OrderResponse::from).toList();
    }
}
```

Controller không chứa nghiệp vụ: chỉ nhận, gọi service, chọn hình dạng response.

### 4.3 Xử lý lỗi tập trung

Đoạn code dưới đây chuyển lỗi validation thành 400 kèm danh sách trường sai, và lỗi nghiệp vụ thành 404/409, theo định dạng `ProblemDetail` (Spring 6):

```java
@RestControllerAdvice
public class ApiErrors {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalid(MethodArgumentNotValidException e) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ");
        pd.setProperty("errors", e.getBindingResult().getFieldErrors().stream()
                .map(f -> Map.of("field", f.getField(), "message", f.getDefaultMessage()))
                .toList());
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
}
```

Một request `quantity: -5` nhận về:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Dữ liệu không hợp lệ",
  "errors": [{ "field": "lines[0].quantity", "message": "must be greater than or equal to 1" }]
}
```

Mọi endpoint giờ trả lỗi cùng một định dạng, app mobile chỉ cần một đoạn code đọc lỗi. Spring Boot 3 còn có `spring.mvc.problemdetails.enabled=true` để các lỗi có sẵn của Spring MVC (404, 405, 415...) cũng theo định dạng này.

### 4.4 Chống tạo đơn trùng bằng khoá idempotency

App mobile sinh một UUID cho mỗi lần khách bấm "Đặt hàng" và gửi kèm header `Idempotency-Key`. Server lưu khoá cùng kết quả; lần gửi lại với cùng khoá trả về đúng đơn đã tạo:

```java
@PostMapping
public ResponseEntity<OrderResponse> create(
        @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 64) String key,
        @Valid @RequestBody CreateOrderRequest req) {

    Order order = orders.placeOrderOnce(key, req);            // service xử lý trùng lặp
    URI location = URI.create("/orders/" + order.id().value());
    return ResponseEntity.created(location).body(OrderResponse.from(order));
}
```

```java
@Transactional
public Order placeOrderOnce(String key, CreateOrderRequest req) {
    Optional<Order> existing = idempotencyRepo.findOrderByKey(key, req.customerId());
    if (existing.isPresent()) {
        return existing.get();                                 // lần gửi lại: trả kết quả cũ
    }
    Order order = placeOrder(req);
    idempotencyRepo.save(new IdempotencyRecord(key, req.customerId(), order.id()));   // UNIQUE(key, customer_id)
    return order;
}
```

Các điểm quyết định:

1. **Ràng buộc `UNIQUE (key, customer_id)` trong database** là thứ thật sự chặn trùng khi hai request cùng khoá tới **đồng thời**: cả hai qua bước `findOrderByKey`, nhưng chỉ một lần `save` thành công, lần kia lỗi unique và transaction rollback (bài Mô hình quan hệ, mục 3.1). Bắt lỗi đó và đọc lại đơn đã tạo để trả về.
2. **Khoá gắn với khách hàng** để khách này không đoán được khoá của khách khác và lấy đơn của họ.
3. **Thời hạn**: bản ghi khoá chỉ cần giữ trong khoảng client có thể gửi lại (ví dụ 24 giờ), rồi dọn bằng job.
4. Nếu request gửi lại có **nội dung khác** với lần đầu nhưng cùng khoá, nên trả lỗi 422 thay vì âm thầm trả đơn cũ; lưu thêm hash của body để so sánh.

### 4.5 Test tầng web với `@WebMvcTest`

Test tầng controller không cần database hay toàn bộ ứng dụng. `@WebMvcTest` chỉ khởi tạo phần MVC (controller, advice, converter, validation), còn service được thay bằng mock. Các test dưới đây dùng controller phiên bản mục 4.2 (chưa có khoá idempotency):

```java
@WebMvcTest(OrderController.class)
class OrderControllerTest {

    @Autowired MockMvc mvc;
    @MockitoBean OrderService orders;                 // Spring Framework 6.2+, thay cho @MockBean

    @Test
    void createReturns201WithLocation() throws Exception {
        when(orders.placeOrder(any())).thenReturn(sampleOrder("ORD-5001"));

        mvc.perform(post("/orders").contentType(APPLICATION_JSON).content("""
                {"customerId": 42, "lines": [{"sku": "PHONE-X", "quantity": 1}]}
                """))
           .andExpect(status().isCreated())
           .andExpect(header().string("Location", "/orders/ORD-5001"))
           .andExpect(jsonPath("$.id").value("ORD-5001"));
    }

    @Test
    void negativeQuantityReturns400WithFieldError() throws Exception {
        mvc.perform(post("/orders").contentType(APPLICATION_JSON).content("""
                {"customerId": 42, "lines": [{"sku": "PHONE-X", "quantity": -5}]}
                """))
           .andExpect(status().isBadRequest())
           .andExpect(jsonPath("$.errors[0].field").value("lines[0].quantity"));

        verifyNoInteractions(orders);                  // dữ liệu sai bị chặn trước khi tới service
    }
}
```

Hai test này kiểm tra chính những gì mục 3.1 mô tả: Jackson đọc body, `@Valid` chặn dữ liệu sai, `@RestControllerAdvice` chuyển lỗi thành `ProblemDetail`, và controller trả đúng mã HTTP. Chúng chạy trong khoảng một giây, đủ nhanh để viết cho mọi endpoint. `@MockitoBean` thay `@MockBean` (bị đánh dấu ngừng dùng từ Spring Boot 3.4).

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều làm API "chạy được" nhưng sai.

### 5.1 Trả entity thay vì DTO

- **Triệu chứng:** lộ trường nhạy cảm; JSON lặp vô hạn (`StackOverflowError`); `LazyInitializationException` khi Jackson chạm vào quan hệ LAZY; mỗi lần đổi bảng là đổi API.
- **Nguyên nhân:** Jackson serialize mọi getter của entity, kể cả quan hệ hai chiều.
- **Cách sửa:** luôn trả DTO; chuyển đổi trong service hoặc controller.

### 5.2 Quên `@Valid`

- **Triệu chứng:** annotation `@Min`, `@NotNull` trên DTO không có tác dụng.
- **Nguyên nhân:** thiếu `@Valid` trước `@RequestBody`, hoặc thiếu `@Valid` trên phần tử của list lồng nhau, hoặc chưa có `spring-boot-starter-validation`.
- **Cách sửa:** thêm starter, đặt `@Valid` ở tham số và trên kiểu phần tử (`List<@Valid Line>`).

### 5.3 Trả 200 cho lỗi

- **Triệu chứng:** client, load balancer và công cụ giám sát đều tưởng thành công; tỉ lệ lỗi trên dashboard luôn 0%.
- **Nguyên nhân:** controller bắt exception rồi trả `{"success": false}`.
- **Cách sửa:** ném exception, để `@RestControllerAdvice` chọn mã HTTP đúng.

### 5.4 Gọi việc chậm trên thread của Tomcat

- **Triệu chứng:** khi cổng thanh toán chậm, mọi API khác (kể cả health check) cũng chậm theo.
- **Nguyên nhân:** mỗi request giữ một trong 200 thread của Tomcat trong lúc chờ; đủ 200 request chờ thì request mới xếp hàng.
- **Cách sửa:** đặt timeout cho mọi lời gọi ra ngoài; tách việc dài sang xử lý bất đồng bộ; cân nhắc virtual thread (bài mô hình đồng thời ở nấc nâng cao).

:::pitfall Nghiệp vụ trong controller
Đặt logic tính giá, kiểm tra tồn kho, gọi thanh toán ngay trong controller khiến không dùng lại được từ job hay consumer Kafka, không test được nếu không dựng MVC, và `@Transactional` trên controller dễ giữ transaction quá lâu. Controller chỉ chuyển đổi và điều phối; nghiệp vụ nằm ở service.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chen logic chung vào đâu:**

| Thành phần | Chạy ở đâu | Biết controller nào xử lý? | Dùng cho |
|---|---|---|---|
| Servlet `Filter` | Trước `DispatcherServlet` | Không | Bảo mật, log request, CORS, nén |
| `HandlerInterceptor` | Quanh method controller | Có | Đo thời gian theo endpoint, kiểm tra theo annotation |
| `@RestControllerAdvice` | Khi có exception (hoặc quanh body) | Có | Chuyển exception thành response |
| AOP (`@Aspect`) | Quanh method bean bất kỳ | Có | Logic chung cho cả tầng service |

**`ResponseEntity` hay trả object trực tiếp:** trả object khi luôn là 200; dùng `ResponseEntity` khi cần mã khác (201, 204) hoặc header (`Location`, cache).

## 7. Góc phỏng vấn

Câu hỏi luồng request kiểm tra hiểu biết về kiến trúc; câu hỏi validation và lỗi kiểm tra thói quen viết API.

:::interview "Một request HTTP đi qua Spring MVC thế nào?"
Kể theo bước: Tomcat lấy thread; filter chain (Spring Security nằm ở đây); `DispatcherServlet`; `HandlerMapping` tìm method theo URL và HTTP method; interceptor; resolve tham số (`HttpMessageConverter`/Jackson cho body, kiểm tra `@Valid`); gọi controller; chuyển kết quả thành JSON; exception đi tới `@ExceptionHandler` trong `@ControllerAdvice`. Điểm cộng: nói thread bị giữ suốt request, phân biệt filter và interceptor. Bị trừ điểm: chỉ nói "request vào controller rồi trả về".
:::

:::interview "Validate request và trả lỗi thống nhất thế nào?"
DTO riêng với annotation Bean Validation, `@Valid` trên `@RequestBody` (và trên phần tử list lồng nhau); vi phạm sinh `MethodArgumentNotValidException`; `@RestControllerAdvice` chuyển thành 400 dạng `ProblemDetail` kèm danh sách trường lỗi; lỗi nghiệp vụ là exception riêng map sang 404/409. Không trả entity, không trả 200 cho lỗi.
:::

## Key takeaways

- Mọi request đi qua filter, `DispatcherServlet`, `HandlerMapping`, chuyển đổi tham số, validation, controller, rồi chuyển kết quả thành JSON.
- Controller chỉ nhận, gọi service và chọn response; nghiệp vụ nằm ở service.
- Dùng DTO cho request và response, không trả entity ra API.
- Đặt `@Valid` để kiểm tra đầu vào; xử lý lỗi tập trung bằng `@RestControllerAdvice` và `ProblemDetail`.
- Trả đúng mã HTTP (201, 400, 404, 409); thread Tomcat bị giữ suốt request nên mọi lời gọi ra ngoài cần timeout.
