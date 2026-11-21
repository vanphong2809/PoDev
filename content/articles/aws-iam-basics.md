---
id: art-aws-iam-basics
slug: aws-iam-basics
title: "IAM cơ bản: user, role, policy và cách ứng dụng Java lấy credential"
summary: "IAM quyết định ai được làm gì trên AWS: user, group, role, policy JSON, least privilege, credential tạm thời, chuỗi tìm credential của SDK Java, task role trên ECS, đọc lỗi AccessDenied và xử lý access key bị lộ."
topic: aws
subtopic: "IAM"
level: basic
readTimeMin: 22
tags: [aws, iam, role, policy, least-privilege, credentials, sdk]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-09, q-aws-10, q-aws-11]
relatedArticles: [aws-fundamentals, aws-s3-basics, aws-iam-advanced, security-fundamentals, aws-production-incidents]
---

Mọi lệnh gọi tới AWS, từ Console, CLI hay ứng dụng Java, đều đi qua IAM trước. IAM sai theo hướng quá chặt thì ứng dụng báo `AccessDenied` khó hiểu; sai theo hướng quá rộng thì một access key bị lộ đủ để kẻ xấu xoá dữ liệu hoặc chạy máy đào tiền ảo trên hoá đơn của bạn. Bài này giải thích IAM từ góc nhìn lập trình viên: quyền được mô tả và đánh giá thế nào, và ứng dụng nên lấy credential ra sao để không bao giờ phải lưu access key.

## 1. Tổng quan: IAM là gì và tại sao cần

Mục này trình bày các sai lầm IAM điển hình của một đội mới lên AWS và IAM thay đổi chúng thế nào.

### 1.1 Vấn đề cần giải quyết

Khi ShopNow mới lên AWS, đội tạo một IAM user tên `shopnow-app` với quyền `AdministratorAccess`, sinh access key và dán vào `application.yml`. Cả 6 lập trình viên dùng chung một user khác cũng có quyền admin để đăng nhập Console. Mọi thứ "chạy được".

Ba tháng sau, một lập trình viên đẩy nhầm `application.yml` lên một repository GitHub công khai. Trong vòng chưa tới một giờ, công cụ quét tự động của kẻ xấu tìm thấy key, tạo hàng chục máy ảo GPU ở nhiều Region để đào tiền ảo. Hoá đơn ngày hôm đó vượt chi phí cả năm. Khi điều tra, CloudTrail chỉ cho thấy "user `shopnow-app`" và "user dùng chung" đã làm mọi việc: không biết ai là ai.

### 1.2 IAM là gì

**IAM** (Identity and Access Management) là dịch vụ quản lý **ai** (danh tính) được làm **gì** (hành động) trên **tài nguyên nào**, trong **điều kiện nào**. Danh tính có thể là người, ứng dụng, hoặc dịch vụ AWS khác. Quyền được viết thành **policy** dạng JSON. IAM là dịch vụ toàn cầu, không gắn với Region, và miễn phí.

Phép so sánh: IAM giống **hệ thống thẻ ra vào của một toà nhà**. Mỗi người có một thẻ (danh tính); thẻ được gán các tầng, phòng được vào (policy); khách đến làm việc ngắn hạn nhận thẻ tạm có hạn trong ngày (role với credential tạm thời). Cửa từ chối mặc định, chỉ mở khi thẻ được cho phép rõ ràng. Khác với toà nhà thật: IAM ghi lại **mọi** lần quẹt thẻ (CloudTrail), và một thẻ bị đánh rơi có thể được dùng từ bất kỳ đâu trên thế giới.

### 1.3 Dùng để làm gì

- Cho lập trình viên đăng nhập với quyền phù hợp vai trò, mỗi người một danh tính.
- Cho ứng dụng trên ECS, Lambda, EC2 gọi S3, SQS, DynamoDB mà không cần lưu bí mật.
- Giới hạn mỗi service chỉ chạm đúng tài nguyên của mình (catalog không đọc được bucket hoá đơn).
- Cho pipeline CI/CD deploy mà không có access key dài hạn (bài 3.5).
- Truy vết ai đã làm gì khi có sự cố.

### 1.4 Vì sao dùng role thay cho access key (và khi nào không tránh được)

