---
id: art-docker-java-images
slug: docker-java-images
title: "Đóng gói Spring Boot vào container: multi-stage, layered jar, JVM và cgroup"
summary: "Dockerfile tốt cho Spring Boot: multi-stage, tách layer của jar, Buildpacks và Jib, base image, user không phải root, quét lỗ hổng; JVM đọc giới hạn cgroup, MaxRAMPercentage, CPU, bộ nhớ ngoài heap và OOMKilled."
topic: devops
subtopic: "Core"
level: intermediate
readTimeMin: 25
tags: [docker, spring-boot, jvm, container-memory, layered-jar, buildpacks, distroless]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-10, q-devops-11]
relatedArticles: [docker-fundamentals, kubernetes-config-probes-resources, cicd-pipeline, kubernetes-security, kubernetes-production-incidents]
---

Đóng một ứng dụng Spring Boot vào container chỉ cần ba dòng Dockerfile, và chính vì dễ như vậy mà nhiều đội chạy production với image 900 MB chạy bằng root, mỗi lần sửa một dòng code phải đẩy lại toàn bộ 120 MB phụ thuộc, và một JVM tưởng mình có 64 GB RAM trong khi container chỉ được 1 GB. Hai nửa của bài toán, **dựng image tốt** và **cấu hình JVM đúng cho container**, quyết định thời gian build, chi phí lưu trữ, bề mặt tấn công, và phần lớn các vụ Pod bị OOMKilled bí ẩn. Bài này đi qua cả hai với các service của ShopNow.

## 1. Tổng quan: đóng gói Java cho container là gì và tại sao cần làm kỹ

Mục này trả lời: image Java "tốt" có những đặc điểm gì, và vì sao JVM cần được cấu hình riêng khi chạy trong container.

### 1.1 Vấn đề cần giải quyết

Hiện trạng image của **ShopNow** khi bắt đầu chuẩn hoá:

- `order-service` image 870 MB (base JDK đầy đủ, Maven, mã nguồn, thư mục `target/` cũ).
- Mỗi lần deploy đẩy 140 MB lên registry dù chỉ sửa một lớp Java; deploy chậm, registry tốn chỗ.
- Mọi container chạy bằng root.
- `inventory-service` bị Kubernetes báo **OOMKilled** vài lần mỗi ngày, trong khi dashboard heap chỉ dùng 60%.
- `search-api` giới hạn 1 CPU bị GC dừng lâu bất thường; điều tra thấy JVM đang dùng Serial GC.

### 1.2 Đóng gói Java cho container là gì

Hai việc:

1. **Dựng image**: từ mã nguồn tạo image chứa runtime (JRE) và ứng dụng, sao cho: nhỏ, ít thành phần thừa, chạy user không phải root, tách layer để thay đổi code chỉ đẩy phần nhỏ, dựng lại được (reproducible), quét được lỗ hổng.
2. **Cấu hình JVM cho container**: JVM phải biết **giới hạn bộ nhớ và CPU của container** (không phải của máy chủ) để chọn kích thước heap, số luồng GC, thuật toán GC; và tổng bộ nhớ của **cả process** (heap cộng phần ngoài heap) phải nằm dưới giới hạn.

Hình dung chuyển nhà bằng container hàng. Đóng gói tốt là chỉ mang đồ cần dùng, xếp đồ ít thay đổi (tủ, giường) vào cuối thùng, đồ hay thay (quần áo theo mùa) ở ngoài cùng để lần sau chỉ thay phần đó. Cấu hình JVM là nói cho người dọn đồ biết **kích thước thật** của căn hộ mới: nếu họ tưởng căn hộ rộng như kho, họ sẽ bày đồ tràn ra ngoài và bị chủ nhà (kernel) đuổi.

### 1.3 Dùng để làm gì

- Image nhỏ: kéo nhanh khi Pod mới khởi động (autoscale, node mới), ít tốn registry.
- Layer tách đúng: deploy chỉ đẩy và kéo vài trăm KB tới vài MB.
- Ít thành phần: ít lỗ hổng phải vá, ít công cụ cho kẻ tấn công.
- JVM đúng kích thước: không OOMKilled, GC phù hợp, không lãng phí bộ nhớ.

### 1.4 Khi nào cần làm kỹ

