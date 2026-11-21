---
id: art-kubernetes-security
slug: kubernetes-security
title: "Bảo mật Kubernetes: RBAC, workload identity, NetworkPolicy, Pod Security, bí mật"
summary: "Các lớp bảo mật của Kubernetes: RBAC và ServiceAccount, workload identity với cloud, NetworkPolicy, Pod Security Standards và securityContext, quản lý bí mật bằng External Secrets và mã hoá etcd, chỉ chạy image đã ký."
topic: devops
subtopic: "Nâng cao"
level: advanced
readTimeMin: 28
tags: [kubernetes, security, rbac, networkpolicy, pod-security, secrets, workload-identity]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-27, q-devops-28]
relatedArticles: [docker-java-images, cicd-pipeline, infrastructure-as-code, platform-engineering, kubernetes-production-incidents]
---

Cluster Kubernetes mặc định khá "mở": mọi Pod nói chuyện được với mọi Pod, container có thể chạy bằng root, mỗi Pod được gắn sẵn một token gọi API server, và Secret chỉ là base64. Điều đó tiện khi bắt đầu, nhưng nghĩa là một lỗ hổng trong một thư viện của một service (một lỗi deserialize, một lỗi SSRF) có thể trở thành quyền đọc mọi bí mật trong namespace, kết nối thẳng tới database của service khác, hoặc thoát ra node. Bảo mật Kubernetes là xếp nhiều lớp sao cho mỗi lớp giới hạn những gì kẻ tấn công làm được khi lớp trước đã thủng. Bài này đi qua từng lớp, cơ chế bên dưới, và cấu hình chuẩn ShopNow áp cho mọi service.

## 1. Tổng quan: bảo mật Kubernetes là gì và tại sao cần nhiều lớp

Mục này trả lời: kẻ tấn công đi vào cluster theo đường nào, và lớp nào chặn bước nào.

### 1.1 Vấn đề cần giải quyết

Kết quả kiểm tra xâm nhập (pentest) đầu tiên trên cluster của **ShopNow**:

- Từ một lỗi SSRF trong `image-resizer`, người kiểm tra gọi được metadata endpoint của cloud trên node, lấy được thông tin xác thực của role gắn với **node**, có quyền đọc mọi bucket.
- Token ServiceAccount mặc định của Pod có quyền `list secrets` trong namespace (do một RoleBinding quá rộng từ thời thử nghiệm), đọc được mật khẩu database của mọi service.
- Từ Pod bị chiếm, kết nối thẳng tới PostgreSQL của `payment-service` ở namespace khác: không có gì chặn.
- Ba service chạy container bằng root, một service có `privileged: true` "để debug".
- Image được kéo từ bất kỳ registry nào, không kiểm tra chữ ký.

### 1.2 Các lớp bảo mật

1. **Truy cập API server**: ai (người, pipeline, Pod) được làm gì với tài nguyên Kubernetes: xác thực, **RBAC**, admission.
2. **Danh tính workload với bên ngoài**: Pod gọi API cloud bằng danh tính riêng, ngắn hạn (**workload identity**), không dùng khoá cố định hay quyền của node.
3. **Mạng**: Pod nào được nói chuyện với Pod nào (**NetworkPolicy**).
4. **Cô lập container**: container chạy với quyền tối thiểu (**Pod Security Standards**, `securityContext`).
5. **Bí mật**: lưu, phân phối, xoay vòng an toàn.
6. **Chuỗi cung ứng**: chỉ chạy image đã ký từ nguồn tin cậy, không có lỗ hổng nghiêm trọng.
7. **Phát hiện**: audit log, giám sát hành vi lúc chạy.

Hình dung toà nhà văn phòng: thẻ ra vào quyết định tầng nào bạn lên được (RBAC); mỗi phòng có khoá riêng, không phải một chìa mở tất cả (workload identity); hành lang có cửa ngăn giữa các khu (NetworkPolicy); nhân viên không được mang dụng cụ phá khoá vào (Pod Security); két sắt có nhật ký mở (bí mật); hàng hoá chỉ nhận từ nhà cung cấp có niêm phong (image đã ký); camera ghi lại mọi thứ (audit).

### 1.3 Mục tiêu

- **Quyền tối thiểu** cho mọi danh tính: người, pipeline, Pod.
- **Giới hạn phạm vi** khi một Pod bị chiếm: không lan sang service khác, không lên node, không lấy được quyền cloud rộng.
- **Không bí mật dài hạn** trong image, Git, biến CI.
- **Chính sách thực thi tự động**, không dựa vào review của người.
- **Truy vết được** ai làm gì.

### 1.4 Khi nào làm ít hơn

Cluster cá nhân để học: không cần. Cluster dùng chung bởi nhiều đội hoặc có dữ liệu người dùng: mọi lớp ở bài này là tối thiểu. Lưu ý Kubernetes **không** phải ranh giới cô lập mạnh giữa các bên không tin nhau (multi-tenant thù địch); khi đó cần cluster riêng hoặc runtime cô lập mạnh hơn (gVisor, Kata Containers).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources), [Bảo mật giữa các service](service-to-service-security).

