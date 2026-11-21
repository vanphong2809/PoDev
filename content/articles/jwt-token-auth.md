---
id: art-jwt-token-auth
slug: jwt-token-auth
title: "Xác thực bằng JWT: cấu trúc, ký, kiểm tra, refresh token và thu hồi"
summary: "Token tự chứa hoạt động thế nào: cấu trúc JWT, HS256 và RS256, các claim resource server phải kiểm tra, access và refresh token, xoay vòng và phát hiện dùng lại, các cách thu hồi và nơi lưu token."
topic: security
subtopic: "Core"
level: intermediate
readTimeMin: 27
tags: [jwt, token, refresh-token, jwks, resource-server, revocation, spring-security]
updatedAt: 2026-11-13
relatedQuestions: [q-security-02, q-security-15, q-security-16]
relatedArticles: [session-authentication, spring-security-architecture, oauth2-pkce, cryptography-secrets, oidc-sso]
---

JWT xuất hiện ở hầu hết các API hiện đại, và cũng xuất hiện trong rất nhiều báo cáo lỗ hổng: chấp nhận token với thuật toán `none`, khoá ký là chuỗi `secret`, token sống 30 ngày không thu hồi được, token nằm trong `localStorage` bị script lạ đọc mất. Nguyên nhân chung là coi JWT như một "chuỗi đăng nhập" mà không hiểu nó được kiểm tra thế nào. Bài này đi qua cơ chế từ cấu trúc tới thu hồi, với resource server của Spring Security 6.

## 1. Tổng quan: token tự chứa là gì và tại sao cần

Mục này trả lời: JWT khác session ở đâu, nó giải quyết vấn đề gì cho ShopNow, và cái giá phải trả là gì.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có ứng dụng mobile, SPA, API cho đối tác và hơn mười service phía sau. Xác thực bằng session (bài [Xác thực bằng session](session-authentication)) gặp giới hạn: ứng dụng mobile và đối tác không dùng cookie tự nhiên; mỗi service phải gọi kho session để biết người dùng là ai. Đội chuyển sang JWT, và trong năm đầu gặp:

- Một service kiểm tra token bằng thư viện cũ chấp nhận header `"alg": "none"`: token không chữ ký vẫn được coi là hợp lệ.
- Khoá HS256 dùng chung giữa dịch vụ đăng nhập và mười service là chuỗi ngắn trong file cấu hình; một service bị lộ cấu hình là kẻ tấn công **tự tạo** được token cho bất kỳ ai.
- Access token sống 7 ngày. Khi một nhân viên nghỉ việc, token của họ vẫn gọi được API quản trị thêm 6 ngày.

### 1.2 JWT là gì

**JWT** (JSON Web Token, RFC 7519) là một chuỗi gồm ba phần, chứa **thông tin về người dùng** (claims) và **chữ ký** của bên phát hành. Bên nhận kiểm tra chữ ký bằng khoá của bên phát hành là tin được nội dung, **không cần tra cơ sở dữ liệu hay gọi dịch vụ nào**. Đó là ý nghĩa của "token tự chứa" (*self-contained*).

Hình dung vé xem hoà nhạc có tem chống giả. Nhân viên soát vé ở cổng nào cũng kiểm tra được vé thật bằng cách nhìn tem, không cần gọi về phòng vé. Vé ghi sẵn hạng ghế và ngày diễn. Nhưng vé đã phát ra thì khó thu lại: nếu bạn bán vé cho người khác, vé vẫn dùng được tới ngày diễn, trừ khi mọi cổng soát vé có danh sách vé bị huỷ.

### 1.3 Dùng để làm gì

- **API cho nhiều loại client**: mobile, SPA, đối tác gửi token trong header `Authorization: Bearer`.
- **Nhiều service kiểm tra độc lập**: mỗi service tự kiểm tra chữ ký bằng khoá công khai, không có điểm nghẽn trung tâm.
- **Chuẩn của OAuth2 và OpenID Connect**: access token và ID token thường là JWT (bài [OAuth2](oauth2-pkce)).

### 1.4 Khi nào không nên dùng JWT

- **Ứng dụng web cùng tên miền**, nhất là trang quản trị: session với cookie `HttpOnly` đơn giản hơn và thu hồi tức thì.
- **Khi cần thu hồi tức thì ở mọi request**: nếu đằng nào cũng phải tra danh sách thu hồi ở mỗi request, lợi ích "không tra cứu" biến mất; token mờ (*opaque*) với introspection có thể hợp hơn.
- **Khi muốn chứa nhiều dữ liệu**: JWT đi trong mọi request; token vài KB làm tăng kích thước request và có thể vượt giới hạn header.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Xác thực bằng session](session-authentication).

