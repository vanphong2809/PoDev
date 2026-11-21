---
id: art-kubernetes-fundamentals
slug: kubernetes-fundamentals
title: "Kubernetes cho backend developer: control plane, Pod, Deployment, Service"
summary: "Kubernetes hoạt động thế nào: API server, etcd, scheduler, controller, kubelet; trạng thái mong muốn và vòng reconcile; Pod, ReplicaSet, Deployment, Service, label; request tới Service được định tuyến tới Pod ra sao."
topic: devops
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [kubernetes, pod, deployment, service, control-plane, reconcile, kubectl]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-12, q-devops-13]
relatedArticles: [docker-fundamentals, linux-network-basics, kubernetes-config-probes-resources, deployment-strategies, kubernetes-zero-downtime]
---

Docker chạy container trên một máy. Khi có 40 service, mỗi service vài bản sao, trên 30 máy, cần ai đó quyết định container nào chạy ở máy nào, khởi động lại container chết, thay máy hỏng, cập nhật phiên bản từng phần, và cho các service tìm thấy nhau dù chúng liên tục di chuyển. Kubernetes làm việc đó, nhưng không theo cách người ta hay tưởng: bạn không ra lệnh "chạy container này"; bạn **khai báo trạng thái mong muốn** ("luôn có 4 bản `order-service` phiên bản 1.4.2"), và một tập controller liên tục so sánh thực tế với mong muốn rồi sửa chênh lệch. Hiểu mô hình đó giải thích được gần như mọi hành vi của Kubernetes, từ chuyện xoá Pod thì nó tự sinh lại, tới chuyện `kubectl apply` trả về thành công nhưng ứng dụng chưa chạy.

## 1. Tổng quan: Kubernetes là gì và tại sao cần

Mục này trả lời: Kubernetes giải quyết vấn đề gì so với chạy Docker trên vài máy, và nó gồm những phần nào.

### 1.1 Vấn đề cần giải quyết

**ShopNow** chạy container bằng Docker Compose trên 8 máy ảo:

- Một máy chết lúc 3 giờ sáng, 5 service trên đó ngừng tới khi có người khởi động lại ở máy khác bằng tay.
- Deploy là SSH vào từng máy, kéo image, dừng container cũ, chạy container mới; trong lúc đó service mất một phần năng lực.
- Service gọi nhau bằng IP máy ghi trong cấu hình; chuyển service sang máy khác phải sửa cấu hình của mọi bên gọi.
- Máy này 90% CPU, máy kia 10%, không ai cân bằng.

### 1.2 Kubernetes là gì

**Kubernetes** (viết tắt K8s) là nền tảng điều phối container: quản lý một **cluster** gồm nhiều máy (**node**), tự quyết định đặt container ở đâu, giữ cho số bản sao luôn đúng, thay thế bản hỏng, cập nhật phiên bản cuốn chiếu, và cung cấp tên ổn định để gọi một nhóm container.

Hai nửa:

1. **Control plane**: bộ não: API server (cửa duy nhất), etcd (lưu trạng thái), scheduler (chọn node), controller manager (các vòng reconcile).
2. **Node**: nơi chạy container: kubelet (tác tử trên node), container runtime (containerd), kube-proxy (luật mạng cho Service).

Hình dung một điều phối viên nhà hàng có sơ đồ bàn mong muốn ("bàn 1–4 luôn có một phục vụ, bếp nướng luôn có hai đầu bếp"). Họ không ra lệnh từng việc; họ liên tục nhìn sàn và sửa: phục vụ bàn 3 nghỉ ốm thì gọi người khác vào; bếp nướng thiếu người thì điều người sang. Bạn chỉ đổi **sơ đồ mong muốn**, điều phối viên lo phần còn lại.

### 1.3 Dùng để làm gì

- Chạy nhiều bản sao của service, tự thay bản hỏng.
- Deploy cuốn chiếu và rollback bằng thay đổi khai báo.
- Service discovery và cân bằng tải nội bộ bằng tên ổn định.
- Cấu hình, bí mật, giới hạn tài nguyên, kiểm tra sức khoẻ.
- Tự co giãn (bài [Autoscaling](kubernetes-autoscaling)).

### 1.4 Khi nào không cần Kubernetes

