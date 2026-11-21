---
id: art-system-design-observability
slug: system-design-observability
title: "Observability: log, metric, trace với OpenTelemetry và SLO, error budget"
summary: "Hiểu hệ thống đang làm gì từ bên ngoài: log có cấu trúc, metric và cardinality, trace phân tán và trace context, OpenTelemetry và collector, RED và USE, SLI, SLO, error budget và cảnh báo theo burn rate."
topic: system-design
subtopic: "Nâng cao"
level: advanced
readTimeMin: 32
tags: [observability, logging, metrics, tracing, opentelemetry, slo, error-budget, burn-rate]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-27, q-system-design-28]
relatedArticles: [system-design-communication, system-design-resilience, system-design-interview-approach, spring-boot-logging]
---

Khi hệ thống là một ứng dụng, đọc log của nó là đủ để biết chuyện gì xảy ra. Khi một request đặt hàng đi qua gateway, năm service, Kafka và ba database, câu hỏi "vì sao đơn này mất 4 giây" không còn trả lời được bằng cách mở từng file log. Observability là khả năng trả lời những câu hỏi như vậy từ dữ liệu hệ thống tự phát ra, kể cả những câu hỏi bạn chưa nghĩ tới khi viết code. Bài này đi qua ba loại tín hiệu, cách chúng nối với nhau, và cách biến chúng thành mục tiêu và cảnh báo có ý nghĩa.

## 1. Tổng quan: observability là gì và tại sao cần

Mục này trả lời: observability khác giám sát thế nào, ba loại tín hiệu bổ sung cho nhau ra sao, và đo cái gì để biết hệ thống "ổn".

### 1.1 Vấn đề cần giải quyết

**ShopNow** có dashboard CPU, RAM của từng máy và log của từng service. Ba sự cố cho thấy chừng đó chưa đủ:

- Khách phàn nàn đặt hàng chậm. Mọi dashboard xanh: CPU 30%, không có lỗi. Mất hai giờ mới phát hiện payment service gọi cổng thanh toán qua một proxy bị cấu hình timeout 3 giây và tự thử lại.
- Một lỗi xuất hiện trong log của shipping service, nhưng không ai biết nó thuộc về đơn nào, khách nào, request nào ở order service.
- Đội nhận 40 cảnh báo mỗi đêm (CPU cao thoáng qua, một pod khởi động lại); sau một tháng mọi người tắt thông báo. Đêm có sự cố thật, không ai biết.

### 1.2 Observability là gì

**Observability** (khả năng quan sát) là mức độ bạn hiểu được **trạng thái bên trong** của hệ thống chỉ từ các **tín hiệu nó phát ra**. **Giám sát** (*monitoring*) trả lời những câu hỏi đã biết trước ("CPU có vượt 80% không"); observability cho phép trả lời câu hỏi mới ("vì sao chỉ khách dùng ví điện tử ở TP.HCM bị chậm từ 20 giờ").

Ba loại tín hiệu chính:

- **Log**: bản ghi sự kiện rời rạc, có thời điểm và chi tiết ("đơn 5001 bị từ chối vì hết hàng").
- **Metric**: số đo tổng hợp theo thời gian, rẻ để lưu lâu ("số request mỗi giây", "p99 độ trễ").
- **Trace**: đường đi của **một** request qua nhiều service, gồm các **span**, mỗi span là một đoạn công việc có thời gian bắt đầu và kết thúc.

Hình dung điều tra một chuyến hàng giao trễ. Metric là bảng thống kê "95% đơn giao đúng hẹn tuần này": cho biết có vấn đề hay không, nhưng không nói vì sao. Log là sổ nhật ký của từng kho: chi tiết nhưng rời rạc, mỗi kho một cuốn. Trace là mã vận đơn: dò theo đó thấy kiện hàng nằm ở kho trung chuyển 3 ngày. Cần cả ba, và cần một mã chung (mã vận đơn, tức **trace id**) để nối chúng lại.

### 1.3 Dùng để làm gì

- **Phát hiện** sự cố trước khi khách báo (metric và cảnh báo).
- **Khoanh vùng**: sự cố ở service nào, bước nào, nhóm khách nào (trace, metric có nhãn).
- **Tìm nguyên nhân**: chi tiết lỗi, tham số, trạng thái (log gắn với trace).
- **Đặt và giữ mục tiêu chất lượng** với kinh doanh (SLO, error budget).
- **Hiểu hiệu năng**: phần nào của request tốn thời gian nhất.

### 1.4 Vì sao cần cả ba tín hiệu

| Tín hiệu | Trả lời tốt | Trả lời kém | Chi phí |
|---|---|---|---|
| Metric | Có vấn đề không, từ khi nào, mức độ | Request cụ thể nào, vì sao | Rẻ; nhưng nổ chi phí nếu nhãn quá chi tiết |
| Log | Chi tiết của từng sự kiện | Xu hướng, tổng hợp nhanh | Đắt khi lưu nhiều, tìm kiếm chậm |
| Trace | Request đi đâu, chậm ở đâu, qua nhiều service | Thống kê toàn hệ thống (khi lấy mẫu) | Trung bình; thường lấy mẫu |

**Khi nào chưa cần đầy đủ:** một ứng dụng duy nhất với vài nghìn người dùng: log có cấu trúc kèm vài metric cơ bản (tỉ lệ lỗi, độ trễ, tài nguyên) là đủ. Trace phân tán đáng đầu tư khi request bắt đầu đi qua nhiều service.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Giao tiếp giữa các service](system-design-communication) (chuỗi gọi, độ trễ cộng dồn), [Spring Boot production](spring-boot-production) (Actuator, metric độ trễ, histogram).

