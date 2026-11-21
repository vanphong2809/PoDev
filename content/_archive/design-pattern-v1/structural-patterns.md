---
id: art-structural-patterns
slug: structural-patterns
title: "Structural pattern: Adapter, Facade, Decorator, Proxy và Composite"
summary: "Năm pattern cấu trúc hay gặp nhất: bọc SDK bên thứ ba bằng Adapter, gom luồng checkout bằng Facade, xếp chồng retry và metric bằng Decorator, Proxy và dynamic proxy, cây sản phẩm combo bằng Composite."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 21
tags: [structural, adapter, facade, decorator, proxy, dynamic-proxy, composite, bridge, flyweight]
updatedAt: 2026-11-12
relatedQuestions: [q-design-pattern-03, q-design-pattern-04, q-design-pattern-17, q-design-pattern-18]
relatedArticles: [design-patterns-introduction, behavioral-patterns-in-depth, design-patterns-in-spring]
---

Hệ thống backend thật hiếm khi chỉ gồm code của bạn: có SDK thanh toán của bên thứ ba, API của hãng vận chuyển, các module nội bộ cũ, và vô số yêu cầu "bọc thêm" log, retry, cache. Structural pattern là bộ công cụ để ghép những mảnh đó lại mà không làm chúng dính chặt vào nhau. Năm pattern trong bài đều "bọc một object", nên phỏng vấn Middle và Senior rất hay hỏi chúng **khác nhau ở đâu**; câu trả lời được điểm cao luôn bắt đầu từ ý định, không phải sơ đồ.

## 1. Tổng quan: structural pattern là gì và tại sao cần

Mục này trả lời: khi ghép các thành phần lại với nhau thì gặp vấn đề gì, và mỗi pattern trong bài giải quyết vấn đề nào.

### 1.1 Vấn đề cần giải quyết

Luồng thanh toán của **ShopNow** sau hai năm có bốn vấn đề:

- **SDK bên thứ ba lọt vào code nghiệp vụ.** ShopNow tích hợp ba cổng thanh toán, mỗi SDK có kiểu request, mã lỗi và exception riêng. `OrderService` import cả ba SDK; khi một nhà cung cấp nâng cấp SDK, đội phải sửa ở 14 file.
- **Controller biết quá nhiều module.** Luồng checkout gọi lần lượt tồn kho, giá, khuyến mãi, thanh toán, vận chuyển. Ba controller (web, app, API đối tác) đều chép chuỗi lời gọi này, và cả ba từng gọi sai thứ tự.
- **Tính năng phụ được nhét vào từng class.** Đội muốn đo thời gian, log và retry cho mọi lời gọi API hãng vận chuyển. Mỗi client tự viết lại vòng retry và đoạn đo thời gian, mỗi nơi một kiểu.
- **Sản phẩm combo phá vỡ cách tính giá.** Combo chứa sản phẩm và có thể chứa combo khác. Code tính giá đầy `instanceof` và đệ quy viết tay; thêm "quà tặng kèm" làm sai giá của các combo lồng nhau.

### 1.2 Structural pattern là gì

**Structural pattern** là nhóm pattern về cách **ghép class và object thành cấu trúc lớn hơn**, sao cho các phần vẫn thay được độc lập. Phần lớn chúng làm việc bằng cách **bọc** (wrap) một object và chuyển lời gọi cho nó (delegation).

Năm phép so sánh đời thường cho năm pattern:

- **Adapter** là cục chuyển đổi ổ cắm khi đi du lịch: phích cắm và ổ điện đều không đổi, cục chuyển đổi làm hai bên khớp nhau.
- **Facade** là quầy lễ tân khách sạn: bạn chỉ nói "tôi muốn trả phòng", lễ tân tự làm việc với buồng phòng, kế toán, bảo vệ.
- **Decorator** là ốp lưng điện thoại có pin dự phòng: điện thoại vẫn dùng như cũ, chỉ có thêm tính năng; ốp nào lắp chồng lên ốp nào là do bạn chọn.
- **Proxy** là thư ký lọc cuộc gọi: người gọi tưởng đang nói với giám đốc, thư ký quyết định có chuyển máy hay không.
- **Composite** là thùng hàng chứa hộp nhỏ, hộp nhỏ chứa sản phẩm: hỏi "tổng giá trị bao nhiêu" thì thùng, hộp hay sản phẩm đều trả lời được theo cùng một cách.

