---
id: art-jvm-gc-fundamentals
slug: jvm-gc-fundamentals
title: "Garbage Collection cơ bản: GC root, thế hệ Young/Old và stop-the-world"
summary: "GC xác định object nào là rác ra sao, vì sao heap chia thành Young và Old, minor/major/full GC khác nhau thế nào, stop-the-world là gì và JVM có những bộ thu gom nào."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 26
tags: [gc, gc-root, generational, young-gen, old-gen, stop-the-world, garbage-collector]
updatedAt: 2026-11-12
relatedQuestions: [q-java-33]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc]
---

Java không có `free()`: bạn tạo object, còn việc dọn dẹp do **garbage collector** (GC) đảm nhận. Nhờ vậy cả một nhóm lỗi (giải phóng hai lần, dùng vùng nhớ đã giải phóng) biến mất, nhưng xuất hiện câu hỏi mới: GC biết object nào là rác bằng cách nào, vì sao ứng dụng thỉnh thoảng "đứng hình", và vì sao Java vẫn có memory leak. Bài này là nền bắt buộc trước khi đọc về G1, ZGC và tuning GC.

## 1. Tổng quan: garbage collection là gì và tại sao cần hiểu

Mục này trả lời: GC giải quyết vấn đề gì, nó làm việc theo nguyên tắc nào, và vì sao lập trình viên backend vẫn phải hiểu nó.

### 1.1 Vấn đề cần giải quyết

Sau đợt kiểm thử tải đầu tiên của **ShopNow**, đội có một loạt câu hỏi:

- Heap tăng lên 3 GB trong lúc chạy tải rồi **không giảm** khi tải dừng. Có phải memory leak?
- Một lập trình viên rải `order = null;` khắp nơi và gọi `System.gc()` sau mỗi batch "để giải phóng bộ nhớ". Batch **chậm hơn** hẳn.
- Biểu đồ latency có những gai 300 ms. Log ghi "GC pause". GC dừng ứng dụng để làm gì?
- Một `static Map` dùng làm cache tăng mãi tới khi `OutOfMemoryError`. "Java có GC rồi sao vẫn hết bộ nhớ?"

Tất cả xuất phát từ việc chưa hiểu GC dựa vào điều gì để quyết định thu hồi, và cái giá của việc thu hồi.

### 1.2 Garbage collection là gì

**Garbage collection** là cơ chế của JVM tự động tìm các object **không còn được dùng tới** và thu hồi bộ nhớ của chúng. "Không còn được dùng tới" có định nghĩa chính xác: object **không thể đi tới được** (unreachable) từ bất kỳ **GC root** nào: biến cục bộ của các thread đang chạy, field `static`, và một số tham chiếu đặc biệt của JVM.

Hình dung một thư viện có nhân viên dọn kệ. Nhân viên không hỏi "cuốn sách này còn ai cần không", mà đi từ **phiếu mượn đang mở** (GC root), lần theo các cuốn sách được nhắc tới, rồi tới các cuốn được những cuốn đó trích dẫn. Cuốn nào không lần tới được thì đem đi. Phép so sánh đúng ở chỗ: một cuốn sách vô dụng nhưng vẫn nằm trong danh sách mượn của ai đó (cache `static`) thì **không bao giờ** bị dọn. Nó không thể hiện việc trong lúc lần theo, nhân viên đôi khi phải yêu cầu mọi người **đứng yên** (stop-the-world).

```text
 GC root (stack, static)          Heap
   order ----------------> [Order] ---> [Customer]      còn sống
   CACHE (static) -------> [Map] ---> [Product] ...     còn sống (dù không ai dùng)
                           [Cart] ---> [CartLine]       không ai trỏ tới -> rác
                           [A] <---> [B]                vòng tham chiếu, không từ root -> rác
```

Java dùng **reachability**, không đếm số tham chiếu, nên hai object trỏ vòng vào nhau mà không ai từ root trỏ tới vẫn được thu hồi.

### 1.3 Dùng để làm gì

Hiểu GC giúp bạn:

- **Giải thích được biểu đồ heap**: răng cưa là bình thường, đường đáy tăng dần mới đáng lo.
- **Giải thích gai latency** do stop-the-world.
- **Tìm memory leak**: object không còn dùng nhưng vẫn đi tới được từ root.
- **Viết code ít tạo rác** ở hot path và chọn bộ thu gom phù hợp.

### 1.4 Vì sao Java dùng GC (và các cách quản lý bộ nhớ khác)

