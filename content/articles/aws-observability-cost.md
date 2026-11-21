---
id: art-aws-observability-cost
slug: aws-observability-cost
title: "Quan sát và chi phí trên AWS: CloudWatch, tracing, alarm và các khoản tiền bị bỏ sót"
summary: "CloudWatch metric, log, alarm, tracing với X-Ray và OpenTelemetry; cách tính tiền truyền dữ liệu và log; Cost Explorer, budget, tag; giảm chi phí an toàn; sự cố hoá đơn log, alarm câm."
topic: aws
subtopic: "Vận hành"
level: advanced
readTimeMin: 28
tags: [aws, cloudwatch, x-ray, opentelemetry, alarms, cost-optimization, finops]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-29, q-aws-30]
relatedArticles: [aws-load-balancing-autoscaling, aws-vpc-microservices, aws-production-incidents, system-design-observability]
---

Hai câu hỏi đội vận hành phải trả lời được bất cứ lúc nào: hệ thống có đang ổn không, và tiền đang đi đâu. Trên AWS, cả hai đều có công cụ sẵn, và cả hai đều có cái bẫy: alarm cấu hình sai không bao giờ bắn, log debug để quên làm hoá đơn CloudWatch vượt cả chi phí chạy ứng dụng, một metric gắn `userId` làm số metric tăng lên hàng triệu. Bài này đi qua cách quan sát một hệ thống Spring Boot trên AWS và cách kiểm soát chi phí, theo những gì ShopNow học được qua các hoá đơn bất ngờ.

## 1. Tổng quan: quan sát và chi phí trên AWS là gì và tại sao cần

Mục này kể hai sự cố của ShopNow mở đầu cho việc đầu tư vào quan sát và chi phí.

### 1.1 Vấn đề cần giải quyết

Sự cố thứ nhất: service order trả lỗi 500 cho 8% request thanh toán trong 40 phút. Đội biết qua tin nhắn của bộ phận chăm sóc khách hàng, không qua cảnh báo. Alarm "tỉ lệ lỗi" có tồn tại, nhưng được đặt trên metric không có dữ liệu khi không có lỗi, và trạng thái "thiếu dữ liệu" được cấu hình là không bắn. Khi điều tra, đội mất 25 phút để biết lỗi nằm ở service nào trong chuỗi ALB, order, payment, vì không có trace.

Sự cố thứ hai: hoá đơn tháng tăng 70%. Ba khoản lớn nhất là thứ không ai tính khi thiết kế: CloudWatch Logs (một service bật log debug từ đợt điều tra tháng trước), truyền dữ liệu giữa các AZ (service gọi nhau qua AZ khác với payload lớn), và NAT Gateway.

### 1.2 Quan sát và chi phí là gì

**Quan sát (observability)** trên AWS dựa trên ba nguồn dữ liệu: **metric** (CloudWatch Metrics: số liệu theo thời gian), **log** (CloudWatch Logs: bản ghi sự kiện), **trace** (X-Ray hoặc OpenTelemetry: đường đi của một request qua nhiều service); cộng **CloudTrail** ghi lại mọi lệnh gọi API vào AWS. **Alarm** biến metric thành cảnh báo.

**Quản lý chi phí** dựa trên **Cost Explorer** (xem chi phí theo dịch vụ, tag, loại sử dụng), **Budgets** (ngưỡng và cảnh báo), **cost allocation tag** (phân bổ chi phí theo đội, service), **Data Exports** (dữ liệu chi phí chi tiết để phân tích), và các cơ chế giá (Savings Plans, Spot, Graviton).

Phép so sánh: quan sát là **bảng đồng hồ và hộp đen của máy bay**: đồng hồ (metric) cho biết đang bay thế nào, đèn cảnh báo (alarm) báo khi có gì sai, hộp đen (log, trace) giúp hiểu chuyện gì đã xảy ra. Quản lý chi phí là **đồng hồ nhiên liệu kèm bảng kê từng khoang tiêu hao bao nhiêu**: không có nó, bạn chỉ biết hết nhiên liệu khi đã hết.

### 1.3 Dùng để làm gì

- Phát hiện sự cố trước người dùng bằng alarm trên chỉ số có ý nghĩa.
- Tìm nhanh nguyên nhân: metric khoanh vùng, trace chỉ ra service chậm, log cho chi tiết.
- Truy vết ai đã thay đổi gì (CloudTrail).
- Biết tiền đi đâu theo service, môi trường, đội; phát hiện chi phí bất thường sớm.
- Giảm chi phí có chủ đích mà không làm giảm độ tin cậy.

### 1.4 Vì sao dùng công cụ AWS (và khi nào không)

