---
id: art-aws-compute-choices
slug: aws-compute-choices
title: "Chạy Spring Boot ở đâu trên AWS: EC2, ECS Fargate, EKS hay Lambda"
summary: "So sánh EC2, ECS Fargate, EKS và Lambda cho Java; ALB, target group, health check; deploy rolling không rớt request; Lambda Java với SnapStart; sự cố khi deploy, hết bộ nhớ, sai kiến trúc CPU."
topic: aws
subtopic: "Compute"
level: intermediate
readTimeMin: 25
tags: [aws, ecs, fargate, eks, lambda, alb, snapstart, deployment]
updatedAt: 2026-11-14
relatedQuestions: [q-aws-14, q-aws-15, q-aws-23]
relatedArticles: [aws-vpc-microservices, aws-load-balancing-autoscaling, aws-messaging, spring-boot-production, aws-fundamentals]
---

Một ứng dụng Spring Boot có thể chạy trên AWS theo ít nhất năm cách, từ thuê máy ảo tự cài Java tới chỉ đưa lên một hàm và để AWS lo mọi thứ còn lại. Mỗi cách đánh đổi giữa quyền kiểm soát, công vận hành, chi phí và các hành vi lạ như cold start. Bài này so sánh các lựa chọn từ góc nhìn đội Java, rồi đi sâu vào lựa chọn phổ biến nhất (ECS Fargate sau ALB) và Lambda cho tác vụ nhỏ, kèm những sự cố deploy hay gặp.

## 1. Tổng quan: chọn nền tảng compute là gì và tại sao cần

Mục này trình bày các workload của ShopNow và câu hỏi chọn nền tảng cho từng cái.

### 1.1 Vấn đề cần giải quyết

ShopNow có ba loại workload:

- **API** (catalog, order, cart): Spring Boot chạy liên tục, tải dao động gấp 10 lần giữa đêm và giờ sale, cần độ trễ ổn định.
- **Worker** (gửi email, xử lý đơn từ hàng đợi): chạy liên tục nhưng có thể chịu gián đoạn ngắn.
- **Tác vụ nhỏ theo sự kiện** (tạo thumbnail khi ảnh được tải lên, gửi webhook): chạy vài giây, rời rạc, có lúc không có việc cả giờ.

Phiên bản đầu, đội chạy tất cả trên 4 máy EC2 cài Java bằng tay, deploy bằng script `scp` và `systemctl restart`. Mỗi lần deploy, ứng dụng ngừng khoảng 40 giây vì Spring Boot khởi động lại; vá hệ điều hành bị trì hoãn hàng tháng; máy chạy 24/7 dù ban đêm gần như không có tải.

### 1.2 Nền tảng compute là gì

**Nền tảng compute** là nơi code của bạn thực sự chạy. AWS có một dải lựa chọn theo mức trừu tượng:

- **EC2:** máy ảo; bạn lo hệ điều hành, Java, cách deploy.
- **ECS** (Elastic Container Service): bộ điều phối container của AWS; bạn đưa image và mô tả task, ECS lo chạy đủ số lượng, thay task hỏng, nối với load balancer. Chạy trên máy EC2 của bạn hoặc trên **Fargate** (AWS lo cả máy).
- **EKS:** Kubernetes được quản lý; hợp khi đội đã dùng Kubernetes và cần hệ sinh thái của nó.
- **Lambda:** hàm chạy theo sự kiện; không có máy hay container để quản lý, tính tiền theo thời gian chạy từng lần.

Phép so sánh: EC2 là **thuê nhà trống** (tự mua nội thất, tự sửa); ECS trên EC2 là **thuê nhà có quản lý toà nhà** sắp xếp người ở; Fargate là **thuê phòng khách sạn** theo đêm, không quan tâm toà nhà; Lambda là **thuê phòng họp theo giờ**, chỉ trả khi dùng, nhưng mỗi lần vào phải chờ người mở cửa (cold start).

### 1.3 Dùng để làm gì

- API cần chạy liên tục, độ trễ ổn định: ECS Fargate (hoặc EKS).
- Worker xử lý hàng đợi: ECS Fargate, có thể dùng Fargate Spot để giảm chi phí.
- Tác vụ ngắn theo sự kiện, tải rời rạc: Lambda.
- Phần mềm cần quyền với hệ điều hành, GPU đặc thù, hoặc tối ưu chi phí ở quy mô rất lớn: EC2.

### 1.4 Vì sao chọn cái nào (và khi nào không)

