---
id: art-state-pattern
slug: state-pattern
title: "State pattern: vòng đời đơn hàng không còn nằm rải rác trong switch"
summary: "State để mỗi trạng thái tự biết thao tác hợp lệ và trạng thái kế tiếp: enum có method, sealed + record khi trạng thái mang dữ liệu, lưu trạng thái, chống chuyển đồng thời bằng @Version, khác Strategy."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 17
tags: [state, behavioral, state-machine, enum, sealed, optimistic-locking, jpa]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-02, q-design-pattern-46]
relatedArticles: [strategy-pattern, command-pattern, memento-pattern, design-patterns-modern-java, refactoring-to-patterns]
---

Một đơn hàng đi qua bảy trạng thái, mỗi thao tác (thanh toán, huỷ, giao hàng, hoàn tiền) chỉ hợp lệ ở vài trạng thái. Viết bằng `switch (status)` trong từng method, luật chuyển trạng thái nằm rải rác ở chín chỗ, và một lần sửa quên một nhánh là đủ để đơn đã giao vẫn huỷ được. State là pattern gom luật đó về chính các trạng thái. Câu "Strategy khác State thế nào" là một trong những câu so sánh hay gặp nhất ở phỏng vấn Middle.

## 1. Tổng quan: State là gì và tại sao cần

Mục này trả lời: hành vi phụ thuộc trạng thái gây khó gì cho code, và State gom nó lại ra sao.

### 1.1 Vấn đề cần giải quyết

Đơn hàng của **ShopNow** đi qua `NEW → PAID → PACKED → SHIPPED → DELIVERED`, có thể `CANCELLED` hoặc `REFUNDED`. Chín method (`pay`, `cancel`, `ship`...) mỗi cái có khối `switch (status)` riêng. Một lần thêm trạng thái `PACKED`, đội cập nhật bảy trong chín khối; method `cancel()` vẫn cho huỷ đơn `SHIPPED`. Khách vừa nhận hàng vừa được hoàn tiền. Không ai đọc được luật chuyển trạng thái ở một chỗ; tài liệu và code lệch nhau.

### 1.2 State là gì

**State** là pattern cho một object (**context**) thay đổi hành vi khi **trạng thái bên trong** thay đổi. Mỗi trạng thái là một object (hoặc hằng `enum`) cài đặt cùng interface; nó biết thao tác nào hợp lệ và **tự quyết định trạng thái kế tiếp**. Context uỷ thác mọi thao tác cho trạng thái hiện tại.

Hình dung máy bán nước tự động: cùng nút "trả hàng", khi chưa bỏ tiền thì máy báo lỗi, khi đã bỏ đủ tiền thì máy nhả lon và chuyển về chờ. Hành vi phụ thuộc trạng thái của máy, không phụ thuộc người bấm. Phép so sánh dừng ở chỗ: trong code, hai người có thể bấm nút **cùng lúc**, và State một mình không chặn được điều đó (mục 5.1).

```text
         pay           pack           ship          deliver
 NEW --------> PAID --------> PACKED -------> SHIPPED -------> DELIVERED
  | cancel      | cancel        | cancel                          | refund
  v             v               v                                 v
 CANCELLED    CANCELLED       CANCELLED                        REFUNDED
```

### 1.3 Dùng để làm gì

- Vòng đời đơn hàng, thanh toán (`PENDING → AUTHORIZED → CAPTURED`), phiếu đổi trả, tài khoản (`ACTIVE`, `LOCKED`, `CLOSED`).
- Quy trình duyệt (nháp → chờ duyệt → đã duyệt → đã đăng).
- Kết nối mạng, phiên làm việc: hành vi khác nhau khi đang mở, đang đóng, đang kết nối lại.

### 1.4 Vì sao chọn State (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| `switch` trong mỗi method | Quen thuộc | Luật rải rác, dễ sót khi thêm trạng thái | 2–3 trạng thái, 1–2 thao tác |
| **State bằng `enum` có method** | Luật ở một file, compiler hỗ trợ | Hằng `enum` không mang dữ liệu riêng | Phần lớn máy trạng thái nghiệp vụ |
| **State bằng sealed + record** | Mỗi trạng thái có dữ liệu riêng | Ánh xạ database phức tạp hơn | Trạng thái mang dữ liệu khác nhau |
| Thư viện (Spring Statemachine) / workflow engine | Hẹn giờ, lưu bền, sự kiện phức tạp | Nặng, học thêm | Quy trình dài, nhiều bên |

