---
id: art-spring-boot-3-migration
slug: spring-boot-3-migration
title: "Nâng cấp Spring Boot 2.7 lên 3.x: Jakarta, Security 6, Hibernate 6 và cách rollout"
summary: "Thay đổi phá vỡ khi nâng Spring Boot 2.7 lên 3.x (Java 17, javax sang jakarta, Security 6, Hibernate 6, tracing, thuộc tính) và cách lập kế hoạch, tự động hoá, rollout cho hàng chục service an toàn."
topic: spring
subtopic: "Spring Boot"
level: expert
readTimeMin: 31
tags: [spring-boot-3, migration, jakarta-ee, spring-security-6, hibernate-6, openrewrite]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-49, q-spring-50]
relatedArticles: [spring-boot-autoconfiguration, spring-boot-production, spring-security-architecture, spring-application-context-internals]
---

Nâng cấp framework là loại việc ai cũng muốn hoãn: không mang lại tính năng mới nào cho người dùng, mà rủi ro thì nhiều.

Với Spring Boot 2.7, hoãn không còn là lựa chọn. Bản mã nguồn mở đã hết hỗ trợ từ cuối năm 2023, lỗ hổng bảo mật mới không còn được vá, và thư viện mới dần chỉ hỗ trợ Jakarta EE.

Bài này đi qua những thay đổi phá vỡ thật sự quan trọng khi lên Boot 3.x, và cách một đội Senior lên kế hoạch, tự động hoá, rollout cho cả một hệ thống nhiều service.

## 1. Tổng quan: nâng cấp Spring Boot 3 là gì và tại sao khó

Mục này trả lời ba câu hỏi: vì sao lần nâng cấp này lớn hơn các lần trước, nó ảnh hưởng tới những phần nào của hệ thống, và khi nào nên chọn cách khác.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có 40 service Spring Boot 2.7 chạy Java 11, cùng một thư viện nền tảng dùng chung (bảo mật, logging, client HTTP). Đội bảo mật đưa ra hai lý do buộc phải nâng cấp:

- một loạt CVE mới trong các thư viện thuộc hệ Spring 5.x không còn được vá ở bản mã nguồn mở;
- một thư viện thanh toán của đối tác yêu cầu `jakarta.*`.

Lần thử đầu tiên của một đội rất đơn giản: đổi phiên bản trong `pom.xml` từ 2.7.18 lên 3.2.x, rồi build. Kết quả:

- hơn 600 lỗi biên dịch;
- cấu hình bảo mật dùng API không còn tồn tại;
- thư viện tài liệu API không chạy;
- sửa xong để chạy được thì một loạt test tích hợp thất bại vì khoá chính bị trùng.

Đội ước tính "mỗi service một tuần", nhân với 40 service, và việc nâng cấp bị xếp lại.

### 1.2 Nâng cấp Spring Boot 3 là gì

Spring Boot 3.0 (phát hành tháng 11/2022) là lần nâng cấp **phiên bản chính** đầu tiên kể từ 2.0. Nó kéo theo nhiều thay đổi nền tảng cùng một lúc:

- **Java 17** là phiên bản tối thiểu (Boot 2.7 chạy được từ Java 8).
- **Spring Framework 6**, nền tảng của mọi dự án Spring khác.
- **Jakarta EE 9+**: toàn bộ API Java EE đổi tên gói từ `javax.*` sang `jakarta.*` (`jakarta.persistence`, `jakarta.servlet`, `jakarta.validation`...). Đây là thay đổi lan rộng nhất.
- **Spring Security 6**, **Hibernate 6**, **Tomcat 10.1**, và **Micrometer Tracing** thay cho Spring Cloud Sleuth.

Vì vậy, nâng cấp không chỉ là đổi số phiên bản. Bạn phải đi qua tất cả những thay đổi này, cho code của mình **và** cho mọi thư viện bên thứ ba đang dùng.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới việc đổi toàn bộ ổ cắm điện của một toà nhà sang chuẩn mới.

- Bản thân việc thay ổ cắm (đổi `javax` sang `jakarta`) làm được hàng loạt bằng công cụ.
- Cái khó là mọi thiết bị cắm vào (thư viện bên thứ ba) phải có phích cắm chuẩn mới.
- Một số thiết bị cũ không còn nhà sản xuất (Springfox).
- Một số thiết bị chạy hơi khác đi với điện áp mới (Hibernate 6 sinh SQL khác).

Phép so sánh đúng ở điểm chính: phần lớn công việc là kiểm kê và thay thiết bị, không phải đi lại dây điện.

```text
 Boot 2.7 / Java 11                      Boot 3.x / Java 17+
 Spring Framework 5.3          ───>      Spring Framework 6.x
 javax.persistence, servlet... ───>      jakarta.persistence, servlet...
 Spring Security 5.7/5.8       ───>      Spring Security 6.x
 Hibernate 5.6                 ───>      Hibernate 6.x
 Spring Cloud Sleuth           ───>      Micrometer Tracing
 spring.factories (autoconfig) ───>      AutoConfiguration.imports
```

### 1.3 Dùng để làm gì (vì sao đáng làm)

