---
id: art-decorator-pattern
slug: decorator-pattern
title: "Decorator pattern: thêm hành vi bằng cách bọc, xếp chồng được"
summary: "Cách dùng Decorator thêm metric, cache, retry quanh client gọi API mà không bùng nổ lớp con: tầm quan trọng của thứ tự bọc, lắp ráp trong Spring Boot, so sánh thực chiến với Proxy/Spring AOP và unit test."
topic: design-pattern
subtopic: "Structural"
level: intermediate
readTimeMin: 18
tags: [decorator, structural, wrapper, composition, java-io, retry, metrics]
updatedAt: 2026-12-12
relatedQuestions: [q-design-pattern-41, q-design-pattern-04]
relatedArticles: [adapter-pattern, proxy-pattern, chain-of-responsibility-pattern, strategy-pattern, composite-pattern]
---

Đội vận hành yêu cầu bổ sung đo latency, cache 5 phút và tự retry khi timeout cho 3 client gọi API hãng vận chuyển. Viết tay vào từng client thì mỗi ông một kiểu, từng có lỗi quên chặn số lần thử lại khiến một request bắn 40 lần; còn dùng kế thừa thì sinh ra hàng chục lớp tổ hợp `RetryingMeteredCachedGhnClient`. **Decorator** giải quyết gọn bài toán này bằng cách bọc các tính năng độc lập quanh cùng một interface — nhưng chỉ khi bạn kiểm soát đúng **thứ tự xếp chồng** và biết lúc nào nên giao việc cho Spring AOP.

*(Đã quen cấu trúc `BufferedInputStream` bọc `FileInputStream`? Bạn có thể đi thẳng xuống Mục 2–3 để xem tác động của thứ tự lắp metric/cache/retry, so sánh Decorator viết tay với Spring AOP/Proxy và Checklist Review PR.)*

## 1. Bài toán thực tế và bản chất của Decorator

### 1.1 Nỗi đau khi nhồi tính năng cắt ngang vào từng client

**ShopNow** gọi API của GHN, GHTK và ViettelPost để lấy báo giá vận chuyển. Phiên bản đầu viết thẳng đo thời gian và vòng lặp retry bên trong từng class client:

```java
// TRƯỚC KHI DÙNG DECORATOR: logic gọi HTTP trộn lẫn metric, cache và retry
public class GhnQuoteClient implements ShippingQuoteClient {
    private final RestClient http;
    private final MeterRegistry registry;

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        Timer.Sample sample = Timer.start(registry);
        try {
            for (int attempt = 1; ; attempt++) {
                try {
                    return http.post().uri("/fee").body(...).retrieve().body(Quote.class);
                } catch (CarrierTimeoutException e) {
                    if (attempt >= 3) throw e;
                }
            }
        } finally {
            sample.stop(registry.timer("carrier.quote", "carrier", "ghn"));
        }
    }
}
```

Ba hãng vận chuyển là ba bản copy-paste lệch nhau: bản GHN gắn tag `carrier`, bản GHTK quên ghi `outcome=error`, bản ViettelPost từng quên điều kiện dừng retry. Nếu thử tách bằng kế thừa (`RetryingGhnClient extends GhnClient`), 3 hãng × các tổ hợp `{metric, cache, retry}` sẽ bùng nổ thành hàng chục lớp con và không thể tắt riêng retry trong môi trường integration test.

### 1.2 Bản chất và mô hình tư duy

**Decorator** bọc một object (**Component**) bên trong một object khác cài đặt **cùng interface**, nhằm thêm hành vi trước và/hoặc sau khi chuyển lời gọi vào lõi bên trong (**delegate/inner**). Vì cùng interface, các decorator xếp chồng lên nhau như những lớp vỏ củ hành: mỗi lớp chỉ nhìn thấy phần bên trong nó và hoàn toàn không biết có gì bọc ngoài nó.

```text
  OrderService
       |
       v (cùng interface ShippingQuoteClient ở mọi lớp)
  [ MeteredQuoteClient ]      -> đo tổng thời gian chờ của người dùng
       |
  [ CachingQuoteClient ]      -> trượt cache mới đi tiếp vào trong
       |
  [ RetryingQuoteClient ]     -> thử lại tối đa 3 lần khi timeout
       |
  [ GhnQuoteClient ]          -> chỉ lo đúng việc gọi HTTP GHN
```