| Nền tảng | Bạn quản lý | Tính tiền | Điểm mạnh | Điểm yếu |
|---|---|---|---|---|
| EC2 | Hệ điều hành, runtime, deploy, scale máy | Theo giây máy chạy | Kiểm soát tối đa, rẻ nhất khi tận dụng tốt | Công vận hành lớn |
| ECS trên EC2 | Cụm máy (AMI, scale máy), container | Theo máy | Rẻ hơn Fargate ở quy mô lớn | Vẫn phải quản lý máy |
| ECS Fargate | Image, cấu hình task | Theo vCPU và bộ nhớ của task | Không quản lý máy, đơn giản | Đắt hơn mỗi vCPU, ít tuỳ chỉnh |
| EKS | Kubernetes (manifest, add-on), node hoặc Fargate | Phí cụm theo giờ + compute | Chuẩn mở, hệ sinh thái lớn | Phức tạp, cần người hiểu Kubernetes |
| Lambda | Code, cấu hình bộ nhớ | Theo số lần gọi và GB-giây | Không tốn khi không chạy, scale rất nhanh | Cold start, tối đa 15 phút, giới hạn concurrency |

Khi nào **không** chọn Lambda cho Spring Boot: API chạy liên tục với tải đều (đắt hơn container, cold start ảnh hưởng độ trễ), tác vụ dài hơn 15 phút, ứng dụng giữ kết nối lâu (WebSocket, connection pool lớn tới database). Khi nào **không** chọn EKS: đội nhỏ chưa có kinh nghiệm Kubernetes và không cần hệ sinh thái của nó; ECS đơn giản hơn nhiều.

### 1.5 Bài viết này đi qua những gì

- Cơ chế ECS: task definition, service, Fargate, ALB và health check, deploy rolling.
- Cơ chế Lambda: vòng đời môi trường thực thi, cold start của Java, SnapStart.
- Thực hành: image Spring Boot, task definition, service ECS với deploy an toàn, Lambda Java với SnapStart, Graviton và Spot.
- Năm sự cố deploy và runtime hay gặp.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích ngắn | Ví dụ |
|---|---|---|
| Task definition | Mô tả container: image, CPU, bộ nhớ, biến môi trường, role, log | `catalog:42` (phiên bản 42) |
| Task | Một bản đang chạy của task definition | Một container catalog |
| Service (ECS) | Giữ N task chạy, thay task hỏng, nối với load balancer | `catalog` với 6 task |
| Fargate | Chế độ chạy task không cần quản lý máy EC2 | 1 vCPU, 2 GB mỗi task |
| ALB | Load balancer tầng 7 (HTTP) | Định tuyến `/api/catalog/*` |
| Target group | Nhóm đích ALB gửi request, có health check | IP của các task catalog |
| Health check | ALB gọi định kỳ một đường dẫn để biết đích còn khoẻ | `/actuator/health/readiness` |
| Rolling deployment | Thay task cũ bằng task mới dần dần | Thêm mới trước, bỏ cũ sau |
| Cold start | Lambda khởi tạo môi trường mới trước khi chạy request | JVM khởi động, nạp class |
| SnapStart | Lambda chụp trạng thái sau khởi tạo, khôi phục thay vì khởi tạo lại | Giảm cold start Java |

Mô hình tư duy: **càng trừu tượng càng ít việc, càng ít kiểm soát, và mô hình tính tiền càng gắn với mức dùng thật**. Câu hỏi chọn nền tảng là: workload chạy liên tục hay rời rạc, đội muốn quản lý tới tầng nào, và có ràng buộc nào (thời gian chạy, kết nối lâu, hệ điều hành) loại bỏ lựa chọn nào.

## 3. Cơ chế hoạt động

Mục này giải thích cách ECS chạy và thay task, cách ALB quyết định gửi request tới đâu, và cách Lambda chạy code Java.

### 3.1 ECS: từ task definition tới task đang chạy

1. Bạn đăng ký **task definition**: image (từ ECR), CPU và bộ nhớ của task, cổng, biến môi trường và secret, task role và execution role (bài 1.2), cấu hình log.
2. Bạn tạo **service** với số task mong muốn, subnet (ở nhiều AZ), Security Group, và target group của ALB.
3. Scheduler của ECS đặt task cân bằng qua các AZ. Với Fargate, mỗi task chạy trong môi trường cô lập riêng với một ENI và một IP trong subnet (chế độ mạng `awsvpc`).
4. Execution role kéo image, lấy secret; container khởi động; ECS đăng ký IP và cổng của task vào target group.
5. Task chết (crash, hết bộ nhớ, health check thất bại liên tục), service tự chạy task thay thế.