Các phép so sánh dừng ở chỗ: trong code, lớp bọc có thể được thêm, bớt, đổi thứ tự lúc khởi động mà không sửa object bên trong.

```text
 Pattern    | Câu hỏi nó trả lời
 Adapter    | Hai interface không khớp, làm sao dùng chung?
 Facade     | Nhiều module phức tạp, làm sao cho một lối vào đơn giản?
 Decorator  | Thêm tính năng mà không sửa class, có thể xếp chồng?
 Proxy      | Kiểm soát việc gọi tới object thật (khi nào, ai, có cần gọi)?
 Composite  | Xử lý một phần tử và một nhóm phần tử như nhau?
```

### 1.3 Dùng để làm gì

- **Adapter**: bọc SDK thanh toán, API hãng vận chuyển, thư viện cũ về một interface của bạn. Trong JDK: `InputStreamReader` (byte thành ký tự), `Arrays.asList` (mảng thành `List`).
- **Facade**: một service `CheckoutFacade` gom luồng nhiều module; một client SDK nội bộ che các API rời rạc.
- **Decorator**: log, đo thời gian, retry, cache, nén quanh một client. Trong JDK: `BufferedInputStream` bọc `FileInputStream`.
- **Proxy**: lazy load (Hibernate trả về proxy cho entity chưa tải), kiểm tra quyền, gọi từ xa (Feign client), cache, và toàn bộ Spring AOP (`@Transactional`, `@Cacheable`).
- **Composite**: combo sản phẩm, cây danh mục, menu, quy tắc khuyến mãi lồng nhau ("A và (B hoặc C)").

### 1.4 Vì sao chọn structural pattern (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Gọi SDK/module trực tiếp | Ít code, dễ đọc | Phụ thuộc chặt, đổi nhà cung cấp là sửa nhiều nơi | Prototype, một nơi dùng duy nhất |
| Kế thừa để thêm tính năng | Quen thuộc | Bùng nổ số lớp con (log + retry + cache = 7 tổ hợp), không đổi được lúc chạy | Gần như không bao giờ cho việc này |
| **Bọc bằng structural pattern** | Ranh giới rõ, thay từng phần độc lập, xếp chồng được | Thêm lớp gián tiếp, stack trace dài hơn | Tích hợp bên ngoài, tính năng cắt ngang, cấu trúc cây |
| AOP / framework (Spring, Resilience4j) | Không phải viết lớp bọc | Cơ chế ẩn, có bẫy riêng | Tính năng cắt ngang nhiều class |

**Khi nào không nên dùng:**

- Chỉ một nơi gọi SDK và không có kế hoạch đổi nhà cung cấp: Adapter riêng có thể chờ tới khi cần.
- Facade chỉ chuyển tiếp một lời gọi tới một module: đó là tầng thừa.
- Tính năng cắt ngang áp dụng cho hàng chục class (transaction, bảo mật): dùng AOP của framework thay vì viết tay hàng chục decorator.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction), [Behavioral pattern cơ bản](behavioral-patterns-basics) (composition và delegation).

- **Mục 2**: thuật ngữ và mô hình phân biệt các pattern "bọc".
- **Mục 3**: cấu trúc của từng pattern, dynamic proxy của JDK và CGLIB; Bridge và Flyweight ở mức nhận diện.
- **Mục 4**: sửa bốn vấn đề của ShopNow.
- **Mục 5–6**: bẫy (thứ tự decorator, proxy và `final`, Facade phình to) và bảng so sánh.
- **Mục 7**: trả lời các câu so sánh kinh điển.