- **Mục 2**: thuật ngữ.
- **Mục 3**: đường đi của một request tới API server; RBAC và ServiceAccount; workload identity; NetworkPolicy; Pod Security và securityContext; bí mật; chính sách image; audit và phát hiện.
- **Mục 4**: cấu hình chuẩn của ShopNow cho từng lớp, quy trình áp dụng dần, kiểm tra.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **RBAC** | Phân quyền theo vai trò trên tài nguyên Kubernetes | Role cho phép `get configmaps` |
| **Role / ClusterRole** | Tập quyền trong namespace / toàn cluster | `view`, `edit`, `admin` có sẵn |
| **RoleBinding** | Gán Role cho người, nhóm, ServiceAccount | Đội orders có `edit` ở `shopnow` |
| **ServiceAccount** | Danh tính của Pod khi gọi API server | `order-service` |
| **Bound token** | Token ServiceAccount có hạn, gắn với Pod | Hết hạn sau 1 giờ, tự làm mới |
| **Workload identity** | Ánh xạ ServiceAccount sang danh tính cloud | IRSA, EKS Pod Identity, GKE Workload Identity |
| **NetworkPolicy** | Luật cho phép traffic vào ra của Pod | Chỉ `order-service` tới `orders-db` |
| **Pod Security Standards** | Ba mức: privileged, baseline, restricted | Áp theo nhãn namespace |
| **securityContext** | Thiết lập bảo mật của Pod, container | `runAsNonRoot`, `readOnlyRootFilesystem` |
| **External Secrets** | Đồng bộ bí mật từ secret manager vào Secret | AWS Secrets Manager, Vault |
| **Admission controller** | Chặn hoặc sửa đối tượng trước khi lưu | Kyverno, ValidatingAdmissionPolicy |

**Mô hình tư duy:** **giả định một Pod đã bị chiếm và hỏi "từ đây kẻ tấn công đi được tới đâu?"**. Mỗi lớp bảo mật cắt một hướng đi: RBAC cắt đường lên API server, workload identity cắt đường lấy quyền cloud rộng, NetworkPolicy cắt đường sang Pod khác, Pod Security cắt đường xuống node. Thiết kế tốt khi câu trả lời là "chỉ tới những gì service đó vốn được phép".

## 3. Cơ chế hoạt động

Mục này đi qua từng lớp: cơ chế thực thi nằm ở đâu và mặc định của nó là gì.

### 3.1 Đường đi của một request tới API server

Mọi thao tác (`kubectl`, controller, Pod gọi API) đi qua ba bước:

1. **Xác thực** (authentication): ai đang gọi. Người dùng thường qua OIDC (SSO của công ty) hoặc cơ chế của cloud; Pod qua token ServiceAccount; thành phần hệ thống qua chứng chỉ.
2. **Phân quyền** (authorization): người này có được làm động từ này (`get`, `list`, `create`, `delete`...) trên tài nguyên này, trong namespace này không. RBAC là cơ chế chính; mặc định **từ chối** mọi thứ không được cho phép rõ.
3. **Admission**: các controller **mutating** (sửa đối tượng, ví dụ thêm sidecar, giá trị mặc định) rồi **validating** (chấp nhận hoặc từ chối, ví dụ Pod Security Admission, Kyverno). Chỉ đối tượng qua được mới được lưu vào etcd.

### 3.2 RBAC và ServiceAccount

RBAC chỉ có quyền **cho phép**, không có quyền "cấm"; quyền là hợp của mọi binding. Các quyền nguy hiểm cần soi kỹ:

- `get`/`list`/`watch` trên `secrets`: đọc mọi bí mật trong phạm vi. `list` trả về cả nội dung.
- `create` trên `pods` (hoặc Deployment, Job): tạo Pod chạy bằng **bất kỳ** ServiceAccount nào trong namespace, gắn bất kỳ Secret nào, nên tương đương với mọi quyền của namespace.
- `escalate`, `bind`, `impersonate`: tự nâng quyền.
- `nodes/proxy`, `pods/exec`: chạy lệnh trong container hoặc qua kubelet.
- Ký tự đại diện `*` trên tài nguyên hoặc động từ.

ServiceAccount:

- Mỗi namespace có ServiceAccount `default`; Pod không khai báo sẽ dùng nó.
- Token được gắn vào Pod dạng **projected volume**, có hạn (mặc định khoảng một giờ, kubelet tự làm mới), gắn với Pod cụ thể; từ Kubernetes 1.24 không còn tự tạo Secret token dài hạn.
- Phần lớn ứng dụng **không cần** gọi API server: đặt `automountServiceAccountToken: false` để Pod bị chiếm cũng không có token.

### 3.3 Workload identity

Vấn đề: Pod cần gọi S3, SQS, Secrets Manager. Ba cách, từ tệ tới tốt:

1. **Access key trong Secret**: dài hạn, lộ là mất, khó xoay vòng.
2. **Quyền của node** (instance role): mọi Pod trên node có cùng quyền; Pod bị chiếm gọi metadata endpoint lấy được (sự cố ở mục 1.1).
3. **Workload identity**: mỗi ServiceAccount ánh xạ tới một role riêng, thông tin xác thực ngắn hạn.

Cơ chế (theo kiểu IRSA trên AWS; GKE và Azure tương tự về ý tưởng):

```flow
title: Pod gọi API cloud bằng workload identity, không có khoá cố định
actors: kubelet, order-service Pod, Cloud STS, S3
kubelet -> order-service Pod: gắn token ServiceAccount có audience cloud, hạn 1 giờ | Token do API server ký, issuer là OIDC của cluster.
order-service Pod -> Cloud STS: SDK đổi token lấy role orders-s3-reader (AssumeRoleWithWebIdentity)
Cloud STS -> Cloud STS: kiểm chữ ký qua khoá công khai OIDC của cluster; điều kiện: đúng namespace và ServiceAccount
Cloud STS --> order-service Pod: thông tin xác thực tạm, hạn 1 giờ
order-service Pod -> S3: đọc s3://shopnow-invoices/ bằng thông tin tạm
S3 --> order-service Pod: 200
order-service Pod -x S3: thử đọc bucket khác: AccessDenied | Role chỉ có quyền tối thiểu cho service này.
note Cloud STS: không có khoá dài hạn nào để lộ; token của Pod khác không thoả điều kiện ServiceAccount
```

Kèm theo: **chặn Pod truy cập metadata endpoint của node** (IMDSv2 với giới hạn hop bằng 1 trên AWS, hoặc NetworkPolicy chặn địa chỉ metadata), để Pod không lấy được quyền của node. EKS Pod Identity là cơ chế mới hơn với cấu hình đơn giản hơn IRSA; chi tiết phía AWS ở bài [IAM nâng cao](aws-iam-advanced).

### 3.4 NetworkPolicy

Mặc định Kubernetes cho mọi Pod nói chuyện với mọi Pod. NetworkPolicy thay đổi điều đó **theo Pod được chọn**:

1. Pod không bị policy nào chọn: mọi traffic được phép.
2. Pod bị ít nhất một policy có loại `Ingress` chọn: chỉ traffic vào khớp với **một trong** các luật `ingress` của các policy đó được phép (hợp các luật). Tương tự cho `Egress`.
3. Luật chọn nguồn/đích theo nhãn Pod, nhãn namespace, hoặc dải IP; kèm cổng.

Thực thi do **plugin mạng (CNI)**: Calico, Cilium, hoặc CNI của cloud có bật tính năng policy. CNI không hỗ trợ thì policy được lưu nhưng **không có tác dụng**, không báo lỗi.

```flow
title: NetworkPolicy chặn Pod bị chiếm quyền gọi database
actors: image-resizer Pod, CNI, orders-db Pod, order-service Pod
note CNI: policy: default-deny cho namespace orders-data; orders-db chỉ nhận từ Pod nhãn app=order-service cổng 5432
image-resizer Pod -> CNI: SYN tới orders-db:5432 (Pod đã bị chiếm qua lỗi SSRF)
CNI -> CNI: nguồn có nhãn app=image-resizer: không khớp luật ingress nào
CNI -x image-resizer Pod: gói tin bị bỏ: kết nối timeout | Kẻ tấn công không chạm được database.
order-service Pod -> CNI: SYN tới orders-db:5432
CNI -> orders-db Pod: khớp luật: chuyển tiếp
orders-db Pod --> order-service Pod: kết nối thành công
image-resizer Pod -x CNI: thử egress ra internet tới máy chủ lạ: bị chặn bởi egress policy
```

NetworkPolicy là lớp 3–4 (IP, cổng). Kiểm soát theo danh tính dịch vụ và mã hoá giữa các service (mTLS) do service mesh đảm nhận (bài [Bảo mật giữa các service](service-to-service-security)).

### 3.5 Pod Security Standards và securityContext

Ba mức chuẩn:

- **Privileged**: không hạn chế.
- **Baseline**: chặn những thứ leo thang rõ ràng: `privileged`, dùng namespace của host (`hostNetwork`, `hostPID`), `hostPath`, thêm capability nguy hiểm.
- **Restricted**: thêm yêu cầu chạy không root, không leo thang quyền (`allowPrivilegeEscalation: false`), bỏ mọi capability, seccomp `RuntimeDefault`.

**Pod Security Admission** (có sẵn) thực thi theo nhãn namespace với ba chế độ: `enforce` (từ chối), `audit` (ghi vào audit log), `warn` (cảnh báo người dùng). Muốn chính sách chi tiết hơn (bắt buộc `readOnlyRootFilesystem`, chỉ registry nội bộ), dùng Kyverno, OPA Gatekeeper hoặc ValidatingAdmissionPolicy (CEL, có sẵn).

