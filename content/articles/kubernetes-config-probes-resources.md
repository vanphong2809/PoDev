---
id: art-kubernetes-config-probes-resources
slug: kubernetes-config-probes-resources
title: "Chạy ứng dụng đúng trên Kubernetes: ConfigMap, Secret, probe, requests và limits"
summary: "ConfigMap và Secret; liveness, readiness, startup probe cho Spring Boot; requests, limits, QoS class, CPU throttling, OOMKill và thứ tự đuổi Pod; LimitRange, ResourceQuota; Ingress và Gateway API."
topic: devops
subtopic: "Core"
level: intermediate
readTimeMin: 26
tags: [kubernetes, probes, resources, qos, configmap, secret, ingress]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-14, q-devops-15, q-devops-16]
relatedArticles: [kubernetes-fundamentals, docker-java-images, kubernetes-zero-downtime, kubernetes-autoscaling, kubernetes-production-incidents, spring-cloud-microservices]
---

Một Deployment chỉ có `image` và `replicas` là chạy được. Nó cũng là nguồn của phần lớn sự cố Kubernetes ở production: Pod nhận traffic khi Spring Boot chưa khởi động xong, liveness probe giết Pod đang bận xử lý, một service không đặt giới hạn bộ nhớ làm cả node bị đuổi Pod, một service khác đặt giới hạn CPU quá chặt nên độ trễ tăng gấp mười dù CPU "chỉ dùng 30%". Bốn nhóm cấu hình (cấu hình ứng dụng, probe, tài nguyên, đường vào từ bên ngoài) quyết định ứng dụng có chạy **đúng** hay chỉ chạy **được**. Bài này giải thích cơ chế bên dưới mỗi nhóm và cấu hình chuẩn ShopNow dùng cho mọi service Spring Boot.

## 1. Tổng quan: cấu hình chạy ứng dụng là gì và tại sao cần làm đúng

Mục này trả lời: những thông tin gì Kubernetes cần ngoài image, và mỗi nhóm ảnh hưởng tới hành vi của Pod thế nào.

### 1.1 Vấn đề cần giải quyết

Những sự cố đầu tiên của **ShopNow** trên Kubernetes:

- Mỗi lần deploy, khoảng 30 giây đầu có lỗi 503: Pod mới nhận request khi Spring Boot còn đang khởi động.
- Một buổi chiều database chậm, liveness probe của `order-service` gọi endpoint kiểm tra cả database, mọi Pod bị khởi động lại liên tục, service sập hẳn.
- `report-service` không đặt giới hạn bộ nhớ, một báo cáo lớn ăn 12 GB, node thiếu bộ nhớ, kubelet đuổi 9 Pod của các service khác.
- `search-api` đặt `limits.cpu: 500m`; p99 tăng từ 80 ms lên 900 ms lúc cao điểm dù dashboard CPU chỉ 40%.
- Mật khẩu database nằm trong ConfigMap, ai đọc được namespace là đọc được.

### 1.2 Bốn nhóm cấu hình

1. **Cấu hình và bí mật**: **ConfigMap** cho cấu hình không nhạy cảm, **Secret** cho mật khẩu, khoá; đưa vào container qua biến môi trường hoặc file.
2. **Probe**: kubelet hỏi định kỳ ba câu: ứng dụng **đã khởi động xong chưa** (startup), **có sẵn sàng nhận traffic không** (readiness), **còn sống không hay cần khởi động lại** (liveness).
3. **Tài nguyên**: **requests** (cần bao nhiêu, scheduler dùng để xếp chỗ) và **limits** (tối đa bao nhiêu, kernel cưỡng chế bằng cgroup).
4. **Đường vào**: **Ingress** hoặc **Gateway API** đưa traffic HTTP từ ngoài cluster tới Service.

Hình dung tuyển nhân viên cho một ca làm. Bản mô tả công việc và mã tủ đồ (ConfigMap, Secret); quy định "chỉ phân việc khi đã thay đồng phục xong" (readiness), "gọi cấp cứu khi bất tỉnh, không phải khi đang bận" (liveness), "cho người mới 15 phút làm quen trước khi kiểm tra" (startup); chỗ ngồi đặt trước và mức điện tối đa được dùng (requests, limits).

### 1.3 Dùng để làm gì

- Cùng image chạy ở mọi môi trường với cấu hình khác nhau.
- Deploy và co giãn không làm rơi request.
- Tự phục hồi Pod treo thật sự, không giết Pod chỉ đang chậm.
- Xếp Pod hợp lý trên node, bảo vệ node khỏi service ăn quá tài nguyên.
- Đưa API ra ngoài với TLS, định tuyến theo đường dẫn và tên miền.

### 1.4 Khi nào cấu hình mặc định là đủ