Đọc xong, bạn chọn đúng pattern cho từng tình huống "bọc", và giải thích được Adapter, Decorator, Proxy khác nhau ở ý định.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom vai trò của các object trong năm pattern.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Target** | Interface mà code của bạn muốn dùng | `PaymentGateway` |
| **Adaptee** | Class có sẵn với interface không khớp | `MomoClient` của SDK |
| **Wrapper** | Object bọc object khác, giữ nó trong một field | `RetryingQuoteClient` |
| **Subsystem** | Các module phía sau một Facade | Tồn kho, giá, thanh toán |
| **Real subject** | Object thật mà Proxy đại diện | `GhnQuoteClient` gọi API thật |
| **Dynamic proxy** | Lớp proxy được sinh ra lúc chạy, không viết tay | `Proxy.newProxyInstance(...)` |
| **Component** | Interface chung cho phần tử đơn và nhóm (Composite) | `CatalogItem` |
| **Leaf** | Phần tử đơn, không chứa phần tử khác | `Product` |
| **Composite** | Phần tử chứa danh sách component con | `Combo` |
| **Cross-cutting concern** | Tính năng cắt ngang nhiều class: log, metric, retry, transaction | Đo thời gian mọi lời gọi API ngoài |

**Mô hình tư duy:** cả năm pattern đều có "một object đứng trước object khác". Phân biệt chúng bằng hai câu hỏi:

```text
 Interface có đổi không?
   Đổi sang interface khác          -> Adapter
   Gộp nhiều interface thành một    -> Facade
   Giữ nguyên interface:
     Mục đích là THÊM hành vi        -> Decorator
     Mục đích là KIỂM SOÁT truy cập  -> Proxy
     Bọc một nhóm cùng interface     -> Composite
```

## 3. Cơ chế hoạt động

Mục này mô tả cấu trúc của từng pattern, rồi đi sâu vào cách Java tạo proxy lúc chạy, vì đó là nền của Spring AOP và Hibernate.

### 3.1 Adapter

```text
 OrderService ----> <<interface>> PaymentGateway
                         ^
                         |
                   MomoGatewayAdapter <>----> MomoClient (SDK)
                   charge(req):
                     1. đổi PaymentRequest -> MomoPaymentRequest
                     2. gọi momoClient.createPayment(...)
                     3. đổi MomoResponse/exception -> PaymentResult
```

1. Bạn định nghĩa **target interface** theo ngôn ngữ nghiệp vụ của mình.
2. Adapter cài đặt target và giữ adaptee trong một field (**object adapter**).
3. Mỗi lời gọi: dịch tham số, gọi adaptee, dịch kết quả **và cả exception**.

Java có thể làm **class adapter** (kế thừa adaptee và cài đặt target), nhưng ít dùng vì Java chỉ cho kế thừa một lớp và nó lộ toàn bộ method của adaptee.

### 3.2 Facade

```text
 WebController ---+
 AppController ---+--> CheckoutFacade.checkout(cart, customer)
 PartnerApi ------+        1. inventory.reserve(...)
                           2. pricing.quote(...)
                           3. promotion.apply(...)
                           4. payment.charge(...)
                           5. shipping.book(...)
```

Facade không thêm tính năng mới, nó **đặt tên và sắp thứ tự** cho một luồng nhiều bước. Các module phía sau vẫn dùng trực tiếp được khi cần; Facade chỉ là lối vào thuận tiện. Trong ứng dụng Spring, application service (lớp `...Service` điều phối use case) thường đóng vai trò Facade.

### 3.3 Decorator

```text
 client -> MeteredQuoteClient -> RetryingQuoteClient -> GhnQuoteClient -> API GHN
           (đo thời gian)         (thử lại khi timeout)   (gọi HTTP thật)
           cùng interface ShippingQuoteClient ở mọi tầng
```

Sơ đồ động dưới đây theo một lời gọi đi qua chuỗi đó, trong trường hợp lần gọi đầu tới hãng vận chuyển bị timeout:

```flow
title: Một lời gọi đi qua chuỗi decorator (lần đầu timeout, lần hai thành công)
actors: OrderService, MeteredQuoteClient, RetryingQuoteClient, GhnQuoteClient
OrderService -> MeteredQuoteClient: quote(from, to, weight) | Nơi dùng chỉ biết interface ShippingQuoteClient.
MeteredQuoteClient -> MeteredQuoteClient: bắt đầu đo thời gian
MeteredQuoteClient -> RetryingQuoteClient: quote(...) | Cùng interface, chuyển tiếp vào tầng trong.
RetryingQuoteClient -> GhnQuoteClient: quote(...) lần 1
GhnQuoteClient -x RetryingQuoteClient: CarrierTimeoutException | API hãng vận chuyển không trả lời kịp.
RetryingQuoteClient -> GhnQuoteClient: quote(...) lần 2 | Decorator retry tự thử lại; các tầng ngoài không biết có lỗi.
GhnQuoteClient --> RetryingQuoteClient: Quote
RetryingQuoteClient --> MeteredQuoteClient: Quote
MeteredQuoteClient -> MeteredQuoteClient: ghi Timer | Thời gian đo được gồm cả hai lần thử.
MeteredQuoteClient --> OrderService: Quote
```

1. Mỗi decorator cài đặt **cùng interface** với object nó bọc.
2. Decorator nhận object bên trong **từ bên ngoài** qua constructor, nên ai lắp ráp sẽ quyết định thứ tự.
3. Mỗi lời gọi: làm phần việc của mình (trước và/hoặc sau), rồi chuyển cho object bên trong.

Thứ tự lắp **thay đổi hành vi**: metric bọc ngoài retry đo tổng thời gian kể cả các lần thử lại; retry bọc ngoài metric thì mỗi lần thử được đo riêng. `java.io` là ví dụ kinh điển: `new BufferedReader(new InputStreamReader(new FileInputStream(f), UTF_8))` vừa có Adapter (byte sang ký tự) vừa có Decorator (thêm bộ đệm).

### 3.4 Proxy và dynamic proxy

Proxy có cấu trúc giống Decorator (cùng interface, giữ object thật), nhưng ý định là **kiểm soát truy cập**:

| Loại proxy | Kiểm soát điều gì | Ví dụ |
|---|---|---|
| **Virtual proxy** | Trì hoãn tạo/tải object đắt tới khi thật sự dùng | Hibernate lazy entity |
| **Protection proxy** | Kiểm tra quyền trước khi gọi | Method security của Spring |
| **Remote proxy** | Object ở máy khác, proxy lo mạng và tuần tự hoá | Feign client, RMI stub |
| **Caching proxy** | Trả kết quả đã lưu, không gọi object thật | `@Cacheable` |

Một điểm khác Decorator: proxy thường **tự tạo hoặc tự tìm** object thật (virtual proxy tạo khi cần, remote proxy tự kết nối), client không lắp ráp nó.

Viết tay một proxy cho mỗi interface rất tốn công, nên Java có hai cách sinh proxy lúc chạy:

```text
 JDK dynamic proxy                    Sinh lớp con (CGLIB, ByteBuddy)
 Proxy.newProxyInstance(              class OrderService$$SpringCGLIB$$0
   loader, [ShippingQuoteClient],         extends OrderService
   handler)                             override từng method
 mọi lời gọi -> handler.invoke(         -> gọi interceptor -> super.method()
   proxy, method, args)
 Chỉ proxy được INTERFACE             Proxy được CLASS; không chặn được
 Ép kiểu về class thật -> lỗi         method final/private/static, class final
```

1. **JDK dynamic proxy** (`java.lang.reflect.Proxy`): tạo một object cài đặt các interface bạn chỉ định; mọi lời gọi đi vào một `InvocationHandler` duy nhất. Không cần thư viện ngoài, nhưng chỉ làm việc với interface.
2. **Proxy bằng lớp con**: thư viện sinh bytecode một lớp con của class thật và override các method. Spring dùng CGLIB (đóng gói sẵn trong `spring-core`); Hibernate dùng ByteBuddy. Từ Spring Boot 2.0, mặc định Spring AOP dùng cách này (`spring.aop.proxy-target-class=true`) kể cả khi bean có interface.

