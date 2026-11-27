---
id: art-spring-boot-production
slug: spring-boot-production
title: "Spring Boot trên production: khởi động nhanh, HikariCP, cạn connection pool và Actuator"
summary: "Vì sao service Spring Boot khởi động chậm và cách tăng tốc (lazy init, CDS, AOT, native), cấu hình HikariCP đúng kích thước, chẩn đoán lỗi cạn connection pool dưới tải, và giám sát an toàn bằng Actuator."
topic: spring
subtopic: "Spring Boot"
level: expert
readTimeMin: 28
tags: [spring-boot, production, startup, cds, hikaricp, connection-pool, actuator, micrometer]
updatedAt: 2026-11-27
relatedQuestions: [q-spring-27, q-spring-28, q-spring-29, q-spring-30]
relatedArticles: [spring-transactional, spring-concurrency-models, database-connections-and-pooling, spring-boot-logging, spring-batch, spring-boot-3-migration]
---

Một service Spring Boot chạy tốt trên máy lập trình viên có thể gặp ba loại sự cố rất khác nhau khi lên production:

- khởi động quá chậm, nên bị Kubernetes giết trước khi kịp sẵn sàng;
- request treo hàng loạt vì cạn connection database, dù database vẫn khoẻ;
- không đủ dữ liệu để biết chuyện gì đang xảy ra.

Bài này là runbook cho cả ba, theo cách làm được kỳ vọng ở mức Senior+: đo trước, hiểu cơ chế, rồi mới chỉnh.

## 1. Tổng quan: vận hành Spring Boot trên production là gì và tại sao cần

Mục này trả lời hai câu hỏi: những vấn đề nào chỉ lộ ra trên production, và chúng liên quan tới thành phần nào của Spring Boot.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy 20 pod trên Kubernetes, dùng chung một PostgreSQL. Trong một tháng, đội gặp bốn sự cố:

- **Khởi động lại vô hạn.** Sau khi thêm vài thư viện, service mất **60 giây** để khởi động. Liveness probe giết pod ở giây thứ 45, nên mỗi lần deploy, pod khởi động lại mãi không xong.
- **Tăng pool làm hỏng database.** Để "chịu tải tốt hơn", ai đó tăng `maximum-pool-size` lên 50. Với 20 pod, tổng là 1.000 connection, vượt `max_connections` của PostgreSQL. Lần deploy kế tiếp, một nửa số pod **không lấy được connection**.
- **Treo dù database khoẻ.** Giờ cao điểm, request treo 30 giây rồi lỗi `Connection is not available, request timed out after 30000ms`. Trong khi đó CPU của database chỉ 30%.
- **Lộ cấu hình.** Endpoint `/actuator/env` bị để lộ ra internet. Một đợt quét bảo mật tìm thấy **thông tin cấu hình nhạy cảm** qua đó.

### 1.2 Vận hành Spring Boot trên production là gì

Trong bài này, "vận hành production" gồm ba mảng liên quan chặt với nhau.

**Khởi động:** thời gian từ lúc chạy `java -jar` tới lúc service sẵn sàng nhận request. Nó quyết định tốc độ deploy, tốc độ scale, và tốc độ phục hồi sau sự cố.

**Connection pool:** **HikariCP**, pool mặc định của Spring Boot, giữ sẵn một số connection database đang mở và cho các request mượn. Nó quyết định có bao nhiêu câu lệnh database chạy đồng thời, và hệ thống hành xử ra sao khi quá tải.

**Khả năng quan sát:** gồm **Actuator** (health, metric, thông tin nội bộ), **Micrometer** (metric) và **Micrometer Tracing** (tracing). Nó quyết định bạn có biết điều gì đang xảy ra hay không.

**Một hình ảnh để dễ nhớ:** hãy nghĩ tới một nhà hàng.

- **Khởi động** là thời gian chuẩn bị mở cửa: dọn bàn, bật bếp, kiểm tra nguyên liệu.
- **Connection pool** là số bếp nấu. Thêm bếp không giúp gì nếu chỉ có hai đầu bếp (CPU của database); thậm chí còn làm họ chạy qua lại nhiều hơn.
- **Actuator** là bảng điều khiển của quản lý: phải có, nhưng không được treo ra ngoài cửa sổ cho khách xem.

Phép so sánh còn thiếu một điểm: ở đây có 20 nhà hàng (pod) dùng chung một "kho" (database), và kho chỉ có số cửa giới hạn.

```text
 20 pod x HikariCP(pool N) ----> PostgreSQL (max_connections = 100 mặc định)
   |                                   |
 Actuator /health/readiness  <-- Kubernetes probe
 Micrometer metrics ----------> Prometheus / Grafana
 Tracing ---------------------> Tempo / Jaeger
```

### 1.3 Dùng để làm gì

- **Deploy và autoscale nhanh:** pod mới sẵn sàng trong vài giây, thay vì cả phút.
- **Chịu tải ổn định:** pool vừa đủ; khi quá tải thì lỗi nhanh, thay vì treo dây chuyền.
- **Chẩn đoán sự cố:** có metric của pool, metric HTTP, và trace của từng request.
- **Tự phục hồi đúng cách:** readiness và liveness probe phản ánh đúng trạng thái của ứng dụng.

