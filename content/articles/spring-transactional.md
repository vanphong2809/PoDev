---
id: art-spring-transactional
slug: spring-transactional
title: "@Transactional từ A–Z: propagation, rollback rule và gọi hệ thống ngoài trong transaction"
summary: "@Transactional hoạt động qua proxy ra sao, các mức propagation khác nhau thế nào, quy tắc rollback và UnexpectedRollbackException, readOnly, và vì sao không gọi HTTP hay Kafka bên trong transaction."
topic: spring
subtopic: "Transaction"
level: advanced
readTimeMin: 21
tags: [spring, transactional, propagation, rollback, isolation, transactional-event-listener, outbox]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-19, q-spring-20, q-spring-21]
relatedArticles: [spring-data-jpa-basics, spring-aop-proxy, spring-data-jpa-performance, spring-boot-production, spring-batch, spring-multi-tenancy]
---

`@Transactional` là annotation được dùng nhiều nhất và hiểu sai nhiều nhất trong Spring. Nó trông như một công tắc "bật transaction", nhưng phía sau là proxy, quy tắc lan truyền giữa các method, quy tắc rollback theo loại exception, và một connection database bị giữ suốt thời gian method chạy. Các sự cố tiền bị trừ mà đơn không được lưu, log kiểm toán biến mất khi đơn lỗi, hay cạn connection pool dưới tải hầu hết bắt nguồn từ đây.

## 1. Tổng quan: @Transactional là gì và tại sao cần hiểu sâu

Mục này trả lời: transaction giải quyết vấn đề gì, Spring quản lý nó ra sao, và vì sao chỉ "đặt annotation" là chưa đủ.

### 1.1 Vấn đề cần giải quyết

Luồng đặt hàng của **ShopNow** gồm: lưu đơn, trừ tồn kho, ghi log kiểm toán, gọi cổng thanh toán, gửi sự kiện `OrderPlaced` lên Kafka. Bốn sự cố trong một quý:

- Cổng thanh toán đã trừ tiền nhưng **đơn bị rollback** do lỗi ghi tồn kho xảy ra sau đó. Khách mất tiền, không có đơn.
- Khi đơn lỗi, **log kiểm toán cũng bị rollback**, không còn dấu vết ai đã cố đặt đơn.
- Một method bắt exception của method con để "xử lý êm", nhưng lúc commit lại nhận `UnexpectedRollbackException`.
- Cổng thanh toán chậm 10 giây trong giờ cao điểm. Mọi API khác, kể cả API chỉ đọc, báo **`Connection is not available`** vì pool 10 connection bị giữ hết.

### 1.2 @Transactional là gì

**Transaction** là một nhóm thao tác database thực hiện theo kiểu **tất cả hoặc không**: hoặc mọi thay đổi được ghi (commit), hoặc không thay đổi nào được ghi (rollback).

**`@Transactional`** là cách khai báo của Spring: method có annotation này chạy trong một transaction. Spring thực hiện bằng **proxy** (xem bài AOP): proxy lấy connection, mở transaction, gọi method thật, rồi commit hoặc rollback tuỳ kết quả. Annotation còn cấu hình **propagation** (gặp transaction đang có thì làm gì), **rollback rule** (exception nào thì rollback), **isolation**, **timeout** và **readOnly**.

Hình dung một phiên giao dịch ở quầy ngân hàng: nhân viên mở phiên, làm nhiều bước (rút từ tài khoản A, nạp vào tài khoản B), và chỉ khi mọi bước xong mới bấm "xác nhận"; có lỗi ở bất kỳ bước nào thì huỷ cả phiên. Trong lúc phiên mở, nhân viên **chiếm một quầy** (connection). Phép so sánh chỉ ra giới hạn quan trọng: phiên giao dịch chỉ huỷ được những gì **trong ngân hàng**; tiền đã chuyển sang ngân hàng khác (cổng thanh toán, Kafka) không thể "huỷ phiên" mà lấy lại.

```text
 Controller --> [Proxy] ------------------------------------> OrderService.placeOrder()
                 1. lấy connection từ pool, BEGIN
                 2. gọi method thật  ----------------------->  lưu đơn, trừ kho...
                 3. trả về bình thường -> COMMIT
                    ném RuntimeException -> ROLLBACK
                 4. trả connection về pool
```