Cơ chế Spring áp dụng proxy cho `@Transactional`, và vì sao gọi method trong cùng class thì bỏ qua proxy, được phân tích kỹ ở bài [Spring AOP và proxy](spring-aop-proxy).

### 3.5 Composite

```text
 <<interface>> CatalogItem: price(), name()
        ^                       ^
     Product (leaf)          Combo (composite)
     price = giá niêm yết    children: List<CatalogItem>
                             price = tổng price() của con, trừ % combo

 Combo "Gói văn phòng"
   +-- Product "Laptop"
   +-- Combo "Phụ kiện"
         +-- Product "Chuột"
         +-- Product "Bàn phím"
```

1. Leaf và composite cùng cài đặt `CatalogItem`.
2. Composite giữ danh sách con kiểu `CatalogItem` (có thể là leaf hoặc composite khác).
3. Lời gọi `price()` trên composite tự đệ quy xuống cây. Client không cần `instanceof`.

### 3.6 Bridge và Flyweight: nhận diện là đủ

Hai pattern structural còn lại ít gặp trong code nghiệp vụ, nhưng nên nhận ra:

- **Bridge** tách hai chiều thay đổi thành hai cây phân cấp nối nhau bằng composition. Ví dụ: loại thông báo (xác nhận đơn, khuyến mãi) và kênh gửi (email, SMS, Zalo). Kế thừa cho cả hai chiều cần 3 × 3 = 9 lớp; Bridge cần 3 + 3, loại thông báo giữ một tham chiếu tới kênh. JDBC là ví dụ: code của bạn dùng API `java.sql`, driver cài đặt phía còn lại.
- **Flyweight** dùng chung các object bất biến giống nhau thay vì tạo mới. `Integer.valueOf()` trả về object có sẵn cho giá trị từ -128 tới 127; `Money.of(0, "VND")` trả về một instance dùng chung là cùng ý tưởng.

## 4. Sử dụng trong thực tế

Mục này sửa bốn vấn đề của ShopNow. Các SDK trong ví dụ là API minh hoạ, không phải SDK thật của nhà cung cấp.

### 4.1 Adapter cho cổng thanh toán

Đầu tiên là target interface theo ngôn ngữ của ShopNow. Để ý nó không nhắc tới bất kỳ SDK nào.

```java
public interface PaymentGateway {
    PaymentResult charge(PaymentRequest request);   // PaymentResult: SUCCESS, DECLINED, PENDING
}
```

Adapter dịch cả dữ liệu lẫn lỗi. Để ý khối `catch`: exception của SDK không được lọt ra ngoài.

```java
@Component
class MomoGatewayAdapter implements PaymentGateway {
    private final MomoClient momo;                   // adaptee: SDK của nhà cung cấp

    MomoGatewayAdapter(MomoClient momo) { this.momo = momo; }

    @Override
    public PaymentResult charge(PaymentRequest req) {
        MomoPaymentRequest momoReq = new MomoPaymentRequest(
            req.orderId().toString(), req.amount(), req.idempotencyKey());
        try {
            MomoResponse res = momo.createPayment(momoReq);
            return switch (res.resultCode()) {
                case 0 -> PaymentResult.success(res.transId());
                case 1006 -> PaymentResult.declined("Khách huỷ giao dịch");
                default -> PaymentResult.pending(res.transId());
            };
        } catch (MomoTimeoutException e) {
            throw new PaymentUnavailableException("momo", e);   // exception của ShopNow
        }
    }
}
```

`OrderService` chỉ thấy `PaymentGateway`. Khi nhà cung cấp nâng cấp SDK, chỉ class này phải sửa; khi thêm cổng mới, viết thêm một adapter.

### 4.2 Facade cho luồng checkout

Facade gom chuỗi lời gọi mà ba controller đang chép. Để ý nó chỉ điều phối, không chứa luật nghiệp vụ của từng module.

