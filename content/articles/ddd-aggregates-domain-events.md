---
id: art-ddd-aggregates-domain-events
slug: ddd-aggregates-domain-events
title: "DDD tactical phần 2: aggregate, ranh giới nhất quán và domain event"
summary: "Vẽ ranh giới aggregate theo bất biến thật, giữ quy tắc một transaction một aggregate, xử lý optimistic locking cho entity con, nối aggregate qua domain event và bù trừ, kèm case study điểm nóng flash sale."
topic: solid-clean
subtopic: "DDD"
level: expert
readTimeMin: 27
tags: [ddd, aggregate, domain-event, eventual-consistency, optimistic-locking, outbox, saga]
updatedAt: 2026-12-12
relatedQuestions: [q-solid-clean-06, q-solid-clean-28]
relatedArticles: [ddd-building-blocks, ddd-strategic-design, modular-monolith-spring-modulith, state-pattern, spring-data-jpa-relationships]
---

Aggregate là khái niệm khó nhất — và cũng quyết định trực tiếp hệ thống của bạn có trụ được dưới tải cao hay không — trong toàn bộ DDD tactical. Nó trả lời câu hỏi cốt lõi: **những dữ liệu nào phải nhất quán tức thì trong cùng một transaction, và dữ liệu nào nên tách ra để đồng bộ dần qua sự kiện**? Vẽ aggregate quá to, hệ thống nổ `OptimisticLockException` và deadlock liên tục; vẽ quá nhỏ mà thiếu cơ chế khoá đúng, bất biến bị phá âm thầm. Bài này đi thẳng vào cách chọn ranh giới, chống ghi đồng thời trên JPA/Hibernate, xử lý nhất quán cuối cùng kèm bù trừ và bài học production khi một aggregate trở thành điểm nóng flash sale.

*(Đã nắm 4 quy tắc Aggregate của Vaughn Vernon? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem bẫy `@Version` trên entity con, test tranh chấp `CyclicBarrier`, bù trừ qua sự kiện và case study flash sale.)*

## 1. Bài toán thực tế và bản chất của Aggregate & Domain Event

### 1.1 Ba sự cố production vì vẽ sai ranh giới nhất quán

Nhìn đoạn code đặt hàng rất phổ biến trong các hệ thống Spring Boot ban đầu — vừa gom entity quá lớn theo khoá ngoại DB, vừa sửa nhiều thực thể trong duy nhất một `@Transactional`:

```java
// TRƯỚC KHI THIẾT KẾ LẠI: 1 transaction khoá 4 bảng lớn và kéo theo cả cây Customer
@Entity
class Customer {
    @Id UUID id;
    @OneToMany(mappedBy = "customer") List<Order> orders; // collection không giới hạn!
    long loyaltyPoints;                                   // cộng điểm cũng khoá luôn Customer!
    @Version long version;
}

@Service
class CheckoutService {
    @Transactional
    public void placeOrder(CheckoutCmd cmd) {
        Customer customer = customers.findById(cmd.customerId()).orElseThrow();
        Order order = createOrder(customer, cmd.lines());
        for (var line : cmd.lines()) {
            StockItem item = stock.findBySkuForUpdate(line.sku()); // khoá nhiều SKU không theo thứ tự!
            item.deduct(line.qty());
        }
        customer.setLoyaltyPoints(customer.getLoyaltyPoints() + order.points());
        campaigns.incrementUsage(cmd.campaignId()); // khoá luôn dòng chiến dịch dùng chung!
        orders.save(order);
    }
}
```

Trong một quý ở **ShopNow**, kiểu thiết kế này kéo theo ba sự cố nghiêm trọng:

- **Aggregate quá lớn gây tranh chấp giả:** `Customer` ôm cả địa chỉ, danh sách đơn hàng, danh sách yêu thích và điểm thưởng. Giờ cao điểm, khách bấm đặt đơn mới đúng lúc job nền đang cộng điểm đơn cũ — cả hai cùng đụng `Customer.version`, một bên văng `OptimisticLockException`, khách nhận lỗi *"Vui lòng thử lại"*.
- **Deadlock từ transaction quá rộng:** hai đơn hàng cùng mua `(SKU-A, SKU-B)` nhưng theo thứ tự ngược nhau trong giỏ hàng. Transaction 1 khoá `SKU-A` chờ `SKU-B`, transaction 2 khoá `SKU-B` chờ `SKU-A` — PostgreSQL ném `deadlock detected` và huỷ một đơn.
- **Bất biến bị phá vì sửa song song entity con:** hai nhân viên CSKH mở cùng một đơn; người A đổi số lượng dòng hàng, người B áp mã giảm giá 10%. Cả hai đều lưu thành công mà không xung đột vì thay đổi trên `OrderLine` không làm tăng `@Version` của `Order`, khiến mã giảm giá tính sai trên số lượng cũ.

### 1.2 Bản chất, 4 quy tắc Vaughn Vernon và mô hình tư duy

- **Aggregate** là một cụm entity và value object được coi là **một đơn vị nhất quán tức thì** (*transactional consistency*): mọi bất biến bên trong cụm luôn đúng sau mỗi transaction. Cụm chỉ có duy nhất một **Aggregate Root** làm cửa vào; mọi thay đổi đều đi qua root và cả cụm được nạp/lưu nguyên khối. Đồng thời, aggregate cũng chính là **ranh giới khoá và ranh giới transaction**.
- **Domain Event** là đối tượng bất biến ghi nhận **điều đã xảy ra trong nghiệp vụ** (đặt tên thì quá khứ: `OrderPlaced`, `StockReserved`, `OrderCancelled`). Nó là sợi dây nối các aggregate lại với nhau **ngoài ranh giới transaction** theo kiểu **nhất quán cuối cùng** (*eventual consistency*).