Vài service, một đội nhỏ, không có người vận hành cluster: dịch vụ container được quản lý (ECS, Cloud Run, App Runner) hoặc PaaS đơn giản hơn nhiều. Kubernetes có chi phí học và vận hành thật (nâng cấp cluster, mạng, bảo mật); dùng bản quản lý (EKS, GKE, AKS) giảm phần control plane nhưng không xoá phần còn lại. Các lựa chọn trên AWS được so sánh ở bài [Chọn nơi chạy Spring Boot trên AWS](aws-compute-choices).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Docker cơ bản](docker-fundamentals), [Linux và mạng](linux-network-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: trạng thái mong muốn và reconcile; control plane; node; Pod; ReplicaSet và Deployment; Service và đường đi của request; namespace, label, selector; một `kubectl apply` đi qua những gì.
- **Mục 4**: cluster cục bộ, manifest đầu tiên cho `order-service`, kubectl hằng ngày, scale và rollback, gọi giữa service, đọc trạng thái khi có vấn đề.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Cluster** | Control plane + các node | Cluster `prod-sg` |
| **Node** | Một máy (ảo hoặc thật) chạy Pod | `ip-10-0-3-17` |
| **Pod** | Đơn vị nhỏ nhất: một hoặc vài container dùng chung mạng và volume | Một bản `order-service` |
| **ReplicaSet** | Giữ đúng N Pod giống nhau | 4 Pod `order-service` 1.4.2 |
| **Deployment** | Quản lý ReplicaSet qua các phiên bản, rolling update, rollback | `order-service` |
| **Service** | Tên và IP ổn định trỏ tới tập Pod theo label | `order-service:8080` |
| **Label / selector** | Cặp khoá–giá trị gắn lên đối tượng / truy vấn theo label | `app=order-service` |
| **Namespace** | Không gian tên logic trong cluster | `shopnow`, `monitoring` |
| **Manifest** | File YAML khai báo đối tượng | `deployment.yaml` |
| **Controller** | Vòng lặp đưa thực tế về trạng thái mong muốn | Deployment controller |
| **kubelet** | Tác tử trên node, chạy và theo dõi Pod | — |
| **etcd** | Kho key-value phân tán lưu trạng thái cluster | — |

**Mô hình tư duy:** Kubernetes là **một cơ sở dữ liệu trạng thái mong muốn** (etcd, truy cập qua API server) cộng **nhiều vòng lặp độc lập**, mỗi vòng theo dõi một loại đối tượng và sửa thực tế cho khớp. Không có lệnh nào "chạy ngay"; mọi thứ là ghi mong muốn rồi chờ các vòng lặp hội tụ. Vì vậy: xoá một Pod của Deployment thì nó sinh lại (ReplicaSet thấy thiếu); `kubectl apply` thành công chỉ nghĩa là mong muốn đã được ghi.

## 3. Cơ chế hoạt động

Mục này đi từ mô hình reconcile, qua từng thành phần, tới đường đi của một lần deploy và một request.

### 3.1 Trạng thái mong muốn và vòng reconcile

Mỗi đối tượng Kubernetes có hai phần chính:

- **`spec`**: trạng thái mong muốn, do người dùng (hoặc controller khác) ghi.
- **`status`**: trạng thái thực tế, do controller và kubelet cập nhật.

Mỗi controller chạy vòng lặp:

1. **Theo dõi** (watch) các đối tượng nó phụ trách qua API server (nhận sự kiện thay đổi, không phải hỏi định kỳ).
2. **So sánh** `spec` với thực tế.
3. **Hành động** để thu hẹp chênh lệch (tạo, xoá, cập nhật đối tượng khác).
4. **Cập nhật** `status`.
5. Lặp lại; hành động phải **idempotent** (chạy lại không gây hại).

Hệ quả thực tế: hệ thống **tự hồi phục** trước sai lệch (Pod chết, node mất) và hội tụ **dần dần**. Mọi thay đổi bằng tay lên đối tượng do controller quản lý (sửa Pod của Deployment) sẽ bị ghi đè; thay đổi phải đi qua đối tượng cấp trên (Deployment), và lý tưởng là qua Git (bài [CI/CD và GitOps](cicd-pipeline)).

### 3.2 Control plane

1. **kube-apiserver**: điểm vào duy nhất. Xác thực, phân quyền (RBAC), chạy admission controller (kiểm tra và biến đổi đối tượng, ví dụ chèn giá trị mặc định, từ chối Pod chạy root), ghi vào etcd, phát sự kiện watch cho các bên theo dõi. Mọi thành phần khác chỉ nói chuyện với API server, không nói chuyện với nhau trực tiếp.
2. **etcd**: kho key-value nhất quán mạnh dùng giao thức đồng thuận Raft (thường 3 hoặc 5 nút). Mất etcd là mất trạng thái cluster: sao lưu etcd là việc quan trọng (bài [Platform engineering](platform-engineering)).
3. **kube-scheduler**: theo dõi Pod chưa có node (`spec.nodeName` trống), chọn node:
   - **Lọc**: node đủ `requests` CPU và bộ nhớ còn trống, thoả node selector, affinity, taint/toleration, cổng, volume.
   - **Chấm điểm**: ưu tiên cân bằng tài nguyên, rải Pod cùng service ra nhiều node/zone (topology spread), affinity mềm.
   - Ghi node được chọn vào Pod (binding).
4. **kube-controller-manager**: chạy các controller dựng sẵn: Deployment, ReplicaSet, Node (phát hiện node mất), EndpointSlice (danh sách Pod sau Service), Job, ServiceAccount...
5. **cloud-controller-manager** (trên cloud): tạo load balancer cho Service kiểu LoadBalancer, quản lý route, node theo API của cloud.

### 3.3 Node

1. **kubelet**: theo dõi Pod được gán cho node mình; yêu cầu container runtime kéo image và chạy container; chạy probe (bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources)); báo trạng thái Pod và node về API server; đuổi Pod khi node thiếu tài nguyên.
2. **Container runtime**: containerd hoặc CRI-O, nói chuyện với kubelet qua CRI; Docker Engine không còn được dùng trực tiếp làm runtime từ Kubernetes 1.24, nhưng image Docker vẫn chạy bình thường (cùng chuẩn OCI).
3. **kube-proxy**: theo dõi Service và EndpointSlice, cài luật (iptables hoặc IPVS) để gói gửi tới IP ảo của Service được chuyển tới một Pod; một số plugin mạng (Cilium) thay kube-proxy bằng eBPF.
4. **Plugin mạng (CNI)**: cấp IP cho mỗi Pod, đảm bảo mọi Pod gọi được mọi Pod khác qua IP (mô hình mạng phẳng của Kubernetes).

