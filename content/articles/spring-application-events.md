---
id: art-spring-application-events
slug: spring-application-events
title: "Sự kiện trong Spring: ApplicationEventPublisher, @EventListener và @TransactionalEventListener"
summary: "Tách tác vụ phụ bằng Spring Events chuẩn Java 21 / Boot 3: @EventListener đồng bộ vs @TransactionalEventListener (AFTER_COMMIT), bắt buộc REQUIRES_NEW từ Spring 6.1+, @Async có giới hạn, test và khi nào chuyển sang Outbox."
topic: spring
subtopic: "Core"
level: basic
readTimeMin: 19
tags: [application-event, event-listener, transactional-event-listener, async, decoupling]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-57, q-spring-58]
relatedArticles: [spring-transactional, spring-ioc-di]
---

Đặt một đơn hàng kéo theo hàng loạt việc phụ: gửi email xác nhận, cộng điểm thành viên, ghi audit, thông báo kho. Nếu `OrderService` gọi trực tiếp tất cả trong một hàm `@Transactional`, chỉ cần nhà cung cấp email chậm 8 giây là toàn bộ luồng đặt hàng chậm theo, hoặc một bug nhỏ ở module tích điểm sẽ rollback luôn đơn hàng của khách. **Spring Application Events** giải phóng `OrderService` khỏi các phụ thuộc phụ ấy — nhưng dùng sai lại dính ngay ba bẫy lớn: `@TransactionalEventListener` im lặng không chạy, ghi DB sau commit mất dữ liệu (lỗi startup từ Spring 6.1+), và mất sự kiện khi pod crash. Bài này đi thẳng từ code xấu tới thiết kế sự kiện chuẩn production.

*(Đã biết cách dùng `ApplicationEventPublisher` cơ bản? Bạn có thể nhảy thẳng tới Mục 2.2 và Mục 3 để xem cơ chế `AFTER_COMMIT`, quy tắc `REQUIRES_NEW` trên Spring 6.1+, cấu hình `@Async` an toàn, `@RecordApplicationEvents` và điểm chuyển sang Outbox.)*

## 1. Bài toán thực tế và bản chất của Spring Application Events

### 1.1 Nỗi đau trong codebase khi `OrderService` ôm mọi tác vụ phụ

Đây là method `placeOrder()` ban đầu của **ShopNow** — gọn lúc mới code nhưng nhanh chóng trở thành điểm nghẽn trên production:

```java
// TRƯỚC KHI TÁCH: nghiệp vụ chính bị trói chặt vào 4 tác vụ phụ
@Service
public class OrderService {
    private final OrderRepository orders;
    private final InventoryService inventory;
    private final EmailService email;
    private final LoyaltyService loyalty;
    private final AuditService audit;
    private final WarehouseClient warehouse;

    @Transactional
    public long placeOrder(PlaceOrderCommand cmd) {
        Order order = orders.save(Order.create(cmd));
        email.sendConfirmation(cmd.customerEmail(), order.getId()); // LỖI 1 & 3: chậm 8s + gửi trước khi rollback!
        loyalty.addPoints(cmd.customerId(), order.getTotalVnd());   // LỖI 2: ném lỗi -> rollback mất đơn hàng
        audit.record(order);
        inventory.reserve(cmd.lines());                             // nếu dòng này lỗi -> rollback, nhưng email đã bay đi!
        warehouse.notifyNewOrder(order.getId());
        return order.getId();
    }
}
```

Ba sự cố thật đã xảy ra từ chính đoạn code trên:

- **Email chậm 8 giây kéo sập API đặt hàng:** nhà cung cấp SMTP gặp sự cố khiến mọi request `POST /orders` treo 8 giây và giữ luôn DB connection.
- **Bug cộng điểm khiến khách không đặt được hàng:** một `RuntimeException` nhỏ trong `loyalty.addPoints()` đánh dấu transaction rollback-only và huỷ sạch đơn hàng.
- **Email "đặt hàng thành công" gửi cho đơn bị huỷ:** `inventory.reserve()` hết hàng nên rollback DB, nhưng email đã gửi ra ngoài từ hai dòng trước đó.

### 1.2 Bản chất mô hình Observer trong JVM và 3 câu hỏi cho mọi listener

Spring cung cấp cơ chế publish-subscribe **trong cùng một JVM** (không qua mạng, không tự lưu xuống đĩa):

