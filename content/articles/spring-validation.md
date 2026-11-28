---
id: art-spring-validation
slug: spring-validation
title: "Validation trong Spring: @Valid, @Validated, group, ràng buộc tự viết và trả lỗi rõ ràng"
summary: "Bean Validation chạy ở đâu trong Spring, @Valid khác @Validated thế nào, vì sao group làm 'mất' ràng buộc, validate tham số và tầng service ra sao, viết ràng buộc nhiều trường, và trả lỗi 400 liệt kê đúng từng trường."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 32
tags: [bean-validation, valid, validated, hibernate-validator, problem-detail, constraint]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-51, q-spring-52]
relatedArticles: [spring-mvc-rest-basics, spring-aop-proxy]
---

Dữ liệu sai lọt vào hệ thống là nguồn gốc của rất nhiều sự cố: đơn hàng số lượng âm, sản phẩm giá tối thiểu lớn hơn giá tối đa, email rỗng làm job gửi thư chết giữa chừng. Spring tích hợp sẵn **Bean Validation** để chặn các dữ liệu đó ngay ở cửa, chỉ bằng vài annotation. Nhưng "vài annotation" cũng là chỗ dễ sai: ràng buộc lặng lẽ không chạy, group làm mất kiểm tra, lỗi trả về cho client không nói được trường nào sai. Bài này giải thích validation chạy ở đâu, bằng cơ chế nào, và cách dùng để không bị những bất ngờ đó.

## 1. Tổng quan: validation trong Spring là gì và tại sao cần

Mục này trả lời: validation giải quyết vấn đề gì, Bean Validation là gì và Spring gọi nó ở những chỗ nào, và khi nào kiểm tra bằng annotation không phải là công cụ đúng.

### 1.1 Vấn đề cần giải quyết

API quản lý sản phẩm của **ShopNow** cho người bán tạo và sửa sản phẩm. Trong một tháng, đội vận hành ghi nhận ba loại dữ liệu xấu:

- Một sản phẩm được tạo với `minPriceVnd = 500.000` và `maxPriceVnd = 100.000`. Bộ lọc giá trên trang tìm kiếm không bao giờ hiện sản phẩm này, người bán gọi hỗ trợ.
- Sau khi đội thêm "nhóm kiểm tra cho lúc tạo" (`@Validated(OnCreate.class)`), các dòng biến thể có `quantity = 0` và `sku` rỗng lại lọt qua, dù annotation `@Min(1)`, `@NotBlank` vẫn nằm nguyên trên DTO.
- App mobile hiển thị "Có lỗi xảy ra" cho mọi request sai, vì backend chỉ trả `{"detail": "Invalid request content."}` mà không nói trường nào sai. Người bán phải đoán.

Nếu không kiểm tra ở cửa, dữ liệu xấu đi sâu vào hệ thống và lỗi xuất hiện ở nơi xa nguyên nhân: job tìm kiếm, báo cáo, đối soát. Sửa dữ liệu sau khi đã lưu tốn hơn nhiều so với từ chối ngay từ đầu.

### 1.2 Validation trong Spring là gì

**Bean Validation** là một **đặc tả** của Java (Jakarta Validation 3.0 trong Spring Boot 3) cho phép khai báo ràng buộc lên field, tham số, kiểu trả về bằng annotation như `@NotBlank`, `@Min`, `@Email`. **Hibernate Validator** là cài đặt phổ biến nhất của đặc tả đó, được `spring-boot-starter-validation` kéo vào.

Bean Validation tự nó chỉ là một thư viện: bạn đưa cho nó một object, nó trả về danh sách vi phạm. Phần của Spring là **gọi nó vào đúng lúc**:

- Khi đọc request body vào DTO có `@Valid` hoặc `@Validated`.
- Khi gọi method của controller có ràng buộc trực tiếp trên tham số (`@RequestParam @Min(1) int page`), từ Spring Framework 6.1.
- Khi gọi method của một bean bất kỳ có `@Validated` ở class (tầng service).
- Khi bind cấu hình vào class `@ConfigurationProperties` có `@Validated`.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới quầy nhận hàng của kho ShopNow. Mỗi kiện hàng đi kèm **phiếu yêu cầu** ghi rõ "phải có mã vạch, nặng không quá 30 kg, có tem niêm phong" (annotation ràng buộc trên DTO). **Nhân viên kiểm tra** (Hibernate Validator) đối chiếu kiện hàng với phiếu. Spring là **người quản lý quy trình**, quyết định kiện hàng nào phải qua quầy kiểm tra và khi nào. Kiện không qua quầy thì phiếu yêu cầu dù ghi kỹ đến đâu cũng vô dụng.

Phép so sánh đúng ở chỗ ràng buộc chỉ có tác dụng khi có người kiểm tra và có quy trình đưa hàng qua quầy. Nó chưa nói tới "group": một phiếu có thể ghi "khi nhập mới thì kiểm tra A, khi đổi trả thì kiểm tra B", và nhân viên chỉ kiểm tra đúng mục được yêu cầu, bỏ qua mọi mục khác. Đó là bẫy thứ hai ở mục 1.1.

**Vị trí trong hệ thống.**

```text
 Client ──JSON──▶ DispatcherServlet ──▶ Jackson đọc DTO ──▶ Validator ──▶ Controller ──▶ Service
                                                            │ lỗi                         │
                                                            ▼                     @Validated (proxy)
                                                   MethodArgumentNotValidException      │ lỗi
                                                            │                           ▼
                                                   @RestControllerAdvice ◀── ConstraintViolationException
                                                            │
                                                   400 + danh sách lỗi từng trường
```

### 1.3 Dùng để làm gì

