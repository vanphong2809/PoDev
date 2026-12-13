---
id: art-java-platform-basics
slug: java-platform-basics
title: "JDK, JRE và JVM: từ file .java tới chương trình đang chạy"
summary: "Phân biệt JDK, JRE, JVM theo ngữ cảnh build và deploy thực tế; luồng .java qua bytecode tới JIT (C1/C2); multi-stage Docker, jlink, kiểm chứng warm-up và xử lý UnsupportedClassVersionError."
topic: java
subtopic: "Java Core"
level: basic
readTimeMin: 23
tags: [jdk, jre, jvm, bytecode, jit, javac, classpath]
updatedAt: 2026-12-12
relatedQuestions: [q-java-26]
relatedArticles: [java-types-and-values, jvm-memory-and-classloading, java-annotations-reflection]
---

Đa số dev Java làm việc với Spring Boot mỗi ngày nhưng vẫn hay vấp những lỗi rất cơ bản lúc cài máy, viết Dockerfile hay nâng cấp phiên bản: thiếu lệnh `javac`, deploy lên staging nổ `UnsupportedClassVersionError`, hoặc image production nặng gấp đôi mức cần thiết. Bài này đi thẳng vào hành trình từ file `.java` tới mã máy đang chạy trên server, giải thích đúng vai trò của **JDK**, **JRE**, **JVM** cùng cơ chế **JIT** để bạn tự tin cấu hình build, Docker và xử lý sự cố phiên bản.

*(Đã phân biệt rõ JDK/JRE/JVM? Bạn có thể lướt nhanh Mục 1 và đi thẳng xuống Mục 2–3 để xem cơ chế JIT phân tầng, `javap`, multi-stage Docker, `jlink` và Checklist review PR.)*

## 1. Tổng quan: bài toán và bản chất của JDK, JRE, JVM

### 1.1 Vấn đề thực tế trong công việc hàng ngày

Tuần đầu tham gia dự án **ShopNow**, một lập trình viên mới gặp liên tiếp ba sự cố tưởng như rời rạc:

- Cài "Java" xong, chạy được file `.jar` của team, nhưng khi gõ lệnh biên dịch từ terminal lại báo không tìm thấy `javac`.
- Build `order-service` thành công trên laptop (JDK 21), đẩy lên server staging thì ứng dụng chết ngay lúc khởi động với lỗi `UnsupportedClassVersionError`.
- Image Docker production của service nặng gần **500 MB** (số liệu minh hoạ), trong khi các service cùng team chỉ quanh mức **200 MB** và kéo image nhanh hơn hẳn lúc scale pod.

Cả ba vấn đề đều bắt nguồn từ một chỗ: chưa tách bạch **bộ công cụ để build code**, **môi trường để chạy code**, và **cỗ máy thực sự thực thi code** trên CPU.

### 1.2 JDK, JRE, JVM là gì và đứng ở đâu trong hệ thống

Ba thành phần này là ba lớp lồng vào nhau. Đi từ lõi ra ngoài:

1. **JVM (Java Virtual Machine):** máy ảo trực tiếp chạy **bytecode** (tập lệnh trung gian trong file `.class`, độc lập với hệ điều hành và CPU). JVM dịch hoặc biên dịch bytecode thành mã máy thật trên server (ví dụ HotSpot là JVM mặc định của OpenJDK).
2. **JRE (Java Runtime Environment):** gồm **JVM + thư viện chuẩn** (`java.base`, `java.sql`, `java.net.http`...). Code ứng dụng luôn gọi `String`, `List`, JDBC nên chỉ có JVM là chưa đủ; có JRE mới **chạy** được `.jar`.
3. **JDK (Java Development Kit):** gồm **JRE + bộ công cụ phát triển** (`javac` biên dịch, `jar` đóng gói, `javap` soi bytecode, `jcmd`/`jfr` chẩn đoán runtime, `jlink` ghép runtime gọn, `jshell` thử code nhanh). Có JDK mới **viết, build và chẩn đoán** được.

```text
+--------------------------------------------------+
| JDK                                              |
|   javac, jar, javap, jcmd, jfr, jlink, jshell    |
|  +--------------------------------------------+  |
|  | JRE                                        |  |
|  |   Thư viện chuẩn (java.base, java.sql...)  |  |
|  |  +--------------------------------------+  |  |
|  |  | JVM: ClassLoader, Bytecode Verifier, |  |  |
|  |  |      Interpreter, JIT (C1/C2), GC    |  |  |
|  |  +--------------------------------------+  |  |
|  +--------------------------------------------+  |
+--------------------------------------------------+
```

