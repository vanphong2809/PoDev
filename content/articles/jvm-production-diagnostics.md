---
id: art-jvm-production-diagnostics
slug: jvm-production-diagnostics
title: "Chẩn đoán JVM production: CPU 100%, memory leak và p99 tăng đột biến"
summary: "Runbook và post-mortem thực chiến cho 3 sự cố JVM kinh điển (CPU 100%, memory leak, gai p99 chu kỳ 60 giây): dùng thread dump, heap dump, JFR, async-profiler, safepoint log và chuẩn bị hạ tầng trên Kubernetes."
topic: java
subtopic: "JVM & GC"
level: expert
readTimeMin: 27
tags: [jvm, troubleshooting, thread-dump, heap-dump, jfr, async-profiler, safepoint, memory-leak]
updatedAt: 2026-12-12
relatedQuestions: [q-java-20, q-java-23, q-java-24]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc]
---

Một pod Java bất ngờ chạm 100% CPU hoặc phình heap tới `OutOfMemoryError` lúc 2 giờ sáng. Phản xạ quen thuộc của nhiều đội là `kubectl delete pod` cho xanh dashboard lại — nhưng cú restart đó cũng xóa sạch bằng chứng về thread, heap và lock, để rồi hai ngày sau sự cố quay lại y nguyên. Ở mức Senior+, nguyên tắc sống còn là **cô lập để giảm tác động và thu bằng chứng trước khi restart**. Bài này đi qua 3 post-mortem thật tại ShopNow và bộ runbook cụ thể cho CPU 100%, memory leak và gai p99 theo chu kỳ.

*(Đã nắm cơ chế các công cụ JVM? Bạn có thể lướt nhanh Mục 1 và nhảy thẳng vào từng runbook ở Mục 2–4, xem 5 sai lầm khi ứng cứu ở Mục 5 hoặc cấu hình chuẩn bị sẵn trên K8s ở Mục 6.)*

## 1. Bối cảnh hệ thống và bộ công cụ chẩn đoán JVM

### 1.1 Ba sự cố trong một tháng và cái giá của thói quen "restart trước"

`order-service` của **ShopNow** chạy Spring Boot 3 trên Java 21 và Kubernetes (mỗi pod `limits.cpu: 2`, `limits.memory: 6Gi`). Chỉ trong một tháng, service dính liền 3 sự cố nghiêm trọng (số liệu minh hoạ):

| Thời điểm | Triệu chứng trên production | Xử lý sai ban đầu |
|---|---|---|
| **Tuần 1** | Một pod ăn 100% CPU, độ trễ mọi API tăng 10× | Restart pod cho hết → 2 ngày sau lặp lại ở pod khác |
| **Tuần 2** | Heap tăng dần từ 2 GB lên 5,5 GB trong 4 ngày rồi nổ `OutOfMemoryError` | Đặt cronjob restart hằng đêm để "né lỗi" |
| **Tuần 4** | p99 API đặt hàng dựng gai 600 ms đúng mỗi 60 giây, dù GC pause chỉ 10–20 ms | Đoán do GC rồi tăng heap, không có tác dụng |

Đoán mò và deploy thử từng giả thuyết khiến đội mất gần 3 tuần mới dứt điểm cả ba. Trước khi đụng vào công cụ JVM, luôn kiểm tra nhanh 3 điều kiện loại trừ để không điều tra nhầm tầng:
- **Trace phân tán (OpenTelemetry/APM)** chỉ ra độ trễ nằm ở DB hoặc HTTP downstream → điều tra phía downstream trước.
- **Sự cố nổ đồng loạt trên mọi pod ngay sau một bản deploy** → ưu tiên **rollback ngay**, điều tra sau.
- **Metric hạ tầng** báo node lỗi mạng, disk full hoặc I/O wait tăng vọt → kiểm tra tầng node/K8s trước.

```text
  Alert / Triệu chứng (APM khoanh vùng lỗi nằm BÊN TRONG JVM)
         |
         v
  Cô lập (scale thêm / gỡ label pod) -> THU BẰNG CHỨNG trước khi restart
         |
         v
  Giả thuyết -> kiểm chứng bằng nguồn dữ liệu thứ hai (cùng mốc thời gian)
         |
         v
  Khắc phục + thêm test tái hiện + cảnh báo tự động
```

### 1.2 Cơ chế các công cụ JVM: hiểu để dùng an toàn trên production

Nên đọc trước [Bộ nhớ JVM và class loading](jvm-memory-and-classloading) và [G1 vs ZGC](jvm-gc-g1-vs-zgc). Mỗi công cụ trả lời một câu hỏi riêng và có mức ảnh hưởng khác nhau:

- **Thread dump (`jcmd <pid> Thread.print` / `kill -3`):** Đưa các thread về **safepoint** trong vài ms để chụp trạng thái (`RUNNABLE`, `BLOCKED`, `WAITING`, `TIMED_WAITING`), khóa đang giữ/chờ và tự báo `Found one Java-level deadlock`. Một dump chỉ là ảnh chụp khoảnh khắc — luôn cần **2–3 dump cách nhau ~5 giây**. Với **virtual thread** (Java 21+), dùng `jcmd <pid> Thread.dump_to_file -format=json <file>`.
  - *Bẫy Attach API trong container:* `jcmd` tạo file `.attach_pid<pid>`, gửi `SIGQUIT` để JVM mở socket `/tmp/.java_pid<pid>`. Nó sẽ thất bại nếu chạy **sai user (uid)** với tiến trình Java, **khác PID/`/tmp` namespace** khi dùng sidecar, hoặc JVM bật `-XX:+DisableAttachMechanism`.