### 1.4 Vì sao cần làm có chủ đích (và các lựa chọn)

| Vấn đề | Cách "dễ" nhưng sai | Cách đúng |
|---|---|---|
| Khởi động chậm | Tăng `initialDelaySeconds` của probe | Đo xem thời gian đi đâu, dùng startup probe, CDS/AOT |
| Cạn connection | Tăng pool | Tìm ai đang giữ connection lâu, giảm thời gian giữ, tính pool theo tổng của mọi pod |
| Thiếu quan sát | Bật mọi endpoint Actuator ra ngoài | Chỉ phơi `health` công khai, phần còn lại qua cổng quản trị nội bộ |

**Khi nào không cần tối ưu khởi động:** service ít khi deploy, không autoscale, và thời gian khởi động hiện tại vẫn nằm trong giới hạn cho phép của startup probe.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [@Transactional từ A–Z](spring-transactional), [Hiệu năng Spring Data JPA](spring-data-jpa-performance) và [Chẩn đoán JVM production](jvm-production-diagnostics).

- **Mục 2**: thuật ngữ (CDS, AOT, startup probe, `connectionTimeout`, `maxLifetime`...).
- **Mục 3**: thời gian khởi động đi đâu; HikariCP cho mượn connection thế nào; vì sao pool lớn hơn không nhanh hơn; vì sao pool cạn.
- **Mục 4**: đo và tăng tốc khởi động, cấu hình HikariCP, runbook cạn pool, cấu hình Actuator an toàn.
- **Mục 5–6**: các bẫy; bảng chọn kỹ thuật.
- **Mục 7**: metric, cảnh báo và case study sự cố cạn pool.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn chỉ ra được thời gian khởi động đi đâu và chọn cách tăng tốc phù hợp, tính được kích thước pool có lý do, và chẩn đoán được lỗi cạn connection từ metric.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Context refresh** | Giai đoạn Spring tạo và khởi tạo toàn bộ bean | Phần lớn thời gian khởi động |
| **Lazy initialization** | Chỉ tạo bean khi được dùng lần đầu | `spring.main.lazy-initialization=true` |
| **CDS** | Class Data Sharing: lưu sẵn dữ liệu class đã nạp vào file để lần sau nạp nhanh hơn | `-XX:SharedArchiveFile=app.jsa` |
| **Spring AOT** | Xử lý cấu hình Spring lúc build thay vì lúc chạy | `spring.aot.enabled=true` |
| **Native image** | Biên dịch trước ứng dụng thành file thực thi (GraalVM) | Khởi động trong vài chục ms |
| **Startup / readiness / liveness probe** | Kubernetes kiểm tra: đã khởi động xong / sẵn sàng nhận traffic / còn sống | `/actuator/health/readiness` |
| **`maximumPoolSize`** | Số connection tối đa của pool (mặc định 10) | `spring.datasource.hikari.maximum-pool-size` |
| **`connectionTimeout`** | Thời gian tối đa chờ mượn connection (mặc định 30 giây) | Quá hạn: `SQLTransientConnectionException` |
| **`maxLifetime`** | Tuổi tối đa của một connection trước khi bị thay (mặc định 30 phút) | Phải nhỏ hơn timeout phía database/proxy |
| **`leakDetectionThreshold`** | Cảnh báo khi một connection bị mượn quá lâu (mặc định tắt) | 20 giây |
| **Actuator** | Module cung cấp endpoint quản trị: health, metrics, env... | `/actuator/health` |
| **Micrometer** | Thư viện metric trung lập, xuất sang Prometheus, Datadog... | `hikaricp.connections.pending` |

**Mô hình tư duy:** mỗi request cần **một connection trong một khoảng thời gian**. Theo Little's Law:

**Số connection cần = số request mỗi giây × thời gian giữ connection trung bình.**

Vì vậy, muốn chịu nhiều tải hơn với cùng một database, hãy giảm **thời gian giữ** connection, chứ không phải tăng số connection.

## 3. Cơ chế hoạt động

Mục này giải thích các cơ chế đứng sau bốn sự cố: thời gian khởi động đi đâu, HikariCP cho mượn connection thế nào, vì sao pool cạn, liveness khác readiness ra sao, và metric đi từ request tới dashboard thế nào.

### 3.1 Thời gian khởi động đi đâu

Từ `java -jar` tới khi sẵn sàng:

1. **Khởi động JVM và nạp class.** Hàng chục nghìn class của Spring, Hibernate, Jackson và các thư viện khác được nạp. Lúc này code chạy bằng interpreter, chưa có JIT.
2. **Chuẩn bị Environment:** đọc cấu hình, xác định profile.
3. **Context refresh:** component scan, đánh giá điều kiện auto-configuration, tạo bean, tiêm phụ thuộc, tạo proxy. Hibernate dựng metamodel cho mọi entity; Flyway hoặc Liquibase chạy migration nếu có.
4. **Kết nối ra bên ngoài:** HikariCP mở connection đầu tiên; client Kafka, Redis kết nối.
5. **Code của bạn:** `@PostConstruct`, `ApplicationRunner`, nạp cache.
6. **Server nhúng nhận traffic,** và readiness chuyển sang `UP`.

