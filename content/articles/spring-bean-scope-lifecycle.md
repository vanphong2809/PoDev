---
id: art-spring-bean-scope-lifecycle
slug: spring-bean-scope-lifecycle
title: "Bean scope và vòng đời bean: singleton, prototype, @PostConstruct và thread-safety"
summary: "Spring tạo bao nhiêu instance của một bean và khi nào, bean đi qua những bước nào từ lúc tạo tới lúc huỷ, vì sao bean singleton phải stateless, và bẫy tiêm prototype vào singleton."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 19
tags: [spring, bean-scope, singleton, prototype, lifecycle, postconstruct, thread-safety]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-04, q-spring-05]
relatedArticles: [spring-ioc-di, spring-aop-proxy, spring-application-context-internals]
---

Mỗi bean trong Spring có một **scope** (bao nhiêu instance, sống bao lâu) và một **vòng đời** (được tạo, khởi tạo, bọc proxy, huỷ theo thứ tự nào). Hai điều này quyết định một bug rất phổ biến: lưu dữ liệu của request vào field của bean singleton, và dữ liệu của người dùng này lọt sang người dùng khác. Chúng cũng giải thích vì sao `@Transactional` không chạy trong `@PostConstruct`.

## 1. Tổng quan: bean scope và vòng đời là gì và tại sao cần

Mục này trả lời: Spring giữ bao nhiêu bản của mỗi bean, chúng sống bao lâu, và điều đó ảnh hưởng gì tới code của bạn.

### 1.1 Vấn đề cần giải quyết

Ba lỗi trong order service của **ShopNow**:

- `CheckoutService` lưu giỏ hàng đang xử lý vào field `private Cart currentCart`. Dưới tải, thỉnh thoảng một khách **thanh toán giỏ hàng của người khác**.
- `ReportBuilder` được khai báo prototype để "mỗi lần dùng một bản mới", nhưng khi tiêm vào một service singleton, mọi lần dùng **vẫn là cùng một instance**, dữ liệu báo cáo cũ dồn vào báo cáo mới.
- Đoạn khởi tạo cache gọi một method `@Transactional` trong `@PostConstruct`; dữ liệu **không được ghi** vì transaction không mở.

### 1.2 Bean scope và vòng đời là gì

**Scope** của bean quy định **số lượng instance và thời gian sống**:

- **singleton** (mặc định): **một** instance cho cả `ApplicationContext`, tạo lúc khởi động, sống tới khi ứng dụng tắt, dùng chung bởi **mọi thread**.
- **prototype**: mỗi lần container được hỏi bean này thì tạo **một instance mới**.
- **request**, **session** (ứng dụng web): một instance cho mỗi HTTP request / mỗi HTTP session.

**Vòng đời** (lifecycle) là chuỗi bước container thực hiện với một bean: tạo object, tiêm phụ thuộc, gọi các hàm khởi tạo, bọc proxy nếu cần, và gọi hàm dọn dẹp khi tắt.

Hình dung các vật dụng trong văn phòng. Máy in chung là **singleton**: cả phòng dùng một chiếc, ai in cũng qua nó, nên không ai được để giấy tờ riêng lại trong khay. Cốc giấy là **prototype**: lấy cái nào là cái mới. Thẻ khách là **request scope**: phát lúc khách vào, thu lại lúc khách về. Phép so sánh dừng ở chỗ: "máy in" singleton có thể đang được **nhiều người dùng cùng lúc** (nhiều thread), điều mà máy in thật không làm được.

```text
 singleton:  Thread A ─┐
             Thread B ─┼──> [ CheckoutService #1 ]   (một instance, dùng chung)
             Thread C ─┘

 prototype:  getBean() -> [ReportBuilder #1]   getBean() -> [ReportBuilder #2] ...

 request:    Request 1 -> [RequestContext #1]   Request 2 -> [RequestContext #2]
```

### 1.3 Dùng để làm gì

