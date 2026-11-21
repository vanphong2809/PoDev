---
id: art-aws-kms-secrets
slug: aws-kms-secrets
title: "KMS và Secrets Manager: envelope encryption, key policy và xoay vòng secret"
summary: "Mã hoá trên AWS cho lập trình viên Java: key policy, envelope encryption, encryption context, Secrets Manager và Parameter Store, xoay vòng mật khẩu database không mất kết nối, sự cố KMS throttling."
topic: aws
subtopic: "Bảo mật"
level: advanced
readTimeMin: 29
tags: [aws, kms, envelope-encryption, secrets-manager, parameter-store, rotation, encryption]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-25, q-aws-26]
relatedArticles: [aws-iam-advanced, aws-rds-aurora, aws-s3-basics, cryptography-secrets]
---

Mã hoá trên AWS dễ bật tới mức nhiều đội tưởng đã xong: một ô đánh dấu "encrypted" trên RDS, một dòng cấu hình trên S3. Nhưng câu hỏi thật là ai được giải mã, khoá nằm ở đâu, mất quyền vào khoá thì dữ liệu còn đọc được không, và mật khẩu database của 20 service được thay thế thế nào mà không ai phải deploy lại lúc 2 giờ sáng. Bài này giải thích KMS và Secrets Manager từ bên trong, rồi áp dụng cho ShopNow với những sự cố đã thật sự xảy ra.

## 1. Tổng quan: KMS và Secrets Manager là gì và tại sao cần

Mục này trình bày yêu cầu bảo mật dữ liệu của ShopNow và hai dịch vụ giải quyết chúng.

### 1.1 Vấn đề cần giải quyết

Sau một đợt kiểm toán, ShopNow nhận ba yêu cầu:

- Dữ liệu nhạy cảm (số điện thoại, địa chỉ khách hàng, file hoá đơn) phải được mã hoá với khoá do công ty kiểm soát, và phải biết được ai đã giải mã khi nào.
- Không còn mật khẩu nằm trong biến môi trường của task definition, trong file cấu hình hay trong repository.
- Mật khẩu database phải được thay định kỳ.

Lần thử xoay vòng mật khẩu database đầu tiên, đội đổi mật khẩu trên Aurora, cập nhật secret, rồi deploy lại 12 service. Trong 20 phút deploy, các service chưa được deploy lại liên tục lỗi xác thực khi tạo kết nối mới. Cùng tuần, service xuất hoá đơn bắt đầu báo `ThrottlingException` từ KMS vào giờ cao điểm, vì nó gọi KMS mã hoá từng dòng dữ liệu.

### 1.2 KMS và Secrets Manager là gì

**AWS KMS** (Key Management Service) quản lý **khoá mã hoá**: tạo, lưu trong phần cứng bảo mật (HSM), kiểm soát ai được dùng khoá bằng **key policy**, ghi mọi lần dùng vào CloudTrail. Khoá chính **không bao giờ rời KMS**; bạn gửi dữ liệu nhỏ vào để mã hoá, hoặc xin KMS sinh **data key** để tự mã hoá dữ liệu lớn bên ngoài (envelope encryption). Gần như mọi dịch vụ AWS (S3, EBS, RDS, SQS, Secrets Manager) mã hoá dữ liệu bằng KMS.

**AWS Secrets Manager** lưu **secret** (mật khẩu, API key, chuỗi kết nối), mã hoá bằng KMS, có phiên bản và **xoay vòng tự động** (gọi một Lambda để đổi mật khẩu ở hệ thống đích rồi cập nhật secret). **Parameter Store** (thuộc Systems Manager) là lựa chọn đơn giản và rẻ hơn cho cấu hình và secret không cần xoay vòng tự động.

Phép so sánh: KMS là **ngân hàng giữ chìa khoá chủ**: bạn không bao giờ được cầm chìa chủ ra ngoài, nhưng có thể nhờ ngân hàng làm chìa con cho từng két (data key), và ngân hàng ghi sổ mỗi lần ai nhờ mở. Secrets Manager là **két sắt có lịch thay mã** tự động, mỗi lần thay vẫn giữ mã cũ một thời gian để người đang dùng không bị khoá ngoài.

### 1.3 Dùng để làm gì

- Mã hoá dữ liệu lưu trữ (S3, RDS, EBS, DynamoDB) với khoá do bạn kiểm soát và audit được.
- Mã hoá ở tầng ứng dụng cho trường nhạy cảm (số điện thoại, số tài khoản) trước khi ghi database.
- Lưu và phân phối mật khẩu database, API key của đối tác cho ứng dụng.
- Xoay vòng mật khẩu định kỳ không cần người làm tay.
- Chia sẻ dữ liệu mã hoá chéo account có kiểm soát (qua key policy).

### 1.4 Vì sao chọn cái nào (và khi nào không)

| Lựa chọn | Dùng cho | Ưu điểm | Nhược điểm |
|---|---|---|---|
| Khoá AWS managed (`aws/s3`, `aws/rds`) | Mã hoá mặc định của dịch vụ | Không quản lý, miễn phí phí khoá | Không sửa key policy, không chia sẻ chéo account |
| Khoá customer managed (KMS) | Dữ liệu cần kiểm soát truy cập và audit | Key policy riêng, xoay vòng, tắt hoặc xoá khoá được | Phí theo khoá và theo request, phải quản lý policy |
| Secrets Manager | Mật khẩu cần xoay vòng | Xoay vòng tích hợp (RDS), phiên bản, chia sẻ chéo account | Phí theo secret mỗi tháng và theo API call |
| Parameter Store (SecureString) | Cấu hình, secret ít đổi | Tier chuẩn miễn phí, đơn giản | Không xoay vòng tích hợp, giới hạn thông lượng thấp hơn |
| CloudHSM | Yêu cầu tuân thủ khoá trên HSM riêng | Toàn quyền HSM | Đắt, tự vận hành nhiều |

