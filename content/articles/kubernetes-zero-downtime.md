---
id: art-kubernetes-zero-downtime
slug: kubernetes-zero-downtime
title: "Deploy không lỗi trên Kubernetes: dừng Pod, preStop, graceful shutdown và PDB"
summary: "Trình tự dừng Pod và race giữa gỡ endpoint với SIGTERM, preStop, graceful shutdown của Spring Boot, grace period, request dài và consumer Kafka; PodDisruptionBudget, drain node và nâng cấp cluster không gián đoạn."
topic: devops
subtopic: "Nâng cao"
level: advanced
readTimeMin: 28
tags: [kubernetes, graceful-shutdown, prestop, pdb, drain, zero-downtime]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-21, q-devops-22]
relatedArticles: [kubernetes-fundamentals, linux-network-basics, kubernetes-config-probes-resources, deployment-strategies, kubernetes-autoscaling, kubernetes-production-incidents]
---

Đội đã có readiness probe, rolling update với `maxUnavailable: 0`, mọi thứ trên giấy đều đúng; vậy mà mỗi lần deploy vẫn có vài chục lỗi 502 trên dashboard của load balancer, và mỗi lần nâng cấp node có một service sập vài phút. Nguyên nhân không nằm ở lúc Pod **khởi động** (readiness đã lo) mà ở lúc Pod **dừng**: Kubernetes gỡ Pod khỏi Service và gửi SIGTERM **song song**, không theo thứ tự, và hệ thống phân tán gồm kube-proxy trên mọi node, ingress controller, load balancer của cloud cần thời gian để biết Pod đã đi. Bài này mổ xẻ trình tự dừng Pod, cách `preStop` và graceful shutdown của Spring Boot đóng khoảng hở, và cách PodDisruptionBudget giữ service sống khi node bị drain hoặc cluster được nâng cấp.

## 1. Tổng quan: deploy không lỗi là gì và tại sao khó

Mục này trả lời: lỗi khi deploy đến từ đâu, và những lần Pod bị dừng nào nằm trong tầm kiểm soát.

### 1.1 Vấn đề cần giải quyết

Số liệu của **ShopNow** trước khi xử lý:

- Mỗi lần deploy `order-service` (6 Pod): 30–80 lỗi 502 ở ALB, rải đều theo từng Pod bị dừng.
- Request tạo báo cáo mất 45 giây bị cắt ngang khi deploy `report-service`; người dùng nhận lỗi và bấm lại, tạo báo cáo trùng.
- Consumer Kafka của `inventory-service` xử lý lại vài trăm message sau mỗi lần deploy vì offset chưa kịp commit.
- Nâng cấp node pool: `kubectl drain` đuổi cả 2 Pod của `payment-gateway` (nằm cùng node) cùng lúc, thanh toán lỗi 3 phút.
- Một lần drain treo cả giờ vì PDB `minAvailable` bằng đúng số replica.

### 1.2 Deploy không lỗi nghĩa là gì

Không request nào thất bại **do việc thay Pod**, gồm:

1. Pod mới chỉ nhận traffic khi đã sẵn sàng (readiness, bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources)).
2. Pod cũ **ngừng nhận** request mới trước khi ngừng **phục vụ**.
3. Request đang xử lý được làm xong, kết nối được đóng sạch.
4. Công việc nền (consumer, job) dừng ở điểm an toàn.
5. Số Pod sẵn sàng không bao giờ thấp hơn mức tối thiểu khi bị gián đoạn có chủ đích.

Hình dung một quầy thu ngân đóng ca: treo biển "quầy đóng" (gỡ khỏi Service), nhưng khách đã nhìn thấy quầy mở từ xa vẫn đi tới trong vài giây (độ trễ lan truyền); thu ngân phục vụ nốt những người đang xếp hàng (request đang xử lý), rồi mới khoá két (dừng process). Đóng két ngay khi treo biển là khách ở giữa hàng bị bỏ dở.

### 1.3 Các loại gián đoạn

| Loại | Ví dụ | Kiểm soát bằng |
|---|---|---|
| **Tự nguyện** (voluntary) | Deploy, drain node, autoscaler thu node, xoá Pod | Trình tự dừng, PDB, chiến lược rollout |
| **Không tự nguyện** | Node chết, kernel panic, OOMKill, bị cloud thu hồi spot | Nhiều replica trải nhiều node và zone |

Bài này tập trung vào gián đoạn tự nguyện: chúng xảy ra hằng ngày và hoàn toàn có thể làm sạch.

### 1.4 Khi nào không cần quan tâm sâu

Service nội bộ có client tự retry an toàn (GET idempotent) và chấp nhận vài lỗi lẻ khi deploy: readiness và `maxUnavailable: 0` là đủ. Với API công khai, thanh toán, và mọi request không idempotent, các bước ở bài này là bắt buộc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources), [Chiến lược deploy](deployment-strategies), [Linux và mạng: tín hiệu](linux-network-basics).

