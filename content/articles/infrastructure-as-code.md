---
id: art-infrastructure-as-code
slug: infrastructure-as-code
title: "Hạ tầng bằng code: Terraform state, plan, drift, module và Helm, Kustomize"
summary: "Terraform: provider, state, plan và apply, remote state có khoá, module, nhiều môi trường, drift và import; quản lý manifest Kubernetes bằng Helm và Kustomize; review hạ tầng như review code và policy as code."
topic: devops
subtopic: "Nâng cao"
level: advanced
readTimeMin: 27
tags: [terraform, iac, state, drift, helm, kustomize, policy-as-code]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-25, q-devops-26]
relatedArticles: [devops-fundamentals, cicd-pipeline, kubernetes-security, platform-engineering]
---

"Hạ tầng bằng code" không chỉ là viết file Terraform thay vì bấm console. Nó là cam kết rằng **mọi** thay đổi hạ tầng đi qua review, có lịch sử, tái tạo được, và trạng thái thật luôn khớp với code. Cam kết đó vỡ theo những cách rất cụ thể: hai người `apply` cùng lúc làm hỏng state, một lệnh `plan` đọc lướt bỏ sót dòng "destroy" trên database production, ai đó sửa security group trên console lúc nửa đêm và lần `apply` sau âm thầm hoàn tác. Bài này giải thích Terraform hoạt động thế nào bên dưới (state, đồ thị phụ thuộc, plan), cách tổ chức nhiều môi trường và module, xử lý drift, và phía Kubernetes: khi nào dùng Helm, khi nào Kustomize.

## 1. Tổng quan: hạ tầng bằng code là gì và tại sao cần

Mục này trả lời: IaC giải quyết vấn đề gì, công cụ nào làm gì, và đâu là phần khó thật sự.

### 1.1 Vấn đề cần giải quyết

Hạ tầng của **ShopNow** trước IaC:

- VPC, database, cluster tạo bằng console theo một tài liệu wiki đã lỗi thời; dựng môi trường staging mới mất hai tuần và khác production ở nhiều chỗ không ai biết.
- Không ai trả lời được "ai mở cổng 5432 ra internet, khi nào, vì sao".
- Khôi phục sau khi một node group bị xoá nhầm phải đoán lại cấu hình từ ảnh chụp màn hình.
- Manifest Kubernetes chép tay giữa staging và production, khác nhau ở 40 chỗ, một nửa là vô tình.

### 1.2 Hạ tầng bằng code là gì

Mô tả hạ tầng mong muốn trong file văn bản, lưu trong Git, và để công cụ đưa hạ tầng thật về đúng mô tả:

1. **Khai báo** (declarative): mô tả **trạng thái đích** ("có một database PostgreSQL 16, 2 vCPU, nằm trong subnet riêng"), không mô tả các bước.
2. Công cụ **tính chênh lệch** giữa đích và hiện tại, rồi thực hiện các thao tác cần thiết theo đúng thứ tự phụ thuộc.
3. Thay đổi đi qua **pull request**, review, kiểm tra tự động, như code ứng dụng.

Hình dung bản vẽ kiến trúc của toà nhà kèm nhật ký thi công: bản vẽ là đích, nhật ký ghi cái gì đã xây (state), đội thi công so sánh hai thứ để biết còn phải làm gì. Ai đó tự ý đục tường mà không cập nhật bản vẽ (drift) thì lần thi công sau hoặc xây lại tường, hoặc phải sửa bản vẽ cho khớp.

### 1.3 Công cụ và phạm vi

| Lớp | Công cụ phổ biến | Ví dụ ở ShopNow |
|---|---|---|
| Hạ tầng cloud | Terraform, OpenTofu, Pulumi, CloudFormation | VPC, database, cluster, IAM |
| Manifest Kubernetes | Helm, Kustomize | Deployment, Service, HPA |
| Cấu hình máy | Ansible, cloud-init | Ít dùng khi đã container hoá |
| Chính sách | OPA/Conftest, Checkov, Kyverno | Chặn bucket công khai, Pod chạy root |

### 1.4 Khi nào IaC không đáng công

Thí nghiệm một lần, tài khoản sandbox cá nhân sẽ xoá trong ngày. Với mọi thứ sống quá một tuần hoặc có người khác dùng, IaC rẻ hơn nhiều so với chi phí tái tạo bằng tay sau này. Một ngoại lệ đáng nêu: dữ liệu (nội dung database, object trong bucket) không phải hạ tầng và không quản lý bằng IaC.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Pipeline CI/CD](cicd-pipeline).

