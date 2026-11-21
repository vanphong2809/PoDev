---
id: art-aws-production-incidents
slug: aws-production-incidents
title: "Sự cố AWS trên production: post-mortem về AZ, chi phí, quyền và giới hạn dịch vụ"
summary: "Sự cố đặc thù trên AWS và cách lan rộng: mất AZ dù đã multi-AZ, hoá đơn NAT gấp mười, Lambda chiếm hết concurrency, key bị lộ, RDS đầy đĩa; tám post-mortem và checklist phòng ngừa."
topic: aws
subtopic: "Sự cố"
level: expert
readTimeMin: 31
tags: [aws, incident, post-mortem, lambda-concurrency, nat-gateway, access-key, service-quota]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-34, q-aws-35, q-aws-36]
relatedArticles: [aws-high-availability-dr, aws-observability-cost, aws-load-balancing-autoscaling, aws-iam-basics, redis-production-incidents]
---

Các bài trước trong chủ đề AWS đều có mục sự cố gắn với từng dịch vụ. Bài này nhìn ngược lại: những sự cố thật sự làm ShopNow mất doanh thu, mất tiền hoặc mất ngủ đến từ đâu, chúng lan thế nào qua các dịch vụ, đội đã xử lý ra sao và học được gì. Trên cloud, ba họ sự cố xuất hiện nhiều hơn hẳn so với khi tự vận hành máy chủ: **chi phí** tăng vọt mà không ai thấy, **quyền** bị lộ hoặc cấu hình sai, và **giới hạn dùng chung** của account bị một thành phần chiếm hết. Hiểu chúng là thứ tách người chỉ dùng AWS khỏi người vận hành được hệ thống trên AWS.

## 1. Tổng quan: sự cố trên AWS là gì và tại sao cần học từ post-mortem

Mục này phân loại sự cố ShopNow gặp trên AWS và vai trò của post-mortem.

### 1.1 Vấn đề cần giải quyết

Hai năm trên AWS, ShopNow ghi nhận khoảng 30 sự cố đáng kể. Khi phân loại:

- Chỉ hai sự cố bắt nguồn từ lỗi của chính AWS (một AZ gặp vấn đề mạng, một sự cố Region của một dịch vụ).
- Phần lớn còn lại đến từ cách ShopNow dùng AWS: một tài nguyên chỉ ở một AZ, một hàm Lambda chiếm hết concurrency của account, một access key cũ còn sống, một ổ đĩa không có cảnh báo, một thay đổi cấu hình làm lưu lượng chạy qua NAT.
- Ba sự cố là **hoá đơn**, không có người dùng nào bị ảnh hưởng nhưng thiệt hại tính bằng nghìn đô.
- Khoảng một phần ba sự cố nặng thêm vì hành động xử lý (tăng giới hạn làm database phía sau sập, xoá key trước khi lưu bằng chứng).

### 1.2 Post-mortem trên AWS có gì khác

Một **post-mortem** (bài `redis-production-incidents` mô tả phương pháp) cho hệ thống trên AWS cần thêm ba nguồn thông tin đặc thù:

- **AWS Health** (Health Dashboard và sự kiện Health qua EventBridge): AWS có đang gặp sự cố ảnh hưởng tài nguyên của bạn không.
- **CloudTrail**: ai đã thay đổi gì, lúc nào, từ đâu.
- **Cost Explorer và Data Exports**: tác động chi phí của sự cố, nhiều khi là tác động duy nhất.

Phép so sánh: vận hành trên AWS giống **thuê mặt bằng trong một trung tâm thương mại**: mất điện toàn toà nhà là việc của ban quản lý (AWS Health), nhưng phần lớn sự cố là trong cửa hàng của bạn: để quên đèn sáng cả đêm (chi phí), làm mất chìa khoá (quyền), hay một quầy dùng hết công suất điện của cả cửa hàng (giới hạn dùng chung).

### 1.3 Dùng để làm gì

- Nhận ra các mẫu sự cố đặc thù cloud trước khi chúng xảy ra với mình.
- Thiết kế rào chắn: quota, reserved concurrency, budget, SCP, cảnh báo.
- Xử lý sự cố đúng thứ tự, không làm nặng thêm.
- Trả lời câu hỏi phỏng vấn "kể một sự cố AWS" bằng câu chuyện có cấu trúc.

### 1.4 Các họ sự cố và phòng thủ tương ứng

| Họ sự cố | Ví dụ | Phòng thủ chính |
|---|---|---|
| Hạ tầng (AZ, Region) | AZ mất mạng | Multi-AZ ổn định tĩnh, DR (bài 4.1) |
| Chi phí | NAT, log, tài nguyên quên tắt | Budget dự báo, anomaly detection, tag (bài 3.4) |
| Quyền | Access key lộ, policy quá rộng | Không key dài hạn, SCP, GuardDuty (bài 1.2, 3.1) |
| Giới hạn dùng chung | Lambda concurrency, quota, throttling API | Reserved concurrency, account riêng, alarm quota |
| Cấu hình và dữ liệu | Đĩa đầy, DNS cache, poison message | Cảnh báo, diễn tập, DLQ |

