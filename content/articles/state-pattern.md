---
id: art-state-pattern
slug: state-pattern
title: "State pattern: vòng đời đơn hàng không còn nằm rải rác trong switch"
summary: "Gom luật chuyển trạng thái về một nơi bằng enum có method và Java 21 sealed interface + record: chống chuyển đồng thời bằng @Version / SQL điều kiện, test đồ thị trạng thái và phân biệt rõ với Strategy."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 23
tags: [state, behavioral, state-machine, enum, sealed, optimistic-locking, jpa]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-02, q-design-pattern-46]
relatedArticles: [strategy-pattern, command-pattern, memento-pattern, design-patterns-modern-java, refactoring-to-patterns]
---

Một đơn hàng thương mại điện tử đi qua 7 trạng thái, và mỗi thao tác (thanh toán, đóng gói, giao hàng, huỷ, hoàn tiền) chỉ hợp lệ ở một vài trạng thái nhất định. Nếu để luật chuyển nằm rải rác trong 9 khối `switch (order.getStatus())` ở khắp các service, chỉ cần một lần thêm trạng thái mới rồi quên cập nhật đúng một nhánh là khách vừa nhận được hàng vừa bấm huỷ lấy lại tiền. **State** gom toàn bộ luật chuyển đó về chính các trạng thái — nhưng trong hệ thống Java/Spring chạy thật, bạn còn phải biết chọn giữa `enum`, Java 21 `sealed interface + record`, hay workflow engine, và cách chống hai request đồng thời phá vỡ máy trạng thái.

*(Đã phân biệt được State với Strategy? Bạn có thể lướt nhanh Mục 1 rồi đi thẳng xuống Mục 2–4 để xem cài đặt `enum` + test đồ thị trạng thái, `sealed interface` Java 21 và cách chặn race condition dưới database.)*

## 1. Bài toán thực tế và bản chất của State

### 1.1 Nỗi đau trong codebase thực tế

Tại **ShopNow**, đơn hàng đi qua vòng đời `NEW -> PAID -> PACKED -> SHIPPED -> DELIVERED`, cùng hai trạng thái kết thúc là `CANCELLED` và `REFUNDED`. Trước khi refactor, 9 method trong `OrderService` tự kiểm tra `if/switch` theo kiểu rời rạc:

```java
// TRƯỚC KHI GOM LUẬT: 9 hàm rải rác 9 khối switch/if khác nhau
@Service
public class OrderService {
    public void cancel(long orderId) {
        Order order = orders.getById(orderId);
        // Tuần trước thêm trạng thái PACKED, sửa ở 7 chỗ nhưng quên rà lại điều kiện cancel()!
        if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.REFUNDED) {
            throw new IllegalStateException("Không thể huỷ đơn");
        }
        order.setStatus(OrderStatus.CANCELLED); // LỖI NGHIÊM TRỌNG: đơn SHIPPED vẫn bị huỷ!
        refunds.requestRefund(order);
    }

    public void ship(long orderId) {
        Order order = orders.getById(orderId);
        if (order.getStatus() != OrderStatus.PACKED) {
            throw new IllegalStateException("Chưa đóng gói");
        }
        order.setStatus(OrderStatus.SHIPPED);
    }
}
```

Khi đội Vận hành thêm trạng thái `PACKED` vào giữa `PAID` và `SHIPPED`, PR sửa 7 trên 9 khối kiểm tra nhưng bỏ sót điều kiện loại trừ `SHIPPED` ở `cancel()`. Kết quả là tài xế đang giao hàng thì khách huỷ đơn thành công và được hoàn tiền tự động. Hơn nữa, vì `Order` lộ `setStatus()`, một batch job đối soát còn vô tình cập nhật thẳng đơn từ `NEW` sang `SHIPPED`.

### 1.2 Bản chất và mô hình tư duy

**State** là pattern cho phép một đối tượng (**context**, ở đây là `Order`) thay đổi hành vi khi **trạng thái nội tại** của nó thay đổi. Mỗi trạng thái là một đối tượng (hoặc hằng `enum`) biết rõ những thao tác nào hợp lệ ở vị trí của mình, kiểm tra điều kiện đi kèm (**guard**), và **tự trả về trạng thái kế tiếp** (**transition**). Context không còn giữ `switch` mà chỉ uỷ thác mọi thao tác cho trạng thái hiện tại.

