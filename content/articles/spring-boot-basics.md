---
id: art-spring-boot-basics
slug: spring-boot-basics
title: "Spring Boot cơ bản: starter, cấu hình, profile và file jar chạy được"
summary: "Spring Boot thêm gì so với Spring Framework, starter và auto-configuration ở mức khái niệm, application.yml và thứ tự ưu tiên cấu hình, profile cho từng môi trường, server nhúng và file jar chạy được."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 23
tags: [spring-boot, starter, application-yml, profile, configuration-properties, embedded-server]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-06, q-spring-07]
relatedArticles: [spring-ioc-di, spring-mvc-rest-basics, spring-boot-autoconfiguration, spring-boot-logging, spring-flyway-migrations, spring-file-upload-download]
---

Spring Framework cho bạn IoC, MVC, transaction. Nhưng trước khi có Spring Boot, dựng một project mới có thể mất cả ngày: chọn phiên bản thư viện, viết cấu hình XML, cài server.

Spring Boot rút việc đó còn vài bước: thêm starter, viết `application.yml`, chạy `java -jar`. Hiểu Boot làm gì bên dưới giúp bạn cấu hình đúng cho từng môi trường, và không bị bất ngờ khi một giá trị cấu hình "không ăn".

## 1. Tổng quan: Spring Boot là gì và tại sao cần

Mục này trả lời hai câu hỏi: Spring Boot giải quyết vấn đề gì của Spring Framework, và nó gồm những thành phần chính nào.

### 1.1 Vấn đề cần giải quyết

Khi dựng order service của **ShopNow** bằng Spring Framework thuần, đội gặp bốn vấn đề:

- **Phiên bản thư viện không khớp nhau.** Spring MVC, Jackson, Hibernate, driver PostgreSQL, HikariCP phải chọn phiên bản sao cho tương thích. Đội mất hai ngày cho việc này mà vẫn gặp lỗi `NoSuchMethodError` khi chạy.
- **Cấu hình lặp đi lặp lại.** Hàng trăm dòng để tạo `DataSource`, `EntityManagerFactory`, `TransactionManager`, `ObjectMapper`, dù phần lớn là giá trị "ai cũng dùng".
- **Triển khai cồng kềnh.** Phải cài Tomcat lên server, đóng gói file `.war`, rồi deploy vào Tomcat.
- **Cấu hình môi trường dễ nhầm.** URL database của test, staging, production nằm trong ba file khác nhau. Thỉnh thoảng production **kết nối nhầm database staging**.

### 1.2 Spring Boot là gì

**Spring Boot** là một lớp nằm trên Spring Framework, giúp tạo ứng dụng Spring **chạy được ngay với cấu hình tối thiểu**.

Boot không thay thế Spring Framework. Nó dùng chính các thành phần của Spring, và thêm vào bốn thứ:

- **Starter:** gói phụ thuộc theo chức năng, phiên bản đã được kiểm tra là tương thích với nhau. Ví dụ, thêm `spring-boot-starter-web` là có đủ Spring MVC, Jackson và Tomcat nhúng.
- **Auto-configuration:** Boot tự tạo các bean "hợp lý" dựa trên thư viện có trong classpath và cấu hình của bạn. Ví dụ, classpath có driver PostgreSQL và bạn khai báo `spring.datasource.url`, thì Boot tự tạo bean `DataSource`. Bài Auto-configuration ở nấc sau đi sâu vào cơ chế này.
- **Cấu hình ngoài** (externalized configuration): cấu hình được đọc từ bên ngoài code, như `application.yml`, biến môi trường, tham số dòng lệnh, theo một thứ tự ưu tiên rõ ràng.
- **Server nhúng và jar chạy được:** Tomcat nằm ngay trong ứng dụng. Bạn chạy bằng `java -jar`, không cần cài server riêng.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới chuyện có nhà ở.

- Spring Framework giống mua đất và vật liệu: bạn tự thiết kế, tự đi điện nước.
- Spring Boot giống căn hộ đã hoàn thiện cơ bản: điện nước đi sẵn theo tiêu chuẩn, bạn chỉ chọn màu sơn và nội thất. Muốn đổi đường ống vẫn được, nhưng không bắt buộc.

