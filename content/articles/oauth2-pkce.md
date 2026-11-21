---
id: art-oauth2-pkce
slug: oauth2-pkce
title: "OAuth2 và PKCE: authorization code, client credentials và BFF cho SPA"
summary: "OAuth2 uỷ quyền thế nào: bốn vai trò, authorization code từng bước, PKCE chặn mã bị đánh cắp, state và redirect URI, các grant type và vì sao bỏ implicit, password; cấu hình Spring."
topic: security
subtopic: "Core"
level: intermediate
readTimeMin: 26
tags: [oauth2, pkce, authorization-code, client-credentials, bff, spring-authorization-server]
updatedAt: 2026-11-13
relatedQuestions: [q-security-03, q-security-20]
relatedArticles: [jwt-token-auth, spring-security-architecture, oidc-sso, service-to-service-security]
---

OAuth2 có mặt ở mọi nút "Đăng nhập bằng Google", ở mọi API cho đối tác, ở token mà ứng dụng mobile gửi tới backend. Nhưng OAuth2 không phải giao thức đăng nhập; nó là khung **uỷ quyền**: cho một ứng dụng quyền làm một việc nhất định thay mặt người dùng, mà không cần biết mật khẩu của họ. Hiểu đúng điều đó, cộng với PKCE, `state` và quy tắc redirect URI, là đủ để tránh phần lớn lỗ hổng OAuth2 trong thực tế. Bài này đi qua các luồng chính và cách dựng chúng với Spring.

## 1. Tổng quan: OAuth2 là gì và tại sao cần

Mục này trả lời: OAuth2 giải quyết vấn đề gì, ai tham gia, và nó khác xác thực ở đâu.

### 1.1 Vấn đề cần giải quyết

Ba tình huống ở **ShopNow** trước khi có OAuth2:

- Một ứng dụng quản lý bán hàng của đối tác muốn đọc đơn hàng của người bán trên ShopNow. Cách duy nhất là xin người bán **email và mật khẩu ShopNow**, lưu lại và đăng nhập thay họ. Ứng dụng đó có toàn quyền, kể cả rút tiền; người bán muốn ngừng thì phải đổi mật khẩu.
- SPA bản cũ dùng *implicit flow*: access token trả về ngay trong phần `#` của URL. Token xuất hiện trong lịch sử trình duyệt, và một script phân tích bên thứ ba trên trang đọc được URL đầy đủ.
- Ứng dụng mobile đăng ký scheme `shopnow://callback` để nhận kết quả đăng nhập. Một ứng dụng độc hại trên cùng điện thoại đăng ký cùng scheme và nhận được mã uỷ quyền.

### 1.2 OAuth2 là gì

**OAuth 2.0** (RFC 6749) là khung cho phép một **client** (ứng dụng) nhận **access token** có phạm vi giới hạn để gọi API thay mặt **người dùng**, sau khi người dùng đồng ý tại **authorization server**. Client không bao giờ thấy mật khẩu. Bốn vai trò:

- **Resource owner**: người dùng sở hữu dữ liệu (người bán).
- **Client**: ứng dụng muốn truy cập (ứng dụng của đối tác, SPA, mobile).
- **Authorization server**: nơi người dùng đăng nhập và đồng ý, nơi phát token (`auth.shopnow.vn`).
- **Resource server**: API giữ dữ liệu, kiểm tra token (`api.shopnow.vn`).

Hình dung chìa khoá dành cho nhân viên giữ xe (valet key). Bạn không đưa chùm chìa chính; bạn đưa một chìa chỉ mở cửa và nổ máy, không mở cốp, không mở hộc đựng đồ. Bãi giữ xe chỉ được dùng nó trong buổi tối hôm đó. Muốn thu lại, bạn không cần thay ổ khoá nhà.

### 1.3 Dùng để làm gì

- **Ứng dụng bên thứ ba truy cập dữ liệu người dùng** với phạm vi giới hạn (`orders:read`), thu hồi được.
- **Ứng dụng của chính bạn** (SPA, mobile) lấy token gọi API mà không tự xử lý mật khẩu.
- **Service gọi service** bằng danh tính của chính service (client credentials).
- **Thiết bị không có bàn phím** (TV, máy POS) đăng nhập qua điện thoại (device code).

### 1.4 OAuth2 không phải giao thức xác thực

Access token nói "client này được phép làm X"; nó **không** được thiết kế để nói cho client biết "người dùng là ai". Dùng access token như bằng chứng đăng nhập dẫn tới lỗi nghiêm trọng: một token cấp cho ứng dụng khác bị đem tới ứng dụng của bạn và được chấp nhận như đăng nhập. Để xác thực người dùng, dùng **OpenID Connect**, lớp nằm trên OAuth2, với ID token có `aud` là client của bạn (bài [OpenID Connect và SSO](oidc-sso)).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [JWT](jwt-token-auth).

