---
id: art-oidc-sso
slug: oidc-sso
title: "OpenID Connect và SSO: ID token, discovery, đăng nhập một lần và đăng xuất"
summary: "OIDC thêm lớp danh tính lên OAuth2: ID token và cách kiểm tra, nonce, discovery và JWKS, SSO qua phiên của IdP, đăng xuất RP-initiated và back-channel, liên kết tài khoản, cấu hình oauth2Login trong Spring Security."
topic: security
subtopic: "Nâng cao"
level: advanced
readTimeMin: 29
tags: [oidc, sso, id-token, back-channel-logout, keycloak, oauth2-login, spring-security]
updatedAt: 2026-11-13
relatedQuestions: [q-security-24, q-security-25]
relatedArticles: [oauth2-pkce, jwt-token-auth, session-authentication]
---

Khi số ứng dụng tăng lên, việc mỗi ứng dụng tự quản lý tài khoản trở thành gánh nặng cho người dùng (nhiều mật khẩu), cho đội bảo mật (nhiều nơi lưu mật khẩu, nhiều nơi phải khoá khi nhân viên nghỉ việc) và cho đội phát triển (viết lại đăng nhập, quên mật khẩu, MFA ở từng ứng dụng). OpenID Connect giải quyết điều đó bằng cách tách việc **xác thực** ra một nhà cung cấp danh tính (IdP) dùng chung, trên nền OAuth2. Bài này đi qua cơ chế của OIDC, cách đăng nhập một lần (SSO) và đăng xuất thực sự hoạt động, và những chỗ dễ sai khi tích hợp với Spring Security.

## 1. Tổng quan: OpenID Connect là gì và tại sao cần

Mục này trả lời: OIDC thêm gì vào OAuth2, SSO hoạt động nhờ đâu, và khi nào nên dùng.

### 1.1 Vấn đề cần giải quyết

**ShopNow** có năm ứng dụng: trang mua sắm, cổng người bán, công cụ quản trị nội bộ, trung tâm trợ giúp (sản phẩm của bên thứ ba), và hệ thống báo cáo. Trước khi có IdP chung:

- Nhân viên có năm tài khoản; khi một người nghỉ việc, đội IT khoá được ba, hai tài khoản còn lại hoạt động thêm hai tuần.
- Đăng nhập bằng Google được cài đặt bằng cách nhận **access token** của Google từ ứng dụng mobile, gọi API userinfo của Google, rồi đăng nhập người dùng theo email trả về. Một ứng dụng trò chơi bất kỳ cũng lấy được access token Google của người dùng, nên có thể đem token đó tới ShopNow để đăng nhập thay họ.
- Liên kết tài khoản theo email: một người tạo tài khoản ở nhà cung cấp danh tính khác với email của nạn nhân (không xác minh) và đăng nhập vào tài khoản ShopNow của nạn nhân.
- Nhân viên bấm "Đăng xuất" ở công cụ quản trị, nhưng cổng người bán và hệ thống báo cáo vẫn đăng nhập trên máy dùng chung.

### 1.2 OpenID Connect là gì

**OpenID Connect** (OIDC) là lớp **danh tính** xây trên OAuth2. Thêm `openid` vào scope của luồng authorization code, và ngoài access token, client nhận thêm **ID token**: một JWT do **IdP** (*OpenID Provider*) ký, khẳng định với **chính client đó** rằng "người dùng có `sub` này vừa xác thực tại tôi, vào lúc này, bằng cách này".

Khác biệt cốt lõi với access token:

- **Access token** dành cho **resource server** (API), nói "client được phép làm X". Client không nên đọc hay tin nội dung của nó.
- **ID token** dành cho **client** (`aud` là `client_id`), nói "người dùng là ai". Client phải kiểm tra nó, và không gửi nó tới API.

**SSO** (*single sign-on*) là hệ quả tự nhiên: IdP giữ một **phiên đăng nhập của riêng nó**. Ứng dụng thứ hai chuyển hướng tới IdP, IdP thấy phiên còn hiệu lực, phát mã ngay mà không hỏi mật khẩu.

Hình dung một lễ hội âm nhạc nhiều sân khấu. Cổng chính kiểm tra vé và giấy tờ một lần, đeo cho bạn vòng tay (phiên của IdP). Mỗi sân khấu (ứng dụng) không kiểm tra lại giấy tờ; họ hỏi quầy cổng chính và nhận một thẻ xác nhận ghi tên sân khấu đó (ID token có `aud` riêng). Thẻ của sân khấu A không dùng được ở sân khấu B. Khi ban tổ chức thu vòng tay, mọi sân khấu được báo để mời bạn ra (back-channel logout).

### 1.3 Dùng để làm gì

- **SSO cho nhiều ứng dụng nội bộ**: một tài khoản, một nơi khoá, một chính sách MFA.
- **Đăng nhập bằng tài khoản bên ngoài**: Google, Apple, Microsoft cho khách hàng; Azure AD, Google Workspace cho nhân viên.
- **Ứng dụng của bên thứ ba** (trung tâm trợ giúp) dùng danh tính của ShopNow mà không thấy mật khẩu.
- **Chính sách xác thực tập trung**: MFA, độ dài phiên, khoá tài khoản, phát hiện bất thường ở một nơi.

### 1.4 Khi nào không cần OIDC

