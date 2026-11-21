---
id: art-proxy-pattern
slug: proxy-pattern
title: "Proxy pattern: đứng thay object thật để kiểm soát truy cập"
summary: "Proxy kiểm soát việc gọi tới object thật: virtual, protection, remote, caching proxy; JDK dynamic proxy và proxy sinh lớp con; Spring AOP và Hibernate lazy loading dùng Proxy thế nào, và các bẫy."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 16
tags: [proxy, structural, dynamic-proxy, cglib, spring-aop, hibernate, lazy-loading]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-03, q-design-pattern-42]
relatedArticles: [decorator-pattern, adapter-pattern, design-patterns-in-spring, flyweight-pattern]
---

`@Transactional`, `@Cacheable`, lazy loading của Hibernate, Feign client: bốn tính năng hay dùng nhất của hệ sinh thái Spring đều hoạt động nhờ một pattern, Proxy. Proxy là object đứng thay object thật, cùng interface, và tự quyết định **khi nào, ai, có cần** gọi object thật hay không. Hiểu Proxy là hiểu vì sao `@Transactional` có lúc "không chạy", vì sao gặp `LazyInitializationException`, và vì sao ép kiểu một bean có thể ném `ClassCastException`.

## 1. Tổng quan: Proxy là gì và tại sao cần

Mục này trả lời: những tình huống nào cần một "người đứng thay", và Proxy giải quyết chúng ra sao.

### 1.1 Vấn đề cần giải quyết

Ba nhu cầu ở **ShopNow** có chung một hình dáng:

- **Gọi API báo giá đắt và chậm.** Cùng một tuyến (quận A tới quận B, dưới 1 kg) được hỏi hàng nghìn lần mỗi giờ; mỗi lần mất 300 ms và tốn phí API.
- **Tải dữ liệu không cần thiết.** Mở trang danh sách đơn hàng, ORM nạp luôn toàn bộ thông tin khách hàng của từng đơn dù trang chỉ hiển thị mã đơn và tổng tiền.
- **Kiểm tra quyền rải rác.** Mỗi method quản trị tự viết `if (!user.isAdmin()) throw ...`; một method mới quên dòng đó.

Cả ba đều cần một thứ đứng **trước** object thật, có cùng interface, để quyết định có gọi object thật hay không, và gọi khi nào.

### 1.2 Proxy là gì

**Proxy** là pattern cung cấp một object thay thế (**proxy**) cài đặt **cùng interface** với object thật (**real subject**), để **kiểm soát việc truy cập** tới object thật. Client không phân biệt được mình đang nói chuyện với proxy hay với object thật.

Hình dung thư ký của giám đốc: người gọi tưởng đang liên hệ giám đốc; thư ký quyết định chuyển máy, hẹn lại, hay tự trả lời câu hỏi đã có sẵn đáp án. Phép so sánh dừng ở chỗ: proxy phần mềm thường được **sinh tự động** lúc chạy, bạn không viết tay từng cái.

```text
 Client --> [Proxy: cùng interface] --(quyết định)--> Real subject
             cache? kiểm quyền? tải lười? gọi qua mạng?
```

### 1.3 Dùng để làm gì

| Loại proxy | Kiểm soát điều gì | Ví dụ |
|---|---|---|
| **Virtual proxy** | Trì hoãn tạo/tải object đắt tới khi thật sự dùng | Hibernate lazy entity |
| **Protection proxy** | Kiểm tra quyền trước khi gọi | `@PreAuthorize` của Spring Security |
| **Remote proxy** | Object ở máy khác; proxy lo mạng và tuần tự hoá | Feign client, gRPC stub |
| **Caching proxy** | Trả kết quả đã lưu, không gọi object thật | `@Cacheable` |
| **Smart reference** | Thêm việc quanh lời gọi: transaction, đếm tham chiếu | `@Transactional` |

