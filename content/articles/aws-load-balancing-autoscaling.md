---
id: art-aws-load-balancing-autoscaling
slug: aws-load-balancing-autoscaling
title: "ALB và auto scaling cho Spring Boot: health check, graceful shutdown, scale đúng lúc"
summary: "ALB, health check, deregistration delay, keep-alive; graceful shutdown Spring Boot trên ECS; auto scaling theo request và backlog SQS; cooldown, flapping, quota; sự cố 502/503/504 khi scale."
topic: aws
subtopic: "Compute"
level: advanced
readTimeMin: 29
tags: [aws, alb, nlb, auto-scaling, graceful-shutdown, ecs, health-check, sqs]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-27, q-aws-28]
relatedArticles: [aws-compute-choices, aws-messaging, aws-observability-cost, aws-production-incidents, spring-boot-production, aws-shopnow-architecture]
---

Load balancer và auto scaling là hai thứ đứng giữa tải của người dùng và các task Spring Boot. Khi cấu hình đúng, hệ thống co giãn theo tải mà người dùng không nhận ra; khi sai, mỗi lần scale in hay deploy đều sinh ra một loạt lỗi 502, hoặc hệ thống scale lên xuống liên tục, hoặc đợt sale bắt đầu mà task mới vẫn chưa kịp khởi động. Bài này đi qua cơ chế của ALB và ECS Service Auto Scaling, cách để Spring Boot tắt gọn, và cách chọn chỉ số scale cho API lẫn worker.

## 1. Tổng quan: load balancing và auto scaling là gì và tại sao cần

Mục này trình bày tải của ShopNow và các triệu chứng khi cấu hình chưa đúng.

### 1.1 Vấn đề cần giải quyết

Tải API của ShopNow dao động từ 200 request mỗi giây lúc 3 giờ sáng lên 8.000 lúc 20 giờ ngày sale. Chạy cố định 40 task cho đỉnh tải thì lãng phí 90% thời gian; chạy 6 task thì sập lúc sale. Đội bật auto scaling theo CPU với cấu hình mặc định, và gặp ba vấn đề:

- Mỗi lần scale in (bớt task), ALB trả khoảng 0,5% request lỗi 502 trong vài chục giây.
- Đợt sale bắt đầu lúc 20:00, CPU vọt lên 95% trong 30 giây, nhưng task mới mất 3 phút mới nhận được request (auto scaling chờ đủ dữ liệu, Fargate kéo image, Spring Boot khởi động, ALB health check). Ba phút đầu của sale là ba phút lỗi.
- Worker xử lý đơn hàng scale theo CPU, nhưng CPU của worker thấp vì chủ yếu chờ API bên ngoài; hàng đợi tồn hàng chục nghìn message mà worker không tăng.

### 1.2 Load balancing và auto scaling là gì

**Elastic Load Balancing** phân phối request tới các đích khoẻ: **ALB** (Application Load Balancer, tầng 7) hiểu HTTP, định tuyến theo đường dẫn, host, header, kết thúc TLS; **NLB** (Network Load Balancer, tầng 4) chuyển tiếp TCP/UDP với độ trễ rất thấp, IP tĩnh, giữ IP nguồn.

**Auto scaling** điều chỉnh số task (hoặc máy) theo chỉ số: **ECS Service Auto Scaling** (dựa trên Application Auto Scaling) thay đổi `desiredCount` của service theo chính sách target tracking, step, hoặc lịch.

Phép so sánh: ALB là **lễ tân của một ngân hàng** chia khách vào các quầy đang mở, không đưa khách tới quầy đang đóng; khi một quầy chuẩn bị nghỉ, lễ tân ngừng xếp khách mới vào đó nhưng để quầy làm nốt khách đang phục vụ. Auto scaling là **quản lý ca** nhìn độ dài hàng chờ để gọi thêm nhân viên hoặc cho bớt người về; quản lý giỏi gọi người trước giờ cao điểm, và không cho người về ngay khi hàng vừa vơi một chút.

### 1.3 Dùng để làm gì

- Phân phối request qua nhiều task ở nhiều AZ, bỏ qua task không khoẻ.
- Deploy và scale in mà không cắt request đang xử lý.
- Tăng giảm số task theo tải để vừa chịu được đỉnh vừa tiết kiệm lúc thấp điểm.
- Scale worker theo lượng việc tồn đọng thay vì theo CPU.
- Chuẩn bị trước cho sự kiện biết trước bằng scale theo lịch.

### 1.4 Vì sao chọn cách nào (và khi nào không)

| Lựa chọn | Hợp khi | Không hợp khi |
|---|---|---|
| ALB | HTTP/HTTPS, định tuyến theo đường dẫn, WAF, xác thực OIDC ở rìa | Giao thức không phải HTTP, cần IP tĩnh |
| NLB | TCP/UDP, gRPC thuần TCP, IP tĩnh, rất nhiều kết nối, PrivateLink | Cần định tuyến theo nội dung HTTP |
| Target tracking | Có chỉ số tỉ lệ thuận với tải (CPU, request mỗi task, backlog mỗi task) | Chỉ số không phản ánh tải |
| Step scaling | Cần phản ứng mạnh theo bậc khi vượt ngưỡng | Có thể dùng target tracking đơn giản hơn |
| Scheduled scaling | Sự kiện biết trước (sale 20:00, giờ làm việc) | Tải không theo lịch |

