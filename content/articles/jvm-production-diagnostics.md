---
id: art-jvm-production-diagnostics
slug: jvm-production-diagnostics
title: "Chẩn đoán JVM production: CPU 100%, memory leak và p99 tăng đột biến"
summary: "Quy trình và công cụ điều tra sự cố Java trên production: thread dump, heap dump, JFR, async-profiler, safepoint log; runbook cho CPU 100%, memory leak và gai latency theo chu kỳ."
topic: java
subtopic: "JVM & GC"
level: expert
readTimeMin: 31
tags: [jvm, troubleshooting, thread-dump, heap-dump, jfr, async-profiler, safepoint, memory-leak]
updatedAt: 2026-11-12
relatedQuestions: [q-java-20, q-java-23, q-java-24]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc]
---

Khi service Java gặp sự cố trên production, phản xạ đầu tiên của nhiều đội là khởi động lại. Service sống lại, nhưng mọi bằng chứng (thread đang làm gì, heap chứa gì) cũng biến mất, và sự cố quay lại tuần sau. Senior được kỳ vọng làm ngược lại: thu bằng chứng trước, dựa vào công cụ của JVM để đi từ triệu chứng tới nguyên nhân gốc, rồi mới sửa. Bài này là runbook cho ba loại sự cố hay gặp nhất: CPU 100%, memory leak và p99 tăng đột biến theo chu kỳ.

## 1. Tổng quan: chẩn đoán JVM production là gì và tại sao cần

Mục này giải thích vì sao cần một quy trình chẩn đoán có hệ thống và JVM cung cấp những công cụ gì.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** (Spring Boot, Java 21, chạy trên Kubernetes) gặp ba sự cố trong một tháng:

- **Thứ hai**: một pod dùng 100% CPU, latency mọi API tăng gấp 10 lần. Khởi động lại thì hết, hai ngày sau lặp lại trên pod khác.
- **Giữa tháng**: heap tăng chậm từ 2 GB lên 5,5 GB trong 4 ngày, GC chạy ngày càng dày, cuối cùng `OutOfMemoryError`. Đội đặt lịch khởi động lại mỗi đêm "cho chắc".
- **Cuối tháng**: p99 của API đặt hàng nhảy từ 80 ms lên 600 ms theo chu kỳ khoảng 60 giây. GC log cho thấy pause GC chỉ 10–20 ms.

Ba sự cố có chung một vấn đề: đội **đoán** nguyên nhân rồi thử sửa. Mỗi lần thử mất một vòng deploy, và khởi động lại xoá sạch bằng chứng. Tổng thời gian khắc phục cả ba là khoảng ba tuần.

### 1.2 Chẩn đoán JVM production là gì

**Chẩn đoán JVM production** là quá trình thu thập dữ liệu từ một JVM đang chạy (hoặc vừa chết) để trả lời ba câu hỏi: các thread đang làm gì, bộ nhớ đang bị giữ bởi cái gì, và thời gian đang bị tiêu vào đâu. JDK có sẵn bộ công cụ cho việc này, phần lớn chạy được trên production với chi phí thấp.

Hình dung việc khám bệnh. Bác sĩ không kê thuốc chỉ dựa vào "tôi thấy mệt": họ đo nhiệt độ, xét nghiệm máu, chụp X-quang, rồi mới kết luận. Thread dump giống một tấm chụp X-quang tức thời, heap dump như xét nghiệm toàn diện (chính xác nhưng tốn kém, làm bệnh nhân khó chịu), JFR như máy đo theo dõi liên tục 24 giờ. Phép so sánh dừng ở chỗ: với JVM bạn thường **được khám lại** nhiều lần, miễn là không "khởi động lại bệnh nhân" quá sớm.

```text
  Triệu chứng (metric, alert)
         |
         v
  Thu bằng chứng  -->  thread dump | heap dump | JFR | profiler | GC/safepoint log
         |
         v
  Giả thuyết  -->  kiểm chứng bằng bằng chứng thứ hai
         |
         v
  Sửa + xác nhận bằng metric
```

### 1.3 Dùng để làm gì

- **CPU cao bất thường**: tìm đúng thread và đúng dòng code đang tiêu CPU.
- **Memory leak**: tìm object nào đang tích luỹ và ai đang giữ chúng.
- **Gai latency**: phân biệt GC, safepoint, CPU throttling, lock và chờ downstream.
- **Service treo**: phát hiện deadlock, pool cạn thread, chờ connection.
- **Hậu kiểm sau sự cố**: phân tích heap dump hoặc bản ghi JFR khi JVM đã chết.

### 1.4 Vì sao cần quy trình (và khi nào công cụ JVM không phải nơi bắt đầu)

| Cách tiếp cận | Ưu điểm | Nhược điểm |
|---|---|---|
| Khởi động lại, theo dõi | Nhanh khôi phục | Mất bằng chứng, sự cố lặp lại |
| Đoán và thử sửa | Không cần công cụ | Mỗi lần thử một vòng deploy, dễ sửa sai chỗ |
| Chỉ dùng APM (trace, metric) | Thấy được request chậm ở đâu | Không thấy bên trong JVM (GC, lock, vòng lặp nóng) |
| **Thu bằng chứng JVM có quy trình** | Tìm nguyên nhân gốc, sửa một lần | Cần chuẩn bị công cụ và quyền truy cập trước |

**Khi nào không bắt đầu từ công cụ JVM:**

