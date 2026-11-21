---
id: art-session-authentication
slug: session-authentication
title: "Xác thực bằng session: cookie, HttpOnly, SameSite và session fixation"
summary: "Xác thực bằng session hoạt động thế nào: session id ngẫu nhiên, cookie với HttpOnly, Secure, SameSite, lưu SecurityContext trong Spring Security 6, session fixation, hết hạn, đăng xuất và Spring Session trên Redis."
topic: security
subtopic: "Nền tảng"
level: basic
readTimeMin: 22
tags: [session, cookie, httponly, samesite, session-fixation, spring-session, spring-security]
updatedAt: 2026-11-13
relatedQuestions: [q-security-10, q-security-11]
relatedArticles: [security-fundamentals, password-storage, jwt-token-auth, web-security-xss-csrf-cors, oidc-sso, spring-security-architecture]
---

HTTP không nhớ gì giữa hai request. Sau khi người dùng nhập đúng mật khẩu, server cần một cách để nhận ra họ ở hàng trăm request tiếp theo mà không bắt nhập lại. Cách lâu đời và vẫn rất phổ biến là **session**: server giữ trạng thái đăng nhập, trình duyệt giữ một mã định danh trong cookie. Cơ chế đơn giản, nhưng mỗi thuộc tính cookie bị quên là một cửa cho kẻ tấn công. Bài này đi qua cơ chế đó trong Spring Security 6 và những chỗ hay sai.

## 1. Tổng quan: xác thực bằng session là gì và tại sao cần

Mục này trả lời: session giải quyết vấn đề gì, nó gồm những phần nào, và khi nào nên chọn nó thay vì token.

### 1.1 Vấn đề cần giải quyết

Trang quản trị cho người bán của **ShopNow** dùng đăng nhập bằng session. Ba sự cố trong năm đầu:

- Khi chạy thêm instance thứ hai sau load balancer, người bán bị đăng xuất ngẫu nhiên: session nằm trong bộ nhớ của instance thứ nhất, request sang instance thứ hai không tìm thấy.
- Một lỗi XSS ở trang mô tả sản phẩm cho phép chạy JavaScript lạ; đoạn script đọc `document.cookie` và gửi session id ra ngoài, kẻ tấn công dùng nó để đăng nhập thay người bán.
- Người bán đổi mật khẩu sau khi nghi bị lộ, nhưng phiên đăng nhập của kẻ tấn công trên máy khác vẫn còn hiệu lực thêm nhiều ngày.

### 1.2 Xác thực bằng session là gì

Sau khi người dùng chứng minh danh tính (thường bằng mật khẩu), server:

1. Tạo một **session**: một bản ghi phía server chứa thông tin đăng nhập (người dùng là ai, có vai trò gì).
2. Sinh một **session id** ngẫu nhiên, không đoán được, làm khoá tra bản ghi đó.
3. Gửi session id cho trình duyệt trong **cookie**. Trình duyệt tự gửi lại cookie này ở mọi request tới cùng tên miền.
4. Ở mỗi request, server đọc session id từ cookie, tra bản ghi, biết người dùng là ai.

Hình dung quầy gửi đồ ở siêu thị. Bạn gửi túi (thông tin đăng nhập), nhận một thẻ số (session id). Thẻ không chứa gì về túi; túi nằm ở quầy (server). Ai cầm thẻ là lấy được túi, nên thẻ phải khó làm giả (ngẫu nhiên), không được để người khác nhìn thấy (`HttpOnly`, `Secure`), và quầy phải đổi thẻ mới khi bạn đổi túi (session fixation). Khi bạn về, quầy huỷ thẻ (đăng xuất).

### 1.3 Dùng để làm gì

- **Ứng dụng web truyền thống và trang quản trị**: trình duyệt quản lý cookie tự động, không cần JavaScript xử lý token.
- **Thu hồi tức thì**: xoá bản ghi session là người dùng bị đăng xuất ngay, điều mà token tự chứa khó làm (bài [JWT](jwt-token-auth)).
- **Backend cho SPA (mẫu BFF)**: SPA nói chuyện với một backend cùng tên miền bằng cookie session; backend giữ token OAuth2 ở phía server.

