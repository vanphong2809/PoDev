---
id: art-spring-validation
slug: spring-validation
title: "Validation trong Spring: @Valid, @Validated, group, ràng buộc tự viết và trả lỗi rõ ràng"
summary: "Cách dùng @Valid và @Validated trong Spring Boot 3.x: tránh bẫy group làm mất ràng buộc Default, cascade đúng, method validation qua proxy, custom constraint nhiều trường và trả lỗi 400 thống nhất."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 19
tags: [bean-validation, valid, validated, hibernate-validator, problem-detail, constraint]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-51, q-spring-52]
relatedArticles: [spring-mvc-rest-basics, spring-aop-proxy]
---

Gắn vài annotation `@NotBlank`, `@Min` lên DTO trông có vẻ quá đơn giản để gây bug, nhưng trên codebase thực tế validation lại là chỗ hay "im lặng không chạy" nhất: thêm `@Validated(OnCreate.class)` bỗng nhiên mất sạch kiểm tra ở các field cũ, lỗi tầng service văng thành 500 làm nổ alert trực ca, hoặc backend chỉ trả mỗi câu `"Invalid request content."` khiến app mobile bó tay không biết tô đỏ ô nào. Bài này đi từ những đoạn code lỗi kinh điển sang thiết kế validation chặt chẽ, dễ test trên Spring Boot 3.x (Spring Framework 6.1+).

*(Đã nắm sự khác biệt cơ bản giữa `@Valid` và `@Validated`? Bạn có thể nhảy thẳng tới Mục 2.2 cho bẫy group & constraint nhiều trường, hoặc Mục 3 cho bẫy `problemdetails.enabled=true` và validation qua AOP proxy.)*

## 1. Bài toán thực tế và bản chất của Validation trong Spring

### 1.1 Nỗi đau trong codebase thực tế

Hãy nhìn DTO và controller quản lý sản phẩm của **ShopNow** — đoạn code trông rất "đúng chuẩn" khi lướt qua, nhưng đã để lọt ba loại dữ liệu hỏng lên production trong cùng một tháng:

```java
// TRƯỚC KHI SỬA: 3 lỗi im lặng khiến dữ liệu bẩn lọt thẳng vào DB
public record ProductRequest(
        @Null(groups = OnCreate.class)
        @NotNull(groups = OnUpdate.class)
        Long id,
        @NotBlank String name,
        @PositiveOrZero long minPriceVnd,      // không chặn được minPrice > maxPrice!
        @PositiveOrZero long maxPriceVnd,
        @NotEmpty List<VariantLine> variants) { // LỖI 1: thiếu @Valid -> không cascade vào phần tử

    public record VariantLine(
            @NotBlank String sku,
            @Min(1) @Max(99) int quantity) {}
}

@PostMapping("/products")
ResponseEntity<ProductDto> create(
        @RequestBody @Validated(OnCreate.class) ProductRequest req) { // LỖI 2: OnCreate không extends Default!
    return ResponseEntity.status(201).body(service.create(req));
}
```

Ba sự cố nổ ra liên tiếp từ 20 dòng code trên:
- **Bẫy group làm mất toàn bộ ràng buộc cũ:** Khi thêm `@Validated(OnCreate.class)`, các trường `name`, `variants[0].sku`, `variants[0].quantity` không khai báo `groups` đều bị bỏ qua hoàn toàn. Sản phẩm với `quantity = 0` và `sku = ""` vẫn lưu vào DB.
- **Không kiểm tra quan hệ hai trường:** Người bán nhập `minPriceVnd = 500.000`, `maxPriceVnd = 100.000` lọt qua bình thường, khiến bộ lọc giá trên trang tìm kiếm ẩn luôn sản phẩm.
- **Lỗi trả về mù mờ:** Bật `spring.mvc.problemdetails.enabled=true` nhưng không xử lý riêng nên backend chỉ trả `{"detail": "Invalid request content."}`, không có danh sách từng trường sai để app mobile hiển thị dưới ô nhập.

### 1.2 Bản chất và mô hình tư duy

