---
id: art-spring-cloud-microservices
slug: spring-cloud-microservices
title: "Spring Cloud cho microservice: Config, service discovery, LoadBalancer và Gateway"
summary: "Spring Cloud giải quyết gì cho hệ thống nhiều service: cấu hình tập trung và refresh, service discovery với Eureka, client-side load balancing, API Gateway; khi nào Kubernetes đã làm thay và cách vận hành an toàn."
topic: spring
subtopic: "Spring Cloud"
level: advanced
readTimeMin: 29
tags: [spring-cloud, config-server, service-discovery, eureka, spring-cloud-gateway, load-balancer]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-45, q-spring-46]
relatedArticles: [spring-rest-client, spring-boot-autoconfiguration, system-design-resilience, kubernetes-config-probes-resources]
---

Khi tách một ứng dụng nguyên khối thành 12 service, đội của bạn bỗng phải trả lời những câu hỏi trước đây không tồn tại:

- service tồn kho đang chạy ở địa chỉ nào?
- đổi một cấu hình thì phải sửa ở 12 nơi, hay chỉ một nơi?
- ứng dụng di động nên gọi vào service nào?

Spring Cloud là bộ thư viện trả lời các câu hỏi đó, theo cách quen thuộc với người dùng Spring Boot. Nhưng nhiều phần của nó trùng với những gì Kubernetes đã làm sẵn; dùng sai chỗ thì chỉ thêm một tầng phức tạp. Bài này giúp bạn biết nên dùng phần nào, và dùng ở đâu.

## 1. Tổng quan: Spring Cloud là gì và tại sao cần

Mục này trả lời ba câu hỏi: hệ thống microservice phát sinh những bài toán hạ tầng nào, Spring Cloud giải chúng ra sao, và khi nào bạn không cần nó.

### 1.1 Vấn đề cần giải quyết

**ShopNow** tách ứng dụng nguyên khối thành 12 service (order, inventory, payment, shipping...) chạy trên các máy ảo, mỗi service 2–6 instance. Sau vài tháng, đội gặp bốn nhóm vấn đề:

- **Cấu hình rải rác.** Mỗi service có `application.yml` riêng. Đổi URL của cổng thanh toán nghĩa là sửa, build, rồi deploy lại 4 service. Một lần quên một service, đơn hàng đi qua service đó gọi vào URL cũ suốt hai giờ.
- **Địa chỉ thay đổi.** Khi tăng số instance của inventory từ 2 lên 6, đội phải cập nhật danh sách địa chỉ trong cấu hình của order service, và cấu hình lại load balancer.
- **Phân tải giữa các instance.** Order service gọi inventory qua một load balancer tập trung. Load balancer này trở thành vừa điểm nghẽn, vừa điểm lỗi duy nhất.
- **Thiếu một cửa vào chung.** Ứng dụng di động phải biết địa chỉ của 5 service. Mỗi service tự xác thực token, tự giới hạn tần suất theo cách riêng của mình.

### 1.2 Spring Cloud là gì

**Spring Cloud** là một tập các dự án xây trên Spring Boot. Mỗi dự án giải một bài toán hạ tầng của hệ thống phân tán, theo cách quen thuộc: thêm starter, khai báo cấu hình, dùng annotation.

Các dự án được phát hành cùng nhau theo **release train** (ví dụ 2023.0, 2024.0). Mỗi train tương thích với một dải phiên bản Spring Boot nhất định.

Bài này tập trung vào bốn dự án cốt lõi:

- **Spring Cloud Config.** Một **Config Server** đọc cấu hình từ Git (hoặc nguồn khác) và phục vụ cho mọi service. Service đọc cấu hình lúc khởi động, và có thể làm mới lúc đang chạy.
- **Service discovery** (Netflix Eureka, Consul). Mỗi instance tự **đăng ký** địa chỉ của mình vào một registry. Service khác tra registry theo **tên**, thay vì dùng địa chỉ cố định.
- **Spring Cloud LoadBalancer.** Đây là **client-side load balancing**: chính service gọi tự chọn một instance trong danh sách lấy từ registry, không đi qua load balancer trung gian.
- **Spring Cloud Gateway.** Đây là **API Gateway**: một cửa vào duy nhất, định tuyến request tới các service phía sau, kèm xác thực, giới hạn tần suất và ghi log tập trung.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một trung tâm thương mại.

