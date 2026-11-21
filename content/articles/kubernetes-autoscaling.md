---
id: art-kubernetes-autoscaling
slug: kubernetes-autoscaling
title: "Tự co giãn trên Kubernetes: HPA, VPA, KEDA, Cluster Autoscaler và Karpenter"
summary: "Thuật toán và cửa sổ ổn định của HPA, metric tuỳ chỉnh, VPA, KEDA scale theo lag Kafka, Cluster Autoscaler và Karpenter thêm node; JVM warm-up làm scale chậm và dao động, giới hạn số partition, dung lượng dự phòng."
topic: devops
subtopic: "Nâng cao"
level: advanced
readTimeMin: 28
tags: [kubernetes, autoscaling, hpa, vpa, keda, karpenter, cluster-autoscaler]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-23, q-devops-24]
relatedArticles: [kubernetes-config-probes-resources, kubernetes-zero-downtime, kubernetes-production-incidents, platform-engineering]
---

Tự co giãn nghe như một công tắc: bật HPA, đặt CPU 70%, xong. Thực tế ở ShopNow: đợt flash sale đầu tiên, HPA thêm Pod sau 3 phút, Pod mới mất thêm 2 phút để JVM ấm lên, rồi nằm `Pending` 4 phút chờ node mới; khi mọi thứ sẵn sàng, đợt cao điểm đã qua và hàng nghìn request đã lỗi. Ngày thường thì ngược lại: số Pod dao động lên xuống mỗi vài phút vì CPU khởi động của chính các Pod mới. Co giãn tự động là một chuỗi gồm nhiều vòng điều khiển nối tiếp (metric, HPA, scheduler, autoscaler node, khởi động ứng dụng), mỗi vòng có độ trễ riêng. Bài này giải thích từng vòng, cách chúng tương tác, và cách thiết kế để hệ thống kịp phản ứng.

## 1. Tổng quan: tự co giãn là gì và tại sao khó làm đúng

Mục này trả lời: có những tầng co giãn nào, mỗi tầng phản ứng với tín hiệu gì, và vì sao tổng độ trễ quyết định kết quả.

### 1.1 Vấn đề cần giải quyết

Các tình huống của **ShopNow**:

- Traffic ngày thường dao động 3 lần giữa đêm và tối; chạy cố định theo đỉnh tốn gấp đôi chi phí.
- Flash sale 20h: traffic tăng 8 lần trong 2 phút.
- Consumer `inventory-service` có lag Kafka tăng vọt sau mỗi đợt nhập hàng lớn, nhưng CPU không cao (chờ database).
- Một số service được đặt requests theo cảm tính, có cái thừa 4 lần, có cái thiếu.
- Cluster có 40 node, ban đêm phần lớn rảnh nhưng không node nào được thu về.

### 1.2 Các tầng co giãn

1. **Co giãn ngang Pod** (HPA, KEDA): thêm bớt **số replica** theo metric.
2. **Co giãn dọc Pod** (VPA): đổi **requests và limits** của từng Pod theo mức dùng thực tế.
3. **Co giãn node** (Cluster Autoscaler, Karpenter): thêm node khi có Pod không xếp được, bớt node khi rảnh.

Hình dung một siêu thị: mở thêm quầy thu ngân khi hàng dài (HPA), đổi quầy nhỏ thành quầy lớn cho khách mua nhiều (VPA), thuê thêm mặt bằng khi không còn chỗ đặt quầy (autoscaler node). Mở quầy chỉ có ích khi có người thu ngân đã được đào tạo (Pod ấm) và có chỗ đặt quầy (node trống).

### 1.3 Mục tiêu

- **Kịp**: năng lực tăng trước khi người dùng thấy lỗi hoặc chậm.
- **Ổn định**: không dao động liên tục.
- **Hiệu quả**: không trả tiền cho tài nguyên không dùng.
- **Đúng tín hiệu**: co giãn theo thứ thật sự giới hạn năng lực (CPU, request, lag hàng đợi), không theo thứ dễ đo.

### 1.4 Khi nào không nên tự co giãn

- Tải ổn định, dự đoán được: số replica cố định đơn giản và dễ lý giải hơn.
- Thành phần có trạng thái (database, broker) không co giãn nhanh được.
- Khi điểm nghẽn ở phía sau (database đã quá tải): thêm Pod chỉ làm database tệ hơn. Co giãn không thay cho giới hạn tải và backpressure.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources), [Consumer group và rebalance Kafka](kafka-consumer-rebalancing).