Khi nào **không** cần khoá customer managed: dữ liệu ít nhạy cảm mà mã hoá mặc định (khoá AWS managed hoặc SSE-S3) đã đáp ứng yêu cầu. Khi nào **không** dùng Secrets Manager: cấu hình không bí mật (URL, cờ tính năng) nên ở Parameter Store hoặc file cấu hình.

### 1.5 Bài viết này đi qua những gì

- Cơ chế KMS: loại khoá, key policy, envelope encryption, encryption context, xoay vòng khoá, hạn mức.
- Cơ chế Secrets Manager: phiên bản, staging label, quy trình xoay vòng bốn bước, hai chiến lược.
- Thực hành: khoá customer managed với key policy, mã hoá trường nhạy cảm bằng AWS Encryption SDK, S3 Bucket Key, đọc secret từ Spring Boot có cache, xoay vòng mật khẩu Aurora không mất kết nối.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| KMS key | Khoá chính trong KMS, không rời KMS | `alias/shopnow-pii` |
| Key policy | Resource policy bắt buộc của mỗi khoá | Cho role catalog dùng `kms:Decrypt` |
| Grant | Quyền tạm thời, uỷ quyền cho dịch vụ dùng khoá | EBS dùng khoá khi gắn ổ |
| Data key | Khoá dữ liệu do KMS sinh, dùng mã hoá ngoài KMS | AES-256 cho một file |
| Envelope encryption | Mã hoá dữ liệu bằng data key, mã hoá data key bằng KMS key | Lưu data key đã mã hoá cạnh dữ liệu |
| Encryption context | Cặp khoá-giá trị gắn vào phép mã hoá, phải khớp khi giải mã | `{"tenant":"shopnow","table":"customers"}` |
| Key rotation | Thay vật liệu khoá định kỳ, giữ vật liệu cũ để giải mã | Mặc định mỗi năm |
| Secret | Giá trị bí mật trong Secrets Manager, có phiên bản | `prod/order-service/db` |
| Staging label | Nhãn chỉ phiên bản: `AWSCURRENT`, `AWSPENDING`, `AWSPREVIOUS` | Phiên bản đang dùng |
| Rotation Lambda | Hàm thực hiện đổi secret ở hệ thống đích | Đổi mật khẩu PostgreSQL |

Mô hình tư duy: **ai giữ khoá và ai được dùng khoá là hai câu hỏi khác nhau**. KMS giữ khoá, key policy (cộng IAM) quyết định ai được dùng. Dữ liệu mã hoá chỉ an toàn bằng mức chặt của key policy: một key policy cho phép cả account dùng khoá thì mã hoá chỉ bảo vệ khỏi người ngoài account.

## 3. Cơ chế hoạt động

Mục này đi qua cách KMS kiểm soát và thực hiện mã hoá, rồi tới cách Secrets Manager xoay vòng secret.

### 3.1 Loại khoá và key policy

Ba loại khoá:

1. **AWS owned:** AWS dùng nội bộ, bạn không thấy.
2. **AWS managed** (`aws/s3`, `aws/rds`...): tạo tự động khi bạn bật mã hoá cho dịch vụ, key policy do AWS đặt, xoay vòng tự động mỗi năm.
3. **Customer managed:** bạn tạo, viết key policy, bật xoay vòng, tắt hoặc lên lịch xoá (chờ 7–30 ngày).

Mỗi khoá **bắt buộc** có key policy. Key policy mặc định có statement cho phép principal `arn:aws:iam::<account>:root`, nghĩa là **cho phép IAM policy của account quyết định** ai dùng khoá. Nếu key policy không có statement đó, IAM policy cho phép `kms:Decrypt` cũng vô tác dụng: key policy là lớp quyết định cuối cùng của khoá. Chia sẻ chéo account cần cả key policy cho phép account kia và IAM policy ở account kia.

**Hệ quả thực tế:** với dữ liệu nhạy cảm, viết key policy liệt kê rõ role được dùng khoá và tách quyền quản trị khoá (`kms:Create*`, `kms:PutKeyPolicy`, `kms:ScheduleKeyDeletion`) khỏi quyền sử dụng (`kms:Encrypt`, `kms:Decrypt`, `kms:GenerateDataKey`).

### 3.2 Envelope encryption

API `Encrypt` của KMS chỉ nhận tối đa 4 KB dữ liệu, và mỗi lần gọi là một request mạng có giới hạn tốc độ. Mã hoá dữ liệu lớn hoặc nhiều dùng **envelope encryption**:

1. Ứng dụng gọi `GenerateDataKey` với KMS key; KMS trả về data key ở **hai dạng**: bản rõ (plaintext) và bản đã mã hoá bằng KMS key.
2. Ứng dụng dùng bản rõ mã hoá dữ liệu cục bộ (AES-GCM), rồi **xoá bản rõ khỏi bộ nhớ**.
3. Lưu dữ liệu đã mã hoá cùng **data key đã mã hoá** (thường đặt ở đầu file hoặc cột bên cạnh).
4. Khi đọc: gửi data key đã mã hoá tới KMS `Decrypt` (KMS kiểm tra quyền), nhận lại bản rõ, giải mã dữ liệu cục bộ.