- **Event:** object bất kỳ mô tả việc **đã xảy ra** (từ Spring 4.2 không cần kế thừa `ApplicationEvent`; ưu tiên dùng Java 21 `record` bất biến như `OrderPlaced`).
- **`ApplicationEventPublisher`:** interface để bên phát gọi `publishEvent(event)` mà không biết có bao nhiêu bên đang nghe.
- **`ApplicationEventMulticaster`** (mặc định `SimpleApplicationEventMulticaster`): đứng giữa tìm mọi listener gắn `@EventListener` hoặc `@TransactionalEventListener` khớp kiểu tham số rồi gọi chúng.

```text
 OrderService --publishEvent(OrderPlaced)--> ApplicationEventMulticaster
                                                     | tìm theo kiểu
          +----------------------+-------------------+------------------+
          v                      v                                      v
    @EventListener     @TransactionalEventListener       @Async + @Transactional-
   (đồng bộ, cùng tx)  (chờ commit, cùng thread)          EventListener (thread khác)
    AuditListener       LoyaltyListener (REQUIRES_NEW)    EmailListener
```

Trước khi chọn annotation cho bất kỳ listener nào, hãy trả lời đủ **3 câu hỏi cốt lõi**:

| Loại listener | Chạy trên thread nào? | Chạy khi nào? | Lỗi (exception) đi đâu? |
|---|---|---|---|
| `@EventListener` (mặc định) | Thread của bên phát | **Ngay lập tức** trong `publishEvent()` (cùng transaction) | Ném thẳng về bên phát → có thể **rollback** đơn hàng |
| `@TransactionalEventListener` | Thread của bên phát | Ở pha giao dịch đã chọn (mặc định **`AFTER_COMMIT`**); không có tx → **bỏ qua** | Chỉ được ghi log, không rollback dữ liệu đã commit |
| `@Async @EventListener` | Thread của `TaskExecutor` | Ngay lập tức (**không chờ commit**, có thể chưa thấy đơn!) | Đi vào `AsyncUncaughtExceptionHandler`, bên phát không biết |
| `@Async` + `@TransactionalEventListener` | Thread của `TaskExecutor` | **Sau khi commit** mới đẩy vào executor | Đi vào `AsyncUncaughtExceptionHandler`, tự bắt lỗi trong listener |

## 2. `@EventListener` đồng bộ vs `@TransactionalEventListener` sau commit

### 2.1 Cơ chế dispatch của `EventListenerMethodProcessor` và listener đồng bộ

Lúc khởi động, `EventListenerMethodProcessor` quét mọi bean singleton tìm method gắn `@EventListener` (và `@TransactionalEventListener`, vốn mang meta-annotation `@EventListener`) rồi đăng ký adapter vào `ApplicationEventMulticaster`. Khi `publishEvent(new OrderPlaced(...))` chạy:

1. Object thường được Spring bọc thành `PayloadApplicationEvent<OrderPlaced>`.
2. Multicaster tra mọi listener có tham số gán được từ `OrderPlaced` (kết quả được cache theo kiểu).
3. Đánh giá biểu thức SpEL trong `condition` nếu có (ví dụ `condition = "#event.totalVnd > 1_000_000"`).
4. Sắp xếp theo `@Order` (số nhỏ chạy trước; không đặt `@Order` thì thứ tự không đảm bảo).
5. Gọi lần lượt từng listener; nếu method listener **trả về** một object khác `null`, Spring phát tiếp object đó như một sự kiện mới. Sự kiện cũng lan lên parent context nếu có.

Vì mặc định multicaster **không có executor**, `@EventListener` chạy **đồng bộ hoàn toàn trên thread và trong transaction của bên phát**. Điều này không phải lỗi mà là thiết kế có chủ đích cho những việc **bắt buộc cùng sống chết với nghiệp vụ chính** — ví dụ ghi bản ghi audit bắt buộc trong cùng transaction đơn hàng. Nếu listener thứ nhất ném exception, transaction rollback và các listener xếp sau không chạy.

### 2.2 `@TransactionalEventListener`: chỉ chạy đúng pha giao dịch

Khi dùng `@TransactionalEventListener`, sự kiện không chạy ngay lúc `publishEvent()` mà được ghi nhớ vào `TransactionSynchronizationManager` (lưu trong `ThreadLocal`) để chờ giao dịch kết thúc:

```flow
title: @TransactionalEventListener chờ AFTER_COMMIT rồi mới chạy
actors: OrderService (@Transactional), Multicaster, TxManager, EmailListener
OrderService (@Transactional) -> OrderService (@Transactional): reserve inventory & INSERT orders (chưa commit)
OrderService (@Transactional) -> Multicaster: publishEvent(OrderPlaced 42)
Multicaster -> TxManager: thread này có transaction đang mở không? | Tra cứu TransactionSynchronizationManager.
TxManager --> Multicaster: có transaction đang hoạt động
Multicaster -> TxManager: đăng ký TransactionSynchronization (pha AFTER_COMMIT) | EmailListener CHƯA chạy lúc này.
Multicaster --> OrderService (@Transactional): publishEvent() trả về ngay
OrderService (@Transactional) -> TxManager: method kết thúc sạch -> COMMIT database
TxManager -> EmailListener: afterCommit -> gọi on(OrderPlaced 42) | Dữ liệu đã nằm chắc trong DB.
note TxManager: Rollback -> listener AFTER_COMMIT không bao giờ chạy; không có TX -> bỏ qua lặng lẽ trừ fallbackExecution = true
```

Bốn pha của `TransactionPhase`:
- `BEFORE_COMMIT`: chạy ngay trước khi commit, vẫn trong transaction nên ném exception còn rollback được.
- `AFTER_COMMIT` (**mặc định**): chỉ chạy khi transaction commit thành công; chạy trên cùng thread ngay trước khi method `@Transactional` trả về.
- `AFTER_ROLLBACK`: chỉ chạy khi transaction rollback (ví dụ giải phóng tài nguyên đã giữ ngoài DB). Lưu ý thứ tự: nếu một `@EventListener` đồng bộ xếp trước ném exception khiến multicaster dừng giữa chừng, listener `AFTER_ROLLBACK` xếp sau chưa kịp đăng ký sẽ không chạy.
- `AFTER_COMPLETION`: chạy sau khi kết thúc dù commit hay rollback.

**Cảnh báo quan trọng khi phát ngoài transaction:** nếu `publishEvent()` chạy ở một method không có `@Transactional` (hoặc gọi qua `this` mất proxy), `@TransactionalEventListener` mặc định **im lặng bỏ qua sự kiện** (chỉ ghi log mức DEBUG). Chỉ khi sự kiện thực sự hợp lệ cả ngoài transaction mới khai báo `fallbackExecution = true`.

### 2.3 Refactor `OrderService`: event `record` bất biến và `OrderAuditListener`

Thiết kế sự kiện bằng Java 21 `record` đặt tên ở **thì quá khứ** (`OrderPlaced`, không phải `PlaceOrder`), chứa đủ ID và dữ liệu cần thiết — **tuyệt đối không nhét entity JPA vào sự kiện**:

```java
// SAU KHI TÁCH: OrderService chỉ giữ nghiệp vụ đặt hàng cốt lõi
public record OrderPlaced(long orderId, long customerId, long totalVnd, String customerEmail) {}

@Service
public class OrderService {
    private final OrderRepository orders;
    private final InventoryService inventory;
    private final ApplicationEventPublisher events;

    public OrderService(OrderRepository orders,
                        InventoryService inventory,
                        ApplicationEventPublisher events) {
        this.orders = orders;
        this.inventory = inventory;
        this.events = events;
    }

    @Transactional
    public long placeOrder(PlaceOrderCommand cmd) {
        inventory.reserve(cmd.lines());
        Order order = orders.save(Order.create(cmd));
        events.publishEvent(new OrderPlaced(
                order.getId(), cmd.customerId(), order.getTotalVnd(), cmd.customerEmail()));
        return order.getId();
    }
}
```

Tác vụ audit bắt buộc cùng commit/rollback với đơn hàng dùng `@EventListener` đồng bộ:

```java
@Component
class OrderAuditListener {
    private final AuditRepository audit;

    OrderAuditListener(AuditRepository audit) {
        this.audit = audit;
    }

    @EventListener
    @Order(1)
    public void on(OrderPlaced event) {
        audit.save(AuditEntry.orderPlaced(event.orderId(), event.customerId(), event.totalVnd()));
    }
}
```

## 3. Ghi DB sau commit (`REQUIRES_NEW`), chạy bất đồng bộ (`@Async`) và giới hạn bền vững (Outbox)

### 3.1 Ghi DB trong listener `AFTER_COMMIT`: bắt buộc `REQUIRES_NEW` từ Spring 6.1+

Ở pha `AFTER_COMMIT`, transaction gốc đã commit nhưng tài nguyên kết nối cũ vẫn còn gắn tạm trên thread. Nếu bạn chỉ gắn `@Transactional` mặc định (`Propagation.REQUIRED`) trên listener, nó sẽ cố bám vào transaction đã kết thúc và các câu `INSERT`/`UPDATE` có thể **không bao giờ được commit**.

