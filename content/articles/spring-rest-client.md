---
id: art-spring-rest-client
slug: spring-rest-client
title: "Gọi API bên ngoài từ Spring Boot: RestClient, HTTP interface, timeout và lỗi"
summary: "Chọn giữa RestTemplate, WebClient và RestClient; gọi API bằng RestClient và HTTP interface; đặt timeout, xử lý 4xx/5xx và tránh để một API chậm kéo sập cả service."
topic: spring
subtopic: "Spring MVC"
level: basic
readTimeMin: 21
tags: [restclient, http-client, http-interface, timeout, webclient, resttemplate]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-33, q-spring-34]
relatedArticles: [spring-mvc-rest-basics, spring-boot-logging, spring-cloud-microservices, system-design-resilience, spring-realtime-sse-websocket]
---

Gần như mọi service backend đều phải gọi một API khác: cổng thanh toán, đơn vị vận chuyển, service tồn kho của chính công ty. Viết lời gọi cho chạy được thì dễ; viết sao cho khi API kia chậm hoặc lỗi, service của bạn không treo theo mới là phần Senior phải nắm. Bài này đi từ việc chọn thư viện tới timeout và xử lý lỗi bằng `RestClient`, cách được Spring khuyên dùng cho code mới.

## 1. Tổng quan: HTTP client trong Spring là gì và tại sao cần

Mục này trả lời: vì sao gọi API ngoài lại nguy hiểm, Spring cung cấp những HTTP client nào, và nên chọn cái nào.

### 1.1 Vấn đề cần giải quyết

Khi khách đặt hàng trên **ShopNow**, order service phải gọi hai API bên ngoài: cổng thanh toán để trừ tiền và đơn vị vận chuyển để tính phí giao hàng. Bình thường mỗi lời gọi mất khoảng 200 ms.

Một buổi chiều, API vận chuyển gặp sự cố và không trả lời, cũng không báo lỗi. Code gọi API không đặt **timeout** (thời gian chờ tối đa), nên mỗi request đặt hàng đứng chờ mãi. Tomcat có 200 thread; chỉ sau vài chục giây, cả 200 thread đều kẹt chờ API vận chuyển. Các API khác của order service, kể cả xem lịch sử đơn vốn không liên quan, cũng không còn thread để chạy. Một đối tác chậm đã kéo sập cả service.

Đội cũng gặp các lỗi nhỏ hơn: API trả 404 nhưng code coi như thành công và đọc ra `null`; mỗi lời gọi viết lại URL, header, chuyển JSON bằng tay ở năm chỗ khác nhau.

### 1.2 HTTP client trong Spring là gì

**HTTP client** là thành phần giúp code Java gửi request HTTP tới server khác và đọc response. Spring bọc các thư viện HTTP cấp thấp (JDK `HttpClient`, Apache HttpClient, Reactor Netty) bằng một API dễ dùng, tự chuyển object Java sang JSON và ngược lại, đồng thời gom phần xử lý lỗi về một chỗ.

Spring hiện có ba lựa chọn chính:

- **`RestTemplate`**: có từ Spring 3, gọi đồng bộ. Đang ở chế độ bảo trì, không nhận tính năng mới.
- **`WebClient`**: có từ Spring 5, thuộc Spring WebFlux, kiểu reactive (non-blocking).
- **`RestClient`**: có từ **Spring Framework 6.1 / Spring Boot 3.2**, gọi đồng bộ với API fluent hiện đại giống `WebClient`. Đây là lựa chọn Spring khuyên dùng cho ứng dụng Spring MVC mới.

Ngoài ra còn **HTTP interface**: bạn khai báo một interface Java với annotation như `@GetExchange`, Spring tự sinh phần cài đặt dựa trên `RestClient` hoặc `WebClient`.

Hình dung HTTP client như dịch vụ chuyển phát. Bạn chỉ cần đưa gói hàng (object Java) và địa chỉ; dịch vụ lo đóng gói (chuyển JSON), vận chuyển (kết nối mạng) và báo lại kết quả. Nhưng một dịch vụ tốt phải có thời hạn giao: quá hạn thì báo thất bại để bạn xử lý, thay vì bắt bạn đứng chờ ở cửa vô thời hạn. Timeout chính là thời hạn đó.

