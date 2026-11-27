---
id: art-jvm-production-diagnostics
slug: jvm-production-diagnostics
title: "Chẩn đoán JVM production: CPU 100%, memory leak và p99 tăng đột biến"
summary: "Quy trình và công cụ điều tra sự cố Java trên production: thread dump, heap dump, JFR, async-profiler, safepoint log; runbook cho CPU 100%, memory leak và gai latency theo chu kỳ."
topic: java
subtopic: "JVM & GC"
level: expert
readTimeMin: 36
tags: [jvm, troubleshooting, thread-dump, heap-dump, jfr, async-profiler, safepoint, memory-leak]
updatedAt: 2026-11-27
relatedQuestions: [q-java-20, q-java-23, q-java-24]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc]
---

Khi một service Java gặp sự cố trên production, phản xạ đầu tiên của nhiều đội là khởi động lại. Service chạy lại bình thường, nhưng mọi bằng chứng (thread đang làm gì, heap đang chứa gì) cũng mất theo, và tuần sau sự cố quay lại. Ở mức Senior, bạn được kỳ vọng làm ngược lại: **thu bằng chứng trước**, dùng công cụ của JVM để lần từ triệu chứng tới nguyên nhân gốc, rồi mới sửa. Bài này là **runbook** (sổ tay các bước xử lý) cho ba loại sự cố hay gặp: CPU 100%, rò rỉ bộ nhớ, và độ trễ p99 tăng vọt theo chu kỳ.

## 1. Tổng quan: chẩn đoán JVM production là gì và tại sao cần

Mục này giải thích vì sao cần một quy trình chẩn đoán có hệ thống và JVM cung cấp những công cụ gì.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** (Spring Boot, Java 21, chạy trên Kubernetes) gặp ba sự cố trong một tháng:

| Thời điểm | Sự cố |
|---|---|
| Thứ hai | Một pod dùng 100% CPU, độ trễ mọi API tăng gấp 10 lần. Khởi động lại thì hết, hai ngày sau lại xảy ra ở pod khác |
| Giữa tháng | Trong 4 ngày, heap tăng dần từ 2 GB lên 5,5 GB, GC chạy ngày càng dày, cuối cùng là `OutOfMemoryError`. Đội đặt lịch khởi động lại hằng đêm "cho chắc" |
| Cuối tháng | p99 của API đặt hàng nhảy từ 80 ms lên 600 ms, lặp lại khoảng 60 giây một lần. Log GC cho thấy mỗi lần GC chỉ dừng 10–20 ms |

Cả ba bị xử lý theo cùng một kiểu sai: đội **đoán** nguyên nhân rồi thử sửa. Mỗi lần thử tốn một vòng triển khai, còn mỗi lần khởi động lại thì xoá sạch bằng chứng. Tổng cộng mất khoảng ba tuần mới khắc phục xong cả ba.

### 1.2 Chẩn đoán JVM production là gì

**Chẩn đoán JVM production** là việc thu thập dữ liệu từ một JVM đang chạy, hoặc vừa chết, để trả lời ba câu hỏi:

1. Các thread **đang làm gì**?
2. Bộ nhớ **đang bị cái gì giữ**?
3. Thời gian **đang bị tiêu vào đâu**?

JDK có sẵn bộ công cụ cho việc này, và phần lớn dùng được trên production với chi phí thấp.

**Một hình ảnh để dễ nhớ** là đi khám bệnh. Bác sĩ không kê thuốc chỉ vì bạn nói "tôi thấy mệt"; họ đo, xét nghiệm rồi mới kết luận:

| Công cụ khám | Công cụ JVM | Đặc điểm |
|---|---|---|
| Phim chụp X-quang | Thread dump | Hình ảnh tại **một khoảnh khắc** |
| Xét nghiệm tổng quát | Heap dump | Rất chi tiết, nhưng tốn kém và làm "bệnh nhân" khó chịu |
| Máy theo dõi liên tục 24 giờ | JFR (Java Flight Recorder) | Ghi lại diễn biến theo thời gian |

Phép so sánh này khác thực tế ở một điểm: với JVM, bạn thường **được khám nhiều lần**, miễn là đừng "khởi động lại bệnh nhân" quá sớm.

Quy trình chung gồm bốn bước:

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

| Tình huống | Chẩn đoán giúp bạn |
|---|---|
| CPU cao bất thường | Tìm đúng thread và đúng dòng code đang ngốn CPU |
| Rò rỉ bộ nhớ | Tìm loại object đang tích lại, và cái gì đang giữ chúng |
| Độ trễ tăng vọt | Phân biệt do GC, safepoint, bị bóp CPU, tranh khoá, hay chờ hệ thống phía sau |
| Service bị treo | Phát hiện deadlock, thread pool cạn, chờ kết nối |
| Xem lại sau sự cố | Phân tích heap dump hoặc bản ghi JFR khi JVM đã chết |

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

**Mô hình tư duy:** mỗi công cụ trả lời một loại câu hỏi riêng.

