---
id: art-behavioral-patterns-in-depth
slug: behavioral-patterns-in-depth
title: "Behavioral pattern chuyên sâu: State, Command, Chain of Responsibility"
summary: "Mô hình hoá vòng đời đơn hàng bằng State, đóng gói thao tác thành object để undo, xếp hàng và retry bằng Command, xếp các bước kiểm tra bằng Chain of Responsibility; nhận diện Iterator, Mediator, Visitor."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 21
tags: [behavioral, state, command, chain-of-responsibility, iterator, mediator, visitor, state-machine]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-02, q-design-pattern-19]
relatedArticles: [behavioral-patterns-basics, structural-patterns, design-patterns-in-spring, design-patterns-modern-java]
---

Một đơn hàng đi qua bảy trạng thái, mỗi thao tác (thanh toán, huỷ, giao hàng) chỉ hợp lệ ở vài trạng thái; một thao tác quản trị cần chạy nền, thử lại và hoàn tác; một đơn mới phải qua năm bước kiểm tra trước khi được nhận. Đó là ba bài toán State, Command và Chain of Responsibility sinh ra để giải. Ở phỏng vấn Middle, câu "Strategy khác State thế nào" và "Command dùng để làm gì" xuất hiện rất thường xuyên; câu trả lời tốt chỉ ra **ai đổi hành vi** và **vì sao phải biến thao tác thành object**.

## 1. Tổng quan: ba pattern này là gì và tại sao cần

Mục này trả lời: các vấn đề nào của code nghiệp vụ không giải được bằng Strategy hay Observer, và State, Command, Chain of Responsibility lấp chỗ trống đó ra sao.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở module đơn hàng của **ShopNow**:

- **Vòng đời đơn hàng nằm rải rác trong `switch`.** Đơn đi qua `NEW → PAID → PACKED → SHIPPED → DELIVERED`, có thể `CANCELLED` hoặc `REFUNDED`. Chín method (`pay`, `cancel`, `ship`...) mỗi cái có một khối `switch (status)` riêng. Một lần sửa quên một nhánh: đơn đã giao vẫn huỷ được, khách vừa nhận hàng vừa được hoàn tiền.
- **Thao tác quản trị không hoàn tác được.** Nhân viên đổi giá hàng loạt cho 5.000 sản phẩm theo một file Excel sai. Không có cách quay lại giá cũ; đội phải khôi phục từ bản sao lưu đêm trước. Thao tác này còn chạy đồng bộ trong request, nên timeout giữa chừng làm một nửa sản phẩm đổi giá, một nửa không.
- **Kiểm tra đơn hàng là một khối `if` lồng nhau.** Trước khi nhận đơn phải kiểm tra: giỏ hàng hợp lệ, không vượt hạn mức mua, địa chỉ giao được, điểm gian lận thấp. Thêm bước "khách bị khoá" phải chen vào giữa một method 150 dòng, và không ai chắc thứ tự đúng là gì.

### 1.2 State, Command, Chain of Responsibility là gì

- **State**: đối tượng thay đổi hành vi khi trạng thái bên trong thay đổi; mỗi trạng thái là một object (hoặc hằng `enum`) biết thao tác nào hợp lệ và trạng thái kế tiếp là gì.
- **Command**: đóng gói một yêu cầu thành object chứa đủ thông tin để thực hiện nó, nhờ đó yêu cầu có thể được lưu, xếp hàng, chạy lại, ghi log và hoàn tác.
- **Chain of Responsibility**: chuyền yêu cầu qua một chuỗi handler; mỗi handler xử lý, chuyển tiếp, hoặc dừng chuỗi.

Ba phép so sánh đời thường:

- **State** giống máy bán nước tự động: cùng một nút "trả hàng", khi chưa bỏ tiền thì máy báo lỗi, khi đã bỏ đủ tiền thì máy nhả lon. Hành vi phụ thuộc trạng thái của máy, không phụ thuộc người bấm.
- **Command** giống phiếu gọi món ở nhà hàng: yêu cầu được viết thành tờ phiếu, xếp vào hàng chờ của bếp, có thể huỷ trước khi nấu, và lưu lại để đối chiếu.
- **Chain of Responsibility** giống quy trình duyệt chi phí: trưởng nhóm duyệt dưới 5 triệu, trên mức đó chuyển trưởng phòng, trên nữa chuyển giám đốc; ai cũng có thể từ chối và dừng quy trình.

