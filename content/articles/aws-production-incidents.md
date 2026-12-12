---
id: art-aws-production-incidents
slug: aws-production-incidents
title: "Sự cố AWS trên production: post-mortem về AZ, chi phí, quyền và giới hạn dịch vụ"
summary: "Tám post-mortem thực chiến trên AWS (mất AZ dù multi-AZ, hoá đơn NAT x10, Lambda cạn concurrency, lộ access key, RDS đầy đĩa), năm sai lầm làm sự cố nặng hơn, runbook 10 phút đầu và checklist phòng ngừa."
topic: aws
subtopic: "Sự cố"
level: expert
readTimeMin: 26
tags: [aws, incident, post-mortem, lambda-concurrency, nat-gateway, access-key, service-quota]
updatedAt: 2026-12-12
relatedQuestions: [q-aws-34, q-aws-35, q-aws-36]
relatedArticles: [aws-high-availability-dr, aws-observability-cost, aws-load-balancing-autoscaling, aws-iam-basics, redis-production-incidents]
---

Chạy hệ thống Java/Spring trên AWS vài năm, bạn sẽ nhận ra những sự cố làm đội ngũ mất ngủ hiếm khi đến từ "AWS sập". Chúng gần như luôn rơi vào ba họ đặc thù của cloud: **giới hạn dùng chung** bị một thành phần nền chiếm hết, **chi phí** chảy máu im lặng cả tuần không ai hay, và **phụ thuộc ẩn / lộ quyền** khiến hệ thống tưởng an toàn vẫn sập hoặc mất hàng chục nghìn đô. Bài này tổng hợp 8 post-mortem minh hoạ dựng từ các sự cố AWS kinh điển, chỉ rõ cơ chế lan rộng, các sai lầm khi ứng cứu và runbook 10 phút đầu.

*(Đã quen mô hình post-mortem? Bạn có thể đi thẳng vào các nhóm sự cố từ Mục 2–4, xem 5 sai lầm khi ứng cứu ở Mục 5 hoặc Runbook 10 phút đầu ở Mục 6.)*

## 1. Bối cảnh và bức tranh sự cố trên AWS

### 1.1 Thực tế sau 2 năm vận hành trên AWS

Trong hai năm vận hành trên AWS, **ShopNow** ghi nhận khoảng 30 sự cố đáng kể (số liệu minh hoạ phản ánh tỷ lệ thường gặp ở các đội backend):

- **Chỉ 2 sự cố** xuất phát từ lỗi phía AWS (một Availability Zone gặp lỗi mạng, một sự cố dịch vụ cấp Region).
- **Phần lớn còn lại** đến từ cách đội ngũ cấu hình AWS: một tài nguyên nằm lẻ ở một AZ, một hàm Lambda nền chiếm sạch concurrency của cả account, một access key cũ bị quên từ 3 năm trước, một ổ đĩa không gắn cảnh báo, hay một job đẩy dữ liệu chạy vòng qua NAT Gateway.
- **3 sự cố thuần chi phí:** khách hàng không thấy lỗi nào, nhưng hoá đơn cuối tháng đội thêm hàng nghìn đô.
- **Khoảng 1/3 sự cố nặng thêm vì thao tác ứng cứu vội:** nới giới hạn concurrency làm sập luôn database phía sau, hoặc xoá ngay access key bị lộ trước khi kịp truy vết CloudTrail.

Vì vậy, bên cạnh log/metric ứng dụng (xem [Sự cố Redis](redis-production-incidents) về quy trình post-mortem), điều tra sự cố trên AWS luôn cần thêm **3 nguồn dữ liệu đặc thù**: **AWS Health** (sự kiện từ AWS bắn qua EventBridge để biết lỗi ở ta hay ở AWS), **CloudTrail** (ai vừa sửa gì, lúc nào, từ IP nào) và **Cost Explorer / Cost Anomaly Detection** (đo thiệt hại chi phí và phát hiện vòng lặp đốt tiền).

### 1.2 Mô hình tư duy: Account + Region là một hộp tài nguyên dùng chung

Điểm cốt lõi cần nhớ khi thiết kế trên AWS là **bán kính ảnh hưởng (blast radius)** theo cấp account và Region:

```text
+-------- AWS Account + Region (hộp tài nguyên dùng chung) --------+
| [Pool chung: Lambda 1.000 | Fargate vCPU | KMS API quota]        |
|      ^                                           ^               |
|      | (chiếm 950/1.000 khi có backlog)          | (bị throttle) |
| [Lambda nhập dữ liệu / Staging load test]  [API giỏ hàng / Prod] |
+------------------------------------------------------------------+
```