| Cách quản lý bộ nhớ | Ưu điểm | Nhược điểm | Ví dụ |
|---|---|---|---|
| Thủ công (`malloc`/`free`) | Kiểm soát tuyệt đối, không pause | Rò rỉ, giải phóng hai lần, dùng vùng đã giải phóng | C |
| Đếm tham chiếu | Thu hồi ngay khi hết tham chiếu | Không thu hồi được vòng tham chiếu, tốn chi phí mỗi lần gán | Python (kèm bộ phát hiện vòng), Swift |
| Ownership lúc biên dịch | Không pause, không rò rỉ | Học khó, code phức tạp hơn | Rust |
| **Tracing GC** | Lập trình viên không phải quản lý, xử lý được vòng | Tốn CPU, có thể có pause, cần dư bộ nhớ | Java, Go, C# |

**Khi nào cần đặc biệt để ý tới GC:**

- Service có SLO latency chặt (p99 dưới 100 ms): pause của GC có thể là thủ phạm.
- Heap rất lớn (hàng chục GB) hoặc tốc độ tạo object rất cao.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Bộ nhớ JVM và class loading](jvm-memory-and-classloading).

- **Mục 2**: thuật ngữ (GC root, Eden, Survivor, promotion, stop-the-world...).
- **Mục 3**: GC tìm object sống thế nào; ba thuật toán cơ bản; vì sao chia thế hệ; vòng đời một object.
- **Mục 4**: quan sát GC trên service của ShopNow, đọc log đơn giản.
- **Mục 5–6**: các hiểu lầm phổ biến; so sánh các bộ thu gom.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được vì sao một object bị hay không bị thu hồi, đọc được một dòng GC log, và biết khi nào chuyển sang bài G1 vs ZGC để đào sâu.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài này và bài G1 vs ZGC.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **GC root** | Điểm bắt đầu lần theo: biến cục bộ của thread đang chạy, field `static`, thread đang sống, tham chiếu JNI | `static Map CACHE` |
| **Reachable / live** | Đi tới được từ một GC root | `Order` đang xử lý |
| **Garbage** | Không đi tới được từ root nào | `Cart` của request đã xong |
| **Young generation** | Vùng chứa object mới tạo, gồm Eden và hai Survivor | DTO của request |
| **Eden** | Nơi object mới được cấp phát | `new OrderDto()` |
| **Survivor (S0, S1)** | Nơi chứa object còn sống sau vài lần GC Young | Session đang mở |
| **Old (Tenured) generation** | Vùng chứa object sống lâu | Cache sản phẩm |
| **Promotion** | Chuyển object từ Young sang Old | Sản phẩm vừa vào cache |
| **Minor GC** | Thu gom vùng Young | Xảy ra vài giây một lần |
| **Major / Full GC** | Thu gom Old / toàn bộ heap | Hiếm, thường lâu hơn |
| **Stop-the-world (STW)** | Pha GC dừng mọi thread ứng dụng | "GC pause 40 ms" |
| **TLAB** | Thread-Local Allocation Buffer: vùng Eden riêng mỗi thread để cấp phát không cần khoá | Cấp phát chỉ là tăng một con trỏ |

**Mô hình tư duy:** GC không "tìm rác", GC **tìm cái còn sống**; mọi thứ còn lại mặc nhiên là rác. Vì vậy chi phí của GC tỉ lệ với **lượng object còn sống** cần xử lý, không phải lượng rác. Ứng dụng tạo nhiều rác chết trẻ thì GC rẻ; ứng dụng giữ nhiều object sống thì GC đắt.

## 3. Cơ chế hoạt động

Mục này đi từ nguyên tắc chung (đánh dấu object sống) tới cách JVM tổ chức heap để làm việc đó hiệu quả.

### 3.1 Đánh dấu object sống

Mọi tracing GC bắt đầu bằng pha **mark**:

1. Lấy danh sách GC root: biến cục bộ trên stack của mọi thread, field `static` của mọi class đã nạp, các tham chiếu đặc biệt của JVM.
2. Từ mỗi root, đi theo các tham chiếu, đánh dấu từng object gặp được là "sống".
3. Object đã đánh dấu thì không đi lại (xử lý được vòng tham chiếu).
4. Khi không còn gì để đi, mọi object chưa đánh dấu là rác.