Ý nghĩa từng thiết lập: container root + lỗ hổng runtime là con đường thoát ra node; `readOnlyRootFilesystem` ngăn kẻ tấn công ghi công cụ vào container; bỏ capability (`NET_RAW`) ngăn giả mạo gói tin; seccomp chặn những syscall hiếm dùng thường xuất hiện trong khai thác lỗ hổng kernel.

### 3.6 Bí mật

Secret của Kubernetes: base64, lưu trong etcd. Các lớp bảo vệ:

1. **Mã hoá at-rest** etcd bằng nhà cung cấp KMS (envelope encryption: khoá dữ liệu mã hoá Secret, khoá KMS mã hoá khoá dữ liệu). Dịch vụ Kubernetes quản lý thường có tuỳ chọn bật.
2. **RBAC chặt** trên `secrets`: chỉ ServiceAccount cần dùng, không ai có `list` rộng.
3. **Nguồn sự thật bên ngoài**: secret manager (AWS Secrets Manager, Vault, GCP Secret Manager) với kiểm soát truy cập, audit, xoay vòng.
4. **Phân phối**:
   - **External Secrets Operator**: đồng bộ từ secret manager thành Secret của Kubernetes theo chu kỳ; ứng dụng dùng Secret như bình thường.
   - **Secrets Store CSI Driver**: gắn bí mật thẳng thành file trong Pod, không nhất thiết tạo Secret.
   - **Sealed Secrets**: mã hoá Secret bằng khoá công khai để commit vào Git, controller trong cluster giải mã.

Không bao giờ: bí mật trong image, trong ConfigMap, trong biến môi trường in ra log, trong Git dạng rõ hoặc base64. Nguyên lý mã hoá và quản lý khoá ở bài [Mật mã và quản lý bí mật](cryptography-secrets).

### 3.7 Chính sách image

- Chỉ cho phép image từ **registry nội bộ** hoặc danh sách tin cậy.
- Chỉ cho phép image **đã ký** bởi pipeline (cosign keyless với danh tính của workflow CI), kiểm tra lúc admission (Kyverno `verifyImages`, Sigstore policy-controller).
- Tham chiếu image theo **digest** hoặc tag bất biến; cấm `latest`.
- Quét lỗ hổng trong CI (bài [Pipeline CI/CD](cicd-pipeline)) và quét lại định kỳ image đang chạy vì lỗ hổng mới được công bố hằng ngày.

### 3.8 Audit và phát hiện

- **Audit log** của API server: ai gọi gì, khi nào, kết quả; gửi về hệ thống log tập trung, cảnh báo trên sự kiện nhạy cảm (đọc Secret ngoài ServiceAccount dự kiến, tạo RoleBinding, `exec` vào Pod production).
- **Giám sát lúc chạy** (Falco, Tetragon): phát hiện hành vi bất thường trong container: mở shell, ghi vào thư mục hệ thống, kết nối ra ngoài bất thường.

### 3.9 Bảo vệ node và control plane

Các lớp trên giới hạn Pod; lớp cuối cùng là chính node và control plane:

- **API server không mở ra internet** khi có thể (endpoint riêng, hoặc giới hạn dải IP được truy cập); mọi truy cập của người đi qua SSO và VPN hoặc proxy có xác thực.
- **kubelet** chỉ chấp nhận yêu cầu đã xác thực và phân quyền (không bật chế độ ẩn danh); cổng của kubelet không truy cập được từ Pod thông thường.
- **etcd** chỉ control plane truy cập được, có mã hoá đường truyền; ai đọc được etcd là đọc được mọi Secret bất kể RBAC.
- **Node tối giản**: hệ điều hành chuyên cho container (Bottlerocket, Container-Optimized OS, Flatcar), không SSH, cập nhật bằng cách thay node thay vì vá tại chỗ; quyền vào node qua công cụ quản lý phiên có ghi log.
- **Tách node theo mức nhạy cảm**: workload xử lý dữ liệu thanh toán chạy trên node pool riêng (taint và nhãn chọn node), để một Pod bị chiếm ở node chung không ở cùng máy với dữ liệu nhạy cảm.
- **Runtime cô lập mạnh** (gVisor, Kata) cho workload chạy code không tin cậy (ví dụ xử lý file người dùng tải lên), đánh đổi hiệu năng.

Với dịch vụ Kubernetes quản lý, nhà cung cấp lo phần lớn control plane; trách nhiệm của đội là cấu hình truy cập API server, node và mọi thứ chạy trên đó.

## 4. Sử dụng trong thực tế

### 4.1 RBAC cho người và pipeline