Không có phòng thủ nào miễn phí: account riêng cho từng môi trường tốn công quản lý, reserved concurrency giới hạn cả khả năng mở rộng. Post-mortem giúp chọn phòng thủ theo sự cố đã thật sự xảy ra.

### 1.5 Bài viết này đi qua những gì

- Cơ chế lan rộng: giới hạn dùng chung, throttling và retry, phụ thuộc một AZ ẩn, dòng thời gian khi key bị lộ.
- Tám post-mortem của ShopNow (tình huống minh hoạ dựng từ các kiểu sự cố phổ biến trên AWS).
- Sai lầm khi xử lý sự cố trên AWS.
- Checklist phòng ngừa và quy trình vận hành.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Account concurrency | Tổng số môi trường Lambda chạy đồng thời của account trong Region | Mặc định 1.000 (xin tăng được) |
| Reserved concurrency | Phần concurrency dành riêng và đồng thời là trần của một hàm | 100 cho hàm API |
| Throttling | Dịch vụ từ chối request vượt hạn mức | `TooManyRequestsException` |
| Retry storm | Nhiều client thử lại cùng lúc làm tải tăng thêm | SDK retry không backoff |
| Adaptive retry | Chế độ retry của SDK tự giới hạn tốc độ phía client | `RetryMode.ADAPTIVE` |
| AWS Health | Thông tin sự cố và bảo trì của AWS ảnh hưởng account | Sự kiện qua EventBridge |
| Blast radius | Phạm vi bị ảnh hưởng | Cả account, một service |
| GuardDuty | Phát hiện hành vi bất thường từ log | Credential dùng từ IP lạ |
| Single-AZ dependency | Thành phần chỉ ở một AZ trong hệ thống tưởng multi-AZ | Một NAT Gateway |

Mô hình tư duy: **account và Region là một hộp chứa tài nguyên dùng chung**. Concurrency Lambda, quota vCPU, hạn mức API của nhiều dịch vụ, ngân sách: tất cả đều dùng chung giữa mọi thứ trong hộp. Một thành phần chạy quá mức có thể làm cạn tài nguyên của mọi thành phần khác trong cùng hộp, dù chúng không liên quan về logic.

## 3. Cơ chế hoạt động

Mục này giải thích các cơ chế làm sự cố trên AWS lan rộng.

### 3.1 Giới hạn dùng chung: Lambda concurrency

Mọi hàm Lambda trong một account và Region dùng chung một hạn mức concurrency (mặc định 1.000, account mới có thể thấp hơn). Hàm không có reserved concurrency lấy từ phần chung không được dành riêng. Khi một hàm xử lý hàng đợi gặp backlog lớn:

1. Event source mapping của SQS tăng dần số lần gọi đồng thời để xử lý backlog.
2. Hàm đó chiếm phần lớn concurrency của account.
3. Các hàm khác, kể cả hàm phục vụ API cho người dùng, nhận lỗi throttling (`TooManyRequestsException`); API Gateway trả lỗi cho khách.
4. Nếu hàm xử lý hàng đợi còn ghi vào database, database cũng nhận hàng trăm kết nối mới cùng lúc.

```flow
title: Một hàm xử lý hàng đợi chiếm hết concurrency, API của khách bị throttle
actors: SQS (backlog 2 triệu message), Lambda đồng bộ dữ liệu, Concurrency của account (1.000), Lambda API giỏ hàng
SQS (backlog 2 triệu message) -> Lambda đồng bộ dữ liệu: event source mapping tăng dần số lần gọi | Job nhập dữ liệu đẩy 2 triệu message lúc 20:00.
Lambda đồng bộ dữ liệu -> Concurrency của account (1.000): chiếm 950 môi trường | Không có reserved concurrency làm trần.
Lambda API giỏ hàng -> Concurrency của account (1.000): cần 200 môi trường cho giờ cao điểm
Concurrency của account (1.000) -x Lambda API giỏ hàng: TooManyRequestsException | Khách nhận lỗi khi thêm vào giỏ.
note: Phòng: reserved concurrency cho hàm API (bảo đảm) và maximum concurrency cho event source mapping (giới hạn)
Lambda đồng bộ dữ liệu -> Lambda đồng bộ dữ liệu: sau sửa: event source mapping tối đa 100 | Backlog xử lý chậm hơn, không ảnh hưởng API.
```

Cơ chế tương tự với quota vCPU Fargate (staging cùng account làm production không scale được), hạn mức request KMS (bài 3.2), hạn mức API của dịch vụ khác.

**Hệ quả thực tế:** việc nền không được tranh tài nguyên dùng chung với đường đi của người dùng: reserved concurrency cho hàm quan trọng, trần cho hàm nền, account riêng cho môi trường.

### 3.2 Throttling và retry storm

Mọi API của AWS có hạn mức (theo account, theo tài nguyên). Khi vượt, dịch vụ trả lỗi throttling, và SDK tự retry:

1. SDK v2 mặc định dùng chế độ retry chuẩn: tối đa vài lần thử, backoff luỹ thừa có jitter, và một "token bucket" phía client giới hạn tổng số retry khi lỗi nhiều.
2. Ứng dụng tự bọc thêm retry (Resilience4j, vòng lặp tự viết) **nhân** số lần thử: 3 lần của ứng dụng × 3 lần của SDK = 9 request cho mỗi thao tác.
3. Hàng trăm instance cùng làm vậy khi dịch vụ phía sau đang quá tải: tải tăng nhiều lần đúng lúc nó cần giảm.

Chế độ **adaptive retry** của SDK thêm giới hạn tốc độ phía client: khi nhận throttling, client tự chậm lại trước khi gửi request mới.

**Hệ quả thực tế:** chỉ retry ở một tầng (thường là SDK), có backoff và jitter, có trần tổng thời gian; với API bị throttle thường xuyên, dùng adaptive retry hoặc giảm tốc độ gọi có chủ đích (gom lô, cache).

### 3.3 Phụ thuộc một AZ ẩn

Hệ thống "multi-AZ" thường vẫn có vài thành phần chỉ ở một AZ, không ai để ý tới khi AZ đó gặp sự cố:

- Một NAT Gateway duy nhất cho mọi subnet private (bài 2.1).
- Interface endpoint (ECR, Logs) chỉ đặt ở một subnet.
- ElastiCache có primary ở AZ a, không bật Multi-AZ với tự động failover.
- Aurora chỉ có writer, không có reader ở AZ khác.
- Một instance EC2 "tạm thời" chạy job quan trọng.
- Task ECS dồn vào một AZ vì subnet khác hết IP (bài 1.1 mục 4.7).

Khi AZ đó gặp sự cố, các thành phần ở AZ khác vẫn chạy nhưng **không làm được việc**: không ra Internet, không kéo được image, không đọc được cache, không ghi được database.

**Hệ quả thực tế:** liệt kê mọi tài nguyên và AZ của chúng bằng công cụ (AWS Config, script), không dựa vào sơ đồ; diễn tập mất AZ bằng Fault Injection Service (bài 4.1) là cách chắc chắn nhất để lộ ra phụ thuộc ẩn.

### 3.4 Access key bị lộ: dòng thời gian thường gặp

Sơ đồ dưới là dòng thời gian điển hình khi một access key dài hạn bị lộ trên repository công khai:

```flow
title: Access key lộ trên GitHub: từ lúc đẩy code tới khi bị lạm dụng
actors: Lập trình viên, GitHub công khai, Công cụ quét của kẻ xấu, Account AWS
Lập trình viên -> GitHub công khai: push file cấu hình có AKIA... | 14:00.
Công cụ quét của kẻ xấu -> GitHub công khai: quét liên tục các commit mới | Thường chỉ trong vài phút.
Công cụ quét của kẻ xấu -> Account AWS: thử key: sts get-caller-identity, liệt kê quyền | Key có quyền rộng.
Công cụ quét của kẻ xấu -> Account AWS: tạo máy GPU ở nhiều Region ít dùng, tạo user và key mới làm cửa sau | 14:20.
Account AWS -> Lập trình viên: email cảnh báo key bị lộ của AWS, cảnh báo GuardDuty | Nếu đã bật và có người đọc.
Lập trình viên -> Account AWS: vô hiệu hoá key, điều tra CloudTrail, xoá tài nguyên và cửa sau | Thứ tự quan trọng (mục 4.4).
note: AWS có thể tự áp policy hạn chế lên key bị phát hiện lộ, nhưng không thay được việc điều tra và dọn dẹp
```

**Hệ quả thực tế:** thời gian từ lộ tới bị lạm dụng tính bằng phút; phòng ngừa (không có key dài hạn) hiệu quả hơn mọi phản ứng.

### 3.5 Khi AWS gặp sự cố

Khi chính AWS gặp sự cố, ba điều cần biết:

1. **Phạm vi:** AWS Health cho biết dịch vụ, Region, và nhiều khi tài nguyên cụ thể bị ảnh hưởng; Health Dashboard công khai thường cập nhật chậm hơn sự kiện trong account.
2. **Control plane chậm hơn data plane:** trong sự cố, việc tạo, sửa tài nguyên có thể lỗi trong khi tài nguyên đang chạy vẫn hoạt động; phản ứng dựa vào việc tạo tài nguyên mới (auto scaling, deploy) có thể không chạy được.
3. **Support case:** với gói Business trở lên, mở case mức nghiêm trọng cao kết nối với kỹ sư AWS nhanh; ghi lại số case trong post-mortem.

**Hệ quả thực tế:** đưa sự kiện AWS Health vào kênh cảnh báo qua EventBridge; trong sự cố, câu hỏi đầu tiên là "lỗi ở ta hay ở AWS?", và câu trả lời thay đổi cách xử lý.

### 3.6 Vòng lặp tốn tiền

Trên cloud, một lỗi logic có thể không làm hỏng chức năng nào mà chỉ đốt tiền liên tục. Ba dạng vòng lặp hay gặp:

1. **Vòng lặp sự kiện:** Lambda được kích hoạt bởi sự kiện S3 ghi kết quả vào chính prefix kích hoạt nó; Lambda đọc SQS rồi gửi lại vào cùng hàng đợi khi lỗi. Mỗi vòng sinh thêm lần gọi, số lần gọi tăng theo cấp số. Lambda có cơ chế phát hiện vòng lặp đệ quy cho một số tổ hợp dịch vụ (ví dụ qua SQS, SNS) và tự dừng sau một số vòng, nhưng không bao phủ mọi trường hợp (ví dụ vòng qua API tự viết).
2. **Retry không giới hạn:** message lỗi không có DLQ được giao lại tới hết retention (mục 4.7); workflow Step Functions retry vô hạn.
3. **Log và metric khuếch đại:** một lỗi lặp sinh hàng GB log mỗi giờ; một vòng lặp tạo metric tuỳ chỉnh với dimension mới mỗi lần.

Đặc điểm chung: không có alarm "lỗi" nào bắn, hoặc alarm đã quen bị bỏ qua; dấu hiệu duy nhất là chi phí, và chi phí thường chỉ được nhìn thấy với độ trễ một ngày.

**Hệ quả thực tế:** cảnh báo trên **số lần gọi bất thường** (Lambda `Invocations`, SQS `NumberOfMessagesSent`) theo anomaly detection, không chỉ trên lỗi; và cost anomaly detection theo dịch vụ với ngưỡng thấp.

### 3.7 Thay đổi là nguồn sự cố lớn nhất

Khi phân loại sự cố theo thời điểm bắt đầu, phần lớn trùng với **một thay đổi**: deploy code, thay đổi Terraform, đổi cấu hình, xoay vòng secret, nâng phiên bản. Hệ quả cho xử lý và phòng ngừa:

1. Câu hỏi đầu tiên khi có sự cố: "điều gì vừa thay đổi?" CloudTrail (thay đổi hạ tầng), lịch sử deploy, lịch sử cờ tính năng và cấu hình trả lời trong vài phút.
2. Đường lui nhanh nhất thường là **quay lại thay đổi**, không phải sửa tiếp: rollback task definition, tắt cờ tính năng, revert Terraform.
3. **Giảm blast radius của thay đổi:** canary và deploy theo từng phần (bài 3.5), thay đổi Terraform theo từng môi trường và từng service, thay đổi lớn chia nhỏ.
4. Đánh dấu mọi thay đổi trên dashboard để thấy ngay tương quan với chỉ số xấu đi.

**Hệ quả thực tế:** mọi thay đổi production phải có đường lui đã biết trước và người thực hiện phải theo dõi chỉ số trong một khoảng thời gian sau đó.

### 3.8 Ai phát hiện sự cố trước

Một chỉ số đơn giản nói nhiều về mức trưởng thành vận hành: tỉ lệ sự cố được phát hiện bởi **alarm** so với bởi **khách hàng** hay bởi **hoá đơn**. Ở ShopNow năm đầu, khoảng một nửa sự cố do khách hàng hoặc bộ phận chăm sóc khách hàng báo trước. Các nguyên nhân: alarm trên metric kỹ thuật không phản ánh trải nghiệm (CPU thay vì tỉ lệ thanh toán thành công), alarm cấu hình sai về dữ liệu thiếu (bài 3.4), và các sự cố "lặng lẽ" (mất dữ liệu, chi phí) không có alarm nào. Mỗi post-mortem có câu hỏi bắt buộc: "nếu khách hàng phát hiện trước, alarm nào lẽ ra phải bắn?", và câu trả lời trở thành một alarm mới được kiểm chứng.

Sau hai năm áp dụng câu hỏi này, tỉ lệ sự cố do khách hàng phát hiện trước ở ShopNow giảm xuống dưới một phần năm (số liệu minh hoạ). Phần còn lại chủ yếu là sự cố dữ liệu lặng lẽ, nơi alarm nghiệp vụ (tỉ lệ "đã thanh toán nhưng không có đơn", số đơn mỗi phút thấp bất thường so với cùng giờ tuần trước) bắt được nhiều hơn alarm kỹ thuật.

**Hệ quả thực tế:** đo MTTD theo nguồn phát hiện; mục tiêu là mọi sự cố ảnh hưởng người dùng đều được alarm phát hiện trước.

## 4. Sử dụng trong thực tế

Mục này trình bày tám post-mortem rút gọn của ShopNow. Đây là tình huống minh hoạ, dựng từ các kiểu sự cố phổ biến trên AWS, không phải sự cố công khai của một công ty cụ thể.

### 4.1 Post-mortem: một AZ gặp sự cố, hệ thống "multi-AZ" vẫn sập 47 phút

*Tác động:* 47 phút gần như mọi API lỗi hoặc chậm; đặt hàng giảm 85%.

*Dòng thời gian:* 10:12 AWS Health báo sự cố kết nối ở `ap-southeast-1a`. 10:13 tỉ lệ lỗi tăng vọt ở mọi service, kể cả task ở AZ b và c. 10:25 xác định: task ở AZ b, c không ra Internet được (cổng thanh toán, SMS lỗi) vì cả ba route table private trỏ về **một** NAT Gateway ở AZ a; cache lỗi vì ElastiCache primary ở AZ a không bật tự động failover. 10:40 tạo NAT mới ở AZ b, sửa route table (control plane chậm vì sự cố chung, mất 12 phút). 10:59 hồi phục.

