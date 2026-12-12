---
id: art-facade-pattern
slug: facade-pattern
title: "Facade pattern: một lối vào gọn cho nhiều module phức tạp"
summary: "Cách dùng Facade gom luồng checkout nhiều module và bù trừ về một chỗ, làm API công khai cho Modular Monolith với Spring Modulith, tránh God object và bẫy @Transactional."
topic: design-pattern
subtopic: "Structural"
level: basic
readTimeMin: 18
tags: [facade, structural, orchestration, module-api, modular-monolith]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-37, q-design-pattern-38]
relatedArticles: [design-patterns-introduction, adapter-pattern, mediator-pattern]
---

Luồng đặt hàng của một sàn thương mại điện tử chạm vào năm module: tồn kho, tính giá, khuyến mãi, thanh toán và vận chuyển. Nếu web, mobile app và API đối tác tự gọi từng module theo thứ tự riêng, chỉ cần một controller quên bước nhả tồn kho khi thanh toán lỗi là cả trăm sản phẩm sẽ bị "treo kho" giữa đợt sale. **Facade** là pattern đơn giản nhất nhóm Structural về mặt cú pháp, nhưng lại cực kỳ quan trọng về kiến trúc: viết luồng điều phối đúng một lần, tạo ranh giới sạch cho module và giữ cho bản thân nó đủ mỏng để không biến thành God object.

