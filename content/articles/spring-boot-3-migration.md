---
id: art-spring-boot-3-migration
slug: spring-boot-3-migration
title: "Nâng cấp Spring Boot 2.7 lên 3.x: Jakarta, Security 6, Hibernate 6 và cách rollout"
summary: "Bản đồ thay đổi ồn ào và im lặng khi nâng Spring Boot 2.7 lên 3.x (Java 17, Jakarta EE, Security 6, Hibernate 6, Micrometer Tracing), tự động hoá bằng OpenRewrite và kế hoạch rollout an toàn cho hàng chục service."
topic: spring
subtopic: "Spring Boot"
level: expert
readTimeMin: 28
tags: [spring-boot-3, migration, jakarta-ee, spring-security-6, hibernate-6, openrewrite]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-49, q-spring-50]
relatedArticles: [spring-boot-autoconfiguration, spring-boot-production, spring-security-architecture, spring-application-context-internals]
---

Nâng cấp framework lớn là công việc không tạo ra tính năng mới cho người dùng nhưng rủi ro production lại cực cao. Tuy nhiên với Spring Boot 2.7 (hết hỗ trợ mã nguồn mở từ cuối năm 2023), trì hoãn đồng nghĩa sống chung với các CVE không còn bản vá và không thể tích hợp SDK đối tác chỉ hỗ trợ `jakarta.*`. Bài này đi thẳng vào những thay đổi phá vỡ thực sự nguy hiểm — đặc biệt là nhóm **thay đổi im lặng** không hiện lúc biên dịch — cùng quy trình tự động hoá và rollout không downtime cho hệ thống 40 microservice.

*(Đã qua bước đổi `javax.*` sang `jakarta.*`? Bạn có thể nhảy thẳng sang Mục 2.2 cho các thay đổi im lặng của Hibernate 6/Tracing/Log, Mục 3.3–3.4 cho OpenRewrite & filter tương thích, và Mục 6 cho kế hoạch rollout 6 đợt.)*

## 1. Tổng quan: bài toán và bản chất của nâng cấp Spring Boot 3

### 1.1 Vấn đề thực tế trên hệ thống nhiều service

**ShopNow** đang vận hành 40 service Spring Boot 2.7 trên Java 11 kèm một thư viện nền tảng nội bộ (`shopnow-platform` lo bảo mật, logging, HTTP client). Đội bảo mật đặt deadline vì hai lý do: hàng loạt CVE mới trên Spring 5.x không còn bản vá OSS, và SDK cổng thanh toán mới bắt buộc `jakarta.*`.

Một nhóm thử đổi thẳng version trong `pom.xml` từ `2.7.18` lên `3.2.x` và bấm build: hơn 600 lỗi biên dịch ập tới, toàn bộ `SecurityConfig` hỏng, Springfox (Swagger) không chạy, và sau khi chật vật sửa xong biên dịch thì hàng loạt integration test vẫn đỏ vì trùng khoá chính trong database. Ước tính sơ bộ lên tới *"1 tuần/service × 40 service"* khiến cả dự án bị đình lại.

### 1.2 Nâng cấp Spring Boot 3 là gì và bản đồ thay đổi cốt lõi

**Spring Boot 3.0** (phát hành 11/2022) là bản nâng cấp major đầu tiên kể từ 2.0, kéo theo cả một thế hệ nền tảng mới thay đổi cùng lúc — không chỉ ở code của bạn mà còn ở toàn bộ thư viện bên thứ ba:

```text
Boot 2.7 / Java 11                    Boot 3.x / Java 17+
Spring Framework 5.3          ───>    Spring Framework 6.x
javax.persistence, servlet... ───>    jakarta.persistence, servlet...
Spring Security 5.7 / 5.8     ───>    Spring Security 6.x
Hibernate 5.6                 ───>    Hibernate 6.x
Spring Cloud Sleuth           ───>    Micrometer Tracing (W3C)
spring.factories (autoconfig) ───>    AutoConfiguration.imports
```

Vượt qua được mốc Jakarta EE của Boot 3 không chỉ khôi phục bản vá bảo mật và tương thích hệ sinh thái, mà còn mở đường cho **Java 21 virtual threads** (Boot 3.2+), `RestClient`, Micrometer Observation, structured logging (Boot 3.4+) và các bước nâng cấp lên Boot 4 (11/2025, Spring Framework 7) nhẹ nhàng hơn rất nhiều.

## 2. Cơ chế và bản đồ thay đổi phá vỡ: Ồn ào vs Im lặng

Mô hình tư duy quan trọng nhất của Senior khi lên kế hoạch migration là phân đôi toàn bộ thay đổi:
1. **Nhóm ồn ào:** lỗi biên dịch hoặc ứng dụng không khởi động được. Nhóm này tốn công nhưng **an toàn**, vì không bao giờ lọt lên production.
2. **Nhóm im lặng:** code biên dịch xanh, ứng dụng khởi động bình thường, nhưng **hành vi lúc chạy đã đổi** (URL có dấu `/` cuối trả 404, sequence sinh ID trùng, thuộc tính đổi tên bị bỏ qua, trace phân tán đứt đôi, pipeline log hỏng). Một kế hoạch migration tốt dành phần lớn năng lượng để khoanh vùng nhóm thứ hai.