*Nguyên nhân gốc:* hai phụ thuộc một AZ ẩn trong hệ thống được mô tả là multi-AZ.

*Yếu tố góp phần:* VPC dựng tay trước khi có module chuẩn; chưa từng diễn tập mất AZ; khắc phục phụ thuộc vào control plane đang chậm.

*Hành động:* một NAT mỗi AZ (module VPC chuẩn); ElastiCache Multi-AZ với tự động failover; script hằng tuần liệt kê tài nguyên theo AZ và báo phụ thuộc một AZ; diễn tập FIS hằng tháng trên staging.

### 4.2 Post-mortem: hoá đơn NAT Gateway gấp mười

*Tác động:* chi phí tháng tăng khoảng 9.000 đô (số liệu minh hoạ), không ảnh hưởng người dùng.

*Phát hiện:* Cost Anomaly Detection báo ngày thứ 3 của tháng; trước khi có anomaly detection, những sự cố tương tự chỉ được thấy khi hoá đơn về.

*Nguyên nhân gốc:* một job sao lưu mới đẩy 4 TB mỗi đêm từ task trong subnet private lên S3; VPC staging mới tạo thiếu gateway endpoint S3, lưu lượng đi qua NAT với phí mỗi GB.

*Hành động:* gateway endpoint S3 và DynamoDB trong module VPC chuẩn, không tuỳ chọn; alarm trên `BytesOutToDestination` của mỗi NAT; budget theo ngày cho tag `env` với cảnh báo dự báo; review chi phí cho mọi job mới truyền dữ liệu lớn.

### 4.3 Post-mortem: Lambda nhập dữ liệu chiếm hết concurrency, API giỏ hàng lỗi

*Tác động:* 22 phút thêm vào giỏ hàng lỗi khoảng 40% đúng giờ cao điểm.

*Dòng thời gian:* 20:00 job nhập danh mục từ người bán đẩy 2 triệu message vào SQS. 20:02 Lambda xử lý tăng concurrency lên gần 950. 20:03 Lambda API giỏ hàng bắt đầu bị throttle (luồng ở mục 3.1). 20:10 người trực tăng tay reserved concurrency cho hàm giỏ hàng; nhưng phần còn lại không đủ cho hàm khác, và hàm nhập dữ liệu với 950 kết nối làm Aurora chạm `max_connections`, kéo theo cả service ECS lỗi. 20:22 đặt reserved concurrency của hàm nhập dữ liệu về 50, hồi phục.

*Nguyên nhân gốc:* hàm nền không có trần concurrency, dùng chung pool với hàm phục vụ người dùng.

*Hành động:* reserved concurrency cho mọi hàm API; `maximum_concurrency` cho mọi event source mapping SQS; hàm ghi database đi qua RDS Proxy; job nhập dữ liệu chạy ngoài giờ cao điểm; alarm trên `ConcurrentExecutions` của account ở 80% và `Throttles` theo hàm.

### 4.4 Post-mortem: access key lộ và bị dùng đào tiền ảo

*Tác động:* khoảng 14.000 đô chi phí EC2 GPU ở ba Region ShopNow không dùng (số liệu minh hoạ); không lộ dữ liệu khách hàng (key không có quyền đọc S3 production).

*Dòng thời gian:* 14:00 key của user `legacy-uploader` (tạo 3 năm trước cho một công cụ cũ) bị đẩy lên repository công khai trong một script thử nghiệm. 14:20 instance GPU xuất hiện ở `sa-east-1`, `eu-north-1`, `ap-south-1`; kẻ xấu tạo thêm user `support-admin`. 16:05 GuardDuty báo; đội vô hiệu hoá key, điều tra CloudTrail theo key id, xoá instance và user cửa sau, kiểm tra mọi Region. AWS Support xem xét giảm trừ một phần chi phí.

*Nguyên nhân gốc:* access key dài hạn có quyền tạo EC2 ở mọi Region, của một công cụ không còn ai nhớ.

*Hành động:* xoá mọi IAM user có key dài hạn không dùng trong 90 ngày (credential report); SCP chặn mọi Region ngoài hai Region dùng; SCP cấm tạo IAM user và access key; GuardDuty findings mức cao gửi thẳng tới kênh trực có người phản hồi trong 15 phút; secret scanning trên mọi repository, kể cả cá nhân của nhân viên dùng cho công việc.

### 4.5 Post-mortem: RDS đầy đĩa lúc nửa đêm

*Tác động:* 35 phút mọi thao tác ghi của service báo cáo đối tác lỗi (database RDS riêng, không phải Aurora chính).

*Nguyên nhân gốc:* một replication slot logic của công cụ CDC đã ngừng, PostgreSQL giữ lại WAL không giới hạn; storage autoscaling không bật; không có cảnh báo dung lượng.

*Hành động:* storage autoscaling có trần; alarm `FreeStorageSpace` dưới 20%; alarm trên độ trễ của replication slot (`OldestReplicationSlotLag`); `max_slot_wal_keep_size` để giới hạn WAL giữ lại cho slot (đánh đổi: slot quá xa sẽ bị vô hiệu hoá, CDC phải chụp lại).

