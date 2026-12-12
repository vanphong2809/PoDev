---
id: art-extensible-design-patterns
slug: extensible-design-patterns
title: "Thiết kế mở rộng được: pipeline, plugin, event bus và rules engine"
summary: "Thiết kế hệ thống mở rộng an toàn với Java 21 / Spring Boot 3: Pipeline Chain of Responsibility, Plugin SPI + cô lập Resilience4j, Event Bus vs Outbox, Promotion Engine Specification + Strategy, vận hành và case study."
topic: design-pattern
subtopic: "Thiết kế & refactoring"
level: expert
readTimeMin: 31
tags: [extensibility, pipeline, chain-of-responsibility, plugin, spi, event-bus, specification, rules-engine, promotion]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-06, q-design-pattern-28, q-design-pattern-29, q-design-pattern-30]
relatedArticles: [refactoring-to-patterns, design-patterns-modern-java, design-patterns-in-spring, chain-of-responsibility-pattern, interpreter-pattern]
---

Một service cốt lõi khi kinh doanh tăng trưởng rất nhanh sẽ rơi vào cảnh nghẽn cổ chai tổ chức: đội chống gian lận muốn thêm bước kiểm tra, đội đối tác mỗi quý tích hợp thêm cổng thanh toán, đội CRM muốn cộng điểm sau đặt hàng, còn marketing ra khuyến mãi mới mỗi tuần — và tất cả cùng xếp hàng sửa vào đúng một `CheckoutService`. Thiết kế mở rộng được là tách hệ thống thành **lõi ổn định** và các **điểm mở rộng (extension point)** có hợp đồng chặt chẽ, cô lập lỗi và kiểm soát được trên production. Bài này phân tích bốn cơ chế trụ cột trong Java 21 / Spring Boot 3 — **Pipeline, Plugin SPI, Event Bus/Outbox và Rules Engine** — kèm cách vận hành và post-mortem thực chiến.

*(Đã nắm mô hình 4 cơ chế? Bạn có thể nhảy thẳng tới Mục 3 để xem thiết kế Plugin SPI + Contract Test + Webhook HMAC, Mục 4 cho Engine khuyến mãi, hoặc Mục 7 cho vận hành production và Case Study.)*

## 1. Bài toán thực tế và bản chất của thiết kế mở rộng được

### 1.1 Nỗi đau trong codebase: `CheckoutService` thành nút thắt của 5 đội

Ở **ShopNow**, một đội 6 người sở hữu `CheckoutService`, nhưng 5 đội khác đều liên tục gửi PR chọc thẳng vào file này:

```java
// TRƯỚC KHI MỞ ĐIỂM MỞ RỘNG: 5 đội cùng sửa 1 file, lỗi 1 đội kéo sập cả checkout
@Service
public class CheckoutService {
    @Transactional
    public OrderResult checkout(CheckoutRequest req) {
        validateCart(req);
        fraudClient.score(req);             // Đội Gian lận sửa liên tục; timeout làm chết checkout
        long discount = calcPromos(req);    // Đội Marketing: 300 dòng if-else đổi mỗi tuần
        PaymentResult pay = switch (req.gateway()) { // Đội Đối tác thêm cổng mỗi quý
            case "VNPAY" -> vnPaySdk.charge(req);
            case "MOMO"  -> momoSdk.pay(req);
            default -> throw new IllegalArgumentException();
        };
        Order order = orders.save(Order.create(req, discount, pay));
        crmClient.addLoyaltyPoints(order);  // Đội CRM: lỗi CRM làm rollback cả đơn hàng!
        warehouseClient.dispatch(order);    // Lỗi mạng -> mất đồng bộ kho
        return OrderResult.ok(order.id());
    }
}
```

Hàng chờ review PR của đội checkout lúc nào cũng trên 20 PR; mỗi bản release gom code của bốn đội lại với nhau, chỉ một lỗi nhỏ ở bước gian lận hay khuyến mãi là buộc phải rollback toàn bộ bản phát hành.

### 1.2 Bản chất và mô hình tư duy: Lõi ổn định và Rìa hay đổi

Thiết kế mở rộng được đặt ra một ranh giới cứng: **Lõi ổn định** sở hữu trình tự luồng, giao dịch và các bất biến tài chính (tổng tiền không âm, tồn kho không âm, số tiền trừ khớp đơn hàng); **Rìa hay đổi** cắm hành vi mới vào qua một **hợp đồng (contract)** rõ ràng. Chiều phụ thuộc **luôn hướng từ rìa vào hợp đồng của lõi**, không bao giờ ngược lại:

```text
         +------------ LÕI (ổn định) -------------+
 req --> | pipeline -> tính giá -> lưu đơn        | -event-> listener
         |    ^          ^         ^              |           (rìa)
         +----|----------|---------|--------------+
           bước đội   luật promo  plugin
             khác      (dữ liệu)  (registry)
```

Mỗi dạng thay đổi lặp lại từ 3 lần trở lên (theo dữ liệu `git log` 6–12 tháng) khớp với đúng một cơ chế:

| Dạng thay đổi | Cơ chế | Pattern nền | Ai thay đổi |
|---|---|---|---|
| Thêm/bớt **bước kiểm tra** có quyền chặn luồng | **Pipeline** | Chain of Responsibility | Lập trình viên đội khác |
| Thêm **nhà cung cấp** cho cùng một khả năng | **Plugin + Registry** | Strategy, Adapter, Abstract Factory | Lập trình viên / Đối tác tin cậy |
| Thêm **tác vụ phản ứng** sau sự kiện nghiệp vụ | **Event Bus / Outbox** | Observer | Lập trình viên đội khác |
| Thay đổi **luật nghiệp vụ** hằng tuần không deploy | **Rules Engine** | Specification, Composite, Strategy | Người vận hành / Marketing |

Khi nhiều phần mở rộng cùng tác động vào một điểm (ví dụ 3 khuyến mãi cùng khớp một giỏ hàng), **ngữ nghĩa kết hợp phải được định nghĩa tường minh** thay vì phụ thuộc ngẫu nhiên vào thứ tự nạp bean: **Người đầu tiên thắng** (chọn cổng thanh toán), **Tất cả cùng chạy** (làm giàu dữ liệu), **Quyền phủ quyết** (pipeline gian lận/hạn mức), **Chọn tốt nhất** (khuyến mãi có lợi nhất), hoặc **Nhóm loại trừ** (mỗi nhóm chọn 1, giữa các nhóm cộng dồn có **trần giảm toàn cục**).

