---
id: art-abstract-factory-pattern
slug: abstract-factory-pattern
title: "Abstract Factory: tạo cả một họ object luôn khớp nhau"
summary: "Abstract Factory bảo đảm các object đi cùng nhau được tạo từ cùng một họ: khác Factory Method thế nào, ví dụ bộ thành phần cổng thanh toán, factory theo môi trường, cái giá khi thêm loại sản phẩm và cách giảm đau."
topic: design-pattern
subtopic: "Creational"
level: intermediate
readTimeMin: 15
tags: [abstract-factory, creational, product-family, factory-method, spring]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-14, q-design-pattern-39]
relatedArticles: [factory-method-pattern, builder-pattern, prototype-pattern, adapter-pattern, bridge-pattern]
---

Một số object chỉ có nghĩa khi đi **cùng bộ**: client gọi API của Momo phải đi với bộ kiểm tra chữ ký của Momo và bộ đọc webhook của Momo. Tạo từng cái riêng lẻ theo cấu hình thì sớm muộn sẽ có người ghép nhầm, và lỗi chỉ lộ ra khi tiền đã không về. Abstract Factory là pattern biến "bộ" đó thành một đơn vị: chọn một factory là nhận trọn một họ object nhất quán. Phỏng vấn Middle hay hỏi nó trong cặp so sánh với Factory Method.

## 1. Tổng quan: Abstract Factory là gì và tại sao cần

Mục này trả lời: tạo rời từng object của một bộ gây ra vấn đề gì, và Abstract Factory giải quyết ra sao.

### 1.1 Vấn đề cần giải quyết

Mỗi cổng thanh toán của **ShopNow** cần ba thành phần: client gọi API, bộ kiểm tra chữ ký webhook, bộ đọc nội dung webhook. Chúng được khai báo thành ba nhóm bean riêng, chọn theo ba khoá cấu hình. Một lần cấu hình sai khiến webhook của Momo được kiểm tra bằng thuật toán chữ ký của VNPay: mọi webhook hợp lệ bị từ chối, 2.000 đơn kẹt ở trạng thái "chờ thanh toán" dù khách đã trả tiền. Không test nào bắt được, vì mỗi thành phần riêng lẻ đều đúng; chỉ **tổ hợp** là sai.

### 1.2 Abstract Factory là gì

**Abstract Factory** là pattern cung cấp một interface gồm **nhiều method tạo**, mỗi method một loại sản phẩm, sao cho mỗi cài đặt của interface (**concrete factory**) tạo ra một **họ sản phẩm** dùng được cùng nhau. Client chỉ giữ một factory và lấy mọi thành phần từ đó.

Hình dung cửa hàng nội thất bán theo bộ: chọn "bộ Bắc Âu" thì bàn, ghế, tủ đều cùng phong cách; không có cách nào mua ghế cổ điển trong bộ Bắc Âu. Phép so sánh dừng ở chỗ: trong code, "bộ" là một interface, và compiler bảo đảm mỗi bộ có đủ các món.

```text
 <<interface>> PaymentProviderFactory
   createClient()   createSignatureVerifier()   createWebhookParser()
        ^                         ^
 MomoProviderFactory        VnpayProviderFactory
 (MomoClient, MomoHmac...,   (VnpayClient, VnpayChecksum...,
  MomoWebhookParser)          VnpayWebhookParser)
```

### 1.3 Dùng để làm gì

- Bộ thành phần theo nhà cung cấp: thanh toán, vận chuyển, hoá đơn điện tử.
- Bộ thành phần theo môi trường: thật và giả lập (sandbox) phải đổi **cùng lúc**.
- Bộ thành phần theo thị trường: thuế, định dạng địa chỉ, mẫu hoá đơn của từng nước.
- Trong JDK: `DocumentBuilderFactory` và `XPathFactory` của JAXP chọn một bộ cài đặt XML.

### 1.4 Vì sao chọn Abstract Factory (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tạo rời từng thành phần theo cấu hình | Linh hoạt từng món | Ghép nhầm, lỗi chỉ lộ lúc chạy | Thành phần độc lập thật sự |
| Factory Method cho từng thành phần | Mỗi món có điểm mở rộng | Không bảo đảm các món cùng họ | Một loại sản phẩm |
| **Abstract Factory** | Cả họ luôn khớp; thêm nhà cung cấp là thêm một factory | Thêm **loại** sản phẩm phải sửa mọi factory | Các object phải đi cùng bộ |