Mọi thành phần trong cùng một account và Region dùng chung trần Lambda concurrency, quota vCPU Fargate, hạn mức gọi API dịch vụ và ngân sách. Một tác vụ nền hoặc môi trường staging chạy quá tay hoàn toàn có thể làm cạn tài nguyên của luồng khách hàng trên production, dù hai bên không gọi nhau một dòng code nào.

## 2. Nhóm sự cố 1: Giới hạn dùng chung, Throttling và Retry storm

### 2.1 Post-mortem #1: Lambda nhập dữ liệu chiếm sạch concurrency, API giỏ hàng lỗi 40%

- **Tác động:** 22 phút đúng giờ cao điểm (20:00), thao tác thêm vào giỏ hàng lỗi ~40%.
- **Cơ chế lan rộng:** Mọi hàm Lambda trong một account/Region dùng chung pool **account concurrency** (mặc định 1.000, account mới có thể thấp hơn). Hàm không đặt **reserved concurrency** (phần dành riêng đồng thời là trần tối đa) sẽ lấy từ pool chung.

```flow
title: Hàm nền chiếm hết account concurrency, API khách hàng bị throttle
actors: SQS (2 triệu msg), Lambda nhập dữ liệu, Pool concurrency (1.000), Lambda API giỏ hàng
SQS (2 triệu msg) -> Lambda nhập dữ liệu: event source mapping scale nhanh | Job đối tác đẩy 2 triệu message lúc 20:00.
Lambda nhập dữ liệu -> Pool concurrency (1.000): chiếm 950 môi trường | Không có trần concurrency.
Lambda API giỏ hàng -> Pool concurrency (1.000): cần 200 môi trường giờ cao điểm
Pool concurrency (1.000) -x Lambda API giỏ hàng: TooManyRequestsException | API Gateway trả lỗi về cho khách.
note: Khắc phục & phòng ngừa: đặt reserved concurrency cho API + maximum_concurrency cho SQS mapping
Lambda nhập dữ liệu -> Lambda nhập dữ liệu: đặt trần 50–100 | Backlog chạy chậm lại, API khách hồi phục ngay.
```

- **Dòng thời gian & biến cố phụ:** 20:03 API giỏ hàng bị throttle. 20:10 người trực vội tăng tay reserved concurrency cho hàm giỏ hàng — nhưng không đặt trần cho hàm nhập dữ liệu; 950 instance hàm nhập dữ liệu mở kết nối ồ ạt làm Aurora chạm `max_connections`, kéo sập thêm cả các service ECS khác. 20:22 đặt reserved concurrency hàm nhập dữ liệu về 50 → toàn hệ thống hồi phục.
- **Phòng ngừa triệt để:** đặt **reserved concurrency** cho mọi hàm API mặt tiền; cấu hình `maximum_concurrency` trên SQS event source mapping cho mọi hàm nền; bắt mọi Lambda ghi DB đi qua **RDS Proxy**; gắn alarm `ConcurrentExecutions` ở 80% quota và `Throttles` theo từng hàm.

### 2.2 Post-mortem #2: Staging load test làm Production không scale được

- **Tác động:** 15 phút đầu khung giờ sale, service catalog không mở thêm được task Fargate, độ trễ tăng vọt.
- **Nguyên nhân gốc:** Môi trường staging dùng chung AWS account với production đang chạy load test lớn, ăn gần hết quota vCPU Fargate của Region.
- **Phòng ngừa:** Tách account riêng cho từng môi trường (dev / staging / prod) bằng AWS Organizations; gắn alarm mức sử dụng Service Quotas ở 80%; cấm chạy load test lớn sát khung giờ sale.

### 2.3 Bẫy đi kèm: Throttling và Retry storm

Khi một dịch vụ AWS (DynamoDB, KMS, SQS, STS) trả lỗi **throttling**, AWS SDK v2 mặc định đã tự retry kèm exponential backoff, jitter và token bucket phía client. Sai lầm rất hay gặp ở code Java/Spring là lập trình viên bọc thêm một lớp retry nữa bằng Resilience4j hoặc vòng lặp `for`: **3 lần của ứng dụng × 3 lần của SDK = 9 request** cho mỗi thao tác. Hàng trăm pod cùng nhân tải đúng lúc hạ tầng đang quá tải sẽ tạo thành **retry storm**.

