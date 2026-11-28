---
id: art-spring-application-events
slug: spring-application-events
title: "Sự kiện trong Spring: ApplicationEventPublisher, @EventListener và @TransactionalEventListener"
summary: "Tách việc phụ khỏi nghiệp vụ chính bằng sự kiện: listener chạy trên thread nào, lỗi đi đâu, vì sao sự kiện mất khi không có transaction, dùng AFTER_COMMIT, @Async và khi nào cần outbox."
topic: spring
subtopic: "Core"
level: basic
readTimeMin: 30
tags: [application-event, event-listener, transactional-event-listener, async, decoupling]
updatedAt: 2026-11-28
relatedQuestions: [q-spring-57, q-spring-58]
relatedArticles: [spring-transactional, spring-ioc-di]
---

Đặt một đơn hàng ở ShopNow kéo theo cả chục việc: gửi email xác nhận, cộng điểm thành viên, ghi audit, báo cho kho, cập nhật thống kê. Nếu `OrderService` tự gọi tất cả, nó phụ thuộc vào mọi module và chỉ cần dịch vụ email chậm là cả luồng đặt hàng chậm theo. Sự kiện của Spring cho phép `OrderService` chỉ nói "đơn hàng đã được đặt", còn ai cần làm gì thì tự nghe. Bài này giải thích sự kiện chạy thế nào, chạy lúc nào so với transaction, và vì sao nhiều sự kiện "biến mất" mà không ai biết.

## 1. Tổng quan: sự kiện trong Spring là gì và tại sao cần

Mục này trả lời: sự kiện giải quyết vấn đề gì, Spring cung cấp cơ chế sự kiện ra sao, và khi nào nên dùng message broker thay vì sự kiện trong bộ nhớ.

### 1.1 Vấn đề cần giải quyết

Method `placeOrder` của **ShopNow** lúc đầu trông như sau (rút gọn): lưu đơn, rồi gọi `emailService.sendConfirmation`, `loyaltyService.addPoints`, `auditService.record`, `warehouseClient.notify`. Sau vài tháng có ba sự cố:

- **Dịch vụ email chậm 8 giây** trong một sự cố của nhà cung cấp. Mọi request đặt hàng chậm 8 giây theo, vì gửi mail nằm ngay trong luồng đặt hàng.
- **Service tích điểm ném exception** do một bug nhỏ. Exception làm rollback cả transaction, và khách **không đặt được hàng** chỉ vì không cộng được điểm.
- **Email "đặt hàng thành công" được gửi** cho một đơn mà ngay sau đó transaction bị rollback (lỗi trừ tồn kho ở dòng cuối). Khách nhận email nhưng không có đơn.

Thêm vào đó, mỗi lần đội marketing muốn "làm thêm một việc khi có đơn mới", phải sửa `OrderService`, một class ai cũng sợ động vào.

### 1.2 Sự kiện trong Spring là gì

**Sự kiện** (event) là một object mô tả "một việc đã xảy ra", ví dụ `OrderPlaced(orderId, customerId, totalVnd)`. Trong Spring:

- **Bên phát** (publisher) gọi `ApplicationEventPublisher.publishEvent(event)`. Nó không biết ai sẽ nhận.
- **Bên nghe** (listener) là method của bean có `@EventListener` (hoặc `@TransactionalEventListener`), nhận sự kiện theo **kiểu tham số**.
- **Spring container** đứng giữa: tìm mọi listener khớp kiểu và gọi chúng.

Đây là mẫu **observer** (publish-subscribe) **bên trong một ứng dụng**: không qua mạng, không lưu xuống đâu cả.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới loa thông báo của một cửa hàng. Quầy thu ngân đọc "đơn số 42 đã thanh toán" (publish). Kho nghe thì soạn hàng, quầy quà tặng nghe thì chuẩn bị quà, ai không liên quan thì bỏ qua. Thu ngân không cần biết có bao nhiêu bộ phận đang nghe, và thêm một bộ phận mới không cần dạy lại thu ngân.

Phép so sánh đúng ở chỗ bên phát và bên nghe không biết nhau. Nó sai ở hai điểm quan trọng mà bài này sẽ nói kỹ: mặc định, thu ngân phải **đứng chờ** từng bộ phận làm xong rồi mới phục vụ khách tiếp (listener chạy đồng bộ); và nếu loa thông báo lúc cửa hàng đang mất điện (chương trình dừng đột ngột), không ai nghe thấy và cũng không ai đọc lại (sự kiện không bền).

**Vị trí trong hệ thống.**

```text
 OrderService ──publishEvent(OrderPlaced)──▶ ApplicationEventMulticaster
                                                   │ tìm listener theo kiểu
              ┌────────────────────┬───────────────┼─────────────────────┐
              ▼                    ▼               ▼                     ▼
     @EventListener        @EventListener   @TransactionalEventListener  @Async @EventListener
     AuditListener         (đồng bộ,        (chờ transaction commit)    (thread khác)
     (cùng thread,          cùng tx)         EmailListener               StatsListener
      cùng transaction)
```

### 1.3 Dùng để làm gì

- **Tách việc phụ khỏi nghiệp vụ chính:** gửi email, cộng điểm, ghi thống kê sau khi đặt hàng.
- **Giảm phụ thuộc giữa các module:** module đơn hàng không cần biết module tích điểm tồn tại.
- **Chạy việc đúng lúc so với transaction:** chỉ gửi email khi đơn đã thực sự commit.
- **Phản ứng với vòng đời ứng dụng:** làm nóng cache khi `ApplicationReadyEvent`, dọn dẹp khi `ContextClosedEvent`.
- **Chuẩn bị cho việc tách service sau này:** sự kiện trong bộ nhớ hôm nay có thể thành message Kafka ngày mai mà listener gần như không đổi.

