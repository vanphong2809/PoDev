---
id: art-aws-shopnow-architecture
slug: aws-shopnow-architecture
title: "Dựng ShopNow trên AWS: kiến trúc tham chiếu, outbox, nhiều môi trường và CI/CD bằng OIDC"
summary: "Kiến trúc thương mại điện tử trên AWS và lý do chọn dịch vụ: đặt hàng với outbox, upload ảnh, tác vụ định kỳ, nhiều account và môi trường, CI/CD bằng OIDC, Terraform, chi phí và sự cố."
topic: aws
subtopic: "Kiến trúc"
level: advanced
readTimeMin: 28
tags: [aws, architecture, outbox, github-actions, oidc, terraform, multi-account, ecs]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-31, q-aws-32]
relatedArticles: [aws-messaging, aws-rds-aurora, aws-load-balancing-autoscaling, aws-iam-advanced, aws-high-availability-dr, system-design-saga-outbox, aws-s3-basics]
---

Các bài trước đi sâu từng dịch vụ. Bài này ghép chúng lại thành một hệ thống hoàn chỉnh: ShopNow chạy trên AWS từ DNS tới database, với luồng đặt hàng không mất sự kiện, pipeline deploy không có access key nào, hạ tầng mô tả bằng code, và môi trường staging không bao giờ chạm vào production. Đây cũng là câu hỏi thiết kế hệ thống hay gặp nhất trong phỏng vấn Senior về AWS: "thiết kế một hệ thống thương mại điện tử trên AWS và giải thích lựa chọn".

## 1. Tổng quan: kiến trúc tham chiếu là gì và tại sao cần

Mục này trình bày yêu cầu của ShopNow và bức tranh tổng thể.

### 1.1 Vấn đề cần giải quyết

Yêu cầu của ShopNow sau hai năm lên AWS:

- 2 triệu người dùng, đỉnh 8.000 request mỗi giây trong sale, tải thấp điểm bằng 3% đỉnh.
- Đặt hàng không được mất: đơn đã thanh toán phải được xử lý (trừ kho, gửi email, báo vận chuyển) kể cả khi một service tạm thời lỗi.
- Một AZ gặp sự cố không làm dừng hệ thống; mất một Region thì khôi phục trong 4 giờ (bài 4.1).
- 8 đội, mỗi đội deploy service của mình nhiều lần mỗi ngày, độc lập.
- Kiểm toán bảo mật yêu cầu: không có access key dài hạn, mọi thay đổi hạ tầng truy vết được.

Những gì từng sai: hạ tầng tạo bằng tay trên Console, staging và production khác nhau ở hàng chục chi tiết; pipeline deploy dùng một access key admin lưu trong secret của CI; sự kiện "đơn đã thanh toán" thỉnh thoảng biến mất khi service order khởi động lại.

### 1.2 Kiến trúc tham chiếu là gì

**Kiến trúc tham chiếu** là một thiết kế tổng thể chuẩn mà mọi service đi theo, gồm các khối dựng sẵn (module Terraform, pipeline, thư viện) để đội sản phẩm không phải quyết định lại những điều đã được quyết định. Với ShopNow trên AWS:

```text
 Người dùng
    |  DNS: Route 53
    v
 CloudFront (+ WAF) ---- nội dung tĩnh, ảnh ----> S3 (media, web)
    |  /api/*
    v
 ALB (public subnet, 3 AZ)
    |
    v
 ECS Fargate (private subnet, 3 AZ): catalog, cart, order, payment, ...
    |            |              |                 |
    v            v              v                 v
 Aurora PG   ElastiCache    DynamoDB         SNS / SQS / EventBridge
 (isolated)  (isolated)     (giỏ hàng,           |
                            idempotency)         v
                                          Worker ECS, Lambda (email, thumbnail,
                                          vận chuyển, phân tích)
 Quan sát: CloudWatch, X-Ray (OTel), CloudTrail -> account log
 Bảo mật: IAM role theo service, KMS, Secrets Manager, GuardDuty
```

Phép so sánh: kiến trúc tham chiếu như **quy chuẩn xây dựng của một khu đô thị**: đường điện, nước, thoát nước, phòng cháy được thiết kế một lần theo chuẩn; mỗi chủ nhà xây ngôi nhà riêng nhưng nối vào hạ tầng chung theo cùng một cách, và thanh tra biết phải kiểm tra gì.

### 1.3 Dùng để làm gì

- Cho đội mới dựng service lên production trong một ngày theo "con đường chuẩn" (golden path).
- Bảo đảm mọi service có cùng mức chịu lỗi, bảo mật, quan sát.
- Làm cơ sở cho review kiến trúc: lệch khỏi chuẩn phải có lý do.
- Trả lời câu hỏi thiết kế hệ thống trong phỏng vấn bằng một ví dụ cụ thể.

### 1.4 Vì sao chọn kiến trúc này (và khi nào không)

