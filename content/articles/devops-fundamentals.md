---
id: art-devops-fundamentals
slug: devops-fundamentals
title: "DevOps nhập môn: CI/CD, chỉ số DORA, 12-factor và đường từ commit tới production"
summary: "DevOps là gì ngoài công cụ: văn hoá và thực hành giúp thay đổi đi từ commit tới production nhanh và an toàn; CI, continuous delivery và deployment; bốn chỉ số DORA; 12-factor app; vòng phản hồi khi có sự cố."
topic: devops
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [devops, ci-cd, dora-metrics, twelve-factor, continuous-delivery]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-01, q-devops-02, q-devops-03]
relatedArticles: [docker-fundamentals, cicd-pipeline, deployment-strategies, infrastructure-as-code, sre-slo-incident]
---

"Chúng tôi đã có DevOps: đã cài Jenkins và Kubernetes" là câu nghe rất nhiều, và thường đi kèm với việc mỗi lần deploy vẫn là một buổi tối căng thẳng, cần ba người trực, và một bản checklist 40 bước trên wiki. DevOps không phải là một công cụ hay một chức danh; nó là cách tổ chức công việc để một thay đổi nhỏ đi từ máy lập trình viên tới tay người dùng **nhanh, thường xuyên và an toàn**, và để khi có sự cố thì phát hiện sớm, khôi phục nhanh, học được điều gì đó. Bài này dựng bức tranh tổng thể: những thực hành cốt lõi, cách đo xem một đội có đang làm tốt hay không, và các nguyên tắc thiết kế ứng dụng để chạy được trong thế giới đó.

## 1. Tổng quan: DevOps là gì và tại sao cần

Mục này trả lời: vấn đề gì sinh ra DevOps, DevOps gồm những thực hành nào, và khi nào đầu tư vào nó đáng giá.

### 1.1 Vấn đề cần giải quyết

**ShopNow** năm đầu tiên:

- Deploy hai tuần một lần, vào tối thứ Năm, gom thay đổi của 6 đội; mỗi lần deploy mất 3 giờ và một nửa số lần phải sửa nóng ngay trong đêm.
- Đội phát triển "xong việc" khi merge code; đội vận hành nhận một file WAR và tài liệu cài đặt, không biết code thay đổi gì.
- "Trên máy em chạy được": staging khác production ở phiên bản Java, cấu hình, dữ liệu.
- Một lỗi trong tính năng khuyến mãi mất 9 giờ để phát hiện (qua khách gọi tổng đài) và 4 giờ để khôi phục (không ai nhớ bản trước là bản nào).
- Không ai biết cải tiến quy trình có làm mọi thứ tốt hơn không: không có số đo.

### 1.2 DevOps là gì

**DevOps** là tập hợp văn hoá và thực hành gộp việc **phát triển** (Dev) và **vận hành** (Ops) thành một luồng giá trị chung, để:

1. Thay đổi **nhỏ** và **thường xuyên** thay vì lớn và hiếm.
2. Mọi bước từ commit tới production được **tự động hoá** và **lặp lại được**.
3. Đội làm ra phần mềm cũng **chịu trách nhiệm** cho nó khi chạy ("you build it, you run it").
4. Hệ thống được **quan sát** được, sự cố được phát hiện và khôi phục nhanh.
5. Mỗi sự cố là cơ hội **học**, không phải tìm người để trách.

Các thực hành kỹ thuật cụ thể: **CI** (continuous integration), **CD** (continuous delivery/deployment), **IaC** (infrastructure as code), **observability**, **chiến lược deploy an toàn** (rolling, canary, feature flag), **tự động hoá kiểm thử**.

Hình dung một bếp nhà hàng. Mô hình cũ: đầu bếp nấu xong một mẻ 50 món, chuyển cho phục vụ, phục vụ không biết món nào làm thế nào, khách phàn nàn thì phục vụ đổ lỗi bếp. Mô hình DevOps: mỗi món ra ngay khi xong, có người nếm thử tự động ở mỗi bước, bếp nhìn thấy phản hồi của khách theo thời gian thực, và một món hỏng thì rút lại ngay, cả đội cùng xem vì sao.

