---
id: art-spring-security-architecture
slug: spring-security-architecture
title: "Kiến trúc Spring Security 6: filter chain, SecurityContext, 401 và 403"
summary: "Spring Security bên trong: DelegatingFilterProxy, FilterChainProxy và nhiều SecurityFilterChain, AuthenticationManager, SecurityContextHolder, nơi sinh ra 401 và 403, method security."
topic: security
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [spring-security, filter-chain, authentication-manager, security-context, method-security, preauthorize]
updatedAt: 2026-11-13
relatedQuestions: [q-security-17, q-security-18, q-security-19]
relatedArticles: [jwt-token-auth, session-authentication, authorization-models, web-security-xss-csrf-cors, oauth2-pkce, spring-boot-3-migration]
---

Spring Security thường được dùng bằng cách chép một `SecurityFilterChain` từ đâu đó rồi sửa tới khi chạy. Cách đó ổn cho tới ngày có câu hỏi không trả lời được: vì sao request không có token trả 401 còn token thiếu quyền trả 403, vì sao `@PreAuthorize` không chạy khi gọi từ method khác trong cùng class, vì sao filter tự viết chạy hai lần. Tất cả đều có câu trả lời rõ ràng khi hiểu Spring Security là một chuỗi filter Servlet với vài thành phần cộng tác. Bài này đi qua chuỗi đó với Spring Security 6 và Spring Boot 3.

## 1. Tổng quan: Spring Security là gì và tại sao cần hiểu bên trong

Mục này trả lời: Spring Security đứng ở đâu trên đường đi của request, nó gồm những thành phần nào, và hiểu kiến trúc giúp gì khi viết và gỡ lỗi cấu hình.

### 1.1 Vấn đề cần giải quyết

Đội **ShopNow** gặp các lỗi sau khi mở rộng cấu hình bảo mật:

- Thêm trang quản trị dùng đăng nhập bằng form vào cùng ứng dụng với API dùng JWT: sau khi thêm, API bắt đầu chuyển hướng request không có token sang trang `/login` HTML thay vì trả 401.
- Một `ApiKeyFilter` đánh dấu `@Component` cho API đối tác chạy **hai lần** mỗi request, và chạy cả cho những đường dẫn không liên quan.
- `OrderService.cancel()` có `@PreAuthorize("hasRole('ADMIN')")`, nhưng khách thường vẫn huỷ được đơn qua `OrderService.cancelExpired()`, method trong cùng class gọi `cancel()`.
- Client mobile báo nhận 403 khi token đã hết hạn, trong khi tài liệu API ghi là 401.

### 1.2 Spring Security là gì

**Spring Security** là một tập **filter Servlet** đặt trước `DispatcherServlet`. Mỗi filter làm một việc: đọc trạng thái đăng nhập từ session, kiểm tra CSRF token, đọc bearer token, xác thực, kiểm tra quyền, chuyển lỗi bảo mật thành response. Thứ tự của chúng được Spring Security quản lý.

Hình dung sân bay. Hành khách đi qua một chuỗi trạm: kiểm tra vé ở cửa vào, soi chiếu an ninh, kiểm tra hộ chiếu, soát vé ở cửa lên máy bay. Mỗi trạm có nhiệm vụ riêng và **thứ tự** quan trọng: không thể soát cửa lên máy bay trước khi biết hành khách là ai. Nhà ga quốc nội và quốc tế có chuỗi trạm khác nhau (nhiều `SecurityFilterChain`). Khi một trạm phát hiện vấn đề, có một quầy chung xử lý: chưa có vé thì chỉ tới quầy bán vé (401), có vé nhưng sai chuyến thì từ chối (403).

### 1.3 Dùng để làm gì

- **Xác thực**: form, HTTP Basic, JWT, OAuth2 login, mTLS, API key tự viết.
- **Phân quyền**: theo đường dẫn, theo method, theo dữ liệu.
- **Bảo vệ khai thác web**: CSRF, header bảo mật (HSTS, `X-Content-Type-Options`, `X-Frame-Options`), CORS.
- **Quản lý phiên**: session fixation, giới hạn số phiên, đăng xuất.

### 1.4 Khi nào cần hiểu sâu

Cấu hình mặc định của Spring Boot (mọi endpoint yêu cầu đăng nhập, form login, HTTP Basic) đủ cho bản demo. Ngay khi có hai kiểu client, một filter tự viết, method security, hoặc yêu cầu response lỗi theo định dạng riêng, bạn cần biết request đi qua những đâu.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [JWT](jwt-token-auth), [REST API với Spring MVC](spring-mvc-rest-basics) (filter chain của Servlet), [AOP và proxy trong Spring](spring-aop-proxy) (cho method security).