Để bước 1–2 cho kết quả đúng, đồ thị object không được thay đổi lung tung trong lúc lần theo. Cách đơn giản nhất là **dừng mọi thread ứng dụng** (stop-the-world) tại các **safepoint** (điểm mà thread có trạng thái nhất quán). Các GC hiện đại làm phần lớn việc đánh dấu **song song với ứng dụng** và chỉ dừng ngắn ở đầu và cuối.

**Safepoint hoạt động thế nào.** JIT chèn các điểm kiểm tra (*safepoint poll*) vào mã máy: ở cuối method và ở cuối mỗi vòng lặp. Khi GC cần dừng ứng dụng, JVM bật một cờ; mỗi thread chạy tới điểm kiểm tra gần nhất thì thấy cờ và tự dừng. Thread đang chạy code native hoặc đang chờ I/O được coi là đã an toàn. Thời gian dừng ứng dụng vì vậy gồm hai phần: **thời gian chờ mọi thread tới safepoint** (time to safepoint) và thời gian GC làm việc. Một vòng lặp đếm rất dài từng không có điểm kiểm tra bên trong ở các JVM cũ, làm mọi thread khác phải chờ nó; từ JDK 10, C2 chia nhỏ các vòng lặp như vậy để chèn điểm kiểm tra. Log `-Xlog:safepoint` cho biết riêng thời gian chờ tới safepoint, hữu ích khi pause dài mà log GC báo GC làm việc rất nhanh.

**Đánh dấu song song với ứng dụng: ba màu.** Thuật toán đánh dấu được mô tả bằng ba màu: **trắng** (chưa gặp), **xám** (đã gặp, chưa duyệt hết tham chiếu của nó), **đen** (đã gặp và duyệt xong). Khi ứng dụng chạy cùng lúc, nó có thể gán một object trắng vào field của một object đen rồi xoá tham chiếu cũ duy nhất tới object trắng đó; GC sẽ không bao giờ quay lại object đen, và object trắng đang được dùng bị thu hồi nhầm. Để chặn điều này, JVM chèn **barrier** vào mỗi lần ghi (hoặc đọc) tham chiếu trong lúc đánh dấu: G1 ghi nhận giá trị **cũ** bị ghi đè (kỹ thuật *snapshot-at-the-beginning*), ZGC kiểm tra tham chiếu ở **mỗi lần đọc** (*load barrier*). Barrier là cái giá ứng dụng trả thường xuyên để đổi lấy pause ngắn.

### 3.2 Ba cách thu hồi

Sau khi biết object nào sống, có ba cách lấy lại bộ nhớ:

| Thuật toán | Cách làm | Ưu điểm | Nhược điểm |
|---|---|---|---|
| **Mark-sweep** | Đánh dấu chỗ của object chết là trống | Không di chuyển object | Phân mảnh: còn nhiều chỗ trống nhỏ rời rạc |
| **Mark-compact** | Dồn object sống về một phía | Hết phân mảnh | Phải di chuyển và cập nhật mọi tham chiếu |
| **Copying** | Chép object sống sang vùng trống khác, bỏ nguyên vùng cũ | Rất nhanh khi ít object sống, không phân mảnh | Cần thêm một vùng trống |

```text
 Trước:      [A][x][B][x][x][C][x]     x = rác
 Sweep:      [A][ ][B][ ][ ][C][ ]     trống rời rạc
 Compact:    [A][B][C][ ][ ][ ][ ]     dồn lại
 Copy:       vùng 1 [A][x][B][x][C]  ->  vùng 2 [A][B][C]   (vùng 1 bỏ trống hoàn toàn)
```

Không có thuật toán nào tốt cho mọi trường hợp, nên JVM dùng **thuật toán khác nhau cho từng vùng** của heap.

### 3.3 Vì sao chia thế hệ

Quan sát thực tế ở hầu hết ứng dụng (gọi là **weak generational hypothesis**): **đa số object chết rất trẻ**. Một request đặt hàng tạo hàng trăm object (DTO, chuỗi, list tạm) và gần như tất cả trở thành rác ngay khi request xong. Chỉ một ít sống lâu (cache, cấu hình, connection pool).

JVM tận dụng điều này bằng cách chia heap:

```text
 +-------------------------- Heap --------------------------+
 |  Young generation                 |  Old generation       |
 |  +--------+------+------+         |                       |
 |  |  Eden  |  S0  |  S1  |         |  object sống lâu      |
 |  +--------+------+------+         |                       |
 +----------------------------------------------------------+
   thu gom thường xuyên bằng copying    thu gom hiếm, tốn hơn
```

