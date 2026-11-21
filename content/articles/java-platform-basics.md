---
id: art-java-platform-basics
slug: java-platform-basics
title: "JDK, JRE và JVM: từ file .java tới chương trình đang chạy"
summary: "JDK, JRE, JVM là gì và khác nhau thế nào, code Java đi từ file .java qua bytecode tới mã máy ra sao, vì sao Java chạy được trên mọi nền tảng, và các lỗi phiên bản hay gặp."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 22
tags: [jdk, jre, jvm, bytecode, jit, javac, classpath]
updatedAt: 2026-11-12
relatedQuestions: [q-java-26]
relatedArticles: [java-types-and-values, jvm-memory-and-classloading]
---

Mọi kiến thức Java khác (bộ nhớ, GC, concurrency) đều xây trên một câu hỏi rất cơ bản: code bạn viết được biến thành thứ máy chạy được như thế nào. Phỏng vấn Junior hay mở đầu bằng "JDK, JRE, JVM khác nhau ra sao", và câu trả lời tốt cho thấy bạn hiểu cả chuỗi từ lúc gõ code tới lúc chương trình chạy trên server.

## 1. Tổng quan: JDK, JRE, JVM là gì và tại sao cần

Mục này trả lời: ba khái niệm này là gì, chúng liên quan với nhau thế nào, và vì sao lập trình viên backend phải phân biệt được chúng.

### 1.1 Vấn đề cần giải quyết

Tuần đầu đi làm ở **ShopNow**, một lập trình viên mới gặp liên tiếp ba lỗi:

- Cài "Java" trên máy, chạy được ứng dụng có sẵn, nhưng gõ lệnh biên dịch thì báo **không tìm thấy `javac`**.
- Build service đặt hàng trên laptop xong, deploy lên server thì service không khởi động, log báo `UnsupportedClassVersionError`.
- Image Docker của service nặng gần 500 MB, trong khi đồng nghiệp nói "image production chỉ cần khoảng 200 MB".

Cả ba lỗi đến từ cùng một chỗ: chưa phân biệt được **bộ công cụ để viết code**, **môi trường để chạy code**, và **cỗ máy thực sự chạy code**.

### 1.2 JDK, JRE, JVM là gì

- **JVM** (Java Virtual Machine) là chương trình **chạy** code Java đã biên dịch. Nó đọc **bytecode** (một dạng lệnh trung gian, không phải mã máy) và thực thi trên CPU thật.
- **JRE** (Java Runtime Environment) là JVM cộng **thư viện chuẩn** (`java.lang`, `java.util`...): đủ để **chạy** ứng dụng.
- **JDK** (Java Development Kit) là JRE cộng **công cụ phát triển**: trình biên dịch `javac`, công cụ đóng gói `jar`, công cụ chẩn đoán `jcmd`, `jshell`...: đủ để **viết, build và chạy**.

Hình dung như ngành điện ảnh: JDK là cả xưởng phim (máy quay, phần mềm dựng phim, máy chiếu), JRE là rạp chiếu (máy chiếu và phòng chiếu), JVM là chính chiếc máy chiếu. Bộ phim (bytecode) được dựng một lần, chiếu được ở mọi rạp có máy chiếu phù hợp. Phép so sánh dừng ở chỗ máy chiếu của JVM còn "học" trong lúc chiếu: đoạn nào chiếu nhiều lần thì nó tối ưu cho chạy nhanh hơn (JIT, mục 3.3).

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

Từ Java 11, Oracle không còn phát hành JRE riêng; các nhà cung cấp khác (Eclipse Temurin, Amazon Corretto...) vẫn có bản JRE, và bạn có thể tự tạo runtime gọn bằng công cụ `jlink`.

### 1.3 Dùng để làm gì

- **Máy lập trình viên và CI**: cần **JDK** để biên dịch, chạy test, đóng gói.
- **Server production**: chỉ cần **JRE** (hoặc runtime tạo bằng `jlink`) để chạy file `.jar`; image nhỏ hơn, ít công cụ thừa.
- **Chẩn đoán sự cố**: các công cụ như `jcmd`, `jstack` nằm trong JDK; image chỉ có JRE thì không có chúng.
- **Chọn phiên bản**: bytecode biên dịch cho Java 21 không chạy được trên JVM 17.