```yaml
# Đội orders: sửa được ứng dụng trong namespace của mình, không đọc Secret
apiVersion: rbac.authorization.k8s.io/v1
kind: Role
metadata: { name: app-developer, namespace: shopnow-orders }
rules:
  - apiGroups: ["", "apps", "autoscaling"]
    resources: [pods, pods/log, deployments, replicasets, services, configmaps, horizontalpodautoscalers]
    verbs: [get, list, watch]
  - apiGroups: [""]
    resources: [pods/portforward]
    verbs: [create]
---
apiVersion: rbac.authorization.k8s.io/v1
kind: RoleBinding
metadata: { name: orders-team, namespace: shopnow-orders }
subjects: [ { kind: Group, name: "sso:team-orders" } ]
roleRef: { kind: Role, name: app-developer, apiGroup: rbac.authorization.k8s.io }
```

Quy tắc ShopNow:

- Người dùng xác thực qua SSO, quyền gán theo **nhóm**, không theo cá nhân.
- Production: người chỉ có quyền **đọc** (không Secret); mọi thay đổi qua GitOps, Argo CD là danh tính duy nhất có quyền ghi.
- `exec` vào Pod production chỉ qua quyền break-glass có thời hạn, ghi audit và thông báo vào kênh bảo mật.
- Không ai dùng tài khoản admin hằng ngày; tài khoản admin chỉ cho đội nền tảng, có MFA.
- Rà soát quyền định kỳ bằng công cụ liệt kê quyền hiệu lực (`kubectl auth can-i --list --as=...`, rbac-tool).

### 4.2 ServiceAccount và workload identity cho mỗi service

```yaml
apiVersion: v1
kind: ServiceAccount
metadata:
  name: order-service
  namespace: shopnow-orders
  annotations:
    eks.amazonaws.com/role-arn: arn:aws:iam::123456789012:role/shopnow-order-service   # IRSA
automountServiceAccountToken: false        # mặc định không gắn token API server
```

Trong Deployment: `serviceAccountName: order-service`. Token cho cloud được gắn qua projected volume riêng với audience của STS (webhook của EKS làm tự động khi có annotation), độc lập với token API server.

Role cloud của mỗi service có trust policy giới hạn **đúng** `system:serviceaccount:shopnow-orders:order-service`, và quyền chỉ tới tài nguyên của service đó. Module Terraform `service-identity` tạo cặp ServiceAccount và role cùng lúc (bài [Hạ tầng bằng code](infrastructure-as-code)).

### 4.3 NetworkPolicy mặc định từ chối

```yaml
# 1. Mặc định từ chối mọi traffic vào và ra trong namespace
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata: { name: default-deny, namespace: shopnow-orders }
spec:
  podSelector: {}
  policyTypes: [Ingress, Egress]
---
# 2. Cho phép mọi Pod gọi DNS
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata: { name: allow-dns, namespace: shopnow-orders }
spec:
  podSelector: {}
  policyTypes: [Egress]
  egress:
    - to: [ { namespaceSelector: { matchLabels: { kubernetes.io/metadata.name: kube-system } },
              podSelector: { matchLabels: { k8s-app: kube-dns } } } ]
      ports: [ { protocol: UDP, port: 53 }, { protocol: TCP, port: 53 } ]
---
# 3. order-service: nhận từ ingress controller, gọi database và Kafka
apiVersion: networking.k8s.io/v1
kind: NetworkPolicy
metadata: { name: order-service, namespace: shopnow-orders }
spec:
  podSelector: { matchLabels: { app.kubernetes.io/name: order-service } }
  policyTypes: [Ingress, Egress]
  ingress:
    - from: [ { namespaceSelector: { matchLabels: { kubernetes.io/metadata.name: ingress-nginx } } } ]
      ports: [ { port: 8080 } ]
  egress:
    - to: [ { ipBlock: { cidr: 10.20.0.0/16 } } ]   # subnet database và Kafka
      ports: [ { port: 5432 }, { port: 9092 } ]
```

Điểm quyết định:

- Default-deny cả **egress**: Pod bị chiếm không gửi dữ liệu ra ngoài hay tải công cụ về được.
- Luôn kèm policy cho DNS, nếu không mọi thứ hỏng ngay (lỗi phân giải tên khó đoán nguyên nhân).
- Cho phép từ namespace của Prometheus vào cổng metric.
- Áp dần: bật policy ở staging, dùng công cụ quan sát luồng (Cilium Hubble, log của CNI) để liệt kê luồng thật trước khi viết luật.

### 4.4 securityContext và Pod Security chuẩn

```yaml
# Nhãn namespace
metadata:
  labels:
    pod-security.kubernetes.io/enforce: restricted
    pod-security.kubernetes.io/warn: restricted
---
# Trong template Pod
spec:
  securityContext:
    runAsNonRoot: true
    runAsUser: 10001
    fsGroup: 10001
    seccompProfile: { type: RuntimeDefault }
  containers:
    - name: order-service
      securityContext:
        allowPrivilegeEscalation: false
        readOnlyRootFilesystem: true
        capabilities: { drop: [ ALL ] }
      volumeMounts:
        - { name: tmp, mountPath: /tmp }      # Spring Boot và Tomcat cần thư mục tạm ghi được
  volumes:
    - { name: tmp, emptyDir: { sizeLimit: 256Mi } }
```

