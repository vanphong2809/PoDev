---
id: art-creational-patterns-in-depth
slug: creational-patterns-in-depth
title: "Creational pattern chuyên sâu: Abstract Factory, Prototype và Singleton trong Spring"
summary: "Abstract Factory cho họ object phải khớp nhau, Prototype với shallow/deep copy và vì sao tránh Cloneable, các cách phá Singleton, và vì sao dependency injection thay được Singleton lẫn Service Locator."
topic: design-pattern
subtopic: "Creational"
level: intermediate
readTimeMin: 17
tags: [creational, abstract-factory, prototype, clone, singleton, dependency-injection, service-locator]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-14, q-design-pattern-15, q-design-pattern-16]
relatedArticles: [creational-patterns-basics, design-patterns-in-spring, refactoring-to-patterns]
---

Singleton, Factory Method và Builder đủ cho phần lớn việc tạo object, nhưng ba tình huống sau nằm ngoài tầm của chúng: một **bộ** object phải đi cùng nhau, một object cần được **nhân bản** an toàn, và một Singleton tưởng là duy nhất nhưng thực tế có hai bản. Phỏng vấn Middle hay hỏi "Abstract Factory khác Factory Method thế nào", "shallow copy khác deep copy ra sao" và "bean singleton của Spring có phải Singleton GoF không"; cả ba câu đều kiểm tra bạn hiểu cơ chế, không chỉ thuộc định nghĩa.

## 1. Tổng quan: nhóm creational nâng cao là gì và tại sao cần

Mục này trả lời: những vấn đề tạo object nào mà các pattern cơ bản chưa giải quyết, và mỗi kỹ thuật trong bài xử lý vấn đề nào.

### 1.1 Vấn đề cần giải quyết

Ba sự cố ở **ShopNow**:

- **Ghép nhầm thành phần của hai nhà cung cấp.** Mỗi cổng thanh toán cần ba thứ: client gọi API, bộ kiểm tra chữ ký webhook, bộ phân tích nội dung webhook. Một lần cấu hình sai khiến webhook của Momo được kiểm tra bằng thuật toán chữ ký của VNPay; mọi webhook hợp lệ bị từ chối, 2.000 đơn kẹt ở trạng thái "chờ thanh toán".
- **Bản sao dùng chung dữ liệu với bản gốc.** Tính năng "đặt lại đơn cũ" sao chép đơn hàng mẫu rồi cho khách sửa. Bản sao và bản gốc dùng chung một danh sách sản phẩm, nên khách xoá một món trong đơn mới thì đơn cũ trong lịch sử cũng mất món đó.
- **Singleton có hai bản.** Bộ đếm hạn mức gọi API đối tác là Singleton tự viết. Sau khi chuyển một module sang plugin nạp bằng class loader riêng, có hai bộ đếm tồn tại song song và ShopNow gọi vượt hạn mức, bị đối tác khoá API một giờ.

### 1.2 Các kỹ thuật trong bài là gì

- **Abstract Factory**: một interface gồm nhiều method tạo ra một **họ object liên quan**; mỗi cài đặt của factory tạo trọn một họ nhất quán.
- **Prototype**: tạo object mới bằng cách **sao chép** một object mẫu thay vì dựng lại từ đầu.
- **Singleton nhìn kỹ hơn**: những cách một Singleton bị nhân đôi, và cách container DI giải quyết cùng nhu cầu mà không cần Singleton tự viết.

Hình dung một cửa hàng nội thất bán theo bộ: mua "bộ Bắc Âu" thì bàn, ghế, tủ đều cùng phong cách, không thể lẫn một chiếc ghế cổ điển (Abstract Factory). Photocopy một hợp đồng mẫu rồi điền tên khách nhanh hơn soạn lại từ đầu (Prototype); nhưng nếu bản photo chỉ ghi "xem phụ lục ở bản gốc", sửa phụ lục sẽ ảnh hưởng mọi bản (shallow copy). Phép so sánh dừng ở chỗ: trong code, việc "chép sâu tới đâu" là quyết định thiết kế cho từng field.