| Công cụ | Câu hỏi nó trả lời |
|---|---|
| Thread dump | **Ngay lúc này**, các thread đang ở đâu? |
| Heap dump | Cái gì đang giữ bộ nhớ? |
| Profiler, JFR | **Trong một khoảng thời gian**, thời gian tiêu vào đâu? |
| Log GC và safepoint | JVM đã dừng ứng dụng **khi nào**, **bao lâu**? |

Dùng nhầm công cụ cho câu hỏi là một nguyên nhân khiến cuộc điều tra kéo dài.

## 3. Cơ chế hoạt động

Hiểu công cụ hoạt động thế nào giúp bạn biết dùng nó lúc nào là an toàn, và kết quả của nó có thể sai lệch ra sao.

### 3.1 Thread dump

Bạn lấy thread dump bằng `jcmd <pid> Thread.print`, bằng `jstack`, hoặc gửi tín hiệu `kill -3`. Với `jcmd`, các bước như sau:

1. Công cụ kết nối vào JVM qua **attach API** (một kênh giao tiếp nội bộ trên cùng máy; cần chạy cùng user với tiến trình Java).
2. JVM đưa các thread về **safepoint**, tức dừng trong thời gian ngắn.
3. JVM đi qua stack của từng thread, ghi tên, trạng thái, khoá đang giữ và khoá đang chờ.
4. Ứng dụng chạy tiếp.

**Một thread dump chỉ là một khoảnh khắc.** Thread đang `RUNNABLE` ở một dòng code trong một dump có thể chỉ tình cờ đi ngang qua đó. Chỉ khi lấy ba dump cách nhau vài giây mà thread **vẫn ở cùng chỗ**, đó mới là bằng chứng.

Nếu phát hiện một vòng chờ giữa các monitor hoặc `ReentrantLock`, thread dump in thêm mục `Found one Java-level deadlock`.

**Với virtual thread** (Java 21), `Thread.print` không liệt kê đầy đủ chúng. Hãy dùng `jcmd <pid> Thread.dump_to_file -format=json <file>`.

#### Attach API bên trong (Linux, rút gọn)

Phần này giải thích vì sao `jcmd` hay thất bại trong container.

1. Công cụ tạo một file đánh dấu `.attach_pid<pid>`, rồi gửi tín hiệu `SIGQUIT` cho JVM.
2. JVM thấy file đó thì bật thread **"Attach Listener"** (nếu chưa có), thread này mở một Unix socket `/tmp/.java_pid<pid>`.
3. Công cụ gửi lệnh qua socket.

| Triệu chứng trong container | Nguyên nhân |
|---|---|
| Bị từ chối | **Khác user:** công cụ phải chạy cùng user (uid) với tiến trình Java. Chạy `jcmd` bằng root trong khi ứng dụng chạy bằng user khác có thể bị từ chối |
| Không tìm thấy tiến trình, hoặc treo | **Khác namespace:** container debug (sidecar, `kubectl debug`) phải thấy được tiến trình (chung PID namespace) **và** truy cập được `/tmp` của nó |
| Không attach được | JVM chạy với `-XX:+DisableAttachMechanism`. Khi đó còn `kill -3` (in thread dump ra stdout của JVM) và những gì đã bật sẵn lúc khởi động |
| Mọi lệnh `jcmd` đều treo | JVM **không phản hồi** (kẹt ở safepoint, hết bộ nhớ native). Lúc này `kill -3` và log là nguồn thông tin còn lại |

### 3.2 Heap dump

Lệnh `jcmd <pid> GC.heap_dump <file>` làm ba việc:

1. Mặc định chạy một lần **Full GC** trước, để chỉ ghi những object còn sống. Tuỳ chọn `-all` ghi cả object không còn ai tham chiếu.
2. **Dừng ứng dụng** và ghi heap ra đĩa. File có kích thước **xấp xỉ lượng heap đang dùng**: heap dùng 6 GB cho file khoảng 6 GB.
3. Thời gian dừng từ vài giây tới vài phút, tuỳ kích thước heap và tốc độ đĩa.

**Phân tích.** Eclipse MAT dựng **dominator tree** từ file dump. Hai khái niệm cần hiểu:

- Object X **dominate** object Y nếu mọi đường đi từ GC root tới Y đều phải qua X.
- **Retained size** của X là tổng kích thước những gì X dominate (kể cả X). Đó cũng là lượng bộ nhớ sẽ được giải phóng nếu X bị thu hồi.

Rò rỉ thường lộ ra dưới dạng một vài object có retained size lớn bất thường.

**Cảnh báo bảo mật:** heap dump chứa **mọi dữ liệu đang nằm trong bộ nhớ**, gồm token, mật khẩu đang xử lý, thông tin khách hàng. Phải coi nó là dữ liệu nhạy cảm.

### 3.3 JFR và sampling profiler

Hai loại công cụ này cho biết thời gian và tài nguyên được dùng vào đâu **trong một khoảng thời gian**.

