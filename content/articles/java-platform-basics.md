---
id: art-java-platform-basics
slug: java-platform-basics
title: "JDK, JRE và JVM: từ file .java tới chương trình đang chạy"
summary: "JDK, JRE, JVM là gì và khác nhau thế nào, code Java đi từ file .java qua bytecode tới mã máy ra sao, vì sao Java chạy được trên mọi nền tảng, và các lỗi phiên bản hay gặp."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 32
tags: [jdk, jre, jvm, bytecode, jit, javac, classpath]
updatedAt: 2026-11-27
relatedQuestions: [q-java-26]
relatedArticles: [java-types-and-values, jvm-memory-and-classloading, java-annotations-reflection]
---

Code Java bạn viết ra là một file văn bản, máy tính không chạy thẳng được. Bài này giải thích file đó được biến đổi qua những bước nào để thành chương trình chạy trên server, và ba cái tên JDK, JRE, JVM đóng vai trò gì ở mỗi bước. Đây là nền cho các bài sau về bộ nhớ, GC và concurrency, đồng thời là câu mở đầu quen thuộc ở phỏng vấn Junior.

## 1. Tổng quan: JDK, JRE, JVM là gì và tại sao cần

Mục này trả lời: ba khái niệm này là gì, chúng liên quan với nhau thế nào, và vì sao lập trình viên backend phải phân biệt được chúng.

### 1.1 Vấn đề cần giải quyết

Tuần đầu đi làm ở **ShopNow**, một lập trình viên mới gặp liên tiếp ba lỗi:

- Cài "Java" trên máy, chạy được ứng dụng có sẵn, nhưng gõ lệnh biên dịch thì báo **không tìm thấy `javac`**.
- Build service đặt hàng trên laptop xong, deploy lên server thì service không khởi động, log báo `UnsupportedClassVersionError`.
- Image Docker của service nặng gần 500 MB, trong khi đồng nghiệp nói "image production chỉ cần khoảng 200 MB".

Cả ba lỗi đến từ cùng một chỗ: chưa phân biệt được **bộ công cụ để viết code**, **môi trường để chạy code**, và **cỗ máy thực sự chạy code**.

### 1.2 JDK, JRE, JVM là gì

Ba cái tên này là ba lớp lồng vào nhau. Đi từ lớp trong cùng ra ngoài:

1. **JVM** (Java Virtual Machine, máy ảo Java) là chương trình **chạy** code Java đã được biên dịch. Thứ nó đọc không phải file `.java` mà là **bytecode**: một dạng lệnh trung gian, chưa phải mã máy mà CPU hiểu được. JVM đọc bytecode rồi thực thi trên CPU thật.
2. **JRE** (Java Runtime Environment, môi trường chạy Java) gồm JVM và **thư viện chuẩn** (`java.lang`, `java.util`...). Code của bạn luôn dùng thư viện chuẩn (`String`, `List`...), nên chỉ có JVM là chưa đủ. Có JRE thì **chạy** được ứng dụng.
3. **JDK** (Java Development Kit, bộ công cụ phát triển Java) gồm JRE và các **công cụ cho lập trình viên**: trình biên dịch `javac`, công cụ đóng gói `jar`, công cụ chẩn đoán `jcmd`, công cụ thử code nhanh `jshell`. Có JDK thì **viết, build và chạy** được.

```text
 +------------------------------------------------+
 | JDK                                            |
 |   javac, jar, jcmd, jshell, javadoc ...        |
 |  +------------------------------------------+  |
 |  | JRE                                      |  |
 |  |   Thư viện chuẩn (java.base, java.sql...)|  |
 |  |  +------------------------------------+  |  |
 |  |  | JVM: class loader, interpreter,    |  |  |
 |  |  |      JIT compiler, GC              |  |  |
 |  |  +------------------------------------+  |  |
 |  +------------------------------------------+  |
 +------------------------------------------------+
```

Sơ đồ đọc như sau: cài JDK là có luôn JRE và JVM bên trong; cài JRE thì có JVM nhưng **không** có `javac`. Đó là lý do ở lỗi thứ nhất của mục 1.1, máy chạy được ứng dụng nhưng không biên dịch được.

**Một hình ảnh để dễ nhớ.** Hãy nghĩ tới ngành điện ảnh:

| Trong điện ảnh | Trong Java | Làm được gì |
|---|---|---|
| Bộ phim đã dựng xong | Bytecode | Mang đi nơi khác để chiếu |
| Máy chiếu | JVM | Phát bộ phim |
| Phòng chiếu có đủ máy chiếu, loa, màn | JRE | Chiếu phim cho người xem |
| Xưởng phim: có cả phòng chiếu và phần mềm dựng | JDK | Làm ra phim và chiếu thử |

Bộ phim chỉ cần dựng một lần, rồi chiếu được ở mọi rạp có máy chiếu phù hợp. Phép so sánh này sai ở một điểm: máy chiếu thật chiếu lần nào cũng như nhau, còn JVM thì "học" trong lúc chạy. Đoạn code nào chạy nhiều lần sẽ được JVM tối ưu cho nhanh hơn. Bộ phận làm việc đó gọi là JIT, được giải thích ở mục 3.3.

**Về gói JRE riêng.** Từ Java 11, Oracle không còn phát hành JRE tách riêng. Một số nhà cung cấp khác (Eclipse Temurin, Amazon Corretto...) vẫn có bản JRE. Ngoài ra, bạn có thể tự tạo một runtime gọn bằng công cụ `jlink` (mục 4.6).

