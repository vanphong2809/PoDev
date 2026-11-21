---
id: art-mediator-pattern
slug: mediator-pattern
title: "Mediator pattern: gom phối hợp giữa nhiều thành phần về một chỗ"
summary: "Mediator gom phối hợp giữa nhiều thành phần về một chỗ: phiên checkout tính lại phí, voucher, thanh toán khi đổi địa chỉ; command bus; khác Observer và Facade; tránh để mediator thành God object."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 16
tags: [mediator, behavioral, coordination, command-bus, coupling]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-52, q-design-pattern-53]
relatedArticles: [observer-pattern, facade-pattern, chain-of-responsibility-pattern, memento-pattern]
---

Trong phiên checkout, đổi địa chỉ giao hàng làm phí vận chuyển đổi; phí vận chuyển đổi có thể làm voucher "miễn phí vận chuyển" hết hợp lệ; đổi tổng tiền làm phương thức "thanh toán khi nhận hàng" bật hoặc tắt. Nếu mỗi thành phần tự gọi các thành phần liên quan, số đường gọi tăng theo bình phương và không ai vẽ được toàn bộ. Mediator là pattern đặt **một điểm điều phối** ở giữa: các thành phần chỉ báo cho mediator, mediator quyết định ai cần cập nhật. Phỏng vấn hay hỏi Mediator trong câu so sánh với Observer và Facade.

## 1. Tổng quan: Mediator là gì và tại sao cần

Mục này trả lời: khi nào các thành phần gọi nhau trực tiếp trở thành vấn đề, và Mediator gỡ nó ra sao.

### 1.1 Vấn đề cần giải quyết

Phiên checkout của **ShopNow** có bốn thành phần: địa chỉ, báo giá vận chuyển, voucher, phương thức thanh toán. Ban đầu mỗi thành phần tự gọi những thành phần nó ảnh hưởng: địa chỉ gọi báo giá; báo giá gọi voucher và thanh toán; voucher gọi lại báo giá (vì voucher miễn phí vận chuyển đổi phí). Một lần đổi địa chỉ kích hoạt chuỗi gọi qua lại; có trường hợp voucher và báo giá gọi nhau vòng tròn tới khi tràn stack. Thêm thành phần thứ năm (điểm thưởng) phải sửa ba thành phần cũ.

```text
 Không có Mediator (n thành phần, tới n*(n-1) đường gọi)    Có Mediator (n đường)
   Address <----> Shipping                                  Address --+
      ^    \    /    ^                                      Shipping -+--> CheckoutSession
      |     \  /     |                                      Voucher --+     (mediator)
   Payment <--> Voucher                                     Payment --+
```

### 1.2 Mediator là gì

**Mediator** là pattern đóng gói **cách một nhóm object tương tác** vào một object riêng. Các thành phần (**colleague**) không tham chiếu nhau; chúng chỉ báo cho mediator khi có thay đổi, và mediator quyết định cập nhật những thành phần nào, theo thứ tự nào.

Hình dung đài kiểm soát không lưu: các máy bay không liên lạc trực tiếp với nhau để xin đường băng; tất cả nói chuyện với đài, đài điều phối thứ tự cất hạ cánh. Phép so sánh dừng ở chỗ: đài kiểm soát là chuyên môn riêng; mediator trong code dễ bị nhồi thêm mọi luật nghiệp vụ và phình thành God object.

### 1.3 Dùng để làm gì

- Phiên checkout, giỏ hàng, form nhiều bước: nhiều thành phần phụ thuộc lẫn nhau.
- Điều phối nhiều module trong một use case phức tạp, nơi các module có tương tác hai chiều.
- **Command bus / request dispatcher**: controller gửi command cho một mediator, mediator tìm handler phù hợp và chạy các bước chung (log, validate, transaction). Thư viện MediatR của .NET là ví dụ nổi tiếng; trong Java, ý tưởng tương tự xuất hiện ở các command bus tự viết hoặc framework như Axon.

