---
id: art-jvm-gc-g1-vs-zgc
slug: jvm-gc-g1-vs-zgc
title: "JVM GC: G1 vs ZGC, cơ chế, tuning và cách chọn cho service latency thấp"
summary: "Garbage collector làm gì, G1 và ZGC khác nhau ở đâu, đọc GC log để tìm nguyên nhân pause, cách tuning heap và quy trình chuyển từ G1 sang ZGC an toàn."
topic: java
subtopic: "JVM & GC"
level: advanced
readTimeMin: 33
tags: [gc, g1, zgc, jvm, latency, tuning, gc-log]
updatedAt: 2026-11-27
relatedQuestions: [q-java-05, q-java-21]
relatedArticles: [jvm-memory-and-classloading, jvm-production-diagnostics, java-virtual-threads, jvm-gc-fundamentals]
---

Chọn bộ dọn rác (garbage collector) là một sự đánh đổi giữa **throughput** (lượng việc làm được), **latency** (độ trễ) và **bộ nhớ**; không có bộ nào "tốt nhất" cho mọi trường hợp. Giả sử độ trễ của một API cứ tăng vọt theo chu kỳ. Ở mức Senior, bạn cần đọc được log GC, chứng minh GC có phải thủ phạm không, rồi dựa trên số liệu để quyết định: tinh chỉnh G1, hay chuyển sang ZGC.

## 1. Tổng quan: garbage collector là gì và tại sao cần quan tâm

Mục này giải thích GC làm gì, vì sao nó ảnh hưởng tới latency, và khi nào việc chọn GC thật sự quan trọng.

### 1.1 Vấn đề cần giải quyết

API tìm kiếm sản phẩm của **ShopNow** có độ trễ như sau:

- **p50** (một nửa số request nhanh hơn mức này) khoảng 25 ms;
- **p99** (99% request nhanh hơn mức này) dao động 250–400 ms.

Dashboard còn cho thấy độ trễ vọt lên thành "gai", lặp lại khoảng 30 giây một lần. Service dùng bộ GC tên **G1**, heap 8 GB, trong đó giữ một cache sản phẩm khoảng 3 GB.

Quá trình tìm nguyên nhân:

1. Đội nghi database trước. Nhưng thời điểm truy vấn chậm không khớp với các gai.
2. Đội tăng heap lên 12 GB. Gai thưa hơn, nhưng lại **dài hơn**.
3. Cuối cùng, log GC cho thấy mỗi gai trùng với một lần G1 **dừng ứng dụng** 150–300 ms. Có lúc còn có một lần **Full GC kéo dài 2,1 giây**, khiến load balancer đánh dấu instance là không khoẻ.

API này cam kết (**SLO**) p99 dưới 100 ms. Vì vậy mỗi lần dừng dài như thế khiến mọi request đang xử lý trong khoảng đó vượt mức cam kết.

### 1.2 Garbage collector là gì

**Garbage collector** (GC) là bộ phận của JVM tự tìm những object không còn được dùng và thu hồi bộ nhớ của chúng. Bạn chỉ tạo object bằng `new`, không bao giờ phải tự giải phóng.

Để biết object nào còn được dùng, GC lần theo các tham chiếu từ những **gốc** (GC root), như biến cục bộ trên stack hay field `static`. Trong một số giai đoạn, GC cần **dừng mọi thread của ứng dụng** để nhìn thấy dữ liệu ở một trạng thái nhất quán. Việc dừng này gọi là **stop-the-world**. Khi một lần dừng kéo dài, người dùng thấy nó dưới dạng gai độ trễ.

**Một hình ảnh để dễ nhớ** là dọn vệ sinh một siêu thị đang mở cửa:

| Cách dọn | Trong GC | Đổi lại |
|---|---|---|
| Đóng cửa vài phút, dọn xong mới mở lại | Stop-the-world | Khách phải chờ |
| Dọn trong lúc khách vẫn mua sắm, thỉnh thoảng chỉ chặn trong giây lát | **Concurrent** (chạy đồng thời) | Cần nhiều nhân viên hơn, phối hợp phức tạp hơn |

Phép so sánh đúng ở chỗ: GC chạy đồng thời tốn thêm tài nguyên. Điều nó chưa thể hiện là GC còn có việc **dồn** các object lại cho liền nhau (compact), để bộ nhớ không bị chia thành nhiều khoảng trống vụn.

```text
 Thread ứng dụng: ====request====|  pause  |====request====|p|====
 GC              :                [ dọn  ]                 [ ]
                                  stop-the-world            ngắn
```

### 1.3 Dùng để làm gì

- **Giải thích các gai độ trễ** lặp theo chu kỳ của một API.
- **Chọn bộ GC và kích thước heap** cho từng loại service: API, batch, cache lớn.
- **Chẩn đoán rò rỉ bộ nhớ hoặc thiếu heap** từ log GC.
- **Ước lượng chi phí hạ tầng**, vì GC chạy đồng thời cần thêm CPU và RAM.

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

