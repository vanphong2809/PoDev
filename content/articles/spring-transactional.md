---
id: art-spring-transactional
slug: spring-transactional
title: "@Transactional từ A–Z: propagation, rollback rule và gọi hệ thống ngoài trong transaction"
summary: "Cách @Transactional hoạt động qua proxy và ThreadLocal, phân biệt REQUIRED/REQUIRES_NEW/NESTED, gỡ lỗi UnexpectedRollbackException, tách HTTP/Kafka ra khỏi transaction bằng Outbox và checklist review PR."
topic: spring
subtopic: "Transaction"
level: advanced
readTimeMin: 22
tags: [spring, transactional, propagation, rollback, isolation, transactional-event-listener, outbox]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-19, q-spring-20, q-spring-21]
relatedArticles: [spring-data-jpa-basics, spring-aop-proxy, spring-data-jpa-performance, spring-boot-production, spring-batch, spring-multi-tenancy, spring-jdbc-client, spring-application-events]
---

`@Transactional` nhìn như một công tắc bật/tắt transaction, nhưng đằng sau nó là proxy AOP, trạng thái gắn theo thread, quy tắc lan truyền giữa các bean và một connection database bị giữ suốt thời gian method chạy. Chỉ cần đặt sai chỗ hoặc hiểu nhầm cờ rollback, hệ thống lập tức dính những lỗi nặng nhất trên production: tiền khách đã bị trừ nhưng đơn không lưu, log kiểm toán biến mất khi đơn lỗi, hoặc cạn sạch HikariCP pool khi đối tác phản hồi chậm. Bài này mổ xẻ cơ chế thật của `@Transactional` để bạn thiết kế luồng dữ liệu an toàn và không còn đoán mò khi debug.