**Hệ quả thực tế:** service là vòng điều khiển "giữ cho đúng N task khoẻ"; bạn mô tả trạng thái mong muốn, ECS làm cho thực tế khớp với nó.

### 3.2 ALB, target group và health check

ALB nhận request HTTPS, áp quy tắc (theo đường dẫn, header, host) để chọn target group, rồi chọn một đích **khoẻ** trong target group (mặc định theo round robin). Health check của target group theo mặc định: gọi đường dẫn mỗi 30 giây, timeout 5 giây, 5 lần thành công liên tiếp để coi là khoẻ, 2 lần thất bại liên tiếp để coi là không khoẻ.

Hai cơ chế liên quan tới thời điểm thêm và bỏ task:

- **Health check grace period** của ECS service: trong khoảng này sau khi task khởi động, ECS bỏ qua kết quả health check thất bại, cho ứng dụng Spring Boot thời gian khởi động (thường 30–90 giây).
- **Deregistration delay** của target group (mặc định 300 giây): khi task bị bỏ, ALB ngừng gửi request mới nhưng chờ request đang xử lý hoàn tất, tối đa khoảng này, trước khi ECS dừng task.

**Hệ quả thực tế:** đường dẫn health check phải phản ánh "sẵn sàng nhận request" (Spring Boot Actuator readiness), không phải chỉ "process còn sống"; và deregistration delay nên vừa đủ dài cho request chậm nhất, không để mặc định 300 giây làm mỗi lần deploy kéo dài.

### 3.3 Deploy rolling không rớt request

Với `minimumHealthyPercent = 100` và `maximumPercent = 200`, deploy phiên bản mới của service 6 task:

1. ECS chạy thêm task phiên bản mới (tới 12 task tổng), đăng ký vào target group.
2. ALB health check task mới; khi đủ lần thành công, chúng nhận request.
3. ECS bắt đầu bỏ task cũ: chuyển sang `DRAINING`, ALB ngừng gửi request mới tới chúng, chờ request đang chạy (deregistration delay).
4. Hết khoảng chờ, ECS gửi `SIGTERM` cho container; ứng dụng có `stopTimeout` (mặc định 30 giây, tối đa 120 giây trên Fargate) để tắt gọn trước khi bị `SIGKILL`.
5. Lặp tới khi toàn bộ là phiên bản mới. Nếu task mới liên tục thất bại, **deployment circuit breaker** (nếu bật) dừng và quay lại phiên bản cũ.

```flow
title: ECS rolling deploy sau ALB: task mới khoẻ rồi mới rút task cũ
actors: ECS service, Task mới (v43), ALB, Task cũ (v42)
ECS service -> Task mới (v43): chạy task mới, đăng ký vào target group | maximumPercent 200: chạy thêm trước khi bỏ.
ALB -> Task mới (v43): health check /actuator/health/readiness | Trong grace period, thất bại không bị tính.
Task mới (v43) --> ALB: 200 OK đủ số lần liên tiếp: healthy
ALB -> Task mới (v43): bắt đầu gửi request thật
ECS service -> ALB: rút task cũ khỏi target group (DRAINING)
ALB -> Task cũ (v42): không gửi request mới, chờ request đang chạy | Deregistration delay.
ECS service -> Task cũ (v42): SIGTERM | Spring Boot tắt gọn trong stopTimeout.
Task cũ (v42) --> ECS service: dừng | Không request nào bị cắt giữa chừng.
```

**Hệ quả thực tế:** deploy không rớt request cần đủ năm thứ khớp nhau: health check đúng, grace period đủ, deregistration delay hợp lý, graceful shutdown trong ứng dụng, và `stopTimeout` lớn hơn thời gian tắt của ứng dụng. Thiếu một là có lỗi 502/503 mỗi lần deploy (sự cố 5.1, bài 3.3).

### 3.4 Lambda chạy code Java thế nào

Mỗi lần có sự kiện, Lambda tìm một **môi trường thực thi** rảnh của hàm. Không có thì tạo mới (cold start):

1. **Init:** tạo môi trường (microVM), tải code, khởi động JVM, chạy phần khởi tạo của bạn (constructor của handler, khởi tạo static: tạo SDK client, nạp cấu hình, có thể cả Spring context).
2. **Invoke:** gọi handler với sự kiện.
3. Sau khi xong, môi trường bị "đóng băng" và được giữ lại một thời gian để dùng cho lần gọi tiếp theo (warm start: bỏ qua bước 1).
4. Mỗi môi trường xử lý **một** request tại một thời điểm; 100 request đồng thời cần 100 môi trường. Số môi trường đồng thời bị giới hạn bởi concurrency của account (mặc định 1.000 mỗi Region, có thể xin tăng) và reserved concurrency của hàm.