Khi khởi động xong, Spring Boot in tổng thời gian, ví dụ: `Started OrderServiceApplication in 58.2 seconds (process running for 61.0)`. Con số này chưa cho biết **bước nào** chậm; muốn biết, dùng `ApplicationStartup` (mục 4.1).

Với ShopNow, kết quả đo cho thấy ba thủ phạm chính (số liệu minh hoạ):

- 18 giây nạp cache sản phẩm trong `@PostConstruct`;
- 12 giây Flyway kiểm tra migration;
- 9 giây Hibernate xử lý hơn 300 entity.

### 3.2 Các cách tăng tốc khởi động

| Kỹ thuật | Cơ chế | Mức cải thiện | Cái giá |
|---|---|---|---|
| Bỏ việc nặng khỏi khởi động | Nạp cache sau khi sẵn sàng, migration chạy job riêng | Thường lớn nhất | Thay đổi thiết kế |
| Lazy initialization | Bean chỉ tạo khi dùng lần đầu | Vừa | Lỗi cấu hình lộ ra ở request đầu; request đầu chậm |
| **CDS** (Spring Boot 3.3+) | Lưu sẵn dữ liệu class đã nạp | Thường đáng kể, không đổi code | Thêm bước build tạo file archive |
| Spring AOT trên JVM | Sinh sẵn cấu hình bean lúc build | Vừa | Hạn chế với cấu hình động (`@Profile`, điều kiện lúc chạy) |
| GraalVM native image | Biên dịch trước ra mã máy | Rất lớn (khởi động vài chục ms) | Build lâu, hạn chế reflection, hiệu năng đỉnh thường thấp hơn JIT |

Ngoài ra, từ JDK 24 có **AOT cache** (JEP 483), mở rộng ý tưởng của CDS: lưu sẵn cả class đã nạp lẫn đã liên kết.

Thứ tự nên thử: bỏ việc nặng khỏi khởi động trước, vì đó thường là cải thiện lớn nhất; sau đó mới tới các kỹ thuật nền tảng như CDS, AOT.

### 3.3 HikariCP cho mượn connection thế nào

