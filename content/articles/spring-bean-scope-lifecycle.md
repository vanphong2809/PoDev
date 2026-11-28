---
id: art-spring-bean-scope-lifecycle
slug: spring-bean-scope-lifecycle
title: "Bean scope và vòng đời bean: singleton, prototype, @PostConstruct và thread-safety"
summary: "Spring tạo bao nhiêu instance của một bean và khi nào, bean đi qua những bước nào từ lúc tạo tới lúc huỷ, vì sao bean singleton phải stateless, và bẫy tiêm prototype vào singleton."
topic: spring
subtopic: "IoC/DI"
level: basic
readTimeMin: 23
tags: [spring, bean-scope, singleton, prototype, lifecycle, postconstruct, thread-safety]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-04, q-spring-05]
relatedArticles: [spring-ioc-di, spring-aop-proxy, spring-application-context-internals, spring-cache-abstraction]
---

Mỗi bean trong Spring có hai đặc điểm quan trọng. **Scope** quyết định có bao nhiêu instance của bean và mỗi instance sống bao lâu. **Vòng đời** quyết định bean được tạo, khởi tạo, bọc proxy và huỷ theo thứ tự nào.

Hai điều này đứng sau một bug rất phổ biến: lưu dữ liệu của request vào field của bean singleton, khiến dữ liệu của người dùng này lọt sang người dùng khác. Chúng cũng giải thích vì sao `@Transactional` không có tác dụng trong `@PostConstruct`.

## 1. Tổng quan: bean scope và vòng đời là gì và tại sao cần

Mục này trả lời ba câu hỏi: Spring giữ bao nhiêu bản của mỗi bean, các bản đó sống bao lâu, và điều đó ảnh hưởng gì tới code của bạn.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** gặp ba lỗi, cả ba đều bắt nguồn từ scope và vòng đời bean:

- **Khách thanh toán nhầm giỏ hàng.** `CheckoutService` lưu giỏ hàng đang xử lý vào field `private Cart currentCart`. Khi tải cao, thỉnh thoảng một khách **thanh toán giỏ hàng của người khác**.
- **Báo cáo bị lẫn dữ liệu cũ.** `ReportBuilder` được khai báo là prototype với ý định "mỗi lần dùng một bản mới". Nhưng khi tiêm vào một service singleton, mọi lần dùng **vẫn là cùng một instance**, nên dữ liệu của báo cáo trước dồn vào báo cáo sau.
- **Dữ liệu khởi tạo không được ghi.** Đoạn khởi tạo cache gọi một method `@Transactional` bên trong `@PostConstruct`. Dữ liệu **không được ghi** vì transaction không hề được mở.

### 1.2 Bean scope và vòng đời là gì

**Scope** của bean quy định **số lượng instance** và **thời gian sống** của chúng. Ba nhóm scope hay gặp:

- **singleton** (mặc định): chỉ có **một** instance cho cả `ApplicationContext`. Nó được tạo lúc khởi động, sống tới khi ứng dụng tắt, và được **mọi thread** dùng chung.
- **prototype**: mỗi lần container được yêu cầu cung cấp bean này, nó tạo **một instance mới**.
- **request**, **session** (chỉ có trong ứng dụng web): một instance cho mỗi HTTP request, hoặc cho mỗi HTTP session.

**Vòng đời** (lifecycle) là chuỗi bước container thực hiện với một bean: tạo object, tiêm phụ thuộc, gọi các hàm khởi tạo, bọc proxy nếu cần, và cuối cùng gọi hàm dọn dẹp khi ứng dụng tắt.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới đồ dùng trong văn phòng.

- **Máy in chung là singleton.** Cả phòng dùng một chiếc. Vì ai cũng in qua nó, không ai được để giấy tờ riêng lại trong khay.
- **Cốc giấy là prototype.** Lấy cái nào cũng là cái mới.
- **Thẻ khách là request scope.** Phát khi khách vào, thu lại khi khách về.

Phép so sánh này sai ở một điểm quan trọng. Máy in thật chỉ in cho một người tại một thời điểm. Còn bean singleton có thể đang được **nhiều người dùng cùng lúc**, vì nhiều thread gọi vào nó song song.