### 1.3 Dùng để làm gì

- Giảm thời gian từ ý tưởng tới người dùng (vài ngày thay vì vài tuần).
- Giảm rủi ro mỗi lần thay đổi (thay đổi nhỏ dễ hiểu, dễ quay lại).
- Khôi phục nhanh khi có sự cố (phát hiện sớm, rollback tự động).
- Môi trường nhất quán (container, hạ tầng bằng code).
- Giải phóng con người khỏi việc lặp lại thủ công.

### 1.4 Khi nào đầu tư và đầu tư tới mức nào

Mọi đội phần mềm có người dùng thật đều hưởng lợi từ CI và deploy tự động. Mức đầu tư còn lại (Kubernetes, GitOps, canary tự động, nền tảng nội bộ) tỉ lệ với số service, số đội và yêu cầu độ tin cậy. Một ứng dụng nhỏ một đội có thể chỉ cần CI, một pipeline deploy, và giám sát cơ bản; dựng Kubernetes nhiều cluster cho nó là chi phí không tương xứng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không cần; đây là bài mở đầu chủ đề.

- **Mục 2**: thuật ngữ.
- **Mục 3**: vòng đời một thay đổi; CI; continuous delivery và deployment; bốn chỉ số DORA; 12-factor app; vòng phản hồi khi sự cố; văn hoá và tổ chức.
- **Mục 4**: đo DORA ở ShopNow, pipeline đầu tiên, áp dụng 12-factor cho Spring Boot, từ deploy hai tuần một lần tới mỗi ngày, quy trình khi sự cố.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **CI** | Tích hợp liên tục: mọi thay đổi được merge thường xuyên và tự động build, test | Mỗi pull request chạy test |
| **Continuous delivery** | Mọi bản qua pipeline đều **sẵn sàng** deploy production; bấm nút là deploy | Nút "Deploy prod" |
| **Continuous deployment** | Mọi bản qua pipeline **tự động** lên production | Merge xong 20 phút lên prod |
| **Artifact** | Kết quả build bất biến, được deploy | Image `order-service:sha-3f2a1c` |
| **Pipeline** | Chuỗi bước tự động từ commit tới deploy | Build → test → scan → deploy |
| **IaC** | Hạ tầng khai báo bằng code, có review và lịch sử | Terraform, manifest Kubernetes |
| **DORA metrics** | Bốn chỉ số đo hiệu quả giao phần mềm | Tần suất deploy, lead time... |
| **Lead time for changes** | Từ commit tới chạy ở production | 4 giờ |
| **Change failure rate** | Tỉ lệ deploy gây sự cố cần xử lý | 8% |
| **Time to restore** | Thời gian khôi phục khi có sự cố | 30 phút |
| **12-factor app** | 12 nguyên tắc cho ứng dụng chạy trên nền tảng cloud | Cấu hình qua biến môi trường |
| **Blameless postmortem** | Phân tích sự cố tìm nguyên nhân hệ thống, không trách cá nhân | Báo cáo sau sự cố |

**Mô hình tư duy:** coi đường đi từ commit tới production là một **dây chuyền** có hai đại lượng cần tối ưu đồng thời: **tốc độ** (bao lâu, bao thường xuyên) và **độ ổn định** (bao nhiêu lần hỏng, bao lâu để sửa). Trực giác cũ cho rằng hai đại lượng này đánh đổi nhau (deploy ít để an toàn). Dữ liệu nghiên cứu nhiều năm của DORA cho thấy điều ngược lại: đội tốt nhất vừa deploy thường xuyên **vừa** ít sự cố hơn, vì thay đổi nhỏ dễ kiểm tra và dễ quay lại.

## 3. Cơ chế hoạt động

Mục này đi theo một thay đổi qua dây chuyền, rồi xem cách đo dây chuyền đó và cách ứng dụng phải được thiết kế để đi qua nó trơn tru.

### 3.1 Vòng đời một thay đổi

Ở ShopNow sau khi áp dụng DevOps, một thay đổi nhỏ (sửa cách tính phí ship) đi qua:

1. **Nhánh ngắn**: lập trình viên tạo nhánh từ `main`, sửa vài chục dòng, viết test.
2. **Pull request**: CI chạy build, unit test, test tích hợp, phân tích tĩnh, quét phụ thuộc. Một đồng nghiệp review.
3. **Merge vào `main`**: CI build **artifact** (image Docker gắn tag theo commit), đẩy lên registry.
4. **Deploy staging tự động**: chạy smoke test, test hợp đồng với service khác.
5. **Deploy production**: tự động (continuous deployment) hoặc bấm duyệt (continuous delivery), theo chiến lược an toàn (rolling, canary).
6. **Quan sát**: dashboard và cảnh báo theo dõi tỉ lệ lỗi, độ trễ; tính năng có thể nằm sau feature flag để bật dần.
7. **Phản hồi**: số liệu kinh doanh, lỗi, phản hồi người dùng quay lại thành việc tiếp theo.

```flow
title: Một thay đổi từ commit tới production
actors: Lập trình viên, CI, Registry, Môi trường
Lập trình viên -> CI: mở pull request sửa phí ship (40 dòng) | Thay đổi nhỏ: dễ review, dễ quay lại.
CI -> CI: build, unit test, test tích hợp, quét phụ thuộc: 9 phút | Lỗi ở đây thì không merge được.
CI --> Lập trình viên: xanh; đồng nghiệp review và duyệt
Lập trình viên -> CI: merge vào main
CI -> Registry: build image order-service:sha-3f2a1c, đẩy lên | Build một lần; cùng image đi qua mọi môi trường.
CI -> Môi trường: deploy staging, chạy smoke test và test hợp đồng
Môi trường --> CI: staging ổn
CI -> Môi trường: deploy production theo canary: 5% traffic, theo dõi 10 phút, rồi 100% | Tỉ lệ lỗi vượt ngưỡng thì tự quay lại.
Môi trường --> Lập trình viên: chạy ở production sau 52 phút kể từ merge | Lead time cho thay đổi này.
```

Những điểm then chốt: artifact **build một lần**, **cùng một image** đi từ staging tới production (chỉ cấu hình khác nhau); mọi bước là **tự động**; con người chỉ review code và (nếu là continuous delivery) bấm duyệt.

### 3.2 Continuous integration

CI không chỉ là "có máy chạy build". Nó là thực hành:

1. Mọi người **merge vào nhánh chính thường xuyên** (ít nhất mỗi ngày); nhánh sống lâu là tích hợp muộn, xung đột lớn.
2. Mỗi lần merge **tự động build và test**; build hỏng là ưu tiên số một của cả đội.
3. Test đủ nhanh để chạy cho mọi thay đổi (vài phút tới khoảng 10 phút cho bước chặn merge).
4. Thay đổi chưa xong được giấu sau **feature flag** thay vì để trên nhánh riêng nhiều tuần.

Hệ quả thực tế: "chúng tôi có CI" nhưng mỗi nhánh tính năng sống 3 tuần thì thực chất không có tích hợp liên tục; rủi ro dồn vào ngày merge.

### 3.3 Continuous delivery và continuous deployment

| | Continuous delivery | Continuous deployment |
|---|---|---|
| Mọi bản qua pipeline | Sẵn sàng deploy | Được deploy |
| Bước lên production | Có người bấm duyệt | Tự động |
| Điều kiện cần | Pipeline đáng tin, deploy tự động | Thêm: test tốt, quan sát tốt, rollback tự động |
| Hợp với | Ngành có quy định, đội đang chuyển đổi | Sản phẩm web, đội trưởng thành |

Cả hai đều yêu cầu deploy là **việc thường, không phải sự kiện**: một lệnh hay một nút, không cần người đặc biệt, không cần cửa sổ bảo trì. Khác biệt chỉ ở việc có người quyết định thời điểm hay không.

### 3.4 Bốn chỉ số DORA

Chương trình nghiên cứu DORA (DevOps Research and Assessment, nay thuộc Google Cloud) khảo sát hàng chục nghìn tổ chức qua nhiều năm và đưa ra bốn chỉ số đo hiệu quả giao phần mềm:

| Chỉ số | Câu hỏi | Nhóm hàng đầu (tham khảo) |
|---|---|---|
| **Deployment frequency** | Bao lâu deploy production một lần? | Theo nhu cầu, nhiều lần mỗi ngày |
| **Lead time for changes** | Từ commit tới production mất bao lâu? | Dưới một ngày |
| **Change failure rate** | Bao nhiêu phần trăm deploy gây sự cố? | Thấp (vài phần trăm tới khoảng 15%) |
| **Time to restore service** | Khi sự cố, bao lâu khôi phục? | Dưới một giờ |

Hai chỉ số đầu đo **tốc độ**, hai chỉ số sau đo **độ ổn định**. Các báo cáo DORA gần đây có điều chỉnh tên gọi và bổ sung khía cạnh (ví dụ gọi chỉ số thứ tư là thời gian khôi phục sau deploy lỗi), nhưng bốn câu hỏi trên vẫn là cốt lõi. Ngưỡng của từng nhóm thay đổi theo năm khảo sát; dùng để so sánh với **chính mình theo thời gian**, không phải để xếp hạng đội.

Hệ quả thực tế: đo bốn chỉ số cùng nhau ngăn tối ưu lệch: tăng tần suất deploy mà tỉ lệ lỗi tăng vọt là đi sai; giảm lỗi bằng cách deploy ít đi cũng sai.

### 3.5 12-factor app

Tập nguyên tắc (do Heroku đưa ra) cho ứng dụng chạy trên nền tảng cloud. Những nguyên tắc quan trọng nhất khi chạy trong container:

1. **Codebase**: một repo, nhiều deploy (dev, staging, prod) từ cùng code.
2. **Dependencies**: khai báo tường minh, đóng gói kèm (Maven, image), không dựa vào thứ có sẵn trên máy.
3. **Config**: cấu hình thay đổi theo môi trường nằm trong **môi trường** (biến môi trường, ConfigMap), không trong code hay image.
4. **Backing services**: database, Kafka, Redis là tài nguyên gắn vào qua URL/cấu hình, thay được mà không sửa code.
5. **Build, release, run**: tách bạch: build tạo artifact, release = artifact + cấu hình, run chạy release; không sửa code trên máy chạy.
6. **Processes**: ứng dụng **không trạng thái**; trạng thái nằm ở backing service (session ở Redis, file ở object storage).
7. **Port binding**: ứng dụng tự mở cổng (Spring Boot embedded Tomcat), không cần cài vào app server.
8. **Concurrency**: mở rộng bằng thêm tiến trình (thêm Pod), không bằng máy to hơn.
9. **Disposability**: khởi động nhanh, **dừng sạch** khi nhận tín hiệu.
10. **Dev/prod parity**: môi trường giống nhau nhất có thể (cùng loại database, cùng phiên bản).
11. **Logs**: ghi ra stdout như luồng sự kiện; nền tảng lo thu thập.
12. **Admin processes**: việc quản trị (migration, script một lần) chạy như tiến trình một lần với cùng code và cấu hình.

Hệ quả thực tế: ứng dụng vi phạm (ghi file cục bộ, cấu hình gắn trong image, session trong bộ nhớ, dừng không sạch) sẽ gặp vấn đề ngay khi chạy nhiều bản sao, autoscale, hay deploy cuốn chiếu.

### 3.6 Vòng phản hồi khi sự cố

Sự cố là phần không tránh được; DevOps tối ưu cách phản ứng:

1. **Phát hiện**: cảnh báo theo triệu chứng người dùng thấy (tỉ lệ lỗi, độ trễ), không chờ khách gọi.
2. **Giảm thiểu**: ưu tiên dừng thiệt hại trước khi tìm nguyên nhân: rollback, tắt feature flag, chuyển traffic.
3. **Khôi phục**: hệ thống về trạng thái bình thường.
4. **Postmortem không đổ lỗi**: dòng thời gian, nguyên nhân gốc, việc phòng ngừa có người chịu trách nhiệm.
5. **Cải tiến**: thêm test, cảnh báo, cơ chế an toàn vào dây chuyền.