**Lưu ý về gói JRE riêng từ Java 11:** Oracle ngừng phát hành gói cài đặt JRE tách rời, nhưng các bản phân phối OpenJDK phổ biến như **Eclipse Temurin** hay **Amazon Corretto** vẫn cung cấp gói và image Docker `-jre`. Ngoài ra, từ Java 9 thư viện chuẩn được tách thành các **module** nên bạn có thể dùng `jlink` ghép runtime chỉ chứa đúng module service cần.

**Mô hình tư duy hai thời điểm:** Khi gặp lỗi Java, hãy hỏi ngay lỗi nổ ở đâu:

| Thời điểm | Thành phần phụ trách | Công việc chính | Lỗi điển hình |
|---|---|---|---|
| **Compile time** (lúc biên dịch) | `javac` (trong JDK) | Kiểm tra cú pháp, kiểu dữ liệu; sinh file `.class` | Sai kiểu, thiếu import, gọi API chưa có ở bản đích |
| **Runtime** (lúc chạy) | JVM (trong JRE/JDK) | Nạp class, kiểm tra bytecode, thực thi, tối ưu JIT, dọn rác GC | `UnsupportedClassVersionError`, `NoClassDefFoundError` |

Hai thời điểm này thường diễn ra trên **hai máy khác nhau** (build trên CI/laptop, chạy trên container production). Vì thế trên máy build dùng **JDK**, còn container chạy production ưu tiên **JRE** hoặc runtime `jlink` — miễn phiên bản JVM chạy lớn hơn hoặc bằng phiên bản bytecode lúc build.

## 2. Kiến trúc và cơ chế hoạt động: từ `.java` tới mã máy

Để hiểu vì sao Java "viết một lần, chạy mọi nơi" nhưng lại chậm ở vài phút đầu sau khi deploy, hãy theo dõi luồng xử lý của `OrderService.java` từ lúc biên dịch tới khi chạy với tốc độ mã máy:

```flow
title: Hành trình từ OrderService.java tới mã máy trên JVM
actors: javac (JDK), Class file (.class), JVM (Loader + Interpreter), JIT (C1/C2)
javac (JDK) -> Class file (.class): biên dịch .java thành bytecode | Kiểm tra cú pháp, kiểu; ghi major version (vd Java 21 = 65).
Class file (.class) -> JVM (Loader + Interpreter): ClassLoader nạp lười khi cần | Đọc file .class từ JAR/classpath (Loading).
JVM (Loader + Interpreter) -> JVM (Loader + Interpreter): Verifier kiểm tra và Linking/Init | Xác thực bytecode an toàn, chạy khối static đúng một lần.
JVM (Loader + Interpreter) -> JVM (Loader + Interpreter): Interpreter chạy từng lệnh bytecode | Khởi động chạy ngay nhưng chậm; đếm số lần gọi method.
JVM (Loader + Interpreter) -> JIT (C1/C2): method nóng đạt ngưỡng gọi | C1 biên dịch nhanh sang mã máy (tầng 3) trên thread nền.
JIT (C1/C2) --> JVM (Loader + Interpreter): thay thế bằng mã máy C1 | Vẫn thu thập thống kê nhánh if và kiểu đối tượng thật.
JVM (Loader + Interpreter) -> JIT (C1/C2): method rất nóng | C2 tối ưu mạnh (inline, loại bỏ kiểm tra thừa) ở tầng 4.
JIT (C1/C2) --> JVM (Loader + Interpreter): lưu mã máy vào Code Cache | Các lần gọi sau chạy thẳng mã máy với tốc độ đỉnh.
note: Giai đoạn trước khi C2 tối ưu xong chính là warm-up làm service chậm hơn lúc mới khởi động
```

### 2.1 Từ `.java` tới bytecode và phiên bản class file

Ở chặng biên dịch, `javac` kiểm tra cú pháp, kiểu dữ liệu rồi sinh file `.class` (và Maven/Gradle đóng gói mọi `.class` cùng tài nguyên vào **JAR** — file nén chuẩn của Java).

