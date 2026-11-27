---
id: art-jvm-memory-and-classloading
slug: jvm-memory-and-classloading
title: "Bộ nhớ JVM: heap, stack, metaspace, class loading và OutOfMemoryError"
summary: "JVM chia bộ nhớ thành những vùng nào, class được nạp ra sao, vì sao có nhiều loại OutOfMemoryError và vì sao pod Java bị OOMKilled dù heap chưa đầy."
topic: java
subtopic: "JVM & GC"
level: intermediate
readTimeMin: 33
tags: [jvm, heap, stack, metaspace, classloader, oom, container]
updatedAt: 2026-11-27
relatedQuestions: [q-java-17, q-java-19, q-java-22]
relatedArticles: [jvm-gc-g1-vs-zgc, jvm-production-diagnostics, java-platform-basics, jvm-gc-fundamentals]
---

Khi một service Java chết vì hết bộ nhớ, người ta thường hỏi ngay: "cần tăng `-Xmx` lên bao nhiêu?" Nhưng vấn đề chưa chắc nằm ở heap. JVM dùng nhiều vùng nhớ khác nhau, mỗi vùng cạn theo một kiểu riêng. Khi chạy trong container, còn có hệ điều hành đứng bên ngoài JVM, sẵn sàng giết tiến trình nếu nó dùng quá giới hạn. Hiểu bản đồ bộ nhớ và cách class được nạp giúp bạn đọc đúng thông báo lỗi và sửa đúng chỗ.

## 1. Tổng quan: bộ nhớ JVM là gì và tại sao cần hiểu

Mục này trả lời: JVM dùng bộ nhớ cho những việc gì, và vì sao hiểu sai dẫn tới sửa sai.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy trên Kubernetes. Mỗi pod được giới hạn 2 GB RAM, và `-Xmx` (heap tối đa) đặt là 1,8 GB. Tối nào chạy job xuất hoá đơn PDF, vài pod lại bị khởi động lại với trạng thái **OOMKilled** (bị giết vì dùng quá bộ nhớ). Đội tăng `-Xmx` lên 1,9 GB, và pod chết **nhiều hơn**. Trong log ứng dụng không hề có `OutOfMemoryError`.

Cùng tháng đó có thêm hai sự cố:

- Môi trường staging bật Spring DevTools, và gặp lỗi khó tin: `ClassCastException: Order cannot be cast to Order`.
- Trên một server Tomcat cũ, sau nhiều lần triển khai lại ứng dụng mà không khởi động lại server, service báo `OutOfMemoryError: Metaspace`.

Ba triệu chứng này có chung một gốc. Đội chỉ nghĩ tới heap, trong khi:

- JVM còn dùng bộ nhớ cho thông tin class, thread, buffer;
- và một class được xác định bằng **cả tên lẫn class loader** đã nạp nó.

### 1.2 Bộ nhớ JVM là gì

**JVM** (Java Virtual Machine) là chương trình chạy bytecode Java. Khi chạy, nó xin bộ nhớ của hệ điều hành rồi chia thành nhiều **vùng nhớ**. Mỗi vùng chứa một loại dữ liệu và có giới hạn riêng.

**Class loading** (nạp class) là quá trình JVM tìm file `.class`, đọc vào bộ nhớ và chuẩn bị để chạy.

**Một hình ảnh để dễ nhớ** là một nhà kho:

| Trong nhà kho | Trong JVM | Chứa gì |
|---|---|---|
| Khu chứa hàng lớn dùng chung | Heap | Các object |
| Bàn làm việc riêng của mỗi nhân viên | Stack của mỗi thread | Biến cục bộ của các method đang chạy |
| Phòng lưu bản thiết kế của từng loại hàng | Metaspace | Thông tin về các class |
| Bãi để hàng bên ngoài, quản lý kho không đếm tới | Direct memory | Dữ liệu nằm ngoài heap |
| Diện tích cho phép của cả toà nhà | Giới hạn của container | Tổng tất cả |

Điều quan trọng rút ra: **một khu bị đầy** và **cả toà nhà hết chỗ** là hai chuyện khác nhau. Phép so sánh này thiếu một điểm: khu chứa hàng của JVM được dọn tự động bởi GC (bộ dọn rác).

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

- **Chọn `-Xmx` và giới hạn container hợp lý** để pod không bị OOMKilled.
- **Đọc thông báo `OutOfMemoryError`** để biết vùng nào bị hết.
- **Giải thích cách truyền tham số** (pass-by-value), và vì sao biến cục bộ an toàn khi có nhiều thread.
- **Chẩn đoán lỗi nạp class**, như `ClassNotFoundException`, `NoClassDefFoundError`, hay xung đột phiên bản thư viện.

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

**Mô hình tư duy:** có **hai loại giới hạn**, độc lập với nhau:

| | Giới hạn bên trong JVM | Giới hạn của container |
|---|---|---|
| Tính trên | **Một vùng**, ví dụ heap so với `-Xmx` | **Tổng** bộ nhớ của tiến trình (RSS) |
| Ai phát hiện | JVM | Kernel (nhân hệ điều hành) |
| Hậu quả | Ném `OutOfMemoryError`, có thông báo | Tiến trình bị giết, ứng dụng không kịp ghi gì |

