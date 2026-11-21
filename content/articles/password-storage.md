---
id: art-password-storage
slug: password-storage
title: "Lưu mật khẩu an toàn: salt, pepper, bcrypt, Argon2 và bảo vệ đăng nhập"
summary: "Hash, mã hoá và encoding khác nhau ra sao; vì sao cần salt và hàm băm chậm (bcrypt, scrypt, Argon2, PBKDF2); DelegatingPasswordEncoder, nâng cấp hash, chống brute force và credential stuffing."
topic: security
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [password, hashing, bcrypt, argon2, salt, pepper, credential-stuffing, spring-security]
updatedAt: 2026-11-13
relatedQuestions: [q-security-01, q-security-09, q-security-14]
relatedArticles: [security-fundamentals, session-authentication, cryptography-secrets]
---

Hầu như hệ thống nào cũng lưu mật khẩu, và hầu như vụ lộ database nào cũng kéo theo câu hỏi: kẻ tấn công lấy được bảng `users` thì khôi phục được bao nhiêu mật khẩu? Với cách lưu đúng, câu trả lời là "rất ít, và rất tốn kém". Với cách lưu sai (văn bản thô, MD5, SHA-256 không salt), câu trả lời là "gần hết, trong vài giờ". Bài này giải thích vì sao, cách Spring Security làm đúng, và cách bảo vệ chính endpoint đăng nhập.

## 1. Tổng quan: vì sao lưu mật khẩu là bài toán riêng

Mục này trả lời: lưu mật khẩu khác lưu dữ liệu thường ở đâu, kẻ tấn công làm gì với một bảng mật khẩu bị lộ, và mục tiêu thực tế là gì.

### 1.1 Vấn đề cần giải quyết

Hệ thống cũ của **ShopNow** (trước khi chuyển sang Spring Boot) lưu mật khẩu bằng `SHA-256(password)`. Một bản sao lưu database bị lộ qua một bucket lưu trữ cấu hình sai. Trong 24 giờ:

- Hơn 60% mật khẩu bị khôi phục bằng máy có GPU thử hàng tỉ chuỗi mỗi giây.
- Hàng nghìn khách dùng cùng mật khẩu `123456789`; tất cả có cùng một giá trị hash, nên chỉ cần bẻ một lần.
- Vài ngày sau, kẻ tấn công dùng cặp email và mật khẩu đã khôi phục để đăng nhập vào các sàn khác (khách dùng lại mật khẩu), và ngược lại dùng danh sách mật khẩu lộ từ nơi khác để đăng nhập vào ShopNow.

### 1.2 Lưu mật khẩu đúng nghĩa là gì

Server không cần **biết** mật khẩu; server chỉ cần **kiểm tra** được mật khẩu người dùng nhập có đúng không. Vì vậy lưu **giá trị băm một chiều** của mật khẩu, kèm **salt** riêng cho từng người, bằng một hàm băm **cố ý chậm**. Khi đăng nhập, băm lại mật khẩu vừa nhập với cùng salt và tham số, rồi so sánh.

Hình dung việc cất chìa khoá dự phòng. Cách tệ là để chìa trong hộp thư (văn bản thô). Cách khá hơn một chút là để trong hộp khoá số 3 chữ số (hash nhanh): ai cũng thử hết 1.000 tổ hợp trong vài phút. Cách đúng là hộp khoá mà mỗi lần thử phải chờ một giây (hàm băm chậm), mỗi nhà một kiểu hộp khác nhau (salt), nên kẻ trộm không thể thử trước ở nhà mình rồi mang đi mở hàng loạt.

### 1.3 Dùng để làm gì

- **Giảm thiệt hại khi database bị lộ**: kẻ tấn công không đọc thẳng được mật khẩu, và bẻ từng cái rất tốn.
- **Bảo vệ khách ở nơi khác**: người dùng hay dùng lại mật khẩu; lộ mật khẩu ở ShopNow là lộ ở ngân hàng của họ.
- **Bảo vệ đăng nhập trực tuyến**: rate limit, kiểm tra mật khẩu đã lộ, MFA chặn kẻ đoán mật khẩu qua API.

### 1.4 Khi nào không cần tự lưu mật khẩu

