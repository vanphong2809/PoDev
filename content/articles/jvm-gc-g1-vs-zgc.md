---
id: art-jvm-gc-g1-vs-zgc
slug: jvm-gc-g1-vs-zgc
title: "JVM GC: G1 vs ZGC, cơ chế, tuning và cách chọn cho service latency thấp"
summary: "So sánh sâu G1 và Generational ZGC: cơ chế region/Mixed GC vs colored pointers/load barrier, đọc GC log tìm live set & humongous, tuning heap/code giảm allocation, tránh coordinated omission và quy trình canary."
topic: java
subtopic: "JVM & GC"
level: advanced
readTimeMin: 25
tags: [gc, g1, zgc, jvm, latency, tuning, gc-log]
updatedAt: 2026-12-12
relatedQuestions: [q-java-05, q-java-21]
relatedArticles: [jvm-memory-and-classloading, jvm-production-diagnostics, java-virtual-threads, jvm-gc-fundamentals]
---

API tìm kiếm của bạn có p50 chỉ 25 ms, nhưng cứ mỗi 30 giây p99 lại dựng cột lên 300–400 ms và thỉnh thoảng mất health check hơn 2 giây. Đội vội tăng `-Xmx` từ 8 GB lên 12 GB — gai thưa hơn nhưng lại **dài hơn**. Ở mức Senior, bạn không đoán "ZGC mới hơn nên tốt hơn"; bạn phải đọc được GC log để chứng minh GC là thủ phạm, xác định live set và allocation rate, tinh chỉnh G1 đúng bài trước khi quyết định canary sang Generational ZGC.

*(Đã nắm nguyên lý cơ bản của G1 và ZGC? Bạn có thể lướt nhanh Mục 1 và xem thẳng Mục 2 về Mixed GC vs Colored Pointer/Load Barrier, Mục 3 về đọc log/tuning/benchmark và Mục 6 về rollout production.)*

## 1. Tổng quan: bài toán latency và bản chất của G1 vs ZGC

### 1.1 Vấn đề thực tế trên production

API tìm kiếm sản phẩm của **ShopNow** chạy G1 mặc định với heap 8 GB, giữ sẵn khoảng 3 GB cache sản phẩm trong bộ nhớ. Cam kết dịch vụ (**SLO**) là **p99 < 100 ms**, nhưng thực tế:

- **p50** đạt 25 ms, trong khi **p99** nhảy lên 250–400 ms thành từng gai cách nhau ~30 giây.
- Kiểm tra DB đầu tiên: thời điểm truy vấn chậm không khớp với gai latency.
- Tăng heap lên 12 GB: số lần gai giảm đi nhưng mỗi gai lại **dài hơn** vì G1 được phép mở rộng Young lớn hơn khi mục tiêu dừng vẫn là 200 ms.
- Bật GC log mới lộ thủ phạm: mỗi gai khớp chính xác từng pha **G1 Evacuation Pause** 150–300 ms, và lúc tải cao còn nổ **Pause Full 2,1 giây** khiến load balancer cắt instance khỏi cụm.

### 1.2 Bản chất của GC pause và mô hình tư duy

Nên đọc trước [Garbage Collection cơ bản](jvm-gc-fundamentals) nếu bạn chưa quen GC root và mô hình thế hệ. Để làm chủ G1 và ZGC, chỉ cần nhớ chuỗi nhân quả 3 bước:

1. **Chi phí một pha dừng tỷ lệ với lượng object sống phải chép** (live set được gom trong chu kỳ đó), *không* tỷ lệ với lượng rác.
2. **G1** chia heap thành hàng nghìn region nhỏ để chỉ gom một phần heap trong mỗi lần dừng (**stop-the-world — STW**), nhắm mục tiêu dừng mềm (mặc định 200 ms).
3. **ZGC** đẩy gần như toàn bộ công việc đánh dấu và **dời object (relocate)** sang chạy **song song (concurrent)** với thread ứng dụng để giữ STW **dưới 1 ms** bất kể heap lớn cỡ nào — đổi lại bằng chi phí CPU (barrier) và **headroom** (phần heap trống dự phòng).

```text
  G1  (STW copy):  ===app===| pause 180ms |===app===| pause 240ms |===
  ZGC (concurrent):===app===|p|===app (chạy cùng GC thread)===|p|=====
                            (<1ms)                            (<1ms)
```

Hiểu đúng sự đánh đổi này giúp bạn giải thích chính xác gai latency định kỳ, chọn kích thước heap và bộ thu gom từ số liệu thay vì cảm tính, và dự toán trước chi phí CPU/RAM khi nâng cấp hạ tầng.

## 2. Kiến trúc và cơ chế hoạt động

