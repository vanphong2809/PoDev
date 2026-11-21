---
id: art-platform-engineering
slug: platform-engineering
title: "Platform engineering: golden path, GitOps nhiều cluster, DR và chi phí"
summary: "Nền tảng triển khai cho nhiều đội: golden path, môi trường và preview environment, GitOps nhiều cluster, cấu hình và bí mật, backup và khôi phục thảm hoạ cho cluster, giảm chi phí bằng định cỡ, bin packing, spot."
topic: devops
subtopic: "Chuyên gia"
level: expert
readTimeMin: 32
tags: [platform-engineering, golden-path, gitops, multi-cluster, disaster-recovery, finops, kubernetes]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-34, q-devops-35, q-devops-36]
relatedArticles: [cicd-pipeline, kubernetes-autoscaling, infrastructure-as-code, kubernetes-security, sre-slo-incident, kubernetes-production-incidents]
---

Khi ShopNow có 4 đội và 8 service, mỗi đội tự viết Dockerfile, workflow CI, manifest Kubernetes, dashboard và cảnh báo của mình. Khi con số lên 15 đội và 60 service, điều đó trở thành 60 cách làm khác nhau cho cùng một việc: một nửa thiếu preStop, một phần ba không có PDB, mỗi lần đổi chính sách bảo mật phải sửa 60 repo, và một kỹ sư mới mất ba tuần mới đưa được service đầu tiên lên production. Platform engineering là xây một **sản phẩm nội bộ** gói các bài học ở các bài trước (image, probe, deploy, autoscaling, bảo mật, SLO) thành con đường mặc định mà đội ứng dụng muốn đi, vì nó nhanh hơn và an toàn hơn tự làm. Bài này đi qua thiết kế golden path, môi trường, GitOps nhiều cluster, khôi phục thảm hoạ cho cluster và kiểm soát chi phí.

## 1. Tổng quan: platform engineering là gì và tại sao cần

Mục này trả lời: nền tảng nội bộ giải quyết vấn đề gì, gồm những thành phần nào, và khi nào nó trở thành gánh nặng.

### 1.1 Vấn đề cần giải quyết

Các vấn đề của **ShopNow** ở quy mô 60 service:

- **Tải nhận thức**: để đưa một service lên production, lập trình viên phải hiểu Dockerfile, JVM trong container, probe, requests, HPA, PDB, NetworkPolicy, Argo CD, Terraform cho database, Prometheus, chính sách bảo mật. Phần lớn không muốn và không nên phải là chuyên gia tất cả.
- **Không đồng nhất**: mỗi sự cố trong bài [Sự cố Kubernetes production](kubernetes-production-incidents) đều đã được sửa ở service gặp nó, nhưng không ở 59 service còn lại.
- **Thay đổi toàn cục chậm**: thêm bước ký image vào mọi pipeline mất 2 tháng.
- **Đội nền tảng thành nút cổ chai**: mọi yêu cầu (tạo database, namespace, quyền) là một ticket chờ vài ngày.
- **Chi phí không ai sở hữu**: hoá đơn cloud tăng 40% trong một năm, không ai biết service nào tiêu bao nhiêu.
- **Một cluster duy nhất**: nâng cấp hay sự cố của cluster chạm mọi thứ; chưa từng thử dựng lại.

### 1.2 Platform engineering là gì

Xây và vận hành một **nền tảng nội bộ** (Internal Developer Platform) như một sản phẩm, với khách hàng là các đội ứng dụng:

1. **Golden path**: con đường được hỗ trợ đầy đủ để làm việc thường gặp (tạo service, thêm database, deploy, quan sát), đã có sẵn mọi thực hành tốt.
2. **Tự phục vụ**: đội ứng dụng tự làm qua giao diện, template, hoặc khai báo trong Git, không qua ticket.
3. **Mặc định an toàn**: bảo mật, độ tin cậy, khả năng quan sát có sẵn, không phải nhớ để bật.
4. **Lối thoát có kiểm soát**: đội có nhu cầu đặc biệt được đi đường khác, nhưng tự chịu trách nhiệm phần đó.

Hình dung khu công nghiệp: đơn vị quản lý xây sẵn đường, điện, nước, phòng cháy, an ninh; doanh nghiệp thuê nhà xưởng và tập trung vào sản xuất. Doanh nghiệp vẫn được tự xây lò đặc biệt nếu cần, nhưng phải đạt chuẩn an toàn và tự vận hành nó.

### 1.3 Thành phần của nền tảng

| Thành phần | Nội dung | Bài liên quan |
|---|---|---|
| Template service | Code khởi đầu, Dockerfile, cấu hình chuẩn | [Image Java](docker-java-images) |
| Pipeline dùng chung | Workflow CI/CD có sẵn quét, ký, promote | [Pipeline CI/CD](cicd-pipeline) |
| Chart hoặc base manifest | Probe, tài nguyên, PDB, HPA, NetworkPolicy chuẩn | [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources) |
| Module hạ tầng | Database, cache, topic, bucket qua Terraform | [Hạ tầng bằng code](infrastructure-as-code) |
| GitOps nhiều cluster | Argo CD, ApplicationSet | Bài này |
| Quan sát mặc định | Dashboard, SLO, cảnh báo burn rate | [SRE](sre-slo-incident) |
| Chính sách | Admission, chữ ký image, Pod Security | [Bảo mật Kubernetes](kubernetes-security) |
| Cổng thông tin | Danh mục service, chủ sở hữu, tài liệu, nút tạo mới | Backstage hoặc tương tự |