**Bean Validation** (Jakarta Validation 3.0 trong Spring Boot 3) là bộ đặc tả khai báo ràng buộc bằng annotation, còn **Hibernate Validator** là thư viện thực thi được kéo vào qua `spring-boot-starter-validation`. Bản thân thư viện này không tự chạy; **Spring** quyết định kích hoạt nó ở đúng **bốn điểm**: `@RequestBody`/`@ModelAttribute`, tham số đơn của controller (`@RequestParam`/`@PathVariable`), method của bean gắn `@Validated` (qua proxy AOP), và class `@ConfigurationProperties` gắn `@Validated`.

Ba annotation "không rỗng" hay bị dùng nhầm nhất:

| Annotation | `null` | `""` | `"   "` | Dùng cho |
|---|---|---|---|---|
| `@NotNull` | Sai | Đúng | Đúng | Mọi kiểu đối tượng |
| `@NotEmpty` | Sai | Sai | Đúng | `String`, `Collection`, `Map`, mảng |
| `@NotBlank` | Sai | Sai | Sai | `String` (có ít nhất 1 ký tự không phải khoảng trắng) |

Quy ước chung của đặc tả: hầu hết constraint như `@Size`, `@Min`, `@Email`, `@Pattern` đều coi `null` là **hợp lệ**. Nếu trường đó bắt buộc, luôn phải ghép thêm `@NotNull` hoặc `@NotBlank`.

Để không bao giờ phải đoán mò "sao annotation này không chạy", hãy áp dụng **mô hình 3 câu hỏi** — thiếu một trong ba là ràng buộc im lặng bị bỏ qua:

```text
1. Có bộ máy kiểm tra không?  -> có spring-boot-starter-validation chưa?
2. Có ai kích hoạt không?     -> @Valid/@Validated trên param, @Valid để
                                 cascade, @Validated ở class + gọi qua proxy?
3. Group có khớp không?       -> constraint thuộc group nào (mặc định Default)
                                 vs lời gọi đang yêu cầu group nào?
```

## 2. Validate Request Body, Group và Ràng buộc nhiều trường

Mục này giải quyết dứt điểm hai lỗi đầu tiên ở Mục 1.1: hiểu cách Spring MVC kích hoạt Hibernate Validator, dùng group mà không làm rơi ràng buộc `Default`, và viết custom constraint cho quan hệ hai trường kèm unit test.

### 2.1 Luồng kiểm tra `@RequestBody` và cơ chế group / cascade

Khi request JSON đi vào Spring MVC, quá trình chuyển đổi và kiểm tra diễn ra trước khi method controller được gọi:

```flow
title: Luồng validation @RequestBody trong Spring MVC
actors: Client, DispatcherServlet, Validator, ExceptionHandler
Client -> DispatcherServlet: POST /products (JSON sai nhiều chỗ)
DispatcherServlet -> DispatcherServlet: Jackson đọc JSON -> ProductRequest | JSON lỗi cú pháp -> dừng ngay với HttpMessageNotReadableException.
DispatcherServlet -> Validator: validate(req, OnCreate) | Tham số có @Valid hoặc @Validated nên Spring kích hoạt.
Validator -> Validator: lọc constraint thuộc group yêu cầu & cascade @Valid | Thu thập MỌI vi phạm, không dừng ở lỗi đầu tiên.
Validator --> DispatcherServlet: Set<ConstraintViolation> (name, variants[0].quantity, maxPriceVnd)
DispatcherServlet -x ExceptionHandler: MethodArgumentNotValidException | Controller KHÔNG bao giờ được gọi.
ExceptionHandler -> ExceptionHandler: gom FieldError thành {field, code, message}
ExceptionHandler --> Client: 400 Bad Request + danh sách từng trường sai
```