| Tham số / Khái niệm | Vai trò | Mặc định (JDK 21+) |
|---|---|---|
| `-XX:MaxGCPauseMillis` | Mục tiêu thời gian dừng **mềm** của G1 (không đảm bảo tuyệt đối) | `200` (ms) |
| `-XX:G1HeapRegionSize` | Kích thước 1 region của G1 (1–32 MB, luỹ thừa của 2) | Tự chia để có ~2.048 region |
| **IHOP** (Initiating Heap Occupancy Percent) | Ngưỡng đầy Old để G1 khởi động concurrent marking | Khởi điểm `45%`, tự điều chỉnh thích nghi |
| `-XX:G1ReservePercent` | Vùng heap trống G1 giữ dự phòng để tránh evacuation failure | `10%` |
| **Live set** | Lượng dữ liệu thật sự còn sống sau một chu kỳ dọn Old đầy đủ | Đo từ GC log / `jvm.gc.live.data.size` |
| **Allocation rate** | Tốc độ ứng dụng cấp phát object mới (MB/s) | Đo từ `jvm.gc.memory.allocated` |
| **Humongous object** | Object ≥ **50% kích thước 1 region** của G1 | Cấp thẳng vào chuỗi region liền kề |
| `-XX:SoftMaxHeapSize` | Trần heap mềm cho ZGC cố giữ thấp hơn `-Xmx` | Bằng `-Xmx` |

### 2.1 G1: heap dạng region, Mixed GC và Evacuation Failure

**G1 (Garbage-First, mặc định từ JDK 9)** chia heap thành khoảng 2.048 **region** bằng nhau. Mỗi region linh hoạt đổi vai trò giữa Eden (`E`), Survivor (`S`), Old (`O`), Humongous (`H`) hoặc trống:

```text
  +---+---+---+---+---+---+---+---+---+---+---+---+
  | E | E | S | O | O | H | H | O | E |   | O |   |
  +---+---+---+---+---+---+---+---+---+---+---+---+
  E=Eden  S=Survivor  O=Old  H=Humongous (>=50% region)
```

Một chu kỳ đầy đủ của G1 đi qua 4 pha:
1. **Young Collection (STW):** Eden đầy → dừng ứng dụng, chép object sống sang Survivor mới hoặc promote sang Old, rồi xóa sạch region cũ. Bên trong pha này (bật `-Xlog:gc+phases=debug`) gồm *Pre Evacuate*, *Merge Heap Roots* (gom **Remembered Set — RSet** ghi nhận tham chiếu chéo giữa các region thông qua write barrier), *Evacuate Collection Set* (chiếm đa số thời gian) và *Post Evacuate*.
2. **Concurrent Marking (song song):** Khi Old đạt ngưỡng **IHOP** thích nghi, G1 đánh dấu object sống trong Old bằng thuật toán **SATB (Snapshot-At-The-Beginning)** trong lúc app vẫn chạy.
3. **Remark & Cleanup (STW ngắn):** Chốt kết quả đánh dấu và xếp hạng các region Old theo lượng rác.
4. **Mixed Collection (STW):** Các lần dọn tiếp theo gom cả Young **lẫn những region Old nhiều rác nhất** (đúng tên gọi *Garbage-First*).

Khi tốc độ cấp phát hoặc humongous tăng đột ngột làm G1 không kịp đánh dấu hoặc hết vùng dự trữ `G1ReservePercent`, G1 dính **Evacuation Failure** (JDK cũ ghi `To-space exhausted`) và buộc rơi vào **Full GC** (dù đã chạy đa luồng từ JDK 10 nhưng với heap nhiều GB vẫn dừng hàng giây):

```flow
title: G1 Mixed GC, Evacuation Failure và rơi xuống Full GC
actors: App Threads, G1 Collector, Young/Old Regions, Reserve Space (10%)
App Threads -> Young/Old Regions: cấp phát liên tục (cache nạp thêm + humongous)
G1 Collector -> App Threads: STW — Pause Young / Mixed Collection | Dừng ứng dụng, chọn region nhiều rác nhất.
G1 Collector -> Reserve Space (10%): copy object sống từ Eden + Old nhiều rác
Reserve Space (10%) --> G1 Collector: thành công (khi còn đủ headroom) -> trả region cũ
note: Khi tải tăng đột ngột, IHOP đánh dấu muộn hoặc heap bị phân mảnh humongous
App Threads -> Young/Old Regions: cấp phát vượt tốc độ dọn Old
G1 Collector -> Reserve Space (10%): Evacuation Pause cần chép object sống
Reserve Space (10%) -x G1 Collector: hết region trống! (Evacuation Failure) | Object không chép được kẹt lại region cũ.
G1 Collector -> App Threads: Pause Full (G1 Compaction Pause) 2,1 giây! | Dừng toàn app dồn lại toàn bộ heap.
```

**Số thread của G1:** trong pha STW dùng `ParallelGCThreads` (bằng số CPU nếu ≤ 8; nếu > 8 thì bằng `8 + 5/8 × (CPU - 8)`), còn pha đồng thời dùng `ConcGCThreads` (~1/4 số trên). Cả hai đều tính theo số CPU container mà JVM nhìn thấy.

### 2.2 ZGC và Generational ZGC: Colored Pointers, Load Barrier và Page

