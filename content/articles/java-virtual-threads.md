---
id: art-java-virtual-threads
slug: java-virtual-threads
title: "Virtual thread trong Java 21: cơ chế, pinning và vận hành production"
summary: "Virtual thread là gì, giải quyết vấn đề gì của mô hình thread-per-request, cơ chế mount/unmount, bẫy pinning và connection pool, cách bật an toàn trong Spring Boot."
topic: java
subtopic: "Concurrency/JMM"
level: expert
readTimeMin: 40
tags: [virtual-threads, loom, concurrency, pinning, spring-boot, jfr]
updatedAt: 2026-11-27
relatedQuestions: [q-java-06, q-java-25]
relatedArticles: [jvm-gc-g1-vs-zgc, java-concurrency-toolkit]
---

Virtual thread là một trong những tính năng đáng chú ý nhất của Java 21. Nhờ nó, một ứng dụng Java phục vụ được rất nhiều request cùng lúc mà code vẫn viết tuần tự như quen thuộc. Tuy vậy, nó **không làm code chạy nhanh hơn**, và bật sai cách có thể làm service treo hoặc làm database quá tải. Ở mức Senior, bạn cần hiểu nó giải quyết vấn đề gì, bên trong chạy ra sao, và sau khi bật thì điểm nghẽn sẽ chuyển tới đâu.

## 1. Tổng quan: virtual thread là gì và tại sao cần

Mục này trả lời bốn câu hỏi trước khi đi vào chi tiết: virtual thread giải quyết vấn đề gì, nó là gì, dùng vào đâu, và vì sao chọn nó thay vì các cách khác.

### 1.1 Vấn đề cần giải quyết

Xét API đặt hàng của **ShopNow**, một sàn thương mại điện tử viết bằng Spring Boot. Mỗi request đặt hàng làm ba việc:

1. Gọi inventory service để kiểm tra tồn kho.
2. Gọi payment service để trừ tiền.
3. Ghi đơn hàng vào PostgreSQL.

Cả request mất khoảng **100 ms**, nhưng CPU chỉ thật sự làm việc khoảng 10 ms. **90 ms còn lại là chờ** mạng và database trả lời.

Mặc định, Spring Boot chạy trên Tomcat theo mô hình **mỗi request một thread**, và Tomcat có tối đa 200 thread. Trong 90 ms chờ đợi, thread vẫn bị giữ, không làm được việc gì khác. Từ đó tính ra trần xử lý:

- Mỗi request giữ một thread trong 0,1 giây.
- Vậy mỗi thread xử lý tối đa 10 request mỗi giây.
- Với 200 thread, cả server tối đa **2.000 request/giây**.

**Ngày flash sale**, lượng truy cập lên 5.000 request/giây. Chuyện diễn ra theo một vòng xoáy:

1. Cả 200 thread đều đang bận "chờ", request mới phải xếp hàng.
2. Thời gian phản hồi tăng từ 100 ms lên vài giây.
3. Client hết thời gian chờ và người dùng bấm lại, khiến tải càng tăng.

Điều trớ trêu là lúc đó **CPU của server chỉ dùng khoảng 20%**. Server không thiếu sức tính toán, nó thiếu thread.

**Tăng lên 5.000 thread có được không?** Đó không phải lời giải. Mỗi thread của hệ điều hành được giữ chỗ một vùng stack (thường khoảng 1 MB), tạo ra tốn kém, và việc hệ điều hành chuyển qua lại giữa hàng nghìn thread cũng rất tốn.

### 1.2 Virtual thread là gì

**Virtual thread** là một thread "nhẹ" do **JVM quản lý**, thay vì do hệ điều hành quản lý.

Điểm đặc biệt nằm ở lúc phải chờ (chờ mạng, chờ database, chờ khoá):

1. JVM tạm cất virtual thread đang chờ sang một bên.
2. Thread thật của hệ điều hành bên dưới được dùng để chạy một virtual thread khác.
3. Khi dữ liệu về, virtual thread ban đầu được chạy tiếp, đúng từ chỗ đã dừng.

**Một hình ảnh để dễ nhớ** là hai cách tổ chức phục vụ trong nhà hàng:

| | Cách cũ (platform thread) | Cách mới (virtual thread) |
|---|---|---|
| Phân công | Mỗi bàn có một nhân viên riêng | Vài nhân viên phục vụ rất nhiều bàn |
| Sau khi gửi món xuống bếp | Nhân viên **đứng chờ** món chín | Nhân viên **đi phục vụ bàn khác** |
| Khi món chín | Chính nhân viên đó mang ra | Nhân viên nào rảnh thì mang ra |
| Phục vụ 200 bàn cần | 200 nhân viên, phần lớn thời gian đứng chờ | Chỉ vài nhân viên |

Số nhân viên tương ứng với số thread thật (ít), còn số bàn tương ứng với số việc đang dở dang (rất nhiều). Hình ảnh này cũng chỉ ra giới hạn: nếu việc cần làm là **nấu ăn** (tính toán tốn CPU), nhân viên không thể "chờ hộ" được, và virtual thread không giúp gì.

Sơ đồ dưới cho thấy vị trí của virtual thread trong một ứng dụng:

```text
  Code của bạn (Controller, Service, Repository) - viết tuần tự như cũ
                         |
  Hàng nghìn virtual thread (JVM quản lý, nằm trong heap)
                         |
  Scheduler của JVM: gán virtual thread lên vài thread thật
                         |
  Vài thread của hệ điều hành (mặc định bằng số CPU)
                         |
                        CPU
```

Virtual thread có chính thức từ **Java 21** (JEP 444), là kết quả của dự án Project Loom.

### 1.3 Dùng để làm gì

- **Service REST hoặc gRPC có nhiều I/O**, gọi database, service khác, Redis. Phần lớn service backend thuộc loại này.
- **Gọi nhiều nguồn song song**, ví dụ lấy giá của 50 sản phẩm trong giỏ hàng cùng lúc, mỗi lời gọi một virtual thread.
- **Consumer xử lý message** (Kafka, RabbitMQ) mà mỗi message cần gọi HTTP hoặc database.
- **Viết lại code bất đồng bộ phức tạp:** một chuỗi `CompletableFuture` lồng nhau có thể thành code tuần tự dễ đọc.
- **Batch job gọi API bên ngoài**, ví dụ gửi 100.000 thông báo, mỗi lần đều phải chờ API trả lời.

### 1.4 Vì sao chọn virtual thread (và khi nào không)

Trước Java 21, có hai cách chính để chịu được nhiều request đồng thời:

| Cách | Ưu điểm | Nhược điểm | Phù hợp khi |
|---|---|---|---|
| Thread pool truyền thống (tăng số thread) | Code đơn giản, dễ debug | Mỗi thread tốn ~1 MB stack, giới hạn vài nghìn thread | Tải vừa phải |
| Lập trình reactive (WebFlux, Netty) | Throughput rất cao với ít thread | Code khó đọc, stack trace khó hiểu, cả đội phải học lại | Đội đã thạo reactive |
| **Virtual thread** | Throughput cao, **code tuần tự như cũ**, debug dễ | Có bẫy pinning, điểm nghẽn dời xuống database | Phần lớn service I/O trên Java 21+ |