```text
 singleton:  Thread A ─┐
             Thread B ─┼──> [ CheckoutService #1 ]   (một instance, dùng chung)
             Thread C ─┘

 prototype:  getBean() -> [ReportBuilder #1]   getBean() -> [ReportBuilder #2] ...

 request:    Request 1 -> [RequestContext #1]   Request 2 -> [RequestContext #2]
```

### 1.3 Dùng để làm gì

- **singleton:** service, repository, client, cấu hình. Đây là phần lớn bean trong ứng dụng; chúng không giữ trạng thái của request.
- **prototype:** object có trạng thái và chỉ dùng một lần, như builder hay object tích luỹ dữ liệu.
- **request:** thông tin gắn với một request (tenant, người dùng hiện tại) khi bạn không muốn truyền nó qua mọi method.
- **Các bước vòng đời:** nạp cache lúc khởi động, mở và đóng kết nối tới hệ thống ngoài, đăng ký và huỷ đăng ký listener.

### 1.4 Vì sao singleton là mặc định (và khi nào không dùng)

| Scope | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| **singleton** | Tạo một lần, nhanh, ít bộ nhớ | Mọi thread dùng chung: phải stateless hoặc thread-safe | Service, repository, client |
| prototype | Mỗi lần một bản, trạng thái riêng | Container không lo việc huỷ; tiêm vào singleton chỉ tạo một lần | Object có trạng thái, dùng một lần |
| request / session | Tự gắn với request/session | Cần proxy, chỉ có trong ứng dụng web | Ngữ cảnh người dùng |

**Thường bạn không cần bean có trạng thái.** Thay vì dùng bean prototype hay request scope, cách đơn giản hơn thường là:

- truyền dữ liệu qua tham số method; hoặc
- tạo object thường bằng `new`. Một `Cart` hay một `ReportData` không cần là bean.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di) và [Thread cơ bản](java-thread-basics). Bài Thread giúp hiểu vì sao singleton bị dùng chung giữa các thread.

- **Mục 2:** thuật ngữ (stateless, `BeanPostProcessor`, init/destroy callback...).
- **Mục 3:** các bước trong vòng đời bean; vì sao singleton phải stateless; vì sao tiêm prototype vào singleton chỉ tạo một lần.
- **Mục 4:** sửa ba lỗi của ShopNow; tắt ứng dụng êm khi deploy; dùng bean request scope.
- **Mục 5–6:** các bẫy hay gặp; cách chọn scope.
- **Mục 7:** cách trả lời phỏng vấn.

Đọc xong, bạn viết được bean singleton an toàn đa luồng, dùng đúng `@PostConstruct`/`@PreDestroy`, và lấy được instance prototype mới mỗi lần cần.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong phần cơ chế.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Stateless bean** | Bean không giữ trong field dữ liệu thay đổi theo request | `OrderService` chỉ có field `final` là các bean khác |
| **Stateful bean** | Bean giữ dữ liệu thay đổi được trong field | `ReportBuilder` tích luỹ các dòng báo cáo |
| **Init callback** | Hàm chạy sau khi bean đã được tiêm đủ phụ thuộc | `@PostConstruct void loadCache()` |
| **Destroy callback** | Hàm chạy khi context đóng | `@PreDestroy void close()` |
| **`BeanPostProcessor`** | Thành phần của Spring can thiệp vào mỗi bean, trước và sau khởi tạo | Bộ tạo proxy cho `@Transactional` |
| **Proxy** | Object bọc bên ngoài bean, thêm hành vi rồi gọi bean thật | Proxy mở transaction |
| **Scoped proxy** | Proxy đứng thay bean request/session; mỗi lần gọi, nó chuyển tới instance của request hiện tại | Tiêm bean request scope vào singleton |
| **`ObjectProvider`** | "Nhà cung cấp" bean; mỗi lần gọi `getObject()` thì hỏi lại container | Lấy prototype mới mỗi lần |

**Mô hình tư duy:** với mỗi field của một bean singleton, hãy hỏi: "**nếu hai request chạy cùng lúc, chúng có cùng đọc và ghi field này không?**".

Nếu câu trả lời là có, và field đó thay đổi được, thì đó là một lỗi đang chờ xảy ra.

## 3. Cơ chế hoạt động

Mục này đi qua các bước của một bean singleton từ lúc khởi động tới lúc tắt. Sau đó giải thích chuyện gì xảy ra khi trộn các scope với nhau.