Ngay khi ứng dụng chạy production trong container. Mức tối thiểu (multi-stage, JRE, non-root, `MaxRAMPercentage`) gần như không tốn công; các bước nâng cao (distroless, CDS, native image) đáng làm khi số service lớn hoặc thời gian khởi động quan trọng (autoscale nhanh, serverless).

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Docker cơ bản](docker-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: multi-stage build; layered jar; Buildpacks và Jib; chọn base image; JVM nhận giới hạn container; heap và `MaxRAMPercentage`; bộ nhớ ngoài heap; CPU và lựa chọn GC; khởi động nhanh hơn.
- **Mục 4**: Dockerfile chuẩn của ShopNow, Buildpacks, cấu hình JVM theo kích thước Pod, đo bộ nhớ native, quét lỗ hổng, so sánh kích thước, CDS.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Multi-stage build** | Nhiều `FROM` trong một Dockerfile; image cuối chỉ lấy kết quả cần | Giai đoạn build có Maven, giai đoạn chạy chỉ có JRE |
| **Layered jar** | Tách jar Spring Boot thành các lớp theo tần suất thay đổi | `dependencies`, `application` |
| **Buildpacks** | Dựng image từ mã nguồn không cần Dockerfile | `spring-boot:build-image` |
| **Jib** | Plugin Maven/Gradle dựng image Java không cần Docker daemon | `jib-maven-plugin` |
| **Distroless** | Base image chỉ có runtime, không shell, không trình quản lý gói | `gcr.io/distroless/java21-debian12` |
| **Container support** | JVM đọc giới hạn cgroup | Bật mặc định từ JDK 10 (và 8u191) |
| **`MaxRAMPercentage`** | Heap tối đa theo phần trăm bộ nhớ container | Mặc định 25 |
| **Bộ nhớ ngoài heap** | Metaspace, code cache, stack luồng, direct buffer, GC | Có thể vài trăm MB |
| **NMT** | Native Memory Tracking của JVM | `jcmd 1 VM.native_memory summary` |
| **CDS** | Class Data Sharing: lưu sẵn class đã nạp để khởi động nhanh | Archive trong image |

**Mô hình tư duy:** giới hạn bộ nhớ của container áp lên **toàn bộ process JVM**, không chỉ heap. Bộ nhớ thật = heap + metaspace + code cache + stack của mọi luồng + direct buffer + cấu trúc GC + bộ nhớ của thư viện native. Đặt heap bằng 100% giới hạn là chắc chắn bị giết; câu hỏi đúng là "phần ngoài heap của ứng dụng này cần bao nhiêu, và heap được phần còn lại".

## 3. Cơ chế hoạt động

Mục này đi từ cách dựng image hiệu quả tới cách JVM tính kích thước của chính nó khi chạy trong container.

### 3.1 Multi-stage build

```flow
title: Multi-stage build: giai đoạn build Maven, tách layer, giai đoạn chạy chỉ có JRE
actors: Giai đoạn build (JDK + Maven), Giai đoạn extract, Image cuối (JRE), Registry
Giai đoạn build (JDK + Maven) -> Giai đoạn build (JDK + Maven): COPY pom.xml, tải phụ thuộc (layer cache theo pom.xml) | Sửa code không tải lại 120 MB phụ thuộc.
Giai đoạn build (JDK + Maven) -> Giai đoạn build (JDK + Maven): COPY src, mvn package: app.jar
Giai đoạn build (JDK + Maven) -> Giai đoạn extract: chép app.jar
Giai đoạn extract -> Giai đoạn extract: java -Djarmode=tools -jar app.jar extract --layers: tách thành dependencies, spring-boot-loader, snapshot-dependencies, application
Giai đoạn extract -> Image cuối (JRE): COPY từng thư mục layer theo thứ tự ít đổi tới hay đổi
Image cuối (JRE) -> Image cuối (JRE): USER không phải root, ENTRYPOINT exec form | Không có JDK, Maven, mã nguồn trong image cuối.
Image cuối (JRE) -> Registry: push: chỉ layer application (vài trăm KB) là mới | Các layer khác đã có trên registry.
note Registry: node kéo image cũng chỉ tải layer application mới: Pod mới khởi động nhanh hơn
```

Lợi ích của multi-stage:

1. Image cuối không chứa JDK, Maven, mã nguồn, file `.m2`: nhỏ hơn và ít thứ để tấn công.
2. Mỗi giai đoạn có cache riêng.
3. Build lặp lại được trên mọi máy có Docker, không phụ thuộc Java cài trên máy build.

### 3.2 Layered jar của Spring Boot

Fat jar của Spring Boot chứa mọi phụ thuộc bên trong. Nếu chép nguyên jar vào image, sửa một dòng code là cả jar (80–150 MB) thành layer mới. Spring Boot tách jar thành các lớp:

| Layer | Nội dung | Tần suất thay đổi |
|---|---|---|
| `dependencies` | Thư viện có phiên bản phát hành | Hiếm (khi nâng phụ thuộc) |
| `spring-boot-loader` | Bộ nạp của Spring Boot | Hiếm |
| `snapshot-dependencies` | Phụ thuộc phiên bản SNAPSHOT | Thỉnh thoảng |
| `application` | Code và tài nguyên của ứng dụng | Mỗi lần build |

Cách tách: từ Spring Boot 3.3 dùng `java -Djarmode=tools -jar app.jar extract --layers --launcher` (phiên bản trước dùng `-Djarmode=layertools ... extract`). Mỗi thư mục được `COPY` thành một layer Docker, theo thứ tự từ ít đổi tới hay đổi.

Hệ quả thực tế: ở ShopNow, lượng dữ liệu đẩy mỗi lần deploy giảm từ khoảng 140 MB xuống dưới 1 MB; Pod mới trên node đã có các layer cũ khởi động nhanh hơn vài giây.

### 3.3 Buildpacks và Jib

Hai cách dựng image không cần viết Dockerfile:

- **Cloud Native Buildpacks** (`./mvnw spring-boot:build-image`, dùng Paketo buildpacks): tự chọn JRE, tách layer, đặt user không phải root, và thêm **memory calculator** tính các tham số bộ nhớ JVM (heap, metaspace, stack) dựa trên giới hạn container lúc khởi động. Cần Docker daemon (hoặc nền tảng hỗ trợ).
- **Jib** (`jib-maven-plugin`): dựng và đẩy image trực tiếp từ Maven, **không cần Docker daemon**, tự tách phụ thuộc, tài nguyên, class thành layer; hợp với CI không có Docker.

Dockerfile tự viết cho quyền kiểm soát cao nhất (base image, công cụ, tham số); Buildpacks và Jib cho sự nhất quán giữa nhiều service mà không phải duy trì nhiều Dockerfile.

### 3.4 Chọn base image

| Base image | Kích thước (xấp xỉ) | Có shell | Ghi chú |
|---|---|---|---|
| JDK đầy đủ (`eclipse-temurin:21-jdk`) | 400+ MB | Có | Chỉ cho giai đoạn build |
| JRE (`eclipse-temurin:21-jre`) | ~200 MB | Có | Lựa chọn mặc định hợp lý |
| JRE trên Alpine | Nhỏ hơn | Có (busybox) | musl libc: khác glibc ở DNS và bộ nhớ; kiểm tra kỹ |
| Distroless Java | ~200 MB, ít gói | **Không** | Ít lỗ hổng, debug bằng container công cụ |
| JRE tuỳ biến bằng `jlink` | Có thể dưới 100 MB | Tuỳ | Chỉ chứa module Java cần dùng; tốn công duy trì |

Tiêu chí của ShopNow: bản JRE chính thức có vá bảo mật đều đặn, dựa trên glibc, tag ghim theo phiên bản cụ thể (`21.0.5_11-jre`) và cập nhật qua công cụ tự động (Renovate, Dependabot) thay vì `latest`.

### 3.5 JVM nhận giới hạn container

Khi JVM khởi động trong container:

```flow
title: JVM khởi động trong container: đọc cgroup để tính heap, số CPU, chọn GC
actors: Kubernetes, Kernel cgroup, JVM, Ứng dụng
Kubernetes -> Kernel cgroup: Pod limits: memory 1Gi, cpu 1 | Ghi vào memory.max và cpu.max của cgroup container.
JVM -> Kernel cgroup: đọc memory.max = 1 GiB, cpu.max = 100000/100000 | Container support bật mặc định từ JDK 10.
JVM -> JVM: active processors = 1 (từ quota CPU, không phải 64 nhân của máy chủ)
JVM -> JVM: máy "nhỏ" (dưới 2 CPU hoặc dưới khoảng 1792 MB): chọn Serial GC thay cho G1 | Một luồng GC, dừng lâu hơn với heap lớn.
JVM -> JVM: heap tối đa = 25% × 1 GiB = 256 MiB (MaxRAMPercentage mặc định) | Thường quá nhỏ cho Spring Boot.
JVM -> Ứng dụng: khởi động; ForkJoinPool, Tomcat tính số luồng theo 1 CPU
note JVM: sửa: -XX:MaxRAMPercentage=70, cân nhắc 2 CPU hoặc chỉ định GC tường minh (-XX:+UseG1GC)
```

Chi tiết:

1. **Container support** (`-XX:+UseContainerSupport`) bật mặc định từ JDK 10 (backport vào 8u191); hỗ trợ cgroup v2 có từ JDK 15 và được backport vào 11.0.16, 8u372. JDK cũ hơn trên cgroup v2 sẽ **không thấy** giới hạn và tưởng có cả máy.
2. **Số CPU**: tính từ quota CPU (`cpu.max`); `-XX:ActiveProcessorCount=N` ghi đè.
3. **Chọn GC**: JVM coi máy là "server-class" khi có ít nhất 2 CPU và khoảng 1792 MB bộ nhớ; nếu không, chọn **Serial GC**. Pod giới hạn 1 CPU vì vậy âm thầm chạy Serial GC.
4. **Heap mặc định**: tối đa 25% bộ nhớ thấy được, khởi tạo khoảng 1,6%.

### 3.6 Heap và `MaxRAMPercentage`

Dùng tỉ lệ thay vì số cố định để cùng image chạy được ở Pod 1 GiB và 4 GiB:

- `-XX:MaxRAMPercentage=70` (hoặc 60–75): heap tối đa theo giới hạn container.
- `-XX:InitialRAMPercentage`: heap khởi tạo; đặt bằng max (cùng với `-XX:+AlwaysPreTouch` nếu cần) tránh heap co giãn, đổi lại tốn bộ nhớ ngay từ đầu.
- `-Xmx` cố định ghi đè tỉ lệ; dùng khi muốn kiểm soát tuyệt đối, nhưng phải đổi khi đổi kích thước Pod.

Không đặt 90–100%: phần ngoài heap không còn chỗ (mục 3.7).

### 3.7 Bộ nhớ ngoài heap

Bộ nhớ thật của một service Spring Boot điển hình (heap 700 MB):

| Thành phần | Kích thước điển hình | Tham số |
|---|---|---|
| Heap | 700 MB | `MaxRAMPercentage`, `Xmx` |
| Metaspace (class đã nạp) | 100–200 MB | `MaxMetaspaceSize` |
| Code cache (mã JIT) | 50–240 MB | `ReservedCodeCacheSize` (mặc định 240 MB) |
| Stack luồng | 1 MB × số luồng (200 luồng Tomcat = 200 MB dự trữ) | `-Xss` |
| Direct buffer (Netty, NIO) | Tới bằng heap max nếu không giới hạn | `MaxDirectMemorySize` |
| GC và JVM nội bộ | Vài chục tới hàng trăm MB | Theo GC |
| Thư viện native, malloc arena của glibc | Biến thiên | `MALLOC_ARENA_MAX` |

Tổng có thể vượt heap vài trăm MB. Kernel đếm **RSS** của cả process; vượt `memory.max` thì OOM kill (exit 137), JVM không có cơ hội ném `OutOfMemoryError`.

Phân biệt hai loại lỗi:

- `java.lang.OutOfMemoryError: Java heap space`: heap đầy; JVM ném lỗi, ứng dụng có thể log, heap dump được.
- **OOMKilled** (exit 137): cả process vượt giới hạn container; bị giết không báo trước, không có log từ JVM.

Hệ quả thực tế: sự cố `inventory-service` ở mục 1.1 (heap 60% mà vẫn OOMKilled) là bộ nhớ ngoài heap; đo bằng NMT (mục 4.4).

### 3.8 CPU và lựa chọn GC

- **Giới hạn CPU thấp** ảnh hưởng nhiều hơn tưởng tượng: ít luồng GC, ít luồng JIT, `ForkJoinPool.commonPool` nhỏ, có thể bị Serial GC.
- **CPU throttling**: khởi động Spring Boot dùng nhiều CPU (nạp class, JIT); với limit 0,5 CPU, khởi động có thể chậm gấp nhiều lần và vượt thời gian của probe (bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources)).
- Chọn GC tường minh khi có lý do: `-XX:+UseG1GC` (mặc định cho máy server-class, cân bằng), `-XX:+UseZGC` (độ trễ dừng rất thấp, JDK 21 có ZGC thế hệ `-XX:+ZGenerational`), `-XX:+UseSerialGC` (Pod rất nhỏ, ít bộ nhớ).

