---
id: art-abstract-factory-pattern
slug: abstract-factory-pattern
title: "Abstract Factory: tạo cả một họ object luôn khớp nhau"
summary: "Cách Abstract Factory gom một họ object phải đi cùng nhau (như client, verifier và parser của cổng thanh toán), phân biệt với Factory Method, cách giảm đau khi thêm loại sản phẩm và contract test trong Spring Boot 3."
topic: design-pattern
subtopic: "Creational"
level: intermediate
readTimeMin: 18
tags: [abstract-factory, creational, product-family, factory-method, spring]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-14, q-design-pattern-39]
relatedArticles: [factory-method-pattern, builder-pattern, prototype-pattern, adapter-pattern, bridge-pattern]
---

Một số object chỉ có ý nghĩa khi đi **cùng một bộ**: client gọi API của Momo bắt buộc phải đi cùng bộ kiểm tra chữ ký HMAC của Momo và bộ đọc payload webhook của Momo. Nếu bạn tách từng món ra chọn riêng theo cấu hình, sớm muộn cũng sẽ có một đợt deploy ghép nhầm — và lỗi chỉ lộ ra khi đơn hàng kẹt hàng loạt trên production. **Abstract Factory** biến cả "bộ" đó thành một đơn vị nguyên khối: chọn họ một lần, nhận trọn bộ object luôn tương thích nhau.

*(Đã hiểu khái niệm product family? Bạn có thể lướt nhanh Mục 1 rồi xuống thẳng Mục 2–3 để xem cách phối hợp Abstract Factory với Spring Boot 3, `@Profile`, contract test và cách mở rộng trục loại sản phẩm mà không trả `null`.)*

## 1. Bài toán thực tế và bản chất của Abstract Factory

### 1.1 Nỗi đau trong codebase thực tế

Tại **ShopNow**, mỗi cổng thanh toán (Momo, VNPay, ZaloPay) cần đủ ba thành phần: `PaymentClient` gọi API tạo giao dịch, `SignatureVerifier` kiểm tra chữ ký webhook, và `WebhookParser` đọc nội dung sự kiện. Ban đầu, cả ba được cấu hình qua ba key YAML độc lập và inject rời rạc vào tầng xử lý:

```java
// TRƯỚC KHI DÙNG ABSTRACT FACTORY: chọn rời từng thành phần theo cấu hình
@Service
public class WebhookHandler {
    private final Map<String, SignatureVerifier> verifiers;
    private final Map<String, WebhookParser> parsers;
    private final PaymentRoutingConfig config;

    public PaymentEvent handle(String providerId, String body, String signature) {
        // Hai key cấu hình độc lập: một lần gõ nhầm YAML là ghép lệch hai nhà cung cấp!
        SignatureVerifier verifier = verifiers.get(config.verifierKeyFor(providerId));
        WebhookParser parser = parsers.get(config.parserKeyFor(providerId));

        if (!verifier.verify(body, signature)) {
            throw new InvalidSignatureException(providerId);
        }
        return parser.parse(body);
    }
}
```

Trong một lần cập nhật cấu hình staging lên production, khoá `verifier` của Momo bị trỏ nhầm sang `"vnpay"`. Hậu quả: toàn bộ webhook báo thanh toán thành công từ Momo bị từ chối với HTTP 401; **2.000 đơn hàng** (số liệu minh hoạ) kẹt cứng ở trạng thái *"chờ thanh toán"* dù tiền đã trừ khỏi ví khách. Mọi unit test riêng lẻ đều xanh vì bản thân từng class không sai — chỉ có **tổ hợp ghép chúng lại** là sai.

### 1.2 Bản chất và mô hình tư duy

**Abstract Factory** (nhóm Creational của GoF) định nghĩa một interface (**Abstract Factory**) chứa **nhiều method tạo object** — mỗi method tương ứng một **Abstract Product** (interface sản phẩm). Mỗi bản cài đặt (**Concrete Factory**) chịu trách nhiệm tạo ra trọn vẹn một **họ sản phẩm (Product Family)** các **Concrete Product** được thiết kế để khớp với nhau.