**Mô hình tư duy**, gồm ba ý nối tiếp nhau:

1. Chi phí của GC phụ thuộc chủ yếu vào **lượng object còn sống** phải xử lý, không phải lượng rác. GC theo thế hệ rẻ vì vùng Young phần lớn là rác: chỉ cần chép số ít object sống rồi bỏ cả vùng cũ.
2. Một lần dừng bị kéo dài khi có **nhiều object sống phải xử lý trong lúc ứng dụng đang đứng yên**.
3. ZGC tránh điều đó bằng cách làm gần như mọi việc **trong khi ứng dụng vẫn chạy**, và trả giá bằng CPU cùng **headroom** (phần heap để trống dự phòng).

## 3. Cơ chế hoạt động

Mục này mô tả từng bước của G1 và ZGC, đủ để hiểu mỗi dòng trong GC log nghĩa là gì.

### 3.1 G1: heap chia thành region

G1 chia heap thành nhiều **region** (ô nhớ) bằng nhau. JVM tự chọn kích thước region theo kích thước heap, sao cho có khoảng 2.048 region. Mỗi region lớn từ 1 đến 32 MB và là luỹ thừa của 2. Từ JDK 18, bạn có thể đặt tay kích thước lớn hơn bằng `-XX:G1HeapRegionSize`.

Mỗi region đóng một vai trò, và vai trò này đổi được qua các chu kỳ:

```text
 +---+---+---+---+---+---+---+---+---+---+---+---+
 | E | E | S | O | O | H | H | O | E |   | O |   |
 +---+---+---+---+---+---+---+---+---+---+---+---+
  E = Eden (object mới)  S = Survivor  O = Old
  H = Humongous (object lớn)  trống = Free
```

Vì Young và Old không phải hai khối liền nhau cố định, G1 có thể **thay đổi kích thước Young** sau mỗi chu kỳ để giữ thời gian dừng quanh mức mục tiêu.

### 3.2 Một chu kỳ của G1

Một chu kỳ đầy đủ gồm bốn giai đoạn. Ký hiệu **STW** nghĩa là ứng dụng bị dừng trong giai đoạn đó.

**1. Young collection (STW).** Khi Eden đầy, G1 dừng ứng dụng. Nó chép các object còn sống trong Eden và Survivor sang region Survivor mới, hoặc lên Old nếu đã đủ "tuổi", rồi giải phóng toàn bộ các region cũ. Thời gian dừng phụ thuộc chủ yếu vào **lượng object sống** phải chép.

**2. Concurrent marking (chạy đồng thời).** Khi heap đạt một ngưỡng gọi là **IHOP** (khởi điểm 45%, mặc định tự điều chỉnh), G1 bắt đầu đánh dấu những object còn sống trong Old **trong lúc ứng dụng vẫn chạy**. Nó dùng thuật toán SATB (snapshot-at-the-beginning).

**3. Remark và Cleanup (STW ngắn).** Hoàn tất việc đánh dấu, và tính xem mỗi region Old chứa bao nhiêu rác.

**4. Mixed collection (STW).** Những lần dọn tiếp theo xử lý Young **kèm thêm** một số region Old có nhiều rác. Tên "Garbage First" đến từ đây: ưu tiên region nhiều rác nhất, để thu hồi được nhiều nhất với ít công nhất.

#### Mục tiêu thời gian dừng

G1 cố giữ mỗi lần dừng dưới `-XX:MaxGCPauseMillis` (mặc định **200 ms**). Đây là **mục tiêu mềm**: G1 điều chỉnh kích thước Young và số region Old trong mỗi mixed collection để đạt được, nhưng không bảo đảm.

#### Remembered set

Muốn dọn riêng một số region, G1 phải biết những tham chiếu nào ở region **khác** đang trỏ vào chúng. Nó lưu thông tin này trong **remembered set**, được cập nhật nhờ **write barrier** (đoạn code nhỏ chạy kèm mỗi khi ứng dụng gán tham chiếu). Việc này tốn thêm một ít CPU và bộ nhớ.

#### Full GC: phương án cuối

Khi mọi cách khác thất bại, ví dụ không còn chỗ để chép object sống, G1 phải chạy **Full GC**: dừng ứng dụng và dồn lại toàn bộ heap. Từ JDK 10, Full GC của G1 dùng nhiều thread, nhưng với heap vài GB vẫn có thể mất hàng giây.

#### Những chi tiết giúp đọc log và tinh chỉnh

**Các giai đoạn bên trong một lần dừng Young** (xem được khi bật `-Xlog:gc+phases=debug`):

