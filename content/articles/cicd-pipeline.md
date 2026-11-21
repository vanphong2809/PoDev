---
id: art-cicd-pipeline
slug: cicd-pipeline
title: "Thiết kế pipeline CI/CD: build một lần, promote artifact, GitOps và migration"
summary: "Trunk-based development, build một lần và promote image bất biến qua môi trường, test theo tầng, cache, bí mật trong CI bằng OIDC, GitOps với Argo CD; đổi schema database khi deploy bằng expand và contract."
topic: devops
subtopic: "Core"
level: intermediate
readTimeMin: 24
tags: [cicd, gitops, argocd, github-actions, migration, pipeline]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-17, q-devops-18]
relatedArticles: [devops-fundamentals, docker-java-images, deployment-strategies, infrastructure-as-code, kubernetes-security, platform-engineering]
---

Pipeline CI/CD là dây chuyền đưa mọi thay đổi từ commit tới production. Khi dây chuyền chậm, đội gom nhiều thay đổi vào một lần deploy lớn; khi nó không đáng tin, người ta bỏ qua test đỏ "vì nó hay lỗi vặt"; khi nó build lại image ở mỗi môi trường, thứ chạy trên production không phải thứ đã test ở staging. Bài này đi từ nguyên tắc (trunk-based, build một lần, promote artifact bất biến) tới cơ chế (các tầng test, cache, OIDC thay cho khoá cố định, GitOps với Argo CD) và bài toán khó nhất của deploy liên tục: đổi schema database khi phiên bản cũ và mới chạy song song.

## 1. Tổng quan: pipeline CI/CD là gì và tại sao cần thiết kế cẩn thận

Mục này trả lời: pipeline gồm những chặng nào, mỗi chặng đảm bảo điều gì, và vì sao thứ tự và tính bất biến quan trọng.

### 1.1 Vấn đề cần giải quyết

Pipeline cũ của **ShopNow** có các vấn đề:

- Build mất 28 phút; lập trình viên đẩy code rồi đi làm việc khác, lỗi phát hiện sau nửa ngày.
- Mỗi môi trường build lại image từ cùng commit; một lần thư viện phụ thuộc phát hành bản vá giữa hai lần build, production chạy code khác staging.
- Deploy production bằng job CI chạy `kubectl apply` với kubeconfig quyền admin lưu trong secret của CI; ai sửa được workflow là có quyền admin cluster.
- Không ai biết chính xác phiên bản nào đang chạy ở production; có người `kubectl edit` tay để "sửa nhanh".
- Đổi tên cột trong cùng release với code: trong vài phút rolling update, Pod cũ lỗi vì cột cũ đã mất.

### 1.2 Pipeline CI/CD là gì

Chuỗi bước tự động biến một commit thành phiên bản đang chạy:

1. **CI** (tích hợp liên tục): mỗi thay đổi được build, chạy test, phân tích, đóng gói thành **artifact** (ở đây là image container).
2. **CD** (chuyển giao liên tục): artifact đó được triển khai lần lượt qua các môi trường (dev, staging, production), mỗi chặng có kiểm tra; ở continuous deployment, chặng cuối cũng tự động.

Hình dung dây chuyền sản xuất có kiểm định: sản phẩm làm ra **một lần**, đóng dấu số lô, đi qua các trạm kiểm định; trạm sau kiểm tra **đúng sản phẩm** trạm trước đã kiểm, không phải một sản phẩm làm lại theo cùng bản vẽ.

### 1.3 Pipeline tốt đảm bảo gì

- **Nhanh**: phản hồi CI dưới 10 phút để sửa lỗi khi còn nhớ ngữ cảnh.
- **Đáng tin**: test đỏ nghĩa là có lỗi thật; không có test "chập chờn" bị bỏ qua.
- **Truy vết được**: biết image nào chạy ở đâu, từ commit nào, ai duyệt.
- **An toàn**: bí mật không lộ, quyền tối thiểu, không ai sửa production ngoài pipeline.
- **Lặp lại được**: deploy lại phiên bản cũ (rollback) cho ra đúng kết quả cũ.

