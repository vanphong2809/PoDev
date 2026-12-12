---
id: art-observer-pattern
slug: observer-pattern
title: "Observer pattern: báo cho nhiều bên mà không cần biết họ là ai"
summary: "Áp dụng Observer trong Java và Spring Boot 3: push vs pull, vì sao ApplicationEvent mặc định đồng bộ cùng transaction, dùng @TransactionalEventListener + @Async, cô lập lỗi, chống lapsed listener và unit test."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 21
tags: [observer, behavioral, listener, event, publish-subscribe, memory-leak]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-12, q-design-pattern-34]
relatedArticles: [design-patterns-introduction, strategy-pattern, mediator-pattern, design-patterns-in-spring]
---

Trong codebase Spring Boot đi làm hàng ngày, hàm `placeOrder()` rất dễ biến thành "bãi đỗ" cho mọi tác vụ ăn theo: gửi email, cộng điểm thưởng, báo kho, ghi audit log, bắn SMS. Mỗi team mới lại xin nhét thêm một dependency vào constructor, rồi một chiều server SMTP chậm 5 giây kéo theo toàn bộ API đặt hàng timeout theo. **Observer** tách bên phát khỏi mọi bên nghe — nhưng nếu hiểu nhầm rằng Observer (hay `ApplicationEventPublisher` của Spring) mặc định chạy **bất đồng bộ**, hoặc quên huỷ đăng ký listener, bạn sẽ sớm gặp sự cố rollback oan và rò rỉ bộ nhớ trên production.

*(Đã quen cấu trúc Subject/Observer cơ bản? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 3 để xem `ApplicationEventPublisher`, `@TransactionalEventListener`, bẫy `REQUIRES_NEW` và cách viết test `@RecordApplicationEvents`.)*

## 1. Bài toán thực tế và bản chất của Observer

### 1.1 Nỗi đau trong codebase thực tế

Tại **ShopNow**, sau một năm vận hành, `OrderService.placeOrder()` mang theo một danh sách dài các tác vụ phụ không thuộc trách nhiệm lõi của luồng đặt đơn:

```java
// TRƯỚC KHI TÁCH: luồng đặt hàng bị trói chặt vào 5 module ăn theo
@Service
public class OrderService {
    private final OrderRepository orders;
    private final EmailService emailService;
    private final LoyaltyService loyaltyService;
    private final WarehouseClient warehouseClient;
    private final AuditLogService auditLog;
    // Đội CRM sắp xin thêm SmsService vào constructor này!

    @Transactional
    public Order placeOrder(Cart cart) {
        Order order = orders.save(Order.from(cart));
        emailService.sendConfirmation(order);   // SMTP chậm 5s -> API đặt hàng chậm 5s
        loyaltyService.addPoints(order);        // lỗi cộng điểm -> rollback luôn đơn hàng!
        warehouseClient.notifyNewOrder(order);
        auditLog.recordPlaced(order);
        return order;
    }
}
```

Cứ mỗi lần đội CRM hay phân tích dữ liệu cần chạy thêm một việc sau khi khách đặt hàng, họ lại phải sửa `OrderService`, thêm bean vào constructor, đẩy PR chờ đội Đặt hàng review và kéo theo một loạt unit test cũ phải sửa mock. Nguy hiểm hơn, một lỗi nhỏ ở dịch vụ email hay điểm thưởng lại làm gãy luôn giao dịch đặt hàng.

### 1.2 Bản chất và mô hình tư duy

**Observer** là pattern trong đó một đối tượng phát sự kiện (**subject** hay **publisher**) giữ danh sách các đối tượng quan tâm (**observer** hay **listener**) và thông báo cho họ mỗi khi có sự kiện (**event**) xảy ra. Subject chỉ phụ thuộc vào interface chung của observer, hoàn toàn không biết có bao nhiêu bên đang nghe hay họ sẽ làm gì.

