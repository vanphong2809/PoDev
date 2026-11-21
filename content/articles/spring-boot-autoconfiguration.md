---
id: art-spring-boot-autoconfiguration
slug: spring-boot-autoconfiguration
title: "Auto-configuration của Spring Boot: @Conditional, báo cáo điều kiện và ghi đè bean"
summary: "Spring Boot quyết định tự tạo bean nào bằng cách nào, các annotation @Conditional hoạt động ra sao, cách xem vì sao một auto-configuration bật hay tắt, ghi đè hoặc loại bỏ nó, và tự viết starter."
topic: spring
subtopic: "Spring Boot"
level: intermediate
readTimeMin: 16
tags: [spring-boot, auto-configuration, conditional, starter, conditions-report]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-14, q-spring-15]
relatedArticles: [spring-boot-basics, spring-aop-proxy, spring-application-context-internals, spring-cloud-microservices, spring-boot-3-migration]
---

Thêm `spring-boot-starter-data-jpa` và một dòng `spring.datasource.url` là có ngay `DataSource`, connection pool, `EntityManagerFactory`, transaction manager. Không có phép màu nào: đó là vài trăm class cấu hình bình thường, mỗi class kèm điều kiện "chỉ áp dụng khi...". Hiểu cơ chế này giúp bạn biết vì sao một bean tự xuất hiện, vì sao bean của bạn thay thế được bean của Boot, và đọc được lỗi khởi động liên quan tới cấu hình tự động.

## 1. Tổng quan: auto-configuration là gì và tại sao cần

Mục này trả lời: auto-configuration giải quyết vấn đề gì, và nó quyết định tạo bean dựa trên điều gì.

### 1.1 Vấn đề cần giải quyết

Ba tình huống ở **ShopNow** khiến đội phải tìm hiểu auto-configuration:

- Thêm thư viện Redis vào order service để dùng một tiện ích nhỏ. Lần khởi động sau, ứng dụng **cố kết nối Redis** và báo lỗi health check, dù không ai cấu hình Redis.
- Đội muốn dùng `ObjectMapper` với định dạng ngày riêng. Họ tạo bean `ObjectMapper` của mình, và **một số cấu hình mặc định của Boot biến mất** (ví dụ module Java Time), khiến API trả ngày sai định dạng.
- Đội nền tảng muốn mọi service tự có client gọi dịch vụ xác thực nội bộ chỉ bằng cách thêm một dependency, giống cách starter của Spring hoạt động.

### 1.2 Auto-configuration là gì

**Auto-configuration** là cơ chế Spring Boot tự đăng ký các class cấu hình (`@Configuration`) **có điều kiện**: mỗi class chỉ được áp dụng khi các điều kiện của nó thoả, ví dụ "có class `DataSource` trong classpath", "người dùng **chưa** tự khai báo bean `DataSource`", "property `spring.datasource.url` có giá trị".

Danh sách các class auto-configuration nằm trong file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` bên trong các jar (từ Spring Boot 2.7; Boot 3 bỏ hẳn cách khai báo cũ qua `spring.factories`).

Hình dung một khách sạn chuẩn bị phòng. Có danh sách "nếu khách đặt phòng gia đình thì kê thêm giường phụ", "nếu khách mang thú cưng thì đặt bát nước", "nếu khách đã tự mang gối thì **không** đặt gối của khách sạn". Khách sạn đọc thông tin đặt phòng (classpath, cấu hình) rồi chỉ chuẩn bị những gì phù hợp, và luôn nhường chỗ cho đồ khách tự mang. Phép so sánh dừng ở chỗ: "thông tin đặt phòng" của Boot chủ yếu là **thư viện nào có mặt trong classpath**, nên thêm một dependency có thể bật cả một nhóm cấu hình.

```text
 Classpath có HikariCP + driver PostgreSQL?        --có-->  
 Người dùng đã tự khai báo DataSource chưa?         --chưa->  tạo DataSource từ spring.datasource.*
 Có spring.datasource.url?                         --có-->
