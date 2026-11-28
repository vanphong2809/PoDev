---
id: art-system-design-fundamentals
slug: system-design-fundamentals
title: "System design nhập môn: một request đi qua những gì, đo hệ thống bằng gì"
summary: "Hệ thống phân tán nhìn từ một request: DNS, CDN, load balancer, service, cache, database; latency, throughput, availability; con số độ trễ cần nhớ và cách ước lượng nhanh tải, dung lượng."
topic: system-design
subtopic: "Nền tảng"
level: basic
readTimeMin: 26
tags: [system-design, latency, throughput, availability, estimation, cdn, load-balancer]
updatedAt: 2026-11-13
relatedQuestions: [q-system-design-07, q-system-design-08, q-system-design-09]
relatedArticles: [system-design-scaling-basics, system-design-caching, system-design-communication, system-design-interview-approach, system-design-monolith-microservices, system-design-data-storage]
---

Khi được hỏi "thiết kế hệ thống X", nhiều người nhảy ngay vào vẽ Kafka, Redis, microservice. Người phỏng vấn thì muốn thấy điều ngược lại: bạn hiểu một request đi qua những thành phần nào, mỗi thành phần tốn bao nhiêu thời gian, hệ thống cần chịu bao nhiêu tải, và cần sẵn sàng tới mức nào. Bài này xây nền đó, để các bài sau về cache, hàng đợi, nhất quán có chỗ bám.

## 1. Tổng quan: system design là gì và vì sao cần

Mục này trả lời: system design giải quyết vấn đề gì, một hệ thống web điển hình gồm những gì, và đo nó bằng những con số nào.

### 1.1 Vấn đề cần giải quyết

Năm đầu, **ShopNow** chạy trên một máy chủ: một ứng dụng Spring Boot và một PostgreSQL. Khi số khách tăng, ba chuyện xảy ra:

- Trang sản phẩm từ 200 ms thành 3 giây vào giờ cao điểm, và không ai biết thời gian đó nằm ở đâu: mạng, ứng dụng hay database.
- Máy chủ khởi động lại để cập nhật bản vá, trang web ngừng 10 phút; đội kinh doanh hỏi "hệ thống sẵn sàng bao nhiêu phần trăm" và không ai trả lời được.
- Trước đợt khuyến mãi 11/11, giám đốc hỏi "cần bao nhiêu máy chủ"; câu trả lời là "chắc gấp đôi".

Cả ba câu hỏi đều thuộc system design: hệ thống gồm những thành phần nào, mỗi thành phần đóng góp bao nhiêu vào độ trễ và rủi ro, và cần bao nhiêu tài nguyên cho một mức tải cụ thể.

### 1.2 System design là gì

**System design** là việc chọn các thành phần (máy chủ, load balancer, cache, database, hàng đợi), cách chúng nối với nhau và cách dữ liệu đi qua chúng, sao cho hệ thống đáp ứng **yêu cầu chức năng** (làm được gì: đặt hàng, xem sản phẩm) và **yêu cầu phi chức năng** (làm tốt tới mức nào: nhanh bao nhiêu, chịu bao nhiêu người, ngừng tối đa bao lâu).

Hình dung một nhà hàng. Món ăn là yêu cầu chức năng. Còn phục vụ được 50 hay 500 khách một tối, món ra trong 10 hay 40 phút, bếp hỏng một bếp lò thì có ngừng phục vụ không: đó là yêu cầu phi chức năng, và chúng quyết định bố trí bếp, số đầu bếp, quầy chuẩn bị sẵn. System design là việc bố trí nhà bếp đó cho hệ thống phần mềm.

```text
 Trình duyệt / app
       |
      DNS  ---> tên miền thành địa chỉ IP
       |
      CDN  ---> ảnh, CSS, JS (tĩnh), gần người dùng
       |
 Load balancer ---> chia request cho nhiều instance
       |
 Service (Spring Boot) x N
     |          |
   Cache      Database      Hàng đợi ---> service xử lý nền
  (Redis)  (PostgreSQL)    (broker)
```

### 1.3 Dùng để làm gì

- **Thiết kế hệ thống mới**: chọn thành phần và cách nối trước khi viết code.
- **Tìm nút thắt**: biết request mất thời gian ở đâu để tối ưu đúng chỗ.
- **Lập kế hoạch dung lượng**: ước lượng tài nguyên cho mức tải dự kiến.
- **Đặt mục tiêu chất lượng**: thống nhất với kinh doanh "nhanh bao nhiêu, sẵn sàng bao nhiêu" bằng con số.
- **Phỏng vấn**: vòng system design đánh giá đúng những kỹ năng này.