Sơ đồ dưới đi qua việc mã hoá một file hoá đơn:

```flow
title: Envelope encryption: KMS chỉ mã hoá data key, dữ liệu được mã hoá cục bộ
actors: Service hoá đơn, AWS KMS, S3
Service hoá đơn -> AWS KMS: GenerateDataKey(alias/shopnow-invoices, context invoiceId=INV-77) | Kiểm tra key policy và IAM.
AWS KMS --> Service hoá đơn: data key bản rõ + data key đã mã hoá | Khoá chính không rời KMS.
Service hoá đơn -> Service hoá đơn: mã hoá PDF 2 MB bằng AES-GCM với bản rõ, xoá bản rõ khỏi bộ nhớ
Service hoá đơn -> S3: PutObject: PDF đã mã hoá + data key đã mã hoá trong metadata
note: Đọc lại
Service hoá đơn -> S3: GetObject
Service hoá đơn -> AWS KMS: Decrypt(data key đã mã hoá, context invoiceId=INV-77) | Context sai thì từ chối.
AWS KMS --> Service hoá đơn: data key bản rõ | CloudTrail ghi lại ai giải mã, khi nào.
Service hoá đơn -> Service hoá đơn: giải mã PDF cục bộ
```

Ba lợi ích: dữ liệu lớn không đi qua KMS; mỗi object (hoặc nhóm object) có data key riêng, lộ một data key chỉ lộ phần đó; muốn thu hồi quyền đọc thì chỉ cần thu hồi quyền `Decrypt` trên KMS key. Các dịch vụ AWS (S3 SSE-KMS, EBS, RDS) đều làm đúng mẫu này bên trong.

**Hệ quả thực tế:** không bao giờ gọi `Encrypt`/`Decrypt` của KMS cho từng bản ghi trong vòng lặp; dùng data key và thư viện có cache data key (mục 4.3).

### 3.3 Encryption context

**Encryption context** là cặp khoá-giá trị không bí mật gắn vào phép mã hoá (dữ liệu xác thực bổ sung). Khi giải mã phải cung cấp đúng context, nếu không KMS từ chối. Hai công dụng:

- **Ràng buộc ngữ cảnh:** data key của hoá đơn `INV-77` không thể bị dùng để giải mã sau khi bị chép sang bản ghi khác với context khác.
- **Audit và điều kiện quyền:** context xuất hiện trong CloudTrail (biết được bản ghi nào bị giải mã) và dùng được trong điều kiện của key policy (`kms:EncryptionContext:tenant`), ví dụ role của tenant A chỉ giải mã được dữ liệu có context `tenant=A`.

**Hệ quả thực tế:** luôn dùng encryption context có ý nghĩa nghiệp vụ; không đặt dữ liệu bí mật vào context vì nó được ghi rõ trong log.

### 3.4 Xoay vòng khoá, xoá khoá và hạn mức

- **Xoay vòng tự động** của khoá customer managed: KMS sinh vật liệu khoá mới theo chu kỳ (mặc định mỗi năm, cấu hình được trong khoảng 90 tới 2.560 ngày), dùng nó cho mã hoá mới, **giữ** mọi vật liệu cũ để giải mã dữ liệu cũ. ARN và alias không đổi, ứng dụng không phải làm gì.
- **Xoá khoá** chỉ được lên lịch với thời gian chờ 7–30 ngày; xoá xong thì mọi dữ liệu mã hoá bằng khoá đó **không bao giờ đọc lại được**. Trong thời gian chờ có thể huỷ. Tắt khoá (disable) là cách an toàn để thử xem ai còn dùng nó.
- **Hạn mức request:** các thao tác mã hoá của mọi khoá trong một account và Region dùng chung một hạn mức số request mỗi giây (vài nghìn tới vài chục nghìn tuỳ Region; xin tăng được). Vượt thì `ThrottlingException`. S3 SSE-KMS gọi KMS cho mỗi object nếu không bật **S3 Bucket Key**.

**Hệ quả thực tế:** cảnh báo trên sự kiện `ScheduleKeyDeletion` và `DisableKey`; theo dõi số request KMS theo nguồn; bật Bucket Key cho bucket SSE-KMS có nhiều object.

### 3.5 Secrets Manager: phiên bản và xoay vòng bốn bước

Mỗi secret có nhiều phiên bản, phân biệt bằng staging label: `AWSCURRENT` (đang dùng), `AWSPENDING` (đang xoay vòng), `AWSPREVIOUS` (phiên bản trước). `GetSecretValue` mặc định trả `AWSCURRENT`.

Xoay vòng gọi rotation Lambda bốn lần, mỗi lần một bước:

1. **createSecret:** sinh mật khẩu mới, lưu làm phiên bản `AWSPENDING`.
2. **setSecret:** đổi mật khẩu ở hệ thống đích (PostgreSQL `ALTER ROLE ... PASSWORD`).
3. **testSecret:** đăng nhập thử bằng phiên bản `AWSPENDING`.
4. **finishSecret:** chuyển nhãn `AWSCURRENT` sang phiên bản mới; phiên bản cũ nhận `AWSPREVIOUS`.