- **Bảo mật:** tiếp tục nhận bản vá cho Spring, Tomcat, Hibernate và các thư viện liên quan.
- **Tương thích hệ sinh thái:** thư viện mới (SDK của đối tác, công cụ quan sát) ngày càng chỉ phát hành bản Jakarta.
- **Tính năng nền tảng:** virtual thread (Boot 3.2+ với Java 21), `RestClient`, observability thống nhất qua Micrometer Observation, AOT và native image, log có cấu trúc (Boot 3.4+).
- **Mở đường cho các bước sau:** khi đã qua mốc Jakarta, lên các bản 3.x tiếp theo và Boot 4 (11/2025, trên Spring Framework 7) dễ hơn nhiều.

### 1.4 Vì sao nâng cấp theo lộ trình (và khi nào chọn cách khác)

| Cách | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Nhảy thẳng 2.x cũ → 3.x mới nhất | Ít lần làm | Lỗi chồng chéo, khó biết thay đổi nào gây lỗi | Service rất nhỏ, có test tốt |
| **Theo bậc: 2.7 mới nhất → 3.0 → 3.x** | Mỗi bước ít thay đổi, cảnh báo deprecation dẫn đường | Nhiều lần deploy hơn | Đa số hệ thống |
| Viết lại service | Bỏ được nợ kỹ thuật | Rủi ro và chi phí cao nhất | Service nhỏ, đằng nào cũng định viết lại |
| Mua hỗ trợ mở rộng cho 2.7 | Mua thêm thời gian | Tốn phí, chỉ trì hoãn | Hệ thống sắp ngừng hoạt động |

**Khi nào không nên nâng cấp ngay:**

- **Service sắp bị thay thế hoặc ngừng trong vài tháng**, và không tiếp xúc Internet: cô lập nó, và lên kế hoạch ngừng, thay vì nâng cấp.
- **Một phụ thuộc cốt lõi chưa có bản Jakarta**, và không có gì thay thế: giải quyết phụ thuộc đó trước, bằng cách thay thư viện hoặc tách phần đó ra service riêng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Auto-configuration của Spring Boot](spring-boot-autoconfiguration), [Kiến trúc Spring Security 6](spring-security-architecture), [Spring Boot trên production](spring-boot-production).

- **Mục 2**: thuật ngữ: Jakarta EE, BOM, OpenRewrite, properties migrator, canary.
- **Mục 3**: các nhóm thay đổi phá vỡ và vì sao chúng phá vỡ: Java, Jakarta, Security 6, Hibernate 6, web, tracing, cấu hình.
- **Mục 4**: thực hiện nâng cấp một service theo từng bước, với công cụ tự động và các sửa đổi tay.
- **Mục 5–6**: các bẫy chỉ lộ ra khi chạy thật và các lựa chọn lộ trình.
- **Mục 7**: rollout cho 40 service: thứ tự, giai đoạn hệ thống lẫn phiên bản, giám sát, quay lui, case study.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn lập được kế hoạch nâng cấp có thứ tự cho một hệ thống nhiều service và biết trước những lỗi sẽ không xuất hiện lúc biên dịch.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới gom các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Jakarta EE** | Tên mới của Java EE sau khi chuyển sang Eclipse Foundation; từ bản 9 đổi gói `javax.*` thành `jakarta.*` | `jakarta.persistence.Entity` |
| **Breaking change** | Thay đổi làm code hoặc hành vi cũ không còn đúng | `WebSecurityConfigurerAdapter` bị xoá |
| **Deprecation** | API vẫn chạy nhưng được đánh dấu sẽ bị xoá; là chỉ dẫn cho bước nâng cấp sau | `authorizeRequests()` trong Security 5.8 |
| **BOM** | Danh sách phiên bản đã kiểm tra tương thích, nhập một lần để mọi dependency đồng bộ | `spring-boot-dependencies` |
| **Platform/parent nội bộ** | BOM hoặc parent POM của công ty, gom phiên bản và thư viện dùng chung | `shopnow-platform` |
| **OpenRewrite** | Công cụ sửa mã nguồn tự động theo "công thức" (recipe) | Đổi `javax` sang `jakarta` cho cả repo |
| **`spring-boot-properties-migrator`** | Dependency tạm thời báo thuộc tính đã đổi tên lúc chạy và tạm ánh xạ giúp | `spring.redis.host` → `spring.data.redis.host` |
| **Canary** | Đưa phiên bản mới cho một phần nhỏ lưu lượng trước | 5% request vào bản Boot 3 |
| **Mixed fleet** | Giai đoạn hệ thống có cả service cũ và mới chạy cùng nhau | 25 service Boot 3, 15 service Boot 2.7 |

**Mô hình tư duy:** chia các thay đổi thành hai nhóm.

1. **Nhóm ồn ào:** lỗi biên dịch, ứng dụng không khởi động. Nhóm này tốn công, nhưng an toàn, vì không thể lọt lên production.
2. **Nhóm im lặng:** code vẫn chạy, nhưng hành vi đã khác. Ví dụ: URL có dấu `/` cuối trả 404, sequence sinh id khác, định dạng log đổi, trace bị đứt giữa service cũ và mới.

Một kế hoạch nâng cấp tốt dành phần lớn công sức để **phát hiện nhóm im lặng**, trước khi người dùng phát hiện ra.

## 3. Cơ chế hoạt động: những gì thay đổi và vì sao chúng phá vỡ

Mục này đi qua từng nhóm thay đổi phá vỡ, giải thích nguyên nhân và hệ quả, để bạn biết cần tìm gì trong code của mình.

### 3.1 Java 17 là mức tối thiểu

Boot 3 biên dịch và chạy trên Java 17+. Đi từ Java 11 lên 17 thường ít đau hơn từ 8 lên 11, nhưng vẫn có ba điểm cần chú ý:

1. **Nội bộ JDK bị đóng gói chặt** (từ Java 16, 17). Thư viện cũ dùng reflection vào `sun.*` hay field private của JDK sẽ lỗi `InaccessibleObjectException`. Ví dụ: bản cũ của Lombok, một số thư viện mock, serializer.
2. **Công cụ build:** plugin Maven/Gradle, công cụ phân tích tĩnh, agent APM đều phải hỗ trợ Java 17.
3. **Ảnh container:** đổi ảnh JDK/JRE cơ sở, và kiểm tra lại các tham số JVM.

**Hệ quả:** hãy nâng Java **trước**, khi vẫn còn ở Boot 2.7 (2.7 chạy tốt trên Java 17), như một bước riêng, deploy riêng. Nhờ vậy, khi lên Boot 3, bạn không phải gỡ lỗi Java và Spring cùng một lúc.

### 3.2 `javax.*` thành `jakarta.*`

Mọi API thuộc Java EE cũ đổi tên gói:

| Trước | Sau |
|---|---|
| `javax.persistence.*` | `jakarta.persistence.*` |
| `javax.servlet.*` | `jakarta.servlet.*` |
| `javax.validation.*` | `jakarta.validation.*` |
| `javax.annotation.PostConstruct`, `PreDestroy` | `jakarta.annotation.*` |
| `javax.transaction.Transactional` | `jakarta.transaction.Transactional` |

**Không** phải mọi `javax` đều đổi. `javax.sql.DataSource`, `javax.crypto`, `javax.net.ssl` là một phần của JDK, nên giữ nguyên. Dùng tìm-và-thay mù quáng sẽ làm hỏng chúng.

**Phần khó nhất không nằm ở code của bạn, mà ở thư viện bên thứ ba.** Một thư viện biên dịch với `javax.servlet.Filter` không thể chạy với Tomcat 10.1. Lỗi có khi chỉ lộ ra lúc chạy (`ClassNotFoundException`, `NoClassDefFoundError`), đúng lúc đường code đó được gọi.

Ba ví dụ điển hình:

- **Springfox** (tài liệu Swagger) không còn được phát triển, và không hỗ trợ Boot 3. Phải chuyển sang springdoc-openapi 2.x.
- **Thư viện kiểu dữ liệu tuỳ chỉnh** viết cho Hibernate 5 phải đổi sang bản cho Hibernate 6.
- **Apache HttpClient 4** không còn được `RestTemplate` hỗ trợ; phải chuyển sang HttpClient 5.

### 3.3 Spring Security 6

**Thay đổi về API** (gây lỗi biên dịch, dễ thấy):

- **`WebSecurityConfigurerAdapter` bị xoá** (đã deprecated từ 5.7). Giờ cấu hình bằng bean `SecurityFilterChain`.
- **`authorizeRequests()` được thay bằng `authorizeHttpRequests()`.** Các method `antMatchers()`, `mvcMatchers()`, `regexMatchers()` bị xoá, thay bằng **`requestMatchers()`**.
- **`@EnableGlobalMethodSecurity` được thay bằng `@EnableMethodSecurity`**, và `prePostEnabled` được bật mặc định.

**Thay đổi về hành vi** (nguy hiểm hơn, vì code vẫn biên dịch được):

- **Phải lưu `SecurityContext` một cách tường minh.** Security 6 dùng `SecurityContextHolderFilter`, và mặc định không tự lưu `SecurityContext` vào session khi bạn đặt nó trong một filter tự viết. Triệu chứng phổ biến: "đăng nhập xong, nhưng request sau lại thành chưa đăng nhập". Cách sửa là gọi `SecurityContextRepository.saveContext(...)`.
- **`authorizeHttpRequests` áp dụng cho mọi kiểu dispatch**, kể cả `ERROR` và `FORWARD`. Trang lỗi hay forward nội bộ có thể bị chặn nếu quy tắc quá chặt.

**Spring Security 5.8 là bản "chuẩn bị".** Nó có sẵn API mới và các tuỳ chọn để bật trước hành vi của 6.0, mà vẫn chạy được với Boot 2.7. Chuyển hết sang API mới ngay trên 5.8 giúp bước lên Boot 3 gần như không phải sửa gì ở phần bảo mật.

### 3.4 Hibernate 6

Hibernate 6 viết lại phần lớn bộ dịch truy vấn. Có bốn thay đổi đáng chú ý.

**1. Tên sequence mặc định đổi.** Với `@GeneratedValue` không chỉ định generator:

- Hibernate 5 dùng chung một sequence tên `hibernate_sequence`;
- Hibernate 6 mặc định dùng **mỗi entity một sequence**, tên `<entity>_SEQ`, với bước nhảy (`allocationSize`) là 50.

Database cũ không có các sequence này, hoặc có nhưng bước nhảy là 1. Hibernate có thể báo lỗi lúc khởi động về chênh lệch bước nhảy; tệ hơn, nó có thể sinh id trùng với dữ liệu hiện có.

Có hai cách xử lý: đặt `hibernate.id.db_structure_naming_strategy=legacy` để giữ cách đặt tên cũ trong lúc chuyển đổi; hoặc tạo sequence mới với giá trị bắt đầu lớn hơn id lớn nhất hiện có.

**2. HQL/JPQL chặt hơn.** Một số truy vấn trước đây được Hibernate 5 "tha thứ" (so sánh kiểu không khớp, cú pháp mơ hồ) giờ báo lỗi. Một số truy vấn khác sinh ra SQL khác đi (cách join, cách phân trang), có thể ảnh hưởng hiệu năng.