### 1.3 Dùng để làm gì

Biết ba lớp này giúp bạn chọn đúng thứ cần cài ở từng nơi:

- **Máy lập trình viên và máy CI** phải biên dịch, chạy test và đóng gói, nên cần **JDK**.
- **Server production** chỉ chạy file `.jar` đã build sẵn, nên **JRE** (hoặc runtime tạo bằng `jlink`) là đủ. Image Docker nhờ đó nhỏ hơn và ít công cụ thừa. Đây là lời giải cho lỗi thứ ba ở mục 1.1.
- **Khi cần chẩn đoán sự cố**, các công cụ như `jcmd`, `jstack` nằm trong JDK. Image chỉ có JRE thường không có chúng, nên phải chuẩn bị cách khác (mục 4.3).
- **Khi chọn phiên bản**, nhớ rằng bytecode biên dịch cho Java 21 không chạy được trên JVM 17. Đây là lỗi thứ hai ở mục 1.1.

### 1.4 Vì sao Java chọn mô hình bytecode + JVM (và khi nào không)

| Cách chạy | Ưu điểm | Nhược điểm | Ví dụ |
|---|---|---|---|
| Biên dịch thẳng ra mã máy | Khởi động nhanh, ít bộ nhớ | Phải build riêng cho từng hệ điều hành/CPU | C, C++, Go |
| Thông dịch từng dòng | Linh hoạt, không cần build | Chậm | Python (CPython) |
| **Bytecode + JVM có JIT** | Một bản build chạy mọi nơi có JVM; chạy lâu thì rất nhanh nhờ JIT | Khởi động chậm hơn, tốn bộ nhớ cho JVM | Java, Kotlin, Scala |
| Biên dịch Java trước thành mã máy (GraalVM Native Image) | Khởi động cực nhanh, ít RAM | Build lâu, hạn chế với reflection | Serverless, CLI |

**Khi nào mô hình JVM truyền thống không phù hợp.** Điểm chung của hai trường hợp dưới đây là chương trình sống quá ngắn, chưa kịp hưởng lợi từ tối ưu lúc chạy:

- **Hàm serverless** thường phải khởi động trong vài chục mili giây rồi chỉ chạy rất ngắn. Thời gian khởi động JVM quá lớn so với yêu cầu này, nên có thể cân nhắc native image.
- **Công cụ dòng lệnh** chạy một lần rồi thoát. Phần lớn thời gian người dùng phải chờ là thời gian khởi động JVM, không phải thời gian làm việc.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không cần; đây là bài đầu tiên của lộ trình Java.

- **Mục 2**: thuật ngữ (bytecode, class file, classpath, JIT...).
- **Mục 3**: hành trình của code từ `.java` tới mã máy; vì sao "viết một lần, chạy mọi nơi".
- **Mục 4**: biên dịch, chạy, đóng gói, chọn phiên bản và image Docker cho ShopNow.
- **Mục 5–6**: lỗi phiên bản, lỗi classpath; chọn bản phân phối JDK.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn giải thích được ba khái niệm bằng sơ đồ, đọc được lỗi `UnsupportedClassVersionError`, và chọn đúng JDK hay JRE cho từng môi trường.

## 2. Khái niệm nền và thuật ngữ

Các thuật ngữ dưới đây xuất hiện ở mọi bài sau trong lộ trình Java.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Source code** | Code bạn viết, file `.java` | `OrderService.java` |
| **javac** | Trình biên dịch Java, biến `.java` thành `.class` | `javac OrderService.java` |
| **Bytecode** | Tập lệnh trung gian dành cho JVM, không phụ thuộc CPU | Lệnh `invokevirtual`, `iadd` |
| **Class file** | File `.class` chứa bytecode của một class | `OrderService.class` |
| **JAR** | File nén chứa nhiều class file và tài nguyên | `order-service.jar` |
| **Classpath** | Danh sách thư mục/JAR mà JVM tìm class trong đó | `-cp app.jar:lib/*` |
| **Interpreter** | Bộ phận của JVM chạy bytecode từng lệnh | Chạy code lúc mới khởi động |
| **JIT compiler** | Bộ phận của JVM biên dịch đoạn bytecode chạy nhiều thành mã máy | Biên dịch `calculateTotal()` sau vài nghìn lần gọi |
| **Warm-up** | Giai đoạn đầu khi JIT chưa tối ưu xong, ứng dụng chạy chậm hơn | Vài phút đầu sau deploy |
| **LTS** | Long-Term Support: phiên bản được hỗ trợ dài hạn | Java 17, 21, 25 |

**Mô hình tư duy: Java có hai thời điểm.** Gặp một lỗi, câu hỏi đầu tiên nên là "lỗi này xảy ra lúc nào":

| Thời điểm | Ai làm việc | Làm gì | Lỗi điển hình |
|---|---|---|---|
| **Lúc biên dịch** (compile time) | `javac` | Kiểm tra cú pháp, kiểu dữ liệu; sinh bytecode | Sai cú pháp, gán sai kiểu |
| **Lúc chạy** (runtime) | JVM | Nạp bytecode, kiểm tra lại, thực thi, tối ưu | `UnsupportedClassVersionError`, `ClassNotFoundException` |

Hai thời điểm này có thể diễn ra trên hai máy khác nhau: biên dịch trên laptop hoặc CI, còn chạy trên server. Vì vậy một bản build thành công vẫn có thể lỗi khi chạy.

