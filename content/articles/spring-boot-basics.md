---
id: art-spring-boot-basics
slug: spring-boot-basics
title: "Spring Boot cơ bản: starter, cấu hình, profile và file jar chạy được"
summary: "Spring Boot thêm gì so với Spring Framework, starter và auto-configuration ở mức khái niệm, application.yml và thứ tự ưu tiên cấu hình, profile cho từng môi trường, server nhúng và file jar chạy được."
topic: spring
subtopic: "Spring Boot"
level: basic
readTimeMin: 19
tags: [spring-boot, starter, application-yml, profile, configuration-properties, embedded-server]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-06, q-spring-07]
relatedArticles: [spring-ioc-di, spring-mvc-rest-basics, spring-boot-autoconfiguration, spring-boot-logging]
---

Spring Framework cho bạn IoC, MVC, transaction, nhưng trước Spring Boot, một project mới mất cả ngày để chọn phiên bản thư viện, viết cấu hình XML và cài server. Spring Boot biến việc đó thành vài dòng: thêm starter, viết `application.yml`, chạy `java -jar`. Hiểu Boot làm gì bên dưới giúp bạn cấu hình đúng cho từng môi trường và không bị bất ngờ khi một giá trị cấu hình "không ăn".

## 1. Tổng quan: Spring Boot là gì và tại sao cần

Mục này trả lời: Spring Boot giải quyết vấn đề gì của Spring Framework, và những thành phần chính của nó.

### 1.1 Vấn đề cần giải quyết

Khi dựng order service của **ShopNow** bằng Spring Framework thuần, đội gặp:

- Chọn phiên bản cho Spring MVC, Jackson, Hibernate, driver PostgreSQL, HikariCP sao cho **tương thích nhau**: mất hai ngày và vẫn gặp lỗi `NoSuchMethodError` khi chạy.
- Hàng trăm dòng cấu hình để tạo `DataSource`, `EntityManagerFactory`, `TransactionManager`, `ObjectMapper`, dù hầu hết là giá trị "ai cũng dùng".
- Phải cài Tomcat lên server, đóng gói file `.war`, deploy vào Tomcat.
- URL database của môi trường test, staging, production nằm trong ba file khác nhau, thỉnh thoảng production **kết nối nhầm database staging**.

### 1.2 Spring Boot là gì

**Spring Boot** là lớp nằm trên Spring Framework, giúp tạo ứng dụng Spring **chạy được ngay với cấu hình tối thiểu**. Nó không thay thế Spring Framework mà dùng chính các thành phần đó, cộng thêm:

- **Starter**: gói phụ thuộc theo chức năng, phiên bản đã được kiểm tra tương thích. Thêm `spring-boot-starter-web` là có Spring MVC, Jackson, Tomcat nhúng.
- **Auto-configuration**: tự tạo các bean "hợp lý" dựa trên thư viện có trong classpath và cấu hình của bạn (có driver PostgreSQL và `spring.datasource.url` thì tự có `DataSource`). Bài auto-configuration ở nấc sau đi sâu cơ chế.
- **Cấu hình ngoài** (externalized configuration): đọc cấu hình từ `application.yml`, biến môi trường, tham số dòng lệnh, theo thứ tự ưu tiên rõ ràng.
- **Server nhúng và jar chạy được**: Tomcat nằm trong ứng dụng, chạy bằng `java -jar`.

Hình dung việc mua nhà. Spring Framework là mua đất và vật liệu, tự thiết kế điện nước. Spring Boot là căn hộ hoàn thiện cơ bản: điện nước đã đi sẵn theo tiêu chuẩn, bạn chỉ chọn màu sơn và đồ nội thất; muốn đổi đường ống vẫn được, nhưng không bắt buộc. Phép so sánh dừng ở chỗ: "tiêu chuẩn" của Boot thay đổi theo những gì bạn mang vào (thư viện trong classpath).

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
- **Quản lý phiên bản thư viện** qua BOM của Boot thay vì tự chọn.
- **Cấu hình theo môi trường** (dev, staging, prod) mà không build lại.
- **Đóng gói một file jar** chạy được trong Docker, Kubernetes.
- **Có sẵn tính năng production** như health check, metric qua Actuator.