- **Mục 2**: thuật ngữ.
- **Mục 3**: thuật toán HPA, tolerance và cửa sổ ổn định; nguồn metric; VPA; KEDA; Cluster Autoscaler; Karpenter; chuỗi độ trễ.
- **Mục 4**: HPA cho service web Spring Boot, JVM warm-up, KEDA cho consumer Kafka, VPA ở chế độ khuyến nghị, dung lượng dự phòng, scale theo lịch, kiểm chứng.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định / ví dụ |
|---|---|---|
| **HPA** | Horizontal Pod Autoscaler: điều chỉnh số replica | `minReplicas: 4, maxReplicas: 40` |
| **Utilization** | Mức dùng **so với requests** | CPU 70% của requests |
| **Tolerance** | Chênh lệch nhỏ hơn ngưỡng thì không đổi | 10% |
| **Stabilization window** | Lấy khuyến nghị an toàn nhất trong cửa sổ để tránh dao động | Scale down 300 giây, scale up 0 |
| **metrics-server** | Thu CPU, bộ nhớ từ kubelet cho HPA | Chu kỳ khoảng 15 giây |
| **Custom / external metrics** | Metric ứng dụng hoặc bên ngoài qua adapter | Request mỗi giây, lag Kafka |
| **VPA** | Vertical Pod Autoscaler: đề xuất hoặc đặt requests | Chế độ `Off`, `Initial`, `Recreate` |
| **KEDA** | Co giãn theo sự kiện, có thể về 0 | Scaler Kafka theo lag |
| **Cluster Autoscaler** | Thêm node từ node group khi Pod pending | Theo nhóm node định sẵn |
| **Karpenter** | Tạo node trực tiếp theo nhu cầu Pod, gom node | Chọn loại máy phù hợp |
| **Overprovisioning** | Pod giữ chỗ ưu tiên thấp để luôn có node trống | Pod `pause` |

**Mô hình tư duy:** **co giãn là các vòng điều khiển phản hồi nối tiếp, và tổng độ trễ của chúng phải nhỏ hơn thời gian tải tăng**. Độ trễ = thu metric + quyết định của HPA + xếp Pod (có thể chờ node mới) + kéo image + khởi động + warm-up. Muốn kịp với đợt tăng nhanh, hoặc rút ngắn từng khâu, hoặc giữ sẵn dung lượng dự phòng, hoặc co giãn trước theo lịch.

## 3. Cơ chế hoạt động

Mục này đi qua từng vòng điều khiển: chúng đọc gì, tính gì, và độ trễ của mỗi vòng.

### 3.1 Thuật toán HPA

Controller HPA chạy mỗi 15 giây (mặc định) cho mỗi HPA:

1. Lấy metric của mọi Pod (ví dụ CPU từ metrics-server), tính giá trị trung bình so với mục tiêu.
2. Tính số replica mong muốn:

```text
desired = ceil( current × currentMetric / targetMetric )
ví dụ: 6 Pod, CPU trung bình 105% của requests, mục tiêu 70%  →  ceil(6 × 105 / 70) = 9
```

3. Nếu tỉ lệ `currentMetric / targetMetric` nằm trong **tolerance** (0,9–1,1), không làm gì.
4. Có nhiều metric: tính cho từng metric và lấy **số lớn nhất**.
5. Áp **behavior**: cửa sổ ổn định (scale down mặc định lấy giá trị **lớn nhất** trong 300 giây gần nhất, nghĩa là chỉ giảm khi suốt 5 phút đều đề xuất thấp hơn), và chính sách tốc độ (tối đa thêm bao nhiêu Pod hoặc bao nhiêu phần trăm mỗi khoảng thời gian).
6. Kẹp trong `[minReplicas, maxReplicas]`, cập nhật `replicas` của Deployment.

Xử lý Pod đặc biệt:

- Pod **chưa Ready** hoặc **thiếu metric**: khi tính scale up, HPA coi chúng như dùng 0% (thận trọng, tránh scale quá đà); khi tính scale down, coi Pod thiếu metric như dùng 100%.
- **CPU lúc khởi động**: HPA bỏ qua mẫu CPU của Pod trong giai đoạn khởi tạo (cờ `cpu-initialization-period`, mặc định 5 phút) nếu Pod chưa Ready hoặc mẫu được lấy trước khi Pod Ready. Đây là thứ giúp, nhưng không giải quyết hết, vấn đề CPU khởi động của JVM.

```flow
title: Vòng HPA: đọc metric, tính số replica, chờ ổn định, scale
actors: metrics-server, HPA controller, Deployment, Scheduler
metrics-server -> metrics-server: thu CPU từ kubelet mỗi node (khoảng 15 giây)
HPA controller -> metrics-server: lấy CPU 6 Pod: trung bình 105% của requests
HPA controller -> HPA controller: desired = ceil(6 × 105 / 70) = 9; ngoài tolerance 10%
HPA controller -> HPA controller: behavior scale up: tối đa +100% mỗi 60 giây: cho phép 9
HPA controller -> Deployment: replicas 6 → 9
Deployment -> Scheduler: 3 Pod mới cần xếp | Nếu không còn chỗ: Pending, chờ autoscaler node.
HPA controller -> metrics-server: 30 phút sau: CPU 40%, đề xuất 6
HPA controller -> HPA controller: cửa sổ scale down 300 giây: chỉ giảm khi suốt 5 phút đều đề xuất thấp
HPA controller -> Deployment: replicas 9 → 6 (theo chính sách giảm từ từ)
note HPA controller: CPU là phần trăm so với requests: requests sai thì mọi con số HPA đều sai
```

