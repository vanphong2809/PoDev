---
id: art-kubernetes-production-incidents
slug: kubernetes-production-incidents
title: "Sự cố Kubernetes trên production: mười post-mortem và cách điều tra"
summary: "Post-mortem sự cố Kubernetes thường gặp: OOMKilled, CrashLoopBackOff, CPU throttling, liveness gây restart dây chuyền, Pod pending, ImagePullBackOff, DNS chậm, node pressure, cạn kết nối database."
topic: devops
subtopic: "Chuyên gia"
level: expert
readTimeMin: 31
tags: [kubernetes, incident, postmortem, oomkilled, crashloopbackoff, dns, troubleshooting]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-32, q-devops-33]
relatedArticles: [linux-network-basics, docker-java-images, kubernetes-config-probes-resources, kubernetes-zero-downtime, kubernetes-autoscaling, kubernetes-security, sre-slo-incident, platform-engineering]
---

Phần lớn sự cố Kubernetes không phải lỗi của Kubernetes. Chúng là kết quả của những cấu hình hợp lệ nhưng sai trong bối cảnh: một limit bộ nhớ không tính phần ngoài heap của JVM, một liveness probe gọi database, một `ndots: 5` mặc định nhân mỗi lần gọi API bên ngoài thành mười truy vấn DNS. Kubernetes làm đúng những gì được bảo, ở quy mô lớn và tự động, nên một lựa chọn sai được khuếch đại ra mọi Pod cùng lúc. Bài này gom các mẫu cơ chế đằng sau sự cố, trình bày mười post-mortem từ ShopNow theo cùng một khuôn (tác động, dòng thời gian, nguyên nhân, phòng ngừa), và bộ công cụ điều tra từng bước khi một Pod không chạy như mong đợi.

## 1. Tổng quan: sự cố Kubernetes production là gì và tại sao cần học từ chúng

Mục này trả lời: sự cố Kubernetes khác sự cố ứng dụng thường ở đâu, và học từ post-mortem để làm gì.

### 1.1 Vấn đề cần giải quyết

Sau hai năm chạy Kubernetes, **ShopNow** thống kê 41 sự cố mức SEV-2 trở lên. Phân loại nguyên nhân:

- 14 liên quan tài nguyên: OOMKilled, CPU throttling, node thiếu bộ nhớ hoặc đĩa.
- 9 liên quan probe và vòng đời Pod: restart dây chuyền, lỗi khi dừng Pod.
- 7 liên quan mạng và DNS.
- 6 liên quan deploy: image không kéo được, cấu hình sai, cạn kết nối database.
- 5 khác: quota, chứng chỉ hết hạn, nâng cấp cluster.

Điểm chung: phần lớn được phát hiện qua triệu chứng người dùng (lỗi, chậm), sau đó mất trung bình 40 phút để đi từ triệu chứng tới nguyên nhân, trong khi bản sửa thường chỉ mất vài phút. Thời gian nằm ở **điều tra**.

### 1.2 Post-mortem là gì

Bản phân tích sau sự cố theo khuôn: tác động, dòng thời gian, nguyên nhân và yếu tố góp phần, phòng ngừa; không đổ lỗi (bài [SRE và xử lý sự cố](sre-slo-incident)). Đọc post-mortem của người khác là cách rẻ nhất để có kinh nghiệm xử lý sự cố mà không phải tự trải qua.

Hình dung báo cáo tai nạn hàng không: mỗi báo cáo không nhằm tìm phi công có lỗi, mà tìm chuỗi điều kiện cho phép tai nạn xảy ra, rồi thay đổi quy trình, thiết bị, đào tạo để chuỗi đó không lặp lại. Phi công khác đọc báo cáo để nhận ra dấu hiệu sớm.

### 1.3 Dùng để làm gì

- Nhận ra mẫu sự cố từ triệu chứng đầu tiên thay vì điều tra từ đầu.
- Biết công cụ nào trả lời câu hỏi nào: `describe`, event, `logs --previous`, metric.
- Thiết kế cấu hình mặc định (template, chính sách) chặn sẵn các mẫu đã biết.
- Trả lời câu hỏi phỏng vấn "kể một sự cố bạn đã xử lý" với chiều sâu.

### 1.4 Khi nào cần đọc bài này

Khi đã quen các khái niệm ở bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources), [Deploy không lỗi](kubernetes-zero-downtime) và [Autoscaling](kubernetes-autoscaling); bài này giả định đã biết cơ chế và tập trung vào chỗ chúng hỏng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Deploy không lỗi](kubernetes-zero-downtime), [Autoscaling](kubernetes-autoscaling), [SRE và xử lý sự cố](sre-slo-incident).