- **Mục 2**: thuật ngữ.
- **Mục 3**: mô hình Terraform; state; đồ thị phụ thuộc và plan; remote state và khoá; module; drift; import và refactor; Helm và Kustomize; policy as code.
- **Mục 4**: cấu trúc repo, pipeline plan và apply, đọc plan an toàn, xử lý drift, chia state, Kustomize và Helm ở ShopNow, bí mật trong IaC.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Provider** | Plugin nói chuyện với một API | `aws`, `kubernetes`, `github` |
| **Resource** | Một đối tượng hạ tầng do Terraform quản lý | `aws_db_instance.orders` |
| **Data source** | Đọc thông tin có sẵn, không quản lý | AMI mới nhất, VPC có sẵn |
| **State** | Bản ghi ánh xạ resource trong code với đối tượng thật | `terraform.tfstate` |
| **Backend** | Nơi lưu state | S3, GCS, Terraform Cloud |
| **Plan / apply** | Tính chênh lệch / thực hiện chênh lệch | `+ create`, `~ update`, `- destroy` |
| **Module** | Nhóm resource đóng gói, tái sử dụng | `modules/postgres` |
| **Drift** | Hạ tầng thật lệch khỏi code và state | Sửa tay trên console |
| **Import** | Đưa đối tượng có sẵn vào quản lý | Database tạo tay từ trước |
| **Helm chart** | Gói template manifest + values | `charts/java-service` |
| **Kustomize overlay** | Bản vá trên một bộ manifest gốc | `overlays/production` |

**Mô hình tư duy:** **Terraform là một hàm so sánh ba bên: code (đích), state (những gì Terraform tin là đã tạo), và hạ tầng thật**. Plan đọc cả ba và đề xuất thao tác để thật khớp với code. Mọi sự cố IaC lớn đều là một trong ba bên bị lệch mà không ai biết: state hỏng, hạ tầng bị sửa tay, hoặc code đổi mà người review không thấy hệ quả.

## 3. Cơ chế hoạt động

Mục này đi qua những gì Terraform làm khi chạy `plan` và `apply`, vì sao state là trái tim của nó, và phía manifest Kubernetes.

### 3.1 Mô hình của Terraform

```hcl
resource "aws_security_group" "orders_db" {
  name   = "orders-db"
  vpc_id = module.network.vpc_id                 # phụ thuộc ngầm vào module network
}

resource "aws_db_instance" "orders" {
  identifier             = "orders-prod"
  engine                 = "postgres"
  engine_version         = "16.4"
  instance_class         = "db.r6g.large"
  vpc_security_group_ids = [aws_security_group.orders_db.id]   # phụ thuộc vào security group
  deletion_protection    = true
  lifecycle { prevent_destroy = true }
}
```

Terraform đọc mọi file `.tf`, dựng **đồ thị phụ thuộc** từ các tham chiếu (`aws_security_group.orders_db.id`): database phụ thuộc security group, security group phụ thuộc VPC. Thao tác được thực hiện theo thứ tự topo của đồ thị, song song những nhánh độc lập (mặc định 10 thao tác cùng lúc).

### 3.2 State

State (JSON) ghi, cho mỗi resource trong code: id của đối tượng thật (`orders-prod`), các thuộc tính đã biết, và phụ thuộc. Nó cần thiết vì:

- **Ánh xạ**: API cloud không biết "`aws_db_instance.orders`" là gì; state nối tên trong code với id thật.
- **Biết cái gì cần xoá**: resource bị xoá khỏi code nhưng còn trong state nghĩa là phải destroy.
- **Hiệu năng**: không phải đọc toàn bộ tài khoản cloud để biết mình quản lý gì.

Hệ quả:

- State chứa thuộc tính **nhạy cảm** (mật khẩu database khởi tạo, khoá) ở dạng rõ: phải mã hoá khi lưu, giới hạn quyền đọc.
- State mất hoặc hỏng: Terraform "quên" hạ tầng; lần apply sau có thể cố tạo lại mọi thứ (và va chạm tên) hoặc không quản lý được gì.
- Hai người cùng ghi state: một bản ghi đè bản kia, state mất resource.

### 3.3 Plan và apply

`terraform plan`:

1. **Refresh**: với mỗi resource trong state, gọi API đọc trạng thái thật, cập nhật bản sao trong bộ nhớ.
2. **So sánh** cấu hình trong code với trạng thái vừa đọc, theo từng thuộc tính.
3. Phân loại thay đổi: `+` tạo, `~` sửa tại chỗ, `-` xoá, `-/+` **thay thế** (xoá rồi tạo lại, vì thuộc tính đó không sửa tại chỗ được, ví dụ đổi tên một số loại resource, đổi vùng sẵn sàng).
4. Xuất plan; `-out=plan.bin` lưu plan để apply **đúng** những gì đã review.

