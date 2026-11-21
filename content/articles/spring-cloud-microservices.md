---
id: art-spring-cloud-microservices
slug: spring-cloud-microservices
title: "Spring Cloud cho microservice: Config, service discovery, LoadBalancer và Gateway"
summary: "Spring Cloud giải quyết gì cho hệ thống nhiều service: cấu hình tập trung và refresh, service discovery với Eureka, client-side load balancing, API Gateway; khi nào Kubernetes đã làm thay và cách vận hành an toàn."
topic: spring
subtopic: "Spring Cloud"
level: advanced
readTimeMin: 27
tags: [spring-cloud, config-server, service-discovery, eureka, spring-cloud-gateway, load-balancer]
updatedAt: 2026-11-22
relatedQuestions: [q-spring-45, q-spring-46]
relatedArticles: [spring-rest-client, spring-boot-autoconfiguration, system-design-resilience, kubernetes-config-probes-resources]
---

Từ một ứng dụng nguyên khối thành 12 service, đội của bạn bỗng phải trả lời những câu hỏi trước đây không tồn tại: service tồn kho đang chạy ở địa chỉ nào, đổi một cấu hình thì phải sửa ở 12 nơi hay một, client di động gọi vào service nào. Spring Cloud là bộ thư viện trả lời các câu hỏi đó theo cách quen thuộc với người dùng Spring Boot. Nhưng nhiều phần của nó trùng với những gì Kubernetes đã làm sẵn, và dùng sai chỗ thì chỉ thêm một tầng phức tạp. Bài này giúp bạn biết dùng phần nào, ở đâu.

## 1. Tổng quan: Spring Cloud là gì và tại sao cần

Mục này trả lời: hệ thống microservice phát sinh những bài toán hạ tầng nào, Spring Cloud giải chúng ra sao, và khi nào bạn không cần nó.

### 1.1 Vấn đề cần giải quyết

**ShopNow** tách ứng dụng nguyên khối thành 12 service (order, inventory, payment, shipping...) chạy trên các máy ảo, mỗi service 2–6 instance. Sau vài tháng, đội gặp bốn nhóm vấn đề:

- **Cấu hình rải rác**: mỗi service có `application.yml` riêng; đổi URL của cổng thanh toán phải sửa, build, deploy lại 4 service. Một lần quên một service, đơn hàng của nó gọi vào URL cũ suốt hai giờ.
- **Địa chỉ thay đổi**: khi tăng số instance của inventory từ 2 lên 6, đội phải cập nhật danh sách địa chỉ trong cấu hình của order service và cấu hình lại load balancer.
- **Phân tải giữa các instance**: order service gọi inventory qua một load balancer tập trung; load balancer này trở thành điểm nghẽn và điểm lỗi duy nhất.
- **Một cửa vào cho client**: ứng dụng di động phải biết địa chỉ của 5 service, mỗi service tự xác thực token, tự giới hạn tần suất theo cách riêng.

### 1.2 Spring Cloud là gì

**Spring Cloud** là một tập các dự án xây trên Spring Boot, mỗi dự án giải một bài toán hạ tầng của hệ thống phân tán bằng cách quen thuộc: thêm starter, khai báo cấu hình, dùng annotation. Các dự án được phát hành cùng nhau theo **release train** (ví dụ 2023.0, 2024.0), mỗi train tương thích với một dải phiên bản Spring Boot.

Bốn dự án cốt lõi của bài:

- **Spring Cloud Config**: một **Config Server** đọc cấu hình từ Git (hoặc nguồn khác) và phục vụ cho mọi service; service đọc cấu hình lúc khởi động và có thể làm mới lúc chạy.
- **Service discovery** (Netflix Eureka, Consul): mỗi instance tự **đăng ký** địa chỉ của mình vào một registry; service khác tra registry theo **tên** thay vì địa chỉ cố định.
- **Spring Cloud LoadBalancer**: **client-side load balancing**, tức chính service gọi tự chọn một instance trong danh sách lấy từ registry, không qua load balancer trung gian.
- **Spring Cloud Gateway**: **API Gateway**, một cửa vào duy nhất định tuyến request tới service phía sau, kèm xác thực, giới hạn tần suất, ghi log tập trung.

Hình dung một trung tâm thương mại. Config Server là bảng nội quy chung dán ở văn phòng quản lý, mọi cửa hàng đọc cùng một bản. Service discovery là quầy thông tin biết cửa hàng nào đang mở ở tầng mấy. Client-side load balancing là khách tự chọn quầy thanh toán ít người trong số các quầy đang mở. Gateway là cửa chính có bảo vệ: soát vé, chỉ đường, không để ai vào thẳng kho. Phép so sánh dừng ở chỗ: trong phần mềm, các cửa hàng mở và đóng liên tục mỗi phút, nên quầy thông tin phải cập nhật rất nhanh.

