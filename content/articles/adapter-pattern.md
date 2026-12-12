---
id: art-adapter-pattern
slug: adapter-pattern
title: "Adapter pattern: làm khớp SDK bên thứ ba với interface của bạn"
summary: "Cách dùng Adapter ở ranh giới hệ thống trong Java/Spring: cô lập SDK thanh toán và webhook theo mô hình Port/Adapter, dịch đủ dữ liệu lẫn exception, kiểm soát bằng ArchUnit và phân biệt rõ với Facade, Decorator, Proxy."
topic: design-pattern
subtopic: "Structural"
level: basic
readTimeMin: 18
tags: [adapter, structural, integration, sdk, anti-corruption-layer, wrapper]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-36, q-design-pattern-17]
relatedArticles: [design-patterns-introduction, facade-pattern, decorator-pattern, bridge-pattern, abstract-factory-pattern, proxy-pattern]
---

Mỗi SDK thanh toán, mỗi API hãng vận chuyển đều áp đặt kiểu dữ liệu, mã lỗi và exception riêng. Nếu để chúng lọt thẳng vào `@Service` nghiệp vụ, một đợt nâng cấp SDK hay thêm đối tác mới sẽ biến thành dự án sửa hàng chục file kèm rủi ro vỡ toàn bộ test. **Adapter** là lớp phiên dịch đứng ngay ranh giới hệ thống: phía trong nói ngôn ngữ của SDK, phía ngoài chỉ nói ngôn ngữ miền nghiệp vụ của bạn.