- **Mục 2**: thuật ngữ.
- **Mục 3**: log có cấu trúc và tương quan; metric, kiểu metric và cardinality; trace, span và trace context; OpenTelemetry và collector; RED, USE; SLI, SLO, error budget và burn rate.
- **Mục 4**: log JSON có trace id trong Spring Boot, bật tracing gửi qua OTLP, collector lấy mẫu theo đuôi, định nghĩa SLO và cảnh báo burn rate, quy trình điều tra một sự cố.
- **Mục 5–7**: các bẫy; so sánh; vận hành.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn nối được log, metric và trace bằng trace id, đặt được SLO và cảnh báo không làm phiền vô ích, và đi từ một cảnh báo tới nguyên nhân theo một quy trình rõ ràng.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Structured log** | Log dạng trường có tên (JSON), không phải câu văn tự do | `{"level":"WARN","orderId":"5001","event":"out_of_stock"}` |
| **Counter / gauge / histogram** | Metric chỉ tăng / giá trị lên xuống / phân bố giá trị theo các khoảng | Số request; số connection đang dùng; độ trễ |
| **Cardinality** | Số tổ hợp giá trị nhãn khác nhau của một metric | Nhãn `customerId` cho hàng triệu chuỗi |
| **Trace / span** | Đường đi của một request / một đoạn công việc trong đó | Span "gọi payment" 320 ms |
| **Trace context** | Thông tin (trace id, span id) truyền giữa các service | Header `traceparent` |
| **Sampling** | Chỉ giữ một phần trace | Giữ 10%, giữ mọi trace lỗi |
| **OpenTelemetry (OTel)** | Chuẩn và bộ thư viện mở cho log, metric, trace | SDK Java, OTel Collector |
| **OTLP** | Giao thức gửi dữ liệu của OpenTelemetry | Cổng 4317 (gRPC), 4318 (HTTP) |
| **SLI** | Chỉ số đo chất lượng dịch vụ từ góc nhìn người dùng | Tỉ lệ request đặt hàng thành công dưới 1 giây |
| **SLO** | Mục tiêu cho SLI trong một khoảng thời gian | 99,5% trong 30 ngày |
| **Error budget** | Phần "được phép hỏng" còn lại theo SLO | 0,5% của 30 ngày |
| **Burn rate** | Tốc độ tiêu error budget so với tốc độ đều | Burn rate 10: hết ngân sách trong 3 ngày |

**Mô hình tư duy:** metric cho biết **có chuyện**, trace cho biết **ở đâu**, log cho biết **vì sao**. Trace id là sợi chỉ nối ba thứ đó; thiếu nó, mỗi tín hiệu là một hòn đảo.

## 3. Cơ chế hoạt động

Mục này đi qua từng loại tín hiệu, cách chúng được thu thập và nối với nhau, rồi tới cách đo chất lượng dịch vụ bằng SLO.

### 3.1 Log có cấu trúc và tương quan

Log dạng câu văn (`"Order 5001 failed for customer 42 because out of stock"`) đọc dễ với người nhưng khó với máy: tìm "mọi đơn hết hàng của khách 42 trong một giờ" phải dùng biểu thức chính quy dễ sai. Log có cấu trúc ghi mỗi thông tin thành một trường:

```text
{"@timestamp":"2026-11-13T20:01:07.412+07:00","level":"WARN","service":"order-service",
 "traceId":"4bf92f3577b34da6a3ce929d0e0e4736","spanId":"00f067aa0ba902b7",
 "message":"Order rejected","event":"order_rejected","reason":"out_of_stock","orderId":"5001","customerId":42}
```

Ba nguyên tắc:

1. **Trường ổn định, giá trị là dữ liệu**: `event` là tên sự kiện cố định (`order_rejected`), chi tiết đưa vào trường riêng; câu `message` không chứa giá trị thay đổi, để gom nhóm được.
2. **Trace id và span id trong mọi dòng log**: thư viện tracing đặt chúng vào MDC (ngữ cảnh log của thread hiện tại), bộ định dạng log in ra. Từ một trace chậm, lọc log theo `traceId` là thấy mọi dòng log của request đó ở **mọi** service.
3. **Mức log có ý nghĩa**: `ERROR` là việc cần người xem; `WARN` là bất thường đã được xử lý; `INFO` là sự kiện nghiệp vụ quan trọng; `DEBUG` tắt ở production. Một luồng thành công bình thường không nên sinh hàng chục dòng `INFO`.

Log đi từ ứng dụng tới kho lưu theo đường: ứng dụng ghi ra stdout (trong container) → agent trên node (Fluent Bit, OTel Collector) thu và gắn thêm thông tin (pod, namespace) → kho log (Elasticsearch, Loki) đánh chỉ mục và lưu theo thời hạn.

Hệ quả thực tế: log là tín hiệu **đắt nhất** theo dung lượng. Ghi log mọi request thành công của một API 10.000 RPS là hàng trăm triệu dòng mỗi ngày; thường chỉ ghi lỗi, bất thường và sự kiện nghiệp vụ, còn thống kê thì để metric làm.

### 3.2 Metric, kiểu metric và cardinality

Metric là chuỗi số đo theo thời gian, mỗi chuỗi được xác định bởi **tên và tập nhãn**. Có ba kiểu cơ bản (theo mô hình của Prometheus và Micrometer):

1. **Counter**: chỉ tăng (số request, số lỗi). Hệ thống giám sát tính **tốc độ** bằng `rate()` trên khoảng thời gian. Counter khởi động lại về 0 khi ứng dụng khởi động lại; `rate()` xử lý được việc này.
2. **Gauge**: giá trị hiện tại, lên xuống được (số connection đang dùng, độ dài hàng đợi, bộ nhớ heap).
3. **Histogram**: đếm số quan sát rơi vào từng **khoảng** (bucket) giá trị: bao nhiêu request dưới 100 ms, dưới 300 ms, dưới 1 s... Từ các bucket gộp nhiều instance, tính được percentile (p99) gần đúng. Đây là cách duy nhất để có percentile đúng trên nhiều instance (bài [Spring Boot production](spring-boot-production), mục metric độ trễ).