Một ứng dụng duy nhất, không có đăng nhập liên kết, không có bên thứ ba: tự quản lý tài khoản với session (bài [Xác thực bằng session](session-authentication)) đơn giản hơn. OIDC đáng chi phí khi có từ hai ứng dụng cần chung danh tính, có đăng nhập qua nhà cung cấp ngoài, hoặc có yêu cầu kiểm soát truy cập tập trung. Cái giá là IdP trở thành phụ thuộc của mọi lần đăng nhập (mục 7).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [OAuth2 và PKCE](oauth2-pkce), [JWT](jwt-token-auth).

- **Mục 2**: thuật ngữ.
- **Mục 3**: OIDC trên nền OAuth2; ID token và quy trình kiểm tra; `nonce`; discovery và JWKS; SSO; đăng xuất; liên kết tài khoản và liên kết danh tính.
- **Mục 4**: `oauth2Login` với IdP của ShopNow, đăng nhập bằng Google cho khách, đăng xuất RP-initiated, back-channel logout, xác thực tăng cường, kiểm thử.
- **Mục 5–7**: bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **OP / IdP** | Bên xác thực người dùng và phát ID token | Keycloak `auth.shopnow.vn`, Google |
| **RP** | Ứng dụng dựa vào IdP để biết người dùng (client OAuth2) | Cổng người bán |
| **ID token** | JWT khẳng định sự kiện xác thực, `aud` là client | `sub`, `nonce`, `auth_time` |
| **UserInfo** | Endpoint trả thêm thông tin hồ sơ, gọi bằng access token | `email`, `name` |
| **Discovery** | Tài liệu metadata của IdP | `/.well-known/openid-configuration` |
| **`nonce`** | Giá trị ngẫu nhiên RP gửi, IdP chép vào ID token | Chống phát lại ID token |
| **`acr` / `amr`** | Mức và phương thức xác thực đã dùng | `amr: ["pwd","otp"]` |
| **`sid`** | Mã phiên tại IdP | Dùng cho back-channel logout |
| **Back-channel logout** | IdP gọi trực tiếp backend của RP để đăng xuất | `logout_token` |
| **Federation / brokering** | IdP nhận đăng nhập từ IdP khác | Keycloak nhận đăng nhập Google |

**Mô hình tư duy:** OIDC có **hai tầng phiên**: phiên ở IdP (cookie trên tên miền của IdP) và phiên ở mỗi RP (cookie trên tên miền của RP). Đăng nhập một lần là nhờ tầng thứ nhất; đăng xuất khó là vì phải chấm dứt **cả hai tầng** ở mọi nơi.

## 3. Cơ chế hoạt động

Mục này đi từ cách OIDC mở rộng luồng authorization code, qua việc kiểm tra ID token, tới SSO, đăng xuất và liên kết tài khoản.

### 3.1 OIDC trên nền OAuth2

OIDC giữ nguyên luồng authorization code + PKCE (bài [OAuth2](oauth2-pkce)), thêm vài thứ:

1. **Scope `openid`** bắt buộc để kích hoạt OIDC; thêm `profile`, `email` để xin các claim tương ứng.
2. **Tham số `nonce`** trong request tới `/authorize`.
3. **Response của `/token`** có thêm `id_token`.
4. **Endpoint UserInfo**: client gọi bằng access token để lấy thêm claim hồ sơ.
5. **Tài liệu discovery** tại `{issuer}/.well-known/openid-configuration` liệt kê mọi endpoint (`authorization_endpoint`, `token_endpoint`, `userinfo_endpoint`, `jwks_uri`, `end_session_endpoint`), thuật toán ký hỗ trợ, scope và claim hỗ trợ.
6. **Tham số điều khiển xác thực**: `prompt=login` (bắt đăng nhập lại), `prompt=none` (không hiển thị gì, lỗi nếu chưa có phiên), `max_age=300` (phiên IdP phải mới trong 5 phút), `acr_values` (yêu cầu mức xác thực, ví dụ có MFA).

OIDC định nghĩa ba "flow" theo `response_type`: authorization code (`code`), implicit (`id_token`, `id_token token`) và hybrid (`code id_token`). Như với OAuth2, khuyến nghị hiện nay là chỉ dùng **authorization code** với PKCE.

Hệ quả thực tế: tích hợp với một IdP chuẩn chỉ cần `issuer-uri`, `client_id`, `client_secret` (với client confidential) và danh sách scope; thư viện đọc discovery để biết phần còn lại.

### 3.2 ID token và quy trình kiểm tra

Một ID token điển hình:

```text
{
  "iss": "https://auth.shopnow.vn/realms/staff",
  "sub": "f3c1e9a2-7b44-4d1e-9a51-0c2d8e7f1b90",
  "aud": "seller-portal",
  "azp": "seller-portal",
  "exp": 1794563600, "iat": 1794560000, "auth_time": 1794559990,
  "nonce": "n-0S6_WzA2Mj",
  "sid": "8a1f0c...",
  "acr": "1", "amr": ["pwd", "otp"],
  "email": "lan.nguyen@shopnow.vn", "email_verified": true
}
```

RP phải kiểm tra (OIDC Core mục 3.1.3.7):

1. **Chữ ký** bằng khoá trong `jwks_uri` của IdP, với thuật toán nằm trong danh sách cho phép.
2. **`iss`** khớp chính xác issuer đã cấu hình.
3. **`aud`** chứa `client_id` của chính RP; nếu có nhiều audience, **`azp`** phải là `client_id` của RP.
4. **`exp`** chưa qua; **`iat`** không quá xa trong quá khứ.
5. **`nonce`** khớp giá trị RP đã gửi cho request này.
6. **`auth_time`** đủ mới nếu RP đã yêu cầu `max_age`.
7. **`acr`** đạt mức yêu cầu nếu RP đã gửi `acr_values`.