```text
 Aggregate Order (Tx 1)               Aggregate StockItem (Tx 2)
 +---------------------------+        +-------------------------+
 | [Order] (Root, @Version)  |        | [StockItem: SKU-1] Root |
 |   +-- OrderLine x N (<=50)|        |   onHand, reserved      |
 | Invariant: total==sum     |        | Invariant: res<=onHand  |
 +---------------------------+        +-------------------------+
              |                                    ^
              +-- Domain Event: OrderPlaced -------+
                  (nhất quán cuối cùng sau commit)
 * Tham chiếu aggregate khác chỉ bằng ID (customerId, sku)
```

**Bốn quy tắc thiết kế Aggregate** (Vaughn Vernon, *Effective Aggregate Design*):

1. **Bảo vệ bất biến thật (*true invariant*) bên trong ranh giới:** chỉ gom vào cùng một aggregate những dữ liệu bắt buộc phải khớp nhau **ngay lập tức** sau mỗi commit.
2. **Giữ aggregate nhỏ:** mặc định một aggregate chỉ gồm root và vài value object; chỉ thêm entity con khi có bất biến bắt buộc ràng buộc chúng với root.
3. **Tham chiếu aggregate khác bằng định danh (ID):** `Order` giữ `CustomerId` và `Sku`, **không** giữ `@ManyToOne Customer` hay `@ManyToOne Product`. Quy tắc này cắt đứt việc nạp dây chuyền và ngăn bạn vô tình sửa aggregate khác trong cùng transaction.
4. **Dùng nhất quán cuối cùng bên ngoài ranh giới:** khi thay đổi ở aggregate A cần tác động sang aggregate B, phát domain event từ A để B xử lý ở transaction riêng.

**Mô hình tư duy nhanh:** đứng trước bất kỳ luật nghiệp vụ nào, hỏi chuyên gia nghiệp vụ đúng hai câu: *"Luật này đụng tới những dữ liệu nào?"* và *"Nếu hai dữ liệu đó lệch nhau trong vài giây rồi tự khớp lại (hoặc bù trừ nếu lỗi), doanh nghiệp có chấp nhận không?"*. Nếu **không bao giờ chấp nhận** (tổng tiền đơn lệch tổng dòng) → cùng một aggregate. Nếu **chấp nhận được** (điểm thưởng cộng chậm 10 giây, tồn kho xác nhận sau vài trăm mili-giây) → tách aggregate và nối bằng domain event.

## 2. Thiết kế ranh giới Aggregate và chống ghi đồng thời

### 2.1 Từ quy trình 5 bước tới 4 aggregate nhỏ gọn

Áp dụng câu hỏi tư duy ở trên cho luồng đặt hàng của ShopNow:

1. **Liệt kê luật nghiệp vụ:** tổng tiền bằng tổng dòng hàng; tối đa 50 dòng/đơn; không sửa dòng khi đã thanh toán; không bán vượt tồn kho (`reserved <= onHand`); khách đặt đơn thành công được cộng điểm thưởng.
2. **Xác định dữ liệu & mức chịu đựng trễ:** ba luật đầu chỉ đụng `Order` và `OrderLine`, tuyệt đối không được lệch dù 1 mili-giây → gom chung vào aggregate `Order`. Tồn kho của từng sản phẩm là bất biến riêng theo từng SKU (`StockItem`). Điểm thưởng cộng chậm vài giây hoàn toàn chấp nhận được → tách thành `LoyaltyAccount` riêng khỏi `Customer`.
3. **Loại bỏ collection không giới hạn:** `Customer` tuyệt đối **không** chứa `List<Order>` (khách mua 3.000 đơn trong 5 năm sẽ làm vỡ RAM/DB mỗi lần tải). Danh sách đơn của khách là một truy vấn đọc (`OrderQueries.ordersOf(customerId, pageable)`), không phải field của aggregate. (Kiểm tra mọi `@OneToMany` trong dự án: `Order.lines` có trần nghiệp vụ 50 dòng thì ổn; `Customer.orders` không có trần thì phải cắt.)

Kết quả sau khi thiết kế lại thành các aggregate nhỏ, chỉ tham chiếu nhau bằng ID và đều có `@Version`:

```java
@Entity
@Table(name = "orders")
public class Order extends AbstractAggregateRoot<Order> {
    @Id private UUID id;
    @Embedded private CustomerRef customer; // chỉ ID + snapshot tên, không @ManyToOne
    @Enumerated(EnumType.STRING) private OrderStatus status;
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<OrderLine> lines = new ArrayList<>();
    private long totalAmount;               // luôn tính lại từ lines; không có setter
    @Version private long version;
    protected Order() {}
}

@Entity
@Table(name = "stock_items")
public class StockItem {                    // 1 aggregate cho từng SKU -> không khoá chéo
    @Id private String sku;
    private int onHand;
    private int reserved;
    @Version private long version;
}

@Entity
@Table(name = "loyalty_accounts")
public class LoyaltyAccount {               // tách khỏi Customer -> không tranh chấp đặt đơn
    @Id private UUID customerId;
    private long points;
    @Version private long version;
}
```