### 1.4 Vì sao cần nghĩ ở mức hệ thống (và khi nào chưa cần)

| Câu hỏi | Trả lời bằng cảm giác | Trả lời bằng system design |
|---|---|---|
| Trang chậm vì đâu? | "Chắc database" | Đo từng chặng: DNS 20 ms, mạng 40 ms, service 30 ms, database 2,8 giây |
| Cần bao nhiêu máy? | "Gấp đôi" | 10.000 request/giây đỉnh ÷ 800 request/giây mỗi instance, cộng dư 30% |
| Sẵn sàng bao nhiêu? | "Hầu như luôn chạy" | 99,9%: tối đa khoảng 43 phút ngừng mỗi tháng |

**Khi nào chưa cần:** sản phẩm còn ít người dùng và yêu cầu chưa rõ. Một ứng dụng và một database chạy tốt, sao lưu đều đặn, là thiết kế đúng cho giai đoạn đó; chia nhỏ thành nhiều service và thêm hàng đợi quá sớm chỉ làm chậm việc phát triển.

### 1.5 Bài viết này đi qua những gì

**Nên đọc trước:** không bắt buộc. Biết cơ bản về HTTP và database (bài [Mô hình quan hệ và SQL](database-relational-basics)) sẽ giúp theo dõi dễ hơn.

- **Mục 2**: thuật ngữ (latency, throughput, availability, percentile...).
- **Mục 3**: một request đi qua từng thành phần; bảng độ trễ cần nhớ; cách tính availability và cách ước lượng tải.
- **Mục 4**: viết yêu cầu cho trang sản phẩm ShopNow, ước lượng cho đợt 11/11, đo từng chặng của một request.
- **Mục 5–6**: các bẫy; khi nào cần thêm thành phần.
- **Mục 7**: cách trả lời phỏng vấn.

Đọc xong, bạn kể được hành trình của một request, nói được mỗi chặng tốn cỡ bao nhiêu thời gian, và ước lượng được tải, dung lượng của một hệ thống bằng phép tính trên giấy.

## 2. Khái niệm nền và thuật ngữ

Bảng dưới định nghĩa các thuật ngữ dùng xuyên suốt chủ đề System Design.

| Thuật ngữ | Giải thích | Ví dụ |
|---|---|---|
| **Latency** (độ trễ) | Thời gian từ lúc gửi request tới lúc nhận đủ response | Trang sản phẩm: 180 ms |
| **Throughput** (thông lượng) | Số việc hoàn thành trong một đơn vị thời gian | 2.000 request/giây |
| **QPS / RPS** | Số truy vấn hoặc request mỗi giây | Đỉnh 11/11: 10.000 RPS |
| **Percentile** (p50, p99) | Giá trị mà 50%, 99% request nhanh hơn | p99 = 800 ms: 1% request chậm hơn 800 ms |
| **Availability** (độ sẵn sàng) | Tỉ lệ thời gian hệ thống phục vụ được | 99,9% |
| **SLA / SLO** | Cam kết với khách hàng / mục tiêu nội bộ về chất lượng | SLO: 99,9% request thành công trong 30 ngày |
| **Bandwidth** | Lượng dữ liệu truyền được mỗi giây | 1 Gbps |
| **DNS** | Hệ thống đổi tên miền thành địa chỉ IP | `shopnow.vn` thành `203.0.113.10` |
| **CDN** | Mạng máy chủ đặt gần người dùng, phục vụ nội dung tĩnh | Ảnh sản phẩm |
| **Load balancer** | Thành phần chia request cho nhiều instance phía sau | Nginx, AWS ALB |
| **Single point of failure** | Thành phần mà hỏng thì cả hệ thống ngừng | Một database không có bản dự phòng |

**Mô hình tư duy:** mỗi request là một **chuỗi chặng**; độ trễ tổng là **tổng** các chặng nối tiếp, và độ sẵn sàng tổng là **tích** độ sẵn sàng của các thành phần nối tiếp. Thiết kế tốt là bớt chặng chậm khỏi đường đi chính, và có dự phòng cho thành phần mà hỏng là ngừng.

## 3. Cơ chế hoạt động

Mục này đi theo một request "xem sản phẩm" của ShopNow, rồi giải thích cách cộng độ trễ, tính độ sẵn sàng và ước lượng tải.

