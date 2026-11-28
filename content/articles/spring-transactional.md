---
id: art-spring-transactional
slug: spring-transactional
title: "@Transactional từ A–Z: propagation, rollback rule và gọi hệ thống ngoài trong transaction"
summary: "@Transactional hoạt động qua proxy ra sao, các mức propagation khác nhau thế nào, quy tắc rollback và UnexpectedRollbackException, readOnly, và vì sao không gọi HTTP hay Kafka bên trong transaction."
topic: spring
subtopic: "Transaction"
level: advanced
readTimeMin: 25
tags: [spring, transactional, propagation, rollback, isolation, transactional-event-listener, outbox]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-19, q-spring-20, q-spring-21]
relatedArticles: [spring-data-jpa-basics, spring-aop-proxy, spring-data-jpa-performance, spring-boot-production, spring-batch, spring-multi-tenancy, spring-jdbc-client, spring-application-events]
---

`@Transactional` là annotation được dùng nhiều nhất, và cũng bị hiểu sai nhiều nhất trong Spring. Nó trông như một công tắc "bật transaction". Nhưng phía sau là cả một cơ chế: proxy, quy tắc lan truyền giữa các method, quy tắc rollback theo loại exception, và một connection database bị giữ suốt thời gian method chạy.

Rất nhiều sự cố bắt nguồn từ đây: tiền bị trừ mà đơn không được lưu, log kiểm toán biến mất khi đơn lỗi, hay cạn connection pool khi tải cao.

## 1. Tổng quan: @Transactional là gì và tại sao cần hiểu sâu

Mục này trả lời ba câu hỏi: transaction giải quyết vấn đề gì, Spring quản lý nó ra sao, và vì sao chỉ "đặt annotation" là chưa đủ.

### 1.1 Vấn đề cần giải quyết

Luồng đặt hàng của **ShopNow** gồm năm bước: lưu đơn, trừ tồn kho, ghi log kiểm toán, gọi cổng thanh toán, gửi sự kiện `OrderPlaced` lên Kafka. Trong một quý, đội gặp bốn sự cố:

- **Mất tiền, không có đơn.** Cổng thanh toán đã trừ tiền, nhưng **đơn bị rollback** do lỗi ghi tồn kho xảy ra ngay sau đó.
- **Mất dấu vết.** Khi đơn lỗi, **log kiểm toán cũng bị rollback** theo. Không còn dấu vết nào cho biết ai đã cố đặt đơn.
- **Lỗi lúc commit dù đã "xử lý".** Một method bắt exception của method con để "xử lý êm", nhưng lúc commit lại nhận `UnexpectedRollbackException`.
- **Cạn connection.** Cổng thanh toán chậm 10 giây trong giờ cao điểm. Mọi API khác, kể cả API chỉ đọc, báo lỗi **`Connection is not available`**, vì cả 10 connection trong pool đều đang bị giữ.

### 1.2 @Transactional là gì

**Transaction** là một nhóm thao tác database thực hiện theo kiểu **tất cả hoặc không**: hoặc mọi thay đổi được ghi (commit), hoặc không thay đổi nào được ghi (rollback).

**`@Transactional`** là cách khai báo của Spring: method có annotation này sẽ chạy trong một transaction.

Spring thực hiện điều đó bằng **proxy** (xem bài AOP). Proxy lấy connection, mở transaction, gọi method thật, rồi commit hoặc rollback tuỳ kết quả.

Annotation còn cho phép cấu hình năm thứ:

- **propagation:** gặp một transaction đang chạy thì làm gì;
- **rollback rule:** exception nào thì rollback;
- **isolation:** mức cô lập giữa các transaction;
- **timeout:** thời gian tối đa;
- **readOnly:** transaction chỉ đọc.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một phiên giao dịch ở quầy ngân hàng. Nhân viên mở phiên, làm nhiều bước (rút từ tài khoản A, nạp vào tài khoản B), và chỉ bấm "xác nhận" khi mọi bước đã xong. Lỗi ở bất kỳ bước nào thì cả phiên bị huỷ. Trong suốt lúc phiên đang mở, nhân viên **chiếm một quầy**; quầy chính là connection.

