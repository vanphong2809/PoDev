---
id: art-spring-cloud-microservices
slug: spring-cloud-microservices
title: "Spring Cloud cho microservice: Config, service discovery, LoadBalancer và Gateway"
summary: "Cách dùng Spring Cloud đúng chỗ cho hệ thống microservice: Config Server & @RefreshScope/Bus, độ trễ registry Eureka, @LoadBalanced RestClient, Spring Cloud Gateway, test refresh và phân định rõ với Kubernetes."
topic: spring
subtopic: "Spring Cloud"
level: advanced
readTimeMin: 26
tags: [spring-cloud, config-server, service-discovery, eureka, spring-cloud-gateway, load-balancer]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-45, q-spring-46]
relatedArticles: [spring-rest-client, spring-boot-autoconfiguration, system-design-resilience, kubernetes-config-probes-resources]
---

Tách một monolith ra thành 12 microservice kéo theo ngay bốn câu hỏi hạ tầng: service tồn kho đang nằm ở IP nào, sửa một URL đối tác phải deploy lại mấy service, chia tải giữa các instance ra sao và đặt cửa xác thực chung ở đâu. **Spring Cloud** giải trọn bộ bốn bài toán đó theo đúng phong cách Spring Boot — nhưng nếu bạn đang chạy trên Kubernetes mà bê nguyên Eureka và LoadBalancer lên, bạn chỉ vừa tạo ra hai nguồn sự thật đánh nhau. Bài này đi sâu vào cơ chế, độ trễ ẩn, cách triển khai trên Boot 3 và ranh giới rõ ràng với Kubernetes.

*(Đã biết vai trò của Config Server, Eureka và Gateway? Bạn có thể nhảy thẳng sang Mục 2 để xem cơ chế refresh và độ trễ 2–3 phút của registry, Mục 3.2 cho bẫy Java `record` với `@RefreshScope` và Mục 5 cho ma trận quyết định trên Kubernetes.)*

## 1. Tổng quan: bài toán và bản chất của Spring Cloud

### 1.1 Vấn đề thực tế khi tách microservice

**ShopNow** tách monolith thành 12 service (`order`, `inventory`, `payment`, `shipping`...) triển khai trên cụm máy ảo (VM), mỗi service chạy 2–6 instance. Chỉ sau vài tháng vận hành, bốn rắc rối lặp đi lặp lại:
- **Cấu hình rải rác:** đổi URL cổng thanh toán phải sửa `application.yml`, build và deploy lại 4 service; một lần quên 1 service khiến 25% giao dịch gọi nhầm vào URL cũ suốt 2 giờ.
- **Địa chỉ IP biến động:** scale `inventory-service` từ 2 lên 6 instance phải cập nhật tay danh sách IP ở cả `order-service` lẫn load balancer.
- **Điểm nghẽn ở load balancer trung gian:** mọi lời gọi nội bộ giữa các service phải đi vòng qua một load balancer tập trung, vừa tăng thêm 1 hop mạng vừa thành điểm lỗi duy nhất (SPOF).
- **Không có cửa vào thống nhất:** ứng dụng mobile phải nhớ địa chỉ 5 service, còn mỗi service tự viết lại logic kiểm tra JWT và rate limit theo một kiểu riêng.

### 1.2 Spring Cloud là gì và đứng ở đâu trong hệ thống

**Spring Cloud** là tập các dự án xây trên Spring Boot để giải quyết bài toán hạ tầng của hệ thống phân tán, phát hành đồng bộ theo từng **release train** (ví dụ `2023.0`, `2024.0`) quản lý qua BOM `spring-cloud-dependencies` tương thích với từng dải phiên bản Spring Boot.

Bốn mảnh ghép cốt lõi tạo thành xương sống của kiến trúc:
- **Spring Cloud Config:** `Config Server` đọc cấu hình tập trung từ Git (hoặc Vault) theo `{application}/{profile}/{label}` (nhánh/tag Git) và cho phép làm mới lúc chạy.
- **Service Discovery (Eureka / Consul):** registry trung tâm nơi các instance tự đăng ký địa chỉ kèm heartbeat; caller tra cứu theo tên logic (`inventory-service`) thay vì IP cứng.
- **Spring Cloud LoadBalancer:** **client-side load balancing** — chính service gọi chọn một instance trong danh sách tải từ registry mà không cần load balancer trung gian.
- **Spring Cloud Gateway:** API Gateway duy nhất định tuyến request, xác thực JWT tập trung, giới hạn tần suất (rate limit), CORS và ghi log truy cập; có thể kết hợp thêm **Spring Cloud CircuitBreaker** (bọc Resilience4j) cho các lời gọi nội bộ.

```text
            Mobile / Web
                 │
          ┌──────▼──────┐        ┌───────────────┐
          │   Gateway   │<──────>│ Eureka        │ registry: tên -> IP
          └──────┬──────┘        └───────▲───────┘
        /orders  │  /products            │ đăng ký + heartbeat
      ┌──────────▼──┐  LoadBalancer ┌────┴────────┐
      │ order-svc   │──────────────>│ inventory   │ x6 instance
      └──────┬──────┘ chọn instance └─────────────┘
             │ đọc cấu hình lúc khởi động
      ┌──────▼──────┐
      │Config Server│──> Git repo shopnow-config
      └─────────────┘
```