**Cardinality** là số chuỗi khác nhau của một metric, bằng tích số giá trị của các nhãn. `http_server_requests` với nhãn `method` (5 giá trị), `uri` (50 mẫu đường dẫn), `status` (10 mã), nhân 30 bucket histogram, nhân 20 instance là `5 × 50 × 10 × 30 × 20 = 1,5 triệu` chuỗi. Thêm một nhãn `customerId` với 2 triệu khách là nhân tiếp 2 triệu: hệ thống giám sát hết bộ nhớ. Quy tắc:

- Nhãn chỉ chứa giá trị thuộc **tập nhỏ, có giới hạn, biết trước** (phương thức, mẫu đường dẫn, mã trạng thái, tên service, vùng).
- **Không bao giờ** dùng id người dùng, mã đơn, đường dẫn thật (`/orders/5001`) hay thông báo lỗi làm nhãn. Thông tin chi tiết từng request thuộc về log và trace.

Hệ quả thực tế: metric rẻ và lưu lâu được (hàng tháng, hàng năm) **chính vì** nó tổng hợp; mọi nỗ lực đưa chi tiết từng request vào metric đều phá vỡ điều đó.

### 3.3 Trace, span và truyền trace context

Một **trace** là cây các **span**. Span gốc là request vào gateway; span con là lời gọi tới order service; trong đó có span con gọi database, gọi payment... Mỗi span ghi: tên, thời điểm bắt đầu và kết thúc, span cha, thuộc tính (`http.method`, `db.statement` đã che dữ liệu nhạy cảm), trạng thái (lỗi hay không), sự kiện (exception).

Để các service khác nhau ghép span vào cùng một trace, **trace context** phải đi theo request qua mạng. Chuẩn W3C Trace Context dùng header `traceparent`:

```text
traceparent: 00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01
             |  |                                |                |
         phiên bản   trace id (16 byte, hex)      span id cha (8 byte)  cờ: 01 = được lấy mẫu
```

Sơ đồ dưới đây cho thấy trace context đi qua ba service và một broker:

```flow
title: Trace context đi theo request đặt hàng qua HTTP và Kafka
actors: Gateway, OrderService, PaymentService, Kafka và ShippingService
Gateway -> Gateway: tạo trace id 4bf9..., span gốc | Request không mang traceparent: gateway bắt đầu trace mới và quyết định lấy mẫu.
Gateway -> OrderService: POST /orders + traceparent: 00-4bf9...-a1-01 | Span id của gateway thành span cha của span tiếp theo.
OrderService -> OrderService: span "POST /orders", span con "INSERT orders" | Thư viện tự tạo span cho HTTP và JDBC.
OrderService -> PaymentService: POST /charges + traceparent: 00-4bf9...-b7-01 | Client HTTP tự gắn header với span id hiện tại.
PaymentService --> OrderService: 200 sau 2.900 ms | Span của payment ghi rõ 2,9 giây: nút thắt nằm ở đây.
OrderService -> Kafka và ShippingService: OrderPlaced + header traceparent | Context đi trong header của message Kafka.
Kafka và ShippingService -> Kafka và ShippingService: span "process OrderPlaced" cùng trace id | Xử lý bất đồng bộ vẫn nối vào cùng trace.
note: Mỗi service gửi span của mình tới collector; backend (Tempo, Jaeger) ghép cây theo trace id
```

Các bước bên trong một service:

1. **Trích xuất** (*extract*): bộ lọc HTTP đọc `traceparent` của request vào; có thì tiếp tục trace đó, không có thì tạo trace mới.
2. **Tạo span** cho công việc của service, đặt nó làm span **hiện tại** trong ngữ cảnh của thread (và vào MDC để log có trace id, mục 3.1).
3. **Tiêm** (*inject*): mỗi lời gọi ra ngoài (HTTP, gRPC, Kafka) gắn `traceparent` mới với span id của span hiện tại.
4. **Kết thúc span** khi công việc xong, ghi thời gian, trạng thái; gửi span theo lô tới collector (không chặn request).

Chỗ dễ đứt context: công việc chuyển sang thread khác (`@Async`, `CompletableFuture`, thread pool tự tạo) mà không mang ngữ cảnh theo (bài [Mô hình đồng thời trong Spring](spring-concurrency-models), mục mất ngữ cảnh); client HTTP tự tạo bằng `new` thay vì builder có gắn instrumentation; message gửi qua thư viện không hỗ trợ header.

**Lấy mẫu** quyết định trace nào được giữ:

- **Head sampling**: quyết định **ở đầu** (gateway), theo xác suất (giữ 10%); quyết định đi theo cờ trong `traceparent` để mọi service cùng giữ hoặc cùng bỏ một trace. Rẻ, nhưng 90% trace bị bỏ **trước khi biết** chúng có lỗi hay chậm không.
- **Tail sampling**: mọi service gửi mọi span tới collector; collector **chờ trace hoàn tất** rồi mới quyết định giữ hay bỏ (giữ mọi trace lỗi, mọi trace chậm hơn 1 giây, cộng 5% trace bình thường). Giữ đúng những trace cần nhất, đổi lại collector phải giữ span trong bộ nhớ một lúc và mọi span của một trace phải tới **cùng một** collector.

### 3.4 OpenTelemetry và collector