| Cách cấp quyền | Credential | Rủi ro khi lộ | Hợp với |
|---|---|---|---|
| IAM user + access key | Dài hạn, tới khi bị xoá | Dùng được mãi từ bất kỳ đâu | Hạn chế tối đa; hệ thống ngoài AWS không hỗ trợ cách khác |
| IAM role | Tạm thời, tự hết hạn (thường 1 giờ) | Hết hạn nhanh, giới hạn theo phiên | Ứng dụng trên AWS, truy cập chéo account |
| IAM Identity Center (SSO) | Tạm thời qua đăng nhập | Như role | Con người: lập trình viên, vận hành |
| OIDC federation | Token ngắn hạn đổi lấy role | Như role | GitHub Actions, Kubernetes |

Khi nào **không** tránh được access key dài hạn: một hệ thống bên ngoài AWS (máy chủ của đối tác, công cụ cũ) không hỗ trợ federation. Khi đó key phải có quyền tối thiểu, được xoay vòng định kỳ, lưu trong trình quản lý secret và có cảnh báo khi dùng bất thường.

### 1.5 Bài viết này đi qua những gì

- Thuật ngữ: principal, policy, role, trust policy, credential tạm thời.
- Cơ chế: AWS đánh giá một request; cấu trúc policy; role và STS; chuỗi tìm credential của SDK Java; task role khác execution role.
- Thực hành: policy tối thiểu cho service catalog, role cho ECS bằng Terraform, đọc lỗi `AccessDenied`, xử lý access key bị lộ.
- Năm sự cố IAM hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Principal | Danh tính gửi request | User `an.nguyen`, role `catalog-task` |
| IAM user | Danh tính dài hạn, có thể có mật khẩu và access key | `ci-legacy` |
| IAM group | Nhóm user để gán policy chung | `developers` |
| IAM role | Danh tính được "đảm nhận" để nhận credential tạm thời | `catalog-task-role` |
| Policy | Tài liệu JSON mô tả quyền | Cho phép `s3:GetObject` trên một bucket |
| Trust policy | Policy của role nói **ai** được assume role đó | `ecs-tasks.amazonaws.com` |
| STS | Dịch vụ cấp credential tạm thời | `AssumeRole` |
| Access key | Cặp key id và secret dài hạn của user | `AKIA...` |
| Credential tạm thời | Access key + secret + session token, có hạn | Key id bắt đầu `ASIA...` |
| Least privilege | Chỉ cấp đúng quyền cần thiết | Đọc một prefix, không đọc cả bucket |

Mô hình tư duy: **mặc định là từ chối**. Một request chỉ thành công khi có ít nhất một policy cho phép rõ ràng và không có policy nào từ chối rõ ràng. Mọi lỗi `AccessDenied` đều trả lời một câu: thiếu Allow, hay có Deny?

## 3. Cơ chế hoạt động

Mục này đi qua cách AWS ra quyết định, cách viết quyền, và cách ứng dụng nhận credential.

### 3.1 AWS đánh giá một request

Khi service catalog gọi `s3:GetObject` lên `shopnow-images/products/1001.jpg`:

1. Request được ký bằng credential (chữ ký SigV4); AWS xác định principal là role `catalog-task-role`.
2. AWS gom mọi policy áp dụng: policy gắn với role (identity-based), policy của bucket (resource-based), và các lớp giới hạn khác nếu có (bài 3.1).
3. Nếu **bất kỳ** policy nào có `Deny` khớp với request: từ chối, dừng.
4. Nếu có ít nhất một `Allow` khớp: cho phép.
5. Không có gì khớp: từ chối (implicit deny).

Sơ đồ dưới cho thấy hai request của cùng một role, một được cho phép, một bị từ chối:

```flow
title: AWS đánh giá quyền: mặc định từ chối, Deny luôn thắng
actors: Service catalog (role), AWS IAM, S3
Service catalog (role) -> AWS IAM: s3:GetObject shopnow-images/products/1001.jpg | Request đã ký bằng credential tạm thời của role.
AWS IAM -> AWS IAM: có Deny khớp không? Không. Có Allow khớp không? Có (products/*)
AWS IAM -> S3: cho phép
S3 --> Service catalog (role): nội dung ảnh
Service catalog (role) -> AWS IAM: s3:GetObject shopnow-images/invoices/2026-11.pdf
AWS IAM -> AWS IAM: không có Allow nào khớp prefix invoices/ | Implicit deny.
AWS IAM -x Service catalog (role): AccessDenied | Thông báo lỗi cho biết thiếu identity-based policy cho phép.
```

