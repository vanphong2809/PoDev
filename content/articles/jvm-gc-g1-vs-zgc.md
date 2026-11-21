---
id: art-jvm-gc-g1-vs-zgc
slug: jvm-gc-g1-vs-zgc
title: "JVM GC: G1 vs ZGC, cơ chế, tuning và cách chọn cho service latency thấp"
summary: "Garbage collector làm gì, G1 và ZGC khác nhau ở đâu, đọc GC log để tìm nguyên nhân pause, cách tuning heap và quy trình chuyển từ G1 sang ZGC an toàn."
topic: java
subtopic: "JVM & GC"
level: advanced
readTimeMin: 27
tags: [gc, g1, zgc, jvm, latency, tuning, gc-log]
updatedAt: 2026-11-12
relatedQuestions: [q-java-05, q-java-21]
relatedArticles: [jvm-memory-and-classloading, jvm-production-diagnostics, java-virtual-threads, jvm-gc-fundamentals]
---

Chọn garbage collector là quyết định đánh đổi giữa **throughput**, **latency** và **bộ nhớ**; không có bộ thu gom "tốt nhất". Khi p99 của một API tăng vọt theo chu kỳ, Senior phải đọc được GC log, chứng minh có phải do GC không, và chọn giữa tuning G1 hay chuyển sang ZGC dựa trên số liệu chứ không dựa trên cảm tính.

## 1. Tổng quan: garbage collector là gì và tại sao cần quan tâm

Mục này giải thích GC làm gì, vì sao nó ảnh hưởng tới latency, và khi nào việc chọn GC thật sự quan trọng.

### 1.1 Vấn đề cần giải quyết

API tìm kiếm sản phẩm của **ShopNow** có p50 khoảng 25 ms, nhưng p99 dao động 250–400 ms và dashboard cho thấy các "gai" latency lặp lại khoảng 30 giây một lần. Service chạy G1 với heap 8 GB, giữ một cache sản phẩm khoảng 3 GB trong bộ nhớ.

Đội đầu tiên nghi database. Truy vấn chậm không tương ứng với các gai. Sau đó đội tăng heap lên 12 GB: gai thưa hơn nhưng **dài hơn**. Cuối cùng, GC log cho thấy mỗi gai trùng với một lần G1 tạm dừng ứng dụng 150–300 ms, và có lúc một lần **Full GC 2,1 giây** làm load balancer đánh dấu instance là không khoẻ.

Với API có SLO p99 dưới 100 ms, mỗi lần dừng như vậy là vi phạm SLO cho mọi request đang xử lý trong khoảng đó.

### 1.2 Garbage collector là gì

**Garbage collector** (GC) là thành phần của JVM tự động tìm các object không còn được dùng tới và thu hồi bộ nhớ của chúng. Bạn chỉ `new`, không bao giờ `free`. Để biết object nào còn dùng, GC phải lần theo các tham chiếu từ các **gốc** (biến cục bộ trên stack, field static...). Trong một số pha, GC cần **dừng toàn bộ thread ứng dụng** (stop-the-world) để có cái nhìn nhất quán; thời gian dừng đó chính là các gai latency.

Hình dung nhân viên dọn dẹp trong một siêu thị đang mở cửa. Cách đơn giản: đóng cửa siêu thị vài phút, dọn sạch rồi mở lại (stop-the-world). Cách tinh vi: dọn trong lúc khách vẫn mua sắm, chỉ chặn một lối đi trong vài giây (concurrent). Cách thứ hai ít làm phiền khách hơn nhưng cần nhiều nhân viên hơn và phải phối hợp phức tạp. Phép so sánh đúng ở chỗ GC đồng thời tốn thêm tài nguyên; nó không thể hiện việc GC còn **dồn** (compact) object để chống phân mảnh bộ nhớ.

```text
 Thread ứng dụng: ====request====|  pause  |====request====|p|====
 GC              :                [ dọn  ]                 [ ]
                                  stop-the-world            ngắn
```

### 1.3 Dùng để làm gì

Hiểu GC giúp bạn:

- **Giải thích gai latency** theo chu kỳ của API.
- **Chọn GC và kích thước heap** cho từng loại service (API, batch, cache lớn).
- **Chẩn đoán leak và tình trạng thiếu heap** từ GC log.
- **Ước lượng chi phí hạ tầng**: GC đồng thời tốn thêm CPU và RAM.

### 1.4 Vì sao chọn G1 hay ZGC (và khi nào không cái nào)

OpenJDK có các GC chính sau:

