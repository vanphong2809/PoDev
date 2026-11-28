---
id: art-system-design-scaling-basics
slug: system-design-scaling-basics
title: "Scale dọc, scale ngang và load balancer: service stateless, L4/L7, health check"
summary: "Khi một máy chủ không đủ: scale dọc và scale ngang, vì sao service phải stateless, load balancer L4 và L7 khác nhau thế nào, các thuật toán phân tải và health check loại instance hỏng."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 24
tags: [scalability, horizontal-scaling, stateless, load-balancer, health-check, session]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-01, q-system-design-02]
relatedArticles: [system-design-fundamentals, system-design-caching, system-design-consistent-hashing, system-design-api-gateway, system-design-realtime]
---

"Scale ngang" nghe đơn giản: thêm máy là xong. Trên thực tế, ShopNow thêm instance thứ hai thì khách bắt đầu bị đăng xuất ngẫu nhiên, ảnh vừa tải lên biến mất, và job gửi email chạy hai lần. Lý do không nằm ở load balancer mà ở chỗ ứng dụng đang giữ **trạng thái** trên chính máy chủ của nó. Bài này giải thích hai cách mở rộng, điều kiện để scale ngang chạy đúng, và load balancer chia việc, phát hiện máy hỏng ra sao.

## 1. Tổng quan: scale là gì và tại sao cần

Mục này trả lời: khi nào một máy chủ không còn đủ, hai hướng mở rộng khác nhau ở đâu, và load balancer đóng vai trò gì.

### 1.1 Vấn đề cần giải quyết

Order service của **ShopNow** chạy trên một máy 8 nhân, 32 GB RAM. Ba vấn đề lần lượt xuất hiện:

- Giờ cao điểm CPU lên 95%, độ trễ tăng gấp năm lần. Nâng lên máy 32 nhân giải quyết được một năm, rồi lại đầy, và không còn máy lớn hơn với giá hợp lý.
- Mỗi lần cập nhật phiên bản, dịch vụ ngừng 2 phút; máy chủ hỏng phần cứng một lần, ngừng 3 tiếng.
- Đội thêm instance thứ hai sau load balancer: khách bị đăng xuất giữa chừng, giỏ hàng lúc có lúc không, ảnh đánh giá tải lên "biến mất" khi tải lại trang.

### 1.2 Scale là gì

**Scalability** (khả năng mở rộng) là khả năng hệ thống phục vụ thêm tải bằng cách thêm tài nguyên, mà không phải thiết kế lại. Có hai hướng:

- **Scale dọc** (*vertical*, *scale up*): thay bằng máy mạnh hơn (nhiều CPU, RAM hơn).
- **Scale ngang** (*horizontal*, *scale out*): thêm nhiều máy giống nhau, chia tải giữa chúng.

**Load balancer** là thành phần đứng trước nhóm máy, nhận mọi request và chia cho các máy phía sau, đồng thời ngừng gửi tới máy hỏng.

Hình dung quầy thu ngân siêu thị. Scale dọc là thay thu ngân bằng người tính tiền nhanh gấp đôi; tới một lúc không ai nhanh hơn được nữa, và người đó nghỉ ốm là cả siêu thị đứng. Scale ngang là mở thêm quầy; người quản lý ở đầu hàng (load balancer) chỉ khách sang quầy trống, và quầy nào đóng thì không chỉ khách sang đó. Điều kiện để mở thêm quầy: khách thanh toán ở quầy nào cũng được, nghĩa là không quầy nào giữ "giỏ hàng" riêng của khách.

```text
             Khách hàng
                 |
          +--------------+
          | Load balancer |  health check mỗi vài giây
          +--------------+
          /       |       \
   instance 1  instance 2  instance 3     (giống hệt nhau, không giữ trạng thái)
          \       |       /
     Redis (session, cache)   PostgreSQL   Object storage (file)
```

### 1.3 Dùng để làm gì

- **Chịu thêm tải**: thêm instance khi tải tăng, bớt khi tải giảm (tự động mở rộng).
- **Chịu hỏng**: một instance chết, các instance còn lại phục vụ tiếp.
- **Deploy không ngừng dịch vụ**: thay từng instance một (rolling deploy) trong khi các instance khác vẫn nhận request.
- **Tách loại traffic**: load balancer L7 gửi `/api/orders` tới order service, `/api/search` tới search service.

