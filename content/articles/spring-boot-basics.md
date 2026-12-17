---
id: art-spring-boot-basics
slug: spring-boot-basics
title: "Spring Boot cơ bản: starter, cấu hình, profile và file jar chạy được"
summary: "Spring Boot bổ sung gì trên Spring Framework: starter & BOM, luồng khởi động @SpringBootApplication, 7 bậc ưu tiên cấu hình, profile đa môi trường, @ConfigurationProperties, layered Docker jar và Kubernetes configtree."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 18
tags: [spring-boot, starter, application-yml, profile, configuration-properties, embedded-server]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-06, q-spring-07]
relatedArticles: [spring-ioc-di, spring-mvc-rest-basics, spring-boot-autoconfiguration, spring-boot-logging, spring-flyway-migrations, spring-file-upload-download]
---

Ai cũng tạo được một dự án Spring Boot chạy cổng 8080 trong hai phút, nhưng tới lúc đẩy lên staging và production thì những câu hỏi thực tế mới xuất hiện: vì sao sửa `application.yml` rồi mà giá trị vẫn không đổi, vì sao `@Service` không được quét, hay làm sao đóng gói file jar không làm phình Docker image và không lộ mật khẩu database trong Git? Bài này giải thích rõ Spring Boot thực sự nằm ở đâu trên Spring Framework, thứ tự ưu tiên cấu hình bên trong `Environment` và cách đóng gói chuẩn production với Spring Boot 3.x.

*(Đã quen tạo project Spring Boot cơ bản? Bạn có thể nhảy thẳng tới Mục 2.2–3 để xem 7 bậc ưu tiên cấu hình, `configtree:` đọc Kubernetes Secret, layered Docker jar Boot 3.3+ và Checklist Review PR.)*

## 1. Tổng quan: bài toán và bản chất của Spring Boot

### 1.1 Vấn đề thực tế trước khi có Spring Boot

Khi dựng order service của **ShopNow** bằng Spring Framework thuần, đội kỹ thuật va vào bốn rào cản lặp đi lặp lại ở mọi dự án mới:

- **Xung đột phiên bản thư viện:** phải tự khớp thủ công phiên bản Spring MVC, Jackson, Hibernate, driver PostgreSQL và HikariCP — mất hai ngày cấu hình nhưng vẫn nổ `NoSuchMethodError` lúc chạy.
- **Hàng trăm dòng cấu hình lặp lại:** dịch vụ nào cũng phải tự khai báo `DataSource`, `EntityManagerFactory`, `TransactionManager`, `ObjectMapper` với những mặc định giống hệt nhau.
- **Triển khai cồng kềnh:** phải cài sẵn Tomcat trên máy chủ, đóng gói file `.war` rồi chép vào server.
- **Lệch cấu hình giữa các môi trường:** URL database của dev, staging, production tách thành nhiều file riêng, từng dẫn tới sự cố production kết nối nhầm database staging.

### 1.2 Spring Boot là gì và đứng ở đâu trong hệ thống

**Spring Boot không thay thế Spring Framework** — nó là một lớp tiện ích nằm **trên** Spring Framework để ứng dụng chạy ngay với cấu hình tối thiểu mà vẫn ghi đè được mọi mặc định.

```text
  Code nghiệp vụ của bạn (Controller, Service, Repository)
                           |
  Spring Boot (Starter + Auto-config + Config ngoài + Tomcat + Actuator)
                           |
  Spring Framework (IoC/DI, MVC, AOP, Transaction, Data)
                           |
  Thư viện nền (Tomcat, Jackson, Hibernate, HikariCP, PostgreSQL driver)
```

Bốn trụ cột Spring Boot thêm lên trên Spring Framework:

- **Starter và BOM:** **starter** là gói phụ thuộc gom theo chức năng (ví dụ `spring-boot-starter-web` kéo đủ Spring MVC, Jackson, Tomcat nhúng; `spring-boot-starter-data-jpa` kéo Hibernate, HikariCP). Phiên bản toàn bộ thư viện được kiểm chứng tương thích qua **BOM** (Bill of Materials — `spring-boot-dependencies` thông qua `spring-boot-starter-parent`).
- **Auto-configuration:** tự động tạo các bean hợp lý dựa trên thư viện có trong classpath và property bạn khai báo, đồng thời tự lùi lại khi bạn khai báo bean riêng (xem sâu ở [Auto-configuration của Spring Boot](spring-boot-autoconfiguration)).
- **Cấu hình ngoài (Externalized configuration):** đọc cấu hình từ bên ngoài mã nguồn (`application.yml`, biến môi trường, Secret, tham số dòng lệnh) theo thứ tự ưu tiên rõ ràng để cùng một file jar chạy trên mọi môi trường.
- **Server nhúng, Executable JAR và Actuator:** nhúng sẵn Tomcat/Jetty/Undertow để chạy bằng `java -jar`, đi kèm **Actuator** cho health check, metric và chẩn đoán production.

## 2. Kiến trúc và cơ chế hoạt động

Mô hình tư duy quan trọng nhất khi làm việc với Spring Boot: **mặc định hợp lý + mặc định nào cũng ghi đè được**. Mỗi khi một giá trị hoặc bean hành xử khác kỳ vọng, hãy truy ngược đúng một câu hỏi: *"Giá trị này đến từ nguồn nào, và nguồn nào ưu tiên cao hơn đang ghi đè nó?"*

### 2.1 `@SpringBootApplication` và luồng khởi động qua sự kiện

`@SpringBootApplication` trên class `main` thực chất gộp ba annotation:

- `@SpringBootConfiguration`: đánh dấu class cấu hình gốc.
- `@ComponentScan`: quét **package chứa class này và toàn bộ package con** để tìm bean. Nếu bạn đặt class main ở `com.shopnow.order.app` còn `@Service` nằm ở `com.shopnow.order.service`, các service sẽ bị bỏ sót và nổ lỗi `NoSuchBeanDefinitionException`. Quy ước an toàn là luôn đặt class main ở **package gốc** (`com.shopnow.order`).
- `@EnableAutoConfiguration`: kích hoạt nạp các class auto-configuration từ `AutoConfiguration.imports`.

Sơ đồ dưới đây theo dõi trình tự khởi động từ lệnh `java -jar` qua `JarLauncher` tới lúc ứng dụng sẵn sàng nhận traffic:

```flow
title: Luồng khởi động một ứng dụng Spring Boot từ executable jar
actors: JVM / JarLauncher, SpringApplication, Environment, ApplicationContext
JVM / JarLauncher -> SpringApplication: đọc Start-Class và gọi main() | JarLauncher tạo class loader đọc nested jar trong BOOT-INF/lib.
SpringApplication -> SpringApplication: phát ApplicationStartingEvent | Chưa có Environment, chưa có bean nào.
SpringApplication -> Environment: nạp property sources và active profiles | Áp dụng thứ tự ưu tiên cấu hình.
Environment --> SpringApplication: phát ApplicationEnvironmentPreparedEvent
SpringApplication -> ApplicationContext: tạo context, quét bean + auto-config | Bean của bạn xét trước, auto-config lùi lại nếu đã có.
ApplicationContext -> ApplicationContext: refresh(): tạo singleton, dựng Tomcat | Nếu lỗi, FailureAnalyzer in khối APPLICATION FAILED TO START.
ApplicationContext --> SpringApplication: phát ApplicationStartedEvent -> chạy Runner
SpringApplication --> JVM / JarLauncher: phát ApplicationReadyEvent (cổng 8080 sẵn sàng)
note SpringApplication: 2 sự kiện đầu chạy trước khi có bean nên phải đăng ký bằng SpringApplication.addListeners()
```