Phép so sánh này thiếu một điểm: "tiêu chuẩn" của Boot không cố định. Nó thay đổi theo những gì bạn mang vào, tức là các thư viện có trong classpath.

```text
 Ứng dụng của bạn (Controller, Service, Repository)
              |
 Spring Boot: starter + auto-configuration + cấu hình ngoài + server nhúng
              |
 Spring Framework: IoC, MVC, Transaction, Data
              |
 Thư viện: Tomcat, Jackson, Hibernate, HikariCP, driver PostgreSQL
```

### 1.3 Dùng để làm gì

- **Dựng service mới trong vài phút** với Spring Initializr.
- **Quản lý phiên bản thư viện** qua BOM của Boot, thay vì tự chọn từng phiên bản.
- **Cấu hình theo môi trường** (dev, staging, prod) mà không phải build lại.
- **Đóng gói thành một file jar** chạy được trong Docker, Kubernetes.
- **Có sẵn tính năng production** như health check và metric qua Actuator.

### 1.4 Vì sao chọn Spring Boot (và khi nào cân nhắc khác)

| Cách dựng service Java | Ưu điểm | Nhược điểm |
|---|---|---|
| Spring Framework thuần | Kiểm soát tối đa | Nhiều cấu hình, tự quản lý phiên bản |
| **Spring Boot** | Cấu hình tối thiểu, hệ sinh thái lớn, nhiều tài liệu | Khởi động chậm hơn và tốn bộ nhớ hơn framework nhẹ; "phép màu" auto-config cần thời gian học |
| Quarkus, Micronaut | Khởi động nhanh, ít bộ nhớ, thân thiện với native image | Hệ sinh thái nhỏ hơn |
| Không framework (Javalin, JDK HTTP server) | Rất nhẹ | Tự làm mọi thứ: DI, transaction, cấu hình |

**Khi nào cân nhắc lựa chọn khác:**

- Hàm serverless cần khởi động trong vài chục mili giây.
- Công cụ rất nhỏ, chỉ có vài endpoint, không cần database hay transaction.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di).

- **Mục 2:** thuật ngữ (starter, BOM, profile, property source...).
- **Mục 3:** `@SpringBootApplication` làm gì; ứng dụng khởi động ra sao; Boot chọn giá trị cấu hình theo thứ tự nào; bên trong file jar có gì.
- **Mục 4:** dựng order service, cấu hình theo môi trường, dùng `@ConfigurationProperties`, đóng gói Docker.
- **Mục 5–6:** các lỗi cấu hình hay gặp; chọn cách đọc cấu hình.
- **Mục 7:** cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được Boot thêm gì vào Spring, cấu hình được ứng dụng cho nhiều môi trường, và biết vì sao một giá trị cấu hình bị ghi đè.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Starter** | Gói phụ thuộc theo chức năng | `spring-boot-starter-web`, `spring-boot-starter-data-jpa` |
| **BOM** | Bill of Materials: danh sách phiên bản thư viện đã kiểm tra là tương thích | `spring-boot-dependencies` |
| **Auto-configuration** | Class cấu hình mà Boot tự áp dụng khi đủ điều kiện | Tạo `DataSource` khi có driver và URL |
| **Property** | Một khoá cấu hình và giá trị của nó | `server.port=8080` |
| **Property source** | Một nguồn chứa cấu hình | `application.yml`, biến môi trường |
| **Profile** | Tên một nhóm cấu hình dành cho một môi trường | `dev`, `staging`, `prod` |
| **`@ConfigurationProperties`** | Gắn một nhóm property vào một object có kiểu | `PaymentProperties` |
| **Relaxed binding** | Boot hiểu nhiều cách viết khác nhau của cùng một khoá | `spring.datasource.url` = biến môi trường `SPRING_DATASOURCE_URL` |
| **Executable jar** | Jar chứa cả code ứng dụng, thư viện và server | `order-service.jar` |

**Mô hình tư duy:** Spring Boot = **mặc định hợp lý** + **mặc định nào cũng ghi đè được**.