```text
 OrderService ──> RestClient ──> ClientHttpRequestFactory ──> mạng ──> API vận chuyển
                  (fluent API,    (JDK HttpClient, Apache,
                   JSON, lỗi)      Jetty... đặt timeout ở đây)
```

### 1.3 Dùng để làm gì

- Gọi **cổng thanh toán**, **đơn vị vận chuyển**, **dịch vụ gửi SMS/email** của bên thứ ba.
- Gọi **service nội bộ** khác trong hệ thống microservice (tồn kho, khuyến mãi).
- Gọi **API của nhà cung cấp AI**, bản đồ, tỉ giá.
- Gọi **webhook** của khách hàng khi có sự kiện.

### 1.4 Vì sao chọn RestClient (và khi nào không)

| Client | Kiểu gọi | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|---|
| `RestTemplate` | Đồng bộ | Quen thuộc, có trong mọi tài liệu cũ | API kiểu cũ (nhiều overload), chỉ bảo trì | Code cũ đang chạy ổn |
| `WebClient` | Reactive | Non-blocking, streaming, gọi song song dễ | Kéo theo WebFlux và Reactor, code khó hơn | Ứng dụng WebFlux, streaming |
| **`RestClient`** | Đồng bộ | API fluent, dùng chung cấu hình với `RestTemplate`, không cần Reactor | Cần Spring Boot 3.2+ | Ứng dụng Spring MVC mới |
| HTTP interface | Khai báo | Gọn, dễ đọc, dễ mock | Ít linh hoạt khi cần tuỳ biến từng request | Client cho một API có nhiều endpoint |

**Khi nào không cần tự gọi HTTP:**

- Nhà cung cấp có SDK Java chính thức tốt (ví dụ SDK của AWS): dùng SDK, vì nó đã lo xác thực, retry, phân trang.
- Hai service nội bộ trao đổi khối lượng lớn, cần chịu lỗi khi bên kia ngừng: cân nhắc giao tiếp bất đồng bộ qua message queue thay vì HTTP.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Xây REST API với Spring MVC](spring-mvc-rest-basics) (JSON, mã HTTP).

- **Mục 2**: thuật ngữ: connect timeout, read timeout, connection pool, status handler.
- **Mục 3**: một lời gọi `RestClient` đi qua những bước nào; vì sao thiếu timeout làm cạn thread.
- **Mục 4**: tạo `RestClient` dùng chung, gọi GET/POST, xử lý lỗi, HTTP interface, test.
- **Mục 5–6**: các bẫy và cách chọn client.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn viết được client cho một API bên ngoài có timeout, xử lý lỗi rõ ràng và test được mà không cần gọi API thật.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ sẽ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Connect timeout** | Thời gian chờ tối đa để **mở kết nối** TCP (và TLS) tới server | 2 giây |
| **Read timeout** | Thời gian chờ tối đa để **nhận dữ liệu** sau khi đã gửi request | 5 giây |
| **Connection pool** | Tập kết nối mở sẵn được dùng lại, tránh mở kết nối mới cho mỗi request | Apache HttpClient giữ 50 kết nối |
| **Base URL** | Phần đầu chung của mọi đường dẫn tới một API | `https://api.shipping.vn/v2` |
| **Message converter** | Thành phần chuyển object Java sang JSON và ngược lại | Jackson |
| **Status handler** | Đoạn code quyết định làm gì khi nhận mã 4xx, 5xx | Ném `ShippingUnavailableException` |
| **`ClientHttpRequestFactory`** | Lớp cắm thư viện HTTP thật vào `RestClient`; nơi đặt timeout | `JdkClientHttpRequestFactory` |
| **HTTP interface** | Interface Java có annotation, Spring sinh cài đặt để gọi API | `@GetExchange("/fees")` |
| **Idempotent** | Gọi nhiều lần cho cùng kết quả như gọi một lần; quyết định có được retry không | GET thường idempotent, POST trừ tiền thì không |

**Mô hình tư duy:** mỗi lời gọi ra ngoài là một **lời hứa có thể không được giữ**. Với mỗi client, bạn phải trả lời ba câu: chờ tối đa bao lâu (timeout), lỗi thì làm gì (status handler, exception), và có được gọi lại không (idempotent hay không).

## 3. Cơ chế hoạt động

Mục này mô tả đường đi của một lời gọi và giải thích chính xác vì sao một API chậm làm sập service gọi nó.