| Lựa chọn | Ưu điểm | Nhược điểm | Hợp khi |
|---|---|---|---|
| CloudWatch + X-Ray | Có sẵn, tích hợp mọi dịch vụ AWS, không vận hành | Giao diện hạn chế, chi phí log và metric tuỳ chỉnh tăng nhanh | Đa số hệ thống trên AWS |
| OpenTelemetry + backend mã nguồn mở (Prometheus, Grafana, Tempo, Loki) | Chuẩn mở, không khoá nhà cung cấp | Phải vận hành backend (hoặc dùng bản managed của AWS) | Đội có năng lực vận hành, đa cloud |
| SaaS (Datadog, New Relic, Grafana Cloud) | Giao diện mạnh, tính năng nhiều | Chi phí theo host, theo GB có thể rất lớn | Ngân sách cho phép, cần nhanh |

ShopNow dùng CloudWatch cho metric hạ tầng và alarm, OpenTelemetry trong ứng dụng (gửi trace tới X-Ray), và Amazon Managed Grafana cho dashboard: giữ chuẩn mở ở ứng dụng, không tự vận hành backend.

Khi nào **không** đổ mọi thứ vào CloudWatch Logs: log khối lượng rất lớn ít khi đọc (log truy cập chi tiết) rẻ hơn nhiều khi ghi thẳng vào S3 và truy vấn bằng Athena.

### 1.5 Bài viết này đi qua những gì

- Cơ chế: metric và dimension, alarm và trạng thái thiếu dữ liệu, log và chi phí của chúng, tracing qua nhiều dịch vụ, CloudTrail, cách AWS tính tiền truyền dữ liệu.
- Thực hành: metric và log của Spring Boot, alarm đúng cách, tracing với OpenTelemetry, phân bổ và giảm chi phí, quy trình review chi phí hằng tháng.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Namespace | Nhóm metric | `AWS/ApplicationELB`, `ShopNow/Order` |
| Dimension | Cặp tên-giá trị phân biệt chuỗi metric | `ServiceName=order` |
| Statistic | Cách gộp điểm dữ liệu trong một khoảng | `Sum`, `Average`, `p99` |
| Alarm | Theo dõi một metric, chuyển trạng thái OK/ALARM/INSUFFICIENT_DATA | Tỉ lệ lỗi > 1% |
| Log group | Nhóm log stream của một ứng dụng | `/ecs/order` |
| Logs Insights | Ngôn ngữ truy vấn log | `stats count(*) by status` |
| EMF | Embedded Metric Format: ghi metric qua log JSON | Metric nghiệp vụ không cần gọi API |
| Trace, span | Đường đi của một request; mỗi bước là một span | ALB → order → payment |
| CloudTrail | Nhật ký mọi lệnh gọi API AWS | Ai xoá bucket lúc nào |
| Cost allocation tag | Tag dùng để phân bổ chi phí | `service=order` |
| Savings Plans | Cam kết chi tiêu theo giờ đổi lấy giá thấp hơn | Compute Savings Plans |

Mô hình tư duy: **mọi dữ liệu quan sát đều có giá**. Mỗi metric tuỳ chỉnh, mỗi GB log ghi vào, mỗi GB log được quét, mỗi trace đều tính tiền. Thiết kế quan sát là chọn **đủ** dữ liệu để phát hiện và điều tra, không phải thu thập mọi thứ.

## 3. Cơ chế hoạt động

Mục này đi qua cách từng loại dữ liệu quan sát được thu thập và tính tiền, rồi tới cơ chế tính chi phí truyền dữ liệu.

### 3.1 Metric và dimension

Mỗi **chuỗi metric** được xác định bởi namespace, tên metric và **toàn bộ tập dimension**. `RequestCount` với `{service=order, status=200}` và `{service=order, status=500}` là hai chuỗi khác nhau. Metric của dịch vụ AWS (ALB, ECS, RDS, SQS) có sẵn và miễn phí ở độ phân giải mặc định (thường 1 phút; một số dịch vụ 5 phút). Metric tuỳ chỉnh tính phí theo **số chuỗi** mỗi tháng.

Hệ quả của mô hình này: dimension có **nhiều giá trị** (userId, orderId, URL đầy đủ có id) làm số chuỗi bùng nổ; một metric gắn `userId` với 1 triệu người dùng là 1 triệu metric tuỳ chỉnh. Dimension nên có ít giá trị và ổn định: service, môi trường, endpoint đã chuẩn hoá (`/api/orders/{id}`), mã trạng thái theo nhóm (`2xx`, `5xx`).

**Hệ quả thực tế:** kiểm soát dimension là kiểm soát chi phí metric; chi tiết theo từng người dùng hay từng đơn thuộc về log và trace, không thuộc về metric.

### 3.2 Alarm và dữ liệu thiếu

Một alarm đánh giá metric theo **period** (ví dụ 60 giây), cần **M trên N điểm dữ liệu** vi phạm (ví dụ 3 trên 5) để chuyển sang ALARM. Khi không có điểm dữ liệu nào trong một period, cách xử lý được quyết định bởi **TreatMissingData**:

- `missing` (mặc định): không tính điểm đó; nếu mọi điểm đều thiếu, alarm vào `INSUFFICIENT_DATA`.
- `notBreaching`: coi như không vi phạm.
- `breaching`: coi như vi phạm.
- `ignore`: giữ trạng thái hiện tại.