### 3.1 Vòng đời của một bean singleton

Khi order service khởi động, bean `ProductCatalog` đi qua tám bước:

1. **Tạo object.** Container gọi constructor. Constructor injection diễn ra ở bước này.
2. **Tiêm phụ thuộc còn lại.** Container gán các setter, các field có `@Autowired` hoặc `@Value`.
3. **Aware callback.** Nếu bean implement `BeanNameAware`, `ApplicationContextAware`..., container đưa thông tin tương ứng (tên bean, context) vào.
4. **`BeanPostProcessor` chạy phần "trước khởi tạo".**
5. **Init callback.** Lần lượt: `@PostConstruct`, rồi `InitializingBean.afterPropertiesSet()`, rồi `initMethod` khai báo trong `@Bean` (nếu có).
6. **`BeanPostProcessor` chạy phần "sau khởi tạo".** Đây là lúc Spring **bọc bean bằng proxy** cho `@Transactional`, `@Async`, `@Cacheable`, AOP.
7. **Sẵn sàng.** Bean (hoặc proxy của nó) được tiêm vào các bean khác.
8. **Khi context đóng** (ứng dụng tắt): lần lượt `@PreDestroy`, rồi `DisposableBean.destroy()`, rồi `destroyMethod`.

```text
 constructor -> tiêm phụ thuộc -> Aware -> BPP.before
     -> @PostConstruct -> afterPropertiesSet -> initMethod
     -> BPP.after (tạo proxy)  -> SẴN SÀNG
     ...
 tắt ứng dụng -> @PreDestroy -> destroy() -> destroyMethod
```

**Điểm quan trọng nhất của sơ đồ:** `@PostConstruct` chạy ở bước 5, **trước** khi proxy được tạo ở bước 6.

Vì vậy, bên trong `@PostConstruct`, `this` là object thật, chưa được bọc proxy. Gọi một method `@Transactional` của chính nó sẽ không có transaction. Đó chính là lỗi thứ ba ở mục 1.1.

**Với bean prototype:** container chạy bước 1–7 mỗi lần tạo instance, nhưng **không** gọi destroy callback ở bước 8. Sau khi giao object cho bạn, container không theo dõi nó nữa.

### 3.2 Những chi tiết ảnh hưởng tới khởi động và tắt

Bốn chi tiết dưới đây ít khi được nhắc, nhưng quyết định hành vi thật của ứng dụng.

**Singleton được tạo một lần và lưu lại.** Container giữ một bộ nhớ đệm, về bản chất là một map từ tên bean tới object. Mọi lần tiêm sau đó đều lấy từ map này.

Bạn có thể hoãn việc tạo bean bằng `@Lazy` trên bean, hoặc `spring.main.lazy-initialization=true` cho cả ứng dụng. Bean chỉ được tạo khi lần đầu có ai cần. Lợi ích là khởi động nhanh hơn. Cái giá là lỗi cấu hình chỉ lộ ra khi request đầu tiên chạm tới bean đó.

**Thứ tự huỷ ngược với thứ tự phụ thuộc.** Bean phụ thuộc vào bean khác sẽ bị huỷ **trước**. Ví dụ `OrderService` dùng `DataSource`, nên `OrderService` bị huỷ trước. Nhờ vậy, trong `@PreDestroy` của `OrderService` bạn vẫn dùng được database.

**Ai kích hoạt việc huỷ.** Spring Boot đăng ký một shutdown hook với JVM. Khi tiến trình nhận tín hiệu `SIGTERM` (Kubernetes gửi tín hiệu này khi xoá pod), hook đóng context và bước 8 chạy.

Ngược lại, nếu tiến trình bị `kill -9` hoặc container bị OOMKilled, **không bước dọn dẹp nào chạy**.

**Tắt theo pha.** Trước khi huỷ bean, các thành phần có vòng đời riêng (implement `SmartLifecycle`) được dừng theo từng pha:

1. Web server ngừng nhận request mới và chờ các request đang xử lý hoàn tất trong một khoảng thời gian. Cơ chế này gọi là **graceful shutdown**, bật mặc định từ Spring Boot 3.4.
2. Listener của message broker (Kafka, RabbitMQ) dừng.
3. Cuối cùng mới tới việc huỷ các bean thường.