- **Mục 2**: thuật ngữ.
- **Mục 3**: client và đăng ký client; luồng authorization code từng bước; PKCE; `state` và redirect URI; các grant type khác và vì sao bỏ implicit, password; scope; SPA và mẫu BFF.
- **Mục 4**: Spring Authorization Server đăng ký client, BFF với Spring Security OAuth2 Client, client credentials cho service, ứng dụng mobile, kiểm chứng.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Confidential client** | Client giữ được bí mật (chạy trên server) | BFF, ứng dụng đối tác chạy ở server |
| **Public client** | Client không giữ được bí mật | SPA thuần, ứng dụng mobile |
| **Authorization code** | Mã ngắn hạn, dùng một lần, đổi lấy token | Hạn khoảng 1 phút |
| **Redirect URI** | Địa chỉ authorization server trả kết quả về | `https://app.shopnow.vn/callback` |
| **Scope** | Phạm vi quyền được xin | `orders:read` |
| **`state`** | Giá trị ngẫu nhiên chống CSRF ở callback | 32 byte ngẫu nhiên |
| **PKCE** | Proof Key for Code Exchange, ràng buộc mã với client đã xin | `code_verifier`, `code_challenge` |
| **Grant type** | Cách client lấy token | `authorization_code`, `client_credentials` |
| **BFF** | Backend riêng cho frontend, giữ token phía server | SPA ↔ BFF bằng cookie |

**Mô hình tư duy:** mọi luồng OAuth2 trả lời hai câu: **ai đồng ý** (người dùng tại authorization server, hoặc không ai trong client credentials) và **làm sao bảo đảm token tới đúng client đã xin**. Phần lớn chi tiết của giao thức (redirect URI chính xác, `state`, PKCE, xác thực client) tồn tại để trả lời câu thứ hai.

## 3. Cơ chế hoạt động

Mục này đi qua luồng authorization code từng bước, các cơ chế bảo vệ nó, rồi tới các grant type khác và cách áp dụng cho SPA.

### 3.1 Client và việc đăng ký client

Trước khi dùng OAuth2, client phải được **đăng ký** với authorization server. Đăng ký gồm:

1. **`client_id`**: định danh công khai.
2. **Loại client và cách xác thực client**: confidential client có `client_secret` (gửi qua HTTP Basic hoặc trong body) hoặc khoá riêng (`private_key_jwt`), hoặc mTLS; public client không có bí mật (`none`).
3. **Danh sách redirect URI chính xác** được phép.
4. **Các grant type** được phép dùng.
5. **Các scope** được phép xin.
6. **Chính sách token**: thời hạn access token, refresh token, có xoay vòng không.

Phân biệt confidential và public là cốt lõi: bất kỳ "bí mật" nào nằm trong mã JavaScript hay file cài đặt ứng dụng mobile đều đọc được bằng cách giải nén ứng dụng hoặc xem mã nguồn trang. Vì vậy public client không có `client_secret`, và cần PKCE để thay thế phần bảo đảm mà bí mật lẽ ra cung cấp.

Hệ quả thực tế: mỗi ứng dụng một client riêng (SPA, iOS, Android, đối tác A, đối tác B), để thu hồi, giới hạn scope và theo dõi riêng được.

### 3.2 Luồng authorization code từng bước

Đây là luồng chính cho mọi client có người dùng. Ví dụ SPA của ShopNow (dạng public client, trước khi chuyển sang BFF ở mục 3.7):

1. **Chuẩn bị**: client sinh `state` ngẫu nhiên và `code_verifier` ngẫu nhiên (mục 3.3), lưu tạm (sessionStorage hoặc bộ nhớ).
2. **Chuyển hướng tới authorization server**:

```text
GET https://auth.shopnow.vn/oauth2/authorize
    ?response_type=code
    &client_id=shopnow-spa
    &redirect_uri=https://app.shopnow.vn/callback
    &scope=openid orders:read
    &state=Qm9xZ2...
    &code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM
    &code_challenge_method=S256
```

3. **Người dùng đăng nhập và đồng ý** tại `auth.shopnow.vn`. Mật khẩu chỉ được nhập ở đây, không bao giờ ở client.
4. **Authorization server chuyển hướng về** `https://app.shopnow.vn/callback?code=SplxlOBeZQ...&state=Qm9xZ2...`. Mã có hạn rất ngắn (thường 1–10 phút) và chỉ dùng một lần.
5. **Client kiểm tra `state`** khớp giá trị đã lưu.
6. **Client đổi mã lấy token** qua kênh trực tiếp (không qua trình duyệt điều hướng):

```text
POST https://auth.shopnow.vn/oauth2/token
Content-Type: application/x-www-form-urlencoded

grant_type=authorization_code&code=SplxlOBeZQ...&redirect_uri=https://app.shopnow.vn/callback
&client_id=shopnow-spa&code_verifier=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk
```

