---
id: art-proxy-pattern
slug: proxy-pattern
title: "Proxy pattern: đứng thay object thật để kiểm soát truy cập"
summary: "Cơ chế Proxy sau @Transactional, @Cacheable, @PreAuthorize, Spring 6 HTTP Interface và Hibernate lazy: JDK Dynamic Proxy vs CGLIB/ByteBuddy, self-invocation, LazyInitializationException và equals()."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 19
tags: [proxy, structural, dynamic-proxy, cglib, spring-aop, hibernate, lazy-loading]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-03, q-design-pattern-42]
relatedArticles: [decorator-pattern, adapter-pattern, design-patterns-in-spring, flyweight-pattern]
---

`@Transactional`, `@Cacheable`, `@PreAuthorize`, Hibernate lazy loading và Spring HTTP Interface — năm tính năng bạn đụng mỗi ngày trong Spring Boot 3 đều chạy bằng một pattern duy nhất: **Proxy**. Nắm vững cơ chế Proxy là chìa khoá để hiểu vì sao `@Transactional` có lúc im lặng không rollback, vì sao đụng vào `order.getCustomer().getName()` ở controller lại nổ `LazyInitializationException`, và vì sao ép kiểu một Spring bean có thể ném `ClassCastException`.

*(Đã quen định nghĩa 4 loại Proxy? Bạn có thể lướt nhanh Mục 1 rồi nhảy thẳng tới Mục 2–3 để xem khác biệt giữa JDK Dynamic Proxy và CGLIB/ByteBuddy, Spring 6 HTTP Interface, bẫy Hibernate entity proxy và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Proxy

### 1.1 Nỗi đau khi kiểm soát truy cập rải rác và bẫy proxy "im lặng"

Trong codebase **ShopNow**, ba vấn đề quen thuộc cùng chia sẻ một nhu cầu — **chặn trước lời gọi tới object thật**:

1. **Kiểm quyền rải rác:** mỗi method quản trị phải tự nhớ viết `if (!security.isAdmin()) throw ...`; chỉ cần một PR mới quên dòng đó là hở lỗ hổng phân quyền.
2. **Gọi API báo giá đắt và chậm:** cùng tuyến quận 1 → quận 7 dưới 1 kg bị gọi hàng nghìn lần mỗi giờ (300 ms/lần, tốn phí API) nếu không có lớp đứng chặn trả cache.
3. **Tin vào annotation mà không hiểu Proxy:** đoạn code Spring dưới đây biên dịch hoàn toàn bình thường, nhưng **`@Transactional` trên `recordAudit()` và kiểm tra quyền trên `approveRefund()` sẽ âm thầm KHÔNG chạy**:

```java
// BẪY THỰC TẾ KHI KHÔNG HIỂU PROXY: self-invocation & method final/private
@Service
public class RefundService {
    public Refund requestRefund(long orderId, long amount) {
        // BUG 1: gọi qua `this` đi thẳng vào object thật, bỏ qua CGLIB proxy!
        return this.approveRefund(orderId, amount);
    }

    @PreAuthorize("hasRole('ADMIN') or #amount <= 5000000")
    @Transactional
    public final Refund approveRefund(long orderId, long amount) {
        // BUG 2: method `final` nên CGLIB proxy không thể override để chặn!
        return executeRefund(orderId, amount);
    }
}
```

Cả hai bug trên đều không báo lỗi lúc khởi động ứng dụng; chúng chỉ lộ ra khi sự cố dữ liệu hoặc lỗ hổng phân quyền xảy ra trên production.

### 1.2 Bản chất và mô hình tư duy

**Proxy** cung cấp một object đứng thay (**proxy**) cài đặt **cùng interface (hoặc là lớp con)** của object thật (**real subject**) nhằm **kiểm soát việc truy cập** tới object thật đó. Phía gọi (client) không cần biết mình đang làm việc với proxy hay object thật.

```text
  Client --> [ Proxy (cùng interface/subclass) ] --> Real Subject
               - Có trong cache chưa?     (Caching Proxy)
               - Đủ quyền gọi không?      (Protection Proxy)
               - Tới lúc nạp từ DB chưa?  (Virtual Proxy)
               - Gửi qua mạng HTTP?       (Remote Proxy)
               - Mở/commit transaction?   (Smart Reference / AOP)
```

Mô hình tư duy quan trọng nhất để debug mọi lỗi Proxy trong Spring và Hibernate chỉ gói gọn trong đúng một câu hỏi: **"Lời gọi này có thực sự đi qua Proxy không?"**. Nếu lời gọi đi vòng qua proxy (gọi qua `this`, method `final`/`private`/`static`), toàn bộ transaction, cache và bảo mật đều bị bỏ qua.

Bốn loại Proxy kinh điển của GoF xuất hiện nguyên vẹn trong hệ sinh thái Spring Boot 3:

| Loại Proxy | Kiểm soát điều gì | Ví dụ thực chiến trong Spring / JPA |
|---|---|---|
| **Virtual Proxy** | Trì hoãn tạo/nạp object đắt tới lần chạm đầu tiên | Entity lazy của Hibernate; `@Lazy` khi inject bean |
| **Protection Proxy** | Kiểm tra quyền trước khi cho thực thi | `@PreAuthorize` của Spring Security |
| **Remote Proxy** | Đại diện cục bộ cho service nằm qua mạng | Spring 6 `@HttpExchange`, OpenFeign, gRPC stub |
| **Caching / Smart Reference** | Trả kết quả cache, mở transaction, định tuyến scope | `@Cacheable`, `@Transactional`, scoped proxy |

## 2. Cơ chế sinh Proxy trong Java: JDK Dynamic Proxy vs CGLIB / ByteBuddy

Hiếm khi bạn phải viết tay từng class Proxy cho hàng chục service. Java và các framework sinh class proxy ngay lúc runtime bằng hai cơ chế khác hẳn nhau về bản chất:

```text
  JDK Dynamic Proxy                  Subclass Proxy (CGLIB/ByteBuddy)
  Proxy.newProxyInstance(loader,     class OrderSvc$$SpringCGLIB$$0
    [ShippingQuoteClient], handler)      extends OrderSvc
  -------------------------------    --------------------------------
  Mọi lời gọi -> handler.invoke()    Override method -> interceptor
  CHỈ proxy được INTERFACE           Proxy được cả CLASS cụ thể
  Không phải subclass class thật     Không chặn final/private/static;
  (ép kiểu class thật -> lỗi!)       không áp dụng cho class final
```

### 2.1 Cách Spring AOP vận hành `@Transactional` bằng CGLIB Proxy

Từ **Spring Boot 2.0** trở đi, Spring AOP mặc định bật **`spring.aop.proxy-target-class=true`**, tức là dùng **CGLIB (proxy lớp con)** kể cả khi bean có cài đặt interface — nhằm tránh lỗi `ClassCastException` khi dev lỡ inject theo concrete class.

Sơ đồ dưới đây cho thấy điều thực sự diễn ra khi một request đi vào bean có `@Transactional`, và lý do `this.saveAudit()` bỏ qua proxy:

```flow
title: Spring AOP CGLIB Proxy chặn lời gọi @Transactional
actors: Controller, OrderService (CGLIB Proxy), TransactionInterceptor, OrderService (Target)
Controller -> OrderService (CGLIB Proxy): placeOrder(cart) | Bean Spring inject là proxy, không phải object thật.
OrderService (CGLIB Proxy) -> TransactionInterceptor: invoke(methodInvocation)
TransactionInterceptor -> TransactionInterceptor: mở transaction DB
TransactionInterceptor -> OrderService (Target): placeOrder(cart) | Chạy code nghiệp vụ của bạn.
OrderService (Target) --> TransactionInterceptor: Order
TransactionInterceptor -> TransactionInterceptor: commit (hoặc rollback khi RuntimeException)
TransactionInterceptor --> Controller: Order
note OrderService (Target): Gọi this.saveAudit() từ bên trong đi thẳng tới Target, KHÔNG qua Proxy
```

Xem phân tích chuyên sâu cách xử lý self-invocation và các tầng AOP trong bài [Spring AOP và proxy](spring-aop-proxy).

### 2.2 Viết JDK Dynamic Proxy và Caching Proxy thực tế trong Java 21

Khi chỉ có 1–2 interface cần bọc cache tường minh mà không dùng `@Cacheable`, một **Caching Proxy viết tay** dùng Caffeine rất dễ đọc và kiểm soát bộ nhớ tốt (luôn giới hạn kích thước và TTL):

```java
public class CachingQuoteProxy implements ShippingQuoteClient {
    private final ShippingQuoteClient real;
    private final Cache<QuoteKey, Quote> cache = Caffeine.newBuilder()
        .maximumSize(50_000)
        .expireAfterWrite(Duration.ofMinutes(30))
        .build();

    public CachingQuoteProxy(ShippingQuoteClient real) {
        this.real = real;
    }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        int weightBucket = (weightGram + 499) / 500;
        QuoteKey key = new QuoteKey(from.districtId(), to.districtId(), weightBucket);
        return cache.get(key, k -> real.quote(from, to, weightGram));
    }
}
```

Khi cần áp cùng một hành vi kiểm soát (ví dụ cảnh báo lời gọi chậm) cho nhiều interface bất kỳ mà không phụ thuộc Spring AOP, bạn dùng **JDK Dynamic Proxy** (`java.lang.reflect.Proxy`):

```java
public final class SlowCallProxy {
    @SuppressWarnings("unchecked")
    public static <T> T wrap(T target, Class<T> iface, Duration threshold) {
        InvocationHandler handler = (proxy, method, args) -> {
            long start = System.nanoTime();
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause(); // BẮT BUỘC: gỡ bọc để ném lại exception gốc
            } finally {
                long ms = (System.nanoTime() - start) / 1_000_000;
                if (ms > threshold.toMillis()) {
                    log.warn("{} chậm: {} ms", method.getName(), ms);
                }
            }
        };
        return (T) Proxy.newProxyInstance(
            iface.getClassLoader(), new Class<?>[]{iface}, handler
        );
    }
}
```

Năm chi tiết nội bộ của JDK Dynamic Proxy mà interviewer Senior rất thích xoáy vào:

1. **Bắt buộc gỡ `InvocationTargetException`:** `method.invoke(...)` bọc mọi exception của target trong `InvocationTargetException`. Nếu quên `throw e.getCause()`, caller sẽ nhận lỗi bọc lạ (hoặc `UndeclaredThrowableException` với checked exception không khai báo trên interface).
2. **Mọi lời gọi đều vào `InvocationHandler`, kể cả `equals`, `hashCode`, `toString`:** nếu handler tự xử lý mà không chuyển tiếp 3 method này về target, proxy đem làm key `HashMap` sẽ hành xử sai.
3. **Method `default` của interface:** không tự chạy bản `default` nếu bạn viết proxy không có target; cần gọi `InvocationHandler.invokeDefault(proxy, method, args)` (có từ Java 16+).
4. **Chi phí reflection và boxing:** tham số đi qua `Object[]` làm autoboxing primitive; hoàn toàn không đáng kể cho I/O mạng, nhưng không nên đặt trong vòng lặp nóng hàng triệu lần/giây.
5. **Không phải subclass của class thật:** ép kiểu `(GhnQuoteClient) proxy` sẽ ném `ClassCastException`.

## 3. Ba Proxy cốt lõi trong Spring Boot 3 & Hibernate

Trong phát triển Spring Boot hiện đại, bạn hiếm khi phải tự viết Remote Proxy hay Protection Proxy bằng tay — framework đã cung cấp sẵn cơ chế khai báo cực gọn.

### 3.1 Remote Proxy với Spring 6 HTTP Interface (`@HttpExchange`)

Từ Spring Framework 6 / Spring Boot 3.2+, bạn chỉ cần khai báo một interface Java; `HttpServiceProxyFactory` sinh ra **Remote Proxy** tự biến mỗi lời gọi method thành request HTTP thông qua `RestClient`:

```java
public interface GhnApi {
    @PostExchange("/v2/shipping-order/fee")
    FeeResponse fee(@RequestBody FeeRequest request);

    @GetExchange("/v2/shipping-order/detail/{code}")
    OrderDetail detail(@PathVariable String code);
}

@Configuration
class GhnApiConfig {
    @Bean
    GhnApi ghnApi(RestClient.Builder builder, GhnProperties props) {
        RestClient client = builder
            .baseUrl(props.baseUrl())
            .defaultHeader("Token", props.token())
            .build();
        return HttpServiceProxyFactory
            .builderFor(RestClientAdapter.create(client))
            .build()
            .createClient(GhnApi.class); // sinh Remote Proxy cài GhnApi
    }
}
```

*Lưu ý production:* vì Remote Proxy làm lời gọi mạng trông hệt lời gọi hàm cục bộ, rất dễ quên cấu hình timeout và bọc nó sau một [Adapter](adapter-pattern) để dịch lỗi HTTP thành exception miền nghiệp vụ. Luôn nhận `RestClient.Builder` do Spring Boot inject để giữ nguyên Micrometer metric và tracing.

### 3.2 Protection Proxy (`@PreAuthorize`) và test chứng minh proxy đang hoạt động

Thay vì rải `if (!user.isAdmin())` khắp nơi, Spring Security dựng **Protection Proxy** chặn lời gọi trước khi vào method nghiệp vụ:

```java
@Configuration
@EnableMethodSecurity
class MethodSecurityConfig {}

@Service
public class RefundService {
    @PreAuthorize("hasRole('ADMIN') or #amount <= 5000000")
    public Refund approveRefund(long orderId, long amount) {
        return executeRefund(orderId, amount);
    }
}
```

Kiểm chứng trực tiếp proxy bảo vệ đang đứng trước bean bằng `@SpringBootTest` và `@WithMockUser` (lưu ý: unit test gọi `new RefundService()` thuần sẽ KHÔNG đi qua proxy Spring):

```java
@SpringBootTest
class RefundServiceSecurityTest {
    @Autowired
    private RefundService refunds;

    @Test
    @WithMockUser(roles = "SUPPORT")
    void supportCannotApproveLargeRefund() {
        assertThatThrownBy(() -> refunds.approveRefund(1001L, 8_000_000L))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanApproveLargeRefund() {
        assertThatCode(() -> refunds.approveRefund(1001L, 8_000_000L))
            .doesNotThrowAnyException();
    }
}
```

### 3.3 Hibernate Virtual Proxy: `LazyInitializationException` và bẫy `equals()`/`hashCode()`

Khi entity `Order` khai báo `@ManyToOne(fetch = FetchType.LAZY) private Customer customer;`, hoặc khi bạn gọi `entityManager.getReference(Customer.class, id)` (khác `findById()` ở chỗ `getReference()` **không bắn `SELECT` ngay** mà chỉ trả về một proxy rỗng chứa ID để gán khoá ngoại), Hibernate dùng **ByteBuddy** sinh một **Virtual Proxy** (`Customer$HibernateProxy$...`).

Sự cố kinh điển xảy ra khi entity đi ra ngoài ranh giới transaction/session mà controller hoặc Jackson serializer mới gọi `order.getCustomer().getName()`:

```flow
title: Hibernate Virtual Proxy ném LazyInitializationException sau khi đóng Session
actors: OrderController, OrderService, Customer (Hibernate Proxy), Database
OrderController -> OrderService: getOrder(1001)
OrderService -> Database: SELECT * FROM orders WHERE id = 1001 | Quan hệ customer là LAZY.
OrderService --> OrderController: Order chứa Customer proxy rỗng | Proxy chỉ biết customerId.
note OrderService: @Transactional kết thúc, Hibernate Session đã đóng
OrderController -> Customer (Hibernate Proxy): getName() | Lần đầu chạm vào field khác ID.
Customer (Hibernate Proxy) -x OrderController: LazyInitializationException: no Session
```

Cách xử lý đúng trên production:

- **Nạp đúng dữ liệu cần trong transaction** bằng `JOIN FETCH`, `@EntityGraph`, hoặc **trả DTO/projection** ra khỏi service thay vì trả `@Entity`.
- **Tắt Open Session in View (`spring.jpa.open-in-view=false`):** Spring Boot mặc định bật OSIV, giữ Session/connection DB mở tới tận lúc render JSON ở Controller để che giấu `LazyInitializationException`. Bật OSIV làm kéo dài thời gian giữ DB connection và ngấm ngầm tạo ra hàng loạt truy vấn N+1 lúc serialize JSON!
- **Viết `equals()` và `hashCode()` an toàn với Hibernate Proxy:** `getClass()` của proxy trả về `Customer$HibernateProxy$...` khác `Customer.class`, và truy cập thẳng `other.id` (field) trên proxy chưa nạp sẽ trả `null`! Do đó phải dùng `Hibernate.getClass(...)` (hoặc `instanceof`), đọc qua **getter**, và để `hashCode()` trả hằng số theo class thật để hash không thay đổi sau khi entity được gán ID từ DB:

```java
@Override
public boolean equals(Object o) {
    if (this == o) return true;
    if (o == null || Hibernate.getClass(this) != Hibernate.getClass(o)) {
        return false;
    }
    Customer other = (Customer) o;
    return getId() != null && Objects.equals(getId(), other.getId());
}

@Override
public int hashCode() {
    // Hằng số theo class thật: giữ ổn định trước và sau persist() trong HashSet
    return Hibernate.getClass(this).hashCode();
}
```

## 4. Bẫy thường gặp và over-engineering

### 4.1 Self-invocation làm `@Transactional`, `@Cacheable`, `@PreAuthorize` mất tác dụng

- **Triệu chứng:** `requestRefund()` gọi `this.approveRefund()` trong cùng class; không có kiểm tra quyền `@PreAuthorize`, không mở transaction mới và không cache, nhưng không hề có warning nào trong log.
- **Nguyên nhân:** `this` trỏ trực tiếp tới object thật (target), hoàn toàn đi vòng qua CGLIB proxy của Spring.
- **Cách phát hiện:** Rà các method không annotation gọi tới method có `@Transactional`/`@Cacheable`/`@PreAuthorize`/`@Async` trong cùng một class; viết integration test kiểm chứng trực tiếp hành vi bảo mật/rollback.
- **Cách sửa:** Ưu tiên tách method sang một bean khác (cũng sạch hơn về SRP); với transaction cục bộ có thể dùng `TransactionTemplate`.

### 4.2 Method `final`, `private`, `static` hoặc class `final` không bị CGLIB/ByteBuddy chặn

- **Triệu chứng:** Gắn `@Transactional` lên method `private`/`final`, hoặc đánh dấu `@Entity` là `final` khiến quan hệ `@ManyToOne(fetch = LAZY)` luôn bị eager load.
- **Nguyên nhân:** Subclass proxy (CGLIB, ByteBuddy) hoạt động bằng cách kế thừa và override method — Java không cho kế thừa class `final` hay override `final`/`private`/`static`. (Đặc biệt lưu ý với dự án Kotlin vì class/method mặc định là `final`, cần plugin `kotlin-spring` / `kotlin-jpa`).
- **Cách phát hiện:** Kiểm tra modifier của mọi method gắn annotation AOP và các `@Entity`; bật log debug của `TransactionInterceptor`.
- **Cách sửa:** Giữ class và method cần proxy là non-`final` và `public` (hoặc package-private cho Spring AOP với CGLIB trong cùng package, nhưng chuẩn nhất vẫn là `public`).

### 4.3 Ép kiểu proxy về class cài đặt (JDK Dynamic Proxy)

- **Triệu chứng:** `ClassCastException: class jdk.proxy2.$Proxy45 cannot be cast to class GhnQuoteClient`.
- **Nguyên nhân:** Object sinh bởi `Proxy.newProxyInstance` chỉ cài đặt interface, không phải lớp con của concrete class.
- **Cách phát hiện:** Tìm các đoạn ép kiểu tường minh hoặc `@Autowired` theo concrete class khi cấu hình `spring.aop.proxy-target-class=false` hoặc khi dùng JDK proxy thủ công.
- **Cách sửa:** Luôn khai báo, inject và tương tác thông qua interface.

### 4.4 Caching Proxy dùng `ConcurrentHashMap` không giới hạn

- **Triệu chứng:** Ứng dụng chạy vài ngày thì RAM tăng chạm trần rồi `OOMKilled`.
- **Nguyên nhân:** Tự viết Caching Proxy lưu kết quả vào `ConcurrentHashMap` mà không có cơ chế đẩy bớt (eviction) hay thời gian hết hạn (TTL).
- **Cách phát hiện:** Rà các field `Map` đóng vai cache không có `maximumSize` hay `expireAfterWrite`.
- **Cách sửa:** Dùng **Caffeine** (in-memory) hoặc **Redis** (phân tán) với giới hạn kích thước và TTL rõ ràng, kết hợp đo tỉ lệ cache hit.

## 5. Trade-off và khi nào không dùng

Proxy giúp tách sạch các cơ chế kiểm soát truy cập (bảo mật, cache, tải lười, gọi từ xa) khỏi nghiệp vụ lõi, nhưng đổi lại làm tăng **độ ẩn của luồng thực thi** — lỗi thường không nằm ở dòng code bạn thấy mà nằm ở lớp proxy đứng giữa.

So sánh nhanh hai cơ chế sinh Proxy của Java:

| Tiêu chí | JDK Dynamic Proxy | Subclass Proxy (CGLIB / ByteBuddy) |
|---|---|---|
| **Yêu cầu đối tượng gốc** | Phải cài đặt ít nhất 1 interface | Class bất kỳ (không `final`) |
| **Không chặn được** | Method không nằm trong interface | Method `final`, `private`, `static`; class `final` |
| **Ép kiểu về concrete class** | Ném `ClassCastException` | Hợp lệ (vì là lớp con) |
| **Mặc định trong Spring Boot** | Không | **Có** (từ Spring Boot 2.0) |

**Khi nào KHÔNG nên tự viết Proxy:**
- Kiểm soát chỉ xuất hiện đúng 1 chỗ duy nhất, không tái sử dụng → một dòng `if` tường minh dễ đọc hơn nhiều.
- Spring Boot / Spring Security / Spring Data đã có sẵn proxy ổn định (`@Cacheable`, `@PreAuthorize`, `@HttpExchange`) → tận dụng framework thay vì tự viết lại `InvocationHandler`.
- Nếu mục đích là **xếp chồng hành vi** do client chọn thứ tự (metric + retry + cache cho 2–3 client) → dùng **Decorator** để thứ tự tường minh trong code.

Cây quyết định nhanh:

```text
Transaction, security, cache nhiều bean?  -> Spring AOP Proxy
Gọi HTTP service như interface cục bộ?    -> Spring 6 @HttpExchange
Tải lười quan hệ DB hoặc tránh tải thừa?  -> JPA LAZY / getReference()
Xếp chồng hành vi cho vài client?         -> Decorator tường minh
Dịch SDK không khớp sang domain?          -> Adapter
Chỉ kiểm tra một điều kiện ở một chỗ?     -> Viết thẳng, bỏ Proxy
```

## 6. Checklist khi Review PR

Áp dụng ngay 5 kiểm tra này khi review PR có Spring AOP, Security, Caching hoặc JPA Entity:

- **Có self-invocation (`this.method()`) gọi tới method gắn `@Transactional`, `@Cacheable`, `@PreAuthorize` hoặc `@Async` không?** Nếu có, yêu cầu tách bean để lời gọi đi qua proxy.
- **Method gắn annotation AOP có bị đánh dấu `private`, `final` hoặc `static` không?** Kiểm tra cả modifier của `@Entity` (không để `final`).
- **Ứng dụng đã tắt `spring.jpa.open-in-view=false` và controller có đang trả thẳng `@Entity` có quan hệ `LAZY` không?** Yêu cầu chuyển sang DTO hoặc nạp sẵn bằng `JOIN FETCH` / `@EntityGraph`.
- **`equals()` và `hashCode()` trên JPA `@Entity` có dùng `getClass() == o.getClass()` hoặc đọc trực tiếp field `other.id` không?** Sửa sang `Hibernate.getClass()` + getter và `hashCode()` ổn định theo class.
- **Nếu PR tự viết JDK Dynamic Proxy (`InvocationHandler`), đã `catch (InvocationTargetException e)` để `throw e.getCause()` chưa?**

## 7. Góc phỏng vấn

:::interview "Proxy pattern là gì, có những loại nào? JDK dynamic proxy và CGLIB hiện thực Proxy ra sao?"
Trả lời rõ cả bốn biến thể lẫn sự khác biệt kỹ thuật giữa hai cơ chế runtime proxy:

- **Bản chất và 4 loại Proxy:** Proxy là object đứng thay object thật (cùng interface hoặc subclass) để **kiểm soát truy cập**:
  - **Virtual:** trì hoãn khởi tạo/nạp object đắt (Hibernate lazy entity, `@Lazy`).
  - **Protection:** kiểm tra quyền trước khi gọi (`@PreAuthorize`).
  - **Remote:** đại diện cục bộ cho lời gọi mạng (Spring 6 `@HttpExchange`, OpenFeign).
  - **Caching / Smart reference:** trả kết quả cache, mở transaction (`@Cacheable`, `@Transactional`).
- **JDK Dynamic Proxy (`java.lang.reflect.Proxy`):** chỉ proxy được **interface**, mọi lời gọi đổ vào một `InvocationHandler.invoke(...)` (phải gỡ `InvocationTargetException`). Object sinh ra không phải lớp con của class thật nên ép kiểu về class cài đặt ném `ClassCastException`.
- **Subclass Proxy (CGLIB, ByteBuddy):** sinh bytecode một **lớp con** override từng method; proxy được class không cần interface nhưng không chặn được method `final`/`private`/`static` hay class `final`. Spring Boot mặc định dùng CGLIB từ bản 2.0 (`spring.aop.proxy-target-class=true`).

**Follow-up hay gặp:**
- *"Vì sao gọi method `@Transactional` từ chính class đó (`this.method()`) không có transaction?"* → Vì `this` trỏ thẳng vào object thật (target) chứ không đi qua CGLIB proxy do Spring inject, nên `TransactionInterceptor` không bao giờ được kích hoạt. Cách sửa sạch nhất là tách sang bean khác hoặc dùng `TransactionTemplate`.
- *"Proxy khác Decorator thế nào khi cấu trúc gần như giống nhau?"* → Khác ở **ý định và vòng đời**: Decorator *thêm hành vi* và được client lắp chồng từ ngoài (`BufferedInputStream`); Proxy *kiểm soát truy cập* và thường tự tạo, định vị hoặc do framework sinh tự động mà client không hay biết.

**Bị trừ điểm:** nói JDK dynamic proxy proxy được mọi class; ép kiểu proxy về concrete class; hoặc quên rằng CGLIB không chặn được method `final`/`private`.
:::

:::interview "Hibernate lazy loading dùng proxy thế nào? `LazyInitializationException` và bẫy `equals`/`getClass()` với entity proxy?"
Đi từ cơ chế ByteBuddy proxy tới nguyên nhân lỗi và cách xử lý đúng chuẩn production:

- **Cơ chế Virtual Proxy:** Quan hệ `@ManyToOne(fetch = LAZY)` (hoặc gọi `getReference()`) được Hibernate thay bằng một lớp con sinh bởi ByteBuddy (`Customer$HibernateProxy$...`) chỉ giữ ID và các field khác đang rỗng. Lần đầu gọi getter khác ID, proxy dùng Hibernate Session hiện tại bắn SQL nạp dữ liệu.
- **`LazyInitializationException`:** Xảy ra khi transaction/session đã đóng ở tầng `@Service`, rồi tầng Controller hoặc Jackson mới chạm vào getter của proxy. **Cách sửa đúng:** nạp sẵn trong transaction (`JOIN FETCH`, `@EntityGraph`) hoặc trả về DTO/projection ngay từ service — **tuyệt đối không** bật Open Session in View để chữa cháy.
- **Bẫy `equals()` và `getClass()`:** `getClass()` của proxy trả về lớp sinh bởi ByteBuddy (khác `Customer.class`), và đọc trực tiếp field `other.id` trên proxy chưa nạp trả về `null`. Do đó trong `equals()` phải dùng `Hibernate.getClass()` (hoặc `instanceof`) và đọc qua **getter**.

**Follow-up hay gặp:**
- *"Open Session in View (OSIV) là gì và vì sao nên tắt (`spring.jpa.open-in-view=false`)?"* → OSIV giữ Hibernate Session (và DB connection) mở từ đầu tới tận lúc serialize response xong ở Controller. Nó che giấu `LazyInitializationException` bằng cách cho phép bắn SQL ngầm lúc render JSON, gây giữ connection lâu và nổ truy vấn N+1 khó kiểm soát.
- *"`getReference()` khác `findById()` thế nào, và vì sao `hashCode()` của entity thường trả hằng số theo class?"* → `findById()` truy vấn DB ngay để trả entity thật (hoặc `Optional.empty`), còn `getReference()` trả về một Virtual Proxy chứa ID mà chưa bắn `SELECT` (rất hữu ích khi chỉ cần gán khoá ngoại). `hashCode()` trả hằng số theo `Hibernate.getClass(this).hashCode()` để hash không bị đổi trước và sau khi entity được DB sinh ID (tránh mất phần tử trong `HashSet`).

**Bị trừ điểm:** đề xuất bật Open Session in View để sửa `LazyInitializationException`, hoặc viết `equals()` so sánh `getClass() == o.getClass()` và truy cập thẳng field trên JPA entity.
:::

## Key takeaways

- Proxy đứng thay object thật để kiểm soát truy cập: tải lười (Virtual), phân quyền (Protection), gọi từ xa (Remote) và cache/transaction.
- JDK Dynamic Proxy chỉ bọc interface và phải gỡ `InvocationTargetException`; CGLIB sinh lớp con nhưng bỏ qua method `final`, `private`, `static`.
- Mọi bẫy `@Transactional`, `@Cacheable`, `@PreAuthorize` quy về câu hỏi lời gọi có qua proxy không; self-invocation (`this.m()`) bỏ qua proxy.
- Hibernate lazy là Virtual Proxy: tắt OSIV, nạp sẵn bằng `JOIN FETCH`/DTO tránh `LazyInitializationException`, dùng `Hibernate.getClass()` trong `equals()`.
- Tận dụng proxy có sẵn của Spring Boot 3 (`@HttpExchange`, `@PreAuthorize`, `@Cacheable`) và luôn giới hạn dung lượng + TTL cho Caching Proxy.