**Hệ quả thực tế:** khi gặp `AccessDenied`, đừng thêm `"Action": "*"` để "cho chạy"; tìm đúng action và resource bị thiếu (mục 4.4).

### 3.2 Cấu trúc của một policy

Một policy gồm các **statement**, mỗi statement có:

- `Effect`: `Allow` hoặc `Deny`.
- `Action`: hành động theo dạng `dịch-vụ:Tên`, ví dụ `s3:GetObject`, `sqs:SendMessage`; có thể dùng `*` trong tên (`s3:Get*`).
- `Resource`: ARN của tài nguyên, ví dụ `arn:aws:s3:::shopnow-images/products/*`.
- `Condition` (tuỳ chọn): điều kiện như IP nguồn, tag, có dùng MFA, có dùng TLS.

Hai loại policy chính:

- **Identity-based:** gắn vào user, group, role; nói "danh tính này được làm gì". Có policy do AWS quản lý (ví dụ `AmazonS3ReadOnlyAccess`, thường rộng) và policy bạn tự viết.
- **Resource-based:** gắn vào tài nguyên (bucket policy, queue policy, key policy của KMS); nói "ai được làm gì với tài nguyên này", có phần `Principal`. Dùng để cho account khác hoặc dịch vụ khác truy cập.

Trong cùng một account, chỉ cần một trong hai loại cho phép; truy cập chéo account cần cả hai phía (bài 3.1).

**Hệ quả thực tế:** viết policy tự quản lý cho từng service, giới hạn `Resource` tới đúng bucket, prefix, hàng đợi; policy có sẵn của AWS tiện cho thử nghiệm nhưng thường quá rộng cho production.

### 3.3 Role và credential tạm thời

Một role có hai policy khác vai trò:

1. **Trust policy:** ai được assume role. Với role cho ECS task là dịch vụ `ecs-tasks.amazonaws.com`; với role cho người là các danh tính SSO; với role chéo account là account kia.
2. **Permission policy:** khi đã assume, được làm gì.

Khi một principal được phép, nó gọi STS `AssumeRole` (hoặc dịch vụ AWS gọi thay), nhận về **credential tạm thời** gồm access key id (bắt đầu `ASIA`), secret, **session token**, và thời điểm hết hạn (mặc định 1 giờ, cấu hình được tới thời lượng tối đa của role). Hết hạn thì phải lấy credential mới.

**Hệ quả thực tế:** credential tạm thời bị lộ chỉ dùng được tới khi hết hạn; đó là lý do role an toàn hơn access key dài hạn ngay cả khi có sự cố.

### 3.4 SDK Java tìm credential ở đâu

Khi bạn tạo `S3Client.builder().build()` không truyền credential, SDK v2 dùng `DefaultCredentialsProvider`, thử lần lượt các nguồn (theo tài liệu SDK, thứ tự rút gọn):

1. System property của Java (`aws.accessKeyId`, `aws.secretAccessKey`).
2. Biến môi trường (`AWS_ACCESS_KEY_ID`, `AWS_SECRET_ACCESS_KEY`, `AWS_SESSION_TOKEN`).
3. Web identity token (dùng trên Kubernetes với IRSA, hoặc OIDC).
4. File cấu hình chung `~/.aws/credentials` và `~/.aws/config` (gồm profile SSO trên máy dev).
5. Endpoint credential của container (ECS cung cấp qua biến `AWS_CONTAINER_CREDENTIALS_RELATIVE_URI`).
6. Instance profile của EC2 qua Instance Metadata Service (IMDS).

Nguồn đầu tiên tìm thấy thắng. SDK tự làm mới credential tạm thời trước khi hết hạn. Sơ đồ dưới cho thấy luồng trên ECS:

```flow
title: Task ECS lấy credential của task role, SDK tự làm mới trước khi hết hạn
actors: Ứng dụng Java (SDK), ECS agent (endpoint credential), STS, S3
Ứng dụng Java (SDK) -> Ứng dụng Java (SDK): không có biến môi trường key, không có file: thử nguồn container
Ứng dụng Java (SDK) -> ECS agent (endpoint credential): GET credential theo AWS_CONTAINER_CREDENTIALS_RELATIVE_URI
ECS agent (endpoint credential) -> STS: assume catalog-task-role thay cho task | Theo trust policy cho ecs-tasks.amazonaws.com.
STS --> ECS agent (endpoint credential): credential tạm thời, hết hạn sau khoảng 1 giờ
ECS agent (endpoint credential) --> Ứng dụng Java (SDK): ASIA... + secret + session token
Ứng dụng Java (SDK) -> S3: GetObject ký SigV4 bằng credential tạm thời
S3 --> Ứng dụng Java (SDK): object
Ứng dụng Java (SDK) -> ECS agent (endpoint credential): gần hết hạn: lấy credential mới | Ứng dụng không phải làm gì.
```