Trước khi gõ bất kỳ dòng code nào, hãy vẽ sơ đồ chuyển trạng thái (xác định rõ cả **terminal state** — trạng thái kết thúc không còn đường ra):

```text
        pay          pack          ship         deliver
 NEW -------> PAID -------> PACKED ------> SHIPPED ------> DELIVERED
  | cancel     | cancel      | cancel                       | refund
  v            v             v                              v
 CANCELLED    CANCELLED     CANCELLED                      REFUNDED
```

Mô hình tư duy cốt lõi để phân biệt ngay với [Strategy](strategy-pattern): cả hai đều có context giữ tham chiếu tới một interface hành vi, nhưng **ý định hoàn toàn khác nhau**. Với Strategy, **bên ngoài chọn** một thuật toán và các strategy độc lập không hề biết nhau; với State, **chính trạng thái bên trong** biết các trạng thái kề nó và tự chuyển tiếp theo vòng đời.

## 2. State bằng `enum` có method: gọn, an toàn và test được cả đồ thị

Trong 80% bài toán máy trạng thái nghiệp vụ ở Java/Spring (đơn hàng, phiếu đổi trả, trạng thái tài khoản, quy trình duyệt), bạn **không cần tạo 7 file class State kiểu GoF cổ điển**. Một `enum` duy nhất có method override đặt toàn bộ bảng luật trong một file, dễ đọc như tài liệu sống.

### 2.1 Luồng uỷ thác từ Entity sang trạng thái hiện tại

Khi `OrderService` gọi `order.pay()` hay `order.ship()`, entity `Order` không hề có nhánh `if` nào — nó chuyển thẳng lời gọi cho `OrderStatus` hiện tại:

```flow
title: Order uỷ thác cho trạng thái hiện tại; trạng thái tự kiểm soát luật chuyển
actors: OrderService, Order (entity), OrderStatus (hiện tại)
OrderService -> Order (entity): pay() | Đơn hàng đang ở trạng thái NEW.
Order (entity) -> OrderStatus (hiện tại): NEW.pay()
OrderStatus (hiện tại) --> Order (entity): PAID | NEW tự quyết định trạng thái kế tiếp.
Order (entity) -> Order (entity): status = PAID
OrderService -> Order (entity): ship() | Thử nhảy cóc bỏ qua bước đóng gói.
Order (entity) -> OrderStatus (hiện tại): PAID.ship()
OrderStatus (hiện tại) -x Order (entity): IllegalOrderTransitionException | PAID không override ship() nên mặc định từ chối.
Order (entity) -x OrderService: HTTP 409 Conflict, status giữ nguyên PAID
```

### 2.2 Cài đặt `OrderStatus`, Entity không setter và tách tác dụng phụ ra Service

Mỗi hằng `enum` chỉ override đúng các thao tác hợp lệ; mọi thao tác không được override tự động rơi về method mặc định ném `IllegalOrderTransitionException`:

```java
public enum OrderStatus {
    NEW {
        @Override OrderStatus pay()    { return PAID; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    PAID {
        @Override OrderStatus pack()   { return PACKED; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    PACKED {
        @Override OrderStatus ship()   { return SHIPPED; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    SHIPPED   { @Override OrderStatus deliver() { return DELIVERED; } },
    DELIVERED { @Override OrderStatus refund()  { return REFUNDED; } },
    CANCELLED,
    REFUNDED;

    OrderStatus pay()     { throw invalid("pay"); }
    OrderStatus pack()    { throw invalid("pack"); }
    OrderStatus ship()    { throw invalid("ship"); }
    OrderStatus deliver() { throw invalid("deliver"); }
    OrderStatus cancel()  { throw invalid("cancel"); }
    OrderStatus refund()  { throw invalid("refund"); }

    private IllegalOrderTransitionException invalid(String action) {
        return new IllegalOrderTransitionException(this, action);
    }
}
```

Entity `Order` giữ `status` dạng `@Enumerated(EnumType.STRING)` (tuyệt đối không dùng `ORDINAL`), gắn `@Version` cho optimistic locking và **bỏ hoàn toàn `setStatus()`** để mọi đường đi đều phải qua luật chuyển:

```java
@Entity
public class Order {
    @Enumerated(EnumType.STRING)
    private OrderStatus status = OrderStatus.NEW;

    @Version
    private long version; // chống hai request ghi đè trạng thái cùng lúc

    public void pay()     { this.status = status.pay(); }
    public void pack()    { this.status = status.pack(); }
    public void ship()    { this.status = status.ship(); }
    public void deliver() { this.status = status.deliver(); }
    public void cancel()  { this.status = status.cancel(); }
    public void refund()  { this.status = status.refund(); }
    public OrderStatus status() { return status; }
}
```

Nguyên tắc vàng trong Spring: **tuyệt đối không nhét Spring bean (`RefundService`, `InventoryClient`) vào `enum`**. Mọi tác dụng phụ (hoàn tiền, nhả tồn kho) nằm ở tầng service dựa trên trạng thái trước và sau khi chuyển:

```java
@Transactional
public void cancel(long orderId) {
    Order order = orders.getById(orderId);
    OrderStatus before = order.status();
    order.cancel(); // ném lỗi ngay tại đây nếu đơn đã SHIPPED hoặc DELIVERED

    if (before == OrderStatus.PAID || before == OrderStatus.PACKED) {
        refunds.requestRefund(order);
    }
    inventory.release(order.items());
}
```

### 2.3 Kiểm thử cả bảng chuyển lẫn tính toàn vẹn đồ thị

Ngoài `@ParameterizedTest` kiểm tra các cặp `(from, action -> expected)`, một ưu điểm lớn của `enum` là bạn có thể viết một unit test duyệt **toàn bộ đồ thị trạng thái** để bảo đảm không có trạng thái nào bị "kẹt chết" (không có đường tới trạng thái kết thúc) và terminal state không cho phép thao tác nào:

```java
class OrderStatusGraphTest {
    private static final List<UnaryOperator<OrderStatus>> ACTIONS = List.of(
        OrderStatus::pay, OrderStatus::pack, OrderStatus::ship,
        OrderStatus::deliver, OrderStatus::cancel, OrderStatus::refund
    );
    private static final Set<OrderStatus> TERMINALS = EnumSet.of(
        OrderStatus.CANCELLED, OrderStatus.REFUNDED
    );

    private static Set<OrderStatus> reachableNext(OrderStatus s) {
        Set<OrderStatus> next = EnumSet.noneOf(OrderStatus.class);
        for (UnaryOperator<OrderStatus> action : ACTIONS) {
            try { next.add(action.apply(s)); } catch (IllegalOrderTransitionException ignored) {}
        }
        return next;
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void everyStateCanReachATerminalState(OrderStatus start) {
        Deque<OrderStatus> stack = new ArrayDeque<>(List.of(start));
        Set<OrderStatus> visited = EnumSet.noneOf(OrderStatus.class);
        while (!stack.isEmpty()) {
            OrderStatus current = stack.pop();
            if (visited.add(current)) {
                stack.addAll(reachableNext(current));
            }
        }
        assertThat(visited).containsAnyElementsOf(TERMINALS);
    }

    @Test
    void terminalStatesAllowNoTransitions() {
        TERMINALS.forEach(s -> assertThat(reachableNext(s)).isEmpty());
    }
}
```

Mai mốt ai thêm trạng thái `RETURNING` mà quên khai báo đường sang `REFUNDED`, build CI sẽ gãy ngay ở bài test này trước khi code kịp lên staging.

## 3. Khi trạng thái mang dữ liệu riêng: Java 21 `sealed interface` + `record`

Hằng `enum` là singleton cố định nên không mang được dữ liệu riêng cho từng trạng thái. Hãy xét vòng đời giao dịch thanh toán ở ShopNow:

- `Pending` chỉ có thời điểm tạo (`createdAt`).
- `Authorized` mới có mã uỷ quyền (`authCode`) và hạn giữ tiền (`expiresAt`).
- `Captured` có mã giao dịch chốt tiền (`transactionId`) và không còn `authCode`.
- `Failed` có lý do thất bại (`reason`) và cờ có thử lại được không (`retryable`).

Nếu nhét tất cả vào một class `Payment` đầy field nullable, code phải kiểm tra `if (authCode != null)` khắp nơi. Với **Java 21 `sealed interface` + `record` + pattern matching `switch`**, bạn biến trạng thái bất hợp lệ thành lỗi biên dịch:

```flow
title: Capture thanh toán bằng sealed interface + record
actors: PaymentService, Authorized, Cổng thanh toán, Captured
PaymentService -> Authorized: capture(now) | Chỉ kiểu Authorized mới có trường authCode và expiresAt.
Authorized -> Authorized: expiresAt.isAfter(now)? | Guard: kiểm tra uỷ quyền còn hiệu lực.
Authorized -> Cổng thanh toán: capture(authCode)
Cổng thanh toán --> Authorized: transactionId = TX-881
Authorized -> Captured: new Captured("TX-881") | Trả về trạng thái mới bất biến, authCode biến mất.
Captured --> PaymentService: PaymentState.Captured
```

Cài đặt bằng Java 21 cực kỳ sắc gọn và an toàn kiểu (type-safe):

```java
public sealed interface PaymentState {
    record Pending(Instant createdAt) implements PaymentState {}
    record Authorized(String authCode, Instant expiresAt) implements PaymentState {}
    record Captured(String transactionId) implements PaymentState {}
    record Failed(String reason, boolean retryable) implements PaymentState {}
}

public static PaymentState capture(PaymentState state, PaymentClient client, Instant now) {
    return switch (state) {
        case PaymentState.Authorized a when a.expiresAt().isAfter(now) ->
            new PaymentState.Captured(client.capture(a.authCode()));
        case PaymentState.Authorized a ->
            new PaymentState.Failed("Hết hạn uỷ quyền thanh toán", false);
        case PaymentState.Pending p ->
            throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Captured c ->
            throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Failed f ->
            throw new IllegalPaymentTransitionException(state, "capture");
    };
}
```

Điểm ăn tiền của `switch` không có nhánh `default`: nếu tháng sau đội Thanh toán thêm `record Refunded(String refundId)` vào `PaymentState`, compiler Java 21 sẽ lập tức báo lỗi biên dịch ở mọi điểm xử lý cho tới khi bạn chủ động xử lý trạng thái mới. Đổi lại, khi lưu xuống DB quan hệ, bạn sẽ cần một mapper chuyển giữa các `record` và các cột/JSONB trong bảng thanh toán (xem thêm [Design pattern trong Java hiện đại](design-patterns-modern-java)).

**Khi nào cần nâng cấp lên Spring Statemachine hoặc Workflow Engine (Temporal, Camunda)?** Khi quy trình không còn là vài bước đồng bộ trên một entity mà kéo dài nhiều ngày, có hẹn giờ bền vững (*"tự huỷ nếu sau 24 giờ chưa thanh toán"*), có trạng thái lồng nhau (sub-state), cần chờ tín hiệu từ nhiều microservice và cần giao diện quan sát trực tiếp lịch sử chạy.

## 4. State gặp Database và đồng thời trên Production

State pattern chỉ kiểm tra luật **trong bộ nhớ RAM của một request**. Khi triển khai thật với PostgreSQL/MySQL và nhiều pod chạy song song, có ba vấn đề bạn bắt buộc phải giải quyết đi kèm.

### 4.1 Chống hai request chuyển trạng thái cùng lúc

Khách hàng bấm "Huỷ đơn" đúng tích tắc webhook "Thanh toán thành công" từ VNPay gọi về. Cả hai request cùng đọc từ DB thấy `status = NEW`, cả hai gọi máy trạng thái đều thấy hợp lệ, và cả hai cùng `UPDATE` — nếu không có khoá, đơn có thể thành `CANCELLED` dù tiền đã trừ (hoặc ngược lại).

Sơ đồ dưới đây cho thấy cơ chế **optimistic locking** (`@Version` trong JPA) chặn cuộc đua này như thế nào:

```flow
title: Chống chuyển trạng thái đồng thời bằng @Version
actors: Request thanh toán, Database, Request huỷ
Request thanh toán -> Database: SELECT order (status=NEW, version=3)
Request huỷ -> Database: SELECT order (status=NEW, version=3) | Cả hai đều thấy NEW là hợp lệ trong bộ nhớ.
Request thanh toán -> Database: UPDATE status=PAID, version=4 WHERE version=3
Database --> Request thanh toán: 1 row updated | Request ghi trước thắng.
Request huỷ -> Database: UPDATE status=CANCELLED, version=4 WHERE version=3
Database -x Request huỷ: 0 rows -> OptimisticLockException | Bị chặn ngay; đọc lại sẽ thấy PAID và xử lý hoàn tiền đúng luật.
```