### 4.6 Post-mortem: failover Aurora 30 giây, ứng dụng lỗi 4 phút

*Tác động:* 4 phút lỗi ghi đơn hàng trong một lần bảo trì có failover.

*Nguyên nhân gốc:* JVM cache DNS, pool giữ kết nối tới writer cũ (bài 2.3).

*Hành động:* AWS Advanced JDBC Wrapper cho mọi service dùng Aurora; diễn tập failover hằng quý có đo thời gian phục hồi của ứng dụng; cửa sổ bảo trì đặt vào giờ thấp điểm.

### 4.7 Post-mortem: poison message lặp làm tăng chi phí và che lỗi thật

*Tác động:* chi phí Lambda và SQS tăng gấp ba trong hai tuần; một lỗi thật của consumer email bị che lấp trong log lặp.

*Nguyên nhân gốc:* hàng đợi email không có redrive policy; vài message sai định dạng (sau một lần đổi schema) được giao lại liên tục tới hết retention 14 ngày, mỗi lần một lần gọi Lambda; log lỗi lặp làm alarm "tỉ lệ lỗi" luôn ở mức cao nên mọi người quen bỏ qua.

*Hành động:* mọi hàng đợi có DLQ (module chuẩn, không tuỳ chọn); alarm DLQ khác 0; phản hồi từng phần cho Lambda đọc SQS; schema sự kiện có phiên bản và consumer chịu được phiên bản cũ.

### 4.8 Post-mortem: staging scale làm production không scale được

*Tác động:* 15 phút đầu sale, service catalog không tăng được task, độ trễ cao.

*Nguyên nhân gốc:* staging (cùng account với production lúc đó) đang chạy load test lớn, dùng gần hết quota vCPU Fargate của Region; production chạm trần khi cần scale.

*Hành động:* tách staging sang account riêng (đã có trong kế hoạch, được ưu tiên ngay); alarm sử dụng quota ở 80%; load test lớn phải đăng ký lịch, không chạy trước sự kiện sale.

### 4.9 Checklist phòng ngừa rút ra

| Nhóm | Mục | Từ sự cố |
|---|---|---|
| AZ | Một NAT mỗi AZ, endpoint mọi AZ, cache và database Multi-AZ, diễn tập FIS | 4.1 |
| Chi phí | Endpoint S3/DynamoDB bắt buộc, anomaly detection, budget theo ngày theo tag | 4.2 |
| Giới hạn dùng chung | Reserved concurrency cho hàm API, trần cho hàm nền, account riêng cho môi trường, alarm quota | 4.3, 4.8 |
| Quyền | Không key dài hạn, SCP chặn Region và tạo key, GuardDuty có người trực | 4.4 |
| Dữ liệu | Storage autoscaling, cảnh báo dung lượng và replication slot | 4.5 |
| Ứng dụng | JDBC wrapper, DLQ cho mọi hàng đợi, retry một tầng có backoff | 4.6, 4.7 |

Mỗi mục trong bảng được chuyển thành kiểm tra tự động (AWS Config rule, kiểm tra Terraform, script hằng tuần) thay vì dựa vào trí nhớ. Kết quả kiểm tra được gom vào một báo cáo tuần cho mọi đội.

### 4.10 Runbook 10 phút đầu cho mọi sự cố

Trang runbook chung ShopNow mở đầu mọi sự cố, trước runbook riêng của từng loại:

1. **Phút 0–2:** người nhận cảnh báo xác nhận trong kênh sự cố, chỉ định người chỉ huy (có thể là chính mình) và người ghi chép.
2. **Phút 2–5:** phạm vi: một service hay nhiều? Một AZ hay cả Region (dashboard theo AZ)? Bắt đầu lúc nào?
3. **Phút 5–7:** điều gì vừa thay đổi: deploy trong 2 giờ qua, thay đổi Terraform (CloudTrail sự kiện ghi), cờ tính năng, cấu hình. Có thay đổi trùng thời điểm thì cân nhắc quay lại ngay.
4. **Phút 7–9:** AWS Health có sự kiện cho Region và dịch vụ liên quan không; nếu nghi lỗi phía AWS, mở support case mức cao.
5. **Phút 9–10:** chọn hành động giảm tác động đầu tiên (rollback, tắt tính năng, chuyển đọc sang replica, giới hạn tải) và thông báo trạng thái ban đầu cho các bên liên quan.

Mỗi bước có lệnh hoặc đường dẫn dashboard cụ thể ngay trong runbook để người trực lúc 3 giờ sáng không phải nhớ. Runbook được kiểm tra trong mỗi game day: người chưa từng trực đọc và làm theo, chỗ nào vướng thì sửa.

### 4.11 Tự động hoá phản ứng cho sự cố lặp lại

Với vài loại sự cố đã hiểu rõ, ShopNow tự động hoá bước giảm tác động đầu tiên bằng EventBridge và Lambda:

- **GuardDuty phát hiện credential bị dùng bất thường:** tự động gắn policy từ chối mọi phiên của role đó được cấp trước thời điểm hiện tại (bài 3.1 mục 4.8) và báo người trực.
- **Cost anomaly lớn từ EC2 ở Region không dùng:** báo ngay (SCP đã chặn tạo mới, cảnh báo này là lưới an toàn cho tài nguyên đã có).
- **DLQ nhận message:** tạo ticket kèm mẫu message và đường dẫn runbook redrive.
- **Hàm Lambda có số lần gọi tăng gấp mười so với cùng giờ tuần trước:** đặt reserved concurrency của hàm về mức thấp (không phải 0, để chức năng vẫn chạy chậm) và báo người trực.

Nguyên tắc: tự động hoá chỉ những hành động **an toàn và đảo ngược được**, với điều kiện kích hoạt hẹp, có log và thông báo cho người; quyết định lớn (failover Region, xoá tài nguyên) vẫn do người làm. Mỗi tự động hoá cũng được diễn tập, vì một tự động hoá phản ứng sai có thể gây ra chính sự cố mới. Mỗi hành động tự động ghi một dòng vào kênh sự cố kèm lệnh đảo ngược, để người trực hiểu ngay hệ thống vừa tự làm gì và hoàn tác được trong vài giây nếu cần.

## 5. Bẫy thường gặp và sự cố

Mục này nói về sai lầm **khi xử lý** sự cố trên AWS.

### 5.1 Xoá access key trước khi điều tra

- **Triệu chứng:** key bị lộ đã bị xoá ngay, sau đó không xác định được đầy đủ hành động của kẻ xấu vì mất mốc tra cứu nhanh theo key id.
- **Nguyên nhân:** phản xạ "xoá ngay" thay vì "vô hiệu hoá ngay".
- **Phát hiện:** quy trình điều tra thiếu thông tin.
- **Khắc phục:** tra CloudTrail theo tên user và khoảng thời gian.
- **Phòng ngừa:** runbook: vô hiệu hoá (`Inactive`), điều tra, dọn cửa sau, rồi mới xoá; ghi lại key id trong ticket.

### 5.2 Tăng giới hạn làm vỡ thành phần phía sau

- **Triệu chứng:** Lambda bị throttle, người trực tăng concurrency của account; ngay sau đó database chạm giới hạn kết nối, sự cố lan rộng.
- **Nguyên nhân:** throttling đang bảo vệ database; bỏ giới hạn chuyển nút cổ chai xuống tầng yếu hơn.
- **Phát hiện:** lỗi database xuất hiện ngay sau thay đổi giới hạn.
- **Khắc phục:** trả giới hạn về, giới hạn đúng thành phần gây tải.
- **Phòng ngừa:** runbook ghi rõ giới hạn nào đang bảo vệ thành phần nào; mỗi trần (concurrency, `max_capacity`) có ghi chú lý do.

### 5.3 Tắt tài nguyên đắt mà không lưu dữ liệu

- **Triệu chứng:** để cắt chi phí khẩn cấp, xoá một cluster tưởng là thử nghiệm; hoá ra chứa dữ liệu một tính năng đang thử với khách thật.
- **Nguyên nhân:** tài nguyên không có tag `owner`, không có snapshot cuối.
- **Phát hiện:** khiếu nại từ đội sở hữu.
- **Khắc phục:** khôi phục từ snapshot tự động nếu còn.
- **Phòng ngừa:** dừng (stop, scale về 0) trước khi xoá; luôn snapshot cuối; tag bắt buộc; deletion protection cho database.

### 5.4 Không mở support case

- **Triệu chứng:** đội mất hai giờ nghi ngờ code của mình trong khi lỗi nằm ở một dịch vụ AWS trong Region; Health Dashboard công khai chưa cập nhật.
- **Nguyên nhân:** không xem sự kiện AWS Health trong account, không mở support case sớm.
- **Phát hiện:** sau sự cố, AWS Health có sự kiện từ sớm.
- **Khắc phục:** mở case, theo dõi Health.
- **Phòng ngừa:** sự kiện AWS Health qua EventBridge vào kênh trực; runbook có bước "kiểm tra AWS Health và mở case" trong 10 phút đầu.

### 5.5 Sửa tay trong sự cố rồi để nguyên

- **Triệu chứng:** sau sự cố NAT ở mục 4.1, NAT mới tạo tay vẫn chạy nhưng không có trong Terraform; lần apply sau xoá nó hoặc tạo trùng.
- **Nguyên nhân:** sửa tay trên Console trong lúc khẩn cấp, không ghi lại vào code.
- **Phát hiện:** `terraform plan` hiện thay đổi lạ; drift detection.
- **Khắc phục:** import tài nguyên vào state hoặc thay bằng tài nguyên do Terraform tạo.
- **Phòng ngừa:** hành động bắt buộc trong post-mortem: mọi thay đổi tay được đưa vào code trong 24 giờ.

## 6. Trade-off, so sánh và khi nào không dùng

