---
id: art-linux-network-basics
slug: linux-network-basics
title: "Linux và mạng cho backend developer: process, tín hiệu, PID 1, DNS, TCP, debug"
summary: "Linux và mạng tối thiểu cho backend developer chạy container: PID 1, SIGTERM và SIGKILL, exit code, file descriptor và ulimit; request qua DNS, TCP, TLS, HTTP; phân biệt lỗi kết nối; curl, dig, ss."
topic: devops
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [linux, signals, pid-1, dns, tcp, file-descriptors, debugging]
updatedAt: 2026-11-14
relatedQuestions: [q-devops-07, q-devops-08, q-devops-09]
relatedArticles: [docker-fundamentals, kubernetes-fundamentals, kubernetes-zero-downtime, kubernetes-production-incidents]
---

Phần lớn sự cố "của Docker" hay "của Kubernetes" thực ra là sự cố của Linux và mạng mặc áo mới: ứng dụng không dừng sạch vì là PID 1 không xử lý tín hiệu, "Connection refused" và "Connection timed out" bị coi là một, service chậm vì mỗi request phải phân giải DNS năm lần, ứng dụng chết với "Too many open files" vào giờ cao điểm. Không cần trở thành quản trị hệ thống để xử lý chúng, nhưng cần một mô hình tư duy đúng về process, tín hiệu, file descriptor và đường đi của một request, cùng vài công cụ dùng thành thạo. Bài này là bộ kiến thức tối thiểu đó, đặt trong bối cảnh các service Spring Boot của ShopNow chạy trong container.

## 1. Tổng quan: vì sao backend developer cần Linux và mạng

Mục này trả lời: những sự cố nào đòi hỏi kiến thức này, và bài viết bao trùm những gì.

### 1.1 Vấn đề cần giải quyết

Một tháng trực ca của đội **ShopNow**:

- Deploy cuốn chiếu làm vài chục request lỗi mỗi lần: container bị giết sau 30 giây thay vì dừng sạch.
- `payment-service` báo lỗi gọi cổng thanh toán; ba người tranh luận một giờ là lỗi mạng, lỗi DNS hay lỗi đối tác, không ai có bằng chứng.
- `notification-service` chết lúc cao điểm với `java.net.SocketException: Too many open files`.
- Gọi giữa các service trong cluster mất thêm 40 ms không rõ lý do.

### 1.2 Bài viết bao trùm những gì

Hai mảng:

1. **Process và tín hiệu**: một chương trình chạy là process có PID, nhận **tín hiệu** từ hệ điều hành (yêu cầu dừng, buộc dừng), kết thúc với **exit code**, mở **file descriptor** cho mọi file và kết nối mạng, bị giới hạn bởi `ulimit`.
2. **Đường đi của một request**: tên miền được **phân giải DNS** ra IP, mở **kết nối TCP** tới IP và cổng, bắt tay **TLS**, rồi trao đổi **HTTP**. Mỗi chặng có kiểu lỗi riêng, và có công cụ riêng để kiểm tra.

Hình dung gửi một bưu kiện. Tra địa chỉ trong danh bạ (DNS), đến đúng toà nhà và gõ cửa (TCP), xác minh danh tính hai bên (TLS), rồi trao hàng và nhận biên nhận (HTTP). "Không tìm thấy địa chỉ", "gõ cửa không ai mở", "gõ cửa bị đuổi về ngay", "xác minh không khớp", "nhận hàng nhưng trả lời lỗi" là năm sự cố khác nhau với năm cách xử lý khác nhau.

### 1.3 Dùng để làm gì

- Làm container dừng sạch khi deploy.
- Chẩn đoán lỗi kết nối bằng bằng chứng, chỉ ra đúng chặng hỏng.
- Xử lý giới hạn file descriptor, cạn cổng, DNS chậm.
- Đọc exit code và tín hiệu để biết container chết vì sao.

### 1.4 Khi nào cần đào sâu hơn

Bài này đủ cho phần lớn tình huống của backend developer. Mạng nội bộ của Kubernetes (CNI, iptables, eBPF), tuning kernel (`sysctl`), phân tích gói tin sâu (`tcpdump`, Wireshark) thuộc về đội nền tảng; bài chỉ nêu khi nào cần gọi tới họ.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [Docker cơ bản](docker-fundamentals).

