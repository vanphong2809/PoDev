---
id: art-https-tls-basics
slug: https-tls-basics
title: "HTTPS và TLS cơ bản: bắt tay TLS 1.3, chứng chỉ, chuỗi CA và HSTS"
summary: "HTTPS bảo vệ được gì và không bảo vệ được gì; bắt tay TLS 1.3 từng bước; chứng chỉ X.509, chuỗi CA và cách client kiểm tra; HSTS; kết thúc TLS ở load balancer; cấu hình SSL bundle trong Spring Boot."
topic: security
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [https, tls, certificate, ca, hsts, ssl-bundle, spring-boot]
updatedAt: 2026-11-13
relatedQuestions: [q-security-12, q-security-13]
relatedArticles: [security-fundamentals, cryptography-secrets, service-to-service-security, kafka-security-basics]
---

Biểu tượng ổ khoá trên thanh địa chỉ là thứ quen thuộc tới mức ít ai hỏi nó thật sự bảo đảm điều gì. Với lập trình viên backend, câu hỏi đó quan trọng: HTTPS bảo vệ request trên đường truyền, nhưng không bảo vệ dữ liệu sau khi tới server, không biến một trang lừa đảo thành trang tin cậy, và chỉ hiệu quả khi chứng chỉ được kiểm tra đúng. Bài này đi qua TLS từ góc nhìn của người viết và vận hành service Java.

## 1. Tổng quan: HTTPS là gì và tại sao cần

Mục này trả lời: HTTPS thêm gì vào HTTP, nó chống lại ai, và giới hạn của nó ở đâu.

### 1.1 Vấn đề cần giải quyết

Ba sự cố liên quan tới TLS ở **ShopNow**:

- Một service nội bộ gọi proxy thanh toán bằng `http://` vì "đã nằm trong mạng riêng". Khi một máy trong cùng mạng bị chiếm, kẻ tấn công đọc được token thanh toán trong các request.
- Để "chạy tạm" với môi trường thử nghiệm của đối tác dùng chứng chỉ tự ký, một lập trình viên viết `TrustManager` chấp nhận mọi chứng chỉ. Đoạn code đó lên production; mọi lời gọi tới đối tác có thể bị chặn và đọc bởi kẻ đứng giữa.
- Chứng chỉ của `api.shopnow.vn` hết hạn lúc 2 giờ sáng Chủ nhật; ứng dụng mobile báo lỗi kết nối cho mọi khách tới khi có người gia hạn thủ công.

### 1.2 HTTPS và TLS là gì

**HTTPS** là HTTP chạy bên trong một kết nối **TLS** (Transport Layer Security, kế nhiệm SSL). TLS cung cấp ba bảo đảm cho dữ liệu đi giữa client và server:

- **Bí mật**: kẻ nghe trộm trên đường truyền chỉ thấy dữ liệu đã mã hoá.
- **Toàn vẹn**: dữ liệu bị sửa trên đường truyền sẽ bị phát hiện và kết nối bị huỷ.
- **Xác thực server**: client biết chắc mình đang nói chuyện với đúng `api.shopnow.vn`, nhờ **chứng chỉ** do một tổ chức đáng tin (CA) ký.

Hình dung gửi tài liệu qua bưu điện. HTTP là bưu thiếp: mọi người trên đường đều đọc và sửa được. HTTPS là phong bì niêm phong mà chỉ người nhận mở được, và trước khi đưa, bưu tá kiểm tra giấy tờ tuỳ thân của người nhận do cơ quan nhà nước cấp. Phong bì không nói gì về việc người nhận có đáng tin hay không, và không bảo vệ tài liệu sau khi đã được mở ra.

### 1.3 Dùng để làm gì

- **Bảo vệ thông tin đăng nhập và token** trên mạng công cộng (Wi-Fi quán cà phê, mạng di động).
- **Chống chèn nội dung**: nhà mạng hay router không chèn quảng cáo hay script vào trang.
- **Điều kiện của nhiều tính năng**: cookie `Secure`, HTTP/2 trên trình duyệt, Service Worker, nhiều API của trình duyệt chỉ chạy trên HTTPS.
- **Bảo vệ lưu lượng nội bộ**: giữa các service, tới database, tới Redis, theo nguyên tắc không tin mạng nội bộ.

### 1.4 HTTPS không bảo vệ được gì

