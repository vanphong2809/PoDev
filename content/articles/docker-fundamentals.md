---
id: art-docker-fundamentals
slug: docker-fundamentals
title: "Docker cơ bản: container, namespace, cgroup, image, layer và Docker Compose"
summary: "Container khác máy ảo ở đâu: namespace để cô lập, cgroup để giới hạn tài nguyên; image và layer trên overlayfs; Dockerfile và cache; port, volume, network; tag và digest; Docker Compose cho môi trường dev."
topic: devops
subtopic: "Nền tảng"
level: basic
readTimeMin: 25
tags: [docker, container, namespace, cgroup, image, layer, docker-compose]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-04, q-devops-05, q-devops-06]
relatedArticles: [devops-fundamentals, linux-network-basics, docker-java-images, kubernetes-fundamentals]
---

"Container là một máy ảo nhẹ" là câu mô tả đủ để bắt đầu dùng Docker, nhưng không đủ để hiểu vì sao container khởi động trong một giây còn máy ảo cần một phút, vì sao một process trong container thấy mình là PID 1, vì sao image 800 MB có thể tải về chỉ 20 MB ở lần thứ hai, hay vì sao dữ liệu ghi trong container biến mất khi xoá nó. Container thực chất là **một process Linux bình thường**, được kernel cô lập và giới hạn bằng hai cơ chế có sẵn, chạy trên một hệ thống file ghép từ nhiều lớp. Bài này mở từng mảnh đó ra và đi qua các thao tác Docker hằng ngày của đội ShopNow.

## 1. Tổng quan: container là gì và tại sao cần

Mục này trả lời: container giải quyết vấn đề gì, nó khác máy ảo ở đâu, và Docker gồm những phần nào.

### 1.1 Vấn đề cần giải quyết

Trước khi dùng container, **ShopNow** gặp:

- Máy lập trình viên dùng Java 17, staging Java 21, production Java 17 bản vá khác: lỗi chỉ xảy ra ở một môi trường.
- Cài PostgreSQL, Kafka, Redis, Elasticsearch trên laptop mất nửa ngày cho người mới, mỗi người một phiên bản.
- Mỗi server production chạy nhiều ứng dụng, một ứng dụng rò bộ nhớ làm chết cả máy.
- Deploy là chép file jar, sửa cấu hình bằng tay trên máy, khởi động bằng script khác nhau ở mỗi máy.

### 1.2 Container là gì

**Container** là một process (hoặc nhóm process) chạy trên kernel Linux của máy chủ, nhưng:

1. **Thấy một thế giới riêng** nhờ **namespace**: cây process riêng (PID), mạng riêng (network), hệ thống file riêng (mount), tên máy riêng (UTS), IPC riêng, user riêng.
2. **Bị giới hạn tài nguyên** nhờ **cgroup**: tối đa bao nhiêu CPU, bộ nhớ, I/O, số process.
3. **Chạy trên hệ thống file từ một image**: một ảnh chụp chỉ đọc gồm hệ điều hành tối thiểu, runtime (JRE), ứng dụng, ghép từ nhiều **layer**.

**Image** là khuôn (đóng gói ứng dụng cùng mọi phụ thuộc); **container** là một lần chạy của khuôn đó. **Docker** là bộ công cụ dựng image (`docker build`), chạy container (`docker run`), và trao đổi image qua **registry**.

Hình dung một toà nhà văn phòng cho thuê. Máy ảo là xây cả một toà nhà riêng cho mỗi công ty: móng, điện, nước riêng (mỗi máy ảo có kernel riêng). Container là chia tầng trong cùng một toà: dùng chung móng và hệ thống điện (kernel), nhưng mỗi công ty có cửa riêng, thẻ ra vào riêng (namespace), đồng hồ điện riêng có giới hạn công suất (cgroup), và nội thất lắp sẵn theo bản thiết kế (image).

### 1.3 Dùng để làm gì

- **Đóng gói nhất quán**: cùng một image chạy trên laptop, CI, staging, production.
- **Môi trường dev nhanh**: `docker compose up` có đủ PostgreSQL, Kafka, Redis trong vài phút.
- **Cô lập và giới hạn**: ứng dụng rò bộ nhớ chỉ chết chính nó.
- **Test tích hợp với hạ tầng thật**: Testcontainers dựng database thật cho mỗi lần test.
- **Nền tảng cho Kubernetes**: Kubernetes điều phối container (bài [Kubernetes nền tảng](kubernetes-fundamentals)).