**Hệ quả thực tế:** cùng một đoạn code chạy trên máy dev (profile SSO), trên ECS (task role), trên EC2 (instance profile) mà không đổi gì. Ngược lại, nếu có biến môi trường access key cũ còn sót, nó thắng mọi nguồn phía sau và ứng dụng dùng nhầm danh tính (sự cố 5.4).

### 3.5 Task role và task execution role trên ECS

ECS có **hai** role khác nhau, và nhầm chúng là lỗi phổ biến nhất của người mới:

- **Task execution role:** ECS agent dùng để **chuẩn bị** chạy task: kéo image từ ECR, ghi log vào CloudWatch Logs, lấy secret từ Secrets Manager để đưa vào biến môi trường.
- **Task role:** **code của bạn** dùng khi gọi AWS (S3, SQS, DynamoDB).

Lỗi kéo image hay ghi log là do execution role; ứng dụng báo `AccessDenied` khi gọi S3 là do task role.

**Hệ quả thực tế:** mỗi service có task role riêng với quyền riêng; execution role có thể dùng chung nhưng chỉ có quyền ECR, Logs và đúng các secret cần đưa vào.

## 4. Sử dụng trong thực tế

Mục này cấp quyền cho service catalog của ShopNow theo least privilege và xử lý các tình huống thường gặp.

### 4.1 Policy tối thiểu cho service catalog

Service catalog cần: đọc ảnh trong `shopnow-images/products/`, ghi thumbnail vào `shopnow-images/thumbnails/`, gửi message vào hàng đợi `product-events`. Policy chỉ cấp đúng vậy:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "ReadProductImages",
      "Effect": "Allow",
      "Action": ["s3:GetObject"],
      "Resource": "arn:aws:s3:::shopnow-images/products/*"
    },
    {
      "Sid": "WriteThumbnails",
      "Effect": "Allow",
      "Action": ["s3:PutObject"],
      "Resource": "arn:aws:s3:::shopnow-images/thumbnails/*"
    },
    {
      "Sid": "PublishProductEvents",
      "Effect": "Allow",
      "Action": ["sqs:SendMessage"],
      "Resource": "arn:aws:sqs:ap-southeast-1:111122223333:product-events"
    }
  ]
}
```

Các quyết định: tách `GetObject` và `PutObject` theo prefix để catalog không ghi đè được ảnh gốc; không cấp `s3:ListBucket` vì service đọc theo key đã biết (lưu ý: không có `ListBucket`, đọc key không tồn tại trả `403 AccessDenied` thay vì `404`, điều này làm nhiều người tưởng lỗi quyền); ARN hàng đợi ghi đủ Region và account. `Sid` giúp đọc policy và đọc log dễ hơn.

### 4.2 Role cho ECS task bằng Terraform

```hcl
data "aws_iam_policy_document" "ecs_tasks_trust" {
  statement {
    actions = ["sts:AssumeRole"]
    principals {
      type        = "Service"
      identifiers = ["ecs-tasks.amazonaws.com"]
    }
  }
}

resource "aws_iam_role" "catalog_task" {
  name               = "catalog-task-role"
  assume_role_policy = data.aws_iam_policy_document.ecs_tasks_trust.json
}

resource "aws_iam_role_policy" "catalog_task" {
  role   = aws_iam_role.catalog_task.id
  policy = file("${path.module}/policies/catalog-task.json")   # policy ở mục 4.1
}

# Trong task definition: task_role_arn = aws_iam_role.catalog_task.arn
#                        execution_role_arn = aws_iam_role.ecs_execution.arn
```

Trust policy chỉ cho dịch vụ ECS task assume role này. Có thể chặt hơn nữa bằng điều kiện `aws:SourceAccount` để chỉ task trong account của mình được dùng. Quyền nằm trong file JSON riêng, được review như code.

### 4.3 Code Java không có credential

```java
@Configuration
public class AwsClients {
    @Bean(destroyMethod = "close")
    S3Client s3Client() {
        return S3Client.builder()
            .region(Region.AP_SOUTHEAST_1)      // credential: DefaultCredentialsProvider
            .build();
    }
}