Hai quy tắc sống còn của Hibernate Validator:
- **Cascade không tự xảy ra:** Đặt `@NotEmpty` trên `List<VariantLine>` chỉ kiểm tra list có phần tử hay không. Phải ghi `List<@Valid VariantLine>` (hoặc `@Valid` trên field object con) thì validator mới đi tiếp vào bên trong và nối đường dẫn lỗi thành `variants[0].quantity`.
- **Group mặc định là `Default`:** Mọi constraint không ghi thuộc tính `groups` đều thuộc `jakarta.validation.groups.Default`. Khi bạn gọi `@Validated(OnCreate.class)`, validator chỉ chạy những constraint khai báo `OnCreate`, bỏ qua sạch mọi constraint thuộc `Default` (kể cả trong các object con được cascade). Vì `@Valid` của Jakarta không nhận tham số group nên nó luôn chạy `Default`.

### 2.2 Refactor DTO với group kế thừa `Default` và `@PriceRange`

Cách sạch nhất để giữ lại toàn bộ ràng buộc `Default` khi dùng group là cho interface đánh dấu **kế thừa `Default`** (hoặc gọi tường minh `@Validated({OnCreate.class, Default.class})`):

```java
public final class ProductValidation {
    public interface OnCreate extends Default {} // Tự động chạy cả ràng buộc Default
    public interface OnUpdate extends Default {}
}

@PriceRange // Ràng buộc cấp class kiểm tra minPriceVnd <= maxPriceVnd
public record ProductRequest(
        @Null(groups = ProductValidation.OnCreate.class)
        @NotNull(groups = ProductValidation.OnUpdate.class)
        Long id,

        @NotBlank @Size(max = 120) String name,
        @PositiveOrZero long minPriceVnd,
        @PositiveOrZero long maxPriceVnd,
        @NotEmpty @Size(max = 50) List<@Valid VariantLine> variants) {

    public record VariantLine(
            @NotBlank @Pattern(regexp = "^[A-Z]{3}-\\d{5}$") String sku,
            @Min(1) @Max(99) int quantity) {}
}
```

Đặt `@Size(max = 50)` trên `variants` là bước phòng thủ tài nguyên quan trọng để chặn request gửi 100.000 dòng làm quá tải validator và DB. Lưu ý thêm: nếu thao tác tạo và sửa khác nhau quá nhiều field (ví dụ `PATCH` cho phép sửa từng phần), tách hẳn hai DTO `CreateProductRequest` và `UpdateProductRequest` thường dễ đọc hơn ép dùng chung bằng group.

Để kiểm tra `minPriceVnd <= maxPriceVnd`, ta viết một **class-level constraint**. Điểm ăn tiền nằm ở `disableDefaultConstraintViolation()` + `addPropertyNode("maxPriceVnd")`: thay vì trả về lỗi toàn cục (không gắn với field nào, khiến frontend không biết đặt cạnh ô nào), ta gắn thẳng lỗi vào trường `maxPriceVnd`:

```java
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PriceRangeValidator.class)
public @interface PriceRange {
    String message() default "{product.price.range}"; // Khóa tra trong messages.properties
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}

class PriceRangeValidator implements ConstraintValidator<PriceRange, ProductRequest> {
    @Override
    public boolean isValid(ProductRequest r, ConstraintValidatorContext ctx) {
        if (r == null || r.minPriceVnd() <= r.maxPriceVnd()) {
            return true;
        }
        ctx.disableDefaultConstraintViolation();
        ctx.buildConstraintViolationWithTemplate(ctx.getDefaultConstraintMessageTemplate())
           .addPropertyNode("maxPriceVnd")
           .addConstraintViolation();
        return false;
    }
}
```

Spring Boot tự nối validator với `MessageSource` nên khoá `{product.price.range}` trong `src/main/resources/messages.properties` (hoặc `messages_vi.properties` theo header `Accept-Language`) sẽ tự động dịch câu thông báo. Với Hibernate Validator thuần trong unit test không có Spring, khoá được tra từ `ValidationMessages.properties`.

Viết unit test thuần cho DTO và group chỉ tốn vài mili giây — kiểm chứng được ngay cả `PriceRange` lẫn `OnCreate extends Default`:

```java
class ProductRequestValidationTest {
    private final Validator validator =
            Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void onCreateValidatesBothDefaultConstraintsAndPriceRange() {
        var req = new ProductRequest(null, "", 500_000, 100_000,
                List.of(new ProductRequest.VariantLine("bad-sku", 0)));

        var paths = validator.validate(req, ProductValidation.OnCreate.class).stream()
                .map(v -> v.getPropertyPath().toString())
                .toList();

        assertThat(paths).containsExactlyInAnyOrder(
                "name", "maxPriceVnd", "variants[0].sku", "variants[0].quantity");
    }
}
```

## 3. Bốn điểm gọi validation, AOP Proxy và trả lỗi 400 thống nhất

Một API thật không chỉ nhận JSON body — nó còn nhận query param, được gọi từ Kafka consumer ở tầng service và đọc cấu hình từ YAML. Mỗi điểm gọi của Spring ném ra một exception khác nhau (kiểm chứng trên Spring Boot 3.4 / Spring Framework 6.2):

| Điểm gọi trong Spring | Cách kích hoạt | Exception khi vi phạm | Mặc định |
|---|---|---|---|
| `@RequestBody`, `@ModelAttribute` | `@Valid` hoặc `@Validated` trên tham số | `MethodArgumentNotValidException` | `400` |
| `@RequestParam`, `@PathVariable` | Ràng buộc trực tiếp trên tham số (**Spring 6.1+**) | `HandlerMethodValidationException` | `400` |
| Method của bean bất kỳ (`@Service`) | `@Validated` trên **class** + `@Valid`/constraint trên tham số | `ConstraintViolationException` | **`500`** nếu không bắt |
| `@ConfigurationProperties` | `@Validated` trên class cấu hình | `BindValidationException` lúc startup | App không khởi động |

**Lưu ý phiên bản rất hay bị hỏi:** Trước Spring Framework 6.1 (Boot 3.0–3.1), ràng buộc trên `@RequestParam` chỉ chạy khi bạn đặt `@Validated` lên class controller và nó ném `ConstraintViolationException` (mặc định 500). Từ **Spring 6.1 (Boot 3.2+)**, Spring MVC tự bật method validation cho controller và ném `HandlerMethodValidationException` (400). Nếu code cũ vẫn giữ `@Validated` ở class controller sau khi nâng cấp, request có thể bị kiểm tra hai lần — tài liệu Spring khuyên bỏ `@Validated` khỏi class controller.

### 3.1 Validation ở tầng service đi qua proxy AOP

Khi đặt `@Validated` lên một `@Service`, Spring Boot dùng `MethodValidationPostProcessor` bọc bean đó trong một proxy AOP. Điều này cực hữu ích khi `ProductService.importProduct()` được gọi từ nhiều cửa (REST API, Kafka consumer, batch job), nhưng cũng kéo theo đúng giới hạn proxy như `@Transactional`:

```flow
title: Method validation ở tầng service qua AOP Proxy và bẫy self-invocation
actors: Caller (Controller/Kafka), AOP Proxy, ProductService (target)
Caller (Controller/Kafka) -> AOP Proxy: importProduct(req) | Lời gọi từ bean bên ngoài đi qua proxy.
AOP Proxy -> AOP Proxy: ExecutableValidator kiểm tra @Valid req
AOP Proxy -x Caller (Controller/Kafka): ConstraintViolationException | Dữ liệu sai -> chặn ngay, target không chạy.
note: Nhánh bẫy: gọi nội bộ qua this
Caller (Controller/Kafka) -> AOP Proxy: importBatch(list)
AOP Proxy -> ProductService (target): chạy importBatch(list)
ProductService (target) -> ProductService (target): this.importProduct(badReq) | Đi thẳng vào target, bỏ qua proxy!
ProductService (target) --> Caller (Controller/Kafka): dữ liệu sai lọt thẳng vào DB | Không có lỗi nào được ném ra.
```

Ngoài bẫy **self-invocation**, method `private`/`final`/`static` hoặc object tự `new` cũng không được bọc proxy (xem [Spring AOP và proxy](spring-aop-proxy)). Khi dùng với Kafka consumer, hãy bắt riêng `ConstraintViolationException` để đẩy message lỗi sang Dead Letter Queue thay vì retry vô ích:

```java
@Service
@Validated // Bật method validation qua proxy cho service này
public class ProductService {
    public ProductDto importProduct(@Valid ProductRequest req) {
        return saveAndMap(req);
    }
}

// Tham số đơn trên controller (Spring 6.1+: tự kiểm tra, không cần @Validated ở class)
@GetMapping("/products")
PageDto<ProductDto> list(
        @RequestParam(defaultValue = "1") @Min(1) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
    return service.list(page, size);
}

// Fail-fast lúc khởi động nếu thiếu cấu hình quan trọng
@Validated
@ConfigurationProperties(prefix = "shopnow.payment")
public record PaymentProperties(
        @NotBlank String merchantId,
        @NotBlank String baseUrl,
        @NotNull Duration timeout) {}
```

### 3.2 Trả lỗi 400 thống nhất (và bẫy `spring.mvc.problemdetails.enabled=true`)

Để client nhận đúng một cấu trúc `{field, code, message}` bất kể lỗi đến từ body, query param hay tầng service, hãy gom cả ba exception vào một `@RestControllerAdvice`.

> **Bẫy quan trọng với `spring.mvc.problemdetails.enabled=true`:** Khi bật thuộc tính này, Spring Boot tự đăng ký một advice kế thừa `ResponseEntityExceptionHandler` và nó sẽ **chặn trước** `MethodArgumentNotValidException` lẫn `HandlerMethodValidationException`, trả về `"Invalid request content."` không có danh sách trường sai. Cách xử lý sạch nhất là cho advice của bạn **kế thừa `ResponseEntityExceptionHandler`** và override hai method tương ứng — khi đó Boot tự nhường lại, còn bạn vẫn giữ được `ProblemDetail` cho toàn bộ lỗi MVC khác (`405`, `415`).

```java
@RestControllerAdvice
class ValidationErrorHandler extends ResponseEntityExceptionHandler {

    record FieldViolation(String field, String code, String message) {}

    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        var errors = ex.getBindingResult().getFieldErrors().stream()
                .map(f -> new FieldViolation(f.getField(), f.getCode(), f.getDefaultMessage()))
                .toList();
        return ResponseEntity.badRequest().body(problem(errors));
    }

    @Override
    protected ResponseEntity<Object> handleHandlerMethodValidationException(
            HandlerMethodValidationException ex, HttpHeaders headers,
            HttpStatusCode status, WebRequest request) {
        var errors = ex.getParameterValidationResults().stream()
                .flatMap(r -> r.getResolvableErrors().stream().map(e -> new FieldViolation(
                        r.getMethodParameter().getParameterName(),
                        e.getCodes() == null ? null : e.getCodes()[e.getCodes().length - 1],
                        e.getDefaultMessage())))
                .toList();
        return ResponseEntity.badRequest().body(problem(errors));
    }

    @ExceptionHandler(ConstraintViolationException.class) // Chặn 500 từ tầng service
    ProblemDetail onService(ConstraintViolationException ex) {
        var errors = ex.getConstraintViolations().stream()
                .map(v -> new FieldViolation(
                        v.getPropertyPath().toString(),
                        v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName(),
                        v.getMessage()))
                .toList();
        return problem(errors);
    }

    private static ProblemDetail problem(List<FieldViolation> errors) {
        var pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ");
        pd.setProperty("errors", errors);
        return pd;
    }
}
```

Trả về trường `code` lấy từ tên constraint (`NotBlank`, `Min`, `PriceRange`) giúp app mobile tự map sang câu tiếng Việt/tiếng Anh ổn định mà không bị vỡ khi backend đổi câu chữ. Tuyệt đối **không** trả lại `rejectedValue` (giá trị sai client gửi lên) vào response lỗi vì có thể phản chiếu lại dữ liệu nhạy cảm hoặc thông tin cá nhân.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Group làm rơi sạch ràng buộc `Default`