#### JFR

**JFR** (Java Flight Recorder, mã nguồn mở từ JDK 11) ghi lại các **sự kiện** do JVM phát ra: GC, cấp phát object, tranh khoá, I/O, mẫu stack định kỳ, safepoint, biên dịch JIT. Dữ liệu được ghi vào bộ đệm trong bộ nhớ rồi đẩy ra đĩa. Với cấu hình `default`, chi phí thường quanh 1%, nên có thể **bật liên tục** trên production và chỉ giữ vài giờ gần nhất.

#### Sampling profiler

**Sampling profiler** cứ sau một khoảng ngắn lại lấy mẫu stack của các thread đang chạy, rồi thống kê. Có một sai lệch nổi tiếng: một số profiler chỉ lấy được mẫu khi thread đã tới **safepoint**. Kết quả bị nghiêng về những điểm có safepoint, và bỏ sót các vòng lặp nóng. Lỗi này gọi là **safepoint bias**.

**async-profiler** tránh được lỗi này bằng cách dùng tín hiệu của hệ điều hành kết hợp một API nội bộ của HotSpot, nhờ đó lấy được stack ở thời điểm bất kỳ. JFR cũng lấy mẫu mà không cần đợi safepoint.

async-profiler có nhiều chế độ:

| Chế độ | Đo cái gì |
|---|---|
| `cpu` | Thời gian chạy trên CPU |
| `wall` | Thời gian thực tế, gồm cả lúc chờ |
| `alloc` | Code nào cấp phát nhiều bộ nhớ |
| `lock` | Chỗ nào phải chờ khoá lâu |

#### Bên trong JFR (rút gọn)

1. Mỗi sự kiện được ghi vào **bộ đệm riêng của thread** phát ra nó, nên không cần khoá. Đầy thì chuyển sang bộ đệm chung.
2. Bộ đệm chung định kỳ được ghi thành các **chunk** trong một thư mục trên đĩa. Hai tham số `maxage` và `maxsize` quyết định giữ lại bao nhiêu.
3. Mỗi loại sự kiện có cấu hình riêng: bật hay tắt, có ghi stack trace không, và **ngưỡng** (ví dụ chỉ ghi những lần chờ khoá dài hơn 20 ms). Có sẵn hai bộ cấu hình:

| Bộ cấu hình | Đặc điểm | Dùng khi |
|---|---|---|
| `default` | Chi phí thấp, khoảng 1% | Bật liên tục |
| `profile` | Nhiều sự kiện hơn, ngưỡng thấp hơn, chi phí cao hơn (khoảng 2% trở lên) | Ghi ngắn khi đang điều tra |

4. Từ JDK 14, **JFR Event Streaming** cho phép ứng dụng (hoặc agent) đọc sự kiện gần như tức thời, ví dụ biến thời gian dừng GC hay sự kiện pinning thành metric.

#### async-profiler trong container

Trên Linux, async-profiler dùng `perf_events` để ngắt thread ở thời điểm bất kỳ, rồi gọi API nội bộ `AsyncGetCallTrace` của HotSpot, API này dựng được stack Java dù thread không ở safepoint. Trong container, `perf_events` thường bị cấu hình bảo mật chặn (`perf_event_paranoid`, seccomp). Khi đó bạn có thể chọn chế độ lấy mẫu theo bộ hẹn giờ (`itimer`): vẫn không bị safepoint bias, nhưng không thấy phần thời gian trong kernel.

### 3.4 Safepoint và vì sao nó gây pause không phải GC

Một số công việc của JVM cần **mọi thread Java đứng yên** ở trạng thái nhất quán. Không chỉ GC, mà còn thread dump, heap dump, huỷ tối ưu của JIT, hay việc agent nạp lại class. Quy trình dừng như sau:

1. JVM bật cờ "yêu cầu safepoint".
2. Mỗi thread chạy tới một **điểm kiểm tra** (ví dụ cuối vòng lặp, lúc kết thúc method), thấy cờ thì tự dừng. Thread đang chạy code native hoặc đang chờ I/O được coi là đã dừng.
3. Khi **thread cuối cùng** đã dừng, JVM mới làm công việc của mình.
4. JVM cho mọi thread chạy tiếp.

```text
 thread 1: ====|chờ.................|====
 thread 2: ======|chờ...............|====
 thread 3: ==================|chờ...|====    <- tới safepoint muộn
                 |<-- TTSP -->|<-op->|
                 tổng thời gian ứng dụng bị dừng
```

Sơ đồ cho thấy tổng thời gian ứng dụng bị dừng gồm hai phần:

| Phần | Là gì | Log GC có thể hiện không |
|---|---|---|
| **Time to safepoint** (TTSP) | Chờ thread cuối cùng dừng lại | **Không** |
| Thời gian làm việc | JVM thực hiện công việc, ví dụ dọn rác | Có |