### 1.4 Vì sao chọn Spring Boot (và khi nào cân nhắc khác)

| Cách dựng service Java | Ưu điểm | Nhược điểm |
|---|---|---|
| Spring Framework thuần | Kiểm soát tối đa | Nhiều cấu hình, tự quản phiên bản |
| **Spring Boot** | Cấu hình tối thiểu, hệ sinh thái lớn, nhiều tài liệu | Khởi động và bộ nhớ lớn hơn framework nhẹ; "phép màu" auto-config cần học |
| Quarkus, Micronaut | Khởi động nhanh, ít bộ nhớ, thân thiện native image | Hệ sinh thái nhỏ hơn |
| Không framework (Javalin, JDK HTTP server) | Rất nhẹ | Tự làm mọi thứ: DI, transaction, cấu hình |

**Khi nào cân nhắc lựa chọn khác:** hàm serverless cần khởi động trong vài chục mili giây, hoặc công cụ rất nhỏ chỉ vài endpoint.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [IoC và Dependency Injection](spring-ioc-di).

- **Mục 2**: thuật ngữ (starter, BOM, profile, property source...).
- **Mục 3**: `@SpringBootApplication` làm gì; ứng dụng khởi động ra sao; Boot chọn giá trị cấu hình theo thứ tự nào.
- **Mục 4**: dựng order service, cấu hình theo môi trường, `@ConfigurationProperties`.
- **Mục 5–6**: các lỗi cấu hình hay gặp; chọn cách đọc cấu hình.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được Boot thêm gì vào Spring, cấu hình được ứng dụng cho nhiều môi trường, và biết vì sao một giá trị cấu hình bị ghi đè.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Starter** | Gói phụ thuộc theo chức năng | `spring-boot-starter-web`, `spring-boot-starter-data-jpa` |
| **BOM** | Bill of Materials: danh sách phiên bản thư viện đã kiểm tra tương thích | `spring-boot-dependencies` |
| **Auto-configuration** | Class cấu hình Boot tự áp dụng khi đủ điều kiện | Tạo `DataSource` khi có driver và URL |
| **Property** | Một khoá cấu hình | `server.port=8080` |
| **Property source** | Một nguồn cấu hình | `application.yml`, biến môi trường |
| **Profile** | Tên một nhóm cấu hình theo môi trường | `dev`, `staging`, `prod` |
| **`@ConfigurationProperties`** | Gắn một nhóm property vào object có kiểu | `PaymentProperties` |
| **Relaxed binding** | Boot hiểu nhiều cách viết cùng một khoá | `spring.datasource.url` = biến môi trường `SPRING_DATASOURCE_URL` |
| **Executable jar** | Jar chứa cả ứng dụng, thư viện và server | `order-service.jar` |

**Mô hình tư duy:** Spring Boot = **mặc định hợp lý** + **mọi mặc định đều ghi đè được**. Khi một hành vi không như ý, câu hỏi luôn là: "giá trị/bean này đến từ đâu, và ai đang ghi đè ai?".

## 3. Cơ chế hoạt động

Mục này đi theo quá trình order service khởi động và cách Boot quyết định giá trị cấu hình.

### 3.1 `@SpringBootApplication` và quá trình khởi động

Class chính của mọi ứng dụng Boot:

```text
@SpringBootApplication
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
```

`@SpringBootApplication` gộp ba annotation:

- `@SpringBootConfiguration`: class này là một class cấu hình.
- `@ComponentScan`: quét **package của class này và các package con** để tìm bean.
- `@EnableAutoConfiguration`: bật auto-configuration.

`SpringApplication.run` thực hiện:

1. Xác định loại ứng dụng (web servlet, web reactive, hay không phải web) dựa vào classpath.
2. Chuẩn bị **Environment**: nạp mọi nguồn cấu hình theo thứ tự ưu tiên (mục 3.2), xác định profile đang bật.
3. Tạo `ApplicationContext`, quét bean của bạn, rồi áp dụng auto-configuration cho những gì bạn **chưa** tự khai báo.
4. Tạo các bean, khởi động server nhúng (Tomcat, cổng mặc định 8080).
5. Phát sự kiện `ApplicationReadyEvent`: ứng dụng sẵn sàng nhận request.

