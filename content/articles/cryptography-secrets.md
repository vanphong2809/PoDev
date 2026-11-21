---
id: art-cryptography-secrets
slug: cryptography-secrets
title: "Mã hoá và quản lý bí mật: AES-GCM, chữ ký, envelope encryption, KMS và Vault"
summary: "Mật mã cho lập trình viên ứng dụng: chọn đúng nguyên thuỷ, AES-GCM và nonce, mã hoá bất đối xứng và chữ ký, HMAC cho webhook, envelope encryption với KMS và xoay khoá, quản lý bí mật bằng Vault và bí mật động."
topic: security
subtopic: "Nâng cao"
level: advanced
readTimeMin: 33
tags: [cryptography, aes-gcm, hmac, envelope-encryption, kms, vault, secrets-management, key-rotation]
updatedAt: 2026-11-13
relatedQuestions: [q-security-28, q-security-29, q-security-30]
relatedArticles: [https-tls-basics, jwt-token-auth, password-storage, service-to-service-security, threat-modeling-secure-sdlc]
---

Mật mã hiện đại hầu như không bị "bẻ" theo nghĩa toán học. Các sự cố liên quan tới mã hoá ở ứng dụng thực tế đến từ ba chỗ: chọn sai công cụ (mã hoá khi cần chữ ký, dùng chế độ ECB), dùng sai tham số (lặp lại nonce của AES-GCM), và quan trọng nhất, **quản lý khoá và bí mật kém**: khoá nằm trong mã nguồn, mật khẩu database trong file cấu hình trên git, một khoá dùng cho mọi thứ suốt nhiều năm. Bài này dành cho lập trình viên ứng dụng: không đi vào toán học, mà vào cách chọn và dùng đúng, và cách giữ khoá ở đúng chỗ.

## 1. Tổng quan: mật mã và quản lý bí mật trong ứng dụng

Mục này trả lời: ứng dụng cần mật mã cho những việc gì, vì sao quản lý khoá khó hơn thuật toán, và bí mật khác dữ liệu nhạy cảm ở đâu.

### 1.1 Vấn đề cần giải quyết

Một đợt rà soát bảo mật ở **ShopNow** tìm thấy:

- Số tài khoản ngân hàng của người bán lưu dạng thô trong bảng `seller_payouts`. Bất kỳ ai đọc được bản sao lưu hay có quyền đọc bảng đều thấy.
- Mã giảm giá được "mã hoá" bằng AES chế độ ECB với khoá cứng trong code; các mã có cùng tiền tố cho ra khối mã hoá giống nhau, và khoá nằm trong file `.jar` ai cũng giải nén được.
- Mật khẩu database production nằm trong `application-prod.yml` trên git, cùng lịch sử commit 4 năm; đã có hơn 60 người từng có quyền đọc repository.
- Webhook từ cổng thanh toán được chấp nhận chỉ cần đúng định dạng JSON; không kiểm tra chữ ký, nên ai biết URL cũng giả được thông báo "đã thanh toán".
- Một khoá mã hoá duy nhất dùng cho mọi dữ liệu, chưa từng được xoay.

### 1.2 Mật mã ứng dụng và quản lý bí mật là gì

**Mật mã ứng dụng** là dùng các nguyên thuỷ mật mã (hash, HMAC, mã hoá đối xứng và bất đối xứng, chữ ký) để bảo đảm **bí mật** và **toàn vẹn, nguồn gốc** của dữ liệu ở những nơi TLS không phủ tới: dữ liệu khi lưu, dữ liệu đi qua bên thứ ba, thông điệp giữa các hệ thống.

**Quản lý bí mật** là vòng đời của mọi giá trị mà ai có nó thì có quyền: khoá mã hoá, khoá ký, mật khẩu database, API key, bí mật client OAuth2. Vòng đời gồm tạo, lưu, phân phối tới ứng dụng, sử dụng, xoay, thu hồi và kiểm toán.

Hình dung két sắt và chìa khoá. Két tốt (AES-256) không có ý nghĩa gì nếu chìa dán trên cửa két (khoá trong code), nếu cả công ty dùng chung một chìa (một khoá cho mọi thứ), hay nếu chìa không bao giờ được thay dù nhiều người đã nghỉ việc. Phần lớn công sức nằm ở việc quản lý chìa, không phải chọn két.

### 1.3 Dùng để làm gì

- **Mã hoá dữ liệu nhạy cảm khi lưu**: số tài khoản, giấy tờ tuỳ thân, token của bên thứ ba, ở mức cột hoặc bản ghi.
- **Bảo đảm toàn vẹn và nguồn gốc**: webhook có chữ ký HMAC, token có chữ ký, file có chữ ký.
- **Trao đổi dữ liệu với bên ngoài**: mã hoá bằng khoá công khai của đối tác.
- **Cấp bí mật cho ứng dụng** an toàn, có thời hạn, thu hồi được.

### 1.4 Khi nào không nên tự làm

- **Không tự thiết kế thuật toán hay giao thức**: dùng thư viện và chuẩn có sẵn (JCA, Tink, TLS, JWT).
- **Mật khẩu người dùng không mã hoá mà băm** bằng hàm băm chậm (bài [Lưu mật khẩu](password-storage)).
- **Mã hoá cả đĩa, cả database** (TDE, mã hoá volume của cloud) bảo vệ khi ổ đĩa hay bản sao lưu bị lấy, nhưng không bảo vệ trước người có quyền truy vấn; mã hoá ở mức ứng dụng chỉ đáng làm cho những trường thật sự nhạy cảm, vì nó làm mất khả năng truy vấn, sắp xếp, đánh chỉ mục trên trường đó.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [HTTPS và TLS](https-tls-basics), [JWT](jwt-token-auth).