### 3.2 Nguồn metric

| Loại | Nguồn | Ví dụ |
|---|---|---|
| **Resource** | metrics-server (CPU, bộ nhớ) | CPU 70% của requests |
| **Pods / Object (custom)** | Prometheus Adapter, các adapter khác | Request mỗi giây mỗi Pod |
| **External** | Adapter, KEDA | Lag Kafka, độ dài hàng đợi SQS |

Chọn metric theo **thứ giới hạn năng lực** của service:

- Service CPU-bound (tính toán, serialize JSON nhiều): CPU hợp lý.
- Service I/O-bound (phần lớn thời gian chờ database, gọi service khác): CPU thấp ngay cả khi đã quá tải (pool kết nối hết), cần metric như request mỗi giây mỗi Pod, số request đang xử lý, hoặc độ trễ.
- Consumer: lag hoặc độ dài hàng đợi.
- **Bộ nhớ** hiếm khi là metric co giãn tốt cho JVM: heap tăng tới mức tối đa rồi giữ nguyên (GC không trả lại hệ điều hành ngay), nên bộ nhớ không giảm khi tải giảm và HPA không bao giờ scale down.

### 3.3 VPA

Ba thành phần: **recommender** (đọc lịch sử dùng, tính đề xuất requests), **updater** (đuổi Pod có requests lệch nhiều so với đề xuất), **admission controller** (sửa requests khi Pod được tạo).

Chế độ:

- `Off`: chỉ đưa đề xuất, không thay đổi gì (phổ biến nhất, dùng làm dữ liệu định cỡ).
- `Initial`: chỉ áp khi Pod được tạo mới.
- `Recreate` / `Auto`: đuổi Pod để áp requests mới (gây khởi động lại).

Hạn chế: VPA và HPA **cùng dựa trên CPU** sẽ đánh nhau (VPA tăng requests làm phần trăm CPU giảm, HPA giảm Pod, CPU mỗi Pod tăng, VPA lại tăng...). Kết hợp được khi HPA dùng metric khác (request mỗi giây) và VPA lo requests. Kubernetes các phiên bản gần đây hỗ trợ đổi tài nguyên của Pod **tại chỗ** không cần tạo lại, giúp VPA bớt gây gián đoạn; JVM vẫn không tự đổi heap tối đa khi limit thay đổi lúc chạy.

### 3.4 KEDA

KEDA mở rộng HPA cho nguồn sự kiện:

1. Khai báo `ScaledObject`: trỏ tới Deployment, chọn **scaler** (Kafka, RabbitMQ, SQS, Prometheus, cron...), ngưỡng.
2. KEDA tạo và quản lý một HPA bên dưới, cung cấp metric dạng external.
3. Khi không có sự kiện, KEDA có thể co về **0 replica** (HPA không làm được), và đưa lên 1 khi có sự kiện đầu tiên.

Với Kafka, metric là **tổng lag** của consumer group trên topic, chia cho `lagThreshold` để ra số replica mong muốn. Giới hạn quan trọng: số consumer hữu ích **không vượt số partition**; consumer thứ 13 của topic 12 partition ngồi không. Scaler Kafka mặc định giới hạn số replica theo số partition có lag.

### 3.5 Cluster Autoscaler

1. Theo dõi Pod **Pending vì không xếp được** (thiếu CPU, bộ nhớ, hoặc không thoả ràng buộc).
2. Mô phỏng: nếu thêm một node từ node group X (cấu hình định sẵn: loại máy, nhãn, taint) thì Pod có xếp được không.
3. Tăng kích thước node group (gọi API của cloud). Node mới khởi động, tham gia cluster, scheduler xếp Pod lên: thường **2–5 phút**.
4. Thu nhỏ: node có tổng requests dưới ngưỡng (mặc định 50%) trong một khoảng (mặc định 10 phút), và mọi Pod trên đó di chuyển được (tôn trọng PDB, không có Pod cục bộ không thể di dời), thì drain và xoá node.

### 3.6 Karpenter

Karpenter bỏ khái niệm node group cố định:

- Đọc yêu cầu của các Pod pending (requests, nhãn chọn node, zone, kiến trúc CPU, spot hay on-demand) và **chọn loại máy phù hợp nhất** từ danh sách cho phép, gọi thẳng API cloud.
- **Consolidation**: định kỳ tìm cách gom Pod sang ít node hơn hoặc node rẻ hơn, xoá node thừa (tôn trọng PDB, có thể giới hạn bằng disruption budget của node).
- Xử lý thông báo thu hồi spot: cordon và drain node trước khi bị lấy lại.