1. **Lúc khởi động**, pool mở sẵn số connection bằng `minimumIdle`. Mặc định `minimumIdle` bằng `maximumPoolSize`, tức pool có kích thước cố định.
2. **Khi transaction bắt đầu**, Spring **mượn** một connection. Nếu có connection rảnh, lấy ngay, chỉ mất vài micro giây.
3. **Nếu không có connection rảnh** và pool chưa đạt `maximumPoolSize`, pool mở thêm connection mới.
4. **Nếu pool đã đạt tối đa**, request phải **chờ**, tối đa bằng `connectionTimeout` (mặc định 30 giây).
   - Có connection được trả trong lúc chờ: lấy connection đó.
   - Hết hạn: ném `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
5. **Khi transaction kết thúc**, connection được **trả** về pool, không bị đóng.
6. **Connection quá `maxLifetime`** bị đóng và thay mới khi nó rảnh. Việc này tránh để database hay proxy mạng tự cắt ngang connection.

### 3.4 Vì sao pool lớn hơn không nhanh hơn

Database có giới hạn vật lý: số nhân CPU, băng thông đĩa, khoá. Khi số câu lệnh chạy đồng thời vượt quá khả năng đó, ba chuyện xảy ra:

- các tiến trình của database tranh nhau CPU và chuyển ngữ cảnh liên tục;
- tranh chấp khoá và bộ đệm tăng lên, nên câu lệnh nào cũng chậm đi;
- PostgreSQL dùng **một tiến trình cho mỗi connection**; vài trăm connection tốn bộ nhớ đáng kể, và bị chặn bởi `max_connections` (mặc định 100).

**Kích thước khởi đầu.** Tài liệu HikariCP gợi ý điểm khởi đầu: `connections ≈ (số nhân CPU của database × 2) + số ổ đĩa hiệu dụng`. Sau đó đo và chỉnh tiếp.

**Quan trọng hơn: tính tổng của mọi pod.** 20 pod × 10 connection = 200 connection, đã vượt `max_connections = 100` mặc định.

Vì vậy pool phải được tính từ phía database đi xuống: lấy số connection database cho phép, chia cho số pod **tối đa**. Số pod tối đa phải tính cả khi autoscale, và khi rolling deploy có pod cũ lẫn pod mới cùng chạy.

### 3.5 Vì sao pool cạn

Pool cạn khi **thời gian giữ connection** tăng lên, chứ không phải khi database "yếu". Sáu nguyên nhân thường gặp:

1. **Gọi hệ thống ngoài trong transaction.** Một lời gọi HTTP 10 giây giữ connection suốt 10 giây.
2. **Open Session in View.** Connection có thể bị giữ suốt cả request, kể cả lúc render JSON.
3. **Câu lệnh chậm hoặc chờ khoá.** Ví dụ một `UPDATE` phải chờ khoá dòng do transaction khác đang giữ.
4. **`REQUIRES_NEW` lồng nhau.** Mỗi request cần hai connection cùng lúc.
5. **Rò connection.** Code tự lấy connection từ `DataSource` mà không đóng. Hiếm gặp trong code Spring thuần, nhưng hay gặp với thư viện cũ hoặc JDBC viết tay.
6. **Tải vượt khả năng theo Little's Law.** 500 request/giây × 40 ms giữ connection = cần 20 connection, trong khi pool chỉ có 10.

### 3.6 Liveness và readiness: hai câu hỏi khác nhau

Kubernetes hỏi ứng dụng hai câu riêng biệt, và trả lời nhầm là nguồn của nhiều sự cố dây chuyền:

| Probe | Câu hỏi | Trả lời "không" thì Kubernetes | Trạng thái trong Spring Boot |
|---|---|---|---|
| **Liveness** | Tiến trình còn hoạt động được không? | **Khởi động lại** container | `LivenessState.CORRECT` / `BROKEN` |
| **Readiness** | Có nên gửi traffic tới không? | **Ngừng gửi** traffic, không khởi động lại | `ReadinessState.ACCEPTING_TRAFFIC` / `REFUSING_TRAFFIC` |

Cơ chế trong Spring Boot (rút gọn):

1. Ứng dụng giữ hai trạng thái trên trong bean `ApplicationAvailability`. Readiness chỉ chuyển sang `ACCEPTING_TRAFFIC` sau `ApplicationReadyEvent`, tức sau khi mọi runner đã chạy xong. Ngay khi bắt đầu tắt, nó chuyển về `REFUSING_TRAFFIC`.
2. `/actuator/health/liveness` và `/actuator/health/readiness` là hai **nhóm health** riêng. Mặc định mỗi nhóm chỉ gồm trạng thái tương ứng, **không** gồm database, Redis hay dịch vụ ngoài. Boot tự bật hai endpoint này khi phát hiện đang chạy trên Kubernetes.
3. Code có thể tự đổi trạng thái bằng cách phát sự kiện `AvailabilityChangeEvent`, ví dụ báo `REFUSING_TRAFFIC` trong lúc nạp lại một cache lớn.

#### Vì sao không đưa database vào liveness

Hãy xem chuỗi sự kiện khi database chập chờn 30 giây:

1. Liveness của **mọi** pod cùng thất bại.
2. Kubernetes khởi động lại tất cả pod cùng lúc.
3. Các pod mới khởi động chậm, cùng mở connection, cùng nạp cache.
4. Database vừa hồi phục lại bị dội một lượng tải lớn.

Khởi động lại pod không chữa được lỗi của database. Liveness chỉ nên phản ánh những lỗi mà khởi động lại **sửa được**, như deadlock nội bộ hay trạng thái hỏng.

Đưa database vào readiness thì hợp lý hơn, nhưng vẫn cần cân nhắc: nếu mọi pod cùng rút khỏi traffic, người dùng nhận lỗi từ load balancer, thay vì một thông báo lỗi có kiểm soát từ ứng dụng.

### 3.7 Metric và trace đi từ request tới dashboard

Spring Boot 3 dùng **Observation API** của Micrometer. Mỗi request HTTP, mỗi lời gọi `RestClient`, mỗi truy vấn qua `JdbcClient`... tạo ra một *observation*. Từ một observation, các handler cùng lúc sinh ra ba thứ.

**1. Metric.** Ví dụ timer `http.server.requests`, với các tag `method`, `uri`, `status`, `outcome`, `exception`.

Tag `uri` là **mẫu đường dẫn** (`/orders/{id}`), không phải đường dẫn thật (`/orders/5001`). Nếu dùng đường dẫn thật, mỗi mã đơn sẽ thành một chuỗi metric riêng, và hệ thống giám sát bị bùng nổ số chuỗi (*cardinality explosion*). Cũng vì lý do này, request không khớp handler nào được gom vào `uri="UNKNOWN"`.

**2. Span** cho tracing phân tán. Trace id được truyền sang dịch vụ khác qua header `traceparent` (chuẩn W3C). Nhờ vậy, một request đặt hàng đi qua 5 dịch vụ hiện ra thành một cây thời gian duy nhất.

**3. Liên kết với log.** Khi có tracing, Boot (từ 3.2) thêm `traceId` và `spanId` vào mỗi dòng log. Từ một span chậm, bạn tìm được đúng các dòng log của request đó.

#### Hai lựa chọn cấu hình quan trọng

**Percentile.** Micrometer mặc định chỉ ghi số lần và tổng thời gian. Muốn tính p99 trên Prometheus, cần bật **histogram** cho metric đó (mục 4.7). Lưu ý: percentile tính sẵn trong ứng dụng (`percentiles: 0.99`) không cộng gộp được giữa các pod.

**Tỉ lệ lấy mẫu trace.** Ghi 100% trace tốn băng thông và lưu trữ. Lấy mẫu 10% đủ cho thống kê, nhưng có thể bỏ sót đúng request lỗi bạn cần xem. Nhiều hệ thống kết hợp lấy mẫu thấp với lấy mẫu theo đuôi (*tail sampling*) ở collector, để giữ lại mọi trace lỗi hoặc chậm.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây xử lý bốn sự cố của ShopNow, rồi cấu hình probe và metric độ trễ cho cảnh báo.

### 4.1 Đo thời gian khởi động theo từng bước

Trước khi tối ưu, hãy đo. Bật bộ ghi các bước khởi động, rồi xem kết quả qua Actuator:

```java
public static void main(String[] args) {
    var app = new SpringApplication(OrderServiceApplication.class);
    app.setApplicationStartup(new BufferingApplicationStartup(4096));   // ghi lại các bước
    app.run(args);
}
```

```bash
curl -s localhost:8081/actuator/startup \
  | jq '.timeline.events[] | {step: .startupStep.name, duration, tags: .startupStep.tags}'
