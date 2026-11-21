---
id: art-deployment-strategies
slug: deployment-strategies
title: "Chiến lược deploy: rolling update, blue-green, canary, feature flag và rollback"
summary: "Recreate, rolling update với maxSurge và maxUnavailable, blue-green, canary có phân tích tự động, feature flag; tương thích ngược của API, schema, sự kiện; rollback an toàn và khi nào rollback không đủ."
topic: devops
subtopic: "Core"
level: intermediate
readTimeMin: 23
tags: [deployment, rolling-update, canary, blue-green, feature-flag, rollback]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-19, q-devops-20]
relatedArticles: [devops-fundamentals, kubernetes-fundamentals, cicd-pipeline, kubernetes-zero-downtime, sre-slo-incident]
---

Mọi lần deploy là một thay đổi có thể gây lỗi; câu hỏi không phải "làm sao để không bao giờ lỗi" mà là **khi lỗi thì bao nhiêu người dùng bị ảnh hưởng, trong bao lâu, và quay lại thế nào**. Chiến lược deploy trả lời ba câu đó: rolling update thay dần từng Pod, blue-green chuẩn bị sẵn môi trường mới rồi chuyển traffic một lần, canary cho một phần nhỏ người dùng dùng thử trước, feature flag tách việc "đưa code lên" khỏi việc "bật tính năng". Bài này giải thích cơ chế từng chiến lược trên Kubernetes, điều kiện để rollback thật sự an toàn, và cách ShopNow chọn chiến lược cho từng loại thay đổi.

## 1. Tổng quan: chiến lược deploy là gì và tại sao quan trọng

Mục này trả lời: chiến lược deploy kiểm soát điều gì, và vì sao chọn sai làm sự cố nhỏ thành sự cố lớn.

### 1.1 Vấn đề cần giải quyết

Một năm của **ShopNow** trước khi có chiến lược deploy rõ ràng:

- Deploy bằng cách xoá hết Pod cũ rồi tạo Pod mới: 40 giây không có Pod nào phục vụ.
- Một phiên bản mới có lỗi tính sai phí vận chuyển với đơn quốc tế; rolling update đẩy nó lên 100% Pod trong 4 phút, lỗi phát hiện sau 2 giờ, ảnh hưởng mọi đơn quốc tế trong thời gian đó.
- Rollback một lần deploy thất bại vì phiên bản mới đã gửi sự kiện Kafka định dạng mới; consumer phiên bản cũ không đọc được.
- Tính năng "thanh toán trả góp" phải giữ trên nhánh riêng 6 tuần chờ đối tác, merge lại thì xung đột lớn.

### 1.2 Chiến lược deploy là gì

Cách thay phiên bản đang chạy bằng phiên bản mới, quyết định:

1. **Tốc độ** chuyển đổi (một lần hay từng phần).
2. **Phạm vi ảnh hưởng** (blast radius) khi phiên bản mới có lỗi.
3. **Thời gian phát hiện và quay lại**.
4. **Chi phí tài nguyên** (cần chạy song song bao nhiêu).

Hình dung thay toàn bộ thực đơn của một chuỗi nhà hàng. Đóng cửa một ngày để đổi (recreate); đổi lần lượt từng chi nhánh (rolling); chuẩn bị sẵn một bếp mới hoàn chỉnh rồi chuyển khách sang trong một buổi (blue-green); cho 5% khách thử món mới, theo dõi phàn nàn rồi mới mở rộng (canary); nấu sẵn món mới nhưng chỉ phục vụ khi quản lý bật (feature flag).

### 1.3 Mục tiêu khi chọn chiến lược

- **Không gián đoạn** trong lúc chuyển đổi.
- **Thu nhỏ phạm vi lỗi**: lỗi chỉ chạm một phần nhỏ người dùng.
- **Phát hiện tự động** bằng số liệu thay vì chờ người dùng báo.
- **Quay lại nhanh**: rollback trong vài phút, không cần build gì.
- **Tách deploy khỏi release**: code lên production không đồng nghĩa người dùng thấy tính năng.

### 1.4 Khi nào chiến lược đơn giản là đủ