*(Đã quen cơ bản `@Transactional` và proxy? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 2–4 để xem sơ đồ `REQUIRES_NEW`, `UnexpectedRollbackException`, Outbox, vận hành production và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của @Transactional

### 1.1 Nỗi đau trong codebase: bốn sự cố trong một quý

Hãy nhìn một method đặt hàng rất quen tay ở **ShopNow**. Nhìn qua trông gọn gàng vì "đã có `@Transactional` lo hết", nhưng chính 18 dòng này đã gây ra bốn sự cố production chỉ trong một quý:

```java
// TRƯỚC KHI SỬA: gom hết DB, audit, voucher và HTTP thanh toán vào 1 @Transactional
@Service
public class OrderService {
    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        this.recordAudit("PLACE_ORDER_ATTEMPT", req.customerId()); // 1. self-invocation, mất khi rollback
        Order order = orders.save(Order.from(req));
        try {
            voucherService.redeem(req.voucherCode(), order);       // 2. bean con ném lỗi -> rollback-only
        } catch (VoucherExpiredException e) {
            log.warn("Bỏ qua voucher hết hạn {}", req.voucherCode());
        }
        paymentClient.charge(order.id(), order.totalVnd());        // 3. HTTP chậm 10s, giữ chết connection
        inventoryService.reserve(order);                           // 4. lỗi kho -> rollback đơn, tiền đã trừ!
        return order;
    }
}
```

Bốn hậu quả nổ lần lượt trên production:

- **Mất tiền, không có đơn:** cổng thanh toán đã trừ tiền khách ở dòng 13, nhưng `inventoryService.reserve()` lỗi ngay sau đó khiến đơn hàng bị rollback sạch.
- **Mất dấu vết kiểm toán:** khi đơn rollback, bản ghi audit cũng bị cuốn theo (thậm chí dù đã gắn `REQUIRES_NEW` lên `recordAudit`, lời gọi qua `this` vẫn bỏ qua proxy).
- **Lỗi lúc commit dù đã `try/catch`:** bắt `VoucherExpiredException` để đặt đơn không dùng voucher, nhưng tới cuối method Spring vẫn rollback và ném `UnexpectedRollbackException`.
- **Cạn connection pool:** giờ cao điểm cổng thanh toán chậm 10 giây; chỉ cần 10 request đặt hàng đồng thời giữ trọn 10 connection trong HikariCP là toàn bộ API khác — kể cả màn hình chỉ đọc — chết đứng với `Connection is not available`.

### 1.2 Bản chất và mô hình tư duy

**Transaction** là một nhóm thao tác database chạy theo nguyên tắc tất cả hoặc không: mọi thay đổi cùng được ghi (**commit**) hoặc cùng bị huỷ (**rollback**). Trong Spring, `@Transactional` không sửa code của bạn mà chạy qua một **AOP proxy** bọc ngoài bean (xem thêm [Spring AOP và proxy](spring-aop-proxy)).

Khi controller gọi `orderService.placeOrder()`, proxy chèn vào giữa để quản lý vòng đời transaction thông qua **Transaction Manager** (`JpaTransactionManager` khi dùng JPA, `DataSourceTransactionManager` khi chỉ dùng JDBC):

```text
Controller --> [Spring Proxy] -----------------------> OrderService
                1. Hỏi ThreadLocal có tx chưa?
                2. Mượn connection từ HikariCP, BEGIN
                3. Gọi method thật ------------------> Lưu DB...
                4. Trả về thường -> flush + COMMIT
                   RuntimeException -> ROLLBACK
                5. Trả connection về pool
```

Mọi trạng thái của transaction hiện tại (connection JDBC, `EntityManager`, cờ `readOnly`, tên transaction, danh sách callback đồng bộ) được `TransactionSynchronizationManager` lưu trong **`ThreadLocal`** của thread đang chạy. Nhờ `JpaTransactionManager` gắn luôn JDBC connection vào `ThreadLocal`, cả Spring Data JPA lẫn `JdbcClient`/`JdbcTemplate` gọi trong cùng method sẽ dùng chung một transaction.

Để tránh 90% lỗi production, chỉ cần khắc ghi hai giới hạn vật lý sau:

1. **Một transaction là một connection bị giữ suốt thời gian method chạy**, từ lúc proxy gọi `BEGIN` tới lúc `COMMIT`/`ROLLBACK`. Ngồi chờ HTTP 10 giây trong transaction nghĩa là khoá chết một connection trong 10 giây.
2. **Transaction chỉ bảo vệ đúng database đó.** Mọi tác động ra ngoài (tiền đã trừ ở cổng thanh toán, message đã đẩy lên Kafka, email đã gửi) đều không thể rollback.

Ngoài ra, vì trạng thái nằm trong `ThreadLocal`, mọi đoạn code nhảy sang thread khác (`@Async`, `CompletableFuture.supplyAsync`, `parallelStream`) đều **không** nằm trong transaction gốc. Và annotation đặt trên method luôn ghi đè annotation ở cấp class; bạn nên đặt `@Transactional` trên class cài đặt hoặc method `public` của nó thay vì đặt trên interface (kết quả đọc thuộc tính được Spring cache theo method nên không tốn chi phí reflection ở mỗi lần gọi).

## 2. Propagation: `REQUIRED`, `REQUIRES_NEW` và `NESTED`

**Propagation** (quy tắc lan truyền) quyết định proxy phải làm gì khi một method `@Transactional` được gọi trong lúc thread hiện tại đã có hoặc chưa có transaction.

### 2.1 Nỗi đau (Before): audit log biến mất khi đơn rollback

Trong đoạn code xấu ở Mục 1.1, `recordAudit()` được gọi bằng `this.recordAudit(...)` trong cùng `OrderService`, hoặc chạy chung `REQUIRED` với `placeOrder()`. Khi `inventoryService.reserve()` ném `OutOfStockException`, toàn bộ **physical transaction** (giao dịch thật trên một connection database) bị rollback, kéo luôn bản ghi audit xuống sông.

### 2.2 Bản chất 7 mức propagation và cơ chế `REQUIRES_NEW`

Spring định nghĩa 7 mức propagation, phân biệt rõ giữa **physical transaction** (một `BEGIN ... COMMIT` thật trên connection) và **logical transaction** (phạm vi của từng method `@Transactional` tham gia vào đó):

| Propagation | Khi đã có transaction | Khi chưa có transaction |
|---|---|---|
| **`REQUIRED`** *(mặc định)* | Tham gia transaction hiện có | Mở transaction mới |
| **`REQUIRES_NEW`** | **Tạm dừng** tx cũ, mở tx mới độc lập (mượn connection thứ 2) | Mở transaction mới |
| **`NESTED`** | Tạo **savepoint** trong cùng tx; lỗi thì rollback về savepoint | Mở transaction mới |
| `SUPPORTS` | Tham gia transaction hiện có | Chạy không transaction |
| `NOT_SUPPORTED` | Tạm dừng tx cũ, chạy không transaction | Chạy không transaction |
| `MANDATORY` | Tham gia transaction hiện có | Ném `IllegalTransactionStateException` |
| `NEVER` | Ném `IllegalTransactionStateException` | Chạy không transaction |

Hình dung nhanh cách 3 mức quan trọng nhất xếp chồng nhau theo thời gian:

```text
REQUIRED:      [========== T1 (1 conn) ==========]  cha con chung so phan
                   [--- method con ---]

REQUIRES_NEW:  [=== T1 ===] tam dung  [=== T1 ===]  2 conn, commit doc lap
                           [== T2 ==]

NESTED:        [==== T1 ====|sp|== con ==|=======]  1 conn, loi -> ve sp
```

Sơ đồ luồng dưới đây cho thấy chính xác điều xảy ra khi `OrderService.placeOrder()` (`REQUIRED`) gọi sang `AuditLogService.record()` (`REQUIRES_NEW`, ở bean riêng) rồi gặp lỗi tồn kho sau đó:

```flow
title: REQUIRED gọi REQUIRES_NEW qua bean riêng: audit sống sót khi đơn rollback
actors: OrderService, TxManager, AuditLogService, HikariCP / DB
OrderService -> TxManager: placeOrder() [REQUIRED] | Proxy mở T1.
TxManager -> HikariCP / DB: mượn Conn #1, BEGIN T1
OrderService -> AuditLogService: audit.record() [REQUIRES_NEW] | Gọi qua bean khác để đi qua proxy.
TxManager -> TxManager: tạm dừng T1 (giữ nguyên Conn #1)
TxManager -> HikariCP / DB: mượn Conn #2, BEGIN T2 | Cần thêm 1 connection thứ hai!
AuditLogService -> HikariCP / DB: INSERT audit_entries trên Conn #2
TxManager -> HikariCP / DB: COMMIT T2, trả Conn #2 về pool | Audit đã ghi bền xuống DB.
TxManager -> TxManager: khôi phục T1 trên Conn #1
OrderService -x TxManager: inventory.reserve() ném OutOfStockException
TxManager -> HikariCP / DB: ROLLBACK T1, trả Conn #1 về pool | Đơn bị huỷ, bản ghi audit vẫn còn.
```

### 2.3 Refactor thực tế (After) và cách kiểm chứng bằng log

Để `REQUIRES_NEW` thực sự chạy trên transaction độc lập, bắt buộc tách `AuditLogService` thành một **bean riêng** và giữ thao tác bên trong thật ngắn (chỉ một câu `INSERT`):

```java
// SAU KHI SỬA: tách bean riêng để lời gọi đi qua proxy
@Service
public class AuditLogService {
    private final AuditRepository audits;

    public AuditLogService(AuditRepository audits) {
        this.audits = audits;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String action, Long customerId, String detail) {
        audits.save(new AuditEntry(action, customerId, detail, Instant.now()));
    }
}

@Service
public class OrderService {
    private final AuditLogService audit;
    private final OrderRepository orders;
    private final InventoryService inventory;

    // constructor injection ...

    @Transactional
    public Order placeOrder(CreateOrderRequest req) {
        audit.record("PLACE_ORDER_ATTEMPT", req.customerId(), req.skuSummary());
        Order order = orders.save(Order.from(req));
        inventory.reserve(order); // lỗi ở đây -> đơn rollback, audit đã commit vẫn còn
        return order;
    }
}
```

Hai lưu ý kỹ thuật rất hay bị bỏ sót khi dùng `REQUIRES_NEW` và `NESTED`:

- **Tầm nhìn dữ liệu và tranh chấp khoá của `REQUIRES_NEW`:** vì T2 chạy trên connection khác, ở mức cô lập mặc định (`READ COMMITTED`), T2 **không nhìn thấy** dữ liệu chưa commit của T1. Nếu T2 lại `UPDATE` cùng dòng mà T1 đang khoá, hai transaction trên cùng một thread sẽ tự deadlock với chính nó!
- **Giới hạn của `NESTED`:** `NESTED` dùng JDBC **savepoint** trên cùng một connection (không tốn connection thứ 2), chạy đầy đủ với `DataSourceTransactionManager` (JDBC), nhưng bị hạn chế với `JpaTransactionManager`/Hibernate (Hibernate không mặc định hỗ trợ rollback trạng thái persistence context về savepoint).

Để không đoán mò proxy có chạy hay không, hãy bật log transaction ở môi trường dev:

```yaml
logging:
  level:
    org.springframework.orm.jpa.JpaTransactionManager: DEBUG
```

Đọc log của một lần `placeOrder()` lỗi tồn kho sẽ thấy rõ hai `EntityManager` tách biệt:

```text
Creating new transaction [OrderService.placeOrder]: PROPAGATION_REQUIRED
Opened new EntityManager [SessionImpl(1180)] for JPA transaction
Suspending current transaction, creating new [AuditLogService.record]
Committing JPA transaction on EntityManager [SessionImpl(2043)]
Resuming suspended transaction after completion of inner transaction
Participating in existing transaction
Rolling back JPA transaction on EntityManager [SessionImpl(1180)]
```

Nếu không thấy dòng `Suspending current transaction`, chắc chắn lời gọi đã không đi qua proxy (self-invocation hoặc method `private`). Nhớ tắt log `DEBUG` này ở production vì lượng log rất lớn.

:::pitfall `REQUIRES_NEW` dưới tải cao có thể tự khoá chết connection pool
Giả sử HikariCP có `maximum-pool-size: 10` và có đúng 10 request đặt hàng chạy đồng thời. Cả 10 request đều mở T1 và giữ trọn 10 connection, rồi cùng gọi `REQUIRES_NEW` để xin connection thứ 2. Không thread nào chịu nhả connection đầu tiên, nên cả 10 thread đứng chờ nhau cho tới khi nổ `Connection is not available`! Cách phòng tránh: chỉ dùng `REQUIRES_NEW` cho thao tác cực ngắn, cấu hình pool lớn hơn mức song song tối đa có lồng nhau, hoặc đẩy ghi audit sang luồng bất đồng bộ (queue/async).
:::

## 3. Rollback rule và `UnexpectedRollbackException`

### 3.1 Nỗi đau (Before): đã `catch` exception mà vẫn vỡ lúc commit

Ở đoạn code xấu Mục 1.1, `placeOrder()` gọi `voucherService.redeem()` (cũng gắn `@Transactional` mặc định `REQUIRED`). Khi voucher hết hạn, `redeem()` ném `VoucherExpiredException` (một `RuntimeException`). `placeOrder()` bắt exception đó để tiếp tục tạo đơn không giảm giá — tưởng chạy êm, nhưng tới cuối hàm lại văng `UnexpectedRollbackException`.

### 3.2 Quy tắc rollback mặc định và cơ chế cờ `rollback-only`

Kế thừa quy ước từ EJB, mặc định Spring áp dụng quy tắc:

- **Rollback** khi gặp `RuntimeException` và `Error` (unchecked).
- **Commit** khi gặp **checked exception** (như `IOException`, `SQLException`), vì Spring coi đó là tình huống nghiệp vụ có chủ đích mà caller sẽ xử lý.

Bạn đổi quy tắc bằng `rollbackFor` và `noRollbackFor`. Khi khai báo cả hai (ví dụ `@Transactional(rollbackFor = Exception.class, noRollbackFor = VoucherExpiredException.class)`), Spring chọn quy tắc **khớp gần nhất** trong cây kế thừa của exception thực tế. Lưu ý rollback rule chỉ quyết định commit hay rollback — exception vẫn được ném tiếp ra ngoài bình thường.

Còn lý do `try/catch` không cứu được transaction khi gọi bean con nằm ở cờ **rollback-only**. Sơ đồ dưới đây theo dõi đúng 7 bước gây ra `UnexpectedRollbackException`:

```flow
title: Bắt exception từ bean con (REQUIRED) vẫn gây UnexpectedRollbackException
actors: Proxy OrderService, OrderService, Proxy VoucherService, DB (Conn #1)
Proxy OrderService -> DB (Conn #1): BEGIN T1 | Proxy cha mở physical tx T1.
Proxy OrderService -> OrderService: gọi placeOrder()
OrderService -> Proxy VoucherService: redeem(voucherCode) | Tham gia T1 (REQUIRED).
Proxy VoucherService -x Proxy VoucherService: VoucherExpiredException (unchecked) | Khớp rollback rule.
Proxy VoucherService -> Proxy VoucherService: đánh dấu T1 là rollback-only | Không phải chủ T1 nên chỉ bật cờ.
Proxy VoucherService -x OrderService: ném tiếp VoucherExpiredException
OrderService -> OrderService: catch exception, log warn và chạy tiếp | Cờ rollback-only KHÔNG bị xoá!
OrderService --> Proxy OrderService: trả về order bình thường
Proxy OrderService -> DB (Conn #1): kiểm tra cờ trước commit -> ROLLBACK T1
Proxy OrderService -x OrderService: ném UnexpectedRollbackException | Báo caller: tưởng commit nhưng đã rollback.
```

Điểm mấu chốt: **bắt exception sau khi nó đã thoát qua proxy của bean con không hề xoá được cờ `rollback-only`**. Tương tự, nếu bạn nuốt exception ngay *bên trong* chính method mở transaction mà không ném lại, proxy sẽ không hề biết có lỗi và hồn nhiên commit dữ liệu ghi dở. Trường hợp muốn chủ động huỷ transaction mà vẫn trả về giá trị bình thường (không ném exception), bạn có thể gọi `TransactionAspectSupport.currentTransactionStatus().setRollbackOnly()`.

### 3.3 Refactor (After) và các thuộc tính `readOnly`, `isolation`, `timeout`

Để lỗi voucher không kéo sập đơn hàng, đừng dùng exception làm luồng điều khiển giữa hai bean `@Transactional(REQUIRED)`. Thay bằng kiểm tra điều kiện trước và trả về `Optional`/kết quả tường minh (hoặc đặt `redeem` ở `REQUIRES_NEW` nếu thật sự cần ghi độc lập):

```java
// SAU KHI SỬA: trả kết quả tường minh thay vì ném unchecked exception làm luồng điều khiển
@Service
public class VoucherService {
    @Transactional(readOnly = true)
    public Optional<Discount> tryApply(String voucherCode, Order order) {
        return vouchers.findActiveByCode(voucherCode)
                .filter(v -> v.isValidFor(order))
                .map(v -> v.computeDiscount(order));
    }
}
```

Với các exception nghiệp vụ bắt buộc phải rollback, luôn kế thừa `RuntimeException`. Chỉ khi phải làm việc với thư viện cũ ném checked exception, mới khai báo `@Transactional(rollbackFor = Exception.class)`.

Ba thuộc tính quan trọng còn lại trên `@Transactional` mà Senior cần dùng chuẩn:

- **`readOnly = true`:** Spring đặt connection ở chế độ chỉ đọc và Hibernate chuyển session sang read-only — **không chụp snapshot, không dirty checking, không flush**. Luồng đọc danh sách lớn tiết kiệm đáng kể CPU và heap, đồng thời cho phép routing `DataSource` đẩy truy vấn sang read replica.
- **`isolation`:** mức cô lập giữa các transaction (mặc định `Isolation.DEFAULT` theo database; PostgreSQL là `READ COMMITTED`, xem chi tiết ở [Isolation level trong database](database-isolation-levels)).
- **`timeout`:** giới hạn số giây tối đa của transaction. Spring tính hạn chót ngay lúc mở transaction và gán JDBC query timeout cho từng câu SQL bằng thời gian còn lại. **Lưu ý:** `timeout` chỉ ngắt câu lệnh database chạy quá lâu; nó **không** ngắt giữa chừng một lời gọi HTTP hay vòng lặp CPU — chỉ khi chạy tới câu SQL kế tiếp Spring mới phát hiện đã quá hạn.

## 4. Tích hợp hệ thống ngoài: tách transaction, `AFTER_COMMIT` và Outbox

### 4.1 Nỗi đau (Before) và nguyên tắc tách ranh giới

Quay lại lỗi số 1 và số 4 ở Mục 1.1: gọi `paymentClient.charge()` hoặc `kafkaTemplate.send()` bên trong `@Transactional` luôn vỡ ở hai trục cùng lúc — **tính đúng** (tiền đã trừ hoặc message đã đi nhưng DB sau đó rollback, hoặc consumer đọc message trước khi DB kịp commit) và **hiệu năng** (giữ connection suốt thời gian chờ mạng).

Giải pháp đúng là **tách luồng thành các transaction ngắn xoay quanh trạng thái trung gian** và không dùng giao dịch phân tán (XA/2PC) giữa DB với HTTP/Kafka vì nặng, chậm và hầu hết cổng thanh toán/Kafka không hỗ trợ. Sơ đồ dưới đây mô tả luồng đặt hàng và thanh toán chuẩn trên production:

```flow
title: Tách HTTP thanh toán khỏi transaction bằng trạng thái trung gian
actors: OrderFacade, OrderTxService, PaymentGateway, Database
OrderFacade -> OrderTxService: createPending(req) [TX1] | Mở tx ngắn.
OrderTxService -> Database: INSERT order(PENDING) + trừ kho -> COMMIT | Trả connection ngay (< 20ms).
OrderFacade -> PaymentGateway: charge(orderId, total, idempotencyKey) | Gọi HTTP NGOÀI tx, có timeout cứng.
PaymentGateway --> OrderFacade: PaymentResult(SUCCESS, ref)
OrderFacade -> OrderTxService: markPaid(orderId, ref) [TX2] | Mở tx ngắn thứ hai.
OrderTxService -> Database: UPDATE order=PAID + INSERT outbox -> COMMIT | Đơn và sự kiện cùng bền vững.
note: Nếu TX2 lỗi mạng sau khi đã charge -> job đối soát quét đơn PENDING quá hạn để hỏi lại cổng thanh toán
```

### 4.2 Refactor (After): tách TX, `@TransactionalEventListener` và Outbox

`OrderFacade` không gắn `@Transactional`; nó điều phối các transaction ngắn nằm trong `OrderTxService` và gọi cổng thanh toán ở giữa với `idempotencyKey` (mã đơn) để retry không trừ tiền hai lần:

```java
// SAU KHI SỬA: không gắn @Transactional ở tầng điều phối có gọi HTTP
@Service
public class OrderFacade {
    private final OrderTxService orderTx;
    private final PaymentClient payment;

    public OrderFacade(OrderTxService orderTx, PaymentClient payment) {
        this.orderTx = orderTx;
        this.payment = payment;
    }

    public Order placeOrder(CreateOrderRequest req) {
        Order order = orderTx.createPendingAndReserve(req); // TX1 ngắn: PENDING + giữ kho
        PaymentResult result = payment.charge(order.id(), order.totalVnd(), "ORD-" + order.id());
        if (result.success()) {
            return orderTx.markPaid(order.id(), result.transactionRef()); // TX2 ngắn: PAID
        }
        orderTx.cancelAndReleaseStock(order.id(), result.reason());       // TX3 ngắn: huỷ, trả kho
        throw new PaymentFailedException(order.id(), result.reason());
    }
}
```

Nếu bước `markPaid()` bị rớt mạng đúng lúc cổng thanh toán vừa trừ tiền xong, đơn vẫn còn nằm ở trạng thái `PENDING` với đầy đủ thông tin để một job đối soát định kỳ hỏi lại cổng thanh toán rồi hoàn tất đơn hoặc hoàn tiền — không còn cảnh "mất tiền không dấu vết".

Sau khi đơn chuyển sang `PAID`, cần làm hai việc: gửi email xác nhận (có thể chấp nhận mất hiếm hoi nếu pod crash đúng mili-giây sau commit) và phát sự kiện `OrderPaid` lên Kafka cho các service khác (bắt buộc không được mất).

**Với tác vụ phụ nhẹ như email — dùng `@TransactionalEventListener`:**
Bên trong transaction `markPaid()`, bạn gọi `events.publishEvent(new OrderPaid(...))`. Spring không chạy listener ngay mà đăng ký một **transaction synchronization** callback theo `phase`: `BEFORE_COMMIT` (lỗi làm rollback tx), `AFTER_COMMIT` (mặc định), `AFTER_ROLLBACK`, hoặc `AFTER_COMPLETION`. Nếu phát sự kiện ngoài transaction, listener sẽ không chạy trừ khi đặt `fallbackExecution = true`.

```java
@Component
class OrderPaidEmailListener {
    private final EmailService emailService;

    OrderPaidEmailListener(EmailService emailService) {
        this.emailService = emailService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderPaid(OrderPaid event) {
        emailService.sendPaymentConfirmation(event.orderId()); // chỉ chạy khi TX2 đã commit
    }
}
```

:::pitfall Ghi database trong listener `AFTER_COMMIT` bị mất âm thầm
Khi callback `AFTER_COMMIT` chạy, transaction đã commit nhưng tài nguyên cũ (connection, `EntityManager`) vẫn còn gắn trên `ThreadLocal` của thread đó. Nếu listener gọi `repository.save(...)` mà chỉ dùng `REQUIRED` mặc định, thay đổi bị đẩy vào transaction đã đóng và **không bao giờ được commit**, cũng không có exception nào báo! Mọi thao tác ghi DB trong `AFTER_COMMIT` bắt buộc gọi sang một bean khác gắn `@Transactional(propagation = Propagation.REQUIRES_NEW)` (hoặc chuyển sang Outbox).
:::

**Với sự kiện Kafka bắt buộc bền vững — dùng Transactional Outbox:**
Ghi sự kiện vào bảng `outbox_events` trong **cùng transaction** `markPaid()` để đơn hàng và sự kiện cùng commit hoặc cùng rollback. Một tiến trình relay (polling hoặc CDC như Debezium) đọc bảng này và đẩy lên Kafka:

```java
@Service
public class OrderTxService {
    @Transactional
    public Order markPaid(Long orderId, String ref) {
        Order order = orders.findById(orderId).orElseThrow();
        order.markPaid(ref);
        outbox.save(OutboxEvent.of("OrderPaid", order.id(), toJson(order))); // cùng commit
        events.publishEvent(new OrderPaid(order.id(), order.customerId()));
        return order;
    }
}

@Component
class OutboxRelay {
    @Scheduled(fixedDelay = 1000)
    void relay() { // với lưu lượng cao, thay polling bằng CDC (Debezium)
        for (OutboxEvent e : outbox.findUnsent(100)) {
            kafka.send("order-events", e.aggregateId(), e.payload()).join();
            outbox.markSent(e.id());
        }
    }
}
```

Do relay có thể crash sau khi gửi Kafka nhưng trước khi `markSent()`, cơ chế này đảm bảo **at-least-once**, nên consumer phía nhận bắt buộc phải **idempotent** (lưu `event_id` đã xử lý với `UNIQUE` constraint).

### 4.3 Integration test kiểm chứng hành vi transaction

Hành vi `REQUIRES_NEW` và `AFTER_COMMIT` không thể kiểm chứng bằng unit test mock. Hãy viết test tích hợp trên PostgreSQL thật (Testcontainers) và **tuyệt đối không gắn `@Transactional` lên class test** — nếu gắn, transaction của test sẽ trùm lên toàn bộ và che mất cơ chế commit thật:

```java
@SpringBootTest
@Import(TestcontainersConfig.class)
class OrderTransactionIT {
    @Autowired OrderService orderService;
    @Autowired OrderTxService orderTxService;
    @Autowired AuditRepository audits;
    @Autowired OrderRepository orders;
    @MockitoBean InventoryService inventory;
    @MockitoBean EmailService email;

    @Test
    void auditSurvivesWhenOrderRollsBack() {
        doThrow(new OutOfStockException("PHONE-X")).when(inventory).reserve(any());

        assertThatThrownBy(() -> orderService.placeOrder(sampleRequest(42L)))
                .isInstanceOf(OutOfStockException.class);

        assertThat(orders.findByCustomerId(42L)).isEmpty();
        assertThat(audits.findByCustomerId(42L))
                .extracting(AuditEntry::action)
                .containsExactly("PLACE_ORDER_ATTEMPT");
    }

    @Test
    void emailNotSentWhenMarkPaidRollsBack() {
        Order order = orderTxService.createPendingAndReserve(sampleRequest(43L));
        doThrow(new RuntimeException("DB fail")).when(outbox).save(any());

        assertThatThrownBy(() -> orderTxService.markPaid(order.id(), "VNP-999"));
        verifyNoInteractions(email); // chứng minh AFTER_COMMIT thật sự chờ commit
    }
}
```

Test đầu tiên sẽ đỏ ngay nếu ai đó vô tình gộp `AuditLogService` vào `OrderService` (self-invocation) hoặc xoá `REQUIRES_NEW`. Test thứ hai khoá chặt hành vi không gửi email giả khi transaction rollback.

## 5. Bẫy thường gặp và sự cố

### 5.1 `@Transactional` bị bỏ qua hoàn toàn (không mở transaction)

- **Triệu chứng:** Khi ném exception giữa chừng, các câu `INSERT`/`UPDATE` trước đó vẫn nằm trong database; log không có dấu vết mở transaction.
- **Nguyên nhân:** Một trong bốn nguyên nhân: gọi nội bộ qua `this.method()` (self-invocation), method là `private` hoặc `final` (CGLIB không override được), object được tạo bằng `new` thay vì lấy từ Spring container, hoặc code chạy trên thread khác (`@Async`, `CompletableFuture`).
- **Cách phát hiện:** Bật `logging.level.org.springframework.transaction.interceptor=TRACE` ở dev/test — không thấy dòng tạo/tham gia transaction trước khi vào method.
- **Cách sửa:** Tách method sang bean khác để gọi qua proxy, giữ method `public`, hoặc dùng `TransactionTemplate` cho các ranh giới transaction hẹp trong cùng class.

### 5.2 Checked exception không rollback hoặc nuốt exception trong transaction

- **Triệu chứng:** Method báo lỗi nhưng một phần dữ liệu vẫn bị ghi dở dang xuống database.
- **Nguyên nhân:** Exception ném ra là checked exception (mặc định Spring commit), hoặc code dùng `try/catch` log lỗi rồi không ném lại khiến proxy tưởng method thành công.
- **Cách phát hiện:** Log `JpaTransactionManager=DEBUG` ghi `Committing JPA transaction` ngay sau khi nghiệp vụ gặp lỗi.
- **Cách sửa:** Dùng unchecked exception (`extends RuntimeException`) cho lỗi nghiệp vụ; nếu buộc phải dùng checked exception thì thêm `rollbackFor = Exception.class`; không nuốt exception trong method `@Transactional` khi đã có thay đổi DB dở dang.

### 5.3 Bắt exception của bean con rồi dính `UnexpectedRollbackException`

- **Triệu chứng:** Code đã `try/catch` để xử lý êm lỗi từ service khác, nhưng khi thoát method cha lại văng `UnexpectedRollbackException: Transaction silently rolled back because it has been marked as rollback-only`.
- **Nguyên nhân:** Bean con chạy `REQUIRED` trong cùng physical transaction đã bật cờ `rollback-only` trước khi ném exception; `catch` ở cha không xoá được cờ này.
- **Cách phát hiện:** Stack trace nổ tại đúng dòng kết thúc method cha (proxy commit) thay vì dòng ném lỗi gốc; rà tìm khối `try/catch` bọc lời gọi sang bean `@Transactional` khác.
- **Cách sửa:** Không dùng exception làm luồng điều khiển (kiểm tra điều kiện và trả `Optional`/result object), hoặc chuyển bean con sang `REQUIRES_NEW` nếu nghiệp vụ thật sự cần tách giao dịch.

### 5.4 Transaction dài giữ connection gây cạn pool toàn service

- **Triệu chứng:** Khi một đối tác HTTP/Kafka phản hồi chậm, toàn bộ API của service (kể cả read-only) nổ `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
- **Nguyên nhân:** Gọi HTTP, gửi Kafka, xử lý file hoặc `Thread.sleep` nằm bên trong `@Transactional`, hoặc quên tắt Open Session in View (`spring.jpa.open-in-view=true` mặc định) làm giữ connection qua cả lúc serialize JSON.
- **Cách phát hiện:** Biểu đồ `hikaricp.connections.usage` tăng vọt theo độ trễ đối tác, `hikaricp.connections.pending > 0`; thread dump thấy nhiều thread đang đứng chờ ở socket HTTP trong khi giữ connection JDBC.
- **Cách sửa:** Đẩy toàn bộ I/O mạng ra ngoài transaction bằng mẫu trạng thái trung gian / `AFTER_COMMIT` / Outbox; tắt `spring.jpa.open-in-view=false`; đặt timeout cứng cho cả transaction lẫn HTTP client.

## 6. Trade-off và khi nào không dùng

**So sánh các cách quản lý transaction trong Spring:**

| Cách quản lý | Không áp dụng / Quá ít | Vừa đủ (mục tiêu) | Quá đà / Sai chỗ |
|---|---|---|---|
| **`@Transactional`** | Không dùng cho thao tác nhiều bước → dữ liệu nửa vời | Đặt ở tầng `@Service` cho luồng thuần DB ngắn | Đặt ở Controller, hoặc bọc luôn lời gọi HTTP/Kafka |
| **`TransactionTemplate`** | Bỏ qua rồi tự tiêm `@Lazy self` để né self-invocation | Dùng khi cần khoanh ranh giới tx hẹp trong 1 method | Thay toàn bộ `@Transactional` bằng code dài dòng |
| **JDBC thủ công** | — | Không cần trong Spring Boot | Tự gọi `setAutoCommit(false)` rất dễ rò connection |

**Chọn phương án tích hợp hệ thống ngoài:**

| Cách làm | Đảm bảo nhất quán | Độ phức tạp | Khi nào chọn |
|---|---|---|---|
| Gọi thẳng trong `@Transactional` | Kém (không rollback được, giữ connection) | Thấp | **Không bao giờ dùng** |
| `@TransactionalEventListener(AFTER_COMMIT)` | Chỉ chạy sau commit; mất nếu pod crash đúng lúc đó | Thấp | Email, push notification, invalidate cache phụ |
| **Transactional Outbox** | At-least-once chắc chắn (cùng commit với DB) | Trung bình | Sự kiện Kafka nghiệp vụ, đồng bộ microservice |
| Trạng thái trung gian + job đối soát | Không mất tiền, tự hồi phục khi lỗi giữa chừng | Trung bình | Cổng thanh toán, API đối tác bên ngoài |

**Khi nào KHÔNG đặt `@Transactional`:**
- **Tầng Controller:** kéo dài phạm vi transaction qua bước validation, serialize JSON và dễ gây rò connection.
- **Method điều phối chủ yếu gọi HTTP/RPC:** tách các bước ghi DB vào service con với transaction ngắn riêng lẻ.
- **Thao tác chỉ có một câu `SELECT` đơn giản không dùng lazy loading:** không nhất thiết mở transaction ghi; nếu đọc nhiều entity thì dùng `@Transactional(readOnly = true)`.

Cây quyết định nhanh khi thiết kế method chạm DB:

```text
Method có gọi HTTP / Kafka / gửi file?
  ├─ Có    -> KHÔNG bọc @Transactional; tách TX ngắn + Outbox/đối soát
  └─ Không -> Chỉ đọc?
       ├─ Có -> @Transactional(readOnly = true) (hoặc DTO query)
       └─ Không -> Cần commit độc lập khi cha rollback?
            ├─ Có    -> Bean riêng + REQUIRES_NEW (ngắn)
            └─ Không -> @Transactional (REQUIRED mặc định)
```

## 7. Vận hành production

Đừng đợi khách báo mất đơn mới kiểm tra transaction. Theo dõi bộ tín hiệu dưới đây trên Grafana/Prometheus:

- **Metric HikariCP (Micrometer):**
  - `hikaricp.connections.active`: số connection đang bị giữ.
  - `hikaricp.connections.pending`: số thread đang xếp hàng chờ connection — **alert ngay khi > 0 kéo dài vài giây**.
  - `hikaricp.connections.usage`: thời gian giữ mỗi connection (p95/p99 tăng cao là dấu hiệu chắc chắn có tác vụ chậm lọt vào transaction).
- **Tắt Open Session in View:** luôn đặt `spring.jpa.open-in-view=false` trong `application.yml` để tránh giữ connection ngoài tầng service.
- **Bảo vệ hai đầu bằng timeout:** đặt `timeout` trên các `@Transactional` có rủi ro chạy lâu, đặt timeout cứng cho mọi HTTP/Kafka client, và cấu hình ở PostgreSQL `idle_in_transaction_session_timeout` (ví dụ `30s`) để database tự cắt các session bị treo.
- **Chẩn đoán trên PostgreSQL:** truy vấn `pg_stat_activity` lọc `state = 'idle in transaction'` — nếu thấy nhiều session đứng `idle in transaction` vài giây trở lên, ứng dụng đang làm việc bên ngoài DB (thường là HTTP call) trong lúc giữ mở transaction.

## 8. Checklist khi Review PR

Dùng 6 điểm kiểm tra nhanh này cho mọi PR có gắn `@Transactional`:

- **Có lời gọi HTTP, Kafka, Redis chậm hay đọc file nào nằm trong `@Transactional` không?** Nếu có, yêu cầu tách ra ngoài bằng trạng thái trung gian, `AFTER_COMMIT` hoặc Outbox.
- **Có self-invocation (`this.method()`) hoặc đặt `@Transactional` trên method `private`/`final` không?** Đảm bảo lời gọi đi qua bean khác hoặc chuyển sang `TransactionTemplate`.
- **Có khối `try/catch` bọc lời gọi tới bean `@Transactional(REQUIRED)` khác không?** Kiểm tra nguy cơ `UnexpectedRollbackException` hoặc nuốt exception làm commit dữ liệu dở dang.
- **Có dùng `REQUIRES_NEW` trong luồng lưu lượng cao không?** Kiểm tra thao tác bên trong có đủ ngắn, có đụng chung dòng đang khoá với transaction ngoài không, và cỡ HikariCP pool có chịu nổi không.
- **Listener `@TransactionalEventListener(AFTER_COMMIT)` có gọi `save()` xuống DB không?** Nếu có, bắt buộc gọi qua bean có `REQUIRES_NEW` (hoặc chuyển sang Outbox).
- **Method chỉ đọc entity đã gắn `@Transactional(readOnly = true)` chưa?** Và test transaction có bỏ `@Transactional` ở cấp class test để kiểm chứng commit thật chưa?

## 9. Góc phỏng vấn

:::interview "Propagation `REQUIRED`, `REQUIRES_NEW`, `NESTED` khác nhau thế nào? Cho tình huống thật cần `REQUIRES_NEW`."
Trả lời gọn theo cơ chế physical transaction và connection:

- **`REQUIRED` (mặc định):** tham gia transaction đang có hoặc mở mới nếu chưa có; cha và con dùng chung 1 connection và chung số phận commit/rollback.
- **`REQUIRES_NEW`:** tạm dừng transaction cũ, mở transaction độc lập trên **connection thứ hai**; commit/rollback riêng biệt. Ví dụ thực tế: ghi bảng `audit_log` hoặc lịch sử lần thử thanh toán phải còn lại kể cả khi đơn hàng bị rollback.
- **`NESTED`:** tạo JDBC **savepoint** trong cùng 1 transaction/connection; con lỗi chỉ rollback về savepoint. Chạy tốt trên `DataSourceTransactionManager` (JDBC) nhưng hạn chế với JPA.

**Follow-up hay gặp:**
- *"Vì sao `REQUIRES_NEW` có thể làm cạn và tự khoá connection pool?"* → Mỗi request giữ 1 connection cho T1 rồi chờ thêm connection thứ 2 cho T2; khi số request đồng thời bằng kích thước pool, mọi thread đều giữ 1 và chờ 1 nên deadlock pool tới lúc timeout. Phải giữ `REQUIRES_NEW` cực ngắn, tính cỡ pool phù hợp hoặc ghi bất đồng bộ.
- *"`NESTED` khác `REQUIRES_NEW` ở đâu về connection và tầm nhìn dữ liệu?"* → `NESTED` dùng chung 1 connection nên thấy được dữ liệu chưa commit của cha và không có nguy cơ tự deadlock khoá dòng hay cạn pool; nhưng nếu cha rollback sau đó thì phần con của `NESTED` cũng bị rollback theo, còn `REQUIRES_NEW` đã commit độc lập nên vẫn còn.

**Bị trừ điểm:** gọi `REQUIRES_NEW` bằng `this` trong cùng class, không biết nó tốn thêm connection, hoặc lạm dụng `REQUIRES_NEW` cho mọi method.
:::

:::interview "Quy tắc rollback của `@Transactional` là gì? `UnexpectedRollbackException` xảy ra khi nào?"
- **Rollback rule:** mặc định Spring rollback với `RuntimeException` và `Error`, còn **commit với checked exception** (kế thừa quy ước EJB coi checked exception là kết quả nghiệp vụ có thể phục hồi). Tuỳ chỉnh bằng `rollbackFor`/`noRollbackFor` (chọn luật khớp gần nhất).
- **`UnexpectedRollbackException`:** xảy ra khi bean con (`REQUIRED`) ném unchecked exception khiến proxy của con đánh dấu physical transaction là `rollback-only`. Method cha `try/catch` exception đó rồi trả về bình thường, nhưng khi proxy cha cố commit, nó thấy cờ `rollback-only` nên rollback và ném `UnexpectedRollbackException`.

**Follow-up hay gặp:**
- *"Làm sao để lỗi voucher không làm hỏng transaction đặt đơn?"* → Kiểm tra điều kiện trước và trả `Optional`/result thay vì ném exception; hoặc tách phần ghi của voucher sang `REQUIRES_NEW` nếu thật sự độc lập.
- *"Nếu nuốt exception ngay trong method mở transaction thì sao?"* → Proxy không thấy exception thoát ra nên vẫn **commit** dữ liệu đang ghi dở — cực kỳ nguy hiểm.

**Bị trừ điểm:** nghĩ chỉ cần `try/catch` ở method cha là transaction sẽ commit được, hoặc nuốt exception trong `@Transactional`.
:::

:::interview "Gọi HTTP hoặc gửi Kafka bên trong `@Transactional` có vấn đề gì? Chọn `@TransactionalEventListener` hay Transactional Outbox?"
Có hai vấn đề nghiêm trọng:
1. **Tính đúng:** transaction không thể rollback tiền đã trừ ở cổng thanh toán hay message đã gửi lên Kafka; ngược lại consumer Kafka có thể đọc message trước khi DB kịp commit.
2. **Hiệu năng:** giữ connection HikariCP suốt thời gian chờ mạng, dễ làm cạn pool toàn hệ thống.

Cách xử lý chuẩn: tách thành các transaction ngắn xoay quanh trạng thái trung gian (`PENDING` → gọi HTTP ngoài tx có timeout + idempotency key → `PAID`/huỷ + job đối soát). Cho thông báo phụ không bắt buộc dùng `@TransactionalEventListener(AFTER_COMMIT)`; cho sự kiện nghiệp vụ bắt buộc dùng **Transactional Outbox** (lưu sự kiện cùng transaction với dữ liệu + relay/CDC + consumer idempotent).

**Follow-up hay gặp:**
- *"Nếu pod chết ngay sau khi commit DB thì `AFTER_COMMIT` listener có chạy không?"* → Không, sự kiện nằm trong bộ nhớ JVM nên bị mất; đó là lý do sự kiện quan trọng phải dùng Outbox.
- *"Polling bảng outbox và CDC (Debezium) khác nhau thế nào?"* → Polling dễ triển khai nhưng tạo tải query định kỳ và có độ trễ theo chu kỳ poll; CDC đọc trực tiếp WAL của PostgreSQL nên gần như real-time, không đánh tải query lên bảng outbox, đổi lại thêm hạ tầng vận hành Kafka Connect/Debezium.

**Bị trừ điểm:** trả lời "`@Transactional` rollback được cả lời gọi thanh toán/Kafka", hoặc quên nhắc consumer phải idempotent khi dùng Outbox.
:::

## Key takeaways

- `@Transactional` chạy qua proxy và lưu trạng thái trong `ThreadLocal`; lời gọi qua `this`, method `private`/`final` hay thread khác đều không có transaction.
- `REQUIRED` cho cha con chung số phận; `REQUIRES_NEW` mở transaction độc lập trên connection thứ hai nhưng cần giữ ngắn để tránh tự khoá connection pool.
- Mặc định Spring chỉ rollback với unchecked exception; `try/catch` exception từ bean con không xoá được cờ `rollback-only` và sẽ gây `UnexpectedRollbackException`.
- Tuyệt đối không gọi HTTP hay Kafka bên trong transaction; tách thành các transaction ngắn kết hợp trạng thái trung gian, `AFTER_COMMIT` hoặc Transactional Outbox.
- Gắn `@Transactional(readOnly = true)` cho luồng đọc để tắt dirty checking, luôn tắt OSIV (`open-in-view=false`) và theo dõi `hikaricp.connections.usage`/`pending`.
