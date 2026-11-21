---
id: art-aws-fundamentals
slug: aws-fundamentals
title: "AWS nền tảng: Region, AZ, trách nhiệm chung và những khoản tiền bất ngờ"
summary: "AWS là gì với lập trình viên backend: Region, Availability Zone, edge, mô hình trách nhiệm chung, Console/CLI/SDK, bản đồ dịch vụ lõi cho ShopNow, cách AWS tính tiền và các sự cố cơ bản như hoá đơn tăng vọt."
topic: aws
subtopic: "Nền tảng"
level: basic
readTimeMin: 23
tags: [aws, region, availability-zone, shared-responsibility, pricing, well-architected]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-01, q-aws-07, q-aws-08]
relatedArticles: [aws-iam-basics, aws-s3-basics, aws-vpc-microservices, aws-compute-choices]
---

Hầu hết hệ thống backend mới hiện nay chạy trên cloud, và AWS là nhà cung cấp lớn nhất. Với lập trình viên Java, AWS không chỉ là "chỗ để deploy": nó quyết định ứng dụng chịu lỗi thế nào, ai chịu trách nhiệm bảo mật phần nào, và một dòng cấu hình sai có thể biến thành hoá đơn hàng nghìn đô. Bài này đặt nền cho cả chủ đề: AWS được tổ chức ra sao về địa lý, trách nhiệm, dịch vụ và chi phí.

## 1. Tổng quan: AWS là gì và tại sao cần

Mục này trình bày vấn đề ShopNow gặp khi tự vận hành máy chủ và AWS thay đổi bức tranh thế nào.

### 1.1 Vấn đề cần giải quyết

ShopNow ban đầu thuê 4 máy chủ vật lý trong một trung tâm dữ liệu: 2 máy chạy ứng dụng Spring Boot, 1 máy PostgreSQL, 1 máy Redis. Mỗi đợt sale lớn, đội phải dự đoán tải trước 2 tháng để mua thêm máy; sau sale, máy nằm không. Một lần nguồn điện của dãy tủ rack gặp sự cố, cả 4 máy cùng tắt, ShopNow ngừng hoạt động 3 giờ. Sao lưu database chạy mỗi đêm vào ổ đĩa ở cùng phòng máy.

Ba vấn đề: năng lực cố định không theo kịp tải biến động, mọi thứ nằm ở một địa điểm vật lý, và đội 6 lập trình viên phải tự lo phần cứng, mạng, vá hệ điều hành, sao lưu thay vì làm sản phẩm.

### 1.2 AWS là gì

**Amazon Web Services (AWS)** là nền tảng cloud cung cấp hạ tầng (máy chủ, lưu trữ, mạng) và dịch vụ được quản lý (database, hàng đợi, cache...) qua API, tính tiền theo mức sử dụng. Thay vì mua máy, bạn gọi API để tạo tài nguyên trong vài phút và trả tiền theo giờ, theo GB, theo request.

Phép so sánh: tự vận hành máy chủ giống **tự xây bếp nhà hàng**: mua lò, lắp gas, thuê thợ sửa. AWS giống **thuê bếp công nghiệp theo giờ** có sẵn thiết bị, bảo trì, điện nước, và có thể thuê thêm bếp khi đông khách. Bạn vẫn phải tự nấu (code, cấu hình, bảo mật dữ liệu của mình), và nếu quên tắt bếp thì vẫn bị tính tiền.

```text
   Thế giới                AWS Region ap-southeast-1 (Singapore)
   +-----------+          +-----------------------------------------+
   | Người dùng|  ---->   |  AZ a          AZ b          AZ c       |
   +-----------+          |  [ECS task]    [ECS task]    [ECS task] |
        |                 |  [Aurora W]    [Aurora R]    [ ... ]    |
        v                 +-----------------------------------------+
   Edge location (CloudFront): gần người dùng, cache ảnh và trang tĩnh
```

### 1.3 Dùng để làm gì