```

### 1.3 Dùng để làm gì

- **Dựng nhanh** hạ tầng chuẩn: web server, `DataSource`, JPA, Jackson, Kafka, Redis, Actuator.
- **Ghi đè có chọn lọc**: tự khai báo một bean, Boot lùi lại cho bean đó.
- **Chuẩn hoá trong công ty**: starter nội bộ cho logging, tracing, client gọi dịch vụ chung.

### 1.4 Vì sao chọn auto-configuration (và khi nào không)

| Cách cấu hình hạ tầng | Ưu điểm | Nhược điểm |
|---|---|---|
| Tự viết mọi `@Bean` | Thấy rõ mọi thứ | Nhiều code, dễ sai, khó nâng cấp |
| **Auto-configuration** | Mặc định hợp lý, ghi đè từng phần | Hành vi phụ thuộc classpath, cần biết cách điều tra |
| Starter nội bộ | Mọi service giống nhau | Phải bảo trì như một thư viện |

**Khi nào nên tắt một auto-configuration:** thư viện có mặt trong classpath nhưng bạn không dùng tính năng đó (như ví dụ Redis), hoặc bạn thay thế hoàn toàn bằng cấu hình riêng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Spring Boot cơ bản](spring-boot-basics) và [Spring AOP và proxy](spring-aop-proxy).

- **Mục 2**: thuật ngữ (`@Conditional...`, back off, conditions report...).
- **Mục 3**: Boot nạp và đánh giá auto-configuration theo thứ tự nào; vì sao bean của bạn thắng.
- **Mục 4**: xem báo cáo điều kiện, tuỳ biến thay vì thay thế, loại bỏ, viết starter.
- **Mục 5–6**: các bẫy; chọn cách tuỳ biến.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao một bean tự xuất hiện hoặc không, và tuỳ biến cấu hình của Boot mà không làm mất các mặc định quan trọng.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các annotation điều kiện và thuật ngữ liên quan.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`@AutoConfiguration`** | Đánh dấu class auto-configuration (Boot 2.7+) | `DataSourceAutoConfiguration` |
| **`@ConditionalOnClass`** | Áp dụng khi class có trong classpath | Có `com.zaxxer.hikari.HikariDataSource` |
| **`@ConditionalOnMissingBean`** | Áp dụng khi **chưa** có bean kiểu đó | Chưa ai khai báo `DataSource` |
| **`@ConditionalOnBean`** | Áp dụng khi **đã** có bean kiểu đó | Có `DataSource` thì mới tạo `JdbcTemplate` |
| **`@ConditionalOnProperty`** | Áp dụng theo giá trị property | `management.tracing.enabled=true` |
| **`@ConditionalOnWebApplication`** | Chỉ khi là ứng dụng web | Cấu hình Spring MVC |
| **Back off** | Auto-configuration lùi lại khi người dùng tự khai báo bean | Bean `ObjectMapper` của bạn thay bean của Boot |
| **Customizer** | Bean nhỏ để chỉnh bean do Boot tạo thay vì thay thế | `Jackson2ObjectMapperBuilderCustomizer` |
| **Conditions evaluation report** | Báo cáo điều kiện nào khớp, không khớp | Chạy với `--debug` |

**Mô hình tư duy:** auto-configuration = **"mặc định của Boot, trừ khi bạn đã có"**. Bean của bạn luôn được xét trước, và phần lớn bean của Boot có `@ConditionalOnMissingBean`. Khi muốn đổi hành vi, câu hỏi đầu tiên là: "muốn **chỉnh** bean của Boot (dùng property hoặc customizer) hay **thay** hẳn (tự khai báo bean)?".

## 3. Cơ chế hoạt động

Mục này đi theo những gì xảy ra với auto-configuration khi order service khởi động.

### 3.1 Nạp và đánh giá

1. `@EnableAutoConfiguration` (nằm trong `@SpringBootApplication`) yêu cầu Boot nạp danh sách auto-configuration từ mọi file `AutoConfiguration.imports` trong classpath: vài trăm class.
2. Boot xử lý **bean của bạn trước** (từ component scan và `@Configuration` của bạn), rồi mới tới auto-configuration. Thứ tự này là lý do bean của bạn "thắng".
3. Với mỗi class auto-configuration, Boot đánh giá điều kiện ở **cấp class** trước (ví dụ `@ConditionalOnClass(DataSource.class)`). Không thoả thì bỏ qua cả class. Điều kiện về class được kiểm tra rất rẻ, không cần nạp class đó.
4. Thoả thì xét từng method `@Bean` bên trong với điều kiện riêng (thường là `@ConditionalOnMissingBean`).
5. Auto-configuration có thể khai báo thứ tự với nhau (`@AutoConfiguration(after = DataSourceAutoConfiguration.class)`), vì `JdbcTemplate` cần `DataSource` có trước.

Ví dụ rút gọn của cách Boot cấu hình `JdbcTemplate`:

```text
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnClass({ DataSource.class, JdbcTemplate.class })
@ConditionalOnSingleCandidate(DataSource.class)
class JdbcTemplateAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean(JdbcOperations.class)
    JdbcTemplate jdbcTemplate(DataSource ds, JdbcProperties props) { ... }
}
```

Đọc từ trên xuống: chỉ khi có class `JdbcTemplate`, có đúng một `DataSource`, và bạn chưa tự tạo `JdbcOperations`, thì Boot mới tạo `JdbcTemplate` với giá trị lấy từ `spring.jdbc.*`.

Ba chi tiết của quá trình này giải thích nhiều hành vi khó hiểu:

1. **Lọc trước khi nạp.** Lúc build, bộ xử lý annotation của Spring Boot sinh file `META-INF/spring-autoconfigure-metadata.properties` ghi sẵn điều kiện `@ConditionalOnClass` của từng auto-configuration. Lúc khởi động, Boot loại phần lớn trong vài trăm class chỉ bằng cách đọc file này, không cần nạp class auto-configuration nào. Đây là lý do số lượng lớn auto-configuration không làm khởi động chậm tương ứng.
2. **`@ConditionalOnMissingBean` phụ thuộc thứ tự.** Điều kiện được đánh giá tại thời điểm Boot xử lý class đó, chỉ "thấy" các bean definition đã đăng ký **trước**. Vì bean của bạn luôn được xử lý trước auto-configuration (bước 2), điều kiện này đáng tin trong auto-configuration; dùng nó trong `@Configuration` thường của chính bạn thì kết quả phụ thuộc thứ tự quét và không đáng tin.
3. **File đăng ký.** Từ Spring Boot 3.0, auto-configuration chỉ được đăng ký qua file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` (mỗi dòng một class); cách cũ qua `spring.factories` không còn được đọc cho mục đích này. Thư viện viết cho Boot 2 mà chưa cập nhật sẽ âm thầm không tự cấu hình trên Boot 3.