- **Mục 2**: thuật ngữ.
- **Mục 3**: trình tự dừng Pod; race giữa gỡ endpoint và SIGTERM; `preStop`; graceful shutdown của Spring Boot; grace period; kết nối giữ lâu; PDB và Eviction API; drain; nâng cấp cluster.
- **Mục 4**: cấu hình chuẩn, request dài, consumer Kafka, PDB và topology spread, quy trình nâng cấp node pool, kiểm chứng bằng tải.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Mặc định / ví dụ |
|---|---|---|
| **Terminating** | Pod có `deletionTimestamp`, đang dừng | Hiện trong `kubectl get pod` |
| **`preStop` hook** | Lệnh hoặc lời gọi chạy **trước** SIGTERM | `sleep 10` |
| **`terminationGracePeriodSeconds`** | Tổng thời gian từ lúc bắt đầu dừng tới SIGKILL (gồm cả preStop) | 30 giây |
| **Graceful shutdown** | Ứng dụng ngừng nhận mới, làm nốt việc đang dở rồi thoát | `server.shutdown=graceful` |
| **EndpointSlice** | Danh sách địa chỉ Pod của Service | Pod terminating bị đánh dấu không ready |
| **PodDisruptionBudget (PDB)** | Giới hạn số Pod bị gián đoạn tự nguyện cùng lúc | `maxUnavailable: 1` |
| **Eviction API** | Cách "lịch sự" để xoá Pod, tôn trọng PDB | Dùng bởi drain, autoscaler |
| **Cordon / drain** | Đánh dấu node không nhận Pod mới / đuổi hết Pod khỏi node | Trước khi bảo trì node |
| **Topology spread** | Rải Pod đều theo node, zone | `maxSkew: 1` |

**Mô hình tư duy:** **dừng Pod là hai cuộc đua chạy song song**: một bên là tin "Pod này sắp đi" lan tới mọi nơi định tuyến traffic (EndpointSlice, kube-proxy trên mọi node, ingress, load balancer), bên kia là process nhận SIGTERM và thoát. Deploy sạch khi bên thứ nhất **luôn về đích trước**; `preStop` là cách cho nó lợi thế xuất phát.

## 3. Cơ chế hoạt động

Mục này đi theo một Pod từ lúc bị yêu cầu dừng tới lúc biến mất, chỉ ra chỗ request bị rơi và cơ chế lấp từng chỗ.

### 3.1 Trình tự dừng Pod

Khi Pod bị xoá (rollout co ReplicaSet cũ, drain, `kubectl delete`):

1. **API server** ghi `deletionTimestamp` và grace period lên Pod. Pod hiện trạng thái `Terminating`.
2. **Song song**, hai nhánh bắt đầu:
   - **Nhánh mạng**: EndpointSlice controller thấy Pod đang dừng, đánh dấu endpoint `ready: false, terminating: true`. Mọi **kube-proxy** (mỗi node một bản) nhận thay đổi qua watch và cập nhật iptables/IPVS. Ingress controller và load balancer của cloud (nếu trỏ thẳng tới IP Pod) cũng cập nhật danh sách đích của chúng, mỗi bên với độ trễ riêng.
   - **Nhánh process**: kubelet trên node của Pod chạy `preStop` (nếu có), xong thì gửi **SIGTERM** tới PID 1 của mỗi container.
3. Hết `terminationGracePeriodSeconds` (tính từ bước 1, **bao gồm** thời gian preStop) mà container chưa thoát: kubelet gửi **SIGKILL**.
4. Container thoát, Pod bị xoá khỏi API server.

Không có gì đảm bảo nhánh mạng xong trước nhánh process. Trên cluster lớn, lan truyền tới mọi kube-proxy và qua load balancer có thể mất vài giây đến hơn mười giây.

### 3.2 Race giữa gỡ endpoint và SIGTERM

Không có `preStop`, ứng dụng nhận SIGTERM gần như ngay lập tức. Spring Boot (hoặc bất kỳ server nào) đóng cổng lắng nghe; trong khi đó vài kube-proxy, ingress hoặc load balancer **vẫn** gửi kết nối mới tới IP của Pod: kết nối bị từ chối, client nhận 502 hoặc 503.

```flow
title: Pod bị dừng: race giữa gỡ endpoint và SIGTERM gây 502, preStop sửa thế nào
actors: API server, kubelet, order-service Pod, Ingress và kube-proxy
API server -> kubelet: Pod có deletionTimestamp | Cùng lúc EndpointSlice controller đánh dấu Pod terminating.
API server -> Ingress và kube-proxy: EndpointSlice cập nhật, lan truyền tới mọi node và ingress (vài giây)
kubelet -> order-service Pod: không preStop: SIGTERM ngay, server đóng cổng lắng nghe
Ingress và kube-proxy -> order-service Pod: vẫn gửi kết nối mới vì chưa nhận cập nhật
order-service Pod -x Ingress và kube-proxy: connection refused: client nhận 502
note kubelet: có preStop sleep 10: SIGTERM chỉ được gửi sau 10 giây
Ingress và kube-proxy -> Ingress và kube-proxy: trong 10 giây đó mọi nơi đã gỡ Pod, không còn request mới
kubelet -> order-service Pod: SIGTERM: Spring Boot graceful shutdown, làm nốt request đang chạy
order-service Pod --> kubelet: thoát với exit code 0 trước khi hết grace period
```