```

Mỗi phần tử trong kết quả là một bước, kèm thời lượng (dạng ISO-8601, ví dụ `PT18.2S`) và tag cho biết bean nào.

Lọc ra các bước dài nhất, bạn sẽ thấy những thứ như `spring.beans.instantiate` của bean `productCatalog` (nạp cache), hay `spring.data.repository.init`. Lưu ý endpoint `startup` phải được bật trong cấu hình Actuator (mục 4.5).

### 4.2 Tăng tốc khởi động

Có ba bước, làm theo thứ tự.

**Bước 1: bỏ việc nặng khỏi khởi động.** Nạp cache sau `ApplicationReadyEvent` (hoặc nạp dần). Chạy migration trong một Kubernetes Job trước khi deploy, thay vì chạy trong mọi pod.

**Bước 2: dùng startup probe**, để Kubernetes không áp liveness trong lúc ứng dụng đang khởi động:

```yaml
startupProbe:
  httpGet: { path: /actuator/health/liveness, port: 8081 }
  periodSeconds: 5
  failureThreshold: 24            # cho phép tới 120 giây khởi động
livenessProbe:
  httpGet: { path: /actuator/health/liveness, port: 8081 }
  periodSeconds: 10
readinessProbe:
  httpGet: { path: /actuator/health/readiness, port: 8081 }
  periodSeconds: 5
```

**Bước 3: bật CDS** (Spring Boot 3.3+). Quy trình gồm ba lệnh: giải nén jar, chạy một lần "huấn luyện" để tạo archive, rồi chạy ứng dụng với archive đó.

```bash
java -Djarmode=tools -jar order-service.jar extract --destination app
java -XX:ArchiveClassesAtExit=app/app.jsa -Dspring.context.exit=onRefresh -jar app/order-service.jar
java -XX:SharedArchiveFile=app/app.jsa -jar app/order-service.jar
```

Lệnh thứ hai là lần "huấn luyện": nó khởi động ứng dụng tới hết context refresh rồi thoát (không nhận traffic), và ghi lại các class đã nạp vào file archive.

Các lệnh này thường được đặt trong Dockerfile, để image có sẵn archive khi deploy.

### 4.3 Cấu hình HikariCP

Đoạn cấu hình dưới đây dành cho 20 pod dùng chung một PostgreSQL có `max_connections = 300`. Nó chừa lại connection cho công cụ quản trị, cho job, và cho lúc rolling deploy:

```yaml
spring:
  datasource:
    hikari:
      maximum-pool-size: 10        # 20 pod x 10 = 200; +25% pod khi rolling = 250 < 300
      minimum-idle: 10             # pool cố định: tránh mở connection lúc tải tăng đột ngột
      connection-timeout: 2000     # chờ tối đa 2 s rồi lỗi nhanh, thay vì treo 30 s
      max-lifetime: 1500000        # 25 phút, nhỏ hơn timeout của proxy/database
      leak-detection-threshold: 20000   # log cảnh báo kèm stack trace nếu giữ > 20 s
  jpa:
    open-in-view: false
```

Hai thuộc tính đáng chú ý nhất:

- **`connection-timeout` ngắn** biến "treo dây chuyền 30 giây" thành "lỗi nhanh 2 giây". Lỗi nhanh có thể được retry hoặc trả 503; thread được giải phóng, và phần còn lại của hệ thống được bảo vệ.
- **`leak-detection-threshold`** không sửa được gì, nhưng in ra stack trace của **nơi đã mượn** connection quá lâu. Nó chỉ thẳng vào đoạn code gây vấn đề.

### 4.4 Runbook: request treo vì cạn connection

Khi xuất hiện `Connection is not available, request timed out`:

1. **Xác nhận** từ metric: `hikaricp.connections.active` chạm `max`, `hikaricp.connections.pending` > 0, `hikaricp.connections.timeout` tăng.
2. **Thời gian giữ connection**: `hikaricp.connections.usage` (p99). Tăng vọt nghĩa là có thứ làm transaction dài ra.
3. **Ai đang giữ**: log của `leak-detection-threshold`; thread dump tìm các thread đang ở trong transaction và chờ socket HTTP hoặc chờ khoá.
4. **Phía database**: xem các session đang chạy lâu hoặc chờ khoá.

```sql
SELECT pid, state, wait_event_type, wait_event,
       now() - xact_start AS tx_age, left(query, 80) AS query