- **Mục 2**: thuật ngữ, trạng thái và exit code.
- **Mục 3**: các mẫu cơ chế: khuếch đại do đồng loạt, giới hạn cứng không báo trước, vòng phản hồi dương, nhiễu cấp node, độ trễ cộng dồn, cấu hình mặc định vô hình; quy trình điều tra theo tầng.
- **Mục 4**: mười post-mortem.
- **Mục 5–6**: sai lầm khi xử lý sự cố; so sánh công cụ.
- **Mục 7**: checklist trước khi lên production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ / trạng thái | Ý nghĩa | Xem ở đâu |
|---|---|---|
| **OOMKilled** | Container vượt limit bộ nhớ, kernel giết | `lastState.terminated.reason` |
| **CrashLoopBackOff** | Container thoát liên tục, kubelet chờ tăng dần (tối đa 5 phút) trước khi khởi động lại | `kubectl get pod` |
| **ImagePullBackOff / ErrImagePull** | Không kéo được image | Event của Pod |
| **Pending** | Chưa được xếp lên node | Event `FailedScheduling` |
| **Evicted** | Bị kubelet đuổi do node thiếu tài nguyên | `status.reason` |
| **Exit code 137** | Bị SIGKILL (OOM hoặc hết grace period) | `lastState.terminated.exitCode` |
| **Exit code 143** | Thoát do SIGTERM | Như trên |
| **Exit code 1** | Lỗi của ứng dụng | Log `--previous` |
| **CPU throttling** | Hết quota CFS trong chu kỳ | `container_cpu_cfs_throttled_periods_total` |
| **Node condition** | `MemoryPressure`, `DiskPressure`, `PIDPressure`, `Ready` | `kubectl describe node` |
| **Ephemeral container** | Container gắn tạm vào Pod để điều tra | `kubectl debug` |

**Mô hình tư duy:** **mỗi sự cố Kubernetes là một câu chuyện ở một trong bốn tầng: ứng dụng, container, Pod và node, cluster**. Triệu chứng xuất hiện ở tầng trên (lỗi request), nguyên nhân thường nằm ở tầng dưới (limit, node, DNS). Điều tra hiệu quả là đi xuống từng tầng với đúng một câu hỏi cho mỗi tầng, thay vì nhìn khắp nơi cùng lúc.

## 3. Cơ chế hoạt động

Mục này không giải thích lại từng tính năng mà gom các **mẫu cơ chế** lặp lại trong sự cố. Nhận ra mẫu là bước đầu tiên để rút ngắn điều tra.

### 3.1 Khuếch đại do đồng loạt

Kubernetes áp cùng một cấu hình cho mọi replica. Một điều kiện kích hoạt lỗi ở một Pod thì gần như chắc chắn kích hoạt ở **mọi** Pod cùng lúc:

- Liveness probe phụ thuộc database: database chậm, **mọi** Pod lỗi probe trong cùng 30 giây, mọi Pod restart cùng lúc.
- Limit bộ nhớ hơi thấp: cùng một loại request lớn làm **mọi** Pod OOMKilled lần lượt khi load balancer chuyển request sang Pod còn sống.
- Một bản ghi DNS sai, một chứng chỉ hết hạn, một ConfigMap lỗi: chạm mọi Pod.

Hệ quả: tính dư thừa (nhiều replica) **không** bảo vệ trước lỗi đồng loạt; chỉ cấu hình đúng và thay đổi từng phần (canary) mới bảo vệ.

### 3.2 Giới hạn cứng không báo trước

Nhiều giới hạn trong Kubernetes không suy giảm từ từ mà cắt ngay:

- **Limit bộ nhớ**: không có cảnh báo, không có `OutOfMemoryError`; process bị SIGKILL. Log cuối cùng thường không có gì bất thường.
- **Grace period**: hết là SIGKILL, request đang chạy bị cắt.
- **ResourceQuota**: Pod mới bị từ chối tạo, lỗi chỉ hiện ở event của ReplicaSet.
- **Ngưỡng eviction của node**: chạm là kubelet bắt đầu đuổi Pod.
- **Số kết nối tối đa của database**: vượt là lỗi ngay cho kết nối mới.

Hệ quả: theo dõi **khoảng cách tới giới hạn** (bộ nhớ dùng so với limit, quota đã dùng, kết nối so với tối đa), không chờ giới hạn bị chạm.

### 3.3 Vòng phản hồi dương

Cơ chế tự phục hồi có thể biến sự cố nhỏ thành lớn:

1. Một số Pod restart (vì OOM hoặc liveness).
2. Ít Pod hơn gánh cùng lượng traffic, tải mỗi Pod tăng.
3. Pod còn lại chậm hơn, probe thất bại hoặc bộ nhớ tăng, chúng cũng restart.
4. Pod khởi động lại tốn CPU (JVM), chậm, tiếp tục lỗi probe.
5. Toàn bộ service ở trạng thái khởi động liên tục, không bao giờ ổn định.

Tương tự: HPA thêm Pod, Pod mới mở kết nối database, database chậm thêm, Pod chậm thêm, HPA thêm Pod. Phá vòng phản hồi thường cần **giảm** thứ gì đó (tải, số Pod, độ nhạy probe), trái với phản xạ "thêm tài nguyên".

### 3.4 Nhiễu cấp node

Pod trên cùng node chia sẻ: CPU ngoài requests, băng thông mạng và đĩa, bảng conntrack, PID, inode, page cache. Một Pod "hàng xóm ồn ào" làm hỏng Pod khác trên cùng node:

- Pod BestEffort ăn bộ nhớ làm node `MemoryPressure`, kubelet đuổi Pod khác.
- Pod ghi log ồ ạt làm đầy đĩa node, `DiskPressure`, đuổi Pod và ngừng kéo image.
- Pod tạo hàng chục nghìn kết nối ngắn làm đầy bảng conntrack, gói tin của mọi Pod trên node bị bỏ.

Dấu hiệu nhận biết: sự cố tập trung theo **node**, không theo service. Câu hỏi đầu tiên khi nhiều service cùng lỗi: chúng có chung node không?

### 3.5 CPU throttling: độ trễ cộng dồn

Cơ chế ở bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources): quota CFS tính trên tổng các luồng trong mỗi chu kỳ 100 ms. Điều làm nó thành sự cố khó điều tra là **mọi chỉ số trung bình đều trông bình thường**:

```flow
title: CPU throttling: quota CFS hết giữa chu kỳ, request chờ, p99 tăng dù CPU trung bình thấp
actors: Request, JVM 16 luồng, Kernel CFS, Dashboard
Request -> JVM 16 luồng: 20h cao điểm, nhiều request cùng lúc
JVM 16 luồng -> Kernel CFS: 16 luồng chạy song song: quota 100 ms (limit 1 CPU) hết sau khoảng 6 ms | Gồm cả luồng GC và JIT.
Kernel CFS -> JVM 16 luồng: throttle: mọi luồng dừng 94 ms còn lại của chu kỳ
Request -> Request: request đang xử lý bị treo giữa chừng, cộng dồn qua nhiều chu kỳ
JVM 16 luồng --> Request: phản hồi sau 900 ms thay vì 80 ms
Dashboard -> Dashboard: CPU trung bình 1 phút: 0,4 CPU (40% limit): trông bình thường
Dashboard -> Dashboard: tỉ lệ chu kỳ bị throttle: 68% | Chỉ số này mới lộ vấn đề.
note Kernel CFS: GC stop-the-world bị throttle giữa chừng: pause kéo dài gấp nhiều lần, probe timeout theo
```

Hệ quả thứ cấp: GC pause dài, liveness timeout, restart, rồi vòng phản hồi ở mục 3.3.

### 3.6 Cấu hình mặc định vô hình

Những giá trị không ai viết ra nhưng quyết định hành vi:

- **`ndots: 5`** trong `/etc/resolv.conf` của Pod: tên có ít hơn 5 dấu chấm được thử với từng search domain trước (`namespace.svc.cluster.local`, `svc.cluster.local`, `cluster.local`, cộng các domain của node) rồi mới tới tên thật. Gọi `api.payment-provider.com` (2 dấu chấm) sinh 4–5 lần thử, mỗi lần cả bản ghi A và AAAA: khoảng 8–10 truy vấn cho một lần phân giải.
- **`terminationGracePeriodSeconds: 30`**, **`timeoutSeconds: 1`** của probe, **`failureThreshold: 3`**.
- **Pool HikariCP**: `minimumIdle` mặc định bằng `maximumPoolSize` (10), nghĩa là mỗi Pod mở đủ 10 kết nối ngay khi khởi động.
- **Bộ nhớ đệm DNS của JVM**: thời gian giữ kết quả phân giải thành công phụ thuộc cấu hình bảo mật của JVM; giữ quá lâu thì không theo kịp thay đổi IP, quá ngắn thì tăng tải DNS.
- **`revisionHistoryLimit`**, `progressDeadlineSeconds`, `imagePullPolicy` theo tag.

Template chuẩn của ShopNow ghi rõ mọi giá trị này kèm comment, kể cả khi trùng mặc định, để người review thấy chúng.

### 3.7 Chuỗi sự kiện kéo dài, sự cố đột ngột

Nhiều sự cố có nguyên nhân tích tụ hàng tuần và biểu hiện trong vài phút:

- Bộ nhớ ngoài heap tăng chậm (rò rỉ thread, buffer) tới khi chạm limit vào một ngày cao điểm.
- Log trên node tích tụ tới ngưỡng `DiskPressure`.
- Image cũ trên node không được dọn, ổ đĩa image đầy dần.
- Chứng chỉ nội bộ hết hạn sau đúng một năm.
- Số service tăng dần tới khi bảng conntrack hoặc giới hạn IP của subnet bị chạm.

Phòng ngừa bằng cảnh báo **xu hướng** (dự báo chạm giới hạn trong N giờ hoặc ngày), không chỉ ngưỡng tức thời.

### 3.8 Quy trình điều tra theo tầng

Câu hỏi cho từng tầng, theo thứ tự:

1. **Ứng dụng**: lỗi gì, từ lúc nào, tất cả hay một phần Pod, có trùng thời điểm deploy hay thay đổi nào không?
2. **Container**: container có đang chạy không, restart bao nhiêu lần, exit code và lý do lần chết trước là gì?
3. **Pod và node**: Pod nằm trên node nào, các Pod lỗi có chung node không, node có condition bất thường không?
4. **Cluster**: có event bất thường toàn cluster không (scheduler, autoscaler, DNS, API server), quota, thay đổi của nền tảng?

```bash
# Tầng 2: container
kubectl -n shopnow get pod -l app.kubernetes.io/name=order-service -o wide
kubectl -n shopnow describe pod <pod> | sed -n '/Last State/,/Ready/p'
kubectl -n shopnow logs <pod> --previous --tail=100
# Tầng 3: node
kubectl get pod -A -o wide --field-selector spec.nodeName=<node> | head -40
kubectl describe node <node> | sed -n '/Conditions/,/Events/p'
# Tầng 4: cluster
kubectl get events -A --sort-by=.lastTimestamp | tail -40
```

Mỗi tầng loại trừ một nhóm nguyên nhân. Đi đúng thứ tự thường tới nguyên nhân trong vài phút; nhảy thẳng vào giả thuyết ("chắc là database") thường tốn hàng giờ.

Một câu hỏi xuyên suốt mọi tầng: **cái gì đã thay đổi?** Deploy, cấu hình, nâng cấp node, thay đổi của nền tảng, lượng traffic, hay dữ liệu đầu vào (một khách hàng lớn, một file nhập khẩu bất thường). Dòng thời gian thay đổi của cả cluster (Argo CD, Terraform, autoscaler) đặt cạnh đồ thị lỗi thường chỉ ra nghi phạm trong vài giây; vì vậy ShopNow vẽ annotation của mọi thay đổi lên dashboard chuẩn.