Hai chiến lược, khác nhau ở khoảng thời gian mật khẩu cũ còn dùng được:

- **Single user:** đổi mật khẩu của chính user đang dùng. Từ bước 2 tới khi ứng dụng lấy secret mới, kết nối **mới** bằng mật khẩu cũ thất bại. Kết nối đang mở thường vẫn sống (PostgreSQL không ngắt phiên đang mở khi đổi mật khẩu).
- **Alternating users:** hai user (`order_svc_a`, `order_svc_b`) có cùng quyền; mỗi lần xoay vòng đổi mật khẩu của user **không** đang dùng rồi chuyển secret sang user đó. Mật khẩu cũ vẫn hợp lệ trong suốt một chu kỳ, ứng dụng không bao giờ bị lỗi xác thực.

```flow
title: Xoay vòng kiểu alternating users: ứng dụng không bao giờ cầm mật khẩu đã bị đổi
actors: Secrets Manager, Rotation Lambda, Aurora PostgreSQL, Service order (cache 1 giờ)
Service order (cache 1 giờ) -> Aurora PostgreSQL: kết nối bằng order_svc_a (AWSCURRENT)
Secrets Manager -> Rotation Lambda: createSecret: phiên bản AWSPENDING trỏ order_svc_b, mật khẩu mới
Rotation Lambda -> Aurora PostgreSQL: setSecret: ALTER ROLE order_svc_b PASSWORD mới | User a không bị đụng tới.
Rotation Lambda -> Aurora PostgreSQL: testSecret: đăng nhập thử bằng order_svc_b
Rotation Lambda -> Secrets Manager: finishSecret: AWSCURRENT chuyển sang phiên bản user b
Service order (cache 1 giờ) -> Aurora PostgreSQL: vẫn tạo kết nối mới bằng order_svc_a từ cache | Vẫn hợp lệ: không lỗi.
Service order (cache 1 giờ) -> Secrets Manager: hết hạn cache: GetSecretValue | Nhận user b.
Service order (cache 1 giờ) -> Aurora PostgreSQL: kết nối mới bằng order_svc_b
note: Lần xoay vòng sau sẽ đổi mật khẩu của user a, lúc đó không còn ai dùng user a
```

Với Aurora và RDS, tính năng **mật khẩu chủ do Secrets Manager quản lý** (`manage_master_user_password`, bài 2.3) tự tạo secret và xoay vòng cho user chủ (mặc định mỗi 7 ngày) mà không cần tự viết Lambda; với user của ứng dụng, AWS cung cấp mẫu rotation Lambda cho cả hai chiến lược.

**Hệ quả thực tế:** chọn alternating users cho user của ứng dụng chạy liên tục; single user chỉ khi ứng dụng làm mới secret và tạo kết nối lại khi lỗi xác thực.

### 3.6 Secret tới ứng dụng bằng đường nào

Ba cách, khác nhau ở thời điểm ứng dụng thấy giá trị mới:

1. **ECS inject vào biến môi trường** (`secrets` trong task definition): execution role lấy secret khi **khởi động task**; task đang chạy không thấy giá trị mới cho tới khi được thay. Đơn giản, nhưng xoay vòng cần deploy lại (hoặc dùng alternating users với chu kỳ dài hơn vòng đời task).
2. **Ứng dụng đọc khi khởi động** (Spring Cloud AWS `spring.config.import`): như trên nhưng kiểm soát trong code; có thể thêm làm mới định kỳ.
3. **Ứng dụng đọc khi cần, có cache** (caching client, JDBC driver của Secrets Manager): giá trị mới được thấy sau khi cache hết hạn; JDBC driver tự lấy lại secret khi đăng nhập thất bại.

Biến môi trường có rủi ro riêng: dễ bị ghi vào log (in toàn bộ môi trường khi debug, crash report), và hiện trong một số công cụ quan sát.

**Hệ quả thực tế:** với mật khẩu database, cách 3 (JDBC driver của Secrets Manager hoặc IAM authentication) cho xoay vòng không cần deploy; với API key của đối tác ít đổi, cách 1 là đủ.

## 4. Sử dụng trong thực tế

Mục này hiện thực mã hoá và quản lý secret cho ShopNow.

### 4.1 Khoá customer managed cho dữ liệu cá nhân

```hcl
resource "aws_kms_key" "pii" {
  description             = "Mã hoá dữ liệu cá nhân của khách hàng"
  enable_key_rotation     = true
  rotation_period_in_days = 365
  deletion_window_in_days = 30
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      { Sid = "AccountAdminsManageKey", Effect = "Allow",
        Principal = { AWS = "arn:aws:iam::222233334444:role/security-admin" },
        Action = ["kms:Create*", "kms:Describe*", "kms:Enable*", "kms:List*", "kms:Put*", "kms:Update*",
                  "kms:Revoke*", "kms:Disable*", "kms:Get*", "kms:Delete*", "kms:ScheduleKeyDeletion",
                  "kms:CancelKeyDeletion", "kms:TagResource"],
        Resource = "*" },
      { Sid = "ServicesUseKeyWithContext", Effect = "Allow",
        Principal = { AWS = ["arn:aws:iam::222233334444:role/customer-task-role",
                             "arn:aws:iam::222233334444:role/order-task-role"] },
        Action = ["kms:Decrypt", "kms:GenerateDataKey"],
        Resource = "*",
        Condition = { StringEquals = { "kms:EncryptionContext:app" = "shopnow" } } }
    ]
  })
}

resource "aws_kms_alias" "pii" {
  name          = "alias/shopnow-pii"
  target_key_id = aws_kms_key.pii.key_id
}
```

