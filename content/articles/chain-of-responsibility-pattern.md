---
id: art-chain-of-responsibility-pattern
slug: chain-of-responsibility-pattern
title: "Chain of Responsibility: chuyền yêu cầu qua chuỗi handler"
summary: "Chuyền yêu cầu qua chuỗi handler: mỗi handler xử lý, chuyển tiếp hoặc dừng chuỗi. Ba kiểu cài (setNext, danh sách + vòng lặp, kiểu bọc như servlet Filter), thứ tự là luật nghiệp vụ, các bẫy trong Spring."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 17
tags: [chain-of-responsibility, behavioral, filter, pipeline, short-circuit, spring]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-48, q-design-pattern-49]
relatedArticles: [decorator-pattern, command-pattern, extensible-design-patterns, mediator-pattern]
---

Trước khi nhận một đơn hàng, hệ thống phải qua năm bước kiểm tra: giỏ hàng hợp lệ, khách không bị khoá, không vượt hạn mức mua, còn hàng, điểm gian lận thấp. Viết thành một method 150 dòng với `if` lồng nhau thì thêm một bước là phải chen vào giữa, và không ai chắc thứ tự đúng là gì. Chain of Responsibility là pattern biến mỗi bước thành một **handler** độc lập, xếp thành chuỗi, mỗi handler được quyền **dừng chuỗi**. Servlet Filter và Spring Security filter chain là những ví dụ bạn dùng hằng ngày.

## 1. Tổng quan: Chain of Responsibility là gì và tại sao cần

Mục này trả lời: các bước kiểm tra tuần tự gây khó gì khi viết chung một chỗ, và chuỗi handler giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

Method `validate()` của **ShopNow** kiểm tra năm điều kiện trong một khối `if` lồng nhau. Đội chống gian lận muốn thêm bước "thiết bị đáng ngờ" giữa bước hạn mức và bước gian lận: phải sửa method của đội đặt hàng, chờ review. Một lần chỉnh sửa vô tình đưa bước chấm điểm gian lận (gọi API bên ngoài, tính phí mỗi lần) lên **trước** bước kiểm tra giỏ hàng rỗng; hoá đơn API tháng đó tăng gấp ba vì chấm điểm cả những giỏ hàng rỗng.

### 1.2 Chain of Responsibility là gì

**Chain of Responsibility** là pattern chuyền một yêu cầu qua một **chuỗi handler**; mỗi handler **xử lý**, **chuyển tiếp** cho handler kế tiếp, hoặc **dừng chuỗi** (short-circuit). Bên gửi yêu cầu không biết handler nào sẽ xử lý, và chuỗi có thể được sắp xếp lại mà không sửa từng handler.

Hình dung quy trình duyệt hoàn tiền: nhân viên chăm sóc khách hàng duyệt dưới 500.000; trên mức đó chuyển trưởng nhóm; trên 5.000.000 chuyển giám đốc. Ai cũng có thể từ chối và dừng quy trình. Phép so sánh dừng ở chỗ: trong code, chuỗi thường được dựng từ cấu hình hoặc danh sách bean, và thứ tự là thứ bạn phải kiểm thử.

```text
 Đơn hàng --> [Giỏ hàng] --> [Khách bị khoá] --> [Hạn mức] --> [Tồn kho] --> [Gian lận] --> nhận đơn
                 |               |                  |
              từ chối         từ chối            từ chối   (dừng chuỗi, các bước sau không chạy)
```

### 1.3 Dùng để làm gì

- Kiểm tra đơn hàng nhiều bước, xử lý webhook, import dữ liệu qua nhiều bước làm sạch.
- Duyệt theo cấp: hoàn tiền, giảm giá đặc biệt, đơn có giá trị lớn.
- Tầng web: servlet `Filter`, `SecurityFilterChain` (xác thực, CORS, CSRF...), `HandlerInterceptor` của Spring MVC.
- Middleware: mỗi lớp làm việc trước và sau khi gọi lớp kế tiếp.