Nếu đăng nhập hoàn toàn qua nhà cung cấp danh tính (Google, Keycloak, Auth0, Cognito) bằng OpenID Connect, ứng dụng **không lưu mật khẩu nào**; trách nhiệm chuyển sang nhà cung cấp (bài [OpenID Connect và SSO](oidc-sso)). Với khách hàng phổ thông, nhiều hệ thống vẫn tự quản lý tài khoản; khi đó phải làm đúng mọi điều trong bài này.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Nền tảng bảo mật cho backend](security-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: hash, mã hoá, encoding; vì sao hash nhanh không đủ và salt giải quyết gì; bcrypt, scrypt, Argon2, PBKDF2; pepper; quy trình kiểm tra mật khẩu; `DelegatingPasswordEncoder` và nâng cấp hash; brute force và credential stuffing.
- **Mục 4**: cấu hình `PasswordEncoder`, đăng ký với chính sách mật khẩu và kiểm tra mật khẩu đã lộ, nâng cấp hash khi đăng nhập, chống đoán mật khẩu, chọn tham số.
- **Mục 5–6**: các bẫy; so sánh thuật toán.
- **Mục 7**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Hash (băm)** | Hàm một chiều, đầu vào bất kỳ ra chuỗi cố định, không đảo ngược được | SHA-256, bcrypt |
| **Encryption (mã hoá)** | Biến đổi hai chiều, có khoá thì giải mã được | AES-GCM |
| **Encoding** | Đổi cách biểu diễn, không có bí mật | Base64, URL encoding |
| **Salt** | Chuỗi ngẫu nhiên riêng mỗi mật khẩu, lưu cùng hash | 16 byte ngẫu nhiên |
| **Pepper** | Khoá bí mật chung, lưu **ngoài** database | Khoá trong KMS |
| **Work factor** | Tham số làm hàm băm chậm có chủ đích | bcrypt cost 12 |
| **Rainbow table** | Bảng tính sẵn hash của nhiều mật khẩu | Bảng hash MD5 của 10 tỉ chuỗi |
| **Credential stuffing** | Thử hàng loạt cặp email/mật khẩu lộ từ nơi khác | Danh sách từ vụ lộ của sàn khác |
| **MFA** | Xác thực thêm yếu tố thứ hai | Mã TOTP, passkey |

**Mô hình tư duy:** mục tiêu không phải làm việc bẻ mật khẩu **không thể**, mà làm nó **đắt** tới mức không đáng: mỗi lần thử tốn nhiều thời gian và bộ nhớ, và không thể dùng chung công sức cho nhiều tài khoản.

## 3. Cơ chế hoạt động

Mục này đi từ sự khác nhau giữa băm và mã hoá, qua cách kẻ tấn công bẻ hash, tới các thuật toán và cách Spring Security kết nối chúng lại.

### 3.1 Hash, mã hoá, encoding

| | Encoding | Mã hoá | Hash |
|---|---|---|---|
| Đảo ngược | Ai cũng làm được | Chỉ người có khoá | Không thể (chỉ đoán rồi so) |
| Có bí mật | Không | Có khoá | Không (salt không bí mật) |
| Mục đích | Truyền dữ liệu đúng định dạng | Giữ bí mật, cần đọc lại | Kiểm tra, không cần đọc lại |
| Ví dụ | Base64 của ảnh | Số tài khoản ngân hàng | Mật khẩu |

Vì sao không **mã hoá** mật khẩu: mã hoá đảo ngược được, nên khoá giải mã trở thành "chìa khoá vạn năng" cho mọi mật khẩu. Khoá thường nằm cùng máy chủ ứng dụng; kẻ chiếm được máy chủ lấy luôn khoá. Server không bao giờ cần đọc lại mật khẩu, nên không có lý do giữ khả năng giải mã. Base64 thì càng không phải bảo vệ: nó chỉ là cách viết khác của cùng dữ liệu.

Hệ quả thực tế: chức năng "quên mật khẩu" phải gửi **liên kết đặt lại** có hạn, không bao giờ gửi lại mật khẩu cũ. Hệ thống gửi lại được mật khẩu cũ là dấu hiệu đang lưu sai.

### 3.2 Vì sao hash nhanh không đủ và salt giải quyết gì

Hash một chiều nhưng **đoán được**: kẻ tấn công lấy danh sách mật khẩu phổ biến, băm từng cái, so với bảng bị lộ. Hai yếu tố quyết định độ khó:

1. **Tốc độ băm**: MD5, SHA-1, SHA-256 được thiết kế để **nhanh**. Một GPU hiện đại tính hàng tỉ tới hàng chục tỉ SHA-256 mỗi giây. Mọi mật khẩu 8 ký tự chữ thường và số (`36^8 ≈ 2,8 × 10^12` tổ hợp) bị thử hết trong vài phút.
2. **Dùng chung công sức**: không có salt, cùng mật khẩu cho cùng hash. Kẻ tấn công tính trước bảng hash của hàng tỉ mật khẩu (rainbow table) một lần, dùng cho mọi database bị lộ; và một lần bẻ `123456789` mở cùng lúc hàng nghìn tài khoản.

**Salt** giải quyết yếu tố thứ hai:

1. Khi lưu, sinh 16 byte ngẫu nhiên bằng bộ sinh số ngẫu nhiên an toàn (`SecureRandom`).
2. Băm `salt + mật khẩu`, lưu cả salt và kết quả.
3. Hai người cùng mật khẩu có hai hash khác nhau; bảng tính sẵn vô dụng; kẻ tấn công phải bẻ **từng tài khoản riêng**.

Salt **không cần bí mật**; nó nằm ngay cạnh hash. Salt không làm mỗi lần đoán chậm hơn; đó là việc của hàm băm chậm (mục 3.3).

Hệ quả thực tế: không tự ghép `SHA-256(salt + password)`. Dù có salt, SHA-256 vẫn quá nhanh. Dùng thuật toán được thiết kế cho mật khẩu, đã tích hợp sẵn salt.

### 3.3 Hàm băm chậm: bcrypt, scrypt, Argon2, PBKDF2

Các hàm này cố ý tốn tài nguyên, có tham số điều chỉnh để theo kịp phần cứng ngày càng nhanh:

- **bcrypt** (1999): tham số `cost` là số mũ, số vòng lặp là `2^cost`; tăng `cost` thêm 1 thì chậm gấp đôi. Chuỗi lưu có dạng `$2a$10$` + 22 ký tự salt + 31 ký tự hash, tức tham số và salt nằm ngay trong chuỗi. Giới hạn: chỉ dùng **72 byte đầu** của mật khẩu.
- **scrypt** (2009): ngoài thời gian còn tốn **bộ nhớ** (memory-hard). GPU có hàng nghìn lõi nhưng bộ nhớ mỗi lõi ít, nên chạy song song hàng loạt kém hiệu quả.
- **Argon2** (thắng cuộc thi Password Hashing Competition năm 2015): ba tham số là bộ nhớ (`m`), số lượt (`t`), mức song song (`p`). Biến thể **Argon2id** được khuyến nghị cho mật khẩu. OWASP gợi ý cấu hình tối thiểu khoảng `m = 19 MiB, t = 2, p = 1`.
- **PBKDF2**: lặp HMAC nhiều lần, không tốn bộ nhớ; dùng khi cần thuật toán được chứng nhận FIPS. Cần số lượt rất lớn: OWASP gợi ý 600.000 lượt với HMAC-SHA-256.

Cách chúng làm việc bẻ mật khẩu đắt hơn: nếu một lần băm mất 100 ms trên một lõi CPU thay vì vài nano-giây, thì cùng phần cứng chỉ thử được khoảng 10 mật khẩu mỗi giây mỗi lõi thay vì hàng tỉ. Danh sách 1 triệu mật khẩu phổ biến, thử cho **mỗi** tài khoản, trở thành hàng giờ hoặc hàng ngày cho từng người.

Hệ quả thực tế: chọn **Argon2id** cho hệ thống mới, **bcrypt** là lựa chọn an toàn phổ biến nhất và có sẵn mà không cần thư viện thêm trong Spring Security, **PBKDF2** khi bị ràng buộc FIPS. Chọn tham số theo phép đo trên máy chủ thật (mục 4.5).

### 3.4 Pepper

**Pepper** là một khoá bí mật dùng chung cho mọi mật khẩu, **không lưu trong database**, mà trong hệ thống quản lý bí mật hoặc KMS. Hai cách dùng:

1. Tính `HMAC(pepper, mật khẩu)` trước khi đưa vào hàm băm chậm.
2. Băm như bình thường, rồi **mã hoá** chuỗi hash bằng khoá pepper trước khi lưu.

Lợi ích: nếu chỉ database bị lộ (bản sao lưu, SQL injection) mà máy chủ ứng dụng không bị chiếm, kẻ tấn công không có pepper nên không thử được mật khẩu nào. Cái giá: xoay pepper khó (cách 1 không xoay được nếu không có mật khẩu gốc; cách 2 xoay được bằng cách giải mã rồi mã hoá lại); mất pepper là mọi người dùng phải đặt lại mật khẩu.

Hệ quả thực tế: pepper là lớp bổ sung, không thay salt và hàm băm chậm. Chỉ đáng làm khi đã có hạ tầng quản lý khoá tốt; cách 2 dễ vận hành hơn.

### 3.5 Đăng ký và kiểm tra mật khẩu

Luồng đăng ký và đăng nhập với bcrypt:

```flow
title: Đăng ký và đăng nhập: băm với salt, kiểm tra bằng cách băm lại
actors: Khách, AuthService, PasswordEncoder, PostgreSQL
Khách -> AuthService: POST /register {email, password} qua HTTPS | Mật khẩu chỉ tồn tại dạng thô trong bộ nhớ của request này.
AuthService -> PasswordEncoder: encode(password)
PasswordEncoder -> PasswordEncoder: sinh salt 16 byte, chạy bcrypt với cost 12 | Mất khoảng vài trăm mili-giây: chậm có chủ đích.
PasswordEncoder --> AuthService: {bcrypt}$2a$12$<salt><hash> | Chuỗi chứa thuật toán, tham số và salt: không cần cột riêng.
AuthService -> PostgreSQL: INSERT users(email, password_hash)
Khách -> AuthService: POST /login {email, password} | Lần đăng nhập sau.
AuthService -> PostgreSQL: SELECT password_hash WHERE email = ?
AuthService -> PasswordEncoder: matches(password, storedHash) | Đọc tham số và salt từ chuỗi đã lưu, băm lại mật khẩu vừa nhập.
PasswordEncoder --> AuthService: true | So sánh hằng thời gian: thời gian không phụ thuộc vị trí ký tự sai đầu tiên.
AuthService --> Khách: 200, tạo phiên đăng nhập
```

Ba chi tiết của bước kiểm tra:

1. **Tham số đọc từ chuỗi đã lưu**, không từ cấu hình hiện tại: hash cũ cost 10 vẫn kiểm tra được sau khi cấu hình đổi sang cost 12.
2. **So sánh hằng thời gian**: so sánh dừng ngay ở byte khác đầu tiên làm lộ thông tin qua thời gian phản hồi. Các encoder của Spring Security so sánh bằng `MessageDigest.isEqual`, chạy hết độ dài.
3. **Email không tồn tại vẫn tốn thời gian băm**: nếu không, phản hồi nhanh bất thường tiết lộ email đó chưa đăng ký. `DaoAuthenticationProvider` của Spring Security băm một mật khẩu giả khi không tìm thấy người dùng để thời gian hai trường hợp như nhau.

Hệ quả thực tế: dùng `PasswordEncoder` và `DaoAuthenticationProvider` của Spring Security thay vì tự viết, vì các chi tiết về thời gian rất dễ sai.

### 3.6 DelegatingPasswordEncoder và nâng cấp hash

Thuật toán và tham số phải thay đổi theo thời gian: hôm nay bcrypt cost 10, năm sau cost 12, rồi chuyển sang Argon2. Nhưng không thể băm lại mật khẩu cũ vì không có mật khẩu gốc. Spring Security giải quyết bằng **`DelegatingPasswordEncoder`**:

1. Mỗi hash lưu kèm tiền tố định danh thuật toán: `{bcrypt}$2a$10$...`, `{argon2}$argon2id$v=19$m=16384,t=2,p=1$...`.
2. Khi **kiểm tra**, encoder đọc tiền tố và giao cho đúng thuật toán.
3. Khi **mã hoá mới**, dùng thuật toán mặc định hiện tại.
4. Hàm `upgradeEncoding(hash)` trả `true` nếu hash dùng thuật toán khác mặc định, hoặc cùng thuật toán nhưng tham số yếu hơn (bcrypt cost thấp hơn cấu hình).
5. Lúc người dùng đăng nhập **thành công**, ứng dụng đang có mật khẩu gốc trong tay: băm lại bằng thuật toán mới và lưu.

```flow
title: Nâng cấp hash từ bcrypt sang Argon2 khi người dùng đăng nhập
actors: Khách, DaoAuthenticationProvider, DelegatingPasswordEncoder, UserRepository
Khách -> DaoAuthenticationProvider: đăng nhập với email và mật khẩu
DaoAuthenticationProvider -> UserRepository: tải người dùng: {bcrypt}$2a$10$...
DaoAuthenticationProvider -> DelegatingPasswordEncoder: matches(raw, "{bcrypt}...") | Tiền tố {bcrypt}: giao cho BCryptPasswordEncoder.
DelegatingPasswordEncoder --> DaoAuthenticationProvider: true
DaoAuthenticationProvider -> DelegatingPasswordEncoder: upgradeEncoding("{bcrypt}...") | Mặc định hiện tại là argon2: cần nâng cấp.
DelegatingPasswordEncoder --> DaoAuthenticationProvider: true
DaoAuthenticationProvider -> DelegatingPasswordEncoder: encode(raw) | Mật khẩu gốc chỉ có trong lúc đăng nhập: đây là cơ hội duy nhất.
DaoAuthenticationProvider -> UserRepository: updatePassword(user, "{argon2}$argon2id$...") | Qua UserDetailsPasswordService.
DaoAuthenticationProvider --> Khách: đăng nhập thành công | Lần sau, hash đã là Argon2.
```

Người dùng lâu không đăng nhập vẫn giữ hash cũ. Nếu hash cũ quá yếu (MD5 từ hệ thống cũ), có thể **bọc** ngay mà không chờ: lưu `argon2(md5(password))` với một định danh riêng, khi đăng nhập thì tính md5 rồi kiểm tra bằng Argon2, và nâng cấp sang dạng chuẩn.

Hệ quả thực tế: luôn lưu kèm định danh thuật toán ngay từ đầu (định dạng `{id}` của Spring Security), để việc nâng cấp sau này không cần cột mới hay migration dữ liệu.

### 3.7 Brute force và credential stuffing

Hash tốt bảo vệ khi database bị lộ; còn endpoint đăng nhập đang chạy cần bảo vệ riêng trước ba kiểu tấn công:

1. **Brute force một tài khoản**: thử nhiều mật khẩu cho một email. Chặn bằng giới hạn số lần sai theo tài khoản.
2. **Password spraying**: thử một vài mật khẩu phổ biến (`123456`, `Password1`) cho **rất nhiều** tài khoản; mỗi tài khoản chỉ bị thử vài lần nên giới hạn theo tài khoản không bắt được. Chặn bằng giới hạn theo IP, theo dấu vết thiết bị, và cấm mật khẩu phổ biến khi đăng ký.
3. **Credential stuffing**: dùng cặp email/mật khẩu **đúng** bị lộ từ trang khác, phân tán qua hàng nghìn IP (botnet, proxy dân cư). Mỗi tài khoản thường chỉ bị thử một lần. Chặn bằng kiểm tra mật khẩu đã lộ khi đăng ký và đổi mật khẩu, phát hiện bất thường (thiết bị mới, quốc gia mới), CAPTCHA khi tỉ lệ đăng nhập sai tăng, và **MFA**.

Khoá cứng tài khoản sau N lần sai có tác dụng phụ: kẻ tấn công cố ý nhập sai để khoá tài khoản của người khác (từ chối dịch vụ). Cách thường dùng là **trì hoãn tăng dần** (lần sai thứ 5 phải chờ 30 giây, thứ 10 chờ 5 phút) hoặc yêu cầu CAPTCHA, thay vì khoá vĩnh viễn.

Kiểm tra mật khẩu đã lộ dùng dịch vụ như Have I Been Pwned theo kiểu **k-anonymity**: tính SHA-1 của mật khẩu, chỉ gửi **5 ký tự hex đầu**, nhận về danh sách các hậu tố có cùng tiền tố, rồi so sánh tại chỗ. Mật khẩu (và cả hash đầy đủ) không rời khỏi server.

Hệ quả thực tế: không có biện pháp đơn lẻ nào đủ; kết hợp giới hạn theo tài khoản và theo IP, kiểm tra mật khẩu đã lộ, thông báo lỗi chung, và MFA cho thao tác nhạy cảm.

## 4. Sử dụng trong thực tế

Phần này cấu hình lưu và kiểm tra mật khẩu cho ShopNow với Spring Security 6, rồi thêm các lớp bảo vệ endpoint đăng nhập.

### 4.1 Cấu hình PasswordEncoder

```java
@Configuration
public class PasswordConfig {

    @Bean
    PasswordEncoder passwordEncoder() {
        String defaultId = "argon2";
        Map<String, PasswordEncoder> encoders = new HashMap<>();
        encoders.put("argon2", Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());
        encoders.put("bcrypt", new BCryptPasswordEncoder(12));
        encoders.put("pbkdf2", Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8());
        return new DelegatingPasswordEncoder(defaultId, encoders);
    }
}
```

```xml
<!-- Argon2PasswordEncoder cần BouncyCastle -->
<dependency>
    <groupId>org.bouncycastle</groupId>
    <artifactId>bcprov-jdk18on</artifactId>
</dependency>
```

Các điểm quyết định:

1. **Mặc định `argon2`** cho mật khẩu mới; `bcrypt` và `pbkdf2` giữ lại để kiểm tra hash cũ.
2. **`defaultsForSpringSecurity_v5_8()`** của Argon2 dùng salt 16 byte, hash 32 byte, song song 1, bộ nhớ 16 MiB, 2 lượt. Nếu đo thấy máy chủ chịu được, tăng bộ nhớ bằng constructor đầy đủ `new Argon2PasswordEncoder(16, 32, 1, 19456, 2)` (bộ nhớ tính bằng KiB).
3. **Không có BouncyCastle mà chỉ cần bcrypt**: dùng `PasswordEncoderFactories.createDelegatingPasswordEncoder()`, mặc định là bcrypt cost 10 và đã chứa sẵn nhiều encoder để đọc hash cũ.
4. **Không đăng ký `NoOpPasswordEncoder`** ở production: nó lưu mật khẩu thô.

### 4.2 Đăng ký với chính sách mật khẩu và kiểm tra mật khẩu đã lộ

Chính sách theo hướng dẫn NIST SP 800-63B: độ dài tối thiểu 8 (ShopNow chọn 10), cho phép mật khẩu dài (tối thiểu hỗ trợ 64 ký tự), không ép quy tắc "phải có chữ hoa, số, ký tự đặc biệt", không ép đổi định kỳ, nhưng **từ chối mật khẩu đã lộ** hoặc quá phổ biến.

```java
@Configuration
public class CompromisedPasswordConfig {
    @Bean
    CompromisedPasswordChecker compromisedPasswordChecker() {
        return new HaveIBeenPwnedRestApiPasswordChecker();    // Spring Security 6.3+, gửi 5 ký tự đầu của SHA-1
    }
}

@Service
public class RegistrationService {
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final CompromisedPasswordChecker breached;

    @Transactional
    public void register(String email, String rawPassword) {
        if (rawPassword.length() < 10 || rawPassword.length() > 128) {
            throw new WeakPasswordException("Mật khẩu cần từ 10 đến 128 ký tự");
        }
        if (breached.check(rawPassword).isCompromised()) {
            throw new WeakPasswordException("Mật khẩu này đã xuất hiện trong các vụ lộ dữ liệu, hãy chọn mật khẩu khác");
        }
        users.save(new User(email.toLowerCase(Locale.ROOT), encoder.encode(rawPassword)));
    }
}
```

Các điểm quyết định:

1. **Giới hạn trên 128 ký tự**: không phải để hạn chế người dùng mà để chặn request gửi mật khẩu dài hàng megabyte làm tốn CPU của hàm băm.
2. **Dịch vụ kiểm tra lỗi mạng**: `HaveIBeenPwnedRestApiPasswordChecker` gọi API bên ngoài; quyết định khi API không trả lời (ShopNow cho qua và ghi log, không chặn đăng ký) và đặt timeout cho client HTTP.
3. **Email chuẩn hoá chữ thường** và có ràng buộc unique trong database; thông báo khi email đã tồn tại nên gửi qua email thay vì hiện trên màn hình, để không dò được ai đã đăng ký.

### 4.3 Nâng cấp hash khi đăng nhập

Chỉ cần cung cấp một bean `UserDetailsPasswordService`; Spring Boot gắn nó vào `DaoAuthenticationProvider`:

```java
@Service
public class ShopUserDetailsService implements UserDetailsService, UserDetailsPasswordService {
    private final UserRepository users;

    @Override
    public UserDetails loadUserByUsername(String email) {
        User u = users.findByEmail(email.toLowerCase(Locale.ROOT))
                .orElseThrow(() -> new UsernameNotFoundException("not found"));
        return org.springframework.security.core.userdetails.User
                .withUsername(u.getEmail()).password(u.getPasswordHash())
                .roles(u.getRole().name()).disabled(!u.isActive()).build();
    }

    @Override
    @Transactional
    public UserDetails updatePassword(UserDetails user, String newEncodedPassword) {
        users.updatePasswordHash(user.getUsername(), newEncodedPassword);
        return org.springframework.security.core.userdetails.User.withUserDetails(user)
                .password(newEncodedPassword).build();
    }
}
```

Kiểm chứng: tạo người dùng với hash `{bcrypt}` trong test, đăng nhập, kiểm tra cột `password_hash` đã bắt đầu bằng `{argon2}`. Theo dõi tỉ lệ hash cũ bằng một truy vấn định kỳ (`count(*) WHERE password_hash LIKE '{bcrypt}%'`) để biết khi nào có thể bỏ thuật toán cũ.

### 4.4 Chống đoán mật khẩu ở endpoint đăng nhập

ShopNow đếm số lần sai theo email và theo IP trong Redis, với thời gian chờ tăng dần:

```java
@Component
public class LoginThrottle {
    private final StringRedisTemplate redis;

    public Duration waitBeforeNextAttempt(String email, String ip) {
        long byAccount = count("login:fail:acct:" + email);
        long byIp = count("login:fail:ip:" + ip);
        if (byIp > 100) return Duration.ofMinutes(15);                       // một IP thử quá nhiều tài khoản
        if (byAccount >= 10) return Duration.ofMinutes(5);
        if (byAccount >= 5) return Duration.ofSeconds(30);
        return Duration.ZERO;
    }

    public void recordFailure(String email, String ip) {
        incrementWithTtl("login:fail:acct:" + email, Duration.ofMinutes(15));
        incrementWithTtl("login:fail:ip:" + ip, Duration.ofHours(1));
    }

    public void recordSuccess(String email) {
        redis.delete("login:fail:acct:" + email);
    }

    private long count(String key) {
        String v = redis.opsForValue().get(key);
        return v == null ? 0 : Long.parseLong(v);
    }

    private void incrementWithTtl(String key, Duration ttl) {
        Long n = redis.opsForValue().increment(key);
        if (n != null && n == 1) redis.expire(key, ttl);                      // rút gọn: xem ghi chú bên dưới
    }
}
```

Các điểm quyết định:

1. **Kiểm tra trước khi băm**: nếu đang phải chờ, trả 429 ngay, không tốn CPU cho hàm băm.
2. **Thông báo lỗi chung** "Email hoặc mật khẩu không đúng" cho cả hai trường hợp; thông báo chờ không nói rõ là do tài khoản hay do IP.
3. **`INCR` rồi `EXPIRE` là hai lệnh** (rút gọn): ứng dụng chết giữa hai lệnh để lại khoá không hết hạn. Bản production dùng script Lua hoặc `SET key 0 EX ttl NX` trước `INCR` (bài [Distributed rate limiter](distributed-rate-limiter)).
4. **IP lấy đúng cách**: sau load balancer, chỉ tin header `X-Forwarded-For` do proxy tin cậy ghi (cấu hình `server.forward-headers-strategy=native` hoặc `framework`).
5. **Gửi email thông báo** khi đăng nhập thành công từ thiết bị mới, để khách tự phát hiện bị chiếm tài khoản.

### 4.5 Chọn tham số bằng phép đo

Tham số đúng phụ thuộc phần cứng. ShopNow đo trên máy chủ thật trước khi chọn:

```java
public static void main(String[] args) {
    var encoders = Map.of(
        "bcrypt-10", new BCryptPasswordEncoder(10),
        "bcrypt-12", new BCryptPasswordEncoder(12),
        "argon2-16MiB", Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8(),
        "argon2-19MiB", new Argon2PasswordEncoder(16, 32, 1, 19456, 2));
    encoders.forEach((name, enc) -> {
        for (int i = 0; i < 5; i++) enc.encode("warm-up-password");          // làm nóng JIT
        long start = System.nanoTime();
        for (int i = 0; i < 20; i++) enc.encode("benchmark-password-" + i);
        System.out.printf("%s: %d ms/hash%n", name, (System.nanoTime() - start) / 20 / 1_000_000);
    });
}
```

Cách đọc kết quả:

1. **Mục tiêu thường gặp**: vài trăm mili-giây mỗi lần băm trên một lõi, đủ chậm cho kẻ tấn công mà người dùng không nhận ra khi đăng nhập.
2. **Tính tải đồng thời**: 50 đăng nhập mỗi giây, mỗi lần 300 ms CPU là 15 lõi chỉ để băm. Với Argon2 còn phải tính bộ nhớ: 50 lần băm đồng thời × 19 MiB là gần 1 GB. Nếu không đủ, giảm tham số một chút hoặc tách dịch vụ xác thực ra chạy riêng.
3. **Đo lại khi đổi loại máy chủ**, và tăng tham số theo thời gian; cơ chế nâng cấp hash ở mục 4.3 tự áp dụng tham số mới cho người dùng khi họ đăng nhập.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dùng hash nhanh hoặc tự chế

- **Triệu chứng:** cột mật khẩu chứa 32 hoặc 64 ký tự hex (MD5, SHA-256).
- **Nguyên nhân:** dùng hàm băm đa dụng, có hoặc không có salt.
- **Cách sửa:** chuyển sang bcrypt hoặc Argon2; bọc hash cũ ngay (mục 3.6), không chờ người dùng đăng nhập.

### 5.2 Salt chung hoặc không ngẫu nhiên

- **Triệu chứng:** hai người cùng mật khẩu có cùng hash.
- **Nguyên nhân:** salt là hằng số trong code, hoặc dùng email làm salt.
- **Cách sửa:** dùng encoder có sẵn, tự sinh salt bằng `SecureRandom` cho mỗi lần băm.

### 5.3 Giới hạn 72 byte của bcrypt

- **Triệu chứng:** hai mật khẩu dài khác nhau ở phần cuối đều đăng nhập được.
- **Nguyên nhân:** bcrypt chỉ dùng 72 byte đầu; ký tự tiếng Việt có dấu chiếm 2–3 byte UTF-8.
- **Cách sửa:** đặt giới hạn độ dài phù hợp hoặc dùng Argon2. Các bản Spring Security gần đây từ chối mã hoá mật khẩu dài hơn 72 byte bằng bcrypt; kiểm tra phiên bản đang dùng.

### 5.4 Khoá cứng tài khoản

- **Triệu chứng:** khách phàn nàn bị khoá dù không làm gì; kẻ tấn công khoá hàng loạt tài khoản.
- **Cách sửa:** trì hoãn tăng dần, CAPTCHA, thông báo qua email, thay vì khoá vĩnh viễn.

:::pitfall Mật khẩu lọt vào log
Log nguyên request body của `/login`, hoặc exception chứa đối tượng có trường `password`, là cách phổ biến nhất để mật khẩu thô nằm trong hệ thống log mà hàng chục người đọc được. Không log body của endpoint xác thực, và đặt `toString()` của DTO đăng nhập không in mật khẩu.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Thuật toán | Tốn bộ nhớ | Thư viện trong Spring Security | Ghi chú | Chọn khi |
|---|---|---|---|---|
| Argon2id | Có, điều chỉnh được | Cần BouncyCastle | Khuyến nghị hiện tại | Hệ thống mới |
| bcrypt | Ít (4 KB) | Có sẵn | Giới hạn 72 byte | Mặc định an toàn, phổ biến |
| scrypt | Có | Cần BouncyCastle | Tham số khó chọn hơn | Ít dùng mới |
| PBKDF2 | Không | Có sẵn | Cần rất nhiều lượt | Bắt buộc FIPS |
| SHA-256, MD5 | Không | — | Quá nhanh | Không bao giờ cho mật khẩu |

| Biện pháp đăng nhập | Chặn được | Tác dụng phụ |
|---|---|---|
| Giới hạn theo tài khoản | Brute force một tài khoản | Bị lợi dụng để khoá người khác |
| Giới hạn theo IP | Spraying từ ít IP | Người dùng chung IP (NAT) bị ảnh hưởng |
| Kiểm tra mật khẩu đã lộ | Một phần credential stuffing | Phụ thuộc dịch vụ ngoài |
| MFA | Phần lớn chiếm tài khoản | Thêm bước cho người dùng |

## 7. Góc phỏng vấn

:::interview "Lưu mật khẩu an toàn thế nào? bcrypt, scrypt, Argon2 và salt, pepper là gì?"
Lưu hash một chiều bằng hàm băm chậm có salt riêng mỗi người, không mã hoá. Salt (ngẫu nhiên, lưu cùng hash) làm vô hiệu bảng tính sẵn và buộc bẻ từng tài khoản; hàm chậm (bcrypt `2^cost` vòng, scrypt và Argon2id tốn bộ nhớ, PBKDF2 nhiều lượt) làm mỗi lần đoán tốn kém. Pepper là khoá bí mật ngoài database, lớp bổ sung khi chỉ database bị lộ. Trong Spring Security: `DelegatingPasswordEncoder` lưu `{id}` kèm hash, nâng cấp khi đăng nhập qua `UserDetailsPasswordService`. Điểm cộng: so sánh hằng thời gian, giới hạn 72 byte của bcrypt, chọn tham số bằng phép đo.
:::

:::interview "Hash, mã hoá và encoding khác nhau thế nào? Vì sao không mã hoá mật khẩu?"
Encoding đổi cách biểu diễn, ai cũng đảo được (Base64); mã hoá đảo được bằng khoá (AES); hash không đảo được, chỉ kiểm tra bằng cách băm lại. Server chỉ cần kiểm tra mật khẩu, không cần đọc lại, nên giữ khả năng giải mã chỉ tạo thêm một chìa khoá vạn năng có thể bị lộ cùng máy chủ. Dấu hiệu hệ thống lưu sai: chức năng quên mật khẩu gửi lại được mật khẩu cũ.
:::

:::interview "Brute force và credential stuffing là gì? Bảo vệ endpoint đăng nhập thế nào?"
Brute force thử nhiều mật khẩu cho một tài khoản; spraying thử vài mật khẩu phổ biến cho nhiều tài khoản; credential stuffing dùng cặp email và mật khẩu lộ từ nơi khác, phân tán qua nhiều IP. Kết hợp: giới hạn theo tài khoản và theo IP với thời gian chờ tăng dần (không khoá cứng), thông báo lỗi chung và thời gian phản hồi như nhau, kiểm tra mật khẩu đã lộ theo k-anonymity, CAPTCHA khi bất thường, MFA, thông báo đăng nhập từ thiết bị mới.
:::

## Key takeaways

- Lưu mật khẩu bằng hash một chiều, không mã hoá; server chỉ cần kiểm tra, không cần đọc lại.
- Salt ngẫu nhiên mỗi người chặn bảng tính sẵn; hàm băm chậm (Argon2id, bcrypt) làm mỗi lần đoán tốn kém.
- Dùng `DelegatingPasswordEncoder` với định danh `{id}` để nâng cấp thuật toán khi người dùng đăng nhập.
- Chọn tham số bằng phép đo trên máy chủ thật, tính cả CPU và bộ nhớ khi nhiều người đăng nhập cùng lúc.
- Bảo vệ endpoint đăng nhập bằng giới hạn theo tài khoản và IP, kiểm tra mật khẩu đã lộ, lỗi chung và MFA.