7. **Authorization server kiểm tra**: mã tồn tại, chưa dùng, chưa hết hạn, cấp cho đúng `client_id`, `redirect_uri` khớp lần xin, `code_verifier` khớp `code_challenge` đã lưu; client confidential còn phải xác thực bằng bí mật.
8. **Trả token**: `access_token`, `token_type=Bearer`, `expires_in`, có thể kèm `refresh_token` và (với OIDC) `id_token`.

```flow
title: Authorization code + PKCE từ ứng dụng tới authorization server
actors: Trình duyệt, Ứng dụng ShopNow, AuthServer, OrdersApi
Ứng dụng ShopNow -> Ứng dụng ShopNow: sinh state và code_verifier, tính code_challenge = SHA256(verifier) | Verifier giữ lại, chỉ challenge được gửi đi.
Ứng dụng ShopNow -> Trình duyệt: chuyển hướng tới /oauth2/authorize kèm code_challenge và state
Trình duyệt -> AuthServer: người dùng đăng nhập và đồng ý cấp orders:read | Mật khẩu chỉ nhập ở AuthServer.
AuthServer -> AuthServer: lưu code gắn với client_id, redirect_uri, code_challenge
AuthServer --> Trình duyệt: 302 về redirect_uri?code=...&state=... | Mã đi qua trình duyệt: có thể bị lộ, nên phải vô dụng nếu không có verifier.
Trình duyệt -> Ứng dụng ShopNow: callback mang code và state | Ứng dụng kiểm tra state khớp giá trị đã lưu.
Ứng dụng ShopNow -> AuthServer: POST /oauth2/token: code + code_verifier + redirect_uri | Kênh trực tiếp, không qua thanh địa chỉ.
AuthServer -> AuthServer: SHA256(code_verifier) == code_challenge? mã chưa dùng? redirect_uri khớp? | Sai bất kỳ điều gì: invalid_grant.
AuthServer --> Ứng dụng ShopNow: access_token 10 phút, refresh_token
Ứng dụng ShopNow -> OrdersApi: GET /api/orders, Authorization: Bearer access_token | Resource server kiểm tra token như bài JWT.
```

Lý do tách thành hai bước (mã rồi mới token): kết quả bước 4 đi qua **trình duyệt** (thanh địa chỉ, lịch sử, header `Referer`, log của proxy), kênh dễ lộ. Chỉ có mã ngắn hạn, dùng một lần đi qua đó; token đi qua **kênh trực tiếp** ở bước 6.

Hệ quả thực tế: mọi thứ đi qua trình duyệt điều hướng phải được coi là có thể bị nhìn thấy. Thiết kế của luồng đảm bảo thứ bị nhìn thấy là vô dụng nếu thiếu thông tin chỉ client thật có.

### 3.3 PKCE: ràng buộc mã với client đã xin

Với public client, kẻ lấy được mã ở bước 4 (ứng dụng độc hại cùng scheme, log, tiện ích trình duyệt) có thể tự gửi bước 6 vì không có bí mật client nào cần chứng minh. **PKCE** (RFC 7636) chặn điều đó:

1. Client sinh **`code_verifier`**: chuỗi ngẫu nhiên 43–128 ký tự (thường 32 byte ngẫu nhiên mã hoá Base64URL).
2. Tính **`code_challenge = BASE64URL(SHA256(code_verifier))`**, phương thức `S256`. (Phương thức `plain` gửi nguyên verifier, chỉ dùng khi không tính được SHA-256, gần như không bao giờ.)
3. Gửi `code_challenge` ở bước chuyển hướng; authorization server lưu nó cùng mã.
4. Gửi `code_verifier` ở bước đổi token; server tính lại và so sánh.

Kẻ tấn công thấy được `code_challenge` (đi qua trình duyệt) và `code` (đi qua trình duyệt), nhưng không có `code_verifier` (chỉ nằm trong bộ nhớ client), và không thể tính ngược từ hash.

```flow
title: Kẻ tấn công chặn được mã nhưng không có code_verifier
actors: Ứng dụng thật, Ứng dụng độc hại, AuthServer
Ứng dụng thật -> AuthServer: authorize với code_challenge = SHA256(verifier_thật)
AuthServer --> Ứng dụng độc hại: redirect shopnow://callback?code=ABC bị ứng dụng độc hại nhận | Cùng đăng ký custom scheme trên điện thoại.
Ứng dụng độc hại -> AuthServer: POST /token: code=ABC, code_verifier=đoán bừa | Không có verifier thật, không tính ngược được từ challenge.
AuthServer -> AuthServer: SHA256(verifier đoán) khác code_challenge đã lưu
AuthServer -x Ứng dụng độc hại: 400 invalid_grant
AuthServer -> AuthServer: đánh dấu mã ABC đã bị dùng, huỷ | Ứng dụng thật phải xin lại; không token nào bị phát cho kẻ tấn công.
```

