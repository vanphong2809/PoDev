---
id: art-observer-pattern
slug: observer-pattern
title: "Observer pattern: báo cho nhiều bên mà không cần biết họ là ai"
summary: "Observer tách bên phát sự kiện khỏi bên nhận: subject, observer, push và pull, vì sao bản đơn giản chạy đồng bộ và lỗi lan ngược, cô lập lỗi từng listener, rò rỉ bộ nhớ do quên huỷ đăng ký, và Observer trong Spring."
topic: design-pattern
subtopic: "Behavioral"
level: basic
readTimeMin: 16
tags: [observer, behavioral, listener, event, publish-subscribe, memory-leak]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-12, q-design-pattern-34]
relatedArticles: [design-patterns-introduction, strategy-pattern, mediator-pattern, design-patterns-in-spring]
---

Sau khi một đơn hàng được đặt, có năm việc khác cần xảy ra: gửi email, cộng điểm, báo kho, ghi kiểm toán, cập nhật thống kê. Nếu `placeOrder()` gọi trực tiếp cả năm, mỗi việc mới là một lần sửa luồng đặt hàng, và một việc phụ chậm làm chậm cả luồng chính. Observer là pattern để bên phát chỉ cần nói "chuyện này đã xảy ra", còn ai quan tâm thì tự đăng ký nghe. Phỏng vấn hay hỏi cơ chế push/pull và bẫy "Observer có chạy bất đồng bộ không"; câu trả lời đúng là: mặc định **không**.

## 1. Tổng quan: Observer là gì và tại sao cần

Mục này trả lời: vì sao gọi trực tiếp mọi việc phụ là vấn đề, và Observer tách chúng ra thế nào.

### 1.1 Vấn đề cần giải quyết

`OrderService.placeOrder()` của **ShopNow** sau một năm có đuôi dài: `emailService.sendConfirmation()`, `loyaltyService.addPoints()`, `warehouseClient.notify()`, `auditLog.write()`. Đội CRM muốn thêm gửi SMS: phải sửa `OrderService`, thêm phụ thuộc thứ năm vào constructor, và chờ đội sở hữu luồng đặt hàng review. `OrderService` giờ phụ thuộc vào năm module mà về nghiệp vụ nó không cần biết.

### 1.2 Observer là gì

**Observer** là pattern trong đó một object (**subject**) giữ danh sách các object quan tâm (**observer**, hay **listener**) và báo cho tất cả khi có sự kiện. Subject chỉ biết interface của observer, không biết có bao nhiêu observer hay họ làm gì.

Hình dung kênh video bạn đăng ký: mỗi khi có video mới, mọi người đăng ký đều được báo. Kênh không cần biết ai đang theo dõi; bạn tự đăng ký và tự huỷ. Phép so sánh dừng ở chỗ: ở dạng đơn giản nhất trong code, subject **tự tay gọi từng người** một và chờ từng người xử lý xong, chứ không gửi rồi đi tiếp.

```text
 OrderService --publish(OrderPlaced)--> OrderEvents (subject)
                                          |-> EmailListener
                                          |-> LoyaltyListener
                                          |-> WarehouseListener
 OrderService không biết danh sách bên phải dài bao nhiêu.
```

### 1.3 Dùng để làm gì

- Các việc phụ sau một sự kiện nghiệp vụ: thông báo, điểm thưởng, kiểm toán, thống kê.
- Cập nhật nhiều nơi khi một giá trị thay đổi: cache, bảng tổng hợp.
- Trong Java: listener của Swing, `PropertyChangeListener`; trong Spring: `ApplicationEventPublisher` và `@EventListener`. (`java.util.Observer` đã bị deprecated từ Java 9.)