**OpenTelemetry** là chuẩn mở (dự án của CNCF) cho việc tạo và truyền log, metric, trace, thay thế các thư viện riêng của từng nhà cung cấp. Kiến trúc:

```text
 Ứng dụng: API (code gọi) + SDK (xử lý, lấy mẫu, gửi theo lô) + instrumentation tự động (HTTP, JDBC, Kafka)
      |  OTLP (gRPC 4317 / HTTP 4318)
      v
 OTel Collector:  receivers -> processors (batch, lọc, che dữ liệu, tail sampling) -> exporters
      |                       |                         |
   Tempo/Jaeger (trace)   Prometheus/Mimir (metric)   Loki/Elasticsearch (log)
```

Vì sao đặt **collector** ở giữa thay vì ứng dụng gửi thẳng tới backend:

1. **Đổi backend không phải sửa ứng dụng**: ứng dụng chỉ biết OTLP và địa chỉ collector.
2. **Xử lý tập trung**: che dữ liệu nhạy cảm, bỏ thuộc tính thừa, gắn nhãn môi trường, tail sampling.
3. **Đệm khi backend chậm**: collector giữ dữ liệu trong hàng đợi và thử lại, ứng dụng không bị ảnh hưởng.

Với ứng dụng Spring Boot 3, có hai đường: dùng **Micrometer Observation** (Spring tự tạo metric và span cho HTTP, JDBC, Kafka, rồi cầu nối sang OpenTelemetry để xuất qua OTLP, mục 4.2), hoặc dùng **OpenTelemetry Java agent** gắn vào JVM (`-javaagent`) tự instrument mà không đổi code. Cả hai đều xuất cùng định dạng OTLP.

### 3.5 Đo cái gì: RED, USE và bốn tín hiệu vàng

Có quá nhiều thứ đo được; ba bộ khung giúp chọn đúng:

- **RED** cho **service** (thứ nhận request): **R**ate (số request mỗi giây), **E**rrors (tỉ lệ lỗi), **D**uration (phân bố độ trễ). Mọi service có ba biểu đồ này là đủ để biết nó có khoẻ không.
- **USE** cho **tài nguyên** (CPU, bộ nhớ, đĩa, connection pool, thread pool): **U**tilization (đang dùng bao nhiêu phần trăm), **S**aturation (bao nhiêu việc đang **chờ**: hàng đợi thread, số luồng chờ connection), **E**rrors.
- **Bốn tín hiệu vàng** (từ sách SRE của Google): latency, traffic, errors, saturation; gần giống RED cộng saturation.

Saturation thường là tín hiệu sớm nhất và hay bị bỏ qua: connection pool dùng 100% với 50 luồng đang chờ (`hikaricp_connections_pending`) báo trước sự cố khi độ trễ chưa kịp tăng. CPU 30% ở sự cố đầu tiên trong mục 1.1 là utilization thấp; thứ cần nhìn là độ trễ của lời gọi ra ngoài (RED của client) và số request đang chờ.

### 3.6 SLI, SLO, error budget và cảnh báo theo burn rate

**SLI** đo trải nghiệm người dùng, thường là một tỉ lệ: `số sự kiện tốt / tổng số sự kiện`. Với API đặt hàng: request thành công (không phải 5xx) **và** xong dưới 1 giây, chia cho tổng request.

**SLO** đặt mục tiêu cho SLI trong một cửa sổ: 99,5% trong 30 ngày. **Error budget** là phần còn lại: 0,5% request trong 30 ngày được phép "xấu". Với 10 triệu request mỗi tháng, ngân sách là 50.000 request xấu. Ngân sách biến tranh luận "ổn định hay tính năng" thành con số: còn ngân sách thì deploy tự tin; ngân sách sắp cạn thì ưu tiên sửa ổn định.

**Cảnh báo theo burn rate** thay cho cảnh báo theo ngưỡng tức thời (CPU > 80%). **Burn rate** là tỉ lệ lỗi hiện tại chia cho tỉ lệ lỗi "đều" mà SLO cho phép: SLO 99,5% cho phép 0,5% lỗi; đang lỗi 5% là burn rate 10, tiêu hết ngân sách 30 ngày trong 3 ngày.

```flow
title: Cảnh báo theo burn rate: chỉ đánh thức người khi ngân sách cháy nhanh
actors: Prometheus, Alertmanager, Kỹ sư trực
Prometheus -> Prometheus: tính tỉ lệ request xấu trong 5 phút và 1 giờ | Hai cửa sổ: dài để chắc chắn, ngắn để biết sự cố còn đang diễn ra.
Prometheus -> Prometheus: 1 giờ: 7,4% xấu, 5 phút: 9% xấu | Burn rate khoảng 14,8 và 18 so với 0,5% cho phép.
Prometheus -> Alertmanager: cả hai cửa sổ vượt 14,4 lần: cảnh báo khẩn | 1 giờ ở tốc độ này tiêu khoảng 2% ngân sách 30 ngày.
Alertmanager -> Kỹ sư trực: gọi điện, kèm dashboard và runbook
note Prometheus: tỉ lệ xấu 1% kéo dài 6 giờ: burn rate 2, chỉ tạo phiếu xử lý trong giờ làm việc | Đáng làm, nhưng không đáng đánh thức ai lúc 3 giờ sáng.
Prometheus -> Prometheus: sự cố được xử lý, cửa sổ 5 phút về bình thường | Cảnh báo tự tắt nhanh nhờ cửa sổ ngắn, không kéo dài cả giờ sau khi đã hết.
```