- **Mục 2**: thuật ngữ.
- **Mục 3**: process và PID 1; tín hiệu và exit code; file descriptor và ulimit; DNS; TCP và các kiểu lỗi; TLS và HTTP; timeout và cổng tạm.
- **Mục 4**: dừng sạch trong container, chẩn đoán lỗi kết nối theo chặng, xử lý "too many open files", DNS trong container, bộ công cụ, debug container không có công cụ.
- **Mục 5–6**: sự cố; so sánh.
- **Mục 7**: phỏng vấn.

## 2. Khái niệm nền và thuật ngữ

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Process** | Chương trình đang chạy, có PID | JVM của `order-service` |
| **PID 1** | Process đầu tiên trong một PID namespace | Ứng dụng trong container |
| **Tín hiệu** | Thông báo không đồng bộ từ kernel tới process | SIGTERM, SIGKILL, SIGINT |
| **Exit code** | Số process trả về khi kết thúc | 0, 1, 137, 143 |
| **File descriptor (fd)** | Số nguyên tham chiếu một file, socket, pipe đang mở | Mỗi kết nối HTTP là một fd |
| **`ulimit -n`** | Số fd tối đa một process được mở | 1.048.576 trong nhiều container |
| **DNS** | Hệ thống phân giải tên ra IP | `payment-gw.partner.vn` → 203.0.113.10 |
| **`/etc/resolv.conf`** | Cấu hình DNS của process | `nameserver`, `search`, `options ndots` |
| **TCP handshake** | SYN, SYN-ACK, ACK để mở kết nối | Mất một vòng mạng |
| **RST** | Gói từ chối kết nối | "Connection refused" |
| **TIME_WAIT** | Trạng thái giữ cổng sau khi đóng kết nối | Hàng nghìn kết nối ngắn |
| **Ephemeral port** | Cổng nguồn tạm phía client | 32768–60999 |

**Mô hình tư duy:** mọi thứ trong Linux là **process** và **file descriptor**: kết nối mạng, file log, pipe đều là fd; mọi tương tác điều khiển từ bên ngoài với process là **tín hiệu**. Mọi request mạng đi qua **bốn chặng tuần tự** (DNS, TCP, TLS, HTTP); chẩn đoán là xác định **chặng đầu tiên thất bại**, không đoán.

## 3. Cơ chế hoạt động

Mục này đi qua vòng đời process và tín hiệu, rồi đi theo một request qua từng chặng mạng.

### 3.1 Process và PID 1

Trên máy Linux, PID 1 là `init` (thường là `systemd`): nó khởi động các dịch vụ và **dọn dẹp** process mồ côi. Trong container, PID namespace mới bắt đầu với **ứng dụng của bạn** làm PID 1. PID 1 khác các process khác ở hai điểm:

1. **Không có xử lý mặc định cho tín hiệu**: với process thường, SIGTERM không được xử lý thì process chết (hành vi mặc định). Với PID 1, kernel **bỏ qua** tín hiệu mà process không đăng ký xử lý. JVM có đăng ký xử lý SIGTERM (chạy shutdown hook) nên Java làm PID 1 vẫn dừng được; nhưng một shell script làm PID 1 thì không.
2. **Phải dọn process mồ côi** (zombie): process con kết thúc mà cha không gọi `wait` sẽ thành zombie. PID 1 nhận nuôi mọi process mồ côi; nếu nó không dọn, zombie tích tụ tới khi hết bảng process.

Giải pháp phổ biến: chạy ứng dụng bằng **exec form** để nó là PID 1 trực tiếp (Java xử lý tốt SIGTERM, hiếm khi sinh process con); hoặc dùng một init nhỏ (`tini`, `docker run --init`) làm PID 1, nó chuyển tiếp tín hiệu và dọn zombie.

### 3.2 Tín hiệu và exit code

| Tín hiệu | Số | Bắt được? | Ai gửi | Ý nghĩa |
|---|---|---|---|---|
| SIGTERM | 15 | Có | `docker stop`, Kubernetes, `kill` | "Hãy dừng, dọn dẹp xong rồi thoát" |
| SIGINT | 2 | Có | Ctrl+C | Ngắt từ bàn phím |
| SIGKILL | 9 | **Không** | Hết thời gian chờ, OOM killer | Giết ngay, không dọn dẹp |
| SIGQUIT | 3 | Có | `kill -3` | JVM in thread dump ra stdout |
| SIGHUP | 1 | Có | Đóng terminal | Nhiều daemon dùng để nạp lại cấu hình |