Chi tiết hơn, mỗi bước phát ra một **sự kiện** mà code có thể lắng nghe, theo thứ tự:

| Sự kiện | Lúc | Đã có gì |
|---|---|---|
| `ApplicationStartingEvent` | Ngay đầu `run` | Chưa có cấu hình, chưa có bean |
| `ApplicationEnvironmentPreparedEvent` | Environment đã nạp xong | Cấu hình và profile, chưa có context |
| `ApplicationContextInitializedEvent`, `ApplicationPreparedEvent` | Context đã tạo, chưa refresh | Bean definition, chưa có bean |
| `ContextRefreshedEvent` | Mọi singleton đã tạo, server đã chạy | Đủ bean |
| `ApplicationStartedEvent` | Ngay sau đó | Đủ bean; các `ApplicationRunner`/`CommandLineRunner` chạy **sau** sự kiện này |
| `ApplicationReadyEvent` | Runner đã chạy xong | Sẵn sàng phục vụ |
| `ApplicationFailedEvent` | Khởi động thất bại | Tuỳ thời điểm lỗi |

Hai sự kiện đầu xảy ra **trước** khi có bean nào, nên listener cho chúng phải đăng ký qua `SpringApplication.addListeners(...)` hoặc file `META-INF/spring.factories`, không phải bằng `@Component`.

Khi khởi động thất bại, Boot dùng các **FailureAnalyzer** để dịch exception thành thông báo dễ hiểu: khối `APPLICATION FAILED TO START` với phần **Description** (chuyện gì xảy ra, ví dụ "Port 8080 was already in use") và **Action** (nên làm gì). Đọc khối này trước khi đọc stack trace dài phía dưới.

Một lỗi phổ biến của bước 3: class chính nằm ở `com.shopnow.order.app`, còn các service nằm ở `com.shopnow.order.service`. `@ComponentScan` chỉ quét `com.shopnow.order.app` và **con** của nó, nên không thấy service nào, dẫn tới lỗi "No qualifying bean". Quy ước an toàn: đặt class chính ở package gốc (`com.shopnow.order`).

### 3.2 Thứ tự ưu tiên cấu hình

Cùng một khoá có thể được đặt ở nhiều nơi; nguồn **ưu tiên cao hơn ghi đè** nguồn thấp hơn. Các nguồn hay dùng, từ thấp tới cao:

1. Giá trị mặc định trong code (`@Value("${payment.timeout:2s}")`).
2. `application.yml` bên trong jar.
3. `application-{profile}.yml` bên trong jar (ví dụ `application-prod.yml` khi profile `prod` bật).
4. `application.yml` và `application-{profile}.yml` **bên ngoài** jar (cùng thư mục chạy, hoặc thư mục `config/`).
5. **Biến môi trường** của hệ điều hành (`SPRING_DATASOURCE_URL`).
6. System property của JVM (`-Dserver.port=9090`).
7. **Tham số dòng lệnh** (`--server.port=9090`).

```text
 thấp  application.yml (trong jar)
   |   application-prod.yml (trong jar)
   |   application.yml / application-prod.yml (ngoài jar)
   |   biến môi trường
   |   -D system property
 cao   --tham-so dòng lệnh            <- thắng
```

Nguyên tắc thực tế: giá trị **chung và an toàn** nằm trong `application.yml` của jar; giá trị **theo môi trường và bí mật** (URL database, mật khẩu) đến từ biến môi trường do Kubernetes/secret manager cung cấp. Nhờ vậy cùng một file jar chạy được ở mọi môi trường.

Ba nguồn cấu hình nữa hay dùng trong môi trường container:

- **`spring.config.import`** nạp thêm nguồn từ nơi khác: file khác (`optional:file:/etc/shopnow/extra.yml`), Config Server, hoặc **config tree** (`optional:configtree:/etc/secrets/`). Config tree đọc một thư mục mà **mỗi file là một khoá**, tên file là tên khoá và nội dung là giá trị: đúng định dạng Kubernetes dùng khi gắn Secret thành volume. Cách này tránh đưa mật khẩu vào biến môi trường, nơi chúng dễ lộ qua `kubectl describe` hay log của tiến trình con.
- **`SPRING_APPLICATION_JSON`**: một biến môi trường chứa JSON, hữu ích khi nền tảng chỉ cho đặt ít biến.
- **Giá trị ngẫu nhiên** `${random.uuid}`, `${random.int(1000)}`: cho test hoặc mã instance.

