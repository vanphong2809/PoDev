---
id: art-spring-boot-production
slug: spring-boot-production
title: "Spring Boot trên production: khởi động nhanh, HikariCP, cạn connection pool và Actuator"
summary: "Vì sao service Spring Boot khởi động chậm và cách tăng tốc (lazy init, CDS, AOT, native), cấu hình HikariCP đúng kích thước, chẩn đoán lỗi cạn connection pool dưới tải, và giám sát an toàn bằng Actuator."
topic: spring
subtopic: "Spring Boot"
level: expert
readTimeMin: 25
tags: [spring-boot, production, startup, cds, hikaricp, connection-pool, actuator, micrometer]
updatedAt: 2026-11-12
relatedQuestions: [q-spring-27, q-spring-28, q-spring-29, q-spring-30]
relatedArticles: [spring-transactional, spring-concurrency-models, database-connections-and-pooling, spring-boot-logging, spring-batch, spring-boot-3-migration]
---

Một service Spring Boot chạy tốt trên máy lập trình viên có thể gặp ba loại sự cố rất khác khi lên production: khởi động quá chậm nên bị Kubernetes giết trước khi kịp sẵn sàng, request treo hàng loạt vì cạn connection database dù database vẫn khoẻ, và không đủ dữ liệu để biết chuyện gì đang xảy ra. Bài này là runbook cho cả ba, ở mức Senior+ được kỳ vọng: đo trước, hiểu cơ chế, rồi mới chỉnh.

## 1. Tổng quan: vận hành Spring Boot trên production là gì và tại sao cần

Mục này trả lời: những vấn đề nào chỉ lộ ra trên production, và chúng liên quan tới thành phần nào của Spring Boot.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy 20 pod trên Kubernetes, dùng chung một PostgreSQL. Bốn sự cố trong một tháng:

- Sau khi thêm vài thư viện, service mất **60 giây** để khởi động. Liveness probe giết pod ở giây thứ 45; pod khởi động lại vô hạn khi deploy.
- Để "chịu tải tốt hơn", ai đó tăng `maximum-pool-size` lên 50. Với 20 pod, tổng là 1.000 connection, vượt `max_connections` của PostgreSQL; lần deploy kế tiếp, một nửa số pod **không lấy được connection**.
- Giờ cao điểm, request treo 30 giây rồi lỗi `Connection is not available, request timed out after 30000ms`, trong khi CPU database chỉ 30%.
- Endpoint `/actuator/env` bị để lộ ra internet; một lần quét bảo mật tìm thấy **thông tin cấu hình nhạy cảm** qua đó.

### 1.2 Vận hành Spring Boot trên production là gì

Ở đây gồm ba mảng liên quan chặt với nhau:

- **Khởi động**: thời gian từ lúc chạy `java -jar` tới lúc service sẵn sàng nhận request. Quyết định tốc độ deploy, scale và phục hồi.
- **Connection pool**: **HikariCP**, pool mặc định của Spring Boot, giữ một số connection database mở sẵn và cho mượn. Quyết định số câu lệnh database chạy đồng thời và hành vi khi quá tải.
- **Khả năng quan sát**: **Actuator** (health, metric, thông tin nội bộ), **Micrometer** (metric), **Micrometer Tracing** (tracing). Quyết định bạn có biết điều gì đang xảy ra không.

Hình dung một nhà hàng. Khởi động là thời gian mở cửa: dọn bàn, bật bếp, kiểm tra nguyên liệu. Connection pool là số bếp nấu: thêm bếp không giúp gì nếu chỉ có hai đầu bếp (CPU database), mà còn làm họ chạy qua lại nhiều hơn. Actuator là bảng điều khiển của quản lý: phải có, nhưng không được treo ra ngoài cửa sổ cho khách xem. Phép so sánh dừng ở chỗ: 20 nhà hàng (pod) dùng chung một "kho" (database) với số cửa giới hạn.

