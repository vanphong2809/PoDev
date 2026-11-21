---
id: art-facade-pattern
slug: facade-pattern
title: "Facade pattern: một lối vào gọn cho nhiều module phức tạp"
summary: "Facade gom một luồng nhiều bước qua nhiều module thành một method có tên: khi nào cần, Facade khác application service và Adapter ra sao, Facade làm API công khai của module, và cách tránh để Facade thành God object."
topic: design-pattern
subtopic: "Structural"
level: basic
readTimeMin: 15
tags: [facade, structural, orchestration, module-api, modular-monolith]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-37, q-design-pattern-38]
relatedArticles: [design-patterns-introduction, adapter-pattern, mediator-pattern]
---

Luồng checkout của một sàn thương mại điện tử chạm vào năm module: tồn kho, giá, khuyến mãi, thanh toán, vận chuyển. Nếu mỗi controller tự gọi năm module theo đúng thứ tự, thì thứ tự đó được viết lại ở mỗi controller, và sớm muộn một bản sẽ sai. Facade là pattern đơn giản nhất trong nhóm cấu trúc: đặt tên cho một luồng nhiều bước và viết nó đúng một lần. Cái khó không nằm ở cách viết, mà ở việc giữ Facade **mỏng**.

## 1. Tổng quan: Facade là gì và tại sao cần

Mục này trả lời: client gọi nhiều module trực tiếp gặp vấn đề gì, và Facade gom chúng lại ra sao.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có ba nơi tạo đơn hàng: web, ứng dụng di động và API cho đối tác bán hàng. Cả ba controller đều tự gọi: giữ tồn kho, tính giá, áp khuyến mãi, thu tiền, đặt vận chuyển, và nếu thu tiền thất bại thì nhả tồn kho. Ba bản viết lệch nhau theo thời gian; bản của API đối tác quên nhả tồn kho khi thanh toán thất bại, và sau một đợt sale có 300 sản phẩm bị "giữ chỗ" mãi mãi, hiển thị hết hàng dù kho còn.

### 1.2 Facade là gì

**Facade** là pattern cung cấp **một interface đơn giản hơn** cho một nhóm thành phần phức tạp phía sau (**subsystem**). Facade không thêm tính năng mới; nó **đặt tên và sắp thứ tự** các lời gọi. Các thành phần phía sau vẫn dùng trực tiếp được khi cần.

Hình dung quầy lễ tân khách sạn: bạn chỉ nói "tôi muốn trả phòng", lễ tân tự làm việc với buồng phòng (kiểm tra minibar), kế toán (tính tiền), bảo vệ (trả xe). Bạn vẫn có thể gọi thẳng buồng phòng nếu muốn, nhưng không phải biết quy trình. Phép so sánh dừng ở chỗ: lễ tân không tự dọn phòng; Facade cũng không tự làm phần việc của module nào.

```text
 WebController ----+
 AppController ----+--> CheckoutFacade.checkout(cart, customer)
 PartnerApi -------+        tồn kho -> giá -> khuyến mãi -> thanh toán -> vận chuyển
```

### 1.3 Dùng để làm gì

- Gom một use case nhiều bước để nhiều client dùng chung: checkout, hoàn tiền, đăng ký tài khoản.
- Lối vào gọn cho một thư viện hoặc SDK phức tạp: một `MailFacade.send(to, template, data)` che cấu hình SMTP, template engine, retry.
- **API công khai của một module**: module khác chỉ gọi qua Facade, không chạm vào repository hay service nội bộ.
- Ví dụ quen thuộc: `JdbcTemplate` là một facade lên JDBC; `SLF4J` là facade lên các thư viện log.

### 1.4 Vì sao chọn Facade (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Client gọi từng module | Linh hoạt tối đa | Thứ tự và xử lý lỗi bị chép ở mỗi client | Chỉ một client |
| **Facade** | Luồng viết một lần, client đơn giản | Thêm một lớp; dễ phình thành God object | Nhiều client dùng cùng luồng; ranh giới module |
| Gộp mọi module thành một service lớn | Một chỗ duy nhất | Mất ranh giới, service khổng lồ | Không nên |

**Khi nào không nên dùng:** Facade chỉ chuyển tiếp **một** lời gọi tới **một** module; đó là tầng thừa.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Adapter pattern](adapter-pattern) (để phân biệt hai pattern hay bị nhầm).