### 1.4 Vì sao chọn Proxy (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Viết thẳng vào object thật | Rõ ràng | Trộn việc kiểm soát với nghiệp vụ, lặp lại | Một chỗ duy nhất |
| **Proxy viết tay** | Tường minh, dễ debug | Một class cho mỗi interface | Một hai interface |
| **Proxy sinh lúc chạy** (framework) | Một cơ chế cho mọi bean | Cơ chế ẩn, có bẫy riêng | Tính năng áp cho nhiều class |

**Khi nào không nên dùng:** kiểm soát chỉ cần ở một chỗ và không bao giờ lặp lại; một `if` trong method đó rõ hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Decorator pattern](decorator-pattern) (cấu trúc giống hệt, khác ý định).

- **Mục 2**: thuật ngữ.
- **Mục 3**: caching proxy, cách Java sinh proxy lúc chạy, Spring AOP và Hibernate lazy loading (có sơ đồ động).
- **Mục 4**: caching proxy viết tay và JDK dynamic proxy.
- **Mục 5**: bẫy: ép kiểu proxy, method `final`, tự gọi trong cùng class, entity proxy.
- **Mục 6–7**: so sánh và trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Subject** | Interface chung của proxy và object thật | `ShippingQuoteClient` |
| **Real subject** | Object làm việc thật | `GhnQuoteClient` |
| **Proxy** | Object đứng thay, kiểm soát truy cập | `CachingQuoteProxy` |
| **Dynamic proxy** | Lớp proxy sinh ra lúc chạy, không viết tay | `java.lang.reflect.Proxy` |
| **InvocationHandler** | Nơi mọi lời gọi tới JDK dynamic proxy đổ về | `(proxy, method, args) -> ...` |
| **Subclass proxy** | Proxy sinh bằng cách tạo lớp con của class thật | CGLIB (Spring), ByteBuddy (Hibernate) |
| **Self-invocation** | Method gọi method khác trong cùng object qua `this`, không đi qua proxy | `this.saveOrder()` |

**Mô hình tư duy:** mọi bẫy của Proxy đều xuất phát từ một câu hỏi: **lời gọi này có đi qua proxy không?** Không đi qua proxy thì không có cache, không có transaction, không có kiểm quyền.

## 3. Cơ chế hoạt động

### 3.1 Caching proxy: lần đầu gọi thật, lần sau trả từ cache

```flow
title: Caching proxy: chỉ gọi API khi chưa có trong cache
actors: CheckoutService, CachingQuoteProxy, Cache, GhnQuoteClient (thật)
CheckoutService -> CachingQuoteProxy: quote(Q1 -> Q7, 800 g) | CheckoutService tưởng đang gọi client thật.
CachingQuoteProxy -> Cache: get(Q1-Q7-1kg)
Cache --> CachingQuoteProxy: không có
CachingQuoteProxy -> GhnQuoteClient (thật): quote(...) | Proxy quyết định: lần này phải gọi thật, 300 ms.
GhnQuoteClient (thật) --> CachingQuoteProxy: 32.000
CachingQuoteProxy -> Cache: put(Q1-Q7-1kg, 32.000)
CachingQuoteProxy --> CheckoutService: 32.000
CheckoutService -> CachingQuoteProxy: quote(Q1 -> Q7, 950 g) | Request khác, cùng tuyến, cùng bậc cân.
CachingQuoteProxy -> Cache: get(Q1-Q7-1kg)
Cache --> CachingQuoteProxy: 32.000 | Không gọi API, không tốn phí, trả về ngay.
CachingQuoteProxy --> CheckoutService: 32.000
```

### 3.2 Java sinh proxy lúc chạy

Viết tay một proxy cho mỗi interface rất tốn công, nên Java có hai cách sinh proxy tự động:

```text
 JDK dynamic proxy                       Sinh lớp con (CGLIB, ByteBuddy)
 Proxy.newProxyInstance(loader,          class OrderService$$SpringCGLIB$$0
   [ShippingQuoteClient], handler)           extends OrderService
 mọi lời gọi -> handler.invoke(...)       override từng method -> interceptor
 Chỉ proxy được INTERFACE                 Proxy được CLASS
 Object tạo ra không phải lớp con         Không chặn được method final/private/
 của class thật                           static; không áp dụng cho class final
```