- **Mục 2**: thuật ngữ.
- **Mục 3**: từ filter Servlet tới `FilterChainProxy`; thứ tự các filter; xác thực với `AuthenticationManager`; `SecurityContextHolder`; phân quyền với `AuthorizationFilter`; `ExceptionTranslationFilter` và 401, 403; method security.
- **Mục 4**: hai filter chain trong một ứng dụng, filter tự viết đúng chỗ, response 401 và 403 dạng JSON, `@PreAuthorize` với bean kiểm tra quyền, gỡ lỗi, kiểm thử.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **`DelegatingFilterProxy`** | Filter Servlet chuyển tiếp sang bean Spring | Tên bean `springSecurityFilterChain` |
| **`FilterChainProxy`** | Bean chứa danh sách `SecurityFilterChain`, chọn chuỗi phù hợp | Một mỗi ứng dụng |
| **`SecurityFilterChain`** | Một chuỗi filter áp dụng cho một tập request | Chuỗi cho `/api/**` |
| **`Authentication`** | Đối tượng mô tả danh tính và quyền | `JwtAuthenticationToken` |
| **`AuthenticationManager`** | Điểm vào xác thực, thường là `ProviderManager` | Gọi các provider |
| **`AuthenticationProvider`** | Xác thực một loại thông tin cụ thể | `DaoAuthenticationProvider` |
| **`SecurityContextHolder`** | Nơi giữ `Authentication` của request hiện tại | `ThreadLocal` mặc định |
| **`GrantedAuthority`** | Một quyền dạng chuỗi | `ROLE_ADMIN`, `SCOPE_orders:read` |
| **`AuthorizationManager`** | Quyết định cho phép hay từ chối | `AuthorityAuthorizationManager` |
| **`ExceptionTranslationFilter`** | Chuyển lỗi bảo mật thành 401 hoặc 403 | Gọi entry point hoặc access denied handler |

**Mô hình tư duy:** Spring Security tách ba việc. **Filter** quyết định *khi nào* làm gì trên request. **AuthenticationManager** quyết định *ai* (danh tính). **AuthorizationManager** quyết định *được hay không*. `SecurityContextHolder` là chỗ ba phần này trao đổi kết quả với nhau và với code của bạn.

## 3. Cơ chế hoạt động

Mục này theo một request từ lúc vào Servlet container tới controller, qua từng thành phần, rồi xem đường đi khi có lỗi và cách method security gắn vào.

### 3.1 Từ filter Servlet tới FilterChainProxy

Servlet container chỉ biết filter Servlet, không biết bean Spring. Spring Security nối hai thế giới qua ba lớp:

1. **`DelegatingFilterProxy`**: một filter Servlet bình thường được đăng ký với container. Spring Boot đăng ký nó (qua `SecurityFilterAutoConfiguration`) với thứ tự `-100`, nghĩa là chạy trước phần lớn filter khác của ứng dụng. Nó không làm gì ngoài tìm bean tên `springSecurityFilterChain` và chuyển request cho bean đó.
2. **`FilterChainProxy`**: bean `springSecurityFilterChain`. Nó giữ danh sách `SecurityFilterChain` theo thứ tự, và với mỗi request, chọn **chuỗi đầu tiên** có `securityMatcher` khớp. Chỉ một chuỗi được chạy cho một request.
3. **`SecurityFilterChain`**: danh sách filter bảo mật cụ thể, được tạo từ `HttpSecurity` mà bạn cấu hình trong method `@Bean`.

`FilterChainProxy` còn làm thêm vài việc chung: kiểm tra request có đường dẫn nguy hiểm (`StrictHttpFirewall` từ chối `..`, `;`, ký tự mã hoá bất thường), và **luôn xoá `SecurityContextHolder`** khi request kết thúc, kể cả khi có exception, để thread trả về pool không mang danh tính của request trước.

Hệ quả thực tế: khi có nhiều `SecurityFilterChain`, **thứ tự và `securityMatcher` quyết định tất cả**. Một chuỗi không có `securityMatcher` khớp mọi request; nếu nó đứng đầu, các chuỗi sau không bao giờ chạy. Đó là nguyên nhân sự cố đầu tiên ở mục 1.1.

### 3.2 Thứ tự các filter trong một chuỗi

Spring Security xếp filter theo thứ tự cố định, bất kể bạn gọi các method của `HttpSecurity` theo thứ tự nào. Một chuỗi điển hình cho API JWT và trang có session (rút gọn, chỉ các filter chính):

```text
 1. DisableEncodeUrlFilter               không cho session id vào URL
 2. SecurityContextHolderFilter          nạp SecurityContext (từ session nếu có)
 3. HeaderWriterFilter                   ghi header bảo mật (HSTS, X-Content-Type-Options...)
 4. CorsFilter                           xử lý preflight CORS
 5. CsrfFilter                           kiểm tra CSRF token cho request thay đổi dữ liệu
 6. LogoutFilter                         xử lý /logout
 7. UsernamePasswordAuthenticationFilter xử lý POST /login (form)
 8. BearerTokenAuthenticationFilter      đọc Authorization: Bearer, xác thực JWT
 9. RequestCacheAwareFilter              khôi phục request đã lưu sau khi đăng nhập
10. SecurityContextHolderAwareRequestFilter  hỗ trợ request.isUserInRole(), getRemoteUser()
11. AnonymousAuthenticationFilter        chưa có ai thì đặt AnonymousAuthenticationToken
12. ExceptionTranslationFilter           bắt lỗi bảo mật của các filter phía sau
13. AuthorizationFilter                  quyết định cho phép theo quy tắc authorizeHttpRequests
```

Lý do của thứ tự này:

- Context phải được nạp (2) trước mọi thứ cần biết người dùng.
- CORS (4) phải xử lý preflight `OPTIONS` trước khi bất kỳ filter nào đòi xác thực, vì trình duyệt không gửi thông tin xác thực trong preflight.
- CSRF (5) chặn trước khi xác thực để request giả mạo không đi xa hơn.
- Các filter xác thực (7, 8) đứng trước `AnonymousAuthenticationFilter` (11): nếu không ai xác thực được, người dùng thành "ẩn danh" chứ không phải `null`.
- `ExceptionTranslationFilter` (12) đứng ngay trước `AuthorizationFilter` (13) để bắt được lỗi do nó ném ra.

Hệ quả thực tế: filter tự viết phải được chèn **tương đối** với một filter có sẵn (`addFilterBefore`, `addFilterAfter`), và vị trí phụ thuộc vào việc nó cần gì: filter xác thực API key đặt trước `AuthorizationFilter` (thường là trước `BearerTokenAuthenticationFilter` hoặc `UsernamePasswordAuthenticationFilter`).

### 3.3 Xác thực: Authentication, AuthenticationManager và provider

Đối tượng **`Authentication`** đóng hai vai:

- **Trước khi xác thực**: chứa thông tin người dùng gửi lên, `isAuthenticated() == false`. Ví dụ `UsernamePasswordAuthenticationToken.unauthenticated(email, password)` hoặc `BearerTokenAuthenticationToken(token)`.
- **Sau khi xác thực**: chứa **principal** (người dùng, hoặc `Jwt`), **authorities** (danh sách quyền), `isAuthenticated() == true`; mật khẩu (credentials) bị xoá.

Luồng xác thực:

1. Filter xác thực trích thông tin từ request, tạo `Authentication` chưa xác thực.
2. Gọi **`AuthenticationManager.authenticate()`**. Cài đặt thường dùng là **`ProviderManager`**: duyệt danh sách **`AuthenticationProvider`**, provider nào `supports()` loại `Authentication` này thì gọi nó.
3. Provider làm việc thật: `DaoAuthenticationProvider` tải người dùng qua `UserDetailsService` và kiểm tra mật khẩu bằng `PasswordEncoder`; `JwtAuthenticationProvider` giải mã và kiểm tra token bằng `JwtDecoder`, rồi chuyển claim thành quyền.
4. Thành công: trả `Authentication` đã xác thực. Thất bại: ném `AuthenticationException` (`BadCredentialsException`, `InvalidBearerTokenException`...).
5. Filter đặt kết quả vào `SecurityContextHolder` (và vào session nếu là luồng có session).

Request mang JWT đi qua chuỗi như sau:

```flow
title: Request mang JWT đi qua filter chain tới controller
actors: Client, FilterChainProxy, JwtAuthenticationProvider, OrderController
Client -> FilterChainProxy: GET /api/orders/5001, Authorization: Bearer eyJ...
FilterChainProxy -> FilterChainProxy: chọn chuỗi có securityMatcher /api/** | Chỉ chuỗi đầu tiên khớp được chạy.
FilterChainProxy -> FilterChainProxy: SecurityContextHolderFilter: chuỗi STATELESS, context rỗng | Không đọc session.
FilterChainProxy -> JwtAuthenticationProvider: BearerTokenAuthenticationFilter gọi authenticate(token) qua ProviderManager
JwtAuthenticationProvider -> JwtAuthenticationProvider: JwtDecoder kiểm tra chữ ký, exp, iss, aud; chuyển scope thành SCOPE_* | Lỗi: ném InvalidBearerTokenException.
JwtAuthenticationProvider --> FilterChainProxy: JwtAuthenticationToken đã xác thực
FilterChainProxy -> FilterChainProxy: đặt vào SecurityContextHolder | Code phía sau đọc được bằng @AuthenticationPrincipal.
FilterChainProxy -> FilterChainProxy: AuthorizationFilter: có SCOPE_orders:read, cho qua
FilterChainProxy -> OrderController: DispatcherServlet gọi controller | Cùng thread, cùng SecurityContext.
OrderController --> Client: 200
FilterChainProxy -> FilterChainProxy: kết thúc request: xoá SecurityContextHolder | Thread trở về pool sạch.
```

Hệ quả thực tế: để thêm một kiểu xác thực mới (API key cho đối tác), viết **một filter** trích thông tin và **một provider** kiểm tra, rồi để `ProviderManager` nối chúng. Tách như vậy cho phép test provider riêng mà không cần request HTTP.

### 3.4 SecurityContextHolder

`SecurityContextHolder` giữ `SecurityContext` (bọc `Authentication`) của request hiện tại. Chiến lược mặc định là **`ThreadLocal`**: mỗi thread một context. Hệ quả:

1. Code ở bất kỳ tầng nào trên cùng thread đọc được người dùng hiện tại: `SecurityContextHolder.getContext().getAuthentication()`, hoặc trong controller dùng `@AuthenticationPrincipal`.
2. Chuyển sang thread khác (`@Async`, `CompletableFuture.supplyAsync`, thread pool tự tạo) thì **mất context**, trừ khi truyền theo bằng `DelegatingSecurityContextExecutor` hoặc `TaskDecorator` (bài [Mô hình đồng thời trong Spring](spring-concurrency-models)).
3. Với WebFlux, không dùng `ThreadLocal` mà dùng `ReactiveSecurityContextHolder`, gắn vào `Context` của Reactor.