### 1.4 Vì sao scale ngang (và khi nào scale dọc là đủ)

| Tiêu chí | Scale dọc | Scale ngang |
|---|---|---|
| Giới hạn | Máy lớn nhất có thể mua | Gần như không, nếu thiết kế đúng |
| Chịu hỏng | Không: một máy là điểm hỏng duy nhất | Có: mất một instance, còn các instance khác |
| Thay đổi code | Không cần | Service phải stateless |
| Chi phí | Máy lớn đắt hơn tỉ lệ thuận | Nhiều máy nhỏ, trả theo nhu cầu |
| Độ phức tạp vận hành | Thấp | Cần load balancer, health check, dữ liệu dùng chung |

**Khi nào scale dọc là đủ:** tải còn nằm trong khả năng một máy với dư địa, và chấp nhận được thời gian ngừng khi máy hỏng. Database quan hệ thường được scale dọc trước tiên (máy database mạnh hơn là cách rẻ nhất để có thêm năng lực), vì scale ngang cho ghi của database phức tạp hơn nhiều (bài [Partitioning và sharding](database-partitioning-sharding)). Với service ứng dụng, chạy tối thiểu hai instance gần như luôn đáng, chỉ để chịu hỏng và deploy không ngừng.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** [System design nhập môn](system-design-fundamentals) (hành trình của một request, availability).

- **Mục 2**: thuật ngữ (stateless, sticky session, L4, L7, health check...).
- **Mục 3**: trạng thái nằm ở đâu và cách đưa ra ngoài; load balancer L4 và L7; thuật toán phân tải; health check.
- **Mục 4**: đưa session ra Redis, cấu hình load balancer, kiểm chứng bằng cách tắt một instance giữa lúc chịu tải.
- **Mục 5–6**: các bẫy; chọn hướng mở rộng.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn biến được một service giữ trạng thái thành stateless, chọn được loại load balancer và thuật toán phù hợp, và cấu hình được health check loại máy hỏng mà không giết nhầm máy khoẻ.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng trong bài.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Stateless service** | Instance không giữ dữ liệu nào cần cho request sau; request nào gửi tới instance nào cũng được | Session lưu ở Redis |
| **Stateful** | Instance giữ dữ liệu riêng (session trong RAM, file trên đĩa cục bộ) | Giỏ hàng trong `HttpSession` lưu trên heap |
| **Sticky session** | Load balancer luôn gửi một khách tới cùng một instance | Cookie `AWSALB` |
| **L4 load balancer** | Phân tải ở tầng vận chuyển (TCP/UDP), chỉ nhìn IP và cổng | AWS NLB, kube-proxy |
| **L7 load balancer** | Phân tải ở tầng ứng dụng (HTTP), đọc được đường dẫn, header, cookie | Nginx, Envoy, AWS ALB |
| **TLS termination** | Load balancer giải mã HTTPS, gửi vào trong bằng HTTP hoặc mã hoá lại | Chứng chỉ đặt ở ALB |
| **Health check** | Load balancer định kỳ hỏi instance còn khoẻ không | `GET /actuator/health/readiness` |
| **Connection draining** | Ngừng gửi request mới tới instance sắp tắt nhưng chờ request đang chạy xong | Deregistration delay của ALB |
| **Autoscaling** | Tự thêm hoặc bớt instance theo metric | Thêm instance khi CPU trên 70% |

**Mô hình tư duy:** scale ngang biến "một máy" thành "một nhóm máy có thể thay thế cho nhau". Mọi thứ phá vỡ tính **có thể thay thế** (dữ liệu chỉ nằm trên một instance, việc chỉ một instance được làm) phải được đưa ra khỏi instance trước khi thêm máy.

## 3. Cơ chế hoạt động

Mục này giải thích trạng thái nằm ở đâu trong một service, load balancer chọn instance thế nào, và làm sao nó biết instance nào hỏng.

### 3.1 Trạng thái ẩn trong một service và nơi đưa nó ra