- **Triệu chứng:** Ngay sau khi thêm `@Validated(OnCreate.class)` để phân biệt tạo và sửa, các trường cũ có `@NotBlank`, `@Min`, `@PriceRange` ngừng báo lỗi.
- **Nguyên nhân:** Constraint không ghi `groups` thuộc `Default`. Validator chỉ chạy đúng group được truyền vào, kể cả khi cascade xuống object con.
- **Cách phát hiện:** Chạy test gửi dữ liệu sai cho các trường thường qua đúng endpoint có `@Validated(OnCreate.class)` và đối chiếu số lỗi trả về.
- **Cách sửa:** Khai báo `interface OnCreate extends Default {}`, truyền `@Validated({OnCreate.class, Default.class})`, hoặc tách hẳn thành hai DTO riêng.

### 4.2 Quên `@Valid` để cascade xuống object hoặc list lồng nhau

- **Triệu chứng:** Request có `variants[0].quantity = 0` hoặc `address.zipCode = ""` vẫn qua được tầng controller.
- **Nguyên nhân:** Bean Validation không tự động duyệt sâu vào field object hoặc phần tử collection nếu thiếu `@Valid`.
- **Cách phát hiện:** Viết test gửi dữ liệu sai ở cấp lồng nhau thứ hai (`variants[0].sku = ""`).
- **Cách sửa:** Gắn `@Valid Address address`, `List<@Valid VariantLine> variants`, `Map<String, @Valid Option> options`.

### 4.3 `ConstraintViolationException` biến thành lỗi 500 (hoặc bị `problemdetails` đè)

- **Triệu chứng:** Client gửi tham số sai qua endpoint gọi service có `@Validated` nhưng API trả `500 Internal Server Error` làm bật cảnh báo trực ca; hoặc bật `spring.mvc.problemdetails.enabled=true` làm mất danh sách trường lỗi trong JSON 400.
- **Nguyên nhân:** Spring MVC không có handler mặc định chuyển `ConstraintViolationException` sang 400; đồng thời handler mặc định của `problemdetails` chạy trước `@ExceptionHandler` thông thường cho lỗi MVC.
- **Cách phát hiện:** Kiểm tra thống kê 5xx theo class exception; test `@WebMvcTest` khẳng định response 400 có mảng `$.errors[*]`.
- **Cách sửa:** Cho `@RestControllerAdvice` kế thừa `ResponseEntityExceptionHandler`, override handler cho body/param và bổ sung `@ExceptionHandler(ConstraintViolationException.class)` trả 400.

### 4.4 Self-invocation bỏ qua validation service và nhồi truy vấn DB vào `ConstraintValidator`

- **Triệu chứng:** Gọi `this.importProduct(badReq)` trong cùng class không bị chặn; hoặc viết `@UniqueSku` chọc DB ngay trong `ConstraintValidator` khiến API chậm, unit test không chạy nổi nếu thiếu DB và vẫn dính lỗi trùng SKU khi hai request tới cùng lúc.
- **Nguyên nhân:** Lời gọi `this.` bỏ qua AOP proxy của `MethodValidationPostProcessor`. Còn kiểm tra trùng SKU hay hạn mức voucher là **quy tắc nghiệp vụ phụ thuộc trạng thái**, kiểm tra trước khi vào transaction luôn bị race condition.
- **Cách phát hiện:** Debug không thấy `MethodValidationInterceptor` trong stack trace; review code thấy `Repository` được inject vào `ConstraintValidator`.
- **Cách sửa:** Tách lời gọi sang bean khác để đi qua proxy; giữ Bean Validation thuần tuý cho định dạng và quan hệ nội tại của DTO, còn quy tắc cần đọc DB đặt trong service kèm ràng buộc `UNIQUE`/`CHECK` ở database.

:::pitfall Có `jakarta.validation-api` nhưng thiếu `spring-boot-starter-validation`
Nhiều thư viện kéo gián tiếp `jakarta.validation-api` vào classpath nên code gắn `@NotBlank`, `@Valid` vẫn biên dịch xanh rờn. Nhưng nếu thiếu cài đặt thực thi (`hibernate-validator` từ `spring-boot-starter-validation`), toàn bộ annotation sẽ im lặng không làm gì cả. Luôn kiểm tra `mvn dependency:tree` và giữ ít nhất một test `@WebMvcTest` gửi dữ liệu sai.
:::