Khi tự đặt context, Spring Security 6 khuyến nghị tạo context **mới** thay vì sửa context hiện có, để tránh điều kiện tranh chấp giữa các thread dùng chung:

```java
SecurityContext context = SecurityContextHolder.createEmptyContext();
context.setAuthentication(authentication);
SecurityContextHolder.setContext(context);
```

Hệ quả thực tế: không lưu `Authentication` vào biến tĩnh hay bean singleton; luôn đọc từ `SecurityContextHolder` hoặc tham số của method.

### 3.5 Phân quyền theo request: AuthorizationFilter

`authorizeHttpRequests` tạo một **`RequestMatcherDelegatingAuthorizationManager`**: danh sách cặp (matcher, quy tắc), duyệt **theo thứ tự khai báo**, quy tắc đầu tiên khớp được áp dụng. Vì vậy quy tắc cụ thể phải đứng trước quy tắc chung, và `anyRequest()` đứng cuối.

Các quy tắc thường dùng:

- `permitAll()`, `denyAll()`, `authenticated()`.
- `hasRole("ADMIN")`: kiểm tra authority `ROLE_ADMIN` (tự thêm tiền tố `ROLE_`).
- `hasAuthority("SCOPE_orders:read")`: so khớp nguyên chuỗi.
- `access(AuthorizationManager)`: quy tắc tự viết.

Hai điểm khác Spring Security 5:

1. `AuthorizationFilter` thay `FilterSecurityInterceptor`, dùng `AuthorizationManager` thay cho bộ "voter".
2. Mặc định áp dụng cho **mọi loại dispatch** (`REQUEST`, `ERROR`, `FORWARD`...). Trang lỗi `/error` mà Spring Boot chuyển tới khi có exception cũng bị kiểm tra; nếu không `permitAll` cho `/error`, một lỗi 500 với người dùng ẩn danh có thể biến thành 401.

Hệ quả thực tế: quy tắc theo đường dẫn chỉ biết **chức năng** (ai được gọi endpoint nào). Quyền theo **dữ liệu** (đơn này của ai) cần method security hoặc điều kiện trong truy vấn (bài [Mô hình phân quyền](authorization-models)).

### 3.6 ExceptionTranslationFilter: 401 hay 403

`ExceptionTranslationFilter` bọc phần còn lại của chuỗi trong `try/catch`, và phân loại:

1. **`AuthenticationException`** (xác thực thất bại): gọi **`AuthenticationEntryPoint`**. Với resource server JWT là `BearerTokenAuthenticationEntryPoint` trả **401** kèm header `WWW-Authenticate: Bearer error="invalid_token"`; với form login là chuyển hướng tới trang đăng nhập; với HTTP Basic là 401 kèm `WWW-Authenticate: Basic`.
2. **`AccessDeniedException`** (phân quyền từ chối), tuỳ người dùng hiện tại:
   - Đang **ẩn danh** (`AnonymousAuthenticationToken`) hoặc chỉ "remember-me": coi như chưa xác thực, gọi `AuthenticationEntryPoint`, tức **401** (hoặc chuyển hướng đăng nhập). Trước đó, request được lưu vào `RequestCache` để quay lại sau khi đăng nhập.
   - Đã **xác thực đầy đủ**: gọi **`AccessDeniedHandler`**, mặc định trả **403**.

```flow
title: Request thiếu quyền: 401 và 403 được sinh ra ở đâu
actors: Client, BearerTokenAuthenticationFilter, ExceptionTranslationFilter, AuthorizationFilter
Client -> BearerTokenAuthenticationFilter: POST /api/admin/refunds, không có header Authorization
BearerTokenAuthenticationFilter -> ExceptionTranslationFilter: không có token: bỏ qua, AnonymousAuthenticationFilter đặt người dùng ẩn danh
ExceptionTranslationFilter -> AuthorizationFilter: tiếp tục chuỗi bên trong try/catch
AuthorizationFilter -x ExceptionTranslationFilter: AccessDeniedException: cần ROLE_ADMIN | Quy tắc hasRole không thoả.
ExceptionTranslationFilter -> Client: người dùng là ẩn danh: entry point trả 401 + WWW-Authenticate: Bearer | "Hãy xác thực trước", không phải "bạn bị cấm".
Client -> BearerTokenAuthenticationFilter: gửi lại với token của khách hàng thường | Token hợp lệ, có SCOPE_orders:read nhưng không có ROLE_ADMIN.
AuthorizationFilter -x ExceptionTranslationFilter: AccessDeniedException
ExceptionTranslationFilter -> Client: người dùng đã xác thực: AccessDeniedHandler trả 403 | Danh tính rõ ràng nhưng không đủ quyền.
note: Token hết hạn: BearerTokenAuthenticationFilter ném AuthenticationException ngay, entry point trả 401 invalid_token
```

Một chi tiết: lỗi xác thực của `BearerTokenAuthenticationFilter` (token sai, hết hạn) được chính filter này xử lý qua `AuthenticationFailureHandler` của nó, gọi cùng entry point, nên kết quả cũng là 401.

Hệ quả thực tế: sự cố thứ tư ở mục 1.1 (403 khi token hết hạn) xảy ra vì một filter tự viết bắt exception giải mã token rồi bỏ qua, để request đi tiếp như **đã xác thực một phần**. Filter xác thực không được nuốt lỗi; ném `AuthenticationException` để luồng chuẩn trả 401.