```flow
title: Sự cố sau deploy: phát hiện, rollback, postmortem, cải tiến
actors: Production, Cảnh báo, Trực ca, Đội phát triển
Production -> Production: bản deploy 14:05 làm API khuyến mãi lỗi 6% request
Production -> Cảnh báo: tỉ lệ lỗi vượt ngưỡng SLO trong 5 phút | Phát hiện bằng số liệu, không chờ khách gọi.
Cảnh báo -> Trực ca: trang trực lúc 14:11
Trực ca -> Production: rollback về bản trước bằng một lệnh | Giảm thiểu trước, tìm nguyên nhân sau.
Production --> Trực ca: tỉ lệ lỗi về 0,1% lúc 14:16 | Time to restore: 11 phút.
Trực ca -> Đội phát triển: mở postmortem
Đội phát triển -> Đội phát triển: nguyên nhân: mã giảm giá null không được test; canary chưa bật cho service này
Đội phát triển -> Production: thêm test trường hợp null, bật canary có phân tích tự động | Lần sau lỗi tương tự dừng ở 5% traffic.
```

### 3.7 Văn hoá và tổ chức

Công cụ chỉ phát huy khi tổ chức đi kèm:

- **Quyền sở hữu đầu cuối**: đội viết service cũng trực cho service đó; tạo động lực viết code dễ vận hành.
- **Đội nền tảng** (platform team) xây công cụ tự phục vụ (pipeline mẫu, môi trường, giám sát) để các đội sản phẩm không phải tự làm lại (bài [Platform engineering](platform-engineering)).
- **An toàn tâm lý**: người báo lỗi không bị phạt; nếu không, lỗi bị giấu và hệ thống không học được.
- **Tự động hoá việc lặp lại**: việc làm tay lần thứ ba là ứng viên tự động hoá.

## 4. Sử dụng trong thực tế

### 4.1 Đo DORA ở ShopNow

Trước khi thay đổi gì, đội đo hiện trạng bằng dữ liệu có sẵn:

| Chỉ số | Nguồn dữ liệu | Cách tính | Trước | Sau 9 tháng |
|---|---|---|---|---|
| Tần suất deploy | Lịch sử deploy của pipeline | Số lần deploy production mỗi service mỗi tuần | 0,5 | 8 |
| Lead time | Thời điểm commit (git) và thời điểm deploy chứa commit đó | Trung vị theo commit | 9 ngày | 5 giờ |
| Tỉ lệ thay đổi lỗi | Deploy có rollback, hotfix hoặc sự cố gắn kèm | Số deploy lỗi / tổng deploy | 30% | 9% |
| Thời gian khôi phục | Hệ thống quản lý sự cố | Trung vị từ bắt đầu tới khôi phục | 4 giờ | 25 phút |

Một job hằng ngày đọc lịch sử pipeline (API của GitHub Actions hoặc hệ thống CD), lịch sử git và danh sách sự cố, tính bốn chỉ số theo service và theo tháng, đẩy lên dashboard. Điểm quyết định: đo **tự động** từ dữ liệu thật (không khảo sát cảm tính); dùng **trung vị** (vài trường hợp cực đoan không làm méo); xem theo **xu hướng** của từng đội, không so đội này với đội kia.

### 4.2 Pipeline đầu tiên cho một service

Pipeline tối thiểu của `order-service` bằng GitHub Actions (rút gọn; bài [CI/CD](cicd-pipeline) đi sâu):

```yaml
# .github/workflows/ci.yml
name: ci
on:
  pull_request:
  push:
    branches: [main]
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with: { distribution: temurin, java-version: '21', cache: maven }
      - run: ./mvnw -B verify                       # build, unit test, test tích hợp (Testcontainers)
      - name: Build and push image
        if: github.ref == 'refs/heads/main'
        run: |
          IMAGE=registry.shopnow.internal/order-service:sha-${GITHUB_SHA::7}
          docker build -t "$IMAGE" .
          docker push "$IMAGE"
```