**Khi nào không nên dùng:**

- Họ chỉ có một loại sản phẩm: đó là Factory Method hoặc Strategy.
- Các thành phần không thật sự phụ thuộc nhau: ép vào một factory chỉ làm interface phình to.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Factory Method](factory-method-pattern).

- **Mục 2**: thuật ngữ (product family, concrete factory...).
- **Mục 3**: lỗi ghép nhầm khi không có Abstract Factory, và luồng xử lý webhook khi có (sơ đồ động).
- **Mục 4**: cài factory cho cổng thanh toán; factory theo môi trường trong Spring.
- **Mục 5–6**: cái giá khi thêm loại sản phẩm, cách giảm đau, so sánh các loại factory.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Product family** | Nhóm object được thiết kế để dùng cùng nhau | Client, verifier, parser của Momo |
| **Abstract product** | Interface của một loại sản phẩm | `SignatureVerifier` |
| **Concrete product** | Cài đặt của một loại trong một họ | `MomoHmacVerifier` |
| **Abstract factory** | Interface nhiều method tạo, mỗi method một loại | `PaymentProviderFactory` |
| **Concrete factory** | Cài đặt tạo trọn một họ | `MomoProviderFactory` |

**Mô hình tư duy:** Abstract Factory có **hai trục**: trục họ (Momo, VNPay, Stripe...) và trục loại sản phẩm (client, verifier, parser). Thêm trên trục họ thì dễ (một class mới); thêm trên trục loại thì đắt (sửa mọi class). Chọn pattern này khi trục họ thay đổi nhiều hơn trục loại.

## 3. Cơ chế hoạt động

### 3.1 Khi không có Abstract Factory: ghép nhầm

Mỗi thành phần được chọn độc lập, nên tổ hợp sai không bị chặn ở đâu cả:

```flow
title: Chọn rời từng thành phần: webhook Momo bị kiểm tra bằng thuật toán VNPay
actors: API Momo, WebhookController, Verifier (chọn theo cấu hình), Parser (chọn theo cấu hình)
API Momo -> WebhookController: POST /webhook/momo + chữ ký HMAC-SHA256 | Momo báo khách đã thanh toán.
WebhookController -> Verifier (chọn theo cấu hình): verify(body, sig) | Khoá cấu hình verifier bị đặt nhầm thành "vnpay".
Verifier (chọn theo cấu hình) --> WebhookController: sai chữ ký | Thuật toán của VNPay không khớp chữ ký của Momo.
WebhookController -x API Momo: 401 | Webhook hợp lệ bị từ chối.
note Parser (chọn theo cấu hình): không bao giờ được gọi
note: Đơn kẹt ở "chờ thanh toán" dù khách đã trả tiền
```

### 3.2 Khi có Abstract Factory: mọi thành phần từ cùng một họ

```flow
title: Xử lý webhook: mọi thành phần lấy từ cùng một factory
actors: WebhookHandler, MomoProviderFactory, MomoHmacVerifier, MomoWebhookParser
WebhookHandler -> WebhookHandler: chọn factory theo providerId = "momo" | Chỉ một lựa chọn duy nhất: họ nào.
WebhookHandler -> MomoProviderFactory: createSignatureVerifier()
MomoProviderFactory --> WebhookHandler: MomoHmacVerifier
WebhookHandler -> MomoHmacVerifier: verify(body, signature) | Chữ ký được kiểm tra bằng đúng thuật toán của Momo.
MomoHmacVerifier --> WebhookHandler: hợp lệ
WebhookHandler -> MomoProviderFactory: createWebhookParser()
MomoProviderFactory --> WebhookHandler: MomoWebhookParser | Parser cùng họ với verifier: không có chỗ nào để ghép nhầm.
WebhookHandler -> MomoWebhookParser: parse(body)
MomoWebhookParser --> WebhookHandler: PaymentEvent
```

Quan hệ với Factory Method: mỗi method của Abstract Factory thường chính là một Factory Method. Khác biệt là phạm vi (một họ thay vì một sản phẩm) và cách dùng (client **giữ** factory qua composition, thay vì kế thừa lớp cha).

### 3.3 Cấu trúc và cái giá khi thêm sản phẩm mới