Danh tính ổn định của người dùng là cặp **(`iss`, `sub`)**, không phải `email`: email có thể đổi, có thể trùng giữa hai IdP, và có thể chưa được xác minh. `sub` là duy nhất và không đổi **trong phạm vi một issuer**.

Hệ quả thực tế: sự cố thứ hai ở mục 1.1 xảy ra vì dùng access token (không có `aud` dành cho ShopNow, không có `nonce`) làm bằng chứng đăng nhập. ID token với `aud = client_id` của ShopNow là thứ mà ứng dụng khác **không thể** có được cho ShopNow.

### 3.3 `nonce` và chống phát lại

`state` (bài [OAuth2](oauth2-pkce)) bảo vệ callback; `nonce` bảo vệ **ID token**:

1. Trước khi chuyển hướng, RP sinh `nonce` ngẫu nhiên, lưu vào phiên trình duyệt (hoặc lưu hash của nó trong cookie).
2. Gửi `nonce` trong request `/authorize`.
3. IdP chép nguyên `nonce` vào ID token phát cho request đó.
4. RP so `nonce` trong ID token với giá trị đã lưu cho phiên này.

Kẻ tấn công lấy được một ID token cũ (log, tiện ích trình duyệt) không thể "tiêm" nó vào phiên của nạn nhân, vì `nonce` không khớp. Với authorization code + PKCE, ID token đi qua kênh trực tiếp nên nguy cơ thấp hơn, nhưng `nonce` vẫn được Spring Security và các thư viện chuẩn gửi và kiểm tra mặc định.

Hệ quả thực tế: không tắt `nonce` để "sửa" lỗi tích hợp; lỗi `nonce` không khớp thường do phiên trình duyệt bị mất giữa lúc chuyển hướng và lúc callback (nhiều instance không chia sẻ session, cookie `SameSite=Strict` không được gửi khi IdP chuyển hướng về).

### 3.4 Discovery, JWKS và xoay khoá

RP đọc tài liệu discovery một lần lúc khởi động (hoặc lần đầu cần), cache lại; tải JWKS từ `jwks_uri` và cache theo header cache của response. Khi gặp ID token có `kid` chưa biết, RP nạp lại JWKS. Quy trình xoay khoá của IdP giống mục xoay khoá ở bài [JWT](jwt-token-auth): công bố khoá mới trước, ký bằng khoá mới sau, giữ khoá cũ tới khi token cũ hết hạn.

Khác biệt với access token: ID token chỉ được kiểm tra **một lần** lúc đăng nhập, sau đó RP dựa vào **phiên của chính nó**. Vì vậy thời hạn ngắn của ID token (vài phút) không làm người dùng phải đăng nhập lại; thời hạn phiên RP mới quyết định điều đó.

Hệ quả thực tế: RP phụ thuộc vào IdP lúc khởi động (discovery) nếu cấu hình bằng `issuer-uri`. Với service khởi động nhiều lần mỗi ngày trên Kubernetes, sự cố của IdP có thể làm service không khởi động được; có thể cấu hình tường minh các endpoint để tránh phụ thuộc này (mục 7).

### 3.5 SSO: phiên ở IdP

SSO không phải một giao thức riêng; nó là kết quả của việc IdP giữ phiên:

```flow
title: SSO: đăng nhập ở cổng người bán, vào hệ thống báo cáo không cần nhập lại
actors: Trình duyệt, SellerPortal, Keycloak, ReportingApp
Trình duyệt -> SellerPortal: mở cổng người bán, chưa có phiên RP | SellerPortal chuyển hướng tới Keycloak với scope openid, state, nonce, PKCE.
Trình duyệt -> Keycloak: /authorize: chưa có cookie phiên IdP, hiện màn hình đăng nhập + OTP | Mật khẩu và MFA chỉ ở Keycloak.
Keycloak -> Keycloak: tạo phiên IdP (sid=8a1f), đặt cookie trên auth.shopnow.vn | Đây là phiên được dùng chung.
Keycloak --> SellerPortal: code qua trình duyệt; SellerPortal đổi lấy ID token aud=seller-portal | SellerPortal tạo phiên RP của riêng nó (cookie trên seller.shopnow.vn).
Trình duyệt -> ReportingApp: mở hệ thống báo cáo, chưa có phiên RP
Trình duyệt -> Keycloak: /authorize từ ReportingApp, trình duyệt gửi kèm cookie phiên IdP
Keycloak -> Keycloak: phiên sid=8a1f còn hiệu lực, chính sách cho phép SSO | Không hỏi mật khẩu; có thể hỏi đồng ý nếu là ứng dụng bên thứ ba.
Keycloak --> ReportingApp: code; ReportingApp đổi lấy ID token aud=reporting, cùng sub và sid | Người dùng vào thẳng, chỉ thấy vài lần chuyển hướng.
```

Ba hệ quả của cơ chế:

1. **Phiên RP và phiên IdP độc lập**: phiên RP hết hạn thì RP chuyển hướng tới IdP; nếu phiên IdP còn, người dùng không thấy gì. Phiên IdP hết hạn thì lần chuyển hướng tiếp theo sẽ hỏi đăng nhập.
2. **Mỗi RP nhận ID token riêng** (`aud` khác nhau), cùng `sub` và cùng `sid`.
3. **Chính sách tập trung**: khoá tài khoản ở IdP thì không ứng dụng nào đăng nhập **mới** được; nhưng các phiên RP **đang có** vẫn sống tới khi hết hạn, trừ khi có đăng xuất lan truyền (mục 3.6).