### 2.2 Optimistic Locking trên Root và bẫy Hibernate khi chỉ đổi Entity con

Khi aggregate root có `@Version`, mỗi lệnh `UPDATE` của Hibernate tự gắn `WHERE id = ? AND version = ?`. Nếu hai người cùng sửa một đơn, người lưu sau nhận 0 dòng cập nhật và nhận `ObjectOptimisticLockingFailureException`:

```flow
title: Optimistic Locking trên Root chặn ghi đè khi 2 nhân viên sửa cùng đơn
actors: Nhân viên A, Order #1001 (v7), Nhân viên B, Database
Nhân viên A -> Order #1001 (v7): tải đơn (v7), đổi số lượng dòng 2
Nhân viên B -> Order #1001 (v7): tải đơn (v7), áp mã giảm giá 10% | Đọc trên số lượng cũ.
Nhân viên A -> Database: UPDATE orders SET version=8 ... WHERE id=1001 AND version=7 | Cập nhật cả dòng hàng trong 1 tx.
Database --> Nhân viên A: 1 row updated (thành công)
Nhân viên B -> Database: UPDATE orders SET version=8 ... WHERE id=1001 AND version=7
Database -x Nhân viên B: 0 rows -> OptimisticLockException | Version đã là 8.
Nhân viên B -> Order #1001 (v7): tải lại v8, tính lại giảm giá trên số lượng mới | Bất biến được giữ trọn.
```

**Bẫy cực kỳ nguy hiểm trong JPA/Hibernate:** với quan hệ hai chiều chuẩn `@OneToMany(mappedBy = "order")`, bảng `orders` không sở hữu khoá ngoại. Vì vậy, nếu nhân viên A chỉ sửa một cột trên `OrderLine` (entity con) mà **không đổi field nào trên bảng `orders` (root)**, Hibernate sẽ chỉ `UPDATE order_lines` và **KHÔNG tăng `version` của `Order`**. Khoá phiên bản lúc đó hoàn toàn vô tác dụng!

Hai cách khắc phục chắc chắn:

1. **Ép tăng version khi nạp aggregate để ghi bằng `LockModeType.OPTIMISTIC_FORCE_INCREMENT`:** Hibernate chắc chắn sinh lệnh tăng `version` của root khi commit kể cả khi chỉ entity con thay đổi.
2. **Để mọi thao tác trên con đều cập nhật một field trên root** (ví dụ `this.totalAmount = computeTotal()` hoặc `updatedAt`). Tuy nhiên cách 1 an toàn hơn khi không chắc 100% thao tác đều đụng field của root.

```java
public interface OrderRepository extends Repository<Order, UUID> {
    @Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)
    @EntityGraph(attributePaths = "lines")
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findForUpdate(UUID id); // dùng cho mọi use case sửa đơn

    @EntityGraph(attributePaths = "lines")
    Optional<Order> findById(UUID id);

    Order save(Order order);
}
```

**Xử lý khi gặp `ObjectOptimisticLockingFailureException`:**
- **Tác nhân là người dùng trên UI:** trả HTTP `409 Conflict` kèm dữ liệu mới để người dùng tự quyết định — không tự retry ngầm vì có thể áp nhầm thao tác lên trạng thái đã đổi.
- **Tác nhân là hệ thống (event listener, job nền):** retry tự động vài lần với exponential backoff ngẫu nhiên bằng `@Retryable` (Spring Retry). **Chú ý bẫy proxy Spring:** `@Retryable` bắt buộc phải bọc **bên ngoài** `@Transactional` để mỗi lần thử lại mở một transaction mới và nạp lại dữ liệu mới nhất từ DB (nên đặt `@Retryable` ở một bean bao ngoài hoặc kiểm tra rõ `@Order` của advisor):

```java
@Component
class LoyaltyRetryFacade {
    private final LoyaltyUpdater updater;

    LoyaltyRetryFacade(LoyaltyUpdater updater) {
        this.updater = updater;
    }

    @Retryable(
        retryFor = ObjectOptimisticLockingFailureException.class,
        maxAttempts = 4,
        backoff = @Backoff(delay = 50, multiplier = 2, random = true))
    public void addPointsWithRetry(UUID customerId, long points, UUID sourceOrderId) {
        updater.addPoints(customerId, points, sourceOrderId); // method này gắn @Transactional
    }
}
```

### 2.3 Kiểm chứng bất biến đồng thời bằng Testcontainers và `CyclicBarrier`

Đừng đoán xem `@Version` đã hoạt động trên entity con chưa — hãy viết test tranh chấp thật trên PostgreSQL bằng Testcontainers để bắn hai thread chạm vào cùng một đơn tại đúng một thời điểm:

```java
@Test
void concurrentLineEditsOnSameOrderMustConflict() throws Exception {
    UUID orderId = givenPlacedOrderWithTwoLines();
    CyclicBarrier barrier = new CyclicBarrier(2);
    Callable<Boolean> editLine1 = () -> { barrier.await(); return tryChangeQty(orderId, 0, 3); };
    Callable<Boolean> editLine2 = () -> { barrier.await(); return tryChangeQty(orderId, 1, 5); };

    try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
        List<Future<Boolean>> results = pool.invokeAll(List.of(editLine1, editLine2));
        long succeeded = results.stream().filter(this::uncheckedGet).count();
        assertThat(succeeded).isEqualTo(1); // bắt buộc đúng 1 thread thắng, 1 thread dính optimistic lock
    }
}
```