Giả sử một thread đang chạy một đoạn dài mà không đi qua điểm kiểm tra nào. Mọi thread khác phải đứng chờ nó: người dùng thấy dừng lâu, còn log GC trông hoàn toàn bình thường. Vì vậy nên bật log `safepoint` cùng log GC.

### 3.5 CPU throttling trong container

Kubernetes thực thi `limits.cpu` bằng cơ chế **CFS quota** của Linux. Ví dụ `limits.cpu: 2` nghĩa là trong mỗi chu kỳ 100 ms, tiến trình được dùng tối đa **200 ms thời gian CPU**, tính cộng trên mọi nhân.

Chuyện gì xảy ra khi dùng hết sớm:

1. Giả sử GC chạy 8 thread song song trong 25 ms. Tổng thời gian CPU là 8 × 25 = 200 ms.
2. Hạn mức của chu kỳ đã hết, dù mới trôi qua 25 ms.
3. Kernel dừng **mọi thread** của tiến trình cho tới hết chu kỳ, tức khoảng 75 ms nữa.

Nhìn từ **bên trong** JVM thì khó thấy dấu hiệu gì rõ ràng: không phải một lần dừng GC, cũng không phải safepoint, request chỉ đơn giản là chậm đi. Dấu hiệu rõ nhất nằm ở metric của container.

### 3.6 Số liệu JVM đi từ đâu tới dashboard

Các biểu đồ JVM trên Grafana (`jvm.memory.used`, `jvm.gc.pause`, `jvm.threads.live`) không lấy từ JFR hay `jcmd`. Đường đi của chúng là:

1. JVM cung cấp số liệu qua các **MXBean**, tức các object quản lý trong `java.lang.management` (`MemoryMXBean`, `GarbageCollectorMXBean`, `ThreadMXBean`...).
2. **Micrometer** đọc các MXBean (và lắng nghe thông báo GC).
3. **Spring Boot Actuator** xuất số liệu tại `/actuator/prometheus`, hệ thống giám sát lấy về định kỳ.

**Hệ quả 1: metric chỉ cho thấy xu hướng.** Metric được lấy theo chu kỳ (thường 15–60 giây), nên không thấy được từng request. Metric báo "có vấn đề lúc 10:41"; JFR và log mới trả lời "vì sao".

**Hệ quả 2: cẩn thận với endpoint chẩn đoán.** Actuator còn có `threaddump` (trả thread dump qua HTTP) và `heapdump` (tải về **toàn bộ heap**). Để lộ `heapdump` là một lỗ hổng nghiêm trọng, vì ai gọi được nó sẽ lấy được token, mật khẩu, dữ liệu khách hàng đang nằm trong bộ nhớ (mục 3.2). Mục 4.5 hướng dẫn cấu hình an toàn.

## 4. Sử dụng trong thực tế

Ba runbook dưới đây giải quyết ba sự cố của ShopNow. Mọi lệnh chạy được trong pod nếu image có JDK (xem mục 5.4 nếu image chỉ có JRE).

### 4.1 Runbook CPU 100%

#### Bước 1: tìm thread đang ngốn CPU

Trong pod, liệt kê các thread theo mức dùng CPU, rồi tìm thread tương ứng trong thread dump:

```bash
top -H -b -n 1 -p <pid> | head -20        # cột PID ở đây là id của thread
jcmd <pid> Thread.print > dump1.txt
grep -A 30 'nid=48213 ' dump1.txt         # JDK 21: nid là số thập phân, giống top

# JDK 17: thread dump in nid ở hệ 16, phải đổi trước khi tìm
printf '%x\n' 48213                        # -> bc55
grep -A 30 'nid=0xbc55 ' dump1.txt
```

Trường `nid` trong thread dump là id của thread ở hệ điều hành. **Định dạng của nó khác nhau giữa các phiên bản:** JDK 17 in dạng hệ 16 (`nid=0xbc55`), còn JDK 21 in dạng thập phân (`nid=48213`). Nhiều tài liệu cũ chỉ nói cách đổi sang hệ 16; trên JDK 21 làm vậy sẽ không tìm thấy gì.

Sau đó lấy thêm hai thread dump, cách nhau khoảng 5 giây. Thread nào vẫn `RUNNABLE` ở cùng một vùng code là nghi phạm chính.

**Trường hợp đặc biệt:** nếu thread ngốn CPU có tên kiểu `GC Thread#`, `G1 Conc` hay `ZWorker`, thì vấn đề là **GC đang chạy liên tục**, thường vì heap gần đầy. Khi đó chuyển sang runbook rò rỉ bộ nhớ (mục 4.2).

#### Bước 2: xác nhận bằng profiler

Thread dump cho biết **thread nào**. Profiler cho biết **thời gian được dùng ra sao** trong cả một khoảng. Chọn một trong hai lệnh:

```bash
asprof -d 30 -e cpu -f /tmp/cpu.html <pid>                       # async-profiler 3.x
# hoặc với JFR có sẵn trong JDK:
jcmd <pid> JFR.start name=cpu settings=profile duration=60s filename=/tmp/cpu.jfr
```