**ZGC** (chính thức cho production từ JDK 15, hỗ trợ heap tới 16 TB) giữ thời gian dừng **dưới 1 ms** và gần như **không phụ thuộc kích thước heap** vì mọi pha nặng — kể cả quét stack thread (từ JDK 16) và **di chuyển object (Concurrent Relocate)** — đều chạy song song với ứng dụng:
- Chỉ còn các pha đồng bộ cực ngắn (< 1 ms): `Pause Mark Start`, `Pause Mark End`, `Pause Relocate Start`.
- **Page đa kích cỡ thay vì region cố định:** ZGC dùng small page (2 MB), medium page và large page dành riêng cho từng object lớn → **loại bỏ hoàn toàn nỗi đau humongous allocation** như G1.
- **Lập lịch chủ động:** ZGC không chờ heap đầy mới chạy mà ước lượng allocation rate để khởi động sớm (*allocation rate*), chạy chủ động (*proactive*) hoặc định kỳ (`ZCollectionInterval`), cố giữ heap dưới `-XX:SoftMaxHeapSize`.

Điểm tinh vi nhất của ZGC là cách cho phép thread ứng dụng đọc object **trong khi GC đang dời object đó sang địa chỉ mới** mà không dừng ứng dụng, nhờ cặp đôi **Colored Pointer** (dùng vài bit trạng thái trong con trỏ 64 bit) và **Load Barrier** (đoạn mã JIT chèn vào mỗi lần đọc tham chiếu từ heap):

```flow
title: ZGC Concurrent Relocate với Colored Pointer và Load Barrier (self-healing)
actors: App Thread, Load Barrier (JIT), ZGC Worker, Heap Pages (Cũ -> Mới)
ZGC Worker -> Heap Pages (Cũ -> Mới): chọn page nhiều rác, dời Customer #9 sang địa chỉ mới
App Thread -> Load Barrier (JIT): đọc tham chiếu order.customer (đang mang bit màu cũ)
Load Barrier (JIT) -> Load Barrier (JIT): kiểm tra bit màu của con trỏ 64-bit | Phát hiện con trỏ chưa cập nhật.
Load Barrier (JIT) -> Heap Pages (Cũ -> Mới): tra bảng forwarding tìm địa chỉ mới (hoặc tự copy nếu GC chưa kịp)
Heap Pages (Cũ -> Mới) --> Load Barrier (JIT): trả địa chỉ mới hợp lệ
Load Barrier (JIT) -> App Thread: ghi đè con trỏ mới ngay vào order.customer (self-healing) | Lần đọc sau đi thẳng đường nhanh!
App Thread -> App Thread: dùng Customer #9 bình thường, KHÔNG có STW pause
```

**Tiến hóa sang Generational ZGC (JEP 439):** ZGC đời đầu quét toàn bộ heap mỗi chu kỳ và ánh xạ heap vào 3 dải địa chỉ ảo (khiến RSS báo ảo gấp 3×). **Generational ZGC** tách riêng Young và Old (bổ sung **store barrier** bên cạnh load barrier), cắt mạnh chi phí CPU, giảm headroom cần thiết và bỏ luôn lỗi báo RSS gấp 3:

| Phiên bản JDK | Cách bật Generational ZGC |
|---|---|
| **JDK 21–22** | `-XX:+UseZGC -XX:+ZGenerational` |
| **JDK 23** | `-XX:+UseZGC` (generational đã là mặc định) |
| **JDK 24+** | `-XX:+UseZGC` (chế độ không phân thế hệ đã bị gỡ) |

*(Ghi chú thêm: **Shenandoah** của Red Hat cũng hướng tới pause thấp với concurrent relocation không dùng colored pointer, và có chế độ generational chính thức ở JDK 25.)*

### 2.3 Cái giá của ZGC và ảnh hưởng của CPU container

Pause dưới 1 ms của ZGC đánh đổi bằng 3 khoản chi phí thật:
1. **CPU:** Load/store barrier chạy trên đường đọc/ghi tham chiếu và các thread ZGC chạy liên tục song song với app → throughput thường thấp hơn G1 khoảng vài phần trăm tới hơn 10%.
2. **Headroom RAM:** Ứng dụng vẫn cấp phát trong lúc ZGC đang dọn. Nếu cấp phát nhanh hơn tốc độ dọn và cạn heap, thread ứng dụng bị chặn cứng — gọi là **`Allocation Stall`**, có thể kéo dài hàng chục đến hàng trăm ms và phá nát p99.
3. **CPU throttling trong Kubernetes:** `limits.cpu` được thực thi bằng CFS quota theo chu kỳ 100 ms. Nếu đặt `limits.cpu` quá sát mức dùng trung bình, thread app + thread ZGC ăn sạch quota trong 40 ms đầu rồi bị kernel đóng băng 60 ms còn lại → p99 dựng gai trong khi GC log báo pause < 1 ms, đồng thời làm ZGC dọn không kịp và nổ Allocation Stall! Kiểm tra ngay metric `container_cpu_cfs_throttled_periods_total`.

## 3. Triển khai thực tế và kiểm thử

Mục này đi trọn quy trình tuning thực chiến trên `search-service` của **ShopNow**: đọc log → đo live set → tối ưu G1 & code → thử ZGC → benchmark công bằng.

### 3.1 Bật và đọc GC log G1 để đo Live Set

Luôn bật unified GC + safepoint logging có xoay vòng file trên production (overhead không đáng kể):