### 1.4 Vì sao chọn Mediator (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Thành phần gọi nhau trực tiếp | Không thêm lớp | Mạng phụ thuộc chằng chịt, vòng lặp | 2 thành phần |
| Observer (sự kiện) | Lỏng, thêm bên nghe dễ | Thứ tự và vòng lặp khó kiểm soát; luồng khó đọc | Phản ứng độc lập, không cần thứ tự |
| **Mediator** | Luồng phối hợp ở một chỗ, thứ tự rõ | Mediator có thể phình to | Nhiều thành phần phụ thuộc lẫn nhau theo thứ tự |

**Khi nào không nên dùng:** quan hệ chỉ một chiều (A gọi B) và đơn giản; mediator chỉ thêm tầng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Observer pattern](observer-pattern).

- **Mục 2**: thuật ngữ.
- **Mục 3**: phiên checkout tính lại khi đổi địa chỉ; command bus kiểu mediator (có sơ đồ động).
- **Mục 4**: cài `CheckoutSession` và một command bus nhỏ.
- **Mục 5–6**: bẫy (God object, vòng lặp) và so sánh với Observer, Facade.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Mediator** | Object điều phối tương tác giữa các thành phần | `CheckoutSession` |
| **Colleague** | Thành phần tham gia, chỉ biết mediator | `ShippingQuote`, `VoucherSlot` |
| **Coupling hai chiều** | A gọi B và B gọi lại A | Voucher và báo giá gọi nhau |
| **Command bus** | Mediator nhận command và chuyển cho đúng handler | `bus.send(new PlaceOrder(...))` |
| **Pipeline behavior** | Bước chung chạy quanh mọi handler trong command bus | Log, validate, transaction |

**Mô hình tư duy:** với mỗi thay đổi, hỏi "**ai cần biết, theo thứ tự nào**". Nếu câu trả lời phụ thuộc vào trạng thái của nhiều thành phần cùng lúc, câu trả lời đó nên nằm ở một chỗ: mediator.

## 3. Cơ chế hoạt động

### 3.1 Đổi địa chỉ trong phiên checkout

```flow
title: Mediator tính lại theo thứ tự cố định khi địa chỉ thay đổi
actors: Khách, CheckoutSession (mediator), ShippingQuote, VoucherSlot, PaymentOptions
Khách -> CheckoutSession (mediator): addressChanged(Quận 7 -> Cần Thơ) | Thành phần địa chỉ chỉ báo cho mediator.
CheckoutSession (mediator) -> ShippingQuote: recalculate(address, cart) | Thứ tự do mediator quyết định: phí ship trước.
ShippingQuote --> CheckoutSession (mediator): 65.000 (trước đó 25.000)
CheckoutSession (mediator) -> VoucherSlot: revalidate(shippingFee=65.000) | Voucher "miễn phí ship tối đa 30.000" vẫn hợp lệ nhưng chỉ giảm 30.000.
VoucherSlot --> CheckoutSession (mediator): giảm 30.000
CheckoutSession (mediator) -> PaymentOptions: refresh(total, address) | Cần Thơ ngoài vùng hỗ trợ thanh toán khi nhận hàng.
PaymentOptions --> CheckoutSession (mediator): tắt COD
CheckoutSession (mediator) --> Khách: tổng mới, voucher đã điều chỉnh, COD không khả dụng
```

Không thành phần nào gọi thành phần khác; voucher không thể gọi ngược lại báo giá, nên vòng lặp ở mục 1.1 biến mất.

### 3.2 Command bus: mediator giữa controller và handler

