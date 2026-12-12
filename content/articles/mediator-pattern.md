---
id: art-mediator-pattern
slug: mediator-pattern
title: "Mediator pattern: gom phối hợp giữa nhiều thành phần về một chỗ"
summary: "Gỡ mạng gọi chéo trong phiên checkout Java/Spring bằng Mediator: tính lại từ trạng thái nguồn, quản lý phiên đa pod với optimistic lock, đánh giá Command Bus kiểu MediatR và điểm dừng tránh God Object."
topic: design-pattern
subtopic: "Behavioral"
level: intermediate
readTimeMin: 22
tags: [mediator, behavioral, coordination, command-bus, coupling]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-52, q-design-pattern-53]
relatedArticles: [observer-pattern, facade-pattern, chain-of-responsibility-pattern, memento-pattern]
---

Trong màn hình checkout thực tế, chỉ một thao tác đổi địa chỉ giao hàng của khách đã kéo theo cả dây chuyền: phí ship tăng, voucher miễn phí vận chuyển bị giảm mức hỗ trợ, tổng tiền đổi và phương thức thanh toán COD bị khoá. Khi mỗi thành phần tự gọi chéo các thành phần còn lại để đồng bộ, codebase nhanh chóng thành mạng nhện không ai dám sửa và đôi khi nổ luôn `StackOverflowError`. Bài này chỉ cách dùng **Mediator** để gom toàn bộ logic điều phối về một chỗ trong Java 21 / Spring Boot 3, cách giữ phiên checkout an toàn trên nhiều pod, và đánh giá thẳng thắn xem Command Bus kiểu MediatR có đáng dùng trong dự án Spring hay không.

*(Đã nắm khái niệm Mediator? Bạn có thể nhảy thẳng xuống Mục 2 để xem cách viết `CheckoutSession` không phụ thuộc thứ tự thao tác, hoặc Mục 3 để cân nhắc Command Bus trong Spring Boot.)*

## 1. Bài toán thực tế và bản chất của Mediator

### 1.1 Nỗi đau trong codebase: mạng gọi chéo trong phiên checkout

Trong luồng checkout của **ShopNow**, ban đầu chỉ có bốn thành phần: địa chỉ giao hàng, báo giá vận chuyển (`ShippingQuote`), voucher (`VoucherSlot`) và phương thức thanh toán (`PaymentOptions`). Để "tiện cập nhật", từng thành phần giữ tham chiếu tới những thành phần nó ảnh hưởng:

```java
// TRƯỚC KHI DÙNG MEDIATOR: các thành phần gọi chéo nhau trực tiếp
class ShippingQuote {
    private VoucherSlot voucher;
    private PaymentOptions payment;

    void recalculate(Address address, Cart cart) {
        long fee = quoteFromCarrier(address, cart);
        voucher.onShippingFeeChanged(fee);      // báo cho voucher tính lại
        payment.refresh(cart.total() + fee, address);
    }
}

class VoucherSlot {
    private ShippingQuote shipping;
    private PaymentOptions payment;

    void onShippingFeeChanged(long fee) {
        if (currentVoucher.isFreeShip()) {
            shipping.applyFreeShipCap(30_000);  // điểm nổ: gọi ngược lại ShippingQuote!
        }
        payment.refresh(recomputedTotal(), currentAddress);
    }
}
```

Đoạn code trên sinh ra ba nỗi đau rất quen trong các PR kéo dài:

- **Vòng lặp gọi ngược (ping-pong):** `ShippingQuote` cập nhật làm `VoucherSlot` tính lại, `VoucherSlot` áp freeship lại gọi ngược về `ShippingQuote` khiến hệ thống rơi vào đệ quy vô hạn hoặc lệch tổng tiền tuỳ vào việc khách chọn địa chỉ trước hay nhập voucher trước.
- **Chi phí mở rộng tăng theo cấp số nhân:** khi Product yêu cầu thêm "Điểm thưởng" (giảm tiền theo điểm, ảnh hưởng ngược lại điều kiện tổng đơn tối thiểu của voucher và COD), bạn phải mở cả 3–4 class cũ ra sửa constructor và thêm lời gọi chéo.
- **Unit test thành ác mộng:** muốn test riêng `ShippingQuote` phải mock cả `VoucherSlot` và `PaymentOptions`, dù nhiệm vụ thật của nó chỉ là tính phí vận chuyển.