```text
            Mobile / Web
                 │
          ┌──────▼──────┐        ┌───────────────┐
          │   Gateway   │<──────>│ Eureka        │ registry: tên -> địa chỉ
          └──────┬──────┘        └───────▲───────┘
        /orders  │  /products            │ đăng ký + heartbeat
      ┌──────────▼──┐  LoadBalancer ┌────┴────────┐
      │ order-svc   │──────────────>│ inventory-svc│ x6 instance
      └──────┬──────┘ chọn instance └─────────────┘
             │ đọc cấu hình lúc khởi động
      ┌──────▼──────┐
      │Config Server│──> Git repo shopnow-config
      └─────────────┘
```

### 1.3 Dùng để làm gì

- **Cấu hình tập trung theo môi trường**: một repo Git chứa cấu hình của mọi service cho dev, staging, prod; lịch sử thay đổi và review qua pull request.
- **Đổi cấu hình không cần deploy**: bật tắt tính năng, đổi ngưỡng giới hạn tần suất, đổi URL đối tác.
- **Gọi service theo tên**: `http://inventory-service/stock` thay vì danh sách IP, tự động theo số instance thay đổi.
- **Một cửa vào cho client**: định tuyến, xác thực token tập trung, giới hạn tần suất, CORS, gộp tài liệu API.
- **Kết hợp với Resilience4j** (Spring Cloud CircuitBreaker): ngắt mạch, giới hạn đồng thời khi gọi service khác.

### 1.4 Vì sao chọn Spring Cloud (và khi nào không)

| Bài toán | Spring Cloud | Kubernetes làm sẵn | Lựa chọn khác |
|---|---|---|---|
| Cấu hình tập trung | Config Server + Git, refresh lúc chạy | ConfigMap, Secret | Consul KV, AWS AppConfig, Parameter Store |
| Service discovery | Eureka, Consul | Service + DNS nội bộ | Consul, service mesh |
| Load balancing giữa instance | Spring Cloud LoadBalancer (phía client) | Service (kube-proxy) phân tải | Service mesh (Envoy) |
| API Gateway | Spring Cloud Gateway (code Java) | Ingress, Gateway API | Kong, AWS API Gateway, Envoy |
| Retry, circuit breaker | Resilience4j qua Spring Cloud CircuitBreaker | Không | Service mesh (Istio) |

**Khi nào không nên dùng (phần lớn) Spring Cloud:**

- Hệ thống chạy trên **Kubernetes**: Service và DNS đã lo discovery và phân tải, ConfigMap lo cấu hình. Thêm Eureka chỉ tạo hai nguồn sự thật về "instance nào đang sống".
- Hệ thống chỉ có **vài service** và đội nhỏ: một load balancer quản lý sẵn (của cloud) cùng biến môi trường là đủ. Spring Cloud Gateway vẫn có thể hữu ích nếu cần logic định tuyến viết bằng Java.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Gọi API bên ngoài bằng RestClient](spring-rest-client), [Auto-configuration của Spring Boot](spring-boot-autoconfiguration). Đọc kèm [Resilience](system-design-resilience) cho retry và circuit breaker.

- **Mục 2**: thuật ngữ: release train, registry, heartbeat, lease, `@RefreshScope`, route, predicate, filter.
- **Mục 3**: Config Server và refresh hoạt động thế nào; vòng đời đăng ký trong Eureka và vì sao registry có độ trễ; client-side load balancing; Gateway xử lý request.
- **Mục 4**: dựng Config Server, client, discovery, gọi service theo tên, Gateway cho ShopNow.
- **Mục 5–7**: các bẫy, so sánh với Kubernetes, vận hành production.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được từng thành phần làm gì, độ trễ và điểm lỗi của nó ở đâu, và quyết định được phần nào nên dùng trong hệ thống của mình.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Release train** | Bộ phiên bản các dự án Spring Cloud phát hành cùng nhau, quản lý bằng BOM | `spring-cloud-dependencies` 2024.0.x |
| **Config Server** | Service phục vụ cấu hình theo `{application}/{profile}/{label}` | `GET /order-service/prod/main` |
| **Label** | Nhánh, tag hoặc commit Git của cấu hình | `main`, `release-2026-11` |
| **`@RefreshScope`** | Scope đặc biệt: bean được tạo lại sau sự kiện refresh | Bean đọc `shopnow.payment.url` |
| **Spring Cloud Bus** | Phát sự kiện refresh tới mọi instance qua RabbitMQ hoặc Kafka | `POST /actuator/busrefresh` |
| **Registry** | Danh sách tên service và các instance đang sống | Eureka Server |
| **Heartbeat / lease** | Instance gửi tín hiệu định kỳ để gia hạn "hợp đồng"; quá hạn thì bị xoá | Gửi mỗi 30 s, hết hạn sau 90 s |
| **Client-side load balancing** | Service gọi tự chọn instance từ danh sách đã lấy về | Round robin trên 6 instance inventory |
| **Route / predicate / filter** | Khái niệm của Gateway: tuyến đường, điều kiện khớp request, xử lý trước và sau khi chuyển tiếp | `Path=/orders/**` → `lb://order-service` |