### 2.1 Java 17, Jakarta EE và Spring Security 6

- **Java 17 là mức tối thiểu:** từ Java 16/17, JDK đóng gói chặt nội bộ (`sun.*`, private field) khiến các thư viện cũ dùng reflection (Lombok cũ, serializer, mock lib, APM agent) văng `InaccessibleObjectException`. Vì Boot 2.7 chạy tốt trên Java 17, hãy **nâng Java 17 trước trên Boot 2.7** và deploy riêng để tách hẳn hai nguồn rủi ro.
- **`javax.*` → `jakarta.*`:** đổi toàn bộ gói API Java EE (`javax.persistence`, `javax.servlet`, `javax.validation`, `javax.annotation`, `javax.transaction`). **Cảnh báo:** `javax.sql`, `javax.crypto`, `javax.net.ssl`, `javax.naming` thuộc JDK nên giữ nguyên — tìm-và-thay toàn cục sẽ phá hỏng code. Điểm nghẽn thật sự nằm ở thư viện bên thứ ba biên dịch với `javax.servlet` sẽ nổ `ClassNotFoundException` trên Tomcat 10.1 (ví dụ: **Springfox** bỏ hỗ trợ → thay bằng `springdoc-openapi 2.x`; **Apache HttpClient 4** không còn được `RestTemplate` hỗ trợ → lên HttpClient 5).
- **Spring Security 6:**
  - *Ồn ào:* xoá `WebSecurityConfigurerAdapter`, `authorizeRequests()`, `antMatchers()`/`mvcMatchers()`/`regexMatchers()`, `@EnableGlobalMethodSecurity` → thay bằng bean `SecurityFilterChain`, `authorizeHttpRequests()`, `requestMatchers()`, `@EnableMethodSecurity` (mặc định `prePostEnabled = true`).
  - *Im lặng:* `SecurityContextHolderFilter` mặc định **không tự lưu** `SecurityContext` vào session nếu bạn tự gán trong custom filter (triệu chứng: đăng nhập xong nhưng request sau thành chưa đăng nhập → phải gọi tường minh `SecurityContextRepository.saveContext(...)`); `authorizeHttpRequests` nay áp dụng cả cho dispatch `ERROR` và `FORWARD` nên dễ vô tình chặn trang lỗi nội bộ.
  - **Cầu nối bắt buộc:** **Spring Security 5.8** đã có sẵn API mới và chạy được trên Boot 2.7 — hãy chuyển toàn bộ cấu hình bảo mật ngay trên 5.8 trước khi đụng Boot 3.

### 2.2 Hibernate 6, Web, Observability và Auto-configuration (Nhóm im lặng)

| Thành phần | Thay đổi cốt lõi trên Boot 3 | Hệ quả im lặng trên production |
|---|---|---|
| **Hibernate 6** (`org.hibernate.orm`) | Sequence mặc định đổi từ `hibernate_sequence` sang `<entity>_SEQ` (`allocationSize = 50`); HQL chặt hơn; xoá `@TypeDef` | Lỗi chênh lệch bước nhảy lúc boot hoặc sinh **ID trùng khoá chính**; SQL join/phân trang đổi plan gây chậm |
| **Spring MVC 6** | Mặc định **không khớp dấu `/` cuối URL** (`GET /orders/` ≠ `/orders`); `HttpStatus` → `HttpStatusCode` | Ứng dụng mobile cũ hoặc webhook đối tác gọi kèm `/` cuối nhận **404** (không hiện trong alert 5xx!) |
| **Tracing** | Bỏ Spring Cloud Sleuth → **Micrometer Tracing** (Brave/OTel), mặc định chuẩn **W3C** (`traceparent`) thay vì **B3** | Trong giai đoạn **mixed fleet** (lẫn 2.7 và 3.x), distributed trace bị **đứt đôi** tại ranh giới service |
| **Actuator & Log** | `httptrace` → `httpexchanges`; timestamp mặc định trong log đổi sang **ISO-8601** (có chữ `T` và múi giờ) | Regex phân tích log và các alert dựa trên log im lặng ngừng bắn cảnh báo |
| **Config & Auto-config** | Thuộc tính đổi tên (`spring.redis.*` → `spring.data.redis.*`); bỏ đăng ký auto-config qua `spring.factories` | Thuộc tính cũ bị **bỏ qua im lặng** (app nối về `localhost:6379`); starter nội bộ dùng `spring.factories` **"biến mất"** không báo lỗi |
| **Spring Data 3** | `PagingAndSortingRepository` không còn kế thừa `CrudRepository` | Repository chỉ kế thừa interface này mất `save()` / `findById()` |

### 2.3 Lộ trình theo bậc và tương thích hai chiều (Mixed Fleet)