| Lựa chọn | Hợp khi | Không hợp khi |
|---|---|---|
| Monolith trên ECS + Aurora | Một hoặc hai đội, sản phẩm đang tìm hướng | Nhiều đội deploy độc lập, phần tải rất khác nhau |
| Microservices trên ECS + messaging (kiến trúc này) | Nhiều đội, tải lớn biến động, cần cô lập lỗi | Đội nhỏ, chưa có năng lực vận hành phân tán |
| Serverless (API Gateway + Lambda + DynamoDB) | Tải rời rạc, đội muốn tối thiểu vận hành | Tải cao liên tục (đắt hơn), độ trễ cần ổn định, Java cold start |
| Kubernetes (EKS) | Đội đã thành thạo Kubernetes, cần hệ sinh thái của nó | Đội mới với cloud |

Khi nào **không** sao chép kiến trúc này: hệ thống nhỏ hơn nhiều; một monolith tốt trên ECS với Aurora và một hàng đợi là đủ, và rẻ hơn hẳn về công vận hành. Kiến trúc nên lớn lên theo nhu cầu.

### 1.5 Bài viết này đi qua những gì

- Cơ chế: từng tầng và lý do chọn dịch vụ, luồng đặt hàng với outbox, upload ảnh, tác vụ định kỳ, nhiều account và môi trường, CI/CD bằng OIDC, Terraform.
- Thực hành: role OIDC cho GitHub Actions, workflow deploy, bảng outbox và publisher, cấu trúc Terraform, ước lượng chi phí, ghi lại quyết định kiến trúc.
- Vận hành production và năm sự cố.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Golden path | Con đường chuẩn để dựng một service mới | Template repo + module Terraform |
| Outbox | Bảng lưu sự kiện trong cùng transaction với dữ liệu nghiệp vụ | `outbox_events` |
| CDC | Đọc thay đổi từ log của database | Debezium đọc WAL |
| OIDC federation | Đổi token của nhà cung cấp danh tính lấy credential AWS | GitHub Actions assume role |
| `AssumeRoleWithWebIdentity` | API STS nhận token OIDC | Không cần access key |
| IaC | Hạ tầng mô tả bằng code | Terraform |
| Terraform state | File lưu trạng thái tài nguyên Terraform quản lý | S3 backend có khoá |
| Drift | Hạ tầng thật lệch khỏi code | Sửa tay trên Console |
| ADR | Ghi chép quyết định kiến trúc | "Vì sao chọn ECS thay EKS" |
| Environment parity | Các môi trường giống nhau về cấu trúc | Staging cùng module với production |

Mô hình tư duy: **mỗi lựa chọn dịch vụ trả lời một yêu cầu cụ thể**. Khi trình bày kiến trúc, đi từ yêu cầu (tải, độ bền, chịu lỗi, đội ngũ, chi phí) tới thành phần, không liệt kê dịch vụ rồi tìm lý do sau.

## 3. Cơ chế hoạt động

Mục này đi qua từng phần của kiến trúc và các luồng chính.

### 3.1 Từng tầng và lý do chọn

1. **Rìa:** Route 53 (DNS, health check cho DR), CloudFront (cache nội dung tĩnh và ảnh gần người dùng, giảm phí truyền dữ liệu, chặn tải ở rìa), AWS WAF (chặn bot, giới hạn tốc độ theo IP, quy tắc OWASP).
2. **Cổng vào:** ALB ở ba AZ, định tuyến theo đường dẫn tới từng service, kết thúc TLS bằng chứng chỉ ACM.
3. **Compute:** ECS Fargate cho API và worker (không quản lý máy, deploy rolling an toàn, bài 2.2, 3.3); Lambda cho tác vụ sự kiện ngắn.
4. **Dữ liệu:** Aurora PostgreSQL cho dữ liệu quan hệ (đơn hàng, sản phẩm), ElastiCache cho cache và session, DynamoDB cho giỏ hàng và khoá idempotency (truy cập theo khoá, tải lớn), S3 cho file.
5. **Bất đồng bộ:** SNS + SQS cho sự kiện đơn hàng tới nhiều consumer, EventBridge cho sự kiện giữa domain và lịch hẹn giờ.
6. **Vận hành:** CloudWatch, X-Ray qua OpenTelemetry, CloudTrail tổ chức, budget theo đội.
7. **Bảo mật:** mỗi service một task role, KMS cho dữ liệu nhạy cảm, Secrets Manager có rotation, GuardDuty, Security Hub.

**Hệ quả thực tế:** mỗi dòng trên có lý do gắn với yêu cầu ở mục 1.1; khi yêu cầu đổi (ví dụ cần tìm kiếm toàn văn), thêm thành phần mới (OpenSearch) với lý do tương tự.

### 3.2 Luồng đặt hàng không mất sự kiện: outbox

Vấn đề: service order cần **ghi đơn vào Aurora** và **phát sự kiện** `OrderPaid`. Hai thao tác ở hai hệ thống không thể nguyên tử: ghi database xong mà service chết trước khi publish thì sự kiện mất; publish trước rồi commit thất bại thì phát sự kiện cho đơn không tồn tại.