Từ Spring Boot 2.0, Spring AOP mặc định dùng proxy lớp con (`spring.aop.proxy-target-class=true`), kể cả khi bean có interface.

### 3.3 Spring AOP: `@Transactional` là một proxy

```flow
title: Lời gọi đi qua proxy của @Transactional
actors: Controller, OrderService (proxy CGLIB), TransactionInterceptor, OrderService (object thật)
Controller -> OrderService (proxy CGLIB): placeOrder(cart) | Bean được inject là proxy, không phải object thật.
OrderService (proxy CGLIB) -> TransactionInterceptor: invoke(...)
TransactionInterceptor -> TransactionInterceptor: mở transaction
TransactionInterceptor -> OrderService (object thật): placeOrder(cart) | Code nghiệp vụ của bạn.
OrderService (object thật) --> TransactionInterceptor: Order
TransactionInterceptor -> TransactionInterceptor: commit (hoặc rollback nếu RuntimeException)
TransactionInterceptor --> Controller: Order
note OrderService (object thật): this.saveAudit() gọi từ đây KHÔNG đi qua proxy
```

Dòng ghi chú cuối là bẫy self-invocation kinh điển; chi tiết và cách sửa ở bài [Spring AOP và proxy](spring-aop-proxy).

### 3.4 Hibernate lazy loading: virtual proxy

```flow
title: Virtual proxy của Hibernate và LazyInitializationException
actors: OrderController, OrderService, Customer (proxy Hibernate), Database
OrderController -> OrderService: getOrder(1001)
OrderService -> Database: SELECT * FROM orders WHERE id = 1001 | Quan hệ customer là LAZY: chưa truy vấn khách.
OrderService --> OrderController: Order, với customer là proxy rỗng | Proxy chỉ biết id khách hàng.
note OrderService: transaction và session đã đóng
OrderController -> Customer (proxy Hibernate): getName() | Lần đầu chạm vào dữ liệu thật.
Customer (proxy Hibernate) -x OrderController: LazyInitializationException: no Session | Proxy cần session để nạp dữ liệu nhưng session đã đóng.
```

Cách sửa thuộc chủ đề JPA: nạp sẵn những gì cần trong transaction (`JOIN FETCH`, `@EntityGraph`), hoặc trả DTO thay vì entity; không bật lại Open Session in View để "chữa cháy".

### 3.5 Bốn loại proxy và nơi chúng xuất hiện trong Spring

GoF phân loại proxy theo **lý do** đứng chặn trước object thật. Spring dùng cả bốn:

| Loại | Proxy làm gì | Ví dụ trong Spring và JPA |
|---|---|---|
| **Virtual** (ảo) | Hoãn việc tạo hoặc nạp object đắt tới lần dùng đầu | Entity lazy của Hibernate (mục 3.4); `@Lazy` trên điểm inject: Spring tiêm proxy, bean thật chỉ được tạo khi gọi lần đầu |
| **Protection** (bảo vệ) | Kiểm tra quyền trước khi cho gọi | `@PreAuthorize` của Spring Security (mục 4.4) |
| **Remote** (từ xa) | Đại diện cục bộ cho object ở máy khác; gọi method thành gửi request | HTTP interface của Spring 6 (mục 4.3), client OpenFeign, stub gRPC |
| **Smart reference / caching** | Thêm việc quanh mỗi lần truy cập: cache, đếm, log | `@Cacheable`, `@Transactional`, scoped proxy cho bean request scope |

Proxy và Decorator có cùng cấu trúc (cùng interface, bọc object thật); khác nhau ở ý định: decorator **thêm hành vi** do người lắp ráp chọn, proxy **kiểm soát truy cập** và thường do framework tạo ra mà client không hề biết.