Thay vì nhảy cóc một mạch từ 2.x lên 3.x mới nhất, mỗi service đi theo các bậc nhỏ, mỗi bậc deploy và kiểm chứng độc lập. Sơ đồ dưới mô tả chu trình nâng cấp một service cùng thư viện nền tảng:

```flow
title: Lộ trình nâng cấp theo bậc: tách nguồn lỗi và giữ đường quay lui
actors: Platform Team, Dev / CI, Service Repo, Staging & Canary
Platform Team -> Platform Team: phát hành song song lib cho 2.7 và 3.x | Chuyển sang AutoConfiguration.imports (chạy được từ 2.7).
Dev / CI -> Service Repo: Bước 1: lên Java 17 + Boot 2.7.18 + Security 5.8 | Bật -Xlint:deprecation, sửa Security API mới.
Service Repo -> Staging & Canary: deploy ổn định trên 2.7 + Java 17 | Tách hoàn toàn lỗi JDK & Security khỏi bước Jakarta.
Dev / CI -> Service Repo: Bước 2: chạy OpenRewrite lên Boot 3.0 | Đổi javax->jakarta, API cơ học; review git diff.
Dev / CI -> Service Repo: thêm properties-migrator + cấu hình Hibernate 6 / B3+W3C | Sửa hết cảnh báo đổi tên thuộc tính.
Service Repo -> Staging & Canary: chạy IT trên schema giống prod + Canary 5% | So sánh 5xx, 404, p99, trace, log parser.
Staging & Canary --> Dev / CI: đạt toàn bộ ngưỡng -> tăng 25% -> 100% | Giữ artifact 2.7 sẵn sàng rollback 1 chạm.
```

Trong suốt nhiều tuần rollout 40 service, hệ thống luôn ở trạng thái **mixed fleet** (nửa Boot 2.7, nửa Boot 3.x chạy song song). Sơ đồ thứ hai mô tả các điểm tương thích hai chiều bắt buộc phải giữ trong giai đoạn này:

```flow
title: Tương thích Mixed Fleet: Tracing W3C+B3 và giám sát 404 trailing slash
actors: Mobile App cũ, Boot 3 Service, Boot 2.7 (Sleuth), Observability
Mobile App cũ -> Boot 3 Service: GET /categories/ (có dấu / cuối) | Không còn khớp mặc định ở Spring 6!
Boot 3 Service -> Boot 3 Service: TrailingSlashCompatFilter chuẩn hoá & tăng metric | Đếm lượng client cũ cần sửa.
Boot 3 Service -> Boot 2.7 (Sleuth): gọi nội bộ kèm cả header W3C và B3 | Cấu hình dual propagation.
Boot 2.7 (Sleuth) -> Observability: gửi span nối tiếp đúng traceId (đọc B3) | Trace toàn tuyến không bị đứt.
Boot 3 Service -> Observability: xuất metric 5xx, 404 theo URI và log ISO-8601
Observability --> Boot 3 Service: xác nhận không tăng 404, log parse 100%, trace liền mạch
note: Chỉ gỡ B3, compat filter và legacy sequence SAU KHI toàn bộ 40 service đã lên Boot 3 ổn định
```

## 3. Triển khai thực tế và kiểm thử từng bước

Mục này thực hành nâng cấp `order-service` của ShopNow qua từng bước có thể merge và deploy độc lập.

### 3.1 Bước 0–1: Kiểm kê, nâng Java 17 và dọn deprecation trên Boot 2.7.18

Trước khi đụng một dòng code nào, chạy bộ lệnh kiểm kê thư viện và ghi lại **số liệu nền (baseline)** của service (p50/p99, thời gian khởi động, heap, slow query):

```bash
# Tìm thư viện còn kéo API javax của Java EE
mvn -q dependency:tree -Dincludes=javax.servlet,javax.persistence,javax.validation
# Đếm dòng import javax cần đổi (loại trừ phần thuộc JDK)
grep -rn "import javax\." src/ | grep -v -E "javax\.(sql|crypto|net|naming|security\.auth)" | wc -l
# Rà thuộc tính dễ bị đổi tên
grep -rn -E "spring\.(redis|sleuth)|management\.metrics\.export" src/main/resources/
```

Tiếp theo, nâng lên Boot `2.7.18`, Java 17 và Security `5.8.x`, bật `-Xlint:deprecation` để trình biên dịch chỉ mặt toàn bộ API sắp bị xoá ở 3.0. Đồng thời chuyển file đăng ký auto-configuration của thư viện nội bộ sang `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`:

```xml
<parent>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-parent</artifactId>
  <version>2.7.18</version>
</parent>
<properties>
  <java.version>17</java.version>
  <spring-security.version>5.8.13</spring-security.version>
</properties>
<build>
  <plugins>
    <plugin>
      <groupId>org.apache.maven.plugins</groupId>
      <artifactId>maven-compiler-plugin</artifactId>
      <configuration>
        <compilerArgs><arg>-Xlint:deprecation</arg></compilerArgs>
      </configuration>
    </plugin>
  </plugins>
</build>
```