### 1.4 Vì sao Java chọn mô hình bytecode + JVM (và khi nào không)

| Cách chạy | Ưu điểm | Nhược điểm | Ví dụ |
|---|---|---|---|
| Biên dịch thẳng ra mã máy | Khởi động nhanh, ít bộ nhớ | Phải build riêng cho từng hệ điều hành/CPU | C, C++, Go |
| Thông dịch từng dòng | Linh hoạt, không cần build | Chậm | Python (CPython) |
| **Bytecode + JVM có JIT** | Một bản build chạy mọi nơi có JVM; chạy lâu thì rất nhanh nhờ JIT | Khởi động chậm hơn, tốn bộ nhớ cho JVM | Java, Kotlin, Scala |
| Biên dịch Java trước thành mã máy (GraalVM Native Image) | Khởi động cực nhanh, ít RAM | Build lâu, hạn chế với reflection | Serverless, CLI |

**Khi nào mô hình JVM truyền thống không phù hợp:**

- Hàm serverless cần khởi động trong vài chục mili giây và chạy rất ngắn: cân nhắc native image.
- Công cụ dòng lệnh chạy một lần rồi thoát: chi phí khởi động JVM chiếm phần lớn thời gian chạy.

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

**Mô hình tư duy:** Java có **hai thời điểm**. **Lúc biên dịch** (compile time), `javac` kiểm tra kiểu và sinh bytecode. **Lúc chạy** (runtime), JVM nạp bytecode, kiểm tra lại, thực thi và tối ưu. Nhiều lỗi chỉ hiểu được khi biết nó xảy ra ở thời điểm nào: lỗi cú pháp là compile time; `UnsupportedClassVersionError`, `ClassNotFoundException` là runtime.

## 3. Cơ chế hoạt động

Mục này đi theo hành trình của một class trong ShopNow, từ lúc gõ code tới lúc chạy với tốc độ mã máy.

### 3.1 Từ `.java` tới bytecode

1. Bạn viết `OrderService.java`.
2. `javac` đọc file, kiểm tra cú pháp và kiểu dữ liệu. Sai kiểu (gán `String` cho `int`) thì dừng ở đây với lỗi biên dịch.
3. `javac` sinh `OrderService.class`. File này bắt đầu bằng 4 byte "magic" `CAFEBABE`, tiếp theo là **phiên bản class file**, rồi tới bytecode của từng method.
4. Build tool (Maven, Gradle) gom các class file và thư viện vào một file JAR.

Phiên bản class file cho biết bytecode cần JVM tối thiểu là bao nhiêu:

| Java | Major version |
|---|---|
| 8 | 52 |
| 11 | 55 |
| 17 | 61 |
| 21 | 65 |
| 25 | 69 |

JVM chỉ chạy class file có major version **nhỏ hơn hoặc bằng** của nó. Class biên dịch bằng JDK 21 (65) đưa lên JVM 17 (chỉ hiểu tới 61) sẽ báo `UnsupportedClassVersionError`. Đây là lỗi thứ hai ở mục 1.1.

**Bên trong class file có gì.** Ngoài magic và phiên bản, một class file gồm: **constant pool** (bảng hằng: tên class, tên method, chuỗi ký tự, số), cờ truy cập (`public`, `final`...), danh sách field, danh sách method kèm bytecode, và các thuộc tính phụ (số dòng mã nguồn để in stack trace, thông tin generic). Bytecode là tập lệnh cho một **máy ảo dùng ngăn xếp** (stack machine): lệnh lấy toán hạng từ đỉnh ngăn xếp và đẩy kết quả trở lại. Method dưới đây và bytecode `javap -c` in ra cho thấy điều đó:

```java
long lineTotal(long price, int qty) {
    return price * qty;
}
```

```text
0: lload_1      // đẩy price (biến cục bộ số 1; số 0 là this) lên ngăn xếp
1: iload_3      // đẩy qty (số 3, vì long chiếm hai ô 1 và 2)
2: i2l          // đổi qty từ int sang long
3: lmul         // nhân hai giá trị long trên đỉnh ngăn xếp
4: lreturn      // trả về giá trị trên đỉnh
```