Mô hình tư duy cốt lõi là **đảo chiều phụ thuộc**: thay vì `OrderService` phải biết `LoyaltyService` và `EmailService`, giờ mọi listener phụ thuộc vào một **event bất biến** (`OrderPlaced`). Bên phát đứng yên, bên nghe thêm bớt tự do:

```text
  OrderService --publish(OrderPlaced)--> Subject / EventPublisher
                                           |-> EmailListener
                                           |-> LoyaltyListener
                                           |-> AuditListener
  OrderService không biết danh sách bên phải có bao nhiêu listener.
```

Một sự thật quan trọng phải nhớ ngay từ đầu: **Observer ở dạng cơ bản chạy hoàn toàn đồng bộ trên cùng thread của bên phát**. Subject duyệt từng listener theo vòng lặp và chờ từng bên xử lý xong mới quay lại. Nếu cần bất đồng bộ hoặc bền vững khi crash, bạn phải chủ động bổ sung cơ chế (`@Async`, thread pool, hoặc message broker).

## 2. Cơ chế Observer thuần Java: Push/Pull và cô lập lỗi

Mục này đi từ luồng chạy đồng bộ mặc định, cách chọn mô hình dữ liệu Push/Pull, tới bản cài đặt thuần Java biết cô lập lỗi từng listener và tránh `ConcurrentModificationException`.

### 2.1 Luồng đồng bộ mặc định và bài toán cô lập lỗi

Khi `OrderService` gọi `publish(OrderPlaced)`, subject gọi tuần tự từng listener trên đúng thread hiện tại. Tổng thời gian của `publish()` bằng **tổng thời gian** mọi listener cộng lại. Và nếu subject không `try/catch` từng bước, một exception từ `EmailListener` sẽ văng thẳng về `OrderService` và chặn đứng `LoyaltyListener` phía sau.

Sơ đồ dưới đây cho thấy cơ chế cô lập lỗi ở một subject tự viết:

```flow
title: Cô lập lỗi: một listener hỏng không chặn các listener phía sau
actors: OrderService, OrderEvents, EmailListener, LoyaltyListener
OrderService -> OrderEvents: publish(OrderPlaced) | Luồng chính chỉ phát sự kiện.
OrderEvents -> EmailListener: onOrderPlaced(event) | Gọi tuần tự trên cùng thread.
EmailListener -x OrderEvents: MailException | Server email đang gặp sự cố.
OrderEvents -> OrderEvents: bắt lỗi, ghi log + metric | Cô lập lỗi, không để lan ngược lên OrderService.
OrderEvents -> LoyaltyListener: onOrderPlaced(event) | Listener phía sau vẫn chạy bình thường.
LoyaltyListener --> OrderEvents: xong
OrderEvents --> OrderService: publish() trả về | Đơn hàng không bị ảnh hưởng vì lỗi email.
```

Khi thiết kế payload cho sự kiện `OrderPlaced`, bạn chọn giữa hai mô hình **Push** và **Pull**:

- **Push model**: sự kiện mang sẵn dữ liệu cần thiết (`OrderPlaced(orderId, customerId, total)`). Listener xử lý được ngay không cần truy vấn lại DB, nhưng payload có thể chở thừa trường và luôn là bản chụp (snapshot) tại thời điểm phát.
- **Pull model**: sự kiện chỉ báo id (`OrderPlaced(orderId)`), listener tự hỏi lại repository/service để lấy dữ liệu mới nhất. Linh hoạt và gọn payload, nhưng mỗi listener tốn thêm một truy vấn DB và có thể thấy trạng thái đã thay đổi so với khoảnh khắc phát.

Thực chiến hay chọn **hybrid**: đẩy kèm các trường nhỏ, bất biến và hay dùng nhất (`orderId`, `customerId`, `total`, `occurredAt`), để listener nào cần chi tiết sâu hơn (danh sách dòng hàng) mới tự pull theo `orderId`.

### 2.2 Bản cài đặt thuần Java an toàn và Unit Test