## 2. Pipeline nghiệp vụ (Chain of Responsibility) vs Filter/Interceptor trong Spring

### 2.1 Kiểu vòng lặp (Linear) vs Kiểu bọc (Around) và 4 quyết định thiết kế

Pipeline là [Chain of Responsibility](chain-of-responsibility-pattern) với danh sách bước rõ ràng. Bạn chọn giữa hai cấu trúc điều phối:

```text
  Kiểu vòng lặp (Linear)           Kiểu bọc (Around / Middleware)
  for step in steps:               step.handle(ctx, next):
    r = step.apply(ctx)              // xử lý TRƯỚC
    if r.isReject(): return r        res = next.proceed(ctx)
  return Continue(ctx)               // xử lý SAU (thấy kết quả)
  + Dễ đo metric từng bước           return res
  - Không bọc được bước sau        - Quên gọi next là đứt chuỗi
```

Bốn quyết định thiết kế tạo nên một pipeline chất lượng Senior:

1. **Thứ tự khai báo tập trung tại lõi:** tránh rải `@Order(10)`, `@Order(20)` khắp nhiều module vì cực kỳ dễ va chạm và tạo phụ thuộc ngầm. Đặt thứ tự trong một lớp `@Configuration` duy nhất ở lõi — luôn xếp bước **rẻ trước, đắt sau** (kiểm tra giỏ rỗng trước khi gọi API chấm điểm gian lận tốn tiền).
2. **Context bất biến và Handler stateless:** mọi bước là bean không giữ trạng thái request (thread-safe); mỗi bước nhận `CheckoutContext` và trả về bản sao mới qua `StepResult.Continue(nextCtx)`.
3. **Dừng sớm (short-circuit) bằng kiểu trả về:** dùng `sealed interface StepResult` (`Continue` / `Reject`) cho từ chối nghiệp vụ; giữ exception cho lỗi kỹ thuật.
4. **Hợp đồng `failOpen()` tường minh cho lỗi kỹ thuật:** khi dịch vụ chấm điểm gian lận bị timeout, hệ thống phải chặn đơn (**fail-closed**) hay bỏ qua để không mất doanh thu (**fail-open**)? Quyết định này phải khai báo ngay trên hợp đồng của từng bước.

**So với cơ chế sẵn có của Spring:** Servlet `Filter` và `SecurityFilterChain` chạy ở cấp HTTP trước `DispatcherServlet` (hợp xác thực, CORS, nén, correlation ID); `HandlerInterceptor` ở cấp Spring MVC biết handler đích (`preHandle`/`postHandle`/`afterCompletion`); Spring AOP chặn theo method. Pipeline nghiệp vụ tự viết phục vụ các bước **thuộc use case**, cần test và sắp xếp hoàn toàn độc lập với tầng web. (Với audit log: log cấp HTTP dùng Filter/Interceptor; audit log mang ngữ nghĩa nghiệp vụ nên nằm ở use case/pipeline hoặc AOP gắn annotation nghiệp vụ).

### 2.2 Triển khai `CheckoutPipeline` có quan sát từng bước và Unit Test

Sơ đồ dưới minh hoạ khả năng dừng sớm (short-circuit) giúp không lãng phí lời gọi sang dịch vụ gian lận:

```flow
title: Pipeline checkout dừng sớm khi vượt hạn mức
actors: CheckoutPipeline, NonEmptyCartStep, PurchaseLimitStep, FraudScoreStep
CheckoutPipeline -> NonEmptyCartStep: apply(ctx)
NonEmptyCartStep --> CheckoutPipeline: Continue | Bước rẻ chạy trước, ghi timer checkout.step.
CheckoutPipeline -> PurchaseLimitStep: apply(ctx)
PurchaseLimitStep --> CheckoutPipeline: Reject(LIMIT_EXCEEDED) | Khách vượt hạn mức ngày.
note FraudScoreStep: không được gọi (tiết kiệm chi phí API ngoài)
CheckoutPipeline -> CheckoutPipeline: trả Reject ngay cho caller
```

```java
public interface CheckoutStep {
    String name();
    StepResult apply(CheckoutContext ctx);
    default boolean failOpen() { return false; } // mặc định chặn khi lỗi
}

public sealed interface StepResult {
    record Continue(CheckoutContext ctx) implements StepResult {}
    record Reject(String code, String message) implements StepResult {}
}
```

Bộ điều phối vòng lặp giữ thứ tự khai báo tập trung tại lõi và ghi metric `checkout.step` riêng cho từng bước:

```java
@Service
public class CheckoutPipeline {
    private final List<CheckoutStep> steps; // thứ tự do CheckoutPipelineConfig định
    private final MeterRegistry registry;

    public CheckoutPipeline(List<CheckoutStep> steps, MeterRegistry registry) {
        this.steps = List.copyOf(steps);
        this.registry = registry;
    }

    public StepResult run(CheckoutContext ctx) {
        for (CheckoutStep step : steps) {
            Timer.Sample sample = Timer.start(registry);
            String outcome = "continue";
            try {
                StepResult result = step.apply(ctx);
                if (result instanceof StepResult.Reject) {
                    outcome = "reject";
                    return result;
                }
                ctx = ((StepResult.Continue) result).ctx();
            } catch (RuntimeException e) {
                outcome = step.failOpen() ? "error_skipped" : "error_blocked";
                log.error("Bước {} lỗi, failOpen={}", step.name(), step.failOpen(), e);
                if (!step.failOpen()) {
                    return new StepResult.Reject("STEP_ERROR", "Thử lại sau");
                }
            } finally {
                sample.stop(registry.timer("checkout.step", "step", step.name(), "outcome", outcome));
            }
        }
        return new StepResult.Continue(ctx);
    }
}
```

Đoạn unit test kiểm chứng ngắn gọn cả hai hành vi cốt lõi — dừng sớm khi reject và tiếp tục khi bước tuỳ chọn khai báo `failOpen = true`:

```java
@Test
void shortCircuitsOnRejectAndSkipsOptionalStepWhenFailOpen() {
    CheckoutStep failingOptional = new CheckoutStep() {
        public String name() { return "fraud"; }
        public boolean failOpen() { return true; }
        public StepResult apply(CheckoutContext c) { throw new RuntimeException("timeout"); }
    };
    CheckoutStep limitReject = new CheckoutStep() {
        public String name() { return "limit"; }
        public StepResult apply(CheckoutContext c) { return new StepResult.Reject("LIMIT", "Quá hạn mức"); }
    };
    CheckoutStep neverReached = mock(CheckoutStep.class);

    CheckoutPipeline pipeline = new CheckoutPipeline(
        List.of(failingOptional, limitReject, neverReached), new SimpleMeterRegistry());

    StepResult res = pipeline.run(sampleContext());
    assertThat(res).isInstanceOf(StepResult.Reject.class);
    verifyNoInteractions(neverReached);
}
```

## 3. Plugin qua SPI, Registry và Webhook ngoài tiến trình

### 3.1 Kiến trúc 3 module, cơ chế phát hiện và Versioning Contract

Để đội đối tác có thể thêm cổng thanh toán mới mà **không đụng một dòng nào vào `core`**, tách một module hợp đồng siêu ổn định gọi là **SPI (Service Provider Interface)**:

```text
  payment-spi (hợp đồng)   core                  plugin-momo
  PaymentGateway      <--- GatewayRegistry       MomoGateway
  Request / Result         tra id, bọc cô lập    META-INF/services/
  PluginDescriptor                               @AutoConfiguration
         ^                                              |
         +--------------- chỉ phụ thuộc SPI ------------+
```

- **Hai cách phát hiện plugin:** thuần Java dùng **`ServiceLoader`** đọc file `META-INF/services/<interface>` trong JAR (hoặc `provides ... with` với JPMS Java 9+); trong Spring Boot 3, mỗi plugin JAR khai báo lớp `@AutoConfiguration` trong `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` để lõi inject `List<PaymentGateway>`.
- **Version contract (Semantic Versioning):** thêm tính năng vào SPI bằng method `default` để không phá plugin cũ; thay đổi phá vỡ buộc tăng `spiMajor` và registry từ chối tường minh plugin lệch major.
- **Nạp động và xung đột thư viện:** đa số backend chỉ cần nạp plugin lúc build/khởi động lại (thêm dependency, deploy lại). Nếu thật sự cần nạp/gỡ nóng lúc chạy hoặc hai plugin cần hai phiên bản khác nhau của cùng một thư viện HTTP, phải dùng shading (Maven Shade) hoặc classloader cô lập riêng mỗi plugin (như **PF4J** / OSGi).

### 3.2 `GatewayRegistry`, lớp bọc cô lập `GatewayGuard`, Contract Test và Webhook HMAC

`GatewayRegistry` kiểm tra 3 rào chắn lúc nạp (đúng `SPI_MAJOR`, danh sách tắt cấu hình, chống trùng `id`), rồi dùng Decorator `GatewayGuard` bọc mỗi plugin bằng **executor riêng + TimeLimiter + CircuitBreaker (Resilience4j)** để một cổng thanh toán treo không làm cạn thread pool của toàn hệ thống:

```flow
title: GatewayGuard cô lập lỗi khi Plugin Momo bị treo
actors: Checkout, GatewayGuard, PluginMomo
Checkout -> GatewayGuard: charge(request)
GatewayGuard -> PluginMomo: charge(request) | Chạy trên pluginExecutor riêng, timeout 8s.
note PluginMomo: treo không phản hồi
GatewayGuard -> GatewayGuard: hết 8s TimeLimiter cắt | CircuitBreaker ghi nhận thất bại.
GatewayGuard -x Checkout: PaymentUnavailableException | Lõi nhận lỗi chuẩn, mời khách chọn cổng khác.
Checkout -> GatewayGuard: charge(request) của khách kế tiếp
GatewayGuard -x Checkout: từ chối ngay (breaker OPEN) | Không gọi plugin treo, không giữ thread.
```

```java
public final class GatewayRegistry {
    private static final int SPI_MAJOR = 2;
    private final Map<String, PaymentGateway> gateways = new HashMap<>();

    public GatewayRegistry(Set<String> disabledIds, GatewayGuard guard) {
        for (PaymentGateway g : ServiceLoader.load(PaymentGateway.class)) {
            PluginDescriptor d = g.descriptor();
            if (d.spiMajor() != SPI_MAJOR) {
                log.error("Bỏ qua plugin {}: SPI v{} != v{}", d.id(), d.spiMajor(), SPI_MAJOR);
                continue;
            }
            if (disabledIds.contains(d.id())) {
                log.warn("Plugin {} đang tắt qua cấu hình", d.id());
                continue;
            }
            if (gateways.putIfAbsent(d.id(), guard.wrap(d.id(), g)) != null) {
                throw new IllegalStateException("Trùng plugin id: " + d.id());
            }
        }
    }

    public PaymentGateway get(String id) {
        PaymentGateway g = gateways.get(id);
        if (g == null) {
            throw new UnknownGatewayException(id);
        }
        return g;
    }
}
```

Lưu ý sống còn với thao tác trừ tiền: **hết thời gian chờ (timeout) KHÔNG đồng nghĩa giao dịch thất bại** — trạng thái phải đánh dấu là *"chưa rõ"* để job đối soát kiểm tra, và mọi lần gọi lại bắt buộc kèm cùng **idempotency key**.

Để đảm bảo mọi đội viết plugin đều tuân thủ đúng cam kết ẩn (như idempotency và ném đúng kiểu `GatewayUnavailableException` khi timeout), lõi phát hành kèm module `payment-spi-tck` chứa bộ **Contract Test** trừu tượng mà mọi plugin phải kế thừa và chạy xanh trong CI:

```java
public abstract class PaymentGatewayContractTest {
    protected abstract PaymentGateway gateway();
    protected abstract PaymentRequest approvedRequest();

    @Test
    void sameIdempotencyKeyDoesNotChargeTwice() {
        PaymentRequest req = approvedRequest();
        assertThat(gateway().charge(req)).isEqualTo(gateway().charge(req));
    }

    @Test
    void descriptorMatchesSpiMajorVersion() {
        PluginDescriptor d = gateway().descriptor();
        assertThat(d.id()).matches("[a-z0-9-]{2,32}");
        assertThat(d.spiMajor()).isEqualTo(2);
    }
}
```

**Ranh giới bảo mật — khi nào KHÔNG dùng plugin trong JVM:** plugin nạp qua JAR chạy chung địa chỉ bộ nhớ và có toàn quyền của JVM, nên **chỉ nạp code nội bộ hoặc đối tác tin cậy đã review và ký**. Khi đối tác bên thứ ba không tin cậy muốn mở rộng luồng (ví dụ đồng bộ đơn về kho riêng của họ), hãy tách ra ngoài process bằng **service riêng sau API hoặc Webhook có chữ ký HMAC-SHA256**:

```java
// Gửi từ Transactional Outbox với retry backoff, chống replay bằng timestamp trong chữ ký
long ts = Instant.now().getEpochSecond();
String sig = hmacSha256Hex(sub.secret(), ts + "." + payloadJson);

restClient.post().uri(sub.url())
    .header("X-ShopNow-Event", delivery.eventType())
    .header("X-ShopNow-Delivery", delivery.id().toString()) // khoá idempotency cho bên nhận
    .header("X-ShopNow-Signature", "t=" + ts + ",v1=" + sig)
    .contentType(MediaType.APPLICATION_JSON)
    .body(payloadJson)
    .retrieve()
    .toBodilessEntity();
```

## 4. Event Bus nội bộ vs Outbox và Engine khuyến mãi (Specification + Strategy)

### 4.1 Event Bus nội bộ, Transactional Outbox và lộ trình tách Service

Lõi chỉ phát sự kiện quá khứ (`OrderPlaced`) là hợp đồng bất biến (chỉ thêm field mới, không đổi nghĩa field cũ); từng listener tự chọn mức đảm bảo phù hợp (xem thêm phân tích chi tiết ở [Design pattern trong JDK và Spring](design-patterns-in-spring)):

- **Cùng transaction (`@EventListener`):** chỉ dùng khi cần ghi cùng DB một cách nhanh chóng (ví dụ ghi dòng vào bảng `outbox`).
- **Sau commit trong RAM (`@TransactionalEventListener(AFTER_COMMIT)` + `@Async`):** hợp cho tác vụ phụ chấp nhận mất khi pod crash (cộng điểm có đối soát hằng đêm, gửi mail, xoá cache). Trong modular monolith, **Spring Modulith** cung cấp thêm bảng *Event Publication Registry* lưu vết sự kiện chưa hoàn tất để chạy lại sau khi restart.
- **Transactional Outbox + Message Broker (Kafka/RabbitMQ):** bắt buộc cho tích hợp không được phép mất và giao tiếp sang service khác; khi tách một module monolith thành microservice, bạn giữ nguyên tên sự kiện và payload, chỉ đổi từ listener nội bộ sang relay từ bảng outbox ra Kafka.

```flow
title: Sự kiện không được mất: ghi Outbox trong cùng transaction đặt hàng
actors: placeOrder(), Database, OutboxRelay, Warehouse
placeOrder() -> Database: INSERT orders + INSERT outbox | Ghi đơn và sự kiện trong CÙNG 1 transaction.
placeOrder() -> Database: COMMIT | Cùng thành công hoặc cùng rollback.
OutboxRelay -> Database: đọc bản ghi outbox chưa gửi | Tiến trình riêng chạy định kỳ / CDC Debezium.
OutboxRelay -> Warehouse: gửi OrderPlaced (kèm eventId)
Warehouse -x OutboxRelay: timeout | Gửi lỗi: bản ghi outbox vẫn còn để retry.
OutboxRelay -> Warehouse: gửi lại OrderPlaced | Bên nhận xử lý idempotent theo eventId.
Warehouse --> OutboxRelay: 200 OK
OutboxRelay -> Database: đánh dấu đã gửi
```

```java
public record OrderPlaced(long orderId, long customerId, long total, Instant placedAt) {}

@Component
class LoyaltyListener { // chấp nhận mất khi pod crash, có đối soát đêm
    @Async("crmExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void on(OrderPlaced e) {
        loyaltyService.addPoints(e.customerId(), e.total() / 10_000);
    }
}

@Component
class WarehouseOutboxListener { // không được mất: ghi bảng outbox trong cùng transaction
    @EventListener
    void on(OrderPlaced e) {
        outboxRepository.save(OutboxMessage.of("warehouse.order-placed", e));
    }
}
```

### 4.2 Engine khuyến mãi: Specification (Composite) + Reward (Strategy) + Pipeline áp dụng

Khi marketing đổi khuyến mãi hằng tuần, tách engine thành 3 lớp nhỏ gọn, type-safe và lưu tổ hợp luật dưới dạng **dữ liệu JSON** (đánh index theo danh mục/SKU và cache cấu hình để không duyệt hàng nghìn luật cho mỗi giỏ hàng):

```java
// 1. Điều kiện: cây Specification (Composite) ánh xạ 1-1 từ JSON cấu hình
public sealed interface Spec permits Spec.MinTotal, Spec.InCategory,
                                     Spec.CustomerTier, Spec.And, Spec.Or, Spec.Not {
    boolean test(Cart cart);

    record MinTotal(long amount) implements Spec {
        public boolean test(Cart c) { return c.total() >= amount; }
    }
    record InCategory(String category) implements Spec {
        public boolean test(Cart c) { return c.hasCategory(category); }
    }
    record CustomerTier(String tier) implements Spec {
        public boolean test(Cart c) { return c.customerTier().equals(tier); }
    }
    record And(List<Spec> parts) implements Spec {
        public boolean test(Cart c) { return parts.stream().allMatch(p -> p.test(c)); }
    }
    record Or(List<Spec> parts) implements Spec {
        public boolean test(Cart c) { return parts.stream().anyMatch(p -> p.test(c)); }
    }
    record Not(Spec inner) implements Spec {
        public boolean test(Cart c) { return !inner.test(c); }
    }
}

// 2. Phần thưởng: Strategy
public interface Reward { long discount(Cart cart, long currentTotal); }
public record PercentOff(int percent) implements Reward {
    public long discount(Cart cart, long currentTotal) { return currentTotal * percent / 100; }
}

public record Promotion(String id, int version, int priority,
                        String exclusiveGroup, Spec condition, Reward reward) {}
```