Từ **Spring Framework 6.1+ (Spring Boot 3.2+)**, Spring chủ động **chặn ứng dụng khởi động** nếu phát hiện lỗi này với thông báo rõ ràng: *"@TransactionalEventListener method must not be annotated with @Transactional unless when declared as REQUIRES_NEW or NOT_SUPPORTED"*.

Để cộng điểm thành viên không làm hỏng đơn hàng mà vẫn ghi DB an toàn:

```java
@Component
class LoyaltyPointsListener {
    private final LoyaltyService loyalty;
    private final FailedEventRecorder failedRecorder; // bean riêng cũng dùng REQUIRES_NEW

    LoyaltyPointsListener(LoyaltyService loyalty, FailedEventRecorder failedRecorder) {
        this.loyalty = loyalty;
        this.failedRecorder = failedRecorder;
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW) // mở transaction độc lập sau commit
    public void on(OrderPlaced event) {
        try {
            loyalty.addPoints(event.customerId(), event.totalVnd() / 10_000);
        } catch (RuntimeException ex) {
            // Lưu lỗi ở bean REQUIRES_NEW riêng phòng trường hợp tx hiện tại đã rollback-only
            failedRecorder.record("loyalty", event, ex);
        }
    }
}
```

Lưu ý chi tiết tinh tế trên production: nếu `loyalty.addPoints()` làm transaction `REQUIRES_NEW` hiện tại bị đánh dấu rollback-only, lời gọi `failedRepository.save(...)` nằm chung transaction đó cũng sẽ bị rollback theo. Đưa việc ghi bảng `failed_events` sang một bean `FailedEventRecorder` có `REQUIRES_NEW` riêng giúp bản ghi lỗi chắc chắn được lưu lại để job chạy lại sau.

### 3.2 Gửi email không chặn request bằng `@Async` + `@TransactionalEventListener`

Ghép `@Async` với `@TransactionalEventListener` là mẫu thực chiến phổ biến nhất cho việc phụ chậm (email, webhook, thông báo đẩy): chờ commit xong rồi mới đẩy sang thread pool riêng để request đặt hàng trả về ngay.

Đừng dùng executor mặc định của Spring Boot (`applicationTaskExecutor`) cho việc quan trọng vì nó có **hàng đợi không giới hạn** (`Integer.MAX_VALUE`), dễ tích tụ hàng trăm nghìn tác vụ trong RAM khi SMTP chậm. Hãy khai báo executor riêng có trần hàng đợi, `CallerRunsPolicy` tạo backpressure, `TaskDecorator` chép MDC/trace và graceful shutdown:

```java
@Configuration(proxyBeanMethods = false)
@EnableAsync
class AsyncEventConfig {

    @Bean("eventExecutor")
    ThreadPoolTaskExecutor eventExecutor() {
        var ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(4);
        ex.setMaxPoolSize(8);
        ex.setQueueCapacity(1_000);
        ex.setThreadNamePrefix("event-");
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        ex.setWaitForTasksToCompleteOnShutdown(true);
        ex.setAwaitTerminationSeconds(20);
        ex.setTaskDecorator(runnable -> {
            Map<String, String> mdc = MDC.getCopyOfContextMap();
            return () -> {
                if (mdc != null) MDC.setContextMap(mdc);
                try { runnable.run(); } finally { MDC.clear(); }
            };
        });
        return ex;
    }
}
```

```java
@Component
class OrderConfirmationEmailListener {
    private static final Logger log = LoggerFactory.getLogger(OrderConfirmationEmailListener.class);
    private final EmailService email;

    OrderConfirmationEmailListener(EmailService email) {
        this.email = email;
    }

    @Async("eventExecutor")
    @TransactionalEventListener
    public void on(OrderPlaced event) {
        try {
            email.sendOrderConfirmation(event.customerEmail(), event.orderId());
        } catch (Exception ex) {
            log.warn("Gửi email xác nhận thất bại cho đơn {}", event.orderId(), ex);
        }
    }
}
```

Hai lưu ý với `@Async`:
- **Exception của method `void` không quay về bên phát** mà đi vào `AsyncUncaughtExceptionHandler` (mặc định chỉ log) — luôn tự `try-catch` hoặc cấu hình handler kèm metric cảnh báo.
- **Không dùng `@Async @EventListener` (thiếu `Transactional`) để đọc đơn vừa tạo:** thread mới không kế thừa transaction của bên phát, nên nếu chạy kịp trước khi `placeOrder()` commit, nó sẽ không thấy bản ghi `orderId` trong DB.

### 3.3 Khi sự kiện trong bộ nhớ không đủ: khoảng hở crash và Transactional Outbox

