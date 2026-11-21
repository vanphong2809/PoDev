---
id: art-decorator-pattern
slug: decorator-pattern
title: "Decorator pattern: thêm hành vi bằng cách bọc, xếp chồng được"
summary: "Decorator thêm log, metric, retry, cache quanh một object mà không sửa nó: cấu trúc cùng interface, thứ tự lắp thay đổi hành vi, ví dụ java.io, lắp ráp trong Spring, và khác Proxy ở ý định."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 17
tags: [decorator, structural, wrapper, composition, java-io, retry, metrics]
updatedAt: 2026-11-13
relatedQuestions: [q-design-pattern-41, q-design-pattern-04]
relatedArticles: [adapter-pattern, proxy-pattern, chain-of-responsibility-pattern, strategy-pattern, composite-pattern]
---

Đội muốn đo thời gian, ghi log và tự thử lại cho mọi lời gọi tới API hãng vận chuyển. Viết thẳng vào từng client thì mỗi client một kiểu; kế thừa thì cần một lớp con cho mỗi tổ hợp tính năng. Decorator là pattern thêm hành vi bằng cách **bọc** object trong một object khác **cùng interface**, và các lớp bọc xếp chồng lên nhau theo thứ tự bạn chọn. Phỏng vấn Middle và Senior hay hỏi Decorator trong câu so sánh với Proxy; người trả lời tốt biết rằng **thứ tự lắp thay đổi hành vi**.

## 1. Tổng quan: Decorator là gì và tại sao cần

Mục này trả lời: thêm tính năng phụ vào một object có những cách nào, và vì sao bọc tốt hơn kế thừa.

### 1.1 Vấn đề cần giải quyết

**ShopNow** gọi API của ba hãng vận chuyển để lấy báo giá. Đội vận hành cần ba thứ cho mọi lời gọi: metric thời gian, log khi chậm, và tự thử lại khi timeout. Phiên bản đầu viết vòng retry và đoạn đo thời gian **bên trong** từng client: ba bản chép, mỗi bản một kiểu tag metric, một bản quên giới hạn số lần thử và từng gọi một API 40 lần trong một request.

Thử dùng kế thừa (`RetryingGhnClient extends GhnClient`) thì gặp bùng nổ lớp con: 3 hãng × các tổ hợp {metric, log, retry} là hàng chục class, và không đổi được tổ hợp lúc chạy.

### 1.2 Decorator là gì

**Decorator** là pattern bọc một object (**component**) trong một object khác **cài đặt cùng interface**, để thêm hành vi trước và/hoặc sau khi chuyển lời gọi vào object bên trong. Vì cùng interface, decorator có thể bọc một decorator khác, tạo thành chuỗi.

Hình dung ốp lưng điện thoại: điện thoại vẫn dùng như cũ, ốp có pin dự phòng thêm thời lượng, ốp chống nước thêm khả năng chống nước; bạn chọn lắp ốp nào và theo thứ tự nào. Phép so sánh dừng ở chỗ: trong code, thứ tự các lớp bọc làm hành vi **khác nhau**, ví dụ đo thời gian bên ngoài hay bên trong vòng thử lại.

```text
 client -> MeteredQuoteClient -> RetryingQuoteClient -> GhnQuoteClient -> API GHN
           (đo thời gian)         (thử lại khi timeout)   (gọi HTTP thật)
           cùng interface ShippingQuoteClient ở mọi tầng
```

### 1.3 Dùng để làm gì

- Tính năng cắt ngang cho một vài client: log, metric, retry, cache, timeout, nén, mã hoá.
- Thêm khả năng cho luồng dữ liệu. Trong JDK: `BufferedInputStream`, `GZIPInputStream`, `DataInputStream` đều là decorator của `InputStream`; `Collections.unmodifiableList`, `Collections.synchronizedList` bọc một `List`.
- Trong Spring: `HttpServletRequestWrapper`, `BeanPostProcessor` bọc bean; các thư viện như Resilience4j dùng ý tưởng decorator cho retry và circuit breaker.

### 1.4 Vì sao chọn Decorator (và khi nào không)

| Cách làm | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Viết thẳng vào từng class | Không thêm tầng | Lặp lại, không thống nhất | Một class duy nhất |
| Kế thừa cho mỗi tổ hợp | Quen thuộc | Bùng nổ lớp con, không đổi lúc chạy | Gần như không bao giờ |
| **Decorator** | Mỗi tính năng một class; tổ hợp tuỳ ý; lắp lúc khởi động | Stack trace dài hơn; thứ tự phải có chủ đích | Vài client cần vài tính năng phụ |
| AOP của framework | Áp dụng hàng loạt, không viết lớp bọc | Cơ chế ẩn, có bẫy (self-invocation) | Hàng chục class cùng một tính năng |