- **Kiểm tra định dạng và giới hạn đầu vào:** tên không rỗng, tối đa 120 ký tự, số lượng 1–99, email đúng dạng.
- **Kiểm tra quan hệ giữa các trường trong một request:** giá tối thiểu không lớn hơn giá tối đa, ngày kết thúc sau ngày bắt đầu.
- **Kiểm tra theo ngữ cảnh:** lúc tạo thì `id` phải rỗng, lúc sửa thì `id` bắt buộc (group).
- **Bảo vệ tầng service** khi được gọi từ nhiều nơi (controller, Kafka consumer, job): ràng buộc trên tham số method.
- **Chặn cấu hình sai lúc khởi động:** thiếu `merchant-id` của cổng thanh toán thì ứng dụng không chạy.

### 1.4 Vì sao chọn Bean Validation (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| `if` thủ công trong controller/service | Linh hoạt, rõ ràng | Lặp lại, dễ quên, lỗi trả về không thống nhất | Quy tắc nghiệp vụ phức tạp, một chỗ dùng |
| **Bean Validation (annotation)** | Khai báo một lần trên DTO, dùng lại mọi nơi, lỗi có cấu trúc (trường, thông báo) | Chỉ hợp với quy tắc "nhìn vào dữ liệu là biết"; cần hiểu khi nào nó chạy | Định dạng, giới hạn, quan hệ giữa các trường |
| Interface `Validator` của Spring | Không cần annotation, viết bằng code | Tự đăng ký cho từng controller | Quy tắc phụ thuộc nhiều trường, code cũ |
| Ràng buộc ở database (`NOT NULL`, `CHECK`, `UNIQUE`) | Lớp phòng thủ cuối, không ai bỏ qua được | Lỗi đến muộn, khó trả thông báo thân thiện | Luôn có, bổ sung cho validation ở ứng dụng |

**Khi nào không nên dùng annotation validation:**

- **Quy tắc cần đọc dữ liệu khác**: "SKU chưa tồn tại", "voucher còn lượt dùng", "khách đủ hạn mức". Đó là **quy tắc nghiệp vụ**, thuộc về service, cần transaction và có thể đổi theo thời gian. Nhét truy vấn database vào `ConstraintValidator` làm validation chậm, khó test, và vẫn có race condition (kiểm tra xong, người khác tạo SKU trùng trước khi bạn lưu). Kiểm tra trong service và dựa vào ràng buộc `UNIQUE` của database.
- **Thay cho ràng buộc database.** Validation ở ứng dụng có thể bị bỏ qua (script, service khác ghi thẳng). Dữ liệu quan trọng vẫn cần `NOT NULL`, `CHECK`, `UNIQUE`.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Xây REST API với Spring MVC](spring-mvc-rest-basics) (DTO, `@Valid` cơ bản, xử lý lỗi tập trung). Bài [Spring AOP và proxy](spring-aop-proxy) giúp hiểu mục 3.4, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "ràng buộc, người kiểm tra, điểm gọi".
- **Mục 3**: Hibernate Validator duyệt object thế nào, Spring gọi validation ở bốn điểm nào, group hoạt động ra sao, validation ở tầng service đi qua proxy, thông báo lỗi được tạo thế nào.
- **Mục 4**: DTO sản phẩm có group đúng, ràng buộc nhiều trường, trả lỗi 400 liệt kê từng trường, validate tham số và tầng service, kiểm tra cấu hình, test.
- **Mục 5–6**: các bẫy kinh điển và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn biết chắc ràng buộc nào chạy ở đâu, dùng group không làm mất kiểm tra, và trả về lỗi mà app mobile hiển thị được cho người dùng.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy để biết một ràng buộc có chạy hay không.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Constraint** | Annotation khai báo một ràng buộc | `@NotBlank`, `@Size(max = 120)` |
| **`ConstraintValidator`** | Class thực hiện kiểm tra cho một constraint | `SizeValidatorForCharSequence` |
| **Violation** | Một vi phạm: đường dẫn trường, thông báo, giá trị sai | `lines[0].quantity: must be greater than or equal to 1` |
| **`@Valid`** | Annotation của Jakarta: "hãy kiểm tra object này và đi sâu vào bên trong" (cascade) | `@RequestBody @Valid ProductRequest r` |
| **`@Validated`** | Annotation của Spring: như `@Valid` nhưng nhận **group**; đặt ở class thì bật validation cho method | `@Validated(OnCreate.class)` |
| **Group** | Interface đánh dấu để chỉ chạy một nhóm ràng buộc | `OnCreate`, `OnUpdate`, `Default` |
| **Cascade** | Kiểm tra lan vào object lồng bên trong | `List<@Valid Line> lines` |
| **Method validation** | Kiểm tra tham số và kết quả của một method khi nó được gọi | `save(@Valid ProductRequest r)` trong service |
| **Class-level constraint** | Ràng buộc đặt lên cả class, kiểm tra nhiều trường cùng lúc | `@PriceRange` trên record |
| **Message interpolation** | Biến khoá thông báo (`{product.price.range}`) thành câu hoàn chỉnh | Tra trong `messages.properties` |

**Ba annotation "không rỗng" hay bị nhầm:**

| Annotation | `null` | `""` | `"   "` | Dùng cho |
|---|---|---|---|---|
| `@NotNull` | Sai | Đúng | Đúng | Mọi kiểu |
| `@NotEmpty` | Sai | Sai | Đúng | Chuỗi, collection, map, mảng |
| `@NotBlank` | Sai | Sai | Sai | Chuỗi |

Quy ước quan trọng: hầu hết constraint (`@Size`, `@Min`, `@Email`, `@Pattern`) coi `null` là **hợp lệ**. Muốn bắt buộc, phải ghép với `@NotNull`/`@NotBlank`. Ràng buộc tự viết cũng nên theo quy ước này.

**Mô hình tư duy: ba câu hỏi cho mỗi ràng buộc.**