| GC | Mục tiêu | Pause điển hình | Chi phí | Hợp khi |
|---|---|---|---|---|
| **Serial** | Đơn giản, ít bộ nhớ | Dài (một thread) | Thấp nhất | Container rất nhỏ, 1 CPU |
| **Parallel** | Throughput tối đa | Dài, phụ thuộc heap | Thấp | Batch, ETL |
| **G1** (mặc định từ JDK 9) | Cân bằng throughput và latency | Hàng chục tới vài trăm ms | Vừa | Đa số service |
| **ZGC** | Latency cực thấp | Dưới 1 ms | Thêm CPU và RAM | SLO p99 chặt, heap lớn |
| **Shenandoah** | Latency thấp (Red Hat phát triển) | Vài ms | Thêm CPU | Tương tự ZGC, tuỳ bản build JDK |

**Khi nào không cần đổi GC:**

- p99 của service đã đạt SLO và GC log không có pause bất thường: G1 mặc định là đủ.
- Gai latency **không trùng** với pause trong GC log: vấn đề nằm ở chỗ khác (database, lock, safepoint không phải GC).
- Service là batch job chỉ quan tâm tổng thời gian chạy: Parallel GC thường tốt hơn ZGC.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Garbage Collection cơ bản](jvm-gc-fundamentals).

- **Mục 2**: thuật ngữ (generation, region, live set, allocation rate...).
- **Mục 3**: G1 và ZGC hoạt động bên trong thế nào.
- **Mục 4**: bật GC log, tuning heap, cấu hình G1 và ZGC cho search API của ShopNow.
- **Mục 5**: các sự cố kinh điển (humongous, evacuation failure, allocation stall).
- **Mục 6–7**: chọn GC, metric và quy trình chuyển G1 sang ZGC.
- **Mục 8**: cách trả lời phỏng vấn.

Đọc xong, bạn đọc được GC log để chứng minh gai latency có phải do GC, đặt được kích thước heap từ số liệu, và lập kế hoạch chuyển GC có đo lường.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây xuất hiện liên tục trong GC log và tài liệu tuning.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Stop-the-world (STW)** | Pha GC dừng toàn bộ thread ứng dụng | `Pause Young` trong log G1 |
| **Concurrent** | Pha GC chạy song song với ứng dụng | Concurrent marking |
| **Generation** | Chia heap theo tuổi object: Young (mới tạo) và Old (sống lâu) | Object request ở Young, cache ở Old |
| **Weak generational hypothesis** | Giả thuyết: đa số object chết rất trẻ | DTO của một request |
| **Region** | Ô nhớ cố định kích thước mà G1/ZGC chia heap thành | Region 4 MB |
| **Live set** | Lượng dữ liệu còn sống sau một lần GC đầy đủ | Cache 3 GB + dữ liệu khác |
| **Allocation rate** | Tốc độ ứng dụng tạo object mới | 800 MB/s |
| **Promotion** | Object sống đủ lâu được chuyển từ Young sang Old | Sản phẩm vừa thêm vào cache |
| **Evacuation / compaction** | Chép object sống sang chỗ mới để giải phóng vùng cũ liền mạch | G1 copy sang region trống |
| **Barrier** | Đoạn mã nhỏ JIT chèn vào lúc đọc/ghi tham chiếu để GC theo dõi thay đổi | Load barrier của ZGC |
| **Headroom** | Phần heap trống dự phòng để GC kịp làm việc | Heap 8 GB, live set 3 GB |

**Mô hình tư duy:** chi phí của GC phụ thuộc chủ yếu vào **lượng object còn sống** phải xử lý, không phải lượng rác. GC thế hệ (generational) rẻ vì Young chứa chủ yếu rác: chép vài object sống, bỏ cả vùng. Pause dài xuất hiện khi phải xử lý nhiều object sống trong lúc ứng dụng đang dừng. ZGC giải quyết bằng cách làm gần như mọi việc **trong lúc ứng dụng vẫn chạy**, trả giá bằng CPU và headroom.

## 3. Cơ chế hoạt động

Mục này mô tả từng bước của G1 và ZGC, đủ để hiểu mỗi dòng trong GC log nghĩa là gì.

### 3.1 G1: heap chia thành region

G1 chia heap thành khoảng 2.048 **region** bằng nhau, kích thước 1–32 MB (luỹ thừa của 2) do JVM tự chọn theo kích thước heap; từ JDK 18 có thể đặt tay lớn hơn qua `-XX:G1HeapRegionSize`. Mỗi region đóng một vai trò, và vai trò đổi linh hoạt giữa các chu kỳ:

```text
 +---+---+---+---+---+---+---+---+---+---+---+---+
 | E | E | S | O | O | H | H | O | E |   | O |   |
 +---+---+---+---+---+---+---+---+---+---+---+---+
  E = Eden (object mới)  S = Survivor  O = Old
  H = Humongous (object lớn)  trống = Free
```

Vì Young và Old không phải vùng liền mạch cố định, G1 có thể đổi kích thước Young theo từng chu kỳ để bám mục tiêu pause.

### 3.2 Một chu kỳ của G1