### 1.4 Khi nào không cần đầy đủ

Dự án cá nhân, prototype: một workflow build và deploy là đủ. Các nguyên tắc ở bài này đáng giá khi có nhiều người cùng đẩy code, nhiều service, và production có người dùng thật. Tuy vậy "build một lần" và "không bí mật cố định trong CI" nên có từ đầu vì chi phí thấp.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DevOps là gì](devops-fundamentals), [Image Java và JVM trong container](docker-java-images).

- **Mục 2**: thuật ngữ.
- **Mục 3**: trunk-based development; các chặng CI và tầng test; cache; artifact bất biến và promote; bí mật trong CI với OIDC; GitOps và Argo CD; migration database với expand và contract.
- **Mục 4**: workflow GitHub Actions của ShopNow, repo cấu hình GitOps, promote lên production, migration trong pipeline, đo và tăng tốc pipeline, chuỗi cung ứng.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Trunk-based development** | Mọi người tích hợp vào nhánh chính thường xuyên, nhánh ngắn | PR sống dưới 1 ngày |
| **Artifact** | Sản phẩm build, bất biến | Image `order-service@sha256:...` |
| **Promote** | Đưa **cùng** artifact sang môi trường tiếp theo | staging → production |
| **Test pyramid** | Nhiều unit test, ít integration, rất ít end-to-end | 70/25/5 |
| **OIDC trong CI** | CI xin token ngắn hạn từ cloud bằng danh tính của job | Không lưu access key |
| **GitOps** | Trạng thái mong muốn của cluster nằm trong Git; agent kéo về và đồng bộ | Argo CD, Flux |
| **Drift** | Trạng thái thật lệch khỏi Git | Ai đó `kubectl edit` |
| **Expand / contract** | Đổi schema qua nhiều bước tương thích ngược | Thêm cột mới trước, xoá cột cũ sau |
| **Quality gate** | Điều kiện phải đạt để đi tiếp | Coverage, quét lỗ hổng |

**Mô hình tư duy:** **build một lần, promote nhiều lần, và Git là nguồn sự thật duy nhất**. Mọi khác biệt giữa môi trường nằm ở cấu hình, không ở artifact; mọi thay đổi production là một commit, nên lịch sử deploy chính là lịch sử Git và rollback là revert.

## 3. Cơ chế hoạt động

Mục này đi qua từng chặng của pipeline và cơ chế khiến nó nhanh, an toàn, truy vết được.

### 3.1 Trunk-based development

1. Nhánh tính năng sống ngắn (vài giờ đến một ngày), PR nhỏ, merge vào `main` nhiều lần mỗi ngày.
2. Code chưa xong vẫn merge được, ẩn sau **feature flag** (bài [Chiến lược deploy](deployment-strategies)).
3. `main` luôn ở trạng thái deploy được: CI trên PR phải xanh mới merge; CI trên `main` đỏ là ưu tiên số một của cả đội.

So với Git flow (nhánh `develop`, `release` sống dài): ít xung đột merge lớn, phản hồi tích hợp sớm; đổi lại cần kỷ luật PR nhỏ và feature flag. Nghiên cứu DORA cho thấy trunk-based gắn với hiệu suất giao hàng cao.

### 3.2 Các chặng CI và tầng test

Thứ tự đặt chặng nhanh, rẻ trước để thất bại sớm:

1. **Kiểm tra tĩnh** (vài chục giây): format, lint, phân tích tĩnh, quét bí mật lỡ commit.
2. **Unit test** (1–3 phút): không I/O, chạy song song.
3. **Build artifact**: đóng gói jar, build image (bài [Image Java](docker-java-images)).
4. **Integration test** (3–6 phút): Testcontainers với PostgreSQL, Kafka thật (bài [Kiểm thử Spring Boot](spring-boot-testing)).
5. **Quét** image (lỗ hổng mức cao trở lên chặn), sinh **SBOM**, **ký** image.
6. **Đẩy** image lên registry với tag là commit SHA.
7. Sau deploy staging: **smoke test** và một ít test end-to-end cho luồng quan trọng (đặt hàng, thanh toán).