```text
 1. Ràng buộc nằm ở đâu?        field / phần tử list / class / tham số method
 2. Có ai kích hoạt không?      @Valid/@Validated ở tham số, @Validated ở class,
                                ràng buộc trực tiếp trên tham số controller (6.1+)
 3. Group có khớp không?        ràng buộc thuộc group nào, lời gọi đang yêu cầu group nào
         │
         └─ Cả ba đều "có" thì ràng buộc mới chạy. Thiếu một: im lặng bỏ qua.
```

Mọi bẫy ở mục 5 đều là "câu trả lời là không" cho một trong ba câu hỏi này, và không bẫy nào sinh ra exception.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: Hibernate Validator duyệt một object thế nào, Spring gọi validation ở những điểm nào, group chọn ràng buộc ra sao, validation tầng service đi qua proxy thế nào, và thông báo lỗi được tạo ra sao.

### 3.1 Hibernate Validator duyệt một object thế nào

Khi được yêu cầu `validator.validate(request, groups...)`, Hibernate Validator làm các bước sau:

1. **Lấy metadata của class** (lần đầu thì phân tích bằng reflection rồi cache): những field, getter, thành phần record nào có constraint; class có constraint cấp class không; những chỗ nào có `@Valid` để cascade.
2. **Xác định group cần chạy.** Không truyền group thì là `Default`.
3. **Với mỗi constraint thuộc group đó**, lấy giá trị (đọc field hoặc gọi getter), chọn `ConstraintValidator` phù hợp với kiểu giá trị (`@Size` trên `String` dùng validator khác `@Size` trên `List`), gọi `isValid`.
4. **Nếu `isValid` trả `false`**, tạo một `ConstraintViolation` gồm đường dẫn (`lines[0].quantity`), khoá thông báo, giá trị sai. Mặc định Hibernate Validator **không dừng** ở lỗi đầu tiên: nó thu thập mọi vi phạm (có thể bật chế độ fail-fast nếu muốn).
5. **Cascade:** với mỗi chỗ có `@Valid` (field, phần tử collection như `List<@Valid Line>`, value của map), lặp lại từ bước 1 trên object con, nối đường dẫn.
6. **Constraint cấp class** (`@PriceRange` trên `ProductRequest`) chạy với cả object làm giá trị, nên đọc được nhiều trường.
7. Trả về `Set<ConstraintViolation>`; rỗng nghĩa là hợp lệ.

Hai chi tiết đáng nhớ:

- **Cascade không tự xảy ra.** `List<Line> lines` có `@NotEmpty` chỉ kiểm tra list không rỗng; các `Line` bên trong **không** được kiểm tra nếu thiếu `@Valid` trên kiểu phần tử.
- **Với record**, annotation trên thành phần được lan xuống field và accessor; Hibernate Validator đọc được, nên record là lựa chọn tốt cho DTO.

**Hệ quả thực tế:** một request sai nhiều chỗ nhận về **tất cả** lỗi trong một lần, nên client hiển thị được mọi trường sai cùng lúc, nếu bạn trả đủ danh sách đó về (mục 4.3).

### 3.2 Spring gọi validation ở những điểm nào

Spring Boot tự cấu hình một `LocalValidatorFactoryBean` (bọc Hibernate Validator) khi có `spring-boot-starter-validation` trên classpath. Không có starter, mọi annotation vẫn biên dịch nhưng không ai kiểm tra.

Sơ đồ dưới đây theo request tạo sản phẩm của ShopNow, từ JSON tới phản hồi 400, cho thấy điểm validation được gọi trong Spring MVC.

```flow
title: Validation request body trong Spring MVC
actors: Client, DispatcherServlet, Validator, ExceptionHandler
Client -> DispatcherServlet: POST /products {"name":"", "lines":[{"quantity":0}]} | Request của người bán, sai hai chỗ.
DispatcherServlet -> DispatcherServlet: Jackson đọc JSON thành ProductRequest | JSON hỏng cú pháp thì dừng ở đây với HttpMessageNotReadableException.
DispatcherServlet -> Validator: validate(request, Default) | Tham số có @Valid hoặc @Validated nên resolver gọi validator.
Validator -> Validator: duyệt field, cascade vào lines[0] | Thu thập mọi vi phạm, không dừng ở lỗi đầu tiên.
Validator --> DispatcherServlet: 2 vi phạm: name, lines[0].quantity
DispatcherServlet -x ExceptionHandler: MethodArgumentNotValidException | Method controller KHÔNG được gọi.
ExceptionHandler -> ExceptionHandler: đổi BindingResult thành danh sách lỗi | Mặc định ProblemDetail chỉ ghi "Invalid request content."
ExceptionHandler --> Client: 400 + errors[{field, message}] | App hiển thị lỗi ngay dưới ô nhập tương ứng.
```

Sơ đồ cho thấy controller không bao giờ thấy dữ liệu sai: validation chạy **trước** khi method được gọi. Spring có bốn điểm gọi validation, mỗi điểm ném một loại exception khác nhau (đã chạy thử trên Spring Boot 3.4.9, Spring Framework 6.2):

| Điểm gọi | Kích hoạt bằng | Exception khi sai | Mã HTTP mặc định |
|---|---|---|---|
| `@RequestBody`, `@ModelAttribute` | `@Valid` hoặc `@Validated` trên tham số | `MethodArgumentNotValidException` | 400 |
| Tham số đơn của controller (`@RequestParam`, `@PathVariable`) | Ràng buộc trực tiếp trên tham số (Spring 6.1+, không cần gì thêm) | `HandlerMethodValidationException` | 400 |
| Method của bean bất kỳ (service) | `@Validated` trên **class** + ràng buộc hoặc `@Valid` trên tham số | `ConstraintViolationException` | **500** nếu không xử lý |
| `@ConfigurationProperties` | `@Validated` trên class cấu hình | `BindValidationException` lúc khởi động | Ứng dụng không chạy |