Mỗi file `.class` mở đầu bằng 4 byte cố định `CAFEBABE` (**magic number** nhận diện class file), ngay sau đó là **major version** quy định phiên bản JVM tối thiểu cần có để chạy file đó:

| Phiên bản Java | Major version | Ghi chú phát hành |
|---|---|---|
| Java 8 | `52` | LTS cũ |
| Java 11 | `55` | LTS, bỏ gói Oracle JRE riêng |
| Java 17 | `61` | LTS tối thiểu cho Spring Boot 3.x |
| Java 21 | `65` | LTS phổ biến hiện tại (Virtual Threads, pattern matching) |
| Java 25 | `69` | LTS phát hành tháng 9/2025 |

Quy tắc tương thích ngược của JVM: **JVM chỉ chạy được class file có major version nhỏ hơn hoặc bằng phiên bản của chính nó**. File build bằng JDK 21 (version `65`) chạy trên JVM 17 (tối đa `61`) sẽ nổ `UnsupportedClassVersionError`.

Bên trong class file còn chứa **constant pool** (bảng hằng tên class, tên method, chuỗi, số), cờ truy cập (`public`, `final`...), danh sách field/method kèm bytecode và bảng số dòng mã nguồn (nhờ đó stack trace chỉ đúng dòng code bị lỗi).

Bytecode chạy trên mô hình **stack machine** (ngăn xếp toán hạng). Xem method tính thành tiền đơn giản sau:

```java
long lineTotal(long price, int qty) {
    return price * qty;
}
```

Khi chạy `javap -c` để soi bytecode `javac` sinh ra, bạn sẽ thấy `javac` tự chèn bước chuyển kiểu `int` sang `long` (`i2l`) trước khi nhân:

```text
0: lload_1   // đẩy price (ô 1-2; ô 0 là this) lên ngăn xếp
1: iload_3   // đẩy qty (ô 3) lên ngăn xếp
2: i2l       // đổi qty từ int sang long
3: lmul      // lấy 2 số long trên đỉnh, nhân, đẩy kết quả lại
4: lreturn   // trả kết quả về cho nơi gọi
```

Vì bytecode không gắn với tập lệnh CPU cụ thể, cùng một file `.jar` chạy được trên nhiều hệ điều hành nhờ **bản JVM được build riêng cho từng nền tảng** — đây mới là bản chất của khẩu hiệu *"viết một lần, chạy mọi nơi"*:

```text
OrderService.java --javac--> OrderService.class (bytecode)
                                    |
                +-------------------+-------------------+
                v                   v                   v
          JVM Linux x64       JVM macOS ARM       JVM Windows x64
                |                   |                   |
           mã máy x64          mã máy ARM          mã máy x64
```

### 2.2 JVM nạp class lười và 3 giai đoạn vòng đời class

Khi chạy `java -jar order-service.jar`, **ClassLoader** tìm file `.class` trong **classpath** (danh sách thư mục và JAR) theo cơ chế **nạp lười (lazy loading)**: một class chỉ được nạp đúng lúc chương trình chạm tới nó lần đầu, qua 3 giai đoạn:

1. **Loading:** tìm file `.class` và đọc vào bộ nhớ.
2. **Linking:** **Bytecode Verifier** xác thực bytecode hợp lệ (ví dụ không dùng số nguyên như object), cấp phát giá trị mặc định (`0`, `null`) cho field `static`, và liên kết tham chiếu sang class khác.
3. **Initialization:** chạy khối `static { ... }` và gán giá trị khởi tạo thật cho field `static` — JVM đảm bảo chỉ chạy **đúng một lần** ngay cả khi nhiều thread cùng chạm class đó.

Cơ chế nạp lười giải thích hai hiện tượng hay gặp trên production:
- **Thiếu thư viện nhưng app vẫn start xanh:** nếu thư viện nằm ở nhánh code ít gọi, ứng dụng vẫn khởi động thành công rồi vài giờ sau mới nổ `NoClassDefFoundError` khi request đi vào nhánh đó.
- **Lỗi trong khối `static` làm hỏng class vĩnh viễn:** lần chạm đầu tiên ném `ExceptionInInitializerError`; mọi lần gọi sau JVM không thử khởi tạo lại mà ném luôn `NoClassDefFoundError`. Khi debug, luôn lội ngược log về **lần lỗi đầu tiên** để thấy nguyên nhân gốc.

