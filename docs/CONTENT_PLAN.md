# Kế hoạch nội dung InterviewVault

> **Đã duyệt ngày 2026-11-12**, gồm cả 2 chủ đề mới `spring` và `devops`. Trước khi đưa nội dung `spring`/`devops` vào repo cần bổ sung hai topic này vào taxonomy (SPEC, validator, backend, web, mobile).

Tài liệu này liệt kê **chủ đề → bài viết chuyên sâu → hạn mức câu hỏi phỏng vấn** cần viết trước khi lập trình app/web. Bài viết tuân theo [`ARTICLE_WRITING_RULES.md`](ARTICLE_WRITING_RULES.md), định dạng dữ liệu theo [`content/SPEC.md`](../content/SPEC.md).

## 0. Quy ước

**Cấp độ** (ánh xạ `level` trong SPEC sang cấp bậc ứng viên):

| level | Cấp bậc | Câu hỏi kiểm tra |
|---|---|---|
| `basic` | Junior | Định nghĩa, dùng đúng API |
| `intermediate` | Middle | Cơ chế bên trong, khi nào dùng |
| `advanced` | Senior | Trade-off, cấu hình production, debug |
| `expert` | Senior+ / Lead | Phân tích sự cố, thiết kế hệ thống |

**Trạng thái bài viết:**

- ✅ Có sẵn, đã đạt chuẩn ARTICLE_WRITING_RULES (chỉ rà soát).
- ♻️ Có sẵn nhưng **viết lại** (thiếu mục Tổng quan, chỉ ~900–1.400 từ, dưới độ dài tối thiểu).
- 🆕 Viết mới.

**Ưu tiên:** `P1` = đợt đầu (lõi, hay hỏi nhất), `P2` = đợt sau.

**Hạn mức câu hỏi mỗi chủ đề: 25 câu** = 6 Junior + 8 Middle + 7 Senior + 4 Senior+. 60 câu hiện có được giữ lại, rà soát và tính vào hạn mức. Mỗi bài viết liên kết 2–4 câu qua `relatedQuestions`.

**Sơ đồ động (bắt buộc với mọi bài viết mới hoặc viết lại, từ 2026-11-13):**