| Giai đoạn | Làm gì | Nếu chiếm nhiều thời gian thì |
|---|---|---|
| Pre Evacuate | Chuẩn bị | |
| Merge Heap Roots | Gom remembered set của các region sắp dọn | Remembered set quá lớn, tức có nhiều tham chiếu chéo giữa các region |
| Evacuate Collection Set | Lần theo từ root và **chép object sống**; thường chiếm phần lớn thời gian | Có nhiều object sống |
| Post Evacuate | Dọn dẹp, giải phóng region, xử lý các tham chiếu đặc biệt | |

**Số thread GC:**

- Khi dừng ứng dụng, GC dùng `ParallelGCThreads` thread. Mặc định bằng số CPU nếu không quá 8; nếu nhiều hơn thì bằng 8 cộng 5/8 số CPU vượt quá 8.
- Khi đánh dấu đồng thời, GC dùng `ConcGCThreads` thread, khoảng một phần tư con số trên.
- Cả hai được tính theo số CPU JVM nhìn thấy, có tính giới hạn của container.

**IHOP tự điều chỉnh.** G1 đo thời gian một lần đánh dấu và tốc độ object được chuyển lên Old, rồi chọn thời điểm bắt đầu đánh dấu sao cho xong **trước khi** heap đầy. Nếu tải đổi đột ngột (ví dụ cache được nạp dồn dập), dự đoán bị sai: việc đánh dấu bắt đầu quá muộn, và mixed collection không kịp dọn Old.

**Vùng dự trữ.** G1 để dành khoảng 10% heap (`G1ReservePercent`) làm chỗ chép object, để giảm khả năng bị **evacuation failure** (hết chỗ giữa lúc đang chép). Khi lỗi này xảy ra, những object không chép được phải ở lại region cũ, và nếu bộ nhớ vẫn không đủ, G1 phải chạy Full GC. Đó đúng là chuỗi `GC(51)` rồi `GC(52)` trong log ở mục 4.2.

**Humongous object** (object rất lớn, từ nửa region trở lên) được cấp thẳng vào một dãy region liền nhau. Nếu nó chết sớm và là mảng không chứa tham chiếu (như `byte[]`, `long[]`), G1 có thể dọn nó ngay ở lần dọn Young kế tiếp; trường hợp khác thường phải đợi chu kỳ đánh dấu. Ngoài ra, khi heap bị phân mảnh, tìm được một dãy region liền nhau trở nên khó, đây cũng là một nguồn gây Full GC.

### 3.3 ZGC: gần như mọi thứ chạy đồng thời

ZGC (dùng được cho production từ JDK 15) đặt mục tiêu mỗi lần dừng **dưới 1 ms**, và thời gian dừng **không tăng theo kích thước heap** (hỗ trợ heap tới 16 TB). Mọi việc tốn thời gian đều chạy đồng thời với ứng dụng.

Các giai đoạn chính của một chu kỳ:

| Giai đoạn | Ứng dụng có bị dừng? | Làm gì |
|---|---|---|
| Pause Mark Start | Dừng rất ngắn | Đồng bộ, chuẩn bị đánh dấu |
| Concurrent Mark | Không | Lần theo tham chiếu và đánh dấu object sống. Từ JDK 16, cả việc quét stack của thread cũng làm đồng thời |
| Pause Mark End | Dừng rất ngắn | Chốt kết quả đánh dấu |
| Chuẩn bị dời object | Không | Chọn những vùng có nhiều rác |
| Pause Relocate Start | Dừng rất ngắn | Bắt đầu giai đoạn dời |
| Concurrent Relocate | Không | Chép object sống từ các vùng đã chọn sang vùng mới, **trong khi ứng dụng vẫn đang đọc chúng** |

Giai đoạn cuối nghe có vẻ không thể làm được: đang dời một object, mà ứng dụng đọc theo địa chỉ cũ thì sao? ZGC giải quyết bằng hai kỹ thuật.

**Colored pointer** (con trỏ có "màu"). Một số bit trong con trỏ 64 bit được dùng để ghi trạng thái GC của chính tham chiếu đó, ví dụ đã được đánh dấu chưa, địa chỉ đã được cập nhật chưa.

**Load barrier** (đoạn kiểm tra chạy kèm khi đọc). Mỗi lần ứng dụng đọc một tham chiếu từ heap, một đoạn kiểm tra nhỏ do JIT chèn vào sẽ chạy:

1. Xem các bit màu của tham chiếu.
2. Nếu tham chiếu còn hợp lệ, dùng luôn.
3. Nếu đã lỗi thời, tìm địa chỉ mới của object, rồi **sửa luôn tham chiếu đó** (gọi là self-healing).
4. Lần đọc sau đi theo đường nhanh.

```text
 Ứng dụng đọc order.customer
         |
   load barrier: bit màu "tốt"?
     |có                    |không
     v                      v
  dùng ngay        tìm địa chỉ mới, chép object nếu cần,
                   sửa tham chiếu trong order, rồi dùng
```