**Khi nào không nên dùng:** chỉ hai trạng thái và một thao tác (một `boolean` và một `if` là đủ).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Strategy pattern](strategy-pattern).

- **Mục 2**: thuật ngữ (transition, guard, context...).
- **Mục 3**: thao tác hợp lệ và không hợp lệ đi qua State (có sơ đồ động); trạng thái mang dữ liệu.
- **Mục 4**: `enum OrderStatus`, entity uỷ thác, sealed + record cho thanh toán.
- **Mục 5**: bẫy khi chạy thật: chuyển trạng thái đồng thời (có sơ đồ động), đổi trạng thái đi đường vòng, lưu `enum` bằng số thứ tự.
- **Mục 6–7**: so sánh với Strategy và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Context** | Object có trạng thái, uỷ thác thao tác cho trạng thái hiện tại | `Order` |
| **State** | Một trạng thái cùng các thao tác hợp lệ của nó | `PAID` |
| **Transition** | Chuyển từ trạng thái này sang trạng thái khác | `PAID --pack--> PACKED` |
| **Guard** | Điều kiện phải đúng mới được chuyển | Chỉ huỷ khi chưa giao cho hãng vận chuyển |
| **Terminal state** | Trạng thái không còn chuyển đi đâu | `CANCELLED`, `REFUNDED` |
| **Optimistic locking** | Kiểm tra phiên bản khi ghi, phát hiện ghi đồng thời | `@Version` trong JPA |

**Mô hình tư duy:** viết luật dưới dạng **bảng** trước (trạng thái × thao tác → trạng thái đích hoặc lỗi), rồi mới viết code. Code State tốt là bảng đó, viết sao cho compiler kiểm tra được.

## 3. Cơ chế hoạt động

### 3.1 Thao tác hợp lệ và không hợp lệ

```flow
title: Order uỷ thác cho trạng thái hiện tại; trạng thái tự chọn trạng thái kế tiếp
actors: OrderService, Order (context), Trạng thái hiện tại
OrderService -> Order (context): pay() | Đơn đang ở NEW.
Order (context) -> Trạng thái hiện tại: NEW.pay()
Trạng thái hiện tại --> Order (context): PAID | NEW tự quyết định trạng thái kế tiếp.
Order (context) -> Order (context): status = PAID
OrderService -> Order (context): ship() | Bỏ qua bước đóng gói.
Order (context) -> Trạng thái hiện tại: PAID.ship()
Trạng thái hiện tại -x Order (context): IllegalOrderTransitionException(PAID, ship) | PAID không cho phép ship: luật nằm trong chính trạng thái PAID.
Order (context) -x OrderService: lỗi 409, trạng thái giữ nguyên PAID
```

Lỗi "đơn đã giao vẫn huỷ được" không viết ra được nữa: `SHIPPED` không override `cancel()`, nên mặc định ném lỗi.

### 3.2 Trạng thái mang dữ liệu riêng

Thanh toán có trạng thái `Authorized` cần mã uỷ quyền và thời hạn, `Failed` cần lý do. Với `sealed interface` và `record`, dữ liệu chỉ tồn tại ở trạng thái có nghĩa:

```flow
title: Capture một thanh toán: dữ liệu đi theo trạng thái
actors: PaymentService, Authorized, Cổng thanh toán, Captured
PaymentService -> Authorized: capture(now) | Chỉ trạng thái Authorized mới có authCode.
Authorized -> Authorized: expiresAt sau now? | Guard: uỷ quyền còn hạn.
Authorized -> Cổng thanh toán: capture(authCode)
Cổng thanh toán --> Authorized: transactionId = TX-881
Authorized -> Captured: new Captured(TX-881) | Trạng thái mới mang dữ liệu mới; authCode không còn.
Captured --> PaymentService: trạng thái mới
```

Không thể đọc `authCode` của một thanh toán `Pending`: field đó không tồn tại ở kiểu ấy.

### 3.3 Ba cách biểu diễn một máy trạng thái