Các quyết định: không có statement cho phép `root` của account, nên chỉ hai role được liệt kê dùng được khoá dù ai có IAM policy rộng tới đâu; quản trị khoá và dùng khoá tách cho hai nhóm khác nhau; điều kiện encryption context bắt buộc. Cái giá: key policy chặt sai thì có thể tự khoá mình khỏi khoá (không ai sửa được policy); AWS Support có quy trình khôi phục nhưng chậm, nên luôn giữ một role quản trị trong statement đầu và kiểm tra bằng `kms:GetKeyPolicy` sau mỗi thay đổi.

### 4.2 Mã hoá trường nhạy cảm bằng AWS Encryption SDK

AWS Encryption SDK cho Java thực hiện envelope encryption, định dạng dữ liệu tự mô tả và cache data key:

```java
@Component
public class PiiCipher {
    private final AwsCrypto crypto = AwsCrypto.builder()
        .withCommitmentPolicy(CommitmentPolicy.RequireEncryptRequireDecrypt).build();
    private final CryptoMaterialsManager cmm;

    public PiiCipher(@Value("${shopnow.kms.pii-key-arn}") String keyArn) {
        KmsMasterKeyProvider provider = KmsMasterKeyProvider.builder().buildStrict(keyArn);
        CryptoMaterialsCache cache = new LocalCryptoMaterialsCache(1_000);
        this.cmm = CachingCryptoMaterialsManager.newBuilder()
            .withMasterKeyProvider(provider)
            .withCache(cache)
            .withMaxAge(5, TimeUnit.MINUTES)                // dùng lại một data key tối đa 5 phút
            .withMessageUseLimit(10_000)                    // hoặc tối đa 10.000 lần mã hoá
            .build();
    }

    public byte[] encrypt(String plaintext, String table) {
        return crypto.encryptData(cmm, plaintext.getBytes(StandardCharsets.UTF_8),
            Map.of("app", "shopnow", "table", table)).getResult();
    }

    public String decrypt(byte[] ciphertext, String table) {
        CryptoResult<byte[], ?> result = crypto.decryptData(cmm, ciphertext);
        if (!"shopnow".equals(result.getEncryptionContext().get("app"))
            || !table.equals(result.getEncryptionContext().get("table")))
            throw new SecurityException("Encryption context không khớp");
        return new String(result.getResult(), StandardCharsets.UTF_8);
    }
}
```

Cache data key là quyết định quan trọng nhất: không có cache, mỗi bản ghi một lần gọi KMS (sự cố ở mục 1.1); có cache, một data key được dùng cho nhiều bản ghi trong 5 phút, số lần gọi KMS giảm hàng nghìn lần. Đánh đổi: nhiều bản ghi chung một data key (giới hạn bằng `MaxAge` và `MessageUseLimit`). Kiểm tra context khi giải mã vì Encryption SDK không tự đối chiếu context mong đợi. Tra cứu theo số điện thoại không làm được trên cột đã mã hoá; ShopNow thêm cột băm có khoá (HMAC) của số điện thoại để tra cứu khớp chính xác.

### 4.3 S3 SSE-KMS với Bucket Key

```hcl
resource "aws_s3_bucket_server_side_encryption_configuration" "invoices" {
  bucket = aws_s3_bucket.invoices.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm     = "aws:kms"
      kms_master_key_id = aws_kms_key.invoices.arn
    }
    bucket_key_enabled = true     # S3 dùng khoá trung gian ở mức bucket, giảm mạnh số lần gọi KMS
  }
}
```

Với Bucket Key, S3 xin KMS một khoá trung gian có thời hạn và dùng nó sinh data key cho nhiều object, thay vì gọi KMS cho từng object; AWS công bố mức giảm request KMS tới 99%. Đánh đổi: CloudTrail ghi sự kiện KMS ở mức bucket thay vì từng object, và encryption context là ARN của bucket thay vì ARN object; nếu key policy có điều kiện theo ARN object thì phải sửa. Kiểm chứng: số request KMS trong Cost Explorer (usage type `KMS-Requests`) trước và sau khi bật.

### 4.4 Đọc secret trong Spring Boot

Cấu hình không bí mật lấy từ Parameter Store, mật khẩu từ Secrets Manager, qua Spring Cloud AWS:

```yaml
spring:
  config:
    import:
      - "aws-parameterstore:/shopnow/prod/order-service/"
      - "aws-secretsmanager:prod/order-service/partner-api"
```

Thuộc tính trong `/shopnow/prod/order-service/` trở thành property Spring (`/shopnow/prod/order-service/payment.timeout` thành `payment.timeout`); secret JSON được trải thành các property theo khoá. Với mật khẩu database, ShopNow dùng **JDBC driver của Secrets Manager** để không phải lấy mật khẩu lúc khởi động:

```yaml
spring:
  datasource:
    url: jdbc-secretsmanager:postgresql://shopnow-prod.cluster-xxxx.ap-southeast-1.rds.amazonaws.com:5432/shopnow
    username: prod/order-service/db          # tên secret thay cho username
    driver-class-name: com.amazonaws.secretsmanager.sql.AWSSecretsManagerPostgreSQLDriver
```