Hai điều rút ra: phép chuyển kiểu `int` sang `long` mà bạn không viết ra đã được `javac` thêm vào (lệnh `i2l`); và bytecode không phụ thuộc CPU nào, nó mô tả phép tính ở mức trừu tượng để JVM trên từng máy tự dịch.

### 3.2 JVM nạp và chạy bytecode

Khi chạy `java -jar order-service.jar`:

1. Hệ điều hành khởi động tiến trình JVM (bản JVM build riêng cho Linux x64, macOS ARM...).
2. **Class loader** tìm và nạp các class cần dùng từ JAR và thư viện chuẩn.
3. **Bytecode verifier** kiểm tra bytecode hợp lệ, không phá vỡ an toàn kiểu.
4. **Interpreter** bắt đầu chạy bytecode từng lệnh. Cách này chạy được ngay nhưng chậm.
5. JVM đếm số lần mỗi method được gọi. Method nào "nóng" thì **JIT** biên dịch sang mã máy (mục 3.3).
6. **Garbage collector** tự thu hồi bộ nhớ của object không còn dùng.

```text
 OrderService.java --javac--> OrderService.class (bytecode)
                                     |
                 +-------------------+-------------------+
                 |                   |                   |
           JVM Linux x64       JVM macOS ARM       JVM Windows x64
                 |                   |                   |
           mã máy x64           mã máy ARM          mã máy x64
```

Đây là ý nghĩa của câu **"viết một lần, chạy mọi nơi"**: bytecode giống nhau ở mọi nơi, còn **JVM** là phần được build riêng cho từng hệ điều hành và CPU.

Bước 2 và 3 diễn ra **lười** (lazy): một class chỉ được nạp khi chương trình dùng tới nó lần đầu, không phải khi khởi động. Với mỗi class, JVM đi qua ba giai đoạn:

1. **Loading:** tìm file `.class` (trong JAR, thư mục, hoặc thư viện chuẩn) và đọc vào bộ nhớ.
2. **Linking:** kiểm tra bytecode (verify), cấp bộ nhớ cho field `static` với giá trị mặc định (`0`, `null`), và phân giải các tham chiếu tới class khác khi cần.
3. **Initialization:** chạy khối `static { ... }` và các phép gán cho field `static`. Bước này chạy **đúng một lần**, kể cả khi nhiều luồng cùng dùng class lần đầu.

Hệ quả thực tế:

- Thư viện thiếu trong JAR **không** làm ứng dụng lỗi lúc khởi động mà lỗi đúng lúc có code dùng tới nó lần đầu, có khi vài giờ sau, dưới dạng `NoClassDefFoundError`.
- Khối `static` ném exception thì lần dùng đầu nhận `ExceptionInInitializerError`, và **mọi** lần dùng sau nhận `NoClassDefFoundError`: class bị đánh dấu hỏng vĩnh viễn trong tiến trình đó. Log của lần lỗi đầu tiên mới chứa nguyên nhân thật.
- Ứng dụng Spring Boot lớn nạp hàng chục nghìn class lúc khởi động; đó là một phần lớn của thời gian khởi động. Chi tiết về class loader nằm ở bài Bộ nhớ JVM và class loading.

### 3.3 JIT: vì sao Java chạy nhanh dần

Chạy bytecode bằng interpreter chậm hơn mã máy nhiều lần. HotSpot (JVM phổ biến nhất) giải quyết bằng **biên dịch phân tầng** (tiered compilation):

1. Mới khởi động: mọi method chạy bằng interpreter, đồng thời JVM thu thập thống kê (method nào gọi nhiều, nhánh `if` nào hay đi).
2. Method gọi đủ nhiều: trình biên dịch **C1** biên dịch nhanh sang mã máy, tối ưu vừa phải.
3. Method rất nóng: trình biên dịch **C2** biên dịch lại với tối ưu mạnh (inline method nhỏ, bỏ kiểm tra thừa) dựa trên thống kê thực tế.