Virtual thread không cho throughput cao hơn reactive. Lợi thế của nó là **giữ được sự đơn giản** của code blocking mà vẫn đạt mức throughput tương đương.

**Khi nào không nên dùng:**

- Công việc **nặng CPU** (xử lý ảnh, mã hoá hàng loạt, tính toán): không có gì để chờ nên không có lợi.
- Codebase chạy trên **Java 21–23** có nhiều khối đồng bộ hoá (`synchronized`) bao quanh lời gọi mạng: có nguy cơ treo service (mục 5.1, 5.2) nếu chưa sửa.
- Đường xử lý gọi nhiều **code native** (thư viện C qua JNI).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Concurrency toolkit](java-concurrency-toolkit) và [Java Memory Model](java-memory-model).

- **Mục 2**: các thuật ngữ cần biết (carrier, mount, pinning...).
- **Mục 3**: bên trong virtual thread hoạt động thế nào và vì sao có thao tác "chặn" được, có thao tác không.
- **Mục 4**: cách dùng trong code và trong Spring Boot, áp vào API đặt hàng của ShopNow.
- **Mục 5–6**: các bẫy gây sự cố thật và khi nào không nên dùng.
- **Mục 7–8**: vận hành production và cách trả lời phỏng vấn.

Đọc xong, bạn có thể quyết định một service có nên chuyển sang virtual thread không, bật nó an toàn, và chẩn đoán khi service bị treo.

## 2. Khái niệm nền và thuật ngữ

Phần cơ chế ở mục 3 dùng nhiều thuật ngữ mới. Bảng dưới đây định nghĩa trước để bạn không phải đoán nghĩa.

| Thuật ngữ | Giải thích | Ví dụ trong ShopNow |
|---|---|---|
| **Platform thread** | Thread Java truyền thống, ánh xạ 1:1 với một thread của hệ điều hành | 200 thread của Tomcat trước khi bật virtual thread |
| **Virtual thread** | Thread do JVM quản lý, nhiều virtual thread dùng chung vài platform thread | Mỗi request đặt hàng chạy trên một virtual thread |
| **Carrier thread** | Platform thread đang "chở" (chạy) một virtual thread | Máy 4 CPU có 4 carrier |
| **Scheduler** | Bộ phận của JVM quyết định virtual thread nào chạy trên carrier nào | Một `ForkJoinPool` riêng của JDK |
| **Mount / Unmount** | Gắn virtual thread lên carrier để chạy / gỡ ra khi nó phải chờ | Gỡ ra khi chờ payment service trả lời |
| **Continuation** | Cấu trúc lưu lại "đang chạy tới đâu" để tạm dừng và chạy tiếp | Lưu vị trí ngay sau lời gọi HTTP |
| **Pinning** | Virtual thread **không gỡ ra được** khỏi carrier khi chờ, làm carrier bị chặn theo | Chờ HTTP bên trong khối `synchronized` trên Java 21 |
| **Blocking I/O** | Lời gọi dừng lại chờ kết quả (đọc socket, truy vấn DB) | `paymentClient.charge()` chờ 60 ms |
| **Thread-per-request** | Mô hình mỗi request được xử lý trọn vẹn trên một thread | Mô hình mặc định của Spring MVC |
| **Backpressure** | Cơ chế giới hạn tải để thành phần phía sau không bị quá tải | Chỉ cho 50 request cùng lúc gọi inventory |
| **Connection pool** | Tập kết nối database dùng chung, có giới hạn số lượng | HikariCP với 20 kết nối |

**Mô hình tư duy:** coi virtual thread là một **công việc đang làm dở**, còn carrier là **người làm**. Một người làm có thể xoay vòng qua hàng nghìn công việc, miễn là các công việc đó thường xuyên phải chờ.

Phần lớn vấn đề khi dùng virtual thread nằm ở hai câu hỏi:

1. Có lúc nào công việc đang chờ mà **không chịu rời** người làm không? Đó là **pinning**.
2. Khi hàng nghìn công việc cùng chạy, **tài nguyên dùng chung** (database, service khác) có chịu nổi không?

**Little's Law** (định luật Little) là công thức đứng sau phép tính ở mục 1.1:

```text
Số request đang xử lý đồng thời = Throughput × Thời gian xử lý mỗi request

=> Throughput tối đa = Số thread / Thời gian xử lý
   200 thread / 0,1 giây = 2.000 request/giây
```

Virtual thread gỡ bỏ giới hạn "số thread". Throughput khi đó bị giới hạn bởi thứ khác: CPU, số kết nối database, sức chịu của service phía sau.

## 3. Cơ chế hoạt động

Hiểu cơ chế giúp bạn trả lời câu hỏi quan trọng nhất khi vận hành: thao tác nào "chờ" mà vẫn nhả carrier, thao tác nào thì không.

### 3.1 Scheduler và carrier thread

**Scheduler** là bộ phận quyết định virtual thread nào được chạy. JDK dùng một `ForkJoinPool` riêng cho việc này, **không phải** `ForkJoinPool.commonPool()`. Các thread trong pool đó chính là **carrier**.

**Có bao nhiêu carrier?** Mặc định bằng số CPU mà JVM nhìn thấy. Trong container, con số này lấy theo giới hạn CPU được cấp: pod Kubernetes đặt `limits.cpu: 2` thì chỉ có **2 carrier**. Con số nhỏ như vậy rất quan trọng ở mục 5.2.

Bạn có thể chỉnh bằng system property, nhưng hiếm khi cần:

| System property | Mặc định | Ý nghĩa |
|---|---|---|
| `jdk.virtualThreadScheduler.parallelism` | Số CPU | Số carrier chạy đồng thời |
| `jdk.virtualThreadScheduler.maxPoolSize` | `max(parallelism, 256)` | Số carrier tối đa khi scheduler phải tạo thêm để bù (mục 3.3) |

Ngoài ra, virtual thread luôn là **daemon thread** (không giữ JVM sống) và có độ ưu tiên cố định; gọi lệnh đổi daemon hay priority không có tác dụng.

#### Một virtual thread gồm những gì

Nhìn từ code Java, virtual thread vẫn là một object `Thread` bình thường: `Thread.currentThread()` trả về chính virtual thread, không phải carrier. Bên trong nó có một **continuation**, đối tượng lưu trạng thái đang thực thi (các **frame**, tức thông tin của những method đang gọi dở) để dừng lại rồi chạy tiếp.

Tạo một virtual thread chỉ là tạo vài object nhỏ trên heap, không phải nhờ hệ điều hành tạo thread. Vì vậy tạo tới hàng triệu cái là làm được. So sánh nhanh:

| | Platform thread | Virtual thread |
|---|---|---|
| Ứng với | Một thread của hệ điều hành | Các object trên heap, chạy nhờ carrier |
| Stack | Vùng nhớ riêng, được giữ chỗ trước (thường 1 MB) | Frame lưu trên heap, lớn nhỏ theo nhu cầu thực |
| Chi phí tạo | Cao, phải nhờ hệ điều hành | Rất thấp |
| Ai lập lịch | Hệ điều hành, chia theo khoảng thời gian | Scheduler của JDK, chuyển đổi khi thread phải chờ |
| Số lượng thực tế | Hàng nghìn | Hàng triệu |

Scheduler dùng cách **work-stealing** (bài Concurrency toolkit, mục ForkJoinPool), với hàng đợi theo thứ tự vào trước ra trước. Virtual thread vừa được đánh thức được xếp vào hàng đợi của một carrier; carrier đang rảnh có thể lấy việc từ hàng đợi của carrier khác.

#### Lưu ý với `ThreadLocal`

`ThreadLocal` vẫn chạy đúng: mỗi virtual thread có giá trị riêng. Vấn đề là số lượng. Nhiều người có thói quen dùng `ThreadLocal` để mỗi thread giữ sẵn một object tạo ra tốn kém (bộ đệm lớn, `SimpleDateFormat`). Với pool 200 thread, chỉ có 200 bản, nên hợp lý. Với một triệu virtual thread, đó là một triệu object, mỗi cái hầu như không được dùng lại, và bộ nhớ phình lên rất nhanh.

### 3.2 Vòng đời của một lần chờ I/O

Hai thuật ngữ dùng trong mục này: **mount** là gắn virtual thread lên một carrier để nó chạy; **unmount** là gỡ nó ra.

Xét request đặt hàng chạy trên virtual thread tên VT-7, đang gọi payment service:

1. VT-7 đang mount trên Carrier-2: các frame của nó nằm trên stack của Carrier-2.
2. VT-7 đọc phản hồi từ socket. Bên dưới, JDK đã để socket ở chế độ **non-blocking** (đọc không có dữ liệu thì trả về ngay thay vì đứng chờ). Vì chưa có dữ liệu, JDK đăng ký socket với **poller** (dùng epoll trên Linux, kqueue trên macOS) để được báo khi dữ liệu tới.
3. VT-7 tạm ngừng (park). JVM **chép các frame của VT-7 từ stack của carrier lên heap** và lưu trong continuation. VT-7 được unmount. Carrier-2 rảnh, lấy một virtual thread khác trong hàng đợi ra chạy.
4. Sau 60 ms, payment service trả lời. Poller nhận được tín hiệu, đánh thức VT-7 và đưa nó vào hàng đợi của scheduler.
5. Carrier nào rảnh (có thể là Carrier-4) mount VT-7 và đưa frame từ heap trở lại stack. VT-7 chạy tiếp ngay sau dòng đọc socket.

Code của bạn hoàn toàn không biết rằng nó vừa được một carrier khác chạy tiếp.

```text
Carrier-2:  [VT-7 chạy] -> VT-7 chờ socket -> [VT-12 chạy] -> [VT-3 chạy] ...
                              |
                     frame VT-7 được chép lên heap
                              |
Poller:          ... 60 ms sau: dữ liệu về, đánh thức VT-7
                              |
Carrier-4:                               [VT-7 chạy tiếp từ chỗ cũ]
```

Hai chi tiết đáng biết:

- **Chép dần (lazy copying):** khi chạy tiếp, JVM không cần chép lại toàn bộ ngay. Nó chép vài frame trên cùng trước; các frame sâu hơn được chép khi chương trình trở về tới đó. Nhờ vậy, chuỗi gọi sâu 200 tầng không bị chép cả 200 frame mỗi lần.
- **Stack nằm trên heap:** 100.000 virtual thread đang chờ nghĩa là 100.000 nhóm frame trên heap. Mỗi nhóm thường nhỏ, nhưng GC vẫn phải quản lý chúng.

### 3.3 Thao tác nào nhả carrier, thao tác nào không

Không phải thao tác chờ nào cũng cho phép unmount. Đây là bảng quan trọng nhất của bài, áp dụng cho **JDK 21–23**:

| Thao tác | Hành vi | Đánh giá |
|---|---|---|
| Khoá của `java.util.concurrent` (`ReentrantLock`, `Semaphore`, `BlockingQueue`) | Unmount | Tốt |
| `Thread.sleep`, chờ `Future` hoặc `CompletableFuture` | Unmount | Tốt |
| Socket I/O, `HttpClient` của JDK, JDBC driver viết thuần Java | Unmount, nhờ poller | Tốt |
| Đọc, ghi file | Giữ carrier, scheduler **tạo thêm carrier tạm** để bù | Chấp nhận được |
| `Object.wait()` | Giữ carrier, có bù | Chấp nhận được |
| Chờ bên trong khối `synchronized` | **Pinning**, không được bù | Nguy hiểm |
| Chờ trong lúc đang chạy code native (JNI) | **Pinning**, không được bù | Nguy hiểm |

Có ba mức cần phân biệt:

1. **Unmount:** carrier được tự do ngay. Đây là trường hợp lý tưởng.
2. **Giữ carrier nhưng có bù:** scheduler tạm tạo thêm carrier (không vượt quá `maxPoolSize`), để số carrier làm việc không bị giảm.
3. **Pinning:** virtual thread bị **ghim** vào carrier và không có bù. Mỗi virtual thread bị ghim làm mất hẳn một carrier suốt thời gian nó chờ.

### 3.4 Vì sao `synchronized` gây pinning, và JDK 24 đã sửa

**Nguyên nhân.** Trong HotSpot tới JDK 23, khoá của `synchronized` (gọi là **monitor**) được ghi nhận thuộc về **thread của hệ điều hành** đang chạy, tức carrier. Giả sử một virtual thread đang giữ monitor mà rời carrier rồi chạy tiếp trên carrier khác, JVM sẽ ghi nhận sai ai đang giữ khoá. Vì vậy JDK 21 chọn cách an toàn: **không cho unmount** khi đang ở trong `synchronized`.

**Cách sửa.** **JEP 491** (Java 24) thay đổi để monitor gắn với **virtual thread** thay vì carrier. Từ JDK 24, chờ bên trong `synchronized` và gọi `Object.wait()` đều unmount bình thường. Pinning vẫn còn trong vài trường hợp: khi đang chạy code native, và một số tình huống hẹp liên quan tới việc nạp hoặc khởi tạo class.

**Điều này ảnh hưởng gì tới bạn:**

| Phiên bản đang dùng | Việc cần làm |
|---|---|
| **Java 21** | Rà soát mọi chỗ `synchronized` bao quanh I/O trước khi bật virtual thread |
| **Java 25 LTS** | Phần lớn rủi ro pinning đã hết; chủ yếu để ý code native |