**Bộ áp dụng (Pipeline)** phải giải quyết 4 điểm hay bị đánh trượt trong phỏng vấn: **thứ tự xác định** (`priority` giảm dần rồi `id` để cùng giỏ hàng luôn ra cùng kết quả), **nhóm loại trừ (`exclusiveGroup`)**, **trần giảm toàn cục (`floor`)** bảo vệ bất biến tài chính ngay cả khi marketing cấu hình nhầm, và **lời giải thích (`Applied` kèm `version` + `Skipped` kèm lý do)** để CSKH trả lời được câu hỏi *"vì sao đơn này không được giảm?"*:

```java
public PricingResult apply(Cart cart, List<Promotion> active) {
    long total = cart.total();
    long floor = cart.total() * (100 - maxTotalDiscountPercent) / 100; // hàng rào cuối của lõi
    Set<String> usedGroups = new HashSet<>();
    List<Applied> applied = new ArrayList<>();
    List<Skipped> skipped = new ArrayList<>();

    List<Promotion> ordered = active.stream()
        .sorted(Comparator.comparingInt(Promotion::priority).reversed()
                          .thenComparing(Promotion::id))
        .toList();

    for (Promotion p : ordered) {
        if (!p.condition().test(cart)) {
            skipped.add(new Skipped(p.id(), "Không đủ điều kiện"));
            continue;
        }
        if (p.exclusiveGroup() != null && !usedGroups.add(p.exclusiveGroup())) {
            skipped.add(new Skipped(p.id(), "Đã áp khuyến mãi khác cùng nhóm"));
            continue;
        }
        long amount = Math.min(p.reward().discount(cart, total), total - floor);
        if (amount <= 0) {
            skipped.add(new Skipped(p.id(), "Đã chạm trần giảm giá"));
            continue;
        }
        total -= amount;
        applied.add(new Applied(p.id(), p.version(), amount));
    }
    return new PricingResult(total, applied, skipped);
}
```

## 5. Bẫy thường gặp và over-engineering

### 5.1 Thứ tự ngầm qua `@Order` rải rác và handler giữ trạng thái mutable

- **Triệu chứng:** Thêm một bước mới làm bước cũ ném `NullPointerException` vì thiếu dữ liệu trong context; hoặc dưới tải cao dữ liệu đơn khách A nhảy sang khách B.
- **Nguyên nhân:** Để `@Order` phân tán ở nhiều module khiến không ai nhìn ra toàn cảnh thứ tự; handler của pipeline hoặc plugin khai báo field mutable trong bean singleton.
- **Cách phát hiện:** Test kiến trúc hoặc rà các class bước pipeline có `@Order` và field không `final`.
- **Cách sửa:** Gom thứ tự pipeline vào một lớp cấu hình trung tâm tại lõi; dùng context bất biến và handler hoàn toàn stateless.

### 5.2 Tin tuyệt đối phần mở rộng — để plugin/luật phá bất biến lõi

- **Triệu chứng:** Plugin thanh toán trả về `SUCCESS` nhưng số tiền khớp bị lệch; hoặc cấu hình khuyến mãi cộng dồn khiến đơn 1 triệu bị giảm xuống 0 đồng.
- **Nguyên nhân:** Lõi không kiểm tra lại bất biến sau khi gọi ra rìa.
- **Cách phát hiện:** Đối soát giao dịch hằng ngày hoặc cảnh báo phân vị p95 tỉ lệ giảm giá.
- **Cách sửa:** Lõi luôn tự xác minh bất biến ở ranh giới (trần giảm toàn cục `floor`, số tiền thanh toán khớp tổng đơn, tổng không âm).

### 5.3 Đổi hợp đồng SPI / Event phá vỡ tương thích ngược

- **Triệu chứng:** Nâng cấp lõi làm plugin cũ ném `AbstractMethodError` lúc chạy; hoặc listener đọc field sự kiện đã đổi ngữ nghĩa nên cộng sai điểm.
- **Nguyên nhân:** Thêm method trừu tượng mới vào SPI, hoặc đổi nghĩa trường đã phát hành của `OrderPlaced`.
- **Cách phát hiện:** Chạy bộ Contract Test (TCK) của phiên bản SPI cũ trong CI; kiểm tra `spiMajor` trong `GatewayRegistry`.
- **Cách sửa:** Chỉ mở rộng tương thích ngược (thêm method `default`, thêm trường tuỳ chọn mới); nếu buộc phá vỡ thì tăng `spiMajor` và hỗ trợ song song trong giai đoạn chuyển đổi.

### 5.4 Chuỗi sự kiện dây chuyền (Event Loop) và bất đồng bộ mất thứ tự

- **Triệu chứng:** Một đơn hàng sinh ra hàng chục sự kiện lòng vòng `OrderUpdated → PointsChanged → CustomerUpdated → OrderUpdated`; hai sự kiện `OrderCreated` và `OrderCancelled` của cùng 1 đơn chạy song song trên thread pool bị đảo thứ tự.
- **Nguyên nhân:** Listener phát tiếp sự kiện cùng miền mà không kiểm soát đồ thị sự kiện; đẩy mọi event vào thread pool chung không phân vùng theo `orderId`.
- **Cách phát hiện:** Distributed trace hiện cây span sâu bất thường; đếm số sự kiện phát ra mỗi request.
- **Cách sửa:** Đặt tên sự kiện theo việc đã hoàn tất, tài liệu hoá bản đồ publisher/listener; mọi listener phải idempotent; nếu cần bảo toàn thứ tự theo đơn hàng khi chạy bất đồng bộ, dùng phân vùng (partition key = `orderId` trên Kafka hoặc worker queue chia theo hash `orderId`).