**Outbox** giải quyết bằng cách biến "phát sự kiện" thành "ghi một dòng" trong cùng transaction:

1. Transaction: cập nhật đơn sang `PAID` **và** chèn dòng vào bảng `outbox_events` (loại sự kiện, payload, thời điểm, trạng thái `NEW`). Commit cả hai hoặc không gì.
2. Một **publisher** riêng (trong service order hoặc task riêng) đọc các dòng `NEW` theo thứ tự, publish lên SNS, đánh dấu `SENT`.
3. Publisher chết giữa publish và đánh dấu: lần sau publish lại; consumer nhận trùng và phải idempotent.
4. Thay vì publisher đọc bảng, có thể dùng **CDC** (Debezium đọc WAL của Aurora) để đẩy dòng outbox ra Kafka hoặc Kinesis.

```flow
title: Đặt hàng với outbox: dữ liệu và sự kiện commit cùng nhau, publish sau
actors: API order, Aurora (orders + outbox_events), Outbox publisher, SNS order-events
API order -> Aurora (orders + outbox_events): BEGIN; UPDATE orders SET status=PAID; INSERT outbox_events(OrderPaid); COMMIT | Một transaction.
Aurora (orders + outbox_events) --> API order: commit OK | Trả kết quả cho khách ngay.
Outbox publisher -> Aurora (orders + outbox_events): SELECT ... WHERE status=NEW ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED
Outbox publisher -> SNS order-events: PublishBatch các sự kiện
SNS order-events --> Outbox publisher: OK
Outbox publisher -> Aurora (orders + outbox_events): UPDATE outbox_events SET status=SENT
note Outbox publisher: Chết sau publish trước khi UPDATE: lần sau publish lại, consumer bỏ qua bản trùng
SNS order-events -> SNS order-events: fanout tới SQS kho, email, điểm thưởng, vận chuyển (bài 2.5)
```

**Hệ quả thực tế:** outbox đổi "có thể mất sự kiện" thành "có thể trùng sự kiện", và trùng thì xử lý được bằng idempotency; đổi lại thêm một bảng, một tiến trình và độ trễ vài trăm mili giây trước khi sự kiện đi.

### 3.3 Upload ảnh, tác vụ định kỳ

- **Ảnh sản phẩm:** presigned URL để trình duyệt tải thẳng lên S3, sự kiện S3 qua SQS tới Lambda tạo thumbnail, CloudFront phục vụ ảnh với bucket riêng tư (bài 1.3).
- **Tác vụ định kỳ:** EventBridge Scheduler khởi chạy task ECS (báo cáo đêm) hoặc gửi message vào SQS (đối soát mỗi 5 phút); không chạy `@Scheduled` trong service nhiều instance, vì mỗi instance sẽ chạy cùng một việc (hoặc phải thêm khoá phân tán).
- **Hẹn giờ theo từng thực thể** (nhắc giỏ hàng, huỷ đơn quá hạn): Scheduler một lần cho mỗi thực thể, kèm job đối soát quét database làm lưới an toàn (bài 2.5).

**Hệ quả thực tế:** mọi việc chạy theo lịch đều có một nơi khởi phát duy nhất và kết quả kiểm tra được, thay vì rải rác trong code của nhiều service.

### 3.4 Nhiều account và môi trường

ShopNow tách account theo môi trường (bài 3.1): `shopnow-dev`, `shopnow-staging`, `shopnow-prod`, cộng account `shared-services` chứa ECR và hạ tầng CI, account `log`, account `security`.

- **Image** được build một lần, đẩy lên ECR ở `shared-services`, các account môi trường kéo image bằng repository policy cho phép đọc chéo account. Cùng một image (cùng digest) đi từ staging lên production.
- **Mạng:** mỗi account môi trường có VPC riêng với dải không chồng lấn; Transit Gateway nối với account mạng nếu cần.
- **Cấu hình theo môi trường** nằm ở Parameter Store của từng account, không đóng gói trong image.
- **Staging** dùng cùng module Terraform với production, khác ở kích thước (ít task hơn, instance nhỏ hơn, một NAT), để cấu trúc giống nhau mà chi phí thấp.

**Hệ quả thực tế:** staging không thể chạm vào production vì khác account và không có quyền chéo; "nó chạy trên staging" có ý nghĩa vì cấu trúc giống nhau.

### 3.5 CI/CD bằng OIDC: không còn access key

GitHub Actions có thể chứng minh danh tính của một workflow bằng **token OIDC** ký bởi GitHub, chứa thông tin repository, nhánh, môi trường. AWS IAM tin nhà cung cấp OIDC của GitHub và cho token đổi lấy credential tạm thời của một role:

1. Workflow (có quyền `id-token: write`) xin GitHub một token OIDC với audience `sts.amazonaws.com`.
2. Action `configure-aws-credentials` gọi STS `AssumeRoleWithWebIdentity` với token và ARN role.
3. STS kiểm tra chữ ký token với nhà cung cấp OIDC đã đăng ký trong account, kiểm tra **điều kiện trong trust policy** (claim `sub` phải là đúng repository, nhánh hoặc môi trường).
4. STS trả credential tạm thời (thường 1 giờ); workflow dùng nó để đẩy image, cập nhật task definition, deploy service.

```flow
title: GitHub Actions deploy lên ECS bằng OIDC, không lưu access key
actors: GitHub Actions (order-service main), STS, ECR (shared-services), ECS (shopnow-prod)
GitHub Actions (order-service main) -> GitHub Actions (order-service main): xin token OIDC: sub = repo:shopnow/order-service:environment:production
GitHub Actions (order-service main) -> STS: AssumeRoleWithWebIdentity(role deploy-order-prod, token)
STS -> STS: kiểm tra chữ ký token và điều kiện sub, aud trong trust policy | Repository khác hoặc nhánh khác: từ chối.
STS --> GitHub Actions (order-service main): credential tạm thời 1 giờ
GitHub Actions (order-service main) -> ECR (shared-services): push image order:1.43.0 (digest sha256:ab12...)
GitHub Actions (order-service main) -> ECS (shopnow-prod): đăng ký task definition mới, cập nhật service
ECS (shopnow-prod) --> GitHub Actions (order-service main): deploy ổn định (circuit breaker không kích hoạt)
note: Không có bí mật AWS nào lưu trong GitHub: lộ workflow log cũng không lộ được credential dài hạn
```

**Hệ quả thực tế:** điều kiện `sub` trong trust policy là ranh giới bảo mật quan trọng nhất; để trống hoặc dùng wildcard rộng (`repo:shopnow/*`) nghĩa là mọi repository, mọi nhánh, kể cả pull request từ fork (tuỳ cấu hình), đều deploy được lên production.

### 3.6 Hạ tầng bằng Terraform

- **Module** dùng chung cho các khối chuẩn: VPC, service ECS (task definition, service, target group, alarm, dashboard, log group có retention), hàng đợi kèm DLQ và cảnh báo, bucket kèm Block Public Access và lifecycle.
- **State** của mỗi môi trường lưu trong S3 (bucket có versioning, mã hoá), có **khoá** để hai người không apply cùng lúc (từ Terraform 1.10 có khoá bằng file trên S3 qua `use_lockfile`; trước đó dùng bảng DynamoDB).
- **Thay đổi đi qua pull request:** `terraform plan` chạy tự động và đăng kết quả, người review đọc plan, `apply` chạy từ pipeline với role có quyền tương ứng, không từ máy cá nhân.
- **Phát hiện drift:** `plan` chạy định kỳ trên production; khác biệt nghĩa là ai đó sửa tay.

**Hệ quả thực tế:** mọi tài nguyên production có nguồn gốc trong Git với người review; quyền sửa trực tiếp trên Console production chỉ còn ở role khẩn cấp.

### 3.7 Ranh giới giữa đồng bộ và bất đồng bộ

Quyết định quan trọng nhất trong luồng đặt hàng là **phần nào khách phải chờ**. ShopNow chia như sau:

1. **Đồng bộ (khách chờ):** kiểm tra giỏ hàng, giữ tồn kho tạm (bài `redis-atomicity-lua`), gọi cổng thanh toán, ghi đơn và outbox. Mỗi bước có timeout và kết quả rõ ràng; tổng thời gian mục tiêu dưới 2 giây.
2. **Bất đồng bộ (khách không chờ):** trừ tồn kho chính thức, gửi email, cộng điểm, báo vận chuyển, cập nhật phân tích. Mỗi việc là một consumer có hàng đợi, DLQ, retry riêng.

Tiêu chí phân chia: việc nào **quyết định kết quả trả về cho khách** (thanh toán thành công hay không) thì đồng bộ; việc nào chỉ là **hệ quả** của kết quả đó thì bất đồng bộ. Gọi đồng bộ càng ít dịch vụ, độ sẵn sàng của luồng càng cao: năm dịch vụ mỗi cái sẵn sàng 99,9% gọi nối tiếp chỉ cho khoảng 99,5% cho cả luồng. Việc bất đồng bộ thất bại không làm hỏng đơn; nó được retry và nếu vẫn lỗi thì vào DLQ chờ người xử lý, trong khi khách đã nhận xác nhận.

**Hệ quả thực tế:** mỗi lời gọi đồng bộ mới vào luồng thanh toán cần lý do rõ ràng; mặc định là phát sự kiện và để consumer tự xử lý.

## 4. Sử dụng trong thực tế

Mục này hiện thực các phần then chốt.

### 4.1 Nhà cung cấp OIDC và role deploy