```java
@Service
public class CheckoutFacade {
    private final InventoryService inventory; private final PricingService pricing;
    private final PaymentGateway payment;     private final ShippingService shipping;
    // constructor injection lược bớt

    @Transactional
    public CheckoutResult checkout(Cart cart, Customer customer) {
        Reservation reservation = inventory.reserve(cart.items());
        Quote quote = pricing.quote(cart, customer);
        PaymentResult paid = payment.charge(PaymentRequest.of(quote, customer));
        if (!paid.isSuccess()) {
            inventory.release(reservation);
            return CheckoutResult.failed(paid.reason());
        }
        return CheckoutResult.ok(shipping.book(cart, customer.address()));
    }
}
```

Ba controller giờ gọi một method. Thứ tự các bước được viết đúng một lần. (Gọi cổng thanh toán bên trong transaction database có cái giá riêng; cách tách được bàn ở bài `@Transactional` của chủ đề Spring.)

### 4.3 Decorator cho client hãng vận chuyển

Mỗi decorator làm đúng một việc. Đoạn dưới là decorator retry; để ý nó chỉ thử lại với lỗi tạm thời và với thao tác **chỉ đọc** (lấy báo giá).

```java
public interface ShippingQuoteClient { Quote quote(Address from, Address to, int weightGram); }

public class RetryingQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner; private final int maxAttempts;

    public RetryingQuoteClient(ShippingQuoteClient inner, int maxAttempts) {
        this.inner = inner; this.maxAttempts = maxAttempts;
    }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        for (int attempt = 1; ; attempt++) {
            try {
                return inner.quote(from, to, weightGram);
            } catch (CarrierTimeoutException e) {
                if (attempt >= maxAttempts) throw e;      // hết lượt thì ném lỗi gốc
            }
        }
    }
}
```

Decorator đo thời gian có cùng hình dáng, ghi `Timer` của Micrometer quanh lời gọi `inner.quote(...)`. Việc lắp ráp nằm ở một chỗ duy nhất:

```java
@Configuration
class ShippingClientConfig {
    @Bean
    ShippingQuoteClient shippingQuoteClient(RestClient ghnRestClient, MeterRegistry registry) {
        ShippingQuoteClient real = new GhnQuoteClient(ghnRestClient);
        return new MeteredQuoteClient(new RetryingQuoteClient(real, 3), registry);
    }
}
```

Nơi dùng inject `ShippingQuoteClient` mà không biết có hai lớp bọc. Muốn bỏ retry cho môi trường test, chỉ sửa cấu hình. Trong dự án thật, retry và circuit breaker thường dùng thư viện như Resilience4j, nhưng bên trong nó vẫn là ý tưởng Decorator.

### 4.4 Proxy: caching proxy và dynamic proxy

Proxy dưới đây kiểm soát việc **có gọi** API thật hay không. Để ý nó tự quyết định, client không biết có cache.

```java
public class CachingQuoteProxy implements ShippingQuoteClient {
    private final ShippingQuoteClient real;
    private final Map<QuoteKey, Quote> cache = new ConcurrentHashMap<>();

    public CachingQuoteProxy(ShippingQuoteClient real) { this.real = real; }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        QuoteKey key = new QuoteKey(from.districtId(), to.districtId(), weightGram / 500);
        return cache.computeIfAbsent(key, k -> real.quote(from, to, weightGram));
    }
}
```

Bản này đủ để minh hoạ pattern; cache production cần giới hạn kích thước và thời gian sống (Caffeine, Redis). Khi muốn cùng một hành vi cho **mọi** interface, dùng JDK dynamic proxy:

```java
public final class SlowCallLogger {
    @SuppressWarnings("unchecked")
    public static <T> T wrap(T target, Class<T> iface, Duration threshold) {
        InvocationHandler handler = (proxy, method, args) -> {
            long start = System.nanoTime();
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();                       // ném lại exception gốc
            } finally {
                Duration took = Duration.ofNanos(System.nanoTime() - start);
                if (took.compareTo(threshold) > 0) log.warn("{} chậm: {} ms", method.getName(), took.toMillis());
            }
        };
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
    }
}
```

