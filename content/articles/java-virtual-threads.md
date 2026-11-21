---
id: art-java-virtual-threads
slug: java-virtual-threads
title: "Virtual thread trong Java 21: cơ chế, pinning và vận hành production"
summary: "Virtual thread là gì, giải quyết vấn đề gì của mô hình thread-per-request, cơ chế mount/unmount, bẫy pinning và connection pool, cách bật an toàn trong Spring Boot."
topic: java
subtopic: "Concurrency/JMM"
level: expert
readTimeMin: 35
tags: [virtual-threads, loom, concurrency, pinning, spring-boot, jfr]
updatedAt: 2026-11-12
relatedQuestions: [q-java-06, q-java-25]
relatedArticles: [jvm-gc-g1-vs-zgc, java-concurrency-toolkit]
---

Virtual thread là tính năng lớn nhất của Java 21: nó cho phép một ứng dụng Java xử lý hàng chục nghìn request đồng thời mà vẫn viết code tuần tự quen thuộc. Nhưng nó không làm code chạy nhanh hơn, và bật nó sai cách có thể làm service treo hoặc làm sập database. Senior cần hiểu nó giải quyết vấn đề gì, bên trong hoạt động ra sao, và điểm nghẽn sẽ dời đi đâu sau khi bật.

## 1. Tổng quan: virtual thread là gì và tại sao cần

Mục này trả lời bốn câu hỏi trước khi đi vào chi tiết: virtual thread giải quyết vấn đề gì, nó là gì, dùng vào đâu, và vì sao chọn nó thay vì các cách khác.

### 1.1 Vấn đề cần giải quyết

Xét API đặt hàng của **ShopNow**, một sàn thương mại điện tử viết bằng Spring Boot. Mỗi request đặt hàng làm ba việc: kiểm tra tồn kho qua inventory service, gọi payment service để trừ tiền, rồi ghi đơn vào PostgreSQL. Tổng thời gian khoảng **100 ms**, nhưng CPU chỉ thực sự làm việc khoảng 10 ms. **90 ms còn lại là chờ** mạng và database trả lời.

Spring Boot mặc định chạy trên Tomcat theo mô hình **mỗi request một thread**. Tomcat có tối đa 200 thread. Trong lúc chờ 90 ms, thread vẫn bị giữ chặt, không làm được việc gì khác. Phép tính đơn giản:

- 200 thread, mỗi thread xử lý một request mất 0,1 giây.
- Mỗi giây, mỗi thread xử lý được 10 request.
- Toàn server tối đa **2.000 request/giây**.

Ngày flash sale, lượng truy cập lên 5.000 request/giây. 200 thread đều bận "chờ", request mới phải xếp hàng, latency tăng từ 100 ms lên vài giây, client timeout và bấm lại, tải càng tăng. Điều trớ trêu: lúc đó **CPU của server chỉ dùng khoảng 20%**. Server không thiếu sức tính toán, nó thiếu thread.

Tăng số thread lên 5.000 không phải lời giải: mỗi thread của hệ điều hành tốn khoảng 1 MB bộ nhớ stack, tạo ra đắt, và hệ điều hành chuyển đổi qua lại giữa hàng nghìn thread rất tốn kém.

### 1.2 Virtual thread là gì

**Virtual thread** là một thread "nhẹ" do **JVM quản lý**, thay vì do hệ điều hành quản lý. Khi virtual thread phải chờ (chờ mạng, chờ database, chờ khoá), JVM tạm cất nó sang một bên và dùng thread thật của hệ điều hành bên dưới để chạy virtual thread khác. Khi dữ liệu về, virtual thread được đưa trở lại chạy tiếp từ đúng chỗ đã dừng.

Hình dung một nhà hàng:

- **Cách cũ (platform thread)**: mỗi bàn có một nhân viên riêng. Nhân viên ghi order, mang xuống bếp, rồi **đứng chờ** món nấu xong mới quay lại. Muốn phục vụ 200 bàn cần 200 nhân viên, phần lớn thời gian họ chỉ đứng chờ.
- **Cách mới (virtual thread)**: một vài nhân viên phục vụ rất nhiều bàn. Ghi order xong, gửi bếp, rồi **đi phục vụ bàn khác**. Khi bếp báo món xong, nhân viên nào rảnh thì mang ra.

Phép so sánh đúng ở chỗ: số nhân viên (thread thật) ít, số bàn (việc đang dở dang) rất nhiều. Nó cũng chỉ ra giới hạn: nếu việc là **nấu ăn** (tính toán nặng CPU) thì nhân viên không thể "chờ hộ", virtual thread không giúp gì.

Vị trí của virtual thread trong một ứng dụng:

```text
  Code của bạn (Controller, Service, Repository) - viết tuần tự như cũ
                         |
  Hàng nghìn virtual thread (JVM quản lý, nằm trong heap)
                         |
  Scheduler của JVM: gán virtual thread lên vài thread thật
                         |
  Vài thread của hệ điều hành (bằng số CPU)
                         |
                        CPU
```

Virtual thread chính thức có từ **Java 21** (JEP 444), là thành quả của Project Loom.

### 1.3 Dùng để làm gì

- **Service REST/gRPC nhiều I/O**: gọi database, gọi service khác, gọi Redis. Đây là đa số service backend.
- **Gọi song song nhiều nguồn**: lấy giá của 50 sản phẩm trong giỏ hàng cùng lúc, mỗi lời gọi một virtual thread.
- **Consumer xử lý message** (Kafka, RabbitMQ) mà mỗi message phải gọi HTTP hoặc database.
- **Thay thế code bất đồng bộ phức tạp**: chuỗi `CompletableFuture` lồng nhau có thể viết lại thành code tuần tự dễ đọc.
- **Batch job gọi API bên ngoài**: gửi 100.000 thông báo, mỗi cái chờ API trả lời.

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

**Mô hình tư duy**: hãy nghĩ virtual thread là một **công việc đang dở dang**, còn carrier là **người làm**. Một người làm có thể luân phiên hàng nghìn công việc, miễn là các công việc đó thường xuyên phải chờ. Mọi vấn đề của virtual thread quy về hai câu hỏi: (1) có lúc nào công việc **không chịu rời** người làm khi đang chờ không (pinning), và (2) khi có hàng nghìn công việc chạy cùng lúc, **tài nguyên dùng chung** (database, service khác) có chịu nổi không.

**Little's Law** là công thức đứng sau phép tính ở mục 1.1:

```text
Số request đang xử lý đồng thời = Throughput × Thời gian xử lý mỗi request

=> Throughput tối đa = Số thread / Thời gian xử lý
   200 thread / 0,1 giây = 2.000 request/giây
```

Virtual thread gỡ bỏ giới hạn "số thread". Throughput khi đó bị giới hạn bởi thứ khác: CPU, số kết nối database, sức chịu của service phía sau.

## 3. Cơ chế hoạt động

Hiểu cơ chế giúp bạn trả lời câu hỏi quan trọng nhất khi vận hành: thao tác nào "chờ" mà vẫn nhả carrier, thao tác nào thì không.

### 3.1 Scheduler và carrier thread

JDK dùng một `ForkJoinPool` riêng (không phải `ForkJoinPool.commonPool()`) làm scheduler. Các thread trong pool này là carrier. Số carrier mặc định bằng số CPU mà JVM thấy. Trong container, con số này lấy từ giới hạn CPU: pod Kubernetes có `limits.cpu: 2` thì chỉ có **2 carrier**. Con số nhỏ này sẽ quan trọng ở mục 5.2.

Có thể điều chỉnh qua system property, nhưng hiếm khi cần:

| System property | Mặc định | Ý nghĩa |
|---|---|---|
| `jdk.virtualThreadScheduler.parallelism` | Số CPU | Số carrier chạy đồng thời |
| `jdk.virtualThreadScheduler.maxPoolSize` | `max(parallelism, 256)` | Số carrier tối đa khi scheduler phải tạo thêm để bù (mục 3.3) |

Virtual thread luôn là **daemon thread** (không giữ JVM sống) và có độ ưu tiên cố định; các lệnh đổi priority hay daemon không có tác dụng.

**Một virtual thread gồm những gì.** Về phía Java, nó là một object `Thread` bình thường (`Thread.currentThread()` trả về chính virtual thread, không phải carrier), kèm một **continuation**: đối tượng giữ trạng thái thực thi (các frame) để dừng và chạy tiếp. Tạo một virtual thread chỉ là cấp phát vài object nhỏ trên heap, không có lời gọi hệ điều hành nào; tạo hàng triệu cái là khả thi. So sánh nhanh:

| | Platform thread | Virtual thread |
|---|---|---|
| Ứng với | Một thread hệ điều hành | Một object trên heap, chạy nhờ carrier |
| Stack | Vùng nhớ riêng, đặt trước (mặc định 1 MB) | Frame lưu trên heap, lớn nhỏ theo nhu cầu thực |
| Chi phí tạo | Vài chục micro giây, lời gọi hệ điều hành | Gần bằng tạo một object |
| Ai lập lịch | Hệ điều hành, có cắt lát thời gian | Scheduler của JDK, chỉ đổi khi thread tự chờ |
| Số lượng thực tế | Hàng nghìn | Hàng triệu |

Scheduler hoạt động theo kiểu work-stealing (bài Concurrency toolkit, mục ForkJoinPool) ở chế độ hàng đợi FIFO: virtual thread vừa được đánh thức xếp vào hàng đợi của một carrier, carrier rảnh có thể lấy việc từ hàng đợi của carrier khác.

`ThreadLocal` vẫn hoạt động: mỗi virtual thread có bản riêng. Nhưng với một triệu virtual thread, một `ThreadLocal` giữ object nặng (bộ đệm, `SimpleDateFormat`) thành một triệu object nặng; thói quen "dùng `ThreadLocal` để cache object đắt cho mỗi thread" vốn hợp lý với pool 200 thread trở thành rò rỉ bộ nhớ với virtual thread.

### 3.2 Vòng đời của một lần chờ I/O

Xét request đặt hàng trên virtual thread VT-7 gọi payment service. Các bước bên trong:

1. VT-7 đang **mount** trên Carrier-2: các frame (lời gọi hàm) của nó nằm trên stack của Carrier-2.
2. VT-7 đọc response từ socket. Bên dưới, JDK đã đặt socket ở chế độ non-blocking. Chưa có dữ liệu, JDK đăng ký socket với **poller** (epoll trên Linux, kqueue trên macOS) để được báo khi có dữ liệu.
3. VT-7 "đỗ" lại (park). JVM **chép các frame của VT-7 từ stack của carrier sang heap**, lưu trong continuation. VT-7 **unmount**. Carrier-2 rảnh và lấy virtual thread khác trong hàng đợi để chạy.
4. Payment service trả lời sau 60 ms. Poller nhận thông báo, đánh thức VT-7, đưa nó vào hàng đợi của scheduler.
5. Carrier nào rảnh (có thể là Carrier-4) **mount** VT-7, chép frame từ heap trở lại stack, và VT-7 chạy tiếp ngay sau dòng đọc socket. Code của bạn không hề biết mình vừa "đổi người làm".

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

- **Chép lười**: khi chạy tiếp, JVM chỉ chép vài frame trên cùng; các frame sâu hơn được chép khi hàm trả về tới đó. Call stack sâu 200 tầng không bị chép 200 frame mỗi lần.
- **Stack nằm trên heap**: 100.000 virtual thread đang chờ nghĩa là 100.000 nhóm frame nằm trên heap. Chúng nhỏ (vài trăm byte đến vài KB), nhưng vẫn là đối tượng mà GC phải quản lý.