### 1.4 Vì sao chọn (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `if` lồng nhau trong một method | Đọc một chỗ | Khó thêm bớt, khó test riêng, nhiều đội sửa chung | 2–3 bước cố định |
| Gọi lần lượt các method private | Đơn giản, rõ thứ tự | Vẫn một class; đội khác không thêm bước được | Ít bước, một đội sở hữu |
| **Chain of Responsibility** | Mỗi bước một class, test riêng, thêm bớt không sửa bước khác | Thứ tự phân tán nếu không cẩn thận | Nhiều bước, hay thêm bớt, nhiều đội |

**Khi nào không nên dùng:** ba bước cố định không đổi trong nhiều năm; một method gọi lần lượt ba method private rõ ràng hơn một chuỗi handler.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Decorator pattern](decorator-pattern) (chuỗi object cùng interface).

- **Mục 2**: thuật ngữ.
- **Mục 3**: ba kiểu cài đặt: danh sách + vòng lặp, `setNext()` cổ điển, kiểu bọc như servlet Filter (có sơ đồ động).
- **Mục 4**: chuỗi kiểm tra đơn hàng trong Spring; chuỗi duyệt hoàn tiền.
- **Mục 5–6**: bẫy (thứ tự, quên gọi `next`) và so sánh.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Handler** | Một mắt xích, xử lý hoặc chuyển tiếp | `PurchaseLimitCheck` |
| **Chain** | Chuỗi handler theo thứ tự | Danh sách `OrderCheck` |
| **Short-circuit** | Handler dừng chuỗi, các handler sau không chạy | Giỏ hàng rỗng: từ chối ngay |
| **Successor / next** | Handler kế tiếp | field `next` hoặc tham số `chain` |
| **Around handler** | Handler chạy được cả trước và sau phần còn lại của chuỗi | Servlet `Filter` |
| **Fail-open / fail-closed** | Khi handler lỗi kỹ thuật: cho qua hay chặn | Dịch vụ gian lận timeout: chặn hay cho qua? |

**Mô hình tư duy:** thứ tự chuỗi là **luật nghiệp vụ**, không phải chi tiết kỹ thuật. Quy tắc mặc định: kiểm tra **rẻ** và **hay từ chối** đặt trước; kiểm tra **đắt** (gọi dịch vụ ngoài) đặt sau.

## 3. Cơ chế hoạt động

### 3.1 Kiểu danh sách + vòng lặp

Bộ điều phối giữ danh sách handler và vòng lặp; handler chỉ trả "đạt" hoặc "từ chối kèm lý do":

```flow
title: Pipeline kiểm tra đơn: một bước từ chối thì các bước sau không chạy
actors: OrderValidator, NonEmptyCartCheck, PurchaseLimitCheck, FraudScoreCheck
OrderValidator -> NonEmptyCartCheck: check(request)
NonEmptyCartCheck --> OrderValidator: ok | Bước rẻ chạy trước.
OrderValidator -> PurchaseLimitCheck: check(request)
PurchaseLimitCheck --> OrderValidator: rejected(LIMIT) | Khách đã mua 20 đơn hôm nay.
note FraudScoreCheck: không được gọi
OrderValidator -> OrderValidator: trả rejected(LIMIT) | Short-circuit: bước chấm điểm gian lận (gọi API ngoài, tốn phí) không chạy.
```

### 3.2 Kiểu `setNext()` cổ điển: duyệt hoàn tiền theo cấp

Mỗi handler giữ tham chiếu tới handler kế tiếp và tự quyết định có chuyển tiếp hay không. Hợp với bài toán "ai đủ thẩm quyền thì xử lý":

```flow
title: Duyệt hoàn tiền 3.000.000: chuyền lên tới cấp đủ thẩm quyền
actors: RefundService, Nhân viên CSKH (<= 500k), Trưởng nhóm (<= 5 triệu), Giám đốc
RefundService -> Nhân viên CSKH (<= 500k): approve(refund 3.000.000)
Nhân viên CSKH (<= 500k) -> Trưởng nhóm (<= 5 triệu): vượt thẩm quyền: next.approve(...) | Handler tự quyết định chuyển tiếp.
Trưởng nhóm (<= 5 triệu) -> Trưởng nhóm (<= 5 triệu): kiểm tra lý do, lịch sử khách
Trưởng nhóm (<= 5 triệu) --> RefundService: APPROVED bởi trưởng nhóm | Đã xử lý: không chuyển tiếp nữa.
note Giám đốc: không được gọi
```