Không bao giờ hoàn toàn đủ cho production: không probe thì Pod nhận traffic ngay khi container chạy; không requests thì scheduler xếp Pod như thể chúng không cần gì. Mức tối thiểu cho mọi service: readiness probe, requests CPU và bộ nhớ, limit bộ nhớ, bí mật trong Secret.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kubernetes nền tảng](kubernetes-fundamentals), [Spring Boot trên production](spring-boot-production).

- **Mục 2**: thuật ngữ.
- **Mục 3**: ConfigMap và Secret; ba loại probe và tham số; requests và scheduler; limits, CPU throttling và OOMKill; QoS class và đuổi Pod; LimitRange và ResourceQuota; Ingress và Gateway API.
- **Mục 4**: cấu hình chuẩn cho Spring Boot, health group của actuator, định cỡ requests và limits, cấu hình theo môi trường, cập nhật cấu hình không deploy, Ingress với TLS, kiểm chứng.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định / ví dụ |
|---|---|---|
| **ConfigMap** | Cấu hình dạng khoá–giá trị hoặc file | `SPRING_PROFILES_ACTIVE=prod` |
| **Secret** | Như ConfigMap nhưng cho dữ liệu nhạy cảm (base64, không phải mã hoá) | Mật khẩu database |
| **Liveness probe** | Lỗi liên tiếp thì khởi động lại container | `/actuator/health/liveness` |
| **Readiness probe** | Lỗi thì gỡ Pod khỏi Service, không khởi động lại | `/actuator/health/readiness` |
| **Startup probe** | Tạm hoãn hai probe kia tới khi khởi động xong | Cho ứng dụng khởi động chậm |
| **`periodSeconds` / `timeoutSeconds` / `failureThreshold`** | Tần suất / thời gian chờ / số lần lỗi liên tiếp | 10 / 1 / 3 |
| **Requests** | Lượng tài nguyên đảm bảo, dùng để xếp lịch | `cpu: 500m`, `memory: 1Gi` |
| **Limits** | Giới hạn trên, kernel cưỡng chế | `memory: 1Gi` |
| **QoS class** | Guaranteed, Burstable, BestEffort | Quyết định thứ tự bị đuổi |
| **CPU throttling** | Bị dừng chờ vì hết quota CPU trong chu kỳ | Chu kỳ 100 ms |
| **OOMKilled** | Container vượt limit bộ nhớ, bị kernel giết | Exit code 137 |
| **Ingress / Gateway API** | Định tuyến HTTP từ ngoài vào Service | `api.shopnow.vn/orders` |

**Mô hình tư duy:** **requests là lời hứa với scheduler, limits là bức tường của kernel**. Scheduler chỉ nhìn requests để xếp Pod, không nhìn mức dùng thật; kernel chỉ nhìn limits để chặn, không quan tâm requests. Và **readiness điều khiển traffic, liveness điều khiển việc giết**: nhầm hai thứ này là nguyên nhân của phần lớn sự cố probe.

## 3. Cơ chế hoạt động

Mục này đi qua từng nhóm cấu hình: nó được ai đọc, áp dụng ở đâu, và khi giá trị sai thì chuyện gì xảy ra.

### 3.1 ConfigMap và Secret

Hai cách đưa vào container:

1. **Biến môi trường** (`env`, `envFrom`): đọc **một lần** lúc container khởi động. Đổi ConfigMap không ảnh hưởng container đang chạy; phải khởi động lại Pod.
2. **File qua volume**: mỗi khoá thành một file trong thư mục gắn vào. Kubelet đồng bộ thay đổi vào file **sau một khoảng trễ** (thường dưới một phút); ứng dụng phải tự đọc lại file mới có tác dụng. Không cập nhật nếu gắn bằng `subPath`.

Secret:

- Dữ liệu được **mã hoá base64** để chứa nhị phân, **không phải mã hoá bảo mật**. Ai có quyền `get secrets` trong namespace là đọc được.
- Mặc định lưu trong etcd dạng rõ trừ khi cluster bật **mã hoá at-rest** (đa số dịch vụ Kubernetes quản lý có hỗ trợ, thường bằng KMS).
- Gắn qua volume thì nằm trên `tmpfs` (bộ nhớ) của node, không ghi ra đĩa.
- Quản lý bí mật đúng cách (External Secrets, Vault) ở bài [Bảo mật Kubernetes](kubernetes-security).

Đánh dấu `immutable: true` cho ConfigMap/Secret không đổi: kubelet không phải theo dõi thay đổi (giảm tải API server ở cluster lớn), và không ai sửa nhầm được; muốn đổi thì tạo bản mới tên khác.

### 3.2 Ba loại probe

Kubelet chạy probe trên node (HTTP GET, TCP, lệnh exec, hoặc gRPC):