### 1.4 Vì sao chọn Observer (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Gọi trực tiếp | Luồng rõ, lỗi lộ ngay | Bên phát phụ thuộc mọi bên nhận | Ít việc phụ, ổn định, bắt buộc thành công |
| **Observer** | Bên phát không biết bên nhận; thêm bớt dễ | Luồng khó lần theo; mặc định đồng bộ | Nhiều việc phụ độc lập, hay thay đổi |
| Message broker (Kafka) | Bền, bất đồng bộ, giữa các service | Hạ tầng, nhất quán phức tạp | Giao tiếp giữa service, không được mất |

**Khi nào không nên dùng:**

- Việc phụ **bắt buộc thành công cùng** việc chính (trừ tồn kho khi đặt hàng): gọi trực tiếp để thấy rõ luồng và lỗi.
- Chỉ có một bên nhận và sẽ không có thêm: sự kiện chỉ làm luồng khó đọc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Strategy pattern](strategy-pattern) (Observer cũng dựa trên composition qua interface).

- **Mục 2**: thuật ngữ (subject, observer, push/pull...).
- **Mục 3**: luồng phát sự kiện, điều gì xảy ra khi một listener lỗi (có sơ đồ động).
- **Mục 4**: cài Observer cho ShopNow, rồi bản Spring.
- **Mục 5**: bẫy, gồm rò rỉ bộ nhớ do quên huỷ đăng ký (có sơ đồ động).
- **Mục 6–7**: so sánh và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Subject / Publisher** | Object phát sự kiện, giữ danh sách observer | `OrderEvents` |
| **Observer / Listener** | Object đăng ký nhận sự kiện | `LoyaltyListener` |
| **Event** | Object mô tả điều đã xảy ra | `OrderPlaced(orderId, customerId, total)` |
| **Subscribe / Unsubscribe** | Đăng ký và huỷ đăng ký | `events.subscribe(listener)` |
| **Push model** | Sự kiện mang sẵn dữ liệu cần thiết | Gửi kèm `total` |
| **Pull model** | Sự kiện chỉ báo "có thay đổi", observer tự hỏi lại | Listener gọi `orderRepo.findById()` |
| **Lapsed listener** | Listener không còn dùng nhưng chưa huỷ đăng ký, gây rò rỉ bộ nhớ | Màn hình đã đóng vẫn nhận sự kiện |

**Mô hình tư duy:** Observer đảo chiều phụ thuộc. Thay vì `OrderService` biết `LoyaltyService`, giờ `LoyaltyListener` biết sự kiện `OrderPlaced`. Bên phát ổn định, bên nhận thay đổi tự do.

## 3. Cơ chế hoạt động

Mục này theo dõi một lần phát sự kiện, rồi xem điều gì xảy ra khi có listener lỗi.

### 3.1 Phát sự kiện: tuần tự, cùng thread

```flow
title: Observer: OrderService không biết ai đang nghe
actors: OrderService, OrderEvents, EmailListener, LoyaltyListener
OrderService -> OrderEvents: publish(OrderPlaced) | Đặt hàng xong, OrderService chỉ phát một sự kiện.
OrderEvents -> EmailListener: onOrderPlaced(e) | Subject gọi listener thứ nhất, cùng thread với OrderService.
EmailListener --> OrderEvents: xong | Listener này chậm bao lâu thì OrderService phải chờ bấy lâu.
OrderEvents -> LoyaltyListener: onOrderPlaced(e) | Sau đó mới tới listener thứ hai.
LoyaltyListener --> OrderEvents: xong
OrderEvents --> OrderService: publish() trả về | Mọi listener chạy xong thì OrderService mới chạy tiếp.
```

Hai hệ quả quan trọng của dạng đơn giản: tổng thời gian của `publish()` bằng **tổng** thời gian các listener, và listener chạy **trong cùng thread** (cùng transaction nếu có).

### 3.2 Một listener lỗi

Nếu subject không bắt lỗi, exception của một listener bay ngược lên bên phát, và các listener phía sau không được gọi. Bản cài đặt tốt bắt lỗi từng listener:

```flow
title: Cô lập lỗi: một listener lỗi không chặn các listener khác
actors: OrderService, OrderEvents, EmailListener, LoyaltyListener
OrderService -> OrderEvents: publish(OrderPlaced)
OrderEvents -> EmailListener: onOrderPlaced(e)
EmailListener -x OrderEvents: MailException | Server email lỗi.
OrderEvents -> OrderEvents: bắt lỗi, ghi log và metric | Không để lỗi bay lên OrderService.
OrderEvents -> LoyaltyListener: onOrderPlaced(e) | Listener phía sau vẫn được gọi.
LoyaltyListener --> OrderEvents: xong
OrderEvents --> OrderService: publish() trả về bình thường | Đơn hàng không bị ảnh hưởng vì email lỗi.
```

### 3.3 Push và pull

- **Push**: `OrderPlaced(orderId, customerId, total)` mang sẵn dữ liệu. Listener không phải truy vấn lại; đổi lại, sự kiện có thể chở thừa dữ liệu, và dữ liệu là bản chụp tại thời điểm phát.
- **Pull**: chỉ gửi `orderId`; listener tự đọc thứ nó cần. Linh hoạt hơn, nhưng mỗi listener một truy vấn, và dữ liệu đọc được có thể đã thay đổi so với lúc phát.

Thực tế hay dùng push với những trường ổn định và nhỏ, kèm id để listener nào cần thêm thì tự đọc.

### 3.4 Spring phát sự kiện thế nào

`ApplicationEventPublisher.publishEvent(event)` chuyển sự kiện cho bộ phát của container (`SimpleApplicationEventMulticaster`). Các bước (rút gọn):

1. **Tìm listener theo kiểu sự kiện.** Lúc khởi động, Spring ghi nhận mọi method `@EventListener` và kiểu tham số của chúng. Khi phát, nó lọc ra listener có kiểu tham số gán được cho kiểu sự kiện (listener nhận `Object` hay một interface chung nhận được nhiều loại), kể cả theo tham số generic. Kết quả lọc được cache theo kiểu sự kiện.
2. **Sắp thứ tự** theo `@Order` trên method listener; không khai báo thì thứ tự không được đảm bảo.
3. **Đánh giá điều kiện** nếu có: `@EventListener(condition = "#event.total >= 5000000")` (biểu thức SpEL trên chính sự kiện).
4. **Gọi lần lượt** từng listener trên thread đang phát. Giá trị trả về của listener (nếu khác `null`, `void`) được **phát tiếp** như một sự kiện mới, cho phép nối chuỗi sự kiện.

Khác biệt quan trọng so với bản tự viết ở mục 4.1: mặc định Spring **không** cô lập lỗi. Exception của một listener bay thẳng lên `publishEvent`, các listener phía sau **không** được gọi, và nếu đang trong transaction, transaction bị rollback. Muốn hành vi như sơ đồ 3.2, cấu hình `ErrorHandler` cho multicaster, hoặc bắt lỗi trong chính listener không quan trọng.

### 3.5 Ba vấn đề kinh điển của Observer

1. **Listener bị bỏ quên (lapsed listener).** Subject giữ tham chiếu mạnh tới mọi listener đã đăng ký. Một object đăng ký vào subject sống lâu (singleton, field `static`) mà quên huỷ đăng ký thì không bao giờ được GC thu hồi, kéo theo mọi thứ nó tham chiếu. Đây là một nguồn rò rỉ bộ nhớ phổ biến (bài GC cơ bản). Trong Spring, listener là bean có vòng đời theo container nên ít gặp; với bản tự viết, luôn có `unsubscribe` và gọi nó khi object kết thúc.
2. **Phát lại trong lúc đang phát (re-entrancy).** Listener của `OrderPlaced` cập nhật điểm thưởng và phát `PointsChanged`; listener của `PointsChanged` lại cập nhật đơn và phát `OrderPlaced`... tạo vòng lặp vô hạn hoặc thứ tự xử lý khó đoán. Thiết kế sự kiện theo một chiều (từ miền nghiệp vụ "trên" xuống "dưới"), và tránh listener phát lại chính loại sự kiện nó nghe.
3. **Phụ thuộc vào thứ tự ngầm.** Listener gửi email đọc số điểm thưởng mới, giả định listener điểm thưởng đã chạy trước. Không khai báo `@Order`, giả định này đúng hôm nay và sai sau một lần refactor. Listener nên độc lập với nhau; khi thật sự cần thứ tự, khai báo nó tường minh, hoặc gộp hai việc thành một listener.