Quy tắc phòng ngừa: **chỉ retry ở đúng một tầng** (ưu tiên để SDK lo), luôn có backoff + jitter + trần tổng thời gian; với API hay bị throttle, bật chế độ `RetryMode.ADAPTIVE` của AWS SDK v2 để client tự giảm tốc khi thấy dấu hiệu throttling, kết hợp cache hoặc gom batch.

## 3. Nhóm sự cố 2: Hạ tầng "Multi-AZ giả" và Dữ liệu

### 3.1 Post-mortem #3: Mất 1 AZ, hệ thống "Multi-AZ" vẫn sập 47 phút

- **Tác động:** 47 phút gần như mọi API lỗi hoặc timeout; lượng đặt hàng giảm 85%.
- **Dòng thời gian:** 10:12 AWS Health báo lỗi mạng ở `ap-southeast-1a`. 10:13 tỷ lệ lỗi dựng đứng ở mọi service, kể cả các task ECS đang chạy khoẻ ở AZ `b` và `c`. 10:25 tìm ra hai **phụ thuộc một AZ ẩn (single-AZ dependency)**: cả 3 route table private đều trỏ ra **duy nhất 1 NAT Gateway** đặt ở AZ `a` (khiến các pod ở AZ `b`, `c` mất kết nối ra cổng thanh toán/SMS), và ElastiCache primary nằm ở AZ `a` nhưng chưa bật auto-failover. 10:40 tạo NAT mới ở AZ `b` và sửa route table — mất tới 12 phút vì **control plane AWS thường chậm hơn data plane** khi đang có sự cố diện rộng. 10:59 hệ thống hồi phục.
- **Các phụ thuộc một AZ ẩn khác rất dễ sót:** Interface VPC Endpoint (ECR, CloudWatch Logs) chỉ gắn 1 subnet; Aurora chỉ có writer không có reader ở AZ khác; task ECS bị dồn vào 1 AZ vì subnet ở AZ kia hết địa chỉ IP.
- **Phòng ngừa:** Áp dụng nguyên lý **ổn định tĩnh (static stability)** — hệ thống phải đủ năng lực chịu tải khi mất 1 AZ mà *không* cần gọi control plane để tạo thêm tài nguyên lúc đang cháy (1 NAT Gateway và endpoint cho mỗi AZ, ElastiCache & Aurora Multi-AZ có auto-failover, dư năng lực ở các AZ còn lại). Chạy script/AWS Config hằng tuần kiểm kê tài nguyên theo AZ, và diễn tập ngắt 1 AZ định kỳ bằng **AWS Fault Injection Service (FIS)**.

### 3.2 Post-mortem #4: RDS đầy đĩa lúc nửa đêm (35 phút lỗi ghi)

- **Tác động:** 35 phút toàn bộ thao tác ghi của service báo cáo đối tác bị từ chối.
- **Nguyên nhân gốc:** Một logical replication slot của công cụ CDC đã tắt từ vài tuần trước nhưng không xoá; PostgreSQL tiếp tục giữ WAL không giới hạn đến khi đầy cứng đĩa, trong khi storage autoscaling chưa bật và không có alarm dung lượng.
- **Phòng ngừa:** Bật storage autoscaling (có trần tối đa); đặt alarm `FreeStorageSpace` < 20% và alarm `OldestReplicationSlotLag`; cấu hình `max_slot_wal_keep_size` để chặn WAL phình vô hạn (đánh đổi: nếu CDC dừng quá lâu, slot bị vô hiệu hoá và phải snapshot lại).

### 3.3 Post-mortem #5: Aurora failover 30 giây nhưng Java app lỗi 4 phút

- **Tác động:** 4 phút lỗi ghi đơn hàng trong đợt bảo trì có failover.
- **Nguyên nhân gốc:** Mặc dù Aurora chuyển writer mới trong ~30 giây, ứng dụng Spring Boot vẫn lỗi vì **JVM cache DNS** quá lâu và HikariCP giữ kết nối chết tới writer cũ.
- **Phòng ngừa:** Dùng **AWS Advanced JDBC Wrapper** (nhận biết topology cụm Aurora để chuyển hướng kết nối nhanh), kết hợp diễn tập failover hằng quý có đo thời gian hồi phục đầu cuối từ góc nhìn ứng dụng.

## 4. Nhóm sự cố 3: Chi phí "chảy máu im lặng" và Lộ quyền

### 4.1 Post-mortem #6: Hoá đơn NAT Gateway gấp 10 lần (+9.000 USD)