### 3.1 Một lời gọi RestClient đi qua những bước nào

Sơ đồ dưới đây cho thấy lời gọi lấy phí giao hàng, từ lúc order service gọi `RestClient` tới lúc có object Java trong tay.

```flow
title: Lời gọi lấy phí giao hàng qua RestClient
actors: OrderService, RestClient, HttpClient, ShippingAPI
OrderService -> RestClient: get().uri("/fees?...").retrieve() | Code dựng request bằng API fluent
RestClient -> RestClient: thêm base URL, header mặc định, chạy interceptor
RestClient -> HttpClient: gửi request | Lấy kết nối từ pool hoặc mở mới (connect timeout)
HttpClient -> ShippingAPI: GET /v2/fees
ShippingAPI --> HttpClient: 200 + JSON | Chờ dữ liệu (read timeout)
HttpClient --> RestClient: response thô
RestClient -> RestClient: kiểm tra status, gọi status handler nếu 4xx/5xx
RestClient --> OrderService: ShippingFee (Jackson chuyển từ JSON)
```

Các bước chi tiết:

1. **Dựng request.** Bạn gọi `get()`, `uri(...)`, `header(...)`. `RestClient` ghép base URL và header mặc định đã cấu hình khi tạo client.
2. **Interceptor.** Các `ClientHttpRequestInterceptor` (ví dụ gắn token, ghi log, truyền `X-Request-Id`) chạy theo thứ tự đăng ký.
3. **Gửi qua thư viện HTTP.** `ClientHttpRequestFactory` lấy kết nối (từ pool nếu thư viện có pool), gửi request. Thread hiện tại **bị chặn** trong suốt thời gian này vì `RestClient` là đồng bộ.
4. **Nhận response.** Nếu server không trả byte nào trong khoảng read timeout, thư viện ném lỗi; Spring bọc thành `ResourceAccessException`.
5. **Kiểm tra mã trạng thái.** Mặc định, 4xx ném `HttpClientErrorException`, 5xx ném `HttpServerErrorException` (cả hai là con của `RestClientResponseException`). Bạn có thể thay bằng status handler riêng.
6. **Chuyển body.** Jackson đọc JSON thành `ShippingFee`.

### 3.2 Vì sao thiếu timeout làm cạn thread

Mặc định của nhiều thư viện HTTP là **không có read timeout** hoặc timeout rất dài. Ví dụ `RestTemplate` tạo bằng `new RestTemplate()` dùng `HttpURLConnection` của JDK với timeout bằng 0, nghĩa là chờ vô hạn. Đây là lý do của sự cố ở mục 1.1.

```text
Bình thường: mỗi request giữ thread ~0,3 s
  200 thread / 0,3 s  ≈ 666 request/giây

API vận chuyển treo, không timeout: mỗi request giữ thread mãi mãi
  thread 1..200 lần lượt kẹt -> sau vài giây: 0 thread rảnh
  request mới (kể cả GET /orders/history) xếp hàng rồi bị từ chối

Có read timeout 3 s:
  mỗi request giữ thread tối đa ~3 s -> 200 / 3 ≈ 66 request/giây
  vẫn chậm, nhưng service còn sống và trả lỗi rõ ràng
(số liệu minh hoạ)
```

Hệ quả thực tế: timeout không làm API đối tác nhanh lên; nó **giới hạn thiệt hại**. Muốn bảo vệ tốt hơn nữa, bạn giới hạn số lời gọi đồng thời tới API đó (bulkhead) và ngắt hẳn khi tỉ lệ lỗi cao (circuit breaker), xem [Resilience](system-design-resilience).

### 3.3 Connect timeout và read timeout khác nhau thế nào

- **Connect timeout** canh giai đoạn bắt tay: DNS đã phân giải, giờ mở kết nối TCP và TLS. Server tắt hẳn hoặc tường lửa chặn thường lộ ra ở đây. Nên đặt ngắn (1–3 giây), vì mở kết nối trong cùng vùng mạng thường mất vài chục mili giây.
- **Read timeout** canh khoảng chờ **giữa các lần nhận dữ liệu** sau khi gửi request. Server nhận request nhưng xử lý chậm lộ ra ở đây. Đặt theo thời gian xử lý bình thường của API đó cộng biên an toàn, ví dụ p99 là 800 ms thì đặt 2–3 giây.