Test pyramid: nhiều unit test vì rẻ và chính xác vị trí lỗi; integration test đủ để phủ ranh giới với database, broker; end-to-end ít vì chậm và dễ chập chờn. **Contract test** (Pact, Spring Cloud Contract) kiểm tra API giữa các service mà không cần dựng cả hệ thống.

Test chập chờn (flaky) được cách ly ngay vào danh sách riêng có chủ sở hữu và hạn sửa; để nó lại trong pipeline chính dạy cả đội phớt lờ màu đỏ.

### 3.3 Cache: vì sao pipeline nhanh hay chậm

Phần lớn thời gian của một pipeline Java là tải phụ thuộc và build lại thứ không đổi:

- **Cache phụ thuộc Maven/Gradle**: key là hash của `pom.xml` hoặc lock file; trúng cache thì không tải lại hàng trăm MB.
- **Cache layer Docker**: dùng BuildKit với cache xuất ra registry (`--cache-to type=registry`) để runner mới (không có cache cục bộ) vẫn dùng lại được layer phụ thuộc.
- **Build và test tăng dần** trong monorepo: chỉ build, test module bị ảnh hưởng bởi thay đổi (Gradle build cache, Nx, Bazel).
- **Song song hoá**: tách unit và integration test thành job chạy cùng lúc; chia bộ test lớn theo thời gian chạy.

### 3.4 Artifact bất biến và promote

1. CI build image **một lần** từ commit `3f2a1c4`, đẩy lên registry: `order-service:sha-3f2a1c4`, digest `sha256:9b1e...`.
2. Deploy staging dùng image đó; test chạy trên nó.
3. Promote lên production dùng **chính digest đó**, chỉ thay cấu hình môi trường.
4. Tag theo commit SHA, không dùng `latest` hay tag ghi đè; registry bật chế độ tag bất biến.

Vì sao: build lại ở mỗi môi trường có thể cho ra kết quả khác (phụ thuộc trôi, base image cập nhật, công cụ build khác phiên bản). Promote cùng digest đảm bảo thứ chạy ở production là thứ đã qua mọi kiểm tra, và rollback về digest cũ cho ra đúng hành vi cũ.

### 3.5 Bí mật trong CI: OIDC thay cho khoá cố định

Cách cũ: lưu access key cloud hoặc kubeconfig dài hạn trong secret của CI. Rủi ro: key không hết hạn, lộ qua log hoặc qua workflow bị sửa, khó xoay vòng.

Cách mới với OIDC:

1. Mỗi job GitHub Actions có thể xin một **ID token** (JWT) do GitHub ký, chứa thông tin repo, nhánh, môi trường của job.
2. Cloud (AWS, GCP, Azure) được cấu hình **tin** nhà phát hành token của GitHub, với điều kiện cụ thể: chỉ repo `shopnow/order-service`, chỉ nhánh `main`, chỉ môi trường `production`.
3. Job đổi ID token lấy **thông tin xác thực tạm thời** (hết hạn sau khoảng một giờ) cho đúng role được phép.
4. Không còn bí mật dài hạn nào để lộ; điều kiện trên token ngăn nhánh khác hay fork dùng role production.

Chi tiết phía AWS ở bài [IAM nâng cao](aws-iam-advanced).

### 3.6 GitOps với Argo CD

Mô hình **push** (CI chạy `kubectl apply` vào cluster) cần CI có quyền ghi vào cluster và không phát hiện drift. **GitOps** đảo chiều thành **pull**:

1. Một **repo cấu hình** (hoặc thư mục) chứa manifest mong muốn của mỗi môi trường.
2. **Argo CD** chạy trong cluster, định kỳ (mặc định khoảng 3 phút, hoặc ngay khi nhận webhook) so sánh Git với trạng thái thật.
3. Lệch (OutOfSync) thì đồng bộ: áp manifest từ Git vào cluster. Bật `selfHeal`, thay đổi tay bằng `kubectl edit` bị ghi đè về Git.
4. CI chỉ cần quyền **ghi vào repo cấu hình** (cập nhật tag image), không cần quyền vào cluster.

