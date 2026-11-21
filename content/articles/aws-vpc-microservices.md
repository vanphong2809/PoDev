---
id: art-aws-vpc-microservices
slug: aws-vpc-microservices
title: "Thiết kế VPC cho microservices: subnet, NAT, endpoint và Security Group"
summary: "VPC cho ShopNow trên nhiều AZ: quy hoạch CIDR, subnet public/private/isolated, Internet Gateway, NAT Gateway, route table, Security Group và NACL, VPC endpoint, Flow Logs, và các sự cố về chi phí NAT, hết IP, cổng NAT."
topic: aws
subtopic: "Mạng"
level: intermediate
readTimeMin: 25
tags: [aws, vpc, subnet, nat-gateway, security-group, nacl, vpc-endpoint]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-02, q-aws-03, q-aws-22]
relatedArticles: [aws-fundamentals, aws-compute-choices, aws-observability-cost, aws-high-availability-dr, aws-rds-aurora]
---

VPC là nền móng mạng của mọi thứ chạy trên AWS: sai ở đây thì sửa rất đau, vì đổi dải địa chỉ gần như đồng nghĩa với dựng lại. Một thiết kế VPC tốt phải trả lời được ba câu: ai được gọi ai, lưu lượng ra Internet đi đường nào và tốn bao nhiêu tiền, và khi một AZ chết thì sao. Bài này thiết kế VPC cho các microservice của ShopNow từ đầu, giải thích từng thành phần và những sự cố mạng hay gặp nhất.

## 1. Tổng quan: VPC là gì và tại sao cần

Mục này trình bày các yêu cầu mạng của ShopNow và vai trò của VPC.

### 1.1 Vấn đề cần giải quyết

ShopNow có 8 microservice chạy trên ECS Fargate, một cụm Aurora, một cụm ElastiCache, và gọi ra ngoài tới cổng thanh toán, dịch vụ gửi SMS. Yêu cầu:

- Database và cache **không bao giờ** truy cập được từ Internet.
- Service chỉ nhận request từ load balancer hoặc từ service được phép, không phải từ mọi thứ trong mạng.
- Service gọi được API bên ngoài và S3.
- Một AZ gặp sự cố, mạng vẫn hoạt động.

Lần dựng đầu tiên, một kỹ sư đặt mọi thứ vào subnet mặc định (public), mở Security Group cho `0.0.0.0/0` trên cổng 5432 "để dễ kết nối từ máy dev". Một tháng sau, log PostgreSQL đầy các lần thử đăng nhập từ khắp thế giới. Khi sửa lại thành mạng riêng, đội phát hiện dải `172.31.0.0/16` của VPC mặc định trùng với mạng văn phòng nối qua VPN.

### 1.2 VPC là gì

**VPC** (Virtual Private Cloud) là mạng riêng ảo của bạn trong một Region AWS, với dải địa chỉ IP do bạn chọn. Bên trong, bạn chia **subnet** (mỗi subnet thuộc đúng một AZ), quyết định đường đi của lưu lượng bằng **route table**, và lọc lưu lượng bằng **Security Group** (theo từng tài nguyên) và **Network ACL** (theo subnet).

Phép so sánh: VPC giống **một khu công nghiệp có tường rào**. Subnet là các khu nhà trong đó; có khu sát cổng chính đón khách (public), có khu bên trong chỉ nhân viên vào (private), có kho két sắt không có lối ra ngoài (isolated). Route table là biển chỉ đường. Security Group là bảo vệ đứng ở cửa từng phòng, kiểm tra danh sách người được vào. NAT Gateway là cổng phụ cho phép nhân viên bên trong ra ngoài mua đồ, nhưng người ngoài không đi ngược vào được qua cổng đó.

```text
                        Internet
                           |
                   [Internet Gateway]
                           |
   +-------- AZ a --------+-------- AZ b --------+-------- AZ c --------+
   | public  10.0.0.0/22  | public  10.0.4.0/22  | public  10.0.8.0/22  |  ALB, NAT GW
   | private 10.0.32.0/19 | private 10.0.64.0/19 | private 10.0.96.0/19 |  ECS tasks
   | data    10.0.16.0/24 | data    10.0.17.0/24 | data    10.0.18.0/24 |  Aurora, Redis
   +----------------------+----------------------+----------------------+
                      VPC 10.0.0.0/16 (ap-southeast-1)
```

### 1.3 Dùng để làm gì