## 5. Trade-off và khi nào không dùng

**So sánh `@Valid` và `@Validated`:**

| Tiêu chí | `@Valid` (Jakarta) | `@Validated` (Spring) |
|---|---|---|
| Hỗ trợ Validation Group | Không (luôn `Default`) | Có |
| Kích hoạt trên `@RequestBody` | Có | Có |
| Cascade vào field / phần tử `List` | **Có (bắt buộc dùng `@Valid`)** | Không |
| Đặt ở class bật Method Validation | Không | Có |
| Kiểm tra `@ConfigurationProperties` | Không | Có |

**Mức độ áp dụng hợp lý:**

| Mức độ | Biểu hiện | Hệ quả |
|---|---|---|
| **Không áp dụng** | Kiểm tra `if` rải rác trong controller/service | Dễ sót, lặp code, mỗi API trả lỗi một kiểu |
| **Áp dụng vừa đủ (mục tiêu)** | Annotation trên DTO, custom constraint cho quan hệ 2 trường, DB giữ `UNIQUE`/`CHECK` | Chặn sạch ở cửa, test nhanh, lỗi 400 thống nhất |
| **Quá đà (over-engineering)** | Inject `Repository` vào `ConstraintValidator`, lạm dụng 4–5 group chồng chéo trên 1 DTO | Chậm, race condition, DTO khó đọc hơn tách 2 class |

```text
Quy tắc cần kiểm tra?
├─ Nhìn vào dữ liệu request là biết đúng/sai?
│   ├─ 1 trường          -> annotation có sẵn (@NotBlank, @Min...)
│   └─ Nhiều trường      -> class-level constraint + addPropertyNode()
├─ Khác nhau giữa Create/Update?
│   ├─ Chỉ khác 1–2 field -> group (interface OnCreate extends Default)
│   └─ Khác nhiều field   -> tách CreateXxxRequest / UpdateXxxRequest
├─ Cần đọc DB / trạng thái? -> kiểm tra ở Service + UNIQUE/CHECK ở DB
└─ Đầu vào là cấu hình?     -> @Validated + @ConfigurationProperties
```

## 6. Checklist khi Review PR

- **DTO có chứa collection hay object lồng nhau mà quên `@Valid` không?** Kiểm tra mọi `List<@Valid T>` và field object con.
- **Có đặt `@Size(max = ...)` cho mảng/chuỗi và `@Max(...)` cho `pageSize` không?** Tránh client gửi payload khổng lồ đánh sập bộ nhớ hoặc DB.
- **Dùng `@Validated(SomeGroup.class)` thì group đó đã `extends Default` chưa?** Nếu chưa, hỏi ngay xem có vô tình bỏ qua các constraint thường không.
- **Custom `ConstraintValidator` có inject `Repository` hay gọi HTTP không?** Nếu có, yêu cầu chuyển logic đó về tầng service.
- **Controller trên Spring Boot 3.2+ có còn gắn thừa `@Validated` ở class không?** Bỏ đi để tránh kiểm tra hai lần với cơ chế mới của Spring 6.1+.
- **Advice đã xử lý đủ cả 3 exception (`MethodArgumentNotValidException`, `HandlerMethodValidationException`, `ConstraintViolationException`) chưa?** Đảm bảo không trả `rejectedValue` nhạy cảm.

## 7. Góc phỏng vấn

:::interview "`@Valid` khác `@Validated` thế nào? Validation trong Spring chạy ở những điểm nào?"
- **`@Valid`** thuộc đặc tả Jakarta Validation: dùng để kích hoạt kiểm tra và là annotation **duy nhất** đánh dấu cascade vào object/list lồng nhau (`List<@Valid Line>`), nhưng không hỗ trợ group.
- **`@Validated`** thuộc Spring: hỗ trợ chọn **group** (`@Validated(OnCreate.class)`), đặt ở cấp class để bật method validation qua AOP proxy (tầng service), và kiểm tra `@ConfigurationProperties` lúc khởi động.
- **Bốn điểm gọi và exception tương ứng:**
  1. `@RequestBody`/`@ModelAttribute` → `MethodArgumentNotValidException` (400).
  2. `@RequestParam`/`@PathVariable` (Spring 6.1+ tự kiểm tra trực tiếp) → `HandlerMethodValidationException` (400).
  3. Method của bean `@Validated` → `ConstraintViolationException` (mặc định **500** nếu không có handler).
  4. `@ConfigurationProperties` + `@Validated` → `BindValidationException` (chặn khởi động).