```flow
title: GitOps: merge PR cập nhật tag image, Argo CD phát hiện lệch, đồng bộ cluster
actors: CI, Repo cấu hình, Argo CD, Cluster
CI -> CI: build, test, đẩy image order-service:sha-3f2a1c4
CI -> Repo cấu hình: mở PR đổi tag image ở overlay staging | Chỉ quyền ghi repo, không có kubeconfig.
Repo cấu hình -> Repo cấu hình: review hoặc tự merge cho staging
Repo cấu hình -> Argo CD: webhook: có commit mới
Argo CD -> Argo CD: render Kustomize, so với trạng thái thật: OutOfSync
Argo CD -> Cluster: áp Deployment mới; rolling update
Cluster --> Argo CD: Pod mới Ready; trạng thái Synced, Healthy
note Argo CD: ai đó kubectl edit tay: lần so sánh sau thấy lệch, selfHeal đưa về đúng Git
Argo CD -> Argo CD: rollback = git revert commit đổi tag
```

Lợi ích: lịch sử deploy là lịch sử Git (ai, khi nào, đổi gì, ai duyệt); rollback là revert; dựng lại cluster từ Git (bài [Nền tảng cho nhiều đội](platform-engineering)); quyền production gói gọn ở quyền merge vào nhánh cấu hình.

### 3.7 Migration database: expand và contract

Với rolling update, trong vài phút **phiên bản cũ và mới cùng chạy** trên cùng database. Vì vậy mọi thay đổi schema phải tương thích với **cả hai** phiên bản code. Đổi tên cột `customer_name` thành `full_name` trong một bước làm Pod cũ lỗi ngay khi migration chạy.

Expand và contract tách thành nhiều release:

1. **Expand**: thêm cột `full_name` (cho phép null). Code cũ không biết cột mới, vẫn chạy.
2. **Ghi cả hai**: deploy code ghi vào cả `customer_name` và `full_name`, vẫn đọc cột cũ.
3. **Backfill**: chép dữ liệu cũ sang cột mới theo lô nhỏ.
4. **Đọc cột mới**: deploy code đọc `full_name`, vẫn ghi cả hai (để rollback về bước 2 vẫn an toàn).
5. **Ngừng ghi cột cũ**: deploy code chỉ dùng `full_name`.
6. **Contract**: xoá cột `customer_name` ở release sau khi chắc không cần rollback.

```flow
title: Đổi tên cột không gián đoạn: expand, ghi cả hai, backfill, đọc cột mới, contract
actors: Pipeline, Database, Code v1, Code v2
Pipeline -> Database: release 1: ADD COLUMN full_name NULL | Không khoá bảng lâu; v1 không biết cột mới.
Pipeline -> Code v2: deploy code ghi cả customer_name và full_name, đọc cột cũ
Code v1 -> Database: Pod cũ còn chạy trong lúc rolling: ghi cột cũ, vẫn đúng
Pipeline -> Database: job backfill theo lô 5000 dòng: full_name = customer_name
Pipeline -> Code v2: release 2: đọc full_name, vẫn ghi cả hai | Rollback về bước trước vẫn an toàn.
Pipeline -> Code v2: release 3: chỉ dùng full_name
Pipeline -> Database: release 4: DROP COLUMN customer_name
note Database: mỗi bước tương thích với phiên bản ngay trước nó: rollback một bước không bao giờ gặp schema lạ
```

Kỹ thuật tránh khoá bảng lớn và công cụ (Flyway, Liquibase, gh-ost) ở bài [Migration database không gián đoạn](database-zero-downtime-migration).

## 4. Sử dụng trong thực tế

### 4.1 Workflow CI của ShopNow