### 3.9 Đọc trạng thái Pod cho đúng

Nhiều phút điều tra bị mất vì đọc nhầm trạng thái:

- Cột `STATUS` của `kubectl get pod` là **tóm tắt**, không phải trạng thái thật. `Running` chỉ nghĩa là ít nhất một container đang chạy; Pod có thể `Running` mà không `Ready` (cột `READY` là `0/1`), và không nhận traffic.
- `CrashLoopBackOff` không phải nguyên nhân mà là **trạng thái chờ** giữa các lần khởi động lại. Nguyên nhân nằm ở `lastState.terminated` (lý do, exit code, thời điểm) và log của lần chạy trước.
- `Terminating` kéo dài thường không phải do ứng dụng: Pod có finalizer chưa được xử lý, hoặc node chứa Pod đã mất liên lạc nên kubelet không xác nhận được việc dừng.
- `Evicted` để lại Pod ở trạng thái `Failed` (không bị xoá ngay); số lượng lớn Pod Evicted cũ là dấu vết của áp lực node trước đó.
- `restartCount` cộng dồn suốt đời Pod: 30 restart có thể đã xảy ra tuần trước; luôn xem thời điểm của lần chết cuối.
- Event là nguồn thông tin tốt nhất cho Pending, kéo image, probe lỗi, nhưng mặc định chỉ được giữ khoảng một giờ: sự cố đêm qua không còn event sáng nay, trừ khi event được đẩy vào log tập trung.

Quy tắc nhỏ ở ShopNow: mọi câu trong kênh sự cố về trạng thái Pod phải kèm nguồn ("theo lastState của Pod X lúc 10:04"), để tránh truyền nhau những kết luận từ cột STATUS.

### 3.10 Vì sao sự cố Kubernetes được phát hiện muộn

Phân tích 41 sự cố của ShopNow cho thấy thời gian từ lúc bắt đầu tới lúc có người biết trung bình 18 phút, với ba lý do lặp lại:

1. **Tự phục hồi che giấu**: restart và reschedule làm service "trông vẫn chạy"; chỉ khi lỗi đồng loạt mới thấy. Cảnh báo theo SLO bắt được tác động, nhưng cảnh báo theo restart và OOMKilled bắt được sớm hơn nhiều ngày.
2. **Chỉ số trung bình**: CPU trung bình, độ trễ trung bình, bộ nhớ trung bình theo service che giấu Pod lỗi, node lỗi, chu kỳ bị throttle. Dashboard nên có phân vị và phân tách theo Pod và node.
3. **Ranh giới trách nhiệm**: đội ứng dụng nhìn ứng dụng, đội nền tảng nhìn node; sự cố nằm ở giữa (DNS, conntrack, quota) không ai nhìn. Dashboard chuẩn cho mỗi service hiển thị cả tín hiệu của nền tảng mà service đó phụ thuộc.

Sau khi bổ sung cảnh báo restart theo lý do, panel throttling và độ trễ DNS, thời gian phát hiện trung bình giảm còn 6 phút.

## 4. Sử dụng trong thực tế: mười post-mortem

Mỗi post-mortem theo cùng khuôn; nguyên nhân gốc gắn với mẫu cơ chế ở mục 3.

### 4.1 OOMKilled dù heap còn trống

**Tác động:** `report-service` restart 40 lần trong một buổi chiều; 15% yêu cầu xuất báo cáo thất bại.

**Dòng thời gian:**
- 13:00 bắt đầu mùa báo cáo cuối tháng, số báo cáo đồng thời tăng.
- 13:20 cảnh báo restart; `lastState: OOMKilled`, exit 137.
- 13:35 dashboard JVM cho thấy heap chỉ dùng 60% của tối đa trước mỗi lần chết; đội nghi ngờ "rò rỉ bộ nhớ heap" và tăng heap, tình hình tệ hơn.
- 14:30 bật Native Memory Tracking trên một Pod: phần ngoài heap (thread stack của 400 luồng, direct buffer của thư viện xuất PDF, metaspace) chiếm hơn 900 MB.
- 14:50 giảm `MaxRAMPercentage` từ 80 xuống 60, giới hạn pool luồng xuất báo cáo; restart dừng.

**Nguyên nhân gốc:** limit 2 GiB áp lên toàn bộ process; heap tối đa 1,6 GiB cộng phần ngoài heap vượt limit dưới tải đồng thời cao. Mẫu: giới hạn cứng không báo trước (3.2). Yếu tố góp phần: tăng heap làm giảm chỗ cho phần ngoài heap; không có metric RSS so với limit trên dashboard.

**Phòng ngừa:** `MaxRAMPercentage` 60–75 tuỳ đo NMT; giới hạn số luồng; cảnh báo `working_set / limit > 90%`; `-XX:+ExitOnOutOfMemoryError` và heap dump vào volume. Chi tiết: [Image Java và JVM trong container](docker-java-images).

### 4.2 Liveness probe gây restart dây chuyền

**Tác động:** `order-service` không phục vụ được 22 phút; mọi đơn hàng thất bại.