Công cụ nội bộ ít người dùng, job batch, môi trường dev: rolling update mặc định hoặc thậm chí recreate là đủ. Canary và phân tích tự động đáng giá khi lượng traffic đủ lớn để số liệu có ý nghĩa và chi phí lỗi cao (thanh toán, đặt hàng).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Kubernetes nền tảng](kubernetes-fundamentals), [Pipeline CI/CD](cicd-pipeline).

- **Mục 2**: thuật ngữ.
- **Mục 3**: recreate; rolling update và tham số; blue-green; canary và phân tích tự động; feature flag; tương thích ngược; rollback và giới hạn của nó.
- **Mục 4**: cấu hình rolling update, canary với Argo Rollouts, feature flag trong Spring Boot, chọn chiến lược theo loại thay đổi, kiểm tra trước khi rollback, dọn flag.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Recreate** | Dừng hết bản cũ rồi chạy bản mới | Có khoảng gián đoạn |
| **Rolling update** | Thay dần Pod cũ bằng Pod mới | Mặc định của Deployment |
| **`maxSurge`** | Số Pod được tạo vượt số replica trong lúc cập nhật | 25% (mặc định) |
| **`maxUnavailable`** | Số Pod được phép không sẵn sàng | 25% (mặc định) |
| **Blue-green** | Hai môi trường đầy đủ, chuyển traffic một lần | Đổi selector của Service |
| **Canary** | Một phần nhỏ traffic tới bản mới, tăng dần | 5% → 25% → 100% |
| **Analysis** | Kiểm tra số liệu tự động để quyết định đi tiếp hay rollback | Tỉ lệ lỗi < 1% |
| **Feature flag** | Công tắc bật tắt tính năng lúc chạy | Bật trả góp cho 10% người dùng |
| **Blast radius** | Phạm vi bị ảnh hưởng khi có lỗi | 5% request |
| **Tương thích ngược** | Bản mới làm việc được với dữ liệu, client của bản cũ và ngược lại | Thêm trường tuỳ chọn |

**Mô hình tư duy:** **deploy là đưa code lên, release là cho người dùng thấy**. Chiến lược deploy giới hạn thiệt hại khi **code** sai; feature flag giới hạn thiệt hại khi **tính năng** sai. Và mọi chiến lược đều ngầm giả định một điều: **hai phiên bản liền kề chạy được cùng lúc** trên cùng dữ liệu.

## 3. Cơ chế hoạt động

Mục này đi qua cơ chế của từng chiến lược trên Kubernetes và điều kiện để chúng an toàn.

### 3.1 Recreate

`strategy.type: Recreate`: Deployment co ReplicaSet cũ về 0, chờ mọi Pod cũ dừng, rồi mới tạo Pod mới. Có khoảng gián đoạn bằng thời gian dừng cộng thời gian khởi động.

Dùng khi hai phiên bản **không thể** chạy cùng lúc: ứng dụng giữ khoá độc quyền trên tài nguyên (một file, một volume `ReadWriteOnce`), hoặc migration bắt buộc không tương thích (tốt nhất là tránh tình huống này). Không dùng cho API phục vụ người dùng.

### 3.2 Rolling update

Mặc định của Deployment. Controller tạo ReplicaSet mới và điều chỉnh dần hai ReplicaSet theo hai tham số:

- **`maxSurge`**: được có tối đa `replicas + maxSurge` Pod tổng cộng. Cao thì nhanh hơn nhưng cần thêm tài nguyên.
- **`maxUnavailable`**: được có tối đa `maxUnavailable` Pod không sẵn sàng. Bằng 0 thì luôn đủ năng lực phục vụ.

Với 4 replica, `maxSurge: 1`, `maxUnavailable: 0`:

1. Tạo 1 Pod mới (tổng 5). Chờ nó **Ready** (readiness probe đạt) và ổn định thêm `minReadySeconds`.
2. Xoá 1 Pod cũ (còn 4: 3 cũ, 1 mới).
3. Lặp lại tới khi cả 4 là Pod mới.