- **Heap dump (`jcmd <pid> GC.heap_dump <file>`):** Mặc định chạy một lần **Full GC** rồi **dừng toàn bộ ứng dụng** (vài giây tới vài phút) để ghi file `.hprof` to xấp xỉ lượng heap đang dùng. Mở bằng **Eclipse MAT** xem **Dominator Tree** — phân biệt **shallow size** (kích thước riêng bản thân object, ví dụ 1 `HashMap` chỉ ~48 byte) với **retained size** (tổng RAM sẽ giải phóng nếu object đó bị thu hồi, có thể tới vài GB). **Cảnh báo bảo mật:** file dump chứa toàn bộ PII, token, mật khẩu đang nằm trong RAM.
- **JFR (Java Flight Recorder) & `async-profiler`:** Ghi diễn biến *trong một khoảng thời gian*. JFR cấu hình `default` chỉ tốn ~1% CPU (ghi lock-free vào buffer từng thread rồi đẩy ra chunk đĩa) nên bật liên tục 24/7 trên production được; cấu hình `profile` (~2%+) dùng để ghi ngắn khi điều tra (từ JDK 14 có thêm **JFR Event Streaming**). Profiler cũ chỉ lấy mẫu tại safepoint nên mắc lỗi **safepoint bias** (bỏ sót vòng lặp nóng không có safepoint). Cả **JFR** lẫn **`async-profiler`** (`cpu`, `wall`, `alloc`, `lock` qua `perf_events` hoặc `itimer` trong container + `AsyncGetCallTrace`) đều tránh được safepoint bias và xuất ra **flame graph**.
- **Safepoint & Time to Safepoint (TTSP):** JVM cần mọi thread dừng tại điểm an toàn cho GC, thread dump, heap dump, JIT deoptimization. Tổng thời gian dừng = **TTSP** (đợi thread cuối cùng chạm điểm kiểm tra) + **thời gian làm việc thật**. GC log *không hiển thị* TTSP; chỉ `-Xlog:safepoint` mới tách rõ `Reaching safepoint` và `At safepoint`.
- **Container CPU Throttling (CFS quota):** Kubernetes áp `limits.cpu: 2` bằng hạn mức **200 ms CPU time trong mỗi chu kỳ 100 ms** (cộng dồn trên mọi nhân). Nếu 8 thread chạy đồng thời 25 ms (8 × 25 = 200 ms), kernel đóng băng toàn bộ tiến trình suốt 75 ms còn lại. Từ bên trong JVM hoàn toàn **không thấy dấu vết** (không phải GC, không phải safepoint); chỉ thấy qua metric container.
- **Đường đi của Dashboard Metric:** JVM xuất dữ liệu qua **MXBean** (`MemoryMXBean`, `GarbageCollectorMXBean`...) → **Micrometer** gom theo chu kỳ 15–60 giây → **Spring Boot Actuator** (`/actuator/prometheus`). Metric chỉ báo "có vấn đề lúc 10:41"; JFR, thread dump và log mới trả lời "vì sao".

## 2. Kịch bản 1: Pod ăn 100% CPU (Regex Catastrophic Backtracking)

Sơ đồ dưới đây chuẩn hóa quy trình đi từ cảnh báo CPU 100% đến đúng dòng code thủ phạm trong vòng 5 phút mà không làm mất bằng chứng:

```flow
title: Runbook chẩn đoán CPU 100% không làm mất bằng chứng
actors: On-call Engineer, K8s Pod / OS, JVM (jcmd), Profiler (asprof / JFR)
On-call Engineer -> K8s Pod / OS: scale thêm replica, gỡ pod lỗi khỏi Service | Giảm tác động, KHÔNG restart pod.
On-call Engineer -> K8s Pod / OS: top -H -b -n 1 -p <pid> | Lấy TID của các thread đang ngốn CPU nhất.
On-call Engineer -> JVM (jcmd): jcmd <pid> Thread.print (3 lần, cách nhau 5s) | Tìm theo nid (JDK 21 thập phân, JDK 17 hex).
JVM (jcmd) --> On-call Engineer: trả về stack trace thread nóng | Nếu là GC Thread -> rẽ sang Runbook Memory Leak!
On-call Engineer -> Profiler (asprof / JFR): asprof -d 30 -e cpu -f /tmp/cpu.html <pid> | Lấy flame graph không bị safepoint bias.
Profiler (asprof / JFR) --> On-call Engineer: 92% CPU ở Pattern$Loop.match <- AddressValidator.isValid
On-call Engineer -> On-call Engineer: vá regex, chặn độ dài input, thêm unit test -> deploy & xác nhận
```

### 2.1 Điều tra từng bước trên pod lỗi

**Bước 1 — Khớp thread OS với stack trace JVM:**

```bash
top -H -b -n 1 -p <pid> | head -20          # cột PID chính là thread ID của Linux
jcmd <pid> Thread.print > /tmp/dump1.txt    # chạy lặp 3 lần cách nhau 5 giây

# Chú ý khác biệt định dạng nid giữa hai bản LTS:
grep -A 30 'nid=48213 ' /tmp/dump1.txt      # JDK 21: nid in dạng thập phân (khớp thẳng top)
printf '%x\n' 48213                         # JDK 17: phải đổi sang hệ 16 -> bc55
grep -A 30 'nid=0xbc55 ' /tmp/dump1.txt     # rồi mới grep nid=0xbc55
```

Điểm rẽ nhánh bắt buộc: nếu thread ngốn CPU mang tên `GC Thread#`, `G1 Conc` hoặc `ZWorker`, vấn đề là **GC thrashing** do cạn heap → chuyển ngay sang **Mục 3 (Runbook Memory Leak)**.

**Bước 2 — Xác nhận bằng flame graph (chọn 1 trong 2):**

```bash
asprof -d 30 -e cpu -f /tmp/cpu.html <pid>
# Hoặc dùng JFR có sẵn trong JDK (không cần cài thêm công cụ):
jcmd <pid> JFR.start name=cpu settings=profile duration=60s filename=/tmp/cpu.jfr
```