1. **Young collection (STW)**: khi Eden đầy, G1 dừng ứng dụng, chép object sống trong Eden và Survivor sang region Survivor mới hoặc lên Old (nếu đủ tuổi), rồi giải phóng toàn bộ region cũ. Thời gian dừng tỉ lệ với **lượng object sống** phải chép.
2. **Concurrent marking**: khi heap đạt ngưỡng **IHOP** (Initiating Heap Occupancy Percent, mặc định tự thích nghi, khởi điểm 45%), G1 bắt đầu đánh dấu object sống trong Old **song song với ứng dụng**, dùng thuật toán SATB (snapshot-at-the-beginning).
3. **Remark và Cleanup (STW ngắn)**: hoàn tất đánh dấu, tính mỗi region Old có bao nhiêu rác.
4. **Mixed collection (STW)**: các lần thu gom tiếp theo xử lý Young **cộng thêm** một số region Old nhiều rác nhất. Tên "Garbage First" đến từ đây: ưu tiên region nhiều rác nhất để thu hồi nhiều nhất với ít công sức nhất.

G1 cố giữ mỗi pause dưới `-XX:MaxGCPauseMillis` (mặc định **200 ms**). Đây là **mục tiêu mềm**: G1 điều chỉnh kích thước Young và số region Old trong mỗi mixed collection để bám mục tiêu, nhưng không cam kết.

Để thu gom từng region độc lập, G1 cần biết tham chiếu nào từ region khác trỏ vào region đang thu gom. Nó duy trì **remembered set** cho mỗi region, cập nhật qua **write barrier** mỗi lần ứng dụng gán tham chiếu. Chi phí này là vài phần trăm CPU và bộ nhớ.

Khi mọi thứ thất bại (hết chỗ để chép object sống), G1 rơi vào **Full GC**: dừng ứng dụng và dồn toàn bộ heap. Từ JDK 10, Full GC của G1 chạy đa luồng, nhưng với heap vài GB vẫn mất hàng giây.

Các chi tiết của G1 giải thích nhiều dòng trong log và nhiều quyết định tuning:

- **Một Young pause gồm các pha** (thấy khi bật `-Xlog:gc+phases=debug`): *Pre Evacuate* (chuẩn bị), *Merge Heap Roots* (gom remembered set của các region sắp thu gom), *Evacuate Collection Set* (phần lớn thời gian: lần theo root và **chép object sống**), *Post Evacuate* (dọn dẹp, giải phóng region, xử lý tham chiếu). Pha chép chiếm gần hết thời gian nghĩa là có nhiều object sống; pha Merge Heap Roots lớn nghĩa là remembered set phình (nhiều tham chiếu chéo giữa các region).
- **Luồng làm việc**: pause dùng `ParallelGCThreads` thread (mặc định bằng số CPU khi không quá 8; nhiều hơn thì là 8 cộng 5/8 phần CPU vượt quá 8); marking song song dùng `ConcGCThreads` (khoảng một phần tư số trên). Cả hai tính theo số CPU JVM thấy được, kể cả giới hạn của container.
- **IHOP thích nghi**: G1 đo thời gian một lần marking và tốc độ promote lên Old, rồi tự chọn ngưỡng bắt đầu marking sao cho marking xong **trước khi** heap đầy. Ứng dụng có tải đổi đột ngột (cache nạp ồ ạt) làm dự đoán sai, marking bắt đầu muộn, và mixed collection không kịp dọn Old.
- **Vùng dự trữ**: G1 giữ khoảng 10% heap trống (`G1ReservePercent`) làm chỗ chép object, giảm nguy cơ *evacuation failure* (hết chỗ chép giữa chừng). Khi evacuation failure xảy ra, object không chép được ở lại region cũ, và G1 thường phải chạy Full GC ngay sau đó, đúng như dòng `GC(51)` rồi `GC(52)` ở mục 4.2.
- **Humongous object** được cấp thẳng vào một dãy region liên tiếp. Nếu nó chết sớm và là mảng không chứa tham chiếu (`byte[]`, `long[]`), G1 có thể dọn ngay ở Young GC kế tiếp; các trường hợp khác phải chờ chu kỳ marking. Dãy region liên tiếp cũng khó tìm khi heap phân mảnh, một nguồn khác của Full GC.

### 3.3 ZGC: gần như mọi thứ chạy đồng thời

ZGC (sẵn sàng cho production từ JDK 15) nhắm pause **dưới 1 ms** và **không tăng theo kích thước heap** (hỗ trợ tới 16 TB). Mọi việc tốn thời gian đều chạy song song với ứng dụng:

1. **Pause Mark Start (STW rất ngắn)**: đồng bộ, chuẩn bị đánh dấu.
2. **Concurrent Mark**: lần theo tham chiếu, đánh dấu object sống, song song với ứng dụng. Từ JDK 16, cả việc quét stack của thread cũng chạy song song.
3. **Pause Mark End (STW rất ngắn)**.
4. **Concurrent Relocate**: chép object sống từ các vùng nhiều rác sang vùng mới **trong lúc ứng dụng vẫn đang đọc chúng**.