Khi gặp sự cố bộ nhớ, việc đầu tiên là xác định nó thuộc loại nào.

## 3. Cơ chế hoạt động

Mục này mô tả dữ liệu nằm ở đâu khi code chạy, và class đi từ file `.class` vào bộ nhớ như thế nào.

### 3.1 Stack và heap khi gọi một hàm

Xét đoạn xử lý đơn hàng: `placeOrder(cart)` tạo một `Order`, rồi gọi `applyDiscount(order, 10)`.

1. Thread gọi `placeOrder`. JVM đặt một **frame** mới (khối nhớ cho lần gọi này) lên stack của thread. Trong frame có biến `cart`, giá trị của nó là tham chiếu tới object `Cart` trên heap.
2. Chạy `new Order(...)`: object `Order` được tạo trên **heap**. Biến cục bộ `order` trong frame chỉ chứa **tham chiếu** tới object đó.
3. Gọi `applyDiscount(order, 10)`: một frame mới được đặt lên trên. Tham số nhận **bản sao** của tham chiếu `order`, và bản sao của số `10`.
4. Bên trong `applyDiscount`:
   - `o.setDiscount(10)` sửa **object** trên heap thông qua bản sao tham chiếu, nên `placeOrder` thấy thay đổi.
   - Còn `o = new Order()` chỉ đổi bản sao; biến `order` của `placeOrder` không bị ảnh hưởng.
5. Method trả về: frame của nó bị bỏ đi, biến cục bộ biến mất. Object `Order` vẫn nằm trên heap cho tới khi không còn gì tham chiếu tới nó và GC thu hồi.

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

Đây là ý nghĩa của câu **"Java luôn pass-by-value"**: thứ được truyền luôn là một bản sao; với object, bản sao đó là bản sao của tham chiếu.

Sơ đồ cũng cho thấy vì sao biến cục bộ an toàn khi có nhiều thread: mỗi thread có stack riêng, thread khác không truy cập được biến cục bộ của bạn. Thứ có thể bị nhiều thread dùng chung là **object trên heap**.

#### Một frame chứa gì

| Phần | Chứa gì |
|---|---|
| **Mảng biến cục bộ** | Tham số và biến cục bộ, đánh số từ 0. Method của object dùng ô 0 cho `this`; `long`, `double` chiếm hai ô |
| **Ngăn xếp toán hạng** | Giá trị tạm khi các lệnh bytecode tính toán |
| Thông tin trở về | Chạy tiếp ở đâu khi method kết thúc |

Kích thước phần biến cục bộ và ngăn xếp toán hạng được biết từ lúc biên dịch.

Đệ quy quá sâu làm stack hết chỗ và ném `StackOverflowError`. Với stack 1 MB, độ sâu tối đa thường vào khoảng vài nghìn tới vài chục nghìn lần gọi, tuỳ frame lớn hay nhỏ. Mã máy do JIT sinh ra dùng frame riêng, thường gọn hơn frame của interpreter. Vì vậy cùng một hàm đệ quy có thể bị tràn khi chạy lúc mới khởi động, nhưng chạy được khi đã được tối ưu.

#### Escape analysis

JIT còn có một tối ưu tên là **escape analysis** (phân tích xem object có "thoát ra ngoài" phạm vi hay không). Nó chỉ áp dụng cho code đã được trình biên dịch tối ưu (C2), tức code đã chạy nhiều. Hai tối ưu dựa trên nó:

| Tối ưu | Điều kiện | JVM làm gì |
|---|---|---|
| **Scalar replacement** | Object không thoát khỏi method: không gán vào field, không trả về, không truyền vào method mà JIT không inline được | Không tạo object trên heap, thay bằng các biến cục bộ cho từng field |
| **Lock elision** | Object dùng làm khoá không thoát khỏi thread | Bỏ luôn `synchronized`, vì không thread nào khác tranh được |

Nhờ vậy, những object nhỏ dùng một lần trong code chạy nhiều (như một `Money` trung gian trong phép cộng) thường gần như không tạo gánh nặng cho GC. Tuy vậy, code không cần làm gì để được hưởng tối ưu này, và cũng không nên **dựa** vào nó: chỉ cần một method bên trong quá lớn nên không được inline, object bị coi là đã "thoát" và lại được tạo trên heap.

### 3.2 Các vùng ngoài heap

Ngoài heap, có bốn vùng bạn cần biết. Tất cả đều tính vào bộ nhớ của tiến trình:

| Vùng | Chứa gì | Giới hạn mặc định |
|---|---|---|
| **Metaspace** | Thông tin của mỗi class đã nạp: tên, field, method, bytecode | **Không giới hạn** nếu không đặt `-XX:MaxMetaspaceSize` |
| **Thread stack** | Stack của mỗi platform thread | Thường 1 MB mỗi thread trên Linux 64 bit (`-Xss`) |
| **Code cache** | Mã máy do JIT biên dịch | Dự trữ khoảng 240 MB khi bật biên dịch phân tầng |
| **Direct memory** | Bộ nhớ cấp bằng `ByteBuffer.allocateDirect`, để I/O không phải chép dữ liệu qua lại | Theo `-XX:MaxDirectMemorySize`; mặc định xấp xỉ `-Xmx` |