Mỗi pha có thời gian chờ tối đa là `spring.lifecycle.timeout-per-shutdown-phase`, mặc định 30 giây. Mục 4.4 dùng các bước này để tắt ứng dụng êm khi deploy.

### 3.3 Vì sao singleton phải stateless

Tomcat xử lý mỗi request trên một thread riêng. Nhưng mọi thread đều gọi vào **cùng một** instance `CheckoutService`. Field của instance đó nằm trên heap, nên các thread dùng chung nó.

Sơ đồ dưới cho thấy hai khách thanh toán gần như cùng lúc:

```text
 Thời gian  Thread A (khách An)            Thread B (khách Bình)      field currentCart
 t1         currentCart = cartAn                                      cartAn
 t2                                        currentCart = cartBinh     cartBinh
 t3         charge(currentCart)  -> trừ tiền cho cartBinh !!
```

Ở thời điểm t3, thread A đọc field `currentCart`, nhưng giá trị đã bị thread B ghi đè. Khách An bị trừ tiền theo giỏ hàng của Bình.

Còn biến cục bộ và tham số method thì an toàn, vì chúng nằm trên **stack riêng** của từng thread. Chỉ những field thay đổi được của bean singleton mới gây ra lỗi này.

### 3.4 Tiêm prototype vào singleton

`ReportService` là singleton. Constructor của nó nhận một `ReportBuilder`, vốn là prototype.

Việc tiêm chỉ xảy ra **một lần**, lúc tạo `ReportService`. Container tạo một `ReportBuilder` mới cho lần tiêm đó. Sau đó `ReportService` giữ đúng instance ấy mãi mãi.

Nói cách khác, prototype nghĩa là "mỗi lần **container được hỏi** thì tạo mới", chứ không phải "mỗi lần bạn dùng thì tạo mới". Muốn có bản mới mỗi lần dùng, bạn phải **hỏi lại container** mỗi lần. Có hai cách: `ObjectProvider<ReportBuilder>` hoặc `@Lookup`. Ví dụ ở mục 4.2.

#### Scoped proxy cho bean request/session

Bean request scope tiêm vào singleton gặp đúng vấn đề này: singleton được tạo lúc khởi động, khi chưa có request nào. Spring giải quyết bằng cách tiêm một **scoped proxy**: một object đứng thay, mỗi lần được gọi thì đi tìm instance của request hiện tại.

Scoped proxy hoạt động như sau (rút gọn):

1. **Lúc khởi động**, thay vì bean thật, container tiêm vào `CheckoutService` một object proxy. Proxy này là class con sinh bằng CGLIB, hoặc proxy theo interface.
2. **Khi một request tới**, `DispatcherServlet` gắn thông tin của request vào **thread hiện tại**, qua `RequestContextHolder`. Bên dưới, `RequestContextHolder` dùng một `ThreadLocal`.
3. **Mỗi lần code gọi method trên proxy**, proxy hỏi container: "bean `requestContext` của request đang gắn với thread này là object nào?". Nếu chưa có, container tạo mới và lưu vào thuộc tính của request.
4. **Khi request kết thúc**, các bean request scope bị huỷ (có gọi `@PreDestroy`).

**Hệ quả:** scoped proxy dựa vào **thread** đang xử lý request. Nếu bạn gọi bean request scope từ một thread khác, nó không tìm được request nào.

Điều này xảy ra với method `@Async`, `CompletableFuture.supplyAsync`, hay job `@Scheduled`. Lỗi thường gặp là `IllegalStateException: No thread-bound request found`, hoặc thông báo scope chưa được kích hoạt.

Cách xử lý: trước khi chuyển sang luồng khác, **chép dữ liệu cần dùng** ra khỏi bean request scope và truyền nó qua tham số.

### 3.5 Các scope có sẵn

| Scope | Một instance cho | Bị huỷ khi | Ghi chú |
|---|---|---|---|
| `singleton` (mặc định) | Mỗi container | Context đóng | Phải thread-safe |
| `prototype` | Mỗi lần container được hỏi | Không bao giờ (container không theo dõi) | Tự dọn tài nguyên nếu có |
| `request` | Mỗi HTTP request | Request kết thúc | Chỉ trong ứng dụng web; cần scoped proxy khi tiêm vào singleton |
| `session` | Mỗi HTTP session | Session hết hạn | Nên tránh khi chạy nhiều instance mà không có session dùng chung |
| `application` | Mỗi `ServletContext` | Ứng dụng web dừng | Gần giống singleton |
| `websocket` | Mỗi phiên WebSocket | Phiên đóng | Dùng với Spring WebSocket/STOMP |