Khi nào **không** cần auto scaling: tải ổn định và nhỏ (chạy cố định 2–3 task ở nhiều AZ là đủ); và auto scaling **không** thay thế được năng lực của thành phần phía sau: thêm task không giúp khi database là nút cổ chai, thậm chí làm tệ hơn (bài 2.3).

### 1.5 Bài viết này đi qua những gì

- Cơ chế ALB: chọn đích, health check, deregistration delay, slow start, idle timeout và keep-alive, ý nghĩa của 502, 503, 504.
- Thứ tự tắt task trên ECS và graceful shutdown của Spring Boot.
- Cơ chế auto scaling: target tracking, step, scheduled, cooldown, thời gian khởi động.
- Thực hành: cấu hình ALB và Spring Boot không rớt request, scale API theo request, scale worker theo backlog SQS, chuẩn bị cho sale, service quota.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Listener | Cổng và giao thức ALB nhận | HTTPS 443 |
| Rule | Điều kiện định tuyến tới target group | `/api/orders/*` tới `order-tg` |
| Deregistration delay | Thời gian ALB chờ request đang chạy khi rút đích | Mặc định 300 giây |
| Slow start | Tăng dần lượng request gửi tới đích mới | 60 giây |
| Idle timeout | Thời gian kết nối không hoạt động trước khi ALB đóng | Mặc định 60 giây |
| Target tracking | Chính sách giữ một chỉ số quanh giá trị mục tiêu | CPU 60% |
| Step scaling | Thêm bớt số task theo bậc khi vượt ngưỡng | +5 task khi CPU > 85% |
| Cooldown | Thời gian chờ sau một lần scale trước lần tiếp theo | Scale in 300 giây |
| Flapping | Scale lên xuống liên tục | Thêm 4 task, bớt 4 task mỗi 5 phút |
| Backlog per task | Số message chờ chia cho số task | 100 message mỗi worker |
| Service quota | Giới hạn tài nguyên của account | Số vCPU Fargate mỗi Region |

Mô hình tư duy: **năng lực mới luôn đến muộn**. Thời gian từ lúc tải tăng tới lúc task mới nhận request bằng thời gian phát hiện (chỉ số có độ trễ, alarm cần vài điểm dữ liệu) cộng thời gian khởi động (kéo image, JVM, Spring, health check). Mọi thiết kế auto scaling hoặc rút ngắn khoảng này, hoặc giữ đủ dư địa để chịu được nó.

## 3. Cơ chế hoạt động

Mục này đi qua cách ALB xử lý request và đích, cách ECS tắt task, và cách auto scaling ra quyết định.

### 3.1 ALB chọn đích và health check

Với mỗi request, ALB:

1. Áp các rule của listener theo thứ tự ưu tiên, chọn target group.
2. Trong target group, chọn một đích **khoẻ** theo thuật toán: round robin (mặc định), **least outstanding requests** (đích có ít request đang xử lý nhất, hợp khi thời gian xử lý không đều), hoặc weighted random.
3. Nếu target group **không còn đích khoẻ**, ALB rơi vào chế độ "fail open": gửi tới mọi đích đã đăng ký như thể tất cả khoẻ (thay vì trả 503 ngay), giả định health check đang sai.
4. Health check chạy độc lập trên từng đích theo chu kỳ; đích chuyển trạng thái sau đủ số lần thành công hoặc thất bại liên tiếp.

Khi đích mới vào trạng thái khoẻ mà có **slow start**, ALB tăng tuyến tính lượng request gửi tới nó trong khoảng thời gian cấu hình (30–900 giây), cho JVM kịp JIT và làm ấm cache trước khi nhận phần tải đầy đủ.

**Hệ quả thực tế:** với Spring Boot, slow start 60–120 giây giảm rõ rệt độ trễ đột biến khi task mới vào; least outstanding requests hợp với API có endpoint nhanh chậm trộn lẫn.

### 3.2 Idle timeout, keep-alive và ý nghĩa của 502, 503, 504

ALB giữ kết nối tới đích để dùng lại. Hai phía mỗi bên có thời gian đóng kết nối nhàn rỗi: ALB có **idle timeout** (mặc định 60 giây), ứng dụng có **keep-alive timeout** của web server. Nếu ứng dụng đóng kết nối nhàn rỗi **trước** ALB, có một khoảnh khắc ALB gửi request mới vào đúng kết nối mà ứng dụng vừa đóng: request thất bại với **502**.

Phân biệt ba mã lỗi do ALB sinh ra (metric `HTTPCode_ELB_5XX_Count`, khác với lỗi do ứng dụng trả `HTTPCode_Target_5XX_Count`):