**Mô hình tư duy:** mọi thành phần của Spring Cloud là **bản sao có độ trễ** của một sự thật nằm ở nơi khác. Cấu hình trong service là bản sao của Git; danh sách instance trong order service là bản sao của registry, và registry lại là bản sao của trạng thái thật các instance. Câu hỏi vận hành luôn là: bản sao cũ tới mức nào, và điều gì xảy ra khi nguồn gốc không truy cập được.

## 3. Cơ chế hoạt động

Mục này đi qua cách từng thành phần hoạt động, tập trung vào độ trễ và hành vi khi có lỗi.

### 3.1 Config Server và thứ tự nạp cấu hình

1. Config Server clone repo Git cấu hình (ví dụ `shopnow-config`) và giữ một bản trên đĩa, định kỳ hoặc theo yêu cầu thì `git fetch`.
2. Order service khởi động, trong pha chuẩn bị `Environment` (trước khi tạo bean), đọc `spring.config.import=configserver:http://config:8888`. Từ release train 2020.0, đây là cách mặc định; file `bootstrap.yml` không còn được dùng trừ khi bật lại.
3. Service gọi `GET /order-service/prod/main`. Config Server ghép các file theo thứ tự ưu tiên: `order-service-prod.yml` > `order-service.yml` > `application-prod.yml` > `application.yml` (file `application*` dùng chung cho mọi service).
4. Kết quả được thêm vào `Environment` như một nguồn thuộc tính. Thứ tự ưu tiên so với biến môi trường, tham số dòng lệnh tuân theo quy tắc của Spring Boot (biến môi trường, tham số dòng lệnh vẫn ghi đè được nếu cấu hình cho phép).

Nếu Config Server không phản hồi: với `optional:configserver:...`, service khởi động bằng cấu hình cục bộ (có thể sai); không có `optional:` và bật `spring.cloud.config.fail-fast=true`, service dừng khởi động, có thể kèm retry. Không có lựa chọn nào hoàn hảo; đó là lý do Config Server phải có tính sẵn sàng cao (mục 7).

### 3.2 Refresh cấu hình lúc chạy

Đổi giá trị trong Git không tự thay đổi gì trong service đang chạy. Quy trình refresh:

```flow
title: Refresh cấu hình qua Spring Cloud Bus
actors: Admin, OrderSvc1, Bus, OrderSvc2
Admin -> OrderSvc1: POST /actuator/busrefresh | Sau khi merge thay đổi vào Git
OrderSvc1 -> Bus: RefreshRemoteApplicationEvent | Qua RabbitMQ hoặc Kafka
Bus -> OrderSvc2: sự kiện refresh
OrderSvc1 -> OrderSvc1: đọc lại cấu hình từ Config Server
OrderSvc2 -> OrderSvc2: đọc lại cấu hình từ Config Server
note: mỗi instance: rebind @ConfigurationProperties, huỷ bean @RefreshScope
OrderSvc2 -> OrderSvc2: lần gọi tiếp theo tạo lại bean @RefreshScope với giá trị mới
```

Các bước bên trong một instance:

1. `ContextRefresher` đọc lại các nguồn cấu hình, so với giá trị cũ để biết khoá nào đổi.
2. Phát `EnvironmentChangeEvent`; các bean `@ConfigurationProperties` dạng JavaBean (có setter) được **gán lại** (rebind) giá trị mới. Bean dạng bất biến (record, constructor binding) không sửa được tại chỗ nên không nhận giá trị mới, trừ khi nằm trong `@RefreshScope`.
3. Mọi bean trong `@RefreshScope` bị huỷ khỏi cache của scope. Nơi tiêm chúng thực ra giữ một **proxy**, nên lần gọi tiếp theo tạo bean mới với cấu hình mới.

Hệ quả thực tế:

- Không phải mọi thứ đều đổi được lúc chạy. Bean không thuộc `@RefreshScope` và không phải `@ConfigurationProperties` (ví dụ giá trị `@Value` trong một singleton thường, kích thước pool kết nối đã tạo) giữ nguyên giá trị cũ.
- Các instance refresh **không đồng thời**: trong vài giây, instance 1 dùng giá trị mới còn instance 2 dùng giá trị cũ. Cấu hình nào không chịu được trạng thái lẫn lộn (ví dụ định dạng message giữa hai service) không nên đổi bằng refresh.
- Bean `@RefreshScope` được tạo lại lười khi có lời gọi, và trong lúc huỷ và tạo lại, request đang chạy có thể thấy độ trễ tăng.

### 3.3 Vòng đời đăng ký trong Eureka