```flow
title: Rolling update: Pod mới sẵn sàng thì Pod cũ mới dừng (maxSurge 1, maxUnavailable 0)
actors: Deployment controller, ReplicaSet mới, ReplicaSet cũ, Service
Deployment controller -> ReplicaSet mới: replicas 0 → 1 (tổng 5 Pod) | maxSurge 1 cho phép vượt 1.
ReplicaSet mới -> Service: Pod mới readiness đạt, chờ minReadySeconds: được thêm vào Service
Deployment controller -> ReplicaSet cũ: replicas 4 → 3 | Pod cũ bị gỡ khỏi Service rồi dừng.
Deployment controller -> ReplicaSet mới: replicas 1 → 2
ReplicaSet mới -> Service: Pod thứ hai Ready
Deployment controller -> ReplicaSet cũ: replicas 3 → 2, rồi tiếp tục tới 0
note Deployment controller: Pod mới không bao giờ Ready (readiness lỗi): rollout dừng ở đó, Pod cũ vẫn phục vụ
Deployment controller -> Deployment controller: quá progressDeadlineSeconds (600s): đánh dấu Progressing=False
```

Điểm quan trọng:

- Rolling update **chỉ an toàn bằng readiness probe**: không có probe, Pod mới được coi là sẵn sàng ngay khi container chạy.
- Rollout bị kẹt (Pod mới lỗi) **không tự rollback**; nó dừng và đánh dấu quá hạn. Pipeline hoặc người phải rollback (`kubectl rollout undo` hoặc revert Git).
- Rolling update phát hiện lỗi **khởi động**, không phát hiện lỗi **nghiệp vụ** (tính sai phí vận chuyển): Pod vẫn Ready, rollout đi tới 100%.
- Dừng Pod cũ sạch sẽ (không rơi request) cần thêm cấu hình ở bài [Deploy không lỗi](kubernetes-zero-downtime).

### 3.3 Blue-green

1. Môi trường **blue** (bản hiện tại) đang nhận toàn bộ traffic.
2. Dựng **green** (bản mới) đầy đủ số replica, kiểm tra trên green bằng traffic nội bộ hoặc smoke test.
3. Chuyển traffic **một lần**: đổi selector của Service (Kubernetes), đổi target group (load balancer), hoặc đổi bản ghi DNS (chậm vì cache).
4. Giữ blue một thời gian; có lỗi thì chuyển ngược lại ngay.

Ưu: rollback gần như tức thì, kiểm tra được bản mới trên hạ tầng thật trước khi nhận traffic. Nhược: cần gấp đôi tài nguyên trong lúc chuyển; tất cả người dùng chuyển cùng lúc nên lỗi nghiệp vụ vẫn chạm 100% (chỉ khác là quay lại nhanh); kết nối dài (WebSocket) và trạng thái phiên cần xử lý.

### 3.4 Canary và phân tích tự động

1. Đưa bản mới tới một **phần nhỏ** traffic (theo số Pod, hoặc chính xác hơn theo trọng số ở ingress, gateway, service mesh).
2. **Phân tích**: so sánh số liệu của canary với bản ổn định (tỉ lệ lỗi 5xx, độ trễ p99, chỉ số nghiệp vụ như tỉ lệ đặt hàng thành công).
3. Đạt thì tăng tỉ lệ theo từng bước; không đạt thì **tự động** chuyển hết về bản ổn định.

```flow
title: Canary 5% → 25% → 100%, tỉ lệ lỗi vượt ngưỡng thì tự rollback
actors: Argo Rollouts, Gateway, Prometheus, order-service canary
Argo Rollouts -> order-service canary: tạo Pod bản mới
Argo Rollouts -> Gateway: trọng số 5% canary, 95% ổn định
Argo Rollouts -> Prometheus: sau 10 phút: tỉ lệ 5xx của canary, p99, tỉ lệ đặt hàng
Prometheus --> Argo Rollouts: 0,2% lỗi, p99 120 ms: đạt
Argo Rollouts -> Gateway: trọng số 25% | Tăng dần để lỗi hiếm gặp có cơ hội lộ ra.
Argo Rollouts -> Prometheus: phân tích lần hai sau 10 phút
Prometheus --> Argo Rollouts: tỉ lệ lỗi 3,1% vượt ngưỡng 1% hai lần liên tiếp
Argo Rollouts -x Gateway: abort: trọng số canary về 0%, 100% bản ổn định
Argo Rollouts -> order-service canary: co Pod canary về 0; rollout đánh dấu Degraded
note Prometheus: lỗi chạm 25% traffic trong vài phút thay vì 100% trong hai giờ
```

