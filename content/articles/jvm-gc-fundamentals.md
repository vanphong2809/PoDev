---
id: art-jvm-gc-fundamentals
slug: jvm-gc-fundamentals
title: "Garbage Collection cơ bản: GC root, thế hệ Young/Old và stop-the-world"
summary: "Cơ chế GC xác định rác từ GC root, mô hình phân thế hệ Young/Old, TLAB, card table, safepoint và stop-the-world, cách đọc GC log, xử lý memory leak bằng heap dump và checklist review code tạo rác."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 22
tags: [gc, gc-root, generational, young-gen, old-gen, stop-the-world, garbage-collector]
updatedAt: 2026-12-12
relatedQuestions: [q-java-33]
relatedArticles: [jvm-memory-and-classloading, jvm-gc-g1-vs-zgc, java-nested-classes]
---

Sau đợt load test đầu tiên, biểu đồ heap tăng lên 3 GB rồi không tụt xuống khi tải dừng, kèm vài gai latency 300 ms mang nhãn `GC pause`. Một đồng nghiệp vội thêm `order = null;` khắp method và gọi `System.gc()` sau mỗi batch — kết quả batch chậm gấp đôi. Hiểu đúng **Garbage Collection (GC)** giúp bạn phân biệt đâu là hành vi bình thường của JVM, đâu là memory leak thật, và đọc được GC log trước khi bước sang tinh chỉnh G1 hay ZGC.

*(Đã nắm cơ bản reachability và Young/Old? Bạn có thể lướt nhanh Mục 1 và xem thẳng Mục 2 về Safepoint/TLAB/Card Table/Promotion, rồi sang Mục 3–4 để đọc GC log production và xử lý bẫy phổ biến.)*

## 1. Tổng quan: bài toán và bản chất của Garbage Collection

### 1.1 Bốn tình huống dễ hiểu nhầm khi chạy load test

Trong đợt kiểm thử tải `order-service` của **ShopNow** (nên đọc trước [Bộ nhớ JVM và class loading](jvm-memory-and-classloading)), đội phát triển gặp 4 hiện tượng khiến nhiều người hoang mang:

1. **Heap lên 3 GB rồi đứng im khi tải hết:** Có phải memory leak không?
2. **Rải `batch = null;` và gọi `System.gc()` sau mỗi lô xử lý:** Bộ nhớ không gọn hơn mà thời gian chạy batch chậm hẳn.
3. **Biểu đồ latency xuất hiện gai 300 ms:** GC dừng ứng dụng lại để làm gì mà ảnh hưởng tới request?
4. **Một `static Map` làm cache gây `OutOfMemoryError`:** "Java có bộ dọn rác tự động rồi sao vẫn hết RAM?"

Cả 4 câu hỏi đều có chung lời giải khi bạn nắm hai nguyên lý gốc: **GC chọn đối tượng để giữ lại dựa vào điều gì**, và **việc thu hồi tốn chi phí theo lượng dữ liệu nào**.

### 1.2 Reachability từ GC root và mô hình tư duy cốt lõi

**Garbage Collection** là cơ chế của JVM tự tìm các object không còn sử dụng và thu hồi bộ nhớ của chúng. Thay vì đếm số tham chiếu trỏ vào từng object (reference counting), JVM dùng **tracing GC** dựa trên tính **khả năng đi tới được (reachability)**:

- Xuất phát từ tập **GC root** (biến cục bộ trên stack của các thread đang chạy, field `static` của class đã nạp, thread đang sống, tham chiếu JNI).
- Lần theo mọi mũi tên tham chiếu: object nào đi tới được là **còn sống (live/reachable)**; mọi thứ còn lại là **rác (garbage)** — kể cả hai object trỏ vòng vào nhau nhưng đứt kết nối với mọi root.

```text
  GC Root (stack, static)           Java Heap
    order ------------------> [Order] ---> [Customer]   (còn sống)
    CACHE (static) ---------> [Map] -----> [Product]    (sống mãi -> dễ leak!)
                              [Cart] ----> [CartLine]   (đứt root -> rác)
                              [A] <------> [B]          (vòng kín -> vẫn là rác)
```

Mô hình tư duy quan trọng nhất của GC: **GC không đi tìm rác — nó tìm những gì còn sống**, rồi mặc định mọi thứ còn lại là rác. Vì vậy ở vùng chứa object mới tạo, **chi phí GC tỷ lệ thuận với lượng object còn sống**, không phải lượng rác. Tạo nhiều object chết sớm dọn cực rẻ; giữ nhiều object sống lâu mới làm GC vất vả.

