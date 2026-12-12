---
id: art-chain-of-responsibility-pattern
slug: chain-of-responsibility-pattern
title: "Chain of Responsibility: chuyền yêu cầu qua chuỗi handler"
summary: "Xây pipeline bằng Chain of Responsibility trong Spring Boot 3: ba kiểu cài (danh sách + vòng lặp, setNext, kiểu bọc Servlet Filter / Spring Security), đo metric từng bước và xử lý fail-open/fail-closed."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 21
tags: [chain-of-responsibility, behavioral, filter, pipeline, short-circuit, spring]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-48, q-design-pattern-49]
relatedArticles: [decorator-pattern, command-pattern, extensible-design-patterns, mediator-pattern]
---

Trước khi chốt một đơn hàng, backend phải kiểm tra lần lượt: giỏ hàng có trống không, tài khoản có bị khoá không, có vượt hạn mức trong ngày không, kho còn hàng không, và gọi dịch vụ chấm điểm gian lận. Nếu dồn tất cả vào một hàm `validate()` dài 150 dòng lồng `if-else`, chỉ một lần chỉnh sửa vô tình đảo bước gọi API gian lận (tính phí theo request) lên trước bước kiểm tra giỏ rỗng là hoá đơn đối tác cuối tháng tăng gấp ba. **Chain of Responsibility** tách mỗi bước thành một handler độc lập, xếp thành chuỗi có thứ tự rõ ràng và cho phép dừng sớm — chính là cơ chế đứng sau Servlet `Filter` và Spring Security `SecurityFilterChain` bạn dùng hàng ngày.

*(Đã nắm khái niệm cơ bản? Bạn có thể lướt Mục 1 rồi xuống thẳng Mục 2–3 để xem cách sắp thứ tự tập trung trong Spring Boot, gắn Micrometer metric từng bước, và kiến trúc hai tầng của Spring Security FilterChain.)*

## 1. Bài toán thực tế và bản chất của Chain of Responsibility

### 1.1 Nỗi đau trong codebase thực tế

Hàm kiểm tra đơn hàng ban đầu của **ShopNow** gom toàn bộ năm luật vào chung một method:

```java
// TRƯỚC KHI TÁCH CHUỖI: nhiều đội cùng sửa chung 1 hàm, thứ tự dễ bị đảo nhầm
@Service
public class OrderValidationService {
    public CheckResult validate(PlaceOrderRequest req) {
        if (fraudClient.score(req) > 80) {               // LỖI TỐN TIỀN: gọi API ngoài trước cả giỏ rỗng!
            return CheckResult.rejected("FRAUD", "Nghi ngờ gian lận");
        }
        if (req.items().isEmpty()) {
            return CheckResult.rejected("EMPTY_CART", "Giỏ hàng trống");
        }
        if (customerRepo.isBlocked(req.customerId())) {
            return CheckResult.rejected("BLOCKED", "Tài khoản bị khoá");
        }
        if (orderRepo.countToday(req.customerId()) >= 20) {
            return CheckResult.rejected("LIMIT", "Vượt hạn mức mua trong ngày");
        }
        // Đội Chống gian lận sắp xin chèn thêm bước "thiết bị đáng ngờ" vào giữa!
        return CheckResult.ok();
    }
}
```

Khi đội Chống gian lận muốn thêm bước kiểm tra thiết bị đáng ngờ, họ buộc phải mở file của đội Đặt hàng, chèn vào giữa khối `if`, thêm dependency vào constructor và dễ làm xáo trộn thứ tự các bước cũ.

### 1.2 Bản chất và mô hình tư duy

**Chain of Responsibility** chuyền một yêu cầu qua một **chuỗi handler**; mỗi mắt xích (**handler**) làm đúng một trách nhiệm: **xử lý**, **chuyển tiếp** cho mắt xích kế tiếp (**successor/next**), hoặc **dừng chuỗi ngay lập tức** (**short-circuit**). Bên gửi không cần biết handler nào sẽ chặn hoặc xử lý yêu cầu, và bạn có thể thêm, bớt hay sắp lại chuỗi mà không sửa nội bộ các handler còn lại.