```flow
title: Command bus: controller không biết handler nào xử lý
actors: OrderController, CommandBus (mediator), Các bước chung, PlaceOrderHandler
OrderController -> CommandBus (mediator): send(PlaceOrder(cartId, customerId))
CommandBus (mediator) -> Các bước chung: log, validate, mở transaction | Viết một lần cho mọi command.
CommandBus (mediator) -> CommandBus (mediator): tìm handler theo kiểu command
CommandBus (mediator) -> PlaceOrderHandler: handle(command)
PlaceOrderHandler --> CommandBus (mediator): OrderId
CommandBus (mediator) -> Các bước chung: commit, ghi metric theo tên command
CommandBus (mediator) --> OrderController: OrderId
```

Controller chỉ phụ thuộc `CommandBus`; mỗi use case là một handler nhỏ. Đổi lại, "Go to definition" từ controller không còn dẫn thẳng tới code xử lý; luồng phải tra qua kiểu command.

### 3.3 Từ lưới sang hình sao, và cái giá của trung tâm

N thành phần gọi nhau trực tiếp có thể tạo tới N(N−1)/2 mối liên kết: 4 thành phần là 6, 8 thành phần là 28. Mediator đổi lưới thành hình sao: mỗi thành phần chỉ biết mediator, tổng cộng N liên kết. Đổi lại, toàn bộ **logic phối hợp** dồn vào một chỗ, và đó vừa là ưu điểm (đọc một method là hiểu thứ tự) vừa là rủi ro (mediator lớn dần thành "god object" biết mọi chi tiết). Dấu hiệu cần tách: mediator chứa luật nghiệp vụ của từng thành phần (cách tính phí ship nằm trong `recalculate()` thay vì trong `ShippingQuote`), hoặc một mediator phục vụ nhiều luồng không liên quan.

Mediator dễ bị nhầm với hai pattern khác:

| | Mediator | Observer | Facade |
|---|---|---|---|
| Thành phần biết gì | Biết mediator, báo thay đổi cho nó | Subject không biết ai đang nghe | Không biết facade tồn tại |
| Ai quyết định phản ứng | Mediator, theo thứ tự nó đặt ra | Mỗi listener tự quyết | Facade, nhưng chỉ theo một chiều |
| Chiều giao tiếp | Hai chiều qua trung tâm | Một chiều: subject → listener | Một chiều: client → hệ thống con |

Một event bus nơi mọi thành phần phát và nghe sự kiện của nhau là dạng "mediator phân tán": bớt phụ thuộc trực tiếp hơn nữa, nhưng **mất thứ tự rõ ràng**, đúng thứ mà ví dụ checkout cần. Khi thứ tự cập nhật quan trọng, mediator tường minh như mục 4.1 dễ hiểu và dễ test hơn.

### 3.4 Tính lại từ đầu thay vì vá từng phần

`recalculate()` ở mục 4.1 không "sửa" kết quả cũ theo thay đổi vừa xảy ra; nó **tính lại toàn bộ** từ trạng thái hiện tại (giỏ hàng, địa chỉ, voucher đã chọn). Cách này có ba hệ quả tốt:

1. **Kết quả không phụ thuộc thứ tự thao tác**: đổi địa chỉ rồi áp voucher, hay áp voucher rồi đổi địa chỉ, đều cho cùng màn hình cuối.
2. **Không có trạng thái suy diễn bị lệch**: không có biến `currentFee` nào có thể quên cập nhật.
3. **Dễ test**: mỗi kết quả là một hàm của trạng thái đầu vào.

Cái giá là tính lại cả phần không đổi; khi một bước đắt (gọi API báo giá vận chuyển), bước đó tự cache theo đầu vào của nó (bài Decorator, mục cache) thay vì mediator cố gắng đoán bước nào cần chạy lại.

Mediator giữ trạng thái của **một phiên** (giỏ hàng của một khách), nên không được là bean singleton dùng chung: mỗi phiên một instance, tạo theo từng request từ dữ liệu đã lưu (mục 4.4).

## 4. Sử dụng trong thực tế

### 4.1 `CheckoutSession` làm mediator