#### Một số khác biệt khác của ZGC

**Page thay cho region cố định.** ZGC chia heap thành các **page** nhiều cỡ: page nhỏ 2 MB cho object nhỏ, page trung bình cho object cỡ vừa, và page lớn dành riêng cho mỗi object rất lớn. Nó không gặp rắc rối kiểu humongous như G1.

**Khi nào bắt đầu một chu kỳ.** ZGC không đợi heap đầy. Nó ước lượng tốc độ cấp phát và thời gian cần cho một chu kỳ, rồi bắt đầu đủ sớm để thu hồi xong trước khi hết chỗ (trong log là nguyên nhân kiểu *allocation rate*). Ngoài ra còn có chu kỳ chủ động (*proactive*) khi thích hợp, và chu kỳ theo hẹn giờ nếu cấu hình `ZCollectionInterval`. Cờ `-XX:SoftMaxHeapSize` đặt một mục tiêu mềm thấp hơn `-Xmx`: ZGC cố giữ heap dưới mức đó, và chỉ vượt qua khi cần để tránh thread phải chờ.

**Số đo bộ nhớ ở ZGC kiểu cũ.** Bản ZGC không chia thế hệ ánh xạ cùng một vùng heap vào ba dải địa chỉ ảo khác nhau để phục vụ các bit màu. Vì vậy công cụ đo RSS có thể báo số lớn gấp nhiều lần heap thật. Generational ZGC không dùng cách này nữa.

**Shenandoah** (do Red Hat phát triển) theo đuổi cùng mục tiêu bằng cách khác: cũng dời object đồng thời và dùng barrier, nhưng không dùng bit màu trong con trỏ. Nó có trong bản OpenJDK của nhiều nhà cung cấp; tới JDK 25, chế độ chia thế hệ của Shenandoah trở thành chính thức.

### 3.4 Generational ZGC

Ban đầu, mỗi chu kỳ ZGC xử lý **toàn bộ heap**, kể cả khi phần lớn rác nằm trong những object mới tạo. JDK 21 bổ sung **Generational ZGC** (JEP 439): chia thành Young và Old, để dọn Young thường xuyên với chi phí thấp. Ý tưởng giống G1, nhưng vẫn chạy đồng thời. Chế độ này dùng thêm **store barrier** (đoạn kiểm tra khi ghi) bên cạnh load barrier.

Cách bật thay đổi theo phiên bản:

| Phiên bản | Cách dùng |
|---|---|
| JDK 21–22 | `-XX:+UseZGC -XX:+ZGenerational` |
| JDK 23 | `-XX:+UseZGC`; chia thế hệ đã là mặc định |
| JDK 24 trở đi | Chỉ còn chế độ chia thế hệ |

Với một service web tạo ra rất nhiều object sống ngắn, Generational ZGC giảm đáng kể lượng CPU và lượng headroom cần có so với ZGC cũ.

### 3.5 Cái giá của ZGC

Thời gian dừng cực ngắn không miễn phí. Có ba khoản phải trả:

**CPU.** Barrier chạy ở mỗi lần đọc tham chiếu, và các thread GC chạy song song với ứng dụng. Vì vậy thông lượng thường thấp hơn G1, mức chênh lệch tuỳ loại tải, có thể từ vài phần trăm tới hơn mười phần trăm.

**Headroom.** Trong lúc GC đang thu hồi, ứng dụng vẫn tiếp tục cấp phát. Nếu cấp phát nhanh hơn thu hồi và heap hết chỗ, thread của ứng dụng phải **đứng chờ**, gọi là **Allocation Stall**. Một lần stall có thể dài hơn rất nhiều so với một lần dừng thông thường.

**Bộ nhớ.** Với heap nhỏ, ZGC thường cần nhiều RAM hơn G1 để đạt cùng hiệu quả.

### 3.6 Chọn bộ thu gom: bảng so sánh

| Tiêu chí | Parallel | G1 | ZGC (generational) |
|---|---|---|---|
| Pause điển hình | Hàng trăm ms tới giây, tăng theo heap | Hàng chục ms, bám `MaxGCPauseMillis` | Dưới 1 ms, không tăng theo heap |
| Throughput | Cao nhất | Cao | Thấp hơn G1 vài phần trăm tới hơn mười phần trăm |
| Bộ nhớ cần thêm | Ít nhất | Remembered set: vài phần trăm | Cần headroom lớn hơn để tránh allocation stall |
| CPU cần dư | Không | Một ít cho marking | Đáng kể cho các thread GC chạy song song |
| Heap phù hợp | Nhỏ tới trung bình | Vài trăm MB tới vài chục GB | Vài GB tới hàng TB |
| Hợp với | Job batch, xử lý dữ liệu, chỉ cần xong nhanh | Mặc định hợp lý cho đa số service | API có SLO độ trễ chặt, heap lớn |