Một service Spring Boot "bình thường" thường giữ trạng thái ở năm chỗ mà người viết không để ý. Với một instance, chúng vô hại; với hai instance, mỗi chỗ gây một loại lỗi:

| Trạng thái | Ví dụ ở ShopNow | Lỗi khi có nhiều instance | Đưa ra đâu |
|---|---|---|---|
| Session HTTP trên heap | Đăng nhập, giỏ hàng | Request sang instance khác: mất đăng nhập | Redis (Spring Session) hoặc token tự chứa (JWT) |
| File trên đĩa cục bộ | Ảnh đánh giá tải lên `/var/uploads` | Instance khác không có file | Object storage (S3, MinIO) |
| Cache trong bộ nhớ | Danh mục sản phẩm trong `HashMap` | Mỗi instance thấy dữ liệu khác nhau sau khi cập nhật | Cache có TTL ngắn, hoặc Redis (bài [Caching](system-design-caching)) |
| Job định kỳ | `@Scheduled` gửi báo cáo 2 giờ sáng | Mọi instance cùng chạy, báo cáo gửi N lần | Khoá phân tán (ShedLock) hoặc deployment riêng |
| Bộ đếm, giới hạn trong RAM | Đếm số lần đăng nhập sai | Mỗi instance đếm riêng, giới hạn bị chia N | Redis |

Sơ đồ dưới đây cho thấy vì sao sticky session (một cách "chữa cháy" phổ biến) không đủ, so với đưa session ra Redis:

```flow
title: Instance 1 chết: sticky session mất giỏ hàng, session trong Redis thì không
actors: Khách, Load balancer, Instance 1, Instance 2
Khách -> Load balancer: thêm tai nghe vào giỏ (cookie gắn Instance 1) | Sticky session: khách luôn được gửi về Instance 1.
Load balancer -> Instance 1: request | Giỏ hàng nằm trong HttpSession trên heap của Instance 1.
note Instance 1: tiến trình bị dừng (deploy hoặc lỗi) | Mọi session trên heap mất theo.
Khách -> Load balancer: xem giỏ hàng
Load balancer -> Instance 2: chuyển sang instance còn sống | Không còn cách nào giữ khách ở Instance 1.
Instance 2 --> Khách: giỏ trống, yêu cầu đăng nhập lại | Với sticky session: dữ liệu mất.
note: Nếu session nằm ở Redis, Instance 2 đọc được ngay giỏ hàng; khách không nhận ra có instance vừa chết
```

Các bước để một service trở thành stateless:

1. **Liệt kê** mọi chỗ ghi dữ liệu không đi vào database: `HttpSession`, field có thể thay đổi của bean singleton, `static` map, ghi file, `@Scheduled`.
2. **Phân loại**: dữ liệu cần bền và dùng chung (session, file) đưa ra kho dùng chung; dữ liệu chỉ để tăng tốc (cache cục bộ) giữ được nếu chấp nhận mỗi instance lệch nhau vài phút; việc chỉ được làm một lần (job) cần khoá hoặc tách ra.
3. **Thử** bằng cách chạy hai instance ở môi trường test với load balancer **round robin không sticky**: mọi lỗi kiểu "lúc có lúc không" sẽ lộ ra ngay.

Hệ quả thực tế: stateless không có nghĩa "không có trạng thái", mà là trạng thái nằm **ngoài** instance. Instance có thể bị tạo, bị giết, bị thay bất cứ lúc nào (autoscaling, Kubernetes dời pod) mà không mất gì.

### 3.2 Load balancer L4 và L7

Hai loại load balancer làm việc ở hai tầng khác nhau của mô hình mạng:

1. **L4 (tầng vận chuyển)** nhận một **kết nối** TCP (hoặc gói UDP), chọn một instance chỉ dựa vào IP và cổng, rồi chuyển toàn bộ dữ liệu của kết nối đó sang instance ấy. Nó không đọc nội dung, không biết đây là HTTP hay giao thức gì. Rất nhanh, chịu được hàng triệu kết nối, giữ nguyên TLS tới tận instance nếu muốn.
2. **L7 (tầng ứng dụng)** kết thúc kết nối của client, **đọc từng request HTTP** (đường dẫn, host, header, cookie), chọn instance **cho từng request**, rồi mở (hoặc dùng lại) kết nối riêng tới instance đó. Nó làm được những việc L4 không làm được: định tuyến theo đường dẫn, kết thúc TLS, thêm header `X-Forwarded-For`, nén, thử lại request trên instance khác, giới hạn tần suất.