### 3.9 Khởi động nhanh hơn

Ba mức, từ ít tới nhiều công sức:

1. **Giảm việc lúc khởi động**: ít bean, lazy init có chọn lọc, không quét classpath rộng (bài [Spring Boot production](spring-boot-production)).
2. **CDS / AppCDS**: chạy ứng dụng một lần (training run) để lưu archive các class đã nạp, rồi dùng archive đó ở các lần khởi động sau; Spring Boot 3.3+ hỗ trợ cách làm này, giảm thời gian khởi động đáng kể. Project Leyden ở các JDK mới mở rộng ý tưởng (AOT cache).
3. **Native image** (GraalVM): biên dịch trước thành file thực thi, khởi động trong vài chục mili giây, bộ nhớ thấp; đổi lại thời gian build dài, hạn chế với reflection, và thông lượng lúc chạy lâu có thể thấp hơn JIT.

## 4. Sử dụng trong thực tế

### 4.1 Dockerfile chuẩn của ShopNow

```dockerfile
# syntax=docker/dockerfile:1
FROM eclipse-temurin:21.0.5_11-jdk AS build
WORKDIR /src
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q package -DskipTests \
 && cp target/*.jar app.jar \
 && java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21.0.5_11-jre
WORKDIR /app
RUN groupadd --system --gid 1001 app && useradd --system --uid 1001 --gid app app
COPY --from=build /src/extracted/dependencies/ ./
COPY --from=build /src/extracted/spring-boot-loader/ ./
COPY --from=build /src/extracted/snapshot-dependencies/ ./
COPY --from=build /src/extracted/application/ ./
USER 1001:1001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
```