### 1.2 Bản chất và mô hình tư duy

**Mediator** là pattern đóng gói **cách một nhóm object tương tác với nhau** vào một object điều phối trung tâm. Các thành phần tham gia (**colleague** — những object cùng phối hợp trong một ngữ cảnh) không giữ tham chiếu trực tiếp tới nhau; chúng chỉ nhận dữ liệu và báo thay đổi cho mediator, còn mediator quyết định **ai cần chạy tiếp và theo thứ tự nào**.

Về mặt cấu trúc, với $N$ thành phần có **coupling hai chiều** (A gọi B và B gọi ngược lại A), số đường liên kết có thể lên tới $N(N-1)/2$ (4 thành phần có 6 cạnh, 8 thành phần có 28 cạnh). Mediator biến mạng lưới đó thành mô hình hình sao với đúng $N$ đường:

```text
  Gọi chéo trực tiếp (lưới)          Có Mediator (hình sao)

  Address <----> Shipping            Address  --+
     ^     \  /     ^                Shipping --+--> CheckoutSession
     |      \/      |                Voucher  --+      (Mediator)
     |      /\      |                Payment  --+
  Payment <----> Voucher
```

Hãy hình dung đài kiểm soát không lưu: phi công các máy bay không tự liên lạc trực tiếp với nhau để tranh đường băng; tất cả báo trạng thái về đài và đài quyết định thứ tự cất hạ cánh. Trong code backend cũng vậy: **mỗi khi câu trả lời cho câu hỏi "ai cập nhật sau ai?" phụ thuộc vào trạng thái của nhiều thành phần cùng lúc, logic điều phối đó nên nằm ở một mediator duy nhất.**

Điểm giới hạn của phép so sánh: đài kiểm soát chỉ điều phối chứ không tự lái máy bay; trong codebase, nếu bạn tiện tay nhồi luôn công thức tính phí ship hay luật voucher vào mediator, nó sẽ biến thành một **God Object** còn tệ hơn mạng gọi chéo ban đầu.

## 2. Điều phối checkout theo thứ tự cố định với Mediator

Mục này đi trọn vòng refactor phiên checkout của ShopNow: cố định thứ tự tính toán, tránh trạng thái lệch khi đổi thứ tự thao tác, lưu phiên an toàn giữa nhiều pod HTTP và viết unit test kiểm chứng.

### 2.1 Nguyên lý: tính lại toàn bộ từ trạng thái nguồn

Sơ đồ dưới đây cho thấy luồng khi khách đổi địa chỉ từ Quận 7 (TP.HCM) sang Cần Thơ. Thay vì để `ShippingQuote` tự đi gõ cửa `VoucherSlot` và `PaymentOptions`, `CheckoutSession` đứng giữa nắm trọn thứ tự:

```flow
title: Mediator tính lại theo thứ tự cố định khi đổi địa chỉ
actors: CheckoutSession, ShippingQuote, VoucherSlot, PaymentOptions
CheckoutSession -> ShippingQuote: quote(Cần Thơ, cart) | Bước 1: tính lại phí ship trước.
ShippingQuote --> CheckoutSession: 65.000 (cũ 25.000)
CheckoutSession -> VoucherSlot: discountFor(cart, 65.000) | Bước 2: voucher freeship tối đa 30.000.
VoucherSlot --> CheckoutSession: giảm 30.000
CheckoutSession -> PaymentOptions: availableFor(total, Cần Thơ) | Bước 3: Cần Thơ không hỗ trợ COD.
PaymentOptions --> CheckoutSession: [VNPAY, MOMO] (tắt COD)
note: Thứ tự cập nhật cố định ở 1 hàm; voucher không thể gọi ngược lại phí ship
```

Một kỹ thuật cực kỳ thực dụng ở đây là **tính lại toàn bộ từ trạng thái nguồn (recompute from source state)** thay vì cố "vá từng phần" dựa trên sự kiện vừa xảy ra:

1. **Kết quả bất biến theo thứ tự thao tác:** đổi địa chỉ trước rồi áp voucher, hay áp voucher trước rồi đổi địa chỉ, luôn ra đúng một màn hình cuối.
2. **Không bao giờ lệch dữ liệu suy diễn:** không lưu biến trung gian `currentShippingFee` hay `currentDiscount` nên không có chuyện quên cập nhật một biến nào đó.
3. **Bước nào đắt thì tự cache ở chính bước đó:** nếu gọi API hãng vận chuyển tốn thời gian, hãy bọc `ShippingQuote` bằng cache theo `(address, weight)` thay vì để mediator đoán xem có cần gọi lại hay không.

### 2.2 Refactor `CheckoutSession` và quản lý phiên đa pod trong Spring Boot 3

Trong code sau khi refactor, ba thành phần `ShippingQuote`, `VoucherSlot` và `PaymentOptions` hoàn toàn không biết đến nhau. `CheckoutSession` chỉ giữ trạng thái nguồn của một phiên và thứ tự phối hợp trong `recalculate()`:

```java
public record CheckoutView(
    long subtotal, long shippingFee, long discount,
    long total, List<PaymentMethod> paymentMethods
) {}

public class CheckoutSession {
    private final ShippingQuote shipping;
    private final VoucherSlot voucher;
    private final PaymentOptions payment;
    private Cart cart;
    private Address address;

    public CheckoutSession(Cart cart, ShippingQuote shipping,
                           VoucherSlot voucher, PaymentOptions payment) {
        this.cart = cart;
        this.shipping = shipping;
        this.voucher = voucher;
        this.payment = payment;
    }

    public CheckoutView addressChanged(Address newAddress) {
        this.address = newAddress;
        return recalculate();
    }

    public CheckoutView voucherApplied(String code) {
        voucher.select(code);
        return recalculate();
    }

    private CheckoutView recalculate() {
        long fee = shipping.quote(address, cart);
        long discount = voucher.discountFor(cart, fee);
        long total = Math.max(0, cart.total() + fee - discount);
        List<PaymentMethod> methods = payment.availableFor(total, address);
        return new CheckoutView(cart.total(), fee, discount, total, methods);
    }
}
```

Khi triển khai lên backend chạy nhiều pod Kubernetes, mỗi thao tác của khách là một HTTP request độc lập có thể rơi vào các pod khác nhau. **Tuyệt đối không giữ `CheckoutSession` trong bean `@Service` singleton** vì nó mang trạng thái riêng của từng khách. Thay vào đó, chỉ lưu **trạng thái nguồn** (`cart`, `address`, `voucherCode`, `version`) vào Redis với TTL (ví dụ 30 phút), và dựng lại `CheckoutSession` theo từng request:

```java
@Service
public class CheckoutService {
    private final CheckoutStateStore store; // Redis: checkout:{sessionId}, TTL 30m
    private final ShippingQuote shipping;
    private final VoucherSlot voucher;
    private final PaymentOptions payment;

    public CheckoutService(CheckoutStateStore store, ShippingQuote shipping,
                           VoucherSlot voucher, PaymentOptions payment) {
        this.store = store;
        this.shipping = shipping;
        this.voucher = voucher;
        this.payment = payment;
    }

    public CheckoutView changeAddress(String sessionId, long expectedVersion, Address addr) {
        CheckoutState state = store.load(sessionId);
        if (state.version() != expectedVersion) {
            throw new StaleCheckoutException(sessionId); // chống ghi đè giữa 2 tab
        }
        CheckoutSession session = new CheckoutSession(state.cart(), shipping, voucher, payment);
        session.restore(state.address(), state.voucherCode());
        CheckoutView view = session.addressChanged(addr);
        store.save(sessionId, state.withAddress(addr).nextVersion());
        return view;
    }
}
```

Ba lưu ý production quan trọng ở đoạn trên:

- **Chỉ lưu trạng thái nguồn, không lưu số đã tính:** phí ship hay tổng tiền được tính lại mỗi request, nên giá hiển thị luôn khớp với biểu phí mới nhất.
- **Chống lost update bằng `expectedVersion`:** nếu khách mở hai tab, tab A đổi địa chỉ còn tab B áp voucher, không có cơ chế kiểm tra version (optimistic locking) thì request sau sẽ âm thầm ghi đè thao tác của tab trước.
- **Tính giá lần cuối khi bấm đặt hàng:** số trên `CheckoutView` chỉ để hiển thị; khi tạo đơn thật trong `@Transactional`, luôn tính lại toàn bộ từ dữ liệu nguồn trong DB.