### 3.1 Hành trình của một request

Khách mở `https://shopnow.vn/p/tai-nghe-x`. Request đi qua hai đoạn: đoạn **ngoài** (từ máy khách tới cửa ngõ của hệ thống) và đoạn **trong** (bên trong trung tâm dữ liệu). Sơ đồ dưới đây là đoạn ngoài; bấm "Phát" để xem từng bước.

```flow
title: Đoạn ngoài: từ trình duyệt tới cửa ngõ của ShopNow
actors: Trình duyệt, DNS, CDN, Load balancer
Trình duyệt -> DNS: shopnow.vn là IP nào? | Lần đầu phải hỏi DNS; các lần sau dùng kết quả đã lưu tới khi hết TTL.
DNS --> Trình duyệt: 203.0.113.10 | Thường vài chục ms; kết quả được trình duyệt và hệ điều hành cache.
Trình duyệt -> Load balancer: kết nối TCP + TLS | Bắt tay TCP và TLS tốn thêm 1–2 vòng mạng trước khi gửi được request.
Trình duyệt -> Load balancer: GET /p/tai-nghe-x | Trang HTML động phải đi tới hệ thống của ShopNow.
Load balancer --> Trình duyệt: HTML (sau đoạn trong) | Load balancer chuyển request vào trong rồi trả kết quả về.
Trình duyệt -> CDN: GET ảnh, CSS, JS | Tài nguyên tĩnh được lấy từ máy chủ CDN gần người dùng.
CDN --> Trình duyệt: ảnh từ cache của CDN | Không chạm tới hệ thống của ShopNow, nhanh và giảm tải cho máy chủ gốc.
```

Đoạn trong bắt đầu khi load balancer nhận request:

```flow
title: Đoạn trong: service lấy dữ liệu sản phẩm
actors: Load balancer, ProductService, Redis, PostgreSQL
Load balancer -> ProductService: GET /p/tai-nghe-x | Chọn một instance còn khoẻ theo thuật toán phân tải.
ProductService -> Redis: GET product:101 | Thử cache trước, khoảng dưới 1 ms trong cùng trung tâm dữ liệu.
Redis --> ProductService: không có (cache miss) | Lần đầu hoặc vừa hết hạn.
ProductService -> PostgreSQL: SELECT ... WHERE id = 101 | Đọc qua index, vài ms nếu dữ liệu đã nằm trong RAM của database.
PostgreSQL --> ProductService: dòng sản phẩm
ProductService -> Redis: SET product:101 (TTL 5 phút) | Lần sau khỏi hỏi database.
ProductService --> Load balancer: HTML trang sản phẩm | Dựng trang và trả về.
```

Các bước chi tiết hơn của đoạn ngoài:

1. **Phân giải tên miền.** Trình duyệt hỏi DNS resolver (thường của nhà mạng hoặc dịch vụ như 1.1.1.1), resolver hỏi tiếp các máy chủ DNS có thẩm quyền của `shopnow.vn`. Kết quả mang **TTL** (ví dụ 300 giây) và được lưu ở nhiều tầng. TTL ngắn giúp đổi IP nhanh khi chuyển hạ tầng, TTL dài giảm số lần hỏi.
2. **Thiết lập kết nối.** Bắt tay TCP tốn một vòng mạng; TLS 1.3 thêm một vòng (TLS 1.2 thêm hai). Với khách ở Hà Nội và máy chủ ở Singapore (vòng mạng khoảng 30–50 ms), riêng phần bắt tay đã tốn 60–100 ms. Vì vậy trình duyệt **giữ kết nối mở** (keep-alive, HTTP/2 dùng chung một kết nối cho nhiều request) để không lặp lại chi phí này.
3. **Nội dung tĩnh qua CDN.** Ảnh, CSS, JS được đặt trên CDN, có máy chủ ở nhiều thành phố. Khách lấy ảnh từ máy chủ CDN gần nhất, vòng mạng chỉ vài ms. CDN trả từ cache của nó; chỉ khi chưa có mới lấy từ máy chủ gốc (*origin*) của ShopNow.
4. **Nội dung động tới hệ thống.** Trang HTML có giá, tồn kho theo thời gian thực phải đi tới service. Load balancer nhận request, kết thúc TLS (giải mã), chọn một instance và chuyển tiếp (bài [Scale và load balancer](system-design-scaling-basics)).