```text
  Order -> [Giỏ] -> [Tài khoản] -> [Hạn mức] -> [Kho] -> [Gian lận]
             |          |              |
          từ chối    từ chối        từ chối (short-circuit)
```

Mô hình tư duy quan trọng nhất: **thứ tự chuỗi là luật nghiệp vụ, không phải chi tiết kỹ thuật**. Luôn đặt bước **rẻ và tỷ lệ từ chối cao** lên đầu (kiểm tra RAM, validate dữ liệu), bước **tốn tài nguyên** (query DB, gọi API tính phí bên ngoài) xuống cuối.

## 2. Kiểu Danh sách + Vòng lặp trong Spring Boot 3 (Khuyên dùng cho Validation)

Trong các bài toán kiểm tra tuần tự nhiều điều kiện, cách hiện đại và ít lỗi nhất trong Spring là tách handler ra khỏi trách nhiệm nối `next`: bộ điều phối giữ `List<OrderCheck>` và chạy vòng lặp, còn mỗi handler chỉ trả về kết quả đạt hay từ chối.

### 2.1 Luồng short-circuit và 4 quy tắc kết thúc chuỗi

Khi một bước rẻ như `PurchaseLimitCheck` từ chối, vòng lặp dừng ngay lập tức — bước đắt tiền `FraudScoreCheck` hoàn toàn không bị gọi:

```flow
title: Pipeline kiểm tra đơn: dừng sớm khi gặp bước từ chối đầu tiên
actors: OrderValidator, NonEmptyCartCheck, PurchaseLimitCheck, FraudScoreCheck
OrderValidator -> NonEmptyCartCheck: check(request) | Bước rẻ nhất chạy đầu tiên.
NonEmptyCartCheck --> OrderValidator: ok
OrderValidator -> PurchaseLimitCheck: check(request)
PurchaseLimitCheck --> OrderValidator: rejected("LIMIT") | Khách đã đặt 20 đơn hôm nay.
note FraudScoreCheck: không bao giờ được gọi trong request này
OrderValidator -> OrderValidator: trả ngay rejected("LIMIT") | Short-circuit tiết kiệm 1 lượt gọi API gian lận.
```

Tuỳ bài toán nghiệp vụ, một chuỗi handler có 4 quy tắc kết thúc khác nhau — hãy chọn rõ trước khi viết code:

| Quy tắc kết thúc | Cách hoạt động | Ví dụ tại ShopNow |
|---|---|---|
| **Tất cả phải đạt (Fail-fast)** | Dừng ngay ở lần từ chối đầu tiên | Chuỗi kiểm tra đơn hàng `OrderValidator` |
| **Người đầu tiên xử lý** | Handler đầu tiên nhận việc thì xử lý và dừng | Duyệt hoàn tiền theo cấp (Mục 3.1) |
| **Gom mọi lỗi (Collect-all)** | Chạy hết chuỗi, gom tất cả vi phạm | Kiểm tra form đăng ký người bán (15 trường) |
| **Pipeline biến đổi** | Mỗi bước biến đổi ngữ cảnh rồi truyền tiếp | Tính giá: giá gốc -> khuyến mãi -> voucher -> làm tròn |

### 2.2 Khai báo thứ tự tập trung, đo Micrometer metric và Unit Test

Thay vì rải `@Order(10)`, `@Order(20)` trên từng file (rất khó nhìn tổng thể chuỗi và dễ trùng số), hãy khai báo thứ tự **tập trung ở một `@Configuration`** đọc từ trên xuống dưới:

```java
public interface OrderCheck {
    String name();
    CheckResult check(PlaceOrderRequest req);
}

@Component
class NonEmptyCartCheck implements OrderCheck {
    @Override
    public String name() { return "non-empty-cart"; }

    @Override
    public CheckResult check(PlaceOrderRequest req) {
        return req.items().isEmpty()
            ? CheckResult.rejected("EMPTY_CART", "Giỏ hàng trống")
            : CheckResult.ok();
    }
}

@Configuration
class OrderValidationConfig {
    @Bean
    OrderValidator orderValidator(NonEmptyCartCheck cart,
                                  BlockedCustomerCheck blocked,
                                  PurchaseLimitCheck limit,
                                  StockCheck stock,
                                  FraudScoreCheck fraud,
                                  MeterRegistry registry) {
        // Đọc 1 dòng thấy ngay thứ tự: rẻ trước -> đắt sau
        return new OrderValidator(List.of(cart, blocked, limit, stock, fraud), registry);
    }
}
```