- **Tác động:** Chi phí tháng tăng thêm ~9.000 USD (số liệu minh hoạ), không ảnh hưởng người dùng.
- **Phát hiện & nguyên nhân:** Cost Anomaly Detection báo động vào ngày thứ 3 của tháng. Một job backup mới chạy từ task trong subnet private đẩy 4 TB dữ liệu mỗi đêm lên S3; VPC staging mới tạo lại thiếu **Gateway VPC Endpoint cho S3**, khiến toàn bộ 4 TB/đêm đi vòng qua NAT Gateway và bị tính phí theo từng GB xử lý.
- **Phòng ngừa:** Đóng cứng Gateway Endpoint cho S3 và DynamoDB vào module VPC Terraform chuẩn (không cho tắt tùy chọn); gắn alarm trên metric `BytesOutToDestination` của mỗi NAT; đặt AWS Budgets theo ngày cho từng tag `env` và review chi phí truyền dữ liệu trước khi rollout mọi job batch lớn.

### 4.2 Post-mortem #7: Poison message lặp đốt tiền gấp 3 và che lấp lỗi thật

- **Tác động:** Chi phí Lambda và SQS tăng gấp 3 trong hai tuần; một lỗi thật của consumer email bị chìm nghỉm trong biển log lỗi lặp.
- **Nguyên nhân gốc:** Hàng đợi email không có **Dead-Letter Queue (DLQ)**. Sau một lần đổi schema, vài message sai định dạng bị giao đi giao lại liên tục suốt 14 ngày retention, mỗi lần kích hoạt một lượt chạy Lambda. Alarm tỷ lệ lỗi bật đỏ suốt tuần khiến đội ngũ bị "chai cảm giác" (alert fatigue) và bỏ qua luôn lỗi thật.
- **Các vòng lặp đốt tiền tương tự trên cloud:** Lambda kích hoạt bởi S3 nhưng lại ghi file đầu ra vào chính prefix kích hoạt nó (dù Lambda đã có cơ chế phát hiện vòng lặp đệ quy cho một số tổ hợp SQS/SNS, nó không bắt được vòng lặp qua API tự viết); hoặc một lỗi lặp đẻ hàng GB log / custom metric có dimension mới mỗi giây.
- **Phòng ngừa:** Mọi queue bắt buộc phải có DLQ trong module chuẩn, gắn alarm khi số message trong DLQ > 0; bật `ReportBatchItemFailures` cho Lambda đọc SQS; gắn **anomaly detection trên lưu lượng gọi** (`Invocations`, `NumberOfMessagesSent`) thay vì chỉ cảnh báo theo tỷ lệ lỗi.

### 4.3 Post-mortem #8: Access key lộ trên GitHub bị đào tiền ảo (+14.000 USD)

- **Tác động:** ~14.000 USD chi phí EC2 GPU ở ba Region ShopNow không dùng (`sa-east-1`, `eu-north-1`, `ap-south-1`, số liệu minh hoạ). May mắn không lộ dữ liệu khách vì key không có quyền đọc S3 production.
- **Dòng thời gian:** Từ lúc push nhầm key lên repo công khai đến khi kẻ xấu dựng máy đào tiền ảo và cài cửa sau chỉ mất **20 phút**:

```flow
title: Access key lộ trên GitHub: từ lúc đẩy code tới khi bị chiếm quyền
actors: Lập trình viên, GitHub công khai, Bot quét của kẻ xấu, Account AWS
Lập trình viên -> GitHub công khai: push script thử nghiệm chứa AKIA... | 14:00 (key cũ tạo 3 năm trước của legacy-uploader).
Bot quét của kẻ xấu -> GitHub công khai: quét liên tục mọi commit công khai | Phát hiện chỉ sau vài phút.
Bot quét của kẻ xấu -> Account AWS: chạy sts get-caller-identity & dò quyền | Key có quyền tạo EC2 ở mọi Region.
Bot quét của kẻ xấu -> Account AWS: dựng EC2 GPU ở 3 Region lạ + tạo user cửa sau support-admin | 14:20.
Account AWS -> Lập trình viên: GuardDuty mức High & cảnh báo AWS | 16:05 đội trực nhận cảnh báo.
Lập trình viên -> Account AWS: vô hiệu hoá key, truy vết CloudTrail, xoá EC2 & user cửa sau | Xử lý đúng thứ tự (Mục 5.1).
note: AWS có thể tự gắn policy hạn chế khi phát hiện key lộ, nhưng không thay được bước điều tra và dọn cửa sau
```

- **Phòng ngừa:** Bỏ hoàn toàn IAM user có access key dài hạn (chuyển sang IAM Role / OIDC); chạy credential report xoá mọi key không dùng quá 90 ngày; bật **SCP (Service Control Policy)** chặn toàn bộ Region ngoài danh sách cho phép và cấm tạo IAM user/access key mới; đẩy finding mức High của **GuardDuty** thẳng vào kênh trực phản hồi trong 15 phút; bật secret scanning trên mọi repo.