```yaml
# .github/workflows/ci.yml (order-service)
name: ci
on:
  pull_request:
  push:
    branches: [ main ]
permissions:
  contents: read
  id-token: write          # cho phép xin OIDC token
  packages: write
jobs:
  test:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '21', cache: maven }
      - run: ./mvnw -B verify          # unit + integration (Testcontainers)
  image:
    needs: test
    if: github.ref == 'refs/heads/main'
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: docker/setup-buildx-action@v3
      - uses: docker/login-action@v3
        with: { registry: ghcr.io, username: ${{ github.actor }}, password: ${{ secrets.GITHUB_TOKEN }} }
      - uses: docker/build-push-action@v6
        with:
          push: true
          tags: ghcr.io/shopnow/order-service:sha-${{ github.sha }}
          cache-from: type=registry,ref=ghcr.io/shopnow/order-service:buildcache
          cache-to: type=registry,ref=ghcr.io/shopnow/order-service:buildcache,mode=max
      - run: trivy image --exit-code 1 --severity HIGH,CRITICAL ghcr.io/shopnow/order-service:sha-${{ github.sha }}
      - run: cosign sign --yes ghcr.io/shopnow/order-service:sha-${{ github.sha }}   # ký keyless bằng OIDC
```

Điểm quyết định:

- `permissions` tối thiểu ở mức workflow; `id-token: write` cho OIDC (ký image keyless, đăng nhập cloud).
- Cache Maven theo `pom.xml`, cache layer Docker trên registry.
- Image chỉ build trên `main`; PR chỉ chạy test.
- Quét lỗ hổng chặn pipeline ở mức HIGH trở lên; có danh sách ngoại lệ có hạn.
- Action bên thứ ba nên ghim theo commit SHA thay vì tag để tránh tag bị đổi (chuỗi cung ứng).

### 4.2 Repo cấu hình GitOps

```text
shopnow-deploy/
  apps/order-service/
    base/                 # Deployment, Service, HPA dùng chung
      deployment.yaml
      kustomization.yaml
    overlays/
      staging/kustomization.yaml     # image tag, replicas, ConfigMap staging
      production/kustomization.yaml  # image tag, replicas, ConfigMap production
  argocd/
    order-service-staging.yaml       # Argo CD Application trỏ tới overlay staging
    order-service-production.yaml
```

```yaml
# overlays/production/kustomization.yaml
resources: [ ../../base ]
images:
  - name: ghcr.io/shopnow/order-service
    newTag: sha-3f2a1c4
replicas:
  - name: order-service
    count: 6
```

```yaml
# argocd/order-service-production.yaml
apiVersion: argoproj.io/v1alpha1
kind: Application
metadata: { name: order-service-production, namespace: argocd }
spec:
  project: shopnow
  source:
    repoURL: https://github.com/shopnow/shopnow-deploy
    path: apps/order-service/overlays/production
    targetRevision: main
  destination: { server: https://kubernetes.default.svc, namespace: shopnow }
  syncPolicy:
    automated: { prune: true, selfHeal: true }
```

Bước cuối của CI chạy `kustomize edit set image` trong overlay staging và đẩy commit (hoặc dùng Argo CD Image Updater). Staging tự merge; production qua PR có người duyệt.

### 4.3 Promote lên production

Quy trình promote của ShopNow:

1. Staging chạy commit `sha-3f2a1c4`, smoke test và test end-to-end xanh, dashboard không có cảnh báo trong 30 phút.
2. Một workflow `promote` (chạy tay hoặc theo lịch) mở PR chép **đúng tag** từ overlay staging sang overlay production; mô tả PR liệt kê các commit thay đổi kể từ bản đang chạy.
3. Người trực duyệt PR; GitHub environment `production` yêu cầu duyệt và chỉ cho nhánh `main`.
4. Merge: Argo CD đồng bộ, rollout theo chiến lược canary (bài [Chiến lược deploy](deployment-strategies)).
5. Rollback: revert PR promote; Argo CD đưa về digest cũ trong vài phút.

Không có bước build nào trong promote. Nếu ai đó muốn "sửa nhanh trên production", con đường duy nhất là commit qua pipeline.

### 4.4 Migration trong pipeline

Ba cách chạy migration và lựa chọn của ShopNow:

| Cách | Ưu | Nhược |
|---|---|---|
| Ứng dụng tự chạy Flyway khi khởi động | Đơn giản | Nhiều Pod cùng khởi động tranh khoá; migration dài làm startup probe thất bại |
| Job Kubernetes trước khi rollout (Argo CD hook `PreSync`) | Chạy một lần, tách khỏi startup | Cần quyền DDL cho job |
| Bước riêng trong pipeline | Dễ quan sát | Pipeline cần đường tới database |