**Dòng thời gian:**
- 10:02 database orders chậm do một truy vấn báo cáo khoá bảng.
- 10:03 liveness `/actuator/health` (có kiểm tra database) timeout ở mọi Pod.
- 10:04 kubelet restart cả 8 Pod trong vòng 40 giây.
- 10:05–10:20 Pod khởi động lại, mỗi Pod mở 10 kết nối, database chậm hơn; liveness lại lỗi; CrashLoopBackOff.
- 10:18 truy vấn báo cáo bị huỷ; database hồi phục.
- 10:24 Pod thoát khỏi backoff dần, service phục vụ lại.

```flow
title: Liveness phụ thuộc database: database chậm, mọi Pod bị khởi động lại, sập toàn bộ
actors: Database, kubelet, order-service (8 Pod), Người dùng
Database -> Database: 10:02 truy vấn báo cáo khoá bảng, mọi truy vấn chậm 5 giây
kubelet -> order-service (8 Pod): liveness /actuator/health kiểm tra db: timeout 1 giây
kubelet -> order-service (8 Pod): ba lần lỗi: restart cả 8 Pod trong 40 giây | Khuếch đại do đồng loạt.
order-service (8 Pod) -x Người dùng: không Pod nào sẵn sàng: 503 toàn bộ
order-service (8 Pod) -> Database: Pod khởi động lại: 8 × 10 kết nối mới cùng lúc
Database -> Database: thêm tải, chậm hơn nữa
kubelet -> order-service (8 Pod): liveness lại lỗi: CrashLoopBackOff, chờ 10s, 20s, 40s...
Database --> order-service (8 Pod): 10:18 database hồi phục
order-service (8 Pod) --> Người dùng: 10:24 Pod lần lượt thoát backoff, phục vụ lại
note kubelet: liveness chỉ kiểm tra trạng thái nội tại: database chậm thì Pod rời Service qua readiness, không bị giết
```

**Nguyên nhân gốc:** liveness dùng endpoint health tổng hợp có kiểm tra database. Mẫu: khuếch đại do đồng loạt (3.1) và vòng phản hồi dương (3.3). Yếu tố góp phần: truy vấn báo cáo chạy trên database chính.

**Phòng ngừa:** liveness `/actuator/health/liveness`; timeout probe 3 giây; báo cáo chạy trên bản sao đọc; chính sách admission cảnh báo liveness trỏ tới `/actuator/health`.

### 4.3 CPU throttling làm p99 tăng mười lần

**Tác động:** `search-api` p99 từ 80 ms lên 900 ms mỗi tối trong 3 tuần; tỉ lệ chuyển đổi tìm kiếm giảm 4%.

**Dòng thời gian:**
- Tuần 1: đội thấy p99 cao vào giờ cao điểm, CPU trung bình 40% limit; nghi Elasticsearch.
- Tuần 2: tối ưu truy vấn Elasticsearch, không cải thiện; tăng replica từ 6 lên 10, cải thiện ít.
- Tuần 3: đội nền tảng chỉ ra metric throttling: 68% chu kỳ bị throttle.
- Bỏ CPU limit (giữ requests 1,5 CPU theo p95): p99 về 85 ms.

**Nguyên nhân gốc:** limit 500m với JVM nhiều luồng; quota hết sớm trong mỗi chu kỳ (mục 3.5). Yếu tố góp phần: dashboard mặc định không có metric throttling; CPU trung bình che giấu vấn đề.

**Phòng ngừa:** panel throttling trong dashboard chuẩn; cảnh báo throttling trên 25% kéo dài; quy ước không CPU limit cho service nhạy độ trễ.

### 4.4 Pod pending vì volume ở sai zone

**Tác động:** sau khi một node của StatefulSet `redis-session` bị thay, Pod không khởi động được 35 phút; phiên đăng nhập của một phần người dùng mất.

**Dòng thời gian:**
- 03:10 node ở zone `a` bị thu hồi (spot); Pod `redis-session-1` bị xoá.
- 03:11 Pod mới Pending: `node(s) had volume node affinity conflict`.
- 03:12 autoscaler thêm node, nhưng ở zone `b` và `c` (nơi rẻ hơn).
- 03:45 kỹ sư thêm node pool cố định ở zone `a`; Pod được xếp.

**Nguyên nhân gốc:** volume khối (block storage) chỉ gắn được vào node cùng zone; không còn node nào ở zone `a` có đủ tài nguyên. Mẫu: giới hạn cứng không báo trước. Yếu tố góp phần: StatefulSet chạy trên spot; autoscaler không được cấu hình để ưu tiên zone của volume.

**Phòng ngừa:** workload có volume chạy trên on-demand; node pool mỗi zone; StorageClass `WaitForFirstConsumer`; phiên đăng nhập chuyển sang dịch vụ Redis quản lý nhiều zone.

### 4.5 ImagePullBackOff khi deploy khẩn cấp

**Tác động:** bản vá lỗi thanh toán không deploy được trong 25 phút trong lúc sự cố đang diễn ra.

**Dòng thời gian:**
- 21:00 sự cố thanh toán, bản vá sẵn sàng 21:15.
- 21:17 Pod mới `ErrImagePull`: `toomanyrequests` từ registry công khai cho base image của một sidecar.
- 21:20 Pod sang `ImagePullBackOff`, chờ tối đa 5 phút giữa các lần thử.
- 21:40 đổi sidecar sang bản sao trong registry nội bộ; deploy thành công.

**Nguyên nhân gốc:** sidecar kéo image trực tiếp từ registry công khai bị giới hạn tần suất theo IP; node mới (do autoscaler) không có cache. Yếu tố góp phần: CI không phát hiện vì chạy trên runner có xác thực.