### 1.4 Khi nào nên dùng session và khi nào không

Session hợp khi client là **trình duyệt** gọi tới **cùng tên miền** (hoặc tên miền con) với server. Nó kém hợp với API cho ứng dụng mobile, cho đối tác, hay cho các service gọi nhau: những client này không có cơ chế cookie tự nhiên, và mỗi request phải tra kho session. Khi đó dùng token (bài [JWT](jwt-token-auth), [OAuth2](oauth2-pkce)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Nền tảng bảo mật](security-fundamentals), [Lưu mật khẩu](password-storage), [REST API với Spring MVC](spring-mvc-rest-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: cookie và các thuộc tính; session id và kho session; luồng đăng nhập trong Spring Security 6; session fixation; hết hạn và đăng xuất; session khi chạy nhiều instance.
- **Mục 4**: cấu hình cookie, endpoint đăng nhập JSON, Spring Session trên Redis, đăng xuất và thu hồi mọi phiên khi đổi mật khẩu, kiểm thử.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Session** | Trạng thái đăng nhập lưu phía server | Bản ghi chứa `SecurityContext` |
| **Session id** | Khoá ngẫu nhiên tra session | `JSESSIONID=9F2C...` |
| **Cookie** | Cặp tên–giá trị server yêu cầu trình duyệt lưu và gửi lại | `Set-Cookie: SESSION=...` |
| **`HttpOnly`** | JavaScript không đọc được cookie | Chặn script XSS lấy session id |
| **`Secure`** | Cookie chỉ gửi qua HTTPS | Không lộ trên Wi-Fi công cộng |
| **`SameSite`** | Giới hạn gửi cookie trong request khởi tạo từ trang khác | `Lax`, `Strict`, `None` |
| **Session fixation** | Kẻ tấn công ép nạn nhân dùng session id mà họ biết trước | Gửi liên kết kèm id |
| **Idle / absolute timeout** | Hết hạn khi không hoạt động / sau thời gian cố định | 30 phút / 12 giờ |
| **Spring Session** | Thư viện lưu session vào kho ngoài | Redis, JDBC |

**Mô hình tư duy:** session id là **mật khẩu tạm thời**. Ai có nó là người dùng đó, cho tới khi session hết hạn. Mọi biện pháp trong bài đều nhằm giữ mật khẩu tạm thời này không bị đọc, không bị đoán, không bị ép dùng, và không sống lâu hơn cần thiết.

## 3. Cơ chế hoạt động

Mục này đi từ cookie, qua cách Spring Security lưu trạng thái đăng nhập, tới các tấn công nhắm vào session và cách chạy session trên nhiều instance.

### 3.1 Cookie và các thuộc tính

Server đặt cookie bằng header `Set-Cookie`; trình duyệt lưu và tự gửi lại trong header `Cookie` cho mọi request khớp tên miền và đường dẫn:

```text
Set-Cookie: SESSION=YzQ1Mjk0ZGQtNjBi...; Path=/; HttpOnly; Secure; SameSite=Lax; Max-Age=1800
```

Ý nghĩa từng thuộc tính:

1. **`Domain`**: không đặt thì cookie chỉ gửi cho đúng host đã đặt nó (an toàn nhất). Đặt `Domain=shopnow.vn` thì gửi cho cả mọi tên miền con, kể cả tên miền con do bên thứ ba vận hành.
2. **`Path`**: đường dẫn áp dụng; thường là `/`.
3. **`Max-Age` / `Expires`**: không có thì là **cookie phiên trình duyệt**, mất khi đóng trình duyệt (tuỳ trình duyệt có khôi phục phiên hay không); có thì cookie lưu lâu dài tới thời điểm đó.
4. **`HttpOnly`**: JavaScript không đọc được qua `document.cookie`. Không chặn được XSS, nhưng chặn script XSS **lấy cắp** session id để dùng ở máy khác.
5. **`Secure`**: chỉ gửi qua HTTPS. Thiếu nó, một request HTTP thường (do người dùng gõ `http://`, hoặc do kẻ ở cùng mạng chèn vào) làm lộ cookie trên đường truyền.
6. **`SameSite`**: kiểm soát việc gửi cookie khi request được khởi tạo từ **trang khác** (cross-site):
   - `Strict`: không bao giờ gửi trong request cross-site, kể cả khi bấm liên kết từ email sang ShopNow (người dùng thấy như chưa đăng nhập ở lượt mở đầu tiên).
   - `Lax`: gửi khi điều hướng cấp cao nhất bằng `GET` (bấm liên kết), không gửi trong `POST` cross-site, `fetch`, ảnh, iframe. Chrome và các trình duyệt dựa trên Chromium coi cookie không khai báo `SameSite` là `Lax`.
   - `None`: luôn gửi, bắt buộc kèm `Secure`; chỉ dùng khi thật sự cần cookie trong ngữ cảnh cross-site.
7. **Tiền tố `__Host-`**: cookie tên `__Host-SESSION` bị trình duyệt từ chối nếu thiếu `Secure`, có `Domain`, hoặc `Path` khác `/`; chặn tên miền con ghi đè cookie.

Hệ quả thực tế: cookie session nên có `HttpOnly`, `Secure`, `SameSite=Lax` (hoặc `Strict` cho trang quản trị), không đặt `Domain`. `SameSite` giảm mạnh rủi ro CSRF nhưng không thay hoàn toàn CSRF token (bài [XSS, CSRF, CORS](web-security-xss-csrf-cors)).

### 3.2 Session id và kho session

Session id phải **không đoán được**: Tomcat sinh 16 byte ngẫu nhiên bằng `SecureRandom` (32 ký tự hex); Spring Session dùng UUID ngẫu nhiên. Với 128 bit ngẫu nhiên, thử đoán là vô vọng; điểm yếu nằm ở chỗ khác: id bị **đọc** (thiếu `HttpOnly`, `Secure`, nằm trong URL hay log) hoặc bị **ép dùng** (session fixation).

Phía server, mặc định Tomcat lưu `HttpSession` trong bộ nhớ heap: một map từ id tới các thuộc tính. Mỗi request:

1. Đọc cookie `JSESSIONID` (tên mặc định của Servlet container).
2. Tra map; có thì cập nhật thời điểm truy cập cuối, không có hoặc đã hết hạn thì coi như chưa có session.
3. Code ứng dụng gọi `request.getSession()` để lấy, hoặc `getSession(true)` để tạo mới.

Hệ quả thực tế: không bao giờ đưa session id vào URL (`;jsessionid=...`): URL nằm trong log, lịch sử trình duyệt, header `Referer`. Spring Boot 3 mặc định chỉ theo dõi session bằng cookie (`server.servlet.session.tracking-modes` mặc định `cookie`).

### 3.3 Luồng đăng nhập trong Spring Security 6

Spring Security không lưu session trực tiếp; nó lưu **`SecurityContext`** (chứa đối tượng `Authentication`) qua một `SecurityContextRepository`. Mặc định là `HttpSessionSecurityContextRepository`, đặt context vào thuộc tính `SPRING_SECURITY_CONTEXT` của `HttpSession`.

```flow
title: Đăng nhập tạo session, các request sau gửi cookie
actors: Trình duyệt, Spring Security filters, AuthenticationManager, HttpSession
Trình duyệt -> Spring Security filters: POST /api/auth/login {email, password}
Spring Security filters -> AuthenticationManager: authenticate(email, password) | DaoAuthenticationProvider tải người dùng và kiểm tra hash mật khẩu.
AuthenticationManager --> Spring Security filters: Authentication với vai trò SELLER
Spring Security filters -> HttpSession: đổi session id, lưu SecurityContext | Đổi id là bước chống session fixation (mục 3.4).
Spring Security filters --> Trình duyệt: 200, Set-Cookie: SESSION=...; HttpOnly; Secure; SameSite=Lax
Trình duyệt -> Spring Security filters: GET /api/seller/products, Cookie: SESSION=... | Trình duyệt tự gửi cookie, JavaScript không cần làm gì.
Spring Security filters -> HttpSession: SecurityContextHolderFilter đọc SPRING_SECURITY_CONTEXT
HttpSession --> Spring Security filters: SecurityContext của người bán | Đặt vào SecurityContextHolder cho thread xử lý request này.
Spring Security filters -> Spring Security filters: AuthorizationFilter: vai trò SELLER được gọi endpoint này | Sau đó request tới controller.
```

Một thay đổi quan trọng ở Spring Security 6: `SecurityContextHolderFilter` chỉ **đọc** context; nó không tự lưu context lại vào session khi request kết thúc như `SecurityContextPersistenceFilter` của phiên bản 5. Các cơ chế đăng nhập có sẵn (`formLogin`, `oauth2Login`) tự lưu; nếu bạn tự viết endpoint đăng nhập JSON, bạn phải gọi `securityContextRepository.saveContext(...)` (mục 4.2), nếu không người dùng "đăng nhập thành công" nhưng request tiếp theo vẫn chưa đăng nhập.

Hệ quả thực tế: endpoint đăng nhập tự viết là nơi hay thiếu bước: lưu context, đổi session id. Dùng cơ chế có sẵn khi có thể; nếu tự viết, có test cho cả hai bước.

### 3.4 Session fixation

Tấn công session fixation diễn ra như sau:

```flow
title: Session fixation và cách đổi session id chặn lại
actors: Kẻ tấn công, Nạn nhân, ShopNow
Kẻ tấn công -> ShopNow: mở trang đăng nhập, nhận session id A (chưa đăng nhập)
Kẻ tấn công -> Nạn nhân: ép trình duyệt nạn nhân dùng session id A | Qua lỗ hổng cho phép đặt cookie (tên miền con bị chiếm, XSS) hoặc id trong URL ở hệ thống cũ.
Nạn nhân -> ShopNow: đăng nhập bằng mật khẩu của mình, gửi kèm cookie id A
ShopNow -> ShopNow: hệ thống có lỗi: gắn danh tính nạn nhân vào session A | Session A giờ là session đã đăng nhập của nạn nhân.
Kẻ tấn công -> ShopNow: gửi request với session id A | Kẻ tấn công đăng nhập dưới danh tính nạn nhân mà không cần mật khẩu.
note ShopNow: cách chặn: ngay khi đăng nhập thành công, đổi sang session id B mới, id A mất hiệu lực | Spring Security mặc định gọi HttpServletRequest.changeSessionId().
Kẻ tấn công -x ShopNow: request với id A: không có danh tính | Kẻ tấn công chỉ còn session chưa đăng nhập vô dụng.
```

Spring Security có bốn chế độ (`sessionManagement().sessionFixation()`):

- `changeSessionId()` (mặc định): giữ thuộc tính, đổi id bằng API Servlet 3.1.
- `migrateSession()`: tạo session mới và chép thuộc tính sang.
- `newSession()`: tạo session mới, không chép thuộc tính.
- `none()`: không làm gì, **không dùng**.

Hệ quả thực tế: quy tắc chung là **đổi session id mỗi khi mức đặc quyền thay đổi**: đăng nhập, xác thực thêm bằng MFA, chuyển sang chế độ quản trị.

### 3.5 Hết hạn và đăng xuất

Session cần ba loại kết thúc:

1. **Hết hạn khi không hoạt động** (*idle timeout*): `server.servlet.session.timeout`, mặc định 30 phút; mỗi request gia hạn lại. Trang quản trị có quyền cao nên đặt ngắn hơn.
2. **Hết hạn tuyệt đối** (*absolute timeout*): dù hoạt động liên tục, sau 12 giờ phải đăng nhập lại. Servlet container và Spring Session không có sẵn; ứng dụng lưu thời điểm đăng nhập vào session và kiểm tra trong một filter.
3. **Đăng xuất**: `LogoutFilter` của Spring Security xử lý `POST /logout`: huỷ session (`invalidate`), xoá `SecurityContext`, xoá cookie nếu cấu hình. Đăng xuất phải huỷ session **phía server**; chỉ xoá cookie ở trình duyệt thì ai đã sao chép session id vẫn dùng được.

Ngoài ra là **thu hồi theo sự kiện**: khi đổi mật khẩu, bị khoá tài khoản, hay phát hiện bất thường, huỷ **mọi** session của người dùng đó trên mọi thiết bị. Việc này cần tra session theo tên người dùng, mà kho session trong bộ nhớ không hỗ trợ; Spring Session với Redis có chế độ đánh chỉ mục để làm được (mục 4.4).

Hệ quả thực tế: sự cố thứ ba ở mục 1.1 xảy ra vì đổi mật khẩu không huỷ các session khác. Đây là chức năng cần có, không phải tuỳ chọn.

### 3.6 Session khi chạy nhiều instance

Session trong bộ nhớ chỉ tồn tại ở instance đã tạo nó. Ba cách xử lý khi có nhiều instance:

| Cách | Cơ chế | Vấn đề |
|---|---|---|
| Sticky session | Load balancer gửi mọi request của một người dùng về cùng instance (theo cookie) | Instance chết hay bị thay khi deploy là người dùng mất đăng nhập; tải không đều |
| Kho session dùng chung | Spring Session lưu session vào Redis hoặc database | Mỗi request thêm một lần đọc Redis; Redis phải sẵn sàng cao |
| Không lưu trạng thái | Token tự chứa (JWT) | Khó thu hồi tức thì |

Spring Session thay `HttpSession` của container bằng bản lưu ở kho ngoài thông qua một filter (`SessionRepositoryFilter`) đặt trước mọi filter khác. Ứng dụng và Spring Security vẫn dùng `HttpSession` như cũ; cookie mặc định đổi tên thành `SESSION`. Trong Redis, mỗi session là một hash với khoá dạng `spring:session:sessions:<id>`, có TTL bằng thời gian hết hạn.

Hệ quả thực tế: với service stateless chạy nhiều instance (bài [Scaling cơ bản](system-design-scaling-basics)), dùng Spring Session trên Redis, không dùng sticky session. Giữ session nhỏ: chỉ `SecurityContext` và vài giá trị; đừng đặt giỏ hàng hay danh sách lớn vào session vì mỗi request phải đọc và ghi nó qua mạng.

## 4. Sử dụng trong thực tế

Phần này cấu hình đăng nhập bằng session cho trang quản trị người bán của ShopNow: cookie, endpoint đăng nhập JSON, Spring Session trên Redis, đăng xuất và thu hồi phiên, cùng các test kiểm chứng.

### 4.1 Cấu hình cookie và thời hạn

```yaml
server:
  servlet:
    session:
      timeout: 20m                    # idle timeout cho trang quản trị
      cookie:
        name: __Host-SESSION          # yêu cầu Secure, Path=/, không Domain
        http-only: true               # mặc định đã là true
        secure: true
        same-site: strict             # trang quản trị không cần cookie khi đi từ trang khác
        path: /
spring:
  session:
    timeout: 20m                      # Spring Session dùng giá trị này cho kho Redis
```

Các điểm quyết định:

1. **`same-site: strict`** cho trang quản trị: người bán vào bằng cách gõ địa chỉ hoặc bookmark; mất cookie khi bấm liên kết từ email là chấp nhận được. Trang mua sắm cho khách dùng `lax`.
2. **Tiền tố `__Host-`** bắt buộc `Secure` và `Path=/`; môi trường dev chạy HTTP sẽ không lưu được cookie này, nên dùng profile riêng cho dev (tên cookie thường, `secure: false`).
3. **Với Spring Session**, cookie do Spring Session ghi; Spring Boot áp dụng các thuộc tính `server.servlet.session.cookie.*` cho cookie của Spring Session.

### 4.2 Endpoint đăng nhập JSON cho SPA

SPA quản trị gửi JSON thay vì form, nên ShopNow tự viết endpoint đăng nhập và làm đủ ba việc mà `formLogin` vẫn làm: xác thực, đổi session id, lưu context.

```java
@RestController
@RequestMapping("/api/auth")
public class SellerLoginController {
    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository contextRepository = new HttpSessionSecurityContextRepository();
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public record LoginRequest(@NotBlank @Email String email, @NotBlank @Size(max = 128) String password) {}

    @PostMapping("/login")
    public ResponseEntity<Void> login(@Valid @RequestBody LoginRequest body,
                                      HttpServletRequest request, HttpServletResponse response) {
        Authentication auth = authenticationManager.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(body.email(), body.password()));

        request.getSession(true);
        request.changeSessionId();                                   // chống session fixation

        SecurityContext context = holder.createEmptyContext();
        context.setAuthentication(auth);
        holder.setContext(context);
        contextRepository.saveContext(context, request, response);   // bắt buộc từ Spring Security 6
        return ResponseEntity.noContent().build();
    }
}
```

```java
@Bean
AuthenticationManager authenticationManager(UserDetailsService users, PasswordEncoder encoder) {
    DaoAuthenticationProvider provider = new DaoAuthenticationProvider(encoder);   // constructor có từ Spring Security 6.3
    provider.setUserDetailsService(users);
    return new ProviderManager(provider);
}

@Bean
SecurityFilterChain seller(HttpSecurity http) throws Exception {
    http.securityMatcher("/api/**")
        .authorizeHttpRequests(a -> a
            .requestMatchers("/api/auth/login").permitAll()
            .requestMatchers("/api/seller/**").hasRole("SELLER")
            .anyRequest().authenticated())
        .csrf(c -> c.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse())
                    .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler()))
        .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
        .logout(l -> l.logoutUrl("/api/auth/logout")
                      .logoutSuccessHandler(new HttpStatusReturningLogoutSuccessHandler())
                      .deleteCookies("__Host-SESSION"));
    return http.build();
}
```

Các điểm quyết định:

1. **`changeSessionId()` gọi ngay sau khi xác thực thành công**: Spring Security 6 không tự áp dụng chiến lược session fixation cho endpoint tự viết.
2. **`saveContext`** ghi `SecurityContext` vào session; thiếu dòng này, request sau vẫn là ẩn danh.
3. **Xác thực sai ném `BadCredentialsException`**: để `@RestControllerAdvice` chuyển thành 401 với thông báo chung, không phân biệt sai email hay sai mật khẩu.
4. **CSRF vẫn bật**: xác thực bằng cookie nghĩa là trình duyệt tự gửi cookie, nên phải chống CSRF. `CookieCsrfTokenRepository.withHttpOnlyFalse()` cho SPA đọc token từ cookie `XSRF-TOKEN` và gửi lại trong header `X-XSRF-TOKEN`; chi tiết ở bài [XSS, CSRF, CORS](web-security-xss-csrf-cors).
5. **`HttpStatusEntryPoint(401)`** thay vì chuyển hướng sang trang đăng nhập HTML, vì client là SPA.

### 4.3 Spring Session trên Redis

```xml
<dependency>
    <groupId>org.springframework.session</groupId>
    <artifactId>spring-session-data-redis</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

```yaml
spring:
  session:
    redis:
      namespace: shopnow:seller        # khoá: shopnow:seller:sessions:<id>
      repository-type: indexed         # cho phép tìm session theo tên người dùng
      flush-mode: on-save              # ghi Redis khi request kết thúc (mặc định)
  data:
    redis:
      host: redis-session.internal
      timeout: 200ms
```

Các điểm quyết định:

1. **Spring Boot tự cấu hình** Spring Session khi có hai dependency trên; không cần `@EnableRedisHttpSession` (dùng annotation đó sẽ tắt auto-configuration của Boot).
2. **`repository-type: indexed`** dùng `RedisIndexedSessionRepository`, lưu thêm chỉ mục theo tên người dùng để thu hồi mọi phiên (mục 4.4); đổi lại tốn thêm khoá và cần Redis bật keyspace notification cho sự kiện hết hạn (Spring Session tự cấu hình khi có quyền `CONFIG`; Redis được quản lý thường cấm lệnh này, khi đó phải bật thủ công).
3. **Redis riêng cho session** hoặc ít nhất `maxmemory-policy` không xoá khoá session (`noeviction` hoặc `volatile-*` với TTL), để Redis đầy không làm người dùng bị đăng xuất ngẫu nhiên.
4. **Timeout ngắn** cho kết nối Redis: Redis chậm là mọi request chậm.

Kiểm chứng: đăng nhập qua instance A, gửi request tiếp theo thẳng tới instance B, vẫn được nhận ra; `redis-cli KEYS 'shopnow:seller:sessions:*'` (chỉ ở môi trường test) thấy khoá với TTL khoảng 1.200 giây.

### 4.4 Đăng xuất và thu hồi mọi phiên khi đổi mật khẩu

```java
@Service
public class PasswordChangeService {
    private final FindByIndexNameSessionRepository<? extends Session> sessions;
    private final UserRepository users;
    private final PasswordEncoder encoder;

    @Transactional
    public void changePassword(String email, String newRaw, HttpServletRequest current) {
        users.updatePasswordHash(email, encoder.encode(newRaw));
        String currentId = current.getSession(false) != null ? current.getSession(false).getId() : null;
        sessions.findByPrincipalName(email).keySet().stream()
                .filter(id -> !id.equals(currentId))                 // giữ phiên đang thao tác, huỷ các phiên khác
                .forEach(sessions::deleteById);
        current.changeSessionId();                                   // mức tin cậy thay đổi: đổi id phiên hiện tại
    }
}
```

Các điểm quyết định:

1. **`findByPrincipalName`** dựa trên chỉ mục của `repository-type: indexed`; tên principal là `Authentication.getName()` (ở đây là email).
2. **Giữ phiên hiện tại** để người dùng không bị đăng xuất ngay sau khi đổi mật khẩu; một số hệ thống chọn huỷ cả phiên hiện tại và yêu cầu đăng nhập lại, an toàn hơn một chút.
3. **Huỷ session sau khi transaction commit** sẽ chính xác hơn (đổi mật khẩu rollback thì không nên đăng xuất ai); bản ở trên rút gọn, bản đầy đủ dùng `@TransactionalEventListener(phase = AFTER_COMMIT)`.

Đăng xuất thường đã được `LogoutFilter` xử lý ở mục 4.2: `POST /api/auth/logout` (kèm CSRF token) huỷ session phía server và xoá cookie.

### 4.5 Kiểm thử các thuộc tính bảo mật

```java
@SpringBootTest
@AutoConfigureMockMvc
class SellerSessionTest {
    @Autowired MockMvc mvc;

    @Test
    void loginChangesSessionIdAndSetsSecureCookieFlags() throws Exception {
        MockHttpSession before = new MockHttpSession();
        String oldId = before.getId();

        MvcResult r = mvc.perform(post("/api/auth/login").session(before).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"seller@shopnow.vn\",\"password\":\"correct-password-1\"}"))
                .andExpect(status().isNoContent())
                .andReturn();

        HttpSession after = r.getRequest().getSession(false);
        assertThat(after).isNotNull();
        assertThat(after.getId()).isNotEqualTo(oldId);              // session fixation đã được chặn
        assertThat(after.getAttribute("SPRING_SECURITY_CONTEXT")).isNotNull();
    }

    @Test
    void protectedEndpointWithoutSessionReturns401() throws Exception {
        mvc.perform(get("/api/seller/products")).andExpect(status().isUnauthorized());
    }
}
```

Các thuộc tính của cookie (`HttpOnly`, `Secure`, `SameSite`) do container hoặc Spring Session ghi, nên kiểm tra thêm bằng test tích hợp chạy server thật (`@SpringBootTest(webEnvironment = RANDOM_PORT)`) hoặc bằng `curl -i` trên môi trường staging, xem đầy đủ header `Set-Cookie`.

## 5. Bẫy thường gặp và sự cố

### 5.1 Cookie thiếu HttpOnly hoặc Secure

- **Triệu chứng:** `document.cookie` trong console trình duyệt in ra session id; cookie gửi qua HTTP.
- **Nguyên nhân:** cookie tự đặt bằng code thay vì để container, hoặc cấu hình bị ghi đè.
- **Cách sửa:** cấu hình thuộc tính cookie tập trung, kiểm tra header `Set-Cookie` trong test và trên staging.

### 5.2 Session trong bộ nhớ khi có nhiều instance

- **Triệu chứng:** người dùng bị đăng xuất ngẫu nhiên, nhất là khi deploy.
- **Cách sửa:** Spring Session trên Redis; không dựa vào sticky session.

### 5.3 Endpoint đăng nhập tự viết thiếu bước

- **Triệu chứng:** đăng nhập trả 200 nhưng request sau vẫn 401; hoặc session id không đổi sau khi đăng nhập.
- **Nguyên nhân:** quên `saveContext` hoặc `changeSessionId` khi nâng lên Spring Security 6.
- **Cách sửa:** làm đủ ba bước ở mục 4.2, có test cho từng bước.

### 5.4 Không thu hồi phiên khi đổi mật khẩu

- **Triệu chứng:** kẻ đã chiếm phiên vẫn dùng được sau khi nạn nhân đổi mật khẩu.
- **Cách sửa:** kho session có chỉ mục theo người dùng, huỷ mọi phiên khác khi đổi mật khẩu hoặc khoá tài khoản.

:::pitfall Tắt CSRF vì "đây là API"
Endpoint dùng cookie session để xác thực **là** mục tiêu của CSRF, dù trả JSON hay HTML. Chỉ được tắt CSRF khi xác thực bằng header do JavaScript gắn (`Authorization: Bearer`), vì trình duyệt không tự gửi header đó trong request cross-site.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Session phía server | Token tự chứa (JWT) |
|---|---|---|
| Thu hồi | Tức thì: xoá session | Khó: chờ hết hạn hoặc cần danh sách chặn |
| Trạng thái phía server | Có, cần kho chung khi nhiều instance | Không (trừ danh sách chặn) |
| Client phù hợp | Trình duyệt cùng tên miền | Mobile, đối tác, service, nhiều tên miền |
| CSRF | Phải chống | Không bị nếu gửi qua header |
| XSS lấy cắp | Chặn được việc đọc id nhờ `HttpOnly` | Token trong bộ nhớ JavaScript đọc được |

| `SameSite` | Bảo vệ CSRF | Trải nghiệm |
|---|---|---|
| `Strict` | Mạnh nhất | Mất đăng nhập khi đi từ liên kết bên ngoài |
| `Lax` | Chặn `POST` cross-site | Bình thường; lựa chọn mặc định hợp lý |
| `None` | Không | Chỉ khi cần cookie trong iframe hoặc tên miền khác |

## 7. Góc phỏng vấn

:::interview "Xác thực bằng session cookie hoạt động thế nào? HttpOnly, Secure, SameSite để làm gì?"
Sau khi đăng nhập, server tạo session phía server và gửi session id ngẫu nhiên trong cookie; trình duyệt tự gửi lại, server tra session để biết người dùng. Trong Spring Security 6, `SecurityContext` được lưu vào `HttpSession` qua `HttpSessionSecurityContextRepository`. `HttpOnly` chặn JavaScript đọc cookie (script XSS không lấy cắp được id), `Secure` chỉ gửi qua HTTPS, `SameSite=Lax` hoặc `Strict` không gửi cookie trong `POST` cross-site, giảm CSRF. Điểm cộng: tiền tố `__Host-`, nhiều instance cần Spring Session trên Redis, đăng xuất phải huỷ session phía server, đổi mật khẩu thì huỷ mọi phiên.
:::

:::interview "Session fixation là gì và chống ra sao?"
Kẻ tấn công lấy một session id chưa đăng nhập, ép nạn nhân dùng nó (cookie bị đặt từ tên miền con, id trong URL), chờ nạn nhân đăng nhập rồi dùng chính id đó. Chống bằng cách đổi session id ngay khi đăng nhập thành công (Spring Security mặc định `changeSessionId()`), và nói chung mỗi khi mức đặc quyền thay đổi; không nhận session id qua URL. Lưu ý Spring Security 6: endpoint đăng nhập tự viết phải tự đổi id và tự lưu context.
:::

## Key takeaways

- Session id là mật khẩu tạm thời: ngẫu nhiên, chỉ nằm trong cookie, không trong URL hay log.
- Cookie phiên cần `HttpOnly`, `Secure`, `SameSite=Lax` hoặc `Strict`, không đặt `Domain`; cân nhắc tiền tố `__Host-`.
- Đổi session id mỗi khi đăng nhập hoặc nâng quyền để chặn session fixation.
- Spring Security 6 không tự lưu context cho endpoint đăng nhập tự viết: gọi `saveContext` và có test.
- Nhiều instance dùng Spring Session trên Redis; đăng xuất và đổi mật khẩu phải huỷ session phía server.