Muốn biết giá trị cuối cùng của một khoá và **nó đến từ nguồn nào**, endpoint `/actuator/env/payment.base-url` của Actuator liệt kê mọi nguồn có khoá đó theo thứ tự ưu tiên (giá trị nhạy cảm bị che). Endpoint này lộ cấu hình nội bộ nên chỉ mở ở cổng quản trị (bài Spring Boot production).

### 3.3 Profile

Profile là cách bật một nhóm cấu hình theo môi trường. Bật bằng `spring.profiles.active=prod` (thường qua biến môi trường `SPRING_PROFILES_ACTIVE`). Khi profile `prod` bật:

- Boot nạp thêm `application-prod.yml`, các giá trị trong đó ghi đè `application.yml`.
- Bean có `@Profile("prod")` được tạo; bean `@Profile("dev")` bị bỏ qua.

Các quy tắc khác của profile:

1. **Nhiều profile cùng bật** (`SPRING_PROFILES_ACTIVE=prod,eu`): các file profile được nạp theo thứ tự khai báo, profile **sau** thắng khi trùng khoá.
2. **Nhóm profile**: `spring.profiles.group.prod=prod-db,prod-mq` cho phép bật một tên mà kéo theo nhiều profile nhỏ, mỗi profile nhỏ một file cấu hình gọn.
3. **Profile mặc định**: không bật profile nào thì Boot dùng profile `default`; đổi bằng `spring.profiles.default`.
4. **Biểu thức**: `@Profile("!prod")` (mọi môi trường trừ prod), `@Profile("prod & eu")`.
5. **Không bật profile từ bên trong file của một profile**: `spring.profiles.active` trong `application-prod.yml` bị từ chối từ Spring Boot 2.4, để tránh chuỗi kích hoạt khó đoán. Profile được chọn từ bên ngoài (biến môi trường, tham số).

Profile hợp cho **khác biệt về hạ tầng** giữa các môi trường (URL, timeout, bật tắt tích hợp). Dùng profile để bật tắt **tính năng nghiệp vụ** (`@Profile("promo-11-11")`) thì mỗi lần đổi cần deploy lại; cờ tính năng (feature flag) đọc lúc chạy hợp hơn.

### 3.4 Bên trong file jar chạy được

`spring-boot-maven-plugin` đóng gói một file jar có cấu trúc riêng:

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

`java -jar` chạy `JarLauncher` (tên `Main-Class`), launcher tạo một class loader đọc được jar lồng trong jar (bài Bộ nhớ JVM và class loading), rồi gọi `main` của class ghi ở `Start-Class`. Từ Spring Boot 3.2, launcher nằm ở package `org.springframework.boot.loader.launch`; các bản cũ hơn dùng `org.springframework.boot.loader`. Script hay Dockerfile tự gọi tên class launcher cũ sẽ hỏng khi nâng cấp.

## 4. Sử dụng trong thực tế

Phần này dựng order service của ShopNow từ đầu.

### 4.1 Khai báo phụ thuộc bằng starter

Đoạn cấu hình Maven dưới đây chỉ khai báo starter, **không ghi phiên bản**: phiên bản đến từ parent `spring-boot-starter-parent` (BOM).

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

Nâng Spring Boot lên phiên bản mới là đổi một dòng `version` của parent; mọi thư viện đi kèm được nâng theo bộ đã kiểm tra.

### 4.2 Cấu hình chung và theo môi trường

`application.yml` trong jar chứa giá trị chung; URL và mật khẩu lấy từ biến môi trường (cú pháp `${TÊN:mặc-định}`):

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

Dấu `---` tách file thành nhiều "tài liệu"; tài liệu thứ hai chỉ áp dụng khi profile `prod` bật (cú pháp từ Spring Boot 2.4). Trên production, Kubernetes đặt `SPRING_PROFILES_ACTIVE=prod` và `DB_URL` từ secret, nên không thể kết nối nhầm database staging.