- Cô lập tài nguyên: database, cache không có đường từ Internet.
- Kiểm soát ai gọi ai giữa các microservice.
- Đưa lưu lượng ra ngoài qua điểm kiểm soát (NAT), vào trong qua load balancer.
- Kết nối với mạng văn phòng, VPC khác, account khác.
- Quan sát và điều tra lưu lượng (Flow Logs).

### 1.4 Vì sao thiết kế VPC riêng (và khi nào không cần nhiều thứ)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| VPC mặc định | Có sẵn, mọi subnet đều public | CIDR cố định dễ trùng, mọi thứ có thể ra Internet trực tiếp | Thử nghiệm nhanh |
| VPC tự thiết kế 3 lớp subnet | Cô lập rõ, kiểm soát đường đi | Phải thiết kế, có chi phí NAT | Production |
| Dịch vụ không cần VPC (Lambda không gắn VPC, S3, DynamoDB) | Không quản lý mạng | Không truy cập được tài nguyên riêng trong VPC | Hàm xử lý chỉ gọi dịch vụ công khai của AWS |

Khi nào **không** cần thiết kế phức tạp: hệ thống chỉ dùng Lambda gọi DynamoDB và S3 (không có tài nguyên trong VPC); môi trường dev ngắn hạn. Nhưng production có database riêng thì luôn cần VPC tự thiết kế.

### 1.5 Bài viết này đi qua những gì

- Quy hoạch CIDR và ba lớp subnet trên ba AZ.
- Cơ chế: route table, Internet Gateway, NAT Gateway, Security Group và NACL, VPC endpoint, DNS.
- Thực hành: Terraform cho VPC, Security Group theo chuỗi gọi, endpoint cho S3 và ECR, Flow Logs để điều tra.
- Năm sự cố mạng và chi phí hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| CIDR | Cách viết dải địa chỉ IP | `10.0.0.0/16` = 65.536 địa chỉ |
| Subnet | Một phần dải của VPC, nằm trong đúng một AZ | `10.0.32.0/19` ở AZ a |
| Route table | Bảng quyết định lưu lượng tới đích nào đi qua đâu | `0.0.0.0/0 → nat-xxx` |
| Internet Gateway (IGW) | Cổng hai chiều giữa VPC và Internet | Cho ALB nhận request |
| NAT Gateway | Cho tài nguyên private ra Internet, chặn chiều vào | Gọi cổng thanh toán |
| Security Group (SG) | Tường lửa có trạng thái gắn với tài nguyên (ENI) | `sg-catalog` |
| Network ACL (NACL) | Tường lửa không trạng thái gắn với subnet | Chặn một dải IP xấu |
| VPC endpoint | Đường riêng từ VPC tới dịch vụ AWS không qua Internet | Gateway endpoint cho S3 |
| ENI | Card mạng ảo; mỗi task Fargate có một ENI, một IP | `eni-0a1b...` |
| Flow Logs | Bản ghi các luồng kết nối đi qua ENI | Điều tra kết nối bị chặn |

Mô hình tư duy: **mỗi gói tin trả lời hai câu**. "Có đường đi không?" do route table quyết định (subnet public có đường tới IGW, private tới NAT, isolated không có). "Có được phép không?" do Security Group và NACL quyết định. Kết nối thất bại thì kiểm tra lần lượt cả hai.

## 3. Cơ chế hoạt động

Mục này đi qua đường đi của lưu lượng và từng lớp kiểm soát.

### 3.1 Quy hoạch CIDR và subnet

Quy tắc khi chọn dải:

1. Dùng dải riêng (`10.0.0.0/8`, `172.16.0.0/12`, `192.168.0.0/16`); VPC cho phép từ `/16` tới `/28`.
2. **Không chồng lấn** với VPC khác, mạng văn phòng, đối tác: peering, Transit Gateway, VPN đều không định tuyến được khi dải trùng. ShopNow giữ một bảng phân bổ dải cho toàn công ty.
3. Mỗi subnet mất **5 địa chỉ** cho AWS (địa chỉ mạng, router, DNS, dự phòng, broadcast).
4. Subnet private cho compute phải **rộng**: trên Fargate và EKS (VPC CNI), mỗi task hoặc pod chiếm một IP thật. 300 task trong một lần deploy rolling (cũ cộng mới) cần hơn 300 IP ở các subnet đó. ShopNow dành `/19` (8.187 địa chỉ dùng được) cho mỗi subnet private.
5. Subnet data nhỏ (`/24`) vì database và cache ít IP.

