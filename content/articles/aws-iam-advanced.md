---
id: art-aws-iam-advanced
slug: aws-iam-advanced
title: "IAM nâng cao: logic đánh giá quyền, SCP, permission boundary và truy cập chéo account"
summary: "Logic đánh giá quyền của IAM: identity và resource policy, SCP, permission boundary, explicit deny; AssumeRole chéo account, external ID, confused deputy; ABAC; nhiều account; sự cố quyền."
topic: aws
subtopic: "IAM"
level: advanced
readTimeMin: 29
tags: [aws, iam, scp, permission-boundary, assume-role, cross-account, abac, organizations]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-05, q-aws-24]
relatedArticles: [aws-iam-basics, aws-kms-secrets, aws-shopnow-architecture, service-to-service-security]
---

IAM cơ bản trả lời "role này có quyền gì". Ở quy mô công ty nhiều đội, nhiều account, câu hỏi trở thành "vì sao role này có Allow mà vẫn bị từ chối", "làm sao cho đội tự tạo role mà không tự cấp cho mình quyền quản trị", "account của đối tác truy cập bucket của mình thế nào cho an toàn". Bài này giải thích toàn bộ logic AWS dùng để quyết định một request, các lớp giới hạn quyền ở mức tổ chức, và cách truy cập chéo account không mở cửa cho kẻ khác.

## 1. Tổng quan: IAM nâng cao là gì và tại sao cần

Mục này trình bày các bài toán quyền của ShopNow khi lớn lên thành nhiều đội và nhiều account.

### 1.1 Vấn đề cần giải quyết

ShopNow tăng lên 8 đội, chia thành nhiều account: production, staging, dev cho từng đội, một account log tập trung, một account bảo mật. Các yêu cầu mới:

- Đội platform muốn cho các đội sản phẩm **tự tạo IAM role** cho service của họ, nhưng không để ai tự tạo role có quyền quản trị.
- Không ai, kể cả admin của account dev, được tắt CloudTrail, tạo tài nguyên ngoài hai Region cho phép, hay xoá bucket log.
- Service báo cáo ở account `analytics` cần đọc bucket xuất dữ liệu ở account `production`.
- Một đối tác SaaS giám sát chi phí cần quyền đọc vào account của ShopNow.

Lần đầu thử áp quy tắc chặn Region bằng SCP, đội deploy production bị `AccessDenied` hàng loạt trong khi policy của role rõ ràng có Allow; mất hai giờ mới hiểu là do SCP chặn cả dịch vụ toàn cầu như IAM và CloudFront (vốn được gọi qua `us-east-1`).

### 1.2 IAM nâng cao là gì

Ngoài identity policy và resource policy (bài 1.2), IAM có thêm các **lớp giới hạn** chỉ có thể thu hẹp quyền, không bao giờ cấp thêm:

- **Service Control Policy (SCP)** của AWS Organizations: giới hạn quyền tối đa cho mọi principal trong account hoặc nhóm account (OU).
- **Resource Control Policy (RCP)** (từ cuối 2024): giới hạn quyền tối đa trên tài nguyên của account, áp dụng cho cả principal ngoài tổ chức.
- **Permission boundary:** giới hạn quyền tối đa của một user hoặc role cụ thể.
- **Session policy:** giới hạn quyền của một phiên assume role cụ thể.

Request chỉ được phép khi **mọi lớp áp dụng đều cho phép** và **không lớp nào từ chối rõ ràng**.

Phép so sánh: quyền trong AWS giống **ra vào một phòng trong toà nhà của một tập đoàn**. Thẻ nhân viên của bạn (identity policy) phải có phòng đó; nội quy của toà nhà (SCP) phải không cấm; giới hạn theo chức danh (permission boundary) phải bao trùm; nếu bạn là khách được cấp thẻ tạm cho một việc cụ thể (session policy) thì thẻ tạm cũng phải cho phép; và chủ phòng có thể dán thông báo riêng ở cửa (resource policy). Chỉ một tấm biển "cấm vào" ở bất kỳ đâu là đủ để bạn không vào được.

### 1.3 Dùng để làm gì

- Đặt rào chắn cho cả tổ chức (guardrail) bằng SCP: chặn Region, chặn tắt log, chặn xoá tài nguyên quan trọng.
- Uỷ quyền an toàn: đội sản phẩm tự tạo role nhưng bị permission boundary giới hạn.
- Truy cập chéo account bằng AssumeRole, không chia sẻ access key.
- Cho bên thứ ba truy cập với external ID, chống confused deputy.
- Phân quyền theo thuộc tính (ABAC) bằng tag, giảm số policy phải viết.

### 1.4 Vì sao cần các lớp này (và khi nào không)

| Cơ chế | Áp lên | Cấp quyền? | Dùng cho |
|---|---|---|---|
| Identity policy | User, group, role | Có | Quyền hằng ngày |
| Resource policy | Tài nguyên (bucket, queue, key, role trust) | Có | Chia sẻ tài nguyên, chéo account |
| SCP | Account, OU (trừ management account) | Không, chỉ giới hạn | Rào chắn cho tổ chức |
| RCP | Tài nguyên trong account, OU | Không, chỉ giới hạn | Chặn truy cập từ ngoài tổ chức |
| Permission boundary | User, role cụ thể | Không, chỉ giới hạn | Uỷ quyền tạo role an toàn |
| Session policy | Một phiên assume role | Không, chỉ giới hạn | Thu hẹp quyền cho một tác vụ |