Trong Java và Spring, bạn đã dùng Decorator suốt từ ngày đầu đi làm:

- **`java.io`:** `new BufferedInputStream(new GZIPInputStream(new FileInputStream(file)))` — mỗi lớp bọc thêm bộ đệm hoặc giải nén trên cùng kiểu `InputStream`. Ví dụ `BufferedInputStream` đọc trước khối 8 KB giúp 10.000 lần gọi `read()` từng byte chỉ tốn 2 system call thay vì 10.000.
- **JDK Collections:** `Collections.unmodifiableList(list)` và `Collections.synchronizedList(list)` trả về lớp bọc cùng interface `List` (nhớ rằng chúng là **view bọc trực tiếp** chứ không sao chép; sửa list gốc thì lớp bọc thấy ngay).
- **Servlet / Spring:** `HttpServletRequestWrapper` bọc request HTTP; Resilience4j xây các decorator cho retry, circuit breaker, bulkhead.

## 2. Xếp chồng Metric, Cache, Retry và bẫy thứ tự lắp

Điểm phân biệt lập trình viên hiểu hời hợt với Senior khi nói về Decorator là **thứ tự bọc làm thay đổi hoàn toàn hành vi runtime**.

### 2.1 Thứ tự bọc quyết định con số bạn thấy trên dashboard

Khi đặt **Metric bọc ngoài Retry** (`Metered → Retrying → Ghn`), một lời gọi bị timeout lần đầu rồi thành công ở lần thứ hai sẽ cho ra một bản ghi thời gian phản ánh đúng thời gian người dùng phải chờ:

```flow
title: Metric bọc ngoài Retry: đo tổng thời gian người dùng chờ
actors: OrderService, MeteredQuoteClient, RetryingQuoteClient, GhnQuoteClient
OrderService -> MeteredQuoteClient: quote(from, to, weight) | Chỉ biết interface ShippingQuoteClient.
MeteredQuoteClient -> RetryingQuoteClient: quote(...) | Bắt đầu bấm giờ.
RetryingQuoteClient -> GhnQuoteClient: quote(...) lần 1
GhnQuoteClient -x RetryingQuoteClient: CarrierTimeoutException (2 giây)
RetryingQuoteClient -> GhnQuoteClient: quote(...) lần 2 | Tự thử lại, tầng ngoài không bị lỗi.
GhnQuoteClient --> RetryingQuoteClient: Quote (200 ms)
RetryingQuoteClient --> MeteredQuoteClient: Quote
MeteredQuoteClient --> OrderService: Quote | Ghi 1 Timer = 2,2 giây, outcome=success.
```

Nhưng nếu bạn **đảo ngược** thứ tự (`Retrying → Metered → Ghn`), dashboard metric sẽ nói dối về trải nghiệm người dùng:

```flow
title: Đảo thứ tự (Retry bọc ngoài Metric): mất tổng thời gian chờ
actors: OrderService, RetryingQuoteClient, MeteredQuoteClient, GhnQuoteClient
OrderService -> RetryingQuoteClient: quote(...)
RetryingQuoteClient -> MeteredQuoteClient: quote(...) lần 1
MeteredQuoteClient -> GhnQuoteClient: quote(...)
GhnQuoteClient -x MeteredQuoteClient: timeout sau 2 giây
MeteredQuoteClient -x RetryingQuoteClient: ghi Timer 2s, outcome=error
RetryingQuoteClient -> MeteredQuoteClient: quote(...) lần 2
MeteredQuoteClient -> GhnQuoteClient: quote(...)
GhnQuoteClient --> MeteredQuoteClient: Quote sau 200 ms
MeteredQuoteClient --> RetryingQuoteClient: ghi Timer 200ms, outcome=success
RetryingQuoteClient --> OrderService: Quote | Khách chờ 2,2 giây nhưng không metric nào ghi 2,2s.
```