Chi tiết sâu hơn về các tầng ClassLoader nằm ở bài [Bộ nhớ JVM và class loading](jvm-memory-and-classloading).

### 2.3 JIT phân tầng (C1, C2), warm-up và Code Cache

Nếu chỉ dùng **Interpreter** (thông dịch từng lệnh bytecode), Java sẽ chậm hơn mã máy nhiều lần. **JIT (Just-In-Time compiler)** trên HotSpot giải quyết việc này bằng **biên dịch phân tầng (tiered compilation)**:

- **Tầng 0 (Interpreter):** chạy ngay lúc khởi động và đếm số lần gọi method cũng như số vòng lặp.
- **Tầng 1–3 (C1 — client compiler):** biên dịch nhanh sang mã máy khi method bắt đầu nóng, tối ưu mức vừa nhưng vẫn tiếp tục ghi thống kê (nhánh `if` nào hay vào, interface gặp class cài đặt nào).
- **Tầng 4 (C2 — server compiler):** khi method rất nóng, C2 tốn nhiều CPU hơn để sinh mã máy tối ưu sâu như **inline** (chép thẳng thân method nhỏ vào nơi gọi để bỏ chi phí gọi hàm).

Bốn cơ chế bên dưới của JIT trực tiếp ảnh hưởng tới độ trễ trên production:

- **Warm-up và biên dịch chạy nền:** C1/C2 chạy trên các thread nền riêng, không chặn luồng xử lý request. Nhưng trong vài phút đầu sau deploy (lúc mã máy C2 chưa kịp sinh), latency p99 thường cao hơn bình thường — đặc biệt nếu pod bị bóp CPU limit quá chặt (ví dụ 0,5 vCPU), thread JIT sẽ tranh CPU với thread xử lý request làm warm-up kéo dài.
- **On-Stack Replacement (OSR):** nếu một method chỉ gọi **1 lần** nhưng chứa vòng lặp triệu bước, JVM đếm số vòng lặp, biên dịch đoạn thân vòng lặp và nhảy sang chạy mã máy ngay giữa chừng.
- **Tối ưu phỏng đoán và huỷ tối ưu (deoptimization):** giả sử từ lúc khởi động `paymentGateway.charge()` chỉ gặp đúng `CardGateway`, C2 sẽ inline thẳng `CardGateway`. Nếu 2 tiếng sau hệ thống lần đầu gọi `WalletGateway`, giả định bị phá vỡ: JVM huỷ bản mã máy đó, quay về interpreter thu thập lại thống kê rồi biên dịch lại.
- **Code Cache:** vùng nhớ chứa mã máy do JIT sinh ra, mặc định tối đa **240 MB** khi bật tiered compilation. Nếu đầy, log xuất hiện `CodeCache is full. Compiler has been disabled.` — ứng dụng không ném exception nhưng mọi method mới nóng sẽ kẹt ở interpreter và chậm đi rõ rệt.

Về vòng đời phiên bản: Java phát hành 6 tháng/lần (tháng 3 và tháng 9), cứ 2 năm có một bản **LTS (Long-Term Support)** được vá bảo mật dài hạn (`8`, `11`, `17`, `21`, `25`). Các bản phân phối OpenJDK đạt chuẩn kiểm thử tương thích TCK chạy cùng bytecode như nhau, chỉ khác chính sách hỗ trợ và giấy phép.

## 3. Triển khai thực tế và kiểm thử

### 3.1 Biên dịch, soi major version và khoá phiên bản cho cả đội

Khi debug lỗi `javac` hay kiểm tra môi trường, hãy phân tách rõ hai bước biên dịch và chạy:

```bash
javac -d out src/OrderService.java      # cần JDK; sinh out/OrderService.class
java -cp out OrderService               # chạy trên JRE/JDK với classpath "out"
java Hello.java                         # Java 11+: biên dịch trong RAM rồi chạy (cần JDK)

java -version                           # phiên bản JVM đang chạy
javac -version                          # lỗi "command not found" nếu máy chỉ có JRE
javap -v target/classes/com/shopnow/OrderService.class | grep major
#   major version: 65                   # 65 = Java 21 -> server cần JVM >= 21
```