### 1.4 Vì sao chọn sự kiện Spring (và khi nào không)

| Cách | Ưu | Nhược | Hợp khi |
|---|---|---|---|
| Gọi trực tiếp các service | Rõ ràng, dễ lần theo, lỗi hiện ngay | Phụ thuộc chặt, việc phụ chậm/lỗi kéo theo việc chính | Việc bắt buộc phải xong cùng nghiệp vụ |
| **Sự kiện Spring** | Tách module, thêm listener không sửa bên phát, chọn được thời điểm theo transaction | Không bền (mất khi crash), khó lần theo luồng, chỉ trong một JVM | Việc phụ chấp nhận mất hiếm hoi, trong cùng ứng dụng |
| Transactional outbox + Kafka | Bền vững, giao được cho service khác, thử lại được | Thêm hạ tầng, độ trễ cao hơn, phải xử lý trùng lặp | Việc quan trọng, cần chắc chắn xảy ra, hoặc khác service |

**Khi nào không nên dùng sự kiện Spring:**

- **Việc bắt buộc phải xảy ra** (trừ tiền, gửi hoá đơn điện tử, đồng bộ kho cho đối tác): sự kiện trong bộ nhớ mất khi ứng dụng dừng giữa chừng. Dùng outbox hoặc broker (mục 4.6).
- **Bên phát cần kết quả của bên nghe** (giá sau khuyến mãi, kết quả kiểm tra gian lận): đó là lời gọi, không phải sự kiện; gọi trực tiếp qua interface.
- **Lạm dụng cho mọi thứ:** một luồng nghiệp vụ đi qua 8 sự kiện lồng nhau rất khó đọc và debug. Chỉ dùng cho phản ứng phụ, không dùng để chia nhỏ logic chính.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) (bean, container). Bài [@Transactional từ A–Z](spring-transactional) giúp hiểu sâu mục 3.3, nhưng không bắt buộc.

- **Mục 2**: thuật ngữ và mô hình tư duy "ai chạy, ở đâu, khi nào".
- **Mục 3**: Spring tìm và gọi listener thế nào, listener đồng bộ ảnh hưởng tới transaction và exception ra sao, `@TransactionalEventListener` hoãn listener tới sau commit thế nào, `@Async` đổi thread ra sao, sự kiện có sẵn của Spring Boot.
- **Mục 4**: tách các việc phụ khỏi đặt hàng của ShopNow, gửi email sau commit, ghi dữ liệu trong listener sau commit, chạy bất đồng bộ có kiểm soát, test, khi nào chuyển sang outbox.
- **Mục 5–6**: các bẫy và bảng lựa chọn.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn chọn đúng loại listener cho từng việc, biết chắc listener chạy trước hay sau commit, và không để một việc phụ làm hỏng việc chính.

## 2. Khái niệm nền và thuật ngữ

Mục này gom các thuật ngữ dùng trong bài và đưa ra mô hình tư duy về ba câu hỏi của mọi listener.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Event** | Object mô tả việc đã xảy ra; từ Spring 4.2 là object bất kỳ, không cần kế thừa `ApplicationEvent` | `record OrderPlaced(long orderId)` |
| **`ApplicationEventPublisher`** | Interface để phát sự kiện; `ApplicationContext` cài đặt nó | `publisher.publishEvent(e)` |
| **`@EventListener`** | Đánh dấu method nhận sự kiện theo kiểu tham số | `void on(OrderPlaced e)` |
| **`ApplicationEventMulticaster`** | Thành phần tìm listener và gọi chúng; mặc định `SimpleApplicationEventMulticaster` | |
| **`@TransactionalEventListener`** | Listener chỉ chạy ở một pha của transaction đang có | `phase = AFTER_COMMIT` (mặc định) |
| **Transaction phase** | `BEFORE_COMMIT`, `AFTER_COMMIT`, `AFTER_ROLLBACK`, `AFTER_COMPLETION` | |
| **`@Async`** | Chạy method trên thread khác (cần `@EnableAsync`) | Listener gửi email |
| **`fallbackExecution`** | Cho `@TransactionalEventListener` chạy ngay khi không có transaction | `fallbackExecution = true` |
| **Transactional outbox** | Lưu sự kiện vào bảng trong cùng transaction, một tiến trình khác đọc và gửi đi | Gửi Kafka chắc chắn |

**Mô hình tư duy: ba câu hỏi cho mỗi listener.**

```text
 Listener              Chạy trên thread nào?   Chạy khi nào?              Lỗi của nó đi đâu?
 ──────────────────────────────────────────────────────────────────────────────────────────
 @EventListener        thread của bên phát    ngay trong publishEvent()  ném về bên phát
                                              (trong transaction nếu có) → có thể rollback
 @TransactionalEvent-  thread của bên phát    sau khi commit (mặc định)  log lại, không ảnh
  Listener                                    không có tx: KHÔNG chạy    hưởng dữ liệu đã commit
 @Async @EventListener thread của executor    ngay (không chờ commit)    AsyncUncaughtException-
                                                                         Handler, bên phát không biết
```

Ba lỗi của ShopNow ở mục 1.1 tương ứng ba ô trong bảng: email chậm vì listener đồng bộ chạy trên thread của bên phát; lỗi tích điểm làm rollback vì exception ném về bên phát; email gửi cho đơn bị rollback vì listener chạy ngay chứ không chờ commit.