Bước 4 nghe như không thể: nếu object đang bị dời đi, ứng dụng đọc tham chiếu cũ thì sao? ZGC dùng hai kỹ thuật:

- **Colored pointer**: một số bit trong con trỏ 64-bit lưu trạng thái GC của tham chiếu đó (đã đánh dấu chưa, đã cập nhật địa chỉ mới chưa).
- **Load barrier**: mỗi lần ứng dụng đọc một tham chiếu từ heap, JIT chèn một kiểm tra nhỏ. Nếu bit màu cho thấy tham chiếu đã lỗi thời, barrier tìm địa chỉ mới, **sửa luôn tham chiếu đó** (self-healing) rồi trả về. Lần đọc sau đi nhanh.

```text
 Ứng dụng đọc order.customer
         |
   load barrier: bit màu "tốt"?
     |có                    |không
     v                      v
  dùng ngay        tìm địa chỉ mới, chép object nếu cần,
                   sửa tham chiếu trong order, rồi dùng
```

Các chi tiết khác của ZGC:

- **Page thay cho region cố định:** ZGC chia heap thành page nhỏ (2 MB, cho object nhỏ), trung bình (32 MB) và page lớn riêng cho từng object rất lớn. Không có khái niệm humongous gây rắc rối như G1.
- **Khi nào bắt đầu một chu kỳ:** ZGC không đợi heap đầy. Nó ước lượng tốc độ cấp phát và thời gian một chu kỳ, rồi bắt đầu đủ sớm để thu hồi xong trước khi hết chỗ (quy tắc *allocation rate*), cộng các chu kỳ chủ động khi ứng dụng rảnh (*proactive*) và theo hẹn giờ nếu cấu hình `ZCollectionInterval`. `-XX:SoftMaxHeapSize` cho ZGC một mục tiêu mềm thấp hơn `-Xmx`: cố giữ heap dưới mức đó, chỉ vượt khi cần để tránh stall.
- **Bộ nhớ trông lớn hơn thực tế ở ZGC cũ:** ZGC không phân thế hệ ánh xạ cùng vùng heap vào ba dải địa chỉ ảo (multi-mapping) để dùng bit màu, nên công cụ đo RSS có thể báo gấp ba heap thật. Generational ZGC không dùng cơ chế này nữa.
- **Shenandoah** (Red Hat) đạt mục tiêu tương tự bằng cách khác: cũng dời object song song và dùng barrier khi đọc tham chiếu, nhưng không dùng bit màu trong con trỏ. Có trong các bản OpenJDK của nhiều nhà cung cấp; JDK 25 đưa chế độ phân thế hệ của Shenandoah thành chính thức.

### 3.4 Generational ZGC

ZGC ban đầu thu gom **toàn bộ heap** mỗi chu kỳ, kể cả khi đa số rác nằm ở object mới. JDK 21 thêm **Generational ZGC** (JEP 439, bật bằng `-XX:+UseZGC -XX:+ZGenerational`), tách Young và Old để thu gom Young thường xuyên và rẻ, giống ý tưởng của G1 nhưng vẫn đồng thời. Chế độ này dùng thêm **store barrier** bên cạnh load barrier. Từ JDK 23 generational là mặc định khi bật ZGC, và JDK 24 gỡ hẳn chế độ không phân thế hệ.

Với service web tạo nhiều object ngắn hạn, Generational ZGC giảm đáng kể CPU và nhu cầu headroom so với ZGC cũ.

### 3.5 Cái giá của ZGC

- **CPU**: barrier trên mỗi lần đọc tham chiếu và các thread GC chạy song song làm giảm throughput so với G1, thường vài phần trăm tới hơn mười phần trăm tuỳ workload.
- **Headroom**: GC chạy song song với ứng dụng, nên ứng dụng tiếp tục cấp phát trong lúc GC đang thu hồi. Nếu cấp phát nhanh hơn thu hồi và heap cạn, thread ứng dụng bị **chặn lại chờ** (**Allocation Stall**). Một allocation stall có thể dài hơn nhiều so với pause của G1.
- **Bộ nhớ**: với heap nhỏ, ZGC thường cần nhiều RAM hơn G1 để đạt cùng hiệu quả.

### 3.6 Chọn bộ thu gom: bảng so sánh