`java.util.Observer` đã bị **deprecated từ Java 9** (vì `Observable` là class không phải interface, thiếu generic type-safety và không rõ thứ tự đồng bộ). Trong Java 21 thuần, hãy tự định nghĩa `record` sự kiện và listener gọn gàng, dùng `CopyOnWriteArrayList` để không nổ `ConcurrentModificationException` nếu có ai đăng ký/huỷ đăng ký giữa lúc đang phát, đồng thời trả về handle `AutoCloseable` giúp huỷ đăng ký không bao giờ quên:

```java
public record OrderPlaced(long orderId, long customerId, long total) {}

@FunctionalInterface
public interface OrderPlacedListener {
    void onOrderPlaced(OrderPlaced event);
}

public class OrderEvents {
    private static final Logger log = LoggerFactory.getLogger(OrderEvents.class);
    private final List<OrderPlacedListener> listeners = new CopyOnWriteArrayList<>();

    public AutoCloseable subscribe(OrderPlacedListener listener) {
        listeners.add(listener);
        return () -> listeners.remove(listener); // handle giúp huỷ đăng ký gọn qua try-with-resources
    }

    public void publish(OrderPlaced event) {
        for (OrderPlacedListener listener : listeners) {
            try {
                listener.onOrderPlaced(event);
            } catch (RuntimeException ex) {
                log.warn("Listener {} lỗi với đơn {}", listener.getClass().getSimpleName(), event.orderId(), ex);
            }
        }
    }
}
```

`CopyOnWriteArrayList` sao chép mảng mỗi lần `add`/`remove`, nên chỉ phù hợp khi số lần đọc (`publish`) nhiều hơn rất nhiều so với số lần đăng ký/huỷ đăng ký.

Kiểm chứng ngay bằng JUnit hai thuộc tính sống còn: cô lập lỗi và huỷ đăng ký qua `AutoCloseable`:

```java
@Test
void failingListenerDoesNotBlockRemainingListenersAndUnsubscribeWorks() throws Exception {
    OrderEvents events = new OrderEvents();
    List<Long> received = new ArrayList<>();

    events.subscribe(e -> { throw new IllegalStateException("SMTP down"); });
    try (AutoCloseable handle = events.subscribe(e -> received.add(e.orderId()))) {
        events.publish(new OrderPlaced(101L, 7L, 500_000));
    }
    events.publish(new OrderPlaced(102L, 7L, 500_000)); // đã unsubscribe

    assertThat(received).containsExactly(101L);
}
```

## 3. Observer trong Spring Boot 3: `ApplicationEventPublisher` và bẫy Transaction

Trong ứng dụng Spring Boot, bạn hầu như **không cần tự viết `OrderEvents`**. Spring đã tích hợp sẵn Observer qua `ApplicationEventPublisher` (subject) và `@EventListener` / `@TransactionalEventListener` (observer) chạy qua `SimpleApplicationEventMulticaster`.

### 3.1 Cách Spring xử lý sự kiện và khác biệt quan trọng so với bản tự viết

Khi bạn gọi `events.publishEvent(new OrderPlaced(...))`, `SimpleApplicationEventMulticaster` tìm mọi bean có method `@EventListener` khớp kiểu tham số (kết quả được cache theo kiểu sự kiện), sắp xếp theo `@Order` nếu có, kiểm tra điều kiện SpEL `condition`, rồi **gọi tuần tự trên cùng thread và cùng transaction**.

Hai khác biệt dễ gây sự cố nếu không đọc kỹ:

1. **Spring mặc định KHÔNG cô lập lỗi**: nếu một `@EventListener` ném runtime exception, lỗi văng thẳng về `publishEvent()`, các listener sau không chạy và `@Transactional` của `placeOrder()` bị **rollback toàn bộ**.
2. **Giá trị trả về của `@EventListener` được phát tiếp thành event mới**: nếu method listener trả về một object khác `null` (không phải `void`), Spring tự coi đó là sự kiện mới và phát tiếp — rất tiện nối chuỗi sự kiện nhưng cũng dễ vô tình tạo vòng lặp (re-entrancy).

### 3.2 Kết hợp `@TransactionalEventListener` và `@Async` đúng chuẩn