## 3. Cơ chế hoạt động

Mục này đi qua năm cơ chế: Spring đăng ký và tìm listener thế nào, listener đồng bộ chạy ra sao, `@TransactionalEventListener` hoãn listener thế nào, `@Async` đổi thread ra sao, và các sự kiện có sẵn của Spring Boot.

### 3.1 Spring đăng ký và tìm listener thế nào

Lúc khởi động, sau khi tạo các bean singleton, `EventListenerMethodProcessor` duyệt mọi bean, tìm method có `@EventListener` (và `@TransactionalEventListener`, vốn mang meta-annotation `@EventListener`). Với mỗi method, nó tạo một **adapter** đăng ký vào `ApplicationEventMulticaster`. Kiểu sự kiện mà listener nhận chính là **kiểu tham số** của method.

Khi `publishEvent(new OrderPlaced(42))` được gọi:

1. Nếu object không phải `ApplicationEvent`, Spring bọc nó trong `PayloadApplicationEvent<OrderPlaced>`.
2. Multicaster tìm mọi listener có kiểu tham số **gán được** từ kiểu sự kiện (listener nhận `Object` hoặc một interface mà `OrderPlaced` implement cũng khớp). Kết quả được cache theo kiểu sự kiện.
3. Đánh giá thuộc tính `condition` (SpEL) của từng listener, ví dụ `condition = "#event.totalVnd > 1000000"`; sai thì bỏ qua listener đó.
4. Sắp listener theo `@Order` (số nhỏ chạy trước); không có `@Order` thì thứ tự không được bảo đảm.
5. Gọi lần lượt từng listener (mục 3.2). Nếu method listener **trả về** một giá trị khác `null`, giá trị đó được phát tiếp như một sự kiện mới.
6. Sự kiện cũng được chuyển lên context cha (nếu có), ví dụ trong ứng dụng có nhiều context lồng nhau.

**Hệ quả thực tế:** sự kiện là record bất biến chứa đủ dữ liệu listener cần (id, số tiền), không phải entity JPA: listener có thể chạy sau khi persistence context đã đóng hoặc trên thread khác, và không nên sửa được dữ liệu của nhau.

### 3.2 Listener đồng bộ: cùng thread, cùng transaction, cùng số phận

Mặc định multicaster **không có executor**, nên gọi listener **trực tiếp, trên thread của bên phát**, trước khi `publishEvent` trả về. Đã chạy thử: log cho thấy `publish on main`, rồi `sync audit`, `sync loyalty on main`, và chỉ sau đó mới tới `after publish`.

Ba hệ quả trực tiếp:

1. **Bên phát chờ mọi listener đồng bộ.** Listener gửi email mất 8 giây thì `placeOrder` chậm 8 giây (lỗi thứ nhất của ShopNow).
2. **Listener chạy trong transaction của bên phát** (nếu có). Nó đọc được dữ liệu chưa commit, và mọi ghi của nó (qua JPA/JDBC) nằm trong cùng transaction.
3. **Exception của listener ném thẳng về bên phát.** Đã chạy thử: listener tích điểm ném `IllegalStateException`, exception đi ra khỏi `placeOrder`, transaction bị **rollback** (đơn không được lưu: 0 dòng). Các listener xếp sau listener lỗi **không chạy** (lỗi thứ hai của ShopNow).

Đây không phải lỗi thiết kế của Spring mà là lựa chọn có chủ đích: listener đồng bộ dùng cho việc **phải** thành công cùng nghiệp vụ chính (ví dụ ghi audit bắt buộc trong cùng transaction). Với việc phụ, bạn cần một trong hai cơ chế ở mục 3.3 và 3.4.

**Hệ quả thực tế:** chỉ dùng `@EventListener` đồng bộ khi bạn muốn listener là một phần của transaction và lỗi của nó làm hỏng cả thao tác; mọi việc khác cần hoãn hoặc chạy bất đồng bộ.

### 3.3 `@TransactionalEventListener`: chờ transaction kết thúc

`@TransactionalEventListener` không chạy ngay khi sự kiện được phát. Sơ đồ dưới đây theo một lần đặt hàng của ShopNow có listener gửi email ở pha mặc định `AFTER_COMMIT`.

```flow
title: @TransactionalEventListener chờ commit rồi mới chạy
actors: OrderService (@Transactional), Multicaster, Transaction manager, EmailListener
OrderService (@Transactional) -> OrderService (@Transactional): INSERT orders (chưa commit) | Transaction đang mở trên thread này.
OrderService (@Transactional) -> Multicaster: publishEvent(OrderPlaced 42)
Multicaster -> Transaction manager: có transaction đang chạy không? | Kiểm tra TransactionSynchronizationManager của thread hiện tại.
Transaction manager --> Multicaster: có
Multicaster -> Transaction manager: đăng ký synchronization: gọi EmailListener ở pha AFTER_COMMIT | Listener CHƯA chạy, chỉ được ghi nhớ.
Multicaster --> OrderService (@Transactional): publishEvent trả về ngay
OrderService (@Transactional) -> Transaction manager: method kết thúc không lỗi: COMMIT
Transaction manager -> EmailListener: afterCommit: on(OrderPlaced 42) | Dữ liệu đã nằm chắc trong database.
note: Nếu transaction rollback: listener AFTER_COMMIT không bao giờ chạy
note: Nếu KHÔNG có transaction lúc publish: sự kiện bị bỏ qua (trừ khi fallbackExecution = true)
```