| Probe | Câu hỏi | Lỗi thì | Nên kiểm tra |
|---|---|---|---|
| **Startup** | Khởi động xong chưa? | Hết `failureThreshold × periodSeconds` thì khởi động lại | Ứng dụng đã khởi động |
| **Readiness** | Nhận traffic được chưa? | Gỡ khỏi EndpointSlice (không giết) | Ứng dụng và những gì nó **bắt buộc** cần để phục vụ |
| **Liveness** | Còn sống hay đã treo không cứu được? | Khởi động lại container | **Chỉ** trạng thái nội tại của process |

Trình tự:

1. Container khởi động. Nếu có startup probe, liveness và readiness **chưa chạy**.
2. Startup probe đạt một lần: chuyển sang chạy liveness và readiness định kỳ.
3. Readiness đạt: Pod `Ready`, được thêm vào Service.
4. Readiness lỗi `failureThreshold` lần liên tiếp: Pod bị gỡ khỏi Service, vẫn chạy; đạt lại thì được thêm lại.
5. Liveness lỗi `failureThreshold` lần liên tiếp: kubelet khởi động lại container (đếm vào `restartCount`, có thể dẫn tới CrashLoopBackOff).

Nguyên tắc vàng: **liveness không phụ thuộc gì bên ngoài**. Liveness kiểm tra database: database chậm thì mọi Pod bị khởi động lại cùng lúc, khởi động lại không sửa được database, và tải khởi động lại đổ thêm lên database (sự cố ở mục 1.1). Phụ thuộc bên ngoài nếu có thì thuộc về readiness, và chỉ khi không có nó thì ứng dụng thật sự không phục vụ được gì.

```flow
title: Pod khởi động: startup probe, readiness bật, nhận traffic; readiness tắt khi phụ thuộc lỗi
actors: kubelet, order-service Pod, EndpointSlice, Database
kubelet -> order-service Pod: container chạy; startup probe mỗi 5 giây | Liveness và readiness chưa chạy trong lúc này.
order-service Pod -> order-service Pod: Spring Boot khởi động 25 giây
kubelet -> order-service Pod: startup đạt: bắt đầu liveness và readiness
kubelet -> order-service Pod: readiness /actuator/health/readiness: 200
kubelet -> EndpointSlice: Pod Ready: thêm IP vào Service | Từ đây mới nhận request.
order-service Pod -> Database: pool connection không lấy được kết nối trong 3 lần kiểm tra
kubelet -> order-service Pod: readiness 503 ba lần liên tiếp
kubelet -> EndpointSlice: gỡ Pod khỏi Service | Không khởi động lại: liveness vẫn 200 vì process vẫn khoẻ.
Database --> order-service Pod: database hồi phục
kubelet -> EndpointSlice: readiness đạt lại: thêm Pod trở lại
note kubelet: nếu mọi Pod cùng gỡ khỏi Service vì cùng một phụ thuộc, service trả 503 toàn bộ: cân nhắc phụ thuộc nào thật sự thuộc readiness
```

Tham số mặc định (`periodSeconds: 10`, `timeoutSeconds: 1`, `failureThreshold: 3`) có nghĩa: lỗi được kết luận sau khoảng 30 giây, và một lần GC dừng hơn 1 giây đã làm probe thất bại một lần. Với JVM, `timeoutSeconds` 1 giây thường quá chặt.

### 3.3 Requests và scheduler

1. Scheduler tính, cho mỗi node: **allocatable** (tài nguyên của node trừ phần dành cho hệ thống và kubelet) trừ **tổng requests** của các Pod đã có.
2. Pod mới chỉ được xếp lên node còn đủ requests của nó.
3. Mức dùng **thực tế** không được xét. Node có tổng requests bằng allocatable là "đầy", dù CPU thật chỉ 20%.
4. Pod không đặt requests được coi như cần 0: scheduler có thể dồn rất nhiều Pod lên một node, rồi chúng tranh nhau tài nguyên thật.

Ngoài xếp lịch, **requests CPU** còn quyết định **tỉ lệ chia CPU khi tranh chấp**: khi node bận, mỗi container nhận CPU tỉ lệ với requests của nó (trọng số cgroup). Requests quá thấp so với nhu cầu thật làm service bị đói CPU khi node đông.

### 3.4 Limits: CPU throttling và OOMKill

**CPU limit** được chuyển thành quota CFS: `limits.cpu: 500m` nghĩa là 50 ms CPU mỗi chu kỳ 100 ms, **tính trên tổng mọi luồng**.

- JVM có 20 luồng chạy song song (GC, JIT, request): 50 ms quota có thể bị tiêu hết trong 2,5 ms thời gian thực; mọi luồng bị dừng 97,5 ms còn lại của chu kỳ.
- Request đang xử lý bị dừng chờ: độ trễ tăng vọt, trong khi CPU **trung bình** theo phút vẫn thấp (sự cố `search-api` ở mục 1.1).
- Metric để thấy: `container_cpu_cfs_throttled_periods_total / container_cpu_cfs_periods_total` (tỉ lệ chu kỳ bị throttle).

