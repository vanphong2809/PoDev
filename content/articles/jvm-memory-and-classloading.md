---
id: art-jvm-memory-and-classloading
slug: jvm-memory-and-classloading
title: "Bộ nhớ JVM: heap, stack, metaspace, class loading và OutOfMemoryError"
summary: "Bản đồ vùng nhớ JVM (heap, stack, metaspace, direct memory), container RSS vs OOMKilled, cơ chế class loading & parent delegation, phân biệt các lỗi OOM/ClassNotFound và cấu hình Spring Boot + AppCDS."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 24
tags: [jvm, heap, stack, metaspace, classloader, oom, container]
updatedAt: 2026-12-12
relatedQuestions: [q-java-17, q-java-19, q-java-22]
relatedArticles: [jvm-gc-g1-vs-zgc, jvm-production-diagnostics, java-platform-basics, jvm-gc-fundamentals]
---

Một pod Spring Boot giới hạn 2 GB RAM cứ chạy job xuất PDF là bị Kubernetes giết với trạng thái **OOMKilled** (exit code 137) mà trong log không hề có dòng `OutOfMemoryError` nào. Phản xạ tăng `-Xmx` từ 1,8 GB lên 1,9 GB chỉ khiến pod chết nhanh hơn. Muốn sửa đúng chỗ thay vì đoán mò, bạn phải hiểu toàn bộ bản đồ bộ nhớ ngoài heap của JVM, giới hạn RSS của container và cơ chế nạp class đứng sau các lỗi Metaspace hay `NoClassDefFoundError`.

*(Đã nắm cơ bản stack/heap? Bạn có thể lướt nhanh Mục 1–2.1 và đi thẳng vào Mục 2.2–2.4 về vùng ngoài heap, OOMKilled trong container và Parent Delegation, rồi xem cấu hình K8s & NMT ở Mục 3.)*

## 1. Tổng quan: bài toán và bản chất của bộ nhớ JVM

### 1.1 Ba sự cố thực tế tại ShopNow

Trong cùng một tháng vận hành `order-service` trên Kubernetes, đội backend của **ShopNow** đụng liền ba sự cố tưởng không liên quan:

1. **Pod 2 GB chết OOMKilled không dấu vết:** Đặt `-Xmx1800m` trong pod `limits.memory: 2Gi`. Tối nào job xuất hoá đơn PDF chạy, pod lại restart với mã 137. Tăng `-Xmx` lên `1900m` làm pod chết **dày hơn**, và log Java hoàn toàn sạch `OutOfMemoryError`.
2. **Lỗi ép kiểu vô lý trên staging:** Bật Spring DevTools xong gặp `ClassCastException: com.shopnow.Order cannot be cast to com.shopnow.Order`.
3. **Tràn Metaspace trên server cũ:** Triển khai lại ứng dụng nhiều lần lên cùng một Tomcat mà không khởi động lại JVM → báo `OutOfMemoryError: Metaspace`.

Cả ba đều đến từ hai điểm mù phổ biến: coi **heap là toàn bộ RAM của JVM**, và quên rằng JVM định danh một class bằng **tên đầy đủ cộng với class loader** đã nạp nó.

### 1.2 Bản đồ bộ nhớ JVM và hai ranh giới độc lập

Khi khởi chạy (xem nền tảng ở [JDK, JRE và JVM](java-platform-basics) và [Kiểu dữ liệu trong Java](java-types-and-values)), JVM xin RAM từ hệ điều hành rồi chia thành nhiều vùng nhớ riêng biệt. Toàn bộ các vùng này cộng lại tạo nên **RSS (Resident Set Size)** — lượng RAM thật tiến trình đang chiếm và là con số Kubernetes so với `limits.memory`:

```text
  Tổng RAM tiến trình Java (RSS) <= Container limits.memory
  +----------------------------------------------------------+
  | Heap (-Xmx): object, mảng, String pool (GC quản lý)      |
  +----------------------------------------------------------+
  | Metaspace: metadata class, method, bytecode (native)     |
  | Code Cache: mã máy do JIT compiler biên dịch (~240 MB)   |
  | Thread Stack: stack riêng mỗi thread (~1 MB x số thread) |
  | Direct Memory: ByteBuffer.allocateDirect, Netty, NIO     |
  | Nội bộ JVM: cấu trúc GC, JIT, thư viện native, malloc    |
  +----------------------------------------------------------+
```

Mô hình tư duy quan trọng nhất của bài này là **hai giới hạn hoàn toàn độc lập**:
- **Giới hạn bên trong JVM** (kiểm tra trên *từng vùng*, ví dụ `-Xmx`, `-XX:MaxMetaspaceSize`): khi chạm trần, chính JVM phát hiện và ném `OutOfMemoryError` kèm tên vùng cụ thể.
- **Giới hạn của container** (kiểm tra trên *tổng RSS*): khi vượt `limits.memory`, **kernel Linux OOM Killer** giết thẳng tiến trình (exit code 137) — ứng dụng tắt phụt, không kịp ghi log hay heap dump.

Nắm vững bản đồ này giúp bạn chọn `-Xmx` chuẩn trên Kubernetes, đọc tên `OutOfMemoryError` để khoanh đúng vùng cạn, giải thích bản chất pass-by-value / thread-safety của biến cục bộ, và xử lý gọn các lỗi class loading hay xung đột jar.

## 2. Kiến trúc bộ nhớ và cơ chế nạp class

### 2.1 Stack, Heap, Pass-by-value và Escape Analysis