Từng quyết định:

- Base image ghim phiên bản cụ thể; công cụ cập nhật phụ thuộc mở PR khi có bản vá.
- `RUN --mount=type=cache`: cache `.m2` của BuildKit giữa các lần build, kể cả khi `pom.xml` đổi chỉ tải phần mới.
- Tách layer, `COPY` từ ít đổi tới hay đổi.
- `USER 1001:1001` theo số: Kubernetes kiểm tra `runAsNonRoot` dễ hơn với UID số.
- `JAVA_TOOL_OPTIONS`: JVM tự đọc biến này; Kubernetes có thể ghi đè theo môi trường mà không đổi image.
- `-XX:+ExitOnOutOfMemoryError`: heap đầy thì JVM thoát ngay để được khởi động lại sạch, thay vì chạy tiếp ở trạng thái hỏng.
- `ENTRYPOINT` exec form gọi `JarLauncher` trên thư mục đã tách (lớp launcher ở package `org.springframework.boot.loader.launch` từ Spring Boot 3.2).

Kiểm chứng: `docker history order-service:sha-3f2a1c4` thấy layer `application` chỉ vài trăm KB; `docker run --rm order-service:... id` in `uid=1001`.

### 4.2 Buildpacks khi không muốn duy trì Dockerfile

```bash
./mvnw spring-boot:build-image \
  -Dspring-boot.build-image.imageName=registry.shopnow.internal/report-service:sha-3f2a1c4
```