Điều kiện để canary có ý nghĩa:

- **Đủ traffic** để số liệu thống kê có giá trị: 5% của 10 request mỗi phút là quá ít.
- Số liệu **tách được theo phiên bản** (nhãn `version` trên metric).
- Chỉ số **nghiệp vụ**, không chỉ kỹ thuật: lỗi tính phí trả về 200 mà sai số tiền.
- **Định tuyến dính** (sticky) khi cần, để một người dùng không nhảy qua lại giữa hai phiên bản trong một luồng.

### 3.5 Feature flag

Công tắc trong code, đọc lúc chạy từ một dịch vụ cấu hình (LaunchDarkly, Unleash, Flagsmith, OpenFeature làm chuẩn API):

1. Code tính năng mới được merge và deploy nhưng **tắt**.
2. Bật cho nhân viên nội bộ, rồi 1%, 10%, 50% người dùng (theo id người dùng để ổn định), theo dõi số liệu.
3. Có vấn đề: tắt flag, **không cần deploy**, hiệu lực trong vài giây.
4. Ổn định: xoá flag và nhánh code cũ.

Loại flag: **release** (sống ngắn, để ra mắt tính năng), **ops** (kill switch tắt tính năng nặng khi quá tải), **experiment** (A/B test), **permission** (tính năng theo gói). Flag release không dọn là **nợ kỹ thuật**: mỗi flag nhân đôi số đường đi cần test.

### 3.6 Tương thích ngược: điều kiện của mọi chiến lược

Trong rolling, canary, và lúc rollback, **hai phiên bản liền kề chạy song song**. Mọi "hợp đồng" phải tương thích hai chiều giữa chúng:

- **API**: chỉ thêm trường tuỳ chọn, không xoá hay đổi nghĩa trường; client bỏ qua trường lạ.
- **Schema database**: expand và contract (bài [Pipeline CI/CD](cicd-pipeline)).
- **Sự kiện, message**: consumer đọc được cả định dạng cũ và mới; producer chỉ gửi định dạng mới khi mọi consumer đã hiểu (bài [Thiết kế sự kiện Kafka](kafka-event-design-schema)).
- **Cache và phiên**: dữ liệu bản mới ghi vào Redis phải được bản cũ đọc (hoặc dùng khoá có phiên bản).

### 3.7 Rollback và giới hạn của nó

Rollback code là phần dễ: trỏ về image cũ. Phần khó là **trạng thái bản mới đã tạo ra**:

- Dữ liệu ghi theo định dạng mới (database, cache, sự kiện đã gửi): bản cũ có đọc được không?
- Migration không đảo ngược được (đã xoá cột).
- Tác dụng ra bên ngoài (email đã gửi, tiền đã trừ).

Khi rollback không đủ, giải pháp là **roll forward**: sửa nhanh và deploy bản vá, kết hợp script sửa dữ liệu. Vì vậy quy tắc ở ShopNow: mỗi release phải rollback được về bản ngay trước; điều gì làm mất khả năng đó (xoá cột, đổi định dạng sự kiện) tách thành release riêng sau khi bản mới đã ổn định.

### 3.8 Dark launch và shadow traffic

Hai biến thể giúp kiểm tra bản mới trước cả canary:

- **Dark launch**: code mới chạy trên production với traffic thật nhưng kết quả **không trả cho người dùng**. Ví dụ ShopNow tính phí vận chuyển bằng cả thuật toán cũ và mới, trả kết quả cũ, ghi lại chênh lệch; khi chênh lệch dưới ngưỡng trong một tuần mới bật thuật toán mới bằng flag.
- **Shadow traffic** (mirroring): gateway hoặc service mesh nhân bản một phần request sang bản mới, bỏ qua phản hồi của bản mới. Hợp với API chỉ đọc; với API ghi phải cô lập tác dụng phụ (database riêng, không gửi sự kiện) nếu không sẽ ghi trùng.