Bộ điều phối `OrderValidator` đo luôn thời gian và đếm tỷ lệ từ chối của từng bước bằng Micrometer — biến chuỗi kiểm tra từ "hộp đen" thành dữ liệu quan sát được trên dashboard:

```java
public class OrderValidator {
    private final List<OrderCheck> checks;
    private final MeterRegistry registry;

    public OrderValidator(List<OrderCheck> checks, MeterRegistry registry) {
        this.checks = List.copyOf(checks);
        this.registry = registry;
    }

    public CheckResult validate(PlaceOrderRequest req) {
        for (OrderCheck check : checks) {
            CheckResult result = registry.timer("order.check", "check", check.name())
                .record(() -> check.check(req));
            if (result.isRejected()) {
                // Chỉ gắn tag 'code' vì tập mã lỗi cố định và nhỏ; KHÔNG gắn orderId/message
                registry.counter("order.check.rejected", "check", check.name(), "code", result.code())
                    .increment();
                return result;
            }
        }
        return CheckResult.ok();
    }
}
```

Còn với form đăng ký người bán 15 trường cần báo **tất cả lỗi cùng lúc** (biến thể Collect-all), bạn giữ nguyên cấu trúc handler nhưng bỏ short-circuit: `checks.stream().flatMap(c -> c.check(app).stream()).toList()` — lưu ý mọi bước trong biến thể này phải độc lập (không giả định bước trước đã pass) và tách các kiểm tra gọi API ngoài ra chạy sau cùng.

Kiểm chứng cả hành vi short-circuit lẫn metric bằng `SimpleMeterRegistry` mà không cần Spring context:

```java
@Test
void shortCircuitsOnLimitCheckAndNeverInvokesFraudCheck() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    OrderCheck limitFail = stubCheck("purchase-limit", CheckResult.rejected("LIMIT", "Quá hạn mức"));
    OrderCheck fraudSpy = mock(OrderCheck.class);
    when(fraudSpy.name()).thenReturn("fraud-score");

    OrderValidator validator = new OrderValidator(List.of(limitFail, fraudSpy), registry);
    CheckResult result = validator.validate(sampleRequest());

    assertThat(result.code()).isEqualTo("LIMIT");
    verify(fraudSpy, never()).check(any());
    assertThat(registry.counter("order.check.rejected", "check", "purchase-limit", "code", "LIMIT").count())
        .isEqualTo(1.0);
}
```

## 3. Hai kiểu kinh điển khác: `setNext()` phân cấp và Kiểu bọc (Servlet Filter / Spring Security)

Danh sách + vòng lặp rất gọn cho kiểm tra tuần tự, nhưng có hai bài toán đòi hỏi cấu trúc khác: **tìm cấp đủ thẩm quyền xử lý** và **chạy logic cả trước lẫn sau phần còn lại (around handler)**.

### 3.1 Kiểu `setNext()` cổ điển: duyệt hoàn tiền theo cấp thẩm quyền

Tại ShopNow, yêu cầu hoàn tiền dưới 500.000 do nhân viên CSKH duyệt, dưới 5.000.000 chuyển Trưởng nhóm, trên nữa chuyển Giám đốc. Mỗi handler giữ tham chiếu `next` và tự quyết định xử lý hay đẩy lên cấp trên:

```flow
title: Kiểu setNext(): chuyền yêu cầu hoàn tiền 3.000.000 tới đúng cấp đủ thẩm quyền
actors: RefundService, CSKH (<= 500k), Trưởng nhóm (<= 5tr), Giám đốc
RefundService -> CSKH (<= 500k): approve(3.000.000)
CSKH (<= 500k) -> Trưởng nhóm (<= 5tr): vượt 500k -> next.approve(...) | Handler tự chuyển tiếp.
Trưởng nhóm (<= 5tr) -> Trưởng nhóm (<= 5tr): kiểm tra lịch sử đơn & lý do
Trưởng nhóm (<= 5tr) --> RefundService: APPROVED bởi Trưởng nhóm | Đủ thẩm quyền -> dừng chuỗi.
note Giám đốc: không được gọi
```

Kết hợp một chút [Template Method](template-method-pattern) (`final approve()`) để gom logic chuyển tiếp và trường hợp rơi khỏi cuối chuỗi về một chỗ:

```java
public abstract class RefundApprover {
    private RefundApprover next;

    public RefundApprover then(RefundApprover next) {
        this.next = next;
        return next;
    }

    public final Decision approve(Refund refund) {
        if (canHandle(refund)) {
            return decide(refund);
        }
        if (next == null) {
            return Decision.rejected("Không có cấp nào đủ thẩm quyền duyệt"); // chốt cuối chuỗi
        }
        return next.approve(refund);
    }

    protected abstract boolean canHandle(Refund refund);
    protected abstract Decision decide(Refund refund);
}
```

Luôn đảm bảo có chốt an toàn khi `next == null` (hoặc cấp cao nhất luôn xử lý) để yêu cầu không biến mất trong im lặng, và không nối thành vòng lặp (`A -> B -> A` sẽ nổ `StackOverflowError`).

### 3.2 Kiểu bọc (Around Handler): Servlet `Filter` và Spring Security `FilterChain`

Khi handler cần chạy code **cả lúc request đi vào lẫn lúc response đi ra** (đo tổng latency, mở/đóng MDC tracing, nén response, bọc transaction), chuỗi dùng cơ chế truyền `FilterChain` vào giữa hàm — giống cơ chế **middleware**.

```flow
title: Servlet FilterChain: mỗi filter bọc cả chiều vào và chiều ra của request
actors: Tomcat, LoggingFilter, AuthFilter, DispatcherServlet
Tomcat -> LoggingFilter: doFilter(req, res, chain)
LoggingFilter -> LoggingFilter: lưu startTime, gắn traceId vào MDC | Code chiều vào (before).
LoggingFilter -> AuthFilter: chain.doFilter(req, res)
AuthFilter -> AuthFilter: kiểm tra JWT token
AuthFilter -> DispatcherServlet: chain.doFilter(req, res) | Hợp lệ -> chuyển vào Spring MVC.
DispatcherServlet --> AuthFilter: HTTP 200
AuthFilter --> LoggingFilter: trả về
LoggingFilter -> LoggingFilter: ghi log status 200 + latency, dọn MDC | Code chiều ra (after).
note AuthFilter: Token sai -> ghi 401 và return ngay, KHÔNG gọi chain.doFilter()
```

Trong Spring Boot 3, một filter chặn xác thực chuẩn luôn kế thừa `OncePerRequestFilter` và nhớ **`return` ngay sau khi ghi lỗi** để dừng chuỗi:

```java
@Component
public class ApiKeyAuthFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest req,
                                    HttpServletResponse res,
                                    FilterChain chain) throws ServletException, IOException {
        if (!isValidKey(req.getHeader("X-Api-Key"))) {
            res.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid API key");
            return; // BẮT BUỘC return để dừng chuỗi, không gọi chain.doFilter!
        }
        chain.doFilter(req, res); // chuyển tiếp cho filter kế tiếp / DispatcherServlet
    }
}
```

**Spring Security là Chain of Responsibility hai tầng:** một Servlet Filter duy nhất (`FilterChainProxy`) giữ danh sách các bean `SecurityFilterChain`. Với mỗi request, nó chọn chuỗi **đầu tiên** có `securityMatcher` khớp đường dẫn (kiểu *người đầu tiên xử lý* — vì vậy chuỗi có matcher rộng `/**` luôn phải đứng cuối cùng với `@Order` cao hơn), rồi chạy hơn chục filter bảo mật bên trong chuỗi đó (CORS, CSRF, JWT/Auth, Authorization) theo kiểu bọc. Khi debug lỗi 401/403 khó hiểu, chỉ cần bật `logging.level.org.springframework.security=DEBUG` để in ra danh sách filter thực tế request vừa đi qua.