Nắm chắc cơ chế này giúp bạn đọc đúng biểu đồ heap (hình răng cưa là bình thường, đường đáy sau GC tăng dần mới là leak), giải thích gai độ trễ do stop-the-world, khoanh vùng tham chiếu giữ leak và viết code bớt tạo rác trên đường nóng.

## 2. Kiến trúc và cơ chế hoạt động

Bảng dưới tóm tắt các khái niệm chính xuyên suốt bài này và bài kế tiếp [G1 vs ZGC](jvm-gc-g1-vs-zgc):

| Khái niệm / Tham số | Vai trò trong cơ chế GC | Ghi chú thực tế |
|---|---|---|
| **Stop-the-world (STW)** | Pha GC tạm dừng toàn bộ thread ứng dụng để đồ thị object không đổi | Dừng tại các **safepoint** |
| **TLAB** (Thread-Local Allocation Buffer) | Mảnh Eden cấp riêng cho mỗi thread để `new` chỉ là tăng con trỏ | Không cần khóa khi cấp phát |
| **Young Gen (Eden + S0 + S1)** | Chứa object mới tạo; dọn thường xuyên bằng **Minor GC** (copying) | Phần lớn object chết ngay tại đây |
| **Old (Tenured) Gen** | Chứa object sống lâu; dọn bằng **Major / Full GC** | Tốn kém hơn; G1/ZGC dọn song song |
| **Promotion** (`-XX:MaxTenuringThreshold`) | Đẩy object từ Young sang Old khi đủ tuổi (tối đa 15) hoặc Survivor tràn | Tràn sớm gọi là *premature promotion* |
| **Card table + Write barrier** | Đánh dấu vùng Old có trỏ sang Young | Giúp Minor GC không phải quét cả Old |

### 2.1 Đánh dấu object sống, Safepoint và tô ba màu

Mọi tracing GC đều bắt đầu bằng pha **Mark (đánh dấu)**: đi từ danh sách GC root, duyệt đồ thị tham chiếu (bỏ qua node đã đánh dấu để tránh lặp vô hạn trên vòng tham chiếu), và chốt tập object sống.

Để ứng dụng dừng đồng bộ trước khi bắt đầu một pha STW, HotSpot dùng **safepoint** (điểm an toàn mà JVM biết chính xác trạng thái từng thread):

```flow
title: Dừng ứng dụng tại Safepoint để chạy GC (TTSP vs thời gian GC thật)
actors: JVM / GC Thread, App Thread A, App Thread B, Heap / Card Table
JVM / GC Thread -> App Thread A: bật cờ yêu cầu Safepoint | Chuẩn bị chạy Minor GC.
JVM / GC Thread -> App Thread B: bật cờ yêu cầu Safepoint
App Thread A -> App Thread A: chạm safepoint poll (cuối method), dừng ngay | Mất < 0,1 ms.
App Thread B -> App Thread B: chạy nốt vòng lặp dài chưa có poll | Thread A phải đứng chờ theo (TTSP).
App Thread B --> JVM / GC Thread: chạm poll và dừng | Mọi thread đã an toàn (kết thúc TTSP).
JVM / GC Thread -> Heap / Card Table: quét GC root + card table, copy object sống | Thời gian làm việc thật của GC.
Heap / Card Table --> JVM / GC Thread: dọn xong Eden (8 ms)
JVM / GC Thread -> App Thread A: nhả safepoint, tiếp tục chạy
JVM / GC Thread -> App Thread B: nhả safepoint, tiếp tục chạy
```

Một lần dừng ứng dụng thực tế gồm **hai phần**: **Time to Safepoint (TTSP)** — thời gian đợi thread chậm nhất dừng lại — cộng với **thời gian GC làm việc**. Từ JDK 10, trình biên dịch C2 đã chia nhỏ vòng lặp đếm (strip mining) để chèn poll tránh TTSP dài; khi nghi ngờ pause dài bất thường mà GC làm việc rất nhanh, bật `-Xlog:safepoint` sẽ phơi bày ngay TTSP.

Với các bộ GC hiện đại đánh dấu **song song (concurrent)** trong lúc app vẫn chạy, JVM mô hình hóa bằng thuật toán **tô ba màu** (*Trắng* = chưa duyệt, *Xám* = đã duyệt nhưng chưa xét hết field con, *Đen* = đã xét xong). Mối nguy xảy ra nếu code ứng dụng gán một object Trắng vào field của object Đen rồi xóa đường tham chiếu cũ: GC không xét lại object Đen nên có thể thu hồi nhầm object đang sống. Để chặn lỗi này, JIT chèn **barrier** (đoạn mã nhỏ khi ghi/đọc tham chiếu): **G1** ghi lại tham chiếu cũ trước khi bị ghi đè (*SATB — Snapshot-At-The-Beginning*), còn **ZGC** kiểm tra tham chiếu ngay lúc đọc (*load barrier*).