## 4. Sử dụng trong thực tế

### 4.1 Observer thuần Java

Để ý `OrderEvents` chỉ biết interface `OrderPlacedListener`, và khối `try/catch` quanh từng listener.

```java
public record OrderPlaced(long orderId, long customerId, long total) {}

public interface OrderPlacedListener { void onOrderPlaced(OrderPlaced event); }

public class OrderEvents {
    private final List<OrderPlacedListener> listeners = new CopyOnWriteArrayList<>();

    public void subscribe(OrderPlacedListener l) { listeners.add(l); }
    public void unsubscribe(OrderPlacedListener l) { listeners.remove(l); }

    public void publish(OrderPlaced event) {
        for (OrderPlacedListener l : listeners) {
            try {
                l.onOrderPlaced(event);
            } catch (RuntimeException ex) {
                log.warn("Listener {} lỗi với đơn {}", l, event.orderId(), ex);
            }
        }
    }
}
```

`CopyOnWriteArrayList` cho phép đăng ký thêm listener trong lúc đang phát mà không gặp `ConcurrentModificationException`; đổi lại mỗi lần đăng ký là một lần sao chép mảng, hợp với danh sách ít thay đổi.

### 4.2 Observer trong Spring

Trong Spring không cần tự viết `OrderEvents`: container là subject, bean có `@EventListener` là observer.

```java
@Service
public class OrderService {
    private final ApplicationEventPublisher events;
    public OrderService(ApplicationEventPublisher events) { this.events = events; }

    @Transactional
    public Order placeOrder(Cart cart) {
        Order order = orderRepository.save(Order.from(cart));
        events.publishEvent(new OrderPlaced(order.id(), order.customerId(), order.total()));
        return order;
    }
}

@Component
class LoyaltyListener {
    @EventListener
    void on(OrderPlaced e) { loyalty.addPoints(e.customerId(), e.total() / 10_000); }
}
```

Mặc định Spring cũng gọi listener **đồng bộ, cùng thread, cùng transaction** như sơ đồ 3.1. Cách chạy sau commit, bất đồng bộ, và khi nào cần outbox được phân tích ở bài [Design pattern trong JDK và Spring](design-patterns-in-spring).

### 4.3 Listener có điều kiện và thứ tự

Đơn từ 5 triệu đồng cần thông báo cho bộ phận chăm sóc khách VIP, và việc ghi nhận điểm thưởng phải chạy trước email (email hiển thị số điểm mới):

```java
@Component
class VipOrderListener {
    @EventListener(condition = "#event.total >= 5000000")     // chỉ đơn từ 5 triệu
    void notifyVipTeam(OrderPlaced event) {
        vipDesk.notify(event.orderId(), event.customerId());
    }
}

@Component
class LoyaltyListener {
    @EventListener
    @Order(1)                                                  // chạy trước
    void addPoints(OrderPlaced e) { loyalty.addPoints(e.customerId(), e.total() / 10_000); }
}

@Component
class EmailListener {
    @EventListener
    @Order(2)                                                  // chạy sau khi đã cộng điểm
    void sendConfirmation(OrderPlaced e) { email.sendOrderConfirmation(e.orderId()); }
}
```

Các điểm quyết định:

1. **Điều kiện đặt ở annotation** giữ listener gọn và cho thấy ngay khi đọc lúc nào nó chạy; điều kiện phức tạp hơn một so sánh nên chuyển vào code của listener để test được dễ dàng.
2. **`@Order` là phụ thuộc tường minh** giữa hai listener (mục 3.5, vấn đề 3). Nếu có thể, tốt hơn là email tự đọc điểm từ dịch vụ điểm thưởng thay vì dựa vào thứ tự.
3. Cả ba listener vẫn chạy **đồng bộ trong transaction** của `placeOrder`: email lỗi làm đơn bị rollback (mục 3.4). Chuyển email sang `@TransactionalEventListener(phase = AFTER_COMMIT)` (bài `@Transactional`, mục synchronization) để nó chỉ chạy khi đơn đã thật sự được ghi.

### 4.4 Test bên phát và bên nghe

Hai phía của Observer được test riêng. Bên phát: khẳng định đúng sự kiện được phát, không cần listener thật. Spring có sẵn công cụ ghi lại sự kiện trong test:

```java
@SpringBootTest
@RecordApplicationEvents                                       // ghi lại mọi sự kiện phát trong test
class OrderServiceEventTest {

    @Autowired OrderService orderService;
    @Autowired ApplicationEvents events;

    @Test
    void placingOrderPublishesOrderPlaced() {
        Order order = orderService.placeOrder(cartWithTotal(6_000_000));

        assertThat(events.stream(OrderPlaced.class))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.orderId()).isEqualTo(order.id());
                    assertThat(e.total()).isEqualTo(6_000_000);
                });
    }
}
```

Bên nghe: listener chỉ là một method, test như unit test bình thường bằng cách gọi thẳng `new LoyaltyListener(loyaltyMock).addPoints(event)`. Riêng điều kiện SpEL và thứ tự `@Order` chỉ có tác dụng qua container, nên thêm một test tích hợp nhỏ phát `OrderPlaced` với tổng 4.999.999 và 5.000.000 đồng, khẳng định `vipDesk` chỉ được gọi ở trường hợp thứ hai. Test ở biên ngưỡng bắt được lỗi dấu `>` và `>=` trong biểu thức điều kiện.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tin rằng Observer chạy bất đồng bộ

- **Triệu chứng:** API đặt hàng chậm hoặc lỗi 500 vì server email có vấn đề.
- **Nguyên nhân:** listener chạy đồng bộ, cùng thread với bên phát.
- **Cách phát hiện:** trace của request đặt hàng có span của listener.
- **Cách sửa:** bắt lỗi từng listener; việc chậm chạy bất đồng bộ; việc không được mất dùng cơ chế bền vững (outbox).

### 5.2 Lapsed listener: quên huỷ đăng ký

- **Triệu chứng:** bộ nhớ heap tăng dần theo thời gian; cùng một sự kiện được xử lý nhiều lần.
- **Nguyên nhân:** object sống ngắn đăng ký vào subject sống lâu mà không huỷ. Subject giữ tham chiếu nên GC không thu hồi được object đó.

```flow
title: Lapsed listener: subject giữ object đáng lẽ đã được thu hồi
actors: Mỗi phiên báo cáo, OrderEvents (sống suốt app), GC
Mỗi phiên báo cáo -> OrderEvents (sống suốt app): subscribe(liveDashboard) | Mỗi lần mở dashboard, một listener mới đăng ký.
note Mỗi phiên báo cáo: phiên kết thúc, không gọi unsubscribe
GC -> OrderEvents (sống suốt app): liveDashboard còn được tham chiếu? | GC chỉ thu hồi object không còn ai giữ.
OrderEvents (sống suốt app) --> GC: còn, nằm trong danh sách listeners | Danh sách listener là một GC root gián tiếp.
note: Sau 10.000 phiên: 10.000 dashboard chết vẫn nằm trong heap và vẫn nhận sự kiện
```