Ngoài `@Version`, ở những thao tác cần tốc độ cao hoặc chạy batch, bạn có thể dùng câu `UPDATE` có điều kiện ngay trên trạng thái nguồn (`WHERE id = :id AND status IN :allowedFrom`). Để không lặp lại tập trạng thái nguồn bên ngoài `OrderStatus`, hãy suy ra `allowedFrom` trực tiếp từ chính `enum`:

```java
public interface OrderStatusRepository extends Repository<Order, Long> {
    @Modifying
    @Query("update Order o set o.status = :to where o.id = :id and o.status in :allowedFrom")
    int transition(@Param("id") long id,
                   @Param("allowedFrom") Set<OrderStatus> allowedFrom,
                   @Param("to") OrderStatus to);
}

// Tập trạng thái cho phép huỷ được sinh 1 lần từ chính OrderStatus -> 1 nguồn sự thật
private static final Set<OrderStatus> CANCELLABLE = Arrays.stream(OrderStatus.values())
    .filter(OrderStatus::canCancel)
    .collect(Collectors.toUnmodifiableSet());

@Transactional
public void cancelAtomic(long orderId) {
    int updated = statusRepo.transition(orderId, CANCELLABLE, OrderStatus.CANCELLED);
    if (updated == 0) {
        throw new IllegalOrderTransitionException(orders.currentStatus(orderId), "cancel");
    }
}
```

### 4.2 Thao tác lặp lại (Idempotency) và lịch sử chuyển trạng thái

Cổng thanh toán thường gửi lại webhook thành công 2–3 lần khi mạng chập chờn. Khi đó đơn đã ở `PAID`, gọi `PAID.pay()` ném lỗi là **đúng luật của máy trạng thái** — tuyệt đối không sửa `PAID.pay()` thành cho phép chạy lại không kiểm tra. Thay vào đó, tầng service kiểm tra **idempotency key** (mã giao dịch từ cổng thanh toán): nếu cùng mã giao dịch đã được ghi nhận thì trả về `200 OK` ("đã xử lý rồi"), giữ nguyên luật nghiêm ngặt của `OrderStatus`.

:::tip Luôn ghi bảng lịch sử chuyển trạng thái
Tạo thêm bảng `order_status_history(order_id, from_status, to_status, action, actor, created_at)` và insert trong cùng transaction với mỗi lần đổi trạng thái. Khi CSKH hỏi *"ai đã huỷ đơn này lúc 2 giờ sáng?"*, bạn có câu trả lời chính xác trong vài giây.
:::

## 5. Bẫy thường gặp và over-engineering

### 5.1 Tin rằng State pattern tự chống được race condition

- **Triệu chứng:** Đối soát cuối ngày phát hiện các đơn mang trạng thái `CANCELLED` nhưng vẫn có giao dịch thanh toán thành công, hoặc hàng đã xuất kho dù đơn bị huỷ.
- **Nguyên nhân:** State pattern chỉ kiểm tra tính hợp lệ trên bản sao entity trong RAM; hai transaction chạy đồng thời đều đọc cùng một trạng thái cũ hợp lệ trước khi một bên kịp commit.
- **Cách phát hiện:** Chạy integration test với hai thread gọi `pay()` và `cancel()` đồng thời (dùng `CountDownLatch`) trên cùng một `orderId`; hoặc kiểm tra entity có thiếu `@Version` không.
- **Cách sửa:** Bắt buộc gắn `@Version` (optimistic locking) hoặc dùng `UPDATE ... WHERE status IN :allowedFrom` (hoặc `SELECT ... FOR UPDATE` khi xung đột rất dày). Ở tầng API, bắt `OptimisticLockingFailureException` trả về HTTP `409 Conflict` để client tải lại trạng thái mới nhất.

### 5.2 Giữ `setStatus()` trên Entity hoặc batch job cập nhật SQL đi đường vòng