### 1.3 Dùng để làm gì

- **State**: vòng đời đơn hàng, thanh toán (`PENDING → AUTHORIZED → CAPTURED`), phiếu đổi trả, tài khoản (`ACTIVE`, `LOCKED`).
- **Command**: thao tác quản trị có undo, tác vụ nền xếp hàng trong database, job retry, nhật ký kiểm toán "ai làm gì lúc nào".
- **Chain of Responsibility**: kiểm tra đơn hàng nhiều bước, servlet filter, Spring Security filter chain, middleware.
- Thêm ba pattern để nhận diện: **Iterator** (duyệt dữ liệu mà không lộ cấu trúc, mọi `for-each` trong Java), **Mediator** (một object điều phối nhiều object để chúng không gọi nhau trực tiếp), **Visitor** (thêm thao tác mới cho một cây kiểu cố định).

### 1.4 Vì sao chọn các pattern này (và khi nào không)

| Bài toán | Cách thường gặp | Vấn đề | Pattern |
|---|---|---|---|
| Hành vi đổi theo trạng thái | `switch (status)` trong mỗi method | Luật chuyển trạng thái rải rác, dễ sót | State |
| Thao tác cần undo, xếp hàng, retry | Gọi method trực tiếp | Không lưu, không hoàn tác, không chạy lại được | Command |
| Nhiều bước kiểm tra tuần tự | `if` lồng nhau trong một method | Khó thêm, bớt, đổi thứ tự, khó test riêng | Chain of Responsibility |

**Khi nào không nên dùng:**

- Chỉ 2–3 trạng thái với một hai thao tác: một `enum` và vài `if` là đủ, không cần lớp State riêng.
- Thao tác không bao giờ cần lưu, xếp hàng hay hoàn tác: gọi method bình thường; Command chỉ thêm boilerplate.
- Các bước kiểm tra cố định, ít và không đổi: một method gọi lần lượt năm method private dễ đọc hơn một chuỗi handler.
- Máy trạng thái rất lớn, cần lưu bền, có hẹn giờ và sự kiện phức tạp: cân nhắc thư viện (Spring Statemachine) hoặc workflow engine thay vì tự viết.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Behavioral pattern cơ bản](behavioral-patterns-basics) (Strategy và Observer).

- **Mục 2**: thuật ngữ (transition, guard, invoker, receiver, short-circuit...).
- **Mục 3**: cơ chế từng pattern; Iterator, Mediator, Visitor ở mức nhận diện.
- **Mục 4**: viết lại vòng đời đơn hàng, thao tác đổi giá có undo, chuỗi kiểm tra đơn.
- **Mục 5**: bẫy khi chạy thật (chuyển trạng thái đồng thời, undo không thật sự hoàn tác...).
- **Mục 6–7**: so sánh với Strategy và cách trả lời phỏng vấn.

Đọc xong, bạn mô hình hoá được vòng đời một thực thể nghiệp vụ, biến thao tác thành object khi cần, và giải thích được Strategy khác State ở đâu.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom vai trò trong ba pattern chính và ba pattern nhận diện.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **State** | Một trạng thái cùng các thao tác hợp lệ ở trạng thái đó | `PAID`: cho phép `pack()`, `cancel()` |
| **Transition** | Việc chuyển từ trạng thái này sang trạng thái khác | `PAID --pack--> PACKED` |
| **Guard** | Điều kiện phải đúng thì mới được chuyển | Chỉ huỷ khi chưa giao cho hãng vận chuyển |
| **Command** | Object đóng gói một yêu cầu và tham số của nó | `ChangePriceCommand(sku, oldPrice, newPrice)` |
| **Invoker** | Thành phần nhận và chạy command, không biết command làm gì | `CommandRunner`, worker đọc hàng đợi |
| **Receiver** | Object thật sự thực hiện công việc | `ProductCatalog` |
| **Handler** | Một mắt xích trong chuỗi, xử lý hoặc chuyển tiếp | `PurchaseLimitCheck` |
| **Short-circuit** | Handler dừng chuỗi, các handler sau không chạy | Giỏ hàng rỗng: từ chối ngay |
| **Iterator** | Object duyệt lần lượt các phần tử của một tập hợp | `Iterator<Order>` |
| **Mediator** | Object trung gian điều phối nhiều object | Bộ điều phối form checkout |
| **Double dispatch** | Chọn method theo kiểu thật của **hai** object, nền của Visitor | `item.accept(visitor)` gọi `visitor.visit(this)` |