- **Mục 2**: thuật ngữ.
- **Mục 3**: cấu trúc JWT; ký đối xứng và bất đối xứng; quy trình kiểm tra ở resource server; access và refresh token; xoay vòng và phát hiện dùng lại; các cách thu hồi; nơi lưu token phía client.
- **Mục 4**: cấu hình resource server trong Spring Boot, phát token, xoay vòng refresh token, thu hồi theo phiên bản token, kiểm thử.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **JWS** | JWT có chữ ký (dạng phổ biến nhất); nội dung đọc được | `eyJhbGciOi...` |
| **JWE** | JWT được mã hoá; nội dung không đọc được nếu không có khoá | Ít dùng cho access token |
| **Claim** | Một trường trong payload | `sub`, `exp`, `scope` |
| **Issuer (`iss`)** | Bên phát hành token | `https://auth.shopnow.vn` |
| **Audience (`aud`)** | Bên được phép nhận token | `orders-api` |
| **JWKS** | Tập khoá công khai của issuer, dạng JSON | `/.well-known/jwks.json` |
| **`kid`** | Mã của khoá đã ký, trong header | `2026-11-a` |
| **Access token** | Token gửi tới API, ngắn hạn | 10 phút |
| **Refresh token** | Token dùng để lấy access token mới, dài hạn | 14 ngày |
| **Introspection** | API hỏi issuer token còn hiệu lực không | RFC 7662 |

**Mô hình tư duy:** chữ ký chỉ bảo đảm **ai đã phát hành** và **nội dung không bị sửa**. Nó không bảo đảm token **còn nên được chấp nhận**. Mọi câu hỏi "token này có còn dùng được không" (hết hạn, thu hồi, dành cho service khác) là việc của các bước kiểm tra sau chữ ký.

## 3. Cơ chế hoạt động

Mục này đi qua JWT từ lúc được tạo tới lúc bị kiểm tra, rồi tới vòng đời của cặp access và refresh token và các cách chấm dứt nó trước hạn.

### 3.1 Cấu trúc JWT

JWT dạng JWS gồm ba phần mã hoá **Base64URL**, nối bằng dấu chấm: `header.payload.signature`.

```text
Header:  {"alg":"RS256","typ":"JWT","kid":"2026-11-a"}
Payload: {"iss":"https://auth.shopnow.vn","sub":"42","aud":"orders-api",
          "iat":1794560000,"exp":1794560600,"jti":"7f1c...","scope":"orders:read orders:write","tv":3}
Signature: RS256( base64url(header) + "." + base64url(payload), khoá riêng của issuer )
```

Các claim chuẩn (RFC 7519):

1. **`iss`**: ai phát hành; resource server chỉ tin issuer đã cấu hình.
2. **`sub`**: chủ thể, thường là id người dùng; ổn định, không đổi theo email.
3. **`aud`**: token dành cho ai; `orders-api` không được chấp nhận token dành cho `admin-api`.
4. **`exp`**, **`nbf`**, **`iat`**: hết hạn, chưa có hiệu lực trước, thời điểm phát hành (giây kể từ epoch).
5. **`jti`**: mã duy nhất của token, dùng cho thu hồi.

Ngoài ra là claim riêng: `scope` (theo OAuth2), vai trò, `tv` (phiên bản token, mục 3.6).

Payload **chỉ được mã hoá Base64URL, không được mã hoá bí mật**: ai cầm token cũng đọc được bằng cách giải mã Base64. Không đặt email, số điện thoại, địa chỉ hay bất kỳ dữ liệu nhạy cảm nào vào JWT dạng JWS.

Hệ quả thực tế: token càng nhiều claim càng lớn, và nó đi kèm **mọi** request. Giữ claim tối thiểu: định danh, phạm vi, thời hạn; thông tin hồ sơ thì service tự tra khi cần.

### 3.2 Ký đối xứng và bất đối xứng

Hai họ thuật toán ký thường gặp:

- **HS256** (HMAC-SHA256): một **khoá bí mật dùng chung** vừa để ký vừa để kiểm tra. Đơn giản, nhanh. Nhưng **ai kiểm tra được thì cũng ký được**: mười service giữ khoá là mười chỗ có thể lộ ra khả năng tạo token cho bất kỳ ai. Khoá phải ngẫu nhiên, ít nhất 256 bit; chuỗi kiểu `my-secret` bị bẻ bằng từ điển trong vài giây khi kẻ tấn công có một token mẫu.
- **RS256** (RSA) hoặc **ES256** (ECDSA P-256): issuer giữ **khoá riêng** để ký; mọi resource server dùng **khoá công khai** để kiểm tra. Lộ khoá công khai không sao. ES256 cho chữ ký ngắn hơn và ký nhanh hơn RSA.

Với bất đối xứng, issuer công bố khoá công khai dưới dạng **JWKS** tại một URL. Mỗi khoá có `kid`; header của token ghi `kid` của khoá đã ký. Nhờ đó **xoay khoá** không gây gián đoạn:

1. Issuer thêm khoá mới vào JWKS (chưa dùng để ký).
2. Sau khi các resource server đã nạp lại JWKS (theo chu kỳ cache), issuer bắt đầu ký bằng khoá mới.
3. Khoá cũ giữ trong JWKS tới khi mọi token ký bằng nó đã hết hạn, rồi mới gỡ.