Phép so sánh này chỉ ra một giới hạn quan trọng. Phiên giao dịch chỉ huỷ được những gì xảy ra **trong ngân hàng đó**. Tiền đã chuyển sang ngân hàng khác (cổng thanh toán, Kafka) không thể lấy lại bằng cách "huỷ phiên".

```text
 Controller --> [Proxy] ------------------------------------> OrderService.placeOrder()
                 1. lấy connection từ pool, BEGIN
                 2. gọi method thật  ----------------------->  lưu đơn, trừ kho...
                 3. trả về bình thường -> COMMIT
                    ném RuntimeException -> ROLLBACK
                 4. trả connection về pool
```

### 1.3 Dùng để làm gì

- **Giữ dữ liệu nhất quán:** lưu đơn, các dòng đơn, và trừ tồn kho cùng thành công hoặc cùng thất bại.
- **Tách riêng phần phải được ghi dù phần chính thất bại:** log kiểm toán, ghi nhận lần thử thanh toán.
- **Giảm chi phí đọc:** dùng `readOnly` cho các luồng chỉ đọc.
- **Gắn hành động sau commit:** gửi email hay phát sự kiện chỉ khi dữ liệu đã thật sự được ghi.

### 1.4 Vì sao chọn @Transactional (và khi nào không)

| Cách quản lý transaction | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **`@Transactional` (khai báo)** | Ngắn, nhất quán, tách khỏi nghiệp vụ | Phụ thuộc proxy, quy tắc ngầm | Phần lớn method service |
| `TransactionTemplate` (lập trình) | Rõ ràng, kiểm soát phạm vi chính xác | Dài hơn | Cần ranh giới hẹp trong một method, tránh self-invocation |
| JDBC thủ công (`setAutoCommit(false)`) | Kiểm soát tuyệt đối | Dễ quên đóng, rò connection | Gần như không bao giờ trong Spring |
| Không transaction | Không giữ connection lâu | Không nhất quán khi có nhiều bước | Một câu lệnh đơn, đọc đơn giản |

**Khi nào không đặt `@Transactional`:**

- **Method chủ yếu gọi hệ thống ngoài** (HTTP, Kafka), chỉ ghi database ở đầu hoặc cuối. Hãy tách phần ghi database thành các transaction ngắn riêng.
- **Controller.** Transaction nên bắt đầu ở service, không nên kéo dài qua cả việc serialize JSON.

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

**Mô hình tư duy:** hãy nhớ hai câu.

1. **Một transaction là một connection bị giữ**, từ lúc proxy mở cho tới lúc commit hoặc rollback. Mọi thứ diễn ra trong khoảng đó, kể cả việc ngồi chờ một lời gọi HTTP, đều đang chiếm connection.
2. **Transaction chỉ bảo vệ database đó.** Mọi tác động ra bên ngoài (tiền đã trừ, message đã gửi, email đã đi) đều không bị rollback.

## 3. Cơ chế hoạt động

Mục này đi qua năm phần: proxy xử lý một lời gọi ra sao, các mức propagation, cách Spring quyết định rollback, các tuỳ chọn `readOnly`/isolation/timeout, và cơ chế chạy việc sau commit.

### 3.1 Proxy xử lý một lời gọi

Khi controller gọi `orderService.placeOrder()` (có `@Transactional`):

1. **Proxy đọc thuộc tính transaction** của method: propagation, isolation, readOnly, timeout, rollback rule.
2. **Proxy hỏi transaction manager:** trên thread này đã có transaction nào chưa? Spring lưu transaction hiện tại trong một `ThreadLocal`.
3. **Dựa vào propagation**, proxy quyết định: **tham gia** transaction đang có, **mở mới**, hay **tạm dừng** transaction đang có.
4. **Nếu mở mới:** lấy connection từ pool, gọi `setAutoCommit(false)`, rồi gắn connection và persistence context vào thread.
5. **Gọi method thật.**
6. **Nếu method trả về bình thường:**
   - proxy này là nơi **mở** transaction: flush và commit;
   - proxy này chỉ **tham gia**: không làm gì, để method ngoài cùng commit.