Thường nhanh hơn và tiết kiệm hơn Cluster Autoscaler, đổi lại consolidation liên tục làm Pod bị di chuyển nhiều hơn: ứng dụng phải dừng sạch (bài [Deploy không lỗi](kubernetes-zero-downtime)) và có PDB đúng.

Một khác biệt nữa đáng nhớ: Cluster Autoscaler chỉ biết các node group đã khai báo, nên Pod cần GPU hay máy nhiều bộ nhớ mà không có node group tương ứng sẽ Pending mãi; Karpenter chọn từ danh sách loại máy được phép nên linh hoạt hơn, nhưng cần đặt trần tài nguyên để một lỗi cấu hình requests không tạo ra hàng chục máy lớn.

### 3.7 Chuỗi độ trễ khi tải tăng đột ngột

| Khâu | Thời gian điển hình |
|---|---|
| Metric phản ánh tải mới (thu thập, cửa sổ tính rate) | 15–60 giây |
| HPA quyết định (chu kỳ 15 giây, chính sách tốc độ) | 15–60 giây |
| Pod chờ node mới (nếu cluster đầy) | 60–300 giây |
| Kéo image (node mới, chưa có cache) | 10–60 giây |
| Khởi động Spring Boot tới Ready | 15–60 giây |
| JVM warm-up tới hiệu năng đầy đủ | 30–180 giây |

Tổng từ vài chục giây (đủ node, image có sẵn) tới gần 10 phút (phải thêm node, JVM nguội). Đợt flash sale tăng trong 2 phút không thể được phục vụ chỉ bằng phản ứng; phải chuẩn bị trước.

### 3.8 Các vòng điều khiển tương tác với nhau

Mỗi autoscaler tự nó đơn giản; sự cố thường đến từ chỗ chúng gặp nhau:

1. **HPA và autoscaler node**: HPA giảm Pod, node trở nên rảnh, autoscaler node thu node sau vài phút. Nếu cửa sổ scale down của HPA ngắn hơn chu kỳ tải, cluster liên tục thêm rồi bớt node, mỗi lần bớt node là một lần đuổi Pod. Giữ cửa sổ scale down của HPA đủ dài và để autoscaler node chờ thêm trước khi thu node.
2. **Autoscaler node và PDB**: node chỉ được thu khi mọi Pod trên đó đuổi được. PDB quá chặt hoặc Pod không có controller (Pod tạo tay) làm node "kẹt" không bao giờ được thu, chi phí tăng âm thầm.
3. **Priority và preemption**: khi node đầy, Pod có PriorityClass cao được xếp bằng cách đuổi Pod ưu tiên thấp hơn. Đây là cơ chế của overprovisioning (mục 4.5), nhưng cũng nghĩa là job batch ưu tiên thấp bị đuổi khi service web scale up; job phải chịu được việc này.
4. **VPA và HPA**: như mục 3.3, không cùng điều khiển một tín hiệu.
5. **Co giãn và giới hạn phía sau**: mọi autoscaler phía trước một tài nguyên hữu hạn (database, API đối tác có rate limit) phải có trần, nếu không chúng khuếch đại sự cố thay vì giảm nhẹ.

Cách tư duy: vẽ ra các vòng, ghi tín hiệu và độ trễ của từng vòng, kiểm tra không có hai vòng cùng điều khiển một biến và vòng nhanh không đuổi theo vòng chậm.

## 4. Sử dụng trong thực tế

### 4.1 HPA cho service web Spring Boot

```yaml
apiVersion: autoscaling/v2
kind: HorizontalPodAutoscaler
metadata: { name: order-service, namespace: shopnow }
spec:
  scaleTargetRef: { apiVersion: apps/v1, kind: Deployment, name: order-service }
  minReplicas: 6
  maxReplicas: 40
  metrics:
    - type: Resource
      resource: { name: cpu, target: { type: Utilization, averageUtilization: 65 } }
    - type: Pods
      pods:
        metric: { name: http_server_requests_per_second }
        target: { type: AverageValue, averageValue: "120" }   # đo bằng load test: 1 Pod chịu ~170 rps
  behavior:
    scaleUp:
      stabilizationWindowSeconds: 0
      policies:
        - { type: Percent, value: 100, periodSeconds: 60 }   # tối đa gấp đôi mỗi phút
        - { type: Pods, value: 6, periodSeconds: 60 }
      selectPolicy: Max
    scaleDown:
      stabilizationWindowSeconds: 600
      policies:
        - { type: Percent, value: 10, periodSeconds: 120 }   # giảm từ từ
```

Điểm quyết định:

- **Hai metric**: CPU và request mỗi giây mỗi Pod; HPA lấy số lớn hơn nên bắt được cả khi service chờ I/O (CPU thấp nhưng rps cao).
- Mục tiêu rps (120) đặt **dưới** năng lực đo được (170) để còn đệm trong lúc chờ Pod mới.
- Scale up nhanh, scale down chậm (cửa sổ 10 phút, giảm 10% mỗi 2 phút): tránh dao động và tránh giảm ngay trước đợt tăng tiếp theo.
- `minReplicas` đủ cho tải tối thiểu cộng mất một zone.
- Metric `http_server_requests_per_second` được Prometheus Adapter tính từ metric Micrometer `http_server_requests_seconds_count`.
- Không đặt `replicas` trong manifest Deployment khi có HPA; nếu không, mỗi lần GitOps đồng bộ sẽ ghi đè số replica của HPA về con số trong Git.

### 4.2 JVM warm-up: vì sao scale chậm và dao động

Vấn đề cụ thể với Pod Java mới:

1. Khởi động Spring Boot tốn nhiều CPU (nạp class, khởi tạo bean, JIT).
2. Khi đã Ready, JIT vẫn đang biên dịch code nóng: vài phút đầu Pod xử lý chậm hơn và tốn CPU hơn cho cùng lượng request.
3. HPA thấy CPU trung bình tăng (Pod mới tốn CPU) → thêm Pod → thêm Pod mới tốn CPU → thêm nữa. Sau khi ấm, CPU giảm mạnh → giảm Pod. Dao động.

Cách xử lý, theo thứ tự ShopNow áp dụng:

- **Scale theo rps** thay vì chỉ CPU (mục 4.1), vì rps không bị ảnh hưởng bởi chi phí khởi động.
- **Requests CPU đủ** và không CPU limit, để giai đoạn khởi động dùng được CPU dư của node (khởi động nhanh hơn nhiều).
- **Warm-up trước khi Ready**: một bean chạy khi khởi động gọi các đường xử lý chính vài trăm lần (với dữ liệu giả, không ghi), readiness chỉ chuyển sang nhận traffic sau đó.
- **Giảm thời gian khởi động**: Class Data Sharing (AppCDS), lazy init có chọn lọc; với yêu cầu khắt khe hơn, CRaC hoặc native image (đánh đổi phức tạp build).
- `scaleDown` chậm để không trả lại Pod đã ấm quá sớm.

### 4.3 KEDA cho consumer Kafka

```yaml
apiVersion: keda.sh/v1alpha1
kind: ScaledObject
metadata: { name: inventory-consumer, namespace: shopnow }
spec:
  scaleTargetRef: { name: inventory-consumer }
  minReplicaCount: 2
  maxReplicaCount: 12                 # bằng số partition của topic
  cooldownPeriod: 300
  triggers:
    - type: kafka
      metadata:
        bootstrapServers: kafka.shopnow.internal:9092
        consumerGroup: inventory-service
        topic: stock-events
        lagThreshold: "2000"          # mỗi Pod xử lý ~2000 message trong 1 phút
        offsetResetPolicy: latest
```

```flow
title: Lag Kafka tăng: KEDA thêm Pod, Pod pending, autoscaler thêm node
actors: KEDA, HPA, Scheduler, Karpenter
KEDA -> KEDA: lag stock-events = 18000, lagThreshold 2000: cần 9 Pod
KEDA -> HPA: metric external cập nhật; HPA tăng replicas 2 → 9
HPA -> Scheduler: 7 Pod mới cần xếp
Scheduler -> Scheduler: còn chỗ cho 3 Pod; 4 Pod Pending (thiếu CPU)
Karpenter -> Scheduler: thấy 4 Pod Pending: chọn loại máy vừa đủ, tạo 1 node
Karpenter -> Karpenter: node sẵn sàng sau khoảng 90 giây | Image đã có trong registry gần, kéo nhanh.
Scheduler -> Scheduler: xếp 4 Pod lên node mới; consumer tham gia group, rebalance cooperative
KEDA -> KEDA: lag giảm về dưới 2000 sau 6 phút; chờ cooldown 300 giây rồi giảm Pod
Karpenter -> Karpenter: consolidation: node mới rảnh, drain và xoá
note KEDA: maxReplicaCount bằng số partition: Pod thứ 13 sẽ không nhận partition nào
```

Điểm quyết định:

- `maxReplicaCount` bằng số partition; muốn co giãn xa hơn phải tăng partition trước (cân nhắc thứ tự theo khoá).
- Mỗi lần thêm bớt Pod là một lần rebalance: cooperative sticky assignor và cooldown đủ dài để không rebalance liên tục.
- Nếu điểm nghẽn là database phía sau, thêm consumer làm database chậm hơn; đặt `maxReplicaCount` theo khả năng chịu tải của database, không chỉ theo partition.
- Thêm tín hiệu thời gian (lag tính bằng giây, không chỉ số message) khi các message có chi phí xử lý rất khác nhau.

### 4.4 VPA ở chế độ khuyến nghị