```text
 <<interface>> PaymentProviderFactory          <<interface>>   <<interface>>      <<interface>>
 + createClient()                              PaymentClient   SignatureVerifier  WebhookParser
 + createSignatureVerifier()                        ^                ^                 ^
 + createWebhookParser()                            |                |                 |
        ^                ^                   MomoClient       MomoHmacVerifier   MomoWebhookParser
        |                |                   VnpayClient      VnpaySha512Verif.  VnpayWebhookParser
 MomoProviderFactory  VnpayProviderFactory
```

Pattern có hai trục mở rộng, và chúng **không đối xứng**:

| Thay đổi | Phải sửa gì | Dễ hay khó |
|---|---|---|
| Thêm **họ** mới (cổng ZaloPay) | Thêm một factory và ba class sản phẩm | Dễ: không sửa code cũ |
| Thêm **loại sản phẩm** mới (`RefundClient`) | Thêm method vào interface factory, sửa **mọi** factory hiện có | Khó: chạm mọi họ |

Đây là trade-off cốt lõi: Abstract Factory tối ưu cho trường hợp tập loại sản phẩm **ổn định** và tập họ **tăng dần**. Nếu loại sản phẩm thay đổi thường xuyên, một method `default` trong interface (ví dụ `default RefundClient createRefundClient() { throw new UnsupportedOperationException(); }`) giảm bớt việc sửa, đổi lại lỗi "họ này chưa hỗ trợ hoàn tiền" chuyển từ lúc biên dịch sang lúc chạy.

### 3.4 Factory giữ instance hay tạo mới

Tên `create...` gợi ý tạo object mới mỗi lần, nhưng không bắt buộc. Lựa chọn phụ thuộc bản chất sản phẩm:

1. **Sản phẩm không trạng thái, tạo rẻ** (parser): tạo mới mỗi lần hay dùng chung đều được.
2. **Sản phẩm đắt khi tạo, an toàn khi dùng chung** (client HTTP giữ connection pool, verifier đã nạp khoá): factory tạo **một lần** và trả lại cùng instance. Tạo một client HTTP mới cho mỗi webhook làm mỗi request mở kết nối mới và rò tài nguyên.
3. **Sản phẩm có trạng thái theo từng lần dùng**: phải tạo mới.

Với Spring, cách gọn nhất cho trường hợp 2 là để các sản phẩm cũng là bean và factory chỉ trả lại chúng. Khi đó Abstract Factory đóng vai **nhóm** các bean cùng họ lại sau một khoá (`providerId`), thay vì thật sự "tạo" chúng.

Trong JDK, `javax.xml.parsers.DocumentBuilderFactory` và `TransformerFactory` là các Abstract Factory: `newInstance()` chọn một họ cài đặt XML (theo cấu hình hệ thống), rồi factory đó tạo các object cùng họ.

## 4. Sử dụng trong thực tế

### 4.1 Factory cho bộ thành phần cổng thanh toán

Để ý cả ba thành phần lấy cấu hình từ cùng một nguồn `MomoProperties`.

```java
public interface PaymentProviderFactory {
    String providerId();
    PaymentClient createClient();
    SignatureVerifier createSignatureVerifier();
    WebhookParser createWebhookParser();
}

@Component
class MomoProviderFactory implements PaymentProviderFactory {
    private final MomoProperties props;
    MomoProviderFactory(MomoProperties props) { this.props = props; }

    public String providerId() { return "momo"; }
    public PaymentClient createClient() { return new MomoClient(props.endpoint(), props.accessKey()); }
    public SignatureVerifier createSignatureVerifier() { return new MomoHmacVerifier(props.secretKey()); }
    public WebhookParser createWebhookParser() { return new MomoWebhookParser(); }
}
```

Nơi xử lý webhook chọn **họ** một lần, rồi lấy mọi thứ từ họ đó:

```java
@Service
public class WebhookHandler {
    private final Map<String, PaymentProviderFactory> factories;

    public WebhookHandler(List<PaymentProviderFactory> all) {
        this.factories = all.stream()
            .collect(Collectors.toUnmodifiableMap(PaymentProviderFactory::providerId, f -> f));
    }

    public PaymentEvent handle(String providerId, String body, String signature) {
        PaymentProviderFactory factory = factories.get(providerId);
        if (factory == null) throw new UnknownProviderException(providerId);
        if (!factory.createSignatureVerifier().verify(body, signature)) {
            throw new InvalidSignatureException(providerId);
        }
        return factory.createWebhookParser().parse(body);
    }
}
```

Nếu tạo thành phần tốn kém, factory có thể tạo một lần trong constructor và trả lại cùng instance; client không cần biết.

### 4.2 Factory theo môi trường