Cấu hình trong `pom.xml` cho JRE 21 và tham số bộ nhớ:

```xml
<plugin>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-maven-plugin</artifactId>
  <configuration>
    <image>
      <env>
        <BP_JVM_VERSION>21</BP_JVM_VERSION>
        <BPE_DELIM_JAVA_TOOL_OPTIONS xml:space="preserve"> </BPE_DELIM_JAVA_TOOL_OPTIONS>
        <BPE_APPEND_JAVA_TOOL_OPTIONS>-XX:+ExitOnOutOfMemoryError</BPE_APPEND_JAVA_TOOL_OPTIONS>
      </env>
    </image>
  </configuration>
</plugin>
```

Memory calculator của Paketo đọc giới hạn container lúc khởi động, ước lượng số class để tính metaspace, đặt stack theo số luồng (mặc định 250), rồi gán heap bằng phần còn lại. Với Pod quá nhỏ, nó báo lỗi ngay lúc khởi động thay vì để Pod bị OOMKilled sau vài giờ: một hành vi đáng mong muốn. ShopNow dùng Buildpacks cho các service nội bộ ít yêu cầu đặc biệt, Dockerfile cho service cần tinh chỉnh.

### 4.3 Cấu hình JVM theo kích thước Pod

| Pod | Limit bộ nhớ | Limit CPU | Tham số JVM | Lý do |
|---|---|---|---|---|
| Nhỏ (worker) | 512 Mi | 1 | `MaxRAMPercentage=60`, `UseSerialGC` | Heap ~300 MB; ngoài heap chiếm tỉ lệ lớn |
| Vừa (API) | 1,5 Gi | 2 | `MaxRAMPercentage=70` (G1 tự chọn) | Cân bằng |
| Lớn (search-api) | 4 Gi | 4 | `MaxRAMPercentage=75`, `UseZGC -XX:+ZGenerational` | Heap lớn, cần dừng GC ngắn |

Biến môi trường trong Deployment ghi đè mặc định của image:

```yaml
env:
  - name: JAVA_TOOL_OPTIONS
    value: "-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -Xss512k -XX:MaxDirectMemorySize=128m"
```

`-Xss512k` giảm stack mỗi luồng (đủ cho đa số ứng dụng web, kiểm tra không có đệ quy sâu); `MaxDirectMemorySize` chặn direct buffer tăng vô hạn. Với virtual thread (Java 21), số luồng platform ít đi, stack của virtual thread nằm trên heap.

Kiểm chứng trong container đang chạy:

```bash
kubectl exec deploy/order-service -- java -XX:+PrintFlagsFinal -version | grep -E "MaxHeapSize|UseG1GC|UseSerialGC|ActiveProcessorCount"
kubectl exec deploy/order-service -- jcmd 1 VM.flags      # tham số thật của JVM đang chạy (image có JDK)
```