State pattern là một trong ba cách viết máy trạng thái, mỗi cách hợp một hoàn cảnh:

| Cách | Luật chuyển nằm ở | Hợp khi | Điểm yếu |
|---|---|---|---|
| `if`/`switch` rải trong service | Khắp nơi | Hai, ba trạng thái, ít thao tác | Luật bị lặp và lệch nhau (sự cố ở mục 1.1) |
| **State pattern** (enum có method, sealed + record) | Trong từng trạng thái | Mỗi trạng thái có **hành vi riêng** hoặc **dữ liệu riêng** | Khó nhìn toàn cảnh: luật rải qua nhiều nhánh |
| **Bảng chuyển** (`Map<(trạng thái, sự kiện), trạng thái kế>`) | Một bảng dữ liệu | Nhiều trạng thái, chuyển đơn giản, cần **xem/vẽ/cấu hình** luật | Hành vi riêng của từng trạng thái phải đặt ở nơi khác |

Một khác biệt tinh tế nằm ở **ai quyết định trạng thái kế tiếp**. Trong State pattern, chính trạng thái hiện tại quyết định (`NEW.pay()` trả `PAID`): luật phân tán, mỗi trạng thái chỉ biết các trạng thái ngay sau nó. Trong bảng chuyển, một nơi trung tâm quyết định: dễ kiểm tra toàn bộ đồ thị (có trạng thái nào không tới được không, có trạng thái "kẹt" không) nhưng xa với hành vi. Hai cách kết hợp được: enum có method cho hành vi, kèm test duyệt toàn bộ đồ thị (mục 4.4). Thư viện như Spring Statemachine cung cấp máy trạng thái đầy đủ (trạng thái lồng nhau, guard, action, lưu bền), đáng cân nhắc khi quy trình phức tạp hơn nhiều so với vòng đời đơn hàng.

### 3.4 Máy trạng thái gặp database và đồng thời

Máy trạng thái trong bộ nhớ đúng với một luồng; trong hệ thống thật, trạng thái nằm trong database và nhiều request chạm vào cùng một đơn:

1. **Hai chuyển trạng thái đồng thời**: khách bấm "Huỷ" đúng lúc callback "thanh toán thành công" tới. Cả hai đọc `NEW`, cả hai thấy thao tác hợp lệ, cả hai ghi. Không có kiểm soát, đơn có thể bị huỷ **sau khi** tiền đã được ghi nhận, hoặc ngược lại. `@Version` ở mục 4.2 làm bên ghi sau thất bại (optimistic locking); một câu `UPDATE` có điều kiện trên trạng thái nguồn làm điều tương tự ở mức SQL (mục 4.5).
2. **Thao tác lặp lại**: cổng thanh toán gửi lại callback khi không nhận được phản hồi. `PAID.pay()` ném lỗi là đúng về máy trạng thái, nhưng với callback lặp lại cùng mã giao dịch, phản hồi đúng là "đã xử lý rồi", không phải lỗi. Xử lý tính idempotent ở service (so mã giao dịch), không làm yếu luật của máy trạng thái.
3. **Lưu tên, không lưu số thứ tự**: `EnumType.STRING` (mục 4.2) để thêm trạng thái mới vào giữa enum không làm sai nghĩa mọi dòng cũ, điều sẽ xảy ra với `EnumType.ORDINAL`.
4. **Lịch sử chuyển**: bảng `order_status_history(order_id, from_status, to_status, at, by)` ghi mỗi lần chuyển, giúp trả lời khiếu nại "đơn bị huỷ lúc nào, bởi ai".

## 4. Sử dụng trong thực tế

### 4.1 `enum` có method

Mỗi hằng chỉ override thao tác hợp lệ; mặc định là ném lỗi.