Không thứ tự nào sai tuyệt đối (đo từng lần thử hữu ích để theo dõi SLA của đối tác GHN, còn đo ngoài cùng phản ánh trải nghiệm khách hàng). Điều cốt lõi là **thứ tự phải có chủ đích, lắp tại một chỗ duy nhất và có chú thích rõ ràng**.

### 2.2 Refactor thực tế trong Java 21 / Spring Boot 3

Tách mỗi tính năng cắt ngang thành đúng một class gọn gàng, tuân thủ SRP. Đầu tiên là interface chung và `RetryingQuoteClient` (chỉ thử lại **lỗi tạm thời** trên thao tác **chỉ đọc / idempotent**):

```java
public interface ShippingQuoteClient {
    Quote quote(Address from, Address to, int weightGram);
}

public class RetryingQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner;
    private final int maxAttempts;

    public RetryingQuoteClient(ShippingQuoteClient inner, int maxAttempts) {
        this.inner = inner;
        this.maxAttempts = maxAttempts;
    }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        for (int attempt = 1; ; attempt++) {
            try {
                return inner.quote(from, to, weightGram);
            } catch (CarrierTimeoutException e) {
                if (attempt >= maxAttempts) {
                    throw e; // hết lượt: giữ nguyên lỗi gốc
                }
            }
        }
    }
}
```

Tiếp theo là `MeteredQuoteClient` (đo thời gian kèm outcome) và `CachingQuoteClient` (dùng Caffeine có giới hạn dung lượng và gom bậc cân 500 g để tăng tỉ lệ cache hit):

```java
public class MeteredQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner;
    private final MeterRegistry registry;
    private final String carrier;

    public MeteredQuoteClient(
        ShippingQuoteClient inner,
        MeterRegistry registry,
        String carrier
    ) {
        this.inner = inner;
        this.registry = registry;
        this.carrier = carrier;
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
            sample.stop(registry.timer(
                "carrier.quote", "carrier", carrier, "outcome", outcome
            ));
        }
    }
}
```

```java
public class CachingQuoteClient implements ShippingQuoteClient {
    private final ShippingQuoteClient inner;
    private final Cache<QuoteKey, Quote> cache = Caffeine.newBuilder()
        .maximumSize(50_000)
        .expireAfterWrite(Duration.ofMinutes(5))
        .build();

    public CachingQuoteClient(ShippingQuoteClient inner) {
        this.inner = inner;
    }

    @Override
    public Quote quote(Address from, Address to, int weightGram) {
        int bucket = (weightGram + 499) / 500; // làm tròn lên bậc 500g
        QuoteKey key = new QuoteKey(from.districtCode(), to.districtCode(), bucket);
        // Trượt cache mới gọi vào trong; exception không bị lưu vào cache
        return cache.get(key, k -> inner.quote(from, to, weightGram));
    }
}
```

Toàn bộ việc xếp chồng nằm tập trung ở một **composition root** (`@Configuration`) duy nhất. Lưu ý không gắn `@Component` lên các class decorator để tránh Spring tự động tạo bean bị mơ hồ (ambiguous bean):

```java
@Configuration
class ShippingClientConfig {
    @Bean
    ShippingQuoteClient ghnQuoteClient(
        RestClient ghnRestClient,
        MeterRegistry registry
    ) {
        ShippingQuoteClient real = new GhnQuoteClient(ghnRestClient);
        // Thứ tự có chủ đích: Metric -> Cache -> Retry -> HTTP thật
        // Cache ngoài Retry để không lưu lỗi và không retry khi đã có cache
        ShippingQuoteClient withRetry = new RetryingQuoteClient(real, 3);
        ShippingQuoteClient withCache = new CachingQuoteClient(withRetry);
        return new MeteredQuoteClient(withCache, registry, "ghn");
    }
}
```

### 2.3 Unit test từng decorator và test luôn thứ tự chuỗi

Mỗi decorator test cực nhanh với một mock cùng interface, cộng thêm một test bảo vệ đúng thứ tự lắp ráp:

```java
class ShippingQuoteDecoratorTest {
    @Test
    void retriesTimeoutUpToLimitButNeverRetriesBusinessError() {
        ShippingQuoteClient inner = mock(ShippingQuoteClient.class);
        when(inner.quote(any(), any(), anyInt()))
            .thenThrow(new RouteNotSupportedException());

        ShippingQuoteClient client = new RetryingQuoteClient(inner, 3);

        assertThatThrownBy(() -> client.quote(HN, ISLAND, 1_200))
            .isInstanceOf(RouteNotSupportedException.class);
        verify(inner, times(1)).quote(any(), any(), anyInt());
    }

    @Test
    void meteredOutsideRetryRecordsSingleSuccessWhenSecondAttemptSucceeds() {
        ShippingQuoteClient inner = mock(ShippingQuoteClient.class);
        when(inner.quote(any(), any(), anyInt()))
            .thenThrow(new CarrierTimeoutException("ghn"))
            .thenReturn(new Quote(32_000));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();

        ShippingQuoteClient chain = new MeteredQuoteClient(
            new RetryingQuoteClient(inner, 3), registry, "ghn"
        );

        assertThat(chain.quote(HN, HCM, 800).fee()).isEqualTo(32_000);
        assertThat(registry.get("carrier.quote").tag("outcome", "success").timer().count())
            .isEqualTo(1L);
    }
}
```

## 3. Decorator viết tay, Spring AOP/Proxy và Java hiện đại

Trong dự án Spring Boot 3, câu hỏi thực tế nhất không phải *"biết viết Decorator không"*, mà là *"khi nào viết Decorator tay, khi nào dùng Spring AOP (`@Retryable`, `@Cacheable`, `@Transactional`), và khi nào lambda là đủ?"*.

### 3.1 Decorator viết tay vs Spring AOP / Proxy

Về mặt kỹ thuật, proxy do Spring AOP sinh ra cho `@Transactional`, `@Cacheable`, `@Retryable` hoạt động giống một decorator sinh tự động. Tuy nhiên hai cách làm phục vụ hai phạm vi khác nhau:

| Tiêu chí | Decorator viết tay | Spring AOP / Proxy |
|---|---|---|
| **Phạm vi áp dụng** | 1–5 client cụ thể có cấu hình riêng từng bean | Hàng chục bean cùng cần một luật cắt ngang (transaction, security) |
| **Thứ tự thực thi** | Đọc trực tiếp trong 3 dòng `@Bean`, minh bạch tuyệt đối | Dựa vào `@Order` ẩn giữa các aspect, dễ lệch thứ tự |
| **Linh hoạt theo tham số** | Dễ cấu hình khác nhau cho GHN (3 lần) vs GHTK (2 lần) | Thường gắn cứng qua annotation trên class/method |
| **Lời gọi nội bộ (`this.m()`)** | Không đi qua lớp bọc ngoài | Không đi qua proxy (self-invocation) |

Ngoài ra, Spring còn dùng `BeanPostProcessor` (bọc bean bằng một wrapper cùng interface sau khi khởi tạo) để áp dụng Decorator ở cấp container.

### 3.2 Khi nào Java 21 thay thế gọn class Decorator

Nếu bạn chỉ cần ghép các **phép biến đổi thuần tuý không trạng thái** (ví dụ chuẩn hoá chuỗi, áp chuỗi bộ lọc giá trước khi tính thuế), đừng tạo 4 class Decorator đầy boilerplate. `Function.andThen(...)` hoặc `UnaryOperator<OrderPricing>` trong Java giải quyết cùng ý tưởng chỉ trong vài dòng:

```java
UnaryOperator<Money> pipeline = ((UnaryOperator<Money>) Money::roundToThousand)
    .andThen(m -> m.minus(voucherDiscount))
    .andThen(m -> m.max(Money.ZERO));
```

Chỉ dùng class Decorator khi lớp bọc cần **dependency từ Spring** (`MeterRegistry`, `Cache`, `Clock`), cần xử lý `try/catch/finally` hoặc quản lý tài nguyên (như `Closeable`).

## 4. Bẫy thường gặp và over-engineering

### 4.1 Quên chuyển tiếp method (đặc biệt là method `default`)