Các bước chi tiết:

1. Khi nhận sự kiện, adapter của `@TransactionalEventListener` hỏi `TransactionSynchronizationManager` (lưu trong `ThreadLocal`) xem thread này có transaction đang hoạt động không.
2. **Có:** đăng ký một `TransactionSynchronization` gắn với sự kiện và pha đã chọn, rồi trả về. Listener chưa chạy.
3. **Không có:** nếu `fallbackExecution = true` thì chạy listener ngay; nếu không (mặc định), **bỏ qua sự kiện**, chỉ ghi log ở mức debug. Đã chạy thử: gọi `publishEvent` ngoài transaction, listener `AFTER_COMMIT` không chạy, không có cảnh báo nào.
4. Khi transaction kết thúc, transaction manager gọi các synchronization theo pha:
   - `BEFORE_COMMIT`: ngay trước commit, vẫn trong transaction; exception ở đây làm rollback.
   - `AFTER_COMMIT` (mặc định): sau khi commit thành công.
   - `AFTER_ROLLBACK`: sau khi rollback.
   - `AFTER_COMPLETION`: sau khi kết thúc, dù commit hay rollback.
5. Listener chạy **trên cùng thread** của bên phát, ngay sau commit, trước khi method `@Transactional` trả về cho bên gọi nó.

**Exception sau commit.** Exception ném từ listener `AFTER_COMMIT` không thể làm rollback (dữ liệu đã commit). Đã chạy thử trên Spring 6.2: exception được ghi log, bên phát **trả về bình thường**, dòng dữ liệu vẫn có. Nghĩa là lỗi gửi email sau commit sẽ không ai biết nếu bạn không theo dõi log hoặc tự xử lý trong listener.

**Ghi dữ liệu trong listener sau commit.** Ở pha `AFTER_COMMIT`, transaction cũ đã commit nhưng tài nguyên của nó (connection) có thể vẫn gắn với thread. Một `@Transactional` mặc định (`REQUIRED`) trên listener sẽ "tham gia" vào transaction đã kết thúc và các ghi của nó có thể **không bao giờ được commit**. Từ Spring Framework 6.1, Spring chặn hẳn cấu hình này: đã chạy thử, `@Transactional` + `@TransactionalEventListener` không ghi `REQUIRES_NEW` làm ứng dụng **không khởi động** với lỗi "@TransactionalEventListener method must not be annotated with @Transactional unless when declared as REQUIRES_NEW or NOT_SUPPORTED".

**Một chi tiết về thứ tự.** Listener `AFTER_ROLLBACK` cũng chỉ được đăng ký khi multicaster gọi tới nó. Nếu một listener đồng bộ xếp trước ném exception, multicaster dừng luôn, listener `AFTER_ROLLBACK` chưa kịp đăng ký nên cũng không chạy. Đã chạy thử: listener tích điểm lỗi làm rollback, nhưng không có dòng log nào của listener `AFTER_ROLLBACK`.

**Hệ quả thực tế:** việc phụ chỉ nên xảy ra khi nghiệp vụ chính thành công (email, thông báo) dùng `@TransactionalEventListener` (mặc định `AFTER_COMMIT`); bảo đảm bên phát luôn chạy trong transaction, hoặc ghi rõ `fallbackExecution = true`.

### 3.4 `@Async`: chạy trên thread khác

`@Async` trên method listener (cùng `@EnableAsync`) khiến Spring bọc listener bằng proxy; khi multicaster gọi, proxy giao việc cho một `TaskExecutor` và trả về ngay. Đã chạy thử: listener `@Async` chạy trên thread `task-1` (executor mặc định của Spring Boot), trong khi bên phát chạy trên `main`.

Hệ quả:

- **Bên phát không chờ**, nên email chậm không làm chậm đặt hàng.
- **Không có transaction:** thread mới không có transaction của bên phát (transaction gắn với thread). Listener đọc database thấy dữ liệu **đã commit**; nếu listener `@Async @EventListener` (không phải transactional) chạy trước khi bên phát commit, nó có thể **không thấy** đơn hàng vừa tạo.
- **Exception không về bên phát:** với method trả `void`, exception đi tới `AsyncUncaughtExceptionHandler` (mặc định chỉ ghi log).
- **Mất ngữ cảnh của thread:** MDC (requestId trong log), `SecurityContext`, tenant hiện tại nằm trong `ThreadLocal` của thread cũ. Cần `TaskDecorator` để chép sang (xem bài mô hình đồng thời trong Spring).
- **Hàng đợi của executor:** executor mặc định của Spring Boot (`spring.task.execution.*`) có pool 8 thread và hàng đợi không giới hạn. Khi listener chậm, việc dồn lại trong bộ nhớ và mất hết khi ứng dụng dừng.

Kết hợp `@Async` với `@TransactionalEventListener` là mẫu hay dùng nhất cho việc phụ: chờ commit (đúng dữ liệu), rồi chạy trên thread khác (không làm chậm bên phát).

**Hệ quả thực tế:** `@Async` giải quyết độ trễ nhưng đổi lấy việc mất transaction, mất ngữ cảnh và lỗi im lặng; luôn khai báo executor riêng có giới hạn và xử lý lỗi trong listener.

### 3.5 Các sự kiện có sẵn của Spring và Spring Boot

Container tự phát một số sự kiện trong vòng đời ứng dụng; nghe chúng bằng `@EventListener` giống sự kiện của bạn:

| Sự kiện | Khi nào | Dùng để |
|---|---|---|
| `ContextRefreshedEvent` | Context khởi tạo xong (có thể phát nhiều lần khi refresh) | Hiếm khi dùng trực tiếp trong Spring Boot |
| `ApplicationStartedEvent` (Boot) | Context đã refresh, trước khi chạy `CommandLineRunner` | |
| `ApplicationReadyEvent` (Boot) | Ứng dụng sẵn sàng nhận request | Làm nóng cache, đăng ký với hệ thống ngoài |
| `AvailabilityChangeEvent` (Boot) | Trạng thái liveness/readiness đổi | Theo dõi, phản ứng khi chuyển sang không sẵn sàng |
| `ContextClosedEvent` | Context bắt đầu đóng | Dọn dẹp, ngừng nhận việc mới |

Một số sự kiện khởi động sớm (`ApplicationStartingEvent`, `ApplicationEnvironmentPreparedEvent`) phát **trước khi** có bean, nên `@EventListener` trên bean không nghe được; chúng cần đăng ký qua `SpringApplication.addListeners` hoặc `META-INF/spring.factories`.

**Hệ quả thực tế:** việc cần chạy khi ứng dụng đã sẵn sàng (gọi hệ thống ngoài, nạp cache lớn) đặt trong listener `ApplicationReadyEvent`, không phải trong `@PostConstruct`, để không làm chậm hoặc làm hỏng quá trình khởi tạo bean.

## 4. Sử dụng trong thực tế

Mục này sửa ba sự cố của ShopNow ở mục 1.1 bằng sự kiện và đi qua các tình huống hay gặp. Code dùng Java 21, Spring Boot 3.4; các hành vi đã chạy thử.

### 4.1 Phát sự kiện từ nghiệp vụ đặt hàng

Bối cảnh: `OrderService` chỉ làm việc chính (lưu đơn, trừ kho) rồi thông báo "đơn đã đặt".

```java
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

public record OrderPlaced(long orderId, long customerId, long totalVnd, String customerEmail) {}

@Service
public class OrderService {
    private final OrderRepository orders;
    private final InventoryService inventory;
    private final ApplicationEventPublisher events;

    public OrderService(OrderRepository orders, InventoryService inventory, ApplicationEventPublisher events) {
        this.orders = orders;
        this.inventory = inventory;
        this.events = events;
    }

    @Transactional
    public long placeOrder(PlaceOrderCommand cmd) {
        inventory.reserve(cmd.lines());                    // ném lỗi nếu thiếu hàng: rollback
        Order order = orders.save(Order.create(cmd));
        events.publishEvent(new OrderPlaced(order.getId(), cmd.customerId(),
                order.getTotalVnd(), cmd.customerEmail()));
        return order.getId();
    }
}
```

Các quyết định:

- **Sự kiện là record** chứa đủ dữ liệu (id, email, tổng tiền) để listener không cần đọc lại entity, và không ai sửa được nó.
- **Tên ở thì quá khứ** (`OrderPlaced`, không phải `PlaceOrder`): sự kiện mô tả việc đã xảy ra, không ra lệnh.
- **Phát bên trong `@Transactional`**: listener transactional (mục 4.2) cần transaction đang hoạt động; phát ngoài transaction thì chúng bị bỏ qua.
- **`OrderService` không còn biết** tới email, tích điểm, thống kê.

Có thể phát sự kiện ở **bất kỳ đâu trong method**, kể cả trước `orders.save`: listener `AFTER_COMMIT` chỉ chạy sau commit nên luôn thấy dữ liệu đầy đủ. Nhưng phát sau khi có `orderId` là cách tự nhiên nhất.

### 4.2 Gửi email chỉ sau khi đơn đã commit

Bối cảnh: lỗi thứ ba, email gửi cho đơn bị rollback. Và lỗi thứ nhất, email chậm làm chậm đặt hàng.

```java
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class OrderConfirmationEmailListener {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(OrderConfirmationEmailListener.class);
    private final EmailService email;

    OrderConfirmationEmailListener(EmailService email) { this.email = email; }

    @Async("eventExecutor")                          // không làm chậm request đặt hàng
    @TransactionalEventListener                      // mặc định AFTER_COMMIT: đơn chắc chắn đã có
    public void on(OrderPlaced e) {
        try {
            email.sendOrderConfirmation(e.customerEmail(), e.orderId());
        } catch (Exception ex) {
            log.warn("Không gửi được email xác nhận cho đơn {}", e.orderId(), ex);   // không ai khác biết lỗi này
        }
    }
}
```

Thứ tự ghép hai annotation tạo ra đúng hành vi cần thiết: Spring đăng ký listener chờ commit; sau commit, lời gọi listener đi qua proxy `@Async` và được giao cho executor. Request đặt hàng trả về ngay sau commit, email gửi trên thread khác. Rollback thì listener không bao giờ chạy.

Executor riêng, có giới hạn:

```java
import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration
@EnableAsync
class AsyncConfig {
    @Bean("eventExecutor")
    ThreadPoolTaskExecutor eventExecutor() {
        ThreadPoolTaskExecutor ex = new ThreadPoolTaskExecutor();
        ex.setCorePoolSize(4);
        ex.setMaxPoolSize(8);
        ex.setQueueCapacity(1_000);                                   // không để hàng đợi vô hạn
        ex.setThreadNamePrefix("event-");
        ex.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy()); // đầy thì chạy trên thread gọi
        ex.setWaitForTasksToCompleteOnShutdown(true);                 // tắt ứng dụng: chờ việc dở
        ex.setAwaitTerminationSeconds(20);
        return ex;
    }
}
```