Driver lấy secret qua caching client (mặc định cache khoảng 1 giờ), và khi đăng nhập thất bại vì mật khẩu đã đổi thì tự lấy secret mới rồi thử lại. Có thể kết hợp với AWS Advanced JDBC Wrapper (bài 2.3) qua plugin secrets manager của wrapper. Task role cần `secretsmanager:GetSecretValue` trên đúng ARN secret và `kms:Decrypt` trên khoá mã hoá secret nếu là khoá customer managed.

### 4.5 Bật xoay vòng mật khẩu ứng dụng

```hcl
resource "aws_secretsmanager_secret" "order_db" {
  name       = "prod/order-service/db"
  kms_key_id = aws_kms_key.secrets.arn
}

resource "aws_secretsmanager_secret_rotation" "order_db" {
  secret_id           = aws_secretsmanager_secret.order_db.id
  rotation_lambda_arn = aws_serverlessapplicationrepository_cloudformation_stack.pg_alternating.outputs["RotationLambdaARN"]
  rotation_rules { automatically_after_days = 30 }
}
```

Rotation Lambda lấy từ mẫu của AWS cho PostgreSQL kiểu alternating users (triển khai qua Serverless Application Repository); Lambda chạy trong VPC, cần Security Group được Aurora cho phép, và cần đường tới endpoint Secrets Manager (interface endpoint hoặc NAT). Secret ban đầu chứa cả thông tin của user quản trị (secret riêng) để Lambda có quyền `ALTER ROLE`. Trước khi bật trên production: chạy `aws secretsmanager rotate-secret` trên staging trong lúc load test, xác nhận không có lỗi xác thực, và xác nhận ứng dụng chuyển sang user mới sau khi cache hết hạn (log PostgreSQL theo user).

### 4.6 Theo dõi việc dùng khoá và secret

Ba truy vấn CloudTrail (qua Athena hoặc CloudTrail Lake) ShopNow chạy hằng tuần:

- Ai đã `Decrypt` bằng `alias/shopnow-pii` ngoài hai role được phép (phải bằng 0 nhờ key policy, nhưng truy vấn xác nhận).
- Secret nào được đọc bởi principal lạ, hoặc không được đọc trong 90 ngày (ứng viên xoá).
- Sự kiện `ScheduleKeyDeletion`, `DisableKey`, `PutKeyPolicy`, `DeleteSecret`: phải khớp với thay đổi đã duyệt.

Cảnh báo theo thời gian thực bằng EventBridge cho `ScheduleKeyDeletion` và `DisableKey` của mọi khoá, vì đó là thao tác có thể làm mất dữ liệu vĩnh viễn sau 7 ngày nếu không ai để ý. Cảnh báo gửi tới cả kênh của đội bảo mật lẫn chủ sở hữu khoá (theo tag `owner`), kèm hướng dẫn huỷ lịch xoá bằng `aws kms cancel-key-deletion` nếu thao tác không nằm trong kế hoạch, để người nhận có thể hành động ngay mà không phải tra cứu. Mỗi quý, đội chạy thử cảnh báo này trên account sandbox.

### 4.7 Chia sẻ dữ liệu mã hoá chéo account

Bucket xuất dữ liệu của account production mã hoá bằng khoá customer managed; account analytics đọc qua role `export-reader` (bài 3.1). Ngoài bucket policy và trust policy, key policy phải cho phép:

```json
{
  "Sid": "AllowAnalyticsReaderDecrypt",
  "Effect": "Allow",
  "Principal": { "AWS": "arn:aws:iam::222233334444:role/export-reader" },
  "Action": "kms:Decrypt",
  "Resource": "*",
  "Condition": { "StringEquals": { "kms:ViaService": "s3.ap-southeast-1.amazonaws.com" } }
}
```

Điều kiện `kms:ViaService` giới hạn khoá chỉ được dùng **thông qua S3**, nên role không giải mã trực tiếp dữ liệu khác bằng khoá này. Đây là mẫu chung: khoá phục vụ một dịch vụ thì key policy nên giới hạn theo dịch vụ đó.

### 4.8 Mã hoá dữ liệu cá nhân đang có mà không dừng hệ thống

Bảng `customers` có 3 triệu số điện thoại ở dạng bản rõ. ShopNow chuyển sang cột mã hoá theo các bước, mỗi bước deploy riêng:

1. Thêm cột `phone_enc bytea` và `phone_hmac bytea` (cho tra cứu); code mới **ghi cả hai** dạng, vẫn **đọc** cột cũ.
2. Job nạp lại chạy theo lô 1.000 bản ghi, mã hoá số điện thoại cũ vào cột mới; dùng cache data key (mục 4.2) để không bị throttle; ghi lại id lô đã xong để chạy tiếp được nếu dừng giữa chừng.
3. Đọc so sánh: một phần request giải mã `phone_enc` và so với cột cũ; metric số bản ghi khác nhau phải về 0.
4. Chuyển đọc sang cột mã hoá; sau một thời gian ổn định, ghi `NULL` vào cột cũ rồi xoá cột trong một migration riêng.

Hai điểm dễ sót: bản sao lưu và snapshot cũ vẫn chứa số điện thoại bản rõ tới khi hết hạn giữ, cần ghi rõ trong báo cáo kiểm toán; và log, bản xuất dữ liệu, môi trường staging được nạp từ production cũng phải được rà soát. Mã hoá một cột chỉ có ý nghĩa khi mọi bản sao khác của cột đó cũng được xử lý.