**Mô hình tư duy:** State đặt câu hỏi "**object đang ở đâu** trong vòng đời"; Command biến "**một việc cần làm**" thành dữ liệu; Chain of Responsibility trả lời "**ai** trong chuỗi xử lý yêu cầu này".

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc và luồng gọi của từng pattern, sau đó điểm qua Iterator, Mediator và Visitor.

### 3.1 State

Vòng đời đơn hàng của ShopNow viết dưới dạng máy trạng thái:

```text
          pay            pack            ship           deliver
  NEW ---------> PAID ---------> PACKED --------> SHIPPED -------> DELIVERED
   |              |                 |                                  |
   | cancel       | cancel          | cancel                           | refund
   v              v                 v                                  v
 CANCELLED     CANCELLED         CANCELLED                          REFUNDED
               (+ hoàn tiền)     (+ hoàn tiền, trả kho)
```

1. Mỗi trạng thái là một object (lớp riêng hoặc hằng `enum`) cài đặt cùng interface có đủ các thao tác: `pay()`, `pack()`, `ship()`, `cancel()`...
2. Thao tác không hợp lệ ở trạng thái đó ném lỗi (mặc định); thao tác hợp lệ trả về **trạng thái kế tiếp**.
3. Context (`Order`) giữ trạng thái hiện tại và **uỷ quyền** mọi thao tác cho nó: `this.status = status.cancel()`.
4. Luật chuyển trạng thái giờ nằm trong từng trạng thái, không rải rác trong các method của service.

Điểm khác cốt lõi với Strategy: các trạng thái **biết nhau** và **tự quyết định** trạng thái kế tiếp; client không chọn trạng thái từ bên ngoài.

### 3.2 Command

```flow
title: Command: yêu cầu được lưu lại, chạy sau và hoàn tác được
actors: Admin UI, CommandRunner, Bảng commands, ProductCatalog
Admin UI -> CommandRunner: submit(ChangePriceCommand) | Yêu cầu là một object chứa sku, giá cũ và giá mới.
CommandRunner -> Bảng commands: lưu command | Command là dữ liệu nên lưu được và chạy nền được.
CommandRunner -> ProductCatalog: cmd.execute(): setPrice(newPrice) | Worker lấy command ra và thực hiện.
CommandRunner -> Bảng commands: ghi lịch sử đã chạy | Lịch sử dùng cho kiểm toán và hoàn tác.
Admin UI -> CommandRunner: undo(batchId) | File Excel sai: yêu cầu hoàn tác cả lô.
CommandRunner -> Bảng commands: đọc lịch sử của lô
CommandRunner -> ProductCatalog: cmd.undo(): setPrice(oldPrice) | Hoàn tác theo thứ tự ngược, nhờ giá cũ đã lưu trong command.
```

1. Mỗi yêu cầu được tạo thành một object chứa **đủ dữ liệu** để thực hiện và để hoàn tác (giá cũ, giá mới).
2. Invoker chỉ biết interface `Command` (`execute()`, `undo()`), không biết bên trong là đổi giá hay khoá tài khoản.
3. Vì command là dữ liệu, invoker có thể lưu nó (database, hàng đợi), chạy sau, chạy lại khi lỗi, và ghi lịch sử để hoàn tác.

### 3.3 Chain of Responsibility

Có hai cách cài đặt. Cách GoF cổ điển: mỗi handler giữ tham chiếu `next` và tự gọi tiếp. Cách hay gặp trong Java hiện đại: một danh sách handler và một vòng lặp điều phối.

```text
 Cổ điển (linked)                  Danh sách (pipeline)
 h1.handle(req)                    for (check : checks) {
   -> xử lý hoặc next.handle(req)      result = check.apply(order)
 h2.handle(req)                        if (result.rejected()) return result  // short-circuit
   -> ...                          }
 Mỗi handler tự quyết định          Vòng lặp quyết định; handler chỉ trả
 có gọi tiếp hay không              "đạt" hoặc "từ chối kèm lý do"
```