### 3.3 Thao tác nào nhả carrier, thao tác nào không

Không phải mọi thao tác chờ đều unmount được. Đây là bảng quan trọng nhất của bài, đúng cho JDK 21–23:

| Thao tác | Hành vi | Đánh giá |
|---|---|---|
| Khoá trong `java.util.concurrent` (`ReentrantLock`, `Semaphore`, `BlockingQueue`) | Unmount | Tốt |
| `Thread.sleep`, chờ `Future`/`CompletableFuture` | Unmount | Tốt |
| Socket I/O, `HttpClient` của JDK, JDBC driver thuần Java | Unmount qua poller | Tốt |
| Đọc/ghi file | Chiếm carrier, scheduler **tạo thêm carrier tạm** để bù | Chấp nhận được |
| `Object.wait()` | Chiếm carrier, có bù | Chấp nhận được |
| Chờ bên trong khối `synchronized` | **Pinning**, không bù | Nguy hiểm |
| Đang chạy code native (JNI) | **Pinning** | Nguy hiểm |

"Bù" nghĩa là scheduler tạm tạo thêm carrier (tối đa `maxPoolSize`) để số carrier rảnh không giảm. Pinning thì **không được bù**: mỗi virtual thread bị ghim làm mất hẳn một carrier trong lúc nó chờ.

### 3.4 Vì sao `synchronized` gây pinning, và JDK 24 đã sửa

Trong HotSpot đến JDK 23, quyền sở hữu khoá của `synchronized` (gọi là **monitor**) gắn với **thread của hệ điều hành** đang chạy, tức là carrier. Nếu virtual thread được phép rời carrier khi đang giữ monitor rồi chạy tiếp trên carrier khác, JVM sẽ ghi nhận sai chủ sở hữu khoá. Giải pháp tạm của JDK 21 là **không cho unmount** khi đang ở trong `synchronized`.

**JEP 491** (Java 24) thiết kế lại để monitor gắn với virtual thread thay vì carrier. Từ JDK 24, chờ bên trong `synchronized` và `Object.wait()` đều unmount bình thường. Các trường hợp vẫn còn pinning: khi đang chạy code native, và một số tình huống hẹp quanh việc nạp/khởi tạo class.

Hệ quả thực tế:

- Đang ở **Java 21**: phải rà soát `synchronized` bao quanh I/O trước khi bật virtual thread.
- Đã lên **Java 25 LTS**: phần lớn rủi ro pinning đã biến mất; chỉ cần để ý code native.

Phát hiện pinning: JFR có sự kiện **`jdk.VirtualThreadPinned`**, ghi lại mỗi lần một virtual thread bị ghim lâu hơn ngưỡng (mặc định 20 ms) kèm stack trace chỉ ra khối `synchronized` hay lời gọi native gây ra (mục 4.7). Thuộc tính `-Djdk.tracePinnedThreads` của JDK 21 in stack trace ra console cũng có tác dụng tương tự, nhưng đã bị gỡ ở JDK 24; JFR là cách dùng được trên mọi phiên bản.

### 3.5 Virtual thread làm gì và không làm gì cho hiệu năng

Theo định luật Little, **số request xử lý đồng thời = thông lượng × độ trễ**. Service của ShopNow mỗi request chờ downstream 100 ms; muốn đạt 5.000 request/giây cần 500 request đang xử lý cùng lúc, tức 500 thread nếu mỗi request giữ một thread. Pool 200 platform thread vì vậy giới hạn thông lượng ở 2.000 request/giây dù CPU còn rảnh. Virtual thread bỏ giới hạn số thread, nên thông lượng chỉ còn bị giới hạn bởi CPU và downstream.