Thêm dải phụ (secondary CIDR) cho VPC sau này được, nhưng đổi dải chính thì không.

**Hệ quả thực tế:** thiếu IP không báo trước; ECS chỉ đơn giản không chạy được task mới (sự cố 5.3). Quy hoạch rộng ngay từ đầu rẻ hơn rất nhiều so với di chuyển sau.

### 3.2 Route table và ba lớp subnet

Mỗi subnet gắn một route table. Route `local` (toàn bộ dải VPC) luôn có, nên mọi subnet trong VPC thấy nhau về mặt định tuyến (Security Group mới quyết định có cho phép không). Phần khác nhau:

| Lớp | Route `0.0.0.0/0` | Chứa |
|---|---|---|
| Public | → Internet Gateway | ALB, NAT Gateway |
| Private | → NAT Gateway **cùng AZ** | Task ECS, Lambda gắn VPC |
| Isolated (data) | Không có | Aurora, ElastiCache |

Tài nguyên trong subnet public cần IP công khai mới ra vào Internet được; tài nguyên private không có IP công khai, đi ra qua NAT. Mỗi AZ có NAT Gateway riêng và route table private của AZ đó trỏ vào NAT cùng AZ: một AZ chết không làm các AZ khác mất đường ra ngoài, và không trả phí truyền dữ liệu chéo AZ tới NAT.

**Hệ quả thực tế:** "subnet public" chỉ là subnet có route tới IGW; không có thuộc tính nào khác. Database đặt nhầm vào subnet public (và có IP công khai) là có đường từ Internet, chỉ còn Security Group ngăn lại.

### 3.3 NAT Gateway: đường ra Internet của subnet private

Khi task catalog (IP `10.0.33.15`) gọi API cổng thanh toán:

1. Route table private: đích ngoài VPC → NAT Gateway của AZ a.
2. NAT Gateway thay địa chỉ nguồn bằng IP công khai của nó (Elastic IP), ghi lại ánh xạ cổng, gửi ra qua IGW.
3. Phản hồi quay về NAT Gateway, được dịch ngược và chuyển về task.
4. Request từ Internet chủ động đi vào NAT Gateway thì không có ánh xạ nào, bị bỏ.

```flow
title: Task trong subnet private gọi API bên ngoài qua NAT Gateway
actors: Task catalog (10.0.33.15), NAT Gateway AZ a, Internet Gateway, Cổng thanh toán
Task catalog (10.0.33.15) -> NAT Gateway AZ a: HTTPS tới api.payment.vn | Route private: 0.0.0.0/0 tới NAT cùng AZ.
NAT Gateway AZ a -> NAT Gateway AZ a: đổi nguồn thành IP công khai 52.x.x.x, ghi ánh xạ cổng | Tính phí theo mỗi GB đi qua.
NAT Gateway AZ a -> Internet Gateway: gói tin ra ngoài
Internet Gateway -> Cổng thanh toán: request (cổng thanh toán thấy IP 52.x.x.x) | IP cố định này dùng để đối tác whitelist.
Cổng thanh toán --> Internet Gateway: phản hồi
Internet Gateway --> NAT Gateway AZ a: phản hồi
NAT Gateway AZ a --> Task catalog (10.0.33.15): dịch ngược và chuyển về task
note: Kết nối từ Internet chủ động đi vào NAT không có ánh xạ: bị bỏ
```

NAT Gateway có hai giới hạn hay gây sự cố: **chi phí** (tính theo giờ chạy và theo mỗi GB xử lý, cả chiều ra lẫn chiều vào; kéo image container, gọi S3, gửi log qua NAT đều bị tính) và **số kết nối đồng thời** tới cùng một đích (khoảng 55.000 kết nối mỗi IP của NAT tới một cặp IP và cổng đích; vượt thì lỗi cấp phát cổng, có thể thêm IP phụ cho NAT).

**Hệ quả thực tế:** NAT Gateway là điểm tập trung cả chi phí lẫn sự cố; đưa lưu lượng tới dịch vụ AWS sang VPC endpoint (mục 3.5), và theo dõi metric `ErrorPortAllocation`.

### 3.4 Security Group và Network ACL

**Security Group** gắn với ENI (task, instance, load balancer, database):

1. Chỉ có quy tắc **cho phép**; mặc định chặn mọi chiều vào, cho phép mọi chiều ra.
2. **Có trạng thái** (stateful): kết nối đã được cho vào thì phản hồi tự được cho ra, không cần quy tắc chiều ngược.
3. Nguồn của quy tắc có thể là **một Security Group khác**: "cho phép từ mọi thứ gắn `sg-alb`". Đây là cách diễn đạt "ai được gọi ai" mà không phụ thuộc IP, rất hợp với task Fargate đổi IP liên tục.