### 3.4 Pod

Pod là đơn vị nhỏ nhất Kubernetes lên lịch:

- Một hoặc vài container **dùng chung network namespace** (cùng IP, gọi nhau qua `localhost`) và có thể dùng chung volume.
- Thường một container ứng dụng; container phụ (sidecar: proxy của service mesh, agent thu log) chạy cạnh khi cần. Init container chạy xong trước container chính (ví dụ chờ phụ thuộc, chuẩn bị file).
- Pod là **phù du**: chết thì không được "sửa", mà được thay bằng Pod mới với IP mới, tên mới. Không ai nên giữ IP của Pod.
- Pod không tự sinh lại khi bị xoá nếu không có controller (ReplicaSet, Job) quản lý; vì vậy gần như không tạo Pod trực tiếp.

### 3.5 ReplicaSet và Deployment

- **ReplicaSet** giữ đúng `replicas` Pod khớp selector, dựng từ một **template** Pod: thiếu thì tạo, thừa thì xoá.
- **Deployment** quản lý ReplicaSet qua các phiên bản: khi `spec.template` thay đổi (ví dụ tag image mới), Deployment tạo **ReplicaSet mới** và chuyển dần: tăng Pod mới, giảm Pod cũ, theo `maxSurge` và `maxUnavailable` (mặc định 25% mỗi giá trị). ReplicaSet cũ được giữ lại (tới `revisionHistoryLimit`, mặc định 10) để **rollback** nhanh: rollback chỉ là phóng to ReplicaSet cũ, thu nhỏ cái mới.
- Rolling update chỉ chuyển sang Pod tiếp theo khi Pod mới **sẵn sàng** (readiness probe đạt): đó là lý do readiness đúng là điều kiện để deploy không làm mất năng lực (bài [Chiến lược deploy](deployment-strategies)).

```flow
title: kubectl apply Deployment: từ khai báo tới container chạy trên node
actors: kubectl, API server và etcd, Controllers và scheduler, kubelet trên node 3
kubectl -> API server và etcd: apply deployment order-service, image 1.4.2, replicas 4 | Xác thực, RBAC, admission, ghi vào etcd.
API server và etcd --> kubectl: configured | Mới chỉ ghi mong muốn; chưa có container nào chạy.
Controllers và scheduler -> API server và etcd: Deployment controller thấy template mới: tạo ReplicaSet mới
Controllers và scheduler -> API server và etcd: ReplicaSet controller: tạo Pod (chưa có node) theo maxSurge
Controllers và scheduler -> API server và etcd: scheduler: lọc node đủ requests, chấm điểm, gán Pod vào node 3
kubelet trên node 3 -> API server và etcd: thấy Pod mới gán cho mình (watch)
kubelet trên node 3 -> kubelet trên node 3: containerd kéo image, CNI cấp IP 10.244.3.21, khởi động container
kubelet trên node 3 -> kubelet trên node 3: chạy startup rồi readiness probe trên /actuator/health/readiness
kubelet trên node 3 -> API server và etcd: Pod Ready: EndpointSlice thêm IP này vào Service | Từ đây Pod nhận traffic.
Controllers và scheduler -> API server và etcd: Deployment thu nhỏ ReplicaSet cũ một Pod, lặp tới khi đủ 4 Pod mới
```