7. **Nếu method ném exception**, proxy kiểm tra rollback rule. Nếu exception này cần rollback:
   - proxy này là nơi mở transaction: rollback;
   - proxy này chỉ tham gia: **đánh dấu transaction là rollback-only**.

   Sau đó exception được ném tiếp ra ngoài.
8. **Trả connection về pool**, khi transaction do chính proxy này mở đã kết thúc.

**Hệ quả quan trọng:** transaction gắn với **thread**. Code chạy trên thread khác (`@Async`, `CompletableFuture.supplyAsync`, `parallelStream`) **không** nằm trong transaction đó.

#### Các thành phần đứng sau những bước trên

**Đọc thuộc tính (bước 1).** Annotation trên method thắng annotation trên class. Annotation đặt trên interface chỉ được đọc trong một số trường hợp, nên hãy đặt `@Transactional` trên class cài đặt hoặc method của nó. Kết quả đọc được cache theo method, nên không tốn chi phí reflection ở mỗi lời gọi.

**Transaction manager.** Spring Boot dùng `JpaTransactionManager` khi có JPA, và `DataSourceTransactionManager` khi chỉ có JDBC.

`JpaTransactionManager` còn gắn **connection JDBC** của transaction vào thread. Nhờ vậy, `JdbcTemplate` và repository JPA được gọi trong cùng một method sẽ dùng **chung** một transaction và một connection.

**Nơi lưu trạng thái (bước 2).** `TransactionSynchronizationManager` giữ trong `ThreadLocal` mọi thứ của transaction hiện tại:

- các tài nguyên: connection, `EntityManager`;
- cờ `readOnly` và tên transaction;
- danh sách **synchronization**, tức các callback sẽ chạy trước và sau commit (mục 3.5).

**Huỷ mà không cần ném exception.** Gọi `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()` để đánh dấu rollback. Cách này dùng khi method muốn trả kết quả bình thường nhưng vẫn huỷ mọi thay đổi.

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

- **`REQUIRES_NEW` cần connection thứ hai**, trong khi connection đầu tiên vẫn đang bị giữ. Khi tải cao, nhiều thread cùng giữ một connection và cùng chờ connection thứ hai. Pool có thể cạn và các thread tự chặn lẫn nhau (xem callout ở mục 5).
- **`NESTED` dựa trên savepoint của JDBC.** Nó được hỗ trợ đầy đủ với `DataSourceTransactionManager`, nhưng hạn chế với JPA. Hãy kiểm tra với transaction manager và database của bạn trước khi dùng.

### 3.3 Rollback rule và `UnexpectedRollbackException`

Quy tắc mặc định của Spring:

- **Rollback** khi gặp `RuntimeException` và `Error`.
- **Commit** khi gặp checked exception.

Bạn thay đổi quy tắc này bằng `rollbackFor` và `noRollbackFor`.

#### Kịch bản gây `UnexpectedRollbackException`

Đây là sự cố thứ ba ở mục 1.1, diễn ra theo năm bước:

1. `placeOrder()` (propagation `REQUIRED`) mở transaction T1.
2. Nó gọi `voucherService.redeem()` (cũng `REQUIRED`, ở bean khác), method này tham gia T1.
3. `redeem()` ném `VoucherExpiredException` (unchecked). Proxy của `redeem()` không phải nơi mở T1, nên nó chỉ **đánh dấu T1 là rollback-only**.
4. `placeOrder()` bắt exception này, quyết định "đặt đơn không dùng voucher", chạy tiếp và trả về bình thường.
5. Proxy của `placeOrder()` cố commit T1, thấy cờ rollback-only. Nó **rollback**, rồi ném `UnexpectedRollbackException` để báo cho người gọi: "bạn tưởng đã commit, nhưng thực ra không".

**Điểm mấu chốt:** bắt exception **không** xoá được cờ rollback-only.

Muốn method con thất bại mà không kéo method cha theo, có hai cách:

- method con chạy trong transaction riêng (`REQUIRES_NEW`);
- hoặc kiểm tra điều kiện trước, để method con không phải ném exception.