**Khi nào không nên dùng:** tính năng cắt ngang cho hàng chục class (transaction, bảo mật): dùng AOP; interface có rất nhiều method mà decorator chỉ quan tâm một: mỗi decorator phải chuyển tiếp mọi method, rất dài.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Adapter pattern](adapter-pattern), [Strategy pattern](strategy-pattern) (composition qua interface).

- **Mục 2**: thuật ngữ.
- **Mục 3**: một lời gọi đi qua chuỗi decorator; thứ tự lắp thay đổi hành vi; `java.io` (có sơ đồ động).
- **Mục 4**: decorator retry, metric và lắp ráp trong Spring.
- **Mục 5–6**: bẫy và so sánh với Proxy, Adapter, Chain of Responsibility.
- **Mục 7**: trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Component** | Interface chung của object gốc và các decorator | `ShippingQuoteClient` |
| **Concrete component** | Object gốc làm việc thật | `GhnQuoteClient` |
| **Decorator** | Class cùng interface, giữ một component bên trong và thêm hành vi | `RetryingQuoteClient` |
| **Delegate / inner** | Object bên trong mà decorator chuyển lời gọi tới | field `inner` |
| **Cross-cutting concern** | Tính năng cắt ngang nhiều class | Log, metric, retry |
| **Lắp ráp (composition root)** | Nơi duy nhất quyết định chuỗi decorator | Lớp `@Configuration` |

**Mô hình tư duy:** chuỗi decorator giống củ hành: lời gọi đi từ lớp ngoài vào lõi, kết quả đi từ lõi ra ngoài. Mỗi lớp thấy được những gì ở **bên trong** nó, không thấy lớp bên ngoài.

## 3. Cơ chế hoạt động

### 3.1 Một lời gọi đi qua chuỗi

Sơ đồ dưới đây theo một lời gọi khi lần thử đầu tới hãng vận chuyển bị timeout:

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

### 3.2 Thứ tự lắp thay đổi hành vi

Đảo hai lớp bọc (retry ở ngoài, metric ở trong) và metric đo **từng lần thử** thay vì thời gian người dùng thực sự chờ:

```flow
title: Đảo thứ tự: retry bọc ngoài metric
actors: OrderService, RetryingQuoteClient, MeteredQuoteClient, GhnQuoteClient
OrderService -> RetryingQuoteClient: quote(...)
RetryingQuoteClient -> MeteredQuoteClient: quote(...) lần 1
MeteredQuoteClient -> GhnQuoteClient: quote(...)
GhnQuoteClient -x MeteredQuoteClient: timeout sau 2 giây
MeteredQuoteClient -x RetryingQuoteClient: ghi Timer 2 giây, outcome=error | Metric ghi một lần thất bại.
RetryingQuoteClient -> MeteredQuoteClient: quote(...) lần 2
MeteredQuoteClient -> GhnQuoteClient: quote(...)
GhnQuoteClient --> MeteredQuoteClient: Quote sau 200 ms
MeteredQuoteClient --> RetryingQuoteClient: ghi Timer 200 ms, outcome=success
RetryingQuoteClient --> OrderService: Quote | Người dùng chờ 2,2 giây, nhưng không metric nào ghi con số đó.
```

Không thứ tự nào "đúng" tuyệt đối; cả hai đều có ích (thời gian người dùng chờ và tỉ lệ lỗi từng lần thử). Điều quan trọng là thứ tự **có chủ đích** và được ghi lại.

### 3.3 Decorator trong `java.io`

```flow
title: BufferedInputStream bọc FileInputStream: giảm số lần gọi hệ điều hành
actors: Code đọc file, BufferedInputStream, FileInputStream, Hệ điều hành
Code đọc file -> BufferedInputStream: read() | Đọc từng byte, 10.000 lần.
BufferedInputStream -> FileInputStream: read(buf, 0, 8192) | Bộ đệm rỗng: đọc một khối 8 KB.
FileInputStream -> Hệ điều hành: system call read
Hệ điều hành --> FileInputStream: 8.192 byte
BufferedInputStream --> Code đọc file: 1 byte từ bộ đệm
Code đọc file -> BufferedInputStream: read() x 8.191 lần tiếp | Trả từ bộ đệm, không chạm hệ điều hành.
note: 10.000 lần read() chỉ tốn 2 system call thay vì 10.000
```