:::pitfall Điểm mở rộng không ai dùng là khoản nợ trả lãi mỗi ngày
Một module SPI công phu có phiên bản, registry và contract test nhưng suốt 2 năm chỉ có đúng 1 cổng thanh toán VNPay là over-engineering điển hình. Mở điểm mở rộng theo **Rule of Three**: chỉ trích SPI/pipeline khi đã có ít nhất 2–3 ví dụ thật hoặc yêu cầu chắc chắn đã lên kế hoạch.
:::

## 6. Trade-off và khi nào không dùng

| Tiêu chí | Pipeline | Plugin (SPI) | Event nội bộ / Outbox | Rules dạng dữ liệu |
|---|---|---|---|---|
| **Ai mở rộng** | Lập trình viên | Lập trình viên / Đối tác tin cậy | Lập trình viên | Người vận hành |
| **Chặn được luồng lõi?** | Có (`Reject`) | Trả kết quả cho lõi | Không | Qua kết quả tính toán |
| **Lõi biết phần mở rộng?** | Biết danh sách thứ tự | Biết hợp đồng, tra theo id | Không biết ai nghe | Biết tập loại điều kiện/thưởng |
| **Đổi không cần deploy?** | Không | Không (trừ nạp động PF4J) | Không | **Có** |
| **Rủi ro lớn nhất** | Thứ tự ngầm, context chung | Hợp đồng vỡ, plugin treo | Mất event, vòng lặp, khó trace | Luật xung đột, cấu hình nhầm |

**Tự viết Promotion Engine hay dùng Rule Engine tổng quát (Drools)?** Mô hình tự viết bằng `Specification + Strategy` ở Mục 4.2 nhỏ gọn, type-safe, test bằng JUnit bình thường và giải thích rõ từng lý do bỏ qua — đủ cho 90% bài toán thương mại điện tử. Chỉ cân nhắc Drools khi có hàng trăm luật phụ thuộc chéo do chuyên viên nghiệp vụ tự viết bằng ngôn ngữ luật; đổi lại là thứ tự kích hoạt khó đoán hơn, debug nặng và đội ngũ phải vận hành thêm một nền tảng phức tạp.

Cây quyết định nhanh chọn cơ chế mở rộng:

```text
Chưa có >= 3 ví dụ thật của dạng thay đổi này?
  -> Chưa mở rộng; sửa thẳng trong lõi (YAGNI)

Thêm/bớt bước có quyền CHẶN luồng?
  -> Pipeline nghiệp vụ

Thêm nhà cung cấp cho cùng 1 khả năng (tin cậy)?
  -> Plugin SPI + Registry + Guard cô lập

Code đối tác KHÔNG tin cậy / cần scale độc lập?
  -> Service riêng sau API hoặc Webhook ký HMAC

Thêm tác vụ PHẢN ỨNG sau khi việc chính xong?
  -> Event nội bộ (hoặc Transactional Outbox nếu không được mất)

Luật nghiệp vụ đổi hằng tuần bởi người vận hành?
  -> Rules dữ liệu (Specification + Strategy)
```

## 7. Vận hành production và Case Study thực chiến

Hệ thống mở rộng được chỉ an toàn khi mọi phần mở rộng **nhìn thấy được (observable)**, **tắt được ngay (kill switch)** và **thử được trước khi bật (dry run)**.

### 7.1 Quan sát theo từng phần mở rộng và hàng rào phát hành

Gắn bộ tag thống nhất cho mọi điểm mở rộng (lưu ý chỉ dùng `id` từ danh sách lõi đăng ký, tuyệt đối không lấy từ input ngoài để tránh bùng nổ cardinality metric):

| Metric / Tín hiệu | Tag chính | Mục đích & Định tuyến Alert |
|---|---|---|
| `extension.call` (timer) | `kind`, `id`, `outcome` | Theo dõi p99 và tỉ lệ `timeout`/`circuit-open` theo từng plugin/bước; gắn `owner` trong `PluginDescriptor` để báo đúng đội |
| `event.listener` + queue size | `listener`, `outcome` | Phát hiện listener async nghẽn hàng đợi hoặc lỗi âm thầm |
| `outbox.pending` & tuổi dòng cũ nhất | `topic` | Cảnh báo sớm khi relay ra Kafka/Webhook bị đứng |
| Phân phối **tỉ lệ giảm giá trên mỗi đơn** | `promotionId` | Cảnh báo ngay khi phân vị p95 vượt ngưỡng an toàn |

Checklist phát hành an toàn cho phần mở rộng mới:

- **Kill switch độc lập:** tắt riêng 1 plugin, 1 bước `failOpen` hoặc 1 khuyến mãi bằng cấu hình runtime không cần deploy — và diễn tập bấm thử định kỳ trên staging.
- **Validate lúc lưu + Dry run lịch sử:** kiểm tra tính hợp lệ của cây JSON, cảnh báo trùng phạm vi chưa đặt `exclusiveGroup`, chạy thử cấu hình mới trên vài nghìn giỏ hàng lịch sử để xem chi phí ước tính trước khi kích hoạt.
- **Shadow / Canary rollout:** bước pipeline mới chạy ở chế độ quan sát (chỉ ghi log, chưa chặn đơn) trước khi bật quyền `Reject`; khuyến mãi lớn bật cho 1% khách đầu tiên.
- **Phiên bản hoá:** lưu `(promotionId, version)` và phiên bản plugin vào bảng đơn hàng để đối soát và tái hiện mọi hoá đơn cũ.

### 7.2 Case Study: sự cố cộng dồn khuyến mãi trong 14 phút đầu Flash Sale

Tình huống dưới đây tổng hợp các lỗ hổng vận hành kinh điển của engine khuyến mãi (số liệu minh hoạ):

**Bối cảnh:** trước đợt sale, marketing tạo hai chương trình: **A** (*giảm 50% ngành hàng điện tử*) và **B** (*giảm 40% đơn đầu tiên trên app*). Cả hai đều bỏ trống `exclusiveGroup`, engine lúc đó chưa có trần giảm toàn cục `floor`, và B tính trên giá sau khi trừ A.