**Follow-up hay gặp:**
- *"Validate ở tầng service khi gọi qua `this.method()` có chạy không?"* → Không, vì method validation dùng proxy AOP (`MethodValidationPostProcessor`); gọi nội bộ qua `this` hoặc method `private`/`final` đều bỏ qua proxy, giống hệt `@Transactional`.
- *"Ràng buộc liên quan hai trường như `minPrice <= maxPrice` đặt ở đâu?"* → Viết custom constraint cấp class (`@Target(ElementType.TYPE)`), dùng `disableDefaultConstraintViolation()` + `addPropertyNode("maxPriceVnd")` để gắn lỗi vào đúng trường cho frontend hiển thị.

**Bị trừ điểm:** nói `@Valid` và `@Validated` giống nhau chỉ khác package, hoặc quên xử lý `ConstraintViolationException` khiến dữ liệu sai trả 500.
:::

:::interview "Annotation `@NotBlank` trên DTO hoàn toàn không có tác dụng. Bạn kiểm tra theo quy trình nào?"
Kiểm tra lần lượt theo **ba câu hỏi gốc**:

1. **Có bộ máy kiểm tra không?** Kiểm tra classpath đã có `spring-boot-starter-validation` (Hibernate Validator) chưa — nếu chỉ có `jakarta.validation-api` thì code biên dịch được nhưng không chạy.
2. **Có điểm kích hoạt không?** Đã gắn `@Valid`/`@Validated` trên `@RequestBody` chưa; object/list lồng nhau đã có `@Valid` chưa; với tầng service thì class đã có `@Validated`, lời gọi có đi qua proxy (tránh `this.`) và method có `public` không?
3. **Group có khớp không?** Endpoint có dùng `@Validated(OnCreate.class)` trong khi `OnCreate` không kế thừa `Default` làm bỏ qua toàn bộ ràng buộc không khai báo group không?

**Follow-up hay gặp:**
- *"Ràng buộc 'SKU chưa tồn tại trong DB' có nên viết bằng `ConstraintValidator` không?"* → Không. Truy vấn DB trong validator làm chậm, khó test và vẫn dính race condition giữa lúc kiểm tra và lúc insert; hãy kiểm tra ở tầng service kèm `UNIQUE` constraint trong DB.
- *"Kafka consumer gọi service có `@Validated`, gặp dữ liệu sai xử lý thế nào?"* → Bắt riêng `ConstraintViolationException` và đẩy thẳng sang Dead Letter Queue, không để cơ chế retry chạy lặp lại vô ích cho dữ liệu hỏng vĩnh viễn.

**Bị trừ điểm:** đoán mò mà không có quy trình loại trừ, hoặc không biết bẫy group làm mất ràng buộc `Default`.
:::

## Key takeaways

- Bean Validation chỉ khai báo ràng buộc; thiếu `spring-boot-starter-validation`, thiếu `@Valid` cascade hoặc lệch group đều khiến kiểm tra im lặng bỏ qua.
- `@Valid` dùng để kích hoạt và cascade; `@Validated` thêm group, bật AOP method validation cho service và fail-fast cho `@ConfigurationProperties`.
- Khi dùng group, luôn cho `interface OnCreate extends Default {}` (hoặc tách DTO riêng) để không làm rơi các ràng buộc mặc định.
- Gom cả 3 exception validation vào một `@RestControllerAdvice` kế thừa `ResponseEntityExceptionHandler`, trả 400 cùng `{field, code, message}`.
- Dùng class-level constraint + `addPropertyNode()` cho quan hệ nhiều trường; giữ quy tắc cần đọc DB ở service kèm `UNIQUE`/`CHECK` tại database.