```java
public enum OrderStatus {
    NEW {
        @Override OrderStatus pay()    { return PAID; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    PAID {
        @Override OrderStatus pack()   { return PACKED; }
        @Override OrderStatus cancel() { return CANCELLED; }      // service sẽ hoàn tiền
    },
    PACKED {
        @Override OrderStatus ship()   { return SHIPPED; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    SHIPPED   { @Override OrderStatus deliver() { return DELIVERED; } },
    DELIVERED { @Override OrderStatus refund()  { return REFUNDED; } },
    CANCELLED, REFUNDED;

    OrderStatus pay()     { throw invalid("pay"); }
    OrderStatus pack()    { throw invalid("pack"); }
    OrderStatus ship()    { throw invalid("ship"); }
    OrderStatus deliver() { throw invalid("deliver"); }
    OrderStatus cancel()  { throw invalid("cancel"); }
    OrderStatus refund()  { throw invalid("refund"); }

    IllegalOrderTransitionException invalid(String action) {
        return new IllegalOrderTransitionException(this, action);
    }
}
```

### 4.2 Entity uỷ thác, không có setter

```java
@Entity
public class Order {
    @Enumerated(EnumType.STRING)                  // lưu tên, không lưu số thứ tự
    private OrderStatus status = OrderStatus.NEW;
    @Version private long version;                // chống chuyển trạng thái đồng thời

    public void pay()    { this.status = status.pay(); }
    public void cancel() { this.status = status.cancel(); }
    public void ship()   { this.status = status.ship(); }
    public OrderStatus status() { return status; }
}
```

Tác dụng phụ (hoàn tiền, trả kho) nằm ở service, dựa trên trạng thái trước và sau; đừng nhét bean Spring vào `enum`.

```java
@Transactional
public void cancel(long orderId) {
    Order order = orders.getById(orderId);
    boolean wasPaid = order.status() == OrderStatus.PAID || order.status() == OrderStatus.PACKED;
    order.cancel();                               // luật chuyển nằm trong OrderStatus
    if (wasPaid) refunds.requestRefund(order);    // tác dụng phụ nằm ở service
    inventory.release(order.items());
}
```

Test luật chuyển bằng bảng, không cần database:

```java
@ParameterizedTest
@CsvSource({ "NEW,cancel,CANCELLED", "PAID,cancel,CANCELLED", "SHIPPED,cancel,ERROR", "DELIVERED,refund,REFUNDED" })
void transitions(OrderStatus from, String action, String expected) {
    assertThat(apply(from, action)).isEqualTo(expected);
}
```

### 4.3 Sealed + record khi trạng thái mang dữ liệu

```java
public sealed interface PaymentState {
    record Pending(Instant createdAt) implements PaymentState {}
    record Authorized(String authCode, Instant expiresAt) implements PaymentState {}
    record Captured(String transactionId) implements PaymentState {}
    record Failed(String reason, boolean retryable) implements PaymentState {}
}

static PaymentState capture(PaymentState state, PaymentClient client, Instant now) {
    return switch (state) {
        case PaymentState.Authorized a when a.expiresAt().isAfter(now) ->
            new PaymentState.Captured(client.capture(a.authCode()));
        case PaymentState.Authorized a -> new PaymentState.Failed("Hết hạn uỷ quyền", false);
        case PaymentState.Pending p  -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Captured c -> throw new IllegalPaymentTransitionException(state, "capture");
        case PaymentState.Failed f   -> throw new IllegalPaymentTransitionException(state, "capture");
    };
}
```

Không có `default`: thêm trạng thái mới vào `PaymentState` làm `switch` này lỗi biên dịch cho tới khi được xử lý (Java 21).

### 4.4 Kiểm tra toàn bộ đồ thị trạng thái bằng test

Bảng test ở mục 4.2 kiểm tra từng cặp; một test duyệt **mọi** cặp (trạng thái, thao tác) có thể kiểm tra tính chất của cả đồ thị: mọi trạng thái không phải điểm cuối đều có đường tới một điểm cuối, và không trạng thái nào bị bỏ quên.