| | L4 | L7 |
|---|---|---|
| Đơn vị phân tải | Kết nối | Request |
| Nhìn thấy | IP, cổng | URL, header, cookie, body |
| Định tuyến theo đường dẫn | Không | Có |
| TLS | Chuyển nguyên hoặc kết thúc (tuỳ sản phẩm) | Thường kết thúc tại đây |
| Độ trễ thêm | Rất thấp | Thấp, cao hơn L4 |
| Ví dụ | AWS NLB, kube-proxy (Service của Kubernetes) | Nginx, HAProxy chế độ HTTP, Envoy, AWS ALB, Ingress |

Một khác biệt hay gây sự cố: với **kết nối sống lâu** (HTTP/2, gRPC, WebSocket), L4 phân tải theo kết nối nên một client mở một kết nối và gửi hàng nghìn request qua nó sẽ dồn **toàn bộ** vào một instance. Service gọi nhau bằng gRPC qua Service của Kubernetes (L4) thường thấy một pod quá tải trong khi các pod khác rảnh. Cách xử lý là load balancer L7 hiểu HTTP/2 (Envoy, service mesh) hoặc phân tải phía client.

Hệ quả thực tế: hệ thống web thường có cả hai: L4 ở rìa (nhận lượng kết nối lớn, chống tấn công ở tầng mạng) và L7 phía sau (định tuyến theo đường dẫn, kết thúc TLS). Khi chỉ chọn một cho API HTTP, L7 cho nhiều khả năng hơn với chi phí độ trễ không đáng kể.

### 3.3 Thuật toán phân tải

Load balancer chọn instance cho mỗi request (L7) hoặc kết nối (L4) theo một thuật toán:

| Thuật toán | Cách chọn | Hợp khi | Điểm yếu |
|---|---|---|---|
| **Round robin** | Lần lượt từng instance | Các instance giống nhau, request tương đương nhau | Không biết instance nào đang bận |
| **Weighted round robin** | Instance mạnh hơn nhận nhiều hơn theo trọng số | Máy không đồng đều, chuyển dần traffic sang bản mới (canary) | Trọng số tĩnh |
| **Least connections** | Instance đang giữ ít kết nối/request nhất | Request dài ngắn khác nhau nhiều | Cần theo dõi trạng thái mọi instance |
| **Power of two choices** | Chọn ngẫu nhiên hai instance, lấy cái ít tải hơn | Nhiều load balancer cùng chia cho nhiều instance | Gần tối ưu, rất rẻ |
| **Hash theo khoá** (IP, header, cookie) | Cùng khoá luôn tới cùng instance | Cần cache cục bộ hiệu quả theo khoá | Thêm bớt instance làm xáo trộn (bài [Consistent hashing](system-design-consistent-hashing)) |

"Power of two choices" đáng biết vì lý do thú vị: khi có nhiều load balancer độc lập cùng dùng least connections, chúng cùng thấy một instance "đang rảnh nhất" và cùng dồn request vào nó (hiệu ứng bầy đàn). Chọn ngẫu nhiên hai rồi lấy cái tốt hơn tránh được bầy đàn mà vẫn cho phân bố gần đều; Envoy và Nginx (`random two least_conn`) đều hỗ trợ.

### 3.4 Health check: biết instance nào hỏng

Load balancer phải ngừng gửi request tới instance hỏng. Có hai cách phát hiện:

1. **Chủ động** (*active*): định kỳ gọi một endpoint của instance (ví dụ mỗi 10 giây), lỗi hoặc quá thời gian liên tiếp N lần thì loại; thành công liên tiếp M lần thì đưa lại.
2. **Thụ động** (*passive*): quan sát request thật; instance trả lỗi kết nối hoặc 5xx liên tục thì tạm loại.