Khi thread gọi `placeOrder(cart)` tạo `new Order()` rồi gọi `applyDiscount(order, 10)`, JVM đẩy một **stack frame** mới (chứa mảng biến cục bộ, ngăn xếp toán hạng và địa chỉ trả về) lên **thread stack** riêng của thread đó:

```text
  Thread Stack                        Java Heap
  +-----------------------+
  | applyDiscount()       |
  |   o       = ref #1 ---+-----+
  |   percent = 10        |     |
  +-----------------------+     v
  | placeOrder()          |   +----------------+
  |   order   = ref #1 ---+-->| Order #1       |
  |   cart    = ref #7 ---+-+ |  discount = 10 |
  +-----------------------+ | +----------------+
                            +>| Cart #7        |
                              +----------------+
```

- **Java luôn pass-by-value:** tham số luôn là một *bản sao*. Với object, bản sao đó là bản sao của tham chiếu. Do vậy `o.setDiscount(10)` sửa trực tiếp `Order #1` trên heap (nơi gọi thấy), còn `o = new Order()` chỉ đổi bản sao trên frame của `applyDiscount` (nơi gọi không thấy).
- **An toàn đa luồng tự nhiên của biến cục bộ:** mỗi thread có stack riêng nên biến cục bộ không bao giờ bị thread khác chạm tới; chỉ object nằm trên heap mới có thể bị chia sẻ và cần đồng bộ.
- **Tràn stack (`StackOverflowError`):** đệ quy quá sâu vượt kích thước stack (`-Xss`, mặc định ~1 MB trên Linux 64-bit). Frame do JIT sinh thường gọn hơn frame interpreter nên cùng một hàm đệ quy có thể tràn lúc mới khởi động nhưng chạy qua sau khi đã warm-up.
- **Escape analysis (tối ưu ngầm của C2 JIT):** với code nóng đã được C2 tối ưu, nếu JIT chứng minh một object không "thoát" khỏi method (không gán field, không return, không truyền vào hàm không inline được), nó áp dụng **scalar replacement** (rã từng field thành biến cục bộ/thanh ghi thay vì cấp trên heap) hoặc **lock elision** (xóa luôn `synchronized` trên object không thoát khỏi thread). Về ngữ nghĩa lập trình, object vẫn coi là nằm trên heap — đừng viết code dựa cứng vào tối ưu này.

### 2.2 Các vùng ngoài heap, Compressed OOPs và cơ chế OOMKilled

| Vùng nhớ / Tham số | Vai trò | Mặc định (OpenJDK 64-bit) |
|---|---|---|
| **Metaspace** (`-XX:MaxMetaspaceSize`) | Metadata của class đã nạp (từ Java 8 thay PermGen, nằm ngoài heap) | **Không giới hạn** (phình tới hết RAM máy/pod) |
| **Compressed class space** (`CompressedClassSpaceSize`) | Vùng nén con trỏ class bên trong Metaspace | 1 GB |
| **Thread stack** (`-Xss`) | Stack cho mỗi platform thread (OS cấp dần theo trang chạm tới) | ~1 MB trên Linux 64-bit |
| **Code cache** (`ReservedCodeCacheSize`) | Lưu mã máy đã biên dịch bởi JIT (tiered compilation) | ~240 MB |
| **Direct memory** (`-XX:MaxDirectMemorySize`) | Bộ nhớ ngoài heap cho `ByteBuffer.allocateDirect`, Netty, NIO, Kafka | Xấp xỉ `-Xmx` nếu không đặt rõ |

Hai điểm kỹ thuật rất hay gặp khi tinh chỉnh bộ nhớ thật:
- **Compressed OOPs — vì sao heap 34 GB lại tệ hơn 31 GB:** Khi `-Xmx` dưới khoảng 32 GB, JVM nén mỗi tham chiếu object từ 64 bit xuống **32 bit** (nhờ căn lề mỗi object ở địa chỉ chia hết cho 8 byte → $2^{32} \times 8 = 32$ GB). Vượt ngưỡng ~32 GB, JVM phải chuyển sang con trỏ 64 bit khiến mọi object phình to, dẫn đến heap 34 GB chứa được *ít* dữ liệu sống hơn heap 31 GB. Hoặc giữ dưới 32 GB, hoặc nhảy hẳn lên ≥ 48 GB.
- **Nhận biết container (`-XX:+UseContainerSupport`, bật mặc định từ JDK 10 / 8u191):** JVM đọc giới hạn RAM/CPU từ **cgroup** của Linux (hỗ trợ **cgroup v2** từ JDK 15, backport về 11.0.16 và 8u372; JDK cũ hơn trên node cgroup v2 có thể đọc nhầm RAM cả host!). Nếu không cấu hình `-Xmx` hay `MaxRAMPercentage`, heap mặc định chỉ lấy **25%** RAM container.

Sơ đồ dưới đây giải thích đúng sự cố ShopNow: tại sao tăng `-Xmx` trong pod 2 GB lại đẩy pod vào vòng lặp OOMKilled, và cách giới hạn ngoài heap biến lỗi "chết im lặng" thành `OutOfMemoryError` đọc được:

```flow
title: Pod 2 GB RAM: OOMKilled (exit 137) vs OutOfMemoryError có dấu vết
actors: Job xuất PDF, JVM Heap & Direct, Tổng RSS Pod, Linux OOM Killer
note: Cấu hình sai: -Xmx1900m, không giới hạn Direct/Metaspace trong pod 2 GiB
Job xuất PDF -> JVM Heap & Direct: nạp đơn hàng (heap 1,6 GB) + tạo Direct Buffer (450 MB)
JVM Heap & Direct -> Tổng RSS Pod: RSS = 1,6 GB + 450 MB + 250 MB (Meta/Stack/Code) = 2,3 GB
Tổng RSS Pod -> Linux OOM Killer: vượt giới hạn cgroup 2 GiB! | Heap vẫn dưới 1,9 GB nên JVM không báo lỗi.
Linux OOM Killer -x Job xuất PDF: gửi SIGKILL (OOMKilled, exit code 137) | Không có log Java, không có heap dump.
note: Cấu hình đúng: MaxRAMPercentage=70 (~1,4 GB) + MaxDirectMemorySize=128m
Job xuất PDF -> JVM Heap & Direct: cấp Direct Buffer vượt trần 128 MB
JVM Heap & Direct -x Job xuất PDF: ném OutOfMemoryError: Direct buffer memory | Lộ đúng thủ phạm, pod không bị giết mù.
```

### 2.3 Quá trình nạp class: Loading, Linking, Initialization

Khi code chạm tới một class lần đầu (ví dụ `TaxRules`), JVM đưa nó qua đúng 3 giai đoạn:

1. **Loading:** Class loader tìm file `.class`, đọc bytecode, lưu metadata vào **Metaspace** và tạo một object `java.lang.Class` đại diện trên heap.
2. **Linking:** gồm 3 bước nhỏ:
   - *Verification:* kiểm tra bytecode hợp lệ, không phá vỡ an toàn kiểu và bộ nhớ.
   - *Preparation:* cấp chỗ cho các field `static` và gán giá trị mặc định (`0`, `false`, `null`).
   - *Resolution:* đổi các tham chiếu biểu tượng (tên class/method trong constant pool) thành tham chiếu trực tiếp (thường làm lười khi dùng tới).
3. **Initialization:** chạy khối `static {}` và gán giá trị khởi tạo thật cho field `static`. Chỉ kích hoạt ở **lần sử dụng thực sự đầu tiên** (tạo instance, gọi method `static`, đọc field `static` không phải hằng số compile-time). JVM đảm bảo bước này chạy **đúng một lần và thread-safe** — đó là nền tảng của mẫu *Initialization-on-Demand Holder Singleton*.

**Bẫy kinh điển khi khối `static` ném lỗi:**
- Lần đầu tiên chạm vào class: JVM ném **`ExceptionInInitializerError`** (bọc nguyên nhân thật ở `Caused by`).
- Mọi lần chạm tiếp theo trong suốt vòng đời JVM: ném **`NoClassDefFoundError: Could not initialize class ...`**. Nếu bạn chỉ nhìn dòng lỗi mới nhất trong log, bạn sẽ đoán nhầm là thiếu file jar!

### 2.4 ClassLoader, Parent Delegation, TCCL và AppCDS

Từ Java 9 (hệ thống module JPMS), cây phân cấp class loader chuẩn gồm 4 tầng: **Bootstrap** (nạp `java.base`: `java.lang.*`, `java.util.*`) ← **Platform** (các module JDK khác như `java.sql`) ← **Application** (classpath/module path của ứng dụng) ← **Custom loader** (Spring Boot `LaunchedClassLoader`, Tomcat webapp loader, Spring DevTools, plugin).

Theo mô hình **Parent Delegation (uỷ quyền cho cha)**, khi nhận yêu cầu nạp một class, class loader luôn đẩy lên cha tìm trước; chỉ khi cha bó tay nó mới tự tìm. Nhờ đó, không thư viện nào có thể đánh tráo `java.lang.String` bằng bản giả mạo.

```flow
title: Mô hình Parent Delegation khi nạp java.lang.String vs com.shopnow.Order
actors: App ClassLoader, Platform Loader, Bootstrap Loader, Classpath / JAR
App ClassLoader -> Platform Loader: loadClass("java.lang.String") | Luôn hỏi cha trước.
Platform Loader -> Bootstrap Loader: loadClass("java.lang.String")
Bootstrap Loader --> App ClassLoader: trả về String.class của JDK | Ứng dụng không thể ghi đè class lõi.
note: Nạp class nghiệp vụ của ứng dụng
App ClassLoader -> Platform Loader: loadClass("com.shopnow.Order")
Platform Loader -> Bootstrap Loader: loadClass("com.shopnow.Order")
Bootstrap Loader --> Platform Loader: không thấy (ClassNotFound)
Platform Loader --> App ClassLoader: không thấy
App ClassLoader -> Classpath / JAR: tự đọc file Order.class và định nghĩa class
Classpath / JAR --> App ClassLoader: trả về com.shopnow.Order (thuộc App ClassLoader)
```