## 3. Cơ chế hoạt động

Mục này đi theo hành trình của một class trong ShopNow, từ lúc gõ code tới lúc chạy với tốc độ mã máy.

### 3.1 Từ `.java` tới bytecode

Chặng đầu tiên diễn ra lúc biên dịch, gồm bốn bước:

1. Bạn viết file `OrderService.java`.
2. `javac` đọc file và kiểm tra cú pháp, kiểu dữ liệu. Nếu có lỗi, ví dụ gán một `String` cho biến `int`, việc biên dịch dừng ở đây và không có gì được sinh ra.
3. Nếu hợp lệ, `javac` sinh file `OrderService.class` chứa bytecode.
4. Build tool (Maven, Gradle) gom các file `.class` và thư viện vào một file JAR để mang đi chạy.

**Phiên bản class file.** Mỗi file `.class` bắt đầu bằng 4 byte cố định `CAFEBABE` (gọi là "magic number", dùng để nhận ra đây là class file). Ngay sau đó là **số phiên bản class file**. Số này cho biết cần JVM tối thiểu phiên bản nào mới chạy được file:

| Java | Major version |
|---|---|
| 8 | 52 |
| 11 | 55 |
| 17 | 61 |
| 21 | 65 |
| 25 | 69 |

Quy tắc là JVM chỉ chạy class file có major version **nhỏ hơn hoặc bằng** số của chính nó. Ví dụ, class biên dịch bằng JDK 21 mang số 65. JVM 17 chỉ hiểu tới 61, nên khi gặp file này nó báo `UnsupportedClassVersionError`. Đây chính là lỗi thứ hai ở mục 1.1.

**Bên trong class file còn có gì.** Sau magic number và số phiên bản là các phần sau:

| Phần | Chứa gì |
|---|---|
| **Constant pool** | Bảng hằng: tên class, tên method, chuỗi ký tự, số mà code dùng tới |
| Cờ truy cập | Class được khai báo `public`, `final`, `abstract`... hay không |
| Danh sách field | Các biến của class |
| Danh sách method | Từng method kèm bytecode của nó |
| Thuộc tính phụ | Số dòng mã nguồn (để stack trace chỉ đúng dòng lỗi), thông tin generic |

**Bytecode trông như thế nào.** Bytecode là tập lệnh cho một **máy ảo dùng ngăn xếp** (stack machine). Hiểu đơn giản: muốn tính gì, trước hết đẩy các giá trị lên một ngăn xếp; lệnh tính toán lấy chúng từ đỉnh ngăn xếp ra, rồi đẩy kết quả trở lại. Xét method sau:

```java
long lineTotal(long price, int qty) {
    return price * qty;
}
```

Dùng lệnh `javap -c` để xem bytecode `javac` đã sinh cho method này. Phần chú thích sau dấu `//` được thêm vào để giải thích:

```text
0: lload_1      // đẩy price lên ngăn xếp (biến cục bộ ở ô 1; ô 0 là this)
1: iload_3      // đẩy qty (ở ô 3, vì price kiểu long chiếm hai ô 1 và 2)
2: i2l          // đổi qty từ int sang long
3: lmul         // lấy hai giá trị long trên đỉnh, nhân, đẩy kết quả lại
4: lreturn      // trả về giá trị trên đỉnh ngăn xếp
```

Ví dụ này cho thấy hai điều:

- `javac` tự thêm những việc bạn không viết ra. Java quy định phép nhân `long` với `int` phải đổi `int` thành `long` trước; đó là lệnh `i2l`.
- Bytecode không gắn với CPU nào. Nó chỉ mô tả phép tính ở mức chung, còn JVM trên từng máy sẽ tự dịch ra lệnh CPU của máy đó.

### 3.2 JVM nạp và chạy bytecode

Chặng thứ hai diễn ra lúc chạy. Khi bạn gõ `java -jar order-service.jar`:

1. Hệ điều hành khởi động một tiến trình JVM. Đây là bản JVM được build riêng cho máy đó (Linux x64, macOS ARM...).
2. **Class loader** (bộ nạp class) tìm và nạp các class cần dùng, lấy từ file JAR và thư viện chuẩn.
3. **Bytecode verifier** (bộ kiểm tra bytecode) xác nhận bytecode hợp lệ, ví dụ không dùng một số nguyên như thể đó là một object.
4. **Interpreter** (trình thông dịch) bắt đầu chạy bytecode từng lệnh một. Cách này chạy được ngay nhưng chậm.
5. Trong lúc đó, JVM đếm số lần mỗi method được gọi. Method được dùng nhiều (gọi là method "nóng") sẽ được **JIT** biên dịch sang mã máy (mục 3.3).
6. Song song, **garbage collector** (bộ dọn rác) tự thu hồi bộ nhớ của những object không còn được dùng.

Sơ đồ dưới đây cho thấy cùng một file bytecode được dịch ra mã máy khác nhau trên từng nền tảng:

```text
 OrderService.java --javac--> OrderService.class (bytecode)
                                     |
                 +-------------------+-------------------+
                 |                   |                   |
           JVM Linux x64       JVM macOS ARM       JVM Windows x64
                 |                   |                   |
           mã máy x64           mã máy ARM          mã máy x64
```

Đây là ý nghĩa của câu **"viết một lần, chạy mọi nơi"**: file bytecode giống hệt nhau ở mọi nơi, còn **JVM** mới là phần phải build riêng cho từng hệ điều hành và CPU.