- Mỗi luồng diễn ra **theo thời gian** giữa nhiều thành phần (request đi qua các tầng, hai transaction xen kẽ, khoá chờ nhau, replication, failover...) phải có sơ đồ động bằng khối ` ```flow ` (cú pháp ở `content/SPEC.md`). Web vẽ thành sequence diagram chạy từng bước có nút Phát/Dừng, bước trước/sau.
- Số lượng tối thiểu: bài `basic` ≥ 1 sơ đồ; `intermediate` ≥ 2; `advanced` và `expert` ≥ 2, trong đó mục Cơ chế hoạt động có ít nhất một sơ đồ.
- Mỗi bước có giải thích sau dấu ` | ` (hiện ở dòng chú thích khi tới bước đó): người đọc chỉ xem sơ đồ cũng hiểu chuyện gì đang xảy ra.
- Giới hạn: ≤ 4 actor, ≤ 12 bước mỗi sơ đồ (dài hơn thì tách); luôn có câu dẫn trước khối và câu giải thích sau khối, như với code.
- Sơ đồ **cấu trúc** (cây, bảng, khối, bố cục bộ nhớ) vẫn dùng ` ```text `; sơ đồ động chỉ dành cho luồng.
- Mobile hiện hiển thị khối ` ```flow ` dưới dạng văn bản; cần làm renderer riêng cho mobile ở một đợt sau.
- Khi lập lộ trình cho một chủ đề, bảng bài viết ghi rõ các sơ đồ động dự kiến của từng bài để duyệt cùng.
- Các bài Java (16) và Spring (12) viết trước ngày này chưa có sơ đồ động; bổ sung ở một đợt rà soát riêng.

**Mục Cơ chế hoạt động và Sử dụng trong thực tế chi tiết hơn (bắt buộc từ 2026-11-13, áp dụng cho bài mới và sửa lại mọi bài đã viết):**

- **Lượng chữ:** mục 3 (Cơ chế hoạt động) và mục 4 (Sử dụng trong thực tế) mỗi mục dài gấp **1,5–2 lần** mức hiện tại. Bài cũ đo theo số từ từng mục trước khi sửa. Bài mới đạt tối thiểu cho **mỗi** mục: `basic` 1.000 từ, `intermediate` 1.300, `advanced` 1.600, `expert` 1.800 (đếm cả code, bảng, sơ đồ trong mục).
- **Cơ chế đầy đủ:** mỗi cơ chế đi trọn từ đầu vào tới đầu ra theo **bước đánh số**; nói rõ cấu trúc dữ liệu và trạng thái bên trong, điều kiện rẽ nhánh (trường hợp thường và trường hợp biên), giá trị mặc định và tham số cấu hình liên quan, khác biệt giữa phiên bản hoặc cài đặt (Java 8 và 21, PostgreSQL và MySQL, Spring Boot 2 và 3...). Mỗi mục con kết thúc bằng **hệ quả thực tế** cho lập trình viên.
- **Sử dụng đầy đủ:** mỗi tình huống có bối cảnh (bài toán ShopNow nào), code chạy được với import/cấu hình cần thiết, giải thích **từng điểm quyết định** trong code (vì sao chọn tham số này, giá trị này), cách kiểm chứng (test, câu lệnh, log, metric cần nhìn), và biến thể khi điều kiện khác đi (tải lớn hơn, phiên bản khác, môi trường khác). Thêm tình huống mới nếu mục hiện chỉ có 1–2 tình huống.
- **Chính xác:** tên API, tham số, giá trị mặc định, phiên bản phải khớp tài liệu chính thức; chỗ nào đơn giản hoá phải ghi "(rút gọn)"; không phóng đại con số; code phải biên dịch/chạy được.
- **Thêm để giải thích, không để lặp:** không chép nội dung mục Bẫy, Trade-off, Vận hành sang mục 3–4. Mở rộng các mục con sẵn có; mục con mới thêm vào **cuối** mục để không đổi số các tham chiếu "mục 3.x", "mục 4.x" đã có.
- **Độ dài thân bài:** giới hạn ở `ARTICLE_WRITING_RULES.md` mục 8 được nới thêm đúng phần tăng của mục 3 và 4 (khoảng: `basic` tới 4.000 từ, `intermediate` 5.000, `advanced` 6.500, `expert` 7.500). `readTimeMin` tính lại sau khi sửa.
- **Phạm vi đợt sửa bài cũ:** Database (14), Java (16), Spring (12), Design Pattern (28 bài: 23 pattern và 5 bài tổng hợp; phối hợp với phiên đang làm chủ đề này, không sửa khi phiên đó đang ghi). 8 bài seed của các chủ đề chưa lên lộ trình (aws, elasticsearch, kafka, redis ×2, security, solid-clean, system-design) không theo khung chuẩn; sẽ viết lại toàn bộ khi tới lộ trình chủ đề đó.
- **Kết quả đợt sửa (2026-11-13):** đã mở rộng mục 3 và 4 của 70 bài (Database 14, Java 16, Spring 12, Design Pattern 28) và deploy lên web. Tổng số từ mục 3: 42.700 → 90.600 (×2,1); mục 4: 36.800 → 74.700 (×2,0). Từng bài nằm trong khoảng ×1,5–3; một số bài nền tảng ngắn vượt ×2 vì phần cũ quá mỏng. Nội dung thêm vào gồm mục con 3.x, 4.x mới đặt ở cuối mỗi mục, đoạn chi tiết chèn sau phần cũ, kèm code, bảng, cách kiểm chứng; `readTimeMin` đã tính lại. Chưa làm: bổ sung sơ đồ động cho các bài Java, Spring.

---

## 1. Java (`java`) — 9 bài

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Java core cho phỏng vấn: `equals`/`hashCode`, immutability, String pool, exception | basic | 🆕 | P1 |
| 2 | Java hiện đại 17→21: record, sealed class, pattern matching, switch expression | basic | 🆕 | P2 |
| 3 | Collections bên trong: `ArrayList`, `HashMap` (treeify), `ConcurrentHashMap` | intermediate | 🆕 | P1 |
| 4 | Bộ nhớ JVM: heap, stack, metaspace, class loading và các loại `OutOfMemoryError` | intermediate | 🆕 | P1 |
| 5 | Concurrency toolkit: `ExecutorService`, `CompletableFuture`, lock, `Atomic*` | intermediate | 🆕 | P1 |
| 6 | Java Memory Model: happens-before, `volatile`, `synchronized`, double-checked locking | advanced | 🆕 | P1 |
| 7 | JVM GC: G1 vs ZGC | advanced | ♻️ | P1 |
| 8 | Virtual thread trong Java 21 | expert | ✅ | — |
| 9 | Chẩn đoán JVM production: thread dump, heap dump, JFR, CPU 100%, memory leak | expert | 🆕 | P2 |

Câu hỏi bao phủ: OOP, Collections, Concurrency/JMM, JVM & GC, Java 17/21, chẩn đoán.

## 2. Spring (`spring`) — 7 bài · **đề xuất chủ đề mới**

Spring là phần hỏi nhiều nhất trong phỏng vấn Java backend nhưng SPEC hiện chỉ để là subtopic của `java`. Đề xuất tách thành chủ đề riêng (cần sửa taxonomy ở SPEC, validator, backend, web, mobile).

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Spring IoC container: bean, scope, lifecycle, dependency injection | basic | 🆕 | P1 |
| 2 | Spring Boot auto-configuration hoạt động thế nào (starter, `@Conditional`, properties) | intermediate | 🆕 | P1 |
| 3 | `@Transactional` từ A–Z: proxy, propagation, rollback rule, self-invocation | advanced | 🆕 | P1 |
| 4 | Spring Data JPA & Hibernate: persistence context, dirty checking, N+1, fetch strategy | advanced | 🆕 | P1 |
| 5 | Spring MVC vs WebFlux vs MVC + virtual thread: chọn mô hình nào | advanced | 🆕 | P2 |
| 6 | Kiểm thử Spring Boot: slice test, `@MockBean`, Testcontainers | intermediate | 🆕 | P2 |
| 7 | Hiệu năng Spring Boot production: startup, HikariCP, Actuator, GraalVM native | expert | 🆕 | P2 |

> Nếu không tách chủ đề: gộp bài 1–4 vào `java`, bỏ bài 5–7 hoặc để P2.

## 3. Design Pattern (`design-pattern`) — 6 bài

> Lộ trình hiện hành: **mục 17.6** (mỗi pattern một bài, 28 bài, 61 câu hỏi, viết xong 2026-11-13); bảng dưới là bản ban đầu.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Creational pattern: Singleton, Factory Method, Abstract Factory, Builder | basic | 🆕 | P1 |
| 2 | Structural pattern: Adapter, Decorator, Proxy, Facade, Composite | intermediate | 🆕 | P1 |
| 3 | Behavioral pattern: Strategy, Observer, Template Method, Command, State | intermediate | 🆕 | P1 |
| 4 | Design pattern trong Spring: Proxy, Strategy, Template Method | intermediate | ♻️ | P1 |
| 5 | Refactor bằng pattern: thay `if-else` bằng Strategy/State, khi pattern thành over-engineering | advanced | 🆕 | P2 |
| 6 | Thiết kế mở rộng được: Chain of Responsibility, plugin, event-driven trong một service | expert | 🆕 | P2 |

## 4. SOLID & Clean Architecture (`solid-clean`) — 7 bài

> Đã thay bằng lộ trình 11 bài ở mục 19 (viết xong và deploy web 2026-11-13). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | SOLID qua ví dụ Java: mỗi nguyên lý một vi phạm và cách sửa | basic | 🆕 | P1 |
| 2 | Clean Code và code smell: đặt tên, hàm, refactoring an toàn | basic | 🆕 | P2 |
| 3 | DIP, Dependency Injection và IoC: ba khái niệm hay bị nhầm | intermediate | 🆕 | P1 |
| 4 | Hexagonal Architecture với Spring Boot | advanced | ♻️ | P1 |
| 5 | Layered vs Clean vs Modular monolith (Spring Modulith): chọn kiến trúc nào | advanced | 🆕 | P2 |
| 6 | DDD tactical: entity, value object, aggregate, domain event, repository | expert | 🆕 | P1 |
| 7 | DDD strategic: bounded context, context map và cách chia microservice | expert | 🆕 | P2 |

## 5. System Design (`system-design`) — 9 bài

> Đã thay bằng lộ trình 14 bài ở mục 20 (viết xong và deploy web 2026-11-13). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Nền tảng scale: vertical/horizontal, stateless service, load balancer L4/L7 | basic | 🆕 | P1 |
| 2 | Idempotency cho API thanh toán: idempotency key, retry an toàn | intermediate | 🆕 | P1 |
| 3 | CAP, PACELC và các mô hình consistency | advanced | 🆕 | P1 |
| 4 | Saga và Transactional Outbox: giao dịch phân tán trong microservices | advanced | 🆕 | P1 |
| 5 | Resilience: timeout, retry, circuit breaker, bulkhead với Resilience4j | advanced | 🆕 | P1 |
| 6 | Sharding, partitioning và consistent hashing | advanced | 🆕 | P2 |
| 7 | Observability: log, metric, tracing với OpenTelemetry | advanced | 🆕 | P2 |
| 8 | Thiết kế distributed rate limiter | expert | ♻️ | P1 |
| 9 | Case study: hệ thống đặt hàng flash sale (tồn kho, hàng đợi, chống oversell) | expert | 🆕 | P2 |

## 6. Security (`security`) — 8 bài

> Đã thay bằng lộ trình 14 bài ở mục 21 (viết xong và deploy web 2026-11-13). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Lưu mật khẩu an toàn: hashing, salt, pepper, bcrypt/Argon2 | basic | 🆕 | P1 |
| 2 | Authentication vs Authorization: session, token, JWT và thu hồi token | intermediate | 🆕 | P1 |
| 3 | OAuth2 + PKCE | intermediate | ♻️ | P1 |
| 4 | Kiến trúc Spring Security: filter chain, `SecurityContext`, method security | intermediate | 🆕 | P1 |
| 5 | OpenID Connect và SSO: ID token, discovery, logout | advanced | 🆕 | P2 |
| 6 | OWASP cho backend: injection, XSS, CSRF, CORS, SSRF, IDOR | advanced | 🆕 | P1 |
| 7 | Mã hoá và quản lý bí mật: TLS, symmetric/asymmetric, KMS, Vault | advanced | 🆕 | P2 |
| 8 | Bảo mật service-to-service: mTLS, workload identity (SPIFFE), zero trust | expert | 🆕 | P2 |

## 7. Kafka (`kafka`) — 8 bài

> Đã thay bằng lộ trình 15 bài ở mục 22 (viết xong và deploy web 2026-11-13). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Kafka nhập môn: topic, partition, offset, consumer group (và so với RabbitMQ) | basic | 🆕 | P1 |
| 2 | Producer không mất message: `acks`, idempotent producer, batching | intermediate | 🆕 | P1 |
| 3 | Consumer group và rebalancing: eager vs cooperative, static membership | intermediate | 🆕 | P1 |
| 4 | Thứ tự message và chọn partition key | advanced | 🆕 | P2 |
| 5 | Replication, ISR, leader election và KRaft | advanced | 🆕 | P2 |
| 6 | Kafka exactly-once semantics | advanced | ♻️ | P1 |
| 7 | Xử lý lỗi consumer với Spring Kafka: retry, DLT, poison message | advanced | 🆕 | P1 |
| 8 | Vận hành Kafka: consumer lag, tuning throughput/latency, sự cố thường gặp | expert | 🆕 | P2 |

## 8. Redis (`redis`) — 8 bài

> Đã thay bằng lộ trình 16 bài ở mục 23 (viết xong và deploy web 2026-11-14). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Redis data structure và bài toán phù hợp cho từng loại | basic | 🆕 | P1 |
| 2 | Vì sao Redis nhanh: single-threaded event loop, pipelining, Lua script | intermediate | 🆕 | P2 |
| 3 | Caching pattern: cache-aside, write-through, stampede, penetration, avalanche | intermediate | 🆕 | P1 |
| 4 | Persistence: RDB vs AOF và cấu hình theo mức chịu mất dữ liệu | intermediate | 🆕 | P2 |
| 5 | High availability: replication và Redis Sentinel | advanced | 🆕 | P2 |
| 6 | Redis Cluster và hash slots | advanced | ♻️ | P1 |
| 7 | Distributed lock với Redis | expert | ✅ | — |
| 8 | Hot key, big key, eviction policy và sự cố bộ nhớ | expert | 🆕 | P2 |

## 9. Database (`database`) — 9 bài

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Index B-Tree: cách hoạt động, composite index, leftmost prefix | basic | 🆕 | P1 |
| 2 | Transaction và ACID trong PostgreSQL/MySQL | basic | 🆕 | P1 |
| 3 | SQL vs NoSQL: chọn database theo mô hình dữ liệu và truy vấn | intermediate | 🆕 | P2 |
| 4 | Connection pool với HikariCP: sizing, timeout, leak | intermediate | 🆕 | P1 |
| 5 | Isolation level và anomaly | advanced | ♻️ | P1 |
| 6 | MVCC và locking: row lock, gap lock, deadlock, `SELECT … FOR UPDATE` | advanced | 🆕 | P1 |
| 7 | Replication, replication lag và read-your-writes | advanced | 🆕 | P2 |
| 8 | Đọc EXPLAIN ANALYZE trong PostgreSQL | expert | ✅ | — |
| 9 | Partitioning, sharding và migration schema không downtime | expert | 🆕 | P2 |

## 10. Elasticsearch (`elasticsearch`) — 7 bài

> Đã thay bằng lộ trình 15 bài ở mục 24 (viết xong và deploy web 2026-11-14). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Inverted index và mapping: `text` vs `keyword` | basic | 🆕 | P1 |
| 2 | Analyzer: tokenizer, filter, tìm kiếm tiếng Việt và autocomplete | intermediate | 🆕 | P1 |
| 3 | Elasticsearch BM25 và relevance | intermediate | ♻️ | P1 |
| 4 | Query DSL: `bool`, query vs filter context, `function_score` | intermediate | 🆕 | P2 |
| 5 | Shard, replica và sizing cluster; aggregation và deep pagination | advanced | 🆕 | P2 |
| 6 | Đồng bộ database sang Elasticsearch: dual write, CDC (Debezium), outbox | expert | 🆕 | P1 |
| 7 | Vận hành Elasticsearch: indexing throughput, ILM, cluster đỏ/vàng | expert | 🆕 | P2 |

## 11. AWS (`aws`) — 7 bài

> Đã thay bằng lộ trình 15 bài ở mục 25 (viết xong và deploy web 2026-11-14). Bảng dưới giữ làm lịch sử.

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | AWS nền tảng: Region, AZ, shared responsibility, các dịch vụ lõi | basic | 🆕 | P1 |
| 2 | Thiết kế VPC cho microservices | intermediate | ♻️ | P1 |
| 3 | Compute: EC2 vs ECS/Fargate vs EKS vs Lambda | intermediate | 🆕 | P1 |
| 4 | Storage và database: S3, RDS/Aurora, DynamoDB | intermediate | 🆕 | P2 |
| 5 | IAM nâng cao: policy evaluation, role, SCP, permission boundary | advanced | 🆕 | P1 |
| 6 | Messaging: SQS, SNS, EventBridge, Kinesis | advanced | 🆕 | P2 |
| 7 | High availability và DR: multi-AZ, multi-Region, RTO/RPO | expert | 🆕 | P2 |

## 12. DevOps & Cloud-native (`devops`) — 15 bài · **chủ đề mới, đã viết xong (chi tiết ở mục 26)**

| # | Bài viết | level | Trạng thái | Ưu tiên |
|---|---|---|---|---|
| 1 | Docker cho Java developer: image, layer, multi-stage build, JVM trong container | basic | 🆕 | P1 |
| 2 | Kubernetes cho backend: Pod, Deployment, Service, probe, resource limit | intermediate | 🆕 | P1 |
| 3 | CI/CD và chiến lược deploy: rolling, blue-green, canary, feature flag | intermediate | 🆕 | P2 |
| 4 | Graceful shutdown, autoscaling (HPA) và zero-downtime deploy cho Spring Boot | advanced | 🆕 | P2 |
| 5 | Sự cố Kubernetes production: OOMKilled, CrashLoopBackOff, throttling CPU | expert | 🆕 | P2 |

> Danh sách 5 bài ở trên là kế hoạch ban đầu; lộ trình thực tế 15 bài và 36 câu hỏi ở mục 26.

---

## 13. Tổng hợp quy mô

| Chủ đề | Bài | ✅ | ♻️ | 🆕 | P1 | Câu hỏi (có sẵn → mục tiêu) | Trắc nghiệm (mục 27) |
|---|---|---|---|---|---|---|---|
| java | 23 | 1 | 1 | 21 | 23 | 47 (xong, mục 29) | 50 (xong) |
| spring *(mới)* | 28 | 0 | 0 | 28 | 28 | 62 (xong, mục 29) | 50 (xong) |
| design-pattern | 28 | 0 | 1 | 27 | 28 | 61 (xong) | 50 (xong) |
| solid-clean | 11 | 0 | 1 | 10 | 11 | 30 (xong) | 50 (xong) |
| system-design | 42 | 0 | 1 | 41 | 42 | 80 (xong, mục 29) | 50 (xong) |
| security | 14 | 0 | 1 | 13 | 14 | 34 (xong) | 50 (xong) |
| kafka | 24 | 0 | 1 | 23 | 24 | 54 (xong, mục 29) | 50 (xong) |
| redis | 25 | 0 | 2 | 23 | 25 | 56 (xong, mục 29) | 50 (xong) |
| database | 22 | 1 | 1 | 20 | 22 | 50 (xong, mục 29) | 50 (xong) |
| elasticsearch | 15 | 0 | 1 | 14 | 15 | 36 (xong) | 50 (xong) |
| aws | 15 | 0 | 1 | 14 | 15 | 36 (xong) | 50 (xong) |
| devops *(mới)* | 15 | 0 | 0 | 15 | 15 | 36 (xong) | 50 (xong) |
| ai *(mới, mục 28)* | 18 | 0 | 0 | 18 | 18 | 42 | 0 → 50 |
| **Tổng** | **280** | **2** | **11** | **267** | **280** | **624 / 624** | **600 / 650** |

> Cột **Trắc nghiệm**: bộ 50 câu trắc nghiệm mỗi chủ đề (chi tiết ở mục 27). "50 (xong)" = đã viết, nhập vào web và kiểm tra; "0 → 50" = chưa làm. Tổng: số câu đã xong / mục tiêu 12 chủ đề × 50.

## 14. Cách triển khai đề xuất

1. **Làm theo từng chủ đề**, không dàn trải: mỗi chủ đề hoàn thành trọn gói gồm bài P1 + 25 câu hỏi, chạy `validate_content.py`, rồi bạn duyệt trước khi sang chủ đề tiếp theo.
2. Với mỗi chủ đề, trước khi viết sẽ gửi **lộ trình nấc thang** (nền tảng → core → nâng cao → chuyên gia, mỗi bài ghi bài cần đọc trước) và **danh sách câu hỏi** (tiêu đề + level + bài liên kết) để duyệt. Danh sách bài ở các mục 1–12 sẽ được bổ sung các bài nền còn thiếu khi tới lượt chủ đề đó.
3. Thứ tự gợi ý: `java` → `spring` → `database` → `system-design` → `kafka` → `redis` → `security` → `solid-clean` → `design-pattern` → `elasticsearch` → `aws` → `devops`.
4. Đợt P1 (52 bài) xong mới sang P2 (35 bài).

---

## 15. Chi tiết chủ đề Java (đã viết xong 2026-11-12)

> **Hiện trạng:** 16 bài theo 5 nấc (mục 15.0) và 33 câu hỏi đã có trong `content/`; `validate_content.py` không báo lỗi. Các mục 15.1–15.4 là bản 9 bài ban đầu, giữ lại để tham khảo; mục 15.0 là bản đang áp dụng.
>
> Độ dài vượt khuyến nghị: các bài basic dài 2.700–3.100 từ (khuyến nghị 1.500–2.500); `java-collections-internals` khoảng 3.870 từ (khuyến nghị tối đa 3.500).

### 15.0 Lộ trình nấc thang (đã duyệt và viết xong 2026-11-12)

Nguyên tắc: người đọc đi **từng nấc**, nền tảng và core trước, nâng cao sau. Mỗi bài ghi rõ "Nên đọc trước" trong mục 1.5. Bộ 9 bài hiện có thiếu các nấc nền (OOP, kiểu dữ liệu, generics, thread cơ bản, GC cơ bản) nên người đọc bị đưa thẳng vào JMM, G1/ZGC, diagnostics.

Ký hiệu: 🆕 viết mới · ✂️ tách/rút gọn bài có sẵn · ✅ giữ nguyên (chỉ thêm "Nên đọc trước")

**Nấc 1 – Nền tảng ngôn ngữ** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 1.1 | `java-platform-basics` | JDK, JRE, JVM: từ file `.java` tới chương trình chạy (compile, bytecode, JVM, JIT sơ lược, classpath) | basic | 🆕 | — | 26 |
| 1.2 | `java-types-and-values` | Kiểu nguyên thuỷ và tham chiếu, wrapper, autoboxing, Integer cache, pass-by-value | basic | 🆕 | 1.1 | 11, 27 |
| 1.3 | `java-oop-fundamentals` | Class/object, 4 tính chất OOP, overloading/overriding, `static`, `final`, access modifier, interface vs abstract class | basic | 🆕 | 1.2 | 08, 28 |
| 1.4 | `java-core-essentials` | Lớp `Object` và hợp đồng `equals`/`hashCode`/`toString`, `String`, immutability | basic | ✂️ bỏ phần interface và exception | 1.3 | 01, 07 |
| 1.5 | `java-exception-handling` | Cây exception, checked/unchecked, try-with-resources, thiết kế exception nghiệp vụ, rollback trong Spring | basic | 🆕 (tách từ 1.4) | 1.3 | 09, 29 |

**Nấc 2 – Core ngôn ngữ và thư viện** (Junior → Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 2.1 | `java-generics` | Generics, type erasure, wildcard, PECS, raw type | intermediate | 🆕 | 1.3 | 30 |
| 2.2 | `java-collections-internals` | List/Set/Map, HashMap bên trong, ConcurrentHashMap | intermediate | ✅ | 1.4, 2.1 | 02, 10, 12 |
| 2.3 | `java-modern-features` | Lambda, Stream, record, sealed, pattern matching | basic → **intermediate** | ✅ đổi level | 2.2 | 15, 16 |
| 2.4 | `java-thread-basics` | Thread, Runnable, vòng đời và trạng thái thread, `start` vs `run`, `join`, `sleep`, `interrupt`, race condition, `synchronized` cơ bản, `wait`/`notify` | basic | 🆕 | 1.3 | 31, 32 |

**Nấc 3 – Core runtime và concurrency** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 3.1 | `java-concurrency-toolkit` | Thread pool, `CompletableFuture`, lock, deadlock | intermediate | ✅ | 2.4 | 13, 14, 18 |
| 3.2 | `jvm-memory-and-classloading` | Vùng nhớ JVM, class loading, các loại OOM, JVM trong container | intermediate | ✅ (chuyển q-java-11 sang 1.2) | 1.1, 1.2 | 17, 19, 22 |
| 3.3 | `jvm-gc-fundamentals` | GC cơ bản: reachability, GC root, thế hệ Young/Old, minor/major/full GC, stop-the-world, các collector có sẵn | intermediate | 🆕 | 3.2 | 33 |

**Nấc 4 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 4.1 | `java-memory-model` | Happens-before, `volatile`, `synchronized`, Atomic, DCL | advanced | ✅ | 2.4, 3.1 | 03, 04 |
| 4.2 | `jvm-gc-g1-vs-zgc` | G1 vs ZGC, GC log, tuning | advanced | ✅ | 3.3 | 05, 21 |

**Nấc 5 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 5.1 | `java-virtual-threads` | Virtual thread, pinning, giới hạn tải | expert | ✅ | 3.1, 4.1 | 06, 25 |
| 5.2 | `jvm-production-diagnostics` | CPU 100%, memory leak, gai latency | expert | ✅ | 3.2, 4.2 | 20, 23, 24 |

**Câu hỏi mới cho các nấc nền (8 câu):**

| id | Câu hỏi | level | Bài |
|---|---|---|---|
| q-java-26 | JDK, JRE và JVM khác nhau thế nào? Vì sao Java "viết một lần, chạy mọi nơi"? | basic | 1.1 |
| q-java-27 | Kiểu nguyên thuỷ khác wrapper thế nào? Autoboxing có bẫy gì (NPE khi unboxing, so sánh `Integer`)? | basic | 1.2 |
| q-java-28 | Overloading khác overriding thế nào? `static` và `final` ảnh hưởng gì tới kế thừa và đa hình? | basic | 1.3 |
| q-java-29 | Thiết kế exception cho một service Spring: custom exception, `@ControllerAdvice`, khi nào bọc lại và ném tiếp? | intermediate | 1.5 |
| q-java-30 | Generics: type erasure là gì? `List<Object>`, `List<?>`, `List<? extends T>` khác nhau thế nào (PECS)? | intermediate | 2.1 |
| q-java-31 | Tạo thread có những cách nào? `start()` khác `run()` thế nào? Một thread có những trạng thái nào? | basic | 2.4 |
| q-java-32 | `sleep()`, `wait()`, `join()` khác nhau thế nào? Dừng một thread đúng cách bằng `interrupt` ra sao? | intermediate | 2.4 |
| q-java-33 | GC xác định object "chết" thế nào? GC root, Young/Old generation, minor/major/full GC là gì? | intermediate | 3.3 |

**Hạn mức câu hỏi Java sau điều chỉnh:** 33 câu = 10 Junior + 12 Middle + 7 Senior + 4 Senior+ (thay vì 25), để các nấc nền có đủ câu hỏi.

**Thay đổi với bài có sẵn:** `java-core-essentials` bỏ phần interface/abstract class (chuyển sang 1.3) và phần exception (chuyển sang 1.5), về đúng độ dài bài basic; `java-modern-features` đổi level thành `intermediate` (đặt sau Collections và Generics); các bài còn lại thêm dòng "Nên đọc trước" ở mục 1.5.

### 15.1 Slug bài viết

| # | slug | level | Trạng thái |
|---|---|---|---|
| A1 | `java-core-essentials` | basic | 🆕 |
| A2 | `java-modern-features` | basic | 🆕 |
| A3 | `java-collections-internals` | intermediate | 🆕 |
| A4 | `jvm-memory-and-classloading` | intermediate | 🆕 |
| A5 | `java-concurrency-toolkit` | intermediate | 🆕 |
| A6 | `java-memory-model` | advanced | 🆕 |
| A7 | `jvm-gc-g1-vs-zgc` | advanced | ♻️ |
| A8 | `java-virtual-threads` | expert | ✅ |
| A9 | `jvm-production-diagnostics` | expert | 🆕 |

Ví dụ xuyên suốt cho cả chủ đề: **service đặt hàng thương mại điện tử** (`OrderService`, `placeOrder()`, `reserveStock()`), cùng bối cảnh với bài virtual thread hiện có.

### 15.2 Danh sách 25 câu hỏi

Câu q-java-01 → 06 giữ nguyên id (không đánh số lại để không làm hỏng tiến độ học đã lưu), chỉ rà soát nội dung và gắn bài viết. ⭐ = `frequent: true` (hay gặp).

**Junior (`basic`) – 6 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-java-01 | `==`, `equals()` và `hashCode()` khác nhau thế nào? Khi nào phải override cả hai? ⭐ | A1 |
| q-java-07 | Vì sao `String` immutable? String pool là gì? `StringBuilder` khác `StringBuffer` ra sao? ⭐ | A1 |
| q-java-08 | Interface và abstract class khác nhau thế nào từ Java 8 (default/static method)? Khi nào chọn cái nào? ⭐ | A1 |
| q-java-09 | Checked và unchecked exception khác nhau thế nào? `try-with-resources` giải quyết vấn đề gì? | A1 |
| q-java-10 | `ArrayList`, `LinkedList`, `HashSet`, `TreeMap`…: chọn collection nào cho bài toán nào? ⭐ | A3 |
| q-java-11 | Stack và heap chứa những gì? Vì sao nói Java luôn pass-by-value? | A4 |

**Middle (`intermediate`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-java-02 | HashMap hoạt động thế nào trong Java 8+? Khi nào bucket chuyển sang cây đỏ-đen? ⭐ | A3 |
| q-java-03 | `volatile`, `synchronized` và `Atomic*` khác nhau thế nào? Khi nào dùng cái nào? | A6 |
| q-java-12 | `ConcurrentHashMap` khác `Hashtable` và `Collections.synchronizedMap` thế nào? Fail-fast và fail-safe iterator là gì? ⭐ | A3 |
| q-java-13 | Các tham số của `ThreadPoolExecutor` (core, max, queue, rejection policy). Vì sao không nên dùng bừa `Executors.newCachedThreadPool()`? ⭐ | A5 |
| q-java-14 | `CompletableFuture`: `thenApply` khác `thenCompose` thế nào, xử lý exception và chọn executor ra sao? | A5 |
| q-java-15 | Stream API: lazy evaluation, intermediate và terminal operation; khi nào dùng `parallelStream()`? | A2 |
| q-java-16 | Record, sealed class và pattern matching (Java 17/21) giải quyết vấn đề gì? | A2 |
| q-java-17 | Class loading và parent delegation model. `ClassNotFoundException` khác `NoClassDefFoundError` thế nào? | A4 |

**Senior (`advanced`) – 7 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-java-04 | Java Memory Model: happens-before là gì và vì sao Double-Checked Locking cần `volatile`? ⭐ | A6 |
| q-java-05 | So sánh G1 và ZGC: chọn bộ thu gom nào cho dịch vụ cần độ trễ thấp? ⭐ | A7 |
| q-java-18 | Deadlock xảy ra khi nào, phát hiện và phòng tránh ra sao? `ReentrantLock` hơn `synchronized` ở điểm gì? ⭐ | A5 |
| q-java-19 | Các loại `OutOfMemoryError` (Java heap, Metaspace, Direct buffer, unable to create native thread): nguyên nhân và cách xử lý? | A4 |
| q-java-20 | Java có memory leak không? Kể các nguồn leak hay gặp (`ThreadLocal`, cache không giới hạn, listener) và cách tìm ra. ⭐ | A9 |
| q-java-21 | Tuning GC cho service: kích thước heap, `-Xms`/`-Xmx`, `MaxGCPauseMillis`, đọc GC log thế nào? | A7 |
| q-java-22 | Chạy JVM trong container: `MaxRAMPercentage`, giới hạn CPU, vì sao pod bị OOMKilled dù heap chưa đầy? | A4 |

**Senior+ (`expert`) – 4 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-java-06 | Virtual thread (Java 21) khác platform thread thế nào? Khi nào dùng và có bẫy gì? ⭐ | A8 |
| q-java-23 | Service Java bị CPU 100% trên production: bạn điều tra từng bước thế nào (thread dump, async-profiler, JFR)? ⭐ | A9 |
| q-java-24 | Độ trễ p99 tăng đột biến theo chu kỳ: chứng minh có phải do GC/safepoint không và xử lý ra sao? | A9 |
| q-java-25 | Gọi song song 10.000 API bên ngoài mỗi phút: chọn virtual thread, thread pool hay reactive? Giới hạn tải và timeout thế nào? | A8 |

### 15.3 Độ phủ câu hỏi theo bài

| Bài | Câu hỏi liên kết |
|---|---|
| A1 `java-core-essentials` | q-java-01, 07, 08, 09 |
| A2 `java-modern-features` | q-java-15, 16 |
| A3 `java-collections-internals` | q-java-02, 10, 12 |
| A4 `jvm-memory-and-classloading` | q-java-11, 17, 19, 22 |
| A5 `java-concurrency-toolkit` | q-java-13, 14, 18 |
| A6 `java-memory-model` | q-java-03, 04 |
| A7 `jvm-gc-g1-vs-zgc` | q-java-05, 21 |
| A8 `java-virtual-threads` | q-java-06, 25 |
| A9 `jvm-production-diagnostics` | q-java-20, 23, 24 |

### 15.4 Thứ tự thực hiện

1. Viết lại A7 và viết mới các bài P1 còn lại: A1, A3, A4, A5, A6.
2. Viết 19 câu hỏi mới, rà soát 6 câu cũ và cập nhật trường `article`.
3. Chạy `python3 content/tools/validate_content.py`, gửi bạn duyệt.
4. Đợt P2 của Java: A2, A9.

---

## 16. Chi tiết chủ đề Spring (đã duyệt và viết xong 2026-11-12)

> **Hiện trạng:** 22 bài và 50 câu hỏi đã có trong `content/` (12 bài, 30 câu đợt đầu; thêm 10 bài, 20 câu ngày 2026-11-22, xem mục 16.4); chủ đề `spring` đã thêm vào backend, web, mobile, validator và SPEC. Một số bài ngắn hơn mức tối thiểu khuyến nghị: `spring-boot-autoconfiguration` (~2.340 từ, intermediate), ba bài advanced (~3.230–3.340 từ, khuyến nghị từ 3.500), `spring-boot-production` (~3.900 từ, expert, khuyến nghị từ 4.000).

### 16.0 Việc kỹ thuật trước khi viết

`spring` là chủ đề mới, cần thêm vào taxonomy (không cần migration DB vì cột `topic` là `varchar`):

| Nơi | Thay đổi |
|---|---|
| `backend/.../domain/Topic.java` | Thêm `SPRING("spring", "Spring")` |
| `web/src/api/types.ts`, `web/src/lib/labels.ts` | Thêm slug `spring`, tên "Spring", mô tả "IoC, Boot, MVC, JPA, @Transactional, testing" |
| `mobile/src/...` | Chạy `scripts/sync-shared.sh` sau khi sửa web |
| `content/tools/validate_content.py`, `content/SPEC.md` | Thêm `spring` vào `TOPICS` và bảng chủ đề |
| Docker | Build lại image `backend` và `web` |

### 16.1 Lộ trình nấc thang (12 bài)

**Nấc 1 – Nền tảng Spring** (Junior)

| # | slug | Nội dung | level | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|
| 1.1 | `spring-ioc-di` | IoC container và Dependency Injection: vì sao cần, `ApplicationContext`, bean, `@Component`/`@Bean`/`@Configuration`, constructor injection, `@Primary`/`@Qualifier` | basic | Java: OOP | 01, 02, 03 |
| 1.2 | `spring-bean-scope-lifecycle` | Bean scope (singleton, prototype, request, session), vòng đời bean, `@PostConstruct`/`@PreDestroy`, bean singleton và thread-safety | basic | 1.1, Java: Thread cơ bản | 04, 05 |
| 1.3 | `spring-boot-basics` | Spring Boot là gì: starter, auto-configuration ở mức khái niệm, `application.yml`, profile, thứ tự ưu tiên cấu hình, server nhúng, file jar chạy được | basic | 1.1 | 06, 07 |
| 1.4 | `spring-mvc-rest-basics` | Xây REST API: luồng `DispatcherServlet`, `@RestController`, mapping, `@RequestBody`/`@PathVariable`, `@Valid`, mã HTTP, xử lý lỗi | basic | 1.3, Java: Exception | 08, 09 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|
| 2.1 | `spring-data-jpa-basics` | JPA/Hibernate cơ bản: entity, repository, persistence context, trạng thái entity, dirty checking, flush, `save()` làm gì | intermediate | 1.3, Java: `Object` và `equals`/`hashCode` | 10, 11 |
| 2.2 | `spring-aop-proxy` | AOP và proxy: JDK dynamic proxy vs CGLIB, aspect/pointcut/advice, vì sao self-invocation bỏ qua proxy (`@Transactional`, `@Async`, `@Cacheable`) | intermediate | 1.1, Java: OOP | 12, 13 |
| 2.3 | `spring-boot-autoconfiguration` | Auto-configuration hoạt động thế nào: `@Conditional...`, `AutoConfiguration.imports`, báo cáo điều kiện, ghi đè bean, viết starter riêng | intermediate | 1.3, 2.2 | 14, 15 |
| 2.4 | `spring-boot-testing` | Kiểm thử: unit test, slice test (`@WebMvcTest`, `@DataJpaTest`), `@SpringBootTest`, `@MockitoBean`, context cache, Testcontainers | intermediate | 1.4, 2.1 | 16, 17, 18 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|
| 3.1 | `spring-transactional` | `@Transactional` từ A–Z: proxy, propagation, isolation, rollback rule, `readOnly`, gọi hệ thống ngoài trong transaction, `@TransactionalEventListener` | advanced | 2.1, 2.2, Database: isolation level | 19, 20, 21 |
| 3.2 | `spring-data-jpa-performance` | Hiệu năng JPA: fetch LAZY/EAGER, `LazyInitializationException`, Open Session in View, N+1, `@EntityGraph`, batch fetch, phân trang, projection | advanced | 2.1, 3.1 | 22, 23, 24 |
| 3.3 | `spring-concurrency-models` | Spring MVC vs WebFlux vs MVC + virtual thread; `@Async` và executor; truyền ngữ cảnh (SecurityContext, MDC) | advanced | 1.4, Java: Concurrency toolkit, Virtual thread | 25, 26 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|
| 4.1 | `spring-boot-production` | Spring Boot production: thời gian khởi động (lazy init, CDS, AOT, native), HikariCP, Actuator/Micrometer, cạn connection pool dưới tải | expert | 3.1, 3.2, Java: Chẩn đoán JVM production | 27, 28, 29, 30 |

So với kế hoạch ban đầu (7 bài): tách IoC thành 1.1 + 1.2, thêm 3 bài nền (1.3 Boot cơ bản, 1.4 REST API, 2.1 JPA cơ bản) và 2.2 AOP/proxy làm nấc đệm trước `@Transactional`; gộp "hiệu năng production" thành 4.1; bỏ bài Spring Security riêng vì đã có trong chủ đề `security`. Tổng cộng 12 bài.

### 16.2 Danh sách 30 câu hỏi

**Hạn mức đề xuất:** 30 câu = 8 Junior + 10 Middle + 8 Senior + 4 Senior+ (nấc nền có 4 bài nên cần nhiều câu Junior hơn mặc định 25).

**Junior (`basic`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-spring-01 | IoC và Dependency Injection là gì? Vì sao Spring khuyên dùng constructor injection thay vì field injection? ⭐ | 1.1 |
| q-spring-02 | `@Component`, `@Service`, `@Repository`, `@Controller` khác nhau thế nào? `@Bean` khác `@Component` ra sao? ⭐ | 1.1 |
| q-spring-03 | Có hai bean cùng kiểu thì Spring inject thế nào? Dùng `@Primary`, `@Qualifier` hay inject `List<T>`? | 1.1 |
| q-spring-04 | Bean scope có những loại nào? Bean singleton có thread-safe không? ⭐ | 1.2 |
| q-spring-05 | Vòng đời một bean: constructor, inject, `@PostConstruct`, `@PreDestroy` chạy theo thứ tự nào? | 1.2 |
| q-spring-06 | Spring Boot khác Spring Framework thế nào? Starter là gì? ⭐ | 1.3 |
| q-spring-07 | Profile là gì? Thứ tự ưu tiên giữa `application.yml`, biến môi trường và tham số dòng lệnh ra sao? | 1.3 |
| q-spring-08 | Một request HTTP đi qua Spring MVC thế nào (`DispatcherServlet`, `HandlerMapping`, `HttpMessageConverter`)? ⭐ | 1.4 |

**Middle (`intermediate`) – 10 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-spring-09 | `@RestController` khác `@Controller` thế nào? Validate request bằng `@Valid` và trả lỗi 400 nhất quán ra sao? | 1.4 |
| q-spring-10 | Persistence context là gì? Các trạng thái entity (transient, managed, detached, removed) và dirty checking hoạt động thế nào? ⭐ | 2.1 |
| q-spring-11 | `save()` của Spring Data JPA làm gì (persist hay merge)? Vì sao sửa entity managed không cần gọi `save()`? | 2.1 |
| q-spring-12 | Spring AOP hoạt động thế nào? Aspect, pointcut, advice là gì; JDK dynamic proxy khác CGLIB ra sao? | 2.2 |
| q-spring-13 | Vì sao gọi method `@Transactional`/`@Async`/`@Cacheable` từ chính class đó không có tác dụng? Sửa thế nào? ⭐ | 2.2 |
| q-spring-14 | Auto-configuration của Spring Boot hoạt động thế nào? Vai trò của `@Conditional...`? ⭐ | 2.3 |
| q-spring-15 | Làm sao biết auto-configuration nào được bật/không bật, và ghi đè một bean do Boot tạo ra? | 2.3 |
| q-spring-16 | `@SpringBootTest` khác `@WebMvcTest`, `@DataJpaTest` thế nào? Khi nào dùng cái nào? | 2.4 |
| q-spring-17 | Mock bean trong test Spring (`@MockitoBean`, trước đây `@MockBean`) và vì sao lạm dụng nó làm bộ test chậm? | 2.4 |
| q-spring-18 | Testcontainers là gì? Vì sao test repository với database thật tốt hơn H2? | 2.4 |

**Senior (`advanced`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-spring-19 | Propagation `REQUIRED`, `REQUIRES_NEW`, `NESTED` khác nhau thế nào? Cho tình huống thật cần `REQUIRES_NEW`. ⭐ | 3.1 |
| q-spring-20 | Rollback rule của `@Transactional`: vì sao checked exception không rollback? `UnexpectedRollbackException` xảy ra khi nào? | 3.1 |
| q-spring-21 | Gọi HTTP hoặc gửi message Kafka bên trong `@Transactional` có vấn đề gì? Dùng `@TransactionalEventListener` hay outbox? | 3.1 |
| q-spring-22 | LAZY và EAGER: vì sao gặp `LazyInitializationException`? Open Session in View là gì và vì sao nên tắt? ⭐ | 3.2 |
| q-spring-23 | Phân trang với JPA: vì sao `JOIN FETCH` + `Pageable` nguy hiểm? Phân trang hiệu quả với bảng lớn thế nào? | 3.2 |
| q-spring-24 | Khi nào load entity, khi nào dùng projection/DTO query hay native query? `readOnly = true` giúp gì? | 3.2 |
| q-spring-25 | Spring MVC, WebFlux hay MVC + virtual thread: chọn thế nào cho service chủ yếu chờ I/O? | 3.3 |
| q-spring-26 | `@Async` hoạt động thế nào? Executor mặc định, exception bị mất và ngữ cảnh (SecurityContext, MDC) bị mất ra sao? | 3.3 |

**Senior+ (`expert`) – 4 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-spring-27 | Service Spring Boot khởi động mất 60 giây: bạn điều tra và tối ưu thế nào (lazy init, CDS, AOT, native image)? | 4.1 |
| q-spring-28 | Cấu hình HikariCP cho production: kích thước pool, timeout, leak detection; vì sao pool lớn hơn không làm nhanh hơn? ⭐ | 4.1 |
| q-spring-29 | Dưới tải cao, request treo chờ connection database (`Connection is not available`). Bạn chẩn đoán và xử lý ra sao? | 4.1 |
| q-spring-30 | Quan sát service Spring Boot trên production: Actuator, metric Micrometer, tracing; bảo vệ endpoint Actuator thế nào? | 4.1 |

⭐ = `frequent: true`.

### 16.3 Trùng lặp với chủ đề khác

- `q-database-03` (N+1 trong JPA) và `q-design-pattern-03` (Spring AOP proxy, `@Transactional` không chạy) trùng một phần với q-spring-13 và bài 3.2. Đề xuất: giữ nguyên id (để không mất tiến độ học), khi tới lượt chủ đề Database và Design Pattern sẽ chỉnh hai câu đó tập trung vào góc nhìn riêng (SQL/index cho N+1; mẫu Proxy nói chung) và trỏ sang bài Spring.


### 16.4 Đợt mở rộng 2026-11-22: 10 bài, 20 câu

Yêu cầu: 2 bài cơ bản, 3 trung cấp, 3 nâng cao, 2 chuyên gia, không trùng bài đang có (kể cả bài Spring nằm ở chủ đề khác: Spring Security, Spring Kafka, Spring Data Redis, Modulith, Observer/sự kiện Spring, Flyway, `@Version`, `@ConfigurationProperties`, starter nội bộ, `@Scheduled`/ShedLock). Hạn mức câu hỏi Spring tăng lên 50 = 12 / 16 / 14 / 8 (validator và SPEC đã cập nhật).

| # | slug | Nội dung | level | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|
| 1.5 | `spring-boot-logging` | SLF4J, Logback, log level theo package và nhóm, đổi level qua `/actuator/loggers`, MDC và requestId, log JSON (Boot 3.4+) | basic | 1.3 | 31, 32 |
| 1.6 | `spring-rest-client` | `RestTemplate`/`WebClient`/`RestClient`, HTTP interface, connect/read timeout, xử lý 4xx/5xx, retry và idempotency, test client | basic | 1.4 | 33, 34 |
| 2.5 | `spring-data-jpa-relationships` | Owning side, `mappedBy`, method giữ hai phía đồng bộ, cascade và orphanRemoval, `@ManyToMany` với `Set`, `@OneToOne` + `@MapsId` | intermediate | 2.1 | 35, 36 |
| 2.6 | `spring-data-jpa-queries` | Derived query, `@Query` JPQL, DTO, native query, Specification cho tìm kiếm động, phân trang, `@Modifying`, SQL injection | intermediate | 2.1, 2.5 | 37, 38 |
| 2.7 | `spring-realtime-sse-websocket` | Polling, SSE (`SseEmitter`), WebSocket + STOMP, heartbeat, proxy, fan-out nhiều instance qua Redis/broker relay | intermediate | 1.4 | 39, 40 |
| 3.4 | `spring-application-context-internals` | `refresh()`, BeanDefinition, BFPP và BPP, chỗ tạo proxy, bean bị tạo sớm, cache ba tầng và phụ thuộc vòng, chẩn đoán khởi động | advanced | 1.1, 1.2, 2.2, 2.3 | 41, 42 |
| 3.5 | `spring-batch` | Chunk và transaction, JobRepository, restart, skip/retry, writer idempotent, partitioning, vận hành job | advanced | 3.1, 3.2 | 43, 44 |
| 3.6 | `spring-cloud-microservices` | Config Server và refresh, Eureka và độ trễ registry, `@LoadBalanced`, Spring Cloud Gateway, so sánh với Kubernetes | advanced | 1.6, 2.3 | 45, 46 |
| 4.2 | `spring-multi-tenancy` | Database/schema/bảng chung, tenant context, `@TenantId`, `MultiTenantConnectionProvider`, RLS PostgreSQL, async/cache/job, test cách ly | expert | 2.6, 3.1, 3.3 | 47, 48 |
| 4.3 | `spring-boot-3-migration` | Nâng Boot 2.7 lên 3.x: Java 17, Jakarta, Security 6, Hibernate 6, thay đổi im lặng, OpenRewrite, rollout 40 service | expert | 2.3, 4.1 | 49, 50 |

Câu hỏi: q-spring-31 → q-spring-50 (4 basic, 6 intermediate, 6 advanced, 4 expert), mỗi câu trỏ về đúng bài ở bảng trên; ⭐ cho 33, 35, 37, 39, 41, 43, 45, 47, 49.

---

## 17. Chi tiết chủ đề Design Pattern (phiên bản 2 ở mục 17.6, viết xong 2026-11-13)

> **Hiện trạng (2026-11-13, phiên bản 2):** 28 bài (23 bài mỗi pattern một bài + tổng quan + 4 bài chủ đề chéo) và 61 câu hỏi; mỗi bài pattern có 2–3 sơ đồ ` ```flow ` và ít nhất 2 câu hỏi. Các mục 17.0–17.5 bên dưới mô tả phiên bản 1 (10 bài), giữ lại để tham khảo; năm bài gộp của phiên bản 1 nằm ở `content/_archive/design-pattern-v1/`.
>
> - 8 bài có sơ đồ luồng động (13 khối ` ```flow `, cú pháp ở `content/SPEC.md`); web vẽ thành sequence diagram chạy từng bước, mobile hiện nguyên văn như khối code.
> - Bài 3.1 chưa có bài SOLID để trỏ tới (chủ đề `solid-clean` chưa viết), nên mục "Nên đọc trước" chỉ nhắc SOLID bằng lời; bổ sung liên kết khi có bài đó.
> - Độ dài vượt khuyến nghị (đếm cả code và bảng): 3 bài basic dài 3.100–3.300 từ (khuyến nghị 1.500–2.500); `structural-patterns` khoảng 4.200 từ và `behavioral-patterns-in-depth` khoảng 4.050 từ (khuyến nghị tối đa 3.500 cho intermediate); `design-patterns-in-spring` khoảng 3.650 từ. Đợt P2: `extensible-design-patterns` khoảng 6.200 từ (khuyến nghị tối đa 6.000 cho expert); ba bài còn lại trong khoảng khuyến nghị.

### 17.0 Hiện trạng và hướng điều chỉnh

- Có 1 bài (`design-patterns-in-spring`, ~940 từ, chưa có mục Tổng quan) và 6 câu hỏi `q-design-pattern-01 → 06`. Câu 01 và 06 chưa gắn bài.
- Kế hoạch 6 bài ở mục 3 thiếu nấc nền: chưa có bài nào giải thích design pattern là gì, các nguyên lý đứng sau (program to an interface, composition over inheritance), và các pattern Junior hay bị hỏi nhất (Singleton, Factory, Builder, Strategy, Observer) bị gộp chung với pattern Middle.
- Phần cơ chế Spring (AOP proxy, self-invocation, `@Transactional`, `@TransactionalEventListener`) đã có bài riêng trong chủ đề `spring`. Chủ đề này tập trung vào **bản thân pattern**; khi chạm tới Spring thì nhận diện pattern rồi trỏ sang bài Spring, không giải thích lại cơ chế.
- Không cần sửa taxonomy: `design-pattern` đã có trong SPEC, validator, backend, web, mobile.

Ví dụ xuyên suốt: **service đặt hàng thương mại điện tử** như chủ đề Java (cổng thanh toán, phí vận chuyển, trạng thái đơn hàng, khuyến mãi, thông báo).

### 17.1 Lộ trình nấc thang (10 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại bài có sẵn (giữ slug và id để không hỏng liên kết)

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 1.1 | `design-patterns-introduction` | Design pattern là gì và vì sao cần; 3 nhóm GoF; các nguyên lý đứng sau (encapsulate what varies, program to an interface, composition over inheritance); đọc sơ đồ lớp UML tối thiểu; pattern khác idiom, thuật toán, architectural pattern; khi nào không nên dùng | basic | 🆕 | Java: OOP | 07, 08 |
| 1.2 | `creational-patterns-basics` | Singleton (các cách viết thread-safe), Factory Method và static factory method, Builder (telescoping constructor, object bất biến, Lombok `@Builder`) | basic | 🆕 | 1.1 | 01, 09, 10 |
| 1.3 | `behavioral-patterns-basics` | Strategy (thay `if-else` chọn thuật toán), Observer (listener, push/pull), Template Method (kế thừa) và so sánh với Strategy (composition) | basic | 🆕 | 1.1 | 11, 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 2.1 | `creational-patterns-in-depth` | Abstract Factory, Prototype (shallow/deep copy, vì sao `Cloneable` bị coi là thiết kế lỗi), Object Pool; phá Singleton (reflection, serialization, class loader); DI container như một factory, vì sao DI thay được Singleton và Service Locator | intermediate | 🆕 | 1.2, Spring: IoC/DI | 14, 15, 16 |
| 2.2 | `structural-patterns` | Adapter, Facade, Decorator, Proxy (virtual, protection, remote, caching; JDK dynamic proxy và CGLIB ở mức pattern), Composite; Bridge và Flyweight sơ lược | intermediate | 🆕 | 1.1, 1.3 | 03, 04, 17, 18 |
| 2.3 | `behavioral-patterns-in-depth` | State (máy trạng thái đơn hàng), Command (undo, hàng đợi, retry), Chain of Responsibility cơ bản, Iterator, Mediator; Visitor sơ lược | intermediate | 🆕 | 1.3 | 02, 19 |
| 2.4 | `design-patterns-in-spring` | Nhận diện pattern trong JDK và Spring: Decorator (`java.io`), Iterator, static factory (`List.of`), Proxy (AOP), Template Method với callback (`JdbcTemplate`, `TransactionTemplate`), Strategy (inject `Map<String, T>`), Observer (`ApplicationEvent`), Builder (`RestClient.builder()`) | intermediate | ♻️ đổi tiêu đề thành "Design pattern trong JDK và Spring", bỏ phần cơ chế AOP/transaction (trỏ sang bài Spring) | 2.2, 2.3, Spring: AOP và proxy | 05, 20, 21, 27 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 3.1 | `refactoring-to-patterns` | Refactor có test bảo vệ: `switch` theo trạng thái → State, `if-else` chọn thuật toán → Strategy, constructor rối → Builder/Factory, Null Object; dấu hiệu over-engineering (YAGNI, Rule of Three, "interface cho mọi thứ"); anti-pattern hay gặp (God service, Singleton giữ state, Service Locator) | advanced | 🆕 | 2.2, 2.3, SOLID & Clean: SOLID qua ví dụ | 22, 23, 24 |
| 3.2 | `design-patterns-modern-java` | Pattern trong Java hiện đại: lambda thay Strategy/Command, `Function.andThen` như Decorator, enum cho Singleton/State, record + Builder, sealed interface + pattern matching thay Visitor; pattern nào còn giá trị, pattern nào thành thừa | advanced | 🆕 | 2.3, Java: Java hiện đại | 25, 26 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Câu hỏi |
|---|---|---|---|---|---|---|
| 4.1 | `extensible-design-patterns` | Thiết kế mở rộng được trong một service: pipeline Chain of Responsibility, cơ chế plugin (`ServiceLoader`, registry bean Spring), event bus nội bộ, rules engine (Specification + Composite + Strategy); thứ tự, quan sát, kiểm thử; case study engine khuyến mãi | expert | 🆕 | 3.1, 2.4 | 06, 28, 29, 30 |

So với kế hoạch ban đầu (6 bài): thêm bài nền 1.1; tách creational và behavioral thành nấc basic (1.2, 1.3) và nấc intermediate (2.1, 2.3); thêm 3.2 về Java hiện đại. Bài "Refactor bằng pattern" và "Thiết kế mở rộng được" giữ nguyên ý. Tổng cộng 10 bài.

**Ưu tiên:** P1 = 1.1, 1.2, 1.3, 2.2, 2.3, 2.4; P2 = 2.1, 3.1, 3.2, 4.1.

### 17.2 Danh sách 30 câu hỏi

**Hạn mức đề xuất:** 30 câu = 8 Junior + 10 Middle + 8 Senior + 4 Senior+, giống Spring (nấc nền có 3 bài nên cần nhiều câu Junior hơn mặc định 25). Câu 01 → 06 giữ nguyên id. ⭐ = `frequent: true`.

**Junior (`basic`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-design-pattern-01 | Viết Singleton thread-safe trong Java. Có những cách nào và cách nào tốt nhất? ⭐ *(có sẵn, thêm ⭐, gắn bài)* | 1.2 |
| q-design-pattern-07 | Design pattern là gì? Ba nhóm GoF khác nhau thế nào? "Program to an interface" và "composition over inheritance" nghĩa là gì? ⭐ | 1.1 |
| q-design-pattern-08 | Khi nào **không** nên dùng design pattern? Design pattern khác thuật toán và architectural pattern thế nào? | 1.1 |
| q-design-pattern-09 | Factory Method là gì? Khác static factory method (`List.of`, `Integer.valueOf`) và "simple factory" thế nào? ⭐ | 1.2 |
| q-design-pattern-10 | Builder giải quyết vấn đề gì? Vì sao tốt hơn constructor nhiều tham số hay setter? Lombok `@Builder` có bẫy gì? ⭐ | 1.2 |
| q-design-pattern-11 | Strategy pattern là gì? Thay khối `if-else` chọn cách tính phí vận chuyển bằng Strategy thế nào? ⭐ | 1.3 |
| q-design-pattern-12 | Observer pattern hoạt động thế nào (subject, observer, push và pull)? Cho ví dụ trong Java. | 1.3 |
| q-design-pattern-13 | Template Method là gì? Khác Strategy thế nào (kế thừa và composition)? | 1.3 |

**Middle (`intermediate`) – 10 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-design-pattern-02 | Strategy khác State ở điểm nào khi cấu trúc gần giống nhau? *(có sẵn, đổi bài)* | 2.3 |
| q-design-pattern-03 | Proxy pattern là gì, có những loại nào? JDK dynamic proxy và CGLIB hiện thực Proxy ra sao? ⭐ *(viết lại: tập trung vào pattern, phần self-invocation/`@Transactional` rút gọn và trỏ sang q-spring-13)* | 2.2 |
| q-design-pattern-14 | Abstract Factory khác Factory Method thế nào? Cho ví dụ thực tế. | 2.1 |
| q-design-pattern-15 | Prototype: shallow copy và deep copy khác nhau thế nào? Vì sao `Cloneable`/`clone()` bị coi là thiết kế lỗi? | 2.1 |
| q-design-pattern-16 | Bean singleton của Spring khác Singleton GoF thế nào? Vì sao Dependency Injection tốt hơn Singleton và Service Locator? ⭐ | 2.1 |
| q-design-pattern-17 | Adapter và Facade khác nhau thế nào? Áp dụng khi tích hợp nhiều cổng thanh toán bên thứ ba ra sao? | 2.2 |
| q-design-pattern-18 | Composite pattern giải quyết bài toán gì? Ví dụ combo sản phẩm hoặc cây danh mục. | 2.2 |
| q-design-pattern-19 | Command pattern là gì? Dùng cho undo, hàng đợi tác vụ, retry thế nào? Khác Strategy ra sao? | 2.3 |
| q-design-pattern-20 | Kể các design pattern bạn thấy trong JDK và Spring (`java.io`, `Collections.unmodifiableList`, `JdbcTemplate`, `RestClient.builder()`…). ⭐ | 2.4 |
| q-design-pattern-21 | Vì sao `JdbcTemplate`, `TransactionTemplate` dùng callback thay vì Template Method kế thừa cổ điển? | 2.4 |

**Senior (`advanced`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-design-pattern-04 | Decorator và Proxy giống và khác nhau thế nào? Cho ví dụ trong Java/Spring. *(có sẵn, đổi bài)* | 2.2 |
| q-design-pattern-05 | Observer trong Spring: `ApplicationEvent` đồng bộ hay bất đồng bộ, lỗi listener ảnh hưởng bên phát thế nào? *(viết lại: tập trung vào Observer, phần `@TransactionalEventListener` rút gọn và trỏ sang q-spring-21)* | 2.4 |
| q-design-pattern-22 | Refactor `switch` theo trạng thái đơn hàng sang State/Strategy: làm từng bước thế nào để không gãy hành vi? ⭐ | 3.1 |
| q-design-pattern-23 | Khi nào design pattern thành over-engineering? Dấu hiệu nhận biết và cách quyết định (YAGNI, Rule of Three). ⭐ | 3.1 |
| q-design-pattern-24 | Anti-pattern hay gặp trong code Spring (God service, Singleton giữ state, Service Locator, interface cho mọi class): tác hại và cách sửa? | 3.1 |
| q-design-pattern-25 | Java hiện đại (lambda, record, sealed, pattern matching) có làm design pattern lỗi thời không? Pattern nào còn cần? ⭐ | 3.2 |
| q-design-pattern-26 | Visitor pattern và double dispatch là gì? So với `switch` pattern matching trên sealed interface của Java 21? | 3.2 |
| q-design-pattern-27 | Chọn Strategy lúc runtime trong Spring (`Map<String, Strategy>`, theo tenant hoặc cấu hình): xử lý key không tồn tại, strategy mặc định và kiểm thử thế nào? | 2.4 |

**Senior+ (`expert`) – 4 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-design-pattern-06 | Thiết kế pipeline xử lý request bằng Chain of Responsibility. So sánh với Filter/Interceptor trong Spring. *(có sẵn, gắn bài)* | 4.1 |
| q-design-pattern-28 | Thiết kế cơ chế plugin để thêm cổng thanh toán hoặc quy tắc khuyến mãi mà không sửa core: `ServiceLoader`, registry bean, versioning contract? | 4.1 |
| q-design-pattern-29 | Event bus nội bộ trong một service so với gọi trực tiếp và message broker: khi nào dùng, rủi ro mất event, thứ tự, khó debug ra sao? | 4.1 |
| q-design-pattern-30 | Thiết kế engine khuyến mãi (nhiều quy tắc kết hợp, ưu tiên, loại trừ nhau): chọn pattern nào và trade-off ra sao? ⭐ | 4.1 |

### 17.3 Độ phủ câu hỏi theo bài

| Bài | Câu hỏi liên kết |
|---|---|
| 1.1 `design-patterns-introduction` | 07, 08 |
| 1.2 `creational-patterns-basics` | 01, 09, 10 |
| 1.3 `behavioral-patterns-basics` | 11, 12, 13 |
| 2.1 `creational-patterns-in-depth` | 14, 15, 16 |
| 2.2 `structural-patterns` | 03, 04, 17, 18 |
| 2.3 `behavioral-patterns-in-depth` | 02, 19 |
| 2.4 `design-patterns-in-spring` | 05, 20, 21, 27 |
| 3.1 `refactoring-to-patterns` | 22, 23, 24 |
| 3.2 `design-patterns-modern-java` | 25, 26 |
| 4.1 `extensible-design-patterns` | 06, 28, 29, 30 |

### 17.4 Trùng lặp với chủ đề khác

- **Spring:** q-design-pattern-03 và 05 được viết lại như mục 16.3 đã đề xuất, chỉ giữ góc nhìn pattern; chi tiết self-invocation trỏ sang `spring-aop-proxy` (q-spring-13), chi tiết `@TransactionalEventListener` trỏ sang `spring-transactional` (q-spring-21).
- **SOLID & Clean:** bài 3.1 cần bài "SOLID qua ví dụ" của `solid-clean`. Theo thứ tự ở mục 14, `solid-clean` viết trước `design-pattern`; nếu làm design-pattern trước thì 3.1 tạm trỏ sang câu hỏi SOLID có sẵn.
- **Java:** Singleton DCL chỉ nhắc và trỏ sang `java-memory-model` (q-java-04), không giải thích lại JMM.
- **System Design:** circuit breaker, retry, outbox thuộc chủ đề `system-design`; bài 4.1 chỉ nhắc khi so sánh event bus nội bộ với message broker.

### 17.5 Thứ tự thực hiện (sau khi duyệt)

1. Viết các bài P1: 1.1, 1.2, 1.3, 2.2, 2.3 và viết lại 2.4.
2. Viết 24 câu hỏi mới, viết lại 03 và 05, gắn bài cho 01, 02, 04, 06.
3. Chạy `python3 content/tools/validate_content.py`, gửi bạn duyệt.
4. Đợt P2: 2.1, 3.1, 3.2, 4.1.

### 17.6 Phiên bản 2: mỗi pattern một bài (yêu cầu 2026-11-13)

Bạn yêu cầu mỗi design pattern là một bài chuyên sâu riêng, có sơ đồ động. Năm bài gộp (`creational-patterns-basics`, `creational-patterns-in-depth`, `structural-patterns`, `behavioral-patterns-basics`, `behavioral-patterns-in-depth`) được tách thành 23 bài, một bài cho mỗi pattern GoF; bản cũ chuyển vào `content/_archive/design-pattern-v1/` (importer không đọc thư mục này). Bài tổng quan và bốn bài chủ đề chéo (Spring, refactoring, Java hiện đại, thiết kế mở rộng được) giữ nguyên, chỉ cập nhật liên kết. Mỗi bài pattern có ít nhất 2 sơ đồ ` ```flow `.

**Nấc 1 – Nền tảng** (basic): 1.1 `design-patterns-introduction` · 1.2 `singleton-pattern` · 1.3 `factory-method-pattern` · 1.4 `builder-pattern` · 1.5 `strategy-pattern` · 1.6 `template-method-pattern` · 1.7 `observer-pattern` · 1.8 `adapter-pattern` · 1.9 `facade-pattern`

**Nấc 2 – Core** (intermediate): 2.1 `abstract-factory-pattern` · 2.2 `prototype-pattern` · 2.3 `decorator-pattern` · 2.4 `proxy-pattern` · 2.5 `composite-pattern` · 2.6 `bridge-pattern` · 2.7 `flyweight-pattern` · 2.8 `state-pattern` · 2.9 `command-pattern` · 2.10 `chain-of-responsibility-pattern` · 2.11 `iterator-pattern` · 2.12 `mediator-pattern` · 2.13 `memento-pattern` · 2.14 `visitor-pattern` · 2.15 `interpreter-pattern` · 2.16 `design-patterns-in-spring`

**Nấc 3 – Nâng cao** (advanced): 3.1 `refactoring-to-patterns` · 3.2 `design-patterns-modern-java`

**Nấc 4 – Chuyên gia** (expert): 4.1 `extensible-design-patterns`

Mỗi bài ghi "Nên đọc trước" trong mục 1.5. Câu hỏi: 30 câu cũ được gắn lại theo bài mới, thêm 31 câu (q-design-pattern-31 → 61) để mỗi bài pattern có ít nhất 2 câu; tổng 61 câu, hạn mức khai báo lại trong `TOPIC_LEVEL_QUOTA`.

---

**Kết quả (2026-11-13):** 23 bài pattern, mỗi bài 2–3 sơ đồ động (tổng 60 sơ đồ trong 23 bài); 61 câu hỏi = 13 basic / 27 intermediate / 17 advanced / 4 expert, mọi câu đều gắn bài. Độ dài (đếm cả code và bảng): bài basic 2.050–2.950 từ (Singleton, Builder, Factory Method vượt nhẹ mức 2.500); bài intermediate 2.150–2.850 từ, phần lớn **dưới** mức khuyến nghị 2.500–3.500.

## 18. Chi tiết chủ đề Database (đã duyệt và viết xong 2026-11-13)

Hệ quản trị dùng làm ví dụ chính: **PostgreSQL 16**; ghi chú khác biệt với MySQL/InnoDB khi quan trọng. Ví dụ xuyên suốt: database của **ShopNow** (bảng `orders`, `order_lines`, `products`, `inventory`, `payments`). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang và quy tắc sơ đồ động ở mục 0.

### 18.1 Lộ trình nấc thang (14 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại · ✅ giữ nguyên (thêm "Nên đọc trước" và sơ đồ động).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `database-relational-basics` | Mô hình quan hệ và SQL cốt lõi: bảng, khoá chính/ngoại, ràng buộc, JOIN, GROUP BY/HAVING, chuẩn hoá 1NF–3NF và khi nào phi chuẩn hoá | basic | 🆕 | — | Ứng dụng → database: ràng buộc khoá ngoại chặn đơn hàng trỏ tới sản phẩm không tồn tại | 07, 08, 09 |
| 1.2 | `database-query-execution-basics` | Một câu SQL được thực thi thế nào: parser, planner, executor, page, buffer pool, disk; mỗi câu là một round trip | basic | 🆕 | 1.1 | Ứng dụng → parser → planner → executor → buffer pool → disk; so sánh lần đọc trúng/trượt cache | 10, 11, 03 |
| 1.3 | `database-index-basics` | Index B-Tree: cấu trúc, tìm kiếm, composite index, leftmost prefix, khi nào index không được dùng | basic | 🆕 | 1.2 | Tìm `order_id = 42`: đi từ root qua branch tới leaf rồi heap, so với seq scan | 01, 12 |
| 1.4 | `database-transactions-acid` | Transaction và ACID, COMMIT/ROLLBACK, autocommit, WAL ở mức khái niệm (vì sao commit xong là không mất) | basic | 🆕 | 1.2 | Chuyển tiền: BEGIN → UPDATE → ghi WAL → COMMIT; crash giữa chừng và phục hồi từ WAL | 13, 14, 02 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `database-index-advanced` | Composite, covering (`INCLUDE`), partial, expression index; index-only scan; GIN/BRIN; chi phí ghi của index; phân trang offset vs keyset | intermediate | 🆕 | 1.3 | (1) Index-only scan không chạm heap; (2) keyset pagination so với offset | 15, 16, 30 |
| 2.2 | `database-locking` | Row lock, table lock, `SELECT ... FOR UPDATE / SKIP LOCKED`, lock chờ nhau, deadlock và cách database phát hiện; optimistic (version) vs pessimistic locking | intermediate | 🆕 | 1.4 | (1) Hai transaction trừ kho cùng sản phẩm, một bên chờ khoá; (2) deadlock và database huỷ một bên; (3) job queue với SKIP LOCKED | 17, 18, 19 |
| 2.3 | `database-connections-and-pooling` | Chi phí mở connection, tiến trình mỗi connection của PostgreSQL, `max_connections`, pool phía ứng dụng, PgBouncer (session/transaction pooling) | intermediate | 🆕 | 1.4 | (1) Mở connection mới mỗi request so với mượn từ pool; (2) PgBouncer transaction pooling chia ít connection thật cho nhiều client | 20 |
| 2.4 | `database-sql-vs-nosql` | Chọn database theo mô hình dữ liệu và truy vấn: quan hệ, document, key-value, wide-column; embed hay reference; nhất quán và mở rộng | intermediate | 🆕 | 1.1, 1.4 | (1) Đọc đơn hàng: JOIN nhiều bảng so với một document; (2) cập nhật dữ liệu bị nhân bản ở nhiều document | 21, 22 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `database-mvcc` | MVCC: phiên bản dòng (`xmin`/`xmax`), snapshot, vì sao đọc không chặn ghi; VACUUM, autovacuum, bloat, transaction ID wraparound; so sánh undo log của InnoDB | advanced | 🆕 | 2.2 | (1) Transaction đọc thấy phiên bản cũ trong khi transaction khác cập nhật; (2) transaction dài chặn VACUUM dọn phiên bản chết | 24, 25 |
| 3.2 | `database-isolation-levels` | Anomaly (dirty read, non-repeatable read, phantom, lost update, write skew), các isolation level, cách PostgreSQL và MySQL cài đặt, Serializable (SSI) và retry | advanced | ♻️ | 3.1 | (1) Lost update dưới Read Committed; (2) write skew hai bác sĩ trực; (3) Serializable huỷ một transaction và ứng dụng retry | 04, 23, 26 |
| 3.3 | `database-replication` | Streaming replication, đồng bộ và bất đồng bộ, replication lag, read-your-writes, failover, split brain, RPO/RTO | advanced | 🆕 | 1.4, 3.1 | (1) Ghi ở primary, đọc ở replica chưa kịp cập nhật; (2) failover khi primary chết với replication bất đồng bộ | 27, 28, 06 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `postgres-explain-analyze` | Đọc EXPLAIN ANALYZE, cost model, statistics, thuật toán join (nested loop, hash, merge), sửa truy vấn chậm | expert | ✅ + thêm sơ đồ | 2.1, 1.2 | (1) Planner chọn plan dựa trên statistics; (2) hash join: build rồi probe | 05, 29 |
| 4.2 | `database-partitioning-sharding` | Partitioning (range/list/hash), partition pruning, quản lý partition cũ; sharding: chọn shard key, truy vấn chéo shard, resharding | expert | 🆕 | 2.1, 3.3 | (1) Truy vấn theo tháng chỉ quét một partition; (2) router gửi truy vấn tới đúng shard và truy vấn chéo shard | 31, 32 |
| 4.3 | `database-zero-downtime-migration` | Migration schema không downtime: khoá do `ALTER TABLE`, `CREATE INDEX CONCURRENTLY`, thêm cột NOT NULL, backfill theo lô, expand/contract khi nhiều phiên bản ứng dụng cùng chạy | expert | 🆕 | 2.2, 3.1 | (1) `ALTER TABLE` chờ khoá làm mọi truy vấn xếp hàng; (2) expand/contract qua ba lần deploy | 33, 34 |

So với kế hoạch ban đầu (9 bài): thêm 3 bài nền (1.1 mô hình quan hệ, 1.2 thực thi truy vấn, 1.4 transaction) và 2 bài nấc giữa (2.3 connection, 3.1 MVCC tách khỏi bài locking); gộp partitioning, sharding vào 4.2 và migration vào 4.3. Bài N+1 từ góc nhìn JPA đã nằm ở chủ đề Spring; câu `q-database-03` được chỉnh sang góc nhìn database (round trip, nhận diện bằng `pg_stat_statements`).

### 18.2 Danh sách 34 câu hỏi

**Hạn mức đề xuất:** 34 câu = 9 Junior + 11 Middle + 9 Senior + 5 Senior+. Câu `q-database-01` → `06` giữ nguyên id, rà soát nội dung và gắn bài mới. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-database-01 | Index B-Tree hoạt động thế nào? Composite index và quy tắc leftmost prefix. ⭐ | 1.3 |
| q-database-07 | Khoá chính, khoá ngoại, `UNIQUE`, `NOT NULL`, `CHECK`: vì sao nên đặt ràng buộc ở database thay vì chỉ kiểm tra trong code? | 1.1 |
| q-database-08 | `INNER JOIN`, `LEFT JOIN` khác nhau thế nào? `WHERE` khác `HAVING` ra sao? ⭐ | 1.1 |
| q-database-09 | Chuẩn hoá (1NF, 2NF, 3NF) là gì? Khi nào nên phi chuẩn hoá? | 1.1 |
| q-database-10 | Một câu `SELECT` được database thực thi qua những bước nào? | 1.2 |
| q-database-11 | Page và buffer pool là gì? Vì sao cùng một câu truy vấn lần thứ hai chạy nhanh hơn? | 1.2 |
| q-database-12 | Khi nào database không dùng index dù có index (hàm trên cột, `LIKE '%x'`, lệch kiểu, selectivity thấp)? ⭐ | 1.3 |
| q-database-13 | Transaction là gì? Từng chữ trong ACID nghĩa là gì? Autocommit là gì? ⭐ | 1.4 |
| q-database-14 | COMMIT hoạt động thế nào? WAL đảm bảo dữ liệu không mất khi database crash ra sao? | 1.4 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-database-02 | ACID nghĩa là gì? Isolation level mặc định của PostgreSQL và MySQL là gì? | 1.4 |
| q-database-03 | N+1 query nhìn từ phía database: vì sao nhiều câu nhỏ chậm hơn một câu lớn, nhận diện bằng log và `pg_stat_statements` thế nào? (chỉnh từ câu cũ) | 1.2 |
| q-database-15 | Covering index (`INCLUDE`), partial index, expression index dùng khi nào? Index-only scan là gì? | 2.1 |
| q-database-16 | Index làm chậm thao tác ghi thế nào? GIN và BRIN dùng cho bài toán nào? | 2.1 |
| q-database-17 | `SELECT ... FOR UPDATE`, `FOR SHARE`, `SKIP LOCKED` dùng khi nào? Cài job queue trên PostgreSQL thế nào? | 2.2 |
| q-database-18 | Optimistic locking (version) và pessimistic locking khác nhau thế nào? Chọn cái nào cho trừ tồn kho? ⭐ | 2.2 |
| q-database-19 | Deadlock trong database xảy ra thế nào? Database phát hiện và xử lý ra sao, ứng dụng nên làm gì? ⭐ | 2.2 |
| q-database-20 | Vì sao cần connection pool? `max_connections` của PostgreSQL và PgBouncer giải quyết vấn đề gì? | 2.3 |
| q-database-21 | SQL hay NoSQL: chọn database theo mô hình dữ liệu và truy vấn thế nào? ⭐ | 2.4 |
| q-database-22 | Lưu đơn hàng trong document database: embed hay reference? Trade-off là gì? | 2.4 |
| q-database-23 | Read Committed của PostgreSQL: vì sao hai lần đọc trong cùng transaction cho kết quả khác nhau? | 3.2 |

**Senior (`advanced`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-database-04 | Repeatable Read khác Serializable thế nào? Write skew là gì? ⭐ | 3.2 |
| q-database-05 | Đọc `EXPLAIN ANALYZE` để tối ưu một truy vấn chậm: bạn nhìn vào đâu? ⭐ | 4.1 |
| q-database-24 | MVCC trong PostgreSQL hoạt động thế nào? Vì sao đọc không chặn ghi? ⭐ | 3.1 |
| q-database-25 | VACUUM, bloat và transaction ID wraparound: vì sao transaction chạy lâu là nguy hiểm? | 3.1 |
| q-database-26 | Lost update: xử lý bằng `FOR UPDATE`, câu `UPDATE` nguyên tử, version hay Serializable? | 3.2 |
| q-database-27 | Streaming replication đồng bộ và bất đồng bộ khác nhau thế nào? Replication lag đến từ đâu? | 3.3 |
| q-database-28 | Failover khi primary chết: mất dữ liệu và split brain xảy ra thế nào, phòng tránh ra sao? | 3.3 |
| q-database-29 | Nested loop, hash join, merge join: planner chọn thế nào và statistics sai dẫn tới plan tệ ra sao? | 4.1 |
| q-database-30 | Phân trang bảng lớn: vì sao `OFFSET` sâu chậm, keyset pagination và `COUNT(*)` xử lý thế nào? | 2.1 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-database-06 | Replication lag làm người dùng không thấy dữ liệu vừa ghi: xử lý read-your-writes thế nào? | 3.3 |
| q-database-31 | Bảng `orders` 2 tỉ dòng: chọn kiểu partition, partition pruning và quản lý partition cũ thế nào? | 4.2 |
| q-database-32 | Sharding: chọn shard key, xử lý truy vấn chéo shard và resharding thế nào? | 4.2 |
| q-database-33 | Thêm cột `NOT NULL` hoặc tạo index trên bảng 500 triệu dòng mà không downtime? ⭐ | 4.3 |
| q-database-34 | Đổi tên cột hoặc tách bảng khi nhiều phiên bản ứng dụng cùng chạy: expand/contract thực hiện thế nào? | 4.3 |

### 18.3 Việc kỹ thuật kèm theo

- Validator: thêm `"database": {"basic": 9, "intermediate": 11, "advanced": 9, "expert": 5}` (34 câu) vào `TOPIC_LEVEL_QUOTA`.
- Bài `postgres-explain-analyze` (✅) và `database-isolation-levels` (♻️) cần thêm "Nên đọc trước" và sơ đồ động.
- Sau khi viết xong: chạy validator, chép nội dung vào container backend (hoặc build lại image), kiểm tra hiển thị sơ đồ trên web.

**Kết quả Database (2026-11-13):** 14 bài (13 bài mới + `postgres-explain-analyze` cập nhật), mỗi bài 1–3 sơ đồ động (tổng 29 sơ đồ); 34 câu hỏi = 9 basic / 11 intermediate / 9 advanced / 5 expert, mọi câu gắn bài, đã deploy lên web. Độ dài (đếm cả code và bảng): bài basic 2.950–3.420 từ (**vượt** mức 2.500), bài intermediate 3.050–3.570 từ, bài advanced 3.700–3.900 từ, bài expert 4.010–4.070 từ (`postgres-explain-analyze` 6.860 từ).

---

## 19. Chi tiết chủ đề SOLID & Clean Architecture (đã duyệt, viết xong và deploy web 2026-11-13)

### 19.0 Hiện trạng và hướng điều chỉnh

- Có 1 bài (`hexagonal-architecture-spring`, ~1.050 từ, không theo khung chuẩn, thiếu mục Tổng quan) và 6 câu `q-solid-clean-01 → 06` (3 câu chưa gắn bài).
- Kế hoạch 7 bài ở mục 4 thiếu nấc nền: chưa có bài về clean code, coupling/cohesion, và gộp cả 5 nguyên lý SOLID vào một bài basic. Lộ trình mới tách SOLID thành 3 bài, thêm 2 bài nền và 1 bài về kiến trúc nhiều tầng làm nấc đệm trước Hexagonal.
- Bài viết theo khung `ARTICLE_WRITING_RULES.md` và quy ước ở mục 0 (Tổng quan trước code; mục 3 và mục 4 tối thiểu `basic` 1.000 / `intermediate` 1.300 / `advanced` 1.600 / `expert` 1.800 từ mỗi mục; sơ đồ động ≤ 4 actor, ≤ 12 bước).
- Không cần sửa taxonomy: `solid-clean` đã có trong SPEC, validator, backend, web.
- Ví dụ xuyên suốt: module đặt hàng của **ShopNow** (`OrderService`, đơn hàng, giảm giá, thanh toán, tồn kho), cùng bối cảnh với các chủ đề khác.
- Ranh giới với chủ đề khác: Design Pattern đã có `refactoring-to-patterns` (refactor tới pattern) và các bài pattern; Spring đã có `spring-ioc-di` (cơ chế container). Bài ở đây nhìn từ góc **nguyên lý thiết kế và kiến trúc**, trỏ sang các bài đó thay vì giải thích lại.

### 19.1 Lộ trình nấc thang (11 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `clean-code-basics` | Clean Code: vì sao code sạch (chi phí đọc và sửa), đặt tên, hàm nhỏ một việc, tham số, comment, xử lý lỗi (không trả null, không nuốt exception), code smell hay gặp | basic | 🆕 | Java: OOP, Exception | (1) Exception bị nuốt ở repository, lỗi lộ ra thành NPE ở controller; (2) refactor an toàn: đổi tên, tách hàm, chạy test sau mỗi bước | 07, 08, 20 |
| 1.2 | `design-principles-coupling-cohesion` | Coupling và cohesion, đóng gói, Law of Demeter, Tell don't ask, DRY, KISS, YAGNI và khi chúng mâu thuẫn | basic | 🆕 | 1.1 | (1) "Train wreck" `order.getCustomer().getAddress()...` kéo phụ thuộc qua 4 class; (2) Tell don't ask: đơn hàng tự tính và tự kiểm tra | 09, 10, 11 |
| 1.3 | `solid-srp-ocp` | Tổng quan SOLID; Single Responsibility (một lý do để thay đổi, tách theo actor); Open/Closed (mở rộng bằng code mới) | basic | 🆕 | 1.2 | (1) `OrderService` làm mọi việc: sửa email làm hỏng đặt hàng; (2) thêm loại giảm giá mới bằng một bean, container tự gom | 01, 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `solid-lsp-isp` | Liskov Substitution (hợp đồng: tiền điều kiện, hậu điều kiện, bất biến; ví dụ vi phạm trong JDK và trong code nghiệp vụ), Interface Segregation (interface theo nhu cầu client) | intermediate | 🆕 | 1.3 | (1) Cổng thanh toán không hỗ trợ hoàn tiền ném lỗi giữa luồng hoàn tiền; (2) job báo cáo nhận repository "béo" và vô tình ghi dữ liệu | 03, 14, 15 |
| 2.2 | `solid-dip-di-ioc` | Dependency Inversion (hướng phụ thuộc lúc biên dịch ngược với hướng gọi lúc chạy, interface thuộc về bên dùng), Dependency Injection (constructor, setter, field, composition root viết tay), IoC (framework gọi code của bạn) | intermediate | 🆕 | 2.1, Spring: IoC/DI | (1) Lúc chạy: domain gọi qua port xuống adapter database, trong khi phụ thuộc biên dịch hướng vào trong; (2) composition root: khởi động tạo object và nối phụ thuộc | 02, 16, 17 |
| 2.3 | `layered-architecture-spring` | Kiến trúc nhiều tầng trong Spring Boot: controller, service, repository; DTO và mapping; ranh giới transaction; quy tắc gọi giữa các tầng; vấn đề khi ứng dụng lớn dần | intermediate | 🆕 | 2.2, Spring: MVC, JPA cơ bản | (1) Request đi qua controller → service (transaction) → repository → database; (2) trả entity JPA ra controller: lazy loading nổ sau khi transaction đóng | 18, 19 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `hexagonal-architecture-spring` | Hexagonal / Clean Architecture: dependency rule, port inbound/outbound, adapter, tách domain khỏi JPA, transaction đặt ở đâu, test không cần Spring, ArchUnit | advanced | ♻️ | 2.2, 2.3 | (1) HTTP adapter → use case → domain → outbound port → JPA adapter; (2) test use case với adapter trong bộ nhớ | 04, 05, 22, 27 |
| 3.2 | `modular-monolith-spring-modulith` | Layered vs Clean vs Modular monolith vs microservices; module theo nghiệp vụ, API công khai, giao tiếp bằng event; Spring Modulith (verify, event publication registry, test theo module) | advanced | 🆕 | 3.1 | (1) Module đặt hàng phát event, module tồn kho nhận sau commit, có registry phát lại khi lỗi; (2) test kiến trúc phát hiện module gọi vào package nội bộ | 23, 24 |
| 3.3 | `ddd-building-blocks` | DDD tactical phần 1: ubiquitous language, entity, value object, domain service, repository, factory; anemic vs rich domain model; ánh xạ với JPA | advanced | 🆕 | 3.1, Design Pattern: Composite | (1) Rich model: service gọi `order.addLine()`, đơn hàng tự kiểm tra bất biến; (2) repository nạp và lưu cả aggregate | 21, 25, 26 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `ddd-aggregates-domain-events` | Aggregate: ranh giới, bất biến, một transaction một aggregate, tham chiếu bằng id, kích thước; domain event, nhất quán cuối cùng giữa aggregate, outbox; tranh chấp và optimistic locking | expert | 🆕 | 3.3, Database: locking | (1) Hai người cùng sửa một aggregate, optimistic lock từ chối người ghi sau; (2) đặt hàng phát event, tồn kho cập nhật ở transaction riêng qua outbox | 06, 28 |
| 4.2 | `ddd-strategic-design` | DDD strategic: subdomain (core, supporting, generic), bounded context, ngôn ngữ riêng mỗi context, context map (ACL, shared kernel, customer–supplier, open host), chia microservice theo context, strangler fig | expert | 🆕 | 4.1, 3.2 | (1) Context đặt hàng gọi context thanh toán qua anti-corruption layer; (2) strangler fig: chuyển dần một phần monolith sang service mới | 29, 30 |

So với kế hoạch ban đầu (7 bài): thêm 2 bài nền (1.1, 1.2) và bài đệm 2.3; tách SOLID thành 1.3 và 2.1 (DIP ở 2.2 như kế hoạch); tách DDD tactical thành 3.3 và 4.1. Bài Clean Code ban đầu là P2 được đưa lên nấc nền. Tổng 11 bài, tất cả là P1 vì làm trọn chủ đề.

### 19.2 Danh sách 30 câu hỏi

**Hạn mức đề xuất:** 30 câu = 8 Junior + 10 Middle + 8 Senior + 4 Senior+ (giống Spring; nấc nền có 3 bài). Câu 01 → 06 giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-solid-clean-01 | Giải thích 5 nguyên lý SOLID, mỗi nguyên lý kèm một ví dụ Java ngắn. ⭐ *(có sẵn, gắn bài)* | 1.3 |
| q-solid-clean-07 | Code sạch là gì? Những quy tắc đặt tên và viết hàm nào bạn áp dụng hằng ngày? ⭐ | 1.1 |
| q-solid-clean-08 | Code smell là gì? Kể các smell hay gặp (method dài, God class, primitive obsession...) và cách sửa. | 1.1 |
| q-solid-clean-09 | Coupling và cohesion là gì? Vì sao nói "low coupling, high cohesion"? ⭐ | 1.2 |
| q-solid-clean-10 | DRY, KISS, YAGNI là gì? Khi nào DRY áp dụng máy móc lại gây hại? | 1.2 |
| q-solid-clean-11 | Law of Demeter và "Tell, don't ask" là gì? Vì sao `order.getCustomer().getAddress().getCity()` là dấu hiệu xấu? | 1.2 |
| q-solid-clean-12 | Single Responsibility nghĩa là "một lý do để thay đổi" thế nào? Tách một service làm quá nhiều việc ra sao? ⭐ | 1.3 |
| q-solid-clean-13 | Open/Closed là gì? Thêm một loại giảm giá mới mà không sửa code cũ thế nào? | 1.3 |

**Middle (`intermediate`) – 10 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-solid-clean-02 | Dependency Inversion, Dependency Injection và IoC khác nhau thế nào? ⭐ *(có sẵn, chuyển sang bài 2.2)* | 2.2 |
| q-solid-clean-03 | Nguyên lý Liskov: cho ví dụ vi phạm LSP và cách phát hiện. *(có sẵn, gắn bài)* | 2.1 |
| q-solid-clean-14 | Interface Segregation: interface "béo" gây hại gì? Tách interface repository hay gateway thế nào? | 2.1 |
| q-solid-clean-15 | Lớp con ném `UnsupportedOperationException` có vi phạm LSP không? Ví dụ `Collections.unmodifiableList`, cổng thanh toán không hỗ trợ hoàn tiền. | 2.1 |
| q-solid-clean-16 | Theo DIP, interface nên đặt ở package của bên dùng hay bên cài đặt? Vì sao? | 2.2 |
| q-solid-clean-17 | Không dùng framework, tự làm Dependency Injection (composition root) thế nào? Spring làm gì thay bạn? | 2.2 |
| q-solid-clean-18 | Kiến trúc nhiều tầng: trách nhiệm từng tầng, tầng nào được gọi tầng nào, DTO đặt ở đâu? ⭐ | 2.3 |
| q-solid-clean-19 | Có nên trả entity JPA ra controller không? Mapping entity sang DTO ở tầng nào? | 2.3 |
| q-solid-clean-20 | Xử lý lỗi theo Clean Code: vì sao không trả `null`, không nuốt exception; dùng `Optional` và exception nghiệp vụ thế nào? | 1.1 |
| q-solid-clean-21 | Value object là gì? Vì sao nên dùng `Money`, `Email` thay cho `long`, `String` (primitive obsession)? | 3.3 |

**Senior (`advanced`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-solid-clean-04 | Hexagonal / Clean Architecture khác layered architecture thế nào? Khi nào đáng áp dụng? ⭐ *(có sẵn)* | 3.1 |
| q-solid-clean-05 | Trong Clean Architecture, `@Transactional` và JPA entity nên đặt ở đâu? *(có sẵn)* | 3.1 |
| q-solid-clean-22 | Port và adapter là gì? Inbound port khác outbound port thế nào; test use case không cần Spring ra sao? | 3.1 |
| q-solid-clean-27 | Bảo vệ kiến trúc bằng test: ArchUnit kiểm tra dependency rule thế nào? | 3.1 |
| q-solid-clean-23 | Modular monolith là gì? So với layered monolith và microservices; Spring Modulith kiểm tra ranh giới module ra sao? ⭐ | 3.2 |
| q-solid-clean-24 | Các module giao tiếp với nhau bằng lời gọi API hay event? Event publication registry của Spring Modulith giải quyết vấn đề gì? | 3.2 |
| q-solid-clean-25 | Entity khác value object thế nào trong DDD? Ánh xạ value object với JPA (`@Embeddable`, record) ra sao? | 3.3 |
| q-solid-clean-26 | Repository trong DDD khác Spring Data repository thế nào? "Repository cho aggregate root" nghĩa là gì? | 3.3 |

**Senior+ (`expert`) – 4 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-solid-clean-06 | Anemic domain model khác rich domain model thế nào? Giải thích aggregate và ranh giới transaction trong DDD. ⭐ *(có sẵn)* | 4.1 |
| q-solid-clean-28 | Chọn ranh giới aggregate thế nào? Vì sao "một transaction chỉ sửa một aggregate", và cập nhật nhiều aggregate ra sao? | 4.1 |
| q-solid-clean-29 | Bounded context là gì? Context map (ACL, shared kernel, customer–supplier) dùng để chia microservice thế nào? ⭐ | 4.2 |
| q-solid-clean-30 | Tách monolith thành microservices theo bounded context: các bước (strangler fig), dữ liệu dùng chung, rủi ro? | 4.2 |

### 19.3 Thứ tự thực hiện (sau khi duyệt)

1. Viết 11 bài theo thứ tự nấc; viết lại `hexagonal-architecture-spring` theo khung chuẩn (giữ slug, id).
2. Viết 24 câu mới, rà soát 6 câu cũ và gắn bài; khai báo hạn mức 30 câu trong `TOPIC_LEVEL_QUOTA` và SPEC.
3. Chạy `validate_content.py` và test web (parse mọi khối ` ```flow `), deploy web (backend nạp nội dung). Mobile làm sau.

### 19.4 Kết quả (2026-11-13)

- **11 bài**, mỗi bài có Tổng quan, mục 1.5 "Nên đọc trước", 2 sơ đồ động (22 sơ đồ); bài advanced/expert có "Vận hành production", bài expert có case study.
- Độ dài (từ, gồm code và bảng): clean-code 4.626, coupling 4.471, srp-ocp 4.302 (3 bài basic vượt mức ~4.000 vì mục 3 và 4 đều phải ≥ 1.000 từ); lsp-isp 4.763, dip 4.560, layered 4.543; hexagonal 5.333, modular 5.547, ddd-building 5.540; aggregates 6.557, strategic 6.494. Mọi bài đạt tối thiểu mục 3 và 4 theo cấp.
- **30 câu**: 24 câu mới (07–30), 6 câu cũ đã gắn bài (01 → srp-ocp, 02 → dip, 03 → lsp-isp, 04 và 05 → hexagonal, 06 → aggregates); 8 câu ⭐. Hạn mức 8 / 10 / 8 / 4 khai báo trong `TOPIC_LEVEL_QUOTA` và SPEC.
- Validator: 0 lỗi cho `solid-clean`; còn cảnh báo liên kết một chiều sang bài chủ đề khác (strategy-pattern, spring-ioc-di...), không chặn nạp.
- Bài 3.1 của Design Pattern (mục 17) giờ có thể trỏ tới `solid-srp-ocp` trong "Nên đọc trước".

---

## 20. Chi tiết chủ đề System Design (đã duyệt và viết xong 2026-11-13)

Thay cho danh sách 9 bài ở mục 5. Ví dụ xuyên suốt: hệ thống của **ShopNow** (đặt hàng, thanh toán, tồn kho, thông báo) chạy trên nhiều service Spring Boot, PostgreSQL, Redis và một message broker. Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**, không viết lại: replication và sharding (Database 3.3, 4.2), outbox trong Spring (`spring-transactional`), metric và probe của Spring Boot (`spring-boot-production`), bulkhead bằng semaphore (`java-concurrency-toolkit`).

### 20.1 Lộ trình nấc thang (14 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại.

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `system-design-fundamentals` | Hệ thống phân tán nhìn từ một request: DNS, CDN, load balancer, app server, cache, database; yêu cầu chức năng và phi chức năng (latency, throughput, availability); con số độ trễ cần nhớ; ước lượng nhanh dung lượng và QPS | basic | 🆕 | — | Request "xem sản phẩm" đi từ trình duyệt qua DNS, CDN, load balancer, service, cache, database và quay về | 07, 08, 09 |
| 1.2 | `system-design-scaling-basics` | Scale dọc và scale ngang, service stateless, đưa session ra ngoài, load balancer L4/L7, thuật toán phân tải, health check | basic | 🆕 | 1.1 | (1) Load balancer loại instance hỏng nhờ health check; (2) sticky session so với session trong Redis khi một instance chết | 01, 02 |
| 1.3 | `system-design-caching` | Cache-aside, read-through, write-through, write-behind; TTL và invalidation; cache stampede, hot key; CDN | basic | 🆕 | 1.1 | (1) Cache-aside: trúng và trượt cache; (2) cache stampede khi khoá nóng hết hạn và cách chỉ cho một request nạp lại | 10, 11, 12, 23 |
| 1.4 | `system-design-communication` | Gọi đồng bộ (REST, gRPC) và bất đồng bộ (message queue); timeout ở mọi lời gọi mạng; chuỗi gọi dài làm cộng dồn độ trễ và lỗi | basic | 🆕 | 1.1 | (1) Đặt hàng gọi đồng bộ ba service, một service chậm; (2) cùng luồng qua hàng đợi, service xử lý sau | 13, 14 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `system-design-idempotency` | Idempotency key cho API, lưu kết quả lần đầu, xử lý hai request cùng khoá đồng thời; idempotent consumer cho message trùng | intermediate | 🆕 | 1.4 | (1) Client timeout rồi gửi lại, server trả kết quả cũ; (2) hai request cùng khoá tới đồng thời, ràng buộc unique chặn một bên | 03, 15 |
| 2.2 | `system-design-message-queues` | Queue và pub/sub, ack, giao lại khi consumer chết, dead letter queue, thứ tự theo khoá, backpressure; at-most/at-least/exactly-once | intermediate | 🆕 | 1.4, 2.1 | (1) Consumer chết trước khi ack, message được giao lại; (2) message lỗi lặp lại bị chuyển sang DLQ | 16, 17, 18 |
| 2.3 | `system-design-resilience` | Timeout, retry với backoff và jitter, retry storm, circuit breaker (closed/open/half-open), bulkhead, fallback; Resilience4j trong Spring Boot | intermediate | 🆕 | 1.4 | (1) Circuit breaker mở khi dịch vụ lỗi rồi thử lại ở half-open; (2) retry đồng loạt làm dịch vụ đang hồi phục sập lại, so với backoff có jitter | 19, 20, 21 |
| 2.4 | `system-design-consistent-hashing` | Phân phối khoá cho cụm cache/database: `hash mod N` và vì sao thêm node làm xáo trộn mọi khoá; consistent hashing, virtual node, replication trên vòng | intermediate | 🆕 | 1.3 | (1) Thêm node: chỉ một phần khoá di chuyển; (2) tra khoá trên vòng hash có virtual node | 22 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `system-design-consistency-cap` | CAP và PACELC, các mô hình nhất quán (linearizable, read-your-writes, causal, eventual), quorum `R + W > N`, chọn CP hay AP cho từng chức năng của ShopNow | advanced | 🆕 | 2.4, Database 3.3 | (1) Mạng bị chia cắt: hệ CP từ chối ghi, hệ AP nhận ghi rồi lệch; (2) đọc và ghi theo quorum | 05, 24, 25 |
| 3.2 | `system-design-saga-outbox` | Giao dịch trải nhiều service: vì sao 2PC ít dùng, saga choreography và orchestration, compensation, transactional outbox, CDC | advanced | 🆕 | 2.1, 2.2 | (1) Saga đặt hàng điều phối: thanh toán lỗi kéo theo bù trừ tồn kho; (2) outbox: ghi cùng transaction, relay gửi sau | 04, 26 |
| 3.3 | `system-design-observability` | Log, metric, trace; OpenTelemetry và truyền trace context; RED/USE; SLI, SLO, error budget, cảnh báo theo burn rate | advanced | 🆕 | 1.4 | (1) Trace của một request đặt hàng qua ba service; (2) cảnh báo khi error budget cháy nhanh | 27, 28 |
| 3.4 | `system-design-interview-approach` | Quy trình giải một bài system design (yêu cầu, ước lượng, API, mô hình dữ liệu, thiết kế tổng thể, đi sâu, điểm nghẽn), áp dụng trọn vẹn cho bài URL shortener | advanced | 🆕 | 1.1–2.4 | (1) Tạo link rút gọn; (2) chuyển hướng với cache và đếm lượt truy cập bất đồng bộ | 29, 30 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `distributed-rate-limiter` | Thuật toán (fixed window, sliding window, token bucket, leaky bucket), rate limiter phân tán trên Redis bằng Lua, giới hạn nhiều tầng, xử lý khi Redis lỗi | expert | ♻️ | 1.3, 2.3 | (1) Token bucket nguyên tử bằng Lua trên Redis; (2) gateway nhiều node: kiểm tra cục bộ rồi toàn cục | 06, 31 |
| 4.2 | `system-design-flash-sale` | Case study flash sale: chống bán vượt, giữ chỗ tồn kho có hạn, hàng đợi tạo đơn, khoá nóng, bảo vệ database, thanh toán quá hạn | expert | 🆕 | 2.2, 3.2, 4.1 | (1) Request mua: trừ suất trên Redis, xếp hàng tạo đơn; (2) khách không thanh toán kịp: giải phóng suất | 32, 33, 34 |

### 20.2 Danh sách 34 câu hỏi

**Hạn mức:** 34 câu = 9 Junior + 11 Middle + 9 Senior + 5 Senior+. Câu `q-system-design-01` → `06` giữ nguyên id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-system-design-01 | Scale dọc và scale ngang khác nhau thế nào? Vì sao service cần stateless? ⭐ | 1.2 |
| q-system-design-07 | Một request từ trình duyệt tới database đi qua những thành phần nào? | 1.1 |
| q-system-design-08 | Latency, throughput, availability khác nhau thế nào? 99,9% availability cho phép bao lâu ngừng hoạt động mỗi tháng? | 1.1 |
| q-system-design-09 | Ước lượng nhanh: 10 triệu người dùng mỗi ngày cần bao nhiêu request/giây và bao nhiêu dung lượng lưu trữ? | 1.1 |
| q-system-design-10 | Cache-aside hoạt động thế nào? Khi nào nên và không nên dùng cache? ⭐ | 1.3 |
| q-system-design-11 | Làm mất hiệu lực cache khi dữ liệu thay đổi thế nào? Vì sao thứ tự "cập nhật database, xoá cache" quan trọng? | 1.3 |
| q-system-design-12 | CDN là gì, nên cache gì ở CDN và cache gì ở phía server? | 1.3 |
| q-system-design-13 | Gọi đồng bộ và giao tiếp bất đồng bộ qua hàng đợi khác nhau thế nào? Khi nào dùng cách nào? ⭐ | 1.4 |
| q-system-design-14 | Vì sao mọi lời gọi qua mạng phải có timeout? Chọn giá trị timeout thế nào? | 1.4 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-system-design-02 | Load balancer L4 và L7 khác nhau ra sao? Chọn thuật toán và xử lý health check thế nào? | 1.2 |
| q-system-design-03 | Thiết kế idempotency cho API thanh toán: tránh trừ tiền hai lần khi client retry. ⭐ | 2.1 |
| q-system-design-15 | Consumer nhận cùng một message hai lần: làm sao xử lý đúng một lần về mặt nghiệp vụ? | 2.1 |
| q-system-design-16 | At-most-once, at-least-once, exactly-once khác nhau thế nào? "Exactly-once" thực tế đạt được ra sao? | 2.2 |
| q-system-design-17 | Queue và pub/sub khác nhau thế nào? Ack, giao lại và dead letter queue hoạt động ra sao? | 2.2 |
| q-system-design-18 | Làm sao giữ thứ tự xử lý message của cùng một đơn hàng khi có nhiều consumer? | 2.2 |
| q-system-design-19 | Retry với exponential backoff và jitter: vì sao retry có thể làm sập hệ thống đang hồi phục? ⭐ | 2.3 |
| q-system-design-20 | Circuit breaker hoạt động thế nào? Ba trạng thái và cách chọn ngưỡng? | 2.3 |
| q-system-design-21 | Bulkhead và fallback là gì? Khi nào trả kết quả dự phòng, khi nào phải báo lỗi? | 2.3 |
| q-system-design-22 | Consistent hashing giải quyết vấn đề gì của `hash mod N`? Virtual node để làm gì? | 2.4 |
| q-system-design-23 | Cache stampede và hot key là gì? Phòng tránh thế nào? | 1.3 |

**Senior (`advanced`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-system-design-04 | Saga pattern: choreography và orchestration khác nhau thế nào? Xử lý compensation ra sao? ⭐ | 3.2 |
| q-system-design-05 | Giải thích CAP và PACELC. Cho ví dụ hệ CP và AP. ⭐ | 3.1 |
| q-system-design-24 | Strong consistency, read-your-writes, eventual consistency khác nhau thế nào? Chức năng nào của một sàn thương mại điện tử cần mức nào? | 3.1 |
| q-system-design-25 | Quorum `R + W > N` đảm bảo điều gì và không đảm bảo điều gì? | 3.1 |
| q-system-design-26 | Vì sao 2PC ít được dùng giữa các microservice? Transactional outbox và CDC thay thế thế nào? | 3.2 |
| q-system-design-27 | Log, metric, trace khác nhau và bổ sung cho nhau thế nào? Trace context được truyền qua các service ra sao? | 3.3 |
| q-system-design-28 | SLI, SLO, error budget là gì? Đặt cảnh báo theo burn rate thế nào? | 3.3 |
| q-system-design-29 | Thiết kế dịch vụ rút gọn URL. ⭐ | 3.4 |
| q-system-design-30 | Trong 45 phút phỏng vấn system design, bạn đi qua những bước nào? | 3.4 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-system-design-06 | Thiết kế distributed rate limiter cho API gateway nhiều node. ⭐ | 4.1 |
| q-system-design-31 | So sánh fixed window, sliding window, token bucket, leaky bucket: chọn thuật toán nào cho API công khai? | 4.1 |
| q-system-design-32 | Thiết kế hệ thống flash sale bán 1.000 sản phẩm cho 1 triệu người mà không bán vượt. ⭐ | 4.2 |
| q-system-design-33 | Hàng chục nghìn request mỗi giây vào cùng một sản phẩm (khoá nóng): xử lý thế nào ở cache và database? | 4.2 |
| q-system-design-34 | Giữ chỗ tồn kho có thời hạn khi khách chưa thanh toán: thiết kế thế nào để không giữ mãi và không bán vượt? | 4.2 |

### 20.3 Việc kỹ thuật kèm theo

- Validator: thêm `"system-design": {"basic": 9, "intermediate": 11, "advanced": 9, "expert": 5}` vào `TOPIC_LEVEL_QUOTA`.
- Bài seed `distributed-rate-limiter` viết lại theo khung chuẩn, giữ slug và id.
- Sau khi viết xong: chạy validator, chép nội dung vào container backend, kiểm tra hiển thị sơ đồ trên web. Mobile làm sau khi hoàn thành web.

**Kết quả (2026-11-13):** đã viết 14 bài (13 bài mới, viết lại `distributed-rate-limiter` giữ slug và id), mỗi bài có mục 3 và mục 4 đạt mức tối thiểu theo level và 2–3 sơ đồ động; 34 câu hỏi (rà soát và gắn bài cho 6 câu cũ, thêm 28 câu); thêm hạn mức `system-design` vào validator; validator 0 lỗi, không còn cảnh báo cho chủ đề này; đã deploy web. Ghi chú: các bài nấc nền (`basic`) dài khoảng 4.700–5.000 từ, vượt nhẹ mức tham khảo 4.000 từ do yêu cầu mục 3–4 chi tiết. Mobile làm sau.

### 20.4 Mở rộng 10 bài (2026-11-22)

Theo yêu cầu: thêm 10 bài System Design không trùng các bài đã có (kể cả bài ở chủ đề Database, Redis, Kafka, Spring), phân bố 2 cơ bản, 3 trung cấp, 3 nâng cao, 2 chuyên gia. **Riêng đợt này không bắt buộc theo khung mục 1.1–1.5 của `ARTICLE_WRITING_RULES.md`**: mỗi bài tự chọn cấu trúc hợp với nội dung và cấp độ (case study đi theo trình tự phỏng vấn: yêu cầu, ước lượng, kiến trúc, đi sâu, sự cố). Vẫn giữ ràng buộc của validator: lead, `## N.` đánh số, `## Key takeaways` cuối bài, callout `:::interview`.

| # | slug | Nội dung | level | Câu hỏi |
|---|---|---|---|---|
| 5.1 | `system-design-api-design` | API là hợp đồng (Hyrum's Law), tài nguyên và ngữ nghĩa HTTP, quy ước dữ liệu, phân trang offset và cursor, RFC 9457 Problem Details, job resource, tiến hoá và versioning | basic | 35 |
| 5.2 | `system-design-webhooks` | Webhook thay polling, outbox, thử lại có backoff, cô lập endpoint, ký HMAC và chống phát lại, chặn SSRF, phía nhận chống trùng | basic | 36 |
| 5.3 | `system-design-id-generation` | Auto-increment, UUIDv4, UUIDv7, Snowflake (đồng hồ chạy lùi, lease worker id), cấp phát theo dải | intermediate | 37 |
| 5.4 | `system-design-probabilistic-structures` | Bloom filter, HyperLogLog, Count-Min Sketch và top-K, cách chọn kích thước, gộp sketch giữa nhiều instance | intermediate | 38 |
| 5.5 | `system-design-notification-system` | Case study thông báo đa kênh: ưu tiên tách hàng đợi, chống trùng, preference, quiet hours, lỗi nhà cung cấp | intermediate | 39 |
| 5.6 | `system-design-consensus-leader-election` | Quorum, Raft, kích thước cụm, lease và fencing token, row lease trên PostgreSQL, Kubernetes Lease | advanced | 40 |
| 5.7 | `system-design-news-feed` | Case study feed: fan-out on write/read, mô hình lai cho celebrity, timeline Redis, phân trang, xếp hạng, lọc lúc đọc | advanced | 41 |
| 5.8 | `system-design-event-sourcing-cqrs` | Event store trên PostgreSQL, ghi có kiểm tra phiên bản, snapshot, projection và checkpoint, tiến hoá schema, crypto-shredding | advanced | 42 |
| 5.9 | `system-design-payment-ledger` | Case study sổ cái bút toán kép, giữ tiền, account nóng, máy trạng thái PSP có UNKNOWN, đối soát ba lớp | expert | 43 |
| 5.10 | `system-design-ride-hailing` | Case study gọi xe: geohash, quadtree, S2, H3, location service trạng thái mềm, ghép theo ETA, CAS lời mời, ghép theo lô | expert | 44 |

Chủ đề realtime (polling, SSE, WebSocket) được cân nhắc nhưng bỏ vì trùng bài `spring-realtime-sse-websocket`; thay bằng bài webhook.

**Hạn mức mới:** 44 câu = 11 Junior + 14 Middle + 12 Senior + 7 Senior+ (thêm `q-system-design-35` → `44`, mỗi bài một câu); đã cập nhật `TOPIC_LEVEL_QUOTA` trong validator. Các bài cũ liên quan được thêm liên kết ngược trong `relatedArticles`. Trắc nghiệm giữ nguyên 50 câu.

---

## 21. Chi tiết chủ đề Security (đã duyệt và viết xong 2026-11-13)

Thay cho danh sách 8 bài ở mục 6. Ví dụ xuyên suốt: **ShopNow** (web SPA, ứng dụng mobile, API đối tác, các service Spring Boot 3 / Spring Security 6, PostgreSQL, Redis, Kafka). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**: filter chain của Servlet (`spring-mvc-rest-basics`), proxy cho method security (`spring-aop-proxy`), truyền `SecurityContext` sang thread khác (`spring-concurrency-models`), rate limiter (`distributed-rate-limiter`), idempotency (`system-design-idempotency`), observability (`system-design-observability`).

Hiện trạng: 1 bài seed `oauth2-pkce` (~890 từ, không theo khung chuẩn) và 6 câu `q-security-01 → 06` (2 câu đã gắn bài). Spring Security không có bài riêng ở chủ đề Spring (mục 16 đã chuyển sang đây).

### 21.1 Lộ trình nấc thang (14 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `security-fundamentals` | Bảo mật cho backend nhìn tổng thể: CIA, xác thực và phân quyền, bề mặt tấn công, phòng thủ nhiều lớp, quyền tối thiểu, mặc định an toàn, kiểm tra đầu vào ở biên, không tin client | basic | 🆕 | — | (1) Request đặt hàng đi qua các lớp phòng thủ (TLS, xác thực, phân quyền, kiểm tra dữ liệu, quyền database); (2) kẻ tấn công sửa id đơn trong URL bị chặn ở lớp phân quyền | 07, 08 |
| 1.2 | `password-storage` | Hash, mã hoá, encoding khác nhau; salt, pepper; hàm băm chậm (bcrypt, scrypt, Argon2, PBKDF2); `DelegatingPasswordEncoder` và nâng cấp hash; brute force, credential stuffing, khoá tài khoản, giới thiệu MFA | basic | ♻️¹ | 1.1 | (1) Đăng ký và đăng nhập: băm với salt, so sánh hằng thời gian; (2) nâng cấp hash bcrypt → Argon2 lúc người dùng đăng nhập | 01, 09, 14 |
| 1.3 | `session-authentication` | Xác thực bằng session: cookie phiên, `HttpOnly`, `Secure`, `SameSite`, session fixation, hết hạn và đăng xuất, session dùng chung trong Redis (Spring Session) | basic | 🆕 | 1.2, Spring: REST API | (1) Đăng nhập tạo session, request sau gửi cookie; (2) session fixation: đổi session id sau khi đăng nhập chặn kẻ tấn công | 10, 11 |
| 1.4 | `https-tls-basics` | HTTPS bảo vệ gì và không bảo vệ gì; bắt tay TLS 1.3; chứng chỉ, chuỗi CA, kiểm tra tên miền; HSTS; kết thúc TLS ở load balancer | basic | 🆕 | 1.1 | (1) Bắt tay TLS 1.3; (2) kẻ đứng giữa dùng chứng chỉ giả bị client từ chối | 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `jwt-token-auth` | Token tự chứa: cấu trúc JWT, ký HS256 và RS256/ES256, các claim phải kiểm tra, access và refresh token, xoay vòng refresh token, thu hồi (TTL ngắn, danh sách chặn, phiên bản token), lưu token phía trình duyệt | intermediate | 🆕 | 1.3 | (1) Đăng nhập nhận access + refresh token, gọi API, resource server kiểm tra chữ ký qua JWKS; (2) xoay vòng refresh token và phát hiện token cũ bị dùng lại | 02, 15, 16 |
| 2.2 | `spring-security-architecture` | Kiến trúc Spring Security 6: `DelegatingFilterProxy`, `FilterChainProxy`, nhiều `SecurityFilterChain`, `AuthenticationManager` và provider, `SecurityContextHolder`, `ExceptionTranslationFilter`, `AuthorizationFilter`, method security, test với `spring-security-test` | intermediate | 🆕 | 2.1, Spring: REST API, AOP proxy | (1) Request mang JWT đi qua filter chain tới controller; (2) request thiếu quyền: 401 và 403 sinh ra ở đâu | 17, 18, 19 |
| 2.3 | `oauth2-pkce` | OAuth2: vai trò, các grant (authorization code + PKCE, client credentials, device code; vì sao bỏ implicit và password), `state`, redirect URI, scope, BFF cho SPA; Spring Security OAuth2 Client và Resource Server | intermediate | ♻️ | 2.1 | (1) Authorization code + PKCE từ SPA qua authorization server; (2) kẻ tấn công chặn được code nhưng không có `code_verifier` | 03, 20 |
| 2.4 | `authorization-models` | Phân quyền: RBAC, ABAC, ReBAC; kiểm tra quyền sở hữu và IDOR; cô lập dữ liệu nhiều tenant; `@PreAuthorize` với bean kiểm tra quyền, lọc dữ liệu ở truy vấn, row-level security của PostgreSQL | intermediate | 🆕 | 2.2 | (1) Người bán A đọc đơn của người bán B: kiểm tra sở hữu chặn lại; (2) quyết định theo chính sách: điểm thực thi gọi điểm quyết định với thuộc tính | 21, 22 |
| 2.5 | `web-security-xss-csrf-cors` | Bảo mật phía trình duyệt cho API: XSS (stored, reflected, DOM), mã hoá đầu ra, CSP; CSRF và cookie `SameSite`, CSRF token trong Spring Security; CORS và preflight, cấu hình sai nguy hiểm; security headers | intermediate | 🆕 | 1.3, 2.2 | (1) CSRF: trang độc gửi request kèm cookie, bị chặn bởi token / SameSite; (2) CORS preflight giữa SPA và API | 04, 23 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `oidc-sso` | OpenID Connect: ID token và access token, discovery, JWKS và xoay khoá, `nonce`, UserInfo; SSO qua nhiều ứng dụng; đăng xuất (RP-initiated, back-channel); `oauth2Login` trong Spring Security; liên kết tài khoản | advanced | 🆕 | 2.3 | (1) SSO: đăng nhập ở ứng dụng thứ nhất, vào ứng dụng thứ hai không cần nhập lại; (2) back-channel logout đóng phiên ở mọi ứng dụng | 24, 25 |
| 3.2 | `owasp-injection-ssrf` | OWASP Top 10 cho backend Java: SQL injection (JPQL, native, `ORDER BY` động), command / LDAP / log injection, SSRF và metadata cloud, path traversal, XXE, deserialization không an toàn, mass assignment; kiểm tra đầu vào theo danh sách cho phép | advanced | 🆕 | 2.4, 2.5, Database: index, JPA | (1) SQL injection qua tham số sắp xếp, chặn bằng danh sách cột cho phép; (2) SSRF: tính năng "nhập URL ảnh" bị dùng gọi metadata cloud và bị chặn | 05, 26, 27 |
| 3.3 | `cryptography-secrets` | Mã hoá cho ứng dụng: đối xứng (AES-GCM, nonce), bất đối xứng, chữ ký số, HMAC; envelope encryption với KMS; xoay khoá; mã hoá cột dữ liệu nhạy cảm; quản lý bí mật (Vault, secret manager, Spring Cloud Vault), bí mật động, không để bí mật trong git | advanced | 🆕 | 1.4, 2.1 | (1) Envelope encryption: mã hoá số tài khoản bằng data key, data key do KMS bọc; (2) service lấy thông tin đăng nhập database động từ Vault và gia hạn lease | 28, 29, 30 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `service-to-service-security` | Bảo mật giữa các service: zero trust, mTLS, workload identity (SPIFFE/SPIRE, service mesh), client credentials, truyền danh tính người dùng (token exchange RFC 8693), kiểm tra token ở gateway và ở từng service | expert | 🆕 | 2.3, 3.3, System Design: communication | (1) mTLS với SVID do SPIRE cấp và tự xoay; (2) gateway đổi token người dùng thành token hẹp quyền cho service phía sau | 06, 31, 32 |
| 4.2 | `threat-modeling-secure-sdlc` | Thiết kế an toàn: threat modeling STRIDE cho luồng thanh toán, audit log, phát hiện và ứng phó sự cố (lộ bí mật, chiếm tài khoản), chuỗi cung ứng phần mềm (quét phụ thuộc, SBOM, ký artifact), bảo mật trong CI/CD | expert | 🆕 | 3.2, 3.3 | (1) Phân tích STRIDE trên luồng thanh toán: từng bước, mối đe doạ, biện pháp; (2) ứng phó khi khoá API bị lộ trên git: thu hồi, xoay, điều tra | 33, 34 |

¹ Bài 1.2 không có bản seed; ghi ♻️ chỉ vì câu `q-security-01` đã có. Thực tế là bài mới.

So với kế hoạch ban đầu (8 bài): thêm 3 bài nền (1.1, 1.3, 1.4) để Junior có đường vào; tách JWT (2.1) khỏi bài xác thực; thêm bài phân quyền (2.4); tách OWASP thành phần phía trình duyệt (2.5, Middle) và phần phía server (3.2, Senior); thêm bài threat modeling và quy trình an toàn (4.2). Tổng 14 bài.

### 21.2 Danh sách 34 câu hỏi

**Hạn mức:** 34 câu = 9 Junior + 11 Middle + 9 Senior + 5 Senior+. Câu `q-security-01` → `06` giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-security-01 | Lưu mật khẩu an toàn thế nào? bcrypt, scrypt, Argon2 và salt/pepper là gì? ⭐ *(có sẵn)* | 1.2 |
| q-security-07 | Authentication và authorization khác nhau thế nào? CIA là gì? ⭐ | 1.1 |
| q-security-08 | Phòng thủ nhiều lớp và quyền tối thiểu áp dụng cho một backend Spring Boot thế nào? | 1.1 |
| q-security-09 | Hash, mã hoá và encoding khác nhau thế nào? Vì sao không "mã hoá" mật khẩu? | 1.2 |
| q-security-14 | Brute force và credential stuffing là gì? Bảo vệ endpoint đăng nhập thế nào? | 1.2 |
| q-security-10 | Xác thực bằng session cookie hoạt động thế nào? `HttpOnly`, `Secure`, `SameSite` để làm gì? ⭐ | 1.3 |
| q-security-11 | Session fixation là gì và chống ra sao? | 1.3 |
| q-security-12 | HTTPS bảo vệ được gì và không bảo vệ được gì? Tóm tắt bắt tay TLS. ⭐ | 1.4 |
| q-security-13 | Chứng chỉ số và chuỗi CA được kiểm tra thế nào? HSTS để làm gì? | 1.4 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-security-02 | JWT stateless có nhược điểm gì? Làm sao thu hồi token? ⭐ *(có sẵn, chuyển sang bài 2.1)* | 2.1 |
| q-security-03 | OAuth2 Authorization Code + PKCE hoạt động thế nào và vì sao thay Implicit flow? ⭐ *(có sẵn)* | 2.3 |
| q-security-15 | Cấu trúc JWT, HS256 và RS256 khác nhau ra sao? Resource server phải kiểm tra những gì? ⭐ | 2.1 |
| q-security-16 | Access token và refresh token: vì sao tách hai loại, xoay vòng refresh token, lưu ở đâu trên trình duyệt? | 2.1 |
| q-security-17 | Spring Security filter chain hoạt động thế nào từ lúc request tới controller? ⭐ | 2.2 |
| q-security-18 | 401 và 403 khác nhau thế nào? Spring Security sinh ra chúng ở đâu? | 2.2 |
| q-security-19 | `@PreAuthorize` hoạt động thế nào? Vì sao gọi nội bộ trong cùng class không được kiểm tra? | 2.2 |
| q-security-20 | Các grant type của OAuth2: khi nào dùng client credentials, device code? Vì sao bỏ password grant? | 2.3 |
| q-security-21 | RBAC, ABAC, ReBAC khác nhau thế nào? IDOR là gì và chống ra sao? ⭐ | 2.4 |
| q-security-22 | Cô lập dữ liệu giữa các tenant trong hệ thống nhiều khách hàng thế nào? | 2.4 |
| q-security-23 | CORS hoạt động thế nào? Preflight là gì, cấu hình sai nào nguy hiểm? | 2.5 |

**Senior (`advanced`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-security-04 | CSRF, XSS và CORS khác nhau thế nào? Phòng chống từng loại ra sao? ⭐ *(có sẵn, gắn bài 2.5)* | 2.5 |
| q-security-05 | Chống SQL injection khi dùng JPA/Hibernate. Chỗ nào vẫn bị tiêm? ⭐ *(có sẵn)* | 3.2 |
| q-security-24 | OpenID Connect khác OAuth2 ở đâu? ID token và access token dùng vào việc gì? ⭐ | 3.1 |
| q-security-25 | SSO hoạt động thế nào qua nhiều ứng dụng? Đăng xuất toàn bộ (back-channel logout) ra sao? | 3.1 |
| q-security-26 | SSRF là gì? Vì sao nguy hiểm trên cloud và chống thế nào? | 3.2 |
| q-security-27 | Deserialization không an toàn, mass assignment, path traversal: nhận diện và phòng tránh trong Java. | 3.2 |
| q-security-28 | Mã hoá đối xứng và bất đối xứng khác nhau thế nào? Vì sao dùng AES-GCM, nonce dùng lại gây hậu quả gì? | 3.3 |
| q-security-29 | Envelope encryption và KMS hoạt động thế nào? Xoay khoá ra sao? | 3.3 |
| q-security-30 | Quản lý bí mật (mật khẩu database, API key) trong ứng dụng Spring Boot thế nào cho an toàn? ⭐ | 3.3 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-security-06 | Bảo mật service-to-service: mTLS và workload identity (SPIFFE) hoạt động thế nào? *(có sẵn)* | 4.1 |
| q-security-31 | Zero trust là gì? Truyền danh tính người dùng qua nhiều service thế nào (token exchange)? | 4.1 |
| q-security-32 | Kiểm tra token ở API gateway hay ở từng service? Thiết kế xác thực cho hệ thống microservice. | 4.1 |
| q-security-33 | Thực hiện threat modeling (STRIDE) cho luồng thanh toán thế nào? ⭐ | 4.2 |
| q-security-34 | Khoá API bị lộ lên git công khai: bạn xử lý thế nào? Bảo vệ chuỗi cung ứng phần mềm ra sao? | 4.2 |

### 21.3 Việc kỹ thuật kèm theo

- Validator: thêm `"security": {"basic": 9, "intermediate": 11, "advanced": 9, "expert": 5}` vào `TOPIC_LEVEL_QUOTA`.
- Bài seed `oauth2-pkce` viết lại theo khung chuẩn, giữ slug và id.
- Sau khi viết xong: chạy validator, chép nội dung vào container backend, kiểm tra hiển thị sơ đồ trên web. Mobile làm sau khi hoàn thành web.

**Kết quả (2026-11-13):** đã viết 14 bài (13 bài mới, viết lại `oauth2-pkce` giữ slug và id), mỗi bài có mục 3 và mục 4 đạt mức tối thiểu theo level và 2 sơ đồ động; 34 câu hỏi (rà soát và gắn bài cho 6 câu cũ, sửa ví dụ code sai ở `q-security-05`, thêm 28 câu); thêm hạn mức `security` vào validator. Validator: quy tắc "không HTML thô" nay bỏ qua khối code và inline code (để ví dụ payload XSS trong code được phép), vẫn chặn HTML thật trong văn bản. Validator 0 lỗi, không còn cảnh báo cho chủ đề này; đã deploy web. Ghi chú: các bài nấc nền (`basic`) dài khoảng 4.300–5.400 từ, vượt mức tham khảo 4.000 từ do yêu cầu mục 3–4 chi tiết. Mobile làm sau.

---

## 22. Chi tiết chủ đề Kafka (đã duyệt và viết xong 2026-11-13)

Thay cho danh sách 8 bài ở mục 7. Ví dụ xuyên suốt: **ShopNow** (order-service phát sự kiện `order-events`; payment, inventory, notification, analytics, search-indexer tiêu thụ; Spring Boot 3, Spring Kafka 3.x, Apache Kafka 3.9/4.x chạy KRaft, PostgreSQL). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**: khái niệm message queue chung, so sánh queue và pub/sub (`system-design-message-queues`), idempotency (`system-design-idempotency`), saga và outbox ở mức kiến trúc (`system-design-saga-outbox`), observability (`system-design-observability`), ACL và mTLS cho Kafka (`service-to-service-security`), transaction trong Spring (`spring-transactional`).

**Trọng tâm riêng của chủ đề này (theo yêu cầu):** bài toán thực tế và sai lầm trên production. Cụ thể:

- Mỗi bài có mục Bẫy viết theo dạng **sự cố**: triệu chứng quan sát được → nguyên nhân gốc → cách khắc phục ngay → cách phòng ngừa (cấu hình, test, cảnh báo). Tối thiểu 4 sự cố mỗi bài.
- Mục Sử dụng gắn với bài toán ShopNow cụ thể (gửi email xác nhận, trừ kho, đồng bộ tìm kiếm, tính doanh thu), có lệnh CLI và metric để kiểm chứng.
- Thêm hai bài chuyên về bài toán thực tế (3.5) và tổng hợp sự cố production dạng post-mortem (4.2).

Hiện trạng: 1 bài seed `kafka-exactly-once` (không theo khung chuẩn) và 6 câu `q-kafka-01 → 06` (3 câu đã gắn bài).

### 22.1 Lộ trình nấc thang (15 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `kafka-fundamentals` | Kafka là log phân tán: broker, cluster, topic, partition, offset, replication factor, consumer group, retention; message không mất khi đọc; Kafka và RabbitMQ khác nhau, khi nào chọn cái nào; tạo topic và đọc ghi bằng CLI | basic | 🆕 | System Design: message queue | (1) Producer ghi vào partition theo key, hai consumer group đọc độc lập theo offset riêng; (2) thêm consumer vào group, partition được chia lại | 01, 07, 08 |
| 1.2 | `spring-kafka-basics` | Spring Kafka: `KafkaTemplate`, `@KafkaListener`, serializer/deserializer (String, JSON, kiểu dữ liệu và trusted packages), key, cấu hình Spring Boot tối thiểu, concurrency của listener, test với Testcontainers / `@EmbeddedKafka`. Sai lầm: gửi không chờ kết quả, quên key, `concurrency` lớn hơn số partition | basic | 🆕 | 1.1, Spring: REST API | (1) `send()` bất đồng bộ: record qua serializer, partitioner, batch, broker trả ack, callback; (2) listener container: poll, gọi `@KafkaListener`, commit | 09, 10, 11 |
| 1.3 | `kafka-offset-commit` | Offset và commit: `__consumer_offsets`, auto commit chạy lúc nào, commit thủ công (`AckMode`), at-most-once và at-least-once, `auto.offset.reset`, đọc lại và reset offset bằng CLI. Sai lầm: commit trước khi xử lý, group mới với `latest` bỏ sót message, reset nhầm về `earliest` gửi lại hàng loạt email | basic | 🆕 | 1.2 | (1) Consumer chết sau khi xử lý, trước khi commit: message bị xử lý lại; (2) commit trước khi xử lý rồi chết: message bị mất | 12, 13, 14 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `kafka-producer-reliability` | Producer không mất message: `acks`, `min.insync.replicas`, `retries`, `delivery.timeout.ms`, idempotent producer (PID, sequence number), `max.in.flight.requests.per.connection`, batching (`linger.ms`, `batch.size`), nén, `buffer.memory` và `max.block.ms`. Sai lầm: `acks=1` mất dữ liệu khi leader chết, `send().get()` trong vòng lặp, buffer đầy làm treo thread xử lý request | intermediate | 🆕 | 1.2, 1.3 | (1) `acks=all`: leader chờ các replica trong ISR rồi mới trả ack; (2) retry sau khi mất ack: không idempotent ghi trùng, có idempotent broker bỏ bản trùng theo sequence | 02, 15, 16 |
| 2.2 | `kafka-consumer-rebalancing` | Consumer group bên trong: group coordinator, heartbeat, `session.timeout.ms`, `max.poll.interval.ms`, `max.poll.records`; chiến lược gán partition; eager và cooperative rebalance; static membership (`group.instance.id`); giao thức consumer mới KIP-848 (Kafka 4.0). Sai lầm: xử lý chậm bị đá khỏi group gây rebalance liên tục, deploy rolling làm group dừng nhiều lần | intermediate | 🆕 | 1.3 | (1) Xử lý một batch quá `max.poll.interval.ms`: consumer bị loại, rebalance, batch bị xử lý lại; (2) cooperative rebalance chỉ thu hồi partition cần chuyển | 03, 19, 20 |
| 2.3 | `kafka-partitioning-ordering` | Partition và thứ tự: partitioner mặc định (hash key, sticky khi không có key), chọn key theo thực thể, chọn số partition, thêm partition làm đổi vị trí key, hot partition và key bị lệch, thứ tự khi retry, xử lý song song mà vẫn giữ thứ tự theo key | intermediate | 🆕 | 2.1, 2.2 | (1) Sự kiện cùng `orderId` vào cùng partition, xử lý đúng thứ tự; (2) tăng số partition: sự kiện mới của một đơn sang partition khác và bị xử lý trước sự kiện cũ | 04, 21 |
| 2.4 | `kafka-storage-retention` | Kafka lưu dữ liệu thế nào: segment, file index, retention theo thời gian và dung lượng, log compaction, tombstone, `cleanup.policy`; vì sao Kafka nhanh (ghi tuần tự, page cache, zero-copy, batching). Sai lầm: retention ngắn hơn thời gian consumer dừng (offset out of range), topic compact gửi message không key, đầy đĩa broker | intermediate | 🆕 | 1.1 | (1) Ghi nối vào segment đang mở, cuộn segment, xoá segment hết hạn; (2) compaction giữ bản mới nhất theo key, tombstone xoá key | 17, 18 |
| 2.5 | `kafka-error-handling` | Xử lý lỗi consumer với Spring Kafka: `DefaultErrorHandler`, backoff, ngoại lệ không thử lại, `DeadLetterPublishingRecoverer`, `ErrorHandlingDeserializer` cho poison message, retry không chặn với `@RetryableTopic`, xem và phát lại từ DLT. Sai lầm: retry vô hạn chặn partition, nuốt exception làm mất message, DLT không có ai đọc | intermediate | 🆕 | 1.3, 2.2 | (1) Retry chặn: thử lại tại chỗ 3 lần rồi gửi DLT và commit; (2) retry không chặn: message đi qua topic retry có độ trễ rồi tới DLT | 22, 23 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `kafka-replication-isr` | Replication bên trong: leader và follower, fetch, LEO và high watermark, ISR co giãn (`replica.lag.time.max.ms`), leader epoch và cắt log, chọn leader, unclean leader election, rack awareness; KRaft: controller quorum, metadata log, bỏ ZooKeeper ở Kafka 4.0. Sai lầm: RF=3 với `min.insync.replicas=1`, bật unclean election, ba replica cùng một AZ | advanced | 🆕 | 2.1, 2.4 | (1) Ghi `acks=all`: follower fetch, high watermark tăng, consumer mới thấy message; (2) leader chết: controller chọn leader mới từ ISR, follower cũ cắt log theo leader epoch | 24, 25 |
| 3.2 | `kafka-exactly-once` | Exactly-once trong Kafka: idempotent producer, transaction (transaction coordinator, `__transaction_state`, control marker), `read_committed` và LSO, consume-transform-produce, zombie fencing với `transactional.id` và epoch, EOS trong Spring Kafka; giới hạn khi có hệ thống ngoài (database, gọi API) và cách bù bằng consumer idempotent. Sai lầm: tưởng EOS bao trùm cả database, `transactional.id` ngẫu nhiên, transaction treo giữ LSO làm consumer `read_committed` đứng | advanced | ♻️ | 2.1, 2.5 | (1) Consume-transform-produce trong một transaction: ghi kết quả và offset cùng commit; (2) instance cũ treo rồi sống lại bị fence khi instance mới cùng `transactional.id` khởi tạo | 05, 26 |
| 3.3 | `kafka-event-design-schema` | Thiết kế sự kiện và tiến hoá schema: event notification và event-carried state transfer, kích thước và nội dung event, header, đặt tên topic; JSON, Avro, Protobuf; Schema Registry, chế độ tương thích (BACKWARD, FORWARD, FULL, TRANSITIVE), thứ tự triển khai producer và consumer khi đổi schema. Sai lầm: đổi tên field phá consumer, xoá field bắt buộc, đưa cả entity JPA vào event | advanced | 🆕 | 1.2, 2.3 | (1) Producer đăng ký schema mới, Registry kiểm tra tương thích và từ chối thay đổi phá vỡ; (2) consumer đọc message với schema id, lấy schema từ Registry và chuyển sang schema của mình | 27, 35 |
| 3.4 | `kafka-outbox-cdc` | Dual write giữa database và Kafka: vì sao gửi trong `@Transactional` vẫn sai; transactional outbox (polling publisher và CDC); Debezium với Kafka Connect: đọc WAL PostgreSQL, snapshot, outbox event router, offset của connector, replication slot. Sai lầm: replication slot làm đầy đĩa PostgreSQL khi connector dừng, đổi schema bảng làm connector lỗi, sự kiện bị gửi lặp sau khi connector khởi động lại | advanced | 🆕 | 3.2, System Design: saga và outbox | (1) Ghi đơn và outbox trong một transaction, Debezium đọc WAL và phát sự kiện; (2) connector khởi động lại từ offset cũ, phát lặp, consumer bỏ bản trùng | 28, 36 |
| 3.5 | `kafka-real-world-problems` | Bài toán thực tế với Kafka: consumer idempotent (bảng đã xử lý, upsert), retry trễ và hẹn giờ (Kafka không có delay queue), message lớn (claim check), request-reply, xử lý song song theo key trong một partition, backfill và phát lại dữ liệu lịch sử không ảnh hưởng luồng chính, fan-out thông báo, giới hạn tốc độ gọi API bên ngoài (pause/resume) | advanced | 🆕 | 2.3, 2.5, 3.2 | (1) Consumer idempotent: message trùng bị bỏ nhờ khoá duy nhất trong cùng transaction với nghiệp vụ; (2) API bên ngoài trả 429: consumer `pause()` partition, chờ, `resume()` mà không bị loại khỏi group | 29, 30 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `kafka-operations-tuning` | Vận hành Kafka: consumer lag (đo, đọc, khi nào báo động), tuning throughput và độ trễ đầu cuối (producer, broker, consumer), chọn số partition và ước lượng dung lượng cluster, metric quan trọng (under-replicated, ISR shrink, request latency, lag), chuyển partition và cân bằng tải, nâng cấp cuốn chiếu, quota | expert | 🆕 | 2.1–2.4, 3.1 | (1) Điều tra lag tăng: từ cảnh báo tới nguyên nhân (consumer chậm, hot partition, rebalance) và xử lý; (2) nâng cấp cuốn chiếu một broker mà không mất ghi | 06, 31, 32 |
| 4.2 | `kafka-production-incidents` | Tổng hợp sự cố Kafka production dạng post-mortem (8–10 ca): rebalance liên tục, poison message chặn partition, mất dữ liệu do `acks=1` và unclean election, hot partition, đầy đĩa broker, reset offset gửi lại hàng triệu email, đổi schema làm consumer chết, buffer producer đầy làm sập API, transaction treo, replication slot của Debezium. Mỗi ca: triệu chứng, dòng thời gian, nguyên nhân gốc, khắc phục, phòng ngừa; danh sách kiểm tra trước khi lên production | expert | 🆕 | 4.1, 3.2, 3.4 | (1) Rebalance liên tục: consumer chậm bị loại, rebalance, xử lý lại, lại chậm; (2) reset offset nhầm: group đọc lại từ đầu, notification gửi lại email, chặn bằng khoá idempotent | 33, 34 |

So với kế hoạch ban đầu (8 bài): thêm 2 bài nền (1.2 Spring Kafka, 1.3 offset và commit) để Junior có đường vào; thêm bài lưu trữ (2.4), bài thiết kế sự kiện và schema (3.3), bài outbox và CDC (3.4), bài bài toán thực tế (3.5) và bài tổng hợp sự cố production (4.2). Bài thứ tự và partition hạ xuống Middle (2.3) vì là kiến thức dùng hằng ngày; câu hỏi `q-kafka-04` vẫn giữ mức Senior. Bài xử lý lỗi consumer cũng hạ xuống Middle (2.5). Tổng 15 bài.

### 22.2 Danh sách 36 câu hỏi

**Hạn mức:** 36 câu = 9 Junior + 11 Middle + 11 Senior + 5 Senior+ (nhiều hơn các chủ đề khác 2 câu Senior vì có 5 bài Senior, mỗi bài cần ≥ 2 câu). Câu `q-kafka-01` → `06` giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-kafka-01 | Giải thích topic, partition, offset và consumer group trong Kafka. ⭐ *(có sẵn)* | 1.1 |
| q-kafka-07 | Kafka khác RabbitMQ thế nào? Khi nào chọn cái nào? ⭐ | 1.1 |
| q-kafka-08 | Số consumer nhiều hơn số partition thì sao? Hai group cùng đọc một topic thì sao? | 1.1 |
| q-kafka-09 | Gửi và nhận message với Spring Kafka thế nào? `KafkaTemplate`, `@KafkaListener`, serializer cấu hình ra sao? | 1.2 |
| q-kafka-10 | Message key dùng để làm gì? Gửi không có key thì chuyện gì xảy ra? | 1.2 |
| q-kafka-11 | Consumer báo lỗi deserialization JSON (kiểu không tin cậy, sai định dạng): nguyên nhân và cách xử lý? | 1.2 |
| q-kafka-12 | Commit offset là gì? Auto commit hoạt động thế nào và có rủi ro gì? ⭐ | 1.3 |
| q-kafka-13 | `auto.offset.reset` = `earliest` và `latest` khác nhau thế nào? Sai lầm hay gặp khi tạo consumer group mới? | 1.3 |
| q-kafka-14 | Làm sao đọc lại message cũ? Reset offset của một consumer group thế nào cho an toàn? | 1.3 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-kafka-02 | Làm sao để không mất message (producer, broker, consumer)? ⭐ *(có sẵn, chuyển sang bài 2.1)* | 2.1 |
| q-kafka-03 | Consumer group rebalance là gì? Nguyên nhân và cách giảm tác động. ⭐ *(có sẵn)* | 2.2 |
| q-kafka-15 | `acks=0/1/all` và `min.insync.replicas` phối hợp thế nào? ⭐ | 2.1 |
| q-kafka-16 | Idempotent producer hoạt động thế nào? Vì sao retry có thể gây trùng hoặc đảo thứ tự? | 2.1 |
| q-kafka-17 | Vì sao Kafka đạt thông lượng cao (ghi tuần tự, page cache, zero-copy, batching)? ⭐ | 2.4 |
| q-kafka-18 | Retention và log compaction khác nhau thế nào? Tombstone là gì? | 2.4 |
| q-kafka-19 | `max.poll.interval.ms`, `session.timeout.ms`, heartbeat khác nhau thế nào? Xử lý chậm bị loại khỏi group thì sửa ra sao? ⭐ | 2.2 |
| q-kafka-20 | Cooperative rebalance và static membership giảm gián đoạn thế nào? | 2.2 |
| q-kafka-21 | Chọn partition key và số partition thế nào? Hot partition xử lý ra sao? ⭐ | 2.3 |
| q-kafka-22 | Xử lý lỗi consumer trong Spring Kafka: retry, dead letter topic, poison message. ⭐ | 2.5 |
| q-kafka-23 | Retry chặn và retry không chặn (`@RetryableTopic`) khác nhau thế nào? Ảnh hưởng tới thứ tự ra sao? | 2.5 |

**Senior (`advanced`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-kafka-04 | Kafka đảm bảo thứ tự message thế nào? Điều gì làm hỏng thứ tự? ⭐ *(có sẵn, chuyển sang bài 2.3)* | 2.3 |
| q-kafka-05 | Kafka có exactly-once không? Triển khai exactly-once đầu cuối thế nào? ⭐ *(có sẵn)* | 3.2 |
| q-kafka-24 | Replication, ISR và high watermark hoạt động thế nào? Unclean leader election có rủi ro gì? ⭐ | 3.1 |
| q-kafka-25 | KRaft thay ZooKeeper thế nào? Controller quorum làm gì? | 3.1 |
| q-kafka-26 | Transaction trong Kafka và zombie fencing: `transactional.id`, epoch, `read_committed`. | 3.2 |
| q-kafka-27 | Thay đổi schema của event mà không làm hỏng consumer thế nào? Schema Registry và các chế độ tương thích. ⭐ | 3.3 |
| q-kafka-35 | Nên đưa gì vào event: event notification hay event-carried state transfer? Thiết kế topic và event ra sao? | 3.3 |
| q-kafka-28 | Lưu database rồi gửi Kafka bị dual write: outbox và CDC giải quyết thế nào? ⭐ | 3.4 |
| q-kafka-36 | Vận hành Debezium: snapshot, replication slot, đổi schema bảng, gửi lặp sau khi khởi động lại. | 3.4 |
| q-kafka-29 | Kafka không có delay queue: làm retry sau 30 phút, gửi nhắc hẹn giờ, xử lý message lớn thế nào? | 3.5 |
| q-kafka-30 | Kafka chỉ đảm bảo at-least-once: làm consumer idempotent thế nào? ⭐ | 3.5 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-kafka-06 | Consumer lag tăng đột biến trong production: điều tra và xử lý thế nào? ⭐ *(có sẵn)* | 4.1 |
| q-kafka-31 | Tuning thông lượng và độ trễ đầu cuối; chọn số partition và ước lượng dung lượng cluster thế nào? | 4.1 |
| q-kafka-32 | Cần giám sát metric nào cho Kafka cluster và consumer? Đặt cảnh báo ra sao? | 4.1 |
| q-kafka-33 | Kể một sự cố Kafka trên production bạn từng gặp hoặc biết: phân tích nguyên nhân và cách phòng tránh. ⭐ | 4.2 |
| q-kafka-34 | Consumer group bị reset offset về đầu và gửi lại hàng triệu thông báo: điều gì sai và thiết kế lại thế nào? | 4.2 |

### 22.3 Việc kỹ thuật kèm theo

- Validator: thêm `"kafka": {"basic": 9, "intermediate": 11, "advanced": 11, "expert": 5}` vào `TOPIC_LEVEL_QUOTA`.
- Bài seed `kafka-exactly-once` viết lại theo khung chuẩn, giữ slug và id.
- Sau khi viết xong: chạy validator, chép nội dung vào container backend, kiểm tra hiển thị sơ đồ trên web. Mobile làm sau khi hoàn thành web.

**Kết quả (2026-11-13):** đã viết 15 bài (14 bài mới, viết lại `kafka-exactly-once` giữ slug và id); mỗi bài có mục 3 và mục 4 đạt mức tối thiểu theo level, 2 sơ đồ động, mục Bẫy viết theo dạng sự cố (triệu chứng, nguyên nhân gốc, khắc phục, phòng ngừa); bài 4.2 gồm 10 post-mortem và checklist trước khi lên production. 36 câu hỏi (rà soát và gắn bài cho 6 câu cũ, sửa mô tả idempotence ở `q-kafka-04`, thêm 30 câu); thêm hạn mức `kafka` vào validator; thêm liên kết hai chiều với `system-design-message-queues` và `system-design-saga-outbox`. Validator 0 lỗi, không còn cảnh báo cho chủ đề này. Ghi chú: các bài nấc nền (`basic`) dài khoảng 4.500–5.500 từ, vượt mức tham khảo 4.000 từ do yêu cầu mục 3–4 chi tiết. Mobile làm sau.

---

## 23. Chi tiết chủ đề Redis (đã duyệt 2026-11-13, viết xong và deploy web 2026-11-14)

Thay cho danh sách 8 bài ở mục 8. Ví dụ xuyên suốt: **ShopNow** (cache sản phẩm, session đăng nhập, giỏ hàng, OTP, bảng xếp hạng, đếm lượt xem, flash sale; Spring Boot 3, Spring Data Redis 3.x với Lettuce, Redis 7.x; ghi chú khác biệt với Redis 8, Valkey và AWS ElastiCache khi có). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**: khái niệm cache và cache-aside ở mức kiến trúc (`system-design-caching`), rate limiter (`distributed-rate-limiter`), cổng tồn kho flash sale (`system-design-flash-sale`), session (`session-authentication`), Kafka khi so sánh với Redis Streams (`kafka-fundamentals`), Spring Boot production (`spring-boot-production`).

**Trọng tâm riêng của chủ đề này (theo yêu cầu):** bài toán thực tế hay gặp và sự cố trên production. Cụ thể:

- Mỗi bài có mục Bẫy viết theo dạng **sự cố**: triệu chứng quan sát được (log, metric, lỗi client) → nguyên nhân gốc → khắc phục ngay → phòng ngừa (cấu hình, test, cảnh báo). Tối thiểu 4 sự cố mỗi bài.
- Mục Sử dụng gắn với bài toán ShopNow cụ thể, có lệnh `redis-cli` (`INFO`, `SLOWLOG`, `LATENCY`, `MEMORY USAGE`, `--bigkeys`...) và metric để kiểm chứng.
- Thêm ba bài chuyên về thực tế: bài toán thiết kế hay gặp (3.4), hot key và big key (4.1), tổng hợp sự cố production dạng post-mortem (4.3).

Hiện trạng: 2 bài (`redis-cluster-hash-slots` ~1.000 từ, không theo khung chuẩn; `redis-distributed-lock` ~6.000 từ, đúng khung nhưng chưa có sơ đồ động) và 6 câu `q-redis-01 → 06` (3 câu chưa gắn bài).

### 23.1 Lộ trình nấc thang (16 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id) · 🔧 giữ bài, bổ sung theo quy tắc mới.

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `redis-fundamentals` | Redis là gì: kho key-value trong bộ nhớ, mô hình client-server, giao thức RESP, `redis-cli`; đặt tên key, TTL (`EXPIRE`, `SET ... EX`), key hết hạn bị xoá lúc nào (lazy và active expiration); Redis so với Memcached và database; giấy phép Redis 7.4/8 và Valkey. Sự cố: `KEYS *` treo server, key không có TTL làm đầy bộ nhớ, dùng Redis làm nơi lưu duy nhất rồi mất dữ liệu khi restart | basic | 🆕 | System Design: caching | (1) Client gửi `SET`/`GET` qua RESP, event loop xử lý tuần tự, trả kết quả; (2) key hết hạn: đọc thấy hết hạn thì xoá (lazy), chu kỳ nền lấy mẫu và xoá (active) | 07, 08, 09 |
| 1.2 | `redis-data-structures` | String, Hash, List, Set, Sorted Set, Bitmap, HyperLogLog, Geo, giới thiệu Stream và JSON; mỗi kiểu một bài toán ShopNow (bộ đếm, giỏ hàng, hàng đợi đơn giản, thẻ sản phẩm, bảng xếp hạng, khách truy cập duy nhất, cửa hàng gần nhất); độ phức tạp của lệnh. Sự cố: lưu cả giỏ hàng thành một chuỗi JSON rồi ghi đè lẫn nhau, `LRANGE 0 -1` / `SMEMBERS` trên tập hàng triệu phần tử, đếm duy nhất bằng Set ngốn bộ nhớ | basic | 🆕 | 1.1 | (1) Bảng xếp hạng: `ZINCRBY` khi có đơn, `ZREVRANGE ... WITHSCORES` lấy top 10; (2) hai request cùng sửa giỏ hàng: chuỗi JSON ghi đè nhau, Hash sửa từng field không mất | 01, 10 |
| 1.3 | `spring-data-redis-basics` | Spring Data Redis: Lettuce và Jedis, `RedisTemplate` và `StringRedisTemplate`, serializer (JDK, String, Jackson), `@Cacheable` với `RedisCacheManager`, TTL và tiền tố key, timeout, pool, test với Testcontainers. Sự cố: key chứa `\xac\xed` do JDK serializer, đổi class làm lỗi deserialization hàng loạt, không đặt timeout làm thread treo khi Redis chậm, cache `null` hoặc cache vĩnh viễn | basic | 🆕 | 1.2, Spring: Spring Boot cơ bản | (1) `@Cacheable` miss: proxy hỏi Redis, gọi method, ghi kết quả với TTL; hit: trả luôn; (2) Lettuce: nhiều thread dùng chung một kết nối, lệnh xếp hàng, Redis chậm thì mọi thread chờ tới timeout | 11, 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `redis-performance-internals` | Vì sao Redis nhanh: dữ liệu trong RAM, event loop một luồng, I/O threads (Redis 6+), cấu trúc dữ liệu tối ưu (listpack, skiplist, intset); round trip và pipelining; lệnh O(N) chặn mọi client (`KEYS`, `HGETALL` hash lớn, `DEL` key lớn so với `UNLINK`, `FLUSHALL` so với `ASYNC`); `SCAN`; `SLOWLOG`, `LATENCY DOCTOR`. Sự cố: vòng lặp 10.000 lệnh `GET` tuần tự làm API chậm, `HGETALL` hash 2 triệu field làm mọi request timeout, script dọn dẹp dùng `KEYS` lúc cao điểm | intermediate | 🆕 | 1.1, 1.2 | (1) Không pipeline: mỗi lệnh một round trip; pipeline: gửi lô, nhận lô; (2) một lệnh O(N) chạy 800 ms, các client khác xếp hàng và timeout | 14, 15, 23 |
| 2.2 | `redis-caching-patterns` | Cache trên Redis đi sâu (phần khái niệm ở System Design): cache-aside, read/write-through, write-behind; giữ cache và database nhất quán (xoá hay cập nhật, trước hay sau commit, race đọc cũ ghi đè, xoá trễ, version); stampede (mutex, làm mới sớm, logical expire), penetration (cache rỗng, Bloom filter), avalanche (TTL ngẫu nhiên, nhiều tầng); cache hai tầng với Caffeine. Sự cố: giá cũ hiển thị nhiều giờ, key hot hết hạn làm database 100% CPU, bot quét id không tồn tại, cả cụm key hết hạn cùng lúc sau deploy | intermediate | 🆕 | 1.3, System Design: caching | (1) Race: đọc miss lấy giá cũ, ghi cập nhật database và xoá cache, request đọc ghi giá cũ vào cache; (2) stampede: một request giữ mutex nạp lại, các request khác chờ hoặc nhận dữ liệu cũ | 02, 16 |
| 2.3 | `redis-atomicity-lua` | Nguyên tử trong Redis: lệnh đơn, `MULTI`/`EXEC` (không rollback), `WATCH` (optimistic locking), Lua `EVAL`/`EVALSHA`, Redis Functions (7.0); bài toán: trừ tồn kho, giữ chỗ, idempotency key với `SET NX`; Lua trong Cluster (mọi key cùng slot); script chạy lâu (`busy-reply-threshold`, `SCRIPT KILL`). Sự cố: đọc rồi ghi ở ứng dụng làm bán vượt, `EXEC` một lệnh lỗi nhưng các lệnh khác vẫn chạy, script có vòng lặp lớn làm Redis không trả lời, `NOSCRIPT` sau failover | intermediate | 🆕 | 2.1 | (1) Hai client `WATCH` cùng key, một `EXEC` thành công, client kia nhận nil và thử lại; (2) script Lua kiểm tra và trừ tồn kho trong một bước, không xen kẽ | 17, 18 |
| 2.4 | `redis-persistence` | RDB (`BGSAVE`, fork, copy-on-write), AOF (`appendfsync always/everysec/no`, rewrite, multi-part AOF từ 7.0), kết hợp RDB+AOF, mất bao nhiêu dữ liệu ở mỗi cấu hình, khởi động lại nạp dữ liệu bao lâu, sao lưu; Redis làm cache có cần persistence không. Sự cố: fork làm độ trễ tăng vọt và bộ nhớ gấp đôi bị OOM killer giết, đĩa đầy làm `MISCONF` từ chối ghi, AOF hỏng sau mất điện, `vm.overcommit_memory` và Transparent Huge Pages | intermediate | 🆕 | 2.1 | (1) `BGSAVE`: fork, process con ghi file, process cha vẫn nhận ghi, trang bị sửa được sao chép; (2) AOF `everysec`: ghi buffer, fsync mỗi giây, mất điện mất tối đa khoảng 1 giây | 03, 19 |
| 2.5 | `redis-pubsub-streams` | Pub/Sub (gửi rồi quên, subscriber offline thì mất, client output buffer), Streams (`XADD`, `MAXLEN`, consumer group, `XREADGROUP`, `XACK`, pending entries list, `XAUTOCLAIM`), keyspace notification; khi nào dùng Redis Streams, khi nào dùng Kafka. Sự cố: thông báo đơn hàng mất khi service deploy, subscriber chậm bị ngắt vì vượt output buffer, stream không cắt làm đầy bộ nhớ, message kẹt trong pending list mãi | intermediate | 🆕 | 2.1, Kafka: nền tảng | (1) Pub/Sub: subscriber đang restart, message phát đi không ai nhận; (2) consumer group: consumer chết trước `XACK`, message nằm ở pending, consumer khác `XAUTOCLAIM` và xử lý | 20, 21, 22 |

**Nấc 3 – Production** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `redis-replication-sentinel` | Replication bất đồng bộ (`PSYNC`, replication ID và offset, backlog, full resync), `min-replicas-to-write`, `WAIT`; Sentinel (giám sát, quorum, bầu leader, failover, thông báo cho client), cấu hình Lettuce với Sentinel, đọc từ replica. Sự cố: failover mất các ghi chưa kịp sao chép, full resync lặp vô hạn do backlog nhỏ hoặc output buffer, split brain khi mạng chia đôi, client vẫn ghi vào master cũ | advanced | 🆕 | 2.4 | (1) Replica mất kết nối ngắn: partial resync từ backlog; mất lâu: full resync bằng RDB; (2) Sentinel: master chết, đạt quorum, bầu Sentinel leader, nâng replica, client lấy địa chỉ mới (kèm ghi bị mất) | 24, 25 |
| 3.2 | `redis-cluster-hash-slots` | Redis Cluster: 16.384 slot, `CRC16`, hash tag, gossip, `MOVED` và `ASK`, resharding, failover trong cluster, `cluster-require-full-coverage`; giới hạn thao tác nhiều key, Lua, transaction; Lettuce cluster và làm mới topology. Sự cố: `CROSSSLOT` sau khi chuyển sang cluster, client không làm mới topology sau failover, hash tag gom quá nhiều key vào một slot, một shard mất làm cả cluster từ chối | advanced | ♻️ | 3.1 | (1) Đang di chuyển slot: client hỏi node cũ, nhận `ASK`, gửi `ASKING` sang node mới; sau khi xong nhận `MOVED`; (2) master trong cluster chết: replica được bầu, client làm mới topology (adaptive refresh) | 04, 26, 27 |
| 3.3 | `redis-memory-eviction` | Bộ nhớ Redis: `maxmemory`, các eviction policy (`noeviction`, `allkeys-lru`, `volatile-lru`, `allkeys-lfu`...), LRU/LFU xấp xỉ bằng lấy mẫu, encoding và ngưỡng chuyển (listpack sang hashtable), `MEMORY USAGE`, `INFO memory`, phân mảnh và `activedefrag`, client output buffer và replication buffer. Sự cố: `OOM command not allowed`, session bị eviction xoá khiến người dùng bị đăng xuất, `used_memory` thấp nhưng RSS cao, bộ nhớ tăng vọt do client Pub/Sub chậm | advanced | 🆕 | 2.4 | (1) Ghi khi đã chạm `maxmemory`: lấy mẫu key, chọn key xoá theo policy, ghi tiếp; với `noeviction` trả lỗi; (2) client đọc chậm: output buffer phình, chạm giới hạn, Redis ngắt kết nối | 28, 29 |
| 3.4 | `redis-real-world-problems` | Bài toán thực tế hay gặp, mỗi bài có thiết kế, code và sai lầm: session phân tán (Spring Session), OTP có hạn và giới hạn số lần thử, khoá đăng nhập sai nhiều lần, chống gửi trùng (idempotency key), đếm lượt xem gộp ghi về database, bảng xếp hạng theo ngày/tuần, hàng đợi hẹn giờ bằng Sorted Set, danh sách "đã xem gần đây", cửa hàng gần nhất (Geo), cờ tính năng; chọn Redis hay không | advanced | 🆕 | 2.2, 2.3, 3.3 | (1) OTP: tạo mã với TTL, xác minh tăng bộ đếm lần thử, khoá khi vượt; (2) hàng đợi hẹn giờ: worker lấy job đến hạn từ Sorted Set bằng Lua, chuyển sang danh sách đang xử lý, job treo được trả lại | 30, 31 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `redis-hot-key-big-key` | Hot key và big key: vì sao gây sự cố (một luồng, một shard, băng thông mạng), phát hiện (`--hotkeys` với LFU, `--bigkeys`, `--memkeys`, `MEMORY USAGE`, metric theo shard, client-side tracking), xử lý (cache cục bộ, nhân bản key, chia nhỏ key, `UNLINK`, `lazyfree-*`), thiết kế tránh từ đầu. Case study: flash sale làm một shard 100% CPU | expert | 🆕 | 3.2, 3.3 | (1) Hot key: mọi request dồn về một shard, shard bão hoà trong khi shard khác rảnh, thêm cache cục bộ phân tán tải; (2) xoá big key: `DEL` chặn event loop vài giây, `UNLINK` trả về ngay và giải phóng ở luồng nền | 06, 32 |
| 4.2 | `redis-production-operations` | Vận hành Redis: metric và cảnh báo (độ trễ, hit ratio, `evicted_keys`, `rejected_connections`, `connected_clients`, độ trễ replication, phân mảnh), cấu hình kernel (`overcommit_memory`, THP, `somaxconn`), bảo mật (ACL, TLS, `protected-mode`, đổi tên hoặc chặn lệnh nguy hiểm), timeout và reconnect phía client, ước lượng dung lượng, nâng cấp không downtime, dịch vụ managed (ElastiCache, Valkey). Sự cố: bão kết nối sau khi Redis restart, timeout hàng loạt do mạng hoặc lệnh chậm, Redis lộ ra Internet bị chiếm quyền | expert | 🆕 | 3.1, 3.3 | (1) Redis restart: hàng trăm instance reconnect cùng lúc, `maxclients` chạm trần, backoff có jitter giải quyết; (2) điều tra timeout: client → mạng → `SLOWLOG` → `LATENCY` → fork/swap | 33, 34, 38 |
| 4.3 | `redis-production-incidents` | Tổng hợp sự cố dạng post-mortem (dòng thời gian, tác động, nguyên nhân gốc, khắc phục, phòng ngừa): mất cache sau restart làm database sập (avalanche), `KEYS *` trong job dọn dẹp, fork bị OOM killer giết, failover mất ghi, eviction xoá session, Lua script vô hạn, full resync lặp, cache bẩn sau rollback deploy; checklist phòng ngừa | expert | 🆕 | 4.1, 4.2 | (1) Redis restart rỗng: miss 100%, database quá tải, ứng dụng timeout và thử lại, khôi phục bằng giới hạn tải và warm-up; (2) dòng thời gian một sự cố failover mất ghi | 35, 36 |
| 4.4 | `redis-distributed-lock` | Bài có sẵn (đúng khung): bổ sung 2 sơ đồ động, kiểm tra độ dài mục 3–4 đạt mức `expert`, viết lại mục Bẫy theo dạng sự cố, thêm liên kết tới 2.3, 3.1 | expert | 🔧 | 2.3, 3.1 | (1) Process pause: khoá hết hạn, instance B lấy khoá, A tỉnh dậy ghi đè; fencing token chặn A; (2) failover: khoá chưa kịp sao chép, master mới cho instance khác lấy khoá | 05, 37 |

### 23.2 Danh sách 38 câu hỏi

**Hạn mức:** 38 câu = 8 Junior + 12 Middle + 10 Senior + 8 Senior+ (16 bài, mỗi bài cần ≥ 2 câu; Senior+ nhiều hơn mặc định vì có 4 bài chuyên gia về sự cố). Câu `q-redis-01` → `06` giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-redis-01 | Redis có những cấu trúc dữ liệu nào và dùng cho bài toán gì? ⭐ *(có sẵn)* | 1.2 |
| q-redis-07 | Redis là gì, vì sao nhanh hơn database? Khi nào không nên dùng Redis? ⭐ | 1.1 |
| q-redis-08 | TTL hoạt động thế nào? Key hết hạn bị xoá lúc nào? | 1.1 |
| q-redis-09 | Vì sao không được chạy `KEYS *` trên production? Dùng gì thay thế? ⭐ | 1.1 |
| q-redis-10 | Làm bảng xếp hạng, đếm lượt xem, giỏ hàng bằng Redis: chọn cấu trúc dữ liệu nào, vì sao? | 1.2 |
| q-redis-11 | `RedisTemplate` và `StringRedisTemplate` khác nhau thế nào? Vì sao key trong Redis có ký tự lạ `\xac\xed`? | 1.3 |
| q-redis-12 | Dùng `@Cacheable` với Redis: cấu hình TTL, key thế nào? Đổi class rồi cache lỗi deserialization thì xử lý ra sao? ⭐ | 1.3 |
| q-redis-13 | Lettuce và Jedis khác nhau thế nào? Cấu hình timeout và pool ra sao? | 1.3 |

**Middle (`intermediate`) – 12 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-redis-02 | Cache stampede, penetration và avalanche: khác nhau thế nào và phòng chống ra sao? ⭐ *(có sẵn)* | 2.2 |
| q-redis-03 | RDB và AOF khác nhau thế nào? Chọn cấu hình persistence ra sao? *(có sẵn)* | 2.4 |
| q-redis-14 | Vì sao Redis xử lý lệnh một luồng mà vẫn nhanh? I/O threads từ Redis 6 làm gì? ⭐ | 2.1 |
| q-redis-15 | Pipelining là gì, khác `MULTI`/`EXEC` thế nào? Khi nào giảm được độ trễ? | 2.1 |
| q-redis-23 | Lệnh nào có thể chặn Redis? Dùng `SLOWLOG` và `LATENCY` để tìm thế nào? | 2.1 |
| q-redis-16 | Giữ cache và database nhất quán: xoá hay cập nhật cache, trước hay sau khi ghi database, race condition nào xảy ra? ⭐ | 2.2 |
| q-redis-17 | `MULTI`/`EXEC` có phải transaction ACID không? `WATCH` dùng để làm gì? | 2.3 |
| q-redis-18 | Lua script bảo đảm nguyên tử thế nào? Rủi ro khi script chạy lâu và khi dùng trong Cluster? ⭐ | 2.3 |
| q-redis-19 | Fork khi `BGSAVE` hoặc AOF rewrite gây sự cố gì? Cấu hình gì để giảm? | 2.4 |
| q-redis-20 | Pub/Sub khác Streams thế nào? Vì sao thông báo qua Pub/Sub có thể bị mất? | 2.5 |
| q-redis-21 | Consumer group của Redis Streams: `XACK`, pending list, xử lý message bị kẹt thế nào? | 2.5 |
| q-redis-22 | Hàng đợi bằng Redis (List, Streams) hay Kafka: khi nào chọn cái nào? | 2.5 |

**Senior (`advanced`) – 10 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-redis-04 | Redis Cluster phân phối dữ liệu bằng hash slot thế nào? `MOVED` và `ASK` khác nhau ra sao? ⭐ *(có sẵn)* | 3.2 |
| q-redis-05 | Distributed lock bằng Redis: `SET NX PX`, Redlock và vì sao cần fencing token? ⭐ *(có sẵn)* | 4.4 |
| q-redis-24 | Replication của Redis là bất đồng bộ: vì sao failover có thể mất dữ liệu? `min-replicas-to-write` và `WAIT` giúp gì? ⭐ | 3.1 |
| q-redis-25 | Sentinel phát hiện lỗi và failover thế nào? Ứng dụng Spring kết nối qua Sentinel ra sao? | 3.1 |
| q-redis-26 | Hash tag là gì? Thao tác nhiều key, transaction và Lua bị giới hạn thế nào trong Cluster? | 3.2 |
| q-redis-27 | Sau failover hoặc resharding, ứng dụng báo lỗi hoặc gọi sai node: làm mới topology trong Lettuce thế nào? | 3.2 |
| q-redis-28 | `maxmemory` và eviction policy: chọn policy nào cho cache, cho session? Gặp `OOM command not allowed` thì xử lý ra sao? ⭐ | 3.3 |
| q-redis-29 | Bộ nhớ Redis tăng bất thường (phân mảnh, output buffer, encoding): điều tra thế nào? | 3.3 |
| q-redis-30 | Thiết kế OTP, giới hạn số lần đăng nhập sai và chống gửi trùng bằng Redis thế nào? ⭐ | 3.4 |
| q-redis-31 | Làm hàng đợi hẹn giờ bằng Redis thế nào để job không mất và không chạy trùng? | 3.4 |

**Senior+ (`expert`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-redis-06 | Hot key và big key trong Redis: phát hiện và xử lý thế nào? ⭐ *(có sẵn)* | 4.1 |
| q-redis-32 | Flash sale làm một shard Redis 100% CPU vì hot key: xử lý tức thời và thiết kế lại thế nào? | 4.1 |
| q-redis-33 | Cần giám sát metric nào của Redis? Đặt cảnh báo ra sao? ⭐ | 4.2 |
| q-redis-34 | Ứng dụng timeout hàng loạt khi gọi Redis: điều tra từ client tới server thế nào? | 4.2 |
| q-redis-38 | Bảo mật Redis trên production: ACL, TLS, chặn lệnh nguy hiểm; chuyện gì xảy ra khi Redis lộ ra Internet? | 4.2 |
| q-redis-35 | Redis restart mất toàn bộ cache, database sập theo: phân tích và thiết kế lại thế nào? ⭐ | 4.3 |
| q-redis-36 | Kể một sự cố Redis trên production bạn từng gặp hoặc biết: nguyên nhân và cách phòng tránh. | 4.3 |
| q-redis-37 | Lock hết hạn khi tác vụ vẫn chạy (GC pause): hậu quả và cách phòng (fencing token, watchdog của Redisson)? | 4.4 |

### 23.3 Việc kỹ thuật kèm theo

- Validator: thêm `"redis": {"basic": 8, "intermediate": 12, "advanced": 10, "expert": 8}` vào `TOPIC_LEVEL_QUOTA`; cập nhật câu hạn mức trong SPEC.
- Viết lại `redis-cluster-hash-slots` theo khung chuẩn, giữ slug và id; bổ sung `redis-distributed-lock` (sơ đồ, mục Bẫy dạng sự cố).
- Sau khi viết xong: chạy validator và test web (parse mọi khối ` ```flow `), deploy web (backend nạp nội dung), kiểm tra sơ đồ trên trình duyệt. Mobile làm sau khi hoàn thành web.

---

### 23.4 Kết quả (2026-11-14)

- **16 bài**: 14 bài mới, viết lại `redis-cluster-hash-slots` (giữ slug, id), bổ sung `redis-distributed-lock` (2 sơ đồ động, mục 3.6–3.8 và 4.7–4.9, liên kết bài 2.3 và 3.1). Mỗi bài có Tổng quan, mục 1.5, 2 sơ đồ động (32 sơ đồ, đều có ít nhất một sơ đồ trong mục Cơ chế), mục Bẫy dạng sự cố (4–6 sự cố mỗi bài); bài advanced/expert có "Vận hành production", bài expert có case study (flash sale, timeout sau failover, tám post-mortem).
- Độ dài (từ, gồm code và bảng): basic 3.955–4.911 (`redis-fundamentals` 4.911 vượt mức ~4.000 vì mục 3 và 4 đều phải ≥ 1.000 từ); intermediate 4.713–5.010; advanced 5.586–5.970; expert 6.038–7.503. Mọi bài đạt tối thiểu mục 3 và 4 theo cấp.
- **38 câu**: 32 câu mới (07–38), 6 câu cũ rà soát và gắn bài (01 → data-structures, 02 → caching-patterns, 03 → persistence, 04 → cluster, 05 → distributed-lock, 06 → hot-key-big-key); sửa chi tiết lệch phiên bản trong câu cũ (mặc định `save` của Redis 7, `CLUSTER SHARDS`, cú pháp `--bigkeys -i`, code nhả khoá có token). 16 câu ⭐. Hạn mức 8 / 12 / 10 / 8 khai báo trong `TOPIC_LEVEL_QUOTA` và SPEC.
- Validator: 0 lỗi; liên kết `relatedArticles` giữa các bài Redis đã hai chiều; còn cảnh báo liên kết một chiều sang bài chủ đề khác.

## 24. Chi tiết chủ đề Elasticsearch (đã duyệt, viết xong và deploy web 2026-11-14)

Thay cho danh sách 7 bài ở mục 10. Ví dụ xuyên suốt: **ShopNow** (tìm kiếm và gợi ý sản phẩm, lọc theo danh mục/giá/thương hiệu, tìm đơn hàng trong trang quản trị, log ứng dụng; Elasticsearch 8.x/9.x, Spring Boot 3 với Spring Data Elasticsearch 5 / Elasticsearch Java API Client; dữ liệu gốc ở PostgreSQL, đồng bộ qua Kafka). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**: index B-tree và full-text của PostgreSQL (Database), outbox và CDC với Debezium (`kafka-outbox-cdc`), consumer idempotent (`kafka-real-world-problems`), caching (`system-design-caching`), observability (`system-design-observability`).

**Trọng tâm riêng của chủ đề này (theo yêu cầu):**

- **Cách lưu trữ**: từ document JSON tới inverted index, doc values, stored fields, segment Lucene; đường ghi (buffer, refresh, translog, flush, merge); vì sao gần thời gian thực.
- **Cách truy vấn**: query được phân tích, tra từ điển term, duyệt postings, chấm điểm, gộp kết quả từ nhiều shard (query then fetch), aggregation chạy trên doc values.
- **Vì sao nhanh**: một bài riêng (3.1) về cấu trúc dữ liệu của Lucene (FST, postings nén, skip list, block-max WAND, BKD tree, doc values dạng cột, bitset cache, page cache), so với cách database quét `LIKE '%x%'`.
- **Ứng dụng thực tế**: mỗi bài có tình huống ShopNow chạy được (Dev Tools / `curl` và Java); một bài riêng (3.5) xây trọn tìm kiếm sản phẩm (gõ sai chính tả, đồng nghĩa, autocomplete, facet, xếp hạng theo độ phổ biến, hybrid search với vector); mục Bẫy viết theo dạng sự cố.

Hiện trạng: 1 bài seed `elasticsearch-bm25` (không theo khung chuẩn) và 6 câu `q-elasticsearch-01 → 06` (2 câu đã gắn bài).

### 24.1 Lộ trình nấc thang (15 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `elasticsearch-fundamentals` | Elasticsearch là gì: search engine phân tán trên Lucene; document, index, mapping, shard, replica, node, cluster; REST API; vì sao `LIKE '%iphone%'` trên database chậm còn Elasticsearch nhanh (ở mức trực giác); khi nào dùng, khi nào không; có nên làm database chính | basic | 🆕 | Database: index | (1) Ghi một document: coordinating node định tuyến tới primary shard, sao chép sang replica; (2) Tìm kiếm: gửi tới mọi shard, gộp top kết quả | 07, 08, 14 |
| 1.2 | `elasticsearch-inverted-index-mapping` | Inverted index: term dictionary và postings list; một document được lưu thành những gì (`_source`, inverted index, doc values, stored fields); mapping `text` và `keyword`, multi-field, kiểu số và ngày; dynamic mapping và vì sao nên khai báo tường minh | basic | 🆕 | 1.1 | (1) Đánh chỉ mục trường `name`: analyzer tách term, thêm vào postings; (2) Tìm "tai nghe": tra term, giao hai postings list, trả document | 01, 09, 10 |
| 1.3 | `elasticsearch-crud-search-basics` | Làm việc hằng ngày: index, get, update, delete, bulk; `match`, `term`, `bool`, sort, from/size; near real-time và `refresh`; version và kiểm soát đồng thời (`if_seq_no`, `if_primary_term`); Spring Data Elasticsearch và Java API Client | basic | 🆕 | 1.2 | (1) Ghi xong tìm chưa thấy: GET theo id thấy ngay, search chỉ thấy sau refresh; (2) Hai tiến trình cùng cập nhật một sản phẩm: một bên bị từ chối vì `seq_no` cũ | 11, 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `elasticsearch-analyzers` | Analysis: char filter, tokenizer, token filter; `_analyze` API; analyzer lúc index và lúc search; tiếng Việt có dấu và không dấu (ICU, `asciifolding`), từ ghép; đồng nghĩa (index time và search time, `synonym_graph`); autocomplete (`edge_ngram`, `search_as_you_type`, completion suggester) | intermediate | 🆕 | 1.2 | (1) Chuỗi "Tai Nghe Chống Ồn" đi qua char filter, tokenizer, các filter thành term; (2) Người dùng gõ "tai nghe chong on": analyzer search khớp với term đã gấp dấu | 03, 15 |
| 2.2 | `elasticsearch-bm25` | Relevance: TF, IDF, độ dài trường, công thức BM25 và `k1`, `b`; IDF theo shard và `dfs_query_then_fetch`; `explain`; boost theo trường, `function_score` theo độ phổ biến, độ mới; đo chất lượng tìm kiếm (rank eval) | intermediate | ♻️ | 2.1 | (1) Chấm điểm một document cho truy vấn hai từ: tính từng thành phần BM25; (2) Cùng truy vấn cho điểm khác nhau ở hai shard vì IDF cục bộ | 02, 16 |
| 2.3 | `elasticsearch-query-dsl` | Query DSL: full-text và term-level; query context và filter context (cache bitset, không chấm điểm); `bool` (must, should, filter, must_not), `minimum_should_match`; `multi_match` (best_fields, most_fields, cross_fields); range, exists, prefix, wildcard, fuzzy; highlight | intermediate | 🆕 | 2.2 | (1) Truy vấn bool: filter dùng bitset từ cache, must chấm điểm, hai phần giao nhau; (2) Truy vấn wildcard đầu chuỗi duyệt toàn bộ từ điển term (vì sao chậm) | 17, 18 |
| 2.4 | `elasticsearch-aggregations` | Aggregation: bucket, metric, pipeline; chạy trên doc values; `terms` có chính xác không (`shard_size`, `doc_count_error_upper_bound`), `cardinality` với HyperLogLog++, `date_histogram`, `composite` để phân trang; facet cho trang tìm kiếm; `post_filter` | intermediate | 🆕 | 2.3 | (1) Terms aggregation: mỗi shard trả top `shard_size`, coordinating node gộp và sai số phát sinh ở đâu; (2) Facet: query lọc, aggregation đếm, `post_filter` áp sau | 19, 20 |
| 2.5 | `elasticsearch-write-path-nrt` | Đường ghi: coordinating → primary → replica; indexing buffer, refresh tạo segment (mặc định 1 giây, chỉ với shard có search gần đây), translog và độ bền, flush (Lucene commit), merge; vì sao update và delete tốn kém (segment bất biến, đánh dấu xoá); bulk; `refresh_interval`, `refresh=wait_for` | intermediate | 🆕 | 1.3 | (1) Một lệnh index: ghi buffer và translog, sao chép replica, trả về; refresh sau đó làm document tìm thấy được; (2) Node chết trước flush: khôi phục từ translog | 21, 22, 23 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `elasticsearch-why-fast` | Vì sao Elasticsearch tìm nhanh: từ điển term bằng FST, postings nén (frame of reference), skip list và giao postings, block-max WAND cho top-k, BKD tree cho số và địa lý, doc values dạng cột cho sort và aggregation, bitset cache cho filter, page cache và mmap, song song theo segment và shard; so với B-tree và quét toàn bảng; giới hạn: wildcard đầu, script, deep pagination | advanced | 🆕 | 2.3, 2.5 | (1) Truy vấn "tai nghe" + filter brand + range giá: FST tìm term, giao postings bằng skip list, BKD cho range, bitset filter; (2) Top 10 với block-max WAND bỏ qua khối không thể vào top | 24, 25 |
| 3.2 | `elasticsearch-search-execution` | Một search request đi qua cluster: coordinating node, chọn bản sao (adaptive replica selection), query phase và fetch phase, gộp top-k; `track_total_hits`; cache (node query cache, shard request cache); phân trang sâu: `from/size` và `max_result_window`, `search_after` + point in time, scroll; routing để chỉ hỏi một shard | advanced | 🆕 | 3.1 | (1) Query then fetch trên 3 shard; (2) Phân trang sâu: `from=9990` buộc mỗi shard trả 10.000 kết quả, `search_after` với PIT chỉ cần 10 | 05, 26 |
| 3.3 | `elasticsearch-data-modeling` | Mô hình hoá: phi chuẩn hoá thay vì join; object và array bị làm phẳng; `nested`, `join` (parent-child), application-side join; mapping explosion, `flattened`, giới hạn số trường; index template, alias; đổi mapping không gián đoạn bằng reindex và hoán đổi alias | advanced | 🆕 | 1.2, 2.3 | (1) Mảng object bị làm phẳng nên khớp sai, `nested` sửa thế nào; (2) Reindex sang index mới rồi hoán đổi alias, ứng dụng không gián đoạn | 27, 28, 32 |
| 3.4 | `elasticsearch-shards-sizing` | Shard và replica: định tuyến document, số shard không đổi được (split, shrink, reindex), kích thước shard nên có, oversharding; replica cho sẵn sàng và thông lượng đọc; dữ liệu theo thời gian: data stream, rollover, ILM, kiến trúc hot-warm-cold; ước lượng dung lượng | advanced | 🆕 | 2.5, 3.2 | (1) Node chết: replica được nâng lên primary, cluster vàng, replica mới được cấp phát; (2) ILM: rollover khi đủ kích thước, chuyển warm, xoá khi hết hạn | 04, 29 |
| 3.5 | `elasticsearch-product-search` | Ứng dụng thực tế: xây trọn tìm kiếm sản phẩm ShopNow: mapping, analyzer tiếng Việt, gõ sai chính tả (`fuzziness`), đồng nghĩa, autocomplete, facet, xếp hạng kết hợp độ liên quan với độ phổ biến và tồn kho, "có phải bạn muốn tìm"; tìm kiếm ngữ nghĩa với `dense_vector`, kNN (HNSW) và hybrid search (RRF); đo và cải thiện chất lượng | advanced | 🆕 | 2.1–2.4, 3.1 | (1) Một truy vấn đi qua các tầng: autocomplete, tìm, lọc, facet, xếp hạng lại; (2) Hybrid search: BM25 và kNN chạy song song, gộp bằng RRF | 30, 31 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `elasticsearch-sync-database` | Đồng bộ PostgreSQL sang Elasticsearch: dual write và vì sao sai; outbox và CDC qua Kafka; thứ tự và phiên bản (`version_type=external`), consumer idempotent; dựng lại toàn bộ index (reindex từ nguồn, hoán đổi alias, bắt kịp thay đổi trong lúc dựng); đọc ngay sau ghi; đối soát | expert | 🆕 | 3.3, Kafka: outbox và CDC | (1) Thay đổi sản phẩm đi từ PostgreSQL qua Debezium và Kafka tới Elasticsearch, sự kiện cũ tới muộn bị từ chối nhờ external version; (2) Dựng lại index mới trong khi luồng thay đổi vẫn chạy, rồi hoán đổi alias | 06, 33 |
| 4.2 | `elasticsearch-operations` | Vận hành: cluster xanh/vàng/đỏ và `_cluster/allocation/explain`; heap (≤ ~31 GB, compressed oops) và page cache; circuit breaker; tuning indexing (bulk, refresh, replica) và search (slow log, profile API, hot threads); snapshot và khôi phục; nâng cấp cuốn chiếu; các sự cố production thường gặp (mapping explosion, oversharding, đầy đĩa và watermark, truy vấn nặng làm sập node) | expert | 🆕 | 3.2, 3.4 | (1) Cluster đỏ: tìm shard chưa cấp phát, đọc lý do, xử lý; (2) Đĩa vượt watermark: shard bị chuyển đi, index bị khoá chỉ đọc, gỡ khoá | 34, 35, 36 |

So với kế hoạch ban đầu (7 bài): thêm bài nhập môn (1.1), bài CRUD và tìm kiếm cơ bản (1.3), bài đường ghi và near real-time (2.5), bài "vì sao nhanh" (3.1), bài thực thi truy vấn và phân trang sâu (3.2), bài mô hình hoá dữ liệu (3.3), bài ứng dụng tìm kiếm sản phẩm (3.5); tách aggregation thành bài riêng (2.4). Tổng 15 bài.

### 24.2 Danh sách 36 câu hỏi

**Hạn mức:** 36 câu = 9 Junior + 11 Middle + 11 Senior + 5 Senior+ (như Kafka: 5 bài Senior, mỗi bài ≥ 2 câu). Câu `q-elasticsearch-01` → `06` giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-elasticsearch-01 | Inverted index là gì? Phân biệt `text` và `keyword` khi lập mapping. ⭐ *(có sẵn)* | 1.2 |
| q-elasticsearch-07 | Elasticsearch là gì, khác database quan hệ ở đâu? Khi nào nên dùng? ⭐ | 1.1 |
| q-elasticsearch-08 | Cluster, node, index, shard, replica là gì và liên quan nhau thế nào? | 1.1 |
| q-elasticsearch-14 | Có nên dùng Elasticsearch làm nơi lưu dữ liệu chính không? Vì sao? | 1.1 |
| q-elasticsearch-09 | Dynamic mapping hoạt động thế nào? Vì sao nên khai báo mapping tường minh? | 1.2 |
| q-elasticsearch-10 | Một document được lưu thành những gì: `_source`, inverted index, doc values? | 1.2 |
| q-elasticsearch-11 | `match` và `term` query khác nhau thế nào? Vì sao `term` trên trường `text` không ra kết quả? ⭐ | 1.3 |
| q-elasticsearch-12 | Cập nhật document hoạt động thế nào? Kiểm soát đồng thời bằng `if_seq_no` và `if_primary_term` ra sao? | 1.3 |
| q-elasticsearch-13 | Near real-time là gì? Vì sao index xong tìm chưa thấy ngay? ⭐ | 1.3 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-elasticsearch-02 | BM25 chấm điểm thế nào? Vì sao điểm khác nhau giữa các shard? ⭐ *(có sẵn)* | 2.2 |
| q-elasticsearch-03 | Analyzer gồm những thành phần nào? Cấu hình cho tìm kiếm tiếng Việt và autocomplete. ⭐ *(có sẵn, chuyển sang bài 2.1)* | 2.1 |
| q-elasticsearch-15 | Đồng nghĩa nên áp dụng lúc index hay lúc search? `synonym_graph` giải quyết gì? | 2.1 |
| q-elasticsearch-16 | Kết quả xếp hạng không như mong đợi: dùng `explain` và điều chỉnh relevance thế nào? | 2.2 |
| q-elasticsearch-17 | Query context và filter context khác nhau thế nào? Vì sao filter nhanh hơn? ⭐ | 2.3 |
| q-elasticsearch-18 | `bool` query: must, should, filter, must_not; `minimum_should_match`; các kiểu `multi_match`. | 2.3 |
| q-elasticsearch-19 | Aggregation hoạt động thế nào? `terms` aggregation có chính xác tuyệt đối không? ⭐ | 2.4 |
| q-elasticsearch-20 | Làm facet cho trang tìm kiếm thế nào? `cardinality` và `composite` dùng khi nào? | 2.4 |
| q-elasticsearch-21 | Đường ghi của Elasticsearch: refresh, translog, flush, merge là gì? ⭐ | 2.5 |
| q-elasticsearch-22 | Vì sao update và delete trong Elasticsearch tốn kém? Ghi số lượng lớn thế nào cho nhanh? | 2.5 |
| q-elasticsearch-23 | `refresh_interval`, `refresh=wait_for` dùng khi nào? Đọc ngay sau khi ghi thế nào? | 2.5 |

**Senior (`advanced`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-elasticsearch-04 | Chọn số shard và replica thế nào? Oversharding là gì? ⭐ *(có sẵn)* | 3.4 |
| q-elasticsearch-05 | Phân trang sâu: vì sao `from + size` có vấn đề và giải pháp? ⭐ *(có sẵn)* | 3.2 |
| q-elasticsearch-24 | Vì sao Elasticsearch tìm kiếm nhanh? Các cấu trúc dữ liệu bên trong Lucene. ⭐ | 3.1 |
| q-elasticsearch-25 | Doc values và inverted index khác nhau thế nào? Vì sao không sort hay aggregate trên trường `text`? | 3.1 |
| q-elasticsearch-26 | Một search request được thực thi thế nào trên nhiều shard (query then fetch)? | 3.2 |
| q-elasticsearch-27 | `object`, `nested` và parent-child khác nhau thế nào? Vấn đề mảng bị làm phẳng. ⭐ | 3.3 |
| q-elasticsearch-28 | Đổi mapping của index đang chạy mà không gián đoạn thế nào? | 3.3 |
| q-elasticsearch-32 | Mapping explosion là gì? Phòng tránh ra sao? | 3.3 |
| q-elasticsearch-29 | Lưu log theo thời gian: data stream, rollover, ILM, hot-warm-cold. | 3.4 |
| q-elasticsearch-30 | Thiết kế tìm kiếm sản phẩm cho sàn thương mại điện tử: gõ sai, đồng nghĩa, facet, xếp hạng. ⭐ | 3.5 |
| q-elasticsearch-31 | Vector search và hybrid search trong Elasticsearch hoạt động thế nào (kNN, HNSW, RRF)? | 3.5 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-elasticsearch-06 | Đồng bộ dữ liệu từ database sang Elasticsearch: dual write, CDC hay outbox? ⭐ *(có sẵn)* | 4.1 |
| q-elasticsearch-33 | Đảm bảo thứ tự và nhất quán khi đồng bộ sang Elasticsearch; dựng lại index không gián đoạn. | 4.1 |
| q-elasticsearch-34 | Cluster Elasticsearch chuyển đỏ hoặc vàng: điều tra và xử lý thế nào? ⭐ | 4.2 |
| q-elasticsearch-35 | Tuning indexing và search; heap, page cache, circuit breaker. | 4.2 |
| q-elasticsearch-36 | Kể một sự cố Elasticsearch trên production và cách phòng tránh. | 4.2 |

### 24.3 Việc kỹ thuật kèm theo

- Validator: thêm `"elasticsearch": {"basic": 9, "intermediate": 11, "advanced": 11, "expert": 5}` vào `TOPIC_LEVEL_QUOTA`.
- Bài seed `elasticsearch-bm25` viết lại theo khung chuẩn, giữ slug và id.
- Sau khi viết xong: chạy validator, chép nội dung vào container backend, kiểm tra hiển thị sơ đồ trên web. Mobile làm sau khi hoàn thành web.

**Kết quả (2026-11-14):** đã viết 15 bài (14 bài mới, viết lại `elasticsearch-bm25` giữ slug và id); mỗi bài có mục 3 và mục 4 đạt mức tối thiểu theo level, ít nhất 2 sơ đồ động, mục Bẫy viết theo dạng sự cố. Trọng tâm lưu trữ và truy vấn nằm ở các bài 1.2, 2.5, 3.1, 3.2; bài 3.1 giải thích vì sao nhanh qua FST, postings nén, skip list, block-max WAND, BKD tree, doc values, page cache, kèm so sánh số đo với PostgreSQL. 36 câu hỏi (rà soát và gắn bài cho 6 câu cũ, sửa ví dụ external version ở `q-elasticsearch-06`, thêm 30 câu); thêm hạn mức `elasticsearch` vào validator; thêm liên kết hai chiều với `kafka-outbox-cdc`. Validator: chủ đề này 0 lỗi, 0 cảnh báo. Ghi chú: các bài nấc nền (`basic`) dài khoảng 4.700–4.900 từ, vượt mức tham khảo 4.000 từ do yêu cầu mục 3–4 chi tiết. Mobile làm sau.

---

## 25. Chi tiết chủ đề AWS (đã duyệt, viết xong và deploy web 2026-11-14)

Thay cho danh sách 7 bài ở mục 11. Góc nhìn: **lập trình viên Java backend** đưa ShopNow lên AWS và vận hành nó, không phải kỹ sư hạ tầng chuyên sâu. Ví dụ xuyên suốt: **ShopNow trên AWS** (Spring Boot 3 chạy trên ECS Fargate sau ALB, Aurora PostgreSQL, ElastiCache, S3 cho ảnh sản phẩm, SQS/SNS/EventBridge cho xử lý đơn hàng, Lambda cho tác vụ nhỏ, CloudFront, Route 53; AWS SDK for Java v2 và Spring Cloud AWS 3.x; hạ tầng mô tả bằng Terraform hoặc CDK ở mức đủ hiểu). Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Kiến thức đã có ở chủ đề khác chỉ **liên kết**: nguyên lý bảo mật, mã hoá và quản lý secret (`security-fundamentals`, `cryptography-secrets`, `service-to-service-security`), message queue và saga ở mức kiến trúc (`system-design-message-queues`, `system-design-saga-outbox`), resilience và observability (`system-design-resilience`, `system-design-observability`), replication và connection pool của database (`database-replication`, `database-connections-and-pooling`), ElastiCache (`redis-replication-sentinel`, `redis-production-operations`), Spring Boot production (`spring-boot-production`).

**Trọng tâm riêng (giữ cách làm của chủ đề Redis):**

- Mục Bẫy viết theo dạng **sự cố**: triệu chứng → nguyên nhân → phát hiện → khắc phục → phòng ngừa; tối thiểu 4 sự cố mỗi bài. Đặc biệt chú ý ba loại sự cố hay gặp nhất trên AWS: **chi phí bất ngờ** (NAT Gateway, truyền dữ liệu giữa AZ, CloudWatch Logs), **quyền** (IAM quá rộng, access key bị lộ, `AccessDenied` khó đọc), và **giới hạn dịch vụ** (service quota, throttling, Lambda concurrency).
- Mục Sử dụng có lệnh AWS CLI, code Java (SDK v2 / Spring Cloud AWS) và đoạn Terraform ngắn khi cần; mỗi tình huống nói rõ chi phí ước lượng ở mức độ lớn (số liệu minh hoạ, ghi rõ giá thay đổi theo Region và thời điểm).
- Một bài riêng dựng kiến trúc ShopNow trọn vẹn (3.5) và một bài tổng hợp sự cố production dạng post-mortem (4.2).

Hiện trạng: 1 bài seed `aws-vpc-microservices` (~1.000 từ, không theo khung chuẩn) và 6 câu `q-aws-01 → 06` (3 câu đã gắn bài).

### 25.1 Lộ trình nấc thang (15 bài)

Ký hiệu: 🆕 viết mới · ♻️ viết lại (giữ slug và id).

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `aws-fundamentals` | Cloud và AWS: Region, Availability Zone, edge location; mô hình trách nhiệm chung (shared responsibility); account, Console, CLI, SDK; bản đồ dịch vụ lõi theo bài toán của ShopNow; mô hình tính tiền và những khoản bất ngờ; Well-Architected Framework ở mức tổng quan. Sự cố: hoá đơn tăng vọt vì tài nguyên quên tắt, chạy mọi thứ trong một AZ, dùng tài khoản root hằng ngày | basic | 🆕 | System Design: nền tảng | (1) Một request của khách đi qua Route 53, CloudFront, ALB, ECS, Aurora; (2) một AZ gặp sự cố: ALB ngừng gửi request vào AZ đó, Aurora failover | 01, 07, 08 |
| 1.2 | `aws-iam-basics` | IAM cơ bản: root, user, group, role, policy JSON (Effect, Action, Resource, Condition), least privilege, MFA; access key và vì sao nên dùng role; ứng dụng Java lấy credential thế nào (default credential provider chain, task role của ECS, instance profile); đọc lỗi `AccessDenied`. Sự cố: access key bị đẩy lên GitHub, policy `"Action": "*"`, credential hết hạn trong ứng dụng chạy lâu | basic | 🆕 | 1.1, Security: nền tảng | (1) Task ECS lấy credential tạm thời từ task role rồi gọi S3 có chữ ký SigV4; (2) AWS đánh giá một request: tìm Allow, gặp Deny thì từ chối | 09, 10, 11 |
| 1.3 | `aws-s3-basics` | S3: bucket, object, key, storage class, nhất quán đọc sau ghi (từ 12/2020), versioning, lifecycle, Block Public Access, mã hoá mặc định; presigned URL cho upload/download trực tiếp từ trình duyệt; multipart upload; S3 với Spring Cloud AWS. Sự cố: bucket bị công khai làm lộ dữ liệu, upload qua ứng dụng làm cạn bộ nhớ, chi phí request vì liệt kê object liên tục | basic | 🆕 | 1.2 | (1) Trình duyệt xin presigned URL, upload thẳng lên S3, S3 phát sự kiện cho xử lý ảnh; (2) multipart upload: chia phần, upload song song, hoàn tất | 12, 13 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `aws-vpc-microservices` | VPC cho microservices: CIDR, subnet public/private/isolated trên nhiều AZ, Internet Gateway, NAT Gateway, route table, Security Group và NACL, VPC endpoint (gateway và interface), peering và Transit Gateway ở mức tổng quan, VPC Flow Logs. Sự cố: chi phí NAT Gateway tăng vì kéo image và gọi S3 qua NAT, Security Group mở `0.0.0.0/0`, hết IP trong subnet khi ECS scale | intermediate | ♻️ | 1.1 | (1) Task trong subnet private gọi API bên ngoài qua NAT Gateway; (2) cùng task gọi S3 qua gateway endpoint, không qua NAT | 02, 03, 22 |
| 2.2 | `aws-compute-choices` | Chạy Spring Boot ở đâu: EC2, ECS (EC2 và Fargate), EKS, Lambda, App Runner; ALB và target group, health check; deploy rolling và blue/green; Lambda với Java (cold start, SnapStart, kích thước bộ nhớ); bảng chọn theo bài toán. Sự cố: deploy làm rớt request vì health check sai, Lambda Java timeout vì cold start, task Fargate bị kill vì thiếu bộ nhớ | intermediate | 🆕 | 2.1, Spring: Spring Boot production | (1) ECS rolling deploy: task mới qua health check, task cũ được rút khỏi target group rồi dừng; (2) Lambda cold start so với SnapStart | 14, 15, 23 |
| 2.3 | `aws-rds-aurora` | RDS và Aurora PostgreSQL: Multi-AZ, read replica, kiến trúc lưu trữ của Aurora, writer/reader endpoint, failover, parameter group, backup và PITR, RDS Proxy, IAM authentication, Performance Insights. Sự cố: ứng dụng Java mất kết nối hàng phút sau failover vì DNS cache, bão kết nối khi Lambda scale, đĩa đầy, replica lag làm đọc dữ liệu cũ | intermediate | 🆕 | 2.1, Database: replication, connection pool | (1) Multi-AZ failover: DNS endpoint đổi sang standby, HikariCP kết nối lại; (2) Aurora: ghi vào writer, đọc từ reader endpoint, replica lag | 16, 17 |
| 2.4 | `aws-dynamodb` | DynamoDB: bảng, partition key, sort key, GSI/LSI, mô hình hoá theo truy cập, single-table design ở mức giới thiệu, chế độ capacity (on-demand, provisioned), conditional write, transaction, TTL, Streams; Enhanced Client của SDK v2. Sự cố: hot partition bị throttle, Scan làm tốn tiền và chậm, GSI throttle làm chặn ghi bảng chính | intermediate | 🆕 | 1.1, Database: SQL và NoSQL | (1) Ghi có điều kiện để chống trùng đơn hàng; (2) dữ liệu dồn vào một partition key, bị throttle, thử lại có backoff | 18, 19 |
| 2.5 | `aws-messaging` | SQS (standard và FIFO, visibility timeout, long polling, DLQ, redrive), SNS (fanout, filter policy), EventBridge (rule, event bus, Scheduler), Kinesis và MSK ở mức tổng quan; Spring Cloud AWS `@SqsListener`; chọn dịch vụ nào. Sự cố: message xử lý hai lần vì visibility timeout ngắn hơn thời gian xử lý, poison message lặp vô hạn, FIFO bị nghẽn bởi một message group | intermediate | 🆕 | 2.2, System Design: message queue | (1) SQS: consumer nhận message, quá visibility timeout, message được giao lại cho consumer khác; (2) SNS fanout tới ba hàng đợi SQS với filter policy | 04, 20, 21 |

**Nấc 3 – Production** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `aws-iam-advanced` | Logic đánh giá quyền đầy đủ: identity policy, resource policy, permission boundary, session policy, SCP của Organizations, explicit deny; AssumeRole và truy cập chéo account, external ID, confused deputy; ABAC bằng tag; IAM Access Analyzer; cấu trúc nhiều account. Sự cố: SCP chặn deploy mà không ai hiểu vì sao, role tin cậy quá rộng, quyền tích tụ theo thời gian | advanced | 🆕 | 1.2 | (1) Service ở account A assume role ở account B để đọc bucket; (2) thứ tự đánh giá một request đi qua SCP, boundary, identity và resource policy | 05, 24 |
| 3.2 | `aws-kms-secrets` | KMS (key, key policy, envelope encryption, data key), mã hoá S3/RDS/EBS, Secrets Manager và rotation (kể cả rotation mật khẩu RDS), Parameter Store, tích hợp Spring Cloud AWS, CloudTrail cho truy vết. Sự cố: rotation làm ứng dụng mất kết nối database, KMS throttling khi mã hoá từng object nhỏ, secret lộ qua biến môi trường và log | advanced | 🆕 | 3.1, Security: mã hoá và secret | (1) Envelope encryption: xin data key, mã hoá dữ liệu cục bộ, lưu data key đã mã hoá; (2) rotation secret: phiên bản mới, ứng dụng làm mới cache, phiên bản cũ hết hiệu lực | 25, 26 |
| 3.3 | `aws-load-balancing-autoscaling` | ALB và NLB, health check, deregistration delay, slow start, sticky session; graceful shutdown Spring Boot trên ECS (SIGTERM, `stopTimeout`); auto scaling (target tracking, step, scheduled), scale theo độ sâu hàng đợi SQS, cooldown; service quota. Sự cố: request 502 khi scale in, scale lên xuống liên tục (flapping), scale không kịp đợt tải đột biến, chạm quota số task | advanced | 🆕 | 2.2 | (1) Scale in: ALB ngừng gửi request mới, chờ request đang chạy, task nhận SIGTERM rồi dừng; (2) target tracking theo số message SQS trên mỗi task | 27, 28 |
| 3.4 | `aws-observability-cost` | CloudWatch (metric, log, alarm, Logs Insights), X-Ray và OpenTelemetry (ADOT), CloudTrail, cảnh báo qua SNS; chi phí: Cost Explorer, budget, tag phân bổ chi phí, các khoản hay bất ngờ (NAT, truyền dữ liệu giữa AZ và ra Internet, CloudWatch Logs, tài nguyên bỏ quên) và cách giảm (Savings Plans, Graviton, Spot, lifecycle). Sự cố: hoá đơn CloudWatch Logs vượt chi phí compute, alarm không bao giờ bắn vì thiếu dữ liệu, chi phí truyền dữ liệu giữa AZ | advanced | 🆕 | 2.2, System Design: observability | (1) Một lỗi từ log tới alarm tới SNS tới người trực; (2) trace một request qua ALB, ECS, SQS, Lambda | 29, 30 |
| 3.5 | `aws-shopnow-architecture` | Dựng ShopNow trọn vẹn trên AWS và các bài toán thực tế: upload ảnh và tạo thumbnail, xử lý đơn hàng bất đồng bộ, tác vụ định kỳ (EventBridge Scheduler), nhiều môi trường và nhiều account, CI/CD từ GitHub Actions bằng OIDC không cần access key, hạ tầng bằng Terraform; đánh đổi chi phí và độ phức tạp. Sự cố: môi trường staging dùng chung tài nguyên production, deploy bằng access key dài hạn bị lộ | advanced | 🆕 | 2.3, 2.5, 3.3 | (1) Luồng đặt hàng: API, Aurora, outbox, SQS, worker, SNS thông báo; (2) GitHub Actions lấy token OIDC, assume role, deploy lên ECS | 31, 32 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `aws-high-availability-dr` | HA và DR: multi-AZ so với multi-Region, RTO và RPO, bốn chiến lược (backup & restore, pilot light, warm standby, active-active), Route 53 health check và failover, Aurora Global Database, DynamoDB global tables, S3 replication, phụ thuộc ẩn vào một Region (control plane, IAM, ECR), diễn tập (game day, Fault Injection Service). Case study: một Region gặp sự cố kéo dài | expert | 🆕 | 2.3, 3.3 | (1) Route 53 phát hiện Region chính lỗi, chuyển DNS sang Region dự phòng, nâng Aurora secondary; (2) dòng thời gian một lần chuyển vùng và dữ liệu có thể mất theo RPO | 06, 33 |
| 4.2 | `aws-production-incidents` | Tổng hợp sự cố dạng post-mortem: một AZ gặp sự cố mà hệ thống không chịu được, hoá đơn NAT Gateway tăng gấp mười, Lambda chạm giới hạn concurrency của account làm sập API, access key bị lộ và bị dùng đào tiền ảo, RDS đầy đĩa lúc nửa đêm, DNS cache sau failover, autoscaling flapping, poison message SQS; checklist phòng ngừa | expert | 🆕 | 4.1, 3.4 | (1) Lambda chạm giới hạn concurrency: hàm xử lý hàng đợi chiếm hết, API bị throttle; (2) dòng thời gian xử lý access key bị lộ | 34, 35, 36 |

### 25.2 Danh sách 36 câu hỏi

**Hạn mức:** 36 câu = 8 Junior + 12 Middle + 11 Senior + 5 Senior+ (15 bài, mỗi bài ≥ 2 câu; Senior nhiều hơn mặc định vì có 5 bài Senior). Câu `q-aws-01` → `06` giữ id, rà soát nội dung và gắn bài. ⭐ = `frequent: true`.

**Junior (`basic`) – 8 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-aws-01 | Region, Availability Zone, VPC và subnet quan hệ với nhau thế nào? ⭐ *(có sẵn, chuyển sang bài 1.1)* | 1.1 |
| q-aws-07 | Mô hình trách nhiệm chung (shared responsibility) là gì? Với EC2, Fargate và Lambda, phần nào là việc của bạn? ⭐ | 1.1 |
| q-aws-08 | AWS tính tiền thế nào? Những khoản chi phí nào hay bất ngờ với người mới? | 1.1 |
| q-aws-09 | IAM user, group, role và policy khác nhau thế nào? Least privilege áp dụng ra sao? ⭐ | 1.2 |
| q-aws-10 | Ứng dụng Java trên AWS lấy credential thế nào mà không cần access key trong cấu hình? | 1.2 |
| q-aws-11 | Access key bị đẩy lên GitHub: bạn làm gì ngay và phòng ngừa thế nào? | 1.2 |
| q-aws-12 | S3 lưu dữ liệu thế nào? Storage class, versioning, lifecycle và mức nhất quán của S3? ⭐ | 1.3 |
| q-aws-13 | Cho người dùng upload file lớn lên S3 thế nào để không đi qua server? Presigned URL và multipart upload. | 1.3 |

**Middle (`intermediate`) – 12 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-aws-02 | Security Group khác Network ACL ở những điểm nào? ⭐ *(có sẵn)* | 2.1 |
| q-aws-03 | Thiết kế public/private subnet, NAT Gateway và VPC endpoint cho microservices. *(có sẵn)* | 2.1 |
| q-aws-22 | Vì sao chi phí NAT Gateway có thể tăng vọt? Giảm bằng VPC endpoint và cách khác thế nào? | 2.1 |
| q-aws-14 | Chạy Spring Boot trên EC2, ECS Fargate, EKS hay Lambda: chọn thế nào? ⭐ | 2.2 |
| q-aws-15 | Lambda viết bằng Java bị cold start chậm: nguyên nhân và cách giảm (SnapStart, bộ nhớ, provisioned concurrency)? | 2.2 |
| q-aws-23 | Deploy lên ECS sau ALB mà không rớt request: health check, rolling update, deregistration delay cấu hình thế nào? | 2.2 |
| q-aws-16 | RDS và Aurora khác nhau thế nào? Multi-AZ khác read replica ra sao? ⭐ | 2.3 |
| q-aws-17 | Sau failover RDS, ứng dụng Java mất kết nối nhiều phút: vì sao và xử lý thế nào (DNS cache, HikariCP, RDS Proxy)? | 2.3 |
| q-aws-18 | Thiết kế bảng DynamoDB: chọn partition key, sort key, GSI theo cách truy cập thế nào? ⭐ | 2.4 |
| q-aws-19 | DynamoDB bị throttle vì hot partition: phát hiện và xử lý? Conditional write dùng để làm gì? | 2.4 |
| q-aws-20 | SQS standard và FIFO khác nhau thế nào? Visibility timeout, DLQ và xử lý message trùng ra sao? ⭐ | 2.5 |
| q-aws-21 | SNS + SQS fanout và EventBridge: khi nào dùng cái nào? | 2.5 |

**Senior (`advanced`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-aws-04 | SQS, SNS, EventBridge và Kinesis: khác nhau thế nào và chọn cái nào? *(có sẵn, gắn bài 2.5)* | 2.5 |
| q-aws-05 | IAM đánh giá quyền thế nào? Vai trò của SCP, permission boundary, resource policy và explicit deny. ⭐ *(có sẵn)* | 3.1 |
| q-aws-24 | Truy cập tài nguyên chéo account bằng AssumeRole thế nào? External ID và confused deputy là gì? | 3.1 |
| q-aws-25 | KMS và envelope encryption hoạt động thế nào? Vì sao không mã hoá trực tiếp dữ liệu lớn bằng KMS? | 3.2 |
| q-aws-26 | Quản lý secret với Secrets Manager và rotation mật khẩu database mà ứng dụng không mất kết nối thế nào? | 3.2 |
| q-aws-27 | Request lỗi 502/503 khi scale in hoặc deploy trên ALB + ECS: nguyên nhân và cách graceful shutdown Spring Boot? ⭐ | 3.3 |
| q-aws-28 | Chọn chính sách auto scaling thế nào (target tracking, step, theo hàng đợi)? Xử lý scale lên xuống liên tục ra sao? | 3.3 |
| q-aws-29 | Giám sát ứng dụng trên AWS: CloudWatch metric, log, alarm, X-Ray dùng thế nào? Alarm nào bắt buộc phải có? | 3.4 |
| q-aws-30 | Những khoản chi phí AWS hay bị bỏ sót và cách giảm chi phí mà không giảm độ tin cậy? ⭐ | 3.4 |
| q-aws-31 | Thiết kế một hệ thống thương mại điện tử trên AWS: các thành phần và lý do chọn từng dịch vụ? ⭐ | 3.5 |
| q-aws-32 | CI/CD deploy lên AWS mà không lưu access key dài hạn thế nào (OIDC, role)? Tách môi trường bằng nhiều account ra sao? | 3.5 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-aws-06 | Thiết kế chịu lỗi: multi-AZ và multi-Region, RTO và RPO, các chiến lược DR. ⭐ *(có sẵn)* | 4.1 |
| q-aws-33 | Một Region gặp sự cố kéo dài: các bước chuyển sang Region dự phòng, dữ liệu và phụ thuộc ẩn cần lưu ý? | 4.1 |
| q-aws-34 | Kể một sự cố AWS trên production bạn từng gặp hoặc biết: nguyên nhân và cách phòng tránh. ⭐ | 4.2 |
| q-aws-35 | Một Availability Zone gặp sự cố, hệ thống vẫn sập dù "đã multi-AZ": vì sao và thiết kế lại thế nào? | 4.2 |
| q-aws-36 | Lambda hoặc API bị throttle vì chạm service quota: phân tích và phòng tránh (reserved concurrency, quota, backoff)? | 4.2 |

### 25.3 Việc kỹ thuật kèm theo

- Validator: thêm `"aws": {"basic": 8, "intermediate": 12, "advanced": 11, "expert": 5}` vào `TOPIC_LEVEL_QUOTA`; cập nhật câu hạn mức trong SPEC.
- Viết lại `aws-vpc-microservices` theo khung chuẩn, giữ slug và id.
- Giá dịch vụ chỉ nêu ở mức độ lớn, ghi rõ "số liệu minh hoạ, phụ thuộc Region và thời điểm"; tên dịch vụ, giới hạn mặc định, hành vi theo tài liệu AWS tại thời điểm viết.
- Sau khi viết xong: chạy validator và test web (parse mọi khối ` ```flow `), deploy web, kiểm tra sơ đồ trên trình duyệt. Mobile làm sau khi hoàn thành web.

---

### 25.4 Kết quả (2026-11-14)

- **15 bài**: 14 bài mới và viết lại `aws-vpc-microservices` theo khung chuẩn (giữ slug, id). Mỗi bài có Tổng quan, mục 1.5, 2 sơ đồ động (30 sơ đồ, đều có ít nhất một sơ đồ trong mục Cơ chế), mục Bẫy dạng sự cố (4–6 sự cố mỗi bài, tập trung chi phí, quyền, giới hạn dịch vụ); bài advanced/expert có "Vận hành production", bài expert có case study (mất Region `ap-southeast-1`, tám post-mortem).
- Độ dài (từ, gồm code và bảng): basic 4.205–4.528 (vượt nhẹ mức ~4.000 vì mục 3 và 4 đều phải ≥ 1.000 từ); intermediate 4.694–4.938; advanced 5.467–5.733; expert 6.007–6.444. Mọi bài đạt tối thiểu mục 3 và 4 theo cấp.
- Giá dịch vụ chỉ nêu ở mức độ lớn, ghi rõ "số liệu minh hoạ"; post-mortem là tình huống minh hoạ, chỉ nhắc sự cố công khai của AWS ở mức tóm tắt.
- **36 câu**: 30 câu mới (07–36), 6 câu cũ gắn bài (01 → fundamentals, 02 và 03 → vpc, 04 → messaging, 05 → iam-advanced, 06 → high-availability-dr); 15 câu ⭐. Hạn mức 8 / 12 / 11 / 5 khai báo trong `TOPIC_LEVEL_QUOTA` và SPEC.
- Validator: 0 lỗi cho `aws`; `relatedArticles` giữa các bài AWS đã hai chiều; còn cảnh báo liên kết một chiều sang chủ đề khác.

## 26. Chi tiết chủ đề DevOps & Cloud-native (đã duyệt, viết xong và deploy web 2026-11-14)

Thay cho danh sách 5 bài ở mục 12. Ví dụ xuyên suốt: **ShopNow** (các service Spring Boot 3 / Java 21 đóng gói Docker, chạy trên Kubernetes, pipeline CI/CD bằng GitHub Actions và GitOps với Argo CD, hạ tầng bằng Terraform, giám sát bằng Prometheus và Grafana). Nội dung **không gắn với nhà cung cấp cloud**; phần riêng của AWS (ECS, EKS, ALB, auto scaling, IAM) chỉ **liên kết** sang chủ đề AWS (mục 25). Kiến thức đã có ở chủ đề khác chỉ liên kết: actuator, probe và HikariCP (`spring-boot-production`), observability (`system-design-observability`), bí mật và chuỗi cung ứng phần mềm (`cryptography-secrets`, `threat-modeling-secure-sdlc`), consumer Kafka và rebalance khi deploy (`kafka-consumer-rebalancing`), vận hành Kafka/Elasticsearch.

Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, quy tắc sơ đồ động và quy tắc mục 3–4 chi tiết ở mục 0. Mục Bẫy viết theo dạng sự cố (triệu chứng, nguyên nhân gốc, khắc phục, phòng ngừa).

Kết quả: 15 bài (`content/articles/`) và 36 câu hỏi (`content/questions/devops.yml`, 9/11/11/5, 13 câu ⭐); `devops` đã thêm vào taxonomy (Topic.java, web, SPEC, validator); validator 0 lỗi. Đã build lại image backend và web: web có trang chủ đề DevOps, 30 sơ đồ động hiển thị đúng. Mobile làm sau.

### 26.0 Việc kỹ thuật trước khi viết

`devops` là chủ đề mới, cần thêm vào taxonomy (như `spring` ở mục 16.0; không cần migration DB vì cột `topic` là `varchar`):

| Nơi | Thay đổi |
|---|---|
| `backend/.../domain/Topic.java` | Thêm `DEVOPS("devops", "DevOps")` |
| `web/src/api/types.ts`, `web/src/lib/labels.ts` | Thêm slug `devops`, tên "DevOps", mô tả "Docker, Kubernetes, CI/CD, IaC, SRE" |
| `content/tools/validate_content.py`, `content/SPEC.md` | Thêm `devops` vào `TOPICS`, bảng chủ đề và hạn mức câu hỏi |
| `mobile/src/...` | Chạy `scripts/sync-shared.sh` khi làm mobile (để sau) |
| Docker | Build lại image `backend` và `web` |

Lưu ý triển khai: image `backend` chép **toàn bộ** thư mục `content/` lúc build. Khi build lại, nội dung của các chủ đề khác đang viết dở trong repo (hiện là AWS) cũng vào image; cần kiểm tra validator toàn repo, hoặc phối hợp thời điểm build với phiên đang làm chủ đề đó.

### 26.1 Lộ trình nấc thang (15 bài)

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `devops-fundamentals` | DevOps là gì: văn hoá và thực hành (CI, CD, IaC, observability, phản hồi nhanh); continuous delivery và continuous deployment; chỉ số DORA (tần suất deploy, lead time, tỉ lệ thay đổi lỗi, thời gian khôi phục); 12-factor app; đường đi của một thay đổi từ commit tới production ở ShopNow | basic | 🆕 | — | (1) Commit → CI build, test → artifact → deploy staging → kiểm tra → production; (2) Sự cố sau deploy: phát hiện, rollback, postmortem, cải tiến | 01, 02, 03 |
| 1.2 | `docker-fundamentals` | Container và VM; namespace và cgroup; image, layer, union filesystem (overlayfs); Dockerfile và cache layer; `docker run`, port, volume, network; registry, tag và digest; Docker Compose cho môi trường dev | basic | 🆕 | 1.1 | (1) `docker build`: từng lệnh thành layer, cache trúng và trượt; (2) `docker run`: kéo image, tạo namespace và cgroup, khởi động PID 1 | 04, 05, 06 |
| 1.3 | `linux-network-basics` | Linux và mạng cho backend developer: process, PID 1, tín hiệu (SIGTERM, SIGKILL), exit code; file descriptor, `ulimit`; DNS, TCP, port, kết nối và timeout; công cụ `curl`, `dig`, `ss`, `top`, `strace` ở mức dùng được; đọc log và debug trong container | basic | 🆕 | 1.2 | (1) Request từ client: DNS → TCP → TLS → HTTP, mỗi chặng lỗi ra sao; (2) Dừng tiến trình: SIGTERM, chờ, SIGKILL; ứng dụng không phải PID 1 thì không nhận tín hiệu | 07, 08, 09 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `docker-java-images` | Đóng gói Spring Boot: multi-stage build, layered jar, Buildpacks và Jib, base image (JRE, distroless), user không phải root, kích thước và quét lỗ hổng; JVM trong container: nhận giới hạn cgroup, `MaxRAMPercentage`, số CPU, bộ nhớ ngoài heap, vì sao bị OOMKilled | intermediate | 🆕 | 1.2 | (1) Multi-stage build: giai đoạn build Maven, tách layer, giai đoạn chạy chỉ có JRE; (2) JVM khởi động trong container đọc cgroup để tính heap và số luồng | 10, 11 |
| 2.2 | `kubernetes-fundamentals` | Kubernetes cho backend: control plane (API server, etcd, scheduler, controller manager), node (kubelet, container runtime, kube-proxy); mô hình trạng thái mong muốn và vòng reconcile; Pod, ReplicaSet, Deployment, Service, namespace, label và selector; `kubectl` | intermediate | 🆕 | 1.2 | (1) `kubectl apply` Deployment: API server, controller tạo ReplicaSet và Pod, scheduler chọn node, kubelet chạy container; (2) Request tới Service: DNS, ClusterIP, kube-proxy chọn Pod sẵn sàng | 12, 13 |
| 2.3 | `kubernetes-config-probes-resources` | Chạy ứng dụng đúng cách trên Kubernetes: ConfigMap và Secret (biến môi trường, file), liveness, readiness, startup probe; requests và limits, QoS class, scheduler dùng requests, CPU throttling và OOMKill; Ingress và Gateway API ở mức dùng được | intermediate | 🆕 | 2.2, Spring: vận hành production | (1) Pod khởi động: startup probe, readiness bật, nhận traffic; readiness tắt khi phụ thuộc lỗi; (2) Container vượt limit bộ nhớ: kernel OOM kill, kubelet khởi động lại, CrashLoopBackOff | 14, 15, 16 |
| 2.4 | `cicd-pipeline` | Thiết kế pipeline CI/CD: trunk-based development, build một lần và promote artifact bất biến qua môi trường, test theo tầng, cache, bí mật trong CI (OIDC thay cho khoá cố định), GitOps với Argo CD; migration database khi deploy (expand và contract); SBOM và ký image ở mức liên kết sang Security | intermediate | 🆕 | 1.1, 2.1 | (1) GitOps: merge PR cập nhật tag image, Argo CD phát hiện lệch, đồng bộ cluster; (2) Đổi tên cột không gián đoạn: expand, deploy code đọc ghi cả hai, backfill, contract | 17, 18 |
| 2.5 | `deployment-strategies` | Chiến lược deploy: recreate, rolling update (`maxSurge`, `maxUnavailable`), blue-green, canary và phân tích tự động, feature flag; tương thích ngược của API, schema và sự kiện; rollback an toàn và khi nào rollback không đủ | intermediate | 🆕 | 2.2, 2.4 | (1) Rolling update: Pod mới sẵn sàng thì Pod cũ mới dừng; (2) Canary 5% → 25% → 100%, tỉ lệ lỗi vượt ngưỡng thì tự rollback | 19, 20 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `kubernetes-zero-downtime` | Deploy không lỗi: trình tự dừng Pod (endpoint bị gỡ và SIGTERM chạy song song), `preStop`, graceful shutdown của Spring Boot, `terminationGracePeriodSeconds`, request dài và consumer Kafka; PodDisruptionBudget, drain node, nâng cấp cluster | advanced | 🆕 | 2.3, 2.5 | (1) Pod bị dừng: race giữa gỡ endpoint và SIGTERM gây 502, `preStop` sửa thế nào; (2) Drain node với PDB: Pod bị đuổi dần, không lúc nào dưới số tối thiểu | 21, 22 |
| 3.2 | `kubernetes-autoscaling` | Tự co giãn: HPA (metric, thuật toán, cửa sổ ổn định), VPA, KEDA theo lag Kafka và hàng đợi, Cluster Autoscaler và Karpenter; JVM warm-up, giới hạn theo số partition, dung lượng dự phòng | advanced | 🆕 | 2.3, Kafka: consumer group | (1) Vòng HPA: đọc metric, tính số replica, chờ ổn định, scale; (2) Lag Kafka tăng: KEDA thêm Pod, Pod pending, autoscaler thêm node | 23, 24 |
| 3.3 | `infrastructure-as-code` | Hạ tầng bằng code: Terraform (provider, state, plan và apply, remote state và khoá, module, môi trường, drift, import); quản lý manifest Kubernetes bằng Helm và Kustomize; review hạ tầng như review code, policy as code | advanced | 🆕 | 2.4 | (1) `terraform plan` và `apply` với remote state có khoá; (2) Drift: ai đó sửa tay trên console, plan phát hiện, xử lý | 25, 26 |
| 3.4 | `kubernetes-security` | Bảo mật Kubernetes: RBAC và ServiceAccount, workload identity với cloud, NetworkPolicy, Pod Security Standards, securityContext, quản lý bí mật (External Secrets, mã hoá etcd), chính sách image (chỉ image đã ký, từ registry tin cậy) | advanced | 🆕 | 2.3, Security: bảo mật giữa các service | (1) Pod gọi API cloud bằng workload identity, không có khoá cố định; (2) NetworkPolicy chặn Pod bị chiếm quyền gọi database | 27, 28 |
| 3.5 | `sre-slo-incident` | SRE thực hành: SLI, SLO, error budget và chính sách dùng error budget; cảnh báo theo burn rate nhiều cửa sổ; on-call, runbook, quy trình xử lý sự cố (vai trò, liên lạc), postmortem không đổ lỗi | advanced | 🆕 | 1.1, System Design: observability | (1) Error budget bị đốt nhanh: cảnh báo burn rate 1 giờ và 5 phút cùng kêu, trực ca xử lý; (2) Vòng đời sự cố: phát hiện, chỉ huy, giảm thiểu, khôi phục, postmortem | 29, 30, 31 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | | Nên đọc trước | Sơ đồ động dự kiến | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `kubernetes-production-incidents` | Sự cố Kubernetes production dạng post-mortem: OOMKilled, CrashLoopBackOff, CPU throttling làm tăng độ trễ, liveness probe gây khởi động lại dây chuyền, Pod pending vì thiếu tài nguyên, ImagePullBackOff, DNS chậm (`ndots`, conntrack), node bị đuổi Pod vì áp lực đĩa và bộ nhớ, deploy làm cạn connection database; bộ công cụ điều tra (`describe`, `logs --previous`, event, ephemeral container) | expert | 🆕 | 3.1, 3.2, 3.5 | (1) CPU throttling: quota CFS hết giữa chu kỳ, request chờ, p99 tăng dù CPU trung bình thấp; (2) Liveness phụ thuộc database: database chậm, mọi Pod bị khởi động lại, sập toàn bộ | 32, 33 |
| 4.2 | `platform-engineering` | Thiết kế nền tảng triển khai cho nhiều đội: golden path (template service, pipeline, dashboard mặc định), môi trường và preview environment, GitOps nhiều cluster, quản lý cấu hình và bí mật, backup và DR cho cluster (Velero, etcd), chi phí (requests thừa, bin packing, spot) | expert | 🆕 | 3.3, 3.4, 4.1 | (1) Tạo service mới theo golden path: từ template tới production trong một ngày; (2) Mất một cluster: dựng lại từ Git và backup, chuyển traffic | 34, 35, 36 |

So với kế hoạch ban đầu (5 bài): thêm 3 bài nền (1.1 DevOps, 1.2 Docker cơ bản, 1.3 Linux và mạng), tách Kubernetes thành nền tảng (2.2) và cấu hình, probe, tài nguyên (2.3), thêm IaC (3.3), bảo mật Kubernetes (3.4), SRE (3.5) và nền tảng cho nhiều đội (4.2). Tổng 15 bài.

### 26.2 Danh sách 36 câu hỏi

**Hạn mức:** 36 câu = 9 Junior + 11 Middle + 11 Senior + 5 Senior+. ⭐ = `frequent: true`.

**Junior (`basic`) – 9 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-devops-01 | DevOps là gì? Các chỉ số DORA đo điều gì? ⭐ | 1.1 |
| q-devops-02 | 12-factor app là gì? Những nguyên tắc nào quan trọng nhất khi chạy trên container? | 1.1 |
| q-devops-03 | CI, continuous delivery và continuous deployment khác nhau thế nào? | 1.1 |
| q-devops-04 | Container khác máy ảo thế nào? Namespace và cgroup làm gì? ⭐ | 1.2 |
| q-devops-05 | Image, layer và container là gì? Viết Dockerfile thế nào để tận dụng cache? | 1.2 |
| q-devops-06 | Port mapping, volume và network trong Docker hoạt động thế nào? Docker Compose dùng khi nào? | 1.2 |
| q-devops-07 | SIGTERM và SIGKILL khác nhau thế nào? Vì sao ứng dụng trong container không dừng sạch khi không phải PID 1? ⭐ | 1.3 |
| q-devops-08 | Một request từ client tới service đi qua những chặng nào? Debug lỗi kết nối bằng công cụ gì? | 1.3 |
| q-devops-09 | File descriptor là gì? Lỗi "too many open files" xử lý thế nào? | 1.3 |

**Middle (`intermediate`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-devops-10 | Viết Dockerfile tốt cho ứng dụng Spring Boot thế nào? ⭐ | 2.1 |
| q-devops-11 | JVM chạy trong container cần cấu hình gì? Vì sao Pod Java bị OOMKilled dù heap còn trống? | 2.1 |
| q-devops-12 | Kiến trúc Kubernetes gồm những thành phần nào? Vòng reconcile là gì? ⭐ | 2.2 |
| q-devops-13 | Pod, ReplicaSet, Deployment và Service khác nhau thế nào? Service định tuyến tới Pod ra sao? | 2.2 |
| q-devops-14 | Liveness, readiness và startup probe khác nhau thế nào? Cấu hình cho Spring Boot ra sao? ⭐ | 2.3 |
| q-devops-15 | Requests và limits là gì? QoS class ảnh hưởng gì? | 2.3 |
| q-devops-16 | ConfigMap và Secret dùng thế nào? Quản lý cấu hình theo môi trường ra sao? | 2.3 |
| q-devops-17 | Thiết kế pipeline CI/CD cho microservice thế nào? GitOps là gì? ⭐ | 2.4 |
| q-devops-18 | Đổi schema database khi deploy không gián đoạn thế nào (expand và contract)? | 2.4 |
| q-devops-19 | Rolling update, blue-green và canary khác nhau thế nào? Khi nào chọn cái nào? ⭐ | 2.5 |
| q-devops-20 | Feature flag dùng để làm gì? Rollback an toàn cần những điều kiện gì? | 2.5 |

**Senior (`advanced`) – 11 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-devops-21 | Graceful shutdown Spring Boot trên Kubernetes: vì sao deploy vẫn gây lỗi 502 và sửa thế nào? ⭐ | 3.1 |
| q-devops-22 | PodDisruptionBudget là gì? Drain node và nâng cấp cluster không gián đoạn ra sao? | 3.1 |
| q-devops-23 | HPA hoạt động thế nào? Vì sao ứng dụng JVM scale chậm hoặc dao động? ⭐ | 3.2 |
| q-devops-24 | Scale consumer theo lag hàng đợi (KEDA) và tự thêm node (Cluster Autoscaler, Karpenter) thế nào? | 3.2 |
| q-devops-25 | Terraform state, plan, apply hoạt động thế nào? Xử lý drift ra sao? ⭐ | 3.3 |
| q-devops-26 | Helm và Kustomize khác nhau thế nào? Quản lý manifest nhiều môi trường ra sao? | 3.3 |
| q-devops-27 | Bảo mật Kubernetes gồm những lớp nào (RBAC, ServiceAccount, NetworkPolicy, Pod Security)? | 3.4 |
| q-devops-28 | Quản lý bí mật trên Kubernetes thế nào cho an toàn? | 3.4 |
| q-devops-29 | SLI, SLO và error budget là gì? Dùng error budget để ra quyết định thế nào? ⭐ | 3.5 |
| q-devops-30 | Cảnh báo theo burn rate là gì? Vì sao tốt hơn cảnh báo theo ngưỡng? | 3.5 |
| q-devops-31 | Quy trình xử lý sự cố và postmortem không đổ lỗi gồm những gì? | 3.5 |

**Senior+ (`expert`) – 5 câu**

| id | Câu hỏi | Bài |
|---|---|---|
| q-devops-32 | Pod bị OOMKilled, CrashLoopBackOff hoặc CPU throttling: điều tra thế nào? ⭐ | 4.1 |
| q-devops-33 | Kể một sự cố Kubernetes trên production và cách phòng tránh. | 4.1 |
| q-devops-34 | Thiết kế nền tảng triển khai cho nhiều đội (golden path, GitOps nhiều cluster) thế nào? | 4.2 |
| q-devops-35 | Backup và khôi phục thảm hoạ cho Kubernetes cluster thế nào? | 4.2 |
| q-devops-36 | Giảm chi phí chạy Kubernetes mà không ảnh hưởng độ tin cậy thế nào? | 4.2 |

### 26.3 Việc kỹ thuật kèm theo

- Thực hiện các thay đổi taxonomy ở mục 26.0; validator thêm `"devops": {"basic": 9, "intermediate": 11, "advanced": 11, "expert": 5}`.
- Sau khi viết xong: chạy validator, build lại image `backend` và `web`, chạy lại container, kiểm tra trang chủ đề DevOps và hiển thị sơ đồ trên web. Mobile làm sau khi hoàn thành web.

---

## 27. Bộ câu hỏi trắc nghiệm (mỗi chủ đề 50 câu)

Bổ sung ngoài lộ trình bài viết: mỗi chủ đề có bộ **50 câu trắc nghiệm** 4 phương án (`content/quizzes/<topic>.yml`, định dạng ở `content/SPEC.md` mục 3.1), gồm câu **chọn 1** và câu **chọn nhiều** đáp án đúng, có giải thích và liên kết sang bài viết. Phân bố: 14 `basic`, 16 `intermediate`, 12 `advanced`, 8 `expert`; khoảng 35 câu chọn 1 và 15 câu chọn nhiều.

Hạ tầng đã làm (dùng chung mọi chủ đề): bảng `quiz_question` (migration V2), importer đọc `content/quizzes/`, `GET /api/quizzes?topic=`, `quizCount` trong `/api/topics`, trang `/topics/:slug/quiz` trên web (lọc cấp độ, dạng câu, số câu; chấm ngay; kết quả và làm lại câu sai; điểm cao nhất lưu cục bộ), kiểm tra trong `validate_content.py`. Mobile làm sau cùng với phần còn lại.

| Chủ đề | Trắc nghiệm | Ghi chú |
|---|---|---|
| java | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều |
| spring | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều |
| design-pattern | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều; phủ cả 23 pattern GoF, pattern trong Spring, Java hiện đại, refactoring |
| solid-clean | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (7 câu chỉ 2 đáp án đúng); phủ SOLID, Clean Code, nguyên lý thiết kế, layered, Hexagonal, Modulith, DDD |
| system-design | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (10 câu 2 đáp án đúng, 5 câu 3 đáp án đúng); phủ scaling, caching, queue, resilience, consistency/CAP, saga/outbox, observability, rate limiter, flash sale |
| security | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (8 câu 2 đáp án đúng, 7 câu 3 đáp án đúng); phủ CIA, mật khẩu, session, TLS, JWT, OAuth2/OIDC, Spring Security, phân quyền, OWASP, mật mã và bí mật, zero trust, threat modeling |
| kafka | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (10 câu 2 đáp án đúng, 5 câu 3 đáp án đúng); phủ topic/partition/offset, producer, retention và compaction, rebalance, xử lý lỗi, replication/KRaft, exactly-once, schema, outbox/CDC, vận hành và sự cố |
| redis | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (8 câu 2 đáp án đúng, 7 câu 3 đáp án đúng); phủ cấu trúc dữ liệu, TTL, Spring Data Redis, caching, persistence, hiệu năng, Lua/transaction, Pub/Sub/Streams, Sentinel, Cluster, eviction, lock, hot/big key, vận hành và sự cố |
| database | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (7 câu 2 đáp án đúng, 8 câu 3 đáp án đúng); PostgreSQL là chính: SQL, ACID/WAL, index, khoá, connection pool, isolation/MVCC, replication, EXPLAIN, phân trang, partitioning/sharding, migration không downtime |
| elasticsearch | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (8 câu 2 đáp án đúng, 7 câu 3 đáp án đúng); phủ inverted index, mapping, CRUD và NRT, analyzer, BM25, Query DSL, aggregation, đường ghi, vì sao nhanh, thực thi search, mô hình hoá, shard sizing, tìm kiếm sản phẩm/vector, đồng bộ database, vận hành |
| aws | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (10 câu 2 đáp án đúng, 5 câu 3 đáp án đúng); phủ Region/AZ/VPC, IAM, S3, mạng, compute (ECS/Lambda), RDS/Aurora, DynamoDB, SQS/SNS/EventBridge/Kinesis, KMS/Secrets Manager, ALB và auto scaling, chi phí, HA/DR, sự cố |
| devops | 50 (xong) | 14 / 16 / 12 / 8; 35 chọn 1, 15 chọn nhiều (10 câu 2 đáp án đúng, 5 câu 3 đáp án đúng); phủ DevOps và DORA, 12-factor, Docker (namespace/cgroup, cache, volume), Linux và mạng (SIGTERM, PID 1, file descriptor), image Java và OOMKilled, kiến trúc Kubernetes, probe, requests/limits và throttling, ConfigMap/Secret, CI/CD và GitOps, expand-contract, chiến lược deploy, zero-downtime (preStop, PDB), autoscaling (HPA, KEDA), IaC (Terraform, Helm/Kustomize), bảo mật Kubernetes, SLO và burn rate, sự cố production, platform engineering và DR |

---

## 28. Chi tiết chủ đề AI & AI Agents (`ai`) — chủ đề trọng yếu (đã duyệt 2026-11-17; bài, lab, câu hỏi xong 2026-11-19)

**Tiến độ (2026-11-19):** đủ 4 nấc: Nấc 1 (3 bài, lab 01–03), Nấc 2 (6 bài, lab 04–08), Nấc 3 (6 bài, lab 09–14), Nấc 4 (3 bài expert, capstone `WorkOrchestrator` + `ActionPlannerCheckTest`); 42/42 câu hỏi (9 basic + 14 intermediate + 13 advanced + 6 expert); validator 0 lỗi. Lab chưa biên dịch với SDK trên máy dev (mirror Maven nội bộ), đã kiểm tra cú pháp toàn bộ, đối chiếu tên API với mã nguồn SDK, chạy thật phần không phụ thuộc SDK (dữ liệu, BM25, MCP server, test kiểm tra quyết định của capstone 7/7). Còn lại: 50 câu trắc nghiệm, build lại web.

**Mục tiêu đầu ra.** Học xong chủ đề, người đọc **tự thiết kế, xây và vận hành được một hệ thống multi-agent** nhận một mục tiêu công việc, lập kế hoạch, chia việc cho các agent chuyên trách, tự động chạy theo kế hoạch đã duyệt (kể cả chạy định kỳ), có người duyệt ở điểm rủi ro, có đánh giá chất lượng, quan sát được và kiểm soát được chi phí. Cụ thể, người đọc làm được:

1. Gọi LLM từ Java/Spring Boot đúng cách (token, chi phí, streaming, lỗi, retry), viết prompt và structured output ổn định.
2. Cho model dùng tool, xây RAG trên tài liệu nội bộ, viết agent loop từ đầu không cần framework.
3. Chọn đúng mẫu workflow hoặc agent; kết nối hệ thống nội bộ qua MCP.
4. Thiết kế multi-agent: phân rã công việc thành kế hoạch (task DAG), giao việc có hợp đồng rõ, cô lập context, gộp kết quả.
5. Đưa agent lên production: durable execution, human-in-the-loop, eval, tracing, bảo mật trước prompt injection, ngân sách chi phí.
6. Hoàn thành dự án capstone **ShopNow AI Work Orchestrator** chạy được.

**Ví dụ xuyên suốt: ShopNow** (giống các chủ đề khác). Bộ phận CSKH và vận hành nhận ~3.000 ticket/ngày, nhiều việc lặp lại theo lịch (đối soát hoàn tiền, báo cáo giao trễ hằng tuần, chuẩn bị chiến dịch khuyến mãi). Các bài đi từ phân loại một ticket (bài 1.1) → trả lời dựa trên chính sách (RAG) → agent xử lý một ticket bằng tool tra đơn → đội agent tự xử lý cả lô công việc đã lên kế hoạch (capstone).

**Lựa chọn công nghệ.**

| Hạng mục | Chọn | Lý do |
|---|---|---|
| Ngôn ngữ | Java 21 | Người đọc là Java backend; virtual thread hợp với gọi LLM song song |
| Gọi model | SDK chính thức `com.anthropic:anthropic-java` (3.9.0) | API ổn định, có tool use, structured output, streaming; học cơ chế thật, không bị framework che |
| Model | Claude Opus 5.5 (mặc định), Haiku 5.5 cho việc đơn giản | Đổi bằng biến môi trường; khái niệm áp dụng được cho OpenAI, Gemini, model mở |
| Framework | Spring AI 2.x, LangChain4j: giới thiệu và so sánh ở bài 2.4, 2.6, 4.2 | Hiểu vòng lặp tự viết trước, rồi mới dùng framework (khuyến nghị của Anthropic "Building effective agents") |
| Giao thức | MCP (spec 2026-07-28), A2A 1.0 | Chuẩn mở cho tool và giao tiếp giữa agent |
| Hạ tầng capstone | Spring Boot, PostgreSQL (+pgvector), hàng đợi việc trong DB, sau đó Kafka | Dùng lại kiến thức các chủ đề Database, Kafka, System Design |

**Thực hành.** Dự án Maven `labs/ai-agents/` đi kèm (mỗi bài một gói `labNN`, chạy bằng `mvn exec:java`). Mục 4 của mỗi bài kết thúc bằng mục con **"Thực hành"**: việc cần làm, lệnh chạy, tiêu chí hoàn thành. Capstone ở `labs/ai-agents/.../capstone`.

Mọi bài tuân theo `ARTICLE_WRITING_RULES.md`, quy tắc nấc thang, sơ đồ động và mục 3–4 chi tiết ở mục 0. Số liệu, giá, phiên bản ghi rõ thời điểm (11/2026).

### 28.1 Lộ trình nấc thang (18 bài)

**Nấc 1 – Nền tảng** (Junior)

| # | slug | Nội dung | level | Nên đọc trước | Sơ đồ động dự kiến | Lab | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 1.1 | `ai-llm-fundamentals` | AI, ML, LLM là gì; token, tokenizer, context window; sinh văn bản từng token; transformer và attention ở mức khái niệm; pre-training, post-training, model suy luận (thinking); hallucination, knowledge cutoff; họ model và chọn model; chi phí và độ trễ; bản đồ toàn chủ đề | basic | — | (1) Sinh từng token; (2) Một request từ ShopNow tới model và quay về | lab01 | 01, 02, 03 |
| 1.2 | `ai-llm-api-java` | Gọi LLM từ Java/Spring Boot: Messages API, vai trò system/user/assistant, API không trạng thái và lịch sử hội thoại, streaming (TTFT), stop reason, lỗi và retry, timeout, rate limit, đếm chi phí, tích hợp Spring Boot | basic | 1.1 | (1) Hội thoại nhiều lượt: client gửi lại lịch sử; (2) Streaming SSE; (3) Lỗi 429, SDK retry với backoff | lab02 | 04, 05, 06 |
| 1.3 | `ai-prompt-engineering` | Prompt engineering cho kỹ sư: cấu trúc prompt (vai trò, ngữ cảnh, quy tắc, ví dụ, định dạng), thẻ XML, few-shot, thinking và effort, structured output, tách dữ liệu khỏi chỉ dẫn, prompt là code (version, test bằng bộ mẫu) | basic | 1.2 | (1) Vòng cải tiến prompt bằng bộ mẫu; (2) Structured output: schema → output khớp schema → object Java | lab03 | 07, 08, 09 |

**Nấc 2 – Core** (Middle)

| # | slug | Nội dung | level | Nên đọc trước | Sơ đồ động dự kiến | Lab | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 2.1 | `ai-tool-use` | Tool use (function calling): định nghĩa tool bằng JSON Schema, vòng `tool_use` → thực thi → `tool_result`, gọi song song, lỗi tool, `strict`; thiết kế tool cho agent (ACI): ít mà chất, tên rõ, trả ngữ cảnh có ý nghĩa, giới hạn token, poka-yoke | intermediate | 1.3 | (1) Một vòng tool use tra đơn hàng; (2) Hai tool gọi song song và lỗi một tool | lab04 | 10, 11 |
| 2.2 | `ai-embeddings-vector-search` | Embedding và độ tương đồng (cosine), model embedding, chunking, vector database (pgvector), chỉ mục HNSW và IVFFlat, lọc metadata, hybrid với full-text | intermediate | 1.1, Database: index | (1) Ingest: tài liệu → chunk → embedding → lưu; (2) Truy vấn: câu hỏi → embedding → tìm láng giềng gần | lab05 | 12, 13 |
| 2.3 | `ai-rag` | RAG: pipeline ingest và truy vấn, prompt có trích dẫn, lỗi retrieval điển hình, hybrid search (BM25 + vector), rerank, contextual retrieval, khi nào không cần RAG (tài liệu < 200K token), đánh giá RAG | intermediate | 2.2 | (1) Trả lời câu hỏi chính sách đổi trả có trích dẫn; (2) Hybrid + rerank | lab05 | 14, 15, 16 |
| 2.4 | `ai-agent-fundamentals` | Agent là gì: augmented LLM, agent loop (quan sát → suy nghĩ → hành động), workflow và agent, điều kiện dừng, ReAct, viết agent từ đầu bằng Java (vòng lặp tự viết và tool runner), khi nào **không** cần agent; framework (Spring AI, LangChain4j, Claude Agent SDK) | intermediate | 2.1 | (1) Agent xử lý ticket: tra đơn → tra chính sách → đề xuất; (2) Vòng lặp chạm giới hạn và dừng an toàn | lab06 | 17, 18 |
| 2.5 | `ai-workflow-patterns` | Năm mẫu workflow: prompt chaining, routing, parallelization (sectioning, voting), orchestrator-workers, evaluator-optimizer; cài đặt bằng Java 21 (virtual thread, structured concurrency); chọn mẫu | intermediate | 2.4 | (1) Routing ticket tới model/luồng phù hợp; (2) Orchestrator-workers; (3) Evaluator-optimizer viết email | lab07 | 19, 20 |
| 2.6 | `ai-mcp` | Model Context Protocol: host, client, server; tools, resources, prompts; transport stdio và Streamable HTTP; spec 2026-07-28 (không trạng thái); xây MCP server cho hệ thống đơn hàng ShopNow bằng Java; bảo mật và phân quyền; MCP so với function calling và A2A | intermediate | 2.1 | (1) Host khám phá và gọi tool qua MCP server; (2) Ủy quyền OAuth cho MCP server từ xa | lab08 | 21, 22, 23 |

**Nấc 3 – Nâng cao** (Senior)

| # | slug | Nội dung | level | Nên đọc trước | Sơ đồ động dự kiến | Lab | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 3.1 | `ai-context-engineering-memory` | Context engineering: context rot, ngân sách attention, system prompt đúng độ cao, nạp ngữ cảnh đúng lúc (just-in-time); memory ngắn hạn, dài hạn, ghi chú có cấu trúc; compaction, context editing; prompt caching và lịch sử chỉ-nối-thêm (append-only) | advanced | 2.4 | (1) Agent chạy dài: chạm ngưỡng, compaction, tiếp tục từ ghi chú; (2) Prompt cache trúng và trượt | lab09 | 24, 25 |
| 3.2 | `ai-multi-agent-architecture` | Multi-agent: khi nào đáng (chi phí token ~15 lần chat), kiến trúc orchestrator-worker/supervisor, phân cấp, pipeline, handoff, blackboard; hợp đồng giao việc (mục tiêu, định dạng kết quả, công cụ, ranh giới); cô lập context, tóm tắt kết quả; A2A cho agent khác hệ thống; lỗi điển hình (trùng việc, mâu thuẫn, chờ nhau) | advanced | 2.5, 3.1 | (1) Lead agent giao 3 việc song song và tổng hợp; (2) Handoff giữa agent CSKH và agent hoàn tiền | lab10 | 26, 27, 28 |
| 3.3 | `ai-agent-planning` | Lập kế hoạch và phân rã công việc: plan-and-execute, kế hoạch là dữ liệu (JSON task DAG có phụ thuộc, tiêu chí hoàn thành), duyệt kế hoạch, thực thi theo thứ tự topo và song song, kiểm chứng từng bước, lập lại kế hoạch khi lỗi; công việc định kỳ đã lên kế hoạch (chạy theo lịch) | advanced | 3.2 | (1) Mục tiêu → planner → DAG → người duyệt → thực thi; (2) Một task thất bại → replan phần còn lại | lab11 | 29, 30 |
| 3.4 | `ai-agent-production-reliability` | Agent tin cậy ở production: durable execution (checkpoint, chạy tiếp sau sự cố), idempotency cho tool có tác dụng phụ, human-in-the-loop (duyệt, sửa, từ chối), chạy dài và bất đồng bộ (hàng đợi, Kafka), timeout, ngân sách token/tiền, deploy không làm hỏng agent đang chạy | advanced | 3.3, Kafka/System Design | (1) Worker chết giữa chừng, agent chạy tiếp từ checkpoint; (2) Hoàn tiền cần người duyệt | lab12 | 31, 32 |
| 3.5 | `ai-agent-evals-observability` | Đánh giá agent: task, trial, transcript, grader (code, LLM-judge, người), pass@k và pass^k, bộ eval từ dữ liệu thật, chạy trong CI; quan sát: tracing (OpenTelemetry GenAI), metric token, chi phí, số bước, tỉ lệ thành công | advanced | 3.2 | (1) Pipeline eval: chạy task nhiều lần, chấm, so với baseline; (2) Trace một lần chạy multi-agent | lab13 | 33, 34 |
| 3.6 | `ai-agent-security` | Bảo mật agent: prompt injection trực tiếp và gián tiếp, "bộ ba chết người" (dữ liệu riêng + nội dung không tin cậy + kênh gửi ra ngoài), OWASP Top 10 cho LLM (2025) và cho Agentic Applications, quyền tối thiểu cho tool, sandbox, duyệt hành động không đảo ngược được, kiểm tra output, bí mật và dữ liệu cá nhân | advanced | 2.4, Security | (1) Email khách chứa lệnh ẩn khiến agent gửi dữ liệu ra ngoài; (2) Cùng tấn công bị chặn bởi các lớp phòng thủ | lab14 | 35, 36 |

**Nấc 4 – Chuyên gia** (Senior+)

| # | slug | Nội dung | level | Nên đọc trước | Sơ đồ động dự kiến | Lab | Câu hỏi |
|---|---|---|---|---|---|---|---|
| 4.1 | `ai-agent-production-incidents` | Sự cố agent dạng post-mortem: vòng lặp vô hạn đốt tiền, agent tự tuyên bố xong khi chưa xong, gọi sai tool với tham số bịa, prompt injection qua ticket, tràn context, lỗi dây chuyền giữa agent, chất lượng tụt sau khi nâng cấp model, rate limit toàn hệ thống; bộ công cụ điều tra | expert | 3.4, 3.5, 3.6 | (1) Vòng lặp vô hạn và cầu dao ngân sách; (2) Lỗi dây chuyền giữa agent | — | 37, 38 |
| 4.2 | `ai-agent-platform` | Nền tảng agent cho nhiều đội: model gateway (định tuyến model, hạn mức, fallback, cache), MCP gateway và registry tool, quản lý prompt và phiên bản, eval làm cổng phát hành, governance và audit, chi phí theo đội; tự xây hay dùng dịch vụ quản lý (Managed Agents, Bedrock AgentCore...) | expert | 4.1 | (1) Request đi qua gateway: hạn mức, định tuyến, fallback; (2) Phát hành prompt mới qua cổng eval | — | 39, 40 |
| 4.3 | `ai-capstone-work-orchestrator` | Capstone: **ShopNow AI Work Orchestrator** – nhận mục tiêu, planner lập DAG, người duyệt, dispatcher giao cho agent chuyên trách (CSKH, đơn hàng, hoàn tiền, phân tích, soạn thảo), reviewer kiểm chứng, lưu trạng thái PostgreSQL, chạy theo lịch, báo cáo; kiến trúc, mã nguồn, eval, vận hành; tiêu chí go-live | expert | toàn bộ | (1) Một lần chạy từ mục tiêu tới báo cáo; (2) Lịch chạy định kỳ hằng tuần | capstone | 41, 42 |

### 28.2 Danh sách 42 câu hỏi

**Hạn mức:** 42 câu = 9 Junior + 14 Middle + 13 Senior + 6 Senior+. ⭐ = `frequent: true`.

| id | Câu hỏi | level | Bài |
|---|---|---|---|
| q-ai-01 | LLM là gì và sinh văn bản thế nào? ⭐ | basic | 1.1 |
| q-ai-02 | Token và context window là gì? Ảnh hưởng tới chi phí và giới hạn ra sao? ⭐ | basic | 1.1 |
| q-ai-03 | Hallucination là gì, vì sao xảy ra, giảm thế nào? | basic | 1.1 |
| q-ai-04 | Gọi LLM API từ Java: request gồm những gì? Vì sao API không giữ trạng thái? ⭐ | basic | 1.2 |
| q-ai-05 | Streaming dùng khi nào? Xử lý lỗi 429, 5xx và timeout thế nào? | basic | 1.2 |
| q-ai-06 | Ước tính và kiểm soát chi phí gọi LLM thế nào? | basic | 1.2 |
| q-ai-07 | Một prompt production tốt gồm những phần nào? ⭐ | basic | 1.3 |
| q-ai-08 | Few-shot và thinking (suy luận trước khi trả lời) dùng khi nào? | basic | 1.3 |
| q-ai-09 | Làm sao để LLM trả kết quả ổn định cho code xử lý (structured output)? | basic | 1.3 |
| q-ai-10 | Tool use hoạt động thế nào? Ai thực thi tool? ⭐ | intermediate | 2.1 |
| q-ai-11 | Thiết kế tool tốt cho agent thế nào? | intermediate | 2.1 |
| q-ai-12 | Embedding là gì? Đo độ giống nhau giữa hai văn bản thế nào? ⭐ | intermediate | 2.2 |
| q-ai-13 | Lưu và tìm vector thế nào (pgvector, HNSW, IVFFlat)? Chia chunk ra sao? | intermediate | 2.2 |
| q-ai-14 | RAG là gì? Pipeline gồm những bước nào? ⭐ | intermediate | 2.3 |
| q-ai-15 | Vì sao RAG trả lời sai và cải thiện retrieval thế nào? | intermediate | 2.3 |
| q-ai-16 | Đánh giá chất lượng hệ thống RAG thế nào? | intermediate | 2.3 |
| q-ai-17 | AI agent là gì? Khác chatbot và workflow thế nào? ⭐ | intermediate | 2.4 |
| q-ai-18 | Agent loop hoạt động thế nào? Điều kiện dừng là gì? | intermediate | 2.4 |
| q-ai-19 | Kể và so sánh các mẫu workflow với LLM. ⭐ | intermediate | 2.5 |
| q-ai-20 | Khi nào dùng workflow cố định thay vì agent tự chủ? | intermediate | 2.5 |
| q-ai-21 | MCP là gì, giải quyết vấn đề gì? ⭐ | intermediate | 2.6 |
| q-ai-22 | Xây MCP server cho hệ thống nội bộ cần lưu ý gì? | intermediate | 2.6 |
| q-ai-23 | Function calling, MCP và A2A khác nhau thế nào? | intermediate | 2.6 |
| q-ai-24 | Context engineering là gì? Quản lý context cho agent chạy dài thế nào? ⭐ | advanced | 3.1 |
| q-ai-25 | Memory cho agent thiết kế thế nào? Prompt caching giúp gì? | advanced | 3.1 |
| q-ai-26 | Khi nào nên dùng multi-agent, khi nào không? ⭐ | advanced | 3.2 |
| q-ai-27 | So sánh các kiến trúc multi-agent. | advanced | 3.2 |
| q-ai-28 | Agent giao việc cho agent khác thế nào để không trùng việc, không mất ngữ cảnh? | advanced | 3.2 |
| q-ai-29 | Agent lập kế hoạch và phân rã công việc thế nào? ⭐ | advanced | 3.3 |
| q-ai-30 | Tự động hoá công việc đã lên kế hoạch bằng agent: duyệt, thực thi, kiểm chứng ra sao? | advanced | 3.3 |
| q-ai-31 | Làm agent chạy tin cậy trên production thế nào? ⭐ | advanced | 3.4 |
| q-ai-32 | Thiết kế human-in-the-loop cho agent thế nào? | advanced | 3.4 |
| q-ai-33 | Đánh giá (eval) agent thế nào? pass@k và pass^k khác gì? ⭐ | advanced | 3.5 |
| q-ai-34 | Quan sát agent trên production cần trace và metric gì? | advanced | 3.5 |
| q-ai-35 | Prompt injection là gì? Phòng chống cho agent có tool thế nào? ⭐ | advanced | 3.6 |
| q-ai-36 | Giới hạn quyền và cô lập agent thế nào (least privilege, sandbox, duyệt hành động)? | advanced | 3.6 |
| q-ai-37 | Kể một sự cố agent trên production và cách phòng tránh. ⭐ | expert | 4.1 |
| q-ai-38 | Agent chậm và tốn tiền: điều tra và tối ưu thế nào? | expert | 4.1 |
| q-ai-39 | Thiết kế nền tảng agent cho nhiều đội thế nào? | expert | 4.2 |
| q-ai-40 | Nâng cấp model hoặc prompt mà không làm hỏng hệ thống agent đang chạy thế nào? | expert | 4.2 |
| q-ai-41 | Thiết kế hệ thống multi-agent tự động xử lý công việc vận hành đã lên kế hoạch. ⭐ | expert | 4.3 |
| q-ai-42 | Đưa một agent từ prototype lên production: các bước và tiêu chí go-live? | expert | 4.3 |

### 28.3 Việc kỹ thuật kèm theo

| Nơi | Thay đổi |
|---|---|
| `backend/.../domain/Topic.java` | Thêm `AI("ai", "AI & Agents")` |
| `web/src/api/types.ts`, `web/src/lib/labels.ts` | Thêm slug `ai`, tên "AI & Agents", mô tả "LLM, RAG, tool use, MCP, multi-agent" |
| `content/tools/validate_content.py`, `content/SPEC.md` | Thêm `ai` vào `TOPICS`, bảng chủ đề, hạn mức `"ai": {"basic": 9, "intermediate": 14, "advanced": 13, "expert": 6}` |
| `labs/ai-agents/` | Dự án Maven thực hành (Java 21, `anthropic-java` 3.9.0); README hướng dẫn chạy từng lab |
| `content/quizzes/ai.yml` | 50 câu trắc nghiệm (14 / 16 / 12 / 8) sau khi xong bài |
| Docker | Build lại image `backend` và `web` sau khi xong nội dung |

### 28.4 Thứ tự thực hiện

1. Duyệt lộ trình này (đã làm trước: taxonomy, lab 01–03, ba bài Nấc 1 và 9 câu hỏi Junior làm mẫu chất lượng).
2. Nấc 2 (6 bài, lab 04–08) → Nấc 3 (6 bài, lab 09–14) → Nấc 4 (3 bài, capstone).
3. Câu hỏi viết cùng bài; trắc nghiệm 50 câu sau cùng; validator; build và kiểm tra web.

## 29. Đợt bổ sung bài nền: mỗi chủ đề 12 bài `basic` (bắt đầu 2026-11-28)

**Yêu cầu:** mỗi chủ đề có 12 bài `basic`, theo `docs/ARTICLE_WRITING_RULES.md` và các quy ước ở mục 0 (sơ đồ động, mục 3 và 4 ≥ 1.000 từ với `basic`); không trùng bài trong cùng chủ đề. Làm **từng chủ đề một**, xong chủ đề nào thì gửi duyệt rồi mới sang chủ đề sau. Ưu tiên viết kỹ: Java Core, Spring, System Design, Kafka, Redis, Database, AI & Agents. Kèm theo là danh sách bài bổ sung do bạn đề xuất cho Java, Spring, System Design, Security; bài nào trùng bài có sẵn thì bỏ qua, bài mới tự xếp level theo độ phức tạp.

**Hiện trạng số bài `basic` trước đợt này:** java 6, spring 6, system-design 6, kafka 3, redis 3, database 4, ai 3, design-pattern 9, security 4, solid-clean 3, elasticsearch 3, aws 3, devops 3.

### 29.1 Java (viết xong 2026-11-28, chờ duyệt)

Sáu bài `basic` mới thuộc Nấc 1–2 (mục 15.0), đưa Java lên 12 bài `basic`, cộng một bài `advanced` từ danh sách đề xuất. Mỗi bài có 2 câu hỏi; hạn mức câu hỏi Java tăng từ 33 lên **47 = 17 / 17 / 9 / 4**.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `java-enums` | Enum là class có tập object cố định, `values`/`valueOf`/`ordinal`, enum có hành vi, `EnumSet`/`EnumMap`, singleton, lưu DB/JSON | basic | 1.3 | Enum đi từ JSON tới database (có nhánh lỗi) | 34, 35 |
| `java-comparable-comparator` | Comparable/Comparator, hợp đồng, TimSort, `TreeSet` mất phần tử, factory method, `Collator` tiếng Việt, phân trang có tie-breaker | basic | 1.4 | `TreeSet` nuốt sản phẩm cùng giá | 36, 37 |
| `java-date-time` | `Instant`/`Local*`/`ZonedDateTime`, múi giờ mặc định, giờ mùa hè, `Duration`/`Period`, format/parse, `timestamptz`, `Clock` để test | basic | 1.2 | Giờ flash sale đi qua hai chiều đổi | 38, 39 |
| `java-io-files` | Byte/char stream, charset và BOM, buffer, file descriptor, `Path`/`Files`, đọc file lớn, ghi file tạm + `ATOMIC_MOVE` | basic | 1.5 | `readLine()` khi buffer rỗng | 40, 41 |
| `java-annotations-reflection` | Retention/target, annotation lưu và đọc thế nào, reflection, Spring dùng ra sao, meta-annotation, annotation processor, giới hạn module, `-parameters` | basic | 1.3, 1.1 | Spring dùng annotation và reflection với controller | 42, 43 |
| `java-nested-classes` | Static nested, inner, local, anonymous, lambda; `this$0` và rò bộ nhớ; effectively final; `this` trong lambda; nestmates | basic | 1.3 | Anonymous listener giữ job trong bộ nhớ | 44, 45 |
| `java-lmax-disruptor` | Ring buffer, sequence, producer SINGLE/MULTI, consumer theo lô và đồ thị phụ thuộc, wait strategy, false sharing, backpressure, engine giữ hàng single writer, vận hành | advanced | 3.1, 4.1 | Hai producer giành và publish ô (MULTI); một yêu cầu giữ hàng đi qua engine | 46, 47 |

Code mẫu của cả 7 bài đã biên dịch và chạy thử trên JDK 21 (Disruptor 4.0.0 cho bài cuối).

**Bài đề xuất bị bỏ qua vì trùng:**

| Đề xuất | Trùng với | Lý do |
|---|---|---|
| Garbage Collection: Lifecycle, Algorithms & STW | `jvm-gc-fundamentals` | Đã có GC root, ba thuật toán, thế hệ, vòng đời object, safepoint/STW |
| G1 GC Deep Dive | `jvm-gc-g1-vs-zgc` | Đã có region, chu kỳ G1, remembered set, humongous, evacuation failure, tuning, GC log |

### 29.2 Spring (viết xong 2026-11-28, chờ duyệt)

Sáu bài `basic` mới, đưa Spring lên 12 bài `basic`. Mỗi bài có 2 câu hỏi; hạn mức câu hỏi Spring tăng từ 50 lên **62 = 18 / 22 / 14 / 8**. Hành vi trong bài đã chạy thử trên Spring Boot 3.4.9 (Spring Framework 6.2) bằng project nháp dùng thư viện có sẵn trong `~/.m2`.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `spring-validation` | `@Valid`/`@Validated`, bốn điểm gọi validation và exception tương ứng, group bỏ qua `Default`, method validation qua proxy, ràng buộc nhiều trường, trả lỗi 400 theo trường | basic | `spring-mvc-rest-basics` | Validation request body trong Spring MVC | 51, 52 |
| `spring-jdbc-client` | `JdbcTemplate`/`JdbcClient`, mượn connection trong và ngoài transaction, ánh xạ record, dịch `SQLException`, trừ tồn kho bằng `UPDATE` có điều kiện, batch, stream | basic | `spring-ioc-di` | Một lời gọi JdbcClient và việc Spring làm hộ | 53, 54 |
| `spring-cache-abstraction` | `@Cacheable`/`@CacheEvict` qua proxy, key mặc định, `CacheManager` Spring Boot chọn, tham chiếu và bản sao, `sync`, Caffeine/Redis, nhiều instance | basic | `spring-ioc-di` | @Cacheable và @CacheEvict qua proxy | 55, 56 |
| `spring-application-events` | `@EventListener` đồng bộ, `@TransactionalEventListener` và các pha, `@Async`, `REQUIRES_NEW` (Spring 6.1), giới hạn độ bền và outbox | basic | `spring-ioc-di` | @TransactionalEventListener chờ commit rồi mới chạy | 57, 58 |
| `spring-flyway-migrations` | Versioned/repeatable migration, lịch sử và checksum, lỗi giữa chừng (PostgreSQL và MySQL), khoá khi nhiều pod, `ddl-auto=validate`, expand/contract, `CONCURRENTLY`, baseline | basic | `spring-boot-basics` | Hai pod cùng khởi động với migration mới | 59, 60 |
| `spring-file-upload-download` | Multipart qua Tomcat và `MultipartFile`, giới hạn và 413, magic bytes, `ContentDisposition` tên tiếng Việt, Range 206, `StreamingResponseBody`, presigned URL | basic | `spring-mvc-rest-basics` | Upload ảnh qua Spring MVC; upload trực tiếp lên object storage | 61, 62 |

**Đề xuất bị bỏ qua vì trùng:**

| Đề xuất | Trùng với | Lý do |
|---|---|---|
| @Transactional Deep Dive: Proxy, ThreadLocal & Production Traps | `spring-transactional` (advanced), `spring-aop-proxy` | Đã có proxy xử lý lời gọi, transaction lưu trong `ThreadLocal` qua `TransactionSynchronizationManager` và mất khi sang thread khác, propagation, rollback rule, `UnexpectedRollbackException`, self-invocation, transaction dài giữ connection, mục vận hành production |

### 29.3 System Design (viết xong 2026-11-28, chờ duyệt)

Sáu bài `basic` mới đưa System Design lên 12 bài `basic`, cộng 12 bài từ danh sách đề xuất. Mọi đề xuất trùng một phần với bài có sẵn (`system-design-resilience`, `system-design-caching`, `system-design-probabilistic-structures`, `system-design-saga-outbox`, `system-design-message-queues`) đều được viết thành **bài chuyên sâu riêng** theo yêu cầu của bạn; bài chuyên sâu đi vào phần bài tổng quan chỉ nhắc qua và trỏ ngược về bài tổng quan cho phần cơ bản. Mỗi bài có 2 câu hỏi; hạn mức câu hỏi tăng từ 44 lên **80 = 23 / 26 / 20 / 11**.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `system-design-monolith-microservices` | Monolith, modular monolith, microservices; lời gọi trong tiến trình và qua mạng, chi phí thật, tìm ranh giới, dữ liệu theo chủ sở hữu, ArchUnit, strangler fig | basic | `system-design-fundamentals` | Tính giá giỏ hàng khi khuyến mãi đã là service riêng | 45, 46 |
| `system-design-api-gateway` | Reverse proxy, API gateway, BFF; header danh tính tin được, timeout và retry ở gateway, BFF gộp lời gọi, gateway và service mesh, chuyển lưu lượng dần | basic | `system-design-scaling-basics` | Request đi qua API gateway | 47, 48 |
| `system-design-data-storage` | Chọn SQL, NoSQL, cache, search, object storage theo truy vấn; read replica và độ trễ sao chép, sharding ở mức khái niệm, đồng bộ dữ liệu dẫn xuất, `jsonb` | basic | `system-design-fundamentals` | Đọc từ replica ngay sau khi ghi | 49, 50 |
| `system-design-background-jobs` | Job nền và lập lịch: 202 kèm trạng thái, bảng job với `SKIP LOCKED`, lease, thử lại có backoff, job trì hoãn, cron không trùng trên nhiều pod, chia lô và checkpoint | basic | `system-design-message-queues` | Xuất báo cáo bằng job nền | 51, 52 |
| `system-design-realtime` | Polling, long polling, SSE, WebSocket; chi phí kết nối sống lâu, fan-out qua Redis pub/sub, heartbeat và idle timeout, kết nối lại với `Last-Event-ID`, presence | basic | `system-design-scaling-basics` | Fan-out sự kiện qua Redis pub/sub tới đúng gateway | 53, 54 |
| `system-design-media-storage` | Upload bằng presigned URL, pipeline xử lý ảnh bất đồng bộ, CDN, URL bất biến và `Cache-Control`, file riêng tư, video HLS, dọn file mồ côi | basic | `system-design-caching` | Pipeline xử lý ảnh sản phẩm | 55, 56 |
| `system-design-retry-pattern` | Phân loại lỗi, kết quả không rõ, các công thức backoff và jitter, khuếch đại qua nhiều tầng, retry budget, deadline, `Retry-After`, hedging, Resilience4j | intermediate | `system-design-resilience` | Timeout tạo đơn sinh đơn thứ hai; ba tầng thử lại thành 27 lời gọi | 57, 58 |
| `system-design-circuit-breaker` | Máy trạng thái chi tiết, cửa sổ đếm và theo thời gian, lời gọi chậm, đếm gì là lỗi, half-open, phạm vi breaker, thứ tự với retry/timeout/bulkhead, vận hành | advanced | `system-design-resilience`, `system-design-retry-pattern` | Breaker qua ba trạng thái; retry bọc ngoài breaker | 59, 60 |
| `system-design-bulkhead` | Semaphore và thread pool bulkhead, định luật Little, tách connection pool, SDK không tin được, hạn mức theo tenant, giới hạn tự thích ứng, cell, virtual thread | intermediate | `system-design-resilience` | Gợi ý chậm 3 giây có và không có bulkhead; SDK đối tác treo | 61, 62 |
| `system-design-caching-strategies` | Write-through, write-behind, refresh-ahead; race giữ dữ liệu cũ, xoá sau commit, ghi có phiên bản (Lua), CDC invalidation, cache âm, cache nhiều tầng | intermediate | `system-design-caching` | Race đọc cũ ghi đè cache; ghi có phiên bản từ chối giá cũ | 63, 64 |
| `system-design-bloom-filter` | Thêm và kiểm tra, công thức kích thước (1 triệu phần tử 1% = 1,14 MB, k = 7, đo được 1,005%), băm kép, khi đầy, không xoá được, Redis bitmap, dựng lại | intermediate | `system-design-probabilistic-structures` | Thêm và kiểm tra mã giảm giá; dựng lại filter khi có phần tử mới | 65, 66 |
| `system-design-distributed-transactions` | 2PC vs saga vs TCC vs outbox theo atomicity, isolation, availability; giữ chỗ có hạn, trạng thái không rõ, bảng quyết định cho các luồng ShopNow | intermediate | `system-design-saga-outbox` | 2PC qua ba database; giữ tồn kho có hạn | 67, 68 |
| `system-design-two-phase-commit` | Giao thức và log, sự cố ở từng thời điểm, vì sao chặn, tối ưu, 3PC và mạng chia cắt, coordinator nhân bản, prepared transaction PostgreSQL, XA/JTA | advanced | `system-design-distributed-transactions` | 2PC quyết toán kèm log bền; prepared transaction sống qua khởi động lại | 69, 70 |
| `system-design-saga-deep-dive` | Saga như máy trạng thái có nhật ký, deadline và trạng thái không rõ, hợp đồng participant, bù trừ không được thất bại, saga đồng thời, đổi phiên bản, Temporal, case study | expert | `system-design-saga-outbox`, `system-design-distributed-transactions` | Bước thu tiền hết hạn; lệnh trả hàng tới trước lệnh giữ hàng | 71, 72 |
| `system-design-transactional-outbox` | Đường đi sự kiện, lỗi con trỏ id (đã tái hiện), chọn theo trạng thái với `SKIP LOCKED`, thứ tự theo aggregate, producer Kafka, Debezium Outbox Event Router, inbox, partition bảng | advanced | `system-design-saga-outbox` | Đường đi qua outbox, relay, inbox; con trỏ id bỏ sót sự kiện | 73, 74 |
| `system-design-event-driven-microservices` | Notification vs event-carried state, schema registry và chế độ tương thích, topic và khoá, topic compacted, read model có phiên bản, phát lại, giới hạn choreography, tracing | advanced | `system-design-message-queues`, `system-design-transactional-outbox` | Read model chịu trùng và đảo thứ tự; thay đổi schema bị chặn và thay đổi mở rộng | 75, 76 |
| `system-design-dead-letter-queue` | Phân loại lỗi, DLQ trên Kafka/RabbitMQ/SQS, nội dung dead letter và fingerprint, đỗ theo khoá giữ thứ tự, redrive an toàn, vòng đời và cảnh báo | intermediate | `system-design-message-queues`, `system-design-retry-pattern` | Đỗ theo khoá; redrive ồ ạt và redrive có kiểm soát | 77, 78 |
| `system-design-resilience-payments-booking` | Bất biến nghiệp vụ, ngân sách thời gian và deadline, kết quả không rõ, giữ ghế `PAYMENT_PENDING` với fencing token, chuyển PSP theo bằng chứng, giảm tải theo ưu tiên, bộ kiểm tra bất biến, case study đêm mở bán | expert | `system-design-payment-ledger`, `system-design-flash-sale` | Giữ ghế khi thanh toán tới muộn; PSP-A suy giảm, payment mới sang PSP-B | 79, 80 |

**Kiểm chứng:** cấu hình mặc định Resilience4j 2.2.0 (circuit breaker, bulkhead, thread pool bulkhead, retry) đọc từ thư viện thật; số liệu Bloom filter chạy bằng Guava; các câu SQL (con trỏ id bỏ sót sự kiện, `SKIP LOCKED`, upsert theo phiên bản, prepared transaction, bảng dead letter và đỗ theo khoá, máy trạng thái giữ ghế, unique index một phần cho lần thử thanh toán) chạy trên PostgreSQL 16; script Lua ghi có phiên bản chạy trên Redis 7.4. Hành vi DLX của RabbitMQ chỉ dựa trên tài liệu chính thức vì container RabbitMQ không khởi động được trên máy này.

**Đề xuất "Distributed Transactions: 2PC vs Saga" và "2PC & 3PC"** được tách thành hai bài: bài so sánh (intermediate) và bài 2PC/3PC chuyên sâu (advanced).

### 29.4 Kafka (viết xong 2026-11-29, chờ duyệt)

Chín bài `basic` mới đưa Kafka từ 3 lên 12 bài `basic` (không có bài đề xuất riêng cho chủ đề này). Các bài nằm ở Nấc 1 (mục 22.1), chọn sao cho không trùng 15 bài có sẵn: mỗi bài đi vào một thành phần mà các bài cũ chỉ nhắc qua. Mỗi bài có 2 câu hỏi; hạn mức câu hỏi Kafka tăng từ 36 lên **54 = 27 / 11 / 11 / 5**.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `kafka-record-anatomy` | Key, value, header, timestamp CreateTime/LogAppendTime, tombstone, record batch và nén (đo lz4/zstd), giới hạn kích thước, `kafka-dump-log`, console với header | basic | `kafka-fundamentals` | Một record OrderPaid đi từ producer tới consumer | 37, 38 |
| `kafka-producer-client` | Bên trong `send()`: metadata, serialize, partition, bộ đệm, sender thread, callback, khi nào chặn (`max.block.ms`), các mốc thời gian, flush/close, metric | basic | `kafka-fundamentals`, `kafka-record-anatomy` | Một lần send() qua bộ đệm và sender thread | 39, 40 |
| `kafka-consumer-poll-loop` | Bên trong `poll()`, fetch và độ trễ (đo `fetch.min.bytes`), `max.poll.records`, không thread-safe, subscribe/assign, pause/resume, wakeup/close | basic | `kafka-offset-commit` | Vòng đời consumer: gia nhập, poll, áp lực ngược, dừng sạch | 41, 42 |
| `kafka-topic-management` | Quy ước tên và giới hạn ký tự, tắt tự tạo, cấu hình theo topic và nguồn, AdminClient, incremental alter, tăng partition, xoá topic, Spring `KafkaAdmin`, GitOps | basic | `kafka-fundamentals` | Xoá topic có kiểm tra thay vì xoá theo tiền tố | 43, 44 |
| `kafka-testing` | MockProducer/MockConsumer, `@EmbeddedKafka` và Testcontainers (đo thời gian), Awaitility, cô lập, test DLT và header, idempotency, giữ bộ test nhanh | basic | `spring-kafka-basics`, `kafka-producer-client` | Test luồng lỗi: record hỏng tới DLT | 45, 46 |
| `kafka-connect-basics` | Worker standalone/distributed, connector và task, converter, SMT, topic nội bộ và offset, tạo topic, `errors.tolerance` và DLQ, API offset, giám sát | basic | `kafka-fundamentals`, `kafka-offset-commit` | Một record không phải JSON với `none` và `all` + DLQ | 47, 48 |
| `kafka-streams-basics` | Topology, KStream/KTable, thao tác có/không trạng thái, repartition, state store và changelog, task, cache, at-least-once và exactly-once, `TopologyTestDriver` | basic | `kafka-fundamentals`, `kafka-storage-retention` | OrderPaid qua hai sub-topology, store và changelog | 49, 50 |
| `kafka-security-basics` | Listener và giao thức, TLS, SASL/SCRAM, `StandardAuthorizer` và ACL, quyền tối thiểu producer/consumer, quản lý user, lỗi phía client | basic | `kafka-fundamentals`, `https-tls-basics` | notification-service kết nối cluster có SCRAM và ACL | 51, 52 |
| `spring-cloud-stream-kafka` | Mô hình hàm và tên binding, destination/group và group ẩn danh, chuyển đổi, key và serializer của binder, StreamBridge, retry và DLQ, hai tầng cấu hình | basic | `spring-kafka-basics`, `kafka-record-anatomy` | Hai OrderPlaced qua requestPayment: không key và DLQ | 53, 54 |

**Kiểm chứng:** mọi hành vi trong bài đã chạy thật: broker `apache/kafka:4.1.1` (KRaft một node) với `kafka-clients` 4.1.1; worker Kafka Connect 4.1.1; Kafka Streams 4.1.1; một broker riêng bật SASL/SCRAM-SHA-512 và `StandardAuthorizer`; hai project Maven nháp (Spring Boot 3.5.7, Spring Kafka 3.3.10, Spring Cloud Stream 4.3.0, Testcontainers 1.21.3). Riêng phần cấu hình TLS ở bài bảo mật dựa trên tài liệu chính thức, chưa chạy thử.

**Phát hiện ảnh hưởng tới bài cũ:** từ Spring Kafka 3.3 (Spring Boot 3.4 trở lên), `DeadLetterPublishingRecoverer` mặc định gửi vào `<topic>-dlt` thay vì `<topic>.DLT` (đã kiểm tra trong file class các bản 2.8.11, 3.1.10, 3.2.9 dùng `.DLT`; 3.3.3, 3.3.16 dùng `-dlt`). Đã sửa ngày 2026-12-05: bài `kafka-error-handling` (mục 2, 3.4, 4.1, 4.4, 4.7, 5.6, 7) và `system-design-message-queues` (mục 2, 3.5, 4.2, 4.3) dùng `-dlt` và ghi rõ mặc định theo phiên bản. Cùng lúc, `kafka-error-handling` mục 3.4 và 4.4 được sửa để lấy lớp ngoại lệ thật từ header `kafka_dlt-exception-cause-fqcn`, vì `kafka_dlt-exception-fqcn` chứa lớp bọc `ListenerExecutionFailedException` khi lỗi do listener ném ra (đã thấy trong test của bài `kafka-testing`).

### 29.5 Redis (viết xong 2026-12-05, chờ duyệt)

Chín bài `basic` mới đưa Redis từ 3 lên 12 bài `basic`. Bài `redis-data-structures` có sẵn đi lướt mọi kiểu dữ liệu; các bài mới đi sâu từng kiểu hoặc từng chủ đề mà bài cũ chỉ nhắc qua, cộng ba tính năng của Redis 7.4/8 chưa có bài nào (TTL theo trường của Hash, JSON và Query Engine, Bloom/Cuckoo có sẵn). Mỗi bài có 2 câu hỏi; hạn mức câu hỏi Redis tăng từ 38 lên **56 = 26 / 12 / 10 / 8**.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `redis-strings-counters` | Tuỳ chọn của `SET` (NX, XX, GET, KEEPTTL), `SET` xoá TTL, `INCR` và giới hạn, `GETDEL`/`GETEX`, `MSET`/`MGET`, encoding và bộ nhớ mỗi key | basic | `redis-fundamentals`, `redis-data-structures` | Hai request dùng cùng OTP: GET rồi DEL so với GETDEL | 39, 40 |
| `redis-hashes` | Ghi đọc theo trường, `HINCRBY` không xoá trường về 0, TTL theo trường (7.4), `HSETEX`/`HGETDEL`/`HGETEX` (8.0), listpack và hashtable, so sánh bộ nhớ với JSON | basic | `redis-data-structures`, `redis-strings-counters` | Hai tab thêm sản phẩm: JSON so với Hash | 41, 42 |
| `redis-lists-sets` | Danh sách giới hạn, lệnh chặn, hàng đợi tin cậy với `BLMOVE`, phép toán tập hợp, `SPOP` và `SRANDMEMBER`, encoding | basic | `redis-data-structures` | Worker chết giữa chừng: việc không mất nhờ danh sách đang xử lý | 43, 44 |
| `redis-sorted-sets` | Thứ tự khi bằng điểm, tuỳ chọn `ZADD` (GT, LT, NX, XX, CH), truy vấn theo hạng và điểm, `ZUNIONSTORE`, độ chính xác 2⁵³, cửa sổ trượt, hàng đợi hẹn giờ | basic | `redis-data-structures` | Giới hạn tần suất cửa sổ trượt | 45, 46 |
| `redis-bitmaps-hyperloglog` | Bitmap và bộ nhớ theo id lớn nhất, `BITOP`, `BITFIELD` tràn số, HyperLogLog và sai số, Bloom và Cuckoo filter của Redis 8 | basic | `redis-data-structures`, `system-design-bloom-filter` | Kiểm tra mã giảm giá qua Bloom trước database | 47, 48 |
| `redis-json-query-engine` | Kiểu JSON và JSONPath, `JSON.MERGE` với null, `FT.CREATE`, TAG/NUMERIC/TEXT, tiếng Việt không bỏ dấu, lỗi lập chỉ mục, `LIMIT` mặc định, alias | basic | `redis-hashes` | Giảm tồn kho bằng `JSON.NUMINCRBY`, bộ lọc thấy ngay | 49, 50 |
| `redis-keyspace-notifications` | Cấu hình, kênh keyspace và keyevent, `expired` tới muộn (đo được), mất message, Cluster, chi phí; thay bằng sorted set và client-side caching | basic | `redis-fundamentals`, `redis-pubsub-streams` | Giữ chỗ hết hạn khi listener đang deploy | 51, 52 |
| `redis-key-design` | Quy ước tên, chi phí mỗi key (đo được), gom vào Hash, chỉ mục phụ, xoá theo nhóm bằng phiên bản, TTL, hash tag | basic | `redis-fundamentals`, `redis-hashes` | Đăng xuất mọi thiết bị bằng chỉ mục phụ cùng slot | 53, 54 |
| `redis-java-clients` | Lettuce một kết nối chung và Jedis pool, sync/async, lệnh chặn trên kết nối chung, timeout mặc định, pool cạn, pipelining, cấu hình Spring Boot | basic | `spring-data-redis-basics` | Lệnh chặn trên kết nối Lettuce dùng chung | 55, 56 |

**Kiểm chứng:** mọi lệnh và số đo trong bài chạy trên Redis 8.2 (`redis:8.2`, có sẵn module search, JSON, bf, timeseries, vectorset); client chạy với Lettuce 6.6.0, Jedis 6.0.0 và Spring Data Redis 3.5.5 (phiên bản Spring Boot 3.5.7 quản lý). Đã đối chiếu API trong bytecode: Spring Data Redis 3.5.5 có `hExpire`/`hTtl` nhưng chưa có `HSETEX`/`HGETDEL` (bài dùng lệnh thô), và chạy lệnh chặn như `bLPop`, `bLMove` trên kết nối dedicated. Các đoạn test ở mục 4.6–4.7 của mỗi bài là mẫu minh hoạ; logic bên trong đã được chạy thử bằng lệnh tương ứng nhưng bản thân các lớp test không được chạy.

### 29.6 Database (viết xong 2026-12-06, chờ duyệt)

Tám bài `basic` mới đưa Database từ 4 lên 12 bài `basic`. Các bài có sẵn đã phủ index, thực thi truy vấn, mô hình quan hệ và ACID; các bài mới lấp những chủ đề nền mà backend dùng hằng ngày nhưng chưa có bài: kiểu dữ liệu, NULL, truy vấn báo cáo, thiết kế schema, upsert, JDBC, backup và phân quyền. Mỗi bài có 2 câu hỏi; hạn mức câu hỏi Database tăng từ 34 lên **50 = 25 / 11 / 9 / 5**.

| slug | Nội dung | level | Nên đọc trước | Sơ đồ động | Câu hỏi |
|---|---|---|---|---|---|
| `database-data-types` | Số nguyên và tràn, tiền với `numeric` so với số thực, `varchar`/`text`, `timestamp` so với `timestamptz`, MySQL `TIMESTAMP` 2038, `bigint` hay UUID, `jsonb`, enum và `CHECK` | basic | `database-relational-basics` | Cùng thời điểm đặt hàng qua hai service khác múi giờ phiên | 35, 36 |
| `database-null-semantics` | Logic ba giá trị, `WHERE <>` loại NULL, `NOT IN` gặp NULL trả rỗng, hàm tổng hợp, nối chuỗi, thứ tự NULL, `UNIQUE` và NULL, `LEFT JOIN` | basic | `database-relational-basics` | `NOT IN` so với `NOT EXISTS` khi subquery có NULL | 37, 38 |
| `database-sql-aggregation-window` | Quy tắc `GROUP BY`, `HAVING`, `FILTER`, `ROLLUP`, window function và frame, `row_number`/`rank`/`dense_rank`, top-N mỗi nhóm, `LAG`, CTE đệ quy, tổng nhân đôi sau JOIN | basic | `database-relational-basics`, `database-null-semantics` | Top-1 mỗi khách bằng `ROW_NUMBER` | 39, 40 |
| `database-schema-design` | Quan hệ 1-1, 1-n, n-n, khoá thay thế và khoá tự nhiên, khoá ngoại và index (đo được), 1NF–3NF, dữ liệu ảnh chụp, ràng buộc, xoá mềm và unique index một phần | basic | `database-relational-basics`, `database-data-types` | Xoá khách hàng và kiểm tra khoá ngoại có/không index | 41, 42 |
| `database-upsert-batch-writes` | Race kiểm tra rồi chèn, `ON CONFLICT` và hành vi đồng thời (đo được), cập nhật có điều kiện, lỗ hổng sequence, khoá trùng trong lô, `MERGE`, MySQL `ON DUPLICATE KEY`, xử lý idempotent, nạp và xoá theo lô | basic | `database-transactions-acid` | Hai phiên upsert cùng một SKU mới | 43, 44 |
| `database-jdbc-basics` | Vòng đời tài nguyên, `PreparedStatement` và SQL injection, autocommit, transaction hỏng `25P02`, batch và `COPY` (đo được), fetch size, timeout, SQLState | basic | `database-transactions-acid` | Truy vấn chậm bị `statement_timeout` huỷ | 45, 46 |
| `database-backup-restore` | WAL, `pg_dump`/`pg_restore`, WAL archive, `pg_basebackup`, PITR từng bước, lần khôi phục sai, RPO/RTO, 3-2-1, diễn tập, MySQL binlog | basic | `database-transactions-acid` | Khôi phục PITR về trước lệnh `DELETE` nhầm | 47, 48 |
| `database-users-permissions` | Role nhóm và role đăng nhập, owner, GRANT theo tầng, `ALTER DEFAULT PRIVILEGES`, schema public từ PG15, RLS cho nhiều tenant, giới hạn theo role, MySQL | basic | `database-connections-and-pooling` | Request của đối tác qua GRANT và RLS | 49, 50 |

**Kiểm chứng:** mọi lệnh và số đo chạy trên PostgreSQL 17 (`postgres:17`) và MySQL 8.4 (`mysql:8.4`) trong Docker; phần JDBC chạy với pgjdbc 42.7.8 và mysql-connector-j 9.4.0 trên laptop, database qua cổng TCP local (con số tuyệt đối phụ thuộc máy, tỉ lệ giữa các cách mới là điều cần đọc). Quy trình PITR chạy thật từ base backup và WAL archive ra một container mới. Các đoạn code Java và test ở mục 4 là mẫu minh hoạ; câu lệnh SQL bên trong đã chạy thử, nhưng bản thân các lớp Java đó không được biên dịch.

### 29.7 Thứ tự các chủ đề tiếp theo

AI & Agents → Security → các chủ đề còn lại. Danh sách bài đề xuất cho Security được đối chiếu với bài có sẵn khi tới lượt chủ đề đó.