- **singleton**: service, repository, client, cấu hình: phần lớn bean, không giữ trạng thái của request.
- **prototype**: object có trạng thái, dùng một lần (builder, object tích luỹ dữ liệu).
- **request**: thông tin gắn với một request (tenant, người dùng hiện tại) khi không muốn truyền qua mọi method.
- **Vòng đời**: nạp cache lúc khởi động, mở/đóng kết nối tới hệ thống ngoài, đăng ký/huỷ đăng ký listener.

### 1.4 Vì sao singleton là mặc định (và khi nào không dùng)

| Scope | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **singleton** | Tạo một lần, nhanh, ít bộ nhớ | Dùng chung bởi mọi thread: phải stateless hoặc thread-safe | Service, repository, client |
| prototype | Mỗi lần một bản, trạng thái riêng | Container không quản lý việc huỷ; tiêm vào singleton chỉ tạo một lần | Object có trạng thái dùng một lần |
| request / session | Tự gắn với request/session | Cần proxy, chỉ có trong ứng dụng web | Ngữ cảnh người dùng |

**Khi nào không cần bean có trạng thái:** thay vì bean prototype hay request scope, thường đơn giản hơn là truyền dữ liệu qua tham số method, hoặc tạo object thường bằng `new` (một `Cart`, một `ReportData` không cần là bean).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) và [Thread cơ bản](java-thread-basics) (để hiểu vì sao singleton dùng chung giữa các thread).

- **Mục 2**: thuật ngữ (stateless, `BeanPostProcessor`, init/destroy callback...).
- **Mục 3**: các bước trong vòng đời bean; vì sao tiêm prototype vào singleton chỉ tạo một lần.
- **Mục 4**: sửa ba lỗi của ShopNow.
- **Mục 5–6**: các bẫy hay gặp; chọn scope.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết bean singleton an toàn đa luồng, dùng đúng `@PostConstruct`/`@PreDestroy`, và lấy được instance prototype mới mỗi lần cần.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong phần cơ chế.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Stateless bean** | Bean không giữ dữ liệu thay đổi theo request trong field | `OrderService` chỉ có field `final` là các bean khác |
| **Stateful bean** | Bean giữ dữ liệu thay đổi được trong field | `ReportBuilder` tích luỹ dòng báo cáo |
| **Init callback** | Hàm chạy sau khi bean đã được tiêm đủ phụ thuộc | `@PostConstruct void loadCache()` |
| **Destroy callback** | Hàm chạy khi context đóng | `@PreDestroy void close()` |
| **`BeanPostProcessor`** | Thành phần của Spring can thiệp vào mỗi bean trước/sau khởi tạo | Bộ tạo proxy cho `@Transactional` |
| **Proxy** | Object bọc bên ngoài bean, thêm hành vi rồi gọi bean thật | Proxy mở transaction |
| **Scoped proxy** | Proxy đứng thay bean request/session, mỗi lần gọi chuyển tới instance của request hiện tại | Tiêm bean request scope vào singleton |
| **`ObjectProvider`** | "Nhà cung cấp" bean, mỗi lần gọi `getObject()` thì hỏi lại container | Lấy prototype mới mỗi lần |

**Mô hình tư duy:** với mỗi field của một bean singleton, hỏi: "**nếu hai request cùng chạy, chúng có cùng đọc/ghi field này không?**". Nếu có và field thay đổi được, đó là lỗi chờ xảy ra.

## 3. Cơ chế hoạt động

Mục này đi qua các bước của một bean singleton từ lúc khởi động tới lúc tắt, rồi giải thích chuyện xảy ra khi trộn các scope.

### 3.1 Vòng đời của một bean singleton

Khi order service khởi động, với bean `ProductCatalog`:

1. **Tạo object**: container gọi constructor (constructor injection diễn ra ở đây).
2. **Tiêm phụ thuộc còn lại**: setter, field có `@Autowired`, `@Value`.
3. **Aware callback**: nếu bean implement `BeanNameAware`, `ApplicationContextAware`... container đưa thông tin tương ứng vào.
4. **`BeanPostProcessor` trước khởi tạo**.
5. **Init callback**: `@PostConstruct`, rồi `InitializingBean.afterPropertiesSet()`, rồi `initMethod` khai báo trong `@Bean` (nếu có).
6. **`BeanPostProcessor` sau khởi tạo**: đây là lúc Spring **bọc bean bằng proxy** cho `@Transactional`, `@Async`, `@Cacheable`, AOP.
7. Bean (hoặc proxy của nó) sẵn sàng, được tiêm vào các bean khác.
8. Khi context đóng (ứng dụng tắt): `@PreDestroy`, rồi `DisposableBean.destroy()`, rồi `destroyMethod`.

```text
 constructor -> tiêm phụ thuộc -> Aware -> BPP.before
     -> @PostConstruct -> afterPropertiesSet -> initMethod
     -> BPP.after (tạo proxy)  -> SẴN SÀNG
     ...
 tắt ứng dụng -> @PreDestroy -> destroy() -> destroyMethod
```

Điểm quan trọng: `@PostConstruct` chạy ở bước 5, **trước** khi proxy được tạo ở bước 6. Trong `@PostConstruct`, `this` là object thật chưa được bọc, nên gọi method `@Transactional` của chính nó không có transaction. Đó là lỗi thứ ba ở mục 1.1.

Với bean **prototype**, container chạy bước 1–7 mỗi lần tạo, nhưng **không** gọi destroy callback ở bước 8: sau khi giao object, container không theo dõi nó nữa.

Các chi tiết của vòng đời ảnh hưởng tới hành vi khởi động và tắt:

- **Singleton được tạo một lần và lưu lại** trong bộ nhớ đệm của container (một map tên bean → object). Mọi lần tiêm sau đó lấy từ map này. `@Lazy` trên bean (hoặc `spring.main.lazy-initialization=true` cho cả ứng dụng) hoãn việc tạo tới lần đầu có người cần: khởi động nhanh hơn, nhưng lỗi cấu hình chỉ lộ ra khi request đầu tiên chạm tới bean đó.
- **Thứ tự huỷ ngược thứ tự phụ thuộc**: bean phụ thuộc vào bean khác được huỷ **trước**. `OrderService` được huỷ trước `DataSource`, nên trong `@PreDestroy` của `OrderService` vẫn dùng được database.
- **Ai kích hoạt việc huỷ**: Spring Boot đăng ký một shutdown hook với JVM; khi tiến trình nhận `SIGTERM` (Kubernetes gửi khi xoá pod), hook đóng context và các bước ở mục 8 chạy. `kill -9` hay container bị OOMKilled thì không có bước nào chạy.
- **Tắt theo pha** (`SmartLifecycle`): trước khi huỷ bean, các thành phần có vòng đời riêng được dừng theo pha. Web server dừng nhận request mới và chờ request đang xử lý trong một khoảng thời gian (*graceful shutdown*, mặc định bật từ Spring Boot 3.4), rồi listener của message broker dừng, rồi mới tới bean thường. Mỗi pha có giới hạn `spring.lifecycle.timeout-per-shutdown-phase` (mặc định 30 giây).

### 3.2 Vì sao singleton phải stateless

Tomcat xử lý mỗi request trên một thread riêng, nhưng mọi thread gọi vào **cùng một** instance `CheckoutService`. Field của instance đó nằm trên heap, dùng chung:

```text
 Thời gian  Thread A (khách An)            Thread B (khách Bình)      field currentCart
 t1         currentCart = cartAn                                      cartAn
 t2                                        currentCart = cartBinh     cartBinh
 t3         charge(currentCart)  -> trừ tiền cho cartBinh !!
```