`preStop` không làm gì "thông minh": nó chỉ **trì hoãn SIGTERM** đủ lâu để mọi bên định tuyến biết Pod đã đi. Trong thời gian đó Pod vẫn phục vụ bình thường những request còn tới.

### 3.3 `preStop`: các cách viết

- **`exec: [ "sleep", "10" ]`**: cần binary `sleep` trong image. Image distroless hoặc image chỉ có JRE tối giản có thể không có, hook lỗi và kubelet gửi SIGTERM ngay (lỗi được ghi vào event `FailedPreStopHook`).
- **`sleep: { seconds: 10 }`**: hành động sleep có sẵn của kubelet, không cần binary trong image; có từ Kubernetes 1.29 và bật mặc định từ 1.30.
- **`httpGet`** tới một endpoint của ứng dụng: ứng dụng tự chuyển readiness sang từ chối và chờ; linh hoạt nhưng phức tạp hơn.

Độ dài: đủ cho lan truyền chậm nhất trong hệ thống. Với kube-proxy thuần, 5 giây thường đủ; có load balancer cloud trỏ thẳng tới Pod (chế độ target theo IP) thì cần dài hơn, theo thời gian deregistration và health check của load balancer (bài [Load balancing trên AWS](aws-load-balancing-autoscaling)).

### 3.4 Graceful shutdown của Spring Boot

Khi nhận SIGTERM, JVM chạy shutdown hook; Spring đóng `ApplicationContext` theo pha:

1. `readinessState` chuyển sang `REFUSING_TRAFFIC` (probe readiness trả 503, phòng trường hợp còn nơi chưa gỡ).
2. **Web server** (với `server.shutdown=graceful`, mặc định từ Spring Boot 3.4): ngừng nhận kết nối mới, chờ request đang xử lý hoàn tất, tối đa `spring.lifecycle.timeout-per-shutdown-phase` (mặc định 30 giây).
3. Các `SmartLifecycle` khác dừng theo `phase`: listener container Kafka dừng poll, xử lý nốt lô hiện tại, commit offset, rời group; scheduler ngừng nhận task mới.
4. Bean bị huỷ: pool kết nối HikariCP đóng, client HTTP đóng.
5. JVM thoát với exit code 0 (hoặc 143 nếu process bị kết thúc bởi SIGTERM mà không có shutdown sạch).

Hai điều kiện để chuỗi này chạy: JVM phải **là PID 1 hoặc nhận được tín hiệu** (exec form trong Dockerfile, bài [Linux và mạng](linux-network-basics)), và tổng thời gian phải nằm trong grace period.

### 3.5 Ngân sách thời gian: grace period

Grace period là **một** đồng hồ cho cả quá trình:

```text
terminationGracePeriodSeconds  >=  preStop  +  thời gian shutdown của ứng dụng  +  dự phòng
               45              >=    10     +            30                       +    5
```

- Grace period mặc định 30 giây với preStop 10 giây chỉ còn 20 giây cho ứng dụng, trong khi Spring chờ request tối đa 30 giây: request dài bị SIGKILL cắt.
- Đặt quá dài (300 giây) cho service web làm rollout và drain chậm vô ích, và một Pod treo giữ tài nguyên lâu.
- Request dài hơn ngân sách hợp lý (báo cáo 45 giây) nên chuyển thành **job bất đồng bộ** thay vì kéo dài grace period cho cả service.

### 3.6 Kết nối giữ lâu

Gỡ endpoint chỉ ngăn **kết nối mới**. Kết nối HTTP keep-alive đã mở từ client hoặc proxy tới Pod vẫn được dùng để gửi request mới, kể cả sau khi Pod bị gỡ khỏi Service:

- Khi graceful shutdown, Tomcat ngừng nhận và đóng kết nối rảnh; request tới trên kết nối đang đóng có thể lỗi phía client nếu client không retry.
- **gRPC và HTTP/2**: một kết nối dài mang nhiều request; server nên gửi `GOAWAY` để client chuyển sang kết nối mới một cách có trật tự.
- **WebSocket**: kết nối có thể sống hàng giờ; ứng dụng phải chủ động đóng kèm mã báo client kết nối lại, và client phải có logic kết nối lại với backoff.
- Client nội bộ (RestClient, WebClient) nên có retry cho lỗi kết nối với request idempotent, và giới hạn tuổi kết nối trong pool để không giữ mãi kết nối tới Pod cũ.

### 3.7 PodDisruptionBudget và Eviction API

**PDB** nói: "trong nhóm Pod này, không được gián đoạn tự nguyện quá N cùng lúc":