#### Class chỉ được nạp khi cần

Ở bước 2, JVM không nạp toàn bộ class ngay lúc khởi động. Nó nạp **lười** (lazy): một class chỉ được nạp khi chương trình cần tới nó lần đầu. Mỗi class đi qua ba giai đoạn:

| Giai đoạn | JVM làm gì |
|---|---|
| 1. **Loading** | Tìm file `.class` (trong JAR, thư mục hoặc thư viện chuẩn) rồi đọc vào bộ nhớ |
| 2. **Linking** | Kiểm tra bytecode; cấp chỗ cho field `static` với giá trị mặc định (`0`, `null`); nối tên class khác mà code nhắc tới với class thật (có thể để lại tới khi cần) |
| 3. **Initialization** | Chạy khối `static { ... }` và gán giá trị thật cho field `static` |

Giai đoạn 3 chỉ chạy **đúng một lần** cho mỗi class, kể cả khi nhiều thread cùng dùng class đó lần đầu.

#### Cách nạp này gây ra điều gì trong thực tế

**Thiếu thư viện nhưng ứng dụng vẫn khởi động được.** Nếu trong JAR thiếu một thư viện, ứng dụng có thể không báo lỗi gì lúc khởi động. Lỗi chỉ xuất hiện đúng lúc có đoạn code dùng tới thư viện đó lần đầu, có khi là vài giờ sau, thường dưới dạng `NoClassDefFoundError`.

**Lỗi trong khối `static` làm class hỏng hẳn.** Giả sử khối `static` ném exception:

- Lần dùng class đầu tiên nhận `ExceptionInInitializerError`.
- **Mọi** lần dùng sau đó nhận `NoClassDefFoundError`, vì JVM đã đánh dấu class này là hỏng và không thử khởi tạo lại trong tiến trình đó.

Vì vậy khi thấy `NoClassDefFoundError` lặp đi lặp lại, hãy tìm ngược trong log tới **lần lỗi đầu tiên**. Chỉ ở đó mới có nguyên nhân thật.

**Nạp class tốn thời gian khởi động.** Một ứng dụng Spring Boot lớn có thể nạp hàng chục nghìn class khi khởi động, và việc này chiếm một phần đáng kể thời gian khởi động. Cách class loader làm việc được giải thích kỹ hơn ở bài Bộ nhớ JVM và class loading.

### 3.3 JIT: vì sao Java chạy nhanh dần

Interpreter chạy được ngay nhưng chậm hơn mã máy nhiều lần, vì mỗi lần chạy lại phải đọc và diễn giải từng lệnh. **JIT** (Just-In-Time, biên dịch đúng lúc) giải quyết việc này: trong khi chương trình đang chạy, nó dịch những đoạn được dùng nhiều thành mã máy để các lần sau chạy thẳng.

HotSpot, JVM phổ biến nhất, làm việc đó theo nhiều tầng, gọi là **biên dịch phân tầng** (tiered compilation). HotSpot có hai trình biên dịch JIT là C1 và C2:

1. **Lúc mới khởi động**, mọi method chạy bằng interpreter. JVM đồng thời ghi lại thống kê: method nào được gọi nhiều.
2. **Khi một method được gọi đủ nhiều**, trình biên dịch **C1** dịch nó sang mã máy. C1 dịch nhanh và chỉ tối ưu vừa phải. Mã do C1 sinh ra vẫn tiếp tục thu thập thống kê, ví dụ nhánh nào của câu `if` hay được đi vào.
3. **Khi method trở nên rất nóng**, trình biên dịch **C2** dịch lại. C2 tốn thời gian hơn nhưng tối ưu mạnh hơn nhiều, dựa trên thống kê thu được. Một ví dụ tối ưu là **inline**: chép thẳng thân của một method nhỏ vào nơi gọi nó để khỏi phải gọi.

**Warm-up: vì sao service chậm lúc mới deploy.** Trong vài phút đầu, phần lớn code còn chạy bằng interpreter hoặc chưa được tối ưu hết, nên service chậm hơn bình thường. Giai đoạn này gọi là **warm-up** (làm nóng). Vì vậy nhiều đội chỉ cho instance mới nhận ít traffic lúc đầu, hoặc gửi vài request "làm nóng" trước khi đưa instance vào load balancer.

Dưới đây là bốn chi tiết về JIT, mỗi chi tiết giải thích một hiện tượng bạn có thể gặp.

#### Biên dịch chạy nền

C1 và C2 chạy trên các thread riêng của JVM. Trong lúc chờ biên dịch xong, method vẫn tiếp tục chạy bằng bản cũ (interpreter hoặc C1), chương trình không phải dừng lại đợi.

Cái giá là các thread biên dịch cũng cần CPU. Nếu container được cấp quá ít CPU (ví dụ 0,5 nhân), chúng phải giành CPU với các thread xử lý request, và giai đoạn warm-up kéo dài hơn.

#### On-stack replacement (OSR)

Đếm số lần gọi là chưa đủ. Một method có thể chỉ được gọi **một lần**, nhưng bên trong là vòng lặp chạy hàng triệu vòng. Với trường hợp này, JVM đếm cả số vòng lặp, biên dịch đoạn đó và chuyển sang chạy mã máy **ngay khi vòng lặp còn đang chạy**, không đợi lần gọi sau. Kỹ thuật này gọi là on-stack replacement.

#### Tối ưu theo phỏng đoán và huỷ tối ưu