**Phòng ngừa:** mọi image (kể cả bên thứ ba) qua registry nội bộ hoặc pull-through cache; chính sách admission chỉ cho phép registry nội bộ; image khẩn cấp được kéo sẵn lên node.

### 4.6 DNS chậm làm timeout gọi đối tác

**Tác động:** 0,5% request tới nhà cung cấp thanh toán timeout ngẫu nhiên; mỗi lỗi mất đúng khoảng 5 giây.

**Dòng thời gian:**
- Hai tuần lỗi lẻ tẻ, đội nghi nhà cung cấp.
- Phân tích cho thấy lỗi tập trung ở bước phân giải tên, thời gian xấp xỉ 5 giây (bằng timeout mặc định của resolver).
- `tcpdump` trên một node: mỗi lần gọi sinh 10 truy vấn DNS (search domain × A/AAAA); thỉnh thoảng một truy vấn UDP bị mất do tranh chấp khi tạo mục conntrack cho hai truy vấn song song từ cùng socket.
- Sửa: dấu chấm cuối tên miền đối tác trong cấu hình (`api.payment-provider.com.`), `ndots: 2` cho Pod gọi ra ngoài, triển khai NodeLocal DNSCache.

**Nguyên nhân gốc:** `ndots: 5` mặc định nhân số truy vấn (mục 3.6); vấn đề tranh chấp conntrack đã biết với truy vấn DNS UDP song song trên Linux gây mất gói và chờ hết timeout. Mẫu: cấu hình mặc định vô hình và nhiễu cấp node.

**Phòng ngừa:** NodeLocal DNSCache cho cả cluster; `dnsConfig` với `ndots` thấp cho service gọi ra ngoài; metric độ trễ DNS và số truy vấn lỗi của CoreDNS. Nền tảng DNS: [Linux và mạng](linux-network-basics).

### 4.7 Node bị đuổi Pod hàng loạt vì đĩa

**Tác động:** 3 node lần lượt đuổi toàn bộ Pod trong 1 giờ; nhiều service giảm năng lực, 2 service ngắn hạn mất hết Pod.

**Dòng thời gian:**
- 02:00 job `catalog-import` bật log DEBUG để điều tra lỗi, ghi 30 GB log mỗi giờ ra stdout.
- 02:40 node chạy job chạm `nodefs.available < 10%`: `DiskPressure`; kubelet đuổi Pod, bắt đầu từ Pod dùng đĩa nhiều, rồi tới các Pod khác.
- 02:45 job được xếp lại lên node khác, lặp lại.
- 03:40 người trực nhận ra mẫu theo node, dừng job.

**Nguyên nhân gốc:** log container lưu trên đĩa node; giới hạn xoay vòng log của kubelet không theo kịp tốc độ ghi; job không có giới hạn ephemeral storage. Mẫu: nhiễu cấp node (3.4).

**Phòng ngừa:** `resources.limits.ephemeral-storage` cho job; cấu hình `containerLogMaxSize`; cảnh báo tốc độ ghi log theo Pod; mức log thay đổi qua cấu hình có hạn dùng.

### 4.8 Deploy làm cạn kết nối database

**Tác động:** mỗi lần deploy `catalog-service` trong giờ cao điểm, 2–3 phút lỗi `too many connections` ở nhiều service dùng chung cụm PostgreSQL.

**Dòng thời gian:**
- Service có 20 Pod, pool 20 kết nối mỗi Pod (400 kết nối); `max_connections` của database 500, các service khác dùng 150.
- Rolling update `maxSurge: 50%`: 10 Pod mới khởi động trong khi 20 Pod cũ vẫn chạy: thêm 200 kết nối, tổng vượt 500.
- Kết nối mới của mọi service bị từ chối cho tới khi Pod cũ dừng.

**Nguyên nhân gốc:** `minimumIdle` bằng kích thước pool nên mỗi Pod mở đủ kết nối ngay khi khởi động (mục 3.6); surge cộng dồn. Mẫu: giới hạn cứng dùng chung.

**Phòng ngừa:** ngân sách kết nối `(replicas + maxSurge) × pool` dưới giới hạn của database; pool nhỏ hơn (thường 10 là đủ cho phần lớn service); `maxSurge` nhỏ; PgBouncer hoặc proxy kết nối của dịch vụ database; cảnh báo kết nối trên 80% tối đa.

### 4.9 HPA tăng Pod làm sự cố tệ hơn

**Tác động:** trong sự cố chậm của database `inventory`, số Pod `inventory-api` tăng từ 6 lên 40; database sập hẳn, khôi phục mất thêm 30 phút.

**Dòng thời gian:**
- 19:30 database chậm do bảng phình (vacuum chưa chạy kịp).
- 19:32 request chờ lâu, số request đang xử lý mỗi Pod tăng; HPA (theo request đang xử lý) thêm Pod.
- 19:40 40 Pod × 15 kết nối; database hết kết nối và CPU.
- 19:55 hạ `maxReplicas` về 8; chạy vacuum; 20:25 hồi phục.

**Nguyên nhân gốc:** HPA phía trước tài nguyên hữu hạn không có trần phù hợp. Mẫu: vòng phản hồi dương (3.3).

**Phòng ngừa:** `maxReplicas` theo ngân sách kết nối; circuit breaker và timeout ngắn tới database; giới hạn tải ở gateway; runbook "database chậm thì khoá HPA". Chi tiết: [Autoscaling](kubernetes-autoscaling).

### 4.10 Nâng cấp cluster làm hỏng manifest đang dùng API cũ