Với Java: `readOnlyRootFilesystem` cần `/tmp` ghi được (Tomcat tạo thư mục làm việc, JVM ghi file perf); heap dump khi OOM cần trỏ vào volume ghi được. Image đã chạy bằng user không root (bài [Image Java](docker-java-images)), `runAsUser` khớp với user trong image.

### 4.5 Bí mật qua External Secrets

```yaml
apiVersion: external-secrets.io/v1
kind: ExternalSecret
metadata: { name: order-db, namespace: shopnow-orders }
spec:
  refreshInterval: 1h
  secretStoreRef: { kind: ClusterSecretStore, name: aws-secrets-manager }
  target: { name: order-db }                 # Secret Kubernetes được tạo
  data:
    - secretKey: password
      remoteRef: { key: prod/orders/db, property: password }
```

Quy trình:

1. Bí mật nằm trong secret manager, tạo bởi Terraform hoặc dịch vụ database (không ai gõ tay).
2. External Secrets (danh tính riêng, chỉ đọc đúng đường dẫn `prod/orders/*` cho namespace này) đồng bộ thành Secret.
3. Ứng dụng đọc qua biến môi trường hoặc file.
4. Xoay vòng: secret manager đổi mật khẩu; External Secrets cập nhật Secret; Deployment được khởi động lại có kiểm soát (annotation hash hoặc công cụ như Reloader) để nhận giá trị mới. Database hỗ trợ hai mật khẩu song song trong lúc chuyển để không gián đoạn.

Mã hoá etcd bằng KMS được bật ở mức cluster (Terraform). Chi tiết dịch vụ phía AWS ở bài [KMS và Secrets Manager](aws-kms-secrets).

### 4.6 Chỉ chạy image đã ký

```yaml
apiVersion: kyverno.io/v1
kind: ClusterPolicy
metadata: { name: verify-shopnow-images }
spec:
  validationFailureAction: Enforce
  rules:
    - name: signed-by-ci
      match: { any: [ { resources: { kinds: [ Pod ], namespaces: [ "shopnow-*" ] } } ] }
      verifyImages:
        - imageReferences: [ "ghcr.io/shopnow/*" ]
          attestors:
            - entries:
                - keyless:
                    issuer: https://token.actions.githubusercontent.com
                    subject: "https://github.com/shopnow/platform-workflows/.github/workflows/java-service.yml@refs/tags/v*"
```

Chỉ image được ký bởi **đúng workflow dùng chung** của ShopNow, chạy từ tag phát hành, mới được chạy. Một chính sách khác từ chối image ngoài danh sách registry cho phép. Bật ở chế độ `Audit` hai tuần để phát hiện ngoại lệ trước khi chuyển `Enforce`.

### 4.7 Áp dụng dần trên cluster đang chạy

Thứ tự ShopNow làm sau pentest, mỗi bước vài tuần:

1. **Chặn metadata endpoint** của node và chuyển mọi service sang workload identity (rủi ro lớn nhất, ít ảnh hưởng ứng dụng).
2. **Gỡ RoleBinding rộng**, tắt automount token cho Pod không cần.
3. **Pod Security** `warn` và `audit` ở mức restricted cho mọi namespace, sửa từng service; rồi `enforce`.
4. **NetworkPolicy**: quan sát luồng, viết policy theo service, default-deny theo từng namespace.
5. **External Secrets** thay Secret tạo tay; xoay vòng mọi bí mật cũ (giả định đã lộ).
6. **Ký và kiểm chữ ký image**, `Audit` rồi `Enforce`.

Mỗi bước có tiêu chí xong đo được (số Pod vi phạm Pod Security bằng 0, số Secret không do External Secrets quản lý bằng 0).

Trong suốt quá trình, đội bảo mật và đội nền tảng họp ngắn hằng tuần với đại diện các đội ứng dụng: phần lớn khó khăn không nằm ở cấu hình mà ở việc tìm ra service nào thực sự cần quyền gì, và câu trả lời luôn nằm ở đội sở hữu service đó chứ không ở người viết chính sách.

### 4.8 Kiểm tra bảo mật tự động trong pipeline và cluster

Chính sách chỉ có giá trị khi được kiểm tra liên tục. ShopNow có ba vòng kiểm tra:

1. **Trong PR**: manifest đã render (Kustomize, Helm) được chạy qua Kyverno CLI hoặc Conftest với **cùng bộ chính sách** đang áp trên cluster; vi phạm hiện ngay trong PR thay vì lúc Argo CD đồng bộ thất bại. Quét Terraform tìm cấu hình rủi ro (cluster mở API ra internet, etcd không mã hoá).
2. **Sau mỗi thay đổi cluster** (nâng phiên bản, đổi CNI, đổi chính sách): một bộ test chạy Pod thử trong namespace riêng và khẳng định:
   - Pod chạy root bị từ chối; Pod `privileged` bị từ chối.
   - Pod trong namespace A không kết nối được tới database của namespace B.
   - Pod không gọi được metadata endpoint của node.
   - Image không ký bị từ chối.
   - Token ServiceAccount mặc định không có trong Pod.