Điểm quyết định:

- Chạy cho **mọi** pull request: lỗi bị chặn trước khi vào `main`.
- `cache: maven`: tải phụ thuộc một lần, các lần sau nhanh hơn vài phút.
- Image gắn tag theo **commit** (`sha-3f2a1c4`), không dùng `latest`: biết chính xác code nào đang chạy, quay lại được.
- Chỉ build image trên `main`: artifact chỉ sinh từ code đã review.

### 4.3 Áp dụng 12-factor cho Spring Boot

Những thay đổi ShopNow làm trên các service cũ:

| Nguyên tắc | Trước | Sau |
|---|---|---|
| Config | `application-prod.properties` đóng trong jar, mật khẩu trong đó | Giá trị theo môi trường qua biến môi trường và ConfigMap; bí mật qua secret manager |
| Processes | Session HTTP trong bộ nhớ | Spring Session trên Redis |
| Processes | Ảnh upload ghi vào thư mục cục bộ | Object storage |
| Disposability | Khởi động 90 giây, dừng bằng kill | Khởi động 15 giây, `server.shutdown=graceful` |
| Logs | Ghi file `/var/log/app.log`, xoay vòng bằng cron | JSON ra stdout, nền tảng thu thập |
| Admin processes | Migration chạy tay bằng script SQL | Flyway chạy trong job riêng trước khi deploy |
| Dev/prod parity | H2 cho dev, PostgreSQL cho prod | PostgreSQL bằng Testcontainers và Docker Compose |

Cấu hình đọc từ môi trường trong Spring Boot là có sẵn: biến `SPRING_DATASOURCE_URL` ghi đè `spring.datasource.url`. Log JSON ra stdout dùng structured logging có sẵn từ Spring Boot 3.4 (`logging.structured.format.console=ecs`) hoặc encoder Logback JSON ở phiên bản trước.

### 4.4 Từ deploy hai tuần một lần tới mỗi ngày

Lộ trình 9 tháng ở ShopNow, theo thứ tự (mỗi bước làm bước sau an toàn hơn):

1. **Tháng 1–2**: CI cho mọi repo; test tích hợp bằng Testcontainers; build image theo commit.
2. **Tháng 2–3**: deploy tự động lên staging; deploy production bằng một lệnh (vẫn hai tuần một lần, nhưng không còn checklist 40 bước).
3. **Tháng 3–4**: tách deploy theo service (mỗi đội deploy service của mình, không gom); dashboard và cảnh báo theo SLO.
4. **Tháng 4–6**: feature flag cho tính năng lớn; nhánh tính năng sống tối đa 2 ngày; deploy hằng ngày.
5. **Tháng 6–9**: canary tự động cho service quan trọng; continuous deployment cho các service ít rủi ro.

Bài học: tăng tần suất deploy **trước khi** có rollback nhanh và quan sát tốt sẽ làm tăng sự cố; thứ tự trên đặt lưới an toàn trước khi tăng tốc.

### 4.5 Quy trình khi sự cố

Quy trình tối thiểu ShopNow dùng (chi tiết ở bài [SRE](sre-slo-incident)):

1. Cảnh báo trang trực đội sở hữu service.
2. Trong 5 phút đầu: mở kênh sự cố, ghi dòng thời gian, kiểm tra deploy gần nhất.
3. **Nếu có deploy trong 2 giờ qua: rollback trước, điều tra sau.**
4. Thông báo cho bộ phận chăm sóc khách hàng nếu người dùng bị ảnh hưởng.
5. Sau khôi phục: postmortem trong 3 ngày làm việc, không đổ lỗi, mỗi việc phòng ngừa có người và hạn.

Quy tắc số 3 là thay đổi có tác động lớn nhất tới thời gian khôi phục: phần lớn sự cố production gắn với một thay đổi gần đây, và rollback rẻ hơn rất nhiều so với tìm và sửa lỗi trong lúc khách đang bị ảnh hưởng.

### 4.6 Bảng việc cho một đội mới bắt đầu