## 2. Kiến trúc và cơ chế hoạt động

Mô hình tư duy quan trọng nhất khi vận hành Spring Cloud: **mọi thành phần đều chỉ là bản sao có độ trễ** của sự thật gốc. Cấu hình trong JVM là bản sao của Git; danh sách instance trong `order-service` là bản sao của Eureka; còn Eureka lại là bản sao có độ trễ của trạng thái thực các instance. Vì vậy mọi thiết kế đều phải trả lời: *bản sao này có thể cũ tối đa bao lâu, và nếu nguồn gốc mất kết nối thì hệ thống xử sự ra sao?*

| Tham số / Khái niệm | Vai trò | Giá trị mặc định đáng chú ý |
|---|---|---|
| `spring.config.import` | Khai báo nạp từ Config Server (mặc định từ train 2020.0, bỏ `bootstrap.yml`) | `configserver:http://...` |
| `@RefreshScope` | Scope proxy đặc biệt: huỷ bean khi refresh và tạo lại ở lần gọi kế tiếp | — |
| **Spring Cloud Bus** | Phát tán `RefreshRemoteApplicationEvent` tới mọi pod qua RabbitMQ/Kafka | `POST /actuator/busrefresh` |
| `eureka.instance.lease-renewal-interval-in-seconds` | Chu kỳ instance gửi heartbeat gia hạn lease | `30` giây |
| `eureka.instance.lease-expiration-duration-in-seconds` | Quá hạn không thấy heartbeat → server gạch tên | `90` giây |
| `eureka.client.registry-fetch-interval-seconds` | Chu kỳ client tải lại danh sách registry | `30` giây |
| LoadBalancer client cache | Bộ nhớ đệm danh sách instance phía client | `35` giây (TTL mặc định) |

### 2.1 Config Server: thứ tự ưu tiên và cơ chế Refresh lúc chạy

1. **Nạp lúc khởi động:** Config Server clone repo Git (ví dụ `shopnow-config`) xuống đĩa cục bộ và chạy `git fetch` khi cần. Trong pha chuẩn bị `Environment`, `order-service` gọi `GET /order-service/prod/main`.
2. **Thứ tự ghép file (ưu tiên giảm dần):** `order-service-prod.yml` > `application-prod.yml` > `order-service.yml` > `application.yml`. Điểm rất dễ bất ngờ: file **có profile** luôn thắng file không có profile, nên `application-prod.yml` dùng chung sẽ ghi đè `order-service.yml`. Biến môi trường và tham số dòng lệnh vẫn giữ quyền ưu tiên cao hơn theo chuẩn Spring Boot.
3. **Khi Config Server sập lúc khởi động:** dùng `optional:configserver:...` khiến service vẫn khởi động bằng giá trị mặc định cục bộ (nguy hiểm nếu trỏ nhầm môi trường); bỏ `optional:` và bật `spring.cloud.config.fail-fast=true` kèm `spring-retry` giúp service thử lại vài lần rồi dừng hẳn thay vì chạy sai cấu hình.

Sửa file trên Git **không tự động** cập nhật các service đang chạy. Để áp dụng cho toàn bộ replica, bạn kích hoạt refresh qua **Spring Cloud Bus**:

```flow
title: Refresh cấu hình toàn cụm qua Spring Cloud Bus
actors: Admin, OrderSvc #1, Bus (Kafka/RMQ), OrderSvc #2
Admin -> OrderSvc #1: POST /actuator/busrefresh | Sau khi merge PR vào repo shopnow-config.
OrderSvc #1 -> Bus (Kafka/RMQ): phát RefreshRemoteApplicationEvent | Lan truyền tới mọi instance cùng service.
Bus (Kafka/RMQ) -> OrderSvc #2: nhận sự kiện refresh
OrderSvc #1 -> OrderSvc #1: ContextRefresher đọc lại Config Server | So diff tìm khoá thay đổi.
OrderSvc #2 -> OrderSvc #2: ContextRefresher đọc lại Config Server
note: Trên mỗi pod: phát EnvironmentChangeEvent -> rebind JavaBean @ConfigurationProperties & huỷ cache @RefreshScope
OrderSvc #2 -> OrderSvc #2: request kế tiếp gọi proxy @RefreshScope | Tạo mới bean với cấu hình mới.
```

Ba giới hạn bắt buộc phải biết khi dùng refresh nóng:
- **Không phải mọi bean đều nhận giá trị mới:** `@Value` trong bean singleton thường không đổi; `@ConfigurationProperties` dạng Java `record` (bất biến, constructor binding) không thể rebind tại chỗ trừ khi đặt trong `@RefreshScope`; các tài nguyên đã khởi tạo như kích thước pool HikariCP cũng không đổi.
- **Cửa sổ lệch cấu hình:** các pod refresh không cùng một mili giây, nên trong vài giây sẽ có pod chạy giá trị mới và pod chạy giá trị cũ. Không dùng refresh cho thay đổi không tương thích ngược (như đổi schema message giữa hai service).
- **Trễ nhẹ tức thời:** bean `@RefreshScope` tạo lại theo kiểu lười (lazy) ở request tiếp theo nên request đó có thể tăng nhẹ độ trễ.