### 2.3 Unit test kiểm chứng tính bất biến theo thứ tự thao tác

Vì `CheckoutView` là Java `record` (so sánh theo giá trị) và mọi thành phần đều tách rời, bạn viết được bài test cực mạnh mà không cần khởi động Spring context — bắt chính xác lỗi thứ tự và lỗi cộng dồn voucher của bản cũ:

```java
class CheckoutSessionTest {
    private final ShippingQuote shipping = (addr, cart) ->
        "HCM".equals(addr.province()) ? 25_000L : 65_000L;
    private final PaymentOptions payment = (total, addr) ->
        "HCM".equals(addr.province())
            ? List.of(PaymentMethod.COD, PaymentMethod.VNPAY)
            : List.of(PaymentMethod.VNPAY);

    @Test
    void orderOfActionsDoesNotChangeFinalCheckoutView() {
        CheckoutSession s1 = new CheckoutSession(cart(500_000), shipping, new VoucherSlot(), payment);
        s1.addressChanged(address("CANTHO"));
        CheckoutView viewA = s1.voucherApplied("FREESHIP30");

        CheckoutSession s2 = new CheckoutSession(cart(500_000), shipping, new VoucherSlot(), payment);
        s2.voucherApplied("FREESHIP30");
        CheckoutView viewB = s2.addressChanged(address("CANTHO"));

        assertThat(viewA).isEqualTo(viewB);
        assertThat(viewA.total()).isEqualTo(535_000L);
        assertThat(viewA.paymentMethods()).doesNotContain(PaymentMethod.COD);
    }
}
```

## 3. Command Bus trong Spring Boot 3: Mediator giữa Controller và Handler

Trong thế giới .NET, nhiều kỹ sư biết đến Mediator thông qua thư viện **MediatR** (pattern **Command Bus** — bộ trung gian nhận một object `Command`, chạy các bước dùng chung rồi chuyển tới đúng `Handler`). Khi chuyển sang Java/Spring, rất nhiều team tự đặt câu hỏi: có nên dựng một `CommandBus` tương tự không?

### 3.1 Cơ chế và triển khai gọn với Spring DI

Luồng đi qua `CommandBus` giúp controller hoàn toàn tách khỏi danh sách service bên dưới; mọi bước cắt ngang (**pipeline behavior** — giống Chain of Responsibility / Decorator bọc quanh handler) như ghi metric, validate, audit log, mở transaction được viết một lần duy nhất:

```flow
title: Command Bus làm mediator giữa Controller và Handler
actors: OrderController, CommandBus, Pipeline, PlaceOrderHandler
OrderController -> CommandBus: send(PlaceOrder(cartId, userId)) | Controller chỉ phụ thuộc CommandBus.
CommandBus -> Pipeline: log, validate, mở transaction | Bước chung áp dụng cho mọi command.
Pipeline -> PlaceOrderHandler: handle(command) | Bus định tuyến theo kiểu command.
PlaceOrderHandler --> Pipeline: OrderId
Pipeline --> CommandBus: commit, ghi metric theo tên command
CommandBus --> OrderController: OrderId
```

Trong Spring Boot 3, bạn không cần thư viện ngoài hay reflection phức tạp để làm một `CommandBus` gọn, an toàn kiểu dữ liệu và báo lỗi ngay lúc khởi động nếu có hai handler đăng ký trùng một command:

```java
public interface Command<R> {}

public interface CommandHandler<C extends Command<R>, R> {
    Class<C> commandType();
    R handle(C command);
}

@Component
public class CommandBus {
    private final Map<Class<?>, CommandHandler<?, ?>> handlers;
    private final TransactionTemplate tx;
    private final MeterRegistry registry;

    public CommandBus(List<CommandHandler<?, ?>> all,
                      TransactionTemplate tx, MeterRegistry registry) {
        this.handlers = all.stream().collect(
            Collectors.toUnmodifiableMap(CommandHandler::commandType, h -> h));
        this.tx = tx;
        this.registry = registry;
    }

    @SuppressWarnings("unchecked")
    public <R> R send(Command<R> command) {
        var handler = (CommandHandler<Command<R>, R>) handlers.get(command.getClass());
        if (handler == null) {
            throw new IllegalStateException("Chưa đăng ký handler cho " + command.getClass().getName());
        }
        return registry.timer("command.exec", "type", command.getClass().getSimpleName())
            .record(() -> tx.execute(status -> handler.handle(command)));
    }
}
```