`terraform apply plan.bin` thực hiện các thao tác theo đồ thị, cập nhật state sau **mỗi** resource. Apply bị ngắt giữa chừng thì state phản ánh những gì đã xong; chạy lại plan sẽ thấy phần còn lại.

Dòng nguy hiểm nhất trong plan là `-/+` trên resource có dữ liệu: đổi một thuộc tính tưởng vô hại có thể làm Terraform **xoá database và tạo cái mới**. `prevent_destroy` và `deletion_protection` (ở phía cloud) là hai lớp chặn.

```flow
title: terraform plan và apply với remote state có khoá
actors: CI job, State backend, Terraform, Cloud API
CI job -> State backend: lấy khoá state cho môi trường production | Người khác đang giữ khoá thì chờ hoặc thất bại.
State backend --> CI job: khoá cấp, kèm phiên bản state hiện tại
CI job -> Terraform: plan: đọc code, đọc state
Terraform -> Cloud API: refresh: đọc trạng thái thật của 214 resource
Terraform -> Terraform: so sánh: 1 sửa tại chỗ, 0 tạo, 0 xoá; ghi plan.bin
CI job -> CI job: đăng plan lên PR; người review duyệt; merge
CI job -> Terraform: apply plan.bin (đúng plan đã duyệt)
Terraform -> Cloud API: sửa security group orders-db
Terraform -> State backend: ghi state mới (có phiên bản), nhả khoá
note State backend: state sai phiên bản (plan đã cũ vì có apply khác chen vào): apply từ chối, phải plan lại
```

### 3.4 Remote state và khoá

State để trên máy cá nhân không dùng được cho đội. **Backend từ xa**:

- **Lưu trữ** có phiên bản (S3 với versioning, GCS) để khôi phục khi hỏng.
- **Khoá** để chỉ một tiến trình ghi tại một thời điểm. Backend S3 trước đây dùng một bảng DynamoDB làm khoá; từ Terraform 1.10, S3 có thể tự khoá bằng file khoá (`use_lockfile`), và cách dùng DynamoDB được đánh dấu sẽ bỏ.
- **Mã hoá** khi lưu (KMS) và chính sách quyền: chỉ role của pipeline được ghi, rất ít người được đọc.

Khoá kẹt (tiến trình chết khi đang giữ khoá) gỡ bằng `terraform force-unlock <id>`, chỉ sau khi chắc chắn không còn tiến trình nào đang chạy.

Ngoài khoá, apply từ một plan đã lưu còn được bảo vệ bởi kiểm tra phiên bản: plan ghi lại phiên bản state mà nó dựa vào; nếu trong lúc chờ review có một lần apply khác làm state đổi, apply plan cũ bị từ chối. Đây là lý do pipeline luôn plan lại sau khi rebase thay vì dùng plan cũ.

### 3.5 Module và nhiều môi trường

**Module** đóng gói một nhóm resource với đầu vào (variables) và đầu ra (outputs): `modules/postgres` tạo instance, subnet group, parameter group, security group, cảnh báo. Module được đánh phiên bản (tag Git hoặc registry) để môi trường nâng cấp có kiểm soát.

Nhiều môi trường, hai cách chính:

1. **Thư mục riêng mỗi môi trường** (`envs/staging`, `envs/production`), mỗi thư mục một state, gọi cùng module với tham số khác. Rõ ràng, khác biệt hiện ra trong code. ShopNow dùng cách này.
2. **Workspace** của Terraform: cùng code, nhiều state. Gọn nhưng dễ apply nhầm workspace và khó thể hiện khác biệt cấu trúc giữa môi trường.

Chia nhỏ state theo **lớp** và **vòng đời**: mạng (ít đổi), dữ liệu (rủi ro cao), cluster, ứng dụng. State nhỏ thì plan nhanh, phạm vi lỗi nhỏ, quyền tách được; đổi lại cần truyền giá trị giữa state (output của state mạng làm đầu vào của state database, đọc qua data source hoặc `terraform_remote_state`).

### 3.6 Drift

Drift là khi hạ tầng thật khác state và code, thường do sửa tay trên console, script ngoài Terraform, hoặc chính dịch vụ cloud tự đổi (nâng phiên bản nhỏ tự động).