```java
class OrderStatusGraphTest {

    static final Map<String, UnaryOperator<OrderStatus>> ACTIONS = Map.of(
            "pay", OrderStatus::pay, "pack", OrderStatus::pack, "ship", OrderStatus::ship,
            "deliver", OrderStatus::deliver, "cancel", OrderStatus::cancel, "refund", OrderStatus::refund);
    static final Set<OrderStatus> TERMINAL = EnumSet.of(OrderStatus.CANCELLED, OrderStatus.REFUNDED);

    static Set<OrderStatus> next(OrderStatus s) {
        Set<OrderStatus> result = EnumSet.noneOf(OrderStatus.class);
        ACTIONS.values().forEach(a -> {
            try { result.add(a.apply(s)); } catch (IllegalOrderTransitionException ignored) { }
        });
        return result;
    }

    @ParameterizedTest
    @EnumSource(OrderStatus.class)
    void everyStateCanReachATerminalState(OrderStatus start) {
        Deque<OrderStatus> todo = new ArrayDeque<>(List.of(start));
        Set<OrderStatus> seen = EnumSet.noneOf(OrderStatus.class);
        while (!todo.isEmpty()) {
            OrderStatus s = todo.pop();
            if (seen.add(s)) todo.addAll(next(s));
        }
        assertThat(seen).as("từ %s phải tới được trạng thái kết thúc", start).containsAnyElementsOf(TERMINAL);
    }

    @Test
    void terminalStatesAllowNothing() {
        TERMINAL.forEach(s -> assertThat(next(s)).as(s.name()).isEmpty());
    }
}
```

Thêm trạng thái `RETURNING` (khách đang gửi trả hàng) mà quên cho nó chuyển tiếp sang `REFUNDED` thì test thứ nhất hỏng: đơn sẽ kẹt mãi ở trạng thái đó. Cùng hàm `next()` có thể in ra bảng chuyển làm tài liệu, luôn khớp với code.

### 4.5 Chuyển trạng thái an toàn khi có đồng thời

Ngoài `@Version`, chuyển trạng thái có thể được bảo vệ bằng một câu `UPDATE` chỉ thành công khi trạng thái nguồn còn đúng (áp dụng mục 3.4, tình huống 1):

```java
public interface OrderStatusRepository extends Repository<Order, Long> {
    @Modifying
    @Query("update Order o set o.status = :to where o.id = :id and o.status in :allowedFrom")
    int transition(@Param("id") long id, @Param("allowedFrom") Set<OrderStatus> allowedFrom,
                   @Param("to") OrderStatus to);
}

@Transactional
public void cancel(long orderId) {
    int changed = statusRepo.transition(orderId,
            EnumSet.of(OrderStatus.NEW, OrderStatus.PAID, OrderStatus.PACKED), OrderStatus.CANCELLED);
    if (changed == 0) {
        throw new IllegalOrderTransitionException(orders.currentStatus(orderId), "cancel");   // đã đổi trước đó
    }
    // ... hoàn tiền, trả kho như mục 4.2
}
```

So với cách nạp entity rồi gọi `order.cancel()`: câu `UPDATE` có điều kiện không cần đọc trước và không bao giờ ghi đè (bài Khoá trong database), nhưng tập trạng thái nguồn hợp lệ bị lặp lại ở đây, ngoài `OrderStatus`. Muốn giữ một nguồn sự thật, sinh tập `allowedFrom` từ chính enum (lọc các trạng thái mà `cancel()` không ném lỗi), và có test khẳng định hai bên khớp nhau.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hai request chuyển trạng thái cùng lúc

- **Triệu chứng:** đơn vừa `CANCELLED` vừa có giao dịch thanh toán thành công.
- **Nguyên nhân:** State kiểm tra luật **trong bộ nhớ**. Hai request cùng đọc `NEW`, cả hai đều thấy hợp lệ, request ghi sau đè lên request ghi trước.

```flow
title: Hai request chuyển trạng thái cùng lúc, có @Version bảo vệ
actors: Request thanh toán, Database, Request huỷ
Request thanh toán -> Database: SELECT order: status=NEW, version=3
Request huỷ -> Database: SELECT order: status=NEW, version=3 | Cả hai cùng đọc thấy NEW nên đều coi chuyển trạng thái là hợp lệ.
Request thanh toán -> Database: UPDATE status=PAID, version=4 WHERE version=3
Database --> Request thanh toán: 1 dòng được cập nhật | Request ghi trước thành công.
Request huỷ -> Database: UPDATE status=CANCELLED, version=4 WHERE version=3
Database -x Request huỷ: 0 dòng: OptimisticLockException | version đã là 4 nên request ghi sau bị từ chối; nó phải đọc lại và sẽ thấy PAID.
```