- **Triệu chứng:** Gọi `quoteAll(List<Request>)` qua chuỗi decorator bỗng chậm gấp 10 lần dù `GhnQuoteClient` đã tối ưu gọi batch API; hoặc gọi `cancel()` không có tác dụng.
- **Nguyên nhân:** Interface `ShippingQuoteClient` có `default List<Quote> quoteAll(...)` gọi lặp `quote(...)`. Decorator không override `quoteAll()`, nên JVM chạy bản `default` trên chính decorator và **không bao giờ** đụng tới bản batch tối ưu của `GhnQuoteClient`.
- **Cách phát hiện:** Review mọi decorator khi interface thêm method mới hoặc có method `default`; kiểm tra log số lượng HTTP request thực tế.
- **Cách sửa:** Decorator phải chuyển tiếp **mọi** method kể cả method `default`. Nếu interface có nhiều method (trên 4–5 hàm), tạo một lớp cơ sở `ForwardingShippingQuoteClient` chuyển tiếp sẵn (giống pattern `ForwardingList` của Guava) để decorator chỉ override đúng hàm cần đổi.

### 4.2 Gắn Decorator Retry lên thao tác không idempotent

- **Triệu chứng:** Khách bấm thanh toán một lần nhưng bị trừ tiền hai lần khi mạng chập chờn.
- **Nguyên nhân:** Thấy `RetryingDecorator` tiện tay liền gắn luôn cho `PaymentGateway.charge()`. Lần gọi đầu thực chất đối tác đã trừ tiền thành công nhưng response bị rớt mạng (timeout), decorator tự bắn thêm lần hai.
- **Cách phát hiện:** Rà danh sách bean dùng retry decorator/annotation xem có method nào thay đổi trạng thái tiền tệ hoặc tạo đơn không.
- **Cách sửa:** Chỉ gắn retry tự động cho thao tác chỉ đọc (`quote`, `lookup`) hoặc thao tác đã có **idempotency key** được phía nhận cam kết chống trùng.

### 4.3 Phụ thuộc vào danh tính object hoặc ép kiểu (`instanceof`)

- **Triệu chứng:** Đoạn code `if (client instanceof GhnQuoteClient ghn)` bỗng trả `false` hoặc ném `ClassCastException` ngay sau khi thêm lớp bọc `MeteredQuoteClient`.
- **Nguyên nhân:** Decorator là một object **khác** đứng thay object gốc (`client == real` là `false`).
- **Cách phát hiện:** Tìm `instanceof` hoặc ép kiểu sang concrete class của các bean có interface.
- **Cách sửa:** Client chỉ làm việc qua interface; nếu cần thông tin đặc thù (như tên hãng vận chuyển), đưa nó thành method trên interface (`carrierCode()`).

### 4.4 Lạm dụng chồng 6–7 lớp Decorator thay vì dùng AOP

- **Triệu chứng:** Stack trace dài ngoằng qua 7 lớp bọc, debug phải `Step Into` liên tục, và phải lặp lại việc lắp chuỗi này cho 25 service khác nhau.
- **Nguyên nhân:** Dùng Decorator viết tay cho những tính năng cắt ngang toàn ứng dụng như transaction, audit log hay kiểm quyền.
- **Cách phát hiện:** Thấy cùng một tổ hợp 3–4 decorator bị copy lặp lại ở nhiều file `@Configuration`.
- **Cách sửa:** Giữ Decorator viết tay cho vài external client có tổ hợp đặc thù; chuyển tính năng cắt ngang hàng chục bean sang **Spring AOP** hoặc thư viện chuyên dụng như **Resilience4j**.

## 5. Trade-off và khi nào không dùng

Decorator hay bị hỏi cạnh **Proxy**, **Adapter** và **Chain of Responsibility**. Bảng dưới chốt đúng một lần sự khác biệt theo ý định:

| Tiêu chí | Decorator | Proxy | Adapter | Chain of Responsibility |
|---|---|---|---|---|
| **Ý định cốt lõi** | **Thêm** hành vi, xếp chồng linh hoạt | **Kiểm soát** truy cập (lazy, auth, remote, cache) | Làm khớp 2 interface lệch nhau | Chuyền request qua chuỗi handler, có thể dừng sớm |
| **Interface** | Giữ nguyên | Giữ nguyên | **Đổi** sang target | Interface handler riêng (`handle(ctx, next)`) |
| **Ai tạo lõi bên trong** | Client / `@Configuration` lắp từ ngoài | Thường proxy tự tạo, định vị hoặc nạp lười | Thường inject từ ngoài | Danh sách handler tách biệt |
| **Xếp chồng nhiều lớp** | Có (mục đích chính) | Ít khi (trừ chuỗi AOP advisor) | Không | Có |