Mở file `cpu.html`, đó là một **flame graph**: chiều ngang của mỗi ô thể hiện tỉ lệ thời gian, ô nằm trên là method được gọi bởi ô nằm dưới. Hãy tìm những ô **rộng** ở phía trên. Ở ShopNow, 92% thời gian nằm trong `java.util.regex.Pattern$Loop.match`, được gọi từ `AddressValidator.isValid`.

#### Bước 3: tìm nguyên nhân

Biểu thức chính quy kiểm tra địa chỉ có dạng `^(\w+\s?)*,\s*(\w+\s?)*$`. Chuyện xảy ra với một chuỗi địa chỉ dài mà **không khớp**:

1. Các nhóm lặp lồng nhau cho phép chia cùng một chuỗi theo rất nhiều cách.
2. Trước khi kết luận "không khớp", bộ xử lý regex phải thử hết các cách đó.
3. Số cách tăng theo cấp số nhân theo độ dài chuỗi.

Hiện tượng này gọi là **catastrophic backtracking**. Một request như vậy có thể chiếm trọn một nhân CPU trong thời gian rất dài, và chỉ vài request là pod đầy CPU.

#### Các nguyên nhân CPU 100% hay gặp

| Dấu hiệu trong flame graph hoặc thread dump | Nguyên nhân |
|---|---|
| `Pattern$Loop`, `Pattern$Curly` | Regex bị backtracking |
| `HashMap.get`, `HashMap.getEntry` chạy mãi (Java 7), hoặc một vòng lặp tự viết | Vòng lặp vô hạn |
| Thread GC chiếm CPU | Heap gần đầy, GC chạy liên tục |
| Jackson hoặc bộ serialize khác trên object rất lớn | Serialize lượng dữ liệu khổng lồ |
| `Logger`, `String.format` | Ghi log quá nhiều ở đoạn code chạy liên tục |
| Vòng lặp thử CAS thất bại liên tục | Nhiều thread tranh nhau theo kiểu quay vòng chờ |

**Cách sửa ở ShopNow:** viết lại regex để không còn nhóm lặp lồng nhau, giới hạn độ dài dữ liệu đầu vào trước khi kiểm tra, và thêm test với chuỗi dài.

### 4.2 Runbook memory leak

#### Bước 1: xác nhận đúng là rò rỉ, không phải heap quá nhỏ

Heap dùng nhiều chưa phải là rò rỉ. Dấu hiệu của rò rỉ là **live set tăng dần**, tức lượng heap còn lại sau mỗi lần dọn Old ngày một cao. Xem metric `jvm.gc.live.data.size` trong nhiều ngày, hoặc mức heap sau GC trong log GC.

#### Bước 2: so sánh histogram

Đây là cách nhanh và rẻ hơn heap dump. **Histogram** liệt kê mỗi class có bao nhiêu object. Chụp hai lần, cách nhau vài giờ, rồi so sánh:

```bash
jcmd <pid> GC.class_histogram > histo-0900.txt
# ... 3 giờ sau
jcmd <pid> GC.class_histogram > histo-1200.txt
```

Lệnh này buộc JVM chạy Full GC (để chỉ đếm object còn sống). Nếu heap lớn, hãy chạy trên một instance đã được rút khỏi load balancer. Class nào có số object tăng đều là manh mối. Ở ShopNow, số object `OrderDraft` tăng từ 120.000 lên 410.000.

#### Bước 3: lấy heap dump và tìm GC root

Histogram cho biết **cái gì** đang tăng. Heap dump cho biết **ai đang giữ** nó. Lấy dump trên instance đã ngừng nhận request:

```bash
jcmd <pid> GC.heap_dump /dumps/order-$(date +%s).hprof
```

Trong Eclipse MAT:

1. **Leak Suspects** report: gợi ý object có retained size bất thường.
2. **Dominator tree**: sắp theo retained size, mở object lớn nhất.
3. **Path to GC Roots** (loại trừ weak/soft reference): xem chuỗi tham chiếu từ GC root tới các `OrderDraft`.

Chuỗi tham chiếu tìm được là:

1. field `static` tên `DraftAutosaveScheduler.pending`;
2. trỏ tới một `ConcurrentHashMap`;
3. map này giữ các `OrderDraft`.

**Nguyên nhân:** map lưu các bản nháp đơn hàng để tự động lưu mỗi phút, nhưng chỉ xoá bản nháp khi người dùng **đặt hàng thành công**. Người nào bỏ giỏ hàng giữa chừng thì bản nháp nằm lại mãi.

Các nguồn leak phổ biến trong service Java:

- Map/cache tĩnh không giới hạn kích thước, không hết hạn.
- `ThreadLocal` trong thread pool không được `remove()`.
- Listener, callback đăng ký mà không huỷ đăng ký.
- Session/persistence context của Hibernate giữ mọi entity trong một batch dài.
- Class loader leak khi redeploy nóng (metaspace tăng, xem bài bộ nhớ JVM).

