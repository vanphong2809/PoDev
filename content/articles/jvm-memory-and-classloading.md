---
id: art-jvm-memory-and-classloading
slug: jvm-memory-and-classloading
title: "Bộ nhớ JVM: heap, stack, metaspace, class loading và OutOfMemoryError"
summary: "JVM chia bộ nhớ thành những vùng nào, class được nạp ra sao, vì sao có nhiều loại OutOfMemoryError và vì sao pod Java bị OOMKilled dù heap chưa đầy."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 27
tags: [jvm, heap, stack, metaspace, classloader, oom, container]
updatedAt: 2026-11-12
relatedQuestions: [q-java-17, q-java-19, q-java-22]
relatedArticles: [jvm-gc-g1-vs-zgc, jvm-production-diagnostics, java-platform-basics, jvm-gc-fundamentals]
---

Khi một service Java chết vì hết bộ nhớ, câu đầu tiên người ta hỏi là "tăng `-Xmx` lên bao nhiêu". Câu trả lời đúng thường là "chưa chắc là heap": JVM có nhiều vùng nhớ khác nhau, mỗi vùng hết theo một cách, và trong container còn có một "kẻ giết" nằm ngoài JVM. Hiểu bản đồ bộ nhớ và cách class được nạp giúp bạn đọc đúng thông báo lỗi và sửa đúng chỗ.

## 1. Tổng quan: bộ nhớ JVM là gì và tại sao cần hiểu

Mục này trả lời: JVM dùng bộ nhớ cho những việc gì, và vì sao hiểu sai dẫn tới sửa sai.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy trên Kubernetes với giới hạn 2 GB RAM mỗi pod, `-Xmx` đặt 1,8 GB. Mỗi tối, khi job xuất hoá đơn PDF chạy, một vài pod bị khởi động lại với trạng thái **OOMKilled**. Đội tăng `-Xmx` lên 1,9 GB: pod chết **nhiều hơn**. Log ứng dụng không có `OutOfMemoryError` nào.

Cùng tháng đó, môi trường staging bật Spring DevTools và gặp lỗi lạ: `ClassCastException: Order cannot be cast to Order`. Và sau mỗi lần redeploy nóng trên Tomcat cũ, service báo `OutOfMemoryError: Metaspace`.

Ba triệu chứng, một nguyên nhân chung: đội chỉ nghĩ tới heap, trong khi JVM còn dùng bộ nhớ cho class, thread, buffer, và mỗi class được định danh bằng cả tên lẫn class loader đã nạp nó.

### 1.2 Bộ nhớ JVM là gì

**JVM** (Java Virtual Machine) là chương trình chạy bytecode Java. Khi chạy, nó xin bộ nhớ từ hệ điều hành và chia thành nhiều **vùng nhớ** (runtime data area), mỗi vùng chứa một loại dữ liệu và có giới hạn riêng. **Class loading** là quá trình JVM tìm file `.class`, đọc vào bộ nhớ và chuẩn bị để chạy.

Hình dung một nhà kho: khu chứa hàng lớn dùng chung (heap), mỗi nhân viên có một bàn làm việc riêng (stack của thread), một phòng hồ sơ lưu bản thiết kế của từng loại hàng (metaspace), và một khu để hàng ngoài kho mà quản lý kho không đếm (direct memory). Toà nhà có giới hạn diện tích (container limit). Kho đầy hay toà nhà đầy là hai chuyện khác nhau. Phép so sánh dừng ở chỗ: khu chứa hàng trong JVM được dọn tự động bởi GC.

```text
 Bộ nhớ của tiến trình Java (RSS) <= giới hạn container
 +------------------------------------------------------+
 | Heap (-Xmx): object, mảng, String pool               |
 +------------------------------------------------------+
 | Metaspace: thông tin class, method                   |
 | Code cache: mã máy do JIT sinh ra                    |
 | Thread stack: mỗi thread ~1 MB (-Xss)                |
 | Direct memory: ByteBuffer.allocateDirect, Netty      |
 | GC, JIT, thư viện native, malloc của hệ điều hành    |
 +------------------------------------------------------+
```

### 1.3 Dùng để làm gì

- **Chọn đúng `-Xmx` và giới hạn container** để pod không bị OOMKilled.
- **Đọc thông báo `OutOfMemoryError`** và biết vùng nào hết.
- **Giải thích hành vi tham số** (pass-by-value) và vì sao biến cục bộ an toàn đa luồng.
- **Chẩn đoán lỗi class loading** (`ClassNotFoundException`, `NoClassDefFoundError`, xung đột phiên bản thư viện).

### 1.4 Vì sao cần (và các cách tiếp cận)