Vì vậy nhiều đội (ShopNow sau sự cố) **không đặt CPU limit** cho service nhạy độ trễ, chỉ đặt requests đúng; CPU thừa trên node được chia theo requests khi tranh chấp. Đánh đổi: một service hỏng vòng lặp có thể ăn CPU dư của node (nhưng không lấy được phần requests của Pod khác).

**Memory limit** là giới hạn cứng: vượt thì kernel OOM kill process trong container; kubelet khởi động lại container, `lastState.terminated.reason: OOMKilled`, exit code 137. Với Java, giới hạn này áp lên cả heap và phần ngoài heap (bài [Image Java và JVM](docker-java-images)).

```flow
title: Container vượt limit bộ nhớ: kernel OOM kill, kubelet khởi động lại, CrashLoopBackOff
actors: report-service container, Kernel cgroup, kubelet, Pod status
report-service container -> report-service container: tạo báo cáo lớn, RSS tăng tới 2 GiB
report-service container -> Kernel cgroup: cấp phát thêm vượt memory.max (2 GiB)
Kernel cgroup -> report-service container: OOM kill process (SIGKILL) | Không có OutOfMemoryError, không log cuối.
kubelet -> Pod status: lastState terminated: OOMKilled, exit 137, restartCount 1
kubelet -> report-service container: khởi động lại ngay
report-service container -> Kernel cgroup: báo cáo lại được gọi lại, lại vượt giới hạn
kubelet -> Pod status: restartCount 2, 3...: CrashLoopBackOff, chờ 10s, 20s, 40s... tối đa 5 phút
note Pod status: không đặt limit: không bị giết riêng lẻ nhưng có thể làm node thiếu bộ nhớ và kubelet đuổi Pod của service khác
```

### 3.5 QoS class và thứ tự bị đuổi

Kubernetes gán mỗi Pod một QoS class theo requests và limits:

| QoS class | Điều kiện | Khi node thiếu bộ nhớ |
|---|---|---|
| **Guaranteed** | Mọi container có requests = limits cho cả CPU và bộ nhớ | Bị đuổi sau cùng |
| **Burstable** | Có requests hoặc limits nhưng không thoả Guaranteed | Đuổi theo mức vượt requests |
| **BestEffort** | Không có requests và limits nào | Bị đuổi đầu tiên |

Khi node thiếu bộ nhớ hoặc đĩa (node pressure), kubelet **đuổi** (evict) Pod: ưu tiên Pod dùng vượt requests nhiều nhất, BestEffort trước. Pod bị đuổi được ReplicaSet tạo lại ở node khác. Ngoài ra, khi cả node hết bộ nhớ trước khi kubelet kịp đuổi, OOM killer của kernel chọn process theo điểm số có xét QoS.

Hệ quả thực tế: service quan trọng nên có **requests bộ nhớ = limits bộ nhớ** (không bao giờ dùng vượt phần đã hứa, không bị đuổi vì "vượt requests"); service phụ có thể Burstable.

### 3.6 LimitRange và ResourceQuota

- **LimitRange** (theo namespace): giá trị requests và limits **mặc định** cho container không khai báo, và giá trị tối thiểu, tối đa. Chặn Pod BestEffort lọt vào production.
- **ResourceQuota** (theo namespace): tổng requests, limits, số Pod, số Service... của cả namespace. Chia cluster công bằng giữa các đội; vượt quota thì Pod mới bị từ chối tạo (lỗi xuất hiện ở ReplicaSet, không ở Deployment: dễ bị bỏ qua).

### 3.7 Ingress và Gateway API

Service `ClusterIP` chỉ truy cập được trong cluster. Đưa HTTP từ ngoài vào:

1. **Ingress**: đối tượng khai báo luật (tên miền, đường dẫn → Service), cần một **Ingress controller** (NGINX, Traefik, load balancer của cloud) thực thi. Phổ biến, đơn giản, nhưng nhiều tính năng nằm trong annotation riêng của từng controller.
2. **Gateway API** (GA từ cuối năm 2023): thế hệ sau của Ingress, tách vai trò: `GatewayClass` (loại hạ tầng), `Gateway` (điểm vào, do đội nền tảng quản lý), `HTTPRoute` (luật định tuyến, do đội ứng dụng quản lý); hỗ trợ chuẩn hoá việc chia traffic theo trọng số (dùng cho canary), header, nhiều giao thức.

TLS kết thúc ở controller/gateway, chứng chỉ thường do **cert-manager** cấp và gia hạn tự động.

## 4. Sử dụng trong thực tế

### 4.1 Cấu hình chuẩn cho một service Spring Boot