Hai ghi chú đi kèm:

- Với thread stack, bộ nhớ thật sự dùng thường ít hơn kích thước tối đa, vì hệ điều hành chỉ cấp khi chạm tới. Dù vậy, 500 thread vẫn có thể chiếm tới hàng trăm MB.
- Direct memory được dùng nhiều bởi Netty, thư viện HTTP và Kafka client.

#### Compressed oops: vì sao heap 34 GB có thể kém hơn 31 GB

Với heap nhỏ hơn khoảng 32 GB, JVM lưu mỗi tham chiếu chỉ bằng 32 bit. Kỹ thuật này gọi là **compressed oops**. Nó làm được nhờ mỗi object được đặt ở địa chỉ chia hết cho 8, nên 32 bit đủ chỉ tới 2³² × 8 byte, tức 32 GB.

Vượt ngưỡng đó, mỗi tham chiếu phải dùng 64 bit. Object nào chứa tham chiếu cũng to ra, nên heap 34 GB có thể chứa được **ít** dữ liệu hơn heap 31 GB. Vì vậy khi cần heap lớn, hãy giữ dưới 32 GB, hoặc tăng hẳn lên (chẳng hạn từ 48 GB trở lên).

#### Compressed class space

Con trỏ từ mỗi object tới class của nó cũng được nén. Một phần thông tin class phục vụ việc này nằm trong một khu riêng của metaspace, giới hạn bởi `CompressedClassSpaceSize` (mặc định 1 GB). Ứng dụng nạp rất nhiều class có thể gặp `OutOfMemoryError: Compressed class space`, dù tổng metaspace vẫn còn chỗ.

#### Rò rỉ metaspace thường là rò rỉ class loader

Thông tin của một class chỉ được giải phóng khi **cả class loader** đã nạp nó bị GC thu hồi. Mà class loader chỉ được thu hồi khi đủ hai điều:

- không còn **object nào** thuộc bất kỳ class nào nó đã nạp;
- không còn tham chiếu nào tới chính class loader đó.

Chỉ cần **một** tham chiếu từ một nơi sống lâu là đủ giữ lại hàng nghìn class. Những thủ phạm thường gặp:

- JDBC driver đã đăng ký vào `DriverManager` (thuộc phần sống suốt đời của JVM);
- giá trị `ThreadLocal` còn nằm trên thread của một pool dùng chung;
- một thread nền do thư viện tạo ra và không bao giờ dừng.

Dấu hiệu điển hình: mỗi lần triển khai lại ứng dụng web trên Tomcat, hoặc mỗi lần DevTools khởi động lại, metaspace tăng thêm một khoảng và không giảm xuống nữa.

### 3.3 Quá trình nạp một class

Khi chương trình dùng tới class `InvoicePdfRenderer` lần đầu, class đi qua ba giai đoạn.

**1. Loading.** Class loader tìm file `InvoicePdfRenderer.class` (trong jar hoặc thư mục), đọc bytecode, tạo thông tin class trong metaspace và một object `Class` trên heap.

**2. Linking**, gồm ba bước nhỏ:

| Bước | JVM làm gì |
|---|---|
| **Verification** | Kiểm tra bytecode hợp lệ, không phá vỡ an toàn kiểu |
| **Preparation** | Cấp chỗ cho field `static` với giá trị mặc định (0, `null`) |
| **Resolution** | Đổi các tên được nhắc tới (như tên class khác) thành tham chiếu thật; thường chỉ làm khi cần |

**3. Initialization.** Chạy khối `static {}` và gán giá trị thật cho field `static`. JVM bảo đảm bước này chạy **đúng một lần**, an toàn khi có nhiều thread. Nhờ bảo đảm đó, mẫu Singleton "holder class" là an toàn.

#### Khi nào initialization diễn ra

Nó chỉ diễn ra ở **lần dùng thật sự đầu tiên** của class, ví dụ tạo instance, gọi method `static`, hoặc đọc một field `static` không phải hằng số.

#### Khi khối `static` bị lỗi

| Lần dùng | Lỗi nhận được |
|---|---|
| Lần đầu | `ExceptionInInitializerError` (chứa nguyên nhân thật) |
| **Mọi lần sau** | `NoClassDefFoundError: Could not initialize class ...` |

### 3.4 Class loader và parent delegation

**Class loader** là object chịu trách nhiệm tìm và nạp class. Từ Java 9, JDK có ba class loader chính, xếp theo quan hệ cha con:

```text
 Bootstrap class loader     (java.base: java.lang.*, java.util.*)
          ^
 Platform class loader      (các module khác của JDK: java.sql...)
          ^
 Application class loader   (classpath / module path của ứng dụng)
          ^
 Class loader tuỳ biến      (Spring Boot fat jar, Tomcat webapp, plugin)
```