Các điều kiện hay gặp:

| Annotation | Thoả khi |
|---|---|
| `@ConditionalOnClass` / `OnMissingClass` | Class có / không có trong classpath |
| `@ConditionalOnBean` / `OnMissingBean` | Đã có / chưa có bean phù hợp (theo kiểu, tên, annotation) |
| `@ConditionalOnSingleCandidate` | Có đúng một bean, hoặc nhiều nhưng một cái là `@Primary` |
| `@ConditionalOnProperty` | Thuộc tính có giá trị chỉ định (`matchIfMissing` cho trường hợp vắng) |
| `@ConditionalOnWebApplication` | Ứng dụng là web (servlet hoặc reactive) |
| `@ConditionalOnResource` | Có file tài nguyên trong classpath |
| `@ConditionalOnThreading` (Boot 3.2+) | Đang dùng virtual thread hoặc platform thread |

### 3.2 Vì sao thêm thư viện lại bật tính năng

Điều kiện phổ biến nhất là `@ConditionalOnClass`. Thêm `spring-data-redis` vào classpath (kể cả gián tiếp qua một thư viện khác) làm điều kiện "có class `RedisConnectionFactory`" thoả, nên Boot tạo connection factory với giá trị mặc định `localhost:6379`, và health indicator của Redis bắt đầu kiểm tra kết nối. Đây là tình huống thứ nhất ở mục 1.1.

### 3.3 Vì sao thay bean có thể làm mất mặc định

Boot không chỉ tạo bean `ObjectMapper` trống; nó tạo bean qua một builder đã áp dụng nhiều tuỳ chỉnh (module Java Time, cấu hình từ `spring.jackson.*`, các module tìm thấy trong classpath). Khi bạn tự khai báo `@Bean ObjectMapper` bằng `new ObjectMapper()`, auto-configuration lùi lại (back off), và **mọi tuỳ chỉnh đó cũng không còn**. Đây là tình huống thứ hai.

Cùng cơ chế lùi lại áp dụng cho nhiều thành phần khác; khai báo các bean sau đây là **tắt** một phần mặc định của Boot:

| Bạn tự khai báo | Boot lùi lại | Mất gì nếu không cẩn thận |
|---|---|---|
| `ObjectMapper` | `JacksonAutoConfiguration` | Module ngày giờ, mọi `spring.jackson.*` |
| `DataSource` | Pool HikariCP do Boot tạo | Mọi `spring.datasource.hikari.*`, metric của pool |
| `SecurityFilterChain` | Cấu hình bảo mật mặc định | Toàn bộ quy tắc mặc định; chỉ còn những gì bạn viết |
| `RestTemplate` (bằng `new`) | Không dùng `RestTemplateBuilder` | Converter, timeout, metric và tracing do Boot gắn vào builder |
| Bean `Executor` riêng (tuỳ phiên bản Boot: mọi `Executor`, hoặc bean tên `applicationTaskExecutor`) | Executor mặc định của `@Async` | Cấu hình `spring.task.execution.*`, hỗ trợ virtual thread tự động |

Quy tắc chung: muốn **thêm** hoặc **chỉnh**, dùng property hoặc customizer; chỉ **thay thế** khi thật sự muốn tự quản lý toàn bộ thành phần đó, và khi ấy tạo nó từ **builder** do Boot cung cấp (`Jackson2ObjectMapperBuilder`, `RestClient.Builder`, `DataSourceBuilder`) để giữ lại phần đã cấu hình sẵn.

## 4. Sử dụng trong thực tế

Các đoạn code và lệnh dưới đây xử lý ba tình huống của ShopNow.

### 4.1 Xem báo cáo điều kiện

Chạy với `--debug` (hoặc đặt `debug=true`) để Boot in **conditions evaluation report** lúc khởi động:

```bash
java -jar order-service.jar --debug
```

Kết quả có dạng:

```text
Positive matches:
   DataSourceAutoConfiguration matched:
      - @ConditionalOnClass found required classes 'javax.sql.DataSource', ... (OnClassCondition)
   RedisAutoConfiguration matched:
      - @ConditionalOnClass found required class 'org.springframework.data.redis.core.RedisOperations'

Negative matches:
   MongoAutoConfiguration:
      Did not match:
         - @ConditionalOnClass did not find required class 'com.mongodb.client.MongoClient'
```

Phần "Positive matches" cho thấy `RedisAutoConfiguration` đã bật vì có class Redis. Trên ứng dụng đang chạy, endpoint Actuator `/actuator/conditions` cho cùng thông tin.

### 4.2 Loại bỏ một auto-configuration

Order service không dùng Redis; loại bỏ cấu hình tự động của nó:

```yaml
spring:
  autoconfigure:
    exclude:
      - org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration
      - org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration
```

Tương đương với `@SpringBootApplication(exclude = RedisAutoConfiguration.class)`. Tốt hơn nữa: tìm xem thư viện nào kéo `spring-data-redis` vào (`mvn dependency:tree`) và loại bỏ nếu không cần.

### 4.3 Tuỳ biến thay vì thay thế

Để đổi định dạng ngày mà vẫn giữ mọi mặc định của Boot, dùng property hoặc customizer, **không** tự tạo `ObjectMapper`:

```yaml
spring:
  jackson:
    serialization:
      write-dates-as-timestamps: false
    time-zone: Asia/Ho_Chi_Minh
    default-property-inclusion: non_null
```

Khi property không đủ, dùng customizer: Boot gọi nó trong lúc dựng `ObjectMapper` của mình.

```java
@Bean
Jackson2ObjectMapperBuilderCustomizer moneyFormat() {
    return builder -> builder.serializerByType(Money.class, new MoneySerializer());   // thêm, không thay
}
```

Nhiều thành phần khác có customizer tương tự: `RestClientCustomizer`, `WebServerFactoryCustomizer`, `HibernatePropertiesCustomizer`.

### 4.4 Viết starter nội bộ

Đội nền tảng muốn mọi service tự có `AuthClient` khi thêm dependency. Starter gồm một class auto-configuration và file đăng ký:

```java
@AutoConfiguration
@ConditionalOnClass(AuthClient.class)
@EnableConfigurationProperties(AuthClientProperties.class)
public class AuthClientAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean                              // service tự khai báo thì lùi lại
    @ConditionalOnProperty(prefix = "shopnow.auth", name = "enabled", matchIfMissing = true)
    AuthClient authClient(AuthClientProperties props, RestClient.Builder builder) {
        return new AuthClient(builder.baseUrl(props.baseUrl()).build(), props.timeout());
    }
}
```

```text
# src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
com.shopnow.auth.autoconfigure.AuthClientAutoConfiguration
```