- Vùng Young chứa chủ yếu rác, nên dùng **copying**: chỉ chép vài object còn sống, phần còn lại bỏ nguyên vùng. Rất rẻ.
- Vùng Old chứa chủ yếu object sống, copying sẽ tốn, nên dùng mark-sweep/compact và thu gom hiếm hơn.

### 3.4 Vòng đời của một object

Theo dõi một `CartLine` và một `Product` trong ShopNow:

1. **Cấp phát**: `new CartLine(...)` được cấp trong Eden, thường qua TLAB của thread: chỉ là tăng một con trỏ, không cần khoá, nhanh như cấp phát trên stack.
2. **Eden đầy → minor GC**: JVM dừng ứng dụng (thường vài ms tới vài chục ms), chép object còn sống từ Eden và Survivor đang dùng sang Survivor còn lại, tăng **tuổi** của chúng thêm 1. Toàn bộ Eden trở thành trống.
3. `CartLine` của request đã xong không còn ai trỏ tới, nên **không được chép**: nó biến mất mà GC không tốn công gì cho nó.
4. `Product` nằm trong cache, sống qua nhiều lần minor GC. Khi tuổi đạt ngưỡng (mặc định tối đa 15, `-XX:MaxTenuringThreshold`) hoặc Survivor không đủ chỗ, nó được **promote** lên Old.
5. **Old đầy dần → major/full GC**: thu gom vùng Old, tốn hơn nhiều vì Old chứa nhiều object sống. Các GC hiện đại (G1, ZGC) làm phần lớn việc này song song với ứng dụng.

Một chi tiết: khi object Old trỏ tới object Young, minor GC phải biết điều đó để không thu hồi nhầm object Young. JVM ghi lại các tham chiếu kiểu này bằng **card table** cập nhật mỗi lần gán tham chiếu (write barrier), để minor GC không phải quét toàn bộ Old.

Ba chi tiết của vòng đời giải thích các hiện tượng trong log GC:

- **TLAB** (Thread-Local Allocation Buffer): mỗi thread được cấp một mảnh Eden riêng và cấp phát bằng cách tăng con trỏ trong mảnh đó. Hết mảnh thì xin mảnh mới (thao tác có đồng bộ, nhưng hiếm). Object quá lớn so với TLAB được cấp thẳng ở Eden chung; với G1, object từ nửa kích thước region trở lên (**humongous**) được cấp thẳng vào các region liên tiếp ngoài Young, và vì vậy thoát khỏi lợi ích "chết trẻ, thu gom rẻ".
- **Promote sớm** (*premature promotion*): nếu Survivor không đủ chỗ cho object còn sống sau một lần minor GC, phần tràn được đẩy thẳng lên Old dù còn trẻ. Các object tạm của một đợt tải cao (ví dụ phiên xuất báo cáo lớn) lên Old và chỉ được dọn ở lần thu gom Old, làm Old đầy nhanh hơn dự kiến. JVM tự điều chỉnh ngưỡng tuổi dựa trên mức đầy của Survivor, nên trong log thường thấy ngưỡng thực tế nhỏ hơn 15.
- **Chi phí minor GC tỉ lệ với số object còn sống**, không tỉ lệ với kích thước Eden. Tăng Eden làm minor GC thưa hơn mà mỗi lần không đắt hơn bao nhiêu, nếu tỉ lệ sống vẫn thấp. Đó là lý do ứng dụng sinh rác nhiều nhưng ít object sống lâu thường chạy tốt với Young lớn.

### 3.5 Các bộ thu gom trong OpenJDK

| Bộ thu gom | Đặc điểm chính | Mặc định khi |
|---|---|---|
| **Serial** | Một thread, dừng toàn bộ | Máy nhỏ (dưới 2 CPU hoặc dưới khoảng 1,8 GB) |
| **Parallel** | Nhiều thread, dừng toàn bộ, tối ưu throughput | Không (trước JDK 9 là mặc định) |
| **G1** | Chia heap thành region, nhắm mục tiêu pause | Mặc định từ JDK 9 |
| **ZGC** | Gần như mọi việc chạy song song, pause dưới 1 ms | Bật bằng `-XX:+UseZGC` |
| **Shenandoah** | Pause thấp, song song (Red Hat phát triển) | Tuỳ bản phân phối JDK |

Chi tiết G1 và ZGC, cách đọc log và tuning nằm ở bài G1 vs ZGC.

### 3.6 Bốn loại tham chiếu

GC "chỉ thu hồi thứ không đi tới được", nhưng Java cho phép đánh dấu một số đường đi là **yếu hơn**, để GC được quyền bỏ qua chúng:

| Loại | Object chỉ còn loại tham chiếu này thì | Dùng cho |
|---|---|---|
| Strong (mặc định) | Không bao giờ bị thu hồi | Mọi biến, field thông thường |
| `SoftReference` | Bị thu hồi khi heap **cần chỗ**, chắc chắn trước khi ném `OutOfMemoryError` | Cache nhạy cảm bộ nhớ (ít dùng) |
| `WeakReference` | Bị thu hồi ở **lần GC tiếp theo** | Gắn thông tin phụ vào object mà không giữ nó sống (`WeakHashMap`) |
| `PhantomReference` | Đã chết, chỉ dùng để được báo sau khi bị thu hồi | Dọn tài nguyên native (`java.lang.ref.Cleaner`) |

Hệ quả thực tế:

1. **Cache bằng `SoftReference` khó đoán**: thời điểm thu hồi phụ thuộc áp lực heap và tham số `-XX:SoftRefLRUPolicyMSPerMB`; khi heap gần đầy, GC có thể xoá hàng loạt cache cùng lúc và làm tải dồn xuống database đúng lúc hệ thống đang khó khăn. Cache có giới hạn kích thước rõ ràng (Caffeine) dễ kiểm soát hơn.
2. **`WeakHashMap` yếu ở key, không ở value**: value trỏ ngược lại key sẽ giữ key sống mãi, và map không bao giờ tự dọn.
3. **`finalize()`** (cách cũ để dọn tài nguyên) đã bị đánh dấu sẽ loại bỏ từ JDK 18 (JEP 421): nó làm object sống thêm ít nhất một chu kỳ GC, chạy trên một thread duy nhất, có thể không bao giờ chạy. Dùng try-with-resources, và `Cleaner` cho trường hợp dự phòng.

## 4. Sử dụng trong thực tế

Phần này quan sát GC trên order service của ShopNow và trả lời các câu hỏi ở mục 1.1.

### 4.1 Biết JVM đang dùng GC nào

Đoạn lệnh dưới đây in các cờ JVM tự chọn, gồm cả GC và kích thước heap:

```bash
java -XX:+PrintCommandLineFlags -version
# -XX:InitialHeapSize=... -XX:MaxHeapSize=... -XX:+UseG1GC ...

jcmd <pid> VM.flags | tr ' ' '\n' | grep -E 'Use.*GC|MaxHeapSize'   # với JVM đang chạy
```

Trong container nhỏ, kết quả có thể là `UseSerialGC`: lý do một số service bị pause dài bất ngờ trên môi trường test.

### 4.2 Bật và đọc GC log đơn giản

Bật log GC (JDK 9+):

```bash
java -Xlog:gc:file=/logs/gc.log:time,uptime -jar order-service.jar
```

Một vài dòng thực tế (G1):

```text
[2026-11-12T10:15:02.114+0700][35.120s] GC(12) Pause Young (Normal) (G1 Evacuation Pause) 412M->96M(1024M) 8.731ms
[2026-11-12T10:15:09.870+0700][42.876s] GC(13) Pause Young (Normal) (G1 Evacuation Pause) 420M->101M(1024M) 9.102ms
```

Đọc dòng đầu: lần GC thứ 12, thu gom Young, heap từ 412 MB còn 96 MB sau GC, tổng heap 1.024 MB, ứng dụng dừng 8,7 ms. Hai con số cần để ý:

- **Heap sau GC** (96 MB, 101 MB): xấp xỉ lượng dữ liệu còn sống. Đường đáy này ổn định là bình thường; **tăng dần qua nhiều giờ** là dấu hiệu leak.
- **Thời gian dừng**: so với ngân sách latency của API.

Với Spring Boot Actuator, các metric tương ứng là `jvm.gc.pause`, `jvm.memory.used` và `jvm.gc.live.data.size`.

### 4.3 Trả lời các câu hỏi của ShopNow

**Heap không giảm sau khi hết tải:** JVM giữ lại vùng heap đã xin từ hệ điều hành để dùng tiếp, không trả lại ngay. Đây không phải leak. Hãy nhìn **heap sau GC**, không nhìn heap đã cấp. (G1 từ JDK 12 có thể trả bớt bộ nhớ khi rảnh qua `G1PeriodicGCInterval`.)

**Gán `null` và `System.gc()`:** biến cục bộ hết phạm vi khi method kết thúc, gán `null` không giúp gì. `System.gc()` yêu cầu một Full GC: dừng ứng dụng lâu hơn nhiều so với để JVM tự quyết. Đoạn code sau là ví dụ cần xoá:

```java
for (List<Order> batch : batches) {
    process(batch);
    batch = null;          // vô ích: batch là biến cục bộ, vòng lặp sau tự bỏ tham chiếu
    System.gc();           // có hại: buộc Full GC sau mỗi batch
}
```

Gán `null` chỉ có ý nghĩa với tham chiếu **sống lâu** (field của object sống lâu, phần tử trong collection lớn) mà bạn không còn cần.

**Cache `static` gây `OutOfMemoryError`:** field `static` là GC root. Mọi thứ cache giữ đều luôn "đi tới được", nên GC không được phép thu hồi, dù không ai dùng tới nữa. GC chỉ thu hồi thứ không đi tới được, nó không biết thứ gì "không còn cần". Cách sửa là giới hạn kích thước và thời gian sống của cache:

```java
// Sai: lớn mãi
private static final Map<Sku, Product> CACHE = new ConcurrentHashMap<>();

// Đúng: có giới hạn và hết hạn (Caffeine)
private final Cache<Sku, Product> cache = Caffeine.newBuilder()
        .maximumSize(100_000)
        .expireAfterWrite(Duration.ofMinutes(30))
        .build();
```

### 4.4 Tìm thứ đang chiếm heap bằng heap dump

Khi heap sau GC tăng dần (mục 4.2) hoặc service bị `OutOfMemoryError`, cần biết **object nào** đang được giữ và **ai** giữ chúng. Cấu hình để JVM tự ghi heap dump lúc hết bộ nhớ:

```bash
java -XX:+HeapDumpOnOutOfMemoryError \
     -XX:HeapDumpPath=/dumps/order-service.hprof \
     -jar order-service.jar
```

Với service còn đang chạy (leak đang tích tụ), lấy dump chủ động:

```bash
jcmd <pid> GC.heap_dump /dumps/order-service-$(date +%H%M).hprof   # mặc định chỉ lấy object còn sống
```

Đọc dump bằng Eclipse MAT (Memory Analyzer) theo ba bước:

1. **Leak Suspects report**: MAT tự chỉ ra nhóm object chiếm tỉ lệ lớn bất thường, ví dụ "một instance `ConcurrentHashMap` được giữ bởi `ProductService.CACHE` chiếm 71% heap".
2. **Dominator tree**: sắp các object theo **retained size**, tức lượng bộ nhớ sẽ được giải phóng nếu object đó bị thu hồi. Khác với **shallow size** (kích thước của riêng object): một `HashMap` có shallow size vài chục byte nhưng retained size hàng GB.
3. **Path to GC roots** của object nghi vấn (bỏ qua tham chiếu yếu): cho thấy chuỗi tham chiếu từ root (field `static`, thread đang chạy) tới object, tức câu trả lời cho "vì sao nó không được thu hồi".

Các lưu ý vận hành:

- Ghi heap dump **dừng ứng dụng** trong lúc ghi, có thể hàng chục giây với heap vài GB; đưa pod ra khỏi load balancer trước khi lấy dump chủ động.
- File dump có kích thước xấp xỉ heap đang dùng, và **chứa dữ liệu thật** (email, số điện thoại, token): lưu ở nơi có kiểm soát truy cập, xoá sau khi phân tích.
- Trong Kubernetes, `HeapDumpPath` phải trỏ tới volume còn tồn tại sau khi container bị khởi động lại, nếu không dump mất cùng container.

### 4.5 GC log đầy đủ cho production

Cấu hình log ở mục 4.2 đủ để xem nhanh. Production nên ghi chi tiết hơn và xoay vòng file để không đầy disk:

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=10,filesize=20m \
     -jar order-service.jar
