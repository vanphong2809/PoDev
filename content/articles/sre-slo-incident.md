---
id: art-sre-slo-incident
slug: sre-slo-incident
title: "SRE thực hành: SLI, SLO, error budget, cảnh báo burn rate và xử lý sự cố"
summary: "SLI, SLO, error budget và chính sách dùng error budget; cảnh báo theo burn rate nhiều cửa sổ thay cho ngưỡng; on-call và runbook; quy trình xử lý sự cố với vai trò rõ ràng; postmortem không đổ lỗi."
topic: devops
subtopic: "Nâng cao"
level: advanced
readTimeMin: 30
tags: [sre, slo, error-budget, burn-rate, incident, postmortem, on-call]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-29, q-devops-30, q-devops-31]
relatedArticles: [devops-fundamentals, deployment-strategies, kubernetes-production-incidents, platform-engineering]
---

"Hệ thống cần ổn định đến mức nào?" là câu hỏi mà phần lớn đội trả lời bằng cảm tính: "càng ổn định càng tốt", rồi đặt cảnh báo CPU trên 80%, nhận 40 cảnh báo mỗi đêm, tắt chuông, và bỏ lỡ sự cố thật. SRE (Site Reliability Engineering) thay cảm tính bằng con số có thoả thuận: đo trải nghiệm người dùng bằng **SLI**, đặt mục tiêu **SLO**, coi phần còn lại là **error budget** được phép tiêu cho việc ra tính năng, và chỉ đánh thức người trực khi ngân sách đó đang bị đốt nhanh. Khi sự cố xảy ra, một quy trình có vai trò rõ ràng thay cho cuộc gọi mười người cùng nói, và postmortem không đổ lỗi biến mỗi sự cố thành cải tiến. Bài này đi qua cả chuỗi đó với ví dụ cụ thể từ ShopNow.

## 1. Tổng quan: SRE là gì và giải quyết vấn đề gì

Mục này trả lời: vì sao "càng ổn định càng tốt" là mục tiêu sai, và SLO, cảnh báo, quy trình sự cố nối với nhau thế nào.

### 1.1 Vấn đề cần giải quyết

Tình trạng vận hành của **ShopNow** trước khi áp dụng SRE:

- 37 quy tắc cảnh báo, phần lớn theo tài nguyên (CPU, bộ nhớ, đĩa); trung bình 25 cảnh báo mỗi đêm, 90% không cần hành động. Người trực tắt thông báo.
- Một sự cố thanh toán lỗi 8% kéo dài 50 phút trước khi có người biết, vì không cảnh báo nào nhìn vào tỉ lệ lỗi của người dùng.
- Tranh cãi lặp lại giữa đội sản phẩm ("ra tính năng nhanh hơn") và đội vận hành ("đừng deploy nữa"), không có tiêu chí chung.
- Sự cố lớn: 12 người vào cuộc gọi, không ai rõ ai quyết định, ba người cùng thử ba cách sửa, thông báo cho khách hàng đến muộn 1 giờ.
- Postmortem kết thúc bằng "anh X chạy nhầm lệnh, cần cẩn thận hơn"; sáu tháng sau sự cố tương tự xảy ra với người khác.

### 1.2 SRE là gì

Cách tiếp cận vận hành bằng tư duy kỹ thuật phần mềm, với vài ý tưởng cốt lõi:

1. **Độ tin cậy là một tính năng** có mục tiêu đo được, không phải "tối đa".
2. **100% là mục tiêu sai**: người dùng không phân biệt được 99,99% với 100% (mạng di động của họ còn kém hơn), và chi phí để đạt mỗi số 9 tăng theo cấp số nhân.
3. **Error budget** biến mục tiêu thành công cụ ra quyết định chung giữa sản phẩm và vận hành.
4. **Cảnh báo theo triệu chứng** người dùng thấy, không theo nguyên nhân tiềm năng.
5. **Giảm việc tay lặp lại** (toil) bằng tự động hoá.
6. **Học từ sự cố** không đổ lỗi.

Hình dung hợp đồng giao hàng: "95% đơn giao trong 2 ngày". Con số đó cho biết khi nào phải lo (tuần này mới đạt 91%), cho phép thử tuyến giao mới (còn dư ngân sách 5% đơn trễ), và không đòi hỏi trực thăng để giao mọi đơn trong 1 giờ.

### 1.3 Dùng để làm gì

- Biết hệ thống có đang **đủ tốt cho người dùng** không, bằng một con số.
- Quyết định khi nào ưu tiên tính năng, khi nào ưu tiên độ tin cậy.
- Cảnh báo ít mà đúng: mỗi lần chuông kêu là có việc cần làm ngay.
- Xử lý sự cố nhanh, có trật tự, liên lạc rõ ràng.
- Sự cố không lặp lại.

### 1.4 Khi nào làm nhẹ hơn

Dự án nhỏ một đội, ít người dùng: một hai SLO cho luồng chính và một cảnh báo burn rate là đủ; quy trình sự cố có thể chỉ là một trang hướng dẫn. Đừng xây hệ thống SLO cho 200 endpoint trước khi có SLO tốt cho 3 luồng quan trọng nhất.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DevOps là gì](devops-fundamentals), [Observability](system-design-observability).