### 1.3 Dùng để làm gì

- **Abstract Factory**: bộ thành phần theo nhà cung cấp (thanh toán, vận chuyển), theo môi trường (thật và giả lập), theo thị trường (thuế, hoá đơn, định dạng địa chỉ của từng nước). Trong JDK: `DocumentBuilderFactory` của JAXP.
- **Prototype**: đặt lại đơn cũ, nhân bản chiến dịch khuyến mãi, tạo dữ liệu test từ một mẫu chuẩn.
- **Hiểu Singleton trong container**: thiết kế bean không trạng thái, biết khi nào có nhiều hơn một instance, tránh Service Locator.

### 1.4 Vì sao chọn (và khi nào không)

| Nhu cầu | Cách đơn giản | Vấn đề | Kỹ thuật |
|---|---|---|---|
| Nhiều object phải cùng "họ" | Tạo rời từng cái theo cấu hình | Ghép nhầm, lỗi chỉ lộ lúc chạy | Abstract Factory |
| Nhân bản object | `clone()` hoặc gán lại tham chiếu | Dùng chung dữ liệu mutable | Copy constructor, object bất biến |
| Một instance dùng chung | Singleton tự viết | Trạng thái toàn cục, khó test, có thể nhân đôi | Bean singleton + DI |

**Khi nào không nên dùng:**

- Họ chỉ có **một** loại sản phẩm: đó là Factory Method hoặc Strategy, không cần Abstract Factory.
- Object bất biến: không cần sao chép, cứ chia sẻ tham chiếu.
- Đừng cố "chống reflection" cho Singleton trong ứng dụng Spring; hãy bỏ Singleton tự viết.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Creational pattern cơ bản](creational-patterns-basics); về container: [Spring IoC và DI](spring-ioc-di).

- **Mục 2**: thuật ngữ (product family, shallow/deep copy, Service Locator...).
- **Mục 3**: cơ chế của Abstract Factory, sao chép object, và các cách Singleton bị phá.
- **Mục 4**: sửa ba sự cố của ShopNow.
- **Mục 5–6**: bẫy và cách chọn.
- **Mục 7**: trả lời phỏng vấn.

Đọc xong, bạn phân biệt được Abstract Factory với Factory Method, sao chép object đúng cách, và giải thích được bean singleton khác Singleton GoF.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Product family** | Nhóm object được thiết kế để dùng cùng nhau | Client, verifier, parser của cùng một cổng |
| **Abstract Factory** | Interface có nhiều method tạo, mỗi method một loại sản phẩm | `PaymentProviderFactory` |
| **Concrete factory** | Cài đặt tạo trọn một họ | `MomoProviderFactory` |
| **Prototype** | Object mẫu được sao chép để tạo object mới | Đơn hàng cũ khi "đặt lại" |
| **Shallow copy** | Chép giá trị field; field tham chiếu vẫn trỏ chung object | Hai đơn chung một `List<OrderItem>` |
| **Deep copy** | Chép cả các object bên trong | Mỗi đơn một danh sách riêng |
| **Copy constructor** | Constructor nhận một object cùng kiểu và sao chép nó | `new OrderDraft(other)` |
| **Class loader** | Thành phần của JVM nạp class; cùng một class nạp bởi hai class loader là hai class khác nhau | Plugin có class loader riêng |
| **Service Locator** | Object trung tâm để code tự đi lấy phụ thuộc | `context.getBean(X.class)` |
| **Dependency injection (DI)** | Phụ thuộc được đưa vào từ ngoài, thường qua constructor | Spring inject `PaymentGateway` |

**Mô hình tư duy:** Factory Method trả lời "tạo **một** thứ, ai quyết định loại nào"; Abstract Factory trả lời "tạo **một bộ** sao cho khớp nhau". Prototype trả lời "tạo từ **cái đã có**". DI trả lời "ai chịu trách nhiệm **nối** các object với nhau".

## 3. Cơ chế hoạt động

Mục này đi qua cấu trúc của Abstract Factory, cách Java sao chép object, và những đường làm Singleton mất tính duy nhất.