**Phát hiện pinning.** JFR (Java Flight Recorder, công cụ ghi lại hoạt động của JVM) có sự kiện **`jdk.VirtualThreadPinned`**. Nó ghi lại những lần một virtual thread bị ghim lâu hơn ngưỡng (mặc định 20 ms), kèm stack trace dẫn tới chỗ gây ra (mục 4.7). JDK 21 còn có thuộc tính `-Djdk.tracePinnedThreads` in stack trace ra console, nhưng thuộc tính này đã bị gỡ từ JDK 24. JFR là cách dùng được trên mọi phiên bản.

### 3.5 Virtual thread làm gì và không làm gì cho hiệu năng

**Nó làm được gì.** Theo định luật Little ở mục 2, muốn đạt 5.000 request/giây khi mỗi request mất 100 ms, hệ thống phải xử lý được **500 request cùng lúc**. Nếu mỗi request giữ một thread thì cần 500 thread; pool 200 platform thread bị chặn ở 2.000 request/giây dù CPU còn rảnh. Virtual thread **bỏ giới hạn về số thread**. Khi đó thông lượng chỉ còn bị giới hạn bởi CPU và các hệ thống phía sau.

**Nó không làm được bốn việc sau:**

**1. Không làm một request nhanh hơn.** Thời gian của mỗi request vẫn bằng thời gian tính cộng thời gian chờ.

**2. Không giúp việc tốn CPU.** Với code chỉ tính toán, số việc chạy song song bị giới hạn bởi số nhân CPU, dù dùng loại thread nào.

**3. Không chia CPU theo khoảng thời gian.** Scheduler hiện tại không tự ngắt một virtual thread đang tính toán để cho cái khác chạy. Một virtual thread chạy vòng lặp tính toán dài sẽ **giữ carrier** cho tới khi nó phải chờ hoặc chạy xong. Với 2 carrier, chỉ cần hai virtual thread như vậy là mọi virtual thread khác phải đứng chờ. Việc tốn CPU nên chạy trên một executor riêng gồm platform thread, có giới hạn.

**4. Không bỏ giới hạn của hệ thống phía sau.** Connection pool có 10 kết nối vẫn chỉ chạy được 10 truy vấn cùng lúc. Khác biệt là giờ đây hàng nghìn virtual thread xếp hàng ở pool, thay vì request xếp hàng ở Tomcat (mục 4.8).

### 3.6 Thread dump khi có hàng triệu thread

Các công cụ thread dump truyền thống như `jstack` và `jcmd <pid> Thread.print` **không liệt kê các virtual thread đang chờ**, mà đó lại là phần lớn. Từ JDK 21 có lệnh ghi ra đầy đủ:

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

File JSON này gom thread theo nhóm quản lý chúng (executor, scheduler, `StructuredTaskScope`) và có stack trace của từng virtual thread.

Khi có hàng trăm nghìn virtual thread, file rất lớn, không thể đọc từng thread. Cách hiệu quả là **đếm những stack trace giống nhau** (ví dụ bằng công cụ `jq`) để biết phần lớn thread đang chờ ở đâu. Chẳng hạn thấy 9.000 virtual thread cùng chờ ở `HikariPool.getConnection` là biết ngay điểm nghẽn, rõ hơn nhiều chỉ số đo.

## 4. Sử dụng trong thực tế

Phần này áp dụng virtual thread vào API đặt hàng của ShopNow, từ cách tạo thread tới cấu hình Spring Boot và giới hạn tải.

### 4.1 Tạo virtual thread

Đoạn code dưới đây cho thấy ba cách tạo virtual thread trong JDK 21. Cách thứ hai được dùng nhiều nhất, và điểm đáng chú ý là nó **không dùng lại** thread, mỗi task một thread mới:

```java
// 1. Tạo trực tiếp, đặt tên để dễ debug (mặc định virtual thread không có tên)
Thread t = Thread.ofVirtual().name("order-", 0).start(() -> placeOrder(cmd));

// 2. Executor: mỗi task một virtual thread mới
try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
    exec.submit(() -> sendConfirmationEmail(orderId));
    exec.submit(() -> pushNotification(orderId));
}   // close() chờ mọi task hoàn tất

// 3. ThreadFactory, cho thư viện nhận factory
ThreadFactory factory = Thread.ofVirtual().name("kafka-handler-", 0).factory();
```

| Cách | Dùng khi |
|---|---|
| `Thread.ofVirtual().start(...)` | Muốn tạo một thread cụ thể, đặt tên để dễ debug |
| `newVirtualThreadPerTaskExecutor()` | Cần gửi nhiều task. Khi ra khỏi khối `try`, `close()` chờ mọi task xong |
| `ThreadFactory` | Một thư viện yêu cầu bạn đưa vào factory |

Mỗi virtual thread rất nhẹ, nên tạo mới cho từng task là đúng cách. Người ta lập pool để **dùng lại một thứ tạo ra tốn kém**; virtual thread không tốn kém nên không cần pool.

### 4.2 Gọi song song khi tính giỏ hàng

Trang giỏ hàng của ShopNow cần giá hiện tại của từng sản phẩm, lấy từ pricing service. Giỏ có 30 sản phẩm, mỗi lời gọi 40 ms, nên gọi lần lượt mất 1,2 giây. Đoạn code dưới đây gọi song song, mỗi sản phẩm một virtual thread. Nếu pricing service trả lời đủ nhanh dưới tải này, tổng thời gian chỉ còn khoảng 40 ms:

```java
public List<PricedItem> priceCart(List<CartItem> items) throws Exception {
    try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
        List<Future<PricedItem>> futures = items.stream()
            .map(item -> exec.submit(() -> pricingClient.price(item)))  // mỗi item một VT
            .toList();
        List<PricedItem> result = new ArrayList<>();
        for (Future<PricedItem> f : futures) {
            result.add(f.get());          // chờ ở đây cũng unmount, không tốn carrier
        }
        return result;
    }
}
```

Code vẫn đọc từ trên xuống như code tuần tự, không có callback hay chuỗi `thenCompose`. Khi có lỗi, `get()` ném `ExecutionException` bọc lỗi gốc, và stack trace của lỗi gốc chỉ đúng vào dòng gọi `pricingClient.price`.

Cần lưu ý: 30 lời gọi cùng lúc cho mỗi giỏ hàng có thể làm pricing service quá tải. Mục 4.4 xử lý việc này.

### 4.3 Bật virtual thread trong Spring Boot

Từ Spring Boot 3.2, chạy trên Java 21+, chỉ cần một thuộc tính:

```yaml
spring:
  threads:
    virtual:
      enabled: true
  main:
    keep-alive: true   # cần cho ứng dụng không có web server, xem giải thích bên dưới
```

Khi bật, Spring Boot dùng virtual thread cho những nơi sau (trong cấu hình tự động):

- thread xử lý request của Tomcat hoặc Jetty;
- executor của `@Async`;
- thread chạy các method `@Scheduled`;
- listener nhận message của một số thư viện messaging.

