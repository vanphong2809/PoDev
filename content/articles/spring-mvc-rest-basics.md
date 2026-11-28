---
id: art-spring-mvc-rest-basics
slug: spring-mvc-rest-basics
title: "Xây REST API với Spring MVC: DispatcherServlet, validation và xử lý lỗi"
summary: "Một request HTTP đi qua Spring MVC như thế nào, cách viết controller REST đúng mã HTTP, validate dữ liệu đầu vào bằng @Valid, trả DTO thay vì entity và xử lý lỗi tập trung."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 23
tags: [spring-mvc, rest, dispatcherservlet, validation, dto, controlleradvice]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-08, q-spring-09]
relatedArticles: [spring-boot-basics, spring-boot-testing, spring-concurrency-models, spring-rest-client, spring-realtime-sse-websocket, spring-validation, spring-file-upload-download]
---

Phần lớn service backend Java là REST API viết bằng Spring MVC. Viết một endpoint trả JSON thì dễ. Cái phân biệt một API chất lượng là: trả đúng mã HTTP, chặn dữ liệu sai ngay từ cửa, trả lỗi nhất quán, và không lộ cấu trúc database ra ngoài.

"Một request đi qua Spring MVC thế nào" cũng là câu phỏng vấn kinh điển. Trả lời tốt câu này cho thấy bạn biết chỗ nào có thể chen logic của mình vào luồng xử lý.

## 1. Tổng quan: Spring MVC là gì và tại sao cần

Mục này trả lời hai câu hỏi: Spring MVC làm gì cho bạn khi xây REST API, và nó giúp tránh những vấn đề nào.

### 1.1 Vấn đề cần giải quyết

API đặt hàng đầu tiên của **ShopNow** bị khách hàng và đội mobile báo bốn vấn đề:

- **Dữ liệu sai vẫn được chấp nhận.** Gửi `quantity: -5` vẫn tạo đơn thành công, và tồn kho bị **cộng thêm** thay vì trừ đi.
- **Lỗi trả về như thành công.** Lỗi "hết hàng" trả về **HTTP 200** với body `{"success": false}`. App mobile chỉ nhìn mã 200 nên hiển thị "Đặt hàng thành công".
- **Mỗi endpoint trả lỗi một kiểu.** Chỗ thì chuỗi, chỗ thì JSON, chỗ thì nguyên trang HTML lỗi của Tomcat.
- **Lộ dữ liệu nội bộ.** API `GET /customers/{id}` trả thẳng entity `Customer`, **lộ cả trường `passwordHash`**. Có lúc API còn lỗi vì JSON lặp vô hạn giữa `Customer` và `Order`.

### 1.2 Spring MVC là gì

**Spring MVC** là web framework của Spring, chạy trên Servlet API (tức chạy trong Tomcat, Jetty). Với mỗi request HTTP, nó làm bốn việc:

1. Tìm đúng method Java để xử lý request.
2. Chuyển dữ liệu trong request (URL, query string, JSON body) thành tham số có kiểu.
3. Gọi method đó.
4. Chuyển kết quả trả về thành response, thường là JSON.

Trung tâm của Spring MVC là một servlet duy nhất tên là **`DispatcherServlet`**. Mọi request đều đi qua nó.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới quầy lễ tân của một toà nhà văn phòng.

- Mọi khách đều vào qua cửa chính: đó là `DispatcherServlet`.
- Lễ tân xem khách cần gặp ai: đó là việc ánh xạ URL tới controller.
- Lễ tân kiểm tra giấy tờ: đó là validation.
- Lễ tân dịch giấy tờ sang dạng phòng ban hiểu được: đó là chuyển JSON thành object.
- Khi có sự cố, một bộ phận chuyên trách xử lý khiếu nại: đó là `@ControllerAdvice`.

Phép so sánh này thiếu một điểm: "lễ tân" của Spring phục vụ hàng trăm khách cùng lúc, mỗi khách trên một thread riêng.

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

- **Xây REST API** cho web, mobile và các service khác.
- **Kiểm tra dữ liệu đầu vào** tập trung, chỉ bằng annotation.
- **Xử lý lỗi ở một chỗ** và trả lỗi theo một định dạng thống nhất.
- **Chen xử lý chung** (ghi log, đo thời gian, xác thực) qua filter và interceptor.