Với Java, bước Init chậm: JVM khởi động, nạp và JIT hàng nghìn class; với Spring Boot, thêm dựng context. Cold start vài giây là bình thường cho hàm Java không tối ưu. **SnapStart** (cho Java 11 trở lên) giải quyết bằng cách chạy Init **một lần** khi publish phiên bản hàm, chụp snapshot bộ nhớ và trạng thái của môi trường, rồi các cold start sau **khôi phục từ snapshot** thay vì chạy lại Init.

```flow
title: Cold start Lambda Java: khởi tạo đầy đủ so với khôi phục từ SnapStart
actors: Sự kiện S3, Lambda service, Môi trường thực thi, Snapshot (SnapStart)
Sự kiện S3 -> Lambda service: ảnh mới, cần tạo thumbnail | Không có môi trường rảnh: cold start.
Lambda service -> Môi trường thực thi: không SnapStart: khởi động JVM, nạp class, tạo S3Client | Có thể vài giây.
Môi trường thực thi --> Lambda service: xử lý xong | Môi trường được giữ lại cho lần sau.
note: Bật SnapStart: khi publish phiên bản, Init chạy một lần và được chụp lại
Lambda service -> Snapshot (SnapStart): chụp bộ nhớ sau Init của phiên bản 7
Sự kiện S3 -> Lambda service: ảnh mới, lại cần môi trường mới
Lambda service -> Snapshot (SnapStart): khôi phục môi trường từ snapshot | Thường nhanh hơn nhiều so với Init đầy đủ.
Snapshot (SnapStart) --> Môi trường thực thi: JVM đã khởi động, client đã tạo sẵn
Môi trường thực thi --> Lambda service: xử lý xong
```

Lưu ý với SnapStart: mọi thứ tạo trong Init được **dùng chung giữa các môi trường khôi phục từ cùng snapshot**, nên giá trị phải duy nhất (số ngẫu nhiên, id) không được tạo trong Init; kết nối mạng mở trong Init có thể đã chết khi khôi phục. Runtime hook (`beforeCheckpoint`, `afterRestore` qua thư viện CRaC) cho phép xử lý.

**Hệ quả thực tế:** Lambda Java hợp cho tác vụ theo sự kiện khi bật SnapStart (hoặc dùng native image), giữ phần khởi tạo gọn, và không dùng cho API cần độ trễ ổn định dưới tải liên tục.

### 3.5 EKS ở mức tổng quan

EKS chạy control plane Kubernetes do AWS quản lý; node chạy trên EC2 (tự quản lý hoặc managed node group, hoặc Karpenter tự chọn loại máy) hoặc Fargate. Ứng dụng mô tả bằng manifest Kubernetes; quyền AWS cho pod qua IRSA hoặc EKS Pod Identity; load balancer qua AWS Load Balancer Controller. Mọi khái niệm ở mục 3.2–3.3 có tương đương (readiness probe, rolling update, `terminationGracePeriodSeconds`).

**Hệ quả thực tế:** EKS đáng chọn khi giá trị của hệ sinh thái Kubernetes (Helm, operator, tính di động giữa cloud) lớn hơn chi phí học và vận hành; với đội Java mới lên AWS, ECS Fargate thường là điểm bắt đầu đơn giản hơn.

## 4. Sử dụng trong thực tế

Mục này đưa service catalog lên ECS Fargate và hàm tạo thumbnail lên Lambda.

### 4.1 Chọn nền tảng cho từng workload của ShopNow

| Workload | Nền tảng | Lý do |
|---|---|---|
| API catalog, order, cart | ECS Fargate sau ALB | Chạy liên tục, độ trễ ổn định, không muốn quản lý máy |
| Worker xử lý đơn hàng | ECS Fargate (một phần Fargate Spot) | Chạy liên tục, chịu được task bị thu hồi vì xử lý idempotent |
| Tạo thumbnail, gửi webhook | Lambda (SnapStart) | Rời rạc, ngắn, theo sự kiện |
| Job báo cáo đêm (40 phút) | ECS task chạy theo lịch (EventBridge Scheduler) | Quá 15 phút của Lambda |

Quyết định ghi lại cùng lý do; khi điều kiện đổi (worker cần GPU, API cần WebSocket), xem lại bảng.