**3. Hệ thống kiểu dữ liệu mới.** `@TypeDef` bị xoá, `@Type` đổi cách dùng. Các kiểu tuỳ chỉnh (JSON, mảng) phải viết lại, hoặc đổi sang thư viện khác.

**4. Group id đổi** thành `org.hibernate.orm`. Điều này quan trọng nếu bạn khai báo phiên bản Hibernate một cách tường minh.

**Hệ quả:** test tích hợp với database thật (Testcontainers) là bắt buộc. Nên so sánh SQL sinh ra, và thời gian truy vấn của các luồng quan trọng, giữa bản cũ và bản mới.

### 3.5 Web, observability và cấu hình

**Web (Spring Framework 6):**

- **Mặc định không còn khớp dấu `/` ở cuối URL.** Trước đây `GET /orders/` khớp với `@GetMapping("/orders")`; từ Framework 6, request đó trả 404. Ứng dụng di động phiên bản cũ, hay đối tác gọi kèm dấu `/` cuối, sẽ lỗi.
- **`HttpStatus` trong một số API được thay bằng interface `HttpStatusCode`.**

**Observability:**

- **Spring Cloud Sleuth không hỗ trợ Boot 3.** Thay bằng **Micrometer Tracing**, với bridge Brave hoặc OpenTelemetry.

  Một khác biệt quan trọng: Micrometer Tracing mặc định truyền ngữ cảnh theo định dạng **W3C** (`traceparent`), còn Sleuth mặc định dùng **B3**. Trong giai đoạn có cả service cũ lẫn mới, trace bị đứt tại ranh giới giữa chúng, nếu không cấu hình chấp nhận cả hai định dạng.
- **Endpoint Actuator `httptrace` đổi tên thành `httpexchanges`.**
- **Định dạng thời gian mặc định trong log đổi sang ISO-8601**, có chữ `T` giữa ngày và giờ, kèm múi giờ. Bộ phân tích log hay cảnh báo dựa trên regex có thể ngừng hoạt động mà không báo lỗi gì.

**Cấu hình và auto-configuration:**

- **Một số thuộc tính đổi tên**, ví dụ `spring.redis.*` thành `spring.data.redis.*`. Thuộc tính cũ bị **bỏ qua im lặng**: service vẫn khởi động, nhưng kết nối tới `localhost:6379` mặc định thay vì Redis thật.
- **Đăng ký auto-configuration qua `spring.factories` không còn được hỗ trợ.** Khoá `EnableAutoConfiguration` trong `META-INF/spring.factories` bị bỏ qua; phải dùng `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` (có từ Boot 2.7). Thư viện nội bộ quên bước này sẽ "biến mất" khỏi ứng dụng mà không có lỗi nào.
- **Spring Data 3:** `PagingAndSortingRepository` không còn kế thừa `CrudRepository`. Repository nào chỉ kế thừa `PagingAndSortingRepository` sẽ mất các method `save()`, `findById()`.

## 4. Sử dụng trong thực tế: nâng cấp một service theo từng bước

Mục này nâng cấp `order-service` của ShopNow theo đúng thứ tự. Mỗi bước là một lần merge và deploy riêng, có thể quay lui.

### 4.1 Bước 0: kiểm kê và chuẩn bị

Trước khi đổi bất cứ gì, hãy lập danh sách những thứ sẽ bị ảnh hưởng. Các lệnh dưới đây cho bức tranh nhanh về dependency và các chỗ dùng `javax`:

```bash
# Cây dependency: tìm thư viện còn kéo javax.servlet, javax.persistence...
mvn -q dependency:tree -Dincludes=javax.servlet,javax.persistence,javax.validation
# Code của mình dùng javax ở đâu (trừ javax.sql, javax.crypto, javax.net thuộc JDK)
grep -rn "import javax\." src/ | grep -v -E "javax\.(sql|crypto|net|naming|security\.auth)" | wc -l
# Thuộc tính cấu hình có thể đã đổi tên
grep -rn -E "spring\.(redis|sleuth)|management\.metrics\.export" src/main/resources/
```

Kết quả được ghi vào một bảng kiểm kê: thư viện nào cần nâng, thư viện nào phải thay (như Springfox), chỗ nào dùng API bảo mật cũ.

Đồng thời, bảo đảm service có hai thứ trước khi bắt đầu:

- **test tích hợp đủ tin cậy**, ít nhất cho các luồng tiền và đơn hàng;
- **số liệu nền** để so sánh sau nâng cấp: thời gian phản hồi p50/p99, thời gian khởi động, bộ nhớ.

### 4.2 Bước 1: lên Java 17 và Boot 2.7 mới nhất, dọn deprecation

Bước này vẫn ở Boot 2.7, nên rủi ro thấp. Đoạn cấu hình Maven dưới đây bật cảnh báo deprecation, để thấy những gì sẽ bị xoá ở 3.0:

```xml
<parent>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-parent</artifactId>
  <version>2.7.18</version>           <!-- bản 2.7 cuối cùng -->
</parent>
<properties>
  <java.version>17</java.version>
  <spring-security.version>5.8.13</spring-security.version>  <!-- ví dụ; dùng bản 5.8.x mới nhất -->
</properties>
<build><plugins><plugin>
  <groupId>org.apache.maven.plugins</groupId>
  <artifactId>maven-compiler-plugin</artifactId>
  <configuration><compilerArgs><arg>-Xlint:deprecation</arg></compilerArgs></configuration>
</plugin></plugins></build>
```