### 3.6 Bên trong JDK dynamic proxy

`Proxy.newProxyInstance(loader, interfaces, handler)` sinh **lúc chạy** một class mới cài các interface được chỉ định, nạp nó bằng class loader truyền vào, và tạo một instance. Mỗi method của class sinh ra chỉ làm một việc: gọi `handler.invoke(proxy, method, args)`. Từ đó suy ra các hành vi đáng nhớ:

1. **Mọi lời gọi đều đi qua handler**, kể cả `equals`, `hashCode`, `toString`. Handler như ở mục 4.2 chuyển chúng sang object thật nên hoạt động bình thường; handler tự xử lý mà quên ba method này thì proxy dùng làm khoá `HashMap` sẽ hành xử lạ.
2. **Tham số đi qua mảng `Object[]`**: kiểu nguyên thuỷ bị đóng hộp, và có chi phí reflection (`Method.invoke`) ở mỗi lần gọi; không đáng kể với lời gọi mạng, đáng cân nhắc với method được gọi hàng triệu lần trong vòng lặp.
3. **Exception của object thật bị bọc** trong `InvocationTargetException`; handler phải ném lại `getCause()`, nếu không client nhận một exception lạ (hoặc `UndeclaredThrowableException` khi exception checked không được khai báo trong interface).
4. **Method `default` của interface** không tự chạy bản `default`: handler phải gọi `InvocationHandler.invokeDefault(...)` (Java 16+) nếu muốn hành vi đó.
5. **Proxy không phải lớp con của class thật**: ép kiểu proxy về class cài đặt (`(GhnQuoteClient) proxy`) ném `ClassCastException`. Đây là lý do Spring mặc định dùng proxy lớp con (mục 3.2).

## 4. Sử dụng trong thực tế

### 4.1 Caching proxy viết tay

Để ý proxy tự quyết định có gọi object thật hay không; client không biết có cache.

```java
public class CachingQuoteProxy implements ShippingQuoteClient {
    private final ShippingQuoteClient real;
    private final Cache<QuoteKey, Quote> cache = Caffeine.newBuilder()
        .maximumSize(50_000).expireAfterWrite(Duration.ofMinutes(30)).build();

    public CachingQuoteProxy(ShippingQuoteClient real) { this.real = real; }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        QuoteKey key = new QuoteKey(from.districtId(), to.districtId(), (weightGram + 499) / 500);
        return cache.get(key, k -> real.quote(from, to, weightGram));
    }
}
```

Cache có giới hạn kích thước và thời gian sống; một `ConcurrentHashMap` không giới hạn sẽ là rò rỉ bộ nhớ chậm. Bậc cân 500 g làm khoá cache trùng nhau nhiều hơn mà vẫn đúng với bảng giá theo bậc.

### 4.2 JDK dynamic proxy: một cơ chế cho mọi interface

Khi muốn cùng một hành vi (cảnh báo lời gọi chậm) cho nhiều interface, sinh proxy lúc chạy:

```java
public final class SlowCallProxy {
    @SuppressWarnings("unchecked")
    public static <T> T wrap(T target, Class<T> iface, Duration threshold) {
        InvocationHandler handler = (proxy, method, args) -> {
            long start = System.nanoTime();
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();                          // ném lại exception gốc
            } finally {
                long ms = (System.nanoTime() - start) / 1_000_000;
                if (ms > threshold.toMillis()) log.warn("{} chậm: {} ms", method.getName(), ms);
            }
        };
        return (T) Proxy.newProxyInstance(iface.getClassLoader(), new Class<?>[]{iface}, handler);
    }
}
```

`SlowCallProxy.wrap(client, ShippingQuoteClient.class, Duration.ofMillis(500))` trả về một object cài đặt `ShippingQuoteClient`. Phải gỡ `InvocationTargetException`, nếu không caller nhận exception bọc thay vì exception gốc. Đây chính là thứ Spring làm ở quy mô lớn.