C2 tối ưu dựa trên những gì nó **đã quan sát được**, tức là một dạng phỏng đoán. Ví dụ:

1. Từ lúc khởi động, lời gọi `paymentGateway.charge()` chỉ gặp đúng một class cài đặt.
2. C2 giả định sẽ luôn như vậy, nên gọi thẳng vào class đó, thậm chí inline nó.
3. Sau đó một class cài đặt thứ hai bắt đầu được dùng. Giả định trở thành sai.
4. JVM **huỷ tối ưu** (deoptimize): bỏ bản mã máy đó, quay về interpreter cho method này, thu thập thống kê mới rồi biên dịch lại.

Chương trình vẫn chạy đúng, chỉ chậm đi trong chốc lát. Đây là một lý do hiệu năng có thể dao động ngắn khi một nhánh code lần đầu được dùng tới.

#### Code cache

Mã máy do JIT sinh ra được giữ trong một vùng nhớ riêng gọi là **code cache**. Khi bật biên dịch phân tầng, kích thước mặc định tối đa của vùng này là 240 MB.

Nếu code cache đầy, log có dòng `CodeCache is full. Compiler has been disabled.`. Khi đó các method mới nóng lên không được biên dịch mà tiếp tục chạy bằng interpreter. Ứng dụng chậm đi nhưng không có exception nào, nên dòng cảnh báo trong log là manh mối quan trọng.

### 3.4 JDK, JRE, JVM gồm những gì và module từ Java 9

Sau khi đã biết code chạy thế nào, đây là bảng tóm tắt thành phần của ba lớp:

| Thành phần | Gồm | Dùng khi |
|---|---|---|
| **JVM** | Máy ảo chạy bytecode (HotSpot, OpenJ9) | Luôn có trong mọi bản cài |
| **JRE** | JVM + thư viện chuẩn (`java.base`, `java.sql`...) | Chỉ chạy ứng dụng |
| **JDK** | JRE + công cụ phát triển (`javac`, `jar`, `javap`, `jcmd`, `jlink`, `jfr`) | Phát triển, build, chẩn đoán |

Cột "Gồm" của JRE nhắc tới `java.base`, `java.sql`. Đó là tên **module**. Từ Java 9, thư viện chuẩn được chia thành nhiều module (`java.base`, `java.sql`, `java.net.http`...), mỗi module là một nhóm package liên quan. Nhờ việc chia này, công cụ `jlink` có thể ghép đúng những module mà ứng dụng cần thành một runtime riêng, nhỏ hơn JRE đầy đủ (mục 4.6).

### 3.5 Lịch phát hành và nhà cung cấp JDK

Phần này không thuộc cơ chế chạy code, nhưng bạn cần nó để chọn phiên bản cài đặt.

**Lịch phát hành.** Java ra phiên bản mới **6 tháng một lần**, vào tháng 3 và tháng 9. Cứ hai năm có một bản **LTS** (Long-Term Support, hỗ trợ dài hạn), gần đây là 17, 21 và 25; trước đó có 8 và 11. Bản không phải LTS chỉ được cập nhật bảo mật cho tới khi bản kế tiếp ra đời.

Vì vậy hệ thống production nên:

- chạy một bản **LTS**;
- cập nhật **bản vá** (dạng 21.0.x) đều đặn, vì bản vá sửa lỗi bảo mật của cả JVM lẫn thư viện chuẩn.

**Nhà cung cấp.** Java có mã nguồn mở là OpenJDK. Nhiều đơn vị build mã nguồn này thành bản cài đặt của riêng họ, như Eclipse Temurin, Amazon Corretto, Azul Zulu; họ cũng cung cấp gói JRE và image Docker `-jre`. Các bản đã qua bộ kiểm thử tương thích (TCK) chạy cùng một bytecode giống nhau. Khác biệt giữa chúng chủ yếu là thời gian hỗ trợ, điều khoản giấy phép và một số tuỳ chọn khi build.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây giải quyết ba lỗi ở mục 1.1.

### 4.1 Biên dịch và chạy bằng tay

Đoạn lệnh dưới đây cho thấy biên dịch và chạy là **hai bước tách biệt**, do hai lệnh khác nhau đảm nhận:

```bash
javac -d out src/OrderService.java      # biên dịch, class file ghi vào thư mục out
java -cp out OrderService               # chạy: JVM tìm class trong classpath "out"

java -version                           # phiên bản JVM đang dùng để chạy
javac -version                          # báo lỗi nếu máy chỉ có JRE

java Hello.java                         # Java 11+: chạy thẳng file nguồn đơn lẻ
```

Cần để ý hai điểm:

- Nếu `java -version` chạy được nhưng `javac -version` báo không tìm thấy lệnh, thì máy chỉ có JRE, hoặc biến `PATH` đang trỏ tới một JRE. Đây là lỗi thứ nhất ở mục 1.1.
- Lệnh cuối tiện để thử nhanh: không phải tự gõ `javac`. Java vẫn biên dịch file, nhưng biên dịch ngay trong bộ nhớ rồi chạy luôn. Vì cần trình biên dịch, cách này cũng yêu cầu JDK.

### 4.2 Kiểm tra và cố định phiên bản bytecode

Khi gặp `UnsupportedClassVersionError`, việc đầu tiên là xem class file đã được biên dịch cho phiên bản nào. Lệnh `javap -v` in thông tin chi tiết của class file:

```bash
javap -v target/classes/com/shopnow/OrderService.class | grep major
#   major version: 65      -> cần JVM 21 trở lên
```

Con số 65 tra theo bảng ở mục 3.1 là Java 21. Nếu server đang chạy JVM 17 thì đã tìm ra nguyên nhân.

Để lỗi không lặp lại, hãy khai báo rõ **phiên bản đích** trong file build. Khi đó máy nào build cũng sinh ra cùng một phiên bản bytecode. Với Maven:

```text
<properties>
    <maven.compiler.release>21</maven.compiler.release>
</properties>
```

Nên dùng `release` thay vì cặp `source`/`target` kiểu cũ:

- `source`/`target` chỉ quy định cú pháp được phép dùng và phiên bản bytecode sinh ra. Code vẫn có thể gọi nhầm một API chỉ có ở JDK mới hơn trên máy build, rồi lỗi khi chạy.
- `release` kiểm tra thêm cả **API của thư viện chuẩn** đúng theo phiên bản đích, nên lỗi lộ ra ngay lúc biên dịch.

Quy tắc cần nhớ: phiên bản JVM trên server phải **lớn hơn hoặc bằng** giá trị `release` dùng lúc build.

### 4.3 Image Docker: build bằng JDK, chạy bằng JRE

Đây là cách giải quyết lỗi thứ ba ở mục 1.1. Ý tưởng là chia việc tạo image thành hai giai đoạn, gọi là **multi-stage build**:

- **Giai đoạn build** cần JDK và Maven để biên dịch và đóng gói.
- **Giai đoạn chạy** chỉ cần JRE và file JAR vừa tạo ra.

```text
# Giai đoạn 1: có JDK và Maven, dùng để build
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY . .
RUN mvn -q package -DskipTests

# Giai đoạn 2: chỉ có JRE, đây mới là image đem đi chạy
FROM eclipse-temurin:21-jre
COPY --from=build /build/target/order-service.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Dòng quan trọng là `COPY --from=build`: chỉ file JAR được chép từ giai đoạn 1 sang. Image cuối cùng không chứa JDK, Maven hay mã nguồn. Nhờ vậy nó nhỏ hơn đáng kể và có ít thứ để kẻ tấn công lợi dụng hơn.

Đổi lại, trong container không còn `jcmd`. Khi cần chẩn đoán, bạn có thể gắn một container debug tạm thời, hoặc dùng một image có JDK (xem bài Chẩn đoán JVM trên production).

### 4.4 Quan sát JIT làm việc

Bạn có thể tận mắt thấy warm-up bằng cờ `-XX:+PrintCompilation`. Cờ này làm JVM in ra một dòng mỗi khi JIT biên dịch một method. Lệnh dưới đây chạy một chương trình đo nhỏ và chỉ giữ các dòng nói về method `lineTotal`:

```bash
java -XX:+PrintCompilation -cp out PriceBenchmark | grep lineTotal
```

Kết quả minh hoạ:

```text
    112   45       3       PriceBenchmark::lineTotal (5 bytes)
    118   61       4       PriceBenchmark::lineTotal (5 bytes)
    119   45       3       PriceBenchmark::lineTotal (5 bytes)   made not entrant
```

Ý nghĩa các cột, từ trái sang phải:

| Cột | Ví dụ ở dòng đầu | Ý nghĩa |
|---|---|---|
| Thời điểm | `112` | Số mili giây tính từ lúc JVM khởi động |
| Mã biên dịch | `45` | Số định danh của một bản mã máy |
| Tầng | `3` | `3` là bản của C1 (còn thu thập thống kê), `4` là bản của C2 |
| Method | `PriceBenchmark::lineTotal (5 bytes)` | Tên method và kích thước bytecode |

Đọc ba dòng theo thứ tự:

1. Ở mili giây 112, C1 tạo bản mã máy số **45** (tầng 3).
2. Ở mili giây 118, C2 tạo bản số **61** (tầng 4), tối ưu hơn.
3. Ở mili giây 119, bản số **45** bị đánh dấu `made not entrant`: không lời gọi mới nào được đi vào bản này nữa. Mã số 45 trùng với dòng đầu, nên đây là bản C1 bị loại.

Trường hợp trên hoàn toàn bình thường: bản C2 đã thay thế bản C1. Ngược lại, nếu một bản **tầng 4** bị `made not entrant`, thường đó là dấu hiệu huỷ tối ưu như mô tả ở mục 3.3.

**Hệ quả khi đo hiệu năng.** Nếu dùng `System.nanoTime()` đo vài lần gọi đầu tiên, bạn đang đo interpreter, không phải mã sẽ chạy trên production. Muốn đo đúng, hãy dùng **JMH** (Java Microbenchmark Harness). Công cụ này tự làm ba việc:

- chạy warm-up trước khi bắt đầu đo;
- lặp phép đo nhiều lần;
- cung cấp cách ngăn JIT xoá mất đoạn code có kết quả không được dùng tới.

**Với service đang chạy**, lệnh `jcmd <pid> Compiler.codecache` cho biết code cache đã dùng bao nhiêu. Nếu gần đầy, tăng giới hạn bằng cờ `-XX:ReservedCodeCacheSize`.

### 4.5 Cố định phiên bản JDK cho cả đội bằng toolchain

Lỗi "trên máy tôi chạy được" thường xuất phát từ việc mỗi người cài một JDK khác nhau. Cách khắc phục tuỳ công cụ.

**Với Gradle**, khai báo **toolchain** trong file build. Gradle sẽ dùng đúng phiên bản JDK đã khai báo, dù máy đang cài phiên bản nào làm mặc định. Gradle tìm JDK có sẵn trên máy; nếu được cấu hình kho tải JDK, nó có thể tự tải về khi thiếu.

```text
// build.gradle.kts
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)   // biên dịch, chạy test bằng JDK 21
    }
}
```

**Với Maven**, có ba lựa chọn, giải quyết ba việc khác nhau:

| Cách | Giải quyết việc gì |
|---|---|
| `maven.compiler.release` (mục 4.2) | Cố định phiên bản bytecode sinh ra |
| Plugin `maven-enforcer-plugin`, quy tắc `requireJavaVersion` | Dừng build nếu đang chạy trên JDK sai phiên bản |
| Maven Toolchains | Chọn một JDK cụ thể trong số các JDK đã cài trên máy |

**Trên máy cá nhân**, công cụ như SDKMAN! giúp cài nhiều JDK và chuyển qua lại, ví dụ `sdk install java 21.0.5-tem` rồi `sdk use java 21.0.5-tem`. Bạn có thể đặt file `.sdkmanrc` trong repo để ghi phiên bản dự án đang dùng; chạy `sdk env` trong thư mục đó sẽ chuyển sang đúng JDK.

Cuối cùng, hãy kiểm tra để phiên bản JDK ở ba nơi khớp nhau: khai báo trong build, Dockerfile (mục 4.3) và pipeline CI.

### 4.6 Runtime gọn hơn với `jlink`

Image `eclipse-temurin:21-jre` chứa gần như toàn bộ thư viện chuẩn, trong khi một service thường chỉ dùng vài module. Bạn có thể đóng gói một runtime chỉ gồm những module cần dùng, qua hai bước: dùng `jdeps` để tìm module cần thiết, rồi dùng `jlink` để ghép chúng lại.

```bash
# Bước 1: liệt kê module mà ứng dụng cần
jdeps --ignore-missing-deps --multi-release 21 --print-module-deps \
      --class-path 'target/lib/*' target/order-service.jar