| Mã | Ý nghĩa thường gặp | Nguyên nhân hay gặp |
|---|---|---|
| 502 Bad Gateway | Đích đóng kết nối hoặc trả phản hồi không hợp lệ | Keep-alive của ứng dụng ngắn hơn idle timeout; task bị kill khi đang xử lý |
| 503 Service Unavailable | Không có đích đăng ký trong target group | Mọi task chết, deploy xoá hết đích |
| 504 Gateway Timeout | Đích không trả lời trong idle timeout | Request chạy quá 60 giây, database treo |

**Hệ quả thực tế:** đặt keep-alive của ứng dụng dài hơn idle timeout của ALB (ví dụ ALB 60 giây, ứng dụng 75 giây); request dài hơn idle timeout không nên đi đồng bộ qua ALB, hãy chuyển sang xử lý bất đồng bộ.

### 3.3 Thứ tự tắt một task trên ECS sau ALB

Khi ECS bớt một task (scale in, deploy, thay task):

1. Task chuyển sang `DEACTIVATING`; ECS gọi ALB **hủy đăng ký** đích. ALB ngừng gửi request **mới** tới đích, đích ở trạng thái `draining`.
2. ALB chờ request đang chạy trên đích hoàn tất, tối đa **deregistration delay**.
3. Sau đó ECS gửi `SIGTERM` tới container.
4. Ứng dụng có tối đa `stopTimeout` (mặc định 30 giây, tối đa 120 giây trên Fargate) để tắt; quá thời gian thì `SIGKILL`.

Spring Boot với `server.shutdown=graceful`: khi nhận `SIGTERM`, readiness chuyển sang không sẵn sàng, web server ngừng nhận kết nối mới, chờ request đang xử lý hoàn tất trong `spring.lifecycle.timeout-per-shutdown-phase`, rồi đóng các bean (pool database, listener SQS).

```flow
title: Scale in không rớt request: ALB rút đích, chờ, rồi mới SIGTERM
actors: ECS Service Auto Scaling, ALB, Task bị bớt (Spring Boot), Request đang chạy
ECS Service Auto Scaling -> ALB: hủy đăng ký task 10.0.33.7 | Task chuyển DEACTIVATING.
ALB -> ALB: ngừng gửi request mới tới đích, trạng thái draining
Request đang chạy -> Task bị bớt (Spring Boot): vẫn được xử lý tiếp | Ví dụ request thanh toán 4 giây.
ALB -> ALB: chờ tối đa deregistration delay (đặt 30 giây) | Không còn request đang chạy thì kết thúc sớm.
ECS Service Auto Scaling -> Task bị bớt (Spring Boot): SIGTERM
Task bị bớt (Spring Boot) -> Task bị bớt (Spring Boot): graceful shutdown: ngừng nhận việc mới, xong việc dở, đóng pool, dừng listener SQS
Task bị bớt (Spring Boot) --> ECS Service Auto Scaling: thoát với mã 0 trước stopTimeout
note: Nếu stopTimeout ngắn hơn thời gian tắt gọn: SIGKILL cắt việc dở, worker để lại message chưa xoá
```

Với worker đọc SQS, graceful shutdown nghĩa là ngừng `ReceiveMessage` mới, xử lý xong các message đang cầm, rồi thoát; message nào chưa xong sẽ hiện lại sau visibility timeout (bài 2.5).

**Hệ quả thực tế:** cần ba giá trị khớp nhau: deregistration delay ≥ thời gian request dài nhất; `timeout-per-shutdown-phase` ≥ thời gian xử lý dở dài nhất; `stopTimeout` > thời gian tắt gọn của Spring Boot.

### 3.4 Target tracking: giữ một chỉ số quanh mục tiêu

Chính sách target tracking với mục tiêu "CPU trung bình 60%":

1. Application Auto Scaling tạo hai CloudWatch alarm: một cho scale out (chỉ số trên mục tiêu trong vài phút liên tiếp), một cho scale in (chỉ số dưới mục tiêu trong khoảng dài hơn, thường khoảng 15 phút).
2. Alarm scale out bắn: tính số task cần để đưa chỉ số về mục tiêu (tỉ lệ thuận: 6 task ở 90% CPU → khoảng 9 task để về 60%), tăng `desiredCount`.
3. Sau scale out, chờ **cooldown** (hoặc tới khi task mới ổn định) trước khi đánh giá lại scale out; scale in thận trọng hơn và có cooldown riêng.
4. Có thể tắt scale in của chính sách (`disableScaleIn`) để chỉ dùng nó cho tăng, và giảm bằng cơ chế khác.

Target tracking chỉ hoạt động tốt khi chỉ số **tỉ lệ thuận với số task**: thêm gấp đôi task thì chỉ số giảm một nửa. CPU của API thường thoả; CPU của worker chờ I/O thì không (thêm worker không làm CPU giảm vì CPU vốn đã thấp). Các chỉ số có sẵn cho ECS: CPU, bộ nhớ trung bình của service, và **`ALBRequestCountPerTarget`** (số request mỗi task).

**Hệ quả thực tế:** với API, `ALBRequestCountPerTarget` phản ánh tải trực tiếp hơn CPU (không bị ảnh hưởng bởi GC hay tác vụ nền); với worker, cần chỉ số tự tính: backlog mỗi task (mục 3.5).