```yaml
apiVersion: apps/v1
kind: Deployment
metadata: { name: order-service, namespace: shopnow }
spec:
  replicas: 4
  selector: { matchLabels: { app.kubernetes.io/name: order-service } }
  template:
    metadata: { labels: { app.kubernetes.io/name: order-service } }
    spec:
      containers:
        - name: order-service
          image: registry.shopnow.internal/order-service:sha-3f2a1c4
          ports: [ { name: http, containerPort: 8080 } ]
          envFrom:
            - configMapRef: { name: order-service-config }
          env:
            - name: SPRING_DATASOURCE_PASSWORD
              valueFrom: { secretKeyRef: { name: order-db, key: password } }
            - name: JAVA_TOOL_OPTIONS
              value: "-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
          startupProbe:
            httpGet: { path: /actuator/health/liveness, port: http }
            periodSeconds: 5
            failureThreshold: 36          # tối đa 3 phút để khởi động
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: http }
            periodSeconds: 5
            timeoutSeconds: 3
            failureThreshold: 3
          livenessProbe:
            httpGet: { path: /actuator/health/liveness, port: http }
            periodSeconds: 10
            timeoutSeconds: 3
            failureThreshold: 6           # 60 giây không trả lời mới khởi động lại
          resources:
            requests: { cpu: "1", memory: 1536Mi }
            limits:   { memory: 1536Mi }  # không đặt CPU limit cho service nhạy độ trễ
```

Từng quyết định:

- **Startup probe** với ngân sách 3 phút: khởi động chậm (cache nguội, node bận) không bị liveness giết; khi đã chạy, liveness phản ứng trong 60 giây.
- **Readiness** nhạy hơn (5 giây × 3): gỡ Pod khỏi traffic nhanh khi có vấn đề.
- **Liveness** khoan dung (`failureThreshold: 6`, timeout 3 giây): một lần GC dài không làm Pod bị giết.
- Liveness và readiness dùng **hai endpoint khác nhau** của actuator.
- Requests bộ nhớ bằng limits; không CPU limit; requests CPU theo số đo (mục 4.3).
- Mật khẩu từ Secret; cấu hình khác từ ConfigMap.

### 4.2 Health group của Spring Boot Actuator

Spring Boot tự bật nhóm `liveness` và `readiness` khi phát hiện chạy trên Kubernetes (hoặc khi `management.endpoint.health.probes.enabled=true`):

```yaml
management:
  endpoint:
    health:
      probes:
        enabled: true
      group:
        liveness:
          include: livenessState                 # chỉ trạng thái nội tại
        readiness:
          include: readinessState, db, redis     # thêm phụ thuộc bắt buộc
  endpoints:
    web:
      exposure:
        include: health, info, prometheus
```

Điểm quyết định:

- `livenessState` do Spring quản lý: chuyển sang `BROKEN` khi ứng dụng gặp lỗi không cứu được (có thể tự đặt qua `AvailabilityChangeEvent`).
- `readinessState` chuyển sang `REFUSING_TRAFFIC` khi bắt đầu tắt (graceful shutdown), giúp Pod rời Service trước khi dừng (bài [Deploy không lỗi](kubernetes-zero-downtime)).
- Chỉ đưa `db`, `redis` vào readiness nếu **không có chúng thì không phục vụ được gì**. `order-service` cần database cho mọi request nên đưa vào; `search-api` có thể trả kết quả từ cache khi Redis lỗi thì **không** đưa Redis vào, để Redis lỗi không làm toàn bộ Pod rời Service.
- Endpoint health kiểm tra phụ thuộc phải nhanh (timeout ngắn của health indicator), nếu không probe hết thời gian chờ.

### 4.3 Định cỡ requests và limits

Quy trình ShopNow cho mỗi service:

1. Chạy ở staging với tải giống production (hoặc đọc số liệu production hiện có): đo **CPU p95** và **bộ nhớ đỉnh** (RSS, không phải heap) trong 7 ngày.

```text
# PromQL (rút gọn)
quantile_over_time(0.95, rate(container_cpu_usage_seconds_total{container="order-service"}[5m])[7d:5m])
max_over_time(container_memory_working_set_bytes{container="order-service"}[7d])
```

2. **requests.cpu** ≈ CPU p95 (làm tròn lên); **requests.memory = limits.memory** ≈ bộ nhớ đỉnh × 1,2–1,3.
3. Với JVM, kiểm tra heap tối đa (`MaxRAMPercentage` × limit) cộng phần ngoài heap đo bằng NMT vẫn dưới limit.
4. Theo dõi sau deploy: tỉ lệ throttling (nếu có CPU limit), bộ nhớ so với limit, số lần OOMKilled.
5. Xem lại hằng quý; VPA ở chế độ khuyến nghị (bài [Autoscaling](kubernetes-autoscaling)) đưa ra con số tham khảo tự động.

Kết quả ở `search-api`: bỏ CPU limit 500m, đặt requests 1,5 CPU theo p95: p99 từ 900 ms về 85 ms.