Hệ quả thực tế: vài phút đầu sau khi deploy, service chậm hơn (giai đoạn **warm-up**). Đây là lý do nhiều đội cho instance mới nhận ít traffic trước, hoặc chạy request "làm nóng" trước khi đưa vào load balancer.

Vài chi tiết của JIT đáng biết:

- **Biên dịch chạy nền:** trình biên dịch C1, C2 chạy trên các luồng riêng của JVM; trong lúc chờ, method vẫn chạy bằng interpreter. Container được cấp quá ít CPU (ví dụ 0,5 nhân) làm warm-up kéo dài vì luồng biên dịch tranh CPU với luồng xử lý request.
- **On-stack replacement (OSR):** một vòng lặp chạy rất lâu bên trong một method chỉ được gọi một lần vẫn được biên dịch và thay thế **ngay giữa lúc đang chạy**, không phải đợi lần gọi sau.
- **Tối ưu dựa trên giả định, và huỷ tối ưu:** C2 tối ưu theo những gì đã quan sát. Nếu một lời gọi `paymentGateway.charge()` trước giờ chỉ gặp đúng một class cài đặt, C2 gọi thẳng (thậm chí inline) class đó. Khi một class cài đặt thứ hai xuất hiện, giả định sai, JVM **huỷ tối ưu** (deoptimize): quay về interpreter cho method đó rồi biên dịch lại. Đây là lý do hiệu năng có thể dao động ngắn khi một luồng code mới lần đầu được dùng.
- **Code cache:** mã máy sinh ra được giữ trong vùng nhớ riêng (mặc định 240 MB khi bật biên dịch phân tầng). Nếu đầy, log có dòng `CodeCache is full. Compiler has been disabled.` và các method mới nóng lên sẽ mãi chạy bằng interpreter; ứng dụng chậm dần mà không có lỗi nào khác.

### 3.4 JDK, JRE, bản phát hành và nhà cung cấp

Ba khái niệm hay bị lẫn:

| Thành phần | Gồm | Dùng khi |
|---|---|---|
| **JVM** | Máy ảo chạy bytecode (HotSpot, OpenJ9) | Luôn có trong mọi bản cài |
| **JRE** | JVM + thư viện chuẩn (`java.base`, `java.sql`...) | Chỉ chạy ứng dụng |
| **JDK** | JRE + công cụ phát triển (`javac`, `jar`, `javap`, `jcmd`, `jlink`, `jfr`) | Phát triển, build, chẩn đoán |

Từ Java 9, thư viện chuẩn được chia thành **module** (`java.base`, `java.sql`, `java.net.http`...); công cụ `jlink` ghép đúng các module ứng dụng cần thành một runtime riêng nhỏ hơn JRE đầy đủ. Từ Java 11, Oracle không phát hành JRE riêng nữa; các nhà cung cấp OpenJDK như Eclipse Temurin, Amazon Corretto, Azul Zulu vẫn cung cấp gói JRE và image Docker `-jre`.

**Nhịp phát hành:** Java ra phiên bản mới mỗi **6 tháng** (tháng 3 và tháng 9). Cứ hai năm có một bản **LTS** (hỗ trợ dài hạn): 8, 11, 17, 21, 25. Bản không LTS chỉ được cập nhật bảo mật tới khi bản kế tiếp ra. Hệ thống production nên chạy bản LTS và cập nhật bản vá (21.0.x) đều đặn, vì bản vá chứa sửa lỗi bảo mật của cả JVM lẫn thư viện chuẩn.

Mọi bản OpenJDK từ các nhà cung cấp trên đều build từ cùng mã nguồn và qua cùng bộ kiểm thử tương thích (TCK), nên chạy cùng bytecode như nhau; khác biệt nằm ở thời hạn hỗ trợ, điều khoản giấy phép và một số tuỳ chọn build.

## 4. Sử dụng trong thực tế

Các ví dụ dưới đây giải quyết ba lỗi ở mục 1.1.

### 4.1 Biên dịch và chạy bằng tay

Đoạn lệnh dưới đây cho thấy hai bước tách biệt: `javac` biên dịch, `java` chạy. Để ý dòng cuối: từ Java 11 có thể chạy thẳng một file nguồn đơn lẻ, tiện để thử nhanh.