1. Handler nhận yêu cầu, làm phần việc của mình.
2. Nếu không đạt (hoặc đã xử lý xong), dừng chuỗi; nếu không, chuyển cho handler kế tiếp.
3. Thứ tự handler là **một phần của luật nghiệp vụ**: kiểm tra rẻ đặt trước (giỏ hàng rỗng), kiểm tra đắt đặt sau (gọi dịch vụ chấm điểm gian lận).

Servlet `Filter` và Spring Security dùng biến thể có xử lý trước và sau: mỗi filter gọi `chain.doFilter(...)` ở giữa, nên chạy được code cả khi yêu cầu đi vào và khi kết quả đi ra.

### 3.4 Iterator, Mediator, Visitor: nhận diện là đủ

- **Iterator** cho phép duyệt một tập hợp mà không cần biết nó là mảng, danh sách liên kết hay dữ liệu đọc dần từ database. Java đưa pattern này vào ngôn ngữ: mọi class cài đặt `Iterable` dùng được trong vòng `for-each`.
- **Mediator** gom việc phối hợp giữa nhiều object vào một chỗ. Ví dụ: trên form checkout, đổi địa chỉ làm thay đổi phí vận chuyển, phí vận chuyển ảnh hưởng voucher miễn phí vận chuyển; thay vì các thành phần gọi nhau chằng chịt, một mediator nhận sự kiện và cập nhật các thành phần. Rủi ro: mediator phình thành God object.
- **Visitor** cho phép thêm thao tác mới (tính thuế, xuất báo cáo) cho một cây kiểu cố định (`Product`, `Combo`, `Gift`) mà không sửa các kiểu đó, nhờ double dispatch. Từ Java 21, `switch` với pattern matching trên `sealed interface` giải cùng bài toán ngắn gọn hơn nhiều; phần so sánh nằm ở bài [Design pattern trong Java hiện đại](design-patterns-modern-java).

## 4. Sử dụng trong thực tế

Mục này viết lại ba phần của module đơn hàng ShopNow.

### 4.1 State cho vòng đời đơn hàng

Với máy trạng thái vừa phải, `enum` có method là cách gọn nhất. Để ý mỗi hằng chỉ override thao tác hợp lệ của nó; mặc định là ném lỗi.

```java
public enum OrderStatus {
    NEW {
        @Override OrderStatus pay()    { return PAID; }
        @Override OrderStatus cancel() { return CANCELLED; }
    },
    PAID {
        @Override OrderStatus pack()   { return PACKED; }
        @Override OrderStatus cancel() { return CANCELLED; }   // service sẽ hoàn tiền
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

    private IllegalOrderTransitionException invalid(String action) {
        return new IllegalOrderTransitionException(this, action);
    }
}
```

Entity `Order` không có setter cho trạng thái; nó chỉ uỷ quyền cho `OrderStatus`:

```java
@Entity
public class Order {
    @Enumerated(EnumType.STRING)          // lưu tên trạng thái, không lưu số thứ tự
    private OrderStatus status = OrderStatus.NEW;
    @Version private long version;        // chống hai request chuyển trạng thái cùng lúc

    public void cancel() { this.status = status.cancel(); }
    public void ship()   { this.status = status.ship(); }
    public OrderStatus status() { return status; }
}
```

Lỗi "đơn đã giao vẫn huỷ được" giờ không thể xảy ra: `SHIPPED.cancel()` ném `IllegalOrderTransitionException`. Toàn bộ luật chuyển trạng thái đọc được ở một file, và test được bằng unit test không cần database.

Khi mỗi trạng thái cần **phụ thuộc** riêng (hoàn tiền cần `PaymentGateway`, trả kho cần `InventoryService`), giữ `enum` cho luật chuyển và để service thực hiện tác dụng phụ theo kết quả, thay vì nhét bean Spring vào `enum`.

### 4.2 Command cho đổi giá hàng loạt

Interface chung và một command cụ thể. Để ý command lưu cả giá cũ để có thể hoàn tác.