- **Mục 2**: thuật ngữ.
- **Mục 3**: chọn SLI; SLO và cửa sổ; error budget; chính sách error budget; burn rate; cảnh báo nhiều cửa sổ; on-call và runbook; vòng đời sự cố; postmortem.
- **Mục 4**: SLO của ShopNow, quy tắc Prometheus, chính sách error budget thực tế, tổ chức on-call, chỉ huy sự cố, mẫu postmortem, giảm toil.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: vận hành production. **Mục 8**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **SLI** | Chỉ số đo trải nghiệm: tỉ lệ sự kiện tốt trên sự kiện hợp lệ | Request thanh toán thành công và dưới 1 giây / tổng |
| **SLO** | Mục tiêu cho SLI trong một cửa sổ | 99,9% trong 28 ngày |
| **SLA** | Cam kết hợp đồng với khách hàng, có hệ quả (hoàn tiền) | 99,5%, lỏng hơn SLO |
| **Error budget** | Phần được phép không tốt: 1 − SLO | 0,1% ≈ 40 phút mỗi 28 ngày |
| **Burn rate** | Tốc độ tiêu error budget so với tốc độ "vừa hết đúng cuối cửa sổ" | 14,4 = hết ngân sách 28 ngày trong khoảng 2 ngày |
| **Toil** | Việc tay, lặp lại, tự động hoá được, không tạo giá trị lâu dài | Khởi động lại service bằng tay mỗi tuần |
| **Incident Commander (IC)** | Người điều phối sự cố, không trực tiếp sửa | Người trực chính hoặc người được chỉ định |
| **MTTR** | Thời gian trung bình khôi phục | Chỉ số DORA |
| **Postmortem** | Phân tích sau sự cố, không đổ lỗi | Dòng thời gian, nguyên nhân, hành động |

**Mô hình tư duy:** **error budget là tiền tiêu được, không phải tiền phạt**. SLO 99,9% nghĩa là đội **được phép** để 0,1% request lỗi; mỗi lần deploy có rủi ro, mỗi thử nghiệm là một khoản chi. Còn ngân sách thì cứ deploy nhanh; ngân sách bị đốt nhanh bất thường thì đánh thức người trực; hết ngân sách thì dồn sức cho độ tin cậy. Một con số thay cho cuộc tranh cãi.

## 3. Cơ chế hoạt động

Mục này đi từ đo lường (SLI, SLO), qua ra quyết định (error budget) và cảnh báo (burn rate), tới phản ứng (sự cố, postmortem).

### 3.1 Chọn SLI

SLI tốt đo **thứ người dùng cảm nhận**, ở **điểm gần người dùng nhất** có thể đo được, dưới dạng **tỉ lệ**:

```text
SLI = số sự kiện tốt / số sự kiện hợp lệ
```

Các loại phổ biến:

| Loại | Sự kiện tốt | Đo ở |
|---|---|---|
| **Availability** | Request không lỗi phía server (không 5xx, không timeout) | Load balancer, gateway |
| **Latency** | Request hoàn tất dưới ngưỡng | Gateway (histogram) |
| **Freshness** | Dữ liệu được cập nhật trong thời hạn | Pipeline dữ liệu, consumer |
| **Correctness** | Kết quả đúng | Kiểm tra mẫu, đối soát |
| **Throughput / completion** | Job hoàn tất | Batch, xử lý bất đồng bộ |

Quyết định chi tiết:

- **Sự kiện hợp lệ**: loại bỏ request lỗi do client (4xx thường không tính là lỗi của mình, trừ 429 do chính mình giới hạn), traffic kiểm tra sức khoẻ, bot.
- **Ngưỡng latency** chọn theo trải nghiệm: tìm kiếm dưới 300 ms, thanh toán dưới 2 giây.
- **Đo ở đâu**: đo ở ứng dụng bỏ sót request không tới được ứng dụng (502 ở load balancer, lỗi DNS); đo ở load balancer hoặc gateway sát người dùng hơn. Kiểm tra tổng hợp (synthetic) bổ sung cho luồng ít traffic.
- Một **hành trình người dùng** (user journey) như "đặt hàng" có thể gồm nhiều request; SLI theo hành trình gần trải nghiệm hơn SLI theo endpoint.

### 3.2 SLO và cửa sổ

SLO = SLI ≥ mục tiêu trong một **cửa sổ**:

- **Cửa sổ trượt** (28 hoặc 30 ngày gần nhất): phản ánh trải nghiệm gần đây, không "reset" đột ngột. Dùng cho vận hành.
- **Cửa sổ lịch** (tháng, quý): hợp với báo cáo, SLA.

Đặt mục tiêu:

1. Bắt đầu từ **hiệu năng lịch sử** (3 tháng qua đạt 99,95%) và **nhu cầu người dùng**, không từ mong muốn.
2. Đặt **thấp hơn** mức đang đạt một chút để có ngân sách thật sự tiêu được.
3. SLO phải **chặt hơn SLA** để có cảnh báo trước khi vi phạm hợp đồng.
4. Dịch vụ phụ thuộc không thể có SLO cao hơn phụ thuộc của nó mà không có dự phòng: `checkout` gọi `payment-provider` 99,9% thì `checkout` khó đạt 99,99%.