Lưu ý: read timeout không phải tổng thời gian của cả lời gọi. Một server gửi từng byte nhỏ giọt có thể kéo dài lời gọi quá read timeout mà không bị ngắt. Khi cần giới hạn tổng thời gian, đặt thêm deadline ở tầng trên (ví dụ `TimeLimiter` của Resilience4j).

### 3.4 HTTP interface hoạt động thế nào

Bạn viết interface có annotation; khi khởi động, `HttpServiceProxyFactory` tạo một **proxy** (đối tượng đứng thay) cài đặt interface đó. Mỗi lần gọi method, proxy đọc annotation (`@GetExchange("/fees")`, `@RequestParam`), dựng request và chuyển cho `RestClient` bên dưới. Vì vậy mọi cấu hình của `RestClient` (base URL, timeout, status handler) áp dụng nguyên vẹn.

## 4. Sử dụng trong thực tế

Mục này dựng client cho API vận chuyển của ShopNow, từ cấu hình tới test.

### 4.1 Tạo RestClient dùng chung, có timeout

Đoạn code dưới đây tạo một bean `RestClient` riêng cho API vận chuyển. Để ý chỗ đặt hai loại timeout và việc dùng `RestClient.Builder` do Spring Boot cấu hình sẵn (đã có Jackson, Micrometer observation).

```java
@Configuration
class ShippingClientConfig {

    @Bean
    RestClient shippingRestClient(RestClient.Builder builder, ShippingProperties props) {
        HttpClient jdkClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))      // mở kết nối tối đa 2 s
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdkClient);
        factory.setReadTimeout(Duration.ofSeconds(3));      // chờ dữ liệu tối đa 3 s

        return builder
                .baseUrl(props.baseUrl())                   // https://api.shipping.vn/v2
                .defaultHeader("X-Api-Key", props.apiKey())
                .requestFactory(factory)
                .build();
    }
}

@ConfigurationProperties("shopnow.shipping")
record ShippingProperties(String baseUrl, String apiKey) {}
```

`RestClient.Builder` do Boot tiêm là **prototype**: mỗi chỗ tiêm nhận một builder mới, nên cấu hình cho API vận chuyển không lẫn sang API thanh toán. `RestClient` sau khi `build()` là thread-safe, tạo một lần và dùng chung, không tạo mới cho mỗi request.

Từ **Spring Boot 3.4**, bạn có thể đặt timeout mặc định cho mọi client do Boot tạo bằng thuộc tính `spring.http.client.connect-timeout` và `spring.http.client.read-timeout`. Cấu hình bằng code như trên vẫn hữu ích khi mỗi API cần timeout khác nhau.

### 4.2 Gọi GET và POST

Đoạn code dưới đây lấy phí giao hàng (GET có tham số) và tạo vận đơn (POST có body). Để ý `retrieve()` rồi `body(...)` để nhận object, và `toEntity(...)` khi cần đọc cả header.

```java
@Component
public class ShippingClient {
    private final RestClient rest;

    public ShippingClient(@Qualifier("shippingRestClient") RestClient rest) { this.rest = rest; }

    public ShippingFee quoteFee(String province, int weightGram) {
        return rest.get()
                .uri(b -> b.path("/fees")
                        .queryParam("province", province)     // tự mã hoá ký tự đặc biệt
                        .queryParam("weight", weightGram)
                        .build())
                .retrieve()
                .body(ShippingFee.class);
    }

    public Shipment createShipment(CreateShipmentRequest req) {
        ResponseEntity<Shipment> res = rest.post()
                .uri("/shipments")
                .contentType(MediaType.APPLICATION_JSON)
                .body(req)                                    // Jackson chuyển sang JSON
                .retrieve()
                .toEntity(Shipment.class);
        return res.getBody();
    }
}
```

Dùng `uri(b -> b.path(...).queryParam(...))` thay vì tự nối chuỗi: builder mã hoá đúng các ký tự như dấu cách, dấu tiếng Việt trong tên tỉnh, tránh lỗi và tránh chèn tham số lạ.

### 4.3 Xử lý lỗi 4xx và 5xx thành exception có nghĩa

