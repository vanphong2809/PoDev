---
id: art-spring-boot-autoconfiguration
slug: spring-boot-autoconfiguration
title: "Auto-configuration của Spring Boot: @Conditional, báo cáo điều kiện và ghi đè bean"
summary: "Cơ chế auto-configuration của Spring Boot 3: AutoConfiguration.imports, @ConditionalOn..., vì sao bean của bạn thắng và làm Boot back off mất mặc định, đọc --debug report, viết và test starter nội bộ."
topic: spring
subtopic: "Spring Boot"
level: intermediate
readTimeMin: 18
tags: [spring-boot, auto-configuration, conditional, starter, conditions-report]
updatedAt: 2026-12-12
relatedQuestions: [q-spring-14, q-spring-15]
relatedArticles: [spring-boot-basics, spring-aop-proxy, spring-application-context-internals, spring-cloud-microservices, spring-boot-3-migration]
---

Chỉ cần thêm `spring-boot-starter-data-jpa` và một dòng `spring.datasource.url`, Spring Boot lập tức dựng đủ `DataSource`, HikariCP, `EntityManagerFactory` và `TransactionManager`. Đằng sau cảm giác "phép màu" ấy thực chất là vài trăm class `@Configuration` bình thường gắn điều kiện `@Conditional...`. Hiểu đúng thứ tự đánh giá điều kiện giúp bạn tránh cảnh tự khai báo `new ObjectMapper()` làm mất sạch cấu hình ngày giờ mặc định, biết cách tắt một tính năng bị thư viện kéo vào ngoài ý muốn, và tự viết starter nội bộ chuẩn Spring Boot 3.

*(Đã biết khái niệm `@ConditionalOnClass`? Bạn có thể nhảy thẳng tới Mục 2.2–3 để xem bảng các bean dễ mất mặc định khi back off, đọc conditions report, viết và test starter với `ApplicationContextRunner` + `FilteredClassLoader`.)*

## 1. Tổng quan: bài toán và bản chất của auto-configuration

### 1.1 Vấn đề thực tế trên dự án

Ba sự cố thực tế tại **ShopNow** giải thích vì sao kỹ sư Spring Boot không thể coi auto-configuration là hộp đen:

- **Thư viện gián tiếp tự bật health check Redis:** Đội thêm một thư viện nội bộ nhỏ vào `order-service`; thư viện đó kéo theo `spring-data-redis`. Lần deploy tiếp theo, service tự kết nối tới `localhost:6379` và readiness probe báo `DOWN` dù `order-service` không hề dùng Redis.
- **Tự tạo `ObjectMapper` làm vỡ định dạng ngày toàn API:** Muốn thêm serializer cho `Money`, một dev viết `@Bean ObjectMapper objectMapper() { return new ObjectMapper(); }`. Kết quả là toàn bộ `LocalDate`/`Instant` bỗng biến thành mảng số timestamp vì cấu hình mặc định của Boot biến mất.
- **Chuẩn hoá client nội bộ cho 20 service:** Đội nền tảng muốn mỗi service chỉ cần thêm một dependency `shopnow-auth-spring-boot-starter` là tự có sẵn bean `AuthClient` nhưng vẫn cho phép từng service ghi đè khi cần.

### 1.2 Auto-configuration là gì và đứng ở đâu

**Auto-configuration** là cơ chế Spring Boot nạp các class cấu hình gắn `@AutoConfiguration` (có từ **Spring Boot 2.7**) kèm điều kiện `@Conditional...` từ file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` trong các jar. Từ **Spring Boot 3.0**, cách đăng ký cũ qua `META-INF/spring.factories` đã bị loại bỏ hoàn toàn cho auto-configuration.

```text
  Classpath có HikariCP + PostgreSQL driver?  --có-->  \
  Bạn đã tự khai báo bean DataSource chưa?    --chưa-> -> Boot tạo DataSource
  Có property spring.datasource.url?          --có-->  /  từ spring.datasource.*