Bảng quy đổi (cửa sổ 30 ngày):

| SLO | Error budget | Thời gian tương đương |
|---|---|---|
| 99% | 1% | 7 giờ 12 phút |
| 99,5% | 0,5% | 3 giờ 36 phút |
| 99,9% | 0,1% | 43 phút |
| 99,95% | 0,05% | 21 phút |
| 99,99% | 0,01% | 4 phút 19 giây |

### 3.3 Error budget và chính sách

Error budget còn lại = 1 − (số sự kiện xấu / (tổng sự kiện × (1 − SLO))). Theo dõi trên dashboard dạng "còn 62% ngân sách".

Error budget chỉ có ý nghĩa khi đi kèm **chính sách** được sản phẩm và kỹ thuật **cùng ký**:

- **Còn nhiều ngân sách**: deploy bình thường, được thử nghiệm rủi ro hơn.
- **Ngân sách dưới 25%**: deploy cần canary dài hơn; ưu tiên sửa các vấn đề đã biết.
- **Hết ngân sách**: dừng ra tính năng mới (trừ bản sửa lỗi và cải tiến độ tin cậy) tới khi SLI phục hồi; postmortem bắt buộc cho mọi sự cố tiêu trên 20% ngân sách.
- **Ngoại lệ**: sự cố do phụ thuộc bên ngoài nằm ngoài kiểm soát được ghi nhận riêng, quyết định có tính hay không phải thống nhất trước.

Ngược lại, ngân sách **luôn dư rất nhiều** cũng là tín hiệu: SLO quá lỏng, hoặc đội đang quá thận trọng (có thể deploy nhanh hơn).

### 3.4 Burn rate

**Burn rate** = tỉ lệ lỗi hiện tại / tỉ lệ lỗi được phép (1 − SLO).

- Burn rate **1**: tiêu đúng tốc độ để hết ngân sách đúng cuối cửa sổ.
- Burn rate **14,4** với cửa sổ 30 ngày: trong 1 giờ tiêu 14,4 × 1/720 = **2%** ngân sách cả tháng; giữ nguyên thì hết ngân sách trong khoảng 2 ngày.
- Với SLO 99,9%, burn rate 14,4 tương ứng tỉ lệ lỗi 1,44%.

Vì sao cảnh báo theo burn rate tốt hơn ngưỡng tỉ lệ lỗi cố định:

- Ngưỡng "lỗi > 1% trong 5 phút" kêu khi có đợt lỗi ngắn tiêu rất ít ngân sách (báo động giả), và **không** kêu khi lỗi 0,5% kéo dài 3 ngày (tiêu hết ngân sách âm thầm).
- Burn rate gắn cảnh báo với **hệ quả cho người dùng** theo thời gian: kêu khi tốc độ tiêu đủ nghiêm trọng để đáng hành động.

### 3.5 Cảnh báo nhiều cửa sổ, nhiều mức burn rate

Mẫu được dùng rộng rãi (theo SRE Workbook) cho SLO 30 ngày:

| Mức | Cửa sổ dài | Cửa sổ ngắn | Burn rate | Tiêu ngân sách | Hành động |
|---|---|---|---|---|---|
| Nghiêm trọng | 1 giờ | 5 phút | 14,4 | 2% | Gọi người trực (page) |
| Cao | 6 giờ | 30 phút | 6 | 5% | Gọi người trực |
| Chậm | 3 ngày | 6 giờ | 1 | 10% | Ticket, xử lý giờ làm việc |

Cảnh báo kêu khi **cả hai** cửa sổ vượt ngưỡng:

- **Cửa sổ dài** đảm bảo lượng ngân sách bị tiêu là đáng kể (không kêu vì một đợt nhiễu vài giây).
- **Cửa sổ ngắn** (khoảng 1/12 cửa sổ dài) đảm bảo vấn đề **vẫn đang diễn ra**: khi sự cố đã hết, cửa sổ ngắn tụt xuống ngay và cảnh báo tự tắt, thay vì kêu thêm cả giờ do cửa sổ dài còn chứa lỗi cũ.

```flow
title: Error budget bị đốt nhanh: cảnh báo burn rate 1 giờ và 5 phút cùng kêu, trực ca xử lý
actors: Prometheus, Alertmanager, Người trực, checkout-service
checkout-service -> Prometheus: 20:05 sau deploy, tỉ lệ lỗi thanh toán 2,1% (SLO 99,9%)
Prometheus -> Prometheus: burn rate 5 phút = 21 > 14,4; cửa sổ 1 giờ = 4: chưa đủ
Prometheus -> Prometheus: 20:12 burn rate 1 giờ vượt 14,4 khi lỗi kéo dài | Đã tiêu khoảng 2% ngân sách 30 ngày.
Prometheus -> Alertmanager: cảnh báo CheckoutErrorBudgetBurnFast (cả hai cửa sổ vượt)
Alertmanager -> Người trực: page kèm link dashboard SLO và runbook
Người trực -> checkout-service: thấy deploy lúc 20:03; rollback bằng revert Git
checkout-service -> Prometheus: 20:20 tỉ lệ lỗi về 0,05%
Prometheus -> Alertmanager: burn rate 5 phút tụt dưới ngưỡng: cảnh báo tự resolve
note Alertmanager: chỉ ngưỡng 1 giờ: cảnh báo kêu thêm gần 1 giờ sau khi đã sửa; chỉ ngưỡng 5 phút: kêu vì mọi đợt nhiễu ngắn
```