Con số 14,4 không phải ngẫu nhiên: burn rate 14,4 duy trì trong 1 giờ tiêu đúng `14,4 / (30 × 24) = 2%` ngân sách 30 ngày. Bộ cảnh báo đa cửa sổ khuyến nghị trong sách SRE Workbook của Google gồm: 2% ngân sách trong 1 giờ (burn rate 14,4) và 5% trong 6 giờ (burn rate 6) thì gọi người trực; 10% trong 3 ngày (burn rate 1) thì tạo phiếu.

Hệ quả thực tế: cảnh báo theo SLO **đánh thức người chỉ khi khách thật sự bị ảnh hưởng** đủ nhiều, giải quyết đúng sự cố thứ ba ở mục 1.1. CPU cao mà khách không bị ảnh hưởng là một dòng trên dashboard, không phải một cuộc gọi lúc nửa đêm.

## 4. Sử dụng trong thực tế

Phần này dựng observability cho ShopNow: log JSON có trace id, tracing gửi qua OTLP, collector lấy mẫu theo đuôi, SLO với cảnh báo burn rate, và quy trình điều tra từ cảnh báo tới nguyên nhân.

### 4.1 Log JSON có trace id trong Spring Boot

Từ Spring Boot 3.4, log có cấu trúc được hỗ trợ sẵn, không cần cấu hình Logback riêng:

```yaml
logging:
  structured:
    format:
      console: ecs                 # Elastic Common Schema; hoặc "logstash", "gelf"
    ecs:
      service:
        name: order-service
        environment: production
  level:
    root: INFO
    vn.shopnow: INFO
```

Khi có Micrometer Tracing (mục 4.2), trace id và span id được đưa vào MDC và xuất hiện trong mỗi dòng log JSON. Thêm trường nghiệp vụ bằng API có cấu trúc của SLF4J 2:

```java
log.atWarn()
   .setMessage("Order rejected")
   .addKeyValue("event", "order_rejected")
   .addKeyValue("reason", "out_of_stock")
   .addKeyValue("orderId", order.code())
   .log();
```

Các điểm quyết định:

1. **Không ghi dữ liệu cá nhân** (email, số điện thoại, địa chỉ, số thẻ) vào log; dùng id. Log được giữ lâu, nhiều người đọc, và thường bị sao ra nhiều hệ thống.
2. **`event` là tên cố định**: dashboard đếm `event:order_rejected` theo `reason` mà không phải phân tích câu văn.
3. **Ghi ra stdout**, để agent của nền tảng thu thập; không ghi file trong container.

### 4.2 Bật tracing và gửi qua OTLP

```xml
<dependency>
    <groupId>io.micrometer</groupId>
    <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>
<dependency>
    <groupId>io.opentelemetry</groupId>
    <artifactId>opentelemetry-exporter-otlp</artifactId>
</dependency>
```

```yaml
management:
  tracing:
    sampling:
      probability: 1.0             # gửi mọi trace tới collector; collector quyết định giữ (mục 4.3)
  otlp:
    tracing:
      endpoint: http://otel-collector:4318/v1/traces
```

Spring Boot tự tạo span cho request HTTP vào, lời gọi bằng `RestClient`/`WebClient` dựng từ builder của Boot, truy vấn JDBC (với thư viện instrumentation tương ứng), và message Kafka (bật `spring.kafka.template.observation-enabled=true` và `spring.kafka.listener.observation-enabled=true`). Thêm span cho đoạn code nghiệp vụ quan trọng bằng Observation API:

```java
@Service
public class PricingService {
    private final ObservationRegistry registry;

    public Quote quote(Cart cart) {
        return Observation.createNotStarted("pricing.quote", registry)
                .lowCardinalityKeyValue("channel", cart.channel())        // thành nhãn metric: tập nhỏ
                .highCardinalityKeyValue("cartId", cart.id())             // chỉ vào span, không vào metric
                .observe(() -> computeQuote(cart));
    }
}
```

Một Observation sinh cùng lúc một **timer** (metric `pricing.quote` với nhãn `channel`) và một **span** (có thêm thuộc tính `cartId`). Hai loại key-value tách đúng nguyên tắc cardinality ở mục 3.2: giá trị nhiều vô hạn chỉ vào trace.

### 4.3 Collector lấy mẫu theo đuôi

Ứng dụng gửi 100% span; collector giữ mọi trace lỗi, mọi trace chậm, và 5% số còn lại:

```yaml
receivers:
  otlp:
    protocols:
      grpc: { endpoint: 0.0.0.0:4317 }
      http: { endpoint: 0.0.0.0:4318 }

processors:
  memory_limiter: { check_interval: 1s, limit_percentage: 80, spike_limit_percentage: 20 }
  tail_sampling:
    decision_wait: 10s                     # chờ trace hoàn tất tối đa 10 giây
    num_traces: 100000                     # số trace giữ trong bộ nhớ chờ quyết định
    policies:
      - name: keep-errors
        type: status_code
        status_code: { status_codes: [ERROR] }
      - name: keep-slow
        type: latency
        latency: { threshold_ms: 1000 }
      - name: sample-rest
        type: probabilistic
        probabilistic: { sampling_percentage: 5 }
  batch: {}

exporters:
  otlp/tempo:
    endpoint: tempo:4317
    tls: { insecure: true }

service:
  pipelines:
    traces:
      receivers: [otlp]
      processors: [memory_limiter, tail_sampling, batch]
      exporters: [otlp/tempo]
```

Các điểm quyết định:

1. **Chính sách được nối bằng "hoặc"**: trace thoả bất kỳ chính sách nào thì được giữ; trace lỗi luôn được giữ dù rơi ngoài 5%.
2. **`decision_wait` 10 giây**: span tới muộn hơn (consumer Kafka xử lý sau 30 giây) không kịp vào quyết định; trace bất đồng bộ dài cần cửa sổ dài hơn hoặc chấp nhận bị tách.
3. **Mọi span của một trace phải tới cùng một collector**: với nhiều collector, đặt một tầng collector phía trước dùng exporter `loadbalancing` chia theo trace id.
4. **`memory_limiter` đầu tiên**: collector quá tải thì từ chối nhận thay vì hết bộ nhớ và chết.