**Tác động:** sau khi nâng control plane, Argo CD không đồng bộ được 6 ứng dụng trong 2 giờ; một bản vá khẩn không lên được production.

**Dòng thời gian:**
- 09:00 nâng control plane lên phiên bản mới (staging đã nâng tuần trước, không lỗi vì staging không có các ứng dụng đó).
- 09:20 Argo CD báo lỗi `no matches for kind ... in version ...` cho một số tài nguyên của chart bên thứ ba.
- 11:10 nâng chart lên phiên bản dùng API mới, đồng bộ lại.

**Nguyên nhân gốc:** API phiên bản beta đã bị gỡ ở phiên bản Kubernetes mới; chart cũ còn dùng. Yếu tố góp phần: staging không có đủ ứng dụng như production; không chạy công cụ quét API bị gỡ.

**Phòng ngừa:** quét API bị gỡ (kubent, pluto) trên manifest đã render của **mọi** môi trường trong CI; staging có cùng tập ứng dụng nền tảng với production; checklist nâng cấp ở bài [Deploy không lỗi](kubernetes-zero-downtime).

### 4.11 Bộ công cụ điều tra

Những lệnh trả lời nhanh nhất các câu hỏi ở mục 3.8:

```bash
# Vì sao container chết lần trước?
kubectl get pod <pod> -o jsonpath='{.status.containerStatuses[0].lastState}'
kubectl logs <pod> --previous

# Pod pending vì sao?
kubectl get events --field-selector involvedObject.name=<pod> --sort-by=.lastTimestamp

# Node có đang chịu áp lực không, ai dùng nhiều nhất?
kubectl describe node <node> | sed -n '/Conditions/,/Allocated resources/p'
kubectl top pod -A --sort-by=memory | head -20

# Điều tra trong Pod distroless: gắn container công cụ dùng chung namespace tiến trình
kubectl debug -it <pod> --image=nicolaka/netshoot --target=order-service -- bash
#   trong đó: ss -tanp, dig api.payment-provider.com, curl -v localhost:8080/actuator/health

# Debug trên node (không cần SSH)
kubectl debug node/<node> -it --image=busybox -- chroot /host journalctl -u kubelet --since "30 min ago"
```

Kèm metric quan trọng mà dashboard chuẩn của ShopNow luôn có cho mỗi service: restart theo lý do, bộ nhớ working set so với limit, tỉ lệ throttling, Pod theo trạng thái, độ trễ DNS, kết nối database so với tối đa. Phần lớn post-mortem ở trên có một dòng "nếu panel này có sẵn thì đã phát hiện sớm hơn"; dashboard chuẩn là tổng hợp những dòng đó.

## 5. Bẫy thường gặp và sự cố khi xử lý sự cố

### 5.1 Xoá Pod để "làm mới"

- **Triệu chứng:** Pod lỗi bị xoá, Pod mới lỗi y hệt; bằng chứng (log `--previous`, trạng thái) mất theo.
- **Nguyên nhân gốc:** phản xạ khởi động lại trước khi thu thập thông tin.
- **Khắc phục ngay:** giữ ít nhất một Pod lỗi để điều tra (gỡ nhãn khỏi selector để nó rời Service và ReplicaSet tạo Pod thay).
- **Phòng ngừa:** runbook ghi bước thu thập trước khi hành động; log tập trung giữ log của Pod đã chết.

### 5.2 Tăng limit mà không hiểu nguyên nhân

- **Triệu chứng:** OOMKilled được "sửa" bằng tăng limit gấp đôi; vài tuần sau OOMKilled lại ở mức mới.
- **Nguyên nhân gốc:** rò rỉ hoặc tăng bộ nhớ không giới hạn (luồng, cache không có trần) chưa được xử lý.
- **Khắc phục ngay:** tăng limit tạm thời là chấp nhận được trong sự cố.
- **Phòng ngừa:** mỗi lần tăng limit kèm ticket điều tra với NMT hoặc heap dump; theo dõi xu hướng bộ nhớ.

### 5.3 Sửa tay trên cluster rồi quên

- **Triệu chứng:** sự cố tái diễn sau lần đồng bộ GitOps tiếp theo.
- **Nguyên nhân gốc:** thay đổi khẩn cấp bằng `kubectl` không được đưa vào Git.
- **Khắc phục ngay:** commit thay đổi vào repo cấu hình.
- **Phòng ngừa:** IC ghi mọi thay đổi tay vào kênh sự cố; hành động sau sự cố đầu tiên là đưa chúng vào Git.

### 5.4 Điều tra theo giả thuyết thay vì theo tầng

- **Triệu chứng:** hai giờ tối ưu database trong khi nguyên nhân là DNS hoặc throttling.
- **Nguyên nhân gốc:** nhảy vào nghi phạm quen thuộc.
- **Khắc phục ngay:** quay lại câu hỏi tầng 2 và 3.
- **Phòng ngừa:** runbook theo tầng; dashboard có đủ tín hiệu của mọi tầng.