### 4.4 Cấu hình theo môi trường

```yaml
apiVersion: v1
kind: ConfigMap
metadata: { name: order-service-config, namespace: shopnow }
data:
  SPRING_PROFILES_ACTIVE: "prod"
  SPRING_DATASOURCE_URL: "jdbc:postgresql://orders-db.shopnow.internal:5432/orders"
  APP_PAYMENT_TIMEOUT: "5s"
  LOGGING_STRUCTURED_FORMAT_CONSOLE: "ecs"
```

Cùng một image, ConfigMap khác nhau cho staging và production (quản lý bằng Kustomize overlay hoặc Helm values, bài [Hạ tầng bằng code](infrastructure-as-code)). Quy ước của ShopNow:

- Giá trị khác nhau giữa môi trường: ConfigMap.
- Bí mật: Secret (do External Secrets đồng bộ từ secret manager).
- Giá trị giống nhau mọi môi trường: `application.yml` trong image.
- Không có profile Spring kiểu `application-prod.yml` chứa URL thật trong image.

### 4.5 Đổi cấu hình mà khởi động lại có kiểm soát

Vì biến môi trường chỉ đọc lúc khởi động, đổi ConfigMap cần khởi động lại Pod. Hai cách:

1. **Gắn hash cấu hình vào template**: Helm và Kustomize có thể sinh tên ConfigMap kèm hash nội dung (`order-service-config-7h2k9`) hoặc annotation `checksum/config` trong template Pod. Cấu hình đổi → template đổi → Deployment rollout cuốn chiếu tự động, có rollback.
2. **Khởi động lại cuốn chiếu bằng tay**: `kubectl rollout restart deploy/order-service` (tiện khi khẩn cấp; với GitOps, ưu tiên cách 1).

Không nên: sửa ConfigMap rồi chờ "nó tự áp dụng" (không xảy ra với biến môi trường), hoặc xoá hết Pod cùng lúc.

### 4.6 Ingress với TLS cho API công khai

```yaml
apiVersion: networking.k8s.io/v1
kind: Ingress
metadata:
  name: shopnow-api
  namespace: shopnow
  annotations:
    cert-manager.io/cluster-issuer: letsencrypt-prod
spec:
  ingressClassName: nginx
  tls:
    - hosts: [ api.shopnow.vn ]
      secretName: api-shopnow-vn-tls
  rules:
    - host: api.shopnow.vn
      http:
        paths:
          - path: /orders
            pathType: Prefix
            backend: { service: { name: order-service, port: { name: http } } }
          - path: /search
            pathType: Prefix
            backend: { service: { name: search-api, port: { name: http } } }
```

Bản tương đương bằng Gateway API, phần đội ứng dụng quản lý:

```yaml
apiVersion: gateway.networking.k8s.io/v1
kind: HTTPRoute
metadata: { name: orders, namespace: shopnow }
spec:
  parentRefs: [ { name: public-gateway, namespace: gateway-system } ]
  hostnames: [ api.shopnow.vn ]
  rules:
    - matches: [ { path: { type: PathPrefix, value: /orders } } ]
      backendRefs: [ { name: order-service, port: 8080 } ]
```

Điểm quyết định: cert-manager cấp và gia hạn chứng chỉ tự động; Gateway (điểm vào, TLS) do đội nền tảng sở hữu, HTTPRoute do đội ứng dụng sở hữu, tách quyền rõ ràng. Timeout và giới hạn kích thước body được cấu hình ở controller/gateway; mặc định của NGINX Ingress (ví dụ body 1 MB) hay làm upload ảnh lỗi 413.

### 4.7 Kiểm chứng sau khi cấu hình

```bash
kubectl -n shopnow get pod -l app.kubernetes.io/name=order-service \
  -o custom-columns=NAME:.metadata.name,QOS:.status.qosClass,READY:.status.containerStatuses[0].ready,RESTARTS:.status.containerStatuses[0].restartCount
kubectl -n shopnow describe pod order-service-7d9f-abcde | sed -n '/Liveness/,/Environment/p'
kubectl -n shopnow port-forward deploy/order-service 8080:8080 &
curl -s localhost:8080/actuator/health/liveness; curl -s localhost:8080/actuator/health/readiness
```

Thử nghiệm có chủ đích trên staging: chặn kết nối tới database (NetworkPolicy tạm) và khẳng định Pod chuyển sang `0/1 READY` nhưng **không** bị khởi động lại; gỡ chặn và khẳng định Pod tự quay lại Service. Đây là bài kiểm tra trực tiếp nhất cho thiết kế probe.

### 4.8 Đặt chính sách mặc định cho cả namespace

Template chuẩn chỉ bảo vệ những service dùng template. Để không Pod nào lọt qua, ShopNow đặt LimitRange và ResourceQuota cho mỗi namespace production:

```yaml
apiVersion: v1
kind: LimitRange
metadata: { name: defaults, namespace: shopnow }
spec:
  limits:
    - type: Container
      defaultRequest: { cpu: 250m, memory: 512Mi }   # khi container không khai báo requests
      default: { memory: 512Mi }                      # limit mặc định
      max: { memory: 8Gi }
---
apiVersion: v1
kind: ResourceQuota
metadata: { name: shopnow-quota, namespace: shopnow }
spec:
  hard:
    requests.cpu: "120"
    requests.memory: 240Gi
    limits.memory: 260Gi
    pods: "400"
```

Cách vận hành:

1. LimitRange đảm bảo container quên khai báo vẫn có requests và limit bộ nhớ, nên không còn Pod BestEffort trong production; giá trị mặc định cố ý nhỏ để đội nhận ra và khai báo đúng thay vì dựa vào nó.
2. ResourceQuota giới hạn tổng của namespace, theo dõi bằng `kubectl describe resourcequota -n shopnow`; cảnh báo khi đã dùng trên 85% để kịp xin thêm trước đợt khuyến mãi.
3. Khi quota hết, rollout mới bị kẹt với lỗi `exceeded quota` ở sự kiện của ReplicaSet; runbook ghi rõ chỗ cần xem vì `kubectl get deploy` chỉ cho thấy số Pod không tăng.
4. Kết hợp chính sách admission (Kyverno hoặc ValidatingAdmissionPolicy) từ chối Deployment thiếu readiness probe hoặc dùng tag `latest`, để quy ước không chỉ nằm trên giấy.

Với cấu hình này, lỗi kiểu `report-service` ở mục 1.1 bị chặn ngay từ lúc tạo Pod thay vì phát hiện khi node đã hết bộ nhớ.

## 5. Bẫy thường gặp và sự cố

### 5.1 Liveness phụ thuộc database

- **Triệu chứng:** database chậm 2 phút, mọi Pod `order-service` bị khởi động lại liên tục, service sập hoàn toàn; database bị dội thêm tải từ các lần khởi động.
- **Nguyên nhân gốc:** liveness gọi endpoint health tổng hợp có kiểm tra database.
- **Khắc phục ngay:** đổi liveness sang `/actuator/health/liveness`.
- **Phòng ngừa:** liveness chỉ kiểm tra trạng thái nội tại; review cấu hình probe trong template chuẩn.

### 5.2 Không có readiness hoặc startup: 503 khi deploy

- **Triệu chứng:** mỗi lần deploy có lỗi trong khoảng 20–30 giây.
- **Nguyên nhân gốc:** Pod được thêm vào Service ngay khi container chạy, trước khi Spring Boot sẵn sàng.
- **Khắc phục ngay:** thêm readiness probe.
- **Phòng ngừa:** template bắt buộc readiness; chính sách admission từ chối Deployment không có readiness ở namespace production.

### 5.3 CPU limit gây throttling

- **Triệu chứng:** p99 tăng mạnh lúc cao điểm, CPU trung bình thấp.
- **Nguyên nhân gốc:** quota CFS hết giữa chu kỳ do nhiều luồng JVM chạy song song.
- **Khắc phục ngay:** nâng hoặc bỏ CPU limit.
- **Phòng ngừa:** theo dõi tỉ lệ throttling; quy ước không CPU limit cho service nhạy độ trễ, requests theo đo đạc.

### 5.4 Không đặt limit bộ nhớ: Pod khác bị đuổi

- **Triệu chứng:** nhiều service khác nhau cùng bị restart trên một node; sự kiện `Evicted: The node was low on resource: memory`.
- **Nguyên nhân gốc:** một Pod BestEffort hoặc Burstable dùng quá nhiều bộ nhớ.
- **Khắc phục ngay:** đặt limit cho service gây ra; cordon node nếu cần.
- **Phòng ngừa:** LimitRange đặt mặc định; requests = limits bộ nhớ cho service quan trọng.

### 5.5 Đổi ConfigMap mà không có hiệu lực

- **Triệu chứng:** sửa timeout trong ConfigMap, vài giờ sau hành vi vẫn như cũ; một số Pod mới (do scale) có giá trị mới, Pod cũ thì không.
- **Nguyên nhân gốc:** biến môi trường chỉ đọc lúc khởi động.
- **Khắc phục ngay:** `kubectl rollout restart`.
- **Phòng ngừa:** hash cấu hình trong template để mọi thay đổi cấu hình kích hoạt rollout.