### 1.3 Dùng để làm gì

- **Nhất quán dữ liệu**: lưu đơn và các dòng đơn, trừ tồn kho cùng nhau.
- **Tách phần phải được ghi dù phần chính thất bại**: log kiểm toán, ghi nhận lần thử thanh toán.
- **Giảm chi phí đọc**: `readOnly` cho luồng chỉ đọc.
- **Gắn hành động sau commit**: gửi email, phát sự kiện chỉ khi dữ liệu đã thực sự được ghi.

### 1.4 Vì sao chọn @Transactional (và khi nào không)

| Cách quản lý transaction | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **`@Transactional` (khai báo)** | Ngắn, nhất quán, tách khỏi nghiệp vụ | Phụ thuộc proxy, quy tắc ngầm | Phần lớn method service |
| `TransactionTemplate` (lập trình) | Rõ ràng, kiểm soát phạm vi chính xác | Dài hơn | Cần ranh giới hẹp trong một method, tránh self-invocation |
| JDBC thủ công (`setAutoCommit(false)`) | Kiểm soát tuyệt đối | Dễ quên đóng, rò connection | Gần như không bao giờ trong Spring |
| Không transaction | Không giữ connection lâu | Không nhất quán khi có nhiều bước | Một câu lệnh đơn, đọc đơn giản |

**Khi nào không đặt `@Transactional`:**

- Method chủ yếu gọi hệ thống ngoài (HTTP, Kafka) và chỉ ghi database ở đầu hoặc cuối: tách phần ghi database thành transaction ngắn riêng.
- Controller: transaction nên bắt đầu ở service, không kéo dài qua việc serialize JSON.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Data JPA cơ bản](spring-data-jpa-basics), [Spring AOP và proxy](spring-aop-proxy), và [Isolation level trong database](database-isolation-levels).

- **Mục 2**: thuật ngữ (propagation, rollback-only, savepoint, readOnly...).
- **Mục 3**: proxy quản lý transaction ra sao; từng mức propagation; rollback rule và `UnexpectedRollbackException`.
- **Mục 4**: sửa bốn sự cố của ShopNow: `REQUIRES_NEW` cho audit, tách lời gọi thanh toán, `@TransactionalEventListener`, outbox.
- **Mục 5–6**: các bẫy; chọn propagation và cách tích hợp hệ thống ngoài.
- **Mục 7**: vận hành và giám sát.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn đoán được chính xác khi nào transaction mở, commit, rollback; chọn đúng propagation; và thiết kế được luồng có gọi hệ thống ngoài mà không mất tiền hay cạn connection.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Transaction manager** | Thành phần Spring thực hiện begin/commit/rollback | `JpaTransactionManager` |
| **Propagation** | Cách method xử lý khi đã có (hoặc chưa có) transaction đang chạy | `REQUIRED`, `REQUIRES_NEW` |
| **Physical transaction** | Transaction thật trên một connection database | Một `BEGIN ... COMMIT` |
| **Logical transaction** | Phạm vi của một method `@Transactional` trong physical transaction | Method con tham gia transaction của cha |
| **Rollback-only** | Cờ đánh dấu transaction chỉ còn được rollback | Method con ném exception |
| **Rollback rule** | Exception nào gây rollback | Mặc định: `RuntimeException`, `Error` |
| **Savepoint** | Điểm đánh dấu trong transaction để rollback một phần | Dùng bởi `NESTED` |
| **`readOnly`** | Gợi ý transaction chỉ đọc, cho phép tối ưu | Màn hình lịch sử đơn |
| **Transaction synchronization** | Cơ chế đăng ký hành động chạy sau commit/rollback | `@TransactionalEventListener` |
| **Outbox** | Bảng lưu sự kiện cần gửi, ghi cùng transaction với dữ liệu | Bảng `outbox_events` |

**Mô hình tư duy:** một transaction là **một connection bị giữ** từ lúc proxy mở tới lúc commit/rollback. Mọi thứ diễn ra trong khoảng đó (kể cả chờ HTTP) đều chiếm connection. Và transaction **chỉ bảo vệ database đó**: mọi tác động ra bên ngoài (tiền, message, email) không bị rollback.