### 3.5 Scale worker theo backlog của hàng đợi

Worker đơn hàng xử lý mỗi message khoảng 200 ms (mỗi task 10 message song song, khoảng 50 message mỗi giây mỗi task). Mục tiêu nghiệp vụ: đơn được xử lý trong tối đa 60 giây. Một task xử lý 50 × 60 = 3.000 message trong 60 giây, nên **backlog chấp nhận được mỗi task** là khoảng 3.000 (lấy dư địa, đặt 2.000). Chỉ số: `ApproximateNumberOfMessagesVisible / số task đang chạy`, mục tiêu 2.000.

```flow
title: Target tracking theo backlog SQS mỗi task: worker tăng theo việc tồn đọng
actors: Hàng đợi SQS orders-processing, CloudWatch (metric math), Application Auto Scaling, Worker service (ECS)
Hàng đợi SQS orders-processing -> CloudWatch (metric math): ApproximateNumberOfMessagesVisible = 24.000 | Sale bắt đầu.
CloudWatch (metric math) -> CloudWatch (metric math): backlog mỗi task = 24.000 / 4 task = 6.000 | Mục tiêu 2.000.
CloudWatch (metric math) -> Application Auto Scaling: alarm scale out bắn
Application Auto Scaling -> Worker service (ECS): desiredCount 4 lên 12 | 24.000 / 2.000 = 12.
Worker service (ECS) -> Hàng đợi SQS orders-processing: 12 task cùng tiêu thụ | Sau 2–3 phút khởi động.
Hàng đợi SQS orders-processing -> CloudWatch (metric math): backlog giảm dần về dưới 2.000 mỗi task
Application Auto Scaling -> Worker service (ECS): sau khoảng 15 phút dưới mục tiêu: giảm dần | Scale in thận trọng.
note: Tối đa số task phải được giới hạn bởi năng lực phía sau (database, API đối tác), không chỉ bởi backlog
```

**Hệ quả thực tế:** backlog mỗi task là chỉ số đúng cho worker; giá trị mục tiêu tính từ thời gian xử lý và độ trễ nghiệp vụ chấp nhận được, và số task tối đa tính từ năng lực của hệ thống phía sau.

### 3.6 Thời gian khởi động và dư địa

Thời gian từ khi tải tăng tới khi task mới phục vụ (số liệu minh hoạ cho Spring Boot trên Fargate):

| Bước | Thời gian |
|---|---|
| Chỉ số được ghi và alarm đủ điểm dữ liệu | 1–3 phút (metric 1 phút, vài điểm liên tiếp) |
| Fargate cấp task, kéo image | 20–60 giây (phụ thuộc kích thước image, endpoint ECR) |
| JVM và Spring Boot khởi động | 15–40 giây |
| ALB health check đủ số lần thành công | 15–30 giây |

Tổng có thể 2–5 phút. Ba cách đối phó:

1. **Dư địa:** đặt mục tiêu thấp hơn (CPU 50% thay vì 70%) để task hiện có chịu được đột biến trong lúc chờ.
2. **Rút ngắn khởi động:** image nhỏ, layer phụ thuộc được cache, CPU cao hơn khi khởi động, CDS/AOT cache của JVM, health check chu kỳ ngắn.
3. **Scale trước:** scheduled scaling trước sự kiện biết trước; ECS cũng hỗ trợ predictive scaling dựa trên lịch sử tải.

**Hệ quả thực tế:** với đột biến biết trước (sale), scheduled scaling là bắt buộc; target tracking xử lý phần không đoán trước được.

### 3.7 Cross-zone load balancing

ALB có node ở mỗi AZ được bật. Với **cross-zone load balancing** (luôn bật với ALB, tuỳ chọn với NLB), node ở AZ a phân request cho đích ở mọi AZ, nên tải chia đều theo số đích dù các AZ có số task khác nhau. NLB mặc định tắt cross-zone: mỗi node chỉ gửi tới đích cùng AZ, nên AZ có ít task hơn sẽ quá tải nếu DNS chia đều client giữa các node. Bật cross-zone cho NLB làm tải đều hơn nhưng phát sinh phí truyền dữ liệu chéo AZ.

**Hệ quả thực tế:** giữ số task đều giữa các AZ (ECS mặc định cân bằng theo AZ), và với NLB cân nhắc đánh đổi giữa tải đều và chi phí chéo AZ.

## 4. Sử dụng trong thực tế

Mục này cấu hình ALB, Spring Boot và auto scaling cho các service ShopNow.

### 4.1 Spring Boot tắt gọn và keep-alive đúng

```yaml
server:
  shutdown: graceful
  tomcat:
    keep-alive-timeout: 75s          # dài hơn idle timeout 60 giây của ALB
    connection-timeout: 20s
spring:
  lifecycle:
    timeout-per-shutdown-phase: 25s  # thời gian chờ request và việc dở hoàn tất
management:
  endpoint:
    health:
      probes:
        enabled: true                 # /actuator/health/readiness và liveness
```