FROM pg_stat_activity
WHERE datname = 'shopnow' AND state <> 'idle'
ORDER BY tx_age DESC
LIMIT 20;
```

Cách đọc kết quả:

- `state = 'idle in transaction'` với `tx_age` lớn: ứng dụng đã mở transaction rồi đi làm việc khác, thường là gọi HTTP.
- `wait_event_type = 'Lock'`: câu lệnh đang chờ khoá do một transaction khác giữ.

5. **Sửa theo đúng nguyên nhân:** tách lời gọi ra ngoài khỏi transaction, tắt OSIV, tối ưu câu lệnh chậm, sửa thứ tự khoá. Chỉ tăng pool khi phép tính Little's Law cho thấy pool thật sự thiếu, **và** database vẫn còn dư sức.

### 4.5 Actuator an toàn

Hai nguyên tắc: chỉ mở những endpoint cần thiết, và tách endpoint quản trị sang một cổng riêng, không ra internet.

```yaml
management:
  server:
    port: 8081                          # cổng quản trị, chỉ mở trong cluster
  endpoints:
    web:
      exposure:
        include: health, info, prometheus, startup
  endpoint:
    health:
      probes:
        enabled: true                   # /actuator/health/liveness và /readiness
      show-details: never
  tracing:
    sampling:
      probability: 0.1                  # lấy mẫu 10% request cho tracing
```

Ba điều cần nhớ:

- **Mặc định đã an toàn.** Từ Spring Boot 2.5, mặc định chỉ `health` được mở qua HTTP. Sự cố `/actuator/env` của ShopNow xảy ra vì ai đó đặt `include: "*"`.
- **Endpoint nhạy cảm** (`env`, `configprops`, `heapdump`, `threaddump`, `loggers`) chỉ bật khi cần, trên cổng quản trị, và có xác thực.
- **Liveness không phụ thuộc database** (mục 3.6). Database, nếu cần, nằm trong readiness để pod tạm ngừng nhận traffic.

Thêm một cấu hình liên quan: graceful shutdown giúp không cắt ngang request khi deploy. Đặt `server.shutdown=graceful` (mặc định bật từ Spring Boot 3.4), và đặt `spring.lifecycle.timeout-per-shutdown-phase` phù hợp.

### 4.6 Cấu hình probe cho Kubernetes

Cấu hình dưới đây áp dụng mục 3.6 cho order service. Vẫn cần startup probe, vì sau khi tối ưu service vẫn mất khoảng 20 giây để khởi động.

Phía ứng dụng:

```yaml
# application.yml
management:
  endpoint:
    health:
      probes:
        enabled: true
      group:
        readiness:
          include: readinessState, db          # rút khỏi traffic khi database không dùng được
        liveness:
          include: livenessState               # KHÔNG gồm db, redis hay dịch vụ ngoài
```

Phía Kubernetes:

```yaml
# Kubernetes Deployment (trích)
startupProbe:
  httpGet: { path: /actuator/health/liveness, port: 8081 }
  periodSeconds: 5
  failureThreshold: 24                         # cho phép tới 120 s để khởi động
livenessProbe:
  httpGet: { path: /actuator/health/liveness, port: 8081 }
  periodSeconds: 10
  failureThreshold: 3
readinessProbe:
  httpGet: { path: /actuator/health/readiness, port: 8081 }
  periodSeconds: 5
  failureThreshold: 2
```

Các điểm quyết định:

1. **`startupProbe` tắt liveness trong lúc khởi động.** Không có nó, bạn kẹt giữa hai lựa chọn tệ: đặt `initialDelaySeconds` ngắn thì liveness giết pod trước khi khởi động xong; đặt dài thì một pod chết thật cũng phải chờ rất lâu mới bị phát hiện.
2. **`db` chỉ nằm ở readiness** (mục 3.6). Health check của database chạy một câu kiểm tra ngắn qua pool. Nếu pool đang cạn, readiness cũng thất bại, đúng với ý nghĩa "đừng gửi thêm traffic tới đây".
3. **Probe gọi cổng quản trị 8081**, tách khỏi traffic người dùng. Nhờ vậy probe vẫn trả lời được khi cổng 8080 quá tải.
4. **Kiểm chứng trên staging:** chặn kết nối tới database 60 giây. Kết quả đúng là:
   - mọi pod chuyển sang `NotReady`, không còn nhận traffic;
   - **không** pod nào bị khởi động lại (cột RESTARTS của `kubectl get pods` không đổi);
   - khi database trở lại, các pod tự chuyển `Ready` trong vài giây.

### 4.7 Metric độ trễ dùng được cho cảnh báo

Mục tiêu của ShopNow: p99 của API đặt hàng dưới 300 ms. Để tính được p99 trên toàn bộ các pod, cần bật histogram cho metric request, và gắn một tag chung:

```yaml
management:
  metrics:
    distribution:
      percentiles-histogram:
        http.server.requests: true             # xuất các bucket để Prometheus tính percentile
      slo:
        http.server.requests: 100ms, 300ms, 1s # thêm bucket đúng ngưỡng SLO
    tags:
      application: order-service
  tracing:
    sampling:
      probability: 0.1
```

Câu truy vấn Prometheus cho p99 theo endpoint, gộp mọi pod:

```text
histogram_quantile(0.99,
  sum by (le, uri) (rate(http_server_requests_seconds_bucket{application="order-service", uri="/orders"}[5m])))
```

Và tỉ lệ request đạt SLO, dùng chính bucket 300 ms đã khai báo:

```text
sum(rate(http_server_requests_seconds_bucket{application="order-service", uri="/orders", le="0.3"}[5m]))
  / sum(rate(http_server_requests_seconds_count{application="order-service", uri="/orders"}[5m]))