Ba ngoại lệ và chi tiết rất hay gặp trong dự án Spring thực tế:
- **Danh tính class = tên đầy đủ + class loader:** Nếu `DevToolsClassLoader` lần 1 nạp `Order.class` và cache vào một thư viện ở loader cha, rồi DevTools reload tạo `DevToolsClassLoader` lần 2 nạp lại `Order.class`, JVM coi đó là **hai class khác nhau** → sinh lỗi `Order cannot be cast to Order`.
- **Đảo ngược Parent Delegation & Fat JAR:** Web container như Tomcat cố tình tìm class trong chính webapp trước (trừ class JDK) để mỗi ứng dụng dùng phiên bản thư viện riêng. Còn Spring Boot fat JAR chứa jar lồng trong jar (`BOOT-INF/lib/*.jar`), nên launcher phải tạo `LaunchedClassLoader` riêng để đọc các jar lồng nhau — đó là lý do stack trace có `org.springframework.boot.loader...`.
- **Thread Context Class Loader (TCCL):** `DriverManager`, `ServiceLoader`, JNDI hay bộ parse XML/JSON được nạp bởi Bootstrap/Platform loader nên *không nhìn thấy* class driver ở Application loader. Chúng lách luật bằng cách đọc qua `Thread.currentThread().getContextClassLoader()`. Vì vậy, một thread do thư viện tự tạo mang TCCL sai có thể gây `ClassNotFoundException` *chỉ ở nhánh bất đồng bộ*.
- **Class loader leak = Metaspace leak:** Metadata của class chỉ được giải phóng khi **toàn bộ class loader** nạp nó bị GC thu hồi (tức không còn object nào của class đó và không còn tham chiếu nào tới class loader). Chỉ cần một `DriverManager` chưa gỡ đăng ký, một `ThreadLocal` sót trên thread pool chung, hay một thread nền chưa tắt sau redeploy là giữ sống cả hàng nghìn class.
- **Class Data Sharing (CDS / AppCDS / AOT Cache):** Nạp và verify hàng chục nghìn class khiến Spring Boot khởi động chậm. JDK 12+ bật sẵn CDS cho class JDK; **AppCDS** (`-XX:ArchiveClassesAtExit` từ JDK 13) lưu thêm class ứng dụng vào file `.jsa` để mmap thẳng vào RAM; từ **JDK 24 (JEP 483, Project Leyden)**, **AOT cache** lưu luôn trạng thái class đã load và link, giảm thời gian startup sâu hơn nữa.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Cấu hình bộ nhớ JVM chuẩn cho Kubernetes

Đây là bộ cấu hình nền cho pod 2 GiB của `order-service`. Hãy chú ý cách chia ngân sách RAM để chừa dư địa cho vùng ngoài heap thay vì ép `-Xmx` sát trần container:

```yaml
resources:
  requests: { memory: "2Gi", cpu: "1" }
  limits:   { memory: "2Gi", cpu: "2" }
env:
  - name: JAVA_TOOL_OPTIONS
    value: >-
      -XX:MaxRAMPercentage=70
      -XX:MaxMetaspaceSize=256m
      -XX:MaxDirectMemorySize=128m
      -XX:+HeapDumpOnOutOfMemoryError
      -XX:HeapDumpPath=/dumps
      -XX:+ExitOnOutOfMemoryError
```

Ngân sách minh hoạ cho pod 2 GiB: Heap (~1,4 GB, 70%) + Metaspace thực tế (~150 MB, trần 256 MB) + Direct Memory (trần 128 MB) + Thread Stack (~200 thread tốn thực tế ~50–150 MB vì OS chỉ cấp trang nhớ khi chạm tới) + Code Cache/GC (~120 MB) ≈ **1,85–1,95 GB**.

Lưu ý hai chi tiết hay bị bỏ sót:
- Cộng tất cả mức *trần tối đa* vẫn vượt 2 GiB, nên `MaxRAMPercentage=70` chỉ là điểm khởi đầu — service dùng Netty hoặc nhiều thread cần hạ xuống 60–65% sau khi đo thực tế.
- `HeapDumpOnOutOfMemoryError` và `ExitOnOutOfMemoryError` chỉ kích hoạt khi *chính JVM* ném OOM (như heap, metaspace), không phản ứng với một số lỗi ném từ code Java như `Direct buffer memory` hay khi bị Linux OOM Killer giết.

### 3.2 Đo bộ nhớ ngoài heap bằng NMT và truy tìm Metaspace leak

Để biết chính xác vùng nào ăn RAM gây OOMKilled (như sự cố job PDF ở ShopNow), bật **Native Memory Tracking (NMT)** khi khởi động (tốn khoảng 3–5% hiệu năng) rồi kiểm tra lúc đang chạy:

```bash
# 1. Bật NMT lúc khởi động (chỉ bật khi cần điều tra hoặc canary)
java -XX:NativeMemoryTracking=summary -jar order-service.jar

# 2. Chụp báo cáo bộ nhớ theo vùng (nhìn cột 'committed', không chỉ 'reserved')
jcmd <pid> VM.native_memory summary

# 3. Kiểm tra Metaspace và số class theo từng ClassLoader
jcmd <pid> VM.metaspace
jcmd <pid> VM.classloader_stats
```

Trong kết quả `VM.native_memory summary` của ShopNow, mục `Other` (nơi hạch toán direct buffer) phình vọt mỗi lần job PDF chạy. NMT giúp thấy ngay thủ phạm nằm ngoài heap (lưu ý NMT không đo được bộ nhớ cấp trực tiếp qua `malloc` của thư viện C/JNI bên ngoài JVM).

Khi điều tra **rò rỉ Metaspace**, xem `VM.classloader_stats`:

```text
ClassLoader      Classes  BlockSz  Type
0x0000000801b2c   38412   209.8MB  groovy.lang.GroovyClassLoader$InnerLoader
0x00000008000c3   14230    88.1MB  ...boot.loader.launch.LaunchedClassLoader
```

Nhìn vào số class là rõ: `GroovyClassLoader` đang giữ tới **38.412 class** (gần gấp ba cả ứng dụng Spring Boot) do code biên dịch lại script khuyến mãi ở mỗi request và nhét vào cache không xóa. Cách sửa là chỉ biên dịch mỗi script một lần theo hash nội dung và đặt trần cache. Các lệnh phụ trợ để soi xung đột/nạp class: `-Xlog:class+load:file=/logs/classload.log` (hoặc `-verbose:class`) và `mvn dependency:tree`.

### 3.3 Rút ngắn thời gian khởi động với Spring Boot 3.3+ AppCDS