- **Triệu chứng:** Báo cáo xuất hiện đơn hàng nhảy cóc phi lý từ `NEW` thẳng sang `SHIPPED` dù code `OrderStatus` không hề có chuyển tiếp đó.
- **Nguyên nhân:** Entity vẫn để `public void setStatus(OrderStatus)` (hay dùng `@Data`/`@Setter` của Lombok sinh ra cho mọi field), hoặc job batch viết SQL `UPDATE orders SET status = ...` bỏ qua điều kiện trạng thái nguồn.
- **Cách phát hiện:** Tìm mọi lời gọi `setStatus(` trong dự án và rà các câu SQL cập nhật cột `status` không có `AND status IN (...)`.
- **Cách sửa:** Xoá bỏ `setStatus()` (không dùng `@Setter` cấp class trên JPA Entity), chỉ cho phép đổi trạng thái qua method nghiệp vụ; mọi job batch đều phải áp cùng tập trạng thái nguồn hợp lệ.

### 5.3 Lưu `enum` bằng số thứ tự (`EnumType.ORDINAL`)

- **Triệu chứng:** Sau một đợt deploy chèn `PACKED` vào giữa `PAID` và `SHIPPED`, hàng chục nghìn đơn cũ đang `SHIPPED` bỗng hiển thị thành `PACKED` và `DELIVERED` biến thành `SHIPPED`.
- **Nguyên nhân:** JPA mặc định ánh xạ `enum` theo `EnumType.ORDINAL` (lưu `0, 1, 2...` theo thứ tự khai báo). Chèn hằng mới vào giữa làm dịch toàn bộ chỉ số cũ.
- **Cách phát hiện:** Rà toàn bộ field `enum` trong các `@Entity` xem có thiếu `@Enumerated(EnumType.STRING)` hay không.
- **Cách sửa:** Luôn khai báo `@Enumerated(EnumType.STRING)` (kèm CHECK constraint ở DB nếu cần); khi bắt buộc đổi tên hằng đã có dữ liệu phải viết script Flyway/Liquibase migration tường minh.

### 5.4 Nhồi Spring bean vào `enum` hoặc over-engineer cho trạng thái 2 chiều

- **Triệu chứng:** Code viết các thủ thuật gán static bean vào `enum` (`@PostConstruct` truyền `RefundService` vào `OrderStatus`), làm unit test dính chặt Spring context; hoặc dựng cả bộ interface State + 2 class cho một cờ bật/tắt `ACTIVE`/`INACTIVE`.
- **Nguyên nhân:** Cố áp dụng sơ đồ lớp GoF máy móc vào mọi chỗ có chữ "trạng thái".
- **Cách phát hiện:** Thấy dependency hạ tầng nằm trong `enum`, hoặc thấy bảng trạng thái chỉ có đúng 2 trạng thái và 1 thao tác đảo chiều.
- **Cách sửa:** Giữ `enum` thuần logic chuyển trạng thái không có side-effect (tác dụng phụ để ở service); chỉ dùng `boolean` hoặc `enum` đơn giản cho bài toán 2 trạng thái.

## 6. Trade-off và khi nào không dùng

Đầu tiên, chốt gọn khác biệt giữa hai pattern dễ nhầm nhất khi thiết kế lẫn phỏng vấn:

| Tiêu chí | Strategy | State |
|---|---|---|
| Ý định | Chọn một thuật toán thay thế được | Thay đổi hành vi theo vòng đời nội tại |
| Ai quyết định object đang dùng | Client / cấu hình / Spring từ bên ngoài | Chính các trạng thái tự chuyển từ bên trong |
| Các cài đặt có biết nhau không? | Không, hoàn toàn độc lập | Có, biết trạng thái kề để chuyển tiếp |
| Tần suất đổi trong vòng đời object | Hiếm hoặc cố định suốt yêu cầu | Thường xuyên — đó là mục đích chính |
| Ví dụ thực tế | Phí vận chuyển (`Standard`, `Express`) | Vòng đời đơn (`NEW -> PAID -> SHIPPED`) |

Ngoài State pattern, một máy trạng thái có thể được biểu diễn bằng **bảng chuyển (`Map<Pair<State, Event>, State>`)** nếu có rất nhiều trạng thái chuyển đơn giản và bạn muốn lưu/đọc cấu hình luật từ ngoài DB; còn khi mỗi trạng thái có **hành vi riêng** hoặc **dữ liệu riêng**, State bằng `enum` hoặc `sealed + record` sạch hơn nhiều.

**Khi nào KHÔNG dùng State pattern:**