Bẫy kinh điển: metric `HTTPCode_Target_5XX_Count` **không có điểm dữ liệu** khi không có lỗi nào; alarm trên nó lúc bình thường ở `INSUFFICIENT_DATA`, và nếu chỉ gửi thông báo khi vào `ALARM`, mọi thứ có vẻ ổn. Ngược lại, metric "số request thành công" mất dữ liệu có thể nghĩa là service chết hẳn; với nó, thiếu dữ liệu phải là `breaching`.

```flow
title: Một lỗi thanh toán đi từ log tới người trực
actors: Service order, CloudWatch Logs + metric filter, CloudWatch Alarm, SNS tới người trực
Service order -> CloudWatch Logs + metric filter: log JSON level=ERROR event=payment_failed | Ghi qua awslogs driver.
CloudWatch Logs + metric filter -> CloudWatch Logs + metric filter: metric filter khớp: tăng PaymentFailures thêm 1 | Không lỗi thì giá trị 0 (default value).
CloudWatch Logs + metric filter -> CloudWatch Alarm: PaymentFailures / Requests mỗi phút qua metric math
CloudWatch Alarm -> CloudWatch Alarm: 3 trên 5 phút vượt 1%: chuyển sang ALARM | TreatMissingData = notBreaching cho metric lỗi.
CloudWatch Alarm -> SNS tới người trực: thông báo kèm đường dẫn runbook
SNS tới người trực --> CloudWatch Alarm: người trực xác nhận, mở dashboard và trace
note: Metric filter có default value 0 để metric luôn có dữ liệu: alarm không rơi vào INSUFFICIENT_DATA
```

**Hệ quả thực tế:** với mỗi alarm, quyết định rõ "thiếu dữ liệu nghĩa là gì"; cảnh báo trên **tỉ lệ** (lỗi trên tổng) thay vì số tuyệt đối; và thông báo cả khi alarm ở `INSUFFICIENT_DATA` quá lâu với metric phải luôn có dữ liệu.

### 3.3 Log và chi phí của log

ECS với `awslogs` driver gửi stdout của container vào một log group. Chi phí log có ba phần:

1. **Ghi vào (ingestion):** theo GB, là phần lớn nhất (log class Standard; class Infrequent Access rẻ hơn khoảng một nửa nhưng ít tính năng hơn).
2. **Lưu trữ:** theo GB-tháng; **mặc định log group giữ log mãi mãi**, nên chi phí lưu trữ tăng không ngừng nếu không đặt retention.
3. **Truy vấn:** Logs Insights tính theo GB dữ liệu được quét.

Một service in mỗi request 5 dòng log debug, mỗi dòng 1 KB, với 1.000 request mỗi giây: khoảng 430 GB mỗi ngày, hơn 12 TB mỗi tháng. Ở mức giá ghi log cỡ nửa đô mỗi GB (số liệu minh hoạ, giá khác nhau theo Region), riêng phần ghi đã vài nghìn đô mỗi tháng, thường nhiều hơn chi phí chạy chính service đó.

**Hệ quả thực tế:** log level `INFO` trên production, log có cấu trúc gọn, đặt retention cho mọi log group, chuyển log khối lượng lớn ít đọc sang S3.

### 3.4 Tracing qua nhiều dịch vụ

Trace nối các bước xử lý của một request qua ALB, service, hàng đợi, Lambda bằng **trace context** được truyền kèm request:

1. ALB thêm header `X-Amzn-Trace-Id` vào request (nếu chưa có).
2. Ứng dụng Spring Boot với OpenTelemetry (qua Micrometer Tracing hoặc Java agent) đọc context, tạo span cho request và cho mỗi lời gọi ra ngoài (JDBC, HTTP, SDK AWS), truyền context sang lời gọi tiếp theo.
3. Khi gửi message SQS, context được đính kèm (thuộc tính hệ thống `AWSTraceHeader`, hoặc message attribute theo chuẩn W3C); consumer đọc lại để nối trace.
4. Span được gửi tới một **collector** (ADOT collector chạy sidecar hoặc service riêng), collector gửi tới X-Ray (hoặc backend OTLP khác).
5. **Sampling** quyết định giữ bao nhiêu trace: lưu mọi trace tốn kém; X-Ray mặc định giữ request đầu tiên mỗi giây cộng 5% phần còn lại.

```flow
title: Trace một đơn hàng qua ALB, ECS, SQS và Lambda
actors: ALB, Service order (OTel), SQS orders-email, Lambda gửi email
ALB -> Service order (OTel): POST /orders kèm X-Amzn-Trace-Id | Trace bắt đầu ở ALB.
Service order (OTel) -> Service order (OTel): span: INSERT orders (JDBC) 12 ms, gọi payment 340 ms
Service order (OTel) -> SQS orders-email: SendMessage kèm trace context | Span gửi message.
SQS orders-email -> Lambda gửi email: message kèm AWSTraceHeader | Context đi theo message.
Lambda gửi email -> Lambda gửi email: span xử lý 1,2 giây, gọi SES | Cùng trace id với request ban đầu.
note: Trên bản đồ trace: lời gọi payment chiếm 70% thời gian request; email chạy bất đồng bộ không ảnh hưởng người dùng
```