Order service mất 14 giây để sẵn sàng trên K8s. Từ Spring Boot 3.3, bạn có thể tạo AppCDS archive ngay trong stage build Docker để cắt vài chục phần trăm thời gian khởi động:

```bash
# Bước 1: Giải nén fat jar để classpath ổn định, thân thiện với CDS
java -Djarmode=tools -jar order-service.jar extract --destination app

# Bước 2 (lúc build image): Chạy training, tự thoát sau khi refresh context và ghi archive
java -XX:ArchiveClassesAtExit=app/app.jsa \
     -Dspring.context.exit=onRefresh -jar app/order-service.jar

# Bước 3 (runtime): Nạp archive; test bằng -Xlog:cds hoặc -Xshare:on để chắc không bị bỏ qua
java -XX:SharedArchiveFile=app/app.jsa -jar app/order-service.jar
```

Archive `.jsa` yêu cầu khớp **tuyệt đối** phiên bản JDK và thứ tự classpath lúc build và lúc chạy; lệch một file jar là JVM âm thầm bỏ qua archive. Khi test trên CI, chạy thử với `-Xshare:on` để JVM báo lỗi ngay nếu archive không dùng được.

### 3.4 Kiểm chứng bằng JUnit: `ExceptionInInitializerError` → `NoClassDefFoundError`

Đoạn unit test ngắn dưới đây tái hiện chính xác bẫy khối `static` lỗi sinh ra hai loại lỗi khác nhau ở hai lần gọi liên tiếp, đồng thời phân biệt với `ClassNotFoundException`:

```java
class ClassLoadingPitfallTest {
    static class BrokenTaxRules {
        static final int RATE = Integer.parseInt("invalid-csv"); // nổ khi init lần đầu
    }

    @Test
    void distinguishesClassNotFoundFromNoClassDefFound() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.shopnow.MissingDriver"));

        // Lần đầu chạm BrokenTaxRules: ném ExceptionInInitializerError (có cause thật)
        assertThrows(ExceptionInInitializerError.class, () -> {
            int r = BrokenTaxRules.RATE;
        });

        // Mọi lần sau trong JVM: chỉ còn NoClassDefFoundError: Could not initialize class
        assertThrows(NoClassDefFoundError.class, () -> {
            int r = BrokenTaxRules.RATE;
        });
    }
}
```

Gặp `NoClassDefFoundError` trên production, bước đầu tiên luôn là cuộn ngược log về **lỗi đầu tiên sau lúc pod khởi động** để tìm `ExceptionInInitializerError` gốc.

## 4. Bẫy thường gặp và sự cố

Mỗi dòng thông báo đi kèm `OutOfMemoryError` chỉ đích danh một vùng nhớ khác nhau; đọc kỹ dòng đó giúp bạn tránh sửa sai hướng.

### 4.1 `OutOfMemoryError: Java heap space` (và `GC overhead limit exceeded`)

- **Triệu chứng:** GC chạy liên tục, CPU tăng vọt, latency kéo dài rồi ứng dụng văng `Java heap space` (hoặc `GC overhead limit exceeded` trên Parallel GC khi tốn > 98% thời gian cho GC mà thu hồi < 2% heap).
- **Nguyên nhân:** Heap quá nhỏ so với tập dữ liệu sống, memory leak (cache `static` không giới hạn, `ThreadLocal` quên xóa), hoặc một request load cả triệu dòng DB vào `List`.
- **Cách phát hiện:** Dùng heap dump tự động từ `-XX:+HeapDumpOnOutOfMemoryError`, mở bằng Eclipse MAT và xem **Dominator Tree** theo retained size.
- **Cách sửa:** Vá chỗ rò rỉ hoặc chuyển sang phân trang/streaming; chỉ tăng `-Xmx` khi chứng minh được live set thật sự cần nhiều RAM hơn.

### 4.2 `OutOfMemoryError: Metaspace` (và `Compressed class space`)

- **Triệu chứng:** Metaspace tăng dần qua thời gian (hoặc sau mỗi lần hot-redeploy trên Tomcat) cho tới khi chạm trần và văng lỗi; hoặc văng `Compressed class space` dù tổng Metaspace vẫn còn chỗ.
- **Nguyên nhân:** Class loader leak giữ lại toàn bộ class cũ sau redeploy, hoặc ứng dụng sinh class động liên tục (Groovy, CGLIB/proxy tạo mới mỗi request, SpEL/template biên dịch lại).
- **Cách phát hiện:** Metric `jvm.classes.loaded` tăng tuyến tính không ngừng; chạy `jcmd <pid> VM.classloader_stats` và `GC.class_histogram | grep -i 'proxy\|lambda\|\$\$'`.
- **Cách sửa:** Cache và tái sử dụng class/proxy sinh động; dừng thread nền và gỡ đăng ký JDBC driver khi undeploy; luôn đặt `-XX:MaxMetaspaceSize` để lỗi lộ rõ; trên K8s luôn thay pod mới thay vì redeploy nóng trong cùng JVM.

### 4.3 `OutOfMemoryError: Direct buffer memory`

- **Triệu chứng:** Netty, gRPC, Kafka client hoặc thư viện NIO/PDF văng lỗi trong khi biểu đồ heap vẫn còn trống nhiều.
- **Nguyên nhân:** `ByteBuffer.allocateDirect` cấp bộ nhớ nhanh hơn tốc độ GC dọn object `ByteBuffer` trên heap (vì vùng ngoài heap chỉ được trả khi wrapper trên heap bị thu hồi), hoặc thư viện giữ buffer quên giải phóng.
- **Cách phát hiện:** Theo dõi metric `jvm.buffer.memory.used` và chạy `jcmd <pid> VM.native_memory summary` (nhóm `Other` / `Internal`).
- **Cách sửa:** Tái sử dụng buffer qua pool (Netty `PooledByteBufAllocator`), đóng/trả buffer đúng chuẩn, nâng thư viện vá leak, và đặt `-XX:MaxDirectMemorySize` phù hợp.