@Service
public class ProductImageService {
    private final S3Client s3;
    public ProductImageService(S3Client s3) { this.s3 = s3; }

    public byte[] original(long productId) {
        return s3.getObjectAsBytes(b -> b.bucket("shopnow-images").key("products/" + productId + ".jpg"))
                 .asByteArray();
    }
}
```

Trên máy dev: `aws sso login --profile staging` rồi chạy ứng dụng với `AWS_PROFILE=staging`. Trên ECS: không cấu hình gì thêm. Test tích hợp dùng LocalStack hoặc Testcontainers với endpoint ghi đè (`endpointOverride`) và credential giả, không dùng account thật. Không bao giờ có `aws.accessKeyId` trong `application.yml`.

### 4.4 Đọc lỗi `AccessDenied`

Lỗi từ nhiều dịch vụ hiện kèm lý do khá rõ:

```text
User: arn:aws:sts::111122223333:assumed-role/catalog-task-role/7f3c...
is not authorized to perform: s3:PutObject on resource: "arn:aws:s3:::shopnow-images/products/1001.jpg"
because no identity-based policy allows the s3:PutObject action
```

Ba thông tin cần đọc: **ai** (role nào, có đúng role mong đợi không), **hành động gì** trên **tài nguyên nào**, và **lý do** (không có Allow, hay bị một Deny cụ thể chặn như SCP, permission boundary, bucket policy). Ở ví dụ trên, code đang ghi vào `products/` trong khi policy chỉ cho ghi `thumbnails/`: lỗi nằm ở code, không phải ở policy.

Công cụ hỗ trợ: **IAM Policy Simulator** để thử một action với một principal; **CloudTrail** lọc theo `errorCode = AccessDenied` để thấy mọi lần bị từ chối kèm danh tính và tài nguyên; `aws sts get-caller-identity` trong container để chắc ứng dụng đang dùng role nào.

### 4.5 Access key bị lộ: làm gì trong 15 phút đầu

Quy trình ShopNow khi phát hiện key bị lộ (cảnh báo từ GitHub secret scanning, AWS gửi email, hoặc tự phát hiện):

```bash
# 1. Vô hiệu hoá key ngay (không xoá vội: cần key id để điều tra)
aws iam update-access-key --user-name ci-legacy --access-key-id AKIAXXXXXXXX --status Inactive

# 2. Xem key đã bị dùng làm gì
aws cloudtrail lookup-events --lookup-attributes AttributeKey=AccessKeyId,AttributeValue=AKIAXXXXXXXX \
  --start-time 2026-11-01T00:00:00Z --max-results 50

# 3. Tìm tài nguyên lạ ở MỌI Region (kẻ xấu thường tạo máy ở Region bạn không dùng)
for r in $(aws ec2 describe-regions --query 'Regions[].RegionName' --output text); do
  echo "$r: $(aws ec2 describe-instances --region $r --query 'length(Reservations[].Instances[])')"