- **Mục 2**: thuật ngữ.
- **Mục 3**: chọn nguyên thuỷ; AES-GCM và nonce; mã hoá bất đối xứng và chữ ký; HMAC; envelope encryption và KMS; quản lý bí mật và bí mật động; bí mật trong code và quy trình.
- **Mục 4**: mã hoá cột bằng AES-GCM, envelope encryption với AWS KMS, ký và kiểm tra webhook, Spring Cloud Vault với thông tin đăng nhập database động, tìm kiếm trên trường đã mã hoá, kiểm chứng.
- **Mục 5–7**: bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Đối xứng** | Cùng một khoá để mã hoá và giải mã | AES-256-GCM |
| **Bất đối xứng** | Cặp khoá công khai và khoá riêng | RSA-OAEP, X25519 |
| **AEAD** | Mã hoá kèm xác thực, phát hiện bị sửa | AES-GCM, ChaCha20-Poly1305 |
| **Nonce / IV** | Giá trị không được lặp lại với cùng khoá | 12 byte cho GCM |
| **AAD** | Dữ liệu bổ sung được xác thực nhưng không mã hoá | Id bản ghi |
| **HMAC** | Mã xác thực thông điệp dùng khoá bí mật | HMAC-SHA256 cho webhook |
| **Chữ ký số** | Ký bằng khoá riêng, ai có khoá công khai kiểm tra được | Ed25519, ECDSA |
| **KMS / HSM** | Dịch vụ, thiết bị giữ khoá, khoá không rời khỏi đó | AWS KMS, Cloud HSM |
| **KEK / DEK** | Khoá bọc khoá / khoá mã hoá dữ liệu | KEK trong KMS, DEK cho từng bản ghi |
| **Bí mật động** | Bí mật được tạo theo yêu cầu, có thời hạn | Tài khoản database do Vault tạo |

**Mô hình tư duy:** hỏi hai câu trước khi chọn công cụ: **cần giữ bí mật hay cần chứng minh nguồn gốc** (mã hoá hay chữ ký, HMAC), và **ai cần giữ khoá nào** (chỉ mình mình: đối xứng; nhiều bên kiểm tra mà chỉ một bên tạo: bất đối xứng). Sau đó, mọi khó khăn còn lại là quản lý khoá.

## 3. Cơ chế hoạt động

Mục này đi từ việc chọn đúng nguyên thuỷ, qua cách dùng đúng từng loại, tới mô hình envelope encryption và quản lý bí mật.

### 3.1 Chọn đúng nguyên thuỷ

| Nhu cầu | Nguyên thuỷ | Đảm bảo | Không đảm bảo |
|---|---|---|---|
| Kiểm tra dữ liệu không đổi (không có kẻ tấn công chủ động) | Hash (SHA-256) | Phát hiện thay đổi ngẫu nhiên | Ai cũng tính lại được hash sau khi sửa |
| Chứng minh thông điệp từ bên giữ khoá chung, không bị sửa | HMAC-SHA256 | Toàn vẹn, nguồn gốc giữa hai bên | Bí mật; chối bỏ (hai bên đều có khoá) |
| Giữ bí mật dữ liệu, phát hiện bị sửa | AEAD (AES-GCM) | Bí mật và toàn vẹn | Ai giữ khoá cũng mã hoá được |
| Nhiều bên kiểm tra, chỉ một bên tạo | Chữ ký (Ed25519, ECDSA, RSA-PSS) | Toàn vẹn, nguồn gốc, chống chối bỏ | Bí mật |
| Gửi bí mật cho bên có khoá công khai | Mã hoá lai: ECDH/RSA-OAEP + AEAD | Bí mật tới đúng người nhận | Nguồn gốc (cần thêm chữ ký) |
| Mật khẩu người dùng | Argon2id, bcrypt | Khó đoán ngược | Đây không phải mã hoá |
| Khoá từ khoá gốc | HKDF | Khoá con độc lập | — |

Các nhầm lẫn thường gặp: dùng mã hoá để "chống sửa đổi" (mã hoá không có xác thực, như AES-CBC thuần, không phát hiện được sửa đổi); dùng hash thuần để ký webhook (ai cũng tính được hash); dùng chữ ký khi cần giữ bí mật (chữ ký không che nội dung).

Hệ quả thực tế: phần lớn ứng dụng chỉ cần bốn công cụ: **AES-GCM** cho mã hoá dữ liệu, **HMAC-SHA256** cho xác thực thông điệp giữa hai bên, **chữ ký** (qua JWT, JWKS) khi nhiều bên kiểm tra, và **TLS** cho đường truyền.

### 3.2 AES-GCM và quy tắc nonce

**AES-GCM** là chế độ AEAD phổ biến nhất. Đầu vào và đầu ra:

1. **Khoá**: 128 hoặc 256 bit, ngẫu nhiên từ `SecureRandom` hoặc KMS.
2. **Nonce (IV)**: 96 bit (12 byte), **không bao giờ lặp lại với cùng một khoá**.
3. **Bản rõ** và **AAD** (dữ liệu bổ sung được xác thực, không mã hoá, ví dụ id bản ghi).
4. Kết quả: **bản mã** cùng độ dài bản rõ, cộng **thẻ xác thực** 128 bit.
5. Giải mã: nếu bản mã, nonce, AAD hay thẻ bị sửa một bit, giải mã **thất bại** (`AEADBadTagException`), không trả về dữ liệu rác.

Vì sao nonce lặp lại là thảm hoạ: GCM là mã hoá dòng dựa trên bộ đếm; cùng khoá và nonce sinh ra cùng chuỗi khoá dòng. Hai bản rõ mã hoá với cùng cặp đó cho phép tính XOR của hai bản rõ; tệ hơn, kẻ tấn công khôi phục được khoá xác thực và **giả mạo** bản mã hợp lệ. Hai cách chọn nonce:

- **Ngẫu nhiên 96 bit** mỗi lần: đơn giản, an toàn khi số lần mã hoá với một khoá nhỏ hơn khoảng `2^32` (giới hạn khuyến nghị của NIST để xác suất trùng không đáng kể). Với lượng dữ liệu lớn hơn, xoay khoá thường xuyên hoặc dùng DEK riêng (mục 3.5).
- **Bộ đếm**: không bao giờ trùng nếu bộ đếm được lưu bền và không bị đặt lại, nhưng khó làm đúng khi nhiều instance cùng mã hoá.

**AAD** gắn bản mã với ngữ cảnh: dùng id bản ghi làm AAD thì bản mã số tài khoản của người bán A **không thể** bị chép sang dòng của người bán B mà vẫn giải mã được.

Các chế độ cần tránh: **ECB** mã hoá từng khối độc lập, khối bản rõ giống nhau cho khối bản mã giống nhau, lộ cấu trúc dữ liệu (sự cố thứ hai ở mục 1.1); **CBC không có MAC** không phát hiện sửa đổi và dễ bị tấn công padding oracle. Trong Java, `Cipher.getInstance("AES")` không chỉ định chế độ sẽ dùng mặc định của nhà cung cấp (thường là ECB); luôn ghi đầy đủ `"AES/GCM/NoPadding"`.

Hệ quả thực tế: dùng AES-256-GCM, nonce ngẫu nhiên 12 byte mỗi lần mã hoá, AAD là định danh của bản ghi, và lưu kèm nonce cùng mã phiên bản khoá trong bản mã (mục 4.1).

### 3.3 Mã hoá bất đối xứng và chữ ký số

**Mã hoá bất đối xứng** chậm và chỉ mã hoá được lượng nhỏ dữ liệu (RSA-2048 với OAEP chỉ khoảng 190 byte), nên trong thực tế luôn dùng dạng **lai**:

1. Sinh một khoá đối xứng ngẫu nhiên (DEK).
2. Mã hoá dữ liệu bằng AES-GCM với DEK.
3. Mã hoá DEK bằng khoá công khai của người nhận (RSA-OAEP), hoặc thoả thuận khoá bằng ECDH (X25519) rồi suy ra DEK bằng HKDF.
4. Gửi DEK đã mã hoá cùng bản mã.

Đây cũng chính là cách TLS hoạt động (bài [HTTPS và TLS](https-tls-basics)) và cách các chuẩn như HPKE, JWE được thiết kế.