### 4.2 Image Spring Boot cho container

```dockerfile
FROM eclipse-temurin:21-jre-alpine AS runtime
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --chown=app:app build/extracted/dependencies/ ./
COPY --chown=app:app build/extracted/spring-boot-loader/ ./
COPY --chown=app:app build/extracted/snapshot-dependencies/ ./
COPY --chown=app:app build/extracted/application/ ./
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", \
            "org.springframework.boot.loader.launch.JarLauncher"]
```

Các quyết định: JRE thay vì JDK cho image nhỏ; các lớp tách từ jar (Spring Boot layered jar, `java -Djarmode=tools -jar app.jar extract --layers`) để layer phụ thuộc ít đổi được cache, mỗi lần deploy chỉ kéo layer ứng dụng nhỏ (giảm cả thời gian lẫn phí NAT, bài 2.1); chạy bằng user không phải root; `MaxRAMPercentage=75` để heap chiếm 75% bộ nhớ của container, chừa phần còn lại cho metaspace, thread stack, buffer ngoài heap; `ExitOnOutOfMemoryError` để task chết hẳn và được thay thay vì treo trong trạng thái hỏng. Kiến trúc CPU của image phải khớp với task (sự cố 5.5).

### 4.3 Task definition

```json
{
  "family": "catalog",
  "requiresCompatibilities": ["FARGATE"],
  "networkMode": "awsvpc",
  "cpu": "1024",
  "memory": "2048",
  "runtimePlatform": { "cpuArchitecture": "ARM64", "operatingSystemFamily": "LINUX" },
  "taskRoleArn": "arn:aws:iam::111122223333:role/catalog-task-role",
  "executionRoleArn": "arn:aws:iam::111122223333:role/ecs-execution-role",
  "containerDefinitions": [{
    "name": "catalog",
    "image": "111122223333.dkr.ecr.ap-southeast-1.amazonaws.com/catalog:1.43.0",
    "portMappings": [{ "containerPort": 8080 }],
    "stopTimeout": 45,
    "environment": [{ "name": "SPRING_PROFILES_ACTIVE", "value": "prod" }],
    "secrets": [{ "name": "DB_PASSWORD", "valueFrom": "arn:aws:secretsmanager:ap-southeast-1:111122223333:secret:catalog-db" }],
    "logConfiguration": {
      "logDriver": "awslogs",
      "options": { "awslogs-group": "/ecs/catalog", "awslogs-region": "ap-southeast-1", "awslogs-stream-prefix": "catalog" }
    }
  }]
}
```

1 vCPU và 2 GB là điểm khởi đầu đo được cho catalog; tăng CPU thường giúp Spring Boot khởi động nhanh hơn. Image gắn phiên bản cụ thể (`1.43.0`), không dùng `latest`, để biết chính xác đang chạy gì và rollback được. `stopTimeout` 45 giây lớn hơn thời gian tắt gọn của ứng dụng. Secret được ECS lấy khi khởi động task bằng execution role; bài 3.2 nói về đánh đổi giữa cách này và đọc secret trong code.

### 4.4 Service ECS với deploy an toàn

```hcl
resource "aws_ecs_service" "catalog" {
  name            = "catalog"
  cluster         = aws_ecs_cluster.prod.id
  task_definition = aws_ecs_task_definition.catalog.arn
  desired_count   = 6
  launch_type     = "FARGATE"

  network_configuration {
    subnets         = module.vpc.private_subnets      # ba AZ
    security_groups = [aws_security_group.catalog.id]
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.catalog.arn
    container_name   = "catalog"
    container_port   = 8080
  }
  deployment_minimum_healthy_percent = 100
  deployment_maximum_percent         = 200
  health_check_grace_period_seconds  = 90
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
}

resource "aws_lb_target_group" "catalog" {
  name                 = "catalog"
  port                 = 8080
  protocol             = "HTTP"
  target_type          = "ip"                          # Fargate: đích là IP của task
  vpc_id               = module.vpc.vpc_id
  deregistration_delay = 30                            # request chậm nhất của catalog dưới 10 giây
  health_check {
    path                = "/actuator/health/readiness"
    interval            = 10
    healthy_threshold   = 3
    unhealthy_threshold = 3
    matcher             = "200"
  }
}
```