Hệ quả thực tế: độ dài phiên ở IdP (ví dụ 10 giờ cho nhân viên) và ở RP (ví dụ 30 phút không hoạt động) là hai cấu hình riêng; cả hai cần được chọn có chủ đích.

### 3.6 Đăng xuất: bốn mức

Đăng xuất trong hệ thống SSO có bốn mức, từ yếu tới mạnh:

1. **Đăng xuất cục bộ**: RP huỷ phiên của nó. Phiên IdP còn, nên lần tới vào RP lại tự đăng nhập; với máy dùng chung, đây là "đăng xuất giả".
2. **RP-initiated logout**: RP huỷ phiên của nó, rồi chuyển hướng trình duyệt tới `end_session_endpoint` của IdP với `id_token_hint` và `post_logout_redirect_uri`; IdP huỷ phiên IdP. Các RP khác chưa biết.
3. **Front-channel logout**: IdP trả trang chứa iframe tới URL đăng xuất của từng RP; trình duyệt tải chúng, mỗi RP huỷ phiên theo cookie. Phụ thuộc trình duyệt gửi cookie trong iframe khác site, vốn đang bị chặn dần (chặn cookie bên thứ ba), nên ngày càng không đáng tin.
4. **Back-channel logout**: IdP gọi **trực tiếp từ server** tới endpoint của từng RP, gửi một **logout token** (JWT có `iss`, `aud`, `sub` và/hoặc `sid`, claim `events` chứa sự kiện logout, không có `nonce`); RP kiểm tra chữ ký và huỷ mọi phiên khớp `sid` hoặc `sub`. Không phụ thuộc trình duyệt.

```flow
title: Back-channel logout: đăng xuất ở một nơi, mọi ứng dụng huỷ phiên
actors: Trình duyệt, AdminTool, Keycloak, SellerPortal
Trình duyệt -> AdminTool: bấm Đăng xuất
AdminTool -> AdminTool: huỷ phiên RP của AdminTool
AdminTool --> Trình duyệt: chuyển hướng tới end_session_endpoint kèm id_token_hint | RP-initiated logout.
Trình duyệt -> Keycloak: /logout: huỷ phiên IdP sid=8a1f
Keycloak -> SellerPortal: POST /logout/connect/back-channel/keycloak, logout_token có sid=8a1f | Gọi server tới server, không qua trình duyệt.
SellerPortal -> SellerPortal: kiểm tra chữ ký, iss, aud, events; tìm phiên RP có sid=8a1f và huỷ | Cần sổ đăng ký ánh xạ sid sang phiên RP.
SellerPortal --> Keycloak: 200
Keycloak --> Trình duyệt: chuyển về post_logout_redirect_uri | Lần mở cổng người bán tiếp theo sẽ yêu cầu đăng nhập.
```

Back-channel logout cũng là cơ chế để **khoá tài khoản có hiệu lực ngay**: quản trị viên huỷ mọi phiên của người dùng trên IdP, IdP gửi logout token tới mọi RP.

Hệ quả thực tế: RP chạy nhiều instance cần **sổ đăng ký phiên dùng chung** (ánh xạ `sid` sang id phiên RP) và kho phiên dùng chung, vì request back-channel có thể tới instance khác với instance giữ phiên.

### 3.7 Liên kết tài khoản và liên kết danh tính

**Đăng nhập bằng tài khoản bên ngoài** (Google cho khách hàng) đặt ra câu hỏi: tài khoản Google này ứng với tài khoản ShopNow nào?

1. **Khoá liên kết là (`iss`, `sub`)** của IdP ngoài, lưu trong bảng `external_identities(user_id, issuer, subject)`.
2. **Lần đầu đăng nhập**: chưa có liên kết. Nếu email đã tồn tại ở ShopNow, **không tự động liên kết** chỉ dựa vào email. Yêu cầu người dùng đăng nhập vào tài khoản ShopNow hiện có (bằng mật khẩu hoặc liên kết gửi qua email) để chứng minh sở hữu, rồi mới liên kết.
3. **`email_verified`**: chỉ tin email khi IdP khẳng định đã xác minh, và chỉ với IdP đáng tin về email đó (Google cho tài khoản Gmail).

**Liên kết danh tính** (*identity brokering*): IdP của ShopNow (Keycloak) đứng giữa, nhận đăng nhập từ Google, Apple, Azure AD của doanh nghiệp đối tác, và phát ID token của chính nó cho các RP. RP chỉ cần tin một issuer; việc thêm bớt nhà cung cấp ngoài không đụng tới ứng dụng.

Hệ quả thực tế: sự cố thứ ba ở mục 1.1 là liên kết theo email chưa xác minh. Quy tắc: tự động liên kết theo email là một lỗ hổng chiếm tài khoản, trừ khi email đã được xác minh bởi chính chủ tên miền email đó.

## 4. Sử dụng trong thực tế

Phần này tích hợp OIDC cho ShopNow với Keycloak làm IdP: đăng nhập cho cổng người bán, đăng nhập bằng Google cho khách, đăng xuất hai chiều, xác thực tăng cường cho thao tác nhạy cảm, và kiểm thử.

### 4.1 `oauth2Login` với IdP của ShopNow

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          keycloak:
            client-id: seller-portal
            client-secret: ${SELLER_PORTAL_SECRET}
            scope: openid, profile, email
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
        provider:
          keycloak:
            issuer-uri: https://auth.shopnow.vn/realms/staff
            user-name-attribute: preferred_username