*(Đã quen định nghĩa Facade và `JdbcTemplate`? Bạn có thể đi thẳng xuống Mục 2–3 để xem cách xử lý lỗi bù trừ không nhốt connection DB trong `@Transactional`, thiết kế Module API với Spring Modulith và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Facade

### 1.1 Nỗi đau khi nhiều client tự điều phối subsystem

**ShopNow** có ba lối tạo đơn: Web, App di động và Partner API. Ban đầu mỗi controller tự inject các service con và gọi lần lượt. Sau vài sprint, code ở `PartnerOrderController` lệch dần so với web và bỏ sót nhánh nhả tồn kho khi thanh toán thất bại:

```java
// TRƯỚC KHI DÙNG FACADE: logic điều phối 5 bước bị copy ra 3 controller
@RestController
@RequestMapping("/partner/orders")
class PartnerOrderController {
    private final InventoryService inventory;
    private final PricingService pricing;
    private final PaymentGateway payment;
    private final ShippingService shipping;

    @PostMapping
    OrderResponse create(@RequestBody PartnerOrderRequest req) {
        Reservation r = inventory.reserve(req.items());
        Quote quote = pricing.quote(req.cart(), req.customer());
        PaymentResult paid = payment.charge(PaymentRequest.of(quote, req.customer()));
        if (!(paid instanceof PaymentResult.Success)) {
            // BUG: quên gọi inventory.release(r)!
            throw new PaymentFailedException("Thanh toán thất bại");
        }
        Shipment s = shipping.book(req.cart(), req.address());
        return OrderResponse.from(s);
    }
}
```

Đúng đợt flash sale, hàng loạt thẻ bị từ chối ở kênh đối tác khiến hơn 300 sản phẩm bị giữ chỗ mãi mãi dù trong kho vẫn còn hàng. Ngoài việc lặp code và sót bước bù trừ, khi đội Tồn kho muốn thay đổi chữ ký hàm hay tách bảng kho, họ phải đi sửa cả ba controller.

### 1.2 Bản chất và mô hình tư duy

**Facade** cung cấp **một interface đơn giản hơn** đứng trước một nhóm thành phần phức tạp (**subsystem**). Facade không tự tạo ra luật nghiệp vụ mới; nó **đặt tên và điều phối (orchestration)** thứ tự các lời gọi cùng nhánh bù trừ khi có lỗi. Các module phía sau vẫn hoàn toàn có thể được gọi trực tiếp khi cần.

```text
  WebController ----+
  AppController ----+--> CheckoutFacade.checkout(cart, customer)
  PartnerApi -------+        |
                             +--> 1. InventoryApi (giữ chỗ / nhả chỗ)
                             +--> 2. PricingService (giá + khuyến mãi)
                             +--> 3. PaymentGateway (thu tiền)
                             +--> 4. ShippingService (đặt vận chuyển)
```

Mô hình tư duy cốt lõi để không làm hỏng Facade: **Facade biết thứ tự, module biết luật.** Bất cứ khi nào bạn định viết một nhánh `if` kiểm tra quy tắc tính giá hay tồn kho ngay trong Facade, hãy dừng lại và hỏi *"luật này thuộc về module nào?"*.

Trong hệ sinh thái Java/Spring, Facade xuất hiện rất tự nhiên:

- **`JdbcTemplate`** là Facade che đi toàn bộ sự rườm rà của JDBC (mở connection, tạo `PreparedStatement`, đóng `ResultSet`, dịch `SQLException`).
- **`SLF4J`** là Facade thống nhất phía trước các thư viện ghi log (Logback, Log4j2).
- **`RestClient`** (Spring 6 / Spring Boot 3.2+) là Facade gọn gàng che việc dựng request HTTP, serializer và đọc response.

## 2. Orchestration Facade: gom luồng nhiều bước và nhánh bù trừ

Giá trị lớn nhất của Facade trên production thường không nằm ở nhánh thành công (happy path), mà ở việc **đảm bảo nhánh lỗi và bước bù trừ được viết và kiểm thử đúng một lần**.

### 2.1 Luồng điều phối và bù trừ khi thanh toán thất bại

Sơ đồ dưới đây minh hoạ khi cổng thanh toán từ chối thẻ: `CheckoutFacade` chịu trách nhiệm nhả tồn kho ngay lập tức, nên không một controller nào có thể quên bước này:

```flow
title: Thanh toán thất bại: CheckoutFacade bù trừ ở đúng một chỗ
actors: Controller, CheckoutFacade, InventoryApi, PaymentGateway
Controller -> CheckoutFacade: checkout(cart, customer) | Cả 3 controller gọi đúng 1 method này.
CheckoutFacade -> InventoryApi: reserve(items) | Giữ chỗ trước khi thu tiền.
InventoryApi --> CheckoutFacade: Reservation(RSV-1)
CheckoutFacade -> PaymentGateway: charge(PaymentRequest) | Thu tiền sau khi đã tính giá.
PaymentGateway --> CheckoutFacade: PaymentResult.Declined | Thẻ bị từ chối.
CheckoutFacade -> InventoryApi: release(RSV-1) | Bước bù trừ viết đúng một lần.
InventoryApi --> CheckoutFacade: released
CheckoutFacade --> Controller: CheckoutResult.failed | Không đặt vận chuyển cho đơn lỗi.
```

### 2.2 Cài đặt `CheckoutFacade` và xử lý tình huống lỗi giữa chừng

Để ý hai quyết định quan trọng trong đoạn code Spring Boot 3 dưới đây: **không đặt `@Transactional` bao quanh lời gọi HTTP thanh toán**, và **phân biệt rõ `Declined` với `Pending`/timeout**:

```java
@Service
public class CheckoutFacade {
    private final InventoryApi inventory;
    private final PricingService pricing;
    private final PaymentGateway payment;
    private final ShippingService shipping;

    public CheckoutFacade(InventoryApi inventory, PricingService pricing,
                          PaymentGateway payment, ShippingService shipping) {
        this.inventory = inventory;
        this.pricing = pricing;
        this.payment = payment;
        this.shipping = shipping;
    }

    // KHÔNG gắn @Transactional ở đây: tránh giữ DB connection khi gọi mạng!
    public CheckoutResult checkout(Cart cart, Customer customer) {
        Reservation reservation = inventory.reserve(cart.items());
        Quote quote = pricing.quote(cart, customer);
        return switch (chargeSafely(quote, customer)) {
            case PaymentResult.Success s ->
                CheckoutResult.ok(shipping.book(cart, customer.address()));
            case PaymentResult.Declined d -> {
                inventory.release(reservation); // chắc chắn thất bại -> nhả kho ngay
                yield CheckoutResult.failed(d.reason());
            }
            case PaymentResult.Pending p ->
                CheckoutResult.pending(p.transactionId()); // chờ đối soát
        };
    }

    private PaymentResult chargeSafely(Quote quote, Customer customer) {
        try {
            return payment.charge(PaymentRequest.of(quote, customer));
        } catch (PaymentUnavailableException e) {
            return new PaymentResult.Pending("timeout");
        }
    }
}
```

Ba lưu ý production sống còn khi viết Orchestration Facade:

- **Tuyệt đối không bọc `@Transactional` quanh Facade có gọi HTTP ngoài:** Nếu `payment.charge()` mất 3–5 giây, connection trong HikariCP bị giữ chết suốt thời gian đó và cạn pool rất nhanh khi có tải. Mỗi module tự giữ transaction ngắn quanh thao tác ghi DB của riêng nó.
- **Nếu chính bước `inventory.release()` cũng lỗi (mất mạng/crash pod):** bản giữ chỗ `Reservation` phải có **TTL** (ví dụ hết 15 phút tự hết hạn) kèm job dọn dẹp làm lưới an toàn.
- **Khi luồng vượt ra khỏi một service sang nhiều microservice độc lập:** đừng cố nhồi vào một method Facade đồng bộ — hãy nâng cấp sang **Saga pattern** với trạng thái lưu bền (orchestrator hoặc choreography).

### 2.3 Kiểm thử nhánh bù trừ và thứ tự lời gọi bằng Mockito `InOrder`

Vì nhánh bù trừ là lý do tồn tại của `CheckoutFacade`, hãy viết unit test kiểm tra cả thứ tự lẫn việc không gọi `shipping` khi thanh toán lỗi, và không gọi `release` khi bị timeout:

```java
class CheckoutFacadeTest {
    private final InventoryApi inventory = mock(InventoryApi.class);
    private final PricingService pricing = mock(PricingService.class);
    private final PaymentGateway payment = mock(PaymentGateway.class);
    private final ShippingService shipping = mock(ShippingService.class);
    private final CheckoutFacade facade =
        new CheckoutFacade(inventory, pricing, payment, shipping);

    @Test
    void declinedPaymentReleasesStockAndSkipsShipping() {
        Reservation r = new Reservation("RSV-1");
        when(inventory.reserve(any())).thenReturn(r);
        when(pricing.quote(any(), any())).thenReturn(sampleQuote(199_000));
        when(payment.charge(any())).thenReturn(new PaymentResult.Declined("card declined"));

        CheckoutResult result = facade.checkout(sampleCart(), sampleCustomer());

        assertThat(result.isFailed()).isTrue();
        InOrder order = inOrder(inventory, payment);
        order.verify(inventory).reserve(any());
        order.verify(payment).charge(any());
        order.verify(inventory).release(r);
        verifyNoInteractions(shipping);
    }

    @Test
    void paymentTimeoutKeepsReservationPendingInsteadOfReleasing() {
        when(inventory.reserve(any())).thenReturn(new Reservation("RSV-2"));
        when(pricing.quote(any(), any())).thenReturn(sampleQuote(199_000));
        when(payment.charge(any())).thenThrow(new PaymentUnavailableException("momo", null));

        CheckoutResult result = facade.checkout(sampleCart(), sampleCustomer());

        assertThat(result.isPending()).isTrue();
        verify(inventory, never()).release(any());
        verifyNoInteractions(shipping);
    }
}
```

## 3. Facade làm API công khai của module (Modular Monolith)

Trong kiến trúc **Modular Monolith** bằng Spring Boot, Facade đảm nhận vai trò thứ hai cực kỳ giá trị: làm **ranh giới công khai duy nhất** của một module. Module `ordering` chỉ được gọi `InventoryApi`, không bao giờ được inject `StockRepository` hay đụng tới entity `StockEntity` của module `inventory`.

### 3.1 Ranh giới module một chiều và cách khoá cứng bằng Spring Modulith

Sơ đồ dưới đây minh hoạ nguyên tắc một chiều: module bên ngoài chỉ giao tiếp với Facade công khai và nhận về `record` DTO ổn định, không bao giờ chạm tới entity hay repository nội bộ:

```flow
title: Module khác chỉ đi qua Facade công khai của module tồn kho
actors: Module ordering, InventoryApi (Facade), StockService (nội bộ), StockRepository
Module ordering -> InventoryApi (Facade): reserve(items) | Chỉ thấy interface public ở package gốc.
InventoryApi (Facade) -> StockService (nội bộ): reserveAll(items) | Luật kiểm kho nằm ở đây.
StockService (nội bộ) -> StockRepository: UPDATE stock WHERE available >= qty
StockRepository --> StockService (nội bộ): 1 row updated
StockService (nội bộ) --> InventoryApi (Facade): StockReservationEntity
InventoryApi (Facade) --> Module ordering: Reservation (public record) | Không trả entity JPA ra ngoài.
note Module ordering: Spring Modulith đánh fail build nếu import package internal
```

Cấu trúc package chuẩn cho **Spring Modulith** (mỗi package con ngay dưới root là một module; mọi thứ nằm trong `.internal` là nội bộ):

```text
  vn.shopnow.inventory          InventoryApi, Reservation (public)
  vn.shopnow.inventory.internal InventoryFacade, StockService, Repo
  vn.shopnow.ordering           CheckoutFacade (chỉ dùng InventoryApi)
```

Class Facade cài đặt `InventoryApi` để **package-private** (Spring vẫn tạo bean và inject qua interface `InventoryApi` bình thường):

```java
// package vn.shopnow.inventory (công khai cho các module khác)
public interface InventoryApi {
    Reservation reserve(List<CartItem> items);
    void release(Reservation reservation);
    int available(String sku);
}

// package vn.shopnow.inventory.internal (nội bộ, không public)
@Service
class InventoryFacade implements InventoryApi {
    private final StockService stock;

    InventoryFacade(StockService stock) {
        this.stock = stock;
    }

    @Override
    public Reservation reserve(List<CartItem> items) {
        return stock.reserveAll(items).toPublicRecord();
    }

    @Override
    public void release(Reservation r) {
        stock.release(r.id());
    }

    @Override
    public int available(String sku) {
        return stock.availableOf(sku);
    }
}
```

Để ngăn lập trình viên tiện tay đổi `StockRepository` thành `public` rồi inject thẳng vào `ordering`, thêm đúng một test **Spring Modulith** (hoặc ArchUnit) chạy trong CI:

```java
class ModularityTest {
    private final ApplicationModules modules =
        ApplicationModules.of(ShopNowApplication.class);

    @Test
    void modulesOnlyDependOnEachOthersPublicFacade() {
        // Đánh fail build nếu ordering import vn.shopnow.inventory.internal
        // hoặc có vòng phụ thuộc giữa hai module
        modules.verify();
    }
}
```

Lợi ích dài hạn rất thực tế: đội Tồn kho tự do đổi schema DB, tách bảng theo kho vùng miền mà không làm vỡ biên dịch module Đặt hàng; và nếu sau này cần tách `inventory` thành microservice riêng, `InventoryApi` chỉ việc chuyển cài đặt sang HTTP/gRPC client mà code ở `ordering` gần như giữ nguyên.

### 3.2 Facade vs Application Service trong Spring Boot: đừng tạo tầng thừa

Một câu hỏi thực tế rất hay gặp khi review PR: *"Project đã có `PlaceOrderService` rồi, có cần viết thêm `PlaceOrderFacade` bọc ngoài nó nữa không?"*.

Câu trả lời là **không**. Trong kiến trúc nhiều tầng hoặc Clean Architecture bằng Spring Boot, chính **Application Service** (`PlaceOrderService`, `CheckoutService`) đứng điều phối nhiều repository/domain service cho một use case **đã là Facade** theo nghĩa pattern. Tạo thêm một `OrderFacade` chỉ chuyển tiếp 1-1 sang `OrderService` chỉ sinh thêm boilerplate vô ích.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Biến Facade thành God Object

- **Triệu chứng:** `OrderFacade` dài 1.800 dòng, inject 14 dependency, vừa tính thuế, vừa lọc khuyến mãi, vừa tự gọi `JdbcTemplate` và gửi email.
- **Nguyên nhân:** Thấy Facade đứng sẵn ở tầng trên nên mọi ticket mới đều nhét thẳng logic nghiệp vụ vào đó cho nhanh.
- **Cách phát hiện:** Facade chứa nhiều `if/else` về luật nghiệp vụ, inject thẳng repository của nhiều module khác nhau, hoặc constructor vượt quá 7–8 phụ thuộc.
- **Cách sửa:** Trả luật nghiệp vụ về đúng module/domain object; Facade chỉ giữ thứ tự lời gọi và bù trừ. Chia nhỏ Facade theo từng use case (`CheckoutFacade`, `RefundFacade`, `CancelOrderFacade`) thay vì một `OrderFacade` khổng lồ.

### 4.2 Module Facade trả thẳng JPA Entity nội bộ ra ngoài

- **Triệu chứng:** Module `inventory` đổi cột hoặc tách bảng trên `StockEntity` làm vỡ biên dịch ở `ordering`; hoặc `ordering` chạm vào lazy association trên entity trả về gây `LazyInitializationException` / vô tình sửa field khiến Hibernate dirty-checking ghi đè DB.
- **Nguyên nhân:** Lười viết DTO/record công khai nên để `InventoryApi` trả thẳng `@Entity`.
- **Cách phát hiện:** Kiểm tra kiểu trả về và tham số của các interface công khai ở package gốc của module xem có class nào gắn `@Entity` không.
- **Cách sửa:** Facade module luôn nhận và trả về **Java `record` bất biến** thuộc API công khai; giữ `@Entity` ở lại trong package `.internal`.

### 4.3 Facade pass-through chỉ chuyển tiếp đúng 1 lời gọi

- **Triệu chứng:** `UserFacade.findById(id)` chỉ có đúng 1 dòng `return userService.findById(id);` cho toàn bộ 10 method.
- **Nguyên nhân:** Áp dụng khuôn mẫu tầng cứng nhắc ("mọi controller bắt buộc phải đi qua Facade") ngay cả với CRUD đơn giản.
- **Cách phát hiện:** Mở class `*Facade` thấy mọi method đều chỉ uỷ thác 1-1 sang duy nhất một service phía dưới mà không gom bước hay đổi ranh giới module nào.
- **Cách sửa:** Xoá class Facade thừa, cho controller gọi thẳng service; chỉ giữ Facade khi nó gom luồng nhiều bước hoặc làm API công khai của một module.

### 4.4 Đặt `@Transactional` trên method Facade gọi dịch vụ mạng

- **Triệu chứng:** Khi đối tác thanh toán phản hồi chậm 4 giây, toàn bộ ứng dụng treo cứng với lỗi `HikariPool - Connection is not available` dù các API khác không hề liên quan đến thanh toán.
- **Nguyên nhân:** Đặt `@Transactional` ngay đầu hàm `CheckoutFacade.checkout()`, khiến DB connection bị giữ suốt lúc chờ cổng thanh toán và API vận chuyển.
- **Cách phát hiện:** Rà các method vừa có `@Transactional` vừa gọi `RestClient`, `WebClient`, Feign client hoặc SDK bên thứ ba.
- **Cách sửa:** Bỏ `@Transactional` khỏi Facade điều phối gọi mạng; giữ transaction ngắn gọn ở từng module ghi DB và xử lý đồng bộ bằng bước bù trừ + TTL / Outbox.

## 5. Trade-off và khi nào không dùng

Facade là pattern ít chi phí nhất nhưng dễ trượt sang God object nếu thiếu kỷ luật. Bảng dưới phân biệt dứt khoát Facade với hai pattern dễ bị nhầm nhất là **Adapter** và **Mediator**:

| Tiêu chí | Facade | Adapter | Mediator |
|---|---|---|---|
| **Ý định cốt lõi** | Đơn giản hoá lối vào cho nhiều module | Làm khớp 1 interface không tương thích | Điều phối các object ngang hàng giao tiếp nhau |
| **Chiều phụ thuộc** | Một chiều: Client → Facade → Subsystem | Một chiều: Client → Adapter → Adaptee | Hai chiều: các thành phần ↔ Mediator |
| **Thành phần sau biết nó?** | **Không** | **Không** | **Có** (chúng báo sự kiện về Mediator) |

**Khi nào không nên dùng Facade:**
- Chỉ có đúng 1 bước gọi tới 1 service nội bộ (pass-through thừa).
- Các thành phần phía sau cần tương tác hai chiều chằng chịt với nhau (ví dụ các ô nhập liệu trong form hoặc các bước thương lượng ngang hàng) → dùng **Mediator** hoặc Event.
- Luồng trải dài qua nhiều microservice phân tán cần retry/khôi phục sau crash → dùng **Saga**, không dùng một Facade đồng bộ trong bộ nhớ.

Cây quyết định nhanh:

```text
Nhiều client lặp lại luồng nhiều module?   -> Facade (App Service)
Cần API công khai cho Modular Monolith?    -> Module Facade + Modulith
Một interface có sẵn không khớp cần dùng?  -> Adapter
Các module ngang hàng gọi chéo chằng chịt? -> Mediator / Event
Chỉ chuyển tiếp 1-1 tới một service?       -> Gọi thẳng, bỏ Facade
```

## 6. Checklist khi Review PR

Áp dụng nhanh 5 kiểm tra này khi review PR có Facade hoặc Application Service:

- **Facade có đang chứa luật nghiệp vụ (`if/else` tính giá, kiểm kho) không?** Nếu có, đẩy luật về đúng module hoặc domain entity.
- **Method Facade có gắn `@Transactional` bao quanh lời gọi HTTP/SDK bên ngoài không?** Nếu có, yêu cầu tách transaction ngắn về từng bước ghi DB.
- **Nhánh lỗi và nhánh timeout đã được tách bạch chưa?** Thanh toán `Declined` thì bù trừ nhả kho; `Timeout/Pending` tuyệt đối không được vội nhả kho.
- **Module Facade có trả về JPA `@Entity` không?** Yêu cầu map sang Java `record` công khai ở ranh giới module.
- **Facade có chỉ chuyển tiếp 1-1 sang đúng một service duy nhất không?** Nếu không phải ranh giới module, cân nhắc xoá tầng thừa để giảm độ gián tiếp.

## 7. Góc phỏng vấn

:::interview "Facade pattern là gì? Facade khác Application Service ra sao, và khi nào Facade thành God object?"
Trả lời đi thẳng vào vai trò điều phối và ranh giới trách nhiệm:

- **Bản chất:** Facade cung cấp một interface gọn gàng phía trước nhiều thành phần phức tạp (**subsystem**). Nó đặt tên cho một luồng nhiều bước (như `CheckoutFacade.checkout()` gọi tồn kho, tính giá, thanh toán, vận chuyển) và tập trung bước bù trừ khi lỗi ở đúng một chỗ cho mọi client (Web, App, Partner API).
- **Facade vs Application Service:** Trong Spring / kiến trúc nhiều tầng, lớp Application Service điều phối một use case qua nhiều module (như `PlaceOrderService`) thường **chính là một Facade** theo nghĩa pattern; sự khác nhau chỉ là cách đặt tên, không cần bọc thêm một lớp `*Facade` thừa bên ngoài.
- **Dấu hiệu God object & cách phòng:** Facade biến chất khi chứa luật nghiệp vụ của các module, inject trực tiếp nhiều repository khác miền, hoặc phình lên trên 8–10 dependency. Cách giữ mỏng: *"Facade biết thứ tự, module biết luật"*, và tách Facade theo từng use case (`CheckoutFacade`, `RefundFacade`).

**Follow-up hay gặp:**
- *"Có nên đặt `@Transactional` trên method Facade gọi API thanh toán không?"* → **Không.** Giữ transaction DB mở trong lúc chờ lời gọi mạng 2–5 giây sẽ nhanh chóng làm cạn connection pool (HikariCP). Hãy giữ transaction ngắn bên trong từng module ghi DB, còn ở Facade dùng bù trừ (`release`) + TTL giữ chỗ hoặc Transactional Outbox / Saga.
- *"Facade khác Adapter thế nào?"* → Adapter giải bài toán *"không khớp"* (thường bọc 1 SDK/object để chuyển sang target interface có sẵn); Facade giải bài toán *"quá phức tạp"* (tạo interface mới gọn hơn cho cả một nhóm module).

**Bị trừ điểm:** nói Facade "thay thế" hoàn toàn các module bên dưới, đặt luật nghiệp vụ vào Facade, hoặc tạo Facade chỉ chuyển tiếp một lời gọi đơn lẻ.
:::

:::interview "Vì sao module khác nên gọi qua Facade (API công khai) thay vì gọi thẳng repository hay service nội bộ của module?"
Trả lời dưới góc nhìn **Modular Monolith** và bảo trì dài hạn:

- **Che giấu chi tiết nội bộ:** Facade (`InventoryApi`) tạo ra ranh giới ổn định để module `inventory` tự do refactor schema DB, đổi cách lưu tồn kho hay thêm cache mà không làm vỡ biên dịch hay chạy sai luật ở module `ordering`.
- **Không rò rỉ entity:** Facade chỉ trao đổi bằng các kiểu dữ liệu công khai bất biến (`record Reservation`), giữ `@Entity` ở lại bên trong module.
- **Sẵn sàng tách service:** Khi cần tách `inventory` thành microservice riêng, chỉ cần thay cài đặt `InventoryApi` bằng HTTP/gRPC client; toàn bộ module gọi nó gần như không phải sửa.

**Follow-up hay gặp:**
- *"Làm sao kiểm tra tự động trong CI để ngăn dev khác gọi thẳng vào class nội bộ?"* → Kết hợp để class nội bộ trong package `.internal` (hoặc package-private) và dùng **Spring Modulith** (`ApplicationModules.of(App.class).verify()`) hoặc **ArchUnit** đánh fail build ngay khi có import vượt ranh giới hay vòng phụ thuộc.
- *"Module Facade trả về trực tiếp JPA `@Entity` có vấn đề gì?"* → Làm module ngoài dính chặt vào cấu trúc bảng DB, dễ nổ `LazyInitializationException` khi chạm vào quan hệ lazy ngoài session, hoặc vô tình sửa trường dữ liệu khiến Hibernate dirty-checking ghi đè ngoài ý muốn.

**Bị trừ điểm:** cho phép module khác inject thẳng `StockRepository` nội bộ, hoặc chỉ nói miệng về ranh giới mà không có cơ chế kiểm tra tự động trong build.
:::

## Key takeaways

- Facade đặt tên và điều phối luồng nhiều module ở đúng một chỗ, đảm bảo nhánh lỗi và bước bù trừ không bao giờ bị quên giữa các client.
- Nguyên tắc giữ Facade mỏng: Facade biết thứ tự, module biết luật; tránh nhồi logic nghiệp vụ làm Facade phình thành God object.
- Không đặt `@Transactional` bao quanh method Facade có gọi API mạng; giữ transaction ngắn ở từng bước DB và dùng bù trừ kết hợp TTL/Saga.
- Trong Modular Monolith, dùng Facade làm API công khai trả về `record` bất biến (không trả `@Entity`) và khoá ranh giới bằng Spring Modulith hoặc ArchUnit.
- Đừng tạo lớp `*Facade` chỉ để chuyển tiếp 1-1 sang một service duy nhất; bản thân Application Service nhiều bước đã là Facade.