**Network ACL** gắn với subnet:

1. Có cả quy tắc cho phép và **chặn**, đánh số, xét theo thứ tự từ nhỏ tới lớn, dừng ở quy tắc khớp đầu tiên.
2. **Không trạng thái** (stateless): phải mở cả chiều phản hồi, gồm dải cổng tạm (ephemeral, thường 1024–65535).
3. Áp dụng cho mọi thứ trong subnet.

ShopNow dùng Security Group làm cơ chế chính, để NACL mặc định (cho phép tất cả), chỉ thêm NACL khi cần chặn một dải IP cụ thể ở mức subnet.

**Hệ quả thực tế:** viết Security Group theo chuỗi gọi (ALB → service → database) bằng tham chiếu SG; NACL tuỳ chỉnh mà quên dải cổng tạm là nguồn của lỗi "kết nối được nhưng không nhận phản hồi".

### 3.5 VPC endpoint: tới dịch vụ AWS không qua NAT

Mặc định, task trong subnet private gọi S3, ECR, CloudWatch Logs, SQS qua NAT Gateway ra endpoint công khai của dịch vụ. VPC endpoint cho đường riêng:

- **Gateway endpoint** (chỉ S3 và DynamoDB): thêm route trong route table trỏ dải IP của dịch vụ (prefix list) vào endpoint. **Miễn phí**.
- **Interface endpoint** (PrivateLink, hầu hết dịch vụ khác: ECR, Logs, SQS, Secrets Manager, STS...): tạo ENI trong subnet của bạn; với private DNS bật, tên miền dịch vụ phân giải ra IP riêng đó. Tính phí theo giờ mỗi AZ và theo GB, thường rẻ hơn NAT khi lưu lượng lớn.

```flow
title: Cùng một lệnh đọc S3: qua NAT tính phí mỗi GB, qua gateway endpoint thì không
actors: Task catalog, NAT Gateway, Gateway endpoint S3, S3
Task catalog -> NAT Gateway: GetObject (không có endpoint) | Route mặc định 0.0.0.0/0 tới NAT.
NAT Gateway -> S3: qua Internet Gateway tới endpoint công khai của S3 | Phí xử lý NAT cho từng GB.
S3 --> Task catalog: 2 GB ảnh mỗi giờ quay về qua NAT
note: Thêm gateway endpoint: route table có thêm prefix list của S3 trỏ vào endpoint
Task catalog -> Gateway endpoint S3: GetObject | Route cụ thể hơn thắng route 0.0.0.0/0.
Gateway endpoint S3 -> S3: đi trong mạng AWS
S3 --> Task catalog: cùng dữ liệu | Không phí NAT, không phí endpoint.
```

Endpoint còn có **endpoint policy** giới hạn những gì đi qua nó (ví dụ chỉ cho truy cập bucket của ShopNow), một lớp chống rò rỉ dữ liệu sang bucket lạ.

**Hệ quả thực tế:** gateway endpoint cho S3 và DynamoDB nên có trong mọi VPC (miễn phí); interface endpoint cho ECR, Logs, STS đáng tạo khi lưu lượng qua NAT lớn hoặc khi subnet không có đường ra Internet.

### 3.6 DNS trong VPC và kết nối với mạng khác

VPC có DNS resolver tại địa chỉ thứ hai của dải (ví dụ `10.0.0.2`), phân giải tên công khai và tên riêng (Route 53 private hosted zone, endpoint với private DNS). Hai thuộc tính `enableDnsSupport` và `enableDnsHostnames` phải bật để private DNS của interface endpoint hoạt động.

Kết nối mạng khác (ở mức tổng quan):

- **VPC peering:** nối hai VPC một-một; không bắc cầu (A nối B, B nối C không có nghĩa A tới được C).
- **Transit Gateway:** trung tâm nối nhiều VPC và VPN; phù hợp khi có nhiều VPC, nhiều account.
- **PrivateLink:** công bố một service (sau NLB) cho VPC khác dùng qua interface endpoint, không mở toàn mạng.
- **Site-to-Site VPN, Direct Connect:** nối với văn phòng, trung tâm dữ liệu.

**Hệ quả thực tế:** chọn cách kết nối ngay khi có VPC thứ hai; peering từng cặp nhanh chóng thành mạng lưới khó quản lý.