`CallerRunsPolicy` khi hàng đợi đầy làm listener chạy trên thread gọi (ở đây là thread request), tức là tự giảm tốc thay vì vứt bỏ email. `waitForTasksToCompleteOnShutdown` cho các email đang chờ cơ hội gửi khi rolling deploy; email còn trong hàng đợi lúc ứng dụng bị giết vẫn mất (mục 4.6).

**Cách kiểm chứng:** test với `EmailService` giả chậm 2 giây, khẳng định `placeOrder` trả về nhanh; test với `InventoryService` ném exception, khẳng định email không được gửi.

### 4.3 Tích điểm không được làm hỏng đơn hàng

Bối cảnh: lỗi thứ hai. Cộng điểm là việc phụ: lỗi thì xử lý sau, không được rollback đơn. Nhưng cộng điểm **ghi database**, nên cần transaction riêng.

```java
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class LoyaltyPointsListener {
    private final LoyaltyService loyalty;
    private final FailedEventRepository failed;

    LoyaltyPointsListener(LoyaltyService loyalty, FailedEventRepository failed) {
        this.loyalty = loyalty;
        this.failed = failed;
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)    // bắt buộc từ Spring 6.1, và đúng về ngữ nghĩa
    public void on(OrderPlaced e) {
        try {
            loyalty.addPoints(e.customerId(), e.totalVnd() / 10_000);   // 1 điểm mỗi 10.000 đồng
        } catch (RuntimeException ex) {
            failed.save(FailedEvent.of("loyalty", e, ex));               // lưu lại để job thử lại sau
        }
    }
}
```

Hai quyết định:

- **`REQUIRES_NEW`**: mở transaction mới cho việc cộng điểm. Không có nó, Spring 6.1+ từ chối khởi động (đã chạy thử); trên Spring cũ hơn, các ghi trong listener có thể không bao giờ được commit.
- **Bắt lỗi và lưu lại**: exception sau commit chỉ được log (mục 3.3); lưu vào bảng `failed_events` để một job thử lại, thay vì mất điểm của khách. Lưu ý: nếu chính `failed.save` cũng nằm trong transaction `REQUIRES_NEW` đang bị đánh dấu rollback (do `addPoints` lỗi giữa chừng trong cùng transaction), nó sẽ rollback theo; trong trường hợp đó, đưa việc lưu lỗi ra một bean khác cũng chạy `REQUIRES_NEW`.

Listener này chạy **đồng bộ** sau commit (không có `@Async`), nên request đặt hàng chờ thêm thời gian cộng điểm (vài mili giây). Đổi lại, khi request trả về, điểm đã được cộng hoặc đã được ghi nhận lỗi. Chọn đồng bộ hay `@Async` tuỳ việc đó nhanh hay chậm.

### 4.4 Audit bắt buộc trong cùng transaction

Bối cảnh: quy định nội bộ yêu cầu mọi đơn hàng có bản ghi audit, và "có đơn mà không có audit" là không chấp nhận được.

```java
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
class OrderAuditListener {
    private final AuditRepository audit;

    OrderAuditListener(AuditRepository audit) { this.audit = audit; }

    @EventListener
    @Order(1)
    public void on(OrderPlaced e) {
        audit.save(AuditEntry.orderPlaced(e.orderId(), e.customerId(), e.totalVnd()));   // cùng transaction với đơn
    }
}
```

Đây là trường hợp **đúng** để dùng listener đồng bộ: nó chạy trong transaction của `placeOrder`, nên đơn và audit cùng commit hoặc cùng rollback. Lỗi ghi audit làm hỏng cả đơn, và đó chính là yêu cầu.

So với gọi `auditService.record()` trực tiếp trong `OrderService`, cách này vẫn giữ `OrderService` không phụ thuộc module audit, nhưng đánh đổi một điều: người đọc `placeOrder` không thấy ngay rằng có một bước ghi bắt buộc nữa. Ghi chú điều đó trong tài liệu module, hoặc chọn gọi trực tiếp nếu đội ưu tiên dễ đọc.

### 4.5 Test listener

Bối cảnh: hành vi của listener phụ thuộc transaction và thread, nên test phải chạy với Spring context thật.

Spring Framework 5.3.3+ có `@RecordApplicationEvents` để ghi lại sự kiện được phát trong test:

```java
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@SpringBootTest
@RecordApplicationEvents
class OrderEventsTest {
    @Autowired OrderService orderService;
    @Autowired ApplicationEvents events;
    @MockitoBean EmailService email;
    @MockitoBean InventoryService inventory;

    @Test
    void publishes_event_and_sends_email_after_commit() {
        long id = orderService.placeOrder(sampleCommand());

        assertThat(events.stream(OrderPlaced.class)).extracting(OrderPlaced::orderId).containsExactly(id);
        verify(email, timeout(2_000)).sendOrderConfirmation(anyString(), eq(id));   // listener @Async: chờ có hạn
    }

    @Test
    void no_email_when_order_rolls_back() {
        doThrow(new OutOfStockException("AOK-00001")).when(inventory).reserve(any());

        try { orderService.placeOrder(sampleCommand()); } catch (OutOfStockException expected) {}

        verify(email, after(500).never()).sendOrderConfirmation(anyString(), anyLong());
    }
}
```

Hai điểm cần cẩn thận:

- **Đừng đặt `@Transactional` trên class test** khi muốn test listener `AFTER_COMMIT`: test có `@Transactional` sẽ rollback ở cuối, transaction không bao giờ commit, và listener không bao giờ chạy, dẫn tới test sai.
- **Listener `@Async`** cần chờ có thời hạn (`timeout(...)` của Mockito hoặc Awaitility), không dùng `Thread.sleep` cố định.