Những việc cần làm trong bước này:

- sửa mọi cảnh báo deprecation đến từ Spring;
- chuyển cấu hình bảo mật sang `SecurityFilterChain` và `authorizeHttpRequests` (có sẵn ở 5.8, chi tiết ở bước 2);
- chuyển auto-configuration của thư viện nội bộ sang `AutoConfiguration.imports`;
- nâng các thư viện bên thứ ba lên bản mới nhất còn hỗ trợ `javax`.

Deploy và để chạy ổn định vài ngày, rồi mới sang bước tiếp theo.

### 4.3 Bước 2: chuyển cấu hình bảo mật sang API mới (ngay trên 5.8)

Đoạn code dưới đây là cấu hình bảo mật của order service, viết lại theo phong cách Security 6. Nó chạy được trên cả 5.8 lẫn 6.x. Để ý `requestMatchers` và cú pháp lambda DSL.

```java
@Configuration
@EnableMethodSecurity                       // thay @EnableGlobalMethodSecurity(prePostEnabled = true)
class SecurityConfig {

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        return http
                .csrf(csrf -> csrf.disable())                         // API stateless dùng JWT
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

Viết lại phần bảo mật **trước** khi đổi Boot giúp tách riêng hai nguồn lỗi. Nếu sau bước này có endpoint bị chặn sai, bạn biết chắc nguyên nhân là cấu hình bảo mật, không phải Jakarta hay Hibernate.

Kèm theo đó, hãy viết test bảo mật cho từng nhóm endpoint (`@WebMvcTest` với `@WithMockUser` hoặc `jwt()`). Bộ test này là lưới an toàn cho các bước sau.

### 4.4 Bước 3: chạy OpenRewrite để đổi lên Boot 3.0

OpenRewrite sửa hàng trăm file theo các công thức (recipe) đã được kiểm chứng. Nó làm được:

- đổi `javax` sang `jakarta`, đúng những gói cần đổi;
- đổi phiên bản dependency;
- đổi tên thuộc tính cấu hình;
- sửa các chỗ dùng API đã bị xoá.

Lệnh dưới đây chạy công thức nâng lên Boot 3.0:

```bash
mvn -U org.openrewrite.maven:rewrite-maven-plugin:run \
  -Drewrite.recipeArtifactCoordinates=org.openrewrite.recipe:rewrite-spring:RELEASE \
  -Drewrite.activeRecipes=org.openrewrite.java.spring.boot3.UpgradeSpringBoot_3_0
git diff --stat      # xem lại thay đổi trước khi commit
```

Sau khi chạy, hãy xem lại toàn bộ diff như review code bình thường. Công cụ xử lý tốt phần cơ học, nhưng không biết ý định nghiệp vụ. Những gì nó không sửa được vẫn phải làm tay: thư viện không có bản Jakarta, kiểu dữ liệu Hibernate tuỳ chỉnh, filter bảo mật tự viết.

Thêm tạm dependency `spring-boot-properties-migrator` (scope runtime). Nó khiến Boot báo trong log mọi thuộc tính đã bị đổi tên:

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-properties-migrator</artifactId>
  <scope>runtime</scope>   <!-- GỠ BỎ sau khi đã sửa hết cảnh báo -->
</dependency>
```

### 4.5 Bước 4: xử lý Hibernate 6 và các thay đổi im lặng

Với Hibernate 6, việc đầu tiên là giữ nguyên cách sinh id cũ, để không bị id trùng. Cấu hình dưới đây giữ tên sequence kiểu Hibernate 5 trong giai đoạn chuyển đổi:

```yaml
spring:
  jpa:
    properties:
      hibernate:
        id:
          db_structure_naming_strategy: legacy   # dùng lại hibernate_sequence như Hibernate 5
```

Cách bền vững hơn là khai báo generator tường minh trên entity, khớp với sequence đang có trong database. Ví dụ: `@SequenceGenerator(name = "order_seq", sequenceName = "orders_id_seq", allocationSize = 1)`, hoặc đặt bước nhảy khớp với `INCREMENT BY` của sequence. Khi đó hành vi không còn phụ thuộc vào mặc định của bất kỳ phiên bản Hibernate nào.

**Với dấu `/` cuối URL**, Spring khuyên sửa phía client, hoặc khai báo rõ cả hai đường dẫn cho những endpoint thật sự cần.

Nếu có ứng dụng di động phiên bản cũ đang gọi kèm dấu `/`, một filter tạm thời giúp bạn qua giai đoạn chuyển tiếp. Filter dưới đây viết lại URL, kèm metric đếm số request còn dùng dạng cũ, để biết khi nào có thể gỡ nó:

```java
// Tạm thời: chấp nhận dấu "/" cuối cho client cũ, đếm để biết khi nào gỡ bỏ
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)   // chạy trước Spring Security để quy tắc bảo mật thấy URL đã sửa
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

**Với tracing**, cấu hình Micrometer Tracing chấp nhận cả W3C lẫn B3 trong giai đoạn vẫn còn service dùng Sleuth. Dùng nhóm thuộc tính `management.tracing.propagation.*` (tên cụ thể tuỳ bản 3.x). Chỉ bỏ B3 khi service cuối cùng đã nâng cấp.

**Với log**, kiểm tra bộ phân tích log tập trung đọc được định dạng thời gian mới trước khi deploy. Hoặc tạm giữ định dạng cũ bằng `logging.pattern.dateformat`.

### 4.6 Bước 5: đi tiếp các bản 3.x

Sau khi chạy ổn định trên 3.0, đi tiếp lên 3.1, 3.2... từng bản một. Mỗi bản phụ thường chỉ có vài thay đổi nhỏ, được mô tả trong release notes và wiki nâng cấp của Spring Boot, và có công thức OpenRewrite tương ứng.

Từ bản 3.2 với Java 21, bạn có thể cân nhắc bật virtual thread. Hãy làm việc đó như một thay đổi riêng, đo lường riêng, không gộp vào lần nâng cấp phiên bản.

**Mỗi bước đều kết thúc giống nhau:**

1. build sạch, không còn cảnh báo deprecation mới;
2. toàn bộ test đều qua;
3. so sánh số liệu với số liệu nền;
4. deploy canary;
5. rồi mới deploy toàn bộ.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều thuộc "nhóm im lặng": biên dịch được, khởi động được, nhưng sai khi chạy thật.

### 5.1 Thuộc tính đổi tên bị bỏ qua

- **Triệu chứng:** sau nâng cấp, cache luôn trống và log có lỗi kết nối tới `localhost:6379`; hoặc metric không còn được đẩy lên hệ thống giám sát.
- **Nguyên nhân:** `spring.redis.host` đã đổi thành `spring.data.redis.host`. Boot không báo lỗi với thuộc tính không còn ai đọc, nên lặng lẽ dùng giá trị mặc định.
- **Cách phát hiện:** `spring-boot-properties-migrator` in cảnh báo lúc khởi động; `/actuator/configprops` cho thấy giá trị thực tế đang dùng.
- **Cách sửa:** đổi tên thuộc tính trong **mọi** nguồn cấu hình: file, biến môi trường, Config Server, Helm chart. Gỡ migrator sau khi đã sạch cảnh báo.

:::pitfall Cấu hình nằm ngoài repo cũng phải đổi
OpenRewrite chỉ sửa được các file trong repo.

Thuộc tính đặt bằng biến môi trường trong Helm chart, Kubernetes ConfigMap, Config Server hay biến của pipeline vẫn mang tên cũ, và bị bỏ qua một cách im lặng.
:::

### 5.2 Id trùng sau khi lên Hibernate 6

- **Triệu chứng:** ngay sau deploy, tạo đơn mới lỗi `duplicate key value violates unique constraint "orders_pkey"`; hoặc ứng dụng không khởi động vì chênh lệch bước nhảy của sequence.
- **Nguyên nhân:** Hibernate 6 đổi tên sequence mặc định và bước nhảy. Sequence mới (nếu được tạo tự động, ví dụ ở môi trường thử) bắt đầu từ 1, trong khi bảng đã có hàng triệu dòng.
- **Cách phát hiện:** chạy test tích hợp trên bản sao schema của production, không phải schema tạo mới từ entity; kiểm tra log khởi động về sequence.
- **Cách sửa:** dùng `db_structure_naming_strategy: legacy` trong giai đoạn chuyển đổi, sau đó khai báo `@SequenceGenerator` tường minh khớp với database. Không bao giờ để `ddl-auto` tạo sequence ở production.

### 5.3 Thư viện nội bộ "biến mất" khỏi ứng dụng

- **Triệu chứng:** audit log, header bảo mật hay metric tuỳ chỉnh do thư viện nền tảng cung cấp không còn xuất hiện; không có lỗi nào.
- **Nguyên nhân:** thư viện đăng ký auto-configuration qua `spring.factories`, cách đã bị bỏ ở Boot 3. Boot đơn giản là không thấy nó.
- **Cách phát hiện:** `/actuator/conditions` không có auto-configuration của thư viện; test của thư viện bằng `ApplicationContextRunner` trên Boot 3 thất bại.
- **Cách sửa:** chuyển sang `AutoConfiguration.imports` (làm được từ Boot 2.7, nên làm ngay ở bước 1); nâng cấp thư viện nền tảng **trước** các service dùng nó.

### 5.4 Trace bị đứt giữa service cũ và mới

- **Triệu chứng:** từ khi một service lên Boot 3, trên công cụ tracing, một request đi qua 5 service hiện thành hai trace rời nhau.
- **Nguyên nhân:** service Boot 3 gửi header `traceparent` (W3C), còn service Boot 2.7 dùng Sleuth chỉ đọc header B3, và ngược lại.
- **Cách phát hiện:** số lượng trace "gốc" tăng đột biến sau mỗi đợt deploy; trace thiếu span của service phía trước.
- **Cách sửa:** cấu hình service mới phát và nhận cả B3 lẫn W3C trong giai đoạn chuyển tiếp; chỉ bỏ B3 khi toàn bộ hệ thống đã nâng cấp xong.

### 5.5 Cảnh báo dựa trên log ngừng hoạt động

- **Triệu chứng:** sau nâng cấp, không còn cảnh báo nào về lỗi thanh toán, dù lỗi vẫn xảy ra; dashboard dựa trên log trống trơn.
- **Nguyên nhân:** định dạng thời gian mặc định trong log đổi sang ISO-8601. Regex phân tích log hoặc pipeline xử lý log không còn khớp, nên dòng log bị bỏ hoặc bị gán sai trường.
- **Cách phát hiện:** so số dòng log được phân tích thành công trước và sau deploy; kiểm tra bản canary trên pipeline log thật.
- **Cách sửa:** cập nhật pipeline phân tích log trước khi deploy, hoặc chuyển sang log JSON để không còn phụ thuộc regex. Trong lúc chờ, có thể tạm giữ định dạng cũ bằng `logging.pattern.dateformat`.

## 6. Trade-off, so sánh và khi nào không dùng

Mục này so sánh các lựa chọn về lộ trình, công cụ và cách tổ chức đội.

| Quyết định | Lựa chọn A | Lựa chọn B | Gợi ý |
|---|---|---|---|
| Thứ tự Java và Boot | Cùng lúc | Java 17 trước, Boot sau | Java trước: tách nguồn lỗi |
| Bước nhảy phiên bản | 2.7 → 3.x mới nhất | 2.7 → 3.0 → 3.x | Theo bậc, trừ service rất nhỏ |
| Sửa code | Thủ công | OpenRewrite + review | OpenRewrite cho phần cơ học, tay cho phần nghiệp vụ |
| Ai làm | Mỗi đội tự nâng service của mình | Đội nền tảng làm mẫu, các đội làm theo | Đội nền tảng làm thư viện chung và 1–2 service mẫu, viết hướng dẫn |
| Cách deploy | Thay toàn bộ | Canary rồi tăng dần | Canary, có đường quay lui |

**Thứ tự nâng cấp trong một hệ thống nhiều service:**

```text
1. Thư viện nền tảng nội bộ: phát hành song song bản Boot 2.7 và bản Boot 3
2. Pipeline, ảnh container, công cụ (Java 17, plugin, agent APM)
3. Service mẫu ít rủi ro (nội bộ, lưu lượng thấp) -> rút kinh nghiệm, cập nhật hướng dẫn
4. Các service theo đợt, ưu tiên: tiếp xúc Internet, nhiều CVE, đang phát triển tích cực
5. Service quan trọng nhất (thanh toán) khi quy trình đã ổn định
6. Dọn giai đoạn chuyển tiếp: bỏ B3, bỏ filter tương thích, bỏ cấu hình legacy
```

Không nên nâng cấp khi chưa có test tích hợp cho các luồng quan trọng. Lúc đó, việc đầu tiên là viết test. Không có test, mọi "thay đổi im lặng" chỉ được phát hiện bởi người dùng.

## 7. Vận hành production: rollout cho 40 service

Mục này mô tả cách đưa bản nâng cấp lên production an toàn và theo dõi giai đoạn hệ thống lẫn phiên bản.

**Kế hoạch theo đợt (ví dụ cho ShopNow):**

| Đợt | Nội dung | Điều kiện sang đợt sau |
|---|---|---|
| 0 | Java 17 cho cả 40 service (vẫn Boot 2.7); thư viện nền tảng hai bản | Không có lỗi mới trong 1 tuần |
| 1 | 2 service mẫu lên Boot 3 | Số liệu tương đương số liệu nền, hướng dẫn được cập nhật |
| 2 | 15 service ít rủi ro | Tỉ lệ lỗi, độ trễ không xấu đi; không có sự cố |
| 3 | 20 service còn lại trừ thanh toán | Như trên |
| 4 | Service thanh toán, đặt hàng | Canary 5% → 25% → 100% trong nhiều ngày |
| 5 | Dọn dẹp giai đoạn chuyển tiếp | Mọi service đã lên Boot 3 |

**So sánh trước và sau cho mỗi service:**

| Số liệu | Nguồn | Chú ý |
|---|---|---|
| Tỉ lệ lỗi 5xx, độ trễ p50/p99 theo endpoint | `http.server.requests` | So cùng khung giờ, cùng tải |
| Thời gian khởi động | `application.ready.time` | Hibernate 6, Security 6 có thể thay đổi |
| Bộ nhớ heap, GC | Metric JVM | Java 17 thay đổi mặc định GC trong một số cấu hình |
| Thời gian truy vấn của luồng chính | Slow query log, `pg_stat_statements` | SQL do Hibernate 6 sinh có thể khác |
| Số request 404 | Log truy cập, metric | Dấu hiệu dấu `/` cuối hoặc quy tắc bảo mật |
| Số dòng log được phân tích thành công | Pipeline log | Định dạng thời gian mới |
| Trace hoàn chỉnh qua nhiều service | Công cụ tracing | Định dạng truyền ngữ cảnh |

**Đường quay lui:**

- **Giữ sẵn bản build Boot 2.7 cuối cùng**, deploy lại được ngay. Pipeline phải hỗ trợ deploy lại phiên bản trước chỉ bằng một thao tác.
- **Mọi thay đổi database trong lúc nâng cấp phải tương thích ngược**: chỉ thêm, không xoá hay đổi tên. Nhờ vậy bản cũ vẫn chạy được trên schema mới.
- **Chưa dọn giai đoạn chuyển tiếp** (bỏ B3, bỏ cấu hình legacy) cho tới khi chắc chắn không cần quay lui về bản cũ nữa.

**Checklist cho mỗi service trước khi deploy bản Boot 3:**

- Không còn cảnh báo của `spring-boot-properties-migrator`; cấu hình ngoài repo (Helm, ConfigMap, Config Server) đã đổi tên thuộc tính.
- Test tích hợp với database có schema giống production (không tạo từ entity) đều qua; sequence đã được kiểm tra.
- Test bảo mật cho từng nhóm endpoint đều qua.
- `/actuator/conditions` có đủ auto-configuration của thư viện nền tảng.
- Pipeline log đọc được định dạng mới; trace qua ranh giới service cũ, mới hoàn chỉnh trên staging.
- Có số liệu nền và dashboard so sánh; có người trực trong khung giờ canary.

**Case study (kịch bản minh hoạ):**

- **Hiện tượng:** đợt 2 đưa `catalog-service` lên Boot 3. Canary 5% không có lỗi 5xx nào, nên đội tăng lên 100%. Hai giờ sau, bộ phận chăm sóc khách hàng báo ứng dụng di động bản cũ không tải được danh mục.
- **Nguyên nhân:** ứng dụng bản cũ gọi `GET /categories/` (có dấu `/` cuối), giờ trả 404. Canary không phát hiện được, vì nó chỉ theo dõi lỗi 5xx, còn 404 bị coi là lỗi của client.
- **Khắc phục:** đội deploy lại bản cũ trong 5 phút; thêm filter tương thích có metric đếm như mục 4.5; bổ sung "tỉ lệ 404 theo endpoint" vào tiêu chí đánh giá canary; rồi deploy lại.
- **Kết thúc:** ba tháng sau, khi người dùng đã cập nhật ứng dụng, metric cho thấy số request dạng cũ về gần 0, và filter được gỡ bỏ.

## 8. Góc phỏng vấn

Câu hỏi về nâng cấp framework kiểm tra cả kiến thức kỹ thuật lẫn khả năng lập kế hoạch và quản lý rủi ro. Đó đúng là những gì người ta kỳ vọng ở một Senior.

:::interview "Nâng Spring Boot 2.7 lên 3.x cần xử lý những thay đổi phá vỡ nào?"
**Câu trả lời tốt:**

- **Java 17** là tối thiểu, nên nâng Java trước, ngay trên Boot 2.7.
- **Jakarta:** đổi `javax.*` sang `jakarta.*` cho các API Java EE (persistence, servlet, validation, annotation), trừ phần thuộc JDK như `javax.sql`. Phần khó nhất là thư viện bên thứ ba phải có bản Jakarta (ví dụ Springfox phải thay bằng springdoc).
- **Spring Security 6** xoá `WebSecurityConfigurerAdapter` và `antMatchers`; phải dùng `SecurityFilterChain`, `authorizeHttpRequests`, `requestMatchers`. Nên chuyển trước, ngay trên Security 5.8.
- **Hibernate 6** đổi tên sequence mặc định, HQL chặt hơn, và có hệ thống kiểu mới.
- **Các thay đổi im lặng:** không khớp dấu `/` cuối URL; Sleuth thành Micrometer Tracing với W3C mặc định; định dạng thời gian trong log; thuộc tính đổi tên bị bỏ qua; `spring.factories` không còn đăng ký được auto-configuration.

Công cụ: OpenRewrite cho phần cơ học, và `spring-boot-properties-migrator` để bắt các thuộc tính đổi tên.

**Câu trả lời bị trừ điểm:** "Đổi số phiên bản rồi sửa lỗi biên dịch", không nhắc tới thay đổi hành vi lúc chạy.
:::

:::interview "Bạn lên kế hoạch nâng cấp cho 40 service đang chạy production thế nào?"
**Câu trả lời tốt:**

1. **Kiểm kê trước:** phiên bản, thư viện, chỗ dùng API cũ, độ phủ test.
2. **Chuẩn bị nền:** nâng thư viện nền tảng trước, và phát hành song song hai bản; nâng Java cho mọi service ngay trên Boot 2.7.
3. **Làm mẫu:** nâng 1–2 service mẫu để rút kinh nghiệm và viết hướng dẫn.
4. **Chia đợt theo rủi ro**, service thanh toán làm sau cùng.
5. **Mỗi service đi theo bậc** 2.7 mới nhất → 3.0 → 3.x. Mỗi bậc là một lần deploy có canary và so sánh với số liệu nền. Theo dõi cả 404, trace, log, chứ không chỉ 5xx.
6. **Tương thích hai chiều trong giai đoạn lẫn phiên bản:** tracing nhận cả B3 lẫn W3C; schema database chỉ thêm, không xoá.
7. **Luôn giữ đường quay lui**, và chỉ dọn cấu hình chuyển tiếp khi không còn service cũ nào.

**Câu trả lời bị trừ điểm:** "Nâng tất cả trong một sprint", hoặc không có kế hoạch quay lui.
:::

## Key takeaways

- Boot 3 kéo theo Java 17, Jakarta EE, Spring Security 6, Hibernate 6 và Micrometer Tracing; nâng Java trước, trên Boot 2.7.
- Đi theo bậc 2.7 mới nhất → 3.0 → 3.x; dọn deprecation và chuyển sang API Security 5.8 trước khi đổi Boot.
- OpenRewrite xử lý phần cơ học; thư viện bên thứ ba thiếu bản Jakarta và cấu hình ngoài repo vẫn phải làm tay.
- Thay đổi im lặng mới nguy hiểm: sequence của Hibernate 6, dấu `/` cuối URL, thuộc tính đổi tên, định dạng log, trace W3C/B3.
- Nâng thư viện nền tảng trước, làm service mẫu, rollout theo đợt có canary và so sánh với số liệu nền.
- Giữ tương thích hai chiều trong giai đoạn lẫn phiên bản và luôn có đường quay lui; chỉ dọn chuyển tiếp khi xong hết.