### 4.3 Remote proxy: gọi API hãng vận chuyển như gọi method

Spring Framework 6 cho phép khai báo API HTTP bên ngoài thành một interface Java; Spring sinh remote proxy cài interface đó, biến mỗi lời gọi method thành một request HTTP:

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
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(client))
                .build()
                .createClient(GhnApi.class);                  // proxy JDK cài GhnApi
    }
}
```

Các điểm quyết định:

1. **Proxy che việc gọi mạng**, nên dễ quên rằng mỗi lời gọi có thể chậm hoặc lỗi. Đặt timeout trên `RestClient` (request factory) và bọc proxy bằng adapter của ShopNow (bài Adapter) để dịch lỗi HTTP thành exception nghiệp vụ, thay vì để `GhnApi` lan khắp code.
2. **Dùng `RestClient.Builder` do Spring Boot cung cấp** để proxy tự có metric và tracing của request HTTP (bài Auto-configuration, mục lùi lại).
3. Test proxy bằng một server HTTP giả (WireMock, MockWebServer) để kiểm tra đường dẫn, header và cách đọc JSON thật, vì đó là những thứ proxy sinh ra mà code của bạn không viết.

### 4.4 Protection proxy: kiểm tra quyền ở tầng service

Chỉ quản trị viên được hoàn tiền trên 5 triệu đồng. Thay vì rải `if (!user.isAdmin())` trong code, để proxy bảo vệ của Spring Security chặn lời gọi:

```java
@Configuration
@EnableMethodSecurity                                         // bật proxy kiểm tra quyền cho @PreAuthorize
class MethodSecurityConfig {}

@Service
public class RefundService {
    @PreAuthorize("hasRole('ADMIN') or #amount <= 5000000")
    public Refund refund(long orderId, long amount) { ... }
}
```

```java
@SpringBootTest
class RefundServiceSecurityTest {
    @Autowired RefundService refunds;