- **Config Server** là bảng nội quy chung dán ở văn phòng quản lý; mọi cửa hàng đọc cùng một bản.
- **Service discovery** là quầy thông tin, biết cửa hàng nào đang mở ở tầng mấy.
- **Client-side load balancing** là khách tự chọn quầy thanh toán ít người nhất trong số các quầy đang mở.
- **Gateway** là cửa chính có bảo vệ: soát vé, chỉ đường, không để ai đi thẳng vào kho.

Phép so sánh còn thiếu một điểm: trong phần mềm, "cửa hàng" mở và đóng liên tục từng phút, nên quầy thông tin phải cập nhật rất nhanh.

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

- **Cấu hình tập trung theo môi trường:** một repo Git chứa cấu hình của mọi service cho dev, staging, prod; có lịch sử thay đổi và được review qua pull request.
- **Đổi cấu hình không cần deploy:** bật tắt tính năng, đổi ngưỡng giới hạn tần suất, đổi URL của đối tác.
- **Gọi service theo tên:** `http://inventory-service/stock` thay vì danh sách IP; tự thích ứng khi số instance thay đổi.
- **Một cửa vào cho client:** định tuyến, xác thực token tập trung, giới hạn tần suất, CORS, gộp tài liệu API.
- **Kết hợp với Resilience4j** (qua Spring Cloud CircuitBreaker): ngắt mạch và giới hạn số lời gọi đồng thời tới service khác.

### 1.4 Vì sao chọn Spring Cloud (và khi nào không)

| Bài toán | Spring Cloud | Kubernetes làm sẵn | Lựa chọn khác |
|---|---|---|---|
| Cấu hình tập trung | Config Server + Git, refresh lúc chạy | ConfigMap, Secret | Consul KV, AWS AppConfig, Parameter Store |
| Service discovery | Eureka, Consul | Service + DNS nội bộ | Consul, service mesh |
| Load balancing giữa instance | Spring Cloud LoadBalancer (phía client) | Service (kube-proxy) phân tải | Service mesh (Envoy) |
| API Gateway | Spring Cloud Gateway (code Java) | Ingress, Gateway API | Kong, AWS API Gateway, Envoy |
| Retry, circuit breaker | Resilience4j qua Spring Cloud CircuitBreaker | Không | Service mesh (Istio) |

**Khi nào không nên dùng (phần lớn) Spring Cloud:**

- **Hệ thống chạy trên Kubernetes.** Service và DNS của Kubernetes đã lo discovery và phân tải; ConfigMap lo cấu hình. Thêm Eureka chỉ tạo ra hai nguồn sự thật về "instance nào đang sống".
- **Hệ thống chỉ có vài service và đội nhỏ.** Một load balancer có sẵn của cloud, cộng với biến môi trường, là đủ. Spring Cloud Gateway vẫn có thể hữu ích nếu bạn cần logic định tuyến viết bằng Java.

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

**Mô hình tư duy:** mọi thành phần của Spring Cloud đều là **bản sao có độ trễ** của một sự thật nằm ở nơi khác.

- Cấu hình trong service là bản sao của Git.
- Danh sách instance trong order service là bản sao của registry.
- Registry lại là bản sao của trạng thái thật của các instance.

Vì vậy, câu hỏi vận hành luôn là: bản sao này cũ tới mức nào, và điều gì xảy ra khi không truy cập được nguồn gốc?

## 3. Cơ chế hoạt động

Mục này đi qua cách từng thành phần hoạt động, tập trung vào hai điều: độ trễ, và hành vi khi có lỗi.