| Cách xử lý khi hết bộ nhớ | Ưu điểm | Nhược điểm |
|---|---|---|
| Tăng `-Xmx` | Nhanh | Sai nếu vùng hết không phải heap; dễ làm OOMKilled nặng hơn |
| Tăng RAM container | Đơn giản | Tốn tiền, che giấu leak |
| Đo từng vùng (NMT, heap dump) rồi sửa đúng chỗ | Giải quyết tận gốc | Cần hiểu bản đồ bộ nhớ |

**Khi nào không cần đào sâu:** service nhỏ chạy trên máy ảo dư RAM, không có sự cố bộ nhớ; để mặc định của JVM là đủ. Ứng dụng không tự viết class loader hay plugin thì phần class loading chỉ cần ở mức nhận diện lỗi.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [JDK, JRE và JVM](java-platform-basics) và [Kiểu dữ liệu trong Java](java-types-and-values).

- **Mục 2**: thuật ngữ (heap, stack frame, metaspace, RSS...).
- **Mục 3**: các vùng nhớ, quá trình nạp class, mô hình uỷ quyền class loader.
- **Mục 4**: cấu hình JVM trong container và xử lý các tình huống của ShopNow.
- **Mục 5**: từng loại `OutOfMemoryError` và OOMKilled.
- **Mục 6–8**: lựa chọn cấu hình, vận hành và phỏng vấn.

Đọc xong, bạn đặt được `-Xmx` hợp lý cho container, đọc được thông báo OOM để biết vùng nào hết, và phân biệt hai lỗi class loading hay bị nhầm.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng xuyên suốt bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Heap** | Vùng chung chứa mọi object, do GC quản lý | `new Order()` |
| **Stack (thread stack)** | Vùng riêng của mỗi thread, chứa các stack frame | Thread Tomcat `http-nio-8080-exec-1` |
| **Stack frame** | Khối nhớ cho một lần gọi hàm: biến cục bộ, tham số, kết quả trung gian | Frame của `placeOrder()` |
| **Reference** | Biến trỏ tới object trên heap; bản thân biến nằm trên stack hoặc trong object khác | `Order order` |
| **Metaspace** | Vùng nhớ native (ngoài heap) chứa thông tin class, từ Java 8 thay PermGen | Metadata của class `Order` |
| **Direct memory** | Bộ nhớ ngoài heap cấp qua `ByteBuffer.allocateDirect` | Buffer của Netty, NIO |
| **RSS** | Resident Set Size: bộ nhớ thật tiến trình đang chiếm | Con số Kubernetes so với limit |
| **Class loader** | Object chịu trách nhiệm tìm và nạp class | Application class loader |
| **Parent delegation** | Class loader hỏi cha trước rồi mới tự nạp | Nạp `java.lang.String` luôn từ bootstrap |
| **OOMKilled** | Kernel Linux giết tiến trình vì vượt giới hạn bộ nhớ của container | Pod restart với exit code 137 |

**Mô hình tư duy:** có **hai giới hạn** độc lập. JVM ném `OutOfMemoryError` khi **một vùng bên trong** chạm giới hạn của vùng đó (ví dụ heap chạm `-Xmx`). Kernel giết tiến trình khi **tổng tất cả các vùng** (RSS) chạm giới hạn container. Mọi sự cố bộ nhớ đều thuộc một trong hai loại này.

## 3. Cơ chế hoạt động

Mục này mô tả dữ liệu nằm ở đâu khi code chạy, và class đi từ file `.class` vào bộ nhớ như thế nào.

### 3.1 Stack và heap khi gọi một hàm

Xét đoạn xử lý đơn hàng: `placeOrder(cart)` tạo một `Order` rồi gọi `applyDiscount(order, 10)`.

1. Thread gọi `placeOrder`: JVM đẩy một **frame** mới lên stack của thread. Frame chứa tham chiếu `cart` (giá trị là địa chỉ của object `Cart` trên heap).
2. `new Order(...)`: object `Order` được cấp trên **heap**. Biến cục bộ `order` trong frame chỉ chứa **tham chiếu** tới nó.
3. Gọi `applyDiscount(order, 10)`: frame mới được đẩy lên. Tham số nhận **bản sao** của tham chiếu `order` và bản sao của số `10`.
4. Trong `applyDiscount`, `o.setDiscount(10)` sửa **object** trên heap qua bản sao tham chiếu: thay đổi thấy được ở `placeOrder`. Nhưng `o = new Order()` chỉ đổi bản sao: `order` ở `placeOrder` không đổi.
5. Hàm trả về: frame bị bỏ đi, biến cục bộ biến mất. Object `Order` vẫn ở heap cho tới khi không còn ai tham chiếu và GC thu hồi.