### 3.1 Abstract Factory

```text
 <<interface>> PaymentProviderFactory
   createClient(): PaymentClient
   createSignatureVerifier(): SignatureVerifier
   createWebhookParser(): WebhookParser
        ^                         ^
 MomoProviderFactory        VnpayProviderFactory
   MomoClient                 VnpayClient
   MomoHmacVerifier           VnpayChecksumVerifier
   MomoWebhookParser          VnpayWebhookParser

 WebhookHandler ---> nhận MỘT factory ---> mọi thành phần cùng họ
```

1. Client (`WebhookHandler`) nhận một factory theo nhà cung cấp.
2. Client lấy mọi thành phần từ **cùng factory đó**, nên không thể ghép verifier của Momo với parser của VNPay.
3. Thêm nhà cung cấp mới: viết một concrete factory; client không đổi.
4. Thêm một **loại sản phẩm** mới (bộ xử lý hoàn tiền): phải sửa interface và mọi factory. Đây là cái giá cố hữu của pattern.

Quan hệ với Factory Method: mỗi method của Abstract Factory thường chính là một Factory Method. Khác biệt là phạm vi: một sản phẩm so với một họ sản phẩm, và Abstract Factory được dùng qua composition (client giữ factory) thay vì kế thừa.

### 3.2 Sao chép object: shallow, deep và vấn đề của `clone()`

```text
 Shallow copy                       Deep copy
 order1 ──> items ──┐               order1 ──> items1 [A, B]
 order2 ──> items ──┴─> [A, B]      order2 ──> items2 [A, B]
 sửa qua order2: order1 đổi theo    hai danh sách độc lập
```

Java có sẵn `Object.clone()` và interface `Cloneable`, nhưng thiết kế này có nhiều vấn đề (sách *Effective Java* dành hẳn một mục để khuyên tránh):

1. `Cloneable` là marker interface **không có method**; `clone()` nằm ở `Object` và là `protected`.
2. `Object.clone()` chép từng field theo kiểu **shallow** và tạo object **không qua constructor**, nên mọi kiểm tra trong constructor bị bỏ qua.
3. Muốn deep copy phải gán lại field, điều này xung đột với field `final`.
4. Trả về `Object`, phải ép kiểu; ném checked exception `CloneNotSupportedException`.

Cách thay thế trong Java hiện đại:

- **Copy constructor** hoặc **static copy factory** (`OrderDraft.copyOf(other)`): tường minh, đi qua constructor, tự quyết định field nào chép sâu.
- **Object bất biến**: `record`, `List.copyOf()`. Object bất biến không cần sao chép; "bản sao có chỉnh sửa" là tạo object mới với vài field khác.
- **`toBuilder()`**: tạo builder chứa sẵn giá trị của object gốc, sửa vài trường rồi `build()`.

Quy tắc chép sâu: field kiểu bất biến (`String`, `Long`, `record` bất biến) chia sẻ được; field mutable (collection, object có setter) phải chép.

### 3.3 Singleton bị nhân đôi thế nào

Singleton GoF hứa "một instance", nhưng thực tế là "một instance **cho mỗi class loader nạp class đó**", và còn vài cửa sau:

| Cách phá | Cơ chế | Cách chặn |
|---|---|---|
| Reflection | `setAccessible(true)` rồi gọi constructor `private` | `enum`; hoặc constructor ném lỗi nếu đã có instance |
| Serialization | Deserialize tạo object mới | `enum`; hoặc cài `readResolve()` trả về instance sẵn có |
| Nhiều class loader | Mỗi class loader nạp một bản của class, mỗi bản có `static` riêng | Đặt class ở class loader cha dùng chung; hoặc không dùng static |
| Nhiều process | Mỗi JVM (mỗi pod) một instance | Trạng thái dùng chung phải ở ngoài: database, Redis |

Dòng cuối quan trọng nhất với backend: service chạy 5 instance thì "Singleton" có 5 bản. Bộ đếm hạn mức, cache cần nhất quán, khoá phân tán không thể dựa vào Singleton trong bộ nhớ.

### 3.4 Container DI thay Singleton thế nào