Tiêu chuẩn hiện hành (RFC 9700, OAuth 2.0 Security Best Current Practice, và bản dự thảo OAuth 2.1) yêu cầu PKCE cho **mọi** client dùng authorization code, kể cả confidential client: PKCE còn chặn **tấn công chèn mã** (kẻ tấn công đưa mã của họ vào phiên của nạn nhân).

Hệ quả thực tế: bật PKCE bắt buộc (`require_proof_key`) ở authorization server cho mọi client; thư viện client hiện đại (Spring Security OAuth2 Client, AppAuth) tự sinh verifier và challenge.

### 3.4 `state`, redirect URI và tấn công ở callback

**`state`** chống CSRF trên callback: không có nó, kẻ tấn công có thể dụ nạn nhân mở `https://app.shopnow.vn/callback?code=<mã của kẻ tấn công>`, khiến ứng dụng của nạn nhân đăng nhập bằng tài khoản kẻ tấn công (nạn nhân sau đó lưu địa chỉ hay thẻ vào tài khoản của kẻ tấn công). Client sinh `state` ngẫu nhiên, gắn với phiên trình duyệt, và từ chối callback có `state` không khớp. PKCE cũng chặn được kiểu tấn công này, nhưng `state` vẫn được dùng để chống CSRF và mang thông tin điều hướng sau đăng nhập.

**Redirect URI** phải được authorization server so khớp **chính xác** với danh sách đăng ký:

- Cho phép ký tự đại diện (`https://*.shopnow.vn/*`) hay so khớp tiền tố mở cửa cho kẻ tấn công dùng một tên miền con bị chiếm, hoặc một trang có **open redirect** (`/go?url=...`), để chuyển mã tới máy chủ của họ.
- Với ứng dụng mobile, ưu tiên **liên kết HTTPS được xác minh** (Android App Links, iOS Universal Links) thay vì custom scheme, vì hệ điều hành chỉ giao liên kết cho ứng dụng đã chứng minh sở hữu tên miền; sự cố thứ ba ở mục 1.1 không xảy ra được.

Hệ quả thực tế: redirect URI là danh sách chính xác, mỗi môi trường đăng ký riêng (`localhost` cho dev chỉ ở client dev), và không bao giờ có ký tự đại diện ở production.

### 3.5 Các grant type khác

| Grant type | Ai dùng | Cơ chế | Trạng thái |
|---|---|---|---|
| Authorization code + PKCE | Ứng dụng có người dùng | Mục 3.2 | Khuyến nghị |
| Client credentials | Service, job, đối tác gọi bằng danh tính của chính họ | Client xác thực bằng bí mật hoặc khoá, nhận token trực tiếp; không có người dùng | Khuyến nghị cho máy với máy |
| Refresh token | Client đã có refresh token | Đổi lấy access token mới | Dùng kèm, xoay vòng cho public client |
| Device authorization (RFC 8628) | TV, thiết bị không bàn phím | Thiết bị hiển thị mã, người dùng nhập trên điện thoại, thiết bị hỏi định kỳ | Dùng khi cần |
| Implicit | SPA cũ | Token trả trong fragment của URL | **Bị loại bỏ** |
| Resource owner password | Ứng dụng tự nhận mật khẩu | Client gửi tên đăng nhập và mật khẩu lấy token | **Bị loại bỏ** |

Vì sao bỏ **implicit**: token đi qua trình duyệt (URL), lộ qua lịch sử, `Referer`, script trên trang; không có refresh token an toàn; không ràng buộc được token với client. Authorization code + PKCE làm được mọi thứ implicit làm mà không có các nhược điểm đó.

Vì sao bỏ **password grant**: client thấy mật khẩu, đúng điều OAuth2 sinh ra để tránh; không hỗ trợ được MFA, đăng nhập qua nhà cung cấp danh tính khác, hay màn hình đồng ý; huấn luyện người dùng nhập mật khẩu vào ứng dụng bất kỳ, tạo điều kiện cho lừa đảo.

Hệ quả thực tế: ShopNow chỉ bật authorization code + PKCE cho ứng dụng có người dùng và client credentials cho máy với máy; hai grant cũ không được đăng ký cho client nào.

### 3.6 Scope và sự đồng ý

**Scope** là chuỗi phạm vi client xin (`orders:read`, `products:write`). Quy trình:

1. Client xin các scope cần thiết ở bước chuyển hướng.
2. Authorization server chỉ cho phép scope nằm trong đăng ký của client, hiển thị màn hình đồng ý cho người dùng (với client bên thứ ba).
3. Token chứa scope **thực sự được cấp** (có thể ít hơn số xin); client phải đọc trường `scope` trong phản hồi.
4. Resource server chuyển scope thành quyền (`SCOPE_orders:read`) và kiểm tra ở từng endpoint.

Scope giới hạn **client**, không thay cho quyền của **người dùng**: token `orders:read` của khách 42 vẫn chỉ đọc được đơn của khách 42; kiểm tra sở hữu vẫn phải có (bài [Mô hình phân quyền](authorization-models)).