| Tiêu chí | Parallel | G1 | ZGC (generational) |
|---|---|---|---|
| Pause điển hình | Hàng trăm ms tới giây, tăng theo heap | Hàng chục ms, bám `MaxGCPauseMillis` | Dưới 1 ms, không tăng theo heap |
| Throughput | Cao nhất | Cao | Thấp hơn G1 vài phần trăm tới hơn mười phần trăm |
| Bộ nhớ cần thêm | Ít nhất | Remembered set: vài phần trăm | Cần headroom lớn hơn để tránh allocation stall |
| CPU cần dư | Không | Một ít cho marking | Đáng kể cho các thread GC chạy song song |
| Heap phù hợp | Nhỏ tới trung bình | Vài trăm MB tới vài chục GB | Vài GB tới hàng TB |
| Hợp với | Job batch, xử lý dữ liệu, chỉ cần xong nhanh | Mặc định hợp lý cho đa số service | API có SLO độ trễ chặt, heap lớn |

Cách dùng bảng: bắt đầu bằng G1 (mặc định), đo. Chỉ đổi khi số liệu cho thấy GC là nguyên nhân: pause G1 vượt ngân sách độ trễ dù đã đủ heap thì thử ZGC; job batch mà throughput quan trọng hơn pause thì thử Parallel. Đổi bộ thu gom mà không đo trước và sau thường chỉ đổi vấn đề này lấy vấn đề khác.

## 4. Sử dụng trong thực tế

Phần này áp dụng vào search API của ShopNow: bật log, đo, tuning G1, rồi thử ZGC.

### 4.1 Bật GC log

Luôn bật GC log ở production; chi phí rất nhỏ. Đoạn cấu hình dưới đây ghi log có thời gian, xoay vòng 5 file mỗi file 20 MB:

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
     -XX:+UseG1GC -Xms8g -Xmx8g -jar search-service.jar
```

Tag `safepoint` giúp phân biệt pause do GC với pause do các safepoint khác (bài chẩn đoán JVM production đi sâu hơn).

### 4.2 Đọc GC log của G1

Log của ShopNow trong khoảng có gai latency:

```text
[120.4s][info][gc] GC(41) Pause Young (Normal) (G1 Evacuation Pause) 5120M->3210M(8192M) 38.2ms
[151.1s][info][gc] GC(42) Pause Young (Normal) (G1 Evacuation Pause) 5180M->3390M(8192M) 182.7ms
[152.0s][info][gc] GC(43) Pause Young (Concurrent Start) (G1 Humongous Allocation) 5900M->4100M(8192M) 96.1ms
[158.3s][info][gc] GC(44) Pause Young (Mixed) (G1 Evacuation Pause) 6300M->4800M(8192M) 241.5ms
[201.7s][info][gc] GC(51) Pause Young (Normal) (G1 Evacuation Pause) (Evacuation Failure) 7900M->7800M(8192M) 310.4ms
[203.2s][info][gc] GC(52) Pause Full (G1 Compaction Pause) 8150M->3600M(8192M) 2104.9ms
```

Cách đọc từng dòng: số thứ tự GC, loại pause, nguyên nhân, heap trước → sau (tổng heap), thời gian dừng. Từ log này:

1. Sau mỗi lần GC, heap còn khoảng **3,2–3,6 GB**: đó là xấp xỉ live set.
2. Young pause tăng từ 38 ms lên 182 ms: nhiều object sống sót qua Young (cache đang nạp thêm sản phẩm).
3. `G1 Humongous Allocation`: có object lớn, kích hoạt marking sớm.
4. `Evacuation Failure` rồi `Pause Full` 2,1 giây: G1 hết chỗ để chép object; đây là thủ phạm của sự cố health check.

### 4.3 Tuning kích thước heap

Quy tắc khởi điểm thường dùng (kinh nghiệm, cần kiểm chứng trên tải thật): heap khoảng **3–4 lần live set** cho G1, để Young có chỗ và marking có thời gian hoàn tất trước khi heap đầy. Live set 3,6 GB nghĩa là heap 8 GB đang **quá chật** cho G1 với tốc độ cấp phát hiện tại.

Đoạn cấu hình dưới đây là bước tuning đầu tiên cho G1. Để ý ba nhóm cờ: heap cố định, mục tiêu pause thấp hơn mặc định, và region lớn hơn để giảm humongous.

```bash
java -XX:+UseG1GC \
     -Xms14g -Xmx14g \
     -XX:+AlwaysPreTouch \
     -XX:MaxGCPauseMillis=100 \
     -XX:G1HeapRegionSize=16m \
     -Xlog:gc*:file=/logs/gc.log:time,uptime:filecount=5,filesize=20m \
     -jar search-service.jar