### 3.3 Kiểu bọc: servlet Filter

Mỗi filter gọi `chain.doFilter(...)` ở **giữa** method của mình, nên chạy được code cả trước lẫn sau phần còn lại của chuỗi, giống Decorator:

```flow
title: Filter chain: mỗi filter chạy trước và sau phần còn lại
actors: Tomcat, LoggingFilter, AuthFilter, DispatcherServlet
Tomcat -> LoggingFilter: doFilter(req, res, chain)
LoggingFilter -> LoggingFilter: ghi thời điểm bắt đầu | Phần "trước".
LoggingFilter -> AuthFilter: chain.doFilter(...)
AuthFilter -> AuthFilter: token hợp lệ?
AuthFilter -> DispatcherServlet: chain.doFilter(...) | Hợp lệ: đi tiếp vào Spring MVC.
DispatcherServlet --> AuthFilter: response 200
AuthFilter --> LoggingFilter: trả về
LoggingFilter -> LoggingFilter: ghi status 200 và thời gian xử lý | Phần "sau": thấy được kết quả của cả chuỗi.
note AuthFilter: token sai thì trả 401 và KHÔNG gọi chain.doFilter
```

### 3.4 Bốn kiểu kết thúc chuỗi

Ba sơ đồ trên cho thấy chuỗi có thể kết thúc theo những quy tắc khác nhau. Chọn đúng quy tắc là quyết định thiết kế quan trọng nhất:

| Kiểu | Quy tắc | Ví dụ ShopNow |
|---|---|---|
| **Người đầu tiên xử lý** | Handler đầu tiên nhận việc thì dừng | Duyệt hoàn tiền theo cấp (mục 3.2) |
| **Tất cả phải đạt** | Dừng ở lần từ chối đầu tiên | Kiểm tra đơn hàng (mục 3.1) |
| **Gom mọi lỗi** | Chạy hết, trả danh sách mọi vi phạm | Kiểm tra form đăng ký người bán (mục 4.3) |
| **Pipeline biến đổi** | Mỗi handler sửa request rồi chuyển tiếp, không ai "từ chối" | Tính giá: giá gốc → khuyến mãi → voucher → làm tròn |

Những điểm cần cân nhắc với mọi kiểu:

1. **Request không ai xử lý.** Với kiểu "người đầu tiên", phải có handler cuối luôn xử lý (từ chối có lý do, hoặc cấp cao nhất), nếu không request rơi khỏi chuỗi mà không ai biết.
2. **Thứ tự quyết định chi phí và đúng sai.** Đặt bước rẻ, không có tác dụng phụ lên trước; bước gọi dịch vụ ngoài, tốn tiền (chấm điểm gian lận) xuống cuối.
3. **Handler có tác dụng phụ là nguy hiểm.** Một bước "giữ chỗ tồn kho" đặt giữa chuỗi kiểm tra, rồi bước sau từ chối đơn: hàng bị giữ mà không ai nhả. Chuỗi kiểm tra nên **chỉ đọc**; hành động có tác dụng phụ chạy sau khi cả chuỗi đã đạt.
4. **Chuỗi kiểu `setNext()` có rủi ro riêng**: nối nhầm tạo vòng (A → B → A) gây đệ quy vô hạn và `StackOverflowError`; chuỗi rất dài làm stack sâu. Kiểu danh sách và vòng lặp tránh được cả hai.

### 3.5 Filter chain của Spring Security

Spring Security là một Chain of Responsibility hai tầng:

1. Một filter servlet duy nhất (`FilterChainProxy`) được đăng ký vào Tomcat.
2. Nó giữ danh sách các `SecurityFilterChain`; với mỗi request, chọn chuỗi **đầu tiên** có `securityMatcher` khớp đường dẫn (ví dụ `/api/**` dùng xác thực bằng token, `/admin/**` dùng đăng nhập form). Đây là kiểu "người đầu tiên xử lý".
3. Chuỗi được chọn là một danh sách filter (khoảng mười mấy filter, mỗi filter một việc: đọc token, kiểm tra CSRF, xử lý exception bảo mật, kiểm tra quyền) chạy theo kiểu bọc như mục 3.3. Filter từ chối (token sai) trả 401 và không gọi tiếp.

Hệ quả thực tế: thứ tự khai báo các `SecurityFilterChain` quan trọng (chuỗi có matcher rộng `/**` phải đứng cuối), và khi debug lỗi 401/403, bật log `org.springframework.security=DEBUG` để thấy request đã đi qua những filter nào, theo đúng thứ tự.

## 4. Sử dụng trong thực tế

### 4.1 Chuỗi kiểm tra đơn hàng trong Spring

Mỗi bước là một bean nhỏ; handler không gọi handler kế tiếp, vòng lặp làm việc đó.

```java
public interface OrderCheck {
    String name();
    CheckResult check(PlaceOrderRequest req);         // CheckResult.ok() hoặc rejected(code, message)
}

@Component
class NonEmptyCartCheck implements OrderCheck {
    public String name() { return "non-empty-cart"; }
    public CheckResult check(PlaceOrderRequest r) {
        return r.items().isEmpty() ? CheckResult.rejected("EMPTY_CART", "Giỏ hàng trống") : CheckResult.ok();
    }
}

@Component
class PurchaseLimitCheck implements OrderCheck {
    private final OrderRepository orders;
    PurchaseLimitCheck(OrderRepository orders) { this.orders = orders; }
    public String name() { return "purchase-limit"; }
    public CheckResult check(PlaceOrderRequest r) {
        return orders.countTodayByCustomer(r.customerId()) >= 20
            ? CheckResult.rejected("LIMIT", "Vượt hạn mức mua trong ngày") : CheckResult.ok();
    }
}
```

Thứ tự khai báo tập trung ở một chỗ, đọc từ trên xuống, thay vì rải `@Order` trên từng class:

```java
@Configuration
class OrderCheckConfig {
    @Bean
    OrderValidator orderValidator(NonEmptyCartCheck cart, BlockedCustomerCheck blocked,
                                  PurchaseLimitCheck limit, StockCheck stock, FraudScoreCheck fraud) {
        return new OrderValidator(List.of(cart, blocked, limit, stock, fraud));   // rẻ trước, đắt sau
    }
}

public class OrderValidator {
    private final List<OrderCheck> checks;
    public OrderValidator(List<OrderCheck> checks) { this.checks = List.copyOf(checks); }

    public CheckResult validate(PlaceOrderRequest req) {
        for (OrderCheck c : checks) {
            CheckResult r = c.check(req);
            if (r.isRejected()) return r;             // short-circuit
        }
        return CheckResult.ok();
    }
}
```

Thêm bước "thiết bị đáng ngờ" là thêm một bean và một dòng trong danh sách; không handler nào khác đổi.

### 4.2 Chuỗi duyệt hoàn tiền kiểu `setNext()`

```java
public abstract class RefundApprover {
    private RefundApprover next;
    public RefundApprover then(RefundApprover next) { this.next = next; return next; }

    public final Decision approve(Refund refund) {
        if (canHandle(refund)) return decide(refund);
        if (next == null) return Decision.rejected("Không có cấp nào đủ thẩm quyền");
        return next.approve(refund);
    }
    protected abstract boolean canHandle(Refund refund);
    protected abstract Decision decide(Refund refund);
}

// Dựng chuỗi:
RefundApprover chain = new SupportAgent(500_000);
chain.then(new TeamLead(5_000_000)).then(new Director());
```

Phần `approve()` là `final`: logic "xử lý hay chuyển tiếp" viết một lần ở lớp cha, mỗi cấp chỉ viết `canHandle()` và `decide()`.

### 4.3 Biến thể "gom mọi lỗi" cho form đăng ký người bán