```text
 Singleton GoF                       Bean singleton (Spring)
 class tự giữ static instance        container giữ instance
 nơi dùng: X.getInstance()           nơi dùng: nhận qua constructor
 phạm vi: mỗi class loader           phạm vi: mỗi ApplicationContext
 phụ thuộc bị giấu trong method      phụ thuộc hiện ở constructor
```

1. Container tạo mỗi bean scope `singleton` đúng một lần cho mỗi `ApplicationContext`.
2. Class của bean là class thường: constructor `public`, không có `static` instance, tạo bằng `new` trong unit test được.
3. Nơi dùng khai báo phụ thuộc ở constructor; container nối chúng lại.

**Service Locator** là bước lùi về phía Singleton: code tự gọi `applicationContext.getBean(...)` giữa method. Phụ thuộc lại bị giấu, và thiếu bean chỉ lỗi khi chạy tới dòng đó thay vì lúc khởi động.

## 4. Sử dụng trong thực tế

Mục này sửa ba sự cố của ShopNow. Các lớp SDK là API minh hoạ.

### 4.1 Abstract Factory cho bộ thành phần cổng thanh toán

Interface factory và một cài đặt. Để ý cả ba thành phần lấy cấu hình từ cùng một nguồn.

```java
public interface PaymentProviderFactory {
    String providerId();                              // "momo", "vnpay"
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

Nơi xử lý webhook chọn factory theo nhà cung cấp, rồi lấy mọi thứ từ factory đó:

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
        return factory.createWebhookParser().parse(body);     // parser cùng họ với verifier
    }
}
```

Sơ đồ động dưới đây theo một webhook của Momo đi qua `WebhookHandler`:

```flow
title: Xử lý webhook: mọi thành phần lấy từ cùng một factory
actors: WebhookHandler, MomoProviderFactory, MomoHmacVerifier, MomoWebhookParser
WebhookHandler -> WebhookHandler: chọn factory theo providerId = "momo"
WebhookHandler -> MomoProviderFactory: createSignatureVerifier()
MomoProviderFactory --> WebhookHandler: MomoHmacVerifier
WebhookHandler -> MomoHmacVerifier: verify(body, signature) | Chữ ký được kiểm tra bằng đúng thuật toán của Momo.
MomoHmacVerifier --> WebhookHandler: hợp lệ
WebhookHandler -> MomoProviderFactory: createWebhookParser()
MomoProviderFactory --> WebhookHandler: MomoWebhookParser | Parser cùng họ với verifier: không có chỗ nào để ghép nhầm.
WebhookHandler -> MomoWebhookParser: parse(body)
MomoWebhookParser --> WebhookHandler: PaymentEvent
```

Lỗi ghép nhầm verifier giờ không viết ra được: không có chỗ nào chọn verifier và parser độc lập với nhau. Nếu việc tạo thành phần đắt, factory có thể tạo một lần và trả lại cùng instance; client không cần biết.

### 4.2 Sao chép đơn hàng đúng cách

Phiên bản sai: copy constructor chép tham chiếu danh sách. Để ý dòng `this.items = other.items`.

```java
public class OrderDraft {
    private final List<DraftItem> items;
    private String note;

    public OrderDraft(OrderDraft other) {
        this.items = other.items;          // SAI: hai bản nháp chung một danh sách
        this.note = other.note;
    }
}
```

Phiên bản đúng chép danh sách và từng phần tử mutable. Với phần tử bất biến thì chỉ cần chép danh sách.

```java
public class OrderDraft {
    private final List<DraftItem> items;
    private String note;

    public OrderDraft(OrderDraft other) {
        this.items = new ArrayList<>(other.items.size());
        for (DraftItem item : other.items) {
            this.items.add(new DraftItem(item));   // DraftItem mutable (đổi số lượng) nên chép từng cái
        }
        this.note = other.note;                    // String bất biến: chia sẻ an toàn
    }

    public static OrderDraft reorderFrom(Order past) {   // static factory: tạo nháp từ đơn cũ
        OrderDraft draft = new OrderDraft();
        past.items().forEach(i -> draft.items.add(new DraftItem(i.sku(), i.quantity())));
        return draft;
    }
}
```