### 1.4 Khi nào chưa cần

Một hai đội, dưới 10 service: một repo template và workflow dùng chung là đủ; một "đội nền tảng" riêng lúc này là chi phí lớn hơn lợi ích. Dấu hiệu cần đầu tư: thời gian đưa service mới lên production đo bằng tuần, cùng loại sự cố lặp lại ở nhiều đội, thay đổi toàn cục mất hàng tháng. Nền tảng thất bại phổ biến nhất là xây quá nhiều trước khi có người dùng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Hạ tầng bằng code](infrastructure-as-code), [Bảo mật Kubernetes](kubernetes-security), [Sự cố Kubernetes production](kubernetes-production-incidents).

- **Mục 2**: thuật ngữ.
- **Mục 3**: nền tảng như sản phẩm; thiết kế golden path; mô hình môi trường; GitOps nhiều cluster; cấu hình và bí mật ở quy mô; backup và DR; mô hình chi phí.
- **Mục 4**: golden path của ShopNow, ApplicationSet, preview environment, quy trình DR và diễn tập, giảm chi phí, đo hiệu quả nền tảng.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành nền tảng. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Internal Developer Platform (IDP)** | Tập công cụ, quy trình tự phục vụ cho đội ứng dụng | Template, pipeline, cổng thông tin |
| **Golden path** | Con đường mặc định được hỗ trợ đầy đủ | "Service Java Spring Boot" |
| **Paved road / lối thoát** | Đường chuẩn và cách đi ra ngoài có kiểm soát | Service Go tự viết manifest |
| **Developer portal** | Giao diện danh mục service, tạo mới, tài liệu | Backstage |
| **ApplicationSet** | Argo CD sinh nhiều Application từ một khuôn | Mỗi service × mỗi cluster |
| **Preview environment** | Môi trường tạm cho mỗi PR | `pr-1234.preview.shopnow.dev` |
| **RPO / RTO** | Dữ liệu tối đa có thể mất / thời gian tối đa để khôi phục | RPO 5 phút, RTO 1 giờ |
| **Velero** | Sao lưu tài nguyên Kubernetes và volume | Backup namespace hằng ngày |
| **Bin packing** | Xếp Pod để tận dụng node | Tỉ lệ requests trên dung lượng |
| **Showback / chargeback** | Hiển thị / tính chi phí theo đội | OpenCost, Kubecost |

**Mô hình tư duy:** **nền tảng là một sản phẩm cạnh tranh với việc tự làm**. Đội ứng dụng luôn có lựa chọn tự viết YAML; golden path chỉ thắng khi nó nhanh hơn, dễ hơn và an toàn hơn. Đo nền tảng bằng mức độ được chọn dùng và thời gian đội ứng dụng tiết kiệm được, không bằng số công cụ đã triển khai.

## 3. Cơ chế hoạt động

Mục này đi qua các quyết định thiết kế cốt lõi của một nền tảng: cái gì chuẩn hoá, cái gì để mở, và các cơ chế ở quy mô nhiều đội, nhiều cluster.

### 3.1 Nền tảng như sản phẩm

Những nguyên tắc tách nền tảng thành công khỏi "thêm một lớp quy trình":

1. **Có khách hàng thật và lắng nghe họ**: phỏng vấn đội ứng dụng, đo thời gian họ mất cho từng việc, ưu tiên theo nỗi đau lớn nhất.
2. **Bắt đầu nhỏ, từ con đường hay đi nhất**: ở ShopNow là "service Spring Boot có database PostgreSQL", chiếm 70% service.
3. **Tự nguyện trước, bắt buộc sau**: golden path phải tốt tới mức đội tự chọn; chỉ những chính sách an toàn tối thiểu (image đã ký, Pod Security) là bắt buộc bằng admission.
4. **Trừu tượng hoá vừa đủ**: che những gì đội không cần biết (cấu hình Argo CD, chi tiết NetworkPolicy), nhưng không che những gì họ cần hiểu để vận hành (tài nguyên, probe, SLO). Trừu tượng hoá quá mức làm đội bất lực khi có sự cố.
5. **Tài liệu và hỗ trợ là một phần sản phẩm**: hướng dẫn bắt đầu, ví dụ, kênh hỏi đáp có người trả lời.
6. **Phiên bản và di chuyển**: golden path thay đổi theo thời gian; nâng cấp phải dễ (PR tự động), và phiên bản cũ có hạn hỗ trợ.

### 3.2 Thiết kế golden path

Golden path cho "service mới" ở ShopNow gói:

- **Repo khởi đầu** từ template: ứng dụng Spring Boot mẫu với actuator, logging có cấu trúc, metric Micrometer, cấu hình graceful shutdown, test mẫu với Testcontainers.
- **Dockerfile** chuẩn (multi-stage, layered jar, user không root, exec form) hoặc Buildpacks.
- **Workflow CI** gọi pipeline dùng chung (một tham chiếu có phiên bản).
- **Khai báo deploy** ngắn (values của chart `java-service`), sinh ra Deployment, Service, PDB, HPA, NetworkPolicy, ServiceMonitor theo chuẩn.
- **Hạ tầng phụ thuộc** khai báo trong cùng nơi: "cần một database PostgreSQL cỡ nhỏ, một topic Kafka".
- **Quan sát**: dashboard chuẩn, SLO availability và latency mặc định, cảnh báo burn rate gửi về kênh của đội.
- **Danh mục**: service được đăng ký trong cổng thông tin với chủ sở hữu, kênh trực, link tới mọi thứ trên.