### 3.1 Config Server và thứ tự nạp cấu hình

1. **Config Server clone repo Git cấu hình** (ví dụ `shopnow-config`) và giữ một bản trên đĩa. Định kỳ, hoặc khi được yêu cầu, nó chạy `git fetch` để cập nhật.
2. **Order service khởi động.** Trong pha chuẩn bị `Environment` (trước khi tạo bean), nó đọc khai báo `spring.config.import=configserver:http://config:8888`. Từ release train 2020.0, đây là cách mặc định; file `bootstrap.yml` không còn được dùng, trừ khi bạn bật lại.
3. **Service gọi `GET /order-service/prod/main`.** Config Server ghép các file theo thứ tự ưu tiên giảm dần: `order-service-prod.yml` > `application-prod.yml` > `order-service.yml` > `application.yml`. Các file `application*` dùng chung cho mọi service.

   Lưu ý một điểm hay gây bất ngờ: file **theo profile** luôn thắng file không có profile, kể cả khi file theo profile là file dùng chung (`application-prod.yml` thắng `order-service.yml`).
4. **Kết quả được thêm vào `Environment`** như một nguồn thuộc tính. Thứ tự ưu tiên so với biến môi trường và tham số dòng lệnh tuân theo quy tắc của Spring Boot: hai nguồn này vẫn ghi đè được, nếu cấu hình cho phép.

**Nếu Config Server không phản hồi**, có hai kiểu hành xử:

- Với `optional:configserver:...`: service vẫn khởi động, nhưng bằng cấu hình cục bộ, có thể sai.
- Không có `optional:` và bật `spring.cloud.config.fail-fast=true`: service dừng khởi động, có thể kèm retry.

Không lựa chọn nào hoàn hảo. Đó là lý do Config Server phải có tính sẵn sàng cao (mục 7).

### 3.2 Refresh cấu hình lúc chạy

Đổi giá trị trong Git không tự làm thay đổi gì trong service đang chạy. Cần một quy trình refresh, như sơ đồ dưới:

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

1. **`ContextRefresher` đọc lại các nguồn cấu hình**, và so với giá trị cũ để biết khoá nào đã đổi.
2. **Phát `EnvironmentChangeEvent`.** Các bean `@ConfigurationProperties` dạng JavaBean (có setter) được **gán lại** (rebind) giá trị mới.

   Bean dạng bất biến (record, constructor binding) không sửa được tại chỗ, nên không nhận giá trị mới, trừ khi nằm trong `@RefreshScope`.
3. **Mọi bean trong `@RefreshScope` bị huỷ** khỏi cache của scope. Nơi tiêm chúng thực ra đang giữ một **proxy**, nên lần gọi tiếp theo sẽ tạo bean mới với cấu hình mới.

Ba hệ quả thực tế:

- **Không phải mọi thứ đều đổi được lúc chạy.** Bean không thuộc `@RefreshScope` và không phải `@ConfigurationProperties` vẫn giữ giá trị cũ. Ví dụ: giá trị `@Value` trong một singleton thường, hay kích thước của connection pool đã tạo.
- **Các instance refresh không đồng thời.** Trong vài giây, instance 1 dùng giá trị mới, còn instance 2 vẫn dùng giá trị cũ. Cấu hình nào không chịu được trạng thái lẫn lộn này (ví dụ định dạng message giữa hai service) thì không nên đổi bằng refresh.
- **Độ trễ có thể tăng nhẹ.** Bean `@RefreshScope` được tạo lại một cách lười khi có lời gọi. Trong lúc huỷ và tạo lại, request đang chạy có thể thấy độ trễ tăng.

### 3.3 Vòng đời đăng ký trong Eureka

Với Eureka (mặc định của Spring Cloud Netflix), các mốc thời gian mặc định dưới đây quyết định danh sách instance có thể cũ tới mức nào:

| Hoạt động | Mặc định | Ý nghĩa |
|---|---|---|
| Instance gửi heartbeat | 30 giây | `eureka.instance.lease-renewal-interval-in-seconds` |
| Server xoá instance không gửi heartbeat | 90 giây | `eureka.instance.lease-expiration-duration-in-seconds` |
| Client tải lại registry | 30 giây | `eureka.client.registry-fetch-interval-seconds` |
| Bộ nhớ đệm phía client của LoadBalancer | 35 giây (mặc định của cache) | Thêm một lớp trễ nữa |

**Ví dụ:** một instance inventory chết đột ngột, không kịp huỷ đăng ký. Nó có thể vẫn nằm trong danh sách của order service tới **khoảng 2–3 phút**:

- tới 90 giây để server xoá nó;
- cộng thêm thời gian để client và cache làm mới.

Trong khoảng đó, một phần lời gọi sẽ rơi vào instance đã chết.

Instance tắt êm thì khác: nó gửi lệnh huỷ đăng ký ngay. Nhưng client vẫn có thể giữ danh sách cũ cho tới lần làm mới tiếp theo.

**Self-preservation mode.** Khi số heartbeat nhận được giảm mạnh bất thường (thường do sự cố mạng giữa server và các instance), Eureka ngừng xoá instance, để tránh xoá nhầm hàng loạt. Đây là lựa chọn ưu tiên tính sẵn sàng hơn tính chính xác: thà trả về danh sách có vài instance chết, còn hơn một danh sách rỗng.

**Hệ quả:** discovery dựa trên registry **luôn** cần đi kèm timeout ngắn, retry sang instance khác cho lời gọi idempotent, và circuit breaker. Đừng kỳ vọng registry chính xác tức thì.

### 3.4 Client-side load balancing

Khi `RestClient.Builder` được đánh dấu `@LoadBalanced`, Spring Cloud thêm vào một interceptor. Mỗi lời gọi đi qua bốn bước:

1. Order service gọi `http://inventory-service/stock/42`.
2. Interceptor nhận ra host `inventory-service` là tên service, hỏi `ServiceInstanceListSupplier` danh sách instance (từ registry, có cache).
3. Bộ chọn (mặc định **round robin**, có thể đổi sang random hoặc tuỳ biến, ví dụ ưu tiên cùng vùng) chọn một instance.
4. URL được viết lại thành `http://10.0.3.17:8080/stock/42` rồi gửi đi.

So với load balancer trung gian:

- **được:** bớt một bước nhảy mạng, và bỏ được một điểm lỗi tập trung;
- **mất:** mỗi service phải tự giữ logic chọn instance, và tự chịu độ trễ của registry.

### 3.5 Gateway xử lý một request

Spring Cloud Gateway truyền thống chạy trên **WebFlux và Netty** (non-blocking). Từ release train 2023.0, có thêm biến thể **Gateway Server MVC** chạy trên Spring MVC, dành cho đội không muốn dùng reactive.

Một request đi qua Gateway theo năm bước:

```text
 Request GET /api/orders/1001
   1. Khớp route: predicate Path=/api/orders/**  -> route "orders"
   2. Pre-filter: kiểm tra JWT, giới hạn tần suất (Redis), StripPrefix=1, thêm X-Request-Id
   3. Chuyển tiếp: uri lb://order-service  -> LoadBalancer chọn instance
   4. Post-filter: thêm header bảo mật, ghi metric, ghi log truy cập
   5. Trả response cho client
```

Gateway nằm trên đường đi của **mọi** request. Vì vậy, với bản WebFlux, bất kỳ thao tác chặn (blocking) nào trong filter, như gọi JDBC hay `RestTemplate`, cũng chiếm thread event loop và làm chậm toàn bộ cổng vào.

## 4. Sử dụng trong thực tế

Mục này dựng các thành phần cho ShopNow ở giai đoạn còn chạy trên máy ảo, theo thứ tự: quản lý phiên bản, Config Server, client đọc cấu hình, discovery, gọi service theo tên, và Gateway.