Client chỉ phụ thuộc vào interface Abstract Factory và các interface Abstract Product — tuyệt đối không phụ thuộc class cụ thể của bất kỳ nhà cung cấp nào:

```text
 <<interface>> PaymentProviderFactory
 + createClient(): PaymentClient
 + createSignatureVerifier(): SignatureVerifier
 + createWebhookParser(): WebhookParser
        ^                         ^
        |                         |
 MomoProviderFactory        VnpayProviderFactory
  -> MomoClient              -> VnpayClient
  -> MomoHmacVerifier        -> VnpaySha512Verifier
  -> MomoWebhookParser       -> VnpayWebhookParser
```

Ngoài bài toán cổng thanh toán, ví dụ kinh điển của Abstract Factory là bộ widget giao diện theo hệ điều hành/theme (Button, Input, Dialog cùng phong cách) và `DocumentBuilderFactory` / `XPathFactory` / `TransformerFactory` trong JAXP của JDK (chọn trọn một họ cài đặt XML parser).

**Mô hình tư duy hai trục bất đối xứng:** Abstract Factory tồn tại trên hai trục — **trục họ** (Momo, VNPay, ZaloPay) và **trục loại sản phẩm** (client, verifier, parser). Thêm một *họ* mới cực rẻ (chỉ thêm class mới, tuân thủ Open/Closed), nhưng thêm một *loại sản phẩm* mới lại đắt (phải sửa interface factory và mọi concrete factory). Vì vậy, chỉ chọn pattern này khi tập loại sản phẩm tương đối ổn định còn số lượng họ tăng dần.

## 2. Cô lập họ sản phẩm trong Spring Boot 3 và kiểm chứng bằng Contract Test

### 2.1 Từ lỗi ghép nhầm tới luồng nhất quán theo họ

Khi chọn rời từng thành phần, không có rào chắn nào ở compiler hay cấu trúc code ngăn tổ hợp sai:

```flow
title: Chọn rời từng thành phần: webhook Momo bị kiểm tra bằng thuật toán VNPay
actors: API Momo, WebhookHandler, Verifier (chọn rời), Parser (chọn rời)
API Momo -> WebhookHandler: POST /webhook/momo + chữ ký HMAC-SHA256 | Momo báo khách đã trả tiền.
WebhookHandler -> Verifier (chọn rời): verify(body, sig) | Cấu hình verifier bị trỏ nhầm sang VNPay.
Verifier (chọn rời) --> WebhookHandler: false (sai chữ ký) | Thuật toán VNPay không khớp HMAC của Momo.
WebhookHandler -x API Momo: HTTP 401 Unauthorized | Từ chối webhook hợp lệ.
note Parser (chọn rời): không bao giờ được gọi
note: Đơn kẹt ở "chờ thanh toán" dù khách đã bị trừ tiền
```

Khi gom cả ba thành phần vào `PaymentProviderFactory`, `WebhookHandler` chỉ chọn **họ** đúng một lần duy nhất theo `providerId`, rồi lấy mọi công cụ xử lý từ chính factory đó:

```flow
title: Abstract Factory: mọi thành phần lấy ra từ cùng một họ
actors: WebhookHandler, MomoProviderFactory, MomoHmacVerifier, MomoWebhookParser
WebhookHandler -> WebhookHandler: chọn factory theo providerId = "momo" | Chỉ một quyết định duy nhất.
WebhookHandler -> MomoProviderFactory: createSignatureVerifier()
MomoProviderFactory --> WebhookHandler: MomoHmacVerifier
WebhookHandler -> MomoHmacVerifier: verify(body, signature) | Đúng thuật toán HMAC của Momo.
MomoHmacVerifier --> WebhookHandler: true (hợp lệ)
WebhookHandler -> MomoProviderFactory: createWebhookParser()
MomoProviderFactory --> WebhookHandler: MomoWebhookParser | Cùng họ, không thể ghép lệch.
WebhookHandler -> MomoWebhookParser: parse(body)
MomoWebhookParser --> WebhookHandler: PaymentEvent
```