```bash
java -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
     -XX:+UseG1GC -Xms8g -Xmx8g -jar search-service.jar
```

Đoạn log ghi lại đúng chuỗi sự cố ở Mục 1.1 (đã rút gọn cho dễ quét mắt):

```text
[120.4s] GC(41) Pause Young (Normal) 5120M->3210M(8192M) 38.2ms
[151.1s] GC(42) Pause Young (Normal) 5180M->3390M(8192M) 182.7ms
[152.0s] GC(43) Pause Young (Concurrent Start) (Humongous) 5900M->4100M 96.1ms
[158.3s] GC(44) Pause Young (Mixed) 6300M->4800M(8192M) 241.5ms
[201.7s] GC(51) Pause Young (Evacuation Failure) 7900M->7800M(8192M) 310.4ms
[203.2s] GC(52) Pause Full (G1 Compaction Pause) 8150M->3600M(8192M) 2104.9ms
```

Bốn kết luận đọc ra ngay từ 6 dòng log:
1. **Live set thật ≈ 3,6 GB:** lấy con số sau `Pause Full` (`3600M`) hoặc sau một chu kỳ dọn Old hoàn chỉnh — *không* lấy con số sau `Pause Young` (`4800M`, `7800M`) vì khi đó Old vẫn còn đầy rác chưa dọn.
2. **Heap 8 GB đang quá chật:** quy tắc khởi điểm thực chiến cho G1 là **heap ≈ 3–4× live set** (tức 11–14 GB cho live set 3,6 GB) để có đủ headroom cho Young và concurrent marking.
3. **`G1 Humongous Allocation`:** ứng dụng tạo mảng/chuỗi ≥ 2 MB (với region 4 MB) kích hoạt đánh dấu sớm và phân mảnh heap.
4. **`Evacuation Failure` → `Pause Full 2,1 giây`:** chính là cú treo làm rớt health check.

### 3.2 Tuning G1 từ số liệu và giảm allocation rate ngay trong code

Bước 1: chỉnh đúng từng nhóm cờ (cố định heap, chạm trước bộ nhớ thật, hạ mục tiêu pause xuống 100 ms và tăng region lên 16 MB để nâng ngưỡng humongous từ 2 MB lên 8 MB):

```bash
java -XX:+UseG1GC \
     -Xms14g -Xmx14g -XX:+AlwaysPreTouch \
     -XX:MaxGCPauseMillis=100 \
     -XX:G1HeapRegionSize=16m \
     -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
     -jar search-service.jar
```

Nhớ đảm bảo `limits.memory` container đủ cho 14 GB heap cộng phần non-heap (xem [Bộ nhớ JVM](jvm-memory-and-classloading)). Hạ `MaxGCPauseMillis` quá thấp (10–20 ms) khiến G1 co Young quá nhỏ, chạy GC dày đặc và sụt throughput.

Bước 2 — thường mang lại hiệu quả lớn hơn mọi cờ JVM: **cắt rác ngay trên đường nóng**. Trong `search-service`, mỗi request boxing hàng nghìn `Long` và build chuỗi JSON nhiều MB (chạm ngưỡng humongous!):

```java
// TRƯỚC: boxing List<Long> + tạo chuỗi JSON nhiều MB trên heap (dễ thành Humongous)
List<Long> ids = hits.stream().map(Hit::productId).collect(Collectors.toList());
String json = objectMapper.writeValueAsString(toResponse(ids));
response.getWriter().write(json);

// SAU: mảng nguyên thuỷ long[] + stream thẳng JSON ra OutputStream, không cấp chuỗi lớn
long[] ids = hits.stream().mapToLong(Hit::productId).toArray();
objectMapper.writeValue(response.getOutputStream(), toResponse(ids));
```

Sau khi tối ưu G1 và code, ShopNow hết hẳn Full GC và p99 hạ xuống ~130 ms (số liệu minh hoạ) — nhưng vẫn chưa đạt SLO < 100 ms mỗi khi cache biến động mạnh.

### 3.3 Thử nghiệm Generational ZGC và đọc dòng log cần cảnh giác

Với JDK 21 (bỏ `-XX:+ZGenerational` từ JDK 23+ vì đã mặc định), cấu hình ZGC gọn hơn G1 rất nhiều — tham số quan trọng nhất là đủ heap headroom:

```bash
java -XX:+UseZGC -XX:+ZGenerational \
     -Xms14g -Xmx14g -XX:+AlwaysPreTouch \
     -Xlog:gc*,safepoint:file=/logs/gc.log:time,uptime,level,tags:filecount=5,filesize=20m \
     -jar search-service.jar
```

Phân biệt đúng 2 dòng log quan trọng nhất của ZGC:

```text
[...][info][gc] GC(120) Major Collection (Proactive) 9012M(64%)->4120M(29%) 1.832s
[...][info][gc] Allocation Stall (http-nio-8080-exec-17) 12.403ms
```