#### Khi có cả `rollbackFor` và `noRollbackFor`

Spring chọn quy tắc **khớp gần nhất** trong cây kế thừa của exception thực tế.

Ví dụ: `@Transactional(rollbackFor = Exception.class, noRollbackFor = VoucherExpiredException.class)`.

- `VoucherExpiredException` khớp trực tiếp với quy tắc thứ hai, nên không rollback.
- Mọi exception khác, kể cả checked exception, đều rollback.

Lưu ý: rollback rule chỉ quyết định số phận của transaction. Nó không ảnh hưởng tới việc exception có được ném tiếp hay không; exception vẫn lan ra ngoài như bình thường.

### 3.4 `readOnly`, isolation, timeout

**`readOnly = true`.** Spring đặt connection ở chế độ chỉ đọc, và Hibernate chuyển session sang chế độ chỉ đọc. Kết quả: **không chụp snapshot, không dirty checking, không flush**. Luồng đọc nhiều entity vì thế tốn ít bộ nhớ và CPU hơn. Nếu hệ thống có cấu hình định tuyến đọc/ghi, cờ này còn dùng được để chuyển truy vấn sang replica.

**`isolation`.** Mức cô lập của database cho transaction. Mặc định theo database; với PostgreSQL là Read Committed. Chi tiết các anomaly xem bài Isolation level.

**`timeout`.** Số giây tối đa của transaction. Cơ chế cụ thể:

1. Spring tính hạn chót ngay lúc bắt đầu transaction.
2. Mỗi câu lệnh JDBC (hoặc query JPA) được đặt query timeout bằng **thời gian còn lại** tới hạn chót.
3. Câu lệnh nào chạy quá hạn bị driver huỷ.

Nhưng thời gian ứng dụng làm việc **ngoài** database (gọi HTTP, tính toán) không bị ngắt giữa chừng. Nó chỉ bị phát hiện khi tới câu lệnh database tiếp theo.

Vì vậy, `timeout` bảo vệ database khỏi các câu lệnh chạy quá lâu. Nó **không** thay thế được timeout của lời gọi mạng.

### 3.5 Synchronization: việc chạy trước và sau commit

Mỗi transaction có một danh sách callback, gọi là *synchronization*, được gọi ở các thời điểm cố định. `@TransactionalEventListener` hoạt động dựa trên cơ chế này:

1. Gọi `publishEvent(new OrderPaid(...))` bên trong transaction **không** chạy listener ngay. Spring chỉ đăng ký một synchronization mang theo sự kiện.
2. Khi transaction kết thúc, synchronization gọi listener theo `phase` đã khai báo:
   - `BEFORE_COMMIT`: vẫn còn trong transaction; lỗi ở đây làm transaction rollback;
   - `AFTER_COMMIT` (mặc định): sau khi commit thành công;
   - `AFTER_ROLLBACK`: sau khi rollback;
   - `AFTER_COMPLETION`: sau khi kết thúc, dù commit hay rollback.
3. Nếu lúc phát sự kiện không có transaction nào đang chạy, listener **không** chạy, trừ khi khai báo `fallbackExecution = true`.

:::pitfall Ghi database trong listener AFTER_COMMIT bị mất âm thầm
Trong listener `AFTER_COMMIT`, transaction đã commit, nhưng tài nguyên của nó (connection, `EntityManager`) **vẫn còn gắn với thread**.

Code ghi database trong listener sẽ "tham gia" vào transaction đã kết thúc đó. Thay đổi **không bao giờ được commit**, và không có lỗi nào báo. Listener cần ghi database phải gọi một method `@Transactional(propagation = REQUIRES_NEW)` ở bean khác.
:::

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa lần lượt bốn sự cố của ShopNow, rồi chỉ cách kiểm chứng bằng log và test.

### 4.1 Log kiểm toán không bị rollback theo đơn

Log kiểm toán phải còn lại kể cả khi đơn lỗi. Vì vậy nó chạy trong một transaction riêng (`REQUIRES_NEW`), và nằm ở một **bean khác** để lời gọi đi qua proxy:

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