**Quan hệ với Factory Method:** bên trong một Abstract Factory, từng method như `createClient()` hay `createWebhookParser()` thực chất thường đóng vai một Factory Method. Điểm khác nằm ở **phạm vi** (tạo *cả một họ* liên quan thay vì *một* sản phẩm) và **cơ chế** (Abstract Factory dùng **composition** — client nhận và giữ một đối tượng factory — thay vì kế thừa lớp cha).

### 2.2 Cài đặt thực chiến với Java 21, Spring Boot 3 và vòng đời sản phẩm

Một điểm rất dễ dính lỗi trên production là tên method `create...` khiến lập trình viên vô thức `new` lại mọi thứ ở mỗi request. Trong Spring Boot 3, hãy phân biệt rõ theo bản chất từng sản phẩm:
- **Đắt khi khởi tạo và thread-safe** (như `PaymentClient` giữ HTTP connection pool, `SignatureVerifier` nạp sẵn secret key): tạo **đúng một lần** trong constructor (hoặc inject sẵn dưới dạng bean) rồi factory chỉ trả lại tham chiếu đó. Tạo mới HTTP client cho mỗi webhook sẽ làm rò socket/connection rất nhanh.
- **Nhẹ và stateless** (`WebhookParser`): tạo một lần hay tạo mới đều được.
- **Có trạng thái theo từng lần gọi** (bộ đệm, ngữ cảnh tạm): bắt buộc tạo mới mỗi lần gọi.

```java
public interface PaymentProviderFactory {
    String providerId();
    PaymentClient createClient();
    SignatureVerifier createSignatureVerifier();
    WebhookParser createWebhookParser();
}

@Component
class MomoProviderFactory implements PaymentProviderFactory {
    private final PaymentClient client;
    private final SignatureVerifier verifier;
    private final WebhookParser parser;

    MomoProviderFactory(MomoProperties props, RestClient.Builder restBuilder) {
        // Khởi tạo một lần để tái sử dụng HTTP connection pool và khoá đã nạp
        this.client = new MomoClient(restBuilder, props.endpoint(), props.accessKey());
        this.verifier = new MomoHmacVerifier(props.secretKey());
        this.parser = new MomoWebhookParser();
    }

    @Override
    public String providerId() { return "momo"; }

    @Override
    public PaymentClient createClient() { return client; }

    @Override
    public SignatureVerifier createSignatureVerifier() { return verifier; }

    @Override
    public WebhookParser createWebhookParser() { return parser; }
}
```

`WebhookHandler` chỉ phụ thuộc interface `PaymentProviderFactory` và gom toàn bộ concrete factory do Spring inject thành `Map` bất biến lúc khởi động:

```java
@Service
public class WebhookHandler {
    private final Map<String, PaymentProviderFactory> factories;

    public WebhookHandler(List<PaymentProviderFactory> all) {
        this.factories = all.stream()
            .collect(Collectors.toUnmodifiableMap(
                PaymentProviderFactory::providerId,
                Function.identity()
            ));
    }

    public PaymentEvent handle(String providerId, String body, String signature) {
        PaymentProviderFactory factory = factories.get(providerId);
        if (factory == null) {
            throw new UnknownProviderException(providerId);
        }
        if (!factory.createSignatureVerifier().verify(body, signature)) {
            throw new InvalidSignatureException(providerId);
        }
        return factory.createWebhookParser().parse(body);
    }
}
```

**Đổi trọn bộ theo môi trường trong Spring Boot 3:** môi trường `staging` cần dùng đồng thời URL sandbox, secret key sandbox và parser sandbox. Chỉ cần đặt `@Profile("!staging")` cho factory thật và `@Profile("staging")` cho `MomoSandboxProviderFactory` (cùng trả về `providerId() = "momo"`). Ở góc độ khác, nếu ứng dụng chỉ kích hoạt duy nhất một nhà cung cấp tại một thời điểm, bạn có thể bỏ hẳn interface factory và dùng từng `@Configuration` (kèm `@Profile` hoặc `@ConditionalOnProperty`) để tạo trọn bộ bean đồng bộ — bản chất vẫn là tư duy Abstract Factory nhưng tận dụng Spring container làm bộ lắp ráp.