### 4.4 Đo bộ nhớ ngoài heap bằng NMT

Sự cố `inventory-service` (OOMKilled, heap 60%):

```bash
# Bật NMT (tốn thêm vài phần trăm hiệu năng, bật tạm trên staging hoặc một Pod)
JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:NativeMemoryTracking=summary"

kubectl exec inventory-7c9-xk2 -- jcmd 1 VM.native_memory summary
```

Kết quả rút gọn:

```text
Total: reserved=2800MB, committed=1290MB
-                 Java Heap (reserved=1075MB, committed=640MB)
-                     Class (reserved=1060MB, committed=145MB)
-                    Thread (reserved=330MB, committed=330MB)     # 320 luồng × ~1MB
-                      Code (reserved=245MB, committed=60MB)
-                        GC (reserved=90MB, committed=72MB)
-                     Other (reserved=40MB, committed=40MB)
```

Đọc: 320 luồng (thread pool của client HTTP tự tạo không giới hạn, cộng Tomcat 200) tiêu 330 MB ngoài heap; tổng commit gần chạm giới hạn 1,5 Gi khi heap tăng. Sửa: giới hạn pool luồng của client, `-Xss512k`, giảm `MaxRAMPercentage` xuống 65. So `committed` của NMT với `memory.current` của cgroup: chênh lệch lớn là bộ nhớ native ngoài tầm NMT (thư viện native, phân mảnh malloc; với glibc có thể thử `MALLOC_ARENA_MAX=2`).

### 4.5 Quét lỗ hổng và SBOM trong CI

```bash
trivy image --severity HIGH,CRITICAL --exit-code 1 --ignore-unfixed \
  registry.shopnow.internal/order-service:sha-3f2a1c4
syft registry.shopnow.internal/order-service:sha-3f2a1c4 -o spdx-json > sbom.json
```

Điểm quyết định: chặn pipeline với lỗ hổng HIGH/CRITICAL **có bản vá** (`--ignore-unfixed` để không chặn vì lỗi chưa ai sửa được); SBOM lưu kèm artifact để khi có lỗ hổng mới (như Log4Shell) tra được ngay service nào bị ảnh hưởng. Ký image và chính sách chỉ chạy image đã ký ở bài [Bảo mật Kubernetes](kubernetes-security).

### 4.6 So sánh kích thước và thời gian

Số đo của `order-service` ở ShopNow (minh hoạ):

| Cách dựng | Kích thước image | Đẩy mỗi lần deploy | Khởi động |
|---|---|---|---|
| JDK + fat jar, một giai đoạn | 870 MB | ~140 MB | 14 s |
| Multi-stage, JRE, fat jar | 330 MB | ~95 MB | 14 s |
| Multi-stage, JRE, layered | 330 MB | < 1 MB | 13 s |
| Thêm CDS archive | 360 MB | < 1 MB (archive theo app) | 8 s |
| Distroless + layered | 300 MB | < 1 MB | 13 s |

Bước lớn nhất về chi phí vận hành là **layered** (dữ liệu đẩy kéo mỗi lần deploy), không phải giảm vài chục MB base image.

### 4.7 CDS để khởi động nhanh hơn

Thêm vào giai đoạn cuối của Dockerfile (Spring Boot 3.3+, JDK 21):

```dockerfile
# chạy thử một lần để ghi archive class (ứng dụng dừng ngay sau khi context được làm mới)
RUN java -XX:ArchiveClassesAtExit=app.jsa -Dspring.context.exit=onRefresh \
    org.springframework.boot.loader.launch.JarLauncher || true
ENTRYPOINT ["java", "-XX:SharedArchiveFile=app.jsa", "org.springframework.boot.loader.launch.JarLauncher"]
```

Điểm quyết định: lần chạy thử phải dùng **cùng JDK và cùng classpath** với lúc chạy thật; khởi động context trong lúc build không được kết nối database thật (cấu hình để bean phụ thuộc hạ tầng không khởi tạo ở bước này, hoặc dùng profile riêng). Đo bằng thời gian tới log "Started ... in X seconds": ở ShopNow từ 13 giây xuống khoảng 8 giây, giúp autoscale phản ứng nhanh hơn.

### 4.8 Kiểm tra image trong CI trước khi đẩy

Một image dựng được chưa chắc đúng chuẩn. ShopNow thêm bước kiểm tra tự động chạy ngay sau `docker build`, trước khi đẩy lên registry:

```bash
IMAGE=registry.shopnow.internal/order-service:sha-${GITHUB_SHA::7}

# 1. Không chạy bằng root
test "$(docker run --rm --entrypoint id "$IMAGE" -u)" != "0" || { echo "image chạy bằng root"; exit 1; }

# 2. JVM nhận đúng giới hạn: chạy với limit giống Pod thật và in heap tối đa
docker run --rm --memory 1536m --cpus 2 --entrypoint java "$IMAGE" \
  -XX:MaxRAMPercentage=70 -XX:+PrintFlagsFinal -version | grep -E "MaxHeapSize|UseG1GC"

# 3. Ứng dụng khởi động và dừng sạch (profile test, không cần hạ tầng thật)
CID=$(docker run -d -e SPRING_PROFILES_ACTIVE=smoke --memory 1536m "$IMAGE")
timeout 60 sh -c "until docker logs $CID 2>&1 | grep -q 'Started'; do sleep 1; done"
docker stop "$CID" >/dev/null
test "$(docker inspect "$CID" --format '{{.State.ExitCode}}')" != "137" || { echo "không dừng sạch"; exit 1; }
docker rm "$CID" >/dev/null
```

Điểm quyết định:

- Kiểm tra (1) bắt image ai đó lỡ bỏ `USER`; Kubernetes với `runAsNonRoot: true` cũng sẽ từ chối, nhưng phát hiện ở CI rẻ hơn phát hiện lúc deploy.
- Kiểm tra (2) chạy với giới hạn giống Pod: `MaxHeapSize` in ra phải khoảng 70% của 1,5 GiB và `UseG1GC` là true; JDK nào không đọc được cgroup sẽ lộ ở đây.
- Kiểm tra (3) dùng profile `smoke` tắt kết nối database, Kafka (cấu hình riêng cho bước này) để chỉ kiểm tra image khởi động được và nhận SIGTERM đúng: exit code 137 nghĩa là shutdown không hoàn tất trong 10 giây hoặc tín hiệu không tới JVM.
- Toàn bộ bước mất khoảng 30 giây; image không qua thì không được đẩy, nên registry chỉ chứa image đạt chuẩn.

Biến thể: công cụ `container-structure-test` của Google mô tả các kiểm tra (file tồn tại, metadata, lệnh trả kết quả mong đợi) bằng YAML, hợp khi nhiều service dùng chung một bộ quy tắc.

## 5. Bẫy thường gặp và sự cố

### 5.1 OOMKilled dù heap còn trống

- **Triệu chứng:** Pod restart với lý do OOMKilled, exit 137; dashboard heap 60%; không có `OutOfMemoryError` trong log.
- **Nguyên nhân gốc:** bộ nhớ ngoài heap (luồng, direct buffer, metaspace) cộng heap vượt limit.
- **Khắc phục ngay:** tăng limit hoặc giảm `MaxRAMPercentage`.
- **Phòng ngừa:** đo NMT khi định cỡ; giới hạn số luồng và direct memory; cảnh báo khi RSS container gần limit.

### 5.2 JVM không thấy giới hạn container

- **Triệu chứng:** sau khi nâng node lên hệ điều hành dùng cgroup v2, service Java 8 cũ bị OOMKilled liên tục; heap tối đa in ra là 16 GB trên Pod 2 GB.
- **Nguyên nhân gốc:** JDK cũ không đọc cgroup v2, tính heap theo RAM máy chủ.
- **Khắc phục ngay:** đặt `-Xmx` cố định.
- **Phòng ngừa:** JDK đủ mới (8u372+, 11.0.16+, 17+); kiểm tra `MaxHeapSize` thật trong container ở pipeline.

### 5.3 Serial GC âm thầm trên Pod nhỏ

- **Triệu chứng:** p99 của `search-api` tăng đột biến định kỳ; log GC cho thấy dừng 800 ms.
- **Nguyên nhân gốc:** limit 1 CPU làm JVM chọn Serial GC với heap 2 GB.
- **Khắc phục ngay:** `-XX:+UseG1GC` tường minh, hoặc nâng limit CPU lên 2.
- **Phòng ngừa:** in tham số JVM lúc khởi động (`-Xlog:gc*` hoặc `PrintFlagsFinal` trong test), quy chuẩn GC theo cỡ Pod.

### 5.4 Image chứa bí mật và công cụ thừa

- **Triệu chứng:** quét image thấy `settings.xml` có token registry nội bộ và Maven trong image production.
- **Nguyên nhân gốc:** một giai đoạn, `COPY . .`.
- **Khắc phục ngay:** thu hồi token, dựng lại image.
- **Phòng ngừa:** multi-stage, `.dockerignore`, bí mật build qua `--mount=type=secret`, quét bí mật trong CI.

### 5.5 Base image không được cập nhật