Hãy giữ phần chạy trong `REQUIRES_NEW` thật **ngắn**, ở đây chỉ một câu insert. Trong lúc nó chạy, transaction bên ngoài vẫn đang giữ connection của mình.

### 4.2 Không gọi cổng thanh toán bên trong transaction

Phiên bản lỗi gọi HTTP ngay trong transaction. Nó gây ra hai vấn đề:

- Thanh toán thành công nhưng ghi tồn kho lỗi sau đó: tiền đã trừ, mà đơn bị rollback.
- Cổng thanh toán chậm 10 giây: connection bị giữ suốt 10 giây đó.

```java
@Transactional
public Order placeOrder(CreateOrderRequest req) {
    Order order = orders.save(Order.from(req));
    payment.charge(order.id(), order.totalVnd());   // HTTP 10 s trong lúc giữ connection
    inventory.reserve(order);                        // lỗi -> rollback đơn, nhưng tiền đã trừ
    return order;
}
```

Phiên bản đúng tách luồng thành nhiều bước. Mỗi bước ghi database là một transaction ngắn riêng, và trạng thái của đơn phản ánh tiến trình xử lý:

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

Điều gì xảy ra nếu thanh toán thành công, nhưng bước ghi `PAID` lỗi (ví dụ mất kết nối database)?

- Đơn nằm ở trạng thái `PENDING`, kèm thông tin đủ để đối soát với cổng thanh toán.
- Một job định kỳ tìm các đơn `PENDING` quá lâu, hỏi lại cổng thanh toán, rồi hoàn tất đơn hoặc hoàn tiền.

Nhờ vậy không còn trường hợp "tiền mất, không có dấu vết".

Thêm một điều: cổng thanh toán nên được gọi kèm **idempotency key** (ví dụ mã đơn), để lần thử lại không trừ tiền hai lần.

### 4.3 Hành động sau khi commit: `@TransactionalEventListener`

Yêu cầu: chỉ gửi email xác nhận khi đơn **đã thật sự được ghi**. Cách làm: phát sự kiện bên trong transaction, và xử lý nó sau commit.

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

Nếu transaction rollback, handler không chạy, nên không có email sai.

Cách này có một giới hạn: nếu ứng dụng chết ngay sau commit, trước khi handler kịp chạy, email bị mất. Với những việc **bắt buộc phải xảy ra**, hãy dùng outbox (mục 4.4).

### 4.4 Gửi sự kiện Kafka chắc chắn: transactional outbox

Ý tưởng của outbox gồm hai phần:

1. Ghi sự kiện vào bảng `outbox_events` **trong cùng transaction** với dữ liệu nghiệp vụ.
2. Một tiến trình riêng đọc bảng này và gửi sự kiện lên Kafka.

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

Kết quả: đơn và sự kiện cùng được ghi, hoặc cùng không được ghi.

Tiến trình gửi có thể gửi trùng: ví dụ gửi lên Kafka xong nhưng chết trước khi kịp đánh dấu `sent`. Vì vậy consumer phải **idempotent**, tức xử lý một sự kiện hai lần vẫn cho kết quả như một lần. Chi tiết về outbox và saga nằm ở chủ đề System Design.

### 4.5 Đọc log của transaction manager để xem chuyện gì thật sự xảy ra

Khi không chắc một method có chạy trong transaction không, hay propagation có tác dụng không, hãy bật log của transaction manager ở môi trường dev:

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

1. `Creating new transaction ... placeOrder`: proxy của `placeOrder` mở transaction T1.
2. `Suspending ... creating new transaction ... record`: `REQUIRES_NEW` của audit có tác dụng. Audit có `EntityManager` riêng (`2043`) và **commit** độc lập.
3. `Participating in existing transaction`: lời gọi `inventory.reserve` tham gia vào T1.
4. `Rolling back ... SessionImpl(1180)`: T1 bị rollback. Audit vẫn còn, đúng như thiết kế ở mục 4.1.

Nếu **không** thấy dòng `Creating new transaction` cho method bạn mong đợi, lời gọi đã không đi qua proxy. Nguyên nhân thường là self-invocation hoặc method `private` (xem bài AOP và proxy).