Cả hai tốn thêm tài nguyên và cần so sánh kết quả có chủ đích, nhưng phát hiện được lỗi nghiệp vụ mà không người dùng nào bị ảnh hưởng.

## 4. Sử dụng trong thực tế

### 4.1 Cấu hình rolling update cho service web

```yaml
apiVersion: apps/v1
kind: Deployment
metadata: { name: order-service }
spec:
  replicas: 6
  minReadySeconds: 10            # Pod Ready phải ổn định 10 giây mới tính là sẵn sàng
  progressDeadlineSeconds: 600   # 10 phút không tiến triển thì đánh dấu thất bại
  revisionHistoryLimit: 5        # giữ ReplicaSet cũ để rollback nhanh
  strategy:
    type: RollingUpdate
    rollingUpdate:
      maxSurge: 25%
      maxUnavailable: 0          # luôn đủ năng lực trong lúc cập nhật
```

```bash
kubectl -n shopnow rollout status deploy/order-service --timeout=10m   # pipeline chờ kết quả
kubectl -n shopnow rollout history deploy/order-service
kubectl -n shopnow rollout undo deploy/order-service                   # khẩn cấp; với GitOps thì revert Git
```

Điểm quyết định:

- `maxUnavailable: 0` cho service phục vụ người dùng; cần đủ tài nguyên dư trên cluster cho Pod surge (nếu không, Pod mới `Pending` và rollout kẹt).
- `minReadySeconds` bắt các Pod Ready rồi chết ngay sau đó.
- Với GitOps, `kubectl rollout undo` làm cluster lệch khỏi Git và bị Argo CD ghi đè; rollback chuẩn là revert commit.

### 4.2 Canary với Argo Rollouts

Argo Rollouts thay Deployment bằng tài nguyên `Rollout` có các bước canary và phân tích:

```yaml
apiVersion: argoproj.io/v1alpha1
kind: Rollout
metadata: { name: order-service, namespace: shopnow }
spec:
  replicas: 6
  selector: { matchLabels: { app.kubernetes.io/name: order-service } }
  template: { }   # giống template của Deployment ở bài trước
  strategy:
    canary:
      trafficRouting:
        plugins:
          argoproj-labs/gatewayAPI: { httpRoute: orders, namespace: shopnow }
      analysis:
        templates: [ { templateName: success-rate } ]
        startingStep: 1
      steps:
        - setWeight: 5
        - pause: { duration: 10m }
        - setWeight: 25
        - pause: { duration: 10m }
        - setWeight: 50
        - pause: { duration: 10m }
---
apiVersion: argoproj.io/v1alpha1
kind: AnalysisTemplate
metadata: { name: success-rate, namespace: shopnow }
spec:
  metrics:
    - name: error-rate
      interval: 2m
      failureLimit: 2
      successCondition: result[0] < 0.01
      provider:
        prometheus:
          address: http://prometheus.monitoring:9090
          query: |
            sum(rate(http_server_requests_seconds_count{app="order-service",role="canary",status=~"5.."}[2m]))
            / sum(rate(http_server_requests_seconds_count{app="order-service",role="canary"}[2m]))
```

Điểm quyết định:

- Định tuyến theo **trọng số ở Gateway** cho tỉ lệ chính xác (5% thật), không phụ thuộc số Pod.
- `failureLimit: 2`: hai lần đo lỗi liên tiếp mới abort, tránh rollback vì một điểm nhiễu.
- Thêm metric nghiệp vụ (tỉ lệ đơn hàng tạo thành công) vào AnalysisTemplate cho service quan trọng.
- Tổng thời gian canary khoảng 30 phút; với thay đổi khẩn cấp có thể `promote --full` có kiểm soát.

### 4.3 Feature flag trong Spring Boot

