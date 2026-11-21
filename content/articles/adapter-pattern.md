---
id: art-adapter-pattern
slug: adapter-pattern
title: "Adapter pattern: làm khớp SDK bên thứ ba với interface của bạn"
summary: "Adapter đổi một interface có sẵn thành interface mà code của bạn mong đợi: object adapter và class adapter, dịch cả dữ liệu lẫn exception, ví dụ trong JDK, giữ SDK ngoài khỏi code nghiệp vụ và kiểm tra bằng ArchUnit."
topic: design-pattern
subtopic: "Structural"
level: basic
readTimeMin: 15
tags: [adapter, structural, integration, sdk, anti-corruption-layer, wrapper]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-36, q-design-pattern-17]
relatedArticles: [design-patterns-introduction, facade-pattern, decorator-pattern, bridge-pattern, abstract-factory-pattern, proxy-pattern]
---

Mỗi SDK thanh toán, mỗi API hãng vận chuyển đều có kiểu dữ liệu, mã lỗi và exception riêng. Để chúng lọt vào code nghiệp vụ, đổi nhà cung cấp sẽ là một dự án sửa hàng chục file. Adapter là pattern đứng giữa: bên trong nói ngôn ngữ của SDK, bên ngoài nói ngôn ngữ của bạn. Đây là pattern hoàn vốn nhanh nhất ở ranh giới hệ thống; phỏng vấn hay hỏi nó cùng câu "Adapter khác Facade, Decorator thế nào".

## 1. Tổng quan: Adapter là gì và tại sao cần

Mục này trả lời: tích hợp trực tiếp với SDK bên ngoài gây ra vấn đề gì, và Adapter giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

**ShopNow** tích hợp ví Momo bằng cách gọi thẳng SDK trong `OrderService`: tạo `MomoPaymentRequest`, đọc `resultCode` (số nguyên: 0 là thành công, 1006 là khách huỷ...), bắt `MomoTimeoutException`. Sau một năm, kiểu và hằng số của SDK xuất hiện trong 14 file: service, controller, job đối soát, test. Khi nhà cung cấp phát hành SDK phiên bản mới đổi tên vài class, đội mất hai tuần để sửa; khi muốn thêm cổng thứ hai, không có chỗ nào để "cắm" vào vì mọi thứ đều nói ngôn ngữ của Momo.

### 1.2 Adapter là gì

**Adapter** là pattern bọc một object có sẵn (**adaptee**) để nó cài đặt một interface khác (**target**) mà client mong đợi. Adapter **dịch** lời gọi: đổi tham số của client sang dạng adaptee hiểu, gọi adaptee, rồi đổi kết quả và lỗi về dạng client hiểu.

Hình dung cục chuyển đổi ổ cắm khi đi du lịch: phích cắm của bạn và ổ điện ở nước ngoài đều không đổi, cục chuyển đổi ở giữa làm hai bên khớp nhau. Phép so sánh dừng ở chỗ: adapter phần mềm còn phải dịch cả "ý nghĩa" (mã lỗi 1006 nghĩa là "khách huỷ"), không chỉ hình dạng.

```text
 OrderService --> <<interface>> PaymentGateway   (target: ngôn ngữ của ShopNow)
                         ^
                 MomoGatewayAdapter  --bọc-->  MomoClient   (adaptee: ngôn ngữ của SDK)
```

### 1.3 Dùng để làm gì

- Tích hợp SDK thanh toán, API hãng vận chuyển, dịch vụ gửi SMS về interface của bạn.
- Dùng thư viện cũ hoặc module legacy trong code mới mà không sửa chúng.
- Trong JDK: `InputStreamReader` (byte thành ký tự), `Arrays.asList` (mảng thành `List`), `Collections.enumeration` (`Collection` thành `Enumeration` cũ). Trong Spring MVC: `HandlerAdapter` để `DispatcherServlet` gọi mọi loại handler qua một interface.