Khi nào **không** cần: một account, một đội nhỏ, quyền đơn giản; identity policy tốt là đủ. Thêm SCP và boundary khi có nhiều account, nhiều đội tự quản lý quyền, hoặc yêu cầu tuân thủ.

### 1.5 Bài viết này đi qua những gì

- Logic đánh giá quyền đầy đủ, theo thứ tự.
- AssumeRole, trust policy, truy cập chéo account, external ID, confused deputy, `iam:PassRole`.
- ABAC và các condition key toàn cục hay dùng.
- Thực hành: SCP chặn Region và bảo vệ log, permission boundary cho đội sản phẩm, đọc bucket chéo account, cấp quyền cho đối tác, tìm nguyên nhân `AccessDenied`.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Explicit deny | Một statement `Deny` khớp request | SCP cấm Region khác |
| Implicit deny | Không có `Allow` nào khớp | Mặc định |
| AWS Organizations | Quản lý nhiều account theo cây OU | OU `Production`, `Sandbox` |
| SCP | Giới hạn quyền tối đa cho account hoặc OU | Cấm `cloudtrail:StopLogging` |
| Permission boundary | Giới hạn quyền tối đa cho một role | Role do đội tạo không vượt boundary |
| Trust policy | Resource policy của role: ai được assume | Account analytics được assume |
| External ID | Giá trị bí mật dùng chung với bên thứ ba khi assume role | Chống confused deputy |
| Confused deputy | Bên được uỷ quyền bị lừa dùng quyền đó cho người khác | Đối tác SaaS bị khách khác lừa |
| `iam:PassRole` | Quyền giao một role cho dịch vụ AWS | Giao task role cho ECS |
| ABAC | Phân quyền theo tag của principal và tài nguyên | Chỉ sửa tài nguyên cùng `team` |
| Access Analyzer | Phân tích quyền chia sẻ ra ngoài, quyền không dùng | Bucket chia sẻ với account lạ |

Mô hình tư duy: **giao của các tập quyền, trừ đi mọi Deny**. Quyền hiệu lực = (identity policy hoặc resource policy) ∩ SCP ∩ RCP ∩ permission boundary ∩ session policy, rồi bỏ đi mọi thứ bị Deny ở bất kỳ đâu. Các lớp giới hạn không thêm gì vào tập quyền, chỉ cắt bớt.

## 3. Cơ chế hoạt động

Mục này trình bày logic đánh giá, rồi tới các cơ chế truy cập chéo account và phân quyền theo thuộc tính.

### 3.1 Logic đánh giá quyền đầy đủ

Với một request trong cùng account, AWS đánh giá (theo tài liệu IAM, rút gọn):

1. **Explicit deny ở bất kỳ policy nào** (identity, resource, SCP, RCP, boundary, session) → từ chối. Dừng.
2. **SCP và RCP:** nếu account thuộc Organizations và SCP (hoặc RCP với tài nguyên) không cho phép → từ chối ngầm.
3. **Resource policy:** nếu resource policy cho phép principal → thường cho phép (với một số loại principal, resource policy cấp trực tiếp không bị boundary và identity policy cắt).
4. **Permission boundary:** nếu principal có boundary và boundary không cho phép → từ chối ngầm.
5. **Session policy:** nếu phiên có session policy và nó không cho phép → từ chối ngầm.
6. **Identity policy:** nếu cho phép → cho phép. Không thì từ chối ngầm.

Sơ đồ dưới đi qua một request bị chặn ở lớp tổ chức dù role có Allow:

```flow
title: Đánh giá quyền: role có Allow nhưng bị SCP chặn
actors: Role deploy (account prod), SCP của OU Production, Permission boundary, Identity policy
Role deploy (account prod) -> SCP của OU Production: ec2:RunInstances ở us-west-2 | Bước 1: tìm Deny ở mọi lớp.
SCP của OU Production -x Role deploy (account prod): Deny khi aws:RequestedRegion không thuộc ap-southeast-1 và ap-southeast-2 | Explicit deny: dừng ngay.
note: Cùng role, request ở ap-southeast-1
Role deploy (account prod) -> SCP của OU Production: ec2:RunInstances ở ap-southeast-1 | Không Deny; SCP FullAWSAccess cho phép.
SCP của OU Production -> Permission boundary: chuyển tiếp
Permission boundary -> Identity policy: boundary cho phép ec2:* | Boundary chỉ cắt, không cấp.
Identity policy --> Role deploy (account prod): Allow ec2:RunInstances | Mọi lớp đều cho phép: thành công.
```

Truy cập **chéo account** thêm một điều kiện: cả hai phía phải cho phép. Principal ở account A cần identity policy cho phép hành động trên tài nguyên ở account B, **và** tài nguyên ở account B cần resource policy cho phép principal của A (hoặc A assume một role trong B).

**Hệ quả thực tế:** khi gặp `AccessDenied` mà identity policy có Allow, tìm ở các lớp khác theo thứ tự: Deny trong SCP, boundary, resource policy, rồi điều kiện (Region, tag, VPC endpoint). Thông báo lỗi của nhiều dịch vụ hiện nói rõ lớp nào chặn ("explicit deny in a service control policy").