**Phân biệt nhanh 3 điểm chặn trong Spring Web:**

- **Servlet `Filter` / Spring Security:** chạy ngoài cùng trước `DispatcherServlet`; dùng cho xác thực, CORS, nén gzip, request logging/MDC.
- **`HandlerInterceptor` (Spring MVC):** chạy sau `DispatcherServlet`, biết rõ controller method (`HandlerMethod`) và annotation trên endpoint (`preHandle` / `postHandle` / `afterCompletion`); hợp cho kiểm tra header/quyền đặc thù theo endpoint.
- **Spring AOP (`@Around`):** chặn ở mức **method của bean**, không phụ thuộc HTTP; hợp cho audit log nghiệp vụ ở tầng `@Service`, retry, đo metric hàm nội bộ.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Thứ tự ngầm do rải `@Order` rời rạc hoặc trùng giá trị

- **Triệu chứng:** Bước gọi API chấm điểm gian lận chạy trước bước kiểm tra giỏ rỗng; hoặc hai bean cùng gắn `@Order(20)` lúc chạy trước lúc chạy sau giữa hai bản build khác nhau.
- **Nguyên nhân:** Thứ tự nằm rải rác trên từng class `@Component` nên dev mới không nhìn thấy toàn cảnh chuỗi khi thêm bean mới, hoặc vô tình đặt trùng số `@Order`.
- **Cách phát hiện:** Rà các bean trong cùng chuỗi thấy dùng `@Order` phân tán mà không có unit test khẳng định thứ tự thực tế của `List<Handler>`.
- **Cách sửa:** Khai báo thứ tự tường minh trong một `@Configuration` (`List.of(...)`); nếu buộc dùng `@Order` (như plugin động) thì để khoảng cách (10, 20, 30) và viết integration test khẳng định đúng danh sách tên handler theo thứ tự kỳ vọng.

### 4.2 Quên `return` sau khi chặn hoặc gọi `chain.doFilter()` hai lần

- **Triệu chứng:** Request sai token vẫn trả về 401 nhưng log cho thấy controller bên trong vẫn thực thi (hoặc nổ `IllegalStateException: Cannot call sendError() after response has been committed`); ngược lại, một nhánh quên gọi `chain.doFilter()` khiến API trả về 200 rỗng không có body.
- **Nguyên nhân:** Trong kiểu bọc (Servlet Filter / middleware), code ghi lỗi rồi quên `return` nên rơi xuống dòng `chain.doFilter()` bên dưới; hoặc phân nhánh `if/else` phức tạp làm sót đường gọi `next`.
- **Cách phát hiện:** Viết `MockMvc` / unit test cho cả 2 nhánh (hợp lệ và bị chặn) dùng `verify(chain, never()).doFilter(...)` và `verify(chain, times(1)).doFilter(...)`.
- **Cách sửa:** Mọi nhánh trong Filter chỉ có 2 lối thoát rõ ràng: ghi response + `return`, hoặc gọi `chain.doFilter()` đúng một lần. Nếu không cần chạy logic sau phần còn lại, dùng kiểu **danh sách + vòng lặp** để triệt tiêu hẳn lỗi này.

### 4.3 Handler giữ trạng thái mutable hoặc gây side-effect giữa chuỗi kiểm tra

- **Triệu chứng:** Dưới tải, kết quả kiểm tra đơn của khách A bị lẫn sang khách B; hoặc bước 3 giữ chỗ tồn kho rồi bước 5 (gian lận) từ chối khiến hàng bị giữ oan không ai nhả.
- **Nguyên nhân:** Bean handler là singleton nhưng lưu dữ liệu request vào field; hoặc nhồi hành động ghi/thay đổi dữ liệu vào giữa một chuỗi kiểm tra có short-circuit.
- **Cách phát hiện:** Review PR thấy field không `final` trong handler, hoặc thấy lời gọi ghi DB / trừ kho / gửi message bên trong `OrderCheck`.
- **Cách sửa:** Giữ mọi handler hoàn toàn **stateless** và **chỉ đọc (read-only)** trong chuỗi kiểm tra; mọi tác dụng phụ (trừ kho, tạo đơn) chỉ chạy sau khi toàn bộ chuỗi đã trả về `OK`.