### 3.7 Method security

`@EnableMethodSecurity` (Spring Security 6, thay `@EnableGlobalMethodSecurity`) bật `@PreAuthorize`, `@PostAuthorize`, `@PreFilter`, `@PostFilter` theo mặc định; `@Secured` và `@RolesAllowed` cần bật thêm bằng thuộc tính.

Cơ chế dựa trên **AOP proxy**:

1. Spring tạo proxy cho bean có method được đánh dấu.
2. Lời gọi từ bean **khác** đi qua proxy; `AuthorizationManagerBeforeMethodInterceptor` đánh giá biểu thức SpEL của `@PreAuthorize` với `authentication` hiện tại và tham số method (`#orderId`).
3. Biểu thức sai: ném `AccessDeniedException`; khi được gọi trong request web, `ExceptionTranslationFilter` chuyển thành 403 (hoặc 401 nếu ẩn danh).
4. `@PostAuthorize` chạy **sau** method, kiểm tra giá trị trả về (`returnObject.customerId == authentication.name`).

Vì dựa trên proxy, **lời gọi trong cùng class không đi qua proxy** (*self-invocation*), nên không được kiểm tra; đây là sự cố thứ ba ở mục 1.1. Cùng giới hạn áp dụng với `@Transactional` (bài [AOP và proxy](spring-aop-proxy)).

Hệ quả thực tế: đặt `@PreAuthorize` trên method **public** của bean được gọi từ bên ngoài (thường là service), và không gọi method có kiểm tra quyền từ method khác trong cùng class. Nếu cần, tách sang bean riêng.

## 4. Sử dụng trong thực tế

Phần này cấu hình Spring Security cho ShopNow: hai chuỗi filter, filter API key cho đối tác, response lỗi dạng JSON, method security với bean kiểm tra quyền, cùng cách gỡ lỗi và kiểm thử.

### 4.1 Hai SecurityFilterChain trong một ứng dụng

Ứng dụng có API dùng JWT (`/api/**`) và trang quản trị dùng form login (`/admin/**`):

```java
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    @Order(1)
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        http.securityMatcher("/api/**")                                   // chỉ áp dụng cho API
            .authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.GET, "/api/products/**").permitAll()
                .anyRequest().authenticated())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.disable())
            .oauth2ResourceServer(rs -> rs.jwt(Customizer.withDefaults()));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain admin(HttpSecurity http) throws Exception {
        http.securityMatcher("/admin/**", "/login", "/logout")
            .authorizeHttpRequests(a -> a
                .requestMatchers("/login").permitAll()
                .anyRequest().hasRole("STAFF"))
            .formLogin(f -> f.loginPage("/login").defaultSuccessUrl("/admin", true))
            .logout(Customizer.withDefaults());
        return http.build();
    }

    @Bean
    @Order(3)
    SecurityFilterChain fallback(HttpSecurity http) throws Exception {
        http.authorizeHttpRequests(a -> a
                .requestMatchers("/error", "/actuator/health").permitAll()
                .anyRequest().denyAll());                                  // đường dẫn lạ: từ chối
        return http.build();
    }
}
```

Các điểm quyết định:

1. **`securityMatcher` ở mỗi chuỗi trừ chuỗi cuối**: `FilterChainProxy` chọn chuỗi đầu tiên khớp, nên chuỗi API (thứ tự 1) không bao giờ áp dụng form login cho `/api/**`, sửa sự cố đầu tiên ở mục 1.1.
2. **Chuỗi dự phòng `denyAll`**: mọi đường dẫn không thuộc API hay quản trị bị từ chối, theo nguyên tắc từ chối mặc định.
3. **`/error` được mở**: tránh lỗi 500 bị biến thành 401 do dispatch `ERROR` cũng bị kiểm tra.
4. **CSRF chỉ tắt ở chuỗi API** (xác thực bằng header); chuỗi quản trị dùng cookie session nên giữ CSRF.

Kiểm chứng: bật log ở mức `DEBUG` cho `org.springframework.security` lúc khởi động để xem danh sách filter của từng chuỗi, và gọi `/api/orders` không token, kỳ vọng 401 chứ không phải 302 tới `/login`.

### 4.2 Filter API key cho đối tác, đặt đúng chỗ

```java
public class PartnerApiKeyFilter extends OncePerRequestFilter {
    private final AuthenticationManager partnerAuth;
    private final AuthenticationEntryPoint entryPoint;

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String key = req.getHeader("X-Api-Key");
        if (key == null) {                                          // không có khoá: để filter khác xử lý
            chain.doFilter(req, res);
            return;
        }
        try {
            Authentication result = partnerAuth.authenticate(new PartnerKeyAuthentication(key));
            SecurityContext ctx = SecurityContextHolder.createEmptyContext();
            ctx.setAuthentication(result);
            SecurityContextHolder.setContext(ctx);
        } catch (AuthenticationException e) {
            SecurityContextHolder.clearContext();
            entryPoint.commence(req, res, e);                       // 401 ngay, không nuốt lỗi
            return;
        }
        chain.doFilter(req, res);
    }
}
```

