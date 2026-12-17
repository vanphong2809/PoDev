---
id: art-spring-rest-client
slug: spring-rest-client
title: "Gọi API bên ngoài từ Spring Boot: RestClient, HTTP interface, timeout và lỗi"
summary: "Cách chọn giữa RestTemplate, WebClient và RestClient (Spring 6.1+); khai báo @HttpExchange gọn nhẹ, đặt connect/read timeout, ánh xạ lỗi 4xx/5xx sang domain exception, chống retry trùng và test không gọi mạng."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 18
tags: [restclient, http-client, http-interface, timeout, webclient, resttemplate]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-33, q-spring-34]
relatedArticles: [spring-mvc-rest-basics, spring-boot-logging, spring-cloud-microservices, system-design-resilience, spring-realtime-sse-websocket]
---

Gọi một REST API bên ngoài trong Java chỉ tốn vài dòng, nhưng một lời gọi thiếu timeout hoặc retry mù quáng có thể kéo sập toàn bộ service của bạn khi đối tác gặp sự cố. Từ **Spring Framework 6.1 / Spring Boot 3.2+**, `RestClient` và HTTP Interface (`@HttpExchange`) đã trở thành bộ đôi chuẩn cho ứng dụng Spring MVC thay thế `RestTemplate`. Bài này chỉ rõ cách viết HTTP client sạch, an toàn dưới tải thật, tách biệt lỗi HTTP khỏi tầng nghiệp vụ và test nhanh không cần gọi mạng.

*(Đã quen `RestClient` cơ bản? Bạn có thể nhảy thẳng sang Mục 2.2 cho cấu hình timeout + `defaultStatusHandler`, hoặc Mục 3 cho `@HttpExchange` và bẫy `@RestClientTest`.)*

## 1. Bài toán thực tế và bản chất của HTTP Client trong Spring

### 1.1 Nỗi đau trong codebase thực tế

Hãy xem một đoạn code gọi API tính phí vận chuyển rất phổ biến trong các dự án Spring cũ — ngắn gọn nhưng chứa đủ bốn quả bom hẹn giờ từng kéo sập `order-service` của **ShopNow**:

```java
// TRƯỚC KHI SỬA: 4 lỗi kinh điển trong một method gọi API đối tác
@Service
public class ShippingFeeService {
    public ShippingFee quoteFee(String province, int weightGram) {
        RestTemplate rest = new RestTemplate(); // LỖI 1: tạo mới mỗi request + timeout = 0 (vô hạn!)
        String url = "https://api.shipping.vn/v2/fees?province="
                + province + "&weight=" + weightGram; // LỖI 2: nối chuỗi URL, dễ hỏng ký tự & injection
        try {
            return rest.getForObject(url, ShippingFee.class);
        } catch (Exception e) { // LỖI 3: gom mọi lỗi 404, 503, timeout vào cùng một giỏ
            return null;        // LỖI 4: caller không phân biệt được "tỉnh không hỗ trợ" với "đối tác sập"
        }
    }
}
```

Một buổi chiều, API đối tác vận chuyển bị treo kết nối — không trả lỗi nhưng cũng không phản hồi. Vì `new RestTemplate()` dùng `HttpURLConnection` mặc định với **timeout = 0 (chờ vô hạn)**, chỉ sau vài chục giây cả 200 thread Tomcat của `order-service` đều kẹt chờ socket. Mọi endpoint khác không hề dính dáng tới vận chuyển (như xem lịch sử đơn hàng hay `/actuator/health`) cũng đứng hình theo.

```text
Bình thường (0,3 s/request):     200 thread / 0,3 s ≈ 666 request/giây
Đối tác treo, KHÔNG timeout:     200 thread kẹt mãi -> 0 thread rảnh -> sập toàn service
Có read timeout 3 s:             200 thread / 3 s   ≈ 66 request/giây -> chậm nhưng còn sống
(số liệu minh hoạ)
```

### 1.2 Bản chất và mô hình tư duy