```

Ý nghĩa từng cờ:

| Cờ | Tác dụng |
|---|---|
| `-Xms14g -Xmx14g` | Heap cố định, không co giãn lúc chạy |
| `-XX:+AlwaysPreTouch` | Cấp sẵn trang nhớ lúc khởi động |
| `-XX:MaxGCPauseMillis=100` | Mục tiêu pause mềm, thấp hơn mặc định 200 ms |
| `-XX:G1HeapRegionSize=16m` | Chỉ object từ 8 MB trở lên mới là humongous (trước đây là từ 2 MB với region 4 MB) |

Giảm `MaxGCPauseMillis` khiến G1 thu nhỏ Young và chạy Young GC thường xuyên hơn: pause ngắn hơn nhưng tổng thời gian GC tăng, throughput giảm. Đặt quá thấp (10–20 ms) G1 không đạt được và chỉ tốn CPU.

Với ShopNow, sau bước này Full GC biến mất và p99 xuống khoảng 130 ms (số liệu minh hoạ), vẫn chưa đạt SLO 100 ms do Young pause khi cache biến động.

### 4.4 Thử ZGC

Đoạn cấu hình dưới đây bật Generational ZGC trên JDK 21. Trên JDK 23 trở lên, bỏ cờ `-XX:+ZGenerational` vì generational đã là mặc định.

```bash
java -XX:+UseZGC -XX:+ZGenerational \
     -Xms14g -Xmx14g \
     -XX:+AlwaysPreTouch \
     -Xlog:gc*:file=/logs/gc.log:time,uptime:filecount=5,filesize=20m \
     -jar search-service.jar
```

ZGC có rất ít tham số cần chỉnh; quan trọng nhất là **kích thước heap** (đủ headroom). Log ZGC cần tìm:

```text
[...][info][gc] GC(120) Major Collection (Proactive) 9012M(64%)->4120M(29%) 1.832s
[...][info][gc] Allocation Stall (http-nio-8080-exec-17) 12.403ms
```

Dòng đầu là một chu kỳ thu gom **đồng thời** 1,8 giây: không phải pause, ứng dụng vẫn chạy. Dòng thứ hai mới là vấn đề: một thread bị chặn 12 ms vì hết heap. Có allocation stall thì tăng heap hoặc giảm allocation rate.

### 4.5 Giảm allocation rate từ code

Tuning GC tốt nhất là tạo ít rác hơn. Hai thay đổi trong search API của ShopNow:

```java
// Trước: mỗi request tạo List trung gian, boxing, và một chuỗi JSON lớn rồi mới ghi ra
List<Long> ids = hits.stream().map(Hit::productId).collect(Collectors.toList());
String json = objectMapper.writeValueAsString(toResponse(ids));
response.getWriter().write(json);