Sơ đồ dưới đây cho thấy health check chủ động loại một instance và đưa nó trở lại:

```flow
title: Health check loại instance hỏng rồi đưa lại khi hồi phục
actors: Load balancer, Instance 1, Instance 2
Load balancer -> Instance 1: GET /actuator/health/readiness | Kiểm tra định kỳ, ví dụ mỗi 10 giây, timeout 2 giây.
Instance 1 -x Load balancer: timeout (lần 1) | Instance 1 đang nghẽn vì hết connection database.
Load balancer -> Instance 1: kiểm tra lại
Instance 1 -x Load balancer: timeout (lần 2) | Đạt ngưỡng 2 lần lỗi liên tiếp.
Load balancer -> Load balancer: loại Instance 1 khỏi danh sách | Request mới chỉ còn đi tới Instance 2.
Load balancer -> Instance 2: mọi request mới | Instance 2 phải đủ sức gánh thêm phần của Instance 1.
Load balancer -> Instance 1: tiếp tục kiểm tra
Instance 1 --> Load balancer: 200 OK (3 lần liên tiếp) | Đạt ngưỡng hồi phục.
Load balancer -> Load balancer: đưa Instance 1 trở lại
```

Các tham số và lựa chọn của health check:

- **Chu kỳ, timeout, ngưỡng**: ví dụ AWS ALB mặc định kiểm tra mỗi 30 giây, timeout 5 giây, 2 lần lỗi thì loại, 5 lần thành công thì đưa lại. Ngưỡng thấp phát hiện nhanh nhưng dễ loại nhầm khi instance chỉ chậm thoáng qua; ngưỡng cao an toàn hơn nhưng instance hỏng còn nhận request lâu hơn.
- **Endpoint kiểm tra cái gì**: chỉ "tiến trình còn sống" hay cả "database có kết nối được không"? Nếu endpoint gồm database và database chập chờn, **mọi** instance cùng bị loại và load balancer không còn đích nào; nhiều load balancer khi đó gửi tới tất cả (*fail open*), số khác trả lỗi 503. Trong Spring Boot và Kubernetes, câu hỏi này tương ứng với liveness và readiness (bài [Spring Boot production](spring-boot-production)).
- **Connection draining**: khi loại một instance có kế hoạch (deploy), load balancer ngừng gửi request **mới** nhưng chờ request **đang chạy** hoàn thành trong một khoảng (ALB gọi là *deregistration delay*, mặc định 300 giây). Không có bước này, mỗi lần deploy cắt ngang các request dang dở.

Hệ quả thực tế: health check là thứ biến "nhiều instance" thành "chịu hỏng". Không có nó, load balancer vẫn gửi một phần ba request tới instance đã chết, và tỉ lệ lỗi là một phần ba.

## 4. Sử dụng trong thực tế

Phần này biến order service của ShopNow thành stateless, cấu hình load balancer, và kiểm chứng bằng cách tắt một instance giữa lúc chịu tải.

### 4.1 Đưa session ra Redis bằng Spring Session

Giỏ hàng và trạng thái đăng nhập đang nằm trong `HttpSession` trên heap. Spring Session thay nơi lưu `HttpSession` bằng Redis mà không phải sửa code dùng session:

```xml
<dependency>
    <groupId>org.springframework.session</groupId>
    <artifactId>spring-session-data-redis</artifactId>
</dependency>
<dependency>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-data-redis</artifactId>
</dependency>
```

```yaml
spring:
  data:
    redis:
      host: redis.shopnow.internal
      port: 6379
  session:
    timeout: 30m                    # session hết hạn sau 30 phút không hoạt động
    redis:
      namespace: shopnow:session    # tiền tố khoá trong Redis
```

Code controller giữ nguyên `session.setAttribute("cart", cart)`; Spring Boot thấy thư viện Spring Session Redis trong classpath và tự cấu hình bộ lọc thay thế `HttpSession`. Các điểm quyết định:

1. **Object lưu vào session phải serialize được** (mặc định dùng Java serialization, nên `Cart` phải `implements Serializable`); đổi cấu trúc class sau khi deploy có thể làm session cũ không đọc được. Lưu dữ liệu nhỏ, ổn định (id giỏ hàng) thay vì cả object lớn.
2. **Redis trở thành phụ thuộc trên đường đi chính**: Redis chết là mọi khách mất đăng nhập. Cần Redis có bản sao và failover (bài [Caching](system-design-caching) và chủ đề Redis).
3. **Thay thế bằng token tự chứa** (JWT): trạng thái đăng nhập nằm trong token ở phía client, server không lưu gì. Hợp với đăng nhập, nhưng giỏ hàng vẫn nên nằm ở server (Redis hoặc database) để không mất khi khách đổi thiết bị.

Kiểm chứng: đăng nhập, thêm sản phẩm vào giỏ, rồi khởi động lại instance đang phục vụ; tải lại trang, giỏ hàng và trạng thái đăng nhập phải còn nguyên. `redis-cli --scan --pattern 'shopnow:session:*' | head` cho thấy các khoá session.

### 4.2 File tải lên đi thẳng tới object storage

Ảnh đánh giá tải lên `/var/uploads` của một instance thì các instance khác không thấy. Thay vì service nhận file rồi lưu, cho client tải thẳng lên object storage bằng **URL ký sẵn** (presigned URL) do service cấp:

```java
@RestController
@RequestMapping("/api/reviews/uploads")
class ReviewUploadController {
    private final S3Presigner presigner;

    ReviewUploadController(S3Presigner presigner) { this.presigner = presigner; }

    @PostMapping
    UploadTicket requestUpload(@RequestParam String contentType) {
        String key = "reviews/" + UUID.randomUUID();
        PutObjectRequest put = PutObjectRequest.builder()
                .bucket("shopnow-media").key(key).contentType(contentType).build();
        PresignedPutObjectRequest signed = presigner.presignPutObject(r -> r
                .signatureDuration(Duration.ofMinutes(5))     // URL chỉ dùng được 5 phút
                .putObjectRequest(put));
        return new UploadTicket(key, signed.url().toString());
    }
}
```

Luồng: client xin URL, tải file thẳng lên bucket bằng `PUT` tới URL đó, rồi gửi `key` kèm nội dung đánh giá. Service không còn ghi đĩa cục bộ, không còn nhận những request lớn chiếm thread lâu, và mọi instance thấy cùng một file. Giới hạn kiểu file, kích thước và thời hạn URL ngắn để URL bị lộ không bị lạm dụng.

### 4.3 Cấu hình load balancer L7 với Nginx

Đoạn cấu hình dưới đây cho Nginx đứng trước ba instance order service: phân tải theo số request đang xử lý, loại tạm instance lỗi, định tuyến theo đường dẫn.

```text
upstream order_service {
    least_conn;                                        # instance đang xử lý ít request nhất
    server 10.0.1.11:8080 max_fails=3 fail_timeout=10s;
    server 10.0.1.12:8080 max_fails=3 fail_timeout=10s;
    server 10.0.1.13:8080 max_fails=3 fail_timeout=10s;
    keepalive 64;                                      # giữ kết nối tới instance, không mở mới mỗi request
}

server {
    listen 443 ssl;
    server_name api.shopnow.vn;
    # ssl_certificate ... (kết thúc TLS tại đây)

    location /api/orders/ {
        proxy_pass http://order_service;
        proxy_http_version 1.1;
        proxy_set_header Connection "";                # cần cho keepalive tới upstream
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_connect_timeout 2s;
        proxy_read_timeout 10s;
        proxy_next_upstream error timeout;             # thử instance khác khi không kết nối được
    }
}
```

Các điểm quyết định:

1. **`max_fails`, `fail_timeout`** là health check **thụ động** của Nginx bản mã nguồn mở: 3 lần lỗi trong 10 giây thì tạm loại instance 10 giây. Health check chủ động (gọi endpoint định kỳ) có ở Nginx Plus, HAProxy, Envoy và load balancer của cloud.
2. **`proxy_next_upstream error timeout`** thử lại trên instance khác khi lỗi kết nối hoặc timeout. Cẩn thận: với `POST /api/orders` đã tới được instance nhưng chậm trả lời, thử lại có thể tạo **hai** đơn. Nginx mặc định không thử lại request không idempotent (`POST`) sau khi đã gửi đi; giữ mặc định đó, và dùng khoá idempotency (bài [Idempotency](system-design-idempotency)).
3. **`X-Forwarded-For`**: service thấy IP của Nginx thay vì IP khách; header này mang IP thật. Spring Boot cần `server.forward-headers-strategy=native` (hoặc `framework`) để đọc nó.