Spring không tự cài đặt tầng mạng TCP/TLS. Thay vào đó, `RestClient` và `RestTemplate` bọc các thư viện HTTP cấp thấp (JDK `HttpClient`, Apache HttpClient 5, Jetty) thông qua giao diện **`ClientHttpRequestFactory`**, rồi bổ sung ba lớp giá trị: API fluent gọn gàng, chuyển đổi JSON ↔ Java object (Jackson), và xử lý lỗi tập trung qua status handler.

```text
OrderService -> ShippingApi (@HttpExchange proxy)
                     |
                RestClient (baseUrl, header, interceptor, statusHandler)
                     |
                ClientHttpRequestFactory (JDK HttpClient / Apache 5: pool, timeout)
                     |
                 mạng HTTP -> API đối tác
```

Mỗi lời gọi HTTP ra ngoài là một **lời hứa có thể thất bại bất cứ lúc nào**. Trước khi tạo bất kỳ HTTP client nào, bạn phải chốt đủ ba câu trả lời:
1. **Chờ tối đa bao lâu?** Tách rõ **connect timeout** (chờ mở TCP + bắt tay TLS, thường 1–3 giây) và **read timeout** (chờ dữ liệu giữa các gói nhận sau khi đã gửi request, đặt theo p99 + biên an toàn). Lưu ý: read timeout **không phải tổng thời gian lời gọi** — nếu server gửi nhỏ giọt từng byte thì read timeout không nổ; muốn giới hạn tổng thời gian phải dùng thêm `TimeLimiter` của Resilience4j.
2. **Nhận lỗi thì làm gì?** Chuyển mã 4xx/5xx và timeout thành exception nghiệp vụ ngay trong tầng client thay vì để `HttpClientErrorException` lọt lên service.
3. **Có được phép retry không?** Chỉ retry lỗi tạm thời (`5xx`, `429`, lỗi mạng) và **chỉ khi lời gọi idempotent**.

## 2. `RestClient` chuẩn Spring 6.1+: Bean dùng chung, Timeout và Ánh xạ lỗi

**`RestClient`** (ra mắt từ **Spring Framework 6.1 / Spring Boot 3.2**) là HTTP client đồng bộ có API fluent hiện đại giống `WebClient`, dùng chung `ClientHttpRequestFactory` và `HttpMessageConverter` với `RestTemplate` mà không kéo theo Reactor/WebFlux.

### 2.1 Đường đi của một lời gọi `RestClient`

Sơ đồ dưới đây cho thấy các mắt xích từ lúc `OrderService` gọi `RestClient` cho tới khi nhận object hoặc lỗi domain:

```flow
title: Luồng gọi API vận chuyển qua RestClient (thành công và lỗi)
actors: OrderService, RestClient, HttpClient, ShippingAPI
OrderService -> RestClient: get().uri("/fees?...").retrieve() | Dựng request bằng API fluent.
RestClient -> RestClient: gắn baseUrl, X-Api-Key, chạy interceptor (X-Request-Id)
RestClient -> HttpClient: gửi request | Mở kết nối hoặc lấy từ pool (chịu connect timeout 2s).
HttpClient -> ShippingAPI: GET /v2/fees
ShippingAPI --> HttpClient: 200 OK + JSON | Chờ dữ liệu (chịu read timeout 3s).
HttpClient --> RestClient: response thô
RestClient --> OrderService: ShippingFee (Jackson parse JSON)
note: Nhánh lỗi: 404 hoặc read timeout
ShippingAPI -x HttpClient: 404 Not Found hoặc hết 3s không phản hồi
HttpClient -x RestClient: 404 -> defaultStatusHandler | Timeout -> ResourceAccessException.
RestClient -x OrderService: ProvinceNotSupportedException / ShippingUnavailableException
```

Mặc định khi không gắn status handler riêng: mã `4xx` ném `HttpClientErrorException`, mã `5xx` ném `HttpServerErrorException`, còn lỗi kết nối hoặc read timeout ném `ResourceAccessException` (vì không có response để status handler chạy).