Nếu bài test này trả về `succeeded == 2`, chắc chắn `version` của `Order` chưa được tăng khi chỉ sửa `OrderLine` (xem lại `OPTIMISTIC_FORCE_INCREMENT`).

## 3. Domain Event, nhất quán cuối cùng và bù trừ giữa nhiều Aggregate

### 3.1 Phát Domain Event từ Aggregate và phân biệt với Integration Event

Quy tắc **"một transaction chỉ sửa một aggregate"** giúp giữ khoá hẹp, tránh deadlock, giảm thời gian giữ DB connection và giữ đường tách microservice sau này. Khi một nghiệp vụ cần chạm sang aggregate thứ hai, aggregate đầu tiên đăng ký **Domain Event** trong method hành vi của nó, rồi `AbstractAggregateRoot` của Spring Data sẽ tự phát sự kiện qua `ApplicationEventPublisher` đúng lúc gọi `repository.save(order)`:

```java
public static Order place(CustomerRef customer, List<NewLine> newLines, Clock clock) {
    if (newLines.isEmpty()) {
        throw new EmptyOrderException();
    }
    Order order = new Order(UUID.randomUUID(), customer, OrderStatus.PENDING_STOCK);
    newLines.forEach(order::addLineInternal);
    order.totalAmount = order.computeTotal();
    order.registerEvent(new OrderPlaced(
        order.id, customer.id(), order.lineSnapshots(), order.totalAmount, clock.instant()));
    return order;
}

public void confirmStock() {
    requireStatus(OrderStatus.PENDING_STOCK);
    status = OrderStatus.CONFIRMED;
    registerEvent(new OrderConfirmed(id, Instant.now()));
}

public void cancel(CancellationReason reason) {
    if (status == OrderStatus.SHIPPED || status == OrderStatus.CANCELLED) {
        throw new IllegalOrderStateException(id, status, "cancel");
    }
    status = OrderStatus.CANCELLED;
    registerEvent(new OrderCancelled(id, reason, lineSnapshots()));
}
```

```java
public record OrderPlaced(
    UUID orderId, UUID customerId, List<LineSnapshot> lines, long total, Instant at) {}

public record LineSnapshot(String sku, int quantity) {}
```

**Phân biệt Domain Event và Integration Event:**
- **Domain Event** là sự việc **nội bộ trong một Bounded Context** (như `OrderPlaced` nối `Order` với `StockItem` hoặc `LoyaltyAccount` trong cùng hệ thống), mang ngôn ngữ chi tiết của domain đó và có thể đổi nhanh theo nhu cầu nội bộ.
- **Integration Event** là **hợp đồng công khai** bắn ra ngoài ranh giới context/service (thường qua Kafka/RabbitMQ từ Transactional Outbox), có schema ổn định, đánh phiên bản (`OrderPlacedV2`) và chỉ chứa các trường cần thiết cho bên ngoài để tránh làm lộ mô hình nội bộ.

### 3.2 Nối nhiều Aggregate kèm trạng thái trung gian và hành động bù trừ

Khi tách giữ tồn kho ra khỏi transaction tạo đơn, đơn hàng có trạng thái trung gian thật là `PENDING_STOCK`. Nếu bước giữ hàng thất bại (hết hàng), hệ thống **không thể rollback** transaction 1 đã commit — mà phải thực hiện **hành động bù trừ (compensation)** mang nghĩa nghiệp vụ (chuyển đơn sang `CANCELLED` với lý do `OUT_OF_STOCK`):

```flow
title: Nối Order và StockItem qua Domain Event kèm bù trừ khi hết hàng
actors: Order (Tx 1), Outbox / Registry, StockItem (Tx 2), Order Handler (Tx 3)
Order (Tx 1) -> Outbox / Registry: commit đơn PENDING_STOCK + ghi OrderPlaced | Transaction 1 chỉ khoá đúng 1 đơn hàng.
Outbox / Registry -> StockItem (Tx 2): giao OrderPlaced (giữ 2x SKU-1, 1x SKU-2) | Transaction 2 chạy sau commit.
StockItem (Tx 2) -> StockItem (Tx 2): khoá SKU theo thứ tự chữ cái; SKU-2 còn 0 | Bảo vệ reserved <= onHand, tránh deadlock.
StockItem (Tx 2) -> Outbox / Registry: phát StockReservationFailed(orderId, SKU-2) | Không giữ nửa vời.
Outbox / Registry -> Order Handler (Tx 3): giao StockReservationFailed
Order Handler (Tx 3) -> Order (Tx 1): cancel(OUT_OF_STOCK) -> phát OrderCancelled | Bù trừ nghiệp vụ, thông báo khách.
note: Trường hợp thành công: phát StockReserved -> Order chuyển sang CONFIRMED sau vài trăm ms
```

Cài đặt listener giữ hàng thể hiện rõ ba kỷ luật thực chiến: (1) chạy sau commit trong transaction riêng, (2) **idempotent** theo `orderId`, và (3) **sắp xếp danh sách SKU tăng dần trước khi `SELECT ... FOR UPDATE`** để triệt tiêu deadlock khi hai đơn cùng chứa nhiều SKU trùng nhau:

```java
@Component
class ReserveStockOnOrderPlaced {
    private final StockItemRepository stock;
    private final ReservationLog log;
    private final ApplicationEventPublisher events;

    ReserveStockOnOrderPlaced(StockItemRepository stock, ReservationLog log,
                              ApplicationEventPublisher events) {
        this.stock = stock;
        this.log = log;
        this.events = events;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void on(OrderPlaced event) {
        if (log.alreadyHandled(event.orderId())) {
            return; // chặn trừ tồn kho 2 lần khi sự kiện được phát lại
        }
        List<String> sortedSkus = event.lines().stream()
            .map(LineSnapshot::sku).sorted().toList(); // thứ tự cố định -> chặn deadlock
        Map<String, StockItem> items = stock.findAllForUpdateBySkuIn(sortedSkus);

        Optional<String> outOfStock = event.lines().stream()
            .filter(l -> !items.get(l.sku()).canReserve(l.quantity()))
            .map(LineSnapshot::sku).findFirst();

        if (outOfStock.isPresent()) {
            events.publishEvent(new StockReservationFailed(event.orderId(), outOfStock.get()));
        } else {
            event.lines().forEach(l -> items.get(l.sku()).reserve(l.quantity(), event.orderId()));
            events.publishEvent(new StockReserved(event.orderId()));
        }
        log.markHandled(event.orderId());
    }
}
```

Hai lưu ý thiết kế rất đáng chú ý từ đoạn code trên:
- **Ngoại lệ có chủ đích cho "1 tx = 1 aggregate":** giữ tồn kho cho tất cả SKU của cùng một đơn trong 1 transaction là đánh đổi có cân nhắc (vì nghiệp vụ không muốn giữ nửa đơn), và rủi ro deadlock đã được chặn bằng cách khoá theo thứ tự SKU cố định. Với các trường hợp sống còn không được mất sự kiện khi server crash sau commit, bắt buộc dùng **Transactional Outbox** hoặc **Spring Modulith Event Publication Registry** (xem [Modular monolith](modular-monolith-spring-modulith)) thay cho in-memory event thuần, cộng thêm job đối soát quét các đơn bị kẹt `PENDING_STOCK` quá 2 phút.
- **Saga — Choreography hay Orchestration (Process Manager)?** Khi luồng chỉ có 2–3 bước đơn giản (đặt đơn → giữ hàng → xác nhận/huỷ), để các aggregate phản ứng trực tiếp với event của nhau (**Choreography**) rất gọn. Nhưng khi quy trình phình lên 4–6 bước phức tạp kèm nhiều nhánh bù trừ (giữ hàng → khoá voucher → thu tiền thẻ → đặt đơn vận chuyển → lỗi ở bước 4 phải hoàn tiền + mở voucher + nhả hàng), hãy dùng một **Orchestrator / Process Manager** tập trung lưu trạng thái quy trình để dễ theo dõi và gỡ lỗi.

### 3.3 Màn hình cần dữ liệu của nhiều Aggregate: Read Model

Quy tắc "nạp cả aggregate" **chỉ áp dụng cho đường ghi**. Trang quản trị chi tiết đơn hàng hiển thị đồng thời thông tin đơn, hạng khách hàng, trạng thái kho và điểm thưởng — nếu nạp cả 4 aggregate rồi ghép trong Java sẽ cực chậm và dễ sinh N+1. Thay vào đó:

- Nếu cùng database/module, dùng một truy vấn projection trực tiếp trả về `record` đọc.
- Nếu đã tách module/schema riêng, dựng **read model** (`order_admin_view`) cập nhật bằng event listener dùng `upsert` theo `orderId` để vừa idempotent vừa chịu được sự kiện đến sai thứ tự:

```java
@Component
class OrderAdminViewProjector {
    private final OrderAdminViewRepository views;

    OrderAdminViewProjector(OrderAdminViewRepository views) {
        this.views = views;
    }

    @ApplicationModuleListener
    void on(OrderPlaced e) {
        views.upsert(e.orderId(), view -> view.placed(e.customerId(), e.total(), e.at()));
    }

    @ApplicationModuleListener
    void on(StockReserved e) {
        views.upsert(e.orderId(), view -> view.stockStatus("RESERVED"));
    }
}
```

## 4. Vận hành production và Case Study điểm nóng Flash Sale

### 4.1 Năm metric sống còn của kiến trúc Aggregate & Event

- **Tỉ lệ `OptimisticLockException` theo từng loại Aggregate:** đột biến trên một aggregate là tín hiệu rõ nhất cho thấy ranh giới đang quá rộng hoặc đã xuất hiện điểm nóng ghi đồng thời.
- **Số lần retry và tỉ lệ cạn lượt retry:** retry tự động có thể che giấu tranh chấp cho tới khi bùng phát thành bão tải.
- **Độ trễ nhất quán cuối cùng (p50/p95/p99):** đo thời gian từ lúc `OrderPlaced` tới lúc `StockReserved` và đếm số đơn kẹt ở trạng thái trung gian (`PENDING_STOCK` > 2 phút).
- **Backlog của Outbox / Event Registry:** tổng bản ghi chưa hoàn tất và tuổi của bản ghi cũ nhất.
- **Log `deadlock detected` của PostgreSQL:** đếm theo thời gian kèm câu SQL gây khoá chéo.

### 4.2 Case study: điểm nóng tồn kho Flash Sale trên một Aggregate