Mở `cpu.html` (flame graph: chiều ngang = tỷ lệ thời gian CPU, chiều dọc = độ sâu call stack). Đỉnh rộng nhất của ShopNow chiếm tới **92% CPU** ở `java.util.regex.Pattern$Loop.match`, gọi từ `AddressValidator.isValid`.

### 2.2 Nguyên nhân gốc, bảng dấu hiệu và cách khắc phục

Biểu thức regex kiểm tra địa chỉ viết là `^(\w+\s?)*,\s*(\w+\s?)*$`. Khi khách nhập một chuỗi địa chỉ dài **không khớp** (ví dụ thiếu dấu phẩy ở cuối), các nhóm lặp lồng nhau tạo ra số nhánh thử tăng theo hàm mũ (**catastrophic backtracking**). Chỉ vài request độc hại hoặc lỗi copy-paste là ghim chết cả 2 nhân CPU của pod.

| Dấu hiệu trên flame graph / thread dump | Nguyên nhân gốc hay gặp |
|---|---|
| `Pattern$Loop`, `Pattern$Curly` | Regex catastrophic backtracking |
| `GC Thread#`, `G1 Conc`, `ZWorker` | Heap gần đầy, GC chạy liên tục (thrashing) |
| Vòng lặp tự viết / `HashMap` (Java 7 cũ) | Vòng lặp vô hạn hoặc retry không backoff |
| Jackson / bộ serialize chiếm đỉnh rộng | Serialize đồ thị object khổng lồ hoặc vòng lặp |
| `Logger`, `String.format` dày đặc | Ghi log đồng bộ quá nhiều trên hot path |
| Vòng lặp CAS (`compareAndSet`) liên tục | Tranh chấp spin-lock cao giữa nhiều thread |

**Khắc phục tức thời & triệt để:** viết lại regex không lồng nhóm lặp (hoặc dùng possessive quantifier / kiểm tra từng phần), giới hạn độ dài input trước khi match, và khóa bằng một JUnit test có timeout ngắn để không bao giờ tái diễn:

```java
@Test
@Timeout(value = 100, unit = TimeUnit.MILLISECONDS)
void rejectsLongMalformedAddressWithoutCpuSpike() {
    String pathological = "a ".repeat(40) + "!"; // regex cũ treo hàng chục giây với chuỗi này
    assertThat(AddressValidator.isValid(pathological)).isFalse();
}
```

## 3. Kịch bản 2: Memory Leak tích tụ 4 ngày tới OutOfMemoryError

Java vẫn bị memory leak bất cứ khi nào một object không còn dùng nhưng vẫn còn đường nối từ **GC root**. Sơ đồ dưới đây mô tả quy trình săn leak mà **không** đánh sập traffic của người dùng:

```flow
title: Runbook săn Memory Leak bằng Histogram và Heap Dump an toàn
actors: On-call Engineer, K8s Service / Pod, JVM (jcmd), Eclipse MAT
On-call Engineer -> K8s Service / Pod: xác nhận jvm.gc.live.data.size tăng dần nhiều ngày | Loại trừ heap răng cưa bình thường.
On-call Engineer -> JVM (jcmd): chụp 2 lần GC.class_histogram cách nhau 3 giờ | Thấy OrderDraft tăng 120k -> 410k.
On-call Engineer -> K8s Service / Pod: gỡ label Service để rút pod khỏi traffic | Kiểm tra đĩa trống >= heap + tắt/nới livenessProbe.
On-call Engineer -> JVM (jcmd): jcmd <pid> GC.heap_dump /dumps/order.hprof | Dừng JVM vài chục giây, không ảnh hưởng khách.
JVM (jcmd) --> Eclipse MAT: mở file .hprof ở máy phân tích nội bộ (dữ liệu nhạy cảm)
Eclipse MAT -> On-call Engineer: Dominator Tree (Retained Size) + Path to GC Roots | Lộ static DraftAutosaveScheduler.pending!
```

### 3.1 Quy trình điều tra và phân tích Eclipse MAT

1. **Xác nhận đúng là leak (không phải heap chật):** theo dõi đường đáy `jvm.gc.live.data.size` sau các lần dọn Old qua nhiều ngày. Heap lên 80% rồi rớt về 25% sau GC là hoàn toàn bình thường.
2. **So sánh 2 class histogram để khoanh loại object (rẻ hơn heap dump):**

```bash
jcmd <pid> GC.class_histogram > /tmp/histo-0900.txt
# 3 giờ sau trên cùng pod:
jcmd <pid> GC.class_histogram > /tmp/histo-1200.txt
```

Lưu ý `GC.class_histogram` (tương đương `jmap -histo:live`) buộc chạy **Full GC** để chỉ đếm object sống — với heap lớn trên 4 GB, chạy trên pod đã rút khỏi traffic. Ở ShopNow, riêng số instance `OrderDraft` nhảy từ **120.000 lên 410.000**.

3. **Chụp heap dump an toàn và lần ngược GC root:**

```bash
# Sau khi rút pod khỏi Service và chắc chắn ổ đĩa /dumps đủ dung lượng
jcmd <pid> GC.heap_dump /dumps/order-$(date +%s).hprof
```

Trong **Eclipse MAT**, đi đúng 3 màn hình:
- **Leak Suspects report:** chỉ điểm nhóm object chiếm tỷ trọng bất thường.
- **Dominator Tree (sắp theo Retained Size):** mở ngay object có retained size lớn nhất (không bị đánh lừa bởi shallow size nhỏ xíu của `ConcurrentHashMap`).
- **Path to GC Roots (exclude weak/soft/phantom references):** hiện rõ chuỗi giữ sống `DraftAutosaveScheduler.pending` (`static ConcurrentHashMap`) → `OrderDraft`.