Với Eureka (mặc định của Spring Cloud Netflix), các mốc thời gian mặc định quyết định danh sách instance cũ tới mức nào:

| Hoạt động | Mặc định | Ý nghĩa |
|---|---|---|
| Instance gửi heartbeat | 30 giây | `eureka.instance.lease-renewal-interval-in-seconds` |
| Server xoá instance không gửi heartbeat | 90 giây | `eureka.instance.lease-expiration-duration-in-seconds` |
| Client tải lại registry | 30 giây | `eureka.client.registry-fetch-interval-seconds` |
| Bộ nhớ đệm phía client của LoadBalancer | 35 giây (mặc định của cache) | Thêm một lớp trễ nữa |

Một instance inventory chết đột ngột (không kịp huỷ đăng ký) có thể vẫn xuất hiện trong danh sách của order service tới **khoảng 2–3 phút**: tới 90 giây để server xoá, cộng thời gian client và cache làm mới. Trong khoảng đó, một phần lời gọi sẽ rơi vào instance đã chết. Instance tắt êm thì gửi lệnh huỷ đăng ký ngay, nhưng client vẫn có thể giữ danh sách cũ tới lần làm mới tiếp theo.

Eureka còn có **self-preservation mode**: khi số heartbeat nhận được giảm mạnh bất thường (thường do sự cố mạng giữa server và các instance), server ngừng xoá instance để tránh xoá nhầm hàng loạt. Đây là lựa chọn ưu tiên tính sẵn sàng hơn tính chính xác: thà trả danh sách có instance chết còn hơn danh sách rỗng.

Hệ quả: discovery dựa trên registry **luôn** cần kết hợp timeout ngắn, retry sang instance khác cho lời gọi idempotent và circuit breaker. Đừng kỳ vọng registry chính xác tức thì.

### 3.4 Client-side load balancing

Khi `RestClient.Builder` được đánh dấu `@LoadBalanced`, Spring Cloud thêm một interceptor:

1. Order service gọi `http://inventory-service/stock/42`.
2. Interceptor nhận ra host `inventory-service` là tên service, hỏi `ServiceInstanceListSupplier` danh sách instance (từ registry, có cache).
3. Bộ chọn (mặc định **round robin**, có thể đổi sang random hoặc tuỳ biến, ví dụ ưu tiên cùng vùng) chọn một instance.
4. URL được viết lại thành `http://10.0.3.17:8080/stock/42` rồi gửi đi.

So với load balancer trung gian, cách này bỏ một bước nhảy mạng và một điểm lỗi tập trung, đổi lại mỗi service tự giữ logic chọn instance và tự chịu độ trễ của registry.

### 3.5 Gateway xử lý một request

Spring Cloud Gateway truyền thống chạy trên **WebFlux và Netty** (non-blocking). Từ release train 2023.0 có thêm biến thể **Gateway Server MVC** chạy trên Spring MVC cho đội không muốn dùng reactive.

```text
 Request GET /api/orders/1001
   1. Khớp route: predicate Path=/api/orders/**  -> route "orders"
   2. Pre-filter: kiểm tra JWT, giới hạn tần suất (Redis), StripPrefix=1, thêm X-Request-Id
   3. Chuyển tiếp: uri lb://order-service  -> LoadBalancer chọn instance
   4. Post-filter: thêm header bảo mật, ghi metric, ghi log truy cập
   5. Trả response cho client
```

Vì Gateway nằm trên đường đi của **mọi** request, mọi thao tác chặn (blocking) trong filter của bản WebFlux, như gọi JDBC hay `RestTemplate`, sẽ chiếm thread event loop và làm chậm toàn bộ cổng vào.

## 4. Sử dụng trong thực tế

Mục này dựng các thành phần cho ShopNow khi còn chạy trên máy ảo, theo thứ tự: quản lý phiên bản, Config Server, client, discovery, gọi theo tên và Gateway.

### 4.1 Quản lý phiên bản bằng BOM

Spring Cloud phải khớp với phiên bản Spring Boot. Đoạn cấu hình Maven dưới đây nhập BOM của release train để mọi starter Spring Cloud dùng phiên bản tương thích.