Phía Spring Boot cần: `management.endpoint.health.probes.enabled=true` (bật endpoint readiness khi không chạy trên Kubernetes), `server.shutdown=graceful`, `spring.lifecycle.timeout-per-shutdown-phase=30s`. Readiness chuyển sang không sẵn sàng ngay khi ứng dụng nhận `SIGTERM`, nên ALB ngừng gửi request mới. Deregistration delay 30 giây thay cho mặc định 300 giây làm mỗi lần deploy nhanh hơn nhiều mà vẫn đủ cho request chậm nhất. Circuit breaker với rollback tránh deploy hỏng treo vô hạn.

### 4.5 Lambda Java với SnapStart

Handler tạo thumbnail, giữ khởi tạo nặng ở constructor (chạy trong Init, được chụp vào snapshot):

```java
public class ThumbnailHandler implements RequestHandler<S3Event, Void> {
    private final S3Client s3 = S3Client.builder()
        .httpClient(UrlConnectionHttpClient.create())      // client HTTP nhẹ, khởi động nhanh
        .build();

    @Override
    public Void handleRequest(S3Event event, Context ctx) {
        for (var record : event.getRecords()) {
            String key = record.getS3().getObject().getUrlDecodedKey();
            byte[] original = s3.getObjectAsBytes(b -> b.bucket("shopnow-media-prod").key(key)).asByteArray();
            byte[] thumb = Thumbnails.resize(original, 320);
            s3.putObject(b -> b.bucket("shopnow-media-prod").key(key.replace("products/", "thumbnails/")),
                         RequestBody.fromBytes(thumb));
        }
        return null;
    }
}
```

Cấu hình Terraform:

```hcl
resource "aws_lambda_function" "thumbnail" {
  function_name = "thumbnail"
  runtime       = "java21"
  architectures = ["arm64"]
  handler       = "vn.shopnow.ThumbnailHandler::handleRequest"
  memory_size   = 2048            # nhiều bộ nhớ hơn = nhiều CPU hơn = khởi tạo và xử lý ảnh nhanh hơn
  timeout       = 30
  publish       = true            # SnapStart áp dụng cho phiên bản đã publish
  snap_start { apply_on = "PublishedVersions" }
  filename      = "build/thumbnail.jar"
  role          = aws_iam_role.thumbnail.arn
}
```

SnapStart chỉ có tác dụng khi gọi **phiên bản đã publish** (hoặc alias trỏ tới nó), không phải `$LATEST`. Bộ nhớ Lambda quyết định cả CPU: hàm xử lý ảnh với 2 GB thường chạy xong nhanh tới mức tổng chi phí không cao hơn 512 MB; đo bằng công cụ AWS Lambda Power Tuning. Kiểm chứng: metric `InitDuration` (cold start không SnapStart) và `RestoreDuration` (với SnapStart) trong log REPORT của Lambda.

### 4.6 Giảm chi phí compute: Graviton và Fargate Spot

- **Graviton (ARM64):** task Fargate và Lambda trên ARM có giá mỗi vCPU thấp hơn x86 (AWS công bố mức chênh khoảng 20% cho Fargate và Lambda; số liệu minh hoạ, kiểm tra giá hiện hành). Java chạy tốt trên ARM; cần image đa kiến trúc hoặc image ARM, và kiểm tra thư viện native (ví dụ một số driver, thư viện nén).
- **Fargate Spot:** dùng năng lực dư với giá thấp hơn nhiều, có thể bị thu hồi với thông báo trước 2 phút (task nhận `SIGTERM`). Hợp với worker xử lý idempotent; không dùng cho toàn bộ API. ShopNow chạy worker theo capacity provider strategy: 2 task trên Fargate thường làm nền, phần còn lại trên Fargate Spot.

### 4.7 Kiểm chứng deploy không rớt request

Trước khi tin cấu hình ở mục 4.4, ShopNow chạy load test liên tục (k6 với 200 request mỗi giây vào API catalog) trong suốt một lần deploy trên staging và đếm response không phải 2xx. Mục tiêu là 0. Lần chạy đầu cho thấy khoảng 0,3% request lỗi 502 ngay lúc task cũ dừng: nguyên nhân là keep-alive của Tomcat ngắn hơn idle timeout của ALB (bài 3.3 giải thích). Test này được giữ trong pipeline staging cho mọi thay đổi về cấu hình deploy.

### 4.8 Job định kỳ dài: ECS task theo lịch

Job tổng hợp báo cáo doanh thu chạy khoảng 40 phút mỗi đêm, vượt giới hạn 15 phút của Lambda. ShopNow đóng gói nó thành một ứng dụng Spring Boot không có web server (`spring.main.web-application-type=none`), chạy xong thì thoát, và để **EventBridge Scheduler** khởi chạy một task ECS lúc 1 giờ sáng:

```hcl
resource "aws_scheduler_schedule" "revenue_report" {
  name                         = "revenue-report-nightly"
  schedule_expression          = "cron(0 1 * * ? *)"
  schedule_expression_timezone = "Asia/Ho_Chi_Minh"
  flexible_time_window { mode = "OFF" }
  target {
    arn      = aws_ecs_cluster.prod.arn
    role_arn = aws_iam_role.scheduler_run_task.arn       # được phép ecs:RunTask và iam:PassRole
    ecs_parameters {
      task_definition_arn = aws_ecs_task_definition.revenue_report.arn
      launch_type         = "FARGATE"
      network_configuration { subnets = module.vpc.private_subnets }
    }
    retry_policy { maximum_retry_attempts = 2 }
  }
}
```

Các quyết định: múi giờ khai báo rõ thay vì tự đổi sang UTC; role của Scheduler chỉ có quyền chạy đúng task definition này và truyền đúng hai role của task (`iam:PassRole` là quyền hay bị quên, lỗi sẽ là `AccessDenied` khi Scheduler gọi `RunTask`). Job phải chịu được chạy lại (Scheduler có thể retry, hoặc người vận hành chạy tay): ghi kết quả theo ngày với khoá duy nhất. Kết thúc thành công hay thất bại được biết qua exit code của container, theo dõi bằng sự kiện "ECS Task State Change" trên EventBridge và một cảnh báo khi exit code khác 0 hoặc khi tới 3 giờ sáng chưa có báo cáo.

## 5. Bẫy thường gặp và sự cố

### 5.1 Lỗi 502/503 mỗi lần deploy

- **Triệu chứng:** tỉ lệ lỗi tăng vọt vài chục giây mỗi lần deploy; người dùng thấy trang lỗi.
- **Nguyên nhân:** health check trỏ `/` (luôn 200 dù ứng dụng chưa sẵn sàng), hoặc không có graceful shutdown nên task cũ bị cắt request giữa chừng, hoặc `minimumHealthyPercent` thấp làm giảm năng lực trong lúc deploy.
- **Phát hiện:** metric `HTTPCode_ELB_5XX_Count` và `HTTPCode_Target_5XX_Count` của ALB trùng thời điểm deploy.
- **Khắc phục:** cấu hình như mục 4.4.
- **Phòng ngừa:** load test trong lúc deploy ở staging (mục 4.7).

### 5.2 Task bị kill vì hết bộ nhớ (exit code 137)

- **Triệu chứng:** task dừng với lý do `OutOfMemoryError: Container killed due to memory usage`, exit code 137; tự khởi động lại rồi chết tiếp dưới tải.
- **Nguyên nhân:** heap đặt bằng `-Xmx` gần bằng bộ nhớ task, không chừa chỗ cho metaspace, thread stack, buffer ngoài heap; hoặc rò rỉ bộ nhớ.
- **Phát hiện:** sự kiện "stopped reason" của task; metric `MemoryUtilization` của service (Container Insights).
- **Khắc phục:** tăng bộ nhớ task hoặc giảm heap.
- **Phòng ngừa:** `MaxRAMPercentage` 70–75%, giới hạn số thread, heap dump khi OOM để phân tích.

### 5.3 Lambda Java timeout ở lần gọi đầu

- **Triệu chứng:** webhook gửi tới đối tác thỉnh thoảng thất bại vì Lambda vượt timeout 10 giây, luôn là lần gọi đầu sau một thời gian nhàn rỗi.
- **Nguyên nhân:** cold start Java với Spring context mất 8 giây cộng thời gian xử lý.
- **Phát hiện:** log REPORT có `Init Duration` lớn trùng các lần timeout.
- **Khắc phục:** bật SnapStart, bỏ Spring context khỏi hàm nhỏ, tăng bộ nhớ.
- **Phòng ngừa:** đo cold start trước khi đưa Lambda Java vào đường đi đồng bộ; provisioned concurrency nếu cần độ trễ bảo đảm (có phí theo giờ).

### 5.4 Deploy treo vì task mới liên tục thất bại

- **Triệu chứng:** deploy chạy cả giờ không xong; service luân phiên chạy rồi dừng task mới; phiên bản cũ vẫn phục vụ nhưng sự kiện service đầy lỗi.
- **Nguyên nhân:** cấu hình mới sai (thiếu biến môi trường, secret sai ARN, Flyway migration lỗi) làm ứng dụng không khởi động; không bật circuit breaker nên ECS thử mãi.
- **Phát hiện:** sự kiện service, "stopped reason" của task, log khởi động.
- **Khắc phục:** cập nhật service về task definition cũ.
- **Phòng ngừa:** deployment circuit breaker với rollback, cảnh báo khi deploy kéo dài quá ngưỡng.