```flow
title: "Platform engineering: golden path, GitOps nhiều cluster, DR và chi phí"
actors: Lập trình viên, Developer portal, Pipeline, Argo CD
Lập trình viên -> Developer portal: chọn template "Spring Boot + PostgreSQL", nhập tên, đội, hành trình SLO
Developer portal -> Developer portal: tạo repo từ template, đăng ký vào danh mục, tạo namespace và quyền
Developer portal -> Pipeline: mở PR ở repo hạ tầng: module postgres cỡ nhỏ, ServiceAccount và role cloud
Pipeline -> Pipeline: plan Terraform, review tự động theo chính sách, apply sau khi đội nền tảng duyệt nhanh
Developer portal -> Argo CD: thêm service vào repo cấu hình: ApplicationSet sinh Application staging
Lập trình viên -> Pipeline: đẩy code đầu tiên: CI build, quét, ký, đẩy image
Argo CD -> Argo CD: đồng bộ staging: probe, PDB, HPA, NetworkPolicy, dashboard có sẵn
Lập trình viên -> Pipeline: promote production qua PR; canary mặc định
note Developer portal: trước nền tảng: 3 tuần và 9 ticket; sau: dưới một ngày, không ticket nào
```

Điểm thiết kế quan trọng: mọi thứ portal tạo ra là **code trong Git** (repo, PR Terraform, manifest), không phải trạng thái ẩn trong portal. Portal chỉ là giao diện; Git và pipeline là nguồn sự thật. Nếu portal hỏng, mọi thứ vẫn vận hành và sửa được bằng Git.

### 3.3 Mô hình môi trường

Các lựa chọn:

- **Môi trường dài hạn** (dev, staging, production): staging gần giống production nhất có thể về cấu hình nền tảng (cùng phiên bản Kubernetes, cùng addon, cùng chính sách), khác về quy mô.
- **Preview environment** theo PR: mỗi PR có một namespace tạm với service thay đổi; các phụ thuộc khác trỏ tới staging dùng chung, hoặc dựng nhẹ (database tạm từ ảnh chụp dữ liệu giả). Xoá khi PR đóng.
- **Môi trường phát triển từ xa**: lập trình viên chạy service của mình cục bộ nhưng nối vào cluster dev (công cụ như Telepresence, mirrord) để không phải dựng 60 service trên máy.

Nguyên tắc: khác biệt giữa môi trường là **cấu hình và quy mô**, không phải **cấu trúc**. Mỗi khác biệt cấu trúc (staging không có NetworkPolicy, không có canary) là chỗ sự cố production không được thấy trước, như post-mortem nâng cấp cluster ở bài [Sự cố Kubernetes production](kubernetes-production-incidents).

### 3.4 Một cluster hay nhiều cluster

Lý do tách nhiều cluster:

- **Phạm vi ảnh hưởng**: nâng cấp, lỗi addon, sự cố control plane chỉ chạm một cluster.
- **Vùng địa lý và độ trễ**: cluster gần người dùng.
- **Cô lập**: dữ liệu thanh toán theo chuẩn tuân thủ riêng; workload không tin cậy.
- **Giới hạn quy mô**: số node, số Pod, tải lên API server.
- **Khôi phục thảm hoạ**: cluster dự phòng ở vùng khác.

Cái giá: nhiều control plane để nâng cấp, nhiều bản addon, cấu hình phải đồng bộ, traffic giữa cluster cần định tuyến. ShopNow chọn: mỗi môi trường một cluster mỗi vùng chính, cluster riêng cho thanh toán, và một cluster **quản lý** (chạy Argo CD, công cụ nền tảng) tách khỏi workload.

### 3.5 GitOps nhiều cluster

Hai mô hình Argo CD:

1. **Hub and spoke**: một Argo CD ở cluster quản lý điều khiển mọi cluster workload (đăng ký cluster với thông tin xác thực). Một nơi nhìn toàn cảnh; nhưng Argo CD hub là điểm lỗi chung và giữ quyền ghi vào mọi cluster.
2. **Mỗi cluster một Argo CD**: tự trị, phạm vi ảnh hưởng nhỏ; khó nhìn toàn cảnh, nhiều bản cần nâng cấp.

**ApplicationSet** sinh Application tự động từ khuôn và **generator**:

- Generator **cluster**: mỗi cluster có nhãn `env=production` nhận các ứng dụng nền tảng (ingress, cert-manager, giám sát).
- Generator **Git directory**: mỗi thư mục `apps/<service>/overlays/<env>` thành một Application.
- Generator **matrix**: kết hợp hai cái trên (mỗi service × mỗi cluster của môi trường đó).

Cấu trúc repo cấu hình tách **lớp nền tảng** (addon, chính sách, giám sát; đội nền tảng sở hữu) khỏi **lớp ứng dụng** (đội ứng dụng sở hữu), với quyền merge khác nhau. Thứ tự đồng bộ dùng **sync wave**: CRD và namespace trước, controller sau, ứng dụng cuối.

### 3.6 Cấu hình và bí mật ở quy mô