### 4.1 Quản lý phiên bản bằng BOM

Phiên bản Spring Cloud phải khớp với phiên bản Spring Boot. Đoạn cấu hình Maven dưới đây nhập BOM của release train, để mọi starter Spring Cloud dùng phiên bản tương thích với nhau.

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

Khi nâng Spring Boot, luôn kiểm tra bảng tương thích trên trang dự án Spring Cloud, và nâng release train cùng lúc.

Spring Cloud có một bộ kiểm tra tương thích chạy lúc khởi động. Nó dừng ứng dụng nếu phát hiện phiên bản Boot không được hỗ trợ. Đừng tắt nó (`spring.cloud.compatibility-verifier.enabled=false`) chỉ để "cho chạy được".

### 4.2 Config Server đọc từ Git

Config Server là một ứng dụng Spring Boot nhỏ. Đoạn code và cấu hình dưới đây bật nó, đọc từ một repo Git riêng.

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

Repo `shopnow-config` chứa `application.yml` (dùng chung), `order-service.yml`, `order-service-prod.yml`... Mọi thay đổi cấu hình đều đi qua pull request, nên có review và có lịch sử.

**Không** lưu bí mật dạng văn bản thường trong repo này. Có ba lựa chọn, từ tạm được tới tốt nhất:

- dùng tính năng mã hoá của Config Server (`{cipher}...`);
- dùng backend Vault;
- để bí mật trong một hệ thống quản lý bí mật riêng, repo chỉ lưu tham chiếu tới nó.

### 4.3 Service đọc cấu hình và làm mới lúc chạy

Order service khai báo nguồn cấu hình, và một nhóm thuộc tính muốn đổi được lúc chạy. Để ý `fail-fast` đi kèm retry.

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

**Lưu ý quan trọng:** `CheckoutProperties` là một `record`, tức bất biến. Rebinder của Spring Cloud không sửa được nó tại chỗ, nên đoạn code trên **không** thấy giá trị mới sau refresh.

Có hai cách sửa:

- dùng class `@ConfigurationProperties` có setter (JavaBean), để rebind sửa trực tiếp object đang được tham chiếu;
- hoặc đặt cả bean cấu hình lẫn `CheckoutService` vào `@RefreshScope`, để chúng được tạo lại sau refresh.

Hai lưu ý thêm:

- Retry khi kết nối Config Server cần có thêm `spring-retry` trong classpath.
- Những chi tiết kiểu này nên được kiểm chứng bằng test tích hợp, trước khi dựa vào refresh để bật tắt tính năng trên production.

### 4.4 Đăng ký và tra cứu bằng Eureka

Eureka Server cũng là một ứng dụng Spring Boot, có `@EnableEurekaServer`. Mỗi service thêm starter client và trỏ tới server.

Đoạn cấu hình dưới đây của inventory service rút ngắn các mốc thời gian, để registry cập nhật nhanh hơn mặc định:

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

Hai điểm trong cấu hình:

- **Rút ngắn chu kỳ** giúp instance chết bị loại nhanh hơn, đổi lại tăng tải lên Eureka vì có nhiều heartbeat hơn. Với vài trăm instance, mức trên vẫn nhẹ.
- **Khai báo hai Eureka server** cho tính sẵn sàng cao; các server sao chép registry cho nhau.

### 4.5 Gọi service theo tên bằng `@LoadBalanced` RestClient

Đoạn code dưới đây tạo `RestClient` gọi inventory theo tên, kết hợp HTTP interface như trong [bài về RestClient](spring-rest-client). Để ý `@LoadBalanced` trên builder, và base URL dùng tên service thay vì host thật.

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

Kết quả: thêm hay bớt instance inventory không cần đổi gì ở order service.

Ba lưu ý:

- **Dùng HTTP interface thay vì Spring Cloud OpenFeign.** Nhóm phát triển OpenFeign đã tuyên bố nó ở trạng thái hoàn thiện tính năng (feature complete), và khuyên dùng HTTP interface cho code mới.
- **`timeouts(...)`** là một helper tạo request factory có connect timeout và read timeout.
- **Timeout ngắn là bắt buộc.** Vì registry có độ trễ (mục 3.3), cần timeout ngắn cùng retry sang instance khác cho lời gọi idempotent.

### 4.6 Spring Cloud Gateway làm cổng vào

Gateway nhận mọi request từ ứng dụng di động và web. Cấu hình dưới đây làm ba việc: định tuyến theo đường dẫn, bỏ tiền tố `/api`, và giới hạn tần suất bằng Redis.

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

Bộ giới hạn tần suất cần biết đếm theo "ai". `KeyResolver` dưới đây trả lời câu hỏi đó:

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

Ba lưu ý khi dùng Gateway:

- **Tiền tố cấu hình đã đổi.** Từ release train 2025.0, tiền tố thuộc tính của bản WebFlux đổi sang `spring.cloud.gateway.server.webflux.*`; tiền tố cũ bị đánh dấu deprecated. Hãy kiểm tra tài liệu của phiên bản bạn dùng.
- **Service phía sau vẫn phải kiểm tra quyền.** Xác thực JWT ở Gateway giúp từ chối request không hợp lệ từ sớm. Nhưng request nội bộ có thể không đi qua Gateway, và quyền chi tiết ("đơn này có phải của người dùng này không") chỉ service sở hữu dữ liệu mới biết.
- **Lấy đúng IP của client.** Nếu Gateway đứng sau một load balancer hay proxy khác, `getRemoteAddress()` trả về IP của proxy. Hãy lấy IP thật từ `X-Forwarded-For` một cách có kiểm soát, chỉ tin header do proxy của mình đặt.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây hay gặp khi đưa Spring Cloud lên production, đặc biệt khi kết hợp với Kubernetes.

### 5.1 Config Server thành điểm lỗi duy nhất lúc khởi động

- **Triệu chứng:** Config Server gặp sự cố đúng lúc deploy. Mọi service mới khởi động đều thất bại; hoặc tệ hơn, khởi động với cấu hình mặc định sai, ví dụ trỏ vào database của môi trường khác.
- **Nguyên nhân:** chỉ có một instance Config Server; dùng `optional:` mà không có cấu hình cục bộ an toàn.
- **Cách phát hiện:** log khởi động có dòng "Could not locate PropertySource"; service chạy với giá trị mặc định.
- **Cách sửa:** chạy Config Server nhiều instance sau load balancer; dùng `fail-fast` kèm retry để không chạy bằng cấu hình sai; giá trị mặc định trong code phải an toàn, không trỏ vào tài nguyên thật.

### 5.2 Refresh tưởng có tác dụng nhưng không

- **Triệu chứng:** đổi `shopnow.checkout.new-promotion-engine` trong Git rồi gọi refresh. Endpoint trả về danh sách khoá đã đổi, nhưng hành vi không thay đổi; hoặc chỉ một số instance thay đổi.
- **Nguyên nhân:** có ba khả năng:
  - bean dùng `@Value` trong một singleton thường;
  - `@ConfigurationProperties` dạng record không nằm trong `@RefreshScope`;
  - chỉ gọi `/actuator/refresh` trên một instance, thay vì `busrefresh`.
- **Cách phát hiện:** `/actuator/env` cho thấy giá trị mới, nhưng log hay hành vi cho thấy giá trị cũ; so sánh kết quả giữa các instance.
- **Cách sửa:** đặt bean phụ thuộc cấu hình động vào `@RefreshScope`, hoặc dùng `@ConfigurationProperties` dạng JavaBean; dùng Spring Cloud Bus để refresh mọi instance. Với cờ tính năng quan trọng, cân nhắc một hệ thống feature flag chuyên dụng.

### 5.3 Gọi vào instance đã chết