## 3. Cơ chế hoạt động

Mục này đi qua: proxy xử lý một lời gọi ra sao, các mức propagation, và cách Spring quyết định rollback.

### 3.1 Proxy xử lý một lời gọi

Khi controller gọi `orderService.placeOrder()` (có `@Transactional`):

1. **Proxy** đọc thuộc tính transaction của method (propagation, isolation, readOnly, timeout, rollback rule).
2. Hỏi transaction manager: đã có transaction trên thread này chưa? (Spring lưu transaction hiện tại trong `ThreadLocal`.)
3. Theo propagation, quyết định **tham gia**, **mở mới**, hay **tạm dừng** transaction hiện có.
4. Nếu mở mới: lấy connection từ pool, `setAutoCommit(false)`, gắn connection và persistence context vào thread.
5. Gọi method thật.
6. Method trả về bình thường: nếu proxy này **mở** transaction thì flush và commit; nếu chỉ **tham gia** thì không làm gì (để method ngoài cùng commit).
7. Method ném exception: kiểm tra rollback rule. Rollback: nếu proxy này mở transaction thì rollback; nếu chỉ tham gia thì **đánh dấu rollback-only**. Rồi ném exception tiếp.
8. Trả connection về pool khi transaction mà proxy mở kết thúc.

Vì transaction gắn với **thread**, code chạy trên thread khác (`@Async`, `CompletableFuture.supplyAsync`, `parallelStream`) **không** nằm trong transaction đó.

Các thành phần đứng sau những bước trên (rút gọn):

- **Đọc thuộc tính (bước 1):** annotation trên method thắng annotation trên class; annotation trên interface chỉ được đọc trong một số trường hợp, nên đặt `@Transactional` trên class hoặc method của class cài đặt. Kết quả đọc được cache theo method, không tốn chi phí phản chiếu ở mỗi lời gọi.
- **Transaction manager:** Spring Boot dùng `JpaTransactionManager` khi có JPA, `DataSourceTransactionManager` khi chỉ có JDBC. `JpaTransactionManager` còn gắn **connection JDBC** của transaction vào thread, nên `JdbcTemplate` và repository JPA gọi trong cùng method dùng **chung** một transaction và một connection.
- **Nơi lưu trạng thái (bước 2):** `TransactionSynchronizationManager` giữ trong `ThreadLocal` các tài nguyên của transaction hiện tại (connection, `EntityManager`), cờ `readOnly`, tên transaction, và danh sách **synchronization**: các callback sẽ chạy trước và sau commit (mục 3.5).
- **Thoát giữa chừng:** `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()` đánh dấu rollback mà không cần ném exception, dùng khi method muốn trả kết quả bình thường nhưng huỷ mọi thay đổi.

### 3.2 Các mức propagation

| Propagation | Đã có transaction | Chưa có transaction |
|---|---|---|
| **`REQUIRED`** (mặc định) | Tham gia | Mở mới |
| **`REQUIRES_NEW`** | **Tạm dừng** transaction cũ, mở transaction mới độc lập (connection thứ hai) | Mở mới |
| **`NESTED`** | Tạo **savepoint** trong transaction hiện có; lỗi thì rollback về savepoint | Mở mới |
| `SUPPORTS` | Tham gia | Chạy không transaction |
| `NOT_SUPPORTED` | Tạm dừng, chạy không transaction | Chạy không transaction |
| `MANDATORY` | Tham gia | Ném exception |
| `NEVER` | Ném exception | Chạy không transaction |

```text
 REQUIRED:      [========= T1 =========]      cha và con chung T1, chung số phận
                     [-- con --]

 REQUIRES_NEW:  [=== T1 ===]  tạm dừng  [=== T1 tiếp ===]
                            [== T2 ==]                       con commit/rollback độc lập

 NESTED:        [====== T1 ======|savepoint|== con ==|======]  con lỗi -> rollback về savepoint
```

Hai lưu ý thực tế:

- `REQUIRES_NEW` cần **connection thứ hai** trong lúc connection đầu vẫn bị giữ. Dưới tải, nhiều thread cùng giữ một connection và chờ connection thứ hai có thể **cạn pool và tự chặn nhau**.
- `NESTED` dựa trên savepoint của JDBC; hỗ trợ đầy đủ với `DataSourceTransactionManager`, còn với JPA thì hạn chế. Kiểm tra với transaction manager và database của bạn trước khi dùng.

### 3.3 Rollback rule và `UnexpectedRollbackException`

Mặc định, Spring **rollback với `RuntimeException` và `Error`**, **commit với checked exception**. Thay đổi bằng `rollbackFor`/`noRollbackFor`.

Kịch bản gây `UnexpectedRollbackException` (sự cố thứ ba ở mục 1.1):

1. `placeOrder()` (`REQUIRED`) mở T1.
2. Gọi `voucherService.redeem()` (`REQUIRED`, bean khác): tham gia T1.
3. `redeem()` ném `VoucherExpiredException` (unchecked). Proxy của `redeem()` không mở T1 nên chỉ **đánh dấu T1 rollback-only**.
4. `placeOrder()` bắt exception, quyết định "đặt đơn không có voucher", chạy tiếp và trả về bình thường.
5. Proxy của `placeOrder()` cố commit T1, thấy cờ rollback-only, **rollback** và ném `UnexpectedRollbackException` để báo cho người gọi rằng "bạn tưởng đã commit nhưng không phải".

Bắt exception **không** xoá cờ rollback-only. Muốn method con thất bại mà không kéo method cha theo, method con phải chạy trong transaction riêng (`REQUIRES_NEW`), hoặc kiểm tra điều kiện trước để không ném exception.

Khi có cả `rollbackFor` và `noRollbackFor`, Spring chọn quy tắc **khớp gần nhất** trong cây kế thừa của exception thực tế. Ví dụ `@Transactional(rollbackFor = Exception.class, noRollbackFor = VoucherExpiredException.class)`: `VoucherExpiredException` khớp trực tiếp quy tắc thứ hai nên không rollback, mọi exception khác (kể cả checked) rollback. Quy tắc không ảnh hưởng tới việc exception có được ném tiếp hay không: exception vẫn lan ra ngoài như bình thường, chỉ quyết định số phận của transaction.

### 3.4 `readOnly`, isolation, timeout

- **`readOnly = true`**: Spring đặt connection ở chế độ chỉ đọc và Hibernate chuyển session sang chế độ chỉ đọc: **không chụp snapshot, không dirty checking, không flush**. Giảm bộ nhớ và CPU cho luồng đọc nhiều entity. Với cấu hình định tuyến đọc/ghi, có thể dùng cờ này để chuyển sang replica.
- **`isolation`**: mức cô lập của database cho transaction (mặc định theo database: PostgreSQL là Read Committed). Chi tiết các anomaly xem bài isolation level.
- **`timeout`**: số giây tối đa; quá hạn thì transaction bị đánh dấu rollback (được kiểm tra ở các điểm như khi chạy câu lệnh).

Chi tiết của `timeout`: Spring tính hạn chót lúc bắt đầu transaction, và mỗi câu lệnh JDBC (hoặc query JPA) được đặt **thời gian chờ còn lại** làm query timeout. Câu lệnh đang chạy quá hạn bị driver huỷ. Nhưng thời gian ứng dụng làm việc **ngoài** database (gọi HTTP, tính toán) không bị ngắt giữa chừng; nó chỉ được phát hiện ở câu lệnh tiếp theo. `timeout` vì vậy bảo vệ database khỏi câu lệnh chạy quá lâu, không thay thế được timeout của lời gọi mạng.

### 3.5 Synchronization: việc chạy trước và sau commit

Mỗi transaction có một danh sách callback (*synchronization*) được gọi ở các thời điểm cố định. `@TransactionalEventListener` hoạt động trên cơ chế này:

1. `publishEvent(new OrderPaid(...))` trong transaction **không** gọi listener ngay; Spring đăng ký một synchronization mang theo sự kiện.
2. Khi transaction kết thúc, synchronization gọi listener theo `phase` đã khai báo: `BEFORE_COMMIT` (còn trong transaction, lỗi ở đây làm transaction rollback), `AFTER_COMMIT` (mặc định), `AFTER_ROLLBACK`, `AFTER_COMPLETION` (sau commit hoặc rollback).
3. Không có transaction nào đang chạy lúc phát sự kiện: listener **không** chạy, trừ khi khai báo `fallbackExecution = true`.

Một cái bẫy quan trọng: trong listener `AFTER_COMMIT`, transaction đã commit nhưng tài nguyên của nó (connection, `EntityManager`) **vẫn còn gắn với thread**. Code ghi database trong listener sẽ "tham gia" transaction đã kết thúc đó, và thay đổi **không bao giờ được commit**, không có lỗi nào báo. Listener cần ghi database phải gọi một method `@Transactional(propagation = REQUIRES_NEW)` ở bean khác.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa bốn sự cố của ShopNow.

### 4.1 Log kiểm toán không bị rollback theo đơn

Log kiểm toán phải còn lại dù đơn lỗi, nên chạy trong transaction riêng ở **bean khác** (để đi qua proxy):

```java
@Service
public class AuditLogService {
    @Transactional(propagation = Propagation.REQUIRES_NEW)     // transaction độc lập
    public void record(String action, Long customerId, String detail) {
        auditRepository.save(new AuditEntry(action, customerId, detail, Instant.now()));
    }
}

@Service
public class OrderService {
    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        audit.record("PLACE_ORDER_ATTEMPT", req.customerId(), req.toString());   // commit ngay
        Order order = orders.save(Order.from(req));
        inventory.reserve(order);                     // lỗi ở đây: đơn rollback, audit vẫn còn
        return order;
    }
}
```

Giữ phần trong `REQUIRES_NEW` **ngắn** (một câu insert), vì trong lúc đó transaction ngoài vẫn giữ connection.

### 4.2 Không gọi cổng thanh toán bên trong transaction

Phiên bản lỗi: gọi HTTP trong transaction. Nếu thanh toán thành công nhưng ghi tồn kho lỗi sau đó, tiền đã trừ mà đơn rollback; nếu cổng chậm 10 giây, connection bị giữ 10 giây.

```java
@Transactional
public Order placeOrder(CreateOrderRequest req) {
    Order order = orders.save(Order.from(req));
    payment.charge(order.id(), order.totalVnd());   // HTTP 10 s trong lúc giữ connection
    inventory.reserve(order);                        // lỗi -> rollback đơn, nhưng tiền đã trừ
    return order;
}
```

Phiên bản đúng tách thành các bước, mỗi bước ghi database là một transaction ngắn, và trạng thái đơn phản ánh tiến trình:

```java
public Order placeOrder(CreateOrderRequest req) {                     // không @Transactional
    Order order = orderTx.createPending(req);                          // TX1: lưu đơn PENDING + giữ kho
    PaymentResult result = payment.charge(order.id(), order.totalVnd()); // ngoài transaction, có timeout
    if (result.success()) {
        return orderTx.markPaid(order.id(), result.transactionRef());  // TX2: PAID
    }
    orderTx.cancelAndReleaseStock(order.id(), result.reason());        // TX3: huỷ, trả kho
    throw new PaymentFailedException(order.id(), result.reason());
}
```

Khi bước 2 thành công mà bước 3 lỗi (mất kết nối database), đơn ở trạng thái `PENDING` với tham chiếu thanh toán có thể đối soát: một job định kỳ kiểm tra các đơn `PENDING` quá lâu với cổng thanh toán và hoàn tất hoặc hoàn tiền. Không còn trường hợp "tiền mất, không có dấu vết". Cổng thanh toán nên được gọi kèm **idempotency key** (mã đơn) để thử lại không trừ tiền hai lần.

### 4.3 Hành động sau khi commit: `@TransactionalEventListener`

Gửi email xác nhận chỉ khi đơn **đã thực sự được ghi**. Phát sự kiện trong transaction, xử lý sau commit:

```java
@Transactional
public Order markPaid(Long orderId, String ref) {
    Order order = orders.findById(orderId).orElseThrow();
    order.markPaid(ref);
    events.publishEvent(new OrderPaid(order.id(), order.customerId()));   // chưa xử lý ngay
    return order;
}

@Component
class OrderPaidHandler {
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)   // chạy sau khi commit thành công
    void sendEmail(OrderPaid e) { emailService.sendPaymentConfirmation(e.orderId()); }
}
```

Nếu transaction rollback, handler không chạy. Giới hạn: nếu ứng dụng chết ngay sau commit và trước khi handler chạy, email bị mất; với việc **bắt buộc phải xảy ra**, dùng outbox.

### 4.4 Gửi sự kiện Kafka chắc chắn: transactional outbox

Ghi sự kiện vào bảng `outbox_events` **cùng transaction** với dữ liệu; một tiến trình riêng đọc bảng và gửi lên Kafka:

```java
@Transactional
public Order markPaid(Long orderId, String ref) {
    Order order = orders.findById(orderId).orElseThrow();
    order.markPaid(ref);
    outbox.save(OutboxEvent.of("OrderPaid", order.id(), toJson(order)));  // cùng commit với đơn
    return order;
}

@Scheduled(fixedDelay = 1000)
void relay() {                                       // hoặc dùng CDC (Debezium) đọc bảng outbox
    for (OutboxEvent e : outbox.findUnsent(100)) {
        kafka.send("order-events", e.aggregateId(), e.payload()).join();
        outbox.markSent(e.id());
    }
}
```

Đơn và sự kiện cùng được ghi hoặc cùng không. Tiến trình gửi có thể gửi trùng (gửi xong nhưng chưa kịp đánh dấu), nên consumer phải **idempotent**. Chi tiết outbox và saga nằm ở chủ đề System Design.

### 4.5 Đọc log của transaction manager để xem chuyện gì thật sự xảy ra

Khi không chắc một method có chạy trong transaction không, hoặc propagation có tác dụng không, bật log của transaction manager ở môi trường dev:

```yaml
logging:
  level:
    org.springframework.orm.jpa.JpaTransactionManager: DEBUG
```

Một lần đặt hàng in ra (rút gọn):

```text
Creating new transaction with name [com.shopnow.order.OrderService.placeOrder]: PROPAGATION_REQUIRED,ISOLATION_DEFAULT
Opened new EntityManager [SessionImpl(1180)] for JPA transaction
Suspending current transaction, creating new transaction with name [com.shopnow.audit.AuditLogService.record]
Committing JPA transaction on EntityManager [SessionImpl(2043)]
Resuming suspended transaction after completion of inner transaction
Participating in existing transaction
Initiating transaction rollback
Rolling back JPA transaction on EntityManager [SessionImpl(1180)]
```

Cách đọc:

1. `Creating new transaction ... placeOrder`: proxy của `placeOrder` mở T1.
2. `Suspending ... creating new transaction ... record`: `REQUIRES_NEW` của audit có tác dụng; audit có `EntityManager` riêng (`2043`) và **commit** độc lập.
3. `Participating in existing transaction`: lời gọi `inventory.reserve` tham gia T1.
4. `Rolling back ... SessionImpl(1180)`: T1 bị rollback, audit vẫn còn, đúng thiết kế ở mục 4.1.

Nếu **không** thấy dòng `Creating new transaction` cho method bạn mong đợi, lời gọi đã không đi qua proxy (self-invocation, method `private`, bài AOP và proxy). Tắt log này ở production vì rất nhiều dòng.

### 4.6 Test hành vi transaction

Ba hành vi quan trọng nhất của mục 4.1 và 4.3 cần test tích hợp với database thật (Testcontainers), và **không** đánh dấu `@Transactional` ở class test (bài Testing, mục 3.4):