Các thành phần nhận mediator qua constructor và chỉ báo thay đổi; mediator giữ thứ tự cập nhật.

```java
public class CheckoutSession {
    private final ShippingQuote shipping; private final VoucherSlot voucher; private final PaymentOptions payment;
    private Cart cart; private Address address;

    public CheckoutSession(Cart cart, ShippingQuote shipping, VoucherSlot voucher, PaymentOptions payment) {
        this.cart = cart; this.shipping = shipping; this.voucher = voucher; this.payment = payment;
    }

    public CheckoutView addressChanged(Address newAddress) { this.address = newAddress; return recalculate(); }
    public CheckoutView cartChanged(Cart newCart)         { this.cart = newCart;       return recalculate(); }
    public CheckoutView voucherApplied(String code)       { voucher.select(code);      return recalculate(); }

    private CheckoutView recalculate() {                       // thứ tự cập nhật ở đúng một chỗ
        long fee = shipping.quote(address, cart);
        long discount = voucher.discountFor(cart, fee);
        long total = cart.total() + fee - discount;
        List<PaymentMethod> methods = payment.availableFor(total, address);
        return new CheckoutView(cart.total(), fee, discount, total, methods);
    }
}
```

Mỗi thay đổi đi qua đúng một hàm `recalculate()`, theo thứ tự cố định. Thêm điểm thưởng là thêm một bước trong `recalculate()`; ba thành phần cũ không đổi. Các thành phần vẫn giữ luật của riêng chúng (cách tính phí, điều kiện voucher); mediator chỉ giữ **thứ tự và luồng dữ liệu**.

### 4.2 Command bus nhỏ

```java
public interface Command<R> {}
public interface CommandHandler<C extends Command<R>, R> {
    Class<C> type();
    R handle(C command);
}

@Component
public class CommandBus {
    private final Map<Class<?>, CommandHandler<?, ?>> handlers;
    private final TransactionTemplate tx; private final MeterRegistry registry;

    public CommandBus(List<CommandHandler<?, ?>> all, TransactionTemplate tx, MeterRegistry registry) {
        this.handlers = all.stream().collect(Collectors.toUnmodifiableMap(CommandHandler::type, h -> h));
        this.tx = tx; this.registry = registry;
    }

    @SuppressWarnings("unchecked")
    public <R> R send(Command<R> command) {
        var handler = (CommandHandler<Command<R>, R>) handlers.get(command.getClass());
        if (handler == null) throw new IllegalStateException("Không có handler cho " + command.getClass());
        return registry.timer("command", "type", command.getClass().getSimpleName())
            .record(() -> tx.execute(status -> handler.handle(command)));
    }
}
```

Trùng handler cho một kiểu command báo lỗi lúc khởi động (`toUnmodifiableMap`). Command bus đáng dùng khi có nhiều use case cần cùng một bộ bước chung; với vài use case, gọi service trực tiếp rõ ràng hơn.

### 4.3 Test mediator: kết quả không phụ thuộc thứ tự thao tác

Mediator tính lại từ đầu (mục 3.4) cho phép một kiểu test mạnh: mọi thứ tự thao tác dẫn tới cùng trạng thái phải cho cùng màn hình.