### 4.4 Trong Kubernetes: Service, Ingress và readiness

Trên Kubernetes, hai tầng load balancer có sẵn: **Service** (L4, do kube-proxy thực hiện bằng quy tắc iptables hoặc IPVS) phân tải kết nối tới các pod, và **Ingress** (L7, ví dụ ingress-nginx) định tuyến HTTP từ bên ngoài. Health check chính là **readiness probe**: pod chưa sẵn sàng bị gỡ khỏi danh sách endpoint của Service, không nhận traffic.

```yaml
apiVersion: apps/v1
kind: Deployment
metadata: { name: order-service }
spec:
  replicas: 3
  strategy:
    rollingUpdate: { maxUnavailable: 0, maxSurge: 1 }   # luôn đủ 3 pod sẵn sàng khi deploy
  template:
    spec:
      containers:
        - name: app
          image: shopnow/order-service:1.42.0
          readinessProbe:
            httpGet: { path: /actuator/health/readiness, port: 8081 }
            periodSeconds: 5
            failureThreshold: 2
```

`maxUnavailable: 0` buộc Kubernetes tạo pod mới và chờ nó **sẵn sàng** trước khi tắt pod cũ, nên số pod phục vụ không bao giờ giảm trong lúc deploy. Kết hợp với graceful shutdown của Spring Boot (bài [Bean scope và lifecycle](spring-bean-scope-lifecycle)), deploy không cắt request nào.

### 4.5 Kiểm chứng: tắt một instance giữa lúc chịu tải

Thiết kế chịu hỏng chỉ đáng tin khi đã thử. Trên staging:

1. Chạy load test ở mức tải bình thường (ví dụ 500 RPS) vào `/api/orders` qua load balancer.
2. Giữa chừng, tắt cứng một instance (`kill -9` hoặc xoá pod với `--grace-period=0`).
3. Ghi lại: số request lỗi, thời gian từ lúc tắt tới lúc load balancer ngừng gửi tới instance đó, độ trễ p99 của các instance còn lại.

Kết quả mong đợi với cấu hình ở mục 4.3–4.4: một số ít request đang chạy trên instance bị giết lỗi (không tránh được với `kill -9`), lỗi dừng sau tối đa vài chu kỳ health check, khách không bị đăng xuất (session ở Redis), và hai instance còn lại gánh được 500 RPS với p99 trong mục tiêu. Nếu p99 vượt mục tiêu, số instance tối thiểu phải tính theo nguyên tắc "mất một instance vẫn đủ" (N+1). Lặp lại với tắt **êm** (`SIGTERM`, deploy bình thường): kết quả đúng là **không** có request lỗi nào.

## 5. Bẫy thường gặp và sự cố

### 5.1 Dùng sticky session thay cho stateless

- **Triệu chứng:** khách bị đăng xuất mỗi lần deploy; một instance quá tải trong khi instance khác rảnh.
- **Nguyên nhân:** session nằm trên heap, sticky session giữ khách ở một instance; instance chết là mất session, và khách "nặng" dồn vào một chỗ.
- **Cách phát hiện:** chạy test với load balancer không sticky; lỗi "lúc có lúc không" lộ ra.
- **Cách sửa:** đưa session ra Redis hoặc dùng token tự chứa (mục 4.1); bỏ sticky.

### 5.2 Health check quá nặng hoặc quá nhạy

- **Triệu chứng:** database chập chờn 20 giây, mọi instance bị loại cùng lúc, toàn bộ trang trả 503; hoặc instance bị loại rồi đưa lại liên tục.
- **Nguyên nhân:** endpoint kiểm tra gồm phụ thuộc dùng chung; ngưỡng quá thấp.
- **Cách sửa:** health check của load balancer phản ánh khả năng **của chính instance**; dùng ngưỡng nhiều lần liên tiếp; tách liveness và readiness.