```text
 Stack của thread                      Heap
 +------------------------+
 | applyDiscount          |
 |   o        = ref #1  --+-----+
 |   percent  = 10        |     |
 +------------------------+     v
 | placeOrder             |   +----------------+
 |   order    = ref #1  --+-->| Order #1       |
 |   cart     = ref #7  --+-+ |  discount = 10 |
 +------------------------+ | +----------------+
                            +>| Cart #7        |
                              +----------------+
```

Đây là ý nghĩa của câu **"Java luôn pass-by-value"**: thứ được truyền luôn là một bản sao, chỉ là với object thì bản sao đó là tham chiếu. Vì mỗi thread có stack riêng, biến cục bộ không bao giờ bị thread khác nhìn thấy; chỉ object trên heap mới có thể bị chia sẻ.

JIT còn có tối ưu **escape analysis**: nếu object không thoát ra khỏi hàm, JVM có thể không cấp nó trên heap mà tách các field ra biến cục bộ. Đây là tối ưu ngầm, code không cần làm gì.

**Một frame chứa gì.** Mỗi frame có ba phần: **mảng biến cục bộ** (tham số và biến cục bộ, đánh số từ 0; method instance dùng ô 0 cho `this`, `long`/`double` chiếm hai ô), **ngăn xếp toán hạng** cho các lệnh bytecode tính toán, và thông tin để quay về nơi gọi. Kích thước mỗi frame được biết từ lúc biên dịch. Đệ quy quá sâu làm stack hết chỗ và ném `StackOverflowError`; với stack 1 MB, giới hạn thường là vài nghìn tới vài chục nghìn tầng gọi tuỳ kích thước frame. Mã máy của JIT dùng frame riêng, thường gọn hơn frame của interpreter, nên cùng một hàm đệ quy có thể tràn stack khi chạy lạnh và chạy được khi đã nóng.

Escape analysis cụ thể làm gì (chỉ áp dụng cho code đã được C2 biên dịch, tức code đã nóng):

- **Scalar replacement:** object không thoát khỏi method (không gán vào field, không trả về, không truyền cho method chưa được inline) được thay bằng các biến cục bộ cho từng field; không có cấp phát nào trên heap.
- **Lock elision:** khối `synchronized` trên object không thoát khỏi thread bị bỏ, vì không thread nào khác có thể tranh khoá đó.

Hệ quả: các object "vứt đi" nhỏ trong code nóng (ví dụ `Money` trung gian trong phép cộng) thường không tốn gì cho GC. Nhưng không nên dựa vào tối ưu này để biện minh cho code: chỉ cần method được gọi bên trong không được inline (quá lớn), object đã "thoát" và lại được cấp trên heap.

### 3.2 Các vùng ngoài heap

- **Metaspace**: mỗi class được nạp có metadata (tên, field, method, bytecode) trong metaspace. Mặc định **không giới hạn** (`-XX:MaxMetaspaceSize` không đặt), chỉ bị chặn bởi bộ nhớ máy. Metadata được giải phóng khi **class loader** nạp class đó bị GC thu hồi.
- **Thread stack**: mỗi platform thread có stack riêng, mặc định 1 MB trên Linux 64-bit (`-Xss`). Bộ nhớ thực dùng thường ít hơn vì hệ điều hành chỉ cấp trang khi chạm tới. 500 thread vẫn có thể chiếm vài trăm MB.
- **Code cache**: mã máy do JIT biên dịch. Vùng dự trữ mặc định khoảng 240 MB khi bật tiered compilation.
- **Direct memory**: `ByteBuffer.allocateDirect` cấp ngoài heap để I/O không phải chép qua lại. Giới hạn bởi `-XX:MaxDirectMemorySize`, mặc định xấp xỉ bằng `-Xmx`. Netty, client HTTP, driver Kafka dùng nhiều.

Hai chi tiết về cách heap và metaspace dùng địa chỉ:

1. **Compressed oops.** Với heap dưới khoảng 32 GB, JVM lưu tham chiếu bằng 32 bit (dịch 3 bit khi dùng vì object căn lề 8 byte, nên 2³² × 8 byte = 32 GB địa chỉ được). Vượt ngưỡng này, mọi tham chiếu thành 64 bit: mỗi object chứa tham chiếu to ra, và heap 34 GB có thể chứa **ít** dữ liệu hơn heap 31 GB. Khi cần heap lớn, hoặc ở dưới 32 GB, hoặc vượt hẳn (48 GB trở lên).
2. **Compressed class space.** Con trỏ từ object tới class của nó cũng được nén, và metadata cần cho việc đó nằm trong một vùng riêng của metaspace (`CompressedClassSpaceSize`, mặc định 1 GB). Ứng dụng nạp cực nhiều class có thể gặp `OutOfMemoryError: Compressed class space` dù metaspace tổng còn chỗ.