**Hệ quả thực tế:** trace trả lời "chậm ở đâu" trong vài giây thay vì vài chục phút đối chiếu log; điều kiện là context được truyền qua **mọi** ranh giới, kể cả hàng đợi, và log ghi kèm trace id để nhảy từ trace sang log.

### 3.5 CloudTrail

CloudTrail ghi **management event** (tạo, sửa, xoá tài nguyên, đăng nhập, `AssumeRole`) mặc định, xem được 90 ngày trong Event History; tạo **trail** để lưu lâu dài vào S3 (bản đầu tiên của management event miễn phí). **Data event** (đọc ghi object S3, gọi Lambda, thao tác item DynamoDB) phải bật riêng và tính phí theo số sự kiện; bật cho tài nguyên nhạy cảm, không bật tràn lan.

**Hệ quả thực tế:** trail tổ chức (organization trail) ghi vào account log riêng là nền tảng điều tra bảo mật; data event bật có chọn lọc cho bucket chứa dữ liệu cá nhân.

### 3.6 Cơ chế tính tiền truyền dữ liệu

Chi phí truyền dữ liệu phụ thuộc **hướng** và **ranh giới** (số liệu minh hoạ, theo bậc giá; kiểm tra bảng giá hiện hành):

| Luồng | Tính phí? |
|---|---|
| Từ Internet vào AWS | Thường miễn phí |
| Trong cùng AZ, dùng IP riêng | Miễn phí |
| Giữa hai AZ trong cùng Region | Có, tính cả chiều đi và chiều về |
| Giữa hai Region | Có |
| Ra Internet | Có, đơn giá cao nhất, giảm theo bậc khối lượng |
| Qua NAT Gateway | Phí xử lý mỗi GB, cộng các phí trên |
| CloudFront ra Internet | Có, thường rẻ hơn ra Internet trực tiếp từ Region |

Kiến trúc multi-AZ chuẩn sinh ra lưu lượng chéo AZ tự nhiên: ALB ở AZ a gửi tới task ở AZ b, task ở AZ b gọi Aurora writer ở AZ a, replication sang replica. Với payload nhỏ không đáng kể; với dịch vụ trao đổi dữ liệu lớn (xuất báo cáo, đồng bộ ảnh, Kafka) thì đáng kể.

**Hệ quả thực tế:** ước lượng lưu lượng giữa các thành phần khi thiết kế; nội dung tĩnh và tải xuống lớn đi qua CloudFront; dịch vụ "nói nhiều" với nhau có thể ưu tiên cùng AZ khi chấp nhận được đánh đổi về chịu lỗi.

### 3.7 SLO và error budget

Alarm trên ngưỡng tức thời ("lỗi trên 1% trong 3 phút") trả lời câu hỏi "có đang hỏng không". **SLO** (service level objective) trả lời câu hỏi rộng hơn: "trong 30 ngày, dịch vụ có đạt mức tin cậy đã cam kết không". Cách hoạt động:

1. Chọn **SLI** (chỉ số) có ý nghĩa với người dùng: tỉ lệ request thanh toán thành công và nhanh hơn 1 giây.
2. Đặt **SLO**: 99,9% request đạt SLI trong cửa sổ 30 ngày.
3. **Error budget** là phần còn lại: 0,1% request được phép không đạt, khoảng 43 phút tương đương nếu lỗi toàn phần.
4. **Burn rate** là tốc độ tiêu ngân sách lỗi: tiêu với tốc độ gấp 14 lần bình thường thì hết ngân sách trong khoảng 2 ngày, đáng đánh thức người trực; gấp 2 lần thì tạo ticket.

CloudWatch Application Signals hỗ trợ định nghĩa SLO trên metric ứng dụng và tính burn rate; cũng có thể tự dựng bằng metric math. Alarm theo burn rate ít nhiễu hơn alarm theo ngưỡng tức thời, vì nó bỏ qua những đợt lỗi ngắn không đáng kể và bắt được lỗi nhỏ kéo dài.

**Hệ quả thực tế:** SLO biến câu hỏi "có nên dừng ra tính năng để sửa độ tin cậy không" thành một con số: còn ngân sách lỗi thì tiếp tục, hết thì ưu tiên ổn định.

## 4. Sử dụng trong thực tế

Mục này dựng quan sát và quản lý chi phí cho ShopNow.

### 4.1 Metric của Spring Boot sang CloudWatch

```yaml
management:
  cloudwatch:
    metrics:
      export:
        namespace: ShopNow/Order
        step: 1m
  metrics:
    tags:
      service: order
      env: prod
    distribution:
      percentiles-histogram:
        http.server.requests: false
      percentiles:
        http.server.requests: 0.5, 0.99
```