### 2.2 Eureka Discovery, Client-side LoadBalancer và độ trễ 2–3 phút

Nhìn lại bảng mốc thời gian mặc định ở trên: nếu một instance `inventory-service` bị `SIGKILL` hoặc mất điện (không kịp gửi lệnh huỷ đăng ký), nó có thể tồn tại trong danh sách của `order-service` tới **2–3 phút** (90 s hết hạn lease ở Eureka + 30 s client fetch + 35 s cache LoadBalancer).

Ngoài ra, Eureka bật mặc định **Self-preservation mode**: nếu tỷ lệ heartbeat toàn cụm sụt đột ngột (dấu hiệu đứt mạng giữa Eureka và các service), server sẽ **ngừng xoá** các instance quá hạn để tránh trả về danh sách rỗng — ưu tiên tính sẵn sàng hơn độ chính xác tức thì.

Khi `RestClient.Builder` gắn `@LoadBalanced`, interceptor sẽ nhận diện `http://inventory-service/stock/42`, hỏi `ServiceInstanceListSupplier` danh sách instance, chạy thuật toán chọn (mặc định **round robin**) rồi viết lại URL thành IP thật (`http://10.0.3.17:8080/stock/42`). Sơ đồ dưới cho thấy điều gì xảy ra nếu không có timeout ngắn và retry:

```flow
title: Instance chết đột ngột, độ trễ registry và cách LoadBalancer tự cứu
actors: OrderService, LB Cache, Eureka, Inventory #2 (chết)
Inventory #2 (chết) -> Inventory #2 (chết): OOM / SIGKILL (không kịp deregister)
note Eureka: Chờ tới 90s hết lease + 30s fetch + 35s LB cache -> ~2-3 phút mới biến mất!
OrderService -> LB Cache: chọn instance cho inventory-service
LB Cache --> OrderService: trả 10.0.3.17 (Inventory #2 - vẫn còn trong cache)
OrderService -x Inventory #2 (chết): GET /stock/42 -> Connection refused / Timeout (1s) | Connect timeout ngắn giúp thoát nhanh.
OrderService -> LB Cache: LoadBalancer Retry (cho GET idempotent) | Chọn sang instance khoẻ #1 (10.0.3.18).
LB Cache --> OrderService: trả 10.0.3.18 -> 200 OK | Request thành công, người dùng không thấy lỗi.
```

Vì độ trễ là bản chất của discovery dựa trên heartbeat, mọi lời gọi nội bộ đều **bắt buộc** đi kèm connect/read timeout ngắn, retry sang instance khác cho thao tác idempotent (`spring.cloud.loadbalancer.retry`) và circuit breaker (xem [Resilience](system-design-resilience)).

### 2.3 Spring Cloud Gateway: luồng xử lý request

Spring Cloud Gateway truyền thống chạy trên **WebFlux + Netty** (non-blocking). Từ release train `2023.0`, Spring bổ sung thêm **Gateway Server MVC** chạy trên Spring MVC cho các team không muốn đụng reactive.

Mỗi request đi qua Gateway theo 5 bước:

```text
GET /api/orders/1001
 1. Route match : Predicate Path=/api/orders/** -> chọn route "orders"
 2. Pre-filter  : xác thực JWT, Redis RateLimiter, StripPrefix=1, RequestId
 3. Forward     : uri lb://order-service -> LoadBalancer chọn IP thật
 4. Post-filter : thêm security header, ghi metric và access log
 5. Response    : trả kết quả về Mobile / Web
```

Với bản WebFlux, mọi request đều chia sẻ số lượng nhỏ thread event loop (`reactor-http-nio-*`). Chỉ cần một filter tự viết gọi JDBC, `RestTemplate` hay `.block()`, toàn bộ cổng vào của hệ thống sẽ nghẽn cứng dù CPU đang rảnh.

## 3. Triển khai thực tế và kiểm thử

Mục này triển khai các mảnh ghép chính cho cụm VM của ShopNow trên **Java 21 + Spring Boot 3.4 + Spring Cloud 2024.0**, kèm bài test tích hợp kiểm chứng cơ chế refresh.

### 3.1 BOM phiên bản và Config Server đọc từ Git

Nhập BOM `spring-cloud-dependencies` khớp với phiên bản Boot đang dùng. Tuyệt đối **không tắt** bộ kiểm tra tương thích (`spring.cloud.compatibility-verifier.enabled`) chỉ để ép ứng dụng khởi động:

```xml
<properties>
  <spring-cloud.version>2024.0.1</spring-cloud.version>
</properties>
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.springframework.cloud</groupId>
      <artifactId>spring-cloud-dependencies</artifactId>
      <version>${spring-cloud.version}</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
```

Dựng Config Server với `clone-on-start: true` (lỗi kết nối Git biết ngay lúc boot thay vì đợi tới request đầu tiên) và dùng Git token chỉ có quyền đọc:

```java
@SpringBootApplication
@EnableConfigServer
public class ConfigServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(ConfigServerApplication.class, args);
    }
}
```

```yaml
server:
  port: 8888
spring:
  cloud:
    config:
      server:
        git:
          uri: https://git.shopnow.vn/platform/shopnow-config.git
          default-label: main
          clone-on-start: true
          timeout: 5
          username: ${GIT_USER}
          password: ${GIT_TOKEN}
```