**Rò rỉ metaspace đi từ rò rỉ class loader.** Metadata của class chỉ được giải phóng khi **cả class loader** đã nạp nó bị GC thu hồi, và class loader chỉ bị thu hồi khi **không còn object nào** của bất kỳ class nào nó nạp, không còn tham chiếu nào tới chính nó. Một tham chiếu duy nhất từ nơi sống lâu đủ giữ lại hàng nghìn class: driver JDBC đăng ký vào `DriverManager` (nạp bởi class loader hệ thống), giá trị `ThreadLocal` còn nằm trên thread của pool dùng chung, một thread nền do thư viện tạo và không bao giờ dừng. Kịch bản điển hình: mỗi lần redeploy webapp trong Tomcat hoặc mỗi lần DevTools khởi động lại, metaspace tăng thêm một lượng cố định và không bao giờ giảm.

### 3.3 Quá trình nạp một class

Khi code lần đầu dùng class `InvoicePdfRenderer`:

1. **Loading**: class loader tìm `InvoicePdfRenderer.class` (trong jar, thư mục), đọc bytecode, tạo metadata trong metaspace và một object `Class` trên heap.
2. **Linking**:
   - **Verification**: kiểm tra bytecode hợp lệ, không phá vỡ an toàn kiểu.
   - **Preparation**: cấp bộ nhớ cho field `static` với giá trị mặc định (0, `null`).
   - **Resolution**: đổi các tham chiếu tượng trưng (tên class khác) thành tham chiếu thật, thường làm lười khi cần.
3. **Initialization**: chạy khối `static {}` và gán giá trị cho field `static`. JVM đảm bảo bước này chạy **đúng một lần**, thread-safe. Đây là lý do mẫu Singleton "holder class" an toàn.

Initialization chỉ xảy ra ở **lần dùng chủ động đầu tiên** (tạo instance, gọi method static, đọc field static không phải hằng số). Nếu khối `static` ném exception, lần đầu bạn thấy `ExceptionInInitializerError`; **mọi lần sau** thấy `NoClassDefFoundError: Could not initialize class ...`.

### 3.4 Class loader và parent delegation

Từ Java 9, JDK có ba class loader chính:

```text
 Bootstrap class loader     (java.base: java.lang.*, java.util.*)
          ^
 Platform class loader      (các module khác của JDK: java.sql...)
          ^
 Application class loader   (classpath / module path của ứng dụng)
          ^
 Class loader tuỳ biến      (Spring Boot fat jar, Tomcat webapp, plugin)
```

**Parent delegation**: khi được yêu cầu nạp class, class loader **hỏi cha trước**. Chỉ khi cha không tìm thấy, nó mới tự tìm. Nhờ vậy `java.lang.String` luôn đến từ bootstrap, ứng dụng không thể thay bằng bản giả.

Một class được định danh bằng **tên đầy đủ + class loader đã nạp nó**. Hai class loader nạp cùng file `Order.class` tạo ra **hai class khác nhau**. Đó là gốc của lỗi `Order cannot be cast to Order` ở mục 1.1: Spring DevTools dùng một "restart class loader" cho code của bạn, nếu một thư viện cache object `Order` từ lần nạp trước thì hai bên không tương thích. Một số container (Tomcat với webapp) cố ý **đảo** thứ tự, tìm trong webapp trước để mỗi ứng dụng dùng phiên bản thư viện riêng.

Hai class loader ứng dụng hay gặp trong hệ sinh thái Spring:

- **Fat jar của Spring Boot:** file `order-service.jar` chứa các jar thư viện **lồng bên trong** (`BOOT-INF/lib/*.jar`). Class loader chuẩn của JDK không đọc được jar lồng jar, nên Spring Boot khởi động bằng launcher riêng: launcher tạo một class loader biết đọc các jar lồng nhau rồi mới gọi `main` của bạn. Đó là lý do stack trace lúc khởi động có các dòng `org.springframework.boot.loader...` và vì sao giải nén jar (mục 4.5) có thể tăng tốc khởi động.
- **Thread context class loader (TCCL):** mỗi thread mang một class loader "ngữ cảnh". Các thư viện tìm cài đặt theo tên lúc chạy (`ServiceLoader`, `DriverManager`, JNDI, nhiều thư viện XML/JSON) dùng TCCL thay vì class loader của chính chúng, vì code thư viện được nạp bởi loader cha không "nhìn thấy" class của ứng dụng ở loader con. Code chạy trên thread do thư viện tự tạo (pool riêng) có thể mang TCCL khác, dẫn tới `ClassNotFoundException` chỉ xuất hiện trong luồng bất đồng bộ.

### 3.5 Class Data Sharing: nạp class nhanh hơn

Nạp, phân tích, kiểm tra hàng chục nghìn class là phần lớn thời gian khởi động của một ứng dụng Spring Boot. **Class Data Sharing (CDS)** cho phép làm việc đó một lần, lưu kết quả vào một file archive, và những lần khởi động sau chỉ cần **ánh xạ** file đó vào bộ nhớ:

1. Từ JDK 12, JDK kèm sẵn một archive CDS cho các class của chính JDK và dùng mặc định.
2. **AppCDS** mở rộng cho class của ứng dụng và thư viện: chạy ứng dụng một lần với `-XX:ArchiveClassesAtExit=app.jsa` để ghi archive, rồi khởi động với `-XX:SharedArchiveFile=app.jsa`. Archive chỉ dùng được với **đúng** JDK và **đúng** classpath (cùng các file jar, cùng thứ tự) lúc tạo; sai lệch thì JVM bỏ qua archive và in cảnh báo.
3. JDK 24 thêm **AOT cache** (JEP 483, dự án Leyden): ngoài class đã phân tích, lưu cả trạng thái đã nạp và liên kết, giảm thêm thời gian khởi động.

Nhiều instance chạy trên cùng máy còn dùng chung phần bộ nhớ ánh xạ từ archive, giảm tổng bộ nhớ. Đổi lại phải có thêm bước tạo archive trong quá trình build image.

## 4. Sử dụng trong thực tế

Phần này áp dụng cơ chế vào cấu hình order service của ShopNow.

### 4.1 Cấu hình JVM trong container

Từ JDK 10 (và 8u191), JVM **nhận biết container** (`-XX:+UseContainerSupport` bật mặc định): đọc giới hạn bộ nhớ và CPU từ cgroup thay vì từ máy chủ. Hỗ trợ cgroup v2 có từ JDK 15 (backport về 11.0.16 và 8u372). Nếu không đặt `-Xmx`, heap tối đa mặc định chỉ bằng **25%** giới hạn container.

Đoạn cấu hình dưới đây cho pod 2 GB. Để ý dòng `MaxRAMPercentage`: heap chiếm 70%, phần còn lại dành cho các vùng ngoài heap.

```yaml
# Kubernetes Deployment (trích)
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

Ngân sách ước lượng (số liệu minh hoạ):

| Vùng | Dung lượng |
|---|---|
| Heap (70% của 2 GB) | ~1,4 GB |
| Metaspace | ≤ 256 MB, thực tế ~150 MB |
| Direct memory | ≤ 128 MB |
| Thread stack (~200 thread) | ~50–200 MB |
| Code cache, GC, khác | ~100–150 MB |

Đặt `MaxMetaspaceSize` và `MaxDirectMemorySize` biến OOMKilled khó hiểu (kernel giết, không có log) thành `OutOfMemoryError` rõ ràng có thông báo vùng nào hết. `ExitOnOutOfMemoryError` cho JVM thoát ngay để Kubernetes khởi động lại, thay vì chạy tiếp ở trạng thái hỏng.

### 4.2 Đo bộ nhớ ngoài heap bằng Native Memory Tracking

Để biết thật sự vùng nào đang lớn, bật **Native Memory Tracking** (NMT) rồi hỏi JVM đang chạy:

```bash
# Khi khởi động (tốn thêm vài % hiệu năng)
java -XX:NativeMemoryTracking=summary -jar order-service.jar

# Trong lúc chạy
jcmd <pid> VM.native_memory summary
```

Kết quả liệt kê từng nhóm `Java Heap`, `Class`, `Thread`, `Code`, `GC`, `Internal`... với lượng `reserved` và `committed`. Với ShopNow, NMT cho thấy nhóm `Other` (direct buffer) tăng vọt khi job PDF chạy: thư viện PDF cấp direct buffer cho mỗi file. Đó là lý do tăng `-Xmx` làm tình hình tệ hơn: heap lớn hơn ăn mất phần còn lại cho direct memory.

### 4.3 Phân biệt hai lỗi class loading

Đoạn code dưới đây gây ra cả hai lỗi, để thấy chúng xuất hiện trong tình huống khác nhau:

```java
// 1. ClassNotFoundException (checked): nạp theo tên lúc chạy, không tìm thấy
Class<?> driver = Class.forName("com.mysql.cj.jdbc.Driver");   // thiếu jar driver