```text
  00:00  Khách mới mua 1.000.000 -> A: 500.000 -> B: 300.000 (-70%)
  00:04  Link "mẹo săn sale" lan mạng xã hội; đơn mới tăng vọt
  00:09  Alert "tỉ lệ đặt hàng tăng đột biến" bị tưởng là tin tốt!
  00:14  On-call thấy AOV điện tử giảm sâu, mở đơn thấy dính A + B
  00:15  Bấm kill switch tắt B; đơn mới về lại mức giảm 50%
  Thiệt hại 14 phút: 1.200 đơn x 350.000đ = 420 triệu đ (minh hoạ)
```

**Bốn nguyên nhân gốc:** (1) UI quản trị không cảnh báo hai khuyến mãi lớn trùng phạm vi thiếu nhóm loại trừ; (2) lõi thiếu trần giảm toàn cục `maxTotalDiscountPercent`; (3) không bắt buộc dry run tổ hợp khuyến mãi trên đơn lịch sử; (4) thiếu cảnh báo phân vị p95 tỉ lệ giảm giá trên mỗi đơn.

**Năm biện pháp khắc phục triệt để:** khoá cứng `floor` ngay trong `PromotionEngine`; chặn lưu cấu hình thiếu nhóm loại trừ khi trùng phạm vi lớn (trừ khi có duyệt hai cấp); bắt buộc chạy dry run hiển thị mức giảm tối đa có thể đạt; đặt alert p95 tỉ lệ giảm giá; và bật canary 1% trong giờ đầu của đợt sale.

## 8. Checklist khi Review PR

Khi review PR mở điểm mở rộng mới (pipeline, plugin, event, promotion rule) ở mức Senior/Lead:

- **Có bằng chứng >= 3 lần thay đổi lặp lại chưa?** Chặn ngay các SPI/plugin/rule engine "xây sẵn phòng tương lai".
- **Thứ tự pipeline có tập trung ở lõi, context có bất biến và `failOpen()` đã khai báo rõ chưa?** Tránh `@Order` phân tán và handler giữ trạng thái.
- **Mọi lời gọi vào plugin đã được bọc timeout, circuit breaker, executor riêng và metric theo `id` chưa?** Kiểm tra xem plugin có chạy code không tin cậy chung JVM không.
- **Sự kiện quan trọng không được mất đã đi qua Transactional Outbox chưa?** Kiểm tra payload sự kiện có đủ ổn định để làm hợp đồng và listener có idempotent không.
- **Lõi đã tự kiểm tra lại bất biến tài chính (`floor`, khớp số tiền) và lưu `version` của luật/plugin vào đơn hàng chưa?**

## 9. Góc phỏng vấn

Các câu hỏi thiết kế mở ở vòng Senior+ / Lead chấm khả năng **làm rõ yêu cầu, chọn đúng cơ chế, định nghĩa hợp đồng, nêu trade-off và thiết kế vận hành an toàn**.

:::interview "Thiết kế pipeline xử lý đơn hàng bằng Chain of Responsibility. So sánh với Filter, Interceptor và AOP trong Spring."
**Trả lời mẫu:**
Trước khi vẽ, làm rõ: các bước có quyền chặn đơn không, có bước nào cần bọc trước/sau (around) không, và ai sở hữu từng bước.
- **Thiết kế lõi:** định nghĩa `CheckoutStep` với `name()`, `apply(CheckoutContext)` trả `sealed interface StepResult (Continue | Reject)` và `failOpen()`. Nếu cần xử lý quanh bước sau (như mở khoá, đo tổng), chuyển sang chữ ký `handle(ctx, Chain next)` gọi `next.proceed(ctx)`.
- **Kiểm soát chặt:** handler hoàn toàn **stateless**; context bất biến; **thứ tự khai báo tập trung tại lõi** (bước rẻ chạy trước, bước gọi API ngoài chạy sau) thay vì `@Order` rải rác; mỗi bước đo metric `checkout.step` và gắn trace span.
- **So với Spring:** Servlet `Filter` / `SecurityFilterChain` chạy trước `DispatcherServlet` ở tầng HTTP (xác thực, CORS, nén); `HandlerInterceptor` ở tầng Spring MVC biết controller handler đích; AOP chặn theo method. Pipeline nghiệp vụ tự viết thuộc tầng use case, dễ sắp xếp và unit test độc lập hoàn toàn với HTTP.

**Follow-up hay gặp:**
- *"Làm sao đảm bảo thứ tự các handler không bị ai vô tình phá vỡ và kiểm thử từng bước độc lập?"* → Khai báo danh sách thứ tự tường minh tại một `@Configuration` duy nhất kèm một test khẳng định đúng danh sách tên bước theo thứ tự; từng handler nhận `CheckoutContext` thuần nên viết JUnit test độc lập không cần Spring context.
- *"Audit log nên đặt ở Filter, Interceptor hay AOP?"* → Access log kỹ thuật (URL, status, latency, IP) đặt ở Filter; log gắn endpoint controller đặt ở Interceptor; còn **audit log nghiệp vụ** (ai huỷ đơn nào, lý do gì, giá trị trước/sau) nên đặt ở tầng use case / pipeline hoặc AOP qua annotation nghiệp vụ để ghi nhận chính xác cả khi use case được gọi từ Kafka consumer hay job batch chứ không chỉ HTTP.

**Bị trừ điểm:** dùng `@Order` rải rác tạo phụ thuộc ngầm; cho handler giữ trạng thái mutable; quên gọi `next` hoặc không nhắc tới xử lý lỗi kỹ thuật (`failOpen`) và observability.
:::