Hệ quả thực tế: phần lớn thời gian của một trang web thường **không** nằm trong code Java, mà ở mạng (DNS, bắt tay, khoảng cách địa lý) và ở các truy vấn tới database. Tối ưu code xử lý từ 30 ms xuống 20 ms ít giá trị hơn đưa ảnh lên CDN hay thêm cache cho truy vấn chậm.

### 3.2 Con số độ trễ cần nhớ

Không cần nhớ chính xác, nhưng cần nhớ **bậc độ lớn**, vì thiết kế dựa trên tỉ lệ giữa chúng. Các con số dưới đây là ước lượng điển hình (rút gọn, phụ thuộc phần cứng):

| Thao tác | Độ trễ điển hình | So với đọc RAM |
|---|---|---|
| Đọc từ cache L1 của CPU | khoảng 1 ns | nhanh hơn 100 lần |
| Đọc từ RAM | khoảng 100 ns | 1× |
| Đọc ngẫu nhiên từ SSD | khoảng 100 µs (0,1 ms) | chậm hơn 1.000 lần |
| Vòng mạng trong cùng trung tâm dữ liệu | khoảng 0,5 ms | chậm hơn 5.000 lần |
| Đọc Redis trong cùng trung tâm dữ liệu | khoảng 0,5–1 ms (chủ yếu là mạng) | |
| Truy vấn PostgreSQL đơn giản qua index, dữ liệu trong RAM | khoảng 1–5 ms | |
| Vòng mạng Hà Nội – Singapore | khoảng 30–50 ms | |
| Vòng mạng Việt Nam – bờ tây nước Mỹ | khoảng 150–250 ms | |
| Đọc ngẫu nhiên từ ổ cứng quay (HDD) | khoảng 5–10 ms | |

Ba quy tắc rút ra:

1. **Bộ nhớ nhanh hơn đĩa hàng nghìn lần, đĩa nhanh hơn mạng xa hàng trăm lần.** Đây là lý do cache trong RAM (Redis) đáng giá, và lý do đặt máy chủ gần người dùng.
2. **Một vòng mạng trong trung tâm dữ liệu (0,5 ms) đắt hơn hàng nghìn phép tính.** Gọi database 100 lần trong một request (N+1) tốn ít nhất 50 ms chỉ cho mạng (bài [Thực thi truy vấn](database-query-execution-basics)).
3. **Khoảng cách địa lý không tối ưu được bằng code.** Ánh sáng trong cáp quang đi khoảng 200.000 km/giây; nửa vòng Trái Đất là giới hạn vật lý. Muốn nhanh với người dùng ở xa, phải đặt dữ liệu gần họ (CDN, trung tâm dữ liệu khu vực).

### 3.3 Độ trễ tổng và percentile

Độ trễ của request là tổng các chặng nối tiếp: `DNS + bắt tay + mạng đi + xử lý + mạng về`. Các chặng **song song** thì chỉ tính chặng chậm nhất: gọi đồng thời ba service mỗi cái 100 ms tốn khoảng 100 ms, không phải 300 ms.

Nhưng "độ trễ" không phải một con số. Cùng một API, 1.000 request có 1.000 thời gian khác nhau. Mô tả bằng **trung bình** gây hiểu nhầm: 990 request 50 ms và 10 request 5 giây cho trung bình 99,5 ms, nghe ổn, nhưng 1% khách chờ 5 giây. Vì vậy đo bằng **percentile**:

- **p50** (trung vị): một nửa request nhanh hơn giá trị này. Trải nghiệm "điển hình".
- **p99**: 99% request nhanh hơn. Trải nghiệm của 1% khách xui nhất.
- **p99.9**: dùng cho hệ thống lớn, nơi 0,1% vẫn là hàng nghìn người mỗi giờ.

Percentile cao quan trọng hơn bạn nghĩ: một trang gọi 20 service phía sau, mỗi service có 1% request chậm, thì xác suất **ít nhất một** lời gọi chậm là `1 − 0,99^20 ≈ 18%`. Độ trễ đuôi của từng thành phần trở thành độ trễ thường gặp của cả trang. Đây là lý do hệ thống lớn đặt mục tiêu theo p99, và giới hạn số lời gọi nối tiếp trong một request.

### 3.4 Độ sẵn sàng: con số chín và cách ghép

**Availability** là tỉ lệ thời gian (hoặc tỉ lệ request) hệ thống phục vụ được. Mỗi "số chín" giảm thời gian ngừng cho phép mười lần:

| Availability | Ngừng tối đa mỗi năm | Mỗi tháng (30 ngày) | Mỗi tuần |
|---|---|---|---|
| 99% | khoảng 3,65 ngày | 7,2 giờ | khoảng 1,7 giờ |
| 99,9% | khoảng 8,76 giờ | 43,2 phút | khoảng 10 phút |
| 99,95% | khoảng 4,38 giờ | 21,6 phút | khoảng 5 phút |
| 99,99% | khoảng 52,6 phút | 4,32 phút | khoảng 1 phút |

Ghép các thành phần:

1. **Nối tiếp** (request phải đi qua tất cả): availability tổng là **tích**. Load balancer 99,99%, service 99,9%, database 99,9% cho tổng `0,9999 × 0,999 × 0,999 ≈ 99,79%`, thấp hơn thành phần yếu nhất. Mỗi phụ thuộc thêm vào đường đi chính làm hệ thống **kém** sẵn sàng hơn.
2. **Song song có dự phòng** (chỉ cần một trong hai chạy): availability tổng là `1 − (1 − a)²`. Hai instance mỗi cái 99% cho `1 − 0,01² = 99,99%`, với điều kiện chúng hỏng **độc lập** (không chung máy chủ vật lý, chung nguồn điện, chung bản deploy lỗi).

Hệ quả thực tế: để tăng availability, (a) bỏ bớt phụ thuộc nối tiếp không cần thiết khỏi đường đi chính (gửi email xác nhận không nên làm đặt hàng thất bại), và (b) nhân bản các thành phần còn lại, đặt ở các vùng hỏng độc lập (nhiều availability zone).

### 3.5 Ước lượng nhanh (back-of-the-envelope)

Ước lượng là phép tính trên giấy để biết **bậc độ lớn**: hệ thống cần chịu hàng trăm hay hàng chục nghìn request mỗi giây, lưu hàng GB hay hàng TB. Quy trình:

1. **Bắt đầu từ người dùng**: số người dùng hoạt động mỗi ngày (DAU).
2. **Nhân với hành vi**: mỗi người làm bao nhiêu hành động mỗi ngày.
3. **Đổi sang mỗi giây**: một ngày có 86.400 giây, làm tròn **100.000** cho dễ tính.
4. **Nhân hệ số đỉnh**: tải không đều; giờ cao điểm thường gấp 2–5 lần trung bình, sự kiện khuyến mãi có thể gấp 10–20 lần.
5. **Tính dung lượng**: số bản ghi mới mỗi ngày × kích thước mỗi bản ghi × số ngày lưu, cộng phần index và số bản sao.

Con số cần nhớ để tính nhanh: 1 triệu request mỗi ngày ≈ 12 request/giây trung bình; 1 KB × 1 triệu = 1 GB; 2^10 ≈ 1.000, 2^20 ≈ 1 triệu, 2^30 ≈ 1 tỉ.

Hệ quả thực tế: ước lượng quyết định **kiến trúc**, không chỉ số máy. 50 request/giây chạy tốt trên một PostgreSQL không cần cache; 50.000 request/giây đọc cùng một trang sản phẩm thì bắt buộc có cache và CDN; 5 TB dữ liệu mới mỗi ngày thì cần partition hoặc lưu trữ chuyên dụng ngay từ đầu.

## 4. Sử dụng trong thực tế

Phần này áp dụng mục 3 cho ShopNow: viết yêu cầu, ước lượng cho đợt 11/11, tính availability của kiến trúc hiện tại, và đo xem một request mất thời gian ở đâu.

### 4.1 Viết yêu cầu cho trang sản phẩm

Trước mọi thiết kế, ghi rõ yêu cầu. Bảng dưới đây là phiên bản ShopNow thống nhất với đội kinh doanh:

| Loại | Yêu cầu | Con số |
|---|---|---|
| Chức năng | Xem thông tin, giá, tồn kho, đánh giá của sản phẩm | |
| Chức năng | Giá và tồn kho hiển thị không cũ quá | 1 phút |
| Phi chức năng | Độ trễ phía server | p99 dưới 300 ms |
| Phi chức năng | Độ sẵn sàng | 99,9% request thành công mỗi 30 ngày |
| Phi chức năng | Tải đỉnh dự kiến | 10.000 request/giây (mục 4.2) |
| Ràng buộc | Đội 6 người, ngân sách hạ tầng cố định | |

Các quyết định rút ra ngay từ bảng:

1. **"Giá không cũ quá 1 phút"** cho phép cache dữ liệu sản phẩm với TTL ngắn (bài [Caching](system-design-caching)); nếu yêu cầu là "luôn chính xác tuyệt đối" thì không cache được giá.
2. **p99 dưới 300 ms** loại bỏ việc gọi nối tiếp nhiều service chậm trong một request; đánh giá sản phẩm (dịch vụ chậm) phải được tải song song hoặc sau.
3. **99,9%** nghĩa là tối đa 43 phút sự cố mỗi tháng (mục 3.4); deploy phải không làm ngừng dịch vụ.

### 4.2 Ước lượng cho đợt 11/11

Áp dụng quy trình ở mục 3.5:

```text
Người dùng hoạt động trong ngày 11/11:        2.000.000
Lượt xem sản phẩm mỗi người:                  25
Tổng lượt xem:            2.000.000 × 25  =  50.000.000 / ngày
Trung bình mỗi giây:      50.000.000 / 100.000 ≈ 500 RPS
Hệ số đỉnh (khung 20h–22h, mở bán):           × 20
Đỉnh:                                         ≈ 10.000 RPS

Một instance ProductService (đo bằng load test): 800 RPS ở p99 < 300 ms
Số instance:              10.000 / 800 ≈ 13, cộng dư 30%  →  17 instance

Đơn hàng: 2% lượt xem thành đơn                 1.000.000 đơn / ngày
Dung lượng một đơn (đơn + dòng hàng + index):    khoảng 4 KB
Dữ liệu đơn mới mỗi ngày:  1.000.000 × 4 KB  ≈  4 GB
Lưu 3 năm, 1 primary + 2 replica:  4 GB × 1.100 ngày × 3 ≈ 13 TB (nếu ngày nào cũng như 11/11)
```

Các điểm quyết định trong phép tính:

1. **Con số năng lực của một instance lấy từ load test**, không đoán. Nó phụ thuộc vào việc request có trúng cache hay không; load test phải dùng tỉ lệ trúng cache giống thật.
2. **Hệ số đỉnh 20** lấy từ số liệu đợt khuyến mãi năm trước. Không có số liệu thì chọn hệ số thận trọng và chuẩn bị tự động mở rộng.
3. **Database không cần gấp 20 lần**: với cache có tỉ lệ trúng 95%, chỉ 5% của 10.000 RPS (500 truy vấn/giây) tới PostgreSQL. Ước lượng này quyết định cache là **bắt buộc**, không phải tối ưu tuỳ chọn.
4. **Dung lượng là con số trên**: ngày thường ít hơn nhiều; con số giúp thấy rằng sau vài năm bảng đơn hàng sẽ cần partition theo thời gian (bài [Partitioning và sharding](database-partitioning-sharding)).

### 4.3 Tính availability của kiến trúc hiện tại

Kiến trúc của ShopNow lúc này: một load balancer do nhà cung cấp cloud quản lý (cam kết 99,99%), 17 instance service, một PostgreSQL primary không có failover tự động (đo được khoảng 99,9% trong năm qua), một Redis đơn.

```text
Đường đi chính của trang sản phẩm:
  Load balancer   0,9999
  Service (17 instance, chỉ cần một số còn sống)   ≈ 1  (bỏ qua)
  Redis đơn       0,999      <- nếu Redis lỗi làm trang lỗi
  PostgreSQL      0,999

Tổng: 0,9999 × 0,999 × 0,999 ≈ 0,9979  →  khoảng 99,79%  (≈ 90 phút ngừng mỗi tháng)
```

Kết quả thấp hơn mục tiêu 99,9%. Hai thay đổi đưa nó lên:

1. **Redis lỗi thì đọc thẳng database** (cache không còn nằm trên đường đi bắt buộc). Redis bị loại khỏi tích nối tiếp, đổi lại database phải chịu được tải khi không có cache trong thời gian ngắn, hoặc service phải giới hạn tải.
2. **PostgreSQL có replica và failover tự động** (bài [Replication](database-replication)): hai node hỏng độc lập cho khoảng `1 − 0,001² ≈ 99,9999%` về lý thuyết; thực tế thấp hơn vì failover mất vài chục giây và có lỗi chung (deploy schema lỗi làm hỏng cả hai).

Sau hai thay đổi: `0,9999 × (khoảng 0,9998 cho database có failover, ước lượng thận trọng) ≈ 99,97%`, đạt mục tiêu.

### 4.4 Đo từng chặng của một request

Khi trang chậm, đo trước khi đoán. `curl` in được thời gian của từng chặng mạng:

```bash
curl -s -o /dev/null https://shopnow.vn/p/tai-nghe-x -w '
dns:        %{time_namelookup}s
tcp:        %{time_connect}s
tls:        %{time_appconnect}s
first byte: %{time_starttransfer}s
total:      %{time_total}s
'
```

```text
dns:        0.021s
tcp:        0.058s
tls:        0.101s
first byte: 2.941s
total:      2.963s
```

Cách đọc: các con số là **luỹ kế** từ lúc bắt đầu. DNS mất 21 ms, TCP thêm 37 ms, TLS thêm 43 ms; từ lúc gửi request tới byte đầu tiên mất `2,941 − 0,101 = 2,84` giây: thời gian nằm **bên trong** hệ thống, không phải mạng. Bước tiếp theo là nhìn vào service: log thời gian của từng truy vấn, hoặc trace phân tán (bài [Observability](system-design-observability)). Với ShopNow, trace chỉ ra truy vấn đánh giá sản phẩm mất 2,7 giây; mạng hoàn toàn không phải nguyên nhân.

Chạy `curl` từ nhiều vị trí (máy chủ ở Hà Nội, ở Singapore) để thấy ảnh hưởng của khoảng cách; nếu DNS hay TLS chiếm phần lớn với khách ở xa, giải pháp nằm ở CDN và vị trí đặt máy chủ.

### 4.5 Đọc percentile từ metric

Spring Boot với Micrometer ghi thời gian mỗi request vào metric `http.server.requests` (bài [Spring Boot production](spring-boot-production)). Khi bật histogram, Prometheus tính được percentile cho mọi instance gộp lại:

```text
# p50 và p99 của trang sản phẩm trong 5 phút gần nhất, gộp mọi instance
histogram_quantile(0.50, sum by (le) (rate(http_server_requests_seconds_bucket{uri="/p/{slug}"}[5m])))
histogram_quantile(0.99, sum by (le) (rate(http_server_requests_seconds_bucket{uri="/p/{slug}"}[5m])))
```

Cách đọc kết quả:

- **p50 = 45 ms, p99 = 2,9 s**: phần lớn request nhanh, một phần nhỏ rất chậm. Thường do cache miss (request trượt cache phải hỏi database chậm) hoặc một nhánh code hiếm. Nhìn trace của chính các request chậm.
- **p50 và p99 cùng tăng**: cả hệ thống chậm đi, thường do tài nguyên chung (database quá tải, CPU bão hoà).
- **Throughput giảm trong khi p99 tăng**: hệ thống đang nghẽn ở đâu đó, request xếp hàng.

Kiểm chứng định kỳ bằng load test với số liệu mục 4.2: tăng tải tới 10.000 RPS và xác nhận p99 vẫn dưới 300 ms. Load test là cách duy nhất biết con số "800 RPS mỗi instance" còn đúng sau mỗi lần thay đổi code.

## 5. Bẫy thường gặp và sự cố

Các bẫy dưới đây xuất hiện cả trong thiết kế thật lẫn trong buổi phỏng vấn.

### 5.1 Đo bằng trung bình

- **Triệu chứng:** dashboard báo độ trễ trung bình 80 ms, nhưng khách phàn nàn trang chậm.
- **Nguyên nhân:** trung bình che các request rất chậm (mục 3.3).
- **Cách phát hiện:** xem p99, p99.9 và phân bố, không chỉ một con số.
- **Cách sửa:** đặt mục tiêu và cảnh báo theo percentile; bật histogram cho metric quan trọng.

### 5.2 Thêm phụ thuộc vào đường đi chính

- **Triệu chứng:** dịch vụ gửi email lỗi làm khách không đặt được hàng.
- **Nguyên nhân:** mỗi phụ thuộc nối tiếp nhân availability xuống (mục 3.4).
- **Cách phát hiện:** vẽ đường đi của request quan trọng, đánh dấu thành phần nào hỏng thì request hỏng.
- **Cách sửa:** đưa việc phụ ra khỏi đường đi chính (xử lý bất đồng bộ qua hàng đợi), có giá trị dự phòng khi phụ thuộc không bắt buộc bị lỗi.

### 5.3 Thiết kế cho quy mô chưa có

- **Triệu chứng:** sản phẩm 500 người dùng mỗi ngày chạy trên 12 microservice, Kafka, ba loại database; mỗi tính năng mới mất hàng tuần.
- **Nguyên nhân:** không ước lượng, chọn kiến trúc theo xu hướng.
- **Cách sửa:** ước lượng (mục 3.5) và chọn kiến trúc đơn giản nhất đáp ứng con số đó, với đường nâng cấp rõ ràng khi tải tăng.