### 2.2 Ba thuật toán thu hồi cơ bản

Sau khi biết object nào sống, GC lấy lại vùng nhớ bằng một trong ba chiến lược:

| Thuật toán | Cách làm | Ưu điểm | Nhược điểm |
|---|---|---|---|
| **Mark-Sweep** | Đánh dấu chỗ object chết là trống | Không phải di chuyển object | **Phân mảnh:** sinh nhiều khe trống rời rạc |
| **Mark-Compact** | Dồn toàn bộ object sống về một đầu | Hết phân mảnh, cấp phát liền mạch | Tốn thời gian di chuyển và cập nhật mọi con trỏ |
| **Copying** | Chép object sống sang vùng trống mới, xóa sạch vùng cũ | Cực nhanh khi ít object sống, không phân mảnh | Cần giữ sẵn vùng trống để chép sang |

```text
  Trước:    [A][x][B][x][x][C][x]    (x = rác)
  Sweep:    [A][ ][B][ ][ ][C][ ]    (phân mảnh rời rạc)
  Compact:  [A][B][C][ ][ ][ ][ ]    (dồn liền, phải sửa con trỏ)
  Copying:  Vùng 1 [A][x][B][x][C] -> Vùng 2 [A][B][C] (Vùng 1 trống sạch)
```

Không thuật toán nào thắng ở mọi nơi, nên JVM phối hợp **copying** cho Young và **mark-compact / concurrent evac** cho Old.

### 2.3 Chia thế hệ Young/Old, TLAB, Card Table và Promotion

Hầu hết ứng dụng backend tuân theo **weak generational hypothesis** (giả thuyết thế hệ yếu): **đa số object chết rất trẻ** (DTO, chuỗi tạm, iterator sinh ra trong 1 HTTP request rồi thành rác ngay sau 20 ms), chỉ một tỷ lệ nhỏ sống lâu (cache sản phẩm, connection pool, Spring singleton bean).

```text
  +--------------------------- Java Heap ---------------------------+
  |  Young Generation                    |  Old (Tenured) Gen       |
  |  +------------+-------+-------+      |                          |
  |  |    Eden    |  S0   |  S1   |      |  object sống lâu         |
  |  +------------+-------+-------+      |                          |
  +-----------------------------------------------------------------+
     Minor GC thường xuyên (Copying)        Major/Full GC (hiếm hơn)
```

*(Với G1, Young và Old không phải hai khối vật lý liền kề mà gồm nhiều region rời rạc linh hoạt, nhưng vòng đời thế hệ vẫn giữ nguyên.)*

Sơ đồ dưới đây theo dấu hai object trong ShopNow — `CartLine` (chết ngay sau request) và `Product` (nằm trong cache) — đi qua TLAB, Minor GC và Promotion lên Old:

```flow
title: Vòng đời object: cấp phát TLAB, Minor GC (copying) và Promotion sang Old
actors: App Thread, Eden (TLAB), Survivor (S0/S1), Old Generation
App Thread -> Eden (TLAB): new CartLine() & new Product() | Tăng con trỏ trong TLAB, không cần khóa.
App Thread -> App Thread: kết thúc request (CartLine đứt root, Product vào cache)
note: Eden đầy -> kích hoạt Minor GC (STW ngắn vài ms)
Eden (TLAB) -> Survivor (S0/S1): copy Product sang S0 (age = 1) | CartLine bị bỏ lại, không tốn công dọn!
Eden (TLAB) -> Eden (TLAB): xóa sạch toàn bộ Eden trong tích tắc
note: Qua nhiều chu kỳ Minor GC, Product nhảy qua lại S0 <-> S1
Survivor (S0/S1) -> Old Generation: tuổi đạt ngưỡng (max 15) hoặc Survivor tràn | Promote Product lên Old.
Old Generation -> Eden (TLAB): write barrier đánh dấu Card Table nếu Old trỏ về Young | Minor GC chỉ quét card bẩn.
```

Ba chi tiết thực chiến giải thích các hiện tượng lạ trong GC log:
- **Card table xử lý tham chiếu Old → Young:** nếu một object ở Old trỏ tới một object ở Young, Minor GC phải biết để không thu hồi nhầm. Thay vì quét sạch cả vùng Old khổng lồ, mỗi khi code gán tham chiếu, một **write barrier** đánh dấu mảnh nhớ tương ứng là "bẩn" trong **card table**; Minor GC chỉ quét đúng các mảnh bẩn đó.
- **Premature promotion (promote sớm):** nếu một job lớn sinh nhiều object sống tạm đủ lâu để tràn khỏi Survivor, JVM đẩy thẳng chúng lên Old dù tuổi mới bằng 1–2. Chúng nằm chết trong Old cho tới tận đợt dọn Old kế tiếp, làm Old đầy nhanh bất thường.
- **Humongous object (riêng G1):** object lớn hơn hoặc bằng **nửa kích thước region** được cấp thẳng vào các region liền kề kiểu Old (bỏ qua Eden/TLAB), nên không hưởng được cơ chế dọn rẻ ở Young.