### 3.6 On-call và runbook

On-call bền vững cần:

- **Lịch luân phiên** đủ người (ít nhất 6–8 người cho trực 24/7 một tuần mỗi lượt), có người trực chính và phụ.
- **Mỗi cảnh báo gọi người phải hành động được**: nếu câu trả lời là "chờ xem" thì đó là ticket, không phải page. Theo dõi số page mỗi ca; mục tiêu vài lần mỗi tuần, không phải mỗi đêm.
- **Runbook** gắn với từng cảnh báo: cảnh báo này nghĩa là gì, dashboard nào xem trước, kiểm tra gì, cách giảm thiểu phổ biến (rollback, tắt flag, tăng replica), khi nào leo thang, liên hệ ai.
- **Bàn giao ca**: tóm tắt sự kiện, việc còn dở.
- **Bù đắp và nghỉ**: trực đêm có ngày nghỉ bù; cảnh báo ồn được coi là lỗi cần sửa.

### 3.7 Vòng đời sự cố

```flow
title: Vòng đời sự cố: phát hiện, chỉ huy, giảm thiểu, khôi phục, postmortem
actors: Người trực, Incident Commander, Đội kỹ thuật, Kênh liên lạc
Người trực -> Người trực: nhận page; xác nhận ảnh hưởng người dùng trong 5 phút
Người trực -> Incident Commander: tuyên bố sự cố SEV-2, mở kênh riêng | Người trực có thể tự làm IC ban đầu.
Incident Commander -> Đội kỹ thuật: giao vai trò: người điều tra chính, người liên lạc, người ghi chép
Đội kỹ thuật -> Đội kỹ thuật: giảm thiểu trước, tìm nguyên nhân sau: rollback, tắt flag, chuyển traffic
Incident Commander -> Kênh liên lạc: cập nhật trạng thái mỗi 30 phút cho nội bộ và trang trạng thái
Đội kỹ thuật --> Incident Commander: SLI phục hồi; theo dõi 30 phút
Incident Commander -> Kênh liên lạc: tuyên bố đã khôi phục; giao người viết postmortem
Đội kỹ thuật -> Đội kỹ thuật: postmortem trong 5 ngày làm việc: dòng thời gian, nguyên nhân, hành động
note Incident Commander: IC điều phối và quyết định, không tự tay sửa; người sửa không phải trả lời câu hỏi của lãnh đạo
```

Nguyên tắc cốt lõi:

1. **Tuyên bố sự cố sớm**: chi phí tuyên bố nhầm thấp, chi phí tuyên bố muộn cao.
2. **Vai trò tách biệt**: IC (điều phối, quyết định), người điều tra (sửa), người liên lạc (cập nhật nội bộ, khách hàng), người ghi chép (dòng thời gian).
3. **Giảm thiểu trước, nguyên nhân sau**: rollback ngay cả khi chưa chắc deploy là nguyên nhân, nếu rollback an toàn.
4. **Một kênh duy nhất** cho sự cố; quyết định và hành động được ghi lại với thời gian.
5. **Mức độ** (SEV-1 đến SEV-4) theo ảnh hưởng người dùng, quyết định ai được gọi và tần suất cập nhật.

### 3.8 Postmortem không đổ lỗi

Postmortem trả lời "hệ thống đã cho phép điều này xảy ra như thế nào", không phải "ai làm sai":

- **Không đổ lỗi** vì con người luôn sẽ mắc lỗi; nếu một người có thể xoá database production bằng một lệnh gõ nhầm, vấn đề là hệ thống cho phép lệnh đó. Đổ lỗi làm mọi người giấu thông tin, và postmortem mất giá trị.
- Nội dung: tóm tắt, ảnh hưởng (người dùng, thời gian, ngân sách tiêu), **dòng thời gian** chi tiết (phát hiện lúc nào, sau bao lâu, ai làm gì), **nguyên nhân và yếu tố góp phần** (thường nhiều, không một "nguyên nhân gốc" duy nhất), điều gì đã tốt, điều gì may mắn, **hành động** có chủ sở hữu và hạn.
- Hành động ưu tiên **thay đổi hệ thống** (chặn bằng công cụ, tự động hoá, cảnh báo sớm hơn) hơn là "cẩn thận hơn", "đào tạo lại".
- Postmortem được đọc rộng rãi; hành động được theo dõi tới khi xong.

## 4. Sử dụng trong thực tế

### 4.1 SLO của ShopNow

Ba hành trình quan trọng nhất, mỗi hành trình hai SLO:

| Hành trình | SLI availability | SLI latency | SLO (28 ngày trượt) |
|---|---|---|---|
| Xem và tìm sản phẩm | Request không 5xx ở gateway | Dưới 300 ms | 99,9% / 99% |
| Đặt hàng (checkout) | Request không 5xx, không timeout | Dưới 1,5 giây | 99,95% / 99% |
| Xử lý đơn sau đặt | Đơn chuyển sang "đã xác nhận" trong 2 phút | — | 99,5% |