### 5.3 Job định kỳ chạy N lần

- **Triệu chứng:** sau khi tăng lên 4 instance, khách nhận 4 email nhắc giỏ hàng.
- **Nguyên nhân:** mỗi instance có bộ lập lịch riêng.
- **Cách sửa:** khoá phân tán cho job (ShedLock, bài [Mô hình đồng thời trong Spring](spring-concurrency-models)), hoặc tách job sang một deployment một instance.

:::pitfall gRPC qua load balancer L4
Service gọi nhau bằng gRPC qua Service của Kubernetes: mỗi client mở một kết nối HTTP/2 và giữ nó, nên toàn bộ request của client đó đi vào một pod. Thêm pod không giảm tải cho pod đang quá tải. Dùng load balancer L7 hiểu HTTP/2 hoặc phân tải phía client.
:::

## 6. Trade-off, so sánh và khi nào không dùng

| Lựa chọn | Ưu | Nhược | Chọn khi |
|---|---|---|---|
| Scale dọc | Không đổi code, vận hành đơn giản | Giới hạn trần, điểm hỏng duy nhất | Database, tải còn nhỏ |
| Scale ngang service | Gần như không giới hạn, chịu hỏng | Phải stateless, cần load balancer | Mọi service ứng dụng ở production |
| Sticky session | Không đổi code | Mất session khi instance chết, phân tải lệch | Chỉ để chuyển tiếp tạm thời |
| Session ở Redis | Instance thay thế được cho nhau | Thêm phụ thuộc, cần Redis có dự phòng | Ứng dụng web có session |
| Token tự chứa (JWT) | Server không lưu gì | Khó thu hồi trước hạn, token lớn | API, đăng nhập giữa nhiều service |
| L4 | Nhanh, chịu lượng kết nối lớn | Không định tuyến theo nội dung, lệch với kết nối dài | Rìa mạng, giao thức không phải HTTP |
| L7 | Định tuyến theo đường dẫn, thử lại, TLS | Độ trễ cao hơn một chút | API HTTP |

## 7. Góc phỏng vấn

:::interview "Scale dọc và scale ngang khác nhau thế nào? Vì sao service cần stateless?"
Scale dọc là máy mạnh hơn: đơn giản nhưng có trần và là điểm hỏng duy nhất. Scale ngang là thêm máy giống nhau sau load balancer: gần như không giới hạn, chịu hỏng, deploy không ngừng. Điều kiện là instance thay thế được cho nhau, nên trạng thái (session, file, cache, job) phải nằm ngoài instance. Điểm cộng: kể được năm chỗ trạng thái hay ẩn (mục 3.1) và vì sao sticky session chỉ là chữa cháy.
:::

:::interview "Load balancer L4 và L7 khác nhau ra sao? Health check thế nào?"
L4 phân tải theo kết nối, chỉ thấy IP và cổng; L7 đọc HTTP, phân tải theo request, định tuyến theo đường dẫn, kết thúc TLS. Thuật toán: round robin, least connections, power of two choices, hash. Health check chủ động và thụ động, ngưỡng nhiều lần liên tiếp, connection draining khi deploy. Điểm cộng: lệch tải với HTTP/2 qua L4; không đưa database vào health check của từng instance.
:::

## Key takeaways

- Scale dọc đơn giản nhưng có trần và là điểm hỏng duy nhất; scale ngang chịu được tải và hỏng nếu instance thay thế được cho nhau.
- Stateless nghĩa là trạng thái nằm ngoài instance: session ở Redis, file ở object storage, job có khoá, cache chấp nhận lệch.
- L4 phân tải theo kết nối, L7 theo request và đọc được HTTP; kết nối dài (HTTP/2, gRPC) qua L4 dễ dồn tải vào một instance.
- Health check loại instance hỏng theo ngưỡng nhiều lần liên tiếp; không để phụ thuộc dùng chung làm mọi instance bị loại cùng lúc.
- Kiểm chứng bằng cách tắt một instance giữa lúc chịu tải; số instance tối thiểu tính theo nguyên tắc mất một vẫn đủ.