```bash
javac -d out src/OrderService.java      # biên dịch, class file ghi vào thư mục out
java -cp out OrderService               # chạy: JVM tìm class trong classpath "out"

java -version                           # phiên bản JVM đang dùng để chạy
javac -version                          # báo lỗi nếu máy chỉ có JRE

java Hello.java                         # Java 11+: chạy thẳng file nguồn đơn lẻ
```

Nếu `java -version` chạy được nhưng `javac -version` báo không tìm thấy lệnh, máy đang chỉ có JRE hoặc `PATH` trỏ tới JRE: đó là lỗi đầu tiên ở mục 1.1.

### 4.2 Kiểm tra và cố định phiên bản bytecode

Khi gặp `UnsupportedClassVersionError`, kiểm tra class file được biên dịch cho phiên bản nào:

```bash
javap -v target/classes/com/shopnow/OrderService.class | grep major
#   major version: 65      -> cần JVM 21 trở lên
```

Cách phòng tránh là khai báo rõ phiên bản đích trong build, để mọi máy build ra cùng một bytecode. Đoạn cấu hình Maven dưới đây dùng `release` (kiểm tra cả API của thư viện chuẩn, an toàn hơn `source`/`target`):

```text
<properties>
    <maven.compiler.release>21</maven.compiler.release>
</properties>
```

Quy tắc: phiên bản JVM trên server phải **lớn hơn hoặc bằng** `release` lúc build.

### 4.3 Image Docker: build bằng JDK, chạy bằng JRE

Dockerfile của ShopNow dùng **multi-stage build**: giai đoạn build cần JDK và Maven, giai đoạn chạy chỉ cần JRE.

```text
FROM maven:3.9-eclipse-temurin-21 AS build      # có JDK + Maven
WORKDIR /build
COPY . .
RUN mvn -q package -DskipTests

FROM eclipse-temurin:21-jre                     # chỉ có JRE
COPY --from=build /build/target/order-service.jar /app/app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Image cuối không chứa JDK, Maven hay mã nguồn, nên nhỏ hơn đáng kể và ít thứ để tấn công hơn. Đổi lại, trong container không có `jcmd`; khi cần chẩn đoán, dùng container debug tạm thời hoặc image có JDK (xem bài chẩn đoán JVM production).

### 4.4 Quan sát JIT làm việc

Để thấy warm-up không chỉ là lý thuyết, chạy một chương trình nhỏ với cờ in ra mỗi lần JIT biên dịch một method:

```bash
java -XX:+PrintCompilation -cp out PriceBenchmark | grep lineTotal
```

```text
    112   45       3       PriceBenchmark::lineTotal (5 bytes)
    118   61       4       PriceBenchmark::lineTotal (5 bytes)
    119   45       3       PriceBenchmark::lineTotal (5 bytes)   made not entrant