**Cách dùng bảng:**

1. Bắt đầu bằng G1 (mặc định) và đo.
2. Chỉ đổi khi số liệu cho thấy GC là nguyên nhân:
   - G1 đã đủ heap mà thời gian dừng vẫn vượt mức cho phép: thử ZGC;
   - job batch cần thông lượng hơn là thời gian dừng ngắn: thử Parallel.

Đổi bộ GC mà không đo trước và sau thường chỉ là đổi vấn đề này lấy vấn đề khác.

## 4. Sử dụng trong thực tế

Phần này áp dụng vào search API của ShopNow: bật log, đo, tuning G1, rồi thử ZGC.

### 4.1 Bật GC log

Mọi phân tích đều bắt đầu từ log GC, nên hãy luôn bật nó trên production; chi phí rất nhỏ. Cấu hình dưới đây ghi log kèm thời gian, và xoay vòng 5 file, mỗi file 20 MB:

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
     -XX:+UseG1GC -Xms8g -Xmx8g -jar search-service.jar
```

Tag `safepoint` giúp phân biệt lần dừng do GC với lần dừng vì lý do khác (bài Chẩn đoán JVM production nói kỹ hơn).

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

Mỗi dòng gồm, theo thứ tự: số thứ tự lần GC, loại lần dừng, nguyên nhân, mức heap trước và sau (kèm tổng heap trong ngoặc), và thời gian dừng.

Đoạn log này kể một câu chuyện:

**1. Ước lượng live set** (lượng dữ liệu thật sự còn sống). Con số đáng tin nhất là sau lần `Pause Full`, khi mọi rác đã được dọn: khoảng **3,6 GB**. Mức heap sau các lần dọn Young (từ 3,2 GB tăng dần tới 7,8 GB) còn gồm cả rác đang nằm trong Old chưa được dọn, nên không được coi là live set.

**2. Lần dừng Young dài dần**, từ 38 ms lên 182 ms. Lý do là nhiều object sống sót qua Young hơn (cache đang nạp thêm sản phẩm).

**3. `G1 Humongous Allocation`:** có object rất lớn được cấp phát, làm G1 khởi động việc đánh dấu.

**4. Heap sau GC tăng dần** (4,1, rồi 4,8, rồi 7,8 GB): G1 dọn Old không kịp so với tốc độ nó đầy lên.

**5. `Evacuation Failure` rồi `Pause Full` 2,1 giây:** G1 hết chỗ để chép object. Đây chính là thủ phạm của sự cố kiểm tra sức khoẻ.

### 4.3 Tuning kích thước heap

Một quy tắc khởi điểm hay dùng (dựa trên kinh nghiệm, phải kiểm chứng trên tải thật): với G1, heap bằng khoảng **3–4 lần live set**. Phần dư giúp Young đủ rộng, và việc đánh dấu có đủ thời gian hoàn tất trước khi heap đầy. Live set 3,6 GB cho thấy heap 8 GB đang **quá chật** so với tốc độ cấp phát hiện tại.

Có thể bạn thắc mắc: ở mục 1.1, tăng heap lên 12 GB làm gai dài hơn kia mà? Lần đó chỉ tăng heap. Có thêm chỗ, G1 có thể chọn Young lớn hơn, và mục tiêu dừng vẫn là 200 ms. Lần này, tăng heap đi kèm việc hạ mục tiêu thời gian dừng.

Cấu hình dưới đây là bước tinh chỉnh đầu tiên. Hãy để ý ba nhóm cờ: cố định kích thước heap, hạ mục tiêu thời gian dừng, và tăng kích thước region để bớt humongous object.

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
| `-Xms14g -Xmx14g` | Giữ heap cố định, không co giãn khi đang chạy |
| `-XX:+AlwaysPreTouch` | Cấp sẵn bộ nhớ thật cho heap ngay lúc khởi động |
| `-XX:MaxGCPauseMillis=100` | Mục tiêu dừng mềm, thấp hơn mức mặc định 200 ms |
| `-XX:G1HeapRegionSize=16m` | Chỉ object từ 8 MB trở lên mới là humongous (với region 4 MB như trước, ngưỡng là 2 MB) |

Hai lưu ý:

- **Heap lớn hơn cần máy hoặc pod lớn hơn.** Giới hạn bộ nhớ của pod phải đủ cho 14 GB heap cộng thêm phần ngoài heap (xem bài Bộ nhớ JVM).
- **Hạ `MaxGCPauseMillis` có giá của nó.** G1 sẽ thu nhỏ Young và dọn thường xuyên hơn: mỗi lần dừng ngắn hơn, nhưng tổng thời gian GC tăng và thông lượng giảm. Đặt quá thấp (10–20 ms), G1 không đạt nổi mà chỉ tốn thêm CPU.

Sau bước này, ShopNow không còn Full GC, và p99 xuống khoảng 130 ms (số liệu minh hoạ). Mức này vẫn chưa đạt SLO 100 ms, vì lần dừng Young còn dài khi cache biến động.

### 4.4 Thử ZGC

Bước tiếp theo là thử ZGC. Cấu hình dưới đây bật Generational ZGC trên JDK 21. Từ JDK 23, bỏ cờ `-XX:+ZGenerational` vì chia thế hệ đã là mặc định.

```bash
java -XX:+UseZGC -XX:+ZGenerational \
     -Xms14g -Xmx14g \
     -XX:+AlwaysPreTouch \
     -Xlog:gc*:file=/logs/gc.log:time,uptime:filecount=5,filesize=20m \
     -jar search-service.jar