### 5.5 `exec format error` sau khi chuyển sang Graviton

- **Triệu chứng:** task không khởi động sau khi đổi `cpuArchitecture` sang `ARM64`; log container chỉ có `exec format error`.
- **Nguyên nhân:** image được build cho `amd64` trên máy CI x86.
- **Phát hiện:** `docker manifest inspect` cho thấy image chỉ có kiến trúc amd64.
- **Khắc phục:** build lại image cho `arm64` (hoặc đa kiến trúc với `docker buildx --platform linux/amd64,linux/arm64`).
- **Phòng ngừa:** pipeline build đa kiến trúc; kiểm tra kiến trúc image khớp task definition trước khi deploy.

## 6. Trade-off, so sánh và khi nào không dùng

| Câu hỏi | Gợi ý |
|---|---|
| Workload chạy liên tục, độ trễ quan trọng | ECS Fargate (hoặc EKS nếu đã dùng Kubernetes) |
| Workload rời rạc, ngắn, theo sự kiện | Lambda, Java với SnapStart |
| Chạy dài hơn 15 phút | ECS task, không phải Lambda |
| Quy mô rất lớn, tối ưu chi phí từng phần trăm | ECS trên EC2 hoặc EKS với Karpenter, Savings Plans |
| Đội nhỏ, mới lên AWS | ECS Fargate trước, chỉ thêm độ phức tạp khi có lý do |
| Worker chịu gián đoạn | Fargate Spot kết hợp Fargate thường |

## 7. Góc phỏng vấn

:::interview "Chạy Spring Boot trên EC2, ECS Fargate, EKS hay Lambda: chọn thế nào?"
Theo tính chất workload và năng lực đội. API chạy liên tục, độ trễ ổn định: ECS Fargate (không quản lý máy) hoặc EKS nếu đã có Kubernetes. Tác vụ ngắn rời rạc theo sự kiện: Lambda, Java bật SnapStart. EC2 khi cần kiểm soát hệ điều hành hoặc tối ưu chi phí ở quy mô lớn. Lambda không hợp với API tải đều, tác vụ quá 15 phút, kết nối lâu, pool kết nối database lớn. Nêu được đánh đổi kiểm soát, công vận hành, mô hình tính tiền là điểm cộng.
:::

:::interview "Lambda viết bằng Java bị cold start chậm: nguyên nhân và cách giảm?"
Cold start gồm tạo môi trường, khởi động JVM, nạp và JIT class, chạy khởi tạo của bạn (SDK client, Spring context). Giảm bằng SnapStart (chụp trạng thái sau Init khi publish, khôi phục thay vì khởi tạo lại; chỉ áp dụng cho phiên bản đã publish; cẩn thận giá trị duy nhất và kết nối tạo trong Init), tăng bộ nhớ (thêm CPU), giảm phụ thuộc và không dựng Spring context cho hàm nhỏ, client HTTP nhẹ, provisioned concurrency khi cần bảo đảm độ trễ (tốn phí), hoặc native image.
:::

:::interview "Deploy lên ECS sau ALB mà không rớt request cấu hình thế nào?"
Health check trỏ readiness của Actuator; health check grace period đủ cho thời gian khởi động; `minimumHealthyPercent` 100, `maximumPercent` 200 để chạy task mới trước khi bỏ task cũ; deregistration delay vừa đủ cho request chậm nhất; Spring Boot `server.shutdown=graceful`; `stopTimeout` lớn hơn thời gian tắt gọn; keep-alive của ứng dụng dài hơn idle timeout của ALB; bật circuit breaker có rollback. Kiểm chứng bằng load test trong lúc deploy.
:::

## Key takeaways

- Chọn compute theo workload: API liên tục trên ECS Fargate, tác vụ sự kiện ngắn trên Lambda, việc dài trên ECS task.
- Deploy không rớt request cần readiness, grace period, deregistration delay, graceful shutdown và stopTimeout khớp nhau.
- Container Java: heap 70–75% bộ nhớ task, image gắn phiên bản, kiến trúc image khớp task.
- Lambda Java: SnapStart trên phiên bản đã publish, khởi tạo gọn, bộ nhớ quyết định CPU.
- Graviton và Fargate Spot giảm chi phí; Spot chỉ cho workload chịu được gián đoạn.