### 4.3 Đọc cấu hình có kiểu bằng `@ConfigurationProperties`

Thay vì rải `@Value` khắp nơi, gom một nhóm cấu hình thành record có kiểu và có kiểm tra:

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

Thiếu `payment.base-url` thì ứng dụng **không khởi động** với thông báo rõ ràng, thay vì chạy rồi lỗi khi gọi thanh toán.

### 4.4 Đóng gói và chạy

Đoạn lệnh dưới đây build file jar chạy được và chạy với profile, ghi đè cổng bằng tham số dòng lệnh:

```bash
./mvnw clean package                                   # tạo target/order-service.jar
java -jar target/order-service.jar --spring.profiles.active=prod --server.port=9090
```

File jar chứa code, mọi thư viện và Tomcat nhúng; server chỉ cần JRE.

### 4.5 Image Docker tận dụng cache theo lớp

Mỗi lần sửa một dòng code, file jar 80 MB thay đổi toàn bộ, và image Docker chép nguyên jar vào một lớp nên mọi lần đẩy image là đẩy lại 80 MB. Phần lớn dung lượng là thư viện, thay đổi rất ít. Spring Boot 3.3+ tách jar thành các lớp theo mức độ thay đổi:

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

Các điểm quyết định:

1. **Thứ tự `COPY` từ ít đổi tới hay đổi nhất**: Docker dùng lại cache của mọi lớp trước lớp đầu tiên thay đổi. Sửa code chỉ làm lớp `application` (vài trăm KB) thay đổi.
2. **`--launcher`** giữ cấu trúc cho `JarLauncher` chạy được; không có tuỳ chọn này thì chạy bằng `java -jar app.jar` trong thư mục đã giải nén.
3. **Chạy bằng user không phải root**: thêm `RUN useradd --system shopnow` và `USER shopnow` trong image cuối.
4. Cách không cần Dockerfile: `./mvnw spring-boot:build-image` dùng Cloud Native Buildpacks, tự tạo image chia lớp, chạy bằng user không phải root và tự đặt cấu hình bộ nhớ JVM cho container.

Kiểm chứng: build hai lần liên tiếp, lần hai chỉ sửa một dòng code; `docker history` cho thấy chỉ lớp cuối có kích thước thay đổi, và lệnh đẩy image chỉ đẩy lớp đó.

### 4.6 Đọc mật khẩu database từ Secret của Kubernetes

Mật khẩu database của ShopNow nằm trong một Kubernetes Secret. Thay vì đưa nó vào biến môi trường, gắn Secret thành thư mục và cho Boot đọc theo config tree (mục 3.2):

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

```yaml
# application.yml
spring:
  config:
    import: optional:configtree:/etc/secrets/db/
```

Mỗi khoá của Secret trở thành một file trong `/etc/secrets/db/` (ví dụ file `spring.datasource.password`), và Boot đọc nó thành thuộc tính cùng tên. Tiền tố `optional:` giúp ứng dụng vẫn chạy được ở máy dev không có thư mục đó (khi ấy dùng giá trị mặc định trong `application.yml`).

Kiểm chứng trên staging: gọi `/actuator/env/spring.datasource.password` qua cổng quản trị; kết quả phải cho thấy nguồn là `Config tree '/etc/secrets/db/'` và giá trị bị che bằng `******`. Không bao giờ ghi giá trị thật của thuộc tính này ra log, kể cả ở mức DEBUG.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây đều liên quan tới "giá trị cấu hình đến từ đâu".

### 5.1 Giá trị cấu hình "không ăn"

- **Triệu chứng:** sửa `application.yml` nhưng ứng dụng vẫn dùng giá trị cũ.
- **Nguyên nhân:** một nguồn ưu tiên cao hơn (biến môi trường, tham số dòng lệnh, file ngoài jar) đang ghi đè.
- **Cách phát hiện:** endpoint Actuator `/actuator/env` (bật có kiểm soát) cho biết giá trị hiện tại và nguồn của nó.
- **Cách sửa:** xác định nguồn thắng; không đặt cùng một khoá ở nhiều nơi mà không có chủ đích.