- **Triệu chứng:** sau khi một instance bị tắt đột ngột, khoảng 1/n lời gọi tới service đó lỗi kết nối hoặc timeout, kéo dài 1–3 phút.
- **Nguyên nhân:** registry và cache của client có độ trễ (mục 3.3), và instance không kịp huỷ đăng ký.
- **Cách phát hiện:** metric lỗi theo instance đích; log "Connection refused" tới cùng một IP cụ thể.
- **Cách sửa:**
  - timeout ngắn;
  - retry sang instance khác cho lời gọi idempotent (`spring.cloud.loadbalancer.retry`);
  - circuit breaker;
  - rút ngắn chu kỳ heartbeat và chu kỳ làm mới;
  - tắt êm, để instance kịp huỷ đăng ký trước khi dừng.

:::pitfall Coi registry như nguồn sự thật tức thì
Service discovery dựa trên heartbeat luôn có độ trễ, từ hàng chục giây tới vài phút.

Hãy thiết kế lời gọi giữa các service như thể danh sách instance có thể sai bất cứ lúc nào: có timeout, retry có kiểm soát, và circuit breaker.
:::

### 5.4 Chồng hai lớp discovery và load balancing trên Kubernetes

- **Triệu chứng:** đã chuyển lên Kubernetes mà vẫn dùng Eureka. Xuất hiện lỗi khó hiểu khi pod được tạo lại (IP mới, nhưng Eureka vẫn giữ IP cũ); phân tải không đều.
- **Nguyên nhân:** có hai hệ thống cùng theo dõi "instance nào đang sống", và không đồng bộ với nhau: Kubernetes (dựa trên readiness probe) và Eureka (dựa trên heartbeat). Thêm nữa, load balancing phía client chồng lên kube-proxy.
- **Cách phát hiện:** số instance trong registry Eureka khác số pod đang Ready; có lời gọi tới IP của pod đã bị xoá.
- **Cách sửa:** trên Kubernetes, gọi qua Service (`http://inventory-service.shop.svc.cluster.local`) và bỏ Eureka. Nếu thật sự cần tính năng phía client (như chọn instance theo vùng), dùng Spring Cloud Kubernetes để đọc trực tiếp từ API của Kubernetes, thay vì duy trì một registry riêng.

### 5.5 Chặn event loop trong filter của Gateway

- **Triệu chứng:** khi một service phía sau chậm, toàn bộ Gateway chậm theo, dù CPU của Gateway dùng rất ít.
- **Nguyên nhân:** trong bản Gateway chạy WebFlux, một filter tự viết gọi JDBC, `RestTemplate` hoặc `block()`, ví dụ để kiểm tra quyền.
- **Cách phát hiện:** thread dump thấy thread `reactor-http-nio-*` đứng chờ ở I/O; BlockHound trong test.
- **Cách sửa:** dùng client non-blocking (`WebClient`, Redis reactive) trong filter; hoặc chuyển sang Gateway Server MVC nếu đội không quen reactive. Giữ logic trong Gateway ở mức tối thiểu: định tuyến, xác thực, giới hạn tần suất.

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

- **Config Server:** tối thiểu 2 instance sau load balancer; bật `clone-on-start`; theo dõi thời gian phản hồi và lỗi truy cập Git. Nhờ bản clone có sẵn trên Config Server, service vẫn khởi động được khi Git tạm lỗi.
- **Eureka:** tối thiểu 2–3 server sao chép cho nhau, đặt ở các vùng khác nhau; theo dõi số instance đăng ký của từng service, và trạng thái self-preservation.
- **Gateway:** tối thiểu 2 instance. Theo dõi nó như service quan trọng nhất, vì mọi request đều đi qua nó.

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

**Case study (kịch bản minh hoạ):**