### 3.2 Nguyên nhân gốc, cách sửa và 5 nguồn leak kinh điển

Code lưu bản nháp đơn hàng vào `static Map` để tự động lưu mỗi phút nhưng **chỉ xóa khi khách đặt hàng thành công** — ai bỏ giỏ hàng giữa chừng thì bản nháp nằm trong RAM cho tới khi pod nổ OOM.

```java
// TRƯỚC (LEAK): static Map chỉ xóa lúc checkout thành công -> bỏ giỏ là giữ vĩnh viễn
static final Map<String, OrderDraft> PENDING = new ConcurrentHashMap<>();

// SAU (ĐÚNG): Caffeine có trần kích thước và tự hết hạn sau 24 giờ
private final Cache<String, OrderDraft> pending = Caffeine.newBuilder()
        .maximumSize(200_000)
        .expireAfterWrite(Duration.ofHours(24))
        .build();
```

Năm nguồn leak cần rà đầu tiên trong mọi codebase Java/Spring:
- `static Map` / cache tự chế không giới hạn kích thước, không có TTL (và đừng nhầm `WeakHashMap` là thuốc tiên cho cache — key có thể biến mất ngay sau GC hoặc leak ngược nếu value trỏ lại key).
- `ThreadLocal` trên thread pool không gọi `remove()` trong `finally` (vừa leak RAM vừa lộ dữ liệu giữa các request).
- Listener / callback đăng ký vào singleton (`EventBus`) mà quên hủy đăng ký (hoặc inner class ngầm giữ `this$0`).
- Hibernate/JPA `PersistenceContext` trong batch job dài giữ toàn bộ entity đã đọc mà không gọi `entityManager.flush()` và `entityManager.clear()` theo từng lô.
- Class loader leak khi redeploy nóng (biểu hiện qua `OutOfMemoryError: Metaspace`, xem [Bộ nhớ JVM](jvm-memory-and-classloading)).

## 4. Kịch bản 3: p99 dựng gai 600 ms mỗi 60 giây dù GC pause chỉ 18 ms

Gai độ trễ lặp lại đều tăm tắp theo chu kỳ là dấu hiệu cực mạnh của một **tác vụ định kỳ**. Sơ đồ dưới đây cho thấy trình tự loại trừ từng tầng bằng cách đặt mọi nguồn log/metric lên cùng một trục thời gian:

```flow
title: Khoanh vùng gai p99 chu kỳ 60 giây: loại trừ GC, TTSP và phát hiện CFS Throttling
actors: On-call Engineer, APM & GC/Safepoint Log, Container CFS Metrics, JFR (Continuous)
On-call Engineer -> APM & GC/Safepoint Log: đối chiếu mốc gai 60s với trace & GC log | Trace nằm trong app; GC pause max 18 ms (loại GC).
On-call Engineer -> APM & GC/Safepoint Log: kiểm tra Reaching safepoint (TTSP) | TTSP < 2 ms -> loại vòng lặp chậm tới safepoint.
On-call Engineer -> Container CFS Metrics: đo tỷ lệ container_cpu_cfs_throttled_periods | Nhảy vọt 40% ĐÚNG mỗi 60 giây!
On-call Engineer -> JFR (Continuous): jcmd <pid> JFR.dump đúng khung 5 phút có gai | Không cần chờ tái hiện sự cố.
JFR (Continuous) --> On-call Engineer: 8 thread ForkJoinPool chạy RankingJob mỗi 60s | Do -XX:ActiveProcessorCount=8 trên limits.cpu=2!
On-call Engineer -> On-call Engineer: bỏ cờ sai + ép RankingJob chạy executor 1 thread -> p99 về 85 ms
```

### 4.1 Dòng thời gian post-mortem tại ShopNow (minh hoạ)

```text
  T+0    Alert: p99 POST /orders > 500 ms kéo dài 5 phút
  T+5m   Trace: thời gian chậm nằm nội bộ order-service, không ở DB
  T+10m  Dashboard: gai đều 60s; GC pause max 18 ms -> loại trừ GC
  T+15m  Safepoint log: Reaching safepoint < 2 ms -> loại trừ TTSP
  T+20m  Metric K8s: CFS throttled periods vọt 40% đúng chu kỳ 60s
  T+25m  JFR dump: cứ 60s có 8 thread ForkJoinPool chạy RankingJob
  T+30m  Soi VM.flags: thấy -XX:ActiveProcessorCount=8 trên pod 2 CPU
  T+45m  Hotfix: bỏ cờ, chạy job trên executor 1 thread -> p99 = 85 ms
  T+3d   Fix triệt để: tách RankingJob sang Deployment riêng
```

### 4.2 Đọc Safepoint Log và đo Container CPU Throttling

Nếu bước loại trừ ở trên gặp **Time to Safepoint (TTSP)** lớn, dòng `-Xlog:safepoint` sẽ lộ rõ nguyên nhân mà GC log thông thường giấu mất:

```text
[3605.112s][info][safepoint] Safepoint "G1CollectForAllocation",
  Reaching safepoint: 412345678 ns, At safepoint: 14123456 ns,
  Total: 426469134 ns
```

Trong ví dụ trên, GC thật sự chỉ làm việc **14 ms** (`At safepoint`), nhưng cả hệ thống phải dừng **426 ms** vì mất **412 ms** chờ một thread chạy đoạn code dài tới điểm safepoint (`Reaching safepoint`). Lúc đó mở JFR ghép sự kiện `jdk.SafepointBegin` với method sampling sẽ tóm đúng thread đó.

Còn ở ShopNow, TTSP dưới 2 ms nhưng công thức PromQL cho **tỷ lệ bị bóp CPU** dựng cột mỗi 60 giây:

```text
rate(container_cpu_cfs_throttled_periods_total[1m])
  / rate(container_cpu_cfs_periods_total[1m])
```

Nguyên nhân gốc: một job `@Scheduled(fixedRate = 60_000)` tính lại bảng xếp hạng sản phẩm dùng `parallelStream()`. Do có cờ `-XX:ActiveProcessorCount=8` cấu hình nhầm từ thời chạy trên VM cũ, JVM tưởng có 8 CPU nên bung 8 thread trên pod `limits.cpu: 2`. 8 thread đốt sạch 200 ms quota trong 25 ms đầu chu kỳ 100 ms → Linux đóng băng toàn bộ pod (kể cả thread Tomcat xử lý đơn hàng) suốt 75 ms còn lại.

### 4.3 Các nghi phạm định kỳ khác cần kiểm tra

| Nghi phạm định kỳ | Dấu hiệu & cách xác minh | Cách khắc phục |
|---|---|---|
| Job `@Scheduled` / cron chạy chung pod API | Trùng timestamp log job + CPU/I/O spike | Chạy executor 1 thread, về lâu dài tách sang pod/Deployment riêng |
| **Cache hết hạn đồng loạt** (cùng TTL) | Cache miss rate & DB query dựng cột cùng chu kỳ | Thêm **random jitter** (ví dụ ±10–15%) vào TTL của mỗi entry |
| HikariCP thay connection (`maxLifetime`) | Log/metric tạo kết nối mới tăng đồng loạt | Giữ mặc định phân tán của HikariCP, kiểm tra độ trễ bắt tay TLS/DB |
| Log rotation / ghi disk đồng bộ | Disk I/O wait trên node tăng theo chu kỳ | Chuyển appender sang async hoặc đẩy log ra stdout cho fluent-bit |
| Health check nặng (quét DB/downstream) | Trùng chu kỳ kubelet probe (10s/30s) | Giữ liveness nhẹ (chỉ check JVM sống), tách logic nặng khỏi probe |

## 5. Sai lầm phổ biến KHI ĐANG ĐIỀU TRA sự cố

### 5.1 Restart pod trước khi kịp thu bằng chứng

- **Triệu chứng:** Dịch vụ tạm xanh trở lại nhưng sự cố lặp lại mỗi tuần, không ai xác định được root cause.
- **Nguyên nhân:** Áp lực khôi phục nhanh nên xóa pod ngay lập tức.
- **Cách phát hiện:** Biên bản post-mortem chỉ có biểu đồ metric mà không có thread dump, JFR hay heap dump nào.
- **Cách sửa:** Ghi cứng vào runbook: scale thêm replica hoặc gỡ label Service để cô lập pod lỗi, lấy tối thiểu **3 thread dump** (tốn < 15 giây) và `JFR.dump` trước khi xóa pod.

### 5.2 Lấy Heap Dump trên pod đang phục vụ traffic thật

- **Triệu chứng:** Ngay khi chạy `GC.heap_dump`, toàn bộ request trên pod lỗi timeout, health check rớt, Kubernetes giết pod giữa chừng hoặc ổ đĩa tràn đầy.
- **Nguyên nhân:** Heap dump dừng toàn bộ JVM hàng chục giây và ghi file dung lượng xấp xỉ heap sống.
- **Cách phát hiện:** Thời điểm pod bị `Restarted` trùng khớp với lệnh lấy dump.
- **Cách sửa:** Rút pod khỏi load balancer trước, kiểm tra dung lượng đĩa trống còn đủ, và lưu ý **`livenessProbe`** vẫn có thể giết pod giữa chừng dù pod đã tách khỏi Service (cân nhắc giữ pod cô lập có volume đủ rộng hoặc cấu hình probe hợp lý).

:::pitfall Heap dump và JFR đều có thể chứa dữ liệu nhạy cảm
File `.hprof` chứa nguyên vẹn dữ liệu khách hàng, JWT token, mật khẩu đang nằm trong RAM; file `.jfr` có thể ghi biến môi trường qua sự kiện `jdk.InitialEnvironmentVariable`. Tuyệt đối không tải về máy cá nhân, không đính kèm lên Jira/Slack công khai; phân tích trên máy nhảy nội bộ có phân quyền và xóa ngay sau khi xong post-mortem.
:::

### 5.3 Kết luận vội từ một thread dump duy nhất

- **Triệu chứng:** Sửa tối ưu một hàm hoàn toàn vô tội, deploy lên CPU vẫn 100%.
- **Nguyên nhân:** Một thread dump chỉ là một khoảnh khắc; thread có thể tình cờ đi ngang qua hàm đó đúng mili-giây chụp.
- **Cách phát hiện:** Chỉ có 1 file dump trong báo cáo điều tra.
- **Cách sửa:** Luôn lấy ít nhất 3 thread dump cách nhau ~5 giây để xem thread có *kẹt lặp lại* ở cùng vùng code không, và xác nhận lại bằng flame graph của `async-profiler` hoặc JFR.

### 5.4 Đụng sự cố mới phát hiện image không có `jcmd` hoặc Attach API bị từ chối

- **Triệu chứng:** SSH/`kubectl exec` vào pod báo `jcmd: command not found`, hoặc `Unable to open socket file: target process not responding`.
- **Nguyên nhân:** Image production dùng JRE/distroless tối giản, hoặc chạy `jcmd` bằng user `root` trong khi JVM chạy bằng user non-root (khác uid), hoặc sidecar không chia sẻ PID namespace và `/tmp`.
- **Cách phát hiện:** Chỉ lộ khi sự cố thật xảy ra nếu team không diễn tập trước.
- **Cách sửa:** Chuẩn bị sẵn một trong 3 phương án và diễn tập trên staging: cài sẵn `jattach` (file binary siêu nhỏ thay `jcmd`), bật quy trình `kubectl debug --target=<app-container>` (chung PID namespace + chạy đúng uid), và luôn bật sẵn continuous JFR + GC log lúc khởi động.