## 5. Sai lầm phổ biến KHI ĐANG XỬ LÝ sự cố

Một phần ba sự cố trở nên tồi tệ hơn không phải vì lỗi gốc mà vì phản xạ xử lý sai trong lúc hoảng loạn:

### 5.1 Xoá ngay access key bị lộ trước khi điều tra

- **Triệu chứng:** Key vừa lộ bị xoá lập tức, đến lúc điều tra thì mất mốc tra cứu nhanh theo `accessKeyId`, khó khẳng định kẻ xấu đã tạo thêm user cửa sau nào chưa.
- **Nguyên nhân:** Phản xạ "xoá cho yên tâm" thay vì vô hiệu hoá.
- **Cách phát hiện:** Thiếu danh sách đầy đủ hành động theo key trong quá trình lập báo cáo sự cố.
- **Cách sửa:** Luôn đặt trạng thái **`Inactive`** trước (ngắt quyền dùng ngay lập tức mà vẫn giữ đủ metadata), truy vết toàn bộ lịch sử CloudTrail ở mọi Region, xoá tài nguyên và cửa sau, cuối cùng mới xoá key.

### 5.2 Nới trần giới hạn làm sập tầng phía sau

- **Triệu chứng:** Thấy Lambda bị throttle liền tăng concurrency; vài phút sau Aurora chạm `max_connections`, kéo sập hàng loạt service khác.
- **Nguyên nhân:** Quên rằng throttling ở tầng trên thực chất đang làm lá chắn bảo vệ database yếu hơn bên dưới.
- **Cách phát hiện:** Lỗi DB/downstream bùng lên ngay sau thời điểm tăng quota hoặc concurrency.
- **Cách sửa:** Trả giới hạn về cũ, bóp đúng thành phần nền gây tải (như đặt trần cho job nhập dữ liệu ở Mục 2.1). Ghi chú rõ trong runbook giới hạn nào đang bảo vệ tầng nào.

### 5.3 Xoá vội tài nguyên đắt tiền khi cắt chi phí mà không lưu dữ liệu

- **Triệu chứng:** Để chặn hoá đơn tăng, xoá thẳng một cluster tưởng là môi trường thử nghiệm — hoá ra chứa dữ liệu của một tính năng đang pilot với khách thật.
- **Nguyên nhân:** Tài nguyên không có tag `owner`/`env` rõ ràng, không kiểm tra trước khi xoá.
- **Cách phát hiện:** Đội sản phẩm báo mất dữ liệu ngay sau thao tác dọn dẹp.
- **Cách sửa:** Luôn **stop hoặc scale về 0** trước thay vì terminate/delete; luôn chụp final snapshot; bắt buộc gắn tag `owner` và bật deletion protection cho mọi DB.

### 5.4 Không kiểm tra AWS Health và không mở support case sớm

- **Triệu chứng:** Cả đội mất 2 tiếng đọc code và rollback trong vô vọng khi nguyên nhân nằm ở một dịch vụ AWS trong Region (Health Dashboard công khai thường cập nhật chậm hơn sự kiện riêng trong account).
- **Nguyên nhân:** Quên kiểm tra AWS Health trong 10 phút đầu.
- **Cách phát hiện:** Sau khi sự cố qua đi mới thấy thông báo trong AWS Health.
- **Cách sửa:** Đẩy sự kiện AWS Health qua EventBridge thẳng vào kênh trực; với gói Business Support trở lên, mở case mức độ nghiêm trọng cao ngay khi nghi lỗi hạ tầng AWS.

### 5.5 Hotfix tay trên AWS Console rồi quên đưa vào Terraform

- **Triệu chứng:** NAT Gateway tạo tay lúc cứu cháy vẫn chạy nhưng không nằm trong Terraform state; lần `terraform apply` tuần sau tự động xoá nó hoặc tạo trùng gây lỗi lại.
- **Nguyên nhân:** Sửa tay khẩn cấp trên Console nhưng không đồng bộ lại vào Infrastructure as Code (IaC).
- **Cách phát hiện:** `terraform plan` báo thay đổi lạ (drift).
- **Cách sửa:** Quy định bắt buộc trong mọi post-mortem: mọi thay đổi tay trên Console phải được `terraform import` hoặc đưa lại vào code trong vòng 24 giờ.

## 6. Trade-off phòng thủ và Runbook 10 phút đầu