Deploy bước này lên production và theo dõi vài ngày trước khi sang bước tiếp theo.

### 3.2 Bước 2: Chuyển Spring Security sang API mới (ngay trên 5.8) và khoá bằng test

Viết lại cấu hình bảo mật theo phong cách lambda DSL của Security 6 — cấu hình này chạy y hệt trên cả 5.8 và 6.x:

```java
@Configuration
@EnableMethodSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable()) // API stateless dùng JWT
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/orders").hasAuthority("SCOPE_orders:write")
                        .requestMatchers("/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
                .build();
    }
}
```

Khoá chặt lưới an toàn bằng bài test bảo mật `@WebMvcTest` chạy được qua mọi bước nâng cấp sau đó:

```java
@WebMvcTest(OrderController.class)
@Import(SecurityConfig.class)
class OrderSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean OrderService orders;

    @Test
    void requiresWriteScopeToCreateOrder() throws Exception {
        mvc.perform(post("/orders").with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_orders:read"))))
           .andExpect(status().isForbidden());
        mvc.perform(get("/admin/metrics").with(jwt().authorities(new SimpleGrantedAuthority("ROLE_USER"))))
           .andExpect(status().isForbidden());
    }
}
```

### 3.3 Bước 3: Tự động hoá bằng OpenRewrite và bắt thuộc tính đổi tên

Dùng **OpenRewrite** để xử lý hàng trăm file cơ học (đổi đúng các gói `javax` → `jakarta`, nâng BOM, đổi tên thuộc tính trong repo, sửa API bị xoá), sau đó luôn review kỹ toàn bộ `git diff`:

```bash
mvn -U org.openrewrite.maven:rewrite-maven-plugin:run \
  -Drewrite.recipeArtifactCoordinates=org.openrewrite.recipe:rewrite-spring:RELEASE \
  -Drewrite.activeRecipes=org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_0
git diff --stat
```

Thêm tạm `spring-boot-properties-migrator` (scope `runtime`) để Spring Boot in cảnh báo rõ ràng lúc khởi động cho mọi thuộc tính đổi tên và tự ánh xạ tạm thời — nhớ **gỡ bỏ** ngay sau khi dọn sạch toàn bộ cảnh báo:

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-properties-migrator</artifactId>
  <scope>runtime</scope>
</dependency>
```

### 3.4 Bước 4–5: Xử lý Hibernate 6, Trailing Slash, Tracing và lên tiếp 3.x

Trong giai đoạn chuyển tiếp, giữ nguyên chiến lược tên sequence cũ để tránh trùng khoá chính, sau đó chuyển dần sang `@SequenceGenerator` tường minh khớp với `INCREMENT BY` của sequence thật trong PostgreSQL:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        id:
          db_structure_naming_strategy: legacy # giữ hibernate_sequence như Hibernate 5
management:
  tracing:
    propagation:
      consume: [w3c, b3]  # nhận cả trace từ Boot 2.7 (Sleuth) lẫn Boot 3
      produce: [w3c, b3]  # gửi cả hai cho tới khi service cuối cùng lên Boot 3
```

Nếu ứng dụng di động cũ vẫn gọi endpoint có dấu `/` ở cuối, dựng một filter tạm thời ở độ ưu tiên cao nhất (chạy **trước** Spring Security để rule bảo mật khớp đúng URI chuẩn hoá) kèm bộ đếm Micrometer để biết chính xác khi nào client cũ đã cập nhật hết và gỡ filter:

```java
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class TrailingSlashCompatFilter extends OncePerRequestFilter {
    private final Counter legacyCalls;

    TrailingSlashCompatFilter(MeterRegistry registry) {
        this.legacyCalls = registry.counter("http.legacy.trailing_slash");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String uri = req.getRequestURI();
        if (uri.length() > 1 && uri.endsWith("/")) {
            legacyCalls.increment();
            String fixed = uri.substring(0, uri.length() - 1);
            chain.doFilter(new HttpServletRequestWrapper(req) {
                @Override public String getRequestURI() { return fixed; }
                @Override public String getServletPath() { return fixed; }
            }, res);
            return;
        }
        chain.doFilter(req, res);
    }
}
```

Sau khi bản 3.0 chạy ổn định, tiếp tục đi từng bậc 3.1 → 3.2 → 3.4+ theo release notes và recipe OpenRewrite tương ứng. Các tính năng mới như Java 21 virtual threads nên bật ở một PR/deploy tách biệt để đo lường độc lập.

## 4. Bẫy thường gặp và sự cố

Toàn bộ năm bẫy dưới đây đều vượt qua trình biên dịch và chỉ lộ ra khi ứng dụng chạy trên staging hoặc production.

### 4.1 Thuộc tính đổi tên ngoài repo bị bỏ qua im lặng