- `Major Collection ... 1.832s`: thời gian chạy **đồng thời** của chu kỳ dọn (ứng dụng vẫn phục vụ bình thường) → **không phải pause**.
- `Allocation Stall ... 12.403ms`: thread HTTP thật sự bị chặn đứng 12,4 ms vì cạn heap → **cảnh báo đỏ**, cần tăng heap headroom, tăng CPU hoặc giảm allocation rate.

### 3.4 Benchmark công bằng (tránh Coordinated Omission)

Đừng chỉ nhìn log rồi kết luận. So sánh G1 và ZGC cần một bài kiểm thử tải nghiêm túc:
1. **Cố định biến số:** cùng bản build, cùng heap, cùng CPU, cùng dữ liệu cache đã warm-up; chạy tối thiểu 30–60 phút để đi qua nhiều chu kỳ Old GC.
2. **Dùng tải cố định tốc độ (fixed-rate)** bằng `wrk2` hoặc Gatling (ví dụ `-R 2000` req/giây) để tránh lỗi **coordinated omission** — các công cụ kiểu "chờ request trước xong mới bắn tiếp" sẽ vô tình ngừng bắn đúng lúc JVM đang STW pause, che giấu mất chính các gai p99.9!

```bash
# Bắn tải cố định 2.000 req/s trong 30 phút bằng wrk2 để đo p99/p99.9 trung thực
wrk2 -t8 -c200 -d30m -R2000 --latency http://search-staging:8080/api/search?q=phone
```

Kết quả đo đối chiếu tại ShopNow (số liệu minh hoạ):

| Chỉ số | G1 (sau tuning) | Generational ZGC | Nhận xét |
|---|---|---|---|
| **p50 độ trễ** | 18 ms | 19 ms | Gần như không đổi |
| **p99 độ trễ** | 130 ms | **41 ms** | Giảm > 3×, đạt SLO 100 ms |
| **p99.9 độ trễ** | 310 ms | **62 ms** | Hết gai độ trễ dài |
| **Pause STW dài nhất** | 240 ms | **0,4 ms** | Đúng bản chất ZGC < 1 ms |
| **CPU trung bình** | 2,1 nhân | **2,4 nhân** | Trả thêm ~14% CPU cho barrier & concurrent GC |
| **Allocation Stall** | Không áp dụng | **0** | Đủ headroom RAM và CPU |

Nếu dịch vụ không có SLO p99 chặt, chi phí +14% CPU đó là hoàn toàn không cần thiết.

## 4. Bẫy thường gặp và sự cố

### 4.1 Humongous Allocation làm G1 phân mảnh và nổ Full GC

- **Triệu chứng:** GC log ngập `G1 Humongous Allocation`, concurrent marking khởi chạy liên tục dù tổng heap còn trống nhiều, thỉnh thoảng nổ `Pause Full`.
- **Nguyên nhân:** Object lớn ≥ 50% kích thước region (mảng `byte[]` lớn, chuỗi JSON nhiều MB, `ArrayList` phình to) phải tìm chuỗi region trống liền kề. Nếu là mảng nguyên thủy không chứa tham chiếu và chết sớm, G1 dọn được ở Young; ngược lại phải đợi chu kỳ đánh dấu Old.
- **Cách phát hiện:** Bật `-Xlog:gc+humongous=debug` hoặc dùng JFR lọc sự kiện cấp phát object lớn (`jdk.ObjectAllocationOutsideTLAB`).
- **Cách sửa:** Stream dữ liệu thay vì build mảng/chuỗi khổng lồ (như Mục 3.2), hoặc tăng `-XX:G1HeapRegionSize` (lên 16m/32m) để nâng ngưỡng humongous.

### 4.2 Evacuation Failure và Full GC kéo dài nhiều giây

- **Triệu chứng:** Log hiện `Evacuation Failure` (hoặc `To-space exhausted` ở JDK cũ), ngay sau đó là `Pause Full (G1 Compaction Pause)` kéo dài vài giây làm rớt health check.
- **Nguyên nhân:** Hết region trống để copy object sống khi đang dọn do heap quá chật so với live set, IHOP dự đoán sai lúc tải đổi đột ngột khiến marking chạy muộn, hoặc ứng dụng đang bị memory leak.
- **Cách phát hiện:** Mức heap sau GC tiến sát `-Xmx`; kiểm tra xem đường đáy live set sau mỗi chu kỳ có tăng không ngừng không.
- **Cách sửa:** Nếu live set tăng dần → chụp heap dump vá leak trước (xem [Chẩn đoán JVM production](jvm-production-diagnostics)). Nếu live set ổn định → tăng heap lên 3–4× live set hoặc hạ nhẹ ngưỡng khởi động marking.

### 4.3 Allocation Stall làm p99 của ZGC tệ hơn cả G1

- **Triệu chứng:** Đổi sang ZGC xong, pause log báo 0,3 ms nhưng p99 của API lại cao hơn lúc chạy G1.
- **Nguyên nhân:** Thiếu heap headroom, thiếu CPU (hoặc bị container CFS throttling), hoặc quên bật `-XX:+ZGenerational` trên JDK 21–22 khiến ZGC chạy không kịp tốc độ cấp phát.
- **Cách phát hiện:** Tìm dòng `Allocation Stall` trong GC log hoặc sự kiện JFR `jdk.ZAllocationStall`, kết hợp kiểm tra `container_cpu_cfs_throttled_periods_total`.
- **Cách sửa:** Tăng heap headroom, nới `limits.cpu` (hoặc bỏ CPU limit nếu policy cụm cho phép), bật `-XX:+ZGenerational` trên JDK 21–22 và giảm allocation rate từ code.