// Sau: dùng mảng nguyên thuỷ và ghi JSON thẳng vào output stream
long[] ids = hits.stream().mapToLong(Hit::productId).toArray();
objectMapper.writeValue(response.getOutputStream(), toResponse(ids));
```

Ghi thẳng vào stream tránh tạo một `String` vài MB cho mỗi response lớn; với region 4 MB, chuỗi từ 2 MB trở lên đã là humongous object. Dùng metric `jvm.gc.memory.allocated` để đo trước và sau.

### 4.6 So sánh G1 và ZGC bằng số liệu

Quyết định chuyển search API sang ZGC cần một phép đo công bằng, không chỉ đọc log:

1. **Cùng điều kiện:** cùng phiên bản ứng dụng, cùng loại máy và giới hạn CPU, cùng kích thước heap, cùng dữ liệu cache sau khi đã làm nóng.
2. **Tải cố định theo tốc độ**, không theo số kết nối: công cụ như `wrk2` hoặc Gatling ở chế độ tốc độ cố định (ví dụ 2.000 request/giây) đo độ trễ tính cả thời gian request **lẽ ra** đã được gửi trong lúc hệ thống bị dừng. Công cụ "gửi request tiếp khi request trước xong" bỏ sót đúng những khoảng pause cần đo (hiện tượng *coordinated omission*).
3. **Chạy đủ lâu** để có nhiều chu kỳ thu gom Old (30–60 phút), không chỉ vài phút đầu.
4. **Ghi lại đủ chỉ số:** p50, p99, p99.9 độ trễ; CPU trung bình của pod; RSS của tiến trình; số lần và tổng thời gian pause; với ZGC, số lần và tổng thời gian allocation stall.

Kết quả của ShopNow (số liệu minh hoạ):

| Chỉ số | G1 (sau tuning mục 4.3) | Generational ZGC |
|---|---|---|
| p50 độ trễ | 18 ms | 19 ms |
| p99 độ trễ | 130 ms | 41 ms |
| p99.9 độ trễ | 310 ms | 62 ms |
| CPU trung bình | 2,1 nhân | 2,4 nhân |
| Pause dài nhất | 240 ms | 0,4 ms |
| Allocation stall | Không áp dụng | 0 |

Đọc kết quả: ZGC đổi khoảng 14% CPU lấy p99 giảm hơn ba lần và đạt SLO 100 ms; p50 gần như không đổi vì phần lớn request không gặp pause nào. Nếu dịch vụ không có SLO ở p99 chặt, phần CPU thêm đó không đáng trả.

### 4.7 GC trong container: CPU quyết định nhiều hơn bạn nghĩ

Số thread GC (mục 3.2) và khả năng chạy song song của ZGC đều phụ thuộc số CPU JVM thấy được. Trong Kubernetes:

1. JVM đọc **giới hạn CPU** của container (`limits.cpu`) để tính số CPU. Pod giới hạn 2 CPU có `ParallelGCThreads=2`, dù máy chủ có 64 nhân. Kiểm tra bằng `jcmd <pid> VM.flags | tr ' ' '\n' | grep -E 'ParallelGCThreads|ConcGCThreads'`.
2. **CPU throttling**: giới hạn CPU được thực thi theo từng khoảng 100 ms. Khi ứng dụng và các thread GC cùng chạy mạnh trong một khoảng, container dùng hết hạn mức và **bị dừng tới hết khoảng đó**: một "pause" vài chục mili giây không hề xuất hiện trong GC log. Metric `container_cpu_cfs_throttled_periods_total` tăng là dấu hiệu.
3. ZGC cần CPU dư để các thread GC chạy song song với ứng dụng. Giới hạn CPU sát mức sử dụng trung bình làm ZGC không theo kịp tốc độ cấp phát, dẫn tới allocation stall, kết quả tệ hơn cả G1.

Cách xử lý thực tế: đặt `limits.cpu` có dư (hoặc không đặt giới hạn CPU, chỉ đặt `requests`, nếu chính sách cụm cho phép), và khi cần, cố định số CPU JVM dùng để tính toán bằng `-XX:ActiveProcessorCount=<n>`. Sau mỗi thay đổi, kiểm tra lại cả GC log lẫn metric throttling: pause trong GC log ngắn mà p99 vẫn cao thường là do throttling.

## 5. Bẫy thường gặp và sự cố

Mỗi sự cố dưới đây có dấu hiệu rõ trong GC log.

### 5.1 Humongous allocation

- **Triệu chứng:** log có nhiều `G1 Humongous Allocation`; marking bắt đầu sớm; heap phân mảnh.
- **Nguyên nhân:** object từ **nửa kích thước region** trở lên (mảng byte lớn, chuỗi JSON lớn, `ArrayList` khổng lồ) được cấp vào các region liền nhau riêng biệt.
- **Cách phát hiện:** `-Xlog:gc+humongous=debug`; JFR sự kiện cấp phát object lớn.
- **Cách sửa:** chia nhỏ hoặc stream dữ liệu; tăng `G1HeapRegionSize`.

### 5.2 Evacuation failure và Full GC

- **Triệu chứng:** `Evacuation Failure` (JDK cũ ghi `To-space exhausted`) rồi `Pause Full` vài giây.
- **Nguyên nhân:** không còn region trống để chép object sống: heap quá chật so với live set, IHOP quá cao nên marking bắt đầu muộn, hoặc leak.
- **Cách phát hiện:** heap sau GC tiến sát tổng heap; live set tăng dần theo thời gian (leak).
- **Cách sửa:** tăng heap; nếu live set tăng mãi thì tìm leak bằng heap dump trước khi tăng heap.

### 5.3 Allocation stall của ZGC

- **Triệu chứng:** p99 xấu đi sau khi chuyển sang ZGC dù không có pause dài trong log.
- **Nguyên nhân:** heap thiếu headroom; ứng dụng cấp phát nhanh hơn ZGC thu hồi.
- **Cách phát hiện:** dòng `Allocation Stall` trong log; JFR sự kiện `ZAllocationStall`.
- **Cách sửa:** tăng heap, giảm allocation rate; trên JDK 21 bật `ZGenerational`.

### 5.4 Cố định kích thước Young

- **Triệu chứng:** pause của G1 dao động mạnh, không bám `MaxGCPauseMillis`.
- **Nguyên nhân:** đặt `-Xmn`, `-XX:NewSize` hoặc `-XX:NewRatio` cố định, làm G1 mất khả năng tự chỉnh Young.
- **Cách sửa:** bỏ các cờ này, chỉ đặt mục tiêu pause.

:::pitfall Tăng heap để "hết GC"
Tăng heap làm GC thưa đi nhưng không làm chúng rẻ hơn, và với leak thì chỉ trì hoãn sự cố. Trên container, heap lớn hơn còn lấy mất chỗ của vùng ngoài heap và dẫn tới OOMKilled. Luôn đo live set và allocation rate trước khi đổi kích thước heap.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Bảng chọn GC theo tình huống:

| Tình huống | Gợi ý |
|---|---|
| Service REST thông thường, heap 2–16 GB, SLO p99 vài trăm ms | **G1** mặc định |
| SLO p99/p999 dưới 100 ms, pause G1 là thủ phạm đã được chứng minh | **ZGC** (generational) |
| Heap rất lớn (vài chục GB trở lên), cache trong bộ nhớ | **ZGC** |
| Batch, ETL, chỉ quan tâm tổng thời gian | **Parallel** |
| Container dưới 1 GB hoặc 1 CPU | **Serial** (JVM thường tự chọn) |
| CPU đã gần bão hoà, không có ngân sách thêm | Tối ưu allocation và tuning G1 trước khi đổi sang ZGC |

**So sánh G1 và ZGC:**

| | G1 | ZGC (generational) |
|---|---|---|
| Pause | Hàng chục tới vài trăm ms, tỉ lệ với object sống | Dưới 1 ms, không phụ thuộc heap |
| Throughput | Cao hơn | Thấp hơn vài % tới hơn 10% |
| Headroom cần | Vừa | Nhiều hơn |
| Số tham số cần chỉnh | Nhiều | Rất ít |
| Sự cố đặc trưng | Humongous, evacuation failure, Full GC | Allocation stall |

## 7. Vận hành production

Phần này là checklist quan sát và quy trình thay đổi GC an toàn.

**Metric cần có** (Micrometer qua Spring Boot Actuator):

| Metric | Ý nghĩa |
|---|---|
| `jvm.gc.pause` (count, max, theo `cause`) | Số lần và độ dài pause |
| `jvm.gc.memory.allocated` | Allocation rate |
| `jvm.gc.memory.promoted` | Lượng object lên Old |
| `jvm.gc.live.data.size` | Live set sau GC Old |
| `jvm.memory.used{area=heap}` | Heap đang dùng |
| CPU của process | Chi phí của GC đồng thời |

Cảnh báo khi: pause max vượt ngân sách latency, live set tăng liên tục qua nhiều ngày (dấu hiệu leak), hoặc có Full GC.

**Quy trình chuyển G1 sang ZGC:**

1. Ghi baseline trên G1: p50/p99/p999, CPU, RSS, tần suất và độ dài pause.
2. Chứng minh gai latency **trùng** với pause GC (đặt GC log và trace cạnh nhau).
3. Canary một phần nhỏ instance với ZGC, heap bằng hoặc lớn hơn 10–20%.
4. So sánh cùng khung giờ tải: p99, CPU tăng bao nhiêu, RSS, `Allocation Stall`.
5. Rollout dần nếu p99 cải thiện và chi phí CPU/RAM chấp nhận được; giữ đường lui về G1.

:::tip Xms bằng Xmx và AlwaysPreTouch
Ở production, đặt `-Xms` bằng `-Xmx` để heap không co giãn lúc chạy, và `-XX:+AlwaysPreTouch` để hệ điều hành cấp sẵn trang nhớ lúc khởi động thay vì lúc đang phục vụ request. Đổi lại, thời gian khởi động tăng với heap lớn.
:::

## 8. Góc phỏng vấn

Câu hỏi GC ở mức Senior thường bắt đầu từ một triệu chứng latency, không phải từ định nghĩa.

:::interview "G1 hay ZGC cho service cần latency thấp?"
Trả lời có cấu trúc: (1) SLO là gì, p99 hay throughput; (2) bằng chứng gai latency trùng pause trong GC log; (3) kích thước heap, live set, allocation rate; (4) G1 bám mục tiêu pause mềm, pause tỉ lệ object sống; ZGC đồng thời bằng colored pointer và load barrier, pause dưới 1 ms nhưng tốn CPU và headroom, sự cố đặc trưng là allocation stall; (5) kế hoạch canary và đo. Bị trừ điểm: "ZGC mới hơn nên tốt hơn" hoặc "ZGC không có pause".
:::

:::interview "Bạn tuning GC cho một service thế nào?"
Bắt đầu bằng đo: bật GC log, lấy live set và allocation rate. Đặt `Xms = Xmx`, heap 3–4 lần live set cho G1; chỉ đặt `MaxGCPauseMillis`, không cố định Young. Xử lý humongous bằng region lớn hơn hoặc sửa code. Giảm allocation từ code trước khi đổi GC. Kiểm tra cùng tải trước và sau mỗi thay đổi, mỗi lần chỉ đổi một tham số.
:::

## Key takeaways

- Pause GC tỉ lệ với lượng object sống phải xử lý, không phải lượng rác.
- G1 chia heap thành region, bám mục tiêu pause mềm 200 ms; sợ humongous object và evacuation failure.
- ZGC làm gần như mọi việc đồng thời, pause dưới 1 ms; trả bằng CPU, headroom và rủi ro allocation stall.
- Generational ZGC có từ JDK 21 (cờ `ZGenerational`), mặc định từ JDK 23.
- Tuning bắt đầu từ GC log: live set, allocation rate; đặt `Xms = Xmx`, không cố định Young của G1.
- Chỉ đổi GC khi chứng minh được gai latency trùng pause GC, và chuyển bằng canary có đo lường.