Service chỉ cần thêm dependency `shopnow-auth-spring-boot-starter` và đặt `shopnow.auth.base-url`. Hai nguyên tắc khi viết starter: luôn có `@ConditionalOnMissingBean` để service ghi đè được, và **không** dùng component scan trong auto-configuration (chỉ khai báo bean tường minh).

### 4.5 Test auto-configuration của starter

Starter dùng cho hàng chục service cần test kỹ cả bốn hành vi: bật khi đủ điều kiện, lùi lại khi service tự khai báo, tắt bằng property, và không bật khi thiếu thư viện. `ApplicationContextRunner` chạy từng trường hợp trong một context nhỏ:

```java
class AuthClientAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    RestClientAutoConfiguration.class,            // cung cấp RestClient.Builder
                    AuthClientAutoConfiguration.class))
            .withPropertyValues("shopnow.auth.base-url=https://auth.internal");

    @Test
    void createsClientByDefault() {
        runner.run(ctx -> assertThat(ctx).hasSingleBean(AuthClient.class));
    }

    @Test
    void backsOffWhenServiceDefinesItsOwn() {
        runner.withBean("customAuthClient", AuthClient.class, () -> mock(AuthClient.class))
              .run(ctx -> assertThat(ctx).hasSingleBean(AuthClient.class)
                                         .hasBean("customAuthClient"));
    }

    @Test
    void canBeDisabled() {
        runner.withPropertyValues("shopnow.auth.enabled=false")
              .run(ctx -> assertThat(ctx).doesNotHaveBean(AuthClient.class));
    }

    @Test
    void doesNothingWithoutAuthLibrary() {
        runner.withClassLoader(new FilteredClassLoader(AuthClient.class))   // giả lập thiếu thư viện
              .run(ctx -> assertThat(ctx).doesNotHaveBean(AuthClient.class));
    }
}
```

`AutoConfigurations.of(...)` xử lý các class như auto-configuration thật (đúng thứ tự, đúng điều kiện), khác với `withUserConfiguration` dùng cho cấu hình của người dùng. `FilteredClassLoader` ẩn một class khỏi classpath để kiểm tra `@ConditionalOnClass` mà không cần dựng dự án riêng. Bốn test chạy tổng cộng dưới một giây.

### 4.6 Đo xem bước nào làm khởi động chậm

Order service khởi động mất 14 giây, và đội nghi auto-configuration. Thay vì đoán, ghi lại từng bước khởi động:

```java
public static void main(String[] args) {
    SpringApplication app = new SpringApplication(OrderServiceApplication.class);
    app.setApplicationStartup(new BufferingApplicationStartup(4096));   // giữ tối đa 4.096 bước trong bộ nhớ
    app.run(args);
}
```

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,startup
```

`POST /actuator/startup` (hoặc `GET` để xem mà không xoá bộ đệm) trả về danh sách các bước như `spring.beans.instantiate` kèm tên bean và thời gian. Sắp theo thời gian giảm dần, ShopNow thấy:

1. Bean `productCatalog` mất 4,2 giây: nạp toàn bộ danh mục trong constructor. Chuyển sang `ApplicationReadyEvent` (bài Bean scope và lifecycle) và cho readiness probe chờ việc nạp xong.
2. `entityManagerFactory` mất 3,1 giây: Hibernate kiểm tra schema (`ddl-auto=validate`) trên 180 bảng. Chấp nhận được, hoặc tắt ở production khi đã có Flyway.
3. Phần còn lại, gồm mọi auto-configuration, cộng lại dưới 2 giây.

Kết luận dựa trên số liệu: auto-configuration không phải nguyên nhân. Endpoint `startup` chỉ dùng ở môi trường kiểm tra; ở production, bỏ `BufferingApplicationStartup` để không tốn bộ nhớ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây xuất phát từ việc quên rằng classpath và bean của bạn quyết định auto-configuration.

### 5.1 Tính năng tự bật do thư viện kéo theo

- **Triệu chứng:** health check báo lỗi một hệ thống bạn không dùng; ứng dụng cố kết nối tới `localhost`.
- **Nguyên nhân:** một dependency gián tiếp mang theo thư viện khiến `@ConditionalOnClass` thoả.
- **Cách phát hiện:** conditions report; `mvn dependency:tree`.
- **Cách sửa:** loại dependency thừa, hoặc `spring.autoconfigure.exclude`.

### 5.2 Thay bean làm mất mặc định

- **Triệu chứng:** sau khi tự khai báo `ObjectMapper`, `RestTemplate`, `DataSource`, một số hành vi mặc định biến mất (định dạng ngày, metric của pool).
- **Nguyên nhân:** auto-configuration lùi lại hoàn toàn.
- **Cách sửa:** dùng property hoặc customizer; nếu buộc phải tự tạo, dùng builder do Boot cung cấp (`Jackson2ObjectMapperBuilder`, `RestClient.Builder`).

### 5.3 Điều kiện phụ thuộc thứ tự

- **Triệu chứng:** `@ConditionalOnBean` trong cấu hình của bạn luôn sai dù bean đó có tồn tại.
- **Nguyên nhân:** `@ConditionalOnBean` chỉ thấy bean đã được xét **trước đó**; trong `@Configuration` thông thường, bean của auto-configuration chưa được xét.
- **Cách sửa:** chỉ dùng `@ConditionalOnBean`/`@ConditionalOnMissingBean` trong class auto-configuration, kèm `after = ...` đúng.

:::pitfall Component scan quét nhầm auto-configuration
Đặt class auto-configuration của starter nội bộ trong package bị component scan quét tới (ví dụ cùng package gốc `com.shopnow` với ứng dụng) khiến nó được xử lý như cấu hình thường, **trước** bean của ứng dụng, và `@ConditionalOnMissingBean` không còn tác dụng. Đặt auto-configuration ở package riêng và chỉ đăng ký qua file `AutoConfiguration.imports`.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn cách thay đổi hành vi của Boot:**

| Cách | Giữ mặc định của Boot? | Dùng khi |
|---|---|---|
| Property (`spring.jackson.*`, `spring.datasource.hikari.*`) | Có | Có sẵn property cho nhu cầu |
| Customizer / builder của Boot | Có | Cần code nhưng chỉ chỉnh thêm |
| Tự khai báo bean | Không, Boot lùi lại | Cần thay thế hoàn toàn |
| `spring.autoconfigure.exclude` | Không, tắt cả nhóm | Không dùng tính năng đó |

**Có nên viết starter nội bộ:**

| Nên | Không nên |
|---|---|
| Nhiều service cần cùng một cấu hình (tracing, logging, client nội bộ) | Chỉ một service dùng |
| Có đội chịu trách nhiệm bảo trì và nâng phiên bản | Không ai bảo trì, phiên bản lệch với Boot |

## 7. Góc phỏng vấn

Câu hỏi auto-configuration kiểm tra bạn có nhìn được "phía sau phép màu" không.

:::interview "Auto-configuration của Spring Boot hoạt động thế nào?"
`@EnableAutoConfiguration` nạp danh sách class từ `META-INF/spring/...AutoConfiguration.imports`. Mỗi class là `@Configuration` có điều kiện: `@ConditionalOnClass` (thư viện có mặt), `@ConditionalOnMissingBean` (người dùng chưa khai báo), `@ConditionalOnProperty`... Bean của người dùng được xét trước nên auto-configuration lùi lại khi bạn tự khai báo. Điểm cộng: nhắc thứ tự `after`, việc Boot 3 bỏ `spring.factories` cho auto-configuration, và cách viết starter.
:::

:::interview "Làm sao biết auto-configuration nào được bật và ghi đè một bean của Boot?"
Chạy `--debug` để xem conditions report (positive/negative matches) hoặc `/actuator/conditions`. Ghi đè: ưu tiên property, rồi customizer để giữ mặc định; tự khai báo bean khi cần thay hoàn toàn; `spring.autoconfigure.exclude` để tắt cả nhóm. Bị trừ điểm: chỉ biết tắt bằng `exclude` mà không biết hệ quả mất mặc định.
:::

## Key takeaways

- Auto-configuration là các `@Configuration` có điều kiện, nạp từ file `AutoConfiguration.imports`.
- Bean của bạn được xét trước; `@ConditionalOnMissingBean` khiến Boot lùi lại khi bạn tự khai báo.
- Thêm thư viện vào classpath có thể bật tính năng nhờ `@ConditionalOnClass`.
- Xem lý do bật/tắt bằng `--debug` hoặc `/actuator/conditions`.
- Ưu tiên property và customizer; tự tạo bean thay thế sẽ làm mất các mặc định của Boot.
- Starter nội bộ: luôn có `@ConditionalOnMissingBean`, không dùng component scan trong auto-configuration.