Để lỗi *"máy tôi build được nhưng staging chết"* không lặp lại, hãy khoá phiên bản đích ngay trong cấu hình build và khớp cả 3 nơi (**build file**, **Dockerfile**, **CI**):

```xml
<!-- pom.xml: ưu tiên release thay vì source/target -->
<properties>
    <maven.compiler.release>21</maven.compiler.release>
</properties>
```

Vì sao chọn `release` thay vì cặp `source`/`target` cũ? Cặp `source`/`target` chỉ kiểm tra cú pháp và ghi major version, vẫn cho phép bạn vô tình gọi API thư viện chuẩn mới chỉ tồn tại trên JDK máy build rồi nổ `NoSuchMethodError` trên server. Ngược lại, `release` kiểm tra cả **thư viện chuẩn đúng phiên bản đích** ngay lúc biên dịch.

Với Gradle, khai báo **toolchain** giúp cả đội luôn build bằng đúng JDK 21 bất kể JDK mặc định trên máy cá nhân là bản nào:

```text
// build.gradle.kts
java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}
```

Nếu dùng Maven và muốn chặn build ngay khi máy chạy sai JDK, kết hợp thêm `maven-enforcer-plugin` (`requireJavaVersion`) hoặc Maven Toolchains. Trên máy cá nhân, dùng **SDKMAN!** kèm file `.sdkmanrc` trong repo (`sdk env`) để cả team đổi JDK chỉ bằng một lệnh.

### 3.2 Multi-stage Docker: build bằng JDK, chạy bằng JRE và `jlink`

Giải quyết bài toán image 500 MB ở Mục 1.1 bằng **multi-stage Dockerfile** — build trong stage có JDK + Maven, chỉ copy file `.jar` sang stage runtime chỉ có JRE:

```text
# Stage 1: build bằng JDK đầy đủ
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -q dependency:go-offline
COPY src ./src
RUN mvn -q package -DskipTests

# Stage 2: runtime production gọn nhẹ bằng JRE
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/order-service.jar app.jar
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Image cuối không chứa mã nguồn, Maven hay `javac`, vừa nhẹ hơn đáng kể vừa giảm bề mặt tấn công. Lưu ý là image `-jre` không có sẵn `jcmd`/`jstack`, nên cần chuẩn bị phương án ephemeral debug container hoặc dùng image có công cụ chẩn đoán khi cần (xem [Chẩn đoán JVM trên production](jvm-production-diagnostics)).

Nếu cần thu gọn thêm vài chục MB nữa, bạn có thể dùng `jdeps` tìm các module thực sự dùng rồi ghép runtime riêng bằng `jlink`:

```bash
# Bước 1: tìm danh sách module mà fat JAR cần
jdeps --ignore-missing-deps --multi-release 21 --print-module-deps \
      --class-path 'target/lib/*' target/order-service.jar
# java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported

# Bước 2: ghép custom runtime (cân nhắc thêm jdk.jcmd,jdk.jfr để chẩn đoán)
jlink --add-modules java.base,java.logging,java.naming,java.net.http,java.sql,jdk.unsupported,jdk.jcmd \
      --strip-debug --no-header-files --no-man-pages --compress zip-6 \
      --output build/jre
```

Cẩn thận một điểm khi dùng `jlink`: `jdeps` chỉ quét tham chiếu tĩnh, dễ bỏ sót module nạp qua reflection của Spring, Hibernate hay JDBC driver. Bắt buộc phải chạy toàn bộ integration test **trên chính thư mục `build/jre` vừa ghép** trước khi đẩy lên production.

### 3.3 Kiểm chứng JIT warm-up và theo dõi Code Cache

Bạn có thể tận mắt kiểm chứng tiered compilation bằng cờ `-XX:+PrintCompilation` (ví dụ chạy một vòng lặp gọi `lineTotal` vài chục nghìn lần):

```bash
java -XX:+PrintCompilation -cp out PriceBenchmark | grep lineTotal
```

Kết quả minh hoạ:

```text
  112   45   3   PriceBenchmark::lineTotal (5 bytes)
  118   61   4   PriceBenchmark::lineTotal (5 bytes)
  119   45   3   PriceBenchmark::lineTotal (5 bytes) made not entrant