```java
import dev.openfeature.sdk.Client;
import dev.openfeature.sdk.MutableContext;
import org.springframework.stereotype.Service;

@Service
public class CheckoutService {
    private final Client flags;
    private final InstallmentPayment installment;
    private final CardPayment card;

    public CheckoutService(Client flags, InstallmentPayment installment, CardPayment card) {
        this.flags = flags; this.installment = installment; this.card = card;
    }

    public PaymentResult pay(Order order) {
        var ctx = new MutableContext(order.customerId());          // phân bổ ổn định theo người dùng
        boolean useInstallment = order.wantsInstallment()
            && flags.getBooleanValue("checkout.installment", false, ctx);   // mặc định tắt khi lỗi
        return useInstallment ? installment.pay(order) : card.pay(order);
    }
}
```

Quy tắc của ShopNow:

- Giá trị mặc định là **an toàn** (tắt) khi dịch vụ flag không phản hồi; SDK cache giá trị cục bộ.
- Mỗi flag release có **chủ sở hữu và ngày hết hạn** trong mô tả; quá hạn thì có ticket dọn tự động.
- Không lồng flag trong flag; không dùng flag release cho cấu hình lâu dài.
- Kill switch (ops flag) cho tính năng nặng: tắt gợi ý sản phẩm khi hệ thống quá tải, đã kiểm tra trước trong game day.

### 4.4 Chọn chiến lược theo loại thay đổi

| Loại thay đổi | Chiến lược ở ShopNow |
|---|---|
| Sửa lỗi nhỏ, nâng cấp thư viện | Rolling update qua staging, canary ngắn cho service quan trọng |
| Thay đổi logic nghiệp vụ quan trọng (thanh toán, giá) | Canary có phân tích nghiệp vụ, kèm feature flag |
| Tính năng mới lớn | Merge sớm sau flag, bật dần theo phần trăm người dùng |
| Nâng cấp phiên bản lớn của framework, JVM | Canary chậm (thêm bước 1% và theo dõi bộ nhớ, GC) |
| Thay đổi hạ tầng (database, cụm Kafka mới) | Blue-green ở tầng hạ tầng, chuyển traffic có kế hoạch |
| Job batch, worker không phục vụ người dùng | Rolling hoặc recreate |

### 4.5 Danh sách kiểm tra trước khi rollback

Khi canary hoặc rolling bị lỗi, người trực đi qua danh sách:

1. Bản mới đã ghi dữ liệu định dạng mới chưa (cột mới, trường JSON mới, sự kiện mới)? Bản cũ có đọc được không?
2. Migration của bản này có xoá hay đổi gì không đảo ngược được không?
3. Có tác dụng ra bên ngoài cần bù trừ không (thanh toán, email)?
4. Lỗi có nằm sau flag không? Nếu có, **tắt flag** nhanh hơn rollback.
5. Nếu cả ba câu đầu ổn: rollback (revert Git). Nếu không: roll forward với bản vá và script dữ liệu, giảm thiểu bằng flag trong lúc chờ.

Ghi kết quả vào kênh sự cố để postmortem (bài [SRE và xử lý sự cố](sre-slo-incident)).

### 4.6 Theo dõi trong lúc deploy

Dashboard deploy của mỗi service hiển thị:

- Tỉ lệ lỗi và độ trễ **tách theo phiên bản** (nhãn `version` từ image tag).
- Số Pod Ready theo ReplicaSet, số lần restart.
- Chỉ số nghiệp vụ chính (đơn hàng mỗi phút, tỉ lệ thanh toán thành công).
- Đánh dấu thời điểm deploy trên đồ thị (annotation từ Argo CD) để liên hệ thay đổi với biến động.

Cảnh báo vẫn theo SLO; dashboard này giúp người đang deploy thấy ngay khác biệt giữa hai phiên bản mà không phải tự lọc số liệu.

### 4.7 Blue-green cho thay đổi hạ tầng

Khi ShopNow nâng PostgreSQL từ phiên bản 14 lên 16, nâng tại chỗ cần dừng database hàng chục phút. Cách làm blue-green ở tầng hạ tầng:

1. Dựng cụm **green** chạy phiên bản mới, đồng bộ dữ liệu từ **blue** bằng logical replication; theo dõi độ trễ sao chép.
2. Chạy test đọc và so sánh truy vấn chậm trên green bằng bản sao traffic đọc trong vài ngày.
3. Chuẩn bị chuyển: hạ TTL bản ghi DNS (hoặc dùng proxy kết nối như PgBouncer làm điểm chuyển), chốt lịch vào giờ thấp điểm.
4. Chuyển: tạm dừng ghi ở ứng dụng vài giây (chế độ chỉ đọc qua flag), chờ green bắt kịp hoàn toàn, đổi điểm kết nối, mở ghi.
5. Giữ blue và sao chép ngược (green về blue) trong 48 giờ để có đường quay lại.

Cùng mẫu áp dụng cho chuyển cụm Kafka, nâng cấp cluster Kubernetes lớn (dựng cluster mới, chuyển traffic dần bằng DNS có trọng số), đổi nhà cung cấp CDN. Điểm khó luôn là **dữ liệu có trạng thái**: ứng dụng không trạng thái chuyển dễ, dữ liệu cần đồng bộ và một khoảnh khắc chuyển có kiểm soát.

### 4.8 Deploy consumer và worker

Service không phục vụ HTTP có rủi ro khác khi deploy:

- **Consumer Kafka**: mỗi Pod dừng và khởi động gây rebalance; rolling 10 Pod là 20 lần rebalance. Dùng cooperative rebalancing và static membership, `maxSurge` nhỏ (bài [Rebalance consumer Kafka](kafka-consumer-rebalancing)).
- **Canary cho consumer** không chia theo request được: chia theo partition (một vài Pod canary nhận vài partition) và so sánh tỉ lệ lỗi xử lý, lag theo phiên bản.
- **Job theo lịch**: deploy không được cắt ngang job đang chạy; job phải idempotent hoặc có checkpoint để chạy lại an toàn.
- **Định dạng message**: consumer phiên bản mới phải lên trước khi producer gửi định dạng mới; ngược lại khi rollback.

Pipeline của ShopNow gắn nhãn loại workload (`web`, `consumer`, `job`) cho mỗi service để chọn chiến lược mặc định phù hợp thay vì một cấu hình cho tất cả.

## 5. Bẫy thường gặp và sự cố

### 5.1 Rolling update đẩy lỗi nghiệp vụ lên 100%

- **Triệu chứng:** phí vận chuyển đơn quốc tế sai trong 2 giờ sau deploy; mọi chỉ số kỹ thuật bình thường.
- **Nguyên nhân gốc:** rolling update chỉ kiểm tra readiness; lỗi nghiệp vụ không làm Pod chưa sẵn sàng.
- **Khắc phục ngay:** rollback, sửa dữ liệu đơn bị ảnh hưởng.
- **Phòng ngừa:** canary với chỉ số nghiệp vụ cho service liên quan tới tiền; feature flag cho logic mới.

### 5.2 Rollback thất bại vì sự kiện định dạng mới

- **Triệu chứng:** sau rollback, consumer báo lỗi đọc message, lag tăng.
- **Nguyên nhân gốc:** bản mới đã gửi sự kiện với trường bắt buộc mới mà bản cũ không đọc được.
- **Khắc phục ngay:** roll forward bản sửa consumer; hoặc bỏ qua message lỗi có ghi lại để xử lý sau.
- **Phòng ngừa:** tương thích hai chiều cho sự kiện; kiểm tra tương thích schema trong CI; consumer cập nhật trước producer.

### 5.3 Rollout kẹt vì thiếu tài nguyên cho Pod surge

- **Triệu chứng:** deploy chạy 10 phút rồi báo quá hạn; một Pod mới `Pending`.
- **Nguyên nhân gốc:** `maxUnavailable: 0` cần thêm Pod, nhưng cluster không còn chỗ (requests đầy).
- **Khắc phục ngay:** tạm tăng node, hoặc tạm cho `maxUnavailable: 1`.
- **Phòng ngừa:** giữ dung lượng dự phòng; autoscaler cho node (bài [Autoscaling](kubernetes-autoscaling)).