```java
class CheckoutSessionTest {
    ShippingQuote shipping = new FakeShippingQuote(Map.of("HCM", 25_000L, "CANTHO", 65_000L));
    VoucherSlot voucher = new VoucherSlot(voucherRepo());          // FREESHIP30: giảm phí ship tối đa 30.000
    PaymentOptions payment = new PaymentOptions(Set.of("HCM"));    // COD chỉ ở HCM

    @Test
    void movingToCanThoCapsFreeShipAndDisablesCod() {
        CheckoutSession s = new CheckoutSession(cart(500_000), shipping, voucher, payment);
        s.addressChanged(address("HCM"));
        s.voucherApplied("FREESHIP30");
        CheckoutView view = s.addressChanged(address("CANTHO"));

        assertThat(view.shippingFee()).isEqualTo(65_000);
        assertThat(view.discount()).isEqualTo(30_000);             // voucher bị giới hạn ở mức tối đa
        assertThat(view.total()).isEqualTo(535_000);
        assertThat(view.paymentMethods()).doesNotContain(PaymentMethod.COD);
    }

    @Test
    void orderOfActionsDoesNotMatter() {
        CheckoutView a = session().addressChanged(address("CANTHO"));
        CheckoutSession s2 = session();
        s2.addressChanged(address("CANTHO"));
        s2.voucherApplied("FREESHIP30");
        CheckoutView b = s2.voucherApplied("FREESHIP30");          // áp lại lần hai: không cộng dồn

        CheckoutSession s3 = session();
        s3.voucherApplied("FREESHIP30");
        CheckoutView c = s3.addressChanged(address("CANTHO"));

        assertThat(b).isEqualTo(c);                                 // record: so sánh theo giá trị
    }
}
```

Test thứ hai bắt đúng loại lỗi của phiên bản cũ ở mục 1.1 (kết quả phụ thuộc thành phần nào gọi trước), và lỗi áp voucher hai lần bị cộng dồn.

### 4.4 Giữ trạng thái phiên giữa các request

Mỗi thao tác của khách là một request HTTP riêng, có thể tới pod khác. Mediator vì vậy không sống trong bộ nhớ giữa các request: trạng thái nguồn (giỏ hàng, địa chỉ, mã voucher) được lưu, và mỗi request dựng lại mediator rồi tính lại.

```java
@Service
public class CheckoutService {
    private final CheckoutStateStore store;        // Redis: khoá checkout:{sessionId}, TTL 30 phút
    private final ShippingQuote shipping; private final VoucherSlot voucher; private final PaymentOptions payment;

    public CheckoutView changeAddress(String sessionId, long expectedVersion, Address address) {
        CheckoutState state = store.load(sessionId);
        if (state.version() != expectedVersion) {
            throw new StaleCheckoutException(sessionId);          // tab khác đã đổi phiên này: tải lại
        }
        CheckoutSession session = new CheckoutSession(state.cart(), shipping, voucher, payment);
        session.restore(state.address(), state.voucherCode());    // dựng lại mediator từ trạng thái nguồn
        CheckoutView view = session.addressChanged(address);
        store.save(sessionId, state.withAddress(address).nextVersion());
        return view;
    }
}
```

Các điểm quyết định:

1. **Chỉ lưu trạng thái nguồn**, không lưu phí ship hay tổng tiền đã tính: chúng được suy ra lại ở mỗi request (mục 3.4), nên không bao giờ lệch với giá hiện tại.
2. **Số phiên bản chống ghi đè giữa hai tab**: khách mở hai tab, đổi địa chỉ ở tab này và áp voucher ở tab kia; không có version, thao tác sau âm thầm xoá thao tác trước (lost update, kiểu optimistic locking của bài Khoá trong database).
3. **TTL của phiên** giới hạn dữ liệu bỏ dở; khi đặt hàng thật, giá được tính lại lần cuối trong transaction đặt hàng, không tin vào số đã hiển thị.

## 5. Bẫy thường gặp và sự cố

### 5.1 Mediator thành God object

- **Triệu chứng:** `CheckoutSession` 1.500 dòng, chứa luật tính phí, điều kiện voucher, danh sách tỉnh hỗ trợ COD.
- **Nguyên nhân:** chuyển cả luật của các thành phần vào mediator thay vì chỉ thứ tự phối hợp.
- **Cách phát hiện:** mediator có `if` về chi tiết nghiệp vụ của một thành phần.
- **Cách sửa:** luật về đúng thành phần; mediator chỉ giữ "ai cập nhật sau ai, với dữ liệu gì". Mediator quá lớn thì tách theo luồng.

### 5.2 Thành phần vẫn gọi nhau trực tiếp