| Ưu tiên | Việc | Lợi ích |
|---|---|---|
| 1 | Mọi thay đổi qua pull request có CI | Lỗi bị chặn sớm |
| 2 | Build artifact bất biến theo commit | Biết chính xác cái gì đang chạy |
| 3 | Deploy bằng một lệnh, giống nhau mọi môi trường | Deploy không còn là sự kiện |
| 4 | Rollback bằng một lệnh, đã thử | Khôi phục nhanh |
| 5 | Dashboard và cảnh báo theo triệu chứng | Phát hiện trước khách |
| 6 | Đo DORA hằng tháng | Biết mình đang tiến hay lùi |
| 7 | Feature flag, canary | Giảm rủi ro mỗi thay đổi |
| 8 | Hạ tầng bằng code | Môi trường tái tạo được |

## 5. Bẫy thường gặp và sự cố

### 5.1 Mua công cụ thay cho thay đổi cách làm

- **Triệu chứng:** đã có Jenkins, Kubernetes, ArgoCD; deploy vẫn hai tuần một lần, vẫn cần ba người trực.
- **Nguyên nhân gốc:** quy trình cũ (gom thay đổi, duyệt thủ công nhiều tầng) giữ nguyên trên công cụ mới.
- **Khắc phục ngay:** đo DORA để thấy điểm nghẽn thật (thường là chờ duyệt, test thủ công).
- **Phòng ngừa:** thay đổi quy trình và quyền sở hữu cùng lúc với công cụ.

### 5.2 Build lại artifact cho mỗi môi trường

- **Triệu chứng:** staging ổn, production lỗi; điều tra thấy bản production được build lại với phụ thuộc phiên bản mới hơn.
- **Nguyên nhân gốc:** pipeline build riêng cho từng môi trường.
- **Khắc phục ngay:** deploy lại đúng image đã qua staging.
- **Phòng ngừa:** build một lần, promote cùng artifact; cấu hình tách khỏi artifact.

### 5.3 Tăng tốc deploy trước khi có lưới an toàn

- **Triệu chứng:** chuyển sang deploy hằng ngày, tỉ lệ thay đổi lỗi từ 20% lên 35%.
- **Nguyên nhân gốc:** không có test tự động đủ, không có rollback nhanh, không có cảnh báo theo SLO.
- **Khắc phục ngay:** tạm giảm tần suất cho service lỗi nhiều.
- **Phòng ngừa:** thứ tự ở mục 4.4: CI, deploy tự động, rollback, quan sát, rồi mới tăng tốc.

### 5.4 Cấu hình đóng trong image

- **Triệu chứng:** đổi URL một dịch vụ đối tác cần build và deploy lại; mật khẩu database nằm trong image trên registry.
- **Nguyên nhân gốc:** vi phạm nguyên tắc config của 12-factor.
- **Khắc phục ngay:** xoay vòng mật khẩu bị lộ; đưa cấu hình ra biến môi trường.
- **Phòng ngừa:** quét image tìm bí mật trong CI; quy ước cấu hình theo môi trường.

### 5.5 Postmortem tìm người có lỗi

- **Triệu chứng:** sau vài postmortem "ai deploy bản lỗi", mọi người né deploy, sự cố được báo muộn.
- **Nguyên nhân gốc:** văn hoá đổ lỗi.
- **Khắc phục ngay:** định dạng postmortem tập trung vào hệ thống: điều gì cho phép lỗi đi tới production.
- **Phòng ngừa:** quy tắc không đổ lỗi được lãnh đạo cam kết; việc phòng ngừa là thay đổi hệ thống, không phải "cẩn thận hơn".

:::pitfall Đo một chỉ số DORA đơn lẻ
Đặt mục tiêu "deploy 10 lần mỗi ngày" mà không nhìn tỉ lệ lỗi và thời gian khôi phục dẫn tới deploy cho đủ số; ngược lại chỉ nhìn tỉ lệ lỗi dẫn tới deploy ít đi. Bốn chỉ số phải được xem cùng nhau.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Mô hình | Ưu điểm | Nhược điểm | Hợp với |
|---|---|---|---|
| Deploy theo đợt (release train) | Dễ phối hợp truyền thông | Thay đổi lớn, rủi ro dồn | Ứng dụng di động cần duyệt cửa hàng |
| Continuous delivery | An toàn, có người kiểm soát thời điểm | Còn bước chờ | Ngành có quy định, đội đang chuyển đổi |
| Continuous deployment | Lead time ngắn nhất | Cần test và quan sát rất tốt | Web, service nội bộ |