- Trace phân tán cho thấy thời gian nằm ở **downstream** (database, service khác): điều tra phía đó trước.
- Sự cố xảy ra đồng loạt trên mọi instance ngay sau một lần deploy: rollback trước, điều tra sau.
- Metric hạ tầng cho thấy node, mạng hoặc disk có vấn đề.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Bộ nhớ JVM và class loading](jvm-memory-and-classloading) và [G1 vs ZGC](jvm-gc-g1-vs-zgc).

- **Mục 2**: thuật ngữ (thread state, retained size, GC root, safepoint...).
- **Mục 3**: mỗi công cụ hoạt động thế nào, chi phí ra sao, an toàn ở production tới đâu.
- **Mục 4**: ba runbook có lệnh cụ thể cho CPU 100%, memory leak và gai latency.
- **Mục 5**: các sai lầm khi điều tra.
- **Mục 6–7**: bảng chọn công cụ, cấu hình chuẩn bị sẵn và một case study sự cố.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn có thể đi từ một alert "CPU 100%" tới dòng code gây ra nó trong vài phút, chứng minh một memory leak bằng heap dump, và phân biệt gai latency do GC với gai do nguyên nhân khác.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các khái niệm dùng trong các runbook.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Thread dump** | Ảnh chụp stack trace và trạng thái của mọi thread tại một thời điểm | `jcmd <pid> Thread.print` |
| **Thread state** | `RUNNABLE`, `BLOCKED` (chờ monitor), `WAITING`/`TIMED_WAITING` (chờ có/không timeout) | Thread Tomcat `BLOCKED` trên một `synchronized` |
| **Heap dump** | Bản chép toàn bộ object trong heap ra file `.hprof` | Phân tích bằng Eclipse MAT |
| **GC root** | Điểm bắt đầu để GC xác định object còn sống: biến trên stack, field static, thread đang chạy | `static Map` giữ cache |
| **Shallow / retained size** | Kích thước của bản thân object / tổng bộ nhớ được giải phóng nếu object đó bị thu hồi | Một `HashMap` 48 byte giữ 2 GB |
| **Dominator tree** | Cây cho biết object nào "độc quyền" giữ object nào | Tìm ra ai giữ nhiều bộ nhớ nhất |
| **JFR** | Java Flight Recorder: bộ ghi sự kiện tích hợp trong JVM, chi phí thấp | Ghi liên tục 6 giờ gần nhất |
| **Sampling profiler** | Định kỳ lấy mẫu stack của thread để thống kê thời gian tiêu ở đâu | async-profiler, JFR method sampling |
| **Flame graph** | Biểu đồ stack trace: chiều ngang là tỉ lệ thời gian, chiều dọc là độ sâu lời gọi | File HTML của async-profiler |
| **Safepoint** | Điểm mà mọi thread Java phải dừng lại để JVM làm việc cần trạng thái nhất quán | GC pause, thread dump |
| **Time to safepoint (TTSP)** | Thời gian chờ thread cuối cùng tới được safepoint | Một vòng lặp dài trì hoãn mọi thread khác |
| **CPU throttling** | Kernel tạm dừng tiến trình vì đã dùng hết quota CPU trong chu kỳ | Pod có `limits.cpu: 2` |

**Mô hình tư duy:** mỗi công cụ trả lời **một** câu hỏi. Thread dump: "các thread đang ở đâu ngay lúc này". Heap dump: "ai đang giữ bộ nhớ". Profiler/JFR: "thời gian đi đâu trong một khoảng". GC/safepoint log: "JVM đã dừng ứng dụng khi nào và bao lâu". Chọn sai công cụ cho câu hỏi là nguồn gốc của phần lớn cuộc điều tra kéo dài.

## 3. Cơ chế hoạt động

Hiểu công cụ hoạt động thế nào giúp bạn biết dùng nó lúc nào là an toàn, và kết quả của nó có thể sai lệch ra sao.

### 3.1 Thread dump

Khi bạn chạy `jcmd <pid> Thread.print` (hoặc `jstack`, hoặc gửi `kill -3`):

1. Công cụ gắn vào JVM qua **attach API** (một socket cục bộ trong thư mục tạm, cần cùng user với tiến trình).
2. JVM đưa mọi thread tới **safepoint** (dừng ngắn, thường vài ms).
3. Duyệt stack của từng thread, ghi tên, trạng thái, khoá đang giữ và khoá đang chờ.
4. Cho ứng dụng chạy tiếp.

Một thread dump chỉ là **một khoảnh khắc**. Thread `RUNNABLE` ở một dòng code trong một dump có thể chỉ tình cờ đi qua đó. Ba dump cách nhau vài giây mà thread vẫn ở cùng chỗ mới là bằng chứng.

Thread dump cũng in mục `Found one Java-level deadlock` nếu phát hiện vòng chờ monitor hoặc `ReentrantLock`. Với virtual thread (Java 21), `Thread.print` không liệt kê chúng; dùng `jcmd <pid> Thread.dump_to_file -format=json <file>`.

**Attach API bên trong** (Linux, rút gọn): công cụ tạo file `.attach_pid<pid>` trong thư mục làm việc hoặc thư mục tạm của tiến trình, rồi gửi tín hiệu `SIGQUIT`. JVM thấy file đó thì khởi động thread **"Attach Listener"** (chỉ tạo lần đầu cần dùng), mở một Unix socket `/tmp/.java_pid<pid>` và nhận lệnh qua đó. Điều này giải thích các lỗi hay gặp khi chẩn đoán trong container:

- **Khác user**: công cụ phải chạy cùng user (uid) với tiến trình Java; chạy `jcmd` bằng root trong container mà ứng dụng chạy bằng user khác có thể bị từ chối.
- **Khác namespace**: container debug (sidecar, `kubectl debug`) phải thấy được tiến trình (chung PID namespace) **và** chung thư mục `/tmp` với nó; thiếu một trong hai là `jcmd` báo không tìm thấy tiến trình hoặc treo.
- **`-XX:+DisableAttachMechanism`** tắt hẳn cơ chế này; khi đó chỉ còn `kill -3` (in thread dump ra stdout của JVM) và các công cụ đã được cấu hình sẵn lúc khởi động.
- Nếu **JVM không phản hồi** attach (đã treo ở safepoint, hết bộ nhớ native), mọi lệnh `jcmd` cũng treo theo; khi đó `kill -3` và log là nguồn thông tin cuối cùng.

### 3.2 Heap dump

`jcmd <pid> GC.heap_dump <file>`:

1. Mặc định chạy một **Full GC** trước để chỉ ghi object còn sống (tuỳ chọn `-all` ghi cả object không còn tham chiếu).
2. Dừng ứng dụng và ghi toàn bộ heap ra disk. File có kích thước **xấp xỉ heap đang dùng**: heap 6 GB cho file khoảng 6 GB.
3. Thời gian dừng từ vài giây tới vài phút tuỳ kích thước heap và tốc độ disk.

Công cụ phân tích (Eclipse MAT) xây **dominator tree**: object X "dominate" object Y nếu mọi đường từ GC root tới Y đều đi qua X. Retained size của X là tổng kích thước những gì X dominate. Leak thường hiện ra là một vài object có retained size rất lớn.

Heap dump chứa **mọi dữ liệu** trong bộ nhớ: token, mật khẩu đang xử lý, thông tin khách hàng. Nó phải được xử lý như dữ liệu nhạy cảm.

### 3.3 JFR và sampling profiler

**JFR** (mã nguồn mở từ JDK 11) ghi các **sự cố** do JVM phát ra: GC, cấp phát object, lock contention, I/O, mẫu stack định kỳ, safepoint, biên dịch JIT. Dữ liệu ghi vào bộ đệm vòng trong bộ nhớ rồi xả ra disk. Với cấu hình `default`, chi phí khoảng 1% nên có thể **bật liên tục** ở production, chỉ giữ vài giờ gần nhất.

**Sampling profiler** định kỳ (ví dụ mỗi 10 ms) lấy stack của các thread đang chạy rồi thống kê. Có một sai lệch kinh điển: profiler cũ chỉ lấy mẫu được khi thread tới **safepoint**, nên kết quả nghiêng về các điểm có safepoint và bỏ sót vòng lặp nóng (**safepoint bias**). **async-profiler** tránh sai lệch này bằng cách dùng tín hiệu hệ điều hành và API nội bộ của HotSpot để lấy stack ở bất kỳ thời điểm nào, kể cả phần native và kernel. Method sampling của JFR cũng không cần safepoint.

async-profiler có nhiều chế độ: `cpu` (thời gian trên CPU), `wall` (thời gian thực, gồm cả chờ), `alloc` (ai cấp phát nhiều), `lock` (ai chờ khoá lâu).

**Bên trong JFR** (rút gọn):

1. Mỗi sự kiện được ghi vào **bộ đệm của chính thread** phát ra nó, không cần khoá; bộ đệm đầy thì chuyển sang bộ đệm chung.
2. Bộ đệm chung được xả định kỳ thành các **chunk** trong một thư mục tạm (repository) trên disk; `maxage` và `maxsize` quyết định giữ bao nhiêu chunk.
3. Mỗi loại sự kiện có cấu hình riêng: bật/tắt, có lấy stack trace không, và **ngưỡng** (ví dụ chỉ ghi lần chờ khoá dài hơn 20 ms). Hai bộ cấu hình có sẵn: `default` (chi phí khoảng 1%) và `profile` (nhiều sự kiện hơn, ngưỡng thấp hơn, chi phí khoảng 2%, hợp cho một lần ghi ngắn khi đang điều tra).
4. Từ JDK 14, **JFR Event Streaming** cho phép chính ứng dụng (hoặc một agent) đọc sự kiện gần như thời gian thực, ví dụ đẩy thời gian GC pause hay sự kiện pinning thành metric.

Cách async-profiler lấy mẫu không bị safepoint bias: trên Linux nó dùng `perf_events` (hoặc bộ hẹn giờ của tiến trình khi không có quyền dùng perf) để ngắt thread ở thời điểm bất kỳ, rồi gọi một API nội bộ của HotSpot (`AsyncGetCallTrace`) có thể dựng stack Java an toàn ngay cả khi thread không ở safepoint. Trong container, `perf_events` thường bị chặn bởi cấu hình bảo mật (`perf_event_paranoid`, seccomp); async-profiler tự lùi về chế độ hẹn giờ (`itimer`), vẫn không bị safepoint bias nhưng không thấy được phần kernel.

### 3.4 Safepoint và vì sao nó gây pause không phải GC

Một số việc của JVM cần **mọi thread Java đứng yên** ở trạng thái nhất quán: phần stop-the-world của GC, thread dump, heap dump, deoptimization của JIT, nạp lại class (agent). Quy trình:

1. JVM bật cờ "yêu cầu safepoint".
2. Mỗi thread Java, khi chạy tới một **điểm kiểm tra** (cuối vòng lặp, lúc gọi/trả hàm), thấy cờ và tự dừng. Thread đang chạy native code hoặc đang chờ I/O được tính là đã ở safepoint.
3. Khi **thread cuối cùng** dừng, JVM làm việc của mình.
4. JVM cho mọi thread chạy tiếp.

```text
 thread 1: ====|chờ.................|====
 thread 2: ======|chờ...............|====
 thread 3: ==================|chờ...|====    <- tới safepoint muộn
                 |<-- TTSP -->|<-op->|
                 tổng thời gian ứng dụng bị dừng
```

Tổng thời gian ứng dụng dừng = **time to safepoint** + thời gian làm việc. GC log chỉ báo phần thứ hai. Nếu một thread chạy vòng lặp dài mà JIT đã bỏ bớt điểm kiểm tra, mọi thread khác phải chờ nó: pause dài nhưng GC log trông bình thường. Đó là một lý do log `safepoint` cần bật cùng GC log.

### 3.5 CPU throttling trong container

Kubernetes thực thi `limits.cpu` bằng **CFS quota** của Linux: với `limits.cpu: 2`, tiến trình được dùng tối đa 200 ms CPU trong mỗi chu kỳ 100 ms (tổng trên mọi core). Nếu dùng hết quota sớm, ví dụ GC chạy 8 thread song song trong 25 ms, **mọi thread** của tiến trình bị kernel dừng tới hết chu kỳ. Từ bên trong JVM, không có gì báo hiệu điều này: không có GC pause, không có safepoint, request chỉ đơn giản là chậm.

### 3.6 Số liệu JVM đi từ đâu tới dashboard

Metric JVM trên Grafana (`jvm.memory.used`, `jvm.gc.pause`, `jvm.threads.live`) không phải do JFR hay `jcmd` tạo ra, mà từ **MXBean**: các object quản lý JVM tự cung cấp qua `java.lang.management` (`MemoryMXBean`, `GarbageCollectorMXBean`, `ThreadMXBean`...). Micrometer đọc MXBean định kỳ (và nghe thông báo GC), Spring Boot Actuator xuất chúng ở `/actuator/prometheus`. Hệ quả:

- Metric là **giá trị gom theo chu kỳ** (thường 15–60 giây), đủ để thấy xu hướng nhưng không thấy từng request; khi metric chỉ ra "có vấn đề lúc 10:41", JFR và log mới cho biết "vì sao".
- Actuator còn có hai endpoint chẩn đoán: `threaddump` (trả thread dump qua HTTP) và `heapdump` (tải về **toàn bộ heap**). Endpoint `heapdump` lộ ra ngoài là một lỗ hổng nghiêm trọng: ai gọi được nó sẽ có mọi token, mật khẩu, dữ liệu khách hàng đang nằm trong bộ nhớ (mục 3.2). Mục 4.5 cấu hình để chỉ mạng nội bộ dùng được.

## 4. Sử dụng trong thực tế

Ba runbook dưới đây giải quyết ba sự cố của ShopNow. Mọi lệnh chạy được trong pod nếu image có JDK (xem mục 5.4 nếu image chỉ có JRE).

### 4.1 Runbook CPU 100%

**Bước 1: tìm thread nóng.** Trong pod, liệt kê thread theo CPU rồi đổi id sang hệ 16 để khớp với thread dump:

```bash
top -H -b -n 1 -p <pid> | head -20        # cột PID ở đây là id của thread
printf '%x\n' 48213                        # ví dụ thread 48213 -> bc55
jcmd <pid> Thread.print > dump1.txt
grep -A 30 'nid=0xbc55' dump1.txt          # stack của thread nóng
```

Lặp lại `Thread.print` hai lần nữa cách nhau 5 giây. Thread vẫn `RUNNABLE` ở cùng vùng code là nghi phạm chính. Nếu thread nóng có tên `GC Thread#`, `G1 Conc` hoặc `ZWorker`, vấn đề là **GC chạy liên tục** (thường do heap gần đầy), chuyển sang runbook memory.

**Bước 2: xác nhận bằng profiler.** Thread dump cho biết thread nào, profiler cho biết **phân bố thời gian** chính xác:

```bash
asprof -d 30 -e cpu -f /tmp/cpu.html <pid>                       # async-profiler 3.x
# hoặc với JFR có sẵn trong JDK:
jcmd <pid> JFR.start name=cpu settings=profile duration=60s filename=/tmp/cpu.jfr
```

Mở `cpu.html` (flame graph): tìm "đỉnh" rộng nhất. Với ShopNow, 92% thời gian nằm trong `java.util.regex.Pattern$Loop.match` gọi từ `AddressValidator.isValid`.

**Bước 3: tìm nguyên nhân.** Biểu thức kiểm tra địa chỉ có dạng `^(\w+\s?)*,\s*(\w+\s?)*$`. Với một chuỗi địa chỉ dài không khớp, các nhóm lặp lồng nhau khiến regex thử số cách tách tăng theo cấp số nhân (**catastrophic backtracking**). Một request chiếm một core trong nhiều phút; vài request như vậy làm pod đầy CPU.

Nguyên nhân CPU 100% hay gặp:

| Dấu hiệu trong flame graph / dump | Nguyên nhân |
|---|---|
| `Pattern$Loop`, `Pattern$Curly` | Regex backtracking |
| `HashMap.getNode` trên Java 7 hoặc vòng lặp tự viết | Vòng lặp vô hạn |
| Thread GC chiếm CPU | Heap gần đầy, GC liên tục |
| Jackson/serializer trên object rất lớn | Serialize dữ liệu khổng lồ |
| `Logger`, `String.format` | Log quá nhiều ở hot path |
| `Unsafe.park` quay vòng, CAS thất bại liên tục | Tranh chấp spin |