### 3.2 AssumeRole và trust policy

Khi service ở account `analytics` (111) cần đọc bucket ở account `production` (222):

1. Account 222 tạo role `export-reader` với **trust policy** cho phép principal của account 111 (hoặc chính xác role `report-task` của 111) gọi `sts:AssumeRole`, và permission policy cho phép đọc bucket.
2. Account 111 cấp cho role `report-task` identity policy cho phép `sts:AssumeRole` trên ARN `arn:aws:iam::222:role/export-reader`.
3. Ứng dụng gọi STS `AssumeRole`, nhận credential tạm thời của `export-reader` (mặc định 1 giờ, tối đa theo `MaxSessionDuration` của role, từ 1 tới 12 giờ; nếu đang ở trong một phiên assume role khác thì tối đa 1 giờ, gọi là role chaining).
4. Ứng dụng dùng credential đó gọi S3; CloudTrail ở account 222 ghi request với danh tính phiên `export-reader/report-session` kèm thông tin ai đã assume.

```flow
title: Service ở account analytics đọc bucket ở account production qua AssumeRole
actors: report-task (account 111), STS, export-reader role (account 222), S3 bucket (account 222)
report-task (account 111) -> STS: AssumeRole arn:aws:iam::222:role/export-reader | Identity policy ở 111 cho phép sts:AssumeRole.
STS -> export-reader role (account 222): kiểm tra trust policy | Principal là role report-task của 111: khớp.
STS --> report-task (account 111): credential tạm thời của export-reader, hết hạn sau 1 giờ
report-task (account 111) -> S3 bucket (account 222): GetObject exports/2026-11-13.parquet | Danh tính lúc này là phiên của export-reader.
S3 bucket (account 222) -> S3 bucket (account 222): permission policy của export-reader cho phép, bucket policy không chặn
S3 bucket (account 222) --> report-task (account 111): file dữ liệu
note: CloudTrail ở cả hai account ghi lại: ai assume, phiên nào truy cập gì
```

Ưu điểm so với cấp quyền trực tiếp qua bucket policy: mọi quyền của account 111 trong account 222 nằm ở một chỗ (role), dễ thu hồi, dễ kiểm tra; credential luôn tạm thời.

**Hệ quả thực tế:** trust policy là "cửa vào" của role; trust policy cho phép `"AWS": "arn:aws:iam::111:root"` nghĩa là **mọi** principal của account 111 có quyền assume (nếu identity policy của họ cho phép), nên thu hẹp tới đúng role cần thiết khi có thể.

### 3.3 External ID và confused deputy

Đối tác SaaS giám sát chi phí phục vụ nhiều khách hàng. Mỗi khách tạo một role trong account của mình cho account của đối tác assume. **Confused deputy:** khách xấu X khai báo với đối tác ARN role của **ShopNow** (mà X đoán hoặc biết được) thay vì của mình; đối tác (người được uỷ quyền) bị lừa assume role của ShopNow và trả dữ liệu của ShopNow cho X.

Phòng chống bằng **external ID**: đối tác sinh một giá trị duy nhất cho mỗi khách (ShopNow nhận `ext-7f3a...`), trust policy của ShopNow yêu cầu điều kiện `sts:ExternalId = ext-7f3a...`. Đối tác luôn gửi external ID **của khách đang thao tác** khi assume; X không thể khiến đối tác gửi external ID của ShopNow.

Cùng vấn đề xảy ra với **dịch vụ AWS** làm "người được uỷ quyền" (SNS gửi vào hàng đợi, S3 gửi sự kiện, một dịch vụ assume role của bạn): resource policy và trust policy nên có điều kiện `aws:SourceArn` hoặc `aws:SourceAccount` để chỉ đúng tài nguyên của bạn dùng được quyền đó.

**Hệ quả thực tế:** mọi role cho bên thứ ba có external ID; mọi trust policy cho service principal có `aws:SourceAccount`.

### 3.4 `iam:PassRole`: lối leo thang quyền hay bị quên

Khi bạn tạo task ECS với task role X, Lambda với role Y, hay EC2 với instance profile Z, bạn đang **giao** role đó cho dịch vụ, và cần quyền `iam:PassRole` trên role đó. Nếu một developer có `iam:PassRole` trên `*` cùng quyền tạo Lambda, họ có thể tạo một Lambda gắn role quản trị rồi chạy code bất kỳ với quyền đó: leo thang quyền mà không cần sửa policy của chính mình.

**Hệ quả thực tế:** giới hạn `iam:PassRole` theo ARN (tiền tố tên role của đội) và theo dịch vụ nhận (`iam:PassedToService = ecs-tasks.amazonaws.com`).

### 3.5 Permission boundary: uỷ quyền tạo role an toàn

Đội platform muốn đội catalog tự tạo role cho service của mình. Cách làm:

1. Viết policy `team-boundary` là **quyền tối đa** mọi role của đội được có (ví dụ S3, SQS, DynamoDB trên tài nguyên có tiền tố `catalog-`; không IAM, không Organizations).
2. Cấp cho đội catalog quyền `iam:CreateRole`, `iam:PutRolePolicy`... **với điều kiện** `iam:PermissionsBoundary` phải bằng ARN của `team-boundary`, và chỉ tạo role có tên bắt đầu `catalog-`.
3. Cấm đội sửa hoặc xoá `team-boundary` và cấm gỡ boundary khỏi role.