```

Cách đọc từng cột: thời điểm (mili giây từ lúc JVM khởi động), mã số lần biên dịch, **tầng** biên dịch (3 là C1 có thu thập thống kê, 4 là C2), tên method và kích thước bytecode. Dòng thứ ba `made not entrant` nghĩa là bản C1 bị bỏ vì đã có bản C2 tốt hơn; nếu thấy dòng này kèm chữ `made not entrant` cho bản **C2** thì đó là một lần huỷ tối ưu (mục 3.3).

Hệ quả cho việc đo hiệu năng: đo thời gian một method bằng `System.nanoTime()` trong vài lần gọi đầu là đo interpreter, không phải code sẽ chạy trên production. Muốn đo đúng, dùng **JMH** (Java Microbenchmark Harness), công cụ tự chạy giai đoạn warm-up, chạy nhiều lần lặp, và ngăn JIT loại bỏ code mà kết quả không được dùng.

Với service đang chạy, `jcmd <pid> Compiler.codecache` cho biết code cache đã dùng bao nhiêu; nếu gần đầy, tăng `-XX:ReservedCodeCacheSize`.

### 4.5 Cố định phiên bản JDK cho cả đội bằng toolchain

Lỗi "trên máy tôi chạy được" thường do mỗi người cài một JDK khác nhau. Gradle có thể tự tải và dùng đúng JDK khai báo trong build, bất kể máy đang cài JDK gì:

```text
// build.gradle.kts
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)   // biên dịch, chạy test bằng JDK 21
    }
}
```

Với Maven, khai báo phiên bản đích bằng `maven.compiler.release` (mục 4.2) và chặn build trên JDK sai bằng plugin `maven-enforcer-plugin` với quy tắc `requireJavaVersion`; hoặc dùng Maven Toolchains để chọn JDK cụ thể trong số các JDK đã cài.

Trên máy cá nhân, công cụ như SDKMAN! (`sdk install java 21.0.5-tem`, `sdk use java 21.0.5-tem`) giúp chuyển qua lại nhiều JDK. File `.sdkmanrc` trong repo ghi phiên bản dự án dùng, để `sdk env` tự chọn đúng JDK khi vào thư mục. Phiên bản JDK trong Dockerfile (mục 4.3) và trong pipeline CI phải khớp với khai báo này.

### 4.6 Runtime gọn hơn với `jlink`

Image `eclipse-temurin:21-jre` chứa toàn bộ thư viện chuẩn. Một service chỉ dùng vài module có thể đóng gói runtime riêng nhỏ hơn:

```bash
# Liệt kê module mà ứng dụng cần
jdeps --ignore-missing-deps --multi-release 21 --print-module-deps \
      --class-path 'target/lib/*' target/order-service.jar
# java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported

# Ghép runtime chỉ gồm các module đó
jlink --add-modules java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported \
      --strip-debug --no-header-files --no-man-pages --compress zip-6 \
      --output build/jre