- **Mục 2**: thuật ngữ (subsystem, orchestration, module API).
- **Mục 3**: luồng checkout qua Facade, kể cả khi một bước thất bại (có sơ đồ động); Facade làm ranh giới module.
- **Mục 4**: cài `CheckoutFacade` và Facade cho module tồn kho.
- **Mục 5–6**: bẫy (God object, chứa luật nghiệp vụ) và so sánh.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Facade** | Lớp cung cấp interface gọn cho nhiều thành phần | `CheckoutFacade` |
| **Subsystem** | Các module phía sau Facade | `InventoryService`, `PaymentGateway` |
| **Orchestration** | Điều phối thứ tự lời gọi và xử lý lỗi giữa các bước | Thu tiền thất bại thì nhả tồn kho |
| **Application service** | Lớp điều phối một use case trong kiến trúc nhiều tầng; thường đóng vai Facade | `PlaceOrderService` |
| **Module API** | Facade công khai của một module, các phần khác của module là nội bộ | `InventoryApi` |

**Mô hình tư duy:** Facade biết **thứ tự**, module biết **luật**. Mỗi khi muốn viết một `if` về nghiệp vụ trong Facade, hãy hỏi "luật này thuộc module nào?".

## 3. Cơ chế hoạt động

### 3.1 Luồng checkout qua Facade

```flow
title: CheckoutFacade điều phối năm module
actors: Controller, CheckoutFacade, Inventory, Payment, Shipping
Controller -> CheckoutFacade: checkout(cart, customer) | Ba controller đều gọi đúng một method này.
CheckoutFacade -> Inventory: reserve(items) | Giữ tồn kho trước khi thu tiền.
Inventory --> CheckoutFacade: Reservation
CheckoutFacade -> CheckoutFacade: tính giá, áp khuyến mãi (gọi Pricing, Promotion) | Gộp hai module cho sơ đồ gọn.
CheckoutFacade -> Payment: charge(request)
Payment --> CheckoutFacade: SUCCESS
CheckoutFacade -> Shipping: book(cart, address)
Shipping --> CheckoutFacade: mã vận đơn
CheckoutFacade --> Controller: CheckoutResult.ok | Controller không biết có năm module phía sau.
```

### 3.2 Khi một bước thất bại

Giá trị lớn nhất của Facade thường nằm ở nhánh lỗi: xử lý bù trừ được viết một lần, không thể bị quên ở một client nào đó.

```flow
title: Thu tiền thất bại: Facade nhả tồn kho, ở đúng một chỗ
actors: Controller, CheckoutFacade, Inventory, Payment
Controller -> CheckoutFacade: checkout(cart, customer)
CheckoutFacade -> Inventory: reserve(items)
Inventory --> CheckoutFacade: Reservation
CheckoutFacade -> Payment: charge(request)
Payment --> CheckoutFacade: DECLINED | Thẻ bị từ chối.
CheckoutFacade -> Inventory: release(reservation) | Bước bù trừ: sản phẩm không bị giữ chỗ mãi mãi.
CheckoutFacade --> Controller: CheckoutResult.failed("Thẻ bị từ chối")
```

Lỗi "300 sản phẩm bị giữ chỗ" ở mục 1.1 biến mất vì không còn client nào tự viết luồng này.

### 3.3 Facade làm API công khai của module

Trong một modular monolith, Facade còn là **ranh giới**: module đặt hàng chỉ gọi `InventoryApi`, không được gọi `StockRepository` của module tồn kho. Nhờ đó module tồn kho tự do đổi cách lưu trữ bên trong.

```flow
title: Module khác chỉ đi qua Facade của module tồn kho
actors: Module đặt hàng, InventoryApi (facade), StockService (nội bộ), StockRepository (nội bộ)
Module đặt hàng -> InventoryApi (facade): reserve(sku, qty) | API công khai, ổn định.
InventoryApi (facade) -> StockService (nội bộ): reserve(...) | Luật giữ chỗ nằm ở đây, không ở Facade.
StockService (nội bộ) -> StockRepository (nội bộ): UPDATE ... WHERE available >= qty
StockRepository (nội bộ) --> StockService (nội bộ): 1 dòng
InventoryApi (facade) --> Module đặt hàng: Reservation (kiểu công khai) | Không trả về entity nội bộ.
note Module đặt hàng: không import StockRepository; có test kiến trúc chặn
```

### 3.4 Facade có quyền gì, và không có quyền gì