Controller và service của ShopNow **không cần sửa dòng nào**.

**Vì sao cần `keep-alive`?** Thuộc tính `spring.main.keep-alive=true` dành cho ứng dụng không có web server, ví dụ một worker chỉ chạy `@Scheduled`. Virtual thread luôn là daemon, nên nếu không còn thread nào khác giữ JVM sống, ứng dụng sẽ thoát ngay sau khi khởi động xong.

### 4.4 Giới hạn đồng thời bằng Semaphore

Khi không còn giới hạn 200 thread của Tomcat, ShopNow có thể gửi 5.000 lời gọi cùng lúc sang inventory service. Trong khi đó service này chỉ chịu được khoảng 50 lời gọi đồng thời từ mỗi instance. Cần đặt một giới hạn **có chủ đích**. Đoạn code dưới đây dùng `Semaphore` (bộ đếm giấy phép), kèm thời gian chờ tối đa để khi quá tải thì báo lỗi nhanh:

```java
@Component
public class InventoryClient {
    private final Semaphore permits = new Semaphore(50);   // tối đa 50 lời gọi cùng lúc
    private final RestClient restClient;

    public InventoryClient(RestClient restClient) { this.restClient = restClient; }

    public Stock check(String sku) {
        boolean acquired;
        try {
            acquired = permits.tryAcquire(200, TimeUnit.MILLISECONDS);  // chờ tối đa 200 ms
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ServiceUnavailableException("interrupted");
        }
        if (!acquired) {
            throw new ServiceUnavailableException("inventory quá tải");  // trả 503
        }
        try {
            return restClient.get().uri("/stock/{sku}", sku).retrieve().body(Stock.class);
        } finally {
            permits.release();
        }
    }
}
```

Luồng xử lý trong `check`:

1. Xin một giấy phép, chờ tối đa 200 ms.
2. Không xin được thì báo "quá tải" (trả mã 503).
3. Xin được thì gọi inventory service.
4. Gọi xong, dù thành công hay lỗi, luôn trả giấy phép trong `finally`.

Virtual thread đang chờ giấy phép được unmount, nên hàng nghìn request cùng chờ vẫn không tốn nhiều. Điểm quyết định là **thời gian chờ tối đa**. Không có nó, request chờ vô hạn: thời gian phản hồi của cả hệ thống cứ dài ra, thay vì có lỗi rõ ràng.

### 4.5 Truyền ngữ cảnh: từ ThreadLocal sang ScopedValue

ShopNow lưu request id và user id trong `ThreadLocal` để ghi log và kiểm toán. Cách này vẫn chạy với virtual thread. Java có thêm một cách phù hợp hơn là **`ScopedValue`**: một giá trị không sửa được, chỉ tồn tại trong một **phạm vi** xác định rõ.

```java
// ScopedValue: preview ở Java 21 (JEP 446, cần --enable-preview), chính thức ở Java 25 (JEP 506)
static final ScopedValue<RequestContext> CTX = ScopedValue.newInstance();

// Ở filter đầu vào: gắn ngữ cảnh cho toàn bộ quá trình xử lý request
ScopedValue.where(CTX, new RequestContext(requestId, userId))
           .run(() -> orderService.placeOrder(cmd));

// Ở tầng sâu bên dưới, ví dụ trong AuditService:
RequestContext ctx = CTX.get();
```

Đọc đoạn code: `where(...).run(...)` gắn giá trị cho `CTX` trong suốt thời gian khối `run` chạy. Mọi method được gọi bên trong khối đó, dù sâu bao nhiêu, đều đọc được bằng `CTX.get()`.

So với `ThreadLocal`:

- Không có `set` để ai đó thay đổi giá trị giữa chừng.
- Khi khối `run` kết thúc, giá trị tự hết hiệu lực, không lo rò sang request khác.

**Một điểm dễ hiểu sai:** giá trị **không** tự được truyền sang mọi thread mới. Nó được các task con kế thừa khi bạn tạo chúng bằng structured concurrency (mục 4.6). Task gửi vào một executor thông thường không thấy giá trị này.

### 4.6 Structured concurrency: gọi song song có kỷ luật

Cách viết ở mục 4.2 có một điểm yếu: khi một lời gọi lỗi, các lời gọi còn lại vẫn chạy tiếp, tốn tài nguyên vô ích.

**Structured concurrency** (JEP 453, bản preview từ Java 21) gắn vòng đời của các task con vào một **khối lệnh**: ra khỏi khối là mọi task con đã kết thúc. Ví dụ, trang chi tiết đơn hàng của ShopNow cần đồng thời thông tin khách hàng và lịch sử giao hàng:

```java
// Java 21, cần --enable-preview
OrderDetail detail(long orderId) throws Exception {
    try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
        Subtask<Customer> customer = scope.fork(() -> customerService.find(orderId));
        Subtask<Shipping> shipping = scope.fork(() -> shippingService.track(orderId));

        scope.join()             // chờ cả hai, hoặc dừng sớm khi một cái lỗi
             .throwIfFailed();   // lỗi đầu tiên được ném lại, task còn lại bị huỷ

        return new OrderDetail(customer.get(), shipping.get());
    }   // ra khỏi khối: chắc chắn không còn task con nào chạy
}
```

| Lệnh | Làm gì |
|---|---|
| `fork` | Chạy một task con trong một virtual thread mới |
| `join` | Chờ các task con; chính sách `ShutdownOnFailure` yêu cầu dừng sớm khi có task lỗi |
| `throwIfFailed` | Ném lại lỗi nếu có task thất bại |

Lợi ích: một nhánh lỗi thì nhánh còn lại được huỷ, và `ScopedValue` được task con kế thừa. Việc huỷ dựa trên interrupt, nên code trong task phải phản ứng với interrupt.

**Lưu ý khi dùng:** API này đã thay đổi qua các bản preview (Java 25 dùng `StructuredTaskScope.open()`). Chỉ nên dùng khi bạn chấp nhận phải sửa code khi nâng JDK.

### 4.7 Tìm pinning bằng JFR trên service đang chạy

Tình huống: bật virtual thread trên Java 21 xong, thông lượng của ShopNow không tăng như mong đợi. Để kiểm tra có pinning không, ghi JFR trong 2 phút khi hệ thống đang chịu tải thật, rồi lọc sự kiện pinning:

```bash
jcmd <pid> JFR.start name=pin duration=120s filename=/tmp/pin.jfr settings=profile
# sau 2 phút
jfr print --events jdk.VirtualThreadPinned /tmp/pin.jfr | head -40
```

```text
jdk.VirtualThreadPinned {
  startTime = 10:41:07.318
  duration = 61.2 ms
  eventThread = "" (javaThreadId = 18233, virtual)
  stackTrace = [
    java.lang.VirtualThread.parkOnCarrierThread(boolean, long)
    ...
    sun.nio.ch.NioSocketImpl.read(byte[], int, int)
    ...
    com.shopnow.legacy.TaxClient.quote(Order)                 line: 57
    com.shopnow.legacy.TaxClient.cachedQuote(Order)           line: 31
  ]
}
```