- **Dữ liệu tại server**: SQL injection, IDOR, lộ database vẫn xảy ra bình thường trên HTTPS.
- **Lỗi ở client**: XSS, mã độc trên máy người dùng.
- **Siêu dữ liệu**: địa chỉ IP, thời điểm, kích thước request, và thường cả tên miền (nằm trong trường SNI của bắt tay, chưa mã hoá trừ khi dùng Encrypted Client Hello).
- **Danh tính tốt của trang**: trang lừa đảo `shopnow-khuyenmai.vn` cũng có chứng chỉ hợp lệ cho tên miền của nó; ổ khoá chỉ nói "bạn đang nói chuyện với đúng chủ của tên miền này".

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Nền tảng bảo mật](security-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: TLS cung cấp gì; bắt tay TLS 1.3; chứng chỉ, chuỗi CA và cách kiểm tra; HSTS và tấn công hạ cấp; cấp và gia hạn chứng chỉ; kết thúc TLS ở load balancer.
- **Mục 4**: bật HTTPS trong Spring Boot bằng SSL bundle, chạy sau load balancer, gọi đối tác dùng CA riêng mà không tắt kiểm tra, kiểm tra cấu hình bằng công cụ, theo dõi hạn chứng chỉ.
- **Mục 5–6**: các bẫy; so sánh.
- **Mục 7**: cách trả lời phỏng vấn.

Phần mật mã sâu hơn (AES-GCM, chữ ký số, quản lý khoá) ở bài [Mã hoá và quản lý bí mật](cryptography-secrets); TLS hai chiều giữa các service ở bài [Bảo mật service-to-service](service-to-service-security).

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **TLS** | Giao thức bảo vệ kênh truyền | TLS 1.2, TLS 1.3 |
| **Handshake** | Pha thoả thuận thuật toán, trao đổi khoá, xác thực | ClientHello, ServerHello |
| **Chứng chỉ X.509** | Tài liệu gắn khoá công khai với tên miền, do CA ký | Chứng chỉ của `api.shopnow.vn` |
| **CA** | Tổ chức cấp chứng chỉ được hệ điều hành và trình duyệt tin | Let's Encrypt, DigiCert |
| **Chuỗi chứng chỉ** | Leaf → intermediate → root | Server gửi leaf và intermediate |
| **Trust store** | Danh sách root CA mà client tin | `cacerts` của JDK |
| **SNI** | Tên miền client gửi trong ClientHello | `api.shopnow.vn` |
| **Forward secrecy** | Lộ khoá riêng của server sau này không giải mã được lưu lượng cũ | Trao đổi khoá ECDHE |
| **HSTS** | Header bắt trình duyệt chỉ dùng HTTPS cho tên miền | `Strict-Transport-Security` |
| **TLS termination** | Điểm giải mã TLS | Load balancer, CDN |

**Mô hình tư duy:** TLS tách làm hai phần. **Bắt tay** dùng mật mã bất đối xứng (chậm) để làm hai việc: xác minh server bằng chứng chỉ và thoả thuận một khoá chung. **Truyền dữ liệu** dùng khoá chung đó với mật mã đối xứng (nhanh). Mọi lỗ hổng thực tế thường nằm ở bước xác minh chứng chỉ, không phải ở thuật toán.

## 3. Cơ chế hoạt động

Mục này đi qua kết nối TLS từ lúc bắt đầu, cách client quyết định có tin chứng chỉ hay không, và các cơ chế bao quanh như HSTS và kết thúc TLS.

### 3.1 TLS cung cấp gì và bằng cách nào

TLS 1.3 (RFC 8446, năm 2018) chỉ giữ lại các lựa chọn an toàn:

1. **Trao đổi khoá** bằng Diffie–Hellman tạm thời trên đường cong elliptic (ECDHE, thường là X25519): mỗi kết nối sinh cặp khoá tạm mới, hai bên tính ra cùng một bí mật chung mà kẻ nghe trộm không tính được. Vì khoá tạm bị huỷ sau kết nối, **lộ khoá riêng của server sau này không giải mã được lưu lượng đã ghi lại** (forward secrecy). TLS 1.3 bỏ hẳn trao đổi khoá RSA tĩnh, vốn không có tính chất này.
2. **Xác thực server**: server ký dữ liệu bắt tay bằng khoá riêng ứng với chứng chỉ; client kiểm tra chữ ký bằng khoá công khai trong chứng chỉ.
3. **Mã hoá và toàn vẹn** bằng thuật toán AEAD: AES-128-GCM, AES-256-GCM hoặc ChaCha20-Poly1305; mỗi bản ghi có thẻ xác thực, bị sửa một bit là bị phát hiện.

TLS 1.2 vẫn được dùng rộng rãi và an toàn nếu cấu hình đúng (chỉ bộ mã ECDHE + AEAD). TLS 1.0 và 1.1 đã bị loại bỏ (RFC 8996) và bị trình duyệt chặn.

Hệ quả thực tế: không cần tự chọn thuật toán từng cái; bật TLS 1.3 và 1.2, để thư viện chọn bộ mã mặc định của JDK hiện đại. Việc của bạn là cấu hình chứng chỉ đúng và **không tắt kiểm tra**.

### 3.2 Bắt tay TLS 1.3

TLS 1.3 hoàn tất bắt tay trong **một vòng khứ hồi** (TLS 1.2 cần hai):

```flow
title: Bắt tay TLS 1.3 giữa ứng dụng và api.shopnow.vn
actors: Client, Server
Client -> Server: ClientHello: phiên bản, bộ mã hỗ trợ, key_share X25519, SNI api.shopnow.vn | Client đoán trước nhóm khoá và gửi luôn khoá công khai tạm thời để tiết kiệm một vòng.
Server -> Server: chọn bộ mã, sinh khoá tạm, tính bí mật chung | Từ đây mọi thông điệp bắt tay còn lại đều được mã hoá.
Server --> Client: ServerHello: key_share của server
Server --> Client: EncryptedExtensions, Certificate: leaf + intermediate | Chuỗi chứng chỉ được gửi đã mã hoá: kẻ nghe trộm không thấy (khác TLS 1.2).
Server --> Client: CertificateVerify: chữ ký trên toàn bộ bắt tay, Finished | Chứng minh server giữ khoá riêng của chứng chỉ.
Client -> Client: kiểm tra chuỗi chứng chỉ, tên miền, hạn, chữ ký CertificateVerify | Sai bất kỳ điều gì: huỷ kết nối, báo lỗi (mục 3.3).
Client -> Server: Finished
Client -> Server: GET /api/products, đã mã hoá bằng khoá phiên | Dữ liệu ứng dụng bắt đầu sau đúng một vòng khứ hồi.
```

Thêm hai cơ chế đáng biết:

- **Session resumption**: lần kết nối sau, client gửi vé (*ticket*) server cấp từ trước, bỏ qua việc kiểm tra chứng chỉ, tiết kiệm CPU.
- **0-RTT**: client gửi dữ liệu ngay trong thông điệp đầu tiên khi tiếp tục phiên. Nhanh hơn, nhưng dữ liệu 0-RTT **có thể bị phát lại** (replay) bởi kẻ ghi lại gói tin. Chỉ dùng cho request an toàn khi lặp lại (`GET` không có tác dụng phụ); nhiều máy chủ tắt mặc định.

Hệ quả thực tế: chi phí bắt tay đáng kể (vòng khứ hồi và phép tính bất đối xứng), nên **giữ kết nối lâu dài** (keep-alive, connection pool cho client HTTP) thay vì mở kết nối mới cho mỗi request.

### 3.3 Chứng chỉ, chuỗi CA và cách client kiểm tra

Một chứng chỉ X.509 chứa: tên chủ thể và danh sách **Subject Alternative Name** (SAN, các tên miền được phép), khoá công khai, tên CA cấp, thời hạn hiệu lực, mục đích sử dụng, và **chữ ký của CA** trên toàn bộ nội dung đó.

CA gốc (root) hiếm khi ký trực tiếp chứng chỉ cho tên miền; khoá riêng của root được cất offline. Root ký cho một **intermediate CA**, intermediate ký cho chứng chỉ của bạn (leaf). Server gửi leaf và intermediate; root nằm sẵn trong **trust store** của client (`cacerts` của JDK, kho của hệ điều hành, của trình duyệt).

Client kiểm tra theo thứ tự:

1. **Dựng chuỗi** từ leaf lên một root có trong trust store; kiểm tra chữ ký của từng mắt xích.
2. **Thời hạn**: thời điểm hiện tại nằm trong khoảng hiệu lực của mọi chứng chỉ trong chuỗi.
3. **Tên miền**: tên client đang kết nối (`api.shopnow.vn`) khớp một SAN của leaf; ký tự đại diện `*.shopnow.vn` chỉ khớp một cấp tên miền con.
4. **Mục đích**: chứng chỉ được phép dùng cho xác thực máy chủ; chứng chỉ intermediate được phép ký chứng chỉ khác.
5. **Thu hồi** (tuỳ client): kiểm tra chứng chỉ chưa bị CA thu hồi qua CRL hoặc OCSP; server có thể đính kèm phản hồi OCSP (*OCSP stapling*). Trên thực tế nhiều client kiểm tra thu hồi rất hạn chế, nên chứng chỉ ngắn hạn đang trở thành cách giảm rủi ro chính.

Sơ đồ dưới đây cho thấy vì sao bước kiểm tra này là toàn bộ giá trị của TLS:

```flow
title: Kẻ đứng giữa dùng chứng chỉ giả bị client từ chối
actors: Ứng dụng ShopNow, Kẻ đứng giữa, api.shopnow.vn
Ứng dụng ShopNow -> Kẻ đứng giữa: ClientHello cho api.shopnow.vn | Kẻ tấn công kiểm soát Wi-Fi hoặc DNS, chặn kết nối.
Kẻ đứng giữa -> api.shopnow.vn: mở kết nối riêng tới server thật | Nếu được, kẻ tấn công sẽ chuyển tiếp và đọc mọi thứ ở giữa.
Kẻ đứng giữa --> Ứng dụng ShopNow: chứng chỉ tự ký cho api.shopnow.vn | Kẻ tấn công không có khoá riêng của chứng chỉ thật nên phải tự tạo chứng chỉ.
Ứng dụng ShopNow -> Ứng dụng ShopNow: dựng chuỗi: không tới được root nào trong trust store | Hoặc: chứng chỉ thật của tên miền khác, không khớp SAN.
Ứng dụng ShopNow -x Kẻ đứng giữa: huỷ kết nối: SSLHandshakeException PKIX path building failed | Không có request nào được gửi đi: token an toàn.
note: Nếu code dùng TrustManager chấp nhận mọi chứng chỉ, bước kiểm tra bị bỏ qua và kẻ đứng giữa đọc được toàn bộ lưu lượng
```

Hệ quả thực tế: lỗi `PKIX path building failed` ở client Java gần như luôn có nghĩa server gửi thiếu intermediate, hoặc server dùng CA riêng chưa có trong trust store. Cách sửa là **thêm đúng CA vào trust store của ứng dụng** (mục 4.3), không bao giờ là tắt kiểm tra.

### 3.4 HSTS và tấn công hạ cấp

Người dùng thường gõ `shopnow.vn`, trình duyệt thử `http://` trước rồi được chuyển hướng sang `https://`. Request HTTP đầu tiên đó không được bảo vệ: kẻ đứng giữa có thể chặn và giữ người dùng ở HTTP, tự mình nói HTTPS với server thật (*SSL stripping*).

**HSTS** (HTTP Strict Transport Security) chặn điều này:

1. Server trả header qua HTTPS: `Strict-Transport-Security: max-age=31536000; includeSubDomains`.
2. Trình duyệt ghi nhớ trong `max-age` giây: mọi request tới tên miền này (và tên miền con nếu có `includeSubDomains`) tự động đổi sang HTTPS **trước khi gửi**, và lỗi chứng chỉ không cho người dùng bấm "vẫn tiếp tục".
3. Lần truy cập **đầu tiên** vẫn chưa được bảo vệ; để chặn cả lần đó, đăng ký tên miền vào **danh sách preload** được tích hợp sẵn trong trình duyệt (thêm chỉ thị `preload`).

Hệ quả thực tế: HSTS chỉ có tác dụng với trình duyệt; ứng dụng mobile và client Java không đọc header này, nên chúng phải được cấu hình chỉ dùng `https://`. Preload rất khó gỡ (mất nhiều tháng): chỉ đăng ký khi chắc chắn **mọi** tên miền con đều chạy HTTPS.

### 3.5 Cấp và gia hạn chứng chỉ

CA chỉ cấp chứng chỉ sau khi bạn chứng minh quyền kiểm soát tên miền:

- **DV** (Domain Validation): chứng minh bằng file trên web server (HTTP-01) hoặc bản ghi DNS (DNS-01). Let's Encrypt cấp DV miễn phí, tự động qua giao thức **ACME**, hạn 90 ngày.
- **OV / EV**: CA kiểm tra thêm tổ chức; trình duyệt hiện đại hiển thị gần như giống DV.

Thời hạn chứng chỉ công khai ngày càng ngắn: tối đa 398 ngày hiện nay, và các CA cùng trình duyệt đã thống nhất lộ trình giảm dần về 47 ngày vào năm 2029. Gia hạn thủ công vì thế không còn khả thi.

Hệ quả thực tế: tự động hoá việc cấp và gia hạn (cert-manager trên Kubernetes, chứng chỉ quản lý của load balancer cloud, certbot), và **giám sát hạn chứng chỉ** như một metric, cảnh báo trước 2–3 tuần. Sự cố thứ ba ở mục 1.1 là sự cố vận hành, không phải mật mã.

### 3.6 Kết thúc TLS ở load balancer

Trong kiến trúc thường gặp, TLS từ internet kết thúc ở CDN hoặc load balancer; load balancer chuyển tiếp tới service:

1. **Kết thúc rồi gửi HTTP thường** vào trong: đơn giản, nhưng lưu lượng nội bộ không được bảo vệ (sự cố đầu tiên ở mục 1.1).
2. **Kết thúc rồi mã hoá lại** (*re-encryption*): load balancer mở kết nối TLS mới tới service bằng chứng chỉ nội bộ.
3. **Chuyển tiếp nguyên kết nối TLS** (*passthrough*, load balancer tầng 4): service tự giữ chứng chỉ công khai; load balancer không đọc được HTTP nên không định tuyến theo đường dẫn được.

Khi TLS kết thúc ở load balancer, service nhận request HTTP nhưng cần biết request gốc là HTTPS (để tạo đường dẫn chuyển hướng đúng, đặt cookie `Secure`, gửi HSTS). Load balancer thêm header `X-Forwarded-Proto: https` (và `X-Forwarded-For`, `X-Forwarded-Host`); service chỉ được tin các header này khi chúng đến từ proxy tin cậy.

Hệ quả thực tế: với lưu lượng nội bộ mang dữ liệu nhạy cảm (token, thanh toán), chọn mã hoá lại hoặc mTLS giữa các service (bài [Bảo mật service-to-service](service-to-service-security)).

## 4. Sử dụng trong thực tế

Phần này cấu hình TLS cho các service Spring Boot 3 của ShopNow: phía server, phía client gọi đối tác, cách kiểm tra và giám sát.

### 4.1 Bật HTTPS trong Spring Boot bằng SSL bundle

Service thanh toán nội bộ nhận kết nối TLS trực tiếp (re-encryption từ load balancer). Từ Spring Boot 3.1, cấu hình TLS gom vào **SSL bundle**, đọc trực tiếp file PEM:

```yaml
spring:
  ssl:
    bundle:
      pem:
        server:
          reload-on-update: true                         # Boot 3.2+: tự nạp lại khi file chứng chỉ đổi
          keystore:
            certificate: file:/etc/tls/tls.crt           # leaf + intermediate
            private-key: file:/etc/tls/tls.key
server:
  port: 8443
  ssl:
    bundle: server
    enabled-protocols: TLSv1.3,TLSv1.2
```

Các điểm quyết định:

1. **File PEM** thay vì keystore JKS/PKCS12: cert-manager và hầu hết công cụ xuất PEM; không cần chuyển đổi hay mật khẩu keystore.
2. **`tls.crt` chứa cả intermediate**: thiếu intermediate thì trình duyệt có thể tự tải bù, nhưng client Java và nhiều thư viện khác sẽ báo `PKIX path building failed`.
3. **`reload-on-update: true`** kết hợp với cert-manager ghi đè file khi gia hạn: chứng chỉ mới có hiệu lực mà không cần khởi động lại.
4. **Chỉ TLS 1.3 và 1.2**; JDK 17+ đã tắt TLS 1.0, 1.1 theo mặc định, khai báo rõ để không phụ thuộc phiên bản.

### 4.2 Chạy sau load balancer: forwarded headers và HSTS

Các service công khai chạy sau load balancer kết thúc TLS:

```yaml
server:
  forward-headers-strategy: native      # Tomcat RemoteIpValve đọc X-Forwarded-* từ proxy tin cậy
  tomcat:
    remoteip:
      internal-proxies: 10\.0\.\d{1,3}\.\d{1,3}    # chỉ tin header từ dải IP của load balancer
```

```java
@Bean
SecurityFilterChain web(HttpSecurity http) throws Exception {
    http
        .requiresChannel(c -> c.anyRequest().requiresSecure())          // chuyển hướng HTTP sang HTTPS
        .headers(h -> h.httpStrictTransportSecurity(hsts -> hsts
                .includeSubDomains(true)
                .maxAgeInSeconds(31_536_000)))
        .authorizeHttpRequests(a -> a.anyRequest().authenticated());
    return http.build();
}
```

Các điểm quyết định:

1. **`forward-headers-strategy: native`** làm `request.isSecure()` trả `true` khi `X-Forwarded-Proto: https`; nhờ đó Spring Security gửi HSTS, tạo URL chuyển hướng đúng, và cookie `Secure` được đặt.
2. **`internal-proxies`** giới hạn nguồn tin cậy; nếu không, client gửi thẳng header giả `X-Forwarded-For` để đổi IP mà rate limiter nhìn thấy.
3. **HSTS của Spring Security bật mặc định** cho request HTTPS với `max-age` một năm và `includeSubDomains`; khai báo rõ để review được. Spring Security không gửi HSTS cho request HTTP, đúng theo chuẩn.
4. **Chuyển hướng HTTP sang HTTPS** thường làm ở load balancer; `requiresSecure()` là lớp dự phòng ở ứng dụng.

### 4.3 Gọi đối tác dùng CA riêng mà không tắt kiểm tra

Đối tác vận chuyển dùng chứng chỉ do CA nội bộ của họ cấp. Cách sai là `TrustManager` chấp nhận mọi chứng chỉ; cách đúng là tin **đúng CA đó**, chỉ cho client gọi đối tác:

```yaml
spring:
  ssl:
    bundle:
      pem:
        shipping-partner:
          truststore:
            certificate: classpath:certs/partner-root-ca.pem
```

```java
@Configuration
public class ShippingClientConfig {
    @Bean
    RestClient shippingClient(RestClient.Builder builder, RestClientSsl ssl) {
        return builder
                .baseUrl("https://api.partner-shipping.vn")
                .apply(ssl.fromBundle("shipping-partner"))      // trust store chỉ chứa CA của đối tác
                .build();
    }
}
```

Các điểm quyết định:

1. **Trust store riêng cho client này**: các client khác vẫn dùng `cacerts` mặc định; CA của đối tác không được tin cho mọi kết nối.
2. **Kiểm tra tên miền vẫn bật**: chứng chỉ của đối tác phải có SAN `api.partner-shipping.vn`; không tắt kiểm tra hostname.
3. **`RestClientSsl`** có từ Spring Boot 3.2; `WebClientSsl` tương ứng cho WebClient.
4. **Lấy CA từ kênh tin cậy** (email có chữ ký, cổng thông tin của đối tác), kiểm tra fingerprint với đối tác qua điện thoại; tải CA từ chính server đang cần kiểm tra là vòng luẩn quẩn.

### 4.4 Kiểm tra cấu hình bằng công cụ

```bash
# xem chuỗi chứng chỉ server gửi, phiên bản TLS và bộ mã đã chọn
openssl s_client -connect api.shopnow.vn:443 -servername api.shopnow.vn -showcerts </dev/null

# xem hạn và SAN của chứng chỉ leaf
openssl s_client -connect api.shopnow.vn:443 -servername api.shopnow.vn </dev/null 2>/dev/null \
  | openssl x509 -noout -subject -ext subjectAltName -dates

# kiểm tra header HSTS và chuyển hướng
curl -sI http://shopnow.vn | grep -i location
curl -sI https://shopnow.vn | grep -i strict-transport-security
```

Cách đọc kết quả:

1. **`Certificate chain`** phải có ít nhất hai chứng chỉ (leaf và intermediate); dòng `Verify return code: 0 (ok)` nghĩa là OpenSSL dựng được chuỗi tới root.
2. **`Protocol: TLSv1.3`** và bộ mã AEAD.
3. **`notAfter`** cho biết ngày hết hạn; so với lịch gia hạn tự động.
4. Với client Java, thêm `-Djavax.net.debug=ssl:handshake` khi gỡ lỗi để xem chứng chỉ nhận được và lý do từ chối (chỉ bật tạm, log rất nhiều).

Công cụ quét như `testssl.sh` hoặc dịch vụ SSL Labs kiểm tra toàn diện hơn (phiên bản, bộ mã, chuỗi, HSTS) và nên chạy định kỳ cho tên miền công khai.

### 4.5 Giám sát hạn chứng chỉ

ShopNow đo hạn chứng chỉ từ bên ngoài và từ bên trong:

1. **Từ bên ngoài**: Prometheus `blackbox_exporter` với module HTTP thăm dò `https://api.shopnow.vn`, xuất metric `probe_ssl_earliest_cert_expiry` (thời điểm hết hạn sớm nhất trong chuỗi). Cảnh báo khi còn dưới 21 ngày:

```yaml
- alert: TlsCertificateExpiringSoon
  expr: probe_ssl_earliest_cert_expiry - time() < 21 * 24 * 3600
  labels: { severity: ticket }
  annotations:
    summary: "Chứng chỉ của {{ $labels.instance }} hết hạn trong dưới 21 ngày"
```

2. **Từ bên trong**: từ Spring Boot 3.4, thông tin các SSL bundle (chủ thể, ngày hết hạn) có trong `/actuator/info` khi bật `management.info.ssl.enabled`, và health indicator `ssl` báo trạng thái khi chứng chỉ sắp hết hạn (ngưỡng `management.health.ssl.certificate-validity-warning-threshold`).
3. **Cảnh báo gửi tới đội sở hữu tên miền**, kèm runbook: kiểm tra job gia hạn tự động trước, gia hạn tay chỉ là phương án cuối.

### 4.6 TLS tới PostgreSQL và Redis

Kết nối từ service tới database và Redis mang dữ liệu khách hàng và mật khẩu kết nối; ShopNow bật TLS có kiểm tra server cho cả hai:

```yaml
spring:
  datasource:
    url: jdbc:postgresql://orders-db.internal:5432/orders?sslmode=verify-full&sslrootcert=/etc/tls/db-ca.pem
  ssl:
    bundle:
      pem:
        redis:
          truststore:
            certificate: file:/etc/tls/redis-ca.pem
  data:
    redis:
      host: redis-session.internal
      ssl:
        enabled: true
        bundle: redis
```

Các điểm quyết định:

1. **`sslmode=verify-full`** kiểm tra cả chuỗi chứng chỉ lẫn tên máy `orders-db.internal` khớp chứng chỉ; `require` chỉ mã hoá mà không kiểm tra ai ở đầu kia.
2. **CA của database và Redis** là CA nội bộ (hoặc CA của dịch vụ cloud như RDS, ElastiCache); trust store riêng cho từng kết nối như mục 4.3.
3. **Chi phí**: bắt tay chỉ xảy ra khi connection pool mở kết nối mới; với pool giữ kết nối lâu, chi phí TLS trên mỗi truy vấn gần như không đáng kể.

Kiểm chứng phía PostgreSQL: truy vấn `SELECT ssl, version FROM pg_stat_ssl JOIN pg_stat_activity USING (pid) WHERE usename = 'order_app';` phải trả `ssl = true` với mọi kết nối của ứng dụng. Phía server có thể ép buộc bằng cấu hình `hostssl` trong `pg_hba.conf`, từ chối kết nối không mã hoá ngay cả khi client cấu hình sai.

## 5. Bẫy thường gặp và sự cố

### 5.1 Tắt kiểm tra chứng chỉ

- **Triệu chứng:** code có `TrustManager` với `checkServerTrusted` rỗng, `HostnameVerifier` luôn trả `true`, hoặc `curl -k` trong script.
- **Nguyên nhân:** gỡ lỗi `PKIX path building failed` bằng cách bỏ qua.
- **Cách phát hiện:** quét code tìm `X509TrustManager`, `NoopHostnameVerifier`, `-k`; quy tắc trong công cụ phân tích tĩnh.
- **Cách sửa:** trust store riêng chứa đúng CA (mục 4.3).

### 5.2 Thiếu intermediate trong chuỗi

- **Triệu chứng:** trình duyệt chạy bình thường nhưng client Java, `curl`, ứng dụng Android báo lỗi chứng chỉ.
- **Nguyên nhân:** server chỉ gửi leaf; trình duyệt tự tải intermediate, client khác thì không.
- **Cách sửa:** file chứng chỉ chứa leaf rồi tới intermediate; kiểm tra bằng `openssl s_client -showcerts`.

### 5.3 Chứng chỉ hết hạn

- **Triệu chứng:** toàn bộ client mất kết nối cùng lúc.
- **Cách sửa:** tự động gia hạn, giám sát hạn từ bên ngoài, diễn tập quy trình gia hạn.

### 5.4 HTTP trong mạng nội bộ

- **Triệu chứng:** token, mật khẩu database đi dạng thô giữa các máy.
- **Cách sửa:** TLS cho kết nối tới database (`sslmode=verify-full` với PostgreSQL), Redis, Kafka, và giữa các service.

:::pitfall `sslmode=require` không kiểm tra server
Với PostgreSQL JDBC, `sslmode=require` mã hoá kết nối nhưng **không kiểm tra chứng chỉ** của server, nên vẫn bị kẻ đứng giữa. Dùng `sslmode=verify-full` kèm `sslrootcert` trỏ tới CA của database.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Kết thúc TLS | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Ở load balancer, HTTP vào trong | Đơn giản, load balancer định tuyến theo đường dẫn | Lưu lượng nội bộ không bảo vệ | Dữ liệu không nhạy cảm, mạng nội bộ được kiểm soát chặt |
| Ở load balancer, mã hoá lại | Bảo vệ cả trong, vẫn định tuyến được | Hai lần bắt tay, quản lý chứng chỉ nội bộ | Mặc định cho dữ liệu nhạy cảm |
| Passthrough tới service | Mã hoá đầu cuối | Load balancer không đọc HTTP | Yêu cầu tuân thủ đặc biệt, mTLS tới client |

| Lựa chọn | Lợi | Rủi ro |
|---|---|---|
| HSTS không preload | Bảo vệ từ lần truy cập thứ hai | Lần đầu còn hở |
| HSTS preload | Bảo vệ cả lần đầu | Gỡ rất khó, tên miền con HTTP sẽ hỏng |
| Chứng chỉ ngắn hạn | Giảm thiệt hại khi lộ khoá | Bắt buộc tự động hoá |

## 7. Góc phỏng vấn

:::interview "HTTPS bảo vệ được gì và không bảo vệ được gì? Tóm tắt bắt tay TLS."
HTTPS là HTTP trên TLS, bảo đảm bí mật, toàn vẹn trên đường truyền và xác thực server qua chứng chỉ. Không bảo vệ dữ liệu tại server (SQL injection, IDOR), lỗi phía client (XSS), siêu dữ liệu (IP, kích thước, thường cả tên miền qua SNI), và không chứng minh trang đáng tin. Bắt tay TLS 1.3 một vòng: ClientHello gửi bộ mã và khoá tạm ECDHE; server trả ServerHello với khoá tạm, rồi chứng chỉ, CertificateVerify (chữ ký) và Finished đã mã hoá; client kiểm tra chứng chỉ và chữ ký, gửi Finished, sau đó dữ liệu được mã hoá bằng AEAD. Điểm cộng: forward secrecy, rủi ro replay của 0-RTT, giữ kết nối lâu để giảm chi phí bắt tay.
:::

:::interview "Chứng chỉ số và chuỗi CA được kiểm tra thế nào? HSTS để làm gì?"
Chứng chỉ gắn khoá công khai với tên miền (SAN), có CA ký. Client dựng chuỗi leaf → intermediate → root có trong trust store, kiểm tra từng chữ ký, thời hạn, tên miền khớp SAN, mục đích sử dụng, và có thể kiểm tra thu hồi (OCSP, CRL). Kẻ đứng giữa không có khoá riêng của chứng chỉ thật nên bị lộ ở bước này; vì vậy không bao giờ tắt kiểm tra, mà thêm đúng CA vào trust store. HSTS buộc trình duyệt chỉ dùng HTTPS cho tên miền trong `max-age`, chặn SSL stripping; lần đầu cần preload; không áp dụng cho client không phải trình duyệt.
:::

## Key takeaways

- TLS bảo vệ đường truyền: bí mật, toàn vẹn, xác thực server; không bảo vệ dữ liệu tại server hay siêu dữ liệu.
- TLS 1.3 bắt tay một vòng với ECDHE (forward secrecy) và AEAD; bật TLS 1.3 và 1.2, giữ kết nối lâu.
- Giá trị của TLS nằm ở việc kiểm tra chứng chỉ: chuỗi tới root tin cậy, thời hạn, tên miền; không bao giờ tắt.
- Server phải gửi kèm intermediate; CA riêng thì thêm vào trust store riêng cho đúng client cần.
- HSTS chặn hạ cấp xuống HTTP trên trình duyệt; tự động gia hạn và giám sát hạn chứng chỉ.