Vì vậy, khi một hành vi không như ý, hãy hỏi: "giá trị (hoặc bean) này đến từ đâu, và ai đang ghi đè ai?". Phần lớn sự cố cấu hình được giải quyết từ câu hỏi đó.

## 3. Cơ chế hoạt động

Mục này đi theo quá trình order service khởi động, cách Boot quyết định giá trị cấu hình, và cấu trúc của file jar.

### 3.1 `@SpringBootApplication` và quá trình khởi động

Mọi ứng dụng Boot đều có một class chính như sau:

```text
@SpringBootApplication
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
```

`@SpringBootApplication` thực chất gộp ba annotation:

- `@SpringBootConfiguration`: đánh dấu class này là một class cấu hình.
- `@ComponentScan`: quét **package của class này và các package con** để tìm bean.
- `@EnableAutoConfiguration`: bật auto-configuration.

Khi gọi `SpringApplication.run`, Boot làm năm bước:

1. **Xác định loại ứng dụng** dựa vào classpath: web servlet, web reactive, hay không phải web.
2. **Chuẩn bị `Environment`.** Boot nạp mọi nguồn cấu hình theo thứ tự ưu tiên (mục 3.2) và xác định profile nào đang bật.
3. **Tạo `ApplicationContext`.** Boot quét các bean của bạn, rồi áp dụng auto-configuration cho những gì bạn **chưa** tự khai báo.
4. **Tạo các bean và khởi động server nhúng** (Tomcat, cổng mặc định 8080).
5. **Phát sự kiện `ApplicationReadyEvent`**: ứng dụng sẵn sàng nhận request.

#### Các sự kiện trong lúc khởi động

Mỗi bước ở trên phát ra một **sự kiện** mà code của bạn có thể lắng nghe. Thứ tự như sau:

| Sự kiện | Xảy ra lúc | Lúc đó đã có gì |
|---|---|---|
| `ApplicationStartingEvent` | Ngay đầu `run` | Chưa có cấu hình, chưa có bean |
| `ApplicationEnvironmentPreparedEvent` | Environment đã nạp xong | Có cấu hình và profile, chưa có context |
| `ApplicationContextInitializedEvent`, `ApplicationPreparedEvent` | Context đã tạo, chưa refresh | Có bean definition, chưa có bean |
| `ContextRefreshedEvent` | Mọi singleton đã tạo, server đã chạy | Đủ bean |
| `ApplicationStartedEvent` | Ngay sau đó | Đủ bean; các `ApplicationRunner`/`CommandLineRunner` chạy **sau** sự kiện này |
| `ApplicationReadyEvent` | Các runner đã chạy xong | Sẵn sàng phục vụ |
| `ApplicationFailedEvent` | Khởi động thất bại | Tuỳ thời điểm xảy ra lỗi |

Hai sự kiện đầu tiên xảy ra **trước** khi có bean nào. Vì vậy, listener cho chúng không thể là một `@Component`. Bạn phải đăng ký nó qua `SpringApplication.addListeners(...)` hoặc qua file `META-INF/spring.factories`.

#### Khi khởi động thất bại

Boot dùng các **FailureAnalyzer** để dịch exception thành thông báo dễ hiểu. Bạn sẽ thấy khối `APPLICATION FAILED TO START` với hai phần:

- **Description:** chuyện gì đã xảy ra, ví dụ "Port 8080 was already in use".
- **Action:** bạn nên làm gì.

Hãy đọc khối này trước, rồi mới đọc stack trace dài phía dưới.

#### Lỗi phổ biến: class chính đặt sai package

Giả sử class chính nằm ở `com.shopnow.order.app`, còn các service nằm ở `com.shopnow.order.service`.

`@ComponentScan` chỉ quét `com.shopnow.order.app` và các package **con** của nó. Package `com.shopnow.order.service` không phải con của `app`, nên không service nào được tìm thấy. Kết quả là lỗi "No qualifying bean".

Quy ước an toàn: đặt class chính ở package gốc, ví dụ `com.shopnow.order`.

### 3.2 Thứ tự ưu tiên cấu hình

Cùng một khoá có thể được đặt ở nhiều nơi. Khi đó, nguồn **ưu tiên cao hơn sẽ ghi đè** nguồn thấp hơn. Các nguồn hay dùng, xếp từ thấp tới cao:

1. Giá trị mặc định trong code, ví dụ `@Value("${payment.timeout:2s}")`.
2. `application.yml` bên trong jar.
3. `application-{profile}.yml` bên trong jar, ví dụ `application-prod.yml` khi profile `prod` bật.
4. `application.yml` và `application-{profile}.yml` **bên ngoài** jar (cùng thư mục chạy, hoặc thư mục `config/`).
5. **Biến môi trường** của hệ điều hành, ví dụ `SPRING_DATASOURCE_URL`.
6. System property của JVM, ví dụ `-Dserver.port=9090`.
7. **Tham số dòng lệnh**, ví dụ `--server.port=9090`.

```text
 thấp  application.yml (trong jar)
   |   application-prod.yml (trong jar)
   |   application.yml / application-prod.yml (ngoài jar)
   |   biến môi trường
   |   -D system property
 cao   --tham-so dòng lệnh            <- thắng
```

**Nguyên tắc thực tế** khi chia cấu hình:

- Giá trị **chung và an toàn** nằm trong `application.yml` của jar.
- Giá trị **theo môi trường và bí mật** (URL database, mật khẩu) đến từ biến môi trường hoặc file do Kubernetes, secret manager cung cấp.

Nhờ vậy, cùng một file jar chạy được ở mọi môi trường.

#### Các nguồn cấu hình hay dùng trong container

Ngoài các nguồn trên, có ba cách nữa thường gặp khi chạy trong container.

**`spring.config.import`** cho phép nạp thêm cấu hình từ nơi khác: một file khác (`optional:file:/etc/shopnow/extra.yml`), Config Server, hoặc **config tree**.

Config tree (`optional:configtree:/etc/secrets/`) đọc một thư mục theo quy ước: **mỗi file là một khoá**, tên file là tên khoá, nội dung file là giá trị. Đây đúng là định dạng Kubernetes tạo ra khi bạn gắn một Secret thành volume.

Lợi ích của config tree là mật khẩu không phải đi qua biến môi trường. Biến môi trường dễ bị lộ, ví dụ qua lệnh `kubectl describe` hoặc qua log của các tiến trình con. Ví dụ dùng thật ở mục 4.6.

**`SPRING_APPLICATION_JSON`** là một biến môi trường chứa cả một khối JSON cấu hình. Nó hữu ích khi nền tảng triển khai chỉ cho đặt ít biến môi trường.

**Giá trị ngẫu nhiên** như `${random.uuid}`, `${random.int(1000)}` dùng cho test, hoặc để sinh mã định danh cho mỗi instance.

#### Tìm xem giá trị đến từ đâu

Muốn biết giá trị cuối cùng của một khoá, và **nó đến từ nguồn nào**, hãy gọi endpoint `/actuator/env/<khoá>` của Actuator, ví dụ `/actuator/env/payment.base-url`. Kết quả liệt kê mọi nguồn có khoá đó, theo thứ tự ưu tiên. Giá trị nhạy cảm được che đi.

Endpoint này lộ cấu hình nội bộ, nên chỉ mở ở cổng quản trị (xem bài Spring Boot production).

### 3.3 Profile

**Profile** là cách bật một nhóm cấu hình theo môi trường. Bạn bật profile bằng `spring.profiles.active=prod`, thường qua biến môi trường `SPRING_PROFILES_ACTIVE`.

Khi profile `prod` được bật, hai việc xảy ra:

- Boot nạp thêm `application-prod.yml`. Các giá trị trong file này ghi đè `application.yml`.
- Bean có `@Profile("prod")` được tạo; bean có `@Profile("dev")` bị bỏ qua.

Profile còn có năm quy tắc nên biết:

1. **Nhiều profile cùng bật**, ví dụ `SPRING_PROFILES_ACTIVE=prod,eu`. Các file profile được nạp theo thứ tự khai báo. Khi trùng khoá, profile đứng **sau** thắng.
2. **Nhóm profile.** `spring.profiles.group.prod=prod-db,prod-mq` nghĩa là bật `prod` sẽ kéo theo `prod-db` và `prod-mq`. Cách này giúp mỗi file cấu hình nhỏ và gọn.
3. **Profile mặc định.** Nếu không bật profile nào, Boot dùng profile tên `default`. Bạn đổi tên này bằng `spring.profiles.default`.
4. **Biểu thức profile.** `@Profile("!prod")` nghĩa là mọi môi trường trừ prod; `@Profile("prod & eu")` nghĩa là cả hai profile cùng bật.
5. **Không bật profile từ bên trong file của một profile.** Đặt `spring.profiles.active` trong `application-prod.yml` bị Boot từ chối từ phiên bản 2.4, để tránh chuỗi kích hoạt khó đoán. Profile phải được chọn từ bên ngoài, qua biến môi trường hoặc tham số.

**Profile dùng cho việc gì.** Profile hợp để xử lý **khác biệt về hạ tầng** giữa các môi trường: URL, timeout, bật tắt một tích hợp.

Đừng dùng profile để bật tắt **tính năng nghiệp vụ**, kiểu `@Profile("promo-11-11")`. Mỗi lần đổi như vậy phải deploy lại. Với tính năng nghiệp vụ, cờ tính năng (feature flag) đọc lúc chạy hợp hơn.

### 3.4 Bên trong file jar chạy được

Plugin `spring-boot-maven-plugin` đóng gói ứng dụng thành một file jar có cấu trúc riêng:

```text
order-service.jar
 ├── META-INF/MANIFEST.MF        Main-Class: org.springframework.boot.loader.launch.JarLauncher
 │                               Start-Class: com.shopnow.order.OrderServiceApplication
 ├── org/springframework/boot/loader/...     launcher của Boot
 └── BOOT-INF/
     ├── classes/                code và application.yml của bạn
     ├── lib/                    mọi jar thư viện, giữ nguyên dạng jar
     ├── classpath.idx           thứ tự classpath
     └── layers.idx              cách chia lớp cho Docker (mục 4.5)
```

Khi bạn chạy `java -jar order-service.jar`, ba việc diễn ra:

1. JVM chạy class ghi ở `Main-Class`, tức `JarLauncher` của Boot, chứ chưa phải code của bạn.
2. `JarLauncher` tạo một class loader đặc biệt, đọc được các jar thư viện nằm **bên trong** jar ứng dụng. Class loader thông thường của JDK không làm được việc này (xem bài Bộ nhớ JVM và class loading).
3. Launcher gọi method `main` của class ghi ở `Start-Class`, tức class chính của bạn.

**Lưu ý khi nâng cấp:** từ Spring Boot 3.2, launcher nằm ở package `org.springframework.boot.loader.launch`. Các bản cũ hơn dùng `org.springframework.boot.loader`. Script hoặc Dockerfile nào gọi thẳng tên class launcher cũ sẽ hỏng sau khi nâng cấp.

## 4. Sử dụng trong thực tế

Phần này dựng order service của ShopNow từ đầu: khai báo phụ thuộc, cấu hình, đóng gói và chạy trên Kubernetes.

### 4.1 Khai báo phụ thuộc bằng starter

Đoạn cấu hình Maven dưới đây chỉ khai báo các starter. Để ý là **không dòng nào ghi phiên bản**: phiên bản đến từ parent `spring-boot-starter-parent`, vốn chứa BOM.