### 6.1 Đánh đổi của các lớp phòng thủ

Không có lớp phòng thủ nào miễn phí — hãy chọn theo mức độ rủi ro và bài học từ sự cố thật thay vì bật tất cả cùng lúc:

| Lớp phòng thủ | Ngăn được họ sự cố | Chi phí / Đánh đổi phải trả |
|---|---|---|
| **Account riêng theo môi trường** | Tranh quota, nhầm thao tác lên prod | Thêm công quản trị AWS Organizations & mạng chéo account |
| **Reserved concurrency cho API** | Hàm nền chiếm sạch pool Lambda | Trừ bớt phần concurrency chung, đặt trần mở rộng cho chính hàm đó |
| **Ổn định tĩnh (Static stability)** | Sập khi mất 1 AZ & control plane chậm | Dư tải ở các AZ còn lại (ví dụ chạy 3 AZ phải gánh tải với 2 AZ → +50% compute) |
| **SCP chặn Region & chặn tạo key** | Lạm dụng key, dựng tài nguyên Region lạ | Có thể chặn nhầm dịch vụ global (như IAM/CloudFront ở `us-east-1`), phải test ở sandbox |
| **Cost Anomaly + Budget theo ngày** | Chảy máu chi phí im lặng | Cần người đọc và phản hồi; vẫn có độ trễ dữ liệu billing vài giờ đến 1 ngày |
| **Module Terraform chuẩn bắt buộc** | Quên VPC endpoint, DLQ, NAT mỗi AZ | Giảm độ linh hoạt cho các bài toán ngoại lệ |

### 6.2 Runbook 10 phút đầu cho mọi sự cố

Mọi sự cố đều nên bắt đầu bằng một quy trình 10 phút chuẩn hoá để người trực lúc 3 giờ sáng không phải đoán mò (và nhớ rằng **phần lớn sự cố trùng với một thay đổi vừa diễn ra**):

1. **Phút 0–2 (Nhận lệnh):** Xác nhận trên kênh sự cố, phân công rõ 1 người chỉ huy (Incident Commander — không trực tiếp gõ lệnh) và 1 người ghi dòng thời gian.
2. **Phút 2–5 (Khoanh phạm vi):** Ảnh hưởng 1 service hay nhiều service? 1 AZ hay cả Region (nhìn dashboard phân theo AZ)? Bắt đầu chính xác lúc nào?
3. **Phút 5–7 (Soi thay đổi gần nhất):** Kiểm tra lịch sử deploy 2 giờ qua, CloudTrail sự kiện ghi (thay đổi Terraform/IAM/route table), bật tắt feature flag. Nếu trùng thời điểm sự cố, ưu tiên **rollback ngay** thay vì ngồi sửa tiếp.
4. **Phút 7–9 (Kiểm tra AWS):** Xem sự kiện AWS Health cho Region/dịch vụ liên quan; nếu nghi lỗi phía AWS thì mở support case mức cao.
5. **Phút 9–10 (Giảm tác động & thông báo):** Thực thi biện pháp cắt máu đầu tiên (rollback, bóp tải hàm nền, chuyển đọc sang replica) và cập nhật trạng thái cho các bên liên quan.

### 6.3 Tự động hoá phản ứng an toàn và Game day hằng quý

- **Tự động hoá bước cắt máu đầu tiên (EventBridge + Lambda)** chỉ cho các hành động **an toàn và đảo ngược được**: ví dụ GuardDuty phát hiện role bất thường → gắn policy từ chối các phiên cấp trước thời điểm hiện tại; Lambda có số lượt gọi tăng gấp 10 lần cùng giờ tuần trước → hạ reserved concurrency xuống mức thấp (không phải 0) để vừa giảm thiệt hại vừa không chết hẳn chức năng. Mọi thao tác tự động phải gửi tin vào kênh sự cố kèm **lệnh hoàn tác ngay**.
- **Đo MTTD theo nguồn phát hiện:** Mục tiêu là mọi sự cố ảnh hưởng khách hàng phải do **alarm** (đặc biệt là alarm nghiệp vụ như "đã thanh toán nhưng không có đơn", số đơn/phút sụt bất thường) phát hiện trước, không để khách hàng hay hoá đơn cuối tháng báo.
- **Game day hằng quý:** Chọn lại 1 post-mortem cũ để tái hiện trên staging (ngắt AZ bằng FIS, bơm backlog SQS lớn, giả lập key thử nghiệm) nhằm chắc chắn alarm còn bắn và runbook không bị lỗi thời.

## 7. Checklist phòng ngừa trước khi lên Production