Test nhanh cơ chế fail-fast khi đăng ký trùng hoặc thiếu handler:

```java
@Test
void failsFastWhenDuplicateHandlersRegisteredForSameCommand() {
    CommandHandler<PlaceOrder, String> h1 = stubHandler(PlaceOrder.class);
    CommandHandler<PlaceOrder, String> h2 = stubHandler(PlaceOrder.class);

    assertThatThrownBy(() -> new CommandBus(List.of(h1, h2), txTemplate, new SimpleMeterRegistry()))
        .isInstanceOf(IllegalStateException.class);
}
```

### 3.2 Điểm dừng thực chiến: khi nào Spring đã đủ, không cần Command Bus

Khác với nhiều stack khác, **Spring Boot đã có sẵn phần lớn những thứ Command Bus hứa hẹn**: `@Transactional` lo transaction, `@Validated` lo kiểm tra đầu vào, Spring AOP / Micrometer `@Observed` lo log và metric, còn Spring DI lo tách phụ thuộc.

Vì thế, hãy giữ quan điểm tỉnh táo khi có người đề xuất đưa Command Bus vào dự án Spring:

- **Đáng dùng khi:** hệ thống theo kiến trúc CQRS rõ rệt, có hàng chục use case ghi dữ liệu cần cùng một chuỗi bước đặc thù (ví dụ: kiểm tra idempotency key → mở transaction → chạy handler → ghi bảng audit theo tên command → phát outbox) mà bạn muốn gom tập trung thay vì rải nhiều annotation AOP khó đoán thứ tự.
- **Không đáng dùng khi:** ứng dụng chủ yếu là CRUD hoặc chỉ có 5–10 use case. Lúc này Command Bus đánh đổi khả năng `Ctrl+Click` (**Go to Definition**) trực tiếp từ Controller sang Service, làm stack trace dài thêm vài tầng generic và gây khó chịu cho dev mới khi đọc luồng code.

:::tip Giữ khả năng lần theo luồng nếu quyết định dùng Command Bus
Quy ước cứng trong team: command và handler phải đặt tên đối xứng (`PlaceOrder` → `PlaceOrderHandler`) và nằm **cùng một package**. Khi bấm tìm file theo tên `PlaceOrder`, IDE luôn hiện cặp command + handler cạnh nhau.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Mediator phình thành God Object

- **Triệu chứng:** `CheckoutSession` dài 1.500 dòng, chứa cả danh sách tỉnh hỗ trợ COD, công thức tính phí theo cân nặng và điều kiện loại trừ voucher.
- **Nguyên nhân:** Dev thấy tiện tay nên đẩy luôn luật nghiệp vụ chi tiết của từng colleague vào mediator thay vì chỉ giữ thứ tự phối hợp.
- **Cách phát hiện:** Review thấy trong mediator xuất hiện nhiều khối `if/else` kiểm tra chi tiết bên trong dữ liệu của một thành phần cụ thể (ví dụ `if (voucher.isVipOnly() && cart.hasElectronics())`).
- **Cách sửa:** Trả luật nghiệp vụ về đúng colleague (`VoucherSlot`, `PaymentOptions`); mediator chỉ giữ thứ tự gọi và truyền đầu ra của bước trước sang bước sau. Nếu mediator điều phối hai luồng không liên quan (ví dụ vừa checkout vừa quản lý trả hàng), tách thành hai mediator riêng.

### 4.2 Colleague vẫn gọi chéo nhau hoặc gây đệ quy lồng

- **Triệu chứng:** Đã có mediator nhưng vẫn xảy ra `StackOverflowError` hoặc `recalculate()` chạy 3–4 lần trong cùng một thao tác.
- **Nguyên nhân:** Một colleague giữ tham chiếu tới colleague khác "cho nhanh", hoặc trong lúc được mediator cập nhật lại phát ngược thông báo thay đổi về mediator.
- **Cách phát hiện:** Kiểm tra constructor các colleague có inject lẫn nhau không; gắn log ở đầu `recalculate()` thấy in lồng nhau trong một request.
- **Cách sửa:** Cấm colleague giữ tham chiếu sang colleague khác (có thể kiểm tra bằng ArchUnit). Thành phần bị mediator cập nhật không tự báo ngược lại; nếu bất đắc dĩ phải dùng mô hình đẩy sự kiện hai chiều, đặt cờ `boolean recalculating` để chặn gọi lồng.