// 2. NoClassDefFoundError (Error): lúc biên dịch có, lúc chạy thiếu
//    hoặc khối static đã từng thất bại
public class TaxRules {
    static final Map<String, BigDecimal> RATES = loadFromFile("tax.csv");  // ném exception
}
// Lần đầu dùng TaxRules: ExceptionInInitializerError
// Mọi lần sau:            NoClassDefFoundError: Could not initialize class TaxRules
```

Khi gặp `NoClassDefFoundError`, luôn cuộn lên tìm **lần lỗi đầu tiên** trong log, vì nguyên nhân thật thường là `ExceptionInInitializerError` xảy ra trước đó.

### 4.4 Phát hiện rò rỉ metaspace và class loader

Metric `jvm.classes.loaded` của Actuator tăng đều theo thời gian (không chỉ lúc khởi động) là tín hiệu đầu tiên: ứng dụng đang sinh class mới liên tục, hoặc class cũ không được dỡ. Ba lệnh để điều tra trên JVM đang chạy:

```bash
jcmd <pid> VM.metaspace                 # tổng metaspace, phân theo loại loader, phần đã dùng và đã cấp
jcmd <pid> VM.classloader_stats         # mỗi class loader: số class đã nạp, dung lượng metaspace
jcmd <pid> GC.class_histogram | grep -i 'proxy\|lambda\|\$\$'   # class sinh động: proxy, lambda, CGLIB
```

Kết quả `VM.classloader_stats` của một service ShopNow bị rò rỉ:

```text
ClassLoader         Parent              CLD*       Classes   ChunkSz   BlockSz  Type
0x0000000801b2c0f0  0x00000008000c3d18  0x7f8a...     38412  211.5MB   209.8MB  groovy.lang.GroovyClassLoader$InnerLoader
0x00000008000c3d18  0x00000008000c2a10  0x7f8a...     14230   89.0MB    88.1MB  org.springframework.boot.loader.launch.LaunchedClassLoader
```

Cách đọc: class loader của Groovy giữ **38.412 class**, nhiều gấp ba toàn bộ ứng dụng. Nguyên nhân: mỗi lần tính khuyến mãi, code biên dịch lại một đoạn script Groovy (luật khuyến mãi do bộ phận kinh doanh nhập), mỗi lần sinh class mới, và cache script giữ tham chiếu tới tất cả. Cách sửa là biên dịch mỗi script **một lần** khi nó thay đổi và tái sử dụng, kèm giới hạn số script trong cache.

Các nguồn sinh class động khác cần nghi ngờ: tạo proxy (`Proxy.newProxyInstance`, CGLIB) bên trong vòng lặp thay vì một lần, thư viện ánh xạ object sinh bytecode cho mỗi cấu hình mới, biểu thức SpEL hoặc template biên dịch lại mỗi request. Thêm `-Xlog:class+load:file=/logs/classload.log` trong một khoảng ngắn để xem class nào đang được nạp liên tục và bởi loader nào.

### 4.5 Rút ngắn thời gian khởi động bằng CDS với Spring Boot

Order service khởi động mất 14 giây, làm rolling deploy và autoscale chậm. Spring Boot 3.3+ hỗ trợ sẵn quy trình AppCDS (mục 3.5):

```bash
# 1. Giải nén fat jar thành cấu trúc thư mục thân thiện với CDS (classpath ổn định)
java -Djarmode=tools -jar order-service.jar extract --destination app

# 2. Chạy huấn luyện: khởi động tới lúc context sẵn sàng rồi thoát, ghi archive
java -XX:ArchiveClassesAtExit=app/app.jsa -Dspring.context.exit=onRefresh -jar app/order-service.jar