Hệ quả thực tế: thiết kế scope theo nhóm tài nguyên và hành động, đủ chi tiết để đối tác chỉ xin đúng phần cần (`orders:read`, không phải `seller:all`).

### 3.7 SPA và mẫu BFF

SPA thuần là public client chạy trong trình duyệt; dù có PKCE, access token và refresh token vẫn nằm trong JavaScript, và một lỗi XSS là đủ để lấy chúng. Mẫu **BFF** (Backend for Frontend) thay đổi điều đó:

1. Một backend nhỏ (BFF) cùng tên miền với SPA là **confidential client** của authorization server.
2. BFF thực hiện luồng authorization code + PKCE, nhận token, **giữ token trong session phía server**.
3. Trình duyệt chỉ có cookie session `HttpOnly`, `Secure`, `SameSite` với BFF.
4. SPA gọi API qua BFF; BFF gắn access token và chuyển tiếp (hoặc gọi API thay SPA), tự làm mới token khi hết hạn.

Hệ quả thực tế: token không bao giờ có mặt trong JavaScript; cái giá là thêm một thành phần, và vì dùng cookie, BFF phải chống CSRF (bài [XSS, CSRF, CORS](web-security-xss-csrf-cors)). Đây là kiến trúc được khuyến nghị cho ứng dụng trình duyệt trong tài liệu "OAuth 2.0 for Browser-Based Applications" của IETF.

## 4. Sử dụng trong thực tế

Phần này dựng OAuth2 cho ShopNow: đăng ký client trên Spring Authorization Server, BFF cho SPA, client credentials giữa các service, ứng dụng mobile, và kiểm chứng các cơ chế bảo vệ.

### 4.1 Đăng ký client trên Spring Authorization Server

```java
@Configuration
public class ClientRegistrations {

    @Bean
    RegisteredClientRepository registeredClients(PasswordEncoder encoder) {
        RegisteredClient bff = RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId("shopnow-web-bff")
                .clientSecret(encoder.encode(System.getenv("BFF_CLIENT_SECRET")))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://app.shopnow.vn/login/oauth2/code/shopnow")     // khớp chính xác
                .scope(OidcScopes.OPENID).scope("orders:read").scope("orders:write")
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)                       // PKCE bắt buộc, kể cả client confidential
                        .requireAuthorizationConsent(false)          // ứng dụng của chính ShopNow
                        .build())
                .tokenSettings(TokenSettings.builder()
                        .accessTokenTimeToLive(Duration.ofMinutes(10))
                        .refreshTokenTimeToLive(Duration.ofDays(14))
                        .reuseRefreshTokens(false)                   // xoay vòng refresh token
                        .build())
                .build();

        RegisteredClient partner = RegisteredClient.withId(UUID.randomUUID().toString())
                .clientId("partner-salesapp")
                .clientSecret(encoder.encode(System.getenv("PARTNER_SALESAPP_SECRET")))
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
                .redirectUri("https://salesapp.partner.vn/oauth/shopnow/callback")
                .scope("orders:read")                                 // đối tác chỉ được đọc đơn
                .clientSettings(ClientSettings.builder()
                        .requireProofKey(true)
                        .requireAuthorizationConsent(true)            // người bán phải đồng ý
                        .build())
                .build();

        return new InMemoryRegisteredClientRepository(bff, partner);
    }
}
```

Các điểm quyết định:

1. **Mỗi client một bản ghi**, với redirect URI chính xác và danh sách scope tối thiểu; đối tác chỉ có `orders:read`, sửa tình huống đầu tiên ở mục 1.1: người bán đồng ý cho đúng quyền đó, và thu hồi bất cứ lúc nào mà không đổi mật khẩu.
2. **`requireProofKey(true)` cho cả client confidential**, theo RFC 9700.
3. **`requireAuthorizationConsent`**: bật cho bên thứ ba, tắt cho ứng dụng của chính ShopNow.
4. **Bí mật client lưu dạng hash** (`encoder.encode`) và nạp từ biến môi trường hoặc hệ thống quản lý bí mật; production dùng `JdbcRegisteredClientRepository` thay cho bản trong bộ nhớ.
5. Spring Boot 3.1+ cũng hỗ trợ khai báo client bằng thuộc tính `spring.security.oauth2.authorizationserver.client.*`; khai báo bằng code như trên dễ review hơn khi có nhiều chính sách khác nhau.

### 4.2 BFF cho SPA với Spring Security OAuth2 Client

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          shopnow:
            client-id: shopnow-web-bff
            client-secret: ${BFF_CLIENT_SECRET}
            authorization-grant-type: authorization_code
            redirect-uri: "{baseUrl}/login/oauth2/code/{registrationId}"
            scope: openid, orders:read, orders:write
        provider:
          shopnow:
            issuer-uri: https://auth.shopnow.vn
```

```java
@Configuration
public class BffSecurityConfig {