### 3.6 Service và đường đi của request

Pod đổi IP liên tục; Service cho một **tên và IP ảo ổn định**:

1. Service khai báo `selector` (ví dụ `app: order-service`) và cổng.
2. **EndpointSlice controller** theo dõi Pod khớp selector và **đang Ready**, ghi danh sách IP:cổng vào EndpointSlice.
3. Service kiểu **ClusterIP** (mặc định) có một IP ảo trong cluster; **CoreDNS** tạo bản ghi `order-service.shopnow.svc.cluster.local` trỏ tới IP đó.
4. **kube-proxy** trên mỗi node cài luật: gói tới ClusterIP:cổng được chuyển (DNAT) tới một IP Pod trong EndpointSlice, chọn ngẫu nhiên hoặc xoay vòng.

Các kiểu Service:

| Kiểu | Truy cập từ | Dùng khi |
|---|---|---|
| `ClusterIP` | Trong cluster | Gọi giữa service |
| `NodePort` | Cổng trên mọi node | Thử nghiệm, tích hợp với load balancer ngoài |
| `LoadBalancer` | Load balancer của cloud | Đưa service ra ngoài (thường qua Ingress/Gateway thay vì mỗi service một LB) |
| Headless (`clusterIP: None`) | DNS trả thẳng IP các Pod | StatefulSet, client tự cân bằng (gRPC, Kafka) |

```flow
title: Request tới Service: DNS, ClusterIP, kube-proxy chọn Pod sẵn sàng
actors: checkout-service Pod, CoreDNS, kube-proxy (luật trên node), order-service Pod
checkout-service Pod -> CoreDNS: order-service có IP gì? | Tên ngắn khớp hậu tố search shopnow.svc.cluster.local.
CoreDNS --> checkout-service Pod: 10.96.41.7 (ClusterIP, IP ảo, không có máy nào mang IP này)
checkout-service Pod -> kube-proxy (luật trên node): TCP tới 10.96.41.7:8080
kube-proxy (luật trên node) -> kube-proxy (luật trên node): luật iptables: chọn một endpoint trong EndpointSlice (chỉ Pod Ready) | Pod đang khởi động hoặc readiness lỗi không có trong danh sách.
kube-proxy (luật trên node) -> order-service Pod: DNAT tới 10.244.3.21:8080 | Có thể ở node khác: CNI định tuyến giữa node.
order-service Pod --> checkout-service Pod: phản hồi HTTP
note kube-proxy (luật trên node): cân bằng theo kết nối: client giữ kết nối lâu (HTTP keep-alive, gRPC) sẽ dính một Pod
```

Hệ quả thực tế: Service cân bằng **theo kết nối TCP**, không theo request. Client gRPC hoặc HTTP/2 giữ một kết nối lâu sẽ dồn mọi request vào một Pod; cần cân bằng phía client (headless Service) hoặc service mesh.

### 3.7 Namespace, label và selector

- **Namespace** chia cluster cho đội hoặc môi trường (`shopnow`, `shopnow-staging`, `monitoring`); tên Service duy nhất trong namespace; RBAC, quota, NetworkPolicy áp theo namespace. Namespace **không** cô lập mạng mặc định.
- **Label** là cách mọi thứ nối với nhau: Deployment chọn Pod qua label, Service chọn Pod qua label, NetworkPolicy chọn Pod qua label. Label chuẩn nên có: `app.kubernetes.io/name`, `app.kubernetes.io/version`, `app.kubernetes.io/part-of`.
- **Annotation**: metadata không dùng để chọn (ghi chú, cấu hình cho công cụ).

Hệ quả thực tế: sai một label là Service trỏ vào "không Pod nào" (lỗi 503 hoặc connection refused) hoặc trỏ nhầm Pod của service khác.

## 4. Sử dụng trong thực tế

### 4.1 Cluster cục bộ để học và thử