```text
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.4.0</version>
</parent>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>          <!-- MVC, Jackson, Tomcat -->
    </dependency>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-data-jpa</artifactId>     <!-- Hibernate, HikariCP -->
    </dependency>
    <dependency>
        <groupId>org.postgresql</groupId>
        <artifactId>postgresql</artifactId>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

Lợi ích lớn nhất hiện ra khi nâng cấp. Nâng Spring Boot lên phiên bản mới chỉ là đổi một dòng `version` của parent. Mọi thư viện đi kèm được nâng theo, đúng bộ phiên bản đã được kiểm tra với nhau.

### 4.2 Cấu hình chung và theo môi trường

Đoạn `application.yml` dưới đây nằm trong jar. Nó chứa giá trị chung, còn URL và mật khẩu lấy từ biến môi trường theo cú pháp `${TÊN_BIẾN:giá-trị-mặc-định}`:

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

Dấu `---` chia file thành hai "tài liệu":

- Tài liệu thứ nhất luôn được áp dụng.
- Tài liệu thứ hai chỉ áp dụng khi profile `prod` bật, nhờ khai báo `spring.config.activate.on-profile` (cú pháp từ Spring Boot 2.4).

Trên production, Kubernetes đặt `SPRING_PROFILES_ACTIVE=prod` và lấy `DB_URL` từ Secret. Vì URL database không còn nằm trong file nào của jar, production không thể vô tình kết nối nhầm database staging.

### 4.3 Đọc cấu hình có kiểu bằng `@ConfigurationProperties`

Thay vì rải `@Value` khắp nơi, bạn gom một nhóm cấu hình thành một record có kiểu và có kiểm tra hợp lệ:

```java
@ConfigurationProperties(prefix = "payment")
@Validated
public record PaymentProperties(
        @NotBlank String baseUrl,                // từ payment.base-url
        @NotNull Duration connectTimeout) {      // "2s" tự chuyển thành Duration
}

@SpringBootApplication
@ConfigurationPropertiesScan                     // tìm và đăng ký các class @ConfigurationProperties
public class OrderServiceApplication { ... }

@Service
public class PaymentClient {
    public PaymentClient(PaymentProperties props) { ... }   // tiêm như bean bình thường
}
```

Ba điểm cần để ý:

- Khoá `payment.base-url` trong YAML tự khớp với field `baseUrl` (relaxed binding).
- `@ConfigurationPropertiesScan` giúp Boot tự tìm record này; bạn không phải khai báo nó ở đâu khác.
- Nếu thiếu `payment.base-url`, ứng dụng **không khởi động** và báo rõ thuộc tính nào sai. Bạn không phải đợi tới lúc gọi thanh toán mới phát hiện.

### 4.4 Đóng gói và chạy

Lệnh dưới đây build file jar chạy được, rồi chạy nó với profile `prod` và ghi đè cổng bằng tham số dòng lệnh:

```bash
./mvnw clean package                                   # tạo target/order-service.jar
java -jar target/order-service.jar --spring.profiles.active=prod --server.port=9090
```

File jar chứa code, mọi thư viện và Tomcat nhúng. Server chạy nó chỉ cần cài JRE. Theo thứ tự ưu tiên ở mục 3.2, `--server.port=9090` thắng giá trị `8080` trong `application.yml`.

### 4.5 Image Docker tận dụng cache theo lớp

**Vấn đề:** mỗi lần sửa một dòng code, cả file jar 80 MB thay đổi. Nếu Dockerfile chép nguyên jar vào một lớp, mỗi lần đẩy image là đẩy lại cả 80 MB.

Trong khi đó, phần lớn dung lượng jar là thư viện, thứ hiếm khi đổi. Spring Boot 3.3+ cho phép tách jar thành nhiều lớp, xếp theo mức độ hay thay đổi:

```text
# Dockerfile
FROM eclipse-temurin:21-jre AS extract
WORKDIR /build
COPY target/order-service.jar app.jar
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=extract /build/extracted/dependencies/ ./              # thư viện: hiếm khi đổi
COPY --from=extract /build/extracted/spring-boot-loader/ ./        # launcher: đổi khi nâng Boot
COPY --from=extract /build/extracted/snapshot-dependencies/ ./     # thư viện SNAPSHOT
COPY --from=extract /build/extracted/application/ ./               # code của bạn: đổi mỗi lần build
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

Dockerfile này có bốn điểm cần hiểu:

1. **Thứ tự `COPY` đi từ ít đổi tới hay đổi nhất.** Docker dùng lại cache của mọi lớp nằm trước lớp đầu tiên bị thay đổi. Sửa code chỉ làm lớp `application` (vài trăm KB) thay đổi; ba lớp phía trên vẫn lấy từ cache.
2. **Tuỳ chọn `--launcher`** giữ lại launcher để `ENTRYPOINT` gọi được `JarLauncher`. Không có tuỳ chọn này, bạn phải chạy bằng `java -jar app.jar` trong thư mục đã giải nén.
3. **Nên chạy bằng user không phải root.** Thêm `RUN useradd --system shopnow` và `USER shopnow` vào image cuối.
4. **Có cách không cần Dockerfile:** `./mvnw spring-boot:build-image` dùng Cloud Native Buildpacks. Nó tự tạo image chia lớp, chạy bằng user không phải root, và tự đặt cấu hình bộ nhớ JVM phù hợp với container.