```

ZGC có rất ít tham số cần chỉnh, quan trọng nhất là **kích thước heap**, sao cho đủ headroom. Hai loại dòng log cần phân biệt (đã rút gọn):

```text
[...][info][gc] GC(120) Major Collection (Proactive) 9012M(64%)->4120M(29%) 1.832s
[...][info][gc] Allocation Stall (http-nio-8080-exec-17) 12.403ms
```

| Dòng log | Ý nghĩa | Có đáng lo không |
|---|---|---|
| `Major Collection ... 1.832s` | Một chu kỳ dọn **đồng thời** kéo dài 1,8 giây. Đây không phải thời gian dừng; ứng dụng vẫn chạy | Bình thường |
| `Allocation Stall (...) 12.403ms` | Một thread phải đứng chờ 12 ms vì heap hết chỗ | **Có.** Cần tăng heap hoặc giảm tốc độ cấp phát |

### 4.5 Giảm allocation rate từ code

Cách tinh chỉnh GC hiệu quả thường là **tạo ít rác hơn**. Dưới đây là hai thay đổi trong search API của ShopNow:

```java
// Trước: mỗi request tạo List trung gian, boxing, và một chuỗi JSON lớn rồi mới ghi ra
List<Long> ids = hits.stream().map(Hit::productId).collect(Collectors.toList());
String json = objectMapper.writeValueAsString(toResponse(ids));
response.getWriter().write(json);