Hệ quả thực tế: khi nhiều service cùng kiểm tra token, dùng RS256 hoặc ES256 với JWKS. HS256 chỉ hợp khi bên ký và bên kiểm tra là **cùng một** ứng dụng.

### 3.3 Quy trình kiểm tra ở resource server

Thứ tự kiểm tra của một resource server đúng chuẩn (`NimbusJwtDecoder` trong Spring Security làm theo trình tự này):

1. **Tách ba phần**, giải mã header.
2. **Kiểm tra `alg` thuộc danh sách cho phép** do server cấu hình (ví dụ chỉ `RS256`). Không bao giờ để header của token quyết định thuật toán: đây là gốc của hai lỗ hổng kinh điển, chấp nhận `alg: none` (không chữ ký) và **nhầm thuật toán** (*algorithm confusion*: server dùng khoá công khai RSA như khoá bí mật HMAC khi token khai `HS256`, mà khoá công khai thì ai cũng có).
3. **Chọn khoá theo `kid`** từ JWKS đã cache; `kid` lạ thì nạp lại JWKS (có giới hạn tần suất để không bị lợi dụng làm tràn issuer).
4. **Kiểm tra chữ ký**. Sai là từ chối ngay.
5. **Kiểm tra thời gian**: `exp` chưa qua, `nbf` đã tới, cho phép lệch đồng hồ nhỏ (Spring mặc định 60 giây).
6. **Kiểm tra `iss`** khớp issuer cấu hình.
7. **Kiểm tra `aud`** chứa định danh của chính service này.
8. **Kiểm tra bổ sung** của ứng dụng: thu hồi, phiên bản token (mục 3.6).
9. **Chuyển claim thành quyền**: `scope` thành `SCOPE_orders:read`, vai trò thành `ROLE_...`, đặt vào `SecurityContext`.

Sơ đồ dưới đây ghép quy trình này vào luồng đăng nhập và gọi API:

```flow
title: Đăng nhập nhận token, gọi API, resource server kiểm tra bằng JWKS
actors: Ứng dụng mobile, AuthService, OrdersApi
Ứng dụng mobile -> AuthService: đăng nhập (mật khẩu hoặc OAuth2) | Chi tiết luồng OAuth2 ở bài OAuth2 + PKCE.
AuthService -> AuthService: ký access token 10 phút bằng khoá riêng kid=2026-11-a | Kèm refresh token 14 ngày, lưu hash của nó trong database.
AuthService --> Ứng dụng mobile: access_token, refresh_token, expires_in=600
Ứng dụng mobile -> OrdersApi: GET /api/orders, Authorization: Bearer <access_token>
OrdersApi -> AuthService: GET /.well-known/jwks.json (chỉ lần đầu hoặc khi gặp kid lạ) | Kết quả được cache; các request sau không gọi AuthService.
OrdersApi -> OrdersApi: alg thuộc danh sách cho phép, chữ ký đúng với khoá kid=2026-11-a | Sai chữ ký hoặc alg lạ: 401.
OrdersApi -> OrdersApi: exp, iss, aud=orders-api hợp lệ; chuyển scope thành quyền | Thiếu aud của service này: 401 dù chữ ký đúng.
OrdersApi --> Ứng dụng mobile: 200 danh sách đơn của sub=42
```

Hệ quả thực tế: dùng thư viện đã xử lý đúng các bước này (Spring Security resource server, Nimbus), cấu hình **danh sách thuật toán**, **issuer** và **audience** tường minh. Tự viết hàm kiểm tra JWT là nguồn lỗi phổ biến nhất.

### 3.4 Access token và refresh token

Một token sống lâu thì khó thu hồi; một token sống ngắn thì người dùng phải đăng nhập liên tục. Giải pháp là tách hai loại:

| | Access token | Refresh token |
|---|---|---|
| Gửi tới | Mọi API | Chỉ endpoint token của AuthService |
| Thời hạn | Ngắn: 5–15 phút | Dài: vài ngày tới vài tuần |
| Kiểm tra | Tự chứa, không tra cứu | Luôn tra database của AuthService |
| Thu hồi | Khó, chờ hết hạn | Dễ: xoá hoặc đánh dấu trong database |
| Dạng | Thường là JWT | Thường là chuỗi ngẫu nhiên mờ |

Luồng: access token hết hạn → client gửi refresh token tới `POST /oauth2/token` (`grant_type=refresh_token`) → AuthService kiểm tra refresh token trong database, kiểm tra người dùng còn hoạt động, phát access token mới. Vì mỗi lần làm mới đều tra database, việc khoá tài khoản có hiệu lực **chậm nhất bằng thời hạn access token**.