Kết quả: đội tự gắn bất kỳ policy nào vào role mới (kể cả `AdministratorAccess`), nhưng quyền hiệu lực không bao giờ vượt `team-boundary`.

**Hệ quả thực tế:** boundary chỉ an toàn khi đi kèm các điều kiện ở bước 2 và 3; thiếu một điều kiện là có đường vòng (tạo role không có boundary, hoặc sửa boundary).

### 3.6 SCP: rào chắn cho cả tổ chức

SCP gắn vào root, OU hoặc account; áp dụng cho mọi principal trong account (kể cả root của account đó), **trừ** management account của tổ chức và các service-linked role. SCP mặc định `FullAWSAccess` cho phép mọi thứ; bạn thêm statement `Deny` cho những điều cấm. Rào chắn phổ biến:

- Chặn Region ngoài danh sách cho phép (nhớ loại trừ dịch vụ toàn cầu như IAM, Organizations, CloudFront, Route 53, Support, vốn có endpoint ở `us-east-1`).
- Cấm tắt hoặc sửa CloudTrail, GuardDuty, Config.
- Cấm rời khỏi Organizations.
- Cấm tạo access key cho IAM user, cấm tạo IAM user.
- Cấm tắt S3 Block Public Access.

SCP không cấp quyền: account có SCP cho phép S3 nhưng role không có identity policy S3 vẫn không làm gì được với S3.

**Hệ quả thực tế:** thử SCP trên OU sandbox trước, vì một SCP sai chặn cả tổ chức; luôn có lối thoát (role khẩn cấp được loại trừ bằng điều kiện `aws:PrincipalArn`).

### 3.7 ABAC và condition key toàn cục

**ABAC** cấp quyền theo tag thay vì liệt kê ARN: "principal có tag `team=catalog` được sửa tài nguyên có tag `team=catalog`":

```json
{
  "Effect": "Allow",
  "Action": ["sqs:*"],
  "Resource": "*",
  "Condition": { "StringEquals": { "aws:ResourceTag/team": "${aws:PrincipalTag/team}" } }
}
```

Một policy dùng cho mọi đội; tài nguyên mới chỉ cần gắn tag đúng. Điều kiện bắt buộc đi kèm: chặn principal tự sửa tag của mình và chặn gắn tag `team` của đội khác khi tạo tài nguyên (`aws:RequestTag`, `aws:TagKeys`). Không phải dịch vụ nào cũng hỗ trợ đầy đủ điều kiện theo tag.

Các condition key toàn cục hay dùng: `aws:PrincipalOrgID` (chỉ principal trong tổ chức), `aws:SourceVpce` (chỉ qua một VPC endpoint), `aws:SecureTransport` (chỉ HTTPS), `aws:MultiFactorAuthPresent`, `aws:SourceIp`, `aws:CalledVia` (request được dịch vụ khác gọi thay).

**Hệ quả thực tế:** ABAC giảm số policy khi có nhiều đội và tài nguyên, nhưng chuyển rủi ro sang quản lý tag; kết hợp với SCP bảo vệ tag.

### 3.8 Lớp mạng của quyền: VPC endpoint policy và `aws:SourceVpce`

Quyền còn có thể gắn với **đường đi** của request. Hai cơ chế bổ trợ nhau:

1. **Endpoint policy** trên VPC endpoint (bài 2.1): request đi qua endpoint chỉ được phép nếu policy của endpoint cho phép. ShopNow giới hạn gateway endpoint S3 chỉ cho truy cập bucket có tiền tố `shopnow-`, nên một task bị chiếm quyền không đẩy dữ liệu sang bucket lạ qua endpoint đó.
2. **Điều kiện `aws:SourceVpce` trong bucket policy:** bucket dữ liệu nhạy cảm chỉ chấp nhận request đi qua endpoint của VPC production, từ chối mọi đường khác, kể cả khi credential hợp lệ bị lộ và dùng từ Internet.

**Hệ quả thực tế:** credential bị lộ không đủ để đọc dữ liệu nếu bucket yêu cầu đi qua mạng riêng; đây là lớp phòng thủ theo chiều sâu bổ sung cho IAM, đổi lại các công cụ chạy ngoài VPC (máy dev, CI) cũng bị chặn và cần đường riêng.

## 4. Sử dụng trong thực tế

Mục này hiện thực các yêu cầu ở mục 1.1 cho ShopNow.

### 4.1 Cấu trúc account

```text
Root (management account: chỉ billing và Organizations, không chạy workload)
├── OU Security        : account security (GuardDuty, Security Hub tổng hợp), account log (CloudTrail, Config)
├── OU Infrastructure  : account network (Transit Gateway), account shared-services (ECR, CI)
├── OU Workloads
│   ├── OU Production  : shopnow-prod
│   └── OU NonProd     : shopnow-staging, shopnow-dev
└── OU Sandbox         : account thử nghiệm của từng người, ngân sách thấp, tự dọn
```

Lý do tách: account là ranh giới mạnh nhất của AWS về quyền, giới hạn dịch vụ (service quota) và chi phí; sự cố quyền ở dev không lan sang production; log nằm ở account riêng mà admin của workload không xoá được. Người dùng đăng nhập qua IAM Identity Center với permission set theo từng account (bài 1.2). AWS Control Tower tự động dựng phần lớn cấu trúc này kèm rào chắn mặc định; ShopNow dùng nó để tạo account mới theo chuẩn.