### 5.5 Tin vào sampling profiler cũ bị Safepoint Bias

- **Triệu chứng:** Profiler báo hàm A tốn CPU, tối ưu xong CPU không giảm chút nào.
- **Nguyên nhân:** Profiler cũ chỉ chụp stack khi thread chạm safepoint, bỏ qua toàn bộ vòng lặp tính toán nóng nằm giữa hai safepoint.
- **Cách phát hiện:** Kết quả profiler mâu thuẫn với 3 thread dump hoặc với số liệu `top -H`.
- **Cách sửa:** Chỉ dùng `async-profiler` hoặc **JFR** (không bị safepoint bias), và luôn đối chiếu chéo với thread dump.

## 6. Trade-off công cụ và chuẩn bị hạ tầng trước sự cố

### 6.1 So sánh mức độ an toàn của các công cụ chẩn đoán

| Công cụ | Câu hỏi trả lời | Chi phí / Tác động | Dùng trên pod có traffic? |
|---|---|---|---|
| `jcmd Thread.print` | Thread đang ở đâu, deadlock | Dừng vài ms (safepoint) | **Có** |
| `jcmd GC.class_histogram` | Class nào đang tăng mạnh | Kích hoạt **Full GC** | Cẩn trọng nếu heap lớn |
| `jcmd GC.heap_dump` | Chính xác ai đang giữ bộ nhớ | STW giây–phút, file cỡ heap | **Không** (phải rút traffic) |
| **JFR `default` liên tục** | Toàn cảnh sự kiện quá khứ gần | ~1% CPU | **Có** (nên bật 24/7) |
| **JFR `profile` / `async-profiler`** | Flame graph CPU / alloc / lock | Thấp (~2% trong 30–60s) | **Có** (ngắn hạn) |
| **GC + Safepoint log** | Mốc dừng GC và TTSP | Rất thấp | **Có** (bật thường trực) |
| **NMT (`summary`)** | Rò rỉ bộ nhớ ngoài heap | ~3–5% | Bật khi khởi động lúc cần |
| **Remote Debugger (JDWP)** | Bước từng dòng code | Đóng băng thread | **Cấm tuyệt đối ở prod** |

### 6.2 Cấu hình JVM "hộp đen máy bay" bật sẵn trên Kubernetes

Để không bao giờ mất dấu vết khi sự cố xảy ra lúc 3 giờ sáng (hoặc khi pod vừa bị OOMKilled), đóng gói sẵn bộ cờ chi phí thấp này vào `JAVA_TOOL_OPTIONS` của Helm chart dùng chung và gắn `/diag` vào **persistent volume** còn tồn tại sau khi pod restart:

```yaml
env:
  - name: JAVA_TOOL_OPTIONS
    value: >-
      -Xlog:gc*,safepoint:file=/diag/gc.log:time,uptime,level,tags:filecount=5,filesize=20m
      -XX:StartFlightRecording=name=continuous,settings=default,disk=true,maxage=6h,maxsize=500m,dumponexit=true,filename=/diag/recording.jfr
      -XX:+HeapDumpOnOutOfMemoryError
      -XX:HeapDumpPath=/diag/
      -XX:+ExitOnOutOfMemoryError
volumeMounts:
  - name: diag # volume bền vững (PVC/hostPath) để không mất file khi pod chết
    mountPath: /diag
```

Khi cảnh báo p99 bắn lúc 03:12, kỹ sư chỉ cần trích đúng khung giờ sự cố từ bản ghi JFR đang chạy mà không cần tái hiện lại:

```bash
jcmd <pid> JFR.dump name=continuous begin=03:00 end=03:30 filename=/diag/inc-0312.jfr
jfr summary /diag/inc-0312.jfr
jfr print --events jdk.GarbageCollection,jdk.SafepointBegin /diag/inc-0312.jfr | head -40
```

*(Lưu ý: khi bị kernel giết đột ngột kiểu OOMKilled, `dumponexit=true` không kịp ghi file tổng, nhưng các chunk JFR đã flush xuống đĩa trên volume `/diag` vẫn có thể ghép lại phân tích được.)*

### 6.3 Khóa chặt endpoint chẩn đoán của Spring Boot Actuator

Để lộ `/actuator/heapdump` ra internet là lỗ hổng bảo mật nghiêm trọng (lộ toàn bộ secret và dữ liệu người dùng). Đưa Actuator sang cổng nội bộ riêng, chặn bằng Kubernetes `NetworkPolicy` và **không mở `heapdump` qua HTTP**:

```yaml
management:
  server:
    port: 8081 # chỉ mở trong mạng nội bộ qua NetworkPolicy, không đi qua Ingress
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,threaddump # CẤM mở heapdump hoặc "*"
  endpoint:
    health:
      probes:
        enabled: true # bật /actuator/health/liveness và /readiness chuẩn K8s
```

Thêm test tự động trong CI gọi `GET /actuator/heapdump` trên cả cổng 8080 lẫn 8081 phải trả **404** để không ai vô tình cấu hình `include: "*"`.

```text
Gặp sự cố JVM trên production -> chọn công cụ nào đầu tiên?
├─ Trace APM chỉ vào DB / HTTP downstream? -> Điều tra downstream trước
├─ Nổ ngay sau deploy mới?                 -> Rollback trước, debug sau
├─ CPU 100%                                -> top -H + 3 thread dump + asprof/JFR
├─ Heap đáy tăng dần nhiều ngày (leak)     -> 2 histogram -> rút pod -> heap dump (MAT)
└─ p99 dựng gai theo chu kỳ                -> GC log -> safepoint TTSP -> CFS throttling -> JFR
```