```

Các điểm quyết định:

1. **Dùng histogram thay vì percentile tính sẵn**, để gộp được dữ liệu từ nhiều pod (mục 3.7).
2. **Đặt bucket SLO đúng ngưỡng 300 ms.** Phép tính "tỉ lệ đạt" vì thế chính xác, không phụ thuộc vào việc nội suy giữa các bucket mặc định.
3. **Chỉ bật histogram cho metric cần.** Mỗi bucket là một chuỗi metric riêng, nhân với số giá trị tag. Bật cho mọi metric làm chi phí lưu trữ tăng mạnh.
4. **Cảnh báo dựa trên tỉ lệ đạt SLO** trong 5–30 phút. Cách này ổn định hơn cảnh báo dựa trên p99 tức thời, vốn dao động mạnh khi lưu lượng thấp.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây đều từng gây ra sự cố cho toàn hệ thống.

### 5.1 Tăng pool để chữa cạn pool

- **Triệu chứng:** cạn pool vẫn lặp lại; database chậm hơn; hoặc lỗi `too many connections` khi deploy.
- **Nguyên nhân:** nguyên nhân thật là thời gian giữ connection dài. Tăng pool chỉ làm tổng pool của mọi pod vượt khả năng của database.
- **Cách phát hiện:** `hikaricp.connections.usage` cao trong khi CPU database thấp; tổng `maximum-pool-size` × số pod lớn hơn `max_connections`.
- **Cách sửa:** tìm và giảm thời gian giữ connection; tính pool bằng `max_connections` chia cho số pod tối đa.

### 5.2 Liveness phụ thuộc database

- **Triệu chứng:** database chậm vài giây, mọi pod bị khởi động lại cùng lúc, và hệ thống sập hẳn.
- **Nguyên nhân:** health check của database nằm trong liveness.
- **Cách phát hiện:** gọi `/actuator/health/liveness` và xem nó có thành phần `db` không; cột RESTARTS tăng đồng loạt mỗi khi database chập chờn.
- **Cách sửa:** liveness chỉ phản ánh việc tiến trình còn sống; đặt các phụ thuộc bên ngoài vào health group readiness.

### 5.3 Lazy initialization che lỗi

- **Triệu chứng:** deploy "thành công", nhưng request đầu tiên vào một tính năng thì lỗi cấu hình.
- **Nguyên nhân:** với lazy initialization, bean bị lỗi chỉ được tạo khi được dùng lần đầu.
- **Cách phát hiện:** lỗi kiểu `BeanCreationException` xuất hiện trong log lúc đang phục vụ request, không phải lúc khởi động.
- **Cách sửa:** chỉ dùng lazy init có chọn lọc; giữ trong CI một test khởi động đầy đủ context (không lazy).

### 5.4 Migration chạy trong mọi pod

- **Triệu chứng:** khởi động chậm, các pod chờ khoá migration của nhau; migration lỗi giữa chừng khi pod bị giết.
- **Nguyên nhân:** Flyway hoặc Liquibase chạy trong lúc khởi động ứng dụng, ở cả 20 pod.
- **Cách phát hiện:** `/actuator/startup` cho thấy bước migration chiếm nhiều thời gian; log có dòng chờ khoá của bảng lịch sử migration.
- **Cách sửa:** chạy migration bằng một Job riêng trước khi rollout; trong ứng dụng chỉ kiểm tra phiên bản schema (hoặc tắt hẳn).

:::pitfall Phơi Actuator ra internet
Đặt `management.endpoints.web.exposure.include: "*"` trên cổng ứng dụng biến `env`, `heapdump`, `threaddump` thành nơi lộ cấu hình, dữ liệu trong bộ nhớ và cấu trúc hệ thống.

Riêng `heapdump` chứa mọi thứ trong heap, kể cả token và dữ liệu khách hàng. Hãy tách cổng quản trị, chỉ mở những gì cần, và đặt chúng sau xác thực.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn cách tăng tốc khởi động:**

| Tình huống | Gợi ý |
|---|---|
| Có việc nặng trong khởi động (nạp cache, migration) | Dời việc đó ra khỏi khởi động trước tiên |
| Muốn cải thiện mà không đổi code | CDS (Boot 3.3+) hoặc AOT cache (JDK 24+) |
| Serverless, scale-to-zero, cần khởi động dưới 1 giây | GraalVM native image |
| Service chạy lâu, ít deploy | Không cần tối ưu thêm; dùng startup probe |

**Kích thước pool:**

| Cách quyết định | Đánh giá |
|---|---|
| "Càng lớn càng tốt" | Sai: tăng tranh chấp ở database, dễ vượt `max_connections` |
| Công thức HikariCP (nhân CPU × 2 + ổ đĩa) | Điểm khởi đầu cho tổng phía database |
| Little's Law (RPS × thời gian giữ) | Ước lượng nhu cầu của một pod |
| Đo bằng tải thật | Quyết định cuối cùng |

Khi số pod rất lớn, hoặc autoscale mạnh, hãy cân nhắc đặt **PgBouncer**: một connection pooler phía database, gộp connection của nhiều pod lại thành ít connection thật tới PostgreSQL.

## 7. Vận hành production

### 7.1 Metric và cảnh báo

| Metric | Cảnh báo khi |
|---|---|
| `hikaricp.connections.pending` | > 0 kéo dài hơn 1 phút |
| `hikaricp.connections.timeout` (rate) | > 0 |
| `hikaricp.connections.usage` p99 | Tăng đột biến so với baseline |
| `http.server.requests` p99 và tỉ lệ 5xx | Vượt SLO |
| `tomcat.threads.busy` / max | > 80% kéo dài |
| `application.ready.time` | Tăng so với bản trước (khởi động chậm dần) |
| `jvm.gc.pause`, `jvm.memory.used` | Theo bài GC |

Ngoài metric, hãy dùng tracing. Micrometer Tracing (Spring Boot 3, thay cho Spring Cloud Sleuth) gắn trace id vào log và xuất trace theo chuẩn OpenTelemetry. Trace của một request chậm cho thấy ngay thời gian nằm ở đâu: ở câu SQL, ở việc chờ connection, hay ở lời gọi HTTP.

### 7.2 Case study: cạn connection pool giờ cao điểm (minh hoạ)

Timeline dưới đây là case study minh hoạ, ghép từ runbook mục 4.4.

```text
 T+0     Alert: tỉ lệ 5xx /orders 12%, log "Connection is not available"
 T+3m    Grafana: active = 10/10 ở mọi pod, pending 30-80; CPU database 30%
 T+6m    hikaricp.connections.usage p99: 40 ms -> 9.800 ms
 T+9m    Log leak detection: stack trace chỉ vào OrderService.placeOrder -> PaymentClient.charge
 T+12m   pg_stat_activity: 180 session "idle in transaction", tx_age ~10 s
 T+15m   Cổng thanh toán chậm 10 s; lời gọi charge() nằm trong @Transactional
 T+20m   Giảm nhẹ: timeout HTTP của cổng thanh toán 10 s -> 2 s, connection-timeout 30 s -> 2 s
 T+2d    Sửa gốc: tách charge() khỏi transaction (đơn PENDING + đối soát), tắt OSIV