### 1.4 Vì sao chọn Adapter (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Gọi SDK trực tiếp | Ít code | Kiểu và lỗi của SDK lan khắp nơi; đổi nhà cung cấp rất đắt | Prototype, một nơi dùng duy nhất |
| **Adapter** | SDK chỉ nằm ở một class; thêm nhà cung cấp là thêm adapter | Thêm một tầng, phải dịch kiểu | Mọi ranh giới với hệ thống ngoài |
| Sửa SDK cho khớp | Không có tầng dịch | Không sửa được code của bên khác; mất khi nâng cấp | Hầu như không bao giờ |

**Khi nào không nên dùng:** interface của thư viện đã đúng là thứ bạn cần, và thư viện là một phần ổn định của nền tảng (ví dụ `java.time`); bọc nó chỉ thêm tầng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Design pattern là gì](design-patterns-introduction).

- **Mục 2**: thuật ngữ (target, adaptee, object adapter...).
- **Mục 3**: luồng dịch của một lời gọi, kể cả khi lỗi (có sơ đồ động); ví dụ trong JDK.
- **Mục 4**: adapter cho cổng thanh toán của ShopNow; giữ ranh giới bằng test kiến trúc.
- **Mục 5–6**: bẫy và so sánh với Facade, Decorator, Proxy.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Target** | Interface client muốn dùng | `PaymentGateway` |
| **Adaptee** | Class có sẵn với interface không khớp | `MomoClient` của SDK |
| **Adapter** | Class cài đặt target và dịch sang adaptee | `MomoGatewayAdapter` |
| **Object adapter** | Adapter **giữ** adaptee trong một field (composition) | Cách dùng trong bài |
| **Class adapter** | Adapter **kế thừa** adaptee và cài đặt target | Ít dùng trong Java |
| **Anti-corruption layer** | Tầng dịch ở mức kiến trúc, giữ mô hình của bạn không bị mô hình bên ngoài "làm bẩn" | Package `payment.adapter` |

**Mô hình tư duy:** ranh giới hệ thống là nơi hai "ngôn ngữ" gặp nhau. Adapter là phiên dịch viên đứng đúng ở ranh giới; mọi thứ phía trong chỉ nói ngôn ngữ của bạn.

## 3. Cơ chế hoạt động

### 3.1 Một lời gọi thành công

```flow
title: Adapter dịch request, gọi SDK, dịch kết quả
actors: OrderService, MomoGatewayAdapter, MomoClient (SDK), API Momo
OrderService -> MomoGatewayAdapter: charge(PaymentRequest) | OrderService chỉ biết interface PaymentGateway.
MomoGatewayAdapter -> MomoGatewayAdapter: đổi PaymentRequest -> MomoPaymentRequest | Dịch tên trường, đơn vị tiền, mã đơn.
MomoGatewayAdapter -> MomoClient (SDK): createPayment(momoReq)
MomoClient (SDK) -> API Momo: HTTPS + chữ ký
API Momo --> MomoClient (SDK): resultCode = 0
MomoClient (SDK) --> MomoGatewayAdapter: MomoResponse
MomoGatewayAdapter -> MomoGatewayAdapter: resultCode 0 -> PaymentResult.SUCCESS | Dịch cả ý nghĩa: số nguyên của SDK thành trạng thái của ShopNow.
MomoGatewayAdapter --> OrderService: PaymentResult.success(transId)
```

### 3.2 Dịch cả exception

Adapter chỉ dịch dữ liệu mà để exception của SDK bay ra ngoài thì SDK vẫn lọt vào code nghiệp vụ, qua khối `catch`. Bản đúng dịch luôn lỗi:

```flow
title: Exception của SDK không được lọt ra khỏi adapter
actors: OrderService, MomoGatewayAdapter, MomoClient (SDK)
OrderService -> MomoGatewayAdapter: charge(PaymentRequest)
MomoGatewayAdapter -> MomoClient (SDK): createPayment(momoReq)
MomoClient (SDK) -x MomoGatewayAdapter: MomoTimeoutException | Kiểu exception riêng của SDK.
MomoGatewayAdapter -> MomoGatewayAdapter: bọc thành PaymentUnavailableException("momo", cause) | Giữ nguyên nhân gốc để debug, nhưng đổi kiểu.
MomoGatewayAdapter -x OrderService: PaymentUnavailableException | OrderService bắt exception của ShopNow, giống hệt với mọi cổng khác.
```

### 3.3 Adapter trong JDK: `InputStreamReader`

`InputStream` đọc **byte**; code xử lý văn bản muốn đọc **ký tự**. `InputStreamReader` là adapter: cài đặt `Reader` (target), bọc `InputStream` (adaptee), và giải mã byte thành ký tự theo bộ mã.

```flow
title: InputStreamReader: adapter từ byte sang ký tự
actors: BufferedReader, InputStreamReader (adapter), FileInputStream (adaptee)
BufferedReader -> InputStreamReader (adapter): read(char[]) | Phía trên chỉ biết interface Reader.
InputStreamReader (adapter) -> FileInputStream (adaptee): read(byte[]) | Adaptee chỉ biết đọc byte.
FileInputStream (adaptee) --> InputStreamReader (adapter): các byte UTF-8
InputStreamReader (adapter) -> InputStreamReader (adapter): giải mã UTF-8 thành ký tự | Phần dịch: chữ "đ" là 2 byte nhưng là 1 ký tự.
InputStreamReader (adapter) --> BufferedReader: char[]
```

### 3.4 Object adapter và class adapter

GoF mô tả hai cách cài Adapter:

- **Object adapter** (dùng ở mục 4.2): adapter **giữ** một tham chiếu tới adaptee và chuyển lời gọi. Adapter bọc được bất kỳ object nào cài adaptee, kể cả lớp con của nó, và chỉ lộ ra đúng interface target.
- **Class adapter**: adapter **kế thừa** adaptee và cài interface target (`class MomoAdapter extends MomoClient implements PaymentGateway`). Không cần object thứ hai, nhưng Java chỉ cho kế thừa một class, adapter gắn chặt với đúng class đó (không bọc được lớp con khác hay object tạo bởi factory của SDK), và mọi method public của SDK lộ ra qua adapter, phá đúng ranh giới mà adapter cần giữ.

Trong Java, object adapter gần như luôn là lựa chọn đúng.

Adapter dễ bị nhầm với ba pattern cấu trúc khác có cùng hình dáng "một object bọc object khác". Khác biệt nằm ở **interface**:

| Pattern | Interface đưa ra so với object được bọc | Mục đích |
|---|---|---|
| **Adapter** | **Khác**: interface mà client mong đợi | Làm hai thứ không khớp làm việc được với nhau |
| **Facade** | **Đơn giản hơn**, gộp nhiều object | Che độ phức tạp của cả một hệ thống con |
| **Decorator** | **Giống hệt** | Thêm hành vi (log, retry) mà không đổi interface |
| **Proxy** | **Giống hệt** | Kiểm soát truy cập (lười, bảo mật, từ xa, cache) |

### 3.5 Adapter phải dịch những gì

Một adapter cho dịch vụ bên ngoài chỉ thật sự cô lập được khi nó dịch đủ bốn lớp, không chỉ tên trường:

1. **Dữ liệu**: tên trường, đơn vị (đồng hay xu, giây hay mili giây), múi giờ của thời điểm, định dạng mã (UUID của ShopNow so với chuỗi 50 ký tự của Momo).
2. **Ý nghĩa**: mã kết quả dạng số thành trạng thái của ShopNow (mục 3.1), và đặc biệt là các mã **không rõ ràng** (đang xử lý, hết hạn) phải được ánh xạ thành trạng thái an toàn (`Pending`), không phải `Success`.
3. **Lỗi**: exception và mã lỗi của SDK thành exception của ShopNow (mục 3.2), phân biệt lỗi **tạm thời** (thử lại được) với lỗi **vĩnh viễn** (từ chối).
4. **Hành vi**: timeout, retry, mã idempotency, giới hạn tần suất của đối tác. Những quy tắc riêng của từng đối tác nằm trong adapter, không rò ra code nghiệp vụ.