- **Co giãn theo tải:** thêm 20 task ứng dụng trong vài phút cho đợt sale, bớt đi khi hết.
- **Chịu lỗi theo địa lý:** chạy ứng dụng và database trên nhiều Availability Zone; một trung tâm dữ liệu gặp sự cố, hệ thống vẫn chạy.
- **Dịch vụ được quản lý:** Aurora, ElastiCache, SQS thay cho tự cài PostgreSQL, Redis, hàng đợi.
- **Tốc độ thử nghiệm:** dựng môi trường staging giống production trong một giờ, xoá đi khi không cần.

Netflix, Airbnb và nhiều công ty lớn đã chia sẻ công khai việc vận hành hệ thống trên AWS.

### 1.4 Vì sao chọn AWS (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| Tự vận hành (on-premise) | Kiểm soát hoàn toàn, chi phí ổn định khi tải đều | Đầu tư trước, chậm mở rộng, tự lo mọi thứ | Tải ổn định, yêu cầu pháp lý đặc thù |
| AWS | Nhiều dịch vụ nhất, nhiều Region, hệ sinh thái lớn | Chi phí khó dự đoán, nhiều khái niệm, ràng buộc nhà cung cấp | Đa số hệ thống mới cần co giãn |
| Cloud khác (Azure, GCP) | Tích hợp tốt với hệ sinh thái riêng (Microsoft, Google) | Tương tự AWS | Công ty đã dùng hệ sinh thái đó |
| PaaS đơn giản (Heroku, Render) | Rất dễ bắt đầu | Ít kiểm soát, đắt khi lớn | Dự án nhỏ, đội nhỏ |

Khi nào **không** nên vội lên AWS: sản phẩm rất nhỏ mà một PaaS đơn giản đủ dùng; đội chưa có ai hiểu IAM, mạng, chi phí (rủi ro bảo mật và hoá đơn cao hơn lợi ích); tải cực lớn và ổn định nhiều năm khi tự vận hành rẻ hơn rõ rệt.

### 1.5 Bài viết này đi qua những gì

- Thuật ngữ nền: Region, AZ, edge, account, dịch vụ được quản lý.
- Cơ chế: một request của khách đi qua các dịch vụ nào; chuyện gì xảy ra khi một AZ gặp sự cố; trách nhiệm chung; AWS tính tiền ra sao.
- Thực hành: tạo account an toàn, cài CLI, gọi AWS từ Java, đặt cảnh báo chi phí, gắn tag.
- Năm sự cố cơ bản người mới hay gặp.

Đọc xong, bạn vẽ được kiến trúc ShopNow trên AWS ở mức khối, giải thích được phần nào là trách nhiệm của mình, và không bị hoá đơn bất ngờ.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Region | Một khu vực địa lý độc lập, gồm nhiều AZ | `ap-southeast-1` (Singapore) |
| Availability Zone (AZ) | Một hoặc nhiều trung tâm dữ liệu riêng nguồn điện, mạng, cách nhau đủ xa trong một Region | `ap-southeast-1a` |
| Edge location | Điểm hiện diện gần người dùng cho CloudFront, Route 53 | Hà Nội, TP.HCM |
| Account | Đơn vị chứa tài nguyên, ranh giới tính tiền và bảo mật | Account production, account staging |
| Dịch vụ được quản lý | AWS vận hành phần mềm bên dưới (vá lỗi, sao lưu, failover) | Aurora, SQS |
| Shared responsibility | Chia trách nhiệm bảo mật giữa AWS và khách hàng | AWS lo phần cứng, bạn lo IAM |
| ARN | Tên định danh duy nhất của tài nguyên | `arn:aws:s3:::shopnow-images` |
| Control plane / data plane | API tạo, sửa tài nguyên / đường xử lý request thường ngày | Tạo bảng / đọc ghi bảng |
| Tag | Cặp khoá–giá trị gắn lên tài nguyên để phân loại, phân bổ chi phí | `env=prod`, `team=catalog` |

Mô hình tư duy: **ba lớp lồng nhau**. Account chứa tài nguyên; tài nguyên nằm trong một Region (một số dịch vụ là toàn cầu như IAM, CloudFront, Route 53); trong Region, tài nguyên có thể gắn với một AZ (task ECS, subnet, ổ EBS) hoặc trải nhiều AZ (S3, DynamoDB, SQS). Câu hỏi đầu tiên với mỗi dịch vụ: "nó sống ở phạm vi nào, và nếu một AZ chết thì nó còn không?".