### 4.4 Cố định kích thước Young (`-Xmn`, `-XX:NewSize`, `-XX:NewRatio`) trên G1

- **Triệu chứng:** Đã đặt `-XX:MaxGCPauseMillis=100` nhưng G1 vẫn dừng 300–500 ms thất thường.
- **Nguyên nhân:** Cấu hình cũ từ thời CMS/Parallel copy sang mang theo `-Xmn` hoặc `-XX:NewRatio`, trói cứng kích thước Young khiến G1 mất khả năng co giãn Young để bám mục tiêu pause.
- **Cách phát hiện:** Chạy `jcmd <pid> VM.flags` kiểm tra toàn bộ cờ thực tế (bao gồm cờ tiêm từ `JAVA_TOOL_OPTIONS` của Helm chart/base image).
- **Cách sửa:** Gỡ bỏ mọi cờ cố định Young, chỉ giữ mục tiêu `MaxGCPauseMillis` để G1 tự điều phối.

:::pitfall Tăng `-Xmx` thật lớn để "hết GC" là phản tác dụng
Tăng heap làm GC xảy ra thưa hơn nhưng **không** làm mỗi lần dừng rẻ đi (với G1, Young rộng ra còn khiến mỗi lần dừng dài hơn nếu không hạ `MaxGCPauseMillis`). Nếu đang có memory leak, tăng heap chỉ dời thời điểm OOM chậm đi vài giờ và trong container còn ăn lấn vào phần non-heap gây OOMKilled. Luôn đo live set và allocation rate trước khi đổi heap.
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Tiêu chí | Parallel GC | G1 GC (mặc định JDK 9+) | Generational ZGC (JDK 21+) |
|---|---|---|---|
| **Pause STW điển hình** | Hàng trăm ms tới nhiều giây (tăng theo heap) | Hàng chục–vài trăm ms (bám `MaxGCPauseMillis`, tùy live set) | **< 1 ms**, không phụ thuộc kích thước heap |
| **Throughput** | Cao nhất | Cao | Thấp hơn G1 ~vài % tới > 10% |
| **CPU dư cần thiết** | Thấp nhất | Vừa (cho concurrent marking) | Cao hơn (barrier + concurrent threads) |
| **Headroom RAM** | Ít nhất | Vừa (RSet tốn vài % + cần headroom 3–4× live set) | Cần headroom lớn để tránh Allocation Stall |
| **Số cờ cần tinh chỉnh** | Ít | Nhiều hơn | Rất ít (chủ yếu kích thước heap) |
| **Sự cố đặc trưng** | Full GC pause rất dài | Humongous, Evacuation Failure, Full GC | Allocation Stall, nhạy cảm với CPU throttling |

**Khi nào KHÔNG nên chuyển sang ZGC:**
- **Service REST thông thường đã đạt SLO trên G1** và GC log sạch pause dài: đổi sang ZGC chỉ tốn thêm 10–15% CPU vô ích.
- **Gai p99 không trùng với mốc thời gian trong GC log:** thủ phạm nằm ở database, lock, Time-to-Safepoint hoặc CPU throttling — đổi GC không giải quyết được.
- **Batch job / ETL chỉ quan tâm tổng thời gian hoàn thành:** dùng Parallel GC hoặc G1 cho throughput cao hơn hẳn ZGC.
- **Pod bị ép sát CPU và RAM (ví dụ 1–2 CPU, 1–2 GB RAM):** ZGC không đủ CPU/headroom để chạy song song và dễ dính Allocation Stall.

```text
Chọn bộ GC và bước tuning từ đâu?
├─ Container rất nhỏ (< 2 CPU / < 1,8 GB RAM) -> Serial (hoặc ép G1 nếu cần ổn định)
├─ Batch / ETL ưu tiên throughput tối đa     -> Parallel GC
├─ Service API thông thường, p99 đã đạt SLO  -> Giữ G1 mặc định
└─ p99 vượt SLO và GC log chứng minh trùng GC pause?
   ├─ Chưa giảm rác code / chưa tuning G1    -> Sửa allocation + đặt heap 3-4x live set
   └─ Đã tuning G1 mà pause vẫn vượt SLO (hoặc heap hàng chục GB)
      └─ Có dư CPU & headroom RAM? -> Canary sang Generational ZGC
```

## 6. Vận hành production

### 6.1 Metric Micrometer cần theo dõi và cảnh báo