```yaml
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata: { name: payment-gateway }
spec:
  maxUnavailable: 1
  selector: { matchLabels: { app.kubernetes.io/name: payment-gateway } }
```

Cơ chế:

1. Drain và autoscaler không xoá Pod trực tiếp mà gọi **Eviction API**.
2. API server kiểm tra PDB: nếu đuổi Pod này làm số Pod sẵn sàng thấp hơn mức cho phép, trả **429** và Pod không bị đuổi.
3. Bên gọi chờ và thử lại; khi Pod thay thế (ở node khác) đã Ready, ngân sách trống lại, lần thử sau thành công.

PDB **không** áp dụng cho: rolling update của Deployment (Deployment có `maxUnavailable` riêng), `kubectl delete pod` trực tiếp, node chết. PDB chặn tuyệt đối (`maxUnavailable: 0` hoặc `minAvailable` bằng số replica) làm drain treo vô hạn.

### 3.8 Drain node và nâng cấp cluster

`kubectl drain` = **cordon** (node không nhận Pod mới) + đuổi lần lượt từng Pod qua Eviction API (bỏ qua DaemonSet khi có cờ tương ứng). Pod bị đuổi được ReplicaSet tạo lại ở node khác, đi qua đầy đủ trình tự dừng ở mục 3.1.

```flow
title: Drain node với PDB: Pod bị đuổi dần, không lúc nào dưới số tối thiểu
actors: Người vận hành, API server, payment-gateway Pod A, payment-gateway Pod B
Người vận hành -> API server: kubectl drain node-1 (cordon trước) | Node không nhận Pod mới.
Người vận hành -> API server: Eviction Pod A (node-1)
API server -> API server: PDB maxUnavailable 1: hiện 0 Pod gián đoạn: cho phép
API server -> payment-gateway Pod A: dừng: preStop, SIGTERM, graceful shutdown
Người vận hành -> API server: Eviction Pod B (cũng ở node-1)
API server -x Người vận hành: 429: đuổi B vượt ngân sách PDB | Drain chờ và thử lại.
API server -> API server: Pod A thay thế được tạo ở node-2, Ready: ngân sách trống
Người vận hành -> API server: thử lại Eviction Pod B: cho phép
note payment-gateway Pod B: không có PDB: A và B bị đuổi cùng lúc, thanh toán sập tới khi Pod mới Ready
```

Nâng cấp cluster theo thứ tự: **control plane trước, node sau** (kubelet được phép cũ hơn API server tối đa ba phiên bản minor, không được mới hơn). Node pool thường được nâng bằng cách tạo node mới phiên bản mới (surge) rồi drain node cũ từng node hoặc từng lô. Trước khi nâng: kiểm tra API bị gỡ bỏ ở phiên bản đích mà manifest còn dùng.

### 3.9 Khi Pod biến mất không báo trước

Mọi cơ chế ở trên giả định Pod được **yêu cầu** dừng. Với gián đoạn không tự nguyện, trình tự khác hẳn:

1. **Container bị OOMKill hoặc crash**: kubelet thấy container thoát, Pod chuyển không Ready, endpoint bị gỡ; nhưng request đang xử lý đã mất, và kết nối mới vẫn có thể tới trong vài giây lan truyền.
2. **Node mất liên lạc** (mất điện, mạng): kubelet không còn báo trạng thái. Node controller đợi khoảng 40 giây mới đánh dấu node `NotReady`, sau đó Pod trên node bị gắn taint và chỉ bị đuổi sau thêm `tolerationSeconds` (mặc định 300 giây). Trong thời gian đó endpoint của Pod có thể bị gỡ khi node NotReady, nhưng Pod thay thế chưa được tạo.
3. **StatefulSet** không tự tạo lại Pod trên node khác khi node mất liên lạc (để tránh hai Pod cùng danh tính), cần người hoặc công cụ xác nhận node đã chết.

Vì vậy, ngoài trình tự dừng sạch, cần: đủ replica để mất một node không làm service quá tải; retry phía client với request idempotent; và cân nhắc giảm `tolerationSeconds` cho service không trạng thái cần thay thế nhanh.

## 4. Sử dụng trong thực tế

### 4.1 Cấu hình chuẩn cho service web Spring Boot

```yaml
# Deployment (trích phần liên quan)
spec:
  template:
    spec:
      terminationGracePeriodSeconds: 45
      containers:
        - name: order-service
          lifecycle:
            preStop:
              sleep: { seconds: 10 }        # trì hoãn SIGTERM cho lan truyền endpoint
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: http }
            periodSeconds: 5
```

```yaml
# application.yml
server:
  shutdown: graceful                       # mặc định từ Spring Boot 3.4, ghi rõ cho chắc
spring:
  lifecycle:
    timeout-per-shutdown-phase: 30s
```