### 2.4 Bốn loại tham chiếu và bức tranh các bộ thu gom OpenJDK

Ngoài tham chiếu **Strong** mặc định (còn trỏ tới là không bao giờ bị dọn), Java có ba mức tham chiếu yếu hơn trong `java.lang.ref`:

| Loại tham chiếu | Hành vi của GC | Dùng khi nào & bẫy hay gặp |
|---|---|---|
| **Strong** | Không bao giờ thu hồi khi còn reachable | Mọi biến/field thông thường |
| `SoftReference` | Giữ cho tới khi heap căng; đảm bảo dọn trước khi ném OOM | Cache nhạy RAM (khó đoán do `-XX:SoftRefLRUPolicyMSPerMB`; nên dùng Caffeine) |
| `WeakReference` | Thu hồi ngay ở lần GC kế tiếp nếu không còn strong ref | `WeakHashMap` gắn metadata phụ (**bẫy:** chỉ yếu ở *key*; nếu *value* trỏ ngược về *key* thì leak vĩnh viễn) |
| `PhantomReference` | `get()` luôn trả `null`; chỉ báo qua `ReferenceQueue` khi đã dọn | Nền tảng của `java.lang.ref.Cleaner` dọn tài nguyên native |

**Đừng dùng `finalize()`:** đã bị deprecated từ Java 9 và đánh dấu chờ gỡ bỏ từ **Java 18 (JEP 421)**. Nó kéo dài vòng đời object thêm ít nhất một chu kỳ GC, chạy không đoán trước được và dễ làm rò rỉ tài nguyên. Hãy đóng tài nguyên bằng `try-with-resources`, chỉ dùng `Cleaner` làm lưới an toàn cuối cùng.

Tổng quan 5 bộ thu gom trong OpenJDK (xem phân tích chuyên sâu ở [G1 vs ZGC](jvm-gc-g1-vs-zgc)):
- **Serial GC:** 1 thread, dừng toàn bộ; JVM tự chọn trên container nhỏ (< 2 CPU hoặc < ~1,8 GB RAM).
- **Parallel GC:** nhiều thread STW, tối ưu throughput tối đa (mặc định trước JDK 9, hợp batch/ETL).
- **G1 GC:** chia heap thành region, cân bằng throughput/latency với mục tiêu pause mềm (**mặc định từ JDK 9+**).
- **ZGC:** hầu hết các pha chạy song song, pause < 1 ms (bật `-XX:+UseZGC`, Generational mặc định từ JDK 23).
- **Shenandoah:** pause rất thấp, chạy song song (tùy bản phân phối OpenJDK).

## 3. Triển khai thực tế và kiểm thử

### 3.1 Kiểm tra GC đang chạy và bật GC + safepoint log cho production

Trước khi suy đoán bất cứ điều gì, kiểm tra xem JVM thật sự chọn bộ GC nào (nhất là trong container nhỏ dễ bị rơi về `SerialGC`):

```bash
java -XX:+PrintCommandLineFlags -version
jcmd <pid> VM.flags | tr ' ' '\n' | grep -E 'Use.*GC|MaxHeapSize'
```

Trên production (JDK 9+), luôn bật unified GC logging kèm `safepoint` và cấu hình xoay vòng file để không tràn ổ đĩa:

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=10,filesize=20m \
     -jar order-service.jar