:::interview "Thiết kế cơ chế plugin thêm cổng thanh toán mà không sửa lõi: SPI, phát hiện, versioning và cô lập lỗi ra sao?"
**Trả lời mẫu:**
- **Cấu trúc 3 module:** tách `payment-spi` chỉ chứa hợp đồng ổn định (`PaymentGateway`, `PaymentRequest`, `PaymentResult`, `PluginDescriptor(id, spiMajor, owner)`). Cả `core` lẫn `plugin-momo` chỉ phụ thuộc `payment-spi`.
- **Phát hiện & Registry:** nạp qua `ServiceLoader` (`META-INF/services`) hoặc Spring Boot `@AutoConfiguration` (`AutoConfiguration.imports`). `GatewayRegistry` kiểm tra tương thích `spiMajor`, chặn trùng `id`, tôn trọng danh sách tắt cấu hình và phát hành bộ **Contract Test (TCK)** cho mọi plugin chạy xanh.
- **Versioning & Cô lập lỗi:** SPI theo semver, thêm khả năng mới bằng method `default`. Mọi lời gọi plugin đi qua `GatewayGuard` (Decorator) gắn executor riêng, timeout, circuit breaker (Resilience4j) và metric theo `pluginId`; timeout thanh toán trả trạng thái "chưa rõ" để đối soát kèm idempotency key.
- **Bảo mật:** plugin chạy chung JVM có toàn quyền process nên chỉ nạp code tin cậy đã review/ký; tích hợp bên thứ ba không tin cậy phải tách thành service riêng hoặc webhook có chữ ký HMAC-SHA256.

**Follow-up hay gặp:**
- *"Nếu hai plugin cần hai phiên bản xung đột của cùng một thư viện HTTP hoặc yêu cầu nạp/gỡ nóng không restart thì xử lý thế nào?"* → Xung đột thư viện giải quyết bằng shading (đổi package nội bộ khi build JAR plugin) hoặc cô lập **classloader riêng cho mỗi plugin**; nạp/gỡ nóng đòi hỏi quản lý vòng đời classloader và dọn tham chiếu (nên dùng framework chuyên dụng như PF4J thay vì tự viết, và chỉ làm khi thật sự bắt buộc vì độ phức tạp vận hành cao).
- *"Khi nào bạn chọn tách plugin thành microservice riêng thay vì chạy trong JVM?"* → Khi code do bên thứ ba không tin cậy viết, khi một cổng có mô hình tải/scale hoặc ngôn ngữ khác hẳn lõi, hoặc khi cần chu kỳ deploy độc lập hoàn toàn mà không restart service thanh toán chính.

**Bị trừ điểm:** để lõi import class của từng plugin; không version hợp đồng SPI; không bọc timeout/circuit breaker khiến 1 plugin treo làm treo cả luồng checkout.
:::

:::interview "Thiết kế Engine khuyến mãi (nhiều quy tắc kết hợp, ưu tiên, loại trừ) và so sánh Event Bus nội bộ với Outbox/Broker."
**Trả lời mẫu:**
**Engine khuyến mãi:** tách 3 phần lưu cấu hình bằng dữ liệu JSON: (1) **Điều kiện** là cây `Specification` (`And`/`Or`/`Not` + nút lá `MinTotal`, `InCategory`, `CustomerTier` — cấu trúc Composite); (2) **Phần thưởng** là `Reward` (Strategy); (3) **Pipeline áp dụng**: lọc còn hạn và thoả điều kiện (có index theo SKU/danh mục + cache), sắp thứ tự xác định (`priority` + `id`), áp `exclusiveGroup`, tính giảm nhất quán và chặn cứng bằng **trần giảm toàn cục (`floor`)**. Trả về cả `Applied` (kèm `version` lưu vào đơn) và `Skipped` (lý do cho CSKH). Trước khi bật luôn validate lúc lưu, dry run trên đơn lịch sử, bật canary và đặt alert p95 tỉ lệ giảm kèm kill switch.

**Event Bus nội bộ vs Gọi trực tiếp vs Outbox/Broker:** gọi trực tiếp cho việc bắt buộc thành công cùng giao dịch (trừ tồn kho); Event nội bộ Spring (`@TransactionalEventListener` + `@Async`) cho tách module trong monolith với việc phụ chấp nhận mất khi crash (hoặc dùng Spring Modulith registry); **Transactional Outbox + Kafka** cho việc không được phép mất hoặc giao tiếp liên service.

**Follow-up hay gặp:**
- *"Hai khuyến mãi nằm trong cùng `exclusiveGroup` thì chọn cái nào và giải thích cho khách ra sao?"* → Phải thống nhất một chính sách duy nhất với nghiệp vụ (ưu tiên cao nhất theo cấu hình hay có lợi nhất cho khách bằng cách tính thử các ứng viên trong nhóm), ghi rõ mã khuyến mãi thắng và đẩy khuyến mãi thua vào danh sách `Skipped` kèm lý do `"Đã áp mã X cùng nhóm loại trừ"` để hiển thị minh bạch trên UI/CSKH.
- *"Làm sao bảo đảm thứ tự các sự kiện của cùng một đơn hàng khi xử lý bất đồng bộ?"* → Với Kafka, đặt `orderId` làm partition key để mọi sự kiện của đơn đó vào cùng một partition và được một consumer xử lý tuần tự; kết hợp kiểm tra `version`/trạng thái và xử lý idempotent ở phía consumer.

**Bị trừ điểm:** viết khuyến mãi bằng `if-else`, quên trần giảm toàn cục và version lưu trên đơn; dùng Spring event trong RAM cho nghiệp vụ không được mất mà không nhắc rủi ro mất khi process tắt.
:::

## Key takeaways

- Mở điểm mở rộng theo bằng chứng (lặp >= 3 lần); chia rõ **lõi ổn định** (giữ bất biến và luồng) với **rìa hay đổi** phụ thuộc một chiều vào hợp đồng của lõi.
- Chọn đúng cơ chế: bước chặn luồng → Pipeline; nhà cung cấp → Plugin SPI; phản ứng tách biệt → Event/Outbox; luật đổi hằng tuần bởi vận hành → Rules dữ liệu.
- Pipeline phải khai báo thứ tự tập trung ở lõi (rẻ trước, đắt sau), dùng context bất biến, handler stateless và hợp đồng `failOpen()` tường minh.
- Plugin chạy chung JVM chỉ dành cho code tin cậy, phụ thuộc module SPI có semver + Contract Test và luôn được bọc timeout, circuit breaker, executor riêng.
- Engine khuyến mãi kết hợp Specification (Composite) + Reward (Strategy) + thứ tự xác định + trần giảm toàn cục `floor` + lưu `version` và lý do `Skipped`.
- Mọi phần mở rộng lên production phải nhìn thấy được (metric theo `id`), thử được trước khi bật (dry run / canary) và tắt được ngay bằng kill switch.