```flow
title: Drift: ai đó sửa tay trên console, plan phát hiện, xử lý
actors: Kỹ sư trực, Cloud console, Drift job, Đội hạ tầng
Kỹ sư trực -> Cloud console: 02:00 mở cổng 5432 cho IP văn phòng để debug khẩn | Không qua PR.
Drift job -> Drift job: 06:00 chạy terraform plan -detailed-exitcode cho mọi state
Drift job -> Drift job: refresh thấy security group có rule lạ: exit code 2 (có thay đổi)
Drift job -> Đội hạ tầng: cảnh báo kèm diff: rule không có trong code
Đội hạ tầng -> Kỹ sư trực: hỏi lý do: debug xong, không còn cần
Đội hạ tầng -> Cloud console: apply code: rule bị gỡ, hạ tầng khớp lại code
note Đội hạ tầng: nếu thay đổi cần giữ: sửa code cho khớp qua PR, rồi plan sạch
Đội hạ tầng -> Đội hạ tầng: postmortem nhỏ: cấp quyền break-glass có ghi log và hết hạn
```

Hai hướng xử lý drift: **hoàn tác** (apply để hạ tầng về đúng code) hoặc **chấp nhận** (sửa code cho khớp thực tế). Không bao giờ để drift tồn tại lâu: lần apply tiếp theo của ai đó sẽ hoàn tác nó vào lúc không ai ngờ. `terraform plan -refresh-only` cho xem riêng phần thực tế lệch so với state.

Thuộc tính mà hệ thống khác cố ý thay đổi (số node do autoscaler điều chỉnh, số replica do HPA) được bỏ qua bằng `lifecycle { ignore_changes = [...] }` để Terraform không đánh nhau với chúng.

### 3.7 Import và refactor

- **Import**: đưa đối tượng tạo tay vào state. Từ Terraform 1.5 có khối `import` khai báo trong code, đi qua plan và review như mọi thay đổi; `plan -generate-config-out` sinh sẵn code từ đối tượng thật làm điểm bắt đầu.
- **Đổi tên, di chuyển resource** trong code (đưa vào module): khối `moved { from = ..., to = ... }` cho Terraform biết đây là cùng một đối tượng; không có nó, plan sẽ là xoá cái cũ, tạo cái mới.
- **Ngừng quản lý mà không xoá**: khối `removed` (Terraform 1.7+) với `destroy = false`.

Sau khi Terraform đổi giấy phép (2023), cộng đồng tách ra **OpenTofu** tương thích ngôn ngữ; các khái niệm ở bài này áp dụng cho cả hai.

### 3.8 Helm và Kustomize

Hai cách quản lý manifest Kubernetes cho nhiều môi trường:

- **Helm**: chart gồm **template** (Go template) và `values.yaml`; `helm install/upgrade` render template với values, áp vào cluster và ghi **release** (lịch sử phiên bản để rollback). Mạnh cho phần mềm đóng gói phân phối cho người khác (ingress-nginx, Prometheus), có logic điều kiện, vòng lặp. Nhược: template khó đọc, lỗi thụt lề YAML, logic ẩn.
- **Kustomize**: không template; **base** là manifest YAML hợp lệ, **overlay** áp bản vá (strategic merge, JSON patch), đổi image, thêm nhãn, sinh ConfigMap có hash. Tích hợp sẵn trong `kubectl apply -k`. Dễ đọc, kết quả dễ đoán; không có logic điều kiện.

Với GitOps (bài [Pipeline CI/CD](cicd-pipeline)), Argo CD render được cả hai; release của Helm khi đó do Argo CD quản lý thay vì lệnh `helm upgrade`.

### 3.9 Policy as code

Kiểm tra tự động trên code hạ tầng trước khi apply:

- **Quét cấu hình**: Checkov, Trivy (cấu hình), tfsec: bucket công khai, database không mã hoá, security group mở `0.0.0.0/0`.
- **Chính sách riêng** bằng OPA/Conftest đánh giá **plan dạng JSON** (`terraform show -json plan.bin`): "không được xoá resource có nhãn `data=critical`", "mọi resource phải có tag `owner`".
- Phía cluster: Kyverno hoặc ValidatingAdmissionPolicy chặn manifest vi phạm lúc áp (bài [Bảo mật Kubernetes](kubernetes-security)).

## 4. Sử dụng trong thực tế

### 4.1 Cấu trúc repo hạ tầng của ShopNow

```text
shopnow-infra/
  modules/
    network/        # VPC, subnet, NAT
    postgres/       # instance, parameter group, cảnh báo
    eks-cluster/    # cluster, node pool, addon
  envs/
    staging/
      network/      main.tf, backend.tf   (state riêng)
      data/         main.tf, backend.tf
      cluster/      main.tf, backend.tf
    production/
      network/ data/ cluster/
  policies/         # Conftest (Rego)
```