    @Bean
    SecurityFilterChain bff(HttpSecurity http, ClientRegistrationRepository registrations) throws Exception {
        DefaultOAuth2AuthorizationRequestResolver resolver =
                new DefaultOAuth2AuthorizationRequestResolver(registrations, "/oauth2/authorization");
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());

        http.authorizeHttpRequests(a -> a
                .requestMatchers("/", "/assets/**").permitAll()
                .anyRequest().authenticated())
            .oauth2Login(o -> o.authorizationEndpoint(e -> e.authorizationRequestResolver(resolver)))
            .csrf(c -> c.csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()));
        return http.build();
    }

    @Bean
    RestClient ordersApi(RestClient.Builder builder, OAuth2AuthorizedClientManager clients) {
        return builder.baseUrl("https://api.shopnow.vn")
                .requestInterceptor(new OAuth2ClientHttpRequestInterceptor(clients))   // Spring Security 6.4+
                .build();
    }
}

@RestController
@RequestMapping("/bff/orders")
public class BffOrdersController {
    private final RestClient ordersApi;

    @GetMapping
    public String list() {
        return ordersApi.get().uri("/api/orders")
                .attributes(clientRegistrationId("shopnow"))       // gắn access token của người dùng hiện tại
                .retrieve().body(String.class);
    }
}
```

Các điểm quyết định:

1. **Spring Security OAuth2 Client** lo toàn bộ luồng: sinh `state`, PKCE (với client confidential phải bật bằng `withPkce()`; với client public thì tự bật), kiểm tra callback, đổi mã lấy token, lưu token trong `OAuth2AuthorizedClientRepository` gắn với session.
2. **`OAuth2ClientHttpRequestInterceptor`** đọc token của người dùng hiện tại, tự làm mới khi hết hạn bằng refresh token, và gắn header `Authorization`; với phiên bản cũ hơn 6.4, dùng `OAuth2AuthorizedClientManager.authorize(...)` thủ công.
3. **CSRF giữ bật** vì SPA dùng cookie session với BFF.
4. **Session của BFF** nên lưu bằng Spring Session trên Redis nếu chạy nhiều instance, vì token nằm trong đó (bài [Xác thực bằng session](session-authentication)).

### 4.3 Client credentials giữa các service

Service tính phí vận chuyển gọi `pricing-api` bằng danh tính của chính nó:

```yaml
spring:
  security:
    oauth2:
      client:
        registration:
          pricing:
            client-id: shipping-service
            client-secret: ${SHIPPING_SERVICE_SECRET}
            authorization-grant-type: client_credentials
            scope: pricing:read
        provider:
          pricing:
            token-uri: https://auth.shopnow.vn/oauth2/token
```

```java
@Bean
RestClient pricingClient(RestClient.Builder builder, OAuth2AuthorizedClientManager clients) {
    return builder.baseUrl("https://pricing-api.internal")
            .requestInterceptor(new OAuth2ClientHttpRequestInterceptor(clients))
            .defaultRequest(r -> r.attributes(clientRegistrationId("pricing")))
            .build();
}
```

Các điểm quyết định:

1. **Không có người dùng**: token có `sub` là `shipping-service`; resource server phân quyền theo client, không theo người dùng.
2. **Token được cache** và làm mới khi sắp hết hạn bởi `OAuth2AuthorizedClientManager`; không xin token mới cho mỗi request.
3. **Ngoài ngữ cảnh request web** (job, consumer Kafka), cần một `AuthorizedClientServiceOAuth2AuthorizedClientManager` thay vì manager mặc định vốn dựa trên request hiện tại.
4. Bí mật client có thể thay bằng `private_key_jwt` hoặc mTLS để không có bí mật dùng chung; bài [Bảo mật service-to-service](service-to-service-security) đi sâu.

### 4.4 Ứng dụng mobile

Ứng dụng iOS và Android của ShopNow là public client, theo RFC 8252 (OAuth 2.0 for Native Apps):

1. **Mở trình duyệt hệ thống** (`ASWebAuthenticationSession` trên iOS, Custom Tabs trên Android), **không dùng WebView nhúng**: WebView cho phép ứng dụng đọc mật khẩu người dùng gõ vào và không chia sẻ phiên đăng nhập với trình duyệt.
2. **Redirect URI là liên kết HTTPS được xác minh**: `https://app.shopnow.vn/oauth/callback` cấu hình App Links và Universal Links; hệ điều hành chỉ giao cho ứng dụng của ShopNow.
3. **PKCE bắt buộc**, không có `client_secret` trong ứng dụng.
4. **Lưu refresh token trong Keychain hoặc Keystore**; refresh token xoay vòng (bài [JWT](jwt-token-auth)).
5. **Dùng thư viện AppAuth** thay vì tự viết luồng.

### 4.5 Kiểm chứng các cơ chế bảo vệ

ShopNow có bộ test tích hợp chạy với Spring Authorization Server trong môi trường test:

1. **PKCE bắt buộc**: gửi `/oauth2/authorize` không có `code_challenge`, kỳ vọng lỗi `invalid_request`; đổi mã với `code_verifier` sai, kỳ vọng `invalid_grant`.
2. **Mã dùng một lần**: đổi cùng một mã hai lần, lần hai `invalid_grant`.
3. **Redirect URI chính xác**: gửi `redirect_uri=https://app.shopnow.vn/callback/../evil`, kỳ vọng bị từ chối và **không chuyển hướng** tới URI đó.
4. **Scope ngoài đăng ký**: client đối tác xin `orders:write`, kỳ vọng `invalid_scope`.
5. **Grant bị cấm**: gửi `grant_type=password`, kỳ vọng `unsupported_grant_type`.

Ví dụ kiểm tra nhanh bằng `curl` cho client credentials:

```bash
curl -s -u shipping-service:"$SHIPPING_SERVICE_SECRET" \
  -d grant_type=client_credentials -d scope=pricing:read \
  https://auth.shopnow.vn/oauth2/token | jq '{scope, expires_in}'
```

Kết quả phải có `scope` đúng bằng `pricing:read` và `expires_in` bằng thời hạn đã cấu hình. Giải mã access token (phần payload) và kiểm tra `aud`, `sub`, `scope` là bước kiểm chứng nhanh khi tích hợp client mới.

### 4.6 Thu hồi quyền của đối tác và trang "ứng dụng đã kết nối"

Lợi ích lớn nhất của OAuth2 với người bán là **thu hồi được** quyền của một ứng dụng mà không đổi mật khẩu. ShopNow làm điều này qua ba phần:

1. **Trang "Ứng dụng đã kết nối"** trong tài khoản người bán: liệt kê các client đã được đồng ý, scope đã cấp, thời điểm cấp và lần dùng gần nhất.
2. **Nút "Ngắt kết nối"**: xoá sự đồng ý và mọi token của client đó cho người bán đó.
3. **Endpoint thu hồi chuẩn** (RFC 7009) để chính client tự thu hồi token khi người dùng đăng xuất khỏi ứng dụng của đối tác: `POST /oauth2/revoke` với `token=...` và xác thực client; Spring Authorization Server có sẵn endpoint này.

Phần ngắt kết nối dùng hai dịch vụ của Spring Authorization Server:

```java
@Service
public class ConnectedAppsService {
    private final RegisteredClientRepository clients;
    private final OAuth2AuthorizationConsentService consents;
    private final JdbcTemplate jdbc;                      // bảng oauth2_authorization của JdbcOAuth2AuthorizationService

    @Transactional
    public void disconnect(String sellerUsername, String clientId) {
        RegisteredClient client = clients.findByClientId(clientId);
        if (client == null) return;
        OAuth2AuthorizationConsent consent = consents.findById(client.getId(), sellerUsername);
        if (consent != null) consents.remove(consent);   // lần sau phải đồng ý lại
        jdbc.update("""
                DELETE FROM oauth2_authorization
                WHERE registered_client_id = ? AND principal_name = ?
                """, client.getId(), sellerUsername);     // huỷ mọi access và refresh token đã phát
    }
}
```

Các điểm quyết định:

1. **Xoá cả sự đồng ý lẫn bản ghi authorization**: chỉ xoá đồng ý thì refresh token cũ vẫn làm mới được; chỉ xoá token thì lần sau ứng dụng xin lại sẽ không cần người bán đồng ý.
2. **Access token đang lưu hành vẫn sống tới khi hết hạn** (10 phút) nếu là JWT tự chứa; với đối tác cần thu hồi tức thì, cấu hình client đó dùng token mờ (`OAuth2TokenFormat.REFERENCE`) và resource server kiểm tra bằng introspection.
3. **Truy vấn trực tiếp bảng `oauth2_authorization`** là rút gọn; `OAuth2AuthorizationService` không có hàm tìm theo người dùng và client, nên cách thường làm là thêm một repository đọc bảng này, hoặc lưu thêm chỉ mục riêng.
4. **Ghi nhật ký kiểm toán** mỗi lần cấp và thu hồi: ai, client nào, scope nào, lúc nào.

Kiểm chứng: sau khi ngắt kết nối, refresh token của đối tác trả `invalid_grant`, và lần chuyển hướng `/oauth2/authorize` tiếp theo hiện lại màn hình đồng ý. Metric số token phát theo `client_id` giúp phát hiện client hoạt động bất thường (tăng đột biến có thể là bí mật client bị lộ), và là căn cứ để chủ động thu hồi.

## 5. Bẫy thường gặp và sự cố

### 5.1 Redirect URI cho phép ký tự đại diện

- **Triệu chứng:** mã uỷ quyền bị chuyển tới tên miền con hoặc trang có open redirect.
- **Cách phát hiện:** rà soát danh sách đăng ký; test gửi redirect URI biến thể.
- **Cách sửa:** so khớp chính xác, mỗi môi trường đăng ký riêng.