Môi trường staging cần **cả bộ** giả lập: client gọi sandbox, verifier dùng khoá sandbox, parser đọc định dạng sandbox. Với Spring, mỗi bộ là một concrete factory bật theo profile:

```java
@Component
@Profile("!staging")
class MomoProviderFactory implements PaymentProviderFactory { /* như trên */ }

@Component
@Profile("staging")
class MomoSandboxProviderFactory implements PaymentProviderFactory {
    public String providerId() { return "momo"; }
    public PaymentClient createClient() { return new MomoClient(SANDBOX_URL, sandboxKey); }
    public SignatureVerifier createSignatureVerifier() { return new MomoHmacVerifier(sandboxSecret); }
    public WebhookParser createWebhookParser() { return new MomoWebhookParser(); }
}
```

Không có cấu hình nào cho phép "client thật + verifier sandbox": một profile chọn trọn một họ.

### 4.3 Kiểm tra mỗi họ đầy đủ và nhất quán

Lợi ích của Abstract Factory chỉ có khi mọi factory đều đúng. Một test tham số hoá chạy cùng bộ kiểm tra cho **mọi** họ đã đăng ký, bằng dữ liệu mẫu do chính từng họ cung cấp:

```java
@SpringBootTest
class PaymentProviderFactoryContractTest {

    @Autowired List<PaymentProviderFactory> factories;
    @Autowired Map<String, WebhookSample> samples;         // mỗi họ một webhook mẫu đã ký bằng khoá test

    @TestFactory
    Stream<DynamicTest> everyProviderVerifiesAndParsesItsOwnWebhook() {
        return factories.stream().map(f -> DynamicTest.dynamicTest(f.providerId(), () -> {
            WebhookSample s = samples.get(f.providerId());
            assertThat(s).as("thiếu webhook mẫu cho %s", f.providerId()).isNotNull();
            assertThat(f.createSignatureVerifier().verify(s.body(), s.signature())).isTrue();
            assertThat(f.createWebhookParser().parse(s.body()).orderId()).isEqualTo(s.expectedOrderId());
        }));
    }

    @Test
    void providerIdsAreUnique() {
        assertThat(factories).extracting(PaymentProviderFactory::providerId).doesNotHaveDuplicates();
    }
}
```

Khi thêm ZaloPay, test tự chạy cho họ mới và hỏng ngay nếu quên cung cấp webhook mẫu hay nếu parser và verifier không khớp nhau. Đây là kiểu **contract test**: một bộ kiểm tra chung mà mọi cài đặt phải qua.

### 4.4 Khi Abstract Factory là thừa

Không phải mọi "nhiều cài đặt" đều cần Abstract Factory. Hai dấu hiệu nên dùng cách đơn giản hơn:

1. **Chỉ có một loại sản phẩm thay đổi theo họ** (chỉ có client khác nhau, verifier và parser dùng chung): đó là Strategy hoặc Factory Method, không cần cả một họ.
2. **Các sản phẩm không có ràng buộc "phải đi cùng nhau"**: nếu ghép client Momo với parser VNPay không gây lỗi gì về nghiệp vụ, thì không có gì để Abstract Factory bảo vệ.

Ngược lại, dấu hiệu nên dùng: đã từng có sự cố vì ghép nhầm hai thành phần khác họ (mục 3.1), hoặc thêm một nhà cung cấp mới đòi hỏi viết cùng lúc ba bốn class phải khớp nhau. Khi đó factory biến quy tắc "phải khớp nhau" từ một dòng trong tài liệu thành cấu trúc mà code không thể vi phạm.

## 5. Bẫy thường gặp và sự cố

### 5.1 Thêm loại sản phẩm phải sửa mọi factory

- **Triệu chứng:** thêm "bộ xử lý hoàn tiền" buộc sửa interface và sáu factory; vài factory trả `null` hoặc ném `UnsupportedOperationException` vì nhà cung cấp không hỗ trợ hoàn tiền tự động.
- **Nguyên nhân:** giới hạn cố hữu của pattern (trục loại sản phẩm đắt), cộng với việc các họ không thật sự đồng nhất.
- **Cách phát hiện:** đếm số method của factory trả về "không hỗ trợ".
- **Cách sửa:** giữ trong Abstract Factory những sản phẩm **mọi** họ đều có. Khả năng tuỳ chọn tách thành interface riêng, kiểm tra bằng kiểu.