```java
public interface AdminCommand {
    void execute(ProductCatalog catalog);
    void undo(ProductCatalog catalog);
    String describe();                           // cho nhật ký kiểm toán
}

public record ChangePriceCommand(String sku, long oldPrice, long newPrice, String requestedBy)
        implements AdminCommand {
    public void execute(ProductCatalog c) { c.setPrice(sku, newPrice); }
    public void undo(ProductCatalog c)    { c.setPrice(sku, oldPrice); }
    public String describe() {
        return requestedBy + " đổi giá " + sku + ": " + oldPrice + " -> " + newPrice;
    }
}
```

Invoker chạy từng command, ghi lịch sử, và hoàn tác cả lô khi cần:

```java
@Service
public class PriceBatchRunner {
    private final ProductCatalog catalog;
    private final CommandLog commandLog;          // bảng lưu command theo batchId

    @Transactional
    public void run(String batchId, List<ChangePriceCommand> commands) {
        for (ChangePriceCommand cmd : commands) {
            cmd.execute(catalog);
            commandLog.append(batchId, cmd);      // lưu để hoàn tác và kiểm toán
        }
    }

    @Transactional
    public void undoBatch(String batchId) {
        List<AdminCommand> done = commandLog.findByBatch(batchId);
        for (int i = done.size() - 1; i >= 0; i--) {  // hoàn tác theo thứ tự ngược
            done.get(i).undo(catalog);
        }
        commandLog.markUndone(batchId);
    }
}
```

File Excel sai giờ được xử lý bằng một lời gọi `undoBatch(...)`. Vì command là `record` thuần dữ liệu, có thể lưu dạng JSON vào bảng hàng đợi để một worker chạy nền theo từng lô nhỏ, thay vì chạy 5.000 dòng trong một request.

### 4.3 Chain of Responsibility cho kiểm tra đơn hàng

Mỗi bước kiểm tra là một bean nhỏ; `@Order` quyết định thứ tự. Để ý handler không gọi handler kế tiếp, vòng lặp làm việc đó.

```java
public interface OrderCheck {
    CheckResult check(PlaceOrderRequest req);    // CheckResult.ok() hoặc rejected(code, message)
}

@Component @Order(10)
class NonEmptyCartCheck implements OrderCheck {
    public CheckResult check(PlaceOrderRequest r) {
        return r.items().isEmpty() ? CheckResult.rejected("EMPTY_CART", "Giỏ hàng trống") : CheckResult.ok();
    }
}

@Component @Order(30)
class PurchaseLimitCheck implements OrderCheck {
    private final OrderRepository orders;
    PurchaseLimitCheck(OrderRepository orders) { this.orders = orders; }
    public CheckResult check(PlaceOrderRequest r) {
        long boughtToday = orders.countTodayByCustomer(r.customerId());
        return boughtToday >= 20 ? CheckResult.rejected("LIMIT", "Vượt hạn mức mua trong ngày") : CheckResult.ok();
    }
}

@Service
public class OrderValidator {
    private final List<OrderCheck> checks;       // Spring inject theo thứ tự @Order
    public OrderValidator(List<OrderCheck> checks) { this.checks = checks; }

    public CheckResult validate(PlaceOrderRequest req) {
        for (OrderCheck c : checks) {
            CheckResult r = c.check(req);
            if (r.isRejected()) return r;        // short-circuit
        }
        return CheckResult.ok();
    }
}
```

Thêm bước "khách bị khoá" là thêm một bean với `@Order(20)`. Mỗi bước có unit test riêng. Bài toán thiết kế pipeline lớn hơn (xử lý trước và sau, xử lý lỗi, quan sát từng bước) thuộc bài [Thiết kế mở rộng được](extensible-design-patterns).

### 4.4 Iterator: duyệt đơn hàng theo trang

Báo cáo cuối tháng cần duyệt hàng triệu đơn mà không nạp hết vào bộ nhớ. Một `Iterable` tự đọc theo trang cho phép nơi dùng viết `for-each` bình thường.