Trình tự dừng chuẩn (Docker, Kubernetes):

1. Gửi **SIGTERM** tới PID 1.
2. Chờ một khoảng (Docker 10 giây, Kubernetes `terminationGracePeriodSeconds` mặc định 30 giây).
3. Process chưa thoát thì gửi **SIGKILL**.

Exit code: chương trình tự thoát trả 0–255; bị tín hiệu giết thì shell và container runtime báo **128 + số tín hiệu**: **137** (128 + 9, SIGKILL: OOM hoặc quá thời gian dừng), **143** (128 + 15, kết thúc theo SIGTERM mà không tự đặt exit code), **130** (SIGINT). Một JVM dừng sạch theo SIGTERM thường trả **143** hoặc 0 tuỳ ứng dụng gọi `System.exit` thế nào.

```flow
title: Dừng tiến trình: SIGTERM, chờ, SIGKILL; ứng dụng không phải PID 1 thì không nhận tín hiệu
actors: Docker, sh (PID 1), Java (PID 7), Kernel
Docker -> sh (PID 1): SIGTERM | ENTRYPOINT dạng chuỗi: /bin/sh -c "java -jar app.jar" nên shell là PID 1.
sh (PID 1) -> sh (PID 1): shell không chuyển tín hiệu cho process con | Java không biết mình sắp bị dừng.
Java (PID 7) -> Java (PID 7): tiếp tục xử lý request, nhận request mới
Docker -> Docker: chờ đủ 10 giây
Docker -> Kernel: SIGKILL cho cả nhóm process
Kernel -> Java (PID 7): bị giết giữa chừng | Request đang xử lý bị cắt, kết nối database không đóng.
Kernel --> Docker: exit code 137
note Java (PID 7): sửa: ENTRYPOINT dạng mảng (Java là PID 1) hoặc exec java trong script: SIGTERM tới thẳng JVM, shutdown hook chạy, thoát 143 trong 2 giây
```

### 3.3 File descriptor và ulimit

Mỗi file đang mở, mỗi socket (kết nối HTTP vào, kết nối database, kết nối Kafka), mỗi pipe là một **file descriptor** của process. Giới hạn:

- `ulimit -n` (giới hạn mềm và cứng `nofile`): số fd tối đa của process. Trên máy truyền thống mặc định mềm thường là 1.024; container runtime thường đặt cao hơn nhiều, nhưng tuỳ cấu hình.
- Giới hạn toàn hệ thống (`fs.file-max`).

Vượt giới hạn: lời gọi mở file hoặc socket thất bại với `EMFILE`, Java ném `IOException: Too many open files`. Nguyên nhân thật thường **không phải** giới hạn quá thấp, mà là **rò rỉ**: stream không đóng (thiếu `try-with-resources`), client HTTP tạo mới mỗi request thay vì dùng chung pool, kết nối giữ mãi không timeout.

Kiểm tra: `ls /proc/<pid>/fd | wc -l` (số fd đang mở), `cat /proc/<pid>/limits` (giới hạn thật áp lên process).

### 3.4 DNS

Khi Java gọi `https://payment-gw.partner.vn/charge`:

1. JVM hỏi bộ phân giải của hệ điều hành (qua glibc hoặc musl), đọc `/etc/hosts` rồi `/etc/resolv.conf`.
2. `resolv.conf` chứa `nameserver` (máy chủ DNS), `search` (các hậu tố thử thêm), `options ndots:N`.
3. Nếu tên có **ít hơn `ndots` dấu chấm**, bộ phân giải thử lần lượt tên + từng hậu tố trong `search` **trước**, rồi mới thử tên nguyên gốc. Kubernetes đặt `ndots:5` và nhiều hậu tố `search` (`namespace.svc.cluster.local`, `svc.cluster.local`, `cluster.local`...): tên ngoài cluster như `payment-gw.partner.vn` (2 dấu chấm) bị thử 3–4 tên sai trước tên đúng, mỗi tên cả bản ghi IPv4 và IPv6.
4. Kết quả được cache theo TTL. JVM có cache riêng (`networkaddress.cache.ttl`; mặc định 30 giây khi không có security manager); kết quả lỗi cũng được cache ngắn (`networkaddress.cache.negative.ttl`, 10 giây).