- **Phân tầng cấu hình**: mặc định của nền tảng (trong chart) ← mặc định của môi trường ← cấu hình của service ← cấu hình của service ở môi trường. Mỗi tầng chỉ ghi đè những gì cần.
- **Không lặp lại**: giá trị dùng chung (địa chỉ Kafka, endpoint OTel collector) do nền tảng cung cấp qua ConfigMap chung hoặc biến của chart, không chép vào 60 repo.
- **Bí mật**: đường dẫn trong secret manager theo quy ước `env/service/name`; External Secrets với danh tính theo namespace chỉ đọc được đường dẫn của mình; xoay vòng tự động do nền tảng chạy.
- **Feature flag và cấu hình động** nằm ngoài GitOps (dịch vụ flag) vì cần thay đổi trong vài giây, nhưng có audit.

### 3.7 Backup và khôi phục thảm hoạ cho cluster

Cái cần khôi phục khi mất một cluster:

| Thứ | Nguồn khôi phục |
|---|---|
| Hạ tầng cluster (VPC, node pool, IAM) | Terraform |
| Addon nền tảng và ứng dụng (manifest) | Git qua Argo CD |
| Bí mật | Secret manager (bên ngoài cluster) qua External Secrets |
| Tài nguyên tạo lúc chạy không có trong Git (CRD instance do operator tạo, chứng chỉ đã cấp) | Velero backup, hoặc tạo lại tự động |
| Dữ liệu trong volume của Pod | Snapshot volume (Velero), hoặc tốt hơn: không giữ dữ liệu quan trọng trong cluster |
| Database, Kafka, object storage | Cơ chế backup và nhân bản riêng của từng hệ thống |

Nguyên tắc của ShopNow: **cluster là gia súc, không phải thú cưng**. Mọi thứ trong cluster phải dựng lại được từ Git, Terraform và secret manager; dữ liệu quan trọng nằm ở dịch vụ quản lý ngoài cluster có nhân bản liên vùng. Velero là lớp bổ sung cho những gì lọt khe, không phải chiến lược chính. Snapshot etcd chỉ có ý nghĩa với cluster tự quản control plane; với dịch vụ quản lý, nhà cung cấp lo phần đó, nhưng không bảo vệ trước việc xoá nhầm tài nguyên (chính GitOps và Velero mới làm được).

```flow
title: "Platform engineering: golden path, GitOps nhiều cluster, DR và chi phí"
actors: Đội nền tảng, Terraform, Argo CD, DNS và Load balancer
DNS và Load balancer -> DNS và Load balancer: cluster prod-sg-1 mất (sự cố vùng hoặc xoá nhầm) | Health check thất bại.
DNS và Load balancer -> DNS và Load balancer: chuyển traffic sang prod-sg-2 (active-active, đã có 50% traffic)
Đội nền tảng -> Đội nền tảng: IC tuyên bố SEV-1; prod-sg-2 scale lên nhờ HPA và Karpenter
Đội nền tảng -> Terraform: apply state cluster mới prod-sg-3 từ module có sẵn (khoảng 20 phút)
Terraform -> Argo CD: đăng ký cluster mới với nhãn env=production
Argo CD -> Argo CD: ApplicationSet sinh mọi Application: addon theo sync wave, rồi ứng dụng
Argo CD -> Argo CD: External Secrets kéo bí mật; Velero khôi phục tài nguyên ngoài Git
Đội nền tảng -> DNS và Load balancer: smoke test đạt; đưa prod-sg-3 vào nhận traffic dần 10% → 50%
note Đội nền tảng: RTO đo trong diễn tập: 1 giờ 40 phút; dữ liệu không mất vì database nằm ngoài cluster
```

### 3.8 Mô hình chi phí của Kubernetes

Chi phí node được trả theo **dung lượng**, nhưng lãng phí xảy ra ở ba tầng:

1. **Requests thừa so với dùng thực**: Pod xin 2 CPU, dùng 0,3; scheduler giữ chỗ 2 CPU. Phần chênh là tiền trả cho không khí. Thường là nguồn lãng phí lớn nhất.
2. **Dung lượng node không được requests lấp đầy** (bin packing kém): node 16 CPU chỉ có 9 CPU requests vì Pod lớn không vừa chỗ trống, ràng buộc spread, hoặc DaemonSet nặng.
3. **Giá đơn vị**: on-demand so với spot, cam kết dài hạn, kiến trúc ARM rẻ hơn, loại máy phù hợp.

Ngoài compute: lưu lượng mạng giữa zone và ra internet, load balancer, volume không gắn vào đâu, log và metric (thường bất ngờ lớn).

**Showback**: phân bổ chi phí node theo requests (hoặc max của requests và dùng thực) của từng namespace, cộng chi phí dùng chung chia theo tỉ lệ; công cụ như OpenCost tính tự động. Hiển thị cho đội là bước đầu tiên; chỉ riêng việc nhìn thấy đã làm nhiều đội tự định cỡ lại.

## 4. Sử dụng trong thực tế

### 4.1 Golden path của ShopNow: khai báo một service

Toàn bộ khai báo deploy của một service trên golden path:

```yaml
# deploy/service.yaml trong repo của service
apiVersion: platform.shopnow.dev/v1
kind: JavaService
metadata: { name: loyalty-service, team: team-growth }
spec:
  runtime: { java: "21" }
  resources: { cpu: "500m", memory: 1Gi }
  autoscaling: { min: 3, max: 20, targetRps: 100 }
  slo:
    journey: loyalty-points
    availability: "99.9"
    latencyMs: 300
  dependencies:
    postgres: { size: small }
    kafka:
      produces: [ loyalty-events ]
      consumes: [ order-events ]
  exposure: { public: false }
```

Từ file này, pipeline của nền tảng sinh ra (và đăng diff lên PR):

- Values cho chart `java-service` ở mỗi môi trường, với probe, preStop, grace period, PDB, topology spread, HPA, NetworkPolicy (cho phép tới đúng database và topic đã khai báo), ServiceMonitor.
- PR Terraform cho database và topic Kafka, ServiceAccount và role cloud.
- Quy tắc SLO và cảnh báo burn rate (qua công cụ sinh quy tắc SLO).
- Mục trong danh mục service với chủ sở hữu và kênh trực.

Lối thoát: đội cần thứ golden path không có (service Go, workload GPU) có thể viết manifest Kustomize riêng trong cùng repo cấu hình, nhưng vẫn phải qua chính sách admission bắt buộc và tự viết dashboard, cảnh báo. Ba service hiện đi lối này; hai trong số đó là đầu vào để mở rộng golden path quý sau.

### 4.2 ApplicationSet cho nhiều service và nhiều cluster

```yaml
apiVersion: argoproj.io/v1alpha1
kind: ApplicationSet
metadata: { name: shopnow-apps, namespace: argocd }
spec:
  goTemplate: true
  generators:
    - matrix:
        generators:
          - clusters:
              selector: { matchLabels: { env: production } }
          - git:
              repoURL: https://github.com/shopnow/shopnow-deploy
              revision: main
              directories: [ { path: "apps/*/overlays/production" } ]
  template:
    metadata:
      name: '{{ index .path.segments 1 }}-{{ .name }}'
    spec:
      project: shopnow-apps
      source:
        repoURL: https://github.com/shopnow/shopnow-deploy
        targetRevision: main
        path: '{{ .path.path }}'
      destination: { server: '{{ .server }}', namespace: '{{ index .path.segments 1 }}' }
      syncPolicy:
        automated: { prune: true, selfHeal: true }
        syncOptions: [ CreateNamespace=true ]
```

Điểm quyết định:

- Thêm một cluster production mới chỉ cần đăng ký cluster với nhãn đúng; mọi ứng dụng tự xuất hiện.
- Thêm service mới chỉ cần thư mục overlay; không ai phải sửa cấu hình Argo CD.
- **Rollout theo cluster**: thay đổi lớp nền tảng (nâng addon) đi qua cluster canary trước bằng một ApplicationSet riêng có chiến lược rollout từng bước, không áp đồng thời mọi cluster.
- `prune: true` cần cẩn thận: xoá nhầm một thư mục là xoá ứng dụng ở mọi cluster; nhánh `main` có bảo vệ và review bắt buộc, và có chính sách chặn PR xoá hàng loạt.

### 4.3 Preview environment cho mỗi PR

Quy trình:

1. PR được mở: workflow build image với tag `pr-1234`, tạo thư mục overlay tạm trong nhánh preview của repo cấu hình.
2. ApplicationSet với generator **pull request** sinh Application cho namespace `preview-pr-1234`, image tag của PR, cấu hình trỏ phụ thuộc khác tới staging.
3. Database tạm: một database nhỏ khởi tạo từ bản dữ liệu giả đã chuẩn bị (không dùng dữ liệu thật của người dùng).
4. URL `pr-1234.preview.shopnow.dev` được đăng lên PR; test end-to-end chạy trên đó.
5. PR đóng hoặc không hoạt động 3 ngày: namespace và database bị xoá.

Chi phí được giữ thấp bằng node spot riêng cho preview, KEDA đưa service preview về 0 ngoài giờ làm việc, và giới hạn số preview đồng thời mỗi đội.

### 4.4 Quy trình DR và diễn tập

Mục tiêu đã thoả thuận: RPO 5 phút cho dữ liệu đơn hàng (database nhân bản liên vùng), RTO 2 giờ cho toàn bộ dịch vụ. Kiến trúc: hai cluster production active-active ở hai zone group của cùng vùng, mỗi cluster đủ sức gánh 100% traffic sau khi co giãn; database và Kafka dùng dịch vụ quản lý nhiều zone; bản sao dữ liệu ở vùng thứ hai cho sự cố cấp vùng.

Runbook mất một cluster (đã diễn tập):

1. Load balancer toàn cục tự rút cluster lỗi khỏi pool theo health check; người trực xác nhận.
2. Cluster còn lại co giãn: overprovisioning và Karpenter; theo dõi Pod Pending và quota vCPU của tài khoản.
3. Dựng cluster thay thế từ Terraform; Argo CD đồng bộ; Velero khôi phục phần ngoài Git.
4. Kiểm tra: smoke test, so sánh số Application Synced và Healthy với cluster còn lại.
5. Đưa cluster mới vào nhận traffic dần.

Diễn tập mỗi nửa năm trên production giờ thấp điểm: rút một cluster khỏi traffic (không xoá thật), đo thời gian cluster còn lại hấp thụ tải; và dựng một cluster mới hoàn chỉnh từ đầu, đo thời gian tới khi mọi ứng dụng Healthy. Lần đầu dựng mất 9 giờ với 14 vấn đề (CRD thiếu thứ tự sync wave, bí mật tạo tay, quota tài khoản thấp); lần gần nhất 1 giờ 40 phút.