Sự kiện Spring sống hoàn toàn trong RAM. Nếu nghiệp vụ kho hoặc xuất hoá đơn điện tử yêu cầu **tuyệt đối không được sót đơn nào**, Spring Event không thể đảm bảo độ bền:

```flow
title: Khoảng hở mất sự kiện của Spring Event vs độ bền của Transactional Outbox
actors: OrderService, PostgreSQL, EventExecutor (RAM), Warehouse / Kafka
note: Kịch bản 1: Spring Event trong RAM
OrderService -> PostgreSQL: COMMIT đơn #42 thành công
OrderService -> EventExecutor (RAM): xếp OrderPlaced vào hàng đợi
EventExecutor (RAM) -x EventExecutor (RAM): Pod bị OOMKilled / crash trước khi gửi! | Đơn đã commit nhưng kho KHÔNG BAO GIỜ nhận được sự kiện.
note: Kịch bản 2: Transactional Outbox
OrderService -> PostgreSQL: INSERT orders + INSERT outbox_events (CÙNG 1 TX) -> COMMIT | Hoặc cả hai cùng lưu, hoặc cả hai cùng rollback.
PostgreSQL -> Warehouse / Kafka: Relay (Polling / Debezium CDC) đọc outbox và phát Kafka | Pod crash lúc nào cũng phát lại được; consumer xử lý idempotent.
```

Với hệ thống monolith chia module muốn giữ đúng cú pháp `@ApplicationModuleListener` nhưng có độ bền giống Outbox mà không phải tự viết relay, bạn có thể dùng **Event Publication Registry** của **Spring Modulith** (tự lưu sự kiện vào bảng DB trong cùng transaction và phát lại những sự kiện chưa hoàn tất khi pod khởi động lại). Xem thêm bài [@Transactional từ A–Z](spring-transactional) và [Transactional Outbox](system-design-transactional-outbox).

### 3.4 Sự kiện vòng đời Spring Boot và viết Integration Test với `@RecordApplicationEvents`

Ngoài sự kiện nghiệp vụ tự định nghĩa, bạn dùng chính `@EventListener` để lắng nghe các sự kiện vòng đời của Spring Boot: `ApplicationReadyEvent` (warm-up cache an toàn sau khi proxy và server sẵn sàng), `AvailabilityChangeEvent` (phản ứng khi liveness/readiness đổi), `ContextClosedEvent` (dọn dẹp). Riêng `ApplicationStartingEvent` và `ApplicationEnvironmentPreparedEvent` phát trước khi có bean nên phải đăng ký qua `SpringApplication.addListeners(...)`.

Khi test listener `AFTER_COMMIT` và `@Async`, dùng `@RecordApplicationEvents` (từ Spring 5.3.3+) và **tuyệt đối không gắn `@Transactional` lên class test** (vì test mặc định rollback nên listener `AFTER_COMMIT` sẽ không bao giờ chạy):