**Khác biệt theo phiên bản ở dòng thứ hai.** Trước Spring Framework 6.1 (Spring Boot 3.2), ràng buộc trên `@RequestParam` chỉ chạy khi controller có `@Validated` ở class, và lỗi là `ConstraintViolationException`, mặc định thành **500**. Từ 6.1, Spring MVC tự áp method validation cho controller và ném `HandlerMethodValidationException` (400). Nếu controller vẫn còn `@Validated` ở class từ code cũ, Spring 6.1+ có thể kiểm tra hai lần (một lần ở MVC, một lần ở proxy AOP); tài liệu Spring khuyên bỏ `@Validated` ở class controller.

**Hệ quả thực tế:** một API cần xử lý cả ba loại exception để client luôn nhận 400 với cùng một định dạng lỗi. Riêng `ConstraintViolationException` từ tầng service, nếu quên xử lý, thành 500 và bị báo động như lỗi hệ thống.

### 3.3 Group chọn ràng buộc thế nào

Mỗi constraint có thuộc tính `groups`. Không ghi gì thì constraint thuộc group **`Default`** (`jakarta.validation.groups.Default`). Khi validate, bạn chỉ định danh sách group cần chạy; Hibernate Validator **chỉ** chạy constraint thuộc các group đó.

Các bước với `@Validated(OnCreate.class)`:

1. Spring truyền danh sách group `[OnCreate]` cho validator. `@Valid` không nhận group, nên luôn là `[Default]`.
2. Validator chỉ chọn constraint có `OnCreate` trong `groups`.
3. Mọi constraint khác, kể cả các constraint **không ghi group** (thuộc `Default`), bị **bỏ qua**.
4. Cascade (`@Valid` trên `lines`) vẫn đi vào object con, nhưng ở đó cũng chỉ chạy constraint thuộc `OnCreate`. `Line` có `@NotBlank sku` và `@Min(1) quantity` thuộc `Default`, nên không được kiểm tra.

Đây chính là bẫy thứ hai của ShopNow. Đã chạy thử: cùng một request sai, `@Valid` trả 4 lỗi (khoảng giá, tên, `lines[0].sku`, `lines[0].quantity`); `@Validated(OnCreate.class)` chỉ trả 2 lỗi (`name` và `id`), mất hẳn kiểm tra của các dòng biến thể và khoảng giá.

Hai cách sửa:

- **Gọi kèm `Default`:** `@Validated({OnCreate.class, Default.class})`.
- **Cho group kế thừa `Default`:** `public interface OnCreate extends Default {}`. Khi validate với `OnCreate`, mọi constraint thuộc `Default` cũng chạy, vì group có tính kế thừa. Đây là cách gọn và khó quên hơn.

Đặc tả còn có **group sequence** (`@GroupSequence`): chạy group theo thứ tự, dừng ở group đầu tiên có lỗi, dùng khi kiểm tra sau tốn kém hoặc vô nghĩa nếu kiểm tra trước đã sai. Hiếm khi cần trong API thông thường.

**Hệ quả thực tế:** dùng group tiết kiệm: chỉ cho vài ràng buộc thật sự khác nhau giữa các ngữ cảnh (thường là `id`). Nếu tạo và sửa khác nhau quá nhiều, dùng hai DTO riêng (`CreateProductRequest`, `UpdateProductRequest`) thường rõ ràng hơn group.

### 3.4 Validation ở tầng service đi qua proxy

Đặt `@Validated` lên class service, Spring Boot đăng ký `MethodValidationPostProcessor` để bọc bean đó bằng **proxy AOP**. Các bước khi controller gọi `productService.save(request)`:

1. Lời gọi đi vào proxy, không vào object service thật.
2. Proxy đọc metadata method: tham số nào có constraint hoặc `@Valid`, kiểu trả về có constraint không.
3. Proxy gọi `ExecutableValidator.validateParameters(...)`. Có vi phạm thì ném `ConstraintViolationException` ngay, method thật không chạy.
4. Không vi phạm: gọi method thật.
5. Sau khi method trả về, nếu kiểu trả về có constraint (`@NotNull ProductDto save(...)`), proxy kiểm tra kết quả.

Vì đi qua proxy, validation tầng service có cùng giới hạn với `@Transactional`:

- **Self-invocation không được kiểm tra.** Method `outer()` trong service gọi `this.save(r)` thì lời gọi không đi qua proxy. Đã chạy thử: gọi thẳng `save` qua bean thì ném `ConstraintViolationException` với 4 vi phạm; gọi qua `outer()` thì `save` chạy bình thường với dữ liệu sai, trả 200.
- Method `private`, `final`, `static` không được bọc.
- Object tự `new` (không phải bean) không có proxy.

Thông báo của `ConstraintViolationException` có đường dẫn bắt đầu bằng tên method và tên tham số (`save.r.name`). Tên tham số đọc được nhờ cờ `-parameters` của compiler (mặc định bật khi dùng `spring-boot-starter-parent`); thiếu cờ này, đường dẫn thành `save.arg0.name`.

**Hệ quả thực tế:** validate ở tầng service hữu ích khi service được gọi từ nhiều nguồn (REST, Kafka consumer, job), nhưng phải xử lý `ConstraintViolationException` thành 400 ở controller advice, và nhớ quy tắc proxy như với `@Transactional`.

### 3.5 Thông báo lỗi được tạo thế nào

Mỗi constraint có thuộc tính `message`, mặc định là một **khoá** trong ngoặc nhọn, ví dụ `@NotBlank` có `{jakarta.validation.constraints.NotBlank.message}`. Khi tạo violation:

1. Validator lấy template thông báo (`{product.price.range}` hoặc một câu viết sẵn).
2. Tra khoá trong ngoặc nhọn. Spring Boot cấu hình validator dùng `MessageSource` của ứng dụng trước (file `messages.properties`, `messages_vi.properties`), rồi mới tới `ValidationMessages.properties` của Bean Validation và bản dịch có sẵn của Hibernate Validator.
3. Thay các biến như `{max}`, `{min}` bằng giá trị thuộc tính của annotation; biểu thức `${validatedValue}` chèn giá trị sai (cẩn thận khi giá trị là dữ liệu nhạy cảm).
4. Chọn ngôn ngữ theo `Locale` hiện tại (trong request web là theo header `Accept-Language` qua `LocaleResolver`).