Mỗi giai đoạn phát một sự kiện vòng đời: `ApplicationStartingEvent` → `ApplicationEnvironmentPreparedEvent` → `ApplicationContextInitializedEvent` / `ApplicationPreparedEvent` → `ContextRefreshedEvent` → `ApplicationStartedEvent` (trước `ApplicationRunner` / `CommandLineRunner`) → `ApplicationReadyEvent` (hoặc `ApplicationFailedEvent` nếu vỡ startup). Khi khởi động lỗi, **FailureAnalyzer** in khối `APPLICATION FAILED TO START` gồm `Description` và `Action` — hãy luôn đọc khối này trước khi cuộn stack trace.

### 2.2 Thứ tự ưu tiên cấu hình và `configtree:` cho Kubernetes

Spring Boot lưu mọi nguồn cấu hình (**PropertySource**) trong `Environment`. Khi trùng khoá, nguồn có ưu tiên **cao hơn** thắng nguồn thấp hơn. Bảy bậc hay gặp nhất, xếp từ thấp tới cao:

1. Giá trị mặc định trong code (`@Value("${payment.timeout:2s}")`).
2. `application.yml` nằm **trong** jar.
3. `application-{profile}.yml` nằm **trong** jar.
4. `application.yml` và `application-{profile}.yml` nằm **ngoài** jar (thư mục hiện tại hoặc `config/`).
5. **Biến môi trường** hệ điều hành (hỗ trợ **relaxed binding**: `SPRING_DATASOURCE_URL` khớp `spring.datasource.url`).
6. Java system property (`-Dserver.port=9090`).
7. **Tham số dòng lệnh** (`--server.port=9090`) — cao nhất trong nhóm thường dùng.

Sơ đồ dưới minh hoạ quá trình `Environment` giải quyết một khoá `server.port` xuất hiện đồng thời ở ba nguồn:

```flow
title: Cách Spring Boot chọn giá trị cấu hình theo thứ tự ưu tiên
actors: Bean / @ConfigProps, Environment, CLI & Env Vars, application.yml (JAR)
Bean / @ConfigProps -> Environment: lấy giá trị "server.port"
Environment -> CLI & Env Vars: kiểm tra --server.port (CLI) và SERVER_PORT (Env) | Ưu tiên cao nhất.
CLI & Env Vars --> Environment: tìm thấy "--server.port=9090" | Dừng tìm kiếm, không rơi xuống file YAML.
Environment --> Bean / @ConfigProps: trả về 9090 (thắng 8080 trong application.yml)
note Environment: Kiểm tra nguồn nào đang thắng trên staging bằng GET /actuator/env/<key>
```

Ngoài 7 nguồn trên, khi chạy container bạn còn hay dùng:

- **`spring.config.import` và `configtree:`:** cú pháp `optional:configtree:/etc/secrets/db/` đọc mỗi file trong thư mục thành một property (tên file = tên khoá, nội dung = giá trị). Cách này khớp tự nhiên với Kubernetes Secret mount dạng volume và an toàn hơn biến môi trường (vốn dễ lộ qua `kubectl describe` hay tiến trình con).
- **`SPRING_APPLICATION_JSON`:** nhét cả khối JSON cấu hình vào một biến môi trường duy nhất khi hạ tầng giới hạn số lượng env var.
- **Giá trị ngẫu nhiên:** `${random.uuid}`, `${random.int(1000)}` tiện cho test hoặc sinh instance ID.

### 2.3 Profile và các quy tắc vận hành theo môi trường

**Profile** gom một tập cấu hình và bean theo môi trường (`dev`, `staging`, `prod`), bật từ bên ngoài bằng `SPRING_PROFILES_ACTIVE=prod`:

- Boot nạp thêm `application-prod.yml` (hoặc tài liệu YAML có `spring.config.activate.on-profile: prod` từ **Spring Boot 2.4+**) để ghi đè `application.yml`.
- Chỉ tạo các bean có `@Profile("prod")` khớp, bỏ qua `@Profile("dev")`. Hỗ trợ biểu thức như `@Profile("!prod")` hoặc `@Profile("prod & eu")`.
- **Nhiều profile cùng bật** (`prod,eu`): profile đứng **sau** thắng khi trùng khoá. Có thể gom nhóm bằng `spring.profiles.group.prod=prod-db,prod-mq`.
- **Không bật profile nào:** dùng profile tên `default` (đổi qua `spring.profiles.default`).
- **Cấm kích hoạt profile từ bên trong file theo profile:** từ Spring Boot 2.4+, đặt `spring.profiles.active` trong `application-prod.yml` bị từ chối để tránh chuỗi kích hoạt khó đoán.

Chỉ dùng profile cho **khác biệt hạ tầng** (URL, timeout, loại integration); đừng dùng `@Profile("flash-sale-11-11")` cho tính năng nghiệp vụ vì muốn đổi lại phải deploy.

### 2.4 Cấu trúc Executable JAR và thay đổi từ Boot 3.2+

`spring-boot-maven-plugin` đóng gói ứng dụng thành một **fat/executable jar** tự chạy được:

```text
order-service.jar
 |-- META-INF/MANIFEST.MF   Main-Class: ...loader.launch.JarLauncher
 |                          Start-Class: com.shopnow.order.OrderApp
 |-- org/springframework/boot/loader/...   (launcher của Boot)
 +-- BOOT-INF/
     |-- classes/           (code và application.yml của bạn)
     |-- lib/               (các jar thư viện giữ nguyên dạng jar)
     |-- classpath.idx      (thứ tự classpath)
     +-- layers.idx         (chia lớp tối ưu Docker cache)
```

Từ **Spring Boot 3.2**, `JarLauncher` chuyển từ package `org.springframework.boot.loader` sang **`org.springframework.boot.loader.launch`**. Các Dockerfile gọi thẳng tên class cũ cần cập nhật khi nâng cấp.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Khai báo starter với BOM trong `pom.xml`

Không cần ghi phiên bản lẻ cho từng thư viện; nâng toàn bộ stack chỉ bằng việc đổi đúng một dòng `version` ở `spring-boot-starter-parent`:

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.4.0</version>
</parent>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>
    </dependency>
    <dependency>
        <groupId>org.postgresql</groupId>
        <artifactId>postgresql</artifactId>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

### 3.2 Cấu hình đa môi trường và `@ConfigurationProperties` có kiểm thử

Đặt giá trị chung, không nhạy cảm trong `application.yml` (dùng multi-document YAML với `---`), còn thông tin kết nối và bí mật lấy từ môi trường qua `${VAR:default}`:

```yaml
spring:
  application:
    name: order-service
  datasource:
    url: ${DB_URL:jdbc:postgresql://localhost:5432/shopnow}
    username: ${DB_USER:shopnow}
    password: ${DB_PASSWORD:}
server:
  port: 8080
payment:
  base-url: https://sandbox.payment.example
  connect-timeout: 2s
---
spring:
  config:
    activate:
      on-profile: prod
payment:
  base-url: https://api.payment.example
  connect-timeout: 1s
```

Ánh xạ nhóm `payment.*` vào Java 21 `record` kèm `@Validated` để fail-fast lúc khởi động thay vì rải `@Value`:

```java
@ConfigurationProperties(prefix = "payment")
@Validated
public record PaymentProperties(
        @NotBlank String baseUrl,
        @NotNull Duration connectTimeout
) {}

@SpringBootApplication
@ConfigurationPropertiesScan
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
```

Kiểm chứng nhanh binding + validation bằng `ApplicationContextRunner` (không cần khởi động Tomcat hay DB):

```java
class PaymentPropertiesTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestConfig.class);

    @EnableConfigurationProperties(PaymentProperties.class)
    static class TestConfig {}

    @Test
    void bindsDurationAndFailsWhenBaseUrlBlank() {
        runner.withPropertyValues("payment.base-url=https://api.example", "payment.connect-timeout=1s")
                .run(ctx -> assertThat(ctx.getBean(PaymentProperties.class).connectTimeout())
                        .isEqualTo(Duration.ofSeconds(1)));

        runner.withPropertyValues("payment.base-url=", "payment.connect-timeout=1s")
                .run(ctx -> assertThat(ctx).hasFailed());
    }
}
```