```hcl
resource "aws_iam_openid_connect_provider" "github" {
  url            = "https://token.actions.githubusercontent.com"
  client_id_list = ["sts.amazonaws.com"]
  # thumbprint_list không còn bắt buộc với GitHub trên các phiên bản provider mới
}

data "aws_iam_policy_document" "deploy_order_trust" {
  statement {
    actions = ["sts:AssumeRoleWithWebIdentity"]
    principals {
      type        = "Federated"
      identifiers = [aws_iam_openid_connect_provider.github.arn]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:aud"
      values   = ["sts.amazonaws.com"]
    }
    condition {
      test     = "StringEquals"
      variable = "token.actions.githubusercontent.com:sub"
      values   = ["repo:shopnow/order-service:environment:production"]
    }
  }
}

resource "aws_iam_role" "deploy_order_prod" {
  name                 = "deploy-order-prod"
  assume_role_policy   = data.aws_iam_policy_document.deploy_order_trust.json
  max_session_duration = 3600
}
```

Các quyết định: `sub` khớp chính xác `environment:production` thay vì nhánh, vì GitHub Environment có thể yêu cầu người duyệt và chỉ cho nhánh được bảo vệ dùng; mỗi service một role deploy với quyền chỉ trên service ECS, task definition và `iam:PassRole` cho đúng task role của service đó (bài 3.1); không dùng wildcard trong `sub`. Role deploy ở account staging có `sub` là `environment:staging`, nên workflow staging không deploy được lên production.

### 4.2 Workflow deploy

```yaml
name: deploy-order
on:
  push:
    branches: [main]
permissions:
  id-token: write          # cần để xin token OIDC
  contents: read
jobs:
  deploy:
    runs-on: ubuntu-latest
    environment: production  # có người duyệt, chỉ nhánh main
    steps:
      - uses: actions/checkout@v4
      - uses: aws-actions/configure-aws-credentials@v4
        with:
          role-to-assume: arn:aws:iam::222233334444:role/deploy-order-prod
          aws-region: ap-southeast-1
      - uses: aws-actions/amazon-ecr-login@v2
        id: ecr
      - run: |
          IMAGE=${{ steps.ecr.outputs.registry }}/order:${{ github.sha }}
          docker buildx build --platform linux/arm64 -t "$IMAGE" --push .
          echo "IMAGE=$IMAGE" >> "$GITHUB_ENV"
      - uses: aws-actions/amazon-ecs-render-task-definition@v1
        id: render
        with:
          task-definition: deploy/task-definition.json
          container-name: order
          image: ${{ env.IMAGE }}
      - uses: aws-actions/amazon-ecs-deploy-task-definition@v2
        with:
          task-definition: ${{ steps.render.outputs.task-definition }}
          service: order
          cluster: shopnow-prod
          wait-for-service-stability: true
```

Bản rút gọn: thực tế ShopNow build image một lần ở pipeline chung (account `shared-services`), staging deploy tự động, production deploy cùng digest sau khi người duyệt chấp nhận. Tag image bằng commit SHA để truy ngược từ task đang chạy về đúng commit. `wait-for-service-stability` làm job thất bại nếu deploy không ổn định (kết hợp circuit breaker rollback của ECS, bài 2.2).

### 4.3 Bảng outbox và publisher

```sql
CREATE TABLE outbox_events (
  id           BIGSERIAL PRIMARY KEY,
  aggregate_id BIGINT       NOT NULL,
  event_type   VARCHAR(50)  NOT NULL,
  payload      JSONB        NOT NULL,
  status       VARCHAR(10)  NOT NULL DEFAULT 'NEW',
  created_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX outbox_new_idx ON outbox_events (id) WHERE status = 'NEW';
```

Publisher chạy trong service order, mỗi giây một lần, nhiều instance chạy song song an toàn nhờ `SKIP LOCKED`:

```java
@Scheduled(fixedDelay = 1000)
@Transactional
public void publishPending() {
    List<OutboxEvent> batch = jdbc.query("""
        SELECT id, aggregate_id, event_type, payload FROM outbox_events
        WHERE status = 'NEW' ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED""", OUTBOX_ROW_MAPPER);
    if (batch.isEmpty()) return;
    for (List<OutboxEvent> chunk : Lists.partition(batch, 10)) {              // PublishBatch tối đa 10
        sns.publishBatch(r -> r.topicArn(orderEventsTopic).publishBatchRequestEntries(toEntries(chunk)));
    }
    jdbc.update("UPDATE outbox_events SET status = 'SENT' WHERE id = ANY(?)", ids(batch));
}
```

Các quyết định: `FOR UPDATE SKIP LOCKED` cho nhiều instance lấy các lô khác nhau mà không chờ nhau; giữ transaction trong lúc gọi SNS là đánh đổi chấp nhận được với lô 100 và timeout ngắn của SDK (nếu SNS chậm, dòng bị khoá lâu hơn); job dọn dẹp xoá dòng `SENT` cũ hơn 7 ngày. Mỗi entry có id sự kiện (`outbox_events.id`) trong message attribute để consumer khử trùng. Cảnh báo: số dòng `NEW` cũ hơn 1 phút lớn hơn 0 nghĩa là publisher đang hỏng.