Đã chạy thử: khoá `{product.price.range}` khai báo trong `messages.properties` được thay đúng câu tiếng Việt; các constraint có sẵn vẫn ra tiếng Anh (`must not be blank`) vì Hibernate Validator không có sẵn bản dịch tiếng Việt và locale mặc định của JVM là tiếng Anh.

**Hệ quả thực tế:** với API cho app mobile, trả về **mã lỗi ổn định** (`NotBlank`, `Min`, hoặc mã tự đặt) kèm thông báo; app dùng mã để hiển thị câu của riêng nó theo ngôn ngữ người dùng, không phụ thuộc câu chữ của backend.

## 4. Sử dụng trong thực tế

Mục này sửa ba vấn đề của ShopNow ở mục 1.1 và thêm các tình huống validation hay gặp. Code dùng Java 21, Spring Boot 3.4 (Spring Framework 6.2) với `spring-boot-starter-web` và `spring-boot-starter-validation`; các hành vi đã chạy thử bằng MockMvc.

### 4.1 DTO sản phẩm có group đúng cách

Bối cảnh: lỗi thứ hai. Tạo và sửa sản phẩm dùng chung một DTO, chỉ khác ở `id`: tạo thì phải rỗng, sửa thì bắt buộc.

Để ý hai group kế thừa `Default`: đây là điểm sửa lỗi.

```java
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import jakarta.validation.groups.Default;
import java.util.List;

public final class ProductValidation {
    public interface OnCreate extends Default {}     // chạy cả ràng buộc Default
    public interface OnUpdate extends Default {}
}

@PriceRange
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

Controller chỉ định group theo thao tác:

```java
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/products")
class ProductController {
    private final ProductService service;

    ProductController(ProductService service) { this.service = service; }

    @PostMapping
    ResponseEntity<ProductDto> create(@RequestBody @Validated(ProductValidation.OnCreate.class) ProductRequest req) {
        return ResponseEntity.status(201).body(service.create(req));
    }

    @PutMapping("/{id}")
    ProductDto update(@PathVariable long id,
                      @RequestBody @Validated(ProductValidation.OnUpdate.class) ProductRequest req) {
        return service.update(id, req);
    }
}
```

Các quyết định:

- **`OnCreate extends Default`**: `@Validated(OnCreate.class)` chạy `@Null` trên `id` **và** mọi ràng buộc không ghi group (`@NotBlank name`, các dòng biến thể, `@PriceRange`). Không còn chuyện thêm group làm mất kiểm tra.
- **`List<@Valid VariantLine>`**: cascade vào từng phần tử; thiếu `@Valid` ở đây thì `sku`, `quantity` không bao giờ được kiểm tra.
- **`@Size(max = 50)` trên list**: giới hạn số dòng để một request không gửi 100.000 biến thể làm validator và database quá tải.
- **`@Pattern` ghép với `@NotBlank`**: `@Pattern` coi `null` là hợp lệ.

**Cách kiểm chứng:** gửi cùng một body sai tới `POST /products`; trước khi sửa nhận 2 lỗi, sau khi sửa nhận đủ lỗi của cả `variants[0].sku` và `variants[0].quantity`.

**Biến thể:** nếu `update` cần cho phép sửa từng phần (PATCH, chỉ gửi trường cần đổi), các `@NotBlank` sẽ chặn sai request hợp lệ. Lúc đó dùng DTO riêng cho PATCH với các trường đều có thể `null`, chỉ giữ ràng buộc định dạng (`@Size`, `@Pattern`).

### 4.2 Ràng buộc nhiều trường: giá tối thiểu và tối đa

Bối cảnh: lỗi thứ nhất. Ràng buộc liên quan tới hai trường không đặt được lên một field, nên đặt lên cả class.

```java
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.*;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PriceRangeValidator.class)
public @interface PriceRange {
    String message() default "{product.price.range}";     // khoá, tra trong messages.properties
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}

class PriceRangeValidator implements ConstraintValidator<PriceRange, ProductRequest> {
    @Override
    public boolean isValid(ProductRequest r, ConstraintValidatorContext ctx) {
        if (r == null || r.minPriceVnd() <= r.maxPriceVnd()) return true;
        ctx.disableDefaultConstraintViolation();               // gắn lỗi vào trường cụ thể
        ctx.buildConstraintViolationWithTemplate(ctx.getDefaultConstraintMessageTemplate())
           .addPropertyNode("maxPriceVnd")
           .addConstraintViolation();
        return false;
    }
}
```

```properties
# src/main/resources/messages.properties
product.price.range=Giá tối thiểu phải nhỏ hơn hoặc bằng giá tối đa
```

Mặc định, lỗi của constraint cấp class gắn với **cả object** (đường dẫn rỗng), xuất hiện trong `getGlobalErrors()` của Spring và client không biết đặt nó cạnh ô nào. `disableDefaultConstraintViolation()` + `addPropertyNode("maxPriceVnd")` chuyển lỗi về trường `maxPriceVnd`, nên app hiển thị được ngay dưới ô giá tối đa. Đã chạy thử: lỗi trả về là `maxPriceVnd: Giá tối thiểu phải nhỏ hơn hoặc bằng giá tối đa`.

Ba element `message`, `groups`, `payload` là bắt buộc theo đặc tả. Validator được tạo bởi Spring (qua `SpringConstraintValidatorFactory`), nên có thể nhận bean qua constructor. Nhưng như mục 1.4 đã nói, đừng dùng điều đó để truy vấn database cho quy tắc nghiệp vụ.

**Cách kiểm chứng:** unit test không cần Spring:

```java
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.assertj.core.api.Assertions.assertThat;