Với các tác vụ phụ chỉ nên chạy **sau khi đơn hàng đã commit chắc chắn xuống DB** (như gửi email xác nhận, báo nhóm chăm sóc VIP), hãy chuyển từ `@EventListener` sang `@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)` và tách sang thread riêng bằng `@Async`:

```java
@Service
public class OrderService {
    private final OrderRepository orders;
    private final ApplicationEventPublisher events;

    public OrderService(OrderRepository orders, ApplicationEventPublisher events) {
        this.orders = orders;
        this.events = events;
    }

    @Transactional
    public Order placeOrder(Cart cart) {
        Order order = orders.save(Order.from(cart));
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order;
    }
}
```

Ở phía listener, chú ý cách phối hợp annotation cho ba kịch bản phổ biến:

```java
@Component
class OrderNotificationListeners {
    private final MailClient mail;
    private final VipDeskClient vipDesk;
    private final LoyaltyService loyalty;

    OrderNotificationListeners(MailClient mail, VipDeskClient vipDesk, LoyaltyService loyalty) {
        this.mail = mail;
        this.vipDesk = vipDesk;
        this.loyalty = loyalty;
    }

    @Async("notificationExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void sendConfirmation(OrderPlaced event) {
        mail.sendOrderConfirmation(event.orderId()); // lỗi hay chậm không ảnh hưởng đơn hàng
    }

    @TransactionalEventListener(
        phase = TransactionPhase.AFTER_COMMIT,
        condition = "#event.total >= 5000000"
    )
    void notifyVipDesk(OrderPlaced event) {
        vipDesk.notify(event.orderId(), event.customerId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW) // bắt buộc mở tx mới khi ghi DB sau commit
    void addLoyaltyPoints(OrderPlaced event) {
        loyalty.addPoints(event.customerId(), event.total() / 10_000);
    }
}
```

Ba điểm kỹ thuật Senior cần nắm chắc khi chạy đoạn code trên:

- **Ghi DB trong `AFTER_COMMIT` bắt buộc phải có `Propagation.REQUIRES_NEW`**: tại pha `AFTER_COMMIT`, transaction của `placeOrder()` đã đóng rồi. Nếu chỉ gắn `@Transactional` mặc định (`REQUIRED`), Spring bám vào tài nguyên transaction cũ đã hoàn tất nên thay đổi DB của listener **sẽ không được commit**.
- **Đặt giới hạn độ bền**: toàn bộ Spring event nằm **trong bộ nhớ RAM (in-memory)**. Nếu pod crash ngay sau khi `placeOrder()` commit nhưng trước khi `sendConfirmation` hay `addLoyaltyPoints` chạy xong, sự kiện sẽ mất vĩnh viễn. Nghiệp vụ không được phép mất (như trừ kho, xuất hoá đơn thuế, thanh toán) phải gọi trực tiếp trong cùng transaction hoặc dùng **Transactional Outbox** kết hợp Kafka/RabbitMQ (xem [Design pattern trong JDK và Spring](design-patterns-in-spring)).
- **Kiểm soát exception ở `@Async`**: khi method `void` gắn `@Async` ném lỗi, lỗi không quay về caller mà đi tới `AsyncUncaughtExceptionHandler` — hãy đăng ký handler ghi log/metric cảnh báo để lỗi không chìm mất trong im lặng.

### 3.3 Kiểm thử cả bên phát lẫn bên nghe

Tách biệt hai phía khi test: bên nghe chỉ là một method Java bình thường nên viết unit test thuần (`new OrderNotificationListeners(...).sendConfirmation(event)`). Còn bên phát có thể kiểm chứng nhanh bằng `@RecordApplicationEvents` của Spring Test mà không cần kích hoạt các tác vụ gửi mail thật:

```java
@SpringBootTest
@RecordApplicationEvents
class OrderServiceEventTest {

    @Autowired
    OrderService orderService;

    @Autowired
    ApplicationEvents recordedEvents;

    @Test
    void placingOrderPublishesOrderPlacedEvent() {
        Order order = orderService.placeOrder(cartWithTotal(6_000_000));

        assertThat(recordedEvents.stream(OrderPlaced.class))
            .singleElement()
            .satisfies(e -> {
                assertThat(e.orderId()).isEqualTo(order.id());
                assertThat(e.total()).isEqualTo(6_000_000);
            });
    }
}
```

Nếu dùng điều kiện SpEL (`condition = "#event.total >= 5000000"`) hoặc `@Order`, hãy viết thêm một integration test ở đúng biên ngưỡng (4.999.999 và 5.000.000) vì SpEL và `@Order` chỉ chạy qua Spring container, unit test gọi thẳng method không bắt được lỗi sai dấu `>` vs `>=`.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Lapsed listener — rò rỉ bộ nhớ do quên huỷ đăng ký

- **Triệu chứng:** Heap tăng đều theo thời gian, Full GC chạy liên tục nhưng không thu hồi được bộ nhớ; cùng một sự kiện bị xử lý lặp đi lặp lại nhiều lần gây quá tải CPU.
- **Nguyên nhân:** Một đối tượng sống ngắn (ví dụ phiên WebSocket/SSE, màn hình dashboard mở theo request) đăng ký vào một subject sống suốt vòng đời ứng dụng (singleton bean, field `static`) mà quên `unsubscribe()`. Vì subject giữ **tham chiếu mạnh (strong reference)** từ GC root, GC không bao giờ thu hồi được listener chết cùng mọi dữ liệu nó giữ theo.

```flow
title: Lapsed listener: subject sống lâu giữ chặt object đáng lẽ phải bị GC
actors: Phiên dashboard, OrderEvents (singleton), GC
Phiên dashboard -> OrderEvents (singleton): subscribe(liveDashboard) | Mỗi lần người dùng mở màn hình lại đăng ký 1 listener.
note Phiên dashboard: người dùng đóng tab, code quên gọi unsubscribe
GC -> OrderEvents (singleton): liveDashboard còn được tham chiếu không?
OrderEvents (singleton) --> GC: còn, nằm trong List listeners | Tham chiếu mạnh từ singleton (GC root).
note: Sau 10.000 phiên, 10.000 object chết vẫn nằm trong heap và vẫn chạy mỗi khi có đơn mới
```

- **Cách phát hiện:** Gắn gauge metric đếm `listeners.size()` thấy chỉ tăng không giảm; hoặc chụp heap dump phân tích bằng Eclipse MAT (Path to GC Roots) thấy `CopyOnWriteArrayList` của subject giữ hàng nghìn listener cũ.
- **Cách sửa:** Gắn việc đăng ký với vòng đời object (`close()`, `@PreDestroy`, callback đóng kết nối WebSocket); cho `subscribe()` trả về `AutoCloseable`; trong Spring, để listener là singleton `@Component` do container quản lý thay vì tạo mới mỗi request. Tránh lạm dụng `WeakReference` làm giải pháp mặc định vì listener có thể bị GC quét mất bất cứ lúc nào khó đoán.

### 4.2 Tin rằng Observer / `@EventListener` mặc định chạy bất đồng bộ

- **Triệu chứng:** API đặt hàng đột ngột tăng latency từ 80 ms lên 5 giây hoặc trả lỗi 500 rollback đơn hàng khi nhà cung cấp email chập chờn.
- **Nguyên nhân:** Mặc định cả Observer thuần Java lẫn `@EventListener` của Spring đều chạy **đồng bộ trên cùng thread và cùng transaction** của bên phát.
- **Cách phát hiện:** Xem distributed trace của request `POST /orders` thấy span gửi mail/HTTP nằm nối tiếp bên trong luồng chính; hoặc kiểm tra stack trace rollback thấy xuất phát từ một `@EventListener`.
- **Cách sửa:** Chuyển tác vụ phụ sang `@TransactionalEventListener(phase = AFTER_COMMIT)` kết hợp `@Async` trên thread pool riêng có cấu hình `AsyncUncaughtExceptionHandler` (hoặc Outbox nếu không được mất).