### 5.4 Canary không đủ traffic để kết luận

- **Triệu chứng:** canary "đạt" mọi bước, nhưng lỗi xuất hiện ở 100%.
- **Nguyên nhân gốc:** service ít traffic, 5% chỉ vài request mỗi phút; lỗi xảy ra ở loại request hiếm.
- **Khắc phục ngay:** rollback.
- **Phòng ngừa:** canary theo thời gian dài hơn hoặc số request tối thiểu; test tổng hợp (synthetic) cho luồng hiếm.

:::pitfall Flag tắt nhưng code mới vẫn chạy
Đặt kiểm tra flag ở tầng giao diện nhưng phần backend mới (job, consumer) vẫn chạy và ghi dữ liệu. Flag phải bọc **mọi** điểm vào của tính năng, kể cả xử lý nền; kiểm tra bằng test với flag tắt.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Chiến lược | Gián đoạn | Phạm vi lỗi | Rollback | Chi phí tài nguyên | Dùng khi |
|---|---|---|---|---|---|
| Recreate | Có | 100% | Deploy lại | Thấp | Không thể chạy hai bản cùng lúc |
| Rolling update | Không | Tăng dần tới 100% nhanh | Rolling ngược (phút) | Thêm `maxSurge` | Mặc định cho đa số service |
| Blue-green | Không | 100% sau khi chuyển | Tức thì | Gấp đôi lúc chuyển | Cần kiểm tra trên hạ tầng thật, rollback tức thì |
| Canary | Không | Theo tỉ lệ (5%, 25%) | Tự động | Thêm ít | Thay đổi rủi ro, traffic đủ lớn |
| Feature flag | Không | Theo phần trăm người dùng | Tắt flag (giây) | Không | Tách release khỏi deploy |

## 7. Góc phỏng vấn

:::interview "Rolling update, blue-green và canary khác nhau thế nào? Khi nào chọn cái nào?"
Rolling update thay dần Pod theo maxSurge và maxUnavailable, chỉ chuyển khi Pod mới Ready; không cần thêm nhiều tài nguyên nhưng chỉ bắt lỗi khởi động, lỗi nghiệp vụ vẫn lên 100%. Blue-green dựng đủ môi trường mới rồi chuyển traffic một lần, rollback tức thì nhưng tốn gấp đôi tài nguyên và mọi người dùng chuyển cùng lúc. Canary cho một phần nhỏ traffic dùng bản mới, phân tích tỉ lệ lỗi, độ trễ và chỉ số nghiệp vụ, tăng dần hoặc tự rollback; cần đủ traffic và metric tách theo phiên bản. Mặc định rolling; canary cho service quan trọng; blue-green cho thay đổi hạ tầng; tất cả đòi hai phiên bản liền kề tương thích.
:::

:::interview "Feature flag dùng để làm gì? Rollback an toàn cần những điều kiện gì?"
Feature flag tách deploy khỏi release: code lên production nhưng tắt, bật dần theo phần trăm người dùng, tắt trong vài giây không cần deploy; còn dùng làm kill switch và A/B test. Flag release phải có chủ và hạn để dọn. Rollback an toàn cần bản cũ đọc được mọi thứ bản mới đã ghi: schema theo expand và contract, sự kiện tương thích hai chiều, cache có phiên bản, không migration phá huỷ trong cùng release, không tác dụng bên ngoài không bù được. Khi không đủ điều kiện thì roll forward bản vá và giảm thiểu bằng flag.
:::

## Key takeaways

- Deploy là đưa code lên, release là cho người dùng thấy; feature flag tách hai việc này.
- Rolling update chỉ an toàn với readiness probe và chỉ bắt lỗi khởi động, không bắt lỗi nghiệp vụ.
- Canary cần đủ traffic, metric tách theo phiên bản và chỉ số nghiệp vụ để tự rollback có ý nghĩa.
- Mọi chiến lược giả định hai phiên bản liền kề chạy cùng lúc: API, schema, sự kiện phải tương thích hai chiều.
- Rollback code dễ, rollback dữ liệu khó; không rollback được thì roll forward và giảm thiểu bằng flag.