class ProductRequestValidationTest {
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void min_price_greater_than_max_is_reported_on_max_field() {
        var req = new ProductRequest(null, "Áo khoác", 500_000, 100_000,
                List.of(new ProductRequest.VariantLine("AOK-00001", 1)));
        var violations = validator.validate(req);
        assertThat(violations).extracting(v -> v.getPropertyPath().toString()).containsExactly("maxPriceVnd");
    }
}
```

Test này dùng validator thuần (không qua Spring), nên khoá `{product.price.range}` được tra trong `ValidationMessages.properties` chứ không phải `messages.properties`; test chỉ khẳng định đường dẫn, không khẳng định câu chữ.

### 4.3 Trả lỗi 400 liệt kê từng trường

Bối cảnh: lỗi thứ ba. Với `spring.mvc.problemdetails.enabled=true`, Spring Boot trả lỗi theo chuẩn RFC 9457 (ProblemDetail), nhưng đã chạy thử: phần thân chỉ có `"detail": "Invalid request content."`, **không** có danh sách trường sai. App cần biết trường nào, mã lỗi nào.

Ta viết một `@RestControllerAdvice` xử lý cả ba loại exception ở mục 3.2 và trả cùng một định dạng:

```java
import jakarta.validation.ConstraintViolationException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

@RestControllerAdvice
class ValidationErrorHandler {

    record FieldError(String field, String code, String message) {}

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail onBody(MethodArgumentNotValidException ex) {
        var errors = ex.getBindingResult().getFieldErrors().stream()
                .map(f -> new FieldError(f.getField(), f.getCode(), f.getDefaultMessage()))
                .toList();
        return problem(errors);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail onParams(HandlerMethodValidationException ex) {
        var errors = ex.getParameterValidationResults().stream()
                .flatMap(r -> r.getResolvableErrors().stream().map(e -> new FieldError(
                        r.getMethodParameter().getParameterName(),
                        e.getCodes() == null ? null : e.getCodes()[e.getCodes().length - 1],
                        e.getDefaultMessage())))
                .toList();
        return problem(errors);
    }

    @ExceptionHandler(ConstraintViolationException.class)        // từ tầng service: mặc định 500
    ProblemDetail onService(ConstraintViolationException ex) {
        var errors = ex.getConstraintViolations().stream()
                .map(v -> new FieldError(v.getPropertyPath().toString(),
                        v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName(),
                        v.getMessage()))
                .toList();
        return problem(errors);
    }

    private static ProblemDetail problem(List<FieldError> errors) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Dữ liệu không hợp lệ");
        pd.setProperty("errors", errors);              // thêm trường mở rộng vào ProblemDetail
        return pd;
    }
}
```

Phản hồi cho request sai ở mục 4.1 có dạng:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Dữ liệu không hợp lệ",
  "errors": [
    { "field": "name", "code": "NotBlank", "message": "must not be blank" },
    { "field": "variants[0].quantity", "code": "Min", "message": "must be greater than or equal to 1" },
    { "field": "maxPriceVnd", "code": "PriceRange", "message": "Giá tối thiểu phải nhỏ hơn hoặc bằng giá tối đa" }
  ]
}
```

Các quyết định:

- **`code` lấy từ tên constraint** (`NotBlank`, `Min`) là mã ổn định cho app ánh xạ sang câu hiển thị theo ngôn ngữ; `message` chỉ để debug hoặc hiển thị dự phòng. `FieldError.getCode()` của Spring trả đúng tên constraint.
- **Cùng một định dạng cho ba exception**, nên client chỉ viết một đoạn code đọc lỗi.
- **Không trả giá trị sai** trong phản hồi: có thể là dữ liệu nhạy cảm (số điện thoại, số thẻ).
- **Đường dẫn của `ConstraintViolationException`** có tiền tố tên method (`save.r.name`); nếu muốn đồng nhất với lỗi body, cắt hai phần đầu của đường dẫn.

**Một bẫy khi kết hợp với `spring.mvc.problemdetails.enabled=true`.** Thuộc tính này khiến Spring Boot đăng ký sẵn một advice kế thừa `ResponseEntityExceptionHandler`, và advice đó xử lý `MethodArgumentNotValidException`, `HandlerMethodValidationException` **trước** advice của bạn. Đã chạy thử trên Boot 3.4.9: bật thuộc tính cùng với advice ở trên thì lỗi body và lỗi tham số vẫn trả `"Invalid request content."` / `"Validation failure"` không có danh sách lỗi; chỉ `ConstraintViolationException` (Boot không xử lý) đi vào advice của bạn. Tắt thuộc tính thì cả ba đi vào advice. Có hai cách chọn:

- Không bật thuộc tính, dùng advice tự viết như trên (cách của ShopNow).
- Cho advice của bạn **kế thừa** `ResponseEntityExceptionHandler` và override `handleMethodArgumentNotValid`, `handleHandlerMethodValidationException`. Khi đã có một bean kiểu này, Spring Boot không đăng ký bean của nó nữa, và bạn giữ được ProblemDetail cho mọi lỗi MVC khác (405, 415...).

**Cách kiểm chứng:** test `@WebMvcTest` gửi body sai, dùng `jsonPath("$.errors[*].field")` khẳng định có `name`, `variants[0].quantity`, `maxPriceVnd`.

### 4.4 Validate tham số đơn của controller

Bối cảnh: API danh sách sản phẩm nhận `page` và `size`. Client gửi `page=0` hoặc `size=100000`.

```java
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

@GetMapping
PageDto<ProductDto> list(@RequestParam(defaultValue = "1") @Min(1) int page,
                         @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
    return service.list(page, size);
}
```

Từ Spring Framework 6.1, ràng buộc ngay trên tham số được kiểm tra tự động, không cần `@Validated` ở class; sai thì `HandlerMethodValidationException` và 400 (đã chạy thử với `page=0`). Advice ở mục 4.3 đã xử lý exception này.