```

Một lần Minor GC của G1 với cấu hình trên cho thấy đầy đủ diễn biến từng vùng và thời gian TTSP:

```text
[35.120s][info][gc,start  ] GC(12) Pause Young (Normal) (G1 Evacuation)
[35.121s][info][gc,heap   ] GC(12) Eden regions: 79->0(80)
[35.121s][info][gc,heap   ] GC(12) Survivor regions: 4->5(10)
[35.121s][info][gc,heap   ] GC(12) Old regions: 18->19
[35.121s][info][gc,heap   ] GC(12) Humongous regions: 2->2
[35.129s][info][gc        ] GC(12) Pause Young 412M->96M(1024M) 8.731ms
[35.129s][info][safepoint ] Reaching: 121405ns, At: 8892310ns
```

Cách đọc nhanh 4 điểm cốt lõi:
- **`412M->96M(1024M) 8.731ms`:** Heap dùng 412 MB trước GC, còn 96 MB sau GC (trên tổng 1.024 MB), dừng ứng dụng 8,7 ms. Đường đáy sau các lần dọn Old ổn định là bình thường; tăng dần qua nhiều giờ mới là leak.
- **`Eden: 79->0(80)`:** Toàn bộ Eden được xóa sạch sau khi copy object sống sang Survivor.
- **`Old: 18->19`:** 1 region vừa được promote lên Old. Nếu Old cứ tăng mãi qua các đợt dọn Old thì nghi leak hoặc cache quá lớn.
- **`Reaching: 0,12 ms` vs `At: 8,89 ms`:** TTSP cực nhỏ, toàn bộ thời gian dừng là công việc của GC.

### 3.2 Giải mã 4 câu hỏi của ShopNow và sửa code sinh rác

1. **Heap 3 GB không giảm khi hết tải:** Bình thường. JVM giữ lại vùng nhớ đã xin từ OS để tránh cấp phát lại khi tải quay về (nếu muốn G1 trả bớt RAM lúc rảnh trên JDK 12+, có thể cấu hình `-XX:G1PeriodicGCInterval`). Hãy theo dõi **mức heap đang dùng sau GC** (`jvm.gc.live.data.size`), không nhìn dung lượng heap đã commit.
2. **Xóa `batch = null;` và `System.gc()`:** Biến cục bộ sẽ tự mất tham chiếu ngay khi qua vòng lặp mới hoặc thoát method; gán `null` chỉ có ích với field của object sống lâu hoặc mảng bạn tự quản lý (như `ArrayList.clear()`). Còn `System.gc()` mặc định ép **Full GC**, dừng ứng dụng hàng trăm ms tới vài giây.
3. **Vá leak `static Map` và giảm rác trên hot path:**

```java
// TRƯỚC (SAI): static Map giữ mọi Product sống mãi + tạo ObjectMapper mới mỗi request
private static final Map<Sku, Product> CACHE = new ConcurrentHashMap<>();

String toJson(Order order) throws JsonProcessingException {
    return new ObjectMapper().writeValueAsString(order); // tốn CPU + đẻ rác khủng
}

// SAU (ĐÚNG): Caffeine có giới hạn & TTL + dùng chung 1 bean ObjectMapper thread-safe
private final Cache<Sku, Product> cache = Caffeine.newBuilder()
        .maximumSize(100_000)
        .expireAfterWrite(Duration.ofMinutes(30))
        .build();
private final ObjectMapper objectMapper; // inject bean Spring (thread-safe sau init)