```xml
<properties>
  <spring-cloud.version>2024.0.1</spring-cloud.version>  <!-- chọn theo bảng tương thích với Boot -->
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

Khi nâng Spring Boot, luôn kiểm tra bảng tương thích trên trang dự án Spring Cloud và nâng release train cùng lúc. Spring Cloud có bộ kiểm tra tương thích chạy lúc khởi động và dừng ứng dụng nếu phát hiện phiên bản Boot không được hỗ trợ; đừng tắt nó (`spring.cloud.compatibility-verifier.enabled=false`) chỉ để "cho chạy được".

### 4.2 Config Server đọc từ Git

Config Server là một ứng dụng Spring Boot nhỏ. Đoạn code và cấu hình dưới đây bật nó với repo Git riêng.

```java
@SpringBootApplication
@EnableConfigServer
public class ConfigServerApplication {
    public static void main(String[] args) { SpringApplication.run(ConfigServerApplication.class, args); }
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
          clone-on-start: true         # lỗi Git thì biết ngay lúc khởi động
          timeout: 5
          username: ${GIT_USER}
          password: ${GIT_TOKEN}       # token đọc, không ghi
```

Repo `shopnow-config` chứa `application.yml` (chung), `order-service.yml`, `order-service-prod.yml`... Mọi thay đổi cấu hình đi qua pull request, có review và lịch sử. **Không** lưu bí mật dạng văn bản thường trong repo này: dùng mã hoá của Config Server (`{cipher}...`) hoặc tốt hơn là backend Vault, hoặc để bí mật trong hệ thống quản lý bí mật riêng và chỉ lưu tham chiếu.

### 4.3 Service đọc cấu hình và làm mới lúc chạy

Order service khai báo nguồn cấu hình và một nhóm thuộc tính có thể đổi lúc chạy. Để ý `fail-fast` đi kèm retry, và `@ConfigurationProperties` (tự được rebind khi refresh).

```yaml
spring:
  application:
    name: order-service
  config:
    import: "configserver:http://config.shopnow.internal:8888"
  cloud:
    config:
      fail-fast: true            # không khởi động bằng cấu hình sai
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

```java
@ConfigurationProperties("shopnow.checkout")
public record CheckoutProperties(boolean newPromotionEngine, int maxItemsPerOrder) {}

@Service
class CheckoutService {
    private final CheckoutProperties props;   // record: KHÔNG tự đổi sau refresh
    CheckoutService(CheckoutProperties props) { this.props = props; }

    boolean useNewEngine() { return props.newPromotionEngine(); }
}
```

Lưu ý quan trọng: `CheckoutProperties` là `record` (bất biến), rebinder của Spring Cloud không sửa được nó tại chỗ, nên đoạn code trên **không** thấy giá trị mới sau refresh. Có hai cách: dùng class `@ConfigurationProperties` có setter (JavaBean) để rebind sửa trực tiếp object đang được tham chiếu, hoặc đặt cả bean cấu hình lẫn `CheckoutService` vào `@RefreshScope` để chúng được tạo lại. Retry khi kết nối Config Server cần thêm `spring-retry` vào classpath. Đây là loại chi tiết nên kiểm chứng bằng test tích hợp trước khi dựa vào refresh để bật tắt tính năng trên production.

### 4.4 Đăng ký và tra cứu bằng Eureka

Eureka Server cũng là một ứng dụng Spring Boot với `@EnableEurekaServer`. Mỗi service thêm starter client và trỏ tới server. Đoạn cấu hình dưới đây của inventory service rút ngắn các mốc thời gian để registry cập nhật nhanh hơn mặc định.

```yaml
spring:
  application:
    name: inventory-service          # tên dùng để tra cứu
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

Rút ngắn chu kỳ giúp instance chết bị loại nhanh hơn, đổi lại tăng tải lên Eureka (nhiều heartbeat hơn); với vài trăm instance, mức trên vẫn nhẹ. Danh sách hai Eureka server cho tính sẵn sàng cao; các server sao chép registry cho nhau.

### 4.5 Gọi service theo tên bằng `@LoadBalanced` RestClient

Đoạn code dưới đây tạo `RestClient` gọi inventory theo tên, kết hợp HTTP interface như trong [bài về RestClient](spring-rest-client). Để ý `@LoadBalanced` trên builder và URL dùng tên service.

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
                .baseUrl("http://inventory-service")        // tên trong registry, không phải host thật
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

Kết quả: thêm hoặc bớt instance inventory không cần đổi gì ở order service. Ở đây dùng HTTP interface thay vì Spring Cloud OpenFeign: OpenFeign đã được nhóm phát triển tuyên bố ở trạng thái hoàn thiện tính năng (feature complete) và khuyên dùng HTTP interface cho code mới. `timeouts(...)` là helper tạo request factory có connect và read timeout; với registry có độ trễ (mục 3.3), timeout ngắn cùng retry sang instance khác cho lời gọi idempotent là bắt buộc.

### 4.6 Spring Cloud Gateway làm cổng vào

Gateway nhận mọi request từ ứng dụng di động và web. Cấu hình dưới đây định tuyến theo đường dẫn, bỏ tiền tố `/api` và giới hạn tần suất bằng Redis.

```yaml
spring:
  cloud:
    gateway:
      routes:
        - id: orders
          uri: lb://order-service              # lb:// = qua LoadBalancer
          predicates:
            - Path=/api/orders/**
          filters:
            - StripPrefix=1                     # /api/orders/1 -> /orders/1
            - name: RequestRateLimiter
              args:
                redis-rate-limiter.replenishRate: 20    # 20 request/giây mỗi khoá
                redis-rate-limiter.burstCapacity: 40
                key-resolver: "#{@userKeyResolver}"
        - id: products
          uri: lb://catalog-service
          predicates:
            - Path=/api/products/**
          filters:
            - StripPrefix=1
```

```java
@Bean
KeyResolver userKeyResolver() {
    // giới hạn theo người dùng đã xác thực; chưa đăng nhập thì theo IP
    return exchange -> exchange.getPrincipal()
            .map(Principal::getName)
            .switchIfEmpty(Mono.fromSupplier(() ->
                    exchange.getRequest().getRemoteAddress().getAddress().getHostAddress()));
}
```

Từ release train 2025.0, tiền tố thuộc tính của bản WebFlux được đổi sang `spring.cloud.gateway.server.webflux.*` (tiền tố cũ bị đánh dấu deprecated); kiểm tra tài liệu của phiên bản bạn dùng. Xác thực JWT ở Gateway giúp từ chối request không hợp lệ sớm, nhưng các service phía sau **vẫn phải** kiểm tra quyền của mình: request nội bộ có thể không đi qua Gateway, và quyền chi tiết ("đơn này có phải của người dùng này không") chỉ service sở hữu dữ liệu mới biết. Nếu đứng sau một load balancer hay proxy khác, lấy IP thật của client từ `X-Forwarded-For` một cách có kiểm soát (chỉ tin proxy của mình) thay vì `getRemoteAddress()`.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây hay gặp khi đưa Spring Cloud lên production, đặc biệt khi kết hợp với Kubernetes.

### 5.1 Config Server thành điểm lỗi duy nhất lúc khởi động

- **Triệu chứng:** Config Server gặp sự cố đúng lúc deploy; mọi service mới khởi động đều thất bại, hoặc tệ hơn, khởi động với cấu hình mặc định sai (trỏ vào database của môi trường khác).
- **Nguyên nhân:** chỉ một instance Config Server; dùng `optional:` mà không có cấu hình cục bộ an toàn.
- **Cách phát hiện:** log khởi động có "Could not locate PropertySource"; service khởi động với giá trị mặc định.
- **Cách sửa:** chạy Config Server nhiều instance sau load balancer; dùng `fail-fast` kèm retry để không chạy bằng cấu hình sai; giá trị mặc định trong code phải an toàn (không trỏ vào tài nguyên thật).

### 5.2 Refresh tưởng có tác dụng nhưng không

- **Triệu chứng:** đổi `shopnow.checkout.new-promotion-engine` trong Git, gọi refresh, endpoint trả về danh sách khoá đã đổi, nhưng hành vi không thay đổi; hoặc chỉ một số instance thay đổi.
- **Nguyên nhân:** bean dùng `@Value` trong singleton thường, `@ConfigurationProperties` dạng record không nằm trong `@RefreshScope`, hoặc chỉ gọi `/actuator/refresh` trên một instance thay vì `busrefresh`.
- **Cách phát hiện:** endpoint `/actuator/env` cho thấy giá trị mới, nhưng log hoặc hành vi cho thấy giá trị cũ; so sánh giữa các instance.
- **Cách sửa:** đặt bean phụ thuộc cấu hình động vào `@RefreshScope` hoặc dùng `@ConfigurationProperties` dạng JavaBean; dùng Spring Cloud Bus để refresh mọi instance; với cờ tính năng quan trọng, cân nhắc hệ thống feature flag chuyên dụng.

### 5.3 Gọi vào instance đã chết

- **Triệu chứng:** sau khi một instance bị tắt đột ngột, 1/n lời gọi tới service đó lỗi kết nối hoặc timeout trong 1–3 phút.
- **Nguyên nhân:** registry và cache của client có độ trễ (mục 3.3); instance không kịp huỷ đăng ký.
- **Cách phát hiện:** metric lỗi theo instance đích; log "Connection refused" tới một IP cụ thể.
- **Cách sửa:** timeout ngắn; retry sang instance khác cho lời gọi idempotent (`spring.cloud.loadbalancer.retry`); circuit breaker; rút ngắn chu kỳ heartbeat và làm mới; tắt êm để instance huỷ đăng ký trước khi dừng.

:::pitfall Coi registry như nguồn sự thật tức thì
Service discovery dựa trên heartbeat luôn có độ trễ hàng chục giây tới vài phút. Thiết kế lời gọi giữa các service như thể danh sách instance có thể sai: timeout, retry có kiểm soát, circuit breaker.
:::

### 5.4 Chồng hai lớp discovery và load balancing trên Kubernetes

- **Triệu chứng:** sau khi chuyển lên Kubernetes, vẫn dùng Eureka; lỗi khó hiểu khi pod được tạo lại (IP mới nhưng Eureka còn IP cũ), phân tải không đều.
- **Nguyên nhân:** hai hệ thống cùng theo dõi "instance nào sống": Kubernetes (dựa trên readiness probe) và Eureka (dựa trên heartbeat), không đồng bộ với nhau; load balancing phía client cộng với kube-proxy.
- **Cách phát hiện:** registry Eureka có số instance khác số pod Ready; lời gọi tới IP pod đã bị xoá.
- **Cách sửa:** trên Kubernetes, gọi qua Service (`http://inventory-service.shop.svc.cluster.local`) và bỏ Eureka; nếu cần tính năng phía client (chọn theo vùng), dùng Spring Cloud Kubernetes để đọc trực tiếp từ API của Kubernetes thay vì một registry riêng.

### 5.5 Chặn event loop trong filter của Gateway

- **Triệu chứng:** Gateway chậm toàn bộ khi một service phía sau chậm, dù Gateway có ít CPU sử dụng.
- **Nguyên nhân:** filter tự viết gọi JDBC, `RestTemplate` hoặc `block()` để kiểm tra quyền, trong bản Gateway chạy WebFlux.
- **Cách phát hiện:** thread dump thấy thread `reactor-http-nio-*` đứng ở I/O; BlockHound trong test.
- **Cách sửa:** dùng client non-blocking (`WebClient`, Redis reactive) trong filter; hoặc dùng Gateway Server MVC nếu đội không quen reactive; giữ logic trong Gateway ở mức tối thiểu (định tuyến, xác thực, giới hạn tần suất).

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh Spring Cloud với các lựa chọn hạ tầng, đặc biệt là Kubernetes, để bạn chỉ dùng phần thật sự cần.

| Bài toán | Chạy trên máy ảo | Chạy trên Kubernetes |
|---|---|---|
| Cấu hình | Config Server (Git) | ConfigMap/Secret mount vào pod, đọc bằng `spring.config.import=configtree:`; Config Server vẫn hợp lệ nếu cần Git và refresh |
| Discovery | Eureka hoặc Consul | Service + DNS; bỏ Eureka |
| Load balancing | Spring Cloud LoadBalancer | Service (kube-proxy) hoặc service mesh |
| Cổng vào | Spring Cloud Gateway | Ingress/Gateway API cho định tuyến đơn giản; Spring Cloud Gateway khi cần logic Java |
| Retry, circuit breaker | Resilience4j | Resilience4j hoặc service mesh |
| Bí mật | Vault, `{cipher}` | Secret, External Secrets, Vault |

**Spring Cloud Gateway hay gateway khác?**

| Tiêu chí | Spring Cloud Gateway | Ingress controller (nginx) | Gateway quản lý (AWS API Gateway, Kong) |
|---|---|---|---|
| Logic tuỳ biến | Viết bằng Java, dùng lại thư viện của đội | Hạn chế (annotation, Lua) | Plugin, cấu hình |
| Vận hành | Đội tự vận hành như một service | Gần như có sẵn trên Kubernetes | Nhà cung cấp vận hành |
| Hiệu năng | Tốt (Netty) | Rất tốt | Tốt, có chi phí theo request |
| Hợp khi | Đội Java, cần logic định tuyến hoặc xác thực riêng | Định tuyến đơn giản | Muốn ít vận hành, API công khai |

**Cây quyết định:**

```text
Chạy trên Kubernetes?
  ├─ Có -> discovery, LB: dùng Service; cấu hình: ConfigMap
  │        cần refresh từ Git có review? -> Config Server vẫn hữu ích
  │        cần logic gateway viết bằng Java? -> Spring Cloud Gateway sau Ingress
  └─ Không (máy ảo) -> Config Server + Eureka/Consul + LoadBalancer + Gateway
Mọi trường hợp: timeout, retry có kiểm soát, circuit breaker cho lời gọi giữa service
```

## 7. Vận hành production

Mục này nêu những gì cần theo dõi và cấu hình cho từng thành phần khi chạy thật.

**Tính sẵn sàng của thành phần hạ tầng:**

- **Config Server**: tối thiểu 2 instance sau load balancer; bật `clone-on-start`; theo dõi thời gian phản hồi và lỗi truy cập Git. Service nên khởi động được khi Git tạm lỗi nhờ bản clone có sẵn trên Config Server.
- **Eureka**: tối thiểu 2–3 server sao chép cho nhau, đặt ở các vùng khác nhau; theo dõi số instance đăng ký theo service, trạng thái self-preservation.
- **Gateway**: tối thiểu 2 instance, theo dõi như một service quan trọng nhất vì mọi request đi qua nó.

**Metric và endpoint:**

| Nguồn | Theo dõi | Ý nghĩa |
|---|---|---|
| Gateway: `spring.cloud.gateway.requests` | Số request, độ trễ, mã trạng thái theo route | Route nào chậm, lỗi |
| Gateway: `/actuator/gateway/routes` | Danh sách route đang áp dụng | Kiểm tra cấu hình thực tế |
| Client: `http.client.requests` theo `uri`, `outcome` | Lỗi, độ trễ khi gọi service khác | Phát hiện gọi vào instance chết |
| Eureka dashboard, `/eureka/apps` | Instance theo service, trạng thái | So với số instance thật |
| Config: `/actuator/env`, `/actuator/configprops` | Giá trị cấu hình đang dùng | Xác nhận refresh đã có tác dụng |
| Rate limiter: header `X-RateLimit-Remaining` | Lượng còn lại | Điều chỉnh ngưỡng |

**Quy trình đổi cấu hình an toàn:**

1. Thay đổi qua pull request vào repo cấu hình, có review như code.
2. Áp dụng ở staging, chạy kiểm thử.
3. Merge vào nhánh production, gọi `busrefresh` (hoặc deploy lại nếu khoá đó không refresh được).
4. Theo dõi metric và log trong 10–15 phút; nếu có vấn đề, revert commit và refresh lại.

**Case study (kịch bản minh hoạ):** đội đổi ngưỡng `max-items-per-order` từ 50 xuống 20 bằng refresh. Endpoint refresh báo thành công, nhưng một nửa số instance vẫn cho phép 50 sản phẩm: đội chỉ gọi `/actuator/refresh` vào một instance qua load balancer, và `CheckoutProperties` là record nằm ngoài `@RefreshScope` nên không nhận giá trị mới. Sau sự cố, đội chuyển sang `busrefresh`, đặt các bean đọc cấu hình động vào `@RefreshScope`, thêm test tích hợp xác nhận giá trị mới có tác dụng sau refresh, và thêm bước kiểm tra `/actuator/configprops` trên mọi instance vào quy trình.

## 8. Góc phỏng vấn

Câu hỏi về Spring Cloud thường kiểm tra bạn có hiểu giới hạn của từng thành phần và mối quan hệ với Kubernetes hay không.

:::interview "Spring Cloud giải quyết những bài toán gì? Chạy trên Kubernetes thì còn cần không?"
**Câu trả lời tốt:** Config Server cho cấu hình tập trung từ Git và refresh lúc chạy; Eureka hoặc Consul cho service discovery; Spring Cloud LoadBalancer cho client-side load balancing; Gateway làm cổng vào với định tuyến, xác thực, giới hạn tần suất; CircuitBreaker bọc Resilience4j. Trên Kubernetes, Service và DNS đã làm discovery và phân tải, ConfigMap/Secret làm cấu hình, nên tôi bỏ Eureka để tránh hai nguồn sự thật. Config Server vẫn có giá trị nếu cần cấu hình trong Git có review và refresh; Spring Cloud Gateway hữu ích khi cần logic gateway viết bằng Java, đặt sau Ingress.

**Câu trả lời bị trừ điểm:** "Microservice thì phải dùng Spring Cloud", hoặc dùng Eureka song song với Kubernetes Service mà không giải thích.
:::

:::interview "Refresh cấu hình lúc chạy hoạt động thế nào? Rủi ro là gì?"
**Câu trả lời tốt:** Sau khi đổi trong Git, gọi `/actuator/refresh` (một instance) hoặc `/actuator/busrefresh` (mọi instance qua RabbitMQ/Kafka). Instance đọc lại cấu hình, phát `EnvironmentChangeEvent`, rebind `@ConfigurationProperties` dạng JavaBean và huỷ bean `@RefreshScope` để lần gọi sau tạo lại. Rủi ro: bean dùng `@Value` trong singleton thường hoặc `@ConfigurationProperties` dạng record ngoài `@RefreshScope` không đổi; các instance refresh không đồng thời nên có giai đoạn lẫn lộn giá trị; một số cấu hình (pool kết nối, định dạng message) không nên đổi lúc chạy. Tôi kiểm tra bằng `/actuator/configprops` trên mọi instance và có test tích hợp cho cơ chế refresh.

**Câu trả lời bị trừ điểm:** "Đổi trong Git là service tự nhận", hoặc không biết `@RefreshScope`.
:::

## Key takeaways

- Spring Cloud gồm Config Server, discovery (Eureka/Consul), LoadBalancer phía client và Gateway; phát hành theo release train khớp với Boot.
- Refresh rebind `@ConfigurationProperties` có setter và tạo lại bean `@RefreshScope`; `@Value` trong singleton và record giữ giá trị cũ.
- Registry dựa trên heartbeat có độ trễ tới vài phút; luôn kèm timeout, retry cho lời gọi idempotent và circuit breaker.
- Trên Kubernetes, dùng Service và ConfigMap thay cho Eureka; chỉ giữ phần Spring Cloud mang lại giá trị rõ ràng.
- Gateway trên WebFlux không được chặn event loop; service phía sau vẫn phải tự kiểm tra quyền.
- Config Server, Eureka, Gateway cần chạy nhiều instance; thay đổi cấu hình đi qua review và có đường quay lại.