### 4.4 Không quyết định rõ Fail-open hay Fail-closed khi handler lỗi kỹ thuật

- **Triệu chứng:** Dịch vụ chấm điểm gian lận bên thứ 3 timeout 2 giây, toàn bộ khách hàng thật trên ShopNow không thể đặt hàng trong giờ vàng Flash Sale — hoặc ngược lại, hệ thống lặng lẽ cho qua mọi đơn gian lận mà không ai hay.
- **Nguyên nhân:** Để exception kỹ thuật (timeout, 503) tự quyết định luồng thay vì chốt chính sách nghiệp vụ rõ ràng cho từng bước.
- **Cách phát hiện:** Kiểm tra các handler gọi API ngoài xem đã bắt `TimeoutException`/`ResourceAccessException` chưa và có metric cảnh báo khi rơi vào fallback không.
- **Cách sửa:** Thống nhất rõ với đội nghiệp vụ cho từng bước: **fail-closed** (lỗi thì chặn, an toàn nhưng giảm doanh thu — hợp với kiểm tra số dư/tài khoản bị khoá) hay **fail-open** (lỗi thì tạm cho qua, ghi log + alert để hậu kiểm — hay dùng cho chấm điểm gian lận với đơn giá trị nhỏ).

:::pitfall Dùng Chain of Responsibility cho 2–3 bước cố định một đội sở hữu
Nếu một hàm chỉ kiểm tra 3 điều kiện đơn giản ổn định nhiều năm và cùng do một team quản lý, tách ra 1 interface + 3 class `@Component` + 1 `@Configuration` chỉ làm phân mảnh code. Gọi tuần tự 3 method `private` gọn và dễ đọc hơn nhiều.
:::

## 5. Trade-off và khi nào không dùng

So sánh ba cách cài đặt Chain of Responsibility để chọn đúng ngay từ đầu:

| Tiêu chí | Danh sách + vòng lặp | `setNext()` cổ điển | Kiểu bọc (Servlet Filter / Middleware) |
|---|---|---|---|
| Ai điều khiển việc đi tiếp | Bộ điều phối trung tâm | Từng handler | Từng handler |
| Chạy code *sau* phần còn lại | Không | Không (trừ khi tự viết thêm) | **Có** (around) |
| Khả năng đọc thứ tự | Tập trung 1 chỗ (`List.of`) | Phải lần theo chuỗi `then()` | Tập trung ở cấu hình chain |
| Rủi ro thường gặp | Thấp nhất | Quên nối `next`, vòng lặp vô hạn | Quên `return`, quên/gọi 2 lần `doFilter` |
| Hợp nhất khi | Kiểm tra đơn hàng, validation | Duyệt theo cấp thẩm quyền | Auth, logging/MDC, nén, transaction |

Cũng cần phân biệt rạch ròi giữa **Chain of Responsibility** và **[Decorator](decorator-pattern)**: cả hai đều có thể ghép nhiều đối tượng thành chuỗi, nhưng Decorator luôn giữ **cùng interface** với đối tượng gốc nhằm *bổ sung hành vi* (hiếm khi chặn hẳn lời gọi), còn Chain of Responsibility sinh ra để mỗi handler gánh một trách nhiệm độc lập và **chủ động dừng chuỗi (short-circuit)** khi thoả điều kiện hoặc từ chối.

**Khi nào KHÔNG dùng Chain of Responsibility:**

- Chỉ có 2–3 bước kiểm tra ổn định, ít thêm bớt, cùng một team sở hữu → gọi thẳng các hàm `private` tuần tự.
- Các bước có nhánh rẽ đồ thị phức tạp (nhảy qua lại, rẽ song song, retry độc lập từng bước) → dùng **State Machine** hoặc **Workflow Engine** thay vì cố uốn thành một chuỗi thẳng.