### 1.4 Vì sao chọn Spring MVC (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **Spring MVC** | Code tuần tự dễ hiểu, hệ sinh thái lớn, dễ debug | Mỗi request giữ một thread trong lúc chờ | Đa số API CRUD, nghiệp vụ |
| Spring WebFlux | Ít thread, chịu được rất nhiều kết nối đang chờ | Code reactive khó viết và khó debug | Streaming, rất nhiều kết nối đồng thời |
| Spring MVC + virtual thread (Java 21) | Code tuần tự, chịu được nhiều request chờ I/O | Phải chú ý giới hạn tải dồn xuống database | Service chủ yếu chờ I/O |

**Khi nào không cần REST controller:**

- Giao tiếp giữa các service nội bộ cần hiệu năng cao và hợp đồng chặt: cân nhắc gRPC.
- Xử lý bất đồng bộ, không cần trả lời ngay: dùng message queue thay vì gọi HTTP.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) và [Exception trong Java](java-exception-handling).

- **Mục 2:** thuật ngữ (`DispatcherServlet`, `HttpMessageConverter`, DTO, filter, interceptor...).
- **Mục 3:** từng bước một request đi qua Spring MVC; ý nghĩa của mã và phương thức HTTP; giới hạn số request của Tomcat.
- **Mục 4:** viết API đặt hàng có validation, mã HTTP đúng, DTO, xử lý lỗi tập trung, chống tạo đơn trùng.
- **Mục 5–6:** các bẫy hay gặp; chọn mã HTTP, chọn filter hay interceptor.
- **Mục 7:** cách trả lời phỏng vấn.

Đọc xong, bạn viết được endpoint REST đúng chuẩn, giải thích được luồng xử lý của Spring MVC, và biết nên chen logic chung vào chỗ nào.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thành phần xuất hiện trong luồng xử lý request.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`DispatcherServlet`** | Servlet trung tâm nhận mọi request và điều phối | Boot tự đăng ký tại `/` |
| **`HandlerMapping`** | Tìm method xử lý dựa trên URL và phương thức HTTP | `POST /orders` → `create()` |
| **`HandlerAdapter`** | Chuẩn bị tham số rồi gọi method xử lý | Adapter cho `@RequestMapping` |
| **`HttpMessageConverter`** | Chuyển body của request/response giữa JSON và object | Converter dùng Jackson |
| **`@RestController`** | `@Controller` + `@ResponseBody`: kết quả của method được ghi thẳng vào body | `OrderController` |
| **`@PathVariable` / `@RequestParam` / `@RequestBody`** | Lấy dữ liệu từ đường dẫn / query string / body | `/orders/{id}`, `?page=0`, JSON |
| **DTO** | Object chỉ dùng để chở dữ liệu qua API | `CreateOrderRequest`, `OrderResponse` |
| **Bean Validation** | Bộ annotation chuẩn để kiểm tra dữ liệu (`jakarta.validation`) | `@NotNull`, `@Min(1)` |
| **Filter** | Thành phần của Servlet, chạy trước `DispatcherServlet` | Ghi log, xác thực |
| **`HandlerInterceptor`** | Thành phần của Spring MVC, chạy quanh method controller | Đo thời gian theo endpoint |

**Mô hình tư duy:** controller là **cửa ngõ**, không phải nơi chứa nghiệp vụ.

Nhiệm vụ của controller chỉ gồm: nhận dữ liệu đã được chuyển đổi và kiểm tra, gọi service, rồi chọn mã HTTP và hình dạng của response. Mọi thứ khác, như nghiệp vụ và transaction, nằm ở service.

## 3. Cơ chế hoạt động

Mục này đi theo request `POST /orders` của app ShopNow, từ lúc tới server cho tới lúc trả về.

### 3.1 Đường đi của một request