Theo GoF, Facade là một **lối vào thuận tiện**, không phải một bức tường: các class của hệ thống con vẫn dùng được trực tiếp nếu ai đó cần. Trong ứng dụng thật, điều đó dẫn tới việc "một controller gọi thẳng `StockRepository` cho nhanh", và Facade mất tác dụng. Java có các cách biến lối vào thành ranh giới thật:

| Cơ chế | Cách làm | Mức chặn |
|---|---|---|
| Phạm vi truy cập | Class nội bộ để package-private, chỉ Facade và kiểu công khai là `public` (mục 4.2) | Compiler chặn, nhưng chỉ trong phạm vi package |
| Module Java (JPMS) | `module-info.java` chỉ `exports` package chứa API | Compiler và JVM chặn |
| Test kiến trúc | ArchUnit hoặc Spring Modulith kiểm tra phụ thuộc (mục 4.4) | Build thất bại |

Hai nguyên tắc giữ Facade lành mạnh:

1. **Facade chỉ điều phối**: gọi các thành phần theo thứ tự, xử lý bù trừ, chuyển đổi kiểu dữ liệu. Luật nghiệp vụ (giá, tồn kho) nằm trong các thành phần. Facade chứa luật nghiệp vụ dần thành một "god object" biết mọi thứ.
2. **Chia theo trường hợp sử dụng** khi Facade lớn lên: `CheckoutFacade`, `ReturnFacade`, `ReorderFacade` thay vì một `OrderFacade` có 40 method.

Facade khác **Mediator** ở chiều phụ thuộc: các thành phần sau Facade **không biết** Facade tồn tại, giao tiếp một chiều; các thành phần trong Mediator **biết** mediator và gửi thông báo qua nó (bài Mediator).

Facade xuất hiện ở nhiều nơi quen thuộc: SLF4J là facade đứng trước các thư viện log (Logback, Log4j2), `JdbcTemplate` là facade đơn giản hoá JDBC, `RestClient` đơn giản hoá việc dựng request HTTP.

### 3.5 Facade và lỗi ở giữa chừng

Luồng ở mục 3.2 giả định bước bù trừ luôn thành công. Thực tế có ba tình huống khó hơn mà Facade phải quyết định:

1. **Bù trừ cũng lỗi**: `inventory.release()` thất bại vì mất kết nối. Không thể để hàng bị giữ mãi, nên bản giữ chỗ nên có **thời hạn** (hết 15 phút tự nhả), và một job dọn các bản giữ chỗ quá hạn. Bù trừ trong Facade là đường nhanh, thời hạn là lưới an toàn.
2. **Không biết bước trước thành công hay chưa**: gọi thanh toán bị timeout, không rõ tiền đã trừ chưa. Facade không được giả định thất bại rồi nhả hàng; trạng thái đúng là "chờ xác nhận", và kết quả cuối cùng đến qua callback hoặc truy vấn lại (bài Adapter, mục callback).
3. **Thứ tự các bước quyết định chi phí của lỗi**: giữ hàng (rẻ, đảo ngược được) trước, thu tiền (đắt, khó đảo ngược) sau, đặt vận chuyển (phụ thuộc thanh toán) cuối cùng. Đổi thứ tự là đổi loại lỗi mà hệ thống phải xử lý.

Khi luồng trải qua nhiều dịch vụ riêng (không còn là module trong một ứng dụng), những quyết định này trở thành pattern **Saga** với trạng thái được lưu bền, không còn nằm trong một method của Facade.

## 4. Sử dụng trong thực tế

### 4.1 `CheckoutFacade`

Để ý Facade chỉ gọi và sắp thứ tự; không có luật tính giá hay luật tồn kho nào ở đây.

```java
@Service
public class CheckoutFacade {
    private final InventoryApi inventory; private final PricingService pricing;
    private final PaymentGateway payment;  private final ShippingService shipping;
    // constructor injection lược bớt

    public CheckoutResult checkout(Cart cart, Customer customer) {
        Reservation reservation = inventory.reserve(cart.items());
        Quote quote = pricing.quote(cart, customer);
        PaymentResult paid = payment.charge(PaymentRequest.of(quote, customer));
        if (!(paid instanceof PaymentResult.Success)) {
            inventory.release(reservation);                   // bù trừ, viết đúng một lần
            return CheckoutResult.failed("Thanh toán không thành công");
        }
        return CheckoutResult.ok(shipping.book(cart, customer.address()));
    }
}
```