### 4.4 `OutOfMemoryError: unable to create native thread`

- **Triệu chứng:** Khi tải tăng, ứng dụng đột ngột báo không tạo được thread mới dù heap còn dư nhiều.
- **Nguyên nhân:** Hệ điều hành từ chối tạo OS thread do chạm trần `ulimit -u` / `pids.max` của container, hoặc không còn RAM native cấp stack. Thường do code tạo `new Thread()` mỗi request hoặc dùng `Executors.newCachedThreadPool()`.
- **Cách phát hiện:** Theo dõi `jvm.threads.live` và lấy thread dump `jcmd <pid> Thread.print` để xem loại thread nào đang nhân bản.
- **Cách sửa:** Thay bằng thread pool có giới hạn rõ ràng hoặc chuyển sang virtual thread trên Java 21+; kiểm tra lại `pids.max` trên Kubernetes.

### 4.5 Pod bị `OOMKilled` (exit code 137) không có `OutOfMemoryError`

- **Triệu chứng:** Pod restart đột ngột, `kubectl describe pod` hiện `Reason: OOMKilled`, `Exit Code: 137`, log ứng dụng cắt ngang không có ngoại lệ Java nào.
- **Nguyên nhân:** Tổng RSS (heap + metaspace + stack + code cache + direct memory + native) vượt `limits.memory` của container trong khi heap chưa chạm `-Xmx`.
- **Cách phát hiện:** Đối chiếu `container_memory_working_set_bytes` với `jvm.memory.used{area=heap}` để đo phần chênh ngoài heap, rồi bật NMT để mổ xẻ chi tiết.
- **Cách sửa:** Giảm `MaxRAMPercentage` xuống 60–75%, đặt trần `MaxMetaspaceSize` và `MaxDirectMemorySize`, cắt bớt số platform thread, hoặc nâng `limits.memory` của pod.

:::pitfall Đặt `-Xmx` bằng đúng `limits.memory` của container
Đặt `-Xmx2g` trong pod có `limits.memory: 2Gi` gần như chắc chắn dẫn tới OOMKilled lúc cao tải vì JVM luôn cần thêm vài trăm MB cho Metaspace, Code Cache, Thread Stack và Direct Memory. Hãy chừa tối thiểu 25–30% cho vùng ngoài heap (và nhiều hơn nữa nếu chạy Netty/WebFlux hay mở nhiều thread).
:::

## 5. Trade-off, so sánh và khi nào không dùng

| Lựa chọn cấu hình | Lợi ích | Đánh đổi / Rủi ro |
|---|---|---|
| **`-Xmx` cố định** (ví dụ `-Xmx1400m`) | Dễ đoán tuyệt đối, đồng nhất mọi môi trường | Quên cập nhật khi đổi `limits.memory` của pod |
| **`-XX:MaxRAMPercentage=70`** | Tự co giãn khi tăng/giảm RAM pod | Với container quá nhỏ (512 MB), 30% còn lại (~150 MB) vẫn không đủ cho non-heap |
| **Đặt trần `MaxMetaspaceSize` & `MaxDirectMemorySize`** | Ép lỗi lộ sớm kèm thông báo rõ vùng nhớ | Đặt quá sát gây `OutOfMemoryError` giả khi ứng dụng nạp thêm class lúc cao điểm |
| **Bật `AppCDS` (Spring Boot 3.3+)** | Cắt thời gian startup, giảm RSS khi nhiều instance chung host | Thêm bước training trong Dockerfile; nhạy cảm với mọi thay đổi classpath/JDK |
| **Bật NMT (`summary`) thường trực** | Luôn có số liệu non-heap khi cần | Tốn thêm ~3–5% hiệu năng và một ít bộ nhớ theo dõi |

**Hai điểm không cần làm quá sớm (và bẫy container nhỏ):**
- Service nhỏ chạy trên VM dư RAM và không có sự cố bộ nhớ: đừng mất thời gian bật AppCDS hay chỉnh hàng tá cờ Metaspace/CodeCache, giữ mặc định của JVM là đủ.
- **Bẫy container nhỏ (< 2 CPU hoặc < ~1,8 GB RAM):** JVM không coi container đó là máy "server" nên tự chọn **Serial GC** thay vì G1, gây pause dài bất ngờ. Nếu service cần latency ổn định, hãy chỉ định rõ `-XX:+UseG1GC` hoặc tăng tài nguyên pod. Đồng thời nhớ `limits.cpu` cũng quyết định `availableProcessors()` (số thread GC, `commonPool`, carrier của virtual thread) và có thể gây **CPU throttling** (CFS quota) dù JVM không báo lỗi gì.

```text
Pod Java chết hết bộ nhớ?
├─ Không có log OOM, exit code 137 (OOMKilled)
│  └─ So container working_set vs heap -> bật NMT -> hạ MaxRAMPercentage
└─ Có OutOfMemoryError trong log
   ├─ Java heap space / GC overhead -> heap dump (MAT) tìm leak trước khi tăng Xmx
   ├─ Metaspace / Compressed class  -> VM.classloader_stats tìm loader/dynamic class
   ├─ Direct buffer memory          -> jvm.buffer.memory.used + NMT + kiểm tra Netty/NIO
   └─ unable to create native thread-> đếm thread (Thread.print) + kiểm tra pids.max
```