Phụ thuộc `micrometer-registry-cloudwatch2`. Các quyết định: step 1 phút khớp độ phân giải alarm; bật percentile tính sẵn p50, p99 cho request thay vì histogram (histogram sinh nhiều chuỗi metric); tag chung `service`, `env`. Spring Boot gắn tag `uri` theo **mẫu đường dẫn** (`/api/orders/{id}`), không theo URL thực tế, nên không bùng nổ chuỗi; nhưng mọi metric tự định nghĩa phải theo cùng kỷ luật. Chặn metric không cần bằng `MeterFilter` (ví dụ bỏ metric chi tiết của JVM buffer pool) để giảm số chuỗi tuỳ chỉnh. Metric nghiệp vụ có nhiều chiều (theo phương thức thanh toán, theo kênh) có thể ghi bằng EMF qua log, tách biệt với metric kỹ thuật.

### 4.2 Log có cấu trúc và Logs Insights

Spring Boot 3.4+ có structured logging tích hợp:

```yaml
logging:
  structured:
    format:
      console: ecs               # JSON theo Elastic Common Schema; hoặc logstash, gelf
  level:
    root: INFO
    vn.shopnow: INFO
```

Mỗi dòng log là JSON có `@timestamp`, `log.level`, `message`, `trace.id` (khi có tracing), cộng các trường bạn thêm qua MDC (`orderId`). Truy vấn Logs Insights khi điều tra:

```text
fields @timestamp, `log.level`, message, orderId, `trace.id`
| filter `log.level` = "ERROR" and message like /payment/
| stats count(*) as errors by bin(1m)
| sort errors desc
```

Đặt retention cho mọi log group bằng Terraform (`retention_in_days = 30` cho service, 365 cho log kiểm toán), và dùng `limit` cùng khoảng thời gian hẹp khi truy vấn để không quét hàng TB. Log debug chỉ bật tạm thời cho một instance qua Actuator `/actuator/loggers` (được bảo vệ), có hẹn giờ tắt.

### 4.3 Alarm đúng cách

Alarm tỉ lệ lỗi 5xx của service order dùng metric math trên metric của ALB:

```hcl
resource "aws_cloudwatch_metric_alarm" "order_5xx_rate" {
  alarm_name          = "order-5xx-rate"
  comparison_operator = "GreaterThanThreshold"
  threshold           = 1               # phần trăm
  evaluation_periods  = 5
  datapoints_to_alarm = 3
  treat_missing_data  = "notBreaching"  # không có request nào: không coi là lỗi
  alarm_actions       = [aws_sns_topic.oncall.arn]
  ok_actions          = [aws_sns_topic.oncall.arn]

  metric_query {
    id          = "rate"
    expression  = "100 * FILL(errors, 0) / requests"
    label       = "5xx rate %"
    return_data = true
  }
  metric_query {
    id = "errors"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "HTTPCode_Target_5XX_Count"
      period      = 60
      stat        = "Sum"
      dimensions  = { LoadBalancer = aws_lb.public.arn_suffix, TargetGroup = aws_lb_target_group.order.arn_suffix }
    }
  }
  metric_query {
    id = "requests"
    metric {
      namespace   = "AWS/ApplicationELB"
      metric_name = "RequestCount"
      period      = 60
      stat        = "Sum"
      dimensions  = { LoadBalancer = aws_lb.public.arn_suffix, TargetGroup = aws_lb_target_group.order.arn_suffix }
    }
  }
}
```

Các quyết định: `FILL(errors, 0)` biến "không có điểm dữ liệu lỗi" thành 0, nên tỉ lệ luôn tính được; 3 trên 5 phút tránh báo động vì một phút nhiễu nhưng vẫn phát hiện trong vài phút; gửi cả khi về OK để người trực biết sự cố đã qua. Một alarm riêng với `treat_missing_data = "breaching"` trên `RequestCount` (giờ hoạt động) bắt trường hợp không có request nào tới (DNS hỏng, ALB không nhận traffic). Composite alarm gộp nhiều alarm liên quan thành một thông báo để người trực không nhận 20 tin cùng lúc.

### 4.4 Tracing với OpenTelemetry và X-Ray

Ứng dụng xuất trace theo OTLP tới ADOT collector chạy sidecar trong task:

```yaml
management:
  tracing:
    sampling:
      probability: 0.1          # 10% request; trace lỗi giữ nhờ tail sampling ở collector nếu cấu hình
  otlp:
    tracing:
      endpoint: http://localhost:4318/v1/traces
```

Phụ thuộc `micrometer-tracing-bridge-otel` và `opentelemetry-exporter-otlp`. Collector cấu hình exporter `awsxray` và cần quyền `xray:PutTraceSegments` trong task role. Muốn trace id có định dạng tương thích X-Ray, dùng ID generator của AWS cho OpenTelemetry (ADOT Java agent làm sẵn). Sampling 10% giữ chi phí hợp lý; request lỗi quan trọng hơn request thành công, nên collector có thể dùng tail sampling (quyết định sau khi trace hoàn tất) để giữ mọi trace có lỗi. Kiểm chứng: gửi một request, tìm trace id trong log, mở trace trong X-Ray, thấy đủ span JDBC, HTTP, SQS.