**Parent delegation** (uỷ quyền cho cha): khi được yêu cầu nạp một class, class loader **hỏi cha trước**. Chỉ khi cha không tìm thấy, nó mới tự tìm. Nhờ vậy, `java.lang.String` luôn được nạp bởi bootstrap loader, và ứng dụng không thể thay nó bằng một bản giả.

#### Danh tính của một class

JVM xác định một class bằng **tên đầy đủ cộng với class loader đã nạp nó**. Hai class loader cùng nạp một file `Order.class` tạo ra **hai class khác nhau**.

Đây là gốc của lỗi `Order cannot be cast to Order` ở mục 1.1. Spring DevTools nạp code của bạn bằng một class loader riêng, được tạo mới ở mỗi lần khởi động lại. Nếu một thư viện còn giữ trong cache một object `Order` của lần nạp trước, thì object đó thuộc class `Order` cũ, không ép được sang class `Order` mới.

Cũng có trường hợp cố tình **đảo** thứ tự: Tomcat, với mỗi ứng dụng web, tìm class trong chính ứng dụng trước (trừ các class của JDK), để mỗi ứng dụng dùng được phiên bản thư viện riêng.

#### Hai chuyện hay gặp trong hệ sinh thái Spring

**Fat jar của Spring Boot.** File `order-service.jar` chứa các jar thư viện **lồng bên trong** (`BOOT-INF/lib/*.jar`). Class loader chuẩn của JDK không đọc được jar nằm trong jar. Vì vậy Spring Boot khởi động qua một **launcher** riêng: launcher tạo một class loader đọc được các jar lồng nhau, rồi mới gọi `main` của bạn. Đó là lý do stack trace có các dòng `org.springframework.boot.loader...`, và vì sao giải nén jar ra (mục 4.5) có thể giúp khởi động nhanh hơn.

**Thread context class loader (TCCL).** Mỗi thread mang theo một class loader "ngữ cảnh". Một số thư viện cần tìm cài đặt theo tên lúc chạy (`ServiceLoader`, `DriverManager`, JNDI, nhiều thư viện XML và JSON). Code của chúng được nạp bởi loader cha, nên **không nhìn thấy** class của ứng dụng ở loader con. Chúng giải quyết bằng cách tìm qua TCCL.

Hệ quả: code chạy trên một thread do thư viện tự tạo có thể mang TCCL khác, và gây ra `ClassNotFoundException` **chỉ xuất hiện trong luồng bất đồng bộ**.

### 3.5 Class Data Sharing: nạp class nhanh hơn

Một ứng dụng Spring Boot phải nạp, phân tích và kiểm tra hàng chục nghìn class, chiếm một phần lớn thời gian khởi động. **Class Data Sharing (CDS)** cho phép làm phần lớn việc này **một lần**, lưu kết quả vào một file archive. Ở những lần khởi động sau, JVM chỉ cần ánh xạ file đó vào bộ nhớ. Có ba mức:

| Mức | Từ phiên bản | Lưu gì |
|---|---|---|
| CDS mặc định | JDK 12 kèm sẵn và tự dùng | Các class của chính JDK |
| **AppCDS** | Ghi archive tự động bằng `ArchiveClassesAtExit` từ JDK 13 | Thêm class của ứng dụng và thư viện |
| **AOT cache** | JDK 24 (JEP 483, dự án Leyden) | Lưu thêm trạng thái class đã nạp và liên kết, khởi động nhanh hơn nữa |

**Cách dùng AppCDS** gồm hai bước:

1. Chạy ứng dụng một lần với `-XX:ArchiveClassesAtExit=app.jsa` để ghi archive.
2. Các lần sau khởi động với `-XX:SharedArchiveFile=app.jsa`.

Archive chỉ dùng được với **đúng** JDK và classpath tương ứng với lúc tạo (cùng các file jar, cùng thứ tự). Nếu không khớp, JVM bỏ qua archive.

Nhiều instance chạy trên cùng một máy còn có thể dùng chung phần bộ nhớ ánh xạ từ archive, nên tổng bộ nhớ giảm. Cái giá là bạn phải thêm bước tạo archive khi build image.

## 4. Sử dụng trong thực tế

Phần này áp dụng cơ chế vào cấu hình order service của ShopNow.

### 4.1 Cấu hình JVM trong container

Từ JDK 10 (và 8u191), JVM **nhận biết container** nhờ cờ `-XX:+UseContainerSupport`, bật mặc định. Nghĩa là JVM đọc giới hạn bộ nhớ và CPU của container (qua **cgroup**, cơ chế giới hạn tài nguyên của Linux), thay vì đọc cấu hình cả máy chủ. Việc hỗ trợ cgroup phiên bản 2 có từ JDK 15, và được đưa về các bản 11.0.16, 8u372.

Một điểm cần nhớ: nếu không đặt `-Xmx` hay tỉ lệ nào, với container cỡ thông thường, heap tối đa chỉ bằng **25%** giới hạn.

Đoạn cấu hình dưới đây dành cho pod 2 GB. Hãy để ý dòng `MaxRAMPercentage`: heap được phép chiếm 70%, phần còn lại dành cho các vùng ngoài heap.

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