Bạn cũng có thể đăng ký scope tự định nghĩa. Spring có sẵn `SimpleThreadScope` nhưng không bật mặc định. Tuy vậy nhu cầu thực tế rất hiếm; phần lớn trường hợp, truyền dữ liệu qua tham số rõ ràng hơn một scope tuỳ biến.

## 4. Sử dụng trong thực tế

Các đoạn code dưới đây sửa ba lỗi của ShopNow, rồi đi qua hai tình huống thực tế: tắt ứng dụng khi deploy và dùng bean request scope.

### 4.1 Singleton stateless

Phiên bản lỗi giữ trạng thái của request trong field. Để ý dòng có comment:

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

Phiên bản đúng truyền dữ liệu qua tham số. Field chỉ còn là các bean `final`, không đổi sau khi tạo:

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

Giờ mỗi thread có biến `cart` riêng trên stack của nó, nên không thể lẫn giỏ hàng.

Nếu bean singleton thật sự cần trạng thái dùng chung (bộ đếm, cache), hãy dùng cấu trúc thread-safe như `AtomicLong`, `ConcurrentHashMap`, hoặc một thư viện cache.

### 4.2 Lấy prototype mới mỗi lần

Đoạn code dưới đây dùng `ObjectProvider` để hỏi container một `ReportBuilder` mới cho mỗi báo cáo. Để ý dòng `builders.getObject()`:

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

`ReportService` không giữ `ReportBuilder` mà giữ "nhà cung cấp" của nó. Mỗi lần gọi `daily`, nó hỏi container và nhận một builder mới tinh.

Trước khi viết như trên, hãy tự hỏi: `ReportBuilder` có cần là bean không? Nếu nó không cần phụ thuộc nào từ container, viết `new ReportBuilder()` đơn giản hơn nhiều.

### 4.3 Khởi tạo và dọn dẹp

Mỗi loại việc nên đặt ở đúng chỗ:

- `@PostConstruct` hợp cho việc chuẩn bị nhẹ, không cần transaction.
- `@PreDestroy` hợp cho việc dọn dẹp.
- Việc cần ứng dụng sẵn sàng hoàn toàn (có proxy, có transaction) nên chạy trong listener của `ApplicationReadyEvent`.

Đoạn code dưới đây nạp cache sản phẩm theo cách thứ ba:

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

Lúc `warmUp` chạy, mọi proxy đã được tạo. Lời gọi tới `repo` đi qua proxy của repository nên có transaction như bình thường.

Field `cache` được khai báo `volatile` và gán bằng một map mới không đổi được. Nhờ vậy các thread đang đọc luôn thấy hoặc map cũ, hoặc map mới đầy đủ, không bao giờ thấy map đang nạp dở.

### 4.4 Tắt ứng dụng êm khi rolling deploy

Mỗi lần deploy, Kubernetes xoá pod cũ. Nếu ứng dụng tắt ngay lập tức, các request đang xử lý (đặt hàng, thanh toán) bị cắt ngang và khách nhận lỗi 502.

Cấu hình dưới đây giúp các bước tắt ở mục 3.2 chạy đúng. Phía Spring Boot:

```yaml
server:
  shutdown: graceful                       # mặc định từ Spring Boot 3.4; ghi rõ cho bản cũ hơn
spring:
  lifecycle:
    timeout-per-shutdown-phase: 20s        # chờ request đang chạy tối đa 20 giây
```

Phía Kubernetes:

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

1. Kubernetes đánh dấu pod là đang kết thúc, và **bắt đầu** gỡ pod khỏi danh sách endpoint của Service. Thông tin này cần vài giây để lan tới mọi node.
2. Cùng lúc đó, `preStop` chạy. Lệnh `sleep 10` giữ ứng dụng tiếp tục phục vụ trong lúc traffic mới dần ngừng đổ về.
3. Hết `preStop`, container nhận `SIGTERM`. Shutdown hook của Spring Boot bắt đầu: web server ngừng nhận kết nối mới và chờ các request đang chạy, tối đa 20 giây.
4. Các pha tiếp theo dừng listener, rồi huỷ bean (`@PreDestroy` theo thứ tự ở mục 3.2).
5. Nếu tổng thời gian vượt `terminationGracePeriodSeconds` (45 giây), Kubernetes gửi `SIGKILL` và tiến trình bị dừng ngay.