### 5.2 Thiếu `state` hoặc PKCE

- **Triệu chứng:** người dùng bị đăng nhập vào tài khoản của người khác; mã bị đánh cắp đổi được token.
- **Cách sửa:** dùng thư viện client chuẩn; bật bắt buộc PKCE ở authorization server.

### 5.3 Bí mật client trong ứng dụng công khai

- **Triệu chứng:** `client_secret` nằm trong bundle JavaScript hay file APK.
- **Cách sửa:** đăng ký là public client với PKCE, hoặc chuyển sang BFF.

### 5.4 Dùng access token như bằng chứng đăng nhập

- **Triệu chứng:** ứng dụng nhận bất kỳ access token hợp lệ nào từ cùng nhà cung cấp làm đăng nhập.
- **Cách sửa:** dùng OpenID Connect và kiểm tra ID token với `aud` là client của mình.

:::pitfall WebView nhúng cho màn hình đăng nhập
WebView trong ứng dụng cho phép ứng dụng chèn script đọc mật khẩu, và người dùng không có thanh địa chỉ để kiểm tra mình đang ở đâu. Google và nhiều nhà cung cấp danh tính chặn đăng nhập từ WebView. Luôn dùng trình duyệt hệ thống.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Loại ứng dụng | Luồng | Token nằm ở | Ghi chú |
|---|---|---|---|
| SPA với BFF | Authorization code + PKCE, client confidential | Server (session BFF) | Khuyến nghị |
| SPA thuần | Authorization code + PKCE, public client | Bộ nhớ JavaScript | Rủi ro XSS lấy token |
| Ứng dụng mobile | Authorization code + PKCE, public client | Keychain/Keystore | Trình duyệt hệ thống, App Links |
| Ứng dụng web phía server của đối tác | Authorization code + PKCE, confidential | Server của đối tác | Màn hình đồng ý |
| Service, job | Client credentials | Bộ nhớ service | Không có người dùng |
| Thiết bị không bàn phím | Device authorization | Thiết bị | Người dùng xác nhận trên điện thoại |

Khi nào không cần OAuth2: ứng dụng web đơn lẻ với trang quản trị cùng tên miền, không có bên thứ ba, không có ứng dụng mobile: đăng nhập bằng session đơn giản hơn. OAuth2 đáng chi phí khi có nhiều client, có bên thứ ba, hoặc muốn tách việc đăng nhập ra một dịch vụ riêng.

## 7. Góc phỏng vấn

:::interview "OAuth2 Authorization Code + PKCE hoạt động thế nào và vì sao thay thế Implicit flow?"
Client sinh `code_verifier` ngẫu nhiên và gửi `code_challenge = BASE64URL(SHA256(verifier))` cùng `state` khi chuyển hướng tới `/authorize`; người dùng đăng nhập và đồng ý tại authorization server; server trả mã ngắn hạn, dùng một lần về redirect URI đã đăng ký chính xác; client kiểm tra `state`, rồi gửi mã kèm `code_verifier` tới `/token` qua kênh trực tiếp; server kiểm tra hash khớp, mã chưa dùng, redirect URI khớp, rồi phát token. Mã đi qua trình duyệt có thể lộ nhưng vô dụng nếu không có verifier. Implicit trả token thẳng trong URL, lộ qua lịch sử và `Referer`, không có refresh token an toàn, nên bị loại bỏ. Điểm cộng: RFC 9700 yêu cầu PKCE cho mọi client, BFF cho SPA, App Links cho mobile.
:::

:::interview "Các grant type của OAuth2: khi nào dùng client credentials, device code? Vì sao bỏ password grant?"
Authorization code + PKCE cho ứng dụng có người dùng; client credentials cho máy với máy, client tự xác thực và nhận token mang danh tính của chính nó, không có người dùng; device authorization cho thiết bị không bàn phím, người dùng xác nhận trên điện thoại; refresh token để làm mới. Password grant bị bỏ vì client thấy mật khẩu (trái mục đích của OAuth2), không hỗ trợ MFA hay đăng nhập liên kết, và tập cho người dùng gõ mật khẩu vào ứng dụng bất kỳ.
:::

## Key takeaways

- OAuth2 là uỷ quyền: client nhận token có phạm vi giới hạn mà không thấy mật khẩu; xác thực người dùng cần OpenID Connect.
- Authorization code tách hai bước: chỉ mã ngắn hạn, dùng một lần đi qua trình duyệt; token đi qua kênh trực tiếp.
- PKCE ràng buộc mã với client đã xin; bắt buộc cho mọi client theo khuyến nghị hiện hành.
- `state` chống CSRF ở callback; redirect URI so khớp chính xác, không ký tự đại diện.
- Implicit và password grant đã bị loại bỏ; dùng client credentials cho máy với máy.
- SPA nên dùng BFF giữ token ở server; mobile dùng trình duyệt hệ thống, App Links và PKCE.