```

Mô hình tư duy then chốt: **auto-configuration = "mặc định của Boot, trừ khi bạn đã khai báo"**. Mọi bean người dùng định nghĩa luôn được xử lý **trước**; khi auto-configuration thấy đã có bean của bạn, nó tự động **back off** (lùi lại). Cơ chế này phục vụ ba mục đích chính: dựng nhanh hạ tầng chuẩn (Web, JPA, Jackson, Kafka, Actuator), cho phép ghi đè từng phần, và đóng gói chuẩn hoá nội bộ qua custom starter.

## 2. Kiến trúc và cơ chế hoạt động

Bảng dưới tóm tắt các annotation điều kiện cốt lõi trong Spring Boot 3.x:

| Annotation | Thoả điều kiện khi | Ghi chú quan trọng |
|---|---|---|
| `@ConditionalOnClass` / `OnMissingClass` | Class có / không có trong classpath | Được lọc trước lúc startup qua file metadata, không cần nạp class |
| `@ConditionalOnMissingBean` | Container **chưa** có bean khớp kiểu/tên/annotation | Nền tảng cơ chế **back off**; chỉ đáng tin trong auto-configuration |
| `@ConditionalOnBean` | Container **đã** có bean phù hợp | Phụ thuộc thứ tự xử lý; kết hợp `@AutoConfiguration(after = ...)` |
| `@ConditionalOnSingleCandidate` | Có đúng 1 bean, hoặc nhiều bean nhưng 1 bean là `@Primary` | Ví dụ `JdbcTemplateAutoConfiguration` yêu cầu 1 `DataSource` duy nhất |
| `@ConditionalOnProperty` | Property có giá trị chỉ định | Hỗ trợ `matchIfMissing = true` để bật mặc định |
| `@ConditionalOnWebApplication` | Là ứng dụng web (SERVLET hoặc REACTIVE) | Dùng cho Spring MVC / WebFlux auto-config |
| `@ConditionalOnResource` | Có file tài nguyên trong classpath | Ví dụ kiểm tra file cấu hình cache |
| `@ConditionalOnThreading` | Đang dùng `VIRTUAL` hoặc `PLATFORM` thread | Có từ **Spring Boot 3.2+** |

### 2.1 Quy trình 5 bước nạp và đánh giá điều kiện

Khi ứng dụng mang `@SpringBootApplication` (bên trong có `@EnableAutoConfiguration`) khởi động:

1. **Đăng ký bean của ứng dụng trước:** Spring quét `@ComponentScan` và xử lý toàn bộ `@Configuration` của bạn trước tiên. Đây là lý do bean của bạn luôn "thắng" auto-configuration.
2. **Đọc danh sách `AutoConfiguration.imports`:** Boot gom hàng trăm tên class auto-configuration từ mọi jar trên classpath.
3. **Lọc nhanh bằng metadata tiền biên dịch:** Lúc build, annotation processor của Spring Boot sinh sẵn file `META-INF/spring-autoconfigure-metadata.properties` ghi điều kiện `@ConditionalOnClass`. Nhờ đọc file này trước, Boot loại bỏ đa số auto-configuration không khớp mà **không cần nạp class vào JVM**, giữ thời gian startup thấp.
4. **Đánh giá điều kiện cấp class rồi cấp `@Bean`:** Với các class qua vòng lọc, Boot xét điều kiện trên class rồi xét từng method `@Bean` (thường gắn `@ConditionalOnMissingBean`).
5. **Tôn trọng thứ tự phụ thuộc:** Khai báo `@AutoConfiguration(after = DataSourceAutoConfiguration.class)` đảm bảo `JdbcTemplateAutoConfiguration` chỉ xét sau khi `DataSource` đã có mặt.

```flow
title: Thứ tự đánh giá auto-configuration: vì sao bean của bạn luôn thắng
actors: SpringApplication, User @Config, Metadata Filter, AutoConfig Class
SpringApplication -> User @Config: 1. chạy @ComponentScan & @Configuration của bạn | Đăng ký BeanDefinition của user trước.
User @Config --> SpringApplication: đã đăng ký các bean người dùng
SpringApplication -> Metadata Filter: 2. đọc AutoConfiguration.imports + metadata.properties | Lọc nhanh @ConditionalOnClass không cần load class.
Metadata Filter --> SpringApplication: giữ lại các AutoConfig khớp classpath
SpringApplication -> AutoConfig Class: 3. xét điều kiện theo thứ tự @AutoConfiguration(after=...)
AutoConfig Class -> AutoConfig Class: 4. kiểm tra @ConditionalOnMissingBean | Đã có bean của user? -> BACK OFF; chưa có? -> tạo bean mặc định.
AutoConfig Class --> SpringApplication: hoàn tất đăng ký bean hạ tầng
note SpringApplication: Ghi toàn bộ lý do khớp/không khớp vào ConditionEvaluationReport (--debug)
```

Minh hoạ rút gọn của `JdbcTemplateAutoConfiguration` cho thấy cách các điều kiện xếp chồng:

```java
@AutoConfiguration(after = DataSourceAutoConfiguration.class)
@ConditionalOnClass({ DataSource.class, JdbcTemplate.class })
@ConditionalOnSingleCandidate(DataSource.class)
public class JdbcTemplateAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(JdbcOperations.class)
    JdbcTemplate jdbcTemplate(DataSource dataSource, JdbcProperties properties) {
        return new JdbcTemplate(dataSource);
    }
}
```

### 2.2 Cơ chế Back Off và cái giá khi tự khai báo bean thay thế

Khi bạn tự tạo bean `ObjectMapper` bằng `new ObjectMapper()`, `JacksonAutoConfiguration` thấy điều kiện `@ConditionalOnMissingBean(ObjectMapper.class)` không còn thoả nên **lùi lại hoàn toàn**. Toàn bộ module Java Time (`LocalDate`, `Instant`), các thuộc tính `spring.jackson.*` và module Jackson khác trên classpath mà Boot vốn tự gắn vào builder đều biến mất theo.

```flow
title: So sánh tự tạo ObjectMapper (mất mặc định) vs dùng Customizer (giữ mặc định)
actors: User Config, JacksonAutoConfig, JacksonBuilder, ObjectMapper Bean
note: Cách SAI: tự khai báo @Bean new ObjectMapper()
User Config -> ObjectMapper Bean: tạo new ObjectMapper() trống
JacksonAutoConfig -> JacksonAutoConfig: @ConditionalOnMissingBean(ObjectMapper) = FALSE | Back off hoàn toàn -> mất Java Time & spring.jackson.*!
note: Cách ĐÚNG: khai báo @Bean Jackson2ObjectMapperBuilderCustomizer
User Config -> JacksonBuilder: đăng ký customizer thêm MoneySerializer
JacksonAutoConfig -> JacksonBuilder: áp dụng Java Time + spring.jackson.* + mọi Customizer
JacksonBuilder --> ObjectMapper Bean: tạo ObjectMapper đầy đủ mặc định + MoneySerializer
```

Cơ chế lùi lại này ảnh hưởng rất nhiều thành phần lõi khác:

| Bạn tự khai báo `@Bean` | Auto-configuration lùi lại | Rủi ro mất cấu hình nếu không cẩn thận |
|---|---|---|
| `ObjectMapper` | `JacksonAutoConfiguration` | Mất module Java Time và toàn bộ `spring.jackson.*` |
| `DataSource` | `DataSourceAutoConfiguration` | Mất cấu hình HikariCP `spring.datasource.hikari.*` và metric pool |
| `SecurityFilterChain` | `SpringBootWebSecurityConfiguration` | Mất mọi rule mặc định; chỉ còn đúng cấu hình bạn viết |
| `RestTemplate` (`new`) | Bỏ qua `RestTemplateBuilder` | Mất converter, timeout, metric và Micrometer tracing của Boot |
| `Executor` riêng | Executor mặc định của `@Async` | Mất `spring.task.execution.*` và tích hợp virtual thread tự động |

Quy tắc thực chiến: muốn **chỉnh thêm**, dùng property hoặc **Customizer** (`Jackson2ObjectMapperBuilderCustomizer`, `RestClientCustomizer`, `HibernatePropertiesCustomizer`); nếu buộc phải tự tạo bean, hãy khởi tạo từ **Builder** do Boot tiêm sẵn (`Jackson2ObjectMapperBuilder`, `RestClient.Builder`, `DataSourceBuilder`).

### 2.3 Ba chi tiết dễ gây bất ngờ khi vận hành và nâng cấp

- **Dependency gián tiếp bật cả nhóm tính năng:** chỉ cần một thư viện con kéo `spring-data-redis` vào classpath, `@ConditionalOnClass(RedisOperations.class)` lập tức thoả → Boot tạo `RedisConnectionFactory` trỏ `localhost:6379` → `RedisHealthIndicator` báo lỗi health check.
- **`@ConditionalOnBean` / `@ConditionalOnMissingBean` không đáng tin trong `@Configuration` của ứng dụng:** điều kiện được đánh giá đúng tại thời điểm class cấu hình đó được đọc. Trong `@Configuration` thường của bạn, auto-configuration chưa chạy và thứ tự quét giữa các class của bạn không được đảm bảo, nên `@ConditionalOnBean` dễ đánh giá sai thành `false`.
- **Nâng cấp lên Spring Boot 3:** thư viện nội bộ cũ vẫn khai báo auto-configuration trong `META-INF/spring.factories` sẽ **âm thầm bị bỏ qua** mà không ném lỗi nào — bắt buộc chuyển sang `AutoConfiguration.imports`.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Đọc Conditions Evaluation Report (`--debug` và `/actuator/conditions`)

Khi không rõ vì sao một bean tự mọc ra hoặc biến mất, khởi động với `--debug` (hoặc `debug=true`), hoặc gọi `/actuator/conditions` trên ứng dụng đang chạy:

```bash
java -jar target/order-service.jar --debug
```

Đọc hai nhóm chính trong báo cáo:

```text
Positive matches:
   DataSourceAutoConfiguration matched:
      - @ConditionalOnClass found required classes 'javax.sql.DataSource'
   RedisAutoConfiguration matched:
      - @ConditionalOnClass found 'o.s.d.redis.core.RedisOperations'