**Cách đọc kết quả:**

1. `duration = 61.2 ms`: virtual thread bị ghim 61 ms.
2. Phía trên của stack là `NioSocketImpl.read`: nó đang **đọc socket**, một việc bình thường được unmount.
3. Đi xuống tới code của ứng dụng: `quote` được gọi bởi `TaxClient.cachedQuote`. Mở code ra thì thấy `cachedQuote` là method `synchronized` (để bảo vệ cache), và bên trong nó gọi `quote`, tức gọi HTTP sang dịch vụ thuế.

Mỗi lần như vậy, một carrier bị mất trong 61 ms.

**Cách sửa trên Java 21:** thay `synchronized` bằng `ReentrantLock` quanh phần cache, và **không giữ khoá trong lúc gọi mạng**:

1. Lấy khoá, đọc cache, nhả khoá.
2. Nếu cache không có thì gọi mạng, lúc này không giữ khoá nào.
3. Lấy khoá lại để ghi kết quả vào cache.

Cách này có thể khiến vài thread cùng gọi mạng cho một khoá chưa có trong cache; nếu điều đó là vấn đề, hãy dùng thư viện cache như Caffeine. Trên JDK 24+, pinning kiểu này không còn, nhưng giữ khoá trong lúc gọi mạng vẫn là thiết kế kém, vì mọi request khác phải chờ khoá đó.

**Nên sửa chỗ nào trước?** Xuất dữ liệu bằng `jfr print --json`, gom sự kiện theo method của ứng dụng và đếm, rồi sửa chỗ xảy ra nhiều nhất trước. Thư viện bên thứ ba (JDBC driver cũ, client cache dùng `synchronized`) cũng có thể gây pinning; nhiều trường hợp chỉ cần nâng phiên bản.

### 4.8 Sau khi bật: nút thắt chuyển xuống connection pool

Trước khi bật virtual thread, giới hạn 200 thread của Tomcat vô tình đóng vai **cái van**: không có quá 200 request cùng đi xuống database. Bật lên thì cái van đó biến mất. 3.000 request đồng thời đều đi tới `orderRepository`, rồi cùng xếp hàng trước HikariCP, trong khi pool chỉ có 20 kết nối.

Triệu chứng: thời gian phản hồi tăng vọt, và log đầy lỗi `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.

Cấu hình cần được chỉnh cho phù hợp với cơ chế mới:

```yaml
spring:
  threads:
    virtual:
      enabled: true
  datasource:
    hikari:
      maximum-pool-size: 20          # vẫn theo khả năng của database, không tăng theo số thread
      connection-timeout: 500        # chờ connection tối đa 500 ms rồi báo lỗi, thay vì 30 s mặc định
```

Bốn quyết định đi kèm:

**1. Không tăng pool để "khớp" với số virtual thread.** Kích thước pool được tính từ khả năng của database (xem bài Connection và pooling), không phải từ số thread của ứng dụng.

**2. Rút ngắn thời gian chờ lấy kết nối.** Khi quá tải, request nhận lỗi nhanh (HTTP 503) để client hoặc load balancer chuyển sang nơi khác hay thử lại sau, thay vì treo 30 giây. Con số 500 ms chỉ là ví dụ; hãy chọn theo thời gian phản hồi mà API đã cam kết (SLA).

**3. Giới hạn số việc đồng thời ngay từ tầng trên** cho những luồng tốn kém: dùng semaphore cho từng loại truy vấn nặng (như mục 4.4), hoặc giới hạn số request đồng thời ở gateway.

**4. Đổi chỉ số theo dõi.** Hãy xem `hikaricp_connections_pending` (số thread đang chờ kết nối) và thời gian chờ `hikaricp_connections_acquire_seconds`. Với virtual thread, hai số này phản ánh tải thật, thay cho số thread bận của Tomcat trước đây.

**Kiểm chứng** bằng load test với cùng tốc độ request, trước và sau khi bật. Nếu hệ thống phía sau còn dư sức, thông lượng phải tăng; số lỗi 503 do hết kết nối phải ở mức chấp nhận được ngay cả ở tải đỉnh dự kiến. Nếu thông lượng không đổi, điểm nghẽn vốn không nằm ở số thread, và virtual thread không phải lời giải cho service đó.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây thường chỉ lộ ra khi hệ thống chịu tải thật. Mỗi bẫy được trình bày theo bốn phần: triệu chứng, nguyên nhân, cách phát hiện và cách sửa.

### 5.1 Pinning do `synchronized` bao quanh I/O (JDK 21–23)

- **Triệu chứng**: sau khi bật virtual thread, throughput không tăng, thậm chí giảm; latency tăng khi tải cao dù CPU thấp.
- **Nguyên nhân**: code (của bạn hoặc thư viện) gọi mạng bên trong khối `synchronized`. Virtual thread bị ghim, mỗi lời gọi chiếm trọn một carrier. Máy 4 CPU chỉ còn xử lý được 4 lời gọi cùng lúc.
- **Cách phát hiện**: JFR event `jdk.VirtualThreadPinned`, hoặc chạy với `-Djdk.tracePinnedThreads=full` trong môi trường test (mục 7.1).
- **Cách sửa**: đổi sang `ReentrantLock` ở những chỗ có I/O; nâng thư viện lên bản đã hỗ trợ virtual thread; hoặc lên JDK 24+.

Ví dụ trong ShopNow: token gọi payment service được làm mới trong một phương thức `synchronized`.

```java
// SAI trên JDK 21: virtual thread bị ghim suốt thời gian gọi HTTP
public synchronized String paymentToken() {
    if (token.isExpired()) {
        token = authClient.fetchToken();   // gọi mạng 50-200 ms trong khi giữ carrier
    }
    return token.value();
}

// ĐÚNG: ReentrantLock cho phép virtual thread unmount khi chờ
private final ReentrantLock lock = new ReentrantLock();

public String paymentToken() {
    lock.lock();
    try {
        if (token.isExpired()) {
            token = authClient.fetchToken();
        }
        return token.value();
    } finally {
        lock.unlock();
    }
}
```

`synchronized` bao quanh phép tính ngắn trong bộ nhớ (tăng bộ đếm, đọc map) không phải vấn đề. Chỉ khi chờ **lâu** bên trong mới gây hại.

### 5.2 Deadlock khi mọi carrier đều bị ghim

- **Triệu chứng:** service **ngừng hẳn** việc xử lý request. Tiến trình vẫn sống, kiểm tra sức khoẻ qua TCP vẫn qua, và CPU gần 0%.
- **Nguyên nhân:** pinning kết hợp với khoá. Một tình huống tương tự đã được Netflix mô tả công khai năm 2024. Kịch bản dưới đây (đã đơn giản hoá) xảy ra trên pod có 4 CPU, tức 4 carrier:

```text
1. VT-B đang chờ lấy khoá L và đứng đầu hàng đợi của L.
   VT-B đã unmount, nên không giữ carrier nào.