```

Đưa thư mục `build/jre` vào một image nền tối giản (ví dụ `debian:bookworm-slim`) thay cho image JRE đầy đủ. Các lưu ý:

1. **`jdeps` không thấy code nạp qua reflection.** Spring, Hibernate, driver JDBC nạp class theo tên lúc chạy; module bị thiếu chỉ lộ ra khi luồng code đó chạy. Bắt buộc chạy bộ test tích hợp trên chính runtime đã ghép.
2. **Thiếu công cụ chẩn đoán.** Runtime ghép không có `jcmd`, `jfr` nếu không thêm module `jdk.jcmd`, `jdk.jfr`; cân nhắc giữ chúng lại cho production.
3. **Lợi ích thực tế** thường là vài chục MB image; đáng làm khi số lượng image lớn hoặc kéo image chậm, không bắt buộc cho mọi service.

## 5. Bẫy thường gặp và sự cố

Các lỗi dưới đây thường gặp ở tuần đầu làm việc với một dự án Java.

### 5.1 `UnsupportedClassVersionError`

- **Triệu chứng:** ứng dụng không khởi động, lỗi có dạng `class file version 65.0 ... only recognizes class file versions up to 61.0`.
- **Nguyên nhân:** class biên dịch cho Java mới hơn JVM đang chạy (65 là Java 21, 61 là Java 17).
- **Cách phát hiện:** `java -version` trên server; `javap -v` trên class file.
- **Cách sửa:** nâng JVM trên server, hoặc build với `maven.compiler.release` bằng phiên bản của server.

### 5.2 `JAVA_HOME` và `PATH` trỏ hai nơi khác nhau

- **Triệu chứng:** `java -version` báo 21 nhưng Maven báo đang dùng 17; build trong IDE khác build bằng dòng lệnh.
- **Nguyên nhân:** máy cài nhiều JDK; Maven dùng `JAVA_HOME`, còn lệnh `java` dùng `PATH`.
- **Cách phát hiện:** `mvn -v` in ra JDK mà Maven dùng.
- **Cách sửa:** đặt `JAVA_HOME` thống nhất; dùng công cụ quản lý phiên bản (SDKMAN!) hoặc Maven Toolchains.

### 5.3 Thiếu class lúc chạy dù biên dịch được

- **Triệu chứng:** `NoClassDefFoundError` hoặc `ClassNotFoundException` khi chạy.
- **Nguyên nhân:** lúc biên dịch có thư viện trong classpath, lúc chạy thì không (JAR không đóng gói thư viện, hoặc thiếu `-cp`).
- **Cách sửa:** dùng JAR "fat" của Spring Boot (đã chứa mọi thư viện), hoặc kiểm tra lại classpath lúc chạy. Bài bộ nhớ JVM và class loading đi sâu hơn.

:::pitfall Image production dùng JDK đầy đủ
Dùng image JDK để chạy production làm image nặng hơn và mang theo trình biên dịch, công cụ không cần thiết. Hãy build bằng JDK và chạy bằng JRE (hoặc runtime tạo bằng `jlink`), và chuẩn bị sẵn cách gắn công cụ chẩn đoán khi cần.
:::

## 6. Trade-off, so sánh và khi nào không dùng

**Chọn phiên bản Java:** dùng bản **LTS** cho production. Các bản LTS gần đây: 8, 11, 17, 21 và 25 (phát hành tháng 9/2025). Spring Boot 3 yêu cầu tối thiểu Java 17; dự án mới nên chọn 21 hoặc 25.

**Chọn bản phân phối JDK:** mọi bản phổ biến đều build từ mã nguồn OpenJDK nên hành vi gần như giống nhau; khác nhau ở giấy phép và thời gian hỗ trợ.

| Bản phân phối | Ghi chú |
|---|---|
| Eclipse Temurin | Miễn phí, phổ biến trong image Docker |
| Amazon Corretto | Miễn phí, tối ưu cho AWS |
| Oracle JDK | Kiểm tra điều khoản giấy phép trước khi dùng cho production |
| GraalVM | Có thêm Native Image để biên dịch trước ra mã máy |

**JVM truyền thống hay native image:**

| Tiêu chí | JVM + JIT | Native Image |
|---|---|---|
| Thời gian khởi động | Vài giây | Vài chục mili giây |
| Bộ nhớ | Nhiều hơn | Ít hơn |
| Hiệu năng khi chạy lâu | Rất tốt (JIT tối ưu theo thực tế) | Tốt, thường thấp hơn JIT ở đỉnh |
| Build | Nhanh | Chậm, cần cấu hình reflection |
| Hợp khi | Service chạy lâu | Serverless, CLI, scale-to-zero |

## 7. Góc phỏng vấn

Câu hỏi về JDK/JRE/JVM có vẻ đơn giản, nhưng người phỏng vấn nghe xem bạn có hiểu cả chuỗi biên dịch và thực thi không.

:::interview "JDK, JRE và JVM khác nhau thế nào?"
Trả lời theo lớp lồng nhau: JVM chạy bytecode; JRE = JVM + thư viện chuẩn, đủ để chạy; JDK = JRE + công cụ phát triển (`javac`, `jar`, `jcmd`), đủ để build. Sau đó nối vào thực tế: build trên CI bằng JDK, chạy production bằng JRE; "viết một lần, chạy mọi nơi" vì bytecode trung lập còn JVM được build riêng cho từng nền tảng. Điểm cộng: nhắc JIT và warm-up, nhắc lỗi `UnsupportedClassVersionError`. Bị trừ điểm: nói "Java là ngôn ngữ thông dịch" hoặc nhầm JVM là thư viện.
:::

Câu nối tiếp hay gặp: "JIT là gì, vì sao service Java chậm lúc mới khởi động?", "Bytecode biên dịch cho Java 21 chạy trên Java 17 được không?".

## Key takeaways

- JVM chạy bytecode; JRE = JVM + thư viện chuẩn; JDK = JRE + công cụ phát triển như `javac`, `jar`, `jcmd`.
- `javac` sinh bytecode lúc biên dịch; JVM nạp, kiểm tra, thông dịch rồi JIT biên dịch đoạn nóng sang mã máy.
- "Viết một lần, chạy mọi nơi" vì bytecode trung lập, còn JVM được build riêng cho từng hệ điều hành và CPU.
- Class file có major version; JVM cũ hơn không chạy được (`UnsupportedClassVersionError`).
- Build bằng JDK, chạy production bằng JRE; dùng bản LTS (17, 21, 25).