Hệ quả thực tế: thời hạn access token là con số đánh đổi trực tiếp giữa "thu hồi nhanh" và "số lần gọi AuthService". 10 phút là điểm cân bằng phổ biến; API quản trị có thể chọn 5 phút.

### 3.5 Xoay vòng refresh token và phát hiện dùng lại

Refresh token sống lâu nên bị lộ là nguy hiểm. **Xoay vòng** (*rotation*) giới hạn thiệt hại:

1. Mỗi lần dùng refresh token, AuthService phát **refresh token mới** và đánh dấu token cũ đã dùng.
2. Các refresh token nối tiếp nhau thuộc cùng một **họ** (*family*), bắt đầu từ lần đăng nhập.
3. Nếu một refresh token **đã dùng** được gửi tới lần nữa, nghĩa là có hai bên đang giữ cùng token (người dùng thật và kẻ đã lấy cắp). AuthService không biết ai là ai, nên **thu hồi cả họ**: mọi refresh token của lần đăng nhập đó mất hiệu lực, cả hai bên phải đăng nhập lại.

```flow
title: Xoay vòng refresh token và phát hiện token bị dùng lại
actors: Ứng dụng thật, Kẻ tấn công, AuthService
note: Kẻ tấn công đã lấy cắp được refresh token R1 từ thiết bị của người dùng
Ứng dụng thật -> AuthService: refresh bằng R1 | Access token của ứng dụng vừa hết hạn.
AuthService --> Ứng dụng thật: access token mới và R2; đánh dấu R1 đã dùng | R1 và R2 cùng họ F.
Kẻ tấn công -> AuthService: refresh bằng R1 | Token đã dùng xuất hiện lần thứ hai.
AuthService -> AuthService: phát hiện dùng lại: thu hồi toàn bộ họ F | Không phân biệt được ai là chủ thật, nên chấm dứt cả hai.
AuthService -x Kẻ tấn công: 400 invalid_grant
Ứng dụng thật -> AuthService: refresh bằng R2 khi access token hết hạn
AuthService -x Ứng dụng thật: 400 invalid_grant: yêu cầu đăng nhập lại | Người dùng bị phiền một lần, kẻ tấn công mất quyền truy cập.
AuthService -> AuthService: ghi sự kiện bảo mật, thông báo người dùng | Dấu hiệu thiết bị hoặc ứng dụng bị chiếm.
```

Một chi tiết vận hành: ứng dụng mobile có thể gửi hai request làm mới gần như cùng lúc (hai màn hình cùng thấy token hết hạn), trông giống dùng lại. Cách xử lý thường gặp là cho phép dùng lại trong một khoảng rất ngắn (vài giây) và trả lại đúng kết quả lần trước, hoặc để ứng dụng chỉ có một luồng làm mới tại một thời điểm.

Hệ quả thực tế: tiêu chuẩn bảo mật hiện hành của OAuth2 yêu cầu refresh token cho client công khai (SPA, mobile) phải được xoay vòng hoặc ràng buộc với khoá của client. Lưu **hash** của refresh token trong database, không lưu chuỗi gốc.

### 3.6 Thu hồi access token trước hạn

Có bốn cách, từ đơn giản tới tốn kém:

1. **Thời hạn ngắn**: không thu hồi, chấp nhận token còn sống tối đa 10 phút. Đủ cho phần lớn API.
2. **Danh sách chặn theo `jti`**: khi đăng xuất hoặc khoá tài khoản, ghi `jti` vào Redis với TTL bằng thời gian còn lại của token; resource server tra Redis ở mỗi request. Danh sách nhỏ (chỉ token bị thu hồi chưa hết hạn), nhưng mỗi request thêm một lần tra Redis.
3. **Phiên bản token theo người dùng**: token chứa claim `tv` (token version); bảng người dùng có cột `token_version`. Đổi mật khẩu, khoá tài khoản, "đăng xuất mọi thiết bị" thì tăng `token_version`; resource server so sánh `tv` trong token với giá trị hiện tại (cache vài chục giây). Một thao tác thu hồi mọi token của người dùng.
4. **Token mờ và introspection**: access token là chuỗi ngẫu nhiên; resource server gọi `POST /introspect` của issuer (có cache ngắn) để biết token còn hiệu lực. Thu hồi tức thì, nhưng issuer trở thành phụ thuộc của mọi request.

Hệ quả thực tế: ShopNow dùng thời hạn ngắn cho mọi API, cộng phiên bản token cho API quản trị và thao tác nhạy cảm (mục 4.4). Sự cố thứ ba ở mục 1.1 được giải quyết bằng thời hạn 10 phút và tăng `token_version` khi nhân viên nghỉ việc.

### 3.7 Lưu token phía client

Token phải nằm đâu đó ở client, và mỗi chỗ có rủi ro riêng:

| Nơi lưu | XSS đọc được | CSRF | Ghi chú |
|---|---|---|---|
| `localStorage` / `sessionStorage` | Có | Không | Một lỗi XSS là mất token, kẻ tấn công dùng ở máy khác |
| Biến trong bộ nhớ JavaScript | Có (khó hơn) | Không | Mất khi tải lại trang; cần refresh token ở chỗ khác |
| Cookie `HttpOnly` | Không | Có, phải chống | Thực chất quay về mô hình session |
| BFF: token ở backend, trình duyệt chỉ có cookie session | Không | Có, phải chống | Khuyến nghị cho SPA hiện nay |
| Keychain (iOS), Keystore (Android) | Không áp dụng | Không | Đúng chỗ cho ứng dụng mobile |

**BFF** (*Backend for Frontend*): SPA chỉ nói chuyện với một backend cùng tên miền bằng cookie session `HttpOnly`; backend thực hiện OAuth2, giữ access và refresh token phía server, và gắn token khi gọi API phía sau. Token không bao giờ có mặt trong JavaScript.

Hệ quả thực tế: với SPA mới, chọn BFF. Nếu buộc phải giữ token trong trình duyệt, giữ access token trong bộ nhớ, thời hạn ngắn, và đầu tư mạnh vào chống XSS (CSP, bài [XSS, CSRF, CORS](web-security-xss-csrf-cors)).

## 4. Sử dụng trong thực tế

Phần này dựng xác thực bằng JWT cho ShopNow: resource server kiểm tra token, AuthService phát token, refresh token xoay vòng, thu hồi theo phiên bản token, và cách kiểm thử.

### 4.1 Cấu hình resource server

```yaml
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: https://auth.shopnow.vn     # tự tìm JWKS qua discovery, kiểm tra iss
          jws-algorithms: RS256                    # danh sách thuật toán cho phép
```

```java
@Configuration
@EnableWebSecurity
public class ResourceServerConfig {

    @Bean
    JwtDecoder jwtDecoder(OAuth2ResourceServerProperties props) {
        NimbusJwtDecoder decoder = JwtDecoders.fromIssuerLocation(props.getJwt().getIssuerUri());
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>(
                JwtClaimNames.AUD, aud -> aud != null && aud.contains("orders-api"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(props.getJwt().getIssuerUri()), audience));
        return decoder;
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http) throws Exception {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();   // scope -> SCOPE_...
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(scopes);

        http.authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.GET, "/api/orders/**").hasAuthority("SCOPE_orders:read")
                .requestMatchers("/api/orders/**").hasAuthority("SCOPE_orders:write")
                .anyRequest().authenticated())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .csrf(c -> c.disable())                                  // không dùng cookie để xác thực
            .oauth2ResourceServer(rs -> rs.jwt(j -> j.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}
```

Các điểm quyết định:

1. **`issuer-uri`**: Spring đọc `/.well-known/openid-configuration` của issuer lúc khởi động để tìm `jwks_uri`, và kiểm tra claim `iss`. Nếu không muốn service phụ thuộc issuer lúc khởi động, dùng `jwk-set-uri` cộng validator issuer tự cấu hình.
2. **Validator audience tự thêm**: validator mặc định kiểm tra thời gian và issuer; audience phải thêm rõ ràng (Spring Boot cũng có thuộc tính `spring.security.oauth2.resourceserver.jwt.audiences`).
3. **`STATELESS`** để Spring Security không tạo `HttpSession`; mỗi request tự mang token.
4. **Tắt CSRF chỉ vì token đi trong header `Authorization`**: trình duyệt không tự gắn header này vào request cross-site. Nếu token nằm trong cookie, không được tắt.

### 4.2 Phát token ở AuthService

ShopNow dùng **Spring Authorization Server** (hoặc một nhà cung cấp như Keycloak) cho luồng OAuth2 đầy đủ. Đoạn dưới đây cho thấy phần cốt lõi của việc ký token để hiểu cơ chế (rút gọn):

```java
@Configuration
public class TokenSigningConfig {
    @Bean
    JWKSource<SecurityContext> jwkSource(KeyPair current) {
        RSAKey key = new RSAKey.Builder((RSAPublicKey) current.getPublic())
                .privateKey(current.getPrivate()).keyID("2026-11-a").build();
        return new ImmutableJWKSet<>(new JWKSet(key));
    }

    @Bean
    JwtEncoder jwtEncoder(JWKSource<SecurityContext> jwks) {
        return new NimbusJwtEncoder(jwks);
    }
}

@Service
public class AccessTokenIssuer {
    private final JwtEncoder encoder;

    public String issue(long userId, int tokenVersion, Set<String> scopes) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("https://auth.shopnow.vn")
                .subject(String.valueOf(userId))
                .audience(List.of("orders-api", "catalog-api"))
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofMinutes(10)))
                .id(UUID.randomUUID().toString())
                .claim("scope", String.join(" ", scopes))
                .claim("tv", tokenVersion)
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId("2026-11-a").build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }
}
```

Các điểm quyết định:

1. **Khoá riêng không nằm trong code hay file cấu hình**: nạp từ hệ thống quản lý bí mật hoặc ký bằng KMS (bài [Mã hoá và quản lý bí mật](cryptography-secrets)).
2. **`audience` liệt kê đúng các API mà client cần**; token cho ứng dụng khách hàng không có `admin-api`.
3. **`id` (`jti`) ngẫu nhiên** để có thể thu hồi theo từng token nếu cần.
4. **Payload không có email hay tên**: service cần thì tra theo `sub`.

### 4.3 Refresh token xoay vòng với phát hiện dùng lại

```sql
CREATE TABLE refresh_tokens (
    id          uuid PRIMARY KEY,
    family_id   uuid        NOT NULL,
    user_id     bigint      NOT NULL,
    token_hash  bytea       NOT NULL UNIQUE,        -- SHA-256 của chuỗi gốc
    expires_at  timestamptz NOT NULL,
    used_at     timestamptz,
    revoked     boolean     NOT NULL DEFAULT false
);
CREATE INDEX ON refresh_tokens (family_id);
```

```java
@Transactional
public TokenPair refresh(String presented) {
    byte[] hash = sha256(presented);
    RefreshToken rt = repo.findByTokenHashForUpdate(hash)                   // SELECT ... FOR UPDATE
            .orElseThrow(InvalidGrantException::new);

    if (rt.isRevoked() || rt.getExpiresAt().isBefore(Instant.now())) {
        throw new InvalidGrantException();
    }
    if (rt.getUsedAt() != null) {                                           // đã dùng: có người đang dùng lại
        repo.revokeFamily(rt.getFamilyId());
        securityEvents.refreshTokenReuse(rt.getUserId(), rt.getFamilyId());
        throw new InvalidGrantException();
    }
    User user = users.findActiveById(rt.getUserId()).orElseThrow(InvalidGrantException::new);

    rt.markUsed(Instant.now());
    String next = randomToken();                                            // 32 byte SecureRandom, Base64URL
    repo.save(RefreshToken.next(rt.getFamilyId(), user.getId(), sha256(next), Instant.now().plus(Duration.ofDays(14))));
    return new TokenPair(issuer.issue(user.getId(), user.getTokenVersion(), user.scopes()), next);
}
```

Các điểm quyết định:

1. **Chỉ lưu hash**: database lộ thì refresh token không dùng được. SHA-256 là đủ vì token là 256 bit ngẫu nhiên, không phải mật khẩu người dùng chọn (không cần hàm băm chậm).
2. **`FOR UPDATE`**: hai request làm mới đồng thời với cùng token xếp hàng, request thứ hai thấy `used_at` đã có.
3. **Kiểm tra người dùng còn hoạt động** ở mỗi lần làm mới: tài khoản bị khoá không lấy được access token mới.
4. **Revoke họ ghi trong cùng transaction rồi mới ném exception**: lưu ý exception làm rollback transaction; bản đầy đủ đánh dấu `noRollbackFor = InvalidGrantException.class` cho method, hoặc ghi việc thu hồi trong một transaction riêng (`REQUIRES_NEW`).

### 4.4 Thu hồi theo phiên bản token

```java
@Component
public class TokenVersionValidator implements OAuth2TokenValidator<Jwt> {
    private final Cache<Long, Integer> versions;                 // Caffeine, hết hạn sau 30 giây
    private final UserVersionClient client;                      // đọc token_version từ Redis hoặc AuthService

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        long userId = Long.parseLong(jwt.getSubject());
        Number tv = jwt.getClaim("tv");
        int current = versions.get(userId, client::currentVersion);
        if (tv == null || tv.intValue() < current) {
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Token đã bị thu hồi", null));
        }
        return OAuth2TokenValidatorResult.success();
    }
}
```

Thêm validator này vào `DelegatingOAuth2TokenValidator` ở mục 4.1, chỉ cho các service quản trị. Các điểm quyết định:

1. **Cache 30 giây**: thu hồi có hiệu lực trong tối đa 30 giây thay vì 10 phút, với chi phí một lần đọc Redis mỗi 30 giây mỗi người dùng mỗi instance.
2. **`token_version` tăng khi**: đổi mật khẩu, khoá tài khoản, đổi vai trò, người dùng bấm "đăng xuất mọi thiết bị". Cùng lúc, AuthService thu hồi mọi refresh token của người dùng.
3. **Redis không trả lời**: với API quản trị, chọn từ chối (fail-closed); với API thường thì không bật validator này.

### 4.5 Kiểm thử với spring-security-test