ShopNow dùng Job `PreSync`: migration chạy xong, thành công mới rollout code. Quy tắc review:

- Mỗi migration phải tương thích ngược với code đang chạy (expand trước, contract sau ít nhất một release).
- Thay đổi khoá bảng lớn (thêm cột NOT NULL có default trên bảng lớn ở một số phiên bản database, tạo index không `CONCURRENTLY`) bị chặn bởi công cụ lint migration trong CI.
- Không có migration "down" chạy tự động khi rollback; rollback code phải hoạt động với schema mới.

### 4.5 Đo và tăng tốc pipeline

Kết quả ShopNow sau khi tối ưu (28 phút → 9 phút):

1. Đo từng chặng bằng dữ liệu thời gian của job, tìm chặng chậm nhất: integration test 14 phút, tải phụ thuộc 4 phút, build image 6 phút.
2. Cache Maven và cache layer trên registry: tải phụ thuộc còn 30 giây, build image còn 1,5 phút.
3. Tách integration test thành 3 job song song theo thời gian chạy; dùng lại một container PostgreSQL cho cả lớp test thay vì mỗi test một container: 14 → 5 phút.
4. Cách ly 11 test chập chờn; sửa trong hai sprint.
5. Theo dõi chỉ số DORA: lead time từ commit tới production giảm từ 2 ngày xuống 3 giờ.

### 4.6 Chuỗi cung ứng phần mềm

Pipeline là đường đi của mọi dòng code vào production, nên cũng là mục tiêu tấn công. Mức tối thiểu ShopNow áp dụng:

- **SBOM** sinh ra cùng image (Syft) để biết image chứa thư viện nào khi có lỗ hổng mới.
- **Ký image** bằng cosign keyless; cluster chỉ chạy image đã ký từ registry tin cậy (bài [Bảo mật Kubernetes](kubernetes-security)).
- Ghim action và base image theo digest; Dependabot hoặc Renovate cập nhật có PR.
- Bảo vệ nhánh `main` và repo cấu hình: bắt buộc review, không push thẳng.

Mô hình hoá mối đe doạ cho pipeline ở bài [Threat modeling và SDLC an toàn](threat-modeling-secure-sdlc).

### 4.7 Dùng chung pipeline cho hàng chục service

ShopNow có 30 service; chép workflow vào từng repo dẫn tới 30 phiên bản trôi dần khỏi nhau. Cách làm hiện tại:

```yaml
# .github/workflows/ci.yml trong mỗi service: chỉ vài dòng
name: ci
on: { pull_request: {}, push: { branches: [ main ] } }
jobs:
  java-service:
    uses: shopnow/platform-workflows/.github/workflows/java-service.yml@v3
    with:
      service-name: order-service
      java-version: '21'
    secrets: inherit
```

1. **Reusable workflow** ở repo `platform-workflows` chứa toàn bộ các chặng ở mục 4.1, được đội nền tảng bảo trì và đánh phiên bản (`@v3`).
2. Service chỉ khai báo tham số; muốn khác biệt (thêm test hiệu năng) thì thêm job riêng sau job dùng chung, không sửa bản chung.
3. Nâng cấp (ví dụ thêm bước SBOM) phát hành `v4`; Renovate mở PR cập nhật cho mọi repo, đội sở hữu service duyệt.
4. Quality gate bắt buộc (quét lỗ hổng, ký image) nằm trong bản chung nên không service nào bỏ qua được; chính sách phía cluster chỉ nhận image đã ký là lớp bảo vệ thứ hai.

Với monorepo, cùng ý tưởng: một pipeline, bộ lọc đường dẫn (`paths`) hoặc công cụ build tăng dần quyết định service nào cần build và deploy.

### 4.8 Khi pipeline hoặc deploy thất bại

Quy ước đội của ShopNow, ghi trong runbook:

- **CI đỏ trên `main`**: người merge cuối chịu trách nhiệm sửa hoặc revert trong 30 phút; không ai merge thêm vào `main` khi đang đỏ (trừ bản sửa).
- **Deploy staging lỗi**: Argo CD báo `Degraded`; pipeline promote tự chặn, không thể đưa tag đó lên production.
- **Canary production lỗi**: phân tích tự động rollback (bài [Chiến lược deploy](deployment-strategies)); người trực nhận cảnh báo, mở sự cố nếu người dùng bị ảnh hưởng.
- **Migration lỗi giữa chừng**: Job `PreSync` thất bại thì rollout không bắt đầu, code cũ vẫn chạy; vì mỗi migration là một transaction nhỏ hoặc idempotent, chạy lại sau khi sửa là an toàn.
- **Registry hoặc CI ngừng hoạt động**: bản đang chạy không bị ảnh hưởng (image đã có trên node, Argo CD không đổi gì); deploy khẩn cấp vẫn có thể bằng commit tay vào repo cấu hình với image đã tồn tại.

Điểm chung: trạng thái lỗi luôn có đường quay về một phiên bản đã biết là tốt, và đường đó đi qua Git chứ không qua thao tác tay trên cluster.

## 5. Bẫy thường gặp và sự cố

### 5.1 Build lại image cho production

- **Triệu chứng:** lỗi chỉ xảy ra ở production, không tái hiện ở staging với cùng commit.
- **Nguyên nhân gốc:** production build lại từ commit, kéo bản phụ thuộc hoặc base image mới hơn.
- **Khắc phục ngay:** deploy production bằng digest đã chạy ở staging.
- **Phòng ngừa:** build một lần, promote digest; tag bất biến; khoá phiên bản phụ thuộc.

### 5.2 Kubeconfig admin trong secret của CI

- **Triệu chứng:** phát hiện một PR sửa workflow in kubeconfig ra log (hoặc gửi ra ngoài).
- **Nguyên nhân gốc:** CI giữ thông tin xác thực dài hạn có quyền admin cluster.
- **Khắc phục ngay:** thu hồi thông tin xác thực, kiểm tra audit log của cluster.
- **Phòng ngừa:** GitOps (CI không cần quyền cluster); OIDC với điều kiện nhánh và môi trường; workflow chạy trên PR từ fork không được truy cập secret.

### 5.3 Đổi tên cột trong một release

- **Triệu chứng:** trong vài phút deploy, lỗi `column "customer_name" does not exist` từ Pod cũ.
- **Nguyên nhân gốc:** migration không tương thích với phiên bản code đang chạy song song.
- **Khắc phục ngay:** hoàn tất rollout nhanh nếu Pod mới khoẻ, hoặc thêm lại cột cũ.
- **Phòng ngừa:** expand và contract; lint migration trong CI; review migration bởi người thứ hai.

### 5.4 Drift do sửa tay

- **Triệu chứng:** sau một lần deploy, cấu hình "sửa nóng" tuần trước biến mất; sự cố cũ quay lại.
- **Nguyên nhân gốc:** ai đó `kubectl edit` trên production; lần đồng bộ sau ghi đè.
- **Khắc phục ngay:** đưa thay đổi vào Git.
- **Phòng ngừa:** selfHeal bật, quyền ghi production chỉ cho Argo CD; cảnh báo khi ứng dụng OutOfSync.

### 5.5 Pipeline chậm dẫn tới deploy lớn

- **Triệu chứng:** đội gom thay đổi cả tuần để deploy một lần; mỗi lần deploy là một sự cố khó xác định commit nào gây lỗi.
- **Nguyên nhân gốc:** CI 28 phút và promote cần nhiều bước tay, nên deploy trở thành sự kiện tốn kém.
- **Khắc phục ngay:** chia nhỏ release đang chờ, deploy từng phần có theo dõi.
- **Phòng ngừa:** đo thời gian từng chặng và tối ưu (mục 4.5); promote bằng một PR; theo dõi tần suất deploy và lead time như chỉ số của đội.

### 5.6 Cache bị nhiễm làm build sai