```yaml
apiVersion: autoscaling.k8s.io/v1
kind: VerticalPodAutoscaler
metadata: { name: order-service, namespace: shopnow }
spec:
  targetRef: { apiVersion: apps/v1, kind: Deployment, name: order-service }
  updatePolicy: { updateMode: "Off" }   # chỉ khuyến nghị, không đuổi Pod
```

```bash
kubectl -n shopnow get vpa order-service -o jsonpath='{.status.recommendation.containerRecommendations[0]}'
# {"containerName":"order-service","lowerBound":{"cpu":"600m","memory":"1.1Gi"},
#  "target":{"cpu":"850m","memory":"1.3Gi"},"upperBound":{"cpu":"2","memory":"1.9Gi"}}
```

ShopNow chạy VPA `Off` cho mọi Deployment; một báo cáo hằng tuần so sánh requests đang đặt với `target` của VPA và đánh dấu service lệch quá 50%. Đội sở hữu điều chỉnh qua PR (requests nằm trong Git, không để VPA tự sửa production). Với JVM, đề xuất bộ nhớ phải được đối chiếu với cấu hình heap: tăng limit mà không đổi `MaxRAMPercentage` thì heap vẫn tăng theo, cần kiểm tra lại.

### 4.5 Dung lượng dự phòng và chuẩn bị cho đợt cao điểm

Phản ứng không đủ nhanh cho flash sale; ShopNow kết hợp ba cách:

1. **Overprovisioning**: một Deployment Pod `pause` với PriorityClass âm, requests tương đương 3 Pod ứng dụng. Chúng chiếm chỗ trên node; khi Pod thật cần chỗ, scheduler **chiếm quyền** (preempt) Pod giữ chỗ ngay lập tức, Pod giữ chỗ trở thành Pending và kích hoạt thêm node ở hậu trường. Kết quả: Pod thật không bao giờ chờ node mới cho đợt tăng đầu tiên.

```yaml
apiVersion: scheduling.k8s.io/v1
kind: PriorityClass
metadata: { name: overprovisioning }
value: -10
globalDefault: false
description: "Pod giữ chỗ, bị chiếm quyền đầu tiên"
```

2. **Scale theo lịch**: KEDA trigger `cron` hoặc một job nâng `minReplicas` lên 30 lúc 19h30 trước flash sale 20h, hạ về 6 lúc 23h.
3. **Load test trước sự kiện** với hình dạng tải thật (tăng 8 lần trong 2 phút), đo thời gian tới khi đủ năng lực và tỉ lệ lỗi.

### 4.6 Cấu hình node cho co giãn

Karpenter `NodePool` của ShopNow (rút gọn):

```yaml
apiVersion: karpenter.sh/v1
kind: NodePool
metadata: { name: general }
spec:
  template:
    spec:
      requirements:
        - { key: karpenter.sh/capacity-type, operator: In, values: [ on-demand, spot ] }
        - { key: kubernetes.io/arch, operator: In, values: [ amd64, arm64 ] }
  disruption:
    consolidationPolicy: WhenEmptyOrUnderutilized
    consolidateAfter: 5m
    budgets:
      - nodes: "10%"            # không di chuyển quá 10% node cùng lúc
  limits: { cpu: "400" }        # trần chi phí
```

Điểm quyết định:

- Cho phép nhiều loại máy, cả spot và on-demand; workload quan trọng dùng nhãn chọn on-demand.
- `limits` là trần chi phí và chặn vòng lặp co giãn mất kiểm soát.
- Disruption budget của node giới hạn mức xáo trộn khi consolidation.
- Image đa kiến trúc (amd64, arm64) để tận dụng máy ARM rẻ hơn; build bằng buildx trong CI.

### 4.7 Kiểm chứng co giãn

Bài kiểm tra trên staging (hoặc production giờ thấp điểm với tải tổng hợp nhỏ):

1. Tải tăng từ 1 lên 8 lần trong 2 phút, giữ 15 phút, giảm về 1 trong 5 phút.
2. Ghi lại theo thời gian: số replica mong muốn và thực tế, số Pod Pending, số node, p99, tỉ lệ lỗi.
3. Tiêu chí: tỉ lệ lỗi dưới 0,1%; p99 không vượt 2 lần bình thường quá 2 phút; không dao động số replica sau khi tải ổn định; node thừa được thu về trong 20 phút sau khi tải giảm.

Kết quả lần đầu ở ShopNow: p99 vượt ngưỡng 7 phút vì Pod chờ node và JVM nguội; sau overprovisioning, scale theo rps và warm-up: 90 giây.

### 4.8 Scale về 0 và co giãn cho môi trường không phải production

KEDA cho phép `minReplicaCount: 0`. ShopNow dùng cho:

- **Worker xử lý theo đợt** (xuất báo cáo, đồng bộ đối tác): không có message thì không có Pod; message đầu tiên đến thì KEDA đưa lên 1 trong vòng chu kỳ kiểm tra (mặc định 30 giây), cộng thời gian khởi động.
- **Môi trường preview** cho mỗi PR: các service về 0 sau giờ làm việc bằng trigger `cron`, tiết kiệm phần lớn chi phí staging.