Lỗi DNS biểu hiện là `UnknownHostException` (NXDOMAIN hoặc không phân giải được) hoặc chậm (timeout của máy chủ DNS, mặc định thử lại nhiều lần trong vài giây).

### 3.5 TCP và các kiểu lỗi kết nối

Mở kết nối TCP tới IP:cổng:

1. Client gửi **SYN**.
2. Máy đích có process lắng nghe cổng đó: trả **SYN-ACK**, client gửi **ACK**: kết nối mở. Mất một vòng mạng (RTT).
3. Máy đích **không** có process lắng nghe: kernel đích trả **RST** ngay.
4. Gói bị chặn (firewall, security group, NetworkPolicy), máy đích tắt, định tuyến sai: **không có phản hồi** nào; client gửi lại SYN theo thời gian chờ tăng dần cho tới khi hết timeout.

| Thông báo | Nghĩa | Hướng điều tra |
|---|---|---|
| `UnknownHostException` | DNS không phân giải được | Tên đúng chưa, DNS trong container, `search` |
| `Connection refused` | Có máy, không ai nghe cổng (RST) | Ứng dụng đích chết, sai cổng, chưa sẵn sàng, chỉ nghe `127.0.0.1` |
| `Connection timed out` (connect) | Không phản hồi | Firewall, security group, NetworkPolicy, IP sai, máy chết |
| `Read timed out` | Kết nối mở, đối tác chậm trả lời | Phía đối tác chậm, timeout quá ngắn |
| `Connection reset` | Bị RST giữa chừng | Đối tác đóng (quá tải, khởi động lại), load balancer cắt kết nối nhàn rỗi |
| `SSLHandshakeException` | TLS lỗi | Chứng chỉ, tên miền, CA, phiên bản TLS |
| HTTP 5xx | Mạng ổn, ứng dụng đích lỗi | Log phía đích |

Phân biệt **refused** (nhanh, có ai đó trả lời "không") và **timed out** (chậm, không ai trả lời) là bước chẩn đoán quan trọng nhất.

```flow
title: Request từ client: DNS, TCP, TLS, HTTP và lỗi ở mỗi chặng
actors: payment-service, DNS, payment-gw (đối tác), Kết luận
payment-service -> DNS: payment-gw.partner.vn có IP gì?
DNS --> payment-service: 203.0.113.10 | Lỗi ở đây: UnknownHostException.
payment-service -> payment-gw (đối tác): SYN tới 203.0.113.10:443
payment-gw (đối tác) --> payment-service: SYN-ACK | Không ai nghe cổng: RST, Connection refused. Bị chặn: không phản hồi, Connect timed out.
payment-service -> payment-gw (đối tác): TLS ClientHello, SNI = payment-gw.partner.vn
payment-gw (đối tác) --> payment-service: chứng chỉ; client kiểm tra chuỗi CA và tên miền | Lỗi ở đây: SSLHandshakeException.
payment-service -> payment-gw (đối tác): POST /charge
payment-gw (đối tác) --> payment-service: chờ 12 giây không phản hồi | Read timed out: mạng ổn, đối tác chậm.
payment-service -> Kết luận: chặng đầu tiên lỗi là HTTP: báo đối tác kèm thời điểm, request id, thời gian chờ
note Kết luận: curl -v cho thấy từng chặng thành công tới đâu: dùng làm bằng chứng
```

### 3.6 TLS và HTTP ở mức cần biết

- TLS cần: tên miền khớp chứng chỉ (SNI), chuỗi chứng chỉ tới CA mà client tin (truststore của JVM), đồng hồ đúng (chứng chỉ có hạn). Chi tiết ở bài [HTTPS và TLS](https-tls-basics) của chủ đề Security.
- HTTP keep-alive: một kết nối TCP dùng cho nhiều request, tiết kiệm bắt tay TCP và TLS. Client HTTP (Apache HttpClient, OkHttp, Netty) giữ **pool kết nối**; tạo client mới cho mỗi request là bỏ hết lợi ích đó và rò fd.

### 3.7 Timeout, TIME_WAIT và cổng tạm