Thu tiền nằm ngoài transaction database ở đây là có chủ đích: giữ transaction mở trong lúc chờ cổng thanh toán làm cạn connection pool (xem bài `@Transactional` của chủ đề Spring).

### 4.2 Facade cho module tồn kho

Module tồn kho công khai đúng một interface và các kiểu dữ liệu của nó; mọi thứ khác để package-private.

```java
package vn.shopnow.inventory;

public interface InventoryApi {
    Reservation reserve(List<CartItem> items);
    void release(Reservation reservation);
    int available(String sku);
}

@Service
class InventoryFacade implements InventoryApi {            // package-private: module khác không thấy
    private final StockService stock;
    InventoryFacade(StockService stock) { this.stock = stock; }

    public Reservation reserve(List<CartItem> items) { return stock.reserveAll(items); }
    public void release(Reservation r) { stock.release(r.id()); }
    public int available(String sku) { return stock.availableOf(sku); }
}
```

Spring vẫn inject được `InventoryApi` vào module đặt hàng. Thư viện Spring Modulith có thể kiểm tra tự động rằng module không truy cập package nội bộ của module khác.

### 4.3 Test nhánh lỗi của Facade

Nhánh bù trừ là lý do tồn tại của Facade, nên nó cần test riêng. Các thành phần phía sau được thay bằng mock; test kiểm tra thứ tự và việc bù trừ:

```java
class CheckoutFacadeTest {
    InventoryApi inventory = mock(InventoryApi.class);
    PricingService pricing = mock(PricingService.class);
    PaymentGateway payment = mock(PaymentGateway.class);
    ShippingService shipping = mock(ShippingService.class);
    CheckoutFacade facade = new CheckoutFacade(inventory, pricing, payment, shipping);

    @Test
    void declinedPaymentReleasesStockAndBooksNoShipment() {
        Reservation r = new Reservation("RSV-1");
        when(inventory.reserve(any())).thenReturn(r);
        when(pricing.quote(any(), any())).thenReturn(quote(199_000));
        when(payment.charge(any())).thenReturn(new PaymentResult.Declined("card declined"));

        CheckoutResult result = facade.checkout(cart(), customer());

        assertThat(result.success()).isFalse();
        InOrder order = inOrder(inventory, payment);
        order.verify(inventory).reserve(any());
        order.verify(payment).charge(any());
        order.verify(inventory).release(r);                  // bù trừ đúng bản giữ chỗ
        verifyNoInteractions(shipping);                       // không đặt vận chuyển cho đơn chưa trả tiền
    }
}
```

Thêm một test cho tình huống 2 ở mục 3.5: `payment.charge` ném exception timeout. Kết quả mong đợi tuỳ quyết định thiết kế, nhưng test phải khẳng định rõ ràng nó, ví dụ: **không** gọi `release` và trả về trạng thái "chờ xác nhận".

### 4.4 Kiểm tra ranh giới module bằng Spring Modulith

Ranh giới ở mục 4.2 dựa vào package-private, nhưng chỉ cần ai đó đổi một class nội bộ sang `public` là module khác lại dùng được. Spring Modulith coi mỗi package con trực tiếp của package gốc là một module, và kiểm tra rằng module khác chỉ dùng phần công khai (các kiểu nằm ngay trong package gốc của module):

```java
class ModularityTest {

    private final ApplicationModules modules = ApplicationModules.of(ShopNowApplication.class);

    @Test
    void modulesOnlyUseEachOthersPublicApi() {
        modules.verify();                     // lỗi nếu ordering dùng class trong vn.shopnow.inventory.internal
    }

    @Test
    void writeModuleDocumentation() {
        new Documenter(modules).writeModulesAsPlantUml();   // sinh sơ đồ phụ thuộc giữa các module
    }
}
```

Cấu trúc package tương ứng:

```text
vn.shopnow.inventory            InventoryApi, Reservation        (công khai)
vn.shopnow.inventory.internal   StockService, StockRepository    (nội bộ: module khác không được dùng)
vn.shopnow.ordering             CheckoutFacade                    (chỉ được dùng InventoryApi)
```

Test thứ nhất làm build thất bại kèm thông báo chỉ rõ class nào của module nào đang dùng phần nội bộ của module khác, và còn phát hiện **vòng phụ thuộc** giữa các module (ordering gọi inventory, inventory lại gọi ngược ordering). Sơ đồ sinh ra từ test thứ hai cho thấy kiến trúc thật đang có, không phải kiến trúc trong tài liệu.