Tài liệu SLO của mỗi hành trình ghi: định nghĩa SLI chính xác (truy vấn), sự kiện nào bị loại, ai sở hữu, lý do chọn mục tiêu, chính sách error budget, ngày xem lại (mỗi quý).

### 4.2 Quy tắc Prometheus cho SLO và burn rate

```yaml
groups:
  - name: slo-checkout
    rules:
      # Tỉ lệ lỗi theo nhiều cửa sổ (recording rules)
      - record: slo:checkout_errors:ratio_rate5m
        expr: |
          sum(rate(gateway_requests_total{route="/checkout",code=~"5..|timeout"}[5m]))
          / sum(rate(gateway_requests_total{route="/checkout"}[5m]))
      - record: slo:checkout_errors:ratio_rate1h
        expr: |
          sum(rate(gateway_requests_total{route="/checkout",code=~"5..|timeout"}[1h]))
          / sum(rate(gateway_requests_total{route="/checkout"}[1h]))
      # ... tương tự cho 30m, 6h, 3d
      - alert: CheckoutErrorBudgetBurnFast
        expr: |
          slo:checkout_errors:ratio_rate1h > (14.4 * 0.0005)
          and slo:checkout_errors:ratio_rate5m > (14.4 * 0.0005)
        labels: { severity: page, slo: checkout-availability }
        annotations:
          summary: "Checkout đang tiêu error budget nhanh (2% trong 1 giờ)"
          runbook: "https://runbooks.shopnow.internal/checkout/error-budget-burn"
          dashboard: "https://grafana.shopnow.internal/d/slo-checkout"
      - alert: CheckoutErrorBudgetBurnSlow
        expr: |
          slo:checkout_errors:ratio_rate3d > (1 * 0.0005)
          and slo:checkout_errors:ratio_rate6h > (1 * 0.0005)
        labels: { severity: ticket, slo: checkout-availability }
```

Điểm quyết định:

- `0.0005` là error budget của SLO 99,95%.
- Recording rule tính sẵn tỉ lệ theo từng cửa sổ để cảnh báo nhẹ và dashboard nhanh.
- Mỗi cảnh báo có link runbook và dashboard; không có runbook thì không được bật cảnh báo page.
- Công cụ như Sloth hoặc Pyrra sinh các quy tắc này từ một khai báo SLO ngắn, tránh viết tay sai.
- Với luồng ít traffic (vài request mỗi phút), cửa sổ 5 phút quá nhiễu: thêm điều kiện số request tối thiểu, hoặc dùng kiểm tra tổng hợp.

### 4.3 Chính sách error budget thực tế

Văn bản chính sách của ShopNow (rút gọn), do trưởng sản phẩm và trưởng kỹ thuật ký:

1. Ngân sách được tính theo cửa sổ 28 ngày trượt, hiển thị trên dashboard công khai cho mọi đội.
2. **Hết ngân sách** của một hành trình: đội sở hữu dừng deploy tính năng mới cho hành trình đó; chỉ deploy bản sửa lỗi, cải tiến độ tin cậy, và thay đổi đã được duyệt ngoại lệ. Kết thúc khi ngân sách dương trở lại.
3. Sự cố tiêu trên 20% ngân sách: postmortem bắt buộc, ít nhất một hành động phòng ngừa ưu tiên P1.
4. Ngân sách tiêu bởi phụ thuộc bên ngoài (nhà cung cấp thanh toán) vẫn tính; hành động là thêm dự phòng hoặc thoả thuận lại SLO với phụ thuộc.
5. Tranh chấp được trưởng kỹ thuật quyết định trong 1 ngày làm việc.

Lần đầu áp dụng: checkout hết ngân sách sau hai sự cố liên tiếp; đội dừng tính năng 9 ngày, dành thời gian thêm canary có phân tích nghiệp vụ (bài [Chiến lược deploy](deployment-strategies)) và sửa timeout tới nhà cung cấp. Ba tháng sau không hết ngân sách lần nào.

### 4.4 Dọn cảnh báo

Từ 37 quy tắc về 9:

1. Liệt kê mọi cảnh báo, số lần kêu trong 30 ngày, số lần có hành động.
2. Cảnh báo theo nguyên nhân (CPU cao, bộ nhớ cao) chuyển thành dashboard hoặc ticket; giữ lại nếu nó báo trước một sự cố chắc chắn sắp xảy ra (đĩa sẽ đầy trong 4 giờ theo xu hướng).
3. Thêm cảnh báo burn rate cho mỗi SLO (2 mức page, 1 mức ticket).
4. Giữ vài cảnh báo "hộp đen" không SLO bắt được: chứng chỉ sắp hết hạn, backup thất bại, hàng đợi dead letter tăng.
5. Mỗi tháng xem lại: cảnh báo nào kêu mà không ai hành động thì sửa hoặc xoá.

Kết quả: page trung bình 3 lần mỗi tuần; sự cố thanh toán kiểu 8% lỗi được phát hiện trong 7 phút thay vì 50.