Đóng lớp ngoài cùng (`BufferedInputStream.close()`) sẽ đóng cả lớp bên trong; đây là quy ước chung của decorator trong `java.io`.

### 3.4 Những gì decorator làm mất, và cách tránh

Decorator là một object **khác** đứng thay object gốc. Điều đó có ba hệ quả:

1. **Danh tính và kiểu cụ thể bị che.** `client instanceof GhnQuoteClient` trả `false` khi `client` đã được bọc; `client == real` cũng `false`. Code dựa vào kiểu cụ thể hoặc ép kiểu sẽ hỏng ngay khi có thêm một lớp bọc. Nơi dùng chỉ nên dựa vào interface.
2. **Interface nhiều method nghĩa là nhiều code chuyển tiếp.** Interface có 12 method thì decorator chỉ muốn đổi một method vẫn phải viết 11 method chỉ để gọi `inner`. Cách giảm lặp là một lớp cơ sở "chuyển tiếp mọi thứ" (thư viện Guava có các class `Forwarding...` cho collection), decorator cụ thể kế thừa nó và chỉ override method cần đổi.
3. **Method `default` có thể làm mất tối ưu của object gốc.** Interface có `default List<Quote> quoteAll(...)` gọi `quote` trong vòng lặp; class gốc override `quoteAll` bằng một lời gọi API theo lô. Decorator không override `quoteAll` sẽ chạy bản `default` trên chính nó: lặp gọi `quote` từng cái, đi qua retry và metric từng lần, và **không bao giờ** dùng tới bản theo lô của class gốc. Decorator phải chuyển tiếp mọi method, kể cả method `default`.

### 3.5 Decorator, Proxy và AOP của Spring

Proxy do Spring sinh cho `@Transactional`, `@Cacheable`, `@Retryable` về bản chất là decorator được **sinh tự động**: cùng interface (hoặc cùng class), bọc object thật, thêm hành vi trước và sau (bài AOP và proxy). Khác biệt so với decorator viết tay:

| | Decorator viết tay | Proxy/AOP của Spring |
|---|---|---|
| Áp dụng cho | Đúng object được bọc trong cấu hình | Mọi bean khớp pointcut hoặc có annotation |
| Thứ tự | Đọc thẳng trong code lắp ráp (mục 4.3) | Theo `@Order`, dễ bị mơ hồ |
| Lời gọi nội bộ (`this.method()`) | Không đi qua decorator (giống proxy) | Không đi qua proxy |
| Hợp với | Hành vi riêng của một client (retry cho hãng vận chuyển) | Hành vi cắt ngang nhiều bean (transaction, log) |

JDK cũng có decorator quen thuộc: `Collections.unmodifiableList(list)` (chặn sửa), `Collections.synchronizedList(list)` (thêm khoá quanh mọi method), các lớp `java.io` ở mục 3.3. Tất cả đều cùng interface với object được bọc, và đều là **lớp bọc** chứ không phải bản sao: sửa list gốc thì lớp bọc thấy ngay.

## 4. Sử dụng trong thực tế

### 4.1 Decorator retry

Mỗi decorator làm đúng một việc. Để ý decorator chỉ thử lại lỗi tạm thời, và chỉ dùng cho thao tác **chỉ đọc** (lấy báo giá); thao tác trừ tiền cần idempotency key trước khi được thử lại.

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

### 4.2 Decorator metric

```java
public class MeteredQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner; private final MeterRegistry registry; private final String carrier;

    public MeteredQuoteClient(ShippingQuoteClient inner, MeterRegistry registry, String carrier) {
        this.inner = inner; this.registry = registry; this.carrier = carrier;
    }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        Timer.Sample sample = Timer.start(registry);
        String outcome = "success";
        try {
            return inner.quote(from, to, weightGram);
        } catch (RuntimeException e) {
            outcome = "error";
            throw e;
        } finally {
            sample.stop(registry.timer("carrier.quote", "carrier", carrier, "outcome", outcome));
        }
    }
}
```

### 4.3 Lắp ráp ở một chỗ

Thứ tự nằm trong một lớp cấu hình duy nhất, có chú thích lý do:

```java
@Configuration
class ShippingClientConfig {
    @Bean
    ShippingQuoteClient ghnQuoteClient(RestClient ghnRestClient, MeterRegistry registry) {
        ShippingQuoteClient real = new GhnQuoteClient(ghnRestClient);
        // metric bọc ngoài retry: đo thời gian người dùng thật sự chờ, kể cả các lần thử lại
        return new MeteredQuoteClient(new RetryingQuoteClient(real, 3), registry, "ghn");
    }
}
```