Cây quyết định nhanh:

```text
Số bước <= 3 và ổn định nhiều năm?     -> Gọi tuần tự method private
Nhiều bước, hay thêm bớt / nhiều team?
  |-- Chạy CẢ TRƯỚC VÀ SAU (around)?   -> Kiểu bọc (Filter/Middleware)
  |-- "Tìm cấp đầu tiên đủ thẩm quyền" -> setNext() / then() có chốt
  |-- Kiểm tra tuần tự, dừng khi lỗi?  -> List + vòng lặp (fail-fast)
  +-- Form gom toàn bộ lỗi một lần?    -> List + flatMap (collect-all)
```

## 6. Checklist khi Review PR

- **Thứ tự các handler có được khai báo tường minh ở một chỗ (hoặc có test khẳng định thứ tự) không?** Tránh rải `@Order` trùng số trên nhiều class rời rạc.
- **Bước rẻ và hay từ chối nhất có đứng trước bước gọi DB / API ngoài không?** Đảo nhầm thứ tự ở đây có thể gây đội chi phí API hoặc nghẽn DB ngay dưới tải.
- **Với Servlet `Filter` / kiểu bọc, mọi nhánh chặn có `return` ngay sau khi ghi lỗi và không bao giờ gọi `chain.doFilter()` 0 hoặc 2 lần không?**
- **Các handler có hoàn toàn stateless và không gây side-effect giữa chuỗi kiểm tra không?** Đảm bảo không có bước nào ghi DB hay trừ kho trước khi toàn chuỗi đạt.
- **Handler gọi dịch vụ ngoài đã định nghĩa rõ chính sách `fail-open` hay `fail-closed` kèm metric chưa?**

## 7. Góc phỏng vấn

:::interview "Chain of Responsibility là gì? Cho ví dụ Servlet Filter và cách một handler dừng chuỗi."
**Trả lời mẫu:** **Chain of Responsibility** chuyền một yêu cầu đi qua một **chuỗi handler**, mỗi handler phụ trách một việc riêng và có thể **xử lý**, **chuyển tiếp** hoặc **dừng chuỗi (short-circuit)** mà bên gửi không cần biết mắt xích nào xử lý.

- **Ví dụ Servlet `Filter` & Spring Security:** Mỗi filter cài `doFilter(req, res, chain)`. Code viết trước `chain.doFilter(req, res)` chạy ở chiều request đi vào (đọc token, gắn traceId MDC); code viết sau chạy ở chiều response đi ra (đo latency, dọn MDC). Để dừng chuỗi khi token sai, filter ghi response (như `res.sendError(401)`) và **`return` ngay mà không gọi `chain.doFilter()`**. Spring Security tổ chức thành chuỗi 2 tầng: `FilterChainProxy` chọn `SecurityFilterChain` khớp `securityMatcher` đầu tiên rồi chạy chuỗi filter bảo mật bên trong.
- **Trong nghiệp vụ:** Chuỗi kiểm tra đơn hàng đặt bước rẻ, hay từ chối trước (giỏ rỗng, tài khoản khoá), bước đắt tiền (API gian lận) ở sau cùng.

**Follow-up hay gặp:**
- *"Khác nhau giữa Servlet `Filter`, `HandlerInterceptor` và Spring AOP: nếu cần viết audit log nghiệp vụ thì chọn cái nào?"* → `Filter` chạy ở tầng Servlet trước `DispatcherServlet` (hợp auth, CORS, request/response logging thô); `HandlerInterceptor` ở tầng Spring MVC biết `HandlerMethod` (hợp kiểm tra header/quyền theo endpoint); còn **audit log nghiệp vụ** (ai đổi giá sản phẩm nào, cả khi gọi từ HTTP lẫn batch/Kafka) nên dùng **Spring AOP** hoặc ghi tường minh ở tầng `@Service` để không lệ thuộc vào giao thức HTTP.
- *"Chain of Responsibility khác Decorator ở điểm nào?"* → Decorator bọc đối tượng dưới **cùng một interface** để cộng dồn hành vi xung quanh đối tượng thật và thường đi hết tới lõi; còn Chain of Responsibility cho phép từng handler quyết định **dừng chuỗi (short-circuit)** hoặc tự xử lý trọn vẹn yêu cầu mà không chuyển tiếp nữa.