- **Triệu chứng:** quét định kỳ báo 40 lỗ hổng HIGH trong image đang chạy production 8 tháng.
- **Nguyên nhân gốc:** base image ghim một lần rồi không ai nâng; image chỉ được dựng lại khi code đổi.
- **Khắc phục ngay:** nâng base image, dựng lại và deploy mọi service.
- **Phòng ngừa:** Renovate/Dependabot cho base image; dựng lại định kỳ (hằng tuần) kể cả khi code không đổi; quét image đang chạy, không chỉ lúc build.

:::pitfall Đặt `-Xmx` bằng đúng limit của container
`-Xmx1g` trong Pod limit 1Gi nghĩa là heap có thể dùng hết giới hạn, và mọi byte ngoài heap (luồng, metaspace, code cache) đẩy process vượt giới hạn: bị OOMKilled ngay khi heap đầy dần. Heap nên khoảng 60–75% limit, phần còn lại cho JVM.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách dựng | Kiểm soát | Công sức duy trì | Cần Docker daemon | Hợp với |
|---|---|---|---|---|
| Dockerfile tự viết | Cao nhất | Mỗi service một file (hoặc dùng chung mẫu) | Có (BuildKit) | Service cần tinh chỉnh |
| Buildpacks | Trung bình | Thấp | Có | Nhiều service giống nhau |
| Jib | Trung bình | Thấp | Không | CI không có Docker |

| Tối ưu khởi động | Lợi ích | Cái giá |
|---|---|---|
| Giảm bean, cấu hình | Vừa phải | Công sức review |
| CDS / AppCDS | Giảm đáng kể | Bước build thêm, archive theo JDK |
| Native image | Khởi động rất nhanh, ít bộ nhớ | Build lâu, hạn chế reflection, thông lượng có thể thấp hơn |

| GC | Hợp với |
|---|---|
| Serial | Pod rất nhỏ, ít CPU, heap nhỏ |
| G1 | Mặc định, đa số service |
| ZGC (thế hệ) | Heap lớn, cần dừng GC rất ngắn |

## 7. Góc phỏng vấn

:::interview "Viết Dockerfile tốt cho ứng dụng Spring Boot thế nào?"
Multi-stage: giai đoạn build với JDK và Maven, chép `pom.xml` và tải phụ thuộc trước khi chép mã nguồn để tận dụng cache (thêm cache mount cho `.m2`), rồi build và tách jar thành layer (`-Djarmode=tools extract --layers` từ Spring Boot 3.3); giai đoạn chạy chỉ có JRE ghim phiên bản, chép các layer theo thứ tự ít đổi tới hay đổi (dependencies, loader, snapshot, application) nên mỗi deploy chỉ đẩy layer ứng dụng vài trăm KB. Chạy user không phải root theo UID số, ENTRYPOINT exec form để JVM nhận SIGTERM, `JAVA_TOOL_OPTIONS` với `MaxRAMPercentage`, `.dockerignore`, không bí mật trong image, quét lỗ hổng và tạo SBOM trong CI, cập nhật base image định kỳ. Buildpacks hoặc Jib là lựa chọn khi không muốn duy trì Dockerfile.
:::

:::interview "JVM chạy trong container cần cấu hình gì? Vì sao Pod Java bị OOMKilled dù heap còn trống?"
JVM hiện đại đọc cgroup để biết giới hạn bộ nhớ và CPU (JDK cũ trên cgroup v2 thì không). Mặc định heap tối đa chỉ 25% bộ nhớ, và dưới 2 CPU hoặc khoảng 1792 MB JVM chọn Serial GC; nên đặt `MaxRAMPercentage` khoảng 60–75 và chọn GC tường minh khi Pod nhỏ. Giới hạn container áp lên cả process: heap cộng metaspace, code cache, stack của mọi luồng, direct buffer, GC, thư viện native. Tổng vượt `memory.max` thì kernel OOM kill (exit 137) mà JVM không kịp ném `OutOfMemoryError`. Đo bằng Native Memory Tracking (`jcmd VM.native_memory`), giới hạn số luồng, `Xss`, `MaxDirectMemorySize`, và chừa phần ngoài heap.
:::

## Key takeaways

- Multi-stage build và layered jar: image cuối chỉ có JRE và ứng dụng; mỗi deploy chỉ đẩy layer code nhỏ.
- Chạy user không phải root, exec form, base image ghim phiên bản và cập nhật định kỳ, quét lỗ hổng và tạo SBOM.
- JVM đọc cgroup; mặc định heap 25% là quá nhỏ: dùng `MaxRAMPercentage` 60–75, chọn GC tường minh cho Pod nhỏ.
- Giới hạn container áp lên cả process; OOMKilled dù heap trống là bộ nhớ ngoài heap: đo bằng NMT.
- Khởi động nhanh hơn bằng giảm việc lúc khởi động, CDS, hoặc native image khi thật cần.