```java
public class PagedOrders implements Iterable<Order> {
    private final OrderRepository repo; private final int pageSize;
    public PagedOrders(OrderRepository repo, int pageSize) { this.repo = repo; this.pageSize = pageSize; }

    @Override
    public Iterator<Order> iterator() {
        return new Iterator<>() {
            private long lastId = 0;
            private Iterator<Order> page = Collections.emptyIterator();

            public boolean hasNext() {
                if (!page.hasNext()) {
                    List<Order> next = repo.findNextPage(lastId, pageSize);  // WHERE id > ? ORDER BY id LIMIT ?
                    if (next.isEmpty()) return false;
                    lastId = next.get(next.size() - 1).id();
                    page = next.iterator();
                }
                return true;
            }
            public Order next() {
                if (!hasNext()) throw new NoSuchElementException();
                return page.next();
            }
        };
    }
}
```

Nơi dùng chỉ viết `for (Order o : new PagedOrders(repo, 1_000))`, không biết dữ liệu được đọc theo trang bằng điều kiện `id > lastId` (keyset pagination). Đây là giá trị của Iterator: giấu cách lấy dữ liệu sau một giao diện duyệt chuẩn.

## 5. Bẫy thường gặp và sự cố

Ba pattern này đúng trên giấy nhưng có những bẫy chỉ lộ ra khi chạy với dữ liệu và tải thật.

### 5.1 Hai request chuyển trạng thái cùng lúc

- **Triệu chứng:** đơn vừa ở trạng thái `CANCELLED` vừa có giao dịch thanh toán thành công; khách bị trừ tiền cho đơn đã huỷ.
- **Nguyên nhân:** request "thanh toán" và "huỷ" cùng đọc đơn ở trạng thái `NEW`, cả hai đều thấy chuyển trạng thái hợp lệ, request ghi sau đè lên request ghi trước. Pattern State kiểm tra luật trong bộ nhớ, không chống được ghi đồng thời.
- **Cách phát hiện:** đối soát định kỳ giữa trạng thái đơn và giao dịch thanh toán; log có hai lần chuyển trạng thái từ cùng một trạng thái gốc.
- **Cách sửa:** optimistic locking bằng `@Version` như mục 4.1 (request ghi sau nhận `OptimisticLockException` và phải đọc lại), hoặc câu lệnh có điều kiện `UPDATE orders SET status = 'CANCELLED' WHERE id = ? AND status = 'NEW'`.

Sơ đồ động dưới đây cho thấy `@Version` chặn request ghi sau thế nào:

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

### 5.2 Trạng thái bị đổi đi đường vòng

- **Triệu chứng:** đơn nhảy từ `NEW` sang `SHIPPED`, không qua các bước giữa.
- **Nguyên nhân:** entity vẫn có `setStatus()`, hoặc một job batch cập nhật cột `status` bằng SQL trực tiếp, bỏ qua luật chuyển.
- **Cách phát hiện:** tìm mọi chỗ ghi cột `status`; bảng lịch sử trạng thái có bước nhảy không hợp lệ.
- **Cách sửa:** bỏ setter, mọi thay đổi đi qua method nghiệp vụ; job batch cũng gọi qua cùng luật hoặc dùng câu lệnh có điều kiện trạng thái nguồn.

### 5.3 Lưu `enum` bằng số thứ tự

- **Triệu chứng:** sau khi thêm trạng thái `PACKED` vào giữa danh sách, hàng nghìn đơn cũ hiển thị sai trạng thái.
- **Nguyên nhân:** JPA mặc định lưu `enum` bằng `ORDINAL` (số thứ tự); chèn hằng mới làm lệch mọi số phía sau.
- **Cách sửa:** luôn dùng `@Enumerated(EnumType.STRING)`, và không đổi tên hằng đã lưu mà không có migration.

### 5.4 Undo không thật sự hoàn tác được

- **Triệu chứng:** đã hoàn tác lô đổi giá, nhưng khách đã đặt hàng với giá sai trong 20 phút đó, và email khuyến mãi đã gửi.
- **Nguyên nhân:** `undo()` chỉ đảo được trạng thái mà command trực tiếp thay đổi; tác dụng phụ đã lan ra ngoài (đơn hàng, email, hệ thống khác) không quay lại được.
- **Cách sửa:** nói rõ phạm vi của undo; với thao tác có tác dụng phụ ra ngoài, dùng **hành động bù trừ** (compensating action) có nghiệp vụ riêng, hoặc chạy thử trên bản nháp và duyệt trước khi áp dụng.