**Kiểm chứng:** build hai lần liên tiếp, lần thứ hai chỉ sửa một dòng code. Lệnh `docker history` cho thấy chỉ lớp cuối thay đổi kích thước, và lệnh đẩy image chỉ đẩy lớp đó.

### 4.6 Đọc mật khẩu database từ Secret của Kubernetes

Mật khẩu database của ShopNow nằm trong một Kubernetes Secret. Thay vì đưa nó vào biến môi trường, bạn gắn Secret thành một thư mục và để Boot đọc theo kiểu config tree (mục 3.2).

Phía Kubernetes, Secret được gắn vào thư mục `/etc/secrets/db`:

```yaml
# Kubernetes Deployment (trích)
volumes:
  - name: db-secret
    secret:
      secretName: order-db                    # các khoá: spring.datasource.username, spring.datasource.password
containers:
  - name: order-service
    volumeMounts:
      - name: db-secret
        mountPath: /etc/secrets/db
        readOnly: true
```

Phía ứng dụng, chỉ cần một dòng import:

```yaml
# application.yml
spring:
  config:
    import: optional:configtree:/etc/secrets/db/
```

Cách hoạt động:

- Mỗi khoá của Secret trở thành một file trong `/etc/secrets/db/`, ví dụ file tên `spring.datasource.password`.
- Boot đọc file đó thành thuộc tính có cùng tên.
- Tiền tố `optional:` giúp ứng dụng vẫn chạy được trên máy dev, nơi không có thư mục này. Khi đó Boot dùng giá trị mặc định trong `application.yml`.

**Kiểm chứng trên staging:** gọi `/actuator/env/spring.datasource.password` qua cổng quản trị. Kết quả phải cho thấy nguồn là `Config tree '/etc/secrets/db/'`, và giá trị bị che thành `******`.

Không bao giờ ghi giá trị thật của thuộc tính này ra log, kể cả ở mức DEBUG.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây đều xoay quanh một câu hỏi: "giá trị cấu hình (hoặc bean) này đến từ đâu?".

### 5.1 Giá trị cấu hình "không ăn"

- **Triệu chứng:** bạn sửa `application.yml`, nhưng ứng dụng vẫn dùng giá trị cũ.
- **Nguyên nhân:** một nguồn có ưu tiên cao hơn đang ghi đè, ví dụ biến môi trường, tham số dòng lệnh, hoặc file nằm ngoài jar.
- **Cách phát hiện:** gọi endpoint Actuator `/actuator/env/<khoá>` (chỉ mở có kiểm soát). Nó cho biết giá trị hiện tại và nguồn của giá trị đó.
- **Cách sửa:** xác định nguồn đang thắng và sửa ở đó. Về lâu dài, không đặt cùng một khoá ở nhiều nơi nếu không có chủ đích.

### 5.2 Bean không được quét

- **Triệu chứng:** lỗi "No qualifying bean" cho một class rõ ràng có `@Service`.
- **Nguyên nhân:** class nằm ngoài package của class `@SpringBootApplication`. Ví dụ: class main ở `com.shopnow.order.app`, service ở `com.shopnow.order.service`.
- **Cách phát hiện:** so sánh package của class bị thiếu với package của class main. Nếu nó không nằm trong package đó hoặc package con, nó không được quét.
- **Cách sửa:** chuyển class main lên package gốc (`com.shopnow.order`).

### 5.3 Bí mật nằm trong `application.yml`

- **Triệu chứng:** mật khẩu database production xuất hiện trong lịch sử git.
- **Nguyên nhân:** tiện tay đặt thẳng giá trị vào file cấu hình.
- **Cách phát hiện:** dùng công cụ quét bí mật (secret scanning) trong pipeline CI, hoặc tìm các khoá như `password:` có giá trị không phải dạng `${...}`.
- **Cách sửa:** trong file chỉ ghi `${DB_PASSWORD}`; giá trị thật đến từ Secret của Kubernetes hoặc secret manager. Mật khẩu đã lọt vào git thì phải **đổi mật khẩu**, vì xoá commit không xoá được bản sao ở máy người khác.