```bash
kind create cluster --name shopnow          # cluster Kubernetes chạy trong container Docker
kubectl cluster-info
kubectl get nodes -o wide
kubectl get pods -n kube-system             # CoreDNS, kube-proxy, etcd, apiserver... đều là Pod
```

`kind` (Kubernetes in Docker), `k3d`, minikube, hoặc Kubernetes của Docker Desktop đều đủ để chạy các ví dụ. Đưa image build cục bộ vào cluster kind: `kind load docker-image order-service:dev --name shopnow`.

### 4.2 Manifest đầu tiên cho `order-service`

```yaml
apiVersion: apps/v1
kind: Deployment
metadata:
  name: order-service
  namespace: shopnow
  labels: { app.kubernetes.io/name: order-service }
spec:
  replicas: 3
  revisionHistoryLimit: 5
  selector:
    matchLabels: { app.kubernetes.io/name: order-service }
  template:
    metadata:
      labels:
        app.kubernetes.io/name: order-service
        app.kubernetes.io/version: "1.4.2"
    spec:
      containers:
        - name: order-service
          image: registry.shopnow.internal/order-service:sha-3f2a1c4
          ports: [ { name: http, containerPort: 8080 } ]
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: http }
          resources:
            requests: { cpu: 500m, memory: 1Gi }
            limits:   { memory: 1Gi }
---
apiVersion: v1
kind: Service
metadata:
  name: order-service
  namespace: shopnow
spec:
  selector: { app.kubernetes.io/name: order-service }
  ports: [ { name: http, port: 8080, targetPort: http } ]
```

Điểm quyết định:

- `selector.matchLabels` của Deployment **phải khớp** label trong template, và không đổi được sau khi tạo.
- Image theo tag commit, không `latest`: Deployment nhận ra template đổi khi tag đổi; với `latest`, đổi nội dung image mà không đổi template thì không có gì được deploy.
- `targetPort: http` tham chiếu tên cổng: đổi số cổng container không cần sửa Service.
- `readinessProbe` và `resources` có mặt ngay từ đầu; chi tiết ở bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources).

```bash
kubectl create namespace shopnow
kubectl apply -f order-service.yaml
kubectl -n shopnow rollout status deploy/order-service     # chờ rollout xong
kubectl -n shopnow get deploy,rs,pods,svc,endpointslices -l app.kubernetes.io/name=order-service
```

### 4.3 kubectl hằng ngày

```bash
kubectl -n shopnow get pods -o wide                        # node, IP, trạng thái, số lần restart
kubectl -n shopnow describe pod order-service-7d9f-abcde   # sự kiện: scheduling, pull image, probe lỗi
kubectl -n shopnow logs deploy/order-service --tail=100 -f
kubectl -n shopnow logs order-service-7d9f-abcde --previous   # log của lần chạy trước (sau khi crash)
kubectl -n shopnow exec -it deploy/order-service -- sh
kubectl -n shopnow port-forward svc/order-service 8080:8080 # gọi thử từ laptop
kubectl -n shopnow get events --sort-by=.lastTimestamp | tail -20
kubectl -n shopnow get deploy order-service -o yaml         # spec và status đầy đủ
```

Thói quen tốt: đặt namespace mặc định cho context (`kubectl config set-context --current --namespace=shopnow`); dùng `describe` và `events` trước khi đoán; `--previous` cho container đã crash (log hiện tại là của lần khởi động mới).

### 4.4 Scale, cập nhật và rollback

```bash
kubectl -n shopnow scale deploy/order-service --replicas=6
kubectl -n shopnow set image deploy/order-service order-service=registry.shopnow.internal/order-service:sha-9e1b2d0
kubectl -n shopnow rollout status deploy/order-service
kubectl -n shopnow rollout history deploy/order-service
kubectl -n shopnow rollout undo deploy/order-service       # về revision trước
```

Các lệnh trên tiện để học và trong sự cố; ở production ShopNow, thay đổi đi qua Git và Argo CD (bài [CI/CD](cicd-pipeline)): sửa manifest trong repo là cách deploy, revert commit là cách rollback. `kubectl scale` hay `set image` bằng tay sẽ bị GitOps ghi đè ở lần đồng bộ sau (đúng như thiết kế).

### 4.5 Gọi giữa service

Trong cùng namespace, gọi bằng tên Service: `http://order-service:8080`. Khác namespace: `http://order-service.shopnow:8080` hoặc tên đầy đủ `order-service.shopnow.svc.cluster.local`.

```yaml
# cấu hình của checkout-service
env:
  - name: ORDER_SERVICE_URL
    value: http://order-service.shopnow:8080
```