### 2.2 Tạo bean `RestClient` đúng chuẩn (timeout + status handler + `X-Request-Id`)

Luôn khởi tạo `RestClient` từ **`RestClient.Builder`** do Spring Boot tiêm vào: builder này là **prototype** (mỗi `@Bean` nhận một bản sạch, cấu hình của đối tác A không lẫn sang đối tác B) và đã được Boot gắn sẵn `ObjectMapper` lẫn Micrometer Observation/Tracing. Đối tượng `RestClient` sau khi `.build()` là **thread-safe**, tạo một lần làm bean và dùng chung cho toàn bộ request.

```java
@ConfigurationProperties("shopnow.shipping")
record ShippingProperties(String baseUrl, String apiKey) {}

@Configuration
class ShippingClientConfig {

    static RestClient.Builder configure(RestClient.Builder builder, ShippingProperties props) {
        return builder
                .baseUrl(props.baseUrl())
                .defaultHeader("X-Api-Key", props.apiKey())
                .defaultStatusHandler(HttpStatusCode::is4xxClientError, (req, res) -> {
                    if (res.getStatusCode().value() == 404) {
                        throw new ProvinceNotSupportedException(req.getURI().getQuery());
                    }
                    String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
                    throw new ShippingRejectedException(res.getStatusCode().value(), body);
                })
                .defaultStatusHandler(HttpStatusCode::is5xxServerError, (req, res) -> {
                    throw new ShippingUnavailableException("API vận chuyển lỗi " + res.getStatusCode());
                });
    }

    @Bean
    RestClient shippingRestClient(RestClient.Builder builder, ShippingProperties props) {
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2)) // Mở TCP/TLS tối đa 2 giây
                .build();
        var factory = new JdkClientHttpRequestFactory(jdkClient);
        factory.setReadTimeout(Duration.ofSeconds(3)); // Chờ dữ liệu tối đa 3 giây

        return configure(builder, props)
                .requestFactory(factory)
                .build();
    }
}
```

Từ **Spring Boot 3.4**, bạn còn có thể khai báo timeout mặc định toàn cục qua `spring.http.client.connect-timeout` và `spring.http.client.read-timeout` trong `application.yml`, rồi chỉ ghi đè bằng `ClientHttpRequestFactory` cho những đối tác có SLA đặc thù.

Để truyền `X-Request-Id` từ MDC sang mọi dịch vụ bên ngoài mà không phải lặp lại ở từng client, khai báo một **`RestClientCustomizer`** — Boot tự áp nó lên mọi `RestClient.Builder` trong ứng dụng (nếu đã dùng Micrometer Tracing, header `traceparent` còn được tự động gắn sẵn):

```java
@Bean
RestClientCustomizer requestIdPropagation() {
    return builder -> builder.requestInterceptor((request, body, execution) -> {
        String requestId = MDC.get("requestId");
        if (requestId != null) {
            request.getHeaders().set("X-Request-Id", requestId);
        }
        return execution.execute(request, body);
    });
}
```

Khi gọi trực tiếp bằng `RestClient`, luôn dựng query param qua `UriBuilder` để tự động mã hoá dấu tiếng Việt và chặn URL parameter injection:

```java
@Component
public class ShippingClient {
    private final RestClient rest;

    public ShippingClient(@Qualifier("shippingRestClient") RestClient rest) {
        this.rest = rest;
    }

    public ShippingFee quoteFee(String province, int weightGram) {
        try {
            return rest.get()
                    .uri(b -> b.path("/fees")
                            .queryParam("province", province)
                            .queryParam("weight", weightGram)
                            .build())
                    .retrieve()
                    .body(ShippingFee.class);
        } catch (ResourceAccessException e) {
            throw new ShippingUnavailableException("Hết thời gian chờ API vận chuyển", e);
        }
    }
}
```