```

Ba bài học:

1. Database khoẻ mà pool cạn nghĩa là **thời gian giữ** connection có vấn đề.
2. `leak-detection-threshold` và `pg_stat_activity` chỉ thẳng vào nguyên nhân.
3. Tăng pool trong tình huống này chỉ chuyển sự cố sang database.

## 8. Góc phỏng vấn

Ở cấp Senior+, câu hỏi về Spring Boot production luôn là một tình huống cụ thể. Người phỏng vấn lắng nghe quy trình chẩn đoán của bạn.

:::interview "Request treo vì 'Connection is not available' dưới tải. Bạn làm gì?"
Trả lời theo các bước:

1. **Xác nhận** bằng metric HikariCP (active chạm max, có pending, có timeout), và đối chiếu với CPU của database.
2. **Tìm nơi giữ connection lâu:** xem thời gian giữ (`usage`), bật `leak-detection-threshold`, lấy thread dump.
3. **Nhìn từ phía database:** dùng `pg_stat_activity` tìm các session `idle in transaction` và các session chờ khoá.
4. **Sửa gốc:** đưa lời gọi ngoài ra khỏi transaction, tắt OSIV, tối ưu query, xử lý khoá.
5. **Giảm nhẹ trong lúc chờ:** `connection-timeout` ngắn, timeout cho HTTP.

Nhấn mạnh: tăng pool không phải cách sửa; pool phải tính theo tổng của mọi pod so với `max_connections`.

Bị trừ điểm: "tăng pool lên 100".
:::

:::interview "Service Spring Boot khởi động 60 giây. Bạn điều tra và tối ưu thế nào?"
1. **Đo trước** bằng `BufferingApplicationStartup` và `/actuator/startup`, để biết bước nào chậm.
2. **Dời việc nặng ra khỏi khởi động:** cache nạp sau khi đã sẵn sàng, migration chạy bằng Job riêng.
3. **Dùng startup probe**, thay vì nới rộng liveness.
4. **Rồi mới tới kỹ thuật nền tảng:** CDS (Boot 3.3+), AOT cache (JDK 24+), Spring AOT, native image, mỗi cái với trade-off rõ ràng. Lazy init chỉ dùng có chọn lọc, vì nó che lỗi cấu hình.

Điểm cộng: nói được ảnh hưởng của thời gian khởi động tới autoscale và rolling deploy.
:::

## Key takeaways

- Đo thời gian khởi động theo từng bước trước khi tối ưu; việc nặng (nạp cache, migration) không nên chạy lúc khởi động.
- Dùng startup probe cho giai đoạn khởi động; liveness không phụ thuộc database.
- CDS (Boot 3.3+) giảm thời gian khởi động mà không đổi code; native image cho khởi động cực nhanh với nhiều trade-off.
- Pool cạn thường do thời gian giữ connection dài, không phải database yếu; tăng pool không phải cách sửa.
- Tính pool theo tổng của mọi pod so với `max_connections`; đặt `connection-timeout` ngắn để lỗi nhanh.
- Chỉ phơi `health` và metric cần thiết; Actuator nhạy cảm đặt trên cổng quản trị nội bộ có xác thực.