Đơn trong lịch sử nên là object bất biến (`record Order` với `List.copyOf`), khi đó chính nó không bao giờ bị sửa dù ai giữ tham chiếu. Bản nháp mutable được tạo **từ** nó, không dùng chung gì với nó.

### 4.3 Bộ đếm hạn mức: bỏ Singleton, dùng bean và trạng thái bên ngoài

Phiên bản Singleton tự viết có hai lỗi: nhân đôi theo class loader, và mỗi pod đếm riêng. Phiên bản dưới là bean thường, trạng thái đếm đặt ở Redis để mọi instance dùng chung.

```java
@Component
public class PartnerQuota {
    private final StringRedisTemplate redis;
    private final int limitPerMinute;

    public PartnerQuota(StringRedisTemplate redis,
                        @Value("${partner.ghn.limit-per-minute}") int limitPerMinute) {
        this.redis = redis; this.limitPerMinute = limitPerMinute;
    }

    public boolean tryAcquire(String partner) {
        String key = "quota:" + partner + ":" + Instant.now().getEpochSecond() / 60;
        Long count = redis.opsForValue().increment(key);        // INCR nguyên tử trên Redis
        if (count != null && count == 1) redis.expire(key, Duration.ofMinutes(2));
        return count != null && count <= limitPerMinute;
    }
}
```

Bean này không giữ trạng thái thay đổi trong bộ nhớ, nên số instance của nó không còn quan trọng. Đây là bộ đếm cửa sổ cố định đơn giản; thiết kế rate limiter đầy đủ thuộc chủ đề System Design. Unit test truyền một `StringRedisTemplate` giả hoặc dùng Testcontainers, không cần "reset Singleton" giữa các test.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều cho code chạy đúng trong test đơn giản và sai trong môi trường thật.

### 5.1 Abstract Factory phình ra mỗi khi thêm sản phẩm

- **Triệu chứng:** thêm "bộ xử lý hoàn tiền" phải sửa interface và sáu factory; vài factory trả `null` hoặc ném `UnsupportedOperationException` vì nhà cung cấp không hỗ trợ.
- **Nguyên nhân:** họ sản phẩm không thật sự đồng nhất giữa các nhà cung cấp.
- **Cách phát hiện:** đếm số method trong factory trả về "không hỗ trợ".
- **Cách sửa:** giữ trong Abstract Factory những sản phẩm **mọi** họ đều có; khả năng tuỳ chọn tách thành interface riêng (`RefundCapable`) và kiểm tra bằng kiểu, hoặc trả `Optional`.

### 5.2 Sao chép nông object có collection

- **Triệu chứng:** sửa bản sao làm đổi bản gốc; dữ liệu lịch sử "tự thay đổi".
- **Nguyên nhân:** `clone()` mặc định, copy constructor gán tham chiếu, hoặc Lombok `toBuilder()` chép tham chiếu collection.
- **Cách phát hiện:** test: sao chép, sửa bản sao, khẳng định bản gốc không đổi.
- **Cách sửa:** chép collection (`new ArrayList<>(...)`, `List.copyOf(...)`); ưu tiên thiết kế object lịch sử bất biến.

### 5.3 Singleton giữ trạng thái trong service chạy nhiều instance

- **Triệu chứng:** hạn mức, bộ đếm, cache cho kết quả khác nhau tuỳ request rơi vào pod nào.
- **Nguyên nhân:** coi "một instance trong JVM" là "một instance trong hệ thống".
- **Cách phát hiện:** chạy 2 instance trên môi trường test; so sánh metric giữa các pod.
- **Cách sửa:** trạng thái cần nhất quán đặt ở kho ngoài (Redis, database); bean chỉ giữ cấu hình bất biến.

### 5.4 Service Locator trong code nghiệp vụ