:::tip Ghi log body lỗi của đối tác nhưng luôn cắt ngắn và lọc PII
Body phản hồi lỗi 400/422 từ đối tác (như `"weight exceeds 30kg"`) cực kỳ hữu ích khi debug. Hãy cắt ngắn tối đa khoảng 1.000 ký tự trước khi đưa vào log hoặc exception, và tuyệt đối không in nguyên body nếu API đó có thể chứa dữ liệu cá nhân hay thông tin thẻ.
:::

## 3. HTTP Interface (`@HttpExchange`) và Kiểm thử không gọi mạng thật

Khi một đối tác có 5–10 endpoint, việc lặp lại chuỗi `.get().uri(...).retrieve().body(...)` ở từng method vừa dài vừa khó mock trong unit test của `OrderService`. Từ Spring 6.1+, **HTTP Interface** giải quyết triệt để chuyện này theo kiểu khai báo giống OpenFeign nhưng chạy thuần trên `RestClient` (không cần thêm Spring Cloud).

### 3.1 Cách `HttpServiceProxyFactory` sinh proxy trên nền `RestClient`

Bạn chỉ cần khai báo một Java interface với `@HttpExchange`, `@GetExchange`, `@PostExchange`. Khi khởi động, `HttpServiceProxyFactory` sinh proxy bọc lấy bean `RestClient` đã cấu hình sẵn timeout và status handler:

```flow
title: HTTP Interface (@HttpExchange) ủy quyền cho RestClient
actors: OrderService, ShippingApi (Proxy), RestClient, ShippingAPI
OrderService -> ShippingApi (Proxy): quoteFee("Hà Nội", 1200) | Gọi method Java thuần, cực dễ mock khi unit test.
ShippingApi (Proxy) -> RestClient: dịch @GetExchange + @RequestParam thành GET /fees?... | Tự giữ nguyên baseUrl, timeout, statusHandler.
RestClient -> ShippingAPI: GET /v2/fees?province=H%C3%A0%20N%E1%BB%99i&weight=1200
ShippingAPI --> RestClient: 200 OK + JSON
RestClient --> ShippingApi (Proxy): ShippingFee
ShippingApi (Proxy) --> OrderService: ShippingFee
```

Khai báo interface và tạo bean proxy chỉ gọn trong 20 dòng:

```java
@HttpExchange("/")
public interface ShippingApi {
    @GetExchange("/fees")
    ShippingFee quoteFee(@RequestParam String province, @RequestParam int weight);

    @PostExchange("/shipments")
    Shipment createShipment(@RequestBody CreateShipmentRequest req);

    @GetExchange("/shipments/{code}")
    Shipment track(@PathVariable String code);
}

@Configuration
class ShippingApiConfig {
    @Bean
    ShippingApi shippingApi(@Qualifier("shippingRestClient") RestClient rest) {
        return HttpServiceProxyFactory
                .builderFor(RestClientAdapter.create(rest))
                .build()
                .createClient(ShippingApi.class);
    }
}
```

### 3.2 Kiểm thử bằng `MockRestServiceServer` (và giới hạn cần dùng WireMock)

Nhờ đã tách phương thức `static ShippingClientConfig.configure(...)` ở Mục 2.2, ta kiểm thử được toàn bộ URL encoding, header và `defaultStatusHandler` trong vài mili giây mà không cần khởi động Spring context:

```java
class ShippingClientTest {
    private final ShippingProperties props =
            new ShippingProperties("https://api.shipping.test/v2", "test-key");

    @Test
    void notFoundBecomesProvinceNotSupportedException() {
        RestClient.Builder builder = ShippingClientConfig.configure(RestClient.builder(), props);
        // Gọi bindTo SAU configure để server giả không bị requestFactory thật ghi đè
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ShippingClient client = new ShippingClient(builder.build());

        server.expect(requestTo(startsWith("https://api.shipping.test/v2/fees")))
              .andExpect(header("X-Api-Key", "test-key"))
              .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.quoteFee("Hoàng Sa", 500))
                .isInstanceOf(ProvinceNotSupportedException.class);
        server.verify();
    }
}
```