3. **Liên tục**: báo cáo hằng ngày liệt kê RoleBinding có quyền nguy hiểm, Secret không do External Secrets quản lý, namespace thiếu nhãn Pod Security hoặc thiếu default-deny, image đang chạy có CVE nghiêm trọng. Mỗi mục có chủ sở hữu và hạn xử lý.

Bộ test ở bước 2 là thứ đã phát hiện, sau một lần nâng cấp CNI, rằng tính năng policy bị tắt trong cấu hình mới: không có nó, cluster đã chạy hai tuần không có NetworkPolicy nào có tác dụng mà không ai biết.

### 4.9 Truy cập khẩn cấp mà vẫn kiểm soát

Quyền tối thiểu không được làm tê liệt việc xử lý sự cố. Quy trình break-glass của ShopNow:

1. Người trực yêu cầu quyền nâng cao qua công cụ cấp quyền tạm thời, ghi lý do và mã sự cố.
2. Hệ thống cấp nhóm SSO `prod-breakglass` trong 2 giờ, tự gỡ khi hết hạn; người thứ hai được thông báo (không cần duyệt trước để không chậm xử lý).
3. Nhóm này có quyền `exec`, đọc log và mô tả mọi tài nguyên, xoá Pod; vẫn **không** có quyền đọc Secret và sửa RBAC.
4. Mọi thao tác trong thời gian này được đánh dấu trong audit log và tổng hợp vào báo cáo sau sự cố.
5. Thay đổi cấu hình làm trong lúc khẩn cấp (ví dụ tăng tài nguyên) phải được đưa vào Git trong ngày, nếu không Argo CD sẽ hoàn tác.

Thay vì `exec` vào container production (image distroless không có shell), ưu tiên **ephemeral container** gắn tạm một image công cụ vào Pod để điều tra; quyền tạo ephemeral container cũng nằm trong nhóm break-glass.

## 5. Bẫy thường gặp và sự cố

### 5.1 Pod lấy quyền của node qua metadata endpoint

- **Triệu chứng:** audit cloud thấy role của node gọi API lạ (liệt kê bucket) từ IP của node.
- **Nguyên nhân gốc:** Pod bị chiếm gọi metadata endpoint; node role có quyền rộng.
- **Khắc phục ngay:** thu hồi phiên, giới hạn node role ở mức tối thiểu cho kubelet.
- **Phòng ngừa:** workload identity cho mọi service; IMDSv2 hop limit 1 hoặc chặn bằng NetworkPolicy.

### 5.2 NetworkPolicy không có tác dụng

- **Triệu chứng:** đã áp default-deny nhưng Pod vẫn kết nối được mọi nơi.
- **Nguyên nhân gốc:** CNI không hỗ trợ NetworkPolicy, hoặc tính năng policy chưa bật.
- **Khắc phục ngay:** bật chế độ policy của CNI hoặc cài CNI hỗ trợ.
- **Phòng ngừa:** bài kiểm tra tự động: Pod thử kết nối tới đích bị cấm phải thất bại, chạy sau mỗi lần nâng cấp cluster.

### 5.3 Default-deny làm sập service vì DNS

- **Triệu chứng:** sau khi áp policy, mọi service trong namespace báo lỗi `UnknownHostException`.
- **Nguyên nhân gốc:** egress bị chặn cả tới DNS của cluster.
- **Khắc phục ngay:** thêm policy cho phép DNS.
- **Phòng ngừa:** policy DNS là một phần của gói default-deny; áp ở staging trước.

### 5.4 Quyền `create pods` bị coi nhẹ

- **Triệu chứng:** pentest dùng quyền tạo Job của pipeline cũ để tạo Pod gắn ServiceAccount có quyền đọc Secret.
- **Nguyên nhân gốc:** quyền tạo workload tương đương mọi quyền của namespace.
- **Khắc phục ngay:** thu hồi quyền tạo workload trực tiếp của pipeline.
- **Phòng ngừa:** chỉ Argo CD có quyền ghi; rà soát quyền định kỳ; cảnh báo khi RoleBinding mới được tạo.

:::pitfall Base64 không phải mã hoá
Commit file Secret YAML vào Git "vì đã mã hoá base64" tương đương commit mật khẩu dạng rõ: ai đọc repo đều giải được trong một lệnh, và lịch sử Git giữ nó mãi mãi. Dùng External Secrets hoặc Sealed Secrets; bí mật đã lỡ commit phải được xoay vòng, xoá khỏi lịch sử là không đủ.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách cấp quyền cloud cho Pod | Ưu điểm | Nhược điểm |
|---|---|---|
| Access key trong Secret | Đơn giản | Dài hạn, lộ là mất, khó xoay vòng |
| Quyền của node | Không cần cấu hình | Mọi Pod chung quyền; Pod bị chiếm lấy được |
| Workload identity | Ngắn hạn, theo từng service | Cấu hình OIDC, trust policy |