## 3. Cơ chế hoạt động

Mục này đi theo một request của khách hàng, rồi giải thích chịu lỗi theo AZ, trách nhiệm chung và cách tính tiền.

### 3.1 Một request đi qua những dịch vụ nào

Khi khách mở trang sản phẩm ShopNow:

1. Trình duyệt hỏi **Route 53** (DNS) địa chỉ của `shopnow.vn`; Route 53 trả địa chỉ của **CloudFront**.
2. CloudFront, ở edge location gần khách, trả ngay ảnh và file tĩnh đã cache; request API (`/api/products/1001`) được chuyển về Region Singapore.
3. Request tới **Application Load Balancer (ALB)**, nằm ở subnet public trên ba AZ.
4. ALB chọn một **task ECS** khoẻ (chạy container Spring Boot) ở một AZ bất kỳ, trong subnet private.
5. Ứng dụng đọc cache **ElastiCache**, miss thì truy vấn **Aurora PostgreSQL**; ảnh sản phẩm nằm ở **S3**.
6. Kết quả quay ngược lại qua ALB, CloudFront, tới trình duyệt.

Sơ đồ dưới đi qua luồng đó:

```flow
title: Một request trang sản phẩm đi qua các dịch vụ AWS
actors: Trình duyệt, CloudFront (edge), ALB + ECS, Aurora
Trình duyệt -> CloudFront (edge): GET /products/1001 (sau khi Route 53 trả địa chỉ CloudFront) | Edge location gần khách nhất.
CloudFront (edge) --> Trình duyệt: ảnh, CSS, JS từ cache edge | Không cần về Region.
Trình duyệt -> CloudFront (edge): GET /api/products/1001
CloudFront (edge) -> ALB + ECS: chuyển về Region Singapore | API không cache hoặc cache rất ngắn.
ALB + ECS -> ALB + ECS: ALB chọn task khoẻ ở một trong ba AZ
ALB + ECS -> Aurora: SELECT sản phẩm (nếu cache miss) | Writer ở AZ a, reader ở AZ b.
Aurora --> ALB + ECS: dữ liệu sản phẩm
ALB + ECS --> Trình duyệt: JSON qua ALB và CloudFront
note: Mỗi mũi tên là một dịch vụ được quản lý: ShopNow không vận hành máy chủ nào
```

**Hệ quả thực tế:** mỗi chặng là một dịch vụ có giới hạn, chi phí và cách hỏng riêng; hiểu đường đi của request là bước đầu để biết request chậm hay lỗi ở đâu.

### 3.2 Region và AZ: chịu lỗi theo địa lý

Mỗi Region có nhiều AZ (các Region mới có ít nhất 3). Các AZ có nguồn điện, làm mát, mạng riêng, nối với nhau bằng mạng tốc độ cao độ trễ thấp (thường dưới vài mili giây). Thiết kế đúng là chạy mỗi thành phần ở ít nhất hai AZ. Khi một AZ gặp sự cố:

1. Health check của ALB thấy task ở AZ đó không trả lời, ngừng gửi request tới chúng.
2. ECS khởi chạy task thay thế ở các AZ còn lại để giữ đủ số lượng mong muốn.
3. Aurora phát hiện writer không khả dụng, nâng một reader ở AZ khác lên làm writer (thường dưới một phút); endpoint DNS trỏ sang writer mới.
4. Dịch vụ vùng (S3, SQS, DynamoDB) tự chịu lỗi AZ, ứng dụng không phải làm gì.