Trên Spring Boot 3.0–3.1 (Spring 6.0), đoạn code trên **không** kiểm tra gì nếu thiếu `@Validated` ở class controller; có `@Validated` thì lỗi là `ConstraintViolationException` và cần advice để thành 400. Khi nâng cấp từ Boot 3.1 lên 3.2+, kiểm tra lại các test của tham số đơn.

`@Max(100)` trên `size` là một biện pháp bảo vệ tài nguyên, không chỉ là kiểm tra định dạng: không ai yêu cầu được 100.000 dòng trong một request.

### 4.5 Bảo vệ tầng service được gọi từ nhiều nơi

Bối cảnh: `ProductService.importProduct` được gọi từ REST API và từ Kafka consumer nhận sản phẩm đồng bộ từ hệ thống của người bán lớn. Consumer không đi qua Spring MVC, nên không có validation ở controller.

```java
import jakarta.validation.Valid;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

@Service
@Validated                                             // bật method validation cho bean này
public class ProductService {

    public ProductDto importProduct(@Valid ProductRequest req) {   // kiểm tra trước khi method chạy
        // ... lưu sản phẩm
        return toDto(req);
    }
}
```

```java
@KafkaListener(topics = "seller-products")
void onMessage(ProductRequest req) {
    try {
        productService.importProduct(req);
    } catch (ConstraintViolationException e) {
        deadLetter.send(req, e.getMessage());          // dữ liệu sai: đưa vào hàng lỗi, không thử lại
    }
}
```

Ở consumer, dữ liệu sai là lỗi **không thử lại được**: thử lại 10 lần vẫn sai. Bắt `ConstraintViolationException` riêng và đưa vào hàng lỗi (dead letter) thay vì để cơ chế retry chạy vô ích.

Lưu ý proxy (mục 3.4): nếu một method khác của `ProductService` gọi `this.importProduct(...)`, validation không chạy. Gọi qua bean khác, hoặc tách phần cần validate thành bean riêng.

**Kiểm chứng:** test `@SpringBootTest` gọi `productService.importProduct` với DTO sai qua bean (đã được Spring bọc proxy), khẳng định `ConstraintViolationException`; test cùng dữ liệu qua method gọi nội bộ để thấy và ghi lại giới hạn self-invocation.

### 4.6 Không cho ứng dụng khởi động với cấu hình sai

Bối cảnh: cấu hình cổng thanh toán thiếu `merchant-id` trên môi trường staging; ứng dụng vẫn chạy, lỗi chỉ lộ ra khi khách bấm thanh toán.

```java
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "shopnow.payment")
public record PaymentProperties(
        @NotBlank String merchantId,
        @NotBlank String baseUrl,
        @NotNull Duration timeout) {}
```

Thiếu `shopnow.payment.merchant-id`, ứng dụng dừng lúc khởi động với thông báo chỉ rõ thuộc tính nào sai. Lỗi được phát hiện lúc deploy (readiness không bao giờ "xanh", rolling update dừng lại), không phải lúc khách thanh toán. Bài [IoC và Dependency Injection](spring-ioc-di) có ví dụ đầy đủ về cách dùng `@ConfigurationProperties`.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây có chung một đặc điểm: không có exception, ràng buộc chỉ lặng lẽ không chạy, hoặc chạy nhưng trả lỗi sai mã.

### 5.1 Group làm mất ràng buộc `Default`

- **Triệu chứng:** sau khi thêm `@Validated(OnCreate.class)`, các kiểm tra cũ (`@NotBlank`, `@Min`, ràng buộc cấp class) ngừng có tác dụng.
- **Nguyên nhân:** validator chỉ chạy constraint thuộc group được yêu cầu; constraint không ghi group thuộc `Default` và bị bỏ qua (mục 3.3, đã chạy thử).
- **Cách phát hiện:** test gửi dữ liệu sai cho từng ràng buộc qua đúng endpoint có group; so số lỗi với khi dùng `@Valid`.
- **Cách sửa:** cho group kế thừa `Default` (`interface OnCreate extends Default {}`) hoặc gọi `@Validated({OnCreate.class, Default.class})`; cân nhắc tách DTO.

### 5.2 Thiếu `@Valid` để cascade

- **Triệu chứng:** object lồng nhau hoặc phần tử trong list chứa dữ liệu sai vẫn được nhận.
- **Nguyên nhân:** validator không đi vào object con nếu không có `@Valid` trên field hoặc trên kiểu phần tử (mục 3.1).
- **Cách phát hiện:** test với dữ liệu sai ở cấp lồng nhau (`variants[0].quantity = 0`).
- **Cách sửa:** `@Valid Address address`, `List<@Valid VariantLine> variants`, `Map<String, @Valid Option>`.

### 5.3 `ConstraintViolationException` thành lỗi 500

- **Triệu chứng:** dữ liệu sai từ client làm API trả 500 và bật cảnh báo "lỗi hệ thống"; log có `ConstraintViolationException`.
- **Nguyên nhân:** validation ở tầng service (hoặc controller có `@Validated` ở class trên Spring cũ) ném `ConstraintViolationException`, Spring MVC không có handler mặc định cho nó (mục 3.2).
- **Cách phát hiện:** theo dõi tỉ lệ 500 theo loại exception; test gửi dữ liệu sai qua endpoint gọi service có `@Validated`.
- **Cách sửa:** thêm `@ExceptionHandler(ConstraintViolationException.class)` trả 400 (mục 4.3).

### 5.4 Self-invocation bỏ qua validation tầng service