Hai lưu ý thực chiến khi viết test HTTP client:
- **Bẫy `@RestClientTest`:** Slice test `@RestClientTest` của Boot tự gắn `MockRestServiceServer` vào `RestClient.Builder`, nhưng nếu bean của bạn tự gọi `.requestFactory(factory)` ở bước tạo bean như Mục 2.2 thì factory thật sẽ đè mất server giả. Tách riêng hàm `configure(builder, props)` rồi `bindTo` thủ công như trên tránh hoàn toàn lỗi này.
- **Không test được timeout bằng `MockRestServiceServer`:** Server giả thay thế luôn lớp HTTP transport nên không mô phỏng được socket treo. Để kiểm chứng read timeout và hành vi retry/circuit breaker thật, hãy dùng **WireMock** cấu hình fixed delay lớn hơn read timeout.

## 4. Bẫy thường gặp và sự cố

### 4.1 Quên đặt timeout hoặc dùng `new RestTemplate()` mặc định

- **Triệu chứng:** Đối tác chậm kéo theo toàn bộ API của service bị treo; thread dump cho thấy gần 200 thread Tomcat đứng kẹt ở `SocketInputStream.read` hoặc `HttpClient.send`.
- **Nguyên nhân:** `new RestTemplate()` dùng `HttpURLConnection` với timeout = `0` (chờ vô hạn); nhiều builder không cấu hình `readTimeout` cũng rơi vào tình trạng tương tự.
- **Cách phát hiện:** Rà code tạo `RestTemplate`/`RestClient`/`WebClient`; xem metric `http.client.requests` có max latency lên hàng phút; chụp thread dump lúc tải tăng.
- **Cách sửa:** Đặt tường minh cả connect timeout (1–3s) và read timeout (theo p99) trên mọi client; kết hợp `Bulkhead` và `CircuitBreaker` (xem [Resilience](system-design-resilience)).

:::pitfall Read timeout không phải tổng thời gian lời gọi
Read timeout chỉ canh khoảng lặng giữa hai gói byte liên tiếp. Một server ác ý hoặc tắc mạng gửi đều đặn 1 byte mỗi giây sẽ không bao giờ kích hoạt read timeout 3 giây. Với API quan trọng cần đảm bảo SLA tổng, hãy bọc thêm `TimeLimiter` hoặc deadline ở tầng gọi.
:::

### 4.2 Tạo mới `RestClient` / `RestTemplate` bên trong mỗi request

- **Triệu chứng:** Độ trễ cao bất thường, số socket ở trạng thái `TIME_WAIT` tăng vọt, thậm chí nổ lỗi hết ephemeral port trên container.
- **Nguyên nhân:** Gọi `RestClient.create()` hay `new RestTemplate()` trong method nghiệp vụ làm tạo mới connection pool liên tục, không tái sử dụng được keep-alive và lần nào cũng bắt tay TLS lại từ đầu.
- **Cách phát hiện:** Chạy `ss -s` thấy hàng nghìn kết nối tới cùng host; profiler chỉ ra phần lớn thời gian nằm trong TLS handshake.
- **Cách sửa:** Khai báo mỗi HTTP client đúng một lần dưới dạng Spring `@Bean` (dùng chung, thread-safe) và tiêm qua constructor.

### 4.3 Retry mù quáng lời gọi `POST` không idempotent

- **Triệu chứng:** Khách bấm thanh toán một lần nhưng bị trừ tiền hai lần; đối soát thấy hai giao dịch giống hệt nhau cách nhau vài giây.
- **Nguyên nhân:** Lời gọi `POST /charges` bị read timeout sau 3 giây, nhưng cổng thanh toán thực chất đã trừ tiền xong chỉ là response về chậm; code retry tự động gửi lại `POST` thứ hai.
- **Cách phát hiện:** Đối chiếu log `ResourceAccessException` (read timeout) trùng ngay trước thời điểm gửi request lần hai.
- **Cách sửa:** Chỉ retry tự động cho lời gọi idempotent (`GET`, `PUT`, `DELETE`). Với `POST` giao dịch tiền, bắt buộc gửi kèm `Idempotency-Key` nếu đối tác hỗ trợ, hoặc gọi API tra cứu trạng thái giao dịch trước khi quyết định thử lại.