- **Triệu chứng:** sau deploy bản Boot 3, Redis cache luôn trống kèm lỗi nối tới `localhost:6379`, hoặc metric không còn gửi sang Prometheus/Datadog.
- **Nguyên nhân:** tên thuộc tính đổi (`spring.redis.host` → `spring.data.redis.host`); Spring Boot không báo lỗi cho property dư thừa mà lặng lẽ rơi về giá trị mặc định. OpenRewrite chỉ sửa file trong repo code, không sửa biến môi trường trong Helm chart, ConfigMap hay Config Server.
- **Cách phát hiện:** kiểm tra cảnh báo của `spring-boot-properties-migrator` trên môi trường staging thật và đối chiếu `/actuator/configprops`.
- **Cách sửa:** rà soát và cập nhật đồng bộ tên thuộc tính trên **mọi** nguồn cấu hình (YAML, biến môi trường CI/CD, Helm, ConfigMap, Config Server) rồi mới gỡ migrator.

:::pitfall OpenRewrite không thể sửa Helm chart hay ConfigMap của bạn
Đổi xong `application.yml` trong repo mới giải quyết được một nửa. Các biến môi trường `SPRING_REDIS_HOST` khai báo trên Kubernetes hay Config Server vẫn giữ tên cũ và bị Spring Boot 3 bỏ qua hoàn toàn im lặng.
:::

### 4.2 Trùng khoá chính hoặc lỗi bước nhảy sequence trên Hibernate 6

- **Triệu chứng:** vừa bật traffic thật lên bản Boot 3, API tạo đơn văng `duplicate key value violates unique constraint "orders_pkey"`, hoặc ứng dụng chết lúc boot vì lệch `allocationSize`.
- **Nguyên nhân:** Hibernate 6 đổi tên sequence mặc định sang `<entity>_SEQ` với `allocationSize = 50`; nếu sequence mới được tạo từ 1 trong khi bảng đã có hàng triệu dòng, hoặc sequence cũ có `INCREMENT BY 1`, ID sinh ra sẽ đè lên dữ liệu cũ.
- **Cách phát hiện:** chạy integration test trên bản sao schema thật của production (Flyway migration thật, không dùng `ddl-auto: create` từ entity).
- **Cách sửa:** đặt `hibernate.id.db_structure_naming_strategy=legacy` cho giai đoạn chuyển tiếp, sau đó khai báo `@SequenceGenerator` tường minh khớp với tên và bước nhảy sequence trong DB.

### 4.3 Thư viện nội bộ "biến mất" vì vẫn dùng `spring.factories`

- **Triệu chứng:** audit log, header bảo mật hay custom metric từ thư viện `shopnow-platform` bỗng biến mất trên bản Boot 3 mà không có một dòng exception nào.
- **Nguyên nhân:** Spring Boot 3 bỏ hoàn toàn cơ chế nạp `EnableAutoConfiguration` từ `META-INF/spring.factories`.
- **Cách phát hiện:** kiểm tra `/actuator/conditions` trên Boot 3 không thấy auto-configuration của thư viện, hoặc chạy unit test `ApplicationContextRunner` của thư viện trên Boot 3.
- **Cách sửa:** nâng cấp thư viện nền tảng trước các service và chuyển đăng ký sang `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` (chạy tương thích ngược được từ Boot 2.7).

### 4.4 Distributed trace đứt đôi giữa service 2.7 và service 3.x

- **Triệu chứng:** một request đi qua 5 service trước đây hiện 1 cây trace liền mạch, nay bị tách thành 2–3 trace rời rạc ngay tại ranh giới service vừa nâng Boot 3.
- **Nguyên nhân:** service Boot 3 dùng Micrometer Tracing phát chuẩn W3C (`traceparent`), còn service 2.7 dùng Spring Cloud Sleuth mặc định chỉ hiểu chuẩn B3.
- **Cách phát hiện:** số lượng root trace tăng vọt sau mỗi đợt rollout; trace thiếu span của service gọi phía trước hoặc phía sau.
- **Cách sửa:** cấu hình service Boot 3 nhận và phát cả W3C lẫn B3 (`management.tracing.propagation.*`) trong suốt giai đoạn mixed fleet; chỉ tắt B3 ở Đợt cuối sau khi toàn bộ service đã lên Boot 3.

### 4.5 Cảnh báo dựa trên log ngừng hoạt động vì đổi sang ISO-8601

- **Triệu chứng:** lỗi thanh toán vẫn xảy ra nhưng hệ thống cảnh báo trên ELK/Loki im phăng phắc, dashboard log trống trơn.
- **Nguyên nhân:** định dạng timestamp mặc định của Boot 3 chuyển sang ISO-8601 (có chữ `T` và múi giờ), làm gãy các biểu thức regex parse log cũ.
- **Cách phát hiện:** so sánh tỉ lệ dòng log parse thành công trên staging trước và sau nâng cấp.
- **Cách sửa:** cập nhật parser (hoặc chuyển hẳn sang structured JSON logging có sẵn từ Boot 3.4+) trước khi rollout; nếu cần tạm thời giữ format cũ, đặt `logging.pattern.dateformat`.

## 5. Trade-off, so sánh và khi nào không dùng