```

```java
@Bean
SecurityFilterChain portal(HttpSecurity http, ClientRegistrationRepository registrations) throws Exception {
    DefaultOAuth2AuthorizationRequestResolver resolver =
            new DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization");
    resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());

    http.authorizeHttpRequests(a -> a
            .requestMatchers("/", "/assets/**").permitAll()
            .anyRequest().hasRole("SELLER_STAFF"))
        .oauth2Login(o -> o
            .authorizationEndpoint(e -> e.authorizationRequestResolver(resolver))
            .userInfoEndpoint(u -> u.userAuthoritiesMapper(keycloakRoles())));
    return http.build();
}

private GrantedAuthoritiesMapper keycloakRoles() {
    return authorities -> authorities.stream()
            .filter(OidcUserAuthority.class::isInstance)
            .map(OidcUserAuthority.class::cast)
            .flatMap(a -> {
                Map<String, Object> realm = a.getIdToken().getClaimAsMap("realm_access");
                List<String> roles = realm == null ? List.of() : (List<String>) realm.getOrDefault("roles", List.of());
                return roles.stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r.toUpperCase(Locale.ROOT)));
            })
            .collect(Collectors.toSet());
}
```

Các điểm quyết định:

1. **Spring Security kiểm tra ID token đầy đủ** (chữ ký, `iss`, `aud`, `exp`, `nonce`) bằng `OidcIdTokenDecoderFactory`; principal là `OidcUser`, đọc claim bằng `getIdToken()` và `getUserInfo()`.
2. **Vai trò lấy từ claim của IdP** (`realm_access.roles` là cấu trúc của Keycloak; IdP khác đặt ở chỗ khác) và chuyển thành authority với tiền tố `ROLE_`. Quyền theo cửa hàng vẫn nằm trong database của ShopNow (bài [Mô hình phân quyền](authorization-models)), vì IdP không biết người dùng thuộc cửa hàng nào.
3. **PKCE bật tường minh** cho client confidential.
4. **Ép kiểu claim là rút gọn**: bản đầy đủ kiểm tra kiểu từng phần tử, vì claim do IdP gửi là dữ liệu bên ngoài.

### 4.2 Đăng nhập bằng Google cho khách hàng, liên kết theo `(iss, sub)`

```java
@Service
public class CustomerOidcUserService extends OidcUserService {
    private final ExternalIdentityRepository identities;

    @Override
    @Transactional
    public OidcUser loadUser(OidcUserRequest request) {
        OidcUser google = super.loadUser(request);                   // đã kiểm tra ID token, đã gọi UserInfo
        String issuer = google.getIssuer().toString();
        String subject = google.getSubject();

        Long userId = identities.findUserId(issuer, subject)
                .orElseThrow(() -> new OAuth2AuthenticationException(
                        new OAuth2Error("account_link_required"),     // chưa liên kết: chuyển sang luồng liên kết
                        "Cần xác nhận tài khoản ShopNow trước khi liên kết"));

        Set<GrantedAuthority> authorities = Set.of(new SimpleGrantedAuthority("ROLE_CUSTOMER"));
        return new DefaultOidcUser(authorities, google.getIdToken(), google.getUserInfo(), "sub") {
            @Override public String getName() { return String.valueOf(userId); }   // danh tính nội bộ
        };
    }
}
```

Luồng liên kết riêng (rút gọn):

1. Gặp lỗi `account_link_required`, ứng dụng chuyển tới trang "Liên kết tài khoản Google". Nếu `email_verified` là `true` và email trùng một tài khoản ShopNow, trang yêu cầu người dùng **đăng nhập bằng mật khẩu ShopNow** hoặc bấm liên kết một lần gửi tới email đó.
2. Sau khi chứng minh sở hữu, ghi `(user_id, issuer, subject)` vào `external_identities`.
3. Nếu email chưa tồn tại, tạo tài khoản mới gắn ngay với `(iss, sub)`.

Các điểm quyết định:

1. **`(iss, sub)` là khoá**; email chỉ là gợi ý để tìm tài khoản cần chứng minh sở hữu.
2. **`getName()` trả id nội bộ**, để phần còn lại của ứng dụng (truy vấn theo `customer_id`) không phụ thuộc vào IdP nào đã được dùng.
3. Với ứng dụng mobile dùng "Sign in with Google" gốc, ứng dụng gửi **ID token** của Google (không phải access token) lên backend; backend kiểm tra chữ ký, `iss`, và `aud` phải là client id của ShopNow trên Google, sửa sự cố thứ hai ở mục 1.1.

### 4.3 Đăng xuất RP-initiated

```java
@Bean
SecurityFilterChain portalLogout(HttpSecurity http, ClientRegistrationRepository registrations) throws Exception {
    OidcClientInitiatedLogoutSuccessHandler toIdp = new OidcClientInitiatedLogoutSuccessHandler(registrations);
    toIdp.setPostLogoutRedirectUri("{baseUrl}/goodbye");
    http.logout(l -> l.logoutSuccessHandler(toIdp));
    // ... các cấu hình khác của chuỗi như mục 4.1
    return http.build();
}
```

Các điểm quyết định:

1. **`POST /logout`** (kèm CSRF token) huỷ phiên RP, rồi handler chuyển hướng tới `end_session_endpoint` (đọc từ discovery) với `id_token_hint` và `post_logout_redirect_uri`.
2. **`post_logout_redirect_uri` phải được đăng ký** ở IdP như redirect URI; IdP từ chối URI lạ để tránh open redirect.
3. **Trang `/goodbye` là trang công khai**; nếu nó yêu cầu đăng nhập, người dùng sẽ bị chuyển ngay về IdP và đăng nhập lại (khi phiên IdP chưa hết), trông như "không đăng xuất được".

### 4.4 Back-channel logout

Spring Security 6.2 trở lên hỗ trợ sẵn phía RP:

```java
@Bean
SecurityFilterChain portalWithBackChannel(HttpSecurity http) throws Exception {
    http.oidcLogout(l -> l.backChannel(Customizer.withDefaults()))   // endpoint /logout/connect/back-channel/{registrationId}
        .oauth2Login(Customizer.withDefaults())
        .authorizeHttpRequests(a -> a.anyRequest().authenticated());
    return http.build();
}