```flow
title: AZ a gặp sự cố: hệ thống multi-AZ tự chuyển tải
actors: ALB, Task ở AZ a, Task ở AZ b và c, Aurora
ALB -> Task ở AZ a: health check
Task ở AZ a -x ALB: không trả lời (AZ a mất mạng) | Sau vài lần thất bại liên tiếp: unhealthy.
ALB -> Task ở AZ b và c: chỉ gửi request tới AZ còn khoẻ | Người dùng có thể gặp vài lỗi trong lúc chuyển.
Task ở AZ b và c -> Task ở AZ b và c: ECS chạy thêm task ở AZ b và c để đủ số lượng
Aurora -> Aurora: writer ở AZ a không khả dụng: nâng reader ở AZ b lên writer | Endpoint DNS đổi sang writer mới.
Task ở AZ b và c -> Aurora: kết nối lại writer mới | Ứng dụng phải tự kết nối lại (bài 2.3).
note: Hệ thống chỉ ở một AZ thì không có bước nào ở trên: ngừng hoạt động tới khi AZ hồi phục
```

Region thì độc lập với nhau: sự cố một Region thường không lan sang Region khác, nhưng chuyển hệ thống sang Region khác không tự động; đó là bài toán DR (bài 4.1).

**Hệ quả thực tế:** "multi-AZ" là mức tối thiểu cho production; nó không miễn phí (truyền dữ liệu giữa AZ có tính tiền) và không tự có: bạn phải đặt subnet, task, database ở nhiều AZ.

### 3.3 Mô hình trách nhiệm chung

AWS chịu trách nhiệm bảo mật **của** cloud: trung tâm dữ liệu, phần cứng, mạng vật lý, lớp ảo hoá, và phần mềm của dịch vụ được quản lý. Bạn chịu trách nhiệm bảo mật **trong** cloud: dữ liệu, quyền IAM, cấu hình mạng, mã hoá, code ứng dụng. Ranh giới dịch chuyển theo loại dịch vụ:

| Phần việc | EC2 | ECS Fargate | Lambda | Aurora |
|---|---|---|---|---|
| Phần cứng, ảo hoá | AWS | AWS | AWS | AWS |
| Vá hệ điều hành | Bạn | AWS | AWS | AWS |
| Runtime (JVM), container image | Bạn | Bạn | AWS lo runtime được quản lý, bạn lo thư viện | Không áp dụng |
| Cấu hình mạng, Security Group | Bạn | Bạn | Bạn (nếu gắn VPC) | Bạn |
| IAM, dữ liệu, mã hoá, code | Bạn | Bạn | Bạn | Bạn |

**Hệ quả thực tế:** dịch vụ càng được quản lý, bạn càng ít phải vá, nhưng IAM, dữ liệu và cấu hình mạng **luôn** là việc của bạn. Phần lớn sự cố bảo mật trên cloud đến từ phía khách hàng: bucket công khai, access key bị lộ, Security Group mở ra Internet.

### 3.4 AWS tính tiền thế nào

Gần như mọi thứ được tính theo mức dùng, với vài đơn vị chính:

1. **Thời gian chạy:** EC2, Fargate theo giây (vCPU và bộ nhớ); RDS theo giờ instance; NAT Gateway, load balancer theo giờ.
2. **Dung lượng lưu trữ:** S3, EBS, snapshot theo GB-tháng.
3. **Request và xử lý:** Lambda theo số lần gọi và GB-giây; S3 theo số request; DynamoDB theo đơn vị đọc ghi; NAT Gateway theo GB dữ liệu đi qua.
4. **Truyền dữ liệu:** vào AWS thường miễn phí; **ra Internet** và **giữa các AZ**, giữa các Region có tính tiền.

Các mô hình giá: on-demand (không cam kết), Savings Plans và Reserved Instances (cam kết 1–3 năm, giảm đáng kể), Spot (dùng năng lực dư, rẻ nhiều nhưng có thể bị thu hồi với thông báo trước 2 phút). Giá khác nhau theo Region và thay đổi theo thời gian, nên mọi con số trong chủ đề này là **số liệu minh hoạ**; luôn kiểm tra bằng AWS Pricing Calculator.

Những khoản hay bất ngờ với người mới: NAT Gateway (tính cả giờ chạy lẫn mỗi GB đi qua), truyền dữ liệu giữa AZ (hai chiều), CloudWatch Logs (theo GB ghi vào), tài nguyên quên xoá (ổ EBS, snapshot, Elastic IP không gắn, load balancer của môi trường thử).