Không lưu mật khẩu DB hay API key dạng plaintext trong Git: mã hoá bằng `{cipher}...`, kết nối backend HashiCorp Vault, hoặc để secret ở Secret Manager riêng và repo chỉ giữ tên tham chiếu.

### 3.2 Config Client, `@RefreshScope` và cách sửa bẫy Java `record`

Phía `order-service` bật `fail-fast: true` kèm retry (cần thêm dependency `spring-retry` vào classpath):

```yaml
spring:
  application:
    name: order-service
  config:
    import: "configserver:http://config.shopnow.internal:8888"
  cloud:
    config:
      fail-fast: true               # lỗi kết nối -> không khởi động bằng cấu hình mặc định sai
      retry:
        max-attempts: 6
        initial-interval: 1000
        multiplier: 1.5
management:
  endpoints:
    web:
      exposure:
        include: health, refresh, busrefresh
```

Bẫy rất phổ biến trên Java 21: khai báo `@ConfigurationProperties` dạng `record` mà quên `@RefreshScope` sẽ khiến giá trị **đứng yên không đổi** sau khi gọi refresh, vì rebinder không gọi được setter trên record bất biến. Giải pháp sạch là gắn `@RefreshScope` lên bean cấu hình (hoặc chuyển sang class JavaBean có setter):

```java
@RefreshScope // bắt buộc với record bất biến để tạo lại bean khi có sự kiện refresh
@ConfigurationProperties("shopnow.checkout")
public record CheckoutProperties(boolean newPromotionEngine, int maxItemsPerOrder) {}

@Service
class CheckoutService {
    private final CheckoutProperties props; // Spring tiêm proxy của @RefreshScope

    CheckoutService(CheckoutProperties props) {
        this.props = props;
    }

    boolean useNewEngine() {
        return props.newPromotionEngine(); // luôn đọc bản mới nhất sau refresh
    }
}
```

### 3.3 Eureka Client, `@LoadBalanced` RestClient HTTP Interface và Gateway

Trên `inventory-service`, rút ngắn các mốc heartbeat để giảm cửa sổ gọi nhầm instance chết (chấp nhận tăng nhẹ lưu lượng heartbeat về 2 Eureka peer):

```yaml
spring:
  application:
    name: inventory-service
eureka:
  client:
    service-url:
      defaultZone: http://eureka-1:8761/eureka/,http://eureka-2:8761/eureka/
    registry-fetch-interval-seconds: 10
  instance:
    prefer-ip-address: true
    lease-renewal-interval-in-seconds: 10
    lease-expiration-duration-in-seconds: 30
```

Phía `order-service`, dùng **`@LoadBalanced RestClient.Builder`** kết hợp **HTTP Interface (`@HttpExchange`)** thay cho Spring Cloud OpenFeign (nhóm phát triển đã đưa OpenFeign về trạng thái *feature complete* và khuyến nghị dùng HTTP Interface cho code mới — xem thêm [RestClient](spring-rest-client)):

```java
@Configuration
class InventoryClientConfig {
    @Bean
    @LoadBalanced
    RestClient.Builder loadBalancedBuilder() {
        return RestClient.builder();
    }

    @Bean
    InventoryApi inventoryApi(@LoadBalanced RestClient.Builder builder) {
        RestClient rest = builder
                .baseUrl("http://inventory-service") // tên logic trong Eureka, không phải IP
                .requestFactory(timeouts(Duration.ofSeconds(1), Duration.ofSeconds(2)))
                .build();
        return HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest))
                .build().createClient(InventoryApi.class);
    }
}

@HttpExchange("/stock")
interface InventoryApi {
    @PostExchange("/reservations")
    Reservation reserve(@RequestBody ReserveRequest req);
}
```