@Bean
OidcSessionRegistry oidcSessionRegistry(RedisTemplate<String, Object> redis) {
    return new RedisOidcSessionRegistry(redis);                     // tự viết: ánh xạ sid -> id phiên Spring Session
}
```

Cấu hình phía Keycloak: client `seller-portal` đặt "Backchannel logout URL" là `https://seller.shopnow.vn/logout/connect/back-channel/keycloak` và bật "Backchannel logout session required" để logout token có `sid`.

Các điểm quyết định:

1. **Endpoint được Spring Security mở sẵn** và không yêu cầu đăng nhập hay CSRF token; nó tự kiểm tra chữ ký và claim của logout token bằng JWKS của IdP.
2. **`OidcSessionRegistry` mặc định nằm trong bộ nhớ**: với nhiều instance, request back-channel có thể tới instance không biết `sid` đó. ShopNow lưu ánh xạ vào Redis, cùng chỗ với Spring Session (bài [Xác thực bằng session](session-authentication)), và huỷ phiên qua `SessionRepository`. `RedisOidcSessionRegistry` là lớp tự viết, cài đặt interface `OidcSessionRegistry`.
3. **Mạng**: IdP phải gọi được tới RP; với RP nằm sau load balancer nội bộ, cần đường đi từ Keycloak tới đó, và endpoint không nên mở cho cả internet (giới hạn theo IP nguồn của IdP ở load balancer là một lớp bổ sung).

Kiểm chứng: đăng nhập vào hai ứng dụng, đăng xuất ở một ứng dụng, kiểm tra log của ứng dụng còn lại có dòng nhận logout token và request tiếp theo bị chuyển tới trang đăng nhập.

### 4.5 Xác thực tăng cường cho thao tác nhạy cảm

Hoàn tiền trên 5 triệu yêu cầu nhân viên đã xác thực bằng MFA trong 5 phút gần nhất (bài [Mô hình phân quyền](authorization-models), chính sách hoàn tiền). Khi điều kiện chưa thoả, ứng dụng chuyển người dùng tới IdP với `max_age` và `acr_values`:

```java
resolver.setAuthorizationRequestCustomizer(
        OAuth2AuthorizationRequestCustomizers.withPkce().andThen(builder -> {
            HttpServletRequest req = ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
            if ("refund".equals(req.getParameter("step_up"))) {
                builder.additionalParameters(p -> {
                    p.put("max_age", "300");          // phiên IdP phải mới trong 5 phút, nếu không IdP hỏi đăng nhập lại
                    p.put("acr_values", "mfa");       // yêu cầu mức có MFA (tên mức do IdP định nghĩa)
                });
            }
        }));
```

```java
boolean recentMfa(OidcUser user, Duration within) {
    Instant authTime = user.getAuthenticatedAt();                 // claim auth_time
    List<String> amr = user.getIdToken().getClaimAsStringList("amr");
    return authTime != null && authTime.isAfter(Instant.now().minus(within))
            && amr != null && (amr.contains("otp") || amr.contains("hwk"));
}
```

Các điểm quyết định:

1. **Kiểm tra `auth_time` và `amr` ở RP** sau khi nhận ID token mới; không tin rằng IdP chắc chắn đã áp dụng `acr_values` (đặc tả cho phép IdP bỏ qua).
2. **Giá trị `acr` và `amr` phụ thuộc IdP**: Keycloak cho phép cấu hình "authentication flow" theo mức; thống nhất tên mức giữa đội IdP và đội ứng dụng.
3. **Dùng `RequestContextHolder` là rút gọn**; bản đầy đủ truyền ý định tăng cường qua tham số của đường dẫn bắt đầu đăng nhập, xử lý trong một resolver tuỳ chỉnh.

### 4.6 Kiểm thử

```java
@Test
void staffWithRoleSeesPortal() throws Exception {
    mvc.perform(get("/orders").with(oidcLogin()
            .idToken(t -> t.subject("f3c1e9a2").claim("amr", List.of("pwd", "otp")))
            .authorities(new SimpleGrantedAuthority("ROLE_SELLER_STAFF"))))
       .andExpect(status().isOk());
}

@Test
void unauthenticatedIsRedirectedToIdp() throws Exception {
    mvc.perform(get("/orders"))
       .andExpect(status().is3xxRedirection())
       .andExpect(redirectedUrl("http://localhost/oauth2/authorization/keycloak"));
}
```

`oidcLogin()` tạo sẵn `OidcUser` mà không gọi IdP, phù hợp cho test phân quyền. Kiểm tra tích hợp thật (chữ ký, `nonce`, back-channel) chạy với Keycloak trong Testcontainers (`dasniko/testcontainers-keycloak`) và một realm nhập từ file JSON, để test không phụ thuộc IdP thật.

### 4.7 Ứng dụng mobile đăng nhập bằng Google: kiểm tra ID token ở backend