Task definition đặt `stopTimeout: 40` (lớn hơn 25 giây của Spring cộng thời gian đóng bean). Target group đặt deregistration delay 30 giây (request dài nhất của catalog dưới 10 giây), slow start 60 giây, health check `/actuator/health/readiness` mỗi 10 giây, 3 lần thành công. Với bốn giá trị này khớp nhau, scale in và deploy không còn lỗi 502 trong load test (mục 4.6).

### 4.2 Scale API theo request mỗi task

```hcl
resource "aws_appautoscaling_target" "catalog" {
  service_namespace  = "ecs"
  resource_id        = "service/shopnow-prod/catalog"
  scalable_dimension = "ecs:service:DesiredCount"
  min_capacity       = 6        # 2 task mỗi AZ: chịu mất một AZ
  max_capacity       = 60       # giới hạn bởi kết nối database và quota Fargate
}

resource "aws_appautoscaling_policy" "catalog_requests" {
  name               = "catalog-requests-per-target"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = aws_appautoscaling_target.catalog.service_namespace
  resource_id        = aws_appautoscaling_target.catalog.resource_id
  scalable_dimension = aws_appautoscaling_target.catalog.scalable_dimension
  target_tracking_scaling_policy_configuration {
    predefined_metric_specification {
      predefined_metric_type = "ALBRequestCountPerTarget"
      resource_label         = "${aws_lb.public.arn_suffix}/${aws_lb_target_group.catalog.arn_suffix}"
    }
    target_value       = 600      # request mỗi task mỗi phút, đo từ load test ở CPU khoảng 50%
    scale_out_cooldown = 60
    scale_in_cooldown  = 300
  }
}
```

Các quyết định: `min_capacity` 6 để khi một AZ mất, 4 task còn lại vẫn chịu được tải thấp điểm; `max_capacity` tính từ kết nối database (60 task × pool 10 = 600 kết nối, dưới `max_connections` của Aurora với dư địa); mục tiêu 600 request mỗi phút mỗi task lấy từ load test, ứng với CPU khoảng 50% để còn dư địa cho đột biến. Thêm một chính sách target tracking thứ hai theo CPU 70% làm lưới an toàn; khi có nhiều chính sách, Application Auto Scaling scale out theo chính sách đòi nhiều task nhất và chỉ scale in khi mọi chính sách đồng ý.

Cách tìm con số 600: chạy load test tăng dần trên **một** task, ghi lại request mỗi phút tại các mức CPU 40%, 50%, 60%, 70% cùng độ trễ p99. Điểm mà p99 bắt đầu tăng nhanh (thường quanh 65–75% CPU với Spring Boot) là giới hạn thực tế của một task; mục tiêu scale đặt ở khoảng 70–80% giới hạn đó để chừa dư địa cho đột biến trong lúc task mới khởi động. Làm lại phép đo sau mỗi thay đổi lớn về code hoặc cấu hình task (thêm CPU, đổi phiên bản Java), vì con số này thay đổi theo chúng. Ghi kết quả đo vào tài liệu của service cùng ngày đo và phiên bản, để lần sau biết con số đến từ đâu.

### 4.3 Scale worker theo backlog SQS

Chính sách target tracking với chỉ số tự tính bằng metric math:

```hcl
resource "aws_appautoscaling_policy" "order_worker_backlog" {
  name               = "order-worker-backlog-per-task"
  policy_type        = "TargetTrackingScaling"
  service_namespace  = "ecs"
  resource_id        = "service/shopnow-prod/order-worker"
  scalable_dimension = "ecs:service:DesiredCount"
  target_tracking_scaling_policy_configuration {
    target_value = 2000
    customized_metric_specification {
      metrics {
        id = "visible"
        metric_stat {
          metric {
            namespace   = "AWS/SQS"
            metric_name = "ApproximateNumberOfMessagesVisible"
            dimensions {
              name  = "QueueName"
              value = "orders-processing"
            }
          }
          stat = "Average"
        }
        return_data = false
      }
      metrics {
        id = "tasks"
        metric_stat {
          metric {
            namespace   = "ECS/ContainerInsights"
            metric_name = "RunningTaskCount"
            dimensions {
              name  = "ClusterName"
              value = "shopnow-prod"
            }
            dimensions {
              name  = "ServiceName"
              value = "order-worker"
            }
          }
          stat = "Average"
        }
        return_data = false
      }
      metrics {
        id          = "backlog_per_task"
        expression  = "visible / IF(tasks > 0, tasks, 1)"
        return_data = true
      }
    }
    scale_in_cooldown  = 300
    scale_out_cooldown = 60
  }
}
```

`RunningTaskCount` cần Container Insights bật cho cluster. Biểu thức `IF` tránh chia cho 0 khi service đang ở 0 task (nếu cho phép `min_capacity = 0`). `max_capacity` của worker đặt theo năng lực API của đối tác vận chuyển (họ chịu tối đa 200 request mỗi giây) và kết nối database, vì backlog lớn không có nghĩa là nên có 500 worker.