```

`gc*` gồm mọi thẻ con của GC (heap, phases, ergonomics...), `safepoint` thêm thời gian dừng ứng dụng thật. Chi phí ghi log này rất nhỏ so với giá trị khi điều tra sự cố. Một lần minor GC của G1 với cấu hình này hiện ra kèm phân rã theo vùng:

```text
[35.120s][info][gc,start    ] GC(12) Pause Young (Normal) (G1 Evacuation Pause)
[35.121s][info][gc,heap     ] GC(12) Eden regions: 79->0(80)
[35.121s][info][gc,heap     ] GC(12) Survivor regions: 4->5(10)
[35.121s][info][gc,heap     ] GC(12) Old regions: 18->19
[35.121s][info][gc,heap     ] GC(12) Humongous regions: 2->2
[35.129s][info][gc          ] GC(12) Pause Young (Normal) (G1 Evacuation Pause) 412M->96M(1024M) 8.731ms
[35.129s][info][safepoint   ] Safepoint "G1CollectForAllocation", Time since last: 7745120931 ns, Reaching safepoint: 121405 ns, At safepoint: 8892310 ns, Total: 9013715 ns
```

Cách đọc:

1. **Eden 79 → 0**: toàn bộ Eden được dọn sạch như mục 3.4 mô tả; số trong ngoặc (80) là kích thước Eden G1 chọn cho chu kỳ tới.
2. **Old 18 → 19**: một region được promote lên Old trong lần này. Old tăng đều sau mỗi minor GC mà không bao giờ giảm qua các chu kỳ thu gom Old là dấu hiệu leak hoặc cache quá lớn.
3. **Humongous 2 → 2**: có object rất lớn (mục 3.4); con số tăng liên tục cho thấy code tạo mảng hoặc chuỗi khổng lồ thường xuyên (ví dụ đọc cả file CSV vào một `String`).
4. **Reaching safepoint 0,12 ms**, thời gian tại safepoint 8,9 ms: thời gian dừng gần như toàn bộ là việc của GC; nếu "Reaching safepoint" lớn, vấn đề nằm ở code ứng dụng chậm tới điểm dừng.

Công cụ như GCeasy hoặc GCViewer đọc file log này và vẽ biểu đồ heap sau GC, phân bố thời gian pause, tốc độ cấp phát, giúp nhìn xu hướng qua nhiều giờ thay vì đọc từng dòng.

### 4.6 Giảm lượng rác trên đường đi nóng

GC rẻ với object chết trẻ, nhưng không miễn phí: tốc độ cấp phát cao làm minor GC dày hơn. Trước khi đổi cấu hình GC, đo xem code cấp phát bao nhiêu. JFR (bài Chẩn đoán JVM production) ghi lại sự kiện cấp phát kèm stack trace; một bản ghi 60 giây của order service cho thấy 40% lượng cấp phát đến từ một chỗ:

```java
// Mỗi request tạo một ObjectMapper mới: đắt cả khi tạo lẫn rác sinh ra
String toJson(Order order) throws JsonProcessingException {
    return new ObjectMapper().writeValueAsString(order);
}
```

`ObjectMapper` là thread-safe sau khi cấu hình xong và được thiết kế để dùng chung; tạo mới mỗi lần vừa tốn CPU vừa sinh nhiều object phụ. Dùng bean `ObjectMapper` do Spring Boot cấu hình sẵn (inject qua constructor) là đủ. Các nguồn rác phổ biến khác trên đường đi nóng: ghép chuỗi cho log ở mức bị tắt (dùng tham số `{}` của SLF4J), boxing trong vòng lặp lớn (bài Kiểu dữ liệu), `String.format` trong code được gọi hàng triệu lần.

Kiểm chứng sau khi sửa: so sánh metric `jvm.gc.memory.allocated` (tốc độ cấp phát) và tần suất `jvm.gc.pause` trước và sau, ở cùng mức tải.

## 5. Bẫy thường gặp và sự cố

Các hiểu lầm dưới đây rất phổ biến, kể cả với người đã làm Java vài năm.

### 5.1 Gọi `System.gc()` trong code

- **Triệu chứng:** pause dài định kỳ, throughput giảm.
- **Nguyên nhân:** mỗi lời gọi kích hoạt Full GC (trừ khi bị tắt bằng `-XX:+DisableExplicitGC`).
- **Cách phát hiện:** GC log có nguyên nhân `System.gc()`.
- **Cách sửa:** xoá lời gọi; để JVM tự quyết thời điểm thu gom.

### 5.2 Dựa vào `finalize()`

- **Triệu chứng:** tài nguyên (file, connection) không được đóng kịp; object sống lâu hơn dự kiến.
- **Nguyên nhân:** `finalize()` chạy không biết khi nào, có thể không bao giờ, và làm object phải qua thêm một chu kỳ GC. Nó bị deprecated từ Java 9 và đánh dấu sẽ gỡ bỏ từ Java 18 (JEP 421).
- **Cách sửa:** try-with-resources để đóng tài nguyên; `Cleaner` cho trường hợp đặc biệt.

### 5.3 Nhầm "heap dùng nhiều" với "leak"

- **Triệu chứng:** báo động leak vì heap lên 80%.
- **Nguyên nhân:** heap dùng nhiều giữa hai lần GC là bình thường (biểu đồ răng cưa).
- **Cách sửa:** theo dõi heap **sau GC** theo thời gian; chỉ đường đáy tăng dần mới là dấu hiệu leak.

### 5.4 Tạo object lớn và sống trung bình

- **Triệu chứng:** minor GC ngày càng lâu; Old đầy nhanh.
- **Nguyên nhân:** object sống đủ lâu để qua vài lần minor GC (bị chép đi chép lại) rồi mới chết trên Old (phải chờ major GC). Ví dụ: tải 1 triệu dòng vào `List` rồi xử lý trong vài phút.
- **Cách sửa:** xử lý theo lô nhỏ hoặc stream, để object chết trẻ ngay trong Young.

:::pitfall GC không cứu được tham chiếu bị quên
GC chỉ thu hồi object không đi tới được. Listener chưa huỷ đăng ký, `ThreadLocal` chưa `remove()` trong thread pool, collection `static` chỉ thêm không xoá đều giữ object mãi mãi. Memory leak trong Java luôn là "một tham chiếu không ai nhớ mình còn giữ".
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mọi bộ thu gom đều đánh đổi giữa ba trục:

| Trục | Ý nghĩa | Ai quan tâm |
|---|---|---|
| **Throughput** | Phần trăm thời gian CPU chạy code ứng dụng thay vì GC | Batch job, ETL |
| **Latency** | Độ dài và độ ổn định của pause | API, giao dịch thời gian thực |
| **Footprint** | Bộ nhớ thêm mà GC cần | Container giới hạn RAM |

Cải thiện một trục gần như luôn làm xấu trục khác:

| Nhu cầu | Gợi ý bắt đầu |
|---|---|
| Service REST thông thường | G1 mặc định |
| SLO latency rất chặt, heap lớn | ZGC (xem bài G1 vs ZGC) |
| Batch chỉ cần chạy nhanh nhất | Parallel |
| Container rất nhỏ, ứng dụng nhỏ | Serial (thường JVM tự chọn) |

Trước khi đổi bộ thu gom, hãy thử **giảm lượng rác** từ code (tránh object trung gian không cần thiết ở hot path) và đặt kích thước heap hợp lý: thường hiệu quả hơn đổi GC.

## 7. Góc phỏng vấn

Câu hỏi GC cơ bản kiểm tra bạn hiểu nguyên lý reachability và mô hình thế hệ, trước khi đi tới G1/ZGC.

:::interview "GC xác định object nào là rác thế nào?"
Trả lời: GC lần theo tham chiếu từ các GC root (biến cục bộ trên stack của thread đang chạy, field static, thread đang sống, tham chiếu JNI), đánh dấu mọi object đi tới được là sống; phần còn lại là rác. Java không đếm tham chiếu nên vòng tham chiếu vẫn được thu hồi. Hệ quả: object không dùng nhưng còn tham chiếu từ root (cache static) không bao giờ bị thu hồi, đó là memory leak. Bị trừ điểm: nói "object hết tham chiếu là bị xoá ngay".
:::

:::interview "Vì sao heap chia Young và Old? Minor GC và Full GC khác nhau thế nào?"
Nêu weak generational hypothesis: đa số object chết trẻ. Young thu gom thường xuyên bằng copying, chỉ chép vài object sống nên rẻ; object sống đủ lâu được promote lên Old. Minor GC chỉ thu gom Young, pause ngắn; major/full GC xử lý Old hoặc cả heap, tốn hơn nhiều. Điểm cộng: nhắc TLAB, card table, và việc G1/ZGC làm phần lớn việc với Old song song với ứng dụng.
:::

## Key takeaways

- GC tìm object còn sống bằng cách lần theo tham chiếu từ GC root; phần không đi tới được là rác, kể cả vòng tham chiếu.
- Chi phí GC tỉ lệ với lượng object còn sống, không phải lượng rác.
- Đa số object chết trẻ nên heap chia Young (copying, thu gom thường xuyên) và Old (thu gom hiếm, tốn hơn).
- Stop-the-world dừng mọi thread ứng dụng; GC hiện đại làm phần lớn việc song song và chỉ dừng ngắn.
- Không gọi `System.gc()`, không dựa vào `finalize()`; theo dõi heap sau GC để phát hiện leak.
- Memory leak trong Java là tham chiếu bị quên từ GC root, như cache `static` không giới hạn.