Ứng dụng iOS và Android dùng SDK "Sign in with Google" gốc của hệ điều hành, nhận **ID token** của Google ngay trên thiết bị. Backend của ShopNow không chạy luồng chuyển hướng; nó nhận ID token, tự kiểm tra, rồi phát token của chính ShopNow:

```java
@Configuration
public class GoogleIdTokenConfig {
    // client id của ShopNow trên Google, mỗi nền tảng một id
    private static final Set<String> SHOPNOW_CLIENT_IDS = Set.of(
            "1234-ios.apps.googleusercontent.com", "1234-android.apps.googleusercontent.com");

    @Bean
    JwtDecoder googleIdTokenDecoder() {
        NimbusJwtDecoder decoder = NimbusJwtDecoder
                .withJwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .build();
        OAuth2TokenValidator<Jwt> issuer = new JwtClaimValidator<String>(JwtClaimNames.ISS,
                iss -> "https://accounts.google.com".equals(iss) || "accounts.google.com".equals(iss));
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>(JwtClaimNames.AUD,
                aud -> aud != null && aud.stream().anyMatch(SHOPNOW_CLIENT_IDS::contains));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                new JwtTimestampValidator(), issuer, audience));
        return decoder;
    }
}

@PostMapping("/api/auth/google")
public TokenResponse loginWithGoogle(@RequestBody @Valid GoogleLoginRequest body) {
    Jwt idToken = googleIdTokenDecoder.decode(body.idToken());          // sai chữ ký, sai aud, hết hạn: JwtException
    String issuer = "https://accounts.google.com";                      // chuẩn hoá hai dạng iss của Google
    long userId = externalIdentities.findUserId(issuer, idToken.getSubject())
            .orElseThrow(() -> new AccountLinkRequiredException(idToken.getClaimAsString("email")));
    return tokenService.issueFor(userId, "mobile");                     // access + refresh token của ShopNow
}
```

Các điểm quyết định:

1. **Audience là client id của ShopNow**: đây là kiểm tra chặn đúng sự cố thứ hai ở mục 1.1. ID token Google phát cho ứng dụng khác có `aud` khác, nên bị từ chối dù chữ ký hợp lệ.
2. **Google dùng hai dạng `iss`** (có và không có `https://`), nên validator chấp nhận cả hai rồi chuẩn hoá trước khi tra liên kết.
3. **Không tin `email` để đăng nhập**; email chỉ dùng để gợi ý tài khoản trong luồng liên kết (mục 4.2), và chỉ khi `email_verified` là `true`.
4. **Chống phát lại**: SDK gốc cho phép truyền `nonce` do backend sinh; backend phát `nonce` ngắn hạn qua một endpoint, ứng dụng đưa vào yêu cầu đăng nhập, và backend kiểm tra claim `nonce` trong ID token khớp với giá trị đã phát và chưa dùng.
5. **Sau khi kiểm tra, ID token của Google không được dùng tiếp**: ứng dụng gọi API bằng access token do ShopNow phát (bài [JWT](jwt-token-auth)); thời hạn phiên và việc thu hồi do ShopNow kiểm soát.

Kiểm chứng: test với JWKS giả (khoá tạo trong test, `MockWebServer` phục vụ `/certs`), ký ba token: đúng mọi claim, sai `aud`, hết hạn; chỉ token đầu tiên được chấp nhận. Trên môi trường staging, đăng nhập bằng một ứng dụng Google khác và gửi ID token của nó tới `/api/auth/google`, kỳ vọng 401.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dùng access token để đăng nhập

- **Triệu chứng:** backend nhận access token từ client, gọi UserInfo, đăng nhập theo kết quả.
- **Nguyên nhân:** nhầm uỷ quyền với xác thực.
- **Cách phát hiện:** tìm chỗ backend nhận token của nhà cung cấp ngoài và chỉ gọi UserInfo.
- **Cách sửa:** nhận và kiểm tra ID token với `aud` là client của mình, hoặc chạy luồng authorization code ở backend.

### 5.2 Liên kết tài khoản theo email

- **Triệu chứng:** tài khoản bị chiếm qua một IdP khác có cùng email.
- **Cách sửa:** khoá liên kết là `(iss, sub)`; yêu cầu chứng minh sở hữu trước khi liên kết; chỉ tin `email_verified` của IdP có thẩm quyền.

### 5.3 Đăng xuất chỉ cục bộ

- **Triệu chứng:** sau khi bấm đăng xuất, mở lại ứng dụng thì tự đăng nhập; các ứng dụng khác vẫn đăng nhập.
- **Cách sửa:** RP-initiated logout tới IdP, và back-channel logout cho mọi RP.

### 5.4 Lỗi `nonce` hoặc `state` không khớp khi chạy nhiều instance

- **Triệu chứng:** đăng nhập lỗi ngẫu nhiên sau khi chuyển hướng từ IdP.
- **Nguyên nhân:** request khởi tạo và callback tới hai instance khác nhau, phiên không chia sẻ; hoặc cookie `SameSite=Strict` không được gửi khi IdP chuyển hướng về.
- **Cách sửa:** Spring Session dùng chung; cookie phiên của RP dùng `SameSite=Lax`.

:::pitfall Gửi ID token tới API
ID token có `aud` là client, không phải API; API nhận nó là chấp nhận một token không dành cho mình. Gọi API bằng access token; ID token chỉ ở lại client.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cơ chế đăng xuất | Phụ thuộc trình duyệt | Tin cậy | Chi phí |
|---|---|---|---|
| Cục bộ | Không | Chỉ một RP | Thấp |
| RP-initiated | Có | Phiên IdP và RP khởi tạo | Thấp |
| Front-channel | Có, cookie trong iframe | Giảm dần do chặn cookie bên thứ ba | Trung bình |
| Back-channel | Không | Cao | Cần sổ đăng ký phiên, mạng từ IdP tới RP |