Biến mọi mục dưới đây thành kiểm tra tự động (AWS Config rule, kiểm tra Terraform trên CI, script kiểm kê hằng tuần) thay vì dựa vào trí nhớ:

- **Đa AZ thực sự:** Mỗi AZ đều có NAT Gateway và VPC Endpoint riêng; ElastiCache và Aurora bật Multi-AZ + auto-failover; đủ năng lực chạy khi mất 1 AZ; đã diễn tập FIS ít nhất một lần trên staging.
- **Cô lập tài nguyên dùng chung:** Tách account dev/staging/prod; đặt reserved concurrency cho mọi Lambda API và `maximum_concurrency` cho mọi SQS trigger; gắn alarm Service Quotas ở mức 80%.
- **Chặn cháy chi phí:** Module VPC bắt buộc có Gateway Endpoint S3/DynamoDB; mọi SQS đều có DLQ + alarm DLQ > 0; bật Cost Anomaly Detection và budget theo ngày theo tag `env`.
- **Khoá chặt quyền:** Không còn IAM user/key dài hạn không dùng quá 90 ngày; SCP chặn Region không dùng và chặn tạo access key; GuardDuty High nối thẳng vào kênh trực; bật secret scanning trên Git.
- **Dữ liệu & ứng dụng Java:** RDS bật storage autoscaling có trần + alarm `FreeStorageSpace` & `OldestReplicationSlotLag`; dùng AWS Advanced JDBC Wrapper cho Aurora; chỉ retry ở một tầng với backoff + jitter.

## 8. Góc phỏng vấn

:::interview "Kể một sự cố AWS trên production bạn từng gặp hoặc biết: nguyên nhân và cách phòng tránh."
Trình bày theo đúng khung post-mortem chuyên nghiệp (không kể lan man):
1. **Bối cảnh & tác động có số liệu:** Ví dụ mất 1 AZ khiến hệ thống "Multi-AZ" vẫn sập 47 phút (đặt hàng giảm 85%), hoặc Lambda nhập dữ liệu chiếm 950/1.000 concurrency làm API giỏ hàng lỗi 40% trong 22 phút.
2. **Dòng thời gian & nguyên nhân gốc (điều kiện hệ thống, không đổ lỗi cá nhân):** Chỉ ra phụ thuộc 1 AZ ẩn (1 NAT Gateway duy nhất + ElastiCache không auto-failover) hoặc hàm nền không có trần concurrency dùng chung pool với API.
3. **Hành động phòng ngừa có kiểm chứng:** Không dừng ở "rút kinh nghiệm", nêu rõ rào chắn tự động đã thêm (module VPC chuẩn bắt buộc 1 NAT/AZ, script kiểm kê theo AZ, diễn tập FIS hằng tháng).

**Follow-up hay gặp:**
- *"Nếu làm lại, bạn phát hiện sự cố đó sớm hơn bằng cách nào?"* → Chuyển từ chờ khách báo sang alarm theo AZ và alarm nghiệp vụ (tỷ lệ thanh toán thành công, số đơn/phút so với tuần trước), đồng thời đổ sự kiện AWS Health vào kênh trực qua EventBridge.
- *"Hành động phòng ngừa nào của bạn đã được tự động hoá để không tái diễn?"* → Đóng cứng cấu hình bắt buộc (NAT mỗi AZ, VPC Endpoint, DLQ) vào module Terraform chung, thêm check trên CI và AWS Config rule báo drift hằng tuần.

**Bị trừ điểm:** kể không có số liệu tác động, đổ lỗi cho lập trình viên, hoặc kết luận bằng câu sáo rỗng "team sẽ cẩn thận hơn khi review".
:::

:::interview "Một Availability Zone gặp sự cố, hệ thống vẫn sập dù 'đã Multi-AZ': vì sao và thiết kế lại thế nào?"
Nguyên nhân thường nằm ở **phụ thuộc một AZ ẩn** và **thiếu ổn định tĩnh**:
- Toàn bộ subnet private trỏ ra duy nhất 1 NAT Gateway ở AZ bị lỗi; Interface Endpoint chỉ gắn 1 AZ; ElastiCache/Aurora không có bản dự phòng tự động ở AZ khác; hoặc task bị dồn vào 1 AZ do subnet khác hết IP.
- Các AZ còn lại không đủ năng lực gánh tải nên cố auto-scale, nhưng đúng lúc có sự cố thì **control plane AWS chậm hoặc lỗi** nên không tạo thêm được tài nguyên.