Cách sửa của ShopNow: viết lại regex không có nhóm lặp lồng nhau, giới hạn độ dài input trước khi kiểm tra, và thêm test với chuỗi dài.

### 4.2 Runbook memory leak

**Bước 1: xác nhận là leak, không phải heap nhỏ.** Dấu hiệu leak là **live set tăng dần** (heap sau mỗi lần GC Old ngày càng cao), không phải heap dùng nhiều. Kiểm tra metric `jvm.gc.live.data.size` qua nhiều ngày, hoặc dòng "heap sau GC" trong GC log.

**Bước 2: so sánh histogram.** Cách rẻ và nhanh: chụp histogram số object theo class hai lần cách nhau vài giờ rồi so.

```bash
jcmd <pid> GC.class_histogram > histo-0900.txt
# ... 3 giờ sau
jcmd <pid> GC.class_histogram > histo-1200.txt
```

Lệnh này kích hoạt Full GC (để chỉ đếm object sống), nên chạy trên instance đã rút khỏi load balancer nếu heap lớn. Class nào tăng đều đặn là manh mối. Với ShopNow, số `OrderDraft` tăng từ 120.000 lên 410.000.

**Bước 3: heap dump và tìm GC root.** Lấy heap dump trên instance đã rút khỏi traffic:

```bash
jcmd <pid> GC.heap_dump /dumps/order-$(date +%s).hprof
```

Trong Eclipse MAT:

1. **Leak Suspects** report: gợi ý object có retained size bất thường.
2. **Dominator tree**: sắp theo retained size, mở object lớn nhất.
3. **Path to GC Roots** (loại trừ weak/soft reference): xem chuỗi tham chiếu từ GC root tới các `OrderDraft`.

Chuỗi tìm được: `static` field `DraftAutosaveScheduler.pending` → `ConcurrentHashMap` → `OrderDraft`. Map lưu bản nháp đơn hàng để tự động lưu mỗi phút, nhưng chỉ xoá khi người dùng đặt hàng thành công. Người dùng bỏ giỏ hàng thì bản nháp ở lại mãi mãi.

Các nguồn leak phổ biến trong service Java:

- Map/cache tĩnh không giới hạn kích thước, không hết hạn.
- `ThreadLocal` trong thread pool không được `remove()`.
- Listener, callback đăng ký mà không huỷ đăng ký.
- Session/persistence context của Hibernate giữ mọi entity trong một batch dài.
- Class loader leak khi redeploy nóng (metaspace tăng, xem bài bộ nhớ JVM).

Cách sửa của ShopNow: thay map bằng Caffeine cache với `expireAfterWrite(Duration.ofHours(24))` và `maximumSize`, đồng thời xoá bản nháp khi phiên hết hạn.

### 4.3 Runbook p99 tăng đột biến theo chu kỳ

Gai latency có chu kỳ đều là manh mối mạnh: **thứ gì đó chạy định kỳ**. Danh sách nghi phạm theo thứ tự kiểm tra:

**Bước 1: GC và safepoint.** Bật log safepoint cùng GC log:

```bash
-Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m
```

Đặt thời điểm của gai latency (từ metric hoặc trace) cạnh log. Một dòng safepoint dạng:

```text
[3605.112s][info][safepoint] Safepoint "G1CollectForAllocation", Time since last: 59871234567 ns,
  Reaching safepoint: 412345678 ns, At safepoint: 14123456 ns, Total: 426469134 ns
```

cho thấy GC chỉ làm việc 14 ms (`At safepoint`) nhưng phải **chờ 412 ms** để mọi thread tới safepoint (`Reaching safepoint`). Nghĩa là có thread chạy đoạn code dài không có điểm kiểm tra. JFR (sự kiện `jdk.SafepointBegin` và method sampling) giúp tìm thread đó.

**Bước 2: CPU throttling.** Với ShopNow, safepoint và GC đều ngắn. Metric container mới là manh mối:

```text
rate(container_cpu_cfs_throttled_periods_total[1m])
  / rate(container_cpu_cfs_periods_total[1m])
```

Tỉ lệ chu kỳ bị throttle tăng vọt đúng mỗi 60 giây. Trùng với lúc một job `@Scheduled(fixedRate = 60_000)` tính lại bảng xếp hạng sản phẩm, dùng `parallelStream()` trên 8 thread của common pool (JVM thấy 8 CPU vì `-XX:ActiveProcessorCount=8` bị đặt nhầm), trong khi `limits.cpu` chỉ là 2. Job dùng hết quota trong vài chục ms đầu của mỗi chu kỳ 100 ms, và kernel dừng **mọi** thread, kể cả thread xử lý đặt hàng.

**Bước 3: các nghi phạm định kỳ khác.**

| Nghi phạm | Cách kiểm tra |
|---|---|
| Job `@Scheduled`, cron trong service | Đối chiếu thời điểm với log của job |
| Cache hết hạn đồng loạt (TTL giống nhau) | Metric miss rate của cache có gai cùng chu kỳ |
| Connection pool thay connection (`maxLifetime`) | Log HikariCP, metric connection tạo mới |
| Log rotation, ghi disk đồng bộ | I/O wait của node |
| Health check nặng | Log truy cập endpoint health |