| Cách phân phối bí mật | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| External Secrets | Ứng dụng không đổi, nguồn tập trung | Bí mật vẫn nằm trong etcd | Mặc định |
| Secrets Store CSI | Không cần Secret trong etcd | Chỉ có dưới dạng file, phụ thuộc driver | Yêu cầu cao, không muốn bí mật trong etcd |
| Sealed Secrets | Bí mật mã hoá trong Git | Khoá controller là điểm quan trọng; xoay vòng thủ công | Không có secret manager |
| Ứng dụng đọc thẳng secret manager | Không qua Kubernetes | Code phụ thuộc nhà cung cấp | Bí mật động, xoay vòng thường xuyên |

| Công cụ chính sách | Ưu điểm | Nhược điểm |
|---|---|---|
| Pod Security Admission | Có sẵn, đơn giản | Chỉ ba mức cố định |
| ValidatingAdmissionPolicy (CEL) | Có sẵn, không thêm thành phần | Không sửa đối tượng, không kiểm chữ ký image |
| Kyverno / Gatekeeper | Mạnh, có kiểm chữ ký, sinh tài nguyên | Thêm thành phần cần vận hành |

## 7. Vận hành production

- **Benchmark định kỳ**: kube-bench theo CIS Benchmark cho cấu hình cluster; báo cáo hằng tháng.
- **Cảnh báo bảo mật**: RoleBinding hoặc ClusterRoleBinding mới; `exec` vào Pod production; đọc Secret bởi danh tính ngoài danh sách; Pod bị từ chối bởi chính sách (có thể là tấn công hoặc cấu hình sai); hành vi bất thường từ Falco.
- **Xoay vòng**: bí mật database 90 ngày tự động; chứng chỉ do cert-manager; token người dùng ngắn hạn qua SSO.
- **Nâng cấp**: cluster và addon theo chu kỳ hỗ trợ; quét lỗ hổng image đang chạy hằng ngày, CVE nghiêm trọng có SLA vá 7 ngày.
- **Kiểm tra**: pentest hằng năm; bài kiểm tra tự động cho NetworkPolicy và Pod Security sau mỗi thay đổi cluster.
- **Phản ứng sự cố**: runbook khi nghi Pod bị chiếm: cô lập bằng NetworkPolicy chặn hết (giữ Pod để điều tra thay vì xoá ngay), chụp lại thông tin, thu hồi thông tin xác thực của ServiceAccount và role cloud liên quan, xoay vòng bí mật mà Pod đọc được.

## 8. Góc phỏng vấn

:::interview "Bảo mật Kubernetes gồm những lớp nào (RBAC, ServiceAccount, NetworkPolicy, Pod Security)?"
Giả định một Pod bị chiếm và cắt từng hướng đi. Truy cập API server: xác thực (SSO, token ServiceAccount có hạn), RBAC quyền tối thiểu theo nhóm (soi kỹ quyền đọc secrets, tạo pods, exec, escalate), admission. ServiceAccount riêng mỗi service, tắt automount token khi không cần. Workload identity để Pod gọi cloud bằng thông tin ngắn hạn theo đúng service, chặn metadata endpoint của node. NetworkPolicy default-deny cả ingress và egress, cho phép DNS và luồng cần thiết; cần CNI hỗ trợ. Pod Security mức restricted: không root, không leo thang, bỏ capability, seccomp, filesystem chỉ đọc. Thêm chính sách chỉ chạy image đã ký, audit log và giám sát lúc chạy.
:::

:::interview "Quản lý bí mật trên Kubernetes thế nào cho an toàn?"
Secret chỉ là base64 trong etcd: bật mã hoá at-rest bằng KMS, RBAC chặt trên secrets (không ai có list rộng). Nguồn sự thật là secret manager có audit và xoay vòng; External Secrets đồng bộ vào Secret, hoặc Secrets Store CSI gắn thẳng file, hoặc Sealed Secrets nếu phải lưu trong Git. Không bí mật trong image, ConfigMap, Git, log. Truy cập cloud dùng workload identity thay cho khoá. Xoay vòng tự động, ứng dụng nhận giá trị mới qua rollout có kiểm soát, database hỗ trợ hai mật khẩu song song lúc chuyển; bí mật lỡ lộ thì xoay vòng ngay.
:::

## Key takeaways

- Giả định một Pod đã bị chiếm; mỗi lớp cắt một hướng đi: API server, cloud, mạng, node.
- RBAC quyền tối thiểu theo nhóm; quyền đọc secrets và tạo pods tương đương quyền rộng.
- Workload identity thay khoá cố định và quyền của node; chặn metadata endpoint.
- NetworkPolicy default-deny cả egress, nhớ DNS, cần CNI hỗ trợ; Pod Security mức restricted.
- Bí mật từ secret manager qua External Secrets, etcd mã hoá KMS; chỉ chạy image đã ký.