:::pitfall Production bật nhầm profile dev
Đặt `spring.profiles.active: dev` trong `application.yml` của jar nghĩa là mọi môi trường đều bật `dev`, trừ khi có người nhớ ghi đè.

Chỉ cần quên một lần, cấu hình dev như database H2 hay log DEBUG sẽ chạy trên production. Đừng đặt profile mặc định trong jar; hãy để môi trường triển khai đặt `SPRING_PROFILES_ACTIVE`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn chọn cách đọc cấu hình và nơi đặt từng loại giá trị.

**Đọc cấu hình bằng gì:**

| Cách | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| `@Value("${...}")` | Ngắn | Rải rác, kiểu yếu, khó kiểm tra | Một vài giá trị lẻ |
| **`@ConfigurationProperties`** | Gom nhóm, có kiểu, kiểm tra được, có gợi ý trong IDE | Thêm một class | Mặc định cho mọi nhóm cấu hình |
| `Environment.getProperty` | Linh hoạt lúc chạy | Kiểu yếu, khó tìm nơi dùng | Trường hợp đặc biệt |

**Cấu hình đặt ở đâu:**

| Loại giá trị | Nơi đặt |
|---|---|
| Mặc định chung, không bí mật | `application.yml` trong jar |
| Khác nhau theo môi trường, không bí mật | `application-{profile}.yml` hoặc biến môi trường |
| Bí mật | Secret (biến môi trường hoặc config tree), không bao giờ trong git |
| Ghi đè tạm thời để thử | Tham số dòng lệnh |

## 7. Góc phỏng vấn

Câu hỏi về Spring Boot ở mức cơ bản kiểm tra hai điều: bạn biết Boot **thêm gì** vào Spring, và cấu hình của Boot hoạt động ra sao.

:::interview "Spring Boot khác Spring Framework thế nào? Starter là gì?"
Spring Boot nằm trên Spring Framework, không thay thế nó. Boot thêm vào:

- **Starter:** gói phụ thuộc theo chức năng, phiên bản đã kiểm tra tương thích qua BOM.
- **Auto-configuration:** tự tạo bean dựa trên classpath và cấu hình; tự lùi lại khi bạn đã tự khai báo bean đó.
- **Cấu hình ngoài** với thứ tự ưu tiên rõ ràng.
- **Server nhúng và jar chạy được**, cùng Actuator cho production.

Nên nhấn mạnh: mọi mặc định của Boot đều ghi đè được.

Bị trừ điểm: nói Boot là một "framework khác" với Spring.
:::

:::interview "Profile và thứ tự ưu tiên cấu hình trong Spring Boot?"
- **Profile** bật một nhóm cấu hình theo môi trường, qua file `application-prod.yml` và annotation `@Profile`.
- **Thứ tự ưu tiên** từ thấp tới cao: `application.yml` trong jar, file theo profile, file ngoài jar, biến môi trường, system property, tham số dòng lệnh.
- **Cách dùng thực tế:** giá trị chung nằm trong jar; bí mật và giá trị theo môi trường đến từ biến môi trường hoặc Secret; cùng một jar chạy cho mọi môi trường.

Điểm cộng: nhắc `@ConfigurationProperties` có kiểm tra hợp lệ, và `/actuator/env` để tìm nguồn của một giá trị.
:::

## Key takeaways

- Spring Boot nằm trên Spring Framework: starter, auto-configuration, cấu hình ngoài, server nhúng, jar chạy được.
- Starter kèm BOM giúp không phải tự chọn phiên bản thư viện tương thích.
- `@SpringBootApplication` quét package của class main và các package con; đặt class main ở package gốc.
- Nguồn cấu hình ưu tiên cao ghi đè nguồn thấp; tham số dòng lệnh và biến môi trường thắng `application.yml`.
- Dùng `@ConfigurationProperties` có kiểm tra; bí mật luôn đến từ biến môi trường, không nằm trong git.