Cách sửa của ShopNow: thay map bằng Caffeine cache với `expireAfterWrite(Duration.ofHours(24))` và `maximumSize`, đồng thời xoá bản nháp khi phiên hết hạn.

### 4.3 Runbook p99 tăng đột biến theo chu kỳ

Gai độ trễ xuất hiện **đều đặn** là một manh mối mạnh: có thứ gì đó **chạy theo định kỳ**. Kiểm tra các nghi phạm theo thứ tự sau.

#### Bước 1: GC và safepoint

Bật log safepoint cùng với log GC:

```bash
-Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m
```

Lấy thời điểm xảy ra gai (từ metric hoặc trace) rồi đối chiếu với log. Giả sử gặp một dòng safepoint như sau (đã ngắt dòng cho dễ đọc):

```text
[3605.112s][info][safepoint] Safepoint "G1CollectForAllocation", Time since last: 59871234567 ns,
  Reaching safepoint: 412345678 ns, At safepoint: 14123456 ns, Total: 426469134 ns
```

| Phần trong log | Giá trị (đơn vị nano giây) | Nghĩa là |
|---|---|---|
| `At safepoint` | khoảng 14 ms | GC thật sự chỉ làm việc 14 ms |
| `Reaching safepoint` | khoảng 412 ms | **Phải chờ 412 ms** cho mọi thread dừng lại |

Một dòng như vậy nghĩa là có thread chạy một đoạn dài không qua điểm kiểm tra nào. JFR (sự kiện `jdk.SafepointBegin` cùng với mẫu stack) giúp tìm ra thread đó.

#### Bước 2: CPU bị bóp

Ở ShopNow, cả safepoint lẫn GC đều ngắn, nên không phải bước 1. Manh mối nằm ở metric của container:

```text
rate(container_cpu_cfs_throttled_periods_total[1m])
  / rate(container_cpu_cfs_periods_total[1m])
```

Công thức này cho **tỉ lệ số chu kỳ bị bóp CPU**. Ở ShopNow, tỉ lệ này tăng vọt đúng mỗi 60 giây. Ghép các mảnh lại:

1. Một job `@Scheduled(fixedRate = 60_000)` tính lại bảng xếp hạng sản phẩm mỗi 60 giây, dùng `parallelStream()`.
2. Cờ `-XX:ActiveProcessorCount=8` bị đặt nhầm, nên JVM tưởng mình có 8 CPU, và job chạy trên 8 thread cùng lúc (common pool cộng thread gọi).
3. Trong khi đó `limits.cpu` thật chỉ là 2.
4. Job dùng hết hạn mức CPU ngay trong vài chục ms đầu của mỗi chu kỳ 100 ms.
5. Kernel dừng **mọi thread**, kể cả những thread đang xử lý đặt hàng.

#### Bước 3: các nghi phạm định kỳ khác

| Nghi phạm | Cách kiểm tra |
|---|---|
| Job `@Scheduled`, cron trong service | Đối chiếu thời điểm với log của job |
| Cache hết hạn đồng loạt (TTL giống nhau) | Metric miss rate của cache có gai cùng chu kỳ |
| Connection pool thay connection (`maxLifetime`) | Log HikariCP, metric connection tạo mới |
| Log rotation, ghi disk đồng bộ | I/O wait của node |
| Health check nặng | Log truy cập endpoint health |

**Cách sửa ở ShopNow:**

1. Bỏ cờ `ActiveProcessorCount` đặt nhầm.
2. Cho job xếp hạng chạy trên một executor riêng chỉ có 1 thread.
3. Về lâu dài, tách job sang một deployment riêng có tài nguyên riêng.

### 4.4 Bật JFR liên tục và lấy bản ghi khi có sự cố

Cả ba runbook trên đều bắt đầu **sau khi** đã phát hiện sự cố. Nhưng với một sự cố ngắn, như gai kéo dài 2 phút lúc 3 giờ sáng, tới lúc kỹ sư vào xem thì mọi thứ đã bình thường trở lại. Giải pháp là để JFR **chạy liên tục**, luôn giữ sẵn dữ liệu của vài giờ gần nhất:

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

Bốn điểm quyết định:

**1. `maxage=6h, maxsize=1g`.** Đủ dài để bao được khoảng từ lúc sự cố xảy ra tới lúc có người xử lý, mà vẫn đủ nhỏ để không đầy đĩa. Thư mục `/recordings` nên là một volume vẫn còn sau khi container khởi động lại.

**2. `dumponexit=true`** ghi bản ghi ra file khi JVM tắt bình thường. Khi bị giết đột ngột (như OOMKilled), JVM không kịp ghi. Lúc đó thứ có thể còn lại là các chunk tạm trên đĩa, nếu thư mục chứa chúng nằm trên volume còn giữ lại.