### 4.5 Chỉ huy sự cố trong thực tế

Mẫu tin nhắn mở sự cố trong kênh `#inc-2026-11-14-checkout`:

```text
[SEV-2] Checkout lỗi ~2% từ 20:05
IC: @an-truc | Điều tra: @binh | Liên lạc: @chi | Ghi chép: @dung
Ảnh hưởng: khoảng 2% thanh toán thất bại, khách thấy "thử lại"
Hiện trạng: nghi do deploy 20:03 checkout-service sha-9e1a, đang rollback
Cập nhật tiếp theo: 20:35
```

Thói quen của IC:

- Hỏi theo nhịp đều: "Chúng ta biết gì? Đang thử gì? Ai đang làm? Khi nào biết kết quả?"
- Chỉ một thay đổi trên production tại một thời điểm, được IC đồng ý, ghi vào kênh.
- Gọi thêm người theo nhu cầu cụ thể ("cần người hiểu database orders"), không gọi tất cả.
- Chuyển IC khi ca dài quá 2–3 giờ.
- Kết thúc rõ ràng: tuyên bố khôi phục, ai viết postmortem, hạn.

Liên lạc với khách hàng qua trang trạng thái: thông báo đầu tiên trong 15 phút với SEV-1/2, ngôn ngữ đơn giản, không đoán nguyên nhân.

### 4.6 Mẫu postmortem

```text
Tiêu đề: Checkout lỗi 2% trong 15 phút sau deploy (2026-11-14)
Ảnh hưởng: ~1.900 thanh toán thất bại; tiêu 31% error budget 28 ngày của checkout
Phát hiện: cảnh báo burn rate sau 7 phút; khôi phục sau 15 phút
Dòng thời gian: 20:03 deploy ... 20:12 page ... 20:14 quyết định rollback ... 20:20 SLI phục hồi
Nguyên nhân và yếu tố góp phần:
  - Thay đổi timeout HTTP client tới nhà cung cấp thanh toán từ 5s xuống 1s
  - Canary 5% chỉ chạy 3 phút, chưa đủ request thanh toán để phân tích
  - Test tích hợp dùng mock nhà cung cấp luôn trả lời trong 50 ms
Điều đã tốt: cảnh báo đúng, rollback 6 phút
Điều may mắn: xảy ra lúc 20h, không phải 20h flash sale ngày mai
Hành động:
  - [P1] Canary checkout tối thiểu 15 phút hoặc 500 request thanh toán (@binh, 21/11)
  - [P1] Timeout tới nhà cung cấp là cấu hình có giới hạn dưới được kiểm tra trong CI (@chi, 28/11)
  - [P2] Mock nhà cung cấp mô phỏng độ trễ p99 thật (@dung, 05/12)
```

Không có tên người trong phần nguyên nhân. Câu hỏi được đặt là "vì sao thay đổi này đi qua được mọi lớp kiểm tra", và mỗi hành động thêm một lớp.

### 4.7 Đo và giảm toil

SRE của ShopNow đặt giới hạn toil dưới 50% thời gian của đội vận hành. Cách làm:

1. Ghi lại trong 2 tuần mọi việc tay lặp lại và thời gian tốn: khởi động lại consumer bị kẹt, xoay vòng chứng chỉ, cấp quyền tạm thời, dọn đĩa node.
2. Xếp theo **tần suất × thời gian × rủi ro sai sót**.
3. Tự động hoá từ trên xuống: cert-manager cho chứng chỉ, công cụ cấp quyền tự phục vụ có hết hạn, liveness đúng thay cho khởi động lại tay, chính sách vòng đời log.
4. Việc tay do sự cố lặp lại thì sửa nguyên nhân chứ không tự động hoá việc tay (tự động khởi động lại consumer kẹt chỉ che giấu lỗi).

Toil giảm từ khoảng 60% xuống 25% sau hai quý, thời gian dư dành cho nền tảng (bài [Nền tảng cho nhiều đội](platform-engineering)).

### 4.8 SLO cho xử lý bất đồng bộ

Hành trình "xử lý đơn sau đặt" không có request để đếm; SLI dựa trên **freshness**:

1. Mỗi đơn có thời điểm tạo và thời điểm chuyển sang "đã xác nhận" (ghi bởi consumer của `inventory-service` và `payment-service`).
2. Sự kiện tốt: đơn được xác nhận trong vòng 2 phút. Sự kiện hợp lệ: mọi đơn đã tạo quá 2 phút (đơn mới tạo chưa đủ thời gian thì chưa xét).
3. Đơn kẹt mãi không xác nhận vẫn phải được tính là xấu: một job đếm định kỳ các đơn quá hạn chưa xác nhận và xuất thành metric, vì nếu chỉ đếm đơn đã hoàn tất thì đơn kẹt không bao giờ xuất hiện trong SLI.
4. Bổ sung tín hiệu sớm: **lag tính bằng giây** của consumer (tuổi của message cũ nhất chưa xử lý) là cảnh báo ticket khi vượt 60 giây, trước khi SLO bị ảnh hưởng.