Form đăng ký người bán có 15 trường. Báo từng lỗi một (người dùng sửa xong lỗi đầu mới thấy lỗi thứ hai) là trải nghiệm tệ; cần báo **tất cả** cùng lúc. Cùng cấu trúc handler, đổi vòng lặp:

```java
public interface SellerCheck {
    List<Violation> check(SellerApplication app);       // rỗng nếu đạt
}

public class SellerValidator {
    private final List<SellerCheck> checks;
    public SellerValidator(List<SellerCheck> checks) { this.checks = List.copyOf(checks); }

    public List<Violation> validate(SellerApplication app) {
        return checks.stream()
                .flatMap(c -> c.check(app).stream())      // chạy hết, không dừng sớm
                .toList();
    }
}
```

Hai điều khác với chuỗi "tất cả phải đạt" ở mục 4.1: không còn short-circuit, nên mọi bước phải **rẻ và không phụ thuộc nhau** (một bước không được giả định bước trước đã đạt, ví dụ kiểm tra định dạng mã số thuế không được giả định trường đó khác rỗng); và bước tốn kém (gọi API tra cứu mã số thuế) nên tách ra chạy **sau** khi các kiểm tra cục bộ đã đạt.

### 4.4 Biết bước nào từ chối và bước nào chậm

Chuỗi kiểm tra là một "hộp đen" với vận hành nếu chỉ trả về "từ chối". Bọc vòng lặp ở mục 4.1 để ghi metric theo từng bước:

```java
public class OrderValidator {
    private final List<OrderCheck> checks;
    private final MeterRegistry registry;

    public CheckResult validate(PlaceOrderRequest req) {
        for (OrderCheck c : checks) {
            CheckResult r = registry.timer("order.check", "check", c.name())
                                    .record(() -> c.check(req));          // thời gian từng bước
            if (r.isRejected()) {
                registry.counter("order.check.rejected", "check", c.name(), "code", r.code()).increment();
                return r;
            }
        }
        return CheckResult.ok();
    }
}
```

Các điểm quyết định:

1. **Tag theo `name()` của từng bước** (đã có sẵn trong interface ở mục 4.1): dashboard cho thấy bước nào từ chối nhiều nhất, và bước nào chiếm phần lớn thời gian.
2. **Mã từ chối trong tag** chỉ khi tập mã là **cố định và nhỏ** (`LIMIT`, `EMPTY_CART`); không bao giờ đặt id khách hay nội dung thông báo vào tag (bài Spring Boot production, mục cardinality).
3. Dữ liệu này dẫn tới quyết định cụ thể: nếu `fraud-score` chiếm 80% thời gian nhưng chỉ từ chối 0,1% đơn, cân nhắc chỉ gọi nó cho đơn trên một ngưỡng giá trị; nếu `purchase-limit` từ chối nhiều bất thường sau một lần deploy, đó là dấu hiệu lỗi cấu hình hạn mức.

Kiểm chứng: test với `SimpleMeterRegistry` gửi một request bị bước `purchase-limit` từ chối, khẳng định counter của đúng bước đó tăng 1 và timer của `fraud-score` có `count() == 0`, tức bước sau không chạy.

## 5. Bẫy thường gặp và sự cố

### 5.1 Thứ tự ngầm hoặc không xác định

- **Triệu chứng:** bước gian lận chạy trước bước giỏ hàng rỗng; hai bean cùng `@Order(20)` chạy theo thứ tự khác nhau giữa các lần khởi động.
- **Nguyên nhân:** thứ tự rải trên từng class, hoặc trùng giá trị `@Order`.
- **Cách sửa:** khai báo thứ tự tập trung (mục 4.1), hoặc nếu dùng `@Order` thì để khoảng cách (10, 20, 30) và viết test khẳng định thứ tự danh sách.

### 5.2 Quên gọi `next` hoặc gọi hai lần

- **Triệu chứng:** request dừng giữa chừng không có response; hoặc controller chạy hai lần.
- **Nguyên nhân:** trong kiểu bọc (Filter), một nhánh `if` quên `chain.doFilter()`, hoặc nhánh khác gọi hai lần.
- **Cách sửa:** mọi nhánh hoặc gọi `next` đúng một lần, hoặc ghi response và return; ưu tiên kiểu danh sách + vòng lặp khi không cần phần "sau".