- **Triệu chứng:** method có `@Valid` trên tham số nhận dữ liệu sai khi được gọi từ một method khác của cùng class.
- **Nguyên nhân:** lời gọi qua `this` không đi qua proxy của `MethodValidationPostProcessor` (mục 3.4, đã chạy thử).
- **Cách phát hiện:** debug thấy không có frame proxy (`MethodValidationInterceptor`) trong stack trace; test gọi qua method trung gian.
- **Cách sửa:** gọi qua bean khác; validate ở điểm vào (controller, consumer) và chỉ dùng validation tầng service như lớp phòng thủ thêm.

:::pitfall Thiếu starter thì không có gì chạy cả
Dự án chỉ có `jakarta.validation-api` (ví dụ kéo vào gián tiếp qua thư viện khác) mà không có `spring-boot-starter-validation` thì annotation vẫn biên dịch nhưng không có cài đặt nào kiểm tra. Mọi `@Valid` đều im lặng. Kiểm tra `hibernate-validator` có trong `mvn dependency:tree` và luôn có ít nhất một test gửi dữ liệu sai.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại các lựa chọn khi đặt quy tắc kiểm tra dữ liệu vào ứng dụng Spring.

**`@Valid` hay `@Validated`:**

| Tiêu chí | `@Valid` (Jakarta) | `@Validated` (Spring) |
|---|---|---|
| Nhận group | Không (luôn `Default`) | Có |
| Đặt trên tham số `@RequestBody` | Có | Có |
| Đánh dấu cascade trên field, phần tử | Có (chỉ `@Valid` làm được) | Không |
| Đặt trên class để bật method validation | Không | Có |
| Dùng cho `@ConfigurationProperties` | Không | Có |

**Đặt quy tắc ở đâu:**

| Loại quy tắc | Nơi đặt | Ví dụ |
|---|---|---|
| Định dạng, giới hạn một trường | Annotation trên DTO | `@NotBlank`, `@Size`, `@Pattern` |
| Quan hệ giữa các trường trong cùng request | Constraint cấp class | `@PriceRange` |
| Khác nhau theo thao tác | Group (ít) hoặc DTO riêng (nhiều) | `id` rỗng khi tạo |
| Cần đọc dữ liệu khác, phụ thuộc trạng thái | Service, trong transaction | SKU chưa tồn tại, voucher còn lượt |
| Toàn vẹn dữ liệu bắt buộc | Database | `NOT NULL`, `UNIQUE`, `CHECK` |

**Cây quyết định nhanh:**

```text
Quy tắc cần kiểm tra?
├─ Nhìn dữ liệu request là biết đúng/sai?
│   ├─ Một trường           → annotation trên field
│   └─ Nhiều trường          → constraint cấp class, gắn lỗi vào trường cụ thể
├─ Cần đọc database, dịch vụ khác → service (+ UNIQUE/CHECK ở database)
└─ Đi vào từ đâu?
    ├─ REST body             → @Valid / @Validated(group extends Default)
    ├─ Tham số đơn           → ràng buộc trực tiếp (Spring 6.1+)
    ├─ Kafka, job            → @Validated ở class service + bắt ConstraintViolationException
    └─ Cấu hình              → @Validated + @ConfigurationProperties
Luôn: một advice xử lý cả 3 exception, trả 400 với danh sách {field, code, message}
```

## 7. Góc phỏng vấn

Câu hỏi validation thường bắt đầu từ `@Valid` và `@Validated`, rồi đi vào "vì sao annotation không chạy" để xem bạn có hiểu cơ chế.

:::interview "@Valid khác @Validated thế nào? Khi nào dùng cái nào?"
**Ý chính:**

1. `@Valid` là của Jakarta Bean Validation: kích hoạt kiểm tra và đánh dấu cascade vào object lồng nhau, không nhận group.
2. `@Validated` là của Spring: nhận group (`@Validated(OnCreate.class)`); đặt ở class thì bật method validation qua proxy AOP; dùng cho `@ConfigurationProperties`.
3. Trên `@RequestBody`, cả hai đều kích hoạt validation và lỗi là `MethodArgumentNotValidException` (400). Cascade trong DTO thì luôn dùng `@Valid`.

**Điểm cộng:** nêu bẫy group bỏ qua ràng buộc `Default` và cách sửa bằng `interface OnCreate extends Default`; nêu từ Spring 6.1 tham số `@RequestParam` được kiểm tra tự động với `HandlerMethodValidationException`.

**Câu trả lời bị trừ điểm:** "hai cái giống nhau, chỉ khác package".
:::

:::interview "Annotation @NotBlank trên DTO không có tác dụng. Bạn kiểm tra những gì?"
**Trả lời theo ba câu hỏi:**

- **Có người kiểm tra không:** có `spring-boot-starter-validation` (Hibernate Validator) chưa?
- **Có ai kích hoạt không:** tham số có `@Valid`/`@Validated` chưa; object lồng nhau, phần tử list có `@Valid` chưa; với service: class có `@Validated` chưa, lời gọi có đi qua proxy không (self-invocation), method có `private`/`final` không.
- **Group có khớp không:** endpoint có dùng `@Validated(SomeGroup.class)` mà group không kế thừa `Default` không.

**Điểm cộng:** viết một test gửi dữ liệu sai cho từng ràng buộc quan trọng để những lỗi này không lặp lại.

**Câu trả lời bị trừ điểm:** đoán ngẫu nhiên "chắc thiếu annotation" mà không có quy trình kiểm tra.
:::

## Key takeaways

- Bean Validation chỉ khai báo ràng buộc; Spring quyết định khi nào gọi nó, và thiếu starter thì không có gì chạy.
- `@Valid` kích hoạt và cascade; `@Validated` thêm group và bật method validation qua proxy cho bean.
- Group chỉ chạy ràng buộc thuộc group đó; cho `OnCreate extends Default` để không mất kiểm tra cũ.
- Mỗi điểm gọi ném exception riêng; một advice xử lý cả ba và trả 400 với `{field, code, message}`.
- Quan hệ giữa các trường dùng constraint cấp class; quy tắc cần đọc database thuộc về service.