## 7. Checklist vận hành và diễn tập trước khi lên Production

| Metric cần cảnh báo | Ngưỡng cảnh báo gợi ý |
|---|---|
| CPU tiến trình so với `limits.cpu` | > 85% kéo dài liên tục |
| Tỷ lệ CFS CPU throttled periods | > 5–10% (đặc biệt khi p99 tăng) |
| `jvm.gc.live.data.size` | Xu hướng đáy tăng liên tục nhiều ngày |
| `jvm.gc.pause` (max) | Vượt ngân sách latency hoặc có Full GC |
| `jvm.threads.states{state=blocked}` | Tăng vọt bất thường |
| `hikaricp.connections.pending` | > 0 kéo dài |
| Pod restart count | > 0 trong 1 giờ (kiểm tra exit code 137) |

Checklist kiểm tra sẵn sàng cho mọi service Java mới:
- **Hộp đen JVM đã bật sẵn trong base image/Helm chart chưa?** Đủ GC+safepoint log xoay vòng, continuous JFR (`maxage=6h`), `HeapDumpOnOutOfMemoryError` và `ExitOnOutOfMemoryError` ghi vào volume bền vững.
- **Đội trực đã diễn tập lấy thread dump, JFR và heap dump trên staging chưa?** Xác minh rõ `jcmd` / `jattach` / `kubectl debug` hoạt động đúng uid và namespace trước khi có sự cố thật.
- **Actuator đã tách cổng quản trị riêng và khóa `/actuator/heapdump` chưa?** Có bước check tự động trên CI chống `include: "*"`.
- **Không có cờ `-XX:ActiveProcessorCount` cứng sai lệch với `limits.cpu`?** Tránh để `parallelStream()` hoặc GC bung quá số nhân gây CFS throttling.
- **Quy trình post-mortem luôn ghi lại 2 mục:** dữ liệu nào đã tìm ra nguyên nhân, và rào chắn tự động (test, alert, runbook) nào đã bổ sung.

## 8. Góc phỏng vấn

:::interview "Service Java bị CPU 100% trên production. Bạn điều tra từng bước như thế nào?"
Trả lời theo quy trình **giảm ảnh hưởng → thu bằng chứng → xác nhận → sửa tận gốc**:
1. **Khoanh vùng & giảm tác động (KHÔNG restart ngay):** kiểm tra xem lỗi 1 pod hay toàn bộ pod sau deploy (nếu ngay sau deploy thì rollback trước). Scale thêm replica và rút pod lỗi khỏi Service để giữ hiện trường.
2. **Tìm thread nóng:** chạy `top -H -b -n 1 -p <pid>` lấy thread ID ăn CPU cao nhất, lấy **2–3 thread dump** cách nhau 5 giây (`jcmd <pid> Thread.print`) rồi khớp theo `nid` — chú ý **JDK 21 in `nid` dạng thập phân**, còn **JDK 17 in dạng hex (`0x...`)** nên phải đổi qua `printf '%x'`.
3. **Rẽ nhánh sớm:** nếu thread nóng là `GC Thread#` / `G1 Conc` / `ZWorker`, chuyển sang điều tra memory leak / heap cạn.
4. **Xác nhận bằng profiler:** chạy `async-profiler` (`asprof -d 30 -e cpu`) hoặc JFR (`settings=profile`) 30–60 giây để đọc **flame graph**, tìm đỉnh rộng nhất (regex backtracking `Pattern$Loop`, vòng lặp vô hạn, serialize lớn, log dày, spin CAS).
5. **Khắc phục & khóa lỗi:** sửa nguyên nhân gốc, giới hạn input, thêm unit test tái hiện có timeout và bổ sung cảnh báo.

**Follow-up hay gặp:**
- *"Safepoint bias của profiler là gì và tránh bằng cách nào?"* → Các profiler cũ chỉ chụp được stack khi thread đi qua safepoint, nên bỏ sót các vòng lặp tính toán nóng không có safepoint. Khắc phục bằng **`async-profiler`** (dùng tín hiệu OS + `AsyncGetCallTrace`) hoặc **JFR**, cả hai đều lấy mẫu không phụ thuộc safepoint.
- *"Nếu container production dùng image JRE tối giản không có `jcmd` thì làm sao lấy thread dump/profile?"* → Dùng `kubectl debug --target=<container>` gắn ephemeral container có JDK (chung PID namespace, chạy đúng uid của app), cài sẵn binary nhẹ `jattach`, hoặc gửi `kill -3` để JVM in thread dump ra stdout; và luôn bật sẵn continuous JFR lúc khởi động.

**Bị trừ điểm:** khuyên restart pod ngay rồi mới điều tra, kết luận từ 1 thread dump duy nhất, hoặc chỉ nói "tăng CPU / scale thêm pod".
:::

:::interview "Java có memory leak không? Kể các nguồn leak phổ biến và quy trình tìm ra trên production."
**Có.** GC chỉ thu hồi object không còn đi tới được từ GC root; memory leak trong Java xảy ra khi object không còn dùng nhưng vẫn bị một GC root giữ sống.
- **Nguồn phổ biến:** `static Map`/cache không giới hạn kích thước hay TTL; `ThreadLocal` trên thread pool không gọi `remove()`; listener/callback quên hủy đăng ký (hoặc inner class giữ `this$0`); Hibernate session trong batch dài không `flush`/`clear`; class loader leak (Metaspace).
- **Quy trình tìm:**
  1. Xác nhận **live set tăng dần** (`jvm.gc.live.data.size` sau các lần dọn Old tăng liên tục nhiều ngày — phân biệt với heap răng cưa bình thường).
  2. So sánh 2 lần `jcmd <pid> GC.class_histogram` cách nhau vài giờ để thấy class nào tăng đột biến.
  3. **Rút pod khỏi traffic** (chú ý đĩa trống và `livenessProbe`), chụp `jcmd <pid> GC.heap_dump`.
  4. Mở bằng **Eclipse MAT**: xem Leak Suspects, sắp xếp **Dominator Tree theo retained size**, rồi dùng **Path to GC Roots** (bỏ qua weak/soft ref) để lần tới đúng biến/field đang giữ.