### 3.3 Đóng gói Layered Docker Image và đọc Secret bằng `configtree:`

Build jar và chạy thử ghi đè cấu hình bằng tham số dòng lệnh:

```bash
./mvnw clean package
java -jar target/order-service.jar --spring.profiles.active=prod --server.port=9090
```

Nếu chép nguyên file jar 80 MB vào một layer Docker duy nhất, mỗi lần sửa 1 dòng code lại phải đẩy cả 80 MB. Với **Spring Boot 3.3+**, tách lớp bằng `-Djarmode=tools` để tận dụng Docker cache (đặt lớp ít đổi lên trước, code ứng dụng ở cuối cùng, và chạy dưới user non-root):

```dockerfile
FROM eclipse-temurin:21-jre AS extract
WORKDIR /build
COPY target/order-service.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre
RUN useradd --system --no-create-home shopnow
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./
COPY --from=extract /build/extracted/spring-boot-loader/ ./
COPY --from=extract /build/extracted/snapshot-dependencies/ ./
COPY --from=extract /build/extracted/application/ ./
USER shopnow
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

Bạn cũng có thể chạy `./mvnw spring-boot:build-image` (Cloud Native Buildpacks) để tự sinh image chia lớp, non-root và tự tính cấu hình bộ nhớ JVM mà không cần duy trì Dockerfile. Kiểm chứng bằng `docker history`: sửa 1 dòng code và build lại, chỉ layer cuối thay đổi kích thước.

Trên Kubernetes, mount Secret vào `/etc/secrets/db` rồi thêm một dòng import:

```yaml
spring:
  config:
    import: optional:configtree:/etc/secrets/db/