Không dùng cho service web phục vụ người dùng: request đầu tiên phải chờ cả chuỗi khởi động (hàng chục giây với JVM), và HPA thuần không đưa từ 0 lên được vì không có Pod nào để đo metric. Với HTTP muốn về 0, cần thêm thành phần giữ request trong lúc chờ (KEDA HTTP add-on, Knative), đánh đổi độ phức tạp.

Với staging, ShopNow còn đặt `maxReplicas` thấp và chạy node spot hoàn toàn; tắt overprovisioning. Mục tiêu của staging là đúng hành vi co giãn (để kiểm chứng ở mục 4.7), không phải chịu tải lớn hằng ngày.

### 4.9 Khi nào tăng partition thay vì tăng Pod

Consumer đã chạm `maxReplicaCount` bằng số partition mà lag vẫn tăng: các lựa chọn theo thứ tự ShopNow cân nhắc:

1. **Tăng hiệu suất mỗi Pod**: xử lý theo lô, gom ghi database, tăng concurrency trong Pod nếu thứ tự cho phép.
2. **Tăng partition**: thêm partition chỉ được (không giảm), và khoá cũ có thể chuyển sang partition khác làm mất thứ tự tạm thời giữa message cũ và mới của cùng khoá; làm vào lúc ít traffic, chấp nhận hoặc xử lý vấn đề thứ tự.
3. **Tách topic** theo loại sự kiện nặng nhẹ khác nhau để co giãn riêng.

Tăng partition là quyết định cấu trúc, không phải tham số co giãn; nên đặt số partition ban đầu theo mức tải đỉnh dự kiến trong một hai năm.

## 5. Bẫy thường gặp và sự cố

### 5.1 HPA không scale down vì dùng bộ nhớ

- **Triệu chứng:** số Pod chỉ tăng, không bao giờ giảm.
- **Nguyên nhân gốc:** HPA theo bộ nhớ; heap JVM tăng tới mức tối đa và giữ nguyên.
- **Khắc phục ngay:** bỏ metric bộ nhớ, dùng CPU hoặc rps.
- **Phòng ngừa:** review HPA: bộ nhớ chỉ dùng cho workload thật sự giải phóng bộ nhớ theo tải.

### 5.2 Dao động số Pod

- **Triệu chứng:** số replica lên xuống mỗi vài phút; rebalance consumer liên tục.
- **Nguyên nhân gốc:** CPU khởi động của Pod mới đẩy trung bình lên; cửa sổ scale down ngắn.
- **Khắc phục ngay:** tăng `stabilizationWindowSeconds` của scale down.
- **Phòng ngừa:** metric không bị ảnh hưởng bởi khởi động (rps, lag); warm-up trước Ready.

### 5.3 GitOps ghi đè số replica

- **Triệu chứng:** sau mỗi lần Argo CD đồng bộ, số Pod nhảy về 4 rồi HPA lại tăng.
- **Nguyên nhân gốc:** manifest Deployment có `replicas: 4` trong Git.
- **Khắc phục ngay:** xoá `replicas` khỏi manifest (hoặc cấu hình Argo CD bỏ qua trường này).
- **Phòng ngừa:** chính sách: Deployment có HPA thì không khai báo `replicas`.

### 5.4 Thêm Pod làm database sập

- **Triệu chứng:** traffic tăng, HPA tăng lên 40 Pod, database hết kết nối, mọi request lỗi.
- **Nguyên nhân gốc:** 40 Pod × pool 20 kết nối = 800, vượt giới hạn database; điểm nghẽn thật là database.
- **Khắc phục ngay:** hạ `maxReplicas`, giảm kích thước pool.
- **Phòng ngừa:** `maxReplicas × pool` dưới giới hạn database; proxy kết nối; giới hạn tải ở cổng vào.

### 5.5 Pod Pending lâu vì requests không vừa node

- **Triệu chứng:** Pod mới Pending mãi dù autoscaler hoạt động.
- **Nguyên nhân gốc:** requests của Pod lớn hơn mọi loại máy trong node group, hoặc ràng buộc nhãn, taint không node group nào thoả; autoscaler ghi lý do trong event.
- **Khắc phục ngay:** sửa requests hoặc thêm loại máy phù hợp.
- **Phòng ngừa:** cảnh báo Pod Pending quá 5 phút; đọc event `FailedScheduling` và `NotTriggerScaleUp`.