### 4.3 Phụ thuộc thứ tự ngầm và vòng lặp sự kiện (Re-entrancy)

- **Triệu chứng:** Listener gửi email lúc hiển thị đúng điểm thưởng mới, lúc lại hiện số điểm cũ sau một lần thêm bean mới; hoặc ứng dụng nổ `StackOverflowError` vì sự kiện A kích hoạt B rồi B lại phát ngược về A.
- **Nguyên nhân:** Hai listener âm thầm phụ thuộc nhau mà không khai báo `@Order`, hoặc listener phát lại sự kiện tạo thành chu trình kín.
- **Cách phát hiện:** Chạy test với thứ tự load bean khác nhau bị fail ngẫu nhiên; log/trace xuất hiện chuỗi event gọi lồng nhau sâu bất thường.
- **Cách sửa:** Thiết kế listener độc lập hoàn toàn với nhau (cần dữ liệu gì tự đọc hoặc nhận trong cùng payload); nếu bắt buộc có thứ tự hãy gom chung một luồng gọi trực tiếp hoặc khai báo `@Order` kèm integration test khẳng định thứ tự. Thiết kế đồ thị sự kiện một chiều (DAG), không để miền "dưới" phát ngược lại sự kiện của miền "trên".

### 4.4 Giấu tác vụ bắt buộc thành công sau sự kiện

- **Triệu chứng:** Đơn hàng báo đặt thành công nhưng kho không bị trừ hàng, gây bán vượt tồn kho (oversell).
- **Nguyên nhân:** Đưa nghiệp vụ lõi (trừ tồn kho) vào `@EventListener` hoặc listener bất đồng bộ có bắt lỗi, nên khi trừ kho lỗi, đơn hàng vẫn đi qua.
- **Cách phát hiện:** Rà danh sách `@EventListener` trong dự án xem có listener nào mang tính điều kiện tiên quyết của nghiệp vụ chính hay không.
- **Cách sửa:** Mọi bước bắt buộc phải thành công cùng giao dịch chính đều gọi trực tiếp rõ ràng trong service điều phối; chỉ tách ra Observer cho các **side-effect** độc lập.

:::pitfall Quên rằng `@TransactionalEventListener` không chạy khi không có transaction
Mặc định `fallbackExecution = false`: nếu ai đó gọi `publishEvent()` ở một method **không có `@Transactional`** (hoặc tự gọi `this.method()` bỏ qua proxy Spring), mọi `@TransactionalEventListener` sẽ **im lặng không chạy** mà không báo bất kỳ lỗi nào.
:::

## 5. Trade-off và khi nào không dùng

Observer giải phóng bên phát khỏi danh sách phụ thuộc dài dằng dặc, nhưng cái giá phải trả là **độ khó lần theo luồng code (indirection)**: nhìn vào `publishEvent(new OrderPlaced(...))`, bạn không thấy ngay ai đang nghe và thứ tự chạy ra sao cho đến khi tìm kiếm toàn dự án.

| Tiêu chí | Gọi trực tiếp | Observer trong process (Spring Event) | Outbox + Message Broker (Kafka) |
|---|---|---|---|
| Mức ghép nối | Chặt (biết từng service) | Lỏng trong cùng một service | Lỏng giữa nhiều microservice |
| Thực thi mặc định | Đồng bộ, cùng transaction | Đồng bộ, cùng transaction (tự bật `@Async`) | Bất đồng bộ |
| Độ bền khi crash | An toàn theo DB transaction | **Mất sự kiện** khi pod tắt giữa chừng | Lưu bền, retry tự động |
| Dễ đọc và debug | Rất dễ (`Ctrl+Click` là thấy) | Trung bình (phải tìm mọi listener) | Khó, cần distributed tracing |
| Hợp khi | Việc bắt buộc, hoặc chỉ 1–2 bên ổn định | Nhiều tác vụ phụ cục bộ, chấp nhận mất | Liên service hoặc không được phép mất |

**Khi nào KHÔNG dùng Observer:**