## 4. Sử dụng trong thực tế

Mục này dựng VPC cho ShopNow bằng Terraform và cấu hình các lớp kiểm soát.

### 4.1 VPC ba AZ với module cộng đồng

Module `terraform-aws-modules/vpc` tạo đủ subnet, route table, IGW, NAT:

```hcl
module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 5.0"

  name = "shopnow-prod"
  cidr = "10.0.0.0/16"
  azs  = ["ap-southeast-1a", "ap-southeast-1b", "ap-southeast-1c"]

  public_subnets   = ["10.0.0.0/22", "10.0.4.0/22", "10.0.8.0/22"]
  private_subnets  = ["10.0.32.0/19", "10.0.64.0/19", "10.0.96.0/19"]
  database_subnets = ["10.0.16.0/24", "10.0.17.0/24", "10.0.18.0/24"]

  enable_nat_gateway     = true
  one_nat_gateway_per_az = true      # chịu lỗi AZ, không phí chéo AZ tới NAT
  enable_dns_hostnames   = true
  enable_dns_support     = true

  create_database_subnet_route_table     = true
  create_database_internet_gateway_route = false   # subnet data không có đường ra
}
```

Các quyết định: subnet private `/19` cho task Fargate; ba NAT Gateway (một mỗi AZ) cho production, chấp nhận chi phí gấp ba so với một NAT; môi trường dev dùng `single_nat_gateway = true` để tiết kiệm, chấp nhận mất đường ra khi AZ đó lỗi. Subnet database không có route ra Internet. Kiểm chứng sau khi tạo: `aws ec2 describe-route-tables` cho từng lớp subnet, xem route `0.0.0.0/0` trỏ đúng đích.

### 4.2 Security Group theo chuỗi gọi

```hcl
resource "aws_security_group" "alb" {
  name   = "sg-alb"
  vpc_id = module.vpc.vpc_id
  ingress {
    from_port   = 443
    to_port     = 443
    protocol    = "tcp"
    cidr_blocks = ["0.0.0.0/0"]
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "catalog" {
  name   = "sg-catalog"
  vpc_id = module.vpc.vpc_id
  ingress {
    from_port       = 8080
    to_port         = 8080
    protocol        = "tcp"
    security_groups = [aws_security_group.alb.id]      # chỉ ALB gọi được catalog
  }
  egress {
    from_port   = 0
    to_port     = 0
    protocol    = "-1"
    cidr_blocks = ["0.0.0.0/0"]
  }
}

resource "aws_security_group" "aurora" {
  name   = "sg-aurora"
  vpc_id = module.vpc.vpc_id
  ingress {
    from_port       = 5432
    to_port         = 5432
    protocol        = "tcp"
    security_groups = [aws_security_group.catalog.id, aws_security_group.order.id]
  }
}
```

Chỉ có Internet → ALB (443) → catalog (8080) → Aurora (5432). Không có quy tắc theo IP nội bộ, nên task mới với IP mới tự động được áp dụng. Lập trình viên cần truy cập database thì đi qua SSM Session Manager hoặc một bastion có Security Group riêng được thêm vào nguồn của `sg-aurora`, không mở cổng 5432 ra Internet. Egress của service để mở (`0.0.0.0/0`) là thực hành phổ biến; môi trường yêu cầu cao có thể giới hạn egress tới đúng endpoint và Security Group đích.

### 4.3 Endpoint cho S3, ECR và Logs

```hcl
module "endpoints" {
  source  = "terraform-aws-modules/vpc/aws//modules/vpc-endpoints"
  version = "~> 5.0"
  vpc_id  = module.vpc.vpc_id

  endpoints = {
    s3      = { service = "s3", service_type = "Gateway", route_table_ids = module.vpc.private_route_table_ids }
    ecr_api = { service = "ecr.api", private_dns_enabled = true, subnet_ids = module.vpc.private_subnets }
    ecr_dkr = { service = "ecr.dkr", private_dns_enabled = true, subnet_ids = module.vpc.private_subnets }
    logs    = { service = "logs",    private_dns_enabled = true, subnet_ids = module.vpc.private_subnets }
  }
  security_group_ids = [aws_security_group.endpoints.id]   # cho phép 443 từ dải private
}
```