2. VT-C, VT-D, VT-E, VT-F: mỗi cái đang ở trong một khối synchronized
   (bị ghim) và cũng chờ khoá L, xếp sau VT-B.
   -> cả 4 carrier đều bị giữ.
3. Thread đang giữ L nhả khoá. VT-B được đánh thức để lấy L,
   nhưng không còn carrier nào để chạy VT-B.
4. C, D, E, F xếp sau B nên không lấy được L, và không nhả carrier.
=> Không ai đi tiếp được: toàn service treo.
```

Điểm mấu chốt là khoá đã được nhả, nhưng thread đến lượt lấy nó lại không có carrier để chạy, còn những thread đang chiếm carrier thì chờ phía sau nó.

- **Cách phát hiện:** lấy thread dump bằng `jcmd` (mục 7.1), tìm dấu hiệu mọi carrier (`ForkJoinPool-1-worker-N`) đều bị chiếm bởi virtual thread đang chờ trong `synchronized`, và chúng cùng chờ một khoá.
- **Cách sửa:** giống 5.1: bỏ `synchronized` quanh các thao tác phải chờ, hoặc nâng lên JDK 24+. Pod càng ít CPU càng dễ gặp lỗi này, nên đừng thử virtual thread trên pod 1 CPU rồi kết luận là "ổn" mà không test đúng cấu hình production.

### 5.3 Điểm nghẽn dời xuống connection pool

- **Triệu chứng:** sau khi bật virtual thread, thời gian phản hồi p99 (mức mà 99% request nhanh hơn) tăng vọt, log có `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
- **Nguyên nhân:** trước đây 200 thread của Tomcat vô tình giới hạn tải: nhiều nhất 200 request tranh nhau 20 kết nối của HikariCP. Sau khi bật, 5.000 request cùng tranh 20 kết nối. Gần như tất cả phải chờ, mà `connectionTimeout` mặc định của HikariCP là 30 giây.

```text
Trước:  Tomcat 200 thread  -> tối đa 200 request tranh 20 kết nối DB
Sau:    Virtual thread     -> 5.000 request tranh 20 kết nối DB
                              4.980 request chờ, tới 30 giây mới báo lỗi
```

- **Cách phát hiện:** metric `hikaricp_connections_pending` tăng cao, và thời gian lấy kết nối `hikaricp_connections_acquire` tăng.
- **Cách sửa** gồm ba việc:
  - Giảm `connectionTimeout` xuống mức hợp với SLA, thường dưới vài giây (mục 4.8 dùng 500 ms làm ví dụ), để lỗi được trả nhanh.
  - Đặt `Semaphore` hoặc rate limit ở cổng vào.
  - Tính lại kích thước pool theo Little's Law. Ví dụ truy vấn trung bình mất 5 ms, và database phục vụ tốt 40 kết nối từ instance này, thì trần là 40 / 0,005 = 8.000 truy vấn/giây. Virtual thread không làm con số này thay đổi.

### 5.4 Cache đối tượng lớn trong ThreadLocal

- **Triệu chứng:** heap tăng mạnh theo lượng request, GC chạy liên tục, có thể dẫn tới `OutOfMemoryError`.
- **Nguyên nhân:** code cũ lưu một buffer 64 KB hoặc một object tạo tốn kém vào `ThreadLocal` để dùng lại. Với 200 platform thread được dùng lại, chỉ có 200 bản. Với virtual thread, mỗi request là một thread mới nên **chẳng bao giờ dùng lại**: 100.000 request đồng thời tạo 100.000 buffer, khoảng 6,4 GB.
- **Cách phát hiện:** heap dump cho thấy rất nhiều object được `ThreadLocalMap` giữ.
- **Cách sửa:** dùng một object thread-safe dùng chung (ví dụ `DateTimeFormatter` thay cho `SimpleDateFormat`); nếu object thật sự tốn kém thì lập một pool riêng cho nó; để truyền ngữ cảnh thì dùng `ScopedValue`.

### 5.5 Pool virtual thread

- **Triệu chứng**: bật virtual thread nhưng throughput không đổi.
- **Nguyên nhân**: tạo executor kiểu `Executors.newFixedThreadPool(100, Thread.ofVirtual().factory())`. Pool 100 virtual thread vẫn giới hạn 100 việc cùng lúc, không khác pool cũ.
- **Cách phát hiện**: đọc code tạo executor; thread dump cho thấy đúng 100 virtual thread.
- **Cách sửa**: dùng `Executors.newVirtualThreadPerTaskExecutor()`. Nếu mục đích của pool là giới hạn đồng thời, dùng `Semaphore` như mục 4.4.

## 6. Trade-off, so sánh và khi nào không dùng

Virtual thread là công cụ tốt cho đúng loại bài toán. Bảng dưới giúp quyết định cho từng tình huống.

| Tình huống | Khuyến nghị | Lý do |
|---|---|---|
| Service REST/gRPC phần lớn thời gian chờ DB, HTTP, cache | **Dùng** | Đúng bài toán virtual thread giải quyết |
| Gọi song song nhiều service | **Dùng**, kèm `Semaphore` | Code tuần tự dễ đọc hơn `CompletableFuture` |
| Tính toán nặng CPU | **Không** | Không có gì để chờ; dùng pool cố định bằng số CPU |
| Java 21 với nhiều `synchronized` quanh I/O | **Chưa**, sửa trước hoặc lên JDK 24+ | Rủi ro pinning và deadlock |
| Hệ thống reactive đang chạy ổn, đội thạo | **Không cần chuyển** | Throughput tương đương; chuyển chỉ tốn công |
| Đường xử lý gọi nhiều code native | **Cẩn thận** | Code native vẫn gây pinning ở mọi phiên bản |

**So với reactive:** với các service chủ yếu chờ I/O, hai cách thường đạt thông lượng ở **cùng một mức**. Khác biệt nằm ở những thứ khác:

| | Virtual thread | Reactive |
|---|---|---|
| Cách viết code | Tuần tự như quen thuộc | Chuỗi toán tử, cần học riêng |
| Debug | Stack trace đầy đủ, debugger dùng bình thường | Khó lần theo hơn |
| `ThreadLocal`, MDC khi ghi log, transaction của Spring | Hoạt động như cũ | Cần cơ chế riêng |
| Xử lý luồng dữ liệu liên tục, backpressure | Không có sẵn, phải tự làm | Có sẵn trong mô hình |

Cây quyết định ngắn:

```text
Service phần lớn thời gian chờ I/O?
├─ Không -> giữ thread pool cố định (CPU-bound)
└─ Có
   ├─ Đang chạy Java 21-23 và có synchronized quanh I/O (cả trong thư viện)?
   │    └─ Có -> sửa sang ReentrantLock / nâng thư viện / lên JDK 24+ trước
   └─ Đã đặt giới hạn cho DB và service phía sau (Semaphore, timeout)?
        ├─ Chưa -> đặt trước, nếu không điểm nghẽn sẽ dời xuống đó
        └─ Rồi  -> bật virtual thread, rollout dần, theo dõi pinning
```