| Quyết định | Phương án A | Phương án B | Khuyến nghị thực chiến |
|---|---|---|---|
| **Lộ trình phiên bản** | Nhảy thẳng 2.x → 3.x mới nhất | **Theo bậc: 2.7.18 → 3.0 → 3.x** | Theo bậc để cô lập nguyên nhân; chỉ nhảy thẳng cho service siêu nhỏ có test dày |
| **Thứ tự Java & Boot** | Nâng Java 17 và Boot 3 cùng lúc | **Java 17 trước trên Boot 2.7** | Nâng Java trước để tách lỗi đóng gói JDK & GC khỏi lỗi Jakarta/Hibernate |
| **Cách sửa code** | Sửa tay toàn bộ | **OpenRewrite + review kỹ** | Dùng OpenRewrite cho 80% phần cơ học, sửa tay thư viện thiếu Jakarta & nghiệp vụ |
| **Cách tổ chức team** | Mỗi đội tự mày mò | **Platform team làm lib + 2 pilot** | Platform chuẩn hoá lib & playbook trước giúp 40 service không dẫm lại cùng 1 vết xe đổ |
| **Chiến lược giữ bản cũ** | Nâng cấp lên Boot 3 | Mua commercial extended support | Commercial support chỉ để câu giờ cho hệ thống legacy sắp đóng cửa |

**Khi nào KHÔNG nên bấm nút nâng cấp ngay:**
- **Service sắp bị ngừng hoạt động (sunset) trong vài tháng** và nằm hoàn toàn trong mạng nội bộ: cô lập mạng và chốt ngày tắt thay vì đốt công sức nâng cấp.
- **Service chưa có integration test cho luồng tiền/dữ liệu cốt lõi:** dừng nâng cấp, viết bộ test tích hợp trước; không có test thì người dùng chính là người tìm giúp bạn nhóm thay đổi im lặng.
- **Phụ thuộc cốt lõi chưa có bản Jakarta:** xử lý (thay thế hoặc tách riêng) thư viện chặn đó trước khi nâng toàn bộ service.

Thứ tự ưu tiên nâng cấp cho tổ chức có nhiều microservice:

```text
1. Thư viện nền tảng nội bộ (phát hành song song 2 bản 2.7 & 3.x)
2. CI/CD pipeline, base Docker image Java 17, APM agent
3. 1–2 service mẫu (nội bộ, ít rủi ro) -> hoàn thiện playbook
4. Rollout theo đợt (ưu tiên: tiếp xúc Internet, nhiều CVE, phát triển mạnh)
5. Service nhạy cảm nhất (thanh toán, đặt hàng) khi quy trình đã thuần thục
6. Dọn dẹp chuyển tiếp (bỏ B3, bỏ TrailingSlashFilter, bỏ legacy sequence)
```

## 6. Vận hành production: Rollout an toàn cho 40 service

### 6.1 Kế hoạch 6 đợt và bộ chỉ số đánh giá Canary

| Đợt | Phạm vi triển khai | Điều kiện để mở đợt tiếp theo |
|---|---|---|
| **0** | Java 17 cho cả 40 service (giữ Boot 2.7); phát hành song song lib 2.7 & 3.x | Chạy production ổn định 1 tuần không phát sinh lỗi JVM/GC |
| **1** | 2 service mẫu ít rủi ro lên Boot 3 | Đạt chuẩn baseline, cập nhật đủ playbook & checklist |
| **2** | 15 service rủi ro thấp/trung bình | Không tăng 5xx, 404, latency; trace & log thông suốt |
| **3** | 20 service nghiệp vụ chính (trừ thanh toán/đặt hàng) | Như trên |
| **4** | `payment-service`, `order-service` | Canary 5% → 25% → 100% kéo dài nhiều ngày có người trực |
| **5** | Dọn dẹp cấu hình chuyển tiếp (B3, compat filter, legacy sequence) | 100% service đã chạy ổn định trên Boot 3 |

Khi chạy **Canary**, tuyệt đối không chỉ nhìn mỗi tỉ lệ lỗi 5xx — hãy đối chiếu đủ 7 chỉ số với baseline:
- **HTTP 5xx và độ trễ p50/p99** (`http.server.requests` theo cùng khung giờ, cùng tải).
- **Tỉ lệ HTTP 404 theo endpoint** (bắt ngay lỗi trailing slash hoặc sai rule Security 6).
- **Thời gian khởi động (`application.ready.time`)** và **JVM heap/GC** (điều chỉnh probe/memory limit nếu Hibernate 6 hay Java 17 thay đổi).
- **Thời gian truy vấn chính** (`pg_stat_statements` / slow query log để bắt SQL plan xấu hơn từ Hibernate 6).
- **Tỉ lệ dòng log parse thành công** trên pipeline tập trung và **tính toàn vẹn của distributed trace** qua ranh giới service cũ–mới.