Trong thiết kế hướng miền (DDD), một tầng adapter như vậy cho cả một hệ thống bên ngoài được gọi là **anti-corruption layer**: nó ngăn mô hình và thuật ngữ của hệ thống kia "làm bẩn" mô hình của bạn.

## 4. Sử dụng trong thực tế

### 4.1 Target interface theo ngôn ngữ của bạn

Target không nhắc tới SDK nào. Để ý kiểu kết quả là của ShopNow.

```java
public interface PaymentGateway {
    String providerId();                              // "momo", "vnpay"
    PaymentResult charge(PaymentRequest request);
}

public record PaymentRequest(UUID orderId, long amount, String idempotencyKey) {}

public sealed interface PaymentResult {
    record Success(String transactionId) implements PaymentResult {}
    record Declined(String reason) implements PaymentResult {}
    record Pending(String transactionId) implements PaymentResult {}
}
```

### 4.2 Adapter cho Momo

SDK trong ví dụ là API minh hoạ. Để ý ba phần dịch: request, mã kết quả, exception.

```java
@Component
class MomoGatewayAdapter implements PaymentGateway {
    private final MomoClient momo;                     // adaptee
    MomoGatewayAdapter(MomoClient momo) { this.momo = momo; }

    @Override public String providerId() { return "momo"; }

    @Override
    public PaymentResult charge(PaymentRequest req) {
        MomoPaymentRequest momoReq = new MomoPaymentRequest(
            req.orderId().toString(), req.amount(), req.idempotencyKey());
        try {
            MomoResponse res = momo.createPayment(momoReq);
            return switch (res.resultCode()) {
                case 0 -> new PaymentResult.Success(res.transId());
                case 1006 -> new PaymentResult.Declined("Khách huỷ giao dịch");
                default -> new PaymentResult.Pending(res.transId());
            };
        } catch (MomoTimeoutException e) {
            throw new PaymentUnavailableException("momo", e);
        }
    }
}
```

Nâng cấp SDK chỉ sửa class này. Thêm VNPay là thêm `VnpayGatewayAdapter`; nơi dùng chọn adapter theo `providerId()` như với Strategy.

### 4.3 Giữ ranh giới bằng test kiến trúc

Adapter chỉ có giá trị khi không ai gọi vòng qua nó. Luật ArchUnit dưới đây làm build thất bại nếu code ngoài package adapter dùng class của SDK:

```java
@AnalyzeClasses(packages = "vn.shopnow")
class PaymentBoundaryTest {
    @ArchTest
    static final ArchRule sdkOnlyInAdapter = noClasses()
        .that().resideOutsideOfPackage("..payment.adapter..")
        .should().dependOnClassesThat().resideInAPackage("com.momo.sdk..");
}
```

### 4.4 Test bảng dịch của adapter

Phần dễ sai nhất của adapter là bảng dịch mã kết quả và lỗi. Test nó trực tiếp với SDK giả, không gọi mạng:

```java
class MomoGatewayAdapterTest {

    private final MomoClient momo = mock(MomoClient.class);
    private final MomoGatewayAdapter adapter = new MomoGatewayAdapter(momo);
    private final PaymentRequest req = new PaymentRequest(UUID.randomUUID(), 199_000, "idem-1");

    @ParameterizedTest
    @CsvSource({
        "0,    Success",
        "1006, Declined",
        "1000, Pending",       // đang chờ khách xác nhận
        "9000, Pending"        // mã lạ: an toàn là Pending, không phải Success
    })
    void translatesResultCodes(int resultCode, String expectedType) {
        when(momo.createPayment(any())).thenReturn(new MomoResponse(resultCode, "TX-1"));
        assertThat(adapter.charge(req).getClass().getSimpleName()).isEqualTo(expectedType);
    }

    @Test
    void translatesTimeoutAndKeepsCause() {
        when(momo.createPayment(any())).thenThrow(new MomoTimeoutException("read timeout"));
        assertThatThrownBy(() -> adapter.charge(req))
                .isInstanceOf(PaymentUnavailableException.class)
                .hasCauseInstanceOf(MomoTimeoutException.class);
    }

    @Test
    void sendsAmountAndIdempotencyKeyUnchanged() {
        when(momo.createPayment(any())).thenReturn(new MomoResponse(0, "TX-1"));
        adapter.charge(req);
        verify(momo).createPayment(argThat(m -> m.amount() == 199_000 && m.requestId().equals("idem-1")));
    }
}
```

Test thứ ba bắt loại lỗi nguy hiểm nhất của adapter thanh toán: dịch sai đơn vị tiền (gửi 199 thay vì 199.000) hay làm mất mã idempotency, khiến khách bị trừ tiền hai lần khi thử lại.

### 4.5 Adapter chiều vào: nhận callback của đối tác

Momo báo kết quả cuối cùng qua một callback HTTP (IPN) gửi tới ShopNow. Đây là adapter theo chiều **ngược lại**: dịch request của đối tác thành lệnh của ShopNow, để code nghiệp vụ không biết định dạng của Momo:

```java
@RestController
@RequestMapping("/callbacks/momo")
class MomoCallbackAdapter {
    private final MomoSignatureVerifier verifier;
    private final PaymentResultHandler payments;       // interface của ShopNow, không biết Momo

    MomoCallbackAdapter(MomoSignatureVerifier verifier, PaymentResultHandler payments) {
        this.verifier = verifier;
        this.payments = payments;
    }

    @PostMapping
    ResponseEntity<Void> onResult(@RequestBody MomoIpn ipn) {
        if (!verifier.isValid(ipn)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();    // chữ ký sai: bỏ qua
        }
        UUID orderId = UUID.fromString(ipn.orderId());
        PaymentResult result = ipn.resultCode() == 0
                ? new PaymentResult.Success(ipn.transId())
                : new PaymentResult.Declined("momo:" + ipn.resultCode());
        payments.handle(orderId, result);                                      // idempotent theo orderId
        return ResponseEntity.noContent().build();                             // Momo cần 204 để ngừng gửi lại
    }
}
```

Các điểm quyết định:

1. **Kiểm tra chữ ký trước mọi thứ**: endpoint công khai, ai cũng gửi được request giả mạo "thanh toán thành công".
2. **Xử lý idempotent**: đối tác gửi lại callback khi không nhận được phản hồi đúng; nhận hai lần không được ghi nhận thanh toán hai lần.
3. **Mã phản hồi theo yêu cầu của đối tác** cũng là một phần của việc dịch, nằm trong adapter.
4. Luật ArchUnit ở mục 4.3 mở rộng cho cả package `callbacks`: chỉ adapter được phụ thuộc vào các class định dạng của Momo.

## 5. Bẫy thường gặp và sự cố

### 5.1 Adapter để lọt kiểu hoặc exception của SDK

- **Triệu chứng:** `OrderService` vẫn có `catch (MomoTimeoutException e)`; target interface trả về `MomoResponse`.
- **Nguyên nhân:** chỉ dịch một chiều (request), quên kết quả và lỗi.
- **Cách phát hiện:** tìm `import` package của SDK ngoài package adapter (luật ở mục 4.3).
- **Cách sửa:** target chỉ dùng kiểu của bạn; dịch mọi exception sang exception nghiệp vụ.

### 5.2 Target interface sao chép SDK