Điểm quyết định: không dùng IP Pod; không dùng NodePort cho gọi nội bộ; client có timeout và retry có giới hạn (Pod có thể bị thay giữa chừng). Client gRPC cần cân bằng phía client với headless Service (`dns:///order-service-headless:9090`, policy `round_robin`), nếu không mọi request dồn vào một Pod.

### 4.6 Đọc trạng thái khi có vấn đề

| Trạng thái Pod | Nghĩa | Xem gì |
|---|---|---|
| `Pending` | Chưa được gán node hoặc chưa kéo xong image | `describe`: `Insufficient cpu/memory`, taint, PVC chưa bound |
| `ContainerCreating` | Đang kéo image, gắn volume | Sự kiện pull, mount |
| `ImagePullBackOff` / `ErrImagePull` | Kéo image lỗi | Tên/tag sai, thiếu quyền registry |
| `Running` nhưng `0/1 READY` | Chạy nhưng readiness lỗi | Probe, log |
| `CrashLoopBackOff` | Container chết lặp lại, chờ tăng dần (tối đa 5 phút) giữa các lần | `logs --previous`, exit code, OOMKilled |
| `Terminating` mãi | Không dừng được | Finalizer, process không thoát |

```bash
kubectl -n shopnow get pod order-service-7d9f-abcde -o jsonpath='{.status.containerStatuses[0].lastState}'
```

Trả về `terminated` với `reason: OOMKilled` và `exitCode: 137`, hoặc `reason: Error` và `exitCode: 1`: hai hướng điều tra hoàn toàn khác nhau (bài [Sự cố Kubernetes production](kubernetes-production-incidents)).

### 4.7 Rải Pod ra nhiều node và zone

Ba Pod của `order-service` trên cùng một node thì node chết là service chết. Thêm vào template:

```yaml
topologySpreadConstraints:
  - maxSkew: 1
    topologyKey: topology.kubernetes.io/zone
    whenUnsatisfiable: ScheduleAnyway
    labelSelector: { matchLabels: { app.kubernetes.io/name: order-service } }
  - maxSkew: 1
    topologyKey: kubernetes.io/hostname
    whenUnsatisfiable: DoNotSchedule
    labelSelector: { matchLabels: { app.kubernetes.io/name: order-service } }
```

Điểm quyết định: rải theo **zone** ở mức "cố gắng" (`ScheduleAnyway`) để không làm Pod kẹt Pending khi một zone thiếu chỗ; rải theo **node** ở mức bắt buộc (`DoNotSchedule`) để không bao giờ dồn hai bản vào một node (với số node đủ lớn). Kiểm chứng: `kubectl get pods -o wide` thấy mỗi Pod một node; nhãn zone của node qua `kubectl get nodes -L topology.kubernetes.io/zone`.

### 4.8 Job cho migration và CronJob cho việc định kỳ

Không phải workload nào cũng chạy mãi. ShopNow chạy migration database bằng **Job** trước khi deploy phiên bản mới (thay vì để mọi Pod tự chạy Flyway lúc khởi động và tranh nhau khoá), và báo cáo hằng đêm bằng **CronJob**:

```yaml
apiVersion: batch/v1
kind: Job
metadata:
  name: order-service-migrate-sha-9e1b2d0
  namespace: shopnow
spec:
  backoffLimit: 2                       # thử lại tối đa 2 lần nếu lỗi
  activeDeadlineSeconds: 900            # quá 15 phút thì dừng
  ttlSecondsAfterFinished: 86400        # tự dọn sau một ngày
  template:
    spec:
      restartPolicy: Never
      containers:
        - name: migrate
          image: registry.shopnow.internal/order-service:sha-9e1b2d0
          args: ["--spring.main.web-application-type=none", "--spring.flyway.enabled=true",
                 "--app.migrate-only=true"]
---
apiVersion: batch/v1
kind: CronJob
metadata:
  name: daily-sales-report
  namespace: shopnow
spec:
  schedule: "0 1 * * *"
  timeZone: "Asia/Ho_Chi_Minh"
  concurrencyPolicy: Forbid             # lần trước chưa xong thì không chạy chồng
  startingDeadlineSeconds: 600
  jobTemplate:
    spec:
      backoffLimit: 1
      template:
        spec:
          restartPolicy: Never
          containers:
            - name: report
              image: registry.shopnow.internal/report-service:sha-77ac310
```

Điểm quyết định:

- Job migration dùng **cùng image** với phiên bản sắp deploy (cùng script Flyway), tên Job gắn commit để mỗi phiên bản một Job; pipeline chờ Job hoàn tất (`kubectl wait --for=condition=complete job/... --timeout=900s`) rồi mới cập nhật Deployment.
- `restartPolicy: Never` với `backoffLimit`: lỗi thì tạo Pod mới (giữ log của lần lỗi) thay vì khởi động lại tại chỗ.
- CronJob có `timeZone` (trường này ổn định từ Kubernetes 1.27): không phải quy đổi giờ UTC bằng tay.
- `concurrencyPolicy: Forbid`: báo cáo chạy lâu bất thường không bị chạy chồng lần thứ hai.

Kiểm chứng: `kubectl get jobs`, `kubectl logs job/order-service-migrate-sha-9e1b2d0`; cảnh báo khi một CronJob không có lần chạy thành công trong 26 giờ (metric `kube_cronjob_status_last_successful_time` của kube-state-metrics).

### 4.9 Xem tài nguyên dùng thực tế

```bash
kubectl top nodes                                         # cần metrics-server
kubectl -n shopnow top pods --sort-by=memory
kubectl describe node ip-10-0-3-17 | sed -n '/Allocated resources/,/Events/p'
```

`kubectl top` cho mức dùng **thực tế** (lấy mẫu vài chục giây); phần "Allocated resources" của `describe node` cho tổng **requests** và **limits** đã đặt trên node. Scheduler xếp Pod theo requests, không theo mức dùng thực tế: node có thể "đầy" (không nhận thêm Pod) dù CPU thực tế chỉ 30%, khi requests đặt dư. So sánh hai con số này là bước đầu của việc định cỡ (bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources)) và giảm chi phí (bài [Platform engineering](platform-engineering)).

Ở ShopNow, lần so sánh đầu tiên cho thấy tổng requests CPU của namespace `shopnow` gấp 3,4 lần mức dùng thực tế ở giờ cao điểm: cluster phải chạy thêm 6 node chỉ để chứa con số khai báo, không phải tải thật.

## 5. Bẫy thường gặp và sự cố

### 5.1 Sửa tay đối tượng do controller quản lý

- **Triệu chứng:** sửa trực tiếp Pod (thêm biến môi trường) để thử, vài phút sau thay đổi biến mất; hoặc `kubectl scale` bị đưa về số cũ.
- **Nguyên nhân gốc:** ReplicaSet sinh Pod mới từ template; GitOps đồng bộ lại từ Git.
- **Khắc phục ngay:** sửa ở nguồn (Deployment trong Git).
- **Phòng ngừa:** mọi thay đổi qua Git; quyền ghi trực tiếp vào cluster production chỉ cho tình huống khẩn cấp.

### 5.2 Selector không khớp, Service không có endpoint

- **Triệu chứng:** gọi `order-service` bị "connection refused" hoặc 503 từ Ingress; Pod đang chạy bình thường.
- **Nguyên nhân gốc:** label trong Pod (`app: orders`) khác selector của Service (`app: order-service`), hoặc Pod chưa Ready.
- **Khắc phục ngay:** `kubectl get endpointslices -l kubernetes.io/service-name=order-service`; sửa label.
- **Phòng ngừa:** template chuẩn (Helm chart dùng chung) sinh label và selector từ cùng một giá trị.

### 5.3 Deploy theo `latest` không có tác dụng

- **Triệu chứng:** đẩy image mới với tag `latest`, `kubectl apply` báo "unchanged", Pod vẫn chạy code cũ; một số Pod mới (do node khác kéo) lại chạy code mới.
- **Nguyên nhân gốc:** template không đổi nên Deployment không rollout; node cache image theo tag.
- **Khắc phục ngay:** deploy theo tag commit.
- **Phòng ngừa:** cấm `latest` bằng chính sách admission; tag bất biến.

### 5.4 Tất cả bản sao trên một node

- **Triệu chứng:** một node bị bảo trì, cả service ngừng 2 phút dù có 3 bản sao.
- **Nguyên nhân gốc:** scheduler không có ràng buộc rải; ba Pod rơi cùng node.
- **Khắc phục ngay:** xoá bớt Pod để chúng được lên lịch lại nơi khác.
- **Phòng ngừa:** `topologySpreadConstraints` trong template chuẩn; PodDisruptionBudget (bài [Deploy không lỗi](kubernetes-zero-downtime)).

### 5.5 Client giữ kết nối dồn tải vào một Pod