```java
@WebMvcTest(OrderController.class)
@Import(ResourceServerConfig.class)
class OrderControllerSecurityTest {
    @Autowired MockMvc mvc;
    @MockitoBean JwtDecoder jwtDecoder;                       // không gọi issuer thật trong test
    @MockitoBean OrderService orders;

    @Test
    void readWithReadScope() throws Exception {
        mvc.perform(get("/api/orders/5001")
                .with(jwt().jwt(j -> j.subject("42"))
                           .authorities(new SimpleGrantedAuthority("SCOPE_orders:read"))))
           .andExpect(status().isOk());
    }

    @Test
    void writeWithOnlyReadScopeIsForbidden() throws Exception {
        mvc.perform(post("/api/orders").contentType(MediaType.APPLICATION_JSON).content("{}")
                .with(jwt().authorities(new SimpleGrantedAuthority("SCOPE_orders:read"))))
           .andExpect(status().isForbidden());
    }

    @Test
    void noTokenIsUnauthorized() throws Exception {
        mvc.perform(get("/api/orders/5001")).andExpect(status().isUnauthorized());
    }
}
```

`jwt()` tạo sẵn một `JwtAuthenticationToken` mà không qua `JwtDecoder`, nên các test này kiểm tra **phân quyền**. Phần **kiểm tra token** (chữ ký sai, `alg: none`, sai audience, hết hạn) cần test riêng cho `JwtDecoder` thật với khoá tạo trong test: ký token bằng một khoá RSA khác, hoặc sửa một byte của payload, kỳ vọng `JwtException`. `@MockitoBean` có từ Spring Boot 3.4; phiên bản cũ hơn dùng `@MockBean`.

### 4.6 Xoay khoá ký không gián đoạn

ShopNow xoay khoá ký access token mỗi 90 ngày, và ngay lập tức nếu nghi khoá bị lộ. Quy trình theo cơ chế `kid` ở mục 3.2:

| Thời điểm | AuthService ký bằng | JWKS công bố | Ghi chú |
|---|---|---|---|
| T0 | `2026-11-a` | `a` | Trạng thái bình thường |
| T0 + 0 | `2026-11-a` | `a`, `b` | Thêm khoá mới, chưa dùng để ký |
| T0 + 1 giờ | `2027-02-b` | `a`, `b` | Mọi resource server đã nạp lại JWKS (cache tối đa 5 phút, thêm biên an toàn) |
| T0 + 1 giờ 10 phút | `2027-02-b` | `b` | Token cuối cùng ký bằng `a` đã hết hạn (thời hạn 10 phút) |

```java
@Bean
JWKSource<SecurityContext> jwkSource(SigningKeys keys) {
    // keys.active() ký token mới; keys.published() gồm khoá đang dùng và khoá kế tiếp hoặc vừa nghỉ
    return (selector, ctx) -> selector.select(new JWKSet(keys.published()));
}
```

Các điểm quyết định:

1. **Công bố trước, ký sau**: nếu ký bằng khoá mới trước khi resource server biết nó, token mới sẽ bị từ chối cho tới khi cache JWKS hết hạn. `NimbusJwtDecoder` cũng nạp lại JWKS khi gặp `kid` lạ, nhưng không nên dựa vào đó cho mọi instance cùng lúc.
2. **Gỡ khoá cũ sau thời hạn của access token**, không phải ngay khi đổi: token đang lưu hành vẫn cần khoá cũ để kiểm tra.
3. **Xoay khẩn cấp khi khoá bị lộ**: gỡ khoá cũ **ngay**, chấp nhận mọi người dùng phải lấy access token mới (refresh token vẫn còn hiệu lực vì nó được tra database, không phụ thuộc khoá ký).
4. **Kiểm chứng**: sau mỗi bước, gọi `GET /.well-known/jwks.json` xem danh sách `kid`; metric tỉ lệ 401 do chữ ký sai ở các resource server phải không tăng trong lúc xoay.

Với khoá ký nằm trong KMS hoặc HSM, khoá riêng không bao giờ rời khỏi thiết bị; AuthService gửi dữ liệu cần ký tới KMS và nhận chữ ký, còn quy trình công bố và gỡ khoá công khai trong JWKS vẫn giữ nguyên như trên.

## 5. Bẫy thường gặp và sự cố

### 5.1 Để header quyết định thuật toán

- **Triệu chứng:** token với `alg: none` hoặc `HS256` ký bằng khoá công khai được chấp nhận.
- **Nguyên nhân:** thư viện hoặc code tự viết đọc `alg` từ token để chọn cách kiểm tra.
- **Cách phát hiện:** test gửi token `alg: none` và token HS256 ký bằng khoá công khai.
- **Cách sửa:** danh sách thuật toán cố định ở server (`jws-algorithms`), dùng thư viện chuẩn.

### 5.2 Khoá HS256 yếu hoặc dùng chung rộng

- **Triệu chứng:** khoá là chuỗi đọc được trong cấu hình, nằm ở nhiều service.
- **Cách sửa:** chuyển sang RS256 hoặc ES256 với JWKS; nếu bắt buộc HS256, khoá 256 bit ngẫu nhiên từ hệ thống quản lý bí mật.

### 5.3 Không kiểm tra audience

- **Triệu chứng:** token phát cho ứng dụng đối tác (quyền đọc catalog) gọi được API đơn hàng.
- **Cách sửa:** mỗi service kiểm tra `aud` chứa định danh của mình; issuer chỉ đưa vào `aud` những API mà client được phép.