Cuối cùng là cấu hình **Spring Cloud Gateway** làm cửa vào với `lb://` routing, `StripPrefix` và Redis `RequestRateLimiter` (lưu ý từ release train `2025.0`, tiền tố WebFlux đổi sang `spring.cloud.gateway.server.webflux.*`; luôn kiểm tra đúng phiên bản train đang dùng):

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: orders
          uri: lb://order-service
          predicates:
            - Path=/api/orders/**
          filters:
            - StripPrefix=1
            - name: RequestRateLimiter
              args:
                redis-rate-limiter.replenishRate: 20
                redis-rate-limiter.burstCapacity: 40
                key-resolver: "#{@userKeyResolver}"
```

```java
@Bean
KeyResolver userKeyResolver() {
    // Đếm theo user đã xác thực; chưa đăng nhập thì theo IP (nhớ cấu hình X-Forwarded-For an toàn nếu đứng sau proxy)
    return exchange -> exchange.getPrincipal()
            .map(Principal::getName)
            .switchIfEmpty(Mono.fromSupplier(() ->
                    exchange.getRequest().getRemoteAddress().getAddress().getHostAddress()));
}
```

Lưu ý bảo mật: xác thực JWT ở Gateway chỉ chặn sớm request bất hợp lệ. Các service phía sau **vẫn phải kiểm tra quyền sở hữu dữ liệu** (authorization) vì request nội bộ có thể không đi qua Gateway.

### 3.4 Kiểm chứng cơ chế `@RefreshScope` trong CI

Đừng đợi tới hôm đổi feature flag trên production mới phát hiện refresh không ăn — viết ngay test gọi trực tiếp `ContextRefresher`:

```java
@SpringBootTest(properties = "shopnow.checkout.max-items-per-order=50")
class CheckoutConfigRefreshIT {
    @Autowired ConfigurableEnvironment env;
    @Autowired ContextRefresher refresher;
    @Autowired CheckoutService checkout;

    @Test
    void updatesRecordPropertiesAfterRefresh() {
        assertThat(checkout.maxItems()).isEqualTo(50);

        // Giả lập giá trị mới trả về từ Config Server rồi kích hoạt refresh
        env.getPropertySources().addFirst(
                new MapPropertySource("override", Map.of("shopnow.checkout.max-items-per-order", "20")));
        refresher.refresh();

        assertThat(checkout.maxItems()).isEqualTo(20);
    }
}
```

## 4. Bẫy thường gặp và sự cố

### 4.1 Config Server trở thành điểm lỗi duy nhất lúc khởi động

- **Triệu chứng:** Config Server bảo trì hoặc gặp lỗi đúng lúc autoscale/deploy; toàn bộ pod mới không khởi động được, hoặc tệ hơn là khởi động bằng cấu hình mặc định sai (trỏ về DB `localhost` hoặc staging).
- **Nguyên nhân:** chỉ chạy 1 instance Config Server; hoặc dùng `optional:configserver:` kèm giá trị mặc định nguy hiểm trong `application.yml`.
- **Cách phát hiện:** log khởi động báo `Could not locate PropertySource`; ứng dụng báo lỗi kết nối tới host mặc định.
- **Cách sửa:** triển khai tối thiểu 2 instance Config Server sau load balancer với `clone-on-start: true` (vẫn phục vụ từ bản clone trên đĩa khi Git tạm lỗi); tắt `optional:`, bật `fail-fast: true` kèm `spring-retry`.

### 4.2 Gọi refresh trả về 200 nhưng hành vi không đổi (hoặc chỉ đổi 1 pod)

- **Triệu chứng:** merge PR vào repo config và gọi `/actuator/refresh`, response liệt kê đúng tên property đã đổi, nhưng chỉ 1/6 pod áp dụng hoặc không pod nào đổi hành vi.
- **Nguyên nhân:** gọi `/actuator/refresh` qua load balancer (chỉ chạm đúng 1 pod); hoặc bean dùng `@Value` trên singleton thường / `@ConfigurationProperties` dạng `record` nhưng thiếu `@RefreshScope`.
- **Cách phát hiện:** đối chiếu `/actuator/env` và `/actuator/configprops` trên từng pod; viết test với `ContextRefresher` như Mục 3.4.
- **Cách sửa:** dùng Spring Cloud Bus (`/actuator/busrefresh`) để lan truyền toàn cụm; đặt bean đọc cấu hình động trong `@RefreshScope` (hoặc dùng JavaBean có setter). Với feature flag phức tạp cần bật/tắt tức thì theo phần trăm user, hãy dùng hệ thống feature flag chuyên dụng.

### 4.3 Gọi vào instance đã chết suốt 1–3 phút sau khi pod crash

- **Triệu chứng:** một instance `inventory-service` bị crash đột ngột, suốt 2 phút sau đó khoảng 1/N request đặt hàng văng `ConnectException` hoặc timeout.
- **Nguyên nhân:** độ trễ cộng dồn giữa Eureka lease expiration (90 s), registry fetch (30 s) và LoadBalancer cache (35 s); instance chết đột ngột không kịp gửi deregister.
- **Cách phát hiện:** biểu đồ `http.client.requests` báo lỗi kết nối tập trung vào đúng một IP đã dừng; dashboard Eureka vẫn hiển thị instance đó `UP`.
- **Cách sửa:** đặt connect/read timeout ngắn, bật `spring.cloud.loadbalancer.retry` sang instance khác cho lời gọi idempotent, gắn circuit breaker, rút ngắn chu kỳ heartbeat và cấu hình graceful shutdown để pod kịp deregister khi deploy.

:::pitfall Tuyệt đối không coi service registry là nguồn sự thật tức thì
Registry dựa trên heartbeat luôn có độ trễ từ vài chục giây đến vài phút (và Eureka còn dừng xoá khi vào self-preservation mode). Mọi lời gọi giữa các microservice phải được thiết kế với giả định danh sách IP nhận được có thể chứa instance đã chết bất cứ lúc nào.
:::

### 4.4 Chồng Eureka và LoadBalancer lên trên Kubernetes

- **Triệu chứng:** sau khi chuyển hệ thống lên Kubernetes nhưng vẫn giữ Eureka, thường xuyên xuất hiện lỗi gọi vào IP pod cũ vừa bị thay thế và phân tải lệch giữa các pod.
- **Nguyên nhân:** hai hệ thống discovery không đồng bộ chạy chồng lên nhau — Kubernetes theo dõi bằng readiness probe và cập nhật `Endpoints` ngay lập tức, trong khi Eureka vẫn chờ hết chu kỳ heartbeat; chưa kể LoadBalancer client chồng lên `kube-proxy`.
- **Cách phát hiện:** số lượng instance trên `/eureka/apps` lệch với `kubectl get endpoints`; log xuất hiện lỗi nối vào IP pod đã bị terminate.
- **Cách sửa:** trên Kubernetes, bỏ hẳn Eureka và gọi thẳng qua Kubernetes Service DNS (`http://inventory-service.shop.svc.cluster.local`). Nếu thật sự cần chọn instance phía client (ví dụ zone-aware routing), dùng Spring Cloud Kubernetes đọc trực tiếp từ Kubernetes API thay vì chạy thêm cụm Eureka.

### 4.5 Chặn event loop Netty trong filter của Gateway WebFlux

- **Triệu chứng:** chỉ một service phía sau (hoặc DB kiểm tra quyền) chậm lại nhưng toàn bộ các route khác đi qua Gateway đều treo cứng, trong khi CPU của Gateway rất thấp.
- **Nguyên nhân:** viết custom `GlobalFilter` trên Gateway WebFlux nhưng gọi thao tác blocking (`JdbcTemplate`, `RestTemplate`, `.block()`) làm chiếm chết thread `reactor-http-nio-*`.
- **Cách phát hiện:** thread dump thấy các thread `reactor-http-nio-*` ở trạng thái `WAITING` / `RUNNABLE` trên socket I/O; tích hợp **BlockHound** trong integration test để bắt ngay lời gọi blocking.
- **Cách sửa:** dùng hoàn toàn client non-blocking (`WebClient`, Reactive Redis) trong filter; hoặc chuyển sang **Gateway Server MVC** nếu đội chưa quen lập trình reactive. Giữ Gateway mỏng, không nhồi nghiệp vụ vào đây.

## 5. Trade-off, so sánh và khi nào không dùng

Sai lầm tốn kém nhất của các team chuyển lên Kubernetes là vẫn giữ nguyên bộ Spring Cloud thời chạy máy ảo. Bảng dưới phân định rõ phần nào Kubernetes đã làm thay:

| Bài toán | Triển khai trên VM | Triển khai trên Kubernetes |
|---|---|---|
| Cấu hình tập trung | **Spring Cloud Config** (Git) | **ConfigMap / Secret** (`spring.config.import=configtree:`); chỉ giữ Config Server nếu cần quản trị Git + refresh nóng |
| Service discovery | **Eureka** hoặc Consul | **Kubernetes Service + DNS** — bỏ Eureka |
| Load balancing | **Spring Cloud LoadBalancer** | **Kubernetes Service (`kube-proxy`)** hoặc Service Mesh (Envoy) |
| API Gateway | **Spring Cloud Gateway** | **Ingress / Gateway API** cho route cơ bản; đặt Spring Cloud Gateway phía sau chỉ khi cần filter viết bằng Java |
| Retry / Circuit breaker | **Resilience4j** | Resilience4j hoặc Service Mesh |
| Quản lý bí mật | `{cipher}` / Vault | External Secrets / Vault |

So sánh nhanh khi chọn tầng API Gateway:

| Tiêu chí | Spring Cloud Gateway | Ingress Controller (NGINX) | Managed Gateway (AWS / Kong) |
|---|---|---|---|
| Logic tuỳ biến | Viết Java/Spring, tái sử dụng lib của team | Hạn chế (annotation, Lua) | Plugin / cấu hình |
| Chi phí vận hành | Tự vận hành & scale như 1 service lõi | Gần như có sẵn trong K8s | Cloud/vendor vận hành, tính phí theo request |
| Phù hợp nhất khi | Team Java cần auth/routing custom phức tạp | Định tuyến L7 cơ bản | Muốn ít vận hành cho Public API |

**Khi nào KHÔNG nên dùng (phần lớn) Spring Cloud:**
- **Hệ thống chạy trên Kubernetes:** bỏ ngay Eureka để tránh duy trì hai registry lệch pha; dùng ConfigMap/Secret cho các cấu hình tĩnh thay vì dựng thêm Config Server + RabbitMQ/Kafka Bus.
- **Hệ thống nhỏ 2–4 service:** biến môi trường + Load Balancer của cloud là quá đủ; thêm Config Server, Eureka, Bus làm gánh nặng vận hành lớn hơn nhiều so với giá trị mang lại.

Cây quyết định nhanh:

```text
Hệ thống chạy trên Kubernetes?
├─ Có -> Discovery & LB: K8s Service (BỎ Eureka)
│        Config: ConfigMap/Secret (chỉ giữ Config Server nếu cần Git+refresh)
│        Gateway: Ingress/Gateway API (+ Spring Cloud Gateway nếu cần logic Java)
└─ Không (VM / Bare-metal) -> Config Server + Eureka/Consul + LoadBalancer + Gateway
Mọi mô hình đều BẮT BUỘC: timeout ngắn, retry cho idempotent, circuit breaker
```

## 6. Vận hành production

### 6.1 Tính sẵn sàng cao (HA) và Metric cần theo dõi

- **Config Server:** tối thiểu 2 instance sau LB, bật `clone-on-start: true`; cảnh báo khi thời gian phản hồi tăng hoặc lỗi `git fetch`.
- **Eureka:** tối thiểu 2–3 node sao chép ngang hàng đặt khác AZ; theo dõi trạng thái self-preservation và độ lệch giữa số instance đăng ký với số VM thực tế.
- **Gateway:** tối thiểu 2–3 instance có autoscaling — đây là nút giao thông cho 100% traffic nên cần theo dõi sát nhất.

| Nguồn / Metric | Nội dung theo dõi | Hành động khi bất thường |
|---|---|---|
| `spring.cloud.gateway.requests` | Lưu lượng, p99 và mã lỗi theo `routeId` | Khoanh vùng ngay route/service downstream đang lỗi |
| `/actuator/gateway/routes` | Danh sách route thực tế đang nạp | Đối chiếu khi nghi cấu hình route không ăn |
| `http.client.requests` (`uri`, `outcome`) | Lỗi kết nối và độ trễ lời gọi nội bộ | Phát hiện client đang gọi vào instance đã chết |
| `/eureka/apps` | Danh sách instance đang `UP` | So sánh với hệ thống quản lý hạ tầng |
| `/actuator/configprops` & `/actuator/env` | Giá trị cấu hình đang bind trong JVM | Xác nhận sau mỗi đợt `busrefresh` trên mọi pod |
| Header `X-RateLimit-Remaining` | Hạn mức còn lại của client | Tinh chỉnh `replenishRate` / `burstCapacity` |

### 6.2 Quy trình đổi cấu hình an toàn và Case Study

Mọi thay đổi trong repo `shopnow-config` phải đi qua đúng 4 bước như đổi code: **(1) Pull Request có review → (2) áp dụng & test ở staging → (3) merge nhánh production và gọi `busrefresh` (hoặc rolling deploy nếu key không refresh nóng được) → (4) theo dõi metric 10–15 phút, sẵn sàng `git revert` + refresh lại**.

**Case study (kịch bản minh hoạ):** đội giảm `max-items-per-order` từ 50 xuống 20 và bấm refresh, endpoint báo 200 OK nhưng một nửa khách hàng vẫn đặt được tới 50 món. Điều tra lộ ra hai lỗi chồng nhau: lệnh gọi `/actuator/refresh` đi qua load balancer nên chỉ chạm 1 pod, và `CheckoutProperties` là Java `record` thiếu `@RefreshScope` nên kể cả pod nhận lệnh cũng không cập nhật giá trị. Cách xử lý dứt điểm: chuyển sang `busrefresh`, gắn `@RefreshScope`, bổ sung test `ContextRefresher` trong CI và thêm bước kiểm tra `/actuator/configprops` trên toàn bộ replica vào runbook.

## 7. Checklist áp dụng và Review PR

- **BOM `spring-cloud-dependencies` đã khớp phiên bản Spring Boot chưa?** Đảm bảo không ai đặt `spring.cloud.compatibility-verifier.enabled=false`.
- **Đang chạy trên Kubernetes nhưng có ai kéo `spring-cloud-starter-netflix-eureka-client` vào không?** Nếu có, yêu cầu gỡ bỏ và dùng K8s Service.
- **Các property cần refresh nóng có đang dùng `@Value` trên singleton thường hay `record` thiếu `@RefreshScope` không?** Phải có test tích hợp với `ContextRefresher` chứng minh giá trị thực sự đổi.
- **Config client đã tắt `optional:` và bật `fail-fast: true` kèm `spring-retry` chưa?** Đồng thời kiểm tra tuyệt đối không có secret dạng plaintext trong repo Git cấu hình.
- **Mọi `@LoadBalanced RestClient` đã có connect/read timeout ngắn, retry cho GET/idempotent và circuit breaker chưa?**
- **Filter tự viết trong Gateway WebFlux có gọi JDBC/`RestTemplate`/`.block()` không?** Và các service phía sau Gateway đã vẫn tự kiểm tra quyền (authorization) chưa?

## 8. Góc phỏng vấn

Phỏng vấn Senior về Spring Cloud kiểm tra tư duy kiến trúc thực tế: bạn có phân biệt được khi nào nên dùng Spring Cloud với khi nào để Kubernetes lo hay không, và có hiểu những điểm gãy ẩn (độ trễ registry, refresh không nguyên tử) hay không.

:::interview "Spring Cloud giải quyết những bài toán nào của microservice? Khi chạy trên Kubernetes thì bạn giữ lại gì và bỏ gì?"
Spring Cloud cung cấp bộ công cụ cho kiến trúc microservice quản lý theo release train tương thích Spring Boot: **Config Server** (cấu hình tập trung từ Git + refresh nóng), **Eureka/Consul** (service discovery), **Spring Cloud LoadBalancer** (client-side LB, kết hợp `@LoadBalanced RestClient` + HTTP Interface thay OpenFeign), **Spring Cloud Gateway** (API Gateway, rate limit, auth), và **CircuitBreaker** (Resilience4j).

**Trên Kubernetes:** tôi **bỏ Eureka và Spring Cloud LoadBalancer** vì Kubernetes Service + DNS + `kube-proxy` đã lo discovery và phân tải dựa trên readiness probe; giữ Eureka chỉ tạo ra hai nguồn sự thật lệch nhau. Cấu hình tĩnh chuyển sang ConfigMap/Secret (`configtree:`). Tôi chỉ cân nhắc giữ **Config Server** nếu đội cần quy trình review cấu hình trên Git + refresh nóng, và đặt **Spring Cloud Gateway** sau Ingress nếu cần logic định tuyến/xác thực tuỳ biến viết bằng Java.

**Follow-up hay gặp:**
- *"Một instance bị crash đột ngột, mất tối đa bao lâu để các service khác ngừng gọi vào nó khi dùng Eureka?"* → Với cấu hình mặc định, có thể mất **2–3 phút** do cộng dồn 90 giây lease expiration trên Eureka + 30 giây client fetch + ~35 giây cache phía LoadBalancer (thậm chí lâu hơn nếu Eureka vào self-preservation mode). Do đó bắt buộc phải có connect timeout ngắn, LoadBalancer retry cho thao tác idempotent và circuit breaker.
- *"Vì sao không nên chạy Eureka song song với Kubernetes Service?"* → Vì hai hệ thống dùng cơ chế sức khoẻ khác nhau (readiness probe vs heartbeat); khi pod bị kill và tạo lại IP mới, Eureka vẫn giữ IP cũ nhiều chục giây khiến traffic rơi vào pod đã chết hoặc phân tải không đều.

**Bị trừ điểm:** nói "làm microservice thì bắt buộc phải dựng đủ Eureka + Config Server + Gateway", hoặc coi registry luôn chính xác tức thì.
:::

:::interview "Cơ chế refresh cấu hình lúc chạy của Spring Cloud Config hoạt động thế nào? Có những rủi ro gì trên production?"
Sau khi merge thay đổi vào Git, ta kích hoạt `/actuator/refresh` (1 instance) hoặc **`/actuator/busrefresh`** (phát tán qua RabbitMQ/Kafka tới mọi instance). Bên trong mỗi pod, `ContextRefresher` đọc lại nguồn cấu hình, phát `EnvironmentChangeEvent`, **rebind** các bean `@ConfigurationProperties` dạng JavaBean (có setter), và **huỷ** các bean nằm trong **`@RefreshScope`** (nơi tiêm đang giữ proxy) để lần gọi kế tiếp tạo lại bean mới.

**Bốn rủi ro thực tế:**
1. Bean dùng `@Value` trên singleton thường hoặc Java `record` `@ConfigurationProperties` nằm ngoài `@RefreshScope` không hề nhận giá trị mới.
2. Gọi nhầm `/actuator/refresh` qua load balancer chỉ cập nhật đúng 1 pod.
3. Các pod refresh không đồng thời nên có cửa sổ vài giây chạy lẫn lộn giá trị cũ và mới.
4. Các cấu hình gắn với hạ tầng đã khởi tạo (kích thước connection pool, định dạng message) không thể hoặc không nên đổi nóng mà cần rolling deploy.

**Follow-up hay gặp:**
- *"Vì sao một bean dùng `@Value` không nhận giá trị mới sau khi gọi refresh?"* → Vì `@Value` được tiêm một lần duy nhất lúc khởi tạo bean singleton. Muốn đổi được lúc chạy, bean đó phải gắn `@RefreshScope` (để Spring bọc proxy và huỷ/tạo lại bean sau refresh), hoặc chuyển sang `@ConfigurationProperties` dạng JavaBean có setter.
- *"Config Server sập đúng lúc đang deploy hoặc autoscale thì chuyện gì xảy ra?"* → Nếu dùng `optional:configserver:`, pod vẫn khởi động với giá trị mặc định cục bộ (rất nguy hiểm nếu trỏ nhầm môi trường); nếu tắt `optional:` và bật `fail-fast: true` + `spring-retry`, pod thử lại vài lần rồi dừng hẳn để bảo vệ hệ thống. Để tránh SPOF, luôn chạy ≥ 2 instance Config Server kèm `clone-on-start: true`.

**Bị trừ điểm:** nghĩ rằng sửa file trên Git là service tự cập nhật ngay, hoặc không phân biệt được `/refresh` với `/busrefresh`.
:::

## Key takeaways

- Mọi thành phần Spring Cloud đều là bản sao có độ trễ của nguồn gốc (Git, registry); luôn thiết kế sẵn fallback, timeout ngắn, retry và circuit breaker.
- Refresh qua Spring Cloud Bus (`/actuator/busrefresh`) chỉ rebind JavaBean `@ConfigurationProperties` và tái tạo bean `@RefreshScope`; Java `record` phải nằm trong `@RefreshScope`.
- Eureka mặc định mất 2–3 phút để loại instance chết đột ngột; dùng `@LoadBalanced RestClient` + HTTP Interface (thay OpenFeign) với connect timeout ngắn.
- Trên Kubernetes, bỏ Eureka để dùng Service + DNS và ConfigMap; chỉ giữ Config Server hoặc Spring Cloud Gateway khi thực sự cần tính năng đặc thù.
- Gateway WebFlux cấm tuyệt đối thao tác blocking trên event loop (dùng BlockHound kiểm chứng hoặc chọn Gateway Server MVC); service phía sau vẫn phải tự phân quyền.
- Vận hành Config Server, Eureka, Gateway tối thiểu 2 instance HA, không lưu secret plaintext trong Git và luôn có test `ContextRefresher` trong CI.