| Phòng thủ | Ngăn được | Chi phí |
|---|---|---|
| Account riêng cho môi trường | Tranh quota, nhầm môi trường | Thêm công quản lý Organizations |
| Reserved concurrency | Hàm nền chiếm hết Lambda | Giảm phần concurrency dùng chung, giới hạn mở rộng |
| SCP chặn Region, chặn tạo key | Lạm dụng key, tài nguyên ở Region lạ | Có thể chặn nhầm, cần thử ở sandbox |
| Cost anomaly detection, budget theo ngày | Hoá đơn bất ngờ | Cần người đọc và phản hồi |
| Diễn tập FIS | Phụ thuộc một AZ ẩn | Thời gian đội, rủi ro nhỏ trên staging |
| Module chuẩn bắt buộc | Thiếu endpoint, DLQ, NAT mỗi AZ | Kém linh hoạt cho trường hợp đặc biệt |

## 7. Vận hành production

**Quy trình sự cố trên AWS của ShopNow:** sự kiện AWS Health, GuardDuty mức cao, cost anomaly và alarm ứng dụng cùng đổ vào một kênh trực qua EventBridge và SNS (hoặc AWS Systems Manager Incident Manager). Mười phút đầu của mọi sự cố: xác định phạm vi (một service, nhiều service, một AZ, cả Region), kiểm tra AWS Health, xem thay đổi gần nhất trong CloudTrail và lịch sử deploy, quyết định mở support case. Người chỉ huy không gõ lệnh; một người ghi lại dòng thời gian.

**Chỉ số theo dõi:** số sự cố mỗi quý theo họ (hạ tầng, chi phí, quyền, giới hạn, cấu hình), MTTD theo nguồn phát hiện (alarm hay khách hàng), tỉ lệ hành động post-mortem hoàn thành đúng hạn, số sự cố lặp lại.

**Game day hằng quý:** chọn một post-mortem cũ, tái hiện trên staging (mất AZ bằng FIS, đẩy backlog lớn vào hàng đợi có Lambda, giả lập key bị lộ bằng một key thử với quyền tối thiểu), xác nhận cảnh báo bắn, runbook đúng, phòng thủ hoạt động.

## 8. Góc phỏng vấn

:::interview "Kể một sự cố AWS trên production bạn từng gặp hoặc biết: nguyên nhân và cách phòng tránh."
Kể theo cấu trúc post-mortem: bối cảnh và tác động có số liệu, dòng thời gian, nguyên nhân gốc là điều kiện hệ thống, yếu tố góp phần, hành động phòng ngừa có cách kiểm chứng, bài học. Ví dụ phù hợp: một AZ gặp sự cố mà hệ thống multi-AZ vẫn sập vì một NAT Gateway duy nhất; Lambda nền chiếm hết concurrency của account làm API bị throttle; access key dài hạn lộ trên GitHub bị dùng đào tiền ảo; hoá đơn NAT tăng vì thiếu VPC endpoint. Điểm cộng: nói được phòng thủ đã chuyển thành kiểm tra tự động; điểm trừ: kết thúc bằng "cần cẩn thận hơn".
:::

:::interview "Một Availability Zone gặp sự cố, hệ thống vẫn sập dù 'đã multi-AZ': vì sao và thiết kế lại thế nào?"
Vì còn phụ thuộc một AZ ẩn: một NAT Gateway cho mọi subnet, interface endpoint ở một AZ, cache hoặc database không có bản dự phòng tự động ở AZ khác, task dồn vào một AZ do subnet khác hết IP; hoặc không đủ năng lực ở các AZ còn lại và khắc phục phụ thuộc control plane đang chậm. Thiết kế lại: một NAT và endpoint ở mỗi AZ, ElastiCache và Aurora Multi-AZ có failover tự động, ổn định tĩnh (đủ năng lực khi mất một AZ), liệt kê tài nguyên theo AZ bằng công cụ, diễn tập mất AZ bằng Fault Injection Service.
:::

:::interview "Lambda hoặc API bị throttle vì chạm service quota: phân tích và phòng tránh?"
Concurrency Lambda và nhiều hạn mức khác dùng chung trong account và Region; một hàm nền xử lý backlog có thể chiếm hết, làm hàm phục vụ người dùng bị throttle. Phòng: reserved concurrency cho hàm quan trọng (bảo đảm phần riêng), trần cho hàm nền và `maximum_concurrency` cho event source mapping SQS, account riêng cho từng môi trường, alarm `ConcurrentExecutions` và sử dụng quota ở 80%, xin tăng quota trước sự kiện. Với API của AWS bị throttle: retry một tầng có backoff và jitter, adaptive retry, gom lô, cache. Khi xử lý, cẩn thận: bỏ giới hạn có thể chuyển nút cổ chai xuống database.
:::

## Key takeaways

- Phần lớn sự cố trên AWS đến từ cách dùng AWS: phụ thuộc một AZ ẩn, chi phí, quyền, giới hạn dùng chung.
- Account và Region là hộp tài nguyên dùng chung: việc nền không được tranh concurrency, quota với đường đi của người dùng.
- Access key dài hạn bị lộ bị lạm dụng trong vài phút; phòng ngừa bằng role, SCP, GuardDuty có người trực.
- Khi xử lý: vô hiệu hoá trước khi xoá, cẩn thận khi bỏ giới hạn, kiểm tra AWS Health và mở support case sớm.
- Mỗi bài học post-mortem phải thành kiểm tra tự động hoặc module chuẩn, và được diễn tập lại.