Nếu để mặc định, nơi gọi phải bắt `HttpClientErrorException` và đọc mã lỗi, lộ chi tiết HTTP vào code nghiệp vụ. Cách tốt hơn là chuyển lỗi thành exception của miền nghiệp vụ ngay trong client. Đoạn code dưới đây tách phần cấu hình chung (base URL, header, status handler) vào một method `static` để test dùng lại được (mục 4.6). Để ý `defaultStatusHandler` áp dụng cho mọi lời gọi của client này.

```java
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
        return configure(builder, props)
                .requestFactory(shippingRequestFactory())   // timeout như mục 4.1
                .build();
    }
}
```

Ở tầng trên, `OrderService` chỉ cần biết `ShippingUnavailableException` (thử lại sau hoặc dùng phí mặc định) và `ProvinceNotSupportedException` (báo khách chọn địa chỉ khác). Lỗi timeout vẫn đến dưới dạng `ResourceAccessException`; bạn có thể bắt nó trong client và ném `ShippingUnavailableException` để nơi gọi xử lý một loại lỗi.

:::tip Ghi log lỗi kèm body nhưng có giới hạn
Body lỗi của đối tác thường chứa lý do cụ thể ("weight vượt 30kg"). Ghi nó vào log giúp điều tra rất nhanh, nhưng cắt ngắn (ví dụ 1.000 ký tự) và không ghi khi body có thể chứa dữ liệu cá nhân.
:::

### 4.4 Dùng HTTP interface cho gọn

Khi API có nhiều endpoint, khai báo interface giúp code đọc như danh sách endpoint. Đoạn code dưới đây khai báo client và tạo nó từ `RestClient` ở mục 4.1, nên vẫn giữ timeout và status handler.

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

Giờ `OrderService` chỉ tiêm `ShippingApi` và gọi `shippingApi.quoteFee("Hà Nội", 1200)`. Trong unit test của `OrderService`, mock interface này dễ hơn nhiều so với mock một chuỗi lời gọi fluent.

### 4.5 Truyền requestId sang API khác bằng interceptor

Để lần theo một request qua nhiều service, gửi kèm mã request trong header. Interceptor dưới đây lấy `requestId` từ MDC (xem [Logging trong Spring Boot](spring-boot-logging)) và gắn vào mọi lời gọi.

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

`RestClientCustomizer` áp dụng cho mọi `RestClient.Builder` mà Boot tạo, nên các client khác cũng tự có header này. Nếu project dùng Micrometer Tracing, `RestClient` tạo từ builder của Boot đã tự gửi header trace (`traceparent`), bạn không cần tự làm phần đó.

### 4.6 Test client mà không gọi API thật

`MockRestServiceServer` là server giả của Spring: nó thay thư viện HTTP thật của builder và trả response bạn định sẵn. Đoạn test dưới đây kiểm tra lỗi 404 được chuyển thành `ProvinceNotSupportedException`. Để ý `bindTo(builder)` được gọi **sau** `configure(...)` để server giả là thứ cuối cùng được gắn vào builder.

```java
class ShippingClientTest {
    private final ShippingProperties props =
            new ShippingProperties("https://api.shipping.test/v2", "test-key");

    @Test
    void provinceNotSupportedBecomesDomainException() {
        RestClient.Builder builder = ShippingClientConfig.configure(RestClient.builder(), props);
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        ShippingClient client = new ShippingClient(builder.build());

        server.expect(requestTo(startsWith("https://api.shipping.test/v2/fees")))
              .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> client.quoteFee("Hoàng Sa", 500))
                .isInstanceOf(ProvinceNotSupportedException.class);
        server.verify();   // chắc chắn request đã thật sự được gửi
    }
}
```

Test chạy trong vài mili giây, không cần khởi động Spring. Spring Boot cũng có `@RestClientTest` để tạo slice test với `MockRestServiceServer` tự gắn vào `RestClient.Builder`; nhưng nếu bean của bạn tự gọi `requestFactory(...)` sau đó (như mục 4.1), request factory thật sẽ đè lên server giả, nên cách `bindTo` thủ công ở trên an toàn hơn.

Lưu ý: vì server giả thay thư viện HTTP, test này **không** kiểm tra được timeout. Để test timeout, dùng server HTTP giả thật như WireMock với độ trễ cấu hình được.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây là nguyên nhân phổ biến của sự cố "service mình chết vì service người khác".

### 5.1 Không đặt timeout