- Tác vụ bắt buộc phải thành công cùng nghiệp vụ chính (ví dụ trừ tồn kho, giữ hạn mức ví): gọi trực tiếp để luồng và transaction hiện rõ trên mặt code.
- Chỉ có duy nhất một bên nhận và không có dấu hiệu mở rộng thêm team/listener nào: phát sự kiện chỉ làm đứt mạch đọc code mà không mang lại giá trị tách rời.
- Tác vụ phụ quan trọng tuyệt đối không được mất khi ứng dụng restart (gửi yêu cầu xuất hoá đơn điện tử, ghi sổ cái): chuyển sang Outbox + message broker thay vì in-memory Observer.

Cây quyết định nhanh khi thiết kế tác vụ phụ:

```text
Tác vụ phụ có bắt buộc thành công cùng giao dịch chính?
  |-- Có                                    -> Gọi trực tiếp
  +-- Không
       |-- Cần bền / đi sang service khác?  -> Outbox + Broker
       |-- Chỉ 1 bên nhận, ổn định lâu dài? -> Gọi trực tiếp
       +-- Nhiều tác vụ phụ trong service?  -> Spring ApplicationEvent
            |-- Chậm / gọi mạng?            -> AFTER_COMMIT + @Async
            +-- Ghi DB sau commit?          -> + REQUIRES_NEW
```

## 6. Checklist khi Review PR

- **Có nghiệp vụ bắt buộc nào đang bị nhét vào `@EventListener` không?** Các bước như trừ tồn kho hay khoá số dư phải nằm trong luồng chính, không giấu sau event.
- **Listener gọi mạng/IO (mail, HTTP, SMS) đã tách khỏi transaction chính chưa?** Kiểm tra đã dùng `@TransactionalEventListener(phase = AFTER_COMMIT)` và `@Async` với executor riêng chưa để tránh giữ connection DB lâu hoặc rollback oan.
- **Listener `AFTER_COMMIT` có thao tác ghi DB không?** Nếu có, kiểm tra đã khai báo `@Transactional(propagation = Propagation.REQUIRES_NEW)` chưa (nếu thiếu, DB sẽ không commit).
- **Nếu tự viết Subject thuần Java, đã có cơ chế huỷ đăng ký và cô lập lỗi chưa?** Đảm bảo không có object sống ngắn nào đăng ký vào singleton mà thiếu `unsubscribe()`/`AutoCloseable`, và có `try/catch` từng listener.
- **Event payload có bất biến (`record`) và không mang theo JPA Entity sống không?** Tuyệt đối không đẩy Hibernate entity đang gắn session qua `@Async` listener vì sẽ nổ `LazyInitializationException`.

## 7. Góc phỏng vấn

:::interview "Observer pattern hoạt động thế nào (subject, observer, push và pull)? Cho ví dụ trong Java/Spring."
**Trả lời mẫu:** **Subject** (publisher) giữ danh sách các **observer** (listener) đã đăng ký qua interface chung; khi trạng thái thay đổi, subject duyệt danh sách và gọi từng observer mà không cần biết chi tiết cài đặt của họ — nhờ đó thêm tác vụ phụ mới không phải sửa bên phát.

- **Push vs Pull:** Push nhét sẵn dữ liệu cần thiết vào event (`record OrderPlaced(orderId, customerId, total)`), listener đỡ phải query lại nhưng nhận snapshot tại thời điểm phát; Pull chỉ gửi `orderId`, listener tự đọc dữ liệu mới nhất nhưng tốn thêm truy vấn.
- **Trong Java/Spring:** `java.util.Observer` đã deprecated từ Java 9; thực tế dùng listener tự định nghĩa (dùng `CopyOnWriteArrayList`, bắt lỗi từng listener) hoặc `ApplicationEventPublisher` + `@EventListener` của Spring. Mặc định dạng cơ bản chạy **đồng bộ cùng thread**.