**Khi nào không nên dùng Decorator:**
- Tính năng cắt ngang áp dụng đồng loạt cho hàng chục `@Service` → dùng **Spring AOP** (`@Transactional`, `@PreAuthorize`).
- Chỉ có đúng 1 class duy nhất cần log/metric và không có nhu cầu tái sử dụng hay đổi tổ hợp → viết thẳng hoặc dùng Micrometer `@Observed` sẽ gọn hơn nhiều.
- Biến đổi dữ liệu thuần tuý không trạng thái → dùng `Function.andThen(...)`.

Cây quyết định nhanh:

```text
Thêm metric/cache/retry cho vài client?        -> Decorator
Cùng một tính năng cho hàng chục service?      -> Spring AOP
Kiểm soát quyền, tải lười, hoặc gọi từ xa?     -> Proxy
Hai interface không khớp, cần dịch dữ liệu?    -> Adapter
Ghép vài phép biến đổi không trạng thái?       -> Function.andThen
```

## 6. Checklist khi Review PR

Dùng 5 câu hỏi sau mỗi khi review PR thêm hoặc sửa Decorator:

- **Thứ tự bọc trong `@Configuration` đã có chủ đích và comment giải thích chưa?** Đặc biệt kiểm tra vị trí của `Metric`, `Cache` và `Retry` so với nhau.
- **Decorator có chuyển tiếp đầy đủ mọi method (kể cả `default` method) của interface không?** Không để method nào bị rơi vào thân rỗng hay làm mất bản tối ưu batch của class gốc.
- **Decorator retry có chỉ áp dụng cho thao tác idempotent và lỗi tạm thời không?** Đảm bảo không retry lỗi nghiệp vụ (`4xx`, tuyến không hỗ trợ) và không retry thanh toán thiếu idempotency key.
- **Class Decorator có gắn nhầm `@Component` gây xung đột bean khi inject không?** Các lớp bọc nên được lắp tường minh trong `@Configuration` (hoặc dùng `@Primary` thật cẩn thận nếu có lý do).
- **Đã có unit test kiểm chứng riêng từng decorator và ít nhất một test xác nhận thứ tự chuỗi chưa?**

## 7. Góc phỏng vấn

:::interview "Decorator pattern là gì? Vì sao dùng Decorator thay vì kế thừa khi thêm log, retry, cache? Thứ tự lắp có quan trọng không?"
Trả lời đi từ bài toán tổ hợp tính năng tới điểm ăn điểm nhất là **thứ tự bọc**:

- **Bản chất:** Decorator bọc một object trong một object khác cài **cùng interface** để thêm hành vi trước/sau rồi chuyển lời gọi vào lõi. Các decorator xếp chồng được lên nhau, lắp ráp tập trung tại một `@Configuration`.
- **Vì sao thay thế kế thừa:** Nếu có 3 client hãng vận chuyển và 3 tính năng `{metric, cache, retry}`, kế thừa cần một lớp con cho từng tổ hợp (bùng nổ lớp con) và cố định lúc biên dịch. Decorator chỉ cần `3 + 3 = 6` class và cho phép thay đổi tổ hợp theo môi trường (ví dụ tắt retry khi chạy test).
- **Thứ tự lắp cực kỳ quan trọng:** Đặt **Metric ngoài Retry** đo tổng thời gian người dùng chờ; đảo ngược thành **Retry ngoài Metric** thì đo từng lần thử và mất số liệu tổng thời gian chờ. Đặt **Cache ngoài Retry** giúp chỉ cache kết quả thành công cuối cùng và bỏ qua retry khi đã trúng cache.
- **Ví dụ JDK/Spring:** `BufferedInputStream` bọc `FileInputStream`, `Collections.unmodifiableList`, `HttpServletRequestWrapper`.