### 4.4 Gom mọi lỗi HTTP vào một nhánh xử lý và gọi blocking trong WebFlux

- **Triệu chứng:** API trả `400 Bad Request` nhưng hệ thống vẫn retry 3 lần vô ích; trả `503` lại báo khách "địa chỉ sai"; hoặc service WebFlux chậm rì dù tải rất thấp.
- **Nguyên nhân:** Bắt `Exception` chung chung không tách lỗi do mình (`4xx`) khỏi lỗi tạm thời phía đối tác (`5xx`, `429`, mạng); và trong WebFlux lại dùng `RestClient`/`RestTemplate` blocking làm kẹt thread event loop `reactor-http-nio`.
- **Cách phát hiện:** Log thấy request 400 lặp lại nhiều lần; BlockHound hoặc thread dump trong WebFlux báo blocking I/O trên thread event loop.
- **Cách sửa:** Dùng `defaultStatusHandler` tách exception nghiệp vụ cho 4xx và 5xx; chỉ retry 5xx/429/lỗi mạng; trong WebFlux bắt buộc dùng `WebClient` thay cho `RestClient`.

## 5. Trade-off và khi nào không dùng

**So sánh các HTTP client trong Spring Boot 3.x:**

| Lựa chọn | Kiểu gọi | Ưu điểm | Nhược điểm | Phù hợp khi |
|---|---|---|---|---|
| **`RestClient`** (Spring 6.1+) | Đồng bộ | API fluent hiện đại, không cần Reactor, dùng chung `ClientHttpRequestFactory` | Cần Spring Boot 3.2+ | **Mặc định khuyên dùng** cho mọi ứng dụng Spring MVC mới |
| **`@HttpExchange` (HTTP Interface)** | Khai báo trên `RestClient`/`WebClient` | Gọn như danh sách endpoint, mock cực dễ khi unit test | Ít linh hoạt nếu từng request đổi header/timeout động | Client cho API có từ 3 endpoint trở lên |
| **`WebClient`** | Reactive (non-blocking) | Không chặn event loop, hợp streaming | Kéo theo WebFlux/Reactor; gọi `.block()` trong MVC mất sạch ý nghĩa | Ứng dụng WebFlux hoặc cần stream response |
| **`RestTemplate`** | Đồng bộ | Quen thuộc, nhiều tài liệu cũ | Đã ở chế độ bảo trì, nhiều method overload rối mắt | Dự án cũ đang chạy ổn (chỉ cần rà lại timeout) |

**Chọn thư viện HTTP vận chuyển bên dưới `RestClient`:**
- **JDK `HttpClient`** (có sẵn từ Java 11, hỗ trợ HTTP/2): gọn nhẹ, đủ tốt cho đa số service.
- **Apache HttpClient 5:** chọn khi cần cấu hình connection pool chi tiết (tối đa bao nhiêu kết nối mỗi host, idle eviction, keep-alive). Nếu có Apache HttpClient 5 trên classpath, `RestClient.Builder` của Boot sẽ tự ưu tiên dùng nó.

**Gọi song song 3 API trong Spring MVC:** Không cần chuyển cả service sang WebFlux chỉ để gọi song song 3 API — dùng `RestClient` kết hợp Virtual Thread (`Executors.newVirtualThreadPerTaskExecutor()`) đơn giản hơn rất nhiều (xem [Mô hình đồng thời trong Spring](spring-concurrency-models)).