```

Tiền tố `optional:` đảm bảo máy dev cục bộ không có thư mục này vẫn khởi động bình thường. Kiểm chứng trên staging qua cổng quản trị nội bộ `GET /actuator/env/spring.datasource.password` — nguồn hiển thị là `Config tree '/etc/secrets/db/'` và giá trị bị che thành `******`.

## 4. Bẫy thường gặp và sự cố

### 4.1 Giá trị cấu hình "không ăn" sau khi sửa `application.yml`

- **Triệu chứng:** Bạn sửa `payment.connect-timeout` trong `application.yml`, build lại jar nhưng service vẫn dùng giá trị cũ.
- **Nguyên nhân:** Một nguồn có độ ưu tiên cao hơn (biến môi trường trong Kubernetes Deployment, file `application.yml` đặt ngoài jar, hoặc tham số `--...`) đang ghi đè.
- **Cách phát hiện:** Gọi `/actuator/env/<khoá>` trên cổng quản trị để xem danh sách mọi PropertySource chứa khoá đó và nguồn nào đang thắng.
- **Cách sửa:** Chỉnh ở đúng nguồn đang có ưu tiên cao nhất, và quy ước rõ: chỉ đặt một khoá ở một tầng cấu hình duy nhất.

### 4.2 Bean không được quét dù có `@Service`

- **Triệu chứng:** Startup báo `NoSuchBeanDefinitionException` cho một `@Service` vừa tạo.
- **Nguyên nhân:** Class `@SpringBootApplication` đặt ở package con (ví dụ `com.shopnow.order.app`), còn `@Service` nằm ở package ngang hàng (`com.shopnow.order.service`) nên `@ComponentScan` mặc định không quét tới.
- **Cách phát hiện:** Đối chiếu package khai báo ở đầu file class main và file bị thiếu bean.
- **Cách sửa:** Đưa class main lên package gốc (`com.shopnow.order`) thay vì cấu hình `scanBasePackages` chắp vá.

### 4.3 Lộ mật khẩu trong `application.yml` hoặc bật nhầm profile `dev` trên production

- **Triệu chứng:** Secret scanning báo mật khẩu DB nằm trong lịch sử Git; hoặc production bất ngờ chạy với DB H2 / log mức `DEBUG`.
- **Nguyên nhân:** Ghi thẳng mật khẩu vào file cấu hình hoặc đặt cứng `spring.profiles.active: dev` trong `application.yml` đóng gói vào jar.
- **Cách phát hiện:** Chạy secret scanner trong CI (Gitleaks / TruffleHog); kiểm tra `application.yml` xem có dòng `spring.profiles.active` hay không.
- **Cách sửa:** Không bao giờ đặt `spring.profiles.active` cố định trong jar (để hạ tầng triển khai đặt `SPRING_PROFILES_ACTIVE`); mọi bí mật đọc qua `configtree:` hoặc env var từ Secret Manager. Nếu mật khẩu đã lọt vào Git, **xoay (rotate) mật khẩu ngay lập tức** vì sửa commit không xoá bản clone cũ.

:::pitfall Production vô tình chạy bằng profile `dev`
Nếu `application.yml` trong jar ghi `spring.profiles.active: dev`, chỉ cần một lần cấu hình Helm chart quên truyền biến `SPRING_PROFILES_ACTIVE=prod`, toàn bộ cluster production sẽ khởi động với cấu hình dev (tắt bảo mật, bật log DEBUG, hoặc trỏ sai database). Tuyệt đối không hardcode profile active trong jar.
:::

### 4.4 Vỡ Dockerfile khi nâng cấp lên Spring Boot 3.2+

- **Triệu chứng:** Build jar thành công nhưng container crash ngay lúc start với `ClassNotFoundException: org.springframework.boot.loader.JarLauncher`.
- **Nguyên nhân:** Từ Spring Boot 3.2, package của `JarLauncher` đổi sang `org.springframework.boot.loader.launch.JarLauncher`.
- **Cách phát hiện:** Kiểm tra dòng `ENTRYPOINT` trong Dockerfile hoặc script chạy container.
- **Cách sửa:** Cập nhật `ENTRYPOINT` sang `org.springframework.boot.loader.launch.JarLauncher` hoặc dùng `java -Djarmode=tools -jar app.jar extract` (Boot 3.3+) và chạy trực tiếp `java -jar app.jar` trong thư mục giải nén.

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh Spring Boot với các lựa chọn dựng Java backend khác:**

| Lựa chọn | Ưu điểm | Nhược điểm | Phù hợp khi |
|---|---|---|---|
| **Spring Framework thuần** | Kiểm soát thủ công mọi bean và dependency | Boilerplate nhiều, tự khớp phiên bản thư viện | Hệ thống legacy đặc thù không lên Boot được |
| **Spring Boot** | Hệ sinh thái lớn nhất, cấu hình tối thiểu, chuẩn hoá production | Cold-start chậm và tốn RAM hơn framework nhẹ; cần hiểu auto-config | **Mặc định** cho phần lớn microservice & monolith Java |
| **Quarkus / Micronaut** | Khởi động cực nhanh, RAM thấp, tối ưu native image | Hệ sinh thái và đội ngũ quen thuộc hẹp hơn Spring | Serverless / scale-to-zero cực gắt về cold-start |
| **Javalin / JDK HTTP Server** | Siêu nhẹ, gần như không có lớp trừu tượng | Tự dựng DI, transaction, observability, bảo mật | Công cụ nhỏ vài endpoint không cần DB/transaction |

**Chọn cách đọc cấu hình:**

| Cách đọc | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| **`@ConfigurationProperties`** | Gom nhóm theo prefix, có kiểu rõ, validate được bằng `@Validated`, gợi ý IDE | Cần tạo thêm 1 `record` | **Mặc định** cho mọi nhóm cấu hình |
| **`@Value("${...}")`** | Nhanh gọn 1 dòng | Rải rác, relaxed binding hạn chế, không validate nhóm | Chỉ 1–2 cờ đơn lẻ |
| **`Environment.getProperty()`** | Tra cứu động theo key sinh lúc runtime | Kiểu yếu, khó tìm nơi sử dụng | Trường hợp đặc biệt trong thư viện/BFPP |

**Khi nào KHÔNG cần dùng Spring Boot:**

- **Hàm serverless (AWS Lambda) yêu cầu cold-start vài chục mili giây** mà bạn không muốn gánh chi phí build GraalVM native image của Spring Boot.
- **Tool dòng lệnh hoặc proxy nhỏ vài trăm dòng code** không cần JPA, transaction hay Spring Security.

```text
Cần serverless cold-start < 100ms (không dùng native Boot)? -> Quarkus / Micronaut
Service CRUD / microservice doanh nghiệp chuẩn?            -> Spring Boot 3.x
Đọc cấu hình trong Boot:
  ├─ Cả nhóm thuộc tính (payment.*, kafka.*)?              -> @ConfigurationProperties + @Validated
  └─ Chỉ 1–2 giá trị lẻ?                                   -> @Value