// Sau: dùng mảng nguyên thuỷ và ghi JSON thẳng vào output stream
long[] ids = hits.stream().mapToLong(Hit::productId).toArray();
objectMapper.writeValue(response.getOutputStream(), toResponse(ids));
```

| Thay đổi | Lợi ích |
|---|---|
| Dùng `long[]` qua `mapToLong` thay vì `List<Long>` | Không phải tạo object `Long` cho từng phần tử |
| Ghi JSON thẳng vào output stream | Không phải tạo một `String` vài MB cho mỗi response lớn. Với region 4 MB, một mảng từ 2 MB trở lên đã là humongous object |

Đo hiệu quả bằng metric `jvm.gc.memory.allocated` trước và sau khi sửa.

### 4.6 So sánh G1 và ZGC bằng số liệu

Quyết định chuyển sang ZGC cần một **phép đo công bằng**, chỉ đọc log là chưa đủ:

**1. Cùng điều kiện:** cùng phiên bản ứng dụng, cùng loại máy và giới hạn CPU, cùng kích thước heap, cache đã được làm nóng với cùng dữ liệu.

**2. Bắn tải theo tốc độ cố định**, ví dụ 2.000 request/giây, bằng `wrk2` hoặc Gatling ở chế độ này. Khi đo, độ trễ của một request được tính từ lúc nó **lẽ ra phải được gửi**. Công cụ kiểu "xong request trước mới gửi request sau" sẽ ngừng gửi đúng lúc hệ thống bị dừng, nên bỏ sót chính những khoảng cần đo. Lỗi đo này gọi là **coordinated omission**.

**3. Chạy đủ lâu** (30–60 phút) để có nhiều chu kỳ dọn Old, không chỉ vài phút đầu.

**4. Ghi lại đủ số liệu:** độ trễ p50, p99, p99.9; CPU trung bình của pod; RSS của tiến trình; số lần và tổng thời gian dừng; với ZGC thêm số lần và tổng thời gian allocation stall.

Kết quả của ShopNow (số liệu minh hoạ):

| Chỉ số | G1 (sau tuning mục 4.3) | Generational ZGC |
|---|---|---|
| p50 độ trễ | 18 ms | 19 ms |
| p99 độ trễ | 130 ms | 41 ms |
| p99.9 độ trễ | 310 ms | 62 ms |
| CPU trung bình | 2,1 nhân | 2,4 nhân |
| Pause dài nhất | 240 ms | 0,4 ms |
| Allocation stall | Không áp dụng | 0 |

**Đọc kết quả:**

- ZGC tốn thêm khoảng 14% CPU, đổi lại p99 giảm hơn ba lần và đạt SLO 100 ms.
- p50 gần như không đổi, vì phần lớn request vốn không gặp lần dừng nào.
- Nếu service không có yêu cầu chặt ở p99, phần CPU tăng thêm đó không đáng để trả.

### 4.7 GC trong container: CPU quyết định nhiều hơn bạn nghĩ

Số thread GC (mục 3.2) và khả năng chạy đồng thời của ZGC đều phụ thuộc vào số CPU mà JVM nhìn thấy. Trong Kubernetes có ba điều cần biết.

**1. JVM tính số CPU theo giới hạn của container** (`limits.cpu`). Pod giới hạn 2 CPU có `ParallelGCThreads=2`, cho dù máy chủ có 64 nhân. Kiểm tra bằng lệnh `jcmd <pid> VM.flags | tr ' ' '\n' | grep -E 'ParallelGCThreads|ConcGCThreads'`.

**2. CPU throttling** (bị bóp CPU). Giới hạn CPU được áp theo từng chu kỳ, thường là 100 ms. Khi ứng dụng và các thread GC cùng chạy mạnh, container có thể dùng hết phần được cấp trước khi chu kỳ kết thúc, và **bị tạm dừng cho tới hết chu kỳ**. Bạn có một lần "dừng" hàng chục ms mà log GC **không ghi lại** như một lần dừng do GC. Dấu hiệu là metric `container_cpu_cfs_throttled_periods_total` tăng.

**3. ZGC cần CPU dư** để thread GC chạy song song với ứng dụng. Nếu đặt giới hạn CPU sát với mức dùng trung bình, ZGC không theo kịp tốc độ cấp phát và gây allocation stall, kết quả còn tệ hơn G1.

**Cách xử lý:**

- Đặt `limits.cpu` có phần dư. Nếu chính sách của cụm cho phép, có thể chỉ đặt `requests` mà không đặt giới hạn CPU.
- Khi cần, cố định số CPU JVM dùng để tính toán bằng `-XX:ActiveProcessorCount=<n>`. Cờ này không cấp thêm CPU thật.
- Sau mỗi thay đổi, kiểm tra cả log GC lẫn metric throttling. Nếu thời gian dừng trong log GC ngắn mà p99 vẫn cao, throttling là một nghi phạm đáng kiểm tra.

## 5. Bẫy thường gặp và sự cố

Mỗi sự cố dưới đây có dấu hiệu rõ trong GC log.

### 5.1 Humongous allocation

- **Triệu chứng:** log có nhiều dòng `G1 Humongous Allocation`; việc đánh dấu bắt đầu sớm; heap bị phân mảnh.
- **Nguyên nhân:** những object từ **nửa region** trở lên (mảng byte lớn, chuỗi JSON lớn, mảng bên trong một `ArrayList` khổng lồ) phải được cấp vào các region liền nhau dành riêng.
- **Cách phát hiện:** bật `-Xlog:gc+humongous=debug`; dùng JFR để xem sự kiện cấp phát object lớn.
- **Cách sửa:** chia nhỏ hoặc xử lý dữ liệu theo dòng; tăng `G1HeapRegionSize`.

### 5.2 Evacuation failure và Full GC

- **Triệu chứng:** log có `Evacuation Failure` (JDK cũ ghi là `To-space exhausted`), sau đó là `Pause Full` kéo dài vài giây.
- **Nguyên nhân:** không còn region trống để chép object sống. Có ba khả năng: heap quá chật so với live set; việc đánh dấu bắt đầu muộn vì IHOP quá cao; hoặc rò rỉ bộ nhớ.
- **Cách phát hiện:** mức heap sau GC tiến sát tổng heap. Nếu live set tăng dần theo thời gian thì nghi rò rỉ.
- **Cách sửa:** tăng heap. Nhưng nếu live set cứ tăng mãi, hãy dùng heap dump tìm chỗ rò rỉ **trước khi** tăng heap.

### 5.3 Allocation stall của ZGC

- **Triệu chứng:** chuyển sang ZGC xong, p99 lại tệ đi, dù log không có lần dừng nào dài.
- **Nguyên nhân:** heap thiếu headroom, hoặc ZGC thiếu CPU, nên ứng dụng cấp phát nhanh hơn tốc độ thu hồi.
- **Cách phát hiện:** có dòng `Allocation Stall` trong log, hoặc sự kiện JFR `ZAllocationStall`.
- **Cách sửa:** tăng heap, giảm tốc độ cấp phát, bảo đảm đủ CPU; trên JDK 21 nhớ bật `ZGenerational`.

### 5.4 Cố định kích thước Young

- **Triệu chứng:** thời gian dừng của G1 dao động mạnh và không bám được `MaxGCPauseMillis`.
- **Nguyên nhân:** cấu hình cố định kích thước Young bằng `-Xmn`, `-XX:NewSize` hoặc `-XX:NewRatio`, nên G1 không còn tự điều chỉnh được Young.
- **Cách phát hiện:** xem lại toàn bộ cờ JVM đang chạy (`jcmd <pid> VM.flags`), kể cả biến môi trường như `JAVA_TOOL_OPTIONS`.
- **Cách sửa:** bỏ các cờ đó, chỉ đặt mục tiêu thời gian dừng.

:::pitfall Tăng heap để "hết GC"
Tăng heap làm GC xảy ra thưa hơn, nhưng không làm mỗi lần dọn rẻ đi. Nếu đang rò rỉ thì nó chỉ trì hoãn sự cố. Trong container, heap lớn hơn còn lấy mất chỗ của phần ngoài heap, và có thể dẫn tới OOMKilled.

Hãy luôn đo live set và tốc độ cấp phát trước khi đổi kích thước heap.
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

Nên đặt cảnh báo cho ba tình huống:

- lần dừng dài nhất vượt mức độ trễ cho phép;
- live set tăng liên tục qua nhiều ngày (dấu hiệu rò rỉ);
- có Full GC.

**Quy trình chuyển G1 sang ZGC:**

1. Ghi baseline trên G1: p50/p99/p999, CPU, RSS, tần suất và độ dài pause.
2. Chứng minh gai latency **trùng** với pause GC (đặt GC log và trace cạnh nhau).
3. Canary một phần nhỏ instance với ZGC, heap bằng hoặc lớn hơn 10–20%.
4. So sánh cùng khung giờ tải: p99, CPU tăng bao nhiêu, RSS, `Allocation Stall`.
5. Rollout dần nếu p99 cải thiện và chi phí CPU/RAM chấp nhận được; giữ đường lui về G1.

:::tip Xms bằng Xmx và AlwaysPreTouch
Với service cần độ trễ ổn định trên production, nên đặt `-Xms` bằng `-Xmx` để heap không co giãn khi đang chạy.

Kèm theo `-XX:+AlwaysPreTouch` để hệ điều hành cấp bộ nhớ ngay lúc khởi động, thay vì trong lúc đang phục vụ request. Cái giá là khởi động lâu hơn khi heap lớn.
:::

## 8. Góc phỏng vấn

Câu hỏi GC ở mức Senior thường bắt đầu từ một triệu chứng latency, không phải từ định nghĩa.

:::interview "G1 hay ZGC cho service cần latency thấp?"
**Đừng chọn ngay.** Trả lời theo thứ tự:

1. Mục tiêu là gì: độ trễ p99 hay thông lượng?
2. Có bằng chứng gai độ trễ **trùng** với lần dừng trong log GC không?
3. Kích thước heap, live set và tốc độ cấp phát là bao nhiêu?
4. So sánh cơ chế: G1 bám một mục tiêu dừng mềm, thời gian dừng phụ thuộc lượng object sống. ZGC làm đồng thời nhờ colored pointer và load barrier, dừng dưới 1 ms nhưng tốn thêm CPU và headroom, sự cố đặc trưng là allocation stall.
5. Kế hoạch triển khai thử trên một phần instance (canary) và đo.

**Câu trả lời bị trừ điểm:** "ZGC mới hơn nên tốt hơn", hoặc "ZGC không hề dừng ứng dụng".
:::

:::interview "Bạn tuning GC cho một service thế nào?"
**Các bước:**

1. Đo trước: bật log GC, xác định live set và tốc độ cấp phát.
2. Đặt `Xms` bằng `Xmx`; với G1, bắt đầu với heap khoảng 3–4 lần live set.
3. Chỉ đặt `MaxGCPauseMillis`, không cố định kích thước Young.
4. Xử lý humongous bằng region lớn hơn hoặc sửa code.
5. Giảm cấp phát từ code trước khi nghĩ tới đổi bộ GC.

**Nguyên tắc:** mỗi lần chỉ đổi một thứ, và so sánh trước, sau ở cùng mức tải.
:::

## Key takeaways

- Pause của G1 phụ thuộc chủ yếu lượng object sống phải chép, không phải lượng rác.
- G1 chia heap thành region, bám mục tiêu pause mềm 200 ms; sợ humongous object và evacuation failure.
- ZGC làm gần như mọi việc đồng thời, pause dưới 1 ms; trả bằng CPU, headroom và rủi ro allocation stall.
- Generational ZGC có từ JDK 21 (cờ `ZGenerational`), mặc định từ JDK 23.
- Tuning bắt đầu từ GC log: live set, allocation rate; đặt `Xms = Xmx`, không cố định Young của G1.
- Chỉ đổi GC khi chứng minh được gai latency trùng pause GC, và chuyển bằng canary có đo lường.