- Chỉ có 2–3 trạng thái và 1–2 thao tác đơn giản (ví dụ `DRAFT` / `PUBLISHED`): một câu `if` gọn và dễ đọc hơn nhiều.
- Quy trình chạy dài nhiều ngày, có hẹn giờ tự huỷ, chờ phản hồi bất đồng bộ từ nhiều service bên ngoài: hãy dùng **Workflow Engine** (Temporal, Camunda) hoặc Spring Statemachine thay vì tự gồng bằng `enum` + cron job rải rác.

Cây quyết định nhanh:

```text
Số trạng thái <= 2, 1-2 thao tác đơn giản? -> boolean / enum + if
Nhiều trạng thái, nhiều thao tác?
  |-- Không mang dữ liệu riêng          -> enum có method
  |-- Trạng thái mang dữ liệu riêng     -> sealed interface + record
  |-- Cần cấu hình luật chuyển từ DB    -> Transition Table (Map)
  +-- Chạy dài ngày, hẹn giờ, nhiều bên -> Workflow / Statemachine
Bắt buộc đi kèm trên mọi hệ thống có DB -> @Version / UPDATE WHERE
```

## 7. Checklist khi Review PR

- **Entity có lộ `setStatus()` (hoặc `@Data` / `@Setter` cấp class) không?** Yêu cầu gỡ ngay; mọi thay đổi trạng thái phải đi qua method nghiệp vụ có kiểm tra luật chuyển.
- **Field `enum` trên `@Entity` đã gắn `@Enumerated(EnumType.STRING)` chưa?** Thiếu annotation này là bom nổ chậm mỗi lần sửa thứ tự enum.
- **Thao tác chuyển trạng thái đã được bảo vệ trước race condition chưa?** Kiểm tra entity có `@Version` hoặc repository dùng `UPDATE ... WHERE status IN :allowedFrom` chưa, và tầng API có map `OptimisticLockingFailureException` thành `409 Conflict` hợp lý không.
- **`enum` trạng thái có đang giữ hoặc gọi tới Spring bean / IO không?** Tác dụng phụ (hoàn tiền, gửi mail, gọi kho) phải tách về tầng service.
- **PR thêm trạng thái mới có đi kèm test bảng chuyển và test đồ thị (không kẹt trạng thái) chưa?** Đặc biệt với `sealed interface`, kiểm tra `switch` không dùng nhánh `default` che mất cảnh báo biên dịch.

## 8. Góc phỏng vấn

:::interview "Strategy khác State ở điểm nào khi cấu trúc gần giống nhau?"
**Trả lời mẫu:** Về mặt cấu trúc (UML), cả hai đều có một context giữ tham chiếu tới interface hành vi và uỷ thác lời gọi. Khác biệt quyết định nằm ở **ý định, ai chọn và có tự chuyển hay không**:

- **Strategy** giải bài toán *"nhiều cách làm cùng một việc"* (tính phí vận chuyển, chọn cổng thanh toán). **Client hoặc cấu hình từ bên ngoài chọn** strategy; các strategy hoàn toàn độc lập và không hề biết tới nhau.
- **State** giải bài toán *"hành vi thay đổi theo vòng đời nội tại"* (`NEW -> PAID -> PACKED -> SHIPPED`). Mỗi trạng thái biết thao tác nào hợp lệ và **tự quyết định chuyển sang trạng thái kế tiếp**, thay thế chuỗi `switch (status)` rải rác khắp các method.

Trong Java/Spring, Strategy hay cài bằng `List<T>` inject vào `Map` theo key; còn State hay cài gọn bằng `enum` có method (hoặc Java 21 `sealed interface + record`), lưu `@Enumerated(EnumType.STRING)` và kèm `@Version`.

**Follow-up hay gặp:**
- *"Khi nào bạn chọn `enum` có method thay vì tách từng class State riêng như sách GoF?"* → Dùng `enum` khi trạng thái không mang dữ liệu riêng (đơn hàng, tài khoản) — toàn bộ luật nằm gọn trong một file, không cấp phát object mới và viết được test duyệt toàn bộ đồ thị. Chỉ tách class hoặc dùng Java 21 `sealed interface + record` khi mỗi trạng thái giữ bộ dữ liệu riêng biệt (như `Authorized(authCode, expiresAt)`).
- *"Hai request thanh toán và huỷ đơn gửi cùng lúc trên một đơn `NEW`: State pattern có chống được không?"* → **Không.** State chỉ kiểm tra luật trong RAM của từng request nên cả hai đều thấy `NEW` hợp lệ. Phải chống ở tầng database bằng `@Version` (optimistic locking) hoặc `UPDATE orders SET status = :to WHERE id = ? AND status IN (...)` và kiểm tra số dòng bị ảnh hưởng.