**Đọc bảng này cẩn thận.** Nếu cộng **mức cao nhất** của mọi dòng, tổng vượt quá 2 GB. Bảng chỉ cân đối khi các vùng ngoài heap dùng ít hơn mức trần, như con số thực tế thường thấy. Vì vậy hãy coi 70% là điểm xuất phát, rồi đo trên service thật (mục 4.2). Nếu service có nhiều thread hoặc dùng nhiều direct memory, cần giảm tỉ lệ heap hoặc tăng giới hạn pod.

Ý nghĩa của các cờ còn lại:

| Cờ | Tác dụng |
|---|---|
| `MaxMetaspaceSize`, `MaxDirectMemorySize` | Khi một trong hai vùng này phình quá mức, bạn dễ nhận được `OutOfMemoryError` nói rõ vùng nào, thay vì bị OOMKilled không để lại dấu vết. Chúng **không** bảo đảm tổng bộ nhớ nằm trong giới hạn |
| `HeapDumpOnOutOfMemoryError`, `HeapDumpPath` | Ghi **heap dump** (bản chụp heap) ra file khi lỗi xảy ra |
| `ExitOnOutOfMemoryError` | JVM thoát ngay để Kubernetes khởi động lại, thay vì chạy tiếp trong trạng thái không ổn định |

Lưu ý: hai nhóm cờ cuối chỉ phản ứng với các `OutOfMemoryError` do chính JVM phát sinh, như hết heap hay metaspace. Một số lỗi được ném từ code Java, ví dụ `Direct buffer memory`, không kích hoạt chúng.

### 4.2 Đo bộ nhớ ngoài heap bằng Native Memory Tracking

Ước lượng thôi chưa đủ, cần biết vùng nào thật sự đang lớn. **Native Memory Tracking** (NMT) là tính năng ghi lại JVM đã dùng bao nhiêu bộ nhớ cho từng mục đích. Phải bật nó khi khởi động, sau đó mới hỏi được JVM đang chạy:

```bash
# Khi khởi động (tốn thêm vài % hiệu năng)
java -XX:NativeMemoryTracking=summary -jar order-service.jar

# Trong lúc chạy
jcmd <pid> VM.native_memory summary
```

Kết quả liệt kê từng nhóm (`Java Heap`, `Class`, `Thread`, `Code`, `GC`, `Internal`, `Other`...), mỗi nhóm có hai con số: `reserved` (địa chỉ đã giữ chỗ) và `committed` (bộ nhớ đã thật sự cam kết sử dụng). Khi phân tích, hãy nhìn `committed`. Lưu ý NMT không thấy được bộ nhớ do thư viện native tự cấp.

**Kết quả ở ShopNow:** nhóm `Other`, nơi tính direct buffer, tăng vọt mỗi khi job PDF chạy, vì thư viện PDF tạo direct buffer cho từng file. Điều này giải thích vì sao tăng `-Xmx` làm mọi việc tệ hơn: giới hạn pod không đổi, heap càng được phép lớn thì phần còn lại cho direct memory càng ít.

### 4.3 Phân biệt hai lỗi class loading

Hai lỗi này có tên gần giống nhau nên rất hay bị lẫn. Đoạn code dưới đây tạo ra từng lỗi, để thấy chúng đến từ hai tình huống khác nhau:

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

| | `ClassNotFoundException` | `NoClassDefFoundError` |
|---|---|---|
| Loại | Checked exception | `Error` |
| Xảy ra khi | Code chủ động nạp class theo **tên** mà không tìm thấy | JVM cần một class mà code đã tham chiếu, nhưng không nạp hoặc không khởi tạo được |
| Nguyên nhân hay gặp | Thiếu jar, gõ sai tên | Classpath lúc chạy khác lúc biên dịch; khối `static` đã lỗi trước đó |

Khi gặp `NoClassDefFoundError`, hãy luôn tìm ngược trong log tới **lần lỗi sớm nhất**. Nguyên nhân thật thường là một `ExceptionInInitializerError` xảy ra trước đó.

### 4.4 Phát hiện rò rỉ metaspace và class loader

Dấu hiệu đầu tiên là metric `jvm.classes.loaded` (do Spring Boot Actuator cung cấp) **cứ tăng đều** theo thời gian, không chỉ lúc khởi động. Điều đó nghĩa là ứng dụng liên tục sinh class mới, hoặc class cũ không được gỡ ra. Ba lệnh dưới đây dùng để điều tra trên một JVM đang chạy:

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

**Cách đọc:** class loader của Groovy đang giữ **38.412 class**, nhiều gần gấp ba phần của ứng dụng.

**Nguyên nhân:** luật khuyến mãi do bộ phận kinh doanh nhập dưới dạng script Groovy. Mỗi lần tính khuyến mãi, code lại biên dịch script, tạo ra class mới, và một cache script giữ tham chiếu tới tất cả.

**Cách sửa:** chỉ biên dịch mỗi script **một lần** khi nội dung thay đổi, dùng lại kết quả, và giới hạn số script trong cache.