`SlowCallLogger.wrap(client, ShippingQuoteClient.class, Duration.ofMillis(500))` trả về một object cài đặt `ShippingQuoteClient`. Đây chính là thứ Spring làm ở quy mô lớn: sinh proxy lúc chạy và chạy interceptor trước khi gọi object thật. Để ý phải gỡ `InvocationTargetException`, nếu không caller sẽ nhận exception bọc thay vì exception gốc.

### 4.5 Composite cho sản phẩm combo

Leaf và composite cùng một interface. Để ý `Combo.price()` không cần biết con là sản phẩm hay combo.

```java
public sealed interface CatalogItem permits Product, Combo {
    String name();
    long price();
}

public record Product(String name, long listPrice) implements CatalogItem {
    public long price() { return listPrice; }
}

public record Combo(String name, List<CatalogItem> children, int discountPercent) implements CatalogItem {
    public Combo {
        children = List.copyOf(children);           // bất biến, không thể tự thêm chính mình sau khi tạo
    }
    public long price() {
        long sum = children.stream().mapToLong(CatalogItem::price).sum();
        return sum * (100 - discountPercent) / 100;
    }
}
```

Combo "Gói văn phòng" chứa laptop và combo "Phụ kiện" tính giá đúng ở mọi độ sâu. Thêm "quà tặng kèm" là thêm một loại `CatalogItem` có `price()` bằng 0, không sửa code tính giá.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều xuất phát từ việc lớp bọc "rò rỉ" hoặc được lắp sai.

### 5.1 Adapter để lọt kiểu và exception của SDK

- **Triệu chứng:** `OrderService` vẫn có `catch (MomoTimeoutException e)`; đổi nhà cung cấp vẫn phải sửa code nghiệp vụ.
- **Nguyên nhân:** adapter chỉ dịch tham số, không dịch kết quả và exception; hoặc target interface trả về thẳng kiểu của SDK.
- **Cách phát hiện:** tìm `import` package của SDK bên ngoài thư mục adapter (có thể kiểm tra tự động bằng ArchUnit).
- **Cách sửa:** target interface chỉ dùng kiểu của bạn; adapter dịch mọi exception sang exception nghiệp vụ.

### 5.2 Lắp decorator sai thứ tự

- **Triệu chứng:** metric báo thời gian gọi hãng vận chuyển 200 ms trong khi người dùng chờ 3 giây; hoặc cache lưu cả kết quả lỗi.
- **Nguyên nhân:** retry bọc ngoài metric (mỗi lần thử được đo riêng, thời gian tổng không ai đo); cache đặt trong retry thay vì ngoài cùng.
- **Cách phát hiện:** vẽ lại chuỗi lắp ráp từ lớp cấu hình; viết test cho trường hợp lỗi rồi thành công ở lần thử thứ hai.
- **Cách sửa:** lắp ở một chỗ duy nhất, đặt thứ tự có chủ đích (thường: metric → cache → retry → client thật) và ghi chú lý do.

### 5.3 Ép kiểu proxy và method `final`

- **Triệu chứng:** `ClassCastException: class jdk.proxy2.$Proxy45 cannot be cast to class GhnQuoteClient`; hoặc advice (log, transaction) im lặng không chạy trên một method.
- **Nguyên nhân:** JDK dynamic proxy chỉ cài đặt interface, không phải lớp con của class thật. Với proxy lớp con (CGLIB), method `final`, `private`, `static` không override được nên không bị chặn.
- **Cách phát hiện:** in `obj.getClass()`; kiểm tra method có `final` không.
- **Cách sửa:** luôn inject và dùng theo interface; không đánh dấu `final` cho method cần được proxy.

### 5.4 Facade thành God object

- **Triệu chứng:** `CheckoutFacade` 2.000 dòng, chứa luật tính khuyến mãi, kiểm tra tồn kho, mọi thứ.
- **Nguyên nhân:** coi Facade là nơi đặt mọi logic thay vì chỉ điều phối.
- **Cách sửa:** Facade chỉ gọi module theo thứ tự; luật nghiệp vụ nằm trong module tương ứng. Tách Facade theo use case (`CheckoutFacade`, `RefundFacade`).