### 4.4 SLO đặt hàng và cảnh báo burn rate

SLI của API đặt hàng: request không phải 5xx **và** dưới 1 giây. Bucket 1 giây phải tồn tại trong histogram (đặt `slo` cho `http.server.requests`, bài [Spring Boot production](spring-boot-production)):

```yaml
groups:
  - name: slo-order-api
    rules:
      - record: sli:order_bad_ratio:rate5m
        expr: |
          1 - (
            sum(rate(http_server_requests_seconds_bucket{uri="/api/orders",method="POST",status!~"5..",le="1.0"}[5m]))
            /
            sum(rate(http_server_requests_seconds_count{uri="/api/orders",method="POST"}[5m]))
          )
      - record: sli:order_bad_ratio:rate1h
        expr: |
          1 - (
            sum(rate(http_server_requests_seconds_bucket{uri="/api/orders",method="POST",status!~"5..",le="1.0"}[1h]))
            /
            sum(rate(http_server_requests_seconds_count{uri="/api/orders",method="POST"}[1h]))
          )
      - alert: OrderApiErrorBudgetFastBurn
        expr: |
          sli:order_bad_ratio:rate1h > (14.4 * 0.005)
          and
          sli:order_bad_ratio:rate5m > (14.4 * 0.005)
        labels: { severity: page }
        annotations:
          summary: "API đặt hàng tiêu error budget nhanh (burn rate > 14,4)"
          runbook: "https://wiki.shopnow.internal/runbooks/order-api-slo"
```

Các điểm quyết định:

1. **Recording rule** tính sẵn tỉ lệ ở các cửa sổ, để biểu thức cảnh báo đơn giản và dashboard dùng lại.
2. **`0.005`** là `1 − 0,995` (SLO 99,5%); đổi SLO thì đổi một hằng số.
3. **Hai cửa sổ nối bằng `and`** (mục 3.6): chắc chắn là sự cố (1 giờ) và vẫn đang diễn ra (5 phút).
4. Thêm hai cảnh báo nữa theo cùng mẫu: cửa sổ 6 giờ và 30 phút với burn rate 6 (gọi người), 3 ngày và 6 giờ với burn rate 1 (tạo phiếu).
5. **Mỗi cảnh báo có runbook**: người trực biết bước đầu tiên cần làm.

### 4.5 Điều tra một sự cố: từ cảnh báo tới nguyên nhân

Áp dụng cho sự cố đầu tiên ở mục 1.1, với các tín hiệu đã dựng:

1. **Cảnh báo** `OrderApiErrorBudgetFastBurn`: khoảng 8% request đặt hàng chậm hơn 1 giây.
2. **Dashboard RED** của order service: rate bình thường, errors thấp, duration p99 tăng từ 400 ms lên 3,2 giây từ 20:00. Đây là sự cố **chậm**, không phải lỗi.
3. **RED của các lời gọi ra ngoài** (metric `http.client.requests` theo `client.name`): lời gọi tới payment tăng p99 lên 3 giây, các lời gọi khác bình thường. Khoanh vùng: payment.
4. **Mở một trace chậm**: nếu dashboard hỗ trợ *exemplar* (metric histogram đính kèm trace id của một vài request mẫu), bấm vào điểm p99 để mở thẳng trace; nếu không, tìm trace của `POST /api/orders` dài hơn 2 giây trong khung giờ đó. Cây span cho thấy span "POST payment /charges" 3 giây, bên trong là hai span con gọi cổng thanh toán, span đầu kết thúc lỗi đúng 3 giây.
5. **Lọc log theo trace id** ở payment service: dòng `WARN` "gateway timeout after 3000ms, retrying" từ proxy đi ra internet.
6. **Nguyên nhân**: proxy có timeout 3 giây và thư viện thử lại; cổng thanh toán chậm hơn bình thường một chút là vượt 3 giây.

Sáu bước, mỗi bước dùng đúng một loại tín hiệu cho đúng câu hỏi. Ghi lại quy trình này thành runbook, kèm các truy vấn cụ thể, để người trực không phải nghĩ lại từ đầu lúc 3 giờ sáng.

### 4.6 Metric nghiệp vụ và dashboard theo tầng

Metric kỹ thuật (RED, USE) cho biết service có khoẻ không; **metric nghiệp vụ** cho biết công việc kinh doanh có diễn ra không. Một lỗi logic có thể khiến mọi đơn bị gắn sai phí ship mà không sinh một lỗi 5xx nào; chỉ số "số đơn đặt thành công mỗi phút" tụt mới lộ ra. Với Micrometer:

```java
@Component
public class OrderMetrics {
    private final Counter placed;
    private final MeterRegistry registry;

    public OrderMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.placed = Counter.builder("shopnow.orders.placed")
                .description("Số đơn đặt thành công")
                .register(registry);
    }

    public void orderPlaced(Order order) {
        placed.increment();
        DistributionSummary.builder("shopnow.orders.amount")
                .baseUnit("vnd")
                .tag("payment_method", order.paymentMethod().name())   // tập nhỏ: COD, CARD, EWALLET
                .register(registry)                                    // lấy lại meter đã đăng ký, không tạo mới
                .record(order.total().doubleValue());
    }

    public void orderRejected(String reason) {
        registry.counter("shopnow.orders.rejected", "reason", reason).increment();  // reason là enum, không phải câu lỗi
    }
}
```

Các điểm quyết định:

1. **Nhãn nghiệp vụ cũng phải có tập giá trị nhỏ**: phương thức thanh toán, lý do từ chối dạng mã (`out_of_stock`, `payment_declined`), không phải thông báo lỗi tự do.
2. **Cảnh báo bất thường theo so sánh**, không theo ngưỡng cố định: số đơn mỗi phút thấp hơn 50% so với cùng giờ tuần trước (`offset 1w` trong PromQL) là dấu hiệu có chuyện, trong khi một ngưỡng tuyệt đối sẽ báo sai vào lúc 3 giờ sáng khi lưu lượng vốn thấp.
3. **Đặt metric ở nơi sự kiện được xác nhận**: đếm `placed` sau khi transaction commit (dùng `@TransactionalEventListener(phase = AFTER_COMMIT)`), nếu không, đơn bị rollback vẫn được đếm.

Dashboard nên chia theo tầng, đi từ tổng quát tới chi tiết, để người trực không phải đọc 40 biểu đồ cùng lúc:

| Tầng | Nội dung | Ai xem |
|---|---|---|
| 1. Tổng quan | SLO và error budget còn lại của các luồng chính (đặt hàng, thanh toán, tìm kiếm); số đơn mỗi phút so với tuần trước | Mọi người, màn hình chung |
| 2. Service | RED của request vào, RED của từng lời gọi ra ngoài, lỗi theo loại | Đội sở hữu service, người trực |
| 3. Tài nguyên | USE của JVM (heap, GC, thread), connection pool, consumer lag | Khi đã khoanh vùng được service |

Mỗi biểu đồ tầng trên có liên kết sang dashboard tầng dưới đã lọc sẵn theo service và khung thời gian, đúng thứ tự điều tra ở mục 4.5.

### 4.7 Quan sát luồng bất đồng bộ: consumer lag và trace qua Kafka

Luồng đặt hàng của ShopNow kết thúc bằng sự kiện `OrderPlaced` mà shipping, loyalty, email xử lý sau (bài [Message queue và event-driven](system-design-message-queues)). RED của API không nhìn thấy phần này: API trả 201 trong 200 ms, nhưng email xác nhận tới sau 40 phút vì consumer bị tắc. Ba tín hiệu cần thêm cho luồng bất đồng bộ:

1. **Consumer lag**: số message đã ghi vào partition mà consumer group chưa xử lý (`kafka_consumergroup_lag` từ Kafka exporter, hoặc metric `kafka.consumer.fetch.manager.records.lag.max` của client). Lag tăng đều là consumer xử lý chậm hơn tốc độ ghi.
2. **Độ trễ đầu cuối của sự kiện**: thời điểm consumer xử lý xong trừ thời điểm sự kiện được tạo (đọc từ timestamp của record hoặc trường `occurredAt` trong payload), ghi thành histogram. Đây là SLI tự nhiên cho luồng bất đồng bộ: "99% email xác nhận gửi trong 2 phút sau khi đặt hàng".
3. **Message vào dead letter topic**: counter theo topic và loại lỗi; mỗi message vào DLT là một khách có thể không nhận được email hay điểm thưởng.

Với trace, có hai cách nối span của consumer vào request gốc:

- **Cha con**: span xử lý message là con của span gửi message (mặc định khi bật observation cho Kafka). Trace của request đặt hàng chứa cả phần xử lý sau đó, nhưng một trace có thể kéo dài hàng phút, vượt `decision_wait` của tail sampling (mục 4.3).
- **Liên kết** (*span link*): consumer bắt đầu trace mới và gắn một liên kết tới span gửi. Phù hợp khi consumer xử lý theo lô (một span cho 500 message, liên kết tới 500 span gửi) hoặc khi độ trễ giữa gửi và xử lý lớn.

ShopNow chọn cha con cho các consumer xử lý từng message ngay lập tức (shipping, loyalty) và liên kết cho job tổng hợp theo lô (báo cáo doanh thu theo giờ). Khi điều tra "vì sao khách 42 không nhận email", lọc log của email service theo mã đơn là đủ, vì mã đơn có trong mọi dòng log nghiệp vụ (mục 4.1), và từ đó lấy ra trace id.

## 5. Bẫy thường gặp và sự cố

### 5.1 Nhãn có cardinality cao

- **Triệu chứng:** Prometheus hết bộ nhớ hoặc truy vấn rất chậm; hoá đơn dịch vụ giám sát tăng vọt.
- **Nguyên nhân:** nhãn chứa id khách, mã đơn, đường dẫn thật, thông báo lỗi.
- **Cách phát hiện:** đếm số chuỗi theo tên metric (`count by (__name__)({__name__=~".+"})`), tìm metric tăng bất thường.
- **Cách sửa:** chỉ nhãn có tập giá trị nhỏ; chi tiết đưa vào trace và log.

### 5.2 Trace bị đứt ở chỗ bất đồng bộ

- **Triệu chứng:** trace của request đặt hàng dừng ở order service; span của shipping là một trace riêng.
- **Nguyên nhân:** thread pool tự tạo không mang ngữ cảnh; client tạo bằng `new`; message gửi không kèm header.
- **Cách sửa:** dùng builder và executor có instrumentation của Spring; bật observation cho Kafka; truyền ngữ cảnh qua `ContextPropagatingTaskDecorator`.

### 5.3 Cảnh báo theo nguyên nhân thay vì triệu chứng

- **Triệu chứng:** hàng chục cảnh báo mỗi đêm, phần lớn không ảnh hưởng khách; đội bắt đầu bỏ qua cảnh báo.
- **Nguyên nhân:** cảnh báo trên CPU, bộ nhớ, pod khởi động lại thay vì trên trải nghiệm người dùng.
- **Cách sửa:** cảnh báo gọi người dựa trên SLO và burn rate; tín hiệu tài nguyên để trên dashboard và làm cảnh báo mức thấp.