Nhớ tắt log này ở production, vì nó sinh rất nhiều dòng.

### 4.6 Test hành vi transaction

Các hành vi ở mục 4.1 và 4.3 cần được test tích hợp với database thật (Testcontainers). Quan trọng: **không** đánh dấu `@Transactional` ở class test. Nếu có, transaction của test sẽ bao trùm mọi thứ và che mất hành vi thật (xem bài Testing, mục 3.4).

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

Giá trị của hai test này:

- Test thứ nhất sẽ hỏng nếu ai đó bỏ `REQUIRES_NEW`, hoặc chuyển `record` vào cùng class với `placeOrder` (gây self-invocation).
- Test thứ hai khẳng định email được gửi sau khi commit.

Nên thêm một test cho chiều ngược lại của test thứ hai: làm `markPaid` thất bại sau khi đã phát sự kiện, rồi khẳng định `verifyNoInteractions(email)`. Test này chứng minh listener thật sự chờ commit.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều từng gây ra sự cố dữ liệu hoặc sự cố hiệu năng thật.

### 5.1 Annotation không có tác dụng

- **Triệu chứng:** khi có lỗi, dữ liệu vẫn được ghi một phần; log không thấy transaction nào.
- **Nguyên nhân:** một trong bốn khả năng: self-invocation (`this.method()`); method `private`/`final`; object không phải bean; hoặc code chạy trên thread khác.
- **Cách phát hiện:** đặt `logging.level.org.springframework.transaction.interceptor=trace` để in mỗi lần mở và đóng transaction.
- **Cách sửa:** gọi qua bean khác; dùng method public; hoặc dùng `TransactionTemplate`.

### 5.2 Checked exception không rollback

- **Triệu chứng:** method ném exception, nhưng một phần dữ liệu vẫn được commit.
- **Nguyên nhân:** exception là checked exception, và mặc định Spring commit với loại này.
- **Cách phát hiện:** log transaction manager ghi `Committing` thay vì `Rolling back` sau khi method ném exception.
- **Cách sửa:** định nghĩa exception nghiệp vụ là unchecked; hoặc khai báo `rollbackFor = Exception.class`.

### 5.3 Bắt exception rồi nhận `UnexpectedRollbackException`

- **Triệu chứng:** lỗi xuất hiện lúc commit, dù code đã "xử lý" exception.
- **Nguyên nhân:** một method con trong cùng transaction đã đánh dấu transaction là rollback-only (mục 3.3).
- **Cách phát hiện:** stack trace của `UnexpectedRollbackException` kèm thông báo "Transaction silently rolled back because it has been marked as rollback-only"; tìm `catch` bao quanh lời gọi tới một method `@Transactional` khác.
- **Cách sửa:** cho method con chạy `REQUIRES_NEW`, hoặc kiểm tra điều kiện trước để không phải ném exception. Đừng dùng exception làm luồng điều khiển bên trong transaction.

### 5.4 Transaction dài giữ connection

- **Triệu chứng:** lỗi `Connection is not available, request timed out after 30000ms` mỗi khi một hệ thống ngoài chậm; metric `hikaricp.connections.pending` tăng.
- **Nguyên nhân:** có việc chậm nằm bên trong transaction: gọi HTTP, gửi Kafka, xử lý file, `Thread.sleep`. Hoặc Open Session in View (OSIV) đang giữ connection suốt cả request.
- **Cách phát hiện:** metric `hikaricp.connections.usage` (thời gian giữ connection) cao bất thường; thread dump thấy thread đang giữ connection nhưng đứng chờ ở lời gọi HTTP.
- **Cách sửa:** chỉ đặt thao tác database trong transaction; gọi hệ thống ngoài ở bên ngoài; tắt OSIV.

:::pitfall REQUIRES_NEW dưới tải có thể tự khoá pool
Mỗi request cần một connection cho transaction bên ngoài, và thêm một connection nữa cho `REQUIRES_NEW`.

Giả sử pool có 10 connection và có 10 request đồng thời. Mỗi request đã giữ một connection và đang chờ connection thứ hai. Không ai trả connection, nên tất cả cùng chờ tới timeout.