### 4.2 SCP chặn Region và bảo vệ log

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "DenyOutsideAllowedRegions",
      "Effect": "Deny",
      "NotAction": ["iam:*", "organizations:*", "sts:*", "cloudfront:*", "route53:*", "support:*",
                    "budgets:*", "ce:*", "health:*", "waf:*", "acm:*"],
      "Resource": "*",
      "Condition": {
        "StringNotEquals": { "aws:RequestedRegion": ["ap-southeast-1", "ap-southeast-2"] },
        "ArnNotLike": { "aws:PrincipalArn": "arn:aws:iam::*:role/OrgBreakGlass" }
      }
    },
    {
      "Sid": "ProtectAuditTrail",
      "Effect": "Deny",
      "Action": ["cloudtrail:StopLogging", "cloudtrail:DeleteTrail", "cloudtrail:UpdateTrail",
                 "guardduty:DeleteDetector", "config:StopConfigurationRecorder"],
      "Resource": "*"
    }
  ]
}
```

Các quyết định: `NotAction` loại trừ các dịch vụ toàn cầu (danh sách rút gọn; kiểm tra theo dịch vụ thực tế dùng, ví dụ ACM cho CloudFront phải ở `us-east-1`); role khẩn cấp `OrgBreakGlass` được loại trừ để sửa sai khi cần; `ap-southeast-2` là Region DR (bài 4.1). Áp SCP lên OU Sandbox một tuần, theo dõi CloudTrail lọc lỗi `AccessDenied` có lý do SCP, rồi mới áp lên OU Workloads.

### 4.3 Permission boundary cho đội sản phẩm

Policy cấp cho permission set `TeamDeveloper` của đội catalog, cho phép tự tạo role nhưng bắt buộc gắn boundary:

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "CreateRolesOnlyWithBoundary",
      "Effect": "Allow",
      "Action": ["iam:CreateRole", "iam:PutRolePolicy", "iam:AttachRolePolicy", "iam:PutRolePermissionsBoundary"],
      "Resource": "arn:aws:iam::*:role/catalog-*",
      "Condition": { "StringEquals": { "iam:PermissionsBoundary": "arn:aws:iam::222233334444:policy/team-boundary" } }
    },
    {
      "Sid": "PassOnlyOwnRolesToEcs",
      "Effect": "Allow",
      "Action": "iam:PassRole",
      "Resource": "arn:aws:iam::*:role/catalog-*",
      "Condition": { "StringEquals": { "iam:PassedToService": "ecs-tasks.amazonaws.com" } }
    },
    {
      "Sid": "NoBoundaryTampering",
      "Effect": "Deny",
      "Action": ["iam:DeleteRolePermissionsBoundary", "iam:CreatePolicyVersion", "iam:DeletePolicy"],
      "Resource": ["arn:aws:iam::*:role/*", "arn:aws:iam::*:policy/team-boundary"]
    }
  ]
}
```

Ba statement đóng ba đường vòng: tạo role không boundary, giao role cho dịch vụ khác để leo thang, và sửa hoặc gỡ chính boundary. Kiểm chứng bằng IAM Policy Simulator: thử `iam:CreateRole` không truyền boundary (phải bị từ chối), thử tạo role tên `admin-*` (bị từ chối), thử `iam:PassRole` cho Lambda (bị từ chối).

### 4.4 Đọc bucket chéo account

Ở account production (222), role và bucket policy:

```hcl
resource "aws_iam_role" "export_reader" {
  name = "export-reader"
  assume_role_policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { AWS = "arn:aws:iam::111122223333:role/report-task" }   # đúng role, không phải cả account
      Action    = "sts:AssumeRole"
    }]
  })
  max_session_duration = 3600
}
```

Ở account analytics (111), code Java dùng `StsAssumeRoleCredentialsProvider` để SDK tự làm mới credential trước khi hết hạn:

```java
StsClient sts = StsClient.create();                                  // dùng task role report-task
S3Client prodS3 = S3Client.builder()
    .region(Region.AP_SOUTHEAST_1)
    .credentialsProvider(StsAssumeRoleCredentialsProvider.builder()
        .stsClient(sts)
        .refreshRequest(r -> r.roleArn("arn:aws:iam::222233334444:role/export-reader")
                              .roleSessionName("report-" + System.getenv("HOSTNAME")))
        .build())
    .build();
```

`roleSessionName` theo tên task giúp CloudTrail ở account production biết chính xác task nào đã đọc gì. Nếu bucket mã hoá bằng KMS key quản lý bởi khách hàng, key policy cũng phải cho phép role `export-reader` dùng key (bài 3.2): đây là lý do phổ biến nhất của `AccessDenied` còn sót sau khi đã cấu hình đúng IAM và bucket policy.

### 4.5 Cấp quyền cho đối tác với external ID

```json
{
  "Version": "2012-10-17",
  "Statement": [{
    "Effect": "Allow",
    "Principal": { "AWS": "arn:aws:iam::999988887777:root" },
    "Action": "sts:AssumeRole",
    "Condition": { "StringEquals": { "sts:ExternalId": "ext-7f3a91c2-shopnow" } }
  }]
}
```