Nơi dùng inject `ShippingQuoteClient` mà không biết có hai lớp bọc. Muốn bỏ retry trong môi trường test, chỉ sửa cấu hình. Thêm hãng vận chuyển thứ tư là thêm một `@Bean` với cùng chuỗi decorator, không chép code đo thời gian.

### 4.4 Thêm decorator cache vào chuỗi

Phí vận chuyển giữa hai quận với cùng mức cân nặng không đổi trong vài phút, nhưng trang giỏ hàng gọi báo giá liên tục. Thêm một decorator cache, không sửa decorator nào đã có:

```java
public class CachingQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner;
    private final Cache<QuoteKey, Quote> cache = Caffeine.newBuilder()
            .maximumSize(50_000)
            .expireAfterWrite(Duration.ofMinutes(5))
            .build();

    public CachingQuoteClient(ShippingQuoteClient inner) { this.inner = inner; }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        QuoteKey key = new QuoteKey(from.districtCode(), to.districtCode(), weightBucket(weightGram));
        return cache.get(key, k -> inner.quote(from, to, weightGram));   // trượt cache mới gọi tầng trong
    }

    private static int weightBucket(int gram) { return (gram + 499) / 500; }   // làm tròn lên mỗi 500 g
}

// Lắp ráp: metric > cache > retry > client thật
return new MeteredQuoteClient(new CachingQuoteClient(new RetryingQuoteClient(real, 3)), registry, "ghn");
```

Các điểm quyết định:

1. **Khoá cache theo quận và bậc cân nặng**, không theo địa chỉ đầy đủ và cân nặng chính xác: hãng vận chuyển tính phí theo các bậc đó, và khoá thô hơn cho tỉ lệ trúng cao hơn. Khoá sai mức (theo cân nặng chính xác tới gram) làm cache gần như vô dụng.
2. **Cache nằm trong metric**: metric phản ánh thời gian người dùng thật sự chờ, kể cả các lần trúng cache rất nhanh. Muốn biết tỉ lệ trúng, bật `recordStats()` của Caffeine.
3. **Cache nằm ngoài retry**: chỉ kết quả **thành công** cuối cùng được lưu; lần thử thất bại không bao giờ vào cache. Đặt cache bên trong retry thì retry không còn tác dụng với khoá đã có trong cache, điều này cũng chấp nhận được, nhưng thứ tự như trên dễ suy luận hơn.
4. **Exception không được cache**: `cache.get` ném lại lỗi của hàm tải và không lưu gì, nên lần gọi sau thử lại.

### 4.5 Test từng decorator với tầng trong giả

Mỗi decorator test riêng bằng một object giả cài cùng interface, không cần hãng vận chuyển thật:

```java
class RetryingQuoteClientTest {

    @Test
    void retriesTimeoutsThenGivesUp() {
        ShippingQuoteClient alwaysTimeout = mock(ShippingQuoteClient.class);
        when(alwaysTimeout.quote(any(), any(), anyInt())).thenThrow(new CarrierTimeoutException("ghn"));

        ShippingQuoteClient client = new RetryingQuoteClient(alwaysTimeout, 3);

        assertThatThrownBy(() -> client.quote(HN, HCM, 1200)).isInstanceOf(CarrierTimeoutException.class);
        verify(alwaysTimeout, times(3)).quote(any(), any(), anyInt());   // đúng 3 lần, không hơn
    }

    @Test
    void doesNotRetryBusinessErrors() {
        ShippingQuoteClient unsupported = mock(ShippingQuoteClient.class);
        when(unsupported.quote(any(), any(), anyInt())).thenThrow(new RouteNotSupportedException());

        assertThatThrownBy(() -> new RetryingQuoteClient(unsupported, 3).quote(HN, ISLAND, 1200))
                .isInstanceOf(RouteNotSupportedException.class);
        verify(unsupported, times(1)).quote(any(), any(), anyInt());     // lỗi nghiệp vụ: không thử lại
    }
}
```

Test thứ hai bảo vệ một quyết định quan trọng: chỉ lỗi **tạm thời** mới đáng thử lại. Thêm một test cho chuỗi đã lắp ở mục 4.3 (với tầng trong giả) khẳng định thứ tự: tầng trong timeout một lần rồi thành công, timer `carrier.quote` ghi **một** lần với `outcome=success`, đúng như sơ đồ 3.1.

## 5. Bẫy thường gặp và sự cố

### 5.1 Lắp sai thứ tự