```java
@SpringBootTest
@RecordApplicationEvents
class OrderEventsIT {
    @Autowired OrderService orderService;
    @Autowired ApplicationEvents events;
    @MockitoBean EmailService email;
    @MockitoBean InventoryService inventory;

    @Test
    void publishesEventAndSendsEmailAfterCommit() {
        long orderId = orderService.placeOrder(sampleCommand());

        assertThat(events.stream(OrderPlaced.class))
                .extracting(OrderPlaced::orderId)
                .containsExactly(orderId);
        verify(email, timeout(2_000)).sendOrderConfirmation(anyString(), eq(orderId));
    }

    @Test
    void doesNotSendEmailWhenOrderRollsBack() {
        doThrow(new OutOfStockException("SKU-01")).when(inventory).reserve(any());

        assertThatThrownBy(() -> orderService.placeOrder(sampleCommand()))
                .isInstanceOf(OutOfStockException.class);
        verify(email, after(500).never()).sendOrderConfirmation(anyString(), anyLong());
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 `@TransactionalEventListener` bị bỏ qua im lặng vì phát ngoài transaction

- **Triệu chứng:** Email hoặc sự kiện không chạy ở một luồng mới thêm (như job nền hoặc API không có `@Transactional`), không hề có ngoại lệ trong log.
- **Nguyên nhân:** Mặc định `fallbackExecution = false`, nên khi `publishEvent()` chạy lúc thread không có transaction hoạt động (hoặc bị self-invocation mất `@Transactional`), Spring âm thầm bỏ qua listener.
- **Cách phát hiện:** Bật `logging.level.org.springframework.transaction.event=DEBUG` thấy thông báo bỏ qua event do không có transaction; viết integration test cho từng luồng gọi.
- **Cách sửa:** Đảm bảo bên phát luôn chạy trong `@Transactional`, hoặc đặt tường minh `fallbackExecution = true` nếu sự kiện được phép phát ngoài transaction.

### 4.2 Listener đồng bộ làm rollback nghiệp vụ chính hoặc kéo chậm request

- **Triệu chứng:** Lỗi ở module tích điểm/thống kê khiến khách không đặt được hàng; hoặc API đặt hàng chậm đúng bằng thời gian gửi email.
- **Nguyên nhân:** Hiểu nhầm `@EventListener` chạy bất đồng bộ; thực tế nó chạy đồng bộ ngay trên thread và trong transaction của bên phát.
- **Cách phát hiện:** Stack trace lỗi đặt hàng đi qua `ApplicationListenerMethodAdapter`; trace OpenTelemetry cho thấy span gửi email nằm trọn trong span `POST /orders`.
- **Cách sửa:** Chuyển việc phụ sang `@TransactionalEventListener` (`AFTER_COMMIT`), ghép thêm `@Async` với executor có giới hạn cho I/O chậm, và tự bắt lỗi trong listener.

### 4.3 Ghi DB trong listener `AFTER_COMMIT` thiếu `Propagation.REQUIRES_NEW`

- **Triệu chứng:** Trên Spring Boot 3.2+ (Spring 6.1+), ứng dụng từ chối khởi động ngay với lỗi yêu cầu `REQUIRES_NEW` hoặc `NOT_SUPPORTED`; trên phiên bản cũ hơn, dữ liệu listener ghi vào DB âm thầm biến mất.
- **Nguyên nhân:** Ở pha `AFTER_COMMIT`, transaction cũ đã kết thúc nhưng tài nguyên vẫn gắn trên thread nên `@Transactional` mặc định (`REQUIRED`) không mở transaction mới.
- **Cách phát hiện:** Thông báo lỗi startup ở Spring 6.1+; trên bản cũ, bật log transaction thấy không có lệnh `COMMIT` cho thao tác của listener.
- **Cách sửa:** Khai báo `@Transactional(propagation = Propagation.REQUIRES_NEW)` trên listener (hoặc gọi sang một service riêng chạy `REQUIRES_NEW`).

### 4.4 Coi sự kiện Spring là bền vững hoặc nhét entity JPA vào sự kiện

- **Triệu chứng:** Đối soát cuối ngày thiếu một vài đơn chưa đồng bộ sang kho đúng lúc pod restart/OOMKilled; hoặc listener `@Async` văng `LazyInitializationException`.
- **Nguyên nhân:** Sự kiện Spring chỉ nằm trên RAM nên mất sạch khi pod chết sau commit; còn truyền entity JPA vào sự kiện khiến listener chạm vào quan hệ `LAZY` sau khi persistence context đã đóng.
- **Cách phát hiện:** Đối chiếu số đơn đã commit với số sự kiện kho xử lý tại thời điểm deploy/restart; tìm `LazyInitializationException` trên thread `event-*`.
- **Cách sửa:** Mọi sự kiện phải là `record` bất biến chỉ chứa ID và giá trị phẳng; chuyển các nghiệp vụ bắt buộc không được mất sang **Transactional Outbox** (hoặc Spring Modulith event publication registry).

:::pitfall Nhét entity JPA vào payload của sự kiện
Viết `events.publishEvent(new OrderPlaced(order))` với `order` là `@Entity` là nguồn gốc kinh điển của `LazyInitializationException` khi listener `@Async` hay `AFTER_COMMIT` gọi `event.order().getLines()`. Ngoài ra, entity là mutable nên listener này có thể sửa dữ liệu làm hỏng listener khác. Luôn dùng `record` bất biến; nếu listener cần thêm dữ liệu thì tự truy vấn lại theo `orderId`.
:::

## 5. Trade-off và khi nào không dùng

**So sánh ba cách nối nghiệp vụ sau khi xử lý chính:**

| Tiêu chí | Gọi trực tiếp qua interface | Sự kiện Spring (in-memory) | Transactional Outbox + Kafka |
|---|---|---|---|
| Phụ thuộc giữa module | Chặt (service chính biết hết) | Lỏng (thêm listener không sửa bên phát) | Lỏng, xuyên nhiều microservice |
| Dễ lần theo luồng code | Dễ nhất (`Ctrl+Click`) | Trung bình (phải tìm listener theo event) | Khó nhất (cần distributed tracing) |
| Độ bền khi pod crash | Trong cùng 1 DB transaction | **Không bền** (mất phần chưa chạy) | **Bền vững** (at-least-once + idempotent) |
| Độ trễ | Thấp nhất | Thấp | Cao hơn (mili giây tới vài giây) |

**Khi nào KHÔNG nên dùng Spring Application Events:**

- **Nghiệp vụ bắt buộc phải xảy ra không được sót** (đồng bộ kho, xuất hoá đơn điện tử, thanh toán, đẩy sang service khác): phải dùng Transactional Outbox + message broker.
- **Bên phát cần nhận giá trị trả về để quyết định bước tiếp theo** (ví dụ tính tổng giảm giá hay kiểm tra gian lận): đó là lời gọi đồng bộ, không phải sự kiện — gọi trực tiếp qua interface.
- **Chia nhỏ một luồng nghiệp vụ thành chuỗi 6–8 event lồng nhau:** tạo ra "event spaghetti" cực khó đọc và debug khi có sự cố; chỉ dùng sự kiện cho phản ứng phụ độc lập.

```text
Sau khi nghiệp vụ chính xong, cần làm thêm việc X?
  ├─ Bên phát cần kết quả trả về từ X?              -> Gọi trực tiếp qua interface
  ├─ X bắt buộc phải xảy ra kể cả khi pod crash?    -> Transactional Outbox / Kafka (hoặc Modulith)
  └─ X là việc phụ trong cùng JVM (chấp nhận hiếm khi sót)
      ├─ Phải cùng commit/rollback với đơn hàng?    -> @EventListener đồng bộ
      └─ Chỉ chạy sau khi đơn đã commit?            -> @TransactionalEventListener (AFTER_COMMIT)
          ├─ Có ghi DB?                             -> thêm @Transactional(REQUIRES_NEW)
          └─ Chậm (email, HTTP)?                    -> thêm @Async("customExecutor") + tự bắt lỗi