Cách phòng tránh: dùng `REQUIRES_NEW` ít và ngắn; đặt pool đủ lớn so với số luồng có thể lồng nhau; hoặc ghi audit bất đồng bộ.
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

Các tín hiệu và cấu hình dưới đây giúp phát hiện vấn đề transaction trước khi chúng thành sự cố.

**Metric của connection pool** (HikariCP, qua Micrometer):

- `hikaricp.connections.active`: số connection đang được dùng;
- `hikaricp.connections.pending`: số thread đang chờ connection;
- `hikaricp.connections.usage`: thời gian giữ mỗi connection.

Thời gian giữ connection dài là dấu hiệu transaction đang chứa việc chậm.

**Log transaction khi điều tra.** Đặt `org.springframework.orm.jpa.JpaTransactionManager=debug` để in mỗi lần tạo, tham gia, tạm dừng, commit, rollback.

**Tắt Open Session in View.** Đặt `spring.jpa.open-in-view=false`. Spring Boot mặc định bật OSIV, và in cảnh báo về nó lúc khởi động.

**Timeout.** Đặt `timeout` cho các transaction có nguy cơ chạy lâu, và luôn đặt timeout cho lời gọi HTTP.

**Phía database.** Theo dõi các transaction mở lâu: trên PostgreSQL, xem `pg_stat_activity` với `state = 'idle in transaction'`. Đặt thêm `idle_in_transaction_session_timeout` để database tự cắt những transaction bị bỏ quên.

## 8. Góc phỏng vấn

`@Transactional` là chủ đề Spring được hỏi sâu nhất ở vòng phỏng vấn Senior.

:::interview "Propagation REQUIRED, REQUIRES_NEW, NESTED khác nhau thế nào? Khi nào cần REQUIRES_NEW?"
- **`REQUIRED`:** tham gia transaction đang có, hoặc mở mới nếu chưa có. Cha và con chung số phận.
- **`REQUIRES_NEW`:** tạm dừng transaction hiện có, mở một transaction độc lập trên connection khác. Commit và rollback riêng.
- **`NESTED`:** tạo savepoint trong cùng transaction; lỗi thì chỉ rollback về savepoint.

Ví dụ cần `REQUIRES_NEW`: log kiểm toán, hay ghi nhận lần thử thanh toán, phải còn lại kể cả khi đơn lỗi.

Điểm cộng: cảnh báo rằng `REQUIRES_NEW` cần thêm một connection và có thể tự khoá pool; và nó phải được gọi qua bean khác.
:::

:::interview "Gọi HTTP hoặc Kafka trong @Transactional có vấn đề gì?"
Có hai vấn đề:

1. **Tính đúng.** Transaction không rollback được tác động bên ngoài, như tiền đã trừ hay message đã gửi. Ngoài ra, message có thể được gửi đi trước khi dữ liệu kịp commit.
2. **Hiệu năng.** Connection bị giữ suốt thời gian chờ hệ thống ngoài, nên dễ cạn pool.

Cách làm đúng:

- tách thành các transaction ngắn, với trạng thái trung gian và cơ chế đối soát;
- dùng `@TransactionalEventListener(AFTER_COMMIT)` cho việc không quan trọng;
- dùng outbox cho sự kiện bắt buộc, kèm consumer idempotent.

Bị trừ điểm: "đặt `@Transactional` là rollback được hết".
:::

## Key takeaways

- `@Transactional` hoạt động qua proxy, gắn transaction với thread; lời gọi qua `this` hoặc từ thread khác không có transaction.
- `REQUIRED` cho cha con chung số phận; `REQUIRES_NEW` cho phần phải ghi độc lập, nhưng tốn thêm connection.
- Mặc định chỉ rollback với unchecked exception; bắt exception không xoá cờ rollback-only.
- Không gọi HTTP, Kafka bên trong transaction; dùng trạng thái trung gian, `AFTER_COMMIT` hoặc outbox.
- `readOnly = true` tắt dirty checking cho luồng đọc; tắt Open Session in View.
- Theo dõi thời gian giữ connection và số request chờ connection của HikariCP.