**3. Phân tích bằng JDK Mission Control** (JMC). Mở file `.jfr`, các trang "Automated Analysis", "Method Profiling", "Memory", "Lock Instances" trả lời được phần lớn câu hỏi trong ba runbook, mà không cần đụng vào service nữa.

**4. Cẩn thận với dữ liệu trong bản ghi.** JFR ghi tên class, method, đường dẫn file, và có thể cả tham số dòng lệnh cùng **biến môi trường** (sự kiện `jdk.InitialEnvironmentVariable`), trong đó có thể có mật khẩu hay khoá bí mật. Hãy kiểm tra trước khi gửi file ra ngoài đội, hoặc tắt các sự kiện này trong một file cấu hình riêng.

### 4.5 Bảo vệ các endpoint chẩn đoán của Actuator

Như đã nói ở mục 3.6, endpoint chẩn đoán để lộ ra ngoài là rất nguy hiểm. Cấu hình dưới đây đưa các endpoint quản trị sang một cổng riêng, chỉ mở những gì giám sát cần, và **không mở** `heapdump`:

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

Bốn điểm quyết định:

**1. Dùng cổng 8081 riêng.** Cổng 8080 phục vụ người dùng; còn cổng 8081 được giới hạn bằng NetworkPolicy của Kubernetes, chỉ cho Prometheus và mạng quản trị gọi tới. Đổi cổng **chưa đủ** bảo vệ, phải có phần giới hạn mạng này.

**2. Không mở `heapdump` qua HTTP.** Khi cần heap dump, dùng `jcmd` ngay trong pod (mục 4.2), nơi đã có phân quyền của cụm. Nếu bắt buộc phải mở, đặt nó sau Spring Security với vai trò quản trị, và ghi log mỗi lần có người gọi.

**3. `threaddump`** ít nhạy cảm hơn, nhưng vẫn lộ cấu trúc bên trong ứng dụng, và đôi khi lộ cả thông tin nằm trong tên thread. Chỉ mở ở cổng quản trị.

**4. Kiểm chứng bằng test:** gọi `GET /actuator/heapdump` ở cả cổng ứng dụng lẫn cổng quản trị đều phải nhận 404. Thêm một bước quét endpoint tự động trong pipeline để phát hiện nếu ai đó lỡ cấu hình `include: "*"`.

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
- **Cách phát hiện:** biên bản sau sự cố không có dữ liệu nào ngoài biểu đồ.
- **Cách sửa:** ghi vào runbook rằng trước khi khởi động lại phải lấy **ba thread dump** (chỉ mất vài giây) và một histogram. Nếu nghi rò rỉ và điều kiện cho phép, hãy rút pod khỏi load balancer (bỏ label mà Service dùng để chọn pod) để giữ nó lại điều tra, trong khi các pod khác phục vụ.

### 5.2 Heap dump trên instance đang phục vụ traffic

- **Triệu chứng:** lấy heap dump làm service dừng vài chục giây, health check thất bại, pod bị giết giữa chừng, disk đầy.
- **Nguyên nhân:** heap dump dừng ứng dụng và ghi file cỡ heap.
- **Cách phát hiện:** thời điểm pod bị khởi động lại trùng với lúc lấy dump.
- **Cách sửa:** rút instance khỏi luồng request trước; kiểm tra còn đủ dung lượng đĩa; và chú ý `livenessProbe`, vì nó có thể khiến pod bị khởi động lại ngay giữa lúc đang ghi dump, kể cả khi pod không còn nhận request.

:::pitfall Heap dump là dữ liệu nhạy cảm
Heap dump chứa dữ liệu khách hàng, token và mật khẩu đang nằm trong bộ nhớ. Không tải về máy cá nhân, không đính kèm vào ticket công khai. Lưu ở nơi có kiểm soát truy cập và xoá sau khi điều tra xong.
:::

### 5.3 Kết luận từ một thread dump

- **Triệu chứng:** "sửa" một đoạn code vô tội vì nó xuất hiện trong dump.
- **Nguyên nhân:** một dump chỉ là khoảnh khắc; thread có thể tình cờ đi qua đó.
- **Cách phát hiện:** kết luận chỉ dựa trên một file dump.
- **Cách sửa:** lấy nhiều dump cách nhau vài giây, hoặc dùng profiler để biết thời gian phân bố ra sao.

### 5.4 Image không có công cụ

- **Triệu chứng:** `jcmd: command not found` trong pod; hoặc attach thất bại.
- **Nguyên nhân:** image chỉ có JRE hoặc distroless; attach API cần cùng user và cùng thư mục tạm với tiến trình Java.
- **Cách phát hiện:** diễn tập runbook trên staging **trước khi** có sự cố thật.
- **Cách sửa:** chuẩn bị sẵn một trong các phương án: image có `jcmd`; hoặc `kubectl debug` để gắn một container tạm có JDK, chia sẻ process namespace với ứng dụng; hoặc công cụ nhỏ như `jattach`, gửi được các lệnh kiểu `jcmd` mà không cần JDK. Ngoài ra, luôn bật sẵn các cờ ở mục 7.1 để vẫn có dữ liệu khi không vào được pod.