done
```

Sau đó: xoá tài nguyên lạ, xoá key, kiểm tra user có bị tạo thêm user, key hay role mới không (kẻ xấu thường tạo "cửa sau"), xoá secret khỏi lịch sử git (xoá file trong commit mới là không đủ), liên hệ AWS Support nếu chi phí phát sinh lớn. Phòng ngừa: không có key dài hạn ngay từ đầu; nếu bắt buộc, bật secret scanning trên repository và hook pre-commit quét secret.

### 4.6 Thu hẹp quyền theo thời gian

Quyền thường rộng dần: mỗi lần thiếu quyền, ai đó thêm vào, không ai bỏ ra. Hai công cụ giúp thu hẹp:

- **Last accessed information** của IAM: cho từng role, dịch vụ nào đã được dùng gần đây và dịch vụ nào chưa bao giờ. Quyền với dịch vụ không dùng trong 90 ngày là ứng viên để bỏ.
- **IAM Access Analyzer:** phát hiện tài nguyên được chia sẻ ra ngoài account (bucket, role, key), quyền không dùng, và có thể sinh policy tối thiểu từ hoạt động thật ghi trong CloudTrail.

ShopNow review quyền của mỗi task role mỗi quý: so sánh policy với danh sách dịch vụ thực sự được dùng, bỏ phần thừa, chạy test tích hợp trên staging để chắc không bỏ nhầm.

### 4.7 Quyền cho con người qua IAM Identity Center

Lập trình viên đăng nhập qua IAM Identity Center; quyền của họ được mô tả bằng **permission set** (tập policy) gán cho nhóm người trên từng account. ShopNow có ba permission set:

| Permission set | Gán cho | Ở account | Quyền chính |
|---|---|---|---|
| `Developer` | Mọi lập trình viên | dev, staging | Tạo và sửa tài nguyên của service mình, đọc log, không sửa IAM |
| `ReadOnly` | Mọi lập trình viên | production | Xem cấu hình, metric, log; không sửa gì |
| `Operator` | Người trực sự cố | production | Thêm quyền restart service, scale, failover; phiên tối đa 1 giờ |

Các quyết định: không ai có quyền sửa production hằng ngày; người trực nhận quyền `Operator` có thời hạn và được ghi lại trong CloudTrail theo đúng tên người (không còn "user dùng chung"); thời lượng phiên ngắn cho quyền cao. Khi một người rời công ty, khoá tài khoản ở nhà cung cấp danh tính (Google Workspace, Entra ID) là mất quyền ở mọi account cùng lúc, không phải đi xoá từng IAM user. Kiểm chứng: mỗi quý, xuất danh sách ai có permission set nào ở account nào và cho trưởng nhóm xác nhận.

## 5. Bẫy thường gặp và sự cố

### 5.1 Access key bị đẩy lên GitHub

- **Triệu chứng:** hoá đơn tăng vọt, xuất hiện máy ảo GPU ở Region lạ; email cảnh báo từ AWS về key bị lộ.
- **Nguyên nhân:** access key dài hạn trong file cấu hình bị commit; công cụ tự động quét repository công khai tìm thấy trong vài phút.
- **Phát hiện:** CloudTrail theo access key id; Cost Explorer theo Region; GuardDuty cảnh báo hành vi bất thường.
- **Khắc phục:** quy trình mục 4.5.
- **Phòng ngừa:** không có key dài hạn; role cho ứng dụng, SSO cho người, OIDC cho CI; secret scanning.

### 5.2 Policy `"Action": "*"` cho ứng dụng

- **Triệu chứng:** không có triệu chứng cho tới khi ứng dụng bị khai thác (ví dụ lỗ hổng SSRF hay chạy lệnh từ xa), kẻ tấn công dùng role của nó để làm mọi thứ.
- **Nguyên nhân:** gắn `AdministratorAccess` hoặc `*` để "khỏi lỗi quyền".
- **Phát hiện:** IAM Access Analyzer, review policy; last accessed cho thấy role chỉ dùng 2 dịch vụ trong khi có quyền tất cả.
- **Khắc phục:** viết policy tối thiểu theo hoạt động thật (Access Analyzer sinh policy từ CloudTrail).
- **Phòng ngừa:** policy là code, review trong pull request; cấm policy `*` bằng kiểm tra tự động (lint Terraform, SCP).

### 5.3 Nhầm task role với execution role

- **Triệu chứng:** task ECS không khởi động được với lỗi kéo image hoặc lấy secret; hoặc ngược lại, task chạy nhưng code báo `AccessDenied` khi gọi S3.
- **Nguyên nhân:** quyền ECR, Logs, Secrets Manager gắn vào task role, còn quyền S3 gắn vào execution role (hoặc ngược lại).
- **Phát hiện:** sự kiện "stopped reason" của task (lỗi chuẩn bị là execution role); lỗi trong log ứng dụng (task role).
- **Khắc phục:** chuyển quyền về đúng role.
- **Phòng ngừa:** module Terraform chuẩn tạo cả hai role với tên rõ ràng.

### 5.4 Ứng dụng dùng nhầm danh tính

- **Triệu chứng:** trên staging, ứng dụng đọc được bucket production; hoặc trên ECS vẫn báo lỗi quyền dù task role đã đúng.
- **Nguyên nhân:** biến môi trường `AWS_ACCESS_KEY_ID` cũ còn trong task definition hoặc image, thắng task role trong chuỗi tìm credential.
- **Phát hiện:** gọi `StsClient.getCallerIdentity()` khi khởi động và ghi log ARN; xem task definition.
- **Khắc phục:** xoá biến môi trường, deploy lại.
- **Phòng ngừa:** ghi log danh tính khi khởi động; kiểm tra tự động không có biến `AWS_ACCESS_KEY_ID` trong task definition.

### 5.5 Credential của role bị đánh cắp qua IMDS

- **Triệu chứng:** CloudTrail thấy role của máy EC2 được dùng từ địa chỉ IP bên ngoài AWS.
- **Nguyên nhân:** ứng dụng có lỗ hổng SSRF (gọi URL do người dùng cung cấp); kẻ tấn công cho nó gọi `http://169.254.169.254/...` và đọc credential của instance profile. IMDSv1 trả credential cho một GET đơn giản.
- **Phát hiện:** GuardDuty có cảnh báo credential của instance được dùng ngoài AWS; CloudTrail theo `sourceIPAddress`.
- **Khắc phục:** thu hồi phiên của role (revoke active sessions), vá lỗ hổng.
- **Phòng ngừa:** bắt buộc IMDSv2 (cần token qua PUT, khó khai thác qua SSRF đơn giản); kiểm tra URL người dùng cung cấp (`owasp-injection-ssrf`); quyền tối thiểu cho role.