```java
@SpringBootTest
@Import(TestcontainersConfig.class)
class OrderTransactionTest {

    @Autowired OrderService orderService;
    @Autowired AuditRepository audits;
    @Autowired OrderRepository orders;
    @MockitoBean InventoryClient inventory;
    @MockitoBean EmailService email;

    @Test
    void auditSurvivesWhenOrderRollsBack() {
        doThrow(new OutOfStockException("PHONE-X")).when(inventory).reserve(any());

        assertThatThrownBy(() -> orderService.placeOrder(sampleRequest(42L)))
                .isInstanceOf(OutOfStockException.class);

        assertThat(orders.findByCustomerId(42L)).isEmpty();                       // đơn đã rollback
        assertThat(audits.findByCustomerId(42L)).extracting(AuditEntry::action)
                .containsExactly("PLACE_ORDER_ATTEMPT");                           // audit vẫn còn
    }

    @Test
    void emailOnlyAfterCommit() {
        Long id = orderService.placeOrder(sampleRequest(43L)).id();
        orderService.markPaid(id, "VNP-123");

        verify(email).sendPaymentConfirmation(id);                                 // đã commit: có email
    }
}
```

Test đầu hỏng nếu ai đó bỏ `REQUIRES_NEW` hoặc chuyển `record` vào cùng class với `placeOrder` (self-invocation). Thêm một test cho chiều ngược lại của test thứ hai: làm `markPaid` thất bại sau khi phát sự kiện và khẳng định `verifyNoInteractions(email)`, để chắc listener thật sự chờ commit.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều từng gây sự cố dữ liệu hoặc sự cố hiệu năng thật.

### 5.1 Annotation không có tác dụng

- **Triệu chứng:** dữ liệu được ghi từng phần khi có lỗi; log không thấy transaction.
- **Nguyên nhân:** self-invocation (`this.method()`), method `private`/`final`, object không phải bean, hoặc gọi từ thread khác.
- **Cách phát hiện:** `logging.level.org.springframework.transaction.interceptor=trace` in mỗi lần mở/đóng transaction.
- **Cách sửa:** gọi qua bean khác, method public, hoặc `TransactionTemplate`.

### 5.2 Checked exception không rollback

- **Triệu chứng:** một phần dữ liệu vẫn được commit khi method ném exception.
- **Nguyên nhân:** exception là checked; mặc định Spring commit.
- **Cách sửa:** exception nghiệp vụ là unchecked, hoặc `rollbackFor = Exception.class`.

### 5.3 Bắt exception rồi nhận `UnexpectedRollbackException`

- **Triệu chứng:** lỗi lúc commit dù code đã "xử lý" exception.
- **Nguyên nhân:** method con cùng transaction đã đánh dấu rollback-only.
- **Cách sửa:** method con chạy `REQUIRES_NEW`, hoặc kiểm tra trước để không ném exception; đừng dùng exception làm luồng điều khiển trong transaction.

### 5.4 Transaction dài giữ connection

- **Triệu chứng:** `Connection is not available, request timed out after 30000ms` khi một hệ thống ngoài chậm; metric `hikaricp.connections.pending` tăng.
- **Nguyên nhân:** HTTP, Kafka, xử lý file, `Thread.sleep` bên trong transaction; hoặc Open Session in View giữ connection suốt request.
- **Cách sửa:** chỉ đặt thao tác database trong transaction; gọi hệ thống ngoài ở ngoài; tắt OSIV.

:::pitfall REQUIRES_NEW dưới tải có thể tự khoá pool
Mỗi request cần một connection cho transaction ngoài và thêm một connection cho `REQUIRES_NEW`. Pool 10 connection, 10 request đồng thời: mỗi request đã giữ một connection và chờ connection thứ hai, không ai trả connection, tất cả chờ tới timeout. Giữ `REQUIRES_NEW` ít và ngắn, đặt pool đủ lớn so với số luồng có thể lồng nhau, hoặc ghi audit bất đồng bộ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn propagation:**

| Nhu cầu | Propagation |
|---|---|
| Mặc định: cùng thành công, cùng thất bại | `REQUIRED` |
| Phải ghi dù transaction ngoài thất bại (audit, ghi nhận lần thử) | `REQUIRES_NEW` (ngắn) |
| Thử một phần, lỗi thì bỏ phần đó nhưng giữ phần còn lại | `NESTED` (nếu transaction manager hỗ trợ) |
| Method chỉ được gọi khi đã có transaction (bảo vệ thiết kế) | `MANDATORY` |
| Đọc báo cáo dài, không cần transaction | `NOT_SUPPORTED` hoặc không annotation |