Negative matches:
   JacksonAutoConfiguration.JacksonObjectMapperConfiguration:
      Did not match:
         - @ConditionalOnMissingBean found beans 'objectMapper'
```

`Positive matches` chỉ đích danh `RedisAutoConfiguration` bật do tìm thấy class Redis; `Negative matches` cho thấy `JacksonAutoConfiguration` đã back off vì tìm thấy bean `objectMapper` của bạn.

### 3.2 Loại bỏ tính năng thừa và tuỳ biến giữ nguyên mặc định

Để xử lý sự cố Redis bị kéo vào ngoài ý muốn, cách tốt nhất là chạy `mvn dependency:tree` để loại dependency thừa bằng `<exclusions>`. Nếu buộc phải giữ jar đó trên classpath, tắt nhóm auto-configuration tương ứng bằng `spring.autoconfigure.exclude` (tương đương `@SpringBootApplication(exclude = ...)`):

```yaml
spring:
  autoconfigure:
    exclude:
      - org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration
      - org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration
  jackson:
    serialization:
      write-dates-as-timestamps: false
    time-zone: Asia/Ho_Chi_Minh
    default-property-inclusion: non_null
```

Khi property chưa đủ (ví dụ thêm serializer cho value object `Money`), đăng ký **Customizer** thay vì khai báo lại `ObjectMapper`:

```java
@Configuration(proxyBeanMethods = false)
public class JacksonConfig {