Đây là tình huống minh hoạ tổng hợp lỗi kinh điển trên production khi một aggregate đúng về bất biến nhưng không chịu nổi mẫu truy cập cực đoan (số liệu minh hoạ).

**Bối cảnh:** Đợt flash sale lúc 12:00 mở bán 5.000 tai nghe giá 99.000đ. `StockItem` là một aggregate cho từng SKU có `@Version`. Toàn bộ traffic 3.000 đơn/giây đều dồn vào **cùng một dòng** `StockItem(sku = 'SKU-TAI-NGHE')`:

```text
12:00:00  Mở bán: ~3.000 đơn/giây giữ hàng trên 1 dòng StockItem
12:00:01  Vài chục tx/giây commit; phần lớn dính OptimisticLock
12:00:02  @Retryable thử lại 4 lần -> khuếch đại tải ghi gấp 4-5 lần!
12:00:05  HikariCP pool cạn -> các API sản phẩm thường cũng sập theo
12:00:30  Hàng nghìn đơn kẹt PENDING_STOCK, nhiều đơn bị huỷ oan
12:02:00  Tắt auto-retry cho SKU flash sale -> hệ thống ổn định dần
```

**Root cause:** Ranh giới bất biến (`reserved <= onHand`) hoàn toàn đúng, nhưng **cơ chế optimistic locking + retry** không hợp với mẫu truy cập hàng nghìn concurrent writes lên 1 dòng — mỗi lần fail lại đẻ thêm một lần thử, cộng hưởng với việc dùng chung connection pool đã hạ gục toàn bộ hệ thống.

**Khắc phục triệt để mà không đánh mất bất biến:**

1. **Chuyển sang câu lệnh `UPDATE` có điều kiện nguyên tử cho SKU nóng:** thay vì đọc entity vào RAM rồi check `@Version`, đẩy kiểm tra bất biến thẳng xuống một lệnh SQL duy nhất:
   `UPDATE stock_items SET reserved = reserved + :qty WHERE sku = :sku AND on_hand - reserved >= :qty`.
   Nếu số dòng bị ảnh hưởng là 0 nghĩa là hết hàng — không cần đọc trước, không cần retry, bất biến vẫn nguyên vẹn 100%.
2. **Chia nhỏ tồn kho thành nhiều ngăn (`stock_bucket`):** với SKU cực nóng, tách 5.000 chiếc thành 20 dòng bucket (mỗi bucket 250 chiếc) và chọn ngẫu nhiên bucket khi giữ hàng để chia độ tranh chấp đi 20 lần.
3. **Ngân sách retry và tách bulkhead:** đặt circuit breaker cho tổng lượt retry mỗi giây và tách riêng connection pool/thread pool cho luồng flash sale để không kéo sập sản phẩm thường.
4. **Hàng đợi đầu vào (waiting room / Kafka queue):** nhận đơn vào hàng đợi rồi xử lý đúng tốc độ DB chịu tải được, kết hợp test tải một SKU nóng trước ngày mở bán.

Bài học lớn: thiết kế aggregate phải cân đối cả **bất biến nghiệp vụ** lẫn **mẫu truy cập (access pattern)**. Khi xuất hiện điểm nóng, không bỏ bất biến — hãy đổi *cơ chế kỹ thuật* để thực thi bất biến đó.

## 5. Bẫy thường gặp và over-engineering

### 5.1 Vẽ Aggregate theo sơ đồ khoá ngoại trong Database

- **Triệu chứng:** `Customer` chứa `@OneToMany orders`, `@OneToMany addresses`, `@OneToMany wishlists`; mỗi thao tác nhỏ tải cả nghìn dòng và thường xuyên đụng `OptimisticLockException`.
- **Nguyên nhân:** Sao chép 1–1 sơ đồ ERD (quan hệ cha-con trong DB) thành quan hệ object trong aggregate thay vì phân tích bất biến thật.
- **Cách phát hiện:** Rà mọi `@OneToMany` và `@ManyToOne` giữa các bảng nghiệp vụ lớn; kiểm tra metric xung đột `@Version` cao bất thường.
- **Cách sửa:** Chỉ giữ entity con bên trong aggregate khi tồn tại true invariant bắt buộc; mọi quan hệ còn lại đổi sang giữ ID kiểu mạnh (`CustomerId`, `Sku`).

### 5.2 Đặt `@Version` trên Root nhưng quên Entity con

- **Triệu chứng:** Hai nhân viên chỉnh sửa song song các dòng hàng của cùng một đơn đều báo thành công, làm lệch giảm giá hoặc tổng tiền.
- **Nguyên nhân:** Với `@OneToMany(mappedBy = ...)`, Hibernate không tăng `version` của root khi chỉ bảng con thay đổi.
- **Cách phát hiện:** Chạy test tranh chấp đa luồng bằng `CyclicBarrier` sửa hai dòng hàng khác nhau trên cùng một đơn.
- **Cách sửa:** Dùng `@Lock(LockModeType.OPTIMISTIC_FORCE_INCREMENT)` trên method nạp để ghi (`findForUpdate`), hoặc bảo đảm mọi thao tác đều thay đổi một cột trên root.

### 5.3 Phát Event trước commit hoặc viết Listener không Idempotent