**Follow-up hay gặp:**
- *"Shallow size khác retained size thế nào? Vì sao không nên chạy `jmap -histo:live` lúc cao điểm?"* → **Shallow size** là kích thước bản thân object (ví dụ 1 `ConcurrentHashMap` chỉ vài chục byte); **retained size** là tổng bộ nhớ được giải phóng nếu object đó bị GC thu hồi (hàng GB dữ liệu nó độc quyền giữ). `jmap -histo:live` (và `GC.class_histogram`) ép chạy **Full GC** dừng toàn bộ ứng dụng, nên không được chạy trên pod heap lớn đang nhận tải đỉnh.
- *"Nếu pod đã bị OOMKilled chết mất rồi thì điều tra kiểu gì?"* → Dựa vào những gì đã chuẩn bị trước trên **persistent volume**: file heap dump sinh từ `-XX:+HeapDumpOnOutOfMemoryError`, GC log để xem live set trước lúc chết, và các chunk của continuous JFR còn trên đĩa; nếu không có `OutOfMemoryError` trong log (chết vì non-heap RSS) thì bật NMT trên pod canary để đo vùng ngoài heap.

**Bị trừ điểm:** nói Java có GC nên không thể leak, nhầm heap cao 80% là leak mà không xem xu hướng live set, hoặc chạy heap dump thẳng trên pod đang gánh traffic cao điểm.
:::

:::interview "Độ trễ p99 tăng đột biến theo chu kỳ (mỗi 60 giây) nhưng GC pause rất ngắn. Bạn khoanh vùng thế nào?"
Gai theo chu kỳ nghĩa là có một hoạt động diễn ra định kỳ. Đặt mọi nguồn dữ liệu lên **cùng một trục thời gian** để loại trừ lần lượt:
1. **GC log (`-Xlog:gc*`):** kiểm tra timestamp xem có trùng Mixed/Full GC không (nếu chỉ 10–20 ms thì loại GC).
2. **Safepoint log (`-Xlog:safepoint`):** kiểm tra `Reaching safepoint` (**Time to Safepoint — TTSP**). GC log chỉ báo `At safepoint`; nếu một thread chạy đoạn code dài không có safepoint poll, mọi thread khác phải chờ nó hàng trăm ms.
3. **Container CPU throttling:** kiểm tra tỷ lệ `container_cpu_cfs_throttled_periods_total / container_cpu_cfs_periods_total`. Trên K8s, một job bung nhiều thread (như `parallelStream` hay đặt sai `-XX:ActiveProcessorCount`) đốt sạch quota CFS 100 ms chỉ trong 25 ms, làm kernel đóng băng toàn pod 75 ms mà JVM không hề biết.
4. **Các nghi phạm định kỳ khác:** job `@Scheduled`/cron chạy chung pod API, cache hết hạn đồng loạt cùng TTL (thêm random jitter), HikariCP xoay connection (`maxLifetime`), log rotation hay health check nặng. Dùng continuous **JFR** trích đúng khung 5 phút có gai để chốt thủ phạm.

**Follow-up hay gặp:**
- *"Vì sao JVM không tự phát hiện được mình đang bị CPU throttling?"* → Vì CFS throttling diễn ra ở tầng **Linux kernel scheduler**: kernel đơn giản tạm ngừng cấp CPU cho toàn bộ tiến trình tới chu kỳ 100 ms tiếp theo; từ góc nhìn JVM, không có safepoint hay GC event nào xảy ra — chỉ thấy đồng hồ tường nhảy vọt một đoạn trống.
- *"Làm sao ngăn cache hết hạn đồng loạt gây gai p99 theo chu kỳ?"* → Cộng thêm một khoảng **jitter ngẫu nhiên** (ví dụ ±10–15% TTL) khi ghi mỗi entry cache, kết hợp refresh bất đồng bộ (`refreshAfterWrite` trong Caffeine) hoặc request coalescing/single-flight.

**Bị trừ điểm:** đổ ngay cho GC mà không đối chiếu timestamp GC log, chỉ nhìn số liệu bên trong JVM mà bỏ qua metric container CFS throttling, hoặc không biết sự khác biệt giữa `Reaching safepoint` và `At safepoint`.
:::

## Key takeaways

- Nguyên tắc số một khi xử lý sự cố JVM: cô lập pod để giảm tác động và thu bằng chứng (3 thread dump, JFR, histogram) trước khi restart.
- CPU 100%: dùng `top -H` khớp `nid` trong 3 thread dump (JDK 21 thập phân, JDK 17 hệ 16), rẽ sang hướng RAM nếu là thread GC, chốt bằng `async-profiler`/JFR.
- Memory leak là đường đáy `jvm.gc.live.data.size` tăng liên tục nhiều ngày; so 2 histogram rồi rút pod khỏi traffic mới chụp heap dump mở bằng Eclipse MAT.
- GC log không thấy Time-to-Safepoint (TTSP) và Container CPU Throttling; luôn bật `-Xlog:safepoint` và theo dõi tỷ lệ CFS throttled periods.
- Bật sẵn "hộp đen" trong `JAVA_TOOL_OPTIONS` (GC+safepoint log, continuous JFR, HeapDumpOnOOM) trỏ ra persistent volume để không mất dữ liệu khi pod chết.
- Khóa chặt `/actuator/heapdump` khỏi HTTP công khai (dùng cổng quản trị riêng + NetworkPolicy) và xử lý file dump như dữ liệu bảo mật nhạy cảm.