Bài học: SLI cho hệ thống bất đồng bộ phải đo từ góc người dùng ("đơn của tôi đã được xác nhận chưa"), không phải từ góc thành phần ("consumer có đang chạy không"). Consumer có thể đang chạy đều đặn mà vẫn bỏ sót một loại message.

### 4.9 Dùng SLO trong quyết định kiến trúc

SLO không chỉ để cảnh báo; nó cho biết nên đầu tư vào đâu:

- **Ngân sách phụ thuộc**: checkout có SLO 99,95% và gọi tuần tự 4 service nội bộ cùng nhà cung cấp thanh toán. Nếu mỗi phụ thuộc chỉ đạt 99,95%, tổng độ khả dụng xấp xỉ tích các tỉ lệ, khoảng 99,75%, thấp hơn mục tiêu. Kết luận: hoặc các phụ thuộc phải tốt hơn checkout, hoặc checkout phải chịu được khi một phụ thuộc lỗi (gọi bất đồng bộ, cache, dự phòng nhà cung cấp thứ hai).
- **Chi phí mỗi số 9**: đội hạ tầng ước tính chạy hai vùng cho checkout tốn thêm 70% chi phí để đi từ 99,95% lên 99,99%. Với dữ liệu ngân sách 12 tháng (chưa từng hết vì sự cố cấp vùng), quyết định là chưa đầu tư.
- **Ưu tiên công việc**: postmortem nào tiêu nhiều ngân sách nhất trong quý cho biết loại sự cố nào cần sửa trước; ở ShopNow quý gần nhất, 60% ngân sách bị tiêu bởi deploy, nên đầu tư vào canary trước khi đầu tư vào dự phòng hạ tầng.

## 5. Bẫy thường gặp và sự cố

### 5.1 Cảnh báo ồn làm bỏ lỡ sự cố thật

- **Triệu chứng:** sự cố lớn kéo dài hàng giờ trước khi được xử lý dù cảnh báo đã kêu.
- **Nguyên nhân gốc:** quá nhiều cảnh báo không cần hành động; người trực tắt thông báo hoặc phớt lờ.
- **Khắc phục ngay:** tạm tắt các cảnh báo nguyên nhân ồn nhất.
- **Phòng ngừa:** cảnh báo theo burn rate; quy tắc "mỗi page phải hành động được"; xem lại cảnh báo hằng tháng.

### 5.2 SLI đo ở ứng dụng bỏ sót lỗi thật

- **Triệu chứng:** SLO báo 99,99% trong khi người dùng phàn nàn lỗi 502.
- **Nguyên nhân gốc:** SLI tính từ metric của ứng dụng; request lỗi ở load balancer (Pod dừng, timeout) không bao giờ tới ứng dụng.
- **Khắc phục ngay:** đối chiếu với metric của load balancer.
- **Phòng ngừa:** SLI đo ở gateway hoặc load balancer; bổ sung kiểm tra tổng hợp.

### 5.3 SLO không ai dùng để ra quyết định

- **Triệu chứng:** dashboard SLO đẹp, nhưng hết ngân sách thì vẫn deploy tính năng như thường.
- **Nguyên nhân gốc:** không có chính sách error budget được sản phẩm đồng ý.
- **Khắc phục ngay:** họp ngắn với sản phẩm về hành trình đang hết ngân sách.
- **Phòng ngừa:** chính sách viết và ký; xem lại hằng quý; error budget là chỉ số trong họp kế hoạch.

### 5.4 Sự cố hỗn loạn không có chỉ huy

- **Triệu chứng:** nhiều người cùng thử sửa, hai thay đổi xung đột làm sự cố tệ hơn; khách hàng không được báo.
- **Nguyên nhân gốc:** không có vai trò, không có kênh duy nhất.
- **Khắc phục ngay:** ai đó tuyên bố mình là IC và giao vai trò.
- **Phòng ngừa:** quy trình sự cố được tập dượt (game day); bot tạo kênh và mẫu tin nhắn.

:::pitfall Postmortem kết luận "lỗi do con người"
"Kỹ sư chạy nhầm lệnh, cần cẩn thận hơn" không ngăn được lần sau, và dạy mọi người giấu sai sót. Hỏi tiếp: vì sao lệnh đó chạy được trên production, vì sao không có xác nhận, vì sao không phát hiện sớm hơn. Hành động phải thay đổi hệ thống, không phải thay đổi con người.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Kiểu cảnh báo | Ưu điểm | Nhược điểm | Dùng khi |
|---|---|---|---|
| Ngưỡng tài nguyên (CPU, bộ nhớ) | Dễ đặt | Không gắn với người dùng, ồn | Dashboard, dự báo cạn tài nguyên |
| Ngưỡng tỉ lệ lỗi cố định | Đơn giản | Báo động giả với đợt ngắn, bỏ sót lỗi âm ỉ | Hệ thống nhỏ, chưa có SLO |
| Burn rate một cửa sổ | Gắn với ngân sách | Chậm tắt hoặc nhiễu | Bước đầu |
| Burn rate nhiều cửa sổ | Chính xác, nhanh, tự tắt | Cần recording rule, khó hiểu lúc đầu | Mặc định cho SLO |