### 4.3 Khai báo Mediator giữ trạng thái làm Spring bean singleton

- **Triệu chứng:** Chạy test đơn lẻ trên máy luôn xanh, lên staging/production dưới tải đồng thời thì địa chỉ và voucher của khách A bị nhảy sang giỏ hàng của khách B.
- **Nguyên nhân:** Gắn `@Component` hoặc `@Service` (mặc định scope `singleton`) lên `CheckoutSession` vốn có các field mutable `cart`, `address`.
- **Cách phát hiện:** Rà các field không `final` trong các class `@Service`/`@Component`.
- **Cách sửa:** Không biến mediator stateful thành bean singleton; khởi tạo mới theo từng request từ `CheckoutState` tải lên từ Redis/DB (như Mục 2.2).

### 4.4 Bê Command Bus vào mọi thao tác CRUD đơn giản

- **Triệu chứng:** Muốn sửa một API `GET /products/{id}` đơn giản phải mở 4 file (`GetProductQuery`, `GetProductHandler`, `CommandBus`, `ProductController`), không nhảy thẳng bằng IDE được.
- **Nguyên nhân:** Áp dụng pattern đồng loạt vì nghe đẹp kiến trúc mà không kiểm tra xem nhóm API đó có cần pipeline chung nào không.
- **Cách phát hiện:** Đa số handler chỉ có đúng 1 dòng gọi `repository.findById(id)` và không hưởng lợi gì từ các bước chung của bus.
- **Cách sửa:** Cho phép controller gọi thẳng `@Service` / read repository đối với các luồng đọc và CRUD đơn giản; chỉ đi qua `CommandBus` ở những luồng ghi phức tạp thật sự cần bộ bước chung.

:::pitfall Nhầm Event Bus tự do với Mediator có thứ tự
Nhiều team thay mạng gọi chéo bằng cách cho mọi thành phần cùng `publish` và `@EventListener` sự kiện của nhau. Cách đó gỡ được phụ thuộc trực tiếp, nhưng biến mạng gọi chéo thành **"mạng sự kiện ngầm"**: không ai kiểm soát được thứ tự chạy và vòng lặp sự kiện còn khó debug hơn nhiều. Khi thứ tự cập nhật quan trọng như checkout, hãy dùng Mediator tường minh.
:::

## 5. Trade-off và khi nào không dùng

Mediator rất dễ bị nhầm với **Observer** và **Facade**. Bảng dưới đây chốt dứt điểm sự khác biệt về hướng giao tiếp và quyền kiểm soát thứ tự:

| Tiêu chí | Mediator | Observer | Facade |
|---|---|---|---|
| **Hướng giao tiếp** | Hai chiều: colleague ↔ mediator | Một chiều: subject → listener | Một chiều: client → facade → subsystem |
| **Thành phần có biết lớp giữa?** | Có (báo thay đổi cho mediator) | Subject không biết ai đang nghe | Subsystem không biết facade tồn tại |
| **Kiểm soát thứ tự** | Rõ ràng, do mediator quyết định | Không đảm bảo (nhất là khi async) | Rõ ràng, do facade quyết định |
| **Mục đích chính** | Điều phối nhiều thành phần phụ thuộc chéo | Thông báo sự kiện cho các bên độc lập | Tạo lối vào gọn che sự phức tạp của subsystem |

Cân bằng mức độ áp dụng để không rơi vào hai thái cực:

| Mức áp dụng | Biểu hiện trong codebase | Hệ quả |
|---|---|---|
| **Không dùng** | 4–5 thành phần checkout gọi chéo nhau trực tiếp | Dễ nổ vòng lặp, sửa một chỗ vỡ ba chỗ, test mock nặng |
| **Vừa đủ (mục tiêu)** | Mediator gọn giữ đúng thứ tự `recalculate()`, luật nằm trong từng colleague | Luồng đọc 10 dòng hiểu ngay, thêm thành phần chỉ thêm 1 bước |
| **Quá đà** | Dựng Command Bus + Mediator cho cả CRUD 1 dòng hoặc nhồi 1.500 dòng vào mediator | Mất `Go to Definition` hoặc sinh God Object khó bảo trì |