## 5. Bẫy thường gặp và sự cố

### 5.1 Facade thành God object

- **Triệu chứng:** `CheckoutFacade` 2.000 dòng, chứa luật khuyến mãi, kiểm tra tồn kho, định dạng email.
- **Nguyên nhân:** coi Facade là nơi tiện để đặt mọi logic.
- **Cách phát hiện:** Facade có `if` về nghiệp vụ, truy cập repository trực tiếp, hoặc có hơn khoảng 8 phụ thuộc.
- **Cách sửa:** Facade chỉ điều phối; luật về đúng module. Tách Facade theo use case (`CheckoutFacade`, `RefundFacade`).

### 5.2 Facade trả về kiểu nội bộ

- **Triệu chứng:** đổi entity `Stock` của module tồn kho làm vỡ biên dịch ở module đặt hàng.
- **Nguyên nhân:** Facade trả thẳng entity JPA thay vì kiểu công khai.
- **Cách sửa:** Facade trả về `record` công khai, ổn định; entity ở lại trong module.

### 5.3 Facade chuyển tiếp một lời gọi

- **Triệu chứng:** `UserFacade.findById()` chỉ gọi `userService.findById()`.
- **Nguyên nhân:** tạo Facade "cho đủ tầng".
- **Cách sửa:** gọi thẳng service; chỉ tạo Facade khi nó gom nhiều bước hoặc là ranh giới module.

:::pitfall Facade không phải nơi giấu transaction dài
Đặt `@Transactional` trên một method Facade gọi cổng thanh toán và hãng vận chuyển giữ connection database trong suốt các lời gọi mạng đó. Giữ transaction ngắn quanh phần ghi database; lời gọi ra ngoài đặt ngoài transaction.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Facade | Adapter | Mediator |
|---|---|---|---|
| Ý định | Đơn giản hoá lối vào | Làm khớp interface | Điều phối các object ngang hàng gọi nhau |
| Hướng gọi | Client → Facade → subsystem (một chiều) | Client → Adapter → adaptee | Các thành phần ↔ Mediator (hai chiều) |
| Thành phần phía sau biết Facade? | Không | Không | Có, chúng gửi sự kiện cho mediator |

```text
Nhiều client lặp lại cùng một chuỗi lời gọi?       -> Facade
Muốn module khác chỉ dùng API công khai?            -> Facade làm module API
Một interface không khớp với interface cần dùng?    -> Adapter
Các thành phần ngang hàng gọi nhau chằng chịt?      -> Mediator
Chỉ chuyển tiếp một lời gọi?                        -> không cần Facade
```

## 7. Góc phỏng vấn

:::interview "Facade pattern là gì? Khác application service ra sao, và khi nào Facade thành God object?"
Facade cung cấp interface gọn cho nhiều thành phần phía sau, đặt tên và sắp thứ tự lời gọi, không thêm tính năng. Application service điều phối một use case thường chính là một Facade. Facade thành God object khi chứa luật nghiệp vụ, truy cập repository trực tiếp, có quá nhiều phụ thuộc; sửa bằng cách giữ Facade chỉ điều phối và tách theo use case. Bị trừ điểm: nói Facade "thay thế" các module bên dưới.
:::

:::interview "Vì sao module khác nên gọi qua Facade (API công khai) thay vì gọi thẳng repository hay service nội bộ?"
Facade là ranh giới: module bên trong tự do đổi cấu trúc, cách lưu trữ, luật nội bộ mà không làm vỡ module khác, miễn API công khai giữ nguyên. Facade trả kiểu công khai thay vì entity. Có thể kiểm tra ranh giới tự động (ArchUnit, Spring Modulith). Đây cũng là bước chuẩn bị nếu sau này tách module thành service riêng: Facade trở thành API qua mạng.
:::

## Key takeaways

- Facade đặt tên và sắp thứ tự một luồng nhiều module, viết đúng một lần cho mọi client.
- Giá trị lớn của Facade thường ở nhánh lỗi: bước bù trừ không thể bị quên.
- Facade biết thứ tự, module biết luật; Facade chứa luật nghiệp vụ là bắt đầu thành God object.
- Facade làm API công khai của module, trả kiểu công khai thay vì entity nội bộ.
- Facade chỉ chuyển tiếp một lời gọi là tầng thừa.