### 4.9 Kiểm thử mà không gọi KMS thật

Test đơn vị và tích hợp của `PiiCipher` không nên phụ thuộc account AWS. AWS Encryption SDK cho phép thay KMS bằng một **raw keyring** (khoá AES cục bộ sinh trong test), giữ nguyên định dạng dữ liệu và kiểm tra encryption context:

```java
@Test
void decrypt_rejects_wrong_context() {
    byte[] testKey = new byte[32];
    new SecureRandom().nextBytes(testKey);
    JceMasterKey local = JceMasterKey.getInstance(new SecretKeySpec(testKey, "AES"), "test", "pii", "AES/GCM/NoPadding");
    PiiCipher cipher = new PiiCipher(local);                         // constructor dành cho test

    byte[] enc = cipher.encrypt("0901234567", "customers");
    assertThat(cipher.decrypt(enc, "customers")).isEqualTo("0901234567");
    assertThatThrownBy(() -> cipher.decrypt(enc, "orders")).isInstanceOf(SecurityException.class);
}
```

Test xác nhận ba điều: giải mã ra đúng dữ liệu, context sai bị từ chối, và hai lần mã hoá cùng dữ liệu cho hai kết quả khác nhau (không lộ dữ liệu trùng). Phần tích hợp với KMS thật (key policy, quyền của role, hạn mức) được kiểm bằng test khói trên staging: role của service mã hoá và giải mã một giá trị mẫu sau mỗi lần deploy hạ tầng, và một role không được phép phải nhận `AccessDenied`. Cách tách này giữ test nhanh mà vẫn bắt được lỗi cấu hình quyền trước production.

## 5. Bẫy thường gặp và sự cố

### 5.1 `ThrottlingException` từ KMS giờ cao điểm

- **Triệu chứng:** service xuất hoá đơn và service khách hàng cùng báo lỗi KMS throttling, kéo theo lỗi API; các service khác dùng KMS cũng bị ảnh hưởng.
- **Nguyên nhân:** gọi `Encrypt`/`Decrypt` cho từng bản ghi; SSE-KMS không bật Bucket Key với hàng triệu object nhỏ; hạn mức KMS dùng chung cả account và Region.
- **Phát hiện:** CloudWatch metric hạn mức KMS (qua Service Quotas), CloudTrail đếm request theo principal.
- **Khắc phục:** cache data key, bật Bucket Key, xin tăng hạn mức tạm thời.
- **Phòng ngừa:** envelope encryption với cache ngay từ thiết kế; cảnh báo khi dùng trên 70% hạn mức.

### 5.2 Xoay vòng làm lỗi xác thực hàng loạt

- **Triệu chứng:** sau mỗi lần xoay vòng, các service báo `password authentication failed` trong vài phút tới vài giờ.
- **Nguyên nhân:** chiến lược single user; ứng dụng giữ mật khẩu cũ (biến môi trường của ECS, hoặc cache dài) và tạo kết nối mới bằng nó.
- **Phát hiện:** log PostgreSQL lỗi xác thực trùng thời điểm `RotationSucceeded` trong CloudTrail.
- **Khắc phục:** deploy lại để lấy secret mới.
- **Phòng ngừa:** alternating users, hoặc JDBC driver của Secrets Manager tự lấy lại secret khi đăng nhập thất bại; diễn tập xoay vòng trên staging dưới tải.

### 5.3 Secret lộ qua log

- **Triệu chứng:** kiểm tra bảo mật tìm thấy mật khẩu database trong CloudWatch Logs.
- **Nguyên nhân:** một lần debug in toàn bộ biến môi trường khi khởi động; Spring Boot Actuator `/env` mở mà không che giá trị.
- **Phát hiện:** quét log tìm mẫu bí mật; CloudWatch Logs data protection policy.
- **Khắc phục:** xoay vòng secret ngay, xoá log chứa bí mật nếu chính sách cho phép.
- **Phòng ngừa:** không đặt secret trong biến môi trường khi có thể; tắt hoặc bảo vệ `/env`; bật data protection cho log group để che dữ liệu nhạy cảm.

### 5.4 Lên lịch xoá nhầm khoá

- **Triệu chứng:** sau một lần "dọn dẹp tài nguyên không dùng", 30 ngày sau dữ liệu sao lưu cũ không giải mã được.
- **Nguyên nhân:** một khoá trông như không dùng (không có request gần đây) thực ra mã hoá bản sao lưu dài hạn; xoá khoá làm dữ liệu mất vĩnh viễn.
- **Phát hiện:** cảnh báo `ScheduleKeyDeletion` (nếu có); thử khôi phục sao lưu thất bại.
- **Khắc phục:** chỉ cứu được nếu còn trong thời gian chờ (`CancelKeyDeletion`).
- **Phòng ngừa:** cảnh báo mọi `ScheduleKeyDeletion`; tắt khoá vài tuần trước khi xoá để lộ ra ai còn cần; tag khoá theo dữ liệu nó bảo vệ; SCP chỉ cho nhóm bảo mật xoá khoá.

### 5.5 `AccessDenied` dù IAM policy đúng