Cây quyết định nhanh khi gặp bài toán phối hợp nhiều thành phần:

```text
Chỉ có 2 thành phần gọi một chiều (A -> B)?
  -> Gọi trực tiếp, không cần Mediator

Nhiều bên phản ứng độc lập, không cần thứ tự chặt?
  -> Observer (ApplicationEventPublisher / Outbox)

Client ngoài cần 1 lối vào gọn cho nhiều service con?
  -> Facade

>= 3 thành phần phụ thuộc chéo nhau, bắt buộc đúng thứ tự?
  -> Mediator tường minh (như CheckoutSession)

Nhiều use case ghi cần chung pipeline (idempotency, audit, tx)?
  -> Cân nhắc Command Bus; giữ gọi thẳng cho CRUD đơn giản
```

## 6. Checklist khi Review PR

Khi review PR có sử dụng hoặc cần đến Mediator trong team Java/Spring, hãy kiểm tra nhanh 5 điểm sau:

- **Các colleague có đang inject lẫn nhau không?** Nếu hai service/component trong cùng một màn hình bắt đầu phụ thuộc chéo hoặc phải dùng `@Lazy` để né circular dependency, đây là tín hiệu mạnh cần rút một Mediator ra giữa.
- **Mediator có đang chứa luật nghiệp vụ chi tiết không?** Nếu thấy hàm điều phối phình quá 50–60 dòng với nhiều `if/else` kiểm tra thuộc tính sâu của từng thành phần, hãy yêu cầu đẩy luật về đúng colleague.
- **Mediator có giữ field mutable trong bean singleton không?** Tuyệt đối từ chối PR lưu trạng thái theo phiên khách hàng trong field của class `@Service`/`@Component`.
- **Trạng thái đa request đã có kiểm tra version chưa?** Với phiên lưu Redis/DB, kiểm tra xem hai tab mở song song có ghi đè mất thao tác của nhau không.
- **PR có đang kéo Command Bus vào luồng đọc/CRUD không cần thiết?** Hỏi thẳng tác giả: *"Nếu bỏ bus và gọi thẳng service ở controller, ta mất bước chung nào?"* — không trả lời được thì bỏ.

## 7. Góc phỏng vấn

Phỏng vấn Middle/Senior thường không hỏi định nghĩa Mediator đứng một mình, mà lồng vào câu so sánh bộ ba **Mediator – Observer – Facade** hoặc hỏi sâu về rủi ro **God Object / Command Bus** trong backend Spring.

:::interview "Mediator pattern là gì? Khác Observer và Facade ở điểm nào?"
**Trả lời mẫu:**
Mediator gom logic tương tác giữa một nhóm thành phần ngang hàng vào một điểm điều phối trung tâm. Thay vì $N$ thành phần gọi chéo nhau (dễ tạo vòng lặp và coupling dạng lưới), mỗi thành phần chỉ làm việc với mediator, và mediator quyết định ai cập nhật theo thứ tự nào. Ví dụ thực tế: `CheckoutSession` trong thương mại điện tử, khi khách đổi địa chỉ sẽ chạy theo đúng thứ tự tính phí ship → kiểm tra lại voucher freeship → cập nhật phương thức thanh toán COD.

Phân biệt ngắn gọn theo **hướng giao tiếp** và **thứ tự**:
- **Mediator:** giao tiếp **hai chiều** giữa các colleague qua trung tâm; các colleague biết mediator; thứ tự cập nhật do mediator kiểm soát chặt.
- **Observer:** **một chiều** từ subject sang listener; subject không biết ai đang nghe; thứ tự phản ứng không phải trọng tâm (đặc biệt khi chạy bất đồng bộ).
- **Facade:** **một chiều** từ client đi vào một lớp vỏ gọn che nhiều subsystem; các subsystem bên trong không hề biết facade tồn tại.