Những thứ hay quên trong DR cluster: quota của tài khoản cloud ở vùng dự phòng, bản ghi DNS và chứng chỉ, danh sách IP được đối tác cho phép (IP egress của cluster mới khác cluster cũ), webhook từ hệ thống ngoài trỏ vào cluster cũ.

### 4.5 Giảm chi phí mà không giảm độ tin cậy

Chương trình 2 quý của ShopNow, tiết kiệm 38% chi phí compute:

1. **Showback trước**: OpenCost hiển thị chi phí theo đội và service; báo cáo hằng tháng gửi trưởng đội. Không có hành động nào khác trong tháng đầu; riêng việc nhìn thấy đã giảm 8%.
2. **Định cỡ requests**: so requests với p95 dùng thực từ VPA chế độ khuyến nghị; PR tự động đề xuất requests mới cho service lệch trên 50%, đội duyệt. Giữ requests bộ nhớ bằng limits; với CPU, đặt theo p95 cộng biên. Đây là khoản tiết kiệm lớn nhất (khoảng 18%).
3. **Bin packing**: Karpenter consolidation, đa dạng loại máy; giảm DaemonSet nặng (gộp agent log và metric). Tỉ lệ requests trên dung lượng node từ 55% lên 78%.
4. **Spot** cho workload chịu được gián đoạn: preview, staging, worker xử lý bất đồng bộ, một phần replica của service web không trạng thái (giữ tối thiểu on-demand đủ cho tải nền). Đòi hỏi mọi thứ ở bài [Deploy không lỗi](kubernetes-zero-downtime) phải đúng.
5. **ARM**: image đa kiến trúc từ pipeline dùng chung; service Java chạy trên máy ARM rẻ hơn cho cùng hiệu năng ở phần lớn trường hợp (cần đo cho từng service).
6. **Ngoài compute**: log DEBUG không gửi ra khỏi cluster; giảm metric có số chiều cao (nhãn theo user id); traffic giữa zone giảm bằng định tuyến ưu tiên cùng zone khi có thể.

Ràng buộc: mỗi thay đổi theo dõi SLO của service liên quan trong 2 tuần; một service bị giảm requests quá tay làm p99 tăng đã được đưa về ngay. Chi phí là chỉ số trong báo cáo hằng tháng, cạnh error budget, để đánh đổi giữa hai bên được nhìn thấy.

### 4.6 Đo hiệu quả nền tảng

Chỉ số đội nền tảng ShopNow theo dõi:

| Chỉ số | Trước | Sau 1 năm |
|---|---|---|
| Thời gian từ ý tưởng tới service đầu tiên trên production | 3 tuần | 1 ngày |
| Tỉ lệ service trên golden path | 0% | 85% |
| Thời gian áp một thay đổi bảo mật cho mọi service | 2 tháng | 1 tuần (PR tự động) |
| Ticket gửi đội nền tảng mỗi tháng | 120 | 25 |
| Chỉ số DORA (lead time, tần suất deploy) trung vị các đội | 2 ngày, 3 lần/tuần | 4 giờ, 2 lần/ngày |
| Điểm hài lòng của lập trình viên (khảo sát quý) | 2,9/5 | 4,1/5 |

Khảo sát và phỏng vấn định kỳ quan trọng ngang chỉ số: chúng cho biết đội ứng dụng đang tự làm gì bên ngoài nền tảng, đó là dấu hiệu của nhu cầu chưa được đáp ứng.

### 4.7 Ranh giới trách nhiệm giữa nền tảng và đội ứng dụng

Một nền tảng chỉ chạy tốt khi ai chịu trách nhiệm cái gì được viết ra. Bảng phân công của ShopNow theo nguyên tắc "bạn xây, bạn vận hành" cho ứng dụng và "nền tảng vận hành nền tảng":

- **Đội ứng dụng sở hữu**: code và cấu hình của service, giá trị tài nguyên và SLO, trực sự cố của service, phản hồi cảnh báo burn rate, định cỡ theo đề xuất, nâng cấp golden path trong hạn hỗ trợ.
- **Đội nền tảng sở hữu**: cluster và addon, pipeline dùng chung, chart và template, Argo CD, chính sách admission, quan sát nền tảng (DNS, ingress, node), quy trình DR cluster, báo cáo chi phí.
- **Cùng sở hữu, có quy trình rõ**: sự cố nằm ở ranh giới (DNS chậm làm service lỗi): đội ứng dụng mở sự cố, gọi người trực nền tảng qua cùng hệ thống trực; postmortem chung.

Hệ quả thực tế:

1. Đội nền tảng có **lịch trực** riêng, giống mọi đội vận hành service khác, với SLO công bố.
2. Mỗi addon có **chủ sở hữu cụ thể**; addon không ai sở hữu thì không được cài.
3. Khi golden path có lỗi (chart sinh probe sai), đó là sự cố của đội nền tảng dù triệu chứng hiện ở service của đội khác.
4. Đội ứng dụng không bị chặn chờ: những gì có thể tự phục vụ thì không qua ticket; những gì cần duyệt (database cỡ lớn, quyền ngoại lệ) có SLA phản hồi một ngày làm việc.