- **Triệu chứng:** vẫn còn vòng lặp, thứ tự lại khó đoán.
- **Nguyên nhân:** một số thành phần giữ tham chiếu tới nhau "cho tiện".
- **Cách sửa:** thành phần chỉ phụ thuộc mediator; kiểm tra bằng test kiến trúc hoặc review phụ thuộc constructor.

### 5.3 Command bus che luồng code

- **Triệu chứng:** người mới không tìm được code xử lý một request; stack trace đi qua nhiều lớp generic.
- **Nguyên nhân:** áp command bus cho mọi thứ, kể cả use case đơn giản.
- **Cách sửa:** đặt tên handler theo command (`PlaceOrder` → `PlaceOrderHandler`), cùng package; chỉ dùng bus khi bước chung thật sự đáng giá.

:::pitfall Mediator gọi lại chính nó
Một thành phần, trong lúc được mediator cập nhật, lại báo thay đổi cho mediator, kích hoạt `recalculate()` lồng nhau. Thành phần được cập nhật bởi mediator không nên phát lại thông báo; hoặc mediator dùng cờ "đang tính lại" để bỏ qua thông báo lồng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Mediator | Observer | Facade |
|---|---|---|---|
| Hướng | Hai chiều: thành phần ↔ mediator | Một chiều: subject → listener | Một chiều: client → facade → subsystem |
| Thành phần biết bên giữa? | Có (báo cho mediator) | Subject không biết listener | Subsystem không biết facade |
| Thứ tự phản ứng | Mediator quyết định, rõ ràng | Không bảo đảm | Facade quyết định |
| Mục đích | Phối hợp nhiều thành phần phụ thuộc nhau | Báo cho bên quan tâm | Lối vào gọn cho client |

```text
Nhiều thành phần phụ thuộc lẫn nhau, cần thứ tự cập nhật?   -> Mediator
Nhiều bên phản ứng độc lập với một sự kiện?                  -> Observer
Client cần một lối vào gọn cho nhiều module?                 -> Facade
Nhiều use case cần chung bước log/validate/transaction?      -> command bus (mediator)
```

## 7. Góc phỏng vấn

:::interview "Mediator pattern là gì? Khác Observer và Facade thế nào?"
Mediator gom cách một nhóm object tương tác vào một object: các thành phần không tham chiếu nhau, chỉ báo cho mediator, mediator quyết định ai cập nhật theo thứ tự nào. Observer: một chiều, subject không biết listener, thứ tự không bảo đảm. Facade: một chiều, client gọi qua lối vào gọn, subsystem không biết facade. Ví dụ: phiên checkout tính lại phí, voucher, phương thức thanh toán khi đổi địa chỉ. Bị trừ điểm: nói Mediator và Observer là một.
:::

:::interview "Mediator trong backend có rủi ro gì? Command bus kiểu MediatR có đáng dùng không?"
Rủi ro lớn nhất là mediator thành God object khi chứa luật của thành phần; giữ nó chỉ với thứ tự và luồng dữ liệu, tách theo luồng khi lớn. Command bus là mediator giữa controller và handler, đáng dùng khi nhiều use case cần chung bước (log, validate, transaction, metric); cái giá là luồng code khó lần theo hơn, nên đặt tên và vị trí handler nhất quán và không áp cho use case đơn giản.
:::

## Key takeaways

- Mediator thay mạng gọi nhau chằng chịt bằng một điểm điều phối; thành phần chỉ biết mediator.
- Mediator giữ thứ tự và luồng dữ liệu; luật nghiệp vụ ở lại trong từng thành phần.
- Khác Observer: hai chiều và có thứ tự rõ; khác Facade: điều phối thành phần ngang hàng thay vì che subsystem.
- Command bus là mediator giữa controller và handler, đáng dùng khi có nhiều bước chung.
- Mediator chứa luật của thành phần là bắt đầu thành God object.