- **Triệu chứng:** Listener chạy trên thread khác báo `OrderNotFoundException` vì đọc DB trước khi transaction phát kịp commit; hoặc tồn kho bị trừ hai lần sau một lần retry/restart.
- **Nguyên nhân:** Dùng `@Async @EventListener` thường (chạy ngay trước khi commit) thay vì `@TransactionalEventListener(AFTER_COMMIT)`, và giả định event chỉ giao đúng một lần.
- **Cách phát hiện:** Kiểm tra annotation listener và chạy unit/integration test bắn cùng một sự kiện 2 lần liên tiếp.
- **Cách sửa:** Luôn xử lý sau commit (tốt nhất qua Outbox hoặc Spring Modulith Registry) và lưu khoá chống trùng (`orderId` / `eventId`) trong cùng transaction với tác vụ nghiệp vụ của listener.

:::pitfall Nhét cả JPA Entity vào payload của Domain Event
Nếu bạn truyền thẳng `Order` entity vào `new OrderPlaced(order)`, listener chạy sau commit sẽ vấp ngay `LazyInitializationException` khi chạm vào `order.getLines()` vì Persistence Context đã đóng — hoặc tệ hơn, đọc phải trạng thái đã bị transaction khác sửa đổi. Payload sự kiện bắt buộc phải là **ID và các bản chụp giá trị bất biến** (`record` như `LineSnapshot`).
:::

## 6. Trade-off và khi nào không dùng

| Khía cạnh | Một Aggregate lớn / 1 Tx sửa hết | **Aggregate nhỏ + Domain Event (Mục tiêu)** | Tách quá vụn (Over-engineering) |
|---|---|---|---|
| **Nhất quán** | Tức thì ở mọi nơi | Tức thì trong aggregate, cuối cùng giữa các aggregate | Đẩy cả bất biến thật sang eventual consistency -> sinh bug |
| **Tranh chấp & Lock** | Cao, dễ deadlock dưới tải | Thấp, transaction ngắn, khoá hẹp | Thấp nhưng tràn ngập trạng thái trung gian & logic bù trừ |
| **Khả năng tách service** | Rất khó vì khoá chung DB | Dễ tách thành module/microservice | Khó hiểu luồng vì quá nhiều event nhỏ lẻ |

Chọn đúng cơ chế nối giữa các aggregate theo nhu cầu thực tế:

```text
Luật phải đúng ngay (lệch 1ms là sai)? -> Chung 1 aggregate
Lệch vài giây chấp nhận, có bù trừ?    -> Tách aggregate + event
Phản ứng mất cũng được (log/gợi ý)?    -> @TransactionalEventListener
Phản ứng không được mất (kho, điểm)?   -> Outbox / Registry
Quy trình dài >= 4 bước kèm bù trừ?    -> Saga Orchestrator
1 SKU / 1 tài khoản là điểm nóng?      -> Atomic SQL UPDATE / bucket
```

## 7. Checklist khi Review PR

Trước khi approve PR thêm hoặc sửa Aggregate / Domain Event, kiểm tra nhanh 6 điểm sau:

- **Có `@OneToMany` nào không có trần số lượng nghiệp vụ không?** (Như `Customer.orders`, `Product.reviews`.) Yêu cầu gỡ bỏ và chuyển sang truy vấn đọc theo ID.
- **Có `@ManyToOne` trỏ thẳng sang một Aggregate Root khác không?** Đổi sang giữ ID kiểu mạnh (`CustomerId`) hoặc embeddable snapshot (`CustomerRef`).
- **Use case có đang sửa nhiều hơn một Aggregate trong cùng một `@Transactional` không?** Nếu không phải ngoại lệ có lý do rõ ràng (và đã khoá theo thứ tự cố định chống deadlock), yêu cầu tách qua Domain Event.
- **Use case sửa entity con đã bảo vệ bằng `OPTIMISTIC_FORCE_INCREMENT` (hoặc đổi field trên root) và có test tranh chấp chưa?**
- **Payload Domain Event có chứa JPA Entity hoặc collection mutable không?** Yêu cầu đổi sang Java `record` chỉ chứa ID và bản chụp giá trị.
- **Listener sự kiện có chạy `AFTER_COMMIT`, có `REQUIRES_NEW` (hoặc `@ApplicationModuleListener`) và đã có cơ chế chống xử lý trùng (idempotency) chưa?**

## 8. Góc phỏng vấn

:::interview "Anemic domain model khác rich domain model thế nào? Giải thích aggregate và ranh giới transaction trong DDD."
**Trả lời mẫu:**
- **Anemic vs Rich:** Ở *anemic model*, entity chỉ có getter/setter, còn mọi luật nằm rải trong service nên bất kỳ chỗ nào gọi `setStatus()` cũng có thể đưa entity vào trạng thái sai. Ở *rich model*, entity và value object đóng gói hành vi (`order.addLine()`, `order.pay()`, `order.cancel()`), bỏ setter công khai và tự bảo vệ **bất biến (invariant)** ở một chỗ duy nhất.
- **Aggregate** là một cụm đối tượng được đối xử như một đơn vị nhất quán tức thì, truy cập qua duy nhất **Aggregate Root**. Bên ngoài chỉ giữ tham chiếu tới root và **tham chiếu sang aggregate khác bằng ID**, không giữ tham chiếu đối tượng (`@ManyToOne`). Repository chỉ tồn tại cho root, nạp và lưu cả cụm.
- **Ranh giới transaction:** quy tắc chuẩn là **mỗi transaction chỉ sửa một aggregate** để giữ khoá hẹp, tránh deadlock và giữ khả năng tách module/service. Giữa các aggregate dùng **domain event** và nhất quán cuối cùng (kèm Outbox / Event Publication Registry).