**Follow-up hay gặp:**
- *"Event của Spring chạy đồng bộ hay bất đồng bộ? Làm sao tách transaction cho email listener?"* → Mặc định `SimpleApplicationEventMulticaster` chạy đồng bộ cùng thread và cùng transaction nên listener lỗi có thể rollback luồng chính. Để tách, dùng `@TransactionalEventListener(phase = AFTER_COMMIT)` kết hợp `@Async("customExecutor")` (và `Propagation.REQUIRES_NEW` nếu listener cần ghi DB).
- *"Observer trong process khác publish/subscribe qua Kafka ở điểm nào?"* → Spring Event nằm trong RAM của 1 JVM, đơn giản không tốn hạ tầng nhưng mất sự kiện nếu pod crash; Kafka/Outbox lưu bền xuống đĩa, có retry, consumer group và xuyên biên giới microservice nhưng đổi lại phức tạp về eventual consistency và idempotency.

**Bị trừ điểm:** Khẳng định Observer hoặc `@EventListener` mặc định chạy bất đồng bộ; để exception của một observer làm chết toàn bộ các observer còn lại; hoặc đưa ví dụ `java.util.Observer` mà không biết nó đã deprecated từ Java 9.
:::

:::interview "Lapsed listener là gì? Vì sao Observer có thể gây rò rỉ bộ nhớ và cách phòng tránh?"
**Trả lời mẫu:** **Lapsed listener** xảy ra vì subject luôn giữ **tham chiếu mạnh** tới mọi observer trong danh sách đăng ký. Khi một object sống ngắn (như phiên dashboard hay handler theo request) đăng ký vào một subject sống lâu (singleton bean, field `static`) mà quên `unsubscribe()`, nó vẫn nối tới GC root nên Garbage Collector không thể thu hồi được, đồng thời vẫn tiếp tục chạy mỗi khi có sự kiện mới — gây tăng heap liên tục và xử lý trùng lặp.

**Cách phòng tránh:** Gắn huỷ đăng ký với vòng đời object (`close()`, `@PreDestroy`), thiết kế `subscribe()` trả về handle `AutoCloseable`, và trong Spring để listener là singleton bean do container quản lý thay vì tạo mới theo request.

**Follow-up hay gặp:**
- *"Dùng `WeakReference` cho danh sách listener có giải quyết triệt để được không?"* → Không nên mặc định dùng: object không còn biến nào khác giữ có thể bị GC quét mất bất cứ lúc nào ngay cả khi bạn vẫn muốn nó lắng nghe (đặc biệt với lambda/anonymous class), làm hành vi cực kỳ khó đoán.
- *"Làm sao phát hiện nguyên nhân rò rỉ listener trên production?"* → Gắn gauge metric theo dõi kích thước danh sách listener, và chụp heap dump mở bằng Eclipse MAT xem dominator tree / *Path to GC Roots* — sẽ thấy collection của subject giữ hàng nghìn instance lẽ ra đã chết.

**Bị trừ điểm:** Nói "Java có GC tự dọn nên không thể rò rỉ bộ nhớ"; hoặc khuyên tạo listener mới mỗi request rồi đăng ký thẳng vào singleton bean.
:::

## Key takeaways

- Observer đảo chiều phụ thuộc: bên phát chỉ phát event bất biến, còn bên nghe tự đăng ký — thêm tác vụ phụ mới không phải sửa luồng chính.
- Observer thuần Java và `@EventListener` Spring mặc định chạy đồng bộ cùng thread/transaction; hãy tách bằng `@TransactionalEventListener` + `@Async`.
- Luôn cô lập lỗi từng listener, truyền `record` bất biến thay vì JPA entity, và nhớ `REQUIRES_NEW` khi listener `AFTER_COMMIT` có ghi DB.
- Quên huỷ đăng ký listener sống ngắn khỏi subject sống lâu gây rò rỉ bộ nhớ (lapsed listener); dùng `AutoCloseable` hoặc quản lý bằng bean Spring.
- Việc phụ bắt buộc thành công cùng việc chính thì gọi trực tiếp; việc không được mất khi crash thì dùng Outbox + broker thay cho in-memory event.