**Thiết kế lại:** 1 NAT và endpoint cho mỗi AZ; Aurora và ElastiCache Multi-AZ có auto-failover; thiết kế **ổn định tĩnh** (dư tải để mất 1 AZ vẫn chạy mượt không cần gọi control plane); kiểm kê tài nguyên theo AZ bằng công cụ và diễn tập bằng FIS.

**Follow-up hay gặp:**
- *"Ổn định tĩnh tốn thêm chi phí thế nào, khi nào đáng đầu tư?"* → Nếu chạy trên 3 AZ mà muốn chịu được mất 1 AZ không cần scale, bạn phải giữ mức dùng trung bình ≤ 66% (tốn thêm ~50% chi phí compute); nếu chạy 2 AZ thì phải dư tới 100%. Chỉ nên áp dụng cho luồng trọng yếu mang doanh thu (đặt hàng, thanh toán); các luồng phụ chấp nhận giảm tải hoặc scale dần.
- *"Diễn tập mất AZ an toàn trên production ra sao?"* → Chạy thành thục trên staging trước với FIS; trên production chỉ chạy vào giờ thấp điểm, có stop condition tự động huỷ thí nghiệm ngay khi tỷ lệ lỗi chạm ngưỡng nhỏ, đủ người trực và thông báo trước cho các bên liên quan.

**Bị trừ điểm:** chỉ nói "bật Multi-AZ cho RDS và ECS" mà quên NAT Gateway, VPC Endpoint, IP subnet và vấn đề control plane chậm khi scale.
:::

:::interview "Lambda hoặc AWS API bị throttle vì chạm service quota: phân tích và phòng tránh?"
Concurrency Lambda (mặc định 1.000/account/Region) và nhiều hạn mức dịch vụ khác là **tài nguyên dùng chung**. Một hàm nền xử lý backlog SQS lớn có thể hút cạn pool, làm các hàm API phục vụ người dùng văng `TooManyRequestsException`.

**Phòng tránh:**
- Đặt **reserved concurrency** cho hàm API quan trọng (đảm bảo suất riêng) và đặt trần `maximum_concurrency` trên SQS event source mapping cho hàm nền.
- Tách account riêng cho từng môi trường (tránh staging ăn hết quota của production), gắn alarm `ConcurrentExecutions` và Service Quotas ở 80%, xin tăng quota trước sự kiện lớn.
- Với AWS API bị throttle: chỉ retry ở đúng 1 tầng (SDK) có backoff + jitter, bật `RetryMode.ADAPTIVE`, kết hợp cache/gom lô.

**Follow-up hay gặp:**
- *"Reserved concurrency khác provisioned concurrency thế nào?"* → **Reserved concurrency** là phần *dành riêng và đồng thời là trần tối đa* của hàm (miễn phí, mục đích chống hàm khác chiếm suất và chống hàm đó chạy vượt trần làm sập DB). **Provisioned concurrency** giữ sẵn môi trường thực thi đã khởi động ấm (có tính phí theo giờ, mục đích loại bỏ cold start).
- *"Vì sao nới giới hạn concurrency lúc đang có sự cố lại có thể làm cháy to hơn?"* → Vì throttling đôi khi đang đóng vai trò van giảm áp bảo vệ tầng yếu hơn phía sau (như kết nối tới Aurora); mở van mà không có RDS Proxy hoặc không bóp nguồn gây tải sẽ chuyển nút cổ chai xuống DB và kéo sập cả hệ thống.

**Bị trừ điểm:** đề xuất tăng thẳng quota/concurrency lên thật cao mà không kiểm tra sức chịu tải của database phía sau, hoặc bọc thêm retry ở tầng ứng dụng chồng lên retry của AWS SDK.
:::

## Key takeaways

- Phần lớn sự cố trên AWS đến từ cách cấu hình (phụ thuộc 1 AZ ẩn, chi phí, quyền, quota dùng chung), không phải do AWS sập.
- Account và Region là hộp tài nguyên dùng chung: tác vụ nền và staging không được phép tranh concurrency hay quota với luồng khách hàng.
- Access key dài hạn bị lộ trên repo công khai bị lạm dụng trong vài phút; phòng ngừa bằng IAM Role, SCP chặn Region và GuardDuty có người trực.
- Khi đang ứng cứu: vô hiệu hoá key trước khi xoá, cẩn thận khi nới giới hạn bảo vệ DB, kiểm tra AWS Health và ưu tiên rollback thay đổi gần nhất.
- Mọi bài học post-mortem phải thành kiểm tra tự động (module Terraform chuẩn, AWS Config, alarm) và được diễn tập lại trong game day.