**Các nguồn sinh class khác nên kiểm tra:**

- tạo proxy hay class CGLIB lặp đi lặp lại với class loader hoặc cấu hình mới, thay vì dùng lại;
- thư viện ánh xạ object sinh bytecode mỗi khi gặp một cấu hình mới;
- biểu thức SpEL hoặc template được biên dịch lại ở mỗi request.

Để xem class nào đang được nạp liên tục và bởi loader nào, bật `-Xlog:class+load:file=/logs/classload.log` trong một khoảng thời gian ngắn.

### 4.5 Rút ngắn thời gian khởi động bằng CDS với Spring Boot

Order service mất 14 giây để khởi động, nên việc triển khai lần lượt và tự động thêm instance đều chậm. Từ Spring Boot 3.3, quy trình AppCDS (mục 3.5) được hỗ trợ sẵn, gồm ba bước:

```bash
# 1. Giải nén fat jar thành cấu trúc thư mục thân thiện với CDS (classpath ổn định)
java -Djarmode=tools -jar order-service.jar extract --destination app

# 2. Chạy huấn luyện: khởi động tới lúc context sẵn sàng rồi thoát, ghi archive
java -XX:ArchiveClassesAtExit=app/app.jsa -Dspring.context.exit=onRefresh -jar app/order-service.jar

# 3. Chạy thật với archive
java -XX:SharedArchiveFile=app/app.jsa -jar app/order-service.jar
```

Bốn điểm quyết định:

**1. Chạy bước 2 ngay khi build image** (một stage trong Dockerfile). Dùng đúng JDK và đúng thư mục `app` như trong image cuối cùng, nếu không archive sẽ bị bỏ qua (xem mục 3.5).

**2. `spring.context.exit=onRefresh`** làm ứng dụng thoát ngay sau khi Spring tạo xong context, tức đã nạp phần lớn class. Bean nào cần kết nối database lúc khởi động thì phải cấu hình để chạy huấn luyện được khi không có database, hoặc cấp cho nó một database tạm.

**3. Đo trước và sau** bằng dòng log `Started OrderServiceApplication in ... seconds` trên cùng loại máy. Mức cải thiện thường đáng kể (có thể vài chục phần trăm), nhưng con số thật tuỳ số class và khối lượng khởi tạo của ứng dụng.

**4. Kiểm tra archive có thật sự được dùng.** Chạy với `-Xlog:cds` và tìm dòng báo đã ánh xạ archive. Hoặc dùng `-Xshare:on` để JVM **báo lỗi**, thay vì lặng lẽ bỏ qua, khi archive không dùng được; cờ này chỉ nên bật lúc kiểm tra.

### 4.6 Đọc lỗi OutOfMemoryError theo từng vùng

Phần chữ đi kèm `OutOfMemoryError` cho biết vùng nào bị hết, và mỗi vùng cần hướng xử lý riêng. Dùng bảng dưới để tra nhanh; mục 5 giải thích kỹ từng lỗi hay gặp:

| Thông báo | Vùng | Hướng xử lý đầu tiên |
|---|---|---|
| `Java heap space` | Heap | Heap dump, tìm object chiếm nhiều nhất (bài GC cơ bản, mục 4.4) |
| `GC overhead limit exceeded` | Heap (Parallel GC): dành hầu hết thời gian cho GC mà thu hồi rất ít | Như trên; heap gần như đầy object sống |
| `Metaspace` | Metaspace | `VM.classloader_stats`, tìm loader giữ nhiều class (mục 4.4) |
| `Compressed class space` | Phần class nén của metaspace | Như trên; hoặc tăng `CompressedClassSpaceSize` nếu thật sự cần nhiều class |
| `Direct buffer memory` | Direct memory | NMT, tìm thư viện cấp buffer không trả (mục 4.2) |
| `unable to create native thread` | Hệ điều hành từ chối tạo thread | Đếm thread (`jcmd Thread.print`), tìm pool không giới hạn; kiểm tra giới hạn `pids` của container |

Có một trường hợp **hoàn toàn không có** `OutOfMemoryError`: kernel giết container vì vượt giới hạn bộ nhớ. `kubectl describe pod` hiện `OOMKilled`, mã thoát 137, còn JVM không kịp ghi gì. Nguyên nhân thường là tổng các vùng cộng lại vượt giới hạn, trong đó phần ngoài heap lớn hơn dự tính ở mục 4.1. Lúc này NMT là công cụ chính, và bạn phải bật nó **trước** khi sự cố lặp lại.

## 5. Bẫy thường gặp và sự cố

Mỗi loại `OutOfMemoryError` có thông báo riêng, chỉ ra vùng nhớ bị hết. Đọc đúng dòng thông báo là bước đầu tiên.

### 5.1 `OutOfMemoryError: Java heap space`

- **Triệu chứng:** GC chạy liên tục, thời gian phản hồi tăng, cuối cùng là `OutOfMemoryError`.
- **Nguyên nhân:** có ba khả năng thường gặp:
  - heap quá nhỏ so với lượng dữ liệu đang cần giữ;
  - **rò rỉ bộ nhớ**, như cache không giới hạn hoặc một collection `static` cứ lớn dần;
  - một request nạp quá nhiều dữ liệu, ví dụ đọc 1 triệu dòng vào một `List`.