**Follow-up hay gặp:**
- *"Khi nào một Mediator trở thành God Object và bạn kiểm soát thế nào?"* → Khi nó bắt đầu ôm luôn luật nghiệp vụ chi tiết của từng thành phần (ví dụ tự tính công thức thuế hay điều kiện voucher) hoặc gánh nhiều luồng không liên quan. Cách giữ gọn: mediator chỉ giữ thứ tự gọi và luồng dữ liệu, tính lại từ trạng thái nguồn; nếu điều phối nhiều workflow độc lập thì tách riêng từng mediator.
- *"Nếu một thành phần bị cập nhật lại báo ngược về Mediator gây vòng lặp thì xử lý sao?"* → Thiết kế theo hướng luồng một chiều từ trạng thái nguồn (`recalculate()` gọi lần lượt các colleague trả về giá trị thuần) để colleague không bao giờ phải gọi ngược lại mediator; hoặc dùng cờ chặn gọi lồng nếu dùng mô hình callback.

**Bị trừ điểm:** đánh đồng Mediator và Observer là một; hoặc chỉ vẽ lại sơ đồ UML mà không giải thích được vấn đề coupling chéo và kiểm soát thứ tự.
:::

:::interview "Command Bus kiểu MediatR có phải là Mediator không? Có nên áp dụng trong Spring Boot không?"
**Trả lời mẫu:**
Đúng, Command Bus là một dạng Mediator đặt giữa Controller (hoặc caller) và tập các Use Case Handler. Controller chỉ gọi `bus.send(new PlaceOrder(...))`, bus sẽ tìm đúng handler theo kiểu command và chạy các bước cắt ngang (pipeline behavior) như validate, idempotency, transaction, metric và audit log.

Trong Spring Boot, cần cân nhắc kỹ trước khi áp dụng vì Spring đã có sẵn `@Transactional`, `@Validated`, AOP và Micrometer. Command Bus **chỉ đáng dùng** khi hệ thống có nhiều use case ghi phức tạp cần chung một chuỗi hành vi đặc thù và bạn muốn tập trung nó ở một chỗ rõ ràng. Với các API CRUD đơn giản, gọi trực tiếp `@Service` tốt hơn nhiều vì giữ được khả năng `Ctrl+Click` theo luồng code và tránh stack trace dài dòng.

**Follow-up hay gặp:**
- *"Pipeline behavior trong Command Bus thực chất là pattern nào?"* → Là **Chain of Responsibility** (kiểu around middleware) hoặc **Decorator** bọc quanh handler, mỗi bước làm việc trước/sau rồi chuyển tiếp sang bước kế.
- *"Nếu team vẫn quyết dùng Command Bus, bạn tổ chức code thế nào để dev mới không bị lạc?"* → Đặt tên đối xứng (`PlaceOrder` → `PlaceOrderHandler`), để cùng một package, đăng ký bằng Spring DI `List<CommandHandler>` vào `Map` bất biến để báo lỗi ngay lúc khởi động nếu trùng/thiếu handler, và chỉ áp cho luồng ghi thay vì toàn bộ CRUD.

**Bị trừ điểm:** khuyên áp Command Bus cho toàn bộ hệ thống bất kể quy mô; hoặc không nhận ra sự chồng chéo tính năng với Spring AOP / `@Transactional`.
:::

## Key takeaways

- Mediator thay mạng gọi chéo $N(N-1)/2$ giữa các thành phần phụ thuộc lẫn nhau bằng một điểm điều phối trung tâm có thứ tự rõ ràng.
- Luôn giữ luật nghiệp vụ trong từng thành phần; mediator chỉ điều phối thứ tự và luồng dữ liệu để tránh phình thành God Object.
- Với luồng như checkout, tính lại toàn bộ từ trạng thái nguồn giúp kết quả không phụ thuộc thứ tự thao tác và cực kỳ dễ unit test.
- Khác Observer (một chiều, không ràng buộc thứ tự) và Facade (vỏ bọc một chiều che subsystem), Mediator điều phối các thành phần ngang hàng.
- Không biến mediator stateful thành Spring bean singleton; lưu trạng thái nguồn có version chống ghi đè và dựng lại mediator theo từng request.
- Command Bus trong Spring chỉ đáng dùng khi có nhiều bước chung đặc thù cho các use case phức tạp; tránh áp máy móc cho CRUD đơn giản.