| Mục tiêu SLO | Ưu điểm | Nhược điểm |
|---|---|---|
| Cao (99,99%) | Người dùng hài lòng | Đắt, chậm ra tính năng, cần kiến trúc nhiều vùng |
| Vừa (99,9%) | Cân bằng | Vẫn cần on-call nghiêm túc |
| Thấp (99%) | Rẻ, nhanh | Có thể không đủ cho luồng tiền |

## 7. Vận hành production

- **Xem lại SLO mỗi quý**: mục tiêu còn hợp không, SLI có bỏ sót gì không (đối chiếu với phàn nàn của người dùng và ticket hỗ trợ).
- **Báo cáo độ tin cậy hằng tuần**: ngân sách còn lại của mỗi hành trình, sự cố, hành động postmortem quá hạn.
- **Chỉ số on-call**: số page mỗi ca, số page ngoài giờ, thời gian tới khi xác nhận; vượt ngưỡng là việc ưu tiên của đội.
- **Tập dượt**: game day mỗi quý (giả lập sự cố, thực hành vai trò IC); người mới trực cùng người có kinh nghiệm (shadow) trước khi trực chính.
- **Theo dõi hành động postmortem**: dashboard số hành động mở theo mức ưu tiên và tuổi; hành động P1 quá hạn được nêu trong họp kỹ thuật.
- **Học chung**: buổi đọc postmortem hằng tháng giữa các đội; sự cố của đội này thường là cảnh báo sớm cho đội khác.
- **Phụ thuộc**: SLO của dịch vụ nội bộ được công bố để đội phụ thuộc thiết kế dự phòng; nhà cung cấp bên ngoài được theo dõi bằng SLI phía mình.

## 8. Góc phỏng vấn

:::interview "SLI, SLO và error budget là gì? Dùng error budget để ra quyết định thế nào?"
SLI là tỉ lệ sự kiện tốt trên sự kiện hợp lệ, đo trải nghiệm người dùng ở gần họ nhất (gateway): availability, latency dưới ngưỡng, freshness. SLO là mục tiêu cho SLI trong cửa sổ (99,9% trong 28 ngày), đặt từ lịch sử và nhu cầu, chặt hơn SLA. Error budget là 1 − SLO, ví dụ 0,1% tương đương 43 phút mỗi 30 ngày: phần được phép tiêu cho rủi ro deploy và thử nghiệm. Kèm chính sách do sản phẩm và kỹ thuật cùng ký: còn ngân sách thì deploy nhanh, sắp hết thì thận trọng hơn, hết thì dừng tính năng mới, dồn sức cho độ tin cậy; ngân sách luôn dư là dấu hiệu SLO lỏng hoặc quá thận trọng.
:::

:::interview "Cảnh báo theo burn rate là gì? Vì sao tốt hơn cảnh báo theo ngưỡng?"
Burn rate là tỉ lệ lỗi hiện tại chia cho tỉ lệ lỗi được phép; burn rate 1 hết ngân sách đúng cuối cửa sổ, 14,4 trong 1 giờ tiêu 2% ngân sách 30 ngày. Ngưỡng cố định kêu với đợt lỗi ngắn vô hại và bỏ sót lỗi nhỏ kéo dài. Mẫu nhiều cửa sổ: page khi burn rate 14,4 ở cả 1 giờ và 5 phút, hoặc 6 ở cả 6 giờ và 30 phút; ticket khi 1 ở 3 ngày và 6 giờ. Cửa sổ dài đảm bảo đáng kể, cửa sổ ngắn đảm bảo vẫn đang diễn ra để cảnh báo tự tắt khi đã sửa. Luồng ít traffic cần số request tối thiểu hoặc kiểm tra tổng hợp.
:::

:::interview "Quy trình xử lý sự cố và postmortem không đổ lỗi gồm những gì?"
Tuyên bố sự cố sớm với mức độ theo ảnh hưởng người dùng, mở một kênh duy nhất. Tách vai trò: Incident Commander điều phối và quyết định, người điều tra sửa, người liên lạc cập nhật nội bộ và trang trạng thái theo nhịp, người ghi chép dòng thời gian. Giảm thiểu trước (rollback, tắt flag, chuyển traffic), tìm nguyên nhân sau; một thay đổi production tại một thời điểm. Sau khôi phục: postmortem trong vài ngày gồm ảnh hưởng, dòng thời gian, nguyên nhân và yếu tố góp phần, điều tốt, điều may mắn, hành động có chủ và hạn; không đổ lỗi, hành động thay đổi hệ thống thay vì "cẩn thận hơn", theo dõi tới khi xong.
:::

## Key takeaways

- SLI đo trải nghiệm người dùng ở gần họ nhất; SLO đặt từ lịch sử và nhu cầu, không phải 100%.
- Error budget là tiền tiêu được; chính sách cùng ký biến nó thành tiêu chí chung cho sản phẩm và kỹ thuật.
- Cảnh báo theo burn rate nhiều cửa sổ: cửa sổ dài cho mức độ, cửa sổ ngắn để tự tắt; mỗi page phải hành động được.
- Sự cố: tuyên bố sớm, vai trò tách biệt, giảm thiểu trước, một kênh, cập nhật đều.
- Postmortem không đổ lỗi; hành động thay đổi hệ thống và được theo dõi tới khi xong.