**Khi nào KHÔNG nên tự viết HTTP client:**
- Nhà cung cấp đã có SDK Java chính thức chất lượng tốt (AWS SDK, Stripe SDK): dùng SDK vì họ đã xử lý sẵn ký request, phân trang, retry và backoff.
- Giao tiếp giữa hai service nội bộ không cần trả kết quả tức thì cho người dùng và cần chịu được việc bên kia downtime vài phút: chuyển sang **message queue** hoặc **Transactional Outbox** thay vì gọi HTTP đồng bộ.

```text
Đang viết ứng dụng WebFlux hay cần streaming?
  ├─ Có    -> WebClient (+ @HttpExchange nếu nhiều endpoint)
  └─ Không -> Không cần kết quả ngay? -> Message queue / Outbox
           -> Có SDK chính thức tốt?  -> Dùng SDK
           -> Spring Boot 3.2+ (MVC)? -> RestClient (+ @HttpExchange)
           -> Code cũ dùng RestTemplate? -> Giữ nguyên, siết chặt timeout
```

## 6. Checklist khi Review PR

- **Mọi HTTP client đã khai báo đủ `connectTimeout` và `readTimeout` chưa?** Không cho phép `new RestTemplate()` hay `RestClient.create()` trần trụi đi lên production.
- **Client có được tạo dạng Spring `@Bean` dùng chung thay vì `new` trong mỗi lời gọi không?** Tránh rò rỉ connection và bắt tay TLS lặp lại.
- **URL và query param có dựng bằng `UriBuilder` hoặc `@HttpExchange` thay vì nối chuỗi `+` không?** Chặn lỗi encoding tiếng Việt và parameter injection.
- **Lỗi `4xx`, `5xx` và `ResourceAccessException` đã được dịch sang exception nghiệp vụ chưa?** Đảm bảo `HttpClientErrorException` không tràn vào tầng service.
- **Chính sách retry có chặn `4xx` và `POST` không idempotent không?** Nếu có retry giao dịch tiền/đặt hàng, kiểm tra đã có `Idempotency-Key` chưa.
- **Có dùng `RestClient` hoặc `WebClient.block()` bên trong handler WebFlux không?** Phải chuyển sang non-blocking `WebClient` hoàn toàn.

## 7. Góc phỏng vấn

:::interview "`RestTemplate`, `WebClient` và `RestClient` khác nhau thế nào? Dự án mới bạn chọn cái nào?"
- **`RestTemplate`:** đồng bộ, API kiểu cũ nhiều overload, hiện chỉ ở chế độ bảo trì.
- **`WebClient`:** reactive/non-blocking thuộc WebFlux, phù hợp ứng dụng WebFlux và streaming; kéo theo Reactor và gọi `.block()` trong MVC sẽ mất ý nghĩa non-blocking.
- **`RestClient` (Spring 6.1 / Boot 3.2+):** đồng bộ giống `RestTemplate` nhưng API fluent hiện đại như `WebClient`, dùng chung `ClientHttpRequestFactory` và Jackson converter của MVC.
- **Lựa chọn thực tế:** Với ứng dụng Spring MVC mới, chọn **`RestClient`** kết hợp **HTTP Interface (`@HttpExchange`)** cho đối tác có nhiều endpoint. Luôn tạo client dạng `@Bean` từ `RestClient.Builder` của Boot, cấu hình rõ connect/read timeout và dùng `defaultStatusHandler` ánh xạ lỗi sang exception nghiệp vụ.

**Follow-up hay gặp:**
- *"HTTP Interface (`@GetExchange`) hoạt động thế nào bên dưới?"* → `HttpServiceProxyFactory` tạo một dynamic proxy cài đặt interface lúc khởi động; mỗi khi gọi method, proxy đọc annotation dựng request rồi uỷ quyền cho `RestClient` (hoặc `WebClient`) bên dưới nên thừa hưởng toàn bộ timeout, interceptor và status handler.
- *"Muốn gọi 3 API đối tác song song trong một request Spring MVC thì có cần chuyển sang WebFlux không?"* → Không cần; trên Java 21 dùng `RestClient` kết hợp `CompletableFuture` chạy trên virtual thread executor (`Executors.newVirtualThreadPerTaskExecutor()`), code vẫn tuần tự dễ đọc và dễ debug.