### 4.4 Cấu trúc Terraform

```text
infra/
├── modules/
│   ├── vpc/                 # bài 2.1
│   ├── ecs-service/         # task def, service, target group, autoscaling, alarm, dashboard, log group
│   ├── sqs-queue/           # hàng đợi + DLQ + alarm
│   └── aurora-cluster/
├── envs/
│   ├── staging/
│   │   ├── backend.tf       # state: s3://shopnow-tfstate-staging/... use_lockfile = true
│   │   └── main.tf          # gọi module với kích thước nhỏ
│   └── prod/
│       ├── backend.tf
│       └── main.tf
└── services/order/          # tài nguyên riêng của service order, state riêng
```

State tách theo môi trường và theo service: một lần `apply` của đội order không có khả năng chạm tới tài nguyên của đội payment, và state nhỏ thì `plan` nhanh. Module có phiên bản (tag Git); production dùng phiên bản đã chạy ổn ở staging.

### 4.5 Ước lượng chi phí của kiến trúc

Bảng ước lượng tháng cho production ở mức tải trung bình (số liệu minh hoạ, giá thay đổi theo Region và thời điểm; dùng AWS Pricing Calculator cho con số thật):

| Hạng mục | Cấu hình | Tỉ trọng ước lượng |
|---|---|---|
| ECS Fargate (ARM, Spot cho worker) | Trung bình 40 task 1 vCPU 2 GB | Lớn nhất |
| Aurora PostgreSQL | 2 × `db.r7g.xlarge` + lưu trữ, I/O | Lớn |
| ElastiCache | 3 node | Trung bình |
| ALB, NAT Gateway (3), endpoint | | Trung bình |
| CloudFront, truyền dữ liệu ra | | Trung bình, tăng theo người dùng |
| CloudWatch (log, metric), X-Ray | | Cần kiểm soát (bài 3.4) |
| SQS, SNS, DynamoDB, Lambda, S3 | | Nhỏ ở quy mô này |

Thói quen ShopNow: mỗi đề xuất kiến trúc mới kèm ước lượng chi phí theo bảng như trên và chi phí trên mỗi đơn hàng dự kiến; sau một tháng chạy thật, so với ước lượng để cải thiện lần ước lượng sau.

### 4.6 Ghi lại quyết định kiến trúc

Mỗi lựa chọn quan trọng có một ADR ngắn trong repository kiến trúc:

```text
ADR-012: Dùng outbox + SNS cho sự kiện đơn hàng thay vì publish trực tiếp
Bối cảnh: sự kiện OrderPaid thỉnh thoảng mất khi service khởi động lại (3 lần trong quý).
Quyết định: bảng outbox_events trong cùng transaction, publisher SKIP LOCKED, consumer idempotent.
Phương án đã cân nhắc: CDC bằng Debezium (thêm hạ tầng Kafka Connect, chưa cần ở quy mô này);
                       EventBridge Pipes đọc từ ... (không đọc trực tiếp từ PostgreSQL).
Hệ quả: sự kiện trễ tối đa khoảng 1–2 giây; consumer phải khử trùng; thêm job dọn bảng.
Trạng thái: chấp nhận, 2026-09-12.
```

ADR trả lời câu hỏi mà người mới (và chính đội sau một năm) luôn đặt ra: "vì sao lại làm thế này?". Chúng cũng là nguyên liệu tốt nhất để trả lời câu hỏi phỏng vấn về thiết kế, vì mỗi ADR có bối cảnh, phương án, và đánh đổi.

### 4.7 Golden path cho service mới

Đội mới tạo service bằng template repository gồm: ứng dụng Spring Boot mẫu (Actuator, graceful shutdown, structured logging, OpenTelemetry, cấu hình keep-alive như bài 3.3), Dockerfile đa kiến trúc, workflow CI/CD dùng OIDC, thư mục Terraform gọi module `ecs-service` với tham số tên service, và checklist ra production (alarm có runbook, test tải, diễn tập failover database). Thời gian từ "tạo repo" tới "service chạy trên staging" giảm từ khoảng hai tuần xuống dưới một ngày; quan trọng hơn, mọi service mới mặc định đúng những điều các bài trước đã học được qua sự cố. Đội platform coi golden path là một sản phẩm: có người phụ trách, có phiên bản, có ghi chú thay đổi; khi một bài học mới xuất hiện (ví dụ cấu hình keep-alive sau sự cố 502), nó được đưa vào template và các service cũ nhận pull request cập nhật tự động, thay vì chỉ nằm trong một tài liệu ít người đọc.

### 4.8 Phát hành an toàn: canary và cờ tính năng

Deploy rolling thay toàn bộ task trong vài phút; lỗi lọt qua test sẽ ảnh hưởng mọi người dùng trước khi alarm kịp bắn. ShopNow thêm hai lớp:

- **Canary ở mức traffic:** với service quan trọng (order, payment), deploy blue/green qua ECS (tích hợp sẵn hoặc qua CodeDeploy) chuyển 10% request sang phiên bản mới trong 10 phút; alarm tỉ lệ lỗi và độ trễ của target group mới là điều kiện để tiếp tục, vi phạm thì tự quay lại. Chi phí: chạy hai phiên bản song song trong lúc chuyển.
- **Cờ tính năng:** code mới được deploy ở trạng thái tắt, bật dần theo phần trăm người dùng qua AWS AppConfig (có kiểm tra cấu hình và tự quay lại theo alarm) hoặc một hệ thống cờ tính năng khác. Deploy và phát hành tính năng tách khỏi nhau: deploy hằng ngày, bật tính năng khi sẵn sàng, tắt trong vài giây khi có vấn đề mà không cần deploy lại.

Quy tắc: thay đổi schema database luôn tương thích ngược qua hai bước (thêm cột, deploy code dùng cả hai, rồi mới bỏ cột cũ), vì trong lúc canary hai phiên bản code chạy cùng lúc trên cùng database.

### 4.9 Môi trường tạm cho pull request

Đội frontend và QA cần thử thay đổi của một pull request trước khi gộp. Thay vì dùng chung staging, mỗi pull request có nhãn `preview` được dựng một môi trường tạm trong account dev: một service ECS mới (cùng module, 1 task), dùng chung database dev với schema riêng theo số pull request, URL riêng qua rule của ALB theo host (`pr-482.dev.shopnow.vn`). Workflow dọn dẹp xoá môi trường khi pull request đóng, và một job hằng đêm xoá mọi môi trường tạm quá 7 ngày để không bỏ quên tài nguyên. Chi phí được giới hạn bằng budget riêng cho tag `env=preview`. Cái giá: thêm độ phức tạp cho pipeline; ShopNow chỉ bật cho các service có giao diện người dùng thay đổi thường xuyên, các service nội bộ vẫn dùng staging chung. Môi trường tạm không bao giờ có quyền vào account staging hay production.

## 5. Bẫy thường gặp và sự cố

### 5.1 Staging dùng chung tài nguyên với production

- **Triệu chứng:** một load test trên staging làm chậm production; dữ liệu test xuất hiện trong báo cáo doanh thu.
- **Nguyên nhân:** staging và production cùng account, staging trỏ vào cùng hàng đợi SNS hoặc cùng bucket "tạm thời"; cấu hình nhầm biến môi trường.
- **Phát hiện:** CloudTrail thấy role staging gọi tài nguyên production; dữ liệu lạ trong production.
- **Khắc phục:** tách tài nguyên, dọn dữ liệu test.
- **Phòng ngừa:** mỗi môi trường một account, không có quyền chéo giữa staging và production.

### 5.2 Access key deploy dài hạn bị lộ

- **Triệu chứng:** CloudTrail thấy access key của user `ci-deploy` được dùng từ IP lạ, tạo tài nguyên ở Region không dùng.
- **Nguyên nhân:** pipeline cũ lưu access key admin trong secret của CI; key lộ qua một bước in biến môi trường hoặc qua một action bên thứ ba bị chiếm quyền.
- **Phát hiện:** GuardDuty, cảnh báo chi phí, CloudTrail.
- **Khắc phục:** quy trình access key bị lộ (bài 1.2).
- **Phòng ngừa:** OIDC với điều kiện `sub` chặt; SCP cấm tạo access key; ghim phiên bản các action bên thứ ba theo commit SHA.

### 5.3 Sự kiện đơn hàng mất khi service khởi động lại

- **Triệu chứng:** vài đơn mỗi tuần đã thanh toán nhưng không được trừ kho, không có email.
- **Nguyên nhân:** publish SNS sau commit trong cùng request; service bị dừng (deploy, OOM) giữa commit và publish.
- **Phát hiện:** job đối soát so sánh đơn `PAID` với sự kiện đã xử lý ở kho.
- **Khắc phục:** phát lại sự kiện cho các đơn bị sót.
- **Phòng ngừa:** outbox (mục 3.2) và đối soát định kỳ.

### 5.4 Trust policy OIDC quá rộng

- **Triệu chứng:** kiểm tra bảo mật phát hiện một workflow trong repository thử nghiệm của tổ chức assume được role deploy production.
- **Nguyên nhân:** điều kiện `sub` dùng `repo:shopnow/*`, hoặc chỉ kiểm tra `aud` mà không kiểm tra `sub`.
- **Phát hiện:** Access Analyzer, review trust policy; CloudTrail `AssumeRoleWithWebIdentity` với `sub` lạ.
- **Khắc phục:** điều kiện `sub` chính xác theo repository và environment.
- **Phòng ngừa:** module Terraform tạo role OIDC bắt buộc tham số repository và environment; kiểm tra tự động cấm wildcard trong `sub`.