:::pitfall Quên hệ số đỉnh
Tải trung bình 500 RPS không nói gì về 20 giờ tối ngày 11/11. Thiết kế theo trung bình là thiết kế để sập đúng lúc quan trọng nhất. Luôn hỏi "đỉnh là bao nhiêu" và lấy số từ dữ liệu thật nếu có.
:::

## 6. Trade-off, so sánh và khi nào không dùng

Mỗi thành phần thêm vào giải quyết một vấn đề và mang theo chi phí:

| Thành phần | Giải quyết | Chi phí | Thêm khi |
|---|---|---|---|
| CDN | Độ trễ nội dung tĩnh, tải máy chủ gốc | Làm mất hiệu lực cache khi đổi file | Có người dùng ở xa hoặc nhiều ảnh |
| Load balancer + nhiều instance | Chịu tải, chịu hỏng một instance | Service phải stateless | Hơn một instance |
| Cache (Redis) | Độ trễ đọc, tải database | Dữ liệu có thể cũ, thêm một hệ thống | Đọc nhiều, chấp nhận dữ liệu cũ ngắn |
| Hàng đợi | Tách việc chậm khỏi request, chịu đỉnh tải | Xử lý bất đồng bộ, phức tạp hơn | Có việc không cần kết quả ngay |
| Replica database | Chịu tải đọc, failover | Dữ liệu trên replica có độ trễ | Tải đọc lớn hoặc cần availability cao |

**Cây quyết định thu gọn:**

```text
Ước lượng tải và dung lượng (mục 3.5)
  -> Một máy chủ + một database đáp ứng được con số đỉnh, với dư địa?
       có    -> giữ đơn giản; thêm sao lưu và một instance dự phòng
       không -> Nút thắt là gì?
                  đọc lặp lại nhiều  -> cache, CDN
                  CPU của service    -> scale ngang service
                  ghi vào database   -> tối ưu truy vấn, partition, cuối cùng mới sharding
                  việc chậm trong request -> hàng đợi, xử lý bất đồng bộ
```

## 7. Góc phỏng vấn

Câu hỏi nền tảng thường mở đầu vòng system design, và câu trả lời tốt cho thấy bạn suy nghĩ bằng con số.

:::interview "Khi gõ một địa chỉ web và nhấn Enter, chuyện gì xảy ra cho tới khi dữ liệu được đọc từ database?"
Đi theo thứ tự: DNS đổi tên miền thành IP (có cache, TTL); bắt tay TCP và TLS; nội dung tĩnh từ CDN; request động tới load balancer, load balancer chọn instance; service thử cache, trượt thì đọc database qua index, ghi lại vào cache; trả HTML. Điểm cộng: nói được chặng nào tốn thời gian nhất (mạng xa, truy vấn chậm), vì sao giữ kết nối mở, và vì sao cache không được là điểm hỏng duy nhất.
:::

:::interview "99,9% availability nghĩa là gì? Ước lượng tải cho 10 triệu người dùng mỗi ngày."
99,9% là khoảng 43 phút ngừng mỗi tháng, 8,8 giờ mỗi năm; thành phần nối tiếp nhân availability xuống, thành phần dự phòng song song đẩy lên nếu hỏng độc lập. Ước lượng: 10 triệu × số hành động mỗi người, chia 100.000 giây, nhân hệ số đỉnh; nói rõ từng giả định. Điểm cộng: chuyển con số thành quyết định kiến trúc (cần cache không, database chịu được không).
:::

## Key takeaways

- Một request đi qua DNS, bắt tay TCP/TLS, CDN hoặc load balancer, service, cache và database; mạng và database thường chiếm phần lớn thời gian.
- Nhớ bậc độ lớn: RAM khoảng 100 ns, SSD khoảng 100 µs, vòng mạng nội bộ khoảng 0,5 ms, mạng xa hàng chục tới hàng trăm ms.
- Đo độ trễ bằng percentile (p50, p99), không bằng trung bình; nhiều lời gọi nối tiếp làm độ trễ đuôi thành phổ biến.
- Availability nối tiếp là tích, dự phòng song song là `1 − (1 − a)²`; 99,9% là khoảng 43 phút ngừng mỗi tháng.
- Ước lượng: người dùng × hành vi ÷ 100.000 giây × hệ số đỉnh; con số quyết định kiến trúc, không chỉ số máy.