| Metric | Ý nghĩa | Ngưỡng cảnh báo gợi ý |
|---|---|---|
| `jvm.gc.pause` (count, max theo `cause`) | Tần suất và độ dài từng lần pause | `max` vượt ngân sách p99, hoặc có bất kỳ `Full GC` nào |
| `jvm.gc.memory.allocated` | Allocation rate (MB/s) | Tăng đột biến sau release mới |
| `jvm.gc.memory.promoted` | Tốc độ đẩy object lên Old | Tăng cao liên tục → nguy cơ Mixed/Full GC |
| `jvm.gc.live.data.size` | Live set sau chu kỳ dọn Old | Tăng liên tục nhiều ngày → dấu hiệu memory leak |
| `container_cpu_cfs_throttled_periods_total` | Tỷ lệ chu kỳ bị bóp CPU trong K8s | > 5–10% (đặc biệt nguy hiểm với ZGC) |

### 6.2 Quy trình chuyển G1 sang ZGC an toàn bằng Canary

1. **Chốt baseline trên G1:** ghi lại p50/p99/p99.9, CPU, RSS, tần suất và độ dài pause trong khung giờ cao điểm.
2. **Xác nhận bằng chứng trùng khớp:** đặt biểu đồ gai latency cạnh timestamp của GC log + safepoint log để loại trừ TTSP và CPU throttling.
3. **Canary 1–2 pod với ZGC:** cấp heap bằng hoặc lớn hơn 10–20% so với G1 và đảm bảo `limits.cpu` có phần dư (trên JDK 21–22 nhớ bật `-XX:+ZGenerational`).
4. **Đo đối chiếu cùng khung giờ tải:** kiểm tra mức cải thiện p99/p99.9, mức CPU tăng thêm, RSS và xác nhận **0 `Allocation Stall`**.
5. **Rollout dần toàn cụm** nếu chi phí CPU/RAM chấp nhận được, và luôn giữ cấu hình G1 sẵn sàng rollback.

:::tip Cố định `-Xms` = `-Xmx` và bật `-XX:+AlwaysPreTouch` cho service latency thấp
Đặt `-Xms` bằng `-Xmx` ngăn JVM co giãn heap giữa lúc đang phục vụ traffic. Kèm theo `-XX:+AlwaysPreTouch` để OS cấp phát sẵn toàn bộ trang nhớ vật lý ngay lúc khởi động thay vì dính page fault lúc nhận request đầu tiên (đánh đổi: thời gian startup tăng vài giây khi heap lớn).
:::

## 7. Checklist khi Review PR và Cấu hình GC

- **Đã đổi đúng một tham số mỗi lần tuning và có số đo trước/sau chưa?** Tránh thay cùng lúc 5–6 cờ JVM mà không biết cờ nào có tác dụng.
- **Có cờ cấm với G1 như `-Xmn`, `-XX:NewSize`, `-XX:NewRatio` sót lại từ cấu hình cũ không?** Xác minh bằng `jcmd <pid> VM.flags`.
- **Đã kiểm tra phiên bản JDK khi bật ZGC chưa?** JDK 21–22 bắt buộc thêm `-XX:+ZGenerational`; JDK 23+ đã là mặc định; không copy mù quáng cờ giữa các bản JDK.
- **Mức CPU và RAM của pod có đủ headroom cho ZGC không?** Kiểm tra `container_cpu_cfs_throttled_periods_total` để tránh bóp CPU gây Allocation Stall.
- **Đã rà đường nóng xem có tạo `String`/mảng khổng lồ (≥ 50% region) hay boxing trong vòng lặp không?** Tối ưu allocation trong code trước khi nâng RAM.
- **GC + safepoint log có xoay vòng file (`filecount`, `filesize`) đã bật sẵn trong `JAVA_TOOL_OPTIONS` chưa?**

## 8. Góc phỏng vấn

:::interview "So sánh G1 và ZGC: bạn chọn bộ thu gom nào cho service cần độ trễ thấp?"
**Không chọn ngay theo cảm tính** — trả lời theo quy trình kỹ sư:
1. **Xác nhận mục tiêu & bằng chứng:** SLO p99/p99.9 là bao nhiêu, và đã đối chiếu GC log + safepoint log để chứng minh gai latency *trùng* với GC pause chưa?
2. **So sánh cơ chế:**
   - **G1** (mặc định JDK 9+) chia heap thành region (1–32 MB), gom Young và Mixed bằng STW copy, bám mục tiêu pause mềm `MaxGCPauseMillis` (200 ms). Thời gian dừng phụ thuộc lượng object sống phải copy; dễ gặp **humongous object** (≥ 50% region) và **evacuation failure** → Full GC vài giây.
   - **ZGC** thực hiện mark, relocate, remap **song song** nhờ **colored pointers** và **load barrier** (self-healing), giữ STW **< 1 ms** bất kể kích thước heap. Từ JDK 21 có **Generational ZGC** (`-XX:+ZGenerational`, mặc định từ JDK 23, duy nhất ở JDK 24+) giúp giảm mạnh CPU và headroom cho tải nhiều object chết trẻ.
3. **Đánh đổi:** ZGC trả giá bằng thêm CPU (vài % tới > 10%) và cần headroom RAM/CPU đủ lớn để không nổ **Allocation Stall**.
4. **Quyết định:** mặc định bắt đầu với G1 + tuning; chỉ canary sang Generational ZGC khi chứng minh pause G1 vượt SLO chặt hoặc heap hàng chục GB và có ngân sách CPU/RAM.