| Cách tổ chức | Ưu điểm | Nhược điểm |
|---|---|---|
| Đội Ops riêng nhận bàn giao | Chuyên môn vận hành tập trung | Bàn giao chậm, trách nhiệm rời rạc |
| Đội tự vận hành service | Động lực viết code dễ vận hành | Mỗi đội cần kỹ năng vận hành |
| Đội nền tảng + đội tự vận hành | Công cụ dùng chung, tự phục vụ | Cần đầu tư đội nền tảng |

DevOps đầy đủ không cần cho: dự án thử nghiệm ngắn, phần mềm cài đặt tại khách hàng với chu kỳ phát hành do khách quyết định. Nhưng CI và build tự động gần như luôn đáng làm.

## 7. Góc phỏng vấn

:::interview "DevOps là gì? Các chỉ số DORA đo điều gì?"
DevOps là văn hoá và thực hành gộp phát triển và vận hành thành một luồng chung để thay đổi nhỏ đi tới production nhanh, thường xuyên, an toàn: CI, CD, hạ tầng bằng code, observability, chiến lược deploy an toàn, đội tự sở hữu service khi chạy, postmortem không đổ lỗi. Bốn chỉ số DORA: tần suất deploy và lead time for changes đo tốc độ; change failure rate và thời gian khôi phục đo độ ổn định. Nghiên cứu cho thấy đội tốt vừa nhanh vừa ổn định vì thay đổi nhỏ dễ kiểm tra và dễ quay lại. Đo tự động từ pipeline, git và hệ thống sự cố, xem xu hướng của chính đội, không xếp hạng.
:::

:::interview "12-factor app là gì? Những nguyên tắc nào quan trọng nhất khi chạy trên container?"
Là 12 nguyên tắc cho ứng dụng chạy trên nền tảng cloud. Quan trọng nhất khi chạy container và nhiều bản sao: cấu hình theo môi trường nằm ngoài artifact (biến môi trường, ConfigMap); tiến trình không trạng thái, trạng thái ở backing service (session ở Redis, file ở object storage); build, release, run tách bạch với artifact bất biến; disposability: khởi động nhanh và dừng sạch khi nhận SIGTERM; log ra stdout; dev/prod parity; việc quản trị như migration chạy như tiến trình một lần. Vi phạm sẽ lộ ra khi autoscale hoặc deploy cuốn chiếu.
:::

:::interview "CI, continuous delivery và continuous deployment khác nhau thế nào?"
CI là thực hành merge vào nhánh chính thường xuyên, mỗi lần merge tự động build và test, build hỏng được sửa ngay. Continuous delivery mở rộng tới chỗ mọi bản qua pipeline đều sẵn sàng deploy production bằng một nút, còn thời điểm do người quyết định. Continuous deployment bỏ nút đó: mọi bản qua pipeline tự động lên production, đòi hỏi test, quan sát và rollback tự động rất tốt. Cả hai đều yêu cầu artifact build một lần và promote qua môi trường, deploy là việc thường chứ không phải sự kiện.
:::

## Key takeaways

- DevOps là cách tổ chức để thay đổi nhỏ đi tới production nhanh và an toàn, không phải một công cụ.
- Build artifact một lần, promote qua mọi môi trường; deploy và rollback bằng một lệnh.
- Đo bốn chỉ số DORA cùng nhau: tần suất deploy, lead time, tỉ lệ thay đổi lỗi, thời gian khôi phục.
- 12-factor: cấu hình ngoài artifact, không trạng thái, dừng sạch, log ra stdout.
- Sự cố: rollback trước, điều tra sau, postmortem không đổ lỗi; đặt lưới an toàn trước khi tăng tốc.