### 2.3 Contract Test bảo vệ sự nhất quán của mọi họ

Cấu trúc Abstract Factory chỉ thật sự phát huy sức mạnh khi kết hợp một **contract test** chạy qua toàn bộ factory đã đăng ký trong Spring context. Khi đồng nghiệp thêm `ZaloPayProviderFactory`, test tự động chạy cho họ mới và bắt lỗi ngay ở CI nếu thiếu dữ liệu mẫu hoặc verifier không khớp parser:

```java
@SpringBootTest
class PaymentProviderFactoryContractTest {

    @Autowired
    List<PaymentProviderFactory> factories;

    @Autowired
    Map<String, WebhookSample> samples; // mỗi họ cung cấp 1 webhook mẫu đã ký bằng khoá test

    @TestFactory
    Stream<DynamicTest> everyProviderVerifiesAndParsesItsOwnWebhook() {
        return factories.stream().map(factory -> DynamicTest.dynamicTest(
            factory.providerId(),
            () -> {
                WebhookSample sample = samples.get(factory.providerId());
                assertThat(sample).as("Thiếu mẫu webhook cho %s", factory.providerId()).isNotNull();
                assertThat(factory.createSignatureVerifier().verify(sample.body(), sample.signature()))
                    .isTrue();
                assertThat(factory.createWebhookParser().parse(sample.body()).orderId())
                    .isEqualTo(sample.expectedOrderId());
            }
        ));
    }
}
```

## 3. Mở rộng trục loại sản phẩm mà không làm gãy các họ cũ

Điểm yếu cố hữu của Abstract Factory lộ rõ khi sản phẩm yêu cầu thêm một loại năng lực mới — ví dụ `RefundClient` (hoàn tiền tự động) — nhưng trong 6 cổng thanh toán hiện tại chỉ có 3 cổng hỗ trợ API hoàn tiền, 3 cổng còn lại phải hoàn thủ công.

Nếu bạn thêm thẳng `RefundClient createRefundClient();` vào `PaymentProviderFactory`, cả 6 concrete factory đều phải sửa, và 3 factory không hỗ trợ sẽ bị ép trả về `null` hoặc ném `UnsupportedOperationException` — vi phạm Liskov Substitution và đẩy lỗi sang lúc chạy thật.

Hai cách giảm đau sạch hơn trong Java 21:

1. **Tách interface năng lực tuỳ chọn (Interface Segregation) — khuyên dùng:** chỉ giữ trong `PaymentProviderFactory` những sản phẩm *mọi* họ đều bắt buộc phải có. Năng lực chỉ một số họ có thì tách ra interface riêng và kiểm tra bằng Java 21 pattern matching `instanceof`:

```java
public interface RefundCapable {
    RefundClient createRefundClient();
}

// Chỉ concrete factory nào hỗ trợ hoàn tiền tự động mới implements thêm RefundCapable
@Component
class MomoProviderFactory implements PaymentProviderFactory, RefundCapable {
    // ... 3 method bắt buộc của PaymentProviderFactory
    @Override
    public RefundClient createRefundClient() { return refundClient; }
}

// Bên gọi xử lý rõ ràng cả hai nhánh mà không lo NullPointerException
public void refund(String providerId, Payment payment) {
    PaymentProviderFactory factory = factories.get(providerId);
    if (factory instanceof RefundCapable capable) {
        capable.createRefundClient().refund(payment);
    } else {
        refundQueue.enqueueManualRefund(payment);
    }
}
```

2. **Dùng `default` method trả `Optional<RefundClient>`:** thêm `default Optional<RefundClient> createRefundClient() { return Optional.empty(); }` vào `PaymentProviderFactory`. Cách này giúp toàn bộ factory cũ biên dịch được ngay mà không cần sửa. Tuy nhiên, có một rủi ro tinh vi cần để ý: khi đồng nghiệp thêm một nhà cung cấp mới *có* hỗ trợ hoàn tiền nhưng **quên override** `default` method, compiler sẽ không hề báo lỗi và hệ thống âm thầm đẩy giao dịch vào luồng hoàn thủ công. Hãy bổ sung test cấu hình để khóa chặt rủi ro này.