**Bị trừ điểm:** Chỉ mô tả cấu trúc UML mà không phân biệt được ý định *"ai chọn và có tự chuyển không"*; hoặc nói State pattern tự động đảm bảo an toàn khi nhiều request chuyển trạng thái đồng thời.
:::

:::interview "Máy trạng thái đơn hàng: chọn enum, sealed + record hay Spring Statemachine? Lưu DB và chống chuyển đồng thời thế nào?"
**Trả lời mẫu:** Chọn công cụ theo độ phức tạp của trạng thái và vòng đời:

- **`enum` có method**: lựa chọn mặc định cho đa số nghiệp vụ (đơn hàng, đổi trả) khi trạng thái chỉ là nhãn và quy tắc chuyển đồng bộ — luật nằm ở một file, test bằng bảng và test đồ thị cực dễ.
- **Java 21 `sealed interface` + `record`**: khi mỗi trạng thái mang dữ liệu đặc thù (`Authorized` có `authCode`, `Failed` có `reason`), tận dụng `switch` không `default` để compiler bắt thiếu nhánh.
- **Spring Statemachine / Workflow Engine (Temporal, Camunda)**: khi quy trình kéo dài nhiều ngày, có hẹn giờ (*"huỷ sau 24 giờ chưa trả tiền"*), trạng thái lồng nhau, cần lưu bền và phối hợp nhiều microservice.

Về lưu trữ và đồng thời: luôn lưu `@Enumerated(EnumType.STRING)`, bỏ `setStatus()`, giữ tác dụng phụ ở service, ghi thêm bảng `order_status_history` để audit, và chặn ghi đồng thời bằng `@Version` hoặc câu `UPDATE` có điều kiện trạng thái nguồn.

**Follow-up hay gặp:**
- *"Khi `@Version` ném `OptimisticLockException`, tầng API nên xử lý thế nào?"* → Không tự retry mù quáng lệnh huỷ/thanh toán cũ vì trạng thái đã đổi ý nghĩa; hãy map thành HTTP `409 Conflict` kèm trạng thái hiện tại để client tải lại, hoặc trong webhook thanh toán thì đọc lại đơn kiểm tra idempotency key (nếu đơn đã `CANCELLED` mà tiền đã trừ thì kích hoạt quy trình hoàn tiền bù trừ).
- *"Cổng thanh toán bắn lại webhook `PAID` lần thứ hai khi đơn đã ở `PAID`, có nên sửa `PAID.pay()` trả về `PAID` để khỏi lỗi không?"* → Không nên làm lỏng luật máy trạng thái; giữ nguyên `PAID.pay()` ném lỗi, còn việc chống trùng webhook xử lý ở tầng service bằng kiểm tra `transactionId` / idempotency key.

**Bị trừ điểm:** Lưu enum bằng `ORDINAL` mặc định của JPA; nhét Spring bean vào bên trong `enum`; hoặc tin rằng chỉ viết State pattern trong Java là đủ chặn race condition.
:::

## Key takeaways

- State gom toàn bộ luật chuyển trạng thái về chính các trạng thái thay vì rải `switch (status)` khắp service; entity chỉ uỷ thác và không lộ `setStatus()`.
- `enum` có method là cách cài gọn và kiểm được cả đồ thị trạng thái; dùng Java 21 `sealed interface + record` khi mỗi trạng thái mang dữ liệu riêng.
- Chỉ nâng cấp lên Spring Statemachine hoặc workflow engine khi quy trình dài ngày, có hẹn giờ bền vững hoặc phối hợp nhiều service.
- State chỉ kiểm tra trong RAM, không chống race condition: luôn đi kèm `@Version` hoặc `UPDATE ... WHERE status IN (...)`, lưu `STRING` và ghi lịch sử.
- Phân biệt rõ với Strategy: Strategy được chọn từ ngoài và các biến thể không biết nhau; State tự quyết định trạng thái kế tiếp từ bên trong.