### 4.4 Chuẩn bị cho sale bằng scheduled scaling

```bash
# 19:30 nâng tối thiểu lên 30 task trước giờ sale; 22:30 trả về 6
aws application-autoscaling put-scheduled-action --service-namespace ecs \
  --resource-id service/shopnow-prod/catalog --scalable-dimension ecs:service:DesiredCount \
  --scheduled-action-name flash-sale-up --timezone "Asia/Ho_Chi_Minh" \
  --schedule "at(2026-11-20T19:30:00)" --scalable-target-action MinCapacity=30,MaxCapacity=80

aws application-autoscaling put-scheduled-action --service-namespace ecs \
  --resource-id service/shopnow-prod/catalog --scalable-dimension ecs:service:DesiredCount \
  --scheduled-action-name flash-sale-down --timezone "Asia/Ho_Chi_Minh" \
  --schedule "at(2026-11-20T22:30:00)" --scalable-target-action MinCapacity=6,MaxCapacity=60
```

Nâng **tối thiểu** thay vì đặt cứng số task: target tracking vẫn tăng thêm nếu tải vượt dự kiến. 30 phút trước giờ sale đủ cho task khởi động, làm ấm cache (bài `redis-hot-key-big-key`), và cho đội kiểm tra dashboard. Kèm theo: báo trước cho đội database (Aurora có thể cần thêm reader), và kiểm tra service quota (mục 4.5). Hạ về 22:30 để không trả tiền thừa; scale in sau đó diễn ra dần theo cooldown.

### 4.5 Service quota trước khi cần

Auto scaling thất bại im lặng khi chạm quota: ECS ghi sự kiện "unable to place task" và `desiredCount` không đạt được. Các quota ShopNow kiểm tra trước mỗi sự kiện lớn:

```bash
aws service-quotas get-service-quota --service-code fargate --quota-code L-3032A538   # vCPU Fargate on-demand
aws service-quotas list-service-quotas --service-code elasticloadbalancing \
  --query 'Quotas[?contains(QuotaName, `Targets per`)].[QuotaName,Value]'
```

Mã quota cụ thể tra trong Service Quotas Console theo dịch vụ (mã ở trên là ví dụ, kiểm tra trước khi dùng). Ngoài vCPU Fargate, cần xem: số task mỗi service, số đích mỗi target group, số IP trống trong subnet (bài 2.1), concurrency của Lambda (bài 4.2), kết nối tối đa của database. Xin tăng quota trước vài ngày, vì một số yêu cầu cần AWS duyệt. Đặt CloudWatch alarm trên metric sử dụng quota (Service Quotas tích hợp với CloudWatch cho nhiều quota) ở mức 80%.

### 4.6 Kiểm chứng: load test có scale in và deploy

Kịch bản k6 ShopNow chạy trên staging trước mỗi thay đổi cấu hình scaling:

1. Tăng tải từ 100 lên 3.000 request mỗi giây trong 2 phút (đột biến), giữ 10 phút, giảm về 100 trong 1 phút, giữ 20 phút.
2. Giữa giai đoạn giữ cao, kích hoạt một lần deploy.
3. Đo: số request lỗi (mục tiêu 0 với lỗi do ALB), độ trễ p99 trong đột biến, thời gian từ lúc tải tăng tới lúc số task đạt mục tiêu, số lần scale trong giai đoạn giảm (phát hiện flapping).

Lần đầu chạy ở ShopNow (số liệu minh hoạ): 0,4% lỗi 502 khi scale in (keep-alive 60 giây bằng idle timeout), p99 vọt lên 4 giây trong 3 phút đầu đột biến (mục tiêu CPU 70% quá cao), và 6 lần scale lên xuống trong 20 phút sau tải (cooldown scale in 60 giây). Sau khi sửa theo mục 4.1–4.2: 0 lỗi, p99 dưới 800 ms, 2 lần scale in đều đặn.

### 4.7 Khi nào dùng NLB

ShopNow dùng NLB cho hai trường hợp: dịch vụ nhận webhook của ngân hàng yêu cầu IP tĩnh để ngân hàng whitelist (NLB có IP tĩnh theo từng AZ, hoặc Elastic IP), và công bố một service nội bộ cho account đối tác qua PrivateLink (PrivateLink yêu cầu NLB phía sau). Khác biệt cần nhớ khi chuyển từ ALB: NLB không hiểu HTTP nên health check HTTP vẫn được nhưng không có định tuyến theo đường dẫn; NLB giữ IP nguồn của client (Security Group của task phải cho phép dải IP client, không chỉ Security Group của load balancer, trừ khi tắt client IP preservation); idle timeout TCP của NLB dài hơn (350 giây) và kết nối dài được giữ trên cùng một đích nên phân tải theo kết nối, không theo request: client giữ kết nối lâu (gRPC) có thể làm tải lệch giữa các task.

### 4.8 Access log của ALB để điều tra lỗi

Metric cho biết **có** lỗi; access log cho biết **request nào**. Bật access log ghi vào S3, tạo bảng Athena theo mẫu của AWS, rồi truy vấn khi có đợt 502:

```sql
SELECT time, client_ip, request_url, target_ip, elb_status_code, target_status_code,
       target_processing_time, error_reason
FROM alb_logs
WHERE day = '2026/11/20' AND elb_status_code = 502
ORDER BY time
LIMIT 100;
```

Cách đọc: `target_status_code` trống cùng `target_processing_time` bằng `-1` nghĩa là ALB không nhận được phản hồi nào từ đích (kết nối bị đóng, task bị kill); cột `error_reason` (ở các phiên bản log mới) cho lý do cụ thể. Nhóm theo `target_ip` cho biết lỗi tập trung ở vài task (task đang tắt, task có vấn đề riêng) hay rải đều (cấu hình chung sai). Access log tính phí lưu trữ S3; ShopNow giữ 30 ngày bằng lifecycle.

### 4.9 Worker SQS tắt gọn khi bị scale in

Worker không đứng sau ALB, nên không có deregistration delay; tắt gọn hoàn toàn do ứng dụng. Với Spring Cloud AWS, container listener dừng nhận message mới khi context đóng và chờ các message đang xử lý trong một khoảng thời gian cấu hình được:

```java
@Bean
SqsMessageListenerContainerFactory<Object> defaultSqsListenerContainerFactory(SqsAsyncClient client) {
    return SqsMessageListenerContainerFactory.builder()
        .sqsAsyncClient(client)
        .configure(o -> o
            .maxConcurrentMessages(10)
            .listenerShutdownTimeout(Duration.ofSeconds(25))      // chờ message đang xử lý khi tắt
            .acknowledgementShutdownTimeout(Duration.ofSeconds(5)))
        .build();
}
```

`stopTimeout` của task worker đặt 40 giây, lớn hơn tổng hai giá trị trên cộng thời gian đóng bean. Message nào không xử lý kịp không bị xoá và sẽ hiện lại sau visibility timeout, nên tắt không gọn chỉ làm chậm chứ không mất việc, miễn consumer idempotent. Kiểm chứng: trong lúc load test hàng đợi, giảm `desiredCount` của worker và xác nhận không có message nào vào DLQ, không có xử lý trùng tác dụng phụ.

## 5. Bẫy thường gặp và sự cố

### 5.1 502 khi scale in

- **Triệu chứng:** mỗi lần scale in, `HTTPCode_ELB_502_Count` tăng trong vài chục giây; người dùng thấy lỗi lẻ tẻ.
- **Nguyên nhân:** keep-alive của Tomcat bằng hoặc ngắn hơn idle timeout của ALB; hoặc thiếu graceful shutdown, task bị SIGKILL khi còn request.
- **Phát hiện:** 502 trùng thời điểm task `DEACTIVATING`; access log của ALB có `target_status_code` trống (kết nối bị đóng).
- **Khắc phục:** cấu hình như mục 4.1.
- **Phòng ngừa:** load test có scale in (mục 4.6); bật access log ALB vào S3.

### 5.2 Scale không kịp đợt tải đột biến

- **Triệu chứng:** 3–5 phút đầu sale lỗi và độ trễ cao, sau đó ổn định khi đủ task.
- **Nguyên nhân:** chỉ dựa vào target tracking; mục tiêu cao, không dư địa; khởi động task chậm.
- **Phát hiện:** so sánh thời điểm tải tăng, thời điểm alarm bắn, thời điểm task mới khoẻ.
- **Khắc phục:** tăng tạm `desiredCount` bằng tay.
- **Phòng ngừa:** scheduled scaling cho sự kiện biết trước, mục tiêu thấp hơn, rút ngắn khởi động.

### 5.3 Flapping: scale lên xuống liên tục

- **Triệu chứng:** số task dao động giữa 8 và 14 mỗi vài phút dù tải ổn định; mỗi lần scale in có ít lỗi.
- **Nguyên nhân:** cooldown scale in quá ngắn; hai chính sách mâu thuẫn (step scaling tự viết thêm task, target tracking bớt); chỉ số nhiễu (CPU nhảy theo GC).
- **Phát hiện:** lịch sử hoạt động của scalable target (`describe-scaling-activities`).
- **Khắc phục:** tăng `scale_in_cooldown`, bỏ chính sách trùng lặp.
- **Phòng ngừa:** chỉ số ổn định (request mỗi task thay vì CPU), scale in thận trọng hơn scale out.

### 5.4 Worker không tăng dù hàng đợi tồn hàng chục nghìn

- **Triệu chứng:** đơn xử lý chậm hàng chục phút; số worker đứng yên ở mức tối thiểu.
- **Nguyên nhân:** worker scale theo CPU; worker chủ yếu chờ API bên ngoài nên CPU thấp.
- **Phát hiện:** `ApproximateAgeOfOldestMessage` tăng trong khi CPU worker dưới 20%.
- **Khắc phục:** tăng tạm số worker; đổi sang chính sách backlog mỗi task.
- **Phòng ngừa:** worker luôn scale theo backlog (mục 4.3); cảnh báo tuổi message cũ nhất.

### 5.5 Chạm quota, task mới không được đặt