| Lựa chọn IdP | Ưu | Nhược |
|---|---|---|
| Tự vận hành (Keycloak) | Kiểm soát hoàn toàn, không phí theo người dùng | Phải vận hành sẵn sàng cao, nâng cấp, bảo mật |
| Dịch vụ quản lý (Auth0, Cognito, Entra ID) | Ít vận hành, nhiều tính năng sẵn | Chi phí theo người dùng, phụ thuộc nhà cung cấp |
| Spring Authorization Server | Tuỳ biến bằng code Java | Tự xây nhiều thứ (giao diện, MFA, quản trị) |

So với **SAML**: SAML là chuẩn XML lâu đời, phổ biến trong doanh nghiệp và ứng dụng SaaS cũ; OIDC dựa trên JSON và JWT, hợp với SPA, mobile và API. IdP như Keycloak hỗ trợ cả hai, cho phép ứng dụng mới dùng OIDC trong khi vẫn liên kết với hệ thống cũ bằng SAML.

## 7. Vận hành production

- **IdP là phụ thuộc của mọi lần đăng nhập**: chạy nhiều instance, database có bản sao, kho phiên IdP dùng chung; SLO riêng cho luồng đăng nhập. Khi IdP sự cố, các phiên RP đang có vẫn hoạt động, nhưng không ai đăng nhập mới được.
- **Khởi động không phụ thuộc IdP**: cấu hình bằng `issuer-uri` buộc RP đọc discovery lúc khởi động; cân nhắc khai báo tường minh endpoint và JWKS URI để service khởi động được khi IdP tạm không trả lời.
- **Độ dài phiên**: phiên IdP cho nhân viên theo ca làm (8–10 giờ), có MFA; phiên RP ngắn hơn với thời gian không hoạt động; phiên cho khách hàng dài hơn nhưng thao tác nhạy cảm cần xác thực tăng cường.
- **Xoay khoá ký của IdP** theo lịch, giám sát tỉ lệ lỗi chữ ký ở các RP trong lúc xoay.
- **Đồng hồ**: lệch giờ giữa IdP và RP làm ID token "chưa có hiệu lực" hoặc "hết hạn"; mọi máy đồng bộ NTP.
- **Giám sát**: tỉ lệ đăng nhập thất bại, số lần MFA thất bại, đăng nhập từ quốc gia lạ, số back-channel logout thất bại (RP không trả lời là phiên không bị huỷ).
- **Quy trình khi nhân viên nghỉ việc**: khoá ở IdP, huỷ mọi phiên (kích hoạt back-channel logout), thu hồi refresh token, kiểm tra không còn phiên RP nào sau vài phút.

## 8. Góc phỏng vấn

:::interview "OpenID Connect khác OAuth2 ở đâu? ID token và access token dùng vào việc gì?"
OAuth2 là uỷ quyền: access token cho resource server biết client được làm gì; OIDC thêm lớp danh tính: với scope `openid`, client nhận thêm ID token (JWT do IdP ký) khẳng định người dùng nào vừa xác thực, cho chính client đó. ID token có `aud` là `client_id`, `nonce`, `auth_time`, `amr`; client kiểm tra chữ ký qua JWKS, `iss`, `aud`/`azp`, `exp`, `nonce`, rồi tạo phiên của mình; không gửi ID token tới API. Access token gửi tới API, client không nên đọc nó. Danh tính ổn định là `(iss, sub)`, không phải email. Điểm cộng: discovery, `max_age`/`acr_values` cho xác thực tăng cường, dùng access token để đăng nhập là lỗ hổng.
:::

:::interview "SSO hoạt động thế nào qua nhiều ứng dụng? Đăng xuất toàn bộ (back-channel logout) ra sao?"
IdP giữ phiên riêng bằng cookie trên tên miền của nó; ứng dụng thứ hai chuyển hướng tới IdP, IdP thấy phiên còn và phát mã ngay, ứng dụng nhận ID token riêng (cùng `sub`, `sid`) và tạo phiên RP. Đăng xuất phải chấm dứt cả phiên IdP và phiên ở mọi RP: RP-initiated logout tới `end_session_endpoint` huỷ phiên IdP; back-channel logout để IdP gọi server tới server tới từng RP với logout token chứa `sid`/`sub`, RP kiểm tra chữ ký và huỷ phiên tương ứng. Front-channel bằng iframe ngày càng không tin cậy vì chặn cookie bên thứ ba. Nhiều instance cần sổ đăng ký `sid` dùng chung.
:::

## Key takeaways

- OIDC là lớp danh tính trên OAuth2: ID token cho client biết ai vừa đăng nhập; access token dành cho API.
- Kiểm tra ID token: chữ ký, `iss`, `aud`/`azp`, `exp`, `nonce`; danh tính là `(iss, sub)`, không phải email.
- SSO là nhờ phiên ở IdP; mỗi ứng dụng vẫn có phiên riêng với độ dài riêng.
- Đăng xuất thật cần RP-initiated logout và back-channel logout; nhiều instance cần sổ đăng ký phiên dùng chung.
- Liên kết tài khoản ngoài theo `(iss, sub)` sau khi chứng minh sở hữu; không tự liên kết theo email.
- IdP là phụ thuộc của mọi lần đăng nhập: sẵn sàng cao, xoay khoá có kế hoạch, giám sát và quy trình khoá người dùng.