    @Test
    @WithMockUser(roles = "SUPPORT")
    void supportCannotRefundLargeAmounts() {
        assertThatThrownBy(() -> refunds.refund(1001, 8_000_000)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void adminCanRefundLargeAmounts() {
        assertThatCode(() -> refunds.refund(1001, 8_000_000)).doesNotThrowAnyException();
    }
}
```

Vì đây là proxy, quy tắc của mọi proxy Spring áp dụng: gọi `refund` từ **bên trong** `RefundService` (self-invocation) sẽ **bỏ qua** kiểm tra quyền, một lỗ hổng bảo mật chứ không chỉ là lỗi chức năng. Hai test trên khẳng định proxy thật sự đứng trước method; thêm test gọi qua method public khác của cùng class (nếu có) để bắt trường hợp đi vòng qua proxy.

## 5. Bẫy thường gặp và sự cố

### 5.1 Ép kiểu proxy về class cài đặt

- **Triệu chứng:** `ClassCastException: class jdk.proxy2.$Proxy45 cannot be cast to class GhnQuoteClient`.
- **Nguyên nhân:** JDK dynamic proxy chỉ cài đặt interface, không phải lớp con của class thật.
- **Cách sửa:** luôn làm việc qua interface; không ép kiểu bean.

### 5.2 Method `final`, `private`, `static` không bị chặn

- **Triệu chứng:** `@Transactional` hay `@Cacheable` trên một method im lặng không có tác dụng.
- **Nguyên nhân:** proxy lớp con không override được method `final`/`private`/`static`.
- **Cách phát hiện:** kiểm tra modifier; bật log debug của interceptor.
- **Cách sửa:** method cần proxy phải `public` (hoặc ít nhất không `final`/`private`); class không `final` (lưu ý: class Kotlin mặc định là `final`).

### 5.3 Self-invocation

- **Triệu chứng:** gọi `this.saveOrder()` từ method khác trong cùng class thì không có transaction.
- **Nguyên nhân:** `this` là object thật, không phải proxy.
- **Cách sửa:** tách method sang bean khác (ưu tiên), dùng `TransactionTemplate`, hoặc inject chính proxy.

### 5.4 `equals` và `getClass()` với entity proxy

- **Triệu chứng:** `order.getCustomer().equals(customer)` trả `false` dù cùng id; `HashSet` chứa trùng.
- **Nguyên nhân:** `getClass()` của proxy Hibernate là lớp con sinh ra (`Customer$HibernateProxy$...`), và field của proxy chưa được nạp nên đọc trực tiếp field trả về `null`.
- **Cách sửa:** trong `equals` dùng `instanceof` thay vì so `getClass()`, và đọc qua getter thay vì field; dùng `Hibernate.getClass(obj)` khi cần lớp thật.

:::pitfall Cache trong proxy không giới hạn
Một `Map` không giới hạn trong caching proxy là rò rỉ bộ nhớ chậm: mỗi khoá mới nằm lại mãi mãi. Luôn đặt kích thước tối đa và thời gian sống, và đo tỉ lệ cache hit.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Proxy | Decorator | Adapter |
|---|---|---|---|
| Ý định | Kiểm soát truy cập | Thêm hành vi | Làm khớp interface |
| Interface | Giữ nguyên | Giữ nguyên | Đổi |
| Object thật | Thường proxy tự tạo/định vị/nạp lười | Nhận từ ngoài qua constructor | Nhận từ ngoài |
| Hay được sinh tự động | Có (AOP, ORM, RPC) | Ít khi | Không |

| | JDK dynamic proxy | Proxy lớp con (CGLIB/ByteBuddy) |
|---|---|---|
| Proxy được | Interface | Class |
| Không chặn được | Method ngoài interface | Method `final`, `private`, `static`; class `final` |
| Ép kiểu về class thật | Lỗi | Được (là lớp con) |
| Mặc định trong Spring Boot | Không | Có (từ 2.0) |

## 7. Góc phỏng vấn

:::interview "Proxy pattern là gì, có những loại nào? JDK dynamic proxy và CGLIB khác nhau ra sao?"
Proxy đứng thay object thật, cùng interface, để kiểm soát truy cập: virtual (Hibernate lazy), protection (kiểm quyền), remote (Feign), caching (`@Cacheable`). JDK dynamic proxy sinh object cài đặt interface, mọi lời gọi vào một `InvocationHandler`, không ép kiểu về class thật được. CGLIB sinh lớp con, proxy được class nhưng không chặn method `final`/`private`/`static`; Spring Boot mặc định dùng cách này. Điểm cộng: nêu self-invocation bỏ qua proxy. Bị trừ điểm: nói JDK proxy proxy được mọi class.
:::

:::interview "Hibernate lazy loading dùng proxy thế nào? LazyInitializationException và bẫy equals với proxy?"
Quan hệ `LAZY` được thay bằng một virtual proxy (lớp con sinh lúc chạy) chỉ biết id; lần đầu gọi getter, proxy dùng session để nạp dữ liệu. Session đã đóng thì ném `LazyInitializationException`; sửa bằng `JOIN FETCH`/`@EntityGraph` hoặc trả DTO, không bật Open Session in View. Với `equals`: `getClass()` của proxy khác class thật và field chưa nạp, nên dùng `instanceof` và getter, hoặc `Hibernate.getClass()`.
:::

## Key takeaways

- Proxy đứng thay object thật, cùng interface, để kiểm soát truy cập: tải lười, kiểm quyền, gọi từ xa, cache.
- JDK dynamic proxy chỉ cho interface; proxy lớp con không chặn được method final, private, static.
- Mọi bẫy của Proxy quy về một câu hỏi: lời gọi có đi qua proxy không; self-invocation thì không.
- Hibernate lazy là virtual proxy: chạm dữ liệu sau khi session đóng sẽ ném LazyInitializationException.
- Cache trong proxy phải có giới hạn kích thước và thời gian sống.