```text
 20 pod x HikariCP(pool N) ----> PostgreSQL (max_connections = 100 mặc định)
   |                                   |
 Actuator /health/readiness  <-- Kubernetes probe
 Micrometer metrics ----------> Prometheus / Grafana
 Tracing ---------------------> Tempo / Jaeger
```

### 1.3 Dùng để làm gì

- **Deploy và autoscale nhanh**: pod mới sẵn sàng trong vài giây thay vì cả phút.
- **Chịu tải ổn định**: pool vừa đủ, lỗi nhanh khi quá tải thay vì treo dây chuyền.
- **Chẩn đoán sự cố**: metric pool, metric HTTP, trace từng request.
- **Tự phục hồi đúng cách**: readiness/liveness probe phản ánh đúng trạng thái.

### 1.4 Vì sao cần làm có chủ đích (và các lựa chọn)

| Vấn đề | Cách "dễ" nhưng sai | Cách đúng |
|---|---|---|
| Khởi động chậm | Tăng `initialDelaySeconds` của probe | Đo xem thời gian đi đâu, dùng startup probe, CDS/AOT |
| Cạn connection | Tăng pool | Tìm ai đang giữ connection lâu, giảm thời gian giữ, tính pool theo tổng của mọi pod |
| Thiếu quan sát | Bật mọi endpoint Actuator ra ngoài | Chỉ phơi `health` công khai, phần còn lại qua cổng quản trị nội bộ |

**Khi nào không cần tối ưu khởi động:** service ít khi deploy, không autoscale, và thời gian khởi động hiện tại nằm trong ngân sách của startup probe.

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