    @Bean
    Jackson2ObjectMapperBuilderCustomizer moneyFormatCustomizer() {
        return builder -> builder.serializerByType(Money.class, new MoneySerializer());
    }
}
```

### 3.3 Viết starter nội bộ chuẩn Spring Boot 3

Starter `shopnow-auth-spring-boot-starter` gồm một class `@AutoConfiguration` đặt ở **package riêng** (nằm ngoài vùng component scan của các service dùng nó), không dùng `@ComponentScan`, mọi `@Bean` đều có `@ConditionalOnMissingBean`:

```java
@AutoConfiguration
@ConditionalOnClass(AuthClient.class)
@EnableConfigurationProperties(AuthClientProperties.class)
public class AuthClientAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "shopnow.auth", name = "enabled", matchIfMissing = true)
    AuthClient authClient(AuthClientProperties props, RestClient.Builder builder) {
        return new AuthClient(builder.baseUrl(props.baseUrl()).build(), props.timeout());
    }
}
```

Đăng ký tên đầy đủ của class vào file imports (mỗi dòng một class):

```text
# src/main/resources/META-INF/spring/
#   org.springframework.boot.autoconfigure.AutoConfiguration.imports
com.shopnow.auth.autoconfigure.AuthClientAutoConfiguration
```

### 3.4 Test starter toàn diện bằng `ApplicationContextRunner` và `FilteredClassLoader`

Starter dùng chung cho hàng chục service bắt buộc phải test đủ 4 kịch bản (tạo mặc định, back off khi user tự khai báo, tắt bằng property, bỏ qua khi thiếu thư viện trên classpath). Toàn bộ 4 test dưới chạy trong chưa đầy 1 giây:

```java
class AuthClientAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    RestClientAutoConfiguration.class,
                    AuthClientAutoConfiguration.class))
            .withPropertyValues("shopnow.auth.base-url=https://auth.internal");

    @Test
    void createsClientByDefault() {
        runner.run(ctx -> assertThat(ctx).hasSingleBean(AuthClient.class));
    }

    @Test
    void backsOffWhenServiceDefinesCustomBean() {
        runner.withBean("customAuthClient", AuthClient.class, () -> mock(AuthClient.class))
                .run(ctx -> assertThat(ctx)
                        .hasSingleBean(AuthClient.class)
                        .hasBean("customAuthClient"));
    }

    @Test
    void disablesViaProperty() {
        runner.withPropertyValues("shopnow.auth.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(AuthClient.class));
    }

    @Test
    void skipsWhenAuthClientNotOnClasspath() {
        runner.withClassLoader(new FilteredClassLoader(AuthClient.class))
                .run(ctx -> assertThat(ctx).doesNotHaveBean(AuthClient.class));
    }
}
```

Lưu ý dùng `AutoConfigurations.of(...)` (để chạy đúng ngữ nghĩa và thứ tự auto-configuration, khác với `withUserConfiguration(...)`) và `FilteredClassLoader` để giả lập thiếu dependency mà không phải tách project test riêng.

### 3.5 Đừng đổ oan cho auto-configuration khi startup chậm

Nếu service khởi động mất 14 giây, đừng vội đi exclude hàng loạt auto-configuration bằng cảm tính. Hãy đo bằng `BufferingApplicationStartup` + `POST /actuator/startup` ở môi trường kiểm tra (như hướng dẫn trong [Bên trong ApplicationContext](spring-application-context-internals)). Thực tế ở ShopNow (số liệu minh hoạ): nạp cache trong constructor `productCatalog` tốn 4,2 giây và Hibernate `ddl-auto=validate` trên 180 bảng tốn 3,1 giây, trong khi toàn bộ auto-configuration cộng lại chưa tới 2 giây.

## 4. Bẫy thường gặp và sự cố

### 4.1 Tính năng tự bật ngoài ý muốn do dependency gián tiếp

- **Triệu chứng:** Readiness/health check báo `DOWN` vì kết nối tới `localhost:6379` (Redis) hoặc `localhost:27017` (MongoDB) dù service không dùng.
- **Nguyên nhân:** Một thư viện nội bộ hoặc starter bên thứ ba kéo gián tiếp jar khách hàng vào classpath khiến `@ConditionalOnClass` thoả.
- **Cách phát hiện:** Chạy `--debug` xem mục `Positive matches` để biết auto-configuration nào vừa bật, rồi chạy `mvn dependency:tree` truy ra artifact kéo nó vào.
- **Cách sửa:** Dùng `<exclusions>` trong `pom.xml` loại bỏ dependency thừa; nếu bắt buộc giữ jar thì thêm vào `spring.autoconfigure.exclude`.

### 4.2 Tự khai báo `@Bean` làm Boot back off và mất cấu hình mặc định

- **Triệu chứng:** Sau khi tự tạo `ObjectMapper`, `DataSource` hay `RestTemplate`, định dạng ngày JSON vỡ, metric HikariCP biến mất hoặc Micrometer trace không còn truyền qua HTTP header.
- **Nguyên nhân:** Bean của bạn kích hoạt `@ConditionalOnMissingBean` làm auto-configuration lùi lại toàn bộ.
- **Cách phát hiện:** Xem mục `Negative matches` trong conditions report thấy dòng `@ConditionalOnMissingBean found beans '...'`.
- **Cách sửa:** Chuyển sang cấu hình property hoặc khai báo `...Customizer`; nếu buộc phải tạo mới thì tiêm Builder do Boot cung cấp (`RestClient.Builder`, `Jackson2ObjectMapperBuilder`).

### 4.3 Đặt `@ConditionalOnBean` / `@ConditionalOnMissingBean` trong `@Configuration` thường

- **Triệu chứng:** `@ConditionalOnBean(DataSource.class)` trong class `@Configuration` của ứng dụng luôn trả `false` dù `DataSource` chắc chắn có tồn tại lúc chạy.
- **Nguyên nhân:** `@Configuration` của ứng dụng được đánh giá **trước** auto-configuration (khi `DataSourceAutoConfiguration` chưa đăng ký bean), và thứ tự giữa các class `@Configuration` của user không cố định.
- **Cách phát hiện:** Conditions report ghi `did not find any beans of type javax.sql.DataSource` ngay cả khi `/actuator/beans` vẫn hiển thị `dataSource`.
- **Cách sửa:** Chỉ dùng `@ConditionalOnBean` / `@ConditionalOnMissingBean` bên trong class `@AutoConfiguration` (kèm `after = ...`); trong code ứng dụng hãy dùng `@ConditionalOnProperty` hoặc `@Profile`.

### 4.4 Component scan quét nhầm auto-configuration hoặc sót `spring.factories` khi lên Boot 3

- **Triệu chứng:** Service không thể ghi đè bean của starter nội bộ; hoặc sau khi nâng lên Spring Boot 3, toàn bộ bean của starter nội bộ biến mất không có lỗi nào.
- **Nguyên nhân:** Class `@AutoConfiguration` nằm chung package gốc `com.shopnow` nên bị `@ComponentScan` quét sớm như `@Configuration` thường (làm hỏng thứ tự `@ConditionalOnMissingBean`); hoặc starter vẫn đăng ký qua `META-INF/spring.factories` thay vì `AutoConfiguration.imports`.
- **Cách phát hiện:** Kiểm tra package của class auto-configuration so với package chứa `@SpringBootApplication`, và kiểm tra file trong `META-INF/spring/` của jar starter.
- **Cách sửa:** Đặt mọi class auto-configuration ở package tách biệt (ví dụ `com.shopnow.platform.auth.autoconfigure`), chỉ đăng ký qua `AutoConfiguration.imports`, và viết test `ApplicationContextRunner` kiểm tra cả kịch bản back off.

:::pitfall Component scan quét trúng class `@AutoConfiguration`
Nếu class `AuthClientAutoConfiguration` đặt ngay trong package `com.shopnow.order` cùng với `@SpringBootApplication`, Spring xử lý nó **như một cấu hình người dùng** và có thể chạy trước cả `@Configuration` ghi đè của service. Khi đó `@ConditionalOnMissingBean` không còn đáng tin và người dùng không thể thay thế bean của starter.
:::

## 5. Trade-off, so sánh và khi nào không dùng

**So sánh bốn mức độ thay đổi hành vi của Spring Boot:**

| Cách thay đổi | Giữ mặc định của Boot? | Độ phức tạp | Khi nào chọn |
|---|---|---|---|
| **Property** (`spring.jackson.*`, `spring.datasource.hikari.*`) | Có (100%) | Thấp nhất | Luôn thử đầu tiên nếu Boot có sẵn property |
| **Customizer / Builder** (`Jackson2ObjectMapperBuilderCustomizer`, `RestClient.Builder`) | Có | Thấp | Cần viết code Java để bổ sung tuỳ chỉnh nhỏ |
| **Tự khai báo `@Bean`** | **Không** (Boot back off) | Trung bình | Thật sự muốn tự kiểm soát 100% bean đó |
| **`spring.autoconfigure.exclude`** | **Không** (tắt cả nhóm) | Thấp | Không dùng công nghệ đó nhưng không bỏ được jar khỏi classpath |

**Khi nào KHÔNG nên tự viết starter nội bộ:**

- **Chỉ có 1–2 service sử dụng:** viết thẳng một class `@Configuration` trong chính service đó nhanh và minh bạch hơn nhiều so với duy trì một repo thư viện riêng.
- **Không có đội ngũ nhận trách nhiệm bảo trì và nâng cấp theo Spring Boot:** một starter nội bộ bị bỏ rơi sẽ trở thành nút thắt chặn toàn bộ 30 service nâng cấp từ Boot 3.x lên bản mới hơn.

```text
Muốn đổi hành vi một bean do Spring Boot tạo?
  ├─ Có sẵn property (spring.*)?             -> Sửa trong application.yml
  ├─ Chỉ cần thêm/chỉnh một phần?            -> Dùng ...Customizer hoặc Builder của Boot
  ├─ Muốn thay thế 100% logic tạo bean?      -> Tự khai báo @Bean (chấp nhận Boot back off)
  └─ Không dùng công nghệ bị kéo vào?        -> Loại dependency ở pom.xml, hoặc autoconfigure.exclude