**Follow-up hay gặp:**
- *"Vì sao không nên gắn decorator retry cho client trừ tiền?"* → Vì thao tác trừ tiền không tự nhiên idempotent: lần đầu có thể đã trừ tiền trên cổng thanh toán nhưng response bị timeout; tự retry sẽ trừ tiền khách hai lần trừ khi có **idempotency key** được cả hai bên hỗ trợ.
- *"Nếu interface có 15 method và có method `default`, viết Decorator gặp vấn đề gì?"* → Sẽ có nhiều boilerplate chuyển tiếp, và nếu quên override method `default` thì decorator sẽ bỏ qua bản cài đặt tối ưu của object gốc. Cách xử lý là tách lớp cơ sở `Forwarding...` chuyển tiếp mọi method (kể cả `default`), hoặc cân nhắc Spring AOP nếu áp dụng rộng.

**Bị trừ điểm:** không nhận ra thứ tự lắp thay đổi hành vi, hoặc dùng kế thừa cho từng tổ hợp tính năng.
:::

:::interview "Decorator và Proxy giống và khác nhau thế nào? Cho ví dụ trong Java/Spring."
Chốt nhanh điểm giống ở cấu trúc và xoáy thẳng vào **ý định + ai quản lý vòng đời object thật**:

- **Giống nhau:** Đều bọc một object cài đặt **cùng interface** và chuyển tiếp lời gọi vào trong.
- **Khác nhau cốt lõi:**
  - **Decorator** có ý định **mở rộng/thêm hành vi** (log, nén, bộ đệm, retry), thường nhận object thật **từ bên ngoài** qua constructor và được client lắp chồng nhiều lớp (`new BufferedInputStream(new FileInputStream(f))`).
  - **Proxy** có ý định **kiểm soát truy cập** tới object thật (tải lười, kiểm quyền, gọi qua mạng, cache), thường **tự tạo, định vị hoặc trì hoãn khởi tạo** object thật mà client không hề hay biết.
- **Ranh giới thực tế trong Spring:** Về cơ chế kỹ thuật, `@Transactional` và `@Cacheable` là **AOP Proxy** do Spring sinh tự động, nhưng hiệu quả bên ngoài trông khá giống decorator động. Vì ranh giới kỹ thuật đôi khi giao nhau, hãy luôn giải thích bằng **ý định thiết kế** và ví dụ cụ thể.

**Follow-up hay gặp:**
- *"Hibernate lazy loading là loại proxy nào và `LazyInitializationException` sinh ra từ đâu?"* → Đó là **Virtual Proxy** (lớp con ByteBuddy chỉ giữ ID); khi transaction/session đã đóng ở tầng service mà controller/Jackson mới chạm vào getter của proxy, nó không còn session để truy vấn DB nên ném `LazyInitializationException`.
- *"Phân biệt nhanh Adapter, Decorator và Proxy?"* → **Adapter** *đổi* interface để hai bên khớp nhau; **Decorator** *giữ nguyên* interface để xếp chồng hành vi; **Proxy** *giữ nguyên* interface để kiểm soát quyền/thời điểm/cách thức truy cập.

**Bị trừ điểm:** trả lời "Decorator và Proxy giống hệt nhau" mà không nêu được sự khác biệt về ý định, hoặc nhầm Proxy với Adapter.
:::

## Key takeaways

- Decorator bọc object trong object cùng interface để xếp chồng tính năng (metric, cache, retry) mà tránh bùng nổ lớp con của kế thừa.
- Thứ tự xếp chồng làm thay đổi hành vi runtime; hãy lắp tập trung ở một `@Configuration` (thường là `Metric -> Cache -> Retry -> Real`) kèm comment rõ lý do.
- Decorator phải chuyển tiếp mọi method kể cả `default` method; chỉ gắn retry cho thao tác idempotent và lỗi tạm thời.
- Decorator viết tay phù hợp cho vài external client cần tổ hợp riêng; khi tính năng áp cho hàng chục bean, hãy dùng Spring AOP.
- Khác với Proxy (kiểm soát truy cập, thường tự tạo/định vị object thật), Decorator thêm hành vi và được lắp từ bên ngoài.