Cách sửa của ShopNow: bỏ `ActiveProcessorCount` đặt nhầm, chạy job xếp hạng trên executor riêng 1 thread, và tách job sang một deployment riêng có tài nguyên riêng.

### 4.4 Bật JFR liên tục và lấy bản ghi khi có sự cố

Ba runbook ở trên đều chạy **sau khi** sự cố đã được phát hiện. Với sự cố ngắn (gai 2 phút lúc 3 giờ sáng), lúc kỹ sư vào xem thì mọi thứ đã bình thường. JFR chạy liên tục giữ sẵn dữ liệu của vài giờ gần nhất:

```bash
java -XX:StartFlightRecording=name=continuous,settings=default,disk=true,maxage=6h,maxsize=1g,dumponexit=true,filename=/recordings/ \
     -jar order-service.jar
```

Khi cảnh báo p99 bắn lúc 03:12, lấy dữ liệu của khoảng thời gian đó mà không cần dừng ghi:

```bash
jcmd <pid> JFR.dump name=continuous begin=03:00 end=03:30 filename=/recordings/incident-0312.jfr
jfr summary /recordings/incident-0312.jfr                     # số lượng từng loại sự kiện
jfr print --events jdk.GarbageCollection,jdk.SafepointBegin /recordings/incident-0312.jfr | less
```

Các điểm quyết định:

1. **`maxage=6h, maxsize=1g`**: đủ dài để bao trùm khoảng từ lúc sự cố tới lúc có người xử lý, đủ nhỏ để không đầy disk; thư mục `/recordings` nên là volume còn lại sau khi container khởi động lại.
2. **`dumponexit=true`** ghi bản ghi ra file khi JVM tắt bình thường; khi JVM bị giết cứng (OOMKilled) thì không kịp, nên dữ liệu trong repository trên disk là thứ duy nhất còn lại.
3. **Phân tích bằng JDK Mission Control** (JMC): mở file `.jfr`, các trang "Automated Analysis", "Method Profiling", "Memory", "Lock Instances" trả lời phần lớn câu hỏi của ba runbook mà không cần chạm vào service lần nữa.
4. **Dữ liệu trong bản ghi**: JFR mặc định không ghi nội dung object, nhưng ghi tên class, method, đường dẫn file, có thể cả tham số dòng lệnh và biến môi trường (sự kiện `jdk.InitialEnvironmentVariable`). Kiểm tra trước khi gửi file ra ngoài đội, hoặc tắt các sự kiện đó trong file cấu hình riêng.

### 4.5 Bảo vệ các endpoint chẩn đoán của Actuator

Cấu hình dưới đây tách endpoint quản trị sang cổng riêng, chỉ mở những gì cần cho giám sát, và giữ `heapdump`, `threaddump` cho mạng nội bộ:

```yaml
management:
  server:
    port: 8081                         # cổng riêng: không đi qua ingress công khai
  endpoints:
    web:
      exposure:
        include: health,info,prometheus,threaddump   # heapdump KHÔNG có trong danh sách
  endpoint:
    health:
      probes:
        enabled: true                  # /actuator/health/liveness, /readiness cho Kubernetes
```

Các điểm quyết định:

1. **Cổng 8081 riêng** cho phép NetworkPolicy của Kubernetes chỉ cho Prometheus và mạng quản trị gọi tới, trong khi cổng 8080 phục vụ người dùng.
2. **`heapdump` không được mở qua HTTP.** Khi cần heap dump, dùng `jcmd` trong pod (mục 4.2), nơi đã có kiểm soát quyền truy cập của cụm. Nếu bắt buộc mở, đặt sau Spring Security với vai trò quản trị và ghi log mỗi lần gọi.
3. **`threaddump`** ít nhạy cảm hơn nhưng vẫn lộ cấu trúc nội bộ và đôi khi giá trị tham số trong tên thread; chỉ mở ở cổng quản trị.
4. Kiểm chứng bằng test: gọi `GET /actuator/heapdump` ở cổng ứng dụng và cổng quản trị đều phải trả 404; một bài kiểm tra bảo mật tự động (quét endpoint) trong pipeline bắt lỗi khi ai đó lỡ thêm `include: "*"`.

### 4.6 Bộ công cụ tối thiểu cho mỗi service

Kinh nghiệm từ ba sự cố của ShopNow được gói thành danh sách cấu hình mặc định cho mọi service Java, để lần sau không phải bắt đầu từ con số không:

| Hạng mục | Cấu hình | Phục vụ runbook |
|---|---|---|
| GC và safepoint log | `-Xlog:gc*,safepoint:file=...:filecount=5,filesize=20m` | p99 theo chu kỳ, leak |
| JFR liên tục | `-XX:StartFlightRecording=...maxage=6h` | Cả ba |
| Heap dump khi OOM | `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/dumps` | Leak |
| Thoát khi OOM | `-XX:+ExitOnOutOfMemoryError` | Tránh chạy tiếp ở trạng thái hỏng |
| NMT (nếu đã từng bị OOMKilled) | `-XX:NativeMemoryTracking=summary` | Bộ nhớ ngoài heap |
| Metric | Actuator + Micrometer, cổng quản trị riêng | Phát hiện sự cố |
| Metric container | Throttling CPU, bộ nhớ, số lần khởi động lại | p99 theo chu kỳ, OOMKilled |
| Công cụ trong pod | Image có `jcmd` hoặc quy trình `kubectl debug` đã thử trước | Cả ba |