- Mỗi kết nối ra ngoài dùng một **cổng nguồn tạm** (ephemeral, dải mặc định 32768–60999, khoảng 28.000 cổng) cho mỗi cặp IP đích:cổng.
- Bên chủ động đóng kết nối giữ trạng thái **TIME_WAIT** (khoảng 60 giây trên Linux) để gói muộn không lẫn vào kết nối mới.
- Mở và đóng kết nối ngắn với tốc độ cao tới cùng một đích (không keep-alive) có thể **cạn cổng tạm**: lỗi `Cannot assign requested address`.
- Mọi lời gọi mạng cần **timeout**: kết nối (vài trăm mili giây tới vài giây) và đọc (theo SLO của đối tác). Không đặt timeout là để thread chờ vô hạn khi đối tác treo.

## 4. Sử dụng trong thực tế

### 4.1 Dừng sạch trong container

Ba cách đúng để Java nhận SIGTERM:

```dockerfile
# 1. Exec form: Java là PID 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
```

```bash
#!/bin/sh
# 2. Script khởi động cần chuẩn bị gì đó: kết thúc bằng exec để thay shell bằng Java
set -e
export JAVA_OPTS="${JAVA_OPTS:--XX:MaxRAMPercentage=75}"
exec java $JAVA_OPTS -jar /app/app.jar
```

```bash
# 3. Dùng init nhỏ khi ứng dụng có sinh process con (ví dụ gọi công cụ ngoài)
docker run --init order-service:dev
```

Và ở phía ứng dụng, Spring Boot dừng sạch: `server.shutdown=graceful` (mặc định từ Spring Boot 3.4) ngừng nhận request mới, chờ request đang chạy xong trong `spring.lifecycle.timeout-per-shutdown-phase` (mặc định 30 giây).

Kiểm chứng: `docker stop order` rồi `docker inspect order --format '{{.State.ExitCode}}'`: 143 hoặc 0 trong vài giây là tốt; 137 sau đúng 10 giây là tín hiệu không tới JVM hoặc dừng quá lâu. Log nên có dòng "Commencing graceful shutdown".

### 4.2 Chẩn đoán lỗi kết nối theo chặng

Quy trình ShopNow dùng khi `payment-service` báo lỗi gọi đối tác, chạy **từ trong container** đang gặp lỗi (mạng và DNS trong container khác máy chủ):

```bash
# 1. DNS
getent hosts payment-gw.partner.vn          # dùng đúng bộ phân giải như ứng dụng
dig +search payment-gw.partner.vn           # nếu image có dig; xem thời gian phản hồi

# 2. TCP
nc -vz -w 3 payment-gw.partner.vn 443       # open / refused / timed out

# 3. TLS + HTTP, kèm thời gian từng chặng
curl -sv -o /dev/null --connect-timeout 3 --max-time 15 \
  -w 'dns=%{time_namelookup} tcp=%{time_connect} tls=%{time_appconnect} ttfb=%{time_starttransfer} total=%{time_total}\n' \
  https://payment-gw.partner.vn/health
```

Kết quả kiểu `dns=0.004 tcp=0.031 tls=0.098 ttfb=11.902` chỉ thẳng: DNS, TCP, TLS đều nhanh; đối tác mất gần 12 giây trước byte đầu tiên. Đó là bằng chứng gửi đối tác, kết thúc tranh luận "lỗi mạng hay lỗi họ". Ngược lại `tcp` không bao giờ hoàn tất là vấn đề chặn mạng: kiểm tra egress của cluster, NetworkPolicy, firewall đối tác (danh sách IP được phép).

### 4.3 Xử lý "Too many open files"

```bash
PID=$(pgrep -f app.jar)
cat /proc/$PID/limits | grep "open files"          # giới hạn thật
ls /proc/$PID/fd | wc -l                            # đang mở bao nhiêu
ls -l /proc/$PID/fd | awk '{print $NF}' | sed 's/[0-9]*//g' | sort | uniq -c | sort -rn | head
ss -tanp | awk '{print $1}' | sort | uniq -c        # kết nối theo trạng thái
```

Ở sự cố của `notification-service`: 60.000 fd đang mở, gần hết là `socket:`; `ss` cho thấy hàng chục nghìn kết nối `ESTABLISHED` tới nhà cung cấp email. Nguyên nhân: mỗi email tạo một `HttpClient` mới mà không đóng. Sửa: một client dùng chung có pool giới hạn và timeout:

```java
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class HttpClients {
    @Bean
    HttpClient emailProviderClient() {
        return HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))      // timeout kết nối
            .version(HttpClient.Version.HTTP_1_1)
            .build();                                   // dùng chung cho mọi request: tái sử dụng kết nối
    }
}
```

Mỗi request đặt thêm `HttpRequest.newBuilder().timeout(Duration.ofSeconds(5))`. Nâng `ulimit -n` chỉ là biện pháp tạm khi số fd hợp lệ thật sự lớn (ví dụ server giữ nhiều kết nối WebSocket), không phải cách sửa rò rỉ.

### 4.4 DNS trong container và Kubernetes

```bash
cat /etc/resolv.conf
# nameserver 10.96.0.10
# search shopnow.svc.cluster.local svc.cluster.local cluster.local
# options ndots:5
```

Với cấu hình này, gọi `payment-gw.partner.vn` sinh các truy vấn `payment-gw.partner.vn.shopnow.svc.cluster.local`, `...svc.cluster.local`, `...cluster.local` (đều NXDOMAIN) trước khi hỏi tên đúng; mỗi tên hỏi cả A và AAAA. Cách giảm:

- Dùng **tên đầy đủ có dấu chấm cuối** (`payment-gw.partner.vn.`) trong cấu hình: bỏ qua danh sách `search`.
- Hoặc đặt `dnsConfig.options: ndots: 2` cho Pod chủ yếu gọi ra ngoài.
- Gọi service trong cluster bằng tên ngắn (`inventory-service`) vẫn nhanh vì khớp hậu tố đầu tiên.

Kiểm chứng: đo `time_namelookup` bằng `curl` trước và sau; ở ShopNow, độ trễ thêm 40 ms ở mục 1.1 giảm xuống dưới 2 ms.

### 4.5 Bộ công cụ tối thiểu

| Câu hỏi | Công cụ |
|---|---|
| Process nào ăn CPU, bộ nhớ? | `top`, `ps aux --sort=-%mem` |
| Process đang làm gì (Java)? | `jcmd <pid> Thread.print`, `kill -3 <pid>` (thread dump ra stdout) |
| Tên phân giải ra gì? | `getent hosts`, `dig`, `nslookup` |
| Có mở được kết nối không? | `nc -vz host port`, `curl -v` |
| Kết nối nào đang mở, trạng thái gì? | `ss -tanp`, `ss -s` |
| Ai đang nghe cổng nào? | `ss -ltnp` |
| Process gọi hệ thống gì, chờ ở đâu? | `strace -p <pid> -f -e trace=network` |
| Đĩa còn bao nhiêu? | `df -h`, `du -sh *` |

Một điểm hay quên: ứng dụng chỉ nghe `127.0.0.1` (`server.address=127.0.0.1`) thì từ ngoài container sẽ nhận "Connection refused"; `ss -ltnp` cho thấy địa chỉ đang nghe. Trong container, ứng dụng phải nghe `0.0.0.0`.

### 4.6 Debug container không có công cụ

Image tối giản (distroless) không có shell, `curl`, `ps`. Cách debug không cần đưa công cụ vào image production:

```bash
# Docker: chạy container công cụ dùng chung namespace mạng và PID của container đích
docker run --rm -it --network container:order --pid container:order nicolaka/netshoot

# Kubernetes: ephemeral container gắn vào Pod đang chạy
kubectl debug -it pod/order-7d9f-abcde --image=nicolaka/netshoot --target=order
```

Container công cụ thấy cùng mạng (cùng `localhost`, cùng DNS) và cùng process (với `--target` hoặc `--pid`) như container đích, nên mọi lệnh ở mục 4.2–4.4 chạy được. Đây là cách ShopNow giữ image production nhỏ và không có công cụ dư thừa mà vẫn điều tra được.

### 4.7 Ứng dụng Java "treo": lấy thread dump trong container

Service vẫn sống (process còn, cổng còn mở) nhưng không trả lời request. Trước khi khởi động lại (làm mất bằng chứng), lấy thread dump:

```bash
# JVM là PID 1 trong container: SIGQUIT in thread dump ra stdout, process không dừng
docker kill --signal=QUIT order        # hoặc: kubectl exec order-7d9f-abcde -- kill -3 1
docker logs order | sed -n '/Full thread dump/,/^Heap/p' > dump-1.txt
sleep 5
docker kill --signal=QUIT order
docker logs order | sed -n '/Full thread dump/,/^Heap/p' | tail -n +1 > dump-2.txt
```