```

## 6. Checklist khi Review PR

- **Payload của sự kiện có phải Java `record` bất biến, tên thì quá khứ và KHÔNG chứa `@Entity` JPA không?**
- **Tác vụ phụ (email, thông báo, webhook) đã dùng `@TransactionalEventListener` thay vì `@EventListener` đồng bộ chưa?**
- **Bên gọi `publishEvent()` có chắc chắn đang chạy trong `@Transactional` (và không bị self-invocation) để listener không bị bỏ qua im lặng không?**
- **Listener `AFTER_COMMIT` có ghi DB đã gắn `@Transactional(propagation = Propagation.REQUIRES_NEW)` chưa?**
- **Listener `@Async` có chỉ định executor riêng (có `queueCapacity`, `TaskDecorator` chép MDC, graceful shutdown) và tự `try-catch` xử lý lỗi chưa?**
- **Tác vụ trong listener có thực sự chấp nhận mất nếu pod crash ngay sau commit không?** Nếu không (hoá đơn, kho, tiền), yêu cầu chuyển sang Transactional Outbox.

## 7. Góc phỏng vấn

:::interview "`@EventListener` và `@TransactionalEventListener` khác nhau thế nào? Listener chạy trên thread nào và lỗi của nó đi đâu?"
- **`@EventListener` (mặc định đồng bộ):** chạy ngay bên trong lời gọi `publishEvent()`, trên **cùng thread** và trong **cùng transaction** của bên phát. Nếu listener chậm, request chậm theo; nếu listener ném exception, exception quay về bên phát, có thể **rollback transaction** và ngăn các listener xếp sau chạy. Dùng cho việc bắt buộc cùng sống chết với nghiệp vụ chính (như ghi audit).
- **`@TransactionalEventListener`:** không chạy ngay mà đăng ký một `TransactionSynchronization` vào `TransactionSynchronizationManager` và chỉ gọi ở pha giao dịch đã chọn (mặc định **`AFTER_COMMIT`**; ngoài ra còn `BEFORE_COMMIT`, `AFTER_ROLLBACK`, `AFTER_COMPLETION`). Nếu transaction rollback thì listener `AFTER_COMMIT` không chạy. Chạy trên **cùng thread** của bên phát ngay sau commit; exception sau commit chỉ được ghi log và không ảnh hưởng dữ liệu đã commit.

**Follow-up hay gặp:**
- *"Phát sự kiện ở method không có transaction thì `@TransactionalEventListener` có chạy không?"* → **Không** — mặc định (`fallbackExecution = false`) sự kiện bị bỏ qua im lặng (chỉ ghi log DEBUG). Phải đảm bảo bên phát có `@Transactional`, hoặc khai báo tường minh `fallbackExecution = true` nếu sự kiện hợp lệ cả ngoài transaction.
- *"Khi nào vẫn nên chọn `@EventListener` đồng bộ thay vì `@TransactionalEventListener`?"* → Khi tác vụ phụ bắt buộc phải nằm trong cùng đơn vị nguyên tử với nghiệp vụ chính (ví dụ ghi bảng audit bắt buộc: có đơn là phải có audit, lỗi ghi audit thì phải rollback đơn).

**Bị trừ điểm:** trả lời "`@EventListener` chạy bất đồng bộ mặc định", hoặc gửi email ngay trong listener đồng bộ trước khi commit.
:::

:::interview "Gửi email và cộng điểm sau khi đặt hàng bằng sự kiện: bạn chọn loại listener nào, ghi DB ra sao và khi nào sự kiện Spring không đủ?"
- **Gửi email (chậm, I/O ngoài):** dùng **`@Async("eventExecutor")` + `@TransactionalEventListener`** (`AFTER_COMMIT`) để chỉ gửi khi đơn đã commit và không kéo chậm request. Phải khai báo executor riêng có giới hạn `queueCapacity` (không dùng executor mặc định hàng đợi vô hạn của Boot), gắn `TaskDecorator` truyền MDC/`SecurityContext`, bật `waitForTasksToCompleteOnShutdown` và tự `try-catch` log/cảnh báo lỗi.
- **Cộng điểm (ghi DB sau commit):** dùng **`@TransactionalEventListener` + `@Transactional(propagation = Propagation.REQUIRES_NEW)`**. Ở pha `AFTER_COMMIT`, transaction cũ đã xong nhưng kết nối vẫn dính thread nên thiếu `REQUIRES_NEW` sẽ khiến ghi DB không commit (và từ **Spring 6.1+**, ứng dụng báo lỗi không khởi động luôn). Nếu lỗi, lưu vào bảng `failed_events` (qua bean `REQUIRES_NEW` riêng) để job thử lại.
- **Giới hạn độ bền:** sự kiện Spring nằm trên RAM; nếu pod chết/OOMKilled ngay sau commit hoặc khi tác vụ còn trong hàng đợi executor thì sự kiện mất vĩnh viễn. Với nghiệp vụ bắt buộc không được mất (đồng bộ kho, hoá đơn, thanh toán), phải chuyển sang **Transactional Outbox** (ghi bảng outbox trong cùng transaction rồi relay lên Kafka) hoặc Spring Modulith event publication registry.

**Follow-up hay gặp:**
- *"Vì sao kết hợp `@Async @EventListener` (không phải transactional) lại có thể không tìm thấy đơn hàng vừa tạo?"* → Vì `@Async` đẩy sang thread khác ngay khi gọi `publishEvent()` trước lúc transaction của bên phát kịp commit; thread mới đọc DB ở mức isolation chuẩn sẽ chưa nhìn thấy bản ghi chưa commit.
- *"Viết `@SpringBootTest` kiểm tra listener `AFTER_COMMIT` có bẫy gì hay gặp?"* → Nếu đặt `@Transactional` lên class test, Spring Test mặc định rollback cuối mỗi test nên transaction không bao giờ commit và listener `AFTER_COMMIT` không bao giờ chạy. Phải bỏ `@Transactional` trên test, dùng `@RecordApplicationEvents` và Mockito `timeout(...)` cho listener `@Async`.

**Bị trừ điểm:** coi sự kiện Spring là bền vững khi pod crash, quên `REQUIRES_NEW` khi ghi DB sau commit, hoặc nhét entity JPA vào sự kiện rồi đọc lazy field trong listener `@Async`.
:::

## Key takeaways

- `@EventListener` mặc định chạy đồng bộ trên cùng thread và cùng transaction với bên phát; exception từ nó có thể rollback toàn bộ nghiệp vụ chính.
- `@TransactionalEventListener` chờ pha `AFTER_COMMIT` (mặc định); nếu phát ngoài transaction thì sự kiện bị bỏ qua im lặng trừ khi đặt `fallbackExecution = true`.
- Ghi DB trong listener `AFTER_COMMIT` bắt buộc phải có `@Transactional(propagation = Propagation.REQUIRES_NEW)` — từ Spring 6.1+ thiếu nó sẽ chặn khởi động.
- Ghép `@Async` + `@TransactionalEventListener` cho tác vụ I/O chậm, nhưng luôn dùng executor riêng có giới hạn hàng đợi, `TaskDecorator` chép MDC và tự bắt lỗi.
- Thiết kế sự kiện là Java `record` bất biến không chứa entity JPA; với nghiệp vụ không được phép mất khi crash, dùng Transactional Outbox thay cho sự kiện trong RAM.