Biến cục bộ và tham số method nằm trên stack riêng của từng thread nên an toàn. Chỉ field có thể thay đổi của bean singleton mới gây lỗi này.

### 3.3 Tiêm prototype vào singleton

`ReportService` (singleton) có constructor nhận `ReportBuilder` (prototype). Việc tiêm xảy ra **một lần**, lúc tạo `ReportService`. Container tạo một `ReportBuilder` mới cho lần tiêm đó, rồi `ReportService` giữ instance ấy mãi mãi. Prototype chỉ có nghĩa "mỗi lần **container được hỏi**", không phải "mỗi lần bạn dùng". Muốn có bản mới mỗi lần, phải **hỏi lại container** mỗi lần: dùng `ObjectProvider<ReportBuilder>` hoặc `@Lookup`.

Bean request/session tiêm vào singleton gặp cùng vấn đề, nên Spring tiêm một **scoped proxy**: object đứng thay, mỗi lần gọi method thì tìm instance của request hiện tại.

Scoped proxy hoạt động như sau (rút gọn):

1. Lúc khởi động, thay vì bean thật, container tiêm vào `CheckoutService` một object proxy (class con sinh bằng CGLIB, hoặc proxy theo interface).
2. Khi một request tới, `DispatcherServlet` gắn thông tin của request vào **thread hiện tại** (qua `RequestContextHolder`, bên dưới là một `ThreadLocal`).
3. Mỗi lần code gọi một method trên proxy, proxy hỏi container: "bean `requestContext` của request đang gắn với thread này là object nào?". Chưa có thì container tạo mới và lưu vào thuộc tính của request.
4. Request kết thúc: các bean request scope bị huỷ (có gọi `@PreDestroy`).

Hệ quả: vì gắn với **thread** đang xử lý request, gọi bean request scope từ một thread khác (method `@Async`, `CompletableFuture.supplyAsync`, job `@Scheduled`) ném `IllegalStateException: No thread-bound request found` (hoặc báo lỗi scope chưa kích hoạt). Dữ liệu của request cần dùng trong luồng bất đồng bộ nên được **chép ra** thành tham số trước khi chuyển luồng.

### 3.4 Các scope có sẵn

| Scope | Một instance cho | Huỷ khi | Ghi chú |
|---|---|---|---|
| `singleton` (mặc định) | Mỗi container | Context đóng | Phải thread-safe |
| `prototype` | Mỗi lần container được hỏi | Không bao giờ (container không theo dõi) | Tự dọn tài nguyên nếu có |
| `request` | Mỗi HTTP request | Request kết thúc | Chỉ trong ứng dụng web, cần scoped proxy khi tiêm vào singleton |
| `session` | Mỗi HTTP session | Session hết hạn | Nên tránh trong service nhiều instance không có session dùng chung |
| `application` | Mỗi `ServletContext` | Ứng dụng web dừng | Gần giống singleton |
| `websocket` | Mỗi phiên WebSocket | Phiên đóng | Với Spring WebSocket/STOMP |

Có thể đăng ký scope tự định nghĩa (Spring có sẵn `SimpleThreadScope` nhưng không bật mặc định), nhưng nhu cầu thực tế hiếm; phần lớn trường hợp, truyền dữ liệu qua tham số rõ ràng hơn một scope tuỳ biến.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi của ShopNow.

### 4.1 Singleton stateless

Phiên bản lỗi giữ trạng thái của request trong field:

```java
@Service
public class CheckoutService {
    private Cart currentCart;                         // dùng chung giữa mọi request!

    public Receipt checkout(Cart cart) {
        this.currentCart = cart;
        validate();
        return payment.charge(currentCart);
    }
}
```

Phiên bản đúng truyền dữ liệu qua tham số; field chỉ còn là các bean `final`:

```java
@Service
public class CheckoutService {
    private final PaymentClient payment;              // phụ thuộc, không đổi sau khi tạo

    public CheckoutService(PaymentClient payment) { this.payment = payment; }

    public Receipt checkout(Cart cart) {
        validate(cart);                               // dữ liệu đi theo tham số, nằm trên stack
        return payment.charge(cart);
    }
}
```