**Tích hợp với hệ thống ngoài:**

| Cách | Bảo đảm | Độ phức tạp | Hợp khi |
|---|---|---|---|
| Gọi trong transaction | Không bảo đảm gì, giữ connection | Thấp | Không nên |
| `@TransactionalEventListener(AFTER_COMMIT)` | Chỉ chạy khi commit; có thể mất nếu ứng dụng chết | Thấp | Email, thông báo không quan trọng |
| **Transactional outbox** | Sự kiện chắc chắn được gửi (ít nhất một lần) | Trung bình | Sự kiện nghiệp vụ, tích hợp service khác |
| Trạng thái trung gian + đối soát | Không mất tiền, phục hồi được | Trung bình | Thanh toán, hệ thống ngoài không nằm trong transaction |

## 7. Vận hành production

Các tín hiệu và cấu hình cần có để phát hiện vấn đề transaction trước khi thành sự cố:

- **Metric connection pool** (HikariCP qua Micrometer): `hikaricp.connections.active`, `hikaricp.connections.pending`, `hikaricp.connections.usage` (thời gian giữ connection). Thời gian giữ connection dài là dấu hiệu transaction chứa việc chậm.
- **Log transaction khi điều tra**: `org.springframework.orm.jpa.JpaTransactionManager=debug` in mỗi lần tạo, tham gia, tạm dừng, commit, rollback.
- **Tắt Open Session in View**: `spring.jpa.open-in-view=false` (Boot mặc định bật và in cảnh báo lúc khởi động).
- **Timeout**: đặt `timeout` cho transaction có nguy cơ chạy lâu, và luôn có timeout cho lời gọi HTTP.
- **Phía database**: theo dõi transaction mở lâu (`pg_stat_activity` với `state = 'idle in transaction'` trên PostgreSQL) và đặt `idle_in_transaction_session_timeout`.

## 8. Góc phỏng vấn

`@Transactional` là chủ đề Spring được hỏi sâu nhất ở cấp Senior.

:::interview "Propagation REQUIRED, REQUIRES_NEW, NESTED khác nhau thế nào? Khi nào cần REQUIRES_NEW?"
`REQUIRED`: tham gia transaction đang có hoặc mở mới; cha con chung số phận. `REQUIRES_NEW`: tạm dừng transaction hiện có, mở transaction độc lập trên connection khác; commit/rollback riêng. `NESTED`: savepoint trong cùng transaction, lỗi thì rollback về savepoint. Ví dụ `REQUIRES_NEW`: log kiểm toán, ghi nhận lần thử thanh toán phải còn khi đơn lỗi. Điểm cộng: cảnh báo `REQUIRES_NEW` cần connection thứ hai và có thể tự khoá pool, phải gọi qua bean khác.
:::

:::interview "Gọi HTTP hoặc Kafka trong @Transactional có vấn đề gì?"
Hai vấn đề: (1) tính đúng: transaction không rollback được tác động bên ngoài (tiền đã trừ, message đã gửi) và message có thể được gửi trước khi dữ liệu commit; (2) hiệu năng: connection bị giữ suốt thời gian chờ, dễ cạn pool. Cách làm: tách thành transaction ngắn với trạng thái trung gian và đối soát; `@TransactionalEventListener(AFTER_COMMIT)` cho việc không quan trọng; outbox cho sự kiện bắt buộc, consumer idempotent. Bị trừ điểm: "đặt `@Transactional` là rollback được hết".
:::

## Key takeaways

- `@Transactional` hoạt động qua proxy, gắn transaction với thread; lời gọi qua `this` hoặc từ thread khác không có transaction.
- `REQUIRED` cho cha con chung số phận; `REQUIRES_NEW` cho phần phải ghi độc lập, nhưng tốn thêm connection.
- Mặc định chỉ rollback với unchecked exception; bắt exception không xoá cờ rollback-only.
- Không gọi HTTP, Kafka bên trong transaction; dùng trạng thái trung gian, `AFTER_COMMIT` hoặc outbox.
- `readOnly = true` tắt dirty checking cho luồng đọc; tắt Open Session in View.
- Theo dõi thời gian giữ connection và số request chờ connection của HikariCP.