- **Triệu chứng:** role có `kms:Decrypt` trong IAM policy nhưng vẫn bị từ chối khi đọc object SSE-KMS hay secret.
- **Nguyên nhân:** key policy không có statement cho phép IAM của account (không có `root`) và không liệt kê role; hoặc điều kiện encryption context không khớp; hoặc thiếu `kms:ViaService` đúng dịch vụ.
- **Phát hiện:** CloudTrail sự kiện KMS bị từ chối, xem `errorMessage` và context.
- **Khắc phục:** thêm role vào key policy hoặc thêm statement uỷ quyền cho IAM.
- **Phòng ngừa:** checklist cấp quyền dữ liệu mã hoá luôn gồm key policy; test khói đọc dữ liệu thật sau mỗi thay đổi quyền.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Khoá AWS managed hay customer managed | Customer managed cho dữ liệu nhạy cảm | Phí và công quản lý key policy |
| Mã hoá ở tầng lưu trữ hay tầng ứng dụng | Tầng lưu trữ luôn có; tầng ứng dụng cho trường nhạy cảm | Mất khả năng truy vấn, tìm kiếm trên cột mã hoá |
| Cache data key | Có, với giới hạn thời gian và số lần | Nhiều bản ghi chung data key |
| Secrets Manager hay Parameter Store | Secrets Manager khi cần xoay vòng | Phí mỗi secret |
| Single hay alternating users | Alternating cho ứng dụng chạy liên tục | Hai user database, phức tạp hơn |
| Secret qua biến môi trường hay đọc trong code | Đọc trong code có cache cho mật khẩu xoay vòng | Thêm phụ thuộc, thêm lời gọi API |

## 7. Vận hành production

| Tín hiệu | Cảnh báo khi |
|---|---|
| `ScheduleKeyDeletion`, `DisableKey` | Bất kỳ, ngay lập tức |
| `PutKeyPolicy`, sửa policy của secret | Không khớp thay đổi đã duyệt |
| KMS request so với hạn mức | > 70% |
| `RotationFailed` của Secrets Manager | Bất kỳ |
| Secret không được truy cập 90 ngày | Báo cáo tuần, xem xét xoá |
| Lỗi xác thực database | Tăng đột biến, đặc biệt quanh thời điểm xoay vòng |

**Checklist:** mã hoá lưu trữ bật cho mọi dịch vụ từ ngày đầu (không bật sau được với RDS đang chạy); khoá customer managed cho dữ liệu nhạy cảm, key policy tách quản trị và sử dụng, có encryption context; envelope encryption có cache, Bucket Key cho S3; mọi mật khẩu trong Secrets Manager, không trong biến môi trường hay repository; xoay vòng alternating users đã diễn tập dưới tải; cảnh báo xoá khoá; tài liệu liệt kê khoá nào bảo vệ dữ liệu nào.

## 8. Góc phỏng vấn

:::interview "KMS và envelope encryption hoạt động thế nào? Vì sao không mã hoá trực tiếp dữ liệu lớn bằng KMS?"
KMS giữ khoá chính trong HSM, không bao giờ cho ra ngoài; quyền dùng khoá do key policy (cộng IAM) quyết định, mọi lần dùng ghi vào CloudTrail. `Encrypt` chỉ nhận tối đa 4 KB và mỗi lần là một request có hạn mức dùng chung cả account. Envelope encryption: `GenerateDataKey` trả data key bản rõ và bản mã hoá; mã hoá dữ liệu cục bộ bằng bản rõ rồi xoá nó, lưu bản mã hoá cạnh dữ liệu; giải mã thì gửi bản mã hoá cho KMS `Decrypt`. Dữ liệu lớn không qua KMS, thu hồi quyền chỉ cần đổi key policy. Dùng encryption context để ràng buộc ngữ cảnh và audit; cache data key để không bị throttle.
:::

:::interview "Quản lý secret với Secrets Manager và xoay vòng mật khẩu database mà ứng dụng không mất kết nối thế nào?"
Secret có phiên bản với nhãn `AWSCURRENT`, `AWSPENDING`, `AWSPREVIOUS`; rotation Lambda chạy bốn bước create, set, test, finish. Single user đổi mật khẩu của user đang dùng, ứng dụng còn giữ mật khẩu cũ sẽ lỗi khi tạo kết nối mới; alternating users đổi mật khẩu của user không đang dùng rồi chuyển secret sang, mật khẩu cũ vẫn hợp lệ một chu kỳ. Ứng dụng đọc secret có cache (JDBC driver của Secrets Manager tự lấy lại khi đăng nhập thất bại), không dựa vào biến môi trường cố định lúc khởi động task. Diễn tập xoay vòng dưới tải; cảnh báo `RotationFailed`.
:::

## Key takeaways

- KMS giữ khoá, key policy quyết định ai dùng; tách quyền quản trị khỏi quyền sử dụng, dùng encryption context.
- Envelope encryption: data key mã hoá dữ liệu cục bộ, KMS chỉ mã hoá data key; cache data key để tránh throttling.
- Bật S3 Bucket Key với SSE-KMS; cảnh báo mọi `ScheduleKeyDeletion`, vì xoá khoá là mất dữ liệu vĩnh viễn.
- Mật khẩu trong Secrets Manager; xoay vòng kiểu alternating users và đọc secret có cache để không mất kết nối.
- Secret trong biến môi trường dễ lộ qua log và không cập nhật khi xoay vòng; diễn tập rotation dưới tải.