- **Triệu chứng:** `NoSuchBeanDefinitionException` xuất hiện giữa giờ cao điểm ở một nhánh ít chạy; unit test phải dựng cả `ApplicationContext`.
- **Nguyên nhân:** gọi `getBean()` trong method thay vì inject.
- **Cách sửa:** constructor injection; cần chọn lúc chạy thì inject `List<T>` và dựng `Map` theo key nghiệp vụ; cần lấy trễ thì inject `ObjectProvider<T>`.

:::pitfall Inject bean prototype vào bean singleton
Bean scope `prototype` được inject vào bean singleton chỉ được tạo **một lần** lúc khởi tạo bean singleton, nên thực tế nó cũng thành dùng chung. Muốn mỗi lần dùng một instance mới, inject `ObjectProvider<T>` và gọi `getObject()` tại nơi cần.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng dưới đặt các factory cạnh nhau, vì đây là câu so sánh hay gặp nhất của nhóm creational.

| | Simple factory | Factory Method | Abstract Factory |
|---|---|---|---|
| Tạo | Một sản phẩm, chọn theo tham số | Một sản phẩm, lớp con quyết định | Một họ sản phẩm |
| Cơ chế | `switch` trong một method | Kế thừa | Composition (client giữ factory) |
| Thêm biến thể | Sửa factory | Thêm lớp con | Thêm concrete factory |
| Thêm loại sản phẩm | — | — | Sửa interface và mọi factory |
| Hợp khi | Ít biến thể, ổn định | Luồng chung ở lớp cha | Các object phải khớp nhau |

```text
Cần nhiều object đi cùng nhau, ghép sai là lỗi?   -> Abstract Factory
Chỉ một loại object, nhiều biến thể?               -> Strategy qua DI / Factory Method
Cần bản sao của object:
  - object bất biến                                -> không sao chép, chia sẻ tham chiếu
  - object mutable                                 -> copy constructor / static copy factory
  - đừng dùng                                      -> Cloneable và clone()
Cần một instance dùng chung:
  - trong ứng dụng Spring                          -> bean singleton, không trạng thái
  - trạng thái phải nhất quán giữa nhiều instance  -> Redis / database
```

## 7. Góc phỏng vấn

Câu hỏi của nhóm này kiểm tra bạn hiểu giới hạn của từng kỹ thuật.

:::interview "Abstract Factory khác Factory Method thế nào?"
Factory Method: một method tạo một sản phẩm, lớp con quyết định class cụ thể, dựa trên kế thừa. Abstract Factory: một interface nhiều method tạo một họ sản phẩm liên quan, client giữ factory (composition) và nhận được bộ object luôn khớp nhau. Ví dụ: mỗi cổng thanh toán một factory tạo client, bộ kiểm tra chữ ký và parser webhook. Nhược điểm: thêm loại sản phẩm phải sửa mọi factory. Bị trừ điểm: chỉ nói "factory của factory".
:::

:::interview "Bean singleton của Spring khác Singleton GoF thế nào?"
GoF: class tự bảo đảm một instance mỗi class loader, truy cập toàn cục qua `getInstance()`. Spring: container bảo đảm một instance mỗi `ApplicationContext`, class là class thường và được inject. Hệ quả: bean test được bằng `new` với phụ thuộc giả, phụ thuộc hiện ở constructor. Cả hai đều dùng chung giữa các thread nên không giữ trạng thái theo request; và service nhiều instance thì mỗi JVM một bản, trạng thái chung phải ở Redis hoặc database. Bị trừ điểm: nói bean singleton là "một instance mỗi JVM".
:::

## Key takeaways

- Abstract Factory tạo một họ object luôn khớp nhau; cái giá là thêm loại sản phẩm phải sửa mọi factory.
- Tránh Cloneable và clone(): dùng copy constructor, static copy factory, hoặc thiết kế object bất biến để khỏi phải sao chép.
- Shallow copy dùng chung field mutable; chỉ field bất biến mới chia sẻ an toàn.
- Singleton là một instance mỗi class loader và mỗi JVM; trạng thái cần nhất quán giữa nhiều pod phải nằm ở kho ngoài.
- Bean singleton do container quản lý và được inject; Service Locator giấu phụ thuộc giống Singleton tự viết.