Từ đó suy ra những gì virtual thread **không** làm:

1. **Không làm một request nhanh hơn.** Độ trễ của từng request vẫn là tổng thời gian tính và thời gian chờ.
2. **Không giúp việc nặng CPU.** Với code tính toán thuần, số việc chạy song song bị chặn bởi số nhân CPU, platform thread hay virtual thread như nhau.
3. **Không có cắt lát thời gian.** Một virtual thread chạy vòng lặp tính toán dài **không bao giờ nhả carrier** cho tới khi nó tự chờ; với 2 carrier, hai virtual thread như vậy làm mọi virtual thread khác đứng chờ. Việc nặng CPU nên chạy trên executor platform thread riêng có giới hạn.
4. **Không bỏ giới hạn của downstream.** Connection pool 10 kết nối vẫn chỉ cho 10 truy vấn cùng lúc; khác biệt là bây giờ hàng nghìn virtual thread xếp hàng chờ ở pool thay vì chờ ở hàng đợi của Tomcat (mục 4.8).

### 3.6 Thread dump khi có hàng triệu thread

`jstack` và `jcmd Thread.print` liệt kê platform thread và virtual thread **đang mount**, nhưng bỏ qua virtual thread đang chờ, tức phần lớn chúng. JDK 21 thêm lệnh ghi đầy đủ:

```bash
jcmd <pid> Thread.dump_to_file -format=json /tmp/threads.json
```

File JSON nhóm thread theo "container" (executor, scheduler, `StructuredTaskScope`) và chứa stack trace của mọi virtual thread. Với hàng trăm nghìn virtual thread, file rất lớn; cách đọc hiệu quả là đếm các stack trace giống nhau (ví dụ bằng `jq`) để tìm chỗ phần lớn thread đang chờ: 9.000 virtual thread cùng chờ ở `HikariPool.getConnection` nói lên nút thắt rõ hơn bất kỳ metric nào.

## 4. Sử dụng trong thực tế

Phần này áp dụng virtual thread vào API đặt hàng của ShopNow, từ cách tạo thread tới cấu hình Spring Boot và giới hạn tải.

### 4.1 Tạo virtual thread

Ba cách tạo virtual thread trong JDK 21. Để ý cách thứ hai: đây là cách bạn sẽ dùng nhiều nhất, và nó **không pool** thread.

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

Mỗi virtual thread chỉ tốn vài trăm byte đến vài KB, nên tạo mới cho mỗi task là cách dùng đúng. Pool tồn tại để tái sử dụng thứ đắt; virtual thread không đắt.

### 4.2 Gọi song song khi tính giỏ hàng

Trang giỏ hàng của ShopNow cần giá hiện tại của từng sản phẩm từ pricing service. Gọi tuần tự 30 sản phẩm × 40 ms = 1,2 giây. Đoạn code dưới đây gọi song song, mỗi sản phẩm một virtual thread, nên tổng thời gian còn khoảng 40 ms:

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

Code vẫn đọc như tuần tự: không có callback, không có chuỗi `thenCompose`. Stack trace khi lỗi vẫn chỉ đúng dòng gọi `pricingClient.price`. Lưu ý: 30 lời gọi cùng lúc có thể làm quá tải pricing service; mục 4.4 xử lý việc này.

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

Khi bật, Spring Boot dùng virtual thread cho: thread xử lý request của Tomcat/Jetty, executor của `@Async`, thread chạy `@Scheduled`, và listener container của một số tích hợp messaging. Controller và service của ShopNow **không cần sửa dòng nào**.

`spring.main.keep-alive=true` dành cho ứng dụng không có web server, ví dụ một worker chỉ chạy `@Scheduled`. Vì virtual thread luôn là daemon, nếu không còn platform thread nào giữ JVM sống, ứng dụng sẽ thoát ngay sau khi khởi động.

### 4.4 Giới hạn đồng thời bằng Semaphore