```hcl
# envs/production/data/backend.tf
terraform {
  backend "s3" {
    bucket       = "shopnow-tfstate-prod"
    key          = "data/terraform.tfstate"
    region       = "ap-southeast-1"
    encrypt      = true
    use_lockfile = true          # khoá bằng file trên S3 (Terraform 1.10+)
  }
  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 5.80" }
  }
  required_version = ">= 1.10"
}

# envs/production/data/main.tf
module "orders_db" {
  source         = "git::https://github.com/shopnow/shopnow-infra//modules/postgres?ref=postgres-v2.3.0"
  name           = "orders-prod"
  instance_class = "db.r6g.xlarge"
  multi_az       = true
  subnet_ids     = data.terraform_remote_state.network.outputs.private_subnet_ids
}
```

Điểm quyết định:

- State tách theo môi trường và lớp; bucket state production riêng, chỉ role pipeline production được ghi.
- Module ghim phiên bản (`ref=postgres-v2.3.0`); nâng module là một PR riêng có plan.
- Phiên bản provider và Terraform ghim; file `.terraform.lock.hcl` commit vào Git.

### 4.2 Pipeline plan và apply

Quy trình cho mọi thay đổi hạ tầng:

1. PR sửa code trong `envs/production/data`.
2. CI chạy `fmt -check`, `validate`, quét cấu hình (Checkov), rồi `plan -out=plan.bin` với role **chỉ đọc**; chuyển plan sang JSON, chạy Conftest.
3. CI đăng **tóm tắt plan** lên PR: số tạo, sửa, xoá, thay thế; mọi dòng `-` và `-/+` được tô đậm và liệt kê riêng ở đầu.
4. Review bởi ít nhất một người của đội hạ tầng; thay đổi có xoá hoặc thay thế resource dữ liệu cần hai người.
5. Merge: CI chạy `apply plan.bin` với role **ghi** (OIDC, chỉ nhánh `main`, chỉ môi trường production có duyệt); nếu state đã đổi kể từ lúc plan, apply từ chối, phải plan lại.
6. Kết quả apply được đăng lại vào PR để truy vết.

Công cụ như Atlantis hoặc dịch vụ Terraform Cloud/Spacelift tự động hoá các bước này; ShopNow dùng GitHub Actions với workflow dùng chung.

### 4.3 Đọc plan an toàn

Danh sách người review đi qua:

- Có dòng `-` hoặc `-/+` nào không? Với từng dòng: resource có dữ liệu không? Thuộc tính nào gây thay thế (plan ghi `# forces replacement`)?
- Số lượng thay đổi có khớp ý định của PR không? PR "thêm một tag" mà plan sửa 80 resource là dấu hiệu provider nâng phiên bản hoặc drift.
- Có thay đổi IAM hay security group mở rộng quyền không?
- Có thay đổi nào gây gián đoạn (đổi `instance_class` của database là khởi động lại)? Có cần cửa sổ bảo trì không?

```text
# module.orders_db.aws_db_instance.this must be replaced
-/+ resource "aws_db_instance" "this" {
      ~ identifier = "orders-prod" -> "orders-production" # forces replacement
```

Gặp dòng như trên: dừng lại. Đổi tên identifier của database nghĩa là tạo database mới rỗng và xoá cái cũ; `prevent_destroy` sẽ làm plan thất bại, đúng như mong muốn.

### 4.4 Xử lý drift định kỳ

- Job hằng ngày chạy `terraform plan -detailed-exitcode` cho mọi state (role chỉ đọc); exit code 2 nghĩa là có chênh lệch, gửi cảnh báo kèm diff tới kênh của đội sở hữu.
- Mỗi cảnh báo drift phải được đóng trong 2 ngày làm việc: hoàn tác hoặc đưa vào code.
- Quyền sửa trên console production chỉ qua tài khoản **break-glass**: cấp tạm thời, có ghi log, tự hết hạn, và mỗi lần dùng tạo một ticket để đưa thay đổi vào code.
- Thuộc tính do hệ thống khác điều khiển (kích thước node group do autoscaler, mật khẩu do secret manager xoay vòng) được `ignore_changes` có comment giải thích.

### 4.5 Tách và gộp state

Khi state `production/core` của ShopNow lên 900 resource, plan mất 6 phút và mọi thay đổi nhỏ đều phải khoá cả state. Tách thành `network`, `data`, `cluster`:

1. Tạo thư mục state mới với code của phần cần tách.
2. Dùng khối `import` trong state mới cho từng resource (hoặc `terraform state mv` giữa hai state), và khối `removed` với `destroy = false` trong state cũ.
3. Plan cả hai phía phải **không có** tạo hay xoá nào; chỉ khi đó mới apply.
4. Thay tham chiếu trực tiếp bằng output và data source giữa các state.

Kết quả: plan mỗi state dưới 1 phút, đội ứng dụng có quyền ở state `cluster` mà không chạm được `data`.

### 4.6 Kustomize cho ứng dụng, Helm cho phần mềm bên thứ ba

ShopNow chọn:

- **Kustomize** cho service nội bộ (cấu trúc base/overlays ở bài [Pipeline CI/CD](cicd-pipeline)): manifest đọc được trực tiếp, diff trong PR rõ ràng.
- **Helm** cho phần mềm bên thứ ba (ingress controller, cert-manager, Prometheus, Argo CD), với `values` riêng mỗi môi trường, phiên bản chart ghim.
- Một **chart nội bộ** `java-service` cho những đội muốn ít YAML nhất: values gồm tên, image, cổng, tài nguyên; chart sinh Deployment, Service, PDB, HPA, ServiceMonitor theo chuẩn của bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources).

```yaml
# values-production.yaml cho chart java-service
name: order-service
image: { repository: ghcr.io/shopnow/order-service, tag: sha-3f2a1c4 }
resources: { cpu: "1", memory: 1536Mi }
autoscaling: { min: 6, max: 40, targetRps: 120 }
probes: { startupBudgetSeconds: 180 }
```

Kiểm tra trong CI: `helm template` hoặc `kustomize build` cho mọi môi trường, chạy `kubeconform` (đúng schema) và Conftest; diff manifest đã render được đăng lên PR để người review thấy **kết quả** chứ không chỉ thay đổi template.

### 4.7 Bí mật trong IaC

- Không viết bí mật trong file `.tf` hay values: chúng nằm trong Git mãi mãi.
- Database: để dịch vụ cloud tự tạo và quản lý mật khẩu chủ trong secret manager (tuỳ chọn có sẵn ở nhiều dịch vụ database quản lý), Terraform chỉ tham chiếu.
- Khi bắt buộc truyền bí mật, đánh dấu biến `sensitive = true` để không in ra plan; nhớ rằng giá trị vẫn nằm trong state, nên state phải được bảo vệ như bí mật.
- Kubernetes: External Secrets đồng bộ từ secret manager (bài [Bảo mật Kubernetes](kubernetes-security)); không commit Secret YAML, kể cả base64.

### 4.8 Đưa hạ tầng tạo tay vào Terraform

ShopNow có khoảng 150 resource tạo bằng console từ trước khi có IaC. Quy trình đưa chúng vào quản lý mà không làm gián đoạn:

1. **Kiểm kê**: liệt kê resource theo tài khoản và vùng (công cụ kiểm kê của cloud hoặc tag), đánh dấu cái nào còn dùng, cái nào có thể xoá.
2. **Ưu tiên** theo rủi ro: mạng và IAM trước (ảnh hưởng bảo mật), database và cluster sau, thứ ít quan trọng cuối.
3. **Viết khối `import`** cho từng resource, chạy `plan -generate-config-out=generated.tf` để Terraform sinh code từ trạng thái thật.
4. **Dọn code sinh ra**: bỏ thuộc tính mặc định, thay giá trị cứng bằng tham chiếu, chuyển vào module chuẩn khi phù hợp (dùng `moved` nếu đổi địa chỉ).
5. **Plan phải sạch**: không có thay đổi nào ngoài import. Có thay đổi nghĩa là code chưa khớp thực tế; sửa code, không apply cho "khớp".
6. **Apply** để ghi state, rồi xoá các khối `import` (hoặc giữ làm lịch sử, chúng không có tác dụng sau lần đầu).
7. **Khoá console**: sau khi resource đã vào Terraform, gỡ quyền sửa tay tương ứng.

Làm theo từng lô nhỏ trong vài tuần; mỗi lô là một PR có plan sạch. Kết quả quan trọng nhất không phải số resource đã import, mà là con số "resource tạo ngoài Terraform tháng này" giảm về 0.

### 4.9 Dựng lại môi trường từ code

Bài kiểm tra cuối cùng của IaC: dựng một môi trường hoàn chỉnh chỉ từ Git. ShopNow làm mỗi nửa năm với môi trường `dr-test`:

1. Apply lần lượt các state theo thứ tự phụ thuộc: `network` → `data` → `cluster`.
2. Argo CD trên cluster mới đồng bộ toàn bộ ứng dụng từ repo cấu hình.
3. Khôi phục dữ liệu từ snapshot vào database mới (dữ liệu không đến từ code).
4. Chạy smoke test.

Lần đầu mất 2 ngày và phát hiện 11 chỗ phụ thuộc thứ không có trong code: một bản ghi DNS tạo tay, một role IAM do script cũ tạo, một tham số database chỉnh trên console. Lần thứ ba mất 3 giờ. Mỗi chỗ phát hiện được biến thành code hoặc bước được ghi rõ trong runbook khôi phục (bài [Nền tảng cho nhiều đội](platform-engineering)).

### 4.10 Thay đổi hạ tầng có rủi ro: đi qua staging và chia bước

Một số thay đổi không thể chỉ review plan rồi apply:

- **Thay đổi gây khởi động lại** (đổi loại máy database, nâng phiên bản lớn): apply ở staging trước, đo thời gian gián đoạn thật, rồi lên lịch cửa sổ bảo trì cho production; với database quản lý, dùng tuỳ chọn áp dụng trong cửa sổ bảo trì thay vì áp ngay.
- **Thay thế resource có lưu lượng** (load balancer, NAT gateway): dùng `create_before_destroy` để cái mới được tạo và nhận traffic trước khi cái cũ bị xoá; kiểm tra tên không trùng (thường cần hậu tố ngẫu nhiên).
- **Thay đổi quyền IAM thu hẹp**: thêm quyền mới trước, deploy ứng dụng dùng quyền mới, theo dõi log từ chối truy cập vài ngày, rồi mới gỡ quyền cũ; giống expand và contract cho schema.
- **Thay đổi mạng** (route, security group dùng chung): chia thành nhiều PR nhỏ, mỗi PR áp vào một nhóm nhỏ trước.

Nguyên tắc chung: plan cho biết **cái gì** sẽ đổi, không cho biết **hệ quả lúc chạy**; với thay đổi có hệ quả lúc chạy, staging và chia bước là phần còn thiếu.

## 5. Bẫy thường gặp và sự cố

### 5.1 Apply xoá database production

- **Triệu chứng:** sau một PR "đổi tên cho đẹp", database production bị tạo lại rỗng.
- **Nguyên nhân gốc:** đổi thuộc tính gây thay thế; plan có `-/+` nhưng tóm tắt bị đọc lướt.
- **Khắc phục ngay:** khôi phục từ snapshot (database có snapshot tự động và snapshot cuối khi xoá).
- **Phòng ngừa:** `prevent_destroy` và `deletion_protection`; chính sách Conftest chặn xoá resource dữ liệu; tóm tắt plan đặt dòng xoá lên đầu; dùng `moved` khi đổi tên trong code.

### 5.2 State hỏng do hai lần apply song song

- **Triệu chứng:** plan sau đó muốn tạo lại resource đã tồn tại; lỗi trùng tên.
- **Nguyên nhân gốc:** state cục bộ hoặc backend không có khoá; hai người apply cùng lúc, bản ghi sau đè bản trước.
- **Khắc phục ngay:** khôi phục phiên bản state trước từ versioning; import lại resource thiếu.
- **Phòng ngừa:** backend có khoá; chỉ pipeline được apply production.

### 5.3 Lần apply sau hoàn tác sửa tay khẩn cấp

- **Triệu chứng:** sự cố đã sửa bằng console tuần trước quay lại ngay sau một PR không liên quan.
- **Nguyên nhân gốc:** drift không được đưa vào code; apply đưa hạ tầng về đúng code.
- **Khắc phục ngay:** sửa code cho khớp thay đổi cần giữ, apply lại.
- **Phòng ngừa:** job phát hiện drift hằng ngày; mọi thay đổi break-glass có ticket đưa vào code.

### 5.4 Nâng provider làm plan thay đổi hàng loạt

- **Triệu chứng:** PR nhỏ nhưng plan sửa hàng chục resource với giá trị mặc định mới.
- **Nguyên nhân gốc:** phiên bản provider không ghim; CI kéo bản mới có thay đổi mặc định.
- **Khắc phục ngay:** ghim lại phiên bản cũ, plan lại.
- **Phòng ngừa:** ghim provider, commit lock file; nâng provider là PR riêng có review plan.