:::pitfall Composite có vòng lặp
Nếu cấu trúc cây cho phép thêm con sau khi tạo, một combo có thể vô tình chứa chính nó (trực tiếp hoặc qua combo khác) và `price()` gây `StackOverflowError`. Tạo composite bất biến như mục 4.5, hoặc kiểm tra vòng khi thêm con, nhất là khi cây được dựng từ dữ liệu trong database.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng dưới là câu trả lời ngắn gọn cho câu hỏi "các pattern bọc khác nhau thế nào".

| | Adapter | Facade | Decorator | Proxy | Composite |
|---|---|---|---|---|---|
| Ý định | Làm khớp interface | Đơn giản hoá lối vào | Thêm hành vi | Kiểm soát truy cập | Coi nhóm như một phần tử |
| Interface | Đổi | Interface mới, gọn hơn | Giữ nguyên | Giữ nguyên | Giữ nguyên |
| Số object bọc | Một | Nhiều module | Một (xếp chồng được) | Một | Nhiều con |
| Ai tạo object bên trong | Thường inject | Inject | Người lắp ráp, từ ngoài | Thường proxy tự tạo/định vị | Người dựng cây |

```text
Tích hợp thư viện/SDK có interface khác?           -> Adapter
Client phải gọi nhiều module theo thứ tự?            -> Facade
Thêm log/metric/retry cho vài client, cần xếp chồng? -> Decorator (tự viết hoặc thư viện)
Cùng hành vi cho rất nhiều class?                    -> AOP / dynamic proxy của framework
Lazy load, kiểm quyền, gọi từ xa, cache?             -> Proxy
Dữ liệu dạng cây, xử lý lá và nhánh như nhau?        -> Composite
```

Ranh giới Decorator và Proxy đôi khi mờ: `@Cacheable` là proxy về cơ chế, nhưng nhìn từ góc "thêm cache vào method" lại giống decorator. Khi trả lời, hãy nói rõ bạn đang nhìn theo **ý định** nào.

## 7. Góc phỏng vấn

Câu hỏi về structural pattern gần như luôn là câu so sánh; nêu ý định trước, ví dụ sau.

:::interview "Decorator và Proxy khác nhau thế nào?"
Cả hai cùng interface và bọc một object. Decorator thêm hành vi, do client lắp từ ngoài và xếp chồng được (`BufferedInputStream` bọc `FileInputStream`). Proxy kiểm soát truy cập tới object thật: lazy load, kiểm quyền, gọi từ xa, cache; thường tự tạo hoặc định vị object thật (Hibernate lazy proxy, Feign client). Điểm cộng: nói Spring AOP là proxy sinh lúc chạy, JDK dynamic proxy chỉ cho interface, CGLIB sinh lớp con và không chặn được method `final`. Bị trừ điểm: "giống hệt nhau" hoặc chỉ so sơ đồ.
:::

:::interview "Adapter và Facade khác nhau thế nào?"
Adapter làm một interface có sẵn khớp với interface client mong đợi, thường bọc một object (SDK thanh toán về `PaymentGateway`). Facade tạo một interface mới đơn giản hơn cho cả một nhóm module (`CheckoutFacade` gọi tồn kho, giá, thanh toán, vận chuyển). Adapter giải bài toán "không khớp", Facade giải bài toán "quá phức tạp". Bị trừ điểm: nói Facade đổi interface của từng module, hoặc để adapter lọt exception của SDK ra ngoài.
:::

## Key takeaways

- Năm pattern đều bọc object; phân biệt bằng ý định: khớp interface, đơn giản hoá, thêm hành vi, kiểm soát truy cập, xử lý cây.
- Adapter phải dịch cả dữ liệu lẫn exception; target interface chỉ dùng kiểu của bạn.
- Thứ tự lắp decorator thay đổi hành vi; lắp ở một chỗ và ghi rõ lý do.
- JDK dynamic proxy chỉ cho interface; proxy lớp con không chặn được method final, private, static.
- Composite cho phép tính trên cây không cần instanceof; giữ cây bất biến để tránh vòng lặp.