:::pitfall Thứ tự trong chuỗi là luật nghiệp vụ ẩn
Hai handler cùng `@Order(20)` hoặc thiếu `@Order` thì thứ tự không được bảo đảm. Nếu kiểm tra gian lận (gọi API ngoài, đắt) chạy trước kiểm tra giỏ hàng rỗng (rẻ), hệ thống tốn tiền vô ích. Đặt khoảng cách thứ tự (10, 20, 30) để chèn bước mới, và viết một test khẳng định thứ tự của danh sách handler.
:::

## 6. Trade-off, so sánh và khi nào không dùng

State và Command đều hay bị nhầm với Strategy vì cấu trúc gần giống. Bảng dưới phân biệt bằng ý định.

| | Strategy | State | Command |
|---|---|---|---|
| Ý định | Chọn một cách làm | Hành vi đổi theo vòng đời | Biến yêu cầu thành dữ liệu |
| Ai chọn object | Client / cấu hình, từ ngoài | Chính các state, từ trong | Người tạo yêu cầu |
| Các biến thể biết nhau? | Không | Có (trả về state kế tiếp) | Không |
| Có được lưu, xếp hàng, hoàn tác? | Hiếm | Lưu trạng thái hiện tại | Đó là mục đích chính |
| Ví dụ | Cách tính phí vận chuyển | `NEW → PAID → SHIPPED` | Đổi giá có undo |

```text
Hành vi phụ thuộc trạng thái, có luật chuyển rõ?
  - Ít trạng thái, ít thao tác                  -> enum + if
  - Nhiều trạng thái, nhiều thao tác             -> State (enum có method)
  - Lưu bền, hẹn giờ, sự kiện phức tạp           -> thư viện state machine / workflow
Thao tác cần lưu, chạy nền, retry, undo, kiểm toán? -> Command
Nhiều bước kiểm tra/xử lý tuần tự, hay thêm bớt?   -> Chain of Responsibility
Ít bước, cố định                                   -> gọi lần lượt các method
```

## 7. Góc phỏng vấn

Câu hỏi về nhóm này thường so sánh với Strategy; hãy luôn trả lời bằng câu "ai quyết định".

:::interview "Strategy khác State ở điểm nào khi cấu trúc gần giống nhau?"
Cả hai: context giữ tham chiếu tới một interface hành vi. Strategy: client chọn thuật toán từ ngoài, các strategy độc lập, không biết nhau (cách tính phí). State: hành vi đổi theo trạng thái nội tại, các state biết nhau và tự trả về state kế tiếp (đơn hàng NEW → PAID → SHIPPED). Điểm cộng: nêu cách cài bằng `enum` có method, lưu trạng thái bằng `EnumType.STRING`, chống chuyển đồng thời bằng `@Version`. Bị trừ điểm: chỉ nói "giống nhau về UML".
:::

:::interview "Command pattern dùng để làm gì? Khác Strategy thế nào?"
Command đóng gói một yêu cầu thành object chứa đủ dữ liệu để thực hiện, nhờ đó có thể lưu, xếp hàng, chạy nền, retry, ghi kiểm toán và undo (lưu cả giá trị cũ). Strategy đóng gói **cách làm**, được chọn và dùng ngay; Command đóng gói **việc cần làm**, có thể chạy lúc khác, ở nơi khác. Điểm cộng: nói giới hạn của undo khi đã có tác dụng phụ ra ngoài, và rằng `Runnable` hay message trong hàng đợi chính là Command. Bị trừ điểm: không nêu được lợi ích nào ngoài "tách code".
:::

## Key takeaways

- State: mỗi trạng thái biết thao tác hợp lệ và tự trả về trạng thái kế tiếp; enum có method là cách cài gọn nhất.
- Pattern State không chống ghi đồng thời: cần @Version hoặc UPDATE có điều kiện trạng thái nguồn.
- Command biến yêu cầu thành dữ liệu để lưu, xếp hàng, retry, kiểm toán và undo; undo không xoá được tác dụng phụ đã lan ra ngoài.
- Chain of Responsibility: mỗi bước một handler, có short-circuit; thứ tự là luật nghiệp vụ, phải cố định và có test.
- Strategy: client chọn từ ngoài; State: tự chuyển từ trong; Command: việc cần làm, chạy lúc khác được.