**Chữ ký số**: bên ký dùng khoá riêng, mọi người kiểm tra bằng khoá công khai. Thuật toán: **Ed25519** (nhanh, khoá ngắn, khó dùng sai), **ECDSA P-256** (phổ biến, có trong JWT ES256), **RSA-PSS** (thay cho RSA PKCS#1 v1.5 trong thiết kế mới). Chữ ký đảm bảo **toàn vẹn**, **nguồn gốc** và **chống chối bỏ** (chỉ bên giữ khoá riêng tạo được), nhưng không che nội dung.

Hệ quả thực tế: khi đối tác cần kiểm tra dữ liệu ShopNow gửi mà không thể tự tạo dữ liệu giả, dùng chữ ký và công bố khoá công khai (như JWKS); khi chỉ hai bên trao đổi và cùng giữ bí mật được, HMAC đơn giản và nhanh hơn.

### 3.4 HMAC và xác thực webhook

**HMAC** tính `HMAC(khoá, thông điệp)`; chỉ ai có khoá mới tính được giá trị đúng. Dùng cho webhook theo quy trình:

1. Hai bên có chung một bí mật webhook (ngẫu nhiên 32 byte), mỗi đối tác một bí mật.
2. Bên gửi tính `HMAC-SHA256(bí mật, timestamp + "." + body)` và gửi kèm trong header cùng timestamp.
3. Bên nhận tính lại trên **body thô đúng từng byte** đã nhận (không phải JSON đã phân tích rồi tuần tự hoá lại), so sánh bằng **hàm hằng thời gian**.
4. Bên nhận từ chối nếu timestamp lệch quá 5 phút (chống phát lại), và lưu id sự kiện đã xử lý để chống xử lý trùng (bài [Idempotency](system-design-idempotency)).

Hệ quả thực tế: sự cố thứ tư ở mục 1.1 được sửa bằng đúng quy trình này; hầu hết cổng thanh toán đều cung cấp chữ ký HMAC, việc của ứng dụng là **kiểm tra** nó.

### 3.5 Envelope encryption và KMS

Mã hoá trực tiếp mọi dữ liệu bằng một khoá có ba vấn đề: khoá phải nằm trong bộ nhớ ứng dụng (lộ nếu máy bị chiếm), xoay khoá đòi mã hoá lại toàn bộ dữ liệu, và mọi dữ liệu chung một khoá. **Envelope encryption** giải quyết bằng hai tầng khoá:

1. **KEK** (*key encryption key*) nằm trong **KMS** (thường được bảo vệ bởi HSM), **không bao giờ rời khỏi KMS**. Ứng dụng chỉ gửi yêu cầu "mã hoá cái này", "giải mã cái này", và KMS kiểm tra quyền (IAM) cho từng yêu cầu.
2. **DEK** (*data encryption key*) là khoá AES sinh theo yêu cầu, dùng để mã hoá dữ liệu thật. DEK được **bọc** (mã hoá) bởi KEK và lưu **cạnh** dữ liệu.

```flow
title: Envelope encryption: mã hoá số tài khoản bằng DEK, DEK do KMS bọc
actors: PayoutService, AWS KMS, PostgreSQL
PayoutService -> AWS KMS: GenerateDataKey(keyId=payout-kek, AES_256, context={sellerId:12}) | IAM kiểm tra role của PayoutService được dùng khoá này.
AWS KMS --> PayoutService: DEK dạng rõ + DEK đã bọc bởi KEK | KEK không bao giờ rời khỏi KMS.
PayoutService -> PayoutService: AES-GCM mã hoá số tài khoản bằng DEK rõ, nonce ngẫu nhiên, AAD = sellerId | Sau đó xoá DEK rõ khỏi bộ nhớ (hoặc giữ trong cache ngắn hạn).
PayoutService -> PostgreSQL: lưu bản mã + nonce + DEK đã bọc | Database bị lộ: chỉ có dữ liệu đã mã hoá và khoá đã bọc.
note: Lúc cần đọc lại
PayoutService -> PostgreSQL: đọc bản mã và DEK đã bọc
PayoutService -> AWS KMS: Decrypt(DEK đã bọc, context={sellerId:12}) | Context phải khớp lúc tạo; mỗi lần gọi được ghi vào nhật ký kiểm toán.
AWS KMS --> PayoutService: DEK rõ
PayoutService -> PayoutService: AES-GCM giải mã, kiểm tra thẻ xác thực và AAD | Bản mã bị chép sang người bán khác: thất bại.
```

Lợi ích:

- **Kẻ lấy được database không có gì dùng được**: để giải mã cần quyền gọi KMS, và mỗi lần gọi bị ghi nhật ký (CloudTrail).
- **Xoay KEK rẻ**: KMS giữ các phiên bản cũ của KEK để giải mã; xoay tự động hằng năm không cần đụng tới dữ liệu. Nếu cần loại bỏ hẳn phiên bản cũ, chỉ cần **bọc lại** các DEK (vài trăm byte mỗi bản ghi), không phải mã hoá lại toàn bộ dữ liệu.
- **Phạm vi khoá nhỏ**: DEK theo bản ghi, theo người bán, hoặc theo khoảng thời gian; lộ một DEK chỉ lộ phần dữ liệu đó.
- **Xoá bằng mật mã** (*crypto-shredding*): xoá DEK của một người bán là dữ liệu của họ trong mọi bản sao lưu trở thành không giải mã được.

Chi phí: mỗi lần giải mã DEK là một lời gọi mạng tới KMS (vài mili-giây, có giới hạn tần suất và có phí). Thường cache DEK rõ trong bộ nhớ một thời gian ngắn, giới hạn số lần dùng (thư viện như AWS Encryption SDK có sẵn cache).

Hệ quả thực tế: envelope encryption là mô hình chuẩn cho mã hoá dữ liệu ở mức ứng dụng trên cloud; nó biến "giữ khoá an toàn" thành "kiểm soát ai được gọi KMS", điều mà IAM và nhật ký kiểm toán làm tốt.

### 3.6 Quản lý bí mật và bí mật động

Bí mật của ứng dụng (mật khẩu database, API key của đối tác, bí mật client OAuth2) cần:

1. **Lưu tập trung, mã hoá**: Vault, AWS Secrets Manager, GCP Secret Manager, Azure Key Vault; không trong git, không trong image container.
2. **Phân phối an toàn**: ứng dụng **xác thực với kho bí mật bằng danh tính của nó** (service account của Kubernetes, role IAM), không bằng một bí mật khác (tránh "bí mật để lấy bí mật").
3. **Phân quyền chi tiết**: service đơn hàng chỉ đọc bí mật của nó.
4. **Kiểm toán**: ai đọc bí mật nào, lúc nào.
5. **Xoay**: định kỳ và ngay khi nghi lộ.

**Bí mật động** đi xa hơn: thay vì một mật khẩu database dùng chung lâu dài, Vault **tạo tài khoản database riêng** cho mỗi instance ứng dụng khi nó khởi động, với thời hạn (lease):

```flow
title: Service lấy thông tin đăng nhập database động từ Vault và gia hạn lease
actors: OrderService, Vault, PostgreSQL
OrderService -> Vault: đăng nhập bằng token service account Kubernetes, role order-service | Không có bí mật nào được cấu hình sẵn trong ứng dụng.
Vault -> Vault: kiểm tra token với API Kubernetes: đúng namespace và service account | Cấp token Vault ngắn hạn kèm chính sách chỉ đọc database/creds/order-app.
OrderService -> Vault: đọc database/creds/order-app
Vault -> PostgreSQL: CREATE ROLE "v-order-app-x7k2" LOGIN PASSWORD '...' VALID UNTIL ...; GRANT order_app TO ... | Tài khoản riêng cho instance này, quyền theo role mẫu.
Vault --> OrderService: username, password, lease 1 giờ, gia hạn được tới tối đa 24 giờ
OrderService -> PostgreSQL: connection pool đăng nhập bằng tài khoản động
OrderService -> Vault: gia hạn lease trước khi hết hạn | Spring Cloud Vault tự làm việc này.
note Vault: instance bị xoá hoặc lease hết hạn tối đa: Vault DROP ROLE, mật khẩu cũ vô dụng
```

Lợi ích: mật khẩu không tồn tại lâu, không dùng chung giữa các instance, lộ một mật khẩu chỉ có hiệu lực tới hết lease, và nhật ký database cho biết **instance nào** đã chạy truy vấn. Cái giá: Vault trở thành phụ thuộc lúc khởi động và lúc gia hạn; connection pool phải được làm mới trước khi tài khoản hết hạn tối đa (mục 4.4).

Hệ quả thực tế: bắt đầu bằng kho bí mật tĩnh có xoay định kỳ; chuyển sang bí mật động cho database khi đã vận hành Vault ổn định.

### 3.7 Bí mật trong mã nguồn và quy trình

Đường lộ bí mật phổ biến nhất không phải tấn công tinh vi mà là sơ suất:

1. **Commit vào git**: bí mật nằm mãi trong lịch sử, kể cả khi xoá ở commit sau; repository bị sao chép, bị công khai nhầm.
2. **Biến môi trường in ra log**: dump môi trường khi lỗi, `/actuator/env` mở, công cụ CI in toàn bộ biến.
3. **Chia sẻ qua chat, email, ticket** khi gỡ lỗi.
4. **Image container** chứa file cấu hình có bí mật, đẩy lên registry mà nhiều người kéo được.
5. **Môi trường dev dùng bí mật production**.

Phòng thủ: quét bí mật trước khi commit và trong CI (gitleaks, GitHub secret scanning), bí mật dev và production tách biệt, ứng dụng đọc bí mật từ kho hoặc file mount (Spring Boot hỗ trợ `spring.config.import=configtree:/run/secrets/` để đọc mỗi file là một thuộc tính), Actuator che giá trị nhạy cảm (`management.endpoint.env.show-values` mặc định `never` từ Spring Boot 3).

Hệ quả thực tế: bí mật đã lên git phải được coi là **đã lộ**: xoay ngay, rồi mới tính chuyện xoá khỏi lịch sử (bài [Threat modeling và quy trình an toàn](threat-modeling-secure-sdlc), mục ứng phó sự cố).

## 4. Sử dụng trong thực tế

Phần này cài đặt cho ShopNow: mã hoá cột bằng AES-GCM, envelope encryption với AWS KMS, xác thực webhook bằng HMAC, Spring Cloud Vault với tài khoản database động, tìm kiếm trên trường đã mã hoá, và kiểm chứng.

### 4.1 Mã hoá cột bằng AES-GCM với JCA

```java
public final class AesGcmFieldCipher {
    private static final int NONCE_BYTES = 12, TAG_BITS = 128;
    private static final byte VERSION = 1;
    private final SecureRandom random = new SecureRandom();
    private final KeyRing keys;                                  // keyId -> SecretKey; khoá hiện tại để mã hoá

    public String encrypt(String plaintext, String aad) throws GeneralSecurityException {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        KeyRing.Entry key = keys.current();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key.secret(), new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        ByteBuffer out = ByteBuffer.allocate(1 + 1 + NONCE_BYTES + ct.length)
                .put(VERSION).put(key.id()).put(nonce).put(ct);   // phiên bản | id khoá | nonce | bản mã + thẻ
        return Base64.getEncoder().encodeToString(out.array());
    }

    public String decrypt(String encoded, String aad) throws GeneralSecurityException {
        ByteBuffer in = ByteBuffer.wrap(Base64.getDecoder().decode(encoded));
        if (in.get() != VERSION) throw new GeneralSecurityException("Phiên bản không hỗ trợ");
        SecretKey key = keys.byId(in.get());
        byte[] nonce = new byte[NONCE_BYTES];
        in.get(nonce);
        byte[] ct = new byte[in.remaining()];
        in.get(ct);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, nonce));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(ct), StandardCharsets.UTF_8);   // sai thẻ: AEADBadTagException
    }
}
```

Các điểm quyết định:

1. **`"AES/GCM/NoPadding"` ghi đầy đủ**; nonce 12 byte ngẫu nhiên **mỗi lần** mã hoá, lưu kèm bản mã.
2. **Byte phiên bản và id khoá** trong bản mã: cho phép xoay khoá (mã hoá mới bằng khoá mới, giải mã bản cũ bằng khoá cũ theo id) và đổi định dạng sau này.
3. **AAD là id của người bán**: bản mã bị chép sang dòng khác không giải mã được.
4. **Tạo `Cipher` mới mỗi lần**: đối tượng `Cipher` không an toàn khi dùng chung giữa các thread.
5. **Khoá trong `KeyRing`** được nạp từ KMS (mục 4.2) hoặc kho bí mật, không nằm trong code. Với yêu cầu đơn giản hơn, thư viện **Google Tink** đóng gói đúng các quyết định này (định dạng, id khoá, xoay khoá) và khó dùng sai hơn JCA thuần.

Gắn vào JPA bằng `AttributeConverter` thì không có AAD theo dòng (converter không biết id của entity); ShopNow mã hoá trong service trước khi gán vào entity để truyền được AAD.

### 4.2 Envelope encryption với AWS KMS

```java
@Service
public class PayoutAccountCrypto {
    private final KmsClient kms;
    private final String kekArn;                                  // arn:aws:kms:...:key/... do hạ tầng cấp

    public EncryptedField encrypt(long sellerId, String accountNumber) throws GeneralSecurityException {
        Map<String, String> ctx = Map.of("purpose", "payout-account", "sellerId", Long.toString(sellerId));
        GenerateDataKeyResponse dk = kms.generateDataKey(GenerateDataKeyRequest.builder()
                .keyId(kekArn).keySpec(DataKeySpec.AES_256).encryptionContext(ctx).build());
        byte[] dek = dk.plaintext().asByteArray();
        try {
            String ct = AesGcm.encrypt(new SecretKeySpec(dek, "AES"), accountNumber, Long.toString(sellerId));
            return new EncryptedField(ct, dk.ciphertextBlob().asByteArray());   // lưu cả hai cột
        } finally {
            Arrays.fill(dek, (byte) 0);                           // xoá DEK rõ khỏi bộ nhớ sớm nhất có thể
        }
    }

    public String decrypt(long sellerId, EncryptedField f) throws GeneralSecurityException {
        Map<String, String> ctx = Map.of("purpose", "payout-account", "sellerId", Long.toString(sellerId));
        byte[] dek = kms.decrypt(DecryptRequest.builder()
                .ciphertextBlob(SdkBytes.fromByteArray(f.wrappedDek())).encryptionContext(ctx).build())
                .plaintext().asByteArray();
        try {
            return AesGcm.decrypt(new SecretKeySpec(dek, "AES"), f.ciphertext(), Long.toString(sellerId));
        } finally {
            Arrays.fill(dek, (byte) 0);
        }
    }
}
```

Các điểm quyết định:

1. **Encryption context** (`sellerId`, mục đích) được KMS ràng buộc với DEK đã bọc, giống AAD ở tầng KMS, và xuất hiện trong nhật ký CloudTrail: biết được **khoá của người bán nào** đã được giải mã, bởi role nào.
2. **Một DEK cho mỗi bản ghi** ở đây vì lượng ghi thấp (thông tin tài khoản người bán ít thay đổi); với lượng lớn, dùng DEK theo người bán hoặc theo ngày và cache.
3. **Chính sách khoá KMS**: chỉ role của `PayoutService` có quyền `kms:Decrypt` với khoá `payout-kek`; đội vận hành database không có, nên người quản trị database cũng không đọc được số tài khoản.
4. **Bật xoay tự động** cho khoá KMS (hằng năm); KMS giữ phiên bản cũ để giải mã DEK cũ, ứng dụng không phải làm gì.
5. **`Arrays.fill`** giảm thời gian DEK rõ nằm trong bộ nhớ; với Java, chuỗi bản rõ (`String`) vẫn có thể còn trong heap, nên đây là biện pháp giảm thiểu, không phải bảo đảm.

### 4.3 Xác thực webhook bằng HMAC

```java
@RestController
public class PaymentWebhookController {
    private static final Duration TOLERANCE = Duration.ofMinutes(5);
    private final byte[] webhookSecret;                          // nạp từ kho bí mật
    private final Clock clock;

    @PostMapping("/webhooks/payment")
    public ResponseEntity<Void> receive(@RequestHeader("X-Signature") String signature,
                                        @RequestHeader("X-Timestamp") long timestamp,
                                        @RequestBody byte[] rawBody) throws GeneralSecurityException {
        Instant sent = Instant.ofEpochSecond(timestamp);
        if (Duration.between(sent, clock.instant()).abs().compareTo(TOLERANCE) > 0) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();     // chống phát lại
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(webhookSecret, "HmacSHA256"));
        mac.update((timestamp + ".").getBytes(StandardCharsets.US_ASCII));
        byte[] expected = mac.doFinal(rawBody);                                 // trên body thô, không phân tích lại
        byte[] given = HexFormat.of().parseHex(signature);
        if (!MessageDigest.isEqual(expected, given)) {                          // so sánh hằng thời gian
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        payments.handle(json.readValue(rawBody, PaymentEvent.class));            // idempotent theo event id
        return ResponseEntity.ok().build();
    }
}
```

Các điểm quyết định:

1. **`@RequestBody byte[]`** giữ body đúng từng byte; phân tích JSON rồi tuần tự hoá lại có thể đổi thứ tự trường, khoảng trắng, làm chữ ký sai.
2. **`MessageDigest.isEqual`** so sánh không dừng sớm; `Arrays.equals` hay `String.equals` để lộ thông tin qua thời gian.
3. **Timestamp nằm trong dữ liệu được ký**: kẻ tấn công không đổi được timestamp của một request cũ để phát lại.
4. **Định dạng chữ ký cụ thể** (hex hay Base64, chuỗi ký gồm những phần nào) theo tài liệu của cổng thanh toán; ví dụ trên là dạng phổ biến.
5. **Xử lý idempotent**: cùng một sự kiện có thể được gửi lại nhiều lần trong khoảng 5 phút hợp lệ.

### 4.4 Spring Cloud Vault với tài khoản database động

```xml
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-starter-vault-config</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.cloud</groupId>
    <artifactId>spring-cloud-vault-config-databases</artifactId>
</dependency>
```

```yaml
spring:
  config:
    import: vault://
  cloud:
    vault:
      uri: https://vault.internal:8200
      authentication: KUBERNETES
      kubernetes:
        role: order-service                     # role Vault gắn với service account của pod
      database:
        enabled: true
        role: order-app                         # đọc database/creds/order-app
        backend: database
      kv:
        enabled: true
        backend: secret                         # bí mật tĩnh: secret/order-service/...
  datasource:
    url: jdbc:postgresql://orders-db.internal:5432/orders?sslmode=verify-full
    hikari:
      max-lifetime: 30m                         # ngắn hơn lease để kết nối cũ không dùng tài khoản đã hết hạn
```

Các điểm quyết định:

1. **Xác thực bằng Kubernetes**: Spring Cloud Vault đọc token service account của pod và đổi lấy token Vault; không có bí mật nào trong cấu hình.
2. **`database.enabled`** khiến Spring Cloud Vault đọc thông tin đăng nhập động và đặt `spring.datasource.username`, `spring.datasource.password` trước khi `DataSource` được tạo; lease được gia hạn tự động.
3. **Giới hạn tối đa của lease**: khi lease đạt thời hạn tối đa (ví dụ 24 giờ), Vault huỷ tài khoản; ứng dụng phải lấy tài khoản mới và tạo lại pool. Cách đơn giản và phổ biến là đặt thời hạn tối đa dài hơn vòng đời thông thường của pod (pod được thay khi deploy) kèm cảnh báo khi pod sống quá lâu; cách đầy đủ là lắng nghe sự kiện lease của `SecretLeaseContainer` và làm mới `HikariDataSource`.
4. **Bí mật tĩnh** (API key của đối tác vận chuyển) đọc từ KV, có phiên bản, xoay bằng cách ghi phiên bản mới rồi khởi động lại hoặc làm mới bean liên quan.

### 4.5 Tìm kiếm chính xác trên trường đã mã hoá

Đội hỗ trợ cần tìm người bán theo số tài khoản ngân hàng (khi ngân hàng báo lỗi chuyển khoản), nhưng cột đã mã hoá bằng nonce ngẫu nhiên nên cùng giá trị cho bản mã khác nhau. Giải pháp là **blind index**: lưu thêm `HMAC(khoá_chỉ_mục, giá_trị_chuẩn_hoá)`:

```java
public String blindIndex(String accountNumber) throws GeneralSecurityException {
    String normalized = accountNumber.replaceAll("[\\s-]", "");
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(indexKey);                                         // khoá riêng cho chỉ mục, khác khoá mã hoá
    byte[] h = mac.doFinal(normalized.getBytes(StandardCharsets.UTF_8));
    return HexFormat.of().formatHex(h, 0, 16);                  // 16 byte đầu: đủ ít trùng, giảm kích thước chỉ mục
}
// SELECT seller_id FROM seller_payouts WHERE account_index = :idx
```

Các điểm quyết định:

1. **HMAC với khoá bí mật**, không phải hash thuần: số tài khoản có không gian nhỏ, hash thuần bị đoán ngược bằng cách thử hết.
2. **Khoá chỉ mục tách khỏi khoá mã hoá**, cũng quản lý trong KMS hoặc kho bí mật.
3. **Đánh đổi**: chỉ mục cho phép tìm chính xác và **lộ việc hai bản ghi có cùng giá trị**; không hỗ trợ tìm theo một phần hay theo khoảng. Chỉ thêm chỉ mục cho trường thật sự cần tra cứu.

### 4.6 Kiểm chứng

1. **Mã hoá rồi giải mã** trả đúng bản rõ; mã hoá hai lần cùng bản rõ cho hai bản mã khác nhau (nonce khác).
2. **Sửa một byte** của bản mã, hoặc giải mã với AAD khác, ném `AEADBadTagException`.
3. **Webhook**: chữ ký đúng được nhận; body sửa một ký tự, chữ ký sai, timestamp cũ 10 phút đều bị từ chối.
4. **KMS**: test tích hợp với LocalStack hoặc tài khoản sandbox, kiểm tra encryption context sai làm `Decrypt` thất bại.
5. **Quét bí mật trong CI** (gitleaks) trên mỗi pull request, chặn merge khi phát hiện; chạy quét toàn bộ lịch sử repository một lần khi bắt đầu.
6. **Kiểm tra cấu hình**: không còn thuộc tính `password` nào trong file cấu hình đã commit (một quy tắc kiểm tra đơn giản trong CI).

### 4.7 Ký file đối soát gửi đối tác bằng Ed25519

Mỗi đêm ShopNow gửi file đối soát doanh thu cho các đối tác vận chuyển. Đối tác cần chắc file do ShopNow tạo và không bị sửa, nhưng **không được** có khả năng tự tạo file giả mạo ShopNow; vì vậy dùng chữ ký bất đối xứng thay vì HMAC:

```java
public byte[] sign(byte[] fileContent, PrivateKey shopnowSigningKey) throws GeneralSecurityException {
    Signature s = Signature.getInstance("Ed25519");          // có sẵn trong JDK từ Java 15
    s.initSign(shopnowSigningKey);
    s.update(fileContent);
    return s.sign();                                          // 64 byte, gửi kèm file dưới dạng Base64
}

public boolean verify(byte[] fileContent, byte[] signature, PublicKey shopnowPublicKey) throws GeneralSecurityException {
    Signature s = Signature.getInstance("Ed25519");
    s.initVerify(shopnowPublicKey);
    s.update(fileContent);
    return s.verify(signature);                               // phía đối tác chạy hàm này
}
```

Các điểm quyết định:

1. **Đối tác chỉ có khoá công khai**, nhận qua kênh tin cậy và kiểm tra fingerprint; lộ khoá công khai không gây hại.
2. **Khoá riêng nằm trong KMS** (KMS hỗ trợ ký bằng khoá bất đối xứng, khoá riêng không rời khỏi KMS), hoặc trong kho bí mật với quyền đọc chỉ cấp cho job đối soát.
3. **Ký trên đúng byte của file**, kèm tên file và ngày trong nội dung được ký để chữ ký của file hôm qua không dùng được cho file hôm nay.
4. **Xoay khoá ký** theo cách công bố khoá công khai mới trước, ký bằng khoá mới sau, giống JWKS (bài [JWT](jwt-token-auth)).

## 5. Bẫy thường gặp và sự cố

### 5.1 Chế độ ECB hoặc thiếu xác thực

- **Triệu chứng:** `Cipher.getInstance("AES")`, `"AES/ECB/..."`, `"AES/CBC/PKCS5Padding"` không kèm MAC.
- **Cách phát hiện:** phân tích tĩnh tìm chuỗi transformation.
- **Cách sửa:** `AES/GCM/NoPadding` hoặc thư viện như Tink.

### 5.2 Lặp lại nonce

- **Triệu chứng:** nonce cố định, nonce từ `Random` với seed cố định, bộ đếm bị đặt lại khi khởi động.
- **Cách sửa:** nonce ngẫu nhiên từ `SecureRandom` mỗi lần; giới hạn số lần mã hoá mỗi khoá, xoay khoá.

### 5.3 Khoá và bí mật trong code hoặc git

- **Triệu chứng:** chuỗi khoá trong mã nguồn, mật khẩu trong `application-prod.yml`.
- **Cách sửa:** xoay ngay, chuyển vào kho bí mật hoặc KMS, quét bí mật trong CI.

### 5.4 Một khoá cho mọi thứ, không bao giờ xoay

- **Cách sửa:** khoá theo mục đích (mã hoá, chỉ mục, ký), id khoá trong bản mã, lịch xoay, envelope encryption.

:::pitfall Base64 không phải mã hoá
Chuỗi Base64 trông như dữ liệu đã được bảo vệ, nhưng ai cũng giải mã được trong một giây. "Mã hoá" bí mật trong Kubernetes Secret mặc định cũng chỉ là Base64; cần bật mã hoá etcd hoặc dùng kho bí mật bên ngoài.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mức mã hoá dữ liệu khi lưu | Bảo vệ trước | Không bảo vệ trước | Chi phí |
|---|---|---|---|
| Mã hoá đĩa, volume | Mất ổ đĩa, bản snapshot | Ai truy vấn được database | Gần như không |
| TDE của database | Mất file dữ liệu, bản sao lưu | Ai truy vấn được database | Thấp |
| Mã hoá ở ứng dụng (cột) | Người có quyền database, SQL injection, bản sao lưu | Ứng dụng bị chiếm (có quyền gọi KMS) | Mất truy vấn trên cột, thêm độ trễ |

| Quản lý bí mật | Ưu | Nhược |
|---|---|---|
| File cấu hình, biến môi trường | Đơn giản | Lộ qua git, log, dump; khó xoay, khó kiểm toán |
| Secret manager của cloud | Tích hợp IAM, xoay tự động một số loại | Gắn với một cloud |
| Vault | Bí mật động, nhiều backend, chạy mọi nơi | Phải vận hành sẵn sàng cao |

Không mã hoá ở mức ứng dụng mọi cột "cho chắc": mỗi cột mã hoá mất khả năng tìm kiếm, sắp xếp, ràng buộc, và thêm một phụ thuộc vào KMS. Chọn theo phân loại dữ liệu: dữ liệu tài chính, giấy tờ tuỳ thân, token của bên thứ ba.

## 7. Vận hành production

- **Lịch xoay**: khoá KMS xoay tự động hằng năm; bí mật tĩnh (API key đối tác) theo lịch 90 ngày hoặc theo hợp đồng; xoay ngay khi người có quyền nghỉ việc hoặc nghi lộ.
- **Chính sách khoá KMS tối thiểu**: tách quyền quản trị khoá và quyền sử dụng khoá; không ai vừa xoá được khoá vừa giải mã được dữ liệu; bật thời gian chờ trước khi xoá khoá (7–30 ngày) để tránh mất dữ liệu vĩnh viễn do nhầm.
- **Nhật ký kiểm toán**: mọi lời gọi KMS và mọi lần đọc bí mật trong Vault được ghi và giữ; cảnh báo khi một role giải mã số lượng bất thường.
- **Sẵn sàng của KMS và Vault**: chúng là phụ thuộc lúc khởi động và lúc đọc dữ liệu mã hoá; Vault chạy cụm có bản sao, có quy trình unseal; cache DEK có thời hạn để chịu được sự cố ngắn.
- **Khôi phục thảm hoạ**: sao lưu dữ liệu mà không sao lưu được khoá (hoặc mất quyền với khoá) là mất dữ liệu; diễn tập khôi phục ở vùng khác bao gồm cả khoá.
- **Quy trình "phá kính"** (*break-glass*): truy cập khẩn cấp có kiểm soát, ghi nhật ký, cần hai người phê duyệt.

## 8. Góc phỏng vấn

:::interview "Mã hoá đối xứng và bất đối xứng khác nhau thế nào? Vì sao dùng AES-GCM, nonce dùng lại gây hậu quả gì?"
Đối xứng dùng một khoá cho mã hoá và giải mã, nhanh, dùng cho dữ liệu; bất đối xứng dùng cặp khoá, chậm, dùng để trao đổi khoá và chữ ký; thực tế kết hợp dạng lai (TLS, JWE, envelope). AES-GCM là AEAD: vừa bí mật vừa phát hiện sửa đổi bằng thẻ xác thực, hỗ trợ AAD để gắn bản mã với ngữ cảnh; tránh ECB (lộ cấu trúc) và CBC không có MAC. Nonce 96 bit không được lặp lại với cùng khoá: lặp lại làm lộ XOR của hai bản rõ và cho phép giả mạo bản mã; dùng nonce ngẫu nhiên từ `SecureRandom`, giới hạn khoảng `2^32` lần mỗi khoá, xoay khoá.
:::

:::interview "Envelope encryption và KMS hoạt động thế nào? Xoay khoá ra sao?"
KEK nằm trong KMS (HSM), không rời khỏi đó; ứng dụng gọi `GenerateDataKey` nhận DEK rõ và DEK đã bọc, mã hoá dữ liệu bằng DEK (AES-GCM), lưu DEK đã bọc cạnh dữ liệu, xoá DEK rõ; lúc đọc gọi `Decrypt` để mở DEK. Lộ database không lộ dữ liệu vì cần quyền IAM gọi KMS, mỗi lần gọi bị ghi nhật ký; encryption context ràng buộc ngữ cảnh. Xoay KEK: KMS giữ phiên bản cũ để giải mã, không cần đụng dữ liệu; muốn loại bỏ phiên bản cũ thì bọc lại DEK, rẻ hơn nhiều so với mã hoá lại dữ liệu; xoá DEK để xoá dữ liệu bằng mật mã.
:::

:::interview "Quản lý bí mật (mật khẩu database, API key) trong ứng dụng Spring Boot thế nào cho an toàn?"
Không để trong git, image hay file cấu hình; lưu ở kho bí mật (Vault, Secrets Manager); ứng dụng xác thực với kho bằng danh tính của nó (service account Kubernetes, role IAM), không bằng bí mật khác; Spring Cloud Vault với `spring.config.import=vault://`, hoặc file mount qua `configtree:`. Tốt hơn nữa là bí mật động: Vault tạo tài khoản database riêng cho mỗi instance với lease, tự gia hạn, tự huỷ; connection pool có `max-lifetime` ngắn hơn lease. Kèm phân quyền chi tiết, nhật ký đọc bí mật, xoay định kỳ, quét bí mật trong CI, Actuator che giá trị; bí mật đã lên git coi như đã lộ, xoay ngay.
:::

## Key takeaways

- Chọn đúng nguyên thuỷ: AES-GCM để giữ bí mật, HMAC giữa hai bên, chữ ký khi nhiều bên kiểm tra, hàm băm chậm cho mật khẩu.
- AES-GCM: ghi rõ chế độ, nonce 12 byte ngẫu nhiên mỗi lần và không bao giờ lặp, AAD gắn bản mã với bản ghi.
- Kiểm tra webhook bằng HMAC trên body thô, so sánh hằng thời gian, kèm timestamp chống phát lại.
- Envelope encryption: KEK trong KMS, DEK cạnh dữ liệu; xoay khoá rẻ, kiểm toán từng lần giải mã.
- Bí mật nằm trong kho bí mật, ứng dụng xác thực bằng danh tính của nó; bí mật động cho database khi có thể.
- Bí mật đã lên git là đã lộ: xoay ngay; quét bí mật trong CI để không tái diễn.