1. **Tomcat** nhận kết nối và lấy một thread trong pool để xử lý request. Pool mặc định có tối đa 200 thread.
2. **Filter chain** chạy lần lượt các filter, ví dụ filter ghi log, rồi filter bảo mật. Spring Security kiểm tra token ở bước này. Filter có thể chặn request ngay, ví dụ trả 401.
3. **`DispatcherServlet`** nhận request.
4. **`HandlerMapping`** tìm method khớp với `POST` + `/orders`, ở đây là `OrderController.create()`. Không có URL nào khớp thì trả 404. Khớp URL nhưng sai phương thức (ví dụ gửi `DELETE`) thì trả 405.
5. **Interceptor** chạy phần `preHandle`, nếu có.
6. **Chuẩn bị tham số.** `@PathVariable` và `@RequestParam` lấy từ URL. `@RequestBody` được `HttpMessageConverter` (Jackson) đọc từ JSON thành `CreateOrderRequest`. JSON sai cú pháp thì trả 400.
7. **Validation.** Tham số có `@Valid` được kiểm tra theo các annotation trên DTO. Nếu vi phạm, Spring ném `MethodArgumentNotValidException`.
8. **Gọi method controller**, và controller gọi service.
9. **Xử lý kết quả.** Object trả về được Jackson chuyển thành JSON. Mã HTTP lấy từ `ResponseEntity`, hoặc mặc định là 200.
10. **Xử lý exception.** Nếu có exception ở bất kỳ bước nào từ 6 tới 9, nó được chuyển cho `HandlerExceptionResolver`. Cụ thể là các method `@ExceptionHandler` trong `@RestControllerAdvice` sẽ chọn response lỗi.
11. **Trả về.** Response đi ngược qua interceptor (`afterCompletion`), qua filter, về client. Thread được trả lại pool.

```text
 Tomcat thread
   Filter (log) -> Filter (security) -> DispatcherServlet
        -> HandlerMapping -> Interceptor.preHandle
        -> Jackson đọc body -> @Valid -> Controller -> Service
        <- Jackson ghi JSON <- ResponseEntity
   exception ở đâu cũng được -> @RestControllerAdvice -> JSON lỗi
```

Bước 1 và bước 11 cho thấy một điều quan trọng: thread của Tomcat bị **giữ suốt** thời gian xử lý request. Kể cả khi service chỉ đang ngồi chờ database hay cổng thanh toán trả lời, thread vẫn bị chiếm. Mục 3.4 nói về hệ quả của điều này.

### 3.2 Bên trong các bước tìm method và chuyển đổi nội dung

Ba bước 4, 6 và 9 có cơ chế riêng đáng biết, vì chúng giải thích nhiều mã lỗi bạn sẽ gặp.

#### Bước 4: tìm method khớp

Lúc khởi động, Spring quét mọi method có `@RequestMapping` và các biến thể (`@GetMapping`, `@PostMapping`...). Từ đó nó dựng một bảng tra, mỗi dòng gồm:

- đường dẫn và phương thức HTTP;
- các điều kiện phụ: `consumes` (kiểu nội dung client gửi lên), `produces` (kiểu nội dung trả về), `params`, `headers`.

Nếu hai method khai báo trùng nhau hoàn toàn, Spring báo lỗi `Ambiguous mapping` ngay lúc khởi động.

Khi request tới và có nhiều mẫu cùng khớp, mẫu **cụ thể hơn** thắng. Ví dụ `/orders/export` thắng `/orders/{id}`, nên `GET /orders/export` không bị hiểu là "lấy đơn có id là export".

Lưu ý khi nâng cấp: từ Spring 6, `/orders/` (có gạch chéo ở cuối) **không còn** tự khớp với `/orders`.

#### Bước 6 và 9: chuyển đổi nội dung

Spring chọn `HttpMessageConverter` dựa vào header của request:

1. **Khi đọc body**, Spring dựa vào header `Content-Type`. Gửi `text/plain` tới endpoint chỉ nhận JSON thì nhận lỗi **415 Unsupported Media Type**.
2. **Khi ghi kết quả**, Spring so header `Accept` của client với những kiểu endpoint có thể tạo ra. Không có kiểu nào chung thì trả **406 Not Acceptable**.
3. **Với JSON**, converter dùng bean `ObjectMapper` do Spring Boot cấu hình sẵn.

Bean `ObjectMapper` của Boot có hai mặc định khác với Jackson dùng thuần:

- **Bỏ qua trường lạ** trong JSON gửi lên. Client gửi thêm trường không có trong DTO thì không bị lỗi.
- **Ghi thời gian dạng chuỗi ISO-8601** (như `2026-11-27T10:00:00Z`), thay vì dạng số.

Bạn điều chỉnh các hành vi này bằng nhóm thuộc tính `spring.jackson.*`.

#### Filter và interceptor khác nhau ở đâu

Filter (bước 2) và interceptor (bước 5) đều chen được vào luồng xử lý, nhưng ở hai vị trí khác nhau:

- **Filter chạy bên ngoài Spring MVC.** Nó thấy mọi request, kể cả request tới file tĩnh và request sẽ bị 404. Nhưng nó không biết controller nào sẽ xử lý.
- **Interceptor chỉ chạy cho request đã tìm được handler.** Đổi lại, nó biết chính xác method controller nào sẽ được gọi.

### 3.3 Mã và phương thức HTTP mang ý nghĩa

Rất nhiều hệ thống dựa vào mã HTTP để quyết định hành vi: app mobile, service khác, load balancer, công cụ giám sát. Chúng dùng mã HTTP để biết có nên thử lại không, hiển thị gì cho người dùng, tính tỉ lệ lỗi thế nào.

Trả 200 cho mọi thứ khiến tất cả các hệ thống đó hiểu sai. Bảng dưới là các mã nên dùng:

| Tình huống | Mã |
|---|---|
| Đọc thành công | 200 OK |
| Tạo mới thành công | 201 Created (kèm header `Location`) |
| Thành công, không có body | 204 No Content |
| Dữ liệu gửi lên sai định dạng hoặc không hợp lệ | 400 Bad Request |
| Chưa xác thực / không có quyền | 401 / 403 |
| Không tìm thấy | 404 Not Found |
| Xung đột trạng thái nghiệp vụ (hết hàng, đơn đã huỷ) | 409 Conflict (hoặc 422) |
| Lỗi phía server | 500 |

Phương thức HTTP cũng mang ý nghĩa mà hạ tầng dựa vào, đặc biệt khi quyết định có **thử lại** hay không. Bảng dưới dùng hai khái niệm:

- **An toàn:** request không làm thay đổi dữ liệu.
- **Idempotent:** gọi một lần hay nhiều lần thì kết quả cuối cùng như nhau.

| Phương thức | Dùng cho | An toàn | Idempotent |
|---|---|---|---|
| `GET` | Đọc | Có | Có |
| `PUT` | Thay toàn bộ tài nguyên ở một địa chỉ đã biết | Không | Có |
| `PATCH` | Sửa một phần | Không | Không bắt buộc |
| `DELETE` | Xoá | Không | Có |
| `POST` | Tạo mới, hoặc hành động không thuộc các loại trên | Không | **Không** |

#### Vì sao `POST` dễ gây tạo đơn trùng

Load balancer, API gateway và thư viện HTTP client có thể tự **gửi lại** request khi mất kết nối giữa chừng. Chúng thường chỉ làm vậy với phương thức idempotent.

Nhưng người dùng thì không biết điều đó. Giả sử mạng chập chờn, app không nhận được response của `POST /orders`, và khách bấm "Đặt hàng" lần nữa. Vì `POST` không idempotent, server tạo ra **hai** đơn.

Cách xử lý chuẩn là dùng **khoá idempotency**:

1. Client sinh một mã duy nhất cho mỗi lần đặt hàng và gửi trong header.
2. Server nhận cùng mã lần thứ hai thì trả lại kết quả của lần đầu, thay vì tạo đơn mới.

Code cụ thể ở mục 4.4.

### 3.4 Tomcat xử lý bao nhiêu request cùng lúc

Bước 1 của mục 3.1 có các giới hạn cụ thể. Bảng dưới là mặc định của Tomcat nhúng trong Spring Boot:

| Thuộc tính | Mặc định | Ý nghĩa |
|---|---|---|
| `server.tomcat.threads.max` | 200 | Số request được **xử lý** đồng thời |
| `server.tomcat.max-connections` | 8.192 | Số kết nối **mở** đồng thời (có thể đang rảnh, giữ keep-alive) |
| `server.tomcat.accept-count` | 100 | Hàng đợi kết nối ở hệ điều hành khi đã đạt `max-connections` |
| `server.tomcat.connection-timeout` | 60 giây (mặc định của Tomcat khi không cấu hình) | Chờ dữ liệu của request tối đa bao lâu |