Role gắn policy chỉ đọc chi phí và metric (`ce:Get*`, `cloudwatch:GetMetricData`), không đọc dữ liệu nghiệp vụ. External ID do **đối tác** sinh cho ShopNow (không phải ShopNow tự chọn), lưu như một bí mật nhẹ. Theo dõi CloudTrail cho mọi `AssumeRole` vào role này; xoá role khi ngừng dùng dịch vụ.

### 4.6 Tìm nguyên nhân `AccessDenied` theo lớp

Quy trình ShopNow khi một deploy báo `AccessDenied`:

1. Đọc thông báo lỗi: nhiều dịch vụ ghi rõ "explicit deny in a service control policy", "in a permissions boundary", "in a resource-based policy" hoặc "no identity-based policy allows".
2. `aws sts get-caller-identity` trong đúng môi trường chạy để chắc danh tính.
3. CloudTrail: lọc `errorCode` là `AccessDenied` hoặc `UnauthorizedOperation`, xem `errorMessage` và các trường request (Region, tài nguyên).
4. Một số lỗi EC2 trả thông điệp mã hoá; giải mã bằng `aws sts decode-authorization-message` (cần quyền tương ứng) để thấy policy nào chặn.
5. IAM Policy Simulator với đúng principal, action, resource, và các condition (Region, tag).
6. Nếu chéo account: kiểm tra cả hai phía, và key policy của KMS nếu tài nguyên được mã hoá.

### 4.7 Access Analyzer trong pipeline

IAM Access Analyzer có ba chức năng ShopNow dùng:

- **External access:** cảnh báo khi bucket, role, key, hàng đợi được chia sẻ ra ngoài tổ chức (vùng tin cậy là Organizations).
- **Unused access:** liệt kê role, quyền, access key không được dùng trong một khoảng thời gian.
- **Policy validation và custom policy checks:** trong pipeline Terraform, kiểm tra policy mới có lỗi cú pháp, cảnh báo bảo mật, hoặc có cấp quyền vượt chuẩn không (ví dụ `CheckNoNewAccess` so với phiên bản cũ, `CheckAccessNotGranted` cho các hành động cấm).

```bash
aws accessanalyzer check-access-not-granted \
  --policy-document file://policies/catalog-task.json \
  --access '[{"actions":["iam:*","s3:DeleteBucket","kms:ScheduleKeyDeletion"]}]' \
  --policy-type IDENTITY_POLICY
# {"result": "PASS", ...}  -> pipeline tiếp tục; "FAIL" -> chặn merge
```

Kiểm tra tự động này chặn policy nguy hiểm trước khi chúng tới production, bổ sung cho review của con người.

### 4.8 Thu hồi phiên khi nghi ngờ bị lộ

Credential tạm thời không xoá được; khi nghi một role bị lạm dụng, thu hồi mọi phiên đã cấp trước một thời điểm bằng cách thêm policy từ chối theo `aws:TokenIssueTime` (Console có nút "Revoke active sessions" làm việc này):

```json
{
  "Effect": "Deny",
  "Action": "*",
  "Resource": "*",
  "Condition": { "DateLessThan": { "aws:TokenIssueTime": "2026-11-14T08:30:00Z" } }
}
```

Mọi phiên cấp trước thời điểm đó bị từ chối; ứng dụng hợp lệ (ECS task) tự lấy credential mới và tiếp tục. Gỡ policy sau khi điều tra xong và mọi phiên cũ đã hết hạn tự nhiên.

### 4.9 RCP: chặn truy cập từ ngoài tổ chức ở mức tài nguyên

SCP chỉ áp lên principal **trong** tổ chức; nó không ngăn được một bucket policy cấu hình sai cho phép account lạ đọc dữ liệu. **Resource Control Policy** (từ cuối 2024, hỗ trợ một số dịch vụ như S3, STS, KMS, SQS, Secrets Manager) áp lên tài nguyên và chặn được cả principal bên ngoài. Rào chắn "dữ liệu không rời tổ chức" ShopNow áp cho OU Workloads:

```json
{
  "Effect": "Deny",
  "Principal": "*",
  "Action": ["s3:*", "sqs:*", "kms:*", "secretsmanager:*"],
  "Resource": "*",
  "Condition": {
    "StringNotEqualsIfExists": { "aws:PrincipalOrgID": "o-shopnow123" },
    "BoolIfExists": { "aws:PrincipalIsAWSService": "false" }
  }
}
```

Ngoại lệ dịch vụ AWS (`aws:PrincipalIsAWSService`) cần thiết để các dịch vụ như CloudFront, S3 replication tiếp tục hoạt động; các trường hợp hợp lệ khác (đối tác được chia sẻ dữ liệu có chủ đích) được loại trừ bằng điều kiện thêm, có duyệt. Như SCP, RCP thử ở sandbox trước và theo dõi `AccessDenied` sau khi áp.

### 4.10 Kiểm thử quyền như kiểm thử code

Policy là code, nên ShopNow viết test cho nó. Mỗi role quan trọng có một file mô tả quyền mong đợi, chạy bằng IAM Policy Simulator trong pipeline sau khi Terraform plan:

```bash
aws iam simulate-principal-policy   --policy-source-arn arn:aws:iam::222233334444:role/catalog-task-role   --action-names s3:GetObject s3:PutObject s3:DeleteBucket   --resource-arns arn:aws:s3:::shopnow-images/products/1001.jpg arn:aws:s3:::shopnow-images   --query 'EvaluationResults[].{action:EvalActionName,decision:EvalDecision}'
```

Kỳ vọng: `GetObject` là `allowed`, `PutObject` vào `products/` là `implicitDeny`, `DeleteBucket` là `implicitDeny`. Test thất bại khi ai đó mở rộng quyền ngoài ý muốn hoặc làm mất quyền cần thiết. Giới hạn: simulator đánh giá identity policy và có thể đưa vào resource policy, nhưng không phản ánh đầy đủ SCP của tổ chức trong mọi trường hợp; vì vậy pipeline staging còn chạy một bộ test khói thật (gọi API bằng role của service) sau mỗi lần deploy hạ tầng. Hai lớp test này bắt phần lớn lỗi quyền trước khi chúng thành `AccessDenied` trên production lúc nửa đêm.

### 4.11 Role khẩn cấp (break glass)

Rào chắn càng chặt càng cần một lối thoát có kiểm soát cho ngày mọi thứ hỏng: Identity Center gặp sự cố, SCP sai chặn cả đội vận hành, hoặc cần sửa chính cấu hình bảo mật. ShopNow có role `OrgBreakGlass` trong mỗi account:

- Được loại trừ khỏi các SCP chặn Region và hạn chế khác (điều kiện `aws:PrincipalArn` ở mục 4.2), nhưng **không** được loại trừ khỏi rào chắn bảo vệ log.
- Chỉ assume được từ hai IAM user khẩn cấp trong account bảo mật, mỗi user có MFA phần cứng cất ở hai nơi khác nhau, mật khẩu chia cho hai người.
- Mọi lần `AssumeRole` vào `OrgBreakGlass` kích hoạt cảnh báo tới cả đội bảo mật và lãnh đạo kỹ thuật qua EventBridge.
- Sau mỗi lần dùng: viết báo cáo, đổi mật khẩu, kiểm tra CloudTrail các hành động đã thực hiện.

Quy trình được diễn tập mỗi năm một lần trên account sandbox, để chắc rằng khi cần thật, người trực biết thiết bị MFA ở đâu và lối thoát vẫn hoạt động sau mọi thay đổi SCP trong năm.

## 5. Bẫy thường gặp và sự cố

### 5.1 SCP chặn Region làm hỏng deploy

- **Triệu chứng:** sau khi áp SCP, pipeline deploy báo `AccessDenied` khi tạo chứng chỉ ACM cho CloudFront hoặc khi cập nhật Route 53, dù role có quyền.
- **Nguyên nhân:** dịch vụ toàn cầu và chứng chỉ cho CloudFront dùng `us-east-1`; SCP chặn mọi thứ ngoài Region cho phép.
- **Phát hiện:** thông báo lỗi ghi rõ explicit deny trong SCP; CloudTrail có `aws:RequestedRegion` là `us-east-1`.
- **Khắc phục:** thêm các action toàn cầu cần thiết vào `NotAction`, hoặc cho phép `us-east-1` riêng cho các dịch vụ đó.
- **Phòng ngừa:** áp SCP lên OU sandbox trước, chạy đủ pipeline; có role khẩn cấp được loại trừ.

### 5.2 Trust policy quá rộng

- **Triệu chứng:** kiểm tra bảo mật phát hiện mọi user trong account dev assume được role có quyền đọc dữ liệu production.
- **Nguyên nhân:** trust policy dùng `"AWS": "arn:aws:iam::dev:root"` thay vì đúng role; ai ở dev có quyền `sts:AssumeRole` trên `*` là assume được.
- **Phát hiện:** Access Analyzer (external access); review trust policy.
- **Khắc phục:** thu hẹp principal tới role cụ thể, thêm điều kiện `aws:PrincipalOrgID` hoặc tag.
- **Phòng ngừa:** chuẩn hoá trust policy trong module; kiểm tra tự động chặn principal dạng `:root` cho role nhạy cảm.

### 5.3 Leo thang quyền qua `iam:PassRole`

- **Triệu chứng:** CloudTrail thấy developer tạo Lambda gắn role `ci-admin` rồi gọi hàm đó.
- **Nguyên nhân:** developer có `iam:PassRole` trên `*` và `lambda:CreateFunction`.
- **Phát hiện:** Access Analyzer, review quyền; CloudTrail `CreateFunction` với role nhạy cảm.
- **Khắc phục:** thu hồi quyền, kiểm tra hành động đã thực hiện.
- **Phòng ngừa:** `iam:PassRole` giới hạn theo tên role và `iam:PassedToService` (mục 4.3).

### 5.4 Quyền đúng mà vẫn `AccessDenied` vì KMS

- **Triệu chứng:** role chéo account có quyền S3 đúng, bucket policy đúng, nhưng `GetObject` vẫn bị từ chối.
- **Nguyên nhân:** object mã hoá bằng KMS key do khách hàng quản lý; key policy không cho role dùng `kms:Decrypt`.
- **Phát hiện:** CloudTrail ở account sở hữu key có sự kiện `Decrypt` bị từ chối.
- **Khắc phục:** thêm role vào key policy (hoặc grant).
- **Phòng ngừa:** checklist chia sẻ chéo account gồm IAM, resource policy, key policy (bài 3.2).