:::pitfall Restart tự động che giấu lỗi
Kubernetes tự khởi động lại container chết, nên một service OOMKilled vài lần mỗi ngày trông "vẫn chạy". Lỗi chỉ lộ ra ngày cao điểm khi mọi Pod chết cùng lúc. Cảnh báo trên số restart theo lý do (OOMKilled, Error) dù service vẫn đạt SLO.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Công cụ điều tra | Trả lời câu hỏi | Hạn chế |
|---|---|---|
| `kubectl describe` và event | Vì sao Pod pending, bị giết, không kéo được image | Event chỉ giữ khoảng một giờ |
| `logs --previous` | Ứng dụng nói gì trước khi chết | OOMKill không để lại log cuối |
| Metric (Prometheus) | Xu hướng, so sánh giữa Pod và node | Cần có sẵn trước sự cố |
| `kubectl debug` (ephemeral) | Mạng, DNS, tiến trình bên trong Pod | Cần quyền; image công cụ phải kéo được |
| Debug node | kubelet, kernel, đĩa | Quyền rất cao, chỉ break-glass |
| Log tập trung | Lịch sử log của Pod đã mất | Chi phí lưu trữ |

| Phản ứng khi Pod lỗi | Khi phù hợp | Rủi ro |
|---|---|---|
| Rollback | Lỗi trùng thời điểm deploy | Không sửa được nếu nguyên nhân là phụ thuộc |
| Tăng tài nguyên tạm | OOM, throttling rõ ràng | Che giấu rò rỉ |
| Giảm tải hoặc số Pod | Vòng phản hồi với phụ thuộc | Giảm năng lực phục vụ |
| Cordon node | Sự cố tập trung theo node | Giảm dung lượng cluster |

## 7. Vận hành production: checklist trước khi lên production

**Tài nguyên**
- Requests theo đo đạc; requests bộ nhớ bằng limits; không CPU limit cho service nhạy độ trễ hoặc có theo dõi throttling.
- Heap JVM theo NMT; `ExitOnOutOfMemoryError`; heap dump vào volume.
- Limit ephemeral storage cho job; xoay vòng log của kubelet.

**Probe và vòng đời**
- Startup, readiness, liveness riêng; liveness không phụ thuộc bên ngoài; timeout probe vài giây.
- preStop, graceful shutdown, grace period theo ngân sách; PDB và topology spread.

**Phụ thuộc và giới hạn dùng chung**
- Ngân sách kết nối database tính cả surge và `maxReplicas`.
- Timeout, retry có giới hạn và circuit breaker cho mọi lời gọi ra ngoài.
- DNS: NodeLocal DNSCache, `ndots` phù hợp cho service gọi ra ngoài.

**Image và deploy**
- Mọi image qua registry nội bộ; tag bất biến; quét API bị gỡ trước mỗi lần nâng cấp.

**Quan sát**
- Dashboard chuẩn: restart theo lý do, bộ nhớ so với limit, throttling, Pod theo trạng thái, DNS, kết nối database, node condition.
- Cảnh báo xu hướng: bộ nhớ, đĩa node, chứng chỉ, quota.
- Event của cluster được đẩy vào log tập trung để giữ lâu hơn một giờ.

**Con người**
- Runbook điều tra theo tầng; quyền break-glass và ephemeral container cho người trực; game day mỗi quý với một mẫu sự cố từ bài này.

## 8. Góc phỏng vấn

:::interview "Pod bị OOMKilled, CrashLoopBackOff hoặc CPU throttling: điều tra thế nào?"
Đi theo tầng. Container: `describe` và `lastState` cho lý do và exit code (137 OOM hoặc hết grace, 1 lỗi ứng dụng), `logs --previous` cho lần chạy trước. OOMKilled với Java: so working set với limit, heap tối đa cộng phần ngoài heap (NMT: thread, direct buffer, metaspace), giảm MaxRAMPercentage hoặc tăng limit, giới hạn luồng. CrashLoopBackOff: lỗi khởi động (cấu hình, phụ thuộc) qua log trước, hoặc liveness giết Pod (event Unhealthy). Throttling: CPU trung bình trông bình thường, xem tỉ lệ chu kỳ bị throttle; JVM nhiều luồng tiêu hết quota sớm; bỏ hoặc nâng CPU limit, requests theo đo đạc. Kiểm tra Pod lỗi có chung node không (nhiễu cấp node); giữ lại một Pod lỗi để điều tra.
:::

:::interview "Kể một sự cố Kubernetes trên production và cách phòng tránh."
Liveness gọi `/actuator/health` có kiểm tra database. Một truy vấn báo cáo khoá bảng, database chậm, liveness timeout ở mọi Pod, kubelet restart cả 8 Pod trong 40 giây; Pod khởi động lại mở 80 kết nối mới, database chậm hơn, CrashLoopBackOff, sập 22 phút. Đây là khuếch đại do đồng loạt cộng vòng phản hồi dương. Khắc phục: huỷ truy vấn, chờ backoff. Phòng ngừa: liveness chỉ kiểm tra trạng thái nội tại, phụ thuộc thuộc readiness; timeout probe vài giây; báo cáo trên bản sao đọc; chính sách cảnh báo liveness trỏ tới health tổng hợp. Bài học chung: nhiều replica không bảo vệ trước lỗi cấu hình đồng loạt.
:::

## Key takeaways

- Nhiều replica không bảo vệ trước lỗi đồng loạt; cấu hình sai chạm mọi Pod cùng lúc.
- Giới hạn cứng (limit, grace, quota, kết nối) cắt không báo trước: theo dõi khoảng cách tới giới hạn.
- Cơ chế tự phục hồi tạo vòng phản hồi dương; phá vòng thường cần giảm tải, không phải thêm tài nguyên.
- Sự cố tập trung theo node là nhiễu cấp node; CPU trung bình che giấu throttling; `ndots` nhân truy vấn DNS.
- Điều tra theo tầng: ứng dụng, container, Pod và node, cluster; giữ lại bằng chứng trước khi khởi động lại.