- **Cách phát hiện:** heap dump cho thấy danh sách listener rất dài; metric số listener tăng không ngừng.
- **Cách sửa:** gắn đăng ký với vòng đời object (huỷ trong `close()`/`@PreDestroy`); trả về một handle `AutoCloseable` từ `subscribe()`; trong Spring, để listener là bean do container quản lý.

### 5.3 Phụ thuộc thứ tự giữa các listener

- **Triệu chứng:** listener thống kê đọc điểm thưởng chưa được cộng.
- **Nguyên nhân:** listener này ngầm cần listener kia chạy trước; thứ tự không được bảo đảm.
- **Cách sửa:** listener phải độc lập; nếu thật sự cần thứ tự, gọi trực tiếp theo thứ tự hoặc dùng `@Order` có test khẳng định.

:::pitfall Giấu việc bắt buộc sau một sự kiện
Trừ tồn kho mà nằm trong listener thì khi listener lỗi và bị bắt lỗi như mục 4.1, đơn hàng vẫn thành công còn tồn kho không bị trừ. Việc phải thành công cùng việc chính thì gọi trực tiếp trong luồng chính.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Gọi trực tiếp | Observer trong process | Message broker |
|---|---|---|---|
| Ghép nối | Chặt | Lỏng trong một process | Lỏng giữa các service |
| Mặc định | Đồng bộ | Đồng bộ | Bất đồng bộ |
| Độ bền | Theo transaction | Mất khi process tắt | Lưu bền, có thử lại |
| Lần theo luồng | Dễ | Khó hơn (ai đang nghe?) | Khó, cần tracing |

```text
Việc phụ phải thành công cùng việc chính?              -> gọi trực tiếp
Nhiều việc phụ độc lập, chấp nhận mất khi crash?        -> Observer (sau commit, bất đồng bộ nếu chậm)
Việc phụ ở service khác, hoặc không được mất?           -> outbox + message broker
Chỉ một bên nhận, sẽ không có thêm?                     -> gọi trực tiếp
```

## 7. Góc phỏng vấn

:::interview "Observer pattern hoạt động thế nào? Push và pull khác nhau ra sao?"
Subject giữ danh sách observer đã đăng ký; khi có sự kiện, subject gọi lần lượt từng observer qua interface chung, không biết họ làm gì. Push: sự kiện mang sẵn dữ liệu, observer khỏi truy vấn lại nhưng nhận bản chụp; pull: chỉ báo có thay đổi, observer tự đọc dữ liệu mới nhất. Điểm cộng: nói dạng đơn giản chạy đồng bộ cùng thread, nên phải bắt lỗi từng observer. Bị trừ điểm: nói Observer mặc định bất đồng bộ.
:::

:::interview "Lapsed listener là gì? Vì sao Observer gây rò rỉ bộ nhớ?"
Subject giữ tham chiếu mạnh tới mọi observer. Object sống ngắn đăng ký vào subject sống lâu mà không huỷ thì không bao giờ được GC thu hồi, và vẫn nhận sự kiện. Phát hiện bằng heap dump (danh sách listener rất dài) hoặc metric số listener. Sửa: huỷ đăng ký theo vòng đời (`close()`, `@PreDestroy`), `subscribe()` trả về handle `AutoCloseable`; `WeakReference` là lựa chọn nhưng khó đoán thời điểm listener biến mất. Bị trừ điểm: nói "Java có GC nên không rò rỉ".
:::

## Key takeaways

- Observer cho bên phát chỉ biết interface của bên nhận; thêm việc phụ không sửa bên phát.
- Dạng đơn giản chạy đồng bộ, cùng thread: listener chậm làm chậm bên phát, lỗi lan ngược nếu không bắt.
- Bắt lỗi từng listener để một listener hỏng không chặn các listener khác.
- Quên huỷ đăng ký gây rò rỉ bộ nhớ; gắn đăng ký với vòng đời object.
- Việc bắt buộc thành công cùng việc chính thì gọi trực tiếp, không giấu sau sự kiện.