## 7. Vận hành production

Virtual thread thay đổi cách bạn quan sát hệ thống: số thread không còn là chỉ số có ý nghĩa, và công cụ cũ không thấy hết virtual thread.

### 7.1 Công cụ chẩn đoán

**JFR (Java Flight Recorder)** là cách nên dùng trong production vì overhead thấp. Lệnh dưới đây ghi 5 phút rồi in các lần pinning. Event `jdk.VirtualThreadPinned` mặc định chỉ được ghi khi một lần ghim kéo dài từ 20 ms trở lên:

```bash
jcmd <pid> JFR.start name=vt settings=profile duration=5m filename=/tmp/vt.jfr
jfr print --events jdk.VirtualThreadPinned /tmp/vt.jfr
```

Mỗi event có stack trace chỉ đúng frame `synchronized` hoặc frame native gây ghim.

**Thread dump**: `jstack` và thread dump truyền thống **không** hiển thị virtual thread đang unmounted. Dùng lệnh sau để có dump đầy đủ dạng JSON:

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

**Tham số chẩn đoán pinning** cho môi trường test trên JDK 21–23 (đã bị bỏ từ JDK 24):

```bash
java -Djdk.tracePinnedThreads=full -jar shopnow-order.jar
```

### 7.2 Metric cần theo dõi

| Metric | Ý nghĩa | Ngưỡng cần chú ý |
|---|---|---|
| Số request đang xử lý (in-flight) | Thay cho "số thread đang chạy" | Tăng liên tục khi throughput không tăng |
| `hikaricp_connections_pending` | Số request đang chờ kết nối DB | Lớn hơn 0 kéo dài |
| `hikaricp_connections_acquire` (p99) | Thời gian chờ lấy kết nối | Tiến gần `connectionTimeout` |
| Số event `jdk.VirtualThreadPinned` | Tần suất pinning | Bất kỳ event nào trên đường request chính |
| Số permit còn lại của `Semaphore` | Mức bão hoà của service phía sau | Thường xuyên về 0 |
| Heap sau GC | Rò rỉ qua `ThreadLocal`, stack virtual thread | Tăng theo tải và không giảm |

### 7.3 Checklist chuyển một service sang virtual thread

1. **Phiên bản**: tối thiểu Java 21, ưu tiên Java 25 LTS; Spring Boot 3.2 trở lên.
2. **Rà soát pinning**: tìm `synchronized` bao quanh I/O trong code; kiểm tra changelog của JDBC driver, connection pool, HTTP client, thư viện tracing và logging về hỗ trợ virtual thread.
3. **Rà soát ThreadLocal**: tìm cache đối tượng lớn.
4. **Đặt giới hạn có chủ đích**: `Semaphore` cho mỗi service phía sau, giảm `connectionTimeout`, timeout cho mọi HTTP client.
5. **Load test kèm JFR**: so sánh throughput và p99 trước/sau, đếm event pinning.
6. **Cập nhật runbook và dashboard**: thread dump bằng `jcmd`, dashboard theo dõi in-flight và pending.
7. **Rollout dần**: `spring.threads.virtual.enabled` là cấu hình, bật trên một phần instance trước và giữ đường lui.

## 8. Góc phỏng vấn

Virtual thread là chủ đề hay gặp ở phỏng vấn Senior Java từ 2024. Interviewer thường hỏi theo chuỗi: khái niệm, cơ chế, bẫy, rồi kinh nghiệm thực tế.

**Các câu hỏi hay gặp:**

- Virtual thread khác platform thread thế nào? Có làm code nhanh hơn không?
- Khi virtual thread chờ I/O, chuyện gì xảy ra bên trong?
- Pinning là gì? Phát hiện và xử lý ra sao?
- Bật virtual thread cho service thì cần lưu ý gì về database?
- Có nên pool virtual thread không? `ThreadLocal` còn dùng được không?
- So sánh virtual thread với WebFlux.

:::interview "Pinning là gì và bạn xử lý thế nào?"
**Trả lời theo bốn ý:**

1. **Định nghĩa:** virtual thread đang chờ mà không rời được carrier, nên carrier bị chặn theo.
2. **Nguyên nhân trên JDK 21:** chờ trong `synchronized`, và code native.
3. **Phát hiện:** sự kiện JFR `jdk.VirtualThreadPinned`; trên JDK 21–23 có thêm `-Djdk.tracePinnedThreads`.
4. **Xử lý:** đổi sang `ReentrantLock` ở những chỗ có I/O, nâng phiên bản thư viện, hoặc lên JDK 24+, nơi JEP 491 đã bỏ pinning do `synchronized`.

**Điểm cộng:** nói thêm rằng pinning không chỉ làm chậm mà còn có thể gây **deadlock** khi mọi carrier đều bị ghim.
:::

:::interview "Bật virtual thread thì throughput tăng bao nhiêu?"
**Không có một con số cố định.** Hãy giải thích bằng Little's Law: virtual thread bỏ giới hạn số thread, nên thông lượng tăng cho tới khi chạm giới hạn kế tiếp, thường là connection pool hoặc service phía sau.

**Nói thêm cách làm:** trước khi bật, đặt giới hạn có chủ đích bằng `Semaphore` kèm timeout; sau đó load test để tìm ra điểm nghẽn mới.
:::

**Câu trả lời bị trừ điểm:**

- "Virtual thread nhanh hơn platform thread." Sai: nó làm việc chờ rẻ hơn, không làm tính toán nhanh hơn.
- "Dùng virtual thread thì không cần lo số kết nối database." Sai: điểm nghẽn dời xuống chính database.
- "Tạo pool virtual thread để tái sử dụng." Sai: virtual thread rẻ, pool làm mất lợi ích.
- Không biết pinning, hoặc không biết JDK 24 đã thay đổi hành vi của `synchronized`.

## Key takeaways

- Virtual thread làm việc chờ trở nên rẻ chứ không làm CPU nhanh hơn; chỉ có lợi với service phần lớn thời gian chờ I/O.
- Khi chờ, frame của virtual thread được chép lên heap và carrier được nhả để chạy việc khác; code vẫn viết tuần tự.
- Trên JDK 21–23, chờ trong `synchronized` hoặc code native ghim carrier, có thể gây deadlock; JEP 491 (JDK 24) gỡ phần lớn.
- Bỏ giới hạn thread làm điểm nghẽn dời xuống DB và service phía sau; đặt `Semaphore` có timeout, giảm `connectionTimeout`.
- Không pool virtual thread, không cache đối tượng lớn trong ThreadLocal; dùng `ScopedValue` để truyền ngữ cảnh.
- Chẩn đoán bằng JFR `jdk.VirtualThreadPinned` và `jcmd Thread.dump_to_file`; rollout dần bằng cấu hình.