### 5.4 Log dữ liệu nhạy cảm

- **Triệu chứng:** kiểm toán phát hiện email, số điện thoại, token trong kho log mà hàng chục người truy cập được.
- **Nguyên nhân:** log nguyên object request, log header `Authorization`.
- **Cách sửa:** log id thay vì dữ liệu; che dữ liệu ở collector (processor `attributes`, `redaction`) làm lớp bảo vệ thứ hai.

:::pitfall Trung bình thay vì percentile, gộp sai percentile
Tính p99 của từng instance rồi lấy trung bình các p99 cho ra một con số không có ý nghĩa thống kê. Percentile trên nhiều instance phải tính từ **bucket histogram đã cộng gộp** (`histogram_quantile` trên `sum by (le)`).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Quyết định | Lựa chọn A | Lựa chọn B | Chọn theo |
|---|---|---|---|
| Lấy mẫu trace | Head (rẻ, đơn giản) | Tail (giữ đúng trace lỗi, chậm) | Lưu lượng và ngân sách; hệ lớn thường kết hợp |
| Instrumentation | Micrometer Observation trong code | OTel Java agent | Muốn kiểm soát trong code hay không đổi code |
| Gửi dữ liệu | Thẳng tới backend | Qua OTel Collector | Gần như luôn nên có collector |
| Cảnh báo | Ngưỡng tài nguyên | SLO và burn rate | SLO cho cảnh báo gọi người |
| Lưu log | Mọi request | Chỉ lỗi, bất thường, sự kiện nghiệp vụ | Chi phí; thống kê để metric làm |

Observability có chi phí thật: lưu trữ, băng thông, công vận hành backend. Với hệ thống nhỏ, dịch vụ quản lý (Grafana Cloud, Datadog, Elastic Cloud) thường rẻ hơn tự vận hành; với hệ thống lớn, kiểm soát cardinality, lấy mẫu và thời hạn lưu là việc thường xuyên.

## 7. Vận hành production

- **Thời hạn lưu theo loại tín hiệu**: metric tổng hợp lưu lâu (13 tháng để so cùng kỳ năm trước); trace vài ngày tới vài tuần; log theo yêu cầu điều tra và pháp lý, thường 14–30 ngày cho log ứng dụng.
- **Ngân sách cardinality** cho mỗi service, kiểm tra trong CI (công cụ đếm số chuỗi mới khi thêm metric).
- **Giám sát chính hệ thống giám sát**: collector có đang từ chối dữ liệu (`otelcol_receiver_refused_spans`), Prometheus có đang bỏ mẫu, độ trễ từ lúc sự kiện xảy ra tới lúc thấy trên dashboard.
- **Xem lại SLO mỗi quý**: SLO quá dễ (không bao giờ dùng hết ngân sách) không giúp ưu tiên; quá khó (luôn hết) bị bỏ qua.
- **Postmortem dùng dữ liệu observability**: dòng thời gian của sự cố dựng từ metric và trace; mỗi sự cố mà observability không trả lời được nhanh là một việc cần bổ sung tín hiệu.
- **Quyền truy cập và che dữ liệu**: log và trace chứa dữ liệu kinh doanh; phân quyền theo đội, che dữ liệu ở collector.

## 8. Góc phỏng vấn

:::interview "Log, metric, trace khác nhau và bổ sung cho nhau thế nào? Trace context được truyền qua các service ra sao?"
Metric tổng hợp, rẻ, cho biết có vấn đề và mức độ (RED cho service, USE cho tài nguyên); log chi tiết từng sự kiện, đắt; trace cho đường đi của một request qua nhiều service, chậm ở đâu. Nối bằng trace id có trong mọi dòng log. Trace context đi theo header `traceparent` (W3C: trace id, span id cha, cờ lấy mẫu) qua HTTP, gRPC và header message Kafka; mỗi service trích xuất, tạo span, tiêm vào lời gọi ra ngoài. Điểm cộng: cardinality của nhãn metric, head và tail sampling, chỗ context hay đứt (thread pool, client tự tạo).
:::

:::interview "SLI, SLO, error budget là gì? Đặt cảnh báo theo burn rate thế nào?"
SLI là tỉ lệ sự kiện tốt theo góc nhìn người dùng (request thành công và dưới 1 giây); SLO là mục tiêu trong một cửa sổ (99,5% trong 30 ngày); error budget là 0,5% được phép xấu, dùng để cân bằng ổn định và tính năng. Burn rate là tỉ lệ xấu hiện tại chia cho tỉ lệ cho phép; cảnh báo đa cửa sổ: burn rate 14,4 trong 1 giờ và 5 phút (tiêu 2% ngân sách) thì gọi người, burn rate thấp kéo dài thì tạo phiếu. Điểm cộng: cảnh báo theo triệu chứng thay vì nguyên nhân để tránh mệt mỏi vì cảnh báo.
:::

## Key takeaways

- Metric cho biết có chuyện, trace cho biết ở đâu, log cho biết vì sao; trace id trong mọi dòng log nối ba thứ đó.
- Log có cấu trúc với trường cố định, không chứa dữ liệu cá nhân; thống kê để metric làm.
- Nhãn metric chỉ dùng tập giá trị nhỏ và biết trước; id người dùng, mã đơn thuộc về trace và log.
- Trace context đi qua header `traceparent`; tail sampling ở collector giữ đúng trace lỗi và chậm; OpenTelemetry Collector đứng giữa ứng dụng và backend.
- Đặt SLO theo trải nghiệm người dùng và cảnh báo gọi người theo burn rate đa cửa sổ, không theo ngưỡng tài nguyên.