Khi bỏ giới hạn 200 thread của Tomcat, ShopNow có thể gửi 5.000 request cùng lúc sang inventory service, vốn chỉ chịu được khoảng 50 request đồng thời từ mỗi instance. Đoạn code dưới đây đặt giới hạn **có chủ đích** bằng `Semaphore`, kèm timeout để quá tải biến thành lỗi nhanh:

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

`Semaphore` làm virtual thread đang chờ permit unmount, nên hàng nghìn request chờ vẫn rẻ. Điểm mấu chốt là timeout: không có nó, request chờ vô hạn và latency của cả hệ thống kéo dài thay vì báo lỗi rõ ràng.

### 4.5 Truyền ngữ cảnh: từ ThreadLocal sang ScopedValue

ShopNow lưu request id và user id trong `ThreadLocal` để log và audit. `ThreadLocal` vẫn hoạt động với virtual thread, nhưng Java cung cấp cách mới phù hợp hơn là **`ScopedValue`**: giá trị bất biến, chỉ tồn tại trong một phạm vi rõ ràng, và được truyền xuống thread con rẻ hơn.

```java
// ScopedValue: preview ở Java 21 (JEP 446), chính thức ở Java 25 (JEP 506)
static final ScopedValue<RequestContext> CTX = ScopedValue.newInstance();

// Ở filter đầu vào: gắn ngữ cảnh cho toàn bộ quá trình xử lý request
ScopedValue.where(CTX, new RequestContext(requestId, userId))
           .run(() -> orderService.placeOrder(cmd));

// Ở tầng sâu bên dưới, ví dụ trong AuditService:
RequestContext ctx = CTX.get();
```

Khác với `ThreadLocal`, không ai có thể `set` lại giá trị giữa chừng, và khi khối `run` kết thúc thì giá trị tự biến mất, không có nguy cơ rò rỉ sang request khác.

### 4.6 Structured concurrency: gọi song song có kỷ luật

Ở mục 4.2, nếu một lời gọi lỗi, các lời gọi khác vẫn chạy tiếp và tốn tài nguyên vô ích. **Structured concurrency** (JEP 453, preview từ Java 21) gắn vòng đời các task con vào một khối lệnh. Ví dụ trang chi tiết đơn hàng của ShopNow cần thông tin khách và lịch sử giao hàng:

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

Lợi ích: lỗi một nhánh huỷ nhánh còn lại, và `ScopedValue` tự được kế thừa. API này đã đổi qua các bản preview (Java 25 dùng `StructuredTaskScope.open()`), nên chỉ dùng khi chấp nhận sửa code khi nâng JDK.

### 4.7 Tìm pinning bằng JFR trên service đang chạy

Sau khi bật virtual thread trên Java 21, throughput của ShopNow không tăng như kỳ vọng. Ghi JFR trong 2 phút ở tải thật và lọc sự kiện pinning:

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

Cách đọc: virtual thread bị ghim 61 ms trong lúc **đọc socket** (thao tác lẽ ra unmount được), và dòng `TaxClient.cachedQuote` ngay dưới cho biết nguyên nhân: method này là `synchronized` (giữ khoá cho cache) rồi gọi `quote`, lời gọi HTTP sang dịch vụ thuế. Mỗi lần như vậy mất một carrier trong 61 ms.

Cách sửa trên Java 21: thay `synchronized` bằng `ReentrantLock` quanh phần cache, và **không giữ khoá trong lúc gọi mạng** (đọc cache trong khoá; trượt thì nhả khoá, gọi mạng, rồi mới khoá lại để ghi). Trên JDK 24+, pinning này tự biến mất, nhưng giữ khoá trong lúc gọi mạng vẫn là thiết kế tồi vì mọi request khác chờ khoá đó.