:::pitfall Đặt `initialDelaySeconds` lớn thay cho startup probe
`initialDelaySeconds: 120` cho liveness giúp Pod khởi động chậm không bị giết, nhưng làm mọi Pod chờ đủ 120 giây trước khi liveness có tác dụng, kể cả khi ứng dụng khởi động trong 15 giây; và nếu một lần khởi động mất 130 giây thì vẫn bị giết. Startup probe cho ngân sách khởi động tối đa mà không làm chậm phát hiện lỗi về sau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cấu hình tài nguyên | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| Requests = limits (CPU và bộ nhớ) | Guaranteed, dự đoán được | CPU throttling, lãng phí khi rỗi | Workload ổn định, cần cô lập chặt |
| Requests bộ nhớ = limits, không CPU limit | Không throttling, dùng CPU dư | Một Pod hỏng có thể ăn CPU dư | Service nhạy độ trễ (mặc định ShopNow) |
| Requests thấp, limits cao | Xếp được nhiều Pod | Tranh chấp, bị đuổi khi node căng | Môi trường dev, batch không quan trọng |
| Không đặt gì | Không | BestEffort, bị đuổi đầu tiên, phá node | Không bao giờ ở production |

| Cách đưa cấu hình | Cập nhật khi đang chạy | Dùng khi |
|---|---|---|
| Biến môi trường | Không (cần khởi động lại) | Phần lớn cấu hình Spring Boot |
| File qua volume | Có (trễ, ứng dụng phải đọc lại) | Cấu hình cần đổi nóng, chứng chỉ |
| Đọc từ dịch vụ cấu hình lúc chạy | Có | Feature flag, cấu hình động |

## 7. Góc phỏng vấn

:::interview "Liveness, readiness và startup probe khác nhau thế nào? Cấu hình cho Spring Boot ra sao?"
Startup hỏi đã khởi động xong chưa và hoãn hai probe kia tới khi đạt, cho ngân sách khởi động mà không làm chậm phát hiện lỗi sau đó. Readiness hỏi có nhận traffic được không; lỗi thì gỡ Pod khỏi EndpointSlice của Service, không giết. Liveness hỏi process có treo không cứu được không; lỗi thì khởi động lại container. Liveness không được phụ thuộc bên ngoài (database chậm sẽ làm mọi Pod restart dây chuyền); phụ thuộc bắt buộc thuộc về readiness. Spring Boot Actuator có nhóm `/actuator/health/liveness` (livenessState) và `/readiness` (readinessState, chuyển sang từ chối khi shutdown, có thể thêm db); đặt timeout vài giây vì GC, liveness khoan dung hơn readiness.
:::

:::interview "Requests và limits là gì? QoS class ảnh hưởng gì?"
Requests là lượng tài nguyên đảm bảo: scheduler chỉ xếp Pod lên node còn đủ tổng requests (không nhìn mức dùng thật), và requests CPU quyết định tỉ lệ chia CPU khi tranh chấp. Limits là giới hạn kernel cưỡng chế: vượt limit bộ nhớ thì OOM kill (exit 137, OOMKilled); vượt limit CPU thì bị throttle theo quota CFS mỗi chu kỳ 100 ms, làm độ trễ tăng dù CPU trung bình thấp. QoS: Guaranteed (requests = limits cho cả CPU và bộ nhớ ở mọi container) bị đuổi sau cùng, Burstable ở giữa, BestEffort (không đặt gì) bị đuổi đầu tiên khi node thiếu tài nguyên. Thực tế: requests theo số đo p95, requests bộ nhớ bằng limits, cân nhắc bỏ CPU limit cho service nhạy độ trễ.
:::

:::interview "ConfigMap và Secret dùng thế nào? Quản lý cấu hình theo môi trường ra sao?"
ConfigMap chứa cấu hình không nhạy cảm, Secret chứa bí mật; đưa vào container qua biến môi trường (đọc một lần khi khởi động) hoặc file qua volume (cập nhật sau một khoảng trễ, ứng dụng phải đọc lại). Secret chỉ là base64, cần mã hoá etcd at-rest, RBAC chặt, và tốt hơn là đồng bộ từ secret manager bằng External Secrets. Cùng image cho mọi môi trường, khác nhau ở ConfigMap/Secret do Kustomize overlay hoặc Helm values quản lý; gắn hash cấu hình vào template để thay đổi cấu hình kích hoạt rollout có kiểm soát; ConfigMap không đổi thì đánh dấu immutable.
:::

## Key takeaways

- Requests là lời hứa với scheduler, limits là bức tường của kernel; scheduler không nhìn mức dùng thật.
- Readiness điều khiển traffic, liveness điều khiển việc khởi động lại; liveness không bao giờ phụ thuộc bên ngoài.
- Startup probe cho ngân sách khởi động; timeout probe vài giây cho JVM.
- CPU limit gây throttling và tăng độ trễ; vượt limit bộ nhớ là OOMKilled; requests bộ nhớ = limits cho service quan trọng.
- Cấu hình ngoài image qua ConfigMap, bí mật qua Secret (không phải mã hoá), hash cấu hình để đổi cấu hình là rollout.