*(Đã quen khái niệm Target/Adaptee và `InputStreamReader`? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng xuống Mục 2–3 để xem mô hình Port/Adapter hai chiều trong Spring Boot 3, ArchUnit test và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Adapter

### 1.1 Nỗi đau trong codebase khi gọi thẳng SDK

Ở giai đoạn MVP của **ShopNow**, đội tích hợp ví Momo bằng cách gọi thẳng SDK bên trong `OrderService`. Trông ban đầu khá gọn, nhưng chỉ vài tháng sau, các kiểu dữ liệu và hằng số của Momo đã loang ra khắp 14 file từ service, controller tới job đối soát:

```java
// TRƯỚC KHI DÙNG ADAPTER: SDK Momo thấm thẳng vào tầng nghiệp vụ
@Service
public class OrderService {
    private final MomoClient momoClient;
    private final OrderRepository orders;

    public PaymentOutcome payOrder(Order order, String idempotencyKey) {
        MomoPaymentRequest req = new MomoPaymentRequest(
            order.id().toString(), order.totalVnd(), idempotencyKey
        );
        try {
            MomoResponse res = momoClient.createPayment(req);
            if (res.resultCode() == 0) {
                return PaymentOutcome.paid(res.transId());
            }
            if (res.resultCode() == 1006) {
                return PaymentOutcome.cancelled();
            }
            return PaymentOutcome.pending(res.transId());
        } catch (MomoTimeoutException e) {
            throw new OrderProcessingException("Momo timeout", e);
        }
    }
}
```

Cái giá phải trả đến rất nhanh. Khi đối tác phát hành SDK phiên bản mới đổi tên vài class, đội mất gần hai tuần sửa hàng loạt file và hàng chục unit test mock `MomoClient`. Tới lúc sản phẩm yêu cầu cắm thêm VNPay, `OrderService` không còn chỗ nào sạch để cắm vào vì toàn bộ luồng thanh toán và `catch` exception đều đang nói ngôn ngữ riêng của Momo.

### 1.2 Bản chất và mô hình tư duy

**Adapter** bọc một object có sẵn với interface không khớp (**adaptee**) để nó cài đặt interface mà code của bạn mong đợi (**target**). Adapter đóng vai phiên dịch viên ngay ranh giới hệ thống: chuyển tham số của bạn sang dạng SDK hiểu, gọi SDK, rồi dịch ngược kết quả và lỗi về ngôn ngữ miền của bạn.

Trong **Hexagonal Architecture** (kiến trúc Port & Adapter), interface target (`PaymentGateway`) chính là **Port** do tầng nghiệp vụ định nghĩa, còn class bọc SDK (`MomoGatewayAdapter`) là **Adapter** nằm ở tầng hạ tầng. Khi ranh giới này bao trọn một hệ thống bên ngoài có mô hình dữ liệu hoàn toàn khác, DDD gọi nó là **Anti-Corruption Layer (ACL)** — tầng chống ô nhiễm ngăn mô hình bên ngoài làm bẩn domain của bạn.

```text
  [ Tầng nghiệp vụ (ShopNow) ]        |   [ Tầng hạ tầng (SDK ngoài) ]
                                      |
  OrderService                        |
       |                              |
       v                              |
  <<interface>> PaymentGateway (Port) |
       ^                              |
       | implements                   |
  MomoGatewayAdapter  ----bọc---->  MomoClient (Adaptee)
  (dịch dữ liệu, mã lỗi, exception)   |
```

Trong Java và Spring, bạn gặp Adapter hàng ngày dù không để ý:

- **JDK:** `InputStreamReader` chuyển `InputStream` (đọc byte) sang `Reader` (đọc ký tự UTF-8); `Arrays.asList(arr)` bọc mảng thành `List` (nhưng là view kích thước cố định, gọi `add()` sẽ ném `UnsupportedOperationException`); `Collections.enumeration(col)` chuyển `Collection` sang `Enumeration` cũ.
- **Spring MVC:** `HandlerAdapter` giúp `DispatcherServlet` gọi đồng nhất mọi loại controller (`@RequestMapping`, `HttpRequestHandler`, functional endpoint) qua đúng một interface.

## 2. Outbound Adapter: cô lập SDK thanh toán (dịch đủ 4 lớp)

Một adapter chất lượng cho dịch vụ bên ngoài không chỉ đổi tên field. Nó phải dịch đủ **bốn lớp**: dữ liệu (đơn vị tiền, định dạng mã, múi giờ), ý nghĩa (mã số kết quả thành trạng thái domain), lỗi (exception của SDK thành exception nghiệp vụ) và hành vi đặc thù của đối tác (timeout, idempotency, mã phản hồi).

### 2.1 Luồng dịch dữ liệu và exception qua ranh giới

Sơ đồ dưới đây minh hoạ cả nhánh thành công lẫn nhánh lỗi: điểm quan trọng nhất là `MomoTimeoutException` bị chặn và bọc lại ngay tại adapter, không bao giờ bay vào `OrderService`:

```flow
title: Outbound Adapter dịch request, mã kết quả và exception
actors: OrderService, MomoGatewayAdapter, MomoClient (SDK), API Momo
OrderService -> MomoGatewayAdapter: charge(PaymentRequest) | Chỉ biết Port PaymentGateway.
MomoGatewayAdapter -> MomoClient (SDK): createPayment(MomoPaymentRequest) | Dịch dữ liệu sang kiểu SDK.
MomoClient (SDK) -> API Momo: HTTPS + chữ ký
API Momo --> MomoClient (SDK): resultCode = 0
MomoClient (SDK) --> MomoGatewayAdapter: MomoResponse
MomoGatewayAdapter --> OrderService: PaymentResult.Success(transId) | Dịch mã số 0 sang sealed record.
note: Nếu API quá thời gian chờ
MomoClient (SDK) -x MomoGatewayAdapter: MomoTimeoutException | Exception riêng của SDK.
MomoGatewayAdapter -x OrderService: PaymentUnavailableException | Đổi kiểu lỗi, vẫn giữ cause gốc.
```

### 2.2 Object Adapter hay Class Adapter trong Java?

GoF mô tả hai cách cài Adapter, nhưng trong Java thực chiến, gần như lúc nào bạn cũng nên chọn **Object Adapter**:

- **Object Adapter (composition):** `MomoGatewayAdapter implements PaymentGateway` và giữ `private final MomoClient momo` trong field. Nó bọc được bất kỳ cài đặt hay subclass nào của `MomoClient`, kể cả object sinh bởi factory/proxy của SDK, và chỉ lộ đúng các method của `PaymentGateway`.
- **Class Adapter (inheritance):** `class MomoAdapter extends MomoClient implements PaymentGateway`. Java chỉ cho kế thừa một class (không hoạt động nếu `MomoClient` là `final`), và tệ nhất là toàn bộ method public của SDK bị lộ hết ra ngoài qua adapter — phá vỡ hoàn toàn mục đích cô lập.

### 2.3 Refactor thực tế với Java 21 và Spring Boot 3

Trước hết, định nghĩa **Target (Port)** hoàn toàn theo ngôn ngữ ShopNow, dùng `record` và `sealed interface` (Java 21) để bắt compiler kiểm tra đủ mọi trạng thái thanh toán:

```java
// Port: chỉ nói ngôn ngữ ShopNow, không một dòng import SDK
public interface PaymentGateway {
    String providerId();
    PaymentResult charge(PaymentRequest request);
}

public record PaymentRequest(
    UUID orderId,
    long amountVnd,
    String idempotencyKey
) {}

public sealed interface PaymentResult {
    record Success(String transactionId) implements PaymentResult {}
    record Declined(String reason) implements PaymentResult {}
    record Pending(String transactionId) implements PaymentResult {}
}
```

Tiếp theo, viết **Object Adapter** để package-private trong `vn.shopnow.payment.adapter.momo`. Spring vẫn tự gom mọi bean `PaymentGateway` qua `List<PaymentGateway>` để chọn theo `providerId()`:

```java
@Component
class MomoGatewayAdapter implements PaymentGateway {
    private final MomoClient momo;

    MomoGatewayAdapter(MomoClient momo) {
        this.momo = momo;
    }

    @Override
    public String providerId() {
        return "momo";
    }

    @Override
    public PaymentResult charge(PaymentRequest req) {
        MomoPaymentRequest momoReq = new MomoPaymentRequest(
            req.orderId().toString(),
            req.amountVnd(),
            req.idempotencyKey()
        );
        try {
            MomoResponse res = momo.createPayment(momoReq);
            return switch (res.resultCode()) {
                case 0 -> new PaymentResult.Success(res.transId());
                case 1006 -> new PaymentResult.Declined("Khách huỷ giao dịch");
                // Mọi mã lạ/đang xử lý đều ánh xạ an toàn sang Pending
                default -> new PaymentResult.Pending(res.transId());
            };
        } catch (MomoTimeoutException e) {
            throw new PaymentUnavailableException("momo", e);
        }
    }
}
```

Hai điểm sống còn ở đoạn code trên:

- **Giữ nguyên `cause` khi dịch exception:** `new PaymentUnavailableException("momo", e)` giúp tầng nghiệp vụ bắt đúng một kiểu lỗi chung cho mọi cổng (để retry hoặc chuyển trạng thái chờ), nhưng log sự cố vẫn giữ đủ stack trace gốc của SDK để debug.
- **Mã lạ mặc định là `Pending`, tuyệt đối không phải `Declined`:** với giao dịch tiền, coi một mã trạng thái mới từ đối tác là thất bại có thể dẫn tới huỷ đơn dù khách đã bị trừ tiền.

### 2.4 Kiểm thử bảng dịch và khoá ranh giới bằng ArchUnit

Chỗ dễ sinh bug nhất của adapter là bảng ánh xạ mã kết quả, đơn vị tiền và trường hợp mất `idempotencyKey`. Hãy viết unit test bằng JUnit 5 `@ParameterizedTest` và Mockito, chạy trong vài mili giây không cần mạng:

```java
class MomoGatewayAdapterTest {
    private final MomoClient momo = mock(MomoClient.class);
    private final MomoGatewayAdapter adapter = new MomoGatewayAdapter(momo);
    private final PaymentRequest req =
        new PaymentRequest(UUID.randomUUID(), 199_000, "idem-1");

    @ParameterizedTest
    @CsvSource({"0,Success", "1006,Declined", "1000,Pending", "9000,Pending"})
    void translatesResultCodesSafely(int code, String expectedType) {
        when(momo.createPayment(any())).thenReturn(new MomoResponse(code, "TX-1"));
        PaymentResult result = adapter.charge(req);
        assertThat(result.getClass().getSimpleName()).isEqualTo(expectedType);
    }

    @Test
    void translatesTimeoutAndPreservesCause() {
        when(momo.createPayment(any())).thenThrow(new MomoTimeoutException("timeout"));
        assertThatThrownBy(() -> adapter.charge(req))
            .isInstanceOf(PaymentUnavailableException.class)
            .hasCauseInstanceOf(MomoTimeoutException.class);
    }

    @Test
    void forwardsAmountAndIdempotencyKeyIntact() {
        when(momo.createPayment(any())).thenReturn(new MomoResponse(0, "TX-1"));
        adapter.charge(req);
        verify(momo).createPayment(argThat(
            m -> m.amount() == 199_000 && "idem-1".equals(m.requestId())
        ));
    }
}
```

Ngoài unit test, Adapter chỉ giữ được giá trị nếu **không ai trong team đi vòng qua nó**. Thêm một luật **ArchUnit** chạy thẳng trong CI để đánh fail build ngay khi có dev nào import package của SDK bên ngoài package `adapter`:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class PaymentBoundaryTest {
    @ArchTest
    static final ArchRule sdkOnlyInAdapter = noClasses()
        .that().resideOutsideOfPackage("..payment.adapter..")
        .should().dependOnClassesThat().resideInAPackage("com.momo.sdk..");
}
```

## 3. Inbound Adapter (Webhook) và khi Java hiện đại thay thế gọn Adapter

Adapter không chỉ có chiều gọi ra (outbound). Trong thực tế tích hợp thanh toán, đối tác sẽ gọi ngược về hệ thống bạn qua **IPN / Webhook** để báo kết quả cuối cùng.

### 3.1 Inbound Adapter nhận callback đối tác

Endpoint nhận webhook chính là **Inbound Adapter**: nó xác thực chữ ký theo quy tắc riêng của đối tác, dịch JSON payload sang `PaymentResult` của ShopNow, gọi vào domain service và trả đúng HTTP status mà đối tác đòi hỏi:

```flow
title: Inbound Adapter dịch webhook Momo sang lệnh nghiệp vụ
actors: API Momo, MomoCallbackAdapter, SignatureVerifier, PaymentResultHandler
API Momo -> MomoCallbackAdapter: POST /callbacks/momo (MomoIpn)
MomoCallbackAdapter -> SignatureVerifier: isValid(ipn) | Chặn giả mạo trước mọi thao tác.
SignatureVerifier --> MomoCallbackAdapter: true
MomoCallbackAdapter -> MomoCallbackAdapter: dịch MomoIpn -> PaymentResult | Chuyển đổi định dạng tại biên.
MomoCallbackAdapter -> PaymentResultHandler: handle(orderId, result) | Tầng lõi chỉ nhận kiểu ShopNow.
PaymentResultHandler --> MomoCallbackAdapter: ok (idempotent)
MomoCallbackAdapter --> API Momo: 204 No Content | Đáp ứng đúng giao thức để Momo ngừng retry.
```

Cài đặt thực tế bằng Spring Boot `@RestController`:

```java
@RestController
@RequestMapping("/callbacks/momo")
class MomoCallbackAdapter {
    private final MomoSignatureVerifier verifier;
    private final PaymentResultHandler payments;

    MomoCallbackAdapter(
        MomoSignatureVerifier verifier,
        PaymentResultHandler payments
    ) {
        this.verifier = verifier;
        this.payments = payments;
    }

    @PostMapping
    ResponseEntity<Void> onResult(@RequestBody MomoIpn ipn) {
        if (!verifier.isValid(ipn)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        UUID orderId = UUID.fromString(ipn.orderId());
        PaymentResult result = ipn.resultCode() == 0
            ? new PaymentResult.Success(ipn.transId())
            : new PaymentResult.Declined("momo:" + ipn.resultCode());
        // Xử lý idempotent vì đối tác có thể gửi trùng webhook
        payments.handle(orderId, result);
        return ResponseEntity.noContent().build();
    }
}
```

Đặt `MomoCallbackAdapter` trong cùng package `..payment.adapter..` để luật ArchUnit bảo vệ cả hai chiều vào–ra. Nhờ vậy, khi thêm VNPay IPN hay ZaloPay callback, tầng `PaymentResultHandler` không phải sửa một dòng nào.

### 3.2 Khi nào Java 21 / Spring thay thế gọn class Adapter cổ điển

Không phải cứ hai interface lệch nhau là phải tạo ngay một file `*Adapter.java` mới:

- **Target là functional interface (1 method) và chỉ cần chuyển lời gọi đơn giản:** dùng thẳng **lambda hoặc method reference** ngay tại `@Configuration` thay vì viết class adapter riêng. Ví dụ, `Clock` hoặc `CurrencyRateLookup` chỉ có 1 hàm thì `CurrencyRateLookup rate = externalClient::fetchRate;` gọn hơn nhiều.
- **Chuyển đổi dữ liệu cấu trúc phức tạp (nhiều DTO lồng nhau):** kết hợp Adapter với **MapStruct** (sinh mapper lúc biên dịch) để class adapter chỉ tập trung vào điều phối, xử lý mã lỗi và dịch exception, không bị ngập bởi 80 dòng getter/setter.

:::tip Adapter sớm ở ranh giới là ngoại lệ hợp lý của YAGNI
Nguyên tắc YAGNI khuyên đừng tạo abstraction trước khi cần, nhưng **ranh giới với hệ thống bên ngoài** (payment, SMS, shipping, ERP) là ngoại lệ xứng đáng nhất. Chi phí viết một adapter 40 dòng lúc đầu cực rẻ, còn chi phí gỡ một SDK đã ăn sâu vào 15 service sau một năm thì cực đắt.
:::

## 4. Bẫy thường gặp và over-engineering

### 4.1 Adapter rò rỉ kiểu dữ liệu hoặc exception của SDK

- **Triệu chứng:** `OrderService` vẫn có `catch (MomoTimeoutException e)` hoặc nhận `MomoResponse` làm kiểu trả về từ `PaymentGateway`.
- **Nguyên nhân:** Chỉ dịch chiều đi (request), quên dịch chiều về (response và exception).
- **Cách phát hiện:** Tìm `import` package SDK ngoài thư mục `adapter`, hoặc chạy luật ArchUnit ở Mục 2.4.
- **Cách sửa:** Đảm bảo signature của target interface chỉ dùng kiểu dữ liệu của domain và bọc mọi SDK exception vào exception nghiệp vụ có giữ `cause`.

### 4.2 Thiết kế Target interface theo đúng hình dạng của SDK đầu tiên

- **Triệu chứng:** `PaymentGateway` có hàm `createPayment(String partnerCode, String requestType, String extraData)` giống hệt SDK Momo; tới lúc tích hợp VNPay thì 3 tham số đó phải truyền `null` hoặc chuỗi rỗng.
- **Nguyên nhân:** Copy chữ ký hàm từ SDK đầu tiên thay vì thiết kế từ nhu cầu thực sự của nghiệp vụ.
- **Cách phát hiện:** Thấy tên tham số hoặc tên method trong port mang thuật ngữ riêng của một nhà cung cấp (`extraData`, `partnerCode`, `resultCode`).
- **Cách sửa:** Thiết kế target từ câu hỏi "nghiệp vụ của mình cần gửi gì và nhận gì", rồi thử nháp nhanh adapter cho nhà cung cấp thứ hai trên giấy để kiểm tra độ trung lập.

### 4.3 Dịch sai mã trạng thái và đơn vị tiền tệ

- **Triệu chứng:** Giao dịch đang chờ xác thực (`Pending`) bị gom chung vào nhánh thất bại, khiến đơn bị huỷ dù tiền đã trừ; hoặc gửi 199 thay vì 199.000 (hoặc lệch đồng/xu với cổng quốc tế như Stripe).
- **Nguyên nhân:** Viết `if (code == 0) success else failed` cho nhanh, không đối chiếu bảng mã và đơn vị tiền tệ của từng đối tác.
- **Cách phát hiện:** Viết `@ParameterizedTest` phủ toàn bộ nhóm mã (thành công, từ chối, đang xử lý, mã không xác định) và kiểm tra đối số truyền sang SDK bằng `verify(..., argThat(...))`.
- **Cách sửa:** Dùng bảng ánh xạ tường minh bằng `switch` trên `sealed interface`; mọi mã chưa xác định đều rơi về `Pending` để job đối soát xử lý; tách rõ đơn vị tiền trong tên biến (`amountVnd`, `amountCents`).

### 4.4 Bọc luôn cả thư viện nền tảng ổn định (over-engineering)

- **Triệu chứng:** Viết `MyClockAdapter` bọc `java.time.Clock`, `MyJsonAdapter` bọc Jackson `ObjectMapper`, hay `ListAdapter` bọc `java.util.List` khi không có nhu cầu đổi thư viện hay lệch mô hình.
- **Nguyên nhân:** Áp dụng máy móc câu "mọi phụ thuộc ngoài đều phải có Adapter" cho cả thư viện chuẩn và nền tảng lõi.
- **Cách phát hiện:** Tầng adapter chỉ chuyển tiếp 1-1 không có bước dịch dữ liệu, dịch lỗi hay gom ngữ nghĩa nào, và thư viện đó gần như không bao giờ bị thay thế.
- **Cách sửa:** Gỡ bỏ lớp bọc thừa; chỉ đặt Adapter ở ranh giới với hệ thống bên ngoài có giao thức/mô hình riêng hoặc thư viện legacy khó sửa.

## 5. Trade-off và khi nào không dùng

Adapter đánh đổi thêm một lớp ánh xạ (và một ít code chuyển đổi DTO/exception) để lấy sự cách ly hoàn toàn trước thay đổi của đối tác. Đặt Adapter cạnh ba pattern cấu trúc hay bị nhầm nhất để thấy rõ ranh giới:

| Pattern | Interface đưa ra so với object bọc | Số object bọc | Mục đích cốt lõi |
|---|---|---|---|
| **Adapter** | **Khác** (đổi sang target client cần) | Thường 1 | Làm khớp hai interface không tương thích |
| **Facade** | **Mới, gọn hơn** | Nhiều module | Che độ phức tạp của cả một subsystem |
| **Decorator** | **Giống hệt** | 1 (xếp chồng được) | Thêm hành vi (log, retry, cache) |
| **Proxy** | **Giống hệt** | 1 | Kiểm soát truy cập (lazy, bảo mật, remote, cache) |

**Khi nào không nên dùng Adapter:**
- Thư viện là một phần ổn định của nền tảng (`java.time`, `SLF4J`, Spring core) và interface đã khớp nhu cầu.
- Bạn sở hữu cả hai phía trong cùng một service nội bộ và sửa trực tiếp interface gốc sạch hơn việc đặt thêm tầng phiên dịch.

Cây quyết định nhanh khi gặp vấn đề tích hợp:

```text
Tích hợp SDK ngoài hoặc thư viện legacy?   -> Adapter (Object)
Nhiều module cần một lối vào dùng chung?   -> Facade
Giữ interface, xếp chồng log/retry/cache?  -> Decorator
Giữ interface, kiểm soát quyền/lazy/RPC?   -> Proxy
Lệch 1 method đơn giản trong nội bộ?       -> Lambda / Method ref
```

## 6. Checklist khi Review PR

Dùng nhanh 5 dấu hiệu này khi review PR tích hợp bên thứ ba:

- **Có `import` package của SDK bên ngoài package `adapter` không?** Nếu service nghiệp vụ hay controller import class của đối tác, yêu cầu kéo vào adapter và bổ sung luật ArchUnit.
- **Exception của SDK đã được dịch sang exception miền chưa?** Kiểm tra khối `try-catch` có giữ nguyên `cause` gốc không, tránh nuốt stack trace.
- **Target interface có bị "nhiễm từ vựng" của đối tác đầu tiên không?** Tên method, tham số và kiểu trả về phải nói ngôn ngữ của hệ thống bạn.
- **Nhánh `default` cho mã trạng thái lạ xử lý thế nào?** Với luồng tiền tệ, mã không rõ ràng tuyệt đối không được ánh xạ thẳng sang `Declined` hay `Success`.
- **Inbound webhook adapter đã kiểm tra chữ ký và đảm bảo idempotent chưa?** Đảm bảo xác thực chữ ký chạy đầu tiên và xử lý lặp không tạo giao dịch đúp.

## 7. Góc phỏng vấn

:::interview "Adapter pattern là gì? Object adapter khác class adapter thế nào? Cho ví dụ trong JDK."
Trả lời đi thẳng vào bài toán thực tế rồi mới nêu cấu trúc:

- **Bản chất:** Adapter bọc một object có interface không khớp (**adaptee**) để nó cài đặt interface client mong đợi (**target**). Ở hệ thống thật (ví dụ tích hợp cổng thanh toán), adapter dịch cả **dữ liệu, ý nghĩa mã lỗi lẫn exception** để SDK không lọt vào tầng nghiệp vụ.
- **Object adapter vs Class adapter:** Object adapter dùng **composition** (giữ adaptee trong field), còn class adapter dùng **inheritance** (kế thừa adaptee và cài target). Trong Java gần như luôn chọn object adapter vì Java đơn kế thừa, không kế thừa được class `final`, và class adapter làm lộ toàn bộ method public của adaptee ra ngoài.
- **Ví dụ thực tế:** JDK có `InputStreamReader` (chuyển `InputStream` byte sang `Reader` ký tự UTF-8), `Arrays.asList` (mảng sang `List`), `Collections.enumeration`; Spring MVC có `HandlerAdapter`.

**Follow-up hay gặp:**
- *"Vì sao `Arrays.asList("a", "b").add("c")` ném `UnsupportedOperationException`?"* → Vì `Arrays.asList` trả về một adapter dạng view bọc trực tiếp mảng gốc có kích thước cố định; nó không sao chép sang `ArrayList`, nên các thao tác đổi kích thước (`add`, `remove`) không được hỗ trợ.
- *"Làm sao đảm bảo trong team không ai gọi vòng qua Adapter để gọi thẳng SDK?"* → Đặt adapter ở package riêng, để class adapter package-private (chỉ lộ Port interface), và thêm test kiến trúc bằng **ArchUnit** đánh fail build nếu code ngoài `..adapter..` import package SDK.

**Bị trừ điểm:** nhầm Adapter với Proxy (Proxy giữ nguyên interface); chỉ dịch request mà quên dịch exception của SDK; hoặc nhầm rằng Java hay dùng class adapter.
:::

:::interview "Adapter và Facade khác nhau thế nào? Áp dụng khi tích hợp nhiều cổng thanh toán bên thứ ba ra sao?"
Trả lời bằng sự đối lập rõ ràng về **ý định** và ví dụ thật:

- **Khác biệt cốt lõi:** **Adapter** giải bài toán *"không khớp"* — thường bọc **một** object có sẵn để khớp với một target interface đã định nghĩa (ví dụ `MomoGatewayAdapter` chuyển `MomoClient` về `PaymentGateway`). **Facade** giải bài toán *"quá phức tạp"* — tạo một interface **mới, gọn hơn** đứng trước **nhiều** module để gom một luồng nhiều bước (ví dụ `CheckoutFacade.checkout()` điều phối tồn kho, giá, thanh toán, vận chuyển).
- **Áp dụng nhiều cổng thanh toán:** Nghiệp vụ định nghĩa một Port `PaymentGateway` trung lập. Mỗi cổng (`MomoGatewayAdapter`, `VnpayGatewayAdapter`) là một Object Adapter độc lập gắn `@Component`, tự dịch dữ liệu, mã trạng thái và exception. Tầng điều phối inject `List<PaymentGateway>` dựng `Map<String, PaymentGateway>` để chọn theo `providerId` (kết hợp Strategy).

**Follow-up hay gặp:**
- *"Adapter có thể đứng cùng Facade trong cùng một luồng không?"* → Có, rất phổ biến: `CheckoutFacade` điều phối nhiều module, và bước thu tiền bên trong Facade gọi tới Port `PaymentGateway`, phía sau Port đó là các Adapter cho từng cổng thanh toán.
- *"Facade khác Application Service hay Controller ở điểm nào?"* → Controller chỉ lo giao thức HTTP (parse request, status code); Application Service điều phối use case trên nhiều module thường chính là một Facade theo nghĩa pattern.

**Bị trừ điểm:** nói Facade làm thay đổi interface của từng module bên dưới, hoặc cho phép Adapter trả thẳng DTO/exception của SDK ra cho `CheckoutFacade`.
:::

## Key takeaways

- Adapter đứng ở ranh giới hệ thống để dịch ngôn ngữ của SDK ngoài sang Port interface của miền nghiệp vụ, giúp nâng cấp hay đổi đối tác chỉ chạm một class.
- Một adapter đầy đủ phải dịch đủ 4 lớp: dữ liệu (đơn vị tiền, format), ý nghĩa (mã trạng thái), exception (giữ nguyên cause) và hành vi đặc thù đối tác.
- Luôn ưu tiên Object Adapter (composition) trong Java; Class Adapter bị giới hạn đơn kế thừa và làm lộ method của SDK ra ngoài.
- Bảo vệ ranh giới Adapter bằng package-private kết hợp ArchUnit test, và test kỹ bảng dịch mã trạng thái bằng `@ParameterizedTest`.
- Phân biệt theo interface: Adapter đổi interface để làm khớp, Facade tạo lối vào gọn cho nhiều module, còn Decorator và Proxy giữ nguyên interface.