### 4.8 Đưa service cũ lên golden path

60 service có sẵn không tự di chuyển. Cách ShopNow đưa 85% lên golden path trong một năm:

1. **Phân loại** service theo mức chênh với chuẩn: gần chuẩn (chỉ thiếu vài thứ), khác cấu trúc (tự viết Helm chart riêng), đặc biệt (không phải Java).
2. **Công cụ chuyển đổi**: script đọc manifest hiện tại, sinh khai báo golden path tương đương và diff manifest trước và sau, để đội thấy chính xác cái gì sẽ thay đổi (thường là thêm preStop, PDB, NetworkPolicy mà service còn thiếu).
3. **Đội nền tảng làm cùng** hai service đầu tiên của mỗi đội, rồi đội tự làm phần còn lại.
4. **Động lực rõ ràng**: service trên golden path được nâng cấp bảo mật tự động, có dashboard và SLO sẵn, được ưu tiên hỗ trợ khi có sự cố; service ngoài golden path phải tự đáp ứng checklist ở bài [Sự cố Kubernetes production](kubernetes-production-incidents) và được rà soát mỗi quý.
5. **Không ép bằng hạn chót** cho đến khi golden path đã chứng minh được với phần lớn đội; chỉ chính sách an toàn tối thiểu có hạn bắt buộc.

Những service còn lại (15%) có lý do chính đáng và được ghi nhận; chúng là đầu vào cho các phiên bản golden path tiếp theo.

## 5. Bẫy thường gặp và sự cố

### 5.1 Nền tảng không ai dùng

- **Triệu chứng:** đội nền tảng xây xong portal và 12 template sau 9 tháng; 3 service dùng.
- **Nguyên nhân gốc:** xây theo hình dung của đội nền tảng, không theo nỗi đau thật của đội ứng dụng; không có người dùng sớm.
- **Khắc phục ngay:** chọn một đội làm khách hàng đầu tiên, giải quyết trọn một hành trình của họ.
- **Phòng ngừa:** phát hành sớm, đo mức sử dụng, phỏng vấn định kỳ.

### 5.2 Trừu tượng hoá làm đội bất lực khi có sự cố

- **Triệu chứng:** service OOMKilled, đội ứng dụng không biết limit đặt ở đâu, phải chờ đội nền tảng.
- **Nguyên nhân gốc:** golden path che hết khái niệm tài nguyên và probe; tài liệu không giải thích thứ được sinh ra.
- **Khắc phục ngay:** đội nền tảng hỗ trợ trực tiếp.
- **Phòng ngừa:** khai báo vẫn có trường tài nguyên và SLO; manifest sinh ra luôn xem được; tài liệu "cái gì được tạo và vì sao".

### 5.3 Một thay đổi nền tảng làm hỏng mọi cluster

- **Triệu chứng:** nâng phiên bản chart chung, 60 service cùng lỗi readiness trong 10 phút.
- **Nguyên nhân gốc:** thay đổi lớp nền tảng áp đồng thời mọi service và mọi cluster.
- **Khắc phục ngay:** revert phiên bản chart.
- **Phòng ngừa:** chart có phiên bản, service nâng qua PR tự động theo đợt; cluster canary cho addon; test chart với các service đại diện.

### 5.4 Kế hoạch DR chưa từng chạy

- **Triệu chứng:** sự cố cấp vùng thật, runbook DR thất bại ở bước 2 vì quota vùng dự phòng chỉ đủ 20% nhu cầu.
- **Nguyên nhân gốc:** runbook viết nhưng không diễn tập.
- **Khắc phục ngay:** xin tăng quota khẩn, khôi phục từng phần theo ưu tiên.
- **Phòng ngừa:** diễn tập định kỳ đo RTO thật; kiểm tra quota và phụ thuộc bên ngoài là một bước của diễn tập.

:::pitfall Cắt chi phí bằng cách cắt dư địa
Giảm `minReplicas`, bỏ overprovisioning, chuyển hết sang spot cho kết quả đẹp trên báo cáo tháng, rồi một đợt cao điểm hoặc một đợt thu hồi spot hàng loạt làm sập service. Mọi thay đổi chi phí phải gắn với SLO và được kiểm chứng bằng tải; dư địa có chủ đích là chi phí của độ tin cậy, không phải lãng phí.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mức trừu tượng | Ưu điểm | Nhược điểm | Hợp với |
|---|---|---|---|
| Template và workflow dùng chung | Rẻ, linh hoạt | Trôi dần, nâng cấp từng repo | Tổ chức nhỏ |
| Chart hoặc base manifest có phiên bản | Đồng nhất, nâng cấp bằng PR | Đội vẫn đọc YAML | Quy mô vừa |
| Khai báo cấp cao (CRD hoặc file riêng) + portal | Tải nhận thức thấp, tự phục vụ | Chi phí xây và duy trì lớn | Nhiều đội, nhiều service |
| PaaS bên ngoài (dịch vụ chạy container quản lý) | Không phải xây | Ít kiểm soát, gắn nhà cung cấp | Không cần Kubernetes |

| Mô hình cluster | Ưu điểm | Nhược điểm |
|---|---|---|
| Một cluster lớn | Đơn giản, bin packing tốt | Phạm vi ảnh hưởng lớn, nâng cấp rủi ro |
| Mỗi môi trường mỗi vùng một cluster | Cân bằng | Nhiều control plane, đồng bộ cấu hình |
| Cluster theo đội | Cô lập mạnh | Lãng phí, nhiều thứ cần vận hành |