### 4.5 Phân bổ chi phí theo đội và service

1. Kích hoạt tag `service`, `team`, `env` làm cost allocation tag trong Billing (tag chỉ áp dụng cho chi phí phát sinh **sau** khi kích hoạt).
2. Budget riêng cho từng đội, lọc theo tag `team`, cảnh báo dự báo vượt 100%.
3. Cost Anomaly Detection theo dịch vụ và theo tag, báo qua SNS.
4. **Data Exports** (CUR 2.0) xuất chi phí chi tiết từng giờ, từng tài nguyên vào S3; truy vấn Athena cho các câu hỏi Cost Explorer không trả lời được:

```sql
SELECT line_item_usage_type, product_servicecode,
       resource_tags['user_service'] AS service,
       round(sum(line_item_unblended_cost), 2) AS cost
FROM cur2
WHERE billing_period = '2026-11'
GROUP BY 1, 2, 3
ORDER BY cost DESC
LIMIT 20;
```

Truy vấn này thường lộ ra các dòng như `DataTransfer-Regional-Bytes` (chéo AZ), `NatGateway-Bytes`, `DataProcessing-Bytes` của CloudWatch Logs: chính là những khoản không ai thiết kế nhưng ai cũng trả.

### 4.6 Giảm chi phí không giảm độ tin cậy

Thứ tự ShopNow áp dụng, từ ít rủi ro tới nhiều:

1. **Xoá lãng phí:** tài nguyên không có chủ, snapshot cũ, ổ EBS không gắn, môi trường thử quên tắt, log không retention.
2. **Đúng kích thước:** AWS Compute Optimizer gợi ý CPU và bộ nhớ cho task Fargate, Lambda dựa trên sử dụng thật; nhiều task được cấp gấp đôi nhu cầu.
3. **Kiến trúc:** VPC endpoint thay NAT cho S3, ECR, Logs (bài 2.1); CloudFront cho nội dung tĩnh; log ít hơn và gọn hơn; S3 lifecycle (bài 1.3).
4. **Giá:** Graviton cho Fargate, Lambda, RDS (rẻ hơn mỗi vCPU); Fargate Spot cho worker chịu gián đoạn; **Compute Savings Plans** cam kết mức chi tiêu theo giờ cho phần tải nền ổn định (áp dụng cho EC2, Fargate, Lambda), Reserved Instances cho RDS.
5. **Thời gian chạy:** tắt môi trường dev, staging ngoài giờ làm việc bằng scheduled scaling về 0.

Nguyên tắc: Savings Plans chỉ cho phần tải **chắc chắn còn** trong 1–3 năm (tính từ mức thấp điểm của 3 tháng gần nhất), không cho phần đỉnh; Spot không cho đường đi đồng bộ của người dùng.

### 4.7 Quy trình review chi phí hằng tháng

Ngày làm việc đầu tiên mỗi tháng, mỗi đội 30 phút:

1. So sánh chi phí tháng trước theo service với tháng trước nữa; mọi thay đổi trên 15% phải có lời giải thích.
2. Xem top 10 usage type tăng nhiều nhất (truy vấn mục 4.5).
3. Kiểm tra độ phủ của Savings Plans và tỉ lệ sử dụng (dưới 95% nghĩa là cam kết quá mức).
4. Xem gợi ý của Compute Optimizer và Trusted Advisor; chọn một việc để làm trong tháng.
5. Ghi kết quả vào một bảng chung: tiết kiệm được bao nhiêu, đổi lại điều gì.

Chi phí được xem như một chỉ số của sản phẩm, cạnh độ trễ và tỉ lệ lỗi; đơn vị hữu ích nhất là **chi phí trên mỗi đơn hàng** (tổng chi phí hạ tầng chia số đơn), vì nó cho biết hệ thống có rẻ đi khi tăng trưởng hay không. Con số này được vẽ trên dashboard chung của ban giám đốc kỹ thuật cạnh doanh thu, để mọi quyết định kiến trúc lớn đều được nhìn qua cả hai góc.

### 4.8 Dashboard cho người trực

Dashboard của ShopNow cho mỗi service theo cùng một bố cục, để người trực không phải học lại khi chuyển service:

1. **Hàng trên cùng (người dùng thấy gì):** request mỗi phút, tỉ lệ lỗi, p50 và p99 độ trễ, burn rate của SLO.
2. **Hàng giữa (năng lực):** số task chạy so với mong muốn, CPU và bộ nhớ, request mỗi task, backlog hàng đợi.
3. **Hàng dưới (phụ thuộc):** độ trễ và lỗi của database, cache, API bên ngoài theo từng phụ thuộc (từ span của trace hoặc metric client).
4. **Đường đánh dấu sự kiện:** thời điểm deploy, scale, failover, để thấy ngay thay đổi nào trùng với lúc chỉ số xấu đi.