## 4. Bẫy thường gặp và over-engineering

### 4.1 Ép sản phẩm tuỳ chọn vào interface chung rồi trả `null` hoặc ném `UnsupportedOperationException`

- **Triệu chứng:** Interface `PaymentProviderFactory` phình ra 6–7 method, nhiều factory cài tạm `return null;` hoặc `throw new UnsupportedOperationException();`; khách bấm hoàn tiền gặp HTTP 500 trên production.
- **Nguyên nhân:** Nhồi các năng lực chỉ có ở vài nhà cung cấp vào hợp đồng chung của mọi họ.
- **Cách phát hiện:** Tìm chuỗi `UnsupportedOperationException` hoặc `return null` trong các class `*Factory`.
- **Cách sửa:** Tách năng lực tuỳ chọn sang interface riêng (`RefundCapable`) hoặc `default` method trả `Optional.empty()` kèm nhánh xử lý dự phòng tường minh.

### 4.2 Vòng đời sản phẩm sai: dùng chung object mutable hoặc tạo mới HTTP client mỗi request

- **Triệu chứng:** Webhook của khách A bị lẫn dữ liệu payload của khách B (khi dùng chung parser có buffer mutable); hoặc ứng dụng cạn socket/chậm bất thường dưới tải (khi `createClient()` gọi `new RestClient()` ở mỗi lần xử lý).
- **Nguyên nhân:** Nhầm lẫn giữa "tên method bắt đầu bằng `create`" với "luôn phải `new` mới" hoặc ngược lại, caching một object không thread-safe trong factory singleton.
- **Cách phát hiện:** Rà từng concrete product trong factory: kiểm tra nó có field mutable không, và có giữ connection pool/resource nặng không.
- **Cách sửa:** Sản phẩm stateless & đắt (HTTP client, verifier nạp key) khởi tạo 1 lần trong factory/Spring bean; sản phẩm có trạng thái theo request thì tạo mới ở mỗi lần gọi `create...()`.

### 4.3 Dùng Abstract Factory như "thùng chứa tạo mọi thứ" (God Factory)

- **Triệu chứng:** Một interface `AppFactory` có tới 8–10 method hoàn toàn không liên quan nhau (`createMailer()`, `createCache()`, `createOrderRepository()`, `createLogger()`).
- **Nguyên nhân:** Nhầm vai trò của Abstract Factory với DI container, gom mọi thứ cần tạo vào chung một factory.
- **Cách phát hiện:** Các sản phẩm trong cùng factory không hề có ràng buộc *"phải khớp nhau cùng họ"*.
- **Cách sửa:** Xoá God Factory và để Spring DI container trực tiếp tạo và inject từng dependency độc lập.

:::tip Dấu hiệu thực tế để biết khi nào thật sự cần Abstract Factory
Đừng tạo Abstract Factory ngay khi mới có 1 cổng thanh toán hay khi chỉ có mỗi `PaymentClient` thay đổi. Hãy áp dụng nó khi bạn có ít nhất 2–3 thành phần **bắt buộc phải khớp cùng họ** (và đã có hoặc sắp có từ 2 họ trở lên), nơi ghép lệch hai thành phần sẽ gây lỗi nghiệp vụ nghiêm trọng.
:::

## 5. Trade-off và khi nào không dùng

Bảng so sánh một lần duy nhất giữa các cách tổ chức khởi tạo sản phẩm:

| Tiêu chí | Simple Factory | Factory Method | Abstract Factory | Strategy rời từng loại (Spring DI) |
|---|---|---|---|---|
| **Tạo ra gì** | 1 sản phẩm theo tham số | 1 sản phẩm, lớp con chọn | **1 họ** nhiều sản phẩm khớp nhau | Từng sản phẩm độc lập theo key |
| **Cơ chế** | `switch` | Kế thừa | Composition (client giữ factory) | Composition (`Map<K, Strategy>`) |
| **Thêm họ / biến thể mới** | Sửa factory | Thêm lớp con | Thêm 1 concrete factory (tuân thủ OCP) | Thêm các bean Strategy riêng lẻ |
| **Thêm loại sản phẩm mới** | Không áp dụng | Không áp dụng | **Đắt** (sửa interface và mọi factory) | **Rẻ** (tạo interface mới độc lập) |
| **Bảo đảm cùng họ ở compile-time** | Không | Không | **Có** | Không (phải tự đảm bảo bằng test) |