**Follow-up hay gặp:**
- *"Vì sao phải tham chiếu aggregate khác bằng ID thay vì đối tượng?"* → Giữ tham chiếu đối tượng dễ vô tình sửa hai aggregate trong cùng transaction, làm Hibernate kéo theo đồ thị dữ liệu khổng lồ qua lazy/eager loading, và trói chặt hai aggregate vào cùng một database nên không thể tách module hay microservice sau này.
- *"Nếu chỉ sửa entity con `OrderLine`, `@Version` trên `Order` có tự tăng trong JPA không?"* → Không, với `@OneToMany(mappedBy = ...)` Hibernate không tăng version của root nếu không có field nào của root thay đổi. Phải nạp bằng `LockModeType.OPTIMISTIC_FORCE_INCREMENT` hoặc luôn cập nhật một field của root, và kiểm chứng bằng test tranh chấp đa luồng.

**Bị trừ điểm:** vẽ aggregate theo quan hệ khoá ngoại DB (`Customer` chứa toàn bộ `Order`); sửa 3–4 aggregate trong một transaction rồi vẫn gọi là chuẩn DDD; hoặc giữ `setStatus()` công khai trên root.
:::

:::interview "Chọn ranh giới aggregate thế nào? Khi một nghiệp vụ cần cập nhật nhiều aggregate, bạn thiết kế ra sao?"
**Trả lời mẫu:**
- **Chọn ranh giới theo bất biến thật (*true invariant*):** liệt kê toàn bộ luật nghiệp vụ, xem mỗi luật chạm dữ liệu nào, rồi hỏi chuyên gia nghiệp vụ xem *"nếu dữ liệu lệch nhau vài giây rồi khớp lại hoặc bù trừ thì có chấp nhận được không?"*. Luật không chấp nhận lệch (tổng tiền đơn = tổng dòng) thì gom vào cùng một aggregate nhỏ gọn; luật chấp nhận trễ (cộng điểm thưởng, giữ tồn kho) thì tách thành các aggregate riêng.
- **Cập nhật nhiều aggregate:** Aggregate 1 thực hiện thay đổi trạng thái và đăng ký **domain event** (`AbstractAggregateRoot.registerEvent`). Khi `save()` commit, sự kiện được ghi bền vững qua **Transactional Outbox** hoặc **Event Publication Registry** rồi giao cho listener của Aggregate 2 chạy trong transaction mới (`AFTER_COMMIT` + `REQUIRES_NEW`). Listener bắt buộc **idempotent** và thiết kế rõ trạng thái trung gian (`PENDING_STOCK`) kèm **hành động bù trừ** (`Order.cancel(OUT_OF_STOCK)`) khi bước sau thất bại.
- **Điểm cộng thực chiến:** Với điểm nóng cực đoan (flash sale 1 SKU), optimistic locking + retry sẽ khuếch đại tải làm sập pool; hãy đổi cơ chế bảo vệ bất biến sang câu lệnh SQL có điều kiện nguyên tử (`WHERE on_hand - reserved >= :q`) hoặc chia nhỏ `stock_bucket`.

**Follow-up hay gặp:**
- *"Domain event khác Integration event ở điểm nào?"* → Domain event phục vụ nội bộ một bounded context, mang chi tiết ngôn ngữ của domain đó và thay đổi linh hoạt. Integration event là hợp đồng công khai đi qua message broker giữa các context/service, có schema đánh phiên bản (`OrderPlacedV2`) để giữ tương thích ngược.
- *"Khi nào dùng Saga Choreography và khi nào dùng Orchestration (Process Manager)?"* → Quy trình ngắn 2–3 bước ít nhánh lỗi thì Choreography (các bên tự phản ứng event) gọn nhẹ và ít phụ thuộc trung tâm; quy trình dài nhiều bước kèm chuỗi bù trừ phức tạp thì Orchestration giúp nhìn rõ toàn bộ trạng thái tiến trình ở một chỗ và dễ vận hành/gỡ lỗi.

**Bị trừ điểm:** phát event trước khi transaction commit khiến listener đọc dữ liệu chưa tồn tại; truyền nguyên JPA entity vào payload event; hoặc quên xử lý idempotency và bù trừ.
:::

## Key takeaways

- Aggregate là ranh giới bảo vệ bất biến thật, đồng thời là ranh giới transaction và khoá; luôn thiết kế nhỏ và bỏ mọi collection không giới hạn.
- Tham chiếu aggregate khác chỉ bằng ID kiểu mạnh thay cho `@ManyToOne` để tránh khoá chéo, nạp dây chuyền và giữ đường tách module/service.
- Bảo vệ ghi đồng thời bằng `@Version` trên root và nhớ dùng `OPTIMISTIC_FORCE_INCREMENT` khi chỉ sửa entity con; luôn kiểm chứng bằng test tranh chấp đa luồng.
- Cập nhật nhiều aggregate qua Domain Event (chỉ ID và snapshot) sau commit kèm Outbox/Registry, listener idempotent, trạng thái trung gian và bù trừ.
- Khi một aggregate thành điểm nóng (như tồn kho flash sale), đổi cách thực thi bất biến sang SQL nguyên tử hoặc chia bucket thay vì để retry khuếch đại tải.