Điều gì xảy ra khi cả 200 thread đều bận? Ví dụ cổng thanh toán chậm 10 giây, và 200 request thanh toán đang chờ nó.

Request mới vẫn được nhận kết nối, nhưng phải **chờ** tới khi có thread rảnh. Độ trễ tăng cho **mọi** endpoint, kể cả những endpoint không liên quan gì tới thanh toán.

Có ba cách phòng tránh:

- Đặt timeout cho mọi lời gọi ra ngoài.
- Dùng bulkhead để giới hạn số thread được dành cho một dịch vụ chậm (xem bài Concurrency toolkit).
- Dùng virtual thread để bỏ giới hạn số thread (xem bài Virtual threads).

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây viết lại API đặt hàng của ShopNow, sửa lần lượt bốn vấn đề ở mục 1.1.

### 4.1 DTO có validation

Request và response là các **record riêng**, không dùng entity. Để ý các annotation kiểm tra trên request:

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

Hai thay đổi giải quyết hai vấn đề:

- **`@Min(1)` trên `quantity`** chặn `quantity: -5` ngay ở cửa với lỗi 400. Để ý `List<@Valid Line>`: thiếu `@Valid` ở kiểu phần tử thì các dòng bên trong list không được kiểm tra.
- **`OrderResponse` chỉ chứa những gì client cần.** Thêm cột mới vào bảng `orders` không làm thay đổi API, và không còn trường nội bộ nào bị lộ.

### 4.2 Controller với mã HTTP đúng

Đoạn code dưới đây trả 201 kèm header `Location` khi tạo đơn. Khi không tìm thấy đơn, controller không tự xử lý mà để service ném exception:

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

Để ý controller không chứa nghiệp vụ nào. Mỗi method chỉ nhận dữ liệu, gọi service, và chọn hình dạng response. Việc chuyển exception thành mã 404 nằm ở mục 4.3.

### 4.3 Xử lý lỗi tập trung

Đoạn code dưới đây gom mọi việc xử lý lỗi vào một class. Lỗi validation thành 400 kèm danh sách trường sai; lỗi nghiệp vụ thành 404 hoặc 409. Tất cả theo định dạng chuẩn `ProblemDetail` (có từ Spring 6):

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