### 5.5 Sửa tay trên Console bị Terraform ghi đè

- **Triệu chứng:** trong sự cố, người trực tăng `max_capacity` của service bằng Console; lần deploy hạ tầng sau đó trả về giá trị cũ giữa giờ cao điểm.
- **Nguyên nhân:** drift giữa thực tế và code; `apply` đưa tài nguyên về theo code.
- **Phát hiện:** `terraform plan` hiện thay đổi không ai chủ động viết.
- **Khắc phục:** cập nhật code theo giá trị đúng, apply lại.
- **Phòng ngừa:** sau mỗi thay đổi khẩn cấp, mở pull request ghi lại vào code ngay; `plan` định kỳ phát hiện drift; hạn chế quyền sửa tay trên production.

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn | Đánh đổi |
|---|---|---|
| Outbox hay publish trực tiếp | Outbox cho sự kiện không được mất | Thêm bảng, tiến trình, độ trễ nhỏ |
| Outbox polling hay CDC | Polling ở quy mô vừa | CDC tốn hạ tầng hơn, độ trễ thấp hơn, không đụng code ứng dụng |
| Một account hay nhiều | Nhiều account | Quản lý Organizations, Identity Center, chia sẻ ECR |
| Terraform một state hay nhiều | Nhiều state theo môi trường và service | Cần chia sẻ output giữa các state |
| Microservices hay monolith | Theo số đội và nhu cầu cô lập | Microservices tốn vận hành, cần messaging và quan sát tốt |

## 7. Vận hành production

**Chỉ số toàn hệ thống trên dashboard chung:** tỉ lệ đặt hàng thành công, độ trễ p99 của luồng thanh toán, số sự kiện outbox chưa gửi, tuổi message cũ nhất của từng hàng đợi quan trọng, burn rate SLO của các service lõi, chi phí theo ngày.

**Checklist cho mỗi service lên production:** tạo từ golden path; task role tối thiểu; alarm có runbook; log có retention; tracing hoạt động qua mọi ranh giới; load test có đột biến và deploy; diễn tập failover database; sự kiện quan trọng qua outbox; consumer idempotent; ADR cho mọi lệch khỏi chuẩn; ước lượng chi phí.

**Checklist cho nền tảng:** role OIDC theo repository và environment; không access key dài hạn (SCP chặn); state Terraform có khoá và versioning; drift được phát hiện định kỳ; image cùng digest đi từ staging lên production; ghim phiên bản action bên thứ ba.

## 8. Góc phỏng vấn

:::interview "Thiết kế một hệ thống thương mại điện tử trên AWS: các thành phần và lý do chọn từng dịch vụ?"
Bắt đầu từ yêu cầu (tải và độ biến động, độ bền của đơn hàng, chịu lỗi AZ và Region, số đội, chi phí). Rìa: Route 53, CloudFront + WAF, nội dung tĩnh trên S3. Vào: ALB ba AZ. Compute: ECS Fargate cho API và worker, Lambda cho tác vụ sự kiện. Dữ liệu: Aurora cho đơn hàng, ElastiCache cho cache, DynamoDB cho giỏ hàng và idempotency, S3 cho file qua presigned URL. Bất đồng bộ: outbox trong Aurora, SNS fanout tới SQS từng consumer có DLQ, EventBridge cho sự kiện liên domain và lịch. Vận hành: CloudWatch, OpenTelemetry/X-Ray, CloudTrail. Bảo mật: role theo service, KMS, Secrets Manager, nhiều account. Nói rõ đánh đổi và chi phí; điểm trừ là liệt kê dịch vụ mà không gắn với yêu cầu.
:::

:::interview "CI/CD deploy lên AWS mà không lưu access key dài hạn thế nào? Tách môi trường bằng nhiều account ra sao?"
Đăng ký GitHub (hoặc GitLab) làm nhà cung cấp OIDC trong IAM; workflow có `id-token: write` xin token, gọi `AssumeRoleWithWebIdentity`; trust policy kiểm tra `aud` và `sub` chính xác theo repository và environment (không wildcard); role deploy chỉ có quyền trên service của mình và `iam:PassRole` đúng task role. Mỗi môi trường một account, role deploy riêng mỗi account, image build một lần ở account dùng chung và cùng digest đi từ staging lên production; GitHub Environment có người duyệt cho production; SCP chặn tạo access key.
:::

## Key takeaways

- Mỗi thành phần trong kiến trúc phải gắn với một yêu cầu cụ thể; hệ thống nhỏ bắt đầu bằng monolith trên ECS.
- Outbox biến "có thể mất sự kiện" thành "có thể trùng"; consumer idempotent và đối soát định kỳ.
- CI/CD bằng OIDC với điều kiện `sub` chặt; không còn access key dài hạn nào.
- Mỗi môi trường một account, cùng module Terraform, cùng image digest từ staging lên production.
- Golden path, ADR và ước lượng chi phí giúp mọi service mới đúng chuẩn ngay từ đầu.