## 6. Vận hành production

Mục tiêu vận hành là phát hiện vùng nhớ phình bất thường **trước khi** kernel giết pod:

| Metric (Micrometer / Container) | Ý nghĩa | Ngưỡng cảnh báo gợi ý |
|---|---|---|
| `container_memory_working_set_bytes / limit` | Tổng RSS thật so với trần container | > 85–90% kéo dài |
| `jvm.memory.used{area=heap}` (sau GC Old) | Xu hướng dữ liệu sống trên heap | Tăng liên tục nhiều ngày → leak |
| `jvm.memory.used{area=nonheap,id=Metaspace}` | Mức dùng Metaspace | Tiến gần `MaxMetaspaceSize` |
| `jvm.classes.loaded` | Tổng số class đang nạp | Tăng đều ngoài lúc khởi động |
| `jvm.buffer.memory.used` | Lượng Direct Memory đang chiếm | Tăng không giảm theo tải |
| `jvm.threads.live` | Tổng số thread sống | Tăng vọt bất thường |
| `container_cpu_cfs_throttled_periods_total` | Tỷ lệ bị bóp CPU trong container | > 5–10% khi p99 tăng |

Luôn trỏ `-XX:HeapDumpPath` tới một **persistent volume** (vẫn tồn tại sau khi pod restart) và khóa quyền truy cập chặt vì heap dump chứa token, mật khẩu và dữ liệu người dùng thật. Xem chi tiết quy trình mổ xẻ dump tại [Chẩn đoán JVM production](jvm-production-diagnostics).

## 7. Checklist khi Review PR và Cấu hình Container

- **Tỷ lệ heap trên K8s có an toàn không?** Kiểm tra `MaxRAMPercentage` ở mức 60–75% (hoặc `-Xmx` chừa đủ ≥ 25–30% RAM pod cho non-heap), không đặt `-Xmx` sát `limits.memory`, và đảm bảo JDK hỗ trợ cgroup v2.
- **Đã đặt trần `MaxMetaspaceSize`, `MaxDirectMemorySize` và bật `HeapDumpOnOutOfMemoryError` + `ExitOnOutOfMemoryError` chưa?** Kiểm tra volume chứa dump có sống sót sau restart không.
- **Container < 2 CPU hoặc < 2 GiB đã chỉ định rõ `-XX:+UseG1GC` chưa?** Tránh để JVM tự rơi về Serial GC.
- **Có chỗ nào sinh class/proxy/script động theo từng request không?** Kiểm tra Groovy, SpEL, CGLIB, ByteBuddy phải cache theo cấu hình/hash.
- **Có bắt `OutOfMemoryError` trong code ứng dụng không?** Cấm nuốt `Error` — JVM ở trạng thái cạn bộ nhớ không thể đảm bảo tính nhất quán dữ liệu; để `ExitOnOutOfMemoryError` cho K8s thay pod mới sạch sẽ.

## 8. Góc phỏng vấn

:::interview "Pod Java bị OOMKilled (exit code 137) dù heap chưa đầy. Nguyên nhân và cách xử lý?"
Cần phân biệt **hai giới hạn độc lập**: `-Xmx` chỉ giới hạn riêng vùng **Java heap** (vượt ngưỡng thì JVM ném `OutOfMemoryError`), còn `limits.memory` của container giới hạn **tổng RSS** của tiến trình (vượt ngưỡng thì Linux OOM Killer gửi `SIGKILL`, exit code 137, không có log Java).

Ngoài heap, tiến trình JVM còn chiếm RAM ở: **Metaspace**, **Thread stack** (~1 MB/platform thread), **Code cache** (~240 MB), **Direct memory** (Netty/NIO/PDF buffer) và cấu trúc nội bộ của GC/native.

**Cách điều tra & xử lý:**
1. Đối chiếu `container_memory_working_set_bytes` với `jvm.memory.used{area=heap}` để xác nhận phần non-heap phình to.
2. Bật **Native Memory Tracking** (`-XX:NativeMemoryTracking=summary`) và chạy `jcmd <pid> VM.native_memory summary` (đọc cột `committed`) để tìm đúng vùng chiếm RAM.
3. Chỉnh `MaxRAMPercentage` về 60–75%, đặt trần `-XX:MaxMetaspaceSize` và `-XX:MaxDirectMemorySize` để lỗi lộ rõ qua `OutOfMemoryError`, cắt bớt số platform thread hoặc tăng `limits.memory`.

**Follow-up hay gặp:**
- *"Nếu không đặt `-Xmx` hay `MaxRAMPercentage` trong container thì JVM lấy bao nhiêu heap?"* → Từ JDK 10+ (với `-XX:+UseContainerSupport` mặc định), JVM chỉ lấy **25%** giới hạn RAM container. Ngoài ra cần chắc JDK hỗ trợ cgroup v2 (JDK 15+, backport 11.0.16/8u372) để không đọc nhầm RAM cả host node.
- *"Giới hạn CPU của container (`limits.cpu`) ảnh hưởng gì tới JVM?"* → Quyết định `availableProcessors()` (số thread GC, `ForkJoinPool.commonPool()`, số carrier virtual thread), có thể khiến JVM chọn Serial GC nếu < 2 CPU, và gây **CPU throttling** (CFS quota 100 ms) làm tăng p99 mà log JVM không ghi nhận.

**Bị trừ điểm:** chỉ trả lời "tăng `-Xmx`" (làm OOMKilled nặng hơn), hoặc không biết cách dùng NMT để đo non-heap.
:::