Các cờ JVM trên đặt trong biến `JAVA_TOOL_OPTIONS` của base image hoặc Helm chart dùng chung, để mọi service mới tự có. Định kỳ (mỗi quý) diễn tập một runbook trên staging: lấy thread dump, heap dump, bản ghi JFR từ một pod thật, để chắc mọi quyền truy cập và volume còn hoạt động khi cần thật.

## 5. Bẫy thường gặp và sự cố

Các sai lầm dưới đây làm cuộc điều tra kéo dài hoặc gây thêm sự cố.

### 5.1 Khởi động lại trước khi thu bằng chứng

- **Triệu chứng:** sự cố lặp lại, không ai biết nguyên nhân.
- **Nguyên nhân:** áp lực khôi phục dịch vụ.
- **Cách sửa:** quy định trong runbook: trước khi restart, lấy **ba thread dump** (vài giây) và histogram; nếu nghi leak và có thể, rút pod khỏi load balancer (bỏ label của Service) để giữ nó lại điều tra trong khi pod khác phục vụ.

### 5.2 Heap dump trên instance đang phục vụ traffic

- **Triệu chứng:** lấy heap dump làm service dừng vài chục giây, health check thất bại, pod bị giết giữa chừng, disk đầy.
- **Nguyên nhân:** heap dump dừng ứng dụng và ghi file cỡ heap.
- **Cách sửa:** rút instance khỏi traffic trước; kiểm tra dung lượng disk; tạm nới `livenessProbe` hoặc lấy dump khi pod đã được tách riêng.

:::pitfall Heap dump là dữ liệu nhạy cảm
Heap dump chứa dữ liệu khách hàng, token và mật khẩu đang nằm trong bộ nhớ. Không tải về máy cá nhân, không đính kèm vào ticket công khai. Lưu ở nơi có kiểm soát truy cập và xoá sau khi điều tra xong.
:::

### 5.3 Kết luận từ một thread dump

- **Triệu chứng:** "sửa" một đoạn code vô tội vì nó xuất hiện trong dump.
- **Nguyên nhân:** một dump chỉ là khoảnh khắc; thread có thể tình cờ đi qua đó.
- **Cách sửa:** lấy nhiều dump cách nhau, hoặc dùng profiler để có phân bố thời gian.

### 5.4 Image không có công cụ

- **Triệu chứng:** `jcmd: command not found` trong pod; hoặc attach thất bại.
- **Nguyên nhân:** image chỉ có JRE hoặc distroless; attach API cần cùng user và cùng thư mục tạm với tiến trình Java.
- **Cách sửa:** chuẩn bị trước: image có `jcmd`, hoặc dùng `kubectl debug` gắn container tạm có JDK chia sẻ process namespace; công cụ nhỏ như `jattach` gửi lệnh tương đương `jcmd` mà không cần JDK. Luôn bật sẵn các cờ ở mục 7.1 để có dữ liệu cả khi không vào được pod.

### 5.5 Tin vào profiler có safepoint bias

- **Triệu chứng:** profiler chỉ ra một hàm, tối ưu xong CPU không giảm.
- **Nguyên nhân:** profiler cũ dựa trên safepoint không thấy vòng lặp nóng giữa các safepoint.
- **Cách sửa:** dùng async-profiler hoặc JFR; đối chiếu với thread dump.

## 6. Trade-off, so sánh và khi nào không dùng

Bảng chọn công cụ theo câu hỏi và mức an toàn trên production:

| Công cụ | Trả lời câu hỏi | Chi phí / ảnh hưởng | An toàn trên instance có traffic |
|---|---|---|---|
| `Thread.print` | Thread đang làm gì, deadlock | Dừng vài ms | Có |
| `GC.class_histogram` | Class nào nhiều object | Full GC | Cẩn trọng với heap lớn |
| `GC.heap_dump` | Ai giữ bộ nhớ | Dừng giây tới phút, file cỡ heap | Không, rút khỏi traffic |
| JFR `default` liên tục | Mọi thứ, nhìn lại quá khứ gần | ~1% | Có |
| JFR `profile` | Như trên, chi tiết hơn | Cao hơn vài % | Có, trong thời gian ngắn |
| async-profiler `cpu`/`alloc` | Thời gian/cấp phát đi đâu | Thấp | Có, trong thời gian ngắn |
| GC + safepoint log | JVM dừng ứng dụng khi nào | Rất thấp | Có, bật thường trực |
| NMT | Bộ nhớ ngoài heap | Vài % | Bật từ lúc khởi động |
| Debugger từ xa | Trạng thái chi tiết | Dừng thread | Không bao giờ trên production |

**APM/trace hay công cụ JVM:** APM (OpenTelemetry, Datadog) trả lời "request chậm ở service nào, span nào"; công cụ JVM trả lời "bên trong JVM chuyện gì xảy ra". Bắt đầu với trace để khoanh vùng service, chuyển sang công cụ JVM khi thời gian nằm **bên trong** service mà không thuộc span gọi ra ngoài.

## 7. Vận hành production

Chẩn đoán nhanh hay chậm phụ thuộc phần lớn vào những gì đã được chuẩn bị **trước** sự cố.

### 7.1 Cờ JVM nên bật sẵn

Đoạn cấu hình dưới đây bật sẵn mọi nguồn dữ liệu chi phí thấp, để khi sự cố xảy ra đã có bằng chứng kể cả khi JVM đã chết:

```yaml
env:
  - name: JAVA_TOOL_OPTIONS
    value: >-
      -Xlog:gc*,safepoint:file=/diag/gc.log:time,uptime,level,tags:filecount=5,filesize=20m
      -XX:StartFlightRecording=maxage=6h,maxsize=500m,dumponexit=true,filename=/diag/recording.jfr
      -XX:+HeapDumpOnOutOfMemoryError
      -XX:HeapDumpPath=/diag/
      -XX:+ExitOnOutOfMemoryError
      -XX:NativeMemoryTracking=summary
volumeMounts:
  - name: diag              # volume tồn tại sau khi pod bị restart
    mountPath: /diag
```

JFR ghi liên tục và chỉ giữ 6 giờ gần nhất; khi sự cố xảy ra, chạy `jcmd <pid> JFR.dump filename=/diag/incident.jfr` để lưu lại khoảng thời gian đó. Thư mục `/diag` phải là volume tồn tại qua lần restart, nếu không heap dump khi OOM sẽ mất cùng pod.

### 7.2 Metric và cảnh báo

| Metric | Cảnh báo khi |
|---|---|
| CPU process so với limit | > 85% kéo dài |
| Tỉ lệ CFS throttled periods | > 5–10% |
| `jvm.gc.live.data.size` | Tăng liên tục qua nhiều ngày |
| `jvm.gc.pause` max | Vượt ngân sách latency |
| `jvm.threads.states{state=blocked}` | Tăng bất thường |
| `hikaricp.connections.pending` | > 0 kéo dài |
| Restart count của pod | > 0 trong 1 giờ |

### 7.3 Case study: sự cố CPU throttling của ShopNow (minh hoạ)

Timeline dưới đây là một case study minh hoạ, ghép từ runbook ở mục 4.3, để thấy quy trình đi từ triệu chứng tới nguyên nhân.

```text
 T+0     Alert: p99 /orders > 500 ms trong 5 phút
 T+5m    Trace: thời gian nằm trong order-service, không ở DB hay payment
 T+10m   Dashboard: gai đều 60 s; GC pause max 18 ms -> GC không giải thích được
 T+15m   GC + safepoint log: Reaching safepoint < 2 ms -> loại TTSP
 T+20m   Metric container: throttled periods 40% đúng chu kỳ 60 s
 T+25m   JFR dump: mỗi 60 s, 8 thread ForkJoinPool chạy RankingJob
 T+30m   Phát hiện -XX:ActiveProcessorCount=8 trên pod limits.cpu=2
 T+45m   Hotfix: bỏ cờ, job dùng executor 1 thread -> p99 về 85 ms
 T+3d    Fix lâu dài: tách job xếp hạng sang deployment riêng
```

Ba bài học: (1) loại trừ GC bằng số liệu thay vì giả định; (2) JVM không thấy throttling, phải nhìn từ phía container; (3) bản ghi JFR liên tục cho phép nhìn lại đúng khoảnh khắc sự cố mà không cần tái hiện.

Post-mortem nên ghi rõ: dữ liệu nào đã giúp tìm nguyên nhân, dữ liệu nào lẽ ra cần mà không có, và runbook cần bổ sung gì.

## 8. Góc phỏng vấn

Ở cấp Senior+, người phỏng vấn đưa ra một sự cố và nghe **quy trình** của bạn: thu gì, theo thứ tự nào, loại trừ ra sao.

:::interview "Service Java bị CPU 100% trên production. Bạn làm gì?"
Trả lời theo bước: (1) giảm ảnh hưởng (scale thêm, rút pod khỏi traffic) nhưng **không restart ngay**; (2) `top -H` tìm thread nóng, đổi id sang hex, đối chiếu `nid` trong 2–3 thread dump; (3) nếu là thread GC thì chuyển sang hướng bộ nhớ; (4) async-profiler hoặc JFR 30–60 giây để có flame graph; (5) sửa nguyên nhân (regex, vòng lặp, serialize lớn), thêm test và metric. Bị trừ điểm: chỉ nói "xem log" hoặc "tăng CPU".
:::

:::interview "p99 tăng theo chu kỳ nhưng GC pause ngắn. Bạn nghi gì?"
Liệt kê và cách loại trừ từng nghi phạm: time-to-safepoint (log safepoint, `Reaching safepoint`), CPU throttling của container (metric CFS), job định kỳ, cache hết hạn đồng loạt, connection pool thay connection. Nhấn mạnh việc đặt các nguồn dữ liệu cạnh nhau theo thời gian. Điểm cộng: giải thích vì sao JVM không thấy throttling.
:::

Câu nối tiếp hay gặp: "Retained size khác shallow size thế nào?", "Vì sao không nên dùng `jmap -histo:live` lúc cao điểm?", "Làm sao điều tra khi pod đã chết?".

## Key takeaways

- Thu bằng chứng trước khi restart: ít nhất 2–3 thread dump; rút instance khỏi traffic nếu cần điều tra sâu.
- CPU 100%: `top -H` → hex → `nid` trong thread dump, rồi xác nhận bằng async-profiler hoặc JFR.
- Leak là live set tăng dần; so histogram, rồi heap dump và path to GC roots trong MAT.
- GC log không thấy time-to-safepoint và CPU throttling; bật log safepoint và theo dõi metric CFS.
- Bật sẵn GC log, JFR liên tục và heap dump khi OOM vào volume tồn tại sau khi pod chết.
- Heap dump dừng ứng dụng và chứa dữ liệu nhạy cảm; xử lý cẩn thận.