**Luôn giữ sẵn đường quay lui (rollback):** bảo toàn artifact Boot 2.7 cuối cùng để deploy lại bằng 1 thao tác; mọi migration database trong thời gian nâng cấp chỉ được phép **expand-only** (chỉ thêm, không xoá/đổi tên cột) để bản 2.7 cũ vẫn chạy được trên schema mới; chưa gỡ cấu hình chuyển tiếp khi vẫn còn khả năng phải quay lui.

**Case study (kịch bản minh hoạ):** ở Đợt 2, `catalog-service` chạy Canary 5% thấy 0% lỗi 5xx nên đội đẩy lên 100%. Hai giờ sau CSKH báo người dùng ứng dụng mobile phiên bản cũ không tải được danh mục. Nguyên nhân: app cũ gọi `GET /categories/` (có `/` cuối) bị Spring Framework 6 trả **404**, mà gate Canary lúc đó chỉ giám sát 5xx. Đội rollback về bản 2.7 trong 5 phút, thêm `TrailingSlashCompatFilter` kèm metric `http.legacy.trailing_slash`, đưa tỉ lệ 404 vào tiêu chí Canary rồi deploy lại. Ba tháng sau, khi metric về gần 0 do người dùng đã cập nhật app, filter được gỡ bỏ gọn gàng.

## 7. Checklist trước khi rollout bản Boot 3

- **Đã nâng Java 17 và chuyển Security API (5.8) thành công ở một đợt deploy riêng trên Boot 2.7 chưa?**
- **Đã sạch 100% cảnh báo `spring-boot-properties-migrator` và đối chiếu cả cấu hình ngoài repo (Helm, ConfigMap, Config Server) chưa?**
- **Integration test có chạy trên bản sao schema thật của production để xác nhận sequence Hibernate 6 và SQL query plan không?**
- **Đã kiểm tra `/actuator/conditions` xác nhận đủ auto-configuration từ các thư viện nền tảng nội bộ chưa?**
- **Đã xác nhận trên staging rằng log ISO-8601 parse bình thường và distributed trace nối liền mạch với các service 2.7 (W3C + B3) chưa?**
- **Canary gate đã theo dõi cả tỉ lệ 404 lẫn 5xx, có artifact Boot 2.7 sẵn sàng rollback 1 chạm và schema DB tương thích ngược chưa?**

## 8. Góc phỏng vấn

Câu hỏi về nâng cấp Spring Boot 3 là thước đo trực tiếp năng lực Staff/Senior: không chỉ biết danh sách breaking changes mà còn biết tổ chức rollout giảm thiểu blast radius trên hàng chục microservice.

:::interview "Nâng Spring Boot 2.7 lên 3.x cần xử lý những thay đổi phá vỡ nào? Bạn dùng công cụ gì để hỗ trợ?"
Tôi chia các thay đổi thành **nhóm ồn ào** (lỗi biên dịch/startup) và **nhóm im lặng** (nguy hiểm nhất vì chỉ lộ lúc chạy):

- **Java 17 tối thiểu:** nâng trước ngay trên Boot 2.7 để tách lỗi đóng gói nội bộ JDK (`InaccessibleObjectException`) và build/APM agent.
- **Jakarta EE (`javax.*` → `jakarta.*`):** đổi persistence, servlet, validation, annotation, trừ các gói JDK như `javax.sql`/`javax.crypto`. Thách thức lớn là thư viện thứ ba (Springfox → `springdoc-openapi 2.x`, Apache HttpClient 4 → 5).
- **Spring Security 6:** xoá `WebSecurityConfigurerAdapter` và `antMatchers` → chuyển sang `SecurityFilterChain`, `authorizeHttpRequests`, `requestMatchers`, `@EnableMethodSecurity`; lưu ý lưu `SecurityContext` tường minh ở custom filter và dispatch `ERROR`/`FORWARD`.
- **Hibernate 6:** đổi sequence mặc định sang `<entity>_SEQ` (`allocationSize = 50`), HQL chặt hơn, bỏ `@TypeDef`.
- **Nhóm im lặng khác:** bỏ khớp dấu `/` cuối URL (404), Sleuth → Micrometer Tracing mặc định W3C (đứt trace với B3), timestamp log ISO-8601 làm hỏng regex parser, thuộc tính đổi tên (`spring.redis.*` → `spring.data.redis.*`) bị bỏ qua im lặng, và `spring.factories` không còn nạp auto-configuration.
- **Công cụ:** dùng **OpenRewrite** (`UpgradeSpringBoot_3_0`) cho phần cơ học, **`spring-boot-properties-migrator`** bắt thuộc tính đổi tên, `/actuator/conditions` rà auto-config, và Testcontainers chạy trên schema giống production.

**Follow-up hay gặp:**
- *"Vì sao nên chuyển cấu hình bảo mật sang API mới khi còn đang ở Security 5.8 trên Boot 2.7?"* → Vì 5.8 hỗ trợ song song cả API cũ lẫn API mới của Security 6. Chuyển và deploy xong trên 2.7 giúp tách hoàn toàn lỗi phân quyền/endpoint khỏi hàng trăm thay đổi Jakarta và Hibernate khi bật sang Boot 3.
- *"Thay đổi nào sẽ KHÔNG bị trình biên dịch phát hiện nhưng dễ làm sập production nhất?"* → Sequence mặc định của Hibernate 6 gây trùng khoá chính, đổi tên property (`spring.redis.*`) bị bỏ qua im lặng nối về localhost, starter nội bộ dùng `spring.factories` biến mất không báo lỗi, trailing slash trả 404, và đứt trace W3C/B3.