- **Triệu chứng:** `desiredCount` là 40 nhưng chỉ 25 task chạy; sự kiện service báo không đặt được task.
- **Nguyên nhân:** quota vCPU Fargate của Region đã đạt (dùng chung cho mọi service và môi trường trong account), hoặc subnet hết IP.
- **Phát hiện:** sự kiện ECS service; Service Quotas usage.
- **Khắc phục:** xin tăng quota (có thể mất thời gian), giảm task của service ít quan trọng.
- **Phòng ngừa:** alarm sử dụng quota ở 80%; production ở account riêng để staging không ăn quota của production.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Chỉ số scale cho API | `ALBRequestCountPerTarget` + CPU làm lưới an toàn | Mục tiêu phải đo bằng load test |
| Chỉ số scale cho worker | Backlog mỗi task | Phải tự tính bằng metric math |
| Mục tiêu sử dụng | Thấp hơn (50%) để có dư địa | Tốn thêm task thường trực |
| Cooldown scale in | Dài (5 phút trở lên) | Giữ task thừa lâu hơn sau đỉnh |
| Deregistration delay | Vừa đủ cho request dài nhất | Quá ngắn cắt request, quá dài làm deploy chậm |
| ALB hay NLB | ALB cho HTTP; NLB cho IP tĩnh, TCP, PrivateLink | NLB phân tải theo kết nối |

## 7. Vận hành production

| Metric | Nguồn | Cảnh báo khi |
|---|---|---|
| `HTTPCode_ELB_5XX_Count` (theo mã) | ALB | > 0 kéo dài; tách 502, 503, 504 |
| `HTTPCode_Target_5XX_Count` | ALB | Tỉ lệ > 1% |
| `TargetResponseTime` p99 | ALB | Vượt SLO |
| `UnHealthyHostCount` | Target group | > 0 kéo dài |
| `RequestCountPerTarget` | Target group | Gần mục tiêu scale khi đã ở `max_capacity` |
| `desiredCount` so với `runningCount` | ECS | Lệch kéo dài (quota, lỗi đặt task) |
| Hoạt động scaling | Application Auto Scaling | Quá nhiều lần mỗi giờ (flapping) |
| Sử dụng quota | Service Quotas | > 80% |

**Checklist:** bốn giá trị tắt gọn khớp nhau (keep-alive, deregistration delay, shutdown phase, stopTimeout); health check trỏ readiness; slow start cho JVM; `min_capacity` chịu được mất một AZ; `max_capacity` theo năng lực phía sau; API scale theo request, worker theo backlog; scheduled scaling cho sự kiện; quota được theo dõi; access log ALB bật; load test có đột biến, scale in và deploy chạy trước mỗi thay đổi.

## 8. Góc phỏng vấn

:::interview "Request lỗi 502/503 khi scale in hoặc deploy trên ALB + ECS: nguyên nhân và cách graceful shutdown Spring Boot?"
502 thường do đích đóng kết nối mà ALB vẫn dùng: keep-alive của ứng dụng ngắn hơn idle timeout của ALB, hoặc task bị kill khi còn request. 503 khi không còn đích đăng ký. Thứ tự đúng: ECS hủy đăng ký đích, ALB ngừng gửi request mới và chờ deregistration delay, rồi mới SIGTERM; Spring Boot `server.shutdown=graceful` chuyển readiness sang không sẵn sàng, chờ request trong `timeout-per-shutdown-phase`, đóng pool và listener; `stopTimeout` lớn hơn thời gian đó. Đặt keep-alive dài hơn idle timeout. Kiểm chứng bằng load test có scale in.
:::

:::interview "Chọn chính sách auto scaling thế nào (target tracking, step, theo hàng đợi)? Xử lý scale lên xuống liên tục ra sao?"
Target tracking với chỉ số tỉ lệ thuận với số task: API theo request mỗi task (CPU làm lưới an toàn), worker theo backlog mỗi task tính bằng metric math, mục tiêu tính từ thời gian xử lý và độ trễ chấp nhận được. Step scaling khi cần phản ứng theo bậc. Scheduled scaling cho sự kiện biết trước, vì năng lực mới đến muộn 2–5 phút. Giới hạn `max_capacity` theo năng lực phía sau. Flapping: tăng cooldown scale in, bỏ chính sách mâu thuẫn, chọn chỉ số ổn định, scale in thận trọng hơn scale out.
:::

## Key takeaways

- Keep-alive của ứng dụng dài hơn idle timeout ALB; deregistration delay, shutdown phase, stopTimeout phải khớp nhau.
- ECS hủy đăng ký đích, chờ, rồi mới SIGTERM; Spring Boot graceful shutdown hoàn tất việc dở.
- API scale theo request mỗi task, worker scale theo backlog mỗi task; CPU không phản ánh tải của worker chờ I/O.
- Năng lực mới đến muộn vài phút: dư địa, khởi động nhanh, scheduled scaling cho sự kiện biết trước.
- `max_capacity` theo năng lực phía sau; theo dõi quota; load test có đột biến, scale in và deploy.