**Mô hình tư duy:** mỗi request cần **một connection trong một khoảng thời gian**. Số connection cần = **số request mỗi giây × thời gian giữ connection trung bình** (Little's Law). Muốn chịu nhiều tải hơn với cùng database, giảm **thời gian giữ**, không phải tăng số connection.

## 3. Cơ chế hoạt động

Mục này giải thích ba cơ chế: thời gian khởi động, cách HikariCP cho mượn connection, và vì sao pool cạn.

### 3.1 Thời gian khởi động đi đâu

Từ `java -jar` tới khi sẵn sàng:

1. **Khởi động JVM và nạp class**: hàng chục nghìn class của Spring, Hibernate, Jackson, thư viện. Chạy bằng interpreter, chưa có JIT.
2. **Chuẩn bị Environment**: đọc cấu hình, profile.
3. **Context refresh**: component scan, đánh giá điều kiện auto-configuration, tạo bean, tiêm phụ thuộc, tạo proxy. Hibernate dựng metamodel cho mọi entity; Flyway/Liquibase chạy migration nếu có.
4. **Kết nối bên ngoài**: HikariCP mở connection đầu tiên, client Kafka/Redis kết nối.
5. **Code của bạn**: `@PostConstruct`, `ApplicationRunner`, nạp cache.
6. **Server nhúng nhận traffic**; readiness chuyển sang `UP`.

Spring Boot in tổng thời gian khi khởi động xong: `Started OrderServiceApplication in 58.2 seconds (process running for 61.0)`. Để biết **bước nào** chậm, dùng `ApplicationStartup` (mục 4.1). Với ShopNow, kết quả đo cho thấy: 18 giây nạp cache sản phẩm trong `@PostConstruct`, 12 giây Flyway kiểm tra migration, 9 giây Hibernate với hơn 300 entity (số liệu minh hoạ).

### 3.2 Các cách tăng tốc khởi động

| Kỹ thuật | Cơ chế | Mức cải thiện | Cái giá |
|---|---|---|---|
| Bỏ việc nặng khỏi khởi động | Nạp cache sau khi sẵn sàng, migration chạy job riêng | Thường lớn nhất | Thay đổi thiết kế |
| Lazy initialization | Bean chỉ tạo khi dùng lần đầu | Vừa | Lỗi cấu hình lộ ra ở request đầu; request đầu chậm |
| **CDS** (Spring Boot 3.3+) | Lưu sẵn dữ liệu class đã nạp | Thường đáng kể, không đổi code | Thêm bước build tạo file archive |
| Spring AOT trên JVM | Sinh sẵn cấu hình bean lúc build | Vừa | Hạn chế với cấu hình động (`@Profile`, điều kiện lúc chạy) |
| GraalVM native image | Biên dịch trước ra mã máy | Rất lớn (khởi động vài chục ms) | Build lâu, hạn chế reflection, hiệu năng đỉnh thường thấp hơn JIT |

JDK 24 trở lên còn có **AOT cache** (JEP 483) mở rộng ý tưởng của CDS: lưu cả class đã nạp và liên kết sẵn.

### 3.3 HikariCP cho mượn connection thế nào

1. Lúc khởi động, pool mở connection tới `minimumIdle` (mặc định bằng `maximumPoolSize`, tức pool cố định).
2. Khi transaction bắt đầu, Spring **mượn** một connection. Có connection rảnh: lấy ngay (micro giây).
3. Không có connection rảnh và chưa đạt `maximumPoolSize`: mở connection mới.
4. Đã đạt tối đa: request **chờ** tối đa `connectionTimeout` (mặc định 30 giây). Có connection được trả trong lúc chờ thì lấy; hết hạn thì ném `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
5. Transaction kết thúc, connection được **trả** về pool (không đóng).
6. Connection quá `maxLifetime` bị đóng và thay mới khi rảnh, tránh bị database hoặc proxy mạng cắt ngang.

### 3.4 Vì sao pool lớn hơn không nhanh hơn

Database có giới hạn vật lý: số nhân CPU, băng thông disk, khoá. Khi số câu lệnh chạy đồng thời vượt quá khả năng đó:

- Các tiến trình database tranh CPU, chuyển ngữ cảnh liên tục.
- Tranh chấp khoá và bộ đệm tăng; câu lệnh nào cũng chậm đi.
- PostgreSQL dùng **một tiến trình cho mỗi connection**; vài trăm connection tốn bộ nhớ đáng kể và có giới hạn `max_connections` (mặc định 100).

Tài liệu HikariCP gợi ý điểm khởi đầu `connections ≈ (số nhân CPU của database × 2) + số ổ đĩa hiệu dụng`, để đo và chỉnh tiếp. Điều quan trọng hơn là **tổng của mọi pod**: 20 pod × 10 connection = 200 connection, đã vượt `max_connections = 100` mặc định. Pool phải được tính từ phía database xuống, chia cho số pod tối đa (kể cả khi autoscale và khi deploy rolling có pod cũ lẫn mới cùng chạy).

### 3.5 Vì sao pool cạn

Pool cạn khi **thời gian giữ connection** tăng, không phải khi database "yếu". Các nguyên nhân thường gặp:

1. **Gọi hệ thống ngoài trong transaction**: HTTP 10 giây giữ connection 10 giây.
2. **Open Session in View**: connection có thể bị giữ suốt request, gồm cả render JSON.
3. **Câu lệnh chậm hoặc chờ khoá**: một `UPDATE` chờ khoá dòng do transaction khác giữ.
4. **`REQUIRES_NEW` lồng nhau**: mỗi request cần hai connection cùng lúc.
5. **Rò connection**: code tự lấy connection từ `DataSource` mà không đóng (hiếm trong code Spring thuần, hay gặp với thư viện cũ hoặc JDBC thủ công).
6. **Tải tăng vượt Little's Law**: 500 request/giây × 40 ms giữ connection = 20 connection cần thiết, pool chỉ có 10.

### 3.6 Liveness và readiness: hai câu hỏi khác nhau

Kubernetes hỏi ứng dụng hai câu riêng biệt, và trả lời nhầm là nguồn của nhiều sự cố dây chuyền:

| Probe | Câu hỏi | Trả lời "không" thì Kubernetes | Trạng thái trong Spring Boot |
|---|---|---|---|
| **Liveness** | Tiến trình còn hoạt động được không? | **Khởi động lại** container | `LivenessState.CORRECT` / `BROKEN` |
| **Readiness** | Có nên gửi traffic tới không? | **Ngừng gửi** traffic, không khởi động lại | `ReadinessState.ACCEPTING_TRAFFIC` / `REFUSING_TRAFFIC` |

Cơ chế trong Spring Boot (rút gọn):

1. Ứng dụng giữ hai trạng thái trên trong bean `ApplicationAvailability`. Readiness chuyển sang `ACCEPTING_TRAFFIC` chỉ sau `ApplicationReadyEvent` (mọi runner đã chạy xong), và về `REFUSING_TRAFFIC` ngay khi bắt đầu tắt.
2. `/actuator/health/liveness` và `/actuator/health/readiness` là hai **nhóm health** riêng; mặc định mỗi nhóm chỉ gồm trạng thái tương ứng, **không** gồm database, Redis hay dịch vụ ngoài. Boot tự bật hai endpoint này khi phát hiện đang chạy trên Kubernetes.
3. Code có thể tự đổi trạng thái bằng cách phát sự kiện `AvailabilityChangeEvent`, ví dụ báo `REFUSING_TRAFFIC` trong lúc nạp lại cache lớn.

Vì sao **không** đưa database vào liveness: database chập chờn 30 giây làm liveness của **mọi** pod thất bại, Kubernetes khởi động lại tất cả cùng lúc; các pod mới lại khởi động chậm, cùng mở connection, cùng nạp cache, và database vừa hồi phục lại bị dội. Khởi động lại không chữa được lỗi của database. Liveness chỉ nên phản ánh lỗi mà khởi động lại **sửa được** (deadlock nội bộ, trạng thái hỏng). Đưa database vào readiness thì hợp lý hơn, nhưng cũng cân nhắc: mọi pod cùng rút khỏi traffic thì người dùng nhận lỗi từ load balancer thay vì một thông báo lỗi có kiểm soát từ ứng dụng.

### 3.7 Metric và trace đi từ request tới dashboard

Spring Boot 3 dùng **Observation API** của Micrometer: mỗi request HTTP, mỗi lời gọi `RestClient`, mỗi truy vấn qua `JdbcClient`... tạo một *observation*. Từ một observation, các handler sinh ra đồng thời:

1. **Metric**: timer `http.server.requests` với các tag `method`, `uri`, `status`, `outcome`, `exception`. Tag `uri` là **mẫu đường dẫn** (`/orders/{id}`), không phải đường dẫn thật (`/orders/5001`); nếu là đường dẫn thật, mỗi mã đơn thành một chuỗi metric riêng và hệ thống giám sát bùng nổ (*cardinality explosion*). Request không khớp handler nào được gom vào `uri="UNKNOWN"` cũng vì lý do này.
2. **Span** cho tracing phân tán: trace id được truyền sang dịch vụ khác qua header `traceparent` (chuẩn W3C), nên một request đặt hàng đi qua 5 dịch vụ xem được thành một cây thời gian duy nhất.
3. **Liên kết log**: khi có tracing, Boot (từ 3.2) thêm `traceId` và `spanId` vào mỗi dòng log, nên từ một span chậm tìm được đúng các dòng log của request đó.

Hai lựa chọn cấu hình quyết định giá trị của dữ liệu này:

- **Percentile**: Micrometer mặc định chỉ ghi số lần và tổng thời gian; muốn tính p99 trên Prometheus cần bật **histogram** cho metric đó (mục 4.7). Percentile tính sẵn trong ứng dụng (`percentiles: 0.99`) không cộng gộp được giữa các pod.
- **Tỉ lệ lấy mẫu trace**: ghi 100% trace tốn băng thông và lưu trữ; lấy mẫu 10% đủ cho thống kê nhưng có thể bỏ sót đúng request lỗi cần xem. Nhiều hệ thống kết hợp lấy mẫu thấp với lấy mẫu theo đuôi (*tail sampling*) ở collector, giữ lại mọi trace lỗi hoặc chậm.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây xử lý bốn sự cố của ShopNow.

### 4.1 Đo thời gian khởi động theo từng bước

Bật bộ ghi các bước khởi động và xem qua Actuator:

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

Mỗi phần tử là một bước kèm thời lượng (dạng ISO-8601, ví dụ `PT18.2S`) và tag cho biết bean nào. Lọc các bước dài nhất sẽ thấy, ví dụ `spring.beans.instantiate` của bean `productCatalog` (nạp cache) hay `spring.data.repository.init`. Endpoint `startup` cần được phơi (mục 4.5).

### 4.2 Tăng tốc khởi động

Bước 1, bỏ việc nặng khỏi khởi động: nạp cache sau `ApplicationReadyEvent` (hoặc nạp dần), chạy migration trong một Kubernetes Job trước khi deploy thay vì trong mọi pod. Bước 2, dùng **startup probe** để Kubernetes không áp liveness trong lúc khởi động:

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

Bước 3, bật CDS (Spring Boot 3.3+): giải nén jar, chạy một lần "huấn luyện" để tạo archive, rồi chạy với archive.

```bash
java -Djarmode=tools -jar order-service.jar extract --destination app
java -XX:ArchiveClassesAtExit=app/app.jsa -Dspring.context.exit=onRefresh -jar app/order-service.jar
java -XX:SharedArchiveFile=app/app.jsa -jar app/order-service.jar
```

Lệnh thứ hai khởi động ứng dụng tới hết context refresh rồi thoát (không nhận traffic), ghi lại class đã nạp. Các bước này thường đặt trong Dockerfile để image có sẵn archive.

### 4.3 Cấu hình HikariCP

Đoạn cấu hình dưới đây cho 20 pod dùng chung PostgreSQL có `max_connections = 300`, chừa connection cho công cụ quản trị, job và lúc deploy rolling:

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

`connection-timeout` ngắn biến "treo dây chuyền 30 giây" thành "lỗi nhanh 2 giây" có thể retry hoặc trả 503, giải phóng thread và bảo vệ phần còn lại của hệ thống. `leak-detection-threshold` không sửa gì, nhưng in stack trace của **nơi mượn** connection quá lâu, chỉ thẳng vào code gây vấn đề.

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

`state = 'idle in transaction'` với `tx_age` lớn: ứng dụng mở transaction rồi làm việc khác (gọi HTTP). `wait_event_type = 'Lock'`: câu lệnh chờ khoá do transaction khác giữ.

5. **Sửa theo nguyên nhân**: tách lời gọi ngoài khỏi transaction, tắt OSIV, tối ưu câu lệnh chậm, sửa thứ tự khoá; chỉ tăng pool khi phép tính Little's Law cho thấy thật sự thiếu và database còn dư sức.

### 4.5 Actuator an toàn

Chỉ phơi những gì cần, và tách endpoint quản trị sang cổng riêng không ra internet:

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

Từ Spring Boot 2.x, mặc định chỉ `health` được phơi qua HTTP; sự cố `/actuator/env` của ShopNow là do ai đó đặt `include: "*"`. Các endpoint nhạy cảm (`env`, `configprops`, `heapdump`, `threaddump`, `loggers`) chỉ bật khi cần, trên cổng quản trị, có xác thực. Liveness **không** nên phụ thuộc database: database chậm mà liveness lỗi thì Kubernetes khởi động lại mọi pod cùng lúc, làm sự cố tệ hơn; database nên nằm trong readiness (nếu có) để pod tạm ngừng nhận traffic.

Graceful shutdown giúp không cắt ngang request khi deploy: đặt `server.shutdown=graceful` (mặc định bật từ Spring Boot 3.4) và `spring.lifecycle.timeout-per-shutdown-phase` phù hợp.

### 4.6 Cấu hình probe cho Kubernetes

Cấu hình dưới đây áp dụng mục 3.6 cho order service, kèm startup probe vì service khởi động mất khoảng 20 giây sau tối ưu:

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

1. **`startupProbe`** tắt liveness trong lúc khởi động. Thiếu nó, liveness với `initialDelaySeconds` ngắn giết pod trước khi khởi động xong; đặt `initialDelaySeconds` dài thì pod chết thật cũng phải chờ lâu mới bị phát hiện.
2. **`db` chỉ ở readiness** (mục 3.6). Health check của database chạy một câu kiểm tra ngắn qua pool; nếu pool đang cạn, readiness cũng thất bại, đúng ý nghĩa "đừng gửi thêm traffic".
3. **Probe gọi cổng quản trị 8081**, tách khỏi traffic người dùng; probe vẫn trả lời khi cổng 8080 quá tải.
4. Kiểm chứng: trên staging, chặn kết nối tới database 60 giây. Kết quả đúng: mọi pod chuyển `NotReady` (không còn traffic), **không** pod nào bị khởi động lại (`kubectl get pods` cột RESTARTS không đổi), và khi database trở lại, các pod tự `Ready` trong vài giây.

### 4.7 Metric độ trễ dùng được cho cảnh báo

Mục tiêu của ShopNow: p99 của API đặt hàng dưới 300 ms. Để tính p99 trên toàn bộ các pod, bật histogram cho metric request và gắn tag chung:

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

1. **Histogram thay vì percentile tính sẵn** để gộp được nhiều pod (mục 3.7).
2. **Bucket SLO** đặt đúng ngưỡng 300 ms làm phép tính "tỉ lệ đạt" chính xác, không phụ thuộc nội suy giữa các bucket mặc định.
3. **Chỉ bật histogram cho metric cần** (mỗi bucket là một chuỗi metric riêng nhân với số giá trị tag); bật cho mọi metric làm chi phí lưu trữ tăng mạnh.
4. Cảnh báo dựa trên **tỉ lệ đạt SLO** trong 5–30 phút ổn định hơn cảnh báo dựa trên p99 tức thời, vốn dao động mạnh khi lưu lượng thấp.

## 5. Bẫy thường gặp và sự cố

Mỗi bẫy dưới đây từng gây sự cố toàn hệ thống.

### 5.1 Tăng pool để chữa cạn pool

- **Triệu chứng:** cạn pool lặp lại, database chậm hơn, hoặc lỗi `too many connections` khi deploy.
- **Nguyên nhân:** nguyên nhân thật là thời gian giữ connection dài; tổng pool của mọi pod vượt khả năng database.
- **Cách sửa:** tìm và giảm thời gian giữ; tính pool từ `max_connections` chia cho số pod tối đa.

### 5.2 Liveness phụ thuộc database

- **Triệu chứng:** database chậm vài giây, mọi pod bị khởi động lại cùng lúc, hệ thống sập hẳn.
- **Nguyên nhân:** health check database nằm trong liveness.
- **Cách sửa:** liveness chỉ phản ánh tiến trình còn sống; dùng health group readiness cho phụ thuộc bên ngoài.

### 5.3 Lazy initialization che lỗi

- **Triệu chứng:** deploy "thành công", request đầu tiên vào một tính năng lỗi cấu hình.
- **Nguyên nhân:** bean lỗi chỉ được tạo khi dùng lần đầu.
- **Cách sửa:** dùng lazy init có chọn lọc; giữ test khởi động đầy đủ context trong CI.

### 5.4 Migration chạy trong mọi pod

- **Triệu chứng:** khởi động chậm, các pod chờ khoá migration của nhau; migration lỗi giữa chừng khi pod bị giết.
- **Nguyên nhân:** Flyway/Liquibase chạy khi khởi động ứng dụng ở 20 pod.
- **Cách sửa:** chạy migration bằng Job riêng trước khi rollout; trong ứng dụng chỉ kiểm tra (hoặc tắt).

:::pitfall Phơi Actuator ra internet
`management.endpoints.web.exposure.include: "*"` trên cổng ứng dụng biến `env`, `heapdump`, `threaddump` thành nơi lộ cấu hình, dữ liệu trong bộ nhớ và cấu trúc hệ thống. `heapdump` chứa mọi thứ trong heap, kể cả token và dữ liệu khách hàng. Tách cổng quản trị, chỉ phơi những gì cần, và đặt sau xác thực.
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

Khi số pod rất lớn hoặc autoscale mạnh, cân nhắc đặt **PgBouncer** (connection pooler phía database) để gộp connection của nhiều pod.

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

Micrometer Tracing (Spring Boot 3, thay cho Spring Cloud Sleuth) gắn trace id vào log và xuất trace theo chuẩn OpenTelemetry; trace của một request chậm cho thấy ngay thời gian nằm ở câu SQL, ở chờ connection, hay ở lời gọi HTTP.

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

Ba bài học: (1) database khoẻ nhưng pool cạn nghĩa là **thời gian giữ** connection có vấn đề; (2) `leak-detection-threshold` và `pg_stat_activity` chỉ thẳng vào nguyên nhân; (3) tăng pool sẽ chỉ chuyển sự cố sang database.

## 8. Góc phỏng vấn

Ở cấp Senior+, câu hỏi về Spring Boot production luôn là tình huống, và người phỏng vấn nghe quy trình chẩn đoán của bạn.

:::interview "Request treo vì 'Connection is not available' dưới tải. Bạn làm gì?"
Trả lời theo bước: (1) xác nhận bằng metric HikariCP (active chạm max, pending, timeout) và đối chiếu CPU database; (2) xem thời gian giữ connection (`usage`), bật `leak-detection-threshold` và thread dump để tìm nơi giữ lâu; (3) `pg_stat_activity` tìm `idle in transaction` và chờ khoá; (4) sửa gốc: gọi ngoài ra khỏi transaction, tắt OSIV, tối ưu query, xử lý khoá; (5) giảm nhẹ: `connection-timeout` ngắn, timeout cho HTTP. Nhấn mạnh: tăng pool không phải cách sửa, pool tính theo tổng mọi pod so với `max_connections`. Bị trừ điểm: "tăng pool lên 100".
:::

:::interview "Service Spring Boot khởi động 60 giây. Bạn điều tra và tối ưu thế nào?"
Đo trước bằng `BufferingApplicationStartup` + `/actuator/startup` để biết bước nào chậm. Dời việc nặng ra khỏi khởi động (cache nạp sau khi sẵn sàng, migration chạy Job riêng). Dùng startup probe thay vì nới liveness. Rồi mới tới kỹ thuật nền tảng: CDS (Boot 3.3+), AOT cache (JDK 24+), Spring AOT, native image với trade-off rõ ràng; lazy init có chọn lọc vì nó che lỗi cấu hình. Điểm cộng: nói ảnh hưởng tới autoscale và rolling deploy.
:::

## Key takeaways

- Đo thời gian khởi động theo từng bước trước khi tối ưu; việc nặng (nạp cache, migration) không nên chạy lúc khởi động.
- Dùng startup probe cho giai đoạn khởi động; liveness không phụ thuộc database.
- CDS (Boot 3.3+) giảm thời gian khởi động mà không đổi code; native image cho khởi động cực nhanh với nhiều trade-off.
- Pool cạn thường do thời gian giữ connection dài, không phải database yếu; tăng pool không phải cách sửa.
- Tính pool theo tổng của mọi pod so với `max_connections`; đặt `connection-timeout` ngắn để lỗi nhanh.
- Chỉ phơi `health` và metric cần thiết; Actuator nhạy cảm đặt trên cổng quản trị nội bộ có xác thực.