**Bị trừ điểm:** nói "WebClient luôn nhanh hơn nên dùng WebClient + `.block()` trong MVC", hoặc quên nhắc timeout và tái sử dụng bean.
:::

:::interview "Vì sao mọi lời gọi HTTP ra ngoài bắt buộc phải có timeout? Nếu API thanh toán bị timeout khi trừ tiền, bạn có retry không?"
- **Vì sao bắt buộc có timeout:** Trong Spring MVC đồng bộ, thread Tomcat bị giữ trọn trong lúc chờ I/O. Thiếu timeout (như `new RestTemplate()` mặc định chờ vô hạn), chỉ cần một đối tác treo là 200 thread Tomcat cạn sạch, kéo sập mọi endpoint khác của service. Đặt connect timeout (1–3s) để bắt lỗi mở TCP/TLS và read timeout (theo p99 + biên an toàn) để giới hạn thiệt hại.
- **Có retry khi thanh toán timeout không?** **Tuyệt đối không retry mù quáng**, vì read timeout không đồng nghĩa giao dịch thất bại — đối tác có thể đã trừ tiền xong nhưng response về trễ. Chỉ retry nếu lời gọi **idempotent** (gửi kèm `Idempotency-Key` được đối tác hỗ trợ); nếu không, phải gọi API tra cứu trạng thái giao dịch trước hoặc chuyển đơn sang `PENDING` để job đối soát xử lý. Ngoài ra không bao giờ retry lỗi `4xx`.

**Follow-up hay gặp:**
- *"Read timeout 3 giây có đảm bảo lời gọi HTTP kết thúc trong tối đa 3 giây không?"* → Không. Read timeout chỉ đo khoảng lặng giữa các gói dữ liệu nhận được; nếu server trả dữ liệu nhỏ giọt thì lời gọi vẫn kéo dài lâu hơn. Muốn khoá tổng thời gian cần thêm `TimeLimiter` ở tầng trên.
- *"Làm sao test timeout của `RestClient` trong CI?"* → `MockRestServiceServer` thay thế luôn lớp HTTP transport nên không test được timeout; phải dùng **WireMock** giả lập server HTTP thật có delay vượt ngưỡng read timeout để xác nhận client ném `ResourceAccessException` / exception nghiệp vụ đúng hạn.

**Bị trừ điểm:** trả lời "retry 3 lần cho chắc", hoặc nhầm read timeout là tổng deadline của request.
:::

## Key takeaways

- Dùng `RestClient` (Spring 6.1 / Boot 3.2+) cho ứng dụng Spring MVC mới và kết hợp `@HttpExchange` để client gọn, dễ mock; chỉ dùng `WebClient` khi chạy WebFlux hoặc cần streaming.
- Luôn tạo HTTP client một lần dạng Spring `@Bean` từ `RestClient.Builder` của Boot, không khởi tạo mới trong từng request.
- Bắt buộc đặt cả connect timeout và read timeout trên `ClientHttpRequestFactory`; thiếu timeout sẽ làm cạn 200 thread Tomcat khi đối tác treo.
- Dùng `defaultStatusHandler` dịch lỗi 4xx/5xx và bắt `ResourceAccessException` thành domain exception ngay trong tầng client; lan truyền `X-Request-Id` bằng `RestClientCustomizer`.
- Chỉ retry tự động với lỗi 5xx/429/mạng cho lời gọi idempotent; với `POST` trừ tiền luôn dùng `Idempotency-Key` hoặc tra cứu trạng thái trước khi thử lại.
- Dùng `MockRestServiceServer.bindTo(builder)` để test nhanh URL/header/status handler và WireMock để kiểm chứng timeout thật.
