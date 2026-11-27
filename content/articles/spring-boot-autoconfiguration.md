---
id: art-spring-boot-autoconfiguration
slug: spring-boot-autoconfiguration
title: "Auto-configuration của Spring Boot: @Conditional, báo cáo điều kiện và ghi đè bean"
summary: "Spring Boot quyết định tự tạo bean nào bằng cách nào, các annotation @Conditional hoạt động ra sao, cách xem vì sao một auto-configuration bật hay tắt, ghi đè hoặc loại bỏ nó, và tự viết starter."
topic: spring
subtopic: "Spring Boot"
level: intermediate
readTimeMin: 20
tags: [spring-boot, auto-configuration, conditional, starter, conditions-report]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-14, q-spring-15]
relatedArticles: [spring-boot-basics, spring-aop-proxy, spring-application-context-internals, spring-cloud-microservices, spring-boot-3-migration]
---

Thêm `spring-boot-starter-data-jpa` và một dòng `spring.datasource.url` là có ngay `DataSource`, connection pool, `EntityManagerFactory`, transaction manager. Không có phép màu nào ở đây. Đó là vài trăm class cấu hình bình thường, mỗi class kèm một điều kiện "chỉ áp dụng khi...".

Hiểu cơ chế này giúp bạn trả lời ba câu hỏi: vì sao một bean tự xuất hiện, vì sao bean của bạn thay thế được bean của Boot, và lỗi khởi động liên quan tới cấu hình tự động nghĩa là gì.

## 1. Tổng quan: auto-configuration là gì và tại sao cần

Mục này trả lời hai câu hỏi: auto-configuration giải quyết vấn đề gì, và nó dựa vào đâu để quyết định tạo bean.

### 1.1 Vấn đề cần giải quyết

Ba tình huống ở **ShopNow** khiến đội phải tìm hiểu auto-configuration:

- **Thư viện kéo theo tính năng không mong muốn.** Đội thêm thư viện Redis vào order service chỉ để dùng một tiện ích nhỏ. Lần khởi động sau, ứng dụng **cố kết nối tới Redis** và health check báo lỗi, dù không ai cấu hình Redis.
- **Thay một bean làm mất cấu hình mặc định.** Đội muốn `ObjectMapper` dùng định dạng ngày riêng, nên tự tạo bean `ObjectMapper`. Kết quả là **một số cấu hình mặc định của Boot biến mất** (ví dụ module Java Time), và API trả ngày sai định dạng.
- **Muốn chuẩn hoá giữa các service.** Đội nền tảng muốn mọi service tự có client gọi dịch vụ xác thực nội bộ, chỉ bằng cách thêm một dependency. Tức là làm giống cách các starter của Spring hoạt động.

### 1.2 Auto-configuration là gì

**Auto-configuration** là cơ chế Spring Boot tự đăng ký các class cấu hình (`@Configuration`) **có điều kiện**. Mỗi class chỉ được áp dụng khi mọi điều kiện của nó đều thoả. Ví dụ, class cấu hình `DataSource` có các điều kiện như:

- có class `DataSource` trong classpath;
- người dùng **chưa** tự khai báo bean `DataSource`;
- property `spring.datasource.url` có giá trị.

Danh sách các class auto-configuration được khai báo trong file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`, nằm bên trong các jar. File này có từ Spring Boot 2.7; Boot 3 bỏ hẳn cách khai báo cũ qua `spring.factories`.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một khách sạn chuẩn bị phòng theo một danh sách quy tắc:

- nếu khách đặt phòng gia đình thì kê thêm giường phụ;
- nếu khách mang thú cưng thì đặt bát nước;
- nếu khách đã tự mang gối thì **không** đặt gối của khách sạn.

Khách sạn đọc thông tin đặt phòng, rồi chỉ chuẩn bị những gì phù hợp, và luôn nhường chỗ cho đồ khách tự mang. Với Boot, "thông tin đặt phòng" là classpath và cấu hình của bạn; "đồ khách tự mang" là bean bạn tự khai báo.

Phép so sánh còn thiếu một điểm: "thông tin đặt phòng" của Boot chủ yếu là **thư viện nào có mặt trong classpath**. Vì vậy chỉ cần thêm một dependency là có thể bật cả một nhóm cấu hình.

```text
 Classpath có HikariCP + driver PostgreSQL?   --có-->   \
 Người dùng đã tự khai báo DataSource chưa?   --chưa--> -> tạo DataSource từ spring.datasource.*
 Có spring.datasource.url?                    --có-->   /