String toJson(Order order) throws JsonProcessingException {
    return objectMapper.writeValueAsString(order);
}
```

Các nguồn rác khác dễ gặp trên đường nóng (đo trước bằng JFR allocation profiling): ghép chuỗi trong câu `log.debug("Order " + id)` thay vì placeholder `{}` của SLF4J, autoboxing `Long`/`Integer` trong vòng lặp triệu phần tử, và `String.format()` ở hàm gọi liên tục.

### 3.3 Truy tìm leak bằng Heap Dump và Eclipse MAT

Luôn cấu hình sẵn `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/dumps/order.hprof` trỏ tới volume bền vững; với service đang chạy có dấu hiệu leak, **rút pod khỏi load balancer trước** (vì heap dump dừng ứng dụng hàng chục giây) rồi chụp:

```bash
jcmd <pid> GC.heap_dump /dumps/order-live.hprof # mặc định chạy GC nhẹ chỉ lấy object sống
```

Mở file `.hprof` trong **Eclipse MAT** theo đúng 3 bước:
1. **Leak Suspects report:** MAT tự khoanh nhóm object giữ tỷ lệ heap bất thường.
2. **Dominator Tree (sắp theo Retained Size):** phân biệt **shallow size** (kích thước bản thân 1 object `ConcurrentHashMap`, chỉ ~64 byte) với **retained size** (tổng RAM sẽ giải phóng nếu object đó chết, có thể lên tới 2 GB).
3. **Path to GC Roots (loại trừ weak/soft reference):** lần ngược chuỗi tham chiếu tới đúng field `static`, thread pool hay listener đang giữ sống dữ liệu (như ví dụ inner class giữ `this$0` ở [Lớp lồng nhau](java-nested-classes)).

### 3.4 Kiểm chứng tham chiếu yếu và đo allocation rate

Đoạn JUnit ngắn dưới đây kiểm chứng hành vi GC thu hồi object không còn strong reference (kể cả khi còn `WeakReference`) và minh họa bẫy `WeakHashMap` khi value giữ ngược tham chiếu tới key:

```java
@Test
void weakReferenceIsCollectedOnlyWhenNoStrongPathExists() {
    Object orphan = new byte[1_024 * 1_024];
    WeakReference<Object> weakRef = new WeakReference<>(orphan);
    orphan = null; // cắt đường strong reference duy nhất

    // Chỉ dùng trong test đơn vị để minh họa hành vi WeakReference (KHÔNG dùng ở prod)
    System.gc();
    assertThat(weakRef.get()).isNull();
}
```

Sau khi tối ưu code giảm rác (như bỏ `new ObjectMapper()`), chạy lại cùng kịch bản load test và so sánh hai metric Actuator **`jvm.gc.memory.allocated`** (tốc độ cấp phát MB/s) và tần suất **`jvm.gc.pause`** trước và sau thay đổi.

## 4. Bẫy thường gặp và sự cố

### 4.1 Gọi `System.gc()` thủ công trong code hoặc thư viện cũ

- **Triệu chứng:** Ứng dụng định kỳ khựng hàng trăm ms tới vài giây dù heap còn rất nhiều chỗ trống; throughput giảm.
- **Nguyên nhân:** `System.gc()` mặc định kích hoạt Full GC (stop-the-world toàn heap).
- **Cách phát hiện:** GC log xuất hiện nguyên nhân `Pause Full (System.gc())`.
- **Cách sửa:** Xóa lời gọi khỏi codebase. Nếu đến từ thư viện bên thứ ba không sửa được, ưu tiên `-XX:+ExplicitGCInvokesConcurrent` (với G1 chuyển thành chu kỳ đồng thời thay vì Full GC). Cẩn trọng với `-XX:+DisableExplicitGC` vì một số cơ chế giải phóng direct memory của JDK vẫn dựa vào `System.gc()`.

### 4.2 Dựa vào `finalize()` hoặc lạm dụng `SoftReference` làm cache

- **Triệu chứng:** File descriptor/socket rò rỉ hoặc đóng chậm; hoặc khi heap gần đầy, toàn bộ cache đột ngột bị quét sạch cùng lúc gây bão truy vấn vào DB.
- **Nguyên nhân:** `finalize()` không có cam kết thời điểm chạy, giữ object sống thêm chu kỳ GC (chờ gỡ bỏ từ JDK 18). `SoftReference` bị GC quét hàng loạt đúng lúc heap căng nhất.
- **Cách phát hiện:** Rà soát override `finalize()` (cảnh báo compiler) và tìm `SoftReference` / `WeakHashMap` tự chế làm cache.
- **Cách sửa:** Dùng `try-with-resources` cho tài nguyên (và `Cleaner` nếu bắt buộc dọn native); thay cache tự chế bằng Caffeine có `maximumSize` và TTL rõ ràng.

### 4.3 Nhầm biểu đồ heap răng cưa (cao) với memory leak

- **Triệu chứng:** Cảnh báo giả liên tục khi heap chạm 80% lúc cao tải, đội vận hành tưởng service bị leak và restart pod vô ích.
- **Nguyên nhân:** Giữa hai chu kỳ GC, Eden và Old đầy dần rồi tụt mạnh sau khi dọn tạo hình răng cưa — đó là cơ chế hoạt động hoàn toàn bình thường của JVM.
- **Cách phát hiện:** So sánh đỉnh heap trước GC với **đáy heap sau GC Old** (`jvm.gc.live.data.size`).
- **Cách sửa:** Đặt cảnh báo dựa trên xu hướng **đường đáy sau các lần dọn Old** tăng liên tục nhiều giờ/ngày, không cảnh báo cứng theo mức heap tức thời 80%.

### 4.4 Tạo object lớn và sống trung bình gây Premature Promotion

- **Triệu chứng:** Thời gian Minor GC tăng dần, số region Old tăng nhanh trong lúc chạy batch dù không phải leak vĩnh viễn.
- **Nguyên nhân:** Một job nạp 1 triệu dòng vào `List` và xử lý trong 2 phút: các object sống đủ lâu để bị chép qua lại nhiều lần giữa S0/S1 rồi tràn sang Old, sau đó mới chết ở Old và buộc JVM chạy Major/Full GC.
- **Cách phát hiện:** GC log cho thấy `Old regions` tăng vọt trùng thời điểm chạy job báo cáo/ETL; JFR allocation profiling chỉ ra các mảng/list lớn.
- **Cách sửa:** Xử lý theo từng lô nhỏ (chunk 500–1.000 dòng) hoặc streaming (`Files.lines`, cursor/keyset pagination) để object chết ngay trong Young trước khi kịp promote.

:::pitfall GC không bao giờ cứu được tham chiếu bị quên
Memory leak trong Java gần như luôn là "một tham chiếu sống mãi mà không ai nhớ mình đang giữ": `static Map` không eviction, listener đăng ký vào singleton mà quên hủy, `ThreadLocal` không gọi `remove()` trên thread pool, hoặc inner class ngầm giữ `this$0`. GC chỉ thu hồi thứ không đi tới được — nó không biết bạn có còn cần dữ liệu đó hay không.
:::

## 5. Trade-off, so sánh và khi nào không dùng

Mọi bộ quản lý bộ nhớ và mọi bộ thu gom đều đánh đổi trên tam giác **Throughput** (tỷ lệ CPU cho nghiệp vụ), **Latency** (độ dài và ổn định của pause) và **Footprint** (lượng RAM cộng thêm).

| Cách quản lý bộ nhớ | Ưu điểm | Đánh đổi | Ví dụ |
|---|---|---|---|
| Thủ công (`malloc`/`free`) | Không có GC pause, footprint tối thiểu | Dễ rò rỉ, double-free, use-after-free | C / C++ |
| Đếm tham chiếu (Ref-counting) | Thu hồi ngay khi count về 0 | Không tự dọn vòng tham chiếu; tốn chi phí atomic mỗi lần gán | Swift, Python (kèm cycle detector) |
| Ownership lúc biên dịch | Không GC pause, an toàn bộ nhớ | Đường cong học tập cao, code phức tạp | Rust |
| **Tracing GC (JVM)** | Năng suất cao, tự xử lý vòng tham chiếu | Tốn CPU/RAM dự phòng, có pha STW pause | Java, Go, C# |

**Khi nào KHÔNG cần lao vào đổi bộ GC ngay:**
- Service REST thông thường chạy G1 mặc định có p99 đã đạt SLO và GC log không có pause bất thường: giữ nguyên G1.
- Độ trễ p99 cao nhưng GC pause nhỏ: thủ phạm nằm ở DB, lock hoặc CPU throttling, đổi sang ZGC chỉ tốn thêm RAM/CPU vô ích.
- Trước khi đổi bộ thu gom, **luôn tối ưu code giảm lượng cấp phát rác** (bỏ object trung gian trên đường nóng, xử lý theo lô nhỏ) và chọn kích thước heap hợp lý — thường mang lại hiệu quả lớn hơn đổi cờ GC.

```text
Nên bắt đầu với bộ GC nào?
├─ Container rất nhỏ (< 2 CPU hoặc < 1,8 GB RAM) -> Serial (hoặc ép G1 nếu cần ổn định)
├─ Batch / ETL chỉ cần xong nhanh nhất (Throughput) -> Parallel GC
├─ Service REST / microservice thông thường        -> G1 GC (mặc định JDK 9+)
└─ SLO p99 rất chặt (< 100 ms) hoặc heap hàng chục GB -> Generational ZGC
```

## 6. Checklist khi Review PR liên quan đến Bộ nhớ và GC

- **Có lời gọi `System.gc()`, override `finalize()` hay gán `null` thừa cho biến cục bộ không?** Xóa ngay; thay quản lý tài nguyên bằng `try-with-resources`.
- **Mọi cache trong bộ nhớ (`Map`, `List`) đã có trần kích thước và TTL chưa?** Cấm dùng `static ConcurrentHashMap` làm cache không giới hạn; dùng Caffeine hoặc Redis.
- **Các tác vụ đọc file/DB lớn có đang tải toàn bộ vào `List` trong heap không?** Chuyển sang streaming hoặc phân trang theo lô để tránh premature promotion và humongous object.
- **Các object nặng nhưng thread-safe (`ObjectMapper`, `Pattern`, `HttpClient`) có bị `new` lặp lại trong hot path không?** Đưa lên thành singleton bean hoặc hằng số `static final`.
- **Mọi `ThreadLocal` trên thread pool và mọi listener đăng ký vào singleton đã có `remove()` / `unregister()` trong `finally` hoặc `@PreDestroy` chưa?**

## 7. Góc phỏng vấn

:::interview "GC xác định object nào là rác thế nào? Java có bị memory leak không?"
JVM dùng **tracing GC** dựa trên tính **khả năng đi tới được (reachability)**:
1. Bắt đầu từ các **GC root**: biến cục bộ trên stack của thread đang chạy, field `static` của class đã nạp, thread đang sống và tham chiếu JNI.
2. Lần theo chuỗi tham chiếu để đánh dấu mọi object đi tới được là **còn sống**; toàn bộ phần còn lại là **rác**.

Nhờ dùng reachability chứ không đếm tham chiếu, các **vòng tham chiếu kín** (A trỏ B, B trỏ A nhưng đứt kết nối với root) vẫn được thu hồi bình thường. Tuy nhiên Java **vẫn bị memory leak** khi một object không còn dùng nhưng vẫn còn đường nối từ GC root (ví dụ `static Map` không giới hạn, `ThreadLocal` quên `remove()`, listener quên hủy).

**Follow-up hay gặp:**
- *"Vì sao Java không dùng đếm tham chiếu (reference counting)?"* → Vì đếm tham chiếu không tự thu hồi được vòng tham chiếu, đồng thời mỗi phép gán biến đa luồng phải cập nhật bộ đếm nguyên tử rất tốn kém cho cache CPU.
- *"Làm sao phân biệt heap dùng nhiều bình thường với memory leak?"* → Heap dao động hình răng cưa lên 80% rồi tụt xuống sau GC là bình thường. Leak chỉ được xác nhận khi **đường đáy sau mỗi lần dọn Old (`jvm.gc.live.data.size`) tăng dần liên tục** qua nhiều giờ/ngày; lúc đó đối chiếu 2 histogram và mở heap dump xem Dominator Tree + Path to GC Roots trong Eclipse MAT.

**Bị trừ điểm:** nói "hết tham chiếu là object bị xóa ngay lập tức", nói "Java có GC nên không bị memory leak", hoặc khuyên gọi `System.gc()` / gán `null` khắp nơi để giải phóng RAM.
:::

:::interview "Vì sao heap chia Young và Old? Minor GC, Major/Full GC và Stop-the-world khác nhau thế nào?"
Heap chia thế hệ dựa trên **weak generational hypothesis** (đa số object chết rất trẻ):
- **Young generation (Eden + S0 + S1):** object mới được cấp cực nhanh qua **TLAB** (tăng con trỏ, không khóa). Khi Eden đầy, **Minor GC** dùng thuật toán **copying**: chỉ chép số ít object còn sống sang Survivor, tăng tuổi rồi xóa sạch Eden. Chi phí phụ thuộc vào *lượng object sống*, không phải lượng rác.
- **Old generation:** object sống qua nhiều lần Minor GC (đạt ngưỡng tuổi tối đa 15, `-XX:MaxTenuringThreshold`, hoặc khi Survivor tràn) được **promote** lên Old. **Major / Full GC** dọn vùng Old hoặc toàn heap nên tốn hơn nhiều.
- **Stop-the-world (STW):** pha dừng mọi thread ứng dụng tại **safepoint** để đảm bảo đồ thị object nhất quán. Các bộ GC hiện đại như G1 và ZGC làm phần lớn công việc với Old chạy **song song (concurrent)** để rút ngắn pha dừng.

**Follow-up hay gặp:**
- *"Nếu một object ở Old trỏ tới object ở Young, làm sao Minor GC biết mà không phải quét toàn bộ Old?"* → Nhờ **write barrier** và **card table**: mỗi khi code gán tham chiếu từ Old vào Young, write barrier đánh dấu ô tương ứng trên card table là "bẩn", nên Minor GC chỉ cần quét các card bẩn đó làm nguồn root bổ sung.
- *"GC log hiện `Pause Young 412M->96M(1024M) 8.731ms` nói lên điều gì?"* → Đó là một lần Minor GC làm giảm heap từ 412 MB xuống 96 MB trên tổng 1.024 MB, dừng ứng dụng 8,7 ms. Nếu thời gian dừng người dùng thấy dài hơn nhiều con số này, cần bật `-Xlog:safepoint` để kiểm tra **Time to Safepoint (TTSP)**.

**Bị trừ điểm:** nói chi phí Minor GC tỷ lệ thuận với lượng rác trong Eden, hoặc không giải thích được vai trò của Survivor/Promotion và Card Table.
:::

## Key takeaways

- GC tìm object còn sống bằng cách lần theo tham chiếu từ GC root; mọi thứ không đi tới được là rác, kể cả vòng tham chiếu kín.
- Chi phí GC vùng Young tỷ lệ với lượng object còn sống phải copy, không phải lượng rác sinh ra.
- Đa số object chết trẻ nên heap chia Young (TLAB + copying, Minor GC ngắn) và Old (promotion khi đủ tuổi/tràn Survivor, dọn hiếm hơn).
- Minor GC không cần quét cả Old nhờ write barrier và card table; thời gian dừng STW thực tế gồm cả Time to Safepoint lẫn thời gian GC.
- Không gọi `System.gc()`, không dùng `finalize()`; theo dõi đường đáy heap sau GC Old để phân biệt dùng nhiều bình thường với leak.
- Memory leak trong Java là tham chiếu bị quên từ GC root; giảm rác trên hot path (tái sử dụng `ObjectMapper`, xử lý theo lô) trước khi đổi GC.