```dockerfile
# Dockerfile: exec form để JVM là PID 1 và nhận SIGTERM
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Điểm quyết định:

- Ngân sách: 10 (preStop) + 30 (Spring) + 5 dự phòng = 45 giây.
- Cluster cũ hơn 1.30 dùng `exec: { command: ["sleep", "10"] }` và đảm bảo image có `sleep`; image distroless của ShopNow thêm một binary sleep tĩnh, hoặc dùng `httpGet` tới endpoint tự viết.
- Ghi rõ `server.shutdown: graceful` dù là mặc định: phiên bản Spring Boot cũ hơn 3.4 mặc định là `immediate`.
- Kiểm tra exit code khi Pod dừng: 0 là shutdown sạch; 137 là bị SIGKILL vì hết grace period.

### 4.2 Request dài và công việc bất đồng bộ

`report-service` có request tạo báo cáo 45 giây. Hai lựa chọn:

1. **Kéo dài ngân sách**: grace period 90 giây, timeout shutdown 70 giây. Đơn giản, nhưng rollout 6 Pod chậm hơn nhiều, và request dài vẫn có thể bị cắt khi node chết.
2. **Chuyển sang bất đồng bộ** (lựa chọn của ShopNow): API nhận yêu cầu, ghi job vào bảng hoặc topic, trả `202 Accepted` kèm id; worker xử lý và lưu kết quả; client hỏi trạng thái hoặc nhận thông báo.

Với worker:

- Job có trạng thái trong database (`PENDING`, `RUNNING`, `DONE`) và **thời hạn thuê** (lease): worker bị dừng giữa chừng thì job hết hạn thuê và worker khác nhận lại.
- Xử lý idempotent theo id job để chạy lại không tạo báo cáo trùng.
- Khi nhận SIGTERM, worker ngừng nhận job mới, làm nốt job hiện tại nếu còn trong ngân sách, nếu không thì trả job về hàng đợi.

### 4.3 Consumer Kafka khi deploy

```yaml
spring:
  kafka:
    consumer:
      properties:
        partition.assignment.strategy: org.apache.kafka.clients.consumer.CooperativeStickyAssignor
        group.instance.id: ${HOSTNAME}      # static membership: tên Pod ổn định với StatefulSet
    listener:
      ack-mode: record
```

Trình tự khi Pod consumer nhận SIGTERM: listener container dừng poll, xử lý nốt record đang dở, commit offset, rời group (hoặc giữ chỗ trong `session.timeout.ms` với static membership). Các điểm cần đúng:

- Thời gian xử lý một lô tối đa phải nằm trong ngân sách shutdown, nếu không offset không được commit và lô bị xử lý lại (xử lý phải idempotent dù sao đi nữa).
- Cooperative rebalancing để mỗi Pod rời group chỉ làm di chuyển partition của nó, không dừng cả group.
- Consumer không phục vụ HTTP nên không cần `preStop` sleep cho lan truyền endpoint; đặt grace period theo thời gian xử lý lô.
- Chi tiết rebalance ở bài [Rebalance consumer Kafka](kafka-consumer-rebalancing).

### 4.4 PDB và topology spread cho mỗi service

```yaml
apiVersion: policy/v1
kind: PodDisruptionBudget
metadata: { name: order-service, namespace: shopnow }
spec:
  maxUnavailable: 1                     # dùng maxUnavailable để không chặn khi scale nhỏ
  unhealthyPodEvictionPolicy: AlwaysAllow   # Pod không Ready không giữ ngân sách, drain không bị kẹt
  selector: { matchLabels: { app.kubernetes.io/name: order-service } }
---
# Trong template của Deployment
topologySpreadConstraints:
  - maxSkew: 1
    topologyKey: topology.kubernetes.io/zone
    whenUnsatisfiable: ScheduleAnyway
    labelSelector: { matchLabels: { app.kubernetes.io/name: order-service } }
  - maxSkew: 1
    topologyKey: kubernetes.io/hostname
    whenUnsatisfiable: ScheduleAnyway
    labelSelector: { matchLabels: { app.kubernetes.io/name: order-service } }
```

Quy tắc ShopNow:

- Mọi service có từ 2 replica trở lên có PDB; mặc định `maxUnavailable: 1`, service lớn dùng phần trăm (`maxUnavailable: 20%`).
- Không bao giờ `maxUnavailable: 0` hay `minAvailable` bằng số replica; chính sách admission từ chối.
- `unhealthyPodEvictionPolicy: AlwaysAllow` để Pod đang CrashLoopBackOff không giữ PDB và làm drain kẹt.
- Topology spread theo zone và node: hai Pod của `payment-gateway` không nằm chung node, drain một node chỉ chạm tối đa một Pod.
- Service một replica: PDB không cứu được; hoặc tăng lên 2, hoặc chấp nhận gián đoạn khi drain.

### 4.5 Quy trình nâng cấp node pool

Runbook của ShopNow cho nâng cấp phiên bản Kubernetes:

1. **Chuẩn bị**: đọc ghi chú phát hành, quét manifest tìm API bị gỡ (công cụ như `kubent` hoặc `pluto`), nâng các addon (CNI, ingress, Argo CD) lên phiên bản tương thích.
2. **Staging trước** một tuần.
3. **Control plane** production (dịch vụ quản lý thường làm không gián đoạn).
4. **Node pool**: tạo node phiên bản mới với số lượng surge (ví dụ thêm 20%); drain node cũ **từng node một**, chờ mọi Pod của node đó Ready ở nơi khác rồi mới đi tiếp.

```bash
for n in $(kubectl get nodes -l pool=general,version=old -o name); do
  kubectl drain "$n" --ignore-daemonsets --delete-emptydir-data --timeout=15m || break
  kubectl wait --for=condition=Ready pod -l tier=critical -A --timeout=10m