Đếm số sự kiện pinning theo method (`jfr print --json` rồi gom theo frame của ứng dụng) để ưu tiên sửa chỗ xảy ra nhiều nhất trước. Thư viện bên thứ ba cũng có thể gây pinning (driver JDBC cũ, client cache dùng `synchronized`); nâng phiên bản thường đã có bản sửa.

### 4.8 Sau khi bật: nút thắt chuyển xuống connection pool

Trước khi bật virtual thread, 200 thread của Tomcat là cái van giới hạn số request vào database cùng lúc. Sau khi bật, van đó biến mất: 3.000 request đồng thời đều tới được `orderRepository`, và tất cả xếp hàng trước HikariCP chỉ có 20 connection. Triệu chứng: độ trễ tăng vọt, log đầy `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.

Điều chỉnh cấu hình theo đúng cơ chế mới:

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

Các điểm quyết định:

1. **Không tăng pool để "khớp" số virtual thread.** Kích thước pool tính từ khả năng của database (bài Connection và pooling), không từ số thread ứng dụng.
2. **Timeout ngắn khi chờ connection** biến quá tải thành lỗi nhanh (HTTP 503), để client hoặc load balancer chuyển hướng hoặc thử lại sau, thay vì treo request 30 giây.
3. **Giới hạn đồng thời ở tầng trên** cho các luồng đắt: semaphore như mục 4.4 cho từng loại truy vấn nặng, hoặc giới hạn số request đồng thời ở gateway.
4. **Theo dõi** `hikaricp_connections_pending` (số thread chờ connection) và thời gian chờ `hikaricp_connections_acquire_seconds`; với virtual thread, đây là chỉ số tải thật của hệ thống, thay cho số thread bận của Tomcat trước đây.

Kiểm chứng bằng load test trước và sau khi bật, cùng tốc độ request: thông lượng phải tăng khi downstream còn dư sức, và số lỗi 503 do hết connection phải nằm trong mức chấp nhận ở tải đỉnh dự kiến. Nếu thông lượng không đổi, nút thắt vốn không nằm ở số thread, và virtual thread không phải lời giải cho dịch vụ đó.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây đều đã gây sự cố production thật ở nhiều công ty. Mỗi bẫy trình bày theo: triệu chứng, nguyên nhân, cách phát hiện, cách sửa.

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

- **Triệu chứng**: service **ngừng hẳn** xử lý request, nhưng process vẫn sống, health check TCP vẫn qua, CPU gần 0%.
- **Nguyên nhân**: kết hợp pinning với khoá. Kịch bản (một ca tương tự được Netflix mô tả công khai năm 2024), trên pod 4 CPU tức 4 carrier:

```text
1. VT-A giữ ReentrantLock L, rồi unlock(L).
   L được trao cho VT-B đang chờ. VT-B đang unmounted, cần 1 carrier để chạy tiếp.
2. VT-C, VT-D, VT-E, VT-F mỗi con đang ở trong một khối synchronized (bị ghim)
   và trong đó đang chờ khoá L.  -> cả 4 carrier đều bị giữ.
3. VT-B đã nắm L nhưng không còn carrier nào để chạy -> không bao giờ unlock.
4. C, D, E, F chờ L mãi -> không bao giờ nhả carrier.
=> Deadlock toàn service.
```

- **Cách phát hiện**: thread dump bằng `jcmd` (mục 7.1) cho thấy mọi carrier (`ForkJoinPool-1-worker-N`) đều ở trong frame `synchronized` và cùng chờ một khoá.
- **Cách sửa**: như 5.1, loại bỏ `synchronized` quanh thao tác chờ hoặc lên JDK 24+. Pod càng ít CPU càng dễ gặp, nên đừng chạy thử nghiệm virtual thread trên pod 1 CPU rồi kết luận "ổn".

### 5.3 Điểm nghẽn dời xuống connection pool

- **Triệu chứng**: sau khi bật, latency p99 tăng vọt, log xuất hiện `SQLTransientConnectionException: Connection is not available, request timed out after 30000ms`.
- **Nguyên nhân**: trước đây, 200 thread của Tomcat vô tình là một **bộ giới hạn tải**: tối đa 200 request cùng lúc tranh 20 kết nối HikariCP. Khi bật virtual thread, 5.000 request cùng lúc tranh 20 kết nối. 4.980 request phải chờ, và `connectionTimeout` mặc định của HikariCP là 30 giây.

```text
Trước:  Tomcat 200 thread  -> tối đa 200 request tranh 20 kết nối DB
Sau:    Virtual thread     -> 5.000 request tranh 20 kết nối DB
                              4.980 request chờ, tới 30 giây mới báo lỗi