Với request có `quantity: -5`, client nhận về:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Dữ liệu không hợp lệ",
  "errors": [{ "field": "lines[0].quantity", "message": "must be greater than or equal to 1" }]
}
```

Giờ mọi endpoint trả lỗi theo cùng một định dạng. App mobile chỉ cần một đoạn code để đọc lỗi.

Spring Boot 3 còn có thuộc tính `spring.mvc.problemdetails.enabled=true`. Bật nó lên, các lỗi có sẵn của Spring MVC (404, 405, 415...) cũng trả theo định dạng `ProblemDetail`.

### 4.4 Chống tạo đơn trùng bằng khoá idempotency

Cách làm như sau. App mobile sinh một UUID cho mỗi lần khách bấm "Đặt hàng", và gửi nó trong header `Idempotency-Key`. Server lưu khoá cùng với đơn đã tạo. Khi nhận lại cùng khoá, server trả về đúng đơn đó.

Phía controller chỉ thêm một tham số header:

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

Phía service kiểm tra khoá trước khi tạo đơn:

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

Đoạn code trên đúng với trường hợp gửi lại **tuần tự**. Để chạy đúng trong mọi trường hợp, cần thêm bốn điểm:

1. **Ràng buộc `UNIQUE (key, customer_id)` trong database mới là thứ thật sự chặn trùng.** Khi hai request cùng khoá tới **đồng thời**, cả hai đều qua được bước `findOrderByKey` vì chưa ai lưu khoá. Nhưng chỉ một lần `save` thành công. Lần kia vi phạm ràng buộc unique, và transaction của nó bị rollback (xem bài Mô hình quan hệ, mục 3.1).
2. **Xử lý lần thất bại đó ở bên ngoài transaction.** Nơi gọi `placeOrderOnce` bắt lỗi vi phạm unique, rồi đọc lại đơn đã tạo trong một transaction mới để trả về cho client.
3. **Khoá gắn với khách hàng.** Nhờ vậy, khách này không thể đoán khoá của khách khác để lấy đơn của họ.
4. **Có thời hạn.** Bản ghi khoá chỉ cần giữ trong khoảng thời gian client có thể gửi lại, ví dụ 24 giờ. Sau đó một job dọn đi.

Thêm một trường hợp nên xử lý: request gửi lại có cùng khoá nhưng **nội dung khác** lần đầu. Khi đó nên trả lỗi 422, thay vì âm thầm trả đơn cũ. Để phát hiện, lưu thêm hash của body cùng với khoá và so sánh.

### 4.5 Test tầng web với `@WebMvcTest`

Test tầng controller không cần database hay toàn bộ ứng dụng. `@WebMvcTest` chỉ khởi tạo phần MVC: controller, advice, converter, validation. Service được thay bằng mock.

Các test dưới đây dùng controller phiên bản mục 4.2 (chưa có khoá idempotency):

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

Hai test này kiểm tra đúng những gì mục 3.1 mô tả:

- Jackson đọc body thành DTO.
- `@Valid` chặn dữ liệu sai, và service không hề được gọi (`verifyNoInteractions`).
- `@RestControllerAdvice` chuyển lỗi thành `ProblemDetail`.
- Controller trả đúng mã HTTP và header.

Chúng chạy trong khoảng một giây, đủ nhanh để viết cho mọi endpoint. Lưu ý `@MockitoBean` thay cho `@MockBean`, vốn bị đánh dấu ngừng dùng từ Spring Boot 3.4.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây có điểm chung: API vẫn "chạy được", nhưng chạy sai.

### 5.1 Trả entity thay vì DTO

- **Triệu chứng:** có thể gặp một hoặc nhiều dấu hiệu sau:
  - lộ trường nhạy cảm như `passwordHash`;
  - JSON lặp vô hạn, dẫn tới `StackOverflowError`;
  - `LazyInitializationException` khi Jackson chạm vào quan hệ LAZY;
  - mỗi lần sửa bảng là API thay đổi theo.
- **Nguyên nhân:** Jackson serialize mọi getter của entity, kể cả các quan hệ hai chiều.
- **Cách phát hiện:** tìm các method controller có kiểu trả về là class `@Entity`, hoặc `List`/`Page` của entity.
- **Cách sửa:** luôn trả DTO; chuyển đổi từ entity sang DTO trong service hoặc controller.

### 5.2 Quên `@Valid`

- **Triệu chứng:** các annotation `@Min`, `@NotNull` trên DTO không có tác dụng gì.
- **Nguyên nhân:** có ba khả năng:
  - thiếu `@Valid` trước `@RequestBody`;
  - thiếu `@Valid` trên kiểu phần tử của list lồng nhau;
  - project chưa có `spring-boot-starter-validation`.
- **Cách phát hiện:** viết test gửi dữ liệu sai như mục 4.5; nếu nhận 201 thay vì 400 thì validation không chạy.
- **Cách sửa:** thêm starter; đặt `@Valid` ở tham số và trên kiểu phần tử (`List<@Valid Line>`).

### 5.3 Trả 200 cho lỗi

- **Triệu chứng:** client, load balancer và công cụ giám sát đều tưởng là thành công. Tỉ lệ lỗi trên dashboard luôn là 0%.
- **Nguyên nhân:** controller tự bắt exception rồi trả `{"success": false}` với mã 200.
- **Cách phát hiện:** tìm `catch` trong controller, hoặc các response có trường kiểu `success`/`error` đi kèm mã 200.
- **Cách sửa:** để exception được ném ra, và để `@RestControllerAdvice` chọn mã HTTP đúng.

### 5.4 Gọi việc chậm trên thread của Tomcat

- **Triệu chứng:** khi cổng thanh toán chậm, mọi API khác, kể cả health check, cũng chậm theo.
- **Nguyên nhân:** mỗi request giữ một trong 200 thread của Tomcat suốt thời gian chờ. Đủ 200 request cùng chờ thì request mới phải xếp hàng.
- **Cách phát hiện:** theo dõi metric `tomcat.threads.busy` (qua Actuator). Nếu nó chạm `threads.max` cùng lúc với độ trễ tăng vọt, bạn đã tìm ra nguyên nhân.
- **Cách sửa:** đặt timeout cho mọi lời gọi ra ngoài; tách việc dài sang xử lý bất đồng bộ; cân nhắc virtual thread (xem bài Mô hình đồng thời ở nấc nâng cao).

:::pitfall Nghiệp vụ trong controller
Đặt logic tính giá, kiểm tra tồn kho, gọi thanh toán ngay trong controller gây ra ba vấn đề:

- Không dùng lại được logic đó từ job hay consumer Kafka.
- Không test được nếu không dựng cả tầng MVC.
- `@Transactional` đặt trên controller dễ giữ transaction quá lâu.

Controller chỉ chuyển đổi và điều phối; nghiệp vụ nằm ở service.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn chỗ chen logic chung và cách viết kiểu trả về.

**Chen logic chung vào đâu:**

| Thành phần | Chạy ở đâu | Biết controller nào xử lý? | Dùng cho |
|---|---|---|---|
| Servlet `Filter` | Trước `DispatcherServlet` | Không | Bảo mật, log request, CORS, nén |
| `HandlerInterceptor` | Quanh method controller | Có | Đo thời gian theo endpoint, kiểm tra theo annotation |
| `@RestControllerAdvice` | Khi có exception (hoặc quanh body) | Có | Chuyển exception thành response |
| AOP (`@Aspect`) | Quanh method của bean bất kỳ | Có | Logic chung cho cả tầng service |

**Trả `ResponseEntity` hay trả object trực tiếp:**

- Trả object trực tiếp khi kết quả luôn là 200.
- Dùng `ResponseEntity` khi cần mã khác (201, 204) hoặc cần đặt header (`Location`, cache).

## 7. Góc phỏng vấn

Câu hỏi về luồng request kiểm tra hiểu biết kiến trúc. Câu hỏi về validation và lỗi kiểm tra thói quen viết API của bạn.

:::interview "Một request HTTP đi qua Spring MVC thế nào?"
Kể lần lượt theo bước:

1. Tomcat lấy một thread từ pool.
2. Filter chain chạy (Spring Security nằm ở đây).
3. `DispatcherServlet` nhận request; `HandlerMapping` tìm method theo URL và phương thức HTTP.
4. Interceptor `preHandle` chạy.
5. Chuẩn bị tham số: `HttpMessageConverter` (Jackson) đọc body, `@Valid` kiểm tra dữ liệu.
6. Gọi controller, rồi chuyển kết quả thành JSON.
7. Nếu có exception, nó đi tới `@ExceptionHandler` trong `@ControllerAdvice`.

Điểm cộng: nói được thread bị giữ suốt request, và phân biệt được filter với interceptor.

Bị trừ điểm: chỉ nói "request vào controller rồi trả về".
:::

:::interview "Validate request và trả lỗi thống nhất thế nào?"
- Dùng DTO riêng có annotation Bean Validation.
- Đặt `@Valid` trên `@RequestBody`, và trên kiểu phần tử của list lồng nhau.
- Vi phạm sinh ra `MethodArgumentNotValidException`; `@RestControllerAdvice` chuyển nó thành 400 dạng `ProblemDetail`, kèm danh sách trường lỗi.
- Lỗi nghiệp vụ là exception riêng, được ánh xạ sang 404 hoặc 409.

Hai điều không làm: không trả entity ra API, và không trả 200 cho lỗi.
:::

## Key takeaways

- Mọi request đi qua filter, `DispatcherServlet`, `HandlerMapping`, chuyển đổi tham số, validation, controller, rồi chuyển kết quả thành JSON.
- Controller chỉ nhận, gọi service và chọn response; nghiệp vụ nằm ở service.
- Dùng DTO cho request và response, không trả entity ra API.
- Đặt `@Valid` để kiểm tra đầu vào; xử lý lỗi tập trung bằng `@RestControllerAdvice` và `ProblemDetail`.
- Trả đúng mã HTTP (201, 400, 404, 409); thread Tomcat bị giữ suốt request nên mọi lời gọi ra ngoài cần timeout.