```java
public interface RefundCapable { RefundClient createRefundClient(); }

// Nơi dùng:
if (factory instanceof RefundCapable r) {
    r.createRefundClient().refund(payment);
} else {
    refundQueue.enqueueManualRefund(payment);         // nhà cung cấp không hỗ trợ: xử lý tay
}
```

Một lựa chọn khác là `default` method trả về `Optional.empty()` trong interface factory, để factory cũ không phải sửa.

### 5.2 Factory giữ trạng thái theo request

- **Triệu chứng:** parser webhook trả nhầm dữ liệu của request khác.
- **Nguyên nhân:** factory là bean singleton trả về **cùng một** parser có trạng thái (bộ đệm) cho mọi request.
- **Cách sửa:** sản phẩm dùng chung phải không trạng thái; sản phẩm có trạng thái thì tạo mới mỗi lần gọi.

### 5.3 Abstract Factory cho thứ không phải một họ

- **Triệu chứng:** interface factory có tám method không liên quan nhau (`createMailer`, `createCache`, `createLogger`...).
- **Nguyên nhân:** dùng Abstract Factory như một "nơi tạo mọi thứ".
- **Cách sửa:** đó là việc của DI container; Abstract Factory chỉ dành cho các object phải khớp nhau.

:::tip Kiểm tra họ bằng một test duy nhất
Viết một test chạy qua mọi concrete factory: tạo client, ký thử một payload bằng khoá của họ đó, kiểm tra bằng verifier của cùng họ, và parse bằng parser của cùng họ. Test này bắt được ngay một họ "lệch" khi ai đó thêm nhà cung cấp mới.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Simple factory | Factory Method | Abstract Factory |
|---|---|---|---|
| Tạo | Một sản phẩm, chọn theo tham số | Một sản phẩm, lớp con quyết định | Một họ sản phẩm |
| Cơ chế | `switch` | Kế thừa | Composition: client giữ factory |
| Thêm biến thể (họ) | Sửa factory | Thêm lớp con | Thêm concrete factory |
| Thêm loại sản phẩm | — | — | Sửa interface và mọi factory |
| Bảo đảm khớp nhau | Không | Không | **Có** |

```text
Nhiều object phải đi cùng bộ, ghép sai là lỗi?   -> Abstract Factory
Hay thêm loại sản phẩm hơn là thêm họ?           -> cân nhắc lại; mỗi loại một Strategy riêng
Chỉ một loại sản phẩm?                           -> Factory Method / Strategy qua DI
Đổi cả bộ theo môi trường?                       -> concrete factory theo @Profile
```

## 7. Góc phỏng vấn

:::interview "Abstract Factory khác Factory Method thế nào? Cho ví dụ thực tế."
Factory Method: một method tạo một sản phẩm, lớp con quyết định class, dựa trên kế thừa. Abstract Factory: một interface nhiều method tạo một họ sản phẩm liên quan, client giữ factory (composition) và nhận được bộ object luôn khớp nhau; mỗi method bên trong thường là một Factory Method. Ví dụ: mỗi cổng thanh toán một factory tạo client, bộ kiểm tra chữ ký và parser webhook, nên không thể ghép verifier của Momo với parser của VNPay. Bị trừ điểm: chỉ nói "factory của factory".
:::

:::interview "Thêm một loại sản phẩm mới vào Abstract Factory phải sửa những gì? Giảm đau thế nào?"
Phải thêm method vào interface và cài đặt ở mọi concrete factory; đây là giới hạn cố hữu (trục loại sản phẩm đắt, trục họ rẻ). Giảm đau: chỉ giữ trong factory những sản phẩm mọi họ đều có; khả năng tuỳ chọn tách thành interface riêng (`RefundCapable`) kiểm tra bằng `instanceof`, hoặc `default` method trả `Optional.empty()`. Nếu loại sản phẩm thay đổi thường xuyên hơn họ, Abstract Factory có thể là lựa chọn sai.
:::

## Key takeaways

- Abstract Factory tạo cả một họ object; client chọn họ một lần và mọi thành phần luôn khớp nhau.
- Mỗi method của Abstract Factory thường là một Factory Method; khác biệt là phạm vi và việc dùng composition.
- Thêm họ mới rẻ (một class), thêm loại sản phẩm đắt (sửa mọi factory).
- Khả năng chỉ một số họ có thì tách thành interface tuỳ chọn, đừng trả null hay ném UnsupportedOperationException.
- Đổi cả bộ theo môi trường bằng một concrete factory cho mỗi profile.