| Chiến lược DR | RTO | Chi phí |
|---|---|---|
| Backup và dựng lại khi cần | Vài giờ | Thấp |
| Cluster dự phòng chờ sẵn (warm standby) | Vài chục phút | Trung bình |
| Active-active nhiều cluster | Vài phút | Cao |

## 7. Vận hành production

- **Đội nền tảng có SLO riêng**: pipeline dùng chung (tỉ lệ thành công, thời gian), Argo CD (thời gian đồng bộ), portal, DNS và ingress của cluster; công bố cho đội ứng dụng.
- **Chính sách phiên bản**: golden path, chart, pipeline có lịch phát hành, ghi chú thay đổi, hạn hỗ trợ phiên bản cũ; PR nâng cấp tự động cho mọi repo.
- **Thay đổi lớp nền tảng** đi qua cluster canary và staging trước, có kế hoạch rollback; không thay đổi nền tảng trong tuần có sự kiện lớn.
- **Diễn tập**: DR cluster mỗi nửa năm; game day hằng quý với một mẫu sự cố; kết quả thành hạng mục cải tiến.
- **Chi phí**: báo cáo hằng tháng theo đội, cảnh báo khi chi phí một namespace tăng bất thường; ngân sách theo đội cho môi trường không phải production.
- **Hỗ trợ**: kênh hỏi đáp có lịch trực; giờ làm việc mở (office hours) hằng tuần; tài liệu nằm cạnh template.
- **Khảo sát** hài lòng của lập trình viên hằng quý; danh sách "việc đội tự làm ngoài nền tảng" là backlog ưu tiên.

## 8. Góc phỏng vấn

:::interview "Thiết kế nền tảng triển khai cho nhiều đội (golden path, GitOps nhiều cluster) thế nào?"
Coi nền tảng là sản phẩm có khách hàng là đội ứng dụng, bắt đầu từ con đường phổ biến nhất. Golden path gói template service, Dockerfile chuẩn, pipeline dùng chung có quét và ký, khai báo deploy ngắn sinh probe, tài nguyên, PDB, HPA, NetworkPolicy, khai báo phụ thuộc sinh PR Terraform, dashboard và SLO mặc định, đăng ký danh mục. Mọi thứ portal tạo ra là code trong Git. Tự nguyện trước, chỉ chính sách tối thiểu là bắt buộc; có lối thoát có kiểm soát. GitOps nhiều cluster bằng Argo CD và ApplicationSet (generator cluster, Git, matrix), tách lớp nền tảng và lớp ứng dụng, sync wave, thay đổi nền tảng đi qua cluster canary. Đo bằng thời gian tới production, tỉ lệ dùng golden path, DORA, hài lòng của lập trình viên.
:::

:::interview "Backup và khôi phục thảm hoạ cho Kubernetes cluster thế nào?"
Cluster phải dựng lại được: hạ tầng từ Terraform, manifest từ Git qua Argo CD, bí mật từ secret manager ngoài cluster, phần lọt khe (tài nguyên tạo lúc chạy, volume) bằng Velero; dữ liệu quan trọng ở dịch vụ quản lý ngoài cluster có nhân bản và backup riêng. Đặt RPO và RTO, chọn mô hình (dựng lại, warm standby, active-active nhiều cluster sau load balancer toàn cục). Snapshot etcd chỉ cần khi tự quản control plane, và không thay được GitOps khi xoá nhầm. Quan trọng nhất là diễn tập định kỳ đo RTO thật; thường lộ ra thứ tự CRD, bí mật tạo tay, quota vùng dự phòng, IP egress được đối tác cho phép.
:::

:::interview "Giảm chi phí chạy Kubernetes mà không ảnh hưởng độ tin cậy thế nào?"
Hiển thị chi phí theo đội trước (OpenCost, phân bổ theo requests). Lãng phí lớn nhất là requests thừa: định cỡ theo p95 dùng thực từ VPA khuyến nghị qua PR có duyệt. Rồi bin packing: consolidation, đa dạng loại máy, giảm DaemonSet nặng. Giá đơn vị: spot cho workload chịu gián đoạn (preview, worker, một phần replica không trạng thái) với shutdown sạch và PDB đúng, ARM với image đa kiến trúc, cam kết dài hạn cho tải nền. Ngoài compute: log, metric số chiều cao, traffic giữa zone. Mỗi thay đổi theo dõi SLO, giữ dư địa có chủ đích; chi phí đặt cạnh error budget trong báo cáo.
:::

## Key takeaways

- Nền tảng là sản phẩm cạnh tranh với việc tự làm; đo bằng mức sử dụng và thời gian tiết kiệm, không bằng số công cụ.
- Golden path gói mọi bài học vận hành thành mặc định; mọi thứ nó tạo ra là code trong Git, có lối thoát có kiểm soát.
- GitOps nhiều cluster bằng ApplicationSet; thay đổi lớp nền tảng đi qua cluster canary, không áp đồng thời.
- Cluster là gia súc: dựng lại từ Terraform, Git và secret manager; dữ liệu ngoài cluster; diễn tập DR đo RTO thật.
- Chi phí: showback, định cỡ requests, bin packing, spot và ARM; mọi cắt giảm gắn với SLO.