**Hệ quả thực tế:** thiết kế kiến trúc là thiết kế chi phí; đặt budget và cảnh báo trước khi tạo tài nguyên đầu tiên (mục 4.4).

### 3.5 Control plane và data plane

Mỗi dịch vụ có hai phần: **control plane** là API tạo, sửa, xoá tài nguyên (tạo bảng, đổi cấu hình, scale); **data plane** là đường xử lý công việc thường ngày (đọc ghi bảng, nhận request). Data plane thường được thiết kế đơn giản và sẵn sàng cao hơn control plane. Trong sự cố lớn, có lúc control plane chậm hoặc lỗi trong khi data plane vẫn chạy.

**Hệ quả thực tế:** thiết kế để lúc sự cố không phụ thuộc vào việc tạo tài nguyên mới ("ổn định tĩnh"): chạy sẵn đủ năng lực ở các AZ còn lại thay vì trông vào auto scaling ngay lúc AZ hỏng (bài 4.1).

## 4. Sử dụng trong thực tế

Mục này thiết lập account ShopNow an toàn và kết nối từ máy dev, ứng dụng Java tới AWS.

### 4.1 Thiết lập account an toàn ngay từ ngày đầu

Thứ tự ShopNow làm khi tạo account:

1. Bật **MFA** cho tài khoản root, cất thông tin root vào nơi an toàn, **không bao giờ dùng root** cho việc hằng ngày.
2. Bật **IAM Identity Center** (SSO) và tạo người dùng cho từng lập trình viên với quyền phù hợp; không tạo IAM user có access key dài hạn cho người.
3. Bật **CloudTrail** ghi mọi lệnh gọi API vào S3 (lịch sử 90 ngày có sẵn, nhưng lưu lâu hơn cần trail).
4. Tạo **budget** và cảnh báo chi phí (mục 4.4).
5. Chọn Region chính (`ap-southeast-1` gần người dùng Việt Nam) và ghi vào tài liệu.

Với công ty nhiều đội, cấu trúc nên là nhiều account (production, staging, dev, log, bảo mật) dưới **AWS Organizations**; bài 3.1 và 3.5 đi sâu.

### 4.2 AWS CLI với đăng nhập SSO

Lập trình viên không lưu access key trên máy. Cấu hình CLI dùng SSO:

```bash
aws configure sso
# SSO start URL: https://shopnow.awsapps.com/start
# SSO region: ap-southeast-1
# Chọn account "shopnow-staging", role "Developer", đặt tên profile: staging

aws sso login --profile staging
aws sts get-caller-identity --profile staging
{
    "UserId": "AROAXXXXXXXX:an.nguyen",
    "Account": "111122223333",
    "Arn": "arn:aws:sts::111122223333:assumed-role/AWSReservedSSO_Developer_abc/an.nguyen"
}
```

`aws sts get-caller-identity` là lệnh đầu tiên khi có lỗi quyền: nó cho biết bạn đang là ai, ở account nào. Credential từ SSO là **tạm thời** (hết hạn sau vài giờ), nên lộ ra cũng ít nguy hiểm hơn access key dài hạn. Cấu hình lưu ở `~/.aws/config`, không có bí mật nào trong file.

### 4.3 Gọi AWS từ ứng dụng Java

AWS SDK for Java v2 là thư viện chính thức. Thêm BOM và module S3:

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>software.amazon.awssdk</groupId>
      <artifactId>bom</artifactId>
      <version>2.31.0</version>       <!-- dùng phiên bản mới nhất ổn định -->
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>
<dependency>
  <groupId>software.amazon.awssdk</groupId>
  <artifactId>s3</artifactId>