done
```

5. **Theo dõi** tỉ lệ lỗi và độ trễ trong suốt quá trình; dừng ngay khi có bất thường (vòng lặp `break` khi drain lỗi).
6. **Dọn**: xoá node cũ khi đã trống; ghi lại thời gian và sự cố để cải tiến lần sau.

Dịch vụ Kubernetes quản lý (EKS, GKE, AKS) tự động hoá bước 4 với tham số surge và tôn trọng PDB; vẫn cần PDB đúng, nếu không chúng hoặc bị kẹt, hoặc sau một thời gian chờ thì ép đuổi.

### 4.6 Kiểm chứng bằng tải

Không có cách nào chứng minh "không lỗi" bằng đọc cấu hình. ShopNow chạy bài kiểm tra này trên staging mỗi khi đổi template:

```bash
# Tải đều 200 request/giây trong 5 phút (k6, vegeta...) và trong lúc đó:
kubectl -n shopnow rollout restart deploy/order-service
kubectl -n shopnow rollout status deploy/order-service
# Sau đó drain một node đang chạy order-service
kubectl drain node-3 --ignore-daemonsets --delete-emptydir-data
```

Tiêu chí đạt: **0** lỗi 5xx ở phía client tải, **0** lỗi kết nối, p99 không tăng quá 20%. Ghi lại kết quả trước và sau khi thêm `preStop`: ở ShopNow, từ 61 lỗi xuống 0 cho mỗi lần rollout.

### 4.7 Ứng dụng không phải Spring Boot

Cùng nguyên tắc cho mọi stack:

- **Node.js**: tự lắng nghe `SIGTERM`, gọi `server.close()`, chờ kết nối đang mở, đặt hạn chờ.
- **NGINX làm sidecar hoặc proxy**: `nginx -s quit` (dừng êm) trong `preStop` thay vì để SIGTERM (dừng nhanh).
- **Sidecar** (service mesh proxy): phải dừng **sau** container ứng dụng; từ Kubernetes 1.29 sidecar khai báo dạng init container `restartPolicy: Always` được dừng sau container chính.

### 4.8 Rollout StatefulSet và service có trạng thái

StatefulSet (Kafka, Elasticsearch, Redis tự vận hành, hoặc consumer cần danh tính ổn định) cập nhật **từng Pod một theo thứ tự ngược** (từ số lớn nhất về 0), chỉ đi tiếp khi Pod vừa cập nhật Ready. Các điểm cần cấu hình thêm:

- **Readiness phản ánh đúng trạng thái cụm**: broker Kafka chỉ nên Ready khi đã bắt kịp replica (không còn partition under-replicated do nó), nếu không rollout dừng broker tiếp theo khi broker trước chưa đồng bộ xong và cụm mất ISR.
- **`partition` trong `rollingUpdate`**: chỉ cập nhật các Pod có số thứ tự từ `partition` trở lên, dùng để thử phiên bản mới trên một Pod (canary thủ công) trước khi hạ `partition` về 0.
- **PDB `maxUnavailable: 1`** để drain không dừng hai thành viên cụm cùng lúc.
- **Grace period dài hơn** cho dịch vụ cần chuyển leader hoặc ghi dữ liệu xuống đĩa khi dừng (broker Kafka chuyển leadership có kiểm soát trước khi thoát).
- **Operator** (Strimzi cho Kafka, ECK cho Elasticsearch) thường tự xử lý thứ tự và kiểm tra sức khoẻ cụm trong rollout; khi có operator, để operator làm thay vì tự viết.

Với database quan trọng, ShopNow dùng dịch vụ quản lý thay vì chạy trên Kubernetes; StatefulSet chỉ dùng cho thành phần có operator trưởng thành.

### 4.9 Danh sách kiểm tra cho mỗi service mới

Template service của ShopNow đã có sẵn những mục dưới, review chỉ cần xác nhận không ai bỏ đi:

1. Dockerfile exec form; ứng dụng là PID 1 hoặc có init nhỏ chuyển tiếp tín hiệu.
2. Readiness probe riêng với liveness; readiness chuyển sang từ chối khi shutdown.
3. `preStop` sleep phù hợp với đường vào (5–10 giây; dài hơn nếu load balancer trỏ thẳng tới Pod).
4. Graceful shutdown bật; `terminationGracePeriodSeconds` khớp ngân sách và được ghi trong comment.
5. Ít nhất 2 replica, PDB `maxUnavailable: 1`, topology spread theo node và zone.
6. Rolling update `maxUnavailable: 0`, `minReadySeconds` vài giây.
7. Request vượt 30 giây được thiết kế bất đồng bộ.
8. Consumer: cooperative rebalancing, xử lý idempotent, thời gian xử lý lô nằm trong ngân sách shutdown.
9. Client nội bộ có retry cho lỗi kết nối với request idempotent và giới hạn tuổi kết nối.
10. Bài kiểm tra tải khi rollout và drain đã chạy ít nhất một lần trên staging.

### 4.10 Load balancer trỏ thẳng tới Pod

Khi load balancer của cloud gửi traffic thẳng tới IP Pod (không qua kube-proxy), có thêm hai khoảng hở cần đóng:

- **Khi Pod mới khởi động**: Pod Ready trong Kubernetes nhưng load balancer chưa đăng ký xong và chưa health check đạt. Nếu rollout dừng Pod cũ ngay, có lúc số đích khoẻ trên load balancer thấp hơn mong đợi. Cách sửa là **Pod readiness gate**: controller của load balancer thêm điều kiện vào Pod, Pod chỉ được coi là Ready khi đích đã khoẻ trên load balancer; rolling update tự chờ điều kiện này.
- **Khi Pod dừng**: load balancer cần thời gian deregistration (connection draining) để ngừng gửi request mới và chờ request đang chạy. `preStop` phải dài hơn khoảng thời gian load balancer cần để thực sự ngừng gửi request mới, và thời gian deregistration của load balancer không nên dài hơn grace period của Pod.

ShopNow ghi các giá trị này cùng nhau trong một bảng của template (preStop, grace period, deregistration delay) để khi đổi một số, người review nhìn thấy cả ba.

## 5. Bẫy thường gặp và sự cố

### 5.1 502 mỗi lần deploy dù có readiness

- **Triệu chứng:** vài chục lỗi 502 ở load balancer cho mỗi Pod bị dừng; lỗi trùng thời điểm Pod Terminating.
- **Nguyên nhân gốc:** SIGTERM tới trước khi ingress, kube-proxy, load balancer gỡ Pod.
- **Khắc phục ngay:** thêm `preStop` sleep; tăng grace period tương ứng.
- **Phòng ngừa:** template chuẩn có preStop; bài kiểm tra tải khi đổi template.

### 5.2 preStop không chạy vì image không có `sleep`

- **Triệu chứng:** đã thêm preStop nhưng 502 vẫn còn; event `FailedPreStopHook`.
- **Nguyên nhân gốc:** image distroless không có binary `sleep`; hook lỗi và SIGTERM gửi ngay.
- **Khắc phục ngay:** dùng hành động `sleep` có sẵn của kubelet (1.30+).
- **Phòng ngừa:** cảnh báo trên event `FailedPreStopHook`; kiểm tra template trên đúng image production.

### 5.3 Request bị cắt vì hết grace period

- **Triệu chứng:** Pod dừng với exit code 137; log không có dòng shutdown hoàn tất; client nhận lỗi giữa chừng.
- **Nguyên nhân gốc:** preStop + thời gian chờ của Spring vượt `terminationGracePeriodSeconds`.
- **Khắc phục ngay:** tăng grace period cho khớp ngân sách.
- **Phòng ngừa:** kiểm tra ngân sách trong review; chuyển request dài sang bất đồng bộ.

### 5.4 Drain treo vô hạn

- **Triệu chứng:** nâng cấp node pool đứng nhiều giờ; drain lặp lại thông báo không thể đuổi Pod vì vi phạm disruption budget.
- **Nguyên nhân gốc:** PDB `minAvailable` bằng số replica; hoặc Pod của PDB đang CrashLoopBackOff nên không bao giờ đủ số Pod sẵn sàng.
- **Khắc phục ngay:** sửa PDB, hoặc tăng replica tạm thời.
- **Phòng ngừa:** chính sách admission cấm PDB chặn tuyệt đối; `unhealthyPodEvictionPolicy: AlwaysAllow`.

### 5.5 Mọi Pod cùng nằm trên một node

- **Triệu chứng:** drain một node làm một service mất toàn bộ Pod dù có PDB (Pod thay thế không kịp Ready) hoặc node chết làm service sập.
- **Nguyên nhân gốc:** scheduler xếp Pod theo tài nguyên, không tự rải nếu không được yêu cầu.
- **Khắc phục ngay:** khởi động lại cuốn chiếu sau khi thêm ràng buộc.
- **Phòng ngừa:** topology spread theo node và zone trong template chuẩn.

:::pitfall Nghĩ rằng PDB bảo vệ cả khi deploy
PDB chỉ ràng buộc Eviction API. Rolling update dùng `maxUnavailable` của Deployment; xoá Pod trực tiếp hay node chết đều bỏ qua PDB. Một service có PDB đẹp vẫn sập khi rollout với `maxUnavailable: 50%` hoặc khi mọi Pod nằm trên một node chết.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| preStop sleep cố định | Đơn giản, hiệu quả | Mỗi Pod dừng chậm thêm vài giây | Mọi service HTTP |
| preStop gọi endpoint ứng dụng | Kiểm soát tinh hơn | Phải viết và test logic | Cần đóng kết nối dài có trật tự |
| Grace period dài | Request dài không bị cắt | Rollout và drain chậm | Worker xử lý lô lớn |
| Chuyển request dài sang bất đồng bộ | Deploy nhanh, chịu được node chết | Thêm hàng đợi, trạng thái | Request vượt vài chục giây |
| PDB `maxUnavailable: 1` | Drain an toàn, không kẹt | Drain chậm với service lớn | Mặc định |
| PDB theo phần trăm | Drain nhanh hơn cho service lớn | Nhiều Pod gián đoạn cùng lúc | Service nhiều replica |

## 7. Vận hành production

- **Chỉ số theo dõi khi deploy**: lỗi 5xx ở load balancer (không chỉ ở ứng dụng, vì 502 không bao giờ tới ứng dụng), lỗi kết nối phía client, exit code của container bị dừng (137 là dấu hiệu hết grace period).
- **Cảnh báo**: event `FailedPreStopHook`; Pod ở `Terminating` quá 2 lần grace period (thường là finalizer hoặc node mất liên lạc); drain chạy quá thời gian dự kiến.
- **Chính sách admission**: bắt buộc preStop và PDB cho Deployment có nhãn `tier: web` ở production; cấm PDB chặn tuyệt đối; bắt buộc topology spread.
- **Lịch bảo trì**: nâng cấp node pool trong giờ thấp điểm, không trùng đợt khuyến mãi; thông báo cho đội có service một replica.
- **Kiểm thử định kỳ**: game day mỗi quý drain ngẫu nhiên một node production giờ thấp điểm, kiểm tra không có lỗi người dùng.
- **Spot và node bị thu hồi**: cloud báo trước khoảng hai phút (tuỳ nhà cung cấp); dùng bộ xử lý sự kiện thu hồi (Karpenter, node termination handler) để cordon và drain đúng quy trình thay vì để node biến mất.
- **Ghi nhận**: mỗi sự cố liên quan tới dừng Pod được thêm vào bài kiểm tra tải tự động ở mục 4.6.

## 8. Góc phỏng vấn

:::interview "Graceful shutdown Spring Boot trên Kubernetes: vì sao deploy vẫn gây lỗi 502 và sửa thế nào?"
Khi Pod bị xoá, Kubernetes làm song song hai việc: gỡ Pod khỏi EndpointSlice (lan tới kube-proxy trên mọi node, ingress, load balancer, mất vài giây) và để kubelet gửi SIGTERM. Nếu SIGTERM tới trước, ứng dụng đóng cổng trong khi vẫn có nơi gửi kết nối mới: 502. Sửa: preStop sleep 5–10 giây để trì hoãn SIGTERM; bật graceful shutdown của Spring Boot (ngừng nhận mới, chờ request đang chạy, readiness chuyển sang từ chối); đảm bảo JVM nhận được SIGTERM (exec form); terminationGracePeriodSeconds lớn hơn preStop cộng thời gian shutdown, nếu không SIGKILL cắt request. Kiểm chứng bằng rollout dưới tải với tiêu chí 0 lỗi.
:::

:::interview "PodDisruptionBudget là gì? Drain node và nâng cấp cluster không gián đoạn ra sao?"
PDB giới hạn số Pod của một nhóm bị gián đoạn tự nguyện cùng lúc; drain và autoscaler đuổi Pod qua Eviction API, API server trả 429 nếu vượt ngân sách, bên gọi chờ Pod thay thế Ready rồi thử lại. PDB không áp dụng cho rolling update hay node chết. Dùng maxUnavailable 1 hoặc phần trăm, không bao giờ chặn tuyệt đối, unhealthyPodEvictionPolicy AlwaysAllow để Pod lỗi không làm kẹt drain, kết hợp topology spread theo node và zone. Nâng cấp: control plane trước, node sau; tạo node mới, drain node cũ từng cái, theo dõi lỗi; kiểm tra API bị gỡ trước khi nâng.
:::

## Key takeaways

- Gỡ endpoint và SIGTERM chạy song song; preStop trì hoãn SIGTERM để mọi nơi định tuyến kịp gỡ Pod.
- Graceful shutdown cần JVM nhận SIGTERM, `server.shutdown=graceful` và grace period lớn hơn preStop cộng thời gian shutdown.
- Request dài nên thành job bất đồng bộ có lease và idempotent thay vì kéo dài grace period.
- PDB chỉ ràng buộc Eviction API; dùng maxUnavailable, không chặn tuyệt đối, kèm topology spread.
- Nâng cấp cluster: control plane trước, node sau, drain từng node, kiểm chứng bằng tải.