## 6. Trade-off, so sánh và khi nào không dùng

| Câu hỏi | Lựa chọn | Đánh đổi |
|---|---|---|
| Policy do AWS quản lý hay tự viết | Tự viết cho production | Tốn công viết và duy trì, nhưng hẹp đúng nhu cầu |
| Một role chung hay mỗi service một role | Mỗi service một role | Nhiều role hơn, nhưng sự cố một service không lan quyền sang service khác |
| Policy inline hay managed | Managed khi dùng lại, inline khi gắn chặt một role | Managed dễ dùng lại và có phiên bản |
| Access key dài hạn | Tránh tuyệt đối khi có lựa chọn khác | Hệ thống ngoài AWS đôi khi buộc phải dùng |

## 7. Góc phỏng vấn

:::interview "IAM user, group, role và policy khác nhau thế nào? Least privilege áp dụng ra sao?"
User là danh tính dài hạn (mật khẩu, access key); group gom user để gán quyền chung; role là danh tính được assume để nhận credential tạm thời, có trust policy (ai được assume) và permission policy (được làm gì); policy là JSON gồm Effect, Action, Resource, Condition. Mặc định từ chối, Deny luôn thắng. Least privilege: mỗi service một role, giới hạn action và resource tới đúng bucket, prefix, hàng đợi; dùng last accessed và Access Analyzer để bỏ quyền thừa. Bị trừ điểm: cấp `AdministratorAccess` cho ứng dụng.
:::

:::interview "Ứng dụng Java trên AWS lấy credential thế nào mà không cần access key trong cấu hình?"
SDK v2 dùng `DefaultCredentialsProvider`, thử lần lượt system property, biến môi trường, web identity token, file cấu hình (profile SSO trên máy dev), endpoint credential của container ECS, instance profile EC2 qua IMDS. Trên ECS, task role cấp credential tạm thời qua endpoint của ECS agent, SDK tự làm mới trước khi hết hạn. Cùng một code chạy được ở mọi môi trường. Lưu ý: biến môi trường key cũ còn sót sẽ thắng task role; ECS còn có execution role riêng cho việc kéo image và ghi log.
:::

:::interview "Access key bị đẩy lên GitHub: bạn làm gì ngay và phòng ngừa thế nào?"
Vô hiệu hoá key ngay, dùng CloudTrail tra key đã làm gì, tìm tài nguyên lạ ở mọi Region, kiểm tra user, key, role mới bị tạo làm cửa sau, xoá tài nguyên và key, xoá secret khỏi lịch sử git, liên hệ AWS Support nếu chi phí lớn. Phòng ngừa: không dùng key dài hạn (role, SSO, OIDC), secret scanning và hook pre-commit, GuardDuty và cảnh báo chi phí.
:::

## Key takeaways

- Mặc định từ chối; request thành công khi có Allow khớp và không có Deny nào khớp.
- Role với credential tạm thời thay cho access key dài hạn; người dùng SSO, CI dùng OIDC.
- SDK Java tự tìm credential theo chuỗi nguồn; code không bao giờ chứa key.
- ECS có task role (cho code) và execution role (kéo image, ghi log); đừng nhầm.
- Đọc `AccessDenied` theo ai, làm gì, trên gì, vì sao; thu hẹp quyền bằng last accessed và Access Analyzer.