- **Triệu chứng:** `PaymentGateway` có method `createPayment(String partnerCode, String requestType, String extraData...)`, y hệt SDK Momo; thêm VNPay thì không vừa.
- **Nguyên nhân:** thiết kế target từ SDK đầu tiên thay vì từ nhu cầu của mình.
- **Cách sửa:** thiết kế target từ góc nhìn nghiệp vụ ("thu tiền đơn này"), kiểm tra bằng cách thử viết adapter cho nhà cung cấp thứ hai trên giấy.

### 5.3 Dịch sai ý nghĩa mã trạng thái

- **Triệu chứng:** giao dịch "đang xử lý" bị coi là thất bại, khách bị trừ tiền nhưng đơn bị huỷ.
- **Nguyên nhân:** gom mọi mã khác 0 thành "thất bại".
- **Cách sửa:** bảng ánh xạ tường minh từng mã; mã không biết thì là "chưa rõ" (`Pending`) và đưa vào đối soát, không bao giờ mặc định là thất bại với giao dịch tiền.

:::tip Adapter sớm ở ranh giới
YAGNI khuyên không xây trước, nhưng ranh giới với hệ thống bên ngoài là ngoại lệ hợp lý: chi phí viết adapter lúc đầu nhỏ, chi phí gỡ SDK khỏi hàng chục file về sau rất lớn.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Adapter | Facade | Decorator | Proxy |
|---|---|---|---|---|
| Ý định | Làm khớp interface | Đơn giản hoá nhiều module | Thêm hành vi | Kiểm soát truy cập |
| Interface | **Đổi** sang target | Interface mới, gọn hơn | Giữ nguyên | Giữ nguyên |
| Số object bọc | Một | Nhiều | Một | Một |

```text
Hai interface không khớp, cần dùng chung?        -> Adapter
Nhiều module, client cần một lối vào gọn?         -> Facade
Giữ interface, thêm log/retry/cache?              -> Decorator
Giữ interface, kiểm soát khi nào/ai được gọi?     -> Proxy
```

Object adapter (composition) gần như luôn tốt hơn class adapter trong Java: Java chỉ cho kế thừa một lớp, và class adapter lộ toàn bộ method của adaptee ra ngoài.

## 7. Góc phỏng vấn

:::interview "Adapter pattern là gì? Object adapter khác class adapter thế nào?"
Adapter bọc một object có interface không khớp (adaptee) để nó cài đặt interface client mong đợi (target), dịch tham số, kết quả và lỗi. Object adapter giữ adaptee trong field (composition), class adapter kế thừa adaptee; Java hay dùng object adapter vì chỉ kế thừa được một lớp và không muốn lộ method của adaptee. Ví dụ: `InputStreamReader`, `Arrays.asList`, `HandlerAdapter`. Điểm cộng: nêu việc dịch exception và giữ SDK ở một package. Bị trừ điểm: nhầm Adapter với Proxy (Proxy giữ nguyên interface).
:::

:::interview "Adapter và Facade khác nhau thế nào?"
Adapter làm một interface có sẵn khớp với interface client cần, thường bọc một object (SDK Momo về `PaymentGateway`). Facade tạo một interface mới, gọn hơn cho cả nhóm module (`CheckoutFacade` gọi tồn kho, giá, thanh toán, vận chuyển). Adapter giải "không khớp", Facade giải "quá phức tạp". Bị trừ điểm: nói Facade đổi interface của từng module bên dưới.
:::

## Key takeaways

- Adapter bọc adaptee để cài đặt target interface của bạn, dịch request, kết quả và exception.
- Thiết kế target từ nhu cầu nghiệp vụ, không sao chép SDK đầu tiên.
- Dùng object adapter (composition); class adapter hiếm khi hợp trong Java.
- Giữ SDK ở một package và kiểm tra ranh giới bằng test kiến trúc.
- Ở ranh giới với hệ thống ngoài, viết Adapter sớm là khoản đầu tư rẻ.