- **Cách phát hiện:** đối soát định kỳ giữa trạng thái đơn và giao dịch thanh toán.
- **Cách sửa:** `@Version` (optimistic locking), hoặc câu lệnh có điều kiện `UPDATE orders SET status = 'CANCELLED' WHERE id = ? AND status = 'NEW'`.

### 5.2 Trạng thái đổi đi đường vòng

- **Triệu chứng:** đơn nhảy từ `NEW` sang `SHIPPED`.
- **Nguyên nhân:** entity vẫn có `setStatus()`, hoặc job batch cập nhật cột bằng SQL trực tiếp.
- **Cách sửa:** bỏ setter; job batch dùng cùng luật hoặc câu lệnh có điều kiện trạng thái nguồn.

### 5.3 Lưu `enum` bằng số thứ tự

- **Triệu chứng:** sau khi chèn `PACKED` vào giữa danh sách, hàng nghìn đơn cũ hiển thị sai trạng thái.
- **Nguyên nhân:** JPA mặc định lưu `enum` bằng `ORDINAL`.
- **Cách sửa:** luôn `@Enumerated(EnumType.STRING)`; đổi tên hằng đã lưu phải có migration.

:::tip Lưu lịch sử chuyển trạng thái
Bảng `order_status_history(order_id, from, to, action, actor, at)` ghi mỗi lần chuyển giúp trả lời "ai huỷ đơn này, lúc nào" và phát hiện bước nhảy bất thường. Ghi trong cùng transaction với lần chuyển.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Strategy | State |
|---|---|---|
| Ý định | Chọn một cách làm | Hành vi đổi theo vòng đời |
| Ai chọn object | Client / cấu hình, từ ngoài | Chính các state, từ trong |
| Các biến thể biết nhau? | Không | Có (trả về state kế tiếp) |
| Đổi trong vòng đời object | Hiếm | Thường xuyên, đó là mục đích |
| Ví dụ | Cách tính phí vận chuyển | `NEW → PAID → SHIPPED` |

```text
Ít trạng thái, ít thao tác                       -> enum + if
Nhiều trạng thái, nhiều thao tác                 -> State bằng enum có method
Mỗi trạng thái mang dữ liệu riêng                -> sealed interface + record
Hẹn giờ, lưu bền, nhiều bên, quy trình dài        -> thư viện state machine / workflow engine
Luôn kèm theo                                     -> @Version hoặc UPDATE có điều kiện
```

## 7. Góc phỏng vấn

:::interview "Strategy khác State ở điểm nào khi cấu trúc gần giống nhau?"
Cả hai: context giữ tham chiếu tới một interface hành vi. Strategy: client chọn từ ngoài, các strategy độc lập, không biết nhau (cách tính phí). State: hành vi đổi theo trạng thái nội tại, các state biết nhau và tự trả về state kế tiếp (đơn hàng). Điểm cộng: nêu cài bằng `enum` có method, lưu `EnumType.STRING`, chống chuyển đồng thời bằng `@Version`. Bị trừ điểm: "giống nhau về UML".
:::

:::interview "Máy trạng thái đơn hàng: enum, sealed + record hay Spring Statemachine? Lưu và chống chuyển đồng thời thế nào?"
`enum` có method cho phần lớn máy trạng thái nghiệp vụ: luật ở một file, test bằng bảng. Sealed + record khi trạng thái mang dữ liệu khác nhau. Thư viện hoặc workflow engine khi có hẹn giờ, nhiều bên, quy trình dài cần lưu bền. Lưu trạng thái dạng chuỗi, không có setter, tác dụng phụ ở service. State không chống ghi đồng thời: cần `@Version` hoặc `UPDATE ... WHERE status = :expected`; ghi lịch sử chuyển trạng thái để kiểm toán.
:::

## Key takeaways

- State: mỗi trạng thái biết thao tác hợp lệ và tự trả về trạng thái kế tiếp; context chỉ uỷ thác.
- enum có method là cách cài gọn nhất; sealed + record khi trạng thái mang dữ liệu riêng.
- State kiểm tra luật trong bộ nhớ, không chống ghi đồng thời: cần @Version hoặc UPDATE có điều kiện trạng thái nguồn.
- Lưu enum bằng STRING, bỏ setter trạng thái, tác dụng phụ đặt ở service.
- Strategy được chọn từ ngoài; State tự chuyển từ trong.