```

- **Cách phát hiện**: metric `hikaricp_connections_pending` tăng cao, `hikaricp_connections_acquire` (thời gian lấy kết nối) tăng.
- **Cách sửa**: giảm `connectionTimeout` xuống mức hợp với SLA (1–2 giây) để lỗi nhanh; đặt `Semaphore` hoặc rate limit ở cổng vào; tính lại kích thước pool theo Little's Law. Ví dụ truy vấn trung bình 5 ms, database chịu tốt 40 kết nối từ instance này, thì trần là 40 / 0,005 = 8.000 truy vấn/giây. Virtual thread không thay đổi con số đó.

### 5.4 Cache đối tượng lớn trong ThreadLocal

- **Triệu chứng**: bộ nhớ heap tăng mạnh theo lượng request, GC chạy dày, có thể `OutOfMemoryError`.
- **Nguyên nhân**: code cũ cache buffer 64 KB hoặc đối tượng đắt trong `ThreadLocal`. Với 200 platform thread được tái sử dụng thì chỉ có 200 bản sao. Với virtual thread, mỗi request một thread mới, nên **không bao giờ tái sử dụng**: 100.000 request đồng thời là 100.000 buffer, tức 6,4 GB.
- **Cách phát hiện**: heap dump cho thấy rất nhiều đối tượng được giữ bởi `ThreadLocalMap`.
- **Cách sửa**: dùng đối tượng thread-safe dùng chung (ví dụ `DateTimeFormatter` thay cho `SimpleDateFormat`), pool tường minh nếu thực sự đắt, và `ScopedValue` để truyền ngữ cảnh.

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

So với reactive, trong các bài test I/O-bound hai cách thường cho throughput **cùng bậc**. Lựa chọn nằm ở chi phí con người: virtual thread cho code tuần tự, stack trace đầy đủ, debugger dùng được, `ThreadLocal`, MDC của logging và transaction của Spring hoạt động như cũ. Reactive cho khả năng kiểm soát luồng dữ liệu (streaming, backpressure tích hợp) mà virtual thread không có sẵn.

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
Câu trả lời tốt có bốn ý: (1) định nghĩa: virtual thread không rời được carrier khi chờ nên carrier bị chặn theo; (2) nguyên nhân trên JDK 21: chờ trong `synchronized` và code native; (3) chẩn đoán: JFR `jdk.VirtualThreadPinned`, `-Djdk.tracePinnedThreads`; (4) xử lý: đổi sang `ReentrantLock` ở chỗ có I/O, nâng thư viện, hoặc lên JDK 24+ nơi JEP 491 đã gỡ pinning của `synchronized`. Ứng viên xuất sắc nói thêm rằng pinning có thể gây **deadlock** khi mọi carrier đều bị ghim, không chỉ làm chậm.
:::

:::interview "Bật virtual thread thì throughput tăng bao nhiêu?"
Trả lời bằng Little's Law: virtual thread gỡ giới hạn số thread, nên throughput tăng tới khi gặp giới hạn tiếp theo, thường là connection pool hoặc service phía sau. Vì vậy trước khi bật, tôi đặt giới hạn có chủ đích bằng `Semaphore` và timeout, rồi load test để tìm điểm nghẽn mới.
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