Điểm quyết định khi đọc:

- Lấy **hai dump cách nhau vài giây**: thread đứng yên ở cùng một chỗ trong cả hai là thread đang kẹt.
- Tìm thread xử lý request (`http-nio-8080-exec-*` với Tomcat): tất cả đều ở `SocketInputStream.read` tới cùng một host là đang chờ một phụ thuộc không timeout; tất cả ở `HikariPool.getConnection` là cạn pool database; nhiều thread `BLOCKED` chờ cùng một khoá là tranh chấp khoá.
- SIGQUIT an toàn với JVM (không dừng process); với image có JDK, `jcmd 1 Thread.print` cho cùng kết quả.

Kết quả điều tra được ghi kèm vào postmortem; chỉ sau đó mới khởi động lại để khôi phục dịch vụ.

## 5. Bẫy thường gặp và sự cố

### 5.1 Shell làm PID 1 nuốt SIGTERM

- **Triệu chứng:** mỗi lần deploy có request lỗi; container luôn chết với exit code 137 sau đúng thời gian chờ.
- **Nguyên nhân gốc:** `ENTRYPOINT java -jar app.jar` (shell form) hoặc script không có `exec`.
- **Khắc phục ngay:** exec form hoặc `exec` trong script.
- **Phòng ngừa:** test tự động: dừng container và khẳng định exit code không phải 137, log có graceful shutdown.

### 5.2 Nhầm timeout với refused

- **Triệu chứng:** đội tăng timeout từ 5 lên 30 giây để "sửa" lỗi kết nối; mọi request chờ 30 giây rồi vẫn lỗi.
- **Nguyên nhân gốc:** đích bị chặn bởi firewall mới (không phản hồi); không phải đích chậm.
- **Khắc phục ngay:** kiểm tra bằng `nc -vz` từ trong container; mở luật mạng.
- **Phòng ngừa:** log phân biệt loại lỗi (connect timeout, read timeout, refused); runbook chẩn đoán theo chặng.

### 5.3 Rò rỉ file descriptor

- **Triệu chứng:** sau vài ngày chạy, service chết với "Too many open files"; khởi động lại thì hết, rồi lặp lại.
- **Nguyên nhân gốc:** client HTTP hoặc stream không đóng.
- **Khắc phục ngay:** khởi động lại; tăng tạm giới hạn.
- **Phòng ngừa:** client dùng chung có pool, `try-with-resources`; metric `process.files.open` (Micrometer) có cảnh báo khi tăng đều.

### 5.4 DNS chậm vì `ndots`

- **Triệu chứng:** gọi API bên ngoài từ Kubernetes chậm hơn từ máy ảo 20–50 ms mỗi request; DNS của cluster quá tải lúc cao điểm.
- **Nguyên nhân gốc:** `ndots:5` và danh sách `search` sinh nhiều truy vấn thừa cho mỗi tên ngoài.
- **Khắc phục ngay:** tên đầy đủ có dấu chấm cuối.
- **Phòng ngừa:** `ndots` thấp cho Pod gọi ra ngoài nhiều; cache DNS cục bộ trên node (NodeLocal DNSCache).

### 5.5 Gọi mạng không timeout

- **Triệu chứng:** đối tác treo, mọi thread xử lý request của service chờ mãi, service ngừng phục vụ.
- **Nguyên nhân gốc:** client không đặt timeout kết nối và đọc.
- **Khắc phục ngay:** khởi động lại, đặt timeout.
- **Phòng ngừa:** timeout bắt buộc trong cấu hình client dùng chung; circuit breaker cho phụ thuộc ngoài.

:::pitfall Debug từ máy chủ thay vì từ trong container
`curl` từ laptop hay từ node thành công không chứng minh container gọi được: container có DNS, `search`, mạng, NetworkPolicy, chứng chỉ tin cậy riêng. Luôn chạy kiểm tra từ cùng namespace mạng với ứng dụng (exec, ephemeral container).
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Cách chạy ứng dụng trong container | Nhận SIGTERM | Dọn zombie | Dùng khi |
|---|---|---|---|
| Exec form, ứng dụng là PID 1 | Có (nếu ứng dụng xử lý, như JVM) | Không | Ứng dụng Java thông thường |
| Script kết thúc bằng `exec` | Có | Không | Cần chuẩn bị môi trường trước |
| `tini` / `--init` làm PID 1 | Có (chuyển tiếp) | Có | Ứng dụng sinh process con |
| Shell form | **Không** | Không | Không nên |