- **Triệu chứng:** scale lên 8 Pod nhưng một Pod 95% CPU, bảy Pod gần rỗi; client là service gRPC.
- **Nguyên nhân gốc:** Service cân bằng theo kết nối; gRPC dùng một kết nối HTTP/2 lâu dài.
- **Khắc phục ngay:** khởi động lại client để mở kết nối mới (tạm thời).
- **Phòng ngừa:** headless Service và cân bằng phía client, hoặc service mesh cân bằng theo request; đặt tuổi tối đa cho kết nối phía server.

:::pitfall Coi `kubectl apply` thành công là deploy thành công
`apply` chỉ ghi trạng thái mong muốn; Pod có thể kẹt `Pending`, `ImagePullBackOff`, hay readiness lỗi sau đó. Pipeline phải chờ `kubectl rollout status` (có timeout) hoặc trạng thái "Healthy" của công cụ GitOps rồi mới coi là xong.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Nền tảng | Mức trừu tượng | Vận hành | Linh hoạt | Hợp với |
|---|---|---|---|---|
| Docker Compose trên máy ảo | Thấp | Tay, từng máy | Thấp | Dev, hệ thống rất nhỏ |
| Dịch vụ container quản lý (ECS, Cloud Run) | Cao | Thấp | Trung bình | Vài chục service, đội nhỏ |
| Kubernetes quản lý (EKS, GKE, AKS) | Trung bình | Trung bình (node, add-on, nâng cấp) | Cao | Nhiều service, nhiều đội, cần hệ sinh thái |
| Kubernetes tự dựng | Trung bình | Cao (cả control plane, etcd) | Cao nhất | Yêu cầu đặc biệt, on-premise |

| Đối tượng chạy workload | Dùng khi |
|---|---|
| Deployment | Service không trạng thái |
| StatefulSet | Cần tên và lưu trữ ổn định theo từng Pod (database, Kafka tự vận hành) |
| DaemonSet | Một Pod mỗi node (agent log, giám sát) |
| Job / CronJob | Việc chạy một lần hoặc theo lịch (migration, báo cáo) |

## 7. Góc phỏng vấn

:::interview "Kiến trúc Kubernetes gồm những thành phần nào? Vòng reconcile là gì?"
Control plane gồm API server (cửa duy nhất: xác thực, RBAC, admission, ghi etcd, phát sự kiện watch), etcd (kho trạng thái dùng Raft), scheduler (lọc node theo requests, affinity, taint rồi chấm điểm và gán Pod), controller manager (các controller Deployment, ReplicaSet, Node, EndpointSlice...). Mỗi node có kubelet (chạy Pod qua container runtime như containerd, chạy probe, báo trạng thái), kube-proxy (luật iptables/IPVS cho Service), CNI cấp IP Pod. Mô hình là trạng thái mong muốn trong `spec` và các vòng reconcile: mỗi controller watch đối tượng, so sánh với thực tế, hành động idempotent để thu hẹp chênh lệch, cập nhật `status`. Vì vậy xoá Pod thì nó sinh lại, và `apply` thành công chỉ là đã ghi mong muốn.
:::

:::interview "Pod, ReplicaSet, Deployment và Service khác nhau thế nào? Service định tuyến tới Pod ra sao?"
Pod là đơn vị nhỏ nhất, một hoặc vài container chung IP, phù du. ReplicaSet giữ đúng N Pod từ một template. Deployment quản lý ReplicaSet qua các phiên bản: template đổi thì tạo ReplicaSet mới và chuyển dần theo `maxSurge`/`maxUnavailable`, chờ Pod mới Ready; giữ ReplicaSet cũ để rollback. Service cho tên và IP ảo ổn định: chọn Pod qua label, EndpointSlice chỉ chứa Pod Ready, CoreDNS phân giải tên ra ClusterIP, kube-proxy DNAT từ ClusterIP tới một IP Pod. Cân bằng theo kết nối TCP nên client giữ kết nối lâu (gRPC) cần cân bằng phía client hoặc service mesh.
:::

## Key takeaways

- Kubernetes là kho trạng thái mong muốn cộng các vòng reconcile; mọi thay đổi là ghi mong muốn rồi chờ hội tụ.
- API server là cửa duy nhất; scheduler đặt Pod theo requests; kubelet chạy Pod và probe trên node.
- Pod phù du; Deployment quản lý ReplicaSet để rolling update và rollback; không tạo Pod trực tiếp.
- Service chọn Pod Ready qua label, cho tên DNS và ClusterIP ổn định, cân bằng theo kết nối.
- Rải bản sao ra nhiều node và zone, deploy theo tag bất biến, thay đổi qua Git, chờ rollout xong mới coi là deploy thành công.