### 4.6 Khi sự kiện trong bộ nhớ không đủ: chuyển sang outbox

Bối cảnh: đội kho yêu cầu **mọi** đơn đã commit phải được báo cho hệ thống kho, không được sót đơn nào. Sự kiện Spring không đáp ứng được: nếu pod bị giết ngay sau commit, trước khi listener `@Async` chạy, sự kiện mất vĩnh viễn.

Có thể nhìn rõ khoảng hở:

```text
 commit đơn 42 ──▶ [đăng ký listener chạy sau commit] ──▶ executor xếp hàng ──▶ gửi cho kho
                   ▲                                       ▲
                   │ pod bị OOMKilled ở đây hoặc ở đây: sự kiện mất, không ai biết
```

Giải pháp là **transactional outbox**: trong cùng transaction với đơn hàng, ghi thêm một dòng vào bảng `outbox`; một tiến trình riêng đọc bảng và gửi đi (Kafka hoặc API kho), đánh dấu đã gửi. Vì dòng outbox commit cùng đơn, không thể có đơn mà thiếu sự kiện. Bài [@Transactional từ A–Z](spring-transactional) có ví dụ outbox với Kafka, và chủ đề System Design có bài chi tiết về saga và outbox.

Nếu muốn giữ mô hình lập trình bằng sự kiện mà vẫn bền vững, **Spring Modulith** cung cấp "event publication registry": lưu các sự kiện chưa xử lý xong vào database và phát lại khi ứng dụng khởi động lại. Đây là lựa chọn giữa sự kiện thuần và outbox tự viết, cho ứng dụng monolith chia module.

Quy tắc chọn: việc phụ được phép sót trong trường hợp hiếm (email xác nhận có thể gửi lại tay, thống kê có thể tính lại) thì dùng sự kiện Spring; việc phải chắc chắn xảy ra thì dùng outbox.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều qua được compiler, và phần lớn không có exception nào cho bạn biết.

### 5.1 `@TransactionalEventListener` không bao giờ chạy

- **Triệu chứng:** email, thông báo không được gửi ở một số luồng (thường là luồng mới thêm, hoặc job chạy nền); không có lỗi trong log.
- **Nguyên nhân:** sự kiện được phát **ngoài** transaction; mặc định listener transactional bỏ qua sự kiện (mục 3.3, đã chạy thử). Hay gặp khi method phát sự kiện thiếu `@Transactional`, được gọi qua `this`, hoặc chạy trên thread khác.
- **Cách phát hiện:** bật log `org.springframework.transaction.event` ở mức DEBUG; test tích hợp cho từng luồng phát sự kiện.
- **Cách sửa:** bảo đảm bên phát chạy trong transaction; nếu sự kiện cũng có thể phát ngoài transaction một cách hợp lệ, ghi rõ `fallbackExecution = true`.

### 5.2 Listener đồng bộ làm hỏng nghiệp vụ chính

- **Triệu chứng:** khách không đặt được hàng vì lỗi ở module tích điểm, thống kê; hoặc đặt hàng chậm vì gửi email.
- **Nguyên nhân:** `@EventListener` chạy trên thread và trong transaction của bên phát; exception ném về bên phát và gây rollback (mục 3.2, đã chạy thử).
- **Cách phát hiện:** stack trace của lỗi đặt hàng có `ApplicationListenerMethodAdapter`; trace phân tán cho thấy thời gian của listener nằm trong span của request.
- **Cách sửa:** việc phụ dùng `@TransactionalEventListener` (sau commit), thêm `@Async` nếu chậm, và tự bắt lỗi bên trong listener.

### 5.3 Ghi database trong listener sau commit

- **Triệu chứng:** trên Spring trước 6.1, dữ liệu listener ghi "biến mất" sau khi method trả về; từ 6.1, ứng dụng không khởi động với lỗi về `REQUIRES_NEW`.
- **Nguyên nhân:** listener `AFTER_COMMIT` dùng `@Transactional` mặc định tham gia vào transaction đã kết thúc (mục 3.3, đã chạy thử lỗi khởi động).
- **Cách phát hiện:** đọc message lỗi khởi động; trên bản cũ, log transaction manager không có dòng commit cho các ghi của listener.
- **Cách sửa:** `@Transactional(propagation = Propagation.REQUIRES_NEW)` trên listener, hoặc gọi một service có transaction riêng.

### 5.4 Coi sự kiện là bền vững

- **Triệu chứng:** đối soát cuối ngày phát hiện vài đơn không có email, không được đồng bộ sang kho; các đơn đó trùng thời điểm pod khởi động lại.
- **Nguyên nhân:** sự kiện chỉ nằm trong bộ nhớ; listener chưa chạy (hoặc còn trong hàng đợi của executor) khi tiến trình dừng thì sự kiện mất (mục 4.6).
- **Cách phát hiện:** so số đơn commit với số sự kiện đã xử lý theo khoảng thời gian; đối chiếu với thời điểm deploy, OOMKilled.
- **Cách sửa:** việc bắt buộc dùng outbox hoặc Spring Modulith event registry; graceful shutdown cho executor để giảm mất mát ở việc phụ.