Kéo image từ ECR cần cả ba: `ecr.api` (xác thực, metadata), `ecr.dkr` (registry), và **S3** (các layer image nằm trong S3). Thiếu gateway endpoint S3, layer vẫn đi qua NAT. Kết quả đo ở ShopNow (số liệu minh hoạ): dữ liệu qua NAT giảm khoảng 70% sau khi thêm bốn endpoint, vì phần lớn là kéo image khi deploy, ghi log và đọc ảnh S3. Interface endpoint có phí theo giờ mỗi AZ, nên với môi trường dev ít lưu lượng có thể không đáng.

### 4.4 Điều tra kết nối bằng Flow Logs

Bật Flow Logs cho VPC ghi vào CloudWatch Logs hoặc S3. Khi service order không kết nối được Aurora, truy vấn Logs Insights:

```text
fields @timestamp, srcAddr, dstAddr, dstPort, action
| filter dstPort = 5432 and srcAddr like /^10\.0\.(3[2-9]|[4-9][0-9])\./
| stats count(*) by srcAddr, action
| sort count(*) desc
```

`action = REJECT` nghĩa là Security Group hoặc NACL chặn: kiểm tra `sg-aurora` có nguồn `sg-order` chưa. Không có dòng nào nghĩa là gói tin không tới được (sai route, sai DNS, ứng dụng kết nối nhầm địa chỉ). Flow Logs không ghi nội dung gói tin, chỉ metadata luồng, và có độ trễ vài phút. Với lưu lượng lớn, Flow Logs tốn tiền ghi log; lưu vào S3 và truy vấn bằng Athena rẻ hơn CloudWatch Logs.

### 4.5 Reachability Analyzer trước khi đổi cấu hình

Thay vì thử và sai, **VPC Reachability Analyzer** phân tích tĩnh đường đi giữa hai tài nguyên (ví dụ ENI của task order và ENI của Aurora) và chỉ ra thành phần chặn (route, Security Group, NACL). ShopNow chạy nó trong pipeline sau mỗi thay đổi Terraform về mạng cho vài cặp quan trọng: ALB tới từng service, service tới Aurora, service tới endpoint S3. Phân tích tính phí mỗi lần chạy, nên chỉ chạy cho các cặp cốt lõi.

### 4.6 Theo dõi NAT Gateway

Ba metric CloudWatch của NAT Gateway cần cảnh báo:

- `BytesOutToDestination`, `BytesInFromDestination`: lưu lượng (tương ứng chi phí); tăng đột biến là dấu hiệu có thứ gì đó đang tải dữ liệu qua NAT (kéo image, gọi S3 không qua endpoint).
- `ErrorPortAllocation`: lỗi cấp phát cổng khi quá nhiều kết nối đồng thời tới cùng đích; bất kỳ giá trị nào khác 0 là sự cố đang xảy ra.
- `ActiveConnectionCount`: số kết nối đang mở, xem xu hướng.

Kết hợp Cost Explorer lọc theo usage type `NatGateway-Bytes` để thấy chi phí theo ngày. Khi lưu lượng NAT tăng, dùng Flow Logs của ENI NAT Gateway để biết task nào gửi nhiều nhất tới đích nào.

### 4.7 Kiểm thử khả năng chịu lỗi AZ của mạng

Kiểm tra ba điều trên staging: mỗi AZ có NAT riêng (`aws ec2 describe-nat-gateways` theo subnet), route table private của AZ b không trỏ vào NAT của AZ a, và khi tạm xoá route tới NAT ở một AZ, task ở AZ khác vẫn gọi được API bên ngoài. Một lỗi hay gặp với VPC dựng tay là cả ba route table private cùng trỏ vào một NAT duy nhất: hoạt động bình thường cho tới ngày AZ đó gặp sự cố.

Kiểm tra thứ tư là các interface endpoint: mỗi endpoint phải có ENI ở cả ba AZ (tham số `subnet_ids` chứa đủ ba subnet private). Endpoint chỉ đặt ở một AZ thì khi AZ đó lỗi, task ở AZ khác vẫn phân giải tên dịch vụ ra IP của ENI ở AZ hỏng và không kéo được image hay ghi được log. Lệnh `aws ec2 describe-vpc-endpoints --query 'VpcEndpoints[].{svc:ServiceName,subnets:SubnetIds}'` cho thấy ngay endpoint nào thiếu AZ, trước khi một sự cố thật làm lộ ra điều đó.

### 4.8 Lập trình viên truy cập database mà không mở cổng

Lập trình viên đôi khi cần chạy truy vấn trên Aurora staging hoặc production (chỉ đọc). Thay vì mở cổng 5432 hay dựng bastion có SSH, ShopNow dùng **SSM Session Manager** chuyển tiếp cổng qua một task hoặc instance nhỏ trong subnet private:

```bash
# Máy dev đã đăng nhập SSO với quyền được phép dùng Session Manager
aws ssm start-session --profile staging \
  --target i-0abc123def4567890 \
  --document-name AWS-StartPortForwardingSessionToRemoteHost \
  --parameters '{"host":["shopnow-staging.cluster-ro-xxxx.ap-southeast-1.rds.amazonaws.com"],
                 "portNumber":["5432"],"localPortNumber":["15432"]}'

# Cửa sổ khác: kết nối như database cục bộ
psql "host=localhost port=15432 dbname=shopnow user=readonly_an sslmode=require"
```

Vì sao cách này tốt hơn: không có cổng nào mở ra Internet (instance trung gian chỉ cần kết nối ra tới endpoint SSM, qua NAT hoặc interface endpoint); quyền truy cập do IAM quyết định theo từng người; mọi phiên được ghi lại trong CloudTrail và có thể ghi log phiên. Security Group của Aurora chỉ cần thêm Security Group của instance trung gian làm nguồn. Endpoint `cluster-ro` (reader) được dùng mặc định để truy vấn của người không làm chậm writer. Kiểm chứng: thử kết nối từ một máy ngoài VPC tới cổng 5432 của Aurora phải thất bại, còn qua Session Manager thì thành công.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hoá đơn NAT Gateway tăng gấp nhiều lần

- **Triệu chứng:** dòng "NAT Gateway - data processed" chiếm phần lớn hoá đơn mạng.
- **Nguyên nhân:** task kéo image lớn mỗi lần deploy, đọc S3, gửi log đều đi qua NAT vì không có endpoint; một job sao lưu đẩy hàng TB lên S3 qua NAT.
- **Phát hiện:** Cost Explorer theo usage type; metric `BytesOutToDestination`; Flow Logs của ENI NAT.
- **Khắc phục:** gateway endpoint cho S3 và DynamoDB, interface endpoint cho ECR và Logs.
- **Phòng ngừa:** endpoint là một phần của module VPC chuẩn; cảnh báo chi phí NAT theo ngày.

### 5.2 Database mở ra Internet

- **Triệu chứng:** log database đầy các lần đăng nhập thất bại từ IP lạ; công cụ quét bảo mật cảnh báo.
- **Nguyên nhân:** Aurora ở subnet public với "publicly accessible" bật, Security Group mở `0.0.0.0/0` cổng 5432.
- **Phát hiện:** AWS Config rule, Security Hub, IAM Access Analyzer (với tài nguyên chia sẻ), quét Security Group có `0.0.0.0/0` trên cổng database.
- **Khắc phục:** chuyển sang subnet isolated, tắt public access, Security Group theo nguồn là SG của service.
- **Phòng ngừa:** module chuẩn không có lựa chọn public cho database; kiểm tra tự động trong pipeline.

### 5.3 Hết IP trong subnet khi scale

- **Triệu chứng:** đợt sale, ECS báo không chạy được task mới; sự kiện service có lỗi về ENI hoặc không đủ địa chỉ IP.
- **Nguyên nhân:** subnet `/24` (251 IP dùng được) cho Fargate; deploy rolling cần gấp đôi số task trong chốc lát, cộng endpoint và Lambda trong cùng subnet.
- **Phát hiện:** metric `AvailableIpAddressCount` của subnet (qua `describe-subnets`); sự kiện ECS.
- **Khắc phục:** thêm subnet mới từ dải phụ của VPC, thêm vào cấu hình service.
- **Phòng ngừa:** subnet compute rộng (`/19` trở lên), cảnh báo khi số IP trống dưới ngưỡng.

### 5.4 NAT Gateway hết cổng khi gọi một API bên ngoài

- **Triệu chứng:** giờ cao điểm, một phần lời gọi tới cổng thanh toán bị timeout kết nối; API khác vẫn bình thường.
- **Nguyên nhân:** mỗi request mở kết nối mới (không dùng connection pool, không keep-alive), số kết nối đồng thời tới cùng IP và cổng đích vượt giới hạn mỗi IP của NAT.
- **Phát hiện:** metric `ErrorPortAllocation` khác 0.
- **Khắc phục:** thêm IP phụ cho NAT Gateway.
- **Phòng ngừa:** HTTP client có connection pool và keep-alive cho mọi API bên ngoài; theo dõi `ActiveConnectionCount`.