| Công cụ debug | Ưu điểm | Nhược điểm |
|---|---|---|
| Công cụ cài sẵn trong image | Tiện | Image lớn, bề mặt tấn công rộng |
| Container công cụ dùng chung namespace | Image production gọn | Cần quyền chạy container debug |
| Quan sát từ bên ngoài (metric, trace) | Không chạm vào Pod | Không thay được kiểm tra trực tiếp |

## 7. Góc phỏng vấn

:::interview "SIGTERM và SIGKILL khác nhau thế nào? Vì sao ứng dụng trong container không dừng sạch khi không phải PID 1?"
SIGTERM (15) là yêu cầu dừng, process bắt được để dọn dẹp (JVM chạy shutdown hook, Spring Boot dừng nhận request và chờ request đang chạy); SIGKILL (9) không bắt được, kernel giết ngay. Docker và Kubernetes gửi SIGTERM, chờ (10 giây, hoặc `terminationGracePeriodSeconds` 30 giây), rồi SIGKILL; exit code 137 nghĩa là bị SIGKILL (hết thời gian hoặc OOM), 143 là kết thúc theo SIGTERM. Trong container, process đầu tiên là PID 1: kernel không áp hành vi mặc định cho tín hiệu nó không xử lý, và nó phải dọn zombie. Nếu ENTRYPOINT ở dạng chuỗi, `/bin/sh` là PID 1 và không chuyển SIGTERM cho Java, Java bị SIGKILL giữa chừng. Sửa bằng exec form, `exec` trong script, hoặc `tini`.
:::

:::interview "Một request từ client tới service đi qua những chặng nào? Debug lỗi kết nối bằng công cụ gì?"
Bốn chặng: DNS phân giải tên ra IP (lỗi: UnknownHost, hoặc chậm do `search`/`ndots`), TCP bắt tay SYN/SYN-ACK/ACK (không ai nghe cổng: RST, connection refused; bị chặn: không phản hồi, connect timeout), TLS kiểm tra chứng chỉ, tên miền, CA (SSLHandshakeException), HTTP (read timeout là đối tác chậm, 5xx là đối tác lỗi). Debug từ trong container: `getent hosts`/`dig`, `nc -vz`, `curl -v` với `-w` in thời gian từng chặng, `ss -tanp` xem kết nối; container không có công cụ thì dùng container công cụ dùng chung namespace hoặc `kubectl debug`. Xác định chặng đầu tiên thất bại thay vì đoán.
:::

:::interview "File descriptor là gì? Lỗi too many open files xử lý thế nào?"
Mỗi file, socket, pipe đang mở là một file descriptor của process; mỗi kết nối HTTP vào hay ra, mỗi kết nối database đều tốn một fd. `ulimit -n` giới hạn số fd mỗi process; vượt thì mở file hay socket lỗi `EMFILE`. Điều tra: `/proc/<pid>/limits`, đếm `/proc/<pid>/fd`, phân loại socket hay file, `ss` xem kết nối theo trạng thái và đích. Nguyên nhân thường là rò rỉ: client HTTP tạo mới mỗi request, stream không đóng, kết nối không timeout. Sửa gốc bằng client dùng chung có pool, `try-with-resources`, timeout; nâng giới hạn chỉ khi số fd hợp lệ thật sự lớn; giám sát số fd mở.
:::

## Key takeaways

- Trong container, ứng dụng là PID 1: dùng exec form hoặc `exec` để JVM nhận SIGTERM; `tini` khi có process con.
- SIGTERM để dừng sạch, SIGKILL sau thời gian chờ; exit 137 là bị giết (OOM hoặc quá hạn), 143 là dừng theo SIGTERM.
- Mọi kết nối là một file descriptor; "too many open files" thường là rò rỉ client hoặc stream, không phải giới hạn thấp.
- Request đi qua DNS, TCP, TLS, HTTP; phân biệt refused (RST) và timeout (không phản hồi), dùng `curl -w` để thấy chặng chậm.
- `ndots:5` của Kubernetes làm tên ngoài sinh nhiều truy vấn DNS; luôn debug từ trong namespace mạng của container và mọi lời gọi mạng đều có timeout.