- **Cách phát hiện:** lấy heap dump (cờ `HeapDumpOnOutOfMemoryError`), mở bằng Eclipse MAT và xem **dominator tree** (cây cho biết object nào đang giữ nhiều bộ nhớ nhất).
- **Cách sửa:** sửa chỗ rò rỉ, hoặc xử lý dữ liệu theo trang, theo dòng. Chỉ tăng heap khi lượng dữ liệu cần giữ thật sự lớn.

Có một biến thể là `GC overhead limit exceeded`, chủ yếu gặp với Parallel GC. Mặc định nó xảy ra khi JVM tốn hơn 98% thời gian cho GC mà thu hồi được dưới 2% heap. Gốc vấn đề giống ở trên, chỉ là được báo sớm hơn.

### 5.2 `OutOfMemoryError: Metaspace`

- **Triệu chứng:** xảy ra sau nhiều lần triển khai lại ứng dụng mà không khởi động lại JVM, hoặc sau một thời gian chạy ở ứng dụng liên tục sinh class.
- **Nguyên nhân:** có hai kiểu:
  - **Rò rỉ class loader:** một tham chiếu từ bên ngoài (thread chưa dừng, `ThreadLocal`, JDBC driver đã đăng ký vào `DriverManager`) giữ class loader cũ lại, nên mọi class của nó không được giải phóng (mục 3.2).
  - **Sinh class liên tục**, ví dụ biên dịch lại script Groovy hoặc tạo class mới theo từng request.
- **Cách phát hiện:** dùng `jcmd <pid> VM.classloader_stats`; xem metric `jvm.classes.loaded` có tăng mãi không.
- **Cách sửa:** khi gỡ ứng dụng, dừng các thread nền và gỡ đăng ký driver; dùng lại class đã sinh. Đặt `MaxMetaspaceSize` để lỗi lộ ra sớm. Trên Kubernetes, nên thay pod mới thay vì triển khai lại trong cùng JVM.

### 5.3 `OutOfMemoryError: Direct buffer memory`

- **Triệu chứng:** lỗi phát ra từ Netty, NIO hoặc thư viện HTTP, trong khi heap vẫn còn trống.
- **Nguyên nhân:** direct buffer được cấp nhanh hơn tốc độ giải phóng. Với `ByteBuffer.allocateDirect`, bộ nhớ ngoài heap thường chỉ được trả lại sau khi object `ByteBuffer` tương ứng trên heap được GC xử lý. Cũng có thể một thư viện giữ buffer quá lâu hoặc quên trả.
- **Cách phát hiện:** xem metric `jvm.buffer.memory.used`, hoặc dùng NMT (mục 4.2).
- **Cách sửa:** dùng lại buffer (qua pool); tăng `MaxDirectMemorySize` khi có lý do rõ ràng; kiểm tra phiên bản thư viện có lỗi rò rỉ đã biết hay không.

### 5.4 `OutOfMemoryError: unable to create native thread`

- **Triệu chứng:** xảy ra lúc tải tăng, thường đi kèm số thread tăng vọt.
- **Nguyên nhân:** lỗi này không phải do thiếu heap. Hệ điều hành **từ chối tạo thread** vì chạm giới hạn số tiến trình, thread (`ulimit -u`, hoặc `pids.max` của container), hoặc vì không đủ bộ nhớ cho stack. Hay gặp khi code tạo `new Thread()` hoặc dùng executor không giới hạn theo từng request.
- **Cách phát hiện:** theo dõi `jvm.threads.live`; lấy thread dump để xem loại thread nào đang chiếm đa số.
- **Cách sửa:** dùng thread pool có giới hạn hoặc virtual thread; tìm đúng chỗ tạo thread trong thread dump.

### 5.5 OOMKilled mà không có `OutOfMemoryError`

- **Triệu chứng:** pod bị khởi động lại; `kubectl describe pod` báo `OOMKilled`, mã thoát 137; log ứng dụng dừng đột ngột.
- **Nguyên nhân:** **tổng bộ nhớ** của tiến trình vượt giới hạn container. Heap chưa chạm `-Xmx` nên JVM không biết có gì bất thường, còn kernel giết thẳng tiến trình.
- **Cách phát hiện:** so metric `container_memory_working_set_bytes` với lượng heap đang dùng để biết phần ngoài heap lớn tới đâu, rồi dùng NMT như mục 4.2.
- **Cách sửa:** giảm phần heap (`MaxRAMPercentage` thường trong khoảng 60–75%), đặt giới hạn cho metaspace và direct memory, giảm số thread, hoặc tăng giới hạn container.

:::pitfall Đặt -Xmx bằng giới hạn container
Đặt `-Xmx2g` trong container có `limits.memory: 2Gi` rất dễ bị OOMKilled khi tải cao, vì ngoài heap JVM còn cần thêm vài trăm MB.