**Khi nào KHÔNG nên dùng Abstract Factory:**
- Chỉ có **một** loại sản phẩm thay đổi theo nhà cung cấp (ví dụ chỉ khác `PaymentClient`, còn verifier và parser dùng chuẩn chung): dùng Strategy qua Spring DI hoặc Factory Method gọn hơn nhiều.
- Các sản phẩm không có ràng buộc tương thích theo họ (ghép A của bên này với B của bên kia không gây lỗi).
- **Trục loại sản phẩm** thay đổi liên tục hơn rất nhiều so với trục họ: tách mỗi loại thành một Strategy độc lập và dùng integration test kiểm tra cấu hình ghép cặp.

Cây quyết định nhanh:

```text
Nhiều object khớp cùng họ, ghép sai là lỗi? -> Abstract Factory
Loại sản phẩm đổi nhanh hơn số lượng họ?    -> Strategy rời + test
Chỉ 1 loại sản phẩm đổi theo nhà cung cấp?  -> Strategy / Factory
Đổi trọn bộ thật vs sandbox theo môi trường?-> factory + @Profile
```

## 6. Checklist khi Review PR

Khi review PR có thêm hoặc sửa Abstract Factory, kiểm tra nhanh 5 điểm sau:

- **Client có chỉ phụ thuộc vào Abstract Factory và Abstract Product không?** Nếu tầng service vẫn `import` hoặc `instanceof` concrete product (như `MomoClient`), tính cô lập của pattern đã bị phá vỡ.
- **Các sản phẩm trong factory có thật sự là một "họ" phải đi cùng nhau không?** Nếu có sản phẩm đứng rời chẳng liên quan tới các món còn lại, đề nghị tách ra khỏi factory.
- **Có concrete factory nào trả `null` hoặc ném `UnsupportedOperationException` không?** Yêu cầu tách năng lực tuỳ chọn sang interface riêng (`RefundCapable`) hoặc `default` method trả `Optional.empty()`.
- **Factory singleton có vô tình `new` lại HTTP client mỗi request, hoặc cache nhầm object mutable không?** Kiểm tra vòng đời của từng concrete product.
- **Đã có contract test cho mọi concrete factory mới thêm chưa?** Đảm bảo mỗi nhà cung cấp mới đều qua bộ test kiểm chứng tính khớp nhau giữa verifier và parser.

## 7. Góc phỏng vấn

Abstract Factory hầu như luôn xuất hiện trong phỏng vấn Middle/Senior qua cặp so sánh với Factory Method và câu hỏi xử lý điểm yếu mở rộng của nó.

:::interview "Abstract Factory khác Factory Method thế nào? Cho ví dụ thực tế."
Trả lời rõ ràng theo 3 trục **phạm vi – cơ chế – ví dụ thật**:

1. **Factory Method:** tạo **một** loại sản phẩm; dựa trên **kế thừa** — lớp cha giữ luồng chung và gọi `createX()`, lớp con override để quyết định class cụ thể.
2. **Abstract Factory:** là interface có **nhiều** method tạo ra **một họ sản phẩm liên quan** phải đi cùng nhau; dựa trên **composition** — client nhận một factory qua DI rồi lấy toàn bộ thành phần từ đó. Bên trong, mỗi method của Abstract Factory thường là một Factory Method.
3. **Ví dụ thực tế:** Trong hệ thống thanh toán, `PaymentProviderFactory` tạo bộ ba `PaymentClient`, `SignatureVerifier` và `WebhookParser`. `MomoProviderFactory` và `VnpayProviderFactory` cài đặt trọn bộ nên tầng xử lý webhook không bao giờ ghép nhầm verifier của VNPay với webhook của Momo.