- **Hiện tượng:** đội đổi ngưỡng `max-items-per-order` từ 50 xuống 20 bằng refresh. Endpoint refresh báo thành công, nhưng một nửa số instance vẫn cho đặt 50 sản phẩm.
- **Nguyên nhân:** có hai lỗi chồng lên nhau. Đội chỉ gọi `/actuator/refresh` vào một instance qua load balancer. Và `CheckoutProperties` là record nằm ngoài `@RefreshScope`, nên kể cả instance được refresh cũng không nhận giá trị mới.
- **Khắc phục:** chuyển sang `busrefresh`; đặt các bean đọc cấu hình động vào `@RefreshScope`; thêm test tích hợp xác nhận giá trị mới có tác dụng sau refresh; thêm vào quy trình bước kiểm tra `/actuator/configprops` trên mọi instance.

## 8. Góc phỏng vấn

Câu hỏi về Spring Cloud thường kiểm tra bạn có hiểu giới hạn của từng thành phần và mối quan hệ với Kubernetes hay không.

:::interview "Spring Cloud giải quyết những bài toán gì? Chạy trên Kubernetes thì còn cần không?"
**Câu trả lời tốt:**

- **Các thành phần:** Config Server cho cấu hình tập trung từ Git và refresh lúc chạy; Eureka hoặc Consul cho service discovery; Spring Cloud LoadBalancer cho client-side load balancing; Gateway làm cổng vào với định tuyến, xác thực, giới hạn tần suất; CircuitBreaker bọc Resilience4j.
- **Trên Kubernetes:** Service và DNS đã làm discovery và phân tải, ConfigMap/Secret làm cấu hình. Vì vậy tôi bỏ Eureka để tránh có hai nguồn sự thật.
- **Phần vẫn đáng dùng:** Config Server, nếu cần cấu hình nằm trong Git có review và refresh được; Spring Cloud Gateway, khi cần logic gateway viết bằng Java, đặt phía sau Ingress.

**Câu trả lời bị trừ điểm:** "Microservice thì phải dùng Spring Cloud", hoặc dùng Eureka song song với Kubernetes Service mà không giải thích.
:::

:::interview "Refresh cấu hình lúc chạy hoạt động thế nào? Rủi ro là gì?"
**Câu trả lời tốt:**

- **Cơ chế:** sau khi đổi trong Git, gọi `/actuator/refresh` (cho một instance) hoặc `/actuator/busrefresh` (cho mọi instance, qua RabbitMQ/Kafka). Instance đọc lại cấu hình, phát `EnvironmentChangeEvent`, rebind các `@ConfigurationProperties` dạng JavaBean, và huỷ các bean `@RefreshScope` để lần gọi sau tạo lại.
- **Rủi ro:**
  - bean dùng `@Value` trong singleton thường, hay `@ConfigurationProperties` dạng record nằm ngoài `@RefreshScope`, không nhận giá trị mới;
  - các instance refresh không đồng thời, nên có một giai đoạn giá trị bị lẫn lộn;
  - một số cấu hình (connection pool, định dạng message) không nên đổi lúc đang chạy.
- **Cách kiểm chứng:** xem `/actuator/configprops` trên mọi instance, và có test tích hợp cho cơ chế refresh.

**Câu trả lời bị trừ điểm:** "Đổi trong Git là service tự nhận", hoặc không biết `@RefreshScope`.
:::

## Key takeaways

- Spring Cloud gồm Config Server, discovery (Eureka/Consul), LoadBalancer phía client và Gateway; phát hành theo release train khớp với Boot.
- Refresh rebind `@ConfigurationProperties` có setter và tạo lại bean `@RefreshScope`; `@Value` trong singleton và record giữ giá trị cũ.
- Registry dựa trên heartbeat có độ trễ tới vài phút; luôn kèm timeout, retry cho lời gọi idempotent và circuit breaker.
- Trên Kubernetes, dùng Service và ConfigMap thay cho Eureka; chỉ giữ phần Spring Cloud mang lại giá trị rõ ràng.
- Gateway trên WebFlux không được chặn event loop; service phía sau vẫn phải tự kiểm tra quyền.
- Config Server, Eureka, Gateway cần chạy nhiều instance; thay đổi cấu hình đi qua review và có đường quay lại.