:::pitfall Sự kiện chứa entity JPA
Phát `new OrderPlaced(order)` với `order` là entity rồi đọc `event.order().getLines()` trong listener `@Async` hay `AFTER_COMMIT` dễ gặp `LazyInitializationException` (persistence context đã đóng) hoặc đọc dữ liệu đã bị sửa. Sự kiện nên là record chứa id và các giá trị cần thiết; listener cần nhiều hơn thì tự đọc lại.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn loại listener và chọn giữa sự kiện, lời gọi trực tiếp và outbox.

**Chọn loại listener theo việc cần làm:**

| Việc | Loại listener | Vì sao |
|---|---|---|
| Phải thành công cùng nghiệp vụ (audit bắt buộc) | `@EventListener` đồng bộ | Cùng transaction, lỗi làm rollback |
| Chỉ làm khi nghiệp vụ thành công, nhanh, có ghi DB | `@TransactionalEventListener` + `REQUIRES_NEW` | Sau commit, lỗi không ảnh hưởng đơn |
| Chỉ làm khi thành công, chậm (email, gọi API) | `@Async` + `@TransactionalEventListener` | Sau commit, không làm chậm request |
| Dọn dẹp khi rollback | `@TransactionalEventListener(phase = AFTER_ROLLBACK)` | Ví dụ giải phóng tài nguyên đã giữ ngoài DB |
| Phải chắc chắn xảy ra, kể cả khi crash | Không dùng sự kiện Spring: outbox | Sự kiện trong bộ nhớ không bền |

**Sự kiện, gọi trực tiếp hay message broker:**

| Tiêu chí | Gọi trực tiếp | Sự kiện Spring | Outbox + Kafka |
|---|---|---|---|
| Phụ thuộc giữa module | Chặt | Lỏng | Lỏng |
| Dễ lần theo luồng | Dễ nhất | Khó hơn (phải tìm listener) | Khó nhất |
| Bền vững khi crash | Theo transaction | Không | Có |
| Qua nhiều service | Qua API | Không | Có |
| Độ trễ | Thấp | Thấp | Cao hơn (mili giây tới giây) |

**Cây quyết định nhanh:**

```text
Sau khi nghiệp vụ xong, cần làm thêm một việc?
├─ Bên phát cần kết quả của việc đó?         → gọi trực tiếp qua interface
├─ Việc đó bắt buộc phải xảy ra (kể cả crash)? → outbox / broker
└─ Việc phụ, chấp nhận hiếm khi sót
    ├─ Phải cùng commit/rollback với nghiệp vụ → @EventListener đồng bộ
    └─ Chỉ khi nghiệp vụ đã commit             → @TransactionalEventListener
         ├─ Ghi DB?   → thêm @Transactional(REQUIRES_NEW)
         └─ Chậm?     → thêm @Async + executor có giới hạn, tự bắt lỗi
```

## 7. Góc phỏng vấn

Câu hỏi về sự kiện Spring thường xoay quanh "listener chạy khi nào" và "chuyện gì xảy ra khi lỗi", để xem bạn có từng gặp hậu quả thật.

:::interview "@EventListener và @TransactionalEventListener khác nhau thế nào?"
**Ý chính:**

1. `@EventListener` mặc định đồng bộ: chạy ngay trong `publishEvent`, trên thread và trong transaction của bên phát; exception ném về bên phát và có thể gây rollback.
2. `@TransactionalEventListener` đăng ký listener vào transaction đang chạy và chỉ gọi ở pha đã chọn (mặc định `AFTER_COMMIT`). Rollback thì listener `AFTER_COMMIT` không chạy; không có transaction thì sự kiện bị bỏ qua, trừ khi `fallbackExecution = true`.
3. Exception ở listener sau commit chỉ được log, không ảnh hưởng dữ liệu đã commit.

**Điểm cộng:** listener `AFTER_COMMIT` cần ghi DB phải dùng `REQUIRES_NEW` (Spring 6.1+ bắt buộc); kết hợp `@Async` để không làm chậm request; sự kiện không bền, việc bắt buộc dùng outbox.

**Câu trả lời bị trừ điểm:** "@EventListener chạy bất đồng bộ" (sai, mặc định là đồng bộ).
:::

:::interview "Gửi email xác nhận đơn hàng thế nào để không gửi cho đơn bị rollback và không làm chậm đặt hàng?"
**Trả lời theo bước:**

- Phát `OrderPlaced` (record chứa id, email) trong method `@Transactional` đặt hàng.
- Listener `@TransactionalEventListener` (mặc định `AFTER_COMMIT`) để chỉ gửi khi đơn đã commit.
- Thêm `@Async` với executor riêng có giới hạn hàng đợi để request không chờ email.
- Tự bắt lỗi trong listener, log và có cơ chế gửi lại.

**Nêu giới hạn:** pod chết sau commit trước khi listener chạy thì email mất; nếu email là bắt buộc (hoá đơn), dùng outbox.

**Câu trả lời bị trừ điểm:** gửi email ngay trong method `@Transactional` trước khi commit.
:::

## Key takeaways

- `@EventListener` mặc định chạy đồng bộ trên thread và trong transaction của bên phát; lỗi của nó có thể rollback nghiệp vụ.
- `@TransactionalEventListener` chạy sau commit (mặc định); không có transaction thì sự kiện bị bỏ qua lặng lẽ.
- Listener sau commit cần ghi DB phải dùng `REQUIRES_NEW`; từ Spring 6.1 thiếu nó là lỗi khởi động.
- `@Async` tránh làm chậm request nhưng mất transaction, mất ngữ cảnh và lỗi im lặng; dùng executor có giới hạn.
- Sự kiện là record bất biến, không phải entity; sự kiện Spring không bền, việc bắt buộc dùng outbox.