# 3. Chạy thật với archive
java -XX:SharedArchiveFile=app/app.jsa -jar app/order-service.jar
```

Các điểm quyết định:

1. **Bước 2 chạy trong lúc build image** (một stage của Dockerfile), dùng đúng JDK và đúng thư mục `app` sẽ có trong image cuối; nếu không, archive bị bỏ qua (mục 3.5, điểm 2).
2. **`spring.context.exit=onRefresh`** dừng ngay sau khi context được tạo, đủ để nạp phần lớn class mà không cần database thật. Bean nào kết nối database lúc khởi động cần cấu hình cho phép chạy huấn luyện mà không có database, hoặc chạy huấn luyện với một database tạm.
3. **Đo trước và sau** bằng log `Started OrderServiceApplication in ... seconds` trên cùng loại máy. Mức cải thiện thường thấy là vài chục phần trăm thời gian khởi động; con số thực tế phụ thuộc số class và lượng việc khởi tạo của ứng dụng.
4. Kiểm tra archive thật sự được dùng: chạy với `-Xlog:cds` và tìm dòng báo đã ánh xạ archive; hoặc `-Xshare:on` để JVM **báo lỗi** thay vì lặng lẽ bỏ qua khi archive không dùng được (chỉ nên bật trong lúc kiểm tra).

### 4.6 Đọc lỗi OutOfMemoryError theo từng vùng

Thông báo đi kèm `OutOfMemoryError` cho biết vùng nào hết, và mỗi vùng có hướng xử lý khác:

| Thông báo | Vùng | Hướng xử lý đầu tiên |
|---|---|---|
| `Java heap space` | Heap | Heap dump, tìm object chiếm nhiều nhất (bài GC cơ bản, mục 4.4) |
| `GC overhead limit exceeded` | Heap (Parallel GC): dành hầu hết thời gian cho GC mà thu hồi rất ít | Như trên; heap gần như đầy object sống |
| `Metaspace` | Metaspace | `VM.classloader_stats`, tìm loader giữ nhiều class (mục 4.4) |
| `Compressed class space` | Phần class nén của metaspace | Như trên; hoặc tăng `CompressedClassSpaceSize` nếu thật sự cần nhiều class |
| `Direct buffer memory` | Direct memory | NMT, tìm thư viện cấp buffer không trả (mục 4.2) |
| `unable to create native thread` | Hệ điều hành từ chối tạo thread | Đếm thread (`jcmd Thread.print`), tìm pool không giới hạn; kiểm tra giới hạn `pids` của container |

Một trường hợp **không** có `OutOfMemoryError` nào: container bị kernel giết vì vượt giới hạn bộ nhớ (`OOMKilled` trong `kubectl describe pod`, mã thoát 137). JVM không kịp ghi gì; nguyên nhân thường là tổng các vùng ngoài heap vượt phần còn lại của ngân sách ở mục 4.1. Khi đó NMT là công cụ chính, và cần bật nó **trước** khi sự cố xảy ra lần sau.

## 5. Bẫy thường gặp và sự cố

Mỗi loại `OutOfMemoryError` có thông báo riêng, chỉ ra vùng nhớ bị hết. Đọc đúng dòng thông báo là bước đầu tiên.

### 5.1 `OutOfMemoryError: Java heap space`

- **Triệu chứng:** GC chạy liên tục, latency tăng, rồi OOM.
- **Nguyên nhân:** heap quá nhỏ cho dữ liệu sống, hoặc **leak** (cache không giới hạn, collection static lớn dần), hoặc một request tải dữ liệu quá lớn (đọc 1 triệu dòng vào `List`).
- **Cách phát hiện:** heap dump (`HeapDumpOnOutOfMemoryError`) mở bằng Eclipse MAT, xem dominator tree.
- **Cách sửa:** sửa leak hoặc phân trang/stream dữ liệu; chỉ tăng heap khi dữ liệu sống thật sự cần.

Biến thể `GC overhead limit exceeded` (chủ yếu với Parallel GC) nghĩa là JVM dành hơn 98% thời gian cho GC mà thu hồi được dưới 2% heap: cùng nguyên nhân, chỉ báo sớm hơn.

### 5.2 `OutOfMemoryError: Metaspace`

- **Triệu chứng:** sau nhiều lần redeploy nóng, hoặc theo thời gian ở ứng dụng sinh class động.
- **Nguyên nhân:** **class loader leak**: một tham chiếu từ bên ngoài (thread chưa dừng, `ThreadLocal`, driver JDBC đăng ký vào `DriverManager`) giữ class loader cũ, nên mọi class của nó không được giải phóng. Hoặc sinh class liên tục (Groovy script, proxy tạo động theo từng request).
- **Cách phát hiện:** `jcmd <pid> VM.classloader_stats`, số class nạp tăng mãi trong metric `jvm.classes.loaded`.
- **Cách sửa:** dừng thread, gỡ đăng ký driver khi undeploy; cache class sinh động; đặt `MaxMetaspaceSize` để lỗi lộ ra sớm. Trên Kubernetes, ưu tiên khởi động lại pod thay vì redeploy nóng.

### 5.3 `OutOfMemoryError: Direct buffer memory`

- **Triệu chứng:** lỗi trong Netty, NIO, client HTTP; heap vẫn còn trống.
- **Nguyên nhân:** cấp direct buffer nhanh hơn GC giải phóng (direct buffer chỉ được trả khi object `ByteBuffer` trên heap bị GC), hoặc thư viện giữ buffer quá lâu.
- **Cách sửa:** dùng lại buffer (pool), tăng `MaxDirectMemorySize` có chủ đích, kiểm tra phiên bản thư viện có bug leak.

### 5.4 `OutOfMemoryError: unable to create native thread`

- **Triệu chứng:** xảy ra khi tải tăng, thường kèm số thread tăng vọt.
- **Nguyên nhân:** không phải thiếu heap mà là hệ điều hành từ chối tạo thread: chạm giới hạn số tiến trình/thread (`ulimit -u`, `pids.max` của container) hoặc hết bộ nhớ cho stack. Hay gặp khi tạo `new Thread()` hoặc executor không giới hạn theo từng request.
- **Cách sửa:** dùng thread pool có giới hạn hoặc virtual thread; tìm chỗ tạo thread trong thread dump.

### 5.5 OOMKilled mà không có `OutOfMemoryError`

- **Triệu chứng:** pod restart, `kubectl describe pod` báo `OOMKilled`, exit code 137, log ứng dụng dừng đột ngột.
- **Nguyên nhân:** **tổng RSS** vượt giới hạn container. Heap chưa chạm `-Xmx` nên JVM không biết gì; kernel giết thẳng tiến trình.
- **Cách phát hiện:** so `container_memory_working_set_bytes` với heap đang dùng; NMT như mục 4.2.
- **Cách sửa:** giảm phần heap (`MaxRAMPercentage` 60–75%), giới hạn metaspace và direct memory, hoặc tăng limit container.

:::pitfall Đặt -Xmx bằng giới hạn container
`-Xmx2g` trong container `limits.memory: 2Gi` gần như chắc chắn bị OOMKilled khi tải cao, vì JVM còn cần vài trăm MB ngoài heap. Luôn chừa ít nhất 25% cho phần ngoài heap, nhiều hơn nếu dùng Netty hoặc nhiều thread.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mỗi lựa chọn cấu hình bộ nhớ đổi một rủi ro lấy một rủi ro khác.

| Lựa chọn | Lợi | Rủi ro |
|---|---|---|
| `-Xmx` cố định (ví dụ `-Xmx1400m`) | Dễ đoán, giống nhau mọi môi trường | Phải sửa khi đổi limit container |
| `MaxRAMPercentage` | Tự co giãn theo limit | Container quá nhỏ thì phần ngoài heap tính theo % không đủ |
| Giới hạn metaspace/direct memory | Lỗi rõ ràng, có thông báo | Đặt quá thấp gây OOM giả |
| Không giới hạn | Không bao giờ OOM ở vùng đó | Bị kernel giết, không có log |
| `ExitOnOutOfMemoryError` | Pod khởi động lại sạch sẽ | Mất request đang xử lý |

Container nhỏ hơn khoảng 1,8 GB và ít hơn 2 CPU khiến JVM tự chọn **Serial GC** thay vì G1 (máy không được coi là "server class"). Với service cần latency ổn định, đặt rõ `-XX:+UseG1GC` hoặc tăng tài nguyên.

## 7. Vận hành production

Các tín hiệu cần theo dõi để phát hiện vấn đề bộ nhớ trước khi pod chết:

- **Metric Micrometer/Actuator**: `jvm.memory.used` theo `area` (heap, nonheap) và `id` (G1 Old Gen, Metaspace, CodeCache), `jvm.buffer.memory.used` (direct), `jvm.threads.live`, `jvm.classes.loaded`.
- **Metric container**: `container_memory_working_set_bytes` so với limit; cảnh báo ở 90%.
- **Dấu hiệu leak**: heap sau mỗi lần Full/Old GC tăng dần theo ngày; số class nạp tăng không ngừng.
- **Luôn bật** `HeapDumpOnOutOfMemoryError` với `HeapDumpPath` trỏ vào volume còn tồn tại sau khi pod chết.

Chi tiết về heap dump, thread dump và JFR có trong bài chẩn đoán JVM production.

## 8. Góc phỏng vấn

Ba câu hay gặp: stack và heap, phân biệt hai lỗi class loading, và vì sao pod bị OOMKilled.

:::interview "Pod Java bị OOMKilled dù heap chưa đầy. Vì sao?"
Trả lời có cấu trúc: (1) phân biệt hai giới hạn: `-Xmx` cho heap, limit container cho tổng RSS; (2) liệt kê phần ngoài heap: metaspace, thread stack, code cache, direct memory, GC; (3) cách xác minh: NMT, so metric container với heap; (4) cách sửa: `MaxRAMPercentage` 70–75%, giới hạn metaspace/direct memory. Bị trừ điểm: chỉ nói "tăng `-Xmx`".
:::

:::interview "ClassNotFoundException khác NoClassDefFoundError thế nào?"
`ClassNotFoundException` là checked exception khi **nạp theo tên lúc chạy** (`Class.forName`, `loadClass`) không tìm thấy. `NoClassDefFoundError` là `Error` khi class **có lúc biên dịch** nhưng JVM không nạp hoặc khởi tạo được lúc chạy, kể cả khi khối `static` đã thất bại trước đó. Điểm cộng: nhắc tìm `ExceptionInInitializerError` đầu tiên trong log.
:::

## Key takeaways

- Heap chứa object; stack của mỗi thread chứa frame và biến cục bộ; Java truyền bản sao giá trị, với object là bản sao tham chiếu.
- RSS của JVM = heap + metaspace + thread stack + code cache + direct memory + GC; container giới hạn tổng này.
- Đặt heap khoảng 70–75% limit container; giới hạn metaspace và direct memory để lỗi lộ rõ.
- Đọc dòng thông báo `OutOfMemoryError` để biết vùng nào hết trước khi sửa.
- Class định danh bằng tên + class loader; parent delegation hỏi cha trước.
- `NoClassDefFoundError: Could not initialize class` thường do khối `static` đã lỗi trước đó.