</dependency>
```

Code liệt kê bucket không chứa bất kỳ credential nào:

```java
try (S3Client s3 = S3Client.builder().region(Region.AP_SOUTHEAST_1).build()) {
    s3.listBuckets().buckets().forEach(b -> System.out.println(b.name()));
}
```

SDK tự tìm credential theo một chuỗi nguồn (biến môi trường, file cấu hình với profile SSO, role của task ECS, role của máy EC2...); bài 1.2 giải thích chuỗi này. Trên máy dev, `AWS_PROFILE=staging` đủ để code chạy với quyền SSO; trên ECS, cùng code dùng role của task. Client SDK là đối tượng nặng và an toàn đa luồng: tạo một lần (bean Spring) và dùng lại, không tạo mới mỗi request.

### 4.4 Budget và cảnh báo chi phí

Tạo budget tháng 500 USD với cảnh báo ở 80% thực tế và 100% dự báo, gửi email cho cả đội:

```bash
aws budgets create-budget --account-id 111122223333 \
  --budget '{"BudgetName":"shopnow-monthly","BudgetLimit":{"Amount":"500","Unit":"USD"},
             "TimeUnit":"MONTHLY","BudgetType":"COST"}' \
  --notifications-with-subscribers '[
    {"Notification":{"NotificationType":"ACTUAL","ComparisonOperator":"GREATER_THAN","Threshold":80},
     "Subscribers":[{"SubscriptionType":"EMAIL","Address":"devteam@shopnow.vn"}]},
    {"Notification":{"NotificationType":"FORECASTED","ComparisonOperator":"GREATER_THAN","Threshold":100},
     "Subscribers":[{"SubscriptionType":"EMAIL","Address":"devteam@shopnow.vn"}]}]'
```

Cảnh báo **dự báo** quan trọng hơn cảnh báo thực tế: nó báo ngay khi tốc độ tiêu tiền cho thấy sẽ vượt, thay vì đợi tới cuối tháng. Thêm **Cost Anomaly Detection** để được báo khi một dịch vụ tăng chi phí bất thường so với lịch sử. Budget không tự dừng tài nguyên; nó chỉ cảnh báo, người nhận phải hành động.

### 4.5 Tag để biết tiền đi đâu

ShopNow gắn bốn tag bắt buộc cho mọi tài nguyên: `env` (prod, staging, dev), `service` (catalog, order...), `team`, `owner`. Kích hoạt chúng làm **cost allocation tag** trong Billing để Cost Explorer lọc chi phí theo tag. Đoạn Terraform đặt tag mặc định cho mọi tài nguyên:

```hcl
provider "aws" {
  region = "ap-southeast-1"
  default_tags {
    tags = {
      env     = "staging"
      service = "catalog"
      team    = "catalog-team"
      owner   = "an.nguyen"
    }
  }
}
```

Khi hoá đơn tăng, câu hỏi "service nào, môi trường nào, của ai" được trả lời trong một phút. Tài nguyên không có tag `owner` là ứng viên đầu tiên để kiểm tra và xoá.

### 4.6 Chọn Region và ghi lại quyết định

ShopNow chọn `ap-southeast-1` dựa trên bốn tiêu chí: độ trễ tới người dùng (Singapore gần Việt Nam), có đủ dịch vụ cần dùng (không phải dịch vụ nào cũng có ở mọi Region), giá (khác nhau giữa các Region), và yêu cầu pháp lý về nơi lưu dữ liệu. Đo độ trễ thực tế từ máy người dùng tới các Region ứng viên trước khi quyết định. Quyết định được ghi thành một tài liệu kiến trúc ngắn, vì đổi Region sau này tốn kém (dữ liệu, cấu hình, endpoint đều gắn với Region).

### 4.7 Kiểm tra hệ thống có thật sự multi-AZ

"Đã multi-AZ" thường chỉ đúng trên sơ đồ. ShopNow chạy ba lệnh kiểm tra trước mỗi đợt sale lớn:

```bash
# Subnet của service catalog nằm ở những AZ nào
aws ecs describe-services --cluster shopnow-prod --services catalog \
  --query 'services[0].networkConfiguration.awsvpcConfiguration.subnets' --output text \
  | xargs aws ec2 describe-subnets --subnet-ids --query 'Subnets[].AvailabilityZone' --output text

# Các task đang chạy thực sự phân bố ra sao
aws ecs list-tasks --cluster shopnow-prod --service-name catalog --query 'taskArns' --output text \
  | xargs aws ecs describe-tasks --cluster shopnow-prod --tasks \
      --query 'tasks[].availabilityZone' --output text | tr '\t' '\n' | sort | uniq -c