Cân nhắc viết custom starter nội bộ?
  ├─ >= 5 service dùng chung + có team duy trì -> Viết starter (@AutoConfiguration + imports + test)
  └─ Chỉ 1–2 service hoặc không ai maintain    -> Giữ @Configuration ngay trong từng service
```

## 6. Checklist áp dụng và Review PR

- **PR có tự khai báo `@Bean ObjectMapper`, `DataSource`, `RestTemplate` bằng `new` không?** Hỏi ngay xem property hoặc `...Customizer` / Builder của Boot có đủ không để tránh mất mặc định.
- **Có dùng `@ConditionalOnBean` / `@ConditionalOnMissingBean` trong `@Configuration` của ứng dụng không?** Yêu cầu bỏ hoặc chuyển sang `@ConditionalOnProperty` / `@Profile`.
- **Nếu PR thêm `spring.autoconfigure.exclude`, đã chạy `mvn dependency:tree` xem có loại được dependency thừa tận gốc chưa?**
- **Với PR viết starter nội bộ: class `@AutoConfiguration` có nằm ở package riêng (ngoài `@ComponentScan`), không chứa `@ComponentScan`, có `@ConditionalOnMissingBean` và đăng ký đúng file `AutoConfiguration.imports` không?**
- **Starter mới có bộ test `ApplicationContextRunner` phủ đủ 4 trường hợp (mặc định, back off, tắt property, `FilteredClassLoader`) chưa?**

## 7. Góc phỏng vấn

:::interview "Auto-configuration của Spring Boot hoạt động thế nào? Vai trò của các annotation `@Conditional...`?"
- `@EnableAutoConfiguration` (nằm trong `@SpringBootApplication`) đọc danh sách các class `@AutoConfiguration` từ file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` trong các jar (từ Boot 2.7; Boot 3 bỏ đăng ký auto-config qua `spring.factories`).
- Boot lọc nhanh các class không thoả `@ConditionalOnClass` nhờ file metadata tiền biên dịch `spring-autoconfigure-metadata.properties` mà không cần nạp class vào JVM.
- Mỗi class là một `@Configuration` gắn điều kiện (`@ConditionalOnClass`, `@ConditionalOnMissingBean`, `@ConditionalOnProperty`, `@ConditionalOnSingleCandidate`...) và khai báo thứ tự bằng `@AutoConfiguration(after = ...)`.
- **Vì sao bean của người dùng luôn thắng:** Spring xử lý `@ComponentScan` và `@Configuration` của ứng dụng **trước** rồi mới xét auto-configuration; khi thấy bạn đã khai báo bean cùng kiểu, điều kiện `@ConditionalOnMissingBean` không thoả nên Boot tự **back off**.