- **Triệu chứng:** metric báo 200 ms trong khi người dùng chờ 3 giây; cache lưu cả kết quả lỗi.
- **Nguyên nhân:** retry bọc ngoài metric (mục 3.2); cache đặt bên trong retry.
- **Cách phát hiện:** vẽ lại chuỗi từ lớp cấu hình; test trường hợp "lỗi rồi thành công ở lần thử hai".
- **Cách sửa:** lắp ở một chỗ, thứ tự có chủ đích (thường: metric → cache → retry → client thật), ghi chú lý do.

### 5.2 Decorator quên chuyển tiếp method

- **Triệu chứng:** method `cancel()` của client gọi qua chuỗi decorator thì không làm gì.
- **Nguyên nhân:** interface có nhiều method; decorator chỉ viết lại method nó quan tâm, các method khác có thân rỗng hoặc `default` của interface.
- **Cách sửa:** decorator phải chuyển tiếp **mọi** method; với interface lớn, tạo lớp cơ sở `ForwardingQuoteClient` chuyển tiếp sẵn, decorator chỉ override phần cần.

### 5.3 Retry thao tác không idempotent

- **Triệu chứng:** khách bị trừ tiền hai lần.
- **Nguyên nhân:** gắn decorator retry cho client thanh toán; lần thử đầu thực ra đã thành công nhưng phản hồi bị mất.
- **Cách sửa:** chỉ retry thao tác idempotent; thao tác có tác dụng phụ cần idempotency key và phía nhận phải chống trùng.

:::pitfall Chuỗi decorator quá dài
Bảy lớp bọc làm stack trace dài, khó biết lỗi phát sinh ở lớp nào, và mỗi lớp thêm một chút chi phí. Khi một tính năng phải áp cho rất nhiều class, chuyển sang AOP hoặc thư viện chuyên dụng thay vì viết thêm decorator.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Decorator | Proxy | Adapter | Chain of Responsibility |
|---|---|---|---|---|
| Ý định | **Thêm** hành vi | **Kiểm soát** truy cập | Làm khớp interface | Chuyền yêu cầu qua các handler |
| Interface | Giữ nguyên | Giữ nguyên | Đổi | Interface handler riêng |
| Ai tạo object bên trong | Người lắp ráp, từ ngoài | Thường proxy tự tạo/định vị | Thường inject | Danh sách handler |
| Xếp chồng | Có, đó là mục đích | Ít khi | Không | Có |

```text
Thêm log/metric/retry cho vài client, cần xếp chồng?  -> Decorator
Cùng một tính năng cho hàng chục class?               -> AOP của framework
Kiểm soát khi nào/ai được gọi object thật?            -> Proxy
Interface không khớp?                                 -> Adapter
Biến đổi đơn giản không trạng thái?                   -> ghép hàm (Function.andThen)
```

## 7. Góc phỏng vấn

:::interview "Decorator là gì? Vì sao dùng Decorator thay vì kế thừa khi cần thêm log, retry, cache?"
Decorator bọc một object trong object cùng interface, thêm hành vi rồi chuyển lời gọi vào trong; các decorator xếp chồng được. Kế thừa cần một lớp con cho mỗi tổ hợp tính năng (bùng nổ lớp con) và cố định lúc biên dịch; decorator cho tổ hợp tuỳ ý, lắp ở một chỗ lúc khởi động. Thứ tự lắp thay đổi hành vi (metric ngoài hay trong retry). Ví dụ: `BufferedInputStream`. Bị trừ điểm: không biết thứ tự quan trọng.
:::

:::interview "Decorator và Proxy giống và khác nhau thế nào?"
Cùng interface, cùng bọc một object. Decorator thêm hành vi, do client lắp từ ngoài, xếp chồng được. Proxy kiểm soát truy cập (lazy load, kiểm quyền, gọi từ xa, cache), thường tự tạo hoặc định vị object thật. Ranh giới đôi khi mờ (`@Cacheable` là proxy về cơ chế nhưng giống decorator về hiệu quả), nên trả lời bằng ý định. Bị trừ điểm: "giống hệt nhau".
:::

## Key takeaways

- Decorator bọc object trong object cùng interface để thêm hành vi; các decorator xếp chồng được.
- Thứ tự lắp thay đổi hành vi; lắp ở một chỗ và ghi rõ lý do.
- Decorator thay cho kế thừa khi cần tổ hợp tính năng, tránh bùng nổ lớp con.
- Decorator phải chuyển tiếp mọi method; chỉ retry thao tác idempotent.
- Cùng tính năng cho hàng chục class thì dùng AOP; Decorator hợp cho vài client.