### 5.2 Bean không được quét

- **Triệu chứng:** "No qualifying bean" cho class có `@Service` rõ ràng.
- **Nguyên nhân:** class nằm ngoài package của class `@SpringBootApplication` (ví dụ main ở `com.shopnow.order.app`, service ở `com.shopnow.order.service`).
- **Cách sửa:** đặt class main ở package gốc (`com.shopnow.order`).

### 5.3 Bí mật nằm trong `application.yml`

- **Triệu chứng:** mật khẩu database production nằm trong git.
- **Nguyên nhân:** tiện tay đặt thẳng vào file cấu hình.
- **Cách sửa:** chỉ dùng `${DB_PASSWORD}`; giá trị đến từ secret của Kubernetes hoặc secret manager.

:::pitfall Profile production bật nhầm cấu hình dev
Đặt `spring.profiles.active: dev` trong `application.yml` của jar khiến mọi môi trường đều bật `dev` nếu quên ghi đè, kéo theo cấu hình như H2 hay log debug lên production. Không đặt profile mặc định trong jar; để môi trường triển khai đặt `SPRING_PROFILES_ACTIVE`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Đọc cấu hình bằng gì:**

| Cách | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| `@Value("${...}")` | Ngắn | Rải rác, kiểu yếu, khó kiểm tra | Một vài giá trị lẻ |
| **`@ConfigurationProperties`** | Gom nhóm, có kiểu, kiểm tra được, có gợi ý trong IDE | Thêm một class | Mặc định cho nhóm cấu hình |
| `Environment.getProperty` | Linh hoạt lúc chạy | Kiểu yếu, khó tìm nơi dùng | Trường hợp đặc biệt |

**Cấu hình đặt ở đâu:**

| Loại giá trị | Nơi đặt |
|---|---|
| Mặc định chung, không bí mật | `application.yml` trong jar |
| Khác nhau theo môi trường, không bí mật | `application-{profile}.yml` hoặc biến môi trường |
| Bí mật | Biến môi trường từ secret, không bao giờ trong git |
| Ghi đè tạm thời để thử | Tham số dòng lệnh |

## 7. Góc phỏng vấn

Câu hỏi về Spring Boot ở mức Junior kiểm tra bạn biết Boot **thêm gì** vào Spring và cấu hình hoạt động ra sao.

:::interview "Spring Boot khác Spring Framework thế nào? Starter là gì?"
Spring Boot nằm trên Spring Framework, thêm: starter (gói phụ thuộc theo chức năng, phiên bản đã kiểm tra qua BOM), auto-configuration (tự tạo bean dựa trên classpath và cấu hình, lùi lại khi bạn tự khai báo), cấu hình ngoài có thứ tự ưu tiên, server nhúng và jar chạy được, Actuator. Nhấn mạnh: Boot không thay thế Spring, mọi mặc định đều ghi đè được. Bị trừ điểm: nói Boot là "framework khác" với Spring.
:::

:::interview "Profile và thứ tự ưu tiên cấu hình trong Spring Boot?"
Profile bật nhóm cấu hình theo môi trường (`application-prod.yml`, `@Profile`). Thứ tự từ thấp tới cao: `application.yml` trong jar, file theo profile, file ngoài jar, biến môi trường, system property, tham số dòng lệnh. Thực tế: giá trị chung trong jar, bí mật và giá trị theo môi trường qua biến môi trường, cùng một jar cho mọi môi trường. Điểm cộng: nhắc `@ConfigurationProperties` có kiểm tra và `/actuator/env` để tìm nguồn của giá trị.
:::

## Key takeaways

- Spring Boot nằm trên Spring Framework: starter, auto-configuration, cấu hình ngoài, server nhúng, jar chạy được.
- Starter kèm BOM giúp không phải tự chọn phiên bản thư viện tương thích.
- `@SpringBootApplication` quét package của class main và các package con; đặt class main ở package gốc.
- Nguồn cấu hình ưu tiên cao ghi đè nguồn thấp; tham số dòng lệnh và biến môi trường thắng `application.yml`.
- Dùng `@ConfigurationProperties` có kiểm tra; bí mật luôn đến từ biến môi trường, không nằm trong git.