- **Triệu chứng:** build trên CI dùng một lớp phụ thuộc cũ dù `pom.xml` đã đổi; test xanh trên CI nhưng ứng dụng lỗi khi chạy.
- **Nguyên nhân gốc:** key cache không bao gồm đủ đầu vào (chỉ hash một file trong nhiều module), hoặc cache được ghi từ nhánh không tin cậy và dùng lại trên `main`.
- **Khắc phục ngay:** xoá cache, build lại.
- **Phòng ngừa:** key cache bao gồm mọi file định nghĩa phụ thuộc; cache từ PR không được ghi đè cache của `main`; image release luôn kiểm tra lại bằng test trên chính image đó.

:::pitfall Test chập chờn được "chạy lại cho xanh"
Nút "re-run failed jobs" biến test chập chờn thành tiếng ồn bị bỏ qua, và đến ngày lỗi thật xuất hiện ở chính test đó, không ai tin nó. Cách ly test chập chờn khỏi pipeline chính có chủ sở hữu và hạn sửa, đo tỉ lệ chập chờn như một chỉ số chất lượng.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mô hình deploy | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| CI push (`kubectl apply`, `helm upgrade`) | Đơn giản, dễ hiểu | CI cần quyền cluster, không phát hiện drift | Đội nhỏ, ít cluster |
| GitOps pull (Argo CD, Flux) | Truy vết, tự sửa drift, không lộ quyền cluster | Thêm repo và công cụ, phải học | Nhiều service, nhiều môi trường |
| Deploy bằng dịch vụ cloud (CodeDeploy, Cloud Deploy) | Tích hợp sẵn | Gắn với nhà cung cấp | Không dùng Kubernetes |

| Chiến lược nhánh | Ưu điểm | Nhược điểm |
|---|---|---|
| Trunk-based + feature flag | Tích hợp sớm, deploy liên tục | Cần kỷ luật PR nhỏ và quản lý flag |
| Git flow (develop, release) | Hợp phát hành theo đợt | Merge lớn, phản hồi chậm |

## 7. Góc phỏng vấn

:::interview "Thiết kế pipeline CI/CD cho microservice thế nào? GitOps là gì?"
Trunk-based với PR nhỏ, CI trên mỗi PR: kiểm tra tĩnh, unit test, build, integration test với Testcontainers, quét lỗ hổng; trên main thì build image một lần, tag bằng commit SHA, ký, đẩy registry. Promote cùng digest qua staging và production, chỉ cấu hình khác nhau; cache phụ thuộc và layer để CI dưới 10 phút. Bí mật dùng OIDC thay cho khoá cố định. GitOps: trạng thái mong muốn của cluster nằm trong Git, Argo CD trong cluster kéo về và đồng bộ, tự sửa drift; CI chỉ cập nhật tag trong repo cấu hình, không cần quyền cluster; rollback là git revert, lịch sử deploy là lịch sử Git.
:::

:::interview "Đổi schema database khi deploy không gián đoạn thế nào (expand và contract)?"
Trong rolling update, code cũ và mới chạy song song trên cùng database nên mọi thay đổi schema phải tương thích với cả hai. Đổi tên cột: thêm cột mới (expand), deploy code ghi cả hai, backfill theo lô, deploy code đọc cột mới vẫn ghi cả hai, ngừng ghi cột cũ, cuối cùng xoá cột cũ (contract) ở release sau. Mỗi bước tương thích với bước trước nên rollback một bước luôn an toàn. Chạy migration một lần trước rollout (Job PreSync), lint để chặn thao tác khoá bảng lớn, không dựa vào migration down khi rollback.
:::

## Key takeaways

- Build một lần, promote cùng digest qua mọi môi trường; khác biệt chỉ nằm ở cấu hình.
- Đặt chặng nhanh trước, cache phụ thuộc và layer, cách ly test chập chờn; CI nên dưới 10 phút.
- OIDC thay cho khoá dài hạn; GitOps để CI không cần quyền cluster.
- Git là nguồn sự thật: lịch sử deploy là lịch sử Git, rollback là revert, drift bị tự sửa.
- Schema đổi theo expand và contract vì code cũ và mới chạy song song trên cùng database.