:::pitfall Requests sai làm HPA theo CPU sai theo
Utilization của HPA là phần trăm **so với requests**. Requests 200m cho service thực dùng 1 CPU làm HPA thấy 500% và scale tới `maxReplicas`; requests 4 CPU cho service dùng 500m làm HPA không bao giờ scale. Định cỡ requests (VPA khuyến nghị, đo đạc) trước khi tin vào HPA theo CPU.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cơ chế | Tín hiệu | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|---|
| HPA CPU | CPU so với requests | Có sẵn, đơn giản | Sai với service I/O-bound, nhiễu khi khởi động | Service CPU-bound |
| HPA custom metric | rps, request đang xử lý | Phản ánh tải thật | Cần Prometheus Adapter | Service web |
| KEDA | Lag, hàng đợi, cron | Theo sự kiện, về 0 | Thêm thành phần | Consumer, worker, theo lịch |
| VPA `Off` | Lịch sử dùng | Định cỡ requests | Chỉ khuyến nghị | Mọi service |
| VPA `Auto` | Lịch sử dùng | Tự sửa requests | Khởi động lại Pod, xung đột với HPA CPU | Workload ít replica, không HPA |
| Cluster Autoscaler | Pod Pending | Ổn định, quen thuộc | Phụ thuộc node group định sẵn | Cluster ít loại máy |
| Karpenter | Pod Pending | Nhanh, chọn máy tối ưu, gom node | Di chuyển Pod nhiều | Cluster lớn, nhiều loại workload |

## 7. Vận hành production

- **Dashboard co giãn** cho mỗi service: replica mong muốn và thực tế, metric mục tiêu, Pod Pending, thời gian từ khi scale tới khi Ready.
- **Cảnh báo**: HPA chạm `maxReplicas` liên tục 15 phút (cần nâng trần hoặc có điểm nghẽn); HPA báo `ScalingActive=False` (mất metric); Pod Pending quá 5 phút; node pool chạm `limits`.
- **Mất metric**: Prometheus Adapter hoặc metrics-server lỗi làm HPA đứng yên ở số replica hiện tại; giám sát chính các thành phần này như service quan trọng.
- **Định cỡ định kỳ**: báo cáo VPA hằng tuần; xem lại mục tiêu rps sau mỗi thay đổi lớn về hiệu năng.
- **Sự kiện lớn**: lịch nâng `minReplicas`, kiểm tra quota cloud (số vCPU tối đa của tài khoản) trước, load test với hình dạng tải thật.
- **Chi phí**: theo dõi tỉ lệ requests so với dung lượng node (bin packing) và tỉ lệ dùng thực so với requests; phần chênh là tiền lãng phí (bài [Nền tảng cho nhiều đội](platform-engineering)).

## 8. Góc phỏng vấn

:::interview "HPA hoạt động thế nào? Vì sao ứng dụng JVM scale chậm hoặc dao động?"
HPA chạy mỗi 15 giây, lấy metric trung bình của các Pod, tính desired = ceil(current × hiện tại / mục tiêu), bỏ qua nếu trong tolerance 10%, lấy max nếu nhiều metric, áp behavior (cửa sổ ổn định: scale down mặc định 5 phút, chính sách tốc độ), kẹp min và max. CPU tính theo phần trăm requests nên requests phải đúng. JVM khởi động và JIT tốn CPU, Pod mới chậm vài phút đầu: CPU trung bình tăng do chính Pod mới, gây scale thêm rồi giảm, dao động; tổng độ trễ (metric, HPA, chờ node, kéo image, khởi động, warm-up) có thể vài phút. Sửa: scale theo rps, warm-up trước Ready, requests đủ và không CPU limit, scale down chậm, dung lượng dự phòng và scale theo lịch.
:::

:::interview "Scale consumer theo lag hàng đợi (KEDA) và tự thêm node (Cluster Autoscaler, Karpenter) thế nào?"
KEDA khai báo ScaledObject với scaler Kafka: lag của consumer group chia lagThreshold ra số replica, KEDA cung cấp metric external cho một HPA bên dưới và có thể về 0. Số consumer hữu ích không vượt số partition; mỗi lần thay đổi là một rebalance nên dùng cooperative assignor và cooldown; maxReplica còn bị giới hạn bởi sức chịu của database. Pod không xếp được thì Pending; Cluster Autoscaler mô phỏng và tăng node group, Karpenter chọn loại máy phù hợp và tạo node trực tiếp, gom node khi rảnh. Node mới mất vài phút nên cần overprovisioning bằng Pod ưu tiên thấp.
:::

## Key takeaways

- Co giãn là chuỗi vòng điều khiển; tổng độ trễ (metric, HPA, node, image, khởi động, warm-up) phải nhỏ hơn tốc độ tăng tải.
- HPA tính theo phần trăm requests: định cỡ requests trước; bộ nhớ JVM không phải metric co giãn tốt.
- Service I/O-bound và JVM nên scale theo rps; warm-up trước Ready, scale down chậm.
- KEDA cho consumer theo lag, giới hạn bởi số partition và sức chịu của database.
- Đợt tăng nhanh cần overprovisioning và scale theo lịch; phản ứng thuần tuý không kịp.