**Bị trừ điểm:** Không biết cách dừng chuỗi trong Servlet Filter (hoặc quên `return` sau `sendError`); không nhận ra thứ tự handler là luật nghiệp vụ ảnh hưởng trực tiếp tới chi phí và độ chính xác.
:::

:::interview "Chain of Responsibility kiểu `setNext()` cổ điển và kiểu danh sách + vòng lặp: khác nhau thế nào, chọn cái nào?"
**Trả lời mẫu:**
- **Kiểu `setNext()` cổ điển:** Mỗi handler giữ tham chiếu tới handler kế tiếp và tự quyết định gọi `next` hay không (ví dụ `staff.then(teamLead).then(director)` cho duyệt hoàn tiền theo cấp thẩm quyền). Phù hợp bài toán *"ai đủ thẩm quyền thì xử lý"*, nhưng thứ tự nằm rải theo các lời gọi `then()` và có rủi ro quên nối `next` hoặc nối thành vòng lặp.
- **Kiểu danh sách + vòng lặp:** Bộ điều phối giữ `List<OrderCheck>` khai báo tập trung ở `@Configuration`, handler chỉ trả `OK` hoặc `Rejected`, vòng lặp quyết định dừng sớm và đo luôn metric từng bước. Dễ đọc thứ tự, dễ test cô lập từng handler và không có lỗi quên gọi `next` — hợp nhất cho validation/pipeline tuần tự.
- **Kiểu bọc (Filter/Middleware):** Dùng khi handler cần chạy code **cả trước và sau** phần còn lại của chuỗi (đo tổng thời gian, mở/đóng MDC, transaction).

**Follow-up hay gặp:**
- *"Làm sao viết test khẳng định thứ tự handler trong Spring không bị ai đó vô tình đảo ngược?"* → Nếu khai báo tập trung ở `@Configuration`, viết unit/slice test inject `OrderValidator` (hoặc `List<OrderCheck>`) và khẳng định `checks.stream().map(OrderCheck::name)` khớp chính xác `containsExactly("non-empty-cart", "blocked-customer", "purchase-limit", "stock", "fraud-score")`.
- *"Fail-open và fail-closed khác nhau thế nào khi một handler gọi API ngoài bị timeout?"* → **Fail-closed** chặn luôn request khi dịch vụ kiểm tra lỗi (ưu tiên an toàn, dùng cho auth hoặc kiểm tra hạn mức tài chính); **Fail-open** tạm cho request đi qua kèm log/metric cảnh báo để không mất doanh thu khi dịch vụ phụ gặp sự cố (thường cân nhắc cho bước chấm điểm gian lận với đơn giá trị nhỏ).

**Bị trừ điểm:** Dùng `@Order` trùng giá trị trên hai bean rồi mặc nhiên tin thứ tự được bảo đảm; hoặc chọn kiểu `setNext()` rườm rà cho một chuỗi validation đơn giản.
:::

## Key takeaways

- Chain of Responsibility tách mỗi bước xử lý thành một handler độc lập có quyền xử lý, chuyển tiếp hoặc dừng chuỗi (short-circuit).
- Thứ tự handler là luật nghiệp vụ: đặt bước rẻ và hay từ chối lên trước, bước gọi DB/API ngoài xuống sau, và khai báo thứ tự tập trung ở một chỗ kèm test.
- Chọn đúng kiểu: danh sách + vòng lặp cho validation tuần tự; `setNext()` cho duyệt theo cấp; kiểu bọc (`Filter`/Spring Security) khi cần chạy cả trước và sau.
- Giữ handler hoàn toàn stateless, chỉ đọc trong chuỗi kiểm tra, và luôn nhớ `return` ngay khi chặn trong Servlet `Filter`.
- Quyết định rõ chính sách `fail-open` hay `fail-closed` kèm Micrometer metric cho từng bước gọi dịch vụ ngoài.