Nếu bean singleton thật sự cần trạng thái dùng chung (bộ đếm, cache), dùng cấu trúc thread-safe như `AtomicLong`, `ConcurrentHashMap` hoặc thư viện cache.

### 4.2 Lấy prototype mới mỗi lần

Đoạn code dưới đây dùng `ObjectProvider` để hỏi container một `ReportBuilder` mới cho mỗi báo cáo:

```java
@Component
@Scope("prototype")
public class ReportBuilder {
    private final List<String> lines = new ArrayList<>();     // trạng thái riêng của mỗi báo cáo
    public ReportBuilder add(String line) { lines.add(line); return this; }
    public Report build() { return new Report(List.copyOf(lines)); }
}

@Service
public class ReportService {
    private final ObjectProvider<ReportBuilder> builders;

    public ReportService(ObjectProvider<ReportBuilder> builders) { this.builders = builders; }

    public Report daily(List<Order> orders) {
        ReportBuilder b = builders.getObject();               // instance mới mỗi lần gọi
        orders.forEach(o -> b.add(o.id() + "," + o.total()));
        return b.build();
    }
}
```

Câu hỏi đáng đặt ra: `ReportBuilder` có cần là bean không? Nếu nó không cần phụ thuộc nào từ container, `new ReportBuilder()` đơn giản hơn nhiều.

### 4.3 Khởi tạo và dọn dẹp

`@PostConstruct` hợp cho việc chuẩn bị không cần transaction, `@PreDestroy` cho việc dọn dẹp. Việc khởi tạo cần ứng dụng đã sẵn sàng hoàn toàn (có proxy, có transaction) nên chạy trong listener `ApplicationReadyEvent`:

```java
@Component
public class ProductCatalog {
    private final ProductRepository repo;
    private volatile Map<Sku, Product> cache = Map.of();

    public ProductCatalog(ProductRepository repo) { this.repo = repo; }

    @EventListener(ApplicationReadyEvent.class)        // sau khi mọi bean và proxy đã sẵn sàng
    public void warmUp() {
        cache = repo.findAllActive().stream()
                    .collect(Collectors.toUnmodifiableMap(Product::sku, p -> p));
    }

    @PreDestroy
    public void shutdown() {
        log.info("Đóng catalog, {} sản phẩm trong cache", cache.size());
    }
}
```

Lời gọi tới `repo` đi qua proxy của repository, nên có transaction như bình thường.

### 4.4 Tắt ứng dụng êm khi rolling deploy

Mỗi lần deploy, Kubernetes xoá pod cũ. Nếu ứng dụng tắt ngay, các request đang xử lý (đặt hàng, thanh toán) bị cắt ngang và khách nhận lỗi 502. Cấu hình để các bước ở mục 3.1 chạy đúng:

```yaml
server:
  shutdown: graceful                       # mặc định từ Spring Boot 3.4; ghi rõ cho bản cũ hơn
spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s        # chờ request đang chạy tối đa 20 giây
```

```yaml
# Kubernetes Deployment (trích)
spec:
  terminationGracePeriodSeconds: 45        # lớn hơn tổng thời gian tắt của ứng dụng
  containers:
    - name: order-service
      lifecycle:
        preStop:
          exec:
            command: ["sh", "-c", "sleep 10"]   # chờ endpoint của pod được gỡ khỏi Service trước
```

Trình tự khi pod bị xoá:

1. Kubernetes đánh dấu pod đang kết thúc và **bắt đầu** gỡ nó khỏi danh sách endpoint của Service; việc này lan tới các node mất vài giây.
2. Đồng thời chạy `preStop`: `sleep 10` giữ ứng dụng tiếp tục phục vụ trong lúc traffic mới dần ngừng đổ về.
3. Hết `preStop`, container nhận `SIGTERM`; shutdown hook của Spring Boot bắt đầu: web server ngừng nhận kết nối mới, chờ các request đang chạy tối đa 20 giây.
4. Các pha tiếp theo dừng listener, rồi huỷ bean (`@PreDestroy` theo thứ tự ở mục 3.1).
5. Nếu tất cả vượt `terminationGracePeriodSeconds` (45 giây), Kubernetes gửi `SIGKILL`.

Kiểm chứng bằng cách chạy load test liên tục trong lúc rolling deploy: số lỗi 5xx trong lúc deploy phải bằng 0. Nếu còn lỗi, thường là thiếu bước `preStop` (request mới vẫn tới sau khi server đã ngừng nhận) hoặc `terminationGracePeriodSeconds` quá ngắn.

### 4.5 Bean request scope cho ngữ cảnh của request

Nhiều tầng của ShopNow cần biết **người dùng hiện tại** và **mã request** (ghi audit, kiểm tra quyền). Truyền qua mọi tham số thì rườm rà; một bean request scope giữ chúng:

```java
@Component
@RequestScope                                         // = @Scope(value = "request", proxyMode = TARGET_CLASS)
public class RequestContext {
    private String requestId;
    private Long customerId;

    // getter/setter; được filter đặt giá trị ở đầu mỗi request
}

@Service
public class AuditService {
    private final RequestContext ctx;                 // thực chất là scoped proxy (mục 3.3)

    public AuditService(RequestContext ctx) { this.ctx = ctx; }

    public void record(String action) {
        log.info("[{}] customer={} action={}", ctx.getRequestId(), ctx.getCustomerId(), action);
    }
}
```

Các điểm quyết định:

1. **`@RequestScope` đã kèm `proxyMode`**, nên tiêm thẳng vào singleton được; dùng `@Scope("request")` mà quên `proxyMode` thì khởi động thất bại vì không có request nào lúc tạo singleton.
2. **Không dùng trong luồng bất đồng bộ**: gửi email sau khi đặt hàng chạy bằng `@Async` phải nhận `customerId` qua tham số, chép ra từ `RequestContext` trước khi gọi.
3. **Không chứa dữ liệu lớn**: mỗi request tạo một instance; với hàng nghìn request mỗi giây, object nặng làm tăng áp lực GC.
4. **Lựa chọn khác**: Spring Security đã giữ người dùng hiện tại trong `SecurityContextHolder`; mã request thường nằm trong MDC của hệ thống log hoặc trong trace context (Micrometer Tracing). Bean request scope hợp cho dữ liệu nghiệp vụ riêng của ứng dụng (ví dụ cửa hàng mà người bán đang thao tác).

Kiểm chứng: test `@WebMvcTest` gửi hai request liên tiếp với hai `customerId` khác nhau và khẳng định log audit của mỗi request mang đúng `customerId` của nó; một test khác gọi `AuditService.record` từ thread không có request và khẳng định nó ném lỗi rõ ràng thay vì ghi dữ liệu của request khác.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây không lộ ra trong test một thread.

### 5.1 Field có trạng thái trong bean singleton

- **Triệu chứng:** dữ liệu của người dùng này xuất hiện ở người dùng khác, chỉ dưới tải.
- **Nguyên nhân:** field thay đổi được trong bean singleton (kể cả `SimpleDateFormat`, `StringBuilder`, `List` dùng làm bộ đệm).
- **Cách phát hiện:** review mọi field không `final` trong `@Service`, `@Component`, `@Controller`.
- **Cách sửa:** truyền qua tham số; dùng object bất biến; dùng cấu trúc thread-safe nếu thật sự cần dùng chung.

### 5.2 Prototype bị "đóng băng" trong singleton