```java
@Bean
@Order(0)
SecurityFilterChain partner(HttpSecurity http, PartnerKeyAuthenticationProvider provider) throws Exception {
    AuthenticationManager partnerAuth = new ProviderManager(provider);
    http.securityMatcher("/partner/**")
        .addFilterBefore(new PartnerApiKeyFilter(partnerAuth, new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)),
                         AuthorizationFilter.class)
        .authorizeHttpRequests(a -> a.anyRequest().hasRole("PARTNER"))
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(c -> c.disable());
    return http.build();
}
```

Các điểm quyết định:

1. **Không đánh dấu filter là `@Component`**: Spring Boot tự đăng ký mọi bean kiểu `Filter` vào filter chain của Servlet container, nên filter sẽ chạy một lần ở đó (cho mọi đường dẫn) và một lần trong chuỗi bảo mật, đúng sự cố thứ hai ở mục 1.1. Nếu buộc phải là bean, tắt đăng ký Servlet bằng một `FilterRegistrationBean` với `setEnabled(false)`.
2. **`OncePerRequestFilter`** bảo đảm chạy một lần mỗi request kể cả khi có forward nội bộ.
3. **Lỗi xác thực trả 401 ngay** qua entry point, không để request đi tiếp với context rỗng.
4. **Provider riêng** (`PartnerKeyAuthenticationProvider`) tra hash của API key trong database, trả `Authentication` với `ROLE_PARTNER` và id đối tác; test được độc lập.

### 4.3 Response 401 và 403 dạng JSON

Client mobile cần body thống nhất thay vì body rỗng:

```java
@Component
public class ProblemJsonSecurityHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {
    private final ObjectMapper json;
    private final BearerTokenAuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();

    @Override
    public void commence(HttpServletRequest req, HttpServletResponse res, AuthenticationException e)
            throws IOException {
        bearer.commence(req, res, e);                                // giữ header WWW-Authenticate chuẩn
        write(res, HttpStatus.UNAUTHORIZED, "Cần đăng nhập hoặc token không hợp lệ");
    }

    @Override
    public void handle(HttpServletRequest req, HttpServletResponse res, AccessDeniedException e)
            throws IOException {
        res.setStatus(HttpStatus.FORBIDDEN.value());
        write(res, HttpStatus.FORBIDDEN, "Bạn không có quyền thực hiện thao tác này");
    }

    private void write(HttpServletResponse res, HttpStatus status, String title) throws IOException {
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setTitle(title);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(res.getOutputStream(), pd);
    }
}
```

Gắn vào chuỗi API: `.oauth2ResourceServer(rs -> rs.jwt(...).authenticationEntryPoint(handlers).accessDeniedHandler(handlers))` và `.exceptionHandling(e -> e.authenticationEntryPoint(handlers).accessDeniedHandler(handlers))`. Các điểm quyết định:

1. **Gắn ở cả hai chỗ**: lỗi token do `BearerTokenAuthenticationFilter` xử lý bằng entry point cấu hình trong `oauth2ResourceServer`; lỗi phân quyền đi qua `exceptionHandling`.
2. **Không đưa chi tiết lỗi** ("chữ ký sai", "hết hạn lúc...") vào body; header `WWW-Authenticate` đã đủ cho client biết `invalid_token`.
3. **Lỗi trong filter không tới `@ControllerAdvice`**: `@ExceptionHandler` chỉ bắt lỗi xảy ra trong `DispatcherServlet`; lỗi bảo mật xảy ra trước đó phải xử lý ở đây.

### 4.4 Method security với bean kiểm tra quyền

```java
@Component("orderAccess")
public class OrderAccess {
    private final OrderRepository orders;

    public boolean canCancel(Authentication auth, long orderId) {
        if (auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_STAFF"))) {
            return true;
        }
        return orders.existsByIdAndCustomerIdAndStatus(orderId, Long.parseLong(auth.getName()), OrderStatus.PLACED);
    }
}

@Service
public class OrderService {
    @PreAuthorize("@orderAccess.canCancel(authentication, #orderId)")
    @Transactional
    public void cancel(long orderId, String reason) { /* ... */ }
}

@Service
public class OrderExpiryJob {
    private final OrderService orderService;                       // bean khác: lời gọi đi qua proxy

    @Scheduled(cron = "0 */5 * * * *")
    public void cancelExpired() {
        runAsSystem(() -> expiredIds().forEach(id -> orderService.cancel(id, "expired")));
    }
}
```

Các điểm quyết định:

1. **Logic quyền nằm trong bean có tên**, gọi từ SpEL bằng `@orderAccess`; biểu thức ngắn, logic test được bằng unit test thường.
2. **Tách job ra bean riêng**: lời gọi `orderService.cancel()` đi qua proxy nên được kiểm tra, sửa sự cố thứ ba ở mục 1.1. Job chạy không có request nên phải đặt một danh tính hệ thống (`runAsSystem` tạo context với `ROLE_STAFF` rồi xoá sau khi xong).
3. **Tên tham số `#orderId`** cần thông tin tên tham số lúc biên dịch: Spring Boot đã cấu hình `-parameters` cho Maven và Gradle; nếu biên dịch theo cách khác, dùng `@P("orderId")`.

### 4.5 Gỡ lỗi cấu hình