# Database có bật Multi-AZ không
aws rds describe-db-clusters --db-cluster-identifier shopnow-prod \
  --query 'DBClusters[0].{MultiAZ:MultiAZ,Members:DBClusterMembers[].DBInstanceIdentifier}'
```

Kết quả mong đợi: subnet ở ba AZ khác nhau, task chia gần đều (ví dụ 4–4–4), cluster Aurora có ít nhất hai instance ở hai AZ. Một lần kiểm tra ở ShopNow phát hiện 9 trên 12 task nằm ở cùng một AZ sau một đợt scale, vì hai subnet còn lại đã gần hết địa chỉ IP (bài 2.1 giải thích vì sao Fargate tốn IP). Nếu AZ đó gặp sự cố, ba task còn lại không gánh nổi tải giờ cao điểm.

Kiểm tra bằng lệnh là bước đầu; kiểm chứng thật là diễn tập: trên staging, chặn mạng một AZ (hoặc dùng AWS Fault Injection Service) và đo hệ thống phục hồi trong bao lâu, người dùng gặp bao nhiêu lỗi. Bài 4.1 đi sâu vào diễn tập sự cố.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hoá đơn tăng vọt vì tài nguyên quên tắt

- **Triệu chứng:** hoá đơn tháng gấp ba bình thường; không ai nhớ đã tạo gì.
- **Nguyên nhân:** môi trường thử nghiệm (cụm RDS, NAT Gateway, load balancer) tạo cho một demo rồi bỏ quên; tài nguyên tính tiền theo giờ dù không ai dùng.
- **Phát hiện:** Cost Explorer lọc theo dịch vụ và tag; tài nguyên không có tag `owner`.
- **Khắc phục:** xoá tài nguyên thừa (snapshot trước nếu cần dữ liệu).
- **Phòng ngừa:** budget với cảnh báo dự báo, tag bắt buộc, hạ tầng tạo bằng Terraform để `destroy` được, môi trường thử có ngày hết hạn.

### 5.2 Mọi thứ trong một AZ

- **Triệu chứng:** một AZ gặp sự cố, ShopNow ngừng hoạt động hoàn toàn dù "đang chạy trên AWS".
- **Nguyên nhân:** chỉ tạo một subnet, mọi task ECS và database ở cùng một AZ.
- **Phát hiện:** xem subnet và AZ của từng tài nguyên; RDS không bật Multi-AZ.
- **Khắc phục:** chờ AZ hồi phục hoặc dựng lại ở AZ khác từ snapshot.
- **Phòng ngừa:** subnet ở ít nhất hai AZ (tốt nhất ba), database Multi-AZ, kiểm tra trong review kiến trúc.

### 5.3 Dùng tài khoản root hằng ngày

- **Triệu chứng:** không có triệu chứng cho tới khi mật khẩu root bị lộ: kẻ xấu có toàn quyền, kể cả xoá account.
- **Nguyên nhân:** đội dùng chung email và mật khẩu root để đăng nhập Console.
- **Phát hiện:** CloudTrail có sự kiện đăng nhập của root; IAM credential report.
- **Khắc phục:** đổi mật khẩu, bật MFA, xoá access key của root nếu có.
- **Phòng ngừa:** root chỉ dùng cho vài việc bắt buộc; cảnh báo mỗi khi root đăng nhập; người dùng qua IAM Identity Center.

### 5.4 Tạo tài nguyên nhầm Region

- **Triệu chứng:** ứng dụng không tìm thấy bucket hay hàng đợi vừa tạo; hoặc tài nguyên "biến mất" trên Console.
- **Nguyên nhân:** CLI hoặc Console đang ở Region mặc định khác (`us-east-1`); tài nguyên được tạo ở đó.
- **Phát hiện:** đổi Region trên Console; `aws configure get region`; Tag Editor tìm theo tag ở mọi Region.
- **Khắc phục:** tạo lại ở Region đúng, xoá bản ở Region sai.
- **Phòng ngừa:** Region ghi rõ trong profile CLI và trong Terraform; SCP chặn tạo tài nguyên ngoài Region cho phép (bài 3.1).

### 5.5 Chi phí truyền dữ liệu không ai tính trước

- **Triệu chứng:** dòng "Data Transfer" trên hoá đơn lớn hơn cả chi phí compute.
- **Nguyên nhân:** service đọc ảnh từ S3 rồi trả qua ứng dụng ra Internet thay vì qua CloudFront; dịch vụ ở AZ khác nhau gọi nhau với lưu lượng lớn.
- **Phát hiện:** Cost Explorer nhóm theo usage type (`DataTransfer-Out-Bytes`, `DataTransfer-Regional-Bytes`).
- **Khắc phục:** phục vụ nội dung tĩnh qua CloudFront; giảm lưu lượng chéo AZ ở chỗ lớn nhất.
- **Phòng ngừa:** ước lượng lưu lượng khi thiết kế; xem bài 3.4 về các khoản chi phí ẩn.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn đơn giản | Lựa chọn chịu lỗi tốt hơn | Đánh đổi |
|---|---|---|---|
| Số AZ | Một AZ | Hai hoặc ba AZ | Chi phí truyền dữ liệu chéo AZ, thêm tài nguyên |
| Số Region | Một Region | Nhiều Region | Phức tạp, chi phí gần gấp đôi (bài 4.1) |
| Tự vận hành hay dịch vụ quản lý | Tự cài trên EC2 | Aurora, ElastiCache, SQS | Dịch vụ quản lý đắt hơn mỗi giờ nhưng rẻ hơn về công sức |
| Giá | On-demand | Savings Plans, Spot | Cam kết dài hạn, hoặc chịu bị thu hồi |

Cây quyết định nhanh: production luôn multi-AZ; multi-Region chỉ khi RTO/RPO yêu cầu và ngân sách cho phép; ưu tiên dịch vụ được quản lý trừ khi có lý do rõ ràng (chi phí rất lớn, cần tính năng đặc thù).

## 7. Góc phỏng vấn

:::interview "Region, Availability Zone, VPC và subnet quan hệ với nhau thế nào?"
Region là khu vực địa lý độc lập; mỗi Region có nhiều AZ, mỗi AZ là một hoặc nhiều trung tâm dữ liệu với nguồn điện, mạng riêng, nối với nhau bằng mạng độ trễ thấp. VPC là mạng riêng của bạn, nằm trong một Region và trải qua mọi AZ của nó; subnet là một dải IP của VPC và nằm trong đúng một AZ. Vì vậy chịu lỗi AZ nghĩa là có subnet, task, database ở nhiều AZ. Bị trừ điểm: nói subnet trải nhiều AZ, hoặc nhầm Region với AZ.
:::

:::interview "Mô hình trách nhiệm chung là gì? Với EC2, Fargate và Lambda, phần nào là việc của bạn?"
AWS bảo mật của cloud (cơ sở vật lý, phần cứng, ảo hoá, phần mềm của dịch vụ quản lý); khách hàng bảo mật trong cloud (dữ liệu, IAM, mạng, mã hoá, code). Với EC2 bạn vá cả hệ điều hành; Fargate thì AWS lo hệ điều hành, bạn lo image và runtime; Lambda thì AWS lo cả runtime được quản lý, bạn lo code và thư viện. IAM, dữ liệu, cấu hình mạng luôn là việc của bạn, và đó là nơi phần lớn sự cố bảo mật xảy ra.
:::

## Key takeaways

- Region độc lập, mỗi Region nhiều AZ; production chạy ít nhất hai AZ, nhưng multi-AZ không tự có.
- AWS bảo mật của cloud, bạn bảo mật trong cloud: IAM, dữ liệu, mạng, mã hoá luôn là việc của bạn.
- Tính tiền theo thời gian chạy, dung lượng, request và truyền dữ liệu; NAT, chéo AZ, log hay gây bất ngờ.
- Không dùng root, đăng nhập bằng SSO, ứng dụng dùng role thay cho access key.
- Đặt budget với cảnh báo dự báo và tag bắt buộc trước khi tạo tài nguyên đầu tiên.