### 5.4 Access token sống lâu

- **Triệu chứng:** khoá tài khoản nhưng người dùng vẫn gọi API nhiều ngày.
- **Cách sửa:** access token 5–15 phút, refresh token xoay vòng, phiên bản token cho API nhạy cảm.

:::pitfall JWT không phải nơi chứa bí mật
Payload chỉ là Base64URL. Dán token vào bất kỳ công cụ giải mã nào là đọc được toàn bộ claim. Không đặt dữ liệu cá nhân, quyền nội bộ chi tiết hay thông tin hạ tầng vào JWT; nếu thật sự cần giấu nội dung, dùng JWE hoặc token mờ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | JWT tự chứa | Token mờ + introspection | Session phía server |
|---|---|---|---|
| Tra cứu mỗi request | Không | Có (gọi issuer, có cache) | Có (kho session) |
| Thu hồi tức thì | Không (cần thêm cơ chế) | Có | Có |
| Phụ thuộc issuer lúc chạy | Chỉ khi nạp JWKS | Mọi request (trừ cache) | Kho session |
| Lộ nội dung | Ai cũng đọc được payload | Không | Không |
| Hợp với | Nhiều service, nhiều loại client | Yêu cầu thu hồi chặt | Web cùng tên miền |

| Ký | Ai kiểm tra được | Ai ký được | Chọn khi |
|---|---|---|---|
| HS256 | Ai có khoá chung | Cũng chính họ | Một ứng dụng tự ký tự kiểm |
| RS256 / ES256 | Ai có khoá công khai | Chỉ issuer | Nhiều service, mặc định |

## 7. Góc phỏng vấn

:::interview "JWT stateless có nhược điểm gì? Làm sao thu hồi token?"
Không thu hồi được tức thì vì resource server không tra cứu; payload ai cũng đọc được; token lớn đi trong mọi request; lộ khoá ký là mất tất cả. Thu hồi: access token ngắn hạn (5–15 phút) kết hợp refresh token lưu ở server, xoay vòng và phát hiện dùng lại; danh sách chặn theo `jti` trong Redis với TTL bằng thời gian còn lại; phiên bản token theo người dùng (tăng khi đổi mật khẩu, khoá tài khoản); hoặc token mờ với introspection. Chọn theo yêu cầu: phần lớn API chỉ cần thời hạn ngắn, API quản trị thêm phiên bản token.
:::

:::interview "Cấu trúc JWT, HS256 và RS256 khác nhau ra sao? Resource server phải kiểm tra những gì?"
`header.payload.signature` mã hoá Base64URL; header chứa `alg`, `kid`; payload chứa `iss`, `sub`, `aud`, `exp`, `iat`, `jti`, `scope`. HS256 dùng một khoá bí mật chung để ký và kiểm tra (ai kiểm tra được thì ký được); RS256/ES256 ký bằng khoá riêng, kiểm tra bằng khoá công khai công bố qua JWKS, xoay khoá theo `kid`. Resource server: `alg` thuộc danh sách cho phép (chặn `none` và nhầm thuật toán), chữ ký, `exp`/`nbf` với lệch đồng hồ nhỏ, `iss`, `aud`, kiểm tra bổ sung (thu hồi), rồi chuyển scope thành quyền.
:::

:::interview "Access token và refresh token: vì sao tách hai loại, xoay vòng refresh token, lưu ở đâu trên trình duyệt?"
Access token ngắn hạn, tự chứa, gửi tới mọi API; refresh token dài hạn, chỉ gửi tới AuthService và luôn được tra database, nên khoá tài khoản có hiệu lực trong thời hạn của access token. Xoay vòng: mỗi lần làm mới phát refresh token mới; token cũ bị dùng lại thì thu hồi cả họ. Trên trình duyệt: tránh `localStorage` vì XSS đọc được; tốt nhất là BFF giữ token ở server, trình duyệt chỉ có cookie session `HttpOnly`; mobile dùng Keychain/Keystore.
:::

## Key takeaways

- JWT là token tự chứa: chữ ký bảo đảm ai phát hành và nội dung không bị sửa, không bảo đảm token còn nên được chấp nhận.
- Payload đọc được: chỉ chứa định danh, phạm vi, thời hạn; không chứa dữ liệu nhạy cảm.
- Nhiều service dùng RS256/ES256 với JWKS và `kid`; HS256 chỉ khi một ứng dụng tự ký tự kiểm tra.
- Resource server kiểm tra danh sách thuật toán, chữ ký, thời gian, `iss`, `aud`; dùng thư viện chuẩn, không tự viết.
- Access token 5–15 phút, refresh token lưu hash ở server, xoay vòng và phát hiện dùng lại.
- Thu hồi bằng thời hạn ngắn, phiên bản token hoặc danh sách chặn; SPA nên dùng BFF thay vì giữ token trong JavaScript.