- **Triệu chứng:** bean prototype mang dữ liệu của lần dùng trước.
- **Nguyên nhân:** tiêm trực tiếp vào singleton chỉ tạo một lần.
- **Cách sửa:** `ObjectProvider`, `@Lookup`, hoặc bỏ việc làm nó thành bean.

### 5.3 Dùng tính năng proxy trong `@PostConstruct`

- **Triệu chứng:** `@Transactional`, `@Async`, `@Cacheable` không có tác dụng khi gọi từ `@PostConstruct`.
- **Nguyên nhân:** proxy được tạo **sau** init callback; lời gọi trên `this` không đi qua proxy.
- **Cách sửa:** dời logic sang `@EventListener(ApplicationReadyEvent.class)` hoặc gọi qua một bean khác.

:::pitfall Việc nặng trong @PostConstruct làm chậm khởi động
`@PostConstruct` chạy tuần tự trong lúc context khởi động. Nạp 500.000 sản phẩm ở đây khiến ứng dụng mất hàng chục giây mới nhận request, và health check của Kubernetes có thể giết pod trước khi nó kịp sẵn sàng. Nạp cache sau khi ứng dụng sẵn sàng, hoặc nạp dần (lazy).
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn scope:**

```text
Bean có giữ dữ liệu thay đổi theo request không?
  không -> singleton (mặc định)
  có    -> Dữ liệu có thể đi theo tham số method không?
             có    -> singleton + truyền tham số
             không -> Gắn với HTTP request/session?
                        có    -> request/session scope (có scoped proxy)
                        không -> prototype + ObjectProvider, hoặc object thường bằng new
```

**Chọn cách khởi tạo:**

| Cách | Chạy khi | Dùng cho |
|---|---|---|
| Constructor | Lúc tạo bean | Gán phụ thuộc, kiểm tra tham số |
| `@PostConstruct` | Sau khi tiêm, trước proxy | Chuẩn bị nhẹ, không cần transaction |
| `@EventListener(ApplicationReadyEvent.class)` | Khi cả ứng dụng sẵn sàng | Nạp cache, gọi hệ thống ngoài |
| `@PreDestroy` | Khi context đóng | Đóng tài nguyên, xả buffer |

## 7. Góc phỏng vấn

Hai câu hay gặp: "bean singleton có thread-safe không" và "vòng đời bean".

:::interview "Bean scope có những loại nào? Bean singleton có thread-safe không?"
Liệt kê singleton (mặc định, một instance cho context), prototype (mới mỗi lần hỏi container), request, session (web). Singleton **không tự thread-safe**: Spring chỉ đảm bảo một instance, mọi thread dùng chung nó. Bean an toàn khi stateless (field chỉ là các bean `final`, dữ liệu đi qua tham số). Điểm cộng: nhắc bẫy tiêm prototype vào singleton và cách sửa bằng `ObjectProvider`. Bị trừ điểm: "singleton nên thread-safe".
:::

:::interview "Vòng đời của một bean diễn ra thế nào?"
Tạo object, tiêm phụ thuộc, Aware callback, `BeanPostProcessor` trước khởi tạo, `@PostConstruct`/`afterPropertiesSet`/`initMethod`, `BeanPostProcessor` sau khởi tạo (tạo proxy), sẵn sàng; khi tắt: `@PreDestroy`/`destroy`/`destroyMethod`. Prototype không được gọi destroy. Điểm cộng: giải thích vì sao `@Transactional` không có tác dụng trong `@PostConstruct`.
:::

## Key takeaways

- Singleton là mặc định: một instance cho cả context, dùng chung bởi mọi thread.
- Bean singleton phải stateless: dữ liệu của request đi qua tham số, không lưu vào field.
- Tiêm prototype vào singleton chỉ tạo một lần; dùng `ObjectProvider` để lấy bản mới.
- Proxy (`@Transactional`, `@Async`) được tạo sau `@PostConstruct`; việc cần proxy chạy ở `ApplicationReadyEvent`.
- Container không gọi destroy callback cho bean prototype.