```

Đọc từ trái sang phải: ở mili giây `112`, C1 sinh bản mã máy #45 (tầng `3`); ở mili giây `118`, C2 sinh bản tối ưu #61 (tầng `4`); tới mili giây `119`, bản #45 bị đánh dấu `made not entrant` (không nhận lời gọi mới nữa) vì bản C2 đã thay thế. Nếu bạn thấy một bản **tầng `4`** bị `made not entrant`, đó thường là dấu hiệu **deoptimization**.

Vì tồn tại warm-up, **không bao giờ benchmark bằng `System.nanoTime()` cho vài lần chạy đầu tiên** (bạn đang đo interpreter). Hãy dùng **JMH (Java Microbenchmark Harness)** để tự động warm-up, lặp phép đo và tránh JIT xoá dead code. Trên server đang chạy, kiểm tra sức chứa Code Cache bằng `jcmd <pid> Compiler.codecache` và tăng ngưỡng qua `-XX:ReservedCodeCacheSize` nếu thấy gần chạm trần 240 MB.

## 4. Bẫy thường gặp và sự cố

### 4.1 `UnsupportedClassVersionError` khi build và deploy lệch phiên bản

- **Triệu chứng:** Ứng dụng không thể khởi động trên staging/production, log báo `has been compiled by a more recent version of the Java Runtime (class file version 65.0), this version of the Java Runtime only recognizes class file versions up to 61.0`.
- **Nguyên nhân:** File `.jar` được biên dịch cho Java 21 (major version `65`) nhưng môi trường chạy đang dùng JVM 17 (tối đa `61`).
- **Cách phát hiện:** Đối chiếu `java -version` trên server với `javap -v <Class>.class | grep major` trong file `.jar`.
- **Cách sửa:** Nâng JVM trên server/Dockerfile lên bản khớp, hoặc đặt `<maven.compiler.release>17</maven.compiler.release>` rồi build lại.

### 4.2 `JAVA_HOME`, `PATH` và IDE trỏ tới các JDK khác nhau

- **Triệu chứng:** Gõ `java -version` ra Java 21 nhưng `mvn test` báo lỗi cú pháp vì đang chạy Java 17; hoặc code xanh trong IntelliJ nhưng đỏ trên terminal.
- **Nguyên nhân:** Hệ điều hành tìm lệnh `java` theo `PATH`, Maven chọn JDK theo `JAVA_HOME`, còn IDE lại dùng Project SDK cấu hình riêng.
- **Cách phát hiện:** Chạy `mvn -v` để xem chính xác đường dẫn JDK mà Maven sử dụng, so với `which java` / `where java`.
- **Cách sửa:** Đồng bộ `JAVA_HOME` và `PATH`, dùng Gradle toolchain hoặc `maven-enforcer-plugin` để ép đúng phiên bản, và chuẩn hoá trên máy dev bằng SDKMAN! (`.sdkmanrc`).

### 4.3 Thiếu class lúc chạy dù biên dịch thành công (`NoClassDefFoundError`)

- **Triệu chứng:** Build xanh hoàn toàn, service khởi động bình thường nhưng vài giờ sau nổ `NoClassDefFoundError` hoặc `ClassNotFoundException` ở một endpoint ít người dùng.
- **Nguyên nhân:** Classpath lúc chạy thiếu thư viện có mặt lúc biên dịch (ví dụ khai báo scope `provided` sai hoặc đóng gói thiếu JAR), hoặc khối `static` của class đó đã ném `ExceptionInInitializerError` ở lần nạp đầu tiên.
- **Cách phát hiện:** Kiểm tra nội dung JAR bằng `jar tf app.jar | grep <ClassName>`, và lội ngược log về **lần lỗi đầu tiên** để kiểm tra có `ExceptionInInitializerError` trước đó không.
- **Cách sửa:** Đảm bảo Spring Boot đóng gói đúng fat JAR (đúng scope dependency) và sửa nguyên nhân gốc trong khối `static` nếu có.

### 4.4 Dùng image JDK nặng trên production hoặc bỏ quên công cụ chẩn đoán

- **Triệu chứng:** Image Docker của mỗi microservice nặng 450–600 MB làm deploy/autoscale chậm; hoặc ngược lại, khi chuyển sang JRE/custom `jlink` rồi xảy ra sự cố treo thread thì vào pod không có `jcmd`/`jstack` để lấy dump.
- **Nguyên nhân:** Dùng thẳng base image `-jdk` cho stage chạy cuối, hoặc cắt gọn sang `-jre`/`jlink` mà không có kế hoạch debug.
- **Cách phát hiện:** Kiểm tra `FROM` cuối cùng trong `Dockerfile` và thử chạy kịch bản lấy thread dump trên staging.
- **Cách sửa:** Áp dụng multi-stage build (JDK build, JRE chạy), đồng thời chuẩn bị ephemeral debug container hoặc giữ module `jdk.jcmd`/`jdk.jfr` nếu dùng `jlink`.

:::pitfall Đừng để `maven.compiler.source/target` lọt qua review
Dùng `source=17` / `target=17` trên máy cài JDK 21 không chặn được việc bạn gọi method mới của JDK 21 (như `SequencedCollection.getFirst()`). Build vẫn xanh, nhưng lên server Java 17 sẽ văng `NoSuchMethodError`. Luôn thay bằng `<maven.compiler.release>17</maven.compiler.release>`.
:::

## 5. Trade-off, so sánh và khi nào không dùng

Không phải bài toán nào cũng phù hợp với mô hình **bytecode + JVM có JIT**:

| Mô hình thực thi | Khởi động | RAM tiêu thụ | Hiệu năng chạy lâu | Điểm yếu chính | Phù hợp khi |
|---|---|---|---|---|---|
| **Mã máy trực tiếp** (C, C++, Go) | Rất nhanh | Thấp | Cao, ổn định | Phải build riêng theo OS/CPU | CLI, proxy hệ thống, tool gọn nhẹ |
| **Thông dịch thuần** (CPython) | Nhanh | Trung bình | Thấp hơn đáng kể | Tốn CPU khi tính toán nặng | Script tự động hoá, glue code |
| **Bytecode + JVM + JIT** | Vài giây (có warm-up) | Cao hơn native | **Rất cao** nhờ C2 tối ưu động | Khởi động chậm, tốn RAM cho JVM | **Mặc định cho backend service chạy lâu** |
| **GraalVM Native Image** | Vài chục ms | Thấp | Tốt (đỉnh thường kém JIT nhẹ) | Build lâu, phải khai báo reflection | Serverless, CLI, workload scale-to-zero |

*(Các mốc thời gian khởi động mang tính minh hoạ quy mô, giá trị thực tế phụ thuộc kích thước ứng dụng.)*

**Chọn bản phân phối JDK và phiên bản cho production:** luôn ưu tiên bản **LTS** và cập nhật bản vá định kỳ (`21.0.x`). Spring Boot 3 yêu cầu tối thiểu Java 17; dự án mới nên chọn **Java 21** hoặc **25**.

| Bản phân phối | Ghi chú lựa chọn |
|---|---|
| **Eclipse Temurin** | Miễn phí, chuẩn cộng đồng, image Docker phổ biến nhất |
| **Amazon Corretto** | Miễn phí, AWS phát hành & hỗ trợ dài hạn, hợp hệ thống trên AWS |
| **Oracle JDK** | Kiểm tra kỹ điều khoản bản quyền trước khi dùng production |
| **GraalVM** | Chọn khi cần biên dịch AOT sang Native Image |

**Khi nào KHÔNG dùng JVM truyền thống:**
- **Hàm Serverless (AWS Lambda)** cần cold start vài chục mili giây rồi tắt ngay: chương trình chết trước khi JIT kịp làm nóng → cân nhắc GraalVM Native Image hoặc Go/Node.
- **Công cụ CLI chạy một lần rồi thoát:** phần lớn thời gian người dùng chờ là thời gian khởi động JVM thay vì công việc thật.

```text
Backend service chạy liên tục (Spring Boot)? -> JVM + JIT (LTS 21/25)
Serverless / CLI cần cold start < 100ms?     -> GraalVM Native Image
Docker build & chạy chung 1 stage?           -> Multi-stage JDK -> JRE
Cần cắt thêm 30-50 MB sau JRE?               -> jdeps + jlink (+ test)
```

## 6. Checklist áp dụng và Review PR

- **Build file đã dùng `release` / Gradle toolchain chưa?** Tránh cặp `source`/`target` cũ dễ lọt API của JDK mới hơn.
- **Phiên bản Java ở `pom.xml`/`build.gradle`, `Dockerfile` và CI pipeline có khớp nhau không?** Chênh lệch một phiên bản là đủ nổ `UnsupportedClassVersionError`.
- **`Dockerfile` đã tách multi-stage (JDK build, JRE runtime) chưa?** Không đẩy `javac` và mã nguồn vào image production.
- **Service chạy trên Kubernetes có bị bóp CPU limit quá chặt lúc khởi động không?** Quá ít CPU làm thread biên dịch JIT tranh tài nguyên, kéo dài warm-up và tăng p99 sau mỗi lần deploy.
- **Nếu dùng `jlink` để cắt module, bộ integration test đã chạy trực tiếp trên custom runtime đó chưa?** Tránh lỗi `NoClassDefFoundError` muộn do reflection.

## 7. Góc phỏng vấn

:::interview "JDK, JRE và JVM khác nhau thế nào? Vì sao Java 'viết một lần, chạy mọi nơi'?"
Trả lời đi từ lõi ra ngoài rồi nối thẳng vào thực tế deploy:

1. **JVM** là máy ảo thực thi **bytecode** (lệnh trung gian trong `.class`) trên CPU thật.
2. **JRE** = JVM + thư viện chuẩn (`java.base`, `java.sql`...), đủ để **chạy** ứng dụng.
3. **JDK** = JRE + công cụ phát triển (`javac`, `jar`, `javap`, `jcmd`, `jlink`), đủ để **build và chẩn đoán**.
4. **Viết một lần, chạy mọi nơi:** `javac` sinh ra cùng một bytecode trung lập nền tảng; mỗi hệ điều hành/CPU (Linux x64, macOS ARM...) cài một bản JVM riêng để dịch bytecode đó sang mã máy tương ứng. Trong thực tế: CI/laptop dùng JDK để build, container production dùng JRE (hoặc `jlink`) để gọn nhẹ.

**Follow-up hay gặp:**
- *"JIT là gì? Vì sao service Java thường chậm hơn trong vài phút đầu sau khi deploy?"* → Lúc mới khởi động, bytecode chạy qua **interpreter** nên chậm. Khi method được gọi đủ nhiều, **JIT** (C1 rồi C2) biên dịch nóng sang mã máy tối ưu (kèm inline) trên thread nền và lưu vào Code Cache. Quãng thời gian trước khi C2 tối ưu xong gọi là **warm-up**, nên nhiều hệ thống có bước làm nóng hoặc đổ traffic tăng dần.
- *"Bytecode biên dịch bằng JDK 21 có chạy trên JVM 17 được không? Sửa thế nào?"* → Không, JVM sẽ báo `UnsupportedClassVersionError` vì class file mang major version `65` (Java 21) lớn hơn mức tối đa `61` mà JVM 17 hiểu. Cần nâng JVM lên 21 hoặc cố định `<maven.compiler.release>17</maven.compiler.release>` rồi build lại.
- *"Khi nào nên cân nhắc GraalVM Native Image thay vì JVM?"* → Khi chạy serverless, CLI hoặc dịch vụ scale-to-zero cần khởi động vài chục mili giây và tốn ít RAM; đánh đổi là thời gian build lâu, phải khai báo metadata cho reflection và hiệu năng đỉnh khi chạy dài thường không linh hoạt bằng JIT.

**Bị trừ điểm:** nói "Java là ngôn ngữ thông dịch thuần tuý" (bỏ qua JIT), đảo ngược quan hệ bao hàm JDK/JRE/JVM, hoặc coi JVM là một thư viện.
:::

## Key takeaways

- JVM chạy bytecode; JRE = JVM + thư viện chuẩn (để chạy); JDK = JRE + công cụ như `javac`, `jar`, `jcmd` (để build và debug).
- Java chạy đa nền tảng vì bytecode trung lập, còn JVM được build riêng cho từng OS và CPU.
- `javac` sinh bytecode lúc biên dịch; JVM nạp lười, thông dịch trước rồi JIT (C1/C2) biên dịch mã nóng sang mã máy, tạo giai đoạn warm-up.
- Class file mang major version (Java 17 = 61, Java 21 = 65); khoá phiên bản bằng `maven.compiler.release` hoặc Gradle toolchain.
- Dùng bản LTS (17, 21, 25), tách multi-stage Docker (JDK build, JRE chạy) và chỉ dùng Native Image khi cần khởi động cực nhanh.