**Follow-up hay gặp:**
- *"Nếu viết một starter nội bộ cho công ty trên Spring Boot 3, bạn cần đảm bảo những nguyên tắc nào?"* → Đặt `@AutoConfiguration` ở package riêng để tránh bị `@ComponentScan` quét sớm, tuyệt đối không dùng `@ComponentScan` bên trong starter, gắn `@ConditionalOnMissingBean` cho mọi `@Bean` để service ghi đè được, đăng ký qua `AutoConfiguration.imports`, và viết test đủ kịch bản bằng `ApplicationContextRunner` + `FilteredClassLoader`.
- *"Thêm một thư viện có vẻ không liên quan vào `pom.xml` vì sao có thể làm ứng dụng lỗi health check lúc startup?"* → Thư viện đó kéo gián tiếp dependency (như `spring-data-redis`) làm thoả `@ConditionalOnClass`, kích hoạt `RedisAutoConfiguration` và `RedisHealthIndicator` cố kết nối tới `localhost:6379`.

**Bị trừ điểm:** nói Spring Boot quét mọi class trong classpath để đoán cấu hình, hoặc không biết Boot 3 đã bỏ `spring.factories` cho auto-configuration.
:::

:::interview "Làm sao biết auto-configuration nào được bật/tắt, và ghi đè một bean do Boot tạo ra sao cho an toàn?"
- **Chẩn đoán:** chạy ứng dụng với `--debug` (hoặc `debug=true`) để xem **Conditions Evaluation Report** gồm `Positive matches` (bật vì điều kiện nào) và `Negative matches` (tắt vì thiếu class, đã có bean hay property sai), hoặc xem trực tiếp trên `/actuator/conditions`.
- **Ghi đè theo thứ tự ưu tiên từ an toàn nhất:**
  1. **Property** (`spring.jackson.*`, `spring.datasource.hikari.*`) — giữ toàn bộ mặc định.
  2. **Customizer / Builder** (`Jackson2ObjectMapperBuilderCustomizer`, `RestClientCustomizer`, `RestClient.Builder`) — bổ sung tuỳ biến mà không làm Boot back off.
  3. **Tự khai báo `@Bean`** — Boot lùi lại hoàn toàn, chỉ dùng khi muốn thay thế 100%.
  4. **`spring.autoconfigure.exclude`** (hoặc loại dependency thừa qua `mvn dependency:tree`) — tắt hẳn cả nhóm auto-configuration.