Nơi đặt giá trị:
  ├─ Mặc định chung, không nhạy cảm                        -> application.yml trong jar
  ├─ Khác theo môi trường, không nhạy cảm                  -> application-{profile}.yml / Env Var
  └─ Mật khẩu, API key, private key                        -> K8s Secret (configtree:) / Vault
```

## 6. Checklist áp dụng và Review PR

- **Class `@SpringBootApplication` có nằm ở package gốc của service không?** Tránh đặt trong sub-package làm sót `@ComponentScan`.
- **Có dòng `spring.profiles.active` nào bị hardcode trong `application.yml` hay file profile không?** Phải xoá và để hạ tầng truyền qua `SPRING_PROFILES_ACTIVE`.
- **Có mật khẩu, token, JDBC password nào viết trần trong `application*.yml` không?** Bắt buộc chuyển sang `${...}` hoặc `configtree:` từ Kubernetes Secret.
- **Cấu hình tích hợp mới đã dùng `@ConfigurationProperties` (Java `record`) + `@Validated` thay cho `@Value` rải rác chưa?**
- **Dockerfile đã tách layer theo đúng thứ tự (dependencies trước, application sau), chạy user non-root và dùng đúng package `JarLauncher` Boot 3.2+ chưa?**

## 7. Góc phỏng vấn

:::interview "Spring Boot khác Spring Framework thế nào? Starter và `@SpringBootApplication` là gì?"
Spring Boot nằm **trên** Spring Framework, không thay thế nó. Boot dùng toàn bộ nhân IoC, MVC, Transaction của Spring và bổ sung năm điểm cốt lõi:

1. **Starter + BOM (`spring-boot-dependencies`):** gom phụ thuộc theo chức năng với phiên bản đã kiểm chứng tương thích, giúp tránh xung đột `NoSuchMethodError`.
2. **Auto-configuration:** các `@Configuration` có điều kiện (`@ConditionalOnClass`, `@ConditionalOnMissingBean`, `@ConditionalOnProperty`) nạp từ `AutoConfiguration.imports`, tự tạo bean mặc định và tự lùi lại khi bạn khai báo bean riêng.
3. **Externalized configuration:** đọc cấu hình ngoài theo thứ tự ưu tiên rõ ràng.
4. **Embedded server + executable jar:** chạy bằng `java -jar` không cần cài Tomcat/WAR ngoài.
5. **Actuator:** sẵn sàng health check, metric và endpoint chẩn đoán cho production.

**`@SpringBootApplication`** gộp ba annotation: `@SpringBootConfiguration`, `@ComponentScan` (quét package của class main và các package con) và `@EnableAutoConfiguration`.

**Follow-up hay gặp:**
- *"Vì sao phải đặt class main ở package gốc?"* → Vì `@ComponentScan` mặc định chỉ quét từ package chứa class `@SpringBootApplication` trở xuống; đặt trong sub-package như `.app` sẽ bỏ sót các bean ở `.service` hay `.repository`.
- *"Auto-configuration lùi lại khi nào?"* → Khi bạn tự khai báo bean cùng kiểu (kích hoạt `@ConditionalOnMissingBean`), hoặc tắt rõ ràng qua property / `spring.autoconfigure.exclude`.

**Bị trừ điểm:** nói Spring Boot là một framework khác thay thế Spring Framework, hoặc nghĩ auto-configuration là "phép màu" không thể ghi đè.
:::

:::interview "Profile là gì? Thứ tự ưu tiên giữa `application.yml`, biến môi trường và tham số dòng lệnh ra sao?"
- **Profile** là cơ chế kích hoạt nhóm cấu hình và bean theo môi trường (`dev`, `prod`) thông qua `SPRING_PROFILES_ACTIVE`: Boot nạp thêm `application-{profile}.yml` (hoặc tài liệu có `spring.config.activate.on-profile` từ Boot 2.4+) và chỉ khởi tạo các bean khớp `@Profile`.
- **Thứ tự ưu tiên (thấp → cao, nguồn cao ghi đè nguồn thấp):** mặc định trong `@Value` → `application.yml` trong jar → `application-{profile}.yml` trong jar → file `application*.yml` ngoài jar → **biến môi trường** (relaxed binding: `SPRING_DATASOURCE_URL`) → JVM system property (`-Dserver.port=9090`) → **tham số dòng lệnh** (`--server.port=9090`).
- **Thực hành production:** mặc định an toàn đặt trong jar, không hardcode profile active trong jar, cấu hình môi trường và bí mật truyền từ ngoài qua biến môi trường hoặc `configtree:` (Kubernetes Secret).

**Follow-up hay gặp:**
- *"Bí mật như mật khẩu DB nên đặt ở đâu, và vì sao `configtree:` thường an toàn hơn biến môi trường?"* → Đặt trong Kubernetes Secret hoặc Secret Manager (Vault/AWS Secrets Manager), không bao giờ commit vào Git. Mount Secret thành volume rồi đọc qua `spring.config.import=optional:configtree:/etc/secrets/` tránh rủi ro lộ mật khẩu qua `kubectl describe` hay môi trường của tiến trình con.
- *"`@ConfigurationProperties` hơn `@Value` ở điểm nào, và khi giá trị sửa trong YAML không ăn thì debug thế nào?"* → `@ConfigurationProperties` gom theo nhóm, hỗ trợ Java `record` bất biến, relaxed binding đầy đủ và validate fail-fast lúc startup với `@Validated`. Khi giá trị không ăn, kiểm tra `/actuator/env/<key>` (trên cổng quản trị) để thấy chính xác PropertySource nào đang thắng.

**Bị trừ điểm:** đặt mật khẩu production trong `application-prod.yml` trong Git, hoặc không giải thích được vì sao sửa `application.yml` mà giá trị vẫn bị biến môi trường ghi đè.
:::

## Key takeaways

- Spring Boot xây trên Spring Framework với starter + BOM, auto-configuration, cấu hình ngoài, server nhúng, executable jar và Actuator.
- `@SpringBootApplication` gộp `@SpringBootConfiguration`, `@ComponentScan` và `@EnableAutoConfiguration`; luôn đặt class main ở package gốc.
- Thứ tự ưu tiên cấu hình từ thấp tới cao: `application.yml` trong jar → file profile → file ngoài jar → biến môi trường → `-D` → tham số dòng lệnh.
- Dùng `@ConfigurationProperties` dạng `record` có `@Validated` thay `@Value` rải rác; đọc bí mật qua `configtree:` / Secret, không commit vào Git.
- Không hardcode `spring.profiles.active` trong jar; trên Docker hãy tách layer jar (Boot 3.3+) và chạy user non-root để tối ưu build và bảo mật.