```

### 1.3 Dùng để làm gì

- **Dựng nhanh hạ tầng chuẩn:** web server, `DataSource`, JPA, Jackson, Kafka, Redis, Actuator.
- **Ghi đè có chọn lọc:** bạn tự khai báo một bean, Boot lùi lại và dùng bean của bạn.
- **Chuẩn hoá trong công ty:** viết starter nội bộ cho logging, tracing, hay client gọi các dịch vụ dùng chung.

### 1.4 Vì sao chọn auto-configuration (và khi nào không)

| Cách cấu hình hạ tầng | Ưu điểm | Nhược điểm |
|---|---|---|
| Tự viết mọi `@Bean` | Thấy rõ mọi thứ | Nhiều code, dễ sai, khó nâng cấp |
| **Auto-configuration** | Mặc định hợp lý, ghi đè từng phần | Hành vi phụ thuộc classpath, cần biết cách điều tra |
| Starter nội bộ | Mọi service giống nhau | Phải bảo trì như một thư viện |

**Khi nào nên tắt một auto-configuration:**

- Thư viện có mặt trong classpath nhưng bạn không dùng tính năng đó, như ví dụ Redis ở trên.
- Bạn thay thế hoàn toàn bằng cấu hình của riêng mình.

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

**Mô hình tư duy:** auto-configuration nghĩa là **"mặc định của Boot, trừ khi bạn đã có"**. Bean của bạn luôn được xét trước, và phần lớn bean của Boot có `@ConditionalOnMissingBean`.

Vì vậy, khi muốn đổi hành vi của Boot, câu hỏi đầu tiên là: bạn muốn **chỉnh** bean của Boot (dùng property hoặc customizer), hay **thay** hẳn nó (tự khai báo bean)? Hai lựa chọn này cho kết quả rất khác nhau, như mục 3.3 sẽ cho thấy.

## 3. Cơ chế hoạt động

Mục này đi theo những gì xảy ra với auto-configuration khi order service khởi động.

### 3.1 Nạp và đánh giá

Quá trình gồm năm bước:

1. **Nạp danh sách.** `@EnableAutoConfiguration` (nằm sẵn trong `@SpringBootApplication`) yêu cầu Boot đọc mọi file `AutoConfiguration.imports` trong classpath. Kết quả là danh sách vài trăm class.
2. **Xử lý bean của bạn trước.** Boot đăng ký bean từ component scan và từ các `@Configuration` của bạn trước, rồi mới tới auto-configuration. Chính thứ tự này là lý do bean của bạn "thắng".
3. **Xét điều kiện ở cấp class.** Với mỗi class auto-configuration, Boot kiểm tra các điều kiện đặt trên class trước, ví dụ `@ConditionalOnClass(DataSource.class)`. Không thoả thì bỏ qua cả class. Kiểm tra này rất rẻ vì không cần nạp class đó vào JVM.
4. **Xét điều kiện ở cấp method.** Nếu class thoả, Boot xét tiếp từng method `@Bean` bên trong, mỗi method có điều kiện riêng (thường là `@ConditionalOnMissingBean`).
5. **Tôn trọng thứ tự giữa các auto-configuration.** Một auto-configuration có thể khai báo phải chạy sau cái khác, ví dụ `@AutoConfiguration(after = DataSourceAutoConfiguration.class)`, vì `JdbcTemplate` cần `DataSource` có trước.

Đoạn dưới đây là phiên bản rút gọn của cách Boot cấu hình `JdbcTemplate`:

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

Đọc từ trên xuống, Boot chỉ tạo `JdbcTemplate` khi đủ cả ba điều kiện:

- classpath có class `JdbcTemplate`;
- có đúng một bean `DataSource`;
- bạn chưa tự tạo bean `JdbcOperations`.

Khi đó, `JdbcTemplate` được tạo với các giá trị lấy từ `spring.jdbc.*`.

#### Ba chi tiết giải thích các hành vi khó hiểu

**Lọc trước khi nạp.** Lúc build, bộ xử lý annotation của Spring Boot sinh ra file `META-INF/spring-autoconfigure-metadata.properties`. File này ghi sẵn điều kiện `@ConditionalOnClass` của từng auto-configuration.

Lúc khởi động, Boot loại được phần lớn trong vài trăm class chỉ bằng cách đọc file này, chưa cần nạp class auto-configuration nào. Đây là lý do có rất nhiều auto-configuration mà thời gian khởi động không tăng tương ứng.

**`@ConditionalOnMissingBean` phụ thuộc thứ tự.** Điều kiện được đánh giá đúng tại thời điểm Boot xử lý class đó. Nó chỉ "thấy" các bean definition đã được đăng ký **trước** thời điểm ấy.

- Trong auto-configuration, điều kiện này đáng tin, vì bean của bạn luôn được đăng ký trước (bước 2).
- Trong `@Configuration` thường của chính bạn, kết quả phụ thuộc thứ tự quét class, nên không đáng tin.

**File đăng ký đã đổi ở Boot 3.** Từ Spring Boot 3.0, auto-configuration chỉ được đăng ký qua file `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`, mỗi dòng một class. Cách cũ qua `spring.factories` không còn được đọc cho mục đích này.

Hệ quả: một thư viện viết cho Boot 2 mà chưa cập nhật sẽ **âm thầm** không tự cấu hình trên Boot 3, không có lỗi nào báo.

#### Các điều kiện hay gặp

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

Điều kiện phổ biến nhất là `@ConditionalOnClass`. Đây là chuỗi sự việc trong tình huống thứ nhất ở mục 1.1:

1. `spring-data-redis` có mặt trong classpath, kể cả khi nó được kéo vào gián tiếp qua một thư viện khác.
2. Điều kiện "có class `RedisConnectionFactory`" vì thế thoả.
3. Boot tạo connection factory với giá trị mặc định `localhost:6379`.
4. Health indicator của Redis bắt đầu kiểm tra kết nối tới địa chỉ đó, thất bại, và báo lỗi.

### 3.3 Vì sao thay bean có thể làm mất mặc định

Boot không tạo một bean `ObjectMapper` trống. Nó tạo bean qua một builder đã áp dụng sẵn nhiều tuỳ chỉnh:

- module Java Time để xử lý `LocalDate`, `Instant`;
- cấu hình từ các thuộc tính `spring.jackson.*`;
- các module Jackson khác tìm thấy trong classpath.

Khi bạn tự khai báo `@Bean ObjectMapper` bằng `new ObjectMapper()`, auto-configuration lùi lại (back off). Cùng với nó, **mọi tuỳ chỉnh trên cũng biến mất**. Đây chính là tình huống thứ hai ở mục 1.1.

Cơ chế lùi lại này áp dụng cho nhiều thành phần khác. Tự khai báo các bean dưới đây đồng nghĩa với **tắt** một phần mặc định của Boot:

| Bạn tự khai báo | Boot lùi lại | Mất gì nếu không cẩn thận |
|---|---|---|
| `ObjectMapper` | `JacksonAutoConfiguration` | Module ngày giờ, mọi `spring.jackson.*` |
| `DataSource` | Pool HikariCP do Boot tạo | Mọi `spring.datasource.hikari.*`, metric của pool |
| `SecurityFilterChain` | Cấu hình bảo mật mặc định | Toàn bộ quy tắc mặc định; chỉ còn những gì bạn viết |
| `RestTemplate` (bằng `new`) | Không dùng `RestTemplateBuilder` | Converter, timeout, metric và tracing do Boot gắn vào builder |
| Bean `Executor` riêng (tuỳ phiên bản Boot: mọi `Executor`, hoặc bean tên `applicationTaskExecutor`) | Executor mặc định của `@Async` | Cấu hình `spring.task.execution.*`, hỗ trợ virtual thread tự động |

**Quy tắc chung:**

- Muốn **thêm** hoặc **chỉnh** một chút: dùng property hoặc customizer.
- Chỉ **thay thế** khi thật sự muốn tự quản lý toàn bộ thành phần đó. Khi ấy, hãy tạo nó từ **builder** do Boot cung cấp (`Jackson2ObjectMapperBuilder`, `RestClient.Builder`, `DataSourceBuilder`) để giữ lại phần đã được cấu hình sẵn.

## 4. Sử dụng trong thực tế

Các đoạn code và lệnh dưới đây xử lý ba tình huống của ShopNow.

### 4.1 Xem báo cáo điều kiện

Chạy ứng dụng với `--debug` (hoặc đặt `debug=true`) để Boot in ra **conditions evaluation report** lúc khởi động. Báo cáo này liệt kê từng auto-configuration và lý do nó được bật hay tắt.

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

Cách đọc báo cáo:

- **Positive matches:** các auto-configuration đã được bật, kèm điều kiện đã thoả. Ở đây `RedisAutoConfiguration` bật vì tìm thấy class Redis, đúng như tình huống thứ nhất.
- **Negative matches:** các auto-configuration bị bỏ qua, kèm điều kiện không thoả.

Trên ứng dụng đang chạy, endpoint Actuator `/actuator/conditions` cho cùng thông tin này.

### 4.2 Loại bỏ một auto-configuration

Order service không dùng Redis, nên loại bỏ cấu hình tự động của nó:

```yaml
spring:
  autoconfigure:
    exclude:
      - org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration
      - org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration
```

Cách viết này tương đương với `@SpringBootApplication(exclude = RedisAutoConfiguration.class)`.

Tốt hơn nữa là sửa tận gốc: chạy `mvn dependency:tree` để tìm thư viện nào kéo `spring-data-redis` vào, rồi loại nó đi nếu không cần.

### 4.3 Tuỳ biến thay vì thay thế

Để đổi định dạng ngày mà vẫn giữ mọi mặc định của Boot, hãy dùng property hoặc customizer, **không** tự tạo `ObjectMapper`. Cách đầu tiên nên thử là property:

```yaml
spring:
  jackson:
    serialization:
      write-dates-as-timestamps: false
    time-zone: Asia/Ho_Chi_Minh
    default-property-inclusion: non_null
```

Khi property không đủ, dùng **customizer**. Customizer là một bean nhỏ mà Boot gọi trong lúc dựng `ObjectMapper` của nó, cho phép bạn thêm cấu hình mà không thay bean:

```java
@Bean
Jackson2ObjectMapperBuilderCustomizer moneyFormat() {
    return builder -> builder.serializerByType(Money.class, new MoneySerializer());   // thêm, không thay
}
```

Kết quả: `ObjectMapper` vẫn do Boot tạo, giữ đủ module Java Time và các thuộc tính `spring.jackson.*`, chỉ có thêm serializer cho `Money`.

Nhiều thành phần khác có customizer tương tự: `RestClientCustomizer`, `WebServerFactoryCustomizer`, `HibernatePropertiesCustomizer`.

### 4.4 Viết starter nội bộ

Đội nền tảng muốn mọi service tự có `AuthClient` ngay khi thêm dependency. Một starter như vậy gồm hai phần: một class auto-configuration, và một file đăng ký.

Class auto-configuration:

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

File đăng ký, mỗi dòng là tên đầy đủ của một class auto-configuration:

```text
# src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports
com.shopnow.auth.autoconfigure.AuthClientAutoConfiguration
```

Giờ mỗi service chỉ cần thêm dependency `shopnow-auth-spring-boot-starter` và đặt `shopnow.auth.base-url`.

Hai nguyên tắc khi viết starter:

- **Luôn có `@ConditionalOnMissingBean`**, để service nào cần cấu hình khác có thể tự khai báo bean và ghi đè.
- **Không dùng component scan trong auto-configuration.** Chỉ khai báo bean tường minh bằng `@Bean` (lý do ở callout cuối mục 5).

### 4.5 Test auto-configuration của starter

Starter được hàng chục service dùng, nên cần test kỹ cả bốn hành vi:

1. Bật khi đủ điều kiện.
2. Lùi lại khi service tự khai báo bean.
3. Tắt được bằng property.
4. Không bật khi thiếu thư viện.

`ApplicationContextRunner` chạy từng trường hợp trong một context nhỏ, không cần khởi động cả ứng dụng:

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

Hai công cụ đáng chú ý trong đoạn test:

- **`AutoConfigurations.of(...)`** xử lý các class như auto-configuration thật, đúng thứ tự và đúng điều kiện. Nó khác với `withUserConfiguration`, vốn dùng cho cấu hình của người dùng.
- **`FilteredClassLoader`** giả vờ một class không có trong classpath. Nhờ vậy bạn kiểm tra được `@ConditionalOnClass` mà không cần dựng một dự án riêng.

Cả bốn test chạy tổng cộng chưa tới một giây.

### 4.6 Đo xem bước nào làm khởi động chậm

Order service khởi động mất 14 giây, và đội nghi auto-configuration là thủ phạm. Thay vì đoán, hãy ghi lại thời gian của từng bước khởi động:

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

Gọi `POST /actuator/startup` (hoặc `GET` nếu muốn xem mà không xoá bộ đệm). Kết quả là danh sách các bước, ví dụ `spring.beans.instantiate`, kèm tên bean và thời gian của từng bước.

Sắp xếp theo thời gian giảm dần, ShopNow thấy (số liệu minh hoạ):

1. **Bean `productCatalog` mất 4,2 giây** vì nạp toàn bộ danh mục ngay trong constructor. Cách sửa: chuyển việc nạp sang `ApplicationReadyEvent` (xem bài Bean scope và vòng đời), và cho readiness probe chờ tới khi nạp xong.
2. **`entityManagerFactory` mất 3,1 giây** vì Hibernate kiểm tra schema (`ddl-auto=validate`) trên 180 bảng. Có thể chấp nhận, hoặc tắt ở production khi đã quản lý schema bằng Flyway.
3. **Phần còn lại**, gồm mọi auto-configuration, cộng lại chưa tới 2 giây.

Kết luận dựa trên số liệu: auto-configuration không phải nguyên nhân.

Lưu ý: endpoint `startup` chỉ nên dùng ở môi trường kiểm tra. Ở production, bỏ `BufferingApplicationStartup` để không tốn bộ nhớ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây xuất phát từ việc quên rằng classpath và bean của bạn quyết định auto-configuration.

### 5.1 Tính năng tự bật do thư viện kéo theo

- **Triệu chứng:** health check báo lỗi một hệ thống bạn không hề dùng; ứng dụng cố kết nối tới `localhost`.
- **Nguyên nhân:** một dependency gián tiếp mang theo thư viện, khiến điều kiện `@ConditionalOnClass` thoả.
- **Cách phát hiện:** xem conditions report để biết auto-configuration nào đã bật; chạy `mvn dependency:tree` để biết thư viện đến từ đâu.
- **Cách sửa:** loại dependency thừa; nếu không loại được, dùng `spring.autoconfigure.exclude`.

### 5.2 Thay bean làm mất mặc định

- **Triệu chứng:** sau khi tự khai báo `ObjectMapper`, `RestTemplate` hay `DataSource`, một số hành vi mặc định biến mất, ví dụ định dạng ngày, hoặc metric của connection pool.
- **Nguyên nhân:** auto-configuration lùi lại hoàn toàn, kéo theo mọi tuỳ chỉnh của nó.
- **Cách phát hiện:** conditions report có auto-configuration tương ứng trong "Negative matches", với lý do `@ConditionalOnMissingBean found beans...`.
- **Cách sửa:** dùng property hoặc customizer. Nếu buộc phải tự tạo, hãy tạo từ builder do Boot cung cấp (`Jackson2ObjectMapperBuilder`, `RestClient.Builder`).

### 5.3 Điều kiện phụ thuộc thứ tự

- **Triệu chứng:** `@ConditionalOnBean` trong cấu hình của bạn luôn sai dù bean đó có tồn tại.
- **Nguyên nhân:** `@ConditionalOnBean` chỉ thấy các bean đã được xét **trước đó**. Trong `@Configuration` thông thường của bạn, bean do auto-configuration tạo chưa được xét tới.
- **Cách phát hiện:** conditions report ghi rõ điều kiện của bean bạn khai báo là "did not find any beans", dù lúc ứng dụng chạy xong bean đó có tồn tại.
- **Cách sửa:** chỉ dùng `@ConditionalOnBean`/`@ConditionalOnMissingBean` trong class auto-configuration, và khai báo `after = ...` cho đúng thứ tự.

:::pitfall Component scan quét nhầm auto-configuration
Giả sử class auto-configuration của starter nội bộ nằm trong package mà ứng dụng quét tới, ví dụ cùng package gốc `com.shopnow`.

Khi đó nó bị xử lý như một cấu hình thường, có thể **trước** cả bean của ứng dụng. `@ConditionalOnMissingBean` vì thế không còn đáng tin, và service không ghi đè được bean.

Cách tránh: đặt auto-configuration ở một package riêng, và chỉ đăng ký nó qua file `AutoConfiguration.imports`.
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

Câu hỏi về auto-configuration kiểm tra xem bạn có nhìn được "phía sau phép màu" hay không.

:::interview "Auto-configuration của Spring Boot hoạt động thế nào?"
- `@EnableAutoConfiguration` nạp danh sách class từ file `META-INF/spring/...AutoConfiguration.imports`.
- Mỗi class là một `@Configuration` có điều kiện: `@ConditionalOnClass` (thư viện có mặt), `@ConditionalOnMissingBean` (người dùng chưa khai báo), `@ConditionalOnProperty`...
- Bean của người dùng được xét trước, nên auto-configuration lùi lại khi bạn tự khai báo bean cùng kiểu.

Điểm cộng: nhắc thứ tự `after`, việc Boot 3 bỏ `spring.factories` cho auto-configuration, và cách viết starter.
:::

:::interview "Làm sao biết auto-configuration nào được bật và ghi đè một bean của Boot?"
- **Xem auto-configuration nào bật:** chạy với `--debug` để xem conditions report (positive/negative matches), hoặc gọi `/actuator/conditions`.
- **Ghi đè, theo thứ tự ưu tiên:**
  1. property;
  2. customizer, để giữ các mặc định;
  3. tự khai báo bean, khi cần thay hoàn toàn;
  4. `spring.autoconfigure.exclude`, để tắt cả nhóm.

Bị trừ điểm: chỉ biết tắt bằng `exclude`, mà không biết việc thay bean làm mất các mặc định.
:::

## Key takeaways

- Auto-configuration là các `@Configuration` có điều kiện, nạp từ file `AutoConfiguration.imports`.
- Bean của bạn được xét trước; `@ConditionalOnMissingBean` khiến Boot lùi lại khi bạn tự khai báo.
- Thêm thư viện vào classpath có thể bật tính năng nhờ `@ConditionalOnClass`.
- Xem lý do bật/tắt bằng `--debug` hoặc `/actuator/conditions`.
- Ưu tiên property và customizer; tự tạo bean thay thế sẽ làm mất các mặc định của Boot.
- Starter nội bộ: luôn có `@ConditionalOnMissingBean`, không dùng component scan trong auto-configuration.