1. **Log khởi động**: `logging.level.org.springframework.security=DEBUG` in danh sách filter của từng chuỗi. Ở mức `TRACE`, mỗi request in ra filter nào đang chạy, chuỗi nào được chọn, quyết định phân quyền.
2. **`@EnableWebSecurity(debug = true)`**: in chi tiết request và chuỗi filter ra log; **chỉ dùng ở máy dev**, vì log chứa header và có thể chứa dữ liệu nhạy cảm.
3. **Đọc header phản hồi**: `WWW-Authenticate: Bearer error="invalid_token", error_description="..."` cho biết vì sao token bị từ chối (ở môi trường dev).
4. **Câu hỏi đầu tiên khi bị 401 hoặc 403 bất ngờ**: request được chuỗi nào xử lý, và người dùng có những authority nào. Đặt breakpoint ở `AuthorizationFilter.doFilter` hoặc in `authentication.getAuthorities()` trong một endpoint debug.

### 4.6 Kiểm thử

```java
@SpringBootTest
@AutoConfigureMockMvc
class SecurityRulesTest {
    @Autowired MockMvc mvc;
    @Autowired OrderService orderService;

    @Test
    void apiWithoutTokenReturns401NotRedirect() throws Exception {
        mvc.perform(get("/api/orders")).andExpect(status().isUnauthorized())
           .andExpect(header().string("WWW-Authenticate", startsWith("Bearer")));
    }

    @Test
    void adminPageRedirectsToLogin() throws Exception {
        mvc.perform(get("/admin")).andExpect(status().is3xxRedirection())
           .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test
    @WithMockUser(username = "42", roles = "CUSTOMER")
    void customerCannotCancelOthersOrder() {
        assertThatThrownBy(() -> orderService.cancel(9999L, "test"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void unknownPathIsDenied() throws Exception {
        mvc.perform(get("/internal/debug").with(user("staff").roles("STAFF")))
           .andExpect(status().isForbidden());
    }
}
```

Các test này kiểm chứng đúng các quyết định của mục 4.1 và 4.4: chuỗi được chọn đúng (401 chứ không chuyển hướng), method security chạy khi gọi qua proxy, và chuỗi dự phòng từ chối đường dẫn lạ. `@WithMockUser` đặt context giả cho test gọi thẳng service; `with(user(...))` và `with(jwt())` dùng cho test qua `MockMvc`.

### 4.7 Nâng cấp từ Spring Security 5 lên 6: những chỗ hay làm hỏng

Phần lớn dịch vụ cũ của ShopNow viết trên Spring Boot 2 và Spring Security 5. Khi nâng lên Boot 3 và Security 6, đội lập danh sách các thay đổi ảnh hưởng tới hành vi, không chỉ tới việc biên dịch:

| Spring Security 5 | Spring Security 6 | Hậu quả nếu bỏ sót |
|---|---|---|
| Kế thừa `WebSecurityConfigurerAdapter` | Khai báo bean `SecurityFilterChain` | Không biên dịch được (lớp đã bị xoá) |
| `authorizeRequests`, `antMatchers` | `authorizeHttpRequests`, `requestMatchers` | Quy tắc cũ dùng cơ chế voter đã bị loại bỏ dần |
| `@EnableGlobalMethodSecurity(prePostEnabled = true)` | `@EnableMethodSecurity` (bật sẵn pre/post) | Annotation cũ vẫn chạy nhưng không dùng `AuthorizationManager` mới |
| Context tự lưu vào session sau request | Phải lưu tường minh (`saveContext`) | Endpoint đăng nhập tự viết "thành công" nhưng request sau vẫn ẩn danh |
| Chỉ kiểm tra dispatch `REQUEST` | Kiểm tra mọi dispatch | Trang `/error` bị chặn, lỗi 500 thành 401 |
| `javax.servlet` | `jakarta.servlet` | Filter tự viết phải đổi import |

Các điểm quyết định:

1. **Nâng theo hai bước**: lên Spring Security 5.8 trước (bản này có sẵn các API của 6 và cờ để bật dần hành vi mới), sửa hết cảnh báo, rồi mới lên 6.
2. **Viết cấu hình bằng lambda DSL** (`http.csrf(c -> c.disable())` thay vì `http.csrf().disable().and()`): cú pháp nối bằng `and()` đã bị đánh dấu deprecated và bị loại bỏ ở Spring Security 7.
3. **Chạy lại bộ test bảo mật ở mục 4.6** sau khi nâng cấp: chúng bắt được đúng các thay đổi hành vi như session không lưu hay `/error` bị chặn, những thứ trình biên dịch không phát hiện.

## 5. Bẫy thường gặp và sự cố

### 5.1 Chuỗi không có securityMatcher đứng đầu

- **Triệu chứng:** cấu hình của chuỗi thứ hai không có tác dụng; API chuyển hướng sang `/login`.
- **Nguyên nhân:** chuỗi đầu khớp mọi request.
- **Cách phát hiện:** log `TRACE` cho thấy chuỗi được chọn.
- **Cách sửa:** `securityMatcher` cho mọi chuỗi trừ chuỗi cuối, `@Order` rõ ràng.

### 5.2 Filter tự viết là bean

- **Triệu chứng:** filter chạy hai lần, chạy cả cho đường dẫn ngoài chuỗi bảo mật.
- **Cách sửa:** tạo filter bằng `new` trong cấu hình chuỗi, hoặc tắt đăng ký Servlet bằng `FilterRegistrationBean`.