### 5.5 Quyền tích tụ theo thời gian

- **Triệu chứng:** role của service catalog có quyền với 14 dịch vụ trong khi chỉ dùng 3; một lỗ hổng trong service cho kẻ tấn công quyền rộng.
- **Nguyên nhân:** mỗi lần thiếu quyền, ai đó thêm policy rộng; không ai bỏ.
- **Phát hiện:** Access Analyzer unused access; last accessed information.
- **Khắc phục:** sinh policy tối thiểu từ CloudTrail, thay thế.
- **Phòng ngừa:** review quyền hằng quý; kiểm tra `CheckNoNewAccess` trong pipeline để mọi mở rộng quyền phải được duyệt rõ ràng.

## 6. Trade-off, so sánh và khi nào không dùng

| Câu hỏi | Lựa chọn | Đánh đổi |
|---|---|---|
| Chia sẻ tài nguyên chéo account | AssumeRole (role ở account đích) | Thêm bước assume, nhưng quyền tập trung, dễ thu hồi |
| Hay resource policy cấp trực tiếp | Khi dịch vụ đích hỗ trợ và cần đơn giản | Quyền rải ở nhiều tài nguyên |
| Rào chắn tổ chức | SCP | Sai một dòng ảnh hưởng mọi account; cần thử ở sandbox |
| Uỷ quyền tạo role | Permission boundary | Phải đóng đủ các đường vòng |
| Nhiều đội, nhiều tài nguyên | ABAC | Phụ thuộc vào kỷ luật tag |
| Một account hay nhiều account | Nhiều account cho production thật | Thêm công quản lý, cần Organizations, Identity Center |

## 7. Vận hành production

**Giám sát và cảnh báo:**

| Tín hiệu | Nguồn | Hành động |
|---|---|---|
| Đăng nhập bằng root | CloudTrail, EventBridge | Cảnh báo ngay |
| Tạo IAM user, access key | CloudTrail | Cảnh báo (nên bị SCP chặn) |
| Sửa SCP, boundary, trust policy nhạy cảm | CloudTrail | Cảnh báo, đối chiếu với thay đổi đã duyệt |
| `AccessDenied` tăng đột biến | CloudTrail, Athena | Có thể là cấu hình sai sau deploy hoặc dò quyền |
| Finding mới của Access Analyzer | Access Analyzer, Security Hub | Xử lý trong ngày |
| Credential dùng từ IP lạ | GuardDuty | Thu hồi phiên (mục 4.8) |

**Checklist:** management account không chạy workload; người dùng qua Identity Center, không IAM user; SCP rào chắn được thử ở sandbox và có role khẩn cấp; mỗi service một role với policy tối thiểu; `iam:PassRole` giới hạn; trust policy chéo account chỉ tới role cụ thể, có external ID cho bên thứ ba; policy là code, qua review và kiểm tra tự động; review quyền định kỳ bằng unused access; quy trình thu hồi phiên được diễn tập.

## 8. Góc phỏng vấn

:::interview "IAM đánh giá quyền thế nào? Vai trò của SCP, permission boundary, resource policy và explicit deny."
Mặc định từ chối. Explicit deny ở bất kỳ policy nào thắng tất cả. SCP (và RCP) của Organizations giới hạn quyền tối đa của account, không cấp quyền. Permission boundary giới hạn quyền tối đa của một role, session policy giới hạn một phiên. Quyền hiệu lực là giao của identity policy (hoặc resource policy) với mọi lớp giới hạn, trừ mọi Deny. Chéo account cần cả hai phía cho phép. Debug `AccessDenied` theo lớp: thông báo lỗi, `get-caller-identity`, CloudTrail, Policy Simulator, key policy KMS. Điểm trừ: nghĩ SCP cấp quyền.
:::

:::interview "Truy cập tài nguyên chéo account bằng AssumeRole thế nào? External ID và confused deputy là gì?"
Account đích tạo role với trust policy cho phép đúng principal của account nguồn, permission policy tối thiểu; account nguồn cho principal quyền `sts:AssumeRole` trên ARN đó; ứng dụng dùng `StsAssumeRoleCredentialsProvider` để có credential tạm thời tự làm mới; CloudTrail ghi ở cả hai account. Confused deputy là khi bên được uỷ quyền (đối tác SaaS, dịch vụ AWS) bị lừa dùng quyền của bạn cho người khác; chống bằng external ID duy nhất cho mỗi khách trong điều kiện `sts:ExternalId`, và `aws:SourceArn`/`aws:SourceAccount` cho service principal.
:::

## Key takeaways

- Quyền hiệu lực là giao của identity/resource policy với SCP, RCP, boundary, session policy, trừ mọi Deny.
- SCP và boundary chỉ giới hạn, không cấp; thử SCP ở sandbox và giữ role khẩn cấp.
- AssumeRole chéo account: trust policy tới đúng role, external ID cho bên thứ ba, nhớ key policy của KMS.
- `iam:PassRole` là lối leo thang quyền; giới hạn theo tên role và dịch vụ nhận.
- Nhiều account là ranh giới mạnh nhất; Access Analyzer và kiểm tra policy trong pipeline chặn quyền rộng dần.