- **Triệu chứng:** API đối tác chậm, service của bạn treo hoàn toàn, mọi endpoint đều chậm; thread dump thấy hàng trăm thread đứng ở `SocketInputStream.read` hoặc `HttpClient.send`.
- **Nguyên nhân:** client tạo bằng mặc định, không có read timeout.
- **Cách phát hiện:** review mọi chỗ tạo `RestTemplate`, `RestClient`, `WebClient`; metric `http.client.requests` có thời gian tối đa bằng hàng phút; thread dump lúc sự cố.
- **Cách sửa:** đặt connect timeout và read timeout cho **mọi** client, theo đặc điểm từng API; thêm bulkhead hoặc circuit breaker cho API quan trọng.

:::pitfall `new RestTemplate()` chờ vô hạn
`RestTemplate` tạo bằng constructor mặc định dùng `HttpURLConnection` với timeout bằng 0, tức không bao giờ hết giờ. Đây là một trong những nguyên nhân phổ biến nhất của sự cố dây chuyền giữa các service.
:::

### 5.2 Tạo client mới cho mỗi request

- **Triệu chứng:** độ trễ cao bất thường, số kết nối TCP ở trạng thái `TIME_WAIT` tăng vọt, đôi khi lỗi hết cổng (port).
- **Nguyên nhân:** gọi `RestClient.create()` hoặc `new RestTemplate()` bên trong method, mỗi lần tạo pool kết nối mới, không tái sử dụng kết nối và phải bắt tay TLS lại từ đầu.
- **Cách phát hiện:** `netstat`/`ss` thấy hàng nghìn kết nối tới cùng một host; profiler thấy nhiều thời gian trong bắt tay TLS.
- **Cách sửa:** tạo client một lần dưới dạng bean và tiêm vào nơi dùng.

### 5.3 Retry lời gọi không idempotent

- **Triệu chứng:** khách bị trừ tiền hai lần dù chỉ bấm một lần.
- **Nguyên nhân:** lời gọi POST trừ tiền bị read timeout; thực tế cổng thanh toán **đã xử lý xong**, chỉ là response về chậm. Code tự động retry, cổng thanh toán trừ tiền lần nữa.
- **Cách phát hiện:** đối soát thấy hai giao dịch giống nhau cách nhau vài giây; log có timeout ngay trước lần gọi thứ hai.
- **Cách sửa:** chỉ retry tự động cho lời gọi idempotent; với POST quan trọng, gửi **idempotency key** (ví dụ header `Idempotency-Key: ORD-1001`) nếu đối tác hỗ trợ, hoặc gọi API tra cứu trạng thái trước khi thử lại.

### 5.4 Coi mọi lỗi như nhau

- **Triệu chứng:** API trả 400 do dữ liệu sai nhưng hệ thống retry liên tục; hoặc 503 tạm thời nhưng hệ thống báo khách "địa chỉ không hợp lệ".
- **Nguyên nhân:** bắt `Exception` chung, không phân biệt lỗi do mình gửi sai (4xx, retry vô ích) và lỗi phía đối tác (5xx, timeout, có thể thử lại).
- **Cách phát hiện:** log thấy cùng một request 400 lặp lại nhiều lần; khách nhận thông báo lỗi không đúng bản chất.
- **Cách sửa:** chuyển lỗi thành exception nghiệp vụ riêng như mục 4.3; chỉ retry với 5xx, 429 và lỗi mạng.

### 5.5 Chặn event loop khi gọi đồng bộ trong WebFlux

- **Triệu chứng:** ứng dụng WebFlux chậm toàn bộ dù tải thấp.
- **Nguyên nhân:** gọi `RestClient` hoặc `RestTemplate` (đồng bộ) bên trong handler WebFlux, chiếm một trong số ít thread event loop.
- **Cách phát hiện:** BlockHound báo lời gọi blocking; thread dump thấy thread `reactor-http-nio` bị chặn ở I/O.
- **Cách sửa:** trong WebFlux dùng `WebClient`; trong Spring MVC dùng `RestClient`. Chi tiết ở [mô hình đồng thời trong Spring](spring-concurrency-models).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn client và quyết định gọi đồng bộ hay chuyển sang cách khác.