:::interview "Class loading và parent delegation hoạt động thế nào? Phân biệt `ClassNotFoundException` và `NoClassDefFoundError`?"
Một class đi qua 3 bước: **Loading** (đọc bytecode, tạo metadata ở Metaspace và `Class` trên heap) → **Linking** (Verification, Preparation cấp giá trị mặc định cho field `static`, Resolution) → **Initialization** (chạy khối `static {}` đúng 1 lần, thread-safe ở lần dùng đầu tiên).

**Parent delegation** (Java 9+: Bootstrap ← Platform ← Application ← Custom): khi nạp class, loader luôn hỏi cha trước rồi mới tự nạp. Cơ chế này bảo vệ class lõi như `java.lang.String` không bị thay giả. Tuy nhiên một số container đảo thứ tự (Tomcat tìm trong webapp trước để cô lập thư viện), và các API như `DriverManager`/`ServiceLoader` dùng **TCCL** để loader cha nạp được driver ở loader con.

**Phân biệt hai lỗi:**
- **`ClassNotFoundException`** (*checked exception*): code chủ động nạp class theo tên lúc chạy (`Class.forName`, `loadClass`) nhưng không tìm thấy (ví dụ thiếu jar driver JDBC).
- **`NoClassDefFoundError`** (*Error*): lúc biên dịch có class đó, nhưng lúc chạy JVM không nạp hoặc không khởi tạo được — do thiếu jar/xung đột phiên bản runtime, hoặc khối `static {}` đã từng ném `ExceptionInInitializerError` ở lần đầu nên mọi lần sau chỉ báo `NoClassDefFoundError: Could not initialize class ...`.

**Follow-up hay gặp:**
- *"Vì sao xuất hiện lỗi `Order cannot be cast to Order`?"* → Danh tính class trong JVM là **tên đầy đủ + class loader**. Hai loader khác nhau (ví dụ hai vòng reload của Spring DevTools hoặc plugin) nạp cùng một file `Order.class` tạo ra hai kiểu khác nhau hoàn toàn.
- *"Làm sao biết một class đang được nạp từ jar nào và debug Metaspace leak?"* → Dùng `-verbose:class` / `-Xlog:class+load` và `mvn dependency:tree` để tìm jar xung đột; dùng `jcmd <pid> VM.classloader_stats` để soi class loader giữ hàng chục nghìn class không được GC thu hồi.

**Bị trừ điểm:** gộp hai lỗi làm một, nói `NoClassDefFoundError` chỉ do thiếu jar mà quên trường hợp khối `static` lỗi trước đó (`ExceptionInInitializerError`).
:::

:::interview "Các loại `OutOfMemoryError` khác nhau thế nào? Có nên `catch (OutOfMemoryError)` không?"
Phần thông điệp sau `OutOfMemoryError` chỉ rõ vùng nhớ nào cạn, và **mỗi loại có cách sửa khác nhau**:
- `Java heap space` (và `GC overhead limit exceeded` trên Parallel GC): dữ liệu sống lớn hoặc leak → chụp heap dump đọc Dominator Tree trong Eclipse MAT, sửa leak/phân trang trước khi tăng `-Xmx`.
- `Metaspace` / `Compressed class space`: class loader leak hoặc sinh class động liên tục → soi `VM.classloader_stats`, tái sử dụng class/proxy, đặt `MaxMetaspaceSize`.
- `Direct buffer memory`: cạn bộ nhớ ngoài heap của NIO/Netty → kiểm tra `jvm.buffer.memory.used`, NMT, tái sử dụng pool buffer và đặt `MaxDirectMemorySize`.
- `unable to create native thread`: OS từ chối tạo thread do chạm `ulimit -u`/`pids.max` hoặc thiếu RAM stack → tìm pool không giới hạn trong thread dump, dùng bounded pool hoặc virtual thread.

**Follow-up hay gặp:**
- *"Có nên `catch (OutOfMemoryError)` để tự dọn rồi chạy tiếp không?"* → **Không nên** trong ứng dụng backend thông thường. Khi heap/metaspace đã cạn, ngay cả thao tác ghi log hay rollback transaction cũng có thể thất bại, để lại trạng thái dữ liệu hỏng. Hãy cấu hình `-XX:+HeapDumpOnOutOfMemoryError` và `-XX:+ExitOnOutOfMemoryError` để pod thoát sạch và Kubernetes tạo pod mới.

**Bị trừ điểm:** đề xuất tăng `-Xmx` cho mọi loại `OutOfMemoryError`, hoặc khuyên bắt `OutOfMemoryError` và gọi `System.gc()`.
:::

## Key takeaways

- Heap chứa object; mỗi thread có stack riêng chứa frame và biến cục bộ; Java luôn pass-by-value (với object là bản sao tham chiếu).
- Tổng RSS của JVM = heap + metaspace + thread stack + code cache + direct memory + native; container giới hạn tổng RSS (vượt thì OOMKilled mã 137).
- Trong container, đặt `MaxRAMPercentage` 60–75%, giới hạn `MaxMetaspaceSize` và `MaxDirectMemorySize`, và dùng NMT để đo chính xác vùng ngoài heap.
- Luôn đọc phần thông điệp của `OutOfMemoryError` để biết vùng nào cạn trước khi sửa; đừng tăng `-Xmx` một cách mù quáng.
- Danh tính class = tên đầy đủ + class loader; parent delegation hỏi cha trước để bảo vệ class lõi JDK.
- Khi thấy `NoClassDefFoundError: Could not initialize class`, hãy tìm ngược log về `ExceptionInInitializerError` đầu tiên.