**Follow-up hay gặp:**
- *"Vì sao tự khai báo `@Bean ObjectMapper` bằng `new ObjectMapper()` hay làm API trả ngày sai định dạng?"* → Vì `JacksonAutoConfiguration` back off toàn bộ, khiến ứng dụng mất luôn module Java Time (`LocalDate`/`Instant`) và toàn bộ cấu hình `spring.jackson.*` mà Boot tự gắn sẵn.
- *"`@ConditionalOnBean` đặt trong `@Configuration` thường của ứng dụng có vấn đề gì?"* → Nó chỉ thấy các bean đã được đăng ký trước thời điểm class đó được xử lý — lúc ấy auto-configuration chưa chạy và thứ tự quét class của người dùng không đảm bảo, nên kết quả thường sai hoặc không ổn định.

**Bị trừ điểm:** chỉ biết tắt bằng `exclude` mà không biết property/customizer, hoặc không nhận ra tự tạo bean sẽ làm mất các tuỳ chỉnh mặc định của Boot.
:::

## Key takeaways

- Auto-configuration là các class `@AutoConfiguration` có điều kiện, nạp từ `AutoConfiguration.imports` (Boot 3 đã bỏ `spring.factories` cho mục đích này).
- Bean của ứng dụng luôn được đăng ký trước nên `@ConditionalOnMissingBean` khiến Boot tự back off khi bạn khai báo bean thay thế.
- Ưu tiên tuỳ biến theo thứ tự: property → Customizer/Builder → tự khai báo `@Bean` → `spring.autoconfigure.exclude` (kèm rà `mvn dependency:tree`).
- Xem lý do bật/tắt của mọi auto-configuration bằng `--debug` hoặc `/actuator/conditions`; không đổ oan cho auto-config trước khi đo bằng `/actuator/startup`.
- Chỉ dùng `@ConditionalOnBean`/`@ConditionalOnMissingBean` trong auto-configuration, không đặt trong `@Configuration` thường của ứng dụng.
- Starter nội bộ phải ở package riêng ngoài vùng `@ComponentScan`, luôn gắn `@ConditionalOnMissingBean` và test bằng `ApplicationContextRunner` + `FilteredClassLoader`.