### 5.5 NACL tuỳ chỉnh chặn phản hồi

- **Triệu chứng:** sau khi thêm NACL "chặt chẽ" cho subnet private, task không gọi được API bên ngoài và ECR, dù Security Group đúng; kết nối TCP được thiết lập rồi treo hoặc không bao giờ thiết lập.
- **Nguyên nhân:** NACL không trạng thái; chỉ mở chiều ra cổng 443 mà quên chiều vào dải cổng tạm cho phản hồi.
- **Phát hiện:** Flow Logs thấy `REJECT` ở chiều vào với cổng đích cao (1024–65535); Reachability Analyzer.
- **Khắc phục:** thêm quy tắc inbound cho dải cổng tạm.
- **Phòng ngừa:** dùng Security Group làm cơ chế chính, giữ NACL mặc định trừ khi có lý do cụ thể.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Số NAT Gateway | Một mỗi AZ (production) | Chi phí gấp số AZ; một NAT rẻ hơn nhưng là điểm lỗi đơn và phí chéo AZ |
| Endpoint | Gateway cho S3/DynamoDB luôn có; interface khi lưu lượng lớn hoặc không có NAT | Interface endpoint có phí theo giờ mỗi AZ |
| Security Group hay NACL | Security Group theo tham chiếu SG | NACL chỉ cho trường hợp chặn theo dải ở mức subnet |
| Kích thước subnet | Rộng cho compute | Tốn dải địa chỉ, cần quy hoạch toàn công ty |
| Peering hay Transit Gateway | Peering khi ít VPC; Transit Gateway khi nhiều | Transit Gateway có phí theo giờ và theo GB |

## 7. Góc phỏng vấn

:::interview "Security Group khác Network ACL ở những điểm nào?"
Security Group gắn với ENI (từng tài nguyên), chỉ có quy tắc cho phép, có trạng thái (phản hồi tự được cho qua), nguồn có thể là Security Group khác nên diễn tả được "ai gọi ai" không phụ thuộc IP. NACL gắn với subnet, có cả cho phép và chặn, xét theo số thứ tự, không trạng thái nên phải mở cả dải cổng tạm cho phản hồi. Thực tế dùng Security Group làm chính, NACL để chặn dải IP ở mức subnet. Bị trừ điểm: nói NACL có trạng thái.
:::

:::interview "Thiết kế public/private subnet, NAT Gateway và VPC endpoint cho microservices."
Ba lớp subnet trên ba AZ: public (route tới Internet Gateway) chứa ALB và NAT; private (route tới NAT cùng AZ) chứa task; isolated (không route ra ngoài) chứa database, cache. Subnet compute rộng vì mỗi task Fargate một IP. Một NAT mỗi AZ để chịu lỗi và tránh phí chéo AZ. Gateway endpoint cho S3, DynamoDB (miễn phí), interface endpoint cho ECR, Logs, STS khi lưu lượng lớn để giảm phí NAT. Security Group theo chuỗi ALB → service → database. Flow Logs và Reachability Analyzer để điều tra.
:::

:::interview "Vì sao chi phí NAT Gateway có thể tăng vọt? Giảm bằng VPC endpoint và cách khác thế nào?"
NAT tính phí theo giờ và theo mỗi GB xử lý; mọi lưu lượng từ subnet private ra ngoài VPC đều đi qua, kể cả tới dịch vụ AWS: kéo image ECR (layer nằm trên S3), đọc ghi S3, gửi log, gọi SQS. Giảm bằng gateway endpoint S3/DynamoDB (miễn phí), interface endpoint cho ECR, Logs, SQS khi lưu lượng đủ lớn, image nhỏ hơn và cache layer, tránh truyền dữ liệu lớn qua NAT. Phát hiện bằng Cost Explorer theo usage type, metric bytes của NAT, Flow Logs theo nguồn.
:::

## Key takeaways

- Quy hoạch CIDR không chồng lấn, subnet compute rộng vì mỗi task Fargate chiếm một IP.
- Ba lớp subnet trên ba AZ; một NAT Gateway mỗi AZ; database ở subnet không có đường ra.
- Security Group có trạng thái, tham chiếu SG theo chuỗi gọi; NACL không trạng thái, giữ mặc định.
- Gateway endpoint S3 và DynamoDB miễn phí; interface endpoint cho ECR và Logs giảm mạnh phí NAT.
- Theo dõi bytes và `ErrorPortAllocation` của NAT, IP trống của subnet; điều tra bằng Flow Logs.