Dashboard tạo bằng Terraform từ một module dùng chung, tham số là tên service. Mỗi alarm trong thông báo có đường dẫn tới dashboard và runbook của service đó. Dashboard có chi phí theo tháng mỗi dashboard (ngoài số lượng miễn phí), nên ShopNow giữ một dashboard mỗi service thay vì hàng chục dashboard cá nhân.

### 4.9 Giảm chi phí log mà không mất khả năng điều tra

Ba thay đổi giảm khoảng 60% chi phí CloudWatch Logs của ShopNow (số liệu minh hoạ):

- **Log access chi tiết ra S3:** log truy cập của ALB và Flow Logs ghi thẳng vào S3 (rẻ hơn nhiều) và truy vấn bằng Athena khi cần, không qua CloudWatch Logs.
- **Log class Infrequent Access** cho log group ít truy vấn (log của job đêm, log kiểm toán phụ), đánh đổi một số tính năng như live tail, metric filter.
- **Lấy mẫu log thành công:** request thành công chỉ ghi một dòng tóm tắt; chi tiết chỉ ghi cho request lỗi hoặc chậm hơn ngưỡng. Trace đã chứa phần chi tiết cho request được lấy mẫu.

Cùng với retention (30 ngày cho log ứng dụng, lưu trữ dài hạn bằng export sang S3 nếu cần cho kiểm toán), tổng dung lượng log giảm mà khả năng điều tra sự cố gần như không đổi. Kiểm chứng sau mỗi thay đổi: chạy lại một buổi điều tra mẫu (tìm nguyên nhân một lỗi thanh toán từ tháng trước) và xác nhận vẫn tìm được.

## 5. Bẫy thường gặp và sự cố

### 5.1 Hoá đơn CloudWatch Logs vượt chi phí compute

- **Triệu chứng:** dòng CloudWatch tăng gấp nhiều lần trong tháng; usage type `DataProcessing-Bytes` của Logs đứng đầu.
- **Nguyên nhân:** log debug bật trong một đợt điều tra rồi quên tắt; log in cả payload request và response.
- **Phát hiện:** metric `IncomingBytes` theo log group; Cost Explorer theo usage type.
- **Khắc phục:** về `INFO`, bỏ log payload.
- **Phòng ngừa:** log debug chỉ bật tạm thời có hẹn giờ; alarm trên `IncomingBytes` mỗi log group; retention bắt buộc.

### 5.2 Alarm không bao giờ bắn

- **Triệu chứng:** sự cố lỗi 8% kéo dài 40 phút, không có cảnh báo; alarm luôn hiển thị `INSUFFICIENT_DATA`.
- **Nguyên nhân:** alarm trên metric lỗi không có dữ liệu khi không lỗi, chỉ có hành động cho trạng thái `ALARM`; hoặc statistic `Average` trên metric đếm.
- **Phát hiện:** rà soát các alarm đang ở `INSUFFICIENT_DATA` lâu; diễn tập bằng cách tạo lỗi giả trên staging.
- **Khắc phục:** metric math với `FILL`, `TreatMissingData` phù hợp, statistic `Sum` cho metric đếm.
- **Phòng ngừa:** mỗi alarm mới được kiểm chứng bằng cách kích hoạt thật một lần trên staging (`aws cloudwatch set-alarm-state` chỉ kiểm tra đường thông báo, không kiểm tra điều kiện).

### 5.3 Số metric tuỳ chỉnh bùng nổ

- **Triệu chứng:** chi phí CloudWatch Metrics tăng hàng nghìn đô; dashboard chậm.
- **Nguyên nhân:** metric tự định nghĩa gắn tag `userId` hoặc URL đầy đủ có id; mỗi giá trị là một chuỗi metric.
- **Phát hiện:** Cost Explorer usage type `MetricMonitorUsage`; `list-metrics` theo namespace đếm số chuỗi.
- **Khắc phục:** bỏ tag nhiều giá trị bằng `MeterFilter`, chuyển chi tiết sang log.
- **Phòng ngừa:** review mọi metric mới về số giá trị của từng dimension.

### 5.4 Chi phí truyền dữ liệu giữa các AZ

- **Triệu chứng:** `DataTransfer-Regional-Bytes` là một trong ba khoản lớn nhất.
- **Nguyên nhân:** service xuất báo cáo kéo hàng trăm GB mỗi ngày từ Aurora writer ở AZ khác; cụm cache và ứng dụng ở các AZ khác nhau trao đổi value lớn.
- **Phát hiện:** VPC Flow Logs gộp theo cặp subnet; Data Exports theo tài nguyên.
- **Khắc phục:** chạy job nặng ở cùng AZ với nguồn dữ liệu, đọc từ reader cùng AZ, nén payload.
- **Phòng ngừa:** ước lượng lưu lượng chéo AZ khi thiết kế luồng dữ liệu lớn.