**Follow-up hay gặp:**
- *"Spring container (`BeanFactory` / `ApplicationContext`) có phải là một Abstract Factory không?"* → Về ý tưởng tạo object qua abstraction thì có nét tương đồng (và hay được ví như một factory tổng quát), nhưng **không hoàn toàn là Abstract Factory đúng nghĩa GoF**: Spring container quản lý và inject mọi loại bean độc lập theo kiểu/tên, chứ tự bản thân nó không cưỡng chế ràng buộc một *product family* trừ khi bạn chủ động nhóm chúng bằng interface Abstract Factory hoặc bộ `@Configuration` theo `@Profile`.
- *"Khi nào một Simple Factory là đủ mà không cần tới Factory Method hay Abstract Factory?"* → Khi bạn chỉ tạo 1 loại sản phẩm, số lượng biến thể ít (2–3 loại), rất ít thay đổi và không cần phân tách quyền mở rộng ra nhiều module.

**Bị trừ điểm:** chỉ định nghĩa mơ hồ là *"factory của factory"* mà không nêu được khái niệm **họ sản phẩm nhất quán**, hoặc áp dụng Abstract Factory khi chỉ có một loại sản phẩm.
:::

:::interview "Thêm một loại sản phẩm mới vào Abstract Factory phải sửa những gì? Giảm đau thế nào?"
Đi thẳng vào trade-off hai trục và giải pháp thực chiến:

1. **Cái giá cố hữu:** Abstract Factory rẻ ở trục *thêm họ* (thêm 1 concrete factory, không chạm code cũ) nhưng đắt ở trục *thêm loại sản phẩm* — phải thêm method mới vào interface factory và cập nhật **mọi** concrete factory hiện có.
2. **Cách giảm đau:**
   - Chỉ đặt vào Abstract Factory những sản phẩm **mọi họ đều có**.
   - Với năng lực tuỳ chọn (như hoàn tiền tự động), tách thành **interface riêng** (`RefundCapable`) và kiểm tra bằng `instanceof` ở bên gọi để có nhánh xử lý dự phòng.
   - Hoặc dùng **`default` method** trả về `Optional.empty()` để các factory cũ không bị vỡ biên dịch.
   - Nếu trục loại sản phẩm biến đổi thường xuyên hơn trục họ, thừa nhận Abstract Factory không phù hợp và tách từng loại thành Strategy độc lập kết hợp integration test.

**Follow-up hay gặp:**
- *"`default` method trong interface factory có rủi ro gì khi nhiều factory cùng dựa vào nó?"* → Rủi ro **quên cài đặt ngầm (silent fallback)**: khi thêm một concrete factory mới đáng lẽ phải hỗ trợ tính năng đó nhưng dev quên override, compiler không hề báo lỗi và code chạy âm thầm rơi vào nhánh mặc định. Cần bổ sung contract test hoặc cấu hình kiểm chứng để phát hiện sớm.

**Bị trừ điểm:** trả lời sẽ cài tạm `return null` hoặc ném `UnsupportedOperationException` ở các factory không hỗ trợ.
:::

## Key takeaways

- Abstract Factory tạo trọn một họ object liên quan; client chọn họ một lần duy nhất để loại bỏ hoàn toàn lỗi ghép nhầm thành phần giữa các nhà cung cấp.
- Mỗi method của Abstract Factory thường là một Factory Method; điểm khác là phạm vi (cả họ thay vì 1 sản phẩm) và cơ chế (composition thay vì kế thừa).
- Abstract Factory rẻ khi thêm họ mới nhưng đắt khi thêm loại sản phẩm mới; chỉ chọn khi tập loại sản phẩm tương đối ổn định.
- Tách năng lực tuỳ chọn thành interface riêng (hoặc default method trả Optional.empty()), không trả null hay ném UnsupportedOperationException.
- Trong Spring Boot 3, tái sử dụng HTTP client/bean stateless bên trong factory, dùng @Profile để đổi trọn bộ theo môi trường và viết contract test bảo vệ mọi họ.