### 5.3 Self-invocation với @PreAuthorize

- **Triệu chứng:** kiểm tra quyền bị bỏ qua khi method được gọi từ method khác trong cùng class.
- **Cách sửa:** gọi qua bean khác; viết test gọi đúng đường đi thực tế.

### 5.4 Filter nuốt lỗi xác thực

- **Triệu chứng:** token hết hạn nhưng nhận 403, hoặc request chạy như ẩn danh.
- **Cách sửa:** ném `AuthenticationException` hoặc gọi entry point; không `catch` rồi đi tiếp.

:::pitfall Thứ tự quy tắc trong authorizeHttpRequests
`anyRequest().authenticated()` đặt trước `requestMatchers("/api/products/**").permitAll()` làm quy tắc mở không bao giờ được xét, vì quy tắc đầu tiên khớp thắng. Spring Security 6 báo lỗi lúc khởi động nếu `anyRequest()` không đứng cuối, nhưng hai `requestMatchers` chồng nhau vẫn có thể bị đặt sai thứ tự mà không có cảnh báo.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Nơi đặt kiểm tra quyền | Ưu | Nhược | Dùng cho |
|---|---|---|---|
| `authorizeHttpRequests` | Tập trung, nhìn thấy toàn bộ | Chỉ biết đường dẫn và vai trò | Quyền theo chức năng |
| `@PreAuthorize` | Gần nghiệp vụ, biết tham số | Rải rác, phụ thuộc proxy | Quyền theo dữ liệu, thao tác nhạy cảm |
| Điều kiện trong truy vấn | Không thể quên, không đọc dữ liệu thừa | Lẫn vào tầng dữ liệu | Lọc danh sách, chống IDOR |

| Một chuỗi hay nhiều chuỗi | Khi nào |
|---|---|
| Một chuỗi | Một kiểu xác thực cho mọi đường dẫn |
| Nhiều chuỗi | Kiểu xác thực khác nhau (JWT, session, API key), chính sách CSRF hay session khác nhau |

## 7. Góc phỏng vấn

:::interview "Spring Security filter chain hoạt động thế nào từ lúc request tới controller?"
Container gọi `DelegatingFilterProxy` (Boot đăng ký, thứ tự -100), chuyển cho bean `FilterChainProxy`; nó chọn `SecurityFilterChain` đầu tiên có `securityMatcher` khớp và chạy các filter theo thứ tự cố định: `SecurityContextHolderFilter` nạp context, header, CORS, CSRF, logout, các filter xác thực (form, bearer token) gọi `AuthenticationManager` → `ProviderManager` → `AuthenticationProvider` rồi đặt kết quả vào `SecurityContextHolder`, `AnonymousAuthenticationFilter`, `ExceptionTranslationFilter`, cuối cùng `AuthorizationFilter` kiểm tra quy tắc; qua hết thì tới `DispatcherServlet`. Kết thúc request, context bị xoá. Điểm cộng: nhiều chuỗi và `@Order`, filter tự viết không nên là bean, `ThreadLocal` mất khi sang thread khác.
:::

:::interview "401 và 403 khác nhau thế nào? Spring Security sinh ra chúng ở đâu?"
401 là chưa xác thực hoặc xác thực thất bại; 403 là đã xác thực nhưng không đủ quyền. `ExceptionTranslationFilter` bắt `AuthenticationException` và gọi `AuthenticationEntryPoint` (401 với `WWW-Authenticate`, hoặc chuyển hướng đăng nhập); bắt `AccessDeniedException` thì nếu người dùng ẩn danh vẫn gọi entry point (401), nếu đã xác thực thì gọi `AccessDeniedHandler` (403). Lỗi token sai hoặc hết hạn do `BearerTokenAuthenticationFilter` xử lý qua cùng entry point, cho 401.
:::

:::interview "@PreAuthorize hoạt động thế nào? Vì sao gọi nội bộ trong cùng class không được kiểm tra?"
`@EnableMethodSecurity` tạo AOP proxy; `AuthorizationManagerBeforeMethodInterceptor` đánh giá SpEL với `authentication` và tham số trước khi gọi method, sai thì ném `AccessDeniedException`. Lời gọi `this.cancel()` trong cùng class không đi qua proxy nên không bị chặn, giống `@Transactional`. Sửa bằng cách gọi qua bean khác; đưa logic quyền vào bean có tên (`@orderAccess.canCancel(authentication, #id)`) để test được.
:::

## Key takeaways

- Spring Security là chuỗi filter Servlet: `DelegatingFilterProxy` → `FilterChainProxy` → chuỗi đầu tiên có `securityMatcher` khớp.
- Thứ tự filter cố định; filter tự viết chèn tương đối với filter có sẵn và không nên là bean.
- Xác thực: filter trích thông tin, `ProviderManager` giao cho provider phù hợp, kết quả vào `SecurityContextHolder` (`ThreadLocal`).
- `ExceptionTranslationFilter` trả 401 cho chưa xác thực hoặc ẩn danh, 403 cho đã xác thực mà thiếu quyền.
- Method security dựa trên proxy: không áp dụng cho lời gọi trong cùng class; đặt logic quyền trong bean riêng.