**Kiểm chứng:** chạy load test liên tục trong lúc rolling deploy. Số lỗi 5xx trong lúc deploy phải bằng 0.

Nếu vẫn còn lỗi, hai nguyên nhân hay gặp là:

- thiếu bước `preStop`, nên request mới vẫn tới sau khi server đã ngừng nhận;
- `terminationGracePeriodSeconds` quá ngắn, nên pod bị giết trước khi xử lý xong.

### 4.5 Bean request scope cho ngữ cảnh của request

Nhiều tầng của ShopNow cần biết **người dùng hiện tại** và **mã request**, ví dụ để ghi audit hay kiểm tra quyền. Truyền hai giá trị này qua mọi tham số thì rườm rà. Một bean request scope có thể giữ chúng:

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
    private final RequestContext ctx;                 // thực chất là scoped proxy (mục 3.4)

    public AuditService(RequestContext ctx) { this.ctx = ctx; }

    public void record(String action) {
        log.info("[{}] customer={} action={}", ctx.getRequestId(), ctx.getCustomerId(), action);
    }
}
```

`AuditService` là singleton, nhưng mỗi lần gọi `ctx.getCustomerId()`, scoped proxy chuyển lời gọi tới `RequestContext` của request đang chạy.

Khi dùng cách này, cần nhớ bốn điều:

1. **`@RequestScope` đã kèm sẵn `proxyMode`**, nên tiêm thẳng vào singleton được. Nếu bạn dùng `@Scope("request")` mà quên `proxyMode`, ứng dụng không khởi động được: lúc tạo singleton chưa có request nào để lấy bean.
2. **Không dùng trong luồng bất đồng bộ.** Ví dụ, gửi email sau khi đặt hàng chạy bằng `@Async` phải nhận `customerId` qua tham số. Bạn chép giá trị ra từ `RequestContext` trước khi gọi method `@Async`.
3. **Không chứa dữ liệu lớn.** Mỗi request tạo một instance. Với hàng nghìn request mỗi giây, object nặng làm tăng áp lực lên GC.
4. **Cân nhắc công cụ có sẵn.** Spring Security đã giữ người dùng hiện tại trong `SecurityContextHolder`. Mã request thường nằm trong MDC của hệ thống log, hoặc trong trace context của Micrometer Tracing. Bean request scope hợp hơn cho dữ liệu nghiệp vụ riêng, ví dụ cửa hàng mà người bán đang thao tác.

**Kiểm chứng** bằng hai test:

- Test `@WebMvcTest` gửi hai request liên tiếp với hai `customerId` khác nhau, rồi khẳng định log audit của mỗi request mang đúng `customerId` của nó.
- Test thứ hai gọi `AuditService.record` từ một thread không có request, và khẳng định nó ném lỗi rõ ràng thay vì ghi dữ liệu của request khác.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây có điểm chung: chúng **không lộ ra trong test chạy một thread**. Bạn chỉ thấy chúng dưới tải thật hoặc khi đọc kỹ code.

### 5.1 Field có trạng thái trong bean singleton

- **Triệu chứng:** dữ liệu của người dùng này xuất hiện ở người dùng khác, và chỉ xảy ra khi tải cao.
- **Nguyên nhân:** bean singleton có field thay đổi được. Ngoài các field rõ ràng như `currentCart`, cần để ý cả những object không thread-safe dùng làm field: `SimpleDateFormat`, `StringBuilder`, `List` dùng làm bộ đệm.
- **Cách phát hiện:** review mọi field không `final` trong các class `@Service`, `@Component`, `@Controller`. Công cụ phân tích tĩnh cũng có thể cảnh báo field thay đổi được trong bean singleton.
- **Cách sửa:** truyền dữ liệu qua tham số; dùng object bất biến; nếu thật sự cần dùng chung thì dùng cấu trúc thread-safe.

### 5.2 Prototype bị "đóng băng" trong singleton

- **Triệu chứng:** bean prototype mang theo dữ liệu của lần dùng trước.
- **Nguyên nhân:** prototype được tiêm thẳng vào singleton, nên chỉ được tạo một lần lúc khởi động.
- **Cách phát hiện:** tìm các bean `@Scope("prototype")` và xem chúng được tiêm vào đâu. Nếu nơi nhận là singleton và nhận trực tiếp kiểu đó (không qua `ObjectProvider`), bạn đã tìm ra lỗi.
- **Cách sửa:** dùng `ObjectProvider` hoặc `@Lookup`; hoặc bỏ hẳn việc làm nó thành bean và dùng `new`.

### 5.3 Dùng tính năng của proxy trong `@PostConstruct`

- **Triệu chứng:** `@Transactional`, `@Async`, `@Cacheable` không có tác dụng khi được gọi từ `@PostConstruct`.
- **Nguyên nhân:** proxy được tạo **sau** init callback (bước 6 so với bước 5 ở mục 3.1). Lời gọi qua `this` không đi qua proxy.
- **Cách phát hiện:** bật log DEBUG cho `org.springframework.transaction` và xem có dòng mở transaction khi method chạy hay không.
- **Cách sửa:** dời logic sang `@EventListener(ApplicationReadyEvent.class)`, hoặc gọi qua một bean khác (khi đó lời gọi đi qua proxy của bean kia).

:::pitfall Việc nặng trong @PostConstruct làm chậm khởi động
`@PostConstruct` chạy tuần tự trong lúc context khởi động. Nếu bạn nạp 500.000 sản phẩm ở đây, ứng dụng mất hàng chục giây mới nhận được request.

Tệ hơn, health check của Kubernetes có thể giết pod trước khi nó kịp sẵn sàng. Hãy nạp cache sau khi ứng dụng đã sẵn sàng, hoặc nạp dần khi có người cần (lazy).
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này tóm lại cách chọn scope và chọn chỗ đặt logic khởi tạo.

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
| `@PostConstruct` | Sau khi tiêm, trước khi có proxy | Chuẩn bị nhẹ, không cần transaction |
| `@EventListener(ApplicationReadyEvent.class)` | Khi cả ứng dụng đã sẵn sàng | Nạp cache, gọi hệ thống ngoài |
| `@PreDestroy` | Khi context đóng | Đóng tài nguyên, xả buffer |

## 7. Góc phỏng vấn

Hai câu hay gặp nhất của chủ đề này là "bean singleton có thread-safe không" và "vòng đời bean diễn ra thế nào".

:::interview "Bean scope có những loại nào? Bean singleton có thread-safe không?"
- **Các scope:** singleton (mặc định, một instance cho cả context), prototype (mới mỗi lần hỏi container), request và session (cho ứng dụng web).
- **Singleton không tự thread-safe.** Spring chỉ bảo đảm có một instance; mọi thread dùng chung instance đó.
- **Bean an toàn khi stateless:** field chỉ là các bean `final`, dữ liệu của request đi qua tham số.

Điểm cộng: nhắc bẫy tiêm prototype vào singleton và cách sửa bằng `ObjectProvider`.

Bị trừ điểm: trả lời "singleton thì thread-safe".
:::

:::interview "Vòng đời của một bean diễn ra thế nào?"
Theo thứ tự:

1. Tạo object và tiêm phụ thuộc.
2. Aware callback.
3. `BeanPostProcessor` phần trước khởi tạo.
4. `@PostConstruct`, `afterPropertiesSet`, `initMethod`.
5. `BeanPostProcessor` phần sau khởi tạo: tạo proxy.
6. Sẵn sàng. Khi tắt: `@PreDestroy`, `destroy`, `destroyMethod`.

Bean prototype không được gọi destroy callback.

Điểm cộng: giải thích được vì sao `@Transactional` không có tác dụng trong `@PostConstruct` (proxy chưa tồn tại ở bước 4).
:::

## Key takeaways

- Singleton là mặc định: một instance cho cả context, dùng chung bởi mọi thread.
- Bean singleton phải stateless: dữ liệu của request đi qua tham số, không lưu vào field.
- Tiêm prototype vào singleton chỉ tạo một lần; dùng `ObjectProvider` để lấy bản mới.
- Proxy (`@Transactional`, `@Async`) được tạo sau `@PostConstruct`; việc cần proxy chạy ở `ApplicationReadyEvent`.
- Container không gọi destroy callback cho bean prototype.