### 1.4 Khi nào không cần container

Ứng dụng desktop, script chạy một lần trên máy quản trị, hoặc hệ thống mà nền tảng đã đóng gói sẵn (dịch vụ serverless chạy jar trực tiếp). Container cũng không phải ranh giới bảo mật mạnh như máy ảo: các container chung kernel, một lỗ hổng kernel ảnh hưởng tất cả; khi cần cô lập mạnh giữa khách hàng khác nhau, dùng máy ảo hoặc runtime cô lập mạnh hơn.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [DevOps nhập môn](devops-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: container khác máy ảo; namespace; cgroup; image, layer và overlayfs; Dockerfile và cache; `docker run` diễn ra thế nào; registry, tag và digest; mạng và lưu trữ.
- **Mục 4**: lệnh hằng ngày, Dockerfile đầu tiên, tận dụng cache, port, volume, network, Docker Compose cho ShopNow, dọn dẹp.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Image** | Gói chỉ đọc gồm các layer và cấu hình chạy | `eclipse-temurin:21-jre` |
| **Container** | Một lần chạy của image: process + layer ghi riêng | `order-service` đang chạy |
| **Layer** | Một lớp thay đổi hệ thống file, định danh bằng hash | Lớp chứa file jar |
| **Dockerfile** | Công thức dựng image | `FROM`, `COPY`, `RUN` |
| **Namespace** | Cơ chế kernel cô lập tài nguyên nhìn thấy được | PID, network, mount |
| **cgroup** | Cơ chế kernel giới hạn và đo tài nguyên | Giới hạn 1 GB bộ nhớ |
| **overlayfs** | Hệ thống file ghép nhiều lớp chỉ đọc với một lớp ghi | Lớp ghi của container |
| **Registry** | Kho lưu image | Docker Hub, registry nội bộ |
| **Tag** | Tên dễ đọc trỏ tới image, có thể đổi | `order-service:1.4.2` |
| **Digest** | Hash nội dung image, bất biến | `sha256:9b1f...` |
| **Volume** | Lưu trữ nằm ngoài vòng đời container | Dữ liệu PostgreSQL dev |
| **Docker Compose** | Khai báo nhiều container chạy cùng nhau | `compose.yaml` |

**Mô hình tư duy:** container = **process** + **namespace** (thấy gì) + **cgroup** (dùng được bao nhiêu) + **hệ thống file từ image** (chạy trên cái gì). Không có "máy" nào được tạo ra; mọi câu hỏi "container có...?" đều quy về một trong bốn phần đó. Ví dụ: "container có kernel riêng không?" Không, nó là process trên kernel máy chủ.

## 3. Cơ chế hoạt động

Mục này đi từ các cơ chế của kernel tới cách image được dựng, lưu, và chạy.

### 3.1 Container khác máy ảo

| | Máy ảo | Container |
|---|---|---|
| Ảo hoá | Phần cứng (hypervisor) | Hệ điều hành (kernel dùng chung) |
| Kernel | Mỗi máy ảo một kernel | Dùng kernel của máy chủ |
| Khởi động | Khởi động cả hệ điều hành: hàng chục giây | Khởi động một process: dưới một giây (cộng thời gian ứng dụng) |
| Kích thước | Vài GB | Vài chục tới vài trăm MB |
| Cô lập | Mạnh | Yếu hơn (chung kernel) |
| Mật độ | Vài chục mỗi máy | Hàng trăm mỗi máy |

Container Linux chạy trên kernel Linux. Docker Desktop trên macOS và Windows thực chất chạy một máy ảo Linux nhỏ, và container chạy bên trong máy ảo đó; đó là lý do chia sẻ file giữa máy và container trên macOS chậm hơn trên Linux.

### 3.2 Namespace: thấy một thế giới riêng

Khi tạo container, runtime (containerd, runc) gọi các system call của kernel để đặt process mới vào các namespace mới:

| Namespace | Cô lập | Hệ quả trong container |
|---|---|---|
| PID | Cây process | Ứng dụng thấy mình là PID 1, không thấy process của máy chủ |
| Network | Card mạng, IP, bảng định tuyến, port | Container có IP riêng; cổng 8080 của hai container không xung đột |
| Mount | Cây thư mục | Thấy hệ thống file của image, không thấy file máy chủ |
| UTS | Tên máy | `hostname` là id container |
| IPC | Hàng đợi, bộ nhớ chia sẻ | Không đọc bộ nhớ chia sẻ của process khác |
| User | Ánh xạ UID | (tuỳ cấu hình) root trong container có thể là user thường ở ngoài |
| cgroup | Cây cgroup nhìn thấy | Thấy giới hạn của mình như gốc |

Hệ quả thực tế: ứng dụng là **PID 1** trong container. PID 1 có hành vi đặc biệt với tín hiệu (không có xử lý mặc định cho SIGTERM) và phải "dọn" process con mồ côi; đó là nguồn gốc của nhiều lỗi "container không dừng sạch" (bài [Linux và mạng](linux-network-basics)).

### 3.3 cgroup: giới hạn tài nguyên

cgroup (control group, hiện phổ biến là cgroup v2) gom process thành nhóm và áp giới hạn:

1. **Bộ nhớ** (`memory.max`): process trong nhóm dùng vượt mức, kernel thu hồi cache; không đủ thì **OOM killer** giết một process trong nhóm. Container chết với exit code **137** (128 + 9, tức SIGKILL).
2. **CPU** (`cpu.max`): quota trong mỗi chu kỳ (thường 100 ms). Giới hạn 0,5 CPU nghĩa là dùng tối đa 50 ms CPU mỗi 100 ms; dùng hết thì bị **dừng chờ** tới chu kỳ sau (throttling), không bị giết.
3. **Số process** (`pids.max`), **I/O** (băng thông, IOPS).

`docker run --memory 1g --cpus 1.5` đặt các giới hạn này. Không đặt thì container có thể dùng hết tài nguyên máy chủ.

Hệ quả thực tế: ứng dụng **phải biết** giới hạn của mình. JVM hiện đại đọc cgroup để tính heap và số luồng (bài [Image Java và JVM trong container](docker-java-images)); ứng dụng cũ hoặc cấu hình sai sẽ tưởng mình có cả máy 64 GB và bị giết.

### 3.4 Image, layer và overlayfs

Một image gồm:

- **Manifest**: danh sách layer (theo hash) và cấu hình.
- **Config**: biến môi trường, lệnh khởi động (`ENTRYPOINT`, `CMD`), user, cổng khai báo.
- **Các layer**: mỗi layer là một tệp nén chứa các file được thêm, sửa, xoá so với layer dưới; định danh bằng hash nội dung (sha256).

Khi chạy container, **overlayfs** ghép:

1. Các layer của image xếp chồng, **chỉ đọc** (lowerdir).
2. Một **layer ghi** mỏng riêng cho container (upperdir).
3. Container thấy một cây thư mục hợp nhất. Ghi vào file của image: file được **sao chép lên** layer ghi rồi sửa (copy-on-write). Xoá file: tạo một "whiteout" che file ở layer dưới.

Hệ quả:

- Nhiều container từ cùng image **dùng chung** các layer chỉ đọc trên đĩa: 20 container `order-service` không tốn 20 lần dung lượng image.
- Layer được **chia sẻ giữa các image**: mọi image Java dùng chung layer `eclipse-temurin:21-jre` chỉ lưu và tải một lần.
- Layer ghi **biến mất** khi xoá container: dữ liệu cần giữ phải nằm trong volume.
- Xoá file ở layer sau **không làm image nhỏ đi**: file vẫn nằm trong layer trước. Muốn image nhỏ, đừng thêm file thừa vào layer nào cả.

### 3.5 Dockerfile và cache

Mỗi lệnh trong Dockerfile tạo một bước; các lệnh thay đổi hệ thống file (`RUN`, `COPY`, `ADD`) tạo layer mới. BuildKit (bộ build mặc định của Docker hiện đại) dùng **cache**:

1. Với mỗi bước, tính khoá cache từ: lệnh, khoá cache của bước trước, và (với `COPY`/`ADD`) **hash nội dung** các file được chép.
2. Khoá trùng với lần build trước: dùng lại layer đã có, không chạy lại.
3. Một bước trượt cache: **mọi bước sau đó** đều chạy lại.

```flow
title: docker build: mỗi lệnh thành layer, cache trúng và trượt
actors: Lập trình viên, BuildKit, Cache layer, Image mới
Lập trình viên -> BuildKit: docker build -t order-service:dev . (chỉ sửa một file Java)
BuildKit -> Cache layer: FROM eclipse-temurin:21-jdk: đã có | Trúng cache.
BuildKit -> Cache layer: COPY pom.xml + RUN mvn dependency:go-offline: pom.xml không đổi | Trúng: không tải lại 300 MB phụ thuộc.
BuildKit -> Cache layer: COPY src/: hash nội dung khác lần trước
Cache layer --> BuildKit: trượt cache từ bước này
BuildKit -> BuildKit: RUN mvn package: chạy lại (45 giây) | Mọi bước sau bước trượt đều chạy lại.
BuildKit -> Image mới: layer jar mới; các layer dưới dùng lại
Image mới --> Lập trình viên: build xong 50 giây thay vì 6 phút
note BuildKit: nếu COPY toàn bộ thư mục trước khi tải phụ thuộc, mọi thay đổi code đều làm tải lại phụ thuộc
```

Hệ quả thực tế: **thứ tự lệnh** quyết định tốc độ build. Đặt những thứ ít thay đổi (base image, phụ thuộc) lên trước, thứ hay thay đổi (mã nguồn) xuống sau. `.dockerignore` loại `target/`, `.git`, file IDE khỏi build context để chúng không làm trượt cache và không lọt vào image.

### 3.6 `docker run` diễn ra thế nào

```flow
title: docker run: kéo image, tạo namespace và cgroup, khởi động PID 1
actors: Docker CLI, Docker daemon (containerd), Registry, Kernel
Docker CLI -> Docker daemon (containerd): docker run -p 8080:8080 --memory 1g order-service:1.4.2
Docker daemon (containerd) -> Registry: tag 1.4.2 trỏ tới digest nào? kéo các layer còn thiếu | Layer đã có trên máy không tải lại.
Registry --> Docker daemon (containerd): manifest và 2 layer mới (layer JRE đã có sẵn)
Docker daemon (containerd) -> Kernel: chuẩn bị overlayfs: các layer chỉ đọc + một layer ghi mới
Docker daemon (containerd) -> Kernel: tạo namespace PID, network, mount, UTS, IPC cho process mới
Docker daemon (containerd) -> Kernel: tạo cgroup với memory.max = 1 GB, gắn process vào
Docker daemon (containerd) -> Kernel: tạo cặp card mạng ảo nối vào bridge docker0, gán IP 172.17.0.5, thêm luật NAT cho cổng 8080
Kernel -> Kernel: chạy ENTRYPOINT (java -jar app.jar) làm PID 1 trong namespace mới
Docker daemon (containerd) --> Docker CLI: id container | Từ đây container là một process bình thường trên máy chủ.
```

Kiểm chứng điều này trên Linux: `ps aux | grep java` trên **máy chủ** thấy process Java của container (với PID khác); `docker exec order ps` trong container thấy nó là PID 1.

### 3.7 Registry, tag và digest

- **Tag** (`order-service:1.4.2`, `latest`) là con trỏ **có thể đổi**: đẩy image mới với cùng tag là ghi đè con trỏ.
- **Digest** (`order-service@sha256:9b1f...`) là hash nội dung manifest, **bất biến**: cùng digest là cùng image tới từng byte.
- Kéo image chỉ tải các layer chưa có (theo hash).

Hệ quả thực tế: deploy theo `latest` không biết chính xác đang chạy gì và không quay lại được; production nên dùng tag gắn với commit (`sha-3f2a1c4`) và, ở mức chặt chẽ nhất, ghim theo digest.

### 3.8 Mạng và lưu trữ

**Mạng** (driver mặc định `bridge`):

- Mỗi container có IP trong mạng ảo; container giao tiếp qua bridge.
- `-p 8080:8080` thêm luật chuyển tiếp từ cổng máy chủ vào cổng container; không có `-p` thì từ ngoài máy không vào được.
- **Mạng do người dùng tạo** (và mọi mạng của Docker Compose) có **DNS nội bộ**: container gọi nhau bằng tên (`postgres:5432`). Mạng `bridge` mặc định không có DNS theo tên.
- Trong container, `localhost` là **chính container đó**, không phải máy chủ.

**Lưu trữ:**

- **Volume** (`-v pgdata:/var/lib/postgresql/data`): Docker quản lý, sống độc lập với container; dùng cho dữ liệu database dev.
- **Bind mount** (`-v ./config:/config`): gắn thư mục máy chủ vào; tiện cho dev, phụ thuộc đường dẫn máy chủ.
- **tmpfs**: trong bộ nhớ, mất khi dừng.
- Ghi vào layer ghi của container: mất khi xoá container, và chậm hơn volume (copy-on-write).

## 4. Sử dụng trong thực tế

### 4.1 Lệnh hằng ngày

```bash
docker build -t order-service:dev .                 # dựng image từ Dockerfile
docker images                                       # liệt kê image
docker run -d --name order -p 8080:8080 \
  -e SPRING_PROFILES_ACTIVE=dev --memory 1g order-service:dev
docker ps                                           # container đang chạy
docker logs -f order                                # log (stdout, stderr)
docker exec -it order sh                            # mở shell trong container
docker stats order                                  # CPU, bộ nhớ theo thời gian thực
docker inspect order --format '{{.State.ExitCode}} {{.State.OOMKilled}}'
docker stop order && docker rm order                # dừng (SIGTERM, chờ 10 giây, rồi SIGKILL) và xoá
```

Điểm cần nhớ: `docker stop` gửi **SIGTERM**, chờ mặc định **10 giây**, rồi gửi **SIGKILL**; ứng dụng phải dừng sạch trong khoảng đó. `docker inspect` với `OOMKilled` cho biết container chết vì vượt giới hạn bộ nhớ hay vì lý do khác.

### 4.2 Dockerfile đầu tiên cho một service

```dockerfile
# Dockerfile (bản đơn giản; bài Image Java đi sâu hơn)
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN ./mvnw -B -q dependency:go-offline          # layer phụ thuộc: chỉ đổi khi pom.xml đổi
COPY src src
RUN ./mvnw -B -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 app
COPY --from=build /src/target/order-service-*.jar app.jar
USER app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
```

Điểm quyết định:

- **Hai giai đoạn** (multi-stage): giai đoạn build có JDK và Maven; image cuối chỉ có JRE và jar, nhỏ hơn hàng trăm MB, không có công cụ build.
- `COPY pom.xml` và tải phụ thuộc **trước** `COPY src`: sửa code không làm tải lại phụ thuộc.
- `USER app`: không chạy bằng root.
- `ENTRYPOINT` dạng mảng (exec form): Java là PID 1 và nhận SIGTERM trực tiếp; dạng chuỗi (`ENTRYPOINT java -jar app.jar`) chạy qua `/bin/sh -c`, shell là PID 1 và không chuyển tiếp tín hiệu.

`.dockerignore` đi kèm:

```text
target/
.git/
.idea/
*.iml
```

### 4.3 Đo và tận dụng cache

```bash
docker build --progress=plain -t order-service:dev . 2>&1 | grep -E "CACHED|DONE"
docker history order-service:dev                   # kích thước từng layer
```

Ở ShopNow, sắp lại thứ tự lệnh (phụ thuộc trước mã nguồn) và thêm `.dockerignore` giảm thời gian build lặp lại trên laptop từ khoảng 6 phút xuống dưới 1 phút. Trên CI, cache giữa các lần chạy cần cấu hình riêng (`docker buildx build --cache-from/--cache-to` với registry hoặc cache của nền tảng CI), vì máy CI mới mỗi lần không có cache cục bộ.

### 4.4 Port, network và gọi nhau giữa container

```bash
docker network create shopnow-dev
docker run -d --name postgres --network shopnow-dev \
  -e POSTGRES_PASSWORD=dev -v pgdata:/var/lib/postgresql/data postgres:16
docker run -d --name order --network shopnow-dev -p 8080:8080 \
  -e SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/postgres \
  -e SPRING_DATASOURCE_PASSWORD=dev order-service:dev
```

Điểm quyết định:

- Cùng mạng `shopnow-dev`: `order` gọi `postgres` bằng **tên container** nhờ DNS nội bộ.
- Không publish cổng 5432 của PostgreSQL ra máy chủ trừ khi cần công cụ trên laptop truy cập.
- URL database lấy từ biến môi trường: cùng image chạy ở mọi môi trường (12-factor).

Lỗi hay gặp: đặt `jdbc:postgresql://localhost:5432` trong container `order`: `localhost` là chính container `order`, không có PostgreSQL ở đó.

### 4.5 Docker Compose cho môi trường dev ShopNow

```yaml
# compose.yaml
services:
  postgres:
    image: postgres:16
    environment:
      POSTGRES_PASSWORD: dev
      POSTGRES_DB: shopnow
    volumes: [ "pgdata:/var/lib/postgresql/data" ]
    ports: [ "5432:5432" ]
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U postgres"]
      interval: 5s
      retries: 10
  redis:
    image: redis:7
  kafka:
    image: apache/kafka:3.9.0
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
  order-service:
    build: ./order-service
    environment:
      SPRING_DATASOURCE_URL: jdbc:postgresql://postgres:5432/shopnow
      SPRING_DATASOURCE_PASSWORD: dev
      SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:9092
      SPRING_DATA_REDIS_HOST: redis
    ports: [ "8080:8080" ]
    depends_on:
      postgres: { condition: service_healthy }
      kafka:    { condition: service_started }
volumes:
  pgdata:
```

Điểm quyết định:

- Compose tạo một mạng chung có DNS theo tên service.
- `depends_on` với `service_healthy`: `order-service` chỉ khởi động khi PostgreSQL thật sự nhận kết nối (không chỉ khi container đã chạy).
- Volume `pgdata`: dữ liệu dev còn sau `docker compose down`; xoá hẳn bằng `docker compose down -v`.
- Người mới: `docker compose up -d` là có đủ hạ tầng trong vài phút.

Spring Boot 3.1+ có hỗ trợ Docker Compose (`spring-boot-docker-compose`): khi chạy ứng dụng từ IDE, nó tự `up` các service trong `compose.yaml` và tự cấu hình kết nối.

### 4.6 Điều tra container gặp sự cố

```bash
docker ps -a --filter name=order                    # trạng thái, exit code
docker inspect order --format '{{json .State}}' | jq
docker logs --tail 200 order                        # log trước khi chết
docker stats --no-stream                            # ai đang ăn CPU, bộ nhớ
docker exec -it order sh -c 'cat /sys/fs/cgroup/memory.max; cat /sys/fs/cgroup/memory.current'
```

Đọc exit code: 0 là dừng bình thường; 1 là lỗi ứng dụng (đọc log); **137** là bị SIGKILL (thường do OOM nếu `OOMKilled: true`, hoặc do `docker stop` hết thời gian chờ); **143** là kết thúc theo SIGTERM. Đọc trực tiếp file cgroup trong container cho biết giới hạn và mức dùng bộ nhớ thật mà kernel thấy.

### 4.7 Dọn dẹp đĩa

```bash
docker system df                                   # dung lượng image, container, volume, cache build
docker image prune                                 # xoá image không có tag (dangling)
docker builder prune --keep-storage 20GB           # giới hạn cache build
docker volume ls -f dangling=true                  # volume không còn container nào dùng
```

Máy build CI và laptop đầy đĩa vì image và cache tích tụ là sự cố rất phổ biến; đặt lịch dọn trên máy CI tự quản lý.

### 4.8 Thấy cgroup làm việc: giới hạn bộ nhớ và CPU

Hai thí nghiệm ngắn giúp đội ShopNow hiểu vì sao giới hạn quan trọng:

```bash
# Bộ nhớ: container cố cấp phát 300 MB trong giới hạn 200 MB
docker run --rm --memory 200m --name memtest python:3.12-slim \
  python -c "x = bytearray(300 * 1024 * 1024); print('ok')"
echo $?                                              # 137: kernel OOM kill
docker run --rm --memory 400m python:3.12-slim \
  python -c "x = bytearray(300 * 1024 * 1024); print('ok')"   # ok

# CPU: vòng lặp bận với giới hạn nửa CPU
docker run -d --name cputest --cpus 0.5 busybox sh -c "while :; do :; done"
docker stats --no-stream cputest                     # CPU quanh 50%
docker exec cputest cat /sys/fs/cgroup/cpu.stat      # nr_throttled tăng dần
docker rm -f cputest
```

Điểm quyết định khi đọc kết quả:

- Vượt giới hạn **bộ nhớ** thì process bị **giết** (exit 137), không có cảnh báo trước trong ứng dụng; với Java, đó là khác biệt giữa `OutOfMemoryError` (heap đầy, JVM ném lỗi) và OOM kill (cả container vượt giới hạn, kernel giết).
- Vượt giới hạn **CPU** thì process bị **chờ** (`nr_throttled`, `throttled_usec` tăng), không chết: biểu hiện là độ trễ tăng, rất dễ nhầm với "code chậm".
- Không đặt giới hạn nào thì một container có thể chiếm hết máy; ở Kubernetes, giới hạn này được khai báo bằng `resources.limits` (bài [Cấu hình, probe và tài nguyên](kubernetes-config-probes-resources)).

## 5. Bẫy thường gặp và sự cố

### 5.1 Container không dừng sạch

- **Triệu chứng:** `docker stop` luôn mất đủ 10 giây; request đang xử lý bị cắt ngang; exit code 137.
- **Nguyên nhân gốc:** `ENTRYPOINT` dạng chuỗi hoặc script khởi động không dùng `exec`: shell là PID 1, không chuyển SIGTERM cho Java.
- **Khắc phục ngay:** dùng exec form, hoặc `exec java ...` trong script.
- **Phòng ngừa:** review Dockerfile; test dừng container và kiểm tra exit code 143 cùng log "graceful shutdown".

### 5.2 Mất dữ liệu khi xoá container

- **Triệu chứng:** sau `docker rm`, database dev trống trơn.
- **Nguyên nhân gốc:** dữ liệu nằm trong layer ghi của container, không có volume.
- **Khắc phục ngay:** khôi phục từ bản sao lưu hoặc dựng lại dữ liệu mẫu.
- **Phòng ngừa:** volume cho mọi dữ liệu cần giữ; ứng dụng không ghi trạng thái vào hệ thống file container.

### 5.3 Image phình to, bí mật lọt vào layer

- **Triệu chứng:** image 1,4 GB; quét image thấy file `.env` có mật khẩu.
- **Nguyên nhân gốc:** `COPY . .` chép cả `target/`, `.git`, `.env`; xoá ở bước sau không xoá khỏi layer trước.
- **Khắc phục ngay:** xoay vòng bí mật đã lộ; dựng lại image với `.dockerignore`.
- **Phòng ngừa:** `.dockerignore`, multi-stage, quét bí mật trong CI; bí mật truyền lúc chạy, không lúc build.

### 5.4 Deploy theo tag `latest`

- **Triệu chứng:** hai node production chạy hai phiên bản khác nhau; không biết quay lại bản nào.
- **Nguyên nhân gốc:** `latest` bị ghi đè; node kéo image ở thời điểm khác nhau.
- **Khắc phục ngay:** deploy lại với tag theo commit.
- **Phòng ngừa:** tag bất biến theo commit, cấm ghi đè tag trên registry, ghim digest ở production.

### 5.5 `localhost` trong container

- **Triệu chứng:** service trong container báo "Connection refused" tới database chạy trên laptop.
- **Nguyên nhân gốc:** `localhost` trong container trỏ vào chính container.
- **Khắc phục ngay:** dùng tên service trong cùng mạng; với dịch vụ trên máy chủ, `host.docker.internal` (Docker Desktop).
- **Phòng ngừa:** chạy mọi phụ thuộc dev bằng Compose cùng mạng.

:::pitfall Coi container là ranh giới bảo mật như máy ảo
Container chung kernel với máy chủ; chạy bằng root, mount socket Docker (`/var/run/docker.sock`) hoặc chạy `--privileged` gần như trao quyền root máy chủ cho process trong container. Chạy user không phải root, không mount socket Docker vào container ứng dụng, chỉ cấp capability cần thiết.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| | Máy ảo | Container | Chạy trực tiếp trên máy |
|---|---|---|---|
| Nhất quán môi trường | Cao | Cao | Thấp |
| Khởi động | Chậm | Nhanh | Nhanh |
| Cô lập | Mạnh | Trung bình | Không |
| Mật độ | Thấp | Cao | Cao nhất |
| Vận hành | Nặng | Cần nền tảng điều phối khi nhiều | Đơn giản với một máy |

| Lưu trữ | Sống sau khi xoá container | Hiệu năng | Dùng khi |
|---|---|---|---|
| Layer ghi của container | Không | Chậm hơn (copy-on-write) | File tạm |
| Volume | Có | Tốt | Dữ liệu database dev, cache |
| Bind mount | Có (trên máy chủ) | Tốt trên Linux, chậm hơn trên macOS | Mã nguồn, cấu hình dev |
| tmpfs | Không | Nhanh nhất | Bí mật tạm, file tạm nhạy cảm |

Docker Compose hợp với môi trường dev và test; production nhiều máy cần nền tảng điều phối (Kubernetes, ECS) lo lịch chạy, khởi động lại, mở rộng, mạng giữa máy.

## 7. Góc phỏng vấn

:::interview "Container khác máy ảo thế nào? Namespace và cgroup làm gì?"
Máy ảo ảo hoá phần cứng, mỗi máy ảo có kernel và hệ điều hành riêng; container là process trên kernel của máy chủ, được cô lập bằng namespace và giới hạn bằng cgroup, nên khởi động nhanh, nhỏ, mật độ cao nhưng cô lập yếu hơn. Namespace quyết định process thấy gì: cây process riêng (ứng dụng là PID 1), mạng riêng (IP, cổng), cây thư mục riêng, tên máy, IPC, user. cgroup quyết định dùng được bao nhiêu: bộ nhớ vượt giới hạn thì bị OOM kill (exit 137), CPU vượt quota thì bị throttle, giới hạn số process và I/O. Hệ thống file đến từ image ghép layer bằng overlayfs.
:::

:::interview "Image, layer và container là gì? Viết Dockerfile thế nào để tận dụng cache?"
Image là gói chỉ đọc gồm manifest, cấu hình và các layer; mỗi layer là tập thay đổi file định danh bằng hash, được chia sẻ giữa các image và container. Container là một lần chạy: các layer chỉ đọc ghép với một layer ghi riêng bằng overlayfs, copy-on-write, mất khi xoá container. Mỗi `RUN`, `COPY` tạo layer; BuildKit dùng lại layer nếu lệnh, bước trước và nội dung file chép không đổi, và một bước trượt cache làm mọi bước sau chạy lại. Vì vậy đặt thứ ít đổi trước (base image, `COPY pom.xml` và tải phụ thuộc), mã nguồn sau; dùng `.dockerignore`; multi-stage để image cuối chỉ có JRE và jar.
:::

:::interview "Port mapping, volume và network trong Docker hoạt động thế nào? Docker Compose dùng khi nào?"
Mỗi container có network namespace và IP riêng trên bridge ảo; `-p 8080:8080` thêm luật NAT từ cổng máy chủ vào container. Mạng do người dùng tạo và mạng của Compose có DNS nội bộ để gọi nhau bằng tên; `localhost` trong container là chính nó. Volume do Docker quản lý, sống độc lập với container, dùng cho dữ liệu cần giữ; bind mount gắn thư mục máy chủ; layer ghi của container mất khi xoá. Compose khai báo nhiều service, mạng, volume, phụ thuộc có health check trong một file, dùng cho môi trường dev và test; production nhiều máy cần nền tảng điều phối như Kubernetes.
:::

## Key takeaways

- Container là process + namespace (thấy gì) + cgroup (dùng bao nhiêu) + hệ thống file từ image; không có kernel riêng.
- Image gồm các layer chỉ đọc chia sẻ được; container thêm một layer ghi mất khi xoá: dữ liệu cần giữ nằm trong volume.
- Thứ tự lệnh Dockerfile quyết định cache: phụ thuộc trước, mã nguồn sau; dùng `.dockerignore` và multi-stage.
- `ENTRYPOINT` dạng exec để ứng dụng là PID 1 nhận SIGTERM; exit 137 là bị SIGKILL, thường do OOM.
- Deploy theo tag bất biến hoặc digest, không theo `latest`; container không phải ranh giới bảo mật mạnh.