### 5.3 Handler giữ trạng thái

- **Triệu chứng:** kết quả kiểm tra lẫn giữa các request dưới tải.
- **Nguyên nhân:** handler là bean singleton nhưng lưu dữ liệu request vào field.
- **Cách sửa:** handler không trạng thái; dữ liệu đi qua tham số hoặc context của từng request.

:::pitfall Lỗi kỹ thuật trong handler: chặn hay cho qua?
Dịch vụ chấm điểm gian lận timeout thì đơn bị chặn (fail-closed, an toàn nhưng mất doanh thu) hay được cho qua (fail-open, giữ doanh thu nhưng chịu rủi ro)? Đây là quyết định nghiệp vụ; ghi nó vào từng handler thay vì để exception quyết định thay bạn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Danh sách + vòng lặp | `setNext()` cổ điển | Kiểu bọc (Filter) |
|---|---|---|---|
| Ai quyết định đi tiếp | Bộ điều phối | Từng handler | Từng handler |
| Chạy code sau phần còn lại | Không | Không (trừ khi tự viết) | Có |
| Đọc thứ tự | Một chỗ | Phải lần theo `then()` | Một chỗ (cấu hình chain) |
| Rủi ro | Thấp | Quên nối `next` | Quên/gọi hai lần `doFilter` |
| Hợp khi | Kiểm tra tuần tự | "Ai đủ thẩm quyền thì xử lý" | Cần trước và sau (log, transaction) |

| | Chain of Responsibility | Decorator |
|---|---|---|
| Được dừng giữa chừng | Có, là mục đích | Thường không |
| Interface | Interface handler riêng | Cùng interface với object được bọc |
| Mục đích | Mỗi handler một trách nhiệm, có thể chặn | Thêm hành vi quanh một object |

## 7. Góc phỏng vấn

:::interview "Chain of Responsibility là gì? Ví dụ servlet Filter và cách một handler dừng chuỗi."
Yêu cầu được chuyền qua chuỗi handler; mỗi handler xử lý, chuyển tiếp hoặc dừng chuỗi; bên gửi không biết ai xử lý. Servlet Filter: mỗi filter nhận `FilterChain`, gọi `chain.doFilter()` để đi tiếp, chạy được code trước và sau; muốn dừng thì ghi response (ví dụ 401) và không gọi `doFilter`. Điểm cộng: nói thứ tự là luật nghiệp vụ (rẻ trước, đắt sau) và nêu fail-open/fail-closed. Bị trừ điểm: không biết cách dừng chuỗi.
:::

:::interview "Kiểu setNext() cổ điển và kiểu danh sách + vòng lặp khác nhau thế nào, chọn cái nào?"
`setNext()`: mỗi handler giữ tham chiếu handler kế tiếp và tự quyết định chuyển tiếp; hợp với "ai đủ thẩm quyền thì xử lý" (duyệt theo cấp). Danh sách + vòng lặp: bộ điều phối giữ danh sách và quyết định đi tiếp, handler chỉ trả kết quả; thứ tự đọc ở một chỗ, ít lỗi quên nối `next`, hợp với kiểm tra tuần tự. Cần chạy code sau phần còn lại (đo thời gian, transaction) thì dùng kiểu bọc như Filter.
:::

## Key takeaways

- Chain of Responsibility chuyền yêu cầu qua chuỗi handler; mỗi handler xử lý, chuyển tiếp hoặc dừng chuỗi.
- Thứ tự là luật nghiệp vụ: bước rẻ và hay từ chối đặt trước, bước gọi dịch vụ ngoài đặt sau; khai báo thứ tự ở một chỗ.
- Ba kiểu cài: danh sách + vòng lặp, setNext cổ điển, kiểu bọc như servlet Filter.
- Handler không trạng thái; mọi nhánh gọi next đúng một lần hoặc kết thúc rõ ràng.
- Quyết định fail-open hay fail-closed cho từng handler khi gặp lỗi kỹ thuật.