| Tình huống | Lựa chọn | Lý do |
|---|---|---|
| Ứng dụng Spring MVC mới, Boot 3.2+ | `RestClient` | Đồng bộ, API hiện đại, không cần Reactor |
| API có nhiều endpoint, muốn code gọn | HTTP interface trên `RestClient` | Khai báo rõ ràng, dễ mock |
| Ứng dụng WebFlux hoặc cần streaming | `WebClient` | Non-blocking, không chặn event loop |
| Code cũ dùng `RestTemplate` chạy ổn | Giữ, nhưng kiểm tra timeout | Viết lại không mang lại giá trị ngay |
| Gọi song song 3 API trong một request MVC | `RestClient` + virtual thread hoặc executor | Đơn giản hơn chuyển hẳn sang reactive |

**Đồng bộ qua HTTP hay bất đồng bộ qua message?**

| Câu hỏi | Nếu "có" |
|---|---|
| Người dùng cần kết quả ngay trong response? | HTTP đồng bộ (tính phí ship để hiển thị) |
| Việc có thể làm sau vài giây, bên kia có thể ngừng vài phút? | Message queue (gửi email xác nhận) |
| Cần đảm bảo không mất yêu cầu khi bên kia lỗi? | Message queue hoặc outbox |

Chọn thư viện HTTP bên dưới: JDK `HttpClient` (có sẵn từ Java 11, hỗ trợ HTTP/2) đủ cho đa số trường hợp; Apache HttpClient 5 cho nhiều tuỳ chỉnh về pool (số kết nối tối đa theo host, thời gian sống của kết nối). Nếu có Apache HttpClient trong classpath, Spring Boot ưu tiên dùng nó cho `RestClient.Builder`.

## 7. Góc phỏng vấn

Câu hỏi về HTTP client thường mở đầu bằng "dùng gì để gọi API" và nhanh chóng chuyển sang timeout, retry: đó là phần phân biệt người đã vận hành production.

:::interview "RestTemplate, WebClient và RestClient khác nhau thế nào? Dự án mới bạn chọn cái nào?"
**Câu trả lời tốt:** `RestTemplate` đồng bộ, API cũ, đang ở chế độ bảo trì. `WebClient` là reactive, thuộc WebFlux, hợp ứng dụng WebFlux và streaming nhưng kéo theo Reactor. `RestClient` (Spring 6.1, Boot 3.2+) đồng bộ như `RestTemplate` nhưng có API fluent như `WebClient`. Với ứng dụng Spring MVC mới, tôi chọn `RestClient`, thường kèm HTTP interface cho API có nhiều endpoint. Dù chọn cái nào, tôi luôn đặt connect timeout và read timeout, tạo client một lần dạng bean và chuyển lỗi 4xx/5xx thành exception nghiệp vụ.

**Câu trả lời bị trừ điểm:** "WebClient nhanh hơn nên luôn dùng WebClient", hoặc không nhắc tới timeout.
:::

:::interview "API thanh toán bị timeout khi trừ tiền. Bạn có retry không?"
**Câu trả lời tốt:** Không retry mù quáng. Timeout không có nghĩa là thất bại: đối tác có thể đã trừ tiền xong. Chỉ retry nếu lời gọi idempotent, tức là gửi idempotency key mà đối tác hỗ trợ; nếu không, gọi API tra cứu trạng thái giao dịch rồi mới quyết định, hoặc đánh dấu đơn "chờ xác nhận" và đối soát sau. Lỗi 4xx thì không retry vì gửi lại vẫn sai.

**Câu trả lời bị trừ điểm:** "Retry 3 lần là xong".
:::

## Key takeaways

- Ứng dụng Spring MVC mới nên dùng `RestClient` (Boot 3.2+); `WebClient` cho WebFlux; `RestTemplate` chỉ còn bảo trì.
- Luôn đặt connect timeout và read timeout; thiếu timeout, một API chậm có thể chiếm hết thread và kéo sập service.
- Tạo client một lần dạng bean, dùng chung; không tạo mới cho mỗi request.
- Chuyển lỗi 4xx/5xx và timeout thành exception nghiệp vụ ngay trong client để code gọi không phụ thuộc chi tiết HTTP.
- Chỉ retry lời gọi idempotent; với POST trừ tiền, dùng idempotency key hoặc tra cứu trạng thái trước.
- HTTP interface (`@GetExchange`) giúp client gọn và dễ mock; `@RestClientTest` test client mà không gọi API thật.