**Follow-up hay gặp:**
- *"Colored pointer và load barrier của ZGC hoạt động thế nào khi object đang bị dời?"* → Vài bit trong con trỏ 64-bit lưu trạng thái màu GC. Mỗi khi app đọc tham chiếu từ heap, load barrier do JIT chèn vào kiểm tra bit màu: nếu màu "xấu" (object đang/đã bị dời), barrier tra địa chỉ mới, tự sửa con trỏ ngay tại chỗ (**self-healing**) rồi trả về, nên ứng dụng không phải dừng STW và lần đọc kế tiếp đi theo đường nhanh.
- *"Khi chuyển G1 sang ZGC trên production, bạn rollout và kiểm soát rủi ro thế nào?"* → Chốt baseline G1 → canary 1–2 pod ZGC với heap lớn hơn 10–20% và CPU limit có phần dư → so sánh cùng khung giờ tải (p99/p99.9, CPU tăng bao nhiêu, RSS, số lần `Allocation Stall` phải bằng 0) → rollout dần và giữ nút quay về G1.

**Bị trừ điểm:** nói "ZGC không có pause chút nào", nói "ZGC mới hơn nên luôn tốt hơn G1", hoặc không biết phiên bản nào cần cờ `-XX:+ZGenerational`.
:::

:::interview "Bạn tuning GC cho một service Java thế nào? Đọc GC log ra sao?"
Quy trình luôn bắt đầu từ **đo đạc**, mỗi lần chỉ thay đổi một thứ và đo lại dưới cùng mức tải (dùng tải fixed-rate tránh coordinated omission):
1. **Bật log chuẩn (JDK 9+):** `-Xlog:gc*,safepoint:file=gc.log:time,uptime,level,tags:filecount=5,filesize=20m`.
2. **Đọc log xác định 3 số liệu:** **live set** (lấy heap sau lần dọn Old/Full, tăng dần là dấu hiệu leak), **allocation rate**, và sự cố cụ thể (`G1 Humongous Allocation`, `Evacuation Failure`, `Pause Full`, hay `Allocation Stall`).
3. **Định cỡ heap:** đặt `-Xms = -Xmx` (+ `-XX:+AlwaysPreTouch`); với G1 khởi điểm khoảng **3–4× live set** (trong container giữ `MaxRAMPercentage` 70–75% chừa non-heap).
4. **Chỉnh đúng cờ G1:** chỉ chỉnh `MaxGCPauseMillis` theo SLO và tăng `G1HeapRegionSize` nếu có humongous — **tuyệt đối không** đặt `-Xmn`/`NewRatio` cố định Young.
5. **Tối ưu code trước khi đổi GC:** cắt rác trên hot path (stream JSON thay vì build `String` lớn, dùng mảng nguyên thủy tránh boxing).

**Follow-up hay gặp:**
- *"Vì sao tăng `-Xmx` từ 8 GB lên 12 GB có thể làm GC pause của G1 dài hơn?"* → Khi heap rộng hơn mà vẫn giữ `MaxGCPauseMillis=200`, G1 được phép mở rộng kích thước Young lên lớn hơn để giảm tần suất GC; kết quả mỗi lần Evacuation Pause có thể phải copy nhiều object sống hơn nên gai pause dài hơn.
- *"Humongous object là gì và tại sao nó gây hại cho G1?"* → Là object lớn ≥ 50% kích thước 1 region. G1 phải cấp chúng vào các region liền kề ngoài Eden, dễ gây phân mảnh heap, kích hoạt concurrent marking sớm và dẫn tới Evacuation Failure/Full GC. Khắc phục bằng cách xử lý streaming/chia nhỏ object hoặc tăng `G1HeapRegionSize`.

**Bị trừ điểm:** thay cùng lúc nhiều cờ JVM mà không đo baseline, cố định `-Xmn` khi dùng G1, hoặc đề xuất tăng `-Xmx` thật lớn để "hết GC".
:::

## Key takeaways

- Thời gian dừng của G1 phụ thuộc chủ yếu vào lượng object sống phải copy, không phải lượng rác; G1 mặc định nhắm mục tiêu dừng mềm 200 ms.
- Hai điểm yếu kinh điển của G1 là humongous object (≥ 50% kích thước region) và evacuation failure dẫn tới Full GC kéo dài nhiều giây.
- ZGC chạy mark và relocate đồng thời nhờ colored pointers và load barrier (self-healing), giữ pause < 1 ms nhưng tốn thêm CPU và headroom RAM.
- Generational ZGC cần cờ `-XX:+ZGenerational` trên JDK 21–22, mặc định từ JDK 23 và là chế độ duy nhất từ JDK 24+; sự cố đặc trưng là Allocation Stall.
- Tuning GC luôn đi từ GC + safepoint log: đo live set, đặt `-Xms = -Xmx` (~3–4× live set cho G1), cấm cố định Young (`-Xmn`) và giảm rác trong code trước.
- Chỉ chuyển sang ZGC khi chứng minh được gai latency trùng GC pause, benchmark tránh coordinated omission và rollout canary có theo dõi CPU throttling.