### 5.5 Tin vào profiler có safepoint bias

- **Triệu chứng:** profiler chỉ ra một hàm, tối ưu xong CPU không giảm.
- **Nguyên nhân:** profiler cũ dựa trên safepoint không thấy vòng lặp nóng giữa các safepoint.
- **Cách phát hiện:** kiểm tra công cụ đang dùng lấy mẫu bằng cách nào; kết quả của nó không khớp với những gì thread dump cho thấy.
- **Cách sửa:** dùng async-profiler hoặc JFR, và đối chiếu với thread dump.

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

**Dùng APM (trace) hay công cụ JVM?** Hai loại trả lời hai câu hỏi khác nhau:

| Loại | Trả lời |
|---|---|
| APM, trace phân tán (OpenTelemetry, Datadog) | Request chậm ở **service nào**, bước nào (span nào)? |
| Công cụ JVM | **Bên trong** JVM đang xảy ra chuyện gì? |

Trình tự hợp lý: dùng trace để khoanh vùng service trước. Khi thấy thời gian nằm **bên trong** service, không thuộc lời gọi nào ra ngoài, mới chuyển sang công cụ JVM.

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

Cách dùng khi có sự cố: JFR đang ghi liên tục và giữ khoảng 6 giờ gần nhất (trong giới hạn dung lượng). Chạy `jcmd <pid> JFR.dump filename=/diag/incident.jfr` để lưu khoảng đó thành file.

Có một điều kiện không được quên: `/diag` phải là volume **còn lại sau khi pod khởi động lại**, nếu không heap dump ghi lúc hết bộ nhớ sẽ mất theo pod.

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

Ba bài học:

1. Loại trừ GC bằng **số liệu**, không bằng giả định.
2. Việc bị bóp CPU khó thấy từ trong JVM; phải nhìn từ phía container.
3. Bản ghi JFR liên tục cho phép xem lại đúng thời điểm sự cố mà không cần tái hiện.

Post-mortem nên ghi rõ: dữ liệu nào đã giúp tìm nguyên nhân, dữ liệu nào lẽ ra cần mà không có, và runbook cần bổ sung gì.

## 8. Góc phỏng vấn

Ở cấp Senior+, người phỏng vấn đưa ra một sự cố và nghe **quy trình** của bạn: thu gì, theo thứ tự nào, loại trừ ra sao.

:::interview "Service Java bị CPU 100% trên production. Bạn làm gì?"
**Trả lời theo các bước:**

1. Giảm ảnh hưởng (thêm instance, rút pod lỗi khỏi luồng request) nhưng **chưa khởi động lại ngay**.
2. Dùng `top -H` tìm thread ngốn CPU, rồi tìm theo `nid` trong 2–3 thread dump (JDK 17 in `nid` ở hệ 16, JDK 21 in số thập phân).
3. Nếu đó là thread GC thì điều tra theo hướng bộ nhớ.
4. Chạy async-profiler hoặc JFR 30–60 giây để có flame graph.
5. Sửa nguyên nhân (regex, vòng lặp, serialize dữ liệu lớn), thêm test và metric.

**Câu trả lời bị trừ điểm:** chỉ nói "xem log" hoặc "tăng CPU".
:::

:::interview "p99 tăng theo chu kỳ nhưng GC pause ngắn. Bạn nghi gì?"
**Nêu từng nghi phạm kèm cách loại trừ:**

- Time to safepoint: xem `Reaching safepoint` trong log safepoint.
- Container bị bóp CPU: xem metric CFS.
- Job chạy định kỳ, cache hết hạn cùng lúc, connection pool thay kết nối.

**Điều cần nhấn mạnh:** đặt các nguồn dữ liệu lên cùng một trục thời gian để đối chiếu.

**Điểm cộng:** giải thích vì sao việc bị bóp CPU khó thấy từ bên trong JVM.
:::

Câu nối tiếp hay gặp: "Retained size khác shallow size thế nào?", "Vì sao không nên dùng `jmap -histo:live` lúc cao điểm?", "Làm sao điều tra khi pod đã chết?".

## Key takeaways

- Thu bằng chứng trước khi restart: ít nhất 2–3 thread dump; rút instance khỏi traffic nếu cần điều tra sâu.
- CPU 100%: `top -H` rồi tìm `nid` trong thread dump (JDK 17 dạng hex, JDK 21 thập phân), xác nhận bằng profiler.
- Leak là live set tăng dần; so histogram, rồi heap dump và path to GC roots trong MAT.
- GC log không thấy time-to-safepoint và CPU throttling; bật log safepoint và theo dõi metric CFS.
- Bật sẵn GC log, JFR liên tục và heap dump khi OOM vào volume tồn tại sau khi pod chết.
- Heap dump dừng ứng dụng và chứa dữ liệu nhạy cảm; xử lý cẩn thận.