# java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported

# Bước 2: ghép runtime chỉ gồm các module đó
jlink --add-modules java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported \
      --strip-debug --no-header-files --no-man-pages --compress zip-6 \
      --output build/jre
```

Kết quả là thư mục `build/jre`. Bạn chép nó vào một image nền tối giản (ví dụ `debian:bookworm-slim`) để dùng thay image JRE đầy đủ.

Trước khi áp dụng, cần biết ba điều:

1. **`jdeps` không thấy hết các module cần dùng.** Nó phân tích tham chiếu có sẵn trong code. Spring, Hibernate hay driver JDBC lại nạp nhiều class theo tên lúc chạy (reflection), nên `jdeps` có thể bỏ sót. Module thiếu chỉ lộ ra khi đúng đoạn code đó được chạy. Vì vậy bắt buộc phải chạy bộ test tích hợp **trên chính runtime vừa ghép**.
2. **Runtime ghép không có sẵn công cụ chẩn đoán.** Nếu muốn có `jcmd`, `jfr`, phải thêm module `jdk.jcmd`, `jdk.jfr`. Với production, nên cân nhắc giữ lại chúng.
3. **Lợi ích có giới hạn**, thường chỉ giảm được vài chục MB. Việc này đáng làm khi bạn có nhiều image hoặc kéo image chậm; không phải service nào cũng cần.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây thường gặp ở tuần đầu làm việc với một dự án Java.

### 5.1 `UnsupportedClassVersionError`

- **Triệu chứng:** ứng dụng không khởi động được. Thông báo lỗi có dạng `class file version 65.0 ... only recognizes class file versions up to 61.0`.
- **Nguyên nhân:** class được biên dịch cho Java mới hơn JVM đang chạy. Trong thông báo trên, 65 là phiên bản của class (Java 21), còn 61 là mức cao nhất JVM đó hiểu được (Java 17).
- **Cách phát hiện:** chạy `java -version` trên server để biết phiên bản JVM; chạy `javap -v` trên class file để biết nó được build cho phiên bản nào.
- **Cách sửa:** chọn một trong hai. Nâng JVM trên server lên, hoặc đặt `maven.compiler.release` bằng phiên bản của server rồi build lại.

### 5.2 `JAVA_HOME` và `PATH` trỏ hai nơi khác nhau

- **Triệu chứng:** `java -version` báo Java 21 nhưng Maven lại đang dùng Java 17; hoặc build trong IDE cho kết quả khác build bằng dòng lệnh.
- **Nguyên nhân:** máy cài nhiều JDK. Khi gõ lệnh `java`, hệ điều hành tìm theo biến `PATH`. Maven thì chọn JDK theo biến `JAVA_HOME`. Hai biến này có thể trỏ tới hai JDK khác nhau. IDE lại có phần cấu hình JDK riêng.
- **Cách phát hiện:** chạy `mvn -v`, lệnh này in ra JDK mà Maven đang dùng.
- **Cách sửa:** cho `JAVA_HOME` và `PATH` cùng trỏ một JDK; dùng công cụ quản lý phiên bản (SDKMAN!) hoặc Maven Toolchains; chọn cùng JDK đó trong IDE.

### 5.3 Thiếu class lúc chạy dù biên dịch được

- **Triệu chứng:** biên dịch thành công, nhưng lúc chạy gặp `NoClassDefFoundError` hoặc `ClassNotFoundException`.
- **Nguyên nhân:** classpath lúc biên dịch và lúc chạy khác nhau. Thư viện có mặt khi biên dịch nhưng vắng mặt khi chạy, ví dụ vì JAR không đóng gói thư viện đó, hoặc lệnh chạy thiếu `-cp`.
- **Cách phát hiện:** đọc tên class trong thông báo lỗi, tìm xem nó thuộc thư viện nào, rồi kiểm tra thư viện đó có trong JAR hoặc classpath lúc chạy hay không (`jar tf app.jar` liệt kê nội dung JAR).
- **Cách sửa:** với Spring Boot, dùng "fat JAR" (JAR đã chứa sẵn mọi thư viện); với cách chạy khác, bổ sung thư viện vào classpath. Bài Bộ nhớ JVM và class loading phân tích sâu hơn hai lỗi này.

:::pitfall Image production dùng JDK đầy đủ
Chạy production bằng image JDK làm image nặng hơn, lại mang theo trình biên dịch và nhiều công cụ ứng dụng không dùng tới.

Nên build bằng JDK, còn chạy bằng JRE hoặc runtime tạo bằng `jlink`. Đồng thời chuẩn bị sẵn cách gắn công cụ chẩn đoán cho lúc cần.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mục này giúp bạn ra ba quyết định: chọn phiên bản nào, chọn bản phân phối nào, và có cần native image không.

### 6.1 Chọn phiên bản Java

Với production, hãy dùng bản **LTS**. Các bản LTS gần đây là 8, 11, 17, 21 và 25 (bản 25 phát hành tháng 9/2025). Nếu dùng Spring Boot 3 thì tối thiểu phải là Java 17. Dự án mới nên chọn 21 hoặc 25.

### 6.2 Chọn bản phân phối JDK

Các bản phổ biến đều build từ mã nguồn OpenJDK nên hành vi gần như giống nhau. Điểm cần so sánh là giấy phép và thời gian được hỗ trợ.

| Bản phân phối | Ghi chú |
|---|---|
| Eclipse Temurin | Miễn phí, phổ biến trong image Docker |
| Amazon Corretto | Miễn phí, do Amazon phát hành và hỗ trợ, hay dùng trên AWS |
| Oracle JDK | Cần đọc kỹ điều khoản giấy phép trước khi dùng cho production |
| GraalVM | Có thêm Native Image để biên dịch trước ra mã máy |

### 6.3 JVM truyền thống hay native image

**Native image** là cách biên dịch toàn bộ ứng dụng thành file chạy bằng mã máy ngay lúc build. Bảng dưới so sánh với cách chạy trên JVM:

| Tiêu chí | JVM + JIT | Native Image |
|---|---|---|
| Thời gian khởi động | Vài giây | Vài chục mili giây |
| Bộ nhớ | Nhiều hơn | Ít hơn |
| Hiệu năng khi chạy lâu | Rất tốt, vì JIT tối ưu theo cách chương trình thực sự chạy | Tốt, đỉnh thường thấp hơn JIT |
| Build | Nhanh | Chậm; code dùng reflection phải khai báo thêm cấu hình |
| Hợp khi | Service chạy lâu | Serverless, CLI, hệ thống tắt hẳn khi không có tải (scale-to-zero) |

Các con số về thời gian khởi động chỉ để hình dung quy mô; giá trị thật tuỳ từng ứng dụng.

## 7. Góc phỏng vấn

Câu hỏi về JDK/JRE/JVM có vẻ đơn giản, nhưng người phỏng vấn nghe xem bạn có hiểu cả chuỗi biên dịch và thực thi không.

:::interview "JDK, JRE và JVM khác nhau thế nào?"
**Trả lời theo thứ tự từ trong ra ngoài:**

1. JVM là máy ảo chạy bytecode.
2. JRE gồm JVM và thư viện chuẩn, đủ để **chạy** ứng dụng.
3. JDK gồm JRE và công cụ phát triển (`javac`, `jar`, `jcmd`), đủ để **build** ứng dụng.

**Sau đó nối vào thực tế:** CI build bằng JDK, production chạy bằng JRE. Java "viết một lần, chạy mọi nơi" vì bytecode không phụ thuộc nền tảng, còn JVM được build riêng cho từng nền tảng.

**Điểm cộng:** nhắc tới JIT và warm-up; nêu được lỗi `UnsupportedClassVersionError` và vì sao xảy ra.

**Câu trả lời bị trừ điểm:** nói "Java là ngôn ngữ thông dịch" (bỏ sót JIT), hoặc coi JVM là một thư viện.
:::

Câu nối tiếp hay gặp: "JIT là gì, vì sao service Java chậm lúc mới khởi động?", "Bytecode biên dịch cho Java 21 chạy trên Java 17 được không?".

## Key takeaways

- JVM chạy bytecode; JRE = JVM + thư viện chuẩn; JDK = JRE + công cụ phát triển như `javac`, `jar`, `jcmd`.
- `javac` sinh bytecode lúc biên dịch; JVM nạp, kiểm tra, thông dịch rồi JIT biên dịch đoạn nóng sang mã máy.
- "Viết một lần, chạy mọi nơi" vì bytecode trung lập, còn JVM được build riêng cho từng hệ điều hành và CPU.
- Class file có major version; JVM cũ hơn không chạy được (`UnsupportedClassVersionError`).
- Build bằng JDK, chạy production bằng JRE; dùng bản LTS (17, 21, 25).