### 5.5 Không tìm ra service gây chậm

- **Triệu chứng:** API thanh toán chậm, ba đội cùng điều tra trong 30 phút, mỗi đội khẳng định service của mình bình thường.
- **Nguyên nhân:** không có trace; trace context không được truyền qua SQS và lời gọi HTTP tự viết, nên trace bị đứt.
- **Phát hiện:** trace trong X-Ray chỉ có một span; log không có trace id.
- **Khắc phục:** thêm tracing cho HTTP client và SQS.
- **Phòng ngừa:** thư viện dùng chung bật tracing mặc định; test kiểm tra trace id xuất hiện ở log của service phía sau.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Nơi lưu log | CloudWatch cho log cần truy vấn nhanh; S3 + Athena cho log lớn ít đọc | S3 truy vấn chậm hơn, không có live tail |
| Độ chi tiết metric | Dimension ít giá trị | Chi tiết theo người dùng nằm ở log, trace |
| Tỉ lệ sampling trace | 5–10% cộng giữ trace lỗi | Có thể không có trace cho request hiếm |
| Savings Plans | Cho tải nền ổn định | Cam kết 1–3 năm |
| Spot | Worker chịu gián đoạn | Bị thu hồi với 2 phút báo trước |
| Công cụ quan sát | CloudWatch + OTel | SaaS mạnh hơn nhưng có thể đắt hơn nhiều |

## 7. Vận hành production

**Bộ alarm tối thiểu cho mỗi service API:** tỉ lệ 5xx, độ trễ p99 vượt SLO, số task chạy dưới mức tối thiểu, không có request trong giờ hoạt động. **Cho worker:** tuổi message cũ nhất, DLQ khác 0. **Cho dữ liệu:** CPU, kết nối, dung lượng database; bộ nhớ và evicted của cache. **Cho chi phí:** budget dự báo, anomaly detection, `IncomingBytes` của log.

**Checklist:** mọi alarm có runbook và đã được kích hoạt thật một lần; mọi log group có retention; log `INFO` có cấu trúc kèm trace id; trace context qua HTTP, SQS, Lambda; metric tuỳ chỉnh được review về dimension; cost allocation tag kích hoạt, budget theo đội; review chi phí hằng tháng với chỉ số chi phí trên mỗi đơn hàng; CloudTrail organization trail vào account log.

## 8. Góc phỏng vấn

:::interview "Giám sát ứng dụng trên AWS: CloudWatch metric, log, alarm, X-Ray dùng thế nào? Alarm nào bắt buộc phải có?"
Metric cho xu hướng và alarm (metric dịch vụ AWS có sẵn; metric ứng dụng qua Micrometer, dimension ít giá trị); log có cấu trúc kèm trace id cho chi tiết, truy vấn bằng Logs Insights, có retention; trace qua OpenTelemetry tới X-Ray để biết chậm ở đâu, context truyền qua cả hàng đợi; CloudTrail cho thay đổi hạ tầng. Alarm bắt buộc: tỉ lệ 5xx, độ trễ p99, task dưới mức tối thiểu, không có request, tuổi message và DLQ, tài nguyên database. Cẩn thận dữ liệu thiếu: dùng `FILL` và `TreatMissingData` đúng nghĩa; cảnh báo theo tỉ lệ; kiểm chứng từng alarm.
:::

:::interview "Những khoản chi phí AWS hay bị bỏ sót và cách giảm chi phí mà không giảm độ tin cậy?"
Hay bỏ sót: NAT Gateway (phí mỗi GB), truyền dữ liệu chéo AZ và ra Internet, CloudWatch Logs (ghi vào, lưu mãi mãi mặc định), metric tuỳ chỉnh nhiều chiều, tài nguyên quên xoá, snapshot, multipart S3 dở dang. Giảm theo thứ tự rủi ro tăng dần: xoá lãng phí, đúng kích thước theo Compute Optimizer, sửa kiến trúc (VPC endpoint, CloudFront, log gọn), giá (Graviton, Spot cho worker, Savings Plans cho tải nền), tắt môi trường không dùng. Phân bổ bằng tag, budget dự báo, anomaly detection, review hằng tháng với chi phí trên mỗi đơn hàng.
:::

## Key takeaways

- Metric dùng dimension ít giá trị; chi tiết theo người dùng thuộc về log và trace.
- Mỗi alarm quyết định rõ nghĩa của dữ liệu thiếu; cảnh báo theo tỉ lệ và kiểm chứng bằng cách kích hoạt thật.
- Log mặc định giữ mãi mãi và tính tiền theo GB ghi vào: `INFO`, có cấu trúc, có retention.
- Trace context phải đi qua HTTP, SQS và Lambda để biết chậm ở đâu; sampling giữ chi phí hợp lý.
- Chi phí bị bỏ sót nằm ở NAT, chéo AZ, log; giảm theo thứ tự xoá lãng phí, đúng kích thước, kiến trúc, rồi mới tới cam kết giá.