Hãy chừa ít nhất 25% cho phần ngoài heap, và chừa nhiều hơn nếu ứng dụng dùng Netty hoặc nhiều thread.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mỗi lựa chọn cấu hình bộ nhớ đều đổi một rủi ro này lấy một rủi ro khác:

| Lựa chọn | Lợi | Rủi ro |
|---|---|---|
| `-Xmx` cố định (ví dụ `-Xmx1400m`) | Dễ đoán, giống nhau ở mọi môi trường | Phải sửa mỗi khi đổi giới hạn container |
| `MaxRAMPercentage` | Tự co giãn theo giới hạn container | Với container nhỏ, phần phần trăm còn lại có thể không đủ cho vùng ngoài heap |
| Giới hạn metaspace, direct memory | Lỗi rõ ràng, có thông báo | Đặt quá thấp thì tự gây ra lỗi hết bộ nhớ |
| Không giới hạn | JVM không báo lỗi ở riêng vùng đó | Vùng phình ra tới mức bị kernel giết, không có log |
| `ExitOnOutOfMemoryError` | Pod được khởi động lại sạch sẽ | Các request đang xử lý bị mất |

Còn một điểm ít người biết: JVM tự chọn bộ dọn rác dựa trên tài nguyên nó thấy. Nếu container có **ít hơn 2 CPU, hoặc ít hơn khoảng 1,8 GB** bộ nhớ, JVM không coi đó là máy "server" và chọn **Serial GC** thay vì G1. Với service cần thời gian phản hồi ổn định, hãy chỉ định rõ `-XX:+UseG1GC` hoặc cấp thêm tài nguyên.

## 7. Vận hành production

Mục tiêu là phát hiện vấn đề bộ nhớ **trước khi** pod chết.

**Metric của ứng dụng** (Micrometer, Actuator):

| Metric | Cho biết |
|---|---|
| `jvm.memory.used`, lọc theo `area` (heap, nonheap) và `id` (G1 Old Gen, Metaspace, các vùng code cache) | Mức dùng của từng vùng |
| `jvm.buffer.memory.used` | Direct memory |
| `jvm.threads.live` | Số thread đang sống |
| `jvm.classes.loaded` | Số class đang được nạp |

**Metric của container:** theo dõi `container_memory_working_set_bytes` so với giới hạn, và cảnh báo khi đạt khoảng 90%.

**Dấu hiệu rò rỉ:**

- mức heap còn lại sau các lần dọn old generation cứ tăng dần qua nhiều ngày;
- số class đã nạp tăng không ngừng.

**Cấu hình nên luôn bật:** `HeapDumpOnOutOfMemoryError`, với `HeapDumpPath` trỏ tới một ổ lưu trữ **vẫn còn sau khi pod bị xoá**. Heap dump chứa dữ liệu thật của người dùng, nên cần giới hạn quyền truy cập.

Cách dùng heap dump, thread dump và JFR được trình bày trong bài Chẩn đoán JVM production.

## 8. Góc phỏng vấn

Ba câu hay gặp: stack và heap, phân biệt hai lỗi class loading, và vì sao pod bị OOMKilled.

:::interview "Pod Java bị OOMKilled dù heap chưa đầy. Vì sao?"
**Trả lời theo thứ tự:**

1. Có hai giới hạn khác nhau: `-Xmx` cho riêng heap, còn giới hạn container tính trên **tổng** bộ nhớ.
2. Liệt kê phần ngoài heap: metaspace, thread stack, code cache, direct memory, bộ nhớ của GC.
3. Cách xác minh: so metric của container với heap, và dùng NMT.
4. Cách sửa: chừa đủ phần ngoài heap (giảm `MaxRAMPercentage` nếu cần), giới hạn metaspace và direct memory, hoặc tăng giới hạn pod.

**Câu trả lời bị trừ điểm:** chỉ nói "tăng `-Xmx`".
:::

:::interview "ClassNotFoundException khác NoClassDefFoundError thế nào?"
**Khác biệt:**

- `ClassNotFoundException` là checked exception, ném ra khi code **nạp class theo tên** lúc chạy (`Class.forName`, `loadClass`) mà không tìm thấy.
- `NoClassDefFoundError` là `Error`, ném ra khi JVM cần một class đã được code tham chiếu nhưng không nạp hoặc không khởi tạo được, kể cả khi khối `static` đã lỗi trước đó.

**Điểm cộng:** nhắc việc tìm `ExceptionInInitializerError` đầu tiên trong log.
:::

## Key takeaways

- Heap chứa object; stack của mỗi thread chứa frame và biến cục bộ; Java truyền bản sao giá trị, với object là bản sao tham chiếu.
- RSS của JVM = heap + metaspace + thread stack + code cache + direct memory + GC; container giới hạn tổng này.
- Đặt heap khoảng 70–75% limit container; giới hạn metaspace và direct memory để lỗi lộ rõ.
- Đọc dòng thông báo `OutOfMemoryError` để biết vùng nào hết trước khi sửa.
- Class định danh bằng tên + class loader; parent delegation hỏi cha trước.
- `NoClassDefFoundError: Could not initialize class` thường do khối `static` đã lỗi trước đó.