**Bị trừ điểm:** trả lời "đổi version trong `pom.xml` rồi sửa hết lỗi compile là xong", hoặc tìm-và-thay mù quáng mọi `javax.` làm hỏng `javax.sql`.
:::

:::interview "Bạn lập kế hoạch và rollout nâng cấp Spring Boot 2.7 lên 3.x cho 40 service production như thế nào để tránh sự cố?"
Tôi triển khai theo lộ trình 6 bước quản trị rủi ro thay vì làm đồng loạt:

1. **Kiểm kê & chuẩn bị:** rà phiên bản, dependency thiếu Jakarta, API cũ, độ phủ integration test và ghi lại số liệu baseline (p50/p99, startup, heap, slow query).
2. **Nền tảng đi trước (Đợt 0):** nâng thư viện nội bộ lên `AutoConfiguration.imports` và phát hành song song 2 bản (2.7 & 3.x); nâng toàn bộ 40 service lên Java 17 ngay trên Boot 2.7.
3. **Service mẫu (Đợt 1):** chọn 1–2 service nội bộ ít rủi ro làm pilot, đo đạc thực tế và đóng gói thành playbook/checklist chuẩn cho các team khác.
4. **Chia đợt theo rủi ro (Đợt 2–4):** ưu tiên service tiếp xúc Internet/nhiều CVE trước, đẩy các service nhạy cảm nhất (thanh toán, đặt hàng) xuống sau cùng khi quy trình đã trơn tru.
5. **Từng service đi theo bậc & Canary:** 2.7.18 + Security 5.8 → OpenRewrite lên 3.0 → 3.x; mỗi đợt đều Canary (5% → 25% → 100%) theo dõi đủ 5xx, **404**, latency, slow query, log parser và độ liền mạch của trace.
6. **Tương thích hai chiều & Rollback:** bật dual propagation B3+W3C, DB migration expand-only, giữ sẵn artifact 2.7 rollback 1 chạm; chỉ dọn lớp chuyển tiếp ở Đợt 5 khi service cuối cùng đã ổn định.

**Follow-up hay gặp:**
- *"Bản Canary chạy Boot 3 có 0% lỗi 5xx nhưng vừa đẩy 100% thì app mobile cũ bị hỏng — bạn đã bỏ sót điều gì?"* → Rất có thể bỏ sót tiêu chí **tỉ lệ 404 theo endpoint** do Spring Framework 6 bỏ khớp dấu `/` cuối URL (`GET /categories/` trả 404 thay vì 200). Cách xử lý: rollback ngay, gắn filter chuẩn hoá tạm thời có metric đếm client cũ, và bổ sung 404 rate vào canary gate.
- *"Vì sao bắt buộc phải nâng cấp và phát hành song song thư viện nền tảng nội bộ trước các service?"* → Vì 40 service không thể chuyển lên Boot 3 trong cùng một ngày. Phát hành song song bản 2.7 và bản 3.x (đã chuyển sang `AutoConfiguration.imports` và `jakarta.*`) cho phép từng service chủ động chọn lịch nâng cấp mà không chặn nhau hay ngừng nhận bản vá nghiệp vụ.

**Bị trừ điểm:** đề xuất "nâng toàn bộ 40 service trong 1 sprint", hoặc không có chiến lược rollback và tương thích mixed fleet.
:::

## Key takeaways

- Nâng cấp Boot 3 kéo theo Java 17, Jakarta EE, Security 6, Hibernate 6 và Micrometer Tracing; luôn nâng Java 17 và Security 5.8 ngay trên Boot 2.7 trước.
- Thay đổi ồn ào (compile) dễ xử lý bằng OpenRewrite; nhóm im lặng (Hibernate 6 sequence, dấu `/` cuối URL, property đổi tên, `spring.factories`, log ISO-8601, trace W3C) mới gây sự cố production.
- Chạy `spring-boot-properties-migrator` để bắt thuộc tính đổi tên và kiểm tra cả nguồn cấu hình ngoài repo (Helm, ConfigMap, Config Server).
- Phát hành song song thư viện nền tảng nội bộ cho 2.7 và 3.x, làm 1–2 service mẫu viết playbook, rồi chia đợt rollout theo rủi ro với thanh toán làm sau cùng.
- Trong giai đoạn mixed fleet, bật dual propagation W3C+B3, giữ DB migration expand-only và giám sát Canary trên cả 404, slow query, log parse chứ không chỉ 5xx.
- Giữ artifact Boot 2.7 sẵn sàng rollback 1 chạm và chỉ dọn các lớp tương thích chuyển tiếp sau khi toàn bộ hệ thống đã ổn định trên Boot 3.