:::pitfall Một state cho tất cả
State duy nhất cho mạng, database, cluster và ứng dụng làm mọi plan chậm, mọi người phải có quyền với mọi thứ, và một lỗi trong thay đổi nhỏ có thể chạm tới database. Chia state theo lớp và vòng đời ngay từ đầu rẻ hơn nhiều so với tách sau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Công cụ | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| Terraform / OpenTofu | Đa nhà cung cấp, hệ sinh thái lớn | Ngôn ngữ HCL hạn chế logic; state phải tự quản | Mặc định cho hạ tầng cloud |
| Pulumi | Viết bằng ngôn ngữ lập trình thật | Dễ viết logic phức tạp khó review | Đội mạnh lập trình, logic hạ tầng phức tạp |
| CloudFormation | Không cần quản lý state, tích hợp AWS | Chỉ AWS, chậm, thông báo lỗi khó | Thuần AWS |
| Helm | Logic template, đóng gói phân phối, release | Template khó đọc | Phần mềm bên thứ ba, chart dùng chung |
| Kustomize | YAML thuần, dễ đoán | Không logic điều kiện | Manifest của ứng dụng nội bộ |

| Tổ chức môi trường | Ưu điểm | Nhược điểm |
|---|---|---|
| Thư mục riêng | Khác biệt rõ trong code, quyền tách | Lặp lại một ít khai báo |
| Workspace | Gọn | Dễ apply nhầm, khó thể hiện khác biệt cấu trúc |

## 7. Vận hành production

- **Quyền**: role chỉ đọc cho plan, role ghi cho apply chỉ dùng được từ pipeline nhánh `main`; quyền đọc bucket state giới hạn vì state chứa bí mật.
- **Sao lưu state**: versioning bật, chính sách giữ phiên bản cũ 90 ngày; thử khôi phục state một lần mỗi quý.
- **Drift**: job hằng ngày, chỉ số "số state có drift" trên dashboard của đội nền tảng, mục tiêu bằng 0.
- **Nâng cấp**: Terraform, provider và module nâng theo lịch hằng tháng qua Renovate; mỗi lần là PR riêng có plan sạch.
- **Thời gian plan**: theo dõi; plan vượt vài phút là dấu hiệu cần chia state.
- **Kiểm thử module**: `terraform test` hoặc Terratest tạo hạ tầng thật trong tài khoản thử nghiệm cho module quan trọng (mạng, database), chạy khi module đổi.
- **Tài liệu**: mỗi module có README sinh tự động (terraform-docs) liệt kê đầu vào, đầu ra.

## 8. Góc phỏng vấn

:::interview "Terraform state, plan, apply hoạt động thế nào? Xử lý drift ra sao?"
State ánh xạ resource trong code với đối tượng thật, giúp biết cái gì cần sửa hay xoá; nó chứa dữ liệu nhạy cảm nên lưu ở backend từ xa có mã hoá, versioning và khoá để chỉ một tiến trình ghi. Plan refresh trạng thái thật, so với code theo đồ thị phụ thuộc, phân loại tạo, sửa, xoá, thay thế; lưu plan và apply đúng plan đã review. Dòng thay thế trên resource dữ liệu là nguy hiểm nhất, chặn bằng prevent_destroy và chính sách. Drift là hạ tầng thật lệch code: phát hiện bằng plan định kỳ (detailed-exitcode), xử lý bằng cách hoàn tác hoặc đưa vào code, không để tồn tại lâu; thuộc tính do hệ thống khác điều khiển dùng ignore_changes.
:::

:::interview "Helm và Kustomize khác nhau thế nào? Quản lý manifest nhiều môi trường ra sao?"
Helm dùng template Go với values, có release và rollback, mạnh cho phần mềm đóng gói và chart dùng chung nhưng template khó đọc. Kustomize không template: base là YAML hợp lệ, overlay vá theo môi trường, sinh ConfigMap có hash, dễ đoán và diff rõ, nhưng không có logic điều kiện. Thực tế thường dùng Kustomize cho ứng dụng nội bộ và Helm cho phần mềm bên thứ ba, cả hai render qua GitOps; CI render mọi môi trường, kiểm tra schema và chính sách, đăng diff kết quả lên PR; cùng image, khác cấu hình.
:::

## Key takeaways

- Terraform so sánh ba bên: code, state và hạ tầng thật; sự cố lớn đến từ một bên lệch mà không ai biết.
- State chứa bí mật: backend từ xa, mã hoá, versioning, có khoá, chỉ pipeline được ghi.
- Lưu plan, review dòng xoá và thay thế, apply đúng plan đã duyệt; `prevent_destroy` cho dữ liệu.
- Drift phát hiện hằng ngày và đóng nhanh; dùng `import`, `moved`, `removed` thay vì sửa state tay.
- Chia state theo lớp và vòng đời; Kustomize cho ứng dụng, Helm cho phần mềm bên thứ ba.
